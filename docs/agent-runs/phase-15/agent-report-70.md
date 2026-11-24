# Phase 15 agent report 70: deploy-engineer, pipeline run p15-10k-04 (FAILED at EmbedWork session 2, Bedrock 60 RPM)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report (work order 37, prompt-only).
- Evidence (uncommitted when archived): reports/deployments/pipeline-runs/20261124T203451Z-e254e0bd2126-p15-10k-04/
  - run-manifest.json, written by the script, sha256 04bf5a3682a6fb2b0eeaf2070d328955bf9777c44f6ce9ab0675f2c81d0ada80;
  - script-output.log, sha256 c18435108d5704f2dc87c4990e8c899d9bbe23caffcf36270619fc355a92c6c7, ending `RESULT FAIL exit=70`;
  - run-report.md, sha256 665a7baa…
- Orchestrator verification: all three hashes match; the manifest shows 3 stages SUCCEEDED and status FAILED.
- An orchestrator mid-run read (CloudWatch Logs, read-only) agreed with the agent:
  - EmbedEnqueue summary: OK, loaded 9,250, 720,217 ms;
  - EmbedWork session 1 summary: INCOMPLETE, exit 9, stoppedBy max-duration, loaded 3,658, received 9,650.

STATUS: FAILED
OWNER: deploy-engineer

## Timeline (UTC, 2026-11-24)
| Stage | Duration | Result |
|---|---|---|
| CreateCluster j-02316565MZMEGXIVN8S | 4 min 49 s | ready |
| Hadoop | 15 min 52 s | SUCCEEDED |
| Entity resolution (6g) | 8 min 18 s | SUCCEEDED |
| Spark | 10 min 12 s | SUCCEEDED |
| EMR termination (normal path) | 5 min 04 s | TERMINATED |
| RecordRunManifest | 4.6 s | exit 0 |
| MetricsLoad | 110.3 s | exit 0; 58,077 metric and 2,400 ranking items |
| NameIndexLoad | 173.3 s | exit 0; 40,672 candidates; policyExclusions 1,961 (CONFLICT); rejects 0 |
| **EmbedEnqueue** | **720.2 s** (bound 900 s) | exit 0; exportRecordsDeclared 1,065,082, exportMaxRecords 1,500,000; 9,250 of 78,785 units selected and enqueued; about 2.82M tokens |
| EmbedWork session 1 (18:13-19:13) | 3,604.5 s | exit 9 (max-duration); written 3,658 |
| Wait | about 20 min | |
| EmbedWork session 2 (19:34-20:34) | 3,605.4 s | **exit 4**; written 3,658; 35 TRANSIENT_FAILURE dead letters > `--max-dead-letters 0` |
| Session 3, NeptuneLoad | | not reached |
| Execution | about 3 h 31 min | FAILED |

- ER preflight: `er-memory-preflight-v2: candidates=842092 mentions=139941 liveFloor=3.57 GiB recommendedXmx=5.35 GiB maxHeap=6.00 GiB verdict=OK`.
- Run IDs:
  - hadoop run-ad22d42c…
  - ER run-55214e2c…
  - spark run-5a87847a…
  - rag run-8d8eedf0…
  - All are new, as agent-report-66 predicted.
- **Vectors embedded: 7,316** (3,658 + 3,658) against the 9,250 target and the 10,000 hard bound. Neptune: 0 nodes and 0 edges loaded; the lock was not taken.

## Root cause
- Bedrock on-demand quota for Titan Text Embeddings V2: **60 requests per minute (L-26C560CE, not adjustable)**; tokens 300,000 per minute (L-DE641971).
- One session of 1 h at 60 RPM holds about 3,600 embeds. Each session wrote 3,658, so it was at the quota.
- embed-work calls at concurrency 4 with retries:
  - session 1: 39,491 Bedrock calls, 35,833 transient failures;
  - session 2: 38,143 calls, 34,485 transient failures;
  - CloudWatch: 70,318 throttles in total.
- Throttled messages return to the queue and use up SQS receives (maxReceiveCount 5). In session 2, 35 messages hit the limit and were counted as dead letters. The tolerance is `--max-dead-letters 0`, so the session exited 4 and the execution failed.
- variables.tf:1080 assumed three sessions carry 9,250 units at 60 RPM. That holds only if no receives are wasted on throttles.

## State after the run
- The embedding queue holds 1,934 messages of rag run run-8d8eedf0… (351 visible, 1,583 in flight), which reconciles with 9,250 − 7,316. The embedding DLQ shows 0.
- The 35 messages at maxReceiveCount move to the DLQ on their next receive.
- `scholarchain-course-pipeline-failed` went to ALARM at 20:35:37Z. The query-api AlarmLow alarms are the normal idle signal.
- Cost: about USD 1.2-1.5 against the USD 10 bound (list-price estimate); Bedrock about USD 0.03 for 1,637,674 input tokens.

## Owners named by the agent
- infra-engineer: embed-work values and loop semantics:
  - embed_work_max_dead_letters (0);
  - embedding_queue_max_receive_count (5; it must match the config's embeddingQueue.maxReceiveCount);
  - iterations, duration and concurrency;
  - whether TRANSIENT_FAILURE redrives should take the exit-9 path.
- rag-engineer: embed-work client pacing to a hard request-rate quota (about 1 request per second), and whether throttles should use up SQS receives.
- human architect: the choice between these, and Bedrock batch inference if wanted. Also what to do with the 1,934 queued messages: purging them is data destruction, so no agent does it.

Decrypt reads offered (aggregates only):
- (a) execution history of run-e254e0bd2126-p15-10k-04;
- (b) the state machine embed-work arguments;
- (c) the Neptune lock item;
- (d) the embed-work rejects file s3://scholarchain-course-reports-577638354140/reports/storage-load/run=run-8d8eedf0…/rejects/rag-embedding-worker-f49fc5c41dda58a3.jsonl (17,780 bytes; count by code only);
- (e) the EMR step logs for j-02316565MZMEGXIVN8S.
