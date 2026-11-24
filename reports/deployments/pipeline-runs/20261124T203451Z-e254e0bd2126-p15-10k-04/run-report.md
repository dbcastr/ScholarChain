# Bounded pipeline run p15-10k-04: FAILED at EmbedWork session 2 (exit 4, 35 dead letters > --max-dead-letters 0; Bedrock Titan V2 throttled at 60 requests/min)

Operator: deploy-engineer (work order 37). Machine evidence in this directory:

- `run-manifest.json` (bounded-pipeline-run-v5, sha256 04bf5a3682a6fb2b0eeaf2070d328955bf9777c44f6ce9ab0675f2c81d0ada80), written by `scripts/run-bounded-pipeline.sh`.
- `script-output.log` (sha256 c18435108d5704f2dc87c4990e8c899d9bbe23caffcf36270619fc355a92c6c7), the script's complete stdout and stderr (copied verbatim from the background-task output file).

Every stage up to and including **EmbedEnqueue** succeeded. The p15-10k-03 fix worked: EmbedEnqueue ran with `exportMaxRecords 1500000` against `exportRecordsDeclared 1065082`, and it enqueued all 9,250 selected units in **720.2 s, under the 900 s bound**. **EmbedWork** then ran into Amazon Bedrock throttling. The on-demand quota for Titan Text Embeddings V2 is **60 requests per minute** (L-26C560CE, not adjustable). About 91 % of the embed calls were throttled, and each 1-hour session wrote 3,658 vectors.
- Session 1 stopped at max-duration (exit 9, the designed loop path).
- After the 1,200 s wait, session 2 wrote another 3,658 vectors. By then 35 messages had reached the queue's `maxReceiveCount` 5, because throttled messages are returned to the queue and received again. The worker counted those 35 as dead letters (code TRANSIENT_FAILURE). With `--max-dead-letters 0`, it exited 4 and the execution failed. The third session was never reached.
- NeptuneLoad was not reached, so the Neptune graph lock was not taken.

## Identity

| Field | Value |
|---|---|
| Run ID | p15-10k-04 |
| Execution | `arn:aws:states:us-east-1:577638354140:execution:scholarchain-course-pipeline:run-e254e0bd2126-p15-10k-04` |
| Result | FAILED (script exit 70). Started 17:03:35Z. The script observed FAILED and recorded the manifest at 20:34:54Z (about 3 h 31 min). The exact stopDate was not read, because DescribeExecution is KMS-encrypted for the read-only principal. |
| Environment, account, Region | course, 577638354140, us-east-1 |
| Code version P | e254e0bd21269faafcf3148e21550ffca012eb71. HEAD 6d387c05e2795485391e2bbc58854a9ef4f07bb4 = P plus the approval record only. |
| Deployed image C | 119551530f95144e7ebcc510d2b054a4751ca46b (deploy 6). C..P has 12 paths, all under reports/ or docs/agent-runs/ (script gate). |
| Approval record | docs/agent-runs/phase-15/pipeline-approval-p15-10k-04.md (approved_by Daniel, expires 2026-11-26T12:00:00Z, cost bound USD 10, neptune_load true) |
| Outputs file | reports/deployments/20261124T164452Z-119551530f95/outputs.json, sha256 9c0e46906251e24ee1e2e6431f150a3d1d1fec25f0bccbb00d0f69286c91a7f6 |
| Configuration | infra/config/scholarchain-config-course.yaml, sha256 a01f5d0f1ae78b05c89dbac28d75659266d121132d41d7d4abece1d4103028bf (input 10k) |
| Dataset snapshots | dblp 2026-10-03; orcid 2026-10-22; crossref 2026-11-23; openalex 2026-11-23 |
| Job jars (sha256, built at P, not dirty) | hadoop d9421ce45992b5ecd3831bcc85e5d6d1378949ab1df91d750fea293aa45fc9bb; entity-resolution 2ca25c35fe924e2078491096fedf1a99f6a28007cc12fc712e1e0fdc74779bf6; spark-analytics c5d524bcc3fb4f06d48da0c837d09f638e7b5c35065b9ee4dddb2fe675b57173. Uploaded to s3://scholarchain-course-artifacts-577638354140/releases/e254e0bd21269faafcf3148e21550ffca012eb71/ |
| Pipeline task definitions | storage-loader:19, embed-enqueue:19 (8192 MiB, 1 vCPU, image tag 119551530f95…), embed-work:19 |
| Image digest observed | embed-work task b833aa0b… : sha256:fc4a52025ce669be6ff60c7c4d6132248657796a3688ff42dc7af75baff047a0 (the only pipeline task still in ECS DescribeTasks) |
| EMR cluster | j-02316565MZMEGXIVN8S, TERMINATED (USER_REQUEST, the state machine's normal path), NormalizedInstanceHours 56 |

## Preflight

**Checked by deploy-engineer before the start (17:01Z):**
- `git status --porcelain` was empty, and `git diff --stat P HEAD` listed only the approval record.
- The outputs sha256 matched the record.
- STS showed account 577638354140 (read-only principal), Region us-east-1.
- Read-only AWS checks:
  - 0 RUNNING executions;
  - all four queues and DLQs at 0/0/0;
  - no active EMR cluster;
  - Neptune `scholarchain-course-graph` available, writer scholarchain-course-graph-0;
  - only alarm in ALARM: query-api target-tracking AlarmLow;
  - embed-enqueue:19 is ACTIVE at 8192 MiB.
- DescribeStateMachine is KMS-encrypted for the read-only principal, so I could not read the live `--max-export-records` flag myself. The human had already verified it, and EmbedEnqueue's summary (`exportMaxRecords 1500000`) confirms it.

**Script gates (all passed, see `script-output.log`):**
- clean tree, and the record is bound to P;
- the outputs are bound to the record;
- run_id and the execution name are unused;
- the deployed configuration equals the committed one;
- C..P only under reports/ and docs/agent-runs/;
- egress present;
- the Neptune opt-in agrees with the deployment;
- account;
- no graph lock on scholarchain-course-graph;
- jar provenance for all three jars.

## Stage timeline (UTC, 2026-11-24)

| Stage | Start | End | Duration | Outcome | Source |
|---|---|---|---|---|---|
| CreateCluster j-02316565MZMEGXIVN8S | 17:03:36.6 | 17:08:26.0 (ready) | 4 min 49 s | OK | EMR ListClusters |
| Hadoop (s-04288591ID2SOL2PCZ1H) | 17:08:39.4 | 17:24:31.7 | 15 min 52 s | COMPLETED; record SUCCEEDED; 5 sub-stages RAN | ListSteps, manifest |
| Entity resolution (s-07400092GYCH36F6EGM5, 6g) | 17:27:49.0 | 17:36:07.1 | 8 min 18 s (readMs 85,992, resolveMs 228,531, writeMs 84,323) | COMPLETED; SUCCEEDED | ListSteps, manifest |
| Spark (s-08714051Q5VC9M4DZR6H) | 17:36:34.2 | 17:46:46.3 | 10 min 12 s | COMPLETED; SUCCEEDED | ListSteps, manifest |
| Cluster termination (normal path) | 17:46:46 | 17:51:49.9 | 5 min 04 s | TERMINATED, USER_REQUEST | ListClusters |
| RecordRunManifest | 17:53:01 | 17:53:06 | durationMs 4,595 | exit 0; CREATED, contentHash sha256:cf74b3511f2a8d5c1bc76127672ce085ab124a79c7d89fc6a82570c5eb5cef4b | CloudWatch Logs |
| MetricsLoad | 17:53:54 | 17:55:44 | durationMs 110,264 | exit 0 | CloudWatch Logs |
| NameIndexLoad | 17:56:33 | 17:59:27 | durationMs 173,319 | exit 0 | CloudWatch Logs |
| **EmbedEnqueue** (e67248fa…) | 18:00:13 | 18:12:14 | **durationMs 720,217 (12 min 0 s)** | **exit 0**; selection done 18:02:55, then about 9 min of enqueueing (925 send requests) | CloudWatch Logs |
| EmbedWork session 1 (781c8dbf…) | 18:13:03 | 19:13:08 | durationMs 3,604,532 | exit 9 INCOMPLETE (stoppedBy max-duration; designed loop path) | CloudWatch Logs |
| EmbedWorkWait | 19:13:08 | 19:33:34 | about 20 min (embed_work_retry_wait_seconds 1200) | | ECS createdAt |
| **EmbedWork session 2** (b833aa0b…) | 19:34:00 (ECS start) | 20:34:05 (summary); ECS stopped 20:34:31 | durationMs 3,605,417 | **exit 4 FAILED**: 35 dead letters > --max-dead-letters 0 | CloudWatch Logs, ECS DescribeTasks |
| EmbedWork session 3, NeptuneLoad | | | | **Not reached** | no log streams |
| Execution end, as seen by the script | | about 20:34:5x | about 3 h 31 min | FAILED | script-output.log, manifest recordedAt 20:34:54 |

- **EmbedEnqueue against the 900 s bound (decision-08):** 720.2 s, which is 180 s (20 %) under the bound. Most of the time was enqueueing (18:02:55 to 18:12:14). Rendering and selection took about 2 min 42 s.
- The task logs no heap figure beyond JVM options (`-XX:InitialRAMPercentage=50.0 -XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError`, so about 6 GiB max heap on the 8192 MiB task). There was no OOM.
- **EmbedWork drain: not achieved.** Two sessions of about 60 min each, separated by a 20 min wait, left 1,934 of 9,250 messages undrained.

## Failure evidence (for the owning agents)

**Failed stage:** EmbedWork session 2, ECS task b833aa0b177c426f92ea324752784053, scholarchain-course-pipeline-embed-work:19, exit 4, image sha256:fc4a5202….

The final log lines of CloudWatch stream `/scholarchain/course/ecs/pipeline-embed-work` `pipeline/embed-work/b833aa0b177c426f92ea324752784053`:

```
embed-work: 35 dead-lettered messages exceed --max-dead-letters 0 (codes TRANSIENT_FAILURE)
{"command":"embed-work","status":"FAILED","exitCode":4,"loaded":3658,"rejected":35,"durationMs":3605417,
 "details":{"stoppedBy":"max-duration","queueDrained":false,"slices":945,"received":9450,"written":3658,"retriedLater":5792,
  "deadLetteredRedrive":35,"embedCalls":9450,"deleted":3658,"facetTruncations":376,
  "bounds":{"maxMessages":15000,"maxDurationMs":3600000,"concurrency":4,"receiveBatchSize":10,"maxInputTokens":5000000},
  "bedrock":{"calls":38143,"succeeded":3658,"transientFailures":34485,"permanentFailures":0,"retries":28693,"inputTokens":815805},
  "rejectCodes":{"TRANSIENT_FAILURE":35},
  "rejectsReports":["s3://scholarchain-course-reports-<account-id>/reports/storage-load/run=run-8d8eedf0…/rejects/rag-embedding-worker-f49fc5c41dda58a3.jsonl"]}}
```

Session 1 summary (stream `pipeline/embed-work/781c8dbf6c284164bdb6a96d01a35c8a`):
- status INCOMPLETE, exit 9, stoppedBy max-duration;
- received 9,650, written 3,658, retriedLater 5,992, deadLetteredRedrive 0;
- Bedrock calls 39,491, succeeded 3,658, transientFailures 35,833, retries 29,841, inputTokens 821,869.

**Root cause (from observed data):**
1. The Bedrock quota L-26C560CE, "On-demand model inference requests per minute for Amazon Titan Text Embeddings V2", is **60, and not adjustable**. L-DE641971, "On-demand model inference tokens per minute for Amazon Titan Text Embeddings V2", is 300,000.
   - 60 requests per minute caps one session at about 3,600 successful embeds per hour. Each session wrote 3,658, so the quota was the binding limit.
   - CloudWatch AWS/Bedrock for amazon.titan-embed-text-v2:0, hourly sums of invocations and throttles:

     | Hour (UTC) | Invocations | InvocationThrottles |
     |---|---|---|
     | 18:00 | 2,870 | 28,052 |
     | 19:00 | 2,401 | 22,443 |
     | 20:00 | 2,045 | 19,823 |

   - No client or server errors were recorded.
   - The worker runs at concurrency 4, which yields about 91 % throttled calls.
2. A message that is still throttled after the in-process retries is left on the queue (`retriedLater`) and received again once the visibility timeout expires. The embedding queue's redrive policy is `maxReceiveCount 5`.
   - At about 1 embed per second, 9,250 messages cycle through several receives.
   - In session 2, 35 messages reached the receive limit and were counted as dead letters, all TRANSIENT_FAILURE, none poison.
   - `embed_work_max_dead_letters` is 0 (variables.tf:1101-1108), so session 2 failed with exit 4 instead of exit 9. Under the state machine, only exit 9 loops (workflow.tf:149, 810). Any other non-zero exit fails at once (variables.tf:1113).
3. The design note at `infra/terraform/variables.tf:1080` says "three sessions carry the 9,250-unit selection at 60 Titan requests per minute". The throughput assumption held: 3,658 per session, so three sessions would give about 10,974 of capacity. The interaction of throttle retries with `maxReceiveCount` 5 and `max-dead-letters 0` was not accounted for, so session 2 failed on transient dead letters.

**Likely owners (no agent repaired, reran or cleaned up anything):**
- **infra-engineer**: the Terraform values and the loop semantics, chosen together with rag-engineer and the human. Candidates:
  - `embed_work_max_dead_letters`;
  - `embedding_queue_max_receive_count` (it must match `embeddingQueue.maxReceiveCount` in the configuration, per config.tf:128);
  - `embed_work_max_iterations` and duration;
  - worker concurrency against a 60 RPM quota;
  - whether TRANSIENT_FAILURE redrives should take the exit-9 path.
- **rag-engineer**: the embed-work client's behaviour against a hard request-rate quota (client-side rate limiting at about 1 request per second rather than concurrency 4 plus retries), and whether a transient throttle should consume SQS receives at all.
- **human architect**: the decision. L-26C560CE cannot be raised, so the options are to pace to the quota, allow transient dead letters, run more or longer sessions, or use Bedrock batch inference (outside the current design).

## Counts

| Item | Value | Source |
|---|---|---|
| Mentions / ER candidates | 139,941 / 842,092 | ER stage record |
| Metric and ranking items | 58,077 metric + 2,400 ranking created (60,477 loaded), 0 unchanged, 0 rejected; 60,477 store calls, 0 retries, 0 throttled | MetricsLoad summary |
| Name index | candidatesBuilt 40,672 (created 40,672), name entries created 41,426, markers 1,963; loaded 84,061; rejected 0; 125,487 store calls, 0 retries, 0 throttled; erPolicyVersion er-policy-v2 | NameIndexLoad summary |
| **policyExclusions** | **1,961 (CONFLICT 1,961, REJECTED 0, UNRESOLVED 0)**, as expected. Markers (1,963) exceed exclusions by 2, the same gap as in p15-10k-02 and -03. Not investigated. | NameIndexLoad summary |
| Spark load export | exportRecordsDeclared **1,065,082**, exportMaxRecords **1,500,000** | EmbedEnqueue summary |
| Units generated | unitsPrepared **78,785** (researcher-profile 58,077, work-summary 10,633, community-summary 8,211, institution-summary 1,397, topic-summary 419, collaboration-path 48); renderRejected 0; assemblyProblems 0 | EmbedEnqueue summary |
| Units selected / enqueued | **9,250 of 78,785** (embedding-selection-v1, target 9,250, shortfall 0). Per type: researcher-profile 6,286, work-summary 1,110, community-summary 925, institution-summary 462, topic-summary 419, collaboration-path 48. Enqueued 9,250, rejected 0, 925 send requests. selectedChunkIdsSha256 sha256:7d3c273c405f132c7f5faae1b5dc55945b982e48ce03d492e04a287092ce7c8f. Estimated tokens 2,822,765 (max 10,000,000). | EmbedEnqueue summary |
| **Vectors embedded** | **7,316** (3,658 + 3,658, written and deleted from the queue, unchanged 0), against the 9,250 target and the 10,000 hard bound | embed-work summaries |
| Embedding queue after the run | 1,934 messages left (351 visible + 1,583 in flight; 9,250 − 7,316 = 1,934, so it reconciles). The DLQ shows 0, so the 35 counted dead letters appear to still be among the 1,934 (not verified per message). | SQS GetQueueAttributes about 20:40Z |
| Facet truncations | 473 (session 1) + 376 (session 2) | embed-work summaries |
| Neptune nodes and edges loaded | **0 / 0** (NeptuneLoad not reached) | |

## ER memory preflight

- `entity-resolution: memory preflight er-memory-preflight-v2: candidates=842092 mentions=139941 liveFloor=3.57 GiB recommendedXmx=5.35 GiB maxHeap=6.00 GiB verdict=OK`
- memoryPreflight version: **er-memory-preflight-v2**. maxHeapBytes 6,442,450,944. Java 17, class version 61 (jar 61).

## Neptune load and lock

- NeptuneLoad was **not reached**, so this run never took the graph lock.
- The script's pre-start gate found no lock (`heldBeforeStart: false` in the manifest).
- I did not read the lock item after the run, because the read-only principal is refused by KMS on that table (see the human list below). It is expected to be absent.
- The Neptune cluster is `available`. Because no graph run is held, a later approved run can still use `neptune_load: true`.

## Queues, DLQs and alarms after the run (about 20:40Z)

| Queue | Visible | In flight | Delayed |
|---|---|---|---|
| scholarchain-course-embedding | **351** | **1,583** | 0 |
| scholarchain-course-embedding-dlq | 0 | 0 | 0 |
| scholarchain-course-query-job | 0 | 0 | 0 |
| scholarchain-course-query-job-dlq | 0 | 0 | 0 |

Alarms in ALARM:
- **`scholarchain-course-pipeline-failed`**: OK to ALARM at 20:35:37Z, caused by this execution;
- the query-api target-tracking `AlarmLow` alarms `…-2d76ab58…` (since 2026-11-23T22:48Z) and `…-f10b3b76…` (since 17:08:16Z): normal idle scale-in signals.

No DLQ or service-health alarm fired.

The 1,934 leftover embedding messages belong to rag run run-8d8eedf0…. The state machine's failure text says "the queued work is kept; a new approved run continues it" (workflow.tf:843). They were not purged. The decision is the human's.

## Bedrock usage

- Titan Text Embeddings V2: 1,637,674 input tokens billed per CloudWatch (639,824 + 539,911 + 457,939). The worker summaries report 821,869 + 815,805 = 1,637,674, which matches.
- Successful invocations: 7,316 per the worker. CloudWatch invocations total 7,316 (2,870 + 2,401 + 2,045). Throttles: 70,318.
- Estimated cost at list price: about USD 0.033 (worker estimates 0.0164 + 0.0163).
- No synthesis-model use by the pipeline.

## Cost estimate (against USD 10)

| Item | Estimate |
|---|---|
| EMR 17:03:36 to 17:51:50 (about 48 min; NormalizedInstanceHours 56; same shape as p15-10k-03) | about $0.45 |
| ECS Fargate: 3 short loader tasks, embed-enqueue (1 vCPU / 8 GiB, 12 min), 2 embed-work sessions (about 61 min each) | about $0.15 |
| DynamoDB on-demand writes (about 186,000 store calls, plus rag ledger writes) | about $0.25-0.50 |
| Bedrock Titan V2 embeddings | about $0.03 |
| SQS (about 2,000 receive requests plus 925 send batches), S3 Vectors puts (7,316), S3, KMS, CloudWatch Logs | under $0.10 |
| NAT gateway hours and data for about 3.5 h | about $0.20 |
| **Run-attributable total** | **about $1.2-1.5 (well under USD 10)** |

These are list-price estimates, not billing data. The Neptune instance and the always-on services are standing costs, not attributed to this run.

## Run IDs and output locations

| Stage | Run ID | Location |
|---|---|---|
| hadoop | run-ad22d42c24cc552d5c362d299cb6086849efad75090692dfb42ae4baa6167442 | s3://scholarchain-course-curated-577638354140/curated/hadoop/run=run-ad22d42c…/snapshot=crossref-2026-11-23_dblp-2026-10-03_openalex-2026-11-23_orcid-2026-10-22 |
| entity-resolution | run-55214e2cead94eaa337f2a424cd89f33e667ef64193814d8affb0e4e5bd74755 | s3://scholarchain-course-curated-577638354140/curated/entity-resolution/run=run-55214e2c…/ |
| spark | run-5a87847a8618b627d6023aa84db2be9d0227b196eab17ac86cb0b27077e3522b | s3://scholarchain-course-graph-577638354140/graph/spark-graph-analytics/run=run-5a87847a…/ (run-manifest.json contentHash sha256:cf74b351…) |
| rag-embedding | run-8d8eedf0b2dabe078bfe5c1f1c9d7b0c1a8f98dc16f612ad79d758b6bc82343c | s3://scholarchain-course-rag-577638354140/semantic-context/rag-embedding/run=run-8d8eedf0…/run-manifest.json (1,927 bytes, 18:02:57Z, HeadObject) |
| embed-work rejects | | s3://scholarchain-course-reports-577638354140/reports/storage-load/run=run-8d8eedf0…/rejects/rag-embedding-worker-f49fc5c41dda58a3.jsonl (17,780 bytes, 20:34:06Z, HeadObject; content not read) |
| stage records | | s3://scholarchain-course-reports-577638354140/reports/pipeline/run-e254e0bd2126-p15-10k-04/ |
| EMR logs | | s3://scholarchain-course-logs-577638354140/logs/emr/j-02316565MZMEGXIVN8S/ |

## KMS-encrypted evidence for the human (read with a decrypting profile; not worked around)

- The Step Functions `DescribeExecution` and `GetExecutionHistory` for `run-e254e0bd2126-p15-10k-04`, for the exact stop time, failure error and cause, and the EmbedWorkWait/loop states.
- `DescribeStateMachine` for `scholarchain-course-pipeline`, to confirm the live embed-enqueue `--max-export-records 1500000` and the embed-work arguments (the human already verified the first).
- The Neptune graph lock item: table `scholarchain-course-artifact-registry`, key `{artifactName: neptune-graph/scholarchain-course-graph, version: CURRENT}`. Expected absent.
- The embed-work rejects report above, 35 records, expected all TRANSIENT_FAILURE. Report aggregates only.
- Optional, the EMR step logs under `s3://scholarchain-course-logs-577638354140/logs/emr/j-02316565MZMEGXIVN8S/steps/` (s-04288591ID2SOL2PCZ1H, s-07400092GYCH36F6EGM5, s-08714051Q5VC9M4DZR6H).

## Actions not taken

There was no retry, rerun, repair, rollback, queue purge, DLQ redrive or cleanup. EMR capacity, scaling, Terraform, scripts and configuration were not changed. The EMR cluster terminated through the state machine's normal path. The script prints "commit it before the next run" for the run manifest. Committing it is the human's action.
