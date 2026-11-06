package scholarchain.services.runtime

import scala.util.control.NonFatal

import scholarchain.core.config.{
  CircuitBreakerConfig, ConfigLoader, ServiceInstanceConfig, ServicesConfig
}
import scholarchain.core.ids.ResearcherId
import scholarchain.core.model.AnswerResponse
import scholarchain.rag.workflow.{
  AuditPorts, CollaborationWorkflow, GraphBinding, ModelClient, NotServable, StageListener,
  WorkflowClock, WorkflowConfig, WorkflowError
}
import scholarchain.services.app.{
  AnswerEngine, EvidenceService, EvidenceSettings, ExplainService, GraphService, GraphSettings,
  JobService, QueryService, QuerySettings
}
import scholarchain.services.auth.{ApiKeyAuthenticator, ApiKeyDocument, Authenticator}
import scholarchain.services.http.{HttpPipeline, LogSink, RequestIdSource, ServerLimits}
import scholarchain.services.ops.{Health, Metrics, ReadinessCheck}
import scholarchain.services.resilience.{BreakerPolicy, Bulkhead, CircuitBreaker, Downstream}
import scholarchain.services.worker.{QueryWorker, WorkerSettings}
import scholarchain.storage.{StorageComponents, StoragePorts}
import scholarchain.storage.common.{Clock, RejectSink, RejectedRecord, Sleeper}
import scholarchain.storage.dynamodb.{IdempotencyRepository, QueryJobLedgerRepository}
import scholarchain.storage.embedding.EmbedFailure
import scholarchain.storage.neptune.CypherExecutor
import scholarchain.storage.queue.QueryJobQueue

/** One assembled HTTP service: its pipeline, health, listener bounds, and what to close. */
final class Assembled(
    val kind: ServiceKind,
    val pipeline: HttpPipeline,
    val health: Health,
    val limits: ServerLimits,
    closers: Vector[() => Unit]
) {
  def close(): Unit = (closers :+ (() => health.close())).foreach(c =>
    try c()
    catch { case NonFatal(_) => () }
  )
}

/**
 * What every service is composed from: the validated configuration, storage over its ports (AWS
 * adapters in deployments, in-memory fakes in tests), the service-owned tables, the authenticator,
 * the clock, logs, and request IDs.
 */
final class Common(
    val config: ServicesConfig,
    val ports: StoragePorts,
    val storage: StorageComponents,
    val authenticator: Authenticator,
    val clock: Clock,
    val log: String => LogSink,
    val ids: RequestIdSource
) {
  private val q = config.servicesRuntime.query
  val ledger: QueryJobLedgerRepository =
    QueryJobLedgerRepository.fromConfig(ports.dynamo, storage.retrier, clock, q)
  val idempotency: IdempotencyRepository =
    IdempotencyRepository.fromConfig(ports.dynamo, storage.retrier, clock, q)
  val auditPorts: AuditPorts =
    AuditPorts(storage.querySessions, storage.evidenceBundles, storage.queryAudits)
}

/**
 * Composition of the six runtime processes from `ServicesConfig` and ports. Every bound comes from
 * configuration: listener (`http.host`, `http.maxBodyBytes`, `http.drainSeconds`, and per service
 * `port`, `workerThreads`, `queueCapacity`), dependency bulkhead and time limit
 * (`dependencyConcurrency`, `dependencyQueue`, `timeoutMs`), circuit breaker (`breaker.*`),
 * readiness probe round time limit and result cache (`readinessProbeTimeoutMs`,
 * `readinessCacheMs`), and the per-API keys. Main classes only open AWS clients and call these
 * functions; tests call them with fakes.
 */
object Composition {

  /** Valid IDs that are never stored: readiness probes read them and expect "absent". */
  val ProbeQueryId = "qry-readiness-probe"
  val ProbeJobId = "job-readiness-probe"
  val ProbeBundleId: String = "bundle-" + "0" * 64
  val ProbeIdempotencyId: String = "idem-" + "0" * 64
  val ProbeNodeId: Option[String] = ResearcherId.fromOrcid("0000-0002-1825-0097")

  def configFrom(env: Map[String, String]): Either[String, ServicesConfig] =
    ConfigLoader.load(env).flatMap(ServicesConfig.from).left.map(errs =>
      "configuration: " + errs.map(e => s"${e.path}: ${e.message}").mkString("; ")
    )

  /**
   * The API-key authenticator from the `api-keys-v1` document in the environment variable named by
   * `servicesRuntime.auth.apiKeysEnvVar` (injected from AWS Secrets Manager by the deployment). No
   * other source exists. Errors name the variable, never its value.
   */
  def authenticator(config: ServicesConfig, env: String => Option[String])
      : Either[String, ApiKeyAuthenticator] = {
    val name = config.servicesRuntime.auth.apiKeysEnvVar
    env(name).filter(_.trim.nonEmpty) match {
      case None => Left(s"the API key document variable $name is not set")
      case Some(doc) =>
        ApiKeyDocument.parse(doc).flatMap(ApiKeyAuthenticator.of).left.map(e => s"$name: $e")
    }
  }

  def storage(
      config: ServicesConfig,
      ports: StoragePorts,
      clock: Clock,
      sleeper: Sleeper,
      jitter: () => Double
  ): Either[String, StorageComponents] =
    StorageComponents.from(config.scholarChain, ports, clock, sleeper, jitter)

  def instance(config: ServicesConfig, kind: ServiceKind): ServiceInstanceConfig = {
    val rt = config.servicesRuntime
    kind match {
      case ServiceKind.QueryApi => rt.query.instance
      case ServiceKind.JobsApi => rt.jobs
      case ServiceKind.EvidenceApi => rt.evidence.instance
      case ServiceKind.GraphApi => rt.graph.instance
      case ServiceKind.ExplainApi => rt.explain
    }
  }

  def limits(config: ServicesConfig, kind: ServiceKind): ServerLimits = {
    val i = instance(config, kind)
    val h = config.servicesRuntime.http
    ServerLimits(h.host, i.port, i.workerThreads, i.queueCapacity, h.maxBodyBytes, h.drainSeconds)
  }

  def breakerPolicy(c: CircuitBreakerConfig): BreakerPolicy =
    BreakerPolicy.of(c.failureThreshold, c.openMs.toLong, c.halfOpenMaxCalls).fold(
      e => throw new IllegalArgumentException(e),
      identity
    )

  private def downstream(
      name: String,
      i: ServiceInstanceConfig,
      metrics: Metrics,
      clock: Clock
  ): Downstream =
    new Downstream(
      name,
      new CircuitBreaker(name, breakerPolicy(i.breaker), () => clock.nowMillis()),
      new Bulkhead(s"$name-pool", i.dependencyConcurrency, i.dependencyQueue),
      metrics
    )

  private def assemble(
      c: Common,
      kind: ServiceKind,
      backend: ApiBackend,
      checks: Vector[ReadinessCheck],
      metrics: Metrics,
      deps: Vector[Downstream]
  ): Assembled = {
    val i = instance(c.config, kind)
    val health = new Health(
      kind.id,
      checks,
      i.readinessProbeTimeoutMs.toLong,
      i.readinessCacheMs.toLong
    )
    val pipeline = ApiAssembly.pipeline(
      backend,
      health,
      metrics,
      deps.map(_.breaker),
      c.authenticator,
      c.log(kind.id),
      c.ids,
      c.config.servicesRuntime.metricsEnabled
    )
    new Assembled(kind, pipeline, health, limits(c.config, kind), Vector.empty)
  }

  private def check(name: String)(probe: => Either[?, ?]): ReadinessCheck =
    ReadinessCheck(name, () => probe.isRight)

  private def auditCheck(c: Common) =
    check("query-audit-store")(c.storage.queryAudits.get(ProbeQueryId))
  private def ledgerCheck(c: Common) = check("job-ledger")(c.ledger.get(ProbeJobId))

  def querySettings(config: ServicesConfig): QuerySettings = {
    val q = config.servicesRuntime.query
    QuerySettings(
      q.maxQuestionCodePoints,
      q.defaultTimeoutMs.toLong,
      q.minTimeoutMs.toLong,
      q.maxTimeoutMs.toLong,
      q.instance.timeoutMs.toLong,
      q.idempotencyTtlSeconds.toLong
    )
  }

  /**
   * query-api: POST /v1/query (SYNC through the workflow; ASYNC through the job ledger and queue).
   */
  def queryApi(
      c: Common,
      engine: AnswerEngine,
      queue: QueryJobQueue,
      newQueryId: () => String = QueryService.newQueryIds,
      newJobId: () => String = QueryService.newJobIds
  ): Assembled = {
    val i = c.config.servicesRuntime.query.instance
    val metrics = new Metrics(ServiceKind.QueryApi.id)
    val workflow = downstream("collaboration-workflow", i, metrics, c.clock)
    val store = downstream("query-store", i, metrics, c.clock)
    val service = new QueryService(
      engine,
      workflow,
      store,
      c.ledger,
      queue,
      c.idempotency,
      querySettings(c.config),
      c.clock,
      newQueryId,
      newJobId
    )
    assemble(
      c,
      ServiceKind.QueryApi,
      ApiBackend.Query(service),
      Vector(
        auditCheck(c),
        ledgerCheck(c),
        check("idempotency-store")(c.idempotency.get(ProbeIdempotencyId)),
        check("job-queue")(queue.verify())
      ),
      metrics,
      Vector(workflow, store)
    )
  }

  /** jobs-api: job status and result; needs only the ledger and the audited answers. */
  def jobsApi(c: Common): Assembled = {
    val i = c.config.servicesRuntime.jobs
    val metrics = new Metrics(ServiceKind.JobsApi.id)
    val store = downstream("job-store", i, metrics, c.clock)
    val service =
      new JobService(c.ledger, readOnly(c.auditPorts), store, i.timeoutMs.toLong)
    assemble(
      c,
      ServiceKind.JobsApi,
      ApiBackend.Jobs(service),
      Vector(ledgerCheck(c), auditCheck(c)),
      metrics,
      Vector(store)
    )
  }

  def evidenceApi(c: Common): Assembled = {
    val e = c.config.servicesRuntime.evidence
    val metrics = new Metrics(ServiceKind.EvidenceApi.id)
    val store = downstream("evidence-store", e.instance, metrics, c.clock)
    val service = new EvidenceService(
      c.storage.evidenceBundles,
      c.storage.queryAudits,
      store,
      EvidenceSettings(e.instance.timeoutMs.toLong, e.maxContentCodePoints)
    )
    assemble(
      c,
      ServiceKind.EvidenceApi,
      ApiBackend.Evidence(service),
      Vector(check("evidence-store")(c.storage.evidenceBundles.get(ProbeBundleId))),
      metrics,
      Vector(store)
    )
  }

  def graphApi(c: Common, executor: CypherExecutor): Assembled = {
    val g = c.config.servicesRuntime.graph
    val metrics = new Metrics(ServiceKind.GraphApi.id)
    val store = downstream("graph-store", g.instance, metrics, c.clock)
    val reader = c.storage.graphReader(executor)
    val settings = GraphSettings(
      c.config.scholarChain.graph.windows,
      c.config.scholarChain.graph.policyVersion,
      g.defaultPageSize,
      g.maxPageSize,
      g.instance.timeoutMs.toLong
    )
    assemble(
      c,
      ServiceKind.GraphApi,
      ApiBackend.Graph(new GraphService(reader, store, settings)),
      ProbeNodeId.toVector.map(id => check("graph-store")(reader.node(id))),
      metrics,
      Vector(store)
    )
  }

  def explainApi(c: Common): Assembled = {
    val i = c.config.servicesRuntime.explain
    val metrics = new Metrics(ServiceKind.ExplainApi.id)
    val store = downstream("audit-store", i, metrics, c.clock)
    val service = new ExplainService(
      c.storage.queryAudits,
      c.storage.querySessions,
      c.storage.evidenceBundles,
      store,
      i.timeoutMs.toLong
    )
    assemble(
      c,
      ServiceKind.ExplainApi,
      ApiBackend.Explain(service),
      Vector(auditCheck(c)),
      metrics,
      Vector(store)
    )
  }

  /**
   * The query worker's bounds from `servicesRuntime.query` and `operations.synchronousDeadlineMs`.
   * `maxAttempts` is `query.jobMaxReceiveCount`, the same key the job queue uses to mark a last
   * delivery. Settings that break the worker's mirror of `core`'s last-delivery budget rules (see
   * [[WorkerSettings]]) are refused here, so the worker does not start.
   */
  def workerSettings(config: ServicesConfig): Either[String, WorkerSettings] = {
    val q = config.servicesRuntime.query
    try
      Right(WorkerSettings(
        q.maxTimeoutMs.toLong,
        q.instance.timeoutMs.toLong,
        q.workerConcurrency,
        q.jobReceiveBatchSize,
        q.jobReceiveWaitTimeSeconds,
        q.jobMaxReceiveCount,
        config.scholarChain.operations.synchronousDeadlineMs.toLong
      ))
    catch { case e: IllegalArgumentException => Left(s"servicesRuntime.query: ${e.getMessage}") }
  }

  /** The query worker (QueryWorkerMain). */
  def worker(c: Common, engine: AnswerEngine, queue: QueryJobQueue): Either[String, QueryWorker] =
    workerSettings(c.config).map(s =>
      new QueryWorker(queue, c.ledger, engine, s, c.clock, c.log("query-worker"))
    )

  /**
   * The graph binding of the served graph run: `servicesRuntime.binding.graphRunId`, the graph
   * policy `graph.policyVersion`, the metric version `servicesRuntime.binding.metricVersion`, and
   * the dataset snapshots of the graph run's own manifest in the run ledger (never this file).
   */
  def binding(config: ServicesConfig, storage: StorageComponents): Either[String, GraphBinding] = {
    val b = config.servicesRuntime.binding
    storage.runLedger.getManifest(b.graphRunId).left.map(e => s"run ledger: ${e.code}").flatMap {
      case None => Left("the served graph run has no manifest in the run ledger")
      case Some(m) =>
        GraphBinding.of(
          b.graphRunId,
          config.scholarChain.graph.policyVersion,
          b.metricVersion,
          m.datasetSnapshots
        )
    }
  }

  /**
   * The answer engine of query-api and the worker: rag's `CollaborationWorkflow.forErRun` over
   * storage, the graph executor, the query embedder and the synthesis model, bound to the served
   * graph and ER runs.
   */
  def engine(
      c: Common,
      executor: CypherExecutor,
      embedQuery: String => Either[EmbedFailure, Vector[Float]],
      model: ModelClient,
      clock: WorkflowClock
  ): Either[String, AnswerEngine] =
    for {
      b <- binding(c.config, c.storage)
      wc <- WorkflowConfig.from(c.config.scholarChain, b)
      w <- CollaborationWorkflow.forErRun(
        wc,
        c.storage,
        executor,
        c.config.servicesRuntime.binding.erRunId,
        embedQuery,
        model,
        clock
      )
    } yield AnswerEngine.workflow(w, c.auditPorts)

  /** Serves stored answers only (jobs-api never runs the workflow). */
  def readOnly(ports: AuditPorts): AnswerEngine = new AnswerEngine {
    def answer(queryId: String, question: String, principalId: String, progress: StageListener)
        : Either[WorkflowError, AnswerResponse] =
      Left(WorkflowError.Internal("this service does not run queries"))
    def stored(queryId: String, principalId: String): Either[NotServable, AnswerResponse] =
      CollaborationWorkflow.servableAnswer(ports, queryId, principalId)
  }

  /**
   * Where the job queue puts malformed messages it dead-letters: one structured warning per record
   * (target, key, codes, payload hash; the question text is never in a reject record).
   */
  def rejectLog(log: LogSink): RejectSink = new RejectSink {
    def reject(r: RejectedRecord): Unit =
      log.warn(ujson.write(ujson.Obj(
        "event" -> "job_message_rejected",
        "service" -> "query-worker",
        "target" -> r.target,
        "recordKey" -> r.recordKey,
        "codes" -> ujson.Arr.from(r.codes.map(ujson.Str(_))),
        "payloadHash" -> r.payloadHash.map(ujson.Str(_)).getOrElse(ujson.Null)
      )))
  }
}
