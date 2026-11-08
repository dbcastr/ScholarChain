package scholarchain.adversarial.support

import java.util.concurrent.atomic.AtomicInteger

import scholarchain.core.ids.{EvidenceBundleId, EvidenceId, MetricRecordId, ResearcherId}
import scholarchain.core.model.{
  AnswerClaim, AnswerProvenance, AnswerResponse, EvidenceType, VerificationStatus
}
import scholarchain.rag.workflow.{AnswerPolicy, NotServable, StageListener, WorkflowError}
import scholarchain.services.app.{AnswerEngine, JobService, QueryService, QuerySettings}
import scholarchain.services.http.ApiResponse
import scholarchain.services.ops.Metrics
import scholarchain.services.runtime.ApiBackend
import scholarchain.storage.common.{Clock, CollectingRejectSink, Retrier, RetryPolicy, Sleeper}
import scholarchain.storage.dynamodb.{
  IdempotencyRepository, InMemoryDynamoStore, QueryJobLedgerRepository
}
import scholarchain.storage.queue.{InMemoryMessageQueue, QueryJobQueue}

/**
 * query-api and jobs-api assembled as production assembles them (QueryService, JobService, the
 * storage idempotency and job-ledger repositories, the SQS job queue bounded by the contract
 * example configuration), over in-memory stores and a deterministic answer engine.
 */
object QueryHarness {
  val RunId: String = "run-" + "a" * 64
  val Ada: String = ResearcherId.fromOrcid("0000-0002-1825-0097").get

  /** A valid audited-answer shape for `queryId` (the engine stand-in returns it). */
  def answerFor(queryId: String): AnswerResponse = {
    val ref = MetricRecordId.of(Ada, 2015, 2026, RepoConfig.metricVersion).toOption.get
    val ev = EvidenceId.of(EvidenceType.MetricRecord, ref, RunId).toOption.get
    val bundle = EvidenceBundleId.of(queryId, Vector(ev)).toOption.get
    val claims = Vector(
      AnswerClaim(
        "claim-1",
        s"$Ada has 1 distinct coauthor in 2015-2026.",
        Vector(ev),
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
      bundle,
      Vector(ev),
      AnswerProvenance(
        RunId,
        "query-planner-v1",
        Vector("answer-synthesis-v1"),
        Vector("fake-synthesis-v1"),
        AnswerPolicy.answerHash(queryId, false, summary, claims, bundle, Vector(ev))
      )
    )
  }

  final class FakeEngine extends AnswerEngine {
    val calls = new AtomicInteger(0)
    @volatile var sleepMs = 0L
    @volatile var failWith: Option[WorkflowError] = None
    @volatile var throwWith: Option[RuntimeException] = None
    val questions = new java.util.concurrent.ConcurrentLinkedQueue[(String, String, String)]()
    private val answers =
      new java.util.concurrent.ConcurrentHashMap[String, (String, AnswerResponse)]()

    def answer(queryId: String, question: String, principalId: String, progress: StageListener)
        : Either[WorkflowError, AnswerResponse] = {
      calls.incrementAndGet()
      questions.add((queryId, question, principalId))
      if (sleepMs > 0) Thread.sleep(sleepMs)
      throwWith.foreach(e => throw e)
      failWith match {
        case Some(e) => Left(e)
        case None =>
          val a = answerFor(queryId)
          answers.put(queryId, principalId -> a)
          Right(a)
      }
    }

    def stored(queryId: String, principalId: String): Either[NotServable, AnswerResponse] =
      Option(answers.get(queryId)) match {
        case None => Left(NotServable("NO_ANSWER", "no answer is stored"))
        case Some((p, _)) if p != principalId =>
          Left(NotServable("PRINCIPAL_MISMATCH", "not recorded for this principal"))
        case Some((_, a)) => Right(a)
      }
  }

  final class ManualClock(start: Long) extends Clock {
    private var ms = start
    def nowMillis(): Long = synchronized(ms)
    def advance(d: Long): Unit = synchronized { ms += d }
  }

  final class World(val settings: QuerySettings =
    QuerySettings(200, 2000L, 100L, 5000L, 1000L, 86400L)) {
    val engine = new FakeEngine
    val clock = new ManualClock(1793000000000L)
    private val retrier = new Retrier(RetryPolicy.noRetry, clock, Sleeper.blocking, () => 0.0)
    val dynamo = new InMemoryDynamoStore
    val ledger = new QueryJobLedgerRepository(dynamo, retrier, clock, 604800L)
    val idempotency = new IdempotencyRepository(dynamo, retrier, clock, 86400L)
    private val q = RepoConfig.services.servicesRuntime.query
    val mq = new InMemoryMessageQueue(clock)
    mq.createQueue(q.jobDeadLetterQueueUrl, 30, 1209600, 262144, None)
    mq.createQueue(
      q.jobQueueUrl,
      30,
      345600,
      262144,
      Some(q.jobDeadLetterQueueUrl -> q.jobMaxReceiveCount)
    )
    val queue: QueryJobQueue = QueryJobQueue
      .fromConfig(mq, RepoConfig.services, retrier, new CollectingRejectSink)
      .fold(e => throw new IllegalStateException(e), identity)
    val metrics = new Metrics("query-api")
    val workflow = ServiceHarness.downstream("collaboration-workflow", metrics)
    val store = ServiceHarness.downstream("query-store", metrics)
    private val qn = new AtomicInteger(0)
    private val jn = new AtomicInteger(0)
    val service = new QueryService(
      engine,
      workflow,
      store,
      ledger,
      queue,
      idempotency,
      settings,
      clock,
      () => s"qry-adv-${qn.incrementAndGet()}",
      () => f"job-adv-${jn.incrementAndGet()}%04d"
    )
    val api: ServiceHarness.Service =
      ServiceHarness.service(
        ApiBackend.Query(service),
        metrics,
        Vector(workflow.breaker, store.breaker)
      )
    val jobsMetrics = new Metrics("jobs-api")
    val jobStore = ServiceHarness.downstream("job-store", jobsMetrics)
    val jobs: ServiceHarness.Service = ServiceHarness.service(
      ApiBackend.Jobs(new JobService(ledger, engine, jobStore, 1000L)),
      jobsMetrics,
      Vector(jobStore.breaker)
    )
    def messages: Vector[(String, String, Int)] = mq.contents(q.jobQueueUrl)

    def post(
        body: String,
        key: Option[String] = Some(ServiceHarness.QueryKey),
        headers: Map[String, String] = Map("content-type" -> "application/json")
    ): ApiResponse = api.call("POST", "/v1/query", body, key, headers)

    def keyed(body: String, idemKey: String, key: String = ServiceHarness.QueryKey): ApiResponse =
      post(body, Some(key), Map("content-type" -> "application/json", "idempotency-key" -> idemKey))
  }

  def q(question: String, mode: String = "SYNC"): String =
    ujson.write(ujson.Obj("question" -> question, "mode" -> mode))
}
