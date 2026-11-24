# Bounded pipeline run p15-10k-03: FAILED at EmbedEnqueue (exit 4, LOAD_EXPORT_OVER_LIMIT 1,065,082 > 1,000,000)

Operator: deploy-engineer. Machine evidence in this directory:

- `run-manifest.json` (bounded-pipeline-run-v5, sha256 8c890e155f2c8affbdafb7b4988e79375942acd5c99e6e2450b43390736bd6d5), written by `scripts/run-bounded-pipeline.sh`.
- `script-output.log` (sha256 12ca8a895494a3a99064b80052563e2bc06aaa60ab458804367041ab479047e9), the script's complete stdout and stderr.

The EMR stages (Hadoop, entity resolution with ER preflight v2, Spark), RecordRunManifest, MetricsLoad and **NameIndexLoad** all succeeded. The NameIndexLoad repair from p15-10k-02 worked: exit 0, 1,961 policy exclusions (all CONFLICT), 0 rejected. The run then failed at **EmbedEnqueue**, 4.4 s after it started and before any write. The Spark load export of this graph run declares 1,065,082 records, which is above embed-enqueue's export bound of 1,000,000. For the 10k input that bound is the shared `storageRuntime.load.maxRecords`, because `embedding_max_export_records_by_input["10k"]` is 0, so the flag is omitted. EmbedWork and NeptuneLoad were not reached. Nothing was enqueued or embedded, and Neptune was not loaded.

## Identity

| Field | Value |
|---|---|
| Run ID | p15-10k-03 |
| Execution | `arn:aws:states:us-east-1:577638354140:execution:scholarchain-course-pipeline:run-9ab70a8004d5-p15-10k-03` |
| Result | FAILED (script exit 70); execution started 09:07:31.6Z and stopped 10:04:08.1Z (56 min 36 s) |
| Environment, account, Region | course, 577638354140, us-east-1 |
| Code version P | 9ab70a8004d51e8786c3f2aca4b7d9643ca0df5e (HEAD 84bc5951f63610c2f2103684f8044e2829763461 = P plus the approval record only) |
| Deployed image C | 5f3eecf16c44553f31ddcf48747035967daf40ed (deploy 5; C..P has 12 paths, all under reports/ or docs/agent-runs/) |
| Approval record | docs/agent-runs/phase-15/pipeline-approval-p15-10k-03.md (approved_by Daniel, expires 2026-11-26T12:00:00Z, cost bound USD 10, neptune_load true) |
| Outputs file | reports/deployments/20261124T085001Z-5f3eecf16c44/outputs.json, sha256 7f1a957349c3bd2a943c90dcd19f85bcc25b777b8944d7ab6d67641c9b603c26 |
| Configuration | infra/config/scholarchain-config-course.yaml, sha256 a01f5d0f1ae78b05c89dbac28d75659266d121132d41d7d4abece1d4103028bf (input 10k), key config/course/a01f5d0f1ae78b05c89dbac28d75659266d121132d41d7d4abece1d4103028bf/scholarchain-config.yaml |
| Dataset snapshots | dblp 2026-10-03; orcid 2026-10-22; crossref 2026-11-23; openalex 2026-11-23 |
| Job jars (sha256) | hadoop 7307f529866bc9808506c6c7304d7fbb1936744b2425b9ae85921988472885a9; entity-resolution 549b7b4ac0920d7cba15d2c7b1971f58602094fabb24ddb637c00caf6033502b; spark-analytics 6f9eeb02dc4185fd7f4c80e64c801c19f4b040537a0d57e5ca58503c3db2386c. Uploaded to s3://scholarchain-course-artifacts-577638354140/releases/9ab70a8004d51e8786c3f2aca4b7d9643ca0df5e/ |
| Pipeline task definitions | storage-loader:18, embed-enqueue:18, embed-work:18 (from the outputs and the run manifest; the stopped tasks had aged out of ECS DescribeTasks by evidence time, so per-task revisions and digests were not re-observed) |
| EMR cluster | j-0620580AK03PG4UZMZW, emr-spark-8.1.0, NormalizedInstanceHours 48 |

## Preflight (all passed)

**Checked by deploy-engineer before the start (09:05Z).**

- `git status --porcelain` was empty. HEAD was 84bc595, and `git diff --name-only P HEAD` listed only the approval record.
- The outputs sha256 matched the record.
- STS showed account 577638354140 (read-only principal), Region us-east-1.
- Read-only AWS checks:
  - 0 RUNNING executions.
  - Embedding queue and DLQ: 0 visible, 0 in flight, 0 delayed.
  - No active EMR cluster.
  - Neptune `scholarchain-course-graph` was `available`, with writer scholarchain-course-graph-0.
  - Only alarm: query-api target-tracking AlarmLow, a normal scale-in signal.

**Script gates, all passed (see `script-output.log`).**

- Clean tree, and the record is bound to P.
- The outputs are bound to the record.
- run_id and the execution name were unused.
- The deployed configuration equals the committed one.
- C..P paths are limited to reports/ and docs/agent-runs/.
- Egress is present.
- The Neptune opt-in agrees with the deployment.
- The account matches.
- No graph lock on scholarchain-course-graph.
- **Jar provenance passed for all three jars:** each was built at P, not dirty, and newer than the commit and its build inputs.

## Stage timeline (UTC, 2026-11-24)

| Stage | Start | End | Duration | Outcome | Source |
|---|---|---|---|---|---|
| CreateCluster (j-0620580AK03PG4UZMZW) | 09:07:32.0 | 09:12:20.0 (ready) | 4 min 48 s | OK | EMR DescribeCluster |
| HadoopStage (step s-0724529YPR6BO12H5Q `hadoop-normalize`) | 09:12:27.7 | 09:28:11.9 | 15 min 44 s (record 09:12:28-09:28:10, 15 min 42 s) | COMPLETED; record SUCCEEDED; sub-stages RAN under this execution | ListSteps, hadoop.json |
| (gap: next step added) | 09:28:12 | 09:31:40 | 3 min 28 s | | ListSteps |
| EntityResolutionStage (step s-08053462DT8Z3972D7PK `entity-resolution`, `jvmMaxHeap 6g`) | 09:31:40.3 | 09:40:16.4 | **8 min 36 s** (record 09:31:41-09:40:14, 8 min 33 s; readMs 78,074, resolveMs 232,948, writeMs 95,815) | COMPLETED; record SUCCEEDED | ListSteps, entity-resolution.json |
| SparkStage (step s-07394112HV84E7KYXSC8 `spark-graph-analytics`) | 09:40:33.5 | 09:50:55.6 | 10 min 22 s (record 09:40:34-09:50:54, 10 min 20 s) | COMPLETED; record SUCCEEDED | ListSteps, spark.json |
| Cluster termination (normal path, USER_REQUEST by the state machine) | 09:50:55.6 | 09:55:34.8 | 4 min 39 s | TERMINATED; no manual termination | DescribeCluster |
| RecordRunManifest (task 5c5091a47e2042778ccf5c0cb40c3ece) | 09:56:52 (first log line) | 09:56:57 | durationMs 4,497 | exit 0; MANIFEST for graph run run-e59f99ab... CREATED, contentHash sha256:ed9ee3942538f596b10a887052dce53406c64fc7922eb734802bb21d380be492 | CloudWatch Logs |
| MetricsLoad (task c8902f7ea182494aabca5c5c6b3b9329) | 09:57:42 | 09:59:22 | durationMs 99,946 (1 min 40 s) | exit 0; 58,077 metric and 2,400 ranking items created, 0 rejected; 60,477 store calls, 0 retries, 0 throttled | CloudWatch Logs |
| NameIndexLoad (task 331b2ebdfcfc484a830c8525c518f941) | 10:00:06 | 10:02:46 | durationMs 159,523 (2 min 40 s) | **exit 0**; loaded 84,061, rejected 0, policyExclusions 1,961 | CloudWatch Logs |
| **EmbedEnqueue** (task aab7102e0f3a44ce8a3bf8818e384399) | 10:03:35 | 10:03:40 | **durationMs 4,407 (4.4 s)** | **exit 4 FAILED**: LOAD_EXPORT_OVER_LIMIT | CloudWatch Logs |
| EmbedWork, NeptuneLoad | | | | **Not reached**: no embed-work log stream, and no storage-loader stream after NameIndexLoad | CloudWatch DescribeLogStreams |
| Execution end | | 10:04:08.1 | 56 min 36 s total | FAILED | ListExecutions |
| Run manifest recorded | | 10:04:15 | | | run-manifest.json |

The start and end times of the ECS stages are the first and last CloudWatch log events of each task. The ECS created, started and stopped times could not be read: the tasks had aged out of DescribeTasks when evidence was collected (about 11:40Z).

**EmbedEnqueue against the 900 s bound (decision-08): not measured.** EmbedEnqueue ran 4.4 s and refused the export before it rendered, selected or enqueued any unit. 4.4 s is far under 900 s, but it is not evidence that the bound holds for a full enqueue. **EmbedWork drain duration: not measured** (not reached).

## Failure evidence (for the owning agents)

**Failed stage:** EmbedEnqueue, ECS task aab7102e0f3a44ce8a3bf8818e384399, task definition scholarchain-course-pipeline-embed-enqueue:18, exit code 4.

**CloudWatch Logs:** `/scholarchain/course/ecs/pipeline-embed-enqueue`, stream `pipeline/embed-enqueue/aab7102e0f3a44ce8a3bf8818e384399` (3 events):

```
embed-enqueue: Spark load export s3://scholarchain-course-graph-<account-id>/graph/spark-graph-analytics/run=run-e59f99abe531ccf96297f9d7d87012aaf063fc3171ab0e9c0bfcd27d8297410c/ refused: LOAD_EXPORT_OVER_LIMIT 1065082 records declared > maxRecords 1000000
{"schemaVersion":"rag-embedding-summary-v1","command":"embed-enqueue","status":"FAILED","exitCode":4,"runId":null,"loaded":0,"skipped":0,"rejected":0,"durationMs":4407,
 "details":{"graphRunId":"run-e59f99abe531ccf96297f9d7d87012aaf063fc3171ab0e9c0bfcd27d8297410c","modelVersion":"amazon.titan-embed-text-v2:0/titan-text-v2-codec-v1/dim-1024/norm/float","exportMaxRecords":1000000},
 "error":"Spark load export ... refused: LOAD_EXPORT_OVER_LIMIT 1065082 records declared > maxRecords 1000000"}
```

**Where the bound comes from** (read-only inspection of the repository at P):

- `modules/rag/src/main/scala/scholarchain/rag/cli/EmbeddingCommands.scala:231-233` uses `--max-export-records` if given, else `storageRuntime.load.maxRecords`. The shared value is 1,000,000, per `infra/terraform/variables.tf:1032`.
- `infra/terraform/variables.tf:1037-1044`: `embedding_max_export_records_by_input` defaults to `samples = 0, "10k" = 0, "50k" = 2500000`. 0 omits the flag.
- `infra/terraform/workflow.tf:467-468` adds `--max-export-records` only when the value is above 0.
- For input 10k, embed-enqueue therefore runs with the 1,000,000 bound. This graph run's export (graph-nodes, graph-edges, coauthor-edges, researcher-metrics, semantic-summaries) declares 1,065,082 records. The comment at variables.tf:1031-1035 notes that an export above 1M needs a larger embed-enqueue task: 2,500,000 is the most an 8,192 MiB task holds.

**Likely owner: infra-engineer.** The fix is a Terraform variable value and possibly the embed-enqueue task size for input 10k, followed by a plan, human plan and cost approval, and a deploy. The change does not alter the rag run ID (EmbeddingCommands.scala:94-95). If the 1M default is meant to remain the design bound for 10k, the decision belongs to the human architect, with rag-engineer and storage-engineer as owners of the export contract. No agent repaired, reran or cleaned up anything.

## Counts

| Item | Value | Source |
|---|---|---|
| Mentions | 139,941 | ER stage record `resources.mentions` |
| ER candidates (pairs) | 842,092 | ER stage record `resources.candidates` |
| Researchers | Not observed (the curated ER outputs and the DynamoDB tables are KMS-encrypted for the read-only principal) | |
| Name-index candidates | candidatesBuilt 40,672 (created 40,672); name entries created 41,426; markers 1,963 (created 1,963); store calls 125,487, 0 retries, 0 throttled | NameIndexLoad summary |
| policyExclusions by outcome | **1,961 total: CONFLICT 1,961, REJECTED 0, UNRESOLVED 0** (excluded assignments by outcome: the same); rejected 0; rejectCodes {} | NameIndexLoad summary |
| Metric and ranking items | 58,077 metric items and 2,400 ranking items created (60,477 loaded), 0 rejected, 0 duplicates collapsed | MetricsLoad summary |
| Spark load export records declared | 1,065,082 | EmbedEnqueue error |
| Units generated | 0 (EmbedEnqueue refused before rendering) | EmbedEnqueue summary (`loaded 0`, `runId null`) |
| Vectors embedded | **0** against the 9,250 target and the 10,000 hard bound (not reached) | |
| Neptune nodes and edges loaded | **0 / 0** (NeptuneLoad not reached) | |

The new exclusions report exists: `s3://scholarchain-course-reports-577638354140/reports/storage-load/run=run-31771c68ec7bfa4e01c7000a7a5caff25e656ada8e76d9255e351cbe99aa5f3b/rejects/dynamodb-researcher-name-index.exclusions.jsonl` (2,291,819 bytes, 10:01:13Z). The rejects file `.../rejects/dynamodb-researcher-name-index.jsonl` is 0 bytes (10:02:47Z). As in p15-10k-02, markersBuilt (1,963) exceeds policyExclusions (1,961) by 2. This was recorded, not investigated.

## ER memory preflight

- Stage-record `erStderr.memoryPreflight`: `entity-resolution: memory preflight er-memory-preflight-v2: candidates=842092 mentions=139941 liveFloor=3.57 GiB recommendedXmx=5.35 GiB maxHeap=6.00 GiB verdict=OK`. This matches the expected line.
- Stage-record `memoryPreflight`: `{"version":"er-memory-preflight-v2","candidates":842092,"mentions":139941,"liveFloorGiB":3.57,"recommendedXmxGiB":5.35,"maxHeapGiB":6.00,"verdict":"OK"}`.
- `resources.maxHeapBytes` 6,442,450,944. JVM: /usr/lib/jvm/jre-17, Java 17, class version 61 (the jar is also 61).

## Neptune load result and lock state

- NeptuneLoad was **not reached**, so this run did not take the graph lock.
- The pre-start lock check (the script's consistent GetItem) found no lock.
- After the run, a read of the lock item (`scholarchain-course-artifact-registry`, artifactName `neptune-graph/scholarchain-course-graph`, version `CURRENT`) by the read-only principal was refused with KMS AccessDenied (key d1e38f78-5340-4ce6-8d89-8f409c292bf8). This was not worked around. **The post-run lock state was therefore not directly observed.** It is expected to be absent, because no neptune-load task ran. The human can confirm it with a decrypting profile.
- Neptune cluster status after the run: `available`.

## Queues, DLQs and alarms after the run (about 11:40Z)

| Queue | Visible | In flight | Delayed |
|---|---|---|---|
| scholarchain-course-embedding | 0 | 0 | 0 |
| scholarchain-course-embedding-dlq | 0 | 0 | 0 |
| scholarchain-course-query-job | 0 | 0 | 0 |
| scholarchain-course-query-job-dlq | 0 | 0 | 0 |

Alarms in ALARM: two query-api target-tracking `AlarmLow` alarms. One is `...-2d76ab58...`, in ALARM since 2026-11-23T22:48Z. The other is `...-f10b3b76...`, in ALARM since 2026-11-24T09:13Z. Both are normal scale-in signals for an idle service. No pipeline, DLQ or service-health alarm was in ALARM.

## Cost estimate (against USD 10)

| Item | Estimate |
|---|---|
| EMR: 2 x m5.xlarge on-demand (EC2 about $0.192/h plus EMR about $0.048/h each), 09:07:32-09:55:35, about 48 min | about $0.40 |
| ECS Fargate: 4 short pipeline tasks (about 5 min of task time in total) | under $0.05 |
| DynamoDB on-demand writes: about 186,000 store calls (60,477 + 125,487) | about $0.25-0.50 |
| NAT gateway hours and data, S3 requests, KMS requests, CloudWatch Logs | about $0.10-0.20 |
| Bedrock embedding | $0 (not reached) |
| **Run-attributable total** | **about $1 (well under USD 10)** |

The Neptune instance and the always-on services are standing costs, not attributed to this run. These are list-price estimates, not billing data.

## Output locations and run IDs

| Stage | Run ID | Location |
|---|---|---|
| hadoop | run-fe9eea10d75556ee7cabf216707ab3d0925bdfa020f366039af0e1955b6e6a96 | s3://scholarchain-course-curated-577638354140/curated/hadoop/run=run-fe9eea10.../snapshot=crossref-2026-11-23_dblp-2026-10-03_openalex-2026-11-23_orcid-2026-10-22 |
| entity-resolution | run-31771c68ec7bfa4e01c7000a7a5caff25e656ada8e76d9255e351cbe99aa5f3b | s3://scholarchain-course-curated-577638354140/curated/entity-resolution/run=run-31771c68.../ |
| spark | run-e59f99abe531ccf96297f9d7d87012aaf063fc3171ab0e9c0bfcd27d8297410c | s3://scholarchain-course-graph-577638354140/graph/spark-graph-analytics/run=run-e59f99ab.../ (run-manifest.json contentHash sha256:ed9ee394...) |
| rag-embedding | none (EmbedEnqueue `runId null`) | |
| stage records | | s3://scholarchain-course-reports-577638354140/reports/pipeline/run-9ab70a8004d5-p15-10k-03/ (hadoop.json, entity-resolution.json, spark.json) |
| EMR logs | | s3://scholarchain-course-logs-577638354140/logs/emr/ |

## KMS-encrypted evidence for the human (read with a decrypting profile)

These were not read and not worked around.

- **ER step stdout** (memory samples, GC log): `s3://scholarchain-course-logs-577638354140/logs/emr/j-0620580AK03PG4UZMZW/steps/s-08053462DT8Z3972D7PK/stdout.gz` (8,559 bytes). Same prefix: `stderr.gz` (231), `controller.gz` (1,344), `syslog.gz` (170).
- Hadoop and Spark step logs: `s3://scholarchain-course-logs-577638354140/logs/emr/j-0620580AK03PG4UZMZW/steps/s-0724529YPR6BO12H5Q/` and `.../steps/s-07394112HV84E7KYXSC8/`.
- **Step Functions history:** `GetExecutionHistory` for `arn:aws:states:us-east-1:577638354140:execution:scholarchain-course-pipeline:run-9ab70a8004d5-p15-10k-03`.
- Neptune graph lock item: table `scholarchain-course-artifact-registry`, key `{artifactName: neptune-graph/scholarchain-course-graph, version: CURRENT}`.

## Actions not taken

There was no rerun, repair, rollback or cleanup. EMR capacity, scaling, Terraform, scripts and configuration were not changed. The EMR cluster terminated through the state machine's normal path. The script prints "commit it before the next run" for the run manifest. Committing it is the human's action.
