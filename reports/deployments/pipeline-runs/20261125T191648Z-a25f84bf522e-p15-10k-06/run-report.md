# Bounded pipeline run p15-10k-06: FAILED at NeptuneLoad (exit 6, vertex bulk load LOAD_CANCELLED_DUE_TO_ERRORS after the graph lock was taken); embedding reused (enqueued 0, refreshed 10,250)

Operator: deploy-engineer (Phase 15 work order 60). Machine evidence in this directory:

- `run-manifest.json` (bounded-pipeline-run-v5, sha256 ede2234cc79ce6334d74ccad4a088984ec9fcdedef3b60b9b62be242c24a2c44), written by `scripts/run-bounded-pipeline.sh`.
- `script-output.log` (sha256 16d9ca65aa0689069da5c01ca7b2f31b86bfc29c8c7fe3bc0d1d616482660f12), the script's complete stdout and stderr, copied verbatim from the background-task output file (byte-identical, checked with `cmp`).

Final script line: `==> [run-bounded-pipeline] RESULT FAIL exit=70 execution run-a25f84bf522e-p15-10k-06 ended FAILED; see the execution history and the EMR step logs in the logs bucket`

Summary:
- Hadoop, ER and Spark succeeded. The EMR cluster terminated through the normal path. RecordRunManifest, MetricsLoad and NameIndexLoad exited 0.
- **The 10K rerun fix held.** NeptuneLoad passed the export bound (maxRecords 1,500,000), planned the graph, wrote 17 load files and submitted both bulk loads.
- **EmbedEnqueue: `enqueued 0, resent 0, already 0, unchanged 0, refreshed 10250, rejected 0`** in 651.7 s, against the 1,200 s bound. The selected chunk-ID set is identical to p15-10k-05 (`selectedChunkIdsSha256 sha256:bfcaf3ec…`). No Spark or ER nondeterminism was observed in the embedding selection.
- EmbedWork session 1 found the queue drained: received 0, written 0, 0 Voyage requests, exit 0. No wait and no session 2 followed.
- **NeptuneLoad failed with exit 6 (NeptuneLoadFailed).** The vertex load `cb882447-f76b-47da-945f-921d4aebf802` ended `LOAD_CANCELLED_DUE_TO_ERRORS` about 30 s after submission. The execution failed at 19:16:32.959Z.
- **The cluster's graph lock is now taken and the graph run is incomplete.** The loads were submitted, and `NeptuneLoader.execute` submits only after `lockCluster` succeeded and the plan record was written (NeptuneBulkLoad.scala:261-299). The code never releases the lock.
  - The lock item would therefore hold graph run `run-cdd1c95b655543b07a423fb6f343f1144019e0a9b67a73a13ce31817b072ff4e`. A direct read is KMS-denied for the read-only principal, so this is inferred from the code path and not observed.
  - Neptune may hold a partial vertex load (failOnError TRUE; UNVERIFIED for this load).
  - Per infra/terraform/README.md:1074-1078, recovery is a human-approved, human-executed graph reset. Every later run is refused with `neptune_load: true` until that reset.

## Identity

| Field | Value |
|---|---|
| Run ID | p15-10k-06 |
| Execution | `arn:aws:states:us-east-1:577638354140:execution:scholarchain-course-pipeline:run-a25f84bf522e-p15-10k-06` |
| Result | FAILED (script exit 70). Start 17:55:04.976Z, stop 19:16:32.959Z (1 h 21 min 28 s, ListExecutions). Manifest recorded 19:16:50Z. |
| Environment, account, Region | course, 577638354140, us-east-1 |
| Code version P | a25f84bf522e7fd6fcc4276084f8ee5d841aa337. HEAD 7301ccf58e895357406f564e67ef299fa302cc35 = P plus the approval record only. |
| Deployed image C | f94571963fbe0bae69dd8ff4ae8420715252b871 (deploy 9). C..P has 14 paths, all under reports/ or docs/agent-runs/ (script gate). |
| Approval record | docs/agent-runs/phase-15/pipeline-approval-p15-10k-06.md (approved_by Daniel, expires 2026-11-28T12:00:00Z, cost bound USD 10, neptune_load true). Its two trailing git lines are not `key: value` fields; the record was not edited. |
| Outputs file | reports/deployments/20261125T173200Z-f94571963fbe/outputs.json, sha256 0e3df394f53dd911b401f7fa0cf1235682e59e22740292bb65c05c69ac652a4a |
| Configuration | infra/config/scholarchain-config-course.yaml, sha256 b5803b330fd18eaa153043d7d89180d26958a50ad8f92518068deec893d63ddd (input 10k, storageRuntime.load.maxRecords 1,500,000) |
| Dataset snapshots | dblp 2026-10-03; orcid 2026-10-22; crossref 2026-11-23; openalex 2026-11-23 |
| Job jars (sha256, built at P, not dirty) | hadoop d9d89f52d0c4948a8e0b6d9c872ed1cd1785ebb2cb88fd8f031f5c8e354ec029; entity-resolution 28c1521e28b4a7fd646e955196609d80ce3285da8d291bd254eb3b523daa0af0; spark-analytics ebfbaa05f853a04910b8203f324792ea5ef0d2f30cd5c199bb550f7a99783a1c. Uploaded to s3://scholarchain-course-artifacts-577638354140/releases/a25f84bf522e7fd6fcc4276084f8ee5d841aa337/ |
| Pipeline task definitions | storage-loader:22, embed-enqueue:22, embed-work:22 |
| Image (all 6 pipeline tasks, ECS DescribeTasks) | services:f94571963fbe0bae69dd8ff4ae8420715252b871, digest sha256:8297972a9d50e821563df1c0d1848e809599936618335c6165a6a11ae52e9324 |
| EMR cluster | j-02098181QFHZQX4M6CP8, TERMINATED (USER_REQUEST, the state machine's normal path) at 18:52:00.6Z, NormalizedInstanceHours 48 |

## Preflight

**Checked by deploy-engineer before the start:**
- `git status --porcelain` was empty. HEAD was 7301ccf, and `git diff --stat P HEAD` listed only the approval record.
- The outputs sha256 matched the record.
- outputs.json names account 577638354140, Region us-east-1 and environment course, matching the record. The record was unexpired.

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
| CreateCluster j-02098181QFHZQX4M6CP8 | 17:55:05.4 | 17:59:20.3 (ready) | 4 min 15 s | OK | EMR ListClusters |
| Hadoop (s-02320333B5GN7QO7W471) | 18:00:11.3 | 18:15:39.6 | 15 min 28 s | COMPLETED; record SUCCEEDED; 5 sub-stages RAN on YARN | ListSteps, manifest |
| Entity resolution (s-08057281RGQYPEDY0CNZ, 6g) | 18:19:03.9 | 18:28:08.1 | 9 min 04 s (readMs 78,050, resolveMs 275,010, writeMs 89,354) | COMPLETED; SUCCEEDED | ListSteps, manifest |
| Spark (s-0264453QXCI7EM7C6OI) | 18:32:41.9 | 18:43:28.1 | 10 min 46 s | COMPLETED; SUCCEEDED | ListSteps, manifest |
| Cluster termination (normal path) | after 18:43:28 | 18:52:00.6 | about 8 min 30 s after Spark | TERMINATED, USER_REQUEST | ListClusters |
| RecordRunManifest (9c1ee7be…) | 18:52:28.4 | 18:52:33.7 | durationMs 4,804 | exit 0; CREATED, contentHash sha256:132813281cf8dab54499768583f1ee82dd7b9787419ae218c6c000cf31e09663 | CloudWatch Logs, ECS |
| MetricsLoad (0d357295…) | 18:53:25.5 | 18:55:06.6 | durationMs 100,690 | exit 0 | CloudWatch Logs, ECS |
| NameIndexLoad (a9a46e7d…) | 18:55:56.1 | 18:58:33.9 | durationMs 157,346 | exit 0 | CloudWatch Logs, ECS |
| **EmbedEnqueue** (32911da4…) | 18:59:23.3 (ECS start) | 19:10:15.5 (summary); ECS stopped 19:10:40.9 | **durationMs 651,739 (10 min 52 s), against the 1,200 s bound** | **exit 0**. Selection done 19:01:28.1 (about 2 min 05 s), then 8 min 47 s of ledger metadata refresh (0 send requests) | CloudWatch Logs, ECS |
| **EmbedWork session 1** (0ad31fc9…) | 19:11:03.5 | 19:11:18.4 (summary); ECS stopped 19:11:44.7 | durationMs 14,344 | exit 0 OK, stoppedBy queue-drained, received 0 | CloudWatch Logs, ECS |
| EmbedWorkWait and sessions 2-3 | | | | Not run (session 1 drained). No other embed-work stream or task exists for this execution | DescribeLogStreams, ECS ListTasks |
| **NeptuneLoad** (storage-loader c620b6ce…) | 19:12:04.6 (ECS start) | 19:16:08.4 (summary); ECS stopped 19:16:31.6 | **durationMs 243,308 (4 min 03 s)** | **exit 6 FAILED: LOAD_CANCELLED_DUE_TO_ERRORS** | CloudWatch Logs, ECS |
| Execution end | | 19:16:32.959 | 1 h 21 min 28 s | FAILED | ListExecutions |

**NeptuneLoad breakdown.** NeptuneLoad started at 19:12:04.6. It read and planned the export until about 19:15:22 (about 3 min 18 s), the first file write. It wrote 17 files between 19:15:22 and 19:15:36 (S3 LastModified). The lock, the plan record and the two submissions followed. The wait line was logged at 19:15:38.3. The vertex load was reported cancelled at 19:16:08.4, after 2 poll rounds.
- **Bulk-load wait: about 30 s, against the 3,600 s `--max-wait-seconds`.**
- **Task: 4 min 27 s from ECS start to stop, against the 4,800 s state timeout.**
- No timeout fired.

## Failure evidence (for the owning agents)

**Failed stage:** NeptuneLoad, ECS task c620b6cecd1342e38b1bdf71d2598a38, scholarchain-course-pipeline-storage-loader:22, exit 6 (`NeptuneLoadFailed`: "Neptune bulk load failed", LoaderCli.scala:49-50), image digest sha256:8297972a….

The complete CloudWatch stream `/scholarchain/course/ecs/pipeline-storage-loader` `pipeline/storage-loader/c620b6cecd1342e38b1bdf71d2598a38`, 4 events:

```
Picked up JAVA_TOOL_OPTIONS: -XX:InitialRAMPercentage=50.0 -XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError
neptune-load: waiting for cb882447-f76b-47da-945f-921d4aebf802,951e7773-dcf9-4644-a390-801885649659 (287 ms)
neptune-load: Neptune load cb882447-f76b-47da-945f-921d4aebf802: LOAD_CANCELLED_DUE_TO_ERRORS
{"schemaVersion":"storage-loader-summary-v1","command":"neptune-load","status":"FAILED","exitCode":6,"runId":"run-cdd1c95b655543b07a423fb6f343f1144019e0a9b67a73a13ce31817b072ff4e","loaded":0,"skipped":242251,"rejected":0,"durationMs":243308,"details":{"planHash":"48086334ae1a9e17a242f64e0f3f5ad40545ea040044b6a3ef76473fe65659f2","nodesByLabel":{"AuthorMention":139941,"Institution":1397,"Researcher":42633,"Topic":419,"Venue":468,"Work":10633},"relationshipsByType":{"AFFILIATED_WITH":22598,"AUTHORED":49064,"COAUTHORED_WITH":242251,"HAS_TOPIC":29349,"PUBLISHED_IN":10633,"RESOLVES_TO":137980},"duplicatesCollapsed":0,"coauthorRowsNotSelected":242251,"rejectCodes":{},"clusterKey":"scholarchain-course-graph","submitted":true,"filesCreated":17,"filesAlreadyPresent":0,"vertexLoad":{"state":"SUBMITTED","loadId":"cb882447-f76b-47da-945f-921d4aebf802"},"relationshipLoad":{"state":"SUBMITTED","loadId":"951e7773-dcf9-4644-a390-801885649659"},"pollRounds":2},"error":"Neptune load cb882447-f76b-47da-945f-921d4aebf802: LOAD_CANCELLED_DUE_TO_ERRORS"}
```

**Load files** (s3://scholarchain-course-graph-577638354140/graph/neptune-load/run=run-cdd1c95b…/plan=48086334…/, ListObjectsV2):
- 17 objects, written 19:15:22-19:15:36: load-plan.json (4,249 B);
- 7 node CSVs: AuthorMention ×2 (85.5 MB, 32.6 MB), Institution, Researcher (36.1 MB), Topic, Venue, Work;
- 9 relationship CSVs: AFFILIATED_WITH, AUTHORED, COAUTHORED_WITH ×3 (about 353 MB in total), HAS_TOPIC, PUBLISHED_IN, RESOLVES_TO ×2.
- This is the only `graph/neptune-load/run=` prefix in the bucket.

**What is not known, and why:**
- **The row-level cause of the cancellation was not observed.** The loader reads only `overallStatus.status` from GetLoaderJobStatus (AwsNeptune.scala:61-72). It never asks for `details` or `errors`, so the failing rows and the error type are in no log. The Neptune loader status endpoint is reachable only inside the VPC, and the read-only aws-mcp sandbox cannot reach it. This is the first ScholarChain run to submit a Neptune bulk load. Every earlier run either skipped NeptuneLoad or failed before submission.
- The relationship load `951e7773…` was submitted with the vertex load as its dependency, and its final status was not logged. Expected: LOAD_FAILED_BECAUSE_DEPENDENCY_NOT_SATISFIED or cancelled (UNVERIFIED).
- Whether vertices were committed before the cancellation (UNVERIFIED). Neptune bulk loads are not transactional across a job.
- `loaded 0` in the summary is the loader's own count of completed loads. It is not a Neptune vertex count.
- `skipped 242251` equals `coauthorRowsNotSelected 242251`, and the plan still has 242,251 COAUTHORED_WITH relationships. I report this as logged and did not interpret it further.

**Likely owners (no agent repaired, reran, reset or cleaned up anything):**
- **Human architect (urgent):**
  - Read the loader errors with a principal that can reach the cluster: `GET /loader/cb882447-f76b-47da-945f-921d4aebf802?details=true&errors=true&page=1&errorsPerPage=10`, and the same for `951e7773…`.
  - Confirm the lock item. Its absence would contradict the code path.
  - Decide on the human-only graph reset (clear Neptune data and the lock item; data destruction; infra/terraform/README.md:1070-1078).
- **storage-engineer:** the planner's openCypher CSVs (NeptuneLoadPlanner.scala) are the most likely cause of a data error once the loader errors are known. Also an observability gap: neptune-load should log `details=true&errors=true` from GetLoaderJobStatus on a failed status, so that the cause reaches CloudWatch.
- **infra-engineer:** only if the loader errors show an IAM, S3 or KMS access problem for the bulk-load role. That would usually be `LOAD_S3_ACCESS_DENIED_ERROR` or `LOAD_S3_READ_ERROR`, not the status observed.

## Embedding (EmbedEnqueue and EmbedWork)

**EmbedEnqueue summary** (stream `pipeline/embed-enqueue/32911da45e5b48b0b222afbe8ebe7b0e`):

| Field | Value |
|---|---|
| rag run ID | run-06531bc955995854f01a6d4812c7dd6f575032d8173dd0c95e7dc130f64508e2 |
| graph run ID | run-cdd1c95b655543b07a423fb6f343f1144019e0a9b67a73a13ce31817b072ff4e |
| modelVersion | voyage-4-lite/voyage-codec-v1/dim-1024/norm/float |
| exportRecordsDeclared / exportMaxRecords | 1,065,082 / 1,500,000 (same as p15-10k-05) |
| unitsPrepared | 78,785 (researcher-profile 58,077, work-summary 10,633, community-summary 8,211, institution-summary 1,397, topic-summary 419, collaboration-path 48); renderRejected 0; assemblyProblems 0 |
| Selection (embedding-selection-v1) | target 10,250, **selected 10,250**, shortfall 0, unitCap 10,500. Per type: researcher-profile 7,016, work-summary 1,230, community-summary 1,025, institution-summary 512, topic-summary 419, collaboration-path 48. **selectedChunkIdsSha256 sha256:bfcaf3ec4fbda09f2b762567b2f3d190c9b60f1911a0f718d50cd4eabe324eb5, identical to p15-10k-05** |
| **Enqueue** | **enqueued 0**; resent 0; alreadyEnqueued 0; skippedUnchanged 0; **metadataRefreshed 10,250**; duplicatesCollapsed 0; rejected 0; budgetRefused 0; sendRequests 0 |
| Tokens (estimate only; no Voyage call) | estimatedTokens 3,093,529 (max 10,000,000); estimatedChars 9,270,418 |
| rag run manifest | s3://scholarchain-course-rag-577638354140/semantic-context/rag-embedding/run=run-06531bc9…/run-manifest.json (1,909 bytes, 19:01:29Z, ListObjectsV2) |

`enqueued 0` means that no new or changed unit was found. Every one of the 10,250 selected units already had a current ledger entry and vector, written by p15-10k-05 under content-based keys, and was refreshed to the new rag run. **No possible Spark or ER nondeterminism was observed** in the embedding inputs.

**EmbedWork session 1** (stream `pipeline/embed-work/0ad31fc9e2744dc999954faa1ce66e80`):
- status OK, exit 0, stoppedBy queue-drained (backlog 0/0/0);
- received 0, written 0, metadataRefreshed 0, deleted 0, dead letters 0 moved / 0 redrive, rejects 0;
- Voyage: requests 0, texts 0, input tokens 0, throttles (429) 0, transient 0, permanent 0, auth failures 0, budget refusals 0, estimated USD 0;
- durationMs 14,344.

## Vector evidence

| Item | Value | Source |
|---|---|---|
| Vectors written by p15-10k-05 (rag run run-6f687d1d…) | 10,250 (Voyage voyage-4-lite, -v2 indexes) | p15-10k-05 run report, embed-work session 1 summary |
| Refreshed under this run's rag run run-06531bc9… | **10,250** (`metadataRefreshed`) | embed-enqueue summary |
| Ledger METADATA_REFRESHED items under run-06531bc9… | Not observed: the run-ledger table is KMS-encrypted and the read-only principal is denied kms:Decrypt | DynamoDB GetItem attempt on the artifact registry (same key policy) |
| S3 Vectors ListVectors | Not attempted (KMS-denied for the read-only profile, per the work order) | |
| **Against the target of at least 10,000** | **Met: 10,250 vectors, current for this run's selection** (same selected chunk-ID set) | |

## NeptuneLoad

| Item | Value |
|---|---|
| Export bound | Passed against storageRuntime.load.maxRecords 1,500,000. NeptuneLoad got past the bound check: an over-limit export exits 4 before planning, and this run planned, wrote files and submitted. The declared count is not logged on this path. p15-10k-05 declared 1,200,213 for the same four inputs of the same 10k input. |
| Planned nodes | 195,491: AuthorMention 139,941, Researcher 42,633, Work 10,633, Institution 1,397, Venue 468, Topic 419 |
| Planned relationships | 491,875: COAUTHORED_WITH 242,251, RESOLVES_TO 137,980, AUTHORED 49,064, HAS_TOPIC 29,349, AFFILIATED_WITH 22,598, PUBLISHED_IN 10,633 |
| Plan | planHash 48086334ae1a9e17a242f64e0f3f5ad40545ea040044b6a3ef76473fe65659f2; filesCreated 17, filesAlreadyPresent 0; rejectCodes {} |
| Vertex bulk load | cb882447-f76b-47da-945f-921d4aebf802: **LOAD_CANCELLED_DUE_TO_ERRORS** about 30 s after submission (19:15:38 to 19:16:08) |
| Relationship bulk load | 951e7773-dcf9-4644-a390-801885649659: submitted (depends on the vertex load); final status not logged |
| Neptune nodes and edges in the cluster | Unknown. Possibly a partial vertex load; relationships were most likely not loaded (UNVERIFIED) |
| neptune-load exit code | **6** (NeptuneLoadFailed) |
| Wait vs bounds | about 30 s of the 3,600 s wait; task 267 s of the 4,800 s state timeout |
| **Lock item after the run** | **Inferred to be held by graph run run-cdd1c95b655543b07a423fb6f343f1144019e0a9b67a73a13ce31817b072ff4e, incomplete.** The loads were submitted, which happens only after lockCluster created the item (NeptuneBulkLoad.scala:269), and no code path releases it. The read-only GetItem on `scholarchain-course-artifact-registry` `{artifactName: neptune-graph/scholarchain-course-graph, version: CURRENT}` was **KMS-denied** (kms:Decrypt on key d1e38f78-…) and was not worked around. |
| Neptune cluster | scholarchain-course-graph `available`, writer scholarchain-course-graph-0 |

## Counts

| Item | Value | Source |
|---|---|---|
| Mentions / ER candidates | 139,941 / 842,092 | ER stage record |
| Metric and ranking items | 58,077 metric + 2,400 ranking created (60,477 loaded), 0 unchanged, 0 rejected; 60,477 store calls, 0 retries, 0 throttled | MetricsLoad summary |
| Name index | candidatesBuilt 40,672 (created 40,672); name entries created 41,426; markers 1,963; loaded 84,061; rejected 0; 125,487 store calls, 0 retries, 0 throttled; erPolicyVersion er-policy-v2 | NameIndexLoad summary |
| policyExclusions | 1,961 (CONFLICT 1,961, REJECTED 0, UNRESOLVED 0); markers exceed exclusions by 2, as in earlier runs | NameIndexLoad summary |

All counts match p15-10k-05 exactly. The only exception is store calls, 125,487 against 125,490, because p15-10k-05 had 3 retries.

## ER memory preflight

- `entity-resolution: memory preflight er-memory-preflight-v2: candidates=842092 mentions=139941 liveFloor=3.57 GiB recommendedXmx=5.35 GiB maxHeap=6.00 GiB verdict=OK`
- `entity-resolution: resources candidates=842092 mentions=139941 readMs=78050 resolveMs=275010 writeMs=89354 maxHeapBytes=6442450944`
- Java 17, class version 61 (jar 61).

## Queues, DLQs and alarms after the run (about 19:20Z)

| Queue | Visible | In flight | Delayed |
|---|---|---|---|
| scholarchain-course-embedding | 0 | 0 | 0 |
| scholarchain-course-embedding-dlq | 0 | 0 | 0 |
| scholarchain-course-query-job | 0 | 0 | 0 |
| scholarchain-course-query-job-dlq | 0 | 0 | 0 |

Alarms in ALARM:
- **`scholarchain-course-pipeline-failed`**: since 19:17:37Z, caused by this execution;
- query-api target-tracking `AlarmLow` `…-2d76ab58…` (since 2026-11-23T22:48Z) and `…-f10b3b76…` (since 17:55:16Z): normal idle scale-in signals.

No DLQ or service-health alarm fired. No EMR cluster is active: the only cluster created after 17:50Z is this run's, TERMINATED.

## Cost estimate (against USD 10)

| Item | Estimate |
|---|---|
| EMR 17:55:05 to 18:52:01 (about 57 min; NormalizedInstanceHours 48) | about $0.40-0.50 |
| ECS Fargate: 3 short loader tasks, embed-enqueue (1 vCPU / 8 GiB, about 11 min), embed-work (about 1 min), neptune-load (about 4.5 min) | about $0.08 |
| DynamoDB on-demand (about 186,000 loader store calls, plus 10,250 ledger refreshes and reads, and lock and claim writes) | about $0.25-0.50 |
| Voyage | $0: no request |
| Neptune bulk load (I/O for a partial load of at most about 300 MB of node CSVs); S3 puts and storage for the 17 load files (about 0.8 GB); SQS, KMS, CloudWatch Logs | under $0.15 |
| NAT gateway hours and data for about 1.4 h | about $0.07-0.10 |
| **Run-attributable total** | **about $0.8-1.3 (well under USD 10)** |

These are list-price estimates, not billing data. The Neptune instance and the always-on services are standing costs, not attributed to this run. Amazon Bedrock was not used by the pipeline.

## Run IDs and output locations

| Stage | Run ID | Location |
|---|---|---|
| hadoop | run-9e982c62898f865a37336aefd689b719faee28846e9a7e21eaddfab1ba944b16 | s3://scholarchain-course-curated-577638354140/curated/hadoop/run=run-9e982c62…/snapshot=crossref-2026-11-23_dblp-2026-10-03_openalex-2026-11-23_orcid-2026-10-22 |
| entity-resolution | run-779fea2cd894b594616b3156198c9c305747001f2c13b38299250d6c2f408ed5 | s3://scholarchain-course-curated-577638354140/curated/entity-resolution/run=run-779fea2c…/ |
| spark (graph run) | run-cdd1c95b655543b07a423fb6f343f1144019e0a9b67a73a13ce31817b072ff4e | s3://scholarchain-course-graph-577638354140/graph/spark-graph-analytics/run=run-cdd1c95b…/ (run-manifest.json contentHash sha256:13281328…) |
| rag-embedding | run-06531bc955995854f01a6d4812c7dd6f575032d8173dd0c95e7dc130f64508e2 | s3://scholarchain-course-rag-577638354140/semantic-context/rag-embedding/run=run-06531bc9…/run-manifest.json; vectors from p15-10k-05 in scholarchain-course-vectors-577638354140, indexes *-v2 |
| neptune load plan | planHash 48086334… | s3://scholarchain-course-graph-577638354140/graph/neptune-load/run=run-cdd1c95b…/plan=48086334…/ |
| stage records | | s3://scholarchain-course-reports-577638354140/reports/pipeline/run-a25f84bf522e-p15-10k-06/ (hadoop.json, entity-resolution.json, spark.json) |
| EMR logs | | s3://scholarchain-course-logs-577638354140/logs/emr/j-02098181QFHZQX4M6CP8/ |

## Evidence the human can read with a decrypting or in-VPC principal (not worked around)

- Neptune loader status with errors, for `cb882447-f76b-47da-945f-921d4aebf802` and `951e7773-dcf9-4644-a390-801885649659` (`details=true&errors=true`). Gives the failing rows and error codes.
- The lock item, in table `scholarchain-course-artifact-registry`, key `{artifactName: neptune-graph/scholarchain-course-graph, version: CURRENT}`. Expected: held, runId run-cdd1c95b…. Also the plan record `{neptune-graph/scholarchain-course-graph, run-cdd1c95b…}`, and the RunLedger load claims `neptune-vertices` and `neptune-relationships` under run-cdd1c95b….
- An openCypher count of vertices and edges on the reader endpoint, to establish the partial-load state before any reset.
- Step Functions `DescribeExecution` and `GetExecutionHistory` for `run-a25f84bf522e-p15-10k-06`.

## Actions not taken

There was no retry, rerun, repair, rollback, graph reset, lock deletion, queue purge, DLQ redrive or cleanup. EMR capacity, scaling, Terraform, scripts and configuration were not changed. The EMR cluster terminated through the state machine's normal path. The approval record was not edited. The script prints "commit it before the next run" for the run manifest; committing it is the human's action.
