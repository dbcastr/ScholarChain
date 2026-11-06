# Phase 10 agent report 09: storage-engineer (review repair, repair-07 storage part)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: storage-engineer
WORK ORDER: Phase 10 repair-07, storage part. (1) Adopt agent-report-08's core changes: fixtures, the audit suite, and QueryAudit writes refused through `QueryAuditRecord.checkForWrite`. (2) Finding 6: `QueryJobQueue.receive` must not drop the valid messages of a receive when dead-lettering a malformed one fails. (3) Support for finding 1: a bounded drain of the job dead-letter queue (DLQ). I edited only modules/storage/**.

All three items are done and tested. Storage passes: 364 tests, up from 350. Full `sbt check` fails only at rag main compilation, as expected (rag-engineer is next). Services was not reached.

FILES CREATED: none

FILES MODIFIED (all under /home/daniel/Projects/ScholarChain/modules/storage/src/):
- main/scala/scholarchain/storage/dynamodb/QueryAudit.scala
  - `put` refuses with `QueryAuditRecord.checkForWrite` before any request.
  - `putChecked` refuses with `checkForWrite ++ checkAgainst`.
  - The doc now says: producers write query-audit-v2 with a principal; v1 is read-only and never written; `get` does not filter by principal (the caller uses `isRecordedFor`).
- main/scala/scholarchain/storage/queue/QueryJobQueue.scala (untracked from repair-04)
  - receive no longer fails on a malformed message (finding 6).
  - New `DeadLetteredQueryJob`, `receiveDeadLetters` and `ackDeadLetter`, and a new reject target `query-job-dead-letter-queue`.
  - The class doc is rewritten.
- test/scala/scholarchain/storage/ServicesStorageFixtures.scala (untracked)
  - `ServiceInstanceConfig(..., 2000, 5000)`: readinessCacheMs is 5000, at least the probe timeout of 2000.
  - `ServicesHttpConfig("0.0.0.0", 65536, 60, 120)`: drainSeconds is 60, so 60000 > maxTimeoutMs 45000.
- test/scala/scholarchain/storage/dynamodb/QueryAuditRepositorySuite.scala
  - The fixture has `principalId = Some("demo-client")` and `schemaVersions` uses `QueryAuditRecord.SchemaVersion`.
  - 4 new tests.
- test/scala/scholarchain/storage/queue/QueryJobQueueSuite.scala (untracked): the old permanent-failure assertion is replaced, plus 9 new tests.
- test/scala/scholarchain/storage/aws/ServiceAdaptersSuite.scala (untracked): 1 new SQS request-shape test.

COMMANDS RUN (one sbt server through `sbt --client`; the format hook started it):
- `sbt --client "storage/Test/compile"`: [success], EXIT=0.
- `sbt --client "storage/test"`: "Passed: Total 364, Failed 0, Errors 0, Passed 364, Ignored 2", EXIT=0.
- Mutation check: `python3 -I <scratchpad>/mutate.py`. It applied one mutant at a time, ran `storage/testOnly` on the matching suites, then restored the file. All 8 mutants were killed:
  - [0] the old finding-6 behavior (a permanent DLQ copy failure returns Left): 1 failure, the "finding 6" test.
  - [1] the drain re-dead-letters malformed bodies: 3 failures.
  - [2] the drain applies the deployed question bound: 1.
  - [3] ackDeadLetter deletes on the job queue: 4.
  - [4] the drain receives from the job queue: 6.
  - [5] a malformed DLQ body is not deleted: 3.
  - [6] the failure reject code is not recorded: 4.
  - [7] QueryAudit.put uses the plain validator, so v1 is writable: 1.
  - Mutants 1 and 6 first failed to compile (fatal unused-symbol warnings), so they tested nothing. I rewrote them to keep the symbol referenced and reran them; the counts above are from that rerun.
  - `sha256sum -c` printed OK for QueryJobQueue.scala and QueryAudit.scala afterwards, and no .orig-mut file remains.
- `sbt --client "storage/scalafmtAll; storage/Test/scalafmtAll; storage/scalafmtCheckAll; storage/Test/scalafmtCheck; scalafmtSbtCheck"`: "Reformatted 2 Scala sources", [success], EXIT=0.
- `sbt --client "storage/Test/compile; storage/test"` after formatting: "Passed: Total 364, Failed 0, Errors 0, Passed 364, Ignored 2", EXIT=0.
- `sbt --client check`, run once: EXIT=1. Exact tail:
  [info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
  [info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain)...
  [info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain)...
  [error] -- [E007] Type Mismatch Error: .../modules/rag/src/main/scala/scholarchain/rag/workflow/CollaborationWorkflow.scala:663:6
  ... (E007 at lines 665-697 of the same file)
  [error]     |      Found:    String
  [error]     |      Required: Vector[scholarchain.core.model.StageIssue]
  [error] 18 errors found
  [error] (rag / Compile / compileIncremental) Compilation failed
  [error] elapsed time: 4 s
  - Every error in the 134-line log is in rag CollaborationWorkflow.scala. There is no storage error.
  - Services was never compiled, because it depends on rag. I cannot say whether services compiles or passes.
- `sbt --client shutdown` printed "[info] disconnected"; pgrep then printed "no sbt JVM running".
- One shell heredoc (a python edit of QueryJobQueueSuite.scala) was blocked by guard-dangerous.sh ("Destructive graph or database statement denied"). It was probably a pattern match on test text; the content was Scala test source with no database statement. I did not retry any shell variant and made that edit with the Edit tool.

TEST RESULTS:
- storage: 364 passed, 0 failed, 2 ignored (the opt-in AWS suites). +14 new tests: 4 audit, 9 queue, 1 adapter.
- New audit tests:
  - The principal survives a round trip: get returns `principalId = Some("demo-client")`, the item has auditSchemaVersion "query-audit-v2", and the payload contains "principalId":"demo-client". The same query under another principal is CONFLICT, with nothing overwritten.
  - A v2 record with principalId None, "" or "Not A Principal" is INVALID `principalId=MISSING_PROVENANCE` through both put and putChecked. A null principal is INVALID. No request is sent (callCount 0).
  - A valid v1 record (the core validator returns no violations) is refused with `schemaVersion=UNSUPPORTED_SCHEMA_VERSION` by put and putChecked. A v1 record with a principal is also refused. No request is sent.
  - A stored v1 item reads back unchanged (principalId None). `isRecordedFor` is false for it, and a v2 put for the same query is CONFLICT.
- rag and services: not compiled. contractTests: not run. `.claude/.last-test-run` was not touched.

VALIDATION RESULTS:
- Storage scalafmt checks pass.
- Not confirmed: checkBuildPolicy. It runs before Test/compile in the alias but printed no "checkBuildPolicy: OK" line before the rag failure, so whether it passed is unknown. domain-engineer saw the same.
- No AWS integration profile was run (not approved; no infrastructure exists).

IDEMPOTENCY AND BOUNDS EVIDENCE:
- Query audit:
  - Writes still go through ImmutableWrites put-if-absent with content comparison, so audit records are never overwritten.
  - Only v2 records with a well-formed principal can be stored.
  - The principal is inside the hashed payload, so a replay for another principal is CONFLICT, not Unchanged.
- Finding 6 design: a receive now fails only when the ReceiveMessage call fails. For each malformed message:
  - It tries the DLQ copy, then the delete. If either fails (after the Retrier), the message stays for SQS redelivery and redrive.
  - It writes exactly one reject record: MALFORMED_MESSAGE, plus TRANSIENT_FAILURE for a retryable error or SERVICE_REJECTED for a permanent one. The detail carries only the error code, never the message text, which could name a queue URL.
  - Valid messages are always returned.
  - Repeats are bounded: SQS redrives the message itself after jobMaxReceiveCount receives, so it gets at most jobMaxReceiveCount reject records (tested with 3).
  - I kept the receive signature so the worker keeps compiling. A permanent fault is visible through the reject sink's codes rather than a Left.
- DLQ drain:
  - Bounds come from the existing servicesRuntime.query keys: maxMessages 1..jobReceiveBatchSize, waitTimeSeconds 0..jobReceiveWaitTimeSeconds, visibility jobVisibilityTimeoutSeconds. Out-of-range values are refused before any request (tested).
  - It never sends a message (tested by send counts, in the fake and on the SQS stub).
  - A malformed dead-letter body is recorded under target query-job-dead-letter-queue (job ID or body-sha256 key, plus the content hash) and deleted from the DLQ. If that delete fails, it is recorded with the extra code and left for a later drain.
  - Delivery is at least once: an unacked dead letter comes back after the visibility timeout with a new handle, and a stale handle deletes nothing (tested).
  - ackDeadLetter deletes only on the DLQ URL. A job-queue receipt is refused (INVALID_REQUEST, tested).
  - Dead letters are decoded against the core contract only, not the deployed question bound. A dead letter is failed, never run, so a job whose message was copied to the DLQ for exceeding the bound is still identified and can be marked FAILED (tested).

PUBLIC SIGNATURES FOR SERVICE-ENGINEER (package scholarchain.storage.queue; the existing ones are unchanged):
final case class DeadLetteredQueryJob(message: QueryJobMessage, messageId: String, receiptHandle: String, receiveCount: Int)   // receiveCount is informational only
QueryJobQueue#receiveDeadLetters(maxMessages: Int, waitTimeSeconds: Int): Either[StorageError, Vector[DeadLetteredQueryJob]]
QueryJobQueue#ackDeadLetter(job: DeadLetteredQueryJob): Either[StorageError, Unit]
QueryJobQueue#DeadLetterTarget: String = "query-job-dead-letter-queue"
QueryJobQueue#receive(maxMessages: Int, waitTimeSeconds: Int): Either[StorageError, Vector[ReceivedQueryJob]]   // same signature; Left now only when ReceiveMessage fails
QueryAuditRepository#put / putChecked   // same signatures; v1 or principal-less records are StorageError.Invalid
Intended worker use: receiveDeadLetters, then for each dead letter read the job from the ledger. If the job is not terminal, transition it to FAILED with a ledger CAS; a lost race means re-read. Then ackDeadLetter. A dead letter of a job that is already terminal is only acked.

ASSUMPTIONS:
- The fixture's drainSeconds changed from 20 to 60, and services tests reuse ServicesStorageFixtures. Any services test that assumed 20 is service-engineer's to update.
- Reusing jobVisibilityTimeoutSeconds for dead-letter receives is acceptable. Handling a dead letter is one ledger read and write, well inside it.

RISKS:
- Draining deletes malformed bodies that the worker's receive copied to the DLQ. After the drain, only the content hash and job ID survive (in the reject records). If the bodies must be kept for forensics, a separate quarantine queue is an infra decision.
- A job whose dead letter is unreadable cannot be identified by the drain. Its reject record carries the job ID when one is readable, but the job stays QUEUED/RUNNING until jobTtlSeconds. A ledger sweep would be service-engineer's design.
- If the drain is down for longer than the DLQ retention, dead letters expire unprocessed. The SQS retention clock for standard queues starts at the original enqueue time, and verify() already requires DLQ retention > queue retention.
- Not verified against AWS documentation (I have no docs tool): whether ApproximateReceiveCount carries over on redrive. No decision depends on it.

MANUAL ACTION REQUIRED: None for the human now. Infra/IAM implication for infra-engineer (Phase 12): the worker task role needs sqs:ReceiveMessage and sqs:DeleteMessage on the job DLQ (DeleteMessageBatch is authorized by sqs:DeleteMessage), in addition to sqs:SendMessage there (malformed copies) and GetQueueAttributes (verify). The query-api role does not need DLQ receive or delete. The DLQ must have no redrive policy of its own.

BLOCKED-ON OWNER: none

BLOCKED-ON EVIDENCE: none. Next in repair-07: rag-engineer (CollaborationWorkflow.scala:663-697 still fails against the new core), then service-engineer (DLQ consumer for finding 1, explain scoping, and checking services tests against the fixture's drainSeconds 60 and readinessCacheMs 5000).

NEXT GATE: contract tests and bounded load test, code review. Specifically: rag-engineer, then service-engineer, then `sbt check` green with markTestRun observed, then code-reviewer re-review and human ratification. The storage bounded load test is still deferred to the cloud phases.
```
