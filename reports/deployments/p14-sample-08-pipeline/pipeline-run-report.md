# Bounded pipeline run p14-sample-08: execution report

Owner: deploy-engineer. Result: **COMPLETE**. The script exited 0 with `RESULT PASS execution run-b75d5aef8bc5-p14-sample-08 succeeded`.

This is the first cloud run in which every stage through EmbedWork succeeded.

- HadoopStage, EntityResolutionStage and SparkStage succeeded on EMR (Java 17).
- The state machine terminated the cluster through its normal `TerminateCluster` state.
- RecordRunManifest, MetricsLoad, **NameIndexLoad**, **EmbedEnqueue** and **EmbedWork** all succeeded on revision :9 tasks.
- **Repair 26 is confirmed in the cloud.** The ER run directory again holds 12 zero-byte S3 directory markers, and NameIndexLoad accepted the run (86 loaded, 0 rejected).
- EmbedWork needed two bounded sessions. Session 1 hit 497 Bedrock throttles and exited 9 (`INCOMPLETE`, stopped by messages in flight). The state machine's own `EmbedWorkExited9` -> `EmbedWorkSessionsLeft` -> `EmbedWorkWait` (20 min) path then ran session 2, which drained the queue. All 222 enqueued units were written, and the DLQ count is 0.
- NeptuneLoad did not run, as approved (`neptune_load: false`).

## Preflight (verified before execution)

| Item | Value |
|---|---|
| Working tree | clean (`git status --porcelain` empty) |
| HEAD (R) | `0458ee2fd7a28c5b453df85e0b769e6942ee9c92`. Its parent is P, and R..P is only `docs/agent-runs/phase-14/pipeline-approval-p14-sample-08.md` (the script's gate printed this) |
| Approved commit P (code version) | `b75d5aef8bc56974b520aa9db1cccb313cd338c3` |
| Deployed commit C (image tag) | `3d9675fc3812a48d7be17ced7dad9b0003ba7bb9` (plan 0f1faf98, deployment 20261118T043134Z-3d9675fc3812). C..P has 10 paths, all under `reports/` or `docs/agent-runs/` |
| Approval record | `docs/agent-runs/phase-14/pipeline-approval-p14-sample-08.md`: run_id p14-sample-08, approved by the human architect, expires 2026-11-21T00:00:00Z, cost bound USD 10, `neptune_load: false`, `pipeline_run_approved: true` |
| Outputs file | `reports/deployments/20261118T043134Z-3d9675fc3812/outputs.json`, sha256 `a074e8637549f679b0ddf09917abaa5fee7c17608547dd3dcbb198c3e9cb34dc` (equals the record) |
| Account / Region / environment | 577638354140 / us-east-1 / course. The record, the outputs and the caller agree. The inspection principal is `ScholarChain-READONLY` |
| Configuration | `infra/config/scholarchain-config-course.yaml` sha256 `afacc65229bf84ad0489d6f4eb78dc03bfb939400614956f75a12880a28f8cd0` = deployed (key `config/course/afacc652.../scholarchain-config.yaml`) |
| Pipeline task definitions (outputs) | storage-loader:9, embed-enqueue:9, embed-work:9 |
| Job jars (built at P, Git-Dirty false; the provenance gate passed) | hadoop `e7ac8ae09a9bfb13f4dfedc959072ebfff5e61ea37a153d211b16e1684581050`; entity-resolution `763102b0e3b72e8f45ad2699ec92b070091a6c8112383cf3d1a6c7dc9f1247cc`; spark-analytics `f93bb3804baeb36fb42b6bd86a9b7698bfbbe9b33ebd1428f6f88c4911694f09` |
| Pre-run state (read-only) | No active EMR cluster. No running ECS task. 6 earlier executions, none named run-b75d5aef8bc5-p14-sample-08. All 6 alarms OK |

All script gates passed. The jars and SHA256SUMS were uploaded to `s3://scholarchain-course-artifacts-577638354140/releases/b75d5aef8bc56974b520aa9db1cccb313cd338c3/`.

## Command

```text
scripts/run-bounded-pipeline.sh --env course --approval-record docs/agent-runs/phase-14/pipeline-approval-p14-sample-08.md --outputs-file reports/deployments/20261118T043134Z-3d9675fc3812/outputs.json
```

- The command ran with no wrapper, as a background tool call.
- It used the defaults: `--max-wait-minutes` 660, `--attempt 1`, `--adjudicator none`.
- Exit code **0**.
- The full output is in `reports/deployments/pipeline-runs/20261118T052900Z-b75d5aef8bc5-p14-sample-08/script-output.log`.

## Execution

| Item | Value |
|---|---|
| Execution | `arn:aws:states:us-east-1:577638354140:execution:scholarchain-course-pipeline:run-b75d5aef8bc5-p14-sample-08` |
| Input | `{codeVersion: P, attempt: "1", adjudicator: "none", neptuneLoad: false}` |
| Start / end | ExecutionStarted 04:43:25.385Z; ExecutionSucceeded 05:28:41.930Z (2026-11-18 UTC) |
| Script | started 04:43:23Z (manifest `startedAt`); manifest recorded 05:29:05Z |
| Dataset snapshots (configuration) | dblp 2026-10-03, openalex 2026-10-14, orcid 2025-10-20, crossref 2026-10-21, opencitations 2026-09-08 |

The timeline comes from the vended log group `/aws/vendedlogs/states/scholarchain-course-pipeline`: 106 events, in streams `.../2026-11-18-04/00000000` and `.../2026-11-18-05/00000000`.

| State | Entered (UTC) | Exited (UTC) | Duration | Outcome |
|---|---|---|---|---|
| ValidateRunInput | 04:43:25.405 | 04:43:25.405 | 0 s | passed |
| CreateCluster (createCluster.sync) | 04:43:25.405 | 04:48:26.801 | 5 min 1.4 s | TaskSucceeded (cluster ready 04:47:42.3, 4 min 16.6 s after creation) |
| HadoopStage (addStep.sync) | 04:48:26.801 | 04:55:15.042 | 6 min 48.2 s | TaskSucceeded: step `s-010150738NJINA8WK6FG` COMPLETED |
| EntityResolutionStage (addStep.sync) | 04:55:15.042 | 04:56:15.515 | 1 min 0.5 s | TaskSucceeded: step `s-07830432Q2XMQ2S4H82` COMPLETED |
| SparkStage (addStep.sync) | 04:56:15.515 | 04:59:17.178 | 3 min 1.7 s | TaskSucceeded: step `s-05774051YE775FBE34QA` COMPLETED |
| TerminateCluster (terminateCluster.sync) | 04:59:17.178 | 05:00:18.625 | 1 min 1.4 s | TaskSucceeded (cluster TERMINATED 05:00:01.0) |
| ReadEntityResolutionRecord / ReadSparkRecord / CheckStageRecords | 05:00:18.625 | 05:00:19.180 | 0.6 s | succeeded (records 790 B and 778 B) |
| RecordRunManifest (ecs runTask.sync) | 05:00:19.180 | 05:01:12.120 | 52.9 s | TaskSucceeded, exit 0, outcome CREATED |
| MetricsLoad (ecs runTask.sync) | 05:01:12.120 | 05:02:38.459 | 1 min 26.3 s | TaskSucceeded, exit 0, 720 loaded |
| NameIndexLoad (ecs runTask.sync) | 05:02:38.459 | 05:03:38.593 | 1 min 0.1 s | **TaskSucceeded, exit 0, 86 loaded** |
| EmbedEnqueue (ecs runTask.sync) | 05:03:38.593 | 05:04:41.521 | 1 min 2.9 s | **TaskSucceeded, exit 0, 222 enqueued** |
| EmbedWorkInit (Pass) | 05:04:41.521 | 05:04:41.521 | 0 s | |
| EmbedWork, session 1 (ecs runTask.sync) | 05:04:41.521 | 05:07:09.234 | 2 min 27.7 s | TaskFailed: container exit **9** (`INCOMPLETE`, stopped by messages-in-flight), routed by design |
| EmbedWorkExitCode / EmbedWorkExited9 / EmbedWorkSessionsLeft | 05:07:09.234 | 05:07:09.234 | 0 s | sessions remained |
| EmbedWorkWait (Wait) | 05:07:09.234 | 05:27:09.325 | 20 min 0.1 s | |
| EmbedWorkNextSession (Pass) | 05:27:09.325 | 05:27:09.325 | 0 s | |
| EmbedWork, session 2 (ecs runTask.sync) | 05:27:09.325 | 05:28:41.821 | 1 min 32.5 s | **TaskSucceeded, exit 0, queue drained** |
| EmbedWorkExit (Choice) -> PipelineSucceeded (Succeed) | 05:28:41.821 | 05:28:41.821 | 0 s | ExecutionSucceeded |
| NeptuneLoad | not entered | | | `neptuneLoad` false |

EmbedWork in total, including the wait, ran from 05:04:41.5 to 05:28:41.8: **24 min 0.3 s**.

## Run IDs and output locations

| Stage | Run ID | Run directory | Objects / bytes (ListObjectsV2) |
|---|---|---|---|
| Hadoop | `run-67771513d0679ac7f028f28b4b71443fdd857e0f17e70460727dbebb22f0fccf` | `s3://scholarchain-course-curated-577638354140/curated/hadoop/run=run-67771513d0679ac7f028f28b4b71443fdd857e0f17e70460727dbebb22f0fccf/snapshot=crossref-2026-10-21_dblp-2026-10-03_openalex-2026-10-14_opencitations-2026-09-08_orcid-2025-10-20` | 73 / 710,381 B (normalize 31, teams 17, blocking 9, reports 6, identifiers 5, candidates 3, run-manifest.json, graph-export-manifest.json). **No directory markers** |
| Entity resolution | `run-19fac4e6bd8f7f78cba4208025ac8dcb8d27a11f6ef09f0a3a4c7c4534519adf` | `s3://scholarchain-course-curated-577638354140/curated/entity-resolution/run=run-19fac4e6bd8f7f78cba4208025ac8dcb8d27a11f6ef09f0a3a4c7c4534519adf/` | 24 / 448,588 B: 12 data and report objects plus **12 zero-byte directory markers**: the run root, `adjudication/`, `assignments/`, `decisions/`, `decisions/accepted/`, `decisions/conflict/`, `decisions/rejected/`, `decisions/unresolved/`, `pair-decisions/`, `rejects/`, `reports/`, `researchers/`. This is the same set of names as in sample-07. NameIndexLoad accepted them (repair 26) |
| **Spark graph** | **`run-ca9c3d303757ff3416c05498816b76591c6e63c00ff110cd29e5382812a3e765`** | `s3://scholarchain-course-graph-577638354140/graph/spark-graph-analytics/run=run-ca9c3d303757ff3416c05498816b76591c6e63c00ff110cd29e5382812a3e765/` | 127 / 1,331,684 B (graph-nodes 13, graph-edges 13, load-exports 13, semantic-summaries 11, researcher-metrics 7, coauthor-edges 7, bridges 7, path-evidence 7, supporting-work-ids 7, communities 6, components 6, distance-estimates 6, community-edges 5, load-manifests 5, temporal-changes 3, integrity-violations 2, reports 2, work-identity-links 2, edge-measure-exclusions 1, input-rejects 1, run-manifest.json, graph-analytics-manifest.json). **3 directory markers**: the run root, `load-manifests/`, `reports/`. MetricsLoad, NameIndexLoad and the embedding stages accepted them |
| RAG embedding | `run-e72907954ecc227b9c44a70ac30f7bfa74ae0a07365f71b2946421030943acc4` | `s3://scholarchain-course-rag-577638354140/semantic-context/rag-embedding/run=run-e72907954ecc227b9c44a70ac30f7bfa74ae0a07365f71b2946421030943acc4/` | 1 / 957 B (`run-manifest.json`, 05:04:02Z). No markers |
| Stage records | | `s3://scholarchain-course-reports-577638354140/reports/pipeline/run-b75d5aef8bc5-p14-sample-08/` | 3: hadoop.json 1841 B, entity-resolution.json 790 B, spark.json 778 B |
| Hadoop YARN marker | | `s3://scholarchain-course-reports-577638354140/reports/pipeline/hadoop-runs/run-67771513d0679ac7f028f28b4b71443fdd857e0f17e70460727dbebb22f0fccf.json` | 1379 B |

## Stage records

The script read the three records during its own run and embedded them whole in the run manifest.

- **hadoop**: SUCCEEDED, 04:48:28Z to 04:54:33Z (6 min 5 s). `mapreduceFramework: yarn`. YARN applications `application_1794977245128_0001` to `_0005` (normalize, identifiers, blocking, candidates, teams), all RAN and verified by this execution.
- **entity-resolution**: SUCCEEDED, 04:55:16Z to 04:55:57Z (41 s). `jvm` = `/usr/lib/jvm/jre-17`, source `hadoop-envvars`, specification 17, class version 61 = jar class version 61. No `failure` member.
- **spark**: SUCCEEDED, 04:56:16Z to 04:58:51Z (2 min 35 s). `jvm` is identical to the entity-resolution value. No `failure` member.

**The Hadoop, ER and Spark job counters were not read.** They are in `reports/*` inside each run directory, which is SSE-KMS (key d1e38f78-5340-4ce6-8d89-8f409c292bf8), and the read-only principal has no kms:Decrypt. I did not try to work around this. The loader summaries below give the downstream counts.

## Loader and embedding results (CloudWatch Logs)

| State | Log stream | Result |
|---|---|---|
| RecordRunManifest | `/scholarchain/course/ecs/pipeline-storage-loader` `pipeline/storage-loader/d80a353c885f41fb8280789a5e96565c` | OK, exit 0, loaded 1, outcome **CREATED**, 4.9 s. Manifest `.../run=run-ca9c3d30.../run-manifest.json`, content hash `sha256:c710db0a229c9e3067697e2577a97fb85275272aa427fe348aaec0a14711a1a7`. Code version P, 5 dataset snapshots, input runs = the ER and Hadoop run IDs above |
| MetricsLoad | `.../pipeline-storage-loader` `pipeline/storage-loader/e9f0abd8a78241fc86851c7a8dddad10` | OK, exit 0, **loaded 720** (metric items created 80, ranking items created 640), skipped 0, **rejected 0**, duplicates 0, 12.5 s. Run: the graph run |
| NameIndexLoad | `.../pipeline-storage-loader` `pipeline/storage-loader/11afdb959ecd4f1eaf663d01d8c92b85` | OK, exit 0, **loaded 86** (42 candidates created, 44 name entries created, 0 markers), skipped 0, **rejected 0**, reject codes `{}`, `erPolicyVersion` er-policy-v2, 9.0 s. Run: the ER run |
| EmbedEnqueue | `/scholarchain/course/ecs/pipeline-embed-enqueue` `pipeline/embed-enqueue/c9c1e7e5c0da40a6ad62759c91a5542e` | OK, exit 0. Graph run -> RAG run `run-e7290795...`. **222 units prepared and 222 enqueued** (resent 0, already 0, unchanged 0, rejected 0, render rejects 0, budget refused 0) in 23 send requests. Per type: researcher-profile 80, community-summary 40, collaboration-path 35, topic-summary 32, work-summary 23, institution-summary 12. About 34,132 estimated tokens (cap 10,000,000), estimated USD 0.00068 at list price. 20.5 s |
| EmbedWork session 1 | `/scholarchain/course/ecs/pipeline-embed-work` `pipeline/embed-work/af54467f09fb420b8a9b9297d87ea24a` | **INCOMPLETE, exit 9**: `stopped by messages-in-flight before the queue drained; rerun to continue`. Received 222, **written 143**, deleted 143, retried later 79, dead-lettered 0. Bedrock: 640 calls, 143 succeeded, **497 transient failures**, 418 retries, 0 permanent failures, 18,273 input tokens. Backlog at the stop: 2 visible, 78 in flight. 23 slices, 100.2 s. 1 facet truncation |
| EmbedWork session 2 | `.../pipeline-embed-work` `pipeline/embed-work/5679c1acf86944ff939004c8fa1d53b3` | OK, exit 0, `stoppedBy: queue-drained`. Received 79, **written 79**, deleted 79, dead-lettered 0. Bedrock: 79 calls, 79 succeeded, 0 transient failures, 9,445 input tokens. Backlog 0/0/0. 8 slices, 42.0 s. 1 facet truncation |

**Embedding totals:**
- Model `amazon.titan-embed-text-v2:0`. Model version string: `amazon.titan-embed-text-v2:0/titan-text-v2-codec-v1/dim-1024/norm/float`.
- **222 enqueued, 222 vectors written** (143 + 79), 0 dead-lettered.
- 27,718 Bedrock input tokens. The workers estimated USD 0.00055 at list price.

The worker bounds were the same in both sessions: max messages 15000, max duration 900 s, concurrency 4, receive batch 10, max input tokens 5,000,000, max dead letters 0.

**The transient failures were Bedrock throttles.** CloudWatch `AWS/Bedrock` for ModelId `amazon.titan-embed-text-v2:0` shows these values:
- 05:05 window: Invocations 143, InvocationThrottles 497.
- 05:25 window: Invocations 79, no throttles.
- InvocationClientErrors and InvocationServerErrors: none in either window.

**Queues after the run:**
- `scholarchain-course-embedding`: 0 visible, 0 not visible, 0 delayed.
- `scholarchain-course-embedding-dlq`: **0** visible, 0 not visible, 0 delayed.

**Vector indexes:** the vector bucket `scholarchain-course-vectors-577638354140` has 5 indexes: collaboration-community-v1, collaboration-path-v1, paper-abstract-v1, researcher-profile-v1, topic-institution-summary-v1.
- **KMS denied the vector listing.** `s3vectors ListVectors` returned AccessDeniedException for every index: `ScholarChain-READONLY` is not authorized to perform kms:Decrypt on key `arn:aws:kms:us-east-1:577638354140:key/d1e38f78-5340-4ce6-8d89-8f409c292bf8`. I did not work around this.
- Per-index vector counts are therefore UNVERIFIED by direct listing. The written count of 222 comes from the worker summaries.

## ECS pipeline tasks (task-definition revisions actually used)

Every task was started by AWS Step Functions in cluster `scholarchain-course-cluster`. All used image `577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services:3d9675fc3812a48d7be17ced7dad9b0003ba7bb9`, digest **`sha256:b042fa0ea7835a56724ef477e1d6c999bbfdb7343b4bbcf1904debe3eb6a8e2a`**. This matches the deployed digest. All ran on revision **:9**, as expected, so the embed-enqueue and embed-work revisions are confirmed by a run for the first time.

| State | Task | Task definition | CPU / MiB | Created / started / stopped (UTC) | Exit |
|---|---|---|---|---|---|
| RecordRunManifest | `d80a353c885f41fb8280789a5e96565c` | `scholarchain-course-pipeline-storage-loader:9` | 1024 / 4096 | 05:00:20.2 / 05:00:39.2 / 05:01:10.9 | 0 |
| MetricsLoad | `e9f0abd8a78241fc86851c7a8dddad10` | `scholarchain-course-pipeline-storage-loader:9` | 1024 / 4096 | 05:01:15.1 / 05:02:01.3 / 05:02:37.3 | 0 |
| NameIndexLoad | `11afdb959ecd4f1eaf663d01d8c92b85` | `scholarchain-course-pipeline-storage-loader:9` | 1024 / 4096 | 05:02:39.4 / 05:03:03.2 / 05:03:37.4 | 0 |
| EmbedEnqueue | `c9c1e7e5c0da40a6ad62759c91a5542e` | `scholarchain-course-pipeline-embed-enqueue:9` | 1024 / 4096 | 05:03:39.7 / 05:03:56.6 / 05:04:40.3 | 0 |
| EmbedWork 1 | `af54467f09fb420b8a9b9297d87ea24a` | `scholarchain-course-pipeline-embed-work:9` | 1024 / 2048 | 05:04:42.8 / 05:05:02.8 / 05:07:08.0 | 9 |
| EmbedWork 2 | `5679c1acf86944ff939004c8fa1d53b3` | `scholarchain-course-pipeline-embed-work:9` | 1024 / 2048 | 05:27:10.2 / 05:27:33.4 / 05:28:40.1 | 0 |

Commands, from the task overrides:
- **storage-loader:** `record-run-manifest`, `metrics-load --max-rejects 0`, and `name-index-load --max-ids-per-list 100 --max-rejects 0`, each with the run IDs and run directories above.
- **embed-enqueue:** `embed-enqueue --graph-run-id <graph run> --graph-run-dir <graph dir> --code-version 3d9675fc3812a48d7be17ced7dad9b0003ba7bb9 --attempt 1 --max-units 20000 --max-estimated-tokens 10000000 --max-rejects 0`.
- **embed-work:** `embed-work --max-messages 15000 --max-duration-seconds 900 --max-input-tokens 5000000 --max-dead-letters 0`.

## EMR cluster

| Item | Value |
|---|---|
| Cluster | `j-01640662XCU1YN84FVI8` (`scholarchain-course-pipeline-run-b75d5aef8bc5-p14-sample-08`), emr-spark-8.1.0, Spark 4.1.1, us-east-1c, instance groups |
| Created / ready / ended | 04:43:25.682Z / 04:47:42.284Z / 05:00:01.030Z (lifetime 16 min 35 s) |
| Termination path | TERMINATED, `USER_REQUEST`. The "user" is the state machine's normal `TerminateCluster` state: CloudTrail `TerminateJobFlows` at 04:59:17Z by `arn:aws:sts::577638354140:assumed-role/scholarchain-course-pipeline-states/...`. Nobody terminated it manually |
| Steps | `hadoop-normalize` `s-010150738NJINA8WK6FG` COMPLETED (04:48:27.6 to 04:54:35.8, 6 min 8.2 s); `entity-resolution` `s-07830432Q2XMQ2S4H82` COMPLETED (04:55:15.4 to 04:55:59.5, 44.1 s); `spark-graph-analytics` `s-05774051YE775FBE34QA` COMPLETED (04:56:16.0 to 04:58:54.1, 2 min 38.1 s) |
| Step logs (SSE-KMS) | `s3://scholarchain-course-logs-577638354140/logs/emr/j-01640662XCU1YN84FVI8/steps/<step-id>/` |
| Instances (m5.xlarge, on demand) | primary `i-0ef3210f9f1498965` (ig-04772572EM377P06T48M) 04:43:33.3 to 05:00:01.0; core `i-03aa46a11d6bb65bd` (ig-08165331Y8EDPAD50O8J) 04:43:38.1 to 05:00:01.0. One core instance throughout. Unlike sample-07, no capacity change was observed. No agent changed capacity |
| NormalizedInstanceHours | 16 |
| Active clusters after the run | none |

## Health and alarms (at the end, read-only)

- All 6 alarms are **OK**:
  - `scholarchain-course-pipeline-failed`: OK since 03:46:10Z, not re-triggered.
  - `scholarchain-course-embedding-dlq-not-empty`: OK.
  - `scholarchain-course-dynamodb-read-throttles` and `scholarchain-course-dynamodb-write-throttles`: OK.
  - `scholarchain-course-query-job-backlog-age` and `scholarchain-course-query-job-dlq-not-empty`: OK.
- No ECS task is running, and no EMR cluster is active.
- The deployed services were not touched (services toggle off).

## Per-stage durations (summary)

| Stage | State duration | Notes |
|---|---|---|
| ValidateRunInput | 0 s | |
| CreateCluster | 5 min 1.4 s | ready after 4 min 16.6 s |
| HadoopStage | 6 min 48.2 s | step 6 min 8.2 s; record 6 min 5 s |
| EntityResolutionStage | 1 min 0.5 s | step 44.1 s; record 41 s |
| SparkStage | 3 min 1.7 s | step 2 min 38.1 s; record 2 min 35 s |
| TerminateCluster | 1 min 1.4 s | cluster ended 05:00:01.0 |
| Record reads and check | 0.6 s | |
| RecordRunManifest | 52.9 s | task run 31.8 s; loader 4.9 s |
| MetricsLoad | 1 min 26.3 s | task run 35.9 s (46 s provisioning); loader 12.5 s |
| NameIndexLoad | 1 min 0.1 s | task run 34.1 s; loader 9.0 s |
| EmbedEnqueue | 1 min 2.9 s | task run 43.8 s; enqueue 20.5 s |
| EmbedWork session 1 | 2 min 27.7 s | exit 9; task run 2 min 5.2 s; worker 100.2 s |
| EmbedWorkWait | 20 min 0.1 s | state machine's fixed wait between sessions |
| EmbedWork session 2 | 1 min 32.5 s | exit 0; task run 1 min 6.7 s; worker 42.0 s |
| Execution total | **45 min 16.5 s** | 04:43:25.4 to 05:28:41.9 |
| Script wall time | about 45 min 42 s | 04:43:23 to 05:29:05 |

## Cost estimate (UNVERIFIED list prices)

| Item | Usage | Estimate |
|---|---|---|
| EMR | About 32.8 instance-minutes of m5.xlarge (primary 16.5, core 16.4), or 0.55 h, at about USD 0.192/h EC2 plus USD 0.048/h EMR | about USD 0.13 |
| Fargate | Six tasks, about 5.6 task-minutes at 1 vCPU | under USD 0.01 |
| Bedrock Titan v2 | 27,718 input tokens | about USD 0.0006 |
| Small items | 807 DynamoDB writes, 222 S3 Vectors writes, about 23 SQS sends plus the receives and deletes, EBS, S3, KMS, Step Functions (106 events), CloudWatch | small |

The total is about **USD 0.20**, well under the USD 10 bound. The standing NAT gateway is not included; it accrues for the whole 45-minute window regardless.

## Evidence

- Run manifest: `reports/deployments/pipeline-runs/20261118T052900Z-b75d5aef8bc5-p14-sample-08/run-manifest.json` (sha256 `1d1e97bbef7710c09ff2b29707bfee38aa8e70f0f8522946fad7f6a56b095fab`). It is bounded-pipeline-run-v5, status SUCCEEDED, and embeds all three stage records.
- Script output: `reports/deployments/pipeline-runs/20261118T052900Z-b75d5aef8bc5-p14-sample-08/script-output.log` (sha256 `9bd5c20d0ef1ad04ec4821edd1f7717bf008205d0eeeb848aa38a2f547260ef1`).
- Archive: `reports/deployments/p14-sample-08-pipeline/evidence/` (archive.json sha256 `a665fc8a3f11123bd91e6972d6902675ede81c99a4fbf6590da0d0178105a78f`, SHA256SUMS sha256 `e37b80541af739724e146333313b129f01e0eff387843a5461cfa1fc096cff75`; `sha256sum -c` OK).
- This report: `reports/deployments/p14-sample-08-pipeline/pipeline-run-report.md`.

## Rollback and follow-up

There was nothing to roll back. No deployed service changed, and the cluster ended through the state machine's normal path. Run ID p14-sample-08 is consumed, and no further execution was started.

These effects persist, and all were written by idempotent loaders and workers:
- the RunLedger MANIFEST of graph run `run-ca9c3d30...`;
- 80 metric items and 640 ranking items;
- 42 name-index candidates and 44 name entries;
- 222 vectors for RAG run `run-e7290795...`;
- the Hadoop, ER, Spark and RAG outputs listed above.

**The Spark graph run ID is `run-ca9c3d303757ff3416c05498816b76591c6e63c00ff110cd29e5382812a3e765`.** It is the candidate for deploy 2's `services_graph_run_id`. Unlike sample-07's graph run, it has a recorded manifest, metrics, a name index and embeddings. It has no Neptune graph (`neptune_load: false`, Neptune toggle off).

Observations for the orchestrator. None of them failed the run.

1. **Bedrock throttling (verified).** At concurrency 4, session 1 hit 497 InvocationThrottles. The state machine's bounded-session design recovered: one 20-minute wait, then a second session. The wait added about 21.5 minutes of wall time. At larger scales this pattern will repeat, so tuning is worth a decision.
   - Options: worker concurrency or backoff (rag-engineer, `modules/rag`), the inter-session wait or the Bedrock quota (infra-engineer and the human).
2. **EmbedEnqueue gets `--code-version` = C (`3d9675f...`, the image tag), not P.** This follows the script header ("the services image stays C ... the run's code version is P"), because the embedding code runs from image C. I record it so that reviewers can confirm the intent. UNVERIFIED whether the RAG run ID should derive from C.
3. **The EmbedEnqueue summary logs its RAG run-manifest URI as `s3://scholarchain-course-rag-<account-id>/...`.** The object exists in the real bucket `scholarchain-course-rag-577638354140` (957 B). The placeholder is probably log redaction, but this is UNVERIFIED. If it is not intended, it goes to rag-engineer.
4. **Directory markers remain** (12 in the ER run directory, 3 in the Spark run directory), and the loaders and embedding stages now tolerate them. Whether the wrapper should stop producing them is optional hygiene for infra-engineer.
5. **Some reads need a human.** The job counters and the per-index vector listings need kms:Decrypt on key d1e38f78-5340-4ce6-8d89-8f409c292bf8.
