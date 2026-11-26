# Phase 15 agent report 129: experiment-engineer, experiment D query scaling, run d-query-scaling-p15-10k-07-r1 (work order 115, prompt-only; SUCCEEDED)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

## Orchestrator verification
- **Before the run:**
  - the tree was clean at HEAD 2f69c23, which holds only experiment-approval-d-query-scaling-p15-10k-07-r1.md;
  - its parent is git_sha d4ae265;
  - the manifest 3dba8acd…17dd matches;
  - the experiment key, base URL and AWS_PROFILE were present.
- **After the run:**
  - raw run-record.json sha256 b41cc4dc2d927985e37437459f9cb008885afc174e3f769fde81056c358adc85;
  - derived summary.md sha256 fe8362cf087f8446c1c02a898ee4786764c77278273873e7fedf9dd0c5d671fa;
  - summary.md reads scaleOutObserved True, scaleInObserved True, scaleInDuringLoad False, with no BEDROCK THROTTLED line;
  - only the two new untracked directories are present.

STATUS: COMPLETE
OWNER: experiment-engineer

## Run
- **Command:** a single background tool call: `scripts/run-experiment.sh --manifest experiments/d-query-scaling/manifest.json --approval-record docs/agent-runs/phase-15/experiment-approval-d-query-scaling-p15-10k-07-r1.md --outputs-file reports/deployments/20261126T075813Z-b4ac4421c8a4/outputs.json`.
- **Result:** exit 0, `RESULT PASS … collectionErrors=0`. Window 19:00:44Z-19:38:52Z (38.1 min, tail not cut).
- **Derive:** derive.py v12; the re-derive was byte-identical.
- **Principals:** API principal smoke-test; AWS caller is the decision-17 fallback.
- **query-api autoscaling** (in the run record): request target 4, CPU 60, 1-2 tasks, cooldowns 60 s out and 300 s in.

## Measured
- **Requests:** 120 sent, 120 HTTP 200 and answered; 0 abstained, 0 errors.
- **Latency:** p50 5,978 ms, p95 6,488, p99 6,985, max 9,906, min 4,975. Throughput about 9.9 per minute. Load 19:00:44.952Z-19:12:50.469Z (725.5 s).
- **By phase** (minute-resolution boundary at 19:08:00Z):
  - 1 task, n 72: p50 5,932, p95 6,716, max 9,906;
  - 2 tasks, n 48: p50 6,003, p95 6,361, max 6,666.
- **query-api timeline:**

  | Event | t | Time |
  |---|---|---|
  | 3 full minutes above 4 per task | 3.25 min | 19:01-19:03, 10 per minute |
  | desired 1 → 2 | about 6.25 min | minute 19:07 |
  | running 1 → 2 | about 7.25 min | minute 19:08 |
  | load end | 12.09 min | 19:12:50Z |
  | desired and running 2 → 1 | about 30.25 min (load end + 18.2 min) | minute 19:31 |

  - Per task per minute: 10 at 1 task, then 4.5-5 at 2 tasks.
  - CPU peak 18.5% in minute 19:07.
  - scaleOutAfterLoadStartS 375.0; scaleInAfterLoadEndS 1089.5.
- **Bedrock:**
  - invocations per minute 2, 10, 10, 10, 10, 10, 10, 10, 9, 10, 10, 10, 9, which is 120, equal to the requests;
  - 5,716 input and 1,219 output tokens per query;
  - no throttle, client-error or server-error datapoints.
  - BEDROCK QUOTAS L-CCA5DF70 = 10.
  - maxInvocationsPerMinute 10, within this design's bound of 10.
  - summary.md opens with "SYNTHESIS CALLS ABOVE THE DESIGN BOUND: 12 minute(s) … (maximum 10)". That is derive's d-query-load bound of 8, expected and explained in the README.
- **Sliding windows** (ad hoc, from request starts): at most 11 starts in 60 s, with 46 such windows; the shortest 11-start span was 58,236 ms. Still no throttle and no abstention.
- **Not available:** the request split between the tasks (RequestCount is per target group).
- **Cost:** Bedrock USD 1.417 (list prices), plus the second task for about 24 min (under USD 0.05), against the USD 12 bound. D total about USD 1.80.

## Comparison with the expected timing
- Scale-out came later than estimated: desired 2 at about 6.25 min against 3-5 min expected, and running 2 at about 7.25 min against 5-7 min. Both tasks served for about 4.8 min, not 6-8.
- The load was shorter (12.09 min against 12.8).
- Scale-in matched: desired 1 at load end + 18.2 min against +16-18. Running 1 came in the same minute.

## Interpretation (agent, labelled)
- The scaling mechanism worked as designed: scale-out under load, no scale-in during the load, and scale-in after the 15-minute low window (about 3 min of alarm and scaling delay).
- The second task added no answer capacity, because the loop was closed.
- The 9.9 s request (19:07:43Z) is plausibly a cold start on the new task (ALB p95 9.41 s in that minute while Haiku latency was normal). Unverified.

## Risks and limitations
1. **This run's p50 (5,978 ms) fell below the 6.0 s go bound,** and 46 sliding windows held 11 starts, but there were no throttles. Bedrock likely does not enforce 10 strictly over a sliding 60 s window. Unverified; do not rely on the margin when reusing this shape.
2. **Client timestamp oddity in requests.csv:** in 3 pairs, the next start precedes the previous end by about 0.8 s (after seq 15, 18 and 38), which a single closed-loop client cannot do. Those latencies may be overstated by up to about 0.8 s. The cause is unknown; the runner belongs to infra-engineer. CloudWatch minute counts are unaffected.
3. Task counts have 60 s resolution; there is no per-task split and no alarm transitions.
4. A throttle "zero" means no datapoints.
5. Bedrock metrics are account-wide; the cost is a list-price estimate.
