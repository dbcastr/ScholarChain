# Phase 10 agent report 16: domain-engineer (worker-budget rule, repair-10)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: domain-engineer
WORK ORDER: Phase 10 repair-10, F1 (core part). Make config load reject any configuration where a last delivery's workflow budget, `query.maxTimeoutMs - 2*query.timeoutMs`, cannot fit a full workflow. Fix the docs on the reserve. Keep the example YAML and its rule-list comment in sync. Add tests that fail if the rule is removed.

THE RULES (exact)
- A new public helper holds the formula, so service-engineer can mirror it in WorkerSettings: `ServicesRuntimeConfig.lastDeliveryWorkflowBudgetMs(maxTimeoutMs: Int, timeoutMs: Int): Long = maxTimeoutMs.toLong - 2L * timeoutMs.toLong`. It is computed in Long, so it cannot overflow.
- Rule 1, inside the `servicesRuntime` section, strengthened: `2 * query.timeoutMs < query.maxTimeoutMs`. It is coded as budget > 0 and replaces the old `query.timeoutMs < query.maxTimeoutMs`.
  - Error path: `servicesRuntime.query.timeoutMs`.
  - Message: "2 * timeoutMs must be < maxTimeoutMs (M): the query worker reserves timeoutMs twice from a last delivery (terminal write and settle), leaving its workflow B ms".
- Rule 2, new cross-section rule in `checkOperations`: `query.maxTimeoutMs - 2 * query.timeoutMs > operations.synchronousDeadlineMs`.
  - Error path: `servicesRuntime.query.timeoutMs`.
  - Message: "maxTimeoutMs (M) - 2 * timeoutMs (T) = B ms must be > operations.synchronousDeadlineMs (S): ... the rest must cover a full workflow".
  - `checkOperations` now checks both of its rules. If a config breaks both, it reports both, `defaultTimeoutMs` first and then `timeoutMs`.
- Why I changed the proposal this way:
  - Rule 2 is the orchestrator's proposed rule, unchanged. It is strict `>`, like `defaultTimeoutMs > synchronousDeadlineMs`: the workflow's own deadline (and its audited abstention) should fire before the worker's time limit, just as on the synchronous path.
  - I also tightened rule 1 so that `ServicesRuntimeConfig.from` alone guarantees a positive last-delivery budget. That gives WorkerSettings, which does not see `operations`, a core rule it can mirror exactly.
  - Rule 1 is implied by rule 2 whenever `operations` is read (synchronousDeadlineMs >= 1). It does not add duplicate errors: if rule 1 fails, the section fails and the cross rules are skipped, so the reviewer's input gives exactly one error.
- I chose `query.timeoutMs` as the error path because:
  - it is the reservation the rule is about;
  - it matches the existing reserve rule's path;
  - `maxTimeoutMs` already has four rules reporting at other keys.
- Consistent with the other rules: rule 2 implies the old `timeoutMs < maxTimeoutMs`. The visibility, request and drain rules all bound `maxTimeoutMs` from above and are unaffected. The rule does not interact with jobMaxReceiveCount.
- Known limit, documented: like the synchronous-path rule, rule 2 does not budget the ledger calls made before the workflow starts (ledger get, RUNNING or takeover write). A config right at the boundary can still give the workflow slightly less than synchronousDeadlineMs, so the worker's time limit can fire a few ms before the workflow's own deadline.

FILES CREATED: none

FILES MODIFIED (Phase 10 core files; this repair touched these):
- /home/daniel/Projects/ScholarChain/modules/core/src/main/scala/scholarchain/core/config/ServicesRuntimeConfig.scala
  - QueryServiceConfig doc: says the worker reserves `timeoutMs` TWICE for a last delivery (terminal write, then settle), and describes both rules.
  - Section rule list: now says `2 * query.timeoutMs < query.maxTimeoutMs`.
  - New `lastDeliveryWorkflowBudgetMs`.
  - In-section rule strengthened in `readQuery`.
  - `checkOperations` now has two rules, with an updated doc.
- /home/daniel/Projects/ScholarChain/modules/core/src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml
  - Rule-list comment: `2 * query.timeoutMs < query.maxTimeoutMs`, plus the new cross rule `query.maxTimeoutMs - 2 * query.timeoutMs > operations.synchronousDeadlineMs`.
  - New comment above `query.timeoutMs` explaining the double reserve: 45000 - 2*3000 = 39000 > 15000.
  - Values are unchanged; the example already passes.
- /home/daniel/Projects/ScholarChain/modules/core/src/test/scala/scholarchain/core/config/ServicesRuntimeConfigSuite.scala
  - Suite doc updated.
  - LowTimeouts helper changed to timeoutMs 100 and synchronousDeadlineMs 700 (999 - 200 = 799 > 700), so the lower bounds can still be read back. A `withDeadline` helper was added.
  - The rule-list sync test now requires both new rule strings.
  - The old timeoutMs test was replaced by three tests, listed under TEST RESULTS.
- ConfigFixtures.scala needed no change: the env map is unaffected.

COMMANDS RUN (one sbt server through `sbt --client`; it was already running from earlier work when I started, and I reused it):
- `sbt --client "core/testOnly scholarchain.core.config.*"`: Passed: Total 132, Failed 0.
- Mutant 1: the in-section rule put back to `timeoutMs < maxTimeoutMs`. Result: "Failed: Total 32, Failed 1" (the reserved-twice test, ServicesRuntimeConfigSuite.scala:830).
- Mutant 2: the cross rule replaced by `true`. Result: "Failed: Total 32, Failed 1" (the cross-section test, :885).
- After each mutant I restored the source from a backup and checked it.
- First `sbt --client check`: failed at scalafmtCheck (the test file needed formatting).
- `sbt --client "core/Test/scalafmt"`: "Reformatted 1 Scala sources" (my suite).
- Second `sbt --client check`: exit 0, "[success] elapsed time: 422 s (0:07:02.0)".
- `sbt --client shutdown`: "[info] disconnected". Afterwards `pgrep -af "java|sbtn"` found "no java/sbt processes".

TEST RESULTS (exact lines from the passing `sbt check`):
- "markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt"
- "checkBuildPolicy: OK (13 projects; ...)"
- Per-run totals:
  - Passed: Total 363, Failed 0, Errors 0, Passed 363
  - Passed: Total 363, Failed 0, Errors 0, Passed 363
  - Passed: Total 130, Failed 0, Errors 0, Passed 130
  - Passed: Total 180, Failed 0, Errors 0, Passed 180
  - Passed: Total 381, Failed 0, Errors 0, Passed 381, Ignored 2
  - Passed: Total 260, Failed 0, Errors 0, Passed 260, Ignored 3
  - Passed: Total 101, Failed 0, Errors 0, Passed 101
  - Passed: Total 119, Failed 0, Errors 0, Passed 119
  - Passed: Total 135, Failed 0, Errors 0, Passed 135
  - Passed: Total 3, Failed 0, Errors 0, Passed 3
- "markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run" (marker mtime 2026-11-05 22:20:42)
- "[success] elapsed time: 422 s (0:07:02.0)"

New and changed tests in ServicesRuntimeConfigSuite:
1. "query.timeoutMs is reserved twice from a last delivery: 2 * timeoutMs < maxTimeoutMs"
   - Exact boundary on timeoutMs: 22499 is accepted and 22500 rejected (with maxTimeoutMs 45000), through both the section reader and ServicesConfig.
   - The reviewer's input (timeoutMs 25000, maxTimeoutMs 45000, jobMaxReceiveCount 1) gives exactly one error at `servicesRuntime.query.timeoutMs`, from the section reader and from ServicesConfig. The message contains "maxTimeoutMs (45000)" and "leaving its workflow -5000 ms".
   - 44999, 22500 and 300000 are rejected as the rule; 300001 as a range error.
   - Exact boundary on maxTimeoutMs: 6000 rejected, 6001 accepted (timeoutMs 3000).
   - Other services' timeoutMs are not bound by this rule.
2. "lastDeliveryWorkflowBudgetMs is maxTimeoutMs - 2 * timeoutMs, without overflow": 39000, -5000, 1, 0, and -Int.MaxValue for (Int.MaxValue, Int.MaxValue).
3. "cross-section: maxTimeoutMs - 2 * timeoutMs must exceed operations.synchronousDeadlineMs"
   - Exact boundary: timeoutMs 15000 leaves a budget of 15000, equal to the deadline. The section alone accepts it; ServicesConfig rejects it with one error and the exact message text. maxTimeoutMs 45001 is accepted; timeoutMs 14999 is accepted.
   - Exact boundary on the deadline: 39000 rejected, 38999 accepted.
   - A config breaking both rules reports both errors in order.
   - If `operations` itself is broken, only its own error is reported.
   - Direct `checkOperations` checks.

VALIDATION RESULTS: The example config still loads through ServicesConfig, and the rule-list sync test passes. The full `sbt check` passed, including the storage and services suites, so no storage or services fixture built through core config breaks the new rules. Nothing is BLOCKED-ON.

CONTRACT CHANGES AND AFFECTED CONSUMERS:
- Config contract (configVersion unchanged, scholarchain-config-v1):
  - The in-section rule is stricter: from `timeoutMs < maxTimeoutMs` to `2*timeoutMs < maxTimeoutMs`.
  - There is a new cross rule, `maxTimeoutMs - 2*timeoutMs > synchronousDeadlineMs`.
  - There is a new public helper, `lastDeliveryWorkflowBudgetMs`.
- Configs that were valid before can now be rejected at load. That is the purpose of the change. No wire or ID change.
- services (service-engineer):
  - Mirror the rule in a WorkerSettings `require`: at least `2*terminalReserveMs < maxTimeoutMs`, and the full rule if the worker is given synchronousDeadlineMs.
  - Update the WorkerSettings docs, which now cite core's rule.
  - Fix test settings such as QueryWorkerSuite:228 `WorkerSettings(1500, 1000, …)`, which breaks rule 1 (2000 >= 1500) once the guard exists.
  - Add the test with jobMaxReceiveCount = maxAttempts = 1.
- Deployment value files (owner per human assignment) must satisfy the new rules.

ASSUMPTIONS:
- The worker's workflow deadline is `operations.synchronousDeadlineMs` (WorkflowConfig.scala:265), the same deadline as on the synchronous path.
- Tightening the in-section rule fits within "keep it consistent with existing rules", because the new rule implies the old one.

RISKS:
- Ledger latency before the workflow starts is not budgeted (see the known limit above). This matches the existing synchronous rule.
- Until service-engineer adds the WorkerSettings guard, WorkerSettings built directly (in tests) can still carry invalid values. Production goes through ServicesConfig.from and is protected.

MANUAL ACTION REQUIRED: The human gate should note that I tightened the in-section rule beyond the proposal, as justified above. No commit was made.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none (full sbt check passed, including storage and services)
NEXT GATE: service-engineer (F1 guard and test, F2, F3, wording fix), then a focused code-reviewer re-review of F1 to F3, contract tests and sbt check, then human ratification.
```
