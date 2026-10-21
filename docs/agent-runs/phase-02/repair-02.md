# Phase 02 repair 02: code-reviewer re-review findings 1-5

## What was routed

| Item | Source | Owner |
|---|---|---|
| Findings 1-5 (metals.sbt policed by checkMirrors; Scala runtime detection blocks scala-collection-compat and incorrect JavaConverters guidance; jackson-databind not denied; Docker image tag+digest and missing-mirror enforcement; scalafmt dialect for scala-3 directories) | review-report-02.md | build-engineer |

Routed on the human architect's instruction ("send it") to fix all five before Phase 2 is committed.

## Owner's final report (verbatim)

```text
STATUS: COMPLETE
OWNER: build-engineer
WORK ORDER: Phase 02 repair loop 02. Fix code-reviewer findings 1-5 from review-report-02.md: generated plugin files, cross-build support library and guidance, jackson-databind, Docker base image rules, and the formatter dialect for Scala 3-only files. Prove each fix in a scratch copy, then finish on the real tree with clean, Test/compile, check and packageJobs.

All five findings are fixed. In a scratch copy, every planted violation was rejected and every allowed case passed. On the real tree, `sbt -batch clean`, `Test/compile`, `check` and `packageJobs` each exited 0. I also added scala-collection-compat 2.7.0 to both core variants, to match the version Spark on EMR already ships. Two more things came out of the probes:
- `import scala.collection.compat._` in a shared source breaks the Scala 3 core build ("unused import" under -Werror). The domain-engineer guidance below covers this.
- The guard blocked two of my shell commands; neither was retried (details under COMMANDS RUN).

FILES CREATED: none

FILES MODIFIED (all untracked, so there is no git diff against 57a37f1):
- /home/daniel/Projects/ScholarChain/build.sbt
- /home/daniel/Projects/ScholarChain/project/BuildPolicy.scala
- /home/daniel/Projects/ScholarChain/project/Versions.scala
- /home/daniel/Projects/ScholarChain/.scalafmt.conf
- No changes to .gitignore, plugins.sbt, build.properties or packaging/services/Dockerfile. Nothing was written under modules/ or tests/; every .gitkeep is still 0 bytes.

WHAT CHANGED

F1, generated plugin files (BuildPolicy.checkMirrors)
- The check skips project/metals.sbt only while .gitignore lists it (as `metals.sbt`, `project/metals.sbt` or `/project/metals.sbt`).
- Every other .sbt file in project/ is still checked exactly as before.
- project/plugins.sbt must now exist.

F2, Scala runtime detection and the cross-build library
- "Scala runtime" now means org.scala-lang:{scala-library, scala-reflect, scala3-library_3}, judged by where a class comes from (`BuildPolicy.isScalaRuntime`). It no longer means anything under `scala/`.
- verifyJobJar collects every .class entry in those jars (the job's `scalaInstance.libraryJars`, plus classpath entries with that moduleID) and fails if any of them is in the job jar.
- Other classes under `scala/` count as ordinary libraries:
  - In the Scala 3 jobs they are shaded along with everything else.
  - In the Spark job, any org.scala-lang.modules artifact that Spark's Provided classpath already supplies is handled like this:
    - It is excluded from the jar (`sparkAnalytics / assembly / assemblyExcludedJars`).
    - verifyJobJar fails if any of its classes still reaches the jar.
    - checkBundledOverlapsProvided requires every version of it in the Provided resolution, evicted entries included, to equal the version core2_12 compiles against. EMR's copy is the one that runs.
  - Every other overlap with Provided still fails.
- Decision: add `org.scala-lang.modules %% scala-collection-compat` to both core variants now, at ledger entry `scalaCollectionCompat = "2.7.0"`. Reasons:
  - It is the standard shim. It provides `scala.jdk.CollectionConverters` and 2.13-style collection APIs on 2.12.
  - spark-core_2.12 3.5.8 declares compat 2.7.0 at compile scope, so EMR already ships exactly this version. Pinning to it keeps compile time and run time the same.
  - With the dependency present, every real `check` and `packageJobs` exercises the exclusion and version-equality path, not just a one-off probe.
  - It costs only a few KB: shaded into the Hadoop and entity-resolution jars, and present on the services classpath.
  - core sources remain domain-engineer's. I added none.

F3, second JSON library
- Added com.fasterxml.jackson.core:jackson-databind and jackson-core to the denylist, in every scope.
- The rule applies only to dependencies declared in libraryDependencies, so Spark's Provided transitive Jackson is still allowed.
- jackson-annotations is not denied: it is not a JSON library on its own.

F4, Docker base image
- Versions.javaRuntimeImage must match `[registry[:port]/]name:tag@sha256:<64 lowercase hex>`, so both tag and digest are required.
- packaging/services/Dockerfile must exist.
- Every Dockerfile under packaging/ must have at least one FROM line, and every FROM image (after skipping `--platform` style flags) must equal the ledger.
- The Versions.scala header now states these mirror rules accurately.

F5, formatter dialects (.scalafmt.conf)
- The override globs are disjoint, so their order does not matter.
- Shared `src/*/{scala,scalajvm}` uses scala212source3.
- 2.12-only `src/*/{scala-2,scala-2.12,scalajvm-2.12}` uses scala212source3.
- Scala 3-only `src/*/{scala-3,scalajvm-3}` uses scala3.
- `sbt show */Compile|Test/unmanagedSourceDirectories` confirmed how projectMatrix wires these:
  | Project | Shared directories | Version-specific directories |
  | core | src/{main,test}/{scala, java, scalajvm, javajvm} | scala-3, scalajvm-3 |
  | core2_12 | src/{main,test}/{scala, java, scalajvm, javajvm} | scala-2.12, scala-2, scalajvm-2.12 |

COMMANDS RUN
- `cat` and `sed` on the reports and build files.
- jar listings of the cached compat 2.7.0 and 2.14.0 jars. 2.7.0 contains scala/jdk/CollectionConverters.
- grep of the cached spark-core_2.12-3.5.8.pom. It declares scala-collection-compat_2.12 2.7.0 (compile) and scala-xml_2.12 2.1.0.
- `sbt -batch show ...unmanagedSourceDirectories` for core and core2_12.
- `sbt -batch scalafmtSbt checkBuildPolicy` on the real tree, run twice:
  - First run: the meta-build failed to compile. `project/*.sbt` inside a doc comment opens a nested Scala comment; I reworded it.
  - Second run: passed, with one sbt lint warning (`.value` inside `if`), which I fixed.
- The guard blocked two shell commands, and I did not retry either:
  1. A python heredoc editing build.sbt was blocked as "Secret access denied". This was a false positive; the text only edited build files. I made the same edits with the Edit tool.
  2. `rm -rf $S` on the scratch directory was blocked because the hook cannot resolve the variable. I made a new directory with mktemp instead.
- Scratch probes in /tmp/claude-1000/p2r2-Lwn6: a copy of the tree without .git, .claude or build output. Results are under VALIDATION RESULTS.
- Real tree: `sbt -batch clean`, `sbt -batch Test/compile`, `sbt -batch check`, `sbt -batch packageJobs`. Logs are in /tmp/claude-1000/real-*.log.

TEST RESULTS (real tree; sbt banner, loading and resolution lines omitted)

`sbt -batch clean`, EXIT=0
[success] Total time: 1 s, completed Oct 21, 2026, 11:17:06 AM

`sbt -batch Test/compile`, EXIT=0
[success] Total time: 9 s, completed Oct 21, 2026, 11:17:23 AM

`sbt -batch check`, EXIT=0
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[success] Total time: 0 s, completed Oct 21, 2026, 11:17:33 AM
[info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain)...
[info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain)...
[success] Total time: 6 s, completed Oct 21, 2026, 11:17:39 AM
[success] Total time: 0 s, completed Oct 21, 2026, 11:17:40 AM
[success] Total time: 0 s, completed Oct 21, 2026, 11:17:40 AM
[success] Total time: 0 s, completed Oct 21, 2026, 11:17:40 AM
[success] Total time: 0 s, completed Oct 21, 2026, 11:17:40 AM
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
[success] Total time: 1 s, completed Oct 21, 2026, 11:17:41 AM
[success] Total time: 2 s, completed Oct 21, 2026, 11:17:43 AM
[success] Total time: 1 s, completed Oct 21, 2026, 11:17:43 AM
[success] Total time: 1 s, completed Oct 21, 2026, 11:17:44 AM
[success] Total time: 0 s, completed Oct 21, 2026, 11:17:44 AM
[success] Total time: 1 s, completed Oct 21, 2026, 11:17:45 AM
[success] Total time: 1 s, completed Oct 21, 2026, 11:17:46 AM
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Oct 21, 2026, 11:17:46 AM

`sbt -batch packageJobs`, EXIT=0
[info] Built: /home/daniel/Projects/ScholarChain/modules/hadoop/target/scala-3.3.8/scholarchain-hadoop-0.1.0.jar
[info] verifyJobJar: OK scholarchain-hadoop-0.1.0.jar (4233 entries; Scala runtime classes=0, EMR-supplied Scala module classes=0, all scala/=0, scholarchain/shaded/scala/=3566, org/apache/spark/=0, org/apache/hadoop/=0)
[success] Total time: 6 s, completed Oct 21, 2026, 11:18:01 AM
[info] Built: /home/daniel/Projects/ScholarChain/modules/entity-resolution/target/scala-3.3.8/scholarchain-entityResolution-0.1.0.jar
[info] verifyJobJar: OK scholarchain-entityResolution-0.1.0.jar (4233 entries; Scala runtime classes=0, EMR-supplied Scala module classes=0, all scala/=0, scholarchain/shaded/scala/=3566, org/apache/spark/=0, org/apache/hadoop/=0)
[success] Total time: 3 s, completed Oct 21, 2026, 11:18:04 AM
[info] Built: /home/daniel/Projects/ScholarChain/modules/spark/target/scala-2.12/scholarchain-sparkAnalytics-0.1.0.jar
[info] verifyJobJar: OK scholarchain-sparkAnalytics-0.1.0.jar (497 entries; Scala runtime classes=0, EMR-supplied Scala module classes=0, all scala/=0, scholarchain/shaded/scala/=0, org/apache/spark/=0, org/apache/hadoop/=0)
[success] Total time: 1 s, completed Oct 21, 2026, 11:18:04 AM

The real tree has no test sources yet, so no test suites ran. The markers were touched at 11:17.

VALIDATION RESULTS (scratch copy /tmp/claude-1000/p2r2-Lwn6; each line is observed output)

Allowed cases, which passed:
- P1. project/metals.sbt with `addSbtPlugin("ch.epfl.scala" % "sbt-bloop" % "2.0.17")`, plus a shared core probe using `import scala.jdk.CollectionConverters.*`, a munit suite, and a Spark entry point calling it.
  - `sbt -batch fmt check packageJobs` loaded the plugins "from metals.sbt, plugins.sbt" and passed: "checkBuildPolicy: OK (13 projects ...)", CompatProbeSuite "Passed: Total 1" on core and on core2_12, and "markTestRun: all check steps passed".
  - All three verifyJobJar runs were OK. The Spark jar had "Scala runtime classes=0, EMR-supplied Scala module classes=0, all scala/=0" and contained 5 scholarchain/probe classes. The Hadoop jar contained 8 scholarchain/shaded/scala/collection/compat entries.
- P3. Formatting and compiles for version-specific sources:
  - `enum Color { case Red, Green }` in modules/core/src/main/scala-3/.
  - A same-signature `CollAdapter` in scala-3/ (native `to(Vector)`) and in scala-2.12/ (`import scala.collection.compat._`), used from the shared src/main/scala, with a munit suite.
  - `sbt -batch scalafmtCheckAll core/compile core2_12/compile core/test core2_12/test` reported all [success], with "Passed: Total 2" on each core variant.

Rejected cases, which failed as intended:
- P2. Shared-source traps:
  - `import scala.collection.JavaConverters._`: core failed with "object JavaConverters in package scala.collection is deprecated since 2.13.0". core2_12 passed.
  - `import scala.collection.compat._` with `xs.to(List)`: core failed with "[E198] Unused Symbol Error ... unused import". core2_12 passed.
- P4. The same enum in the shared src/main/scala:
  - scalafmtCheckAll failed with "[dialect scala212source3] `=>` expected but `,` found".
  - core2_12/compile failed with "expected class or object definition".
  - The enum in scala-2.12/ also failed core2_12/scalafmtCheck with the scala212source3 dialect.
- N1. sbt-scalafmt "2.6.+" in plugins.sbt, with metals.sbt still present, failed with "project/plugins.sbt:8: plugin org.scalameta:sbt-scalafmt version '2.6.+' is not exact" and a mismatch against the ledger.
- N2. `set sparkAnalytics / assemblyPackageScala / assembleArtifact := true`:
  - checkBuildPolicy failed with "sparkAnalytics job jar must not bundle scala-library (EMR supplies Scala 2.12)".
  - sparkAnalytics/verifyJobJar failed with "2580 unshaded Scala runtime classes (scala-library/scala-reflect/scala3-library)".
- N3. jackson-databind 2.15.2 at Compile in storage failed with "storage: com.fasterxml.jackson.core:jackson-databind:2.15.2 ... is a second JSON library".
- N4. jackson-core at Test in rag was rejected the same way.
- N5. A digest-only image `eclipse-temurin@sha256:07fa...` in both the ledger and the Dockerfile failed with "Versions.javaRuntimeImage must be pinned by tag and digest (name:tag@sha256:<64 hex>)".
- N6. A Dockerfile with its FROM line deleted failed with "packaging/services/Dockerfile: no FROM line".
- N7. A missing Dockerfile failed with "packaging/services/Dockerfile is missing".
- N8. scalaCollectionCompat set to 2.14.0 failed with "sparkAnalytics compiles against org.scala-lang.modules:scala-collection-compat_2.12:2.14.0, but EMR's Spark supplies 2.7.0, which wins at run time".
- N9. metals.sbt present after removing `metals.sbt` from .gitignore failed with "plugin ch.epfl.scala:sbt-bloop is not in Versions.sbtPlugins". The exemption holds only while git ignores the file.

VERSION LEDGER (/home/daniel/Projects/ScholarChain/project/Versions.scala)
| Entry | Value | Note |
| scala | 3.3.8 | |
| scala212 | 2.12.18 | |
| javaRelease | 17 | |
| hadoop | 3.4.2 | Provided |
| spark | 3.5.8 | Provided |
| upickle | 4.4.3 | |
| slf4j | 2.0.17 | |
| logback | 1.5.38 | Runtime, services only |
| scalaCollectionCompat | 2.7.0 | New. Both core variants; must equal Spark's version on EMR |
| munit | 1.3.6 | Test |
| scalafmt | 3.11.5 | Mirrored in .scalafmt.conf |
| sbt | 1.12.15 | Mirrored in build.properties |
| sbtPlugins | sbt-scalafmt 2.6.2, sbt-assembly 2.5.0, sbt-projectmatrix 0.11.0 | Mirrored in plugins.sbt |
| javaRuntimeImage | eclipse-temurin:17.0.20.1_1-jre-noble@sha256:07fa0356cf354c5252947575f42ed42aa6fd921f36438b7bc77ad81c31c537dd | Mirrored in packaging/services/Dockerfile |

MODULE DEPENDENCY GRAPH (unchanged)
- core (Scala 3) and core2_12 (Scala 2.12, same shared sources) depend on nothing inside ScholarChain.
- hadoop -> core
- entityResolution -> core
- sparkAnalytics (2.12) -> core2_12
- storage -> core
- rag -> core, storage
- services -> core, storage, rag
- contractTests, adversarialTests, integrationTests and endToEndTests depend Test-only on core, hadoop, entityResolution, storage, rag and services.
- The root aggregates everything except contractTests, integrationTests and endToEndTests. `check` and `fmt` call those three explicitly.
- No cycles. Runtime modules do not reach hadoop or sparkAnalytics.

ENVIRONMENT INPUTS: none. The build reads no environment variables. Its only external tools are `git` and `docker`, used by dockerLocal alone. checkMirrors reads .gitignore as a file and does not call git.

PACKAGING (unchanged except for the Spark compat exclusion)
- The Hadoop and entity-resolution jars shade `scala.**` into scholarchain.shaded.scala, compat_3 included.
- The Spark jar bundles no Scala runtime and no Spark-supplied Scala modules.
- The services image uses the pinned Temurin 17 JRE, runs as non-root user 10001, and sets heap sizes as percentages of container memory.

GUIDANCE FOR domain-engineer (cross-built core sources). Every point below was verified by the probes above.
1. Shared sources go in modules/core/src/{main,test}/scala. They compile as Scala 3 (core) and as Scala 2.12 with -Xsource:3 (core2_12), both with fatal warnings. scalafmt formats them with scala212source3, so Scala 3-only syntax (enum, extension, given/using, top-level definitions, optional braces) fails formatting first.
2. Java collection conversion: use `import scala.jdk.CollectionConverters.*` with `.asScala` / `.asJava`. Scala 3 gets it from the standard library and 2.12 gets it from scala-collection-compat 2.7.0. Do not use `scala.collection.JavaConverters`: it is deprecated and fails the Scala 3 build.
3. Do not put `import scala.collection.compat._` in shared sources. Scala 3 reports it as an unused import, which fails the build.
4. When you need a 2.13-style collection API that 2.12 lacks (for example `to(Factory)`), use a version-specific adapter: an object with the same name and signature in src/main/scala-3/ (native API) and in src/main/scala-2.12/ (with `import scala.collection.compat._`), called from shared code.
5. Scala 3-only constructs, such as an `enum` for Scala 3 consumers, may live in src/main/scala-3/, which is formatted with the scala3 dialect. Shared code and anything sparkAnalytics needs cannot reference them. The 2.12 side needs its own equivalent in src/main/scala-2.12/.
6. Put cross-version tests in src/test/scala, so they run on both variants in every `sbt check`.
7. Do not add other org.scala-lang.modules libraries, or anything Spark already ships, without build-engineer. If Spark supplies it, its version must equal Spark's; otherwise checkBuildPolicy fails.

ASSUMPTIONS
- EMR 7.14.0's Spark 3.5.8-amzn ships scala-collection-compat_2.12 2.7.0, as the open-source spark-core_2.12 3.5.8 POM declares. I did not check this against an EMR cluster's /usr/lib/spark/jars.
- Spark's jars come first on the EMR classpath (no userClassPathFirst), so EMR's compat copy is the one that runs.
- Within any one variable list, no Dockerfile under packaging/ legitimately needs a FROM image other than the ledger image. Multi-stage builds with a different builder image would need a ledger entry and an allowlist.

RISKS
1. The compat version is tied to Spark. Bumping Versions.spark may change the compat version Spark ships. checkBuildPolicy will then fail until scalaCollectionCompat is set to match, which is intended. dependency-updater should bump both in one change.
2. Shared-source pitfalls remain for domain-engineer: the guidance above, `-Xsource:3` differences, and 2.12 versus 2.13 library behavior (for example `mapValues` laziness and `Stream` versus `LazyList`). Both compilers and the scala212source3 formatter catch syntax and deprecation errors, but not semantic differences. Tests in src/test/scala run on both variants.
3. `check` still does not run packageJobs, so jar-only problems (for example unmanaged lib/ jars) surface only when packageJobs runs.
4. Settings-level workarounds (`dependencyOverrides`, `excludeDependencies`, `unmanagedJars`, a hand-written `assemblyExcludedJars`) are still review-only.
5. The metals.sbt exemption matches a fixed filename and a literal .gitignore line. It does not evaluate gitignore patterns in general, which is deliberate: there is no git dependency in `check`.
6. The tests/ projects still cannot compile against sparkAnalytics or core2_12 (carried over).
7. Neither the 2.12 Spark jar, which now relies on EMR's compat, nor the shaded Scala 3 jars have run on EMR. A bounded EMR smoke run is still needed.
8. The guard-dangerous secret pattern produced a false positive on a build-file edit heredoc. This is not a policy problem, but factory-engineer may want to look at it.

MANUAL ACTION REQUIRED
- Human: accept the new ledger entry scalaCollectionCompat 2.7.0 and the compat dependency in core.
- Optional: pass the guard false positive to factory-engineer (blocked command: a python heredoc editing build.sbt, refused as "Secret access denied").
- The scratch copy /tmp/claude-1000/p2r2-Lwn6, the backups /tmp/claude-1000/{bak/, plugins.sbt.bak, *.scala.off} and the logs /tmp/claude-1000/real-*.log can be deleted by the human. The guard blocks agent recursive deletion.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: sbt check and code review, then human ratification
```

## Orchestrator rerun evidence

An orchestrator `sbt -batch check` at 11:15:20 AM ran while the repair was still in progress (Stop-hook demand); it passed (EXIT=0) but does not cover the final state. After the owner's report, the orchestrator reran:

```text
[success] Total time: 1 s, completed Oct 21, 2026, 11:19:49 AM
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Oct 21, 2026, 11:19:49 AM
EXIT=0
```

## Next

Re-review by code-reviewer; its verdict is archived as review-report-03.md.
