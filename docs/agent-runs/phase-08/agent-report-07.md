# Phase 08 agent report 07 (build-engineer, repair 02 step 2: rag opt-in AWS test configuration, finding 1), verbatim

STATUS: COMPLETE
OWNER: build-engineer
WORK ORDER: Phase 08 repair 02, step 2, finding 1 (major). I excluded the AwsIntegration tag from rag/Test, added a forked opt-in `ragIntegration` configuration with a closed set of forwarded variables, and added a checkBuildPolicy drift check against RagIntegrationProfile. I did not touch anything under modules/**.

`sbt check` still fails, as you predicted, and only in rag/Test: 56 failures in 10 suites, all from the rag fixture's visibility-timeout error. The build change itself is complete.

FILES CREATED: none

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/build.sbt
  - New closed lists: `ragIntegrationEnv`, `configFileEnv`, `configPlaceholderEnv`, and their concatenation `ragIntegrationForwardedEnv`.
  - New shared helpers `forwardedEnv` and `awsIntegrationSettings(env)`. Storage's existing AwsIntegration settings were moved into this helper without changing what they do (testOptions and forkOptions shown identical below).
  - rag now has `.configs(AwsIntegrationTest)`, `awsIntegrationSettings(...)` and a check of the config file before forking.
  - checkBuildPolicy now also calls `checkRagIntegrationEnv`.
  - New alias `ragIntegration` = `rag/AwsIntegration/test`, in the same style as `storageIntegration`.
  - The environment input surface comment at the top of the file is updated.
- /home/daniel/Projects/ScholarChain/project/BuildPolicy.scala: new `ragIntegrationProfile`, `ragTestSources`, `configLoaderSource`, `configExample`, `declaredRagIntegrationVars`, `configPlaceholders`, `unforwardedPlaceholders` and `checkRagIntegrationEnv`.
- (The `git diff --stat` of these two files also includes my earlier uncommitted Phase 8 change from agent-report-01.)

COMMANDS RUN:
1. `sbt -batch scalafmtSbt checkBuildPolicy "show rag/Test/testOptions" "show storage/Test/testOptions" "show rag/AwsIntegration/testOptions" "show storage/AwsIntegration/testOptions" "show rag/AwsIntegration/fork" "show rag/AwsIntegration/javaOptions" "show rag/AwsIntegration/forkOptions" "show storage/AwsIntegration/forkOptions"`
   - `[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)`
   - rag/Test/testOptions: `* Argument(Some(TestFramework(munit.Framework)),List(--exclude-tags=AwsIntegration))`, the same as storage/Test.
   - rag/AwsIntegration/testOptions: `* Argument(Some(TestFramework(munit.Framework)),List(--include-tags=AwsIntegration))`, the same as storage.
   - rag fork: `true`; javaOptions: `-Xmx512m`.
   - rag forkOptions: `ForkOptions(None, None, Vector(), Some(/home/daniel/Projects/ScholarChain/modules/rag), Vector(-Xmx512m), false, Map(), Some(true))`
   - storage forkOptions: `ForkOptions(None, None, Vector(), Some(/home/daniel/Projects/ScholarChain/modules/storage), Vector(-Xmx512m), false, Map(), Some(true))`
2. Drift-check mutation test. I copied build.sbt to the scratchpad, then dropped `SCHOLARCHAIN_RAG_IT_DIMENSION`, added `..._RAG_IT_BOGUS`, set configFileEnv to `SCHOLARCHAIN_CONFIG_PATH`, and replaced `SCHOLARCHAIN_DBLP_DTD_DIR` with a duplicated `SCHOLARCHAIN_EXTRA_NAME`. `sbt -batch checkBuildPolicy` failed with:
   - `SCHOLARCHAIN_RAG_IT_DIMENSION is declared in modules/rag/.../RagIntegrationProfile.scala but not forwarded by ragIntegrationEnv`
   - `ragIntegrationEnv forwards SCHOLARCHAIN_RAG_IT_BOGUS, which .../RagIntegrationProfile.scala does not declare`
   - `configFileEnv is SCHOLARCHAIN_CONFIG_PATH but modules/core/.../ConfigLoader.scala reads SCHOLARCHAIN_CONFIG_FILE`
   - `configPlaceholderEnv lists SCHOLARCHAIN_EXTRA_NAME more than once`
   - `SCHOLARCHAIN_DBLP_DTD_DIR is declared in .../scholarchain-config-v1.example.yaml but not forwarded by configPlaceholderEnv`
   - `configPlaceholderEnv forwards SCHOLARCHAIN_EXTRA_NAME, which ... does not declare`
   - `checkBuildPolicy: 6 violation(s)`

   I then restored build.sbt from the copy; `cmp` confirmed it is identical (`RESTORED`).
3. `sbt consoleProject` against a scratch copy of the three source files plus an extra test file using `"SCHOLARCHAIN_RAG_IT_SNEAKY"`:
   - `RESULT-ELSEWHERE modules/rag/src/test/scala/x/Sneaky.scala uses SCHOLARCHAIN_RAG_IT_SNEAKY, which .../RagIntegrationProfile.scala does not declare (declare it there so the build forwards it)`
   - `RESULT-UNFWD Vector(SCHOLARCHAIN_NOT_LISTED)`
4. Config-file check before forking, run as `rag/AwsIntegration/envVars` with SCHOLARCHAIN_CONFIG_FILE set three ways:
   - A, file with an unlisted placeholder: `[error] ragIntegration: the SCHOLARCHAIN_CONFIG_FILE file references placeholder SCHOLARCHAIN_NOT_LISTED, which ragIntegration does not forward (configPlaceholderEnv)`. The task failed.
   - B, missing file: `[error] ragIntegration: SCHOLARCHAIN_CONFIG_FILE names no readable file (relative paths resolve against /home/daniel/Projects/ScholarChain/modules/rag)`. The task failed.
   - C, a copy of core's v1 example: `[info] Map(SCHOLARCHAIN_CONFIG_FILE -> <scratchpad path>)` and `[success]`.
5. `sbt -batch rag/Test/compile ragIntegration "show rag/AwsIntegration/definedTestNames"` (gates closed, no opt-in variables set):
   - rag/Test compiled.
   - Running `ragIntegration` forked showed `AwsIngestionSuite ... skipped` and `BedrockSmokeSuite ... skipped`. Untagged tests were ignored. No AWS call was made.
   - Result: `[error] Failed: Total 4, Failed 2, Errors 0, Passed 0, Skipped 2, Ignored 11`. The 2 failures are `BedrockEmbedderSuite.initializationError` and `TitanV2CodecSuite.initializationError`, both `IllegalStateException: ConfigError(embeddingQueue.visibilityTimeoutSeconds, ... minimum visibilityTimeoutSeconds is 59)`. That is the known rag fixture error: those suites build RagFixtures.config in their constructors.
6. `sbt -batch -Dsbt.color=false check`, run once with no other sbt process. Every run used `-batch`, so no sbt server was left running. Output is in /tmp/claude-1000/-home-daniel-Projects-ScholarChain/b019f08f-86f8-496e-84d0-7afb2cf23967/scratchpad/check.log (ANSI-stripped copy at check.log.plain).

TEST RESULTS (sbt check, exact lines):
- `[info] scalafmt: Checking 2 Scala sources ...` (scalafmtSbtCheck and scalafmtCheckAll passed)
- `[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)`
- Test/compile and the explicit test-project compiles: `[success]`
- `[info] Passed: Total 252, Failed 0, Errors 0, Passed 252` (two lines)
- `[error] Failed: Total 82, Failed 56, Errors 0, Passed 26, Ignored 2` (rag). Failed suites: SemanticContextSuite, BoundedIngestionSuite, EmbeddingPipelineSuite, BedrockEmbedderSuite, ThroughputSuite, TitanV2CodecSuite, SemanticUnitsSuite, RetrievalSmokeSuite, ChunkingSuite, EmbeddingModelVersionSuite.
- `[info] Passed: Total 130, Failed 0, Errors 0, Passed 130`
- `[info] Passed: Total 242, Failed 0, Errors 0, Passed 242, Ignored 2` (storage)
- `[info] Passed: Total 101, Failed 0, Errors 0, Passed 101`
- `[info] Passed: Total 119, Failed 0, Errors 0, Passed 119`
- `[info] Passed: Total 135, Failed 0, Errors 0, Passed 135`
- `[error] (rag / Test / test) sbt.TestsFailedException: Tests unsuccessful`
- `[error] Total time: 528 s (0:08:48.0), completed Nov 2, 2026, 11:13:54 PM`
- Only rag failed: 56 test failures in 10 suites. All 56 `==> X` lines cite `embeddingQueue.visibilityTimeoutSeconds` (counted: 56 of 56; 0 with any other cause). Sample: `==> X scholarchain.rag.embedding.TitanV2CodecSuite.initializationError ... IllegalStateException: ConfigError(embeddingQueue.visibilityTimeoutSeconds,visibilityTimeoutSeconds * 1000 must be > the worst-case batch processing time 58520 ms ...`
- rag/Test now shows `==> i scholarchain.rag.integration.BedrockSmokeSuite ignored` and `==> i scholarchain.rag.integration.AwsIngestionSuite ignored`. The tag is excluded, so these suites cannot run inside `sbt check`, whatever the properties file or environment says.
- Because the alias aborted, markTestRun did not run and `.claude/.last-test-run` was not updated. markTestAttempt ran first. I did not inspect the marker files: the guard blocks even listing them.

VALIDATION RESULTS: checkBuildPolicy OK, with the six drift cases above shown to fail. The two config-file failure cases and the success case behave as intended. The rag/Test and AwsIntegration test options are as specified. rag/Test compiles. Formatting checks pass.

MODULE DEPENDENCY GRAPH: unchanged. rag still depends on core and storage; no edge was added or removed.

VERSION LEDGER: unchanged. No dependency or plugin was added.

ENVIRONMENT INPUTS: `sbt check` reads no environment variable. The build reads environment variables, by name, only inside the opt-in tasks:
- storageIntegration: the 8 SCHOLARCHAIN_STORAGE_IT* names (unchanged).
- ragIntegration forwards 35 names, a closed list:
  - the 7 names of `RagIntegrationProfile.AllVars`: SCHOLARCHAIN_RAG_IT, _PROFILE, _REGION, _MODEL_ID, _DIMENSION, _GRAPH_RUN_ID, _CODE_VERSION;
  - SCHOLARCHAIN_CONFIG_FILE, checked against `ConfigLoader.ConfigFileEnvVar`;
  - the 27 `${SCHOLARCHAIN_*}` placeholder names of core's scholarchain-config-v1.example.yaml.

How the config placeholders are handled. A deployment file's placeholders cannot be listed in advance, so:
- The build forwards a fixed list, `configPlaceholderEnv`. checkBuildPolicy requires it to equal the placeholders of core's complete v1 example file.
- Before forking, ragIntegration reads the file named by SCHOLARCHAIN_CONFIG_FILE. It extracts placeholder names only and never reads or prints values. It refuses to run if any placeholder is outside the forwarded list or if the file is unreadable. Relative paths resolve against modules/rag, the forked JVM's working directory.
- So the forwarded set is closed, checked statically, and enforced again at run time. I chose this over forwarding a `SCHOLARCHAIN_*` prefix, because a prefix is open-ended.

ASSUMPTIONS:
- Core's scholarchain-config-v1.example.yaml (owned by domain-engineer) is the complete list of v1 placeholders. The rag and storage fixtures use a subset of it.
- Reusing the existing `AwsIntegrationTest` configuration (`awsIntegration`) on rag is what "mirroring storage" means.

RISKS:
- sbt cannot clear a forked JVM's environment, so the ragIntegration JVM also inherits the sbt process environment. Storage has the same limitation, already documented. The closed list is therefore enforced by the drift check and the config-file check, not by isolating the process. For the config file the check before forking closes the gap; the AWS SDK can still read inherited AWS_* variables such as AWS_CONFIG_FILE.
- A rag suite whose constructor throws fails `ragIntegration` even when it has no tagged tests (seen today with BedrockEmbedderSuite and TitanV2CodecSuite). This clears once rag-engineer fixes the fixture.
- If a future deployment config uses placeholder names that are not in core's example, ragIntegration will refuse to run until domain-engineer adds them to the example and build-engineer adds them to `configPlaceholderEnv`. This is intended.

MANUAL ACTION REQUIRED: none for this step. Follow-ups:
- rag-engineer, to note in this repair:
  - RagIntegrationProfile does not need to change; the drift check works with the current file. Optionally, its doc comment and rag-integration.properties could say that the AWS suites run only through `sbt ragIntegration`, which is never part of `sbt check`.
  - Optionally, the config placeholders must be among the build's configPlaceholderEnv, which equals core's v1 example.
  - The fixture fix is still needed for both `sbt check` and `ragIntegration` to pass.
- code-reviewer: re-review build.sbt and project/BuildPolicy.scala.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none

NEXT GATE: sbt check (after rag-engineer's fixture repair) and code review, then human ratification
