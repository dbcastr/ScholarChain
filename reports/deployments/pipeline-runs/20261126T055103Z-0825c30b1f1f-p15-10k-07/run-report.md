# Bounded pipeline run p15-10k-07: SUCCEEDED, including the Neptune load (exit 0, both bulk loads LOAD_COMPLETED); embedding reused (enqueued 0, refreshed 10,250)

Operator: deploy-engineer (Phase 15 work order 84, prompt-only). Machine evidence in this directory:

- `run-manifest.json` (bounded-pipeline-run-v5, sha256 6f7674d2b786d0f6dd75f641194bfb1e7133601cfe2725c9ba54dadcf6ad522f), written by `scripts/run-bounded-pipeline.sh`.
- `script-output.log` (sha256 3cbc901d2c7de7085bccd79d04158c56ec3cd2323a9601c7d9847e038009709f), the script's complete stdout and stderr (194 lines). It was copied verbatim from the background-task output file, and `cmp` confirmed the copy is byte-identical.

Final script line: `==> [run-bounded-pipeline] RESULT PASS execution run-0825c30b1f1f-p15-10k-07 succeeded` (script exit 0)

Summary:
- **The work order goal is met.** This is a full 10K-input run on Voyage voyage-4-lite, with 10,250 vectors current for the run's selection and a completed Neptune load.
- Hadoop, ER and Spark succeeded. EMR cluster j-02386142XMME8IHXJHAQ terminated through the state machine's normal path (USER_REQUEST).
- RecordRunManifest, MetricsLoad, NameIndexLoad, EmbedEnqueue, EmbedWork and NeptuneLoad all exited 0.
- **EmbedEnqueue: `enqueued 0, resent 0, already 0, unchanged 0, refreshed 10250, rejected 0`**, as expected from content-based vector keys. The selected chunk-ID set is identical to p15-10k-05 and p15-10k-06 (`selectedChunkIdsSha256 sha256:bfcaf3ec…`). EmbedWork session 1 found the queue drained and made 0 Voyage requests.
- **NeptuneLoad: exit 0, status OK, loaded 687,366 (195,491 nodes + 491,875 relationships).**
  - The vertex load `6d280ed0-1df5-4dfc-97fc-e25a5b20805f` completed between 05:42:36.7 and 05:43:06.7.
  - The relationship load `8c0b1a60-2051-4068-9df7-4f79690620fe` completed between 05:49:37.0 and 05:50:07.1.
  - Both ran on the db.r8g.large writer of scholarchain-course-graph-g2. The p15-10k-06 OUT_OF_MEMORY failure on db.t4g.medium did not recur.
- **The graph lock on scholarchain-course-graph-g2 is now held by graph run `run-ae9b974a679e96a4e4afe09036355e6c83d30df9c1bc19969ce1e15769559576`. This is the designed end state of a successful load.** The lock is put-if-absent, and no code path releases it (NeptuneBulkLoad.scala:240-268). This was inferred from the code path. A direct read was KMS-denied and was not worked around.

## Identity

| Field | Value |
|---|---|
| Run ID | p15-10k-07 |
| Execution | `arn:aws:states:us-east-1:577638354140:execution:scholarchain-course-pipeline:run-0825c30b1f1f-p15-10k-07` |
| Result | SUCCEEDED (script exit 0). Start 04:29:20.319Z, stop 05:50:35.340Z (1 h 21 min 15 s, ListExecutions). Manifest recorded 05:51:06Z. |
| Environment, account, Region | course, 577638354140, us-east-1 |
| Code version P | 0825c30b1f1f462463f9d225412da2979494b3ac. HEAD b90f75472f751399cb2451e073ee6f0234661941 is P plus the approval record only. |
| Deployed image C | 7a29e243067c3bcaf2b01af8a97f14fd0f2e3464 (deploy 12). C..P has 9 paths, all under reports/ or docs/agent-runs/ (script gate). |
| Approval record | docs/agent-runs/phase-15/pipeline-approval-p15-10k-07.md (approved_by Daniel, expires 2026-11-28T12:00:00Z, cost bound USD 10, neptune_load true). Not edited. |
| Outputs file | reports/deployments/20261126T035850Z-7a29e243067c/outputs.json, sha256 1a5c22d173bc2832434eef3f0b578a1b907887e48aca93c07e2cbaab107feca1 |
| Configuration | infra/config/scholarchain-config-course.yaml, sha256 b5803b330fd18eaa153043d7d89180d26958a50ad8f92518068deec893d63ddd (the same file as p15-10k-06) |
| Dataset snapshots | dblp 2026-10-03; orcid 2026-10-22; crossref 2026-11-23; openalex 2026-11-23 |
| Job jars (sha256, built at P, not dirty) | hadoop fa645122633bce50c1796201f79813275c0caa2460795d4426bbdd64c6c9bcf0; entity-resolution cb364918688f8943c895fc0c84b1e63bbd14e6791d20af00c5fff45813246615; spark-analytics 4d7a6100cc13d0b199b96ead8e61389108118a0d6b2d5b56fd564f6f36c140ca. Uploaded with SHA256SUMS to s3://scholarchain-course-artifacts-577638354140/releases/0825c30b1f1f462463f9d225412da2979494b3ac/ |
| Pipeline task definitions | storage-loader:25, embed-enqueue:25, embed-work:25 |
| Image (all 6 pipeline tasks, ECS DescribeTasks) | services:7a29e243067c3bcaf2b01af8a97f14fd0f2e3464, digest sha256:848a2b890da20d034d4030fd0001f58af5c89fb78835393340b949849a0ee779. This equals `imageDigest` in deploy 12's deployed-images.json. |
| EMR cluster | j-02386142XMME8IHXJHAQ: created 04:29:20.6Z, ready 04:33:35.0Z, TERMINATED (USER_REQUEST, the normal path) at 05:16:01.1Z. NormalizedInstanceHours 64. |
| Neptune | scholarchain-course-graph-g2 `available`, DeletionProtection true. Writer scholarchain-course-graph-g2-0, db.r8g.large, `available`. |

## Preflight

**Checked by deploy-engineer before the start (2026-11-26T04:28:46Z):**
- `git status --porcelain` was empty. HEAD was b90f754, P 0825c30 is an ancestor, and `git diff --stat P HEAD` listed only the approval record.
- The outputs sha256 matched the record.
- The record's account 577638354140, Region us-east-1 and environment course matched the work order. The record was unexpired.
- The job jars were present.
- Session environment, checked by presence only: AWS_PROFILE set, AWS_REGION set. No static access key variable was set. No values were printed.

**Script gates (all passed, see `script-output.log`):**
- clean tree, and the record is bound to P;
- the outputs are bound to the record;
- run_id unused;
- the deployed configuration equals the committed one;
- C..P only under reports/ and docs/agent-runs/;
- egress;
- the Neptune opt-in agrees with the deployment;
- account;
- **no graph lock on scholarchain-course-graph-g2** (`heldBeforeStart: false`);
- no execution with the same name;
- jar provenance for all three jars.

## Stage timeline (UTC, 2026-11-26)

| Stage | Start | End | Duration | Outcome | Source |
|---|---|---|---|---|---|
| CreateCluster j-02386142XMME8IHXJHAQ | 04:29:20.6 | 04:33:35.0 (ready) | 4 min 14 s | OK | EMR ListClusters |
| Hadoop (s-0772741IN1EXQU3YYVM) | 04:33:41.3 | 04:48:47.5 | 15 min 06 s | COMPLETED; record SUCCEEDED; 5 sub-stages (normalize, identifiers, blocking, candidates, teams) RAN on YARN | ListSteps, manifest |
| Entity resolution (s-095295215NKM0985KJ6K, 6g) | 04:52:33.4 | 05:00:39.5 | 8 min 06 s (readMs 81,313, resolveMs 226,851, writeMs 83,419) | COMPLETED; SUCCEEDED | ListSteps, manifest |
| Spark (s-0034632OUA21ZYONEUA) | 05:01:24.6 | 05:11:52.8 | 10 min 28 s | COMPLETED; SUCCEEDED | ListSteps, manifest |
| Cluster termination (normal path) | after 05:11:52.8 | 05:16:01.1 | about 4 min 08 s after Spark | TERMINATED, USER_REQUEST | ListClusters |
| RecordRunManifest (3fecebb6…) | 05:16:39.1 | 05:17:07.2 (ECS stop) | durationMs 4,689 | exit 0; CREATED, contentHash sha256:e63c89bb38796cd9e9556a113bf2eaa97a005b94058af4d51f9a96b3a52ae0fe | CloudWatch Logs, ECS |
| MetricsLoad (8f7169f6…) | 05:17:29.8 | 05:19:44.4 | durationMs 110,961 | exit 0 | CloudWatch Logs, ECS |
| NameIndexLoad (80d4614e…) | 05:20:09.0 | 05:23:12.7 | durationMs 157,686 | exit 0 | CloudWatch Logs, ECS |
| **EmbedEnqueue** (eb6881e9…) | 05:23:34.7 | 05:34:46.9 (summary); ECS stop 05:35:14.2 | **durationMs 671,638 (11 min 12 s)**, against the 1,200 s bound | **exit 0**. Selection was logged at 05:26:10.0 (about 2 min 35 s after the start). Ledger metadata refresh followed for about 8 min 37 s, with 0 send requests | CloudWatch Logs, ECS |
| **EmbedWork session 1** (acb85e0b…) | 05:35:39.8 | 05:35:55.3 (summary); ECS stop 05:36:18.7 | durationMs 14,799 | exit 0 OK, stoppedBy queue-drained, received 0 | CloudWatch Logs, ECS |
| EmbedWorkWait and sessions 2-3 | | | | Not run (session 1 drained). This execution has only one embed-work stream and task | DescribeLogStreams, ECS ListTasks |
| **NeptuneLoad** (storage-loader 1c04c2ff…) | 05:36:43.7 | 05:50:07.1 (summary); ECS stop 05:50:34.0 | **durationMs 802,950 (13 min 23 s)** | **exit 0 OK** | CloudWatch Logs, ECS |
| Execution end | | 05:50:35.340 | 1 h 21 min 15 s | SUCCEEDED | ListExecutions |

**NeptuneLoad breakdown:**

| Phase | Time (UTC) | Duration |
|---|---|---|
| Export read and planning | 05:36:43.7 to about 05:39:52 (first file write) | about 3 min 08 s |
| Load file writes (17 files, S3 LastModified) | 05:39:52 to 05:40:06 | |
| Lock, plan record and both submissions | before the first wait line at 05:40:06.530 (118 ms) | |
| Vertex load | submission to 05:42:36.7–05:43:06.7 | about 2.5 to 3 min |
| Relationship load | finished 05:49:37.0–05:50:07.1 | about 7 min after the vertex load |

- **Bulk-load wait: about 600 s (21 poll rounds), against the 3,600 s `--max-wait-seconds`.**
- **Task: about 13 min 50 s from ECS start to stop. The state timeout was not reached** (4,800 s, as recorded for p15-10k-06).
- No timeout fired.

## NeptuneLoad

| Item | Value |
|---|---|
| Graph run (lock and plan) | run-ae9b974a679e96a4e4afe09036355e6c83d30df9c1bc19969ce1e15769559576 |
| Cluster key | scholarchain-course-graph-g2 |
| Plan | planHash 7649fe009aa80dd1fb69342277eeca89f8bd6052aa89d4149f043a5fa33393d4; filesCreated 17, filesAlreadyPresent 0; rejectCodes {}; duplicatesCollapsed 0 |
| **Nodes by label** | AuthorMention 139,941; Researcher 42,633; Work 10,633; Institution 1,397; Venue 468; Topic 419. **Total 195,491** |
| **Relationships by type** | COAUTHORED_WITH 242,251; RESOLVES_TO 137,980; AUTHORED 49,064; HAS_TOPIC 29,349; AFFILIATED_WITH 22,598; PUBLISHED_IN 10,633. **Total 491,875** |
| Summary counts | loaded 687,366 (= 195,491 + 491,875); skipped 242,251 (= coauthorRowsNotSelected 242,251, as in p15-10k-06; reported as logged, not interpreted); rejected 0 |
| **Vertex bulk load** | `6d280ed0-1df5-4dfc-97fc-e25a5b20805f`: **LOAD_COMPLETED**. It dropped out of the wait list between 05:42:36.7 and 05:43:06.7. |
| **Relationship bulk load** | `8c0b1a60-2051-4068-9df7-4f79690620fe` (depends on the vertex load): **LOAD_COMPLETED** by 05:50:07.1 |
| How the statuses are known | The summary's `vertexLoad.state` and `relationshipLoad.state` fields read `SUBMITTED`, which is the submit-time step state. The terminal status follows from the command's exit contract: neptune-load exits 0 only when every submitted job is LOAD_COMPLETED (LoaderCommands.scala:132; the poll keeps every job that is not Completed, at :257 and :302). The per-job loader status endpoint is reachable only inside the VPC and was not read. |
| **neptune-load exit code** | **0** (ECS container exit 0, summary `exitCode` 0, `error` null) |
| Load files | s3://scholarchain-course-graph-577638354140/graph/neptune-load/run=run-ae9b974a…/plan=7649fe00…/: 17 objects. load-plan.json (4,249 B); 7 node CSVs (AuthorMention ×2, Institution, Researcher, Topic, Venue, Work); 9 relationship CSVs (AFFILIATED_WITH, AUTHORED, COAUTHORED_WITH ×3, HAS_TOPIC, PUBLISHED_IN, RESOLVES_TO ×2). About 757 MB in total. |
| Other load prefixes | The p15-10k-06 prefix `run=run-cdd1c95b…` is still present in the bucket. Nothing was deleted. |
| **Lock state after the run** | **Held by graph run run-ae9b974a679e96a4e4afe09036355e6c83d30df9c1bc19969ce1e15769559576, complete (both loads LOAD_COMPLETED).** The lock item `{artifactName: neptune-graph/scholarchain-course-graph-g2, version: CURRENT}` is created by `lockCluster` before submission (NeptuneBulkLoad.scala:277), and no code path releases it. The loads were submitted, so the item exists. The read-only GetItem on `scholarchain-course-artifact-registry` was **KMS-denied** (kms:Decrypt on key d1e38f78-…) and was not worked around. **Consequence:** every later run with `neptune_load: true` is refused at the script's lock gate until a human-approved graph reset. A run with `neptune_load: false` is unaffected. |

## Embedding (EmbedEnqueue and EmbedWork)

**EmbedEnqueue summary** (stream `pipeline/embed-enqueue/eb6881e9dcdd4e35a2ff0afdb7cee004`):

| Field | Value |
|---|---|
| rag run ID | run-8e86f0a8215a313f7e40596fb8b739bdd5a7bf07df48f5ed49d627b7365b10ff |
| graph run ID | run-ae9b974a679e96a4e4afe09036355e6c83d30df9c1bc19969ce1e15769559576 |
| modelVersion | voyage-4-lite/voyage-codec-v1/dim-1024/norm/float |
| exportRecordsDeclared / exportMaxRecords | 1,065,082 / 1,500,000 (same as p15-10k-06) |
| unitsPrepared | 78,785: researcher-profile 58,077; work-summary 10,633; community-summary 8,211; institution-summary 1,397; topic-summary 419; collaboration-path 48. renderRejected 0; assemblyProblems 0 |
| Selection (embedding-selection-v1) | target 10,250, **selected 10,250**, shortfall 0, unitCap 10,500 |
| Selection per type | researcher-profile 7,016; work-summary 1,230; community-summary 1,025; institution-summary 512; topic-summary 419; collaboration-path 48 |
| selectedChunkIdsSha256 | **sha256:bfcaf3ec4fbda09f2b762567b2f3d190c9b60f1911a0f718d50cd4eabe324eb5, identical to p15-10k-05 and p15-10k-06** |
| **Enqueue** | **enqueued 0**; resent 0; alreadyEnqueued 0; skippedUnchanged 0; **metadataRefreshed 10,250**; duplicatesCollapsed 0; rejected 0; budgetRefused 0; sendRequests 0 |
| Tokens (estimate only; no Voyage call) | estimatedTokens 3,093,529 (max 10,000,000); estimatedChars 9,270,418; estimatedUsdAtListPrice 0.06187058 (not spent) |
| rag run manifest | s3://scholarchain-course-rag-577638354140/semantic-context/rag-embedding/run=run-8e86f0a8…/run-manifest.json (1,909 bytes, 05:26:11Z, ListObjectsV2) |

**EmbedWork session 1** (stream `pipeline/embed-work/acb85e0b8743466e815c04e43d1d36ac`):
- status OK, exit 0, stoppedBy queue-drained (backlog 0/0/0);
- received 0, written 0, metadataRefreshed 0, deleted 0, dead letters 0 moved / 0 redrive, rejects 0;
- Voyage: requests 0, texts 0, input tokens 0, throttles 0, transient 0, permanent 0, auth failures 0, budget refusals 0, estimated USD 0;
- durationMs 14,799.

## Vector evidence

| Item | Value | Source |
|---|---|---|
| Vectors written (Voyage voyage-4-lite, -v2 indexes) | 10,250, by p15-10k-05 under content-based keys | p15-10k-05 run report |
| Refreshed under this run's rag run run-8e86f0a8… | **10,250** (`metadataRefreshed`) | embed-enqueue summary |
| Enqueued or newly written in this run | 0 / 0 | embed-enqueue and embed-work summaries |
| Total vectors in the index | Not observed directly. S3 Vectors ListVectors and the ledger table are KMS-encrypted, and the read-only principal is denied kms:Decrypt, as in earlier runs. ListVectors was not attempted. | |
| **Against the target of at least 10,000** | **Met: 10,250 vectors current for this run's selection** (the same selected chunk-ID set) | |

## Counts

| Item | Value | Source |
|---|---|---|
| Mentions / ER candidates | 139,941 / 842,092 | ER stage record |
| ER memory preflight | `entity-resolution: memory preflight er-memory-preflight-v2: candidates=842092 mentions=139941 liveFloor=3.57 GiB recommendedXmx=5.35 GiB maxHeap=6.00 GiB verdict=OK`; Java 17, class version 61 (jar 61) | manifest |
| Metric and ranking items | 58,077 metric + 2,400 ranking created (60,477 loaded); 0 unchanged; 0 rejected; 60,477 store calls; 0 retries; 0 throttled | MetricsLoad summary |
| Name index | candidatesBuilt 40,672 (created 40,672); name entries created 41,426; markers 1,963; loaded 84,061; rejected 0; 125,487 store calls; 0 retries; 0 throttled; erPolicyVersion er-policy-v2 | NameIndexLoad summary |
| policyExclusions | 1,961 (CONFLICT 1,961, REJECTED 0, UNRESOLVED 0) | NameIndexLoad summary |
| Spark run manifest | contentHash sha256:e63c89bb38796cd9e9556a113bf2eaa97a005b94058af4d51f9a96b3a52ae0fe; inputRunIds = the ER and Hadoop run IDs below; 4 dataset snapshots | RecordRunManifest summary |

All counts equal p15-10k-06's. The planned node and relationship counts per label and type also equal p15-10k-06's plan, so the graph content is unchanged.

## Queues, DLQs and alarms after the run (about 05:55Z)

| Queue | Visible | In flight | Delayed |
|---|---|---|---|
| scholarchain-course-embedding | 0 | 0 | 0 |
| scholarchain-course-embedding-dlq | 0 | 0 | 0 |
| scholarchain-course-query-job | 0 | 0 | 0 |
| scholarchain-course-query-job-dlq | 0 | 0 | 0 |

Alarms in ALARM:
- query-api target-tracking `AlarmLow` `…-2d76ab58…` (since 2026-11-23T22:48Z);
- query-api target-tracking `AlarmLow` `…-f10b3b76…` (since 04:39:16Z).

Both are normal idle scale-in signals. `scholarchain-course-pipeline-failed` is not in ALARM. No DLQ or service-health alarm fired. No EMR cluster is active: the only cluster created after 04:00Z is this run's, and it is TERMINATED.

## Cost estimate (against USD 10)

| Item | Estimate |
|---|---|
| EMR 04:29:20 to 05:16:01 (about 47 min; NormalizedInstanceHours 64) | about $0.45-0.65 |
| ECS Fargate: 3 short loader tasks; embed-enqueue (about 12 min); embed-work (under 1 min); neptune-load (about 14 min) | about $0.10 |
| DynamoDB on-demand (about 186,000 loader store calls, 10,250 ledger refreshes and reads, lock, plan and claim writes) | about $0.25-0.50 |
| Voyage | $0: no request |
| Neptune bulk-load I/O (about 757 MB of CSVs, 687,366 elements) | about $0.10-0.30 |
| S3 puts and storage for the 17 load files; SQS, KMS, CloudWatch Logs | under $0.10 |
| NAT gateway hours and data for about 1.4 h | about $0.07-0.10 |
| **Run-attributable total** | **about $1.0-1.8 (well under USD 10)** |

These are list-price estimates, not billing data. The Neptune db.r8g.large instance and the always-on services are standing costs and are not attributed to this run. Amazon Bedrock was not used by the pipeline.

## Run IDs and output locations

| Stage | Run ID | Location |
|---|---|---|
| hadoop | run-a4dbf1a624d70e097302c67927315096ff31459f3966f611ac6142d66c1a12f7 | s3://scholarchain-course-curated-577638354140/curated/hadoop/run=run-a4dbf1a6…/snapshot=crossref-2026-11-23_dblp-2026-10-03_openalex-2026-11-23_orcid-2026-10-22 |
| entity-resolution | run-5ca9b969db36930b85310ead4aa0a545ed789e46e3357370bda83b2e36e59b6d | s3://scholarchain-course-curated-577638354140/curated/entity-resolution/run=run-5ca9b969…/ |
| spark (graph run) | run-ae9b974a679e96a4e4afe09036355e6c83d30df9c1bc19969ce1e15769559576 | s3://scholarchain-course-graph-577638354140/graph/spark-graph-analytics/run=run-ae9b974a…/ |
| rag-embedding | run-8e86f0a8215a313f7e40596fb8b739bdd5a7bf07df48f5ed49d627b7365b10ff | s3://scholarchain-course-rag-577638354140/semantic-context/rag-embedding/run=run-8e86f0a8…/run-manifest.json. Vectors: scholarchain-course-vectors-577638354140, indexes *-v2 |
| neptune load | graph run run-ae9b974a…, planHash 7649fe00… | s3://scholarchain-course-graph-577638354140/graph/neptune-load/run=run-ae9b974a…/plan=7649fe00…/ |
| stage records | | s3://scholarchain-course-reports-577638354140/reports/pipeline/run-0825c30b1f1f-p15-10k-07/ |
| EMR logs | | s3://scholarchain-course-logs-577638354140/logs/emr/j-02386142XMME8IHXJHAQ/ |

## Evidence the human can read with a decrypting or in-VPC principal (not worked around)

- **The lock item** in `scholarchain-course-artifact-registry`, key `{artifactName: neptune-graph/scholarchain-course-graph-g2, version: CURRENT}`. Expected: runId run-ae9b974a…. Also the plan record `{neptune-graph/scholarchain-course-graph-g2, run-ae9b974a…}`.
- **Neptune loader status** for `6d280ed0-1df5-4dfc-97fc-e25a5b20805f` and `8c0b1a60-2051-4068-9df7-4f79690620fe`. Expected: LOAD_COMPLETED, with per-load record counts.
- **An openCypher count of vertices and edges** on the reader endpoint, to confirm 195,491 nodes and 491,875 relationships in Neptune.
- **The S3 Vectors index vector count** (ListVectors) for the -v2 indexes.
- **Step Functions `DescribeExecution`** for `run-0825c30b1f1f-p15-10k-07`. This was KMS-denied for the read-only principal; ListExecutions was used instead.

## Actions not taken

There was no retry, rerun, repair, rollback, graph reset, lock change, queue purge, DLQ redrive or cleanup. EMR capacity, scaling, Terraform, scripts, configuration and source were not changed. The EMR cluster terminated through the state machine's normal path. The approval record was not edited. The script prints "commit it before the next run" for the run manifest; committing it is the human's action.
