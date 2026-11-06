# Phase 10 review report 04: code-reviewer (focused re-review of repair-10)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 10, focused read-only re-review of repair-10. Domain-engineer's work is in agent-report-16 (core budget rules and the `lastDeliveryWorkflowBudgetMs` helper). Service-engineer's work is in agent-report-17 (WorkerSettings guard, production-faithful test wiring, the runWave event loop, `startBy`, docs). I checked F1–F3 and both observations from review-report-03, looked for new defects from runWave and `startBy`, checked test soundness, and re-checked the five specification gate items.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN:
- `cat` of review-report-03.md, repair-10.md, agent-report-16.md and agent-report-17.md.
- `wc -l` on the scoped files.
- `rg -n` / `rg -n -F` over core, services, storage, rag and tests.
- `find -newer review-report-03.md`, to see which files changed in this repair.
- `ls -l --time-style=full-iso` on the test markers and the changed sources.
- The Read tool on:
  - QueryWorker.scala in full
  - ServicesRuntimeConfig.scala:95-194, 300-329, 465-664 and 715-759
  - Composition.scala:290-370
  - ServiceProcess.scala in full
  - AwsRuntime.scala:95-126
  - ReadServices.scala:25-50
  - Resilience.scala:95-184 (Bulkhead)
  - ServiceFixtures.scala:330-560
  - QueryWorkerSuite.scala:1-460 and 655-1024
  - CompositionSuite.scala:210-280
  - ServicesRuntimeConfigSuite.scala:170-210 and 800-960
  - example YAML:168-242
  - ServicesStorageFixtures.scala:25-85
  - WorkflowConfig.scala:255-269
  - core Jobs.scala `checkAgainst`
- The hook blocked several commands: `cd`, and patterns containing `(`, `]` or `|`. I reran them as plain `rg -e`/`-F` calls. Nothing that writes was attempted.

TEST RESULTS: Not run; I am read-only. These are the agents' claims, which I have not verified:
- agent-report-16: `sbt --client check` EXIT 0.
- agent-report-17: `sbt --client check` EXIT=0, 2042 passed, 0 failed, 5 ignored; services/test passed 3 more times at 187/187.
- What I did observe: `.claude/.last-test-run` (22:44:28) is newer than every changed source. The newest are QueryWorker.scala, ServiceFixtures.scala and QueryWorkerSuite.scala at 22:37:35.

VALIDATION RESULTS:

Files changed since review-report-03 (from `find -newer`): exactly the 10 scoped files, plus the two markers and the phase evidence. Nothing changed outside the owners' territories (core: domain-engineer; services: service-engineer).

Prior findings:

| # | Status | Evidence |
|---|---|---|
| F1 core | RESOLVED | See "F1, core" below. |
| F1 worker guard | RESOLVED | See "F1, worker guard" below. |
| F1 test wiring | RESOLVED | See "F1, test wiring" below. |
| F1 new test | RESOLVED, really runs under production wiring | See "F1, new tests" below. |
| F2 | RESOLVED | See "F2" below. |
| F3 | RESOLVED (documentation) | See "F3 and the observations" below. |
| Obs. `bounded` start claim | RESOLVED | See "F3 and the observations" below. |
| Obs. ReadServices wording | RESOLVED | See "F3 and the observations" below. |

F1, core (ServicesRuntimeConfig.scala):
- The helper is at 318-319 and is computed in Long.
- In-section rule `budget > 0`, at path `query.timeoutMs`: 500-507. It replaces `timeoutMs < maxTimeoutMs`.
- Cross rule `budget > synchronousDeadlineMs`: 638-645. It is wired into ServicesConfig.from at 749.
- Docs are updated at 107-121 and 184. The example YAML is updated at 173-180 and 213-216; the values are unchanged and valid (45000 - 6000 = 39000 > 15000).
- The reviewer's input (25000/45000/1) gives exactly one error at load (ServicesRuntimeConfigSuite.scala:834-841).
- Boundaries are tested at 822-853 and 883-917.
- I found no other servicesRuntime YAML in the repository that the stricter rule could break.

F1, worker guard:
- QueryWorker.scala:64-90 mirrors both rules exactly, using core's own formula (75-76).
- Ranges are 1..Int.MaxValue, so `.toInt` is safe.
- Composition.scala:324-337 passes `operations.synchronousDeadlineMs`, the same value rag uses (WorkflowConfig.scala:265), and turns `require` failures into Left.
- That Left flows through Composition.worker (340-343) and AwsRuntime.scala:116 to ServiceProcess.scala:136-139, which logs `startup_failed` and calls sys.exit(1).

F1, test wiring:
- ServiceFixtures.scala:366-379: JobStores builds both the redrive policy (375) and the QueryJobQueue bounds (377-379, the config copy from 351-355) from one maxReceiveCount.
- AsyncWorld (511) passes settings.maxAttempts.
- stoppingWorker uses w.jobs.config (QueryWorkerSuite:667-672).
- Every WorkerSettings in the tests now matches its queue: maxAttempts 3 with JobMaxReceiveCount 3, or 1/2 through AsyncWorld.

F1, new tests:
- QueryWorkerSuite:317-341:
  - Settings come from Composition.workerSettings(withJobMaxReceiveCount(1)): 45000/2500/…/1/15000, a budget of 40000.
  - It asserts engine.calls == 1, SUCCEEDED, and /result 200.
  - It shows receive 1 is the last delivery: a failed claim is settled at once to DELIVERY_EXHAUSTED.
  - It shows maxAttempts is 1: AuditFailed gives FAILED AUDIT_FAILED, not Requeued.
- The TIMEOUT test (222-240) is now 3000/800/…/1/1000. It asserts the workflow ran and elapsed >= the deadline, which is stronger than before.

F2:
- runWave (QueryWorker.scala:352-414):
  - Completion queue fed by FutureTask.done (360-366, 503-514).
  - Wait on min(pending deadline) (391-392).
  - Each settle is launched in `decide` as soon as its job ends (370-384).
  - A job past its deadline is cancelled, and `cancel==false` keeps its real outcome (400-406).
  - Settles are collected at the wave deadline (409-410).
- Tests 937-974 and 976-1017 use latches. Under the old ordering they would fail, because A's terminal write blocks until B's settle has written.

F3 and the observations:
- F3: the class doc (QueryWorker.scala:234-248) and the WorkerRunner doc (ServiceProcess.scala:44-48) now describe the hand-off as best effort and name both of the cases I reported. No behaviour change.
- `bounded` start claim: QueryWorker.startBy (879-880) is applied to jobs (364) and settles, hand-offs and dead letters (546). `launch` also refuses to submit after the deadline (545). The doc (252-253) is now true. Interrupts are documented as cooperative at 261-264.
- ReadServices wording: ReadServices.scala:37-45 now says route scope `evidence:read` and "no bundleId or queryId parameter".

runWave and `startBy`: earlier guarantees re-checked:
- Event loop:
  - Only the calling thread touches `outcomes`, `settles` and `pending`. `onDone` only offers to a LinkedBlockingQueue.
  - A stale index (already decided at its deadline) is ignored (395).
  - `poll` returns null only after its full wait, and wait <= 0 always removes at least one job, so the loop cannot spin without progress.
  - `outcomeOf` on a completed future does not block.
  - In a completion/cancel race, `cancel(true)` succeeds only from NEW. If the task is still COMPLETING, `get()` waits only briefly.
- Pools:
  - Settles per wave are at most the wave size, which is at most `concurrency`, the settle pool size.
  - Jobs use their own pool, and settles never wait on jobs, so there is no deadlock.
  - Threads held by cancelled tasks that ignore interrupts can only delay a task. startBy then turns it into its time-limit outcome, and collection stops at the wave deadline.
  - shutdownNow-drained job tasks never complete, but they are cancelled at their deadline (405).
- Every job still reaches a terminal state:
  - Settles cut off at the deadline leave the message unacked (SETTLE_TIME_LIMIT), and the redrive and drain settle the job.
  - The drain (439-454) and the hand-off (417-429) are unchanged apart from startBy.
- Unchanged:
  - carriers (597-599, 617-620, 751-753, 845-848)
  - storedFirst (629-641)
  - the fenced reporter (121-187, 789-792)
  - conditional settle with SettleRounds 3 (673-699)
  - drain bound (442)
- The drain rule still holds: ServicesRuntimeConfig.scala:580-585 is unchanged.

Tests:
- No tautologies found. The changed settings did not weaken earlier assertions: test 424 still asserts TIMEOUT, its job's failure is non-retryable so maxAttempts does not matter, and its last delivery is still receive 3.
- The disclosed wall-clock margins are the only new timing dependencies:
  - 343-354 (about 490 ms of headroom)
  - 976-1017 (the settle within its 1000 ms window)
  - 222-240 (an upper bound of maxTimeoutMs + 400)

Specification gate:
1. Routes do not embed retrieval: PASS. Routes.scala and Wire.scala were not modified in this repair (`find -newer`).
2. Error responses carry trace IDs: PASS. Unchanged.
3. Health checks expose no secrets: PASS. Unchanged.
4. Examples match the contract tests: PASS. Only comments changed in the example YAML. The rule-list sync test requires both new rule strings (ServicesRuntimeConfigSuite:1005, 1013). No wire change.
5. End-to-end evidence-backed answer: PASS. The async path succeeds under production wiring (QueryWorkerSuite:317-341). The sync and evidence paths are unchanged.

VERDICT: APPROVE
- F1–F3 and both observations are resolved. There is no unresolved critical or major finding.
- One new minor finding (R1) is a race opened by the F2 restructuring. It needs an unusual precondition, cannot lose data (all writes are conditional), and the job ends with a typed, retryable error.
- I recommend routing R1 to service-engineer, or having the human architect accept it explicitly at the gate.

FINDINGS (verified; severity | file:line | failure input | expected impact | owning agent):

R1. minor | QueryWorker.scala:370-381 and 405; also 706-714, 886-887 and 358/364 | service-engineer

Cause:
- A last delivery's settle now starts as soon as its own job ends (370-381), while other jobs of the same wave are still running.
- `lastDelivery` decides `interrupt` only from the reason: JOB_TIME_LIMIT and WORKER_EXCEPTION are in OwnAttemptReasons (886-887).
- It does not check that this delivery ever claimed the attempt, and it does not check the message attempt against the job. `checkAgainst` compares only jobId, queryId, principalId and questionHash (core Jobs.scala:641-650), and there is no `isSuperseded` check.
- JOB_TIME_LIMIT is also assigned to a job task that never ran: cancelled before it started (405), or turned away by startBy (364).

Failure input:
- One wave holds two messages for the same job: an SQS duplicate, or an older-attempt message next to its carrier.
- The one that is the last delivery ends JOB_TIME_LIMIT without having claimed the job, while the other is running the workflow. That happens when its task never got a handler thread (threads held by earlier cancelled tasks that ignore interrupts), or when its pre-claim ledger read or carrier enqueue overran `deadline - terminalReserveMs`.

What then happens:
- The settle re-reads the job and sees it RUNNING. Because `interrupt = true`, it skips the "running elsewhere" guard (676).
- With no stored answer yet, it conditionally writes RUNNING -> FAILED TIMEOUT and acknowledges the message.
- The sibling's workflow finishes, and its terminal write sees JOB_CHANGED and stays unacked.

Impact:
- A live attempt is ended FAILED (TIMEOUT, retryable) in the middle of its run. Its answer may still be stored afterwards, while the job record says FAILED.
- Before F2, the same settle started only after every job of the wave had ended. The sibling was then terminal (ALREADY_FINISHED), or the settle hit SETTLE_TIME_LIMIT.
- No ledger inconsistency, because the writes are conditional. It is rare in production: it needs a hung store call or held handler threads.
- A related, harmless change: a last delivery that ends LOST_RACE beside a running sibling now gets Busy RUNNING_ELSEWHERE and goes through the dead-letter queue (one visibility timeout later, then acknowledged ALREADY_FINISHED). It used to be acknowledged at once.

Fix options:
- Treat only a claim made by this delivery as its own attempt (for example, record in `start` or `takeOver` that the claim succeeded, and pass `interrupt` only then);
- or in `lastDelivery`, require `job.attempt == r.message.attempt` and skip superseded messages;
- or defer a last delivery's settle while another pending job in the same wave has the same jobId.
- Add a latched test: two messages for one job in one wave, where the last delivery gets JOB_TIME_LIMIT before claiming.

UNVERIFIED CONCERNS / OBSERVATIONS (not findings):
- The startBy test (QueryWorkerSuite:356-367) unit-tests only the helper. Removing the wrapper from the job submission at QueryWorker.scala:364 would not be caught by any test. Settles are still covered by `launch`'s own check at 545. The agent disclosed this.
- If Composition.worker returns Left, AwsRuntime.scala:122 closes only `clients`, not the queue or engine clients (112-115). The process calls sys.exit(1) right away, so this is harmless.
- The WorkerSettings doc (QueryWorker.scala:254-256) says the budget is kept above the workflow deadline. Like core, this ignores the ledger time spent before the workflow starts. That limit is disclosed in both core and worker docs (ServicesRuntimeConfig.scala:120-121; QueryWorker.scala:50-51).
- Still open from before, and the root of R1: a job task that never started gets JOB_TIME_LIMIT and is then settled with `interrupt = true`.
- No AWS behaviour was verified. The interrupt semantics of SDK socket reads are still assumed to be cooperative only, as the docs now say.

ASSUMPTIONS:
- The services tree is untracked, so I compared against review-report-03 and the agents' change lists, not a git diff. `find -newer` matches the files they claimed.
- In production, maxAttempts and lastReceive both come from `query.jobMaxReceiveCount` (Composition.scala:333; QueryJobQueue.scala:277).

RISKS:
- R1 as described.
- The worker's correctness still rests mainly on conditional ledger writes and the dead-letter redrive.
- Two tests have about 0.5–1 s timing margins, as disclosed.

MANUAL ACTION REQUIRED:
- At the gate, the human architect should note three things: domain-engineer made the in-section rule stricter than proposed (`2*timeoutMs < maxTimeoutMs`); F3 was resolved by documentation only; and R1 should be either routed or accepted.
- Operator documentation under docs/** (documentation-engineer) may need the best-effort hand-off caveat.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator routes R1 to service-engineer, or records the human's acceptance of it. If it is repaired, a focused re-review of R1 follows. Then human ratification of Phase 10.
```
