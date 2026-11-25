# Bounded pipeline run p15-10k-05: FAILED at NeptuneLoad (exit 4, LOAD_EXPORT_OVER_LIMIT 1,200,213 records declared > maxRecords 1,000,000); embedding goal met (10,250 Voyage vectors, 0 throttles, 0 dead letters)

Operator: deploy-engineer (Phase 15 work order 52). Machine evidence in this directory:

- `run-manifest.json` (bounded-pipeline-run-v5, sha256 0886a49cc9d23479168a1ca0708538bf81d8825641297c5a98d6aa1268fb60aa), written by `scripts/run-bounded-pipeline.sh`.
- `script-output.log` (sha256 0454e693d88272f68764b8374366daa02be31ec84a59fb91ed70d802500c7819), the script's complete stdout and stderr, copied verbatim from the background-task output file.

This was the first run on Voyage. Every stage before **NeptuneLoad** succeeded.
- **EmbedEnqueue** selected and enqueued **10,250 of 78,785** units in **671.6 s**, against the 1,200 s bound.
- **EmbedWork session 1** wrote **all 10,250 vectors** in 1,918 s with voyage-4-lite: 1,030 requests, **0 throttles, 0 transient failures, 0 retries, 0 dead letters, 0 budget refusals**. It exited 9 (INCOMPLETE, stoppedBy messages-in-flight) because SQS's approximate count still showed 50 visible, although all 10,250 messages had been received and deleted.
- After the 1,200 s wait, **session 2** found the queue empty and exited 0 (queue-drained).
- **NeptuneLoad** then refused the Spark load export before any Neptune or ledger write: `LOAD_EXPORT_OVER_LIMIT 1200213 records declared > maxRecords 1000000` (exit 4). The execution failed at 06:44:17.8Z.
- **The Neptune graph lock was not taken.** neptune-load opens and bounds the export before it writes any Neptune file or ledger item and before it takes the lock (LoaderCommands.scala:125-136). Exits 5, 6 and 7 are the post-lock codes; this run exited 4.

## Identity

| Field | Value |
|---|---|
| Run ID | p15-10k-05 |
| Execution | `arn:aws:states:us-east-1:577638354140:execution:scholarchain-course-pipeline:run-1948e70bdbdb-p15-10k-05` |
| Result | FAILED (script exit 70). Start 04:41:26.0Z, stop 06:44:17.8Z (2 h 02 min 52 s, ListExecutions). Manifest recorded 06:44:35Z. |
| Environment, account, Region | course, 577638354140, us-east-1 |
| Code version P | 1948e70bdbdbbadb46c545a14a2d37462cbae194. HEAD a9f2eafb951898f4ca6dcf0bb986f68a7be794f2 = P plus the approval record only. |
| Deployed image C | 7042af6c08c7625c32871c8c04bc58b497bf62a4 (deploy 8, Deploy B). C..P has 12 paths, all under reports/ or docs/agent-runs/ (script gate). |
| Approval record | docs/agent-runs/phase-15/pipeline-approval-p15-10k-05.md (approved_by Daniel, expires 2026-11-27T12:00:00Z, cost bound USD 10, neptune_load true) |
| Outputs file | reports/deployments/20261125T042437Z-7042af6c08c7/outputs.json, sha256 1f106c8deaf9f8bc240e8e796629d334afd56942c72bebadaebb8f9b7cd03c63 |
| Configuration | infra/config/scholarchain-config-course.yaml, sha256 02091909aa85ddf4c5fb4a8fba37785116393fdf5020a8ae9bb35205429dcec9 (input 10k) |
| Dataset snapshots | dblp 2026-10-03; orcid 2026-10-22; crossref 2026-11-23; openalex 2026-11-23 |
| Job jars (sha256, built at P, not dirty) | hadoop 6976eed83b2588287f926147b47b32d0711a281c49541da274d06c3a338acd8e; entity-resolution 373c23c149057bd44bd3c6852caf6562ce892fd74dce8dcce3d4e3e9d7b37e87; spark-analytics a54b367d6a123c6c8defa509e7d6ed1c45b7fa6f8571597c1b0f744732d169a5. Uploaded to s3://scholarchain-course-artifacts-577638354140/releases/1948e70bdbdbbadb46c545a14a2d37462cbae194/ |
| Pipeline task definitions | storage-loader:21, embed-enqueue:21, embed-work:21 |
| Image digest observed (all 4 pipeline tasks still in ECS DescribeTasks) | sha256:bfe5f0ccc84f323dd5044127c3a534c3db0a11abad8117e4e046dde1b0930889 (embed-enqueue 97906c12…, embed-work 12f9d72f… and a1d31b04…, storage-loader neptune-load 1a3bfc81…) |
| EMR cluster | j-07286721K1F509HIM3J5, TERMINATED (USER_REQUEST, the state machine's normal path), NormalizedInstanceHours 48 |

## Preflight

**Checked by deploy-engineer before the start (04:41Z):**
- `git status --porcelain` was empty, and `git diff --stat P HEAD` listed only the approval record.
- The outputs sha256 matched the record. The record was unexpired.
- The script started at 04:41:24Z. In a read-only snapshot taken just after the start (04:41-04:42Z):
  - STS showed account 577638354140 (read-only principal);
  - the only RUNNING execution was this one;
  - all four queues and DLQs were at 0/0/0;
  - the only EMR cluster was this run's (STARTING);
  - the only alarm in ALARM was the query-api target-tracking AlarmLow `…-2d76ab58…`.

**Script gates (all passed, see `script-output.log`):**
- clean tree, and the record is bound to P;
- the outputs are bound to the record;
- the run_id and the execution name are unused;
- the deployed configuration equals the committed one;
- C..P only under reports/ and docs/agent-runs/;
- egress present;
- the Neptune opt-in agrees with the deployment;
- account;
- no graph lock on scholarchain-course-graph (`heldBeforeStart: false`);
- jar provenance for all three jars.

## Stage timeline (UTC, 2026-11-25)

| Stage | Start | End | Duration | Outcome | Source |
|---|---|---|---|---|---|
| CreateCluster j-07286721K1F509HIM3J5 | 04:41:26.3 | 04:46:13.6 (ready) | 4 min 47 s | OK | EMR DescribeCluster |
| Hadoop (s-0281239P4V6SH2NZ558) | 04:46:34.8 | 05:02:27.1 | 15 min 52 s | COMPLETED; record SUCCEEDED; 5 sub-stages RAN | ListSteps, manifest |
| Entity resolution (s-05596182OJS6WNUHAEQL, 6g) | 05:05:31.4 | 05:13:39.5 | 8 min 08 s (readMs 66,109, resolveMs 237,145, writeMs 81,849) | COMPLETED; SUCCEEDED | ListSteps, manifest |
| Spark (s-03786532W3GYL4HO7KZL) | 05:14:22.6 | 05:25:34.7 | 11 min 12 s | COMPLETED; SUCCEEDED | ListSteps, manifest |
| Cluster termination (normal path) | 05:25:35 | 05:29:44.7 | about 4 min 10 s | TERMINATED, USER_REQUEST | DescribeCluster |
| RecordRunManifest | 05:30:51 | 05:30:56 | durationMs 4,510 | exit 0; CREATED, contentHash sha256:03a941b25d93a7ba97c77f25398694f63197177cca451710ae7f24e25388b3b8 | CloudWatch Logs |
| MetricsLoad | 05:31:42 | 05:33:32 | durationMs 109,258 | exit 0 | CloudWatch Logs |
| NameIndexLoad | 05:34:17 | 05:37:03 | durationMs 165,078 | exit 0 | CloudWatch Logs |
| **EmbedEnqueue** (97906c12…) | 05:37:52.6 (ECS start) | 05:49:04.8 (summary); ECS stopped 05:49:29.8 | **durationMs 671,624 (11 min 12 s)** | **exit 0**. Selection done 05:40:22.9 (about 2 min 30 s), then 8 min 42 s of enqueueing (1,025 send requests) | CloudWatch Logs, ECS |
| **EmbedWork session 1** (12f9d72f…) | 05:49:59.7 | 06:21:58.6 (summary); ECS stopped 06:22:25.7 | durationMs 1,918,198 (31 min 58 s; session bound 3,300 s) | exit 9 INCOMPLETE (stoppedBy messages-in-flight); **all 10,250 written** | CloudWatch Logs, ECS |
| EmbedWorkWait | 06:22:25.7 | 06:42:27.9 (session 2 task created) | about 20 min (1,200 s) | | ECS |
| **EmbedWork session 2** (a1d31b04…) | 06:42:45.5 | 06:43:00.9 (summary); ECS stopped 06:43:26.7 | durationMs 14,846 | exit 0 OK, stoppedBy queue-drained, received 0 | CloudWatch Logs, ECS |
| EmbedWork session 3 | | | | Not needed (session 2 drained the queue) | |
| **NeptuneLoad** (storage-loader 1a3bfc81…) | 06:43:46.1 (ECS start) | 06:43:50.7 (summary); ECS stopped 06:44:16.6 | durationMs 4,162 | **exit 4 FAILED: LOAD_EXPORT_OVER_LIMIT** | CloudWatch Logs, ECS |
| Execution end | | 06:44:17.8 | 2 h 02 min 52 s | FAILED | ListExecutions |

- **EmbedEnqueue against the 1,200 s bound:** 671.6 s, which is 528 s (44 %) under the bound. No OOM was observed (8192 MiB task).
- **EmbedWork:** about 5.4 vectors per second in session 1. That is 1,030 requests over about 32 min, about 32 requests per minute against a client pacing limit of 1,000 RPM (pacingWaitMs 95).

## Failure evidence (for the owning agents)

**Failed stage:** NeptuneLoad, ECS task 1a3bfc8154804a2a9be9ea974e7b7844, scholarchain-course-pipeline-storage-loader:21, exit 4 (Input: input or contract violation), image sha256:bfe5f0cc….

The final log lines of CloudWatch stream `/scholarchain/course/ecs/pipeline-storage-loader` `pipeline/storage-loader/1a3bfc8154804a2a9be9ea974e7b7844`:

```
neptune-load: Spark load export s3://scholarchain-course-graph-577638354140/graph/spark-graph-analytics/run=run-6b5e4145…/ refused: LOAD_EXPORT_OVER_LIMIT 1200213 records declared > maxRecords 1000000
{"schemaVersion":"storage-loader-summary-v1","command":"neptune-load","status":"FAILED","exitCode":4,"runId":"run-6b5e41451f77…","loaded":0,"skipped":0,"rejected":0,"durationMs":4162,"details":{},"error":"… LOAD_EXPORT_OVER_LIMIT 1200213 records declared > maxRecords 1000000"}
```

**Root cause (from observed data and committed files):**
1. neptune-load bounds its four export inputs together (`graph-nodes`, `graph-edges`, `coauthor-edges`, `supporting-work-ids`) by `storageRuntime.load.maxRecords` (LoaderCommands.scala:125-126). It takes no per-command override such as embed-enqueue's `--max-export-records`. Its flags are graph-run-id, graph-run-dir, max-rejects, max-wait-seconds and poll-interval-seconds.
2. `infra/config/scholarchain-config-course.yaml:128` sets `storageRuntime.load.maxRecords: 1000000`. Its comment (lines 120-126) says the value "covers the Neptune planner of the smaller course input (its four inputs counted together, at most about 800k rows)". The 10k export actually declares **1,200,213** records for those four inputs, about 50 % above the estimate.
3. embed-enqueue reads five export datasets, a different set, and declared **1,065,082** under its own bound of 1,500,000, so it passed. That is why the two counts differ.
4. This is the first run in Phase 15 to reach NeptuneLoad. p15-10k-03 and -04 failed earlier, so the limit was never exercised on the 10k input before this run.

**Likely owners (no agent repaired, reran or cleaned up anything):**
- **infra-engineer**: `infra/config/scholarchain-config-course.yaml` (`storageRuntime.load.maxRecords`; the config is uploaded by Terraform, so a change needs a new plan and deploy). Alternatively, a neptune-load override argument in `infra/terraform/workflow.tf`, if storage-engineer adds one.
- **storage-engineer**: whether neptune-load should take its own export bound (like embed-enqueue's `--max-export-records`) instead of the shared loader bound, which also caps metrics, name-index and assignment loads.
- **human architect**: the choice between those two, the cost and plan approval, and a new pipeline approval record.
- Secondary, low priority, **rag-engineer**: session 1 exited 9 (stoppedBy messages-in-flight) on an approximate backlog of 50 visible after it had received and deleted all 10,250 enqueued messages. This cost one 20 min wait plus a 15 s session. It is harmless under the loop design, but the stop rule trusts SQS approximate counts.

## Embedding (EmbedEnqueue and EmbedWork)

**EmbedEnqueue summary** (stream `pipeline/embed-enqueue/97906c12c1674c42bb3a793278e22af5`):

| Field | Value |
|---|---|
| rag run ID | run-6f687d1dcd437158f3e9cc4bb3cfbb1817d0b803360d6192fe90229fd9e58536 |
| modelVersion | voyage-4-lite/voyage-codec-v1/dim-1024/norm/float (as expected) |
| exportRecordsDeclared / exportMaxRecords | 1,065,082 / 1,500,000 |
| unitsPrepared | 78,785 (researcher-profile 58,077, work-summary 10,633, community-summary 8,211, institution-summary 1,397, topic-summary 419, collaboration-path 48); renderRejected 0; assemblyProblems 0 |
| Selection (embedding-selection-v1) | target 10,250, **selected 10,250**, shortfall 0, unitCap 10,500. Per type: researcher-profile 7,016, work-summary 1,230, community-summary 1,025, institution-summary 512, topic-summary 419, collaboration-path 48. selectedChunkIdsSha256 sha256:bfcaf3ec4fbda09f2b762567b2f3d190c9b60f1911a0f718d50cd4eabe324eb5 |
| Enqueue | enqueued 10,250; resent 0; already 0; unchanged 0; refreshed 0; rejected 0; budgetRefused 0; sendRequests 1,025 |
| Tokens | estimatedTokens 3,093,529 (max 10,000,000); estimatedChars 9,270,418; estimated USD 0.0619 at list price |
| rag run manifest | s3://scholarchain-course-rag-577638354140/semantic-context/rag-embedding/run=run-6f687d1d…/run-manifest.json (1,909 bytes, 05:40:24Z, HeadObject) |

**EmbedWork summaries** (stream `/scholarchain/course/ecs/pipeline-embed-work`):

| Field | Session 1 (12f9d72f…) | Session 2 (a1d31b04…) |
|---|---|---|
| status / exit / stoppedBy | INCOMPLETE / 9 / messages-in-flight (backlog visible 50, in flight 0) | OK / 0 / queue-drained (backlog 0/0/0) |
| received / written (loaded) / deleted | 10,250 / **10,250** / 10,250 | 0 / 0 / 0 |
| unchanged, duplicates, retriedLater, deleteFailures | 0, 0, 0, 0 | 0, 0, 0, 0 |
| dead letters (moved / redrive) | 0 / 0 | 0 / 0 |
| rejects | 0 (rejectCodes {}, no rejects report) | 0 |
| Voyage requests / texts / succeeded | 1,030 / 10,250 / 10,250 | 0 |
| transient failures / throttles (429) / permanent / auth failures / refused | 0 / 0 / 0 / 0 / 0 | 0 |
| retries / budget refusals / pacingWaitMs | 0 / 0 / 95 | 0 / 0 / 0 |
| input tokens / input chars | **2,447,950** / 9,270,418 | 0 |
| estimated USD at list price | 0.048959 | 0 |
| facetTruncations | 1,025 | 0 |
| slices / receiveRequests | 1,026 / 1,028 | 1 / 1 |
| durationMs | 1,918,198 | 14,846 |
| bounds | maxMessages 15,000, maxDurationMs 3,300,000, concurrency 10, receiveBatchSize 10, maxInputTokens 5,000,000, maxTokenOvershoot 320,000, maxTextsPerRequest 128, requestsPerMinute 1,000 | same |
| modelVersion | voyage-4-lite/voyage-codec-v1/dim-1024/norm/float | same |

A FilterLogEvents scan of session 1's per-slice lines for throttle, retry, WARN, ERROR, 429, refused and dead found no line with non-zero throttles. That scan read only the first page (50 events), so it is partial. The session summary is authoritative: 0 throttles.

## Counts

| Item | Value | Source |
|---|---|---|
| Mentions / ER candidates | 139,941 / 842,092 | ER stage record |
| Metric and ranking items | 58,077 metric + 2,400 ranking created (60,477 loaded), 0 unchanged, 0 rejected. 60,477 store calls, 0 retries, 0 throttled | MetricsLoad summary |
| Name index | candidatesBuilt 40,672 (created 40,672); name entries created 41,426; markers 1,963; loaded 84,061; rejected 0. 125,490 store calls, 3 retries, 0 throttled. erPolicyVersion er-policy-v2 | NameIndexLoad summary |
| **policyExclusions** | **1,961 (CONFLICT 1,961, REJECTED 0, UNRESOLVED 0)**. Markers (1,963) exceed exclusions by 2, the same gap as in p15-10k-02 to -04. Not investigated. | NameIndexLoad summary |
| **Vectors embedded** | **10,250** (written and deleted, unchanged 0): goal ≥ 10,000 **met**; equals the 10,250 target; under the 10,500 hard bound | embed-work session 1 summary |
| Vectors per -v2 index | Not observed: S3 Vectors ListVectors is KMS-denied for the read-only principal (see the human list) | |
| Neptune load export (four inputs) | 1,200,213 records declared, maxRecords 1,000,000, refused | neptune-load log |
| Neptune nodes and edges loaded | **0 / 0** (refused before any Neptune write) | neptune-load summary (loaded 0) |
| Neptune graph lock | Not taken and not released. The pre-start gate found it absent (`heldBeforeStart: false`). neptune-load exits 4 before the lock step | manifest, LoaderCommands.scala:125-136 |

## ER memory preflight

- `entity-resolution: memory preflight er-memory-preflight-v2: candidates=842092 mentions=139941 liveFloor=3.57 GiB recommendedXmx=5.35 GiB maxHeap=6.00 GiB verdict=OK`
- maxHeapBytes 6,442,450,944. Java 17, class version 61 (jar 61).

## Queues, DLQs and alarms after the run (about 06:50Z)

| Queue | Visible | In flight | Delayed |
|---|---|---|---|
| scholarchain-course-embedding | 0 | 0 | 0 |
| scholarchain-course-embedding-dlq | 0 | 0 | 0 |
| scholarchain-course-query-job | 0 | 0 | 0 |
| scholarchain-course-query-job-dlq | 0 | 0 | 0 |

Alarms in ALARM:
- **`scholarchain-course-pipeline-failed`**: since 06:45:37Z, caused by this execution;
- query-api target-tracking `AlarmLow` `…-2d76ab58…` (since 2026-11-23T22:48Z) and `…-f10b3b76…` (since 04:47:16Z): normal idle scale-in signals.

No DLQ or service-health alarm fired. No EMR cluster is active. The Neptune cluster `scholarchain-course-graph` is `available`, with writer scholarchain-course-graph-0.

## Cost estimate (against USD 10)

| Item | Estimate |
|---|---|
| EMR 04:41:26 to 05:29:45 (about 48 min; NormalizedInstanceHours 48) | about $0.40 |
| ECS Fargate: 3 short loader tasks, neptune-load (30 s), embed-enqueue (1 vCPU / 8 GiB, 12 min), embed-work sessions (about 33 min and 1 min) | about $0.10 |
| DynamoDB on-demand writes (about 186,000 store calls, plus rag ledger writes) | about $0.25-0.50 |
| Voyage voyage-4-lite embeddings: 2,447,950 input tokens | USD 0 billed. Inside the free first 200M tokens; billed outside AWS. List-price equivalent about $0.05 |
| SQS (about 1,030 receives, 1,025 send batches), S3 Vectors puts (10,250), S3, KMS, CloudWatch Logs | under $0.10 |
| NAT gateway hours and data for about 2 h | about $0.10-0.15 |
| **Run-attributable total** | **about $1.0-1.3 (well under USD 10)** |

These are list-price estimates, not billing data. The Neptune instance and the always-on services are standing costs, not attributed to this run. Amazon Bedrock was not used by the pipeline.

## Run IDs and output locations

| Stage | Run ID | Location |
|---|---|---|
| hadoop | run-cdd0303dd8d7699bd24d9a3d5bcf85e3443e85ca1414b8484eb449f6be175f8b | s3://scholarchain-course-curated-577638354140/curated/hadoop/run=run-cdd0303d…/snapshot=crossref-2026-11-23_dblp-2026-10-03_openalex-2026-11-23_orcid-2026-10-22 |
| entity-resolution | run-6fae4c23aeb21ddcb76f2c943dc82c7e3ebeea861bb3138d5e58d6a137bfcc8a | s3://scholarchain-course-curated-577638354140/curated/entity-resolution/run=run-6fae4c23…/ |
| spark | run-6b5e41451f77ef66b4bcd4c4bc18139f5a1531cc0a87ff1b57f5337f7bc4af5a | s3://scholarchain-course-graph-577638354140/graph/spark-graph-analytics/run=run-6b5e4145…/ (run-manifest.json contentHash sha256:03a941b2…) |
| rag-embedding | run-6f687d1dcd437158f3e9cc4bb3cfbb1817d0b803360d6192fe90229fd9e58536 | s3://scholarchain-course-rag-577638354140/semantic-context/rag-embedding/run=run-6f687d1d…/run-manifest.json; vectors in scholarchain-course-vectors-577638354140, indexes *-v2 |
| stage records | | s3://scholarchain-course-reports-577638354140/reports/pipeline/run-1948e70bdbdb-p15-10k-05/ |
| EMR logs | | s3://scholarchain-course-logs-577638354140/logs/emr/j-07286721K1F509HIM3J5/ |

## KMS-encrypted evidence for the human (read with a decrypting profile; not worked around)

- Step Functions `DescribeExecution` and `GetExecutionHistory` for `run-1948e70bdbdb-p15-10k-05`: the failure error and cause, and the EmbedWork loop and NeptuneLoad states.
- S3 Vectors `ListVectors` (keys only; count per index) on `scholarchain-course-vectors-577638354140`, for researcher-profile-v2, collaboration-community-v2, collaboration-path-v2, topic-institution-summary-v2 and paper-abstract-v2. Expected total 10,250. The type-to-index mapping is not verified here. Report aggregate counts only.
- The Neptune graph lock item: table `scholarchain-course-artifact-registry`, key `{artifactName: neptune-graph/scholarchain-course-graph, version: CURRENT}`. Expected **absent**. Confirming it lets the next run keep `neptune_load: true`.
- Optional: `DescribeStateMachine` for `scholarchain-course-pipeline`, to confirm the neptune-load arguments (expected: no export-bound override).

## Actions not taken

There was no retry, rerun, repair, rollback, queue purge, DLQ redrive or cleanup. EMR capacity, scaling, Terraform, scripts and configuration were not changed. The EMR cluster terminated through the state machine's normal path. The script prints "commit it before the next run" for the run manifest. Committing it is the human's action.
