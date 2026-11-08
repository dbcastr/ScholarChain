# Phase 11 agent report 02: build-engineer, repair-03 (B1)

Archived verbatim by the orchestrator from the build-engineer's final report.

```text
STATUS: COMPLETE
OWNER: build-engineer
WORK ORDER: Phase 11, repair-03, item B1. Add a Scala 2.13 cross-module test project `sparkAdversarialTests` at `tests/spark-adversarial`, so test-engineer can write Spark known-graph adversarial tests under tests/**.

**Summary:** The project is in place and compiles. checkBuildPolicy passes. Its tests will run inside `sbt check`. `sbt check` stops at the `test` step with only the known failures: adversarialTests 3 failed, and contractTests 1 failed when run explicitly. Nothing new fails.

**Decision: the tests run in `sbt check`, aggregated by the root like adversarialTests.**
- Reason: the running build shows sbt's rule that only one forked test JVM runs at a time across the whole build. `sbt -batch "show Global/concurrentRestrictions"` printed "Limit all to 12", "Limit forked-test-group to 1", "Limit assembly to 1".
- So hadoop, sparkAnalytics, adversarialTests and sparkAdversarialTests never fork their 2 GB test JVMs at the same time. Peak memory is the sbt JVM plus one fork, so the new project adds time, not peak memory.
- I put that rule explicitly in build.sbt (`Global / concurrentRestrictions += Tags.limit(Tags.ForkedTestGroup, 1)`), because this decision depends on it.
- Measured during this `sbt check`: /usr/bin/time reports a maximum resident set of 2,118,820 kB (about 2.0 GB) for the largest single process. Wall time was 6:55. Before the run the machine had 11,962 MB total and about 7,787 MB available.
- Because it is aggregated, `fmt`, `check`'s format checks, `Test/compile` and `test` cover it. No extra alias was needed.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/tests/spark-adversarial/src/test/scala/.gitkeep (empty, 0 bytes)

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/build.sbt
  - New project `sparkAdversarialTests`:
    - Built with `testProject`, so it has no Compile sources.
    - `scalaVersion := Versions.scala213`.
    - dependsOn `sparkAnalytics % "test->compile"` and `core.jvm(Versions.scala213) % "test->compile"`.
    - Uses `forkedJvmTests`: forked JVM, the Java 17 opens, `-Xmx2g`.
    - Declares `"org.apache.spark" %% "spark-sql" % Versions.spark % Test`. munit comes in at Test scope through commonSettings.
  - Added to the root aggregate.
  - The forked-test limit described above, stated explicitly.
  - checkBuildPolicy has a new check: the assembly inputs of the three job jars (hadoop, entityResolution, sparkAnalytics) must not contain any project's test class directory or any Test-only library.
  - Comments updated.
- /home/daniel/Projects/ScholarChain/project/BuildPolicy.scala
  - `sparkAdversarialTests` added to `testProjects` and to `scala213Projects`.
  - New `testProjectAllowedDeps`: sparkAdversarialTests may depend on exactly `sparkAnalytics` and `core2_13`, and checkGraph enforces this. All edges of a test project must still be `test->...`.
  - New checkGraph rule: no project may depend on any test project.
  - `isAutoScalaLibrary` now depends on the project: a 2.13 project is allowed scala-library at Versions.scala213, every other project scala3-library at Versions.scala.
  - The policy self-test now covers these rules on synthetic inputs, which checkBuildPolicy runs:
    - 7 graph cases: the exact edges are accepted. Rejected are a compile edge to sparkAnalytics, an edge to hadoop, an edge to storage, sparkAnalytics depending on the test project, adversarialTests depending on it, and services depending on it with test->test.
    - 4 checkTestProjectDependencies cases: the automatic 2.13 scala-library plus Test-scope spark-sql is accepted. Rejected are Provided spark-sql, spark-sql off the ledger version, and a compile-scope 2.13 scala-library in a Scala 3 test project.
- /home/daniel/Projects/ScholarChain/.scalafmt.conf: fileOverride `"glob:**/tests/spark-adversarial/src/**.scala"` with `runner.dialect = scala213source3`.
- `sbt fmt` changed nothing else. I compared md5 checksums of all .scala and .sbt files before and after: only project/BuildPolicy.scala, my own file, changed. No test, hook, or docs/agent-runs file was touched.

COMMANDS RUN (each `sbt -batch`, one at a time; no sbt or forked JVM is still running, checked with pgrep):
1. `sbt -batch "show Global/concurrentRestrictions"`: printed the rules quoted above.
2. `sbt -batch fmt`: [success] for every step.
3. `sbt -batch "Test/compile" ... "show sparkAdversarialTests/Test/fullClasspath" ...`: exit 0, `[success] Total time: 4 s`. The `projects` list includes sparkAdversarialTests. Its classpath holds its own test-classes, modules/spark classes, modules/core jvm-2.13 classes, munit_2.13 1.3.6 and spark-sql_2.13 4.1.1. scalaInstance is 2.13.17.
4. `sbt -batch check`: exit 1, failing only at the `test` step. Details under TEST RESULTS.
5. `sbt -batch "sparkAdversarialTests/test" "contractTests/test"`: sparkAdversarialTests/test gave `[success] Total time: 1 s` with no suites yet. contractTests failed as expected (below).
- One command was blocked by the guard hook: an `ls` of the two test-marker files, wrapped around a check run. I did not retry it and did not touch the markers. I reran `sbt check` without that `ls`.

TEST RESULTS (from `sbt check`, plus the explicit run):
- markTestAttempt ran first (touched .last-test-attempt).
- scalafmtSbtCheck, scalafmtCheckAll, and the format checks of contractTests, integrationTests and endToEndTests: all [success].
- checkBuildPolicy: `checkBuildPolicy: OK (14 projects; policy self-test, module graph, services test-fixture edges (no test artifacts on services Compile/Runtime/assembly), no test artifacts in job jar inputs, Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)`
- Test/compile (root aggregate, new project included) and the Test/compile of the three explicit test projects: all [success].
- `test`, by project. The summary lines don't name projects, so I matched them to projects by summing munit's per-suite lines by package:

| Project | Total | Failed | Ignored |
|---|---|---|---|
| core | 363 | 0 | 0 |
| core2_13 | 363 | 0 | 0 |
| hadoop | 101 | 0 | 0 |
| entityResolution | 130 | 0 | 0 |
| sparkAnalytics | 119 | 0 | 0 |
| storage | 381 | 0 | 2 |
| rag | 260 | 0 | 3 |
| services | 194 | 0 | 0 |
| sparkAdversarialTests | 0 (no suites yet) | 0 | 0 |
| adversarialTests | 274 | 3 | 0 |

- The adversarialTests summary line: "Failed: Total 274, Failed 3, Errors 0, Passed 271". These are exactly the known failures:
  - GraphAdversarialSuite "supporting-work rows that name another researcher pair do not back the edge" (:353, D1)
  - GraphAdversarialSuite "supporting-work rows of another window do not back the edge" (:368, D1)
  - EntityResolutionAdversarialSuite "duplicate DOI: a contract-valid WORK candidate of two records sharing one DOI does not abort the run" (:456, D2, SELF_PAIR MatchDecision)
- `contractTests/test` and `markTestRun` did not run, because the alias stops at the first failing step. So .last-test-run was not updated.
- contractTests run explicitly: "Failed: Total 5, Failed 1, Errors 0, Passed 4". The failure is ExampleConfigContractSuite "entityResolution.policyVersion names the ER policy that entity resolution implements" (:75, 'er-v1' vs er-policy-v2), the known D3.

VALIDATION RESULTS: every step through Test/compile passed, including the new project, and checkBuildPolicy passed with its extended self-test. Only the known failures appeared: D1 (2) and D2 (1) in adversarialTests, D3 (1) in contractTests. Nothing new.

VERSION LEDGER: no entries added or changed. The new project uses existing entries: Versions.scala213 = 2.13.17, Versions.spark = 4.1.1 (spark-sql, Test), Versions.munit (munit_2.13 resolved 1.3.6), and upickle 4.4.3 through core2_13.

MODULE DEPENDENCY GRAPH (production edges unchanged):
- core -> (none); core2_13 = core built for 2.13
- hadoop -> core
- entityResolution -> core
- sparkAnalytics -> core2_13
- storage -> core
- rag -> core, storage
- services -> core, storage (compile->compile;test->test), rag (compile->compile;test->test)
- contractTests, adversarialTests, integrationTests, endToEndTests -> core, hadoop, entityResolution, storage, rag, services (all test->compile; Scala 3)
- NEW: sparkAdversarialTests (Scala 2.13) -> sparkAnalytics (test->compile), core2_13 (test->compile); exactly these two, enforced.
- No project depends on any test project (enforced). The root only aggregates. Runtime modules don't reach hadoop or sparkAnalytics.

ENVIRONMENT INPUTS: unchanged. The new project reads no environment variables. `sbt check` stays AWS-free; the new project uses only local Spark.

ASSUMPTIONS:
- The forked JVM's working directory is tests/spark-adversarial, which is sbt's default. Tests that need repository-root-relative files, such as modules/spark/config, must resolve them from there.
- `test->compile` does not expose sparkAnalytics's test fixtures (SparkFixture, KnownGraphs, and its log4j2.properties). test-engineer builds its own fixture under tests/spark-adversarial. To quiet Spark's INFO logging, test-engineer can add `tests/spark-adversarial/src/test/resources/log4j2.properties` in its own territory.
- No .scala file exists under the new glob yet, so the new scalafmt fileOverride has not been exercised. It mirrors the existing modules/spark override.

RISKS:
- Pre-existing, not introduced here: munit 1.3.6 depends on scala-library 2.13.18. So the Test classpaths of the 2.13 projects carry scala-library and scala-reflect 2.13.18, while scalaInstance and EMR use 2.13.17. This is already true for sparkAnalytics/Test, and the new project inherits it. The Compile classpath and the job jar are unaffected: Compile has 2.13.17, and the job jar bundles no scala-library. A version-only fix is for dependency-updater; a structural one (for example, pinning scala-library on Test classpaths) is for build-engineer, if wanted.
- `sbt check` will take longer once suites exist, because the new forked tests run one at a time after the other forks. Each forked Spark JVM is capped at -Xmx2g.
- checkBuildPolicy now resolves the job assembly classpaths. That compiles the main sources of hadoop, entityResolution and sparkAnalytics slightly earlier, which Test/compile does anyway.

MANUAL ACTION REQUIRED:
- Review and commit with the rest of Phase 11. Nothing was committed.
- Optional, for documentation-engineer: any docs listing the cross-module test projects can add sparkAdversarialTests. CLAUDE.md's "tests/ ... any module, Test scope only" row already covers it, so no constitutional change is needed.

BLOCKED-ON OWNER: none. The known failures belong to other owners and were routed earlier: D1 to spark-engineer or storage-engineer, D2 to entity-resolution-engineer, D3 to domain-engineer.
BLOCKED-ON EVIDENCE: none.
NEXT GATE: sbt check and code review, then human ratification. test-engineer can now write suites under tests/spark-adversarial/src/test/scala (scala213source3 dialect, -Xsource:3, munit).
```
