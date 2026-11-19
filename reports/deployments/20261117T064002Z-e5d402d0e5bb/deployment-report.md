# Deployment report: 20261117T064002Z-e5d402d0e5bb (Phase 14 deploy 6, course)

Author: deploy-engineer. Result: **SUCCEEDED**. `scripts/deploy.sh` exited 0, and 39 of 39 smoke checks passed. The release is not accepted until the human architect reviews this report.

## Work order

Deploy repairs 17-18 (EMR log-encryption KMS grants and a conditioned EBS CreateGrant) after pipeline run p14-sample-03 failed at cluster start with "Missing Permission to KMS KEY".

Command run (exactly as approved):

```
scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261117T063358Z-defaults --approval-record docs/agent-runs/phase-14/plan-approval-6.md
```

## Preflight (checked by deploy-engineer before execution, then by the deploy.sh gates)

| Check | Observed | Approved | Match |
|---|---|---|---|
| Working tree | `git status --porcelain` empty | clean | yes |
| HEAD | 367ea858285dde5b24fc71873b6eeb07dcf2f036, which is e5d402d plus only `docs/agent-runs/phase-14/plan-approval-6.md` (`git diff --stat e5d402d HEAD`: 1 file, 7 insertions) | e5d402d plus the record | yes |
| Plan commit (metadata.json git_sha, tree_dirty false) | e5d402d0e5bb2c22c2e784c2c46ad8f9e42a61f9 | e5d402d0e5bb2c22c2e784c2c46ad8f9e42a61f9 | yes |
| plan.tfplan sha256 (sha256sum and plan.sha256) | 2c7419de575ca1a49997dcfb5059e787b9a2566159fdba238e16fb93108f578e | same | yes |
| Account | 577638354140 (metadata.json; read-only STS GetCallerIdentity; deploy.sh gate 5) | 577638354140 | yes |
| Region | us-east-1 | us-east-1 | yes |
| Environment | course | course | yes |
| Cost bound | USD 20 (approval record) | USD 20 | yes |
| Approved by | Daniel (approval record) | | |
| Plan counts | 0 add / 17 change / 0 destroy / 9 replace; no stateful deletions or replacements; Terraform 1.17.1, AWS provider 6.72.0 | same | yes |

deploy.sh gates 1-5 (clean tree, plan metadata, plan checksum, approval record and commit binding, account and Region) all passed.

## Execution

- Pre-deployment state (rollback target): previous image tag c180e3dee876331cc6e7444f23e3868a7b38f0a0, no running services (`pre-deploy-state.json`).
- Image push: `scholarchain-services:e5d402d...` was pushed to `577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services:e5d402d0e5bb2c22c2e784c2c46ad8f9e42a61f9`. Six layers already existed in ECR and three were pushed. Digest sha256:4458830f2ef0f44e0285672c908b3eb236fb6808e2a55d045e2476663d055e36.
- Apply: `Apply complete! Resources: 9 added, 4 changed, 9 destroyed.`
  - Modified: `aws_kms_key.data`, `aws_iam_role_policy.emr_service_inline`, `aws_iam_role_policy.pipeline_states`, `aws_sfn_state_machine.pipeline`.
  - Replaced (destroyed, then created): `aws_ecs_task_definition.service["evidence-api" | "explain-api" | "graph-api" | "jobs-api" | "query-api" | "query-worker"]` and `aws_ecs_task_definition.pipeline["embed-enqueue" | "embed-work" | "storage-loader"]`.
  - Against the approved plan: the plan lists 17 updates. The 13 role policies whose statements are identical (ecs_execution, emr_ec2, loader, neptune_bulk_load, pipeline_operator, release_deployer, service_rollback_states, and the six task roles) do not appear as modified in apply.log, so they resolved to no-ops. The same thing happened in deploy 5. All 9 replacements and all 4 substantive updates appear as planned. Nothing else was touched. No stateful resource was replaced or destroyed.
- Stabilization: no ECS services exist (services and ingress toggles are off), so the bounded `ecs wait services-stable` step had nothing to wait on.

## Deployed revisions and image digests

| Item | Value |
|---|---|
| ECR digest | sha256:4458830f2ef0f44e0285672c908b3eb236fb6808e2a55d045e2476663d055e36 |
| Manifest media type | application/vnd.oci.image.manifest.v1+json (artifact application/vnd.oci.image.config.v1+json, linux/amd64), 126891703 bytes, pushed 2026-11-17T06:40:06Z |
| Local image ID | sha256:4458830f2ef0f44e0285672c908b3eb236fb6808e2a55d045e2476663d055e36 (equals the ECR digest) |
| Task definitions | Revision 5 of scholarchain-course-{evidence-api, explain-api, graph-api, jobs-api, query-api, query-worker, pipeline-embed-enqueue, pipeline-embed-work, pipeline-storage-loader}, all on services:e5d402d... (smoke R3). Revisions 1-4 stay ACTIVE (read back with ListTaskDefinitions for the storage-loader and query-api families) |
| pipeline_task_definition_arns | embed-enqueue `arn:aws:ecs:us-east-1:577638354140:task-definition/scholarchain-course-pipeline-embed-enqueue:5`; embed-work `...:scholarchain-course-pipeline-embed-work:5`; storage-loader `...:scholarchain-course-pipeline-storage-loader:5` |
| outputs.json sha256 | fe56a0acec3dce128439529790aaa2a8772227c9c4ed1c1f38f6d76aaf6ca7ee |

## Smoke test (scripts/smoke-test.sh, run by deploy.sh)

`RESULT PASS deployed revision e5d402d0e5bb2c22c2e784c2c46ad8f9e42a61f9 verified in course`. smoke-test.json: 39 results, 0 failures.

- R1: image_tag passed. R2: the image is in ECR.
- R2:scan: scan of sha256:4458830f... (the tag's image manifest, linux/amd64) COMPLETE. CRITICAL 0; HIGH 4, MEDIUM 12, LOW 6. Polled once, waited 0 s.
- R3 (9 checks), S1 DynamoDB tables (8, ACTIVE, PITR on), S2 bucket public access blocks (8), S3 vector indexes (5, dimension 1024), S4 queues (4), S5 pipeline state machine ACTIVE, S6 service-rollback state machine ACTIVE.
- Skipped by design: H3 and the HTTP checks (no API service and no load balancer, because services and ingress are off). R4 has no running services.

## Read-only post-deploy verification (aws-mcp, ScholarChain-READONLY principal)

KMS key d1e38f78-5340-4ce6-8d89-8f409c292bf8, policy `default`. Sids: AccountAdministration, CloudWatchLogs, S3VectorsIndexing, StepFunctionsLogDelivery, EmrValidateLogEncryptionKeyBySourceArn, EmrValidateLogEncryptionKeyBySourceAccount, EmrPersistentAppUiLogsBySourceArn, EmrPersistentAppUiLogsBySourceAccount, AlertPublishers.

```json
{"Sid":"EmrValidateLogEncryptionKeyBySourceArn","Effect":"Allow","Principal":{"Service":"elasticmapreduce.amazonaws.com"},"Action":"kms:GenerateDataKeyWithoutPlaintext","Resource":"*","Condition":{"StringLikeIfExists":{"kms:EncryptionContext:aws:elasticmapreduce:clusterId":"j-*"},"StringEqualsIfExists":{"aws:SourceAccount":"577638354140"},"ArnLike":{"aws:SourceArn":"arn:aws:elasticmapreduce:us-east-1:577638354140:cluster/j-*"}}}
{"Sid":"EmrValidateLogEncryptionKeyBySourceAccount","Effect":"Allow","Principal":{"Service":"elasticmapreduce.amazonaws.com"},"Action":"kms:GenerateDataKeyWithoutPlaintext","Resource":"*","Condition":{"StringEquals":{"aws:SourceAccount":"577638354140"},"ArnLikeIfExists":{"aws:SourceArn":"arn:aws:elasticmapreduce:us-east-1:577638354140:cluster/j-*"},"StringLikeIfExists":{"kms:EncryptionContext:aws:elasticmapreduce:clusterId":"j-*"}}}
{"Sid":"EmrPersistentAppUiLogsBySourceArn","Effect":"Allow","Principal":{"Service":["persistentappui.elasticmapreduce.amazonaws.com","elasticmapreduce.amazonaws.com"]},"Action":["kms:GenerateDataKey","kms:Decrypt"],"Resource":"*","Condition":{"StringLikeIfExists":{"kms:EncryptionContext:aws:elasticmapreduce:clusterId":"j-*"},"StringEqualsIfExists":{"aws:SourceAccount":"577638354140","kms:ViaService":"s3.us-east-1.amazonaws.com"},"ArnLike":{"aws:SourceArn":"arn:aws:elasticmapreduce:us-east-1:577638354140:cluster/j-*"}}}
{"Sid":"EmrPersistentAppUiLogsBySourceAccount","Effect":"Allow","Principal":{"Service":["persistentappui.elasticmapreduce.amazonaws.com","elasticmapreduce.amazonaws.com"]},"Action":["kms:GenerateDataKey","kms:Decrypt"],"Resource":"*","Condition":{"StringEquals":{"aws:SourceAccount":"577638354140"},"ArnLikeIfExists":{"aws:SourceArn":"arn:aws:elasticmapreduce:us-east-1:577638354140:cluster/j-*"},"StringLikeIfExists":{"kms:EncryptionContext:aws:elasticmapreduce:clusterId":"j-*"},"StringEqualsIfExists":{"kms:ViaService":"s3.us-east-1.amazonaws.com"}}}
```

IAM `scholarchain-course-pipeline-states` / `pipeline`:

```json
{"Sid":"EmrLogEncryptionThroughEmr","Effect":"Allow","Action":["kms:GenerateDataKey","kms:Decrypt"],"Resource":"arn:aws:kms:us-east-1:577638354140:key/d1e38f78-5340-4ce6-8d89-8f409c292bf8","Condition":{"StringEquals":{"kms:ViaService":"elasticmapreduce.us-east-1.amazonaws.com"},"StringLikeIfExists":{"kms:EncryptionContext:aws:elasticmapreduce:clusterId":"j-*"}}}
```

IAM `scholarchain-course-emr-service` / `scholarchain`. Sids: PassInstanceRole, EbsEncryption, EbsEncryptionGrants. CreateGrant no longer appears in EbsEncryption.

```json
{"Sid":"EbsEncryption","Effect":"Allow","Action":["kms:ReEncrypt*","kms:GenerateDataKeyWithoutPlaintext","kms:Encrypt","kms:DescribeKey","kms:Decrypt"],"Resource":"arn:aws:kms:us-east-1:577638354140:key/d1e38f78-5340-4ce6-8d89-8f409c292bf8"}
{"Sid":"EbsEncryptionGrants","Effect":"Allow","Action":"kms:CreateGrant","Resource":"arn:aws:kms:us-east-1:577638354140:key/d1e38f78-5340-4ce6-8d89-8f409c292bf8","Condition":{"Bool":{"kms:GrantIsForAWSResource":"true"}}}
```

## Health and alarms

- CloudWatch DescribeAlarms with StateValue ALARM: 0 metric, 0 composite.
- ECS cluster scholarchain-course-cluster: no services.
- Pipeline and service-rollback state machines ACTIVE (S5, S6).

## Rollback

None. The deployment succeeded, so no rollback gate was triggered.

## Warnings

- docker: "Your credentials are stored unencrypted in '/home/daniel/.docker/config.json'". This is a host configuration warning and existed before this deployment.
- Image scan: 4 HIGH findings (CRITICAL 0), the same counts as deploy 5.
- The approved plan is now applied and stale. Any further change needs a new plan.
- Whether the KMS grants actually fix the EMR cluster start can only be shown by a new, separately approved bounded pipeline run. That run was not performed here.

## Evidence files (this directory)

| File | sha256 |
|---|---|
| apply.log | 195b9e2982687a5d62c592f4cbcad879fc3f0cb4167a58bb99fceb5830630e66 |
| deployed-images.json | f9152853c396f6d0acde7dc8444e3640991e77a6acfb2a00f32218a796b3212a |
| deployment.json (result SUCCEEDED, recordedAt 2026-11-17T06:40:53Z) | e8c91307e54663384f236e67713e96bfa6fe0f0129c7cc2219e98754b9ca2fb5 |
| outputs.json | fe56a0acec3dce128439529790aaa2a8772227c9c4ed1c1f38f6d76aaf6ca7ee |
| smoke-test.json | 03a2dcf19e7e5aab915cbaed5315ba3a40aaab0dc462218d7216e9448081c3f1 |
| pre-deploy-state.json, prior-outputs.err (empty) | |
