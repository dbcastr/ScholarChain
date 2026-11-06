# Phase 10 agent report 14: service-engineer (single-flight takeover and flaky tests, repair-08)

Archived verbatim by the orchestrator.

Preface from the agent: I've made the idempotency takeover single-flight and fixed both flaky tests. Both flakes came from real production races, not just test timing, and both races are now fixed in the code. `sbt check` passed with EXIT=0 and 2022 tests, and `services/test` passed 10 times in a row plus 2 runs under parallel load. Nothing is committed and only `modules/services/**` was edited.

```text
STATUS: COMPLETE
OWNER: service-engineer
WORK ORDER: Phase 10, repair-08, services part (fresh context):
 (1) finding 3b, single-flight idempotency takeover in QueryService.resume using storage takeOver;
 (2) make ResilienceSuite:57 and QueryWorkerSuite:130 deterministic by fixing the root cause, then audit the other services suites for wall-clock assertions;
 (3) prove stability with at least 5 consecutive services/test runs.
Only modules/services/** was edited. Nothing committed.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/services/src/test/scala/scholarchain/services/routes/IdempotencyTakeOverSuite.scala (8 tests)

FILES MODIFIED (all under /home/daniel/Projects/ScholarChain/modules/services/src/; the tree is still untracked):
- main/.../app/QueryService.scala:
  - The keyed path is split into keyed -> claimKey -> resume -> takeOver.
  - New private takeOver (single-flight, bounded by the request budget, near-expiry guard).
  - Constructor gains `nanoTime` (default System.nanoTime), passed to RequestBudget.
  - New constants in object QueryService: Reclaims = 1, Conflict, InProgress.
  - Class doc updated.
- main/.../app/Idempotency.scala: Stamps.at(epochMillis) and Stamps.millis(ts); ageMs now uses millis.
- main/.../resilience/Resilience.scala: Bulkhead admission rewritten (semaphore; see item 2a); new `available`.
- main/.../worker/QueryWorker.scala:
  - ProgressReporter is fenced when `finish` is called.
  - execute uses `ownWrite`: after a late progress write it re-reads once and retries.
  - requeue takes the `ownWrite` writer.
- test/.../ServiceFixtures.scala:
  - New MonoClock (a monotonic clock a test can move forward).
  - SlowDynamo.around: a hook that wraps every write.
  - QueryWorld gains `mono` and passes it to QueryService; `settings` is now a val.
  - FakeEngine.onStored hook; jobOf/idempotencyOf item decoders.
- test/.../resilience/ResilienceSuite.scala, worker/QueryWorkerSuite.scala, routes/QueryRoutesSuite.scala, routes/JobsRoutesSuite.scala, ops/HealthSuite.scala, runtime/CompositionSuite.scala.

COMMANDS RUN (one sbt JVM throughout, `sbt --client` only):
- An sbt server for this project was already running; it was started by the format hook after my first edit. I reused it.
- `services/compile` [success].
- `services/Test/compile` [success].
- `services/test`: first run 170 total, 3 failed. That was my test bug (default 5 s settings with a 30 s request body); fixed.
- `services/testOnly` on IdempotencyTakeOverSuite and QueryWorkerSuite: passed 39.
- Mutation check: `python3 -I <scratchpad>/mut08/mutate.py`. It applies one mutant, runs testOnly on the matching suite, then restores the file. All 11 mutants killed. M11 was re-run twice more and was killed both times (3/3).
  - Afterwards `sha256sum -c` printed OK for QueryService.scala, QueryWorker.scala and Resilience.scala, and no .orig-mut file remains.
- `services/scalafmtAll; services/Test/scalafmtAll; services/test`: reformatted 5 sources; Passed: Total 171. Main checksums were unchanged by the reformat.
- `sbt --client check`: EXIT=0. Full log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/be43b2bc-ca98-439e-83e8-a11a2d0d68e3/scratchpad/repair08-check.log
- `services/test` 10 times in a row, then `all core/test storage/test rag/test services/test` twice (loaded).
- `sbt --client shutdown` printed "[info] disconnected". `pgrep -af java` then found nothing ("no sbt JVM running").

TEST RESULTS (`sbt --client check`, exact observed lines):
  [info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
  [info] checkBuildPolicy: OK (13 projects; policy self-test, module graph, services test-fixture edges (no test artifacts on services Compile/Runtime/assembly), Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
  [info] Passed: Total 361, Failed 0, Errors 0, Passed 361
  [info] Passed: Total 361, Failed 0, Errors 0, Passed 361
  [info] Passed: Total 130, Failed 0, Errors 0, Passed 130
  [info] Passed: Total 171, Failed 0, Errors 0, Passed 171
  [info] Passed: Total 381, Failed 0, Errors 0, Passed 381, Ignored 2
  [info] Passed: Total 260, Failed 0, Errors 0, Passed 260, Ignored 3
  [info] Passed: Total 101, Failed 0, Errors 0, Passed 101
  [info] Passed: Total 119, Failed 0, Errors 0, Passed 119
  [info] Passed: Total 135, Failed 0, Errors 0, Passed 135
  [info] Passed: Total 3, Failed 0, Errors 0, Passed 3
  [info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
  [success] elapsed time: 554 s (0:09:14.0)
  EXIT=0
- Totals: 2022 passed (was 2008), 0 failed, 5 ignored (the opt-in AWS suites).
- Services went from 157 to 171 tests:
  - IdempotencyTakeOverSuite: 8 (new).
  - ResilienceSuite: 6 -> 8.
  - HealthSuite: 9 -> 10.
  - QueryWorkerSuite: 28 -> 31.
  - All other suites unchanged.

Stability (item 3), exact result lines, run sequentially in the same JVM:
  run 1: rc=0 [info] Passed: Total 171, Failed 0, Errors 0, Passed 171
  run 2: rc=0 [info] Passed: Total 171, Failed 0, Errors 0, Passed 171
  run 3: rc=0 [info] Passed: Total 171, Failed 0, Errors 0, Passed 171
  run 4: rc=0 [info] Passed: Total 171, Failed 0, Errors 0, Passed 171
  run 5: rc=0 [info] Passed: Total 171, Failed 0, Errors 0, Passed 171
  run 6: rc=0 [info] Passed: Total 171, Failed 0, Errors 0, Passed 171
  run 7: rc=0 [info] Passed: Total 171, Failed 0, Errors 0, Passed 171
  run 8: rc=0 [info] Passed: Total 171, Failed 0, Errors 0, Passed 171
  run 9: rc=0 [info] Passed: Total 171, Failed 0, Errors 0, Passed 171
  run 10: rc=0 [info] Passed: Total 171, Failed 0, Errors 0, Passed 171
  - The loop's shell exit code was 1. That came from the trailing `[ -n "$x" ] &&` test being false after the last run, not from sbt; every run's rc was 0.
  - Loaded runs 1 and 2 (`all core/test storage/test rag/test services/test`) were each rc=0. Each printed 361, 171, 381 (Ignored 2) and 260 (Ignored 3) passed with 0 failed, then [success] in 39 s and 37 s.

VALIDATION RESULTS:
- Mutation check: 11 of 11 killed.
  - M1, the old behaviour (rerun the stale record with no takeover): 6 failures in IdempotencyTakeOverSuite.
  - M2, ownership inferred from Existing(r) == next: killed by the concurrent-race test.
  - M3, no near-expiry guard: killed by the near-expiry test.
  - M4, a NOT_FOUND takeover returns an error instead of a fresh claim: killed by the expired-during-takeover test.
  - M5, takeover not bounded by the request budget: killed by "no takeover is written once the request budget is used up".
  - M6, a lost takeover to a COMPLETED record answers 409 instead of replaying: killed by the loser-replays test.
  - M7, reporter not fenced: killed by the fence test.
  - M8, no re-read retry after a late progress write: killed by the late-progress test.
  - M9, retry ignores the attempt: killed by the "another worker" test (attempt 2 variant).
  - M10, an abandoned bulkhead slot is not released: killed by the abandoned-slot test.
  - M11, the old SynchronousQueue bulkhead: killed by the sequential-admission test, 3 of 3 runs.
- scalafmt check passes and checkBuildPolicy is OK. No dependency or build change.

ROUTE TABLE AND STATUS MAPPING (changes only; everything else as in agent-report-11):
- POST /v1/query with a SYNC Idempotency-Key whose record is IN_PROGRESS, has no stored answer, and is past inProgressWindowMs:
  - The request takes the record over with storage `takeOver`. The winner runs the workflow under the original query ID, completes the taken record, and returns 200.
  - A concurrent loser gets 409 IDEMPOTENCY_IN_PROGRESS (retryable, Retry-After). If the winner has already completed, the loser gets 200 with Idempotent-Replayed instead.
  - If the takeover finds the key now held by a record with a different body (the key was re-claimed after expiry): 409 IDEMPOTENCY_CONFLICT.
  - If the record has less than inProgressWindowMs of life left: 409 IDEMPOTENCY_IN_PROGRESS until it expires. After that the key is claimed afresh, which means a new query ID.
  - If the record is gone (absent or expired) at takeover time: a fresh claim with a new query ID, at most once per request. If it is gone twice: 502 DEPENDENCY_FAILED (retryable).
  - If the request budget is used up before or during the takeover: 504 TIMEOUT.
- No route, path or wire change. No change to the other services' status codes.

TIMEOUT POLICY (changes):
- query-api: the takeover call gets min(query.timeoutMs, what remains of RequestBudget). If nothing remains, the request is 504 and no takeover is written. The workflow then gets what remains after the takeover. The whole request is still bounded by query.maxTimeoutMs.
- Staleness and the takeover's createdAt come from one wall-clock reading (the same Clock as the window). The record's TTL is never extended.
- Bulkhead: admission is a semaphore of maxConcurrent + maxQueued slots (the same total as before). A slot is free again as soon as its call has returned its value. A timed-out task that ignores its interrupt still keeps its slot.
- Worker: no bound changed. After the reporter wait (terminalReserveMs/2) times out, the attempt's own terminal or requeue write may make one extra re-read and write, still inside the job's maxTimeoutMs.

AUTHENTICATION METHOD: unchanged.

PER-ITEM TABLE (item -> change -> test(s) -> status):
1. Single-flight takeover (finding 3b) — DONE
   - Change: resume (SYNC, IN_PROGRESS, past the window) calls takeOver(stale, stale.copy(createdAt = now)). The outcomes are:
     - Claimed: run under the taken record, then complete(taken).
     - Existing(r): r is re-evaluated once, with no second takeover: COMPLETED replays, IN_PROGRESS is 409, another body is 409 CONFLICT. Ownership is never taken from r == next.
     - NOT_FOUND: a fresh claim.
   - Tests (IdempotencyTakeOverSuite):
     - "two concurrent same-key retries after the window run the workflow exactly once: the loser gets 409, then the replay": real threads, a CyclicBarrier on both takeover writes, identical proposals, 10 rounds. Old code: both run.
     - "a loser that finds the taken record already completed replays its answer".
     - "the old holder's completion after being taken over does not overwrite the new holder's record".
     - "a takeover that finds the record expired in the meantime claims the key afresh: a new query ID, one run".
1b. Storage's optional hardening (skip a takeover when expiresAt - now < inProgressWindowMs) — ADOPTED
   - Reason: without it, a takeover in a record's last moments can outlive the record. A fresh claim after expiry would then run the workflow a second time, which is exactly the duplicate that finding 3b is about.
   - Cost: up to one window of 409 (about maxTimeoutMs + storeTimeoutMs), and only in the last window of a record that lives at least an hour.
   - Test: "a stale record with less than the in-progress window of life left is not taken over: 409 until it expires, then a fresh claim", which also checks that exactly one window of life left is enough for a takeover.
1c. The budget bounds the takeover — DONE
   - Tests:
     - "the whole-request budget bounds the takeover": a slow takeover gives 504, the workflow does not run, and the retry gets 409.
     - "no takeover is written once the request budget is used up before it".
1d. ASYNC keyed records — EXPLAINED, plus a test
   - No takeover is needed. An ASYNC request holds nothing while it runs: each step is idempotent (put-if-absent job create under the record's job ID, enqueue, complete), and the worker's conditional ledger transitions decide who runs the job.
   - Test: "ASYNC keyed records need no takeover: concurrent same-key retries of an unfinished submission make one job, run once".
2a. ResilienceSuite:57 — ROOT CAUSE WAS A PRODUCTION RACE, now fixed
   - Cause: with maxQueued = 0 the pool used a SynchronousQueue. A call made right after the previous call returned was Rejected whenever the pool thread had not yet gone back to the hand-off queue.
   - It affects the query worker (its workflow bulkhead is created with maxQueued 0): a job starting just after a previous wave could get a spurious WORKER_FAILED and be requeued. It also affects any dependency configured with dependencyQueue 0, which would get a spurious 503 OVERLOADED.
   - Fix: semaphore admission (see TIMEOUT POLICY).
   - Tests:
     - "a call made after the previous call returned is never rejected": 20000 sequential calls, 0 rejected. It killed the old code 3 of 3 times.
     - "a call that times out while still waiting for a worker gives its slot back and never runs".
     - Line 57 now uses a task that can only end by being interrupted. The assertion is unchanged.
2b. QueryWorkerSuite:130 — ROOT CAUSE WAS A PRODUCTION RACE, now fixed
   - Cause: under load, `ProgressReporter.finish` timed out because its updater was not yet scheduled or its write was still in flight. The worker re-read the job, then the reporter's progress write landed. The worker's conditional terminal write then lost with CONDITION_FAILED and reported TERMINAL_WRITE_FAILED, so the job stayed RUNNING until redelivery and a takeover.
   - agent-report-13 called this "ran out of its time reservation". That was not the cause: nothing on the terminal path checks time.
   - Fix:
     - The reporter is fenced at `finish`, so no write starts after it. The terminal write carries the last stage.
     - If the reporter's last write was still in flight, a CONDITION_FAILED is re-read once and retried, but only when the job is still RUNNING under this attempt.
   - Tests:
     - "a progress write that lands after the worker re-read the job never fails its terminal or requeue write": the FAILED, SUCCEEDED and requeue paths, driven by latches.
     - "a job changed by another worker is not overwritten by the retry": both the SUCCEEDED variant and the attempt-2 takeover variant.
     - "a fenced progress reporter starts no write after finish".
     - The original test is unchanged.
2c. Audit of the other services suites — DONE
   - Wall-clock waits replaced by deterministic synchronisation:
     - QueryWorker "coalesced": was a 150 ms write plus "loop < 100 ms". Now the first write is held until all stages are reported, and the assertion is 3 <= puts <= 4 (it was < 12).
     - "listener never blocks": was "1000 calls < 200 ms". Now a stuck write plus a hang detector.
     - The TIMEOUT settle test flagged in agent-report-11: was a 1200 ms sleep against an 800 ms bound, raced by a late progress write. Now the worker's own FAILED write is held until the job bound interrupts it, and the fencing removes the late-progress race.
     - The worker shutdown drain test and the CompositionSuite graceful drain: were sleeps raced against the drain. Now latches plus thread-state or DRAINING checks.
     - QueryRoutes budget test: was a 600 ms sleep and "ms < 1750". Now uses the injected MonoClock and tells the outcomes apart by status code. A claim that spends the whole budget gives 504 with 0 workflow runs.
     - QueryRoutes 504 test: the workflow can now end only by being interrupted.
     - ResilienceSuite: sleeps replaced by blocking until interrupted.
     - HealthSuite:
       - Hanging probes now block on a latch.
       - Parallelism is proven by a three-way rendezvous (UP only if all probes run at once).
       - JobsRoutes stage visibility now waits on the actual write.
   - Real-time bounds kept, because they are the property being tested; margins widened without weakening them:
     - QueryWorker whole-handling: the reserve is now 1000 ms out of 1500 ms; the assertion stays < maxTimeoutMs + 400.
     - HealthSuite whole-round: probe timeout 1000 ms, assertion < 2500 ms. A per-probe bound would take at least 3000 ms, so the test still tells them apart.
     - HealthSuite throws/hangs: < 5000 ms against a 500 ms probe limit.
   - Left unchanged, with reasons:
     - HealthSuite single-flight `Thread.sleep(200)`: its assertions hold for every interleaving.
     - HealthSuite refresh loop: it waits for a condition (up to 5 s); it does not assert a time.
     - JdkHttpServer admission `get(3 s)`: the 503 answers are immediate.
3. Stability — DONE: 10 sequential runs at 171/171, 2 loaded runs green, and sbt check green.

ASSUMPTIONS:
- On Existing(r) after a lost takeover, I also check the request body (409 CONFLICT). The work order only listed COMPLETED and IN_PROGRESS, but a record re-claimed after expiry by another body is possible.
- A second NOT_FOUND within one request is 502 DEPENDENCY_FAILED (retryable). This matches how storage's claim treats a repeated expiry race (TRANSIENT).

RISKS:
- Pre-existing and unchanged: an old holder whose thread ignores interrupts could still store an answer while the new holder reruns. rag then fails one of them closed with AUDIT_FAILED; nothing unaudited is served.
- Against the old code, the bulkhead regression test can only catch the race probabilistically (3 of 3 kills observed). Against the new code it cannot fail, because of how admission now works.
- Three bounded real-time assertions remain (listed in 2c), each with a margin of 1 s or more.
- No AWS behaviour was verified; sbt check is offline.

MANUAL ACTION REQUIRED: None.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: API tests, sbt check, code review (code-reviewer re-review of the whole Phase 10 diff), then human ratification.
```
