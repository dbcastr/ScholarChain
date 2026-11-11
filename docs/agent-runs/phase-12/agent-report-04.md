# Phase 12, agent report 04: build-engineer (job jar provenance stamp, routed in repair 04)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: build-engineer
WORK ORDER: Phase 12, repair 04 (the build half of finding 1). Each job assembly jar built by `sbt packageJobs` (jobAssemblyBase: hadoop, entityResolution, sparkAnalytics) now carries `ScholarChain-Git-Sha`, `ScholarChain-Git-Dirty` and `ScholarChain-Job` in the main section of META-INF/MANIFEST.MF. The values are computed when the assembly task runs. A build-policy check verifies the stamp, and `verifyJobJar` checks it in every built jar.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/project/JobProvenance.scala. This is the build helper. `readGit` runs git with every GIT_* variable removed. It requires `git rev-parse --show-toplevel` to equal the build root, uses `rev-parse --verify HEAD^{commit}` and checks the result is 40 lowercase hex, and runs `--no-optional-locks status --porcelain --untracked-files=normal`. The file also holds `attributes`, `validate`, `effectiveAttributes` (which reproduces how sbtassembly.Assembly.createManifest folds packageOptions, last value wins), `checkAssemblyConfig`, `jarMainAttributes`, `checkJar` and `selfTest`.

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/build.sbt:
  - New task key `jobGitProvenance`, set as `ThisBuild / jobGitProvenance := JobProvenance.readGit((ThisBuild / baseDirectory).value)`. It is a task, so git is read again on every command and never at load time.
  - In `jobAssemblyBase`: `assembly / packageOptions += Package.ManifestAttributes(JobProvenance.attributes(thisProject.value.id, (ThisBuild / jobGitProvenance).value): _*)`.
  - `verifyJobJar` now also runs `JobProvenance.checkJar`. It requires well-formed attributes that equal the values computed in the same command, and fails otherwise.
  - `checkBuildPolicy` now evaluates `assembly / packageOptions` and the merge strategy for META-INF/MANIFEST.MF on all three job projects, and runs the provenance self-test. It also fails if any member of BuildPolicy.jobModules lacks this check.
  - The comment describing the environment and input surface was updated.

COMMANDS RUN (all from /home/daniel/Projects/ScholarChain, one sbt JVM at a time, all `-batch`):
1. `sbt -batch scalafmtSbt`: success. It reformatted build.sbt and JobProvenance.scala.
2. `sbt -batch Test/compile checkBuildPolicy`: success. "checkBuildPolicy: OK (14 projects; ... job jar provenance manifest stamp (3 jobs), ...)".
3. `sbt -batch packageJobs`: success. All three `verifyJobJar: OK ...; manifest ScholarChain-Git-Sha=26e878bba5590803067a8a626ec0b03a644e3732, ScholarChain-Git-Dirty=true, ScholarChain-Job=<job>`.
4. `unzip -p <jar> META-INF/MANIFEST.MF` for each jar (`git rev-parse HEAD` = 26e878bba5590803067a8a626ec0b03a644e3732):
   - modules/hadoop/target/scala-3.3.8/scholarchain-hadoop-0.1.0.jar:
     ScholarChain-Git-Sha: 26e878bba5590803067a8a626ec0b03a644e3732
     ScholarChain-Git-Dirty: true
     ScholarChain-Job: hadoop
   - modules/entity-resolution/target/scala-3.3.8/scholarchain-entityResolution-0.1.0.jar:
     ScholarChain-Git-Sha: 26e878bba5590803067a8a626ec0b03a644e3732
     ScholarChain-Git-Dirty: true
     ScholarChain-Job: entityResolution
   - modules/spark/target/scala-2.13/scholarchain-sparkAnalytics-0.1.0.jar:
     ScholarChain-Git-Sha: 26e878bba5590803067a8a626ec0b03a644e3732
     ScholarChain-Git-Dirty: true
     ScholarChain-Job: sparkAnalytics
   The other manifest lines are Manifest-Version, Main-Class (hadoop and sparkAnalytics only) and the Specification-*/Implementation-* lines. Dirty is true because of the untracked Phase 12 files, as expected.
5. Consumer cross-check: `bash -c 'source scripts/lib/provenance.sh; sc_jar_manifest_attr ...'`. It read sha=26e878bb...3732, dirty=true and the correct job name from all three jars. The script was only executed, not edited.
6. Mutation checks, each in its own sbt run:
   - (a) `set hadoop / assembly / packageOptions ~= (_.filterNot(_.isInstanceOf[Package.ManifestAttributes]))` then checkBuildPolicy: FAILED as intended. "hadoop/assembly/packageOptions: manifest attribute ScholarChain-Git-Sha is missing" (and the same for Dirty and Job), 3 violations.
   - (b) `set entityResolution / assembly / assemblyMergeStrategy := { (_: String) => sbtassembly.MergeStrategy.first }` then checkBuildPolicy: FAILED as intended. "...keeps META-INF/MANIFEST.MF of bundled jars ('First'); it must be 'Discard'".
   - (c) jobGitProvenance read from a directory outside any repository, then entityResolution/assembly: FAILED as intended. "job jar provenance: 'git rev-parse --show-toplevel' failed with exit code 128: fatal: not a git repository". No jar was stamped.
   - (d) jobGitProvenance read from modules/core, then entityResolution/assembly: FAILED as intended. "the git top level is '/home/daniel/Projects/ScholarChain', not the build root .../modules/core; refusing to stamp another repository's commit".
7. `sbt -batch check`, first run: exit 0. It had loaded the build before my last comment-only edit to build.sbt, so I ran it again.
8. `sbt -batch check`, second and final run, after all edits: exit 0. Exact final output:
   [info] Passed: Total 5, Failed 0, Errors 0, Passed 5
   [success] Total time: 1 s, completed Nov 9, 2026, 12:44:48 AM
   [info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
   [success] Total time: 0 s, completed Nov 9, 2026, 12:44:48 AM

TEST RESULTS: Final `sbt check` had 14 [success] steps and no [error]. checkBuildPolicy OK, including "job jar provenance manifest stamp (3 jobs)". Test totals per suite group: 380, 380, 140, 399 (2 ignored), 196, 274 (3 ignored), 101, 137, 285, 15, 5, all with Failed 0 and Errors 0. markTestAttempt and markTestRun both touched their markers.

VALIDATION RESULTS:
- The stamp survives sbt-assembly 2.5.0. I read its source (downloaded the sources jar into the scratchpad):
  - The manifest is built only from `assembly / packageOptions` (createManifest).
  - The default merge strategy discards dependency META-INF/MANIFEST.MF. Our assemblyMergeSettings falls through to the default for that path.
  - The shade rules leave the manifest alone. I confirmed this in the built shaded jars.
  - The manifest is part of AssemblyCache.makeCacheKey, so a new HEAD or a change in the dirty flag rebuilds the cached jar instead of reusing a stale one.
- checkBuildPolicy runs JobProvenance.selfTest. It covers 12 packageOptions cases, the kept-manifest case and 4 synthetic-jar cases (missing, stale SHA, different dirty flag, correct), and fails if any verdict is wrong.
- `sbt check` does not build the assemblies. The built-jar check runs in `verifyJobJar`, which means every `sbt packageJobs`.

VERSION LEDGER: Unchanged. No dependency, plugin or sbt version was touched. project/Versions.scala, plugins.sbt and build.properties were not modified.

MODULE DEPENDENCY GRAPH: Unchanged. core <- hadoop, entityResolution, storage; core2_13 <- sparkAnalytics; storage <- rag; core, storage, rag <- services. Test projects are as before. checkBuildPolicy confirms it.

ENVIRONMENT INPUTS: No new environment variable is read. A new external input: the `git` executable plus the repository at the build root. jobGitProvenance uses it, and so do packageJobs and checkBuildPolicy, so `sbt check` now needs git, as dockerLocal already did. Every GIT_* variable is removed from the git child processes, so the stamp depends only on the repository at the build root.

ASSUMPTIONS:
- Git unavailable means the build fails. If git is missing, the directory is not a repository, there is no commit, the top level is not the build root, the repository is marked unsafe, HEAD is not 40-hex SHA-1, any exit is non-zero, or a 60 s timeout passes, the jobGitProvenance task throws and no jar is built. A placeholder or plausible-looking SHA is never stamped. This is documented in JobProvenance.scala and in the build.sbt comment above jobAssemblyBase.
- `ScholarChain-Job` is `thisProject.value.id`, as the work order specifies.
- Within one sbt command, the jar and its verifyJobJar check share one git reading. The `packageJobs` alias runs three commands, so each jar reads git separately. With an unchanged tree all three get the same values.

RISKS:
- The dirty flag is read when the assembly runs. A source edit made while a build is running, after compilation but before git is read, could stamp `false` over classes built from the edited state. The binding guard is the script's requirement of a clean approved commit plus a fresh `sbt clean packageJobs`.
- `sbt check` now runs git through checkBuildPolicy, so check fails in a checkout without git or outside a repository, such as a source tarball. This is intended (fail-closed) but is a new requirement.
- checkBuildPolicy proves the configuration. The final jar is proven only by verifyJobJar during packageJobs, not inside `sbt check`, because building the assemblies there is too heavy.
- Code run by allow-listed sbt commands is covered by code review only (residual 2). code-reviewer should review project/JobProvenance.scala and the build.sbt diff.

MANUAL ACTION REQUIRED: None for the build. A pipeline run needs `sbt clean packageJobs` at the clean approved commit, so that Dirty is false.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none

NEXT GATE: sbt check and code review (code-reviewer: review-report-03, together with the repair-03 infra diff), then human ratification. Nothing was committed. No sbt server or JVM is left running: every run used -batch, I confirmed no java process remains, and there is no project/target/active.json.
```
