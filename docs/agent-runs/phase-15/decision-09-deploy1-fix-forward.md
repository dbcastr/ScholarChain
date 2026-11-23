# Phase 15 decision 09: deploy 1 fix forward (recorded by the orchestrator, 2026-11-23)

- **Fix forward, option (a).** Deploy 1 (cf94167, plan 12c2b330) ended APPLY_FAILED; see agent-report-43. The human chose to repair the dashboard and redeploy rather than roll back through incident-responder.
- **F2 kept.** In the LLM usage and EMR widgets, the Metrics Insights `SELECT` queries are replaced with `SEARCH` expressions (agent-report-44; review-report-13 verified them).
- **The 2 minor findings of review-report-13 are deferred as follow-ups**, as the orchestrator recommended. The human did not object.
  1. The widget 11 assertion checks only the row count, not the per-row metric names and services.
  2. The check.sh G9 header does not list every registry-dependent terraform test.
  Both belong to infra-engineer.
