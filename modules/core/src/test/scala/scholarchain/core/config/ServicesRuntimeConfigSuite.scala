package scholarchain.core.config

import ConfigFixtures.{Env, ExampleText}

/**
 * `servicesRuntime` contract: every key required and range-checked at and just outside both bounds,
 * unknown keys rejected at every level, exactly six placeholder keys (everything else literal), the
 * in-section rules (orderings, job dead-letter queue, job visibility timeout, the worker's double
 * `timeoutMs` reservation, distinct tables, readiness cache, request and drain bounds), the
 * cross-section rules checked by [[ServicesConfig]] (including the last-delivery workflow budget),
 * and the example's contract comments. `ScholarChainConfig` itself does not read or require the
 * section.
 */
class ServicesRuntimeConfigSuite extends munit.FunSuite {

  private type Read[A] = ConfigDocument => Either[Vector[ConfigError], A]

  private val GraphRun: String = "run-" + "a" * 64
  private val ErRun: String = "run-" + "b" * 64
  private val JobQueue =
    "https://sqs.test-region-1.amazonaws.com/000000000000/dummy-query-job-queue"
  private val JobDlq =
    "https://sqs.test-region-1.amazonaws.com/000000000000/dummy-query-job-dlq"
  private val TablesPaths: Vector[(String, String)] = Vector(
    "queryJobs" -> "SCHOLARCHAIN_DDB_QUERY_JOB_TABLE",
    "idempotency" -> "SCHOLARCHAIN_DDB_IDEMPOTENCY_TABLE"
  )

  private val Breaker = CircuitBreakerConfig(5, 30000, 2)
  private def instance(port: Int, threads: Int, queue: Int, conc: Int, depQ: Int, timeout: Int) =
    ServiceInstanceConfig(port, threads, queue, conc, depQ, timeout, Breaker, 2000, 5000)

  private val Expected = ServicesRuntimeConfig(
    binding = ServicesBindingConfig(GraphRun, ErRun, "collaboration-metrics-v1"),
    tables = ServicesTablesConfig("dummy-query-job", "dummy-idempotency"),
    auth = ServicesAuthConfig("SCHOLARCHAIN_API_KEYS_DOCUMENT"),
    metricsEnabled = true,
    http = ServicesHttpConfig("0.0.0.0", 65536, 60, 120),
    query = QueryServiceConfig(
      instance(8081, 32, 200, 16, 64, 3000),
      maxQuestionCodePoints = 2000,
      minTimeoutMs = 16000,
      defaultTimeoutMs = 20000,
      maxTimeoutMs = 45000,
      idempotencyTtlSeconds = 86400,
      jobTtlSeconds = 604800,
      jobQueueUrl = JobQueue,
      workerConcurrency = 2,
      jobDeadLetterQueueUrl = JobDlq,
      jobMaxReceiveCount = 3,
      jobVisibilityTimeoutSeconds = 360,
      jobReceiveWaitTimeSeconds = 10,
      jobReceiveBatchSize = 2
    ),
    jobs = instance(8082, 16, 100, 8, 32, 2500),
    evidence = EvidenceServiceConfig(instance(8083, 16, 100, 8, 32, 2500), 4000),
    graph = GraphServiceConfig(instance(8084, 16, 100, 8, 32, 4000), 25, 100),
    explain = instance(8085, 16, 100, 8, 32, 2500)
  )

  private val Section: Read[ServicesRuntimeConfig] = ServicesRuntimeConfig.from
  private val Whole: Read[ServicesConfig] = ServicesConfig.from

  private def doc(text: String, e: Map[String, String] = Env): ConfigDocument =
    ConfigLoader.fromText(text, "test.yaml", e).fold(es => fail(es.toString), identity)

  private def ok[A](read: Read[A], text: String, e: Map[String, String] = Env)(implicit
      loc: munit.Location
  ): A = read(doc(text, e)).fold(es => fail(es.toString), identity)

  private def errs[A](read: Read[A], text: String, e: Map[String, String])(implicit
      loc: munit.Location
  ): Vector[ConfigError] = read(doc(text, e)).fold(identity, a => fail(s"expected errors, got $a"))

  private def errorPaths[A](read: Read[A], text: String, e: Map[String, String] = Env)(implicit
      loc: munit.Location
  ): Vector[String] = errs(read, text, e).map(_.path)

  // ---- scoped text edits ----------------------------------------------------------------------

  /** Index just after `anchor`, searched from the start of the servicesRuntime section. */
  private def after(text: String, anchor: String)(implicit loc: munit.Location): Int = {
    val s = text.indexOf("\nservicesRuntime:\n")
    assert(s >= 0, "servicesRuntime section missing")
    val a = text.indexOf(anchor, s)
    assert(a >= 0, s"anchor '$anchor' missing")
    a + anchor.length
  }

  /** (start, end) of the first `<indent>key: value` line after `anchor` (end excludes '\n'). */
  private def lineIn(text: String, anchor: String, indent: Int, key: String)(implicit
      loc: munit.Location
  ): (Int, Int) = {
    val from = after(text, anchor) - 1
    val marker = "\n" + " " * indent + key + ": "
    val i = text.indexOf(marker, from)
    assert(i >= 0, s"'$key' missing after '$anchor'")
    (i + 1, text.indexOf('\n', i + 1))
  }

  private def valueIn(text: String, anchor: String, indent: Int, key: String)(implicit
      loc: munit.Location
  ): String = {
    val (s, e) = lineIn(text, anchor, indent, key)
    text.substring(s + indent + key.length + 2, e)
  }

  private def setIn(text: String, anchor: String, indent: Int, key: String, value: String)(
      implicit loc: munit.Location
  ): String = {
    val (s, e) = lineIn(text, anchor, indent, key)
    text.substring(0, s) + " " * indent + key + ": " + value + text.substring(e)
  }

  private def removeIn(text: String, anchor: String, indent: Int, key: String)(implicit
      loc: munit.Location
  ): String = {
    val (s, e) = lineIn(text, anchor, indent, key)
    text.substring(0, s) + text.substring(e + 1)
  }

  /** Inserts `line` (with its own indentation) right after the `<indent>key:` line. */
  private def insertAfter(text: String, anchor: String, indent: Int, key: String, line: String)(
      implicit loc: munit.Location
  ): String = {
    val (_, e) = lineIn(text, anchor, indent, key)
    text.substring(0, e + 1) + line + "\n" + text.substring(e + 1)
  }

  private def replaceOnce(text: String, from: String, to: String)(implicit
      loc: munit.Location
  ): String = {
    val i = text.indexOf(from)
    assert(i >= 0 && text.indexOf(from, i + 1) < 0, s"'$from' must occur exactly once")
    text.substring(0, i) + to + text.substring(i + from.length)
  }

  /** The servicesRuntime block (from its header to the blank line after it), removed. */
  private def withoutSection(text: String): String = {
    val start = text.indexOf("servicesRuntime:\n")
    val end = text.indexOf("\n\n", start)
    text.substring(0, start) + text.substring(end + 2)
  }

  private val Services: Vector[String] = Vector("query", "jobs", "evidence", "graph", "explain")
  private def anchorOf(service: String): String = s"\n  $service:\n"

  private val InstanceOf: Map[String, ServicesRuntimeConfig => ServiceInstanceConfig] = Map(
    "query" -> (_.query.instance),
    "jobs" -> (_.jobs),
    "evidence" -> (_.evidence.instance),
    "graph" -> (_.graph.instance),
    "explain" -> (_.explain)
  )

  private val InstanceField: Map[String, ServiceInstanceConfig => Int] = Map(
    "port" -> (_.port),
    "workerThreads" -> (_.workerThreads),
    "queueCapacity" -> (_.queueCapacity),
    "dependencyConcurrency" -> (_.dependencyConcurrency),
    "dependencyQueue" -> (_.dependencyQueue),
    "timeoutMs" -> (_.timeoutMs),
    "readinessProbeTimeoutMs" -> (_.readinessProbeTimeoutMs),
    "readinessCacheMs" -> (_.readinessCacheMs)
  )

  private val BreakerField: Map[String, CircuitBreakerConfig => Int] = Map(
    "failureThreshold" -> (_.failureThreshold),
    "openMs" -> (_.openMs),
    "halfOpenMaxCalls" -> (_.halfOpenMaxCalls)
  )

  /**
   * The example with every query client timeout at 999 ms, `query.timeoutMs` at 100 and
   * `operations.synchronousDeadlineMs` at 700 (999 - 2 * 100 = 799 > 700 and 999 > 700), so
   * `http.maxRequestSeconds = 1`, `http.drainSeconds = 1` and `query.jobVisibilityTimeoutSeconds =
   * 1` satisfy their rules (1000 > 999) and those lower bounds can be read back.
   */
  private lazy val LowTimeouts: String = {
    val q = anchorOf("query")
    val t = Vector("minTimeoutMs", "defaultTimeoutMs", "maxTimeoutMs")
      .foldLeft(ExampleText)((acc, k) => setIn(acc, q, 4, k, "999"))
    val r = setIn(t, q, 4, "timeoutMs", "100")
    replaceOnce(r, "  synchronousDeadlineMs: 15000\n", "  synchronousDeadlineMs: 700\n")
  }

  private def withDeadline(text: String, ms: Int)(implicit loc: munit.Location): String =
    replaceOnce(text, "  synchronousDeadlineMs: 15000\n", s"  synchronousDeadlineMs: $ms\n")

  /**
   * The base text for range-checking one instance key of `service`: where the key's rule would
   * reject a bound of the example, the partner key is moved out of the way (a 1000 ms readiness
   * cache needs a probe timeout <= 1000; a 10000 ms probe timeout needs a cache >= 10000).
   */
  private def instanceBase(service: String, key: String)(implicit loc: munit.Location): String =
    key match {
      case "readinessCacheMs" =>
        setIn(ExampleText, anchorOf(service), 4, "readinessProbeTimeoutMs", "1000")
      case "readinessProbeTimeoutMs" =>
        setIn(ExampleText, anchorOf(service), 4, "readinessCacheMs", "10000")
      case _ => ExampleText
    }

  /**
   * The example with `storageRuntime.http.apiCallAttemptTimeoutMs` at 25000, so
   * `query.jobReceiveWaitTimeSeconds = 20` satisfies the long-poll rule (20000 < 25000 and 30000).
   */
  private lazy val LongAttempt: String = replaceOnce(
    ExampleText,
    "    apiCallAttemptTimeoutMs: 20000\n",
    "    apiCallAttemptTimeoutMs: 25000\n"
  )

  /**
   * One integer key: both bounds accepted (read back through the section and ServicesConfig), just
   * outside, non-integers, an empty string and an environment placeholder rejected at the key's
   * path, and a missing key rejected at the key's path. `base` is the text edited (the example by
   * default; a variant where a rule would otherwise reject a bound).
   */
  private def checkIntKey(
      anchor: String,
      indent: Int,
      key: String,
      path: String,
      b: ServicesRuntimeConfig.IntBound,
      read: ServicesRuntimeConfig => Int,
      base: String = ExampleText
  )(implicit loc: munit.Location): Unit = {
    Vector(b.min, b.max).foreach { v =>
      val text = setIn(base, anchor, indent, key, v.toString)
      assertEquals(read(ok(Section, text)), v, s"$path=$v")
      assertEquals(read(ok(Whole, text).servicesRuntime), v, s"whole $path=$v")
    }
    val variable = "SCHOLARCHAIN_SERVICES_TEST_VALUE"
    val env = Env + (variable -> b.min.toString)
    Vector(
      (b.min - 1).toString,
      (b.max + 1).toString,
      "2.5",
      "ten",
      "\"\"",
      "\"${" + variable + "}\""
    )
      .foreach { v =>
        val text = setIn(base, anchor, indent, key, v)
        assertEquals(errorPaths(Section, text, env), Vector(path), s"$path=$v")
        assertEquals(errorPaths(Whole, text, env), Vector(path), s"whole $path=$v")
      }
    val missing = removeIn(base, anchor, indent, key)
    assertEquals(errorPaths(Section, missing), Vector(path), s"$path missing")
    assertEquals(errorPaths(Whole, missing), Vector(path), s"whole $path missing")
  }

  // ---- tests ----------------------------------------------------------------------------------

  test("the example loads the section with every value, also through ServicesConfig") {
    assertEquals(ok(Section, ExampleText), Expected)
    val whole = ok(Whole, ExampleText)
    assertEquals(whole.servicesRuntime, Expected)
    assertEquals(whole.scholarChain, ok(ScholarChainConfig.from, ExampleText))
  }

  test("the keys and their ranges are frozen") {
    def frozen(bs: Vector[ServicesRuntimeConfig.IntBound]) = bs.map(b => (b.key, b.min, b.max))
    assertEquals(
      ServicesRuntimeConfig.SectionKeys,
      Vector(
        "binding",
        "tables",
        "auth",
        "metricsEnabled",
        "http",
        "query",
        "jobs",
        "evidence",
        "graph",
        "explain"
      )
    )
    assertEquals(
      ServicesRuntimeConfig.BindingKeys,
      Vector("graphRunId", "erRunId", "metricVersion")
    )
    assertEquals(ServicesRuntimeConfig.TablesKeys, Vector("queryJobs", "idempotency"))
    assertEquals(ServicesRuntimeConfig.AuthKeys, Vector("apiKeysEnvVar"))
    assertEquals(
      frozen(ServicesRuntimeConfig.HttpIntBounds),
      Vector(
        ("maxBodyBytes", 256, 1048576),
        ("drainSeconds", 1, 120),
        ("maxRequestSeconds", 1, 300)
      )
    )
    assertEquals(
      ServicesRuntimeConfig.PlaceholderKeys,
      Vector(
        "binding.graphRunId",
        "binding.erRunId",
        "tables.queryJobs",
        "tables.idempotency",
        "query.jobQueueUrl",
        "query.jobDeadLetterQueueUrl"
      )
    )
    assertEquals(ServicesRuntimeConfig.HttpKeys.head, "host")
    assertEquals(
      frozen(ServicesRuntimeConfig.BreakerIntBounds),
      Vector(("failureThreshold", 1, 100), ("openMs", 100, 600000), ("halfOpenMaxCalls", 1, 10))
    )
    assertEquals(
      frozen(ServicesRuntimeConfig.InstanceIntBounds),
      Vector(
        ("port", 1, 65535),
        ("workerThreads", 1, 512),
        ("queueCapacity", 1, 10000),
        ("dependencyConcurrency", 1, 1024),
        ("dependencyQueue", 0, 10000),
        ("timeoutMs", 1, 300000),
        ("readinessProbeTimeoutMs", 1, 10000),
        ("readinessCacheMs", 1000, 60000)
      )
    )
    assertEquals(
      frozen(ServicesRuntimeConfig.QueryIntBounds),
      Vector(
        ("maxQuestionCodePoints", 1, 10000),
        ("minTimeoutMs", 1, 300000),
        ("defaultTimeoutMs", 1, 300000),
        ("maxTimeoutMs", 1, 300000),
        ("idempotencyTtlSeconds", 3600, 2592000),
        ("jobTtlSeconds", 3600, 34560000),
        ("workerConcurrency", 1, 64),
        ("jobMaxReceiveCount", 1, 1000),
        ("jobVisibilityTimeoutSeconds", 1, 43200),
        ("jobReceiveWaitTimeSeconds", 0, 20),
        ("jobReceiveBatchSize", 1, 10)
      )
    )
    // The job-queue bounds are the embedding queue's SQS limits, key for key.
    val embeddingLimits = Vector(
      (1, EmbeddingQueueConfig.MaxReceiveCount),
      (1, EmbeddingQueueConfig.MaxVisibilityTimeoutSeconds),
      (0, EmbeddingQueueConfig.MaxReceiveWaitTimeSeconds),
      (1, EmbeddingQueueConfig.MaxReceiveBatchSize)
    )
    assertEquals(
      ServicesRuntimeConfig.QueryIntBounds.takeRight(4).map(b => (b.min, b.max)),
      embeddingLimits
    )
    assertEquals(
      ServicesRuntimeConfig.QueryQueueUrlKeys,
      Vector("jobQueueUrl", "jobDeadLetterQueueUrl")
    )
    assertEquals(
      frozen(ServicesRuntimeConfig.EvidenceIntBounds),
      Vector(("maxContentCodePoints", 0, 20000))
    )
    assertEquals(ServicesRuntimeConfig.GraphPageKeys, Vector("defaultPageSize", "maxPageSize"))
    assertEquals(
      ServicesRuntimeConfig.QueryKeys.takeRight(2),
      Vector("jobQueueUrl", "jobDeadLetterQueueUrl")
    )
    assertEquals(InstanceField.keySet, ServicesRuntimeConfig.InstanceIntBounds.map(_.key).toSet)
    assertEquals(BreakerField.keySet, ServicesRuntimeConfig.BreakerIntBounds.map(_.key).toSet)
  }

  test("every service: each instance and breaker key is required and range-checked") {
    // query.timeoutMs is also bounded by query.maxTimeoutMs; it has its own test below.
    for {
      service <- Services
      b <- ServicesRuntimeConfig.InstanceIntBounds
      if !(service == "query" && b.key == "timeoutMs")
    } checkIntKey(
      anchorOf(service),
      4,
      b.key,
      s"servicesRuntime.$service.${b.key}",
      b,
      c => InstanceField(b.key)(InstanceOf(service)(c)),
      instanceBase(service, b.key)
    )
    for {
      service <- Services
      b <- ServicesRuntimeConfig.BreakerIntBounds
    } checkIntKey(
      anchorOf(service),
      6,
      b.key,
      s"servicesRuntime.$service.breaker.${b.key}",
      b,
      c => BreakerField(b.key)(InstanceOf(service)(c).breaker)
    )
  }

  test("http, query, and evidence integer keys are required and range-checked") {
    val http: Map[String, ServicesRuntimeConfig => Int] = Map(
      "maxBodyBytes" -> (_.http.maxBodyBytes),
      "drainSeconds" -> (_.http.drainSeconds),
      "maxRequestSeconds" -> (_.http.maxRequestSeconds)
    )
    // maxRequestSeconds = 1 and drainSeconds = 1 satisfy their `* 1000 > maxTimeoutMs` rules only
    // with low timeouts.
    ServicesRuntimeConfig.HttpIntBounds.foreach { b =>
      val base = if (b.key == "maxBodyBytes") ExampleText else LowTimeouts
      checkIntKey(
        "\n  http:\n",
        4,
        b.key,
        s"servicesRuntime.http.${b.key}",
        b,
        http(b.key),
        base
      )
    }
    // The client timeouts have their own ordering test below.
    val query: Map[String, ServicesRuntimeConfig => Int] = Map(
      "maxQuestionCodePoints" -> (_.query.maxQuestionCodePoints),
      "idempotencyTtlSeconds" -> (_.query.idempotencyTtlSeconds),
      "jobTtlSeconds" -> (_.query.jobTtlSeconds),
      "workerConcurrency" -> (_.query.workerConcurrency),
      "jobMaxReceiveCount" -> (_.query.jobMaxReceiveCount),
      "jobVisibilityTimeoutSeconds" -> (_.query.jobVisibilityTimeoutSeconds),
      "jobReceiveWaitTimeSeconds" -> (_.query.jobReceiveWaitTimeSeconds),
      "jobReceiveBatchSize" -> (_.query.jobReceiveBatchSize)
    )
    assertEquals(
      query.keySet ++ Set("minTimeoutMs", "defaultTimeoutMs", "maxTimeoutMs"),
      ServicesRuntimeConfig.QueryIntBounds.map(_.key).toSet,
      "every query integer key is range-tested"
    )
    // Bases where the key's rule admits both bounds: a 1 s visibility needs maxTimeoutMs < 1000; a
    // 20 s long poll needs apiCallAttemptTimeoutMs > 20000.
    val baseOf =
      Map("jobVisibilityTimeoutSeconds" -> LowTimeouts, "jobReceiveWaitTimeSeconds" -> LongAttempt)
    ServicesRuntimeConfig.QueryIntBounds.filter(b => query.contains(b.key)).foreach { b =>
      checkIntKey(
        anchorOf("query"),
        4,
        b.key,
        s"servicesRuntime.query.${b.key}",
        b,
        query(b.key),
        baseOf.getOrElse(b.key, ExampleText)
      )
    }
    val ev = ServicesRuntimeConfig.EvidenceIntBounds.head
    checkIntKey(
      anchorOf("evidence"),
      4,
      ev.key,
      "servicesRuntime.evidence.maxContentCodePoints",
      ev,
      _.evidence.maxContentCodePoints
    )
  }

  test("query client timeouts: each within 1..300000 and min <= default <= max") {
    val q = anchorOf("query")
    def t(min: String, default: String, max: String): String = {
      val a = setIn(ExampleText, q, 4, "minTimeoutMs", min)
      val b = setIn(a, q, 4, "defaultTimeoutMs", default)
      setIn(b, q, 4, "maxTimeoutMs", max)
    }
    val equal = ok(Section, t("20000", "20000", "20000")).query
    assertEquals(
      (equal.minTimeoutMs, equal.defaultTimeoutMs, equal.maxTimeoutMs),
      (20000, 20000, 20000)
    )
    // maxTimeoutMs reads up to 300000, but `http.drainSeconds * 1000 > maxTimeoutMs` with
    // drainSeconds <= 120 caps a valid configuration at 119999 (and `http.maxRequestSeconds * 1000
    // > maxTimeoutMs` with maxRequestSeconds <= 300 at 299999).
    val h = "\n  http:\n"
    def topHttp(text: String): String =
      setIn(setIn(text, h, 4, "maxRequestSeconds", "300"), h, 4, "drainSeconds", "120")
    val longest = topHttp(t("1", "20000", "119999"))
    val wide = ok(Whole, longest).servicesRuntime.query
    assertEquals((wide.minTimeoutMs, wide.maxTimeoutMs), (1, 119999))
    assertEquals(
      errorPaths(Section, topHttp(t("1", "20000", "120000"))),
      Vector("servicesRuntime.http.drainSeconds")
    )
    val atRangeTop = topHttp(t("1", "20000", "300000"))
    assertEquals(
      errorPaths(Section, atRangeTop),
      Vector("servicesRuntime.http.maxRequestSeconds", "servicesRuntime.http.drainSeconds")
    )
    assertEquals(
      errorPaths(Section, t("20001", "20000", "45000")),
      Vector("servicesRuntime.query.defaultTimeoutMs")
    )
    assertEquals(
      errorPaths(Section, t("16000", "45001", "45000")),
      Vector("servicesRuntime.query.defaultTimeoutMs")
    )
    assertEquals(
      errorPaths(Section, t("0", "20000", "45000")),
      Vector("servicesRuntime.query.minTimeoutMs")
    )
    assertEquals(
      errorPaths(Section, t("16000", "20000", "300001")),
      Vector("servicesRuntime.query.maxTimeoutMs")
    )
    assertEquals(
      errorPaths(Section, t("16000", "300001", "45000")),
      Vector("servicesRuntime.query.defaultTimeoutMs"),
      "a range error is reported alone, before the ordering"
    )
    assertEquals(
      errorPaths(Section, removeIn(ExampleText, q, 4, "defaultTimeoutMs")),
      Vector("servicesRuntime.query.defaultTimeoutMs")
    )
  }

  test("graph page sizes: positive, default <= max") {
    val g = anchorOf("graph")
    val one = setIn(setIn(ExampleText, g, 4, "defaultPageSize", "1"), g, 4, "maxPageSize", "1")
    val c = ok(Whole, one).servicesRuntime.graph
    assertEquals((c.defaultPageSize, c.maxPageSize), (1, 1))
    assertEquals(
      errorPaths(Section, setIn(ExampleText, g, 4, "defaultPageSize", "0")),
      Vector("servicesRuntime.graph.defaultPageSize")
    )
    assertEquals(
      errorPaths(Section, setIn(ExampleText, g, 4, "maxPageSize", "0")),
      Vector("servicesRuntime.graph.maxPageSize")
    )
    assertEquals(
      errorPaths(
        Section,
        setIn(ExampleText, g, 4, "defaultPageSize", "26").pipe(t =>
          setIn(t, g, 4, "maxPageSize", "25")
        )
      ),
      Vector("servicesRuntime.graph.defaultPageSize")
    )
    assertEquals(
      errorPaths(Section, removeIn(ExampleText, g, 4, "maxPageSize")),
      Vector("servicesRuntime.graph.maxPageSize")
    )
  }

  test("cross-section: query.defaultTimeoutMs must exceed operations.synchronousDeadlineMs") {
    val q = anchorOf("query")
    val lowMin = setIn(ExampleText, q, 4, "minTimeoutMs", "1000")
    val atDeadline = setIn(lowMin, q, 4, "defaultTimeoutMs", "15000")
    assertEquals(ok(Section, atDeadline).query.defaultTimeoutMs, 15000, "the section alone")
    assertEquals(errorPaths(Whole, atDeadline), Vector("servicesRuntime.query.defaultTimeoutMs"))
    val above = setIn(lowMin, q, 4, "defaultTimeoutMs", "15001")
    assertEquals(ok(Whole, above).servicesRuntime.query.defaultTimeoutMs, 15001)
    val raised = replaceOnce(
      ExampleText,
      "  synchronousDeadlineMs: 15000\n",
      "  synchronousDeadlineMs: 20000\n"
    )
    assertEquals(errorPaths(Whole, raised), Vector("servicesRuntime.query.defaultTimeoutMs"))
    // When operations itself is broken, only its own error is reported.
    val broken =
      replaceOnce(atDeadline, "  synchronousDeadlineMs: 15000\n", "  synchronousDeadlineMs: 0\n")
    assertEquals(errorPaths(Whole, broken), Vector("operations.synchronousDeadlineMs"))
    val s = ok(Section, ExampleText)
    assert(ServicesRuntimeConfig.checkOperations(s, OperationsConfig(19999, 2, 8)).isRight)
    assert(ServicesRuntimeConfig.checkOperations(s, OperationsConfig(20000, 2, 8)).isLeft)
  }

  test("cross-section: graph.maxPageSize must not exceed retrieval.graphLimit") {
    val g = anchorOf("graph")
    assertEquals(ok(Whole, ExampleText).servicesRuntime.graph.maxPageSize, 100, "at the limit")
    val over = setIn(ExampleText, g, 4, "maxPageSize", "101")
    assertEquals(ok(Section, over).graph.maxPageSize, 101, "the section alone has no retrieval")
    assertEquals(errorPaths(Whole, over), Vector("servicesRuntime.graph.maxPageSize"))
    val lowered = replaceOnce(ExampleText, "  graphLimit: 100\n", "  graphLimit: 99\n")
    assertEquals(errorPaths(Whole, lowered), Vector("servicesRuntime.graph.maxPageSize"))
    val broken = replaceOnce(over, "  graphLimit: 100\n", "  graphLimit: 0\n")
    assertEquals(errorPaths(Whole, broken), Vector("retrieval.graphLimit"))
  }

  test("cross-section: neither job queue URL is an embedding queue") {
    val embedding = Env("SCHOLARCHAIN_EMBEDDING_QUEUE_URL")
    val dlq = Env("SCHOLARCHAIN_EMBEDDING_DLQ_URL")
    Vector(embedding, dlq).foreach { url =>
      val env = Env + ("SCHOLARCHAIN_QUERY_JOB_QUEUE_URL" -> url)
      assertEquals(ok(Section, ExampleText, env).query.jobQueueUrl, url)
      assertEquals(errorPaths(Whole, ExampleText, env), Vector("servicesRuntime.query.jobQueueUrl"))
      val dlqEnv = Env + ("SCHOLARCHAIN_QUERY_JOB_DLQ_URL" -> url)
      assertEquals(ok(Section, ExampleText, dlqEnv).query.jobDeadLetterQueueUrl, url)
      assertEquals(
        errorPaths(Whole, ExampleText, dlqEnv),
        Vector("servicesRuntime.query.jobDeadLetterQueueUrl")
      )
    }
    val both = Env + ("SCHOLARCHAIN_QUERY_JOB_QUEUE_URL" -> embedding) +
      ("SCHOLARCHAIN_QUERY_JOB_DLQ_URL" -> dlq)
    assertEquals(
      errorPaths(Whole, ExampleText, both),
      Vector("servicesRuntime.query.jobQueueUrl", "servicesRuntime.query.jobDeadLetterQueueUrl")
    )
  }

  test("job dead-letter queue: one placeholder, a standard SQS URL, differs from the job queue") {
    val q = anchorOf("query")
    val path = "servicesRuntime.query.jobDeadLetterQueueUrl"
    assertEquals(
      errorPaths(Section, setIn(ExampleText, q, 4, "jobDeadLetterQueueUrl", "\"" + JobDlq + "\"")),
      Vector(path)
    )
    val templated = setIn(
      ExampleText,
      q,
      4,
      "jobDeadLetterQueueUrl",
      "\"https://${SCHOLARCHAIN_QUERY_JOB_DLQ_HOST}/000000000000/q\""
    )
    assertEquals(
      errorPaths(
        Section,
        templated,
        Env + ("SCHOLARCHAIN_QUERY_JOB_DLQ_HOST" -> "sqs.test-region-1.amazonaws.com")
      ),
      Vector(path)
    )
    Vector(JobDlq + ".fifo", "https://sqs.test-region-1.amazonaws.com/0000/q").foreach { url =>
      assertEquals(
        errorPaths(Section, ExampleText, Env + ("SCHOLARCHAIN_QUERY_JOB_DLQ_URL" -> url)),
        Vector(path),
        url
      )
    }
    val same = Env + ("SCHOLARCHAIN_QUERY_JOB_DLQ_URL" -> JobQueue)
    val es = errs(Section, ExampleText, same)
    assertEquals(es.map(_.path), Vector(path))
    assert(!es.head.message.contains(JobQueue), "messages never quote values")
    assertEquals(errorPaths(Whole, ExampleText, same), Vector(path))
    assertEquals(
      errorPaths(Section, removeIn(ExampleText, q, 4, "jobDeadLetterQueueUrl")),
      Vector(path)
    )
    assert(
      ConfigLoader.fromText(ExampleText, "test.yaml", Env - "SCHOLARCHAIN_QUERY_JOB_DLQ_URL").isLeft
    )
  }

  test("job visibility timeout exceeds the worst-case job batch time") {
    val q = anchorOf("query")
    val path = "servicesRuntime.query.jobVisibilityTimeoutSeconds"
    def vis(text: String, seconds: Int) =
      setIn(text, q, 4, "jobVisibilityTimeoutSeconds", seconds.toString)
    // Example: batch 2, workerConcurrency 2 -> 1 round of maxTimeoutMs 45000 -> minimum 46 s.
    assertEquals(
      ok(Whole, vis(ExampleText, 46)).servicesRuntime.query.jobVisibilityTimeoutSeconds,
      46
    )
    assertEquals(errorPaths(Section, vis(ExampleText, 45)), Vector(path))
    assertEquals(errorPaths(Whole, vis(ExampleText, 45)), Vector(path))
    val es = errs(Section, vis(ExampleText, 45), Env)
    assert(es.head.message.contains("45000 ms"), es.head.message)
    assert(es.head.message.contains("minimum jobVisibilityTimeoutSeconds is 46"), es.head.message)
    // workerConcurrency 1 with batch 2 -> 2 sequential rounds -> 90000 ms.
    val serial = setIn(ExampleText, q, 4, "workerConcurrency", "1")
    assertEquals(errorPaths(Section, vis(serial, 90)), Vector(path))
    assertEquals(ok(Section, vis(serial, 91)).query.jobVisibilityTimeoutSeconds, 91)
    // batch 10 with workerConcurrency 3 -> ceil(10 / 3) = 4 rounds -> 180000 ms.
    val waves =
      setIn(setIn(ExampleText, q, 4, "jobReceiveBatchSize", "10"), q, 4, "workerConcurrency", "3")
    assertEquals(errorPaths(Section, vis(waves, 180)), Vector(path))
    assertEquals(ok(Section, vis(waves, 181)).query.jobVisibilityTimeoutSeconds, 181)
    // workerConcurrency above the batch size runs the whole batch in one round.
    val wide =
      setIn(setIn(ExampleText, q, 4, "jobReceiveBatchSize", "10"), q, 4, "workerConcurrency", "64")
    assertEquals(errorPaths(Section, vis(wide, 45)), Vector(path))
    assertEquals(ok(Section, vis(wide, 46)).query.jobVisibilityTimeoutSeconds, 46)
    // Raising maxTimeoutMs raises the minimum (drainSeconds raised too, so only this rule binds).
    val longer = setIn(
      setIn(ExampleText, q, 4, "maxTimeoutMs", "100000"),
      "\n  http:\n",
      4,
      "drainSeconds",
      "120"
    )
    assertEquals(errorPaths(Section, vis(longer, 100)), Vector(path))
    assertEquals(ok(Section, vis(longer, 101)).query.maxTimeoutMs, 100000)
    // A range error elsewhere in the section is reported alone.
    assertEquals(
      errorPaths(Section, vis(setIn(ExampleText, q, 4, "jobReceiveBatchSize", "11"), 1)),
      Vector("servicesRuntime.query.jobReceiveBatchSize")
    )
  }

  test("worstCaseJobBatchMs and minJobVisibilityTimeoutSeconds") {
    import ServicesRuntimeConfig.{minJobVisibilityTimeoutSeconds, worstCaseJobBatchMs}
    assertEquals(worstCaseJobBatchMs(1, 1, 1), 1L)
    assertEquals(worstCaseJobBatchMs(2, 2, 45000), 45000L)
    assertEquals(worstCaseJobBatchMs(2, 1, 45000), 90000L)
    assertEquals(worstCaseJobBatchMs(10, 3, 1000), 4000L)
    assertEquals(worstCaseJobBatchMs(10, 5, 1000), 2000L)
    assertEquals(worstCaseJobBatchMs(10, 64, 1000), 1000L)
    // The largest in-range value still fits below the 43200 s visibility maximum.
    assertEquals(worstCaseJobBatchMs(10, 1, 300000), 3000000L)
    assert(3000000L < EmbeddingQueueConfig.MaxVisibilityTimeoutSeconds.toLong * 1000L)
    assertEquals(minJobVisibilityTimeoutSeconds(2, 2, 45000), 46L)
    assertEquals(minJobVisibilityTimeoutSeconds(2, 2, 45500), 46L)
    assertEquals(minJobVisibilityTimeoutSeconds(2, 2, 46000), 47L)
    Vector((0, 1, 1), (1, 0, 1), (1, 1, 0)).foreach { case (b, c, m) =>
      intercept[IllegalArgumentException](worstCaseJobBatchMs(b, c, m))
    }
  }

  test("cross-section: the job long poll ends before the storage HTTP client gives up") {
    val q = anchorOf("query")
    val path = "servicesRuntime.query.jobReceiveWaitTimeSeconds"
    def wait(text: String, s: Int) = setIn(text, q, 4, "jobReceiveWaitTimeSeconds", s.toString)
    def http(text: String, key: String, ms: Int): String = {
      val i = text.indexOf("\nstorageRuntime:\n")
      val marker = s"\n    $key: "
      val at = text.indexOf(marker, i)
      assert(i >= 0 && at > i, key)
      val end = text.indexOf('\n', at + 1)
      text.substring(0, at + marker.length) + ms + text.substring(end)
    }
    // Example: socketTimeoutMs 30000, apiCallAttemptTimeoutMs 20000.
    assertEquals(
      ok(Whole, wait(ExampleText, 19)).servicesRuntime.query.jobReceiveWaitTimeSeconds,
      19
    )
    assertEquals(
      ok(Section, wait(ExampleText, 20)).query.jobReceiveWaitTimeSeconds,
      20,
      "section alone"
    )
    assertEquals(errorPaths(Whole, wait(ExampleText, 20)), Vector(path), "attempt timeout")
    val socket = http(http(ExampleText, "apiCallAttemptTimeoutMs", 25000), "socketTimeoutMs", 19000)
    assertEquals(errorPaths(Whole, wait(socket, 19)), Vector(path), "socket timeout")
    assertEquals(ok(Whole, wait(socket, 18)).servicesRuntime.query.jobReceiveWaitTimeSeconds, 18)
    val bothLow =
      http(http(ExampleText, "apiCallAttemptTimeoutMs", 15000), "socketTimeoutMs", 15000)
    assertEquals(errorPaths(Whole, wait(bothLow, 15)), Vector(path, path), "both bounds")
    // When storageRuntime.http itself is broken, only its own error is reported.
    val broken = http(wait(ExampleText, 20), "socketTimeoutMs", 0)
    assertEquals(errorPaths(Whole, broken), Vector("storageRuntime.http.socketTimeoutMs"))
    val s = ok(Section, ExampleText)
    val h = StorageHttpConfig(50, 2000, 30000, 10000, 600000L, 60000, 10001)
    assert(ServicesRuntimeConfig.checkStorageHttp(s, h).isRight)
    assert(ServicesRuntimeConfig.checkStorageHttp(
      s,
      h.copy(apiCallAttemptTimeoutMs = 10000)
    ).isLeft)
    assert(ServicesRuntimeConfig.checkStorageHttp(s, h.copy(socketTimeoutMs = 10000)).isLeft)
  }

  test("http.maxRequestSeconds * 1000 must exceed query.maxTimeoutMs") {
    val h = "\n  http:\n"
    val q = anchorOf("query")
    val path = "servicesRuntime.http.maxRequestSeconds"
    val equal = setIn(ExampleText, h, 4, "maxRequestSeconds", "45")
    assertEquals(errorPaths(Section, equal), Vector(path))
    assertEquals(errorPaths(Whole, equal), Vector(path))
    assert(errs(Section, equal, Env).head.message.contains("query.maxTimeoutMs (45000)"))
    assertEquals(
      ok(
        Whole,
        setIn(ExampleText, h, 4, "maxRequestSeconds", "46")
      ).servicesRuntime.http.maxRequestSeconds,
      46
    )
    // drainSeconds at its top, so only the request bound binds.
    val drained = setIn(ExampleText, h, 4, "drainSeconds", "120")
    val raised =
      setIn(setIn(drained, q, 4, "maxTimeoutMs", "110000"), h, 4, "maxRequestSeconds", "110")
    assertEquals(errorPaths(Section, raised), Vector(path))
    assertEquals(
      ok(Section, setIn(raised, q, 4, "maxTimeoutMs", "109999")).query.maxTimeoutMs,
      109999
    )
    // When either side is broken, only that side's error is reported.
    val queryBroken = setIn(equal, q, 4, "maxTimeoutMs", "300001")
    assertEquals(errorPaths(Section, queryBroken), Vector("servicesRuntime.query.maxTimeoutMs"))
    val httpBroken = setIn(raised, h, 4, "drainSeconds", "121")
    assertEquals(errorPaths(Section, httpBroken), Vector("servicesRuntime.http.drainSeconds"))
  }

  test("http.drainSeconds * 1000 must exceed query.maxTimeoutMs (in-flight work ends on SIGTERM)") {
    val h = "\n  http:\n"
    val q = anchorOf("query")
    val path = "servicesRuntime.http.drainSeconds"
    def drain(text: String, s: Int) = setIn(text, h, 4, "drainSeconds", s.toString)
    // Example: maxTimeoutMs 45000 -> drainSeconds 46 is the smallest valid value.
    assertEquals(ok(Whole, drain(ExampleText, 46)).servicesRuntime.http.drainSeconds, 46)
    Vector(45, 20, 1).foreach { s =>
      assertEquals(errorPaths(Section, drain(ExampleText, s)), Vector(path), s"drain $s")
      assertEquals(errorPaths(Whole, drain(ExampleText, s)), Vector(path), s"whole drain $s")
    }
    val es = errs(Section, drain(ExampleText, 45), Env)
    assert(es.head.message.contains("query.maxTimeoutMs (45000)"), es.head.message)
    // Raising maxTimeoutMs to the drain window breaks the rule; one below keeps it.
    val raised = setIn(ExampleText, q, 4, "maxTimeoutMs", "60000")
    assertEquals(errorPaths(Section, raised), Vector(path))
    assertEquals(
      ok(Section, setIn(raised, q, 4, "maxTimeoutMs", "59999")).query.maxTimeoutMs,
      59999
    )
    // Both http bounds broken at once: one error each, request bound first.
    val both = setIn(drain(ExampleText, 45), h, 4, "maxRequestSeconds", "45")
    assertEquals(
      errorPaths(Section, both),
      Vector("servicesRuntime.http.maxRequestSeconds", path)
    )
    // When either side is broken, only that side's error is reported.
    val httpBroken = setIn(drain(ExampleText, 45), h, 4, "maxBodyBytes", "1")
    assertEquals(errorPaths(Section, httpBroken), Vector("servicesRuntime.http.maxBodyBytes"))
    val queryBroken = setIn(drain(ExampleText, 45), q, 4, "workerConcurrency", "0")
    assertEquals(
      errorPaths(Section, queryBroken),
      Vector("servicesRuntime.query.workerConcurrency")
    )
  }

  test("query.timeoutMs is reserved twice from a last delivery: 2 * timeoutMs < maxTimeoutMs") {
    val q = anchorOf("query")
    val path = "servicesRuntime.query.timeoutMs"
    // With the workflow deadline at 1 ms only the in-section rule binds. Required, an integer
    // literal, 1 accepted, and 22499 (2 * 22499 = 44998 < 45000) the largest accepted value; 0 is out
    // of range and 22500 (2 * 22500 = maxTimeoutMs) breaks the rule, both at the key's path.
    checkIntKey(
      q,
      4,
      "timeoutMs",
      path,
      ServicesRuntimeConfig.IntBound("timeoutMs", 1, 22499),
      _.query.instance.timeoutMs,
      base = withDeadline(ExampleText, 1)
    )
    // The reviewer's failure input (F1): timeoutMs 25000, maxTimeoutMs 45000, jobMaxReceiveCount 1.
    // It satisfies the old rule (25000 < 45000), but a last delivery's workflow would get
    // 45000 - 50000 < 0 ms, and with one receive every delivery is a last delivery.
    val f1 = setIn(setIn(ExampleText, q, 4, "timeoutMs", "25000"), q, 4, "jobMaxReceiveCount", "1")
    val es = errs(Section, f1, Env)
    assertEquals(es.map(_.path), Vector(path))
    assert(es.head.message.contains("maxTimeoutMs (45000)"), es.head.message)
    assert(es.head.message.contains("leaving its workflow -5000 ms"), es.head.message)
    // Through ServicesConfig it is the same single error: the cross rule is not checked on top.
    assertEquals(errorPaths(Whole, f1), Vector(path))
    assertEquals(errorPaths(Whole, withDeadline(f1, 1)), Vector(path))
    // Just below the old bound (maxTimeoutMs - 1) is rejected too; so are the range top 300000
    // (reported as the rule, not as a range error); above the range it is a range error alone.
    Vector("44999", "22500", "300000", "300001").foreach { t =>
      assertEquals(errorPaths(Section, setIn(ExampleText, q, 4, "timeoutMs", t)), Vector(path), t)
    }
    // Exact boundary on maxTimeoutMs: with timeoutMs 3000, maxTimeoutMs 6000 (= 2 * 3000) is
    // rejected and 6001 accepted by the section (client timeouts lowered to keep the order).
    def maxAt(m: Int) = Vector("minTimeoutMs", "defaultTimeoutMs", "maxTimeoutMs")
      .foldLeft(ExampleText)((acc, k) => setIn(acc, q, 4, k, m.toString))
    assertEquals(errorPaths(Section, maxAt(6000)), Vector(path))
    assertEquals(ok(Section, maxAt(6001)).query.maxTimeoutMs, 6001)
    assertEquals(errorPaths(Whole, withDeadline(maxAt(6000), 1)), Vector(path))
    // The other services' timeoutMs are not bound by query.maxTimeoutMs.
    Vector("jobs", "evidence", "graph", "explain").foreach { s =>
      assertEquals(
        InstanceOf(s)(ok(Section, setIn(ExampleText, anchorOf(s), 4, "timeoutMs", "300000")))
          .timeoutMs,
        300000,
        s
      )
    }
  }

  test("lastDeliveryWorkflowBudgetMs is maxTimeoutMs - 2 * timeoutMs, without overflow") {
    assertEquals(ServicesRuntimeConfig.lastDeliveryWorkflowBudgetMs(45000, 3000), 39000L)
    assertEquals(ServicesRuntimeConfig.lastDeliveryWorkflowBudgetMs(45000, 25000), -5000L)
    assertEquals(ServicesRuntimeConfig.lastDeliveryWorkflowBudgetMs(6001, 3000), 1L)
    assertEquals(ServicesRuntimeConfig.lastDeliveryWorkflowBudgetMs(6000, 3000), 0L)
    assertEquals(
      ServicesRuntimeConfig.lastDeliveryWorkflowBudgetMs(Int.MaxValue, Int.MaxValue),
      -Int.MaxValue.toLong
    )
  }

  test("cross-section: maxTimeoutMs - 2 * timeoutMs must exceed operations.synchronousDeadlineMs") {
    val q = anchorOf("query")
    val path = "servicesRuntime.query.timeoutMs"
    // Example: 45000 - 2 * 3000 = 39000 > 15000.
    assertEquals(ok(Whole, ExampleText).servicesRuntime.query.instance.timeoutMs, 3000)
    // Exact boundary: timeoutMs 15000 leaves 45000 - 30000 = 15000 = the deadline, rejected (only
    // by ServicesConfig; the section alone accepts it); maxTimeoutMs 45001 leaves 15001, accepted.
    val atDeadline = setIn(ExampleText, q, 4, "timeoutMs", "15000")
    assertEquals(ok(Section, atDeadline).query.instance.timeoutMs, 15000, "the section alone")
    val es = errs(Whole, atDeadline, Env)
    assertEquals(es.map(_.path), Vector(path))
    assert(
      es.head.message.contains("maxTimeoutMs (45000) - 2 * timeoutMs (15000) = 15000 ms"),
      es.head.message
    )
    assert(es.head.message.contains("operations.synchronousDeadlineMs (15000)"), es.head.message)
    val above = setIn(atDeadline, q, 4, "maxTimeoutMs", "45001")
    assertEquals(ok(Whole, above).servicesRuntime.query.maxTimeoutMs, 45001)
    // timeoutMs one below the boundary is accepted (45000 - 29998 = 15002).
    assertEquals(
      ok(Whole, setIn(ExampleText, q, 4, "timeoutMs", "14999")).servicesRuntime.query.instance
        .timeoutMs,
      14999
    )
    // Raising the deadline to the budget breaks it; one below keeps it (defaultTimeoutMs raised so
    // the other operations rule holds).
    val highDefault = setIn(ExampleText, q, 4, "defaultTimeoutMs", "40000")
    assertEquals(errorPaths(Whole, withDeadline(highDefault, 39000)), Vector(path))
    assertEquals(
      ok(Whole, withDeadline(highDefault, 38999)).scholarChain.operations.synchronousDeadlineMs,
      38999
    )
    // Both operations rules broken: one error each, defaultTimeoutMs first.
    assertEquals(
      errorPaths(Whole, withDeadline(ExampleText, 39000)),
      Vector("servicesRuntime.query.defaultTimeoutMs", path)
    )
    // When operations itself is broken, only its own error is reported.
    assertEquals(
      errorPaths(Whole, withDeadline(atDeadline, 0)),
      Vector("operations.synchronousDeadlineMs")
    )
    // checkOperations directly, on the example section.
    val s = ok(Section, ExampleText)
    assert(ServicesRuntimeConfig.checkOperations(s, OperationsConfig(19999, 2, 8)).isRight)
    val both = ServicesRuntimeConfig.checkOperations(s, OperationsConfig(39000, 2, 8))
    assertEquals(
      both.fold(_.map(_.path), _ => Vector.empty),
      Vector("servicesRuntime.query.defaultTimeoutMs", path)
    )
    val budgetOnly = ServicesRuntimeConfig.checkOperations(
      s.copy(query = s.query.copy(defaultTimeoutMs = 45000)),
      OperationsConfig(39000, 2, 8)
    )
    assertEquals(budgetOnly.fold(_.map(_.path), _ => Vector.empty), Vector(path))
    assert(
      ServicesRuntimeConfig.checkOperations(
        s.copy(query = s.query.copy(defaultTimeoutMs = 45000)),
        OperationsConfig(38999, 2, 8)
      ).isRight
    )
  }

  test("every service: readinessCacheMs must be >= readinessProbeTimeoutMs") {
    Services.foreach { s =>
      val a = anchorOf(s)
      val path = s"servicesRuntime.$s.readinessCacheMs"
      def set(text: String, probe: Int, cache: Int): String =
        setIn(
          setIn(text, a, 4, "readinessProbeTimeoutMs", probe.toString),
          a,
          4,
          "readinessCacheMs",
          cache.toString
        )
      val equal = InstanceOf(s)(ok(Section, set(ExampleText, 2000, 2000)))
      assertEquals((equal.readinessProbeTimeoutMs, equal.readinessCacheMs), (2000, 2000), s)
      assertEquals(errorPaths(Section, set(ExampleText, 2000, 1999)), Vector(path), s)
      assertEquals(errorPaths(Whole, set(ExampleText, 2000, 1999)), Vector(path), s"whole $s")
      // Raising the probe timeout above the cache TTL is reported at the cache key.
      assertEquals(errorPaths(Section, set(ExampleText, 5001, 5000)), Vector(path), s)
      val es = errs(Section, set(ExampleText, 2000, 1999), Env)
      assert(es.head.message.contains("readinessProbeTimeoutMs (2000)"), es.head.message)
      // A range error on either key is reported alone.
      assertEquals(
        errorPaths(Section, set(ExampleText, 0, 1000)),
        Vector(s"servicesRuntime.$s.readinessProbeTimeoutMs"),
        s
      )
      assertEquals(errorPaths(Section, set(ExampleText, 2000, 999)), Vector(path), s)
    }
    // Only the broken service is reported.
    val one = setIn(ExampleText, anchorOf("graph"), 4, "readinessCacheMs", "1500")
    assertEquals(errorPaths(Section, one), Vector("servicesRuntime.graph.readinessCacheMs"))
  }

  test("the example's contract comments match ServicesRuntimeConfig") {
    val start = ExampleText.indexOf("\nservicesRuntime:\n")
    val end = ExampleText.indexOf("\n\n", start + 1)
    assert(start >= 0 && end > start)
    // Placeholder keys in the example are exactly PlaceholderKeys (paths below servicesRuntime).
    val lines = ExampleText.substring(start + 1, end).split("\n").toVector.drop(1)
    val Line = """^( *)([A-Za-z][A-Za-z0-9]*):(.*)$""".r
    val placeholders = lines.foldLeft((Vector.empty[(Int, String)], Vector.empty[String])) {
      case ((stack, found), Line(indent, key, rest)) =>
        val depth = indent.length / 2
        val parents = stack.filter(_._1 < depth)
        val path = (parents.map(_._2) :+ key).mkString(".")
        (parents :+ (depth -> key), if (rest.contains("${")) found :+ path else found)
      case (acc, _) => acc
    }._2
    assertEquals(placeholders, ServicesRuntimeConfig.PlaceholderKeys)
    // The comment block above the section names every placeholder key and every rule.
    val commentStart = ExampleText.lastIndexOf("\n\n", start) + 2
    val comment = ExampleText.substring(commentStart, start).split("\n").toVector
      .map(_.stripPrefix("#").trim).mkString(" ")
    assert(!comment.contains("Only binding.graphRunId"), comment)
    val listed = {
      val lead = "Exactly six values are placeholders: "
      val from = comment.indexOf(lead)
      val to = comment.indexOf("; every other value is a literal", from)
      assert(from >= 0 && to > from, comment)
      comment.substring(from + lead.length, to).split(", | and ").toVector.map(_.trim)
    }
    assertEquals(listed, ServicesRuntimeConfig.PlaceholderKeys)
    assertEquals(ServicesRuntimeConfig.PlaceholderKeys.size, 6)
    Vector(
      "query.minTimeoutMs <= query.defaultTimeoutMs <= query.maxTimeoutMs",
      "graph.defaultPageSize <= graph.maxPageSize",
      "2 * query.timeoutMs < query.maxTimeoutMs",
      "query.jobDeadLetterQueueUrl differs from query.jobQueueUrl",
      "job visibility timeout",
      "tables.queryJobs differs from tables.idempotency",
      "readinessCacheMs >= readinessProbeTimeoutMs",
      "http.maxRequestSeconds * 1000 > query.maxTimeoutMs",
      "http.drainSeconds * 1000 > query.maxTimeoutMs",
      "query.defaultTimeoutMs > operations.synchronousDeadlineMs",
      "query.maxTimeoutMs - 2 * query.timeoutMs > operations.synchronousDeadlineMs",
      "graph.maxPageSize <= retrieval.graphLimit",
      "embeddingQueue.queueUrl and embeddingQueue.deadLetterQueueUrl",
      "query.jobReceiveWaitTimeSeconds * 1000 < storageRuntime.http.socketTimeoutMs and storageRuntime.http.apiCallAttemptTimeoutMs",
      "dynamodb.tables"
    ).foreach(rule => assert(comment.contains(rule), s"comment misses '$rule': $comment"))
    // The file header's placeholder list names every servicesRuntime placeholder key.
    val header = ExampleText.substring(0, ExampleText.indexOf("\nconfigVersion:"))
      .split("\n").toVector.map(_.stripPrefix("#").trim).mkString(" ")
    ServicesRuntimeConfig.PlaceholderKeys.foreach { k =>
      val wildcard = k.takeWhile(_ != '.') + ".*"
      assert(
        header.contains(s"servicesRuntime.$k") || header.contains(s"servicesRuntime.$wildcard"),
        s"header misses servicesRuntime.$k"
      )
    }
  }

  test("tables: two placeholders, distinct, exactly the documented keys") {
    val t = "\n  tables:\n"
    assertEquals(
      ok(Section, ExampleText).tables.all,
      Vector("queryJobs" -> "dummy-query-job", "idempotency" -> "dummy-idempotency")
    )
    TablesPaths.foreach { case (key, variable) =>
      val path = s"servicesRuntime.tables.$key"
      assertEquals(
        errorPaths(Section, setIn(ExampleText, t, 4, key, "\"literal-table\"")),
        Vector(path),
        key
      )
      val templated = setIn(ExampleText, t, 4, key, "\"prefix-${" + variable + "}\"")
      assertEquals(errorPaths(Section, templated), Vector(path), s"templated $key")
      assertEquals(
        errorPaths(Section, removeIn(ExampleText, t, 4, key)),
        Vector(path),
        s"missing $key"
      )
      assertEquals(
        errorPaths(Whole, removeIn(ExampleText, t, 4, key)),
        Vector(path),
        s"whole missing $key"
      )
      assert(
        ConfigLoader.fromText(ExampleText, "test.yaml", Env - variable).isLeft,
        s"unset $variable"
      )
    }
    val same = Env + ("SCHOLARCHAIN_DDB_IDEMPOTENCY_TABLE" -> "dummy-query-job")
    val es = errs(Section, ExampleText, same)
    assertEquals(es.map(_.path), Vector("servicesRuntime.tables"))
    assert(es.head.message.contains("queryJobs, idempotency"), es.head.message)
    assert(!es.head.message.contains("dummy-query-job"), "messages never quote values")
    assertEquals(errorPaths(Whole, ExampleText, same), Vector("servicesRuntime.tables"))
    val unknown = insertAfter(
      ExampleText,
      t,
      4,
      "idempotency",
      "    sessions: \"${SCHOLARCHAIN_DDB_IDEMPOTENCY_TABLE}\""
    )
    assertEquals(errorPaths(Section, unknown), Vector("servicesRuntime.tables.sessions"))
    val block =
      "  tables:\n    queryJobs: \"${SCHOLARCHAIN_DDB_QUERY_JOB_TABLE}\"\n    idempotency: \"${SCHOLARCHAIN_DDB_IDEMPOTENCY_TABLE}\"\n"
    val noTables = replaceOnce(ExampleText, block, "")
    assertEquals(errorPaths(Section, noTables), Vector("servicesRuntime.tables"))
    assertEquals(errorPaths(Whole, noTables), Vector("servicesRuntime.tables"))
    val scalar =
      replaceOnce(ExampleText, block, "  tables: \"${SCHOLARCHAIN_DDB_QUERY_JOB_TABLE}\"\n")
    assertEquals(errorPaths(Section, scalar), Vector("servicesRuntime.tables"))
  }

  test("cross-section: a service table never shares a physical table with dynamodb.tables") {
    val dynamoVars = Vector(
      "runLedger" -> "SCHOLARCHAIN_DDB_RUN_LEDGER_TABLE",
      "entityLinkCache" -> "SCHOLARCHAIN_DDB_ENTITY_LINK_CACHE_TABLE",
      "querySession" -> "SCHOLARCHAIN_DDB_QUERY_SESSION_TABLE",
      "evidenceBundle" -> "SCHOLARCHAIN_DDB_EVIDENCE_BUNDLE_TABLE",
      "artifactRegistry" -> "SCHOLARCHAIN_DDB_ARTIFACT_REGISTRY_TABLE",
      "researcherMetricCache" -> "SCHOLARCHAIN_DDB_RESEARCHER_METRIC_CACHE_TABLE"
    )
    assertEquals(dynamoVars.map(_._1), DynamoDbTables.Keys)
    for {
      (dynamoKey, dynamoVar) <- dynamoVars
      (key, variable) <- TablesPaths
    } {
      val env = Env + (variable -> Env(dynamoVar))
      assertEquals(
        ok(Section, ExampleText, env).tables.all.toMap.apply(key),
        Env(dynamoVar),
        "section alone"
      )
      val es = errs(Whole, ExampleText, env)
      assertEquals(es.map(_.path), Vector(s"servicesRuntime.tables.$key"), s"$key = $dynamoKey")
      assert(es.head.message.contains(s"dynamodb.tables $dynamoKey"), es.head.message)
      assert(!es.head.message.contains(Env(dynamoVar)), "messages never quote values")
    }
    val both = Env +
      ("SCHOLARCHAIN_DDB_QUERY_JOB_TABLE" -> Env("SCHOLARCHAIN_DDB_RUN_LEDGER_TABLE")) +
      ("SCHOLARCHAIN_DDB_IDEMPOTENCY_TABLE" -> Env("SCHOLARCHAIN_DDB_QUERY_SESSION_TABLE"))
    assertEquals(
      errorPaths(Whole, ExampleText, both),
      Vector("servicesRuntime.tables.queryJobs", "servicesRuntime.tables.idempotency")
    )
    // When dynamodb itself is broken, only its own error is reported.
    val broken =
      replaceOnce(ExampleText, "  querySessionTtlSeconds: 86400\n", "  querySessionTtlSeconds: 0\n")
    assertEquals(errorPaths(Whole, broken, both), Vector("dynamodb.querySessionTtlSeconds"))
    val s = ok(Section, ExampleText)
    val tables = DynamoDbTables("a", "b", "c", "d", "e", "f")
    assert(ServicesRuntimeConfig.checkDynamoDb(s, DynamoDbConfig(tables, 86400)).isRight)
    val clash = tables.copy(evidenceBundle = "dummy-idempotency")
    assertEquals(
      ServicesRuntimeConfig.checkDynamoDb(s, DynamoDbConfig(clash, 86400)).left.map(_.map(_.path)),
      Left(Vector("servicesRuntime.tables.idempotency"))
    )
  }

  test("ScholarChainConfig neither reads nor requires servicesRuntime; ServicesConfig does") {
    val without = withoutSection(ExampleText)
    assert(!without.contains("\nservicesRuntime:"))
    assert(ScholarChainConfig.from(doc(without)).isRight)
    assertEquals(errorPaths(Section, without), Vector("servicesRuntime"))
    assertEquals(errorPaths(Whole, without), Vector("servicesRuntime"))
    val scalar = without + "\nservicesRuntime: 5\n"
    assertEquals(errorPaths(Section, scalar), Vector("servicesRuntime"))
    // A broken servicesRuntime never breaks the other runtimes' configuration.
    val broken = setIn(ExampleText, anchorOf("jobs"), 4, "port", "0")
    assert(ScholarChainConfig.from(doc(broken)).isRight)
  }

  test("placeholder keys: graphRunId, erRunId and jobQueueUrl must be exactly one placeholder") {
    val b = "\n  binding:\n"
    val literal = setIn(ExampleText, b, 4, "graphRunId", "\"" + GraphRun + "\"")
    assertEquals(errorPaths(Section, literal), Vector("servicesRuntime.binding.graphRunId"))
    val templated =
      setIn(ExampleText, b, 4, "erRunId", "\"run-${SCHOLARCHAIN_SERVICES_ER_RUN_ID}\"")
    assertEquals(
      errorPaths(Section, templated, Env + ("SCHOLARCHAIN_SERVICES_ER_RUN_ID" -> "b" * 64)),
      Vector("servicesRuntime.binding.erRunId")
    )
    val q = anchorOf("query")
    val queueLiteral = setIn(ExampleText, q, 4, "jobQueueUrl", "\"" + JobQueue + "\"")
    assertEquals(errorPaths(Section, queueLiteral), Vector("servicesRuntime.query.jobQueueUrl"))
    val unset = Env - "SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID"
    assert(ConfigLoader.fromText(ExampleText, "test.yaml", unset).isLeft)
  }

  test("placeholder values are validated: a RunId and a standard SQS queue URL") {
    val secretish = "not-a-run-id-value"
    val badRun = Env + ("SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID" -> secretish)
    val es = errs(Section, ExampleText, badRun)
    assertEquals(es.map(_.path), Vector("servicesRuntime.binding.graphRunId"))
    assert(!es.head.message.contains(secretish), "messages never quote values")
    val upper = Env + ("SCHOLARCHAIN_SERVICES_ER_RUN_ID" -> ("run-" + "A" * 64))
    assertEquals(errorPaths(Section, ExampleText, upper), Vector("servicesRuntime.binding.erRunId"))
    Vector(
      JobQueue + ".fifo",
      "http://sqs.test-region-1.amazonaws.com/000000000000/q",
      "https://sqs.test-region-1.amazonaws.com/0000/q"
    ).foreach { url =>
      val env = Env + ("SCHOLARCHAIN_QUERY_JOB_QUEUE_URL" -> url)
      assertEquals(
        errorPaths(Section, ExampleText, env),
        Vector("servicesRuntime.query.jobQueueUrl"),
        url
      )
    }
  }

  test("every other scalar is literal: a placeholder is rejected, whole or partial") {
    val variable = "SCHOLARCHAIN_SERVICES_TEST_VALUE"
    def env(v: String) = Env + (variable -> v)
    val ph = "\"${" + variable + "}\""
    val cases = Vector(
      (
        "\n  binding:\n",
        4,
        "metricVersion",
        ph,
        "collaboration-metrics-v1",
        "servicesRuntime.binding.metricVersion"
      ),
      ("\n  auth:\n", 4, "apiKeysEnvVar", ph, "SOME_NAME", "servicesRuntime.auth.apiKeysEnvVar"),
      ("\nservicesRuntime:\n", 2, "metricsEnabled", ph, "true", "servicesRuntime.metricsEnabled"),
      ("\n  http:\n", 4, "host", ph, "0.0.0.0", "servicesRuntime.http.host"),
      ("\n  http:\n", 4, "host", "\"0.0.${" + variable + "}\"", "0", "servicesRuntime.http.host"),
      (anchorOf("graph"), 4, "defaultPageSize", ph, "25", "servicesRuntime.graph.defaultPageSize"),
      (
        anchorOf("graph"),
        4,
        "maxPageSize",
        "\"1${" + variable + "}\"",
        "00",
        "servicesRuntime.graph.maxPageSize"
      )
    )
    cases.foreach { case (anchor, indent, key, value, resolved, path) =>
      val text = setIn(ExampleText, anchor, indent, key, value)
      val es = errs(Section, text, env(resolved))
      assertEquals(es.map(_.path), Vector(path), s"$key=$value")
      assert(es.head.message.contains("literal"), es.head.message)
    }
  }

  test("auth.apiKeysEnvVar is an environment variable name, never a value") {
    val a = "\n  auth:\n"
    Vector("A", "SCHOLARCHAIN_API_KEYS_DOCUMENT", "A" * 128, "K_1").foreach { v =>
      assertEquals(
        ok(Section, setIn(ExampleText, a, 4, "apiKeysEnvVar", "\"" + v + "\"")).auth.apiKeysEnvVar,
        v
      )
    }
    Vector("lowercase", "1ABC", "_ABC", "A-B", "A" * 129, "\"\"").foreach { v =>
      val quoted = if (v.startsWith("\"")) v else "\"" + v + "\""
      assertEquals(
        errorPaths(Section, setIn(ExampleText, a, 4, "apiKeysEnvVar", quoted)),
        Vector("servicesRuntime.auth.apiKeysEnvVar"),
        v
      )
    }
  }

  test("http.host, binding.metricVersion and metricsEnabled are validated") {
    val h = "\n  http:\n"
    Vector("0.0.0.0", "::", "127.0.0.1", "localhost", "a" * 253).foreach { v =>
      assertEquals(ok(Section, setIn(ExampleText, h, 4, "host", "\"" + v + "\"")).http.host, v)
    }
    Vector("bad host", "a" * 254, "host/path", "\"\"").foreach { v =>
      val quoted = if (v.startsWith("\"")) v else "\"" + v + "\""
      assertEquals(
        errorPaths(Section, setIn(ExampleText, h, 4, "host", quoted)),
        Vector("servicesRuntime.http.host"),
        v
      )
    }
    val b = "\n  binding:\n"
    assertEquals(
      errorPaths(Section, setIn(ExampleText, b, 4, "metricVersion", "\"metrics\"")),
      Vector("servicesRuntime.binding.metricVersion")
    )
    val r = "\nservicesRuntime:\n"
    assertEquals(
      ok(Section, setIn(ExampleText, r, 2, "metricsEnabled", "false")).metricsEnabled,
      false
    )
    Vector("yes", "1", "TRUE").foreach { v =>
      assertEquals(
        errorPaths(Section, setIn(ExampleText, r, 2, "metricsEnabled", v)),
        Vector("servicesRuntime.metricsEnabled"),
        v
      )
    }
    assertEquals(
      errorPaths(Section, removeIn(ExampleText, r, 2, "metricsEnabled")),
      Vector("servicesRuntime.metricsEnabled")
    )
  }

  test("unknown keys are rejected at every level, each at its own path") {
    val cases = Vector(
      (
        "\nservicesRuntime:\n",
        2,
        "metricsEnabled",
        "  metricEnabled: true",
        "servicesRuntime.metricEnabled"
      ),
      ("\n  binding:\n", 4, "erRunId", "    entityRunId: x", "servicesRuntime.binding.entityRunId"),
      ("\n  auth:\n", 4, "apiKeysEnvVar", "    apiKey: x", "servicesRuntime.auth.apiKey"),
      ("\n  http:\n", 4, "host", "    port: 80", "servicesRuntime.http.port"),
      (
        anchorOf("query"),
        4,
        "workerConcurrency",
        "    retries: 3",
        "servicesRuntime.query.retries"
      ),
      (anchorOf("jobs"), 4, "port", "    maxPageSize: 5", "servicesRuntime.jobs.maxPageSize"),
      (
        anchorOf("evidence"),
        4,
        "port",
        "    defaultPageSize: 5",
        "servicesRuntime.evidence.defaultPageSize"
      ),
      (
        anchorOf("graph"),
        4,
        "port",
        "    maxContentCodePoints: 5",
        "servicesRuntime.graph.maxContentCodePoints"
      ),
      (anchorOf("explain"), 4, "port", "    jobQueueUrl: x", "servicesRuntime.explain.jobQueueUrl"),
      (
        anchorOf("explain"),
        6,
        "openMs",
        "      closeMs: 5",
        "servicesRuntime.explain.breaker.closeMs"
      )
    )
    cases.foreach { case (anchor, indent, key, line, path) =>
      val text = insertAfter(ExampleText, anchor, indent, key, line)
      assertEquals(errorPaths(Section, text), Vector(path), path)
      assertEquals(errorPaths(Whole, text), Vector(path), s"whole $path")
    }
  }

  test("a missing or non-mapping sub-section is one error at its own path") {
    val noAuth = replaceOnce(
      ExampleText,
      "  auth:\n    # The NAME of the variable that carries the API-key digest document; never a key or digest.\n    apiKeysEnvVar: \"SCHOLARCHAIN_API_KEYS_DOCUMENT\"\n",
      ""
    )
    assertEquals(errorPaths(Section, noAuth), Vector("servicesRuntime.auth"))
    val scalarAuth = replaceOnce(
      noAuth,
      "  metricsEnabled: true\n",
      "  auth: \"SCHOLARCHAIN_API_KEYS_DOCUMENT\"\n  metricsEnabled: true\n"
    )
    assertEquals(errorPaths(Section, scalarAuth), Vector("servicesRuntime.auth"))
    val j = anchorOf("jobs")
    val block =
      "    breaker:\n      failureThreshold: 5\n      openMs: 30000\n      halfOpenMaxCalls: 2\n"
    val at = ExampleText.indexOf(block, after(ExampleText, j))
    assert(at >= 0 && at < after(ExampleText, anchorOf("evidence")), "jobs breaker block")
    val noBreaker = ExampleText.substring(0, at) + ExampleText.substring(at + block.length)
    assertEquals(errorPaths(Section, noBreaker), Vector("servicesRuntime.jobs.breaker"))
    val scalarBreaker =
      ExampleText.substring(0, at) + "    breaker: 5\n" + ExampleText.substring(at + block.length)
    assertEquals(errorPaths(Section, scalarBreaker), Vector("servicesRuntime.jobs.breaker"))
  }

  test("servicesRuntime values are part of the configuration hash") {
    val a = ok(ScholarChainConfig.from, ExampleText).configHash
    val b = ok(
      ScholarChainConfig.from,
      setIn(ExampleText, anchorOf("jobs"), 4, "port", "9082")
    ).configHash
    assertNotEquals(a, b)
  }

  test("the example's values are the ones read") {
    // Guards against the example and Expected drifting apart key by key.
    assertEquals(valueIn(ExampleText, anchorOf("graph"), 4, "maxPageSize"), "100")
    assertEquals(valueIn(ExampleText, anchorOf("query"), 4, "defaultTimeoutMs"), "20000")
    assertEquals(valueIn(ExampleText, anchorOf("explain"), 6, "openMs"), "30000")
  }

  private implicit final class Pipe[A](private val a: A) {
    def pipe[B](f: A => B): B = f(a)
  }
}
