package scholarchain.services.app

import scholarchain.core.ids.{ContentHash, IdempotencyRecordId, JobId, QueryId}
import scholarchain.core.model.{
  AnswerResponse, IdempotencyRecord, IdempotencyState, IdempotentOperation, QueryExecutionMode,
  QueryJob, QueryJobError, QueryJobMessage, QueryJobState
}
import scholarchain.rag.workflow.{
  Abstention, AuditPorts, CollaborationWorkflow, NotServable, StageListener, WorkflowError
}
import scholarchain.services.api.{
  JobLinks, JobReferenceResponse, QueryLinks, QueryMode, QueryRequest, QueryResponse
}
import scholarchain.services.http.{ApiError, ErrorCode, ErrorDetail, LogSink}
import scholarchain.services.resilience.Downstream
import scholarchain.storage.common.{Clock, StorageError}
import scholarchain.storage.dynamodb.{
  ClaimOutcome, IdempotencyRepository, QueryJobLedgerRepository, WriteOutcome
}
import scholarchain.storage.queue.QueryJobQueue

/**
 * The Graph-RAG answer path the query API and the query worker compose: rag's
 * `CollaborationWorkflow.run`, which plans, retrieves, synthesizes, verifies, audits (recording the
 * submitting principal on the `query-audit-v2` record), and stores the answer, and
 * `CollaborationWorkflow.servableAnswer`, which serves a stored answer only together with its
 * consistent audit and only to the principal recorded on it. Services never reimplement any of
 * those stages; this seam only lets route tests substitute a deterministic engine.
 *
 * The query API and the worker call [[answerOutcome]], which also carries the run's abstention
 * reason; an engine that does not override it reports none ([[answer]] alone).
 */
trait AnswerEngine {
  def answer(
      queryId: String,
      question: String,
      principalId: String,
      progress: StageListener
  ): Either[WorkflowError, AnswerResponse]

  /** [[answer]] together with the run's abstention, if it abstained. */
  def answerOutcome(
      queryId: String,
      question: String,
      principalId: String,
      progress: StageListener
  ): Either[WorkflowError, EngineAnswer] =
    answer(queryId, question, principalId, progress).map(a => EngineAnswer(a, None))

  def stored(queryId: String, principalId: String): Either[NotServable, AnswerResponse]
}

/**
 * One workflow run as the services see it: the client-facing answer and, when it abstained, rag's
 * machine-readable [[Abstention]] (reason code, stage, model attempt counters; no text). The
 * abstention is only logged ([[AbstentionLog]]); the HTTP response is the answer alone.
 */
final case class EngineAnswer(answer: AnswerResponse, abstention: Option[Abstention] = None)

object AnswerEngine {
  def workflow(w: CollaborationWorkflow, ports: AuditPorts): AnswerEngine = new AnswerEngine {
    def answer(queryId: String, question: String, principalId: String, progress: StageListener)
        : Either[WorkflowError, AnswerResponse] =
      answerOutcome(queryId, question, principalId, progress).map(_.answer)
    override def answerOutcome(
        queryId: String,
        question: String,
        principalId: String,
        progress: StageListener
    ): Either[WorkflowError, EngineAnswer] =
      w.run(queryId, question, principalId, progress).map(r => EngineAnswer(r.answer, r.abstention))
    def stored(queryId: String, principalId: String): Either[NotServable, AnswerResponse] =
      CollaborationWorkflow.servableAnswer(ports, queryId, principalId)
  }
}

/**
 * The one structured line logged when a workflow run abstained (query-api's synchronous answer and
 * the query worker's job): event `query_abstained`, the service, the query ID, the job ID (worker
 * only), then exactly rag's [[Abstention.logFields]] in their fixed order (abstentionReason,
 * abstentionStage, modelAttempts, modelStopReason, outputTokens, maxOutputTokens,
 * retriesStoppedByDeadline). It never holds the question, evidence, the answer summary, researcher
 * names, the principal, or any key.
 */
object AbstentionLog {
  val Event = "query_abstained"

  def line(service: String, queryId: String, jobId: Option[String], a: Abstention): String =
    ujson.write(ujson.Obj.from(
      Vector[(String, ujson.Value)](
        "event" -> ujson.Str(Event),
        "service" -> ujson.Str(service),
        "queryId" -> ujson.Str(queryId)
      ) ++ jobId.map(j => "jobId" -> ujson.Str(j)).toVector ++
        a.logFields.map { case (k, v) => k -> (ujson.Str(v): ujson.Value) }
    ))
}

/**
 * The whole-request time bound of one `POST /v1/query` (`query.maxTimeoutMs`, `core`'s
 * whole-handling bound that the drain and visibility rules rely on), on the monotonic clock. Every
 * store call and the workflow get at most the time that remains, so the idempotency claim, the
 * workflow, and the completion together end within it; once nothing remains the request is a 504
 * TIMEOUT without calling anything further.
 */
final class RequestBudget(totalMs: Long, nanoTime: () => Long = () => System.nanoTime()) {
  private val deadline = nanoTime() + totalMs * 1000000L

  def remainingMs: Long = (deadline - nanoTime()) / 1000000L

  /** `ms` capped by what remains, or 504 TIMEOUT when nothing remains. */
  def limit(ms: Long): Either[ApiError, Long] = {
    val r = remainingMs
    if (r < 1L) Left(RequestBudget.Exhausted) else Right(math.min(ms, r))
  }
}

object RequestBudget {
  val Exhausted: ApiError =
    ApiError(ErrorCode.Timeout, "the request did not finish within its time limit")
}

/**
 * Bounds of the query API (from `servicesRuntime.query`): the question size; the client time limit
 * range of a synchronous query (`minTimeoutMs <= defaultTimeoutMs <= maxTimeoutMs`; the default
 * exceeds the workflow deadline `operations.synchronousDeadlineMs`, so a slow query normally ends
 * as the workflow's own audited abstention rather than a 504); `storeTimeoutMs`
 * (`query.timeoutMs`), the time limit of each idempotency, job-ledger, and job-queue call; and the
 * idempotency record lifetime.
 */
final case class QuerySettings(
    maxQuestionCodePoints: Int,
    defaultTimeoutMs: Long,
    minTimeoutMs: Long,
    maxTimeoutMs: Long,
    storeTimeoutMs: Long,
    idempotencyTtlSeconds: Long
) {
  require(
    maxQuestionCodePoints >= 1 && maxQuestionCodePoints <= 10000,
    "maxQuestionCodePoints 1..10000"
  )
  require(minTimeoutMs >= 1L && minTimeoutMs <= defaultTimeoutMs, "minTimeoutMs within 1..default")
  require(defaultTimeoutMs <= maxTimeoutMs, "defaultTimeoutMs <= maxTimeoutMs")
  require(storeTimeoutMs >= 1L, "storeTimeoutMs >= 1")
  require(idempotencyTtlSeconds >= 1L, "idempotencyTtlSeconds >= 1")
}

/** What `POST /v1/query` returns: an answer (200) or a job reference (202). */
enum QueryOutcome {

  /** `replayed`: the answer of an earlier request with the same Idempotency-Key and body. */
  case Answered(response: QueryResponse, replayed: Boolean)

  /** `replayed`: the job of an earlier request with the same Idempotency-Key and body. */
  case Queued(reference: JobReferenceResponse, replayed: Boolean)
}

/**
 * The query API's application service.
 *
 * Validation: question bounds; constraints the workflow can honor (window, graphLimit, vectorLimit,
 * and maxPathDepth are 422 UNSUPPORTED_CONSTRAINT); the client time limit within the configured
 * range; a well-formed `Idempotency-Key`. Invalid requests never consume a key.
 *
 * Time: the whole request is bounded by `maxTimeoutMs` ([[RequestBudget]], started before anything
 * else): every store call gets `min(storeTimeoutMs, remaining)` and the workflow
 * `min(timeoutMs, remaining)`, so a slow idempotency claim shortens the workflow's time instead of
 * extending the request, and a request in flight at SIGTERM ends within `http.drainSeconds`.
 *
 * SYNC: a fresh query ID (`qry-<uuid>`) and the workflow, run for the authenticated principal, on
 * the workflow bulkhead under the request's time limit and the workflow circuit breaker. ASYNC: a
 * fresh job ID (`job-<uuid>`), a QUEUED `query-job-v1` written to the job ledger, and a
 * `query-job-message-v1` enqueued; the answer is computed by the query worker, never in the request
 * thread. If the enqueue of an unkeyed ASYNC request fails after the job was created, the job is
 * moved to FAILED (`ENQUEUE_FAILED`, retryable) before the 502 is returned, so no QUEUED job is
 * left without a message; the client never learned its job ID. A keyed request keeps its QUEUED job
 * instead: a retry with the same key completes the submission (enqueues the message).
 *
 * Idempotency-Key (the record holds the key's hash only, keyed by principal, operation and key
 * hash, so two principals never share a record):
 *   - first use: an IN_PROGRESS record is claimed before any work, then completed;
 *   - same key, same body, record COMPLETED: SYNC replays the stored answer (`servableAnswer` for
 *     the caller, the workflow does not run again); ASYNC returns the same job reference;
 *   - same key, different body: 409 IDEMPOTENCY_CONFLICT;
 *   - same key, same body, record IN_PROGRESS: ASYNC finishes the submission idempotently (job
 *     create is put-if-absent; a duplicate message is deduplicated by the worker) and returns the
 *     job reference; SYNC replays the answer if it is already stored, answers 409
 *     IDEMPOTENCY_IN_PROGRESS (retryable, `Retry-After`) while the original request may still be
 *     running ([[inProgressWindowMs]] after the record's `createdAt`), and otherwise (the original
 *     ended without completing, for example after a workflow failure) takes the record over
 *     single-flight (storage's `takeOver` compare-and-swap; only the winner runs the workflow
 *     again, under the record's query ID, which the workflow treats idempotently; every concurrent
 *     loser gets 409 IDEMPOTENCY_IN_PROGRESS, or the replay once the winner has completed); a
 *     record too close to its expiry for a whole run is not taken over (409 until it expires);
 *   - an expired record is claimed again (storage's conditional write), also when it expires
 *     between the claim's read and a takeover.
 * Completing a record is best effort: if it fails after the answer is stored, the next replay finds
 * the stored answer and completes it.
 */
final class QueryService(
    engine: AnswerEngine,
    workflow: Downstream,
    store: Downstream,
    ledger: QueryJobLedgerRepository,
    queue: QueryJobQueue,
    idempotency: IdempotencyRepository,
    settings: QuerySettings,
    clock: Clock,
    newQueryId: () => String,
    newJobId: () => String,
    nanoTime: () => Long = () => System.nanoTime(),
    log: LogSink = LogSink.slf4j("query-api")
) {

  /**
   * How long an IN_PROGRESS SYNC record counts as possibly still running: the original request's
   * whole handling ends within `maxTimeoutMs` of its budget start, which precedes the record's
   * `createdAt`; one store-call limit (`storeTimeoutMs`) is added as margin for the claim write and
   * for wall-clock differences between query-api instances.
   */
  val inProgressWindowMs: Long = settings.maxTimeoutMs + settings.storeTimeoutMs

  private def bad(field: String, issue: String): ApiError =
    ApiError.invalid("the query request is invalid", ErrorDetail(field, issue))

  def validate(r: QueryRequest): Either[ApiError, Long] = {
    val q = Option(r.question).getOrElse("")
    val unsupported = Vector(
      r.constraints.window.map(_ => "window"),
      r.constraints.graphLimit.map(_ => "graphLimit"),
      r.constraints.vectorLimit.map(_ => "vectorLimit"),
      r.constraints.maxPathDepth.map(_ => "maxPathDepth")
    ).flatten
    if (q.trim.isEmpty) Left(bad("question", "must not be blank"))
    else if (q.codePointCount(0, q.length) > settings.maxQuestionCodePoints)
      Left(bad("question", s"at most ${settings.maxQuestionCodePoints} code points"))
    else if (q.exists(c => Character.isISOControl(c) && c != '\n' && c != '\t' && c != '\r'))
      Left(bad("question", "control characters are not allowed"))
    else if (unsupported.nonEmpty)
      Left(ApiError.unsupported(
        "the query workflow cannot apply these constraints; state them in the question",
        unsupported.map(f => ErrorDetail(s"constraints.$f", "unsupported"))*
      ))
    else
      r.constraints.timeoutMs match {
        case None => Right(settings.defaultTimeoutMs)
        case Some(t) if t >= settings.minTimeoutMs && t <= settings.maxTimeoutMs => Right(t)
        case Some(_) =>
          Left(bad(
            "constraints.timeoutMs",
            s"must be within ${settings.minTimeoutMs}..${settings.maxTimeoutMs}"
          ))
      }
  }

  def submit(
      principalId: String,
      r: QueryRequest,
      idempotencyKey: Option[String]
  ): Either[ApiError, QueryOutcome] = {
    val budget = new RequestBudget(settings.maxTimeoutMs, nanoTime)
    val req = Req(principalId, r, budget)
    for {
      timeoutMs <- validate(r)
      keyHash <- idempotencyKey match {
        case None => Right(None)
        case Some(k) if IdempotencyKeys.isValid(k) => Right(Some(IdempotencyKeys.keyHash(k)))
        case Some(_) => Left(bad("Idempotency-Key", "1..128 visible ASCII characters"))
      }
      out <- keyHash match {
        case None =>
          val queryId = newQueryId()
          r.mode match {
            case QueryMode.Sync => answer(req, queryId, timeoutMs, None, replayed = false)
            case QueryMode.Async =>
              queueJob(req, newJobId(), queryId, Stamps.now(clock), None, false)
          }
        case Some(kh) => keyed(req, timeoutMs, kh)
      }
    } yield out
  }

  /** One request: the authenticated principal, the decoded body, and its time budget. */
  private final case class Req(principalId: String, body: QueryRequest, budget: RequestBudget)

  // ---- synchronous -----------------------------------------------------------------------------

  private def answer(
      req: Req,
      queryId: String,
      timeoutMs: Long,
      record: Option[IdempotencyRecord],
      replayed: Boolean
  ): Either[ApiError, QueryOutcome] =
    for {
      _ <- ids(queryId, None)
      limit <- req.budget.limit(timeoutMs)
      a <- workflow.call(limit)(
        engine.answerOutcome(queryId, req.body.question, req.principalId, StageListener.NoOp)
      )(_.left.map(Faults.workflow))
    } yield {
      a.abstention.foreach(ab => log.info(AbstentionLog.line("query-api", queryId, None, ab)))
      record.foreach(complete(req, _, None))
      QueryOutcome.Answered(QueryService.response(queryId, a.answer), replayed)
    }

  private def storedAnswer(req: Req, queryId: String): Either[ApiError, Option[AnswerResponse]] =
    req.budget.limit(settings.storeTimeoutMs).flatMap(limit =>
      store.call(limit)(engine.stored(queryId, req.principalId)) {
        case Right(a) => Right(Some(a))
        case Left(n) if n.code == "NO_ANSWER" => Right(None)
        case Left(n) => Left(Faults.notServable(n))
      }
    )

  // ---- asynchronous ----------------------------------------------------------------------------

  private def storeCall[A](req: Req)(task: => Either[StorageError, A]): Either[ApiError, A] =
    req.budget.limit(settings.storeTimeoutMs).flatMap(limit =>
      store.call(limit)(task)(_.left.map(Faults.storage))
    )

  /**
   * Makes sure the job exists (put-if-absent: the identical QUEUED record again is Unchanged; a job
   * that has already moved on is CONFLICT, which here means it exists), enqueues its message when
   * it is still QUEUED (a duplicate message is deduplicated by the worker), completes the
   * idempotency record (best effort), and returns the job reference.
   */
  private def queueJob(
      req: Req,
      jobId: String,
      queryId: String,
      createdAt: String,
      record: Option[IdempotencyRecord],
      replayed: Boolean
  ): Either[ApiError, QueryOutcome] = {
    val principalId = req.principalId
    val question = req.body.question
    val fresh =
      QueryJob.queued(jobId, queryId, principalId, ContentHash.ofText(question), createdAt)
    for {
      _ <- ids(queryId, Some(jobId))
      limit <- req.budget.limit(settings.storeTimeoutMs)
      created <- store.call(limit)(ledger.create(fresh)) {
        case Right(_: WriteOutcome) => Right(())
        case Left(_: StorageError.Conflict) if record.isDefined => Right(())
        case Left(e) => Left(Faults.storage(e))
      }
      job <- storeCall(req)(ledger.get(jobId)).flatMap(
        _.toRight(ApiError(ErrorCode.DependencyFailed, "the job was not recorded; retry later"))
      )
      _ <-
        if (job.state == QueryJobState.Queued)
          storeCall(req)(queue.enqueue(QueryJobMessage(
            QueryJobMessage.SchemaVersion,
            jobId,
            queryId,
            principalId,
            question,
            job.questionHash,
            Stamps.notBefore(clock, job.updatedAt),
            job.attempt
          ))).map(_ => ()).left.map { e =>
            if (record.isEmpty) failUnqueued(req, job)
            e
          }
        else Right(created)
    } yield {
      record.foreach(complete(req, _, Some(jobId)))
      QueryOutcome.Queued(QueryService.reference(job), replayed)
    }
  }

  /**
   * An unkeyed ASYNC job whose message could not be enqueued: QUEUED -> RUNNING -> FAILED
   * (`ENQUEUE_FAILED`), each a conditional ledger transition, best effort within the request
   * budget. A lost race on the first write means a worker received a message after all (an enqueue
   * whose response was lost) and owns the job, so nothing more is done. A call can return Left
   * although its write was applied (a bulkhead timeout or interrupt, or a non-retryable error after
   * the write landed), and any Left ends this cleanup, so what is left depends on which writes were
   * applied, not on what each call returned:
   *   - the first write not applied: the job stays QUEUED;
   *   - the first write applied (even when its result was lost) and the job not then failed: it
   *     stays RUNNING, with no message of its own if the enqueue really failed (the one exception
   *     to the worker's carrier invariant, see `QueryWorker`).
   * When the enqueue really failed, the job stays so until its ledger TTL expires (`jobTtlSeconds`
   * after the `updatedAt` of its last applied ledger write: its create, or its QUEUED -> RUNNING
   * write). When the enqueue in fact landed (only its response was lost), a worker later receives
   * its message and recovers the job through its usual paths, which run it again or fail it. For
   * example: a QUEUED job is claimed and run as usual; a RUNNING one is taken over once stale
   * (older than the worker's `maxTimeoutMs`) and run again, or failed `ATTEMPTS_EXHAUSTED` when its
   * attempts are used up; a RUNNING one whose deliveries all arrive before it is stale (each left
   * unacknowledged, `RUNNING_ELSEWHERE`) is redriven to the dead-letter queue, whose drain fails it
   * `DELIVERY_EXHAUSTED` once it is stale. That is bounded wasted work. In every case the job ID
   * was never returned, so no client can observe the job.
   */
  private def failUnqueued(req: Req, queued: QueryJob): Unit = {
    val _ = for {
      running <- storeCall(req)(
        ledger.transition(queued, queued.start(Stamps.notBefore(clock, queued.updatedAt)))
      )
      failed <- storeCall(req)(ledger.transition(
        running,
        running.fail(QueryService.EnqueueFailed, Stamps.notBefore(clock, running.updatedAt))
      ))
    } yield failed
  }

  // ---- Idempotency-Key -------------------------------------------------------------------------

  /** What identifies a keyed request: its record ID, key hash, canonical body hash, and mode. */
  private final case class Key(
      recordId: String,
      keyHash: String,
      requestHash: String,
      mode: QueryExecutionMode
  )

  private def keyed(req: Req, timeoutMs: Long, keyHash: String): Either[ApiError, QueryOutcome] = {
    val mode = req.body.mode match {
      case QueryMode.Sync => QueryExecutionMode.Sync
      case QueryMode.Async => QueryExecutionMode.Async
    }
    for {
      recordId <- IdempotencyRecordId.of(req.principalId, IdempotentOperation.PostQuery, keyHash)
        .left.map(_ => ApiError(ErrorCode.Internal, "the request could not be keyed"))
      key = Key(recordId, keyHash, QueryCanon.requestHash(req.body), mode)
      out <- claimKey(req, timeoutMs, key, QueryService.Reclaims)
    } yield out
  }

  /**
   * Claims the key with a fresh IN_PROGRESS record (fresh query and job IDs). `reclaims`: how many
   * more fresh claims a takeover that finds the record gone may start (bounded, so a key that keeps
   * expiring under a racing request cannot loop).
   */
  private def claimKey(
      req: Req,
      timeoutMs: Long,
      key: Key,
      reclaims: Int
  ): Either[ApiError, QueryOutcome] = {
    val now = Stamps.now(clock)
    val jobId = Option.when(key.mode == QueryExecutionMode.Async)(newJobId())
    val claim = IdempotencyRecord(
      IdempotencyRecord.SchemaVersion,
      key.recordId,
      req.principalId,
      IdempotentOperation.PostQuery,
      key.keyHash,
      key.requestHash,
      key.mode,
      IdempotencyState.InProgress,
      newQueryId(),
      jobId,
      now,
      Stamps.plusSeconds(now, settings.idempotencyTtlSeconds)
    )
    storeCall(req)(idempotency.claim(claim)).flatMap {
      case ClaimOutcome.Claimed => run(req, timeoutMs, claim, replayed = false)
      case ClaimOutcome.Existing(e) if !sameRequest(key, e) => Left(QueryService.Conflict)
      case ClaimOutcome.Existing(e) => resume(req, timeoutMs, key, e, reclaims)
    }
  }

  private def sameRequest(key: Key, e: IdempotencyRecord): Boolean =
    e.requestHash == key.requestHash && e.mode == key.mode

  /** Runs a claimed (or taken-over) request under the record's query and job IDs. */
  private def run(
      req: Req,
      timeoutMs: Long,
      record: IdempotencyRecord,
      replayed: Boolean
  ): Either[ApiError, QueryOutcome] =
    record.jobId match {
      case None => answer(req, record.queryId, timeoutMs, Some(record), replayed)
      case Some(jobId) =>
        queueJob(req, jobId, record.queryId, record.createdAt, Some(record), replayed)
    }

  private def resume(
      req: Req,
      timeoutMs: Long,
      key: Key,
      e: IdempotencyRecord,
      reclaims: Int
  ): Either[ApiError, QueryOutcome] =
    (e.mode, e.state) match {
      case (QueryExecutionMode.Async, IdempotencyState.Completed) =>
        e.jobId match {
          case None => Left(ApiError(ErrorCode.Internal, "the request could not be identified"))
          case Some(jobId) =>
            storeCall(req)(ledger.get(jobId)).flatMap {
              case Some(job) => Right(QueryOutcome.Queued(QueryService.reference(job), true))
              case None =>
                Left(ApiError.notFound("the job of this idempotent request has expired"))
            }
        }
      case (QueryExecutionMode.Async, IdempotencyState.InProgress) =>
        run(req, timeoutMs, e, replayed = true)
      case (QueryExecutionMode.Sync, IdempotencyState.Completed) => replayCompleted(req, e)
      case (QueryExecutionMode.Sync, IdempotencyState.InProgress) =>
        storedAnswer(req, e.queryId).flatMap {
          case Some(a) =>
            complete(req, e, None)
            Right(QueryOutcome.Answered(QueryService.response(e.queryId, a), true))
          case None =>
            // One wall-clock reading decides staleness and stamps the takeover.
            val nowMs = clock.nowMillis()
            if (Stamps.millis(e.createdAt).forall(nowMs - _ < inProgressWindowMs))
              Left(QueryService.InProgress)
            else takeOver(req, timeoutMs, key, e, nowMs, reclaims)
        }
    }

  private def replayCompleted(req: Req, e: IdempotencyRecord): Either[ApiError, QueryOutcome] =
    storedAnswer(req, e.queryId).flatMap {
      case Some(a) => Right(QueryOutcome.Answered(QueryService.response(e.queryId, a), true))
      case None =>
        Left(ApiError(
          ErrorCode.DependencyFailed,
          "the stored answer is not servable: it is missing or failed its audit checks"
        ))
    }

  /**
   * A stale IN_PROGRESS SYNC record (its holder's whole request ended without completing it): taken
   * over single-flight with storage's compare-and-swap, `takeOver(stale, stale with createdAt =
   * now)`, within the request budget. Only `Claimed` makes this request the holder: it runs the
   * workflow under the taken record's query ID and completes the taken record. `Existing(r)` means
   * another request won (or the record was completed): `r` is re-evaluated without a second
   * takeover (COMPLETED replays, IN_PROGRESS is 409, another body is 409 CONFLICT); ownership is
   * never inferred from `r` being equal to the proposed record. A record that is gone (absent or
   * expired) is claimed afresh, at most [[QueryService.Reclaims]] times per request.
   *
   * A record with less than [[inProgressWindowMs]] of life left is not taken over: a takeover's run
   * could outlive the record, and after its expiry a fresh claim could start a second run while the
   * first is still going. Such a request is 409 IDEMPOTENCY_IN_PROGRESS; once the record has
   * expired the key is claimed afresh.
   */
  private def takeOver(
      req: Req,
      timeoutMs: Long,
      key: Key,
      stale: IdempotencyRecord,
      nowMs: Long,
      reclaims: Int
  ): Either[ApiError, QueryOutcome] =
    if (Stamps.millis(stale.expiresAt).forall(_ - nowMs < inProgressWindowMs))
      Left(QueryService.InProgress)
    else {
      val next = stale.copy(createdAt = Stamps.at(nowMs))
      req.budget.limit(settings.storeTimeoutMs).flatMap(limit =>
        store.call(limit)(idempotency.takeOver(stale, next)) {
          case Right(o) => Right(Some(o))
          case Left(_: StorageError.NotFound) => Right(None)
          case Left(e) => Left(Faults.storage(e))
        }
      ).flatMap {
        case Some(ClaimOutcome.Claimed) => run(req, timeoutMs, next, replayed = false)
        case Some(ClaimOutcome.Existing(r)) if !sameRequest(key, r) => Left(QueryService.Conflict)
        case Some(ClaimOutcome.Existing(r)) if r.state == IdempotencyState.Completed =>
          replayCompleted(req, r)
        case Some(ClaimOutcome.Existing(_)) => Left(QueryService.InProgress)
        case None if reclaims > 0 => claimKey(req, timeoutMs, key, reclaims - 1)
        case None =>
          Left(ApiError(ErrorCode.DependencyFailed, "the store could not serve the request"))
      }
    }

  /**
   * Best effort, within what remains of the request budget; a lost race (already completed by a
   * concurrent request) is fine.
   */
  private def complete(req: Req, record: IdempotencyRecord, jobId: Option[String]): Unit = {
    val _ = req.budget.limit(settings.storeTimeoutMs).flatMap(limit =>
      store.call(limit)(idempotency.complete(record, jobId)) {
        case Right(c) => Right(c)
        case Left(_: StorageError.ConditionFailed) => Right(record)
        case Left(e) => Left(Faults.storage(e))
      }
    )
  }

  private def ids(queryId: String, jobId: Option[String]): Either[ApiError, Unit] =
    if (QueryId.isValid(queryId) && jobId.forall(JobId.isValid)) Right(())
    else Left(ApiError(ErrorCode.Internal, "the request could not be identified"))
}

object QueryService {

  /** Fresh claims one request may start after a takeover found its record gone. */
  val Reclaims = 1

  val Conflict: ApiError = ApiError(
    ErrorCode.IdempotencyConflict,
    "this Idempotency-Key was already used with a different request body"
  )

  val InProgress: ApiError = ApiError(
    ErrorCode.IdempotencyInProgress,
    "a request with this Idempotency-Key is still in progress; retry later"
  )

  def links(queryId: String, a: AnswerResponse): QueryLinks =
    QueryLinks(
      s"/v1/explain/$queryId",
      a.evidenceIds.map(id => s"/v1/evidence/$id?bundleId=${a.evidenceBundleId}")
    )

  def response(queryId: String, a: AnswerResponse): QueryResponse =
    QueryResponse(
      QueryResponse.SchemaVersion,
      queryId,
      QueryMode.Sync,
      "COMPLETED",
      Some(a),
      links(queryId, a)
    )

  def reference(job: QueryJob): JobReferenceResponse =
    JobReferenceResponse(
      JobReferenceResponse.SchemaVersion,
      job.jobId,
      job.queryId,
      QueryMode.Async,
      job.state,
      JobLinks.of(job.jobId, job.queryId)
    )

  /** The typed error of an unkeyed ASYNC job whose message could not be enqueued. */
  val EnqueueFailed: QueryJobError = QueryJobError(
    "ENQUEUE_FAILED",
    "the query could not be queued; submit it again",
    true
  )

  def newQueryIds: () => String = () => QueryId.fromUuid(java.util.UUID.randomUUID())
  def newJobIds: () => String = () => JobId.fromUuid(java.util.UUID.randomUUID())
}
