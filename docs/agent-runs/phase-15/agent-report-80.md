# Phase 15 agent report 80: deploy-engineer, deploy 7 "Deploy A" (SUCCEEDED, bedrock state)

Archived by the orchestrator on 2026-11-25, condensed from the agent's final reports. The work order (/deploy, work order 48: N b8e1019, plan 0bd53570…, approval plan-approval-7.md) was sent in the agent prompt only.
- **First attempt:** deploy.sh gates 1-4 passed. Gate 5 refused with exit 11, before any mutation, because SCHOLARCHAIN_SMOKE_API_KEY was unset after the WSL reboot. No files were written, so the tree stayed clean for the rerun. AWS was unchanged (services :19, no -v2 indexes, image not pushed). The human restored the key, the orchestrator checked it by presence only, and the same approved command was rerun.
- Evidence (uncommitted when archived): reports/deployments/20261125T021753Z-b8e1019d63e8/ (apply.log, deployed-images.json, deployment.json, outputs.json, pre-deploy-state.json, prior-outputs.err, smoke-test.json, deployment-report.md) and reports/releases/20261125T021753Z-b8e1019d63e8.md.
- Orchestrator verification (read-only):
  - deployment.json: result SUCCEEDED, gitSha b8e1019…, planSha256 0bd53570…, imageDigest sha256:89163598…;
  - smoke-test.json: `"passed": true` × 78 (77 checks plus the overall result);
  - **outputs.json sha256 38b339550e313314cbbb5d7c554bbf89dca6cc38783e7419911e3f301dc69853**.
- The harness flagged the actions as "[Production Deploy]". That is the approved action: exactly the deploy.sh command with plan-approval-7.md, plus read-only aws-mcp calls.

STATUS: COMPLETE
OWNER: deploy-engineer

## Deploy
- **`scripts/deploy.sh`:** exit 0. "Apply complete! Resources: 17 added, 12 changed, 10 destroyed."
  - 4 IAM policies were no-ops at apply, as in deploys 5 and 6.
  - The 10 destroys were the 9 superseded task definitions plus the old content-addressed config object.
  - Nothing stateful was deleted or replaced.
- **Image:** sha256:891635985017d0f047a8e219f45f92f05dcfce4a7f00074e188a52fb1b076326, equal to the local ID and every running task. Scan: CRITICAL 0, HIGH 4, MEDIUM 14, LOW 8.
- **Rollout:** all 9 families on :20. 5 services 1/1, PRIMARY, COMPLETED, failedTasks 0; graph-api 0/0.
- **Read-only confirmations:**
  - 5 -v2 indexes exist, 10 indexes in total;
  - the Voyage secret exists with **no version** (DescribeSecret metadata only; GetSecretValue never called);
  - every family has SCHOLARCHAIN_EMBEDDING_PROVIDER=bedrock and the secret-ARN env var, and **none has a SCHOLARCHAIN_VOYAGE_API_KEY secret**;
  - outputs: provider bedrock, Titan model, voyage_key_injected false, -v1 indexes active.

## Smoke test (02:24:22Z): 77/77 PASS
- S3 covers 10 indexes (v1 and v2, dimension 1024).
- Q1 200 (not abstained); Q2 5/5 claims cite evidence; E1 200; X1 within bounds; I1 replay matched; I2 409; ERR 400.
- H1-H4, R1-R4 and S1-S6 PASS.

## Health
- 19/19 alarms OK. Neptune available. 0 running executions.
- The embedding queue holds 1,934 Titan messages (counted only, not touched). The DLQ, the query-job queue and its DLQ are at 0.

ROLLBACK ACTIONS: none. The rollback target in pre-deploy-state.json is :19 at 1195515.

RISKS:
- The live state-machine definition is UNVERIFIED (KMS).
- The -v2 indexes are empty and the secret has no value, as intended for Deploy A.
- The applied plan is now stale.

NEXT GATE:
1. The human commits the evidence.
2. The human writes the Voyage key and opts out of training.
3. rag-engineer fixes review-19 findings 1-3; infra-engineer fixes findings 4-5 and does the voyage flip (work order 46).
4. Re-review, commit, plan, approval, Deploy B.
5. Queue purge (human), then p15-10k-05.
