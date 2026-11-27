# Phase 16 agent report 12: experiment-engineer, derive step for p16-spark-known-graphs-r1 (verbatim)

The human ran the collector for p16-spark-known-graphs-r1 at HEAD 97633dc (decision-05). Its output was "SUCCEEDED raw results in /home/daniel/Projects/ScholarChain/experiments/p16-spark-known-graphs/raw/p16-spark-known-graphs-r1".

STATUS: COMPLETE
OWNER: experiment-engineer
WORK ORDER: Phase 16, derive step for p16-spark-known-graphs-r1 (decision-05). Step 1: read-only check of the raw run. Step 2: generate the derived tables with owner_test_tables.py to its default output. Step 3: change nothing else.

FILES CREATED (all under experiments/p16-evaluation/derived/p16-spark-known-graphs-r1/):
- test_inventory.csv (sha256 a721ed3d38972281322f977f4c82b3532f59ab6bd48939208f3a57252b27ebb8)
- measure_coverage.csv (9bf1fd6883d81e855a73338f93f60017dfa0ae0417918e06277e01b59667399b)
- summary.md (33820b0902251caf41aafded6a6140c1e598f414c35ce8588506bdc9ac307a81)
- derived-manifest.json (it records the generator hashes, the input hashes and runRecordSha256)

FILES MODIFIED: none. The raw files were not touched. The final `git status --porcelain` shows only the two untracked directories listed under MANUAL ACTION.

COMMANDS RUN:
- ls, cat, find and sha256sum on the raw files, the manifest, the collector, p16common.py, the derive script and the five bound test sources (read-only)
- grep on offline_run.py to see how it defines commitSha and headSha; git rev-parse HEAD; git log -1 5aada49; git diff --stat 5aada49 97633dc
- `python3 -I experiments/tools/owner_test_tables.py experiments/p16-spark-known-graphs/raw/p16-spark-known-graphs-r1` printed "DERIVED .../experiments/p16-evaluation/derived/p16-spark-known-graphs-r1" and exited 0
- git status --porcelain
- No command named a docs/agent-runs path. No cloud traffic, no gated scripts, and no guard refusals.

TEST RESULTS (copied from the raw JUnit XML and the sbt transcript; nothing was re-run):
| suite | total | passed | failed | ignored |
|---|---|---|---|---|
| scholarchain.spark.algorithms.AlgorithmSuite | 20 | 20 | 0 | 0 |
| scholarchain.spark.metrics.MetricsSuite | 10 | 10 | 0 | 0 |
| scholarchain.spark.graph.CoauthorGraphSuite | 10 | 10 | 0 | 0 |
| scholarchain.spark.analytics.TemporalSuite | 4 | 4 | 0 | 0 |
- Transcript summary line: "Passed: Total 44, Failed 0, Errors 0, Passed 44"; sbt exit code 0.
- sbt check was not run. This step changed no source code; it only derived tables.

VALIDATION RESULTS:
- run-record.json reports status SUCCEEDED and kind offline-test-capture.
- run-record.json sha256 is 6235ce12c478cbb03af624f256a01729dc6a96fc781612c3ed59ac5a9cc9d8e1, and derived-manifest.json records the same value.
- The raw directory holds exactly 6 files: run-record.json plus the 5 files the record lists. All 5 recomputed sha256 values match the record:
  - steps/01-sbt-testOnly.log 877f6f89...
  - TEST-...AlgorithmSuite.xml 7ef3919a...
  - TEST-...TemporalSuite.xml c7d6ba82...
  - TEST-...CoauthorGraphSuite.xml 8cc5330d...
  - TEST-...MetricsSuite.xml d8eba055...
- Manifest binding holds: manifest.json sha256 is c8c9054a...89, which matches the record, and the embedded manifest content is the same as the file. All 5 input test sources match their manifest sha256 values.
- Collector binding holds: offline_run.py hashes to 6229229e...591d (matches), p16common.py to 5257bfcf...3b20 (matches commonSha256), and the version is scholarchain-offline-collector-v1.
- Derive script: owner_test_tables.py sha256 is 37b6bdcf...81a7, version test-inventory-v1.

RUN RECORDS:
- Manifest: experiments/p16-spark-known-graphs/manifest.json
- Run ID: p16-spark-known-graphs-r1
- commitSha 5aada495aad80c75cc84235fa3114e4f0938bdf5. This is the approval record's gitSha.
- headSha 97633dc1ab74c33dcce1bba2b91511f6e86463ba, the current HEAD. The only difference from commitSha is the 11-line approval record.
- Snapshot: none. The inputs are the 5 hash-pinned test sources.
- Region: null (offline). Environment: local.
- Started 2026-11-27T23:49:13Z, ended 2026-11-27T23:50:07Z; one step taking 53.6 s, against a 45-minute bound.
- The approval record is bound by its sha256 in the run record; I did not open it.

RAW RESULT LOCATIONS: /home/daniel/Projects/ScholarChain/experiments/p16-spark-known-graphs/raw/p16-spark-known-graphs-r1/ (run-record.json, steps/, test-reports/)

DERIVED RESULTS AND LIMITATIONS:
- All 44 test cases passed. These are fixture results from the owner's (spark-engineer's) tests and are kept apart from real-data results.
- Coverage of the spec measures under the script's pre-registered keyword rule, which matches suite and test names:
| measure | tests | passed |
|---|---|---|
| degree | 2 | 2 |
| components | 3 | 3 |
| paths | 6 | 6 |
| communities | 7 | 7 |
| bridges | 5 | 5 |
| k-core | 6 | 6 |
- k-core caveat (phase-06 review-report-02.md:75), carried in summary.md: one k-core duplicate-pair test does not discriminate. The matching test case is "k-core h-index: a duplicated undirected pair cannot change coreness".
- What the tests cover, by property:
  - Degree: only the 2 "cross-community degree" tests match the rule. Plain or weighted degree is exercised by "pair weights..." (CoauthorGraphSuite) and "publication count, coauthor occurrences..." (MetricsSuite), but the rule leaves both untagged.
  - Components: two disjoint triangles; a 7-node component plus a singleton, in both AlgorithmSuite and MetricsSuite.
  - Paths: bounded BFS distances and path reconstruction, depth-bound truncation, distance statistics, and bounded path evidence.
  - Communities: label propagation on disjoint and joined triangles, non-convergence detection, and determinism.
  - Bridges: exact Brandes on a path, a star and a clique, and cross-community degree.
  - k-core: a 4-clique, a path, a triangle with a pendant, an isolated node and the broker chain, the duplicate pair (non-discriminating), and the h-index helper.
- Limitations of the keyword mapping:
  - 23 of the 44 cases match no measure: all of CoauthorGraphSuite and TemporalSuite, 7 of the MetricsSuite cases, and 2 sampling tests.
  - Two cases are over-tagged "path" because the word appears in the graph shape: the k-core test on a path and the Brandes test on a path of four.
  - These are properties of the rule, not judgements. The counts are exactly what the committed rule produces.

COST: USD 0 (offline, bound 0).

ASSUMPTIONS: I treated commitSha being different from headSha as expected, because the collector sets commitSha from the approval record's gitSha (offline_run.py:771).

RISKS / ANOMALIES:
- No test failures and no ignored tests.
- The transcript contains a benign Spark WARN about loopback address resolution. That line includes the local machine hostname. Raw files are immutable, so the human decides whether committing it is acceptable.

MANUAL ACTION REQUIRED: the human reviews and commits:
- experiments/p16-spark-known-graphs/raw/p16-spark-known-graphs-r1/ (the whole raw directory, 6 files)
- experiments/p16-evaluation/derived/p16-spark-known-graphs-r1/ (4 files)

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: the human reviews the reproducible run and the immutable raw results.
