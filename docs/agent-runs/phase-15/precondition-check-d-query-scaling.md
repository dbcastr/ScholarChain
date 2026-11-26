# Phase 15: d-query-scaling precondition check (read-only), 2026-11-26

Performed by the orchestrator through aws-mcp `aws___run_script` (read-only): CloudWatch `DescribeAlarms` with prefix `TargetTracking-service/scholarchain-course-cluster/query-api`, and Application Auto Scaling `DescribeScalingPolicies` for `service/scholarchain-course-cluster/query-api`. Each call was prompted to the human. This covers precondition 2 of the experiments/README.md "d-query-scaling" section.

## Scaling policies
| Policy | Target | Scale-out cooldown | Scale-in cooldown | Scale-in disabled |
|---|---|---|---|---|
| scholarchain-course-query-api-requests | 4 (requests per target per minute) | 60 s | 300 s | false |
| scholarchain-course-query-api-cpu | 60 (ECSServiceAverageCPUUtilization) | 60 s | 300 s | false |

## Managed alarms
| Alarm (suffix) | Metric | Comparison | Threshold | Evaluation periods | Period | State at check |
|---|---|---|---|---|---|---|
| AlarmHigh-5d86f97f… | request count per target (metric math; no MetricName) | GreaterThanThreshold | 4 | 3 | (metric math) | OK |
| AlarmLow-f10b3b76… | request count per target (metric math) | LessThanThreshold | 3.6 | 15 | (metric math) | OK |
| AlarmHigh-cc643ccb… | CPUUtilization | GreaterThanThreshold | 60 | 3 | 60 s | OK |
| AlarmLow-2d76ab58… | CPUUtilization | LessThanThreshold | 54 | 15 | 60 s | ALARM |

- DatapointsToAlarm was not returned, so it defaults to EvaluationPeriods: 3 of 3 high and 15 of 15 low.
- **Result:** request_target 4 is applied. The high request alarm is 3 of 3 above 4, and the low request alarm is 15 of 15 below 3.6. This matches the README's design. The low threshold, previously UNVERIFIED as "below the target", is now observed at 3.6 (90% of 4).
- **Timing of the first check (review-report-36 risk):**
  - The first check ran shortly after d-query-load r1, whose traffic ended at 18:22:35Z. That is why the request AlarmLow then read OK: it was within 15 quiet periods.
  - A re-read at **2026-11-26T18:49:43Z** (DescribeAlarms, read-only) found the request AlarmLow (3.6, 15 periods) in **ALARM since 18:40:16.606Z**, the expected idle state with FILL(…,0).
  - At the same re-read the request AlarmHigh was OK, CPU AlarmHigh OK and CPU AlarmLow ALARM (both since 2026-11-23).
  - Thresholds and evaluation periods were unchanged.
- The CPU low alarm in ALARM is the expected idle state. A scale-in needs both policies to agree, and query-api is at its minimum of 1.
