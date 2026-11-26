# Phase 15 agent report 100: deploy-engineer, deploy 10 SUCCEEDED (prompt-only work order 72)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.
- **Orchestrator verification:**
  - reports/deployments/20261126T001556Z-103690d530f2/outputs.json sha256 5cad255a2b550e9d62c6b3458a6e50bacd382a16ed34f56e517c70e9cdfc6127;
  - deployment.json status SUCCEEDED;
  - smoke-test.json expectedSha 103690d…, failures 0;
  - outputs `neptune_load_only`: supported true, cluster_key scholarchain-course-graph, schema neptune-load-only-v1.

STATUS: COMPLETE
OWNER: deploy-engineer

## Deployment
- **Commit:** 103690d530f20fc7b8438d98fb35bdff1da14050 (HEAD 9d7613e adds only plan-approval-10). Plan 428e1a23…, approval docs/agent-runs/phase-15/plan-approval-10.md (cost bound USD 20).
- **Command:** `scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261126T000803Z-defaults --approval-record docs/agent-runs/phase-15/plan-approval-10.md`, exit 0.
  - Gate 6 passed (0 stateful deletions).
  - **Apply:** "Apply complete! Resources: 9 added, 8 changed, 9 destroyed." The pipeline_operator and service_rollback_states re-reads came back unchanged; only the 9 old :22 task definitions were destroyed.
- **Smoke:** `RESULT PASS deployed revision 103690d530f20fc7b8438d98fb35bdff1da14050 verified in course`.
  - 77/77 passed;
  - query qry-8ca2414d… returned 5 cited claims;
  - I1, I2, ERR and H4 passed.
- **Image:** services@sha256:f6e79ad971d8fa5344c1e0373a69f497f84c7892b741f27b4c031e898de4c511; scan CRITICAL 0, HIGH 10, MEDIUM 28, LOW 8.
- **Revisions:**
  - evidence-api, explain-api, jobs-api, query-api and query-worker at :23, each 1/1, rollout COMPLETED;
  - graph-api:23 at 0/0;
  - pipeline-embed-enqueue, pipeline-embed-work and pipeline-storage-loader at :23.
- **Health:**
  - 19/19 alarms OK, ALB targets healthy, 4 SQS queues empty;
  - Neptune cluster and instance available;
  - 0 running executions.
- **Evidence:** reports/deployments/20261126T001556Z-103690d530f2/ (deployment-report.md, outputs.json, deployment.json, smoke-test.json, deployed-images.json, pre-deploy-state.json, apply.log) and reports/releases/20261126T001556Z-103690d530f2.md (written by the agent; deploy.sh does not write release records).
- **Rollback:** none. The target is :22.

## Risks
- HIGH scan findings rose from 4 to 10 (0 critical).
- The live state machine definition was not read, because the read-only principal lacks the KMS access.
