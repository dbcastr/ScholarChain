# Phase 15 agent report 126: experiment-engineer, experiment F run f-p15-10k-07-r1 (work order 110, prompt-only; SUCCEEDED)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report, with the human's trigger evidence added.

## Orchestrator verification
- **Before the run:**
  - the tree was clean at HEAD 7393d13, which holds only experiment-approval-f-p15-10k-07-r1.md;
  - its parent is git_sha d2eaf76;
  - the manifest (575ded2a…) and deploy 13 outputs.json (22a4ef3e…) hashes match the record.
- **After the run:**
  - raw/f-p15-10k-07-r1/run-record.json sha256 1bbbc4279c7317899579d851383acb262f63ddd73531eea794dfccc7a208d169;
  - derived/f-p15-10k-07-r1/summary.md sha256 0d0b24556acf8784ec6439ad19a17b37af994a2102498a93f6fbecbe393ed29a;
  - recovery.csv: query-worker, last OK 17:46:19Z, degraded 17:46:48Z, recovered 17:47:17Z, 29 s (upper bound 58 s);
  - only the two new untracked F directories are present.

STATUS: COMPLETE
OWNER: experiment-engineer

## Run
- **Command:** a single background tool call: `scripts/run-experiment.sh --manifest experiments/f-failure-recovery/manifest.json --approval-record docs/agent-runs/phase-15/experiment-approval-f-p15-10k-07-r1.md --outputs-file reports/deployments/20261126T075813Z-b4ac4421c8a4/outputs.json`.
- **Result:** exit 0, `RESULT PASS … collectionErrors=0`. 44 samples, 0 sample errors. Window 2026-11-26T17:37:05Z-17:58:37Z.
- **Derive:** derive.py v12 (3f69a1a1…cb6d); the re-derive was byte-identical.
- **Principal:** the name `ScholarChain`, the same as WO105/106 (decision-17 IAM user fallback). The type was not re-observed: the guard refused a second sed filter.
- **Cost:** reads only, under about USD 0.01, against the 0.1 bound.

## Failure triggers (by the human, in their own terminal)
1. **Poison message** to scholarchain-course-query-job, body `experiment-f-malformed{not json`, MessageId `e6d19662-ce67-4e57-a4d6-dbb022ff29b3`. CloudWatch places it in minute 17:40 (DLQ first_sent 17:40:00Z), about minute 3.
2. **query-worker task stop**: `aws ecs stop-task`, task `442673c97bef422ab5bb8071b15aad59`, reason "experiment F failure injection", accepted at **17:46:57 UTC** by the human's `date -u`.
   - The first attempt failed with ServiceNotFoundException and stopped nothing. The orchestrator's command used the wrong service name (`scholarchain-course-query-worker`; the ECS service is `query-worker`).
   - The stop time printed after the command (17:46:57) is later than the runner's degraded sample (17:46:48Z). The human's `date -u` ran after the stop-task call returned, so the call itself landed between 17:46:19Z and 17:46:48Z.
3. **Pre-window event:** one accidental malformed message was sent before 17:35:11Z. At 17:35:11Z the orchestrator observed query-job and query-job-dlq at 0 visible and 0 in flight. It is outside the window; do not attribute its audit record to this run.

## Measured
- **Queues:**
  - The embedding queue, the embedding DLQ and query-job were at 0 in every sample.
  - query-job-dlq went 0→1 at 17:40:16Z and 1→0 at 17:41:41Z.
  - CloudWatch: query-job had 1 sent, received and deleted (minute 17:40). The DLQ had 1 sent (17:40), then 1 received and deleted (17:41), with oldest-message age at most 64 s.
- **query-worker** (task definition :26):
  - running 1 through 17:46:19Z; 0 at 17:46:48Z; 1 from 17:47:17Z on;
  - ECS event "has started 1 tasks (fa42bd7e…)" at 17:47:07.972Z;
  - "steady state" at 17:49:42.256Z.
- **Recovery:** 29 s by sample timing, at most 58 s. No other service degraded.
- **Neptune** was idle (CPU mean about 7.2%, 0 errors).

## Interpretation (agent, labelled)
- The poison-message path worked end to end: dead-lettered, then drained.
- The dead letter stayed about 64-85 s, not the "within seconds" the manifest expected. The cause (worker poll or drain cadence) is unverified and belongs to service-engineer; no change here.
- ECS replaced the worker within one sample interval.

## Limitations
- The sampling cadence was about 27 s, not 15 s, so recovery is resolved to about 29 s.
- The dlq_not_empty alarm state was not collected.
- Worker log records (MALFORMED_MESSAGE) were not read.
- Idempotency replay was not exercised; the smoke I1/I2 checks are the evidence.
- 60 s Container Insights averages miss the sub-minute gap.
- The triggers came at about minute 3 and minute 9.5, not exactly 2 and 8.
