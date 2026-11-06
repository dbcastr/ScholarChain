# Phase 10 review report 08: code-reviewer (short re-review of repair-14)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 10, a short read-only re-review of repair-14. It is a doc-only fix of review-report-07 F1, in the `failUnqueued` scaladoc (QueryService.scala) and the exception note in QueryWorker.scala.
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN:
- Read tool on:
  - review-report-07.md, repair-14.md and agent-report-21.md
  - QueryService.scala lines 255-364
  - QueryWorker.scala lines 195-224, 365-414, 440-504, 586-665 and 676-844
  - storage QueryJobs.scala lines 40-159
  - storage common/Retry.scala lines 60-134
  - services resilience/Resilience.scala lines 140-189
- `find ... -newer docs/agent-runs/phase-10/review-report-07.md -not -path "*/target/*"` over modules/, tests/, build.sbt and project/.
- `ls -l --time-style=full-iso` on `.claude/.last-test-run`, `.claude/.last-test-attempt`, review-report-07.md and the two files in scope. I only compared timestamps and never wrote the markers.
- `rg` for:
  - in QueryService.scala: newJobIds and UUID
  - in QueryWorker.scala: the worker definitions (stale, carrierOf, carry, SettleRounds, claim.owns, RunningElsewhere, DeliveryExhausted, Abandoned, deadLetter, settle, lastDelivery, takeOver, JOB_TIME_LIMIT) and "redrive"
  - in storage: `class Retrier`
  - in core Jobs.scala: isSuperseded and `def start`
- The hook blocked four commands: a `cd`, a `grep` with `\|`, an `rg` with multiple `-e` options, and an `rg` with a `|` alternation. I re-ran the searches as single-pattern or read-only variants. Nothing was written.

TEST RESULTS: Not run (reviewer is read-only; the work order excluded sbt).
- Observed timestamps (-0600):
  - QueryService.scala: 16:10:26.457
  - QueryWorker.scala: 16:10:26.719
  - review-report-07.md: 16:08:40
  - `.last-test-attempt`: 16:10:54
  - `.last-test-run`: 16:20:26.780
- Both edited sources are newer than review-07 and older than both markers. This is consistent with agent-report-21's `sbt check` EXIT=0 run (16:10:42-16:20:27), but I did not verify the run itself.

VALIDATION RESULTS:

1. Scope and no code change
   - `find -newer review-report-07.md` lists only QueryService.scala, QueryWorker.scala and their two parent directories. Nothing else in modules/, tests/, build.sbt or project/ (outside target/) is newer.
   - QueryService.scala: the doc grew by 7 lines (old 325-340, now 325-347).
     - The `failUnqueued` body moved from 341-351 to 348-358 and is the same two-transition for-comprehension review-07 checked.
     - `newJobIds` moved from 584 to 591.
     - Code above the doc did not move: the enqueue Left branch is still at 314-317 and the yield at 319-322.
   - QueryWorker.scala: the note grew by 1 line (old 214-217, now 214-218).
     - Every later line moved by exactly +1: `stale` 589 to 590, `carrierOf` 599 to 600, `carry` 609 to 610, `claim.owns` 771 to 772, `SettleRounds` 934 to 935.
   - I found no code change.

2. Statements in the new QueryService doc (325-347), checked against the code
   - TRUE: "A call can return Left although its write was applied."
     - Bulkhead timeout: Resilience.scala:171-174 runs `f.cancel(true)` and returns `TimedOut` while the task may already have written.
     - Interrupt: the same, at 177-181.
     - Non-retryable error: QueryJobs.scala:143-154 reads back the `writerToken` only on ConditionFailed (145-152); any other Left passes straight through (154).
   - TRUE: "any Left ends this cleanup". The for-comprehension at QueryService.scala:349-357 short-circuits, so a Left from the first `storeCall` (350-352) means the FAILED transition (353-356) is never attempted.
   - TRUE: "first write not applied: stays QUEUED". The job was created QUEUED (291, 295), and nothing else in this path writes to it.
   - TRUE: "first write applied ... and not then failed: stays RUNNING". `QueryJob.start` sets RUNNING and does not change `attempt` (core Jobs.scala:184-185).
   - TRUE: the TTL counts from the last applied write.
     - `item` sets `expiresAt = epochSeconds(updatedAt) + jobTtlSeconds` (QueryJobs.scala:72-83). It is used by both `create` (98) and `transition` (136).
     - `get` treats an expired item as absent (111).
     - `start` sets `updatedAt = at` (Jobs.scala:185).
     - So expiry runs from the create, or from the QUEUED -> RUNNING write if that was applied. This resolves review-07's TTL nit.
   - TRUE: "a QUEUED job is claimed and run as usual". See QueryWorker.scala:630-637. `carry` does nothing for attempt 1 (611), and `start` is at 834-843.
   - TRUE: "taken over once stale ... and run again". `stale` is `age >= maxTimeoutMs` (590-591). handle routes to `storedFirst` and then `takeOver` (642), which requeues, enqueues a carrier and starts (652-658).
   - TRUE: "failed ATTEMPTS_EXHAUSTED". When `attempt >= maxAttempts`, takeOver calls `fail(r, job, JobError.Abandoned)` (650); `Abandoned` is defined at 1001.
   - TRUE: "deliveries all arrive before it is stale (each left unacknowledged, RUNNING_ELSEWHERE)".
     - The message has attempt 1 and the job has attempt 1, so it is not superseded (Jobs.scala:634-635).
     - A RUNNING job that is not stale gets `Unacked(RunningElsewhere)` (QueryWorker.scala:641).
   - TRUE: such a last delivery is NOT settled, and it is redriven.
     - `decide` launches `lastDelivery` only when `reason != QueryWorker.RunningElsewhere` (395-396).
     - The `lastDelivery` scaladoc (755-757) says this reason is "left to the dead-letter drain".
     - The class comment (226, 244) says SQS redrives instead of delivering again.
     - The doc correctly does not claim this delivery is settled.
   - TRUE: "whose drain fails it DELIVERY_EXHAUSTED once it is stale".
     - The run loop drains after each poll (494-497 calling `drain` at 461-476).
     - `deadLetter` sends a RUNNING, non-superseded job to `settle(job, JobError.DeliveryExhausted, own = _ => false, m)` (822-823).
     - Before it is stale, `settle` returns `Busy(RUNNING_ELSEWHERE)` (729-730), so the dead letter is not acknowledged (828) and is seen again on a later drain.
     - Once it is stale: `carry` does nothing because the job is not QUEUED (611). With no stored answer, `terminalNow` writes FAILED (738, 692-703).
   - TRUE: "the job ID was never returned". The enqueue Left calls `failUnqueued` and returns `e` (314-317), so `QueryOutcome.Queued` (319-322) is never reached.
   - TRUE: the lost-race sentence (kept from repair-13). Unkeyed job IDs are fresh UUIDs (591).

3. QueryWorker note and F1
   - Lines 214-218 state the condition by applied writes: "its QUEUED -> RUNNING write was applied but its RUNNING -> FAILED write was not". This matches the cleanup code (QueryService.scala:349-357) and the doc's second bullet. "Was not [applied]" covers both cases: the FAILED write never attempted, and attempted but not applied.
   - "Expires by its ledger TTL": QueryJobs.scala:83 and 111.
   - Lines 206-213 and the start of 214 ("running job without a message to recover it. This invariant covers the worker's claims. The one") match agent-report-21's BEFORE text, and the line shift shows nothing above 214 moved. The invariant is not weakened.
   - review-report-07 F1 is resolved in both places. Review-07's observation about the dead-letter path is now covered accurately.

VERDICT: APPROVE
- No statement in either new comment is false, and no code changed.

FINDINGS: none

OBSERVATIONS (not findings; no statement is false):
- O1. The doc's parenthetical list of causes for "applied but Left" is not complete. It is framed as examples, not as an exhaustive list.
  - A third cause: the first attempt is applied but its response is lost (retryable), and every later retry also fails retryably until the Retrier stops. The Retrier returns the last retryable error (Retry.scala:88-89, 105-121), and QueryJobs passes it through as `Left(other)` (154).
  - The doc's conclusions still hold, because they are stated by which writes were applied.
  - The ASSUMPTION in agent-report-21 that the cases are "limited to the bulkhead timeout or interrupt and non-retryable errors" overstates this. So did the matching assumption in my own review-report-07.
  - The QueryJobs.scala:47-48 class comment ("reported as success") is true only when a later retry hits ConditionFailed. That file belongs to storage-engineer and is out of scope here; this note is informational.
- O2. Most of agent-report-21's QueryWorker line numbers are 1 lower than the current file, despite the report saying they are "after the edit". For example: `stale` is at 590-591 (cited 589-590), the settle guard at 395-396 (cited 394-395), the drain's settle call at 822-823 (cited 821-822), and `Abandoned` at 1001 (cited 1000-1002). The code they point to is as described. The new comments cite no line numbers, so this affects only the report.

ASSUMPTIONS:
- The services tree is untracked, so there is no git diff. My "no code change" conclusion rests on:
  - the `find -newer` scope check,
  - the exact line shifts against review-07's citations,
  - matching agent-report-21's BEFORE texts against the current file.
- An unkeyed query has a fresh query ID (QueryService.scala:590), so the drain's `engine.stored` lookup normally finds no answer. That is why I take the drain outcome as FAILED rather than SUCCEEDED.

RISKS:
- None new. The residual behaviour is the one the human architect accepted in repair-13 (option B) and is unchanged.

MANUAL ACTION REQUIRED:
- None for this review.
- agent-report-21 notes that an idle sbt server (pid 2593898) may still be running. Whether to stop it is the human's decision.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator archives this report, then the human architect ratifies Phase 10.

Files referenced:
- /home/daniel/Projects/ScholarChain/modules/services/src/main/scala/scholarchain/services/app/QueryService.scala
- /home/daniel/Projects/ScholarChain/modules/services/src/main/scala/scholarchain/services/worker/QueryWorker.scala
- /home/daniel/Projects/ScholarChain/modules/services/src/main/scala/scholarchain/services/resilience/Resilience.scala
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/dynamodb/QueryJobs.scala
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/common/Retry.scala
- /home/daniel/Projects/ScholarChain/modules/core/src/main/scala/scholarchain/core/model/Jobs.scala
```
