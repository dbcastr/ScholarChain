# Phase 15 agent report 91: deploy-engineer, deploy 9 (SUCCEEDED, 10K rerun fix)

Archived by the orchestrator on 2026-11-25, condensed from the agent's final report.
- **Evidence** (uncommitted when archived): reports/deployments/20261125T173200Z-f94571963fbe/, holding:
  - apply.log, deployed-images.json, deployment.json, outputs.json, pre-deploy-state.json, prior-outputs.err (empty), smoke-test.json and deployment-report.md;
  - the release record reports/releases/20261125T173200Z-f94571963fbe.md.
- **Orchestrator verification (read-only):**
  - deployment.json: result SUCCEEDED, gitSha f945719…, planSha256 5ef85b95…, imageDigest sha256:8297972a…;
  - smoke-test.json: `"passed": true` × 78 (77 checks plus the overall result) and `"passed": false` × 0;
  - apply.log: "Apply complete! Resources: 10 added, 11 changed, 10 destroyed."; the destroys are 9 task definitions plus the old config object;
  - **outputs.json sha256 0e3df394f53dd911b401f7fa0cf1235682e59e22740292bb65c05c69ac652a4a**.
- **Harness flag:** while the agent was running, the harness flagged one of its actions as "blocked by classifier". The agent's report names only fail-closed guard refusals of read-only commands (greps, a `sha256sum *` combination, an aws-mcp script using `type`, sqs GetQueueUrl), all reissued in allowed forms. The apply matches the plan, and nothing outside the plan changed.

STATUS: COMPLETE
OWNER: deploy-engineer

## Deploy
- **`scripts/deploy.sh`:** exit 0, `RESULT PASS deployed f945719… (HEAD 84b794c…)`. The 3 IAM policies were no-ops (14 − 3 = 11 changed). The `:21` task definitions stay ACTIVE (skip_destroy) as the rollback target.
- **Image:**
  - sha256:8297972a9d50e821563df1c0d1848e809599936618335c6165a6a11ae52e9324, equal to the local ID, ECR and all running tasks;
  - scan: CRITICAL 0, HIGH 4, MEDIUM 14, LOW 8.
- **Rollout:**
  - all 9 families on `:22`, voyage/voyage-4-lite;
  - **the Voyage secret is in exactly query-api, query-worker and embed-work** (names only);
  - 5 services 1/1, COMPLETED, failedTasks 0; graph-api 0/0.
- **Health:**
  - 19 alarms OK;
  - the embedding, query-job and both DLQ queues are empty (0/0/0);
  - Neptune is available;
  - 0 running executions.
- **Smoke:** 77/77. Q2 has 5 of 5 claims citing evidence.

## Not verified live (KMS key d1e38f78… denies the read-only principal; not worked around)
- **State machine definition:** apply.log shows "Modifications complete", and S5 shows it ACTIVE. Intended values from source:
  - NeptuneLoad `--max-wait-seconds` 3600;
  - bound 4500;
  - TimeoutSeconds 4800;
  - execution TimeoutSeconds 45000.
- **Config body:** the key is config/course/b5803b33…/scholarchain-config.yaml, 28057 bytes, equal to the committed file (sha256 and size), which has `maxRecords: 1500000`.
