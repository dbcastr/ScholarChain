# Phase 07 agent report 10 (build-engineer, repair loop 04), verbatim

STATUS: COMPLETE
OWNER: build-engineer
WORK ORDER: Phase 7 repair loop 04. The storageIntegration task should forward exactly the variable names in IntegrationProfile.AllVars (eight). Update the "exactly four" env header in build.sbt. Add a cheap offline drift guard. Verify that storageIntegration skips with the variables unset and that sbt check still excludes AwsIntegration. Do not commit.

Summary: done. `storageIntegration` now forwards all eight names, and the header says eight. A new drift check makes `sbt check` fail if the forwarded names and the names in IntegrationProfile.scala ever differ. `sbt -batch check` passed (exit 0).

FILES CREATED: none

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/build.sbt
  - The header now lists all eight names (SCHOLARCHAIN_STORAGE_IT, _PROFILE, _REGION, _BUCKET, _TABLE, _VECTOR_BUCKET, _VECTOR_INDEX, _NEPTUNE_READER). It says only those that are set get forwarded, that `sbt check` reads none of them, and that checkBuildPolicy fails on drift.
  - `storageIntegrationEnv` has 8 entries (names only, no values).
  - The inline comment above `inConfig(AwsIntegrationTest)` now says "eight".
  - checkBuildPolicy also calls `BuildPolicy.checkStorageIntegrationEnv(root, storageIntegrationEnv)`, and its OK message ends in "storageIntegration env".
- /home/daniel/Projects/ScholarChain/project/BuildPolicy.scala adds:
  - `storageIntegrationProfile`: the repo-relative path of IntegrationProfile.scala.
  - `declaredStorageIntegrationVars(source)`: picks out every string literal that is exactly `"SCHOLARCHAIN_STORAGE_IT[A-Z0-9_]*"`.
  - `checkStorageIntegrationEnv(root, forwarded)`: errors if the file is missing, declares no names, the forwarded list has duplicates, a declared name is not forwarded, or a forwarded name is not declared.
- Other diffs in these files predate this run (earlier Phase 7 work, report 04). Only the edits above are new here.

COMMANDS RUN (one sbt process at a time; none ran with credentials or contacted AWS):
1. `sbt --client shutdown` stopped the server the format hook had started ("[info] disconnected"). I then confirmed no sbt JVM was left.
2. Checked each of the 8 names with `[ -n "${!v+x}" ]`: all unset. My first attempt used `env | ...` and guard-dangerous blocked it; I did not retry that form.
3. Negative test of the drift check: I removed `SCHOLARCHAIN_STORAGE_IT_NEPTUNE_READER` from a copy of build.sbt and ran `sbt -batch checkBuildPolicy`. It failed as expected:
   `[error] checkBuildPolicy: SCHOLARCHAIN_STORAGE_IT_NEPTUNE_READER is declared in modules/storage/src/test/scala/scholarchain/storage/integration/IntegrationProfile.scala but not forwarded by storageIntegrationEnv`
   `[error] checkBuildPolicy: 1 violation(s)`
   I then restored build.sbt from the scratchpad backup; `cmp` showed it identical.
4. `env -u <all 8> sbt -batch "show storage/AwsIntegration/envVars" "show storage/AwsIntegration/testOptions" "show storage/Test/testOptions" storageIntegration`, then a second show-only run because the first output was truncated. Output:
   - envVars: `[info] Map()`
   - AwsIntegration/testOptions: `Argument(Some(TestFramework(munit.Framework)),List(--include-tags=AwsIntegration))`
   - Test/testOptions: `Argument(Some(TestFramework(munit.Framework)),List(--exclude-tags=AwsIntegration))`
   - AwsIntegration/fork: `true`
   - storageIntegration: only the 4 tagged AwsStorageIntegrationSuite tests were selected (S3, DynamoDB, S3 Vectors, Neptune reader), and all 4 were skipped. Every other storage suite was ignored. `[info] Passed: Total 4, Failed 0, Errors 0, Passed 0, Skipped 4, Ignored 17` / `[success] Total time: 2 s`
5. `sbt -batch check` (single run, 0 sbt JVMs before and after): exit 0.

TEST RESULTS (final lines of sbt check):
```
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[info] Passed: Total 119, Failed 0, Errors 0, Passed 119
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[success] Total time: 400 s (0:06:40.0), completed Oct 28, 2026, 9:59:24 PM
Test run scholarchain.contracts.core.RejectRecordUnicodeContractSuite started
scholarchain.contracts.core.RejectRecordUnicodeContractSuite: finished 0.054s
Test run scholarchain.contracts.core.RejectRecordUnicodeContractSuite finished: 0 failed, 0 ignored, 3 total 0.056s
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[success] Total time: 0 s, completed Oct 28, 2026, 9:59:25 PM
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Oct 28, 2026, 9:59:25 PM
```
Other per-project totals in the same run: 221, 221, 189 (Ignored 1), 130. Inside `check`, AwsStorageIntegrationSuite reported "0 failed, 1 ignored, 0 total", so the tagged tests are still excluded. The check also printed:
`checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors, storageIntegration env)`

VALIDATION RESULTS: The drift guard works both ways: the negative run fails, and with the current list it passes. The forwarded env map is empty with all variables unset. No sbt JVM is left running.

VERSION LEDGER: unchanged in this run (project/Versions.scala not touched).

MODULE DEPENDENCY GRAPH: unchanged.
- core: none
- hadoop, entityResolution, sparkAnalytics (via core2_13), storage: core
- rag: core, storage
- services: core, storage, rag
- tests: Test scope only

ENVIRONMENT INPUTS: exactly eight names, read only by storage/AwsIntegration/test and forwarded only when set: SCHOLARCHAIN_STORAGE_IT, SCHOLARCHAIN_STORAGE_IT_PROFILE, SCHOLARCHAIN_STORAGE_IT_REGION, SCHOLARCHAIN_STORAGE_IT_BUCKET, SCHOLARCHAIN_STORAGE_IT_TABLE, SCHOLARCHAIN_STORAGE_IT_VECTOR_BUCKET, SCHOLARCHAIN_STORAGE_IT_VECTOR_INDEX, SCHOLARCHAIN_STORAGE_IT_NEPTUNE_READER. `sbt check` reads none of them. Other inputs are unchanged: the git and docker executables (dockerLocal).

PACKAGING: unchanged.

ASSUMPTIONS:
- The suite's variable names stay string literals in IntegrationProfile.scala. That matches the file today: 8 `val ...Var = "..."` literals, all in AllVars.
- The guard compares against every such literal in the file, not against how the AllVars expression is built. Keeping AllVars consistent with those vals is storage-engineer's job.

RISKS:
- checkBuildPolicy now reads one file in storage-engineer's test tree; it never writes there. If storage-engineer moves or renames the file, `sbt check` fails with "...is missing" until build-engineer updates `BuildPolicy.storageIntegrationProfile`. This is intended: it fails loudly rather than silently.
- If a future name were built dynamically instead of written as a literal, the guard would miss it.
- As before, a forked JVM inherits the sbt process environment; sbt cannot clear it.

MANUAL ACTION REQUIRED: none. The human commits after review.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none

NEXT GATE: sbt check and code review (re-check finding 10 in docs/agent-runs/phase-07/review-report.md), then human ratification
