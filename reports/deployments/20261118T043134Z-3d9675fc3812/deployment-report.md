# Deployment report: 20261118T043134Z-3d9675fc3812 (Phase 14 deploy 10, course)

Author: deploy-engineer. Result: **SUCCEEDED**. `scripts/deploy.sh` exited 0, and 39 of 39 smoke checks passed. The release is not accepted until the human architect reviews this report.

## Work order

Deploy repair 26, the storage directory-marker fix: storage loaders ignore S3 directory markers in run-directory listings. Pipeline run p14-sample-07 needed this after NameIndexLoad refused S3 directory markers. The change touches only `modules/storage/**` (5 main files, 3 test files), so the deploy is an image-only change carried by new task definitions. Services stay off (deploy 1 configuration).

Command run (exactly as approved):

```
scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261118T042227Z-defaults --approval-record docs/agent-runs/phase-14/plan-approval-10.md
```

## Preflight (checked by deploy-engineer before execution, then by the deploy.sh gates)

| Check | Observed | Approved | Match |
|---|---|---|---|
| Working tree | `git status --porcelain` empty | clean | yes |
| HEAD | e4a69429dd7fe594c20533b72b1f051f230bb1cb. 3d9675f is an ancestor, and `git diff --stat 3d9675f HEAD` lists only `docs/agent-runs/phase-14/plan-approval-10.md` | 3d9675f plus the record | yes |
| Plan commit (metadata.json git_sha, image_tag; tree_dirty false) | 3d9675fc3812a48d7be17ced7dad9b0003ba7bb9 | 3d9675fc3812a48d7be17ced7dad9b0003ba7bb9 | yes |
| plan.tfplan sha256 (sha256sum, plan.sha256, metadata.json) | 0f1faf98dc1ec8eb8ed17cb53890fdeb608ae943e08134b7f6d33b04f0e040fb | same | yes |
| Account | 577638354140 (metadata.json, approval record, deploy.sh gate 5). The read-only inspection principal is in the same account | 577638354140 | yes |
| Region | us-east-1 | us-east-1 | yes |
| Environment | course (variant defaults, S3 backend, placeholder_email false) | course | yes |
| Cost bound | USD 20 (approval record). summary.json: no high-cost creations, no stateful actions; course.tfvars keeps enable_services, enable_ingress, enable_neptune and enable_emr false | USD 20 | yes |
| Approved by | Daniel (approval record) | | |
| Plan counts | 0 add / 3 change / 0 destroy / 9 replace (`Plan: 9 to add, 3 to change, 9 to destroy`). Terraform 1.17.1, AWS provider 6.72.0 | 9 replacements plus 3 in place | yes, resource by resource |
| Planned resources | 9 `aws_ecs_task_definition` replacements (image services:2a49cb0... to services:3d9675f..., 9 of each in plan.txt). In place: `aws_sfn_state_machine.pipeline`, `aws_iam_role_policy.pipeline_operator`, `aws_iam_role_policy.pipeline_states`. `aws_s3_object.emr_stage` does not appear in plan.txt (0 matches) | as in the work order | yes |
| Stage script | infra/emr/steps/scholarchain-stage.sh: 80277 bytes, md5 1b6e38a9db41f954e9e27474de388db7. Last changed in 2a49cb0 | unchanged | yes |
| Local image | scholarchain-services:3d9675fc3812a48d7be17ced7dad9b0003ba7bb9 present, ID sha256:b042fa0ea7835a56724ef477e1d6c999bbfdb7343b4bbcf1904debe3eb6a8e2a, created 2026-11-17T22:19:58-06:00 (built by ./scripts/package.sh, target/package/20261118T041940Z-3d9675fc3812, per the work order; the package directory was not re-checked) | | |
| Inputs (names only) | AWS_PROFILE set; TF_VAR_budget_notification_email set; SCHOLARCHAIN_SMOKE_API_KEY unset (not required: services and ingress are off) | | |

deploy.sh gates 1-5 all passed. Gate 4 printed `HEAD e4a69429dd7fe594c20533b72b1f051f230bb1cb = approved commit 3d9675fc3812a48d7be17ced7dad9b0003ba7bb9 plus only the approval record docs/agent-runs/phase-14/plan-approval-10.md` and `approved by Daniel; cost bound USD 20`.

## Pre-apply snapshot (read-only aws-mcp, before deploy.sh)

- IAM `scholarchain-course-pipeline-operator` / `pipeline`: 7 statements, `jq -S -c` canonical sha256 891228e9f15e537dc69b4c05bf8731624f4ac1f4b0966af91614ebfb2d96e857.
- IAM `scholarchain-course-pipeline-states` / `pipeline`: 19 statements, canonical sha256 05eb319f819c8f054c0b5fe19f13e1e81c02b9edd0e7b82b38036c2619da87fc.
- emr_stage object: ContentLength 80277, VersionId v9_9_6FqAaPZmUDw1ntKmuABYoK_SLUW, LastModified 2026-11-18T02:50:37Z.
- Alarms: 6 scholarchain-course alarms, all OK. pipeline-failed returned to OK at 2026-11-18T03:46:10.808Z. Account-wide alarms in ALARM: 0.
- SNS: 1 email subscription on scholarchain-course-alerts, confirmed.
- ECS cluster scholarchain-course-cluster: 0 services, 0 tasks.

## Execution

- Pre-deployment state (rollback target), from `pre-deploy-state.json`: previous image tag 2a49cb01bee9897d4ba77af52f4b85b00423bbe5, no running services.
- Image push to `577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services:3d9675fc3812a48d7be17ced7dad9b0003ba7bb9`, digest sha256:b042fa0ea7835a56724ef477e1d6c999bbfdb7343b4bbcf1904debe3eb6a8e2a (pushed 2026-11-18T04:31:42Z). The digest equals the local image ID. The repository is IMMUTABLE. docker printed its usual warning about unencrypted credentials in the local docker config; no value was shown.
- Apply: `Apply complete! Resources: 9 added, 1 changed, 9 destroyed.`
  - Replaced (destroyed, then created), now at revision 9: `aws_ecs_task_definition.service["evidence-api" | "explain-api" | "graph-api" | "jobs-api" | "query-api" | "query-worker"]` and `aws_ecs_task_definition.pipeline["embed-enqueue" | "embed-work" | "storage-loader"]`.
  - Modified: `aws_sfn_state_machine.pipeline`.
  - `aws_iam_role_policy.pipeline_operator` and `aws_iam_role_policy.pipeline_states`: the planned updates resolved to no-ops, as in the last two deploys. Terraform read the deferred `data.aws_iam_policy_document` sources (ids 4016530428 and 3543509699) and made no change. apply.log has no Modifying line for either resource.
  - `aws_s3_object.emr_stage`: not touched.
- Stabilization: `ecs_services` is `{}`, so there was no service to wait for. A read-only check after the deploy confirmed 0 services and 0 tasks in the cluster.
- Revisions were recorded in `deployed-images.json`, and its `errors` list is empty.
- Smoke test: `scripts/smoke-test.sh` (called by deploy.sh) printed `RESULT PASS deployed revision 3d9675fc3812a48d7be17ced7dad9b0003ba7bb9 verified in course`. 39 checks, all `passed: true`, failures 0.
- deploy.sh result: `PASS deployed 3d9675fc3812a48d7be17ced7dad9b0003ba7bb9 (HEAD e4a69429dd7fe594c20533b72b1f051f230bb1cb) to course (577638354140/us-east-1)`. deployment.json result `SUCCEEDED`, recordedAt 2026-11-18T04:33:03Z.

## Post-deployment verification (read-only aws-mcp inspection)

| Item | Observed | Expected | Match |
|---|---|---|---|
| emr_stage object `s3://scholarchain-course-artifacts-577638354140/emr/steps/scholarchain-stage.sh` | ContentLength 80277, VersionId v9_9_6FqAaPZmUDw1ntKmuABYoK_SLUW, LastModified 2026-11-18T02:50:37Z, ETag bdc8002b5fc2f6a7d491338c401aa14e (SSE-KMS, so not the MD5), all identical to the pre-apply snapshot | unchanged, 80277 bytes | yes |
| Task definitions | Revision 9 of all nine families is ACTIVE on services:3d9675fc3812a48d7be17ced7dad9b0003ba7bb9 (deployed-images.json, smoke R3). Revisions 8 and 7 stay ACTIVE (ListTaskDefinitions). Revision 8 sits on services:2a49cb0... (checked directly for pipeline-storage-loader:8) | :9 on 3d9675f | yes |
| ECR image | Tag 3d9675f... resolves to digest sha256:b042fa0e..., `application/vnd.oci.image.manifest.v1+json`, artifact `application/vnd.oci.image.config.v1+json`, linux/amd64. Scan COMPLETE: CRITICAL 0, HIGH 4, MEDIUM 12, LOW 6 | equals the local image ID | yes |
| Pipeline state machine references the :9 pipeline task definitions | **Indirect evidence only.** `pipeline_task_definition_arns` in outputs.json names `...-pipeline-{embed-enqueue,embed-work,storage-loader}:9`. The apply created all nine task definitions before `aws_sfn_state_machine.pipeline: Modifying...` and finished it without error. CloudTrail UpdateStateMachine at 2026-11-18T04:31:49Z by ScholarChain, new revisionId e07f9a64-7d9f-4b97-b483-ee11fcefb934 (was 669b2ef2-f353-4917-9c41-1a688db62da7). Smoke S5 ACTIVE. The definition text was not read, because it is KMS-encrypted beyond the read-only principal, as in deploy 9 | :9 | consistent; not directly observed |
| IAM inline policy `scholarchain-course-pipeline-operator` / `pipeline` | After the apply: 7 statements, canonical sha256 891228e9f15e537dc69b4c05bf8731624f4ac1f4b0966af91614ebfb2d96e857. Full document equal to the pre-apply snapshot (`jq` equality true) | statement-level equality | yes |
| IAM inline policy `scholarchain-course-pipeline-states` / `pipeline` | After the apply: 19 statements, canonical sha256 05eb319f819c8f054c0b5fe19f13e1e81c02b9edd0e7b82b38036c2619da87fc. Full document equal to the pre-apply snapshot | statement-level equality | yes |
| Alarms | 6 `scholarchain-course-*` metric alarms, all OK: dynamodb-read-throttles, dynamodb-write-throttles, embedding-dlq-not-empty, **pipeline-failed (OK since 2026-11-18T03:46:10.808Z, after p14-sample-07)**, query-job-backlog-age, query-job-dlq-not-empty. Account-wide DescribeAlarms StateValue=ALARM returns 0 metric and 0 composite alarms | 0 in ALARM | yes |
| SNS alerts subscription | Topic scholarchain-course-alerts: 1 email subscription (id 54aaba01-9861-4748-9109-714c33461a41), not PendingConfirmation. Endpoint not recorded | confirmed | yes |
| Running services | none | none (services off) | yes |

## Smoke-test summary (`smoke-test.json`, schema smoke-test-v3, failures 0)

R1 image_tag; R2 image in ECR; R2:scan COMPLETE (CRITICAL 0, HIGH 4, MEDIUM 12, LOW 6) of sha256:b042fa0e... (linux/amd64 OCI manifest); R3 for the six service and three pipeline task definitions; S1 eight DynamoDB tables ACTIVE with PITR; S2 eight buckets block public access; S3 five vector indexes (dimension 1024); S4 four queues reachable; S5 pipeline state machine ACTIVE; S6 service-rollback state machine ACTIVE. R4, H3 and the HTTP checks were skipped by design, because no service runs and ingress is off.

## Evidence files (`reports/deployments/20261118T043134Z-3d9675fc3812/`)

| File | sha256 |
|---|---|
| apply.log | 67d4eff7be6aba43f5ffbf5b0b4b2fdecefe0c1bddbeed42b126ecc3504e135c |
| deployed-images.json | f6ce822a753ad74c48beba8cd30ff3be6419c194e67c9e3c58f639f1b1b646b6 |
| deployment.json | aca396a5d02b5e0bb40ffe9a986a4c7ffa49490d7a8b44094faefcb1692b6414 |
| outputs.json | a074e8637549f679b0ddf09917abaa5fee7c17608547dd3dcbb198c3e9cb34dc |
| pre-deploy-state.json | efa8f1e262514161b0429a506315de46775077d5942b56cd1e955088bba557e9 |
| smoke-test.json | 857d269e2e0b644535cd4816ac68b8922afbe43702ce644bd61f7d04ec65091f |
| prior-outputs.err | e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855 (empty) |

## Rollback

None. Verification passed, so the rollback gate was not triggered. If a rollback is needed later, the target is image tag 2a49cb01bee9897d4ba77af52f4b85b00423bbe5 with task definitions :8, which stay ACTIVE. Rolling back an accepted release belongs to incident-responder.

## Notes and risks

- The approved plan is now applied and stale. Any further change needs a fresh `scripts/plan.sh` and a new approval.
- The :9 reference inside the state machine definition is inferred, not observed (see above). The next pipeline run's ECS RunTask events will show which revision the storage loader runs.
- The evidence directory and this report are untracked until the human commits them. A bounded pipeline run (for example p14-sample-08) needs that commit, including outputs.json (sha256 a074e863...), and its own approval record.
- The services image has 4 HIGH findings and no CRITICAL findings, the same severity counts as 2a49cb0. Individual findings were not compared.
