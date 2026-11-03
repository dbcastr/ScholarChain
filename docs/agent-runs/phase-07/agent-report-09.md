# Phase 07 agent report 09 (spark-engineer, repair loop 03b: graph policy v2), verbatim

STATUS: COMPLETE
OWNER: spark-engineer
WORK ORDER: Phase 7 repair loop 03b. Change the graph policy label Spark runs with from `coauthor-graph-v1` to `coauthor-graph-v2`, as the human architect decided after code-reviewer finding 9b. Make sure no Spark code hardcodes or defaults the label. Add a test showing the label flows into the IDs and the manifests. Document what v2 means. Rerun the local end-to-end pipeline on the same samples. All writes are under modules/spark/**. Nothing was committed.

Summary: Spark now runs as `coauthor-graph-v2`, and `sbt check` passes. The new test fails when the label is hardcoded in code (shown below). The local run writes v2 into every manifest and edge record. Graph-edge IDs stay unique, and no edge ID is shared with the earlier v1-labelled run.

FILES CREATED: none

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/spark/config/spark-local-bounded.yaml
  - `graph.policyVersion` is now `"coauthor-graph-v2"`.
  - Added a label history comment:
    - v1: COAUTHORED_WITH graph-edge sourceEvidence is the representative work IDs only. Two windows with the same works got one ID.
    - v2: the evidence is the representative works plus the window-scoped coauthorEdgeId (`CoauthorGraph.graphEdgeEvidence`). Nothing else changed.
  - The comment also says the code has no default or built-in label.
- /home/daniel/Projects/ScholarChain/modules/spark/src/main/scala/scholarchain/spark/graph/CoauthorGraph.scala: comment only, on `graphEdgeEvidence`. It says this rule is policy `coauthor-graph-v2` (v1 used works only), that changing the rule needs a new label, and that the label comes only from `graph.policyVersion`. No code change.
- /home/daniel/Projects/ScholarChain/modules/spark/src/test/scala/scholarchain/spark/config/ConfigSuite.scala: the committed-config assertion now expects `coauthor-graph-v2`.
- /home/daniel/Projects/ScholarChain/modules/spark/src/test/scala/scholarchain/spark/exports/LoadExportSuite.scala: four literals changed v1 to v2 (ProvRow producerVersion, plus the GraphEdgeRow, CoauthorEdgeRow and ResearcherMetricsRow policy fields).
  - There the label is only an arbitrary row value, not an input to an ID formula, and no golden hash depends on it.
  - I chose to follow production for consistency.
- /home/daniel/Projects/ScholarChain/modules/spark/src/test/scala/scholarchain/spark/graph/CoauthorGraphSuite.scala: new test "the configured graph policy label is an input to every coauthor and graph edge ID" (and a `CoauthorEdgeId` import). It builds the same fixture graph under `coauthor-graph-v1` and under the configured `coauthor-graph-v2` and checks:
  - The configured label is v2.
  - Every CoauthorEdge and GraphEdge carries its run's label in `policyVersion` and in `provenance.producerVersion`.
  - Every ID recomputes with the core `CoauthorEdgeId` / `GraphEdgeId` formula over that label.
  - Both labels produce the same 17 window edges with the same weights and representative works.
  - For every edge, the v1 and v2 coauthor-edge IDs differ, and so do the graph-edge IDs. The two ID sets share nothing.
- /home/daniel/Projects/ScholarChain/modules/spark/src/test/scala/scholarchain/spark/pipeline/PipelineSuite.scala: new end-to-end test "the run manifest, every load manifest and every edge record name graph policy v2". The label is `coauthor-graph-v2` in:
  - `run-manifest.json` `parameters.graphPolicyVersion`
  - `graph-analytics-manifest.json`
  - `reports/spark-run-report.json` `policy`
  - all four `load-manifests/*.json`
  - every graph-edges and coauthor-edges load-export record (`policyVersion`) and every researcher-metrics record (`graphPolicyVersion`)
  - the Parquet graph-edges.

  It also checks that no manifest, including `load-exports/_manifest.json`, contains `coauthor-graph-v1`.

The other modified or untracked files under modules/spark in `git status` are from loop 03 and were not touched in this loop.

Item 2 (hardcoded label): `grep` finds no `coauthor-graph` string anywhere in `modules/spark/src/main`. Every use reads `cfg.graph.policyVersion`, which core's `GraphConfig.from` requires with no default. Nothing needed removing.

COMMANDS RUN (every sbt run was a single `sbt -batch` JVM, started only after `sbt --client shutdown` and a wait until no sbt JVM remained; wrapper: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/8f4e122b-1c1d-4387-bc22-a756231bb8d7/scratchpad/sbt1.sh):
1. `sparkAnalytics/scalafmtAll sparkAnalytics/Test/scalafmtAll` plus `sparkAnalytics/testOnly` for CoauthorGraphSuite, ConfigSuite, LoadExportSuite, LoadManifestSuite and PipelineSuite: passed, 59 of 59.
2. Hardcoded-label demonstration:
   - Changed `val policy = cfg.graph.policyVersion` to `val policy = "coauthor-graph-v2"` in CoauthorGraph.scala and ran CoauthorGraphSuite. It failed: `[error] Failed: Total 10, Failed 1, Errors 0, Passed 9`, at CoauthorGraphSuite.scala:246 `assertEquals(e.policyVersion, label)`.
   - Restored the file from a backup and confirmed it with `cmp` (identical).
3. `sbt -batch check`: passed (output below).
4. The local end-to-end run (`java -cp`, local[2], no sbt, no cloud) twice, into graph-v2a and graph-v2b, against the same Phase 6 samples as agent-report-05 (hadoop run-da4c2d8a…, ER run-53a5ec0b…). Both exited 0. Script: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/8f4e122b-1c1d-4387-bc22-a756231bb8d7/scratchpad/e2e.sh
5. `python3 -I` check of the outputs: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/8f4e122b-1c1d-4387-bc22-a756231bb8d7/scratchpad/v2check.py
6. `sbt -batch packageJobs`: passed.
7. `sbt --client shutdown`, then confirmed: "no sbt JVM running".

TEST RESULTS:
`sbt check`, final lines (log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/8f4e122b-1c1d-4387-bc22-a756231bb8d7/scratchpad/check-v2.log):
```
[info] Passed: Total 221, Failed 0, Errors 0, Passed 221
[info] Passed: Total 221, Failed 0, Errors 0, Passed 221
[info] Passed: Total 189, Failed 0, Errors 0, Passed 189, Ignored 1
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[info] Passed: Total 119, Failed 0, Errors 0, Passed 119
[success] Total time: 403 s (0:06:43.0), completed Oct 28, 2026, 9:44:48 PM
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[success] Total time: 0 s, completed Oct 28, 2026, 9:44:48 PM
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Oct 28, 2026, 9:44:48 PM
```
- The log also shows `checkBuildPolicy: OK (13 projects; ...)`.
- Spark has 119 tests, up from 117 by the two new ones.

`sbt packageJobs`, Spark jar:
`[info] verifyJobJar: OK scholarchain-sparkAnalytics-0.1.0.jar (1204 entries; Scala runtime classes=0, EMR-supplied Scala module classes=0, all scala/=0, scholarchain/shaded/scala/=0, org/apache/spark/=0, org/apache/hadoop/=0)`

VALIDATION RESULTS:
- New `load-exports/_manifest.json` sha256: `f9121836cf5b4a1342ba0cba505f5e508681976322e896a16856f5d9da629dcb`. The previous value under v1 was `bf2f67a2…`.
  - The two runs, v2a and v2b, produced byte-identical manifests.
  - graph-analytics-manifest.json records the same value as `loadExport.manifestSha256` (`sha256:f9121836…`).
- Every load-export file's SHA-256 and line count match the manifest. Per-dataset totals equal both recordCount and parquetRecordCount.
- Graph-edge IDs are unique: graph-edges has 373 records and 373 distinct IDs. coauthor-edges has 175 records and 175 distinct IDs. Every COAUTHORED_WITH edge's sourceEvidence contains its own `coauthorEdgeId`.
- `coauthor-graph-v2` appears in:
  - `run-manifest.json` `parameters.graphPolicyVersion`
  - `graph-analytics-manifest.json`
  - `load-manifests/{neptune,dynamodb,s3-vectors,s3}.json`
  - the run report's `policy.graphPolicyVersion`
  - every graph-edges and coauthor-edges record, and every researcher-metrics record's `graphPolicyVersion`.
- No JSON file in the run directory contains `coauthor-graph-v1`.
- Compared with the earlier v1-labelled run (graph-a): the window edges and weights are identical, and 0 coauthor-edge IDs and 0 COAUTHORED_WITH graph-edge IDs are shared.

GRAPH COUNTS AND INVARIANTS (local run on the samples):
- Datasets: graph-nodes 206; graph-edges 373 (AUTHORED 47, COAUTHORED_WITH 175, PUBLISHED_IN 21, RESOLVES_TO 85, HAS_TOPIC 30, AFFILIATED_WITH 15); coauthor-edges 175; supporting-work-ids 183; researcher-metrics 80; semantic-summaries 220. These are the same as the v1 run.
- Windows:

| Window | Researchers | Coauthor edges | Max coreness |
|---|---|---|---|
| 1936-2026 | 41 | 88 | 11 |
| 2003-2014 | 25 | 18 | 4 |
| 2015-2026 | 14 | 69 | 11 |

- Integrity violations: 1 (RESEARCHER_WITHOUT_WINDOW_METRICS), as before.
- Driver: largest single materialization 32 rows, 334 rows at the driver in total, against maxDriverRows 2000.

OUTPUT PATHS AND RUN MANIFEST:
- Run directory: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/8f4e122b-1c1d-4387-bc22-a756231bb8d7/scratchpad/graph-v2a/run=run-160000858ab6809216181d67a3508e61ef13f1234af53d638b0a1d47839cd100. The second run is the same path under graph-v2b.
- The new run ID differs from the v1 run (`run-a8306ee7…`) because `graphPolicyVersion` is a run-manifest parameter and the config hash changed.
- Part-file SHA-256 values: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/8f4e122b-1c1d-4387-bc22-a756231bb8d7/scratchpad/hash-v2a.txt
- Logs: e2e-v2a.log, e2e-v2b.log, v2-test.log, v2-revert.log, check-v2.log and package-v2.log, all in /tmp/claude-1000/-home-daniel-Projects-ScholarChain/8f4e122b-1c1d-4387-bc22-a756231bb8d7/scratchpad/

ASSUMPTIONS:
- No run or load manifest has a "policy description" field, so I documented the v2 semantics in the config comment, which is part of the hashed config file, and in the `graphEdgeEvidence` doc comment. I did not add a new manifest field, because that would change the data contract storage reads.
- Tests that assert the production label use the literal `coauthor-graph-v2` on purpose. The new CoauthorGraphSuite test uses `coauthor-graph-v1` only as the comparison label.

RISKS:
- Nothing in code stops a configuration from naming `coauthor-graph-v1` while the code runs v2 rules. A guard would mean hardcoding a label list in code, which this work order forbids. The committed config is v2, and ConfigSuite pins it.
- Runtime queries in storage filter on `policyVersion` (`GraphQueries`, `InMemoryGraph`). Any storage, rag or service runtime configuration used against real Spark output must name `coauthor-graph-v2`, or it will find no COAUTHORED_WITH edges.
  - The storage test config `modules/storage/src/test/resources/scholarchain/storage/storage-config-v1.yaml` and the core example config `modules/core/src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml` still say v1.
  - Both are synthetic fixtures. I found no storage or core test that reads real Spark output, so none breaks. They now differ from what Spark produces; their owners may want to align them.
- The earlier v1 sample outputs under scratchpad/graph-a and graph-b are stale and should not be loaded.

MANUAL ACTION REQUIRED: none for this repair. The orchestrator may want to tell storage-engineer and domain-engineer that real Spark output is now labelled `coauthor-graph-v2`, for their example and runtime configurations.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none. No core or storage test consumes real Spark output with the old label. The only v1 occurrences outside Spark are in frozen ID-formula known answers (core StableIdContractSuite, Fixtures, stable-id-oracle.py, wire JSON), the core example config, and the storage test fixtures (StorageFixtures.Policy, storage-config-v1.yaml). All of these are synthetic inputs and stay valid.
NEXT GATE: Spark tests, sample run, output invariants, code review (re-check of finding 9b).
