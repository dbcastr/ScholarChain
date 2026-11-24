# Phase 15 work order 25: infra-engineer (deploy 4 plan, S3 backend)

Routed by the orchestrator on 2026-11-24 on the human instruction "run the plan". It was recorded here after deploy 4: the order was sent in the agent prompt only, so the tree stayed clean for the plan and for the approval-only commit.

Preconditions checked by the orchestrator (read-only):
- HEAD 72cd839d93e66489b1ddbe667f62278b0d6a063c (N); tree clean.
- `git diff --diff-filter=M d6c3c27 72cd839 | sha256sum` = 91263044…. That equals the reviewed diff (review-report-16) and the check.sh run target/check/20261124T045530Z-d6c3c27c7900 (12/12 PASS).
- The added test file has sha256 a624ebbd…, as reviewed.
- Local image scholarchain-services:72cd839… present. The required environment variables are set (presence only).

Work order:
- Run exactly `scripts/plan.sh --env course` once, with no repository writes.
- Compare with agent-report-55's expectation: config object replaced, state machine and terraform_data updated, 9 task definitions replaced, 6 services moving from the live :15.
- Confirm the drift handling, the ER 6g heap and the explain path through the image. Flag IAM, stateful, EMR and network changes. Report the cost delta. Check ECR read-only.

Result: agent-report-56. Approval: docs/agent-runs/phase-15/plan-approval-4.md (commit cbe368f).
