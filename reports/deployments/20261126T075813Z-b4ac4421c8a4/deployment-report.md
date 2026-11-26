# Deployment report: 20261126T075813Z-b4ac4421c8a4 (Phase 15 deploy 13, services rebind to the p15-10k-07 runs, course)

Author: deploy-engineer. Work order 93 (prompt-only; not written into the repository).

**Result: SUCCEEDED.**
- deploy.sh exited 0, and deployment.json reads `SUCCEEDED`.
- Full smoke test of b4ac442 on the 10K data: 77/77 PASS, 0 FAIL.
- Q1 answered with abstained false and 5 claims, all 5 citing evidence.
- The 6 services now run `:26` with image b4ac442, bound to the p15-10k-07 graph and ER runs.
- No rollback.

## Preflight (verified before execution)

| Item | Value | Check |
|---|---|---|
| Working tree | `git status --porcelain` empty | clean |
| HEAD | ebfff5d46b080d846a9dd03e4923bea46c6d448c | Its diff from b4ac442 is `docs/agent-runs/phase-15/plan-approval-13.md` alone. deploy.sh gate 4 printed: "HEAD ebfff5d... = approved commit b4ac4421... plus only the approval record" |
| Approved commit | b4ac4421c8a47572fe4b6b7b6281b5072f6e52e8 | equals the plan metadata git_sha and image_tag, and the approval record git_sha |
| Plan | infra/terraform/.terraform/plans/course/20261126T075225Z-defaults | backend s3, variant defaults, tree_dirty false, placeholder_email false, placeholder_ingress_cidrs false, Terraform 1.17.1, AWS provider 6.72.0, var file infra/terraform/environments/course.tfvars, created 2026-11-26T07:52:44Z |
| Plan checksum | sha256 2fd39e49cb34476489d948a5345ae52aec36be10c682f43887a29d594c63fec3 | `sha256sum plan.tfplan` = metadata.json = approval record = work order |
| Plan summary | add 0, change 10, destroy 0, replace 9 (`Plan: 9 to add, 10 to change, 9 to destroy.`)<br>- stateful_deletions_or_replacements []<br>- stateful_actions []<br>- high-cost creations and increases []<br>- instance_class_changes []<br>- iam_changes: pipeline_operator, pipeline_states and service_rollback_states (update) | Matches the work order:<br>- 9 task definitions replaced.<br>- Updated: 6 ECS services, aws_sfn_state_machine.pipeline, and the 3 inline IAM policies (data documents read during apply) |
| Account / Region / environment | 577638354140 / us-east-1 / course | approval record. aws-mcp GetCallerIdentity returned 577638354140, and deploy.sh gate 5 confirmed the deployment caller |
| Approval record | docs/agent-runs/phase-15/plan-approval-13.md (approved_by Daniel, cost_bound_usd 20) | Committed alone in ebfff5d. No stateful_deletions_approved field; gate 6: "the plan deletes or replaces no stateful resource" |
| Inputs (presence only, values never printed) | AWS_PROFILE, AWS_REGION, TF_VAR_budget_notification_email, TF_VAR_ingress_allowed_cidrs and SCHOLARCHAIN_SMOKE_API_KEY are set. SCHOLARCHAIN_API_BASE_URL is unset; it is optional, and the base URL came from the plan's api_base_url. SC_TF_TIMEOUT is unset (default) | ok. deploy.sh: 1 CIDR block, equal to the plan's (values not printed) |
| Local image | scholarchain-services:b4ac4421c8a47572fe4b6b7b6281b5072f6e52e8, image ID sha256:a9d266bc482fd000ccc0694776e2025cb993a9819c97d7da8ab703d8d2a52d51, created 2026-11-26T01:49:46-06:00 | present |
| Live state (read-only aws-mcp) | 0 RUNNING executions on scholarchain-course-pipeline and scholarchain-course-service-rollback | ok |

## Execution

Command (the whole tool call):
`scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261126T075225Z-defaults --approval-record docs/agent-runs/phase-15/plan-approval-13.md`

- Gates 1 to 6 passed.
- Pre-deploy state recorded: all 6 services on `:25`, previous image tag 7a29e243067c3bcaf2b01af8a97f14fd0f2e3464.
- Image pushed: tag b4ac4421c8a47572fe4b6b7b6281b5072f6e52e8, digest sha256:a9d266bc482fd000ccc0694776e2025cb993a9819c97d7da8ab703d8d2a52d51. It equals the local image ID.
- Apply: `Apply complete! Resources: 9 added, 7 changed, 9 destroyed.`
  - The 9 task definitions were replaced (`:25` to `:26`).
  - Modified: the 6 ECS services and aws_sfn_state_machine.pipeline.
  - **The 3 IAM role policies were no-ops**, as in deploy 11. apply.log has only `data.aws_iam_policy_document.{pipeline_states,service_rollback_states,pipeline_operator}: Reading...` and `Read complete after 0s` lines. There is no `aws_iam_role_policy.*` modification line, so the re-read documents were unchanged and Terraform applied nothing to them (10 = 7 + 3).
  - The only destroys were the 9 `:25` task definitions. Nothing stateful was deleted or replaced.
- Stabilization: every service with a count above 0 reached a steady state within deploy.sh's bounded wait, and graph-api stayed at desired 0.
- deployed-images.json was recorded with `errors: []`.
- Evidence: apply.log and outputs.json contain no IPv4 CIDR literal (grep count 0).

## Deployed revisions and image digests

ECR image: 577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services@sha256:a9d266bc482fd000ccc0694776e2025cb993a9819c97d7da8ab703d8d2a52d51

| Family | Revision | Status | Running (read-only ECS after the deploy) |
|---|---|---|---|
| scholarchain-course-evidence-api | 26 | ACTIVE | 1/1, PRIMARY only, rollout COMPLETED, failedTasks 0, task digest = ECR digest |
| scholarchain-course-explain-api | 26 | ACTIVE | 1/1, same |
| scholarchain-course-jobs-api | 26 | ACTIVE | 1/1, same |
| scholarchain-course-query-api | 26 | ACTIVE | 1/1, same |
| scholarchain-course-query-worker | 26 | ACTIVE | 1/1, same |
| scholarchain-course-graph-api | 26 | ACTIVE | 0/0 (desired 0), PRIMARY `:26`, rollout COMPLETED |
| scholarchain-course-pipeline-embed-enqueue | 26 | ACTIVE | pipeline task (not a service) |
| scholarchain-course-pipeline-embed-work | 26 | ACTIVE | pipeline task |
| scholarchain-course-pipeline-storage-loader | 26 | ACTIVE | pipeline task |

Every task definition's image is `.../scholarchain/course/services:b4ac4421c8a47572fe4b6b7b6281b5072f6e52e8`.

**Run binding.** Read-only ecs DescribeTaskDefinition on the latest revision of each family shows that all 6 service task definitions (`:26`) carry these values, and outputs.json runtime_environment has the same two values:
- SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID = run-ae9b974a679e96a4e4afe09036355e6c83d30df9c1bc19969ce1e15769559576
- SCHOLARCHAIN_SERVICES_ER_RUN_ID = run-5ca9b969db36930b85310ead4aa0a545ed789e46e3357370bda83b2e36e59b6d

The 3 pipeline task definitions carry the all-zero placeholder `run-000...000` for both variables. The work order expected the new values only on the service task definitions, and the pipeline sets its run per execution. This is reported as observed, not judged.

## Smoke test (scripts/smoke-test.sh, run by deploy.sh)

`RESULT PASS deployed revision b4ac4421c8a47572fe4b6b7b6281b5072f6e52e8 verified in course`. 77 results, 77 passed, failures 0, checked at 2026-11-26T08:03:36Z.
- R1 to R4:
  - image tag and ECR presence
  - image scan COMPLETE of sha256:a9d266bc...2d51: CRITICAL 0, HIGH 40, MEDIUM 63, LOW 8
  - all 9 task definitions on the SHA
  - running revisions `:26`, and graph-api desired 0
- S1 to S6: 8 DynamoDB tables ACTIVE with PITR, bucket public access blocks, 10 vector indexes (dimension 1024), queues, and both state machines ACTIVE.
- H1 to H4: 401 unauthenticated, 404 unknown job, all ALB targets healthy, and every API served.
- **Q1** (10K data, services bound to p15-10k-07): query qry-59aca681-8964-4a5a-97a3-5beea7442cff, HTTP 200, status COMPLETED, **abstained false, 5 claims**, no abstentions.
- **Q2**: 5 claims, 5 citing evidence, and no cited ID missing from evidenceIds.
- Answer hash sha256:45fbe7ba2c21ef720944ef0c5aade362289d498245bbe41e66d2ede0a5f84d27, which differs from deploy 12's 1K answer.
- Bundle bundle-4c53942e00def8e631840cbb72f035c60913705e824f97658bf33ff779001d92.
- E1: evidence ev-73eb6d76a246169b86ab87533382977e322e63534cafb2a0811cb30657434116 returned 200 with provenance.
- X1: executed plan graphLimit 5, vectorLimit 5, maxPathDepth 6, window 2015-2026, within configured bounds 100/50/6. Config sha256 b5803b330fd18eaa153043d7d89180d26958a50ad8f92518068deec893d63ddd.
- I1: idempotent replay with the same queryId and answer hash. I2: 409 IDEMPOTENCY_CONFLICT. ERR: 400 INVALID_REQUEST.

## Outputs (outputs.json)

- **sha256 22a4ef3e9666a17eb0ff8474dcddd124d6fb9d1bb2f0f725a1869ca00ce2c0ab** (needed for experiment D's approval).
- image_tag b4ac4421c8a47572fe4b6b7b6281b5072f6e52e8.
- ecs_services: evidence-api 1, explain-api 1, graph-api 0, jobs-api 1, query-api 1, query-worker 1.
- runtime_environment: SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID run-ae9b974a...9576, SCHOLARCHAIN_SERVICES_ER_RUN_ID run-5ca9b969...6b6d. Synthesis and verification us.anthropic.claude-haiku-4-5-20251001-v1:0; embedding voyage / voyage-4-lite.
- neptune_load_only is unchanged from deploy 12: cluster_key scholarchain-course-graph-g2, lock_artifact neptune-graph/scholarchain-course-graph-g2, cluster_generation 2, supported true.

## Health, alarms and Neptune (read-only aws-mcp inspection after the deploy)

- ECS: the 6 services are as in the table above, each with a single PRIMARY deployment, rollout COMPLETED and failedTasks 0.
- CloudWatch: 19 metric alarms with the prefix scholarchain-course, all OK. No composite alarms.
- Neptune: the only cluster is scholarchain-course-graph-g2, available, DeletionProtection true, member scholarchain-course-graph-g2-0. That instance is db.r8g.large, available, with PendingModifiedValues {}.
- Step Functions: 0 RUNNING executions on scholarchain-course-pipeline and on scholarchain-course-service-rollback.
- Queue depths were not read. The guard refused sqs GetQueueUrl as URL-returning, a documented over-block, and no variant was tried. The smoke test's S4 checks of the queues passed.

## Rollback

None. Verification passed. The rollback target in pre-deploy-state.json is `:25` (image 7a29e243067c3bcaf2b01af8a97f14fd0f2e3464) for all 6 services. Rollback of this release, once accepted, belongs to incident-responder.

## Evidence files (sha256)

| File | sha256 |
|---|---|
| outputs.json | 22a4ef3e9666a17eb0ff8474dcddd124d6fb9d1bb2f0f725a1869ca00ce2c0ab |
| deployed-images.json | 5ba50b8f59d5c365a0eb5901b9ff6f0ff340b95ee24648671bd2b83217e89a19 |
| deployment.json | ed3863819c9b86c74e1a55ac90a4ad90391ba308c4b3900a3971ceddf6431be7 |
| smoke-test.json | 99a31c0e0b104f066134cbe7137cab3948d5ea9e02c7c68a994bbf66d43b3581 |
| pre-deploy-state.json | dd24b66c2a5b995f378c28f168e10949c984a1e123cba501bbdddfc43df351eb |
| apply.log | 238f0b50f000498392396cbf8cd1307c7b1194b5f788fcb5a8e5f18c6f0fd76d |
| prior-outputs.err | empty (e3b0c442...b855) |
