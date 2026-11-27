# Phase 16 agent report 11: experiment-engineer, derive step for p16-graph-integrity-r1 (verbatim)

The human ran the collector for p16-graph-integrity-r1 at HEAD f4b29de with SCHOLARCHAIN_DATASET_CACHE set (decision-05). Its output was "SUCCEEDED raw results in /home/daniel/Projects/ScholarChain/experiments/p16-graph-integrity/raw/p16-graph-integrity-r1".

STATUS: COMPLETE (the derive succeeded; the raw results contain FAIL rows, listed below as findings)
OWNER: experiment-engineer
WORK ORDER: Phase 16, derive step for p16-graph-integrity-r1 (decision-05: the human ran the collector, the agent derives). Read-only checks of the raw data, then graph_checks.py derive to the default output.

FILES CREATED (all new, written by the derive):
- /home/daniel/Projects/ScholarChain/experiments/p16-evaluation/derived/p16-graph-integrity-r1/ containing integrity.csv, duplicates.csv, orphans.csv, edge_support.csv, metric_recompute.csv, provenance_audit.csv, summary.md, derived-manifest.json
FILES MODIFIED: none. I did not touch the raw files, manifest or tools.

COMMANDS RUN:
- ls / git status / git rev-parse HEAD (HEAD f4b29deedffec59f33213d100e31395790e054b3)
- cat run-record.json; sha256sum of the raw files, the manifest and experiments/tools/*.py; git log/diff 4df714e..f4b29de --stat
- grep/sed reads of offline_run.py, graph_checks.py and p16common.py
- python3 -I (read-only) printing a summary of every checks.jsonl row
- python3 -I experiments/tools/graph_checks.py derive experiments/p16-graph-integrity/raw/p16-graph-integrity-r1 -> "DERIVED .../experiments/p16-evaluation/derived/p16-graph-integrity-r1", exit 0. It took about 12 minutes, almost all of it spent computing exact Clopper-Pearson intervals on n up to 491,875. The derive reads only the raw directory, so it needed no export or dataset cache and no SCHOLARCHAIN_DATASET_CACHE.
- Guard refusal, not retried: a read-only python3 -c that printed failingIds for metric checks with failed > 0 was blocked as "raw results immutable". The guard probably read the `>` comparison as a redirection. As a result I did not inspect failing IDs beyond the row counts.
- One earlier sha256sum command was refused by the auto-mode classifier because it named the approval-record path under docs/agent-runs. I re-ran it without that path, which the work order requires anyway. So I did not hash the approval record myself. The run record gives its sha256 as ef3c6356b3892b4cbb8879caa0d03f2fc280678916b3ba1660c8f3a84f8090bc.

TEST RESULTS: none run. sbt check was not run because no source changed.

VALIDATION RESULTS (read-only, step 1):
- status SUCCEEDED; kind offline-graph-integrity; environment local; costBoundUsd 0; region null (offline).
- run-record.json sha256 = b9e111d3f7658c4fe7032c7f2c72323fcf85e214659cda23e1a718cec8a15dd9
- The raw directory holds exactly 2 files: run-record.json and checks.jsonl. checks.jsonl sha256 8be18b2c...2eeb matches metricLocations.rawFiles. It has 82 rows.
- Manifest binding: experiments/p16-graph-integrity/manifest.json sha256 d7633078...4faf6 matches the record and the file at HEAD (last change c516274).
- Collector binding: offline_run.py 6229229e...591d and p16common.py 5257bfcf...3b20 match the record. graph_checks.py at HEAD is 0ff5c2eb...14720c; the derived manifest records the same value.
- commitSha 4df714e (the approval's gitSha) differs from headSha f4b29de. Between the two, the only change is the approval-record file (11 insertions).
- inputRoots: dataset-cache came from the environment as ~/scholarchain-cache (SCHOLARCHAIN_DATASET_CACHE). export used the default ~/scholarchain-scratch/e0-fused-retrieval/inputs (SCHOLARCHAIN_P16_EXPORT_DIR). Both match the work order. All 29 inputs have a recorded sha256, each verified either by the manifest sha256 or by a listing in the pinned SHA256SUMS.
- Derived output hashes match derived-manifest.json. derived-manifest.json sha256 is 49ca5731adb9cb4df290b2e7cb53d30372cb795f56cc86cad42b46fb5bc38bec; it records runRecordSha256 b9e111d3... and checks.jsonl 8be18b2c....

RUN RECORDS: manifest experiments/p16-graph-integrity/manifest.json (d7633078...); commit 4df714e3216c0ee628ea6021f936b06d6e1a6109, head f4b29deedffec59f33213d100e31395790e054b3; snapshots: dblp 2026-10-03, crossref and openalex 2026-11-23 (subset-v2-10k), export run p15-10k-07; Region none (offline); started 2026-11-27T23:00:39Z, ended 2026-11-27T23:01:02Z; run ID p16-graph-integrity-r1; seed 20261127.
RAW RESULT LOCATIONS: /home/daniel/Projects/ScholarChain/experiments/p16-graph-integrity/raw/p16-graph-integrity-r1/{run-record.json,checks.jsonl}

DERIVED RESULTS (measured, checks.jsonl and derived CSVs):
- Referential integrity, all six edge types: every endpoint exists as a node. AFFILIATED_WITH 22598/22598, AUTHORED 49064/49064, COAUTHORED_WITH 242251/242251, HAS_TOPIC 29349/29349, PUBLISHED_IN 10633/10633, RESOLVES_TO 137980/137980. Every coauthor-edge endpoint is a Researcher node (242251/242251), and every metric researcherId is a Researcher node (58077/58077). PASS.
- Duplicate rate 0 everywhere. nodeId unique 195491/195491; graph edgeId unique 491875/491875; coauthor edgeId unique 242251/242251; canonical pair unique per window 242251/242251; one metric row per researcher and window 58077/58077. PASS.
- Orphan rates. Note: AUTHORED edges come from dblp only, by design.
  - Researcher nodes with no RESOLVES_TO and no AUTHORED edge: 1624/42633 (3.81 %; CP 95 % pass 0.9600-0.9637).
  - Work nodes with no AUTHORED edge: 13/10633 (0.12 %).
  - AuthorMention nodes with no RESOLVES_TO edge: 1961/139941 (1.40 %), which equals the Spark counter sparkUnresolvedAuthorMentions 1961.
  - Researcher nodes with no metric row in any window: 14286/42633 (33.5 %), which equals the Spark counter sparkResearchersWithoutMetricsInAnyWindow 14286.
- Coauthor-edge support rate 242251/242251 (100 %) in both the primary (teamSources=dblp) and unfiltered variants, for each of: jointPublicationCount equals the supporting Works; representativeWorkIds are supporting Works; at least one supporting Work. PASS.
- Endpoint-type validity, all six types as pre-registered (the counts above): 100 %. PASS.
- sourceRecordIds consistent with the node ID: 34/34 sampled graph-nodes PASS. 16 of the 50 sampled nodes are not covered by the rule (Researcher 14, Work 2).
- Recomputed metrics against the served metrics, per window:
  - 1936-2026, all PASS: closure 28086/28086; degree, weightedDegree and degreeMeasuresComplete 28347/28347; componentSize 28347/28347; partition 1422/1422 (computed = exported = Spark = 1422); coreness 28347/28347 (max 61 = Spark 61); communitySize 28347/28347; community count 3862 and cross-community edges 29497, both equal to Spark; path-iff-same-component 200/200. One exception: bridges FAIL, 22965/28347 (5382 failed; failing IDs capped at 1000).
  - 2003-2014, all PASS (closure 5955; degree, components and coreness 6091, max 27 = Spark; partition 634 = Spark; communities 1212 and 2769 cross-community edges = Spark; paths 200/200). One exception: bridges FAIL, 5446/6091 (645 failed).
  - 2015-2026 FAIL on several checks:
    - closure 23466/23499: 33 edge endpoints have no metric row in the window.
    - distinctCoauthorCount 23625/23639 (14 failed); weightedDegree 23625/23639 (14 failed).
    - componentSize 4420/23639 (19219 failed, capped).
    - partition 1131/1132: computed 1134 components against exported 1132 and Spark 1132.
    - coreness 23590/23639 (49 failed; max 61 = Spark).
    - communitySize 23560/23639 (79 failed).
    - community count 3137 = Spark, but cross-community edges computed 24056 against Spark 24088.
    - bridges 19063/23639 (4576 failed, capped).
    - paths 200/200 PASS. e0 path subjects q12 (2 hops), q13 (3) and q14 (none within depth 6) all equal their labels.
- Provenance audit against the local subset:
  - Sampled graph-nodes, graph-edges, coauthor-edges and researcher-metrics: 50/50 each have complete provenance bound to the graph run. contentHash is null in all 200 samples.
  - e0 served METRIC_RECORD values equal the export rows, 130/130.
  - dblp raw-source audit 50/50 for each of: key present in the 10K XML, title, year, author list (homonym number removed), author list exact.
  - Sampled DOI Works whose DOI is in the crossref or openalex files: 50/50.
  - "crossref and openalex sourceRecordIds are in those files": compared = 0, so the check is vacuous.
- Canonical pair invariants: ordered IDs researcherA < researcherB 242251/242251; no self-pair 242251/242251; edgeId follows the core CoauthorEdgeId formula 242251/242251. PASS. No checks.jsonl row tests start year <= end year on records. The three window labels (1936-2026, 2003-2014, 2015-2026) satisfy it, but that is not a record-level check.

FAILS AND ANOMALIES (findings for their owners; no labels or code changed):
1. bridgeScore differs from the recomputed unweighted cross-community degree (bridge-cross-community-degree-v1) in all three windows: 5382, 645 and 4576 rows. It fails even in windows where communities match Spark exactly. Owner: spark-engineer, or the pre-registered definition (experiment-engineer, human decision).
2. The 2015-2026 window is internally inconsistent. 33 coauthor-edge endpoints have no metric row; 14 degree, 49 coreness and 79 communitySize mismatches; 19219 componentSize mismatches; 1134 computed components against 1132 served; cross-community edges 24056 against 24088 (difference 32). The other two windows match exactly. Owner: spark-engineer. I did not inspect failing IDs (guard refusal above).
3. 14286/42633 Researchers (33.5 %) have no metric row in any window, and 1624 Researchers have neither RESOLVES_TO nor AUTHORED. Both are consistent with the Spark counters where one exists.
4. contentHash is null in 200/200 sampled provenance records.
5. The raw-source check of crossref/openalex sourceRecordIds compared 0 records, so it is vacuous.
6. The approved, hash-bound manifest still has "DRAFT ... not approved" in its notes field. The text is stale, but the binding is intact.
7. The derive takes about 12 minutes: p16common.clopper_pearson sums the binomial CDF term by term over 200 bisection steps.

COST: USD 0 (offline, no cloud traffic, no gated scripts).
ASSUMPTIONS: commitSha differing from headSha is expected. offline_run.py records the approval's gitSha as commitSha, and the only change since then is the approval record.
RISKS: failing-ID samples are capped at 1000 and I did not review them; the cause of findings 1 and 2 is not diagnosed.
MANUAL ACTION REQUIRED: the human reviews the findings and commits these paths:
- experiments/p16-graph-integrity/raw/p16-graph-integrity-r1/run-record.json
- experiments/p16-graph-integrity/raw/p16-graph-integrity-r1/checks.jsonl
- experiments/p16-evaluation/derived/p16-graph-integrity-r1/derived-manifest.json
- experiments/p16-evaluation/derived/p16-graph-integrity-r1/duplicates.csv
- experiments/p16-evaluation/derived/p16-graph-integrity-r1/edge_support.csv
- experiments/p16-evaluation/derived/p16-graph-integrity-r1/integrity.csv
- experiments/p16-evaluation/derived/p16-graph-integrity-r1/metric_recompute.csv
- experiments/p16-evaluation/derived/p16-graph-integrity-r1/orphans.csv
- experiments/p16-evaluation/derived/p16-graph-integrity-r1/provenance_audit.csv
- experiments/p16-evaluation/derived/p16-graph-integrity-r1/summary.md
BLOCKED-ON OWNER: none for this step. Findings 1 and 2 go to spark-engineer through the orchestrator.
BLOCKED-ON EVIDENCE: n/a
NEXT GATE: reproducible run and immutable raw results reviewed by the human
