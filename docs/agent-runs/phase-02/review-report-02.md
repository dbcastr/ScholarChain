# Phase 02 review report 02: code-reviewer re-review after repair 01

Archived verbatim by the orchestrator from the code-reviewer final report.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Re-review of the Phase 02 build after repair loop 01. The tree is uncommitted on top of 57a37f1; docs/agent-runs/phase-02/** is excluded. I verified findings 1-4, the human-approved split (Scala 2.12 Spark plus a cross-built core), packaging, compiler, formatter and ledger settings, hygiene, and any regressions.
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN (read-only):
- `cat` on prompt.md, review-report.md, repair-01.md, build.sbt, project/{BuildPolicy.scala,Versions.scala,plugins.sbt,build.properties}, .scalafmt.conf, .gitignore and packaging/services/Dockerfile.
- `git status --porcelain --untracked-files=all`, `git diff --stat 57a37f1`, and `find` for non-empty .gitkeep files and non-generated files.
- `find` in the local coursier cache for the spark-core_2.12 3.5.8 POM and the scala-lang modules.
- The guard blocked two follow-up commands that would have read that POM: a shell variable assignment, and a `grep` whose `<artifactId>` pattern it parsed as a redirect. I did not retry either. Finding 2 below does not depend on what that POM says.

TEST RESULTS: Not run; the reviewer is read-only. I rely on the orchestrator's rerun recorded in repair-01.md: `sbt -batch check` ended with "markTestRun: all check steps passed" at Oct 21, 2026, 9:13:27 AM, EXIT=0. The owner also reported "checkBuildPolicy: OK (13 projects ...)". 13 is the count I expect: 7 modules, core2_12, 4 test projects and the root.

VALIDATION RESULTS:
1. Earlier findings 1-4: FIXED.
   - F1, plugin and sbt pins (BuildPolicy.scala:320-387):
     - Every line in project/*.sbt must be a literal `addSbtPlugin("o" % "n" % "v")` with an exact version.
     - The rule rejects `%%`, values held in variables, pins split over several lines, `libraryDependencies`/`resolvers` lines, duplicates, plugins missing from the ledger, ledger entries with no matching plugin, and version mismatches.
     - sbt.version must appear exactly once and equal Versions.sbt (:339-350). A floating sbt.version stops the launcher before the check can run, which is acceptable.
     - checkLedger (:293-318) requires every library, sbt and plugin entry to be an exact release.
   - F2: the Versions.scala:7-18 comment now matches what is enforced. One nit about Dockerfile FROM lines is in finding 4.
   - F3: the logging, test-framework and JSON lists are enforced on declared dependencies in every project (BuildPolicy.scala:67-117, 199-224). One gap remains (finding 3).
   - F4, bundled classpaths:
     - Runtime/managedClasspath excludes Provided and includes the transitive libraries of inter-project dependencies, so it matches what sbt-assembly packs. checkBundledClasspaths (:230-235) checks it for hadoop, entityResolution, sparkAnalytics and services.
     - checkBundledOverlapsProvided (:243-255) adds the overlap rule.
     - verifyJobJar (build.sbt:136-146, BuildPolicy.scala:407-430) inspects the built jar entries during packageJobs.
2. Cross-build: CORRECT AND CONTAINED.
   - core is a projectMatrix over Seq(Versions.scala, Versions.scala212), with defaultAxes keeping the plain id `core` (build.sbt:192-198).
   - sparkAnalytics depends on `core.jvm(Versions.scala212)` only (:216). hadoop, entityResolution, storage, rag and services, plus the tests via `allModules`, use `core.jvm(Versions.scala)` (:181, 201, 212, 225, 231, 237).
   - checkEdgeScalaVersions (:188-197) rejects any edge between projects on different Scala versions. This covers a Scala 3 module or test project depending on core2_12, and sparkAnalytics depending on the Scala 3 core.
   - checkScalaVersions (:284-290) pins each project's version exactly, and checkProjectsPresent (:137-140) requires core2_12 to exist.
   - checkGraph maps core2_12 back to core, so the logical graph matches the CLAUDE.md table. Runtime modules are checked transitively for reaching hadoop or sparkAnalytics (:176-183).
   - The root aggregate includes `core.projectRefs` and sparkAnalytics (:296-306), so `scalafmtCheckAll`, `Test/compile` and `test` in `check` cover core, core2_12 and sparkAnalytics.
   - Scala-3-only syntax in core fails `check` twice: the scala212source3 formatting dialect (.scalafmt.conf:95-97) rejects it, and so does the core2_12 compile. The owner's planted `enum`/`extension` probe produced both errors.
3. Packaging: SOUND.
   - The Spark job sets `assemblyPackageScala / assembleArtifact := false` with no shading (build.sbt:161-164).
   - checkJobScalaRuntime (:261-282) rejects re-enabling Scala packaging and rejects `_3`, `_2.13` and scala3-* artifacts.
   - verifyJobJar rejects org/apache/{spark,hadoop}/ entries and unshaded scala/ entries. It requires shaded entries in the hadoop and entityResolution jars and none in the Spark jar.
   - The hadoop and entityResolution jars keep `scala.** -> scholarchain.shaded.scala.@1` (:152-157).
   - Spark is spark-sql_2.12 3.5.8 Provided (:221).
4. Compiler options for 2.12 (build.sbt:67-82): reasonable, with the same strictness intent as Scala 3. The ledger entries scala212 2.12.18, sbt 1.12.15 and sbtPlugins (including sbt-projectmatrix 0.11.0) are exact and mirrored. .scalafmt.conf applies scala212source3 to core and spark sources and keeps sbt1 for .sbt files.
5. No application logic.
   - Content files are only in build-engineer territory: build.sbt, project/{BuildPolicy.scala,Versions.scala,plugins.sbt,build.properties}, .scalafmt.conf, .gitignore and packaging/services/Dockerfile.
   - All 31 .gitkeep files are 0 bytes.
   - modules/** and tests/** hold only .gitkeep files and target/ build output.
   - No tracked file changed against 57a37f1.
   - .sbt/matrix/ is ignored and does not show as untracked.
6. Regressions: the tests/ projects lose sparkAnalytics and core2_12 (build.sbt:177-182). This is disclosed, and consistent with CLAUDE.md, which says "may depend on any module", not "must". I list it as a risk, not a finding.

VERDICT: APPROVE (no critical or major findings)

FINDINGS: severity | file:line | failure input | expected impact | owning agent
1. minor | /home/daniel/Projects/ScholarChain/project/BuildPolicy.scala:353 (`root / "project" * "*.sbt"`) together with /home/daniel/Projects/ScholarChain/.gitignore:10 (`metals.sbt`) | A developer opens the repo in VS Code with Metals. Metals auto-generates project/metals.sbt containing `addSbtPlugin("ch.epfl.scala" % "sbt-bloop" % "<ver>")`. | checkMirrors reports "plugin ch.epfl.scala:sbt-bloop is not in Versions.sbtPlugins", so `sbt check` fails locally even though the committed tree is clean. The build already gitignores this generated file but still polices it. Fix: check only project/plugins.sbt, or skip git-ignored generated files such as metals.sbt. | build-engineer
2. minor | /home/daniel/Projects/ScholarChain/project/BuildPolicy.scala:415 and :421 (any `scala/` entry counts as an "unshaded Scala runtime"), and :250 (only org `org.scala-lang` is exempt from the overlap rule) | domain-engineer adds `"org.scala-lang.modules" %% "scala-collection-compat"`, the usual shim for cross-building, or another org.scala-lang.modules library to core so shared code compiles on 2.12 and 3. | Its classes live under `scala/collection/compat/`. If Spark does not provide it, sparkAnalytics/verifyJobJar fails with a misleading "N unshaded scala/ entries" error; if Spark does provide it, the overlap rule fails `check` instead. Either way core cannot use the standard compat library, although the owner's RISK 2 recommends "a small compat shim". Separately, that RISK 2 advice to "use scala.collection.JavaConverters" in shared sources would fail the Scala 3 core under `-deprecation -Werror` (the API has been deprecated since 2.13), so the guidance needs correcting. Fix: identify the runtime precisely (entries from org.scala-lang scala-library and scala-reflect) or allowlist known module packages, and correct the guidance. | build-engineer
3. minor | /home/daniel/Projects/ScholarChain/project/BuildPolicy.scala:105-117 | Declare `"com.fasterxml.jackson.core" % "jackson-databind" % "2.x.y"` at Compile in storage, rag or services. | checkBuildPolicy passes, so a second JSON library reaches the Scala codebase. jackson-module-scala is denied, but plain jackson-databind (the most common one) is not. If you add it, scope the rule to declared dependencies, since Spark legitimately supplies jackson-databind as Provided. | build-engineer
4. minor | /home/daniel/Projects/ScholarChain/project/BuildPolicy.scala:314 | `Versions.javaRuntimeImage = "eclipse-temurin@sha256:<digest>"` (no tag). | `image.contains(":")` is always true once "@sha256:" is present, so the "pinned by tag and digest" rule only checks the digest. Also, the "fails when a mirror is missing" sentence in Versions.scala:9-10 does not hold for Dockerfiles: deleting the FROM line or the Dockerfile produces no error. Low impact, because the digest is the real pin. | build-engineer
5. minor | /home/daniel/Projects/ScholarChain/.scalafmt.conf:95 (`glob:**/modules/core/src/**.scala` -> scala212source3) | A version-specific file such as modules/core/src/main/scala-3/Foo.scala containing `enum`, which projectMatrix compiles only for Scala 3. The owner's RISK 2 explicitly offers this route. | scalafmtCheckAll parses it with the 2.12 dialect and fails `check`, so the documented route does not work. Fix: add overrides that put `**/src/*/scala-3/**` back on the scala3 dialect, or withdraw the guidance. | build-engineer

ASSUMPTIONS:
- EMR 7.14.0 ships Spark 3.5.8 on Scala 2.12.18 with Java 17. This is the owner's reading; I did not verify it.
- Runtime/managedClasspath matches what sbt-assembly bundles. This is standard sbt behavior, and the owner's jar entry counts are consistent with it.
- The behavior of the planted violations is taken from the owner's report. I did not rerun them.

RISKS:
- `check` does not run packageJobs or verifyJobJar. Problems that only show in the built jar (finding 2, unmanaged lib/ jars) are caught only when packageJobs runs.
- The Provided-overlap rule is strict by design. A Compile dependency in core2_12 that Spark also supplies, slf4j-api for example, makes `check` fail for sparkAnalytics. The fix then needs `excludeDependencies` in sparkAnalytics, and checkBuildPolicy does not inspect that setting.
- Policy checks still cover declared dependencies and edges only. Settings-level workarounds (`allDependencies`, `dependencyOverrides`, `unmanagedJars`, `excludeDependencies`) remain review-only.
- The tests/ projects cannot compile against sparkAnalytics. Cross-module Spark tests must go through data contracts, or through a 2.12 test project added as a ratified build change.
- Neither the 2.12 Spark jar nor the shaded Scala 3 Hadoop jars have run on EMR. A bounded EMR smoke run is still needed before the Spark phases close.
- The new `sbt` and `sbtPlugins` mirrors widen the gap noted in earlier finding 6 for dependency-updater and the agents.md section 3 table (factory-engineer).

MANUAL ACTION REQUIRED:
- Human: accept sbt-projectmatrix 0.11.0 and the new ledger entries, and decide whether a 2.12 cross-module test project is wanted.
- Route findings 1-5 (all minor) to build-engineer. Earlier findings 5-6 remain with factory-engineer and the human.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator routes the minor findings to build-engineer, either now or as a follow-up. The human ratifies Phase 02 and commits.
```
