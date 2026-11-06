package scholarchain.core.config

import scholarchain.core.ids.RunId

import Collect.*

/**
 * `servicesRuntime.binding`: the graph the REST services serve.
 *   - `graphRunId`, `erRunId`: environment-specific placeholders (exactly one `${SCHOLARCHAIN_...}`
 *     each) resolving to RunIds (`run-<hex64>`). The graph binding's sources and policy are read
 *     from the run ledger manifest of `graphRunId`, never from this file.
 *   - `metricVersion`: a literal version label (`name-v1`).
 */
final case class ServicesBindingConfig(graphRunId: String, erRunId: String, metricVersion: String)

/**
 * `servicesRuntime.tables`: physical DynamoDB table names of the two service-owned logical tables,
 * `queryJobs` (the [[scholarchain.core.model.QueryJob]] ledger) and `idempotency` (the
 * [[scholarchain.core.model.IdempotencyRecord]] store). Validated like `dynamodb.tables`: each name
 * is an environment-specific placeholder (exactly one `${SCHOLARCHAIN_...}`) resolving to a
 * non-blank value, the key set is exactly [[ServicesRuntimeConfig.TablesKeys]], and the two names
 * differ. Where `dynamodb` is also read ([[ServicesConfig]]), neither name may equal any
 * `dynamodb.tables` entry ([[ServicesRuntimeConfig.checkDynamoDb]]).
 */
final case class ServicesTablesConfig(queryJobs: String, idempotency: String) {

  /** (config key, physical name) in [[ServicesRuntimeConfig.TablesKeys]] order. */
  def all: Vector[(String, String)] =
    ServicesRuntimeConfig.TablesKeys.zip(Vector(queryJobs, idempotency))
}

/**
 * `servicesRuntime.auth`: `apiKeysEnvVar` is a literal environment variable NAME
 * (`[A-Z][A-Z0-9_]{0,127}`) from which the services read the API-key digest document at runtime
 * (injected from AWS Secrets Manager by the deployment). The configuration holds the name only,
 * never a key, digest, or secret value.
 */
final case class ServicesAuthConfig(apiKeysEnvVar: String)

/**
 * `servicesRuntime.http`: shared HTTP server bounds. `host` is a literal bind address (1..253
 * characters of `[A-Za-z0-9.:-]`, for example `0.0.0.0`); `maxBodyBytes` 256..1048576;
 * `drainSeconds` 1..120; `maxRequestSeconds` 1..300.
 *   - `maxRequestSeconds * 1000 > query.maxTimeoutMs`, so the server never cuts off a request the
 *     client was allowed to wait for (one error at `servicesRuntime.http.maxRequestSeconds`).
 *   - `drainSeconds * 1000 > query.maxTimeoutMs` (one error at
 *     `servicesRuntime.http.drainSeconds`), so work in flight at SIGTERM can finish before the
 *     process closes its resources. It relies on the whole-handling bound `query.maxTimeoutMs` (see
 *     [[QueryServiceConfig]]): the query worker's job, terminal ledger write included, and a
 *     query-api request each end within it, and a stopping worker starts no further job. The upper
 *     bound 120 is the largest ECS task `stopTimeout`, after which the container is killed; with
 *     it, a valid `query.maxTimeoutMs` is at most 119999.
 */
final case class ServicesHttpConfig(
    host: String,
    maxBodyBytes: Int,
    drainSeconds: Int,
    maxRequestSeconds: Int
)

/**
 * A dependency circuit breaker: `failureThreshold` 1..100 consecutive failures open it for `openMs`
 * 100..600000, after which at most `halfOpenMaxCalls` 1..10 trial calls run.
 */
final case class CircuitBreakerConfig(failureThreshold: Int, openMs: Int, halfOpenMaxCalls: Int)

/**
 * Bounds of one independently deployed service: `port` 1..65535; `workerThreads` 1..512 and
 * `queueCapacity` 1..10000 (request admission); `dependencyConcurrency` 1..1024 and
 * `dependencyQueue` 0..10000 (dependency bulkhead); `timeoutMs` 1..300000 (time limit of one
 * dependency call); `breaker`; `readinessProbeTimeoutMs` 1..10000 (time limit of one readiness
 * probe round); `readinessCacheMs` 1000..60000.
 *
 * `readinessCacheMs` is how long a readiness result is reused before the dependencies are probed
 * again. `/readyz` is unauthenticated, so its dependency calls are bounded by this TTL, not by the
 * request rate: at most one probe round per `readinessCacheMs` per service instance (at most one
 * per second at the lower bound), while a dependency failure shows in readiness within at most
 * `readinessCacheMs` plus one probe round (at most a minute at the upper bound). It must be
 * `>= readinessProbeTimeoutMs` (one error at `<service>.readinessCacheMs`), so a probe round ends,
 * or times out, before its result expires and rounds never overlap.
 */
final case class ServiceInstanceConfig(
    port: Int,
    workerThreads: Int,
    queueCapacity: Int,
    dependencyConcurrency: Int,
    dependencyQueue: Int,
    timeoutMs: Int,
    breaker: CircuitBreakerConfig,
    readinessProbeTimeoutMs: Int,
    readinessCacheMs: Int
)

/**
 * `servicesRuntime.query`: the instance keys plus `maxQuestionCodePoints` 1..10000; the client
 * timeout range `minTimeoutMs <= defaultTimeoutMs <= maxTimeoutMs`, each 1..300000 (where
 * `operations` is also read, `defaultTimeoutMs > operations.synchronousDeadlineMs`);
 * `idempotencyTtlSeconds` 3600..2592000; `jobTtlSeconds` 3600..34560000; `jobQueueUrl` (an
 * environment-specific placeholder resolving to a standard SQS queue URL, the same grammar as
 * `embeddingQueue.queueUrl`); `workerConcurrency` 1..64 (jobs one query worker runs in parallel).
 *
 * `maxTimeoutMs` is the whole-handling bound: a query-api request (idempotency claim or takeover,
 * workflow, completion) and the query worker's handling of one job (ledger reads and writes, the
 * workflow, the acknowledgement) each end within it; the visibility, request and drain rules all
 * rely on it.
 *
 * The instance key `timeoutMs` (the time limit of one store call) is the query worker's reservation
 * inside that bound, and the worker reserves it TWICE for a job's last delivery (the delivery SQS
 * will not redeliver): once for the terminal ledger write, and once more for settling the job if
 * that write fails or the job overruns. A last delivery's workflow therefore gets at most
 * [[ServicesRuntimeConfig.lastDeliveryWorkflowBudgetMs]] `= maxTimeoutMs - 2 * timeoutMs` (less the
 * ledger time already spent before the workflow starts; other deliveries get one `timeoutMs` more).
 * Two rules, each one error at `servicesRuntime.query.timeoutMs`, bound that budget:
 *   - in-section, `2 * timeoutMs < maxTimeoutMs`: the budget is positive, so a last delivery can
 *     run its workflow at all;
 *   - cross-section, where `operations` is also read ([[ServicesRuntimeConfig.checkOperations]]),
 *     `maxTimeoutMs - 2 * timeoutMs > operations.synchronousDeadlineMs`: the budget covers a full
 *     workflow, so the workflow's own deadline (and its audited abstention) fires before the
 *     worker's time limit, as `defaultTimeoutMs > operations.synchronousDeadlineMs` does for a
 *     synchronous query. Like that rule, it does not budget the ledger calls made before the
 *     workflow starts.
 *
 * The job queue's redrive and receive bounds mirror `embeddingQueue` key for key, with the same
 * ranges (the SQS limits captured in [[EmbeddingQueueConfig]]):
 *   - `jobDeadLetterQueueUrl`: an environment-specific placeholder resolving to a standard SQS
 *     queue URL that differs from `jobQueueUrl` (and, where `embeddingQueue` is also read, from
 *     both embedding queue URLs).
 *   - `jobMaxReceiveCount` 1..1000: receives before SQS moves a job message to the dead-letter
 *     queue.
 *   - `jobVisibilityTimeoutSeconds` 1..43200, with `jobVisibilityTimeoutSeconds * 1000 >
 *     ServicesRuntimeConfig.worstCaseJobBatchMs(jobReceiveBatchSize, workerConcurrency,
 *     maxTimeoutMs)`: a received job stays invisible for longer than the worker can take for its
 *     whole batch, each job bounded by `maxTimeoutMs`.
 *   - `jobReceiveWaitTimeSeconds` 0..20: long-poll wait. Where `storageRuntime.http` is also read,
 *     `jobReceiveWaitTimeSeconds * 1000` is strictly less than `socketTimeoutMs` and
 *     `apiCallAttemptTimeoutMs` (as for `embeddingQueue.receiveWaitTimeSeconds`).
 *   - `jobReceiveBatchSize` 1..10: messages per ReceiveMessage request.
 */
final case class QueryServiceConfig(
    instance: ServiceInstanceConfig,
    maxQuestionCodePoints: Int,
    minTimeoutMs: Int,
    defaultTimeoutMs: Int,
    maxTimeoutMs: Int,
    idempotencyTtlSeconds: Int,
    jobTtlSeconds: Int,
    jobQueueUrl: String,
    workerConcurrency: Int,
    jobDeadLetterQueueUrl: String,
    jobMaxReceiveCount: Int,
    jobVisibilityTimeoutSeconds: Int,
    jobReceiveWaitTimeSeconds: Int,
    jobReceiveBatchSize: Int
)

/** `servicesRuntime.evidence`: the instance keys plus `maxContentCodePoints` 0..20000. */
final case class EvidenceServiceConfig(instance: ServiceInstanceConfig, maxContentCodePoints: Int)

/**
 * `servicesRuntime.graph`: the instance keys plus neighbor page sizes, `1 <= defaultPageSize <=
 * maxPageSize` (where `retrieval` is also read, `maxPageSize <= retrieval.graphLimit`).
 */
final case class GraphServiceConfig(
    instance: ServiceInstanceConfig,
    defaultPageSize: Int,
    maxPageSize: Int
)

/**
 * `servicesRuntime`: runtime contract of the REST microservices (modules/services). Read only by
 * the services, through [[ServicesConfig]]; it is deliberately not part of [[ScholarChainConfig]],
 * so the batch, storage and rag runtimes need not carry it (like `hadoop`).
 *
 * Every key is required and none is defaulted; a key outside the documented set is an error at
 * every level. Exactly six values are environment-specific placeholders
 * ([[ServicesRuntimeConfig.PlaceholderKeys]]: `binding.graphRunId`, `binding.erRunId`,
 * `tables.queryJobs`, `tables.idempotency`, `query.jobQueueUrl`, `query.jobDeadLetterQueueUrl`);
 * every other scalar is a literal reviewed in the versioned file, and a placeholder there (whole or
 * partial) is rejected. A missing or non-mapping section or sub-section is one error at its own
 * path.
 *
 * In-section rules: the client timeout ordering, the graph page ordering, the job dead-letter queue
 * differing from the job queue, the job visibility timeout
 * ([[ServicesRuntimeConfig.worstCaseJobBatchMs]]), `2 * query.timeoutMs < query.maxTimeoutMs`, the
 * two table names differing, every service's `readinessCacheMs >= readinessProbeTimeoutMs`,
 * `http.maxRequestSeconds * 1000 > query.maxTimeoutMs`, and `http.drainSeconds * 1000 >
 * query.maxTimeoutMs`. Cross-section rules: see [[ServicesConfig]].
 */
final case class ServicesRuntimeConfig(
    binding: ServicesBindingConfig,
    tables: ServicesTablesConfig,
    auth: ServicesAuthConfig,
    metricsEnabled: Boolean,
    http: ServicesHttpConfig,
    query: QueryServiceConfig,
    jobs: ServiceInstanceConfig,
    evidence: EvidenceServiceConfig,
    graph: GraphServiceConfig,
    explain: ServiceInstanceConfig
)

object ServicesRuntimeConfig {
  val Section = "servicesRuntime"

  /** One integer key and its inclusive range. */
  final case class IntBound(key: String, min: Int, max: Int)

  val SectionKeys: Vector[String] =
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

  /**
   * The only keys (relative to `servicesRuntime`) whose values are environment-specific
   * placeholders; every other scalar of the section is a literal.
   */
  val PlaceholderKeys: Vector[String] = Vector(
    "binding.graphRunId",
    "binding.erRunId",
    "tables.queryJobs",
    "tables.idempotency",
    "query.jobQueueUrl",
    "query.jobDeadLetterQueueUrl"
  )

  val BindingKeys: Vector[String] = Vector("graphRunId", "erRunId", "metricVersion")
  val TablesKeys: Vector[String] = Vector("queryJobs", "idempotency")
  val AuthKeys: Vector[String] = Vector("apiKeysEnvVar")

  val HttpIntBounds: Vector[IntBound] = Vector(
    IntBound("maxBodyBytes", 256, 1048576),
    IntBound("drainSeconds", 1, 120),
    IntBound("maxRequestSeconds", 1, 300)
  )
  val HttpKeys: Vector[String] = "host" +: HttpIntBounds.map(_.key)

  val BreakerIntBounds: Vector[IntBound] = Vector(
    IntBound("failureThreshold", 1, 100),
    IntBound("openMs", 100, 600000),
    IntBound("halfOpenMaxCalls", 1, 10)
  )

  /** Integer keys of every service, in field order (the `breaker` mapping sits after timeoutMs). */
  val InstanceIntBounds: Vector[IntBound] = Vector(
    IntBound("port", 1, 65535),
    IntBound("workerThreads", 1, 512),
    IntBound("queueCapacity", 1, 10000),
    IntBound("dependencyConcurrency", 1, 1024),
    IntBound("dependencyQueue", 0, 10000),
    IntBound("timeoutMs", 1, 300000),
    IntBound("readinessProbeTimeoutMs", 1, 10000),
    IntBound("readinessCacheMs", 1000, 60000)
  )
  val InstanceKeys: Vector[String] = InstanceIntBounds.map(_.key) :+ "breaker"

  val QueryIntBounds: Vector[IntBound] = Vector(
    IntBound("maxQuestionCodePoints", 1, 10000),
    IntBound("minTimeoutMs", 1, 300000),
    IntBound("defaultTimeoutMs", 1, 300000),
    IntBound("maxTimeoutMs", 1, 300000),
    IntBound("idempotencyTtlSeconds", 3600, 2592000),
    IntBound("jobTtlSeconds", 3600, 34560000),
    IntBound("workerConcurrency", 1, 64),
    IntBound("jobMaxReceiveCount", 1, EmbeddingQueueConfig.MaxReceiveCount),
    IntBound("jobVisibilityTimeoutSeconds", 1, EmbeddingQueueConfig.MaxVisibilityTimeoutSeconds),
    IntBound("jobReceiveWaitTimeSeconds", 0, EmbeddingQueueConfig.MaxReceiveWaitTimeSeconds),
    IntBound("jobReceiveBatchSize", 1, EmbeddingQueueConfig.MaxReceiveBatchSize)
  )
  val QueryQueueUrlKeys: Vector[String] = Vector("jobQueueUrl", "jobDeadLetterQueueUrl")
  val QueryKeys: Vector[String] = InstanceKeys ++ QueryIntBounds.map(_.key) ++ QueryQueueUrlKeys

  /**
   * Worst-case wall-clock milliseconds a query worker needs for one received batch of jobs:
   * {{{
   * rounds = ceil(receiveBatchSize / min(workerConcurrency, receiveBatchSize))
   * worst  = rounds * maxTimeoutMs
   * }}}
   * `rounds` is the number of sequential waves of at most `min(workerConcurrency,
   * receiveBatchSize)` parallel jobs, and every job's whole handling is bounded by
   * `query.maxTimeoutMs`, the largest timeout any job may carry. The result is at most 10 * 300000
   * = 3000000 ms, below the 43200 s visibility maximum, so every in-range configuration can satisfy
   * the rule. Requires every argument >= 1; otherwise throws IllegalArgumentException.
   */
  def worstCaseJobBatchMs(
      receiveBatchSize: Int,
      workerConcurrency: Int,
      maxTimeoutMs: Int
  ): Long = {
    if (receiveBatchSize < 1 || workerConcurrency < 1 || maxTimeoutMs < 1)
      throw new IllegalArgumentException(
        "worstCaseJobBatchMs needs receiveBatchSize, workerConcurrency and maxTimeoutMs >= 1"
      )
    val batch = receiveBatchSize.toLong
    val parallel = math.min(workerConcurrency.toLong, batch)
    val rounds = (batch + parallel - 1L) / parallel
    rounds * maxTimeoutMs.toLong
  }

  /**
   * The workflow budget the query worker leaves a job's last delivery, before subtracting the
   * ledger time already spent:
   * {{{
   * lastDeliveryWorkflowBudgetMs = maxTimeoutMs - 2 * timeoutMs
   * }}}
   * (`query.maxTimeoutMs`, and the instance key `query.timeoutMs` reserved once for the terminal
   * write and once for settling). Computed in Long, so it never overflows; it may be zero or
   * negative, which the in-section rule rejects.
   */
  def lastDeliveryWorkflowBudgetMs(maxTimeoutMs: Int, timeoutMs: Int): Long =
    maxTimeoutMs.toLong - 2L * timeoutMs.toLong

  /** The smallest `jobVisibilityTimeoutSeconds` satisfying the rule: `floor(worst / 1000) + 1`. */
  def minJobVisibilityTimeoutSeconds(
      receiveBatchSize: Int,
      workerConcurrency: Int,
      maxTimeoutMs: Int
  ): Long = worstCaseJobBatchMs(receiveBatchSize, workerConcurrency, maxTimeoutMs) / 1000L + 1L

  val EvidenceIntBounds: Vector[IntBound] = Vector(IntBound("maxContentCodePoints", 0, 20000))
  val EvidenceKeys: Vector[String] = InstanceKeys ++ EvidenceIntBounds.map(_.key)

  /** Page sizes are >= 1; the upper bound is `retrieval.graphLimit` ([[checkRetrieval]]). */
  val GraphPageKeys: Vector[String] = Vector("defaultPageSize", "maxPageSize")
  val GraphKeys: Vector[String] = InstanceKeys ++ GraphPageKeys

  private val EnvVarName = """[A-Z][A-Z0-9_]{0,127}""".r
  private val BindHost = """[A-Za-z0-9.:-]{1,253}""".r

  /** The mapping at `path` with its keys checked; one error when it is missing or not a mapping. */
  private def mapping[A](doc: ConfigDocument, path: String, keys: Vector[String])(
      read: => R[A]
  ): R[A] =
    doc.lookup(path) match {
      case Some(_: ConfigValue.Mapping) =>
        val extra = noExtraKeys(doc, path, keys)
        val r = read
        build(extra, r)(get(r))
      case Some(_) => Left(Vector(ConfigError(path, "expected a mapping")))
      case None => Left(Vector(ConfigError(path, "required key is missing")))
    }

  private def litInt(doc: ConfigDocument, path: String, b: IntBound): R[Int] =
    literal(doc, path).flatMap(_ => intInRange(doc, path, b.min, b.max))

  private def ints(doc: ConfigDocument, path: String, bounds: Vector[IntBound]): Vector[R[Int]] =
    bounds.map(b => litInt(doc, s"$path.${b.key}", b))

  private def runId(doc: ConfigDocument, path: String): R[String] =
    doc.envString(path).flatMap { v =>
      if (RunId.isValid(v)) Right(v)
      else Left(Vector(ConfigError(path, "expected a run ID run-<64 lowercase hex>")))
    }

  private def readBinding(doc: ConfigDocument): R[ServicesBindingConfig] = {
    val p = s"$Section.binding"
    mapping(doc, p, BindingKeys) {
      val graph = runId(doc, s"$p.graphRunId")
      val er = runId(doc, s"$p.erRunId")
      val metric = literal(doc, s"$p.metricVersion").flatMap(_ =>
        version(doc, s"$p.metricVersion")
      )
      build(graph, er, metric)(ServicesBindingConfig(get(graph), get(er), get(metric)))
    }
  }

  private def readTables(doc: ConfigDocument): R[ServicesTablesConfig] = {
    val p = s"$Section.tables"
    mapping(doc, p, TablesKeys) {
      val names = TablesKeys.map(k => doc.envString(s"$p.$k"))
      build(names: _*)(()).flatMap { _ =>
        val distinct = require(
          get(names(0)) != get(names(1)),
          p,
          s"logical tables ${TablesKeys.mkString(", ")} resolve to the same physical table"
        )
        build(distinct)(ServicesTablesConfig(get(names(0)), get(names(1))))
      }
    }
  }

  private def queueUrl(doc: ConfigDocument, path: String): R[String] =
    doc.envString(path).flatMap { u =>
      if (EmbeddingQueueConfig.isQueueUrl(u)) Right(u)
      else
        Left(
          Vector(
            ConfigError(
              path,
              "expected an SQS queue URL https://sqs.<region>.amazonaws.com/<12-digit account>/<name> with name [A-Za-z0-9_-]{1,80}"
            )
          )
        )
    }

  private def readAuth(doc: ConfigDocument): R[ServicesAuthConfig] = {
    val p = s"$Section.auth"
    mapping(doc, p, AuthKeys) {
      val path = s"$p.apiKeysEnvVar"
      val name = literal(doc, path).flatMap(_ => doc.string(path)).flatMap { n =>
        if (EnvVarName.pattern.matcher(n).matches()) Right(n)
        else Left(Vector(ConfigError(
          path,
          "expected an environment variable name [A-Z][A-Z0-9_]{0,127}"
        )))
      }
      build(name)(ServicesAuthConfig(get(name)))
    }
  }

  private def readHttp(doc: ConfigDocument): R[ServicesHttpConfig] = {
    val p = s"$Section.http"
    mapping(doc, p, HttpKeys) {
      val hostPath = s"$p.host"
      val host = literal(doc, hostPath).flatMap(_ => doc.string(hostPath)).flatMap { h =>
        if (BindHost.pattern.matcher(h).matches()) Right(h)
        else Left(Vector(ConfigError(hostPath, "expected a bind address of [A-Za-z0-9.:-]{1,253}")))
      }
      val v = ints(doc, p, HttpIntBounds)
      build((host +: v): _*)(ServicesHttpConfig(get(host), get(v(0)), get(v(1)), get(v(2))))
    }
  }

  private def readBreaker(doc: ConfigDocument, servicePath: String): R[CircuitBreakerConfig] = {
    val p = s"$servicePath.breaker"
    mapping(doc, p, BreakerIntBounds.map(_.key)) {
      val v = ints(doc, p, BreakerIntBounds)
      build(v: _*)(CircuitBreakerConfig(get(v(0)), get(v(1)), get(v(2))))
    }
  }

  /** The instance keys of the service mapping at `path` (its key set is checked by the caller). */
  private def readInstance(doc: ConfigDocument, path: String): R[ServiceInstanceConfig] = {
    val v = ints(doc, path, InstanceIntBounds)
    val breaker = readBreaker(doc, path)
    build((v :+ breaker): _*)(()).flatMap { _ =>
      // InstanceIntBounds indices: 6 readinessProbeTimeoutMs, 7 readinessCacheMs.
      val cache = require(
        get(v(7)) >= get(v(6)),
        s"$path.readinessCacheMs",
        s"readinessCacheMs must be >= readinessProbeTimeoutMs (${get(v(6))})"
      )
      build(cache)(
        ServiceInstanceConfig(
          get(v(0)),
          get(v(1)),
          get(v(2)),
          get(v(3)),
          get(v(4)),
          get(v(5)),
          get(breaker),
          get(v(6)),
          get(v(7))
        )
      )
    }
  }

  private def readPlainService(doc: ConfigDocument, name: String): R[ServiceInstanceConfig] = {
    val p = s"$Section.$name"
    mapping(doc, p, InstanceKeys)(readInstance(doc, p))
  }

  private def readQuery(doc: ConfigDocument): R[QueryServiceConfig] = {
    val p = s"$Section.query"
    mapping(doc, p, QueryKeys) {
      val instance = readInstance(doc, p)
      val v = ints(doc, p, QueryIntBounds)
      val url = queueUrl(doc, s"$p.jobQueueUrl")
      val dlq = queueUrl(doc, s"$p.jobDeadLetterQueueUrl")
      build((instance +: url +: dlq +: v): _*)(()).flatMap { _ =>
        val order = require(
          get(v(1)) <= get(v(2)) && get(v(2)) <= get(v(3)),
          s"$p.defaultTimeoutMs",
          "must satisfy minTimeoutMs <= defaultTimeoutMs <= maxTimeoutMs"
        )
        val distinctDlq = require(
          get(url) != get(dlq),
          s"$p.jobDeadLetterQueueUrl",
          "jobDeadLetterQueueUrl must differ from jobQueueUrl"
        )
        // QueryIntBounds indices: 3 maxTimeoutMs, 6 workerConcurrency, 8 jobVisibilityTimeoutSeconds,
        // 10 jobReceiveBatchSize.
        val worst = worstCaseJobBatchMs(get(v(10)), get(v(6)), get(v(3)))
        val visible = require(
          get(v(8)).toLong * 1000L > worst,
          s"$p.jobVisibilityTimeoutSeconds",
          s"jobVisibilityTimeoutSeconds * 1000 must be > the worst-case job batch time $worst ms " +
            "(ceil(jobReceiveBatchSize / min(workerConcurrency, jobReceiveBatchSize)) * maxTimeoutMs); " +
            s"minimum jobVisibilityTimeoutSeconds is ${worst / 1000L + 1L}"
        )
        val budget = lastDeliveryWorkflowBudgetMs(get(v(3)), get(instance).timeoutMs)
        val reserve = require(
          budget > 0L,
          s"$p.timeoutMs",
          s"2 * timeoutMs must be < maxTimeoutMs (${get(v(3))}): the query worker reserves " +
            s"timeoutMs twice from a last delivery (terminal write and settle), leaving its " +
            s"workflow $budget ms"
        )
        build(order, distinctDlq, visible, reserve)(
          QueryServiceConfig(
            get(instance),
            get(v(0)),
            get(v(1)),
            get(v(2)),
            get(v(3)),
            get(v(4)),
            get(v(5)),
            get(url),
            get(v(6)),
            get(dlq),
            get(v(7)),
            get(v(8)),
            get(v(9)),
            get(v(10))
          )
        )
      }
    }
  }

  private def readEvidence(doc: ConfigDocument): R[EvidenceServiceConfig] = {
    val p = s"$Section.evidence"
    mapping(doc, p, EvidenceKeys) {
      val instance = readInstance(doc, p)
      val v = ints(doc, p, EvidenceIntBounds)
      build((instance +: v): _*)(EvidenceServiceConfig(get(instance), get(v(0))))
    }
  }

  private def readGraph(doc: ConfigDocument): R[GraphServiceConfig] = {
    val p = s"$Section.graph"
    mapping(doc, p, GraphKeys) {
      val instance = readInstance(doc, p)
      val pages = GraphPageKeys.map { k =>
        val path = s"$p.$k"
        literal(doc, path).flatMap(_ => positiveInt(doc, path))
      }
      build((instance +: pages): _*)(()).flatMap { _ =>
        val order = require(
          get(pages(0)) <= get(pages(1)),
          s"$p.defaultPageSize",
          "defaultPageSize must be <= maxPageSize"
        )
        build(order)(GraphServiceConfig(get(instance), get(pages(0)), get(pages(1))))
      }
    }
  }

  def from(doc: ConfigDocument): R[ServicesRuntimeConfig] =
    mapping(doc, Section, SectionKeys) {
      val binding = readBinding(doc)
      val tables = readTables(doc)
      val auth = readAuth(doc)
      val mPath = s"$Section.metricsEnabled"
      val metrics = literal(doc, mPath).flatMap(_ => doc.boolean(mPath))
      val http = readHttp(doc)
      val query = readQuery(doc)
      val jobs = readPlainService(doc, "jobs")
      val evidence = readEvidence(doc)
      val graph = readGraph(doc)
      val explain = readPlainService(doc, "explain")
      // In-section rules across http and query, checked only when both read cleanly.
      val (requestBound, drainBound) = (http, query) match {
        case (Right(h), Right(q)) =>
          (
            require(
              h.maxRequestSeconds.toLong * 1000L > q.maxTimeoutMs.toLong,
              s"$Section.http.maxRequestSeconds",
              s"maxRequestSeconds * 1000 must be > query.maxTimeoutMs (${q.maxTimeoutMs})"
            ),
            require(
              h.drainSeconds.toLong * 1000L > q.maxTimeoutMs.toLong,
              s"$Section.http.drainSeconds",
              s"drainSeconds * 1000 must be > query.maxTimeoutMs (${q.maxTimeoutMs}) so in-flight " +
                "work finishes on SIGTERM"
            )
          )
        case _ => (Right(()), Right(()))
      }
      build(
        binding,
        tables,
        auth,
        metrics,
        http,
        query,
        jobs,
        evidence,
        graph,
        explain,
        requestBound,
        drainBound
      )(
        ServicesRuntimeConfig(
          get(binding),
          get(tables),
          get(auth),
          get(metrics),
          get(http),
          get(query),
          get(jobs),
          get(evidence),
          get(graph),
          get(explain)
        )
      )
    }

  /**
   * Cross-section rules against the workflow deadline `operations.synchronousDeadlineMs`, so the
   * workflow's own deadline (and its audited abstention) fires before the service gives up:
   *   - `query.defaultTimeoutMs > operations.synchronousDeadlineMs` (a synchronous query with the
   *     default client timeout); one error at `servicesRuntime.query.defaultTimeoutMs`;
   *   - `query.maxTimeoutMs - 2 * query.timeoutMs > operations.synchronousDeadlineMs`
   *     ([[lastDeliveryWorkflowBudgetMs]], an async job's last delivery, whose workflow budget is
   *     the smallest the query worker gives); one error at `servicesRuntime.query.timeoutMs`, the
   *     key of the in-section `2 * timeoutMs < maxTimeoutMs` rule it extends.
   * Both are checked, so a configuration breaking both reports both, in this order.
   */
  def checkOperations(s: ServicesRuntimeConfig, operations: OperationsConfig): R[Unit] = {
    val deadline = operations.synchronousDeadlineMs
    val budget = lastDeliveryWorkflowBudgetMs(s.query.maxTimeoutMs, s.query.instance.timeoutMs)
    build(
      require(
        s.query.defaultTimeoutMs > deadline,
        s"$Section.query.defaultTimeoutMs",
        s"defaultTimeoutMs must be > operations.synchronousDeadlineMs ($deadline)"
      ),
      require(
        budget > deadline.toLong,
        s"$Section.query.timeoutMs",
        s"maxTimeoutMs (${s.query.maxTimeoutMs}) - 2 * timeoutMs (${s.query.instance.timeoutMs}) " +
          s"= $budget ms must be > operations.synchronousDeadlineMs ($deadline): the query worker " +
          "reserves timeoutMs twice from a last delivery (terminal write and settle), and the rest " +
          "must cover a full workflow"
      )
    )(())
  }

  /**
   * Cross-section rule: one neighbor page never exceeds the graph retrieval bound,
   * `graph.maxPageSize <= retrieval.graphLimit` (so `defaultPageSize` is within it too). One error
   * at `servicesRuntime.graph.maxPageSize`.
   */
  def checkRetrieval(s: ServicesRuntimeConfig, retrieval: RetrievalConfig): R[Unit] =
    require(
      s.graph.maxPageSize <= retrieval.graphLimit,
      s"$Section.graph.maxPageSize",
      s"maxPageSize must be <= retrieval.graphLimit (${retrieval.graphLimit})"
    )

  /**
   * Cross-section rule: query jobs never share a queue with embedding work. `query.jobQueueUrl` and
   * `query.jobDeadLetterQueueUrl` each differ from `embeddingQueue.queueUrl` and
   * `embeddingQueue.deadLetterQueueUrl`; one error per violating key, at its own path.
   */
  def checkEmbeddingQueue(s: ServicesRuntimeConfig, queue: EmbeddingQueueConfig): R[Unit] = {
    val embedding = Set(queue.queueUrl, queue.deadLetterQueueUrl)
    build(
      require(
        !embedding.contains(s.query.jobQueueUrl),
        s"$Section.query.jobQueueUrl",
        "jobQueueUrl must differ from embeddingQueue.queueUrl and embeddingQueue.deadLetterQueueUrl"
      ),
      require(
        !embedding.contains(s.query.jobDeadLetterQueueUrl),
        s"$Section.query.jobDeadLetterQueueUrl",
        "jobDeadLetterQueueUrl must differ from embeddingQueue.queueUrl and embeddingQueue.deadLetterQueueUrl"
      )
    )(())
  }

  /**
   * Cross-section rule: a job-queue long poll ends before the storage HTTP client gives up on the
   * call. `query.jobReceiveWaitTimeSeconds * 1000` is strictly less than
   * `storageRuntime.http.socketTimeoutMs` and `storageRuntime.http.apiCallAttemptTimeoutMs`, the
   * rule `embeddingQueue` obeys ([[EmbeddingQueueConfig.checkLongPoll]]). Each violated bound is
   * one error at `servicesRuntime.query.jobReceiveWaitTimeSeconds`.
   */
  def checkStorageHttp(s: ServicesRuntimeConfig, http: StorageHttpConfig): R[Unit] = {
    val waitMs = s.query.jobReceiveWaitTimeSeconds.toLong * 1000L
    val path = s"$Section.query.jobReceiveWaitTimeSeconds"
    build(
      require(
        waitMs < http.socketTimeoutMs.toLong,
        path,
        "jobReceiveWaitTimeSeconds * 1000 must be < storageRuntime.http.socketTimeoutMs"
      ),
      require(
        waitMs < http.apiCallAttemptTimeoutMs.toLong,
        path,
        "jobReceiveWaitTimeSeconds * 1000 must be < storageRuntime.http.apiCallAttemptTimeoutMs"
      )
    )(())
  }

  /**
   * Cross-section rule: a service-owned table never shares a physical table with a
   * `dynamodb.tables` logical table. One error per colliding key at `servicesRuntime.tables.<key>`,
   * naming the `dynamodb.tables` key(s) it collides with (never the physical name).
   */
  def checkDynamoDb(s: ServicesRuntimeConfig, dynamodb: DynamoDbConfig): R[Unit] = {
    val checks = s.tables.all.map { case (key, name) =>
      val clashes = dynamodb.tables.all.collect { case (k, n) if n == name => k }
      require(
        clashes.isEmpty,
        s"$Section.tables.$key",
        s"$key must not resolve to the same physical table as dynamodb.tables ${clashes.mkString(", ")}"
      )
    }
    build(checks: _*)(())
  }
}

/**
 * Everything a REST service reads: the whole [[ScholarChainConfig]] plus `servicesRuntime`, with
 * the cross-section rules [[ServicesRuntimeConfig.checkOperations]],
 * [[ServicesRuntimeConfig.checkRetrieval]], [[ServicesRuntimeConfig.checkEmbeddingQueue]],
 * [[ServicesRuntimeConfig.checkStorageHttp]] and [[ServicesRuntimeConfig.checkDynamoDb]], each
 * checked only when its participating sections read cleanly.
 */
final case class ServicesConfig(
    scholarChain: ScholarChainConfig,
    servicesRuntime: ServicesRuntimeConfig
)
object ServicesConfig {
  def from(doc: ConfigDocument): R[ServicesConfig] = {
    val base = ScholarChainConfig.from(doc)
    val services = ServicesRuntimeConfig.from(doc)
    // When the whole configuration fails, its own sections are re-read so a cross rule is still
    // checked against every section that is individually valid.
    val ops = OperationsConfig.from(doc)
    val retrieval = RetrievalConfig.from(doc)
    val queue = EmbeddingQueueConfig.from(doc)
    val storageHttp = StorageHttpConfig.from(doc)
    val dynamodb = DynamoDbConfig.from(doc)
    val cross = services match {
      case Right(s) =>
        Vector(
          ops.fold(_ => Right(()), o => ServicesRuntimeConfig.checkOperations(s, o)),
          retrieval.fold(_ => Right(()), r => ServicesRuntimeConfig.checkRetrieval(s, r)),
          queue.fold(_ => Right(()), q => ServicesRuntimeConfig.checkEmbeddingQueue(s, q)),
          storageHttp.fold(_ => Right(()), h => ServicesRuntimeConfig.checkStorageHttp(s, h)),
          dynamodb.fold(_ => Right(()), d => ServicesRuntimeConfig.checkDynamoDb(s, d))
        )
      case Left(_) => Vector.empty
    }
    build((base +: services +: cross): _*)(ServicesConfig(get(base), get(services)))
  }
}
