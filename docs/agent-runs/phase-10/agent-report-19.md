# Phase 10 agent report 19: service-engineer (R2 carrier invariant, repair-12)

Archived verbatim by the orchestrator.

Preface from the agent: R2 is fixed. Every claim of a job attempt (QUEUED -> RUNNING) now happens only after that attempt's carrier is in the queue, whenever the message being handled is older than the attempt. This covers three paths: the stored-answer completion in `handle`, which is R2; the pre-existing non-last-delivery variant; and a third path I found with the same root, the last-delivery and drain `settle`.

`sbt --client check` passed: EXIT=0, 2049 passed (services went from 190 to 194), 0 failed, 5 ignored. `services/test` then passed 3 more times in a row at 194/194. All 4 new tests fail on the pre-repair source, and all 4 mutants are killed. I edited only `modules/services/**` and committed nothing.

```text
STATUS: COMPLETE
OWNER: service-engineer
WORK ORDER: Phase 10 repair-12, R2 from review-report-05 (carrier invariant on the stored-answer completion path, plus the pre-existing non-last-delivery variant), the doc fixes, the test-1145 comment, and the 1199 retrier question. Fresh context, modules/services/** only, no commit.

FILES CREATED: none

FILES MODIFIED:
1. /home/daniel/Projects/ScholarChain/modules/services/src/main/scala/scholarchain/services/worker/QueryWorker.scala
   - New private `carry(m, job): Either[StorageError, Unit]`.
     - If the job is QUEUED and `m.attempt < job.attempt`, it enqueues `carrierOf(m, job)`.
     - Otherwise it returns Right(()) and enqueues nothing: either `m` is itself of the attempt it would claim, or the job is not QUEUED.
   - `handle`, QUEUED branch:
     - `carry` runs first.
     - Left -> Unacked CARRIER_ENQUEUE_FAILED. The job stays QUEUED and unclaimed, the same outcome as the existing carrier-failure path.
     - Right -> `storedFirst(...)(start(...))` when attempt > 1, else `start(...)`.
     - Before, storedFirst ran before the enqueue and could claim with no carrier. The order of the start path is unchanged: carrier, then claim.
   - `settle` takes the message `m`:
     - New branch: `else if (carry(m, job).isLeft) Settled.Busy("CARRIER_ENQUEUE_FAILED")`, placed before the stored read and the terminalNow claim.
     - Callers pass `r.message` (lastDelivery) and `m` (deadLetter).
     - This is the "other path": a last delivery settling a QUEUED job at a newer attempt claimed it with no carrier. If that claim landed but its result was lost, the redriven message was acked SUPERSEDED by the drain, and the job was orphaned.
   - runWave, Claim, lastDelivery's own/superseded order, takeOver and the drain's top-level cases are unchanged.
   - Docs corrected:
     - class doc: the QUEUED bullet; the carrier invariant at ~205-207, now stated as two conditions: (a) carrier before every claim; (b) acknowledgement only once the job is finished or past the message's attempt, or after a fresh copy was enqueued. It now names the dead-letter queue too.
     - the stored-answer paragraph;
     - the superseded sentence at ~229-234 (which is now true), plus a note on settle claims;
     - the docs of storedFirst and settle.
2. /home/daniel/Projects/ScholarChain/modules/services/src/test/scala/scholarchain/services/worker/QueryWorkerSuite.scala
   - Test 1145 comment fixed: on the pre-repair code, Y's SUCCEEDED write loses its condition -> TERMINAL_WRITE_FAILED, not JOB_CHANGED.
   - SiblingRace counts send attempts (`sends`). Test 1199 now asserts `!StorageError.Timeout(..).retryable` and `race.sends == 1`, so the retrier dependency is explicit.
   - New helpers `storeAnswer` and `loseClaimResponse`: the claim write lands, then the store returns Left(Transient), once.
   - 4 new tests (below).

COMMANDS RUN (one sbt server at a time, all via `sbt --client`):
- `sbt --client "services/testOnly ...QueryWorkerSuite"`, first attempt, wrapped in `timeout 900 ... | tail`:
  - The suite finished, but the server hung in munit's RichLogger.flush, waiting on NetworkTerminal.isColorEnabled from the client (seen with jstack).
  - I killed the client, ran `sbt --client shutdown`, and confirmed 0 JVMs.
  - Every later run redirects output to a file with no `timeout` wrapper. None hung.
- `sbt --client "services/testOnly ...QueryWorkerSuite"`: exit=0, `Passed: Total 48, Failed 0` (44 before).
- Mutation check: `python3 -I <scratchpad>/r12/tools/mutate.py`. It applies each variant, runs QueryWorkerSuite, and restores the file; it printed "restored sha ok: True".
- `sbt --client "services/scalafmtAll; services/Test/scalafmtAll"`: Reformatted 1 Scala source.
- `sbt --client check`: EXIT=0. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/be43b2bc-ca98-439e-83e8-a11a2d0d68e3/scratchpad/r12/check12.log
- `sbt --client services/test` 3 times. Logs: svc12-1.log to svc12-3.log in the same r12 directory.
- `sbt --client shutdown` printed "[info] disconnected". Then `ps -eo comm | grep -cx java` printed 0, and `ps -eo pid,comm | grep -E 'java|sbt'` printed "none".

TEST RESULTS (sbt --client check, exact observed lines):
  [info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
  [info] checkBuildPolicy: OK (13 projects; policy self-test, module graph, services test-fixture edges (no test artifacts on services Compile/Runtime/assembly), Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
  [info] Passed: Total 363, Failed 0, Errors 0, Passed 363
  [info] Passed: Total 363, Failed 0, Errors 0, Passed 363
  [info] Passed: Total 130, Failed 0, Errors 0, Passed 130
  [info] Passed: Total 381, Failed 0, Errors 0, Passed 381, Ignored 2
  [info] Passed: Total 260, Failed 0, Errors 0, Passed 260, Ignored 3
  [info] Passed: Total 194, Failed 0, Errors 0, Passed 194
  [info] Passed: Total 101, Failed 0, Errors 0, Passed 101
  [info] Passed: Total 135, Failed 0, Errors 0, Passed 135
  [info] Passed: Total 119, Failed 0, Errors 0, Passed 119
  [info] Passed: Total 3, Failed 0, Errors 0, Passed 3
  [info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
  [success] elapsed time: 459 s (0:07:39.0)
  EXIT=0
- Totals: 2049 passed, 0 failed, 5 ignored (the opt-in AWS suites).
- `.last-test-run` is 2026-11-06 00:42:31, and no file under modules/services/src is newer.

Repeated services runs:
  run 1: [info] Passed: Total 194, Failed 0, Errors 0, Passed 194 / [success] elapsed time: 21 s / sbt-exit=0
  run 2: [info] Passed: Total 194, Failed 0, Errors 0, Passed 194 / [success] elapsed time: 21 s / sbt-exit=0
  run 3: [info] Passed: Total 194, Failed 0, Errors 0, Passed 194 / [success] elapsed time: 21 s / sbt-exit=0

VALIDATION RESULTS (QueryWorkerSuite, 48 tests):
- Pre-repair QueryWorker.scala restored whole, with the new tests: Failed 4 of 48, all 4 new tests (T1-T4).
  - T1-T3 each fail at their carrier assertion, after the earlier assertions passed. Those earlier assertions are the outcome, plus RUNNING at attempt 2 with the claim landed. So the orphan is reproduced on the old code: RUNNING with no carrier.
  - T4 fails at its first assertion: the old code completed the job without a carrier.
- MA, carrier not enqueued before storedFirst (the old ordering in handle): KILLED by T1, T2 and T4 (Failed 3).
- MB, settle without `carry`: KILLED by T3 (Failed 1).
- MC, handle ignores a failed carrier enqueue and claims anyway: KILLED by T4 (Failed 1).
- The file was restored after each mutant (sha matched).

ROUTE TABLE AND STATUS MAPPING: unchanged; no route, wire, health or auth change.
TIMEOUT POLICY: unchanged; bounds, deadlines and startBy are as in agent-report-17.
AUTHENTICATION METHOD: unchanged (bearer API keys).

PER-FINDING TABLE (finding -> change -> test -> status):

R2, minor: storedFirst claims QUEUED(N) before the carrier; a lost claim result plus the superseded skip orphans the job
- Change: `carry` before `storedFirst` in handle. If the carrier enqueue fails: CARRIER_ENQUEUE_FAILED, the job stays QUEUED.
- Test T1: "a last delivery of an older attempt completing a QUEUED job from its stored answer enqueues the carrier first: a claim whose response is lost never orphans the job".
  - Setup: QUEUED(2), no carrier, a stored answer, receive 3 of 3 of the attempt-1 message. The claim lands, then the store returns Left.
  - Asserted:
    - the outcome is SUPERSEDED, and the job is RUNNING at attempt 2;
    - the queue holds exactly [attempt 2], the carrier;
    - a poll while the attempt is live gives RUNNING_ELSEWHERE;
    - after redeliver, the stale takeover gives SUCCEEDED at attempt 2;
    - engine.calls == 0, and both queues are empty.
- Status: DONE.

R2, pre-existing variant: a non-last delivery claims via storedFirst, the SUCCEEDED write fails, and the redelivered old message is acked SUPERSEDED
- Change: the same fix in handle.
- Test T2: "a delivery of an older attempt that claims a QUEUED job for its stored answer and then fails its SUCCEEDED write leaves the carrier: the job still reaches SUCCEEDED".
  - The first poll gives TERMINAL_WRITE_FAILED, the job is RUNNING at attempt 2, and the messages are [1, 2].
  - After redeliver, one wave gives {Succeeded, plus SUPERSEDED or ALREADY_FINISHED}. The second outcome depends on the in-wave order, and both are acked. No timing assertion.
  - The job ends SUCCEEDED at attempt 2, engine.calls == 0, and the queue is empty.
- Status: DONE.

Other path found: a lastDelivery or drain settle claims a QUEUED attempt newer than its message with no carrier
- Change: `carry` inside settle's loop. If the enqueue fails: Busy CARRIER_ENQUEUE_FAILED, and the job stays QUEUED.
- Test T3: "a last-delivery settle that claims a QUEUED attempt newer than its message enqueues that attempt's carrier first: ...".
  - The handler's job read fails, so it never claims. The settle's claim lands, then the store returns Left.
  - Asserted:
    - outcome TERMINAL_WRITE_FAILED, job RUNNING at attempt 2, messages [1, 2];
    - after redeliver: SUCCEEDED, and the drain gives ALREADY_FINISHED;
    - both queues empty, engine.calls == 0.
- Status: DONE.

Carrier failure on the stored-answer path behaves like CARRIER_ENQUEUE_FAILED
- Test T4: "a stored-answer completion of a QUEUED job whose carrier cannot be enqueued claims nothing: the job stays QUEUED and the message restarts it".
  - Asserted: CARRIER_ENQUEUE_FAILED; the job is unchanged; no job write; 0 stored reads.
  - After redeliver: SUCCEEDED. The carrier it enqueued first is then ALREADY_FINISHED.
- Status: DONE.

Docs at ~205-207 and ~222-224 -> rewritten as above, and true for every claim path in QueryWorker -> DONE.

Test 1145 comment (~1168-1169) -> "TERMINAL_WRITE_FAILED" -> DONE.

Test 1199 retrier concern -> confirmed it does not depend on the retry policy, and made that explicit
- The job queue in SiblingRace uses `w.jobs.retrier`, which is `RetryPolicy.noRetry` (maxAttempts 1, ServiceFixtures JobStores).
- More importantly, `StorageError.Timeout` has `retryable = false` (storage StorageError.scala:51), and `Retrier.run` retries only retryable errors. So it is not retried under any policy.
- The test now asserts both the non-retryability and `sends == 1`.
- Status: DONE.

ASSUMPTIONS:
- Attempts never decrease and a carrier is only ever created for the job's current attempt, so `m.attempt > job.attempt` does not occur. `carry` treats `>=` as "the message is of the attempt".
- In T3 the first QueryJob read of the poll is the handler's pre-claim read. Receive does not touch DynamoDB.

RISKS:
- Behaviour change: on a QUEUED job past attempt 1, an older message now enqueues the carrier before the stored-answer check.
  - When the job then completes from the stored answer, the carrier is delivered once more and acked ALREADY_FINISHED: one extra SQS message per such recovery.
  - A failed carrier enqueue now delays the stored-answer completion until redelivery, as T4 shows.
- Behaviour change: a last-delivery settle of a QUEUED job at a newer attempt now enqueues a carrier first. If that fails, the message is left Busy for the dead-letter drain, which enqueues a carrier.
- Reported, not fixed (outside the worker, pre-existing):
  - QueryService.failUnqueued (QueryService.scala ~325-341) claims QUEUED(1) -> RUNNING -> FAILED for an unkeyed ASYNC job whose enqueue failed. If the RUNNING write lands and the FAILED write fails, the job stays RUNNING (its doc says "stays QUEUED"), possibly with no message.
  - It is unobservable: the job ID was never returned to any client, and the job expires by TTL. I left it unchanged to keep this pass narrow.
- The sbt client hang seen once (server blocked on the client's terminal colour query when the client ran under `timeout ... | tail`) was not a test failure. Running the client with output redirected to a file avoided it.
- No AWS behaviour was verified; sbt check is offline.

MANUAL ACTION REQUIRED: none. At the gate, note the failUnqueued doc/behaviour residual above.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: API tests, sbt check, code review (focused code-reviewer re-review of R2), then human ratification of Phase 10.
```
