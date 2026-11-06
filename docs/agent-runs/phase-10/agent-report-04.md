# Phase 10 agent report 04: build-engineer (build prerequisites, repair-03)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: build-engineer
WORK ORDER: Phase 10 repair-03, prerequisite build items. (1) Forward the six new config placeholders. (2) Give services Test-scope access to rag's and storage's test sources, and allow exactly that in checkGraph while proving the services jar and Runtime classpath are unchanged. (3) Check that jdk.httpserver is in the services base image.

Summary: all three items are done and `sbt check` passed (EXIT=0) with markTestRun touching the marker. The services jar I rebuilt after the change is byte-identical to the one built before it. jdk.httpserver is present in the pinned base image, so the image is unchanged. The new test->test edges need code review and your ratification.

FILES CREATED: none
FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/build.sbt
- /home/daniel/Projects/ScholarChain/project/BuildPolicy.scala
(Nothing under packaging/ changed. I did not touch the uncommitted core or services work.)

What changed:
1. **Placeholders.** `configPlaceholderEnv` now has the six new names, in the order they appear in the example YAML: SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID, SCHOLARCHAIN_SERVICES_ER_RUN_ID, SCHOLARCHAIN_DDB_QUERY_JOB_TABLE, SCHOLARCHAIN_DDB_IDEMPOTENCY_TABLE, SCHOLARCHAIN_QUERY_JOB_QUEUE_URL, SCHOLARCHAIN_QUERY_JOB_DLQ_URL. The header comment now says 33 names instead of 27.
   - **Other lists of placeholder names:** the only other list in my files is `ragIntegrationForwardedEnv`. It is built as `ragIntegrationEnv ++ configFileEnv ++ configPlaceholderEnv`, so the six names are now also forwarded to the opt-in ragIntegration test JVM. I kept it that way on purpose:
     - That suite loads a full v1 deployment config through ConfigLoader, and `servicesRuntime` is now a required section built on these placeholders. Without forwarding, the config would not resolve.
     - ragIntegration's pre-fork guard (`unforwardedPlaceholders`) would also refuse any real deployment file that uses them.
     - The values are run IDs, queue URLs and table names, not secrets.
   - storageIntegration forwards only its own SCHOLARCHAIN_STORAGE_IT* names and does not use ConfigLoader, so it should not get them. The Dockerfile lists no environment names. At runtime the ECS task definitions (infra-engineer) must supply these six; that is a downstream note, not a build item.

2. **services test edges.** `services.dependsOn(core, storage % "compile->compile;test->test", rag % "compile->compile;test->test")`. In BuildPolicy:
   - `testFixtureEdges` holds exactly services→rag and services→storage, by exact project id.
   - `checkGraph` accepts those two edges only as a plain compile edge or exactly `compile->compile;test->test` (either order, each half once). Every other non-compile edge is still rejected.
   - New `checkNoTestArtifacts` fails if any project's Test class directory, any `test-classes` directory, or any test-only library (munit, other test frameworks, sso/ssooidc) is on the services Compile, Runtime or assembly classpath. It runs in checkBuildPolicy and, for the assembly input, in verifyServicesJar.
   - New `checkTestFixtureClasspath` fails if rag's or storage's test classes disappear from services/Test.
   - New `checkPolicySelfTest` runs the rules on made-up inputs inside every `sbt check`. Allowed cases: plain edges, the two fixture edges, and the reversed mapping order. Rejected cases: services→core test->test, rag→storage test->test, test->test alone, `test->compile`, `compile->test`, an extra runtime mapping, a duplicated mapping, a test-classes dir, munit, and sso.
   - "services/Test" was added to `checkRuntimeClasspaths`, which checks for one AWS SDK version and no Netty or second HTTP client.

3. **jdk.httpserver.** Docker 29.9.1 is available. Running `docker run --rm --entrypoint java eclipse-temurin:17.0.20.1_1-jre-noble@sha256:07fa0356cf354c5252947575f42ed42aa6fd921f36438b7bc77ad81c31c537dd --list-modules` exited 0 with 71 modules. Exact line (line 49): `jdk.httpserver@17.0.20.1`. `java -version` in the same image prints `OpenJDK Runtime Environment Temurin-17.0.20.1+1 (build 17.0.20.1+1)`.

COMMANDS RUN (one sbt server via `sbt --client`; it has been shut down, `sbt --client shutdown` printed "disconnected", and no sbt process remains):
- Before the change: `services/verifyServicesJar` (OK, 18352 entries), then `export` of services Runtime, Compile and Test fullClasspath.
- The docker `--list-modules` and `-version` commands above.
- After the change: `reload; checkBuildPolicy` (OK).
- Classpath exports after the change, plus `show services/assembly/fullClasspath`.
- Deleted the services jar, then reran `services/verifyServicesJar`, then compared jar entries.
- Leak test, in-session only: `set services / Runtime / internalDependencyClasspath ++= (rag / Test / exportedProducts).value; checkBuildPolicy`, then `reload; checkBuildPolicy`.
- `scalafmtSbtCheck` (success), then `check`, then `shutdown`.

TEST RESULTS (`sbt check`, observed this run, EXIT=0, full log at /tmp/claude-1000/-home-daniel-Projects-ScholarChain/be43b2bc-ca98-439e-83e8-a11a2d0d68e3/scratchpad/check.log):
  [info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
  [info] checkBuildPolicy: OK (13 projects; policy self-test, module graph, services test-fixture edges (no test artifacts on services Compile/Runtime/assembly), Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
  [info] Passed: Total 344, Failed 0, Errors 0, Passed 344
  [info] Passed: Total 344, Failed 0, Errors 0, Passed 344
  [info] Passed: Total 78, Failed 0, Errors 0, Passed 78
  [info] Passed: Total 130, Failed 0, Errors 0, Passed 130
  [info] Passed: Total 296, Failed 0, Errors 0, Passed 296, Ignored 2
  [info] Passed: Total 249, Failed 0, Errors 0, Passed 249, Ignored 3
  [info] Passed: Total 101, Failed 0, Errors 0, Passed 101
  [info] Passed: Total 119, Failed 0, Errors 0, Passed 119
  [info] Passed: Total 135, Failed 0, Errors 0, Passed 135
  [info] Passed: Total 3, Failed 0, Errors 0, Passed 3
  [info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
  [success] elapsed time: 401 s (0:06:41.0)
- Totals: 1799 passed, 0 failed, 0 errors, 5 ignored.
- Marker times: .last-test-attempt 16:26:25, .last-test-run 16:33:06 (2026-11-05). No source edits after that.
- core 344, core2_13 344, services 78 and contractTests 3 match the earlier reports. Because the module output is interleaved in the log, I am not attributing the other totals to specific modules.

VALIDATION RESULTS:
- **Jar unchanged.** Before and after, the services jar has the same SHA-1 (49913eb2348a474aed8ab296b5f57c828536bf6c), the same sbt-assembly hash (ef31be0b42078196faaa4fc999cf295f921a54a6), and identical sorted entry lists (18352 entries each). verifyServicesJar reports OK.
- **Classpaths unchanged.** services Runtime and Compile fullClasspath are identical before and after. The assembly fullClasspath equals the Runtime classpath (56 entries). None of the three contains a test-classes entry.
- **services/Test gained exactly four entries:** rag test-classes, storage test-classes, sso-2.57.6.jar and ssooidc-2.57.6.jar. So rag's and storage's test classes and their test-scope libraries reach services tests, and nothing leaks into Compile or Runtime. munit was already there through commonSettings.
- **The leak check works.** Adding rag's test classes to services Runtime in-session made checkBuildPolicy fail with 2 violations (services/Runtime and services/assembly contain `.../modules/rag/target/scala-3.3.8/test-classes`). It passed again after reload.
- **Test discovery.** services/test runs only services' own suites (78); rag's and storage's suites are not re-run through the edge.

VERSION LEDGER: unchanged (/home/daniel/Projects/ScholarChain/project/Versions.scala). Scala 3.3.8 and 2.13.17, Hadoop 3.4.2, Spark 4.1.1, upickle 4.4.3, slf4j 2.0.17, slf4jHadoop 1.7.36, logback 1.5.38, AWS SDK 2.57.6, munit 1.3.6, scalafmt 3.11.5, sbt 1.12.15, plugins sbt-scalafmt 2.6.2, sbt-assembly 2.5.0, sbt-projectmatrix 0.11.0, javaRuntimeImage eclipse-temurin:17.0.20.1_1-jre-noble@sha256:07fa0356….

MODULE DEPENDENCY GRAPH: same modules and compile edges as the CLAUDE.md table. core (and core2_13) has none. hadoop, entityResolution, storage → core; sparkAnalytics → core2_13; rag → core, storage; services → core, storage, rag. The only change: services→storage and services→rag now also carry `test->test` (Test scope only). Test projects → modules via `test->compile`. No cycles. Runtime modules do not reach hadoop or sparkAnalytics (checked).

ENVIRONMENT INPUTS: unchanged apart from the six names forwarded by ragIntegration (opt-in, never run by `sbt check`): 8 storageIntegration names; 7 SCHOLARCHAIN_RAG_IT* names; SCHOLARCHAIN_CONFIG_FILE; and now 33 configPlaceholderEnv names. git and docker on PATH for dockerLocal.

ASSUMPTIONS:
- These names carry non-secret identifiers only.
- services needs rag and storage fixtures only. I gave no test->test edge to core because none was requested.

RISKS:
- checkBuildPolicy now reads services Compile, Runtime and assembly fullClasspath, so it compiles core, storage, rag and services main code before the `Test/compile` step. A main compile error will now show up inside checkBuildPolicy. Total work is the same.
- I ran the image check only for this host's platform of the multi-arch digest. If ECS runs a different architecture, rerun the check there.

MANUAL ACTION REQUIRED:
- Human ratification of the services→rag and services→storage `test->test` edges (CLAUDE.md rule 4, a change to module edges).
- Code review of build.sbt and BuildPolicy.scala.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: sbt check and code review, then human ratification. Per repair-03, the pending routing is storage-engineer, then rag-engineer, then the service-engineer rerun, then code-reviewer.
```
