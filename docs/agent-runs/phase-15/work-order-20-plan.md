# Phase 15 work order 20: infra-engineer (deploy 2 plan, S3 backend)

Routed by the orchestrator on 2026-11-23 on the human instruction "run the plan". It was recorded here after deploy 2: the order was sent in the agent prompt only, so the tree stayed clean for the plan and for the approval-only commit.

Preconditions checked by the orchestrator (read-only):
- HEAD f8b4c9315562a4cf66d093554180d92b13119f71 (C'); tree clean.
- `git diff --diff-filter=M 75ef1bb f8b4c93 | sha256sum` = b30f29c0…, equal to the check.sh run (target/check/20261123T232015Z-75ef1bbb32cd) and the reviewed diff (review-report-13).
- Local image scholarchain-services:f8b4c93… present.
- AWS_PROFILE=ScholarChain; TF_VAR_budget_notification_email, TF_VAR_ingress_allowed_cidrs, SCHOLARCHAIN_SMOKE_API_KEY and SCHOLARCHAIN_AWS_READONLY_PROFILE set (presence only).

Work order: run exactly `scripts/plan.sh --env course` once, with no repository writes. Then:
- compare with the agent-report-44 estimate;
- quote the widget 11 diff and show 4 nested rows;
- confirm the SEARCH expressions in the LLM usage and EMR widgets;
- report the IAM policy diffs;
- check ECR read-only for the f8b4c93 image.

Result: agent-report-45. Approval: docs/agent-runs/phase-15/plan-aproval-2.md (commit 8ecbb5d; the filename is misspelled as the human wrote it).
