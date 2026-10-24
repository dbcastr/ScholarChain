# Phase 04 agent report: build-engineer, round 2, adversarial pipeline wiring (verbatim)

This ran at the same time as hadoop-engineer round 3 (defect repair), so its `sbt check` saw hadoop files that were still being edited.

STATUS: FAILED. The wiring itself is done and meets your success criteria. `sbt check` exits 1 for two reasons outside my territory: three files in modules/hadoop are unformatted (hadoop-engineer's work in progress), and the expected adversarial defects.
OWNER: build-engineer
WORK ORDER: Phase 04 build follow-up (docs/agent-runs/phase-04/prompt.md, plus the BLOCKED-ON EVIDENCE in test-report.md). Get adversarialTests to compile and run the LocalJobRunner suite in tests/adversarial/src/test/scala-hadoop inside `sbt check`, without changing the alias order.

FILES CREATED: none

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/build.sbt
  - New `hadoopLocalTestSettings` (forkedJvmTests plus `Test / javaOptions ++= simpleLoggerOpts`). The hadoop project now uses it too; its effective settings are unchanged.
  - New `hadoopTestDependencies`: hadoop-client-api and hadoop-client-runtime at Versions.hadoop, and slf4j-simple at Versions.slf4jHadoop, all `% Test`.
  - `adversarialTests` now applies `hadoopLocalTestSettings` and `hadoopTestDependencies`, and adds `(Test / sourceDirectory).value / "scala-hadoop"` to `Test / unmanagedSourceDirectories`.
  - `checkBuildPolicy` also calls `BuildPolicy.checkTestProjectDependencies`.
  - The `check` alias is unchanged.
- /home/daniel/Projects/ScholarChain/project/BuildPolicy.scala
  - New `checkTestProjectDependencies`. Every dependency a test project declares must be Test scope; the only exemption is the scala3-library that sbt adds automatically, at Versions.scala.
  - Any org.apache.hadoop or org.apache.spark dependency in a test project must use Versions.hadoop or Versions.spark.
  - An org.slf4j logging binding in a test project must use Versions.slf4jHadoop.

Structure choice: the whole adversarialTests project gets the Hadoop test runtime (forked, Java 17 opens, Hadoop jars in Test scope), so all its suites run in one forked `adversarialTests/test`. A separate config or sub-project would have added a step to the `check` alias. The cost is that the plain unit suites now also run in a forked JVM, which means one extra JVM start. I kept `scala-hadoop` as its own source root (test-engineer's layout, and it marks which tests need the Hadoop API). `scalafmtCheckAll` covers it automatically because it is a Test source directory.

Guarantees that still hold:
- Hadoop and Spark stay out of the services image and the job jars: checkGraph allows no production project to depend on a test project, and checkBundledClasspaths still covers hadoop, entityResolution, sparkAnalytics and services.
- Test-only dependencies stay Test scope: enforced by the new check.

COMMANDS RUN:
1. `sbt -batch scalafmtSbt "show adversarialTests/Test/fork" "show adversarialTests/Test/javaOptions" "show adversarialTests/Test/unmanagedSourceDirectories" checkBuildPolicy adversarialTests/Test/compile`
   - fork=true; javaOptions = jvm17Opens, -Xmx2g and the two simpleLogger properties; source dirs include tests/adversarial/src/test/scala-hadoop.
   - The first version of the new check flagged the auto-added `org.scala-lang:scala3-library:3.3.8` (compile) in all 4 test projects. I narrowed the exemption to exactly that artifact.
2. `sbt -batch scalafmtSbt checkBuildPolicy adversarialTests/Test/compile`: `checkBuildPolicy: OK (13 projects; ...)`, and the pipeline suite compiled (1 Scala source to tests/adversarial/target/scala-3.3.8/test-classes). Success.
3. Negative test, session-only `set` (no files changed), adding hadoop-client-api 3.3.0 % Test and slf4j-simple % Runtime to adversarialTests. `checkBuildPolicy` failed as intended:
   - "adversarialTests: org.apache.hadoop:hadoop-client-api:3.3.0 must use the ledger version 3.4.2 that the production module uses"
   - "adversarialTests: test project dependency org.slf4j:slf4j-simple:1.7.36 must be Test scope, found 'runtime'"
4. `sbt -batch adversarialTests/test` with no `set` overrides: `[error] Failed: Total 82, Failed 5, Errors 0, Passed 77`. AdversarialPipelineSuite ran (11 tests, 103.7 s).
5. `sbt -batch hadoop/verifyJobJar`: `verifyJobJar: OK scholarchain-hadoop-0.1.0.jar (4989 entries; Scala runtime classes=0, EMR-supplied Scala module classes=0, all scala/=0, scholarchain/shaded/scala/=3566, org/apache/spark/=0, org/apache/hadoop/=0)`.
6. `sbt -batch check`, run twice, exit 1 both times. Exact output:
```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[success] Total time: 0 s, completed Oct 22, 2026, 1:07:48 AM
[success] Total time: 4 s, completed Oct 22, 2026, 1:07:52 AM
[error] scalafmt: 3 files must be formatted (/home/daniel/Projects/ScholarChain/modules/hadoop)
[error] (hadoop / Compile / scalafmtCheck) scalafmt: 3 files must be formatted (/home/daniel/Projects/ScholarChain/modules/hadoop)
[error] Total time: 0 s, completed Oct 22, 2026, 1:07:53 AM
```
   The warnings name these files, all modified at 01:03 while hadoop-engineer was working:
   - modules/hadoop/src/main/scala/scholarchain/hadoop/text/TextNormalization.scala
   - modules/hadoop/src/main/scala/scholarchain/hadoop/sources/Normalized.scala
   - modules/hadoop/src/main/scala/scholarchain/hadoop/features/MatchFeatures.scala
   `scalafmtSbtCheck` and `adversarialTests/scalafmtCheckAll` pass, so build files and test sources are formatted.
7. To show the rest of the pipeline, I ran the remaining check steps by hand (format step and markTestRun left out): `sbt -batch checkBuildPolicy Test/compile contractTests/Test/compile integrationTests/Test/compile endToEndTests/Test/compile test`, exit 1:
```
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
[success] (Test/compile, contractTests, integrationTests, endToEndTests Test/compile: all success)
[info] Passed: Total 175, Failed 0, Errors 0, Passed 175   (core)
[info] Passed: Total 175, Failed 0, Errors 0, Passed 175   (core2_12)
[info] Passed: Total 53, Failed 0, Errors 0, Passed 53     (hadoop)
[error] Failed: Total 82, Failed 5, Errors 0, Passed 77    (adversarialTests)
[error] (adversarialTests / Test / test) sbt.TestsFailedException: Tests unsuccessful
```

TEST RESULTS: adversarialTests: 82 total, 77 passed, 5 failed, 0 errors. 82 is the 71 earlier tests plus the 11 pipeline tests.
- Pipeline suite: 11 tests, 1 failed. "mixed: two versions of one dblp key that differ in DOI are not both emitted" (AdversarialPipelineSuite.scala:610).
- XmlAdversarialSuite, 3 failed:
  - "CDATA and comments are opaque to the entity pre-pass" (:262)
  - "a fake record inside a comment or CDATA is never read, wherever the split falls" (:345)
  - "a self-closing record with attributes does not swallow the records after it" (:425)
- MissingFieldAdversarialSuite, 1 failed: "OpenAlex/Crossref: wrongly typed fields are reported, not silently treated as absent" (:289).
- That is 4 unit failures, not the 9 listed. The Unicode suite now passes, presumably because of hadoop-engineer's concurrent fixes.
- core, core2_12 and hadoop all pass. contractTests/test and markTestRun did not run because `test` failed. `.claude/.last-test-run` was not touched; `.claude/.last-test-attempt` was.

VALIDATION RESULTS:
- checkBuildPolicy: OK, and the negative test showed the new rule rejecting violations.
- hadoop/verifyJobJar: OK, with 0 Hadoop or Spark entries and the Scala runtime shaded.
- `sbt check`: FAILED, at the hadoop format step (not my files). I applied no `set` overrides for the runs that count.

VERSION LEDGER: unchanged. These ledger entries are newly referenced from adversarialTests:
- Versions.hadoop = 3.4.2
- Versions.slf4jHadoop = 1.7.36
- Versions.scala = 3.3.8

MODULE DEPENDENCY GRAPH: unchanged.
- core: none
- hadoop, entityResolution, storage: core
- sparkAnalytics: core2_12
- rag: core, storage
- services: core, storage, rag
- contractTests, adversarialTests, integrationTests, endToEndTests: test->compile on core, hadoop, entityResolution, storage, rag, services
- New external dependencies, adversarialTests only, Test scope: hadoop-client-api, hadoop-client-runtime, slf4j-simple.

ENVIRONMENT INPUTS: unchanged. The build reads no environment variables. Forked test JVMs inherit sbt's process environment, as the hadoop project's already do.

ASSUMPTIONS:
- Forking the plain adversarial unit suites is acceptable; they passed when forked.
- The forked working directory is the project base (tests/adversarial). The pipeline suite does not depend on the repo-root working directory, and it ran successfully.

RISKS:
- adversarialTests/test now takes about 105 s, mostly the LocalJobRunner suite, which makes `sbt check` slower.
- The pipeline suite writes to local temp directories inside a forked JVM with -Xmx2g; constrained machines may need more memory.

MANUAL ACTION REQUIRED:
- hadoop-engineer needs to run `sbt fmt` (or `hadoop/scalafmtAll`) on the three files above, and fix the 5 remaining adversarial defects.
- Then rerun `sbt check`.
- The pipeline suite's scaladoc still says "NOT YET WIRED" and lists the session-only commands. test-engineer may want to update it.

BLOCKED-ON OWNER: hadoop-engineer (formatting of modules/hadoop, and the production defects behind the 5 failures). No other owner is needed for the build.
BLOCKED-ON EVIDENCE: the scalafmtCheck failure on the three modules/hadoop files above, and `Failed: Total 82, Failed 5` in adversarialTests (failing tests listed under TEST RESULTS).
NEXT GATE: sbt check and code review, then human ratification
