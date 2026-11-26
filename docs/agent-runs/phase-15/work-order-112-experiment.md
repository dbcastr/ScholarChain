# Phase 15 work order 112: experiment-engineer, d-query-scaling manifest version for 1 client (human decision: option 1)

Issued by the orchestrator on 2026-11-26. The human chose option 1 after d-query-load r1 (agent-report-127).

## Background
- **d-query-load r1** measured answered latency of p50 6,394 ms at level 1 (min 6,099, max 6,978) and 6,369 ms at level 2. There were 0 throttles, 0 abstentions, and at most 8 Haiku invocations per minute. The Haiku quota L-CCA5DF70 = 10 per minute; the deployed query-api request target is 4, autoscaling 1-2.
- **The current d-query-scaling manifest** (sha256 83e4ec0c…38a4) is 2 clients × 120, scaleInTailMinutes 25, maxDurationMinutes 45, cost bound 12. It was sized on 15.8 s latency, and its go condition (experiments/README.md:559-562: level-2 p50 15 to about 20 s) is not met. At 6.4 s, 2 closed-loop clients make about 18.75 calls per minute, above the quota.

## Task (experiments/d-query-scaling/manifest.json and experiments/README.md only)
1. **New manifest version.** Use concurrencyLevels [1] and keep the other parameters unless the arithmetic requires a change: requestsPerLevel 120, pause 0, metricPeriodSeconds 60, scaleInTailMinutes 25, maxDurationMinutes 45, costBoundUsd 12. Follow the repository's manifest-versioning conventions. Rewrite the notes for the 1-client design, citing d-query-load r1 (run id and summary.md sha256 50241329…c72b) as the latency source.
2. **Redo the arithmetic** in the README "d-query-scaling" section for 1 client at the measured latency (about 6.0-7.0 s; use the r1 min, p50 and max):
   - **Quota side:** calls per minute is about 60/L. Show the worst case at the r1 minimum (6,099 ms, about 9.8 per minute) and at 6.0 s (10 per minute, equal to the quota, not above it). Explain the retry behaviour on a throttle (up to 2 immediate retries) and how a throttle would be reported (BEDROCK THROTTLED). State the margin honestly.
   - **Scale-out side:** at 1 task the per-target rate is about 9-10 per minute, above 4, for 3 consecutive minutes, so desired = min(2, ceil(rate/4)) = 2. At 2 tasks each gets about 4.5-5, still above 4, so there is no scale-in during the load. Give the latency upper bound below which every full minute stays above 4 (expected about 12 s).
   - **Load duration** (120 × L) and the expected timing table: scale-out, second task healthy, load end, desired 1, running 1, tail end. Check it fits maxDurationMinutes 45 with scaleInTailMinutes 25 and the runner's tail-cut rule.
   - **The new go window:** the d-query-load level-1 answered p50 between the quota bound (about 6.0 s) and the scale-out bound (about 12 s), with no BEDROCK THROTTLED. State that r1's 6,394 ms satisfies it, and by how much.
   - **Cost:** bound per the runner formula; expected Bedrock from r1's measured tokens per query (182,912 input and 39,008 output over 32 queries, list prices USD 1 and USD 5 per M).
   - **The write-up caveat:** the second task adds no answer capacity, because the loop is closed and the quota is account-wide.
3. **Preconditions list.** Update it, keeping request_target 4 (already deployed per agent-report-127), the describe-alarms read-only check, query-api at 1 task after 5 quiet minutes, no other Haiku use, and embed-work idle.
4. **Validation.** Validate the manifest against the runner's schema without running anything gated (for example the documented validate-only mode if the README names one and it is allowed for you; otherwise jq checks). Run test_derive.py if any derive behaviour depends on a single level (it should not change).

## Constraints
- Edit only experiments/d-query-scaling/manifest.json and experiments/README.md. No derive.py change unless strictly required; if one is, stop and report it.
- No AWS. Do not run scripts/run-experiment.sh in a mode that calls AWS. No commit. No scripts/check.sh.
- Report:
  - the new manifest sha256;
  - `git diff HEAD -- experiments | sha256sum`;
  - the full new manifest.
