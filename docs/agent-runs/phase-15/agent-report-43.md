# Phase 15 agent report 43: deploy-engineer, deploy 1 (APPLY_FAILED, partial apply)

Archived by the orchestrator on 2026-11-23, condensed from the agent's final report. Evidence: reports/deployments/20261123T224734Z-cf94167280aa/ (deployment-report.md, apply.log, deployment.json, pre-deploy-state.json) and reports/releases/20261123T224734Z-cf94167280aa.md.

Orchestrator verification (read-only):
- deployment.json: result APPLY_FAILED, headSha 75ef1bb, planSha256 12c2b330…, account 577638354140, us-east-1.
- apply.log line 200: the CloudWatch dashboard error.
- Root cause located, not yet fixed: infra/terraform/observability.tf:221. The C1' "Autoscaled services" widget wraps its rows in `flatten()`, which flattens fully. 2 services × 2 rows × 7 elements become 28 strings, matching the 28 "Should be array" entries at widgets/11/metrics/0..27.

Pre-deploy gates the orchestrator checked: approval commit 75ef1bb changes only plan-approval-1.md; clean tree; plan metadata as in agent-report-42; reviews 07a, 07b, 08 and 12 APPROVE; the check.sh 12/12 tracked-diff hash fd5e5f68… (150,334 bytes) equals `git diff --diff-filter=M 5c4c1dd cf94167`. The added-file hash was not recomputed: the guard refused the command, and it was not retried. Local image built 22:44Z.

STATUS: FAILED
OWNER: deploy-engineer

## Preflight
- C = cf94167280aaa8f37ab36d7d9dbed49b0c072846. HEAD = 75ef1bbb32cdfeae0a7367e1bb5e8ab2503bfb4a. Tree clean.
- Checksum 12c2b330…c561, the same in the file, plan.sha256, metadata and the approval record.
- STS returned 577638354140. 0 RUNNING Step Functions executions before the apply.

## Execution
- `scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261123T223954Z-defaults --approval-record docs/agent-runs/phase-15/plan-approval-1.md`: **exit 30**.
  - Gates 1-5 passed.
  - The image was pushed: digest sha256:01b09aed28caac32d82ac37a241e6e235fb185809711f59fa8cd9a0a7a6f2922.
- The terraform apply failed at `aws_cloudwatch_dashboard.main` (observability.tf:233): `PutDashboard InvalidParameterInput`, 56 validation errors at `/widgets/11/properties/metrics/0..27`, "Should be array".
- Applied 46 of 49 actions:
  - all 21 creates (the Neptune instance took 11m23s);
  - all 10 replacements: task definitions :13 -> :14; pipeline_config moved to key d6b42464…, with the old key removed and its version kept;
  - 15 of 18 updates: 6 services; the loader, pipeline_operator and 3 task IAM policies; emr_stage; pipeline_env; the state machine; config_guards.
- **Not applied:**
  - aws_cloudwatch_dashboard.main failed; the live dashboard is the earlier 9-widget version;
  - aws_iam_role_policy.pipeline_states and service_rollback_states were never started (live: 19 and 11 statements).
- State was written at 22:59:46Z and the lock released. The approved plan is now partly applied and stale.

## Verification
- `scripts/smoke-test.sh --env course --expect-sha cf94167… --ecs-only ...`: PASS 16/16.
- The full smoke test did not run, because deploy.sh writes outputs.json only after a successful apply.
- Services on :14 with digest 01b09aed…: evidence-api, explain-api, jobs-api and query-api 1/1, steady; query-worker 1/1; graph-api 0/0 by design.
- Pipeline task definitions :14: storage-loader and embed-enqueue 8192 MiB, embed-work 2048 MiB.
- Neptune cluster scholarchain-course-graph and instance scholarchain-course-graph-0 (db.t4g.medium, not public): available, encrypted, IAM auth on.
- 19 alarms OK, with no datapoints yet.
- ECR scan: CRITICAL 0, HIGH 4, MEDIUM 12, LOW 6.

## Rollback
- None. deploy.sh rolls back automatically only on VERIFICATION_FAILED.
- The rollback target is :13 (eff5f23), in pre-deploy-state.json. A rollback now needs human approval and incident-responder. It would not undo the Neptune, IAM, alarm, state-machine or config changes.

## Risks
- No end-to-end smoke test has run.
- State differs from the configuration for 3 resources.
- Neptune is accruing cost.
- A pipeline run with the old pipeline_states policy may fail on permissions (UNVERIFIED).
- Do not run /run-pipeline and do not accept the release in this state.

MANUAL ACTION: the human chooses between (a) fixing forward through infra-engineer, then a new commit, plan, approval and redeploy, and (b) a rollback through incident-responder.
BLOCKED-ON OWNER: infra-engineer, then the human architect.
