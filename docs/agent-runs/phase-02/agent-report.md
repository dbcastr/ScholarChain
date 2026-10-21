# Phase 02 agent report: build-engineer

Archived verbatim by the orchestrator from the build-engineer final report.

```text
STATUS: COMPLETE
OWNER: build-engineer
WORK ORDER: Phase 02, create the ScholarChain sbt multi-project build and repository skeleton (docs/agent-runs/phase-02/prompt.md).

The build and skeleton are in place, and `sbt Test/compile` and `sbt check` both pass from a clean state (exit 0). One thing needs a human decision: EMR 7.14.0 runs Spark built for Scala 2.12, and Scala 3 code cannot link against that directly. My workaround (shading, described under RISKS) is untested on a real cluster. `dockerLocal` could not be run here because this user has no access to the Docker socket.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/build.sbt
- /home/daniel/Projects/ScholarChain/project/build.properties
- /home/daniel/Projects/ScholarChain/project/plugins.sbt
- /home/daniel/Projects/ScholarChain/project/Versions.scala (the single version ledger, at the path the constitution expects)
- /home/daniel/Projects/ScholarChain/project/BuildPolicy.scala (build rules that `sbt check` enforces)
- /home/daniel/Projects/ScholarChain/.scalafmt.conf
- /home/daniel/Projects/ScholarChain/.gitignore
- /home/daniel/Projects/ScholarChain/packaging/services/Dockerfile
- Empty `.gitkeep` files (all 0 bytes, no other content in other owners' directories):
  - modules/{core,hadoop,entity-resolution,spark,storage,rag,services}/src/{main,test}/scala/.gitkeep
  - tests/{contracts,integration,end-to-end,adversarial}/src/test/scala/.gitkeep
  - datasets/{scripts,schemas,samples}/.gitkeep
  - prompts/, infra/terraform/, scripts/, experiments/, load-tests/, docs/incidents/: one .gitkeep each
  - reports/{deployments,releases,dependency-updates,figures}/.gitkeep
- Not created:
  - No compose file: no emulator or test dependency needs one yet.
  - No .sbtopts or .jvmopts: JVM options for forked tests live in build.sbt.

FILES MODIFIED: none that existed before. The sbt tasks wrote .claude/.last-test-attempt and .claude/.last-test-run; no agent edited them.

COMMANDS RUN (all with `sbt -batch`, from the repository root unless noted):
1. `Test/compile` (first build load): success.
2. `check`: FAILED at scalafmtSbtCheck ("project/BuildPolicy.scala isn't formatted properly!", "project/Versions.scala isn't formatted properly!"). Afterwards only .last-test-attempt existed; .last-test-run was not created. This is real evidence that the pass marker is gated.
3. `fmt`: reformatted the build sources.
4. `check`: success.
5. Rule-violation tests in a scratch copy (/tmp/claude-1000/-home-daniel-Projects-ScholarChain/e2e7deb1-2820-4da6-9077-8190c217f2e0/scratchpad/neg1), all rejected as intended:
   - an illegal edge `rag -> sparkAnalytics`, and runtime modules reaching sparkAnalytics through it
   - logback at Compile scope
   - hadoop-common at Compile scope in storage, and Hadoop jars reaching the services runtime classpath
   - munit at Compile scope
   - a floating version `2.0.+`
   - `.scalafmt.conf` version not matching the ledger
   Result: "checkBuildPolicy: 11 violation(s)", then "1 violation(s)" for the scalafmt mismatch. `latest.release` is rejected even earlier by sbt's own resolver.
6. Scratch probe with plain `core/test` and `sparkAnalytics/test` (no marker involved):
   - A deliberately failing MUnit test was found and failed ("Failed: Total 1, Failed 1").
   - A local SparkSession (`spark.range(0,5).count() == 5`) passed from Scala 3 on Java 17 with the forked JVM options ("Passed: Total 1, Failed 0, Errors 0, Passed 1").
7. `packageJobs`: success; built scholarchain-hadoop-0.1.0.jar, scholarchain-entityResolution-0.1.0.jar and scholarchain-sparkAnalytics-0.1.0.jar. Checked with `jar tf`: each has 0 unshaded `scala/` entries, 3599 entries under `scholarchain/shaded/scala/`, and 0 `org/apache/{spark,hadoop}` entries.
8. `dockerLocal`: FAILED because of the environment, not the build. The services jar was built and staged, and the command was `docker build ... --tag scholarchain-services:57a37f18735a316b7a032634a146e047abfe86d2-dirty`, but Docker answered "ERROR: permission denied while trying to connect to the docker API at unix:///var/run/docker.sock". The services jar has 0 Spark/Hadoop entries and 725 logback entries (logback is bundled at Runtime scope, as intended).
9. `clean`, then `Test/compile`, then `check`: final verification below. Steps 7 and 8 ran before my last edit, which only swapped `sys.error` for `MessageOnlyException` on the two error paths. The final check ran after every edit.
10. Shell commands the guard blocked (I did not retry them):
    - A Write whose comment contained the text `docs/agents.md`. I wrote the same files with the Write tool instead.
    - A python heredoc editing build.sbt and project/Versions.scala, flagged as "Secret access denied". This is a false positive: no secret path was involved. I made the edits with the Edit tool.
    - Recursive `rm` of a scratch directory given as a variable.
    - `mkdir .claude` inside the scratch copy.

TEST RESULTS:
Final `sbt Test/compile` (after `sbt clean`), exact output:
[info] welcome to sbt 1.12.15 (Ubuntu Java 17.0.20.1)
[info] loading settings for project scholarchain-build from plugins.sbt...
[info] loading project definition from /home/daniel/Projects/ScholarChain/project
[info] loading settings for project scholarchain from build.sbt...
[info] resolving key references (10861 settings) ...
[info] set current project to scholarchain (in build file:/home/daniel/Projects/ScholarChain/)
[success] Total time: 8 s, completed Oct 21, 2026, 12:13:52 AM
TESTCOMPILE_EXIT=0

Final `sbt check`, exact output:
[info] welcome to sbt 1.12.15 (Ubuntu Java 17.0.20.1)
[info] loading settings for project scholarchain-build from plugins.sbt...
[info] loading project definition from /home/daniel/Projects/ScholarChain/project
[info] loading settings for project scholarchain from build.sbt...
[info] resolving key references (10861 settings) ...
[info] set current project to scholarchain (in build file:/home/daniel/Projects/ScholarChain/)
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[success] Total time: 0 s, completed Oct 21, 2026, 12:14:01 AM
[info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain)...
[info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain)...
[success] Total time: 3 s, completed Oct 21, 2026, 12:14:04 AM
[success] Total time: 0 s, completed Oct 21, 2026, 12:14:04 AM
[success] Total time: 0 s, completed Oct 21, 2026, 12:14:05 AM
[success] Total time: 0 s, completed Oct 21, 2026, 12:14:05 AM
[success] Total time: 0 s, completed Oct 21, 2026, 12:14:05 AM
[info] checkBuildPolicy: OK (12 projects; module graph, scopes, pins, mirrors)
[success] Total time: 0 s, completed Oct 21, 2026, 12:14:05 AM
[success] Total time: 1 s, completed Oct 21, 2026, 12:14:07 AM
[success] Total time: 1 s, completed Oct 21, 2026, 12:14:07 AM
[success] Total time: 1 s, completed Oct 21, 2026, 12:14:08 AM
[success] Total time: 1 s, completed Oct 21, 2026, 12:14:08 AM
[success] Total time: 1 s, completed Oct 21, 2026, 12:14:09 AM
[success] Total time: 0 s, completed Oct 21, 2026, 12:14:09 AM
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Oct 21, 2026, 12:14:09 AM
CHECK_EXIT=0
Markers: .last-test-attempt at 00:14:01.466, .last-test-run at 00:14:09.897. `git check-ignore` confirms both are ignored (.gitignore lines 21 and 22).

With zero tests: there are no test classes yet, so the `test` steps succeed without running anything and `check` currently passes on formatting, the build rules, and compilation alone. I added no placeholder test. The build-level check is `checkBuildPolicy`. The test gate starts to mean something once owners add tests; the scratch probe shows a failing MUnit test does fail the step.

VALIDATION RESULTS:
What `check` runs, in order (a failing step stops the chain, so markTestRun runs only after every step passes):
1. markTestAttempt
2. scalafmtSbtCheck
3. scalafmtCheckAll
4. contractTests/scalafmtCheckAll
5. integrationTests/scalafmtCheckAll
6. endToEndTests/scalafmtCheckAll
7. checkBuildPolicy
8. Test/compile
9. contractTests/Test/compile
10. integrationTests/Test/compile
11. endToEndTests/Test/compile
12. test
13. contractTests/test
14. markTestRun

Which tests run where:
- `test` covers the 7 modules (including core's own contract tests) and adversarialTests.
- contractTests is its own named step, so the AWS-free contract run is visible.
- integrationTests and endToEndTests are format-checked and compiled but their tests are never run by `check` (they may need emulators or AWS). Run them explicitly with `integrationTests/test` or `endToEndTests/test`.

Other aliases:
- fmt = scalafmtSbt; scalafmtAll; then scalafmtAll for contractTests, integrationTests and endToEndTests
- packageJobs = hadoop/assembly; entityResolution/assembly; sparkAnalytics/assembly
- dockerLocal = services/dockerBuildLocal

What checkBuildPolicy enforces:
- Only the edges in the CLAUDE.md table, as plain compile edges.
- No runtime module reaches hadoop or sparkAnalytics, even indirectly.
- Projects under tests/ depend on modules in Test scope only, and the root project only aggregates.
- Every declared dependency is an exact version.
- Hadoop and Spark are Provided or Test; munit is Test; logback is Runtime.
- Runtime modules declare no Hadoop or Spark, and the services runtime classpath contains none.
- Every project uses Scala 3.
- The `.scalafmt.conf` version and every Dockerfile base image match the ledger.
sbt rejects dependency cycles itself.

VERSION LEDGER (project/Versions.scala):
| Entry | Value | Note |
| scala | 3.3.8 | Scala 3 LTS |
| javaRelease | 17 | `-release 17` / `--release 17` |
| hadoop | 3.4.2 | matches EMR 7.14.0, which ships 3.4.2-amzn |
| spark | 3.5.8 | matches EMR 7.14.0, which ships 3.5.8-amzn |
| upickle | 4.4.3 | the one JSON library |
| slf4j | 2.0.17 | |
| logback | 1.5.38 | |
| munit | 1.3.6 | the one test framework |
| scalafmt | 3.11.5 | |
| javaRuntimeImage | eclipse-temurin:17.0.20.1_1-jre-noble@sha256:07fa0356cf354c5252947575f42ed42aa6fd921f36438b7bc77ad81c31c537dd | |

Pins that sbt requires outside the ledger:
- project/build.properties: sbt.version=1.12.15. I chose sbt 1.x over 2.x for plugin maturity and conventional `test` behavior. The installed 2.0.11 runner launches it without problems.
- project/plugins.sbt: sbt-scalafmt 2.6.2, sbt-assembly 2.5.0.
- .scalafmt.conf: version = "3.11.5".
- packaging/services/Dockerfile: the FROM line repeats javaRuntimeImage.

Libraries by module:
| all modules | munit (Test) |
| core | upickle |
| hadoop | hadoop-client-api and hadoop-client-runtime 3.4.2 (Provided; LocalJobRunner is present in client-runtime) |
| sparkAnalytics | spark-sql_2.13 3.5.8 (Provided) |
| storage, rag | slf4j-api |
| services | slf4j-api; logback-classic (Runtime) |
The AWS SDK and the HTTP stack are intentionally not added yet. Owners request them through build-engineer when needed.

MODULE DEPENDENCY GRAPH:
core              -> (none)
hadoop            -> core
entityResolution  -> core
sparkAnalytics    -> core
storage           -> core
rag               -> core, storage
services          -> core, storage, rag
contractTests | adversarialTests | integrationTests | endToEndTests -> all 7 modules, "test->compile" only
root "scholarchain": aggregates the 7 modules + adversarialTests; no classpath edges
There are no cycles, and storage, rag and services cannot reach hadoop or sparkAnalytics (checked).

ENVIRONMENT INPUTS:
- The build reads no environment variables.
- The only outside inputs are the `git` executable (used by dockerLocal for the commit SHA and dirty state) and the `docker` executable (dockerLocal only).
- There are no secrets, cloud endpoints, account IDs or deployment steps anywhere in the build.

PACKAGING CHOICES:
EMR job jars (packageJobs):
- sbt-assembly builds `scholarchain-<module>-<version>.jar` for hadoop, entityResolution and sparkAnalytics.
- Provided Hadoop and Spark are left out of the jars.
- The bundled Scala runtime is renamed to `scholarchain.shaded.scala.**`, so it cannot clash with the Scala 2.12 runtime on the EMR cluster.
- module-info and jar signature files are discarded.
Services image (dockerLocal):
- The services assembly jar is staged into modules/services/target/docker-context.
- The image uses the base image pinned by tag and digest.
- It runs as a fixed non-root user (uid/gid 10001), and the app files stay owned by root.
- Memory is percentage-based: `JAVA_TOOL_OPTIONS=-XX:InitialRAMPercentage=50.0 -XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError`.
- The entrypoint is `java -cp /opt/scholarchain/app.jar`, so one image serves every microservice and the ECS task supplies the main class.
- The image is tagged `scholarchain-services:<git sha>`, with `-dirty` added for uncommitted trees.

ASSUMPTIONS:
- The target runtime is Amazon EMR release emr-7.14.0. I read its component versions from the AWS release guide in this session: Hadoop 3.4.2-amzn, Spark 3.5.8-amzn on Scala 2.12.18, Java 17.
- The services run on Java 17.
- The adversarial tests will be AWS-free.

RISKS:
1. Scala 3 vs EMR Spark (high). EMR Spark is built for Scala 2.12, and Scala 3 can only link against 2.13 artifacts. So the build compiles and tests against spark-sql_2.13 3.5.8 and shades the bundled Scala runtime in the job jars.
   - This only works if spark-engineer's code passes no Scala types into Spark method signatures. In practice:
     - No `spark.implicits._` and no TypeTag/ClassTag-based Encoders.
     - No GraphX.
     - No Scala collections crossing the API boundary.
     - No Scala-varargs Spark methods such as `select(cols*)`. When those are needed, small Java helpers in modules/spark/src/main/java can call the Java-friendly overloads.
     - Use the DataFrame/Dataset Java API, `Encoders.*`, `Row`, and Java function interfaces.
   - Local tests run on a 2.13 Spark, so they cannot catch a link error that only shows up on the cluster.
   - Nothing has been verified on EMR. A bounded EMR smoke run should happen before the Spark phases close. An alternative is a Spark runtime built for Scala 2.13 (for example a custom EMR on EKS image), which is a human decision.
2. Hadoop (low). The code uses the Java API only, and the Scala runtime is shaded in the same way.
3. Test projects and Provided dependencies. The projects under tests/ do not inherit the modules' Provided Hadoop and Spark dependencies. test-engineer must ask build-engineer to add them in Test scope if needed.
4. Strict compiler settings. `-Werror` together with `-Wunused:imports,privates,locals,implicits` will turn module owners' warnings into failures.
5. Base image not pulled. Docker could not run, so the image digest came from the Docker Hub tag API and was never pulled locally.
6. Version split not fully covered. The constitution's version split (agents.md section 3) does not yet list the `.scalafmt.conf` version line or the Dockerfile FROM line. dependency-updater must bump those in lockstep with the ledger, and checkBuildPolicy fails if they drift.
7. Guard false positive. guard-dangerous.sh blocked a heredoc that only edited build.sbt and project/Versions.scala, reporting "secret-file policy". factory-engineer may want to look at which pattern matched.

MANUAL ACTION REQUIRED:
- Docker needs to be available to the user (add the user to the `docker` group, or run `sbt dockerLocal` as the human) so the image build can be checked.
- The Scala 2.12 / Scala 3 Spark approach (risk 1) needs a human decision.
- If the human wants the `.scalafmt.conf` and Dockerfile version lines covered, factory-engineer should add them to the version split in agents.md section 3 and to guard-ownership.sh.
- Nothing is committed; the human architect commits.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: sbt check and code review, then human ratification
```

## Orchestrator observation

Independent rerun by the orchestrator after the report: `sbt -batch check` ended with
`[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run`
(Oct 21, 2026, 12:15:45 AM).
