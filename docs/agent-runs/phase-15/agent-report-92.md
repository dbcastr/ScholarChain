# Phase 15 agent report 92: deploy-engineer, p15-10k-06 FAILED at NeptuneLoad (bulk load LOAD_CANCELLED_DUE_TO_ERRORS, exit 6; lock held)

Archived by the orchestrator on 2026-11-25, condensed from the agent's final report.
- **Evidence** (uncommitted when archived): reports/deployments/pipeline-runs/20261125T191648Z-a25f84bf522e-p15-10k-06/
  - run-manifest.json sha256 ede2234c…
  - script-output.log sha256 16d9ca65…
  - run-report.md sha256 d739ae5f…
- **Orchestrator verification:** the three sha256 values match. script-output.log:193 reads `RESULT FAIL exit=70 execution run-a25f84bf522e-p15-10k-06 ended FAILED`. The NeptuneLoad and enqueue lines come from CloudWatch Logs, as quoted by the agent; they are not in the script log.

STATUS: FAILED
OWNER: deploy-engineer

## Timeline (2026-11-25 UTC; execution 17:55:05-19:16:33, 1 h 21 min)
- **EMR cluster j-02098181QFHZQX4M6CP8:**
  - Hadoop 15 min 28 s; ER 9 min 04 s; Spark 10 min 46 s;
  - terminated by the normal path at 18:52; NormalizedInstanceHours 48.
- **Loaders:** RecordRunManifest 4.8 s; MetricsLoad 100.7 s; NameIndexLoad 157.3 s; all exit 0.
- **EmbedEnqueue:** 651.7 s of 1,200 s.
  - **`enqueued 0, resent 0, already 0, unchanged 0, refreshed 10250, rejected 0`**;
  - selectedChunkIdsSha256 identical to p15-10k-05 (bfcaf3ec…), so no Spark or ER nondeterminism;
  - exportRecordsDeclared 1,065,082.
- **EmbedWork:** one session, 14.3 s, received 0, written 0. Voyage requests, tokens and 429s all 0; dead letters 0.
- **NeptuneLoad:** 19:12:05-19:16:08, 243 s of 4,800, **exit 6**.
  - The export bound of 1,500,000 passed.
  - Planned 195,491 nodes and 491,875 relationships (planHash 48086334…); 17 files written.
  - **The vertex bulk load cb882447-f76b-47da-945f-921d4aebf802 ended LOAD_CANCELLED_DUE_TO_ERRORS** about 30 s after polling began.
  - The relationship load 951e7773-dcf9-4644-a390-801885649659 was submitted; its final status was not logged.

## State after the run
- **Vectors:** 10,250 refreshed under rag run run-06531bc9…, plus p15-10k-05's 10,250 writes. The target of at least 10,000 is met.
- **Lock:** inferred HELD by graph run run-cdd1c95b655543b07a423fb6f343f1144019e0a9b67a73a13ce31817b072ff4e, incomplete. The loads are submitted only after lockCluster (NeptuneBulkLoad.scala:269), and no code path releases the lock. The direct GetItem was KMS-denied, and the agent did not work around it.
- **Neptune:** may hold partly loaded vertices (unverified).
- **The row-level cause was never logged:** the loader reads only `overallStatus.status` (AwsNeptune.scala:61-72) and never requests details or errors. This was the first Neptune bulk load ever submitted by ScholarChain.
- **Queues and alarms:** all queues 0/0/0. Alarm pipeline-failed is set (this run); no DLQ or health alarm fired. Neptune is available. Cost about USD 0.8-1.3 of 10.
- **Run IDs:**
  - hadoop run-9e982c62…
  - ER run-779fea2c…
  - spark/graph run-cdd1c95b…
  - rag run-06531bc9…
- **ER preflight:** candidates=842092, mentions=139941, verdict OK; same counts as p15-10k-05.

## Blocked on
- **The human:**
  - read the loader errors (in-VPC access);
  - confirm the lock with a decrypting principal;
  - the graph reset (data destruction; infra/terraform/README.md:1070-1078).
- **storage-engineer:**
  - the root cause in the bulk-load CSVs;
  - logging details and errors on a failed load status.
- **infra-engineer:** only if the cause is bulk-load role, S3 or KMS access.
