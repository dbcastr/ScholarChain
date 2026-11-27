# Phase 16 review report 03: code-reviewer on the offline evaluation tooling (verbatim)

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Read-only adversarial review of the Phase 16 offline evaluation tooling from experiment-engineer (all untracked). Scope: the collector, the shared code, 11 derivation scripts, 9 self-tests, 10 manifests plus the answer-rating template, and PLAN.md repair 02. I checked these against agent-report-03, review-report-02, decision-01, decision-02 and work-order-02.
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN (all read-only):
- Read tool on every file under review, plus the files they depend on:
  - scripts/run-experiment.sh:270-330, scripts/lib/common.sh:123-199, scripts/lib/provenance.sh:70-100
  - core Graph.scala, Provenance.scala, Enums.scala
  - spark CanonicalGraph.scala, CoauthorGraph.scala, GraphAnalyticsPipeline.scala
  - hadoop TeamJob.scala
  - entity-resolution Evaluation.scala, ErRecords.scala, EvaluationCli.scala, ResolveCli.scala
  - derive.py:3790-3860, extract_inputs.py, build.sbt marker tasks
- sha256sum on all 11 manifests and on about 35 pinned inputs.
- jq on the raw and derived JSON: the e0 responses, explain records and evidence; the A spark-run-report and run-record; the derived manifests; deployment.json files; CloudWatch labels.
- grep, git ls-files, head of the off-repo dblp XML (to see its encoding).
- The guard refused 4 commands. I retried none of them in another form:
  1. A `sed` substitution. This was my error: the reviewer shell allows only print-only sed.
  2. A `for` loop. Also my error.
  3. A print-only `sed` pipeline whose regex contained `$`. Refused as a "dynamic command word". Probably an over-block.
  4. A `jq` filter containing `>=` with an argument under experiments/*/raw/. Refused as a raw write. Probably an over-block.

TEST RESULTS: Not run. The reviewer allowlist does not include running python3, except `python3 -I -m json.tool`, so I reviewed the tests statically. The author's results are claims I did not see. The per-file counts in agent-report-03 add up to 55 new tests, not the "52" it states (12+14+11+3+3+2+4+2+4).

VALIDATION RESULTS (each verified against the files):

Collector gates (offline_run.py:276-337 and 709-773):
- Each gate matches run-experiment.sh:294-316, the record helpers and approved-commit check in common.sh:123-199, and the record window check in provenance.sh:80-92, without account_id and outputs_sha256. The checks are:
  - the record is tracked and committed at HEAD as a regular blob;
  - it is unmodified and byte-equal to that blob;
  - it lives under docs/agent-runs/;
  - all 11 keys are present and experiment_run_approved is true;
  - experiment_id, manifest_path, manifest_sha256, environment, region and cost_bound_usd match the manifest;
  - the run_id format matches the runner's;
  - the 72 h window and expiry are measured from the committer time of the record's last commit;
  - git_sha is 40 lowercase hex, exists, and is an ancestor of HEAD;
  - `git diff --name-only --no-renames` from git_sha to HEAD lists only the record.
- Field parsing matches sc_record_field. The file name is also bound to the run ID, which is stricter than the runner.
- The tree-clean check runs before the approval check.
- run_id and experiment ID are both restricted to [a-z0-9-], so neither can traverse a path.
- No run starts without a tracked, matching record.

Raw immutability:
- An existing raw directory is refused with exit 26 (`os.path.lexists`).
- `os.makedirs` without exist_ok cannot reuse a directory.
- Ctx.raw_path refuses any existing file.
- No kind writes run-record.json.
- A FAILED run is kept: every Exception after the raw directory exists produces a run record with status FAILED and exit 72.

Derived outputs:
- check_out_dir runs in every derive() and again in Outputs.write. It follows symlinks and `..`, and refuses anything inside experiments/*/raw/. Self-tests cover this.

Off-repo inputs:
- They are only read: verify_inputs, gzip readers, parse_dblp.
- Each off-repo file is pinned through a SHA256SUMS whose own sha256 is in the manifest.
- The dblp subset is declared ISO-8859-1, which matches the latin-1 decoding in graph_checks.py:514.

No writes to docs/agent-runs/** or ratings/:
- factory_metrics.py and deploy_records.py only read and run git.
- make_rating_sheet.py refuses a ratings/ directory.
- The only exception is an operator-supplied --out (finding 6).

Clean build (offline_run.py:624-652):
- The clone goes to `<work_real>/<run_id>/repo`, and work_real must be outside the repository (line 720).
- `git clone --no-hardlinks` only reads the source repository. Every later git command uses `-C <clone>`, and sbt runs with cwd set to the clone.
- build.sbt:838-843 writes the markers under the clone's own base directory.
- The tests find the repository root from user.dir, which is the clone.
- No path writes to the main repository or its .git.
- Residual 3 remains: only code review covers what `sbt check` runs.

Measurements against the plan:
- Intervals:
  - Wilson and Clopper-Pearson for proportions; Wilson is suppressed when n < 10 and the cell is marked descriptive.
  - Bootstrap only when n >= 10 and the values are not all equal (p16common.py:377-403).
  - The closed forms are tested.
- ER (er_gold_derive.py):
  - Weight is eligible/labelled, which is 329/202 on the real set.
  - The census stratum is held fixed and refused if it is not a full census.
  - Clusters are the same-work workId; AMBIGUOUS items are excluded first.
  - A degenerate bootstrap is suppressed.
  - The confusion-matrix cross-check matches Evaluation.scala's output structure (confusionMatrix, byMatchPath, sufficiency).
  - The queue, label and decision field names are correct.
- D-scaling: T1 is the first DesiredTaskCount increase and T2 is the RunningTaskCount change plus one period. Segments with n >= 30 get a block bootstrap; whole-run figures are secondary and labelled (perf_tables.py:125-164).
- e0 latency: the negative-latency rows are listed. The restored p50 (rank 17 of 33) matches PLAN 6.1.
- Spark totals are read from `.spark.totals` of the pinned spark-run-report (770c0cf1).
- Recall@K is not aggregated; retrieval_tables omits every graph @K column.
- Real-data edge and path validity n = 0 is stated in answer_audit's summary. pathCorrect itself is not reported (finding 5).

graph_checks against the schema:
- Export field names match core Graph.scala and Spark CanonicalGraph.scala, and _manifest.json: nodeId, nodeType, properties, edgeId, edgeType, fromId, toId, researcherA, researcherB, windowStartYear, windowEndYear, jointPublicationCount, representativeWorkIds, policyVersion.
- Property and provenance names also match: Work year, primarySource, doi and title; AuthorMention workId, source, position and rawName; provenance sources as `<sourceType>/<snapshot>`.
- The extract format matches extract_inputs.py.
- Window-report keys match the A raw report.
- EXPECTED_ENDPOINTS equals core `GraphEdge.endpointValidators` (Graph.scala:573-584) for all six edge types that are produced.

Edge support (the open check from review-report-01): confirmed consistent.
- teams.sources is [dblp] in the cloud config (infra/config/inputs/scholarchain-config-course-10k.yaml:531).
- The Hadoop `authorships` dataset is written only by TeamJob, only for team-source works (TeamJob.scala:72-74, 155-158).
- So the export's AUTHORED edges, built from hadoop.authorships at CanonicalGraph.scala:381-410, are dblp-only, as the coauthor pairs are.
- The pair year comes from the dblp team basis record, which is also the Work node's primary record.
- oversizeTeamWorks is 0 in the A report, so team truncation does not distort the counts.

Manifests:
- All 11 manifest sha256 values equal the values in agent-report-03.
- About 35 pinned inputs re-hashed equal across p16-repro-regen (7 inputs), p16-er-gold (5), p16-graph-integrity (all 10 repo inputs), p16-perf-tables (10), p16-answer-audit (repo inputs), p16-spark-known-graphs and p16-rag-benchmark.

PLAN.md: sha256 is ebed8e4c…, as stated. Section 2.3 (cluster rule and census), section 6.3 (segment split) and section 15 hold the two "Repair 02 change" lines and match the code.

VERDICT: REQUEST_CHANGES

FINDINGS (severity | file:line | failure input | expected impact | owning agent):

1. major | experiments/tools/factory_metrics.py:67-68, 119 and 238-241
   - Failure input: any evidence line that names guard-dangerous or guard-ownership and contains "refus" or "block" is counted as a disclosed block. The rule matches 81 lines across docs/agent-runs. Many describe the guard's design or are review findings, not block events:
     - docs/agent-runs/phase-11/review-report-05.md:114, "N7. minor (over-block) | guard-dangerous.sh:625-628";
     - phase-11/agent-report-16.md:18, "CHANGE (guard-dangerous.sh — new passes only ADD blocks";
     - phase-12/review-report-04.md:38, a fail-open analysis matching "refuses".
   - The rule also counts one line for several events: phase-12/agent-report-16.md:35 "Three Bash calls were refused" counts 1. And it misses refusals worded without the hook name: agent-report-03:55-58.
   - Impact: hook_blocks_disclosed.csv is labelled "low: lower bound from disclosures", but the count is inflated by phases 11-12 (the guard-development phases) and is neither a lower nor an upper bound. The PLAN 7.2 metric "hooks that prevented an unsafe action" would be overstated in the Phase 17 write-up. This is an unsupported claim built into the tool.
   - Fix: count only first-person event disclosures (a pre-registered phrase list), or report the figure as "lines mentioning a guard together with refuse/block, not an event count", and drop the "lower bound" label. Add a self-test with a design-discussion line that must not count.
   - Owner: experiment-engineer.

2. minor | experiments/tools/make_rating_sheet.py:93-96
   - Failure input: `--key-dir <repo>/new1/new2` where neither directory exists. The repository-root probe runs `git -C <repo>/new1`, which fails, so root is None and the "key outside the repository" check is skipped. The key is then written inside the repository.
   - Impact: the item-to-question key leaks into the work tree, which defeats the PLAN 5.4 order-hiding and could be committed before the ratings. test_ratings.py:84 only covers a key directory whose parent exists.
   - Fix: walk up to the nearest existing ancestor before probing, or compare against the known repository root.
   - Owner: experiment-engineer.

3. minor | experiments/tools/answer_audit.py:65-70 and 257-258
   - Failure input: the real explain issue codes (explain.jsonl):
     - q25 and q27 start with OUTPUT_VIOLATIONS and OUTPUT_INVALID, which PLAN 5.1's probe counts as SYNTHESIS_FAILED;
     - q32 has NO_RANKING;
     - q14's first code is INVALID_REQUEST;
     - q28 has MODEL_ABSTAINED.
     None of these matches REASON_GROUPS, so each primary reason is "other".
   - Impact: abstention_reasons.csv reports 2 synthesis failures instead of the 4 the plan describes, and lists the no-ranking control under "other". The issueCodes column keeps the raw codes, so no data is lost, but the grouped counts under-report.
   - Fix: map the observed code vocabulary before the run (the mapping is pre-registered, not fitted), or state the "other" members in the summary.
   - Owner: experiment-engineer.

4. minor | experiments/tools/answer_audit.py:143-150
   - Failure input: a VERIFIED claim with no researcher ID whose numbers are only window years or rank tokens. For example, "Ranks 3 in 2015-2026" citing a TEXT_CHUNK falls through to AGREES with nothing compared.
   - Impact: vacuous agreements would inflate "audit agreement" and the denominator of the independent contradiction rate. The real e0 r1 claims do not trigger this today (every VERIFIED claim has an ID or a metric number), so it is latent.
   - Fix: return NOT_AUDITABLE when no ID was checked and no number was matched against a metric.
   - Owner: experiment-engineer.

5. minor | PLAN.md:523-526, 359 and 400 against the scripts
   - Three plan items are not implemented or not recorded:
     1. PLAN 5.1 says "Phase 16 reports pathCorrect as an abstention-driven score". No Phase 16 table reports pathCorrect: grep finds it in no new script. So the only figure left is v13's unlabelled 0.3333.
     2. PLAN 3.2 asks for sourceRecordIds to be "consistent with the node ID". graph_checks.py:293-310 checks only that they are non-empty.
     3. PLAN 3.4 says "scratch path recorded". offline_run.py:765 strips resolvedPath, so the off-repo root is not recorded (the sha256 values are).
   - Impact: the plan and the outputs drift apart; documentation-engineer may cite pathCorrect without the abstention caveat.
   - Fix: implement or record each item, or amend the plan with a "Repair" line.
   - Owner: experiment-engineer.

6. minor | experiments/tools/p16common.py:110-115 and 287-298
   - Failure input: `ratings_derive.py <raw> --out experiments/p16-answer-rating/ratings`, or `--out docs/agent-runs/phase-16/x`, or `--out experiments/e0-fused-retrieval/derived/e0-fused-retrieval-p15-10k-07-r1`.
   - Impact: the output guard refuses only raw trees, so a mistyped --out can write into human-only ratings/, human-owned evidence, or committed Phase 15 derived evidence. PLAN section 1 item 4 says those directories stay as evidence. The defaults are safe.
   - Fix: refuse docs/**, any ratings/ path component, and existing derived directories under experiments/ other than experiments/p16-evaluation/derived/.
   - Owner: experiment-engineer.

7. minor | experiments/tools/test_offline_run.py:215-274, test_graph_checks.py:87-88, test_ratings.py:84
   - Tests that would still pass if the behaviour broke:
     - kind_repro_build (clone, checkout, status, sbt) and the success path of kind_test_capture have no self-test;
     - no test covers a modified, unstaged approval record or a symlinked record (test_uncommitted_manifest modifies the manifest), although agent-report-03 says "Each refusal has a self-test case";
     - the provenance fixtures use only the dict form of `sources`, while the real export uses `<sourceType>/<snapshot>` strings (_manifest.json "encoding"), so the string branch of graph_checks.py:286-287 is untested;
     - the nested key directory of finding 2 is untested.
   - Impact: regressions in these paths would go unnoticed.
   - Owner: experiment-engineer.

8. minor | experiments/tools/factory_metrics.py:51-59 and 199-201
   - Failure input:
     - docs/agent-runs/phase-15/plan-aproval-2.md (a typo) and neptune-load-only-approval-p15-10k-06-diag-01.md are classified "other", so manual_interventions.csv undercounts approvals;
     - reports_by_agent.csv carries "high" reliability but does not list the files needing manual reading, as PLAN 7.2 requires. The warnings exist only in raw.
   - Impact: unstated assumption that approvals follow the file-name pattern; the reliability note is incomplete.
   - Owner: experiment-engineer.

9. minor | experiments/tools/p16testkit.py:29-33
   - Failure input: every self-test run creates repositories with `tempfile.mkdtemp` and never removes them. 492 `/tmp/p16-selftest-*` directories exist now.
   - Impact: unbounded temporary disk growth (cost and cleanup).
   - Fix: use addCleanup with shutil.rmtree, or TemporaryDirectory.
   - Owner: experiment-engineer.

ASSUMPTIONS:
- I could not run the Python self-tests. I did not see any test result.
- I did not read the gzip export or extract contents (no zcat allowed). Field names were verified from the Scala writers, `_manifest.json` and extract_inputs.py.
- D-scaling T1 = 19:07 and T2 = 19:09 are taken from PLAN 6.1. My direct jq check was refused by the guard (over-block 4 above).
- A false alarm I raised and then withdrew: kind_repro_regen would crash on `"labels": null`. jq `has("labels")` shows the key is absent in all 6 non-e0 derived manifests, so there is no crash.

RISKS:
- graph_checks "Work nodes with an AUTHORED edge" will flag every Work without a dblp record as an orphan, because AUTHORED edges are dblp-only by design (TeamJob). Any such failure is a property of the definition, not a Hadoop or Spark defect.
- answer_audit NUMBER matching accepts a value from any cited METRIC_RECORD, not only the record of the researcher the claim names. This is lenient by its pre-registered rule.
- subprocess timeouts kill only the sbt launcher, and its JVM may outlive the timeout.
- Derived outputs make the tree dirty. Later collector runs need those outputs committed first (disclosed by the author).
- Python 3 standard-library runtime of graph_checks on the full export is not measured.

MANUAL ACTION REQUIRED:
- The human decides whether to accept findings 2-9 as is or route them for repair with finding 1. No approval records should be written until the repair is re-reviewed.
- The guard over-blocks 3 and 4 (a `$` inside a quoted print-only sed regex; a `>=` inside a quoted jq filter) are evidence for factory-engineer, through the human.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator routes finding 1 (major) and findings 2-9 to experiment-engineer, then requests a re-review after the repair. Approval records and runs wait until that re-review.
