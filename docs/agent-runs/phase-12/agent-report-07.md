# Phase 12, agent report 07: rag-engineer (repair 05 step 3: D5 embedding entry points)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: rag-engineer
WORK ORDER: Phase 12 (reopened), repair 05, step 3 (D5). Add a runnable rag entry point that turns a completed pipeline run into vectors in S3 Vectors, and check the SparkStage mismatch.

Summary: I added one main class, `scholarchain.rag.cli.RagEmbeddingMain`, with two subcommands for the queued path. `embed-enqueue` is the producer, which did not have an entry point either. `embed-work` is a bounded worker session. `sbt check` passes (exit 0). rag needed no new configuration key, so nothing is blocked on domain-engineer and nothing is blocked on storage. The SparkStage mismatch is an infra defect; I did not edit infra (see BLOCKED-ON).

PATH CHOICE: queued only.
The existing contracts and configuration were built for this path:
- Terraform defines `aws_sqs_queue.embedding` with a redrive policy to `embedding_dlq`.
- The `aws_iam_role.loader` policy already grants SQS send, receive, delete and get-attributes, plus `bedrock:InvokeModel` on the embedding model ARNs.
- The config has `embeddingQueue` and `embeddingWorker`. The `core` rule `checkVisibilityTimeout` sizes the visibility timeout for a worker batch with per-call retries.
- storage's `EmbeddingEnqueuer` and `EmbeddingWorker` already provide the run budget, claim and sent records, EMB#DONE idempotency, the DLQ path and queue verification.

The direct path through `embedded-units-v1` and `vector-load` would leave that queue, its DLQ and the worker bounds unused, so I did not build it. storage's `EmbeddedUnitFile` stays available if it is ever needed.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/cli/EmbeddingCli.scala
  - `RagEmbeddingMain` and the dispatcher `EmbeddingCli`.
  - `EmbeddingExitCodes`: storage's codes plus 9.
  - `EmbeddingSummary`: schema `rag-embedding-summary-v1`.
  - `EmbeddingRuntime` (the test seam), `AwsEmbeddingRuntime`, `EmbeddingContext` and `OutputRedactor`.
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/cli/EmbeddingCommands.scala: `EnqueueCommand`, `WorkCommand` and `EmbeddingSteps`.
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/embedding/RetryingEmbedder.scala: retries transient Bedrock failures under `storageRuntime.retry`.
- /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/cli/EmbeddingCliSuite.scala: 16 feature tests.
- /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/cli/LoadExportWriter.scala: a test fixture that writes a `graph-load-export-v1` run directory (part files, `_manifest.json`, `graph-analytics-manifest.json` anchor) without Spark.

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/units/SemanticUnits.scala
  - Added `RagRun.parameters` and `RagRun.manifest`. `manifest` builds the `core` RunManifest of the rag run, checks it with the `core` validator (at least one dataset snapshot is required), and asserts its ID equals `RagRun.of`.
  - `RagRun.of` produces the same IDs as before.

COMMANDS RUN:
- `sbt -batch rag/compile`, twice. The first run failed on a discarded non-Unit value; I fixed it.
- `sbt -batch rag/Test/compile`, twice. The first run failed on one type error in a test; I fixed it.
- `sbt -batch "rag/testOnly scholarchain.rag.cli.EmbeddingCliSuite"`: 15/15. Then `sbt -batch rag/scalafmtAll` with the same testOnly: 16/16.
- `sbt -batch check`, run in the background with no timeout and logged to the scratchpad: exit 0.
- No sbt server is running; I used batch mode throughout and confirmed no sbt process was left. I made no AWS calls.

TEST RESULTS (final `sbt -batch check`, exit 0, 14 `[success]` steps, no `[error]`):
- `markTestAttempt: touched .claude/.last-test-attempt`
- `checkBuildPolicy: OK (14 projects; ...)`
- Passed totals, all with Failed 0 and Errors 0: 380, 380, 140, 196, 422 (2 ignored), 290 (3 ignored; this is rag, up from 274), 101, 137, 285, 15, 5.
- Final lines: `[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run` and `[success] Total time: 0 s, completed Nov 10, 2026, 6:21:34 PM`.
- Inside that run: `scholarchain.rag.cli.EmbeddingCliSuite finished: 0 failed, 0 ignored, 16 total`.

VALIDATION RESULTS (EmbeddingCliSuite: all fakes, real Titan V2 codec behind a fake InvokeModel; each test would fail if the entry point broke):
- **Usage (exit 2):** 19 argument cases, run with an empty environment, give exit 2 before any configuration read. No SQS request, no write, and the model client is never opened. Exit codes are distinct and documented.
- **Configuration (exit 3):**
  - config file variable unset;
  - placeholder variable unset (the message names the variable);
  - unsupported embedding model;
  - SQS client build failure (clients opened before it are closed).
- **Happy path end to end:**
  1. Spark run directory under `graph/spark-graph-analytics/` -> 40 rendered units -> rag run manifest at `semantic-context/rag-embedding/run=<id>/run-manifest.json` -> 40 SQS messages.
  2. `embed-work` -> 40 vectors, queue and DLQ empty, 40 Bedrock calls, tokens and USD reported.
  3. Every vector's metadata has the rag `runId`, a non-empty `sourceDatasets`, the model version and the text hash.
  4. Configured bounds beat looser flags.
- **Idempotent rerun:** a second enqueue sends 0 messages (40 already enqueued). A drained worker makes 0 calls. A third enqueue sends nothing. A duplicate delivery of finished work is deleted with no model call.
- **Provenance:** a `graph-nodes` row with null provenance, and a `semantic-summaries` row with no provenance key, each give exit 4 with MISSING_PROVENANCE. No message, text, manifest, report or vector is written.
- **Throttle then retry:** one ThrottlingException leads to 41 calls, `retries` 1, `retriedLater` 0, all 40 written, a backoff sleep, and an empty DLQ.
- **Throttling past the retry budget:** every message gets `maxAttempts` calls, the work is left for redelivery, and the session exits 9 with `stoppedBy` `messages-in-flight`. After the visibility timeout a rerun completes the work.
- **RetryingEmbedder unit test:** a permanent failure returns at once, and transient retries stop at `maxAttempts`.
- **Poison messages:**
  - A malformed body and every unit Bedrock refuses (ValidationException) go to the DLQ.
  - `--max-dead-letters 0` gives exit 4, and the codes MALFORMED_MESSAGE and EMBED_REJECTED are counted.
  - A content-addressed reject report is written under the rag run.
  - With a tolerance of 1, the session exits 0.
- **Bounds:** `--max-messages 10` gives exit 9 (INCOMPLETE) with 10 received, and a rerun drains the rest. `--max-input-tokens 1` stops after one slice of `receiveBatchSize` messages. The wall-clock bound stops at `max-duration`.
- **Enqueue caps and queue checks:** the unit and token caps refuse the run before any write. A queue redrive mismatch gives exit 8 before any write or model call.
- **Injection:** an instruction-like work title is embedded as data and appears on no output line.
- **Contracts:** `SparkStage == "spark-graph-analytics"`, the usage text names `graph/spark-graph-analytics/`, the rag manifest ID equals the run ID, and a run with no snapshots is refused. The AWS runtime builds its clients offline.
- **Every CLI call checks:** exactly one summary line, the storage-loader-summary-v1 field set, the status matches the exit code, and no line contains the account ID or an SQS URL.

ENTRY POINT INTERFACE (for infra-engineer):

Common to both commands:
- **Main class:** `scholarchain.rag.cli.RagEmbeddingMain <command> --flag value ...`, on the services image classpath (rag and storage are in the services assembly).
- **Environment:**
  - `SCHOLARCHAIN_CONFIG_FILE`, loaded with storage's `LoaderCli.loadConfig`.
  - Every `${SCHOLARCHAIN_*}` placeholder in that file. The document is resolved whole, so pass the same variable set as the services and the storage loaders.
  - Credentials come from the default chain (the ECS task role). No other variable is read.
- **Output:** the last stdout line is the summary, schema `rag-embedding-summary-v1`. It has the same keys and types as `storage-loader-summary-v1`; `status` is `OK`, `INCOMPLETE` (exit 9) or `FAILED`. Progress goes to stderr, with no retrieved text and no secret values. SQS URLs and the account ID are redacted.
- **Exit codes:**

| Code | Meaning |
|---|---|
| 0 | ok (enqueue done; worker drained) |
| 1 | internal error |
| 2 | usage |
| 3 | configuration or client build |
| 4 | input or contract violation, unit or token cap, or rejects or dead letters over the maximum |
| 5 | store, queue or model failure after retries |
| 8 | operator action (queue redrive mismatch, index bound to another model, conflict) |
| 9 | `embed-work` only: stopped at a bound, or messages still in flight; rerun to continue |

  Codes 6 and 7 are never returned.
- **KMS:** Decrypt and GenerateDataKey on the data key used by the S3 buckets (and by DynamoDB and SQS if they use a customer managed key).
- **Role:** the existing `loader` role's actions cover both commands, provided `local.embedding_model_arns` matches the configured embedding model ID.

Per command:

| | `embed-enqueue` | `embed-work` |
|---|---|---|
| Flags (all required) | `--graph-run-id <run-...>`; `--graph-run-dir s3://<graphBucket>/graph/spark-graph-analytics/run=<id>/` (checked against the configured bucket and the run ID); `--code-version <40-hex image Git SHA>`; `--attempt <1..1000>`; `--max-units <1..1000000>` (effective: min with `embeddingQueue.maxEnqueuePerRun`); `--max-estimated-tokens <1..2000000000>`; `--max-rejects <0..10000000>` | `--max-messages <1..1000000>` (effective: min with `embeddingWorker.maxMessages`); `--max-duration-seconds <1..86400>` (effective: min with `embeddingWorker.maxDurationMs`); `--max-input-tokens <1..2000000000>`; `--max-dead-letters <0..10000000>` |
| Config keys used | `configHash`, `application.region`, `application.awsAccountId`, `storage.graphBucket`, `storage.ragBucket`, `storage.reportsBucket`, `storageRuntime.{http,retry,load.maxRecords}`, `s3Vectors.*`, `dynamodb.tables.{runLedger,artifactRegistry}`, `embeddingQueue.*`, `models.embeddingModel` | `embeddingQueue.*`, `embeddingWorker.*`, `storageRuntime.{http,retry}`, `s3Vectors.*`, `storage.ragBucket`, `storage.reportsBucket`, `dynamodb.tables.{runLedger,artifactRegistry}`, `models.embeddingModel`, `application.region` |
| S3 | ListBucket and GetObject on the graph run directory (`load-exports/*`, `graph-analytics-manifest.json`). PutObject (If-None-Match), with GetObject/HeadObject on a 412, on `ragBucket/semantic-context/rag-embedding/run=*/run-manifest.json`, on `semantic-context/<index>/run=*/<chunkId>.json`, and on `reportsBucket/reports/storage-load/run=*/rejects/rag-embedding-enqueue-*.jsonl` | GetObject on `ragBucket/semantic-context/<index>/run=*/*`. PutObject (plus Get/Head on a 412) on `reportsBucket/reports/storage-load/run=*/rejects/rag-embedding-worker-*.jsonl` |
| SQS | GetQueueAttributes on the queue and the DLQ; SendMessage (batch) on the queue | ReceiveMessage, DeleteMessage (batch) and GetQueueAttributes on the queue; SendMessage and GetQueueAttributes on the DLQ |
| Bedrock | none | `bedrock:InvokeModel` on `arn:aws:bedrock:<region>::foundation-model/amazon.titan-embed-text-v2:0`. If a cross-Region profile ID is configured, also the inference-profile ARN and the foundation-model ARN in each Region of that profile |
| S3 Vectors | GetIndex, GetVectors (skip-unchanged check) and PutVectors (metadata refresh of unchanged units) on the configured indexes | GetIndex, GetVectors and PutVectors on the configured indexes |
| DynamoDB | GetItem, conditional PutItem and Query on RunLedger (EMB#CLAIM/SENT/BUDGET/DONE) and ArtifactRegistry (index-to-model binding) | GetItem, conditional PutItem and Query on RunLedger (EMB#DONE/ATTEMPT/DLQ) and ArtifactRegistry |
| Runtime bound | Bounded by the unit cap and the retry policy, but there is no in-process wall clock. Minutes for the course sample. Set the Step Functions/ECS timeout to about 3600 s | Receiving stops at min(flag, config) duration. One batch already in flight can still run up to `visibilityTimeoutSeconds` after that, plus a final GetQueueAttributes. Set the task timeout to at least duration + `embeddingQueue.visibilityTimeoutSeconds` + 60 s |
| Spend | No Bedrock call. Refused before any write if ceil(chars / 3) tokens exceeds `--max-estimated-tokens`. The summary reports `estimatedTokens`, `estimatedChars` and `estimatedUsdAtListPrice` | No new slice starts once the Bedrock-reported tokens reach `--max-input-tokens`. Overshoot is at most `receiveBatchSize` x 8192 tokens (81,920 tokens, about USD 0.0016, with batch 10). The summary reports `bedrock.{calls,inputTokens,inputChars,retries,estimatedUsdAtListPrice}` |
| Suggested size | 1 vCPU / 4 GB (heap about 75%). The verified export, up to 1 GiB compressed, is held in memory; use 8 GB if a run nears that cap | 1 vCPU / 2 GB (`embeddingWorker.concurrency` threads, small messages) |

Suggested Step Functions wiring: Spark -> `embed-enqueue` (pass the Spark run ID and URI) -> `embed-work`. Loop or retry `embed-work` while it exits 9, with a maximum iteration count. Any other non-zero code fails the run.

PROMPT AND MODEL VERSIONS:
- No prompt changed; `prompts/**` is untouched.
- Embedding model version label: `<models.embeddingModel>/titan-text-v2-codec-v1/dim-<s3Vectors.dimension>/norm/float`, recorded in every message, vector and the rag run manifest (`embeddingModelVersion`).
- Rag run manifest parameters: templateSet, chunkingPolicy, abstractPermission, textNormalization, exactMetricGuard, embeddingModelVersion.

GROUNDEDNESS AND RETRIEVAL RESULTS:
- Not affected: no change to retrieval, synthesis or verification, and the full rag suite passes (290, 3 ignored).
- Offline embedding results: 40 of 40 fixture units embedded; 0 unsupported or defaulted provenance; refused input gives exit 4 with zero writes.

ASSUMPTIONS:
1. **Bedrock throttling** is retried in place under `storageRuntime.retry` ("the existing retry policy"). The `core` visibility rule already budgets for those retries. When the retries run out, SQS redelivers the message, and the DLQ takes it after `maxReceiveCount` receives.
2. **Rag run identity:** the `--code-version` (image Git SHA) and `--attempt` flags supply the code version and attempt that the RunId needs. No configuration key exists for them.
3. **Reject reports** use content-addressed target names (`rag-embedding-enqueue-<16hex>`, `rag-embedding-worker-<16hex>`), so a retry never collides with an earlier report (storage's fixed names exit 8 in that case). Worker rejects that have no run ID (a malformed body) are counted in the summary only; they are still in the DLQ.
4. **Worker slices:** each slice is one receive, and each slice re-verifies the queue (2 GetQueueAttributes calls). The per-slice bounds come from a copy of the configuration tightened by the flags; the visibility rule inputs do not change.
5. **USD figures** use the documented Titan V2 us-east-1 list price and are for reporting only. No decision depends on the price.

RISKS:
- Neither entry point has run against real AWS; only fakes were used.
- The enqueue token estimate counts every prepared unit, even units a rerun would skip, so it over-states the spend. Reruns may need the same cap.
- `embed-enqueue` has no in-process wall-clock flag; the task timeout bounds it.
- Exit 9 for `messages-in-flight` relies on SQS approximate counts, which are eventually consistent. The effect is at most an extra rerun.
- Model notes, informational only; I changed nothing:
  - `BedrockConverseModel` sends only `temperature`, never `topP`, which is fine for Haiku 4.5. Haiku 4.5 refuses `temperature` and `top_p` together.
  - Haiku 4.5 on Bedrock is normally invoked through an inference profile ID (`us.`/`global.anthropic.claude-haiku-4-5-...`), not the bare model ID. The IAM policy for the services' Converse calls then needs the profile ARN and the foundation-model ARNs in every Region of that profile.
  - `StructuredCaller` rejects replies wrapped in code fences. If Haiku fences its JSON often, it will use up the retries (`maxWorkflowRetries` + 1) and abstain more.
  - `models.verificationModel` is not invoked anywhere in rag; verification is deterministic. The Haiku ID set there is unused at runtime.

MANUAL ACTION REQUIRED: none for rag. The usual human gates apply to infra-engineer's step 6 (task definitions, IAM, plan).

BLOCKED-ON OWNER: infra-engineer (step 6). This is downstream follow-up only; rag is not blocked.

BLOCKED-ON EVIDENCE:
1. **SparkStage mismatch: infra is wrong; rag, spark and storage agree.**
   - spark's `GraphAnalyticsPipeline.PipelineStage` is `"spark-graph-analytics"` (modules/spark/src/main/scala/scholarchain/spark/pipeline/GraphAnalyticsPipeline.scala:110). The `core` RunManifest written by Spark carries that stage.
   - storage's contract is `<zone>/<stage>/run=<runId>/`, with the stage equal to the manifest's `pipelineStage` (`S3Layout.runPrefix`; `RunManifestStore.put` uses `manifest.pipelineStage`).
   - The entity-resolution stage follows the same rule: stage `"entity-resolution"`, path `curated/entity-resolution/`.
   - The fix: `infra/emr/steps/scholarchain-stage.sh` line 131 should be `out_root="s3://${SCHOLARCHAIN_GRAPH_BUCKET}/graph/spark-graph-analytics/"` instead of `.../graph/spark/`.
   - Both rag entry points and storage's loaders take the run directory URI explicitly, so they work either way. The fix makes the layout consistent with the contracts.
   - A rag test pins the stage name.
2. **Step 6 additions:**
   - an ECS task definition family for `RagEmbeddingMain` (`embed-enqueue`, `embed-work`) on the `loader` role;
   - Step Functions stages after Spark, with the exit-9 loop;
   - the task timeouts in the table above.
   - The `loader` role comment in `infra/terraform/iam.tf` lines 307-309, which says no entry point exists yet, is now stale.

NEXT GATE: retrieval and groundedness evaluation, code review
```
