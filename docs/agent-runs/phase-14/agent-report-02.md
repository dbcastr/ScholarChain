# Phase 14 agent report 02: storage-engineer (work order 02)

Archived verbatim by the orchestrator on 2026-11-14.

```text
STATUS: COMPLETE
OWNER: storage-engineer
WORK ORDER: Phase 14 work order 02 (docs/agent-runs/phase-14/work-order-02-storage.md): add the production writer of the RunLedger MANIFEST item, so query-api and query-worker can bind to a graph run that the cloud pipeline produced.

SUMMARY
- I added a new storage loader subcommand, `record-run-manifest`, reached through the existing `StorageLoaderMain` dispatcher.
- It reads the committed Spark graph run's `run-manifest.json` from `s3://<graphBucket>/graph/spark-graph-analytics/run=<id>/` and checks it. It then writes the item through `RunLedgerRepository.recordManifest` (ImmutableWrites put-if-absent) and reads it back with `getManifest`.
- `manifestUri` is the exact `s3://` URI the manifest was read from.
- No core type change was needed. Nothing outside modules/storage was touched; infra-engineer's uncommitted diff under infra/** and scripts/** was left alone.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/loaders/RunManifestRecorder.scala (reads, checks, writes, reads back; stable problem codes)
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/cli/RecordRunManifestCommand.scala (the CLI command: flags, exit codes, structured logs)
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/cli/RecordRunManifestSuite.scala (19 feature tests on the in-memory S3 and DynamoDB fakes)

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/cli/LoaderCli.scala (added the command to `LoaderCli.commands`, updated the scaladoc to five subcommands)

DATA CONTRACT USED (versioned files only; modules/spark is not imported)
- `run-manifest.json`: the core `RunManifest` (`run-manifest-v1`), stored as the exact UTF-8 bytes of `CoreJson.encode`.
  - GraphAnalyticsPipeline writes it with `io.writeOnce(runDir/run-manifest.json, CoreJson.encode(manifest))`. PathIo.writeText writes UTF-8 with no trailing newline.
  - It is written at the start of the run, so it exists even for runs that fail.
- So the command also requires the Spark commit marker:
  - `load-exports/_manifest.json` (`graph-load-export-v1`, written last) must name the same run.
  - It must be anchored by `graph-analytics-manifest.json`: same runId and `loadExport.manifestSha256`.
  - This reuses the existing `SparkLoadExport.parseManifest` and `checkAnchor`. No part file is read.

CHECKS BEFORE ANY DYNAMODB CALL (each refusal is exit 4, nothing written, with a stable code in `details.problemCodes`)
- RUN_MANIFEST_MISSING: no object.
- RUN_MANIFEST_OVER_LIMIT: larger than 4 MiB.
- RUN_MANIFEST_MALFORMED: not JSON, not an object, or a wrong field shape.
- RUN_MANIFEST_UNSUPPORTED_SCHEMA: schemaVersion is not `run-manifest-v1`.
- RUN_MANIFEST_RUN_MISMATCH: the runId in the file is not `--graph-run-id`.
- RUN_MANIFEST_STAGE_MISMATCH: pipelineStage is not `spark-graph-analytics`.
- RUN_MANIFEST_MISSING_PROVENANCE: one of `datasetSnapshots`, `codeVersion`, `configHash`, `inputRunIds` is missing or empty, or the core validator reports MISSING_PROVENANCE. Nothing is defaulted. A content-valid manifest with no upstream run IDs is also refused.
- RUN_MANIFEST_INVALID: any other core validator violation, including ID_MISMATCH (the runId is not the content address).
- RUN_MANIFEST_NOT_CANONICAL: the bytes are not `CoreJson.encode`, so the logged and stored content hash always identifies the S3 object.
- RUN_NOT_COMMITTED: the commit marker is absent. A malformed, foreign or unanchored marker is refused with the existing `LOAD_EXPORT_*` codes.

ITEM 2: OTHER RUNTIME PATHS THAT NEED A MANIFEST NOTHING WRITES
- None besides the graph run. `RunLedgerRepository.getManifest` has exactly one caller in rag and services: `Composition.binding` (modules/services/.../runtime/Composition.scala:352), for `servicesRuntime.binding.graphRunId`.
- ER run: `CollaborationWorkflow.forErRun` calls `storage.researcherNameIndex(erRunId)`, which reads EntityLinkCache (EL4/EL5), written by `name-index-load`. It does not read the RunLedger.
- jobs-api (`Composition.readOnly`, stored answers only) and explain-api / evidence-api read queryAudits, querySessions and evidenceBundles. None of them reads the RunLedger.
- The other RunLedger records (embedding claims and budget, Neptune LOAD/SUBMIT claims) already have production writers (embed-*, neptune-load).
- So no stage argument was added. Not done, and outside my scope: checking that `binding.erRunId` is among the graph manifest's `inputRunIds`. If that is wanted, it would be service-engineer's work.

ITEM 5: INTERFACE FOR INFRA-ENGINEER (work order 03)

Container command. Same shape as `local.cmd_metrics` in infra/terraform/workflow.tf, on the existing `storage-loader` task definition with the same environment (SCHOLARCHAIN_CONFIG_FILE plus the SCHOLARCHAIN_* placeholders):
'<task_bound>', 'java', '-cp', '<services_image_jar>', 'scholarchain.storage.cli.StorageLoaderMain', 'record-run-manifest',
'--graph-run-id', $.records.spark.parsed.runId,
'--graph-run-dir', $.records.spark.parsed.runDirectory

Inputs:
- `--graph-run-id` comes from Spark stage record field `runId` (`local.spark_run_id`).
- `--graph-run-dir` comes from Spark stage record field `runDirectory` (`local.spark_run_dir`). It must be exactly `s3://<storage.graphBucket>/graph/spark-graph-analytics/run=<runId>/`.
- There is no `--max-rejects` flag. Passing it is "unknown flag" and exits 2.
- A task bound of a few minutes is enough: three small GETs and two DynamoDB calls.

Exit codes:
| Code | Meaning |
|---|---|
| 0 | Recorded: `details.outcome` CREATED (`loaded` 1), or already present with identical content, UNCHANGED (`skipped` 1). Replays and retries are safe. |
| 1 | Internal error. |
| 2 | Usage: bad run ID, missing flag, unknown flag, or a directory that is not the canonical graph run directory. Nothing was read. |
| 3 | Configuration error. |
| 4 | Manifest refused (any code above). Nothing was written. |
| 5 | Store failure: S3 or DynamoDB access denied, throttled after retries, or transient. Nothing was written, or an earlier identical write stands. |
| 8 | CONFLICT, operator action: the run already holds a different MANIFEST item, or the read-back differs or is corrupt. The stored item is never overwritten. |

Codes 6 and 7 are never returned. The last stdout line is the `storage-loader-summary-v1` JSON.

AWS actions:
- s3:GetObject on `arn:aws:s3:::<graph bucket>/graph/spark-graph-analytics/run=*/*`. The exact keys are `run-manifest.json`, `load-exports/_manifest.json` and `graph-analytics-manifest.json`.
- s3:ListBucket on the graph bucket with `s3:prefix` like `graph/spark-graph-analytics/run=*`. The command never lists, but without ListBucket a missing key comes back as 403, which is exit 5 instead of the intended exit 4.
- dynamodb:PutItem on the run-ledger table, with condition `attribute_not_exists(runId)`.
- dynamodb:GetItem (consistent read) on run-ledger: on a failed condition, to compare the content hash, and for the read-back. No Query and no GSI.
- kms:Decrypt on the data key via s3 (SSE-KMS objects), plus the same via-dynamodb KMS use as the other run-ledger writers.
- No s3:PutObject (no rejects report), and no SQS, Neptune, Bedrock or S3 Vectors.
- From reading infra/terraform/iam.tf, the existing `loader` role already grants all of this: PipelineTables, ListRunDirectoryGraph, ReadRunDirectories and UseDataKeyThroughServices. So I expect no IAM change. infra-engineer should confirm.

Stage order:
- Put it right after CheckStageRecords and before MetricsLoad: `CheckStageRecords -> RecordRunManifest -> RecordRunManifestExit -> MetricsLoad`.
- Why:
  - It is the cheapest stage.
  - It refuses an uncommitted or provenance-less run before any loader writes anything.
  - It guarantees the manifest exists before any loader output can be served.
- Running it alongside MetricsLoad gains nothing.
- infra-engineer must add one ECS launch to `ecs_launches_worst_case` and the bound plus start margin to `pipeline_worst_case_seconds`.

COMMANDS RUN:
- Read-only: cat, sed -n, grep and awk over modules/storage, modules/core, modules/spark, modules/services, modules/rag, infra/terraform/workflow.tf and infra/terraform/iam.tf.
- `sbt -batch "storage/Test/compile" "storage/testOnly ...RecordRunManifestSuite ...LoaderCliSuite"`: first a test compile error, then 5 failures from a test-helper bug (my `edited` helper edited a copy). Both were fixed.
- `sbt -batch "storage/testOnly scholarchain.storage.cli.RecordRunManifestSuite"`: 19/19 passed.
- `sbt -batch check` (run 1): failed scalafmtCheck on my new files.
- `sbt -batch "storage/scalafmtAll"`: reformatted 3 files.
- `sbt -batch check` (run 2): everything passed except `scholarchain.rag.workflow.BenchmarkSuite`, one test timing out after 30 s during a 46-minute run. No assertion failed.
- `sbt -batch "rag/testOnly scholarchain.rag.workflow.BenchmarkSuite"`: 2/2 passed in 16 s on its own.
- `sbt -batch check` (run 3): passed.
- One earlier Bash heredoc was blocked by guard-dangerous (it falsely matched a gated script name). I did not retry it and wrote the file with the Write tool instead.

TEST RESULTS (sbt check run 3, exact lines from the log):
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] scalafmt: Checking 4 Scala sources (/home/daniel/Projects/ScholarChain)...
[info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain)...
Test run scholarchain.storage.cli.RecordRunManifestSuite finished: 0 failed, 0 ignored, 19 total 3.187s
[info] Passed: Total 381, Failed 0, Errors 0, Passed 381
[info] Passed: Total 381, Failed 0, Errors 0, Passed 381
[info] Passed: Total 140, Failed 0, Errors 0, Passed 140
[info] Passed: Total 444, Failed 0, Errors 0, Passed 444, Ignored 2
[info] Passed: Total 292, Failed 0, Errors 0, Passed 292, Ignored 3
[info] Passed: Total 196, Failed 0, Errors 0, Passed 196
[info] Passed: Total 116, Failed 0, Errors 0, Passed 116
[info] Passed: Total 137, Failed 0, Errors 0, Passed 137
[info] Passed: Total 286, Failed 0, Errors 0, Passed 286
[info] Passed: Total 15, Failed 0, Errors 0, Passed 15
[success] Total time: 598 s (0:09:58.0), completed Nov 14, 2026, 11:26:53 PM
[info] Passed: Total 5, Failed 0, Errors 0, Passed 5
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Nov 14, 2026, 11:26:53 PM
The background wrapper reported `exit=0`.

The feature tests (RecordRunManifestSuite) cover:
- Success writes the exact 7-attribute item: runId, recordKey MANIFEST, pipelineStage, stageSortKey, manifestUri, manifestJson, contentHash. The structured logs carry runId, manifestUri and contentHash.
- After the command, getManifest returns Some(manifest) with a valid runId and non-empty datasetSnapshots equal to the run's (what `GraphBinding.of` requires). Before the command it returns None.
- An identical replay exits 0 as UNCHANGED, with DynamoDB writeCount unchanged.
- A different stored manifest exits 8 with the item untouched. So does a matching hash with a corrupt payload.
- Each of these exits 4 with nothing written, asserting its own problem code: runId mismatch, datasetSnapshots missing or empty, codeVersion / configHash / inputRunIds missing, empty inputRunIds, missing S3 object, malformed JSON (3 variants), unsupported schema, ID_MISMATCH, stage mismatch, non-canonical bytes, uncommitted / foreign / unanchored commit marker.
- A non-canonical or foreign run directory, a missing flag, or a bad run ID exits 2.
- An S3 AccessDenied exits 5. A DynamoDB AccessDenied exits 5 with nothing written, and the retry then succeeds.

VALIDATION RESULTS: scalafmtCheck passed in sbt check run 3. No AWS integration profile was run (the work order does not approve one).

IDEMPOTENCY AND BOUNDS EVIDENCE:
- The write is ImmutableWrites put-if-absent (`attribute_not_exists(runId)`). On a failed condition, a consistent GetItem compares contentHash: equal is UNCHANGED, different is CONFLICT (exit 8), and nothing is overwritten.
- The read-back makes sure the stored item decodes and equals the S3 manifest.
- The content hash is `ContentHash.ofText(CoreJson.encode(manifest))`, which equals the sha256 of the S3 object because canonical bytes are enforced.
- Bounds: at most 3 GETs, each capped at 4 MiB. 1 PutItem and at most 2 GetItems, using the configured retry policy. No listing, no part-file reads.
- No secrets or configuration values are logged; the test asserts that no role ARN or account ID appears in the output.

ASSUMPTIONS:
- Spark keeps writing `run-manifest.json` as exact `CoreJson.encode` bytes. If that changes, the command refuses with NOT_CANONICAL (fail closed).
- The graph stage directory is fixed as `spark-graph-analytics`, matching CheckStageRecords' StringMatches pattern.
- A graph run must have non-empty `inputRunIds` (it is always built from the Hadoop and ER runs).

RISKS:
- `rag` BenchmarkSuite has a 30 s munit timeout that failed once under load in a full parallel `sbt check`. It passes alone in 16 s and passed in run 3. This is unrelated to this change, but it is flaky: route it to rag-engineer.
- If the loader role lacked s3:ListBucket on the graph prefix, a missing manifest would surface as exit 5 instead of exit 4. The current iam.tf grants it.

MANUAL ACTION REQUIRED:
- infra-engineer (work order 03) adds the RecordRunManifest state and its exit check, and updates the worst-case timing.
- After a pipeline run, the deployed services' `servicesRuntime.binding.graphRunId` must name the recorded run.
- The human ratifies and commits.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: contract tests and bounded load test, code review (code-reviewer on the four modules/storage files above), then infra-engineer work order 03.
```
