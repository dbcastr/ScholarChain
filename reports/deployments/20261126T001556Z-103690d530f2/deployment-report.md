# Deployment report: 20261126T001556Z-103690d530f2 (Phase 15 deploy 10, course)

Author: deploy-engineer. Work order 72 (prompt-only; not written into the repository).

**Result: SUCCEEDED.**
- deploy.sh exited 0, and deployment.json reads `SUCCEEDED`.
- Full smoke test of 103690d: 77/77 PASS, 0 FAIL.
- No rollback.

## Preflight (verified before execution)

| Item | Value | Check |
|---|---|---|
| Working tree | `git status --porcelain` empty | clean |
| HEAD | 9d7613eb58d16f8834dc5250932fba421af9b836 | the only commit after 103690d; its diff is `docs/agent-runs/phase-15/plan-approval-10.md` alone (7 insertions) |
| Approved commit | 103690d530f20fc7b8438d98fb35bdff1da14050 | equals the plan metadata git_sha and image_tag, and the approval record git_sha |
| Plan | infra/terraform/.terraform/plans/course/20261126T000803Z-defaults | backend s3, variant defaults, tree_dirty false, placeholder_email false, placeholder_ingress_cidrs false, Terraform 1.17.1, AWS provider 6.72.0, var file infra/terraform/environments/course.tfvars |
| Plan checksum | sha256 428e1a2355aa20c4399d80a79c5fd9a51ae6eeb3c544cf1ca56d6b9893a04214 | `sha256sum plan.tfplan` = plan.sha256 = metadata.json = approval record |
| Plan summary | add 0, change 10, destroy 0, replace 9; stateful_deletions_or_replacements [] ; high-cost creations and increases [] | matches the work order (9 task definitions replaced; 6 ECS services, aws_sfn_state_machine.pipeline and 3 inline IAM policies updated) |
| Account / Region / environment | 577638354140 / us-east-1 / course | approval record; deploy.sh gate 5 confirmed the caller account and allowed_account_ids |
| Approval record | docs/agent-runs/phase-15/plan-approval-10.md (approved_by Daniel, cost_bound_usd 20) | committed alone in 9d7613e; no stateful_deletions_approved field, and gate 6 passed without one |
| Inputs (presence only, values never printed) | AWS_PROFILE, TF_VAR_budget_notification_email, TF_VAR_ingress_allowed_cidrs, SCHOLARCHAIN_SMOKE_API_KEY set; SCHOLARCHAIN_API_BASE_URL unset (optional; the base URL came from the plan's api_base_url) | ok |
| Local image | scholarchain-services:103690d530f20fc7b8438d98fb35bdff1da14050, image ID sha256:f6e79ad971d8fa5344c1e0373a69f497f84c7892b741f27b4c031e898de4c511 | present |

## Execution

Command (the whole tool call):
`scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261126T000803Z-defaults --approval-record docs/agent-runs/phase-15/plan-approval-10.md`

- Gates 1 to 6 passed. Gate 6 found no stateful deletions or replacements.
- The image was pushed: tag 103690d530f20fc7b8438d98fb35bdff1da14050, digest sha256:f6e79ad971d8fa5344c1e0373a69f497f84c7892b741f27b4c031e898de4c511. It equals the local image ID.
- Apply: `Apply complete! Resources: 9 added, 8 changed, 9 destroyed.`
  - The 9 task definitions were replaced (`:22` to `:23`).
  - Modified: the 6 ECS services, aws_iam_role_policy.pipeline_states and aws_sfn_state_machine.pipeline.
  - aws_iam_role_policy.pipeline_operator and aws_iam_role_policy.service_rollback_states were planned as in-place updates because their policy documents were read during apply. The documents re-read as unchanged, so Terraform applied no change to them; apply.log has no Modifying line for either. That explains 8 changed against the plan's 10.
  - The only destroys were the 9 `:22` task definitions.
  - Nothing stateful was deleted or replaced.
- Stabilization: each service with a count above 0 waited for a desired count above 0, then `ecs wait services-stable` (bounded at 15 minutes per service). All stabilized.

## Deployed revisions and image digests

ECR image: 577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services@sha256:f6e79ad971d8fa5344c1e0373a69f497f84c7892b741f27b4c031e898de4c511

| Family | Revision | Status | Running |
|---|---|---|---|
| scholarchain-course-evidence-api | 23 | ACTIVE | 1/1, PRIMARY only, rollout COMPLETED, failedTasks 0, task digest = ECR digest |
| scholarchain-course-explain-api | 23 | ACTIVE | 1/1, same |
| scholarchain-course-jobs-api | 23 | ACTIVE | 1/1, same |
| scholarchain-course-query-api | 23 | ACTIVE | 1/1, same |
| scholarchain-course-query-worker | 23 | ACTIVE | 1/1, same |
| scholarchain-course-graph-api | 23 | ACTIVE | 0/0 (desired 0), PRIMARY `:23`, rollout COMPLETED |
| scholarchain-course-pipeline-embed-enqueue | 23 | ACTIVE | pipeline task (not a service) |
| scholarchain-course-pipeline-embed-work | 23 | ACTIVE | pipeline task |
| scholarchain-course-pipeline-storage-loader | 23 | ACTIVE | pipeline task |

Every task definition's image is `.../scholarchain/course/services:103690d530f20fc7b8438d98fb35bdff1da14050`. deployed-images.json has `errors: []`.

## New output `neptune_load_only` (outputs.json, sensitive false)

- supported: true
- cluster_key: scholarchain-course-graph
- log_group: /scholarchain/course/ecs/pipeline-storage-loader
- Also: mode neptune-load-only, schema neptune-load-only-v1, cluster_generation 1, lock_artifact neptune-graph/scholarchain-course-graph, log_stream_prefix pipeline/storage-loader/, start_retry_wait_seconds 180, state_timeout_seconds 4800.

## Smoke test (scripts/smoke-test.sh, run by deploy.sh)

`RESULT PASS deployed revision 103690d530f20fc7b8438d98fb35bdff1da14050 verified in course`. 77 results, 77 passed, 0 failures, checked at 2026-11-26T00:21:15Z.
- R1 to R4: image tag, ECR presence, image scan (COMPLETE, CRITICAL 0, HIGH 10, MEDIUM 28, LOW 8), all 9 task definitions on the SHA, running revisions `:23`.
- S1 to S6: 8 DynamoDB tables ACTIVE with PITR, bucket public access blocks, vector indexes, 4 queues, and both state machines ACTIVE.
- H1 to H4, Q1, Q2, E1, X1, I1, I2, ERR: all PASS.
  - Query qry-8ca2414d-96ab-4e8e-9825-c7aba23c912c: abstained false, 5 claims, all citing evidence.
  - Answer hash sha256:0328b347fe8bace5e7d262786bb6190c8d7b519090bad72367c01320bcbedef2.
  - Bundle bundle-49fe74afb330537dcbf042b6f9da104c95d958a47d9cad4ad75c465dd8997cca.
  - Evidence ev-a81ba1d64f72b862f3ca6de3ce821dd7c28ca08038d1792bb3a7d779f9352a33.

## Health and alarms (read-only aws-mcp inspection after the deploy)

- CloudWatch: 19 metric alarms with the prefix scholarchain-course, all OK.
- SQS: embedding, embedding-dlq, query-job and query-job-dlq all 0 visible / 0 in flight / 0 delayed.
- Neptune: cluster scholarchain-course-graph and instance scholarchain-course-graph-0 both available.
- Step Functions: 0 RUNNING executions on scholarchain-course-pipeline and on scholarchain-course-service-rollback.
- The pipeline state machine's live definition was not read (in deploy 9 the read-only principal was denied kms access to it). The smoke test reports it ACTIVE.

## Rollback

None. Verification passed. The rollback target in pre-deploy-state.json is `:22` (image f94571963fbe0bae69dd8ff4ae8420715252b871) for all 6 services. Those revisions were deregistered from Terraform state but stay registered in ECS (skip_destroy, as in deploy 9; not re-verified in this run). Rollback of this release, once accepted, belongs to incident-responder.

## Evidence files (sha256)

| File | sha256 |
|---|---|
| outputs.json | 5cad255a2b550e9d62c6b3458a6e50bacd382a16ed34f56e517c70e9cdfc6127 |
| deployed-images.json | a6e2aad0935da2c1f24c2658af1f23254312aeed87f5f65c0e596707dbc87d09 |
| deployment.json | 459459c1e5e6f679852cfb67cc3a7e6605f31c8bd4d1323eebe38f2832aed5d3 |
| smoke-test.json | e3635f90559cd650acde1257caea16cd8d0964562a1e023c377fa6e34365bfec |
| pre-deploy-state.json | 09404106558077f5eb215d4b332a5bcc9d434dc539253615e24833dd11341324 |
| apply.log | 06aff10c334281e4dcd023de49f79e37881912c2297c4d7caa636fb83605e21a |
| prior-outputs.err | empty |
