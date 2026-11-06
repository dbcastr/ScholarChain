# Phase 10 review report 05: code-reviewer (focused re-review of repair-11, R1)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 10, focused read-only re-review of repair-11. Scope is R1 only: the `Claim`, its recording, `lastDelivery`'s `own` check and superseded skip, `settle(own)`, the drain, `aroundGet`, and the three new tests. Inputs: review-report-04.md, repair-11.md, and agent-report-18.md (claims not verified).
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN:
- The Read tool on:
  - review-report-04.md, repair-11.md, agent-report-18.md
  - QueryWorker.scala:186-991
  - ServiceFixtures.scala:380-450
  - QueryWorkerSuite.scala:741-766 and 1015-1314
- `wc -l` on the scoped files.
- `git status --short --untracked-files=all` on the scoped files. All three are untracked, so no git diff exists.
- `rg -n -F` for `.handle`, `Claim`, `aroundGet` and `stale`.
- `rg -n -A12 isSuperseded` in core Jobs.scala.
- `rg -n -F "def transition" -A25` in storage. This read the writer-token read-back in QueryJobs.scala:126-151.
- `ls -l --time-style=full-iso` on the test marker and the three sources.
- `find -newer review-report-04.md` over modules, tests, build.sbt and project.
- The hook blocked three commands: `cd`, a pattern containing `def`, and multi-`-e`. Nothing that writes was attempted.

TEST RESULTS: Not run; I am read-only.
- agent-report-18 claims `sbt --client check` EXIT=0 with 2045 passed, 0 failed, 5 ignored, and services/test passed 3 more times at 190/190. I have not verified this.
- What I did observe: `.claude/.last-test-run` (23:38:58) is newer than all three changed sources (23:23:48, 23:32:11 and 23:32:12).
- `find -newer review-report-04.md` lists exactly the three scoped files and nothing outside `modules/services/**`.

VALIDATION RESULTS:

1. R1 is RESOLVED.
- `own` is defined at QueryWorker.scala:743 as `ownReason && claim.owns(job)`.
- `Claim.owns` (944-945) requires the job to be RUNNING and `job.attempt == attempt`. The attempt starts at 0, which means no claim (942).
- A delivery that never claimed therefore has `own == false`, so settle's guard at 701 returns `Busy RUNNING_ELSEWHERE` for a live RUNNING job of the same attempt. A RUNNING job at a newer attempt is acknowledged as SUPERSEDED (749-750). Neither path writes FAILED.
- A delivery that claimed and then overran still has `own == true`. It skips the guard at 701 and is written RUNNING -> FAILED TIMEOUT (709).
- `settle` re-evaluates `own` on every re-read (715 -> 701).

2. Claim recording is correct.
- `start`: the claim is recorded only on `Right(running)` from the QUEUED -> RUNNING write (811-812), with nothing blocking between the write and the record.
- takeOver: the RUNNING -> QUEUED write (628) does not record. The claim happens only through `start(queued)` (634).
- storedFirst:
  - It records through `terminalNow`'s `claimed` callback only when the job was QUEUED and the first write returned Right (649, 674-675).
  - For a stale RUNNING job (the takeover path, 618), `terminalNow` does not claim, which is correct.
- Lost responses: storage's QueryJobs.transition reads back the writer token on a retried CONDITION_FAILED (storage QueryJobs.scala:143-151). A lost response that is retried therefore resolves to Right, and the claim is recorded.
- ownWrite (868-881) happens after the claim and does not touch it.
- Memory visibility: the claim is an AtomicInteger. The settle is launched after the job's future completes or is cancelled. A record that lands late after a cancel errs on the safe side (not own).

3. Drain unaffected.
- `own = _ => false` (794) is the same as the old `interrupt = false`. The rest of `deadLetter` (772-802) is unchanged.

4. Order of `own` and superseded is correct, and own-first is required.
- A delivery can claim attempt N with an older message in two ways:
  - through `start` after enqueuing a carrier (612);
  - through storedFirst on a QUEUED job (614), before any carrier is enqueued.
- In the second case, checking superseded first would acknowledge the only message of a RUNNING attempt. Own-first prevents that whenever the claim was recorded.

5. Disclosed residuals: all acceptable.
- M5 (`owns` ignoring the attempt): practically unreachable.
  - A claim made inside a wave sets `updatedAt` after the wave starts, and the settle ends by `start + maxTimeoutMs`.
  - So the claimed attempt cannot become stale (`>= maxTimeoutMs`, line 578). Another worker cannot take it over within the window, except through skew between the wall clock and nanoTime.
  - The real code does check the attempt.
- Untested `startBy` wrapper on job submission (373): pre-existing and already disclosed in review-report-04. Settles stay covered by `launch` (554).
- Settling a job that is QUEUED at a newer attempt than the message (lastDelivery -> settle -> FAILED DELIVERY_EXHAUSTED): pre-existing and not touched by repair-11. It can use up a retry early, but it ends terminal and orphans nothing. Acceptable for this phase.

6. Tests.
- None are tautological. 1145 and 1199 use bounded latches only (`Wait` seconds) and make no wall-clock assertion. The only margin is the 1500 ms reserve, as disclosed.
- 1145, traced: X never reaches `proceed` (Hang returns Left on interrupt), so X never claims. On the pre-repair code, X's settle would write FAILED TIMEOUT: `failedWrites` = 1, X Failed, and Y TERMINAL_WRITE_FAILED. The asserted outcome vector fails. It also kills M1.
- 1199, traced: on the pre-repair code the result is FAILED TIMEOUT, so the test fails. Without the skip (M3), X ends Unacked RUNNING_ELSEWHERE, so the test also fails.
- If an extra QueryJob read happened in Y, it would release `settleRead` early. X's settle would then see SUCCEEDED, and the assertions would fail rather than pass falsely, as the agent claims.
- 1230 would pass on the pre-repair code too (`interrupt` was true there as well). That is by design: it is a guard that the fix keeps the claimed-overrun behaviour, and it targets M2 and M4. It is not a test that R1 is fixed.
- Two tests (1145, 1199) fail on the pre-repair code, as the work order requires.
- The tests use only public API (`pollOnce`, `drainDeadLetters`) and the fixture, so they compile against the pre-repair code.
- `aroundGet` (ServiceFixtures.scala:400-404, 430-431) is volatile, by default just reads, and is reset by `uninstall` (QueryWorkerSuite:1125-1128).

VERDICT: APPROVE
- R1 is resolved.
- The repair opens one new path to an orphaned job (R2, minor). It needs at least three faults to line up, cannot corrupt the ledger, and has the same root as a pre-existing defect.
- There is no unresolved critical or major finding.
- I recommend routing R2 to service-engineer, or having the human architect accept it explicitly at the gate.

FINDINGS (verified):

R2. minor | QueryWorker.scala:749-750, with root cause at 614, 675, 649 and the doc at 205-207 and 222-224 | service-engineer

Cause:
- The superseded skip rests on the carrier invariant in the doc at 205-207: "every RUNNING attempt has a message of its own attempt".
- That invariant is false for storedFirst on a QUEUED job.
  - At 614, `storedFirst(r, job, claim)(run())` claims QUEUED(N) -> RUNNING(N) before `run()` enqueues the carrier at 610.
  - The claim is recorded only when that write returns Right (675).

Failure input, all of the following together:
- A requeue or takeover left the job QUEUED at attempt N>1 with no attempt-N carrier (REQUEUE_ENQUEUE_FAILED at 889, or CARRIER_ENQUEUE_FAILED at 633).
- A servable answer is stored.
- The old message (attempt N-1) arrives on its last delivery.
- storedFirst's QUEUED -> RUNNING write lands but does not return Right to the handler. Either the handler is interrupted at its job deadline mid-write (outcome JOB_TIME_LIMIT), or the write's last retry loses its response (TERMINAL_WRITE_FAILED).

What then happens:
- No claim is recorded, so `own` is false.
- lastDelivery reads the job: RUNNING(N), and `m.attempt < N`, so `isSuperseded` holds. It acknowledges SUPERSEDED (749-750).
- The job is now RUNNING with no message in the queue or the dead-letter queue, and no worker running it.
- Nothing scans the ledger for stale jobs (`rg stale` over services/main finds only the message-driven takeover), so it stays RUNNING forever.
- Pre-repair: both reasons were in OwnAttemptReasons, so the settle took the interrupt path. It found the stored answer and wrote RUNNING -> SUCCEEDED (708). The job completed.

Impact:
- A job is permanently non-terminal, against the documented guarantee that every job reaches a terminal state (213).
- The answer is stored, but the Jobs API reports RUNNING indefinitely.
- The ledger is not corrupted.
- Rare: it needs an earlier enqueue failure, a stored answer, the last delivery, and a claim write that lands but whose result the handler never sees as Right.

Related pre-existing defect (not introduced by repair-11; same root):
- A non-last delivery claims through storedFirst (614) and then fails its RUNNING -> SUCCEEDED write (TERMINAL_WRITE_FAILED, 652).
- When redelivered, it is acknowledged SUPERSEDED in `handle` (615-616), with the same orphan result.

Fix options for service-engineer:
- Enqueue the carrier before storedFirst when `m.attempt < job.attempt` at 614. This restores the invariant and fixes both paths.
- Or limit the skip at 749 to cases where the carrier invariant is known to hold.
- Correct the doc at 205-207 and 222-224 either way.
- Add a latched test: QUEUED(2) with no carrier, a stored answer, the last delivery of attempt 1, and a claim write that lands and then returns Left.

UNVERIFIED CONCERNS / OBSERVATIONS (not findings):
- The comment in test 1145 at 1168-1169 says Y's write would find JOB_CHANGED on the pre-repair code. Tracing `execute`, it would be TERMINAL_WRITE_FAILED. The comment is wrong, but no assertion is affected.
- Test 1199 assumes the job queue's retrier does not retry the injected `StorageError.Timeout`. If it did, a second send would go through, leave an extra carrier, and fail `w.jobs.messages == Vector.empty` (a false fail, not a false pass). I did not read the retrier policy. The agent reports the test passed in 5 runs.
- I did not verify the agent's mutation results (M1–M5) or test counts.
- No AWS behaviour was verified.

ASSUMPTIONS:
- The services tree is untracked, so I compared against review-report-04 and the agent's change list. `find -newer` matches the three files claimed.
- QueryJob attempts start at 1, so 0 can safely mean "no claim" (agent-report-18; consistent with `requeuedOnce` and test 1230).

RISKS:
- R2 as described.
- Worker correctness still rests mainly on conditional writes and the carrier invariant, and the carrier invariant does not hold for storedFirst on a QUEUED job.

MANUAL ACTION REQUIRED:
- At the gate, the human architect should either route R2 to service-engineer or accept it explicitly. Also note:
  - M5 survives (acceptable);
  - the `startBy` wrapper test was not added (acceptable);
  - test 1230 is a preservation guard and would also pass on the pre-repair code.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator routes R2 to service-engineer, or records the human's acceptance of it. If it is repaired, a focused re-review of R2 follows. Then human ratification of Phase 10.
```
