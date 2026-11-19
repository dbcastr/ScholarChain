# Phase 14 work order 02: storage-engineer (record the served graph run's manifest in RunLedger)

Routed by the orchestrator on 2026-11-14.
- Human decision: Option A, so the fix goes into C1, before deploy 1 and the pipeline run.
- Source: the blocker in agent-report-01.md, CONFIRMED in review-report-01.md.

```text
Use the storage-engineer agent for Phase 14 work order 02: add the production writer of the RunLedger MANIFEST item, so the deployed query services can bind to a graph run produced by the cloud pipeline.

Problem (confirmed by code-reviewer, docs/agent-runs/phase-14/review-report-01.md):
- Composition.binding (modules/services/.../runtime/Composition.scala:350-361) reads storage.runLedger.getManifest(servicesRuntime.binding.graphRunId). With no item it returns Left, and query-api and query-worker exit at startup (AwsRuntime.scala:55-65, 79, 114; ServiceProcess.scala:90-96, 110-115, 136-139).
- RunLedgerRepository.recordManifest (modules/storage/.../dynamodb/Repositories.scala:100) is the only writer of recordKey "MANIFEST", and only tests call it (DynamoSuite.scala).
- No pipeline stage writes the item: Spark makes no AWS call, and MetricsLoad, NameIndexLoad, EmbedEnqueue, EmbedWork and NeptuneLoad do not write it.

Required:
1. A new storage CLI step, reached through the storage loader entry point that the pipeline already runs (StorageLoaderMain, or the existing cli dispatcher in modules/storage/.../cli). It records a pipeline run's RunManifest in RunLedger through RunLedgerRepository.recordManifest:
   - It reads the run's committed manifest from its canonical S3 location. Use the Spark run directory graph/spark-graph-analytics/run=<id>/ and the manifest file the Spark stage writes there. Find the exact file and schema from modules/spark (for example LoadManifests and the run manifest writer) and the core RunManifest codec, through versioned data contracts only. Never import modules/spark.
   - It validates before writing: schema version; the runId in the file equals the requested runId; non-empty datasetSnapshots and full provenance (CLAUDE.md, Definition of Done item 3). A record without provenance is rejected, not defaulted.
   - The write is put-if-absent (ImmutableWrites). An identical replay is an idempotent success. A different manifest for the same runId is a conflict with a distinct non-zero exit code, and nothing is overwritten.
   - manifestUri is the s3:// URI the manifest was read from.
2. Check whether any other runtime path needs a RunLedger manifest that nothing writes (for example the ER run behind CollaborationWorkflow.forErRun or servicesRuntime.binding.erRunId, or anything jobs-api or evidence-api read). If one does, the same command covers it (for example with a stage argument), or you report it.
3. Exit codes and logging follow the existing storage loader conventions (the codes MetricsLoad and NameIndexLoad use). Structured log lines carry the run ID, the manifest URI and the content hash, and never secrets.
4. Feature tests in modules/storage/src/test/** that would fail if the behaviour broke:
   - success writes the exact item;
   - an identical replay is idempotent;
   - a different manifest is a conflict with nothing overwritten;
   - runId mismatch, a missing or empty datasetSnapshots, missing provenance, a missing S3 object and malformed JSON are each rejected with their exit codes;
   - after the command, getManifest returns what Composition.binding needs.
   Use the existing local fakes for S3 and DynamoDB.
5. Return the exact interface infra-engineer needs to add this step to the Step Functions pipeline (work order 03):
   - the command line (container command and arguments), and the inputs it takes (run ID, and which stage record field supplies it);
   - exit codes and their meaning;
   - the AWS actions it needs, and on which resources (s3:GetObject on which prefix, kms:Decrypt, dynamodb:PutItem with a condition on run-ledger, and any read);
   - where in the stage order it belongs and why. Expected: after CheckStageRecords and before or alongside MetricsLoad, so the manifest exists before any loader output is served.

Do not touch: infra/**, scripts/**, any other module, or constitutional files. If a core type change is needed, return BLOCKED-ON domain-engineer with the exact change; do not edit modules/core.

Definition of done: sbt check passes from the repository root (paste the exact output), and the report contract (docs/agents.md section 10) is complete, plus the item 5 interface.

Note: infra-engineer has an uncommitted, reviewed diff under infra/** and scripts/** (work order 01). Leave it alone. It is not yours, and sbt check does not depend on it.
```
