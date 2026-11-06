# Phase 10 agent report 18: service-engineer (R1 own-attempt fix, repair-11)

Archived verbatim by the orchestrator.

Preface from the agent: R1 is fixed. A last delivery's settle now treats the RUNNING attempt as its own only if this delivery's own QUEUED -> RUNNING write claimed that very attempt. A delivery that never claimed is settled like any other message, so a sibling's live attempt is never failed.
- `sbt --client check` passed: EXIT=0, 2045 passed (2042 before; services went from 187 to 190), 0 failed, 5 ignored.
- `services/test` then passed 3 more times in a row at 190/190.
- 4 of 5 mutants are killed, including the reason-only `interrupt` from before. One mutant survives (M5, below).
- I edited only `modules/services/**`. Nothing is committed.

```text
STATUS: COMPLETE
OWNER: service-engineer
WORK ORDER: Phase 10 repair-11, R1 from review-report-04 (own-attempt race), plus the optional startBy-wrapper test. Fresh context, modules/services/** only, no commit.

FILES CREATED: none

FILES MODIFIED:
1. /home/daniel/Projects/ScholarChain/modules/services/src/main/scala/scholarchain/services/worker/QueryWorker.scala
   - New `QueryWorker.Claim` (941): an AtomicInteger holding the attempt this delivery claimed (0 means none). `owns(job)` = job RUNNING and job.attempt equals that attempt.
   - runWave makes one Claim per delivery (368) and passes it to handle and to lastDelivery. runWave's structure is otherwise unchanged.
   - The claim is recorded only after a successful QUEUED -> RUNNING write:
     - in `start` (812), which covers a plain start, a start after a carrier enqueue, and a start after a takeover;
     - in storedFirst's QUEUED -> RUNNING -> SUCCEEDED (649), through a `claimed` callback on succeedNow and terminalNow (default does nothing).
     - The takeover's RUNNING -> QUEUED write is deliberately not a claim: after it the job is QUEUED and another message could claim it.
   - lastDelivery (743): `own(job) = OwnAttemptReasons.contains(reason) && claim.owns(job)`.
   - settle now takes `own: QueryJob => Boolean` instead of `interrupt: Boolean`, so it is checked again on every re-read. The drain passes `_ => false`.
   - New case at 749: `!own(job) && QueryJobMessage.isSuperseded(r.message, job)` acknowledges the message as Skipped SUPERSEDED.
   - The public `handle(r, deadline)` is kept; it uses a fresh Claim.
   - Docs updated: the class doc, settle, lastDelivery, OwnAttemptReasons (why the reason alone is not enough) and Claim.
2. /home/daniel/Projects/ScholarChain/modules/services/src/test/scala/scholarchain/services/ServiceFixtures.scala
   - SlowDynamo gets an `aroundGet` read hook (default: just reads).
3. /home/daniel/Projects/ScholarChain/modules/services/src/test/scala/scholarchain/services/worker/QueryWorkerSuite.scala
   - New helpers: SiblingSettings, the OnSend queue wrapper, the SiblingRace latch harness, requeuedOnce and carrier.
   - 3 new tests (1145, 1199, 1230).

COMMANDS RUN (one sbt server, started by the first `sbt --client` call; nothing else used sbt):
- `services/Test/compile`: success.
- `services/testOnly ...QueryWorkerSuite`:
  - First run: 2 failures in my first test design. Y was released only at X's deadline, so its workflow budget (time left - reserve) was 0 by construction and it requeued.
  - I redesigned so that Y claims at the start of the wave. Then: Passed 43, and later 44 with the third test.
- Mutation check: `python3 -I <scratchpad>/mut11/mutate.py`, then rerun for M2 and M4. Each mutant is applied, the suite is run, and the file is restored; "restored sha ok: True" both times.
- `services/scalafmtAll; services/Test/scalafmtAll`: reformatted 1 file each. My scripted edits had bypassed the format hook.
- `sbt --client check`: EXIT=0. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/be43b2bc-ca98-439e-83e8-a11a2d0d68e3/scratchpad/check11.log
- `sbt --client services/test` 3 times. Logs: svc11-1.log to svc11-3.log in the same scratchpad.
- `sbt --client shutdown` printed "[info] disconnected". Then `ps -eo comm | grep -cx java` printed 0, and pgrep matched no sbt process (only its own shell line).

TEST RESULTS (sbt --client check, exact observed lines):
  EXIT=0
  [info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
  [info] checkBuildPolicy: OK (13 projects; policy self-test, module graph, services test-fixture edges (no test artifacts on services Compile/Runtime/assembly), Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
  [info] Passed: Total 363, Failed 0, Errors 0, Passed 363
  [info] Passed: Total 363, Failed 0, Errors 0, Passed 363
  [info] Passed: Total 130, Failed 0, Errors 0, Passed 130
  [info] Passed: Total 381, Failed 0, Errors 0, Passed 381, Ignored 2
  [info] Passed: Total 260, Failed 0, Errors 0, Passed 260, Ignored 3
  [info] Passed: Total 190, Failed 0, Errors 0, Passed 190
  [info] Passed: Total 101, Failed 0, Errors 0, Passed 101
  [info] Passed: Total 119, Failed 0, Errors 0, Passed 119
  [info] Passed: Total 135, Failed 0, Errors 0, Passed 135
  [info] Passed: Total 3, Failed 0, Errors 0, Passed 3
  [info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
  [success] elapsed time: 398 s (0:06:38.0)
- Totals: 2045 passed, 0 failed, 5 ignored (the opt-in AWS suites). QueryWorkerSuite went from 41 to 44 tests.

Repeated services runs:
  run 1: sbt-exit=0 [info] Passed: Total 190, Failed 0, Errors 0, Passed 190 [success] elapsed time: 21 s
  run 2: sbt-exit=0 [info] Passed: Total 190, Failed 0, Errors 0, Passed 190 [success] elapsed time: 21 s
  run 3: sbt-exit=0 [info] Passed: Total 190, Failed 0, Errors 0, Passed 190 [success] elapsed time: 21 s
- .last-test-run is 23:38:58, and no file under modules/services/src is newer.

VALIDATION RESULTS (mutation check, against QueryWorkerSuite):
- M1, `own` decided by the reason only (the code before this repair): KILLED. Both sibling tests fail (1145, 1199).
- M2, no `claim.record` in start: KILLED. 3 tests fail:
  - the existing "a last delivery that overruns its whole-job bound ... FAILED (TIMEOUT)" (425);
  - the new claimed-then-overran test (1230);
  - "after stop, a later wave's hand-off shares the deadline ...".
  This confirms that a delivery that claimed and then overran is still settled as its own.
- M3, no superseded skip: KILLED (1199).
- M4, the superseded check placed before `own`: KILLED (1230). It survived the first round, so I added test 1230 and reran it.
- M5, `owns` ignoring the attempt: SURVIVES. It is defensive: it matters only if the job is taken over by another attempt in the middle of this delivery's handling. That needs the attempt to be stale (older than maxTimeoutMs) inside one wave, and no test builds that.

ROUTE TABLE AND STATUS MAPPING: unchanged; no route, wire, health or auth change.
TIMEOUT POLICY: unchanged; bounds, deadlines and startBy are as in agent-report-17.
AUTHENTICATION METHOD: unchanged (bearer API keys).

PER-FINDING TABLE (finding -> change -> test -> status):

R1, minor: a last delivery that never claimed was settled with interrupt=true and could fail a sibling's live attempt
- Change: per-delivery Claim, recorded only after the delivery's own successful QUEUED -> RUNNING write. lastDelivery's `own` requires both an own reason and claim.owns(job), and settle checks `own` again on every re-read.
- Tests, latched with no wall-clock assertion. The X/Y identity comes from content and the only carrier sender, never from thread names.
  - 1145 (same attempt, so the claim is the only defence):
    - Setup: the job is QUEUED at attempt 2. X is its carrier (attempt 2, receive 3 of 3, the last delivery). Y is a late duplicate of the attempt-1 message, so Y enqueues a carrier and is identified as the sender.
    - Y claims after both pre-claim reads. X's claim write hangs until X is interrupted at its own job deadline, so X ends JOB_TIME_LIMIT without claiming.
    - X's settle read waits for Y's claim, and Y's SUCCEEDED write waits for that read.
    - Asserted: outcomes [Unacked RUNNING_ELSEWHERE, Succeeded]; no FAILED write attempted; job SUCCEEDED at attempt 2; engine.calls == 1.
    - X's message is left for SQS. It is redriven on its 4th receive, and the drain acknowledges it as ALREADY_FINISHED. Both queues end empty.
  - 1199 (older attempt next to its carrier):
    - X is the attempt-1 last delivery. Its carrier enqueue hangs past its job deadline, so X never claims. Y, the carrier, claims and runs.
    - Asserted: outcomes [Skipped SUPERSEDED, Succeeded]; no FAILED write; SUCCEEDED at attempt 2; queues empty.
  - Confirmation that a claimed delivery is still its own:
    - The existing test 425 (same attempt) and the new test 1230 (attempt-1 message that claimed attempt 2) both give FAILED TIMEOUT.
    - M2 shows both depend on the claim.
- Status: DONE.

R1 superseded skip -> applied, with `own` checked first
- Change: lastDelivery acknowledges a message as SUPERSEDED when the job is RUNNING at a newer attempt that this delivery did not claim.
- Why this fits the carrier design: every RUNNING attempt keeps a message of its own attempt in the queue until it finishes. handle() and deadLetter() already acknowledge superseded messages for the same reason, so acknowledging here cannot orphan the job.
- Why `own` comes first: a delivery that claimed through an older message (it enqueued a carrier, then started) and then overran keeps the earlier behaviour, settled at once as FAILED TIMEOUT. It is not skipped and left to a stale takeover.
- Tests: 1199 and 1230.
- Status: DONE.

Optional: a test that fails if the startBy wrapper on job submission is removed -> NOT DONE (not trivial)
- It needs a job task to reach a handler thread after its deadline but before runWave cancels it. That window is a scheduling race: it needs handler threads held by tasks that ignore interrupts, and no deterministic setup exists without an injected clock.
- The wrapper is still covered only by the unit test of the helper.

ASSUMPTIONS:
- QueryJob attempts start at 1, so 0 can safely mean "no claim".
- In the harness, the first two QueryJob reads of the wave are the two handlers' pre-claim reads (it is each handler's first call), and later reads are X's settle. Y's reporter.finish returns at once in memory, so Y does not read again before its terminal write.
- If that assumption ever broke, the test would fail rather than pass falsely.

RISKS:
- The new tests' only timing margin is the 1500 ms reserve: in-memory work after X's job deadline (2500 ms of a 4000 ms wave) must finish within it. This is the same kind of margin as the accepted F2 tests. They passed in the check, the 3 runs, and the mutation runs.
- Late claim landing:
  - If a claim write that ignores interrupts lands after the job was cancelled, but before `record`, the settle sees it as not its own. It then answers Busy RUNNING_ELSEWHERE and the message goes through the DLQ.
  - The interrupted handler still writes its own terminal or requeue result, because its budget is <= 0.
  - This errs on the safe side: a live attempt is never wrongly ended.
- Two behaviours changed, both on the safe side:
  1. An unclaimed last delivery beside a live sibling now goes to the dead-letter drain (Busy) instead of ending the sibling.
  2. A superseded last delivery is acknowledged at once.
- Not changed (out of scope, pre-existing): lastDelivery still settles a QUEUED job at a newer attempt than the message (FAILED DELIVERY_EXHAUSTED), where the drain would enqueue a fresh carrier instead.
- No AWS behaviour was verified; sbt check is offline.

MANUAL ACTION REQUIRED: none. At the gate, please note that M5 survives and the optional startBy-wrapper test was not added (reasons above).
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: API tests, sbt check, code review (focused code-reviewer re-review of R1), then human ratification of Phase 10.
```
