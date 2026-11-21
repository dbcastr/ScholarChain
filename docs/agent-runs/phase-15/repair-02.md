# Phase 15 repair 02: review-report-02 minor findings

Routed by the orchestrator on 2026-11-19.

- Trigger: review-report-02.md, verdict APPROVE, with four minor findings and one risk.
- Why now rather than later: the C..P rule (run-bounded-pipeline.sh:93-95) refuses a pipeline run when scripts/** or experiments/** changes after the cycle-1 deploy. Fixing these before the commit avoids an extra deploy.

| # | Owner | Location | Change |
|---|---|---|---|
| M1 | infra-engineer | infra/terraform/tests/scaling_alarms_experiment.tftest.hcl:231-236 | Make the "only target-tracking policies" guard real: assert over every aws_appautoscaling_policy, or statically check that exactly two policy resources exist. Add a mutation (an extra StepScaling policy) that must fail. |
| M4 | infra-engineer | scripts/check.sh:144-146 | G3 parses untracked new JSON and skips deleted index entries. Add a self-test. |
| Risk | infra-engineer | scripts/check.sh | Run experiments/tools/test_derive.py in a check.sh gate (python3 -I), so derive.py regressions are caught. |
| M2 | experiment-engineer | experiments/tools/derive.py:311-315 | Refuse any output path inside any experiments/*/raw tree. Add a test. |
| M3 | experiment-engineer | experiments/tools/derive.py:978, 1076, 1088-1092, 1288-1290 | Paired series: use a timestamp only when both series are present (count the skipped ones), and per-target null when the task level is missing. Add a gap test. |

Rerun evidence: agent-report-07.md (infra-engineer), agent-report-08.md (experiment-engineer), then review-report-03.md (a focused re-review).
