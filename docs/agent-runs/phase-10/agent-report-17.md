# Phase 10 agent report 17: service-engineer (F1–F3, repair-10)

Archived verbatim by the orchestrator.

## Summary

F1, F2, F3 and both reviewer observations are fixed, and nothing is blocked.
- `sbt --client check` passed: EXIT=0, 2042 passed, 0 failed, 5 ignored.
- `services/test` then passed 3 more times in a row at 187/187.
- I mutation-checked F1 and F2: all 8 mutants were killed.
- I edited only files under `modules/services/**`. Nothing is committed.

```text
STATUS: COMPLETE
OWNER: service-engineer
WORK ORDER: Phase 10 repair-10. Covers review-report-03 F1 (worker guard and tests), F2, F3, and the observations (the `bounded` start claim and the ReadServices "needs no scope" wording). Fresh context, modules/services/** only, no commit.

FILES CREATED: none. modules/services/src is still untracked.

FILES MODIFIED (all under /home/daniel/Projects/ScholarChain/modules/services/src/):
main/scala/scholarchain/services/worker/QueryWorker.scala
- F1: WorkerSettings guard and docs.
- F2: runWave restructured.
- Observation: QueryWorker.startBy, plus the helpers launch, collect, outcomeOf and submit(onDone).
- F3: class doc.
main/scala/scholarchain/services/runtime/Composition.scala
- workerSettings now also passes operations.synchronousDeadlineMs, and has a doc.
main/scala/scholarchain/services/runtime/ServiceProcess.scala
- F3: WorkerRunner doc.
main/scala/scholarchain/services/app/ReadServices.scala
- Wording fix.
test/scala/scholarchain/services/ServiceFixtures.scala
- JobStores(clock, maxReceiveCount) and `withJobMaxReceiveCount`.
- AsyncWorld wires the queue's jobMaxReceiveCount from settings.maxAttempts.
- DefaultWorkerSettings is now (5000, 1000, 2, 5, 0, 3, 2000).
test/scala/scholarchain/services/worker/QueryWorkerSuite.scala
- 6 new tests; settings that broke the guard are fixed; stoppingWorker uses w.jobs.config.
test/scala/scholarchain/services/runtime/CompositionSuite.scala
- 1 new test; the expected settings now include 15000.

COMMANDS RUN (one sbt server, already running, through `sbt --client` only):
- `services/Test/compile`: success.
- `services/testOnly QueryWorkerSuite CompositionSuite`:
  - First run: 1 failure. A sample in my own test, (6001, 3000), gives a budget of 1, which equals the 1 ms deadline. I changed it to (6002, 3000).
  - Rerun: Passed: Total 41.
- Mutation check: `python3 -I <scratchpad>/mut10/mutate.py`. It applies one mutant at a time, runs testOnly, then restores the file. Afterwards `sha256sum -c` printed OK for QueryWorker.scala, Composition.scala and ServiceFixtures.scala, and no *.orig-mut file was left.
- `services/scalafmtAll; services/Test/scalafmtAll`: "Reformatted 2 Scala sources" twice. My scripted edits had bypassed the format hook.
- `sbt --client check`: EXIT=0. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/be43b2bc-ca98-439e-83e8-a11a2d0d68e3/scratchpad/check10.log
- `services/test` 3 times. Logs: the same scratchpad, svc1.log to svc3.log.
- `sbt --client shutdown` printed "[info] disconnected". `ps -eo comm | grep -cx java` then printed 0, and pgrep found no sbt-launch or sbtn process.

TEST RESULTS (sbt --client check, exact observed lines):
  [info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
  [info] checkBuildPolicy: OK (13 projects; policy self-test, module graph, services test-fixture edges (no test artifacts on services Compile/Runtime/assembly), Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
  [info] Passed: Total 363, Failed 0, Errors 0, Passed 363
  [info] Passed: Total 363, Failed 0, Errors 0, Passed 363
  [info] Passed: Total 130, Failed 0, Errors 0, Passed 130
  [info] Passed: Total 381, Failed 0, Errors 0, Passed 381, Ignored 2
  [info] Passed: Total 187, Failed 0, Errors 0, Passed 187
  [info] Passed: Total 260, Failed 0, Errors 0, Passed 260, Ignored 3
  [info] Passed: Total 101, Failed 0, Errors 0, Passed 101
  [info] Passed: Total 135, Failed 0, Errors 0, Passed 135
  [info] Passed: Total 119, Failed 0, Errors 0, Passed 119
  [info] Passed: Total 3, Failed 0, Errors 0, Passed 3
  [info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
  [success] elapsed time: 406 s (0:06:46.0)
  EXIT=0
- Totals: 2042 passed (was 2035 after agent-report-16), 0 failed, 5 ignored (the opt-in AWS suites).
- Services went from 180 to 187 tests: QueryWorkerSuite 35 -> 41, CompositionSuite 9 -> 10.

Repeated services runs (exact lines; sbt-exit=0 each time):
  run 1: [info] Passed: Total 187, Failed 0, Errors 0, Passed 187  [success] elapsed time: 14 s
  run 2: [info] Passed: Total 187, Failed 0, Errors 0, Passed 187  [success] elapsed time: 14 s
  run 3: [info] Passed: Total 187, Failed 0, Errors 0, Passed 187  [success] elapsed time: 14 s

VALIDATION RESULTS: 8 of 8 mutants killed (details in the per-finding table). scalafmt check passes and checkBuildPolicy is OK. No build, dependency, wire or route change.

ROUTE TABLE AND STATUS MAPPING: unchanged. Only a doc comment in ReadServices changed.

TIMEOUT POLICY (changes, query worker):
WorkerSettings now has a 7th field, workflowDeadlineMs (operations.synchronousDeadlineMs). Construction mirrors core:
- Rule 1: lastDeliveryWorkflowBudgetMs > 0, which is core's 2*timeoutMs < maxTimeoutMs.
- Rule 2: lastDeliveryWorkflowBudgetMs > workflowDeadlineMs, which is core's checkOperations rule.
- The budget is computed by core's own formula, ServicesRuntimeConfig.lastDeliveryWorkflowBudgetMs.
- All time values must be within 1..Int.MaxValue.
- Composition.workerSettings returns Left("servicesRuntime.query: ..."), so Composition.worker and AwsRuntime.worker fail and the process exits 1 at startup. Jobs are never run with a bad budget.

Waves (F2):
- Each job runs under its own deadline: the wave deadline, or wave deadline - terminalReserveMs for a last delivery.
- The calling thread waits for whichever comes first: a job ending (a completion queue fed by FutureTask.done), or the earliest pending job deadline, where that job is cancelled and interrupted.
- Outcomes are therefore decided in the order jobs end, not wave order. A last delivery left unacknowledged starts settling at that moment and runs until the wave deadline, so every last delivery has at least terminalReserveMs to be settled.
- Settles are collected at the wave deadline (SETTLE_TIME_LIMIT if cut off).
- A job whose deadline passes just after it ended keeps its real outcome, because cancel() returns false.

Every bounded task now starts through QueryWorker.startBy (jobs, settles, hand-offs, dead letters). A task that reaches its thread after its deadline does nothing and returns its time-limit outcome. The `bounded` doc is now true.

Stop-time hand-off (F3, documented, behaviour unchanged): it is best effort inside the same maxTimeoutMs stop bound (details in the F3 row).

AUTHENTICATION METHOD: unchanged (bearer API keys).

PER-FINDING TABLE (finding -> change -> tests -> status):

F1, major: a valid config could fail every async job without running it -> DONE
- Guard: WorkerSettings mirrors both core rules (exact messages cite the core rules), Composition feeds it synchronousDeadlineMs, and the WorkerSettings docs cite core.
- Test wiring now matches production:
  - JobStores builds both the redrive policy and the QueryJobQueue bounds from one jobMaxReceiveCount (a config copy).
  - AsyncWorld passes settings.maxAttempts as that value.
  - stoppingWorker uses the same config.
- Settings that broke the guard, fixed without weakening the tests:
  - QueryWorkerSuite "each job's whole handling..." is now (3000, 800, ..., 1, 1000). It now also asserts that engine.calls == 1 and elapsed >= workflowDeadlineMs. With production wiring, the old (1500, 1000, ..., 1) passed without ever running the workflow.
  - The "last delivery that overruns" test is now (2000, 500, ..., 3, 500), and `tight` is now (1000, 300, c, 5, 0, 3, 200). These tests had used maxAttempts 10 with the queue fixed at 3 receives, a pairing production cannot have. Their last delivery is still receive 3.
- New tests:
  - QueryWorkerSuite "an invalid WorkerSettings is rejected at construction ...":
    - The reviewer's (45000, 25000, ..., 1, 15000) is rejected, and the message contains "would get -5000 ms".
    - Exact boundaries: 22500 rejected, 22499 accepted; a budget of 15000 against a 15000 deadline rejected; 45001 and 14999 accepted; deadline 39000 rejected, 38999 accepted.
    - Range checks, equality with core's helper, and copy() is checked too.
  - QueryWorkerSuite "jobMaxReceiveCount = maxAttempts = 1, wired as in production":
    - Settings come from Composition.workerSettings(config with jobMaxReceiveCount 1).
    - The job runs the workflow and SUCCEEDS; the Jobs API shows SUCCEEDED and /result gives 200.
    - Receive 1 is shown to be the last delivery: a failed claim is settled at once as FAILED DELIVERY_EXHAUSTED.
    - A retryable failure FAILS as AUDIT_FAILED after running, not TIMEOUT.
  - QueryWorkerSuite "a last delivery's workflow gets the whole workflow deadline": (3000, 500, 1, 5, 0, 1, 1500), and a workflow sleeping the full 1500 ms SUCCEEDS.
  - CompositionSuite "the worker refuses to start ...": the reviewer's config makes Composition.worker return Left; there are also boundaries on the cross rule and on the deadline.
- Mutants killed:
  - M1, no rule-1 guard: 2 tests failed.
  - M2, no rule-2 guard: 2 failed.
  - M3, Composition passes 1 instead of the deadline: 2 failed.
  - M4, a third reserve taken off a last delivery's workflow: 2 failed (the TIMEOUT test and the whole-deadline test).
  - M8, fixture queue fixed at 3 receives again (the old pairing): 1 failed.

F2, minor: settles started only after all jobs, and an overrun was cancelled only when awaited -> DONE
- Change: the runWave event loop described under TIMEOUT POLICY.
- Tests (deterministic latches; no wall-clock assertions). Job B is a last delivery (receive 3 of 3) and job A a first delivery, in one wave of 2. A's SUCCEEDED write blocks until B's settle has written FAILED.
  - "a last delivery that ends early is settled at once, while a slower job of its wave is still running": B's claim fails, giving LEDGER_WRITE_FAILED. Result: A saw the settle, A Succeeded, B Failed DELIVERY_EXHAUSTED.
  - "an overrunning last delivery is interrupted at its own job deadline and settled within its window ...": B's claim hangs until interrupted at B's job deadline (2000 ms of a 3000 ms wave). Result: the interrupt happened and the hung thread exited, A saw the settle, A Succeeded, B Failed TIMEOUT.
- Mutants killed:
  - M5, settles launched only after every job ended (the old behaviour): both tests failed.
  - M6, an overrunning job cancelled only at the wave deadline: the overrun test and the existing "last delivery that overruns" test failed.

F3, minor: the doc promised a stop-time hand-off -> DONE (doc corrected; no new bound)
- Change: the QueryWorker class doc and the WorkerRunner doc now say the hand-off is best effort inside the maxTimeoutMs stop bound. If it does not start in time, is cut off, or fails, the message is left STOPPING. SQS then redrives it and the drain FAILS the job DELIVERY_EXHAUSTED (retryable, visible through the Jobs API), so the job loses its last run.
- Both of the reviewer's cases are named:
  1. A later wave of the same receive (receiveBatchSize > concurrency) behind a wave that runs to its deadline.
  2. A receive returning once maxTimeoutMs has passed since the instant before it, for example a long poll with receiveWaitSeconds*1000 >= maxTimeoutMs, which core allows.
- Why I did not give hand-offs a separate bound: core's drain rule budgets exactly maxTimeoutMs after the last instant stop was seen unset. A longer hand-off would outlast http.drainSeconds, so close() or ECS SIGKILL could cut it mid-send anyway. A justified extra bound would need a new core drain rule (domain-engineer) and an ECS stopTimeout change (infra-engineer).
- Tests: documentation only. The existing STOPPING and hand-off tests are unchanged and pass.

Observation, `bounded` "no task starts once the deadline has passed" -> DONE (now true)
- Change: QueryWorker.startBy wraps every bounded task.
- Test: "a bounded task that reaches its thread after its deadline does nothing" (a unit test of startBy).
- Mutant M7, no start check: killed.
- I also added a doc note that interruption is cooperative: SDK calls that ignore interrupts can still write after a deadline, and those writes are conditional.

Observation, ReadServices.scala:38 "needs no scope" -> DONE
- The doc now says route scope evidence:read, and that "given only the evidence ID, with no bundleId or queryId parameter" the item comes from the evidence index.

ASSUMPTIONS:
- The worker's workflow deadline is operations.synchronousDeadlineMs, as agent-report-16 and WorkflowConfig.scala:265 state.
- Long values above Int.MaxValue are rejected, because core can never produce them (it allows 1..300000). That lets the guard call core's Int formula exactly.

RISKS:
Two new tests still depend on timing margins (the F2 tests themselves use latches):
- The whole-deadline test has about 490 ms of headroom: a 2000 ms budget minus in-memory ledger time, against a 1500 ms sleep.
- The F2 overrun test needs B's settle and A's finish within the 1000 ms settle window.
- Both margins are in line with ones accepted before. They passed in 1 check plus 3 runs, and once more in each mutation run where they were not the mutation target.
Other risks:
- The startBy test exercises the helper directly. The thread-scheduling race it protects against cannot be reproduced deterministically without injecting a clock.
- Still open from before, unchanged: a job task that never started (pool threads held by cancelled tasks that ignore interrupts) gets JOB_TIME_LIMIT. Its last delivery is then settled with interrupt = true.
- Operator documentation under docs/** (documentation-engineer) may need the best-effort hand-off caveat from F3.
- No AWS behaviour was verified; sbt check is offline.

MANUAL ACTION REQUIRED: None. Please note at the human gate that F3 was resolved by correcting the docs, not by adding a hand-off bound (rationale above).
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: API tests, sbt check, code review (focused code-reviewer re-review of F1 to F3), then human ratification.
```
