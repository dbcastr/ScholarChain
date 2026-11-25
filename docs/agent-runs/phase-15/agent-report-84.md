# Phase 15 agent report 84: deploy-engineer, deploy 8 "Deploy B" (SUCCEEDED, voyage state)

Archived by the orchestrator on 2026-11-25, condensed from the agent's final report. The work order (/deploy, work order 51: N 7042af6, plan 9acce556…, approval plan-approval-8.md) was sent in the agent prompt only.
- Evidence (uncommitted when archived): reports/deployments/20261125T042437Z-7042af6c08c7/ (apply.log, deployed-images.json, deployment.json, outputs.json, pre-deploy-state.json, prior-outputs.err, smoke-test.json, deployment-report.md) and reports/releases/20261125T042437Z-7042af6c08c7.md.
- Orchestrator verification (read-only):
  - deployment.json: result SUCCEEDED, gitSha 7042af6…, planSha256 9acce556…, imageDigest sha256:bfe5f0cc…;
  - smoke-test.json: `"passed": true` × 78 (77 checks plus the overall result);
  - outputs.json embedding: active indexes all -v2, embedding services query-api and query-worker, pipeline embed-work;
  - **outputs.json sha256 1f106c8deaf9f8bc240e8e796629d334afd56942c72bebadaebb8f9b7cd03c63**.
- The harness flagged the actions as "[Production Deploy]". That is the approved action: exactly the deploy.sh command with plan-approval-8.md, plus read-only aws-mcp calls.

STATUS: COMPLETE
OWNER: deploy-engineer

## Deploy
- **`scripts/deploy.sh`:** exit 0. "Apply complete! Resources: 10 added, 16 changed, 10 destroyed."
  - 3 IAM policies were no-ops at apply.
  - The destroys were the 9 :20 task definitions plus the old config object.
  - Nothing stateful was touched.
- **Image:** sha256:bfe5f0ccc84f323dd5044127c3a534c3db0a11abad8117e4e046dde1b0930889, equal to the local ID and every running task. Scan: CRITICAL 0, HIGH 4, MEDIUM 14, LOW 8.
- **Rollout:**
  - all 9 families on :21, with provider voyage and model voyage-4-lite;
  - **the SCHOLARCHAIN_VOYAGE_API_KEY secret is in exactly query-api, query-worker and embed-work**;
  - 5 services 1/1, COMPLETED, failedTasks 0; graph-api 0/0.
- **Startup with the key:**
  - query-api logged `warmup_completed` and `started` at 04:25:40Z;
  - query-worker logged `started` and `warmup_completed` at 04:25:31-32Z;
  - no `startup_failed`, so the model guard passed against -v2 (inferred).
  - The secret's LastAccessedDate is 2026-11-25.
- outputs: provider voyage, voyage_key_injected true, -v2 active.

## Smoke test (04:29:38Z): 77/77 PASS
- Q1 200, **abstained false**. The -v2 indexes are empty, so the answer is graph evidence.
- Q2 5/5 claims cite evidence; E1 200; X1 within bounds (config sha 02091909…); I1 replay OK; I2 409; ERR 400.
- H1-H4, R1-R4 and S1-S6 PASS (S3 covers 10 indexes).

## Health
- 19/19 alarms OK. Neptune available. 0 running executions.
- The embedding queue holds 1,934 Titan messages (not touched). The DLQ, the query-job queue and its DLQ are at 0.

ROLLBACK ACTIONS: none. The rollback target in pre-deploy-state.json is :20 at b8e1019.

RISKS:
- The -v2 indexes are empty until the first Voyage run.
- The 1,934 Titan messages must be purged before p15-10k-05.
- The live state-machine definition is UNVERIFIED (KMS).
- The applied plan is stale.
