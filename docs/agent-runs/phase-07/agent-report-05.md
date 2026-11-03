# Phase 07 agent report 05 (spark-engineer, repair loop 03), verbatim

STATUS: COMPLETE
OWNER: spark-engineer
WORK ORDER: Phase 7 repair loop 03. (A) Add a JSON Lines load export next to the Parquet export. (B) Fix the COAUTHORED_WITH graph-edge ID collision between windows. (C) Add tests, run a local end-to-end run, run `sbt check` and `sbt packageJobs`. All writes are under modules/spark/**. Nothing was committed.

Summary: all three parts are done and `sbt check` passes. One follow-up is needed in storage-engineer's code (first RISKS bullet): with the collision fix, storage's Neptune planner would reject every COAUTHORED_WITH edge when it runs in `GraphEdges` mode.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/spark/src/main/scala/scholarchain/spark/exports/LoadJson.scala: a generic row-to-JSON encoder over the `Rows.scala` case classes. It writes every field in declaration order, partition columns included. None is written as `null`, a Seq as an array, a Map as an object with keys sorted by `IdOrdering`, and ProvRow as a nested object. Int and Long are written with no decimal point. A Long beyond 2^53 is refused. NaN or infinite doubles are refused.
- /home/daniel/Projects/ScholarChain/modules/spark/src/main/scala/scholarchain/spark/exports/LoadExport.scala: the distributed writer, the stable file partitioner, a hashing output stream, and the `_manifest.json` generator.
- /home/daniel/Projects/ScholarChain/modules/spark/src/main/scala/scholarchain/spark/graph/GraphInvariants.scala: the invariant that graph-edge IDs are unique across the whole graph-edges dataset.
- /home/daniel/Projects/ScholarChain/modules/spark/src/test/scala/scholarchain/spark/exports/LoadExportSuite.scala (12 tests).
- /home/daniel/Projects/ScholarChain/modules/spark/src/test/scala/scholarchain/spark/fixtures/LoadExportFiles.scala: a reader that uses only java.util.zip and ujson. It includes a mirror of the key sets storage's `SparkExportRows` accepts, and of storage's provenance rebuild.

FILES MODIFIED (all under /home/daniel/Projects/ScholarChain/modules/spark/src/):
- main/.../exports/Exporter.scala: adds `writeWithLoadExport`, which writes Parquet and the load export from one persisted dataset. The Parquet count is read back from the written files. `write` itself is unchanged.
- main/.../exports/LoadManifests.scala: each dataset entry now has `loadFrom`, a `loadExport` block (path, manifest, format, schema version, counts) and a labeled `parquet` block. path-evidence keeps `loadFrom: parquet` and `loadExport: null`. The Neptune note now describes the new evidence. The s3 manifest lists `load-exports/_manifest.json`.
- main/.../graph/CoauthorGraph.scala: adds `graphEdgeEvidence`. The COAUTHORED_WITH evidence is now the canonical set of the representative works plus the window-scoped `coauthorEdgeId`.
- main/.../graph/Integrity.scala: adds the codes GRAPH_EDGE_ID_COLLISION, LOAD_EXPORT_NON_FINITE_DOUBLE, LOAD_EXPORT_UNREPRESENTABLE_INTEGER, LOAD_EXPORT_UNENCODABLE_VALUE, LOAD_EXPORT_COUNT_MISMATCH and LOAD_EXPORT_FILE_MISMATCH, plus `RunInvariantFailure`.
- main/.../pipeline/GraphAnalyticsPipeline.scala, in run order:
  - clears any stale load-export manifest;
  - checks that graph-edge IDs are unique;
  - writes the six datasets through `writeWithLoadExport`;
  - adds a `loadExport` block (with `manifestSha256`) to graph-analytics-manifest.json;
  - writes `_manifest.json` last, as the commit marker.
  - `guarded` turns a `RunInvariantFailure` into the run's `Left`, so the CLI exits 2. `RunSummary` gains `loadExports`.
- test/.../graph/CoauthorGraphSuite.scala: 2 new known-graph tests.
- test/.../pipeline/PipelineSuite.scala: 5 new end-to-end tests; `load-exports` added to the declared run-directory entries.
- test/.../exports/LoadManifestSuite.scala: 1 new test; call sites updated.
- test/.../runtime/DriverCollectionGuardSuite.scala: 1 new test, described under TEST RESULTS.

COMMANDS RUN (each sbt run was a single `sbt -batch` JVM, started only after `sbt --client shutdown`; the wrapper is /tmp/claude-1000/-home-daniel-Projects-ScholarChain/8f4e122b-1c1d-4387-bc22-a756231bb8d7/scratchpad/sbt1.sh):
- `sparkAnalytics/Test/compile`: first failed on an implicit forward reference, then succeeded after the fix.
- `sparkAnalytics/testOnly exports.* CoauthorGraphSuite DriverCollectionGuardSuite`: the first attempt failed to compile because `export` will be a Scala 3 keyword. I renamed the helper. The rerun passed 45 of 45.
- Revert-and-restore demonstration for B: replaced `graphEdgeEvidence(edgeId, representatives)` with `representatives`, ran CoauthorGraphSuite, then restored the file and confirmed it byte-for-byte with `cmp`.
- `sparkAnalytics/test`: 117 passed.
- Local end-to-end run (java -cp, local[2], no sbt, no cloud) run twice, into graph-a and graph-b, against the Phase 6 upstream samples (hadoop run-da4c2d8a…, ER run-53a5ec0b…). Both exited 0.
- First `sbt -batch check`: failed scalafmtCheck because PipelineSuite.scala was not formatted.
- `sbt -batch sparkAnalytics/scalafmtAll sparkAnalytics/Test/scalafmtAll`: succeeded.
- One small edit (clear the stale manifest before the collision check), then `sbt -batch check`: passed.
- `sbt -batch packageJobs`: succeeded.
- `sbt --client shutdown` at the end. No JVM is left running.
- Process note: early on, one `sbt --client shutdown` had not finished when the next sbt batch started, so two sbt JVMs may have overlapped for a few seconds. After that I used a wrapper that waits until no sbt JVM exists.

TEST RESULTS:
- Revert demonstration on the old formula (B):
  - `[error] Failed: Total 9, Failed 2, Errors 0, Passed 7`
  - "two windows sharing their representative works mint two graph-edge IDs" got two copies of the same ID, `edge-4d5221394bbf1a9ce030515326eecebffa1e2d2ff0c42f066ac95f7d61b5e1ea`.
  - "graph-edge IDs are unique across the whole graph…" failed at "17 window edges, 17 distinct graph-edge IDs".
  - Both pass on the fix.
- New tests by requirement:
  - JSONL encoding of all six datasets: exact key sets matching storage; every Rows.scala field present; partition columns present; explicit nulls; arrays; nested provenance; integers with no ".0"; doubles round-trip exactly (1/3, 1e-300, 2^53); map keys sorted whatever the HashMap order; newline and Unicode text kept on one line.
  - Integrity failures: NaN or infinite doubles and Longs beyond 2^53 are refused with their field path. The run fails before any file of that dataset is written. A count mismatch fails the run. An empty dataset writes no file.
  - Manifest: per-file counts, byte lengths and SHA-256 match the bytes on disk; the directory holds exactly the listed files.
  - Determinism: the same rows with shuffled input order and different input partitioning (2 or 5 partitions) give identical files, bytes, hashes and manifest. Lines are sorted, each key sits in the file its hash names, and a rewrite replaces rather than accumulates.
  - Pipeline end to end: every dataset's load export equals its Parquet records field for field. The records decode as valid core GraphNode, GraphEdge, CoauthorEdge and ResearcherMetrics under storage's rebuild rules. Graph-edge IDs are unique. Every COAUTHORED_WITH edge's evidence is works plus exactly its own `coauthorEdgeId`.
  - Driver-collection guard: it scans LoadExport, LoadJson, Exporter and GraphInvariants. It recognizes `rows`, `encoded`, `failures`, `keyed`, `sorted` and `written` as distributed. It catches a planted `written.collect()` and a planted `collisions.take(`. The existing whole-tree scan still finds zero offenders.
- `sbt check`, final lines:
```
[info] Passed: Total 211, Failed 0, Errors 0, Passed 211
[info] Passed: Total 211, Failed 0, Errors 0, Passed 211
[info] Passed: Total 109, Failed 0, Errors 0, Passed 109, Ignored 1
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130
[info] Passed: Total 117, Failed 0, Errors 0, Passed 117
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Oct 28, 2026, 7:06:19 PM
```
  The log also shows `checkBuildPolicy: OK (13 projects; …)`, and the whole check took 400 s.
- `sbt packageJobs`, Spark jar:
  `[info] verifyJobJar: OK scholarchain-sparkAnalytics-0.1.0.jar (1202 entries; Scala runtime classes=0, EMR-supplied Scala module classes=0, all scala/=0, scholarchain/shaded/scala/=0, org/apache/spark/=0, org/apache/hadoop/=0)`

VALIDATION RESULTS:
- The two end-to-end runs produced byte-identical `_manifest.json` files and identical SHA-256 for all 12 part files.
- An independent Python check confirmed, for every file: the SHA-256 matches; the decompressed line count matches the file's recordCount; every line parses as JSON; and the per-dataset total equals both recordCount and parquetRecordCount.
- The gzip header is `1f 8b 08 00 00000000 00 ff` (MTIME 0, no file name).

GRAPH COUNTS AND INVARIANTS (local run on the samples):
- Datasets: graph-nodes 206, graph-edges 373 (175 COAUTHORED_WITH, 373 distinct IDs), coauthor-edges 175, supporting-work-ids 183, researcher-metrics 80, semantic-summaries 220.
- Collision size under the old formula: the same 175 COAUTHORED_WITH rows would have had only 88 distinct IDs, with 174 rows sharing 87 IDs. With the fix, the pipeline's uniqueness invariant passes.
- Windows:

| Window | Researchers | Coauthor edges | Components | Largest component | Max coreness |
|---|---|---|---|---|---|
| 1936-2026 | 41 | 88 | 18 | 14 | 11 |
| 2003-2014 | 25 | 18 | 16 | 5 | 4 |
| 2015-2026 | 14 | 69 | 1 | 14 | 11 |

- Integrity violations: 1 (RESEARCHER_WITHOUT_WINDOW_METRICS).
- Driver materialization: the largest single materialization was 32 rows, 334 rows reached the driver in total, against maxDriverRows 2000. Load-export file entries reach the driver through `Bounded.take`, capped at outputPartitions.

OUTPUT PATHS AND RUN MANIFEST:
- Run directory (outside the repo): /tmp/claude-1000/-home-daniel-Projects-ScholarChain/8f4e122b-1c1d-4387-bc22-a756231bb8d7/scratchpad/graph-a/run=run-a8306ee78ae96e15ad2c0de1a3043b0b8ff2d4f0cd483a11d22ee1fdea46d201. The second run is the same path under graph-b.
- Load-export manifest: `load-exports/_manifest.json`, sha256 `bf2f67a29720f9669e033b7a1a255f869a8fe4c86868f59e8bebc9f86a57d960`. graph-analytics-manifest.json records the same value as `loadExport.manifestSha256`.
- Manifest contents:
  - `schemaVersion` graph-load-export-v1, `runId`, `format` jsonl-gzip, `pathsRelativeTo` runDirectory, `filePartitions` 2.
  - `fileAssignment` and `lineOrder` are stated as rules.
  - `datasets` is an object keyed by dataset name. Each entry has schemaVersion, path, parquetPath, sortKey, recordCount, parquetRecordCount, and files (path, recordCount, bytes, sha256 as lowercase hex).
- File SHA-256 values (two files per dataset):

| Dataset | Records | part-00000 | part-00001 |
|---|---|---|---|
| coauthor-edges | 88 / 87 | c707ebd5… | 09dcaf0b… |
| graph-edges | 190 / 183 | ae7d87c5… | 06cf2fc5… |
| graph-nodes | 115 / 91 | 20cc0d9c… | ad6356e4… |
| researcher-metrics | 41 / 39 | cd894715… | 71b88f60… |
| semantic-summaries | 110 / 110 | d710a6b6… | c9f5a360… |
| supporting-work-ids | 90 / 93 | c220881b… | 30aef575… |

  Full hashes are in /tmp/claude-1000/-home-daniel-Projects-ScholarChain/8f4e122b-1c1d-4387-bc22-a756231bb8d7/scratchpad/hash-a.txt.
- Logs, in /tmp/claude-1000/-home-daniel-Projects-ScholarChain/8f4e122b-1c1d-4387-bc22-a756231bb8d7/scratchpad/: check.log, package.log, test1.log, test2.log, revert.log, e2e-a.log, e2e-b.log. The run script is e2e.sh in the same folder.
- What I guarantee for determinism, given the same input rows and outputPartitions:
  - File names and the set of files: a record goes to part-NNNNN where NNNNN = (first 4 bytes of SHA-256 of the UTF-8 sort key, as an unsigned integer) mod N. An empty partition writes no file.
  - Line order within a file: ascending (sortKey, line) by code point.
  - Line bytes: fields in declaration order, map keys sorted.
  - Therefore the decompressed content and all counts are deterministic.
  - Compressed bytes and SHA-256 are identical on the same JDK and zlib build. A different JDK or zlib may compress differently.
  - Sort keys: nodeId; edgeId (graph-edges and coauthor-edges); `edgeId|workId`; `researcherId|start|end` with zero-padded years; chunkId.

ASSUMPTIONS:
- B is fixed in Spark only, with no core formula change. The `GraphEdgeId` formula is unchanged; a window-scoped core ID is now part of the evidence.
- Manifest format choices I made (storage has no manifest reader yet): `datasets` is an object keyed by name; paths are relative to the run directory; `sha256` is bare lowercase hex, not `sha256:`-prefixed; I added the extra fields `bytes`, `parquetRecordCount`, `parquetPath` and `sortKey`.
- I found no disagreement between storage's `SparkExportRows`/`RowSource` and the encoding spec. The exact key sets are mirrored and tested.
- A broken run-level invariant (edge-ID collision, unencodable value, count or file mismatch) fails the run with its code, rather than being written as a row to integrity-violations. The published contract itself would be broken, and no load-export manifest exists for a failed run.
- The end-to-end runs used the code before the last one-line ordering edit (clearing the stale manifest before the collision check). That edit has no effect on a successful run, and the final `sbt check` covers it.

RISKS:
- Action for storage-engineer: storage's `NeptuneLoadPlanner` in `CoauthorSource.GraphEdges` mode treats every COAUTHORED_WITH `sourceEvidence` entry as a representative work. With this fix, that list also holds the window-scoped `coauthor-…` ID, so in that mode every COAUTHORED_WITH edge would be rejected as MISSING_EVIDENCE ("representative works not loaded as Work vertices"). The planner needs to select `WorkId.isValid` entries, or drop `properties("coauthorEdgeId")`. `CoauthorEdges` mode is unaffected. The planner's doc comment about the collision is now stale.
- path-evidence, which the DynamoDB load manifest references, has no load export because it was outside this work order's six datasets. It is labeled `loadFrom: parquet`.
- Writing uses temp-then-rename per task. Speculative execution should stay off for this stage (Spark's default) to avoid rename races between two attempts writing identical content.
- On S3, rename is a copy, which costs extra at scale.
- Each load-exported dataset is shuffled once more (`repartitionAndSortWithinPartitions`). The Parquet count read-back adds one scan per dataset.

MANUAL ACTION REQUIRED: none for this repair. The orchestrator should route the Neptune planner change above to storage-engineer.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: Spark tests, sample run, output invariants, code review. Then a storage-engineer rerun to consume `load-exports/_manifest.json` and to fix the GraphEdges-mode evidence filter.
