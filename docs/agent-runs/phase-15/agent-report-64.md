# Phase 15 agent report 64: deploy-engineer, deploy 5 (SUCCEEDED)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report. The work order (/deploy, N 5f3eecf, plan 9dfdfd39…, approval plan-approval-5.md) was sent in the agent prompt only.
- Evidence (uncommitted when archived): reports/deployments/20261124T085001Z-5f3eecf16c44/ (deployment-report.md, apply.log, deployed-images.json, deployment.json, outputs.json, pre-deploy-state.json, prior-outputs.err, smoke-test.json) and reports/releases/20261124T085001Z-5f3eecf16c44.md.
- Orchestrator verification (read-only):
  - deployment.json: result SUCCEEDED, gitSha 5f3eecf…, planSha256 9dfdfd39…, imageDigest sha256:06f6b286…;
  - smoke-test.json: `"passed": true` × 73 (72 checks plus the overall result);
  - **outputs.json sha256 7f1a957349c3bd2a943c90dcd19f85bcc25b777b8944d7ab6d67641c9b603c26**, pipeline config sha a01f5d0f….
- The harness flagged the agent's actions as "[Production Deploy]". That is the approved action: exactly `scripts/deploy.sh --env course --plan-dir …/20261124T084311Z-defaults --approval-record docs/agent-runs/phase-15/plan-approval-5.md`, plus read-only aws-mcp calls.

STATUS: COMPLETE
OWNER: deploy-engineer

## Deploy
- Preflight: clean tree; HEAD b8399d5 = N plus the approval record; the plan checksum recomputed; 0 running executions; services on :17 with rollout COMPLETED.
- **`scripts/deploy.sh`:** exit 0. "Apply complete! Resources: 9 added, 8 changed, 9 destroyed." The 3 IAM policies were no-ops at apply.
- **Image:** ECR digest sha256:06f6b28663ccad089f13cb8ed0ed08b9c8ba7921f9f080f966811721dc89fc92, equal to the local image ID. Scan: CRITICAL 0, HIGH 4, MEDIUM 14, LOW 8.
- **Rollout:** all 9 families are on :18. The 6 services have one PRIMARY deployment with rollout COMPLETED and failedTasks 0. The running tasks report the new digest; graph-api is 0/0.
- **Post-deploy checks:** IAM statement counts 9/19/11 with the same SIDs; the pipeline_config key unchanged (last modified at deploy 4).

## Smoke test (08:55:17Z): 72/72 PASS
| Check | HTTP | latencyMs (service logs) |
|---|---|---|
| X1 explain | 200 | 2250 |
| E1 evidence | 200 | 1077 |
| Q1 query | 200 | 12327 |
| I1 replay | 200 | 688 |
| I2 | 409 | 71 |
| ERR | 400 | 1 |

Also: Q2 5 claims, all citing evidence; H1-H4, R1-R4 and S1-S6 PASS.

## Health
- 19/19 alarms OK; the 4 queues and DLQs at 0; Neptune available; 0 running executions; ALB targets healthy.

ROLLBACK ACTIONS: none (the rollback target in pre-deploy-state.json is :17 at 72cd839).

RISKS:
- Q1 took 12.3 s (deploy 4: 11.0 s), inside the 25 s timeout.
- The state machine definition is UNVERIFIED live (KMS).
- The applied plan is now stale.

NEXT GATE: human release approval and the evidence commit (= pipeline commit P); then `sbt clean packageJobs` at P, the pipeline approval for p15-10k-03, and the run.
