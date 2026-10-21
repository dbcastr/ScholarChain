# Phase 02 review report 03: code-reviewer re-review after repair 02

Archived verbatim by the orchestrator from the code-reviewer final report.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Re-review of the Phase 02 build after repair loop 02. The tree is uncommitted on top of 57a37f1, and docs/agent-runs/phase-02/** is excluded. I checked whether the five minor findings from review-report-02 are fixed, checked the new compat dependency and the domain-engineer guidance, checked territory, and looked for regressions.
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN (all read-only):
- Read review-report-02.md, repair-02.md, build.sbt, project/{BuildPolicy.scala,Versions.scala,plugins.sbt,build.properties}, .scalafmt.conf, .gitignore and packaging/services/Dockerfile.
- `git status --porcelain --untracked-files=all`, `git diff --stat 57a37f1`, and `find` for non-.gitkeep files under modules/ and tests/, and for .gitkeep files that are not empty.
- `grep` on the cached spark-core_2.12-3.5.8.pom and spark-parent_2.12-3.5.8.pom.
- `find` for scala-collection-compat 2.7.0 in the coursier cache.

TEST RESULTS: I did not run tests; the reviewer is read-only. I rely on the recorded reruns:
- Owner on the real tree: `sbt -batch clean`, `Test/compile`, `check` and `packageJobs`, each EXIT=0. All three verifyJobJar runs were OK.
- Orchestrator: `sbt -batch check` at Oct 21, 2026, 11:19:49 AM printed "markTestRun: all check steps passed", EXIT=0.
- The planted-violation probes P1-P4 and N1-N9 come from the owner's report. I did not rerun them.

VALIDATION RESULTS:
1. F1, metals.sbt: FIXED.
   - BuildPolicy.scala:416-426 skips only a file named exactly `metals.sbt` (:378), and only while .gitignore has the exact line `metals.sbt`, `project/metals.sbt` or `/project/metals.sbt`.
   - project/plugins.sbt is now required (:422-423).
   - Every other project/*.sbt file is still checked line by line.
   - The exemption is narrow by name. It is not narrow by content, and it does not prove the file is untracked (finding 1).
2. F2, Scala runtime detection: FIXED, and I found no false pass.
   - Runtime detection: `isScalaRuntime` (:128-131) matches org.scala-lang scala-library, scala-reflect and scala3-library_3. verifyJobJar (build.sbt:151-168) builds the set of runtime class names from `scalaInstance.libraryJars` plus the classpath jars with those module IDs.
   - Unshaded runtime classes in the jar fail by exact class name, whatever version supplied them. If no runtime jar is found, the check fails instead of passing (:517-518).
   - scala-library cannot get into the Spark jar unnoticed. Three layers stop it: `assemblyPackageScala / assembleArtifact := false`, checkJobScalaRuntime (:313-314), and the verifyJobJar class-name check (probe N2 shows both checks firing).
   - Spark-side exclusion (build.sbt:188-194): it removes only classpath entries whose org:name (with the `_2.12` suffix) belongs to org.scala-lang.modules and appears in Spark's Provided resolution. A jar that Spark does not supply cannot match. Spark's own jars are already excluded as Provided. A wrong version cannot slip through either: checkBundledOverlapsProvided (:267-292) compares every Provided version, evicted ones included, with the bundled version, and fails closed (probe N8).
   - verifyJobJar also counts classes from Spark-supplied module jars in the Spark jar (:509, :525-526).
   - The Scala 3 jobs' `_3` modules never match Spark's `_2.12` names, so they are still shaded.
3. scala-collection-compat 2.7.0: CORRECT.
   - It is declared at Compile scope on both core rows (build.sbt:231-234), uses ledger entry `scalaCollectionCompat = "2.7.0"` (Versions.scala:55), and is in checkLedger (:344).
   - The claim about Spark checks out. spark-core_2.12-3.5.8.pom:559-561 declares `scala-collection-compat_2.12` / `2.7.0` / `compile`, and spark-parent sets `scala-collection-compat.version` to 2.7.0 (line 3629).
   - The `_2.12`, `_2.13` and `_3` artifacts of 2.7.0 are all in the cache.
   - Scope: Compile is right for core2_12. On the Scala 3 row it is close to dead weight, since guidance point 3 shows the import is unused there. It costs only a few shaded KB, so this is a note, not a finding.
4. F3, jackson: FIXED, and correctly limited to declared dependencies. jackson-databind and jackson-core (BuildPolicy.scala:116-117) are checked in checkDependencies (:233-235). That function reads `projectFacts` libraryDependencies only, so Spark's transitive Provided Jackson is not affected.
5. F4, Docker image: FIXED.
   - The PinnedImage regex (:368-371) requires both a tag and a digest. A digest-only value cannot match: the name part has no `@`, and the tag part has no `/`, so a `host:5000/img@sha256:` value cannot be misread as name:tag. The current ledger value matches.
   - A missing required Dockerfile fails (:464-466), and so does a Dockerfile without a FROM line (:471-472).
   - Unusual FROM forms fail closed: line continuations, `${ARG}` images, and a tab after FROM all produce errors rather than passes.
   - The remaining gap is finding 2.
6. F5, scalafmt dialects: FIXED.
   - The three core globs (.scalafmt.conf:94-102) are disjoint. `src/*/` matches exactly one segment, and `{scala,scalajvm}/` requires a following `/`, so it cannot match scala-3, scala-2.12 or scalajvm-3.
   - The globs match the directories the owner listed from `sbt show`: shared scala and scalajvm, 2.12-only scala-2, scala-2.12 and scalajvm-2.12, and Scala-3-only scala-3 and scalajvm-3.
   - Spark sources and project/*.scala stay on scala212source3. tests/ and the other modules use the default scala3 dialect.
   - Probes P3 and P4 back this up.
7. domain-engineer guidance: CORRECT as written, with one caveat to add when it is handed over.
   - Points 1-4, 6 and 7 match the build. In particular, the `scala.jdk.CollectionConverters.*` route needs -Xsource:3 on 2.12.18 plus compat on 2.12, and the build has both.
   - Caveat on point 5: an "own equivalent in src/main/scala-2.12/" invites two different definitions of one type. Stable-ID formulas, serialization contracts and upickle ReadWriters that sparkAnalytics consumes must live in shared src/main/scala, so both variants produce the same bytes and IDs.
   - Suggested additions for the work order:
     - Scala-3-only `derives ReadWriter` cannot go in shared sources (the formatter rejects it). Use `implicit val rw: ReadWriter[T] = macroRW` there.
     - Add a cross-variant test in src/test/scala that pins the serialized form and ID values.
8. Territory and logic: CLEAN.
   - Apart from phase evidence, the only content files in the tree are build-engineer files: build.sbt, project/{BuildPolicy.scala,Versions.scala,build.properties,plugins.sbt}, .scalafmt.conf, .gitignore and packaging/services/Dockerfile.
   - modules/ and tests/ hold only .gitkeep files outside target/, and none of those .gitkeep files has content.
   - `git diff --stat 57a37f1` is empty, so no tracked file changed.
   - There is no application logic.
9. Regressions: none found.
   - The Provided-version equality rule is strict. If Spark's own tree had two versions of a module, a matching declaration would still fail. It fails closed, so I accept it.

VERDICT: APPROVE (no critical or major findings)

FINDINGS: severity | file:line | failure input | expected impact | owning agent
1. minor | /home/daniel/Projects/ScholarChain/project/BuildPolicy.scala:416-426 (the gitIgnored exemption) | Add `!project/metals.sbt` to .gitignore, or `git add -f project/metals.sbt`, and commit a metals.sbt containing `addSbtPlugin("com.example" % "x" % "latest.integration")` or a `resolvers +=` line. | checkMirrors skips the file because the literal `metals.sbt` line is still present, so `check` passes while sbt loads an unpinned, unledgered plugin from a committed file. The exemption is keyed on name and .gitignore text, not on whether the file is tracked or what it contains. Both inputs would show up in review, so impact is low. Fix: for exempt files, accept only `addSbtPlugin("ch.epfl.scala" % "sbt-bloop" % "<exact>")` lines, and/or reject any `.gitignore` negation line that re-includes an exempt name. | build-engineer
2. minor | /home/daniel/Projects/ScholarChain/project/BuildPolicy.scala:467 (`** "Dockerfile"`) together with Versions.scala:16-17 | Add packaging/emr/Dockerfile.spark, packaging/x/Containerfile or packaging/x/api.Dockerfile with `FROM ubuntu:latest`. | No FROM check runs on these files, so an unpinned base image passes `check`. Versions.scala says "every other Dockerfile under packaging/", but only files named exactly `Dockerfile` are covered. Today the only Dockerfile is the required one. Fix: match `Dockerfile*`, `*.Dockerfile` and `Containerfile*`, or reword the comment. | build-engineer

ASSUMPTIONS:
- EMR 7.14.0's Spark 3.5.8-amzn ships scala-collection-compat_2.12 2.7.0, the same as the open-source POM. Spark jars come first on the classpath. I have not checked either against a cluster.
- Probe outcomes and the `sbt show` directory listings are taken from the owner's report.

RISKS:
- Version-specific core sources can make core and core2_12 diverge. Keep contract types and ID formulas shared and covered by cross-variant tests (see validation item 7).
- The compat version is tied to the Spark version. dependency-updater must bump both in the same change; checkBuildPolicy enforces this.
- Carried over from earlier reviews:
  - `check` does not run packageJobs.
  - Settings-level workarounds (`dependencyOverrides`, `excludeDependencies`, `unmanagedJars`) are still caught only by review.
  - The tests/ projects cannot compile against sparkAnalytics.
  - No EMR smoke run has been done yet.

MANUAL ACTION REQUIRED:
- Human: accept the ledger entry scalaCollectionCompat 2.7.0 and the compat dependency on core.
- Orchestrator: add the caveat in validation item 7 to the Phase 3 domain-engineer work order.
- Optional: route findings 1-2 (both minor) to build-engineer. The guard false positive (repair-02 RISK 8) is factory-engineer's to look at.
- The human may delete the scratch files under /tmp/claude-1000/.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator archives this as review-report-03.md and routes the minor findings now or as a follow-up. The human then ratifies and commits Phase 02.
```
