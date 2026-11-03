# Phase 07 agent report 02 (domain-engineer, repair loop 01), verbatim

STATUS: BLOCKED-ON
OWNER: domain-engineer
WORK ORDER: Phase 7 repair loop 01. Add storage configuration contracts to `core` (dynamodb, Neptune and S3 Vectors additions, storageRuntime, optional reports and logs buckets, optional METRIC_RECORD reference-ID formula).

## Summary
- **The `core` work is done and passes.** Every requested contract is in place. Core tests pass under Scala 3 and Scala 2.13 (211/211 each), and the scalafmt check passes.
- **`sbt check` FAILS.** It stops at `storage / Test / compileIncremental`, before any test runs, and `markTestRun` never ran.
- **Cause:** storage-engineer's untracked test fixtures build the extended case classes positionally (three call sites). Your grep checked only `.from` calls, so it missed these. I may not edit `modules/storage/**`, which is why I am blocked on storage-engineer.
- **Everything else still compiles:** `storage/compile` (main) and Test/compile for hadoop, entityResolution, sparkAnalytics, rag, services, adversarialTests, contractTests, integrationTests and endToEndTests all succeed.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/core/src/main/scala/scholarchain/core/config/StorageRuntimeConfig.scala
- /home/daniel/Projects/ScholarChain/modules/core/src/test/scala/scholarchain/core/config/StorageConfigSuite.scala (24 feature tests)
- /home/daniel/Projects/ScholarChain/modules/core/src/test/scala/scholarchain/core/config/ConfigFixtures.scala (shared example text and dummy environment)

FILES MODIFIED (all under /home/daniel/Projects/ScholarChain/modules/core/):
- src/main/scala/scholarchain/core/config/ScholarChainConfig.scala
- src/main/scala/scholarchain/core/config/ConfigLoader.scala (doc comment only)
- src/main/scala/scholarchain/core/ids/StableIds.scala
- src/main/scala/scholarchain/core/model/Graph.scala
- src/main/scala/scholarchain/core/model/Runtime.scala
- src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml
- src/test/resources/scholarchain/core/stable-id-oracle.py
- src/test/resources/scholarchain/core/wire/evidence-v1.json, evidence-bundle-v1.json, answer-response-v1.json
- src/test/scala/scholarchain/core/Fixtures.scala
- src/test/scala/scholarchain/core/config/ConfigSuite.scala
- src/test/scala/scholarchain/core/ids/StableIdContractSuite.scala
- src/test/scala/scholarchain/core/validation/ValidationSuite.scala

COMMANDS RUN (one sbt process at a time, never in parallel):
1. `sbt -batch "core/scalafmtAll; core2_13/scalafmtAll; core/test; core2_13/test"`: 3 failures in my new suite. Removing the only key of `load:`, `neptune:` or `metrics:` leaves an empty mapping, which the YAML parser rejects. I fixed the test so the "missing" case removes the whole subsection.
2. The same command again: `[info] Passed: Total 211, Failed 0, Errors 0, Passed 211` twice (Scala 3 and 2.13), exit 0.
3. `sbt -batch check`: failed at storage Test/compile (output below).
4. `sbt -batch "storage/compile; hadoop/Test/compile; entityResolution/Test/compile; sparkAnalytics/Test/compile; rag/Test/compile; services/Test/compile; adversarialTests/Test/compile; contractTests/Test/compile; integrationTests/Test/compile; endToEndTests/Test/compile"`: all `[success]`, exit 0.
5. I then edited a comment in ConfigLoader.scala. That was my last edit.
6. `sbt -batch check`: failed the same way. Exact output below.
7. `sbt -batch "core/scalafmtCheckAll; core2_13/scalafmtCheckAll; core/test; core2_13/test"` on the final sources: both scalafmt checks `[success]`, `[info] Passed: Total 211, Failed 0, Errors 0, Passed 211` twice, exit 0. Per-suite results:

| Suite | Tests | Failed |
|---|---|---|
| ConfigSuite | 25 | 0 |
| StorageConfigSuite | 24 | 0 |
| StableIdContractSuite | 29 | 0 |
| WireContractSuite | 49 | 0 |
| ValidationSuite | 50 | 0 |

8. `python3 -I modules/core/src/test/resources/scholarchain/core/stable-id-oracle.py`: the independent oracle reproduces every new known answer.

Final `sbt check` output, exact (sbt startup lines removed):
```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[success] Total time: 0 s, completed Oct 28, 2026, 5:09:35 PM
[info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain)...
[info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain)...
[success] Total time: 3 s, completed Oct 28, 2026, 5:09:38 PM
[info] scalafmt: Checking 1 Scala sources (/home/daniel/Projects/ScholarChain/.sbt/matrix/core)...
[info] scalafmt: Checking 1 Scala sources (/home/daniel/Projects/ScholarChain/.sbt/matrix/core2_13)...
[success] Total time: 1 s, completed Oct 28, 2026, 5:09:39 PM
[success] Total time: 0 s, completed Oct 28, 2026, 5:09:39 PM
[success] Total time: 0 s, completed Oct 28, 2026, 5:09:39 PM
[success] Total time: 0 s, completed Oct 28, 2026, 5:09:39 PM
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
[success] Total time: 0 s, completed Oct 28, 2026, 5:09:40 PM
[info] compiling 1 Scala source to /home/daniel/Projects/ScholarChain/modules/core/target/jvm-3/classes ...
[info] compiling 1 Scala source to /home/daniel/Projects/ScholarChain/modules/core/target/jvm-2.13/classes ...
[info] done compiling
[info] done compiling
[info] compiling 5 Scala sources to /home/daniel/Projects/ScholarChain/modules/storage/target/scala-3.3.8/test-classes ...
[error] -- [E171] Type Error: /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/StorageFixtures.scala:41:17
[error] 41 |    StorageConfig("raw-bucket", "curated-bucket", "graph-bucket", "rag-bucket")
[error]    |missing argument for parameter reportsBucket of method apply in object StorageConfig: (rawBucket: String, curatedBucket: String, graphBucket: String,
[error]    |  ragBucket: String, reportsBucket: String, logsBucket: String):
[error] -- [E171] Type Error: /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/StorageFixtures.scala:44:54
[error] 44 |  val vectorsConfig: S3VectorsConfig = S3VectorsConfig(
[error]    |missing argument for parameter dimension of method apply in object S3VectorsConfig: (vectorBucket: String, indexes: Map[String, String], dimension: Int,
[error]    |  distanceMetric: scholarchain.core.config.VectorDistanceMetric,
[error]    |  putBatchSize: Int, maxTopK: Int): scholarchain.core.config.S3VectorsConfig
[error] -- [E007] Type Mismatch Error: /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/neptune/GraphQuerySuite.scala:102:32
[error] 102 |      NeptuneConfig("endpoint", 8182, 1500)
[error]     |  Found:    (8182 : Int)
[error]     |  Required: String
[error] three errors found
[error] (storage / Test / compileIncremental) Compilation failed
[error] Total time: 15 s, completed Oct 28, 2026, 5:09:54 PM
```
(I shortened the compiler's caret and hint lines; the full log is /tmp/claude-1000/-home-daniel-Projects-ScholarChain/8f4e122b-1c1d-4387-bc22-a756231bb8d7/scratchpad/sbt-check-final.log.)

TEST RESULTS:
- core (Scala 3): Passed 211/211. core2_13 (Scala 2.13): Passed 211/211.
- `sbt check`: FAILED at storage Test/compile. No module tests ran inside check, and `.claude/.last-test-run` was not updated.

What the new tests cover:
- Every new field: valid values, both bounds just inside and just outside, missing key, wrong type, and the full example parsing into `ScholarChainConfig`.
- Every placeholder key: a literal value, a templated literal, and an unset variable are each rejected at the exact path.
- **ARN shape:** the role ARN shape is checked, and the error never includes the value.
- **Enum keys:** exact wire values are accepted; case variants are rejected; the error lists the allowed values.
- **dynamodb.tables:** unknown key, missing mapping, scalar in place of the mapping, and duplicate physical names (the error names only logical keys).
- **Retry ordering:** baseDelayMs must be <= maxDelayMs.
- **Metric record ID:** known answers, every formula input changes the ID, invalid inputs are rejected, and the shape check works.
- **Evidence validation:** a METRIC_RECORD item with the old `metrics/...` reference is rejected as MALFORMED_ID.

VALIDATION RESULTS:
- Every requested range is enforced exactly as specified.
- Placeholders are enforced for: reportsBucket, logsBucket, readerEndpoint, bulkLoadRoleArn, and all six table names.
- The Python oracle independently reproduces every frozen ID.

CONTRACT CHANGES AND AFFECTED CONSUMERS:

1. **`storage`** (new required keys; resolved values are dummies in tests):
   - New fields: `reportsBucket: "${SCHOLARCHAIN_REPORTS_BUCKET}"` and `logsBucket: "${SCHOLARCHAIN_LOGS_BUCKET}"`.
   - **I added them**, as required placeholders. The spec lists "raw, curated, graph, RAG, artifact, log, and report S3 buckets or prefixes".
   - With these keys, deployment configuration decides whether reports and logs get their own buckets. Storage code no longer has to hardcode "reports and logs go to the curated bucket".
   - A deployment may set both to the curated bucket's name; a test covers this.
   - New case class shape: `StorageConfig(rawBucket, curatedBucket, graphBucket, ragBucket, reportsBucket, logsBucket)`.

2. **`neptune`:**
   - New fields: `readerEndpoint` (placeholder), `bulkLoadRoleArn` (placeholder), and `loadParallelism`.
   - `bulkLoadRoleArn` must also match the shape `arn:aws(-partition)?:iam::<12 digits>:role/<name>`.
   - `loadParallelism` is the new enum `NeptuneLoadParallelism` with values Low, Medium, High and Oversubscribe (wire strings LOW, MEDIUM, HIGH, OVERSUBSCRIBE). It follows the sealed-class `WireValue` pattern from Enums.scala and lives in the config package.
   - New case class shape: `NeptuneConfig(endpoint, readerEndpoint, port, queryTimeoutMs, bulkLoadRoleArn, loadParallelism)`.

3. **`s3Vectors`:**
   - New fields:
     - `dimension`: 1..4096
     - `distanceMetric`: the new enum `VectorDistanceMetric`, values Cosine and Euclidean (wire strings `cosine`, `euclidean`)
     - `putBatchSize`: 1..500
     - `maxTopK`: 1..100
   - New constants: `S3VectorsConfig.MaxDimension`, `MaxPutBatchSize`, `MaxTopK`.
   - New case class shape: `S3VectorsConfig(vectorBucket, indexes, dimension, distanceMetric, putBatchSize, maxTopK)`.

4. **New section `dynamodb`:**
   - `DynamoDbConfig(tables: DynamoDbTables, querySessionTtlSeconds: Int)`, with TTL in 3600..34560000.
   - `DynamoDbTables(runLedger, entityLinkCache, querySession, evidenceBundle, artifactRegistry, researcherMetricCache)`, plus `.all` and `DynamoDbTables.Keys`.
   - Table names are placeholders `${SCHOLARCHAIN_DDB_<NAME>_TABLE}`.
   - Errors: an unknown key, a missing key, a missing or non-mapping `tables`, or two logical tables resolving to one physical table.

5. **New section `storageRuntime`** (my naming choice; it is a top-level key next to `storage`):
   - `StorageRuntimeConfig(retry: StorageRetryConfig, loadMaxRecords: Int, neptuneCsvRowsPerFile: Int, metricsRankingDepth: Int)`.
   - `StorageRetryConfig(maxAttempts: Int, baseDelayMs: Long, maxDelayMs: Long, maxElapsedMs: Long)`. Delays are Long to match storage's `Retry`.
   - Rules:
     - maxAttempts: 1..10
     - 1 <= baseDelayMs <= maxDelayMs <= 30000
     - maxElapsedMs: 1..300000
     - load.maxRecords: >= 1
     - neptune.csvRowsPerFile: 1..500000
     - metrics.rankingDepth: 1..10000

6. **`ScholarChainConfig`** gains the fields `dynamodb` and `storageRuntime`, placed after `s3Vectors`.

7. **New shared helpers in `Collect`:** `intInRange`, `longInRange`, `oneOf`, `noExtraKeys`. These are additive only. Spark's `import Collect.*` has no name clash; sparkAnalytics compiles.

8. **METRIC_RECORD reference ID (item 6): done.**
   - Formula: `MetricRecordId` in `scholarchain.core.ids` = `metric-<hex64>`, the SHA-256 over `["scholarchain:metric-record:v1", researcherId, windowStartYear, windowEndYear, metricVersion]`.
   - The run is excluded because `EvidenceId` already hashes it.
   - Helper: `ResearcherMetrics.metricRecordId` (a method, not a wire field).
   - Frozen known answer: Fixtures.Metrics gives `metric-f04a2e2197b8880251e63eae089179f5a9d0c46d78736ebb1ed885d7877e7928`.
   - **This is a stricter rule for evidence-v1:** `EvidenceItem` validation now rejects a METRIC_RECORD item whose referenceId is not a well-formed metric record ID (MALFORMED_ID). This mirrors the existing COAUTHOR_EDGE rule.
   - **Frozen wire examples changed:**
     - In `evidence-v1.json`, `evidence-bundle-v1.json` and `answer-response-v1.json`, the referenceId changes from `metrics/orcid:.../2015-2026` to the metric ID above, and the evidence ID changes from `ev-6311ba39...` to `ev-997df07f8518ab01297cf465c443ee546ff5e4e96268616d0f6577465da9a8f7`.
     - In `evidence-bundle-v1.json` and `answer-response-v1.json`, the bundle ID changes from `bundle-60284acb...` to `bundle-4643921b5b60445ed0dbd1c81908708f131bb0be74b5103f646c1a4227cbee7f`.
     - The StableId evidence/bundle known answers were updated to match.
   - No module outside core produces or reads METRIC_RECORD evidence or those fixtures (grep), so the only impact is on future rag and services work.
   - `docs/agent-runs/phase-03/oracle-output.md` still shows the old values; it is human-owned history and I did not touch it.

**Affected consumers:**
- **storage-engineer:** must update 3 call sites (see below), and should read the new fields instead of passing parameters: `DynamoDbConfig`, `StorageRuntimeConfig`, the Neptune reader and loader fields, and the S3 Vectors bounds.
- **rag-engineer** (future): must cite metric records via `MetricRecordId` / `ResearcherMetrics.metricRecordId`.
- **infra-engineer** (Phase 12): new environment variables to supply:
  - `SCHOLARCHAIN_REPORTS_BUCKET`, `SCHOLARCHAIN_LOGS_BUCKET`
  - `SCHOLARCHAIN_NEPTUNE_READER_ENDPOINT`, `SCHOLARCHAIN_NEPTUNE_BULK_LOAD_ROLE_ARN`
  - `SCHOLARCHAIN_DDB_RUN_LEDGER_TABLE`, `SCHOLARCHAIN_DDB_ENTITY_LINK_CACHE_TABLE`, `SCHOLARCHAIN_DDB_QUERY_SESSION_TABLE`, `SCHOLARCHAIN_DDB_EVIDENCE_BUNDLE_TABLE`, `SCHOLARCHAIN_DDB_ARTIFACT_REGISTRY_TABLE`, `SCHOLARCHAIN_DDB_RESEARCHER_METRIC_CACHE_TABLE`
- hadoop, entity-resolution and spark: unaffected (they compile).

Configuration precedence is unchanged: an explicit path, otherwise `SCHOLARCHAIN_CONFIG_FILE`; `${SCHOLARCHAIN_...}` placeholders only, with no defaults and no other overrides. The ConfigLoader comment now also names table names and IAM role ARNs as environment-specific.

Schema versions: `scholarchain-config-v1` and `evidence-v1` are unchanged. The config additions are new required keys within v1, and v1 has no deployed files yet. The new metric-ID domain tag is `scholarchain:metric-record:v1`.

ASSUMPTIONS:
- The example values (dimension 1024, putBatchSize 500, maxTopK 100, TTL 86400, retry 5 / 100 / 5000 / 60000, maxRecords 100000, csvRowsPerFile 100000, rankingDepth 100, MEDIUM) are placeholder numbers for the test fixture, not tuned values.
- `dimension` is a literal, not a placeholder: it is an index property tied to the versioned index names, not to an environment. It must still match the embedding model chosen through `SCHOLARCHAIN_EMBEDDING_MODEL_ID`.
- I did not add a check that `readerEndpoint` differs from `endpoint`, or that the role ARN's account equals `application.awsAccountId`. Both could be added later.

RISKS:
- Adding a required key to `scholarchain-config-v1` breaks any existing deployment file. None exists today: only core reads `ScholarChainConfig.from`, and module configs do not call these readers.
- The stricter METRIC_RECORD rule changes three frozen wire examples within `evidence-v1`. This is safe only because there are no producers yet; code-reviewer should confirm this is acceptable without bumping the schema version.

MANUAL ACTION REQUIRED:
- Route storage-engineer to fix its 3 call sites, then rerun `sbt check`.
- Spark tests are memory-heavy, so run nothing else on the machine at the same time.

BLOCKED-ON OWNER: storage-engineer

BLOCKED-ON EVIDENCE: these untracked files under `modules/storage/src/test/**` call constructors whose shape this change extends:
1. /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/StorageFixtures.scala:41: `StorageConfig(...)` needs `reportsBucket` and `logsBucket`. Its `buckets` set on line 42 probably needs them too.
2. Same file, line 44: `S3VectorsConfig(...)` needs `dimension`, `distanceMetric` (`VectorDistanceMetric.Cosine` or `Euclidean`), `putBatchSize` and `maxTopK`.
3. /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/neptune/GraphQuerySuite.scala:102: should become `NeptuneConfig(endpoint, readerEndpoint, port, queryTimeoutMs, bulkLoadRoleArn, loadParallelism)`, for example `NeptuneConfig("endpoint", "reader", 8182, 1500, "arn:aws:iam::000000000000:role/test", NeptuneLoadParallelism.Medium)`.

Storage main sources compile unchanged.

NEXT GATE: storage-engineer fixture update, then an observed passing `sbt check`, then code-reviewer (confirm the evidence-v1 METRIC_RECORD tightening and the changed wire examples), then human ratification.
