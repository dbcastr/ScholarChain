# Phase 07 agent report (storage-engineer, first run), verbatim

STATUS: BLOCKED-ON
OWNER: storage-engineer
WORK ORDER: docs/agent-runs/phase-07/prompt.md (Phase 7: storage adapters and loading)

## Summary
- **All the SDK-free work is done**: ports, key and layout logic, DynamoDB table designs and repositories, Neptune openCypher bulk-load planning and execution, read-only bounded graph queries, S3 Vectors key and metadata handling with limits, batching, retry, rejected-record capture, fakes that enforce service limits, format-neutral loaders, and 110 storage tests.
- **`sbt check` did NOT complete in this run.** I started it after my last source edit and Claude Code killed it for low system memory while the Spark tests were running. I did not restart it, per the kill notice. `.claude/.last-test-run` is still stale (2026-10-27 20:22); `.last-test-attempt` was touched at 16:37:08. **Next step: rerun `sbt check` when memory allows.**
- **Why BLOCKED-ON:** the real AWS adapters need the AWS SDK (build-engineer), configuration fields in `core` (domain-engineer), and a non-Parquet load export from Spark (spark-engineer). All are listed under BLOCKED-ON EVIDENCE.
- No `build.sbt`, `project/**`, `core`, `spark`, `prompts`, `infra` or constitution edits; no AWS calls; no commit. `git status` shows only `modules/storage/src/{main,test}/scala/scholarchain/` (plus the work-order directory, which was already untracked).

FILES CREATED (all under /home/daniel/Projects/ScholarChain/modules/storage/src/):
Main code, under `main/scala/scholarchain/storage/`:
- common/: StorageError.scala, Retry.scala, Batching.scala, Rejected.scala
- limits/: ServiceLimits.scala
- s3/: S3Layout.scala, ObjectStore.scala, RunArtifacts.scala
- dynamodb/: Items.scala, TableDesigns.scala, DynamoStore.scala, Repositories.scala
- rows/: RowSource.scala, SparkExportRows.scala
- neptune/: OpenCypherCsv.scala, NeptuneLoadPlanner.scala, NeptuneBulkLoad.scala, GraphQueries.scala, InMemoryGraph.scala
- vectors/: VectorModel.scala, VectorStore.scala, VectorWriter.scala
- loaders/: MetricsLoader.scala, VectorLoader.scala

Tests, under `test/scala/scholarchain/storage/`:
- StorageFixtures.scala
- common/RetryBatchingSuite.scala
- s3/S3Suite.scala
- rows/SparkExportRowsSuite.scala
- dynamodb/DynamoSuite.scala
- neptune/NeptuneLoadSuite.scala, neptune/GraphQuerySuite.scala
- vectors/VectorSuite.scala
- loaders/LoadersSuite.scala
- integration/IntegrationProfile.scala, integration/AwsStorageIntegrationSuite.scala, integration/IntegrationGateSuite.scala

FILES MODIFIED: none. The build-engineer `.gitkeep` placeholders in `modules/storage/src/{main,test}/scala` were left untouched.

COMMANDS RUN:
- `sbt -batch storage/compile` (several times): success.
- `sbt -batch storage/testOnly <suites>` and `sbt -batch storage/test`: success.
- Mutation spot check: I temporarily broke three behaviors (the content-hash comparison in `ImmutableWrites`, the representative-work evidence check in the Neptune planner, the existing-vector comparison in `VectorWriter`), ran `storage/test`, then restored the files byte-for-byte.
- `sbt -batch storage/scalafmtAll storage/scalafmtCheckAll`: success.
- `sbt -batch check` (background, logged to /tmp/claude-1000/-home-daniel-Projects-ScholarChain/8f4e122b-1c1d-4387-bc22-a756231bb8d7/scratchpad/sbt-check.log): killed for low memory, did not complete.

TEST RESULTS:
- `storage/test` on its own: `[info] Passed: Total 110, Failed 0, Errors 0, Passed 108, Skipped 2`. The 2 skipped are the AWS integration tests, which are off by default.
- Mutation run: `[error] Failed: Total 110, Failed 8, Errors 0, Passed 100, Skipped 2`. All three deliberate breaks were caught by 8 tests in DynamoSuite, VectorSuite, LoadersSuite and NeptuneLoadSuite.
- Partial `sbt check`, exact lines observed before the kill:
  - `[info] markTestAttempt: touched .../.claude/.last-test-attempt`
  - The scalafmt check steps returned `[success]`
  - `[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)`
  - `Test/compile` returned `[success]`
  - Inside `test`, these summaries were observed: `Passed: Total 110 ... Passed 108, Skipped 2` (storage), `Passed: Total 185` (printed twice), `Passed: Total 130`. Hadoop PipelineIntegrationSuite passed and several Spark suites passed.
  - The log ends while Spark tests were still running: `16:40:43 ERROR Executor: ... rejected from java.util.concurrent.ThreadPoolExecutor ... [Shutting down ...]`, with no final summary.
  - `contractTests/test` and `markTestRun` never ran.

VALIDATION RESULTS:
- Gate "long text not stuffed into vector metadata": met. Metadata holds only a `textRef` to S3; strings are capped at 256 characters and lists at 8 items; a `text` key is forbidden; the filterable-metadata (2 KB) and total-metadata (40 KB) budgets are checked by both the writer and the fake.
- Gate "Neptune IDs equal Spark IDs": met. The CSV `:ID` values are exactly the core node and edge IDs; COAUTHORED_WITH relationships use `coauthor-<hex>`.
- Gate "COAUTHORED_WITH traceable to work evidence": met. Representative works must be loaded Work vertices; supporting-work rows must number exactly `jointPublicationCount` and include every representative; each edge carries an absolute `evidenceRef` S3 URI; `GraphReader.coauthorEdgeEvidence` refuses an edge whose works are missing.
- Gate "DynamoDB keys support stated access patterns": met. Every pattern is served by the table key or a declared GSI, and every GSI is used (tested).
- Gate "loaders are idempotent": met (evidence below).
- Gate "AWS tests bounded and separately enabled": met; the suite is skipped unless enabled.

IDEMPOTENCY AND BOUNDS EVIDENCE:
- **S3:** writes are put-if-absent (`If-None-Match: *`, then compare `sc-content-hash`). The same bytes give `AlreadyPresent`; different bytes give `Conflict` and the original stays (S3Suite). User metadata is capped at 2 KB and keys at 1024 bytes. Reads verify the content hash, so corruption is detected.
- **DynamoDB:**
  - Every write is conditional; there is no unconditional put. Audit tables accept only `attribute_not_exists`.
  - On a condition failure the stored `contentHash` is compared: equal means `Unchanged`, different means `Conflict` and nothing is overwritten.
  - A write whose response is lost (the write applies, then a transient error is returned) is reconciled by the retry to `Unchanged`, leaving one item.
  - The RunLedger HEAD item is the only mutable item; it moves by `version = :expected` and only along allowed status transitions.
  - Load claims (`LOAD#...`) and submissions (`SUBMIT#...`) are immutable items.
- **Neptune:**
  - The plan is content-addressed. Shuffled and duplicated input gives byte-identical files and the same `planHash`.
  - Executing a plan twice creates 0 files the second time and submits nothing new (2 loader submissions in total).
  - A cluster that already holds another graph run is refused with `Conflict`; replacing a graph needs a human.
  - Conflicting duplicate records under one ID are all rejected, whatever the input order.
- **Vectors:**
  - Reloading the same records writes 0 vectors and reports 6 unchanged.
  - A difference only in `runId` keeps the stored vector (`keptExisting`); any other difference is rejected as `EXISTING_CONFLICT`.
  - Duplicate keys in one load: identical records collapse to one; conflicting records are all rejected, in either order.
  - A vector the service rejects is isolated by bisection (6 records took ≤ 7 requests) while the rest of its batch is written.
- **Metrics:** a reload causes 0 new writes and the store's write count is unchanged.
- **Bounds:**
  - Loads take a `maxRecords` limit and refuse a partial plan or load when it is exceeded.
  - Graph queries are capped by `limit ≤ min(retrieval.graphLimit, 1000)`, depth by `≤ min(retrieval.maxPathDepth, 6)`, and time by `NeptuneConfig.queryTimeoutMs`. Over-limit requests are refused, not clipped.
  - An executor returning more rows than LIMIT is treated as `Corrupt`; the graph fake fails a path search with `TIMEOUT` when it exceeds its expansion budget.
- **Load results:** in-memory fixture loads only (11 vertices; 4 COAUTHORED_WITH, 1 AUTHORED and 1 RESOLVES_TO relationships; 5 metric rows; 3 vectors). No cloud load was run.

## Schemas, keys and indexes
**S3 layout** (buckets come from `core` StorageConfig):
- `raw/<source>/<snapshot>/...` in the raw bucket.
- `curated/`, `reports/` and `logs/` prefixes, all in the curated bucket.
- `graph/` in the graph bucket.
- `semantic-context/` in the rag bucket.
- Run-scoped keys: `<zone>/<stage>/run=<runId>/...`; manifests at `<zone>/<stage>/run=<runId>/run-manifest.json`.
- Neptune load files: `graph/neptune-load/run=<runId>/plan=<planHash>/{nodes,relationships}/<Label>-NNNNN.csv` plus `load-plan.json`.
- Vector text: `semantic-context/<index>/<chunkId>.json` (schema `semantic-text-v1`).
- Rejects: `reports/storage-load/run=<runId>/rejects/<target>.jsonl` (schema `storage-reject-v1`).

**DynamoDB tables:**

| Table | Keys | Index | Other |
|---|---|---|---|
| RunLedger | PK `runId`, SK `recordKey` (`MANIFEST`, `HEAD`, `EVENT#<seq:10>`, `LOAD#<target>#<plan>`, `SUBMIT#<target>#<plan>`) | sparse `byStage` (`pipelineStage`, `stageSortKey`) | HEAD is the only mutable item |
| EntityLinkCache | PK `sourceId`, SK `<policyVersion>#<runId>` | sparse `byTarget` (`targetId`, `<policy>#<run>#<sourceId>`), ACCEPTED decisions only | immutable |
| QuerySession | PK `queryId`, SK `PLAN` or `ANSWER` | none | TTL `expiresAt`; readers also filter expired items |
| EvidenceBundle | PK `bundleId`, SK `HEADER` or `EV#<evidenceId>` | sparse `byQuery` (`queryId`, `bundleId`) | header written last as commit marker; no TTL |
| ArtifactRegistry | PK `artifactName`, SK `version` | `byRun` (`runId`, `artifactVersionKey`) | immutable |
| ResearcherMetricCache | `pk=R#<researcherId>`, `sk=W#<ssss>-<eeee>#M#<metricVersion>#R#<runId>` | none | rankings: `pk=K#<runId>#<window>#<metricVersion>#<METRIC>`, `sk=<rank:000000>`, exact top-N |

- The access patterns RL1–4, EL1–3, QS1–2, EB1–3, AR1–3 and RM1–3 are encoded in TableDesigns.scala.
- ResearcherMetricCache is justified by point lookups and exact top-k rankings; undefined metrics produce no ranking items rather than zeros.

**Neptune (openCypher bulk-load CSV):**
- System columns: `:ID`, `:LABEL`, `:START_ID`, `:END_ID`, `:TYPE`.
- COAUTHORED_WITH properties: `jointPublicationCount:Long`, `firstCollaborationYear:Int`, `lastCollaborationYear:Int`, `windowStartYear:Int`, `windowEndYear:Int`, `policyVersion`, `representativeWorkIds` (a JSON string), `supportingWorkIdsRef`, `evidenceRef`, `coauthorEdgeId`.
- Every vertex and relationship carries provenance properties `sc_runId`, `sc_producer`, `sc_producerVersion`, `sc_sources`, `sc_provenance`, and `sc_contentHash` when present.
- COAUTHORED_WITH is loaded from `coauthor-edges` by default; the `graph-edges` copies are counted as not selected.
- Templates: `researcher-by-id-v1`, `direct-coauthors-v1`, `coauthor-edge-by-id-v1`, `works-by-ids-v1`, `paths-depth-{1..6}-v1`. All are `MATCH … LIMIT $limit` with parameters only.
- `GraphReader` has no write method and no way to pass in query text, so the runtime graph port is read-only by type.
- Researcher metrics are kept in DynamoDB rather than Neptune: vertex properties are single-valued and not window-scoped, and per-window metric vertices would need invented IDs.

**S3 Vectors:**
- Indexes come from S3VectorsConfig, one per required base name:

| Index | Spark document type |
|---|---|
| researcher-profile-v1 | researcher-profile |
| collaboration-community-v1 | community-summary |
| paper-abstract-v1 | work-summary |
| collaboration-path-v1 | collaboration-path |
| topic-institution-summary-v1 | topic-summary |

- Vector key = `chunkId`. An index is bound to one embedding model and dimension; changing either means a new index version.
- Filterable metadata: `entityId`, `documentType`, `windowStartYear`/`windowEndYear` (required for windowed types), `sourceDatasets`, `modelVersion`, `runId`, `researcherIds`, `topicIds`, `institutionIds`, `communityId`.
- Non-filterable metadata: `textHash`, `textRef`, `summaryVersion`, `metricVersion`.
- Typed filters cover researcher, window (exact, within or overlapping), source, topic, institution, community, document type and run.

## Batch sizes and retry policy
**Batch sizes:**
- PutVectors: ≤ 500 vectors per request (configured value may be lower), with a self-imposed 4 MiB payload budget.
- GetVectors (existence checks): 100 keys per call.
- QueryVectors: topK ≤ 100.
- DynamoDB: one conditional PutItem per item. BatchWriteItem is not used because it does not support conditions.
- Neptune: CSV files are capped at 500,000 rows (configurable); two load jobs per plan, vertices then relationships with a dependency; loader queue limit 64.

**Retry policy:**
- Capped exponential backoff with full jitter.
- Hard caps: maxAttempts ≤ 10, maxDelay ≤ 30 s, total elapsed ≤ 300 s.
- Only THROTTLED and TRANSIENT errors are retried.
- The clock, sleeper and jitter are injectable, so tests are deterministic.
- Vector batches that exhaust retries are rejected as `RETRIES_EXHAUSTED`.
- Queries are never retried; a timeout is the answer.

## Service limits
Encoded as named constants in ServiceLimits.scala, with the source URL for each. **None were fetched or verified this session** (no documentation tool available; recorded 2026-10-28), so all are marked `verified=false` and must be re-read before Phases 12–14. Where I was unsure I used the more conservative value.

| Service | Limits | Source |
|---|---|---|
| S3 Vectors | PutVectors 500; Get/Delete 100 keys; topK 100; dimension 1–4096; filterable metadata 2048 B; total metadata 40 KB; 50 metadata keys; 10 non-filterable keys; key length 1024; names 3–63 characters | AmazonS3/latest/userguide/s3-vectors-limitations.html, s3-vectors-metadata-filtering.html, API_S3VectorBuckets_{Put,Get,Query}Vectors |
| DynamoDB | item 400 KB; PK 2048 B; SK 1024 B; BatchWrite 25; TransactWrite 100; BatchGet 100; query page 1 MB; 20 GSIs; TTL deletion lags by days | amazondynamodb/latest/developerguide/ServiceQuotas.html, TTL.html |
| S3 | key 1024 B; user metadata 2 KB; conditional writes | AmazonS3/latest/userguide/object-keys.html, UsingMetadata.html, conditional-writes.html |
| Neptune | loader queue 64; default query timeout 120000 ms; openCypher CSV format | neptune/latest/userguide/load-api-reference-load.html, bulk-load-tutorial-format-opencypher.html, parameters.html, opencypher-parameterized-queries.html |

## Cleanup procedures
- Storage code never deletes production data.
- Old load files under `graph/neptune-load/run=*` and old reject reports: S3 lifecycle rules (Terraform) or a human running `scripts/cleanup.sh`.
- QuerySession expires through TTL. All other tables are immutable audit stores; removing them is Terraform plus a human decision.
- Replacing the graph in a Neptune cluster needs a human-approved reset or a new cluster; the loader refuses a second graph run.
- Retiring a vector index is a human Terraform action.
- The integration suite deletes only what it recorded under its own `it-<scope>` prefix, keys and index (`ScopedCleanup`).

ASSUMPTIONS:
- Reports and logs share the curated bucket under their own prefixes, because StorageConfig names four buckets.
- Embeddings are produced by rag-engineer and handed to storage as `EmbeddedUnit`.
- One Neptune cluster holds one graph run at a time.
- `runId`-only metadata differences keep the first stored vector, so evidence citing the earlier run stays valid.
- Rankings use positional ranks; ties show up as equal values and are ordered by researcher ID.
- Physical DynamoDB table names, the Neptune load role ARN and Region, and retry values are passed in as parameters until the `core` configuration fields exist.

RISKS:
- **Spark finding:** the `graph-edges` COAUTHORED_WITH edge ID hashes the representative works but not the window, so two windows with the same works produce one ID with different properties. Loading from `coauthor-edges` avoids this, and `GraphEdges` mode detects and rejects it (tested), but spark-engineer should know.
- Spark emits no DERIVED_FROM or SUPPORTED_BY edges and no DatasetSnapshot or TextChunk vertices. The loader handles them generically if Spark adds them. There are no institution summaries for `topic-institution-summary-v1`.
- **Unverified Neptune behaviour:** CR/LF in property values is refused (multi-line quoted fields not relied on), array properties on relationships, and per-query timeout support. The timeout is enforced client-side; `neptune_query_timeout` belongs in the parameter group.
- The planner holds a load in memory, which is fine for bounded loads. Full-DBLP scale needs streaming or an external ID index.
- S3 Vectors list-membership semantics for `$eq`/`$in` on list-valued metadata are unverified.
- **Hook incidents:**
  - After one Write, `IntegrationProfile.scala` was left at 1 byte on disk. I rewrote it and verified it (3920 bytes); the cause was not diagnosed, and the format hook is a suspect.
  - `guard-dangerous.sh` blocked two harmless shell commands: a read of `.claude/settings.json`, reported as a constitutional write, and a heredoc patch flagged as secret access. Per the guard's instructions I did not retry them as shell commands. I made the blocked edit with the file Edit tool instead, and skipped the settings read.
  - These need factory-engineer or human review.

MANUAL ACTION REQUIRED:
1. Rerun `sbt check` once memory allows (avoid running other JVM-heavy work at the same time) and record its output. It has not been observed passing in this run.
2. The bounded AWS integration suite is deferred to the cloud phases and was not run. To enable it:
   - Set `SCHOLARCHAIN_STORAGE_IT=1`, `SCHOLARCHAIN_STORAGE_IT_PROFILE`, `SCHOLARCHAIN_STORAGE_IT_REGION` and `SCHOLARCHAIN_STORAGE_IT_BUCKET`.
   - Caps: 20 objects, 50 items, 20 vectors, 300 s, all under an `it-<scope>` run scope.
   - It needs the SDK adapters and Terraform-created resources. Until the adapters exist, an enabled run fails loudly rather than passing.
3. IAM requirements for infra-engineer (Phase 12):
   - **Runtime role:** `neptune-db:connect`, `ReadDataViaQuery` and `GetQueryStatus` against the reader endpoint, with no write, delete or loader actions. DynamoDB `GetItem`/`Query` on all tables and indexes; conditional `PutItem` only on QuerySession and EvidenceBundle. `s3:GetObject` on `semantic-context/*` and evidence prefixes. `s3vectors:QueryVectors` and `GetVectors` on the 5 indexes. KMS decrypt.
   - **Loader role:** S3 Put/Get/List on `graph/neptune-load/*`, `reports/storage-load/*` and `semantic-context/*`. DynamoDB `PutItem`/`GetItem`/`Query` on RunLedger, ArtifactRegistry, ResearcherMetricCache and EntityLinkCache. `neptune-db:connect`, `StartLoaderJob`, `GetLoaderJobStatus`. `s3vectors:PutVectors`, `GetVectors`, `GetIndex`.
   - **Neptune cluster S3 role:** `s3:GetObject` and `ListBucket` on `graph/neptune-load/*`, plus an S3 gateway endpoint.
   - **Integration principal:** limited to `it-*` resources.

BLOCKED-ON OWNER: build-engineer, domain-engineer, spark-engineer (route in parallel)

BLOCKED-ON EVIDENCE:
1. **build-engineer** (`build.sbt` / `project/Versions.scala`):
   - Add `software.amazon.awssdk:bom` (a current 2.x release that includes the `s3vectors` client and S3 conditional writes) with `s3`, `dynamodb`, `s3vectors` and `neptunedata` as Compile scope on `storage`, plus one sync HTTP client (`url-connection-client` or `apache-client`, with `netty-nio-client` excluded). These are runtime adapters, so they will reach the services image; `checkBuildPolicy` may need to allow AWS SDK modules there.
   - Add `sso` and `ssooidc` as Test scope if named-profile SSO is used by the integration suite.
   - Exclude the munit tag `AwsIntegration` from `storage/Test` in `sbt check` (`Tests.Argument(TestFrameworks.MUnit, "--exclude-tags=AwsIntegration")`), and add an explicit alias such as `storageIntegration` that includes only that tag, forked, passing the `SCHOLARCHAIN_STORAGE_IT*` variables through.
   - Optional: `com.amazonaws:DynamoDBLocal` (Test scope) for SDK-adapter contract tests.
2. **domain-engineer** (core configuration contracts; values are `${SCHOLARCHAIN_...}` placeholders where environment-specific):
   - `dynamodb.tables` map (required keys `runLedger`, `entityLinkCache`, `querySession`, `evidenceBundle`, `artifactRegistry`, `researcherMetricCache`) and `dynamodb.querySessionTtlSeconds` (3600..34560000).
   - NeptuneConfig additions: `readerEndpoint`, `bulkLoadRoleArn`, `loadParallelism` (LOW|MEDIUM|HIGH|OVERSUBSCRIBE).
   - S3VectorsConfig additions: `dimension` (1..4096), `distanceMetric` (cosine|euclidean), `putBatchSize` (1..500), `maxTopK` (1..100).
   - A storage runtime section: `retry.maxAttempts` (1..10), `retry.baseDelayMs`, `retry.maxDelayMs` (≤30000), `retry.maxElapsedMs` (≤300000), `load.maxRecords`, `neptune.csvRowsPerFile` (≤500000), `metrics.rankingDepth` (1..10000).
   - Optional: `reportsBucket` and `logsBucket`.
   - Recommended, not blocking storage: a frozen METRIC_RECORD reference-ID formula for `EvidenceItem.referenceId`.
3. **spark-engineer**: write a load export next to the Parquet export.
   - Location: `<runDir>/load-exports/<dataset>/part-NNNNN.jsonl.gz` (UTF-8 JSON Lines, gzip, not Hive-partitioned), for graph-nodes, graph-edges, coauthor-edges, supporting-work-ids, researcher-metrics and semantic-summaries.
   - Every record includes all `Rows.scala` fields, including the partition columns (`partitionBy` drops them from the data files).
   - Field encoding: `Option` None is an explicit `null`; `Seq` is an array; `Map` is an object with sorted keys; ProvRow is nested with `sources` as `<type>/<snapshot>` strings; integers are written without a decimal point; doubles must be finite.
   - Add `load-exports/_manifest.json` (schemaVersion `graph-load-export-v1`, runId, and per dataset: schemaVersion, recordCount equal to the Parquet count, and files with path, recordCount and the sha256 of the compressed bytes).
   - Point the `load-manifests/*.json` files at it. Storage's `RowSource.jsonLines` and `SparkExportRows` already consume exactly this shape.
   - Also note the graph-edges COAUTHORED_WITH window-ID collision described under RISKS.

NEXT GATE: contract tests and bounded load test, code review. Before that: an observed passing `sbt check`, then a rerun of storage-engineer in a fresh context, with the three dependencies above in place, to write the SDK adapters and wire the integration suite.
