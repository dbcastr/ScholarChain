# Phase 12, agent report 06: storage-engineer (repair 05 step 2: D2 raw layout, D5 loader entry points)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: storage-engineer
WORK ORDER: Phase 12 (reopened), repair 05, step 2. D2: canonical raw-zone layout in S3Layout. D5: runnable entry points for the Neptune bulk load, MetricsLoader, ResearcherNameIndexLoader and VectorLoader, with feature tests.

Summary: both tasks are done and `sbt check` passes. Storage's own work is finished. Downstream owners still need to change code that uses the old `raw/` layout. Those items are listed under BLOCKED-ON as follow-ups; they do not block storage. No secret values are in code, output or this report.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/cli/LoaderCli.scala: the main class `StorageLoaderMain`, the dispatcher `LoaderCli`, `ExitCodes`, `Flags`, `LoaderSummary` (summary schema `storage-loader-summary-v1`), the `LoaderRuntime` seam, `AwsLoaderRuntime` and `LoaderContext`.
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/cli/LoaderCommands.scala: `NeptuneLoadCommand`, `MetricsLoadCommand`, `NameIndexLoadCommand`, `VectorLoadCommand` and the shared `LoaderSteps`.
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/loaders/EmbeddedUnitFile.scala: a new storage-owned data contract, `embedded-units-v1`, for precomputed embeddings. It has a writer for rag to use and a verified reader for `vector-load`.
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/loaders/ErRunInput.scala: `ErRunReader`, which reads an entity-resolution run directory from S3 (run manifest, `researchers/`, `assignments/`).
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/cli/LoaderCliSuite.scala: 20 feature tests.

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/s3/S3Layout.scala:
  - D2 layout: `rawObject(datasetId, snapshotDate, relativePath)` builds `<dataset_id>/snapshot_date=YYYY-MM-DD/<path>` in the raw bucket, with no `raw/` prefix. There are `String` and `SourceType` overloads.
  - New methods: `rawSnapshotPrefix`, `requireDatasetId` (only the manifest IDs dblp, openalex, orcid, crossref and opencitations are accepted) and `parseRunPrefix(zone, uri, runId)`.
  - The raw zone's prefix is now `""`.
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/loaders/ResearcherNameIndexLoader.scala: a row with no `provenance` key, or a null one, is now rejected as MISSING_PROVENANCE. Before, a missing key was reported as MALFORMED_ROW. Either way the row was rejected, never defaulted.
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/s3/S3Suite.scala: three new D2 tests, and the old `raw/dblp/2026-10-03/...` assertion is replaced.
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/loaders/ResearcherNameIndexSuite.scala: asserts that a missing provenance key gives MISSING_PROVENANCE.

COMMANDS RUN:
- `sbt -batch storage/compile`, `storage/Test/compile`, `storage/testOnly ...` (iterations), `storage/scalafmtAll`.
- `sbt -batch check`, three times:
  1. First run: failed the scalafmt check on my new files. I fixed it with `storage/scalafmtAll`.
  2. Second run: killed by the `timeout 595` I had wrapped around it (exit 124; the adversarial test fork got SIGTERM, exit 143). No test had failed.
  3. Third run: no timeout, exit 0.
- No sbt server is left running; batch mode was used throughout.
- I made no AWS calls.

TEST RESULTS (final `sbt -batch check`, exit 0, 14 `[success]` steps, no `[error]`):
- `markTestAttempt: touched .claude/.last-test-attempt`
- `checkBuildPolicy: OK (14 projects; ...)`
- Passed totals, all with Failed 0 and Errors 0: 380, 380, 140, 422 (2 ignored; this is storage, up from 399), 274 (3 ignored), 196, 101, 15, 285, 137, 5.
- Final lines: `[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run` and `[success] Total time: 0 s, completed Nov 10, 2026, 5:33:52 PM`.
- Inside that run: LoaderCliSuite 20/20, S3Suite 15/15, ResearcherNameIndexSuite 28/28.

VALIDATION RESULTS:
The LoaderCliSuite tests use only the in-memory fakes and would fail if the entry point broke. They cover:
- **Usage (exit 2):** 14 argument cases are rejected with exit 2 before the configuration is read, with no store call. Run-directory URIs are checked against the configured bucket and the run ID.
- **Configuration (exit 3):** the config file variable unset, a placeholder variable unset (the variable is named, its value never printed), an unreadable file, and a client-build failure.
- **metrics-load:** happy path; a rerun writes nothing (loaded 0, skipped equal to the first run's loaded count); a row without provenance is rejected as MISSING_PROVENANCE, recorded in the rejects report, and fails `--max-rejects 0` with exit 4.
- **Exit 4 and 5:** a missing or other-run export gives exit 4; injected THROTTLED or ACCESS_DENIED gives exit 5.
- **neptune-load:**
  - The request carries the role ARN, Region and parallelism from config and format `opencypher`.
  - Polling runs to LOAD_COMPLETED.
  - A rerun shows ALREADY_SUBMITTED and never resubmits.
  - LOAD_FAILED gives exit 6.
  - A timeout gives exit 7, polling stops at the time bound, and a rerun resumes polling.
  - Rejects over `--max-rejects` (a node without provenance) stop the run before the Neptune client is opened or any ledger write.
  - A cluster lock held by another run gives exit 8.
  - The cluster key is derived from the endpoint.
- **name-index-load:** happy path and idempotent rerun (plain and gzip part files); wrong ER policy, stray file, or run-ID mismatch is refused; a decision without provenance hits the gate before any DynamoDB write; a named researcher without provenance makes the whole build refuse.
- **vector-load:** happy path through the `EmbeddedUnitFile.write` seam (put-if-absent, deterministic bytes) and an idempotent rerun with no vector writes; a line without provenance hits the gate before any write; a tampered or unlisted file is refused; the writer refuses a unit without provenance.
- **Other:** an unexpected exception gives exit 1 and names only the exception class; the AWS runtime builds its clients offline; exit codes are distinct and listed in the usage text.
- Every test checks that the output is exactly one summary line and that no line contains the role ARN or the account ID.

IDEMPOTENCY AND BOUNDS EVIDENCE:
- **Idempotency:**
  - Every write goes through the existing put-if-absent and conditional writes: S3 `If-None-Match`, DynamoDB conditional `PutItem`, the RunLedger load claims, the ArtifactRegistry graph lock, and S3 Vectors keyed by chunk ID.
  - The rejects report goes to `reports/storage-load/run=<runId>/rejects/<target>.jsonl`, put-if-absent and sorted, so a rerun is a no-op.
  - A Neptune rerun after a timeout re-polls the job IDs recorded in the ledger. It never submits again.
- **Size bounds:**
  - `storageRuntime.load.maxRecords`: a larger input is refused whole.
  - 1 GiB total compressed input (`SparkLoadExport.MaxCompressedBytesCap`); each object at most 512 MiB.
  - Listings are capped below 1000 objects.
  - Name index: `--max-ids-per-list` is limited to 1..1000.
- **Time bounds:**
  - Neptune: `--max-wait-seconds` (1..86400) and `--poll-interval-seconds` (1..600, no larger than the wait).
  - Every store call: `storageRuntime.retry` and `storageRuntime.http` timeouts.
- **Gate placement:** for neptune-load, name-index-load and vector-load, the reject gate runs before any store write. For metrics-load it runs after the write, because MetricsLoader builds and writes in one call; those items are immutable, so a rerun is a no-op.
- **Load test:** none was run. Only fakes were used; the work order did not approve an AWS profile.

ASSUMPTIONS:
1. **One dispatcher main class with four subcommands.** This lets one ECS task-definition family run every loader by changing only the container command.
2. **Neptune format.** `opencypher` is fixed in code (`AwsNeptuneBulkLoader`) because it is the only format the planner writes. It is a code contract, not an environment value, so I added no config key. Role ARN, parallelism, Region, endpoint and port come from config.
3. **Neptune poll bounds are CLI flags.** `core` has no config key for them. If they should live in config, that is a `core` change for domain-engineer (not blocking).
4. **Neptune cluster key** = the first DNS label of `neptune.endpoint`, which is the cluster identifier.
5. **COAUTHORED_WITH source.** Always taken from `coauthor-edges`, which is the source the runtime reader addresses.
6. **Vector input.** No producer of precomputed embeddings existed, so I defined the storage-owned `embedded-units-v1` directory at `s3://<ragBucket>/semantic-context/embedded-units/run=<runId>/`. It holds gzip JSONL part files plus `_manifest.json` with sha256, byte length and record count per file.
7. **Seam for rag (step 3):**
   - The queued path needs no new code. rag can compose with public APIs: `LoaderCli.loadConfig(env)`, `ExitCodes`, `LoaderSummary`, `AwsStorage.ports`, `AwsStorage.messageQueue`, then `StorageComponents.from(...)` and `.embeddingWorker(queue, rejects)`.
   - For the direct path, rag writes `EmbeddedUnitFile.write(objects, layout, runId, units)` and then runs `vector-load`.
   - I added no main class for EmbeddingWorker.

ENTRY POINT INTERFACE (for infra-engineer):

Common to every command:
- **Main class:** `scholarchain.storage.cli.StorageLoaderMain <command> --flag value ...`, on the services image classpath.
- **Environment:**
  - `SCHOLARCHAIN_CONFIG_FILE` (`/opt/scholarchain/config/scholarchain-config.yaml`).
  - Every `${SCHOLARCHAIN_*}` placeholder in that file, the same set the services need. The whole document is resolved, and an unset variable gives exit 3.
  - Credentials come from the default AWS chain, which in Fargate is the ECS task role. No other variable is read.
- **Config sections:** the whole ScholarChainConfig is parsed and validated, including `embeddingQueue` and `embeddingWorker`. Used directly: `application.region`, `storageRuntime.{http,retry,load.maxRecords}`, `storage.*Bucket`, `dynamodb.tables.*`, `s3Vectors.*`.
- **Output:** the last stdout line is a JSON summary: `schemaVersion, command, status OK|FAILED, exitCode, runId, loaded, skipped, rejected, durationMs, details, error`. Progress goes to stderr.
- **Exit codes:**

| Code | Meaning |
|---|---|
| 0 | ok |
| 1 | internal error |
| 2 | usage |
| 3 | configuration |
| 4 | input or contract violation, or rejects over `--max-rejects` |
| 5 | store failure |
| 6 | Neptune LOAD_FAILED |
| 7 | Neptune not terminal within the wait bound |
| 8 | operator action required (conflict, cluster lock, claim without a recorded submission) |

- **All commands write:** `s3:PutObject`, plus `GetObject`/`HeadObject` on a 412, to `<reportsBucket>/reports/storage-load/run=*/rejects/*`. Also KMS decrypt and generate-data-key on the data key.

Per command:

| Command | Flags | Config keys | AWS actions (task role) | Runtime bound |
|---|---|---|---|---|
| `neptune-load` | required: `--graph-run-id`, `--graph-run-dir s3://<graphBucket>/graph/<stage>/run=<id>/` (today `graph/spark/`), `--max-rejects`, `--max-wait-seconds`, `--poll-interval-seconds` | `neptune.endpoint`, `port`, `bulkLoadRoleArn`, `loadParallelism`; `storageRuntime.neptune.csvRowsPerFile` | `s3:ListBucket` and `GetObject` on the graph run directory; `s3:PutObject`/`GetObject`/`HeadObject` on `graph/neptune-load/run=*/*`; `dynamodb:GetItem`/`PutItem`/`Query` on RunLedger and ArtifactRegistry; `neptune-db:StartLoaderJob` and `GetLoaderJobStatus` on the cluster | max-wait-seconds plus plan and IO time |
| `metrics-load` | required: `--graph-run-id`, `--graph-run-dir`, `--max-rejects` | `storageRuntime.metrics.rankingDepth`; ResearcherMetricCache table | S3 List/Get on the graph run directory; `dynamodb:GetItem`/`PutItem`/`Query` on ResearcherMetricCache | minutes, bounded by maxRecords and retry |
| `name-index-load` | required: `--er-run-id`, `--er-run-dir s3://<curatedBucket>/curated/<stage>/run=<id>/` (today `curated/entity-resolution/`), `--max-ids-per-list`, `--max-rejects`; optional pair: `--graph-run-id` and `--graph-run-dir` for institution names | `entityResolution.policyVersion`; EntityLinkCache table | S3 List/Get on the ER run directory (and the graph run directory if given); DynamoDB Get/Put/Query on EntityLinkCache | minutes, bounded by maxRecords and retry |
| `vector-load` | required: `--run-id`, `--input-dir s3://<ragBucket>/semantic-context/embedded-units/run=<id>/`, `--max-rejects` | `s3Vectors.vectorBucket`, `indexes`, `dimension`, `putBatchSize`; ArtifactRegistry and RunLedger tables | S3 List/Get on the input directory; S3 Put/Get/Head on `semantic-context/<index>/run=*/*`; `s3vectors:GetIndex`/`GetVectors`/`PutVectors` on the indexes; DynamoDB Get/Put/Query on ArtifactRegistry and RunLedger | minutes, bounded by maxRecords and retry |

Neptune-specific requirements:
- The task needs a network path to the writer endpoint on `neptune.port`.
- The Neptune-attached bulk-load role needs S3 Get/List and KMS decrypt on `graph/neptune-load/`.

Memory: hold up to 1 GiB of compressed input. Suggest at least 4 GB of task memory and a JVM heap set to match.

RISKS:
- rag's `BoundedIngestion.SparkStage` is `"spark-graph-analytics"`, but the EMR step writes Spark runs to `graph/spark/run=<id>/` (`infra/emr/steps/scholarchain-stage.sh` line 131). That is a mismatch between rag and infra. The loaders avoid it by taking the run-directory URI explicitly.
- The ECS task must receive every `SCHOLARCHAIN_*` variable the config file references. A loader gets the same full variable set as the services, because the config document is resolved whole.
- Exit 8 after a "claim without a recorded submission" requires a human to inspect the cluster's loader jobs.
- The metrics reject gate runs after the write (see bounds evidence).
- Rejects-report edge case: if a later rerun produces a different reject set for the same run (only possible when another load wrote conflicting records in between), the report's put-if-absent returns CONFLICT and the run exits 8.
- The AWS paths were not exercised against real AWS.

MANUAL ACTION REQUIRED: none for storage. The human gates for step 6 (Terraform plan) apply as usual.

BLOCKED-ON OWNER: infra-engineer (step 6). This is downstream follow-up only; storage is not blocked.

BLOCKED-ON EVIDENCE (code that depends on the old `raw/` layout; I edited none of it):
- `infra/terraform/variables.tf` lines 254-269: `hadoop_input_prefix` and `dblp_dtd_prefix` defaults and the validation regex `^raw/...`. Already in infra's step-6 scope.
- `infra/terraform/locals.tf` line 32 (`raw` has `zone_prefix = "raw/"`) and the comment at line 29.
- `infra/terraform/iam.tf` line 576 (`.../raw/*`): the EMR read grant on the raw bucket must cover `<dataset_id>/snapshot_date=*/` keys, or the whole bucket.
- No other module calls `S3Layout.rawObject`. hadoop-engineer's step 4 reads the manifest prefixes through configuration.

NEXT GATE: contract tests and bounded load test, code review
```
