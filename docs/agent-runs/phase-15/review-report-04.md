# Phase 15 review report 04: code-reviewer on rag-engineer's R6 change (WO-03)

Archived by the orchestrator on 2026-11-19, verbatim from the reviewer's final report.

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 15 review 04 (read-only) of rag-engineer's R6 change (work order docs/agent-runs/phase-15/work-order-03-rag.md, author report docs/agent-runs/phase-15/agent-report-10.md). Scope: the uncommitted modules/rag/** diff, including the untracked ModelCallLimiter.scala and ModelCallLimitSuite.scala.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN (all read-only):
- `git status --porcelain` on tests, modules and prompts
- `git diff --stat` and `git diff` on modules/rag (main and test)
- `cat -n` on ModelCallLimiter.scala and ModelCallLimitSuite.scala
- `sed -n` on ModelPort.scala, CollaborationWorkflow.scala, AwsRuntime.scala, Composition.scala, ServiceProcess.scala, QueryService.scala, QueryWorker.scala, core Audit.scala, scripts/smoke-test.sh and infra/config/scholarchain-config-course.yaml
- `grep -rn` for every StructuredCaller and ModelCallLimiter reference, every `.complete(` call site, every workflow construction path, the stageVersions and answerHash use, and the Bedrock client timeouts
TEST RESULTS: not run (the reviewer is read-only). The author reports `sbt check` passing (exit 0, markTestRun touched). I did not see that run myself, and the full log is not durable.
VALIDATION RESULTS:
- Ownership: clean. Only modules/rag/** changed (8 modified files, 2 new). There are no edits under tests/, prompts/, modules/core or modules/services. tests/adversarial still uses the two-argument constructor and is unedited.
- Limiter core (ModelCallLimiter.scala): correct.
  - Fairness: it uses a fair Semaphore. The fast path is `tryAcquire(0, MILLISECONDS)`, which respects the FIFO queue; an untimed tryAcquire would jump it.
  - Release: the permit is released in `finally` (line 85-89), so success, a returned failure, a thrown exception and an interrupt during the model call all release it.
  - No double release: the fatal-sink path (line 129-131) releases and throws before withPermit increments anything, and nothing else releases on that path.
  - Interrupted while waiting: the InterruptedException propagates with no permit held.
  - Counters: inFlight is decremented before the release, so it can never be seen above the limit. The peak update with accumulateAndGet is race-free.
  - Attempt latency: measured inside the body (ModelPort.scala:775-777), so it excludes the wait.
  - Fail-closed path: NoPermit becomes StructuredFailure with code DEADLINE_EXCEEDED when no attempt ran (otherwise the last attempt's code) and `retriesStoppedByDeadline` set. It goes through the existing synthesis abstention, persisted at CollaborationWorkflow.scala:509-526, so no new error type escapes.
- Coverage: the cap is at the narrowest point every model call passes through. The only `model.complete` call in rag and services main code is ModelPort.scala:776.
- "Per process" is true: exactly one workflow, and so one limiter, per process.
  - Mains.scala has one entry point per service. ServiceProcess.runApi/runWorker each call AwsRuntime.assemble/worker once.
  - engineFor is called once, only for QueryApi (AwsRuntime.scala:79) or the worker (:115). Composition.engine calls CollaborationWorkflow.forErRun once.
  - JobsApi, EvidenceApi, ExplainApi and GraphApi build no workflow.
- Two-argument constructor: not reachable from production. The only main-code construction is CollaborationWorkflow.scala:167, which uses the three-argument constructor with the shared limiter. The two-argument form is used only in tests/adversarial.
- Config: core already rejects values below 1 (ScholarChainConfig.scala:388, `positiveInt`). rag checks again in WorkflowConfig.from and in the limiter's `require`.
- stageVersions and replay: the author's AUDIT_FAILED risk is not supported by the code.
  - QueryAuditRecord.checkAgainst (core Audit.scala:582-664) does not compare stageVersions, and AnswerPolicy.answerHash (Answer.scala:35/189) does not include them. A replay that produces the same answer still returns `WriteOutcome.Unchanged` (CollaborationWorkflow.scala:816-818).
  - A replay with different model output fails AUDIT_FAILED whether or not the version label changed.
  - scripts/smoke-test.sh builds a fresh Idempotency-Key per run (sha, timestamp and PID, line 590). I1 is served from the idempotency store and I2 is refused before the workflow runs. The cycle-1 deploy therefore does not affect I1 or I2. Severity of this risk: none.
- Logging: wait events hold only numbers and fixed tokens (event, policy, outcome, the wait times, the limit, inFlight and the totals). There is no question text, model ID or secret, and a test checks this. Volume is at most one INFO line per contended acquisition, plus a WARN per timeout. That is acceptable.
- Tests: ModelCallLimitSuite would fail if the cap, the release or the deadline bound broke.
  - It includes a control test proving the fake model overlaps calls, and the author's mutation runs (no acquire; release only on success) failed as expected.
  - Timing: lower bounds are met by the timed tryAcquire semantics (at least 150 ms). Upper bounds are generous (5000 ms and 2000 ms). The workflow tests use ManualWorkflowClock, so stage time does not consume the 300 ms deadline. I found no flakiness risk on a slow machine.
  - Gap: no test covers the situation in finding 1 (a retry granted a permit with less time left than the last attempt took) or the one in finding 2 (a permit granted after the deadline).
VERDICT: REQUEST_CHANGES
FINDINGS:
1. major | modules/rag/src/main/scala/scholarchain/rag/workflow/ModelPort.scala:774 (the retry rule is at lines 646-649 and 712)
   - Defect: the permit wait for a retry is bounded by the whole of `remainingMs()`, not by `remainingMs() - lastLatency`. StructuredCaller's retry rule ("never once remainingMs() reports less time left before that deadline than the attempt just made took") is checked in `outOfTime` before the wait, and never re-checked after the wait has used up time. The new wait breaks this documented contract.
   - Failure input, with the course config (deadline 21000 ms, the config's recorded figures of about 1761 ms before synthesis and a 7153 ms first attempt, cap 8 under query-api dependencyConcurrency 16):
     - Attempt 1 returns invalid output with 12086 ms left. Since 12086 >= 7153, the retry is allowed.
     - All 8 permits are busy, and the retry gets one after about 6000 ms, with 6086 ms left, which is less than 7153.
     - The retry is invoked anyway. It holds one of the 8 permits for about 7 s and ends after the deadline.
   - Impact:
     - The paid Bedrock output is discarded: CollaborationWorkflow.scala:534 `case Right(s) if r.overDeadline` abstains, or a second failure abstains anyway.
     - Under the very contention the cap targets, that permit is withheld from callers that could still finish. This lowers goodput and spends quota the cap is meant to protect.
   - Fix: for n > 1, pass `remainingMs().map(_ - <last attempt latency>)` as the wait budget, so a granted permit always leaves at least the last attempt's latency. Add a test with a ManualWorkflowClock-advanced latency and a held permit.
   - Owner: rag-engineer.
2. minor | modules/rag/src/main/scala/scholarchain/rag/workflow/ModelCallLimiter.scala:103-104 together with ModelPort.scala:774-777
   - Defect: `deadlinePassed()` and the remaining time are checked only before the timed `tryAcquire`, never after a waited acquisition. A permit granted at the end of the wait window is used to invoke the model at or after the workflow deadline. Until now the workflow never started synthesis after the deadline (the overDeadline check at CollaborationWorkflow.scala:458).
   - Failure input: remainingMs 300 ms, all permits held, one freed at 299.9 ms. The model is invoked with about 0 ms left, holds the permit for about 9 s (the Bedrock apiCallTimeout is 60 s), and the output is discarded at CollaborationWorkflow.scala:534.
   - Impact: a wasted paid call and a withheld permit. It affects only callers that waited.
   - Fix: after a waited acquisition, re-check `deadlinePassed()` and `remainingMs() > 0` before invoking. If either fails, release the permit and return NoPermit (the TIMED_OUT outcome). Add a test.
   - Owner: rag-engineer.
ASSUMPTIONS:
- WorkflowClock.system and the Semaphore's timed wait both use the JVM monotonic clock, so `remainingMs()` (workflow clock) and `tryAcquire(ms)` (real time) measure the same deadline in production.
- One JVM per ECS task, so "per process" means "per task".
RISKS (not findings):
- The cap is per task, so account-wide synthesis concurrency is 8 x (query-api tasks + worker tasks). autoscaling.tf allows up to 2 tasks per service.
- A first attempt granted a permit with some time left but less than a typical invocation (for example 2 s left against about 9 s calls) is still invoked and discarded. Preventing this would need a viability floor, meaning a new config value owned by domain-engineer. Finding 2 covers only the zero-time case.
- Experiment D results will change, as the author notes. The D manifest and experiments/README.md R6 text belong to experiment-engineer.
- The two-argument StructuredCaller constructor is public in main code. A future main-code caller would silently get an unshared limit of 1. Consider deprecating it, or documenting it as cross-module-test-only.
- Small counter gap: an interrupt during a timed wait increments `waits` without a matching ACQUIRED or TIMED_OUT, so waits can exceed acquired plus timeouts.
- An already-set interrupt flag makes the fast-path `tryAcquire(0, ms)` throw even when a permit is free. ThreadPoolExecutor clears the flag between tasks, so this has no production impact that I could find.
- The author's RISKS claim about replay failing AUDIT_FAILED is wrong in the safe direction (see VALIDATION RESULTS). The archived report needs no code change.
MANUAL ACTION REQUIRED: none from the reviewer. The orchestrator routes findings 1 and 2 to rag-engineer before the C1' commit.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: the orchestrator routes findings 1 and 2 to rag-engineer, and after the repair the reviewer re-reviews it together with the `sbt check` output.
