# Phase 16 repair 01: review-report-01 findings 1-12 routed to experiment-engineer

Recorded by the orchestrator on 2026-11-27.

- Trigger: review-report-01 (code-reviewer) REQUEST_CHANGES on experiments/p16-evaluation/PLAN.md: 3 MAJOR findings (1 clean-build method, 2 local dblp subset exists, 3 small-n intervals) and 9 minor (4-12).
- Owner: experiment-engineer (all twelve findings are in PLAN.md).
- Scope: edit PLAN.md only. No new raw results, no cloud traffic, no gated scripts, no production change. The human's scope decisions (D1-D9) are still open. The orchestrator has proposed defaults to the human (offline only; experiment-engineer's own offline collector; ambiguous ER items, external spot-check and transcript scan recorded as excluded or missing; a decision-18 correction note), and they are not yet confirmed.
- Validation: code-reviewer re-reviews the repaired PLAN.md in a fresh context (review-report-02).
- Rerun evidence: agent-report-02 and review-report-02, when they exist.
