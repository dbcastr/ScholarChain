# Phase 04 agent report: build-engineer, optional build follow-up (verbatim)

Routed by the orchestrator from hadoop-engineer's BLOCKED-ON EVIDENCE (agent-report.md). This ran at the same time as domain-engineer's core contract promotion, which is why its full `sbt check` saw in-progress core edits.

STATUS: BLOCKED-ON
OWNER: build-engineer
WORK ORDER: Phase 04 optional build follow-up for the `hadoop` project (docs/agent-runs/phase-04/prompt.md; hadoop-engineer report BLOCKED-ON EVIDENCE): (1) a Test-scope SLF4J binding so LocalJobRunner failures are readable; (2) a forked `hadoop/run` / `hadoop/runMain` with the Provided Hadoop jars and the jvm17Opens flags.

Summary: both changes are made and verified, and `hadoop/verifyJobJar` is still OK. Full `sbt check` does not pass yet. It stops at its format step on two `core` files that domain-engineer is editing right now, and `core`'s own tests also fail on those edits. Neither failure is in a file I changed. `markTestRun` did not run, so `.claude/.last-test-run` was not updated.

FILES CREATED: none

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/build.sbt
- /home/daniel/Projects/ScholarChain/project/Versions.scala
- /home/daniel/Projects/ScholarChain/project/BuildPolicy.scala
(Nothing under modules/** was touched.)

WHAT CHANGED
1. Test-scope SLF4J binding
   - `hadoop` gets `"org.slf4j" % "slf4j-simple" % Versions.slf4jHadoop % Test`.
   - New ledger entry `Versions.slf4jHadoop = "1.7.36"`, also added to `checkLedger`.
   - `Test / javaOptions` gets `simpleLoggerOpts`: `-Dorg.slf4j.simpleLogger.defaultLogLevel=warn` and `-Dorg.slf4j.simpleLogger.logFile=System.err`.
   - Why slf4j-simple 1.7.36:
     - Hadoop 3.4.2 resolves `slf4j-api 1.7.36` here (I checked `show hadoop/Test/dependencyClasspath`).
     - SLF4J 1.7 finds a binding through `StaticLoggerBinder`. A 2.x binding (such as slf4j-simple 2.0.17, the existing `Versions.slf4j`) would be silently ignored, or would pull a different slf4j-api onto the test classpath.
     - Hadoop's own binding, slf4j-reload4j, logs nothing without a log4j.properties. That file would have to go in modules/hadoop/src/test/resources, which is not mine.
     - slf4j-simple needs no config file: everything is set by system properties the build controls. WARN level shows LocalJobRunner's job-failure stack traces (it logs them at WARN) without per-task progress noise.
   - Policy:
     - `checkDependencies` already allowed Test-scope logging implementations; no change needed there.
     - New `BuildPolicy.checkJobJarLogging`: the bundled (Runtime) classpath of every job jar (hadoop, entityResolution, sparkAnalytics) must contain no logging implementation.
     - New `BuildPolicy.checkHadoopTestBinding`: `Versions.slf4jHadoop` must equal the slf4j-api version that Provided Hadoop resolves. A future Hadoop bump that moves the SLF4J line will then fail loudly instead of falling back to NOP.
     - The CLAUDE.md rule that the logging implementation is Runtime scope is untouched for service images: services still has logback as Runtime, and there is no path from services to hadoop.
2. Forked local run
   - `Compile / run / fork := true`.
   - `Compile / run / javaOptions ++= jvm17Opens ++ simpleLoggerOpts ++ Seq("-Xmx2g")`.
   - `Compile / run / baseDirectory := ThisBuild / baseDirectory`, so a relative `--config modules/hadoop/...` resolves from the repository root.
   - `Compile / run / outputStrategy := StdoutOutput`.
   - `Compile / run / mainClass := Some("scholarchain.hadoop.pipeline.PipelineDriver")`.
   - `Compile / run` and `Compile / runMain` are rebuilt with `Defaults.runTask` / `Defaults.runMainTask` over a new key, `hadoopLocalRunClasspath`. That classpath is `Compile/fullClasspath` (which includes the Provided Hadoop jars) plus only the slf4j-simple jar taken from `Test/dependencyClasspath`. Test classes and munit stay off it.
   - The forked JVM inherits the shell's variables, which the driver config's placeholders need. The build itself still reads no variables.

COMMANDS RUN (results as observed in this run):
- `sbt scalafmtSbt checkBuildPolicy "show hadoop/Test/dependencyClasspath" "show hadoop/Runtime/managedClasspath" "show hadoop/hadoopLocalRunClasspath"`
  - `[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)`
  - Test classpath has slf4j-simple-1.7.36 and slf4j-api-1.7.36.
  - `hadoop/Runtime/managedClasspath` has no slf4j entry.
  - The local run classpath has slf4j-api-1.7.36 and slf4j-simple-1.7.36.
- Negative check: `sbt 'set hadoop/libraryDependencies += "org.slf4j" % "slf4j-simple" % Versions.slf4jHadoop % Runtime' checkBuildPolicy` failed as intended:
  `[error] checkBuildPolicy: hadoop job jar would bundle logging implementation org.slf4j:slf4j-simple:1.7.36; EMR supplies the logging backend, keep bindings in Test scope`
  `[error] checkBuildPolicy: hadoop bundles org.slf4j:slf4j-api:1.7.36, which its Provided Hadoop/Spark dependencies already supply on EMR; depend on the Provided copy instead`
  (This was a session-only `set`; no file was changed.)
- Local driver run, with SCHOLARCHAIN_HADOOP_INPUT_ROOT=<repo>/datasets/samples, SCHOLARCHAIN_HADOOP_OUTPUT_ROOT=<scratchpad>/hadoop-run-2, and SCHOLARCHAIN_DBLP_DTD_DIR=<repo>/modules/hadoop/src/test/resources/scholarchain/hadoop/dtd:
  `sbt "hadoop/runMain scholarchain.hadoop.pipeline.PipelineDriver -D mapreduce.framework.name=local -D fs.defaultFS=file:/// --config modules/hadoop/config/hadoop-local-bounded.yaml --code-version $(git rev-parse HEAD) --attempt 1"`
  - Output: `[info] running (fork) scholarchain.hadoop.pipeline.PipelineDriver ...`, then `stage normalize: RAN`, `stage identifiers: RAN`, `stage blocking: RAN`, `stage candidates: RAN`, `stage teams: RAN`, `runId=run-bc103278d3dfd72fd915361e60df831a1a25d3d36e598f8f99f7092bbb95a22b`, `[success] Total time: 36 s`.
  - Hadoop WARN lines now show through slf4j-simple (for example `WARN org.apache.hadoop.mapreduce.JobResourceUploader - No job jar file set.`).
  - An earlier attempt with a short SHA was correctly rejected by the driver: "code version must be a 40-hex Git SHA". The example in the work order needs the full 40-character SHA.
- `sbt Test/compile`: `[success] Total time: 39 s`.
- `sbt hadoop/verifyJobJar`:
  `[info] verifyJobJar: OK scholarchain-hadoop-0.1.0.jar (4993 entries; Scala runtime classes=0, EMR-supplied Scala module classes=0, all scala/=0, scholarchain/shaded/scala/=3566, org/apache/spark/=0, org/apache/hadoop/=0)` `[success]`.
  - `jar tf ... | grep -c -i -E "slf4j|log4j|logback"` gave `0`.
- `sbt check`, run twice, failed both times (exit=1) at the format step:
  `[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt`
  `[warn] scalafmt: /home/daniel/Projects/ScholarChain/modules/core/src/main/scala/scholarchain/core/model/Bibliographic.scala isn't formatted properly!`
  `[warn] scalafmt: /home/daniel/Projects/ScholarChain/modules/core/src/main/scala/scholarchain/core/ids/ExternalIdentifiers.scala isn't formatted properly!`
  `[error] scalafmt: 2 files must be formatted (/home/daniel/Projects/ScholarChain/.sbt/matrix/core)`
  `[error] scalafmt: 2 files must be formatted (/home/daniel/Projects/ScholarChain/.sbt/matrix/core2_12)`
  `[error] (core / Compile / scalafmtCheck) ...` `[error] (core2_12 / Compile / scalafmtCheck) ...`
- The check steps run separately, skipping only the core format check:
  `sbt scalafmtSbtCheck hadoop/scalafmtCheckAll checkBuildPolicy Test/compile contractTests/Test/compile integrationTests/Test/compile endToEndTests/Test/compile test contractTests/test`
  - Every step through all the Test/compile steps: `[success]`. checkBuildPolicy: OK.
  - `test`: `[info] Passed: Total 51, Failed 0, Errors 0, Passed 51` for hadoop.
  - core and core2_12 each: `[error] Failed: Total 137, Failed 4, Errors 0, Passed 133`, in `scholarchain.core.json.WireContractSuite` ("an unsupported schema version is reported as such before the typed read"; "every versioned record declares exactly its own schema version as supported") and `scholarchain.core.validation.ValidationSuite` ("unsupported schema versions are rejected"). These come from domain-engineer's in-progress core edits.
- `sbt hadoop/test entityResolution/test sparkAnalytics/test storage/test rag/test services/test adversarialTests/test contractTests/test`: exit=0.
  - hadoop: `Passed: Total 51, Failed 0, Errors 0, Passed 51`.
  - Every other project: `[success]`.
  - 93 Hadoop WARN log lines appeared in the hadoop test output, so the Test binding is active.

TEST RESULTS:
- hadoop: 51/51 pass.
- Every other non-core project passes.
- core and core2_12: 133/137 each; the 4 failures are in domain-engineer's in-progress work.
- Full `sbt check`: FAILED (core format check), not because of these build changes.

VALIDATION RESULTS:
- checkBuildPolicy: OK.
- The negative test of the new job-jar logging rule fails as intended.
- hadoop/verifyJobJar: OK, with 0 logging entries in the jar.
- The local runMain completed every stage.

VERSION LEDGER (changes only): added `Versions.slf4jHadoop = "1.7.36"`, used by hadoop's Test-scope `org.slf4j:slf4j-simple` and required to equal the slf4j-api that Provided Hadoop resolves. Every other entry is unchanged: scala 3.3.8, scala212 2.12.18, hadoop 3.4.2, spark 3.5.8, upickle 4.4.3, slf4j 2.0.17, logback 1.5.38, scalaCollectionCompat 2.7.0, munit 1.3.6, scalafmt 3.11.5, sbt 1.12.15, plugins sbt-scalafmt 2.6.2, sbt-assembly 2.5.0, sbt-projectmatrix 0.11.0, javaRuntimeImage unchanged.

MODULE DEPENDENCY GRAPH: unchanged. core (core2_12 for sparkAnalytics); hadoop -> core; entityResolution -> core; sparkAnalytics -> core2_12; storage -> core; rag -> core, storage; services -> core, storage, rag; the tests/* projects -> modules (test->compile).

ENVIRONMENT INPUTS: the build still reads no environment variables. The forked `hadoop/run` / `runMain` JVM inherits the shell's variables; the driver's config resolves SCHOLARCHAIN_HADOOP_INPUT_ROOT, SCHOLARCHAIN_HADOOP_OUTPUT_ROOT and SCHOLARCHAIN_DBLP_DTD_DIR from them. That is application behaviour, not build behaviour.

ASSUMPTIONS:
- slf4j-simple at WARN is enough for readable failures. For more detail in one session: `set hadoop/Test/javaOptions += "-Dorg.slf4j.simpleLogger.defaultLogLevel=info"` (or `hadoop/Compile/run/javaOptions`).
- Setting PipelineDriver as the default `hadoop/run` main class is acceptable. If hadoop-engineer renames it, `hadoop/run` needs this string updated; `runMain` with an explicit class is unaffected.

RISKS:
- Hadoop prints harmless WARN noise in tests and local runs ("JobTracker metrics system already initialized!", "No job jar file set").
- A Hadoop bump that changes slf4j-api will fail checkBuildPolicy until `slf4jHadoop` is changed with it. That is intended; dependency-updater should bump both together.

MANUAL ACTION REQUIRED:
- After domain-engineer finishes and formats core (`sbt fmt`, or its own format hook) and fixes its tests, rerun `sbt check` to get the passing marker.
- docs/agents.md section 3 names only the ledger file, so no constitutional change is needed for the new entry.

BLOCKED-ON OWNER: domain-engineer (`sbt check` is blocked by in-progress core changes)

BLOCKED-ON EVIDENCE:
- `scalafmtCheckAll` fails on modules/core/src/main/scala/scholarchain/core/model/Bibliographic.scala and modules/core/src/main/scala/scholarchain/core/ids/ExternalIdentifiers.scala. Both are uncommitted domain-engineer edits; git status also shows new HadoopConfig.scala, Candidates.scala and Ingestion.scala in core.
- 4 core tests fail in WireContractSuite (lines 136/139 and 277) and ValidationSuite (line 232).
- Once those are fixed, rerun build-engineer, or simply `sbt check`, to confirm the full pass.

NEXT GATE: sbt check and code review, then human ratification
