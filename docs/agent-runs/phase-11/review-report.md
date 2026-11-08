# Phase 11 review report 01: code-reviewer, full repository at HEAD 96654ed

Archived verbatim by the orchestrator from the code-reviewer's final report.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 11, an adversarial read-only review of the complete repository at HEAD 96654ed (docs/agent-runs/phase-11/prompt.md, "Review work order" plus the code-reviewer boundaries). I did not review the uncommitted tests/** files that test-engineer is adding; they get a later re-review.
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN (all read-only):
- Read tool on: the work order; CLAUDE.md; docs/agents.md; .claude/settings.json; all .claude/hooks/*.sh except guard-ownership and validate-agent-files; build.sbt; project/plugins.sbt; core StableIds, Graph and NameKey; hadoop PairExpansion, TeamJob and hadoop-local-bounded.yaml; spark CoauthorGraph, TeamStats, WindowAnalytics (56-235) and HadoopExport (40-100); ER Clustering, OrcidGroupGuard and Resolver (90-490); storage GraphQueries (60-139), VectorWriter (60-430) and ResearcherNameIndexLoader (560-660); rag Synthesis/ClaimVerifier (410-990) and ResearcherResolver (425-485); services ApiKeys, Routes, Pipeline, RequestIds, logback.xml and packaging Dockerfile; the prompts answer-synthesis-v1 and metric-glossary-v1; datasets/scripts/common.sh; the Phase 10 review-report-08 and human-gate; the spec at lines 90-130.
- git: log, show --stat (f920af1, 1c35480, 4d04d13), ls-files.
- grep, rg, wc, ls, cat, head, find.
- The guard hook blocked six commands: awk, xargs, sed, a grep with a quoted `|`, and two rgs with a quoted `(` or `$`. Nothing ran and nothing was written.
- One `find /` for sbt-scalafmt sources hit the 120 s limit, was moved to the background, and finished with no result. It is read-only.

TEST RESULTS: not run. The reviewer is read-only and the work order excludes sbt and the JVM. I observed no test output.
VALIDATION RESULTS: each finding below was checked against the cited lines. Suspicions I could not confirm are listed separately under UNVERIFIED.

VERDICT: REQUEST_CHANGES (three verified major findings)

FINDINGS (severity | file:line | failure input | expected impact | owning agent), grouped by owner:

spark-engineer
- F1 | major (it fits the work order's "critical: wrong exact answers served as fact"; I rated it major because the exclusion is counted in Hadoop, not lost) | modules/spark/src/main/scala/scholarchain/spark/input/HadoopExport.scala:78-87, metrics/TeamStats.scala:59-82, metrics/WindowAnalytics.scala:158-235
  - Failure input: one work with 101 authors, all resolved, year 2020, window 2015-2026, maxPairExpansionTeamSize 100 (modules/hadoop/config/hadoop-local-bounded.yaml:48).
  - Why it happens:
    - TeamJob writes the team and all 101 authorships (TeamJob.scala:152-158) but no pairs, only an oversize-teams record (167-186).
    - Spark never reads oversize-teams: it is not in `Consumed`, and "oversize" appears nowhere in modules/spark.
    - So the team measures (P, T, M) count the work, while the edge-derived measures (distinctCoauthorCount, weightedDegree, component, community, k-core, paths, bridges) do not.
  - Result for each of the 101 authors: publicationCount 1, maximumCoauthorsOnOnePaper 100, distinctCoauthorCount 0, componentSize 1, singleton component. The ResearcherMetrics validator accepts this (core Graph.scala:172-224).
  - Impact: the metric row has no flag for the exclusion. The runtime serves "0 distinct coauthors" or "isolated" as VERIFIED. The prompt glossary defines breadth as "how many different people a researcher published with" (prompts/answer-synthesis/metric-glossary-v1.txt:1), which is false for these researchers.
  - Fix direction (owner's choice):
    - consume oversize-teams and either count those coauthors in the degree measures or mark the affected metric rows;
    - surface the exclusion in the run report and the evidence.
  - Needs a known-graph test. If the fix needs a core field, it becomes a dependent change for domain-engineer.

entity-resolution-engineer
- F2 | major | modules/entity-resolution/src/main/scala/scholarchain/er/resolve/Resolver.scala:447-464, 481 (unreported uncertainty)
  - Failure input:
    - mention X "J. Smith" and mention Y "John Smith" form a researcher candidate pair;
    - its score is in the review band, and the adjudicator abstains, returns invalid output, or is not configured, so the pair is UNRESOLVED (Resolver.scala:125-127, 170-181);
    - both end as singleton clusters.
  - Why it happens:
    - The assignment for Y is outcome ACCEPTED with confidence 1.0, because `accepted.isEmpty` gives 1.0.
    - The UNRESOLVED link appears only as the reason HAS_UNRESOLVED_CANDIDATE and the feature `cluster.unresolvedLinks`. Nothing outside ER reads either (rg finds them only in Resolver.scala).
    - storage puts min(assignment confidence) into the name-index candidate (ResearcherNameIndexLoader.scala:643).
    - rag resolves a single candidate when confidence >= identityAcceptThreshold (ResearcherResolver.scala:457).
  - Impact: a query for "John Smith" resolves to Y as RESOLVED with confidence 1.0. Its metrics may exclude X's papers, and the answer gives no sign of the open identity question. The same applies to linked clusters, where `accepted.map(_.confidence).min` ignores unresolved links.
  - Fix direction:
    - lower or cap the assignment confidence (or use a non-ACCEPTED outcome) when unresolved candidate links exist;
    - or emit a field that the name index and rag must honour.
  - Needs a test.

factory-engineer (constitutional: report for human ratification; not routed autonomously)
- F3 | major | .claude/hooks/guard-dangerous.sh:224-225, 309-330, 339-341 (the "Reviewer cannot write" floor can be bypassed)
  - Failure input: code-reviewer runs any of these. Each passes the allowlist; I checked statically and ran none of them:
    - `sort -o FILE x` and `uniq IN OUT` (writes a file)
    - `tree -o FILE` (writes a file)
    - `git diff --output=FILE` or `git log --output=FILE`: options after the subcommand are not checked
    - `rg --pre CMD pat .` and `git grep -O CMD`: run an arbitrary command
    - `find . -fprint0 FILE`: the regex `-(...|fprint|...)\b` does not match `-fprint0`
  - Only `>` redirection (339) and find's -delete/-exec (323) are filtered.
  - The generic shell-write detector WRITE_RE (203), which protects the constitutional files from other agents, also misses `sort -o`, `uniq IN OUT`, `--output=`, and `python3 file.py`.
  - Impact: the read-only reviewer can write files or run code. A prompt injection inside reviewed content, such as a dataset sample or a retrieved document, could trigger it.
  - Fix direction: per-command argument denylists (sort -o/--output, uniq with two operands, tree -o, git --output, rg --pre/--pre-glob, git grep -O/--open-files-in-pager, find -fprint*/-fls/-fprintf), or a stricter allowlist.
- F4 | minor | .claude/hooks/format-scala.sh:37-41 (re-check of the Phase 10 JsonBody.scala disclosure)
  - The script never writes to $FILE itself. Writes happen inside the sbt server (`sbt --client "scalafmtOnly $FILE"`). I found three hazards:
    - (a) The command runs at the root project, which aggregates core and core2_13 (the same source files), hadoop, ER, Spark, storage, rag, services and adversarialTests (build.sbt:641-652). Only markTest* and checkBuildPolicy set `aggregate := false` (659-661), so one file can be formatted by several concurrent tasks.
    - (b) `timeout 180` kills only the thin client. A request queued behind another agent's running `sbt check` on the shared server can still run later and rewrite the file after the agent's next Edit (lost update), or during scalafmtCheckAll.
    - (c) $FILE is unquoted inside the sbt command string, so a path with a space breaks the command.
  - Impact: a plausible way to corrupt or silently revert a just-written file. The exact cause of the empty file is not reproduced (see UNVERIFIED).
  - Fix direction:
    - scope the command to the owning project (`<project>/scalafmtOnly`) or prefer the scalafmt CLI;
    - skip formatting when a server is busy;
    - verify that the file is non-empty after formatting and warn loudly if it is not.
- F5 | minor | .claude/hooks/verify-tests-ran.sh:24-57
  - The Stop/SubagentStop gate never reads agent_type. It blocks any agent, including the read-only code-reviewer (which may not run sbt), whenever any agent has uncommitted relevant changes newer than the markers.
  - Failure input: this phase's concurrent setup. test-engineer edits tests/** after its last `sbt check` while code-reviewer tries to finish.
  - Impact: the reviewer cannot finish and cannot fix the cause. This can block the concurrent-review sequencing the orchestrator uses.
  - Fix direction: exempt code-reviewer, or limit the check to files the stopping agent changed.
- F6 | nit | .claude/hooks/guard-dangerous.sh:76 and 225
  - Segmentation splits on `|`, `(`, `)` and `$(` even inside quoted arguments. For example, `grep -e "a\|b"` and `rg 'x)$'` are refused as unknown commands.
  - RO_CMDS has no `sed`, but the Phase 11 work order tells the reviewer to use `sed -n`.
  - Impact: false-positive blocks and slower reviews; no security impact.

dataset-engineer
- F7 | minor | datasets/scripts/common.sh:101-121 (sc_fetch_range, the curl call at 112-114)
  - The range download has `--max-time` but no `--max-filesize`. The header (line 10) admits only non-range transfers are byte-capped, and line 119 acknowledges that a server may ignore Range.
  - Failure input: a mirror or proxy answers the range request for the ORCID summaries tarball (fetch-orcid.sh:71) or dblp.xml.gz (fetch-dblp.sh:105) with 200 and the full body.
  - Impact: up to 120 s of unbounded transfer (GBs on a fast link) before the size check rejects it. This is a cost and bandwidth risk.
  - Fix: add `--max-filesize "$bytes"` or abort when the response is not 206.

UNVERIFIED (not findings; confirm or drop):
- U1: the root cause of the Phase 10 empty JsonBody.scala. I could not inspect sbt-scalafmt 2.6.2's scalafmtOnly (whether it filters files by project, and whether its write is conditional) or reproduce it without running sbt. F4 lists the verified hazards.
- U2: modules/storage/src/main/scala/scholarchain/storage/neptune/GraphQueries.scala:95-107.
  - The variable-length path templates (`*1..k`, k up to 6) filter window and policy only in `all(e IN relationships(p) ...)` after the expansion. Each pair has one parallel COAUTHORED_WITH edge per configured window, so the enumeration can grow roughly as (degree × windows)^k before filtering.
  - This could exhaust the Neptune timeout on real graphs. It fails closed (timeout), not with a wrong answer. Whether Neptune pushes the predicate down needs a bounded load test (storage-engineer).

ASSUMPTIONS:
- A full read of about 60k lines of main code was not feasible. I prioritized the CLAUDE.md invariants and the cross-stage data contracts (Hadoop to Spark, ER to storage to rag), where per-phase reviews were least likely to look, plus the agent control plane.
- Modules that earlier phases reviewed over many rounds (DBLP XML parsing and split handling, claim verification, API auth, idempotency, vector writes, openCypher parameterization) were sampled and showed no verified defect: XXE disabled, constant-time digest comparison, principal-scoped idempotency, templates with no spliced text.
- README.md contains only its title and docs/** has no implementation documentation yet, so dimension 11 had little to check. Dimension 12 is limited because no Terraform exists yet.

RISKS:
- Commit f920af1 ("Upgrade Scala to 2.13 for Spark") was made directly by the human. It changed build-engineer files (build.sbt, project/*, .scalafmt.conf), dependency-updater version values, and domain-engineer core sources. It has no agent report or code-review record; phase-06/prompt.md only describes it as a build-engineer change. This is a process gap, not a code defect; the human should decide whether a retroactive record is needed.
- My own SubagentStop may be blocked by F5 if test-engineer's uncommitted tests/** edits are newer than the markers.
- The coverage limits in ASSUMPTIONS apply: more defects may exist in unsampled code.

MANUAL ACTION REQUIRED:
- Human architect: ratification is required for any fix to F3-F6 (constitutional files, owned by factory-engineer).
- Human architect: decide on the f920af1 process note.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: the orchestrator routes F1 to spark-engineer, F2 to entity-resolution-engineer, F7 to dataset-engineer, and F3-F6 to factory-engineer (with human ratification). test-engineer adds or reruns the relevant adversarial tests (large-team pair expansion and common-name resolution cover F1 and F2). code-reviewer then re-reviews the complete diff, including the new tests/** files.
```
