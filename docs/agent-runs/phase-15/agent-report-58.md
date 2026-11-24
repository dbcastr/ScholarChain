# Phase 15 agent report 58: deploy-engineer, bounded pipeline run p15-10k-02 (FAILED at NameIndexLoad)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report.
- Evidence (uncommitted when archived): reports/deployments/pipeline-runs/20261124T065527Z-e1442f07fe82-p15-10k-02/ (run-manifest.json, run-report.md, script-output.log).
- Orchestrator verification (read-only):
  - run-manifest.json sha256 727a8ea4c4379a3a9f8f9cdd55f69e2d987bcaeafe79477219f093655edbabb9, as reported;
  - infra/terraform/workflow.tf:448 passes `--max-rejects ${var.loader_max_rejects}` to name-index-load; variables.tf `loader_max_rejects` default 0, shared by every loader except record-run-manifest;
  - ResearcherNameIndexLoader.scala:123-126 and 612-618: a researcher with any CONFLICT, REJECTED or UNRESOLVED assignment is a NOT_ACCEPTED reject and also gets a marker. The agent's reading is confirmed.

STATUS: FAILED
OWNER: deploy-engineer
WORK ORDER: work-order-26-pipeline.md.

## Result
- Script: `RESULT FAIL exit=70 execution run-e1442f07fe82-p15-10k-02 ended FAILED`. Execution 05:59:16Z to 06:55:04Z (55 min 48 s).
- All script gates passed, including jar provenance for the 3 jars built at P (hadoop 2f6588df…, entity-resolution 586ba329…, spark-analytics dd974c60…).
- **The p15-10k-01 ER fix holds:** ER at 6g SUCCEEDED in 8 min 12 s.
- **Failure:** NameIndexLoad exit 4. `name-index-load: 1961 rejected records exceed --max-rejects 0 (codes NOT_ACCEPTED)`; summary candidatesBuilt 40672, markersBuilt 1963, erPolicyVersion er-policy-v2, written false. Nothing was written to DynamoDB by this stage.
- Not reached: EmbedEnqueue, EmbedWork, NeptuneLoad.

## Timeline (UTC)
| Stage | Duration | Outcome |
|---|---|---|
| CreateCluster j-074885233Q1MU7DSDLQR | 5 min 29 s | OK |
| Hadoop | 15 min 46 s | SUCCEEDED |
| ER (`--jvm-max-heap 6g`) | 8 min 16 s step / 8 min 12 s record | SUCCEEDED |
| Spark | 10 min 34 s | SUCCEEDED |
| Cluster termination | 4 min 33 s | normal path |
| RecordRunManifest | 29 s | exit 0, MANIFEST CREATED (graph run run-8ee0249f…) |
| MetricsLoad | 2 min 10 s | exit 0; 58,077 metric + 2,400 ranking items; 5 throttled retries |
| NameIndexLoad | 1 min 33 s | **exit 4** |

- EmbedEnqueue against the 900 s bound: NOT MEASURED.

## Counts and ER evidence
- Mentions 139,941; ER candidates 842,092; name-index candidates 40,672 + 1,963 markers (≥ 42,633 researchers, inference).
- Works and edges: in the KMS-encrypted graph-analytics-manifest.json, not read.
- ER preflight: `candidates=842092 mentions=139941 liveFloor=2.66 GiB recommendedXmx=4.00 GiB maxHeap=6.00 GiB verdict=OK`; readMs 84,679, resolveMs 219,042, writeMs 88,347.
- Peak RSS and minimum MemAvailable: NOT OBSERVED (step stdout is KMS-encrypted): s3://scholarchain-course-logs-577638354140/logs/emr/j-074885233Q1MU7DSDLQR/steps/s-0707454VD7MLS4NYVBM/stdout.gz.

## Health and cost
- Embedding queue and DLQ 0/0. Neptune load not reached; lock never taken (not re-read after the run).
- ALARM: pipeline-failed (expected); dynamodb-write-throttles (06:53:49Z, probably MetricsLoad, UNVERIFIED); two idle query-api AlarmLow.
- Cost about USD 0.70 against USD 10 (EMR about 2.45 instance-hours, about USD 0.59).

ROLLBACK ACTIONS: none (no rollback policy for pipeline runs; no cleanup or repair).

## State left behind
- S3 run directories for Hadoop, ER and Spark; stage records under reports/pipeline/run-e1442f07fe82-p15-10k-02/.
- Run-ledger MANIFEST for graph run run-8ee0249f…; 58,077 metric and 2,400 ranking items in ResearcherMetricCache for that graph run. Whether the services read them: UNVERIFIED.
- The approval record p15-10k-02 is consumed.

RISKS:
- Rerunning unchanged fails identically: real 10K ER output has non-ACCEPTED assignments; the samples never had any.
- `loader_max_rejects` is shared by all loaders, so raising it globally would also tolerate integrity rejects (for example MISSING_PROVENANCE) elsewhere.

MANUAL ACTION REQUIRED:
1. Commit the run directory before any later run.
2. Optional decrypting reads: the ER step stdout, the rejects report s3://scholarchain-course-reports-577638354140/reports/storage-load/run=run-83b49299…/rejects/dynamodb-researcher-name-index.jsonl (CONFLICT/REJECTED/UNRESOLVED split), the Spark graph-analytics-manifest.json.
3. Decide the NOT_ACCEPTED handling, then a new P and a new approval record with a new run_id.

## Orchestrator addendum: rejects split (human decrypting read, 2026-11-24)
- The human read the rejects report: `1961 CONFLICT=`; no REJECTED or UNRESOLVED. Every NOT_ACCEPTED researcher has at least one CONFLICT assignment and no other non-ACCEPTED kind.
- Source (read-only): Resolver.scala:543 makes an assignment CONFLICT instead of ACCEPTED when the mention's ORCID is contested by OrcidGroupGuard (one ORCID shared by mentions that cannot be one person). Resolver.scala:271 and 304 set pair-level CONFLICT (the guard, and CLUSTER_CONSTRAINT).
- So the exclusions come from the over-merge guard working as designed, not from the missing adjudicator. That is about 4.6% of the ≥ 42,633 researchers; whether that rate is plausible for this input has not been checked.

## Orchestrator addendum C: markers (from agent-report-60)
- The run report's "1,961 NOT_ACCEPTED + 2 other exclusions" inference is wrong. `markersBuilt` counts one marker per name key; all 1963 markers belong to the 1961 NOT_ACCEPTED researchers (two extra name-variant keys). The ER run report confirms researchers = 42,633 = 40,672 + 1,961.

## Orchestrator addendum B: ER memory samples (human decrypting read of the ER step stdout, 2026-11-24)
- 15 samples (start, 13 running at 30 s intervals, end); MemTotal 16,170,152 kB; swap 0.
- Start: MemAvailable 8,685,824 kB (8.28 GiB), consistent with WO22's 8398 MiB measurement.
- **Peak jobTreeRss 5,835,440 kB (5.57 GiB)**, about 0.93 × the 6 GiB Xmx; it plateaued at 5.83 GB for the last 8 samples.
- **Minimum MemAvailable 2,772,188 kB (2.64 GiB)** at the peak; no OOM, no ExitOnOutOfMemoryError.
- End: MemAvailable 8,591,484 kB, jobTreeRss 0.
- Reading: the heap grew close to its maximum while the preflight live floor was 2.66 GiB, so RSS reflects heap growth allowed by Xmx, not live demand. JVM overhead outside the heap stayed below Xmx in RSS terms.
- GC log, last 15 pauses only (GC(206)-GC(220), 06:31:02-06:31:36, the final minute of the job): all G1 Young, `4825M->2881M(5380M)`, pauses 1.3-2.0 ms.
  - Heap after collection 2881 MiB (2.81 GiB), about 6% above the preflight liveFloor of 2.66 GiB; committed heap 5380 MiB (5.25 GiB).
  - Whole run (second human read): **maximum heap after any pause 3280 MiB (3.20 GiB); 0 Full GC.**
  - 3280 MiB is about 1.20 × the preflight liveFloor (2724 MiB), and 80% of the preflight recommendedXmx (4 GiB). It is an upper bound on live data: after a young pause, the old generation can still hold garbage.
  - Calibration input for entity-resolution-engineer (deferred follow-up): at 10K the liveFloor coefficient is up to about 20% low, and recommendedXmx would have left about 0.8 GiB above the observed peak. The fixed 6 GiB heap kept 2.8 GiB.

BLOCKED-ON OWNER: human architect (fix decision); candidates infra-engineer, storage-engineer, entity-resolution-engineer.
NEXT GATE: human decision on the fix; evidence commit.
