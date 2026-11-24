# Phase 15 agent report 65: deploy-engineer, pipeline run p15-10k-03 (FAILED at EmbedEnqueue)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report (work order 32, prompt-only).
- Evidence (uncommitted when archived): reports/deployments/pipeline-runs/20261124T100413Z-9ab70a8004d5-p15-10k-03/
  - run-manifest.json, written by the script, sha256 8c890e155f2c8affbdafb7b4988e79375942acd5c99e6e2450b43390736bd6d5;
  - script-output.log, sha256 12ca8a895494a3a99064b80052563e2bc06aaa60ab458804367041ab479047e9;
  - run-report.md.
- Orchestrator verification (read-only):
  - the manifest hash matches;
  - the log ends with `RESULT FAIL exit=70 execution run-9ab70a8004d5-p15-10k-03 ended FAILED`;
  - the manifest shows 3 stages SUCCEEDED and status FAILED;
  - variables.tf:1037-1044 has `"10k" = 0`;
  - workflow.tf:467-468 leaves out `--max-export-records` when the value is 0;
  - course.tfvars:141-143 already sizes embed-enqueue at 8192 MiB.

STATUS: FAILED
OWNER: deploy-engineer

## Root cause
EmbedEnqueue (embed-enqueue:18, task aab7102e…) exited 4 after 4.4 s, before writing anything:
`LOAD_EXPORT_OVER_LIMIT 1065082 records declared > maxRecords 1000000`
- With `embedding_max_export_records_by_input["10k"] = 0` the flag is left out, so the bound is the shared storageRuntime.load.maxRecords of 1,000,000.
- The 10K Spark export (graph run run-e59f99ab…) declares 1,065,082 records.
- The variable comment says 2,500,000 is the most an 8192 MiB embed-enqueue task holds. Course already runs embed-enqueue at 8192 MiB.

## Timeline (UTC, 2026-11-24)
| Stage | Duration | Result |
|---|---|---|
| CreateCluster j-0620580AK03PG4UZMZW | 4 min 48 s | OK |
| Hadoop | 15 min 44 s | SUCCEEDED |
| Entity resolution (6g) | 8 min 36 s | SUCCEEDED |
| Spark | 10 min 22 s | SUCCEEDED |
| Cluster termination (normal path) | 4 min 39 s | TERMINATED |
| RecordRunManifest | 4.5 s | exit 0 |
| MetricsLoad | 99.9 s | exit 0; 58,077 metric items and 2,400 ranking items |
| NameIndexLoad | 159.5 s | exit 0; 40,672 candidates; policyExclusions 1,961 (all CONFLICT); rejects 0 |
| EmbedEnqueue | 4.4 s | exit 4 |
| Whole execution | 56 min 36 s | FAILED |

- ER preflight: `er-memory-preflight-v2: candidates=842092 mentions=139941 liveFloor=3.57 GiB recommendedXmx=5.35 GiB maxHeap=6.00 GiB verdict=OK`. The memoryPreflight version is er-memory-preflight-v2.
- Both p15-10k-02 fixes worked: ER at 6g, and the name-index policy exclusions.
- Not reached: EmbedWork, with 0 vectors against the 9,250 target; the Neptune load (0 nodes, 0 edges, lock not taken). The 900 s EmbedEnqueue bound was not measured.
- Run IDs:
  - hadoop run-fe9eea10…;
  - ER run-31771c68…;
  - spark run-e59f99ab…;
  - no rag run.
- Exclusions report: reports/storage-load/run=run-31771c68…/rejects/dynamodb-researcher-name-index.exclusions.jsonl, 2,291,819 bytes.
- Health: all 4 queues and DLQs at 0. Only the query-api target-tracking AlarmLow alarms are in ALARM, which is normal for an idle service. Neptune is available.
- Cost: about USD 1 against the USD 10 bound (list-price estimate).
- Unread: one DynamoDB GetItem on the Neptune lock was refused with KMS AccessDenied. It was not retried.

## Risks
- DynamoDB metric, ranking and name-index items for ER run-31771c68… and graph run-e59f99ab… are now written. A rerun at the same jars and inputs may reproduce the same run IDs, so the put-if-absent behaviour of the loaders on a rerun must be confirmed before the next attempt.
- Markers (1,963) exceed policyExclusions (1,961) by 2. The same gap appeared in p15-10k-02. Not investigated.

BLOCKED-ON OWNER: infra-engineer, for a course value of `embedding_max_export_records_by_input["10k"]` above 1,065,082. The task is already 8192 MiB. The change needs a plan, approval and deploy 6.
NEXT GATE: the human commits the run evidence and decides whether to fix and rerun, or to report 10K as partial.

Human decrypt reads offered by the agent:
- ER step stdout: s3://scholarchain-course-logs-577638354140/logs/emr/j-0620580AK03PG4UZMZW/steps/s-08053462DT8Z3972D7PK/stdout.gz;
- the Step Functions history for run-9ab70a8004d5-p15-10k-03;
- the Neptune lock item: artifact-registry, key neptune-graph/scholarchain-course-graph / CURRENT.
