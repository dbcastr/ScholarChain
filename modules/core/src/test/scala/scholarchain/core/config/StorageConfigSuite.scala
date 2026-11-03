package scholarchain.core.config

import ConfigFixtures.{Env, ExampleText}

/**
 * Storage configuration contracts: `storage` report and log buckets, the `neptune` reader endpoint
 * and bulk loader settings, the `s3Vectors` index and request bounds, `dynamodb`, and
 * `storageRuntime`. Every range is checked just inside and just outside both bounds.
 */
class StorageConfigSuite extends munit.FunSuite {

  private type Read[A] = ConfigDocument => Either[Vector[ConfigError], A]

  private def doc(text: String, e: Map[String, String] = Env): ConfigDocument =
    ConfigLoader.fromText(text, "test.yaml", e).fold(es => fail(es.toString), identity)

  private def ok[A](read: Read[A], text: String)(implicit loc: munit.Location): A =
    read(doc(text)).fold(es => fail(es.toString), identity)

  private def errorPaths[A](read: Read[A], text: String)(implicit
      loc: munit.Location
  ): Vector[String] =
    read(doc(text)).fold(_.map(_.path), a => fail(s"expected errors, got $a"))

  private def replaceOnce(text: String, from: String, to: String)(implicit
      loc: munit.Location
  ): String = {
    val i = text.indexOf(from)
    assert(i >= 0 && text.indexOf(from, i + 1) < 0, s"'$from' must occur exactly once")
    text.substring(0, i) + to + text.substring(i + from.length)
  }

  /**
   * `line` is the full example line including indentation and the trailing value `original`.
   * Accepted values must read back; rejected values must fail with exactly one error at `path`; a
   * missing line (with its `parentLine`, when given) must fail at `path`.
   */
  private def checkRange[A](
      read: Read[A],
      line: String,
      original: String,
      path: String,
      value: A => Long,
      accepted: Seq[Long],
      rejected: Seq[String],
      parentLine: String = ""
  )(implicit loc: munit.Location): Unit = {
    val from = s"$line$original\n"
    assertEquals(value(ok(read, ExampleText)), original.toLong)
    accepted.foreach { v =>
      assertEquals(value(ok(read, replaceOnce(ExampleText, from, s"$line$v\n"))), v, s"value $v")
    }
    rejected.foreach { v =>
      assertEquals(
        errorPaths(read, replaceOnce(ExampleText, from, s"$line$v\n")),
        Vector(path),
        s"value $v"
      )
    }
    // `parentLine` removes a subsection whose only key is `line` (an empty mapping is a parse error).
    assertEquals(
      errorPaths(read, replaceOnce(ExampleText, parentLine + from, "")),
      Vector(path),
      "missing"
    )
  }

  private def quoted(s: String): String = "\"" + s + "\""
  private def placeholder(variable: String): String = quoted("${" + variable + "}")

  /** A placeholder key rejects a literal, a templated literal, and an unset variable. */
  private def checkPlaceholder[A](read: Read[A], variable: String, path: String)(implicit
      loc: munit.Location
  ): Unit = {
    val p = placeholder(variable)
    assertEquals(
      errorPaths(read, replaceOnce(ExampleText, p, quoted("literal-value"))),
      Vector(path),
      "literal"
    )
    assertEquals(
      errorPaths(read, replaceOnce(ExampleText, p, quoted("x-${" + variable + "}"))),
      Vector(path),
      "templated"
    )
    val unset = ConfigLoader
      .fromText(ExampleText, "test.yaml", Env - variable)
      .fold(_.map(_.path), _ => fail("unset variable accepted"))
    assertEquals(unset, Vector(path), "unset")
  }

  // ---- storage --------------------------------------------------------------------------------

  test("storage: reports and logs buckets are required placeholders") {
    val s = ok(StorageConfig.from, ExampleText)
    assertEquals((s.reportsBucket, s.logsBucket), ("dummy-reports", "dummy-logs"))
    checkPlaceholder(StorageConfig.from, "SCHOLARCHAIN_REPORTS_BUCKET", "storage.reportsBucket")
    checkPlaceholder(StorageConfig.from, "SCHOLARCHAIN_LOGS_BUCKET", "storage.logsBucket")
    val noReports =
      replaceOnce(ExampleText, "  reportsBucket: \"${SCHOLARCHAIN_REPORTS_BUCKET}\"\n", "")
    assertEquals(errorPaths(StorageConfig.from, noReports), Vector("storage.reportsBucket"))
    val noLogs = replaceOnce(ExampleText, "  logsBucket: \"${SCHOLARCHAIN_LOGS_BUCKET}\"\n", "")
    assertEquals(errorPaths(StorageConfig.from, noLogs), Vector("storage.logsBucket"))
  }

  test("storage: a deployment may point reports and logs at the curated bucket") {
    val shared = Env ++ Map(
      "SCHOLARCHAIN_REPORTS_BUCKET" -> "dummy-curated",
      "SCHOLARCHAIN_LOGS_BUCKET" -> "dummy-curated"
    )
    val s = StorageConfig.from(doc(ExampleText, shared)).fold(es => fail(es.toString), identity)
    assertEquals(Set(s.curatedBucket, s.reportsBucket, s.logsBucket), Set("dummy-curated"))
  }

  // ---- neptune --------------------------------------------------------------------------------

  test("neptune: readerEndpoint is a required placeholder read separately from the endpoint") {
    val n = ok(NeptuneConfig.from, ExampleText)
    assertEquals(n.endpoint, "dummy-neptune.invalid")
    assertEquals(n.readerEndpoint, "dummy-neptune-ro.invalid")
    checkPlaceholder(
      NeptuneConfig.from,
      "SCHOLARCHAIN_NEPTUNE_READER_ENDPOINT",
      "neptune.readerEndpoint"
    )
    val missing = replaceOnce(
      ExampleText,
      "  readerEndpoint: \"${SCHOLARCHAIN_NEPTUNE_READER_ENDPOINT}\"\n",
      ""
    )
    assertEquals(errorPaths(NeptuneConfig.from, missing), Vector("neptune.readerEndpoint"))
  }

  test("neptune: bulkLoadRoleArn is a required placeholder holding an IAM role ARN") {
    val v = "SCHOLARCHAIN_NEPTUNE_BULK_LOAD_ROLE_ARN"
    val path = "neptune.bulkLoadRoleArn"
    assertEquals(
      ok(NeptuneConfig.from, ExampleText).bulkLoadRoleArn,
      "arn:aws:iam::000000000000:role/dummy-neptune-load"
    )
    checkPlaceholder(NeptuneConfig.from, v, path)
    // A literal ARN is still a literal: account IDs are environment-specific.
    val literal = replaceOnce(
      ExampleText,
      "\"${" + v + "}\"",
      "\"arn:aws:iam::000000000000:role/dummy-neptune-load\""
    )
    assertEquals(errorPaths(NeptuneConfig.from, literal), Vector(path))
    val accepted = Vector(
      "arn:aws:iam::123456789012:role/neptune-load",
      "arn:aws:iam::123456789012:role/service-role/neptune.load@x_y=z,1+2",
      "arn:aws-us-gov:iam::123456789012:role/r",
      "arn:aws-cn:iam::123456789012:role/r"
    )
    accepted.foreach { arn =>
      val n = NeptuneConfig.from(doc(ExampleText, Env + (v -> arn)))
      assertEquals(n.map(_.bulkLoadRoleArn), Right(arn))
    }
    val rejected = Vector(
      "not-an-arn",
      "arn:aws:iam::123456789012:user/neptune-load",
      "arn:aws:iam::12345678901:role/r",
      "arn:aws:iam::1234567890123:role/r",
      "arn:aws:iam:us-east-1:123456789012:role/r",
      "arn:aws:s3:::bucket",
      "arn:aws:iam::123456789012:role/",
      "arn:aws:iam::123456789012:role/has space"
    )
    rejected.foreach { arn =>
      val es = NeptuneConfig.from(doc(ExampleText, Env + (v -> arn)))
      assertEquals(es.swap.map(_.map(_.path)), Right(Vector(path)), arn)
      assert(!es.swap.exists(_.exists(_.message.contains(arn))), s"error leaks value $arn")
    }
  }

  test("neptune: loadParallelism is exactly one of LOW, MEDIUM, HIGH, OVERSUBSCRIBE") {
    val path = "neptune.loadParallelism"
    val line = "  loadParallelism: \"MEDIUM\"\n"
    assertEquals(ok(NeptuneConfig.from, ExampleText).loadParallelism, NeptuneLoadParallelism.Medium)
    val expected = Vector(
      "LOW" -> NeptuneLoadParallelism.Low,
      "MEDIUM" -> NeptuneLoadParallelism.Medium,
      "HIGH" -> NeptuneLoadParallelism.High,
      "OVERSUBSCRIBE" -> NeptuneLoadParallelism.Oversubscribe
    )
    assertEquals(NeptuneLoadParallelism.values.map(_.wire), expected.map(_._1))
    expected.foreach { case (w, p) =>
      val text = replaceOnce(ExampleText, line, "  loadParallelism: " + quoted(w) + "\n")
      assertEquals(ok(NeptuneConfig.from, text).loadParallelism, p)
      assertEquals(NeptuneLoadParallelism.fromWire(w), Some(p))
    }
    Vector("low", "Medium", "EXTREME", "\"\"", "1").foreach { w =>
      val text = replaceOnce(ExampleText, line, s"  loadParallelism: $w\n")
      assertEquals(errorPaths(NeptuneConfig.from, text), Vector(path), w)
    }
    val es = NeptuneConfig
      .from(doc(replaceOnce(ExampleText, line, "  loadParallelism: \"EXTREME\"\n")))
      .swap
      .getOrElse(fail("accepted"))
    assert(es.head.message.contains("LOW, MEDIUM, HIGH, OVERSUBSCRIBE"), es.head.message)
    assertEquals(errorPaths(NeptuneConfig.from, replaceOnce(ExampleText, line, "")), Vector(path))
  }

  test("neptune: errors in several new keys are all reported together") {
    val text = replaceOnce(
      replaceOnce(ExampleText, "  loadParallelism: \"MEDIUM\"\n", "  loadParallelism: \"X\"\n"),
      "  readerEndpoint: \"${SCHOLARCHAIN_NEPTUNE_READER_ENDPOINT}\"\n",
      "  readerEndpoint: \"reader.example\"\n"
    )
    assertEquals(
      errorPaths(NeptuneConfig.from, text),
      Vector("neptune.readerEndpoint", "neptune.loadParallelism")
    )
  }

  // ---- s3Vectors ------------------------------------------------------------------------------

  test("s3Vectors: dimension is within 1..4096") {
    checkRange[S3VectorsConfig](
      S3VectorsConfig.from,
      "  dimension: ",
      "1024",
      "s3Vectors.dimension",
      _.dimension.toLong,
      Seq(1L, 2L, 4095L, 4096L),
      Seq("0", "-1", "4097", "1024.0", "abc")
    )
  }

  test("s3Vectors: distanceMetric is exactly cosine or euclidean") {
    val path = "s3Vectors.distanceMetric"
    val line = "  distanceMetric: \"cosine\"\n"
    assertEquals(ok(S3VectorsConfig.from, ExampleText).distanceMetric, VectorDistanceMetric.Cosine)
    val euclid = replaceOnce(ExampleText, line, "  distanceMetric: \"euclidean\"\n")
    assertEquals(ok(S3VectorsConfig.from, euclid).distanceMetric, VectorDistanceMetric.Euclidean)
    assertEquals(VectorDistanceMetric.values.map(_.wire), Vector("cosine", "euclidean"))
    Vector("COSINE", "Euclidean", "dot", "dotProduct").foreach { w =>
      val text = replaceOnce(ExampleText, line, "  distanceMetric: " + quoted(w) + "\n")
      assertEquals(errorPaths(S3VectorsConfig.from, text), Vector(path), w)
    }
    assertEquals(
      errorPaths(S3VectorsConfig.from, replaceOnce(ExampleText, line, "")),
      Vector(path)
    )
  }

  test("s3Vectors: putBatchSize is within 1..500") {
    checkRange[S3VectorsConfig](
      S3VectorsConfig.from,
      "  putBatchSize: ",
      "500",
      "s3Vectors.putBatchSize",
      _.putBatchSize.toLong,
      Seq(1L, 2L, 499L, 500L),
      Seq("0", "-5", "501")
    )
  }

  test("s3Vectors: maxTopK is within 1..100") {
    checkRange[S3VectorsConfig](
      S3VectorsConfig.from,
      "  maxTopK: ",
      "100",
      "s3Vectors.maxTopK",
      _.maxTopK.toLong,
      Seq(1L, 2L, 99L, 100L),
      Seq("0", "101")
    )
  }

  // ---- dynamodb -------------------------------------------------------------------------------

  private val tableVars = Vector(
    "runLedger" -> "SCHOLARCHAIN_DDB_RUN_LEDGER_TABLE",
    "entityLinkCache" -> "SCHOLARCHAIN_DDB_ENTITY_LINK_CACHE_TABLE",
    "querySession" -> "SCHOLARCHAIN_DDB_QUERY_SESSION_TABLE",
    "evidenceBundle" -> "SCHOLARCHAIN_DDB_EVIDENCE_BUNDLE_TABLE",
    "artifactRegistry" -> "SCHOLARCHAIN_DDB_ARTIFACT_REGISTRY_TABLE",
    "researcherMetricCache" -> "SCHOLARCHAIN_DDB_RESEARCHER_METRIC_CACHE_TABLE"
  )

  test("dynamodb: the example names all six tables and the session TTL") {
    val d = ok(DynamoDbConfig.from, ExampleText)
    assertEquals(
      d.tables,
      DynamoDbTables(
        "dummy-run-ledger",
        "dummy-entity-link-cache",
        "dummy-query-session",
        "dummy-evidence-bundle",
        "dummy-artifact-registry",
        "dummy-researcher-metric-cache"
      )
    )
    assertEquals(d.tables.all.map(_._1), DynamoDbTables.Keys)
    assertEquals(DynamoDbTables.Keys, tableVars.map(_._1))
    assertEquals(d.tables.all.map(_._2).distinct.size, 6)
    assertEquals(d.querySessionTtlSeconds, 86400)
  }

  test("dynamodb: every table name is a required placeholder") {
    tableVars.foreach { case (key, variable) =>
      val path = s"dynamodb.tables.$key"
      checkPlaceholder(DynamoDbConfig.from, variable, path)
      val missing = replaceOnce(ExampleText, "    " + key + ": " + placeholder(variable) + "\n", "")
      assertEquals(errorPaths(DynamoDbConfig.from, missing), Vector(path), key)
    }
  }

  test("dynamodb: unknown table keys, a missing or scalar tables value are rejected") {
    val runLedger = "    runLedger: " + placeholder("SCHOLARCHAIN_DDB_RUN_LEDGER_TABLE") + "\n"
    val extra = replaceOnce(
      ExampleText,
      runLedger,
      runLedger + "    auditLog: " + placeholder("SCHOLARCHAIN_DDB_RUN_LEDGER_TABLE") + "\n"
    )
    assertEquals(errorPaths(DynamoDbConfig.from, extra), Vector("dynamodb.tables.auditLog"))
    val tablesBlock = tableVars.map { case (k, v) =>
      "    " + k + ": " + placeholder(v) + "\n"
    }.mkString
    val withoutTables = replaceOnce(ExampleText, "  tables:\n" + tablesBlock, "")
    assertEquals(errorPaths(DynamoDbConfig.from, withoutTables), Vector("dynamodb.tables"))
    val scalarTables = replaceOnce(ExampleText, "  tables:\n" + tablesBlock, "  tables: \"x\"\n")
    assertEquals(errorPaths(DynamoDbConfig.from, scalarTables), Vector("dynamodb.tables"))
  }

  test("dynamodb: two logical tables may not resolve to one physical table") {
    val shared = Env + ("SCHOLARCHAIN_DDB_EVIDENCE_BUNDLE_TABLE" -> "dummy-query-session")
    val es = DynamoDbConfig.from(doc(ExampleText, shared)).swap.getOrElse(fail("accepted"))
    assertEquals(es.map(_.path), Vector("dynamodb.tables"))
    assert(es.head.message.contains("querySession, evidenceBundle"), es.head.message)
    assert(!es.head.message.contains("dummy-query-session"), "error leaks a table name")
  }

  test("dynamodb: querySessionTtlSeconds is within 3600..34560000") {
    checkRange[DynamoDbConfig](
      DynamoDbConfig.from,
      "  querySessionTtlSeconds: ",
      "86400",
      "dynamodb.querySessionTtlSeconds",
      _.querySessionTtlSeconds.toLong,
      Seq(3600L, 3601L, 34559999L, 34560000L),
      Seq("3599", "0", "-3600", "34560001", "1h")
    )
  }

  // ---- storageRuntime -------------------------------------------------------------------------

  test("storageRuntime: the example loads every value") {
    val r = ok(StorageRuntimeConfig.from, ExampleText)
    assertEquals(
      r,
      StorageRuntimeConfig(
        StorageRetryConfig(5, 100L, 5000L, 60000L),
        100000,
        100000,
        100,
        StorageHttpConfig(50, 2000, 30000, 10000, 600000L, 60000, 20000)
      )
    )
  }

  test("storageRuntime: retry.maxAttempts is within 1..10") {
    checkRange[StorageRuntimeConfig](
      StorageRuntimeConfig.from,
      "    maxAttempts: ",
      "5",
      "storageRuntime.retry.maxAttempts",
      _.retry.maxAttempts.toLong,
      Seq(1L, 2L, 9L, 10L),
      Seq("0", "11", "-1")
    )
  }

  test("storageRuntime: retry.baseDelayMs is positive and at most maxDelayMs") {
    checkRange[StorageRuntimeConfig](
      StorageRuntimeConfig.from,
      "    baseDelayMs: ",
      "100",
      "storageRuntime.retry.baseDelayMs",
      _.retry.baseDelayMs,
      Seq(1L, 2L, 4999L, 5000L),
      Seq("0", "-1", "5001", "30001")
    )
    val es = StorageRuntimeConfig
      .from(doc(replaceOnce(ExampleText, "    baseDelayMs: 100\n", "    baseDelayMs: 5001\n")))
      .swap
      .getOrElse(fail("accepted"))
    assert(es.head.message.contains("maxDelayMs"), es.head.message)
  }

  test("storageRuntime: retry.maxDelayMs is at most 30000 and at least baseDelayMs") {
    checkRange[StorageRuntimeConfig](
      StorageRuntimeConfig.from,
      "    maxDelayMs: ",
      "5000",
      "storageRuntime.retry.maxDelayMs",
      _.retry.maxDelayMs,
      Seq(100L, 101L, 29999L, 30000L),
      Seq("30001", "0", "-1")
    )
    // Just below baseDelayMs (100): the ordering rule reports at baseDelayMs.
    val below = replaceOnce(ExampleText, "    maxDelayMs: 5000\n", "    maxDelayMs: 99\n")
    assertEquals(
      errorPaths(StorageRuntimeConfig.from, below),
      Vector("storageRuntime.retry.baseDelayMs")
    )
  }

  test("storageRuntime: retry.maxElapsedMs is within 1..300000") {
    checkRange[StorageRuntimeConfig](
      StorageRuntimeConfig.from,
      "    maxElapsedMs: ",
      "60000",
      "storageRuntime.retry.maxElapsedMs",
      _.retry.maxElapsedMs,
      Seq(1L, 2L, 299999L, 300000L),
      Seq("0", "300001", "-1")
    )
  }

  test("storageRuntime: load.maxRecords is positive") {
    checkRange[StorageRuntimeConfig](
      StorageRuntimeConfig.from,
      "    maxRecords: ",
      "100000",
      "storageRuntime.load.maxRecords",
      _.loadMaxRecords.toLong,
      Seq(1L, 2L, 999999999L),
      Seq("0", "-1", "1e5"),
      parentLine = "  load:\n"
    )
  }

  test("storageRuntime: neptune.csvRowsPerFile is within 1..500000") {
    checkRange[StorageRuntimeConfig](
      StorageRuntimeConfig.from,
      "    csvRowsPerFile: ",
      "100000",
      "storageRuntime.neptune.csvRowsPerFile",
      _.neptuneCsvRowsPerFile.toLong,
      Seq(1L, 2L, 499999L, 500000L),
      Seq("0", "500001"),
      parentLine = "  neptune:\n"
    )
  }

  test("storageRuntime: metrics.rankingDepth is within 1..10000") {
    checkRange[StorageRuntimeConfig](
      StorageRuntimeConfig.from,
      "    rankingDepth: ",
      "100",
      "storageRuntime.metrics.rankingDepth",
      _.metricsRankingDepth.toLong,
      Seq(1L, 2L, 9999L, 10000L),
      Seq("0", "10001"),
      parentLine = "  metrics:\n"
    )
  }

  // ---- storageRuntime.http --------------------------------------------------------------------

  private val HttpSection: String =
    """  # Storage HTTP client pool and SDK call bounds; every key is required.
      |  http:
      |    maxConnections: 50
      |    connectionTimeoutMs: 2000
      |    socketTimeoutMs: 30000
      |    connectionAcquisitionTimeoutMs: 10000
      |    connectionTimeToLiveMs: 600000
      |    apiCallTimeoutMs: 60000
      |    apiCallAttemptTimeoutMs: 20000
      |""".stripMargin

  private val HttpKeys: Vector[String] = Vector(
    "maxConnections",
    "connectionTimeoutMs",
    "socketTimeoutMs",
    "connectionAcquisitionTimeoutMs",
    "connectionTimeToLiveMs",
    "apiCallTimeoutMs",
    "apiCallAttemptTimeoutMs"
  )

  test("storageRuntime.http: the example loads every value") {
    assertEquals(
      ok(StorageHttpConfig.from, ExampleText),
      StorageHttpConfig(
        maxConnections = 50,
        connectionTimeoutMs = 2000,
        socketTimeoutMs = 30000,
        connectionAcquisitionTimeoutMs = 10000,
        connectionTimeToLiveMs = 600000L,
        apiCallTimeoutMs = 60000,
        apiCallAttemptTimeoutMs = 20000
      )
    )
    assertEquals(
      ok(StorageRuntimeConfig.from, ExampleText).http,
      ok(StorageHttpConfig.from, ExampleText)
    )
  }

  test("storageRuntime.http: maxConnections is within 1..200") {
    checkRange[StorageHttpConfig](
      StorageHttpConfig.from,
      "    maxConnections: ",
      "50",
      "storageRuntime.http.maxConnections",
      _.maxConnections.toLong,
      Seq(1L, 2L, 199L, 200L),
      Seq("0", "201", "-1", "1.5")
    )
  }

  test("storageRuntime.http: connectionTimeoutMs is within 1..30000") {
    checkRange[StorageHttpConfig](
      StorageHttpConfig.from,
      "    connectionTimeoutMs: ",
      "2000",
      "storageRuntime.http.connectionTimeoutMs",
      _.connectionTimeoutMs.toLong,
      Seq(1L, 2L, 29999L, 30000L),
      Seq("0", "30001", "-1", "2s")
    )
  }

  test("storageRuntime.http: socketTimeoutMs is within 1..300000") {
    checkRange[StorageHttpConfig](
      StorageHttpConfig.from,
      "    socketTimeoutMs: ",
      "30000",
      "storageRuntime.http.socketTimeoutMs",
      _.socketTimeoutMs.toLong,
      Seq(1L, 2L, 299999L, 300000L),
      Seq("0", "300001", "-1")
    )
  }

  test("storageRuntime.http: connectionAcquisitionTimeoutMs is within 1..60000") {
    checkRange[StorageHttpConfig](
      StorageHttpConfig.from,
      "    connectionAcquisitionTimeoutMs: ",
      "10000",
      "storageRuntime.http.connectionAcquisitionTimeoutMs",
      _.connectionAcquisitionTimeoutMs.toLong,
      Seq(1L, 2L, 59999L, 60000L),
      Seq("0", "60001", "-1")
    )
  }

  test("storageRuntime.http: connectionTimeToLiveMs is within 1..3600000") {
    checkRange[StorageHttpConfig](
      StorageHttpConfig.from,
      "    connectionTimeToLiveMs: ",
      "600000",
      "storageRuntime.http.connectionTimeToLiveMs",
      _.connectionTimeToLiveMs,
      Seq(1L, 2L, 3599999L, 3600000L),
      Seq("0", "3600001", "-1", "10m")
    )
  }

  test(
    "storageRuntime.http: apiCallTimeoutMs is within 1..300000 and at least the attempt timeout"
  ) {
    checkRange[StorageHttpConfig](
      StorageHttpConfig.from,
      "    apiCallTimeoutMs: ",
      "60000",
      "storageRuntime.http.apiCallTimeoutMs",
      _.apiCallTimeoutMs.toLong,
      Seq(20000L, 20001L, 299999L, 300000L),
      Seq("0", "300001", "-1")
    )
    // Just below apiCallAttemptTimeoutMs (20000): the ordering rule reports at the attempt key.
    val below =
      replaceOnce(ExampleText, "    apiCallTimeoutMs: 60000\n", "    apiCallTimeoutMs: 19999\n")
    assertEquals(
      errorPaths(StorageHttpConfig.from, below),
      Vector("storageRuntime.http.apiCallAttemptTimeoutMs")
    )
  }

  test("storageRuntime.http: apiCallAttemptTimeoutMs is positive and at most apiCallTimeoutMs") {
    checkRange[StorageHttpConfig](
      StorageHttpConfig.from,
      "    apiCallAttemptTimeoutMs: ",
      "20000",
      "storageRuntime.http.apiCallAttemptTimeoutMs",
      _.apiCallAttemptTimeoutMs.toLong,
      Seq(1L, 2L, 59999L, 60000L),
      Seq("0", "-1", "60001", "300000", "300001")
    )
    val es = StorageHttpConfig
      .from(
        doc(
          replaceOnce(
            ExampleText,
            "    apiCallAttemptTimeoutMs: 20000\n",
            "    apiCallAttemptTimeoutMs: 60001\n"
          )
        )
      )
      .swap
      .getOrElse(fail("accepted"))
    assertEquals(es.size, 1)
    assert(es.head.message.contains("apiCallTimeoutMs"), es.head.message)
    // Equal timeouts are allowed: one attempt may use the whole call budget.
    val equal = replaceOnce(
      ExampleText,
      "    apiCallAttemptTimeoutMs: 20000\n",
      "    apiCallAttemptTimeoutMs: 60000\n"
    )
    assertEquals(ok(StorageHttpConfig.from, equal).apiCallAttemptTimeoutMs, 60000)
  }

  test("storageRuntime.http: a missing section is an error for every key, never a default") {
    val missing = replaceOnce(ExampleText, HttpSection, "")
    assertEquals(
      errorPaths(StorageHttpConfig.from, missing),
      HttpKeys.map(k => s"storageRuntime.http.$k")
    )
    assertEquals(
      errorPaths(StorageRuntimeConfig.from, missing),
      HttpKeys.map(k => s"storageRuntime.http.$k")
    )
    assertEquals(
      errorPaths(ScholarChainConfig.from, missing),
      HttpKeys.map(k => s"storageRuntime.http.$k")
    )
  }

  test("storageRuntime.http: each missing key is reported at its own path") {
    HttpKeys.foreach { k =>
      val line = HttpSection.linesIterator.find(_.trim.startsWith(s"$k:")).get + "\n"
      assertEquals(
        errorPaths(StorageRuntimeConfig.from, replaceOnce(ExampleText, line, "")),
        Vector(s"storageRuntime.http.$k"),
        k
      )
    }
  }

  // ---- whole configuration --------------------------------------------------------------------

  test("ScholarChainConfig wires dynamodb and storageRuntime and reports their errors") {
    val c = ScholarChainConfig.from(doc(ExampleText)).fold(es => fail(es.toString), identity)
    assertEquals(c.dynamodb, ok(DynamoDbConfig.from, ExampleText))
    assertEquals(c.storageRuntime, ok(StorageRuntimeConfig.from, ExampleText))
    assertEquals(c.s3Vectors, ok(S3VectorsConfig.from, ExampleText))
    assertEquals(c.s3Vectors.distanceMetric, VectorDistanceMetric.Cosine)
    assertEquals(
      (c.s3Vectors.dimension, c.s3Vectors.putBatchSize, c.s3Vectors.maxTopK),
      (1024, 500, 100)
    )
    val broken = replaceOnce(
      replaceOnce(
        ExampleText,
        "  querySessionTtlSeconds: 86400\n",
        "  querySessionTtlSeconds: 1\n"
      ),
      "    rankingDepth: 100\n",
      "    rankingDepth: 0\n"
    )
    assertEquals(
      errorPaths(ScholarChainConfig.from, broken),
      Vector("dynamodb.querySessionTtlSeconds", "storageRuntime.metrics.rankingDepth")
    )
  }
}
