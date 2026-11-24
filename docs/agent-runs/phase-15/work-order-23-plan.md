# Phase 15 work order 23: infra-engineer (deploy 3 plan, S3 backend)

Routed by the orchestrator on 2026-11-24 on the human instruction "run the plan". It was recorded here after deploy 3: the order was sent in the agent prompt only, so the tree stayed clean for the plan and for the approval-only commit.

Preconditions checked by the orchestrator (read-only):
- HEAD 5960e0592a53f09d8b1e6c93095a23f1956d546a (C''); tree clean.
- `git diff --diff-filter=M 29d9340 5960e05 | sha256sum` = 083f947d…. That equals the reviewed diff (review-report-15) and the check.sh run target/check/20261124T032041Z-29d93402bb5f (12/12 PASS).
- Local image scholarchain-services:5960e05… present.
- The required environment variables are set (presence only).

Work order:
- Run exactly `scripts/plan.sh --env course` once, with no repository writes.
- Compare with agent-reports 50 and 51: about 1 in-place change, the state machine, ER argument 10g → 6g.
- Flag IAM, stateful, EMR-capacity and network changes. Report the cost delta. Check ECR read-only.

Result: agent-report-52. Approval: docs/agent-runs/phase-15/plan-approval-3.md (commit 2850fbc).
