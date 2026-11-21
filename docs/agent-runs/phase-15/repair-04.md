# Phase 15 repair 04: review-report-06 minor findings, fixed before the C1' commit

Routed by the orchestrator on 2026-11-20.

- Trigger: review-report-06.md, verdict APPROVE, with three minor documentation and wording findings.
- Why before the commit (orchestrator default; reversible): the C..P rule (run-bounded-pipeline.sh:93-95) refuses a pipeline run when infra/**, scripts/** or experiments/** change after the deploy. Fixing these afterwards would cost an extra deploy before the baseline pipeline run.

| # | Owner | Location | Change |
|---|---|---|---|
| 1 | infra-engineer | infra/terraform/README.md:1333-1336 | Against deploy 14, the requests policy is a CREATE with target_value 4, and the service_autoscaling output is new. The in-place 10 -> 4 applies only against a C1' state without decision-05. |
| 2 | experiment-engineer | experiments/README.md:144 | The same wording correction. |
| 3 | experiment-engineer | experiments/tools/derive.py:1840-1843; experiments/README.md:597 | Remove the causal "so retries or other callers added calls" clause (say "retries, faster first attempts or other callers can add calls"), and correct the README row about firstAttemptBoundNote and scope. |

Order: experiment-engineer fixes 2 and 3 and runs test_derive.py. infra-engineer fixes 1. infra-engineer then runs the final full ./scripts/check.sh after both. Rerun evidence: agent-report-14.md (experiment-engineer) and agent-report-15.md (infra-engineer, with the final check path). The orchestrator checks the diff; no further review round, since the changes are text only plus one summary string.
