# Phase 07 agent report 06 (storage-engineer, rerun after repair loop 01), verbatim

STATUS: BLOCKED-ON
OWNER: storage-engineer
WORK ORDER: Phase 7 storage-engineer rerun after repair loop 01 (docs/agent-runs/phase-07/prompt.md, agent-report.md, repair-01.md, agent-report-02..05.md).

## Summary
- **All 7 work-order items are done and `sbt check` passes** (exit 0; `markTestRun` touched `.claude/.last-test-run`).
- What was built: real SDK adapters for all four stores, config wiring, a verified Spark load-export reader, the GraphEdges-mode planner fix, and a real integration suite.
- **Why BLOCKED-ON:** two small items belong to other owners. Neither affects a gate item; both are needed only before the cloud phases. They are listed together under BLOCKED-ON EVIDENCE.
  - domain-engineer: the HTTP client pool and timeouts are not yet in a `core` config contract.
  - build-engineer: four new integration variable names need forwarding.
- I wrote only under `modules/storage/**`. No commit, no AWS call, nothing created in the cloud. No sbt JVM is left running: I shut the server down, waited until no JVM remained, then ran a single `sbt -batch check`.

## Checked against the real Spark output
I ran a one-off smoke against spark-engineer's actual local run in the scratchpad (`graph-a/run=run-a8306ee7…`). It was a temporary test, deleted afterwards.
- The manifest verified. Its sha256 is `bf2f67a29720f9669e033b7a1a255f869a8fe4c86868f59e8bebc9f86a57d960`, the value spark-engineer reported.
- **Both coauthor modes:** 206 vertices and 373 relationships (175 COAUTHORED_WITH), 0 rejects.
  - In GraphEdges mode the old planner would have rejected all 175 COAUTHORED_WITH edges.
- **Metrics:** 80 metric items and 640 ranking items, 0 rejects.
- **Real bug found and fixed:** Hadoop's local filesystem writes `.part-NNNNN.jsonl.gz.crc` sidecar files, which my unlisted-file check first refused. Now exactly the sidecar of a declared file is tolerated; any other unlisted file is still refused (tested).

## FILES CREATED
All paths are under /home/daniel/Projects/ScholarChain/modules/storage/src/.

Main code, in `main/scala/scholarchain/storage/`:
- `aws/AwsErrors.scala`: maps SDK exceptions to the StorageError taxonomy.
- `aws/AwsClients.scala`: `HttpClientBounds`, `AwsClientSpec`, and the client builders.
- `aws/SdkCodecs.scala`: AttributeValue and Document codecs, and the S3 checksum.
- `aws/S3ObjectStore.scala`
- `aws/AwsDynamoStore.scala`
- `aws/AwsVectorStore.scala`
- `aws/AwsNeptune.scala`: `AwsNeptuneBulkLoader` and `AwsCypherExecutor`.
- `aws/AwsStorage.scala`: SDK composition from config, plus `AwsClientSet`.
- `rows/SparkLoadExport.scala`: manifest parsing and verification, `ExportSource` (S3 or local), `VerifiedLoadExport`.
- `StorageComponents.scala`: SDK-free composition from `ScholarChainConfig`.

Tests, in `test/`:
- `scala/scholarchain/storage/aws/AwsErrorsSuite.scala` (8 tests)
- `scala/scholarchain/storage/aws/AwsAdaptersSuite.scala` (17 tests, using stub SDK clients)
- `scala/scholarchain/storage/rows/LoadExportFixture.scala`
- `scala/scholarchain/storage/rows/LoadExportSuite.scala` (12 tests)
- `scala/scholarchain/storage/StorageComponentsSuite.scala` (8 tests)
- `scala/scholarchain/storage/loaders/MetricEvidenceSuite.scala` (3 tests)
- `scala/scholarchain/storage/s3/ObjectStorePortSuite.scala` (2 tests)
- `resources/scholarchain/storage/storage-config-v1.yaml` (wiring fixture)

## FILES MODIFIED
Main code (same `main/scala/scholarchain/storage/` prefix):
- `s3/ObjectStore.scala`: adds `getBytes` to the port, `ObjectStore.retrying`, and failure injection plus foreign objects in the fake.
- `dynamodb/DynamoStore.scala`: `ReadPolicy` is now shared by the fake and the adapter; adds `DynamoTableNames.from(DynamoDbConfig)`.
- `dynamodb/Repositories.scala`: adds `QuerySessionRepository.fromConfig`.
- `common/Retry.scala`: adds `RetryPolicy.fromConfig`.
- `vectors/VectorModel.scala`: removes the storage `DistanceMetric` in favour of core `VectorDistanceMetric`; `VectorIndexCatalog.from(cfg)`.
- `vectors/VectorStore.scala`: adds `vectorBucketExists` to the port, plus `IndexProvisioning` and `VectorIndexes.ensure`.
- `vectors/VectorWriter.scala`: spec comparison by set; adds `VectorWriter.fromConfig` and `VectorReader.fromConfig`.
- `neptune/NeptuneBulkLoad.scala`: removes the storage `LoadParallelism`; `NeptuneLoader(…, neptune: NeptuneConfig, region)`.
- `neptune/NeptuneLoadPlanner.scala`: the GraphEdges fix and its doc comment.
- `loaders/MetricsLoader.scala`: `metricRecordId` on items, verified on read; `RankedResearcher.metricRecordId`; `load(…, StorageRuntimeConfig)`.
- `limits/ServiceLimits.scala`: notes the SDK cross-check.

Tests:
- `StorageFixtures.scala`: `neptuneConfig`; the COAUTHORED_WITH graph-edge in Spark's new evidence shape; legacy and custom evidence builders.
- `neptune/NeptuneLoadSuite.scala`, `vectors/VectorSuite.scala`, `loaders/LoadersSuite.scala`: updated for the new signatures.
- `integration/IntegrationProfile.scala`, `integration/AwsStorageIntegrationSuite.scala`, `integration/IntegrationGateSuite.scala`: rewritten.

## COMMANDS RUN
- `javap` and `jar tf` on the 2.57.6 jars in the coursier cache, to read client, model and exception signatures, constraint traits and enum constants.
- `sbt --client storage/compile` and `storage/Test/compile`, several times, through the format-hook server only (never a second JVM). Compile errors fixed: one unused import, one value-discard.
- `sbt --client storage/test`, run 1: 1 failure. The unsafe-path case also produced a derived count mismatch, so I now skip the file-sum check when a file entry was rejected. The rerun passed.
- Mutation run, `sbt --client "storage/testOnly …"`. I applied four deliberate breaks:
  - the GraphEdges work filter;
  - the sha256 check;
  - the ConditionalCheckFailed mapping;
  - the configured QuerySession TTL.
  - Result: `[error] Failed: Total 67, Failed 10, Errors 0, Passed 57`. Each break was caught.
  - I restored all four files from backups and confirmed them identical with `cmp`.
- `sbt --client storageIntegration` with the opt-in variables unset: `[info] Passed: Total 4, Failed 0, Errors 0, Passed 0, Skipped 4, Ignored 15`. Only the 4 tagged tests were selected, and all 4 were skipped.
- Temporary smoke test against the real Spark export (results above). The file was deleted.
- `sbt --client "storage/scalafmtAll"`, then `"storage/scalafmtCheckAll; storage/test"`: `[info] Passed: Total 163, Failed 0, Errors 0, Passed 163, Ignored 1`.
- `sbt --client shutdown`, waited until no JVM remained, then `sbt -batch check`.

Not run:
- A shell check of whether the IT variables are set. The guard blocked an `env` dump and the permission system denied a `printenv` loop. I did not retry either.

## TEST RESULTS
`sbt -batch check` final lines, verbatim (ANSI colour codes removed). Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/8f4e122b-1c1d-4387-bc22-a756231bb8d7/scratchpad/check-final.log
```
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[info] Passed: Total 117, Failed 0, Errors 0, Passed 117
[success] Total time: 398 s (0:06:38.0), completed Oct 28, 2026, 7:50:54 PM
...RejectRecordUnicodeContractSuite finished: 0 failed, 0 ignored, 3 total
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[success] Total time: 0 s, completed Oct 28, 2026, 7:50:55 PM
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Oct 28, 2026, 7:50:55 PM
```
- Earlier lines in the same run: `markTestAttempt: touched …`, `checkBuildPolicy: OK (13 projects; …)`.
- Module summaries: core 211/211 (twice), **storage `Passed: Total 163, Failed 0, Errors 0, Passed 163, Ignored 1`**, then 130, 101, 135, 117 and 3. Exit 0.
- The AWS suite was excluded from check: `AwsStorageIntegrationSuite finished: 0 failed, 1 ignored, 0 total`.
- Storage tests: 163, up from 111 in the first run.

## VALIDATION RESULTS (gate)
- **Long text is not in vector metadata:** unchanged. The adapter test also asserts that the PutVectors metadata Document round-trips to the compact wire metadata and has no `text` key.
- **Neptune IDs equal Spark IDs:** unchanged. On the real export, both modes plan with no regenerated IDs.
- **COAUTHORED_WITH traceable to work evidence:**
  - GraphEdges mode now selects works by `WorkId.isValid`, and requires the only non-work entry to equal the row's `coauthorEdgeId`. That ID resolves to the supporting-work list.
  - These evidence shapes are rejected as MISSING_EVIDENCE (tested): legacy works-only, a foreign coauthor ID, extra entries, no works.
- **DynamoDB keys serve the stated access patterns:** unchanged. The adapter tests assert that the GSI and prefix queries are what the SDK sends.
- **Loaders are idempotent:** evidence below.
- **AWS tests bounded and separately enabled:** tagged `AwsIntegration`, excluded from check, and opt-in by variable. Bounds are enforced before each write, and cleanup only removes what the run recorded.

## IDEMPOTENCY AND BOUNDS EVIDENCE
**S3 adapter:**
- Sends `If-None-Match: *` plus `x-amz-checksum-sha256` (base64 of the recorded hash), so S3 itself rejects mismatched bytes.
- A 412 makes it HEAD the object and compare `sc-content-hash`: the same hash gives AlreadyPresent, a different one gives Conflict. One PUT is ever accepted (stub test).
- Throttled (503 SlowDown) is retried, then the 412 resolves to AlreadyPresent.
- Reads are refused from Content-Length before the body when larger than the bound; the stream is aborted.
- `get` refuses an object with no provenance metadata.

**DynamoDB adapter:**
- Puts carry `attribute_not_exists(#pk)` and placeholder names only; there is no empty value map.
- A ConditionalCheckFailed followed by a consistent GetItem gives Unchanged or Conflict.
- A HEAD transition sends `#v = :expected` with `:expected = 1` and the new version 2. A lost race is CONDITION_FAILED, and an illegal transition sends nothing.
- `WritePolicy` and `ReadPolicy` run before any request, so an immutable table refuses VersionEquals locally.
- A logical table with no physical name is NOT_FOUND before any request.

**Retry parity:**
- SDK retries are disabled on every client (`AwsRetryStrategy.doNotRetry()`; the client test asserts `maxAttempts == 1`).
- The storage Retrier retried mapped ProvisionedThroughputExceeded and InternalServerError (3 attempts), and stopped after 1 call on ConditionalCheckFailed.

**Load export:**
- A run is refused as a whole on any of: missing or malformed manifest, wrong schema/format/pathsRelativeTo, run mismatch, missing dataset, a sha256, byte or record-count mismatch, missing file, unlisted file, unsafe path, a file sum not equal to recordCount, or parquetRecordCount not equal to recordCount. Each case is tested, including a same-length tampered file and a rewritten file with an updated hash but one extra record.
- maxRecords is checked against the declared counts before any part file is read (test: only `_manifest.json` was read).
- Rows are served from the verified in-memory bytes, so nothing can change between verification and load.
- Plans built from the export equal plans built from in-memory rows (same `planHash`, both modes, both local and S3 sources).

**Metric evidence:** metric and rank items carry `metricRecordId` = `ResearcherMetrics.metricRecordId`. A tampered metric item is Corrupt on read, and a rank item without a valid ID fails the top-k read.

**Bounds:**
- Neptune queries: client-side `apiCallTimeout` and `apiCallAttemptTimeout` equal the request budget (from `neptune.queryTimeoutMs`). A server TimeLimitExceeded is TIMEOUT and is not retried (1 call).
- QueryVectors: topK ≤ 100 is checked locally, and more hits than topK is Corrupt.
- PutVectors: ≤ 500 vectors with distinct keys, checked locally.
- The integration suite caps resources before each write: 20 objects, 50 items, 20 vectors. Each test checks the 300 s suite budget, and SDK calls time out at 30 s.

**Load results:** in-memory and stub runs only. The real-Spark-output smoke is described above. No cloud load was run.

## Schemas, keys and indexes (only what changed)
**DynamoDB:**
- Tables and keys are unchanged. Physical names come from `dynamodb.tables`.
- ResearcherMetricCache metric and rank items gain the `metricRecordId` attribute (`metric-<hex64>`).
- RankedResearcher gains a `metricRecordId` field.

**S3 layout:** unchanged. Load-export input is read from `<graphBucket>/graph/<stage>/run=<runId>/load-exports/` through `getBytes`.

**Vector indexes:**
- The spec is (name, `s3Vectors.dimension`, `s3Vectors.distanceMetric`, non-filterable keys `metricVersion`, `summaryVersion`, `textHash`, `textRef`). The data type is float32.
- `VectorIndexes.ensure` behaves as follows:
  - the vector bucket is always describe-only;
  - deployed runs use DescribeOnly, where a missing index is NOT_FOUND and must come from Terraform;
  - CreateIfMissing is for local runs and fakes only;
  - a different spec is a CONFLICT.
- Metadata fields are unchanged.

**Neptune:** the bulk-load request uses role `neptune.bulkLoadRoleArn`, `neptune.loadParallelism` and Region `application.region`, with `format opencypher`, failOnError TRUE, updateSingleCardinalityProperties FALSE, queueRequest TRUE, and the dependencies list. Queries go to `neptune.readerEndpoint` only.

## Batch sizes and retry policy
- **Batches:**
  - PutVectors uses `s3Vectors.putBatchSize` (test: 7 gives batches 7/7/1), capped at 500 and a 4 MiB budget.
  - GetVectors 100 keys; QueryVectors topK ≤ `s3Vectors.maxTopK` (test: 9).
  - Neptune CSV rows per file: `storageRuntime.neptune.csvRowsPerFile`. Ranking depth and the top-k bound: `storageRuntime.metrics.rankingDepth`. Load bound: `storageRuntime.load.maxRecords`.
- **Retry:** `storageRuntime.retry` through `RetryPolicy.fromConfig`. The test checks 3 attempts with 19 ms and 39 ms waits (base 20, cap 80, jitter 0.999). Object-store calls are now retried with the same policy.

## Service limits with sources
- All numeric limits are still `verified=false` (no documentation tool). The source URLs are unchanged in `ServiceLimits.scala`; recorded 2026-10-28.
- **What the 2.57.6 jars can and cannot confirm** (checked with `javap -v` and `jar tf`):
  - The four model packages carry no length, range or count constraint traits, and there is no service model JSON. So no numeric limit can be confirmed from the SDK.
  - Confirmed from SDK enum constants, and asserted in tests:
    - S3 Vectors `cosine`/`euclidean` and `float32`;
    - Neptune `LOW`/`MEDIUM`/`HIGH`/`OVERSUBSCRIBE` and `opencypher`.
  - `ExecuteOpenCypherQueryRequest` has only `openCypherQuery` and `parameters`, so there is no per-query server timeout field.
- **Self-imposed bounds (not service limits):**
  - `S3ObjectStore.MaxObjectBytesCap` 512 MiB;
  - `SparkLoadExport.MaxCompressedBytesCap` 1 GiB, `MaxDecompressedBytesPerFile` 8 GiB, `MaxManifestBytes` 4 MiB;
  - `HttpClientBounds` caps: 200 connections, connect 30 s, socket 300 s, acquisition 60 s, TTL 1 h, call 300 s.

## Cleanup procedures
- Unchanged from the first report: production code never deletes data, and nothing in main code issues S3, DynamoDB or index deletes.
- The only delete paths are in the integration suite's `SdkScopedCleanup` (test scope):
  - DeleteObject only for recorded keys containing `it-<scope>`;
  - DeleteItem only for recorded `storage-it/it-<scope>` artifact items;
  - DeleteVectors only for recorded keys in an `it-*` index.
- The suite creates no bucket, table or index.

## What changed since the first report
1. Real adapters for S3, DynamoDB, S3 Vectors and Neptune (loader and openCypher reader). SDK exceptions map onto StorageError, tested with in-process exception instances and stub clients.
2. `core` config is wired everywhere: `StorageComponents` and `AwsStorage`. The storage-local `LoadParallelism` and `DistanceMetric` are removed.
3. The Spark load export is consumed and verified.
4. The GraphEdges evidence filter is fixed, with the doc comment updated.
5. `IntegrationGateSuite` no longer expects "BLOCKED-ON build-engineer". It now proves the profile wires to the real adapters, built offline with anonymous credentials.
6. `MetricRecordId` is stored and verified.
7. ObjectStore gains `getBytes` and a retry decorator.

## ASSUMPTIONS
- HTTP client bounds are passed in by the caller until a `core` contract exists (BLOCKED-ON item 1).
- The integration suite expects these Terraform-provisioned targets:
  - an S3 bucket;
  - an ArtifactRegistry-shaped table (keys `artifactName`/`version`);
  - a vector bucket plus an `it-*-vN` index (dimension 4, cosine, the four non-filterable keys);
  - optionally, a Neptune reader reachable from the runner.
- One Neptune cluster holds one graph run (unchanged). Deployed graphs use CoauthorEdges mode, because the runtime reader addresses `coauthor-<hex>` IDs.

## RISKS
- **Hook incident (factory-engineer or human), reproduced 3 times this run.** A Write of a new `.scala` file was left on disk as a 1-byte file (twice), or with its first byte replaced by a newline (once, during two parallel Writes). Affected: `MetricEvidenceSuite.scala`, `ObjectStorePortSuite.scala`, and a temporary file.
  - The `format-scala.sh` PostToolUse hook is the suspect.
  - I re-wrote each file, checked every storage file starts with `package`, and stopped writing in parallel.
  - Neither the hook nor the floor was changed.
- No numeric service limit is verified. Re-read the cited pages before Phases 12–14.
- S3 HEAD 404 cannot tell "no such bucket" from "no such key", so `head` returns None for both. `get` does tell them apart.
- QueryVectors continuation tokens are not followed; results are capped at topK.

## MANUAL ACTION REQUIRED
1. The bounded AWS integration suite was **not run against AWS** (deferred to the cloud phases).
   - Enable it with `SCHOLARCHAIN_STORAGE_IT=1`, `_PROFILE` and `_REGION`.
   - Targets, each optional and skipped when unset: `_BUCKET`, `_TABLE`, `_VECTOR_BUCKET` together with `_VECTOR_INDEX`, and `_NEPTUNE_READER`.
   - Run with `sbt storageIntegration` once the Terraform resources exist.
2. infra-engineer (Phase 12) additions to the IAM requirements in my first report:
   - **Loader role:** `s3vectors:GetVectorBucket`, `GetIndex`, `GetVectors`, `PutVectors`. S3 `GetObject` and `ListBucket` on `graph/*/run=*/load-exports/*`. `neptune-db:StartLoaderJob` and `GetLoaderJobStatus`.
   - **Runtime role:** `neptune-db:ReadDataViaQuery` on the reader only, and `s3vectors:QueryVectors`.
   - **Cluster parameter group:** `neptune_query_timeout` ≤ `neptune.queryTimeoutMs`.
   - The integration resources listed under ASSUMPTIONS.
3. The hook incident above, for factory-engineer or the human.

## BLOCKED-ON OWNER
domain-engineer, build-engineer. Both are non-blocking for the gate items and can be routed in parallel.

## BLOCKED-ON EVIDENCE
1. **domain-engineer:** a `storageRuntime.http` configuration contract so the Apache client pool and SDK timeouts come from configuration (the work order asks for "bounded pool and timeouts from configuration").
   - `maxConnections` Int 1..200
   - `connectionTimeoutMs` Int 1..30000
   - `socketTimeoutMs` Int 1..300000
   - `connectionAcquisitionTimeoutMs` Int 1..60000
   - `connectionTimeToLiveMs` Long 1..3600000
   - `apiCallTimeoutMs` Int 1..300000
   - `apiCallAttemptTimeoutMs` Int with 1 ≤ attempt ≤ apiCallTimeoutMs
   - Storage then calls `HttpClientBounds.of(...)` from it (`modules/storage/src/main/scala/scholarchain/storage/aws/AwsClients.scala`). Until then the caller passes validated values.
2. **build-engineer:** add `SCHOLARCHAIN_STORAGE_IT_TABLE`, `SCHOLARCHAIN_STORAGE_IT_VECTOR_BUCKET`, `SCHOLARCHAIN_STORAGE_IT_VECTOR_INDEX` and `SCHOLARCHAIN_STORAGE_IT_NEPTUNE_READER` to `storageIntegrationEnv` in `build.sbt`, and to the environment-input header.
   - The authoritative list is `IntegrationProfile.AllVars` in `modules/storage/src/test/scala/scholarchain/storage/integration/IntegrationProfile.scala`.
   - Today the forked JVM sees them only because it inherits sbt's own environment, which is not the documented interface.

NEXT GATE: contract tests and bounded load test, code review. After that: route the two items above, then code-reviewer reviews schema and failure handling.
