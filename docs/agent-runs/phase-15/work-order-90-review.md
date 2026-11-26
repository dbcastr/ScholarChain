# Phase 15 work order 90: code-reviewer, review the services rebind and the README-only experiments delta

Issued by the orchestrator on 2026-11-26 after agent-reports 111 and 112.

## Scope (read-only, against HEAD b90f754)
1. **The infra diff:** `git diff HEAD -- infra scripts | sha256sum` = 20d3aa33f2d746d9752f9f7b6f16552829b508f3bc8fbb8eb76a198ebd71ad7e. This is course.tfvars services_graph_run_id and services_er_run_id, plus the comment (agent-report-112, work order 88).
2. **The experiments delta since review-30:** experiments/README.md only (work order 89, agent-report-111). The whole experiments diff is now 075d6116b56b0d1bfb0d0e6650a362adc5d7b3f1818950e8500870bd01213083; it was fd50d0ed… at review-30. Confirm the five manifests, derive.py and test_derive.py are unchanged since review-30, and that the four findings are fixed accurately.

## Focus
- **The run IDs:** are they p15-10k-07's graph and ER runs (its run-manifest.json)? Is every comment fact supported by the run manifest or report?
- **The expected plan:** 6 add, 6 change, 6 destroy, nothing stateful or IAM. Is the flow analysis complete (locals.tf:293-294, 316-320; compute.tf:92-95, 156, 213)?
- **Smoke test:** confirm it is dataset-independent, and judge how likely Q1 is to answer without abstaining on the 10K data. The p15-10k-07 MetricsLoad wrote 58,077 metric and 2,400 ranking items; check the ranking for window 2015-2026 would exist.
- **graph-api at 0:** does the D question (top-5 ranking through query-api / query-worker) or F depend on graph-api running? If yes, D is not ready after this deploy.
- Ownership; no secrets, CIDR or budget address.

## Constraints
- No sbt, no gated scripts, no AWS.
- Return APPROVE or REQUEST_CHANGES with file:line findings.
