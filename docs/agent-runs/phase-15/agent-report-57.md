# Phase 15 agent report 57: deploy-engineer, deploy 4 (SUCCEEDED)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report.
- Evidence (uncommitted when archived):
  - reports/deployments/20261124T054107Z-72cd839d93e6/: deployment-report.md, apply.log, deployed-images.json, deployment.json, outputs.json, pre-deploy-state.json, prior-outputs.err, smoke-test.json;
  - reports/releases/20261124T054107Z-72cd839d93e6.md.
- Orchestrator verification (read-only):
  - deployment.json: result SUCCEEDED, gitSha 72cd839…, headSha cbe368f…, planSha256 8fdae646…, imageDigest sha256:c644df75…;
  - smoke-test.json: 72 results, 0 failed;
  - outputs.json sha256 317dcc4211aae68dc290fffe3fffb20ab28f75e8053dac2aedf43a2af0d089ea, with image_tag 72cd839… and pipeline_config sha256 a01f5d0f….

STATUS: COMPLETE
OWNER: deploy-engineer
WORK ORDER: /deploy, Phase 15 deploy 4: N 72cd839, plan 8fdae646…, approval docs/agent-runs/phase-15/plan-approval-4.md.

## Deploy
- **Preflight:**
  - clean tree; HEAD cbe368f = N plus the approval record only;
  - the checksum agrees across the file, plan.sha256, the metadata and the record;
  - 0 RUNNING executions;
  - all 6 services on :15 (f8b4c93), rollout COMPLETED.
- **`scripts/deploy.sh …`:** exit 0. "Apply complete! Resources: 10 added, 10 changed, 10 destroyed."
  - The 3 IAM policies were no-ops at apply. GetRolePolicy before and after is identical (9/19/11 statements). The agent's first pipeline_operator mismatch came from its own transcription error.
- **Image:** scholarchain/course/services:72cd839…, digest sha256:c644df75…, equal to the local image ID. Scan: CRITICAL 0, HIGH 4, MEDIUM 14, LOW 8.
- **Task definitions :17** for all 9 families. The running tasks report digest c644df75. graph-api is 0/0 on :17.
- **Rollout:** all 6 services have one PRIMARY deployment, rollout COMPLETED; query-worker last, at 05:45:12Z.
- **Drift resolved:** live state equals Terraform state.
- **New config object:** config/course/a01f5d0f…/scholarchain-config.yaml, 23423 bytes, SSE-KMS.

## Smoke test (checkedAt 05:46:06Z): 72/72 PASS
"RESULT PASS deployed revision 72cd839d93e66489b1ddbe667f62278b0d6a063c verified in course"

| Check | Status | latencyMs (service logs) |
|---|---|---|
| X1 explain | 200 | 2849 |
| E1 evidence | 200 | 856 |
| Q1 query | 200 | 10994 |
| I1 replay | 200 | 589 |
| I2 | 409 | 24 |
| ERR | 400 | 1 |

## Health (about 05:48Z)
- 19 alarms OK; 4 queues and DLQs at 0.
- Neptune available (db.t4g.medium, private).
- 0 RUNNING pipeline executions; no new rollback executions.

ROLLBACK ACTIONS: none.

RISKS:
- X1 at 2849 ms is above the incident's recorded worst case (2765 ms); 2.1× under the 6000 ms limit. Explain latency is about 3 s on 0.25 vCPU; F2 and F3 remain the levers.
- Q1 took about 11 s cold, within the 25 s smoke timeout.
- The old config key d6b42464… was deleted by the planned replacement (versioned bucket).
- 4 HIGH image findings (unchanged).
- The state machine definition is UNVERIFIED live (KMS).
- The applied plan is now stale.

NEXT GATE: the human release approval and the evidence commit (= pipeline commit P); then `sbt clean packageJobs` at P, the pipeline approval for p15-10k-02, and the bounded run.
