# Phase 15 agent report 109: deploy-engineer, bounded pipeline run p15-10k-07 SUCCEEDED, including the Neptune load (prompt-only work order 84)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

## Orchestrator verification
- `git status --porcelain` shows only the new evidence directory. HEAD b90f75472f751399cb2451e073ee6f0234661941 = P 0825c30b… plus the approval record.
- Evidence directory: reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/
  - run-manifest.json sha256 6f7674d2b786d0f6dd75f641194bfb1e7133601cfe2725c9ba54dadcf6ad522f;
  - script-output.log sha256 3cbc901d2c7de7085bccd79d04158c56ec3cd2323a9601c7d9847e038009709f;
  - run-report.md sha256 645e7a1c98fbf7dd8f6c7d5e4a84c840455cdd4f954f7df761fae17e9ed538a8.
- script-output.log:192: `==> [run-bounded-pipeline] RESULT PASS execution run-0825c30b1f1f-p15-10k-07 succeeded`, and the script exited 0.
- run-manifest.json: status SUCCEEDED. neptuneGraphLock: checkedBeforeStart true, heldBeforeStart false, artifact neptune-graph/scholarchain-course-graph-g2 (CURRENT). Stage run IDs match the agent's report.

STATUS: COMPLETE
OWNER: deploy-engineer

## Run
- **Command:** `scripts/run-bounded-pipeline.sh --env course --approval-record docs/agent-runs/phase-15/pipeline-approval-p15-10k-07.md --outputs-file reports/deployments/20261126T035850Z-7a29e243067c/outputs.json`. This is the approved form, and it exited 0.
- **Approval:** pipeline-approval-p15-10k-07.md (b90f754), cost bound USD 10, neptune_load true. Outputs sha256 1a5c22d1… matched.
- **Execution:** run-0825c30b1f1f-p15-10k-07 SUCCEEDED, 04:29:20Z to 05:50:35Z (1 h 21 min). EMR j-02386142XMME8IHXJHAQ terminated through the normal path (64 normalized instance hours).
- **Image:** services:7a29e243…, digest sha256:848a2b89…, equal to deploy 12's deployed-images.json. Task definitions :25.
- **Run IDs:**
  - hadoop run-a4dbf1a6…
  - entity-resolution run-5ca9b969…
  - spark (graph run) run-ae9b974a… (run manifest contentHash sha256:e63c89bb…)
  - rag run-8e86f0a8…

## Stages
- **Hadoop:** 15 min, 5 YARN sub-stages RAN.
- **Entity resolution:** 8 min, 139,941 mentions and 842,092 candidates; memory preflight OK at 6g.
- **Spark:** 10 min 28 s.
- **MetricsLoad:** 58,077 metric items and 2,400 ranking items.
- **NameIndexLoad:** loaded 84,061.
- **EmbedEnqueue:** selected 10,250 of 78,785, shortfall 0, selectedChunkIdsSha256 bfcaf3ec… (same as p15-10k-05 and -06). Enqueued 0, refreshed 10,250, rejected 0.
- **EmbedWork:** queue drained, 0 Voyage requests.
- **Vectors:** 10,250 Voyage voyage-4-lite vectors are current for this run's selection. The target of at least 10,000 is met.
- **NeptuneLoad:** exit 0 after 13 min 23 s.
  - Vertex load 6d280ed0… and relationship load 8c0b1a60… both LOAD_COMPLETED. This follows from the exit contract (LoaderCommands.scala:132, 257, 302); the in-VPC status endpoint was not read.
  - Loaded 687,366: 195,491 nodes and 491,875 relationships.
  - Skipped 242,251 (coauthorRowsNotSelected, as in p15-10k-06), rejected 0. planHash 7649fe00…
- The p15-10k-06 OUT_OF_MEMORY_ERROR did not recur on db.r8g.large.

## State after the run
- **Lock:** neptune-graph/scholarchain-course-graph-g2 is held by graph run run-ae9b974a…, by design (put-if-absent, never released). This was inferred from the code path; the direct GetItem was KMS-denied and was not worked around.
- **Health:** queues and DLQs are empty. The only alarms in ALARM are the two query-api AlarmLow scale-in alarms. Neptune g2 is available and protected. No EMR cluster is active.
- **Rollback:** none.
- **Cost estimate:** about USD 1.0-1.8 at list price, excluding standing Neptune and service costs. This is not billing data.

## Risks
- Every later run with neptune_load true is refused at the lock gate until a human-approved graph reset.
- The p15-10k-06 load prefix run=run-cdd1c95b… remains in the graph bucket.
- Optional verification needs a decrypting or in-VPC principal: the lock holder, the loader status, an openCypher count, and the S3 Vectors count.
