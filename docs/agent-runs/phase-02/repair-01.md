# Phase 02 repair 01: Spark on Scala 2.12, core cross-build, review findings 1-4

## What was routed

| Item | Source | Owner |
|---|---|---|
| sparkAnalytics on Scala 2.12 (matching EMR 7.14.0 Spark 3.5.8 / Scala 2.12.18); `core` cross-built for Scala 3 and 2.12; build change made in Phase 2 | Human architect decision in this session (options presented by the orchestrator: Scala 3 + Java API, 2.12, or 2.13; human chose 2.12, cross-build core, change now) | build-engineer |
| Review findings 1-4 (plugin/sbt pins unchecked; inaccurate Versions.scala comment; logging/test/JSON allowlist gaps; job-jar transitive contents unchecked) | review-report.md | build-engineer |
| Review findings 5-6 (CLAUDE.md "all tests" wording; agents.md section 3 mirror coverage) | review-report.md | factory-engineer with human decision; not routed in this repair |

Note: the human decision departs from the work order line "Scala 3 everywhere" for sparkAnalytics (and the 2.12 variant of core). The human records it in human-gate.md.

## Owner's final report (verbatim)

```text
STATUS: COMPLETE
OWNER: build-engineer
WORK ORDER: Phase 02, repair loop 01. (A) Implement the human decision: sparkAnalytics on Scala 2.12, core cross-built for Scala 3 and 2.12. (B) Fix code-reviewer findings 1-4. Findings 5 and 6 belong to factory-engineer and the human, so I left them alone.

The Spark job now compiles with Scala 2.12.18 against Spark 3.5.8, and `core` is built for both Scala 3 and 2.12. All four reviewer findings are fixed and every planted violation was rejected. On the real tree, `sbt clean`, `sbt Test/compile`, `sbt check` and `sbt packageJobs` all passed. One finding was based on a wrong example: parquet-hadoop does not pull Hadoop in transitively (details under B4).

FILES CREATED: none.

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/build.sbt
- /home/daniel/Projects/ScholarChain/project/BuildPolicy.scala
- /home/daniel/Projects/ScholarChain/project/Versions.scala
- /home/daniel/Projects/ScholarChain/project/plugins.sbt (adds sbt-projectmatrix 0.11.0)
- /home/daniel/Projects/ScholarChain/.scalafmt.conf (2.12 formatting dialect for core and spark sources)
- /home/daniel/Projects/ScholarChain/.gitignore (adds `.sbt/matrix/`, where sbt-projectmatrix puts its generated project directories)
- Unchanged: project/build.properties and packaging/services/Dockerfile.
- sbt rewrote the generated marker files .claude/.last-test-attempt and .last-test-run. No agent edited them.
- I removed one empty directory, .sbt/matrix/core3, left over from my first build load. It is a generated, ignored path.

WHAT CHANGED

A. Scala 2.12 for Spark, with core built for both versions
- sparkAnalytics now compiles with `Versions.scala212 = "2.12.18"`, the Scala version EMR 7.14.0 ships. It uses `"org.apache.spark" %% "spark-sql" % Versions.spark % Provided`, which resolves to spark-sql_2.12 3.5.8.
- The Spark job jar no longer bundles a Scala runtime and is not shaded (`assemblyPackageScala / assembleArtifact := false`).
- The hadoop and entityResolution jars stay on Scala 3 and keep the `scala.** -> scholarchain.shaded.scala.**` renaming.
- How core is built twice: I used the sbt-projectmatrix plugin (0.11.0, pinned).
  - It creates two sbt projects from the same sources in one build: `core` (Scala 3) and `core2_12` (Scala 2.12). `.defaultAxes(...)` keeps the Scala 3 one named `core`, as in CLAUDE.md.
  - sparkAnalytics depends on `core.jvm(Versions.scala212)`. Every other module depends on `core.jvm(Versions.scala)`.
  - I rejected `crossScalaVersions` because it switches versions per command (`++`). Within one build, sparkAnalytics could then never depend on the 2.12 core while the other modules depend on the Scala 3 core, and `check` could not compile and test both in one pass.
  - I rejected two hand-written projects sharing one source directory because it needs custom target and source wiring, which is the kind of settings-level workaround the reviewer warned about. projectmatrix is the standard tool for this and is built into sbt 2.
- The root aggregate includes both core projects, so `check` (Test/compile and test) builds and tests both core variants and the 2.12 sparkAnalytics.
- upickle 4.4.3 and munit 1.3.6 both resolve for 2.12 at the same pins. `show core2_12/libraryDependencies` printed `org.scala-lang:scala-library:2.12.18`, `org.scalameta:munit:1.3.6:test` and `com.lihaoyi:upickle:4.4.3`.
- Compiler options for Scala 3 are unchanged: `-encoding utf8 -release 17 -deprecation -feature -unchecked -Wunused:imports,privates,locals,implicits -Wvalue-discard -Werror`.
- Compiler options for Scala 2.12: `-encoding utf8 -release 17 -deprecation -feature -unchecked -Xsource:3 -Ywarn-unused:imports,privates,locals,implicits -Ywarn-value-discard -Xfatal-warnings`.
  - `-release 17` checks the JDK 17 API.
  - I tried `-target:17` and dropped it. Scala 2.12.18 rejects it: "Scala 2.12 cannot emit valid class files for targets newer than 8". So 2.12 class files are Java 8 (major version 52, confirmed with javap), which run on EMR's Java 17.
  - `-Xsource:3` lets core use some Scala 3 syntax, such as `import a.*`. With -Xfatal-warnings it also turns Scala 3 migration warnings into errors.
- Formatting: core and spark sources use the `scala212source3` scalafmt dialect, so Scala-3-only syntax already fails `scalafmtCheckAll`, before the compilers run.
- checkBuildPolicy's Scala rule now reads: `core2_12` and `sparkAnalytics` must equal `Versions.scala212` exactly, and every other project must equal `Versions.scala` exactly. A new rule rejects any dependency edge between two projects on different Scala versions.
- Module graph: unchanged. checkGraph maps `core2_12` back to `core` before comparing against the CLAUDE.md table, and still checks that the runtime modules never reach hadoop or sparkAnalytics, even indirectly. A new rule also fails if any expected project, including `core2_12`, is missing from the build.
- Consequence: the projects under tests/ (Scala 3) no longer have sparkAnalytics on their classpath, because Scala 2.12 and Scala 3 code cannot share one. See risk 4.

B. Reviewer findings
1. Exact plugin and sbt versions: the ledger now holds `sbt` and a `sbtPlugins` map.
   - checkMirrors reads project/build.properties and every project/*.sbt.
   - It fails when a plugin version is not an exact literal, a plugin is missing from the ledger or differs from it, a ledger plugin is not declared, a plugin is declared twice, or there is anything other than addSbtPlugin lines (for example libraryDependencies or resolvers).
   - It also fails when `sbt.version` is not exactly `Versions.sbt`.
   - A new checkLedger rule requires every ledger entry to be an exact version, and the base image to be pinned by tag and digest.
2. The project/Versions.scala comment now lists each mirrored pin and states that checkBuildPolicy enforces it, which is now true.
3. Allowlist gaps:
   - Logging implementations must be Runtime or Test scope: logback-classic and logback-core; slf4j-simple, -nop, -jdk14, -log4j12 and -reload4j; log4j-core, log4j-slf4j-impl and log4j-slf4j2-impl; reload4j; log4j:log4j.
   - A second test framework is rejected in any scope: org.scalatest, org.scalatestplus, org.scalacheck, org.specs2, utest, junit, org.junit.jupiter and vintage, org.testng, zio-test, com.disneystreaming (weaver), munit-scalacheck. munit itself must be Test scope.
   - A second JSON library is rejected in any scope: io.circe, play-json (both organizations), org.json4s, jsoniter-scala, io.spray, zio-json, jackson-module-scala, argonaut, gson, org.json.
   - These rules apply to declared dependencies only. Spark legitimately brings jackson-module-scala in transitively, but as Provided.
4. Checking what the job jars actually bundle, including transitive dependencies:
   - checkBuildPolicy reads the resolved Runtime classpath (what sbt-assembly packs) of hadoop, entityResolution and sparkAnalytics, plus services as before. It fails on any org.apache.hadoop* or org.apache.spark* artifact.
   - New rule: a job jar must not bundle any artifact that its own Provided Hadoop or Spark dependencies already supply, for example parquet, snappy or slf4j-api.
   - For sparkAnalytics it also fails if Scala packaging is turned on, or if it bundles any `_3` or `_2.13` artifact or scala3-library.
   - `packageJobs` now runs `verifyJobJar`, which opens each built jar and fails on any `org/apache/spark/` or `org/apache/hadoop/` entry, or any unshaded `scala/` entry. Shaded jars must contain the renamed runtime, and the Spark jar must contain no Scala runtime at all, shaded or not.
   - parquet-hadoop is not caught by the Hadoop rule, because there is nothing to catch. Its POM declares hadoop-client, hadoop-common and hadoop-mapreduce-client-core as `<scope>provided</scope>`. With it at Compile in hadoop, the resolved Runtime classpath has no org.apache.hadoop artifact; I listed it to confirm. It is still rejected, by the new overlap rule (snappy-java and slf4j-api). To prove the transitive Hadoop rule I used orc-core 1.9.4, which really does pull hadoop-client-api 3.3.5.

COMMANDS RUN
Scratch copy at /tmp/claude-1000/p2r1. It was made with tar, without .git, .claude or target, and the probe sources exist only there.

1. Positive probes:
   - `scalafmtCheckAll checkBuildPolicy Test/compile test`: first attempt FAILED with the `-target` error above, which I then fixed.
   - Rerun with `Test/compile test`, then `core/test core2_12/test sparkAnalytics/test`: exit 0.
     - probe.ProbeSuite (a upickle round trip) passed on both `core` and `core2_12` ("Passed: Total 1, Failed 0, Errors 0, Passed 1", each).
     - probe.SparkProbeSuite passed ("Passed: Total 1, Failed 0, Errors 0, Passed 1"). It ran a local SparkSession on Scala 2.12 / Java 17 using a `core2_12` case class with `import spark.implicits.*`, `toDS().map(_.n).reduce(_ + _) == 3` and `spark.range(0,5).count() == 5L`.
   - `packageJobs` with probe code: all three jars passed verifyJobJar. The Spark jar contained probe/, upickle/, ujson/, upack/, geny/ and META-INF/ only.
2. Planted violations (each rejected, and the scratch copy restored afterwards):
   - Scala-3-only construct: `enum Color { case Red, Green }` plus an `extension` method in core. `core/compile` passed; `core2_12/compile` failed with "expected class or object definition" at Scala3Only.scala:3:1 and 7:1, exit 1. `core2_12/scalafmtCheck` also failed: "[dialect scala212source3] `=>` expected but `,` found".
   - Floating plugin `sbt-assembly % "2.5.+"`: "project/plugins.sbt:11: plugin com.eed3si9n:sbt-assembly version '2.5.+' is not exact" and "... != Versions.sbtPlugins 2.5.0" (2 violations, exit 1).
   - Floating `sbt.version=1.12.+` (extra probe): the sbt launcher refused to load the build ("Error downloading com.eed3si9n:sbt-projectmatrix;sbtVersion=1.12.+"), exit 1. checkBuildPolicy therefore never ran; its mirror check covers exact values that differ from the ledger.
   - slf4j-simple at Compile in storage, circe-core in core, parquet-hadoop plus orc-core at Compile in hadoop, parquet-hadoop at Compile in sparkAnalytics: 18 violations, exit 1. They include:
     - "storage: logging implementation org.slf4j:slf4j-simple:2.0.17 must be Runtime (or Test), found 'compile'"
     - "core: io.circe:circe-core:0.14.10 (io.circe:*) is a second JSON library ..." (the same for core2_12)
     - "hadoop bundles org.apache.hadoop:hadoop-client-api:3.3.5 (transitively) ..."
     - "sparkAnalytics bundles org.apache.parquet:parquet-hadoop:1.13.1, which its Provided Hadoop/Spark dependencies already supply on EMR ..." (plus parquet-column, -common, -encoding, -jackson, -format-structures, snappy-java, aircompressor, zstd-jni, slf4j-api, audience-annotations)
   - parquet-hadoop alone at Compile in hadoop: 2 violations, exit 1. "hadoop bundles org.xerial.snappy:snappy-java:1.1.8.3, which its Provided ... already supply" and the same for org.slf4j:slf4j-api:1.7.22. The wall-clock line read 6832 s; the machine appears to have slept during that run.
   - Extra probe: scalatest at Test in rag, rag on Scala 3.7.3, sparkAnalytics on 2.12.20: 11 violations. They include "rag: org.scalatest:scalatest:3.2.19 ... second test framework", "rag: scalaVersion 3.7.3 must be Scala 3 Versions.scala (3.3.8)", "sparkAnalytics: scalaVersion 2.12.20 must be Versions.scala212 (2.12.18)", and edge-mixing errors such as "edge sparkAnalytics -> core2_12 mixes Scala 2.12.20 and 2.12.18".
   - Extra probe: Scala packaging turned back on for the Spark jar. checkBuildPolicy: "sparkAnalytics job jar must not bundle scala-library (EMR supplies Scala 2.12)". `sparkAnalytics/verifyJobJar`: "2615 unshaded scala/ entries". Both exit 1.

Real tree:
3. `sbt -batch fmt`: exit 0 (reformatted project/BuildPolicy.scala).
4. `sbt -batch packageJobs`: exit 0.
   - "verifyJobJar: OK scholarchain-hadoop-0.1.0.jar (4220 entries; scala/=0, scholarchain/shaded/scala/=3599, org/apache/spark/=0, org/apache/hadoop/=0)"
   - entityResolution: the same counts.
   - "verifyJobJar: OK scholarchain-sparkAnalytics-0.1.0.jar (497 entries; scala/=0, scholarchain/shaded/scala/=0, org/apache/spark/=0, org/apache/hadoop/=0)"
   - Independent `jar tf | grep -c` counts:
     | Jar | entries | ^scala/ | ^scholarchain/shaded/scala/ | ^org/apache/spark/ | ^org/apache/hadoop/ |
     | hadoop | 4220 | 0 | 3599 | 0 | 0 |
     | entityResolution | 4220 | 0 | 3599 | 0 | 0 |
     | sparkAnalytics | 497 | 0 | 0 | 0 | 0 |
   - Spark jar top level: 320 upickle/, 78 ujson/, 58 upack/, 38 geny/, 2 META-INF/, 1 utf8.json.
5. `sbt -batch clean`: exit 0.
6. `sbt -batch Test/compile`: exit 0 (output below).
7. `sbt -batch check`: exit 0 (output below).
8. Hygiene: modules/** and tests/** contain only 0-byte .gitkeep files. `git check-ignore` confirms that both markers and .sbt/matrix/ are ignored.

TEST RESULTS
`sbt -batch Test/compile` (after `sbt clean`), exact output:
[info] welcome to sbt 1.12.15 (Ubuntu Java 17.0.20.1)
[info] loading settings for project scholarchain-build from plugins.sbt...
[info] loading project definition from /home/daniel/Projects/ScholarChain/project
[info] loading settings for project scholarchain from build.sbt...
[info] resolving key references (11755 settings) ...
[info] set current project to scholarchain (in build file:/home/daniel/Projects/ScholarChain/)
[success] Total time: 8 s, completed Oct 21, 2026, 9:11:14 AM
TESTCOMPILE_EXIT=0

`sbt -batch check`, exact output:
[info] welcome to sbt 1.12.15 (Ubuntu Java 17.0.20.1)
[info] loading settings for project scholarchain-build from plugins.sbt...
[info] loading project definition from /home/daniel/Projects/ScholarChain/project
[info] loading settings for project scholarchain from build.sbt...
[info] resolving key references (11755 settings) ...
[info] set current project to scholarchain (in build file:/home/daniel/Projects/ScholarChain/)
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[success] Total time: 0 s, completed Oct 21, 2026, 9:11:25 AM
[info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain)...
[info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain)...
[success] Total time: 4 s, completed Oct 21, 2026, 9:11:29 AM
[success] Total time: 0 s, completed Oct 21, 2026, 9:11:30 AM
[success] Total time: 0 s, completed Oct 21, 2026, 9:11:30 AM
[success] Total time: 0 s, completed Oct 21, 2026, 9:11:30 AM
[success] Total time: 0 s, completed Oct 21, 2026, 9:11:30 AM
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
[success] Total time: 1 s, completed Oct 21, 2026, 9:11:31 AM
[success] Total time: 1 s, completed Oct 21, 2026, 9:11:32 AM
[success] Total time: 1 s, completed Oct 21, 2026, 9:11:33 AM
[success] Total time: 1 s, completed Oct 21, 2026, 9:11:34 AM
[success] Total time: 1 s, completed Oct 21, 2026, 9:11:35 AM
[success] Total time: 1 s, completed Oct 21, 2026, 9:11:36 AM
[success] Total time: 0 s, completed Oct 21, 2026, 9:11:36 AM
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Oct 21, 2026, 9:11:36 AM
CHECK_EXIT=0

Markers: .last-test-attempt at 09:11:25.585 and .last-test-run at 09:11:36.482 (-0500). The real tree still has no test classes, so the test steps run nothing there. The scratch probes above show that tests are discovered and run on both core variants and on the 2.12 sparkAnalytics.

VALIDATION RESULTS
- The order of the `check` steps is unchanged (14 steps, markTestAttempt first and markTestRun last). The root aggregate now includes core, core2_12 and sparkAnalytics (2.12).
- What checkBuildPolicy now enforces:
  - every expected project exists, including core2_12
  - the CLAUDE.md edges, with variants mapped back to their module
  - runtime modules never reach batch modules, even indirectly
  - projects under tests/ use Test-scope edges only, and the root only aggregates
  - no edge joins two different Scala versions
  - Scala versions are exact per project
  - declared dependencies use exact versions, correct scopes (EMR Provided, munit Test, logging implementations Runtime or Test), and no second test framework or JSON library
  - runtime modules declare no Hadoop or Spark
  - the classpaths bundled by the job jars and services contain no Hadoop or Spark, even transitively
  - job jars do not bundle what their Provided dependencies already supply
  - Scala runtime handling of the job jars is correct
  - every ledger entry is exact
  - the mirrors match: build.properties, plugins.sbt, .scalafmt.conf, Dockerfile FROM
- packageJobs = `hadoop/verifyJobJar; entityResolution/verifyJobJar; sparkAnalytics/verifyJobJar`, so each job jar is built and its contents checked.
- dockerLocal was not rerun. The services setup is unchanged, and Docker is still unavailable to this user, as in the first run.

VERSION LEDGER (project/Versions.scala)
| Entry | Value | Mirror |
| scala | 3.3.8 | |
| scala212 (new) | 2.12.18 | must equal EMR 7.14.0's Spark Scala |
| javaRelease | 17 | |
| hadoop | 3.4.2 | |
| spark | 3.5.8 | |
| upickle | 4.4.3 | resolves for both Scala 3 and 2.12 |
| slf4j | 2.0.17 | |
| logback | 1.5.38 | |
| munit | 1.3.6 | resolves for both Scala 3 and 2.12 |
| scalafmt | 3.11.5 | .scalafmt.conf |
| sbt (new) | 1.12.15 | project/build.properties |
| sbtPlugins (new) | org.scalameta:sbt-scalafmt 2.6.2; com.eed3si9n:sbt-assembly 2.5.0; com.eed3si9n:sbt-projectmatrix 0.11.0 (new plugin) | project/plugins.sbt |
| javaRuntimeImage | eclipse-temurin:17.0.20.1_1-jre-noble@sha256:07fa0356cf354c5252947575f42ed42aa6fd921f36438b7bc77ad81c31c537dd | packaging/services/Dockerfile |

Libraries by project:
| every project | munit (Test) |
| core, core2_12 | upickle |
| hadoop | hadoop-client-api and hadoop-client-runtime 3.4.2 (Provided) |
| sparkAnalytics | spark-sql_2.12 3.5.8 (Provided) |
| storage, rag | slf4j-api |
| services | slf4j-api; logback-classic (Runtime) |

The plugin and sbt versions are written twice by necessity: plugins.sbt and build.properties are read before project/Versions.scala is compiled, so they cannot reference it. checkBuildPolicy keeps the copies identical.

MODULE DEPENDENCY GRAPH
| Project | Scala | Depends on |
| core | 3.3.8 | nothing |
| core2_12 (same sources as core) | 2.12.18 | nothing |
| hadoop | 3.3.8 | core |
| entityResolution | 3.3.8 | core |
| sparkAnalytics | 2.12.18 | core2_12 (logical edge: sparkAnalytics -> core) |
| storage | 3.3.8 | core |
| rag | 3.3.8 | core, storage |
| services | 3.3.8 | core, storage, rag |
| contractTests, adversarialTests, integrationTests, endToEndTests | 3.3.8 | core, hadoop, entityResolution, storage, rag, services ("test->compile" only) |
| root `scholarchain` | | no classpath edges; aggregates core, core2_12, hadoop, entityResolution, sparkAnalytics, storage, rag, services, adversarialTests |

The logical graph is identical to CLAUDE.md. There are no cycles, and storage, rag and services cannot reach hadoop or sparkAnalytics.

ENVIRONMENT INPUTS
- Unchanged. The build reads no environment variables.
- Its only outside inputs are the `git` and `docker` executables, used by dockerLocal only.
- There are no secrets, endpoints, account IDs or deployment steps in the build.

PACKAGING CHOICES
- hadoop and entityResolution (Scala 3): fat jars with the Scala runtime renamed to `scholarchain.shaded.scala.**`.
- sparkAnalytics (Scala 2.12): a fat jar with no Scala runtime and no shading. It contains only the module, core2_12 and the upickle 2.12 family (upickle, ujson, upack, geny).
- Each job jar's contents are checked by verifyJobJar.
- The services image is unchanged: pinned base image, non-root uid 10001, heap set as a percentage of container memory.

ASSUMPTIONS
- EMR emr-7.14.0 runs Spark 3.5.8-amzn on Scala 2.12.18 with Java 17, from my earlier reading of the release guide, which I did not re-read in this run.
- Scala 2.12 patch releases are binary compatible in both directions. upickle 4.4.3 for 2.12 is compiled against scala-library 2.12.20 and munit against 2.12.21, but sbt pins scala-library to 2.12.18, and EMR supplies 2.12.18 at runtime.
- Java 8 class files emitted by 2.12 are acceptable on EMR's Java 17.

RISKS
1. The earlier high-severity risk (Scala 3 code linking against EMR's Scala 2.12 Spark) is resolved for sparkAnalytics. It now compiles, tests and packages against spark-sql_2.12 3.5.8 with EMR's own Scala runtime, so `spark.implicits`, Encoders and Scala collections can be used normally. It is still unverified on a real EMR cluster; a bounded EMR smoke run should happen before the Spark phases close.
2. Code in core must compile under both Scala 3 and Scala 2.12 (with -Xsource:3). Shared sources under modules/core/src/main/scala must avoid:
   - enum
   - given/using, and extension methods
   - top-level definitions (def, val or type outside an object)
   - opaque types, and union or intersection types (`A | B`, `A & B`)
   - match types and type lambdas
   - `export` clauses
   - trait parameters
   - `inline` and Scala 3 macros, and `derives` clauses
   - braceless (indentation) syntax, and `then` or `do` control syntax
   - 2.13-only standard library APIs, for example `scala.jdk.CollectionConverters` (use `scala.collection.JavaConverters` or a small compat shim), `LazyList`, `ArraySeq` and `IterableOnce` (2.12 still uses `TraversableOnce`), and 2.13-only collection methods.
   Use implicits, sealed traits with case objects, and companion objects instead. projectmatrix also supports `src/main/scala-3/` and `src/main/scala-2.12/` for version-specific files, which domain-engineer can use with code review. Both compilers and the scala212source3 formatter reject violations in `check`.
3. Tooling: compile errors in core can be duplicated or show up only in the 2.12 build. Tools may show core twice; projectmatrix's generated project directories live under the ignored .sbt/matrix/.
4. The cross-module test projects (Scala 3) no longer have sparkAnalytics or core2_12 on their classpath; Scala 2.12 and Scala 3 cannot share one classpath. Cross-module Spark tests must go through the versioned data contracts (files and schemas), as CLAUDE.md rule 2 already prefers. If test-engineer needs compile-time access to Spark code, build-engineer can add a separate Scala 2.12 test project, which would be a module-graph change for review and ratification.
5. The new rule that job jars must not bundle what their Provided dependencies supply is strict. For example, a Compile-scope slf4j-api in hadoop or sparkAnalytics will fail because Hadoop and Spark already supply it; job owners should declare such libraries Provided. If a job truly needs a newer copy, that is a build change, and shading it is possible.
6. The dependency rules (logging, test framework, JSON) apply to declared dependencies only, apart from the Hadoop/Spark and Provided-overlap checks on bundled classpaths. A library added transitively at Compile scope (for example a JSON library underneath an SDK) is not flagged; code review remains the backstop.
7. Spark local tests print verbose INFO logging (Spark's default log4j2 setup). This is harmless; spark-engineer may add a test log4j2 configuration under modules/spark/src/test/resources.
8. Carried over:
   - `-Werror` / `-Xfatal-warnings` with unused warnings will fail on owners' warnings
   - the Docker base image digest has never been pulled locally
   - the shading caveats remain for the Scala 3 hadoop and entityResolution jars, which call only Hadoop's Java API
   - the agents.md section 3 version split does not cover the .scalafmt.conf and Dockerfile lines (reviewer finding 6)
9. New mirrors: Versions.sbt and Versions.sbtPlugins are written twice (ledger and build.properties/plugins.sbt). Both are dependency-updater's per the section 3 split, so a bump stays inside its own territory, but it must edit both in the same change or `check` fails.

MANUAL ACTION REQUIRED
- Human: confirm that sbt-projectmatrix 0.11.0 (a new build plugin) and the new ledger entries (`scala212`, `sbt`, `sbtPlugins`) are accepted.
- factory-engineer, with human ratification: project/Versions.scala now also holds `sbt` and `sbtPlugins` mirrors. The agents.md section 3 table may want to say that dependency-updater edits both the ledger value and its mirror (build.properties or plugins.sbt) together. guard-ownership.sh paths are unchanged.
- Human: decide whether a Scala 2.12 cross-module test project for Spark is wanted (risk 4).
- Human: make Docker available so dockerLocal can be checked (unchanged).
- Nothing is committed; the human architect commits.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: sbt check and code review, then human ratification
```

## Orchestrator rerun evidence

`sbt -batch check` after the repair, run by the orchestrator:

```text
[success] Total time: 0 s, completed Oct 21, 2026, 9:13:27 AM
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Oct 21, 2026, 9:13:27 AM
EXIT=0
```

## Next

Re-review by code-reviewer of the repaired build; its verdict is archived as review-report-02.md.
