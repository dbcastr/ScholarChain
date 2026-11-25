package scholarchain.storage.cli

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}

import scholarchain.core.config.{ConfigLoader, ScholarChainConfig}
import scholarchain.core.ids.{ContentHash, Hashing}
import scholarchain.core.json.CoreJson
import scholarchain.core.model.{
  CanonicalResearcher,
  CollaborationMetric,
  GraphNodeType,
  MatchDecision,
  MatchEntityKind,
  MatchOutcome,
  Provenance,
  RunManifest
}
import scholarchain.storage.{ConfigFixture, StorageFixtures, StoragePorts}
import scholarchain.storage.common.{Retrier, RetryPolicy, StorageError}
import scholarchain.storage.dynamodb.{
  ArtifactRecord,
  ArtifactRegistryRepository,
  InMemoryDynamoStore,
  LogicalTable,
  ResearcherNameIndex
}
import scholarchain.storage.embedding.EmbeddingFixtures
import scholarchain.storage.loaders.{EmbeddedUnit, EmbeddedUnitFile, MetricsReader}
import scholarchain.storage.neptune.{
  BulkLoadRequest,
  InMemoryNeptuneBulkLoader,
  LoadDiagnostics,
  LoadStatus,
  NeptuneBulkLoader,
  PlannedRowFixture
}
import scholarchain.storage.rows.{LoadExportFixture, SparkLoadExport}
import scholarchain.storage.s3.{InMemoryObjectStore, S3Layout, S3Location}
import scholarchain.storage.vectors.{InMemoryVectorStore, VectorIndexCatalog}

/**
 * Feature tests of the storage loader entry points ([[LoaderCli]]), entirely on the in-memory
 * fakes: argument parsing and usage errors, configuration loading through `core` ConfigLoader from
 * `SCHOLARCHAIN_CONFIG_FILE`, each loader's happy path and idempotent rerun, provenance rejection,
 * the Neptune poll bounds, and every exit code.
 */
class LoaderCliSuite extends munit.FunSuite {
  import StorageFixtures.*

  private val cfg: ScholarChainConfig = ConfigFixture.config

  /** The storage test configuration, written to a file so the real loader path reads it. */
  private lazy val configFile: Path = {
    val in = getClass.getResourceAsStream("/scholarchain/storage/storage-config-v1.yaml")
    val text =
      try in.readAllBytes()
      finally in.close()
    val f = Files.createTempFile("storage-loader-config", ".yaml")
    f.toFile.deleteOnExit()
    Files.write(f, text)
  }

  private def env: Map[String, String] =
    ConfigFixture.env + (ConfigLoader.ConfigFileEnvVar -> configFile.toString)

  /** A bulk loader whose jobs report IN_PROGRESS for `inProgressPolls` polls, then `terminal`. */
  final class ScriptedBulkLoader(var inProgressPolls: Int, var terminal: LoadStatus)
      extends NeptuneBulkLoader {
    val inner = new InMemoryNeptuneBulkLoader(64)
    val polls = scala.collection.mutable.Map.empty[String, Int]
    def submitted: Vector[BulkLoadRequest] = inner.submitted
    def start(request: BulkLoadRequest): Either[StorageError, String] = inner.start(request)

    /** Per-job status scripts (poll n gets element n-1, the last repeats); overrides the above. */
    var scripted: Map[String, Vector[LoadStatus]] = Map.empty

    /** Per-job loader details; a job without an entry gets the trait's status-only default. */
    var details: Map[String, LoadDiagnostics] = Map.empty
    var detailsFailure: Option[StorageError] = None
    val detailRequests = scala.collection.mutable.ArrayBuffer.empty[(String, Int)]
    def status(loadId: String): Either[StorageError, LoadStatus] =
      inner.status(loadId).map { _ =>
        val n = polls.getOrElse(loadId, 0) + 1
        polls.update(loadId, n)
        scripted.get(loadId) match {
          case Some(script) => script(math.min(n, script.size) - 1)
          case None => if (n <= inProgressPolls) LoadStatus.InProgress else terminal
        }
      }
    override def diagnostics(loadId: String, maxErrors: Int)
        : Either[StorageError, LoadDiagnostics] = {
      detailRequests += (loadId -> maxErrors)
      detailsFailure match {
        case Some(e) => Left(e)
        case None =>
          details.get(loadId).map(Right(_)).getOrElse(super.diagnostics(loadId, maxErrors))
      }
    }
  }

  class Rt extends LoaderRuntime {
    val fakeClock = new FakeClock(1000000L)
    val recording = new RecordingSleeper(fakeClock)
    val objects = new InMemoryObjectStore(buckets)
    val dynamo = new InMemoryDynamoStore
    val vectors = new InMemoryVectorStore(Set(vectorBucket))
    val bulk = new ScriptedBulkLoader(1, LoadStatus.Completed)
    var portsClosed = 0
    var bulkOpened = 0
    var failPorts: Option[String] = None
    def clock: FakeClock = fakeClock
    def sleeper: RecordingSleeper = recording
    def jitter(): Double = 0.5
    def openPorts(config: ScholarChainConfig): Either[String, (StoragePorts, AutoCloseable)] =
      failPorts.toLeft((
        StoragePorts(objects, dynamo, vectors),
        new AutoCloseable { def close(): Unit = portsClosed += 1 }
      ))
    def openBulkLoader(config: ScholarChainConfig)
        : Either[String, (NeptuneBulkLoader, AutoCloseable)] = {
      bulkOpened += 1
      Right((bulk, new AutoCloseable { def close(): Unit = () }))
    }
    val retrier =
      new Retrier(RetryPolicy.of(2, 1L, 2L, 100L).toOption.get, clock, sleeper, () => 0.5)
  }

  final case class Result(code: Int, out: Vector[String], err: Vector[String]) {
    def summary: ujson.Obj = ujson.read(out.last).obj
    def long(k: String): Long = summary(k).num.toLong
    def details: ujson.Obj = summary("details").obj
  }

  private def cli(rt: Rt, e: Map[String, String], args: String*): Result = {
    val out = Vector.newBuilder[String]
    val err = Vector.newBuilder[String]
    val code = LoaderCli.run(args.toVector, e, rt, out += _, err += _)
    val r = Result(code, out.result(), err.result())
    assertEquals(r.out.size, 1, s"exactly one summary line: ${r.out}")
    assertEquals(r.summary("exitCode").num.toInt, code)
    assertEquals(r.summary("schemaVersion").str, LoaderSummary.SchemaVersion)
    assertEquals(r.summary("status").str, if (code == 0) "OK" else "FAILED")
    // No configured secret-like value (role ARN, account ID) is ever printed.
    (r.out ++ r.err).foreach { line =>
      assert(!line.contains("configured-loader"), line)
      assert(!line.contains("123456789012"), line)
    }
    r
  }

  private def run(rt: Rt, args: String*): Result = cli(rt, env, args: _*)

  private val sparkDir = S3Location("graph-bucket", s"graph/spark/run=$GraphRun/")
  private val sparkUri = sparkDir.uri

  private def writeExport(rt: Rt, files: Map[String, Array[Byte]]): Unit =
    LoadExportFixture.writeS3(rt.objects, sparkDir, files)

  /** A one-partition load export of the given datasets, with its manifest and anchor. */
  private def customExport(datasets: Vector[(String, Vector[ujson.Value])]) = {
    val files = Map.newBuilder[String, Array[Byte]]
    val byName = ujson.Obj()
    datasets.foreach { case (name, rows) =>
      val path = s"load-exports/$name"
      val parts =
        if (rows.isEmpty) Vector.empty
        else {
          val bytes = LoadExportFixture.gzip(rows.map(r => ujson.write(r) + "\n").mkString)
          val file = s"$path/part-00000.jsonl.gz"
          files += file -> bytes
          Vector(ujson.Obj(
            "path" -> file,
            "recordCount" -> rows.size,
            "bytes" -> bytes.length,
            "sha256" -> Hashing.sha256Hex(bytes)
          ))
        }
      byName(name) = ujson.Obj(
        "schemaVersion" -> SparkLoadExport.DatasetSchemas(name),
        "path" -> path,
        "recordCount" -> rows.size,
        "files" -> ujson.Arr.from(parts)
      )
    }
    val manifest = ujson.write(
      ujson.Obj(
        "schemaVersion" -> SparkLoadExport.SchemaVersion,
        "runId" -> GraphRun,
        "format" -> "jsonl-gzip",
        "pathsRelativeTo" -> "runDirectory",
        "datasets" -> byName
      ),
      indent = 2
    ).getBytes(StandardCharsets.UTF_8)
    files.result() + (SparkLoadExport.ManifestPath -> manifest) +
      (SparkLoadExport.AnalyticsManifestPath ->
        LoadExportFixture.analyticsManifest(GraphRun, manifest))
  }

  private def withoutProvenance(v: ujson.Value): ujson.Value = {
    val o = ujson.Obj.from(v.obj.toVector)
    o.value.remove("provenance")
    o
  }

  private def rejectsReport(rt: Rt, run: String, target: String): Option[String] =
    rt.objects.get(new S3Layout(storageConfig).rejects(run, target).toOption.get).toOption
      .flatten.map(_.text)

  private def neptuneArgs(extra: String*): Vector[String] =
    Vector(
      "neptune-load",
      "--graph-run-id",
      GraphRun,
      "--graph-run-dir",
      sparkUri,
      "--max-rejects",
      "1000",
      "--max-wait-seconds",
      "60",
      "--poll-interval-seconds",
      "5"
    ) ++ extra

  // ---- arguments and usage ----------------------------------------------------------------------

  test("usage errors exit 2 before configuration is read and before anything is touched") {
    val rt = new Rt
    val noConfig = Map.empty[String, String]
    val cases: Vector[(Seq[String], String)] = Vector(
      Seq() -> "no command given",
      Seq("load-everything") -> "unknown command",
      Seq("metrics-load", "--graph-run-dir", sparkUri, "--max-rejects", "0") -> "--graph-run-id",
      Seq(
        "metrics-load",
        "--graph-run-id",
        "run-123",
        "--graph-run-dir",
        sparkUri,
        "--max-rejects",
        "0"
      ) -> "not a run ID",
      Seq(
        "metrics-load",
        "--graph-run-id",
        GraphRun,
        "--graph-run-dir",
        sparkUri,
        "--max-rejects",
        "-1"
      ) -> "--max-rejects",
      Seq(
        "metrics-load",
        "--graph-run-id",
        GraphRun,
        "--graph-run-dir",
        sparkUri,
        "--max-rejects",
        "0",
        "--bogus",
        "x"
      ) -> "unknown flag --bogus",
      Seq("metrics-load", "--graph-run-id", GraphRun, "--graph-run-id", GraphRun) -> "given twice",
      Seq("metrics-load", "--graph-run-id") -> "needs a value",
      Seq("metrics-load", "stray") -> "unexpected argument",
      Seq(
        "neptune-load",
        "--graph-run-id",
        GraphRun,
        "--graph-run-dir",
        sparkUri,
        "--max-rejects",
        "0",
        "--max-wait-seconds",
        "10",
        "--poll-interval-seconds",
        "11"
      ) -> "must not exceed",
      Seq(
        "neptune-load",
        "--graph-run-id",
        GraphRun,
        "--graph-run-dir",
        sparkUri,
        "--max-rejects",
        "0",
        "--max-wait-seconds",
        "86401",
        "--poll-interval-seconds",
        "1"
      ) -> "--max-wait-seconds",
      Seq(
        "name-index-load",
        "--er-run-id",
        GraphRun,
        "--er-run-dir",
        "s3://x/y/",
        "--max-rejects",
        "0",
        "--max-ids-per-list",
        "1001"
      ) -> "--max-ids-per-list",
      Seq(
        "name-index-load",
        "--er-run-id",
        GraphRun,
        "--er-run-dir",
        "s3://x/y/",
        "--max-rejects",
        "0",
        "--max-ids-per-list",
        "5",
        "--graph-run-id",
        GraphRun
      ) -> "together",
      Seq("vector-load", "--run-id", GraphRun, "--max-rejects", "0") -> "--input-dir"
    )
    cases.foreach { case (args, expected) =>
      val r = cli(rt, noConfig, args: _*)
      assertEquals(r.code, ExitCodes.Usage, args.toString)
      assert(r.summary("error").str.contains(expected), s"$args -> ${r.summary("error")}")
      assert(r.err.nonEmpty)
    }
    assertEquals((rt.objects.writeCount, rt.dynamo.writeCount, rt.dynamo.callCount), (0, 0, 0))
    assertEquals(rt.portsClosed, 0, "no port was opened for a usage error")
  }

  test("run directories are checked against the configured buckets and the run ID (exit 2)") {
    val rt = new Rt
    Vector(
      s"s3://curated-bucket/graph/spark/run=$GraphRun/",
      s"s3://graph-bucket/graph/spark/run=$OtherRun/",
      s"s3://graph-bucket/graph/spark/run=$GraphRun",
      "not-a-uri"
    ).foreach { uri =>
      val r = run(
        rt,
        "metrics-load",
        "--graph-run-id",
        GraphRun,
        "--graph-run-dir",
        uri,
        "--max-rejects",
        "0"
      )
      assertEquals(r.code, ExitCodes.Usage, uri)
      assert(r.summary("error").str.contains("--graph-run-dir"), r.summary("error").str)
    }
    val v = run(
      rt,
      "vector-load",
      "--run-id",
      GraphRun,
      "--input-dir",
      s"s3://rag-bucket/semantic-context/researcher-profile-v1/run=$GraphRun/",
      "--max-rejects",
      "0"
    )
    assertEquals(v.code, ExitCodes.Usage)
    assertEquals(rt.dynamo.writeCount, 0)
  }

  // ---- configuration -----------------------------------------------------------------------------

  test("configuration comes only from SCHOLARCHAIN_CONFIG_FILE and SCHOLARCHAIN_* (exit 3)") {
    val rt = new Rt
    val args = Seq(
      "metrics-load",
      "--graph-run-id",
      GraphRun,
      "--graph-run-dir",
      sparkUri,
      "--max-rejects",
      "0"
    )
    val none = cli(rt, ConfigFixture.env, args: _*)
    assertEquals(none.code, ExitCodes.Configuration)
    assert(none.summary("error").str.contains(ConfigLoader.ConfigFileEnvVar))
    // An unset placeholder variable is named, never defaulted; its would-be value is not printed.
    val missing = cli(rt, env - "SCHOLARCHAIN_NEPTUNE_BULK_LOAD_ROLE_ARN", args: _*)
    assertEquals(missing.code, ExitCodes.Configuration)
    assert(missing.summary("error").str.contains("SCHOLARCHAIN_NEPTUNE_BULK_LOAD_ROLE_ARN"))
    val unreadable =
      cli(rt, env + (ConfigLoader.ConfigFileEnvVar -> "/nonexistent/x.yaml"), args: _*)
    assertEquals(unreadable.code, ExitCodes.Configuration)
    rt.failPorts = Some("region 'x' is malformed")
    assertEquals(run(rt, args: _*).code, ExitCodes.Configuration)
    assertEquals((rt.objects.writeCount, rt.dynamo.callCount), (0, 0))
  }

  // ---- metrics-load ------------------------------------------------------------------------------

  test("metrics-load: loads the verified export, reruns idempotently, closes its clients") {
    val rt = new Rt
    writeExport(rt, LoadExportFixture.build().all)
    val args = Seq(
      "metrics-load",
      "--graph-run-id",
      GraphRun,
      "--graph-run-dir",
      sparkUri,
      "--max-rejects",
      "0"
    )
    val first = run(rt, args: _*)
    assertEquals(first.code, ExitCodes.Ok, first.err.toString)
    assertEquals(first.summary("runId").str, GraphRun)
    assertEquals(first.details("metricItemsCreated").num.toInt, 5)
    assert(first.long("loaded") > 5L)
    assertEquals((first.long("skipped"), first.long("rejected")), (0L, 0L))
    // The write bound (min(8, storageRuntime.http.maxConnections = 6)) and the DynamoDB calls:
    // one put per created item, no retry, no throttle.
    val calls = first.details("storeCalls").obj
    assertEquals(calls("writeConcurrency").num.toInt, 6)
    assertEquals(calls("calls").num.toLong, first.long("loaded"))
    assertEquals((calls("retries").num.toLong, calls("throttled").num.toLong), (0L, 0L))
    val reader = new MetricsReader(rt.dynamo, rt.retrier, cfg.storageRuntime.metricsRankingDepth)
    assertEquals(
      reader.topK(GraphRun, Window, MetricVersion, CollaborationMetric.PublicationCount, 2)
        .map(_.map(_.rank)),
      Right(Vector(1, 2))
    )
    val writes = rt.dynamo.writeCount
    val again = run(rt, args: _*)
    assertEquals(again.code, ExitCodes.Ok)
    assertEquals(again.long("loaded"), 0L)
    assertEquals(again.long("skipped"), first.long("loaded"))
    assertEquals(rt.dynamo.writeCount, writes, "a rerun writes nothing")
    assertEquals(rejectsReport(rt, GraphRun, "dynamodb-researcher-metrics"), Some(""))
    assertEquals(rt.portsClosed, 2)
  }

  test(
    "metrics-load: rejects over --max-rejects refuse the load before any DynamoDB write (exit 4)"
  ) {
    val rt = new Rt
    val good = LoadExportFixture.metricRows
    val rows = good.take(3) :+ withoutProvenance(good(3))
    writeExport(rt, customExport(Vector("researcher-metrics" -> rows)))
    val args = Seq("metrics-load", "--graph-run-id", GraphRun, "--graph-run-dir", sparkUri)
    val reader = new MetricsReader(rt.dynamo, rt.retrier, cfg.storageRuntime.metricsRankingDepth)
    def topK = reader.topK(GraphRun, Window, MetricVersion, CollaborationMetric.PublicationCount, 2)
    val strict = run(rt, args ++ Seq("--max-rejects", "0"): _*)
    assertEquals(strict.code, ExitCodes.Input)
    // No metric item and no ranking item: a failed run leaves nothing behind in the table.
    assertEquals(rt.dynamo.itemCount(LogicalTable.ResearcherMetricCache), 0, "no item written")
    assertEquals(rt.dynamo.writeCount, 0, "the gate stops the load before DynamoDB")
    assertEquals(topK, Right(Vector.empty))
    assertEquals((strict.long("loaded"), strict.long("rejected")), (0L, 1L))
    assertEquals(strict.details("written").bool, false)
    assertEquals(strict.details("metricItemsPlanned").num.toInt, 3, "only rows with provenance")
    assertEquals(strict.details("rejectCodes")("MISSING_PROVENANCE").num.toInt, 1)
    assert(strict.summary("error").str.contains("--max-rejects 0"), strict.summary.render())
    // The rejects report is still written (as neptune-load, name-index-load and vector-load do).
    val report = rejectsReport(rt, GraphRun, "dynamodb-researcher-metrics").get
    assert(report.contains("MISSING_PROVENANCE"), report)
    // Within the bound the same run writes the valid rows and their rankings, and reports the reject.
    val tolerant = run(rt, args ++ Seq("--max-rejects", "1"): _*)
    assertEquals(tolerant.code, ExitCodes.Ok, tolerant.err.toString)
    assertEquals(tolerant.details("written").bool, true)
    assertEquals(tolerant.details("metricItemsCreated").num.toInt, 3)
    assert(tolerant.details("rankingItemsCreated").num.toInt > 0, tolerant.details.render())
    assertEquals(tolerant.long("rejected"), 1L)
    assertEquals(
      tolerant.long("loaded"),
      rt.dynamo.itemCount(LogicalTable.ResearcherMetricCache).toLong
    )
    assert(topK.exists(_.nonEmpty), topK.toString)
    assertEquals(rejectsReport(rt, GraphRun, "dynamodb-researcher-metrics"), Some(report))
    // A rerun within the bound writes nothing new.
    val writes = rt.dynamo.writeCount
    val again = run(rt, args ++ Seq("--max-rejects", "1"): _*)
    assertEquals(again.code, ExitCodes.Ok)
    assertEquals((again.long("loaded"), again.long("rejected")), (0L, 1L))
    assertEquals(rt.dynamo.writeCount, writes)
  }

  test("input contract violations exit 4; store failures exit 5") {
    val rt = new Rt
    val args = Seq(
      "metrics-load",
      "--graph-run-id",
      GraphRun,
      "--graph-run-dir",
      sparkUri,
      "--max-rejects",
      "0"
    )
    val missing = run(rt, args: _*)
    assertEquals(missing.code, ExitCodes.Input)
    assert(missing.summary("error").str.contains("LOAD_EXPORT_MISSING_MANIFEST"))
    // An export of another run under this run's directory is refused whole.
    writeExport(rt, LoadExportFixture.build(OtherRun).all)
    assertEquals(run(rt, args: _*).code, ExitCodes.Input)
    assertEquals(rt.dynamo.writeCount, 0)

    val rt2 = new Rt
    writeExport(rt2, LoadExportFixture.build().all)
    rt2.dynamo.injectFailures(Vector.fill(20)(StorageError.Throttled("slow")): _*)
    val throttled = run(rt2, args: _*)
    assertEquals(throttled.code, ExitCodes.Store)
    assert(throttled.summary("error").str.contains("THROTTLED"))
    val rt3 = new Rt
    writeExport(rt3, LoadExportFixture.build().all)
    rt3.dynamo.injectFailures(StorageError.AccessDenied("no"))
    assertEquals(run(rt3, args: _*).code, ExitCodes.Store)
  }

  // ---- neptune-load ------------------------------------------------------------------------------

  test("neptune-load: submits from config, polls to LOAD_COMPLETED, reruns without resubmitting") {
    val rt = new Rt
    writeExport(rt, LoadExportFixture.build().all)
    rt.bulk.inProgressPolls = 2
    val first = run(rt, neptuneArgs(): _*)
    assertEquals(first.code, ExitCodes.Ok, first.err.toString)
    assertEquals(first.details("vertexLoad")("state").str, "SUBMITTED")
    assertEquals(first.details("relationshipLoad")("state").str, "SUBMITTED")
    assertEquals(first.details("clusterKey").str, "writer")
    assert(first.details("filesCreated").num > 0)
    assert(first.long("loaded") > 0L)
    assertEquals(first.details("pollRounds").num.toInt, 3)
    assertEquals(rt.sleeper.slept.toVector, Vector(5000L, 5000L))
    val sent = rt.bulk.submitted
    assertEquals(sent.size, 2)
    assertEquals(
      (sent.head.iamRoleArn, sent.head.region, sent.head.parallelism.wire),
      (cfg.neptune.bulkLoadRoleArn, "us-east-1", "HIGH")
    )
    assert(sent.head.toJson.contains("\"format\":\"opencypher\""))
    assert(sent.forall(_.source.startsWith(s"s3://graph-bucket/graph/neptune-load/run=$GraphRun/")))
    assertEquals(sent(1).dependencies.size, 1, "relationships wait for the vertex load")

    val objects = rt.objects.writeCount
    val again = run(rt, neptuneArgs(): _*)
    assertEquals(again.code, ExitCodes.Ok)
    assertEquals(again.details("vertexLoad")("state").str, "ALREADY_SUBMITTED")
    assertEquals(again.details("filesCreated").num.toInt, 0)
    assertEquals(rt.bulk.submitted.size, 2, "a rerun never resubmits")
    assertEquals(rt.objects.writeCount, objects + 0, "files and rejects report already present")
  }

  test("neptune-load: LOAD_FAILED exits 6; a timeout exits 7 and a rerun resumes polling") {
    val failed = new Rt
    writeExport(failed, LoadExportFixture.build().all)
    failed.bulk.terminal = LoadStatus.Failed("LOAD_FAILED")
    val f = run(failed, neptuneArgs(): _*)
    assertEquals(f.code, ExitCodes.NeptuneLoadFailed)
    assert(f.summary("error").str.contains("LOAD_FAILED"))
    assertEquals(f.long("loaded"), 0L)

    val slow = new Rt
    writeExport(slow, LoadExportFixture.build().all)
    slow.bulk.inProgressPolls = 1000
    val args = neptuneArgs().dropRight(4) ++
      Vector("--max-wait-seconds", "12", "--poll-interval-seconds", "5")
    val t = run(slow, args: _*)
    assertEquals(t.code, ExitCodes.NeptuneLoadTimeout)
    // The pinned wording: polling resumes only for the same graph run; the lock refuses others.
    val timeoutText = t.summary("error").str
    assert(
      timeoutText.contains("only a rerun with the same --graph-run-id resumes polling"),
      timeoutText
    )
    assert(timeoutText.contains("a different graph run gets CONFLICT (exit 8)"), timeoutText)
    assert(!timeoutText.contains("a rerun polls them again"), timeoutText)
    // Bounded: polls at 0, 5 and 10 s, never past 12 s.
    assertEquals(slow.sleeper.slept.toVector, Vector(5000L, 5000L))
    assert(slow.clock.now - 1000000L <= 12000L)
    slow.bulk.inProgressPolls = 0
    val resumed = run(slow, args: _*)
    assertEquals(resumed.code, ExitCodes.Ok)
    assertEquals(resumed.details("vertexLoad")("state").str, "ALREADY_SUBMITTED")
    assertEquals(slow.bulk.submitted.size, 2)
  }

  private val loaderBucket = "graph-123456789012"
  private def loaderUri(file: String) =
    s"s3://$loaderBucket/graph/neptune-load/run=r/plan=p/nodes/$file"

  /**
   * The loader's payload for the p15-10k-06 vertex failure, with error messages that quote real
   * planned rows (an AuthorMention and a Researcher row, PlannedRowFixture), whose personal names
   * fall inside the old 120-code-point bound (work order 63).
   */
  private def cancelledPayload(loadId: String): ujson.Obj = ujson.Obj(
    "feedCount" -> ujson.Arr(ujson.Obj("LOAD_FAILED" -> 1), ujson.Obj("LOAD_NOT_STARTED" -> 6)),
    "overallStatus" -> ujson.Obj(
      "status" -> "LOAD_CANCELLED_DUE_TO_ERRORS",
      "totalRecords" -> 139941,
      "totalTimeSpent" -> 29,
      "insertErrors" -> 0,
      "parsingErrors" -> 1,
      "datatypeMismatchErrors" -> 0,
      "retryNumber" -> 0
    ),
    "failedFeeds" -> ujson.Arr(ujson.Obj(
      "fullUri" -> loaderUri("AuthorMention-00000.csv"),
      "status" -> "LOAD_FAILED"
    )),
    "errors" -> ujson.Obj(
      "errorLogs" -> ujson.Arr(
        ujson.Obj(
          "errorCode" -> "PARSING_ERROR",
          "errorMessage" ->
            ("Unable to parse record (role arn:aws:iam::123456789012:role/configured-loader): " +
              PlannedRowFixture.mention.line),
          "fileName" -> loaderUri("AuthorMention-00000.csv"),
          "recordNum" -> 4242
        ),
        ujson.Obj(
          "errorCode" -> "PARSING_ERROR",
          "errorMessage" ->
            (s"Unable to parse record in https://$loaderBucket.s3.us-east-1.amazonaws.com/" +
              s"graph/x.csv of account 123456789012 at line 17: " +
              PlannedRowFixture.researcher.line),
          "fileName" -> loaderUri("Researcher-00000.csv"),
          "recordNum" -> 17
        )
      )
    )
  )

  test(
    "neptune-load: a failed vertex load logs the loader's codes, counts and first errors, and the " +
      "dependent relationship load's final status; exit 6 is unchanged"
  ) {
    val rt = new Rt
    writeExport(rt, LoadExportFixture.build().all)
    val (vertex, rels) = ("load-00000001", "load-00000002")
    rt.bulk.scripted = Map(
      vertex -> Vector(LoadStatus.Failed("LOAD_CANCELLED_DUE_TO_ERRORS")),
      rels -> Vector(
        LoadStatus.InQueue,
        LoadStatus.Failed("LOAD_FAILED_BECAUSE_DEPENDENCY_NOT_SATISFIED")
      )
    )
    rt.bulk.details = Map(vertex ->
      LoadDiagnostics
        .fromPayload(vertex, cancelledPayload(vertex), 10)
        .fold(e => fail(e), identity))
    val r = run(rt, neptuneArgs(): _*)
    assertEquals(r.code, ExitCodes.NeptuneLoadFailed, r.err.mkString("\n"))
    val error = r.summary("error").str
    assert(error.startsWith(s"Neptune load $vertex: LOAD_CANCELLED_DUE_TO_ERRORS"), error)
    assert(error.contains("loader error codes: PARSING_ERROR"), error)
    // Details are requested for both jobs, with the bounded page size.
    assertEquals(rt.bulk.detailRequests.toVector, Vector(vertex -> 10, rels -> 10))
    // The dependent was still queued when the vertex failure was seen: one more poll settled it.
    assertEquals(rt.sleeper.slept.toVector, Vector(5000L))
    val err = r.err.mkString("\n")
    assert(
      err.contains(
        s"neptune-load: load $vertex status=LOAD_CANCELLED_DUE_TO_ERRORS totalRecords=139941 " +
          "totalTimeSpent=29.0 insertErrors=0 parsingErrors=1 datatypeMismatchErrors=0 " +
          "retryNumber=0"
      ),
      err
    )
    assert(err.contains("errorCodes=PARSING_ERROR"), err)
    assert(err.contains(s"load $vertex failed feed nodes/AuthorMention-00000.csv LOAD_FAILED"), err)
    val errorLines = r.err.filter(_.startsWith(s"neptune-load: load $vertex error "))
    assertEquals(
      errorLines,
      Vector(
        s"neptune-load: load $vertex error 1/2 code=PARSING_ERROR " +
          "file=nodes/AuthorMention-00000.csv record=4242 " +
          "message=\"Unable to parse record (role <arn>)\"",
        s"neptune-load: load $vertex error 2/2 code=PARSING_ERROR " +
          "file=nodes/Researcher-00000.csv record=17 " +
          "message=\"Unable to parse record in <url> of account <account> at line 17\""
      )
    )
    assert(err.contains(s"load $rels status=LOAD_FAILED_BECAUSE_DEPENDENCY_NOT_SATISFIED"), err)
    val diags = r.details("loadDiagnostics").arr.map(_.obj)
    assertEquals(diags.map(_("loadId").str).toVector, Vector(vertex, rels))
    assertEquals(diags.head("parsingErrors").num.toLong, 1L)
    assertEquals(diags.head("errorCodes").arr.map(_.str).toVector, Vector("PARSING_ERROR"))
    assertEquals(diags(1)("status").str, "LOAD_FAILED_BECAUSE_DEPENDENCY_NOT_SATISFIED")
    assertEquals(
      diags.head("errorLogs").arr.map(e => (e("file").str, e("recordNum").num.toLong)).toVector,
      Vector("nodes/AuthorMention-00000.csv" -> 4242L, "nodes/Researcher-00000.csv" -> 17L)
    )
    // No name, no field value of either row, no account ID, bucket, URL or role, in the logged
    // lines or in details.loadDiagnostics (work order 63).
    val logged = (errorLines :+ ujson.write(r.details("loadDiagnostics"))).mkString("\n")
    import PlannedRowFixture.{mention, researcher}
    PlannedRowFixture.Names.foreach(n => assert(!logged.contains(n), s"name '$n': $logged"))
    (mention.distinctiveValues(4) ++ researcher.distinctiveValues(4)).foreach { v =>
      assert(!logged.contains(v), s"field value '$v': $logged")
    }
    val values = (mention.fields ++ researcher.fields).filter(_.length >= 2).distinct
    diags.head("errorLogs").arr.map(_("errorMessage").str).foreach { m =>
      values.foreach(v => assert(!m.contains(v), s"'$v' in $m"))
    }
    assertEquals("""\b\d{12}\b""".r.findFirstIn(logged), None, logged)
    Seq(loaderBucket, "arn:aws", "https://", "amazonaws", "configured-loader").foreach { s =>
      assert(!logged.contains(s), s"'$s': $logged")
    }
    PlannedRowFixture.Names.foreach(n => assert(!r.out.last.contains(n), n))

    // A rerun submits nothing and reports the same loader errors again.
    val again = run(rt, neptuneArgs(): _*)
    assertEquals(again.code, ExitCodes.NeptuneLoadFailed)
    assertEquals(again.details("vertexLoad")("state").str, "ALREADY_SUBMITTED")
    assertEquals(rt.bulk.submitted.size, 2)
    assert(again.err.mkString("\n").contains("code=PARSING_ERROR"))
  }

  test("neptune-load: loader details that cannot be read are logged and never change exit 6") {
    val rt = new Rt
    writeExport(rt, LoadExportFixture.build().all)
    rt.bulk.terminal = LoadStatus.Failed("LOAD_CANCELLED_DUE_TO_ERRORS")
    rt.bulk.detailsFailure = Some(StorageError.AccessDenied("neptune-db:GetLoaderJobStatus"))
    val r = run(rt, neptuneArgs(): _*)
    assertEquals(r.code, ExitCodes.NeptuneLoadFailed)
    assertEquals(
      r.summary("error").str,
      "Neptune load load-00000001: LOAD_CANCELLED_DUE_TO_ERRORS"
    )
    assert(r.err.exists(_.contains("loader details of load-00000001 unavailable")), r.err.toString)
    assert(!r.details.value.contains("loadDiagnostics"))
    // Both jobs were already terminal: no settle wait.
    assertEquals(rt.sleeper.slept.toVector, Vector(5000L))
  }

  /**
   * A vertex load that fails on its first poll and a dependent relationship load that stays
   * LOAD_IN_QUEUE forever; both jobs have loader details, so every status call is a poll.
   */
  private def stuckDependent(maxWaitSeconds: Int): (Rt, Result, String) = {
    val rt = new Rt
    writeExport(rt, LoadExportFixture.build().all)
    val (vertex, rels) = ("load-00000001", "load-00000002")
    rt.bulk.scripted = Map(
      vertex -> Vector(LoadStatus.Failed("LOAD_CANCELLED_DUE_TO_ERRORS")),
      rels -> Vector(LoadStatus.InQueue)
    )
    rt.bulk.details = Map(
      vertex ->
        LoadDiagnostics.statusOnly(vertex, LoadStatus.Failed("LOAD_CANCELLED_DUE_TO_ERRORS")),
      rels -> LoadDiagnostics.statusOnly(rels, LoadStatus.InQueue)
    )
    val args = neptuneArgs().dropRight(4) ++
      Vector("--max-wait-seconds", maxWaitSeconds.toString, "--poll-interval-seconds", "5")
    val r = run(rt, args: _*)
    assertEquals(r.code, ExitCodes.NeptuneLoadFailed, r.err.mkString("\n"))
    assertEquals(r.summary("error").str, s"Neptune load $vertex: LOAD_CANCELLED_DUE_TO_ERRORS")
    assertEquals(rt.bulk.polls.get(vertex), Some(1), "a failed job is never polled again")
    assertEquals(rt.bulk.detailRequests.toVector, Vector(vertex -> 10, rels -> 10))
    (rt, r, rels)
  }

  test("neptune-load: settling a stuck dependent load never sleeps past --max-wait-seconds") {
    val (rt, r, rels) = stuckDependent(12)
    val slept = rt.sleeper.slept.toVector
    // The poll starts at the fake clock's origin; only the sleeper advances the clock.
    val reached = slept.scanLeft(0L)(_ + _)
    assert(reached.forall(_ <= 12000L), s"a sleep passed 12 s: $slept")
    assert(rt.clock.now - 1000000L <= 12000L)
    // Settle polls at 5 and 10 s; a third (to 15 s) would pass the bound.
    assertEquals(slept, Vector(5000L, 5000L))
    assertEquals(rt.bulk.polls.get(rels), Some(1 + 2), "first round plus 2 bounded settle polls")
    assertEquals(r.err.count(_.contains(s"waiting for the final status of $rels")), 2)
    assert(
      r.err.exists(_.contains(s"neptune-load: load $rels status=LOAD_IN_QUEUE")),
      r.err.mkString("\n")
    )
  }

  test("neptune-load: with a long max wait, a stuck dependent load gets at most 3 settle rounds") {
    val (rt, r, rels) = stuckDependent(3600)
    assertEquals(rt.sleeper.slept.toVector, Vector.fill(3)(5000L))
    assertEquals(
      rt.bulk.polls.get(rels),
      Some(1 + NeptuneLoadCommand.DependentSettleRounds),
      "first round plus at most DependentSettleRounds settle polls"
    )
    assertEquals(NeptuneLoadCommand.DependentSettleRounds, 3)
    assertEquals(r.err.count(_.contains(s"waiting for the final status of $rels")), 3)
  }

  test("neptune-load: rejects over --max-rejects stop before Neptune; provenance is required") {
    val rt = new Rt
    val datasets = LoadExportFixture.datasets.filter(d => SparkLoadExport.NeptuneDatasets(d._1))
      .map { case (name, _, rows) =>
        val extra = s"sc-researcher:er-v1:${Hashing.sha256Hex("extra".getBytes("UTF-8"))}"
        name ->
          (if (name == "graph-nodes")
             rows :+ withoutProvenance(nodeRow(node(extra, GraphNodeType.Researcher)))
           else rows)
      }
    writeExport(rt, customExport(datasets))
    val r = run(rt, neptuneArgs().updated(6, "0"): _*)
    assertEquals(r.code, ExitCodes.Input)
    assert(r.details("rejectCodes").obj.contains("MISSING_PROVENANCE"), r.details.render())
    assertEquals(r.details("submitted").bool, false)
    assertEquals((rt.bulk.submitted.size, rt.bulkOpened), (0, 0))
    assert(rejectsReport(rt, GraphRun, "neptune").exists(_.contains("MISSING_PROVENANCE")))
    assertEquals(rt.dynamo.writeCount, 0, "no ledger claim, no cluster lock")
  }

  test("neptune-load: a cluster held by another graph run needs an operator (exit 8)") {
    val rt = new Rt
    writeExport(rt, LoadExportFixture.build().all)
    new ArtifactRegistryRepository(rt.dynamo, rt.retrier).put(
      ArtifactRecord(
        "neptune-graph/writer",
        "CURRENT",
        OtherRun,
        s"neptune-graph://writer/run=$OtherRun",
        ContentHash.ofText("other"),
        "neptune-load-plan-v1",
        "storage.neptune-loader"
      )
    ).fold(e => fail(e.toString), identity)
    val r = run(rt, neptuneArgs(): _*)
    assertEquals(r.code, ExitCodes.OperatorAction)
    assert(r.summary("error").str.contains("human-approved graph reset"))
    assertEquals(rt.bulk.submitted.size, 0)
  }

  test("the cluster key is the cluster identifier label of neptune.endpoint") {
    assertEquals(
      NeptuneLoadCommand.clusterKey("sc-course-graph.cluster-abc.us-east-1.neptune.amazonaws.com"),
      Right("sc-course-graph")
    )
    assert(NeptuneLoadCommand.clusterKey("").isLeft)
    assert(NeptuneLoadCommand.clusterKey("-bad.example").isLeft)
    assert(NeptuneLoadCommand.clusterKey(null).isLeft)
  }

  // ---- name-index-load ---------------------------------------------------------------------------

  private val erPolicy = "er-policy-v2"
  private val erNames = Vector("Ada Lovelace", "Grace Hopper", "Alan Turing", "Edsger Dijkstra")

  private def erManifest(policy: String): RunManifest =
    RunManifest.create(
      "entity-resolution",
      "a" * 40,
      "sha256:" + "b" * 64,
      Vector(Dblp),
      Vector(GraphRun),
      Map("policyVersion" -> policy),
      1
    ).fold(e => fail(e), identity)

  private def erRows(erRun: String, n: Int): (Vector[ujson.Value], Vector[ujson.Value]) = {
    val rows = (0 until n).toVector.map { i =>
      val mention = s"mention:dblp:conf/test/p$i#1"
      val rid = s"sc-researcher:$erPolicy:" + Hashing.sha256Hex(s"c$i".getBytes("UTF-8"))
      val prov = Provenance.canonical(
        Vector(Dblp),
        Vector(mention),
        erRun,
        "entity-resolution.resolve",
        erPolicy,
        None
      )
      val r = CanonicalResearcher(
        CanonicalResearcher.SchemaVersion,
        rid,
        erNames(i),
        None,
        Vector.empty,
        Vector(erNames(i)),
        Vector.empty,
        1L,
        erPolicy,
        prov
      )
      val d = MatchDecision(
        MatchDecision.SchemaVersion,
        MatchEntityKind.Researcher,
        mention,
        rid,
        Map.empty,
        Vector("CLUSTER_ASSIGNMENT"),
        MatchOutcome.Accepted,
        0.99,
        Vector("CLUSTER_MEMBER"),
        erPolicy,
        None,
        None,
        "2026-11-01T00:00:00Z",
        erRun,
        prov
      )
      (ujson.read(CoreJson.encode(r).toOption.get), ujson.read(CoreJson.encode(d).toOption.get))
    }
    (rows.map(_._1), rows.map(_._2))
  }

  private def writeErRun(
      rt: Rt,
      m: RunManifest,
      researchers: Vector[ujson.Value],
      assignments: Vector[ujson.Value],
      extra: Map[String, Array[Byte]] = Map.empty
  ): String = {
    val base = s"curated/entity-resolution/run=${m.runId}/"
    def put(rel: String, bytes: Array[Byte]) =
      rt.objects.putForeignForTest(S3Location("curated-bucket", base + rel), bytes)
    def jsonl(vs: Vector[ujson.Value]) =
      vs.map(v => ujson.write(v) + "\n").mkString.getBytes(StandardCharsets.UTF_8)
    put("run-manifest.json", CoreJson.encode(m).toOption.get.getBytes(StandardCharsets.UTF_8))
    put("researchers/part-00000.jsonl", jsonl(researchers))
    // gzip part files are read too
    put(
      "assignments/part-00000.jsonl.gz",
      LoadExportFixture.gzip(new String(jsonl(assignments), StandardCharsets.UTF_8))
    )
    extra.foreach { case (k, v) => put(k, v) }
    s"s3://curated-bucket/$base"
  }

  private def nameArgs(m: RunManifest, uri: String, maxRejects: Int): Seq[String] =
    Seq(
      "name-index-load",
      "--er-run-id",
      m.runId,
      "--er-run-dir",
      uri,
      "--max-ids-per-list",
      "10",
      "--max-rejects",
      maxRejects.toString
    )

  test("name-index-load: loads the ER run under the configured policy and reruns idempotently") {
    val rt = new Rt
    val m = erManifest(erPolicy)
    val (rs, ds) = erRows(m.runId, 3)
    val uri = writeErRun(rt, m, rs, ds)
    val first = run(rt, nameArgs(m, uri, 0): _*)
    assertEquals(first.code, ExitCodes.Ok, first.err.toString)
    assertEquals(first.details("candidatesCreated").num.toInt, 3)
    assertEquals(first.details("erPolicyVersion").str, erPolicy)
    assert(first.long("loaded") >= 6L)
    val idx = ResearcherNameIndex.fromConfig(rt.dynamo, rt.retrier, cfg.entityResolution, m.runId)
      .fold(e => fail(e.toString), identity)
    assertEquals(idx.candidatesByName("grace hopper", 5).map(_.candidates.size), Right(1))
    val writes = rt.dynamo.writeCount
    val again = run(rt, nameArgs(m, uri, 0): _*)
    assertEquals(again.code, ExitCodes.Ok)
    assertEquals((again.long("loaded"), again.long("skipped")), (0L, first.long("loaded")))
    assertEquals(rt.dynamo.writeCount, writes)
  }

  test("name-index-load and metrics-load accept run directories with S3A directory markers") {
    // p14-sample-07: `hadoop fs -copyFromLocal` over S3A left zero-byte `.../` keys in the ER run
    // and the Spark run; name-index-load refused LOAD_EXPORT_UNLISTED_FILE researchers/ (exit 4).
    val rt = new Rt
    val m = erManifest(erPolicy)
    val (rs, ds) = erRows(m.runId, 3)
    val uri = writeErRun(rt, m, rs, ds)
    val erKey = uri.stripPrefix("s3://curated-bucket/")
    Vector(
      "",
      "adjudication",
      "assignments",
      "decisions",
      "pair-decisions",
      "rejects",
      "reports",
      "researchers"
    ).foreach(d =>
      rt.objects.putDirectoryMarkerForTest("curated-bucket", (erKey + d).stripSuffix("/"))
    )
    val names = run(rt, nameArgs(m, uri, 0): _*)
    assertEquals(names.code, ExitCodes.Ok, names.err.toString + names.out.toString)
    assertEquals(names.details("candidatesCreated").num.toInt, 3)

    writeExport(rt, LoadExportFixture.build().all)
    Vector("", "load-manifests", "reports", "load-exports", "load-exports/researcher-metrics")
      .foreach(d =>
        rt.objects.putDirectoryMarkerForTest("graph-bucket", (sparkDir.key + d).stripSuffix("/"))
      )
    val metrics = run(
      rt,
      "metrics-load",
      "--graph-run-id",
      GraphRun,
      "--graph-run-dir",
      sparkUri,
      "--max-rejects",
      "0"
    )
    assertEquals(metrics.code, ExitCodes.Ok, metrics.err.toString)
    assertEquals(metrics.details("metricItemsCreated").num.toInt, 5)
  }

  test("name-index-load: wrong policy, wrong run and stray files refuse the run (exit 4)") {
    val rt = new Rt
    val other = erManifest("er-policy-v1")
    val (rs, ds) = erRows(other.runId, 1)
    val uri = writeErRun(rt, other, rs, ds)
    val policy = run(rt, nameArgs(other, uri, 100): _*)
    assertEquals(policy.code, ExitCodes.Input)
    assert(policy.summary("error").str.contains("er-policy-v1"))

    val m = erManifest(erPolicy)
    val (rs2, ds2) = erRows(m.runId, 1)
    val uri2 = writeErRun(rt, m, rs2, ds2, Map("researchers/notes.txt" -> Array[Byte](1)))
    val stray = run(rt, nameArgs(m, uri2, 100): _*)
    assertEquals(stray.code, ExitCodes.Input)
    assert(stray.summary("error").str.contains("LOAD_EXPORT_UNLISTED_FILE"))
    // The directory of one run named with another run's ID.
    val mismatch = run(rt, nameArgs(m, uri2, 100).updated(2, other.runId): _*)
    assertEquals(mismatch.code, ExitCodes.Usage)
    assertEquals(rt.dynamo.writeCount, 0)
  }

  test("name-index-load: rows without provenance are rejected, never loaded (exit 4)") {
    val rt = new Rt
    val m = erManifest(erPolicy)
    val (rs, ds) = erRows(m.runId, 2)
    // A decision without provenance: rejected, and its researcher is then incomplete.
    val uri = writeErRun(rt, m, rs, ds.updated(1, withoutProvenance(ds(1))))
    val r = run(rt, nameArgs(m, uri, 0): _*)
    assertEquals(r.code, ExitCodes.Input)
    assertEquals(r.details("written").bool, false)
    assert(r.details("rejectCodes").obj.contains("MISSING_PROVENANCE"), r.details.render())
    assertEquals(rt.dynamo.writeCount, 0, "the gate stops the load before DynamoDB")
    assert(rejectsReport(rt, m.runId, "dynamodb-researcher-name-index").exists(
      _.contains("MISSING_PROVENANCE")
    ))
    // A named researcher without provenance cannot even be marked: the build refuses the run.
    val rt2 = new Rt
    val uri2 = writeErRun(rt2, m, rs.updated(1, withoutProvenance(rs(1))), ds)
    val refused = run(rt2, nameArgs(m, uri2, 100): _*)
    assertEquals(refused.code, ExitCodes.Input)
    assertEquals(rt2.dynamo.writeCount, 0)
  }

  // ---- name-index-load: policy exclusions (Phase 15 work order 27) ------------------------------

  private def withOutcome(v: ujson.Value, o: MatchOutcome): ujson.Value = {
    val x = ujson.Obj.from(v.obj.toVector)
    x("decision") = o.wire
    x
  }

  private val nameTarget = "dynamodb-researcher-name-index"

  private def exclusionsReport(rt: Rt, run: String): Option[String] =
    rt.objects.get(new S3Layout(storageConfig).exclusions(run, nameTarget).toOption.get).toOption
      .flatten.map(_.text)

  private def lines(s: String): Vector[ujson.Value] =
    s.split("\n").toVector.filter(_.nonEmpty).map(ujson.read(_))

  test(
    "name-index-load: NOT_ACCEPTED researchers are policy exclusions; --max-rejects 0 still loads"
  ) {
    // p15-10k-02: 1961 researchers with a CONFLICT assignment failed the load with exit 4.
    val rt = new Rt
    val m = erManifest(erPolicy)
    val (rs, ds) = erRows(m.runId, 4)
    // Grace Hopper CONFLICT (the ORCID over-merge guard), Alan Turing REJECTED.
    val uri = writeErRun(
      rt,
      m,
      rs,
      ds.updated(1, withOutcome(ds(1), MatchOutcome.Conflict))
        .updated(2, withOutcome(ds(2), MatchOutcome.Rejected))
    )
    val r = run(rt, nameArgs(m, uri, 0): _*)
    assertEquals(r.code, ExitCodes.Ok, r.err.toString + r.out.toString)
    assertEquals(r.long("rejected"), 0L)
    assertEquals(r.details("rejectCodes"), ujson.Obj())
    assertEquals(r.details("written").bool, true)
    assertEquals(r.details("candidatesBuilt").num.toInt, 2)
    assertEquals(r.details("candidatesCreated").num.toInt, 2)
    assertEquals(r.details("markersBuilt").num.toInt, 2)
    assertEquals(r.details("markersCreated").num.toInt, 2)
    assertEquals(r.details("policyExclusions").num.toInt, 2)
    assertEquals(
      r.details("policyExclusionsByOutcome"),
      ujson.Obj("CONFLICT" -> 1, "REJECTED" -> 1, "UNRESOLVED" -> 0)
    )
    assertEquals(
      r.details("policyExcludedAssignmentsByOutcome"),
      ujson.Obj("CONFLICT" -> 1, "REJECTED" -> 1, "UNRESOLVED" -> 0)
    )
    // The index: accepted researchers resolve; excluded ones are markers, never candidates.
    val idx = ResearcherNameIndex.fromConfig(rt.dynamo, rt.retrier, cfg.entityResolution, m.runId)
      .fold(e => fail(e.toString), identity)
    assertEquals(idx.candidatesByName("ada lovelace", 5).map(_.candidates.size), Right(1))
    val grace = idx.candidatesByName("grace hopper", 5).fold(e => fail(e.toString), identity)
    assertEquals(grace.candidates, Vector.empty)
    assertEquals(grace.markers.map(_.reason), Vector("NOT_ACCEPTED"))
    // The run-scoped reports: no reject; every exclusion with its provenance.
    assertEquals(rejectsReport(rt, m.runId, nameTarget), Some(""))
    val layout = new S3Layout(storageConfig)
    assertEquals(
      layout.exclusions(m.runId, nameTarget).map(_.key),
      Right(s"reports/storage-load/run=${m.runId}/rejects/$nameTarget.exclusions.jsonl")
    )
    val ex = lines(exclusionsReport(rt, m.runId).getOrElse(fail("no exclusions report")))
    assertEquals(ex.size, 2)
    assertEquals(
      ex.map(e => (e("researcherId").str, e("reason").str, e("outcomes")(0)("outcome").str)).toSet,
      Set(
        (rs(1)("researcherId").str, "NOT_ACCEPTED", "CONFLICT"),
        (rs(2)("researcherId").str, "NOT_ACCEPTED", "REJECTED")
      )
    )
    ex.foreach { e =>
      assertEquals(e("schemaVersion").str, "storage-name-index-exclusion-v1")
      assertEquals((e("erRunId").str, e("erPolicyVersion").str), (m.runId, erPolicy))
      assertEquals(e("provenance")("runId").str, m.runId)
      assertEquals(
        e("provenance")("sourceRecordIds").arr.map(_.str).toVector,
        Vector(e("researcherId").str)
      )
    }
    // A rerun writes nothing new, and the same exclusions report is found unchanged.
    val writes = rt.dynamo.writeCount
    val again = run(rt, nameArgs(m, uri, 0): _*)
    assertEquals(again.code, ExitCodes.Ok, again.err.toString)
    assertEquals(again.long("loaded"), 0L)
    assertEquals(again.details("policyExclusions").num.toInt, 2)
    assertEquals(rt.dynamo.writeCount, writes)
  }

  test("name-index-load: an integrity reject still fails with exit 4 beside policy exclusions") {
    val rt = new Rt
    val m = erManifest(erPolicy)
    val (rs, ds) = erRows(m.runId, 3)
    // One CONFLICT (an exclusion) and one decision without provenance (two integrity rejects:
    // MISSING_PROVENANCE, then DECISIONS_INCOMPLETE for its researcher).
    val uri = writeErRun(
      rt,
      m,
      rs,
      ds.updated(0, withOutcome(ds(0), MatchOutcome.Conflict)).updated(1, withoutProvenance(ds(1)))
    )
    val r = run(rt, nameArgs(m, uri, 0): _*)
    assertEquals(r.code, ExitCodes.Input)
    assertEquals(r.details("written").bool, false)
    assertEquals(r.long("rejected"), 2L)
    assertEquals(
      r.details("rejectCodes"),
      ujson.Obj("DECISIONS_INCOMPLETE" -> 1, "MISSING_PROVENANCE" -> 1)
    )
    assertEquals(r.details("policyExclusions").num.toInt, 1)
    assert(r.summary("error").str.contains("2 rejected records exceed --max-rejects 0"), r.summary)
    assertEquals(rt.dynamo.writeCount, 0, "nothing reaches DynamoDB")
    val rejected = lines(rejectsReport(rt, m.runId, nameTarget).getOrElse(fail("no rejects")))
    assertEquals(
      rejected.flatMap(_("codes").arr.map(_.str)).toSet,
      Set("DECISIONS_INCOMPLETE", "MISSING_PROVENANCE")
    )
    assertEquals(
      lines(exclusionsReport(
        rt,
        m.runId
      ).getOrElse(fail("no exclusions report"))).map(_("researcherId").str),
      Vector(rs(0)("researcherId").str)
    )
  }

  test("name-index-load: exclusions with no candidate left refuse the load (exit 4, no write)") {
    val rt = new Rt
    val m = erManifest(erPolicy)
    val (rs, ds) = erRows(m.runId, 2)
    val uri = writeErRun(rt, m, rs, ds.map(withOutcome(_, MatchOutcome.Unresolved)))
    val r = run(rt, nameArgs(m, uri, 0): _*)
    assertEquals(r.code, ExitCodes.Input)
    assertEquals(r.details("written").bool, false)
    assertEquals(r.long("rejected"), 0L)
    assertEquals(r.details("policyExclusions").num.toInt, 2)
    assert(r.summary("error").str.contains("no candidate remains"), r.summary)
    assertEquals(rt.dynamo.writeCount, 0)
    assertEquals(lines(exclusionsReport(rt, m.runId).getOrElse(fail("no report"))).size, 2)
  }

  // ---- vector-load -------------------------------------------------------------------------------

  private def vectorRt(): Rt = {
    val rt = new Rt
    VectorIndexCatalog.from(cfg.s3Vectors).toOption.get.indexes.foreach(spec =>
      rt.vectors.createIndex(vectorBucket, spec).fold(e => fail(e.toString), _ => ())
    )
    rt
  }

  private def embedded(n: Int): Vector[EmbeddedUnit] =
    EmbeddingFixtures.profiles(n).map(u =>
      EmbeddedUnit(
        u,
        EmbeddingFixtures.hashVector(u.text, cfg.s3Vectors.dimension),
        EmbeddingFixtures.Model
      )
    )

  private val vectorDir = s"s3://rag-bucket/semantic-context/embedded-units/run=$GraphRun/"

  private def vectorArgs(maxRejects: Int): Seq[String] =
    Seq(
      "vector-load",
      "--run-id",
      GraphRun,
      "--input-dir",
      vectorDir,
      "--max-rejects",
      maxRejects.toString
    )

  test("vector-load: persists texts and vectors from the embedded-units seam, idempotently") {
    val rt = vectorRt()
    val layout = new S3Layout(storageConfig)
    val w = EmbeddedUnitFile.write(rt.objects, layout, GraphRun, embedded(4))
      .fold(e => fail(e.toString), identity)
    assertEquals((w.prefix.uri, w.filesCreated), (vectorDir, 2))
    // The seam is put-if-absent with deterministic bytes.
    assertEquals(
      EmbeddedUnitFile.write(rt.objects, layout, GraphRun, embedded(4)).map(_.filesAlreadyPresent),
      Right(2)
    )
    val first = run(rt, vectorArgs(0): _*)
    assertEquals(first.code, ExitCodes.Ok, first.err.toString)
    assertEquals((first.long("loaded"), first.long("rejected")), (4L, 0L))
    assertEquals(rt.vectors.size(vectorBucket, "researcher-profile-v1"), 4)
    val vectorWrites = rt.vectors.vectorWriteCount
    val again = run(rt, vectorArgs(0): _*)
    assertEquals(again.code, ExitCodes.Ok)
    assertEquals((again.long("loaded"), again.long("skipped")), (0L, 4L))
    assertEquals(rt.vectors.vectorWriteCount, vectorWrites, "a rerun writes no vector")
  }

  test("vector-load: lines without provenance are rejected and stop the load (exit 4)") {
    val rt = vectorRt()
    val lines = embedded(2).map(e =>
      upickle.default.write(
        scholarchain.storage.loaders.EmbeddedUnitLine.of(e)
      )
    )
    val bad = withoutProvenance(ujson.read(lines(1)))
    val files = EmbeddedUnitFile.render(GraphRun, Vector(lines(0), ujson.write(bad)))
    files.foreach { case (rel, bytes) =>
      rt.objects.putForeignForTest(
        S3Location("rag-bucket", s"semantic-context/embedded-units/run=$GraphRun/$rel"),
        bytes
      )
    }
    val r = run(rt, vectorArgs(0): _*)
    assertEquals(r.code, ExitCodes.Input)
    assertEquals(r.details("rejectCodes")("MISSING_PROVENANCE").num.toInt, 1)
    assertEquals((r.details("written").bool, rt.vectors.vectorWriteCount), (false, 0))
    val ok = run(rt, vectorArgs(1): _*)
    assertEquals(ok.code, ExitCodes.Ok)
    assertEquals((ok.long("loaded"), ok.long("rejected")), (1L, 1L))
    // The producer seam refuses a unit without valid provenance outright.
    val noProv = embedded(1).map(e => e.copy(unit = e.unit.copy(provenance = null)))
    assert(EmbeddedUnitFile.write(rt.objects, new S3Layout(storageConfig), OtherRun, noProv)
      .left.exists(_.isInstanceOf[StorageError.Invalid]))
  }

  test(
    "vector-load: a unit the loader rejects over --max-rejects stops the load before any write"
  ) {
    val rt = vectorRt()
    // The second unit decodes (provenance present, right run) but has the wrong dimension, so only
    // the loader's own checks reject it.
    val units = embedded(2)
    val wrong = units(1).copy(embedding = units(1).embedding :+ 0.5f)
    val files = EmbeddedUnitFile.render(
      GraphRun,
      Vector(units(0), wrong).map(e =>
        upickle.default.write(scholarchain.storage.loaders.EmbeddedUnitLine.of(e))
      )
    )
    files.foreach { case (rel, bytes) =>
      rt.objects.putForeignForTest(
        S3Location("rag-bucket", s"semantic-context/embedded-units/run=$GraphRun/$rel"),
        bytes
      )
    }
    val objectWrites = rt.objects.writeCount
    val r = run(rt, vectorArgs(0): _*)
    assertEquals(r.code, ExitCodes.Input)
    assertEquals(rt.vectors.vectorWriteCount, 0, "no vector written")
    assertEquals(rt.dynamo.writeCount, 0, "no index binding or ledger write")
    assertEquals(
      rt.objects.writeCount,
      objectWrites + 1,
      "only the rejects report, no text document"
    )
    assertEquals((r.long("loaded"), r.long("rejected")), (0L, 1L))
    assertEquals(r.details("written").bool, false)
    assertEquals(r.details("rejectCodes")("DIMENSION_MISMATCH").num.toInt, 1)
    val report = rejectsReport(rt, GraphRun, EmbeddedUnitFile.VectorLoaderTarget).get
    assert(report.contains("DIMENSION_MISMATCH"), report)
    // Within the bound the valid unit is written and the reject reported, as before.
    val ok = run(rt, vectorArgs(1): _*)
    assertEquals(ok.code, ExitCodes.Ok, ok.err.toString)
    assertEquals((ok.long("loaded"), ok.long("rejected")), (1L, 1L))
    assertEquals(ok.details("written").bool, true)
    assertEquals(rt.vectors.size(vectorBucket, "researcher-profile-v1"), 1)
    assertEquals(rejectsReport(rt, GraphRun, EmbeddedUnitFile.VectorLoaderTarget), Some(report))
  }

  test("vector-load: a tampered or unlisted file refuses the directory before any write") {
    val rt = vectorRt()
    val files = EmbeddedUnitFile.render(
      GraphRun,
      embedded(2).map(e =>
        upickle.default.write(scholarchain.storage.loaders.EmbeddedUnitLine.of(e))
      )
    )
    def put(rel: String, bytes: Array[Byte]) =
      rt.objects.putForeignForTest(
        S3Location("rag-bucket", s"semantic-context/embedded-units/run=$GraphRun/$rel"),
        bytes
      )
    files.foreach { case (rel, bytes) =>
      put(rel, if (rel.startsWith("part-")) LoadExportFixture.gzip("{}\n") else bytes)
    }
    val tampered = run(rt, vectorArgs(10): _*)
    assertEquals(tampered.code, ExitCodes.Input)
    assert(tampered.summary("error").str.contains("LOAD_EXPORT_"))
    put("part-00009.jsonl.gz", Array[Byte](1))
    assertEquals(run(rt, vectorArgs(10): _*).code, ExitCodes.Input)
    assertEquals(rt.vectors.vectorWriteCount, 0)
  }

  test("an unexpected exception exits 1 and names only the exception class") {
    val rt = new Rt {
      override def openPorts(config: ScholarChainConfig) =
        throw new IllegalStateException("secret-looking detail")
    }
    val r = run(
      rt,
      "metrics-load",
      "--graph-run-id",
      GraphRun,
      "--graph-run-dir",
      sparkUri,
      "--max-rejects",
      "0"
    )
    assertEquals(r.code, ExitCodes.Internal)
    assert(!r.summary("error").str.contains("secret-looking"), r.summary("error").str)
    assert(r.summary("error").str.contains("IllegalStateException"))
  }

  test("the deployed runtime builds its clients from the configuration, offline") {
    val (_, closer) = AwsLoaderRuntime.openPorts(cfg).fold(e => fail(e), identity)
    closer.close()
    val (loader, bulkCloser) = AwsLoaderRuntime.openBulkLoader(cfg).fold(e => fail(e), identity)
    try assert(loader.isInstanceOf[scholarchain.storage.aws.AwsNeptuneBulkLoader])
    finally bulkCloser.close()
    val badRegion = cfg.copy(application = cfg.application.copy(region = "nowhere"))
    assert(AwsLoaderRuntime.openPorts(badRegion).isLeft)
  }

  test("exit codes are distinct and documented in the usage text") {
    val codes = ExitCodes.descriptions.map(_._1)
    assertEquals(codes.distinct.size, codes.size)
    assertEquals(codes, Vector(0, 1, 2, 3, 4, 5, 6, 7, 8))
    LoaderCli.commands.foreach(c => assert(LoaderCli.usage.contains(c.name)))
    codes.foreach(c => assert(LoaderCli.usage.contains(s"  $c  ")))
  }
}
