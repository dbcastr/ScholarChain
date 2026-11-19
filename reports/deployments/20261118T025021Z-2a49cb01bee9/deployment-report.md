# Deployment report: 20261118T025021Z-2a49cb01bee9 (Phase 14 deploy 9, course)

Author: deploy-engineer. Result: **SUCCEEDED**. `scripts/deploy.sh` exited 0, and 39 of 39 smoke checks passed. The release is not accepted until the human architect reviews this report.

## Work order

Deploy repair 25: ER/Spark stage JVM runtime selection, class-version preflight, failure codes, and Spark launch fixes in the EMR stage script. This follows pipeline run p14-sample-06, where Hadoop succeeded and entity resolution failed. Services stay off (deploy 1 configuration).

Command run (exactly as approved):

```
scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261118T024304Z-defaults --approval-record docs/agent-runs/phase-14/plan-approval-9.md
```

## Preflight (checked by deploy-engineer before execution, then by the deploy.sh gates)

| Check | Observed | Approved | Match |
|---|---|---|---|
| Working tree | `git status --porcelain` empty | clean | yes |
| HEAD | 5e2dfe0499b2c3218064725c3b537f8b83f36bac. 2a49cb0 is an ancestor, and `git diff --name-only 2a49cb0 HEAD` lists only `docs/agent-runs/phase-14/plan-approval-9.md` | 2a49cb0 plus the record | yes |
| Plan commit (metadata.json git_sha, image_tag; tree_dirty false) | 2a49cb01bee9897d4ba77af52f4b85b00423bbe5 | 2a49cb01bee9897d4ba77af52f4b85b00423bbe5 | yes |
| plan.tfplan sha256 (sha256sum, plan.sha256, metadata.json) | d6908f7753ba4457158faa39818d37e95f3debb846701d92d0fbe221dd551a31 | same | yes |
| Account | 577638354140 (metadata.json, approval record, deploy.sh gate 5 caller identity and plan allowed_account_ids) | 577638354140 | yes |
| Region | us-east-1 | us-east-1 | yes |
| Environment | course (variant defaults, S3 backend, placeholder_email false) | course | yes |
| Cost bound | USD 20 (approval record). summary.json: no high-cost creations, no stateful deletions or replacements; toggles services, ingress, Neptune and EMR stay off | USD 20 | yes |
| Approved by | Daniel (approval record) | | |
| Plan counts | 0 add / 4 change / 0 destroy / 9 replace (`Plan: 9 to add, 4 to change, 9 to destroy`). Terraform 1.17.1, AWS provider 6.72.0 | expected set in the work order | yes, resource by resource |
| Stage script | infra/emr/steps/scholarchain-stage.sh: 80277 bytes, md5 1b6e38a9db41f954e9e27474de388db7 (= planned source_hash) | 80277 bytes | yes |
| Local image | scholarchain-services:2a49cb01bee9897d4ba77af52f4b85b00423bbe5 present, ID sha256:b15d43d289fab1cb37b8e2d9c2c09d91f9b5ed3a94c5c00df2869529c8edfc02, created 2026-11-17T20:39:21-06:00 | | |
| Inputs (names only) | AWS_PROFILE set; TF_VAR_budget_notification_email set; SCHOLARCHAIN_SMOKE_API_KEY unset (not required: enable_services and enable_ingress are false) | | |

deploy.sh gates 1-5 all passed. Gate 4 printed: `HEAD 5e2dfe0499b2c3218064725c3b537f8b83f36bac = approved commit 2a49cb01bee9897d4ba77af52f4b85b00423bbe5 plus only the approval record docs/agent-runs/phase-14/plan-approval-9.md` and `approved by Daniel; cost bound USD 20`.

## Execution

- Pre-deployment state (rollback target), from `pre-deploy-state.json`: previous image tag 310bf6624737c42fc2a0fb201c38d8588ab91aee, no running services. Task definition revision 7 of all nine families stays ACTIVE on services:310bf66... (read back after the apply).
- Image push: layers were pushed to `577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services:2a49cb01bee9897d4ba77af52f4b85b00423bbe5`, digest sha256:b15d43d289fab1cb37b8e2d9c2c09d91f9b5ed3a94c5c00df2869529c8edfc02. The digest equals the local image ID.
- Apply: `Apply complete! Resources: 9 added, 2 changed, 9 destroyed.`
  - Replaced (destroyed, then created): `aws_ecs_task_definition.service["evidence-api" | "explain-api" | "graph-api" | "jobs-api" | "query-api" | "query-worker"]` and `aws_ecs_task_definition.pipeline["embed-enqueue" | "embed-work" | "storage-loader"]`, now at revision 8.
  - Modified: `aws_s3_object.emr_stage` (after creating the task definitions), then `aws_sfn_state_machine.pipeline`.
  - `aws_iam_role_policy.pipeline_operator` and `aws_iam_role_policy.pipeline_states`: the planned updates resolved to no-ops. Terraform read their deferred `aws_iam_policy_document` data sources during the apply (ids 3543509699 and 4016530428) and made no change; apply.log has no line for either resource. Statement-level verification is below.
- Stabilization: `ecs_services` is `{}`, so there was no service to wait for. A read-only check confirmed that the cluster `scholarchain-course-cluster` has 0 services and 0 tasks.
- Revisions recorded in `deployed-images.json` with an empty `errors` list.
- Smoke test: `scripts/smoke-test.sh` (called by deploy.sh) printed `RESULT PASS deployed revision 2a49cb01bee9897d4ba77af52f4b85b00423bbe5 verified in course`. 39 checks, 0 failures.
- deploy.sh result: `PASS deployed 2a49cb01bee9897d4ba77af52f4b85b00423bbe5 (HEAD 5e2dfe0499b2c3218064725c3b537f8b83f36bac) to course (577638354140/us-east-1)`. deployment.json result `SUCCEEDED`.

## Post-deployment verification (read-only aws-mcp inspection)

| Item | Observed | Expected | Match |
|---|---|---|---|
| emr_stage object `s3://scholarchain-course-artifacts-577638354140/emr/steps/scholarchain-stage.sh` | ContentLength 80277, VersionId v9_9_6FqAaPZmUDw1ntKmuABYoK_SLUW, LastModified 2026-11-18T02:50:37Z, SSE aws:kms. Before the apply: 55507 bytes, VersionId tnns5TyQozYdSIOtZuK5UxO4ctwCssCt. The ETag bdc8002b5fc2f6a7d491338c401aa14e is not the MD5 because the object is SSE-KMS | 80277 bytes (local file) | yes |
| Task definitions | Revision 8 of all nine families ACTIVE, container image services:2a49cb01bee9897d4ba77af52f4b85b00423bbe5 (deployed-images.json and DescribeTaskDefinition). Revision 7 ACTIVE on services:310bf66... | :8 on 2a49cb0 | yes |
| Pipeline state machine references the :8 pipeline task definitions | **Indirect evidence only.** In `infra/terraform/workflow.tf` (lines 434 and 694) the definition takes `TaskDefinition` from `aws_ecs_task_definition.pipeline[...].arn`. The approved plan shows the definition changing from the three `...-pipeline-<task>:7` ARNs to `(known after apply)`. The apply created all nine task definitions before `aws_sfn_state_machine.pipeline: Modifying...` and finished it without error. CloudTrail UpdateStateMachine at 2026-11-18T02:50:38Z by user/ScholarChain, new revisionId 669b2ef2-f353-4917-9c41-1a688db62da7 (was e6d518ba-9e21-46ca-9e24-cc9a992ff9c4). Smoke S5 ACTIVE. The definition text itself could not be read: DescribeStateMachine is refused with KmsAccessDeniedException for the read-only principal (no kms:Decrypt), and CloudTrail records the definition as HIDDEN_DUE_TO_SECURITY_REASONS | :8 | consistent; not directly observed |
| IAM inline policy `scholarchain-course-pipeline-operator` / `pipeline` | Before and after the apply: 7 statements. jq -S -c canonical sha256 891228e9f15e537dc69b4c05bf8731624f4ac1f4b0966af91614ebfb2d96e857 both times. Full documents equal (`jq` equality true) | statement-level equality (no-op) | yes |
| IAM inline policy `scholarchain-course-pipeline-states` / `pipeline` | Before and after the apply: 19 statements. Canonical sha256 05eb319f819c8f054c0b5fe19f13e1e81c02b9edd0e7b82b38036c2619da87fc both times | statement-level equality (no-op) | yes |
| Alarms | 6 `scholarchain-course-*` metric alarms, all OK (dynamodb-read-throttles, dynamodb-write-throttles, embedding-dlq-not-empty, pipeline-failed, query-job-backlog-age, query-job-dlq-not-empty). Account-wide DescribeAlarms StateValue=ALARM returns 0 | 0 in ALARM | yes |
| SNS alerts subscription | Topic scholarchain-course-alerts: 1 email subscription with a real subscription ARN (id 54aaba01-9861-4748-9109-714c33461a41), not PendingConfirmation. Endpoint not recorded | confirmed | yes |
| Running services | none | none (services off) | yes |

## Smoke-test summary (`smoke-test.json`, schema smoke-test-v3, failures 0)

R1 image_tag; R2 image in ECR; R2:scan COMPLETE (CRITICAL 0, HIGH 4, MEDIUM 12, LOW 6) of sha256:b15d43d2... (linux/amd64 OCI manifest); R3 for the six service and three pipeline task definitions; S1 eight DynamoDB tables ACTIVE with PITR; S2 eight buckets block public access; S3 five vector indexes (dimension 1024); S4 four queues reachable; S5 pipeline state machine ACTIVE; S6 service-rollback state machine ACTIVE. R4, H3 and the HTTP checks were skipped by design, because no service runs and ingress is off.

## Evidence files (`reports/deployments/20261118T025021Z-2a49cb01bee9/`)

| File | sha256 |
|---|---|
| apply.log | 08aee86e361c66fe8be2125c486fcc7ff4a91bd2403611f439017a43cc75d09d |
| deployed-images.json | 518a0526ee95e7816105d4bff963ecc267c751b460d1b000ec0b9dcd41033fad |
| deployment.json | 5703424f2bb429d7e83c0d20d0068cbfb415234c9cc5511cf0254f9c333f65e8 |
| outputs.json | cf8d6979104a372cbe2d95e691b12583ffa24af6e394045a3102af422359b1e2 |
| pre-deploy-state.json | a4691a27407200e8164a67556f2beaf9ed93f98567c31de2a95ddbfbc92c5dbf |
| smoke-test.json | ee10c2c6d2df4274bc21ccf65d083608c9d3b8215769853b539586bb171d0bb0 |
| prior-outputs.err | e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855 (empty) |

## Rollback

None. Verification passed, so the rollback gate was not triggered. If a rollback is needed later, the target is image tag 310bf6624737c42fc2a0fb201c38d8588ab91aee with task definitions :7, and rolling back an accepted release belongs to incident-responder.

## Notes and risks

- The approved plan is now applied and stale. Any further change needs a fresh `scripts/plan.sh` and a new approval.
- The :8 reference in the state machine is inferred, not observed (see above). If direct proof is wanted, a principal allowed kms:Decrypt on key d1e38f78-... must read the definition, or the next pipeline run's ECS RunTask events will show which revision runs.
- The evidence directory and this report are untracked until the human commits them. A bounded pipeline run needs that commit (including outputs.json) and its own approval record.
- The services image has 4 HIGH findings and no CRITICAL findings (the same severity counts as the previous image 310bf66; individual findings were not compared).
