package scholarchain.services.runtime

import scala.util.control.NonFatal

import scholarchain.core.config.{
  CircuitBreakerConfig, ConfigLoader, ServiceInstanceConfig, ServicesConfig
}
import scholarchain.core.ids.ResearcherId
import scholarchain.core.model.AnswerResponse
import scholarchain.rag.embedding.QueryEmbedder
import scholarchain.rag.workflow.{
  AuditPorts, CollaborationWorkflow, GraphBinding, ModelClient, NotServable, StageListener,
  WorkflowClock, WorkflowConfig, WorkflowError
}
import scholarchain.services.app.{
  AnswerEngine, EvidenceService, EvidenceSettings, ExplainService, GraphService,
  GraphSettings, JobService, QueryService, QuerySettings
}
import scholarchain.services.auth.{ApiKeyAuthenticator, ApiKeyDocument, Authenticator}
import scholarchain.services.http.{HttpPipeline, LogSink, RequestIdSource, ServerLimits}
import scholarchain.services.ops.{
  Health, Metrics, ReadinessCheck, WarmUp, WarmUpPolicy, WarmUpReport, WarmUpStep
}
import scholarchain.services.resilience.{BreakerPolicy, Bulkhead, CircuitBreaker, Downstream}
import scholarchain.services.worker.{QueryWorker, WorkerSettings}
import scholarchain.storage.{StorageComponents, StoragePorts}
import scholarchain.storage.common.{Clock, RejectSink, RejectedRecord, Sleeper, StorageError}
import scholarchain.storage.dynamodb.{IdempotencyRepository, QueryJobLedgerRepository}
import scholarchain.storage.neptune.{CypherExecutor, GraphReader}
import scholarchain.storage.queue.QueryJobQueue

/**
 * One assembled HTTP service: its pipeline, health, listener bounds, startup warm-up calls, and
 * what to close.
 */
final class Assembled(
    val kind: ServiceKind,
    val pipeline: HttpPipeline,
    val health: Health,
    val limits: ServerLimits,
    val warmUpSteps: Vector[WarmUpStep],
    closers: Vector[() => Unit]
) {

  /**
   * Runs the startup warm-up within `policy` and then opens the readiness warm-up gate, whatever
   * the outcome (see [[Health]] and [[WarmUp]]). Never throws.
   */
  def warmUp(policy: WarmUpPolicy, log: LogSink): WarmUpReport =
    try WarmUp.run(kind.id, warmUpSteps, policy, log)
    finally health.warmUpFinished()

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
      warmUp: Vector[WarmUpStep],
      metrics: Metrics,
      deps: Vector[Downstream]
  ): Assembled = {
    val i = instance(c.config, kind)
    val health = new Health(
      kind.id,
      checks,
      i.readinessProbeTimeoutMs.toLong,
      i.readinessCacheMs.toLong,
      warmUpGated = true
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
    new Assembled(kind, pipeline, health, limits(c.config, kind), warmUp, Vector.empty)
  }

  private def check(name: String)(probe: => Either[?, ?]): ReadinessCheck =
    ReadinessCheck(name, () => probe.isRight)

  private def auditCheck(c: Common) =
    check("query-audit-store")(c.storage.queryAudits.get(ProbeQueryId))
  private def ledgerCheck(c: Common) = check("job-ledger")(c.ledger.get(ProbeJobId))

  // ---- startup warm-up -------------------------------------------------------------------------

  /**
   * One warm-up step over a storage port: Right once the port answered (a probe ID is never stored,
   * so the answer is "absent"), otherwise the storage error's fixed code.
   */
  private def warm(name: String)(call: => Either[StorageError, ?]): WarmUpStep =
    WarmUpStep(name, () => call.map(_ => ()).left.map(_.code))

  private def warmAudit(c: Common) =
    warm("query-audit-store")(c.storage.queryAudits.get(ProbeQueryId))
  private def warmLedger(c: Common) = warm("job-ledger")(c.ledger.get(ProbeJobId))
  private def warmAnswer(c: Common) =
    warm("query-session-store")(c.storage.querySessions.getAnswer(ProbeQueryId))
  private def warmBundle(c: Common) =
    warm("evidence-store")(c.storage.evidenceBundles.get(ProbeBundleId))

  /**
   * The startup warm-up of each process: one read of a never-stored probe key on every store its
   * request path reads under a dependency time limit, each an operation the service already
   * performs (its readiness probes, or the reads its routes make: DynamoDB GetItem and SQS
   * GetQueueAttributes), so no new permission is needed. The stores of one process share one SDK
   * client per service, so these calls pay the credentials fetch, DNS, TLS, and pool creation of
   * the very clients requests use. query-api's workflow dependencies (Neptune, S3 Vectors, S3,
   * Bedrock) are not warmed: the workflow runs under the client's query deadline (seconds, not one
   * store-call limit), and a model call at every start would be billable.
   */
  def warmUpSteps(c: Common, kind: ServiceKind): Vector[WarmUpStep] = kind match {
    case ServiceKind.QueryApi =>
      Vector(
        warmAudit(c),
        warmAnswer(c),
        warmLedger(c),
        warm("idempotency-store")(c.idempotency.get(ProbeIdempotencyId))
      )
    case ServiceKind.JobsApi => Vector(warmLedger(c), warmAudit(c), warmAnswer(c))
    case ServiceKind.EvidenceApi => Vector(warmBundle(c), warmAudit(c))
    case ServiceKind.ExplainApi =>
      Vector(
        warmAudit(c),
        warm("query-session-store")(c.storage.querySessions.getPlan(ProbeQueryId)),
        warmBundle(c)
      )
    case ServiceKind.GraphApi => Vector.empty
  }

  /** graph-api's warm-up: the graph-store read of the readiness probe's node. */
  def graphWarmUp(reader: GraphReader): Vector[WarmUpStep] =
    ProbeNodeId.toVector.map(id => warm("graph-store")(reader.node(id)))

  /** query-api's warm-up: [[warmUpSteps]] plus the job queue verification its readiness runs. */
  def queryWarmUp(c: Common, queue: QueryJobQueue): Vector[WarmUpStep] =
    warmUpSteps(c, ServiceKind.QueryApi) :+ warm("job-queue")(queue.verify())

  /**
   * The query worker's warm-up: the ledger, audit and answer reads it makes before and after each
   * workflow (the job queue was already verified while composing the worker).
   */
  def workerWarmUp(c: Common): Vector[WarmUpStep] =
    Vector(warmLedger(c), warmAudit(c), warmAnswer(c))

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
      newJobId,
      log = c.log(ServiceKind.QueryApi.id)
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
      queryWarmUp(c, queue),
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
      warmUpSteps(c, ServiceKind.JobsApi),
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
      warmUpSteps(c, ServiceKind.EvidenceApi),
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
      graphWarmUp(reader),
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
      warmUpSteps(c, ServiceKind.ExplainApi),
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
   *
   * `embedder` is the configured provider's client itself (rag's `EmbeddingClients`), never a bare
   * function, so its own model version label is what rag's model guard checks: the configured
   * model, and every configured index unbound or bound to that model. The guard runs first (before
   * the run-ledger read), so a provider or index mismatch is the reason the process refuses to
   * start; `forErRun` runs it again at construction (a read-only check).
   */
  def engine(
      c: Common,
      executor: CypherExecutor,
      embedder: QueryEmbedder,
      model: ModelClient,
      clock: WorkflowClock
  ): Either[String, AnswerEngine] =
    for {
      _ <- CollaborationWorkflow.checkEmbeddingModel(c.storage, embedder)
      b <- binding(c.config, c.storage)
      wc <- WorkflowConfig.from(c.config.scholarChain, b)
      w <- CollaborationWorkflow.forErRun(
        wc,
        c.storage,
        executor,
        c.config.servicesRuntime.binding.erRunId,
        embedder,
        model,
        clock
      )
    } yield AnswerEngine.workflow(w, c.auditPorts)

  // ---- opening a process's dependencies --------------------------------------------------------

  /**
   * Opens a process's dependencies in order. Whatever was opened is closed (in reverse order) when
   * a later step fails or throws, so a startup failure leaves no client open.
   */
  final class Opening private[Composition] () {
    private var closers = Vector.empty[AutoCloseable]

    /** One dependency and what closes it. */
    def step[A](open: => Either[String, (A, AutoCloseable)]): Either[String, A] =
      open.map { case (a, closer) =>
        closers :+= closer
        a
      }

    /** One dependency and the several things that close it. */
    def steps[A](open: => Either[String, (A, Vector[AutoCloseable])]): Either[String, A] =
      open.map { case (a, cs) =>
        closers ++= cs
        a
      }

    private[Composition] def opened: Vector[AutoCloseable] = closers

    private[Composition] def closeAll(): Unit =
      closers.reverse.foreach(c =>
        try c.close()
        catch { case NonFatal(_) => () }
      )
  }

  /** Runs `body`; Right carries what to close, and a Left or a throw closes everything opened. */
  def opening[A](body: Opening => Either[String, A]): Either[String, (A, Vector[AutoCloseable])] = {
    val o = new Opening
    val result =
      try body(o)
      catch {
        case NonFatal(e) =>
          o.closeAll()
          throw e
      }
    result match {
      case Left(e) =>
        o.closeAll()
        Left(e)
      case Right(a) => Right((a, o.opened))
    }
  }

  /**
   * The engine of query-api and the worker from its three dependencies, opened in this order: the
   * graph executor (Neptune reader), the query embedder (the configured provider's client, see
   * [[QueryEmbedding]]), the synthesis model (Bedrock). A failing step closes the earlier ones.
   */
  def openEngine(
      c: Common,
      graph: () => Either[String, (CypherExecutor, AutoCloseable)],
      embedder: () => Either[String, (QueryEmbedder, AutoCloseable)],
      model: () => Either[String, (ModelClient, AutoCloseable)],
      clock: WorkflowClock
  ): Either[String, (AnswerEngine, Vector[AutoCloseable])] =
    opening { o =>
      for {
        executor <- o.step(graph())
        queryEmbedder <- o.step(embedder())
        synthesis <- o.step(model())
        e <- engine(c, executor, queryEmbedder, synthesis, clock)
      } yield e
    }

  /**
   * What a process may open beyond [[Common]], each only when called: the job queue (query-api and
   * the worker), the answer engine with its query embedder (query-api and the worker), and the
   * graph executor (graph-api).
   */
  final case class Openers(
      jobQueue: () => Either[String, (QueryJobQueue, AutoCloseable)],
      engine: () => Either[String, (AnswerEngine, Vector[AutoCloseable])],
      graph: () => Either[String, (CypherExecutor, AutoCloseable)]
  )

  /**
   * One HTTP service from [[Common]] and the openers it needs, with what to close. Only query-api
   * opens the engine, and so the query embedder: jobs-api, evidence-api and explain-api open
   * nothing more, and graph-api opens only the graph executor, so none of them needs the Voyage API
   * key or a Bedrock client.
   */
  def service(kind: ServiceKind, c: Common, open: Openers)
      : Either[String, (Assembled, Vector[AutoCloseable])] =
    kind match {
      case ServiceKind.QueryApi =>
        opening { o =>
          for {
            queue <- o.step(open.jobQueue())
            engine <- o.steps(open.engine())
          } yield queryApi(c, engine, queue)
        }
      case ServiceKind.JobsApi => Right((jobsApi(c), Vector.empty))
      case ServiceKind.EvidenceApi => Right((evidenceApi(c), Vector.empty))
      case ServiceKind.ExplainApi => Right((explainApi(c), Vector.empty))
      case ServiceKind.GraphApi => opening(o => o.step(open.graph()).map(graphApi(c, _)))
    }

  /**
   * The query worker from [[Common]] and its openers, with what to close: the job queue (verified
   * before anything else is opened), then the engine with its query embedder.
   */
  def openWorker(c: Common, open: Openers): Either[String, (QueryWorker, Vector[AutoCloseable])] =
    opening { o =>
      for {
        queue <- o.step(open.jobQueue())
        _ <- queue.verify().left.map(e => s"job queue verification: ${e.code}")
        engine <- o.steps(open.engine())
        w <- worker(c, engine, queue)
      } yield w
    }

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
