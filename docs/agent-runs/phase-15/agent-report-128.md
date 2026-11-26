# Phase 15 agent report 128: experiment-engineer, d-query-scaling manifest version for 1 client (work order 112 and its follow-up)

Archived by the orchestrator on 2026-11-26, condensed from the agent's two final reports.

## Orchestrator verification
- experiments/d-query-scaling/manifest.json sha256 = 9b574036c30c8fe005058209ad3156dc781f00099f4e075043721ac1863bb725 (the previous version was 83e4ec0c…38a4).
- `git diff HEAD -- experiments | sha256sum` = 1ef482d5dcb9135262c074263ffacc14516f07090e3e57c4d39c8ca452103db3.

STATUS: COMPLETE
OWNER: experiment-engineer

## Change
- **Manifest:** concurrencyLevels changed from [2] to [1]. Unchanged: requestsPerLevel 120, pause 0, metric period 60, scaleInTailMinutes 25, maxDurationMinutes 45, costBoundUsd 12. The notes are rewritten (1,994 of 2,000 characters) and cite d-query-load r1 (summary.md 50241329…c72b) as the latency source.
- **README:** a new section, "d-query-scaling (work order 112, current)", with arithmetic at r1's min, p50 and max and at the 6.0 s and 12 s bounds. Contradicting lines are updated (the manifests table row, the work order 86 readiness go window, the approval-table row with outputs 22a4ef3e…, and run-order step 6). The 2-client "Why 4" text is kept as history.
- **Follow-up:** the alarm shape is now the observed values from precondition-check-d-query-scaling.md (high 3 of 3 above 4, low 15 of 15 below 3.6). Preconditions 2 and 3 are marked done. Older UNVERIFIED mentions in superseded sections are left as history.
- **Validation:**
  - sc_experiment_manifest_errors: VALID, estimated query cost USD 12;
  - a negative control with bound 11 is refused;
  - test_derive.py: 51 OK (derive.py unchanged).

## Arithmetic (1 client, r1 level 1: p50 6,394 ms, min 6,099, max 6,978)
- **Quota:** about 60/L calls per minute: 9.4 at p50, 9.8 at min, 10.0 at 6.0 s. The busiest 60 s hold 10, equal to the quota, so there is **no spare call**. A fast-failing retry, latencies under 6.0 s, or other Haiku use can cause a throttle, which is reported as BEDROCK THROTTLED.
- **Scale-out:** 8-10 requests per minute at 1 task, above 4 in every full minute while L <= 12 s, so desired becomes 2. At 2 tasks each gets 4-5, above the low threshold of 3.6, so there is no scale-in during the load.
- **Timing at 6.4 s:**
  - desired 2 at 3-5 min, second task healthy at 5-7 min;
  - load ends at 12.8 min (12.2-14.0);
  - desired 1 at 29-31 min, running 1 at 31-33 min;
  - tail ends at about 38.8 min, within 45.
- **Go window:** level-1 p50 6.0-12 s with no BEDROCK THROTTLED. r1 meets it (394 ms margin).
- **Cost:** bound USD 12.00; expected Bedrock about USD 1.42 (USD 0.0118 per query from r1 tokens); Fargate under USD 0.05.
- **Write-up caveat:** the second task adds no answer capacity.

## Open items
- **derive v12 flags minutes above 8 calls** (the d-query-load bound), so summary.md will open with "SYNTHESIS CALLS ABOVE THE DESIGN BOUND" at 9-10 per minute. The orchestrator proposes a per-experiment bound in the deferred derive fix round (with review-report-35's minors) and a re-derive of d-query-scaling then.
- The quota's behaviour at exactly 10 per minute, Bedrock enforcement granularity, and any tokens-per-minute quota are unobserved.
