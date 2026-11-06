package scholarchain.core.model

import scholarchain.core.JobFixtures.*
import scholarchain.core.TestResources
import scholarchain.core.ids.{ContentHash, IdempotencyRecordId}
import scholarchain.core.json.{CodecError, CoreJson}
import scholarchain.core.validation.{Validator, Violation, ViolationCode}

/**
 * Runtime job contracts: `query-job-v1` invariants and transition rules, `idempotency-record-v1`
 * (key hash only, derived record ID, mode and expiry rules), and `query-job-message-v1` (question
 * hash bound to the question text).
 */
class JobContractSuite extends munit.FunSuite {

  private def pc(vs: Vector[Violation]): Vector[(String, String)] = vs.map(v => v.path -> v.code)

  private def violations[A](a: A)(implicit v: Validator[A]): Vector[(String, String)] =
    pc(v.validate(a))

  private def transition(a: QueryJob, b: QueryJob): Vector[(String, String)] =
    pc(QueryJob.checkTransition(a, b))

  import ViolationCode.{
    BoundExceeded,
    EmptyField,
    IdMismatch,
    Inconsistent,
    InvalidTransition,
    InvalidValue,
    MalformedId,
    MissingProvenance
  }

  // ---- QueryJob: single-record invariants -----------------------------------------------------

  test("the fixtures are valid in every state") {
    val succeeded = Running.succeed("2026-11-03T16:53:08Z")
    Vector(Queued, Running, FailedRetry, succeeded).foreach { j =>
      assertEquals(violations(j), Vector.empty, j.state.wire)
    }
    assertEquals(Queued.version, 0L)
    assertEquals(Queued.attempt, 1)
    assertEquals(Running.version, 2L)
    assertEquals(FailedRetry.attempt, 2)
    assertEquals(FailedRetry.version, 6L)
  }

  test("identifiers and provenance are checked") {
    assertEquals(violations(Running.copy(jobId = "qry-1")), Vector("jobId" -> MalformedId))
    assertEquals(violations(Running.copy(queryId = "job-1")), Vector("queryId" -> MalformedId))
    assertEquals(
      violations(Running.copy(principalId = "Demo")),
      Vector("principalId" -> MissingProvenance)
    )
    assertEquals(
      violations(Running.copy(questionHash = "sha256:abc")),
      Vector("questionHash" -> MissingProvenance)
    )
    assertEquals(
      violations(Running.copy(schemaVersion = "query-job-v2")),
      Vector("schemaVersion" -> ViolationCode.UnsupportedSchemaVersion)
    )
    assertEquals(violations(Running.copy(stage = Some("Resolve"))), Vector("stage" -> InvalidValue))
    assertEquals(violations(Running.copy(attempt = 0)), Vector("attempt" -> InvalidValue))
    assertEquals(violations(Running.copy(version = -1L)), Vector("version" -> InvalidValue))
  }

  test("startedAt is present exactly unless QUEUED; finishedAt exactly when terminal") {
    assertEquals(
      violations(Queued.copy(startedAt = Some(CreatedAt))),
      Vector("startedAt" -> Inconsistent)
    )
    assertEquals(violations(Running.copy(startedAt = None)), Vector("startedAt" -> Inconsistent))
    assertEquals(
      violations(Running.copy(finishedAt = Some(Running.updatedAt))),
      Vector("finishedAt" -> Inconsistent)
    )
    val succeeded = Running.succeed("2026-11-03T16:53:08Z")
    assertEquals(
      violations(succeeded.copy(finishedAt = None)),
      Vector("finishedAt" -> Inconsistent)
    )
  }

  test("error is present exactly when FAILED, and its fields are bounded") {
    assertEquals(violations(Running.copy(error = Some(JobError))), Vector("error" -> Inconsistent))
    assertEquals(violations(FailedRetry.copy(error = None)), Vector("error" -> Inconsistent))
    def withError(e: QueryJobError) = violations(FailedRetry.copy(error = Some(e)))
    assertEquals(withError(JobError.copy(code = "failed")), Vector("error.code" -> InvalidValue))
    assertEquals(withError(JobError.copy(message = " ")), Vector("error.message" -> EmptyField))
    assertEquals(
      withError(JobError.copy(message = "x" * 301)),
      Vector("error.message" -> BoundExceeded)
    )
    assertEquals(withError(JobError.copy(message = "x" * 300)), Vector.empty)
    assertEquals(
      withError(JobError.copy(message = "line one\nline two")),
      Vector("error.message" -> InvalidValue)
    )
  }

  test("timestamps use the UTC instant format and never go backwards") {
    assertEquals(
      violations(Queued.copy(createdAt = "2026-11-03 16:53:00", updatedAt = "2026-11-03T16:53Z")),
      Vector("createdAt" -> InvalidValue, "updatedAt" -> InvalidValue)
    )
    assertEquals(
      violations(Queued.copy(updatedAt = "2026-11-03T16:52:59Z")),
      Vector("updatedAt" -> Inconsistent)
    )
    assertEquals(
      violations(Running.copy(startedAt = Some("2026-11-03T16:52:59Z"))),
      Vector("startedAt" -> Inconsistent)
    )
    assertEquals(
      violations(Running.copy(startedAt = Some("2026-11-03T16:53:05Z"))),
      Vector("startedAt" -> Inconsistent)
    )
    assertEquals(
      violations(FailedRetry.copy(finishedAt = Some("2026-11-03T16:53:05Z"))),
      Vector("finishedAt" -> Inconsistent)
    )
    assertEquals(
      violations(FailedRetry.copy(finishedAt = Some("2026-11-03T16:53:11Z"))),
      Vector("finishedAt" -> Inconsistent)
    )
    assertEquals(UtcTimestamp.format(java.time.Instant.parse(CreatedAt)), CreatedAt)
    assertEquals(UtcTimestamp.parse("2026-11-03T16:53:00+01:00"), None)
  }

  // ---- QueryJob: transitions ------------------------------------------------------------------

  test("the allowed transitions are frozen; every other state pair is INVALID_TRANSITION") {
    val (q, r, ok, ko) = (
      QueryJobState.Queued,
      QueryJobState.Running,
      QueryJobState.Succeeded,
      QueryJobState.Failed
    )
    assertEquals(
      QueryJob.AllowedTransitions,
      Set[(QueryJobState, QueryJobState)](q -> r, r -> r, r -> ok, r -> ko, r -> q)
    )
    val examples: Map[QueryJobState, QueryJob] = Map(
      q -> Queued,
      r -> Running,
      ok -> Running.succeed("2026-11-03T16:53:08Z"),
      ko -> FailedRetry
    )
    for {
      from <- QueryJobState.values
      to <- QueryJobState.values
      if !QueryJob.AllowedTransitions.contains(from -> to)
    } {
      // A next record of the target state that is otherwise a plausible successor.
      val target = examples(to)
      val next = target.copy(
        attempt = examples(from).attempt,
        createdAt = examples(from).createdAt,
        version = examples(from).version + 1,
        updatedAt = "2026-11-03T16:59:00Z",
        finishedAt = target.finishedAt.map(_ => "2026-11-03T16:59:00Z")
      )
      val got = transition(examples(from), next)
      assert(got.contains("next.state" -> InvalidTransition), s"${from.wire} -> ${to.wire}: $got")
    }
  }

  test("each allowed transition built with the record helpers is accepted") {
    val started = Queued.start("2026-11-03T16:53:01Z")
    assertEquals(transition(Queued, started), Vector.empty)
    val progressed = started.progress("plan", "2026-11-03T16:53:02Z")
    assertEquals(transition(started, progressed), Vector.empty)
    assertEquals(transition(progressed, progressed.succeed("2026-11-03T16:53:03Z")), Vector.empty)
    assertEquals(
      transition(progressed, progressed.fail(JobError, "2026-11-03T16:53:03Z")),
      Vector.empty
    )
    val requeued = progressed.requeue("2026-11-03T16:53:03Z")
    assertEquals(transition(progressed, requeued), Vector.empty)
    assertEquals(requeued.attempt, 2)
    assertEquals(requeued.startedAt, None)
    assertEquals(transition(requeued, requeued.start("2026-11-03T16:53:04Z")), Vector.empty)
  }

  test("terminal states have no successor") {
    val succeeded = Running.succeed("2026-11-03T16:53:08Z")
    assertEquals(
      transition(succeeded, succeeded.copy(updatedAt = "2026-11-03T16:53:09Z", version = 4L)),
      Vector("next.state" -> InvalidTransition)
    )
    assertEquals(
      transition(
        FailedRetry,
        FailedRetry.requeue("2026-11-03T16:53:11Z").copy(error = None, finishedAt = None)
      ),
      Vector("next.state" -> InvalidTransition)
    )
  }

  test("a retry increments attempt by exactly one; other transitions keep it") {
    val requeued = Running.requeue("2026-11-03T16:53:05Z")
    assertEquals(
      transition(Running, requeued.copy(attempt = Running.attempt)),
      Vector("next.attempt" -> Inconsistent)
    )
    assertEquals(
      transition(Running, requeued.copy(attempt = Running.attempt + 2)),
      Vector("next.attempt" -> Inconsistent)
    )
    assertEquals(
      transition(Queued, Queued.start("2026-11-03T16:53:01Z").copy(attempt = 2)),
      Vector("next.attempt" -> Inconsistent)
    )
    assertEquals(
      transition(Running, Running.succeed("2026-11-03T16:53:08Z").copy(attempt = 2)),
      Vector("next.attempt" -> Inconsistent)
    )
  }

  test("version increments by exactly one") {
    val next = Running.progress("retrieve", "2026-11-03T16:53:05Z")
    assertEquals(
      transition(Running, next.copy(version = Running.version)),
      Vector(
        "next.version" -> Inconsistent
      )
    )
    assertEquals(
      transition(Running, next.copy(version = Running.version + 2)),
      Vector(
        "next.version" -> Inconsistent
      )
    )
  }

  test("timestamps are monotone across a transition") {
    assertEquals(
      transition(Running, Running.progress("retrieve", "2026-11-03T16:53:03Z")),
      Vector("next.updatedAt" -> Inconsistent)
    )
    // QUEUED -> RUNNING: the start cannot precede the last update of the queued record.
    val requeued = Running.requeue("2026-11-03T16:53:05Z")
    val early =
      requeued.start("2026-11-03T16:53:06Z").copy(startedAt = Some("2026-11-03T16:53:04Z"))
    assertEquals(transition(requeued, early), Vector("next.startedAt" -> Inconsistent))
    // RUNNING -> terminal: the finish cannot precede the last update of the running record.
    val finished = Running.succeed("2026-11-03T16:53:08Z").copy(
      finishedAt = Some("2026-11-03T16:53:03Z")
    )
    assertEquals(transition(Running, finished), Vector("next.finishedAt" -> Inconsistent))
  }

  test("identity fields and the running attempt's start never change") {
    val next = Running.progress("retrieve", "2026-11-03T16:53:05Z")
    Vector(
      next.copy(jobId = "job-other") -> "next.jobId",
      next.copy(queryId = "qry-other") -> "next.queryId",
      next.copy(principalId = "other-client") -> "next.principalId",
      next.copy(questionHash = ContentHash.ofText("other question")) -> "next.questionHash",
      next.copy(createdAt = "2026-11-03T16:53:00.001Z") -> "next.createdAt",
      next.copy(startedAt = Some("2026-11-03T16:53:02Z")) -> "next.startedAt"
    ).foreach { case (n, path) =>
      assertEquals(transition(Running, n), Vector(path -> Inconsistent), path)
    }
    val finished = Running.succeed("2026-11-03T16:53:08Z")
    assertEquals(
      transition(Running, finished.copy(startedAt = Some("2026-11-03T16:53:02Z"))),
      Vector("next.startedAt" -> Inconsistent)
    )
  }

  test("an invalid current or next record is reported with a prefixed path, not transitioned") {
    val next = Running.progress("retrieve", "2026-11-03T16:53:05Z")
    assertEquals(
      transition(Running.copy(attempt = 0), next),
      Vector("current.attempt" -> InvalidValue)
    )
    assertEquals(
      transition(Running, next.copy(error = Some(JobError))),
      Vector("next.error" -> Inconsistent)
    )
  }

  // ---- IdempotencyRecord ----------------------------------------------------------------------

  test("the record ID is derived from principal, operation and key hash") {
    assertEquals(violations(Idempotency), Vector.empty)
    assertEquals(
      violations(Idempotency.copy(recordId = "idem-" + "0" * 64)),
      Vector("recordId" -> IdMismatch)
    )
    // Same key, another principal: the stored ID no longer matches.
    assertEquals(
      violations(Idempotency.copy(principalId = "other-client")),
      Vector("recordId" -> IdMismatch)
    )
    assertEquals(
      violations(Idempotency.copy(keyHash = ContentHash.ofText("another-key"))),
      Vector("recordId" -> IdMismatch)
    )
    assertEquals(
      violations(Idempotency.copy(principalId = "Demo")),
      Vector("principalId" -> MissingProvenance)
    )
  }

  test("only the key hash is stored: a raw key in keyHash or as an extra field is rejected") {
    val raw = Idempotency.copy(keyHash = RawIdempotencyKey)
    assert(violations(raw).contains("keyHash" -> InvalidValue), violations(raw).toString)
    val json = TestResources.text("/scholarchain/core/wire/idempotency-record-v1.json")
    assert(!json.contains(RawIdempotencyKey), "the frozen record must not contain the raw key")
    val o = ujson.read(json).obj
    o.update("idempotencyKey", ujson.Str(RawIdempotencyKey))
    assert(CoreJson.decode[IdempotencyRecord](ujson.write(o)) match {
      case Left(CodecError.Malformed(_)) => true
      case _ => false
    })
    assertEquals(
      IdempotencyRecordId.of(Principal, IdempotentOperation.PostQuery, KeyHash),
      Right(Idempotency.recordId)
    )
  }

  test("hashes, query and job IDs are checked") {
    assertEquals(
      violations(Idempotency.copy(requestHash = "abc")),
      Vector("requestHash" -> MissingProvenance)
    )
    assertEquals(violations(Idempotency.copy(queryId = "q-1")), Vector("queryId" -> MalformedId))
    assertEquals(violations(Idempotency.copy(jobId = Some("j-1"))), Vector("jobId" -> MalformedId))
  }

  test("SYNC never has a job; a COMPLETED ASYNC record names its job") {
    val sync = Idempotency.copy(mode = QueryExecutionMode.Sync, jobId = None)
    assertEquals(violations(sync), Vector.empty)
    assertEquals(violations(sync.copy(jobId = Some(JobId1))), Vector("jobId" -> Inconsistent))
    assertEquals(violations(Idempotency.copy(jobId = None)), Vector("jobId" -> Inconsistent))
    assertEquals(
      violations(Idempotency.copy(state = IdempotencyState.InProgress, jobId = None)),
      Vector.empty
    )
  }

  test("expiresAt is a UTC instant strictly after createdAt") {
    assertEquals(
      violations(Idempotency.copy(expiresAt = Idempotency.createdAt)),
      Vector("expiresAt" -> Inconsistent)
    )
    assertEquals(
      violations(Idempotency.copy(expiresAt = "2026-11-02T16:53:00Z")),
      Vector("expiresAt" -> Inconsistent)
    )
    assertEquals(
      violations(Idempotency.copy(expiresAt = "1762275180")),
      Vector("expiresAt" -> InvalidValue)
    )
  }

  // ---- QueryJobMessage ------------------------------------------------------------------------

  test("questionHash must be the ContentHash of the question") {
    assertEquals(violations(Message), Vector.empty)
    assertEquals(Message.questionHash, ContentHash.ofText(Message.question))
    assertEquals(
      violations(Message.copy(question = Message.question + " ")),
      Vector("questionHash" -> IdMismatch)
    )
    assertEquals(
      violations(Message.copy(questionHash = ContentHash.ofText("other"))),
      Vector("questionHash" -> IdMismatch)
    )
  }

  test("question is non-blank and bounded by the contract ceiling and the configured bound") {
    def msg(q: String) = Message.copy(question = q, questionHash = ContentHash.ofText(q))
    assertEquals(violations(msg("  ")), Vector("question" -> EmptyField))
    assertEquals(violations(msg("q" * QueryJobMessage.MaxQuestionCodePoints)), Vector.empty)
    assertEquals(
      violations(msg("q" * (QueryJobMessage.MaxQuestionCodePoints + 1))),
      Vector("question" -> BoundExceeded)
    )
    // Code points, not UTF-16 units: 10 supplementary characters are 10 code points.
    val emoji = "😀" * 10
    assertEquals(pc(QueryJobMessage.checkQuestionBound(msg(emoji), 10)), Vector.empty)
    assertEquals(
      pc(QueryJobMessage.checkQuestionBound(msg(emoji), 9)),
      Vector("question" -> BoundExceeded)
    )
  }

  test("other message fields are checked") {
    assertEquals(violations(Message.copy(attempt = 0)), Vector("attempt" -> InvalidValue))
    assertEquals(violations(Message.copy(enqueuedAt = "now")), Vector("enqueuedAt" -> InvalidValue))
    assertEquals(violations(Message.copy(jobId = "job-")), Vector("jobId" -> MalformedId))
    assertEquals(
      violations(Message.copy(principalId = "")),
      Vector("principalId" -> MissingProvenance)
    )
  }

  test("a message belongs to its job") {
    assertEquals(pc(QueryJobMessage.checkAgainst(Message, Queued)), Vector.empty)
    assertEquals(
      pc(QueryJobMessage.checkAgainst(Message, Queued.copy(jobId = "job-other"))),
      Vector("job.jobId" -> IdMismatch)
    )
    assertEquals(
      pc(QueryJobMessage.checkAgainst(
        Message,
        Queued.copy(principalId = "other-client", questionHash = ContentHash.ofText("x"))
      )),
      Vector("job.principalId" -> IdMismatch, "job.questionHash" -> IdMismatch)
    )
  }

  test("stale-attempt rule: an older message is superseded only while the job is RUNNING") {
    import QueryJobMessage.isSuperseded
    val requeued = Running.requeue("2026-11-03T16:53:05Z") // QUEUED, attempt 2
    val running2 = requeued.start("2026-11-03T16:53:06Z") // RUNNING, attempt 2
    assertEquals((requeued.state, requeued.attempt), (QueryJobState.Queued, 2))
    assertEquals((running2.state, running2.attempt), (QueryJobState.Running, 2))
    val old = Message // attempt 1
    val current = Message.copy(attempt = 2)
    val newer = Message.copy(attempt = 3)
    // RUNNING: older is superseded; same or newer is not (it waits, or takes over once stale).
    assert(isSuperseded(old, running2))
    assert(!isSuperseded(current, running2))
    assert(!isSuperseded(newer, running2))
    // QUEUED: never superseded, so an older message still starts the job's current attempt.
    assert(!isSuperseded(old, requeued))
    assert(!isSuperseded(current, requeued))
    // Terminal jobs are skipped for being finished, not as superseded.
    assert(!isSuperseded(old, FailedRetry))
    assert(!isSuperseded(old, running2.succeed("2026-11-03T16:53:07Z")))
  }

  test("decoding rejects unknown enum values and absent optional keys") {
    val job = ujson.read(TestResources.text("/scholarchain/core/wire/query-job-v1.json")).obj
    job.update("state", ujson.Str("CANCELLED"))
    assert(CoreJson.decode[QueryJob](ujson.write(job)).isLeft)
    val job2 = ujson.read(TestResources.text("/scholarchain/core/wire/query-job-v1.json")).obj
    job2.remove("error")
    assert(CoreJson.decode[QueryJob](ujson.write(job2)).isLeft)
    val rec =
      ujson.read(TestResources.text("/scholarchain/core/wire/idempotency-record-v1.json")).obj
    rec.update("operation", ujson.Str("POST /v1/jobs"))
    assert(CoreJson.decode[IdempotencyRecord](ujson.write(rec)).isLeft)
  }
}
