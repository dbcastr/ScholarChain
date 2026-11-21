# Phase 15 agent report 10: rag-engineer, WO-03 (enforce operations.maxConcurrentLlmCalls, R6)

Archived by the orchestrator on 2026-11-19, verbatim from the agent's final report.

STATUS: COMPLETE
OWNER: rag-engineer
WORK ORDER: docs/agent-runs/phase-15/work-order-03-rag.md (Phase 15, R6: enforce operations.maxConcurrentLlmCalls)

Summary: the runtime now enforces `operations.maxConcurrentLlmCalls` as a per-process cap on model invocations. A call that cannot get a slot (permit) before the workflow deadline ends as the existing DEADLINE_EXCEEDED abstention, and no new error type was added. Every wait is counted and logged as numbers only. No core, services, prompt or model-ID change was needed. `sbt check` passed.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/workflow/ModelCallLimiter.scala
  - New limiter, policy label `model-call-limit-v1`. It uses a fair semaphore with one permit per invocation.
  - It counts calls in flight, the peak, permits granted, waits, timeouts, total wait time and longest wait.
  - Each wait produces an event with numbers and a fixed outcome only (ACQUIRED or TIMED_OUT). The default sink writes one JSON line through SLF4J: INFO when the wait got a permit, WARN when it timed out.
- /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/workflow/ModelCallLimitSuite.scala (17 tests)

FILES MODIFIED:
- modules/rag/src/main/scala/scholarchain/rag/workflow/ModelPort.scala
  - `StructuredCaller` takes a `ModelCallLimiter`. Each `model.complete` call holds one permit for exactly its own duration, released in a `finally`.
  - The wait is limited by `remainingMs()`. When that is unknown, it waits in 50 ms slices only until `deadlinePassed()` holds.
  - A recorded attempt's latency now excludes the wait for a permit.
  - If no permit comes in time: no invocation is made, no attempt is recorded, and `retriesStoppedByDeadline=true`. The reason reads "DEADLINE_EXCEEDED: no model permit for attempt n within X ms (maxConcurrentLlmCalls N, ...)".
  - The code is DEADLINE_EXCEEDED when no attempt ran; otherwise it keeps the last attempt's code, as for any retry the deadline stops.
  - I added a two-argument constructor that gives the caller its own limit of 1. The reason: tests/adversarial (test-engineer's) calls `new StructuredCaller(model, clock)`, and the first `sbt check` failed to compile there. This keeps those files unchanged and never runs unbounded.
- modules/rag/src/main/scala/scholarchain/rag/workflow/WorkflowConfig.scala: new field `maxConcurrentModelCalls`, read from `operations.maxConcurrentLlmCalls` and checked again to be >= 1.
- modules/rag/src/main/scala/scholarchain/rag/workflow/CollaborationWorkflow.scala
  - New public `val modelCallLimiter`, sized from the config and passed to the synthesis caller.
  - `ModelCallLimiter.Version` is added to `stageVersions`, so every audit record names the policy.
- Test call sites now pass an explicit limiter: modules/rag/src/test/scala/scholarchain/rag/workflow/{ReplyShapeSuite,FieldNameSuite,ModelOutputSuite,OutputSizeSuite}.scala and modules/rag/src/test/scala/scholarchain/rag/integration/SynthesisSmokeSuite.scala (import added).

Design choices (from the work order):
- **Where the cap sits:** inside `StructuredCaller`, around `model.complete`. Every model call goes through it, and it is the only place that knows both the deadline and when the invocation starts and ends. A wrapper around `ModelClient` would not know the deadline. Putting it in `AnswerSynthesisAgent` would miss any other future user of `StructuredCaller`.
- **Per process:** services build one workflow per process. `AwsRuntime.engineFor` calls `Composition.engine` once, and query-api and the worker are separate entry points in Mains.scala. The workflow owns exactly one limiter. Services already pass `ScholarChainConfig` to `WorkflowConfig.from`, so services need no change (no BLOCKED-ON).
- **Validation:** core already rejects values below 1 (`positiveInt`, ScholarChainConfig.scala:33/388). rag checks again in `WorkflowConfig.from` and in the `ModelCallLimiter` constructor. Core needs no change (no BLOCKED-ON).
- **Titan embeddings are not covered.** The key is named "LlmCalls", and `models` lists `embeddingModel` separately from the synthesis and verification models. Batch embedding has its own cap (`embeddingWorker.concurrency`). A query makes exactly one embedding call before synthesis, so that is already capped by query concurrency.
- **Cancellation:** an interrupt while waiting is passed on as `InterruptedException` with no permit held. An interrupt during the model call is passed on and the permit is released. If the event sink fails with a fatal error after a permit was granted, the permit is released before the error is passed on.

COMMANDS RUN:
- Read-only inspection with grep, sed -n and Read (rag, core config, services composition, phase-15 docs).
- `sbt -batch "rag/testOnly scholarchain.rag.workflow.ModelCallLimitSuite"`, several times:
  - first run: compile error (an unused Long value), fixed;
  - next run: 1 test failed because my expected permit count was wrong (5 instead of 6), fixed;
  - final run: 17/17 passed.
- Two mutation runs, both reverted afterwards:
  - (a) skip acquiring the permit: 10 of 15 tests failed;
  - (b) release only on success, not in `finally`: 2 tests failed (the release-on-failure and release-on-cancel tests).
- `sbt -batch fmt` (reformatted only modules/rag files).
- `sbt check`, first run: FAILED with exit 1. tests/adversarial still used the two-argument constructor, fixed by the compatibility constructor.
- `sbt check`, second run: PASSED with exit 0.
- The guard refused two python3 heredoc edit commands as false positives: one matched the text "deploy", one a `s"${...}"` string. I did not retry variants and used the Edit tool instead.

TEST RESULTS (second `sbt check`, run after all edits; log is 848 lines, 0 `[error]` lines). Verbatim excerpts:
```
[info] Passed: Total 381, Failed 0, Errors 0, Passed 381
[info] Passed: Total 381, Failed 0, Errors 0, Passed 381
[info] Passed: Total 140, Failed 0, Errors 0, Passed 140
[info] Passed: Total 472, Failed 0, Errors 0, Passed 472, Ignored 2
[info] Passed: Total 370, Failed 0, Errors 0, Passed 370, Ignored 3
[info] Passed: Total 215, Failed 0, Errors 0, Passed 215
...
Test run scholarchain.rag.workflow.ModelCallLimitSuite finished: 0 failed, 0 ignored, 17 total 2.33s
Test run scholarchain.rag.workflow.BenchmarkSuite finished: 0 failed, 0 ignored, 24 total 27.65s
...
[info] Passed: Total 116, Failed 0, Errors 0, Passed 116
[info] Passed: Total 15, Failed 0, Errors 0, Passed 15
[info] Passed: Total 286, Failed 0, Errors 0, Passed 286
[info] Passed: Total 137, Failed 0, Errors 0, Passed 137
[success] Total time: 906 s (0:15:06.0), completed Nov 19, 2026, 5:01:10 PM
Test run scholarchain.contracts.core.RejectRecordUnicodeContractSuite finished: 0 failed, 0 ignored, 3 total 0.154s
Test run scholarchain.contracts.config.ExampleConfigContractSuite finished: 0 failed, 0 ignored, 2 total 0.282s
[info] Passed: Total 5, Failed 0, Errors 0, Passed 5
[success] Total time: 1 s, completed Nov 19, 2026, 5:01:12 PM
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Nov 19, 2026, 5:01:12 PM
```
The full log was in the session scratchpad (check2.log), which is not durable.

What ModelCallLimitSuite covers:
- **Cap holds:** limit 3 with 10 concurrent callers gives peak in flight exactly 3, 7 waits, 7 ACQUIRED events and no timeouts. A control test with limit 10 reaches 10 in flight, so the fake model really can overlap calls.
- **The two-argument constructor** never lets more than 1 invocation run at once.
- **Deadline:** a waiter with 150 ms left gets DEADLINE_EXCEEDED, zero attempts, the model is never called, and one TIMED_OUT event is recorded. Zero time left or a passed deadline fails at once. With no remaining time known, the wait ends when `deadlinePassed()` flips.
- **Retry without a permit:** the call fails with the first attempt's code (OUTPUT_INVALID) and "no model permit for attempt 2".
- **Release:** permits come back after success, a returned failure, a thrown exception, cancelling a running call, and cancelling a waiting call; an interrupt while waiting is passed on; a throwing or fatal event sink leaks no permit.
- **Log content:** the event JSON has only fixed keys and never contains the question text or the model ID.
- **Config:** values 0 and -2 are rejected; the fixture value 8 and an override of 1 are read.
- **Workflow:** the limiter size follows `maxConcurrentLlmCalls=5`, one permit is granted per model request, and the audit's `stageVersions` lists `model-call-limit-v1`.
- **Workflow abstention:** with all permits held and a 300 ms deadline, the workflow abstains with DEADLINE_EXCEEDED at answer-synthesis, zero model attempts, no model request, the audit created, and "no model permit" in the summary.

VALIDATION RESULTS: `sbt check` passed, including format check, compile, all module tests, adversarial and contract suites, and markTestRun.

PROMPT AND MODEL VERSIONS: no prompt or model-ID change. Still answer-synthesis-v6, answer-synthesis-output-v2, reply-format-v1 and output-alias-v1. New policy label: `model-call-limit-v1`, recorded in the workflow's `stageVersions` (and so in every query-audit-v2 record).

GROUNDEDNESS AND RETRIEVAL RESULTS (benchmark-queries-v1, offline, in sbt check; unchanged by this work):
- 41 questions. Plan operations, ranking metric, window, identity resolution and abstention: all 100.0%.
- Graph evidence recall 66/66 keys (100.0%). Semantic: expected documents in context 27/27, MRR 0.803.
- Claims 244: 238 VERIFIED, 6 PARTIALLY_SUPPORTED, 0 UNSUPPORTED, 0 CONFLICTING. Claim support rate 97.5%; every answer with non-verified claims has them labelled (100.0%).
- Retries 0.
- This is a pipeline consistency check with the fake model, not a measured groundedness rate.

ASSUMPTIONS:
- Each ECS task runs one JVM per service image, so "per process" means "per task".
- "LLM calls" means text-generation (Converse) calls only; Titan embeddings are left out (see design choices).
- The workflow always supplies `remainingMs`, so the wait for a permit is limited by the deadline measured on the workflow clock.

RISKS:
- **Experiment D results will change.** With dependencyConcurrency 16 and a limit of 8, workflows 9 to 16 on a task wait for a permit. With Haiku calls of about 9 to 12 s and a 21 s deadline, some waiters will get no permit, or a permit with too little time left, and will abstain with DEADLINE_EXCEEDED ("no model permit"). The D manifest notes and experiments/README.md R6 text describe the old behaviour; they belong to experiment-engineer and I did not touch them.
- **Replaying an old query ID:** adding `model-call-limit-v1` to `stageVersions` means a query ID first run before this deploy and replayed after it may fail AUDIT_FAILED instead of replaying idempotently. Any stage-version bump has the same effect.
- **Log volume:** every wait writes one log line (INFO, or WARN on timeout), so heavy load produces one line per waiting call. The counters are on `modelCallLimiter.stats` but are not yet published as metrics.

MANUAL ACTION REQUIRED:
- Commit these modules/rag changes with the C1' change set, before the deploy and before any experiment, as decision-03 requires.
- Optional follow-ups for the orchestrator to route; none blocks this work:
  - service-engineer could publish `CollaborationWorkflow.modelCallLimiter.stats` as metrics;
  - domain-engineer could document the meaning of `maxConcurrentLlmCalls` in the `OperationsConfig` scaladoc (per process, text-generation calls only);
  - experiment-engineer should update the D manifest notes and the R6 text in experiments/README.md.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: retrieval and groundedness evaluation, code review
