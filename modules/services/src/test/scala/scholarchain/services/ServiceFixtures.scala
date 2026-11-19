package scholarchain.services

import java.util.concurrent.atomic.AtomicInteger

import scholarchain.core.config.ServicesConfig
import scholarchain.core.ids.{
  ChunkId, CoauthorEdgeId, ContentHash, EvidenceBundleId, EvidenceId, MetricRecordId, ResearcherId
}
import scholarchain.core.model.*
import scholarchain.rag.workflow.{
  Abstention, AnswerPolicy, NotServable, StageListener, WorkflowError
}
import scholarchain.services.app.{
  AnswerEngine, EngineAnswer, JobService, QueryService, QuerySettings
}
import scholarchain.services.worker.{QueryWorker, WorkerSettings}
import scholarchain.services.auth.{ApiKeyAuthenticator, ApiKeyEntry, ApiKeys, Scope}
import scholarchain.services.http.{ApiRequest, ApiResponse, HttpPipeline, LogSink, RequestIdSource}
import scholarchain.services.ops.{Health, Metrics, ReadinessCheck}
import scholarchain.services.resilience.{BreakerPolicy, Bulkhead, CircuitBreaker, Downstream}
import scholarchain.services.runtime.{ApiAssembly, ApiBackend}
import scholarchain.storage.ServicesStorageFixtures
import scholarchain.storage.common.{
  Clock, CollectingRejectSink, Retrier, RetryPolicy, Sleeper, StorageError
}
import scholarchain.storage.dynamodb.{
  DynamoStore, EvidenceBundleRepository, IdempotencyRepository, InMemoryDynamoStore, Item,
  KeyCondition, LogicalTable, QueryAuditRepository, QueryJobLedgerRepository, QueryPage,
  QuerySessionRepository, WriteCondition
}
import scholarchain.storage.queue.{InMemoryMessageQueue, QueryJobQueue}

/**
 * Bounded, deterministic fixtures of the services tests: two researchers, one coauthor edge, one
 * metric record, one semantic profile, and the plan, bundle, answer, and `query-audit-v2` record of
 * one audited query (recorded for [[Operator]], the principal of [[AllKey]]), all valid under the
 * `core` validators.
 */
object ServiceFixtures {
  val RunId: String = "run-" + "a1" * 32
  val GraphPolicy = "coauthor-graph-v1"
  val MetricVersion = "researcher-metrics-v1"

  /**
   * Version labels of the records the fake engine ([[FakeEngine]], [[Stores.persist]]) writes. They
   * name the fake, never one of rag's identifiers: services passes recorded labels through verbatim
   * and asserts nothing about their values, so the frozen wire examples stay byte-stable when rag
   * moves a prompt or stage version. rag's live versions are asserted only where rag's real
   * workflow runs (EndToEndSuite), against rag's own constants.
   */
  val PlannerVersion = "fake-planner-v1"
  val BuilderVersion = "fake-evidence-builder-v1"
  val PromptVersions: Vector[String] = Vector("fake-synthesis-prompt-v1")
  val StageVersions: Vector[String] =
    Vector("fake-workflow-v1", PlannerVersion, "fake-claim-verifier-v1")
  val Window: TimeWindow = TimeWindow(2015, 2026)
  val Ada: String = ResearcherId.fromOrcid("0000-0002-1825-0097").get
  val Bo: String = ResearcherId.fromOrcid("0000-0002-1694-233X").get
  val Work = "doi:10.1145/3448016.3457550"
  val Sources: Vector[SourceSnapshot] = Vector(SourceSnapshot(SourceType.Dblp, "2026-10-01"))
  val QueryId = "qry-fixture-1"

  /** The principal of [[AllKey]]: the default submitter of fixture queries. */
  val Operator = "test-operator"
  val Question = "How many distinct coauthors did Ada have in 2015-2026?"

  def prov(producer: String, version: String, ids: String*): Provenance =
    Provenance.canonical(Sources, ids.toVector, RunId, producer, version, None)

  private def ev(t: EvidenceType, ref: String): String = EvidenceId.of(t, ref, RunId).toOption.get

  val MetricRef: String = MetricRecordId.of(Ada, 2015, 2026, MetricVersion).toOption.get
  val EdgeRef: String = CoauthorEdgeId.of(Ada, Bo, 2015, 2026, GraphPolicy).toOption.get
  val ProfileText: String =
    "Ada works on collaboration networks and temporal graph analytics. " * 40
  val ChunkRef: String =
    ChunkId.of(Ada, "profile-v1", "RESEARCHER_PROFILE", None, ContentHash.ofText(ProfileText))
      .toOption.get

  val MetricItem: EvidenceItem = EvidenceItem(
    EvidenceItem.SchemaVersion,
    ev(EvidenceType.MetricRecord, MetricRef),
    EvidenceType.MetricRecord,
    MetricRef,
    Vector(Ada),
    None,
    s"s3://graph-bucket/graph/spark-graph-analytics/run=$RunId/researcher-metrics/part-00000.jsonl",
    None,
    None,
    Some(Window),
    Some(1.0),
    None,
    prov("spark.metrics", MetricVersion, MetricRef)
  )

  val EdgeItem: EvidenceItem = EvidenceItem(
    EvidenceItem.SchemaVersion,
    ev(EvidenceType.CoauthorEdge, EdgeRef),
    EvidenceType.CoauthorEdge,
    EdgeRef,
    Vector(Ada, Bo),
    None,
    s"s3://graph-bucket/graph/spark-graph-analytics/run=$RunId/coauthor-edges/part-00000.jsonl",
    None,
    Some(Vector(Ada, Bo)),
    Some(Window),
    Some(0.75),
    None,
    prov("spark.canonical-graph", "canonical-graph-v1", Ada, Bo)
  )

  val ProfileItem: EvidenceItem = EvidenceItem(
    EvidenceItem.SchemaVersion,
    ev(EvidenceType.ResearcherProfile, ChunkRef),
    EvidenceType.ResearcherProfile,
    ChunkRef,
    Vector(Ada),
    None,
    s"s3://rag-bucket/rag/semantic-units/run=$RunId/profiles/part-00000.jsonl",
    Some(ChunkRef),
    None,
    None,
    Some(0.42),
    Some(ProfileText),
    prov("rag.semantic-units", "semantic-units-v1", ChunkRef)
  )

  def bundleFor(queryId: String): EvidenceBundle = {
    val ids = Vector(MetricItem, EdgeItem, ProfileItem).map(_.evidenceId)
    EvidenceBundle(
      EvidenceBundle.SchemaVersion,
      EvidenceBundleId.of(queryId, ids).toOption.get,
      queryId,
      RunId,
      BuilderVersion,
      Vector(Ada),
      Vector(MetricItem, EdgeItem),
      Vector(ProfileItem)
    )
  }

  def planFor(queryId: String, question: String): QueryPlan = QueryPlan(
    QueryPlan.SchemaVersion,
    queryId,
    PlannerVersion,
    ContentHash.ofText(question),
    None,
    None,
    Vector(QueryOperation.DirectCoauthors),
    Some(Window),
    Vector("Ada"),
    Vector.empty,
    Vector.empty,
    Vector.empty,
    Vector.empty,
    None,
    50,
    10,
    3
  )

  val ModelId = "fake-synthesis-v1"

  def answerFor(queryId: String): AnswerResponse = {
    val b = bundleFor(queryId)
    val claims = Vector(
      AnswerClaim(
        "claim-1",
        s"$Ada has 1 distinct coauthor in 2015-2026.",
        Vector(MetricItem.evidenceId),
        VerificationStatus.Verified,
        None
      ),
      AnswerClaim(
        "claim-2",
        s"$Ada and $Bo coauthored in 2015-2026.",
        Vector(EdgeItem.evidenceId),
        VerificationStatus.Verified,
        None
      )
    )
    val summary = "Ada has one distinct coauthor in 2015-2026."
    AnswerResponse(
      AnswerResponse.SchemaVersion,
      queryId,
      false,
      summary,
      claims,
      b.bundleId,
      b.evidenceIds,
      AnswerProvenance(
        RunId,
        PlannerVersion,
        PromptVersions,
        Vector(ModelId),
        AnswerPolicy.answerHash(queryId, false, summary, claims, b.bundleId, b.evidenceIds)
      )
    )
  }

  def auditFor(
      queryId: String,
      question: String,
      principal: String = Operator
  ): QueryAuditRecord = {
    val b = bundleFor(queryId)
    val a = answerFor(queryId)
    val attempts =
      Vector(ModelAttempt(ModelId, 1, ModelAttemptOutcome.Valid, Some(900), Some(120), 35L))
    QueryAuditRecord(
      QueryAuditRecord.SchemaVersion,
      queryId,
      Some(principal),
      ContentHash.ofText(question),
      PlannerVersion,
      Vector(QueryOperation.DirectCoauthors),
      Vector(Ada),
      Vector(IdentityOutcome("Ada", IdentityOutcomeStatus.Resolved, Some(Ada))),
      b.bundleId,
      b.graphEvidence.map(_.evidenceId),
      b.semanticContext.map(_.evidenceId),
      Vector.empty,
      Vector(MetricVersion),
      RunId,
      GraphPolicy,
      PromptVersions,
      Vector(
        "query-plan-v1",
        "evidence-bundle-v1",
        "answer-response-v1",
        QueryAuditRecord.SchemaVersion
      ),
      StageVersions,
      Vector(ModelId),
      attempts,
      Some(900L),
      Some(120L),
      Some(880),
      Vector(
        StageTiming("query-planner", 2L),
        StageTiming("researcher-resolver", 5L),
        StageTiming("answer-synthesis", 35L),
        StageTiming("audit", 4L)
      ),
      60L,
      a.claims.map(c => ClaimVerification(c.claimId, c.verificationStatus)),
      false,
      a.provenance.answerHash,
      Vector(StageIssue("semantic-context", "SEMANTIC_PARTIAL", "one index returned no results")),
      "2026-11-05T10:00:00.123Z"
    )
  }

  // ---- storage fakes ---------------------------------------------------------------------------

  final class Stores {
    val dynamo = new InMemoryDynamoStore
    private val retrier =
      new Retrier(RetryPolicy.noRetry, Clock.system, Sleeper.blocking, () => 0.0)
    val bundles = new EvidenceBundleRepository(dynamo, retrier)
    val audits = new QueryAuditRepository(dynamo, retrier)
    val sessions = new QuerySessionRepository(dynamo, retrier, Clock.system, 86400L)

    /** What the workflow persists for an audited query: plan, bundle, audit, answer. */
    def persist(queryId: String, question: String, principal: String = Operator): AnswerResponse = {
      val a = answerFor(queryId)
      sessions.putPlan(planFor(queryId, question)).toOption.get
      bundles.put(bundleFor(queryId)).toOption.get
      audits.put(auditFor(queryId, question, principal)).toOption.get
      sessions.putAnswer(a).toOption.get
      a
    }
  }

  /**
   * A deterministic answer engine standing in for the workflow in route tests: it persists the
   * fixture records exactly as the workflow would and returns the answer; it reports `stages` to
   * the progress listener, counts its calls, and can be told to sleep or fail. `stored` serves the
   * answers it produced, only to the principal they were produced for (the stand-in for
   * `servableAnswer`); `storedReads` counts its calls and `storedFailure` makes them fail.
   */
  final class FakeEngine(stores: Option[Stores] = None) extends AnswerEngine {
    val calls = new AtomicInteger(0)
    @volatile var sleepMs: Long = 0L
    @volatile var failWith: Option[WorkflowError] = None
    @volatile var lastQuestion: Option[String] = None
    @volatile var stages: Vector[String] =
      Vector(
        "query-planner",
        "researcher-resolver",
        "evidence-builder",
        "answer-synthesis",
        "audit"
      )
    @volatile var onStage: String => Unit = _ => ()
    @volatile var stageLoopNanos: Long = 0L
    val answers = new java.util.concurrent.ConcurrentHashMap[String, (String, AnswerResponse)]()
    val storedReads = new AtomicInteger(0)
    @volatile var storedFailure: Option[NotServable] = None
    @volatile var onStored: () => Unit = () => ()
    @volatile var lastPrincipal: Option[String] = None

    /** The abstention every answer reports (as rag's workflow result would carry it). */
    @volatile var abstention: Option[Abstention] = None

    override def answerOutcome(
        queryId: String,
        question: String,
        principalId: String,
        progress: StageListener
    ): Either[WorkflowError, EngineAnswer] =
      answer(queryId, question, principalId, progress).map(a => EngineAnswer(a, abstention))

    def answer(queryId: String, question: String, principalId: String, progress: StageListener)
        : Either[WorkflowError, AnswerResponse] = {
      calls.incrementAndGet()
      lastQuestion = Some(question)
      lastPrincipal = Some(principalId)
      val t0 = System.nanoTime()
      stages.foreach { st =>
        progress.stageCompleted(st, 1L)
        onStage(st)
      }
      stageLoopNanos = System.nanoTime() - t0
      if (sleepMs > 0) Thread.sleep(sleepMs)
      failWith match {
        case Some(e) => Left(e)
        case None =>
          val a =
            stores.map(_.persist(queryId, question, principalId)).getOrElse(answerFor(queryId))
          answers.put(queryId, principalId -> a)
          Right(a)
      }
    }

    def stored(queryId: String, principalId: String): Either[NotServable, AnswerResponse] = {
      storedReads.incrementAndGet()
      onStored()
      storedFailure.toLeft(()).flatMap(_ =>
        Option(answers.get(queryId)) match {
          case None => Left(NotServable("NO_ANSWER", "no answer is stored"))
          case Some((p, _)) if p != principalId =>
            Left(NotServable(
              "PRINCIPAL_MISMATCH",
              "the answer was not recorded for this principal"
            ))
          case Some((_, a)) => Right(a)
        }
      )
    }
  }

  /** A wall clock that moves only when told to. */
  final class ManualClock(start: Long) extends Clock {
    private var ms = start
    def nowMillis(): Long = synchronized(ms)
    def advance(delta: Long): Unit = synchronized { ms += delta }
  }

  /**
   * A monotonic clock that follows `System.nanoTime` and can be moved forward at once by a test
   * (time "spent" in a store call without sleeping for it).
   */
  final class MonoClock {
    private val offset = new java.util.concurrent.atomic.AtomicLong(0L)
    def apply(): Long = System.nanoTime() + offset.get()
    def advanceMs(ms: Long): Unit = { val _ = offset.addAndGet(ms * 1000000L) }
  }

  val NowMillis: Long = ServicesStorageFixtures.NowMillis
  val JobQueueUrl: String = ServicesStorageFixtures.JobQueueUrl
  val JobDlqUrl: String = ServicesStorageFixtures.JobDlqUrl

  /** `query.jobMaxReceiveCount` of the storage test configuration (3). */
  val JobMaxReceiveCount: Int = ServicesStorageFixtures.query.jobMaxReceiveCount

  /** The storage test configuration with `query.jobMaxReceiveCount = n` (nothing else changed). */
  def withJobMaxReceiveCount(n: Int): ServicesConfig = {
    val c = ServicesStorageFixtures.config
    val q = c.servicesRuntime.query
    c.copy(servicesRuntime = c.servicesRuntime.copy(query = q.copy(jobMaxReceiveCount = n)))
  }

  /**
   * The service-owned stores over in-memory fakes: the job ledger and idempotency repository on an
   * in-memory DynamoDB store, and the job queue (with its dead-letter queue and redrive policy as
   * Terraform would create them) on the in-memory SQS fake, bounded by the storage test
   * `servicesRuntime.query` (batch 5, wait 4 s, visibility 360 s) with `jobMaxReceiveCount =
   * maxReceiveCount` (`config`). As in production, the redrive policy and the queue's last-delivery
   * rule both use that one value, and a worker over these stores must take its `maxAttempts` from
   * it too ([[AsyncWorld]] does).
   */
  final class JobStores(val clock: Clock, val maxReceiveCount: Int = JobMaxReceiveCount) {
    val config: ServicesConfig = withJobMaxReceiveCount(maxReceiveCount)
    val dynamo = new InMemoryDynamoStore
    val slow = new SlowDynamo(dynamo)
    val retrier = new Retrier(RetryPolicy.noRetry, clock, Sleeper.blocking, () => 0.0)
    val ledger = new QueryJobLedgerRepository(slow, retrier, clock, 604800L)
    val idempotency = new IdempotencyRepository(slow, retrier, clock, 86400L)
    val mq = new InMemoryMessageQueue(clock)
    mq.createQueue(JobDlqUrl, 30, 1209600, 262144, None)
    mq.createQueue(JobQueueUrl, 30, 345600, 262144, Some(JobDlqUrl -> maxReceiveCount))
    val rejects = new CollectingRejectSink
    val queue: QueryJobQueue = QueryJobQueue
      .fromConfig(mq, config, retrier, rejects)
      .fold(e => throw new IllegalStateException(e), identity)
    def messages: Vector[(String, String, Int)] = mq.contents(JobQueueUrl)
  }

  /**
   * A DynamoDB store that delays and counts writes to the QueryJob table (for the progress
   * reporter's non-blocking guarantee), delays writes to the Idempotency table (a slow claim), can
   * fail the next writes of a job record entering a given state (`failJobPuts`, state wire ->
   * failures left), can run a hook once before the next job write (`beforeJobPut`, for a competing
   * writer), and otherwise delegates. `around` wraps every write: it gets the table, the item, and
   * the write itself (`proceed`), so a test can block a chosen write on a latch, order two writes,
   * or answer for the store; the default just proceeds. `aroundGet` does the same for every read
   * (`getItem`).
   */
  final class SlowDynamo(inner: DynamoStore) extends DynamoStore {
    @volatile var jobPutDelayMs: Long = 0L
    @volatile var idempotencyPutDelayMs: Long = 0L
    @volatile var around: (LogicalTable, Item.Item, () => Either[StorageError, Unit]) => Either[
      StorageError,
      Unit
    ] = (_, _, proceed) => proceed()
    @volatile var aroundGet
        : (LogicalTable, Item.Item, () => Either[StorageError, Option[Item.Item]]) => Either[
          StorageError,
          Option[Item.Item]
        ] = (_, _, proceed) => proceed()
    val jobPuts = new AtomicInteger(0)
    val failJobPuts = new java.util.concurrent.ConcurrentHashMap[String, Integer]()
    @volatile var beforeJobPut: Option[() => Unit] = None
    def putItem(table: LogicalTable, item: Item.Item, condition: WriteCondition)
        : Either[StorageError, Unit] = {
      if (table == LogicalTable.Idempotency && idempotencyPutDelayMs > 0)
        Thread.sleep(idempotencyPutDelayMs)
      if (table == LogicalTable.QueryJob) {
        jobPuts.incrementAndGet()
        if (jobPutDelayMs > 0) Thread.sleep(jobPutDelayMs)
        val hook = synchronized { val h = beforeJobPut; beforeJobPut = None; h }
        hook.foreach(_())
      }
      val state = Item.str(item, "state").getOrElse("")
      val injected = table == LogicalTable.QueryJob && failJobPuts.synchronized {
        Option(failJobPuts.get(state)).map(_.intValue).filter(_ > 0) match {
          case Some(n) =>
            failJobPuts.put(state, n - 1)
            true
          case None => false
        }
      }
      if (injected) Left(StorageError.Transient(s"injected write failure entering $state"))
      else around(table, item, () => inner.putItem(table, item, condition))
    }
    def getItem(table: LogicalTable, key: Item.Item): Either[StorageError, Option[Item.Item]] =
      aroundGet(table, key, () => inner.getItem(table, key))
    def query(
        table: LogicalTable,
        index: Option[String],
        condition: KeyCondition,
        limit: Int,
        exclusiveStartKey: Option[Item.Item]
    ): Either[StorageError, QueryPage] =
      inner.query(table, index, condition, limit, exclusiveStartKey)
  }

  val DefaultQuerySettings: QuerySettings = QuerySettings(200, 2000L, 100L, 5000L, 1000L, 86400L)

  /** query-api over a fake engine, in-memory job stores, and a manual clock. */
  final class QueryWorld(
      val engine: FakeEngine = new FakeEngine(),
      val settings: QuerySettings = DefaultQuerySettings,
      threshold: Int = 3,
      val clock: ManualClock = new ManualClock(NowMillis),
      queryIds: Option[() => String] = None,
      maxReceiveCount: Int = JobMaxReceiveCount
  ) {
    val mono = new MonoClock
    val metrics = new Metrics("query-api")
    val jobs = new JobStores(clock, maxReceiveCount)
    val workflow = downstream("collaboration-workflow", metrics, threshold)
    val store = downstream("query-store", metrics, threshold)
    private val qn = new AtomicInteger(0)
    private val jn = new AtomicInteger(0)
    val serviceLog = new CapturingLog
    val service = new QueryService(
      engine,
      workflow,
      store,
      jobs.ledger,
      jobs.queue,
      jobs.idempotency,
      settings,
      clock,
      queryIds.getOrElse(() => s"qry-route-${qn.incrementAndGet()}"),
      () => f"job-route-${jn.incrementAndGet()}%04d",
      () => mono(),
      serviceLog
    )
    val svc: Service = ServiceFixtures.service(
      ApiBackend.Query(service),
      metrics,
      Vector(workflow.breaker, store.breaker)
    )
    def post(
        body: String,
        headers: Map[String, String] = Map.empty,
        key: Option[String] = Some(AllKey)
    ): ApiResponse =
      svc.call("POST", "/v1/query", body, key, headers)
  }

  /** jobs-api over fresh in-memory job stores (for tests that need any Jobs backend). */
  def jobsBackend(): ApiBackend = {
    val js = new JobStores(Clock.system)
    ApiBackend.Jobs(
      new JobService(
        js.ledger,
        new FakeEngine(),
        downstream("job-store", new Metrics("jobs-api")),
        1000L
      )
    )
  }

  /**
   * Worker bounds of the tests: 5 s per job, 1 s reserve (a last delivery's workflow budget is 3
   * s), 2 in parallel, batch 5, `jobMaxReceiveCount` (3) attempts, a 2 s workflow deadline.
   */
  val DefaultWorkerSettings: WorkerSettings =
    WorkerSettings(5000L, 1000L, 2, 5, 0, JobMaxReceiveCount, 2000L)

  /**
   * The asynchronous path end to end over fakes: query-api (to submit), the query worker (driven
   * in-process with `pollOnce`), and jobs-api, all over the same job stores and engine. Wired as
   * production wires them: the job queue's `jobMaxReceiveCount` (redrive and last delivery) is the
   * worker's `maxAttempts`.
   */
  final class AsyncWorld(
      val engine: FakeEngine = new FakeEngine(),
      val settings: WorkerSettings = DefaultWorkerSettings,
      val clock: ManualClock = new ManualClock(NowMillis)
  ) {
    val query = new QueryWorld(engine, clock = clock, maxReceiveCount = settings.maxAttempts)
    val jobs: JobStores = query.jobs
    val workerLog = new CapturingLog
    val worker = new QueryWorker(jobs.queue, jobs.ledger, engine, settings, clock, workerLog)
    val jobsMetrics = new Metrics("jobs-api")
    val jobStore = downstream("job-store", jobsMetrics)
    val jobsApi: Service = ServiceFixtures.service(
      ApiBackend.Jobs(new JobService(jobs.ledger, engine, jobStore, 1000L)),
      jobsMetrics,
      Vector(jobStore.breaker)
    )
    def submit(question: String = Question, key: String = AllKey): ujson.Value = {
      val r = query.post(
        ujson.write(ujson.Obj("question" -> question, "mode" -> "ASYNC")),
        key = Some(key)
      )
      require(r.status == 202, r.body)
      json(r)
    }
    def status(jobId: String, key: String = AllKey): ApiResponse =
      jobsApi.call("GET", s"/v1/jobs/$jobId", key = Some(key))
    def result(jobId: String, key: String = AllKey): ApiResponse =
      jobsApi.call("GET", s"/v1/jobs/$jobId/result", key = Some(key))
    def poll(): Vector[scholarchain.services.worker.JobOutcome] =
      worker.pollOnce().fold(e => throw new IllegalStateException(e.toString), identity)
  }

  // ---- HTTP harness ------------------------------------------------------------------------------

  val AllKey = "sc-test-key-all-scopes-0123456789abcdef"
  val ReaderKey = "sc-test-key-evidence-only-0123456789abcd"
  val ClientKey = "sc-test-key-client-query-jobs-0123456789"

  /** A second principal that may read explanations and evidence ("test-auditor"). */
  val AuditorKey = "sc-test-key-auditor-explain-0123456789ab"

  def authenticator: ApiKeyAuthenticator = ApiKeyAuthenticator.of(Vector(
    ApiKeyEntry("test-operator", ApiKeys.digestHex(AllKey), Scope.values.toSet),
    ApiKeyEntry("test-reader", ApiKeys.digestHex(ReaderKey), Set(Scope.EvidenceRead)),
    ApiKeyEntry("test-client", ApiKeys.digestHex(ClientKey), Set(Scope.QueryWrite, Scope.JobsRead)),
    ApiKeyEntry(
      "test-auditor",
      ApiKeys.digestHex(AuditorKey),
      Set(Scope.ExplainRead, Scope.EvidenceRead)
    )
  )).fold(e => throw new IllegalStateException(e), identity)

  final class CapturingLog extends LogSink {
    val lines = new java.util.concurrent.ConcurrentLinkedQueue[String]()
    def info(line: String): Unit = { lines.add(line); () }
    def warn(line: String): Unit = { lines.add(line); () }
    def all: Vector[String] = { import scala.jdk.CollectionConverters.*; lines.asScala.toVector }
  }

  def ids: RequestIdSource = new RequestIdSource(new java.util.Random(7L), () => 1793000000L)

  def breaker(name: String, threshold: Int = 3): CircuitBreaker =
    new CircuitBreaker(
      name,
      BreakerPolicy.of(threshold, 30000L, 1).toOption.get,
      () => System.currentTimeMillis()
    )

  def downstream(name: String, metrics: Metrics, threshold: Int = 3, concurrent: Int = 4)
      : Downstream =
    new Downstream(
      name,
      breaker(name, threshold),
      new Bulkhead(s"$name-pool", concurrent, 4),
      metrics
    )

  /** One assembled service: its pipeline, its metrics, and its captured log. */
  final class Service(
      val pipeline: HttpPipeline,
      val metrics: Metrics,
      val log: CapturingLog,
      val health: Health
  ) {
    def call(
        method: String,
        target: String,
        body: String = "",
        key: Option[String] = Some(AllKey),
        headers: Map[String, String] = Map.empty
    ): ApiResponse = {
      val auth = key.map(k => "authorization" -> s"Bearer $k").toMap
      val ct = if (method == "POST") Map("content-type" -> "application/json") else Map.empty
      pipeline.handle(ApiRequest(method, target, ct ++ auth ++ headers, body))
    }
  }

  def service(
      backend: ApiBackend,
      metrics: Metrics,
      breakers: Vector[CircuitBreaker] = Vector.empty,
      checks: Vector[ReadinessCheck] = Vector.empty,
      readinessCacheMs: Long = 0L,
      nanoTime: () => Long = () => System.nanoTime()
  ): Service = {
    val log = new CapturingLog
    val health = new Health(backend.kind.id, checks, 500L, readinessCacheMs, nanoTime)
    new Service(
      ApiAssembly.pipeline(backend, health, metrics, breakers, authenticator, log, ids, true),
      metrics,
      log,
      health
    )
  }

  /** The `query-job-v1` record a QueryJob-table write carries. */
  def jobOf(item: Item.Item): Option[QueryJob] =
    Item.str(item, "jobJson").map(upickle.default.read[QueryJob](_))

  /** The `idempotency-record-v1` record an Idempotency-table write carries. */
  def idempotencyOf(item: Item.Item): Option[IdempotencyRecord] =
    Item.str(item, "recordJson").map(upickle.default.read[IdempotencyRecord](_))

  def json(r: ApiResponse): ujson.Value = ujson.read(r.body)
  def header(r: ApiResponse, name: String): Option[String] =
    r.headers.find(_._1.equalsIgnoreCase(name)).map(_._2)
}
