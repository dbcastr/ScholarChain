# Phase 15 agent report 69: deploy-engineer, deploy 6 (SUCCEEDED)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report. The work order (/deploy, work order 36: N 1195515, plan b5728695…, approval plan-approval-6.md) was sent in the agent prompt only.
- Evidence (uncommitted when archived): reports/deployments/20261124T164452Z-119551530f95/ (deployment-report.md, apply.log, deployed-images.json, deployment.json, outputs.json, pre-deploy-state.json, prior-outputs.err, smoke-test.json) and reports/releases/20261124T164452Z-119551530f95.md.
- Orchestrator verification (read-only):
  - deployment.json: result SUCCEEDED, gitSha 1195515…, planSha256 b5728695…, imageDigest sha256:fc4a5202…;
  - smoke-test.json: `"passed": true` × 73 (72 checks plus the overall result);
  - outputs.json image_tag 1195515…;
  - **outputs.json sha256 9c0e46906251e24ee1e2e6431f150a3d1d1fec25f0bccbb00d0f69286c91a7f6**.

STATUS: COMPLETE
OWNER: deploy-engineer

## Deploy
- Preflight:
  - clean tree;
  - HEAD 38ead33 = N plus the approval record;
  - plan checksum recomputed;
  - 0 running executions;
  - services on :18 with rollout COMPLETED.
- **`scripts/deploy.sh`:** exit 0. "Apply complete! Resources: 9 added, 7 changed, 9 destroyed." The 3 IAM policies were no-ops at apply.
- **Image:** ECR digest sha256:fc4a52025ce669be6ff60c7c4d6132248657796a3688ff42dc7af75baff047a0, equal to the local image ID. Scan: CRITICAL 0, HIGH 4, MEDIUM 14, LOW 8 (unchanged).
- **Rollout:**
  - all 9 families are on :19;
  - pipeline-embed-enqueue and pipeline-storage-loader are 1024/8192, embed-work 1024/2048;
  - 5 services 1/1, PRIMARY, COMPLETED, failedTasks 0, running on the new digest;
  - graph-api 0/0.
- **EmbedEnqueue `--max-export-records 1500000`:** the agent could not verify it (DescribeStateMachine returned KmsAccessDenied, and it did not work around it). **Verified by the human** with a decrypting profile: `describe-state-machine … --query definition | grep -o "max-export-records…"` printed `max-export-records', '1500000'`.

## Smoke test (16:50:05Z): 72/72 PASS
- Q1 200, Q2 5 claims all citing evidence, E1 200, X1 200, I1 replay 200 with the same answer hash, I2 409, ERR 400.
- H1-H4, R1-R4 and S1-S6 PASS.

## Health
- 19/19 alarms OK; the 4 queues and DLQs at 0; Neptune available; 0 running executions.

ROLLBACK ACTIONS: none. The rollback target in pre-deploy-state.json is :18 at 5f3eecf.

RISKS:
- The image digest changed (06f6b286… → fc4a5202…) with unchanged application source, because the image was rebuilt for the new commit tag.
- The live export flag is UNVERIFIED (KMS).
- The applied plan is now stale.

NEXT GATE:
1. The human commits the evidence (= pipeline commit P′).
2. `sbt clean packageJobs` at P′.
3. pipeline-approval-p15-10k-04.md, committed alone.
4. Run p15-10k-04.
