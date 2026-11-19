# Phase 14 review report 02: code-reviewer (work order 02, storage-engineer)

Archived verbatim by the orchestrator on 2026-11-14.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 14 work order 02 review (storage-engineer, `record-run-manifest`). Read-only. Scope is the four modules/storage files only. infra/**, scripts/** and docs/agent-runs/** are excluded.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN (all read-only):
- `git diff` of LoaderCli.scala
- `git show HEAD:infra/terraform/iam.tf` and `git show HEAD:infra/terraform/workflow.tf`, then grep over the saved output
- grep and Read over modules/storage (RunManifestRecorder, RecordRunManifestCommand, LoaderCli, LoaderCommands, S3Layout, SparkLoadExport, Repositories, DynamoStore, AwsErrors, S3ObjectStore, StorageError, test fixtures)
- grep and Read over modules/spark (GraphAnalyticsPipeline, PathIo), modules/core (Runtime.scala RunManifest) and modules/services (Composition.scala)
TEST RESULTS: not run (the reviewer is read-only and was told not to run sbt). Cited from agent-report-02.md run 3: `sbt check` passed, and RecordRunManifestSuite is 19/19.
VALIDATION RESULTS: each item from the work order, checked against the code:

- Data contract: matches.
  - Spark writes `run=<id>/run-manifest.json` with `io.writeOnce(..., CoreJson.encode(manifest))` (GraphAnalyticsPipeline.scala:143-145). PathIo.writeText writes UTF-8 bytes with no trailing newline (PathIo.scala:50).
  - `graph-analytics-manifest.json` is written at :598. `load-exports/_manifest.json` is written last as the commit marker (:663-664).
  - The anchor records `loadExport.manifest`, `schemaVersion` and `manifestSha256 = ContentHash.ofText(...)` (:733-737).
  - The recorder reuses `SparkLoadExport.parseManifest` and `checkAnchor`, which already check exactly these fields (SparkLoadExport.scala:217, 426-477).
  - The stage name `spark-graph-analytics` equals `GraphAnalyticsPipeline.PipelineStage`. The file name equals `S3Layout.RunManifestFile`.
- Service binding: satisfied. Composition.scala:350-361 needs only `getManifest(graphRunId)` to return `Some(m)`, with `m.datasetSnapshots` passed to `GraphBinding.of`. `recordManifest` writes the item that `getManifest` decodes (Repositories.scala:100-128). The binding test checks this round trip, starting from a `Right(None)` baseline.
- Idempotency: correct.
  - Put-if-absent is `NotExists(partitionKey)` on the composite key. Both the AWS store and the in-memory fake evaluate it per item, (runId, MANIFEST).
  - On a failed condition, the `contentHash` comparison gives UNCHANGED or CONFLICT. Nothing is overwritten.
  - The read-back uses a consistent read (AwsDynamoStore.scala:90), so a missing item right after a Created write is not a false alarm. A corrupt read-back maps to CONFLICT (exit 8).
  - The run ID is a content address, re-checked by the core validator (ID_MISMATCH), so two valid runs cannot race to different content under one run ID.
- Provenance: refused, never defaulted. `datasetSnapshots`, `codeVersion`, `configHash` and `inputRunIds` are checked before decoding. The core validator then runs on top.
- Module boundaries: clean. The main sources import only `scholarchain.core.*` and `scholarchain.storage.*`. The test imports only storage test fixtures. Nothing comes from modules/spark.
- Exit codes: consistent with ExitCodes (LoaderCli.scala:16-72) and with the table in the report. `CliFailure.store` maps Conflict to 8, Invalid or LimitExceeded to 4, and anything else to 5. Codes 6 and 7 are never produced.
- Path validation is sound.
  - `parseRunPrefix` requires the configured graph bucket, exactly three key segments, a trailing slash and a canonical form. `checked` refuses `..`.
  - The command then requires the result to equal `runPrefix(Graph, "spark-graph-analytics", runId)`.
  - Tests cover a foreign bucket, a foreign stage and a foreign run.
  - The trailing-slash convention matches the existing loaders and the CheckStageRecords pattern `.../run=*/` (workflow.tf:604 at HEAD).
- Bounds: at most three GETs, each capped at 4 MiB, with the content length checked before reading (S3ObjectStore.scala:131-134). An oversize DynamoDB item maps to LimitExceeded, which is exit 4 with nothing written.
- IAM claim holds at HEAD (iam.tf at HEAD, loader policy at lines 395-516):
  - `PipelineTables`: GetItem, PutItem and Query on run-ledger.
  - `ListRunDirectoryGraph`: ListBucket on the graph bucket, with prefix `graph/spark-graph-analytics/run=*`.
  - `ReadRunDirectories`: GetObject on `graph/spark-graph-analytics/run=*/*`.
  - `UseDataKeyThroughServices`: kms:Decrypt via s3 and dynamodb.
- Item 2 claim verified. The only production caller of `getManifest` is Composition.scala:352.
- Tests are not vacuous.
  - Exact-item equality, writeCount unchanged on replay, the stored item untouched on CONFLICT.
  - A specific problem code and an empty ledger for every refusal.
  - The no-leak strings `configured-loader` and `123456789012` really are in ConfigFixture.env, so that assertion has teeth.

VERDICT: APPROVE

FINDINGS: severity | file:line | failure input | expected impact | owning agent

1. minor | modules/storage/src/main/scala/scholarchain/storage/loaders/RunManifestRecorder.scala:206-210 | When `graph-analytics-manifest.json` cannot be read, the recorder relabels every `LOAD_EXPORT_READ_FAILED` from `checkAnchor` as `StorageError.Transient`. Two inputs show the effect. (a) A 403 on the anchor GET is reported with problem code `TRANSIENT` instead of `ACCESS_DENIED`; the exit is still 5. (b) An anchor larger than 4 MiB, which `checkAnchor` also turns into READ_FAILED, exits 5 (store failure, retryable) instead of 4 (contract violation). | Operators and the Step Functions retry logic see a misleading code, and an oversize anchor is retried instead of refused. The cause is that `checkAnchor` flattens the StorageError into a string. Fix options: read the anchor through `source.read` directly so the original StorageError is kept, or map READ_FAILED to exit 5 with the original error code. This branch also has no test: RecordRunManifestSuite.scala:431-439 injects a failure only on the first GET (run-manifest.json), so if this mapping regressed (for example to exit 4), no test would fail. | storage-engineer

2. minor | modules/storage/src/main/scala/scholarchain/storage/loaders/RunManifestRecorder.scala:106 and :162 | The NOT_CANONICAL check compares decoded text, not bytes. Failure input: a run-manifest.json whose `parameters` value holds an invalid UTF-8 byte (parameter values are free strings, Runtime.scala:566-573 checks only the keys). `new String(bytes, UTF_8)` turns the byte into U+FFFD. Decoding and re-encoding gives the same text, and the run ID still validates because it is computed from that text. So the canonical check passes, but `contentHash = ContentHash.ofText(canonical)` is no longer the sha256 of the S3 object. | The guarantee stated in the report and the scaladoc (lines 69-70), that the logged and stored content hash identifies the S3 object, does not hold for that input. Spark itself never writes such bytes (PathIo uses `getBytes(UTF_8)`), so only a foreign writer could trigger it. Fix: compare `canonical.getBytes(UTF_8)` with `bytes` by content. | storage-engineer

3. minor | modules/storage/src/main/scala/scholarchain/storage/cli/RecordRunManifestCommand.scala:21-22 (and agent-report-02 "No secrets or configuration values are logged") | The doc comment says no configuration value is logged. But `runDirectory` and `manifestUri` appear in the details, the log events and the error messages, and both contain the configured graph bucket name (SCHOLARCHAIN_GRAPH_BUCKET). | This is a documentation accuracy issue only. The work order requires the URI in the logs, the bucket name is not a secret, and the other loaders do the same. Reword the comment to "no secret and no configuration value other than the run directory URI". | storage-engineer

ASSUMPTIONS:
- The in-memory fakes model the AWS semantics the recorder relies on. I verified this for per-item `NotExists`, missing key giving `None`, and consistent reads in the AWS adapter.
- The deployed Spark output root is `s3://<graphBucket>/graph/spark-graph-analytics/`. That is infra-engineer configuration, outside this review.

RISKS:
- Non-blocking, noted by the author: nothing checks that `servicesRuntime.binding.erRunId` is among the recorded graph manifest's `inputRunIds`. If wanted, that is service-engineer's work.
- The services still bind only after the human sets `servicesRuntime.binding.graphRunId` to the recorded run. That is operational, not a defect here.
- The IAM conclusion rests on iam.tf at HEAD. If infra-engineer's concurrent work order 03 edits change the loader policy (ListBucket on the graph prefix in particular), a missing manifest would surface as exit 5 instead of exit 4. Re-check this when work order 03 is reviewed.

MANUAL ACTION REQUIRED: none for this change. The orchestrator may route the three minor findings to storage-engineer at its discretion. None of them blocks work order 03.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: orchestrator routes the minor findings, which are optional before ratification. Then infra-engineer work order 03 wires `record-run-manifest` into the state machine, and that is reviewed separately.
```
