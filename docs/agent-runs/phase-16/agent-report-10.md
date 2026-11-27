# Phase 16 agent report 10: experiment-engineer, derive step for p16-er-gold-r1 (verbatim)

The human ran the collector for p16-er-gold-r1 at HEAD 732aeba (decision-05). Its output was "SUCCEEDED raw results in /home/daniel/Projects/ScholarChain/experiments/p16-er-gold/raw/p16-er-gold-r1".

STATUS: COMPLETE
OWNER: experiment-engineer
WORK ORDER: Phase 16 derive step for run p16-er-gold-r1 (decision-05: the human ran the collector, the agent derives). Step 1 was a read-only check of the raw directory and run record. Step 2 ran er_gold_derive.py to its default output folder. Step 3 was to change nothing else.

FILES CREATED (all in /home/daniel/Projects/ScholarChain/experiments/p16-evaluation/derived/p16-er-gold-r1/):
- derived-manifest.json
- er_10k_coverage.csv
- er_by_path.csv
- er_by_stratum.csv
- er_confusion.csv
- er_intervals.csv
- summary.md

FILES MODIFIED: none. The raw directory, tools and manifests are untouched. The run-record sha256 was the same before and after the derive.

COMMANDS RUN:
- git rev-parse HEAD (result: 732aebac6325065ebfb882b67134736d55e6d6ed); git status; find over the raw directory
- sha256sum of run-record.json, manifest.json, offline_run.py, er_gold_derive.py and p16common.py
- python3 -I with a stdin script (read-only): sha256 of every raw file and pinned input against the record; checks for unlisted or missing files; manifest content equality
- git diff --stat 2f78350 732aeba
- python3 -I experiments/tools/er_gold_derive.py experiments/p16-er-gold/raw/p16-er-gold-r1 (exit 0; printed "DERIVED .../experiments/p16-evaluation/derived/p16-er-gold-r1")

TEST RESULTS: No tests or sbt run. This step adds no code change.

VALIDATION RESULTS:
- status: SUCCEEDED (startedAt 2026-11-27T22:54:57Z, endedAt 2026-11-27T22:56:05Z). All 7 steps exited 0.
- run-record.json sha256: 3ea7def1e75d915752381d0d45b1283346b102cca8eded186ba7605af7bf89cc
- Raw files: 14 of 14 listed files match their recorded sha256. There are no unlisted or missing files besides run-record.json itself.
- Pinned inputs: 5 of 5 match (er-queue, er-labels, hadoop-config, er-config, a-spark-run-report).
- Manifest binding: experiments/p16-er-gold/manifest.json sha256 is 63542bd4...13ccdd, equal to the record. The file content is identical to record.manifest.content.
- Collector binding: offline_run.py sha256 is 6229229e...ea591d and p16common.py (commonSha256) is 5257bfcf...0af3b20. Both equal the record. Version is scholarchain-offline-collector-v1.
- Determinism (determinism.json): runs 2. evaluationReportIdentical true, pairDecisionsIdentical true (run IDs masked).
- Approval record: recorded sha256 is d88c16f9...e8a40b, approvedBy Daniel, expires 2026-11-30T12:00:00Z. I did not recompute this hash myself, because the path is under docs/agent-runs, which the guard refuses in a command.

RUN RECORDS:
- manifest: experiments/p16-er-gold/manifest.json
- commitSha: 2f78350675c41184faad7b9eb197f41e352189f5
- headSha: 732aebac6325065ebfb882b67134736d55e6d6ed. The only diff between the two commits is the approval record, 1 file.
- Snapshot: dblp-2026-10-03. The export snapshot is crossref-2026-10-21_dblp-2026-10-03_openalex-2026-10-14_opencitations-2026-09-08_orcid-2025-10-20.
- Region: null (offline). Environment: local.
- Run IDs:
  - experiment run: p16-er-gold-r1
  - ER run (evaluated): run-9422bfcc1f6492109f9cce7fc9f38d11900488b9d6adc6131e56ec4d2d704b74
  - second ER run: run-0a72d579...5742
  - Hadoop runs: run-49b295cf...9a91 and run-87024692...200f
- policyVersion: er-policy-v2

RAW RESULT LOCATIONS: /home/daniel/Projects/ScholarChain/experiments/p16-er-gold/raw/p16-er-gold-r1/

DERIVED RESULTS AND LIMITATIONS (values copied exactly from the derived files):
- Independent join: 225 eligible decided pairs, 5 excluded as ambiguous. The derived confusion matrix equals the harness's (the script checked this and would refuse with exit 3 on a mismatch).

- Confusion matrix (all, unweighted):

| gold | ACCEPTED | REJECTED | UNRESOLVED | CONFLICT |
|---|---|---|---|---|
| MATCH | 189 | 5 | 2 | 3 |
| NON_MATCH | 0 | 26 | 0 | 0 |

  - non-obvious stratum: MATCH 0 / 1 / 1 / 2; NON_MATCH 0 / 22 / 0 / 0
  - same-work stratum: MATCH 189 / 4 / 1 / 1; NON_MATCH 0 / 4 / 0 / 0

- Unweighted results (harness definition), with Wilson and Clopper-Pearson intervals labelled "assumes independent pairs":
  - precision 1 (Wilson [0.98008, 1], CP [0.980671, 1])
  - recall 0.949749 (Wilson [0.909984, 0.972479], CP [0.90953, 0.975643])
  - F1 0.974227, coverage 0.977778, unresolved 0.008889, conflict 0.013333

- Per stratum:
  - Weighting: non-obvious is a census (28 eligible, 28 labelled including ambiguous, 26 decided). Same-work has 202 of 329 labelled and 199 decided. Weight 1.62871 (329/202); 54 same-work clusters.
  - non-obvious: tp 0, fp 0, gold matches 4. Precision is empty (undefined). Recall 0 (CP [0, 0.602365]; Wilson suppressed because n < 10). F1 is empty. Coverage 0.884615, unresolved 0.038462, conflict 0.076923. Flagged descriptive_n_below_10 = true.
  - same-work: tp 189, fp 0, gold matches 195. Precision 1 (Wilson [0.98008, 1], CP [0.980671, 1]). Recall 0.969231 (Wilson [0.934508, 0.985823], CP [0.934234, 0.988626]). F1 0.984375, coverage 0.98995, unresolved 0.005025, conflict 0.005025.

- Weighted (same-work x 1.62871), from a same-work cluster bootstrap by workId (census fixed, 2000 resamples, seed 20261127):
  - precision 1: "bootstrap degenerate or undefined: not reported"
  - recall 0.957176 [0.91034, 0.988218]
  - F1 0.978119 [0.953066, 0.994074]
  - coverage 0.982127 [0.963856, 0.99226]
  - unresolved rate 0.007508 [0.00258, 0.016657]

- Per match path:

| path | n | tp | fp | precision | recall | F1 | coverage | harness sufficiency |
|---|---|---|---|---|---|---|---|---|
| DETERMINISTIC_BIBLIOGRAPHIC | 180 | 173 | 0 | 1 | 0.994253 | 0.997118 | 1 | GOLD |
| EXACT_ID | 17 | 14 | 0 | 1 | 0.823529 | 0.903226 | 0.823529 | INSUFFICIENT_FOR_GOLD |
| PROBABILISTIC | 28 | 2 | 0 | 1 | 0.25 | 0.4 | 0.928571 | INSUFFICIENT_FOR_GOLD |
| LLM_ADJUDICATED | 0 | | | | | | | INSUFFICIENT_FOR_GOLD |

  - EXACT_ID has 3 CONFLICT.
  - LLM row: NOT-FEASIBLE ("no LLM adjudicator exists (ResolveCli accepts none or fake only)").

- 10K coverage (from experiment A, a-p15-10k-07-r1):
  - resolvedMentionToResearcherLinks 137980
  - unresolvedAuthorMentions 1961
  - mentionCoverage 0.985987
  - unresolvedShare 0.014013
  - canonicalResearchers 42633
  - researchersWithoutMetricsInAnyWindow 14286
  - perPathCountsAt10K: empty, NOT-FEASIBLE offline (the ER run report was in S3)

- Cross-check against the harness's own output (er-evaluation-report.json, schema v3):
  - mode GOLD; RESEARCHER overall n 225, goldMatches 199, goldNonMatches 26
  - precision 1, recall 0.949748743718593, f1 0.9742268041237113, coverage 0.9777777777777777, unresolvedRate 0.008888888888888889, conflictRate 0.013333333333333334
  - The confusion matrix is identical to the derived one, and so are the per-path values.
  - Labels: read 230, joined 230, eligible 225, ambiguous 5.
  - Queue: 395 items, 165 unlabeled, 38 with a synthetic record.
  - WORK: NOT_EVALUATED (0 labelled pairs).
  - Harness errors: FP 0, FN (REJECTED) 5, matchesNotDecided 5.

- Limitations stated by the derive script:
  - Recall is conditional on blocking, so it is an upper bound on end-to-end recall.
  - The bootstrap interval reflects only the same-work sampling.
  - LLM path n = 0.

ANOMALIES (facts only):
1. The manifest's "notes" field still says "DRAFT ... not approved". Approval is carried by the separate approval record, which is bound by its hash.
2. commitSha (2f78350) differs from headSha (732aeba). The diff between them is only the approval record. The steps' --code-version was 732aeba.
3. The weighted precision interval was not reported (degenerate bootstrap).
4. In the non-obvious stratum, precision and F1 are undefined, and Wilson is suppressed (n < 10).
5. I did not recompute the approval-record hash (guard restriction on that path).

COST: USD 0. Offline, no cloud traffic, no gated script.

ASSUMPTIONS: The derive was run at the default output with no --out. The run used the er_gold_derive.py now on disk (sha256 e2072a39...a0f63f), which is recorded in derived-manifest.json.

RISKS: None beyond the anomalies above.

MANUAL ACTION REQUIRED: Review, then commit these two paths:
- /home/daniel/Projects/ScholarChain/experiments/p16-er-gold/raw/p16-er-gold-r1/ (15 files, including run-record.json)
- /home/daniel/Projects/ScholarChain/experiments/p16-evaluation/derived/p16-er-gold-r1/ (7 files)

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The human reviews the reproducible run and the immutable raw results.
