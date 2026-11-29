# Phase 17 test report: test-engineer final test run (verbatim)

```text
STATUS: COMPLETE
OWNER: test-engineer
WORK ORDER: Phase 17 final test run. Run `sbt clean check` from a clean checkout of committed HEAD, then at the repository root, then run `.claude/hooks/test-hooks.sh`. Report exact counts. No file edits, no AWS.

Summary: `sbt clean check` passed in both the clean clone of HEAD 7533bfb and the working tree. Each run: 2726 passed, 0 failed, 5 ignored, 0 `[error]` lines. That is exactly part A's earlier replay (2726 / 0 / 5). The hook regression run passed: 796 passed, 0 failed. Phase 17 changed documentation only.

FILES CREATED: none in the repository. Scratch logs only:
- /tmp/claude-1000/-home-daniel-Projects-ScholarChain/18744fea-e352-47d0-8566-ead6578480a9/scratchpad/clean-check.log
- /tmp/claude-1000/-home-daniel-Projects-ScholarChain/18744fea-e352-47d0-8566-ead6578480a9/scratchpad/worktree-check.log
- the clone: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/18744fea-e352-47d0-8566-ead6578480a9/scratchpad/clean-checkout
- hook run output: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/18744fea-e352-47d0-8566-ead6578480a9/tasks/bh1fe7nz5.output
FILES MODIFIED: none. The test markers `.claude/.last-test-attempt` and `.claude/.last-test-run` were touched only by sbt's own `markTestAttempt`/`markTestRun` tasks.

PHASE 17 CHANGE SCOPE (confirmed, unchanged before and after the runs)
- `git rev-parse HEAD` = 7533bfbb9891ef8cfaa1fe39c562bcec03337370
- `git status --porcelain`: modified `README.md` and `docs/evaluation.md`. Untracked: `docs/agent-runs/phase-17/`, `docs/api-reference.md`, `docs/architecture.md`, `docs/data-lineage.md`, `docs/deliverables.md`, `docs/demo-script.md`, `docs/runbook.md`, `docs/service-limits.md`, `docs/threat-model.md`, `reports/figures/d-load-throughput-latency.md`, `reports/figures/e0-abstention-reasons.md`, `reports/final-report.md`.
- `git diff --stat`: README.md | 487 (+), docs/evaluation.md | 21 (+); 2 files changed, 507 insertions(+), 1 deletion(-).
- `git status --porcelain --untracked-files=all` filtered to non-`.md` paths: empty. No Scala, build, script or Terraform file changed.

COMMANDS RUN
1. `git clone --no-hardlinks /home/daniel/Projects/ScholarChain <scratchpad>/clean-checkout`: succeeded. Clone HEAD = 7533bfbb9891ef8cfaa1fe39c562bcec03337370. The clone's `git status --porcelain` was empty.
2. In the clone: `sbt -batch clean check` (output to clean-check.log): EXIT=0.
   - My first attempt wrapped the command in `( time ... )`. The guard refused it ("command word '__CMDSUBST__' ... Refused (fail closed)"). I reran it as a plain `sbt -batch clean check` with no subshell. That is not a workaround of a floor rule: the refusal was about the shell syntax, not about sbt.
   - Nothing ties the build to the main tree: `markTestAttempt` and `markTestRun` resolve `.claude/` from `ThisBuild / baseDirectory`, so in the clone they touched the clone's own markers.
3. At the repository root: `sbt -batch clean check` (output to worktree-check.log): EXIT=0.
4. `.claude/hooks/test-hooks.sh`: exit 0.
   - My first attempt redirected its output to the scratchpad. The guard refused that ("Constitutional files ... may be modified only by factory-engineer"); the guard seems to read a `.claude/` path plus `>` as a write. I reran the exact work-order command with no redirection.
5. Read-only greps of the logs and JUnit reports. The guard refused three grep/loop forms as false positives:
   - the regex `lazy val [a-zA-Z]+ *= *` was taken as naming a gated script;
   - a grep pattern containing `checkDeployConfig` was read as `scripts/deploy.sh`;
   - a loop variable `$f` was read as a command word.
   I replaced them with plain literal greps and the Read tool. No file was changed. For the human, these are known over-block patterns, not defects I am routing.

TEST RESULTS
Clean checkout (clone of 7533bfb), `sbt clean check`:
- `markTestAttempt` touched the clone's `.claude/.last-test-attempt`.
- `checkDeployConfig: OK (... sha256=b5803b33..., 35 placeholders covered ...)` and `checkBuildPolicy: OK (14 projects; ...)`.
- Main `test` step: `[success] Total time: 629 s (0:10:29.0), completed Nov 28, 2026, 5:35:15 PM`
- `contractTests/test`: `[info] Passed: Total 5, Failed 0, Errors 0, Passed 5` / `[success] Total time: 1 s, completed Nov 28, 2026, 5:35:16 PM`
- `[info] markTestRun: all check steps passed; touched .../scratchpad/clean-checkout/.claude/.last-test-run` / `[success] Total time: 0 s, completed Nov 28, 2026, 5:35:16 PM`
- 15 `[success]` lines, 0 `[error]` lines.
- Wall clock from the first task (5:20:59 PM) to `markTestRun` (5:35:16 PM): about 14 min 17 s, plus sbt start-up and project load.

Working tree (/home/daniel/Projects/ScholarChain), `sbt clean check`:
- `markTestAttempt` touched `/home/daniel/Projects/ScholarChain/.claude/.last-test-attempt`.
- `checkDeployConfig: OK` (same sha256) and `checkBuildPolicy: OK (14 projects ...)`.
- `Test/compile`: `[success] Total time: 161 s (0:02:41.0)`
- Main `test` step: `[success] Total time: 635 s (0:10:35.0), completed Nov 28, 2026, 5:50:08 PM`
- `contractTests/test`: `[info] Passed: Total 5, Failed 0, Errors 0, Passed 5`
- `[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run` / `[success] Total time: 0 s, completed Nov 28, 2026, 5:50:09 PM`
- 15 `[success]` lines, 0 `[error]` lines.
- Wall clock 5:35:59 PM to 5:50:09 PM: about 14 min 10 s.

Per sbt project (identical in both runs):

| sbt project | passed | failed | ignored |
|---|---|---|---|
| core (Scala 3, jvm-3) | 402 | 0 | 0 |
| core2_13 (jvm-2.13) | 402 | 0 | 0 |
| hadoop | 125 | 0 | 0 |
| entityResolution | 159 | 0 | 0 |
| sparkAnalytics | 137 | 0 | 0 |
| storage | 526 | 0 | 2 |
| rag | 445 | 0 | 3 |
| services | 224 | 0 | 0 |
| adversarialTests (tests/adversarial) | 286 | 0 | 0 |
| sparkAdversarialTests (tests/spark-adversarial) | 15 | 0 | 0 |
| contractTests (tests/contracts) | 5 | 0 | 0 |
| **Total** | **2726** | **0** | **5** |

How the projects were attributed: sbt's interleaved summary lines carry no project names. I counted `<testcase` and `<skipped` in each project's `target/test-reports` in the clone. Each count equals passed + ignored above: storage 528 cases with 2 skipped, rag 448 with 3 skipped, 2731 cases in total.

Ignored tests (5). All are opt-in AWS suites that skip without their enabling environment, which is the intended behaviour with no AWS:
- storage: `scholarchain.storage.integration.AwsStorageIntegrationSuite`, `scholarchain.storage.integration.AwsVectorIngestionSuite`
- rag: `scholarchain.rag.integration.AwsIngestionSuite`, `scholarchain.rag.integration.BedrockSmokeSuite`, `scholarchain.rag.integration.SynthesisSmokeSuite`

Failed tests: none.

Cross-module suites under `tests/`:
- Run inside `sbt check`: adversarialTests 286, sparkAdversarialTests 15, contractTests 5, so 306 passed, 0 failed, 0 ignored in total.
- integrationTests (`tests/integration`) and endToEndTests (`tests/end-to-end`) are format-checked and compiled by `sbt check` but have no tests: each source tree holds only `src/test/scala/.gitkeep`.

Comparison with part A's replay (2726 passed, 0 failed, 5 ignored): identical in both runs.

Hook regression: `test-hooks: 796 passed, 0 failed (hooks: /home/daniel/Projects/ScholarChain/.claude/hooks)`, exit 0.

VALIDATION RESULTS: Spec final gate "`sbt clean check` succeeds from a clean checkout" is met, observed on a fresh clone of 7533bfb (EXIT=0, markTestRun reached). The working-tree run also passed and refreshed the repository's test marker.
COVERAGE BY REQUIREMENT: Run-and-report task; no new tests were written. Covered: the full AWS-free suite of every module plus the cross-module adversarial, Spark-adversarial and contract suites.
DEFECTS BY OWNER: none.
ASSUMPTIONS:
- The clone is of committed HEAD, so it excludes the uncommitted Phase 17 documentation. That is appropriate because the documentation contains no compiled or tested sources.
- Neither run made AWS calls: the 5 AWS suites were reported as ignored, and the throughput and end-to-end suites use in-process fakes, as their log lines show.
RISKS:
- `tests/integration` and `tests/end-to-end` contain no tests, so live-environment cross-module coverage depends on the archived smoke test (77/77 of b4ac442), not on this run.
- The 5 AWS integration suites were not exercised in Phase 17, consistent with the offline decision-01.
MANUAL ACTION REQUIRED: none. Optionally, the human may delete the scratch clone under the session scratchpad.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator reviews this exact pass/fail report, then the code-reviewer final review and the human gate. No defects to route.
```
