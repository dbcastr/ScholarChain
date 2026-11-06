# Phase 10 review report 03: code-reviewer (focused review of repair-09)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 10, a focused read-only review of the repair-09 changes (service-engineer, agent-report-15) to modules/services: ReadServices.scala, Routes.scala, QueryWorker.scala, ServiceProcess.scala, Wire.scala, ReadRoutesSuite.scala and QueryWorkerSuite.scala. Three checks: N1 to N3 are resolved; the N2 worker restructuring adds no new defect; the new tests are sound. Also: the five specification gate items still hold.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN:
- `git status --porcelain`. The services tree is untracked, so there was no diff against HEAD and I read the files whole.
- `cat` of review-report-02.md, repair-09.md and agent-report-15.md.
- `wc -l`, plus `rg -n` over the services, storage, core and test sources.
- The Read tool on all seven scoped files in full, plus Composition.scala:305-336, ServiceFixtures.scala:350-514, QueryJobQueue.scala:268-299, ServicesRuntimeConfig.scala:40-119 and the rule lines 463-477 and 546-555, the example YAML's query section, and JdkHttpServerSuite.scala:60-109.
- The hook blocked several commands: `cd`, `sed`, and patterns containing `|`, `(` or `]`. I reran them as plain `rg -e` or Read calls. Nothing that writes was attempted.
TEST RESULTS: Not run: I am read-only and sbt is not on my allowlist. agent-report-15 says `sbt --client check` gave EXIT=0 with 2031 passed, 0 failed, 5 ignored, and that services/test then passed 3 times at 180/180. I have not verified either claim.
VALIDATION RESULTS:

Prior findings:

| # | Status | Evidence |
|---|---|---|
| N1 | RESOLVED, matches the human decision exactly | See the N1 bullets below the table. |
| N2 | RESOLVED as reported, but the fix adds new findings F1 to F3 | Wave deadline: QueryWorker.scala:284. Settles bounded by that deadline on the new pool: 297-308 and 421-431. Hand-off (release) bounded by `last + maxTimeoutMs`: 278 and 316-328. Dead-letter drain parallel and bounded: 338-353. `run()` passes the instant before each stop check: 360-377. Settle pool shut down in close(): 381. |
| N3 | RESOLVED | Wire.scala:210-218 now says query-audit-v2, served only to the recorded principal; v1 audits are never served; the principal is not a field. |

N1 in detail:
- The queryId branch decides visibility first. A foreign or legacy-v1 audit (ReadServices.scala:104-105) and a missing audit (106) both return `EvidenceService.UnknownQuery`.
- That check runs before the citation comparison (107-110) and before the bundle read (114-120).
- `UnknownQuery` is the same value as explain's 404: `ExplainService.NotFound`, ReadServices.scala:135 and 216.
- Lookup by ID alone (93-97) and by bundleId (100) has no principal check, as decided.
- The route passes the principal: Routes.scala:75-81.
- Tests (ReadRoutesSuite):
  - 389-421: same 404 shape as a missing query and as explain's 404; the body contains neither the bundle ID nor the query ID.
  - 423-449: 8 probes from other principals give one 404 shape.
  - 451-483: a legacy v1 audit gives 404 to everybody, and its bundle stays readable by bundleId.
  - 485-500: ID-only and bundleId lookups return the owner's JSON to other principals.
  - 502-563: counting store; another principal's lookup reads only `QA#<queryId>`, and a missing query costs the same reads.
- These tests would fail on the old behaviour and on each mutant in the agent's list (M6 to M8).

Earlier guarantees, re-checked:
- Every job still reaches a terminal state. A settle cut off by the deadline (SETTLE_TIME_LIMIT), a hand-off cut off while stopping (STOPPING) and a dead letter cut off (DEAD_LETTER_TIME_LIMIT) all leave their message unacknowledged. SQS then redrives it, or the dead letter becomes visible again, and the drain settles the job. The drain is bounded by maxTimeoutMs, which is below the visibility timeout it receives with (QueryJobQueue.scala:298).
- Carrier messages (QueryWorker.scala:445-446, 464-466, 484-487, 618-621, 712-715), the stored-answer check (468, 472, 496-508), the fenced progress reporter (79-145, 656-659) and the conditional settle with at most 3 rounds (540-566) are unchanged.
- Parallel dead letters for the same job race only through conditional ledger writes. The loser re-reads the job, sees it terminal, and acknowledges. Each task acknowledges only after its own ledger write.
- The settle pool is created in the constructor and shut down in `close()`. Pool threads are daemon threads. The test worlds never call close(), as before, so idle daemon threads build up in the test JVM; this is negligible.
- Interrupts: a cancelled settle that is interrupted inside a store call returns Busy or throws. Either way the outcome is already recorded as its time-limit reason. ThreadPoolExecutor clears the interrupt flag between tasks.

Specification gate:
1. Routes do not embed retrieval: PASS. The evidence route only adds the principal (Routes.scala:75-81).
2. Error responses carry trace IDs: PASS. The new 404 goes through the pipeline, and ReadRoutesSuite:409-410 asserts requestId and traceId.
3. Health checks expose no secrets: PASS. Health was not touched.
4. Examples match the contract tests: PASS. The only Wire.scala change is the ExplainResponse doc comment (210-218); the explain fixture and WireContractSuite are unchanged.
5. End-to-end evidence-backed answer: PASS. The same-principal queryId lookup still returns 200 (JdkHttpServerSuite:100-101; WireContractSuite:107).

VERDICT: REQUEST_CHANGES
F1 is a major regression introduced by the N2 fix: a configuration that passes core validation can make the worker fail every async job without running it. F2 and F3 are minor.

FINDINGS (verified; severity | file:line | failure input | expected impact | owning agent):

F1. major | QueryWorker.scala:286-287 and 644-646, with 672-678; guard at QueryWorker.scala:45-48; core rule at ServicesRuntimeConfig.scala:105-107 and 473-477; wiring at Composition.scala:321-328 and QueryJobQueue.scala:277 | services: service-engineer; core: domain-engineer
- What changed: a last delivery's job deadline is the wave deadline minus terminalReserveMs. `execute` then subtracts terminalReserveMs again, so the workflow gets maxTimeoutMs - 2*query.timeoutMs minus time already spent. If that is 0 or less, the job is written QUEUED->RUNNING and immediately requeued or FAILED with TIMEOUT, and the workflow never runs.
- Why core does not catch it: core only requires `query.timeoutMs < maxTimeoutMs`, and documents timeoutMs as a single terminal-write reserve (ServicesRuntimeConfig.scala:105-107). WorkerSettings also checks only `terminalReserveMs < maxTimeoutMs`.
- How it applies to every job: `lastReceive` is `receiveCount >= jobMaxReceiveCount`, and maxAttempts is also jobMaxReceiveCount (Composition.scala:327).
- Failure input: a valid config with `query.timeoutMs: 25000`, `maxTimeoutMs: 45000`, `jobMaxReceiveCount: 1`.
- Impact:
  - Every delivery is a last delivery, the budget is 45000 - 50000 < 0, and attempt 1 is not below maxAttempts 1. Every async job ends FAILED TIMEOUT and Bedrock is never called. Before repair-09 the same config gave a 20000 ms budget.
  - With jobMaxReceiveCount >= 2, every last delivery wastes an attempt without running, and the final attempt's last delivery fails.
  - Even with 2*timeoutMs just below maxTimeoutMs, the budget becomes tiny and those jobs time out.
- Tests: none catches this. ServiceFixtures.scala:360 fixes the test queue's maxReceiveCount at 3, while the tests use maxAttempts 1 or 10, a pairing production cannot have. For example, QueryWorkerSuite:228 (`WorkerSettings(1500, 1000, …, 1)`) would get a negative budget under production wiring.
- Fix options:
  - Have core require `2*timeoutMs < maxTimeoutMs` (or an explicit minimum workflow budget), fix the core doc, and mirror the rule in a WorkerSettings `require` so startup fails instead of failing jobs;
  - or apply the second reserve only when it leaves a positive budget;
  - and add a test with jobMaxReceiveCount = maxAttempts = 1.

F2. minor | QueryWorker.scala:292-308 (job outcomes are awaited one by one in wave order, and settling starts only after all of them); claims at 176-178 and 194-197 | service-engineer
- Failure input: concurrency 2, a wave of [A, B], where B is a last delivery and A is not.
  - B ends early, for example Unacked LOST_RACE.
  - A uses its full workflow budget, then its terminal write is slow or hangs. The main thread waits on A until about the wave deadline.
  - `bounded` then starts B's settle at or after the deadline, so it gets SETTLE_TIME_LIMIT or never starts.
- A second effect: when A comes before B in the wave, an overrunning B is cancelled only when it is awaited, so it is not interrupted at its own job deadline either.
- Impact:
  - The documented guarantee that "a job that overran still has that much time to be settled" does not hold.
  - No data is lost. B is redriven, and the drain fails it DELIVERY_EXHAUSTED later (a visibility timeout or more of delay), so the TIMEOUT code is lost.
- Fix options: start each last delivery's settle as soon as its own job ends (for example, chain the settle in the per-message task, or await in completion order), or correct the docs.

F3. minor (documentation drift / behaviour trade-off) | QueryWorker.scala:189-191 versus 278, 316-328 and 424 | service-engineer
- The class doc still promises that a last delivery received while stopping "is handed on as a fresh copy so that a deployment never uses up a job's deliveries". Now no hand-off starts once `last + maxTimeoutMs` has passed.
- Failure input: jobReceiveBatchSize 2, workerConcurrency 1. SIGTERM arrives while wave 1 runs to its deadline, and wave 2 holds a last delivery.
- Also: the first wave when `jobReceiveWaitTimeSeconds*1000 >= maxTimeoutMs`. That is valid, for example wait 20 s with maxTimeoutMs 16000-20000.
- Impact: the message is not handed on (STOPPING), SQS redrives it, and the drain fails the job DELIVERY_EXHAUSTED. The job loses its last run because of a deployment. The agent disclosed only the long-poll case.
- Fix: correct the doc (and any operator documentation), or give hand-offs a separately justified bound.

UNVERIFIED CONCERNS / OBSERVATIONS (not findings):
- `bounded` says "no task starts once the deadline has passed" (QueryWorker.scala:419; also 195). A queued task can still start after the deadline, in the window between cancelling an earlier task (which frees a thread) and awaiting it. That happens when there are more letters than threads, or when threads are held by cancelled tasks that ignore interrupts. It is harmless because the writes are conditional, but the logged outcome (for example DEAD_LETTER_TIME_LIMIT) can disagree with what actually happened (written or acknowledged).
- Production AWS SDK sync calls (Apache client socket reads) generally do not stop on interrupt. A settle or hand-off "interrupted" at the deadline can therefore keep running and write after it, until the SDK times out or the JVM exits after `close()`. The conditional writes make this safe, but the deadline is a reporting bound, not a hard stop. No AWS behaviour was verified.
- Pre-existing, not introduced here: a handler future that never started (pool threads held by cancelled jobs that ignore interrupts) gets JOB_TIME_LIMIT. Its last delivery is then settled with `interrupt = true` (OwnAttemptReasons), even though this worker never ran the attempt.
- The N2 tests contain no explicit elapsed-time assertion, but they still depend on in-memory steps reaching the hung write before a 700 or 1000 ms deadline (`tight`, QueryWorkerSuite:637-638 and 779-824). On a heavily loaded machine `hang.wasInterrupted` could time out. The margin is similar to ones accepted before.
- Minor wording: ReadServices.scala:38 says the evidence route "needs no scope". This means the bundleId/queryId parameter, not the auth scope; the route requires evidence:read.

ASSUMPTIONS:
- The services files are untracked, so I could not separate repair-09 lines from earlier Phase 10 lines. I reviewed the files named in agent-report-15 as a whole.
- In production, maxAttempts and lastReceive are both driven by `query.jobMaxReceiveCount`, as Composition.scala:327 and QueryJobQueue.scala:63-66 and 277 show.
RISKS:
- Until F1 is fixed, config validation accepts settings that silently disable the async path.
- The worker's concurrency design is still intricate. Its correctness rests on conditional ledger writes and the dead-letter redrive more than on the deadlines.
MANUAL ACTION REQUIRED: None from me. The human architect may want to decide whether F1's rule belongs in core (domain-engineer) or only in the worker guard (service-engineer).
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator routes F1 to service-engineer (worker guard or second-reserve logic, plus a test with jobMaxReceiveCount = maxAttempts = 1) and domain-engineer (core rule and doc, if chosen), and F2 and F3 to service-engineer. The owners rerun `sbt check` and report the observed output. Then a focused re-review of F1 to F3, then human ratification.
```
