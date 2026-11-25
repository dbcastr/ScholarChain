# Phase 15 agent report 85: deploy-engineer, p15-10k-05 (FAILED at NeptuneLoad; embedding goal met)

Archived by the orchestrator on 2026-11-25, condensed from the agent's final report (work order 52).
- Evidence (uncommitted when archived): reports/deployments/pipeline-runs/20261125T064433Z-1948e70bdbdb-p15-10k-05/
- Orchestrator verification (read-only):
  - run-manifest.json sha256 0886a49cc9d23479168a1ca0708538bf81d8825641297c5a98d6aa1268fb60aa;
  - script-output.log sha256 0454e693d88272f68764b8374366daa02be31ec84a59fb91ed70d802500c7819;
  - run-report.md sha256 8988f3ba34f067e04b206f98e604f7541f6e387b61ac3376455f48588b5ce747;
  - final line: `RESULT FAIL exit=70 execution run-1948e70bdbdb-p15-10k-05 ended FAILED`;
  - CloudWatch (orchestrator, during the run): the embed-work session 1 summary wrote 10,250, deleted 10,250, rejected 0, throttles 0, model voyage-4-lite/voyage-codec-v1/dim-1024/norm/float.

STATUS: FAILED
OWNER: deploy-engineer

## Stage timeline (UTC, 2026-11-25)

| Stage | Window | Outcome |
|---|---|---|
| CreateCluster | 04:41:26-04:46:14 | ready |
| Hadoop | 04:46:35-05:02:27 | COMPLETED |
| Entity resolution | 05:05:31-05:13:40 | COMPLETED |
| Spark | 05:14:23-05:25:35 | COMPLETED; EMR terminated by the normal path at 05:29:45 (48 normalized instance hours) |
| RecordRunManifest | 05:30:51-05:30:56 | exit 0 |
| MetricsLoad | 05:31:42-05:33:32 | exit 0; 60,477 loaded |
| NameIndexLoad | 05:34:17-05:37:03 | exit 0; 84,061 loaded |
| EmbedEnqueue | 05:37:53-05:49:05 | exit 0; 671.6 s against 1,200 s |
| EmbedWork session 1 | 05:49:59-06:21:58 | exit 9, stoppedBy messages-in-flight (stale SQS approximate count of 50 after a full drain) |
| EmbedWorkWait | 06:22:26-06:42:28 | 1,200 s |
| EmbedWork session 2 | 06:42:45-06:43:01 | exit 0, queue drained (received 0) |
| NeptuneLoad | 06:43:46-06:43:51 | **exit 4: `LOAD_EXPORT_OVER_LIMIT 1200213 records declared > maxRecords 1000000`** |
| Execution | 04:41:26-06:44:17.8 | FAILED (2 h 02 m 52 s); script exit 70 |

## Embedding (Voyage)
- EmbedEnqueue: 10,250 of 78,785 units (target 10,250, shortfall 0).
  - Per type: researcher-profile 7,016, work-summary 1,230, community 1,025, institution 512, topic 419, path 48.
  - exportRecordsDeclared 1,065,082 (bound 1,500,000); about 3.09M estimated tokens.
- **EmbedWork: 10,250 vectors written.** This meets the ≥10,000 goal, equals the target and is under the 10,500 bound.
  - 1,030 Voyage requests; 2,447,950 input tokens.
  - 0 throttles or 429s, 0 transient failures, 0 dead letters, 0 retries.
  - durationMs 1,918,198.
- Per-index counts were not observed: S3 Vectors ListVectors is KMS-denied for the read-only profile.

## Run IDs
- hadoop run-cdd0303d…; ER run-6fae4c23…; spark run-6b5e4145…; rag run-6f687d1d….
- ER preflight: `er-memory-preflight-v2: candidates=842092 mentions=139941 liveFloor=3.57 GiB recommendedXmx=5.35 GiB maxHeap=6.00 GiB verdict=OK`.
- policyExclusions 1,961 (all CONFLICT); markers 1,963.

## Neptune
- Nodes and edges loaded: 0 / 0.
- The refusal happens before any Neptune or ledger write, so the graph lock was never taken (LoaderCommands.scala:125-136). This is inferred, because the lock item read is KMS-denied.

## Health and cost
- Queues and DLQs at 0.
- `scholarchain-course-pipeline-failed` in ALARM from 06:45:37Z, caused by this run.
- Neptune available; no EMR cluster.
- About USD 1.0-1.3 at list price against USD 10. Voyage's 2.45M tokens are inside the free tier.

## Root cause
- `infra/config/scholarchain-config-course.yaml:128` sets `storageRuntime.load.maxRecords: 1000000`. Its comment (lines 120-126) estimated the Neptune planner's four inputs at about 800k rows. The 10k export declares 1,200,213.
- neptune-load has no per-command export bound, unlike embed-enqueue's `--max-export-records`.
- This is the first Phase 15 run to reach NeptuneLoad.

RISKS:
- Raising the shared `storageRuntime.load.maxRecords` also loosens the metrics, name-index and assignment load bounds.
- A rerun creates new graph and rag runs. Whether it reuses or duplicates this run's 10,250 -v2 vectors is unverified.
- Low priority (rag-engineer): embed-work's stop rule trusts SQS approximate counts, which cost one 20-minute wait.

MANUAL ACTION REQUIRED (human, decrypting profile, aggregates only):
- SFN DescribeExecution and GetExecutionHistory;
- ListVectors key counts on the five -v2 indexes (expected 10,250);
- the ArtifactRegistry neptune-graph CURRENT item (expected absent).

BLOCKED-ON OWNER: human architect (fix route), then infra-engineer and/or storage-engineer.
