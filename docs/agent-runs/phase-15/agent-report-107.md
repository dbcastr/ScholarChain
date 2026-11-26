# Phase 15 agent report 107: deploy-engineer, deploy 11 (graph-reset plan A) SUCCEEDED (prompt-only work order 82)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.
- **Orchestrator verification:**
  - reports/deployments/20261126T033810Z-5b8bf8ea3101/outputs.json sha256 9d716196467a366009dac7eeb4b746ce60810379da5eebf846eb27417ea9243b;
  - deployment.json SUCCEEDED;
  - smoke-test.json failures 0.
- The human amended the approval commit c77916f into d31af5e, removing two stray git-command lines; every `key: value` field is unchanged. HEAD at deploy: d31af5e.

STATUS: COMPLETE
OWNER: deploy-engineer

## Deployment
- **Commit:** 5b8bf8ea3101c1364b1b9be054960e49052e111d. Plan 3bccdf7a…, approval docs/agent-runs/phase-15/plan-approval-11.md (cost bound USD 20).
- **Command:** `scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261126T033255Z-defaults --approval-record docs/agent-runs/phase-15/plan-approval-11.md`, exit 0.
  - Gate 6: "the plan deletes or replaces no stateful resource".
- **Apply:** "Apply complete! Resources: 9 added, 8 changed, 9 destroyed."
  - Modified: the Neptune cluster (30 s), the 6 services and the state machine.
  - The 3 policy re-reads were no-ops.
  - Destroyed: only the :23 task definitions.
- **Smoke:** `RESULT PASS deployed revision 5b8bf8ea3101c1364b1b9be054960e49052e111d verified in course`. 77/77 passed; query qry-51f98c73… gave 5/5 cited claims.
- **Image:** services@sha256:d9be9a9d7dbef898d046a2ef8f72b02c46857a456cc62b73aba085f833b566b6. Scan CRITICAL 0, HIGH 40 (was 10), MEDIUM 63 (was 28).
- **Revisions:** :24 for all 9 task definitions. 5 services at 1/1 with rollout COMPLETED; graph-api at 0/0.
- **Neptune after the deploy** (read-only):
  - scholarchain-course-graph: DeletionProtection false, available, engine 1.4.8.1;
  - scholarchain-course-graph-0: db.t4g.medium, available, no pending modifications.
- **Health:** 19/19 alarms OK, SQS empty, 0 running executions.
- **Rollback:** none (target :23).
- **Evidence:** reports/deployments/20261126T033810Z-5b8bf8ea3101/ and reports/releases/20261126T033810Z-5b8bf8ea3101.md.

## Risks
- The cluster is unprotected until plan B, and a service rollback would not restore protection.
- Image scan HIGH findings rose from 10 to 40 (CRITICAL 0): route to build-engineer or dependency-updater after the 10K run.
