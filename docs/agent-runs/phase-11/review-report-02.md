# Phase 11 review report 02: code-reviewer, complete uncommitted Phase 11 diff against HEAD 96654ed

Archived verbatim by the orchestrator from the code-reviewer's final report.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: docs/agent-runs/phase-11/repair-16.md. This is the second-pass, read-only adversarial re-review of the complete uncommitted Phase 11 diff against HEAD 96654ed, including untracked files (production repairs, the constitutional hook diff, and tests/**).
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN (all read-only):
- git status --short --untracked-files=all; git diff --stat HEAD
- git diff HEAD on: core main; spark (WindowAnalytics, HadoopExport, Rows, RowContracts, Integrity, GraphAnalyticsPipeline, Summaries); storage (MetricsLoader, SparkExportRows, SparkLoadExport, NeptuneLoadPlanner); rag (Facts, GraphStages, Synthesis, Evidence, Answer, CollaborationWorkflow); ER main; build.sbt; .scalafmt.conf; project/BuildPolicy.scala; all .claude hooks, the code-reviewer agent file, CLAUDE.md and docs/agents.md; datasets scripts; the services, rag, core and storage test resources; ServiceFixtures; the modified rag suites; spark Upstream and InputContractSuite
- `git diff HEAD --stat -- modules/services/src/main`: empty
- cat, sed -n, grep and rg on new files (OversizeTeams.scala, UnexpandedTeams.scala, format-scala.sh, test-hooks.sh, the new suites), the review and test reports, and the Hadoop TeamJob and PipelineDriver contracts
- One grep was blocked by the guard as a constitutional write. The cause was the literal `rm\b` in the pattern next to a `.claude/` path (a false positive). I rephrased it; nothing ran.

TEST RESULTS: not run (the reviewer is read-only). I relied on the archived evidence: `sbt check` exit 0 (test-report-02.md, agent-report-13.md), validate-datasets OK, test-hooks 216/0 (agent-report-01.md).
VALIDATION RESULTS: every finding below was traced through the cited code paths. Suspicions I could not confirm are listed under UNVERIFIED.

VERDICT: REQUEST_CHANGES
- The constitutional hook diff has one critical finding: the F3 fix can be bypassed.
- The production repairs (F1, F2, F7, D1–D3, B1) have no critical or major finding. If the hook diff is judged separately, the production diff on its own could be approved, with the minor findings below noted.

FINDINGS (severity | file:line | failure input | expected impact | owning agent)

1. critical | .claude/hooks/guard-dangerous.sh:350-353, 416, 532, 605 (also test-hooks.sh:136; docs/agents.md, "Reviewer cannot write" row) | factory-engineer (human ratification)
   - Cause: the quote-aware awk tokenizer keeps a literal newline inside a quoted word (states A and Q append it with `w = w c`) and prints each segment with `print segs[q]`. The bash loop then reads that output line by line (`while IFS= read -r line ... done < <(... | tail -n +2)`). So one quoted argument containing a newline is cut in two:
     - the first line is checked with a truncated word list;
     - the second line becomes a fake segment, accepted whenever its first word is an allowlisted command.
   - Sections 1–7 do not catch it either: FLAT turns the newline into ` ; `, so `\bfind\b[^;&|]*... -exec rm` and similar regexes stop at it.
   - Failure inputs. I checked each statically and ran none of them; `<NL>` is a newline inside the quotes:
     - `git log '--format=x<NL>echo' --output=out.txt`
       - The guard checks `git log --format=x`, then `echo --output=out.txt`, and allows both.
       - git writes out.txt. This is the exact F3 `--output` case.
     - `find . -name 'x<NL>echo' -o -exec rm -rf {} +`
       - The guard checks `find . -name x`, then `echo -o -exec rm -rf {} +`, and allows both.
       - find runs rm on every path not named "x<NL>echo", i.e. recursive deletion from the working directory.
       - Any `-exec sh -c ...` works the same way: arbitrary command execution.
     - `sed -n 'p<NL>wc' FILE`
       - The guard sees `sed -n p FILE`.
       - GNU sed treats the second line as `w c` and writes ./c (`which` would give ./hich).
   - Impact:
     - the reviewer's read-only floor is bypassed: file writes, deletion and command execution;
     - a prompt injection inside reviewed content (dataset samples, retrieved text) could trigger it, which is F3's own threat model;
     - test-hooks.sh:136 (`sed -n "1p<NL>w out.txt"`) passes only because `w out.txt` is not an allowlisted word, so the suite would stay green with this bypass.
   - Fix:
     - set the F (refuse) flag in the awk tokenizer when a word contains a newline or another control character, or encode words so that a segment cannot span lines;
     - add regression cases for the three inputs above.

2. minor | modules/rag/src/main/scala/scholarchain/rag/workflow/Synthesis.scala:673 vs 691-700 and 1266 | rag-engineer
   - Failure input: a claim states "A and B have 3 joint publications" and cites only the EdgeFact. The bundle also holds A's degree-complete metric record (or a structurally complete path), which the claim does not cite.
   - What happens: `edgeCountComplete` reads the whole bundle, so the assertion becomes SUPPORTED and the claim can be VERIFIED instead of PARTIAL. The doc comment at :673 says "an uncited fact can never make a claim stronger".
   - Impact:
     - the conclusion is logically sound, but a claim's exactness rests on evidence it does not cite (CLAUDE.md: claims cite evidence IDs);
     - the doc comment is false.
   - Fix: require the completeness fact to be cited, or correct the comment and record the rule.

3. minor | modules/entity-resolution/src/main/scala/scholarchain/er/resolve/Resolver.scala:462-517 (doc at :468, "er-policy-v2 assignment rule") | entity-resolution-engineer
   - Failure input: the same inputs resolved by the HEAD build and by this build. Both stamp er-policy-v2. A mention with an UNRESOLVED link gets confidence 1.0 in one and below the accept threshold in the other.
   - Impact: provenance (the policy version) cannot tell the two confidence semantics apart. Gold-set and calibration records keyed by policy version mix them.
   - This is the "reuse the policy label" design choice. It is acceptable short term only if the human records it; otherwise bump the label in ER, the rag config and the core example together.

4. minor | datasets/scripts/fetch-openalex.sh:143 (header claim at datasets/scripts/common.sh:25) | dataset-engineer
   - Failure input: `--full --confirm-full-download` while the S3 prefix holds objects beyond the snapshot manifest.
   - What happens: `aws s3 sync` copies them with no byte cap, while the printed EXP is only the manifest total.
   - Impact: an opt-in full download can exceed the size the human confirmed. The common.sh header implies every full retrieval is capped.
   - This was already disclosed in agent-report-13 and not routed. It does not block.

STATUS OF FIRST-PASS FINDINGS
- F1: CLOSED.
  - Spark:
    - consumes oversize-teams (required; an empty dataset is accepted; a missing one is refused);
    - computes MEMBER as `coauthorOccurrences > 0` on the same (work, researcher) and work-year inputs as TeamStats;
    - computes COMPONENT through the component membership of the full window vertex set (teamStats.keys);
    - derives the metric flags and the exclusion rows from one RDD (`incompleteMembers`), so they agree;
    - RowContracts enforces `scope == MEMBER` exactly when occurrences > 0.
  - core: v2 validator added (degree flag equals `omitted == 0`; structural complete implies degree complete); v1 is retired.
  - storage: v1 rows and exports are refused; types are checked before the core read; the completeness attributes are cross-checked; rankings carry `rankingIncompleteValues` counted over all rows.
  - rag:
    - lower-bound measures (distinct coauthors, weighted degree, coreness, component size) are PARTIAL;
    - isolation values the omission disproves CONFLICT;
    - DIFFERENT_COMPONENT with an incomplete endpoint is MISSING;
    - paths from an incomplete or unknown endpoint are PARTIAL (upper bound);
    - community values are PARTIAL;
    - incomplete ranks are PARTIAL;
    - exactness and absence wording are refused.
  - I found no path that serves an edge-derived measure as VERIFIED for an affected researcher.
- F2: CLOSED. Confidence is capped below nextDown(accept) and below the agreement with each open link. The cap uses the same configuration value as rag's identityAcceptThreshold (WorkflowConfig.scala:232). Downstream, Hadoop and Spark filter only on decision == ACCEPTED, so the graph keeps the mention. Tested in AssignmentConfidenceSuite and OpenLinkIdentityCrossModuleSuite. See minor finding 3.
- F3: NOT CLOSED (finding 1). The originally listed forms are blocked, but the newline split re-opens all of them.
- F4: CLOSED. The formatter works on a private copy and applies it by atomic rename after a content-signature check and a concurrent-change check; it restores from a snapshot and never starts an sbt server. Nit: project_for has no entry for tests/spark-adversarial and falls back to `core`. That is harmless, because the mirrored path keeps the scala213source3 fileOverride.
- F5: CLOSED. Only an agent_type of code-reviewer is exempt. An unparsable input defaults to "orchestrator", which stays gated.
- F6: CLOSED for the reviewer (sed print-only, quote-aware segmentation). The `.key` heredoc false positive for writer agents remains as an over-block (see UNVERIFIED).
- F7: CLOSED for curl transfers:
  - sc_capped_curl caps twice (--max-filesize and a `head -c` sink);
  - pipefail is set at common.sh:36;
  - sc_fetch_range requires a 206 of exactly the requested bytes;
  - sc_curl now returns its failure;
  - full downloads go through sc_fetch_full.
  - The aws s3 sync residual is minor finding 4.
- D1: CLOSED. A supporting row must match the edge's pair, window, run and the stable-ID formula under the edge's policy. A graph edge's coauthorEdgeId must equal its own ID. First and last collaboration years must equal the supporting-work years. Tested in SupportingEvidenceScopeSuite.
- D2: CLOSED. SAME_WORK_ID and WORK_ID_MISMATCH are now candidate rejects and no longer abort the run. Tested in CandidateRobustnessSuite.
- D3: CLOSED. The example now uses er-policy-v2 (also the bridge and community parameters, and metricVersion graph-metrics-v1). Tested in ConfigSuite and ExampleConfigContractSuite.
- B1: CLOSED.
  - sparkAdversarialTests is Scala 2.13, a test project, with exact edges to sparkAnalytics and core2_13 (test->compile).
  - spark-sql is Test-scope at the ledger version.
  - BuildPolicy refuses any edge into a test project and checks job assemblies for test artifacts.
  - There is a one-forked-test-JVM limit.
  - CLAUDE.md module boundaries still hold: no runtime module reaches hadoop or Spark.

SERVICES
- `git diff HEAD -- modules/services/src/main` is empty.
- Decoupling the frozen wire fixtures from rag's version labels (fake-planner-v1 and similar) is sound. services passes the labels through verbatim, the wire shapes did not change, and EndToEndSuite asserts rag's live versions against rag's constants.

DESIGN CHOICES
- SAME_COMPONENT stays exact; edge counts are PARTIAL unless an endpoint is known degree-complete: ACCEPTABLE and correct.
  - Omitted edges only join MEMBERs, so they can merge components but never split them.
  - A pair's joint count misses a work only when both endpoints are MEMBERs.
  - The path-based upgrade is valid: a structurally complete component holds no MEMBER. See minor finding 2 on citation.
- Spark metricVersion stays graph-metrics-v1 while the row schema is v2: ACCEPTABLE. No measure value changed, the schema version is explicit, and v1 rows decode as CORRUPT/UNSUPPORTED_SCHEMA_VERSION. summaryVersion was correctly bumped to v2 because the text changed.
- GET /v1/explain carries the claim status but not the uncertainty label: ACCEPTABLE. It is an audit view: the status plus the MEASURES_INCOMPLETE, SEPARATION_INCOMPLETE and RANKING_INCOMPLETE issues are present, and the answer response carries the labels. Adding the label later would be clearer.
- uPickle null and string coercion guarded only for ResearcherMetrics and the storage completeness fields: ACCEPTABLE for this phase. It is a residual risk for other core records (for example a null count reading as 0); recommend a domain-engineer follow-up.
- The ER cap reuses the policy label: a minor defect (finding 3), not blocking.
- format-scala.sh formats only with the scalafmt CLI or an already-running sbt server; agents run `sbt fmt`: ACCEPTABLE. scalafmtCheckAll in `sbt check` remains the gate.

TESTS
- New and changed tests assert concrete values, statuses, reasons and cited work IDs. The few `.nonEmpty` asserts in CompletenessSuite are preconditions followed by value assertions.
- The contrast tests show the old behaviour would fail: IncompleteMetricsCrossModuleSuite:419 (pre-F1 row) and OpenLinkIdentityCrossModuleSuite:207 (pre-F2 confidence).
- I found no loosened expectation. The rag suite edits are version-label updates and the ErPolicy fixture; AuditSuite assertions were tightened to the v2 labels.
- Secondary behaviour changes are covered: the ER run-report counters, WORK_ID_MISMATCH, incompleteWindows, rank-item consistency, the completeness-attribute CORRUPT check, the collaboration-year check, the glossary and gap notes in the summary, and the summary sentence.
- Exception: the hook regression suite misses the newline bypass (finding 1).

PHASE GATE
- Every production behaviour change I reviewed has a test that would fail if the behaviour broke.
- No reviewer wrote production code.
- Repair records name owners and rerun evidence (repair-16 table, agent-report-01..13, test-report-02).

UNVERIFIED (not findings):
- The `.key` heredoc secret-access false positive (agent-reports 07, 11, 12): I did not re-derive the regex. It is an over-block and does not weaken the floor.
- Nothing automatically checks that Spark's OversizeTeamRecord mirror stays equal to Hadoop's OversizeTeam. They are equal today (HadoopRecords.scala:104-118), but a cross-JVM contract test is not possible in one project.
- U2 (the cost of the GraphQueries variable-length path expansion) is still open; it needs storage-engineer's bounded load test.

ASSUMPTIONS:
- The archived `sbt check`, test-hooks and validate-datasets outputs are accurate.
- I sampled rather than fully read the large new suites, the Spark Reports/RunReport and the services EndToEndSuite.
- Finding 1 assumes GNU find, git and sed semantics. I traced it statically and executed none of it.

RISKS:
- Until finding 1 is fixed, the reviewer floor described in docs/agents.md and code-reviewer.md is not actually enforced against multi-line commands.
- Naming nit: ServiceFixtures.MetricVersion and rag AuditSuite still use "researcher-metrics-v1" as a metric-version label, which is now also the retired schema name. It is harmless in tests, but confusing.

MANUAL ACTION REQUIRED:
- Human architect: do not ratify the hook diff until factory-engineer closes finding 1.
- Human architect: decide whether reusing the er-policy-v2 label (finding 3) is accepted and record it.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE:
- The orchestrator routes finding 1 to factory-engineer (tokenizer fix plus regression cases, then human ratification).
- Optionally, finding 2 goes to rag-engineer, finding 3 to entity-resolution-engineer (or a recorded human decision), and finding 4 to dataset-engineer.
- After the repair, code-reviewer re-reviews the hook diff.
```
