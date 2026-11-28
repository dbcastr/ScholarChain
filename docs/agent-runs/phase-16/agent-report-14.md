# Phase 16 agent report 14: experiment-engineer, derive step for p16-answer-audit-r1 (verbatim)

The human ran the collector for p16-answer-audit-r1 at HEAD 54cb3f1 (decision-05). Its output was "SUCCEEDED raw results in /home/daniel/Projects/ScholarChain/experiments/p16-answer-audit/raw/p16-answer-audit-r1".

Orchestrator note on anomaly 1: the e0 latency p50 bounds and the negative-latency rows come from perf_tables.py (e0_latency.csv) in run p16-perf-tables. That is the next run, not this one. See perf_tables.py lines 11, 27 and 37.

STATUS: COMPLETE (both derivations ran. The answer-audit tools do not produce the e0 latency item, and the determinism re-check was refused by the guard. See the anomalies section.)
OWNER: experiment-engineer
WORK ORDER: Phase 16, derive step for p16-answer-audit-r1 (decision-05: the human ran the collector, the agent derives). Verify the raw directory and bindings (read-only), then run answer_audit.py and retrieval_tables.py to their default outputs.

FILES CREATED (all new, under /home/daniel/Projects/ScholarChain/experiments/p16-evaluation/derived/):
- p16-answer-audit-r1/: abstention_and_validity.csv, abstention_matrix.csv, abstention_reasons.csv, claim_support.csv, claims.csv, derived-manifest.json, identifier_existence.csv, path_correct.csv, publication_validity.csv, served_metric_fidelity.csv, summary.md
- p16-answer-audit-r1-retrieval/: derived-manifest.json, retrieval_by_category.csv, retrieval_by_identity.csv, retrieval_components.csv, retrieval_overall.csv, summary.md

FILES MODIFIED: none. Raw files were not touched.

COMMANDS RUN:
- ls / cat / sha256sum on the raw directory, the manifest, the collector, p16common and every repo input. grep on graph-nodes in SHA256SUMS. `git diff --stat c283edd 54cb3f1`. `git rev-parse HEAD`.
- `python3 -I experiments/tools/answer_audit.py experiments/p16-answer-audit/raw/p16-answer-audit-r1`: printed "DERIVED .../derived/p16-answer-audit-r1", exit 0
- `python3 -I experiments/tools/retrieval_tables.py experiments/p16-answer-audit/raw/p16-answer-audit-r1`: printed "DERIVED .../derived/p16-answer-audit-r1-retrieval", exit 0
- Read-only python3 -I tallies over the derived claims.csv and the derived manifests.
- The determinism re-run (hash outputs to a scratch file, re-derive, `sha256sum -c`) was REFUSED by guard-dangerous ("Raw experiment results are immutable..."). It was not retried. Re-derivation determinism is therefore not checked in this run.

TEST RESULTS: none run. No self-tests and no sbt in this step. No production or tool code changed.

VALIDATION RESULTS (step 1, read-only):
- HEAD is 54cb3f1. The run record has commitSha c283edd and headSha 54cb3f1. `git diff c283edd 54cb3f1` touches only the approval record (11 lines added), so tools and inputs are the same at both commits.
- Run record: status SUCCEEDED. The run-record sha256 is 8041ad6916f11cba85f3a7af4d14f6608da4b91715fb94d185dcfc64f83f78e0.
- Raw files: the record's metricLocations list only inputs-verified.json, at 076ca4e9...28d5. The actual hash matches.
- Manifest: experiments/p16-answer-audit/manifest.json is 05eeb4a8...fb941, which matches the record. The embedded manifest content is the same as the file.
- Collector: offline_run.py is 6229229e...591d and p16common.py (commonSha256) is 5257bfcf...0b20. Both match.
- Inputs: all 9 repo inputs match the manifest sha256 values. The 2 export node parts (b8d252fc..., ad47b3c2...) are each listed in SHA256SUMS, which is itself 55f31252...1aa0. inputs-verified.json lists the same 11 entries.
- Approval record: its path and sha256 (d83d7ac5...137f) are as stated in the record. I did not re-hash it, because the work order forbids naming a docs/agent-runs path in a command.

RUN RECORDS: manifest experiments/p16-answer-audit/manifest.json (05eeb4a8...). commitSha c283edd41d52d088be9ea594e21f4875f275f007, headSha 54cb3f1d96abbe3ac6f7913f00c7b28922a6dfd9. Snapshot: e0 run e0-fused-retrieval-p15-10k-07-r1 inputs, export root ~/scholarchain-scratch/e0-fused-retrieval/inputs (default). Region null (offline). Started 2026-11-28T00:23:56Z, ended 2026-11-28T00:23:56Z. Run ID p16-answer-audit-r1. Python 3.15.2.

RAW RESULT LOCATIONS: /home/daniel/Projects/ScholarChain/experiments/p16-answer-audit/raw/p16-answer-audit-r1/ (run-record.json, inputs-verified.json)

DERIVED RESULTS AND LIMITATIONS (measured values from the derived outputs. Generators: answer-audit-v3 7cfacaee...16ce, retrieval-tables-v1 68864151...4722. Both derived manifests cite run-record 8041ad69...78e0):

Answer audit:
- Claims: there are 61. Audit verdicts:
  - AGREES 53
  - DISAGREES (contradicts) 0
  - NOT_AUDITABLE 2 (q14 claim-3 and q16 claim-3; their only numbers are window years)
  - NOT_AUDITED 6 (claims the system did not mark VERIFIED: UNSUPPORTED 5, PARTIALLY_SUPPORTED 1)
- System statuses: VERIFIED 55, UNSUPPORTED 5, PARTIALLY_SUPPORTED 1, CONTRADICTED 0.
- Claim support (system verifier): 55/61 = 0.9016, Wilson 0.8016-0.9541, CP 0.7981-0.9630, labelled "claims within an answer are not independent". PARTIALLY_SUPPORTED is 1/61 = 0.0164 (CP 0.0004-0.0880). Mean claim support per answer is 0.8643 (n 14, bootstrap 0.6857-1).
- Per-category claim support is mostly n<10 (descriptive). The exception is coauthor-breadth: 15/15, CP 0.782-1.
- Identifier accuracy: answer researcher IDs that exist in the export are 57/57 = 1 (Wilson 0.9369-1, CP 0.9373-1).
- Numerical accuracy: audit agreement is 53/53 = 1 (Wilson 0.9324-1, CP 0.9328-1). All 53 cite a METRIC_RECORD and have every number matched to the extract.
- Served METRIC_RECORD equals the extract row: 59/59 = 1 (CP 0.9394-1).
- Publication validity: 2/2, n<10 descriptive, CP 0.158-1.
- Contradiction rate:
  - independent audit: 0/53 = 0 (Wilson 0-0.0676, CP 0-0.0672)
  - system self-report: 0/61 = 0 (CP 0-0.0587)
- Abstention matrix (31 non-probe questions):
  - expected and abstained: 2 (q31, q32)
  - expected, not abstained: 0
  - not expected, abstained: 18
  - not expected, not abstained: 11
  - so 20 abstained in total
- Abstention rates:
  - precision 2/20 = 0.10 (Wilson 0.0279-0.3010, CP 0.0123-0.3170)
  - recall 2/2 = 1 (n<10, CP 0.158-1)
  - correct 13/31 = 0.4194 (Wilson 0.2642-0.5923, CP 0.2455-0.6092)
  - controls q14, q31 and q32 all abstained
- Primary abstention reasons (21 abstaining answers, including probe q11): synthesis failure 4, identity 13, unsupported plan or window 1, model abstained 2, not found 1. These equal the expected counts.
  - synthesis failure: q04 and q05 OUTPUT_TRUNCATED; q25 and q27 OUTPUT_INVALID
  - model abstained: q14 and q28 (q14 also carries INVALID_REQUEST, grouped as store error)
  - not found: q32 NO_EVIDENCE
  - The "other" (unmapped) list is empty.
- pathCorrect (v13): 1/3 = 0.333 (n<10, CP 0.008-0.906). It is ABSTENTION-DRIVEN and 0 path facts were validated:
  - q14 is True only because no GRAPH_PATH item was served
  - q12 and q13 are False because nothing was served
  - Real-data coauthor-edge and graph-path validity: n = 0.
- Planner-defect probes:
  - q11 (probe) abstained with UNPARSED_RESEARCHER_NAME (unsupported plan or window), as predicted.
  - q33 (control) answered, with 1 claim VERIFIED/AGREES: "Prakhar Jain has 14 distinct coauthors in 2015-2026".

Retrieval tables (fused run, 31 non-probe questions):
- graphSetRecall 0.4577 (n 26, bootstrap 0.2731-0.65)
- graphSetPrecision 0.6406 (n 14, bootstrap 0.4200-0.8684)
- graphSetPrecisionRelative 0.9928 (n 13, bootstrap 0.9785-1)
- MRR (semanticRR) 0.6667 and semanticNdcg@10 0.6592. Both are n 9, descriptive, no interval. semanticP@5 is 0.1778 and P@10 is 0.1, also n 9 with no interval.
- planExact 31/31 (CP 0.8878-1). identityCorrect 8/20 = 0.4 (CP 0.1912-0.6395). topNExactOrder 5/7 (n<10, CP 0.2904-0.9633).
- Recall@K is not aggregated. Semantic Recall@K, graph-only and vector-only modes, and OpenSearch are listed as not measured.
- Identity stratification, EXPLORATORY (not pre-registered):

| Stratum | Questions | graphSetRecall | graphSetPrecision | semanticRR | abstentionCorrect |
|---|---|---|---|---|---|
| identity resolved | 8 | 1 (6 defined) | 0.5559 (6) | 0.5 (4) | 0.875 |
| identity not resolved | 12 | 0 (12 defined) | none defined | none defined | 0 |
| no identity label | 11 | 0.7375 (8) | 0.7042 (8) | 0.8 (5) | 0.5455 |

- Component table: captioned "lists of one fused run, not a graph-only or vector-only mode". Per-category table: retrieval_by_category.csv, 240 rows.

ANOMALIES:
1. The e0 latency p50 bounds and the 3 negative-latency rows were NOT produced by answer_audit.py or retrieval_tables.py. Neither tool computes latency. A grep for latency, p50 or negative in both tools and outputs found nothing relevant. That item must come from another tool (probably perf_tables.py / p16-perf-tables), which was outside this work order. Not derived here.
2. The determinism re-check was refused by the guard. Byte-identical regeneration was not verified in this step.
3. Recomputed graph-list bootstrap intervals differ slightly from the committed v13 intervals. For example, graphSetRecall is 0.2731-0.65 here against 0.2654-0.6423 in v13. The point estimates are the same.
4. claim_support.csv puts the bootstrap interval of "mean claim support per answer" in the wilson_low/wilson_high columns. summary.md leaves the CP columns blank for that row. This is a column-label issue in my own tool, answer_audit.py. It is reported, not fixed (no change mid-derive).
5. Counts here differ from the PLAN probe counts:
   - publication validity is n 2, against 3 PUBLICATION items read in the PLAN probe
   - served METRIC_RECORD is n 59, against 130 items read
   - identity is 13, against 12 LOW_CONFIDENCE in the probe; the extra one is q31 (control)
   The first two are consistent with deduplication by evidenceId, but I did not check that separately.

COST: USD 0. No cloud traffic and no gated scripts.
ASSUMPTIONS: The default export root (~/scholarchain-scratch/...) is the same copy the collector verified. answer_audit re-verifies the input sha256 values against the run record and exited 0.
RISKS: Re-derivation determinism is unverified (anomaly 2). The latency item is absent from this derive (anomaly 1).
MANUAL ACTION REQUIRED:
- The human commits these paths:
  - experiments/p16-answer-audit/raw/p16-answer-audit-r1/run-record.json
  - experiments/p16-answer-audit/raw/p16-answer-audit-r1/inputs-verified.json
  - experiments/p16-evaluation/derived/p16-answer-audit-r1/ (11 files listed above)
  - experiments/p16-evaluation/derived/p16-answer-audit-r1-retrieval/ (6 files listed above)
- Decide where the e0 latency p50 / negative-latency item is derived.
- Optionally have the determinism check done by a permitted route.
BLOCKED-ON OWNER: none for the derivations. The guard refusal goes to the human architect, if the determinism check is wanted.
BLOCKED-ON EVIDENCE: guard-dangerous message: "Raw experiment results are immutable after collection. Record a new run under a new run ID; ... Do not retry a variant of this command."
NEXT GATE: reproducible run and immutable raw results reviewed by the human
