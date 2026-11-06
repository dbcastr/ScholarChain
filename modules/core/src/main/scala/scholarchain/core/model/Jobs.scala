package scholarchain.core.model

import java.time.Instant

import scholarchain.core.ids.{ContentHash, IdempotencyRecordId, JobId, PrincipalId, QueryId}
import scholarchain.core.validation.{Checks, Validator, Violation, ViolationCode}
import upickle.default.{macroRW, ReadWriter}
import upickle.implicits.allowUnknownKeys

/**
 * Runtime timestamps: UTC ISO-8601 instants `YYYY-MM-DDTHH:MM:SS[.fraction]Z` (fraction 1..9
 * digits) that `java.time.Instant.parse` accepts. The same format as `QueryAuditRecord.recordedAt`.
 * Timestamps are recorded data only, never an input to any identifier or hash.
 */
object UtcTimestamp {
  def isValid(s: String): Boolean = QueryAuditRecord.isRecordedAt(s)

  /** The instant of a valid timestamp; `None` when `s` is not in the format above. */
  def parse(s: String): Option[Instant] = if (isValid(s)) Some(Instant.parse(s)) else None

  /** The canonical text of an instant (`Instant.toString`), valid for years 0000..9999. */
  def format(i: Instant): String = i.toString
}

/** Lifecycle state of an asynchronous query job. SUCCEEDED and FAILED are terminal. */
sealed abstract class QueryJobState(val wire: String, val terminal: Boolean)
    extends WireValue
    with Product
    with Serializable
object QueryJobState {
  case object Queued extends QueryJobState("QUEUED", false)
  case object Running extends QueryJobState("RUNNING", false)
  case object Succeeded extends QueryJobState("SUCCEEDED", true)
  case object Failed extends QueryJobState("FAILED", true)

  val values: Vector[QueryJobState] = Vector(Queued, Running, Succeeded, Failed)
  def fromWire(s: String): Option[QueryJobState] = values.find(_.wire == s)
  implicit val rw: ReadWriter[QueryJobState] = WireEnum.readWriter("QueryJobState", values)
}

/** How a query is executed: answered within the request (SYNC) or as a queued job (ASYNC). */
sealed abstract class QueryExecutionMode(val wire: String)
    extends WireValue
    with Product
    with Serializable
object QueryExecutionMode {
  case object Sync extends QueryExecutionMode("SYNC")
  case object Async extends QueryExecutionMode("ASYNC")

  val values: Vector[QueryExecutionMode] = Vector(Sync, Async)
  def fromWire(s: String): Option[QueryExecutionMode] = values.find(_.wire == s)
  implicit val rw: ReadWriter[QueryExecutionMode] =
    WireEnum.readWriter("QueryExecutionMode", values)
}

/**
 * State of an idempotency record: claimed by a holder and not yet finished (IN_PROGRESS) or
 * finished (COMPLETED). An IN_PROGRESS record does not prove its holder is still running: a holder
 * may stop without completing, and a stale IN_PROGRESS record can then be taken over (see
 * [[IdempotencyRecord]]).
 */
sealed abstract class IdempotencyState(val wire: String)
    extends WireValue
    with Product
    with Serializable
object IdempotencyState {
  case object InProgress extends IdempotencyState("IN_PROGRESS")
  case object Completed extends IdempotencyState("COMPLETED")

  val values: Vector[IdempotencyState] = Vector(InProgress, Completed)
  def fromWire(s: String): Option[IdempotencyState] = values.find(_.wire == s)
  implicit val rw: ReadWriter[IdempotencyState] = WireEnum.readWriter("IdempotencyState", values)
}

/**
 * Operations that accept an Idempotency-Key. The wire string is `<METHOD> <path template>` and is
 * an input of [[scholarchain.core.ids.IdempotencyRecordId]].
 */
sealed abstract class IdempotentOperation(val wire: String)
    extends WireValue
    with Product
    with Serializable
object IdempotentOperation {
  case object PostQuery extends IdempotentOperation("POST /v1/query")

  val values: Vector[IdempotentOperation] = Vector(PostQuery)
  def fromWire(s: String): Option[IdempotentOperation] = values.find(_.wire == s)
  implicit val rw: ReadWriter[IdempotentOperation] =
    WireEnum.readWriter("IdempotentOperation", values)
}

/** Shared text rules of the runtime job records. */
private[model] object JobText {
  def codePoints(s: String): Int = s.codePointCount(0, s.length)
  def hasControl(s: String): Boolean = s.exists(ch => Character.isISOControl(ch))

  def timestamp(c: Checks, path: String, s: String): Unit =
    c.check(
      UtcTimestamp.isValid(s),
      path,
      ViolationCode.InvalidValue,
      "must be a UTC ISO-8601 instant YYYY-MM-DDTHH:MM:SS[.fraction]Z"
    )

  /** `a <= b` when both parse; unparseable values are reported by [[timestamp]] instead. */
  def notBefore(c: Checks, path: String, later: String, earlier: String, msg: String): Unit =
    (UtcTimestamp.parse(later), UtcTimestamp.parse(earlier)) match {
      case (Some(l), Some(e)) => c.check(!l.isBefore(e), path, ViolationCode.Inconsistent, msg)
      case _ => ()
    }
}

/**
 * Why a query job failed: a stable `code` (`[A-Z][A-Z0-9_]{0,63}`), a single-line `message`
 * (non-blank, at most 300 code points, no control characters; fixed text, never a downstream or
 * exception message), and whether a client may retry.
 */
@allowUnknownKeys(false)
final case class QueryJobError(code: String, message: String, retryable: Boolean)
object QueryJobError {
  implicit val rw: ReadWriter[QueryJobError] = macroRW

  val MaxMessageCodePoints = 300

  def check(c: Checks, path: String, e: QueryJobError): Unit = {
    c.check(
      QueryAuditRecord.isIssueCode(e.code),
      s"$path.code",
      ViolationCode.InvalidValue,
      "error codes match [A-Z][A-Z0-9_]{0,63}"
    )
    c.nonBlank(s"$path.message", e.message)
    c.check(
      JobText.codePoints(e.message) <= MaxMessageCodePoints,
      s"$path.message",
      ViolationCode.BoundExceeded,
      s"message exceeds $MaxMessageCodePoints code points"
    )
    c.check(
      !JobText.hasControl(e.message),
      s"$path.message",
      ViolationCode.InvalidValue,
      "message must be one line without control characters"
    )
  }
}

/**
 * One asynchronous query job (`query-job-v1`), keyed by `jobId`. The record is replaced as the job
 * progresses; every replacement must pass [[QueryJob.checkTransition]] against the stored record,
 * and `version` is the optimistic-concurrency counter (0 at creation, +1 per replacement).
 *
 * Field rules (validator):
 *   - `jobId` JobId; `queryId` QueryId; `principalId` PrincipalId (who submitted it);
 *     `questionHash` ContentHash of the question (provenance; the question text itself travels only
 *     in [[QueryJobMessage]]).
 *   - `stage`: the last workflow stage reported, a `QueryAuditRecord` stage name
 *     (`[a-z][a-z0-9-]{0,63}`), or null.
 *   - `attempt >= 1`; `version >= 0`.
 *   - Timestamps are [[UtcTimestamp]]s. `startedAt` is set exactly when the state is not QUEUED;
 *     `finishedAt` exactly when the state is terminal. They never go backwards: `createdAt <=
 *     startedAt <= finishedAt <= updatedAt` (absent ones skipped) and `createdAt <= updatedAt`.
 *   - `error` is set exactly when the state is FAILED; see [[QueryJobError]].
 */
@allowUnknownKeys(false)
final case class QueryJob(
    schemaVersion: String,
    jobId: String,
    queryId: String,
    principalId: String,
    questionHash: String,
    state: QueryJobState,
    stage: Option[String],
    attempt: Int,
    createdAt: String,
    updatedAt: String,
    startedAt: Option[String],
    finishedAt: Option[String],
    error: Option[QueryJobError],
    version: Long
) {

  /** QUEUED -> RUNNING, started at `at`. */
  def start(at: String): QueryJob =
    copy(state = QueryJobState.Running, startedAt = Some(at), updatedAt = at, version = version + 1)

  /** RUNNING -> RUNNING: the workflow finished `stage` at `at`. */
  def progress(stage: String, at: String): QueryJob =
    copy(stage = Some(stage), updatedAt = at, version = version + 1)

  /** RUNNING -> SUCCEEDED at `at`. */
  def succeed(at: String): QueryJob =
    copy(
      state = QueryJobState.Succeeded,
      finishedAt = Some(at),
      updatedAt = at,
      version = version + 1
    )

  /** RUNNING -> FAILED with `error` at `at`. */
  def fail(error: QueryJobError, at: String): QueryJob =
    copy(
      state = QueryJobState.Failed,
      error = Some(error),
      finishedAt = Some(at),
      updatedAt = at,
      version = version + 1
    )

  /** RUNNING -> QUEUED for another attempt at `at`. */
  def requeue(at: String): QueryJob =
    copy(
      state = QueryJobState.Queued,
      attempt = attempt + 1,
      startedAt = None,
      updatedAt = at,
      version = version + 1
    )
}

object QueryJob {
  val SchemaVersion = "query-job-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[QueryJob] = macroRW

  import QueryJobState.{Failed, Queued, Running, Succeeded}

  /**
   * The allowed `(current, next)` state pairs of [[checkTransition]]: QUEUED -> RUNNING; RUNNING ->
   * RUNNING (stage progress); RUNNING -> SUCCEEDED | FAILED; RUNNING -> QUEUED (retry). Terminal
   * states have no successor.
   */
  val AllowedTransitions: Set[(QueryJobState, QueryJobState)] = Set(
    Queued -> Running,
    Running -> Running,
    Running -> Succeeded,
    Running -> Failed,
    Running -> Queued
  )

  /** A new job: QUEUED, attempt 1, version 0, created and updated at `at`. */
  def queued(
      jobId: String,
      queryId: String,
      principalId: String,
      questionHash: String,
      at: String
  ): QueryJob =
    QueryJob(
      SchemaVersion,
      jobId,
      queryId,
      principalId,
      questionHash,
      Queued,
      None,
      1,
      at,
      at,
      None,
      None,
      None,
      0L
    )

  implicit val validator: Validator[QueryJob] =
    Validator[QueryJob](SupportedSchemaVersions) { j =>
      Checks.structure(j) { c =>
        c.schema("schemaVersion", j.schemaVersion, SupportedSchemaVersions)
        c.id("jobId", j.jobId, JobId.isValid, "job")
        c.id("queryId", j.queryId, QueryId.isValid, "query")
        c.check(
          PrincipalId.isValid(j.principalId),
          "principalId",
          ViolationCode.MissingProvenance,
          "missing or malformed principal ID"
        )
        c.check(
          ContentHash.isValid(j.questionHash),
          "questionHash",
          ViolationCode.MissingProvenance,
          "question hash must be sha256:<64 lowercase hex>"
        )
        j.stage.foreach { s =>
          c.check(
            QueryAuditRecord.isStageName(s),
            "stage",
            ViolationCode.InvalidValue,
            "stage names match [a-z][a-z0-9-]{0,63}"
          )
        }
        c.check(j.attempt >= 1, "attempt", ViolationCode.InvalidValue, "must be >= 1")
        c.nonNegative("version", j.version)

        JobText.timestamp(c, "createdAt", j.createdAt)
        JobText.timestamp(c, "updatedAt", j.updatedAt)
        j.startedAt.foreach(JobText.timestamp(c, "startedAt", _))
        j.finishedAt.foreach(JobText.timestamp(c, "finishedAt", _))

        c.check(
          j.startedAt.isDefined == (j.state != Queued),
          "startedAt",
          ViolationCode.Inconsistent,
          "startedAt is set exactly when the state is not QUEUED"
        )
        c.check(
          j.finishedAt.isDefined == j.state.terminal,
          "finishedAt",
          ViolationCode.Inconsistent,
          "finishedAt is set exactly when the state is SUCCEEDED or FAILED"
        )
        c.check(
          j.error.isDefined == (j.state == Failed),
          "error",
          ViolationCode.Inconsistent,
          "error is set exactly when the state is FAILED"
        )
        j.error.foreach(e => QueryJobError.check(c, "error", e))

        val back = "timestamps must not go backwards"
        JobText.notBefore(c, "updatedAt", j.updatedAt, j.createdAt, s"$back: createdAt > updatedAt")
        j.startedAt.foreach { s =>
          JobText.notBefore(c, "startedAt", s, j.createdAt, s"$back: createdAt > startedAt")
          JobText.notBefore(c, "startedAt", j.updatedAt, s, s"$back: startedAt > updatedAt")
        }
        j.finishedAt.foreach { f =>
          JobText.notBefore(
            c,
            "finishedAt",
            f,
            j.startedAt.getOrElse(j.createdAt),
            s"$back: finishedAt precedes startedAt"
          )
          JobText.notBefore(c, "finishedAt", j.updatedAt, f, s"$back: finishedAt > updatedAt")
        }
      }
    }

  private def prefixed(prefix: String, vs: Vector[Violation]): Vector[Violation] =
    vs.map(v => v.copy(path = if (v.path.isEmpty) prefix else s"$prefix.${v.path}"))

  /**
   * Whether `next` may replace `current`. Both records must be valid on their own (violations are
   * returned with paths prefixed `current.` / `next.`); then:
   *   - `(current.state, next.state)` is in [[AllowedTransitions]], else INVALID_TRANSITION at
   *     `next.state`;
   *   - `schemaVersion`, `jobId`, `queryId`, `principalId`, `questionHash`, `createdAt` are
   *     unchanged;
   *   - `next.version == current.version + 1`;
   *   - `next.updatedAt >= current.updatedAt`;
   *   - QUEUED -> RUNNING: same attempt, `next.startedAt >= current.updatedAt`;
   *   - RUNNING -> RUNNING: only `stage`, `updatedAt` and `version` change;
   *   - RUNNING -> SUCCEEDED | FAILED: same attempt and `startedAt`, `next.finishedAt >=
   *     current.updatedAt`;
   *   - RUNNING -> QUEUED: `next.attempt == current.attempt + 1`.
   * Codes: INVALID_TRANSITION for a disallowed pair, INCONSISTENT for every other rule. An empty
   * result means the replacement is allowed.
   */
  def checkTransition(current: QueryJob, next: QueryJob): Vector[Violation] = {
    val own = prefixed("current", validator.validate(current)) ++
      prefixed("next", validator.validate(next))
    if (own.nonEmpty) own
    else {
      val c = new Checks
      def same[A](field: String, a: A, b: A): Unit =
        c.check(a == b, s"next.$field", ViolationCode.Inconsistent, s"$field must not change")
      same("schemaVersion", current.schemaVersion, next.schemaVersion)
      same("jobId", current.jobId, next.jobId)
      same("queryId", current.queryId, next.queryId)
      same("principalId", current.principalId, next.principalId)
      same("questionHash", current.questionHash, next.questionHash)
      same("createdAt", current.createdAt, next.createdAt)
      c.check(
        next.version == current.version + 1,
        "next.version",
        ViolationCode.Inconsistent,
        "version must be current.version + 1"
      )
      JobText.notBefore(
        c,
        "next.updatedAt",
        next.updatedAt,
        current.updatedAt,
        "updatedAt must not go backwards"
      )
      (current.state, next.state) match {
        case (Queued, Running) =>
          same("attempt", current.attempt, next.attempt)
          next.startedAt.foreach { s =>
            JobText.notBefore(
              c,
              "next.startedAt",
              s,
              current.updatedAt,
              "startedAt must not precede the previous updatedAt"
            )
          }
        case (Running, Running) =>
          same("attempt", current.attempt, next.attempt)
          same("startedAt", current.startedAt, next.startedAt)
        case (Running, Succeeded) | (Running, Failed) =>
          same("attempt", current.attempt, next.attempt)
          same("startedAt", current.startedAt, next.startedAt)
          next.finishedAt.foreach { f =>
            JobText.notBefore(
              c,
              "next.finishedAt",
              f,
              current.updatedAt,
              "finishedAt must not precede the previous updatedAt"
            )
          }
        case (Running, Queued) =>
          c.check(
            next.attempt == current.attempt + 1,
            "next.attempt",
            ViolationCode.Inconsistent,
            "a retry must increment attempt by exactly 1"
          )
        case (from, to) =>
          c.fail(
            "next.state",
            ViolationCode.InvalidTransition,
            s"${from.wire} -> ${to.wire} is not an allowed query job transition"
          )
      }
      c.result
    }
  }
}

/**
 * The idempotency record of one client request (`idempotency-record-v1`), keyed by `recordId`. It
 * stores only `keyHash` (the ContentHash of the Idempotency-Key), never the key itself.
 *
 * Field rules (validator):
 *   - `recordId` must equal `IdempotencyRecordId.of(principalId, operation, keyHash)`.
 *   - `principalId` PrincipalId; `keyHash` and `requestHash` ContentHash (`requestHash` is the
 *     ContentHash of the canonical request body, so the same key with a different body is
 *     detectable); `queryId` QueryId; `jobId` JobId or null.
 *   - `mode` SYNC never has a `jobId`; `mode` ASYNC has one once `state` is COMPLETED.
 *   - `createdAt` and `expiresAt` are [[UtcTimestamp]]s with `createdAt < expiresAt`.
 *
 * Meaning of `createdAt` (documentation of the contract; the validator checks only the rules
 * above): for an IN_PROGRESS record it is the time its current holder claimed it, which is either
 * the first claim of the key or a takeover of a stale IN_PROGRESS record. A takeover replaces the
 * stored record with one identical in every field except a strictly later `createdAt`; `expiresAt`
 * is kept, so a takeover never extends the record's lifetime and `createdAt < expiresAt` still
 * holds. A record can be taken over more than once, and `createdAt` only moves forward. A COMPLETED
 * record keeps the `createdAt` of the IN_PROGRESS record it completed, so it is the last claim
 * time, not necessarily the time the key was first seen. Deciding when a record is stale, and
 * performing the takeover, belong to the services and storage modules, not to this contract.
 */
@allowUnknownKeys(false)
final case class IdempotencyRecord(
    schemaVersion: String,
    recordId: String,
    principalId: String,
    operation: IdempotentOperation,
    keyHash: String,
    requestHash: String,
    mode: QueryExecutionMode,
    state: IdempotencyState,
    queryId: String,
    jobId: Option[String],
    createdAt: String,
    expiresAt: String
)

object IdempotencyRecord {
  val SchemaVersion = "idempotency-record-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[IdempotencyRecord] = macroRW

  implicit val validator: Validator[IdempotencyRecord] =
    Validator[IdempotencyRecord](SupportedSchemaVersions) { r =>
      Checks.structure(r) { c =>
        c.schema("schemaVersion", r.schemaVersion, SupportedSchemaVersions)
        c.check(
          PrincipalId.isValid(r.principalId),
          "principalId",
          ViolationCode.MissingProvenance,
          "missing or malformed principal ID"
        )
        c.check(
          ContentHash.isValid(r.keyHash),
          "keyHash",
          ViolationCode.InvalidValue,
          "key hash must be sha256:<64 lowercase hex>"
        )
        c.check(
          ContentHash.isValid(r.requestHash),
          "requestHash",
          ViolationCode.MissingProvenance,
          "request hash must be sha256:<64 lowercase hex>"
        )
        IdempotencyRecordId.of(r.principalId, r.operation, r.keyHash) match {
          case Right(expected) =>
            c.check(
              r.recordId == expected,
              "recordId",
              ViolationCode.IdMismatch,
              s"record ID '${r.recordId}' differs from '$expected'"
            )
          case Left(_) =>
            c.id("recordId", r.recordId, IdempotencyRecordId.isValid, "idempotency record")
        }
        c.id("queryId", r.queryId, QueryId.isValid, "query")
        c.optId("jobId", r.jobId, JobId.isValid, "job")
        r.mode match {
          case QueryExecutionMode.Sync =>
            c.check(
              r.jobId.isEmpty,
              "jobId",
              ViolationCode.Inconsistent,
              "a SYNC request has no job"
            )
          case QueryExecutionMode.Async =>
            c.check(
              r.jobId.isDefined || r.state == IdempotencyState.InProgress,
              "jobId",
              ViolationCode.Inconsistent,
              "a COMPLETED ASYNC request names its job"
            )
        }
        JobText.timestamp(c, "createdAt", r.createdAt)
        JobText.timestamp(c, "expiresAt", r.expiresAt)
        (UtcTimestamp.parse(r.createdAt), UtcTimestamp.parse(r.expiresAt)) match {
          case (Some(created), Some(expires)) =>
            c.check(
              expires.isAfter(created),
              "expiresAt",
              ViolationCode.Inconsistent,
              "expiresAt must be after createdAt"
            )
          case _ => ()
        }
      }
    }
}

/**
 * The queue message that hands one asynchronous query job to a worker (`query-job-message-v1`).
 *
 * Field rules (validator):
 *   - `jobId` JobId; `queryId` QueryId; `principalId` PrincipalId.
 *   - `question` non-blank, at most [[QueryJobMessage.MaxQuestionCodePoints]] code points (the
 *     contract ceiling; the deployment bound `servicesRuntime.query.maxQuestionCodePoints` is
 *     applied with [[QueryJobMessage.checkQuestionBound]]).
 *   - `questionHash` must equal `ContentHash.ofText(question)` (ID_MISMATCH otherwise).
 *   - `enqueuedAt` a [[UtcTimestamp]]; `attempt >= 1` (the job attempt the message was sent for).
 *
 * How a worker treats a message's `attempt` (the stale-attempt rule), once the message matches its
 * job ([[QueryJobMessage.checkAgainst]]):
 *   - job terminal (SUCCEEDED or FAILED): the message is acknowledged and skipped, whatever its
 *     attempt;
 *   - job QUEUED: the worker starts the job's current attempt, whatever the message's attempt. A
 *     message older than the job is therefore processed, not skipped, so a job whose requeue
 *     message was lost or is not yet delivered is never left without a message to run it;
 *   - job RUNNING and `attempt < job.attempt`: the message is superseded; it is acknowledged and
 *     skipped ([[QueryJobMessage.isSuperseded]]);
 *   - job RUNNING and `attempt >= job.attempt`: the message is left unacknowledged while the
 *     running attempt is live, and may take the job over (a requeue to `attempt + 1`, then a start)
 *     once that attempt is stale.
 */
@allowUnknownKeys(false)
final case class QueryJobMessage(
    schemaVersion: String,
    jobId: String,
    queryId: String,
    principalId: String,
    question: String,
    questionHash: String,
    enqueuedAt: String,
    attempt: Int
)

object QueryJobMessage {
  val SchemaVersion = "query-job-message-v1"
  val SupportedSchemaVersions: Set[String] = Set(SchemaVersion)
  implicit val rw: ReadWriter[QueryJobMessage] = macroRW

  /** Contract ceiling on question length; equals the upper bound of the configuration key. */
  val MaxQuestionCodePoints = 10000

  implicit val validator: Validator[QueryJobMessage] =
    Validator[QueryJobMessage](SupportedSchemaVersions) { m =>
      Checks.structure(m) { c =>
        c.schema("schemaVersion", m.schemaVersion, SupportedSchemaVersions)
        c.id("jobId", m.jobId, JobId.isValid, "job")
        c.id("queryId", m.queryId, QueryId.isValid, "query")
        c.check(
          PrincipalId.isValid(m.principalId),
          "principalId",
          ViolationCode.MissingProvenance,
          "missing or malformed principal ID"
        )
        c.nonBlank("question", m.question)
        c.check(
          JobText.codePoints(m.question) <= MaxQuestionCodePoints,
          "question",
          ViolationCode.BoundExceeded,
          s"question exceeds $MaxQuestionCodePoints code points"
        )
        c.check(
          m.questionHash == ContentHash.ofText(m.question),
          "questionHash",
          ViolationCode.IdMismatch,
          "questionHash must equal the ContentHash of question"
        )
        JobText.timestamp(c, "enqueuedAt", m.enqueuedAt)
        c.check(m.attempt >= 1, "attempt", ViolationCode.InvalidValue, "must be >= 1")
      }
    }

  /** BOUND_EXCEEDED at `question` when it is longer than the configured bound. */
  def checkQuestionBound(m: QueryJobMessage, maxQuestionCodePoints: Int): Vector[Violation] = {
    val c = new Checks
    c.check(
      JobText.codePoints(m.question) <= maxQuestionCodePoints,
      "question",
      ViolationCode.BoundExceeded,
      s"question exceeds the configured $maxQuestionCodePoints code points"
    )
    c.result
  }

  /**
   * The stale-attempt rule's skip case: true exactly when `job` is RUNNING and the message was sent
   * for an older attempt (`m.attempt < job.attempt`). A message older than a QUEUED job is not
   * superseded: the worker processes it, starting the job's current attempt (see the class
   * comment).
   */
  def isSuperseded(m: QueryJobMessage, job: QueryJob): Boolean =
    job.state == QueryJobState.Running && m.attempt < job.attempt

  /**
   * The message belongs to `job`: same `jobId`, `queryId`, `principalId` and `questionHash`
   * (ID_MISMATCH at `job.<field>` otherwise).
   */
  def checkAgainst(m: QueryJobMessage, job: QueryJob): Vector[Violation] = {
    val c = new Checks
    def same(field: String, a: String, b: String): Unit =
      c.check(a == b, s"job.$field", ViolationCode.IdMismatch, s"$field differs from the job")
    same("jobId", m.jobId, job.jobId)
    same("queryId", m.queryId, job.queryId)
    same("principalId", m.principalId, job.principalId)
    same("questionHash", m.questionHash, job.questionHash)
    c.result
  }
}
