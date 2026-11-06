package scholarchain.core

import scholarchain.core.ids.*
import scholarchain.core.model.*

/** Valid runtime job records built from synthetic values only (dummy principal, dummy key). */
object JobFixtures {
  import Fixtures.{right, PlanQuestion, QueryId1}

  val Principal = "demo-client"
  val JobId1 = "job-00000000-0000-4000-8000-000000000001"
  val QuestionHash: String = ContentHash.ofText(PlanQuestion)

  /** A dummy Idempotency-Key; only its hash appears in any record. */
  val RawIdempotencyKey = "example-idempotency-key-0001"
  val KeyHash: String = ContentHash.ofText(RawIdempotencyKey)
  val RequestBody: String = "{\"question\":\"" + PlanQuestion + "\",\"mode\":\"ASYNC\"}"

  val CreatedAt = "2026-11-03T16:53:00Z"

  /** QUEUED at creation. */
  val Queued: QueryJob = QueryJob.queued(JobId1, QueryId1, Principal, QuestionHash, CreatedAt)

  /** RUNNING after two replacements: started, then the resolve stage finished. */
  val Running: QueryJob =
    Queued.start("2026-11-03T16:53:01.250Z").progress("resolve", "2026-11-03T16:53:04Z")

  val JobError: QueryJobError =
    QueryJobError("DEPENDENCY_FAILED", "The answer store did not accept the write.", true)

  /** FAILED on the second attempt. */
  val FailedRetry: QueryJob = Running
    .requeue("2026-11-03T16:53:05Z")
    .start("2026-11-03T16:53:06Z")
    .progress("synthesize", "2026-11-03T16:53:09.5Z")
    .fail(JobError, "2026-11-03T16:53:10Z")

  val Idempotency: IdempotencyRecord = IdempotencyRecord(
    schemaVersion = IdempotencyRecord.SchemaVersion,
    recordId = right(IdempotencyRecordId.of(Principal, IdempotentOperation.PostQuery, KeyHash)),
    principalId = Principal,
    operation = IdempotentOperation.PostQuery,
    keyHash = KeyHash,
    requestHash = ContentHash.ofText(RequestBody),
    mode = QueryExecutionMode.Async,
    state = IdempotencyState.Completed,
    queryId = QueryId1,
    jobId = Some(JobId1),
    createdAt = CreatedAt,
    expiresAt = "2026-11-04T16:53:00Z"
  )

  val Message: QueryJobMessage = QueryJobMessage(
    schemaVersion = QueryJobMessage.SchemaVersion,
    jobId = JobId1,
    queryId = QueryId1,
    principalId = Principal,
    question = PlanQuestion,
    questionHash = QuestionHash,
    enqueuedAt = "2026-11-03T16:53:00.500Z",
    attempt = 1
  )
}
