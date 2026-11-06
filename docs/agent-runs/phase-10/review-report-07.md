# Phase 10 review report 07: code-reviewer (short review of repair-13, F1 doc correction)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 10, a short read-only review of repair-13 (the doc fix for review-report-06 F1). Scope: the `failUnqueued` scaladoc in QueryService.scala and the carrier-invariant paragraph in QueryWorker.scala.
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN:
- `cat` on repair-13.md, review-report-06.md and agent-report-20.md.
- `find -newer review-report-06.md` over modules/, tests/, build.sbt and project/ (excluding target/).
- `ls -l --time-style=full-iso` on `.claude/.last-test-run`, the two files in scope and review-report-06.md. I only compared timestamps and never wrote the marker.
- Read tool on:
  - QueryService.scala lines 225-379
  - QueryWorker.scala lines 20-39, 185-244 and 585-664
  - storage dynamodb/QueryJobs.scala lines 1-140
  - services resilience/Resilience.scala lines 95-260
- `rg` for `storeCall`, `store`, `class Downstream`, `TimedOut`, `def storage` (Faults), `randomUUID`, and the worker's handle, takeOver, stale, SettleRounds and SUPERSEDED.
- The hook blocked three `rg` calls (multi-command or blocked words). I ran single-pattern variants instead and wrote nothing.

TEST RESULTS: Not run (reviewer is read-only; sbt was excluded by the work order).
- Observed timestamps:
  - QueryService.scala: 15:54:04
  - QueryWorker.scala: 15:54:22
  - `.last-test-run`: 16:03:47, newer than both files. This is consistent with agent-report-20's `sbt check` EXIT=0, but I did not check the run itself.

VALIDATION RESULTS:

1. Scope.
   - `find -newer review-report-06.md` lists only the two files in scope, their parent directories, and `project/target` (generated).
   - Nothing else changed in modules/, tests/, build.sbt or project/.
   - The files are untracked, so I could not diff them byte for byte. Instead I checked that review-06's code line numbers moved by exactly the number of doc lines added:
     - QueryService grew by 9 doc lines. The QUEUED -> RUNNING write moved from 335 to 344, and `newJobIds` from 575 to 584. Lines 314-317 did not move.
     - QueryWorker grew by 3 doc lines. `carrierOf` moved from 596 to 599, `carry` from 606-608 to 609-611, `SettleRounds` from 931 to 934, and `claim.owns` from 768 to 771.
   - The `failUnqueued` body (QueryService.scala:341-351) matches the behaviour review-06 described.
   - I found no code change.

2. Statements checked against the code:
   - TRUE: a lost race on the first write means a worker's claim. Unkeyed job IDs are fresh UUIDs (584), and the conflict ends the for-comprehension (343-345), so nothing more is done.
   - TRUE: if the first write lands and the second call returns Left, the job stays RUNNING.
   - TRUE: TTL. QueryJobs.scala:49-51 and 83 set `expiresAt = updatedAt + jobTtlSeconds` on every write, and line 111 reads an expired item as absent.
     - Nit: a job that stays QUEUED has had no transition. It expires from its `create` write, not "after its last transition". This is not a finding.
   - TRUE: stale takeover. `stale` is `age >= maxTimeoutMs` (QueryWorker.scala:589-590), and handle sends a stale RUNNING job to storedFirst and then takeOver (641).
   - TRUE: ATTEMPTS_EXHAUSTED can be reached. takeOver fails with `JobError.Abandoned` when `attempt >= maxAttempts` (649, 1000-1002); one example is `maxAttempts = 1` with a first receive delayed past `maxTimeoutMs`.
   - TRUE: a QUEUED attempt-1 job is claimed and run as usual (633-636).
   - TRUE: the job ID is never returned on failure. An enqueue Left calls `failUnqueued` and returns `e` (314-317), so the yield at 319-322 is never reached. The `Faults.storage` messages are fixed strings with no job ID (Faults.scala:15-29).
   - NOT ALWAYS TRUE: "the first write fails: the job stays QUEUED". See F1.

3. Worker invariant.
   - Lines 206-214, up to "...without a message to recover it.", match the BEFORE text word for word. The invariant is not weakened.
   - "This invariant covers the worker's claims" is accurate.
   - The exception note's condition is incomplete in the same way as F1.

VERDICT: REQUEST_CHANGES
- The only finding is minor, and the code itself is unchanged and correct.
- The reason for REQUEST_CHANGES: the repair existed to make these docs describe the failure outcomes truthfully, and one of the new statements is false in a reachable case.
- The human architect could instead accept F1 at the gate, since it describes the same residual that was already accepted.

FINDINGS:

F1. minor | QueryService.scala:329-333 and QueryWorker.scala:214-217 | service-engineer
- Failure input:
  - An unkeyed ASYNC submit whose enqueue fails (or times out), leaving little of the request budget.
  - `failUnqueued`'s QUEUED -> RUNNING write is sent, but `store.call` times out first.
  - Bulkhead.run cancels the future and returns `TimedOut` (Resilience.scala:169-174), while DynamoDB applies the write. A non-retryable storage error after the write lands has the same effect.
  - `storeCall` returns Left at line 343, so the for-comprehension stops and the RUNNING -> FAILED write is never attempted.
- Expected impact:
  - The job is RUNNING, with no message if the enqueue really failed. The doc's first bullet says it "stays QUEUED".
  - The QueryWorker exception note limits the exception to "its RUNNING -> FAILED write fails", which misses this path.
  - The real effect is the same accepted residual: the job is invisible to clients and expires by TTL, or is taken over if the enqueue in fact landed. Only the doc is wrong; there is no behaviour defect.
  - This is the same lost-result case that review-06 section 1 described for worker claims, applied to the API's first write.
- Suggested correction (owner's wording): describe outcomes by whether each write was applied, not by what the call returned. If the first write is not applied, the job stays QUEUED. If the first write is applied (even when its result was lost) and the job is not then failed, it stays RUNNING. Make the same change to the condition in the QueryWorker exception note.

OBSERVATIONS (not findings):
- When the enqueue in fact landed and the job is RUNNING, the doc describes only what handle does. A delivery that arrives before the job is stale is left unacknowledged (RUNNING_ELSEWHERE). If that delivery is the last one, the job goes to the settle and dead-letter path, which may end in FAILED (TIMEOUT or DELIVERY_EXHAUSTED) instead of a takeover. The doc does not claim to be exhaustive, so it is not false. If the owner rewrites the doc for F1, this could be added.
- agent-report-20 says it "appended four lines" to the worker paragraph. In fact it extended line 214 and added 3 new lines (215-217). This does not matter.
- The orchestrator's note that the sbt 2.0.11 server started during the agent's run, not before, still stands. This review does not resolve it.

ASSUMPTIONS:
- No git baseline exists for the services tree. My "no code change" conclusion rests on agent-report-20's BEFORE texts, the line-shift check against review-06's citations, and the timestamps.
- A retryable lost response on a ledger transition comes back as success through the writerToken read-back (QueryJobs.scala:47-48). So F1's trigger is limited to a bulkhead timeout or interrupt, or a non-retryable error.

RISKS:
- Doc inaccuracy only (F1). The behaviour risk is the residual the human architect already accepted in repair-13.

MANUAL ACTION REQUIRED:
- The human architect either routes F1 to service-engineer for a one-sentence doc fix plus `sbt check` and a re-review, or accepts it at the gate.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator routes F1 to service-engineer, or records the human's acceptance. Then the human architect ratifies Phase 10.

Files referenced:
- /home/daniel/Projects/ScholarChain/modules/services/src/main/scala/scholarchain/services/app/QueryService.scala
- /home/daniel/Projects/ScholarChain/modules/services/src/main/scala/scholarchain/services/worker/QueryWorker.scala
- /home/daniel/Projects/ScholarChain/modules/services/src/main/scala/scholarchain/services/resilience/Resilience.scala
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/dynamodb/QueryJobs.scala
- /home/daniel/Projects/ScholarChain/modules/services/src/main/scala/scholarchain/services/app/Faults.scala
```
