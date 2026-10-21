# Phase 02 review report: code-reviewer

Archived verbatim by the orchestrator from the code-reviewer final report.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Review of the Phase 02 diff (all untracked files on top of 57a37f1, excluding docs/agent-runs/phase-02/**), against /home/daniel/Projects/ScholarChain/docs/agent-runs/phase-02/prompt.md and the build-engineer report /home/daniel/Projects/ScholarChain/docs/agent-runs/phase-02/agent-report.md.
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN (all read-only):
- `cat` on the work order, the owner's report, build.sbt, project/{BuildPolicy.scala,Versions.scala,plugins.sbt,build.properties}, .scalafmt.conf, .gitignore, packaging/services/Dockerfile, .claude/hooks/verify-tests-ran.sh
- `git ls-files --others --exclude-standard`, `find ... -name .gitkeep -size +0` (no output, so every .gitkeep is 0 bytes)
- `grep` of the build files for getenv, sys.env, sys.props and getProperty (no matches)
- `ls -l --time-style=full-iso` on the marker files and build sources, and `ls` of the target and scratch directories
- One guard block: a `grep` with `\|` alternation was rejected by guard-dangerous.sh as outside the allowlist. I did not retry it; I re-ran the search as `grep -e ... -e ...`.

TEST RESULTS: not run by the reviewer. I did not run `sbt -batch Test/compile` or `sbt -batch check`, even though the work order asked me to. Both write to `**/target/**`, and `check` also touches `.claude/.last-test-attempt` and `.claude/.last-test-run`. Law 1 of my role forbids running anything that writes files, my role file sends test runs to test-engineer, and my shell allowlist does not include `sbt`. I cannot supply the output tail myself. Evidence I did observe:
- Owner report: final `check` ended with `[info] markTestRun: all check steps passed; touched .../.claude/.last-test-run` and `CHECK_EXIT=0`. Final `Test/compile` (after `clean`) ended with `[success] Total time: 8 s` and `TESTCOMPILE_EXIT=0`.
- Orchestrator rerun: markTestRun touched at 12:15:45 AM.
- File timestamps match that rerun. .last-test-attempt is 2026-10-21 00:15:39.48 and .last-test-run is 00:15:45.247. Both are newer than build.sbt (00:12:12), BuildPolicy.scala (00:01:43) and Versions.scala (00:02:00). The attempt marker comes before the run marker, as the alias order requires.
If the human wants a reviewer-independent run, test-engineer (or the human) should run it.

VALIDATION RESULTS (gate items, each checked against the files):
- No application logic: PASS. The only files under modules/** and tests/** are .gitkeep files, all 0 bytes. The other owners' directories (datasets, prompts, infra/terraform, scripts, experiments, load-tests, docs/incidents, reports/*) also hold only empty .gitkeep files.
- `sbt check` definition (build.sbt:294-301): PASS. The steps run in this order: markTestAttempt, scalafmtSbtCheck, scalafmtCheckAll (root aggregate: 7 modules plus adversarialTests), scalafmtCheckAll for contractTests, integrationTests and endToEndTests, checkBuildPolicy, Test/compile (aggregate and the 3 explicit projects), `test` (aggregate, which includes adversarialTests), `contractTests/test`, then markTestRun.
  - When a step in an sbt `;` sequence fails, the remaining steps are dropped, in batch and interactive mode alike. So markTestRun runs only after everything else passes. The owner saw this happen (step 2 of the report: a format failure left no .last-test-run).
  - markTestAttempt runs first. That matches the Stop hook contract in verify-tests-ran.sh.
  - contractTests and adversarialTests are actually exercised: adversarialTests through the root aggregate (build.sbt:228-238), contractTests as an explicit step.
- Module graph: PASS. build.sbt:127-208 matches the CLAUDE.md table exactly. BuildPolicy.checkGraph (BuildPolicy.scala:53-93) enforces the direct edges, plain compile configuration, Test-only edges from projects under tests/, a root that only aggregates, and that storage, rag and services never reach hadoop or sparkAnalytics, even transitively. sbt itself rejects cycles.
- Version ledger: PASS, with the sanctioned exceptions. Every library version is a `Versions.*` reference. The plugin versions (plugins.sbt) and sbt.version (build.properties) sit in the files that agents.md section 3 explicitly allows. The .scalafmt.conf version and the Dockerfile FROM line mirror the ledger, and checkMirrors enforces that. There are no floating versions.
- Scopes: PASS. Hadoop and Spark are Provided, munit is Test, logback-classic is Runtime, and slf4j-api is Compile (an API, not an implementation).
- One JSON library (upickle, core) and one test framework (munit): PASS. scalafmt uses `runner.dialect = scala3`, with sbt1 for .sbt files and scala212source3 for project/*.scala, which is correct for the sbt 1.x meta-build.
- Dockerfile: PASS.
  - The temurin 17 JRE is pinned by tag and digest. The digest was not pulled locally, which the owner discloses.
  - It runs as fixed non-root uid/gid 10001, and the jar stays root-owned and read-only.
  - Memory is set by InitialRAMPercentage and MaxRAMPercentage.
- Environment and secrets: PASS. The build reads no environment variables (grep found none). There are no endpoints, account IDs, secrets or deployment steps. dockerBuildLocal only shells out to `git` and `docker` with fixed arguments.
- Ownership: PASS. Content files are only in build-engineer territory (build.sbt, project/**, .scalafmt.conf, .gitignore, packaging/**). Everything else is an empty .gitkeep, which agents.md section 3 sanctions.

Scala-runtime shading in packageJobs (build.sbt:101-106): the mechanism is correct and necessary. `ShadeRule.rename("scala.**" -> "scholarchain.shaded.scala.@1").inAll` renames the bundled scala3-library and scala-library 2.13, plus every reference to them in module, core and upickle bytecode. Without it, EMR's Scala 2.12 scala-library on the driver and executor classpath would shadow the 2.13 classes that Scala 3 code needs. Provided Spark and Hadoop are not in the jar, so their bytecode is untouched. Shading is not sufficient on its own, though:
- Any call site whose Spark method descriptor contains a Scala type (Seq varargs, Function1, TypeTag Encoders, implicits, GraphX) gets rewritten to a `scholarchain/shaded/scala/...` descriptor. That fails with NoSuchMethodError on EMR.
- Without shading the same calls would fail anyway, because 2.13 `immutable.Seq` is not 2.12 `collection.Seq`.
- So the owner's Java-API-only restriction is the real mitigation. RISK 1 in the report states this accurately.
- jarjar may also rewrite string literals that look like `scala.` class names, which could break `Class.forName("scala....")`. That is low risk for this code.

FINDINGS: severity | file:line | failure input | expected impact | owning agent
1. minor | /home/daniel/Projects/ScholarChain/project/BuildPolicy.scala:96-117 (checkDependencies only reads `libraryDependencies` of build projects) | Change `addSbtPlugin(... % "2.6.2")` to `"2.6.+"` in project/plugins.sbt, or `sbt.version=1.12.+` in build.properties. | checkBuildPolicy still passes, because meta-build plugins are not checked. Only review would catch the floating version. | build-engineer
2. minor | /home/daniel/Projects/ScholarChain/project/Versions.scala:7 | The doc comment says the satellite pins (build.properties, plugins.sbt, .scalafmt.conf) are "all exact and checked". | Only .scalafmt.conf (and the Dockerfile) are actually checked, through checkMirrors. The claim is unsupported and could mislead dependency-updater. Fix the wording or add the check from finding 1. | build-engineer
3. minor | /home/daniel/Projects/ScholarChain/project/BuildPolicy.scala:38 and :41-42 | Add `"org.slf4j" % "slf4j-simple"`, `log4j-slf4j-impl` (the slf4j 1.x binding) or `slf4j-reload4j` at Compile scope, or add `scalatest` or `scalacheck` at Compile scope. | Passes checkBuildPolicy. The logging implementation reaches compile scope, and a second test framework or test library leaks into main. The "one JSON library / one test framework" rule is also not enforced (circe at Compile would pass). These are allowlist gaps, not current violations. | build-engineer
4. minor | /home/daniel/Projects/ScholarChain/project/BuildPolicy.scala:35 and :103-113 | A Compile-scope library in hadoop or sparkAnalytics that pulls org.apache.hadoop transitively, for example parquet-hadoop. | Only declared modules are scope-checked. The transitive Hadoop jar would be bundled into the EMR job jar and clash with the cluster's Hadoop. The services runtime classpath is checked transitively (line 120), but the job assemblies are not. | build-engineer
5. minor | /home/daniel/Projects/ScholarChain/build.sbt:294-301 versus /home/daniel/Projects/ScholarChain/CLAUDE.md:49 ("Format check, compile, all tests, AWS-free contract tests") | test-engineer adds an AWS-free test under tests/integration or tests/end-to-end. | `check` compiles it but never runs it, yet the Stop hook accepts .last-test-run as "all tests passed". This contradicts the CLAUDE.md wording. Either the constitution text should say that integration and end-to-end tests are excluded, or test-engineer must know to put AWS-free tests in contracts or adversarial. The behavior is documented in build.sbt:211-215 and in the owner report, so this is a wording mismatch, not a hidden defect. | factory-engineer (CLAUDE.md wording), with a human decision
6. minor | /home/daniel/Projects/ScholarChain/docs/agents.md section 3 versus /home/daniel/Projects/ScholarChain/.scalafmt.conf:3 and /home/daniel/Projects/ScholarChain/packaging/services/Dockerfile:5 | dependency-updater bumps `Versions.scalafmt` or `Versions.javaRuntimeImage`. | checkMirrors fails `check` until build-engineer edits the mirrored line. dependency-updater cannot finish a bump inside its own territory, which forces a cross-owner round trip. The owner flagged this (RISK 6). | factory-engineer

There are no critical or major findings.

VERDICT: APPROVE
The verdict depends on the Phase 02 gate. It does not depend on settling the Spark/EMR risk below, which needs a human decision before any Spark phase closes. I recommend routing findings 1-4 to build-engineer, and 5-6 to factory-engineer and the human, in a follow-up. None of them is a correctness or data-loss defect in this phase.

ASSUMPTIONS:
- sbt 1.12 drops the remaining commands of a `;` alias when a step fails. This is standard sbt behavior, and the owner observed it in report step 2.
- `buildDependencies.classpath` has an entry for every project, including ones with no edges, so the unknown-project check (BuildPolicy.scala:55-59) fires for every project. I did not verify this by running sbt.
- I could not inspect the jar contents (the jars were removed by `clean`, and unzip/jar are not on my allowlist). The shading and exclusion entry counts come only from the owner report.
- The scalacOptions (-Wunused:..., -Werror, -release 17) have been exercised only by the owner's scratch probe. The repository has no sources, so no compile in the real tree has yet invoked scalac.

RISKS:
- Scala 3 versus EMR Spark 2.12 (high, needs a human decision). My assessment matches the owner's: Scala 3 can only link against `_2.13` Spark, EMR ships Spark on 2.12, and shading keeps the Scala runtimes apart but cannot fix Scala-typed Spark method descriptors. The local tests run unshaded on 2.13 Spark, so they cannot catch a link error that would happen on the cluster. Before the Spark phases close, the human should decide between two options:
  - (a) A Java-API-only discipline plus an automated bytecode check. A build task would fail if any `org/apache/spark` member reference in the job jar has a descriptor containing `scholarchain/shaded/scala`. This is for build-engineer to author on request.
  - (b) A Spark runtime built for Scala 2.13.
  In either case, run a bounded EMR smoke test.
- Mixing `_2.13` Spark transitive dependencies with `_3` libraries can produce sbt's "conflicting cross-version suffixes" error once a `_3` library overlaps, for example scala-xml or scala-parser-combinators. There is no conflict today.
- Projects under tests/ cannot see the modules' Provided Hadoop and Spark at test runtime (build.sbt:119-121, "test->compile"). The owner disclosed this.
- -Werror together with -Wunused on Scala 3.3 LTS may produce false-positive failures for module owners.
- checkBuildPolicy inspects declared edges and dependencies only. Settings-level workarounds, such as adding a sibling's `exportedProducts` to `dependencyClasspath` or sharing `unmanagedSourceDirectories`, would bypass it. Code review remains the backstop.
- The Docker base image digest has never been pulled, and dockerLocal has not run successfully.

MANUAL ACTION REQUIRED:
- Human: decide on the Scala 3/EMR Spark approach (RISK 1) before Spark work is accepted.
- Human or test-engineer: run `sbt -batch Test/compile` and `sbt -batch check` independently if the phase evidence needs a run that is not the owner's. The orchestrator rerun is already recorded.
- Human: make Docker available and run `sbt dockerLocal` to validate the image.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator routes the minor findings (1-4 to build-engineer, 5-6 to factory-engineer and the human), and the human ratifies Phase 02 and commits.
```

## Orchestrator observation

Independent reruns by the orchestrator (not the owner):
- `sbt -batch check`: ended with `[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run` (Oct 21, 2026, 12:15:45 AM).
- `sbt -batch Test/compile`: `[success] Total time: 1 s, completed Oct 21, 2026, 12:20:37 AM`, exit 0.
