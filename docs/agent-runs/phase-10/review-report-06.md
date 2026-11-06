# Phase 10 review report 06: code-reviewer (focused re-review of repair-12, R2)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 10, focused read-only re-review of repair-12. Scope is R2 only: `carry`, its use in `handle`'s QUEUED branch and inside `settle`, the callers in `lastDelivery` and `deadLetter`, the rewritten invariant docs, tests T1–T4, the test-1145 comment, and the 1199 retrier assertion. I also assessed the agent's reported residual in `QueryService.failUnqueued`.
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN:
- Read tool on:
  - review-report-05.md, repair-12.md, agent-report-19.md
  - /home/daniel/Projects/ScholarChain/modules/services/src/main/scala/scholarchain/services/worker/QueryWorker.scala lines 180-1016
  - /home/daniel/Projects/ScholarChain/modules/services/src/test/scala/scholarchain/services/worker/QueryWorkerSuite.scala lines 20-60 and 1030-1470
  - /home/daniel/Projects/ScholarChain/modules/services/src/main/scala/scholarchain/services/app/QueryService.scala lines 255-365
- `wc -l` on the two scoped files.
- `ls -l --time-style=full-iso` on `.claude/.last-test-run` and the two scoped files.
- `find -newer review-report-05.md` over modules, tests, build.sbt and project.
- `git status --short --untracked-files=all` on the scoped files: all untracked, so no git diff exists.
- `rg` for `isSuperseded` (core Jobs.scala:634-635), `ledger.transition` (services main), `carry`, `failUnqueued`, `jobId`, `newJobId`, job listing methods, and job TTL in storage dynamodb/QueryJobs.scala.
- The hook blocked several `rg` patterns (a `cd`, and patterns containing `def`, `(`, `|`, or more than one `-e`). Nothing that writes was attempted.

TEST RESULTS:
- Not run (reviewer is read-only).
- agent-report-19 claims `sbt --client check` EXIT=0 with 2049 passed, 0 failed, 5 ignored, plus 3 runs of services/test at 194/194. I have not verified this.
- What I observed:
  - `.last-test-run` (2026-11-06 00:42:31) is newer than QueryWorker.scala (00:32:54) and QueryWorkerSuite.scala (00:34:42).
  - `find -newer review-report-05.md` lists exactly those two files, so QueryService.scala was not touched.

VALIDATION RESULTS:

1. R2 and its pre-existing variant are RESOLVED. I traced every QUEUED -> RUNNING write in services main. There are two worker sites, 696 and 832, plus QueryService:335, which is outside the worker.
   - **start (832), from handle.** It runs only through `claimAndRun` (628-630), which is called only on `Right` from `carry(m, job)` (631-633).
     - `carry` (606-608) enqueues `carrierOf(m, job)` exactly when the job is QUEUED and `m.attempt < job.attempt`.
     - Otherwise `m` is itself of the attempt being claimed (`isSuperseded` and the "attempts never decrease" assumption make `m.attempt > job.attempt` unreachable).
   - **start (832), from takeOver (654).** It runs only after the RUNNING -> QUEUED write (648) and a successful `queue.enqueue(carrierOf(r.message, queued))` (651). Unchanged.
   - **storedFirst -> succeedNow -> terminalNow (696), from handle's QUEUED branch (629).** This now runs after `carry`, which fixes both R2 (the last-delivery superseded skip at 774) and the non-last-delivery variant (handle's skip at 635).
   - **storedFirst from the stale-RUNNING path (638).** No claim: `terminalNow` claims only when the state is QUEUED (695).
   - **settle -> succeedNow/terminalNow (733-734).** Line 727 runs `carry(m, job)` before the stored read and the claim on every loop iteration, including re-reads (740 -> 723). A Left gives `Busy CARRIER_ENQUEUE_FAILED` with no claim.
     - The callers pass the right message: `r.message` from lastDelivery (777) and the dead letter `m` from deadLetter (819).
     - This third path is fixed correctly. For a RUNNING job, own or stale, `carry` does nothing, which is correct because there is no claim.
   - **Lost claim results.** A claim whose write lands but whose result is lost (a non-retryable error, or an interrupt mid-write) now always has its carrier already enqueued.
     - When the old message is later acked SUPERSEDED (635, 774, 811), the RUNNING attempt keeps a message of its own.
     - That message recovers the attempt through takeover (638) once stale, or through the dead-letter settle.

2. No new defect in scope.
   - **Failed carrier enqueue:**
     - In handle it returns `Unacked CARRIER_ENQUEUE_FAILED` (632). The job stays QUEUED and unclaimed, and the message is not acked.
     - In settle it returns `Busy` (727), so lastDelivery leaves the message unacked (782). SQS redrives it, and the drain's QUEUED-and-older branch (813-816) enqueues a carrier.
     - Nothing is orphaned.
   - **Extra carrier after completion:** acked ALREADY_FINISHED by handle (623) or by the drain (809).
   - **Carrier count is bounded:**
     - Each carrier is created only for the job's current attempt, so handling a carrier never enqueues another.
     - Per handled older message: at most 1 carrier in handle, plus at most `SettleRounds` (3, line 931) in settle, one per re-read that still shows QUEUED at a newer attempt. That is at most 4 per delivery.
     - Across deliveries, the count is bounded by deliveries times `maxAttempts`. It cannot grow into a message storm.
     - Pre-repair, the start path already enqueued one carrier per older-message delivery. The new cost is the stored-answer path and the settle path.
   - **Drain unchanged:** its QUEUED-and-older case (813) runs before settle, so inside the drain `carry` acts only on a re-read. The other top-level cases (804-818) are unchanged.
   - **R1 logic intact:** `own = ownReason && claim.owns` (768), the own-before-superseded order (774), `Claim` (966-971), and `claim.record` in start (837) and storedFirst (670). Settle's claims are not recorded, which is correct.
   - **Docs are true for every worker path:**
     - class doc 197-200, 206-214, 216-219 and 233-234;
     - storedFirst doc 658-664;
     - settle doc 712-720.
     - The global sentence "every RUNNING attempt has a message of its own attempt" is false only for QueryService.failUnqueued (below), which is outside the worker and the job ID is never exposed.

3. Tests T1–T4 (QueryWorkerSuite 1299-1441) are sound.
   - All four run on the manual clock (`redeliver` = `clock.advance(361000)`, line 27) with one-message waves, except T2's second wave, whose outcomes are asserted as a set. None makes a wall-clock assertion, so none is timing-flaky.
   - None is tautological: each asserts the outcome, the ledger state and attempt, and the exact queue contents.
   - I could not run the pre-repair code (the file is untracked). The traces below use review-report-05's description of it.
   - **T1** fails on the pre-repair code at 1322-1326: no carrier, `messages == []`, after the earlier assertions reproduce the orphan (SUPERSEDED, RUNNING at attempt 2).
   - **T2** fails at 1351: the messages would be [1], not [1, 2].
   - **T3** fails at 1395: settle claimed with no carrier.
   - **T4** fails at 1430: pre-repair, storedFirst completed the job before any enqueue.
   - **`loseClaimResponse`** (1289-1297) correctly models a write that lands and then returns Left.
     - In production, a retryable lost response resolves to Right through storage's read-back. So the real-world R2 trigger is a non-retryable error or an interrupt. The test is a valid abstraction of that.
   - **Test 1145 comment** (1172-1174) now says TERMINAL_WRITE_FAILED, which matches my earlier trace.
   - **Test 1199** (1222-1226) now asserts `!StorageError.Timeout(..).retryable` and `race.sends == 1`, which removes the retrier dependency I raised. `sends` is counted in OnSend (1078-1083).
   - **SiblingRace** still holds with the new order. In 1145, Y (attempt 1) sends first and then runs storedFirst with no stored answer, then start. In 1199, X's `carry` hangs exactly as its pre-repair send did.

4. failUnqueued residual.
   - The behaviour at QueryService.scala:332-341 is as the agent reports: if the RUNNING write lands and the FAILED write fails, the job stays RUNNING.
   - The doc at 329-330 ("If the ledger write fails too, the job stays QUEUED") is inaccurate for that case.
   - It is acceptable to record this as a remaining risk:
     - Unkeyed job IDs are random UUIDs (575).
     - On failure, queueJob returns Left, so the ID is never returned (314-317).
     - I found no job listing method in services or storage.
     - The ledger TTL is refreshed on each transition (storage dynamodb/QueryJobs.scala:49-50, 83), and an expired item reads as absent (27). So the RUNNING row expires `jobTtlSeconds` after its last write.
   - One case the agent did not mention: if the enqueue actually landed (only its response was lost), a worker will see RUNNING(1), wait until it is stale, take it over, and run the workflow for a request the client saw fail. That costs bounded, wasted compute, and the client cannot observe it.

VERDICT: APPROVE
- R2, its pre-existing variant, and the third (settle) path are resolved.
- No critical or major finding is open.

FINDINGS (verified):

F1. minor | /home/daniel/Projects/ScholarChain/modules/services/src/main/scala/scholarchain/services/app/QueryService.scala:329-330 (doc) and 334-340 (behaviour) | service-engineer
- Failure input: an unkeyed ASYNC submit whose enqueue fails, then `failUnqueued`'s QUEUED -> RUNNING write lands, then its RUNNING -> FAILED write fails.
- Expected impact:
  - The job stays RUNNING, not QUEUED as the doc says, until TTL expiry, possibly with no message.
  - If the enqueue had in fact landed, a worker later takes the job over and runs it, wasting bounded compute.
  - The job ID was never returned, so no client can observe it.
- Pre-existing and outside repair-12's code.
- Recommendation: either the human architect accepts it at the gate as a remaining risk, or service-engineer corrects the doc (and optionally the class-level invariant wording in QueryWorker.scala:211-214) in a later pass. It does not block approval.

UNVERIFIED CONCERNS / OBSERVATIONS (not findings):
- I did not verify the test counts, the mutation results (MA, MB, MC), or the 3 repeated runs. The pre-repair QueryWorker.scala is untracked, so the claim that T1–T4 fail on it is traced, not observed.
- Behaviour change, benign: a last-delivery settle of a QUEUED newer attempt now enqueues the carrier before claiming. Another worker may pick up that carrier and start the attempt first. The settle then ends `Busy` (LOST_RACE or RUNNING_ELSEWHERE) and the attempt actually runs, where before it was failed as DELIVERY_EXHAUSTED. Recovery holds either way.
- Duplicate carriers on a live RUNNING attempt cycle RUNNING_ELSEWHERE, then move to the dead-letter queue, until the job finishes. This pattern already existed. It adds a small SQS cost but cannot cause a correctness failure.
- I verified no AWS behaviour.

ASSUMPTIONS:
- The pre-repair handle ordering was storedFirst, then `run()` (carrier then start), as review-report-05 describes. No git baseline exists for the services tree.
- Attempts never decrease, and carriers are created only for a job's current attempt, so `m.attempt > job.attempt` is unreachable. This is consistent with `carrierOf` (596-597) and core `isSuperseded`.
- The test fixture's `w.jobs.retrier` is `RetryPolicy.noRetry`. This is the agent's statement; I did not read ServiceFixtures this pass.

RISKS:
- F1 as described.
- Worker correctness still rests on conditional writes plus the carrier invariant. The invariant now holds for every worker claim path, but it relies on dead-letter retention for messages that are left RUNNING_ELSEWHERE. That reliance already existed.

MANUAL ACTION REQUIRED:
- At the gate, the human architect should record acceptance of F1 (failUnqueued doc and residual), or route it to service-engineer.
- Still-disclosed items from review-report-05 stand: M5 survives; no `startBy` wrapper test; test 1230 is a preservation guard.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator records this verdict and F1's disposition, then the human architect ratifies Phase 10.
```
