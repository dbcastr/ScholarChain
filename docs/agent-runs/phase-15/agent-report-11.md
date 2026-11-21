# Phase 15 agent report 11: rag-engineer, repair 03 (review-report-04 findings 1, 2 and item R)

Archived by the orchestrator on 2026-11-19, verbatim from the agent's final report.

STATUS: COMPLETE
OWNER: rag-engineer
WORK ORDER: Phase 15 repair 03 (docs/agent-runs/phase-15/repair-03.md). Fixes review-report-04 finding 1 (major) and finding 2 (minor), plus optional item R, on the R6 limiter from WO-03 / agent-report-10.

Summary: findings 1 and 2 and item R are fixed. Each new test was shown to fail when its fix is removed. `sbt check` passed (exit 0, markTestRun touched), and the full log is saved under target/.

FILES CREATED (all durable evidence under target/):
- /home/daniel/Projects/ScholarChain/target/rag-repair-03/sbt-check.log: full `sbt check` log, 850 lines, 0 `[error]` lines.
- /home/daniel/Projects/ScholarChain/target/rag-repair-03/limit-suite-1.log: suite run with the fixes, 21/21.
- /home/daniel/Projects/ScholarChain/target/rag-repair-03/mutation-1-no-budget-reserve.log
- /home/daniel/Projects/ScholarChain/target/rag-repair-03/mutation-1b-no-reserve.log
- /home/daniel/Projects/ScholarChain/target/rag-repair-03/mutation-2-no-post-check.log
- /home/daniel/Projects/ScholarChain/target/rag-repair-03/fmt.log
- /home/daniel/Projects/ScholarChain/target/rag-repair-03/backup/ (pre-mutation copies of the two main files; the live files were checked identical to them with cmp after the mutations)

FILES MODIFIED (all still uncommitted; ModelCallLimiter.scala and ModelCallLimitSuite.scala are untracked):
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/workflow/ModelCallLimiter.scala
  - New signature: `withPermit(remainingMs: () => Option[Long], deadlinePassed: () => Boolean, reserveMs: Long = 0L)(body)`.
  - The wait budget is `remainingMs() - reserveMs` (finding 1).
  - After a waited acquisition, the permit is used only if `!deadlinePassed()` and the time left (when known) is above 0 and at least `reserveMs`. Otherwise the permit is released at once, the wait counts as TIMED_OUT, and the caller gets `NoPermit(..., reserveMs, grantedTooLate = true)` (finding 2).
  - Item R: an interrupted wait is counted (`Stats.interrupted`) and emits an INTERRUPTED event before the InterruptedException is rethrown. If the event sink throws at that point, its error is attached to the InterruptedException as suppressed.
  - New `Stats.waitsGranted`, so `waits == waitsGranted + timeouts + interrupted`.
  - The default log sink writes WARN for any outcome other than ACQUIRED. The WaitEvent JSON keys are unchanged.
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/workflow/ModelPort.scala (StructuredCaller)
  - Tracks `lastLatency` and passes `reserve = if (n == 1) 0 else lastLatency`, so a retry's permit always leaves at least the last attempt's latency (the documented retry rule).
  - The no-permit reason now names the reserve ("N ms to wait: the time left before the workflow deadline less the L ms the last attempt took") and the late-grant case ("... in time: one came after W ms with too little time left ... and was returned unused").
  - Codes and abstention behaviour are unchanged: DEADLINE_EXCEEDED when no attempt ran, otherwise the last attempt's code, with `retriesStoppedByDeadline` set.
  - Item R: the two-argument constructor's scaladoc now says it is for cross-module tests and smoke checks only. It is not `@deprecated`: the build uses `-deprecation -Werror`, and tests/adversarial (not mine) calls it, so it would stop compiling.
  - The class scaladoc now describes the reserve and the re-check after the wait.
- /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/workflow/ModelCallLimitSuite.scala: 17 tests became 21.
  - Updated: the `withPermit` call sites for the new signature. The cap test now also checks `waitsGranted == 7` and `interrupted == 0`. The interrupt test now checks `interrupted == 1`, the invariant above and the INTERRUPTED event.
  - New, finding 1: "a retry waits for a permit at most the time left less the last attempt's latency". ManualWorkflowClock is advanced 400 ms during attempt 1, a competitor holds the only permit, and 1000 ms are left. It asserts the TIMED_OUT event's maxWaitMs is Some(600), the reserve text in the reason, 1 invocation, and OUTPUT_INVALID with retriesStoppedByDeadline.
  - New, finding 1: "a retry whose permit would leave less than the last attempt's latency is not invoked". This is the reviewer's failure input scaled down: real-time remaining 1000 ms, permit freed at 800 ms, 400 ms latency. It asserts no second invocation and that the permit is free afterwards.
  - New, finding 2: "a permit obtained by waiting is used only if the invocation can still start in time". It tests the limiter directly in four cases: deadline passed during the wait, 0 ms left, less time left than the reserve (300 < 400), and a control with enough left (500 >= 400) where the permit is used. Each case checks grantedTooLate, that the body did not run, the counters and event outcome, and that the permit is free again.
  - New, finding 2: "a model permit that comes after the deadline makes no invocation and fails closed". Through StructuredCaller it asserts 0 calls, no attempts, DEADLINE_EXCEEDED, the "returned unused" reason, 1 timeout, and a free permit.
- No edits to tests/**, modules/core, modules/services, prompts/**, or any other owner's file.

COMMANDS RUN:
- Read-only inspection: cat, sed -n, grep, git diff, git status.
- `sbt -batch "rag/testOnly scholarchain.rag.workflow.ModelCallLimitSuite"`: 21/21 passed.
- Mutation runs, all restored afterwards (verified with cmp against the backups):
  - M1: budget without the reserve, re-check after the wait kept. 1 of 21 failed (the maxWaitMs/reserve test; it observed "within 1000 ms ... 1000 ms to wait").
  - M1b: StructuredCaller passes reserve 0. 2 failed (both finding-1 tests).
  - M2: no re-check after the wait. 2 failed (both finding-2 tests).
- `sbt -batch fmt`: exit 0. The hash of `git status --porcelain` was identical before and after.
- `sbt -batch check`: exit 0. Full log at target/rag-repair-03/sbt-check.log.
- The guard refused three commands, all false positives, and I did not retry variants:
  - a python3 heredoc edit (matched the gated-script rule; the earlier report saw the same with "deploy" text);
  - a sed expression containing `*` (read as a gated-script glob);
  - an `ls` that named the test marker.
  I used the Edit tool or separate read-only commands instead. The marker was never touched.

TEST RESULTS (`sbt check`, verbatim excerpt after stripping ANSI colours):
```
[info] Passed: Total 381, Failed 0, Errors 0, Passed 381
[info] Passed: Total 381, Failed 0, Errors 0, Passed 381
[info] Passed: Total 472, Failed 0, Errors 0, Passed 472, Ignored 2
[info] Passed: Total 140, Failed 0, Errors 0, Passed 140
[info] Passed: Total 374, Failed 0, Errors 0, Passed 374, Ignored 3
[info] Passed: Total 215, Failed 0, Errors 0, Passed 215
[info] Passed: Total 116, Failed 0, Errors 0, Passed 116
[info] Passed: Total 137, Failed 0, Errors 0, Passed 137
[info] Passed: Total 15, Failed 0, Errors 0, Passed 15
[info] Passed: Total 286, Failed 0, Errors 0, Passed 286
[success] Total time: 828 s (0:13:48.0), completed Nov 19, 2026, 5:31:44 PM
[info] Passed: Total 5, Failed 0, Errors 0, Passed 5
[success] Total time: 1 s, completed Nov 19, 2026, 5:31:45 PM
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Nov 19, 2026, 5:31:45 PM
```
Per-suite lines from the same log:
```
Test run scholarchain.rag.workflow.ModelCallLimitSuite finished: 0 failed, 0 ignored, 21 total 4.439s
Test run scholarchain.rag.workflow.BenchmarkSuite finished: 0 failed, 0 ignored, 24 total 27.185s
Test run scholarchain.rag.workflow.PlannerInjectionSuite finished: 0 failed, 0 ignored, 11 total 1.79s
Test run scholarchain.adversarial.rag.PromptInjectionAdversarialSuite finished: 0 failed, 0 ignored, 9 total 0.343s
Test run scholarchain.adversarial.rag.ModelOutputAdversarialSuite finished: 0 failed, 0 ignored, 20 total 0.19s
```
The rag project now has 374 tests (370 before, plus 4 new).

VALIDATION RESULTS:
- Ownership: `git status` on modules, tests and prompts shows changes only under modules/rag. tests/adversarial is unchanged and still compiles against the two-argument constructor.
- Every new behaviour has a test that fails when its fix is removed (mutation logs above).

PROMPT AND MODEL VERSIONS: unchanged.
- No prompt, output schema or model ID change.
- The policy label stays `model-call-limit-v1`. The changes only tighten when a permit may be used, and the audit and stageVersions format is unchanged, so I did not bump the label. Say so if the reviewer wants a v2.

GROUNDEDNESS AND RETRIEVAL RESULTS:
- BenchmarkSuite 24/24, the offline benchmark-query and groundedness suite.
- Injection suites passed (PlannerInjectionSuite 11/11, PromptInjectionAdversarialSuite 9/9).
- Claim verification and abstention behaviour are unchanged, except that the limiter now abstains with DEADLINE_EXCEEDED in more cases instead of making a model call whose output would be discarded.

ASSUMPTIONS:
- As in review 04, `remainingMs()` (the workflow clock) and the semaphore's timed wait both use the monotonic clock in production. The re-check after the wait reads `remainingMs()` again, so the retry rule holds even if the two clocks drifted.
- The free-permit fast path is not re-checked: finding 2 covers only waited acquisitions. Before an attempt, the existing checks (overDeadline for the first attempt, outOfTime for a retry) still apply.

RISKS:
- Experiment D results may change slightly: under contention, retries now abstain earlier instead of being invoked late. The D manifest and experiments/README.md belong to experiment-engineer.
- These are small API changes inside rag: the `withPermit` signature, two new Stats fields (waitsGranted, interrupted), and two new NoPermit fields with defaults. No callers outside rag; grep confirmed `withPermit` is used only in ModelPort.scala and the suite.
- From review 04, not addressed here: a first attempt that gets a permit with some time left, but less than a typical call takes, is still invoked. Preventing it needs a viability floor, which would be a new config value owned by domain-engineer.

MANUAL ACTION REQUIRED: none. target/rag-repair-03/backup/ holds generated copies only and can be deleted.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: review-report-05 (code-reviewer re-review of findings 1, 2 and item R using target/rag-repair-03/sbt-check.log), then retrieval and groundedness evaluation and human ratification.
