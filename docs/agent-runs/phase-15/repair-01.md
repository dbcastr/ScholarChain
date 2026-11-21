# Phase 15 repair 01: review-report-01 findings to infra-engineer

Routed by the orchestrator on 2026-11-19.

- Trigger: review-report-01.md, verdict REQUEST_CHANGES (1 major, 6 minor) on the WO-01 and WO-02 change set (agent-report-02.md).
- Owner: infra-engineer. Fresh context.

## Findings routed

| # | Severity | Location | Summary |
|---|---|---|---|
| 1 | major | infra/terraform/autoscaling.tf:55-96 | The CPU policy scales in during I/O-bound load, so query-api flaps between 1 and 2 tasks. Drive scale-in from the request metric (metric math `FILL(m1,0)`) or step scaling; stop the CPU policy from scaling in. Re-assert in the tftest. |
| 2 | minor | infra/terraform/autoscaling.tf:38-41 | A configured count of 0 leaves the scaled tasks running while the outputs say 0. Register a symmetric target (min = max = 0). |
| 3 | minor | scripts/plan.sh:241-247 | The plan summary does not flag ECS desired-count increases on update, or aws_appautoscaling_target max capacity, as high-cost. |
| 4 | minor | scripts/lib/experiment.sh:245; scripts/tests/test-experiment-lib.sh:120 | The Hadoop OUTPUT_RECORDS counter does not exist. Use the real counters or record a reason; the fixture must use real counter names. |
| 5 | minor | scripts/run-experiment.sh:485-491, 762 | jhist decompression, parse, size and count failures are dropped silently. Record them in collectionErrors and in the result line. |
| 6 | minor | infra/terraform/tests/scaling_alarms_experiment.tftest.hcl | Vacuous assertions (shared mock json and arn_suffix). Assert the MFA trust statement and use distinct target-group suffixes. |
| 7 | minor | infra/terraform/environments/course.tfvars:37-38 | The comment about turning Neptune off contradicts deletion protection. |

## Reviewer risks also routed

- R-a: experiment_operator max_session_duration (3600 s) versus run lengths. Raise it within a bounded, justified value, or document it and bound the affected manifests.
- R-b: the cycle-2 graph-api stabilization race in deploy.sh:340. Fix now if it is small; otherwise document it for the cycle-2 order.

## Added during the repair

- R2 from agent-report-03.md (experiment-engineer): agent-report-02 claims that dlq_not_empty stays in ALARM until the message expires or is purged. QueryJobQueue.scala:182-205 and QueryWorker.scala:458-495 suggest the worker drains the DLQ copy within seconds. Correct the documentation (README, F trigger notes) to match the code. Sent to the running repair agent.

## Rerun evidence

Pending: agent-report-04.md (infra-engineer repair), then review-report-02.md. (agent-report-03.md is experiment-engineer's step 1b report.)
