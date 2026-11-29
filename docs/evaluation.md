# ScholarChain evaluation (Phase 16)

Owner: documentation-engineer. Specification: `docs/assignment/scholarchain-spec.md`, Phase 16 (seven evaluation
groups and the gate). Pre-registered plan: [`experiments/p16-evaluation/PLAN.md`](../experiments/p16-evaluation/PLAN.md).

This write-up reports frozen results. It adds no measurement of its own. One exception is labelled where it
appears: a read-only tally of Work years in the off-repository export, which section 0.3 uses to check the time
windows. Every number cites the committed file it comes from. Each group has two parts:

- **Measured**: values, n, and intervals exactly as the derived tables give them.
- **Interpretation**: what the values mean. It is kept apart and labelled as interpretation.

Negative results, missing data and threats to validity have their own sections (8, 9, 10).

Abbreviations: CP = Clopper-Pearson exact 95 % interval; Wilson = Wilson score 95 % interval; "descriptive" = n < 10,
so no bootstrap interval is given (PLAN.md section 1).

---

## 0. Scope, evidence base and conventions

### 0.1 Offline scope

- **Phase 16 is offline.** It made no AWS call, cost USD 0 and touched no account. Decision:
  `docs/agent-runs/phase-16/decision-01-offline-scope.md` (D9). Every cloud resource had already been destroyed
  before the phase started (PLAN.md line 16).
- **The raw evidence is complete.** Ten offline collector runs plus one ratings recording run make up all of Phase
  16's raw evidence. No further data run takes place (`decision-07-no-further-data-runs.md` item 1;
  `decision-09-ratings-recording-run.md`).
- **The bounded pipeline replay was not performed.** That is `scripts/run-bounded-pipeline.sh --local`, run twice by
  deploy-engineer (decision-07 item 2). It is reported as missing (sections 7 and 9).
- **What the offline scope cannot give** (PLAN.md section 12.1):
  - graph-only and vector-only retrieval;
  - real-data coauthor-edge and path answer validity;
  - aggregate Recall@K and semantic Recall@K;
  - run-to-run variability;
  - 10K per-path ER counts;
  - experiment B and the 50K run;
  - the OpenSearch comparison.

Phase 16 runs. Each has a committed approval record `docs/agent-runs/phase-16/experiment-approval-<run_id>.md`, and
the human ran each collector command (decision-05).

| Run ID | Kind | Collector commit | Status | Derived tables |
|---|---|---|---|---|
| p16-repro-regen-r1 | offline-repro-regen | `c516274` | SUCCEEDED | [derived](../experiments/p16-evaluation/derived/p16-repro-regen-r1/summary.md) |
| p16-er-gold-r1 | offline-er-gold | `2f78350` | SUCCEEDED | [derived](../experiments/p16-evaluation/derived/p16-er-gold-r1/summary.md) |
| p16-graph-integrity-r1 | offline-graph-integrity | `4df714e` | SUCCEEDED | [derived](../experiments/p16-evaluation/derived/p16-graph-integrity-r1/summary.md) |
| p16-spark-known-graphs-r1 | offline-test-capture | `5aada49` | SUCCEEDED | [derived](../experiments/p16-evaluation/derived/p16-spark-known-graphs-r1/summary.md) |
| p16-rag-benchmark-r1 | offline-test-capture | `7f16e59` | SUCCEEDED | [derived](../experiments/p16-evaluation/derived/p16-rag-benchmark-r1/summary.md) |
| p16-answer-audit-r1 | offline-answer-audit | `c283edd` | SUCCEEDED | [audit](../experiments/p16-evaluation/derived/p16-answer-audit-r1/summary.md), [retrieval](../experiments/p16-evaluation/derived/p16-answer-audit-r1-retrieval/summary.md) |
| p16-perf-tables-r1 | offline-perf-tables | `0460fb1` | SUCCEEDED | [derived](../experiments/p16-evaluation/derived/p16-perf-tables-r1/summary.md) |
| p16-factory-evidence-r1 | offline-factory-evidence | `2ef2b6f` | SUCCEEDED | [derived](../experiments/p16-evaluation/derived/p16-factory-evidence-r1/summary.md) |
| p16-clean-build-r1 | offline-repro-build | `6af3231` | SUCCEEDED | [derived](../experiments/p16-evaluation/derived/p16-clean-build-r1/summary.md) |
| p16-deploy-records-r1 | offline-deploy-records | `2c6c868` | SUCCEEDED | [derived](../experiments/p16-evaluation/derived/p16-deploy-records-r1/summary.md) |
| p16-answer-rating-r1 (recording run) | offline-ratings | `16d66bb` | SUCCEEDED | [derived](../experiments/p16-evaluation/derived/p16-answer-rating-r1/summary.md) |

Source for the commit, kind and status of each run: `experiments/<experiment>/raw/<run_id>/run-record.json`
(fields `commitSha`, `kind`, `status`). Each derived directory has a `derived-manifest.json`. It binds the generator
sha256, the raw input sha256 and the output sha256 values.

**Phase 15 inputs evaluated here.** Phase 16 re-examines evidence that Phase 15 froze:
- e0 fused retrieval, run `e0-fused-retrieval-p15-10k-07-r1`, commit `495e374`;
- experiments A, C, D-load, D-scaling and F;
- the p15-10k-07 graph export.

Their run-record sha256 values are in PLAN.md Appendix A.

### 0.2 Decisions that shape the scope (PLAN.md section 11, D1-D9)

| # | Outcome | Record |
|---|---|---|
| D1 | experiment-engineer's offline collector (`experiments/tools/offline_run.py`) with approval checks that mirror the cloud runner | decision-01 |
| D2 | the 5 AMBIGUOUS ER gold items are excluded; no extra labelling | decision-01 |
| D3 | the off-repository inputs (full p15-10k-07 export, subset-v2 10K files) stay on the human's disk; not archived | decision-03 |
| D4 | decision-18 item 2 corrected: experiment A's raw does hold Spark task and shuffle totals | decision-02 |
| D5 | no scan of local session transcripts. decision-01 says "as a lower bound"; PLAN.md "Repair 04 changes" and decision-10 later state that no candidate count is a bound. This write-up follows the later text | decision-01, decision-10 |
| D6 | decision-03 says "the human rates the 33 e0 r1 answers" (rubric PLAN.md 5.4), and decision-07 item 4 says the ratings "are the human's own judgements". **In fact the ratings were drafted by a model (experiment-engineer, a Claude agent) and reviewed by the human, who accepted them with zero changes.** This departs from both decisions and from PLAN.md:165. No phase-16 decision-08 record is committed (section 4) | decision-03, decision-07; [manifest notes](../experiments/p16-answer-rating/manifest.json); agent-reports 23 and 24 |
| D7 | the raw-source provenance audit runs offline against the local subset-v2 10K files | decision-01 |
| D8 | the out-of-cadence commits are classified by a model, not by the human | decision-10 |
| D9 | offline only | decision-01 |

### 0.3 Data window

**Measured.**
- **Input.** dblp snapshot 2026-10-03, subset-v2, 10K tier: "10,621 dblp works (V10: 5 venue streams, 2010-2026)".
  The subset command is `subset-dblp.sh ... --years 2010-2026`. Source:
  [`datasets/dataset-manifest.yaml`](../datasets/dataset-manifest.yaml), lines 45 and 161.
- **Spark windows.** They are configured as `windows: ["1936-2026", "2003-2014", "2015-2026"]` in two places:
  - the 10K cloud run's configuration,
    [`infra/config/inputs/scholarchain-config-course-10k.yaml`](../infra/config/inputs/scholarchain-config-course-10k.yaml),
    line 201;
  - the local Spark configuration it mirrors,
    [`modules/spark/config/spark-local-bounded.yaml`](../modules/spark/config/spark-local-bounded.yaml), line 34.
  The comment above that line calls 2003-2014 and 2015-2026 "two disjoint 12-year windows: the only pair this run
  reports as `comparable`".
- **Work years in the export.** documentation-engineer tallied the `year` property of every Work node in the
  off-repository export. This was a read-only check. The export files were
  `~/scholarchain-scratch/e0-fused-retrieval/inputs/graph-nodes/part-0000{0,1}.jsonl.gz`, sha256 `b8d252fc...b915` and
  `ad47b3c2...7fde`, equal to the values pinned in the p16-graph-integrity-r1 run record. Result:
  - 10,633 Work nodes, every one with a year from 2010 to 2026;
  - 2,348 Works in 2010-2014 and 8,285 in 2015-2026;
  - no Work before 2010.

  This tally is not part of any committed derived table.

**Interpretation.**
- The window **labels** do not describe the data:
  - "1936-2026" covers 2010-2026;
  - "2003-2014" covers only 2010-2014, which is 5 years, not 12;
  - "2015-2026" covers 2015-2026.
- So the configuration's claim that 2003-2014 and 2015-2026 are comparable 12-year windows does not hold for this
  input. Any comparison between those two windows compares 5 years of data with 12.
- This is a labelling limitation. It is not an error in a computed value, because each window's metrics are computed
  over the years that exist in it.
- Every window label below is quoted as the system writes it.

### 0.4 Interval and independence rules (pre-registered)

**Interval rules** (PLAN.md section 1):
- **Proportions:** Wilson and CP.
- **Means of continuous per-item values:** the seeded percentile bootstrap, used only when n >= 10 and the values are
  not all equal.
- **n < 10:** the cell is descriptive.
- **Clustered items** (ER pairs from one work, claims within one answer) are labelled as such.

**Pre-registered label sources** (PLAN.md section 1, "Independence rule"). The plan says each label comes from one of:
- human: ER gold, answer ratings (not as carried out; see "Departure" below), and the AMBIGUOUS decisions;
- deterministic rules written by experiment-engineer from frozen exports and reviewed by code-reviewer;
- on-paper expected values in the owners' tests.

PLAN.md:165 states in full: "No label comes from Bedrock, from the RAG prompts, or from the orchestrator. No LLM rates
answers."

**Departure from the pre-registered rule.** The answer ratings were not a human first pass. Their actual source is:
**model-drafted (experiment-engineer, a Claude agent), human-reviewed, accepted with zero changes** (section 4). This
contradicts:
- "No LLM rates answers" (PLAN.md:165);
- decision-03 ("the human rates the 33 e0 r1 answers");
- decision-07 item 4 ("The ratings are the human's own judgements").

Every other label source above holds as pre-registered. No label comes from Bedrock or from the RAG prompts.

**Versioning** (spec gate). The benchmark questions and labels are versioned and bound to their runs by sha256:
- `e0-questions-v1` and `e0-labels-v1` (PLAN.md section 9 and Appendix A);
- ER gold `er-gold-label-v1`;
- `rating-sheet-v1`;
- the rag fixture benchmark `benchmark-queries-v1` and `adversarial-synthesis-v1`.

---

## 1. Entity resolution

Source: [`p16-er-gold-r1`](../experiments/p16-evaluation/derived/p16-er-gold-r1/summary.md) (er-gold-derive-v1).
The run used adjudicator `none`. The derive joins the human labels with the pair decisions independently of the
harness, and its confusion matrix equals the harness's (summary.md).

### Measured

**Population.**
- 225 eligible decided pairs. 5 AMBIGUOUS items are excluded (D2).
- Strata: non-obvious, 28 eligible (a census); same-work, 202 of 329 labelled. Weight 1.62871; 54 same-work clusters.

**Confusion matrix, all decided pairs (unweighted)** ([`er_confusion.csv`](../experiments/p16-evaluation/derived/p16-er-gold-r1/er_confusion.csv)):

| gold \ predicted | ACCEPTED | REJECTED | UNRESOLVED | CONFLICT |
|---|---|---|---|---|
| MATCH (199) | 189 | 5 | 2 | 3 |
| NON_MATCH (26) | 0 | 26 | 0 | 0 |

**Per stratum** ([`er_by_stratum.csv`](../experiments/p16-evaluation/derived/p16-er-gold-r1/er_by_stratum.csv); Wilson and CP assume independent pairs):

| scope | n decided | precision | recall | F1 | coverage | unresolved | conflict |
|---|---|---|---|---|---|---|---|
| all (unweighted) | 225 | 1 (189/189; Wilson 0.98008-1; CP 0.980671-1) | 0.949749 (189/199; Wilson 0.909984-0.972479; CP 0.90953-0.975643) | 0.974227 | 0.977778 | 0.008889 | 0.013333 |
| non-obvious (descriptive) | 26 | undefined (0 accepted) | 0 (0/4; CP 0-0.602365) | undefined | 0.884615 | 0.038462 | 0.076923 |
| same-work | 199 | 1 (189/189; Wilson 0.98008-1; CP 0.980671-1) | 0.969231 (189/195; Wilson 0.934508-0.985823; CP 0.934234-0.988626) | 0.984375 | 0.98995 | 0.005025 | 0.005025 |

**Weighted estimate** ([`er_intervals.csv`](../experiments/p16-evaluation/derived/p16-er-gold-r1/er_intervals.csv)):
- The same-work stratum is weighted by 1.62871 (329/202).
- Interval method: same-work cluster bootstrap by `workId`, census fixed, 2,000 resamples, seed 20261127. The
  interval reflects the sampling of the same-work stratum only.

| metric | weighted value | 95 % interval |
|---|---|---|
| precision | 1 | not reported (bootstrap degenerate) |
| recall | 0.957176 | 0.91034-0.988218 |
| F1 | 0.978119 | 0.953066-0.994074 |
| coverage | 0.982127 | 0.963856-0.99226 |
| unresolved rate | 0.007508 | 0.00258-0.016657 |

**By matching path** ([`er_by_path.csv`](../experiments/p16-evaluation/derived/p16-er-gold-r1/er_by_path.csv)):

| path | n | TP | FP | precision | recall | F1 | coverage | harness sufficiency |
|---|---|---|---|---|---|---|---|---|
| DETERMINISTIC_BIBLIOGRAPHIC | 180 | 173 | 0 | 1 | 0.994253 | 0.997118 | 1 | GOLD |
| EXACT_ID | 17 | 14 | 0 | 1 | 0.823529 | 0.903226 | 0.823529 | INSUFFICIENT_FOR_GOLD |
| PROBABILISTIC | 28 | 2 | 0 | 1 | 0.25 | 0.4 | 0.928571 | INSUFFICIENT_FOR_GOLD |
| LLM | 0 | - | - | - | - | - | - | NOT-FEASIBLE: no LLM adjudicator exists (ResolveCli accepts none or fake only) |

**Coverage at 10K scale, no gold labels** ([`er_10k_coverage.csv`](../experiments/p16-evaluation/derived/p16-er-gold-r1/er_10k_coverage.csv); counters from experiment A's raw `spark-run-report.json`):
- resolved mention-to-researcher links 137,980; unresolved author mentions 1,961;
- mention coverage 0.985987; unresolved share 0.014013;
- canonical researchers 42,633, of which 14,286 have no metrics in any window;
- per-path counts at 10K: not available (the ER run report was in S3 and is destroyed).

### Interpretation

- **No false positive.** No NON_MATCH was accepted. But precision rests on only 26 NON_MATCH labels, so it is weakly
  identified (PLAN.md 2.5).
- **Errors are misses, concentrated in hard pairs.** On the 4 non-obvious true matches the matcher accepted none
  (recall 0 of 4, descriptive). On same-work pairs recall is 0.969. The PROBABILISTIC path accepted 2 of its 28
  pairs (recall 0.25, with no false positive). That is consistent with a conservative acceptance threshold on that
  path, but Phase 16 did not test it.
- **The harness's recall is conditional on blocking.** A true match that blocking never paired is not in the queue.
  The 0.95-0.97 figures are therefore upper bounds on end-to-end recall, not end-to-end recall.
- **The 10K counters agree with the graph.** The 1,961 unresolved mentions equal the graph export's AuthorMention
  orphans (section 2). The two sources agree.

---

## 2. Graph correctness

Sources: [`p16-graph-integrity-r1`](../experiments/p16-evaluation/derived/p16-graph-integrity-r1/summary.md)
(graph-checks-v2) and [`p16-spark-known-graphs-r1`](../experiments/p16-evaluation/derived/p16-spark-known-graphs-r1/summary.md).

How the checks work:
- The expected values are an independent standard-library Python recomputation, built from the definitions in the
  Spark run report, never read from Spark's outputs (PLAN.md 3.2).
- A failed check is a finding for spark-engineer, not a label change.
- Inputs: the committed extract, the full p15-10k-07 export (off-repository, sha256-pinned), experiment A's
  `spark-run-report.json`, e0 `evidence.jsonl` and the local 10K subset. All are listed with sha256 in
  `experiments/p16-graph-integrity/raw/p16-graph-integrity-r1/run-record.json`.

### Measured: integrity, duplicates, orphans, edge support

From [`integrity.csv`](../experiments/p16-evaluation/derived/p16-graph-integrity-r1/integrity.csv), [`duplicates.csv`](../experiments/p16-evaluation/derived/p16-graph-integrity-r1/duplicates.csv), [`orphans.csv`](../experiments/p16-evaluation/derived/p16-graph-integrity-r1/orphans.csv) and [`edge_support.csv`](../experiments/p16-evaluation/derived/p16-graph-integrity-r1/edge_support.csv):

| check | compared | failed | pass rate |
|---|---|---|---|
| both endpoints exist, and endpoint types are as pre-registered: AFFILIATED_WITH / AUTHORED / COAUTHORED_WITH / HAS_TOPIC / PUBLISHED_IN / RESOLVES_TO | 22,598 / 49,064 / 242,251 / 29,349 / 10,633 / 137,980 | 0 each | 1 |
| nodeId unique | 195,491 | 0 | 1 |
| graph edgeId unique | 491,875 | 0 | 1 |
| coauthor edgeId unique; canonical pair unique per window; no self-pair; researcherA < researcherB; edgeId follows the core CoauthorEdgeId formula | 242,251 each | 0 | 1 |
| one metric row per researcher and window | 58,077 | 0 | 1 |
| metric researcherId is a Researcher node | 58,077 | 0 | 1 |
| coauthor-edge support: jointPublicationCount equals the supporting works; representativeWorkIds are supporting works; at least one supporting work (dblp team filter, and with no filter) | 242,251 each | 0 | 1 (CP 0.999985-1) |
| orphans: Researcher with a RESOLVES_TO or AUTHORED edge | 42,633 | 1,624 | 0.961907 (CP 0.960047-0.963705) |
| orphans: Work with an AUTHORED edge | 10,633 | 13 | 0.998777 |
| orphans: AuthorMention with a RESOLVES_TO edge | 139,941 | 1,961 | 0.985987 (equals Spark `unresolvedAuthorMentions` 1,961) |
| orphans: Researcher with a metric row in some window | 42,633 | 14,286 | 0.664907 (equals Spark `researchersWithoutMetricsInAnyWindow` 14,286) |

### Measured: recomputed metrics per window

From [`metric_recompute.csv`](../experiments/p16-evaluation/derived/p16-graph-integrity-r1/metric_recompute.csv). Window labels are quoted as the system writes them (section 0.3).

| check | "1936-2026" failed / compared | "2003-2014" failed / compared | "2015-2026" failed / compared |
|---|---|---|---|
| edge endpoints have a metric row in the window | 0 / 28,086 | 0 / 5,955 | **33 / 23,499** (0.998596) |
| distinctCoauthorCount equals distinct neighbours | 0 / 28,347 | 0 / 6,091 | **14 / 23,639** (0.999408) |
| weightedDegree equals the sum of jointPublicationCount | 0 / 28,347 | 0 / 6,091 | **14 / 23,639** (0.999408) |
| componentSize equals the recomputed component size | 0 / 28,347 | 0 / 6,091 | **19,219 / 23,639** (0.186979; CP 0.182026-0.192009) |
| componentId partition equals the recomputed partition | 0 / 1,422 | 0 / 634 | **1 / 1,132** (computed 1,134 components; exported 1,132; Spark report 1,132; failing componentId "0") |
| coreness equals the recomputed coreness | 0 / 28,347 | 0 / 6,091 | **49 / 23,639** (0.997927; max 61 in both) |
| communitySize equals the members in the window | 0 / 28,347 | 0 / 6,091 | **79 / 23,639** (0.996658) |
| community count and cross-community edges equal the Spark window report | 0 / 2 | 0 / 2 | **1 / 2** (count 3,137 = 3,137; cross-community edges computed 24,056, Spark report 24,088) |
| **bridgeScore equals the recomputed cross-community degree (given the exported communities)** | **5,382 / 28,347** (agreement 0.810139; CP 0.805524-0.81469) | **645 / 6,091** (0.894106; CP 0.886107-0.901725) | **4,576 / 23,639** (0.806422; CP 0.801326-0.811442) |
| seeded pair: a path exists iff both ends share a componentId | 0 / 200 | 0 / 200 | 0 / 200 |
| e0 path subjects q12, q13, q14: BFS hops equal the label | - | - | 0 / 3 (q12 2 = 2; q13 3 = 3; q14 none = none, maxDepth 6) |

Failing IDs are listed in the raw `checks.jsonl`, capped at 1,000 per check. The cap was reached for bridgeScore in
"1936-2026" and "2015-2026", and for componentSize in "2015-2026".

### Measured: provenance audit

From [`provenance_audit.csv`](../experiments/p16-evaluation/derived/p16-graph-integrity-r1/provenance_audit.csv). Seed 20261127; CP intervals.

| check | n | failed | pass rate (CP) | detail |
|---|---|---|---|---|
| sampled graph-nodes, graph-edges, coauthor-edges and researcher-metrics: provenance complete and bound to the graph run | 50 each | 0 | 1 (0.928878-1) | `contentHashNull` 50 of 50 in each sample |
| sampled graph-nodes: sourceRecordIds consistent with the node ID | 34 | 0 | 1 (0.897182-1) | 16 not covered by the rule (Researcher 14, Work 2) |
| e0 served METRIC_RECORD values equal the export row | 130 | 0 | 1 (0.972023-1) | |
| sampled dblp Work: key in the 10K dblp file; title, year and author list match (with the homonym number removed, and exactly) | 50 each | 0 | 1 (0.928878-1) | |
| sampled DOI Work: DOI in the crossref or openalex 10K files | 50 | 0 | 1 (0.928878-1) | |
| sampled DOI Work: crossref and openalex sourceRecordIds are in those files | 0 | 0 | not measured | no sampled record qualified |

### Measured: known small graphs (fixture evidence)

From [`p16-spark-known-graphs-r1/measure_coverage.csv`](../experiments/p16-evaluation/derived/p16-spark-known-graphs-r1/measure_coverage.csv):
- 44 test cases in `sparkAnalytics`, 44 passed;
- by measure: degree 2, component 3, path 6, community 7, bridge 5, k-core 6, all passing;
- caveat carried from phase-06 review-report-02.md:75: one k-core duplicate-pair test does not discriminate.

### Interpretation

**What holds.**
- **Structure is clean.** Referential integrity, ID uniqueness, canonical pair order, the absence of self-pairs and
  coauthor-edge support pass on every record.
- **The evidence chain holds on the samples that were checked.** Every sampled case passed in these checks:
  - graph-run binding of the sampled export records;
  - served METRIC_RECORDs against export rows (130 of 130);
  - sampled dblp Works against the uploaded dblp file: key, title, year and authors, 50 of 50 each;
  - sampled DOI Works whose DOI appears in the uploaded Crossref or OpenAlex files (50 of 50).

  Whether Crossref and OpenAlex `sourceRecordIds` are present in those files was **not measured** (n = 0, no sampled
  record qualified).

**The failures are kept as found.**
- **bridgeScore disagrees in every window.**
  - About 19 % of rows in "1936-2026" and "2015-2026" differ, and about 11 % in "2003-2014".
  - In "1936-2026" and "2003-2014" every other metric matches exactly, including community sizes and the community
    count. So the disagreement is not explained by different communities.
  - The cause was not determined in Phase 16. Either the exported `bridgeScore` is not the cross-community degree
    as the checker defines it from the Spark policy block, or the checker's reading of that definition differs from
    Spark's. Per PLAN.md 3.2 this is a finding for spark-engineer.
- **"2015-2026" is internally inconsistent.**
  - Measured: 33 edges have an endpoint without a metric row; 14 degree rows, 49 coreness rows and 79 community-size
    rows differ; the cross-community edge count differs from the Spark report by 32.
  - Measured: componentSize differs for 19,219 of 23,639 rows, while the partition differs in exactly one component
    ID ("0"), with 1,134 recomputed components against 1,132 exported.
  - Hypothesis, not verified: exported component "0" is a union of components that the recomputation keeps apart.
    That would change componentSize for every member of that component.
  - The "1936-2026" window contains the same years (section 0.3) and matches exactly, so the defect is specific to
    the "2015-2026" window. The cause is not determined; owner spark-engineer.
- **Effect on answers.**
  - Some e0 answers cite exactly these metrics: q14 and q16 give a 2015-2026 component size of 19,225, and q20 gives
    bridge scores.
  - The answer audit (section 4) checks answers against the export, so its "AGREES" verdicts mean "served as
    exported", not "equal to the recomputed value".
- **Content hashes are absent.** `contentHash` was null in every sampled record (50 of 50 per dataset). CLAUDE.md
  asks for a content hash "where applicable". Whether it applies to these record types is for the owners to state.

---

## 3. Retrieval

Source: [`p16-answer-audit-r1-retrieval`](../experiments/p16-evaluation/derived/p16-answer-audit-r1-retrieval/summary.md)
(retrieval-tables-v1). It covers the 31 non-probe questions of e0 r1 (`e0-questions-v1`, `e0-labels-v1`) and the
**fused mode only**.

### Measured

From [`retrieval_overall.csv`](../experiments/p16-evaluation/derived/p16-answer-audit-r1-retrieval/retrieval_overall.csv) and [`retrieval_components.csv`](../experiments/p16-evaluation/derived/p16-answer-audit-r1-retrieval/retrieval_components.csv):

| metric | spec mapping | n | value | interval |
|---|---|---|---|---|
| planExact | | 31 | 1 | CP 0.887811-1 |
| planOperationsExact | | 31 | 1 | CP 0.887811-1 |
| identityCorrect | | 20 | 0.4 | CP 0.19119-0.639457 |
| topNExactOrder | ranking order | 7 | 0.714286 | CP 0.290421-0.963307 (descriptive) |
| graphSetRecall (graph list) | recall, as a set; **not Recall@K** | 26 | 0.457692 | bootstrap 0.273077-0.65 |
| graphSetPrecision (graph list) | precision, as a set | 14 | 0.640636 | bootstrap 0.420021-0.868393 |
| graphSetPrecisionRelative (to the pre-registered ceiling) | | 13 | 0.992823 | bootstrap 0.978469-1 |
| semanticP@5 / P@10 (semantic list) | Precision@K | 9 | 0.177778 / 0.1 | none (n < 10) |
| semanticRR (semantic list) | MRR | 9 | 0.666667 | none (n < 10) |
| semanticNdcg@10 (semantic list, grades 0-2, relative to retrieved judged items) | nDCG | 9 | 0.659167 | none (n < 10) |

**Exploratory, not pre-registered.** Split by identity outcome ([`retrieval_by_identity.csv`](../experiments/p16-evaluation/derived/p16-answer-audit-r1-retrieval/retrieval_by_identity.csv)):

| stratum | questions | graphSetRecall (defined n) | abstentionCorrect (n) |
|---|---|---|---|
| identity not resolved | 12 | 0 (12) | 0 (12) |
| identity resolved | 8 | 1 (6) | 0.875 (8) |
| no identity label | 11 | 0.7375 (8) | 0.545455 (11) |

**Fixture benchmark** (rag-engineer's fixtures and fake model; reported apart, never pooled). Source:
[`p16-rag-benchmark-r1/benchmark_lines.csv`](../experiments/p16-evaluation/derived/p16-rag-benchmark-r1/benchmark_lines.csv);
24 rag test cases, 24 passed.
- `benchmark-queries-v1`: 41 questions, 16 categories.
- Deterministic graph evidence recall 66/66 keys over 36 questions; plan operations exact 100.0 %.
- Semantic: expected documents in context 27/27 over 25 questions; MRR of the first expected document 0.715.

**Not measured.**
- Aggregate Recall@K.
- Semantic Recall@K: NOT-FEASIBLE, because there is no catalogue of all relevant vectors (decision-20) and the vectors
  are destroyed.
- Graph-only and vector-only end-to-end modes: decision-16.
- The OpenSearch comparison.

### Interpretation

- **Only fused retrieval exists.** The system always builds one bundle with two lists. The "graph list" and
  "semantic list" rows are components of one fused run, not modes. Whether the semantic list equals what a
  vector-only mode would retrieve is UNVERIFIED (PLAN.md 4.1).
- **Identity resolution dominates the losses.**
  - Identity was correct for 8 of 20 labelled questions.
  - Every question whose identity did not resolve has graph set recall 0. Resolved questions have 1 (n 6).
  - So most of the low aggregate graph set recall (0.458) is an identity failure, not a retrieval failure inside
    the graph store. This split is exploratory and was not pre-registered.
- **The semantic list is thin.** Its figures rest on 9 questions, and 17 measured questions retrieved no semantic
  item (PLAN.md 4.4). P@5 of 0.18 alongside an RR of 0.67 means the first relevant item is often near the top while
  most retrieved items are unjudged or irrelevant. These cells are descriptive only.
- **Fixture figures are not real-data quality.** They show that the pipeline behaves as designed on rag-engineer's
  fixtures. The fixtures are independent of Bedrock but not of the RAG design.

---

## 4. Answer quality

Sources:
- [`p16-answer-audit-r1`](../experiments/p16-evaluation/derived/p16-answer-audit-r1/summary.md): answer-audit-v4
  tool, rules `answer-audit-v3` (repair-07);
- the rag fixture benchmark;
- the ratings [`p16-answer-rating-r1`](../experiments/p16-evaluation/derived/p16-answer-rating-r1/summary.md).

The input is the 33 answers of e0 r1. Of these, 21 abstained and 12 answered (per_item.csv).

### Measured: automatic audit (real data)

From [`claim_support.csv`](../experiments/p16-evaluation/derived/p16-answer-audit-r1/claim_support.csv) and [`abstention_and_validity.csv`](../experiments/p16-evaluation/derived/p16-answer-audit-r1/abstention_and_validity.csv). Claim-level intervals treat claims as independent, which they are not (claims within one answer).

| measure | k / n | value | Wilson | CP |
|---|---|---|---|---|
| claim support, system verifier (VERIFIED / claims) | 55 / 61 | 0.901639 | 0.801554-0.954135 | 0.798104-0.96304 |
| PARTIALLY_SUPPORTED / claims | 1 / 61 | 0.016393 | 0.0029-0.087189 | 0.000415-0.087988 |
| contradiction rate, system (CONTRADICTED / claims) | 0 / 61 | 0 | 0-0.059244 | 0-0.058681 |
| contradiction rate, independent audit (DISAGREES / audited) | 0 / 53 | 0 | 0-0.067582 | 0-0.067235 |
| audit agreement (AGREES / audited) | 53 / 53 | 1 | 0.932418-1 | 0.932765-1 |
| served METRIC_RECORD equals the extract row | 59 / 59 | 1 | 0.938871-1 | 0.939391-1 |
| researcher IDs in answers that exist in the export | 57 / 57 | 1 | 0.936861-1 | 0.937333-1 |
| supporting-publication validity (PUBLICATION items read) | 2 / 2 | 1 | descriptive | 0.158114-1 |
| abstention precision (expected and abstained / abstained) | 2 / 20 | 0.1 | 0.027866-0.301034 | 0.012349-0.316983 |
| abstention recall (expected and abstained / expected) | 2 / 2 | 1 | descriptive | 0.158114-1 |
| abstention correct (expected == actual) | 13 / 31 | 0.419355 | 0.264155-0.592337 | 0.245476-0.609241 |
| pathCorrect (v13): an abstention-driven score, **not path validity** | 1 / 3 | 0.333333 | descriptive | 0.008404-0.905701 |
| mean claim support per answer | n 14 | 0.864286 | bootstrap 0.685714-1 | |

Notes on these rows:
- Audit verdicts: AGREES 53, NOT_AUDITABLE 2, NOT_AUDITED 6.
- System statuses: VERIFIED 55, UNSUPPORTED 5, PARTIALLY_SUPPORTED 1.
- Claim support by category is in claim_support.csv. For example, institutions are 0 of 3 and evidence-semantic
  3 of 5; every category cell is descriptive or near-descriptive.
- Retrieval-table definitions (section 3): claimSupport 0.853846 (n 13, bootstrap 0.684615-1); identifierPrecision
  0.935829 (n 17); identifierRecall 0.48 (n 25); numericAccuracy 1 (n 5, no interval).

**Coauthor-edge and graph-path validity on real data: n = 0.** No coauthor-edge or GRAPH_PATH item was served in
e0 r1, because every direct-collaboration, path and temporal question abstained. pathCorrect validated 0 path facts:
q14 scores True only because nothing was served for a no-path label
([`path_correct.csv`](../experiments/p16-evaluation/derived/p16-answer-audit-r1/path_correct.csv)).

**Abstention reasons**, primary code first, all 21 abstentions
([`abstention_reasons.csv`](../experiments/p16-evaluation/derived/p16-answer-audit-r1/abstention_reasons.csv)):

| group | count | questions |
|---|---|---|
| identity (IDENTITY_UNRESOLVED) | 13 | q08, q09, q10, q12, q13, q15, q17, q18, q21, q23, q24, q29, q31 (control) |
| synthesis failure | 4 | q04, q05 (OUTPUT_TRUNCATED); q25, q27 (OUTPUT_INVALID) |
| model abstained | 2 | q14 (control), q28 |
| not found | 1 | q32 (control; NO_RANKING, NO_EVIDENCE) |
| unsupported plan or window | 1 | q11 (probe; UNPARSED_RESEARCHER_NAME, the decision-21 defect) |

No issue code was left unmapped ("other": none).

**Fixture evidence (rag-engineer fixtures; not pooled with real data).** Source:
[`benchmark_lines.csv`](../experiments/p16-evaluation/derived/p16-rag-benchmark-r1/benchmark_lines.csv).
- `adversarial-synthesis-v1` runs one corruption kind per test, for example smuggled-number, swapped-measure,
  outside-name, wrong-window, misattributed-researcher and false-superlative.
- Every kind with adversarial claims reports rejection rate 100.0 %. For compact-rank-as-count, 31 of 34 claims were
  UNSUPPORTED and 3 CONFLICTING.
- Three kinds (unused-value-field, swapped-in-claim, misattributed-via-pair) were rejected by output validation and
  failed closed.
- Summary leaks: 0 for every kind.
- The fixture groundedness figure (VERIFIED 238 of 244) is **tautological** (phase-09 review-report.md finding 12).
  The fake model derives its claims from the evidence it is given, so it is not a groundedness rate.

### Measured: answer ratings (model-drafted, human-reviewed)

**Provenance.**
- The ratings in [`ratings/DC-2026-11-28.csv`](../experiments/p16-answer-rating/ratings/DC-2026-11-28.csv) were
  **drafted by a model (experiment-engineer, a Claude agent) and reviewed by the human**, who committed them in
  `034520e`.
- The committed file is byte-identical to the model draft, by equal sha256 `e121b222...cafd`. So the human accepted
  the draft with **zero changes**. The draft file itself was not kept.
- **This departs from the pre-registered plan and from two decisions:**
  - PLAN.md:165: "No LLM rates answers";
  - PLAN.md 5.4: "The human fills (never an agent)";
  - decision-03: "the human rates the 33 e0 r1 answers";
  - decision-07 item 4: "The ratings are the human's own judgements".
- **No phase-16 decision-08 record is committed.**
  - The manifest notes cite "decision-08" for the rating provenance, but no such file exists in the repository.
  - The model draft was the human architect's instruction in the session ("Do the rating for me and then I will
    double check"), and the human chose not to recover the decision-08 record.
  - That instruction is recorded second-hand by the orchestrator, in two places:
    [`docs/agent-runs/phase-16/review-report-10.md`](agent-runs/phase-16/review-report-10.md) ("Orchestrator
    disposition") and [`docs/agent-runs/phase-16/repair-08.md`](agent-runs/phase-16/repair-08.md).
  - It is not recorded as a decision record or in the human's own committed words. No phase-16 decision-08 record
    exists.
  - The committed provenance is the `notes` field of
    [`experiments/p16-answer-rating/manifest.json`](../experiments/p16-answer-rating/manifest.json), plus
    `docs/agent-runs/phase-16/agent-report-23.md` (orchestrator observation) and `agent-report-24.md`.
- **One rater, not blind.** The question text and the automatic e0 results were committed and visible (PLAN.md 5.5).
- **No re-rate** was done, so there is no consistency measure: [`consistency.csv`](../experiments/p16-evaluation/derived/p16-answer-rating-r1/consistency.csv)
  has a header only.
- **Label gap.** The generated derived `summary.md` is headed "Human answer ratings" and does not carry the
  "model-drafted, human-reviewed" label. This write-up carries it. The tool is frozen, and derived files are not
  edited by hand (agent-report-24, "Gap").

Values from [`ratings_summary.csv`](../experiments/p16-evaluation/derived/p16-answer-rating-r1/ratings_summary.csv), [`ratings_distribution.csv`](../experiments/p16-evaluation/derived/p16-answer-rating-r1/ratings_distribution.csv) and [`flags.csv`](../experiments/p16-evaluation/derived/p16-answer-rating-r1/flags.csv). Bootstrap over items, seed 20261127:

| dimension | group | n | median | mean | bootstrap 95 % |
|---|---|---|---|---|---|
| usefulness | all | 33 | 3 | 3.242424 | 2.909091-3.575758 |
| usefulness | answered | 12 | 4.5 | 4.083333 | 3.5-4.666667 |
| usefulness | abstained | 21 | 3 | 2.761905 | 2.52381-3 |
| clarity | all | 33 | 4 | 3.484848 | 3.212121-3.727273 |
| clarity | answered | 12 | 3.5 | 3.416667 | 2.916667-3.916667 |
| clarity | abstained | 21 | 4 | 3.52381 | 3.190476-3.809524 |

- Distribution, values 1-5: usefulness 0/7/17/3/6; clarity 0/4/11/16/2.
- abstentionAppropriate (abstained items, Y / (Y+N)): 3 of 21, 0.142857, CP 0.030489-0.363424. The three are q31,
  q32 and q21.
- factualConcern (all items): 6 of 33, 0.181818, CP 0.069788-0.354601. The six are q01, q11, q14, q20, q26 and q28.

**Ratings next to the automatic audit, never combined.** Sources:
[`per_item.csv`](../experiments/p16-evaluation/derived/p16-answer-rating-r1/per_item.csv),
[`claims.csv`](../experiments/p16-evaluation/derived/p16-answer-audit-r1/claims.csv) and the rating notes.

| question | rating flag | automatic audit | rating note (excerpt) |
|---|---|---|---|
| q01 | factualConcern Y | 9 claims, all VERIFIED, all AGREES | "asks for the top 10 but only 9 ORCIDs (ranks 1-9) are listed and no names" |
| q20 | factualConcern Y | 9 claims, all VERIFIED, all AGREES | "Ranks 4 and 6 are missing ... COMMUNITY_VIEW_PARTIAL repeats 8 times" |
| q26 | factualConcern Y | 9 claims, all VERIFIED, all AGREES | "Same list as R15 ... the topic filter ... is silently ignored" |
| q19 | factualConcern N | claim-2 UNSUPPORTED (NOT_AUDITED) | "Gives the asked size (16 researchers) directly" |
| q30 | factualConcern N | claim-1 PARTIALLY_SUPPORTED, claim-4 UNSUPPORTED | "metrics ... that are mutually consistent" |
| q14 | factualConcern Y; abstention N | abstained (MODEL_ABSTAINED) and served 3 VERIFIED claims | "the abstention contradicts the claims" |
| q28 | factualConcern Y | abstained (MODEL_ABSTAINED); 3 UNSUPPORTED claims | "naming Peter Boncz ... as a TUM researcher looks doubtful" |
| q11 | factualConcern Y | abstained (UNPARSED_RESEARCHER_NAME, probe) | "asks for a researcher ID although the question already gives one" |

### Interpretation

- **Claims that are shown are mostly verified, and numbers and IDs match the export.**
  - 90 % of claims are VERIFIED.
  - Every audited number and ID agrees with the export, and every served metric record equals its export row.
  - But "agrees with the export" is serving fidelity. For component size and bridgeScore, the export itself fails
    recomputation (section 2).
- **Abstention dominates, and it is mostly not the abstention the labels expect.**
  - 21 of 33 answers abstained.
  - Of the 20 non-probe abstentions, only 2 were expected (precision 0.1).
  - 13 abstentions are identity failures. 12 of them are non-control questions; PLAN.md F2 found, in a probe, that
    those 12 names are unique by name key in the export. The 13th, q31, is the not-found control.
  - 4 are synthesis failures.
- **The system's design goal and its outcome diverge.**
  - The design goal is to abstain when evidence is insufficient. Whether the abstained questions would otherwise
    have been answered wrongly was not measured.
  - Abstention was not clean. q14 and q28 abstained (MODEL_ABSTAINED) yet still served claims: q14 3 VERIFIED, q28 3
    UNSUPPORTED (claims.csv).
  - Because every edge and path question abstained, coauthor-edge and path validity cannot be measured on real data
    (n = 0).
- **Rating context, side by side and not independent.** The model-drafted ratings are shown next to the audit, not as
  corroboration:
  - abstained answers have mean usefulness 2.76, answered ones 4.08;
  - 3 of 21 abstentions are rated appropriate.

  The rating and automatic definitions and denominators differ, and the ratings come from a Claude model (see the
  spec-gate paragraph below and section 8). They do not independently confirm the automatic result.
- **The flags and the audit measure different things.**
  - Three answers that passed every automatic check (q01, q20, q26) carry a factual-concern flag, for completeness
    and relevance problems: missing ranks, an ignored topic filter.
  - The two answers that the audit found partly unsupported (q19, q30) carry none.
  - The audit checks numbers and IDs, not whether the answer addresses the question.
  - This is **not** evidence of independent human disagreement with the verifier. The ratings are a model draft that
    the human accepted unchanged.
- **Spec gate** ("evaluation data is not generated by the same prompt that produces the answer under evaluation without
  independent review"):
  - **For the gate.** The draft was written by a different agent (experiment-engineer), not by the answer prompt (the
    RAG synthesis prompt on Bedrock). The human reviewed it.
  - **Against the gate.**
    - The review accepted every cell unchanged, so it is a review, not an independent first pass.
    - Both the drafter and the answer model are Claude models: the answers were synthesised by Claude Haiku 4.5
      (`infra/config/scholarchain-config-course.yaml:260`).
    - The draft breaks the pre-registered "No LLM rates answers" (PLAN.md:165).
  - **Unverified.** The work order for the first write-up stated that the draft was made from the rating sheet
    without the key or the automatic results. That is consistent with the sheet's design: no question ID, no scores,
    and the key committed only after the ratings (`b21725a`, after `034520e`). But no committed file records what the
    drafting step read, so this is reported as stated, not verified.
  - **Judgement.** The gate is met in letter (different prompt, human review), but the review was weak (zero changes).
    The ratings should be read as model judgements with human sign-off.

---

## 5. Performance and elasticity

Source: [`p16-perf-tables-r1`](../experiments/p16-evaluation/derived/p16-perf-tables-r1/summary.md) (perf-tables-v3).
It re-derives Phase 15 raw results. There is one run of each experiment, so **no run-to-run variability exists**.

### Measured

**D-load** (closed loop, 8 requests per level). Source: [`dload_levels.csv`](../experiments/p16-evaluation/derived/p16-perf-tables-r1/dload_levels.csv);
errors from [`d-query-load` derived summary](../experiments/d-query-load/derived/d-query-load-p15-10k-07-r1/summary.md).
The p50 interval uses order statistics [X(2), X(n-1)], coverage 0.929687, and assumes i.i.d. requests. Every row is
descriptive.

| concurrency | n | errors | throughput (rps) | p50 ms (interval) | p95 = p99 = max ms |
|---|---|---|---|---|---|
| 1 | 8 | 0 | 0.153301 | 6394 (6255-6859) | 6978 |
| 2 | 8 | 0 | 0.306384 | 6369 (6291-6590) | 6700 |
| 4 | 8 | 0 | 0.552448 | 6750 (6551-7432) | 7589 |
| 8 | 8 | 0 | 1.028807 | 7290 (7136-7321) | 7776 |

**D-scaling** (1 client x 120 requests; 0 errors, per the [`d-query-scaling` derived summary](../experiments/d-query-scaling/derived/d-query-scaling-p15-10k-07-r1/summary.md)).
Source: [`dscale_latency.csv`](../experiments/p16-evaluation/derived/p16-perf-tables-r1/dscale_latency.csv).
- Segment bounds: T1 2026-11-26T19:07:00Z (desired 1 to 2); T2 19:09:00Z (running 1 to 2 at 19:08:00Z).
- Moving-block bootstrap: block 5, 2,000 resamples. It assumes stationarity within a segment.

| role | segment | n | p50 ms (95 %) | p95 ms (95 %) | label |
|---|---|---|---|---|---|
| primary | before | 63 | 5943 (5894-6056) | 6617 (6261-6758) | moving-block bootstrap |
| primary | transition | 19 | 5964 | 9906 | descriptive, no interval |
| primary | after | 38 | 5993 (5935-6057) | 6361 (6177-6666) | moving-block bootstrap |
| secondary | whole run, block bootstrap | 120 | 5978 (5909-6021) | 6488 (6350-6758) | assumption not satisfied: the run spans the scale-out |
| secondary | whole run, order statistics | 120 | 5978 (5919-6009) | 6488 (6361-9906) | assumes i.i.d., not satisfied; p99 6985, point value only |

**e0 query latency** (33 different questions, not a load sample). Source: [`e0_latency.csv`](../experiments/p16-evaluation/derived/p16-perf-tables-r1/e0_latency.csv).
- With the 3 negative-latency rows dropped, as derive v13 did: p50 4473 ms (n 30).
- With them restored below every kept latency: p50 3621 ms (n 33).
- p95 is 19432 ms in both cases. The dropped rows are q17 (-422 ms), q18 (-178 ms) and q31 (-125 ms). The raw rows
  are unchanged.

**Bedrock synthesis latency** (CloudWatch AWS/Bedrock per model ID, account-wide in the metric window, so other
callers count too). Sources: the `bedrockSynthesis` blocks of the
[D-load summary](../experiments/d-query-load/derived/d-query-load-p15-10k-07-r1/summary.md) (lines 93-94) and the
[D-scaling summary](../experiments/d-query-scaling/derived/d-query-scaling-p15-10k-07-r1/summary.md) (lines 94-95):
- D-load: latencyAverageMaxMs 5685.67; latencyP95MaxMs 5771.33.
- D-scaling: latencyAverageMaxMs 5794.2; latencyP95MaxMs 6593.27.
- Neptune per-query latency and vector-query latency were not measured (both summaries, `notMeasured`).

**Scaling delay**, as intervals at the metric resolution. Source: [`scaling_delays.csv`](../experiments/p16-evaluation/derived/p16-perf-tables-r1/scaling_delays.csv).

| system | trigger (period) | response (period) | resolution | delay |
|---|---|---|---|---|
| ECS query-api (D-scaling) | per-target requests above target (19:01:00Z) | DesiredTaskCount increase (19:07:00Z) | 60 s | 300-420 s |
| ECS query-api (D-scaling) | same | RunningTaskCount increase (19:08:00Z) | 60 s | 360-480 s |
| ECS query-api (D-scaling) | load end (19:12:50Z) | DesiredTaskCount decrease (19:31:00Z) | 60 s | 1029.531-1149.531 s |
| EMR (A) | ContainerPending > 0 (04:34:00Z) | TotalNodesRunning increase, 1 to 3 (04:39:00Z) | 300 s | 0-600 s, **left-censored** |
| EMR (A) | same | TotalNodesRequested increase, 1 to 3 (04:59:00Z) | 300 s | 1200-1800 s, **different episode** |

**EMR limitations** (perf summary.md):
- **Left-censored trigger.** The EMR trigger (ContainerPending 85 at 04:34:00Z) is the first ContainerPending sample
  of the export window, which starts at 04:24:20Z. The true trigger may precede the first sample, and the true delays
  may then be longer than the interval bounds.
- **Different episodes.** TotalNodesRequested was already 3 at the first sample, so the two EMR rows come from
  different scaling episodes. The selection rule was not changed after seeing the data (repair-05 item 3).

**Recovery** (experiment F, one episode). Source: [`recovery.csv`](../experiments/p16-evaluation/derived/p16-perf-tables-r1/recovery.csv);
DLQ figures from the [F derived summary](../experiments/f-failure-recovery/derived/f-p15-10k-07-r1/summary.md).
- query-worker degraded at 17:46:48Z and recovered at 17:47:17Z: 29 s, upper bound 58 s at the sample resolution.
- The query-job dead-letter queue recorded 1 message sent, received and deleted.

**Cost estimates** (estimates, not bills; list prices UNVERIFIED). Source: [`cost_per_query.csv`](../experiments/p16-evaluation/derived/p16-perf-tables-r1/cost_per_query.csv);
EMR from [A `cost_estimate.json`](../experiments/a-pipeline-baseline/derived/a-p15-10k-07-r1/cost_estimate.json).

| run | Bedrock USD | answered requests | Bedrock USD per answered | query-api task-hours | Fargate USD |
|---|---|---|---|---|---|
| d-query-load | 0.377952 | 32 | 0.011811 | 0.166667 | 0.004114 |
| d-query-scaling | 1.41732 | 120 | 0.011811 | 1.033333 | 0.025508 |
| e0-fused-retrieval | 0.374152 | 12 | 0.031179 | 0.283333 | 0.006994 |

The EMR estimate for A is USD 0.5709. It covers EMR only, not Neptune, ECS or Voyage (decision-18 item 4).

**Pipeline and embedding throughput.**
- **A** ([summary](../experiments/a-pipeline-baseline/derived/a-p15-10k-07-r1/summary.md)):
  - duration 4875.021 s;
  - **INCOMPLETE COLLECTION**: 5 job-history reads hold no job-level event;
  - MapReduce totals from the job-history file names: 5 jobs, 97 maps, 27 reduces;
  - Spark totals from the raw run report (decision-02; [`spark_totals.csv`](../experiments/p16-evaluation/derived/p16-perf-tables-r1/spark_totals.csv)):
    tasks 16,780, stages 1,702, jobs 731, shuffle read 1,854,361,823 bytes, shuffle write 1,725,921,831 bytes,
    executor run time 1,679,601 ms;
  - MapReduce shuffle bytes were not collected.
- **C r2** ([summary](../experiments/c-embedding-backlog/derived/c-p15-10k-05-r2/summary.md)):
  - throughput 5.0323 messages per active second;
  - drain 2,100 s (CloudWatch) or 3,236.936 s (history);
  - 0 dead letters visible.
- **C r1** FAILED ("list-instance-groups failed", `experiments/c-embedding-backlog/raw/c-p15-10k-05-r1/run-record.json`).
  It is kept.

### Interpretation

- **Throughput scales with clients; latency does not stay flat.** Over 1 to 8 clients, throughput rose roughly
  linearly (0.15 to 1.03 rps) while p50 rose from about 6.4 s to 7.3 s. With n = 8 per level this is descriptive.
- **Most of the latency is probably model synthesis.**
  - Bedrock's account-level InvocationLatency, the maximum per-period average, was about 5.7 s in D-load and 5.8 s
    in D-scaling, against client p50s of about 6.0-7.3 s. Neptune and vector-query latency were not measured, so the
    remainder cannot be broken down.
  - Scale-out did not change client latency measurably: the before and after p50 intervals overlap.
- **The tail sits in the transition.** The 9.9 s maximum falls in the 19-request transition segment.
- **ECS reacts in minutes.** Desired count followed the trigger by 5-7 minutes and running count by 6-8 minutes.
  Scale-in followed load end by about 17-19 minutes.
- **The EMR delays cannot support a claim.** They are left-censored and paired across episodes, so they do not
  support a scale-out delay claim.
- **Of the two query-side costs estimated, Bedrock dominates.**
  - The Bedrock estimate is larger than the query-api Fargate estimate in every run.
  - No other query-side cost was estimated: Neptune, DynamoDB, S3 Vectors, Voyage, the ALB and the other services.
    So this is not a statement about total cost per query.
  - e0's per-answered figure (USD 0.031) is higher than the load tests' (USD 0.012) partly because the run's whole
  Bedrock estimate is divided by only 12 answered requests. e0's 33 questions also differ from D's single ranking
  question, so the figures are not directly comparable.

---

## 6. Agentic software factory

Source: [`p16-factory-evidence-r1`](../experiments/p16-evaluation/derived/p16-factory-evidence-r1/summary.md)
(factory-metrics-v5). The counts are deterministic parses of committed text, taken at the run's commit `2ef2b6f`. At
that commit the phase-16 evidence held 6 review reports; more were added later and are not in these tables.
Model classifications under decision-10 are in
[`experiments/p16-factory-evidence/classifications/`](../experiments/p16-factory-evidence/classifications/README.md).

### Measured

**Evidence parsed:**
- 761 evidence files, 300 agent reports, 107 review reports, 27 deployment records, 127 commits.
- Parse warnings: 5 reports with no OWNER line, 4 with no STATUS line, and 1 approval file classified by its key
  line. All are listed in [`manual_reading.csv`](../experiments/p16-evaluation/derived/p16-factory-evidence-r1/manual_reading.csv).

**Agent reports by STATUS** ([`reports_by_agent.csv`](../experiments/p16-evaluation/derived/p16-factory-evidence-r1/reports_by_agent.csv); reliability high):
- COMPLETE 238, BLOCKED-ON 46, FAILED 12, no STATUS 4; total 300.
- FAILED by owner: deploy-engineer 8, build-engineer 2, experiment-engineer 1, infra-engineer 1.

**First-pass acceptance (proxy).** This is the report-level COMPLETE share per owner, not item-level first-pass
acceptance. Reliability is low for phases 01-13 and medium for phases 14-16. Source:
[`first_pass_proxy.csv`](../experiments/p16-evaluation/derived/p16-factory-evidence-r1/first_pass_proxy.csv).

| owner | reports | COMPLETE share | Wilson | CP |
|---|---|---|---|---|
| infra-engineer | 68 | 0.882353 | 0.784651-0.939165 | 0.781283-0.947816 |
| experiment-engineer | 46 | 0.891304 | 0.769622-0.952669 | 0.764303-0.963752 |
| storage-engineer | 32 | 0.84375 | 0.682459-0.931356 | 0.672121-0.947249 |
| rag-engineer | 23 | 0.913043 | 0.73204-0.97582 | 0.719621-0.98929 |
| deploy-engineer | 22 | 0.590909 | 0.387348-0.767442 | 0.363547-0.792907 |
| domain-engineer | 20 | 0.35 | 0.181192-0.567146 | 0.153909-0.592189 |
| dataset-engineer | 15 | 0.866667 | 0.62118-0.962639 | 0.595397-0.983424 |
| build-engineer | 14 | 0.785714 | 0.524108-0.924286 | 0.492024-0.953421 |
| service-engineer | 12 | 0.833333 | 0.551969-0.953035 | 0.515862-0.979137 |
| entity-resolution-engineer | 11 | 1 | 0.741167-1 | 0.715086-1 |
| hadoop-engineer | 11 | 0.363636 | 0.151665-0.646199 | 0.109263-0.692095 |
| factory-engineer | 10 | 1 | 0.722467-1 | 0.691503-1 |
| spark-engineer (descriptive) | 7 | 0.857143 | - | 0.421277-0.99639 |
| incident-responder (descriptive) | 3 | 1 | - | 0.292402-1 |
| test-engineer (descriptive) | 1 | 1 | - | 0.025-1 |
| (no OWNER line) | 5 | 0 | - | 0-0.521824 |

**BLOCKED-ON events** ([`blocked_on.csv`](../experiments/p16-evaluation/derived/p16-factory-evidence-r1/blocked_on.csv)):
- 46 reports. This is high-reliability as a count of reports and a lower bound on dependencies.
- By phase: 04 6, 07 4, 08 4, 09 3, 10 5, 11 3, 12 4, 13 2, 14 1, 15 12, 16 2; phases 01-03, 05 and 06: 0.

**Review verdicts** ([`review_verdicts.csv`](../experiments/p16-evaluation/derived/p16-factory-evidence-r1/review_verdicts.csv); high):
- 107 reviews: APPROVE 79, REQUEST_CHANGES 28.
- Phase 11 had the most REQUEST_CHANGES (6 of 7).

**Reviewer findings by severity** ([`findings_by_severity.csv`](../experiments/p16-evaluation/derived/p16-factory-evidence-r1/findings_by_severity.csv)):
- Parsed totals: critical 11, major 40, minor 215, nit 11.
- **This table is a lower bound that systematically undercounts, most of all for major findings.** The seeded
  severity spot-check (`docs/agent-runs/phase-16/review-report-09.md`, decision-10) found:
  - parser and hand count agree on **4 of 11** sampled reviews (CP about 0.11-0.69, by hand);
  - the parser recovered **11 of 37** findings, and **0 of 8** major findings;
  - every disagreement is a missed finding; there were no false counts.
- The column `reviews_without_parsed_findings` (50 in total) counts reviews whose findings the parser did not
  recognise. It is **not** a count of reviews without findings. In the sample, 8 rows parsed as empty, and only 1 of
  them truly had no findings.
- The human chose "Relabel only" over a parser fix (review-report-09, disposition). The tool's own "medium"
  reliability label is not used here.

**Repair iterations** ([`repairs_per_phase.csv`](../experiments/p16-evaluation/derived/p16-factory-evidence-r1/repairs_per_phase.csv)):
- 98 repair files, 28 REQUEST_CHANGES verdicts, 93 work-order files.
- Phase 15 routed most repairs as work orders (84 work orders, 5 repair files), so repair files undercount there.
- Peak repair files: phase 11 with 26, phase 10 with 14.

**Manual interventions** ([`manual_interventions.csv`](../experiments/p16-evaluation/derived/p16-factory-evidence-r1/manual_interventions.csv); self-reported):
- 27 plan approvals, 15 pipeline approvals, 15 experiment approvals and 1 Neptune load-only approval at the run commit;
- 15 human-gate files; 28 decision records; 0 cleanup approval files.
- The approval file `docs/agent-runs/phase-15/plan-aproval-2.md` is misspelt and is kept as committed.
  factory-metrics accepts the spelling (PLAN.md "Repair 03 changes", change 8).

**Commits outside the phase cadence (D8): model-classified (decision-10), not read by the human.** Source:
[`commit-classification-v1.csv`](../experiments/p16-factory-evidence/classifications/commit-classification-v1.csv); 41 rows.

| model classification | count | commits |
|---|---|---|
| human-approval-record | 34 | the plan, pipeline, experiment and Neptune load-only approvals |
| phase-commit-misnamed | 2 | `7653bae` (leading space), `26e878b` (aws-api to aws-mcp ratification) |
| human-data-action | 2 | `4d04d13` (gold labels), `492068c` (cleanup logs) |
| housekeeping | 1 | `1c35480` (typo in the phase-03 gate record) |
| other | 2 | `f920af1` (Scala 2.13 and Spark 4.1.1 upgrade), `1a162db` (initial commit) |
| human-manual-change | 0 | |

- **f920af1's authorship is unresolved.** The records conflict: phase-06/prompt.md:98 calls it "a build-engineer
  change"; phase-11/review-report.md:108 says the human made it directly; phase-11/gate-summary.md records the human
  decision "Disclose only". See `docs/agent-runs/phase-16/agent-report-25.md`.
- Two approval commits, `8ecbb5d` and `6b77e8d`, match the cadence rule and are not among the 41 (review-report-07,
  finding 1).

**Ownership violations and hooks that prevented unsafe actions.**
- **Candidate lines.** Source: [`hook_block_candidates.csv`](../experiments/p16-evaluation/derived/p16-factory-evidence-r1/hook_block_candidates.csv).
  - Its phrase lists were **pre-registered in factory-metrics-v3** (PLAN.md section 15, "Repair 04 changes"). The
    CSV's `reading` label names factory-metrics-v5, because that label carries the tool version.
    - The phrase lists did not change after v3.
    - v4 (repair-06) changed the commit-cadence rule and added the Wilson and descriptive columns to
      first_pass_proxy.csv.
    - v5 (repair-07) changed wording only (review-report-08, finding 2).
    - In both v4 and v5, hook_block_candidates.csv changed only in its version token (repair-06, repair-07).
  - Summed over phases: 160 hook-block candidate lines and 171 failing-`sbt check` candidate lines. 160 + 171 = 331,
    but [`disclosure_candidates.csv`](../experiments/p16-evaluation/derived/p16-factory-evidence-r1/disclosure_candidates.csv)
    has 329 rows. The difference is 2 rows that carry both classes (`hook-block;sbt-check-failure`). By class: 158
    hook-block only, 169 sbt-check-failure only, 2 both.
  - By hook named: guard-dangerous 40, guard-ownership 0, Stop hook 1, none specifically 119.
  - Guard mention lines (mentions, not events): 95, of which 4 name guard-ownership.
- **Model classification (decision-10), not read by the human.** Source:
  [`disclosure-classification-v1.csv`](../experiments/p16-factory-evidence/classifications/disclosure-classification-v1.csv).
  - 146 candidate lines were classified Y as guard-dangerous blocks, and 72 as failed `sbt check` runs.
  - 111 were classified N; 61 of those are same-event duplicates (agent-report-25).
  - 0 lines were classified as guard-ownership, Stop-hook or other blocks.
  - These Y counts are model-classified candidate lines. They are **not** a lower or an upper bound on blocks or
    failures: hooks keep no log, one line can report several events, and disclosures worded without the phrase lists
    are missed.
  - **0 guard-ownership blocks among the candidates does not mean that 0 occurred.**

### Interpretation

- **The review gate fired.** 28 of 107 reviews asked for changes, and phase 11 needed the most repair iterations
  (26 repair files; 6 of 7 reviews REQUEST_CHANGES).
- **Where dependencies stall.** The BLOCKED-ON pattern concentrates on domain-engineer (13 of 20 reports BLOCKED-ON)
  and hadoop-engineer (7 of 11). Both own upstream modules (core, and the first pipeline stage). That fits a pattern
  of downstream needs routing back to them, but this reading was not checked report by report.
- **Failed reports.** deploy-engineer has the most FAILED reports (8). The deployment and pipeline records show 7
  failed deployments and 13 failed pipeline runs (section 7). The mapping between reports and runs was not checked.
- **No evidence either way on guard-ownership.** No guard-ownership refusal was found among the model-classified
  candidate lines. That
  neither shows that ownership violations were attempted nor that none were. The deterministic guard-dangerous floor
  appears often in the candidates.
- **The floor has a false-positive cost.** decision-04 names guard over-blocks of read-only commands as evidence. This
  write-up hit six refusals of read-only commands itself (Appendix A.3).
- **What the severity table supports.** The undercount means only that reviewers raised at least that many findings
  of each severity. The major count in particular is not a usable measure of review intensity.

---

## 7. Reproducibility

### Measured

**Clean-checkout build** ([`p16-clean-build-r1`](../experiments/p16-evaluation/derived/p16-clean-build-r1/summary.md); [`clean_build.csv`](../experiments/p16-evaluation/derived/p16-clean-build-r1/clean_build.csv)):
- Method: `git clone --no-hardlinks` of the local repository, checked out at `1fe6f30` (the Phase 15 human-gate
  commit), then `sbt -batch check` in the clone.
- Result: exit 0 in 1194.2 s; markTestRun seen.
- Tests: summed over the 11 totals lines, **2726 passed, 5 ignored, 0 failed**.
- One attempt under this run ID. It used the same workstation and the shared coursier and sbt caches.

**Replay of the bounded pipeline: NOT PERFORMED** (decision-07 item 2). There is no Phase 16 evidence for this item.

**Deployment from an approved plan** ([`p16-deploy-records-r1`](../experiments/p16-evaluation/derived/p16-deploy-records-r1/summary.md); [`deployment_summary.csv`](../experiments/p16-evaluation/derived/p16-deploy-records-r1/deployment_summary.csv)):
- **27 deployment records, 27/27 bound to an approved plan** (CP 0.872297-1). "Bound" means the approval record is
  committed, the plan sha256 matches, the git SHA matches, is a commit, and HEAD descends from it.
- Smoke-test file present in 25/27. The two without one are the APPLY_FAILED deployments.
- Results: **20 SUCCEEDED; 7 failure outcomes kept**:
  - 2 APPLY_FAILED;
  - 2 VERIFICATION_FAILED_NO_ROLLBACK_TARGET;
  - 2 ROLLBACK_FAILED;
  - 1 ROLLED_BACK.
- A live re-deployment was not performed (offline scope).

**Pipeline runs in the cloud** (Phase 14 and 15 records, not a Phase 16 run). Source: the `status` field of each
`run-manifest.json` under [`reports/deployments/pipeline-runs/`](../reports/deployments/pipeline-runs/).
- 16 run directories: 3 SUCCEEDED (p14-sample-08, p15-10k-06-diag-01, p15-10k-07) and 13 FAILED.
- p14-sample-01 has no `run-manifest.json`. Its `run-report.md` records "FAILED before start".

**Regeneration of reported tables** ([`p16-repro-regen-r1`](../experiments/p16-evaluation/derived/p16-repro-regen-r1/summary.md)):
- **7 of 7** committed Phase 15 derived directories were regenerated IDENTICALLY by their own recorded generators
  (derive v10 to v13). File counts: 9/9, 12/12, 23/23, 21/21, 15/15, 21/21, 11/11; 112 files in all.
  - 105 files are byte-equal.
  - The 7 `derived-manifest.json` files were compared as JSON with `generator.path` normalised, because the generator
    ran from a scratch copy ([`regen_files.csv`](../experiments/p16-evaluation/derived/p16-repro-regen-r1/regen_files.csv)).
- **Plots.** The 105 byte-equal files include 19 SVG plots: C r1 and r2, A, D-load, D-scaling, F and e0. Phase 16
  itself produced no plots: its derived directories hold only CSV, Markdown and JSON files. So the spec's
  "regenerate ... plots" sub-item applies only to these Phase 15 plots.
- **Phase 16 tables.** Three Phase 16 derivations (ratings, perf, graph) were replayed for this write-up into scratch
  directories (Appendix A.2), and each was byte-identical to the committed tables. agent-report-24 also records a
  second, byte-identical derivation of the rating tables. The other nine Phase 16 derived directories (eight runs) were
  not re-derived independently of their original derivation: er-gold, repro-regen, spark-known-graphs,
  rag-benchmark, answer-audit, answer-audit-r1-retrieval, factory-evidence, clean-build and deploy-records.

### Interpretation

- **The build is reproducible on this workstation.** The Phase 15 commit builds and passes every test from a fresh
  clone. It is not shown for an independent machine or a cold dependency cache.
- **Regeneration is shown for what was replayed:**
  - the 7 Phase 15 derived directories, including their 19 plots;
  - the 3 Phase 16 replays (ratings, perf, graph);
  - the second ratings derivation (agent-report-24).

  The remaining Phase 16 derived sets have recorded commands and pinned generators (Appendix A.1), but no
  independent replay in this phase.
- **Deployments are traceable to approved plans.** Every deployment record is bound to an approved plan. A quarter of
  deployments (7 of 27) and most pipeline runs (13 of 16) failed. Those failures are part of the record.
- **The local end-to-end replay is missing.** The bounded pipeline replay, the one end-to-end reproducibility check
  that needs no cloud, was not run. It is the main reproducibility gap.

---

## 8. Threats to validity

**Single runs and small n.**
- Every experiment ran once. There is no run-to-run variability for retrieval, answers, latency, scaling or recovery
  (PLAN.md 6.3, 4.4).
- Many answer-quality cells have n of 2-14.

**ER sample.**
- One labeler and no second annotator.
- A non-proportional stratified sample: weighted and unweighted figures are both given.
- 199 of 225 labels are MATCH, so precision is weakly identified.
- The gold corpus is the small sample corpus, not the 10K input.
- Recall is conditional on blocking (PLAN.md 2.5).

**Graph checks.**
- They validate internal consistency and the serving chain, not real-world truth.
- Bridges are checked given the exported communities.
- Two inputs exist only on the human's disk (D3).

**Retrieval labels.**
- Deterministic rules over the same Spark run that the services serve.
- The final label bytes (`560b11c4...`) were verified by the orchestrator only, after review-reports 40 and 41
  (PLAN.md 4.1).
- Only 10,250 of about 78K semantic units were embedded.

**Answer audit.** It covers numbers and identifiers, not prose. The verifier statuses are the system's own judgement.

**Ratings.**
- Model-drafted (experiment-engineer, a Claude agent), human-reviewed, accepted with zero changes. This departs from
  PLAN.md:165 ("No LLM rates answers"), decision-03 and decision-07 item 4, and no decision-08 record is committed
  (section 4).
- **Possible same-family bias, untested.** The drafter is a Claude model, and the rated answers were synthesised by
  Claude Haiku 4.5 (`infra/config/scholarchain-config-course.yaml:260`). A model may judge output from its own family
  more favourably, or flag different things. Phase 16 did not test this.
- One rater, not blind, and no re-rate.
- The drafting inputs are not recorded in a committed file (section 4).

**Factory evidence.**
- The evidence format changed over 16 phases.
- Hook blocks are under-recorded.
- Disclosures are self-reported.
- The orchestrator assembled the evidence, so selection by the orchestrator is possible.
- The severity parser undercounts (review-report-09).
- The disclosure and commit classifications are one model's reading, not the human's, and re-reading may give
  different results (classifications README).

**Post-run tool changes.**
- Repairs 05-07 changed derive scripts after the runs. Their records state that each change restores a pre-registered
  rule or fixes a label or column:
  - the timestamp offset (repair-05);
  - the cadence and interval columns (repair-06);
  - labels and columns (repair-07).
- The raw files did not change, and review-reports 06-08 approved the diffs.
- The severity parser defect found by review-report-09 was not fixed. Review-report-09's disposition records two
  reasons: the human chose "Relabel only" over a tool change, and changing the parser after the check would risk
  fitting the rule to the sample, which the disposition calls "one reason" for not doing it.

**Data window labels.** "2003-2014" covers 5 years of data (section 0.3).

**Environment.**
- The clean build ran on the same workstation, with shared caches.
- A `QueryWorkerSuite` test failed one of two full `sbt check` runs in PLAN.md step 1. The suite passed 48 of 48 when
  run alone. PLAN.md F7 calls it "likely a timing-dependent flake under full-suite load"; the cause is UNVERIFIED.
- Cost figures are estimates at UNVERIFIED list prices.

---

## 9. Missing data

| Item | Status | Reason or record |
|---|---|---|
| Bounded pipeline replay (`scripts/run-bounded-pipeline.sh --local`) | not performed | decision-07 item 2 |
| Graph-only and vector-only retrieval | not available offline | decision-16; needs G9 and a redeploy (PLAN.md 4.3) |
| OpenSearch comparison | not done | never deployed (PLAN.md 4.3) |
| Aggregate Recall@K; semantic Recall@K | not measured; NOT-FEASIBLE | decision-20; vectors destroyed |
| Real-data coauthor-edge and graph-path answer validity | n = 0 | every such question abstained (section 4) |
| Run-to-run variability | none | one run per experiment; redeploy needed |
| 10K per-path ER counts | not available | the ER run report was in S3 and is destroyed |
| LLM ER path | n = 0 | no LLM adjudicator exists |
| 5 AMBIGUOUS ER items; 127 unlabelled eligible items | excluded; unlabelled | D2 |
| Rating consistency (24 h re-rate) | not performed | manifest notes; consistency.csv header only |
| Human reading of the disclosure candidates and the commit list | replaced by model classification | decision-10 |
| Session-transcript hook-block count | not done | D5 |
| crossref/openalex sourceRecordIds raw-source check | n = 0 | no sampled record qualified (provenance_audit.csv) |
| MapReduce shuffle bytes; MapReduce job-level events | not collected | decision-18; A summary "INCOMPLETE COLLECTION" |
| Neptune per-query and vector-query latency | not measured | no CloudWatch metric (D-load and D-scaling summaries) |
| Experiment B and the 50K run | not performed | decision-22 |
| Live re-deployment from an approved plan | not performed | offline scope |
| Content hash on sampled records | null in 50 of 50 per dataset | provenance_audit.csv |

---

## 10. Negative results (kept)

- **C r1 FAILED** ("list-instance-groups failed"). It is kept; C r2 is a second collection of the same source run.
- **Failed cloud runs and deployments.**
  - Pipeline runs: 13 of 16 FAILED (Phase 14: 7 of 8; Phase 15: 6 of 8).
  - Deployments: 7 of 27 ended APPLY_FAILED, VERIFICATION_FAILED_NO_ROLLBACK_TARGET, ROLLBACK_FAILED or ROLLED_BACK.
- **Abstentions.**
  - 21 of 33 e0 answers abstained, 13 of them on identity.
  - Abstention precision was 2 of 20 and abstention correctness 13 of 31.
  - Only 3 of 21 abstentions were rated appropriate (model-drafted ratings).
  - 4 abstentions were synthesis failures (OUTPUT_TRUNCATED, OUTPUT_INVALID).
- **Graph failures.**
  - bridgeScore disagrees with the recomputation in every window (agreement 0.810139, 0.894106 and 0.806422).
  - The "2015-2026" window has componentSize (19,219 of 23,639), partition, closure, degree, coreness,
    community-size and cross-community-edge disagreements.
- **ER misses on hard pairs.** 0 of 4 non-obvious true matches accepted; PROBABILISTIC recall 0.25.
- **Low graph set recall** (0.458) and **identity correctness** (8 of 20).
- **decision-16:** experiment E (retrieval modes) is not built. Only fused retrieval exists.
- **decision-18:**
  - A ran at default capacity (managed scaling 1-3, reached 3), not at the minimum;
  - the cost estimate is EMR only;
  - MapReduce shuffle was not collected;
  - Spark totals are reported per decision-02.
- **decision-21:** the planner ID-after-cue defect. Probe q11 abstained as predicted (UNPARSED_RESEARCHER_NAME). The
  proposed fix was not applied.
- **decision-22:** no experiment B and no 50K run. A's projection is the stated limiting factor: ER heap 26.74 GiB
  linear against the 12 GiB burst heap; export 5,325,410 records against a 2,500,000 limit.
- **EMR scaling delays** are left-censored and cross-episode; no EMR delay claim is made.
- **e0 latency.** 3 negative-latency rows bias the derive v13 p50 upward (4473 ms against 3621 ms).
- **Factory severity parser.** It misses most findings in the spot-check (11 of 37; 0 of 8 major). It was relabelled,
  not fixed.

---

## Appendix A. Reproducibility commands

### A.1 Derive commands as recorded

Each command reads one immutable raw directory. Without `--out`, it writes the committed derived directory under
`experiments/p16-evaluation/derived/`. The commands are copied from the `notes` field of each
`experiments/<experiment>/manifest.json` (`<run_id>` as in section 0.1):

```text
python3 -I experiments/tools/regen_check.py experiments/p16-repro-regen/raw/<run_id>
python3 -I experiments/tools/er_gold_derive.py experiments/p16-er-gold/raw/<run_id>
python3 -I experiments/tools/graph_checks.py derive experiments/p16-graph-integrity/raw/<run_id>
python3 -I experiments/tools/owner_test_tables.py experiments/p16-spark-known-graphs/raw/<run_id>
python3 -I experiments/tools/owner_test_tables.py experiments/p16-rag-benchmark/raw/<run_id>
python3 -I experiments/tools/answer_audit.py experiments/p16-answer-audit/raw/<run_id>
python3 -I experiments/tools/retrieval_tables.py experiments/p16-answer-audit/raw/<run_id>
    (the p16-answer-audit manifest notes record "python3 -I experiments/tools/retrieval_tables.py (same raw dir)")
python3 -I experiments/tools/perf_tables.py experiments/p16-perf-tables/raw/<run_id>
python3 -I experiments/tools/factory_metrics.py derive experiments/p16-factory-evidence/raw/<run_id>
python3 -I experiments/tools/regen_check.py experiments/p16-clean-build/raw/<run_id>
python3 -I experiments/tools/deploy_records.py derive experiments/p16-deploy-records/raw/<run_id>
python3 -I experiments/tools/ratings_derive.py experiments/p16-answer-rating/raw/<run_id>
```

The collector command, which the human runs (decision-05; agent-report-23 gives a concrete instance):

```text
python3 -I experiments/tools/offline_run.py --manifest <manifest> --approval-record docs/agent-runs/phase-16/experiment-approval-<run_id>.md --work-dir <scratch outside the repository>
```

### A.2 Commands replayed for this write-up

Each was run from the repository root on 2026-11-28 with `--out` pointing at the session scratchpad, then compared
with the committed directory using `diff -r`:

| Command | Exit | Output | `diff -r` with committed |
|---|---|---|---|
| `python3 -I experiments/tools/ratings_derive.py experiments/p16-answer-rating/raw/p16-answer-rating-r1 --out <scratch>/replay-ratings` | 0 | `DERIVED <scratch>/replay-ratings` | identical (exit 0), including derived-manifest.json |
| `python3 -I experiments/tools/perf_tables.py experiments/p16-perf-tables/raw/p16-perf-tables-r1 --out <scratch>/replay-perf` | 0 | `DERIVED <scratch>/replay-perf` | identical (exit 0) |
| `python3 -I experiments/tools/graph_checks.py derive experiments/p16-graph-integrity/raw/p16-graph-integrity-r1 --out <scratch>/replay-graph` | 0 | `DERIVED <scratch>/replay-graph` | identical (exit 0) |

The graph derive took about 13 minutes of CPU time. The exact Clopper-Pearson computation in
`experiments/tools/p16common.py` sums the binomial CDF term by term inside a 200-step bisection, so checks with
n near 500,000 are slow. Expect this when replaying.

Not replayed here: the collectors (they need a committed approval record and the human, per decision-05), the
clean-clone `sbt check` (about 20 minutes), and the Phase 15 regeneration (already a committed Phase 16 run).

### A.3 Replay notes

- The derive tools refuse an output directory inside the repository other than
  `experiments/p16-evaluation/derived/` (PLAN.md "Repair 03 changes", change 6). Use a directory outside the
  repository for `--out`.
- Shell commands that inspect raw directories with inline code, or that name `docs/agent-runs/**`, can be refused by
  the guard. Read raw files with a file viewer, or use the derive tools. Six refusals met during this write-up and its repair are
  quoted in the documentation-engineer report for Phase 16. None was retried.

---

## Appendix B. Plot index (added in Phase 17)

Phase 16 produced no plots (section 7). The plots below are the 19 SVG files of the Phase 15 derived directories that
section 7 counts among the 105 byte-equal regenerated files. Each was written by `experiments/tools/derive.py` from its
run's raw results only. This appendix only links them; no plot was made or changed for it.

| Experiment, run | Plots |
|---|---|
| A, `a-p15-10k-07-r1` | [capacity](../experiments/a-pipeline-baseline/derived/a-p15-10k-07-r1/capacity.svg), [neptune](../experiments/a-pipeline-baseline/derived/a-p15-10k-07-r1/neptune.svg) |
| C, `c-p15-10k-05-r1` (FAILED run) | [queue](../experiments/c-embedding-backlog/derived/c-p15-10k-05-r1/queue.svg) |
| C, `c-p15-10k-05-r2` | [queue](../experiments/c-embedding-backlog/derived/c-p15-10k-05-r2/queue.svg) |
| D-load, `d-query-load-p15-10k-07-r1` | [ecs_tasks](../experiments/d-query-load/derived/d-query-load-p15-10k-07-r1/ecs_tasks.svg), [latency_by_level](../experiments/d-query-load/derived/d-query-load-p15-10k-07-r1/latency_by_level.svg), [neptune](../experiments/d-query-load/derived/d-query-load-p15-10k-07-r1/neptune.svg), [requests_timeline](../experiments/d-query-load/derived/d-query-load-p15-10k-07-r1/requests_timeline.svg), [scaling](../experiments/d-query-load/derived/d-query-load-p15-10k-07-r1/scaling.svg), [throughput_by_level](../experiments/d-query-load/derived/d-query-load-p15-10k-07-r1/throughput_by_level.svg) |
| D-scaling, `d-query-scaling-p15-10k-07-r1` | [ecs_tasks](../experiments/d-query-scaling/derived/d-query-scaling-p15-10k-07-r1/ecs_tasks.svg), [latency_by_level](../experiments/d-query-scaling/derived/d-query-scaling-p15-10k-07-r1/latency_by_level.svg), [neptune](../experiments/d-query-scaling/derived/d-query-scaling-p15-10k-07-r1/neptune.svg), [requests_timeline](../experiments/d-query-scaling/derived/d-query-scaling-p15-10k-07-r1/requests_timeline.svg), [scaling](../experiments/d-query-scaling/derived/d-query-scaling-p15-10k-07-r1/scaling.svg), [throughput_by_level](../experiments/d-query-scaling/derived/d-query-scaling-p15-10k-07-r1/throughput_by_level.svg) |
| e0, `e0-fused-retrieval-p15-10k-07-r1` | [neptune](../experiments/e0-fused-retrieval/derived/e0-fused-retrieval-p15-10k-07-r1/neptune.svg) |
| F, `f-p15-10k-07-r1` | [neptune](../experiments/f-failure-recovery/derived/f-p15-10k-07-r1/neptune.svg), [recovery](../experiments/f-failure-recovery/derived/f-p15-10k-07-r1/recovery.svg) |

Two Markdown figures in [`reports/figures/`](../reports/figures/) restate values from Phase 16 derived tables
(`dload_levels.csv`, `abstention_reasons.csv`) as Mermaid charts. They add no data.
