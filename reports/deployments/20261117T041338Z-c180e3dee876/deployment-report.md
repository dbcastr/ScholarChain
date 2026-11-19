# Deployment report: 20261117T041338Z-c180e3dee876 (Phase 14 deploy 5, course)

Author: deploy-engineer. Result: **SUCCEEDED**. `scripts/deploy.sh` exited 0 and all 39 smoke checks passed. No rollback was performed. Accepting the release is a human decision.

## Work order

Deploy repairs 14-16 (EMR Spark-only applications with MapReduce forced onto YARN, EMR managed-policy tags, Step Functions log-delivery KMS grants) after pipeline run p14-sample-02 failed at CreateCluster with "Specified application: Hadoop is invalid." on emr-spark-8.1.0.

Command, run exactly once with no wrapper:

```
scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261117T040726Z-defaults --approval-record docs/agent-runs/phase-14/plan-approval-5.md
```

## Preflight (verified by deploy-engineer before execution, then again by the script's gates 1-5)

| Item | Value | Matches approval |
|---|---|---|
| Working tree | `git status --porcelain` empty | yes |
| HEAD | 0085114e8ef8508f2758b7d2ca563de2c8668422 (c180e3d plus only `docs/agent-runs/phase-14/plan-approval-5.md`, 7 insertions) | yes |
| Approved commit (plan git_sha, image tag) | c180e3dee876331cc6e7444f23e3868a7b38f0a0 | yes |
| Plan checksum | sha256(plan.tfplan) = e78adb8ac530e02c0ce826a101977ca6c3a2b00f076f054decac0e8f077a5e7b (also in metadata.json and plan.sha256) | yes |
| Plan metadata | backend s3, variant defaults, tree_dirty false, placeholder_email false, Terraform 1.17.1, AWS provider 6.72.0, var file infra/terraform/environments/course.tfvars | yes |
| Plan counts | 9 to add / 19 to change / 9 to destroy (9 replace); stateful deletions or replacements: none; high-cost creations: none | yes |
| Account | 577638354140 (script gate 5: caller account equals the approved account and is in allowed_account_ids) | yes |
| Region / environment | us-east-1 / course | yes |
| Cost bound | USD 20; approved_by Daniel | yes |

## Execution

- Pre-deployment state: cluster scholarchain-course-cluster, previous image tag 1f535c00de43461b521edcb82ca83f0c6ce787f2, no running services (`services: {}`), so there was no service rollback target.
- Image push: scholarchain-services:c180e3d... pushed to 577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services:c180e3dee876331cc6e7444f23e3868a7b38f0a0. Digest sha256:369e9f0856d4ad8171b52e5494be2bc142c5a8a29e67c7bc12769018ee1ca415, which equals the local image ID. Manifest media type `application/vnd.oci.image.manifest.v1+json`, artifact media type `application/vnd.oci.image.config.v1+json`, 126891701 bytes, pushed 2026-11-17T04:13:45Z.
- Terraform apply of the approved plan file: `Apply complete! Resources: 9 added, 7 changed, 9 destroyed.`
  - Modified (7): aws_vpc.main, aws_kms_key.data, aws_s3_object.emr_stage, aws_iam_role_policy.service_rollback_states, aws_iam_role_policy.emr_ec2, aws_iam_role_policy.pipeline_states, aws_sfn_state_machine.pipeline.
  - Replaced (9): every aws_ecs_task_definition (6 services and 3 pipeline tasks), now at revision 4.
  - Not modified: the other 12 role policies (ecs_execution, emr_service_inline, loader, neptune_bulk_load, pipeline_operator, release_deployer, task[*]). The plan listed them as updates only because their policy documents were deferred until apply. At apply time the documents resolved to the live values, so Terraform made no change. The prior deploy showed the same pattern.
- Stabilization: no ECS service has desired count > 0 (services and ingress off), so there was nothing to wait for. The bounded 900 s per-service wait applied to an empty set.
- After the apply, this plan is applied and stale. A further change needs a new plan.

## Deployed revisions and image digests (deployed-images.json, errors [])

| Task definition | Revision | Image |
|---|---|---|
| scholarchain-course-evidence-api | 4 | services:c180e3dee876331cc6e7444f23e3868a7b38f0a0 |
| scholarchain-course-explain-api | 4 | same |
| scholarchain-course-graph-api | 4 | same |
| scholarchain-course-jobs-api | 4 | same |
| scholarchain-course-query-api | 4 | same |
| scholarchain-course-query-worker | 4 | same |
| scholarchain-course-pipeline-embed-enqueue | 4 | same |
| scholarchain-course-pipeline-embed-work | 4 | same |
| scholarchain-course-pipeline-storage-loader | 4 | same |

Revision 3 stays ACTIVE (read back for pipeline-storage-loader:3 and query-api:3). No services are running, so there are no running-task digests.

`pipeline_task_definition_arns` (outputs.json):

- embed-enqueue: arn:aws:ecs:us-east-1:577638354140:task-definition/scholarchain-course-pipeline-embed-enqueue:4
- embed-work: arn:aws:ecs:us-east-1:577638354140:task-definition/scholarchain-course-pipeline-embed-work:4
- storage-loader: arn:aws:ecs:us-east-1:577638354140:task-definition/scholarchain-course-pipeline-storage-loader:4

## Smoke test (smoke-test.json, schema smoke-test-v3, failures 0)

39 checks, 39 PASS: R1, R2, R2:scan, R3 x9, S1 x8, S2 x8, S3 x5, S4 x4, S5, S6. H3 and the HTTP checks were skipped because services and ingress are off.

R2:scan: `PASS R2:scan scan of sha256:369e9f0856d4ad8171b52e5494be2bc142c5a8a29e67c7bc12769018ee1ca415 (the tag's image manifest) COMPLETE: CRITICAL findings 0; counts {"HIGH":4,"MEDIUM":12,"LOW":6}`. The image is linux/amd64 and was resolved from the manifest. The scan took 13 polls (120 s waited, 300 s maximum).

## Read-only read-backs (aws-mcp, read-only principal)

- iam GetRolePolicy scholarchain-course-pipeline-states / pipeline:
  - `StateMachineEncryption`: Allow kms:GenerateDataKey, kms:Decrypt on key/d1e38f78-5340-4ce6-8d89-8f409c292bf8, condition StringEquals `kms:EncryptionContext:aws:states:stateMachineArn` = arn:aws:states:us-east-1:577638354140:stateMachine:scholarchain-course-pipeline.
  - `StateMachineLogDeliveryEncryption`: Allow kms:GenerateDataKey on the same key, condition StringLike `kms:EncryptionContext:SourceArn` = arn:aws:logs:us-east-1:577638354140:*.
- iam GetRolePolicy scholarchain-course-service-rollback-states / service-rollback:
  - `StateMachineEncryption`: as above, with stateMachineArn = ...:stateMachine:scholarchain-course-service-rollback.
  - `StateMachineLogDeliveryEncryption`: identical to the pipeline role's statement.
- iam GetRolePolicy scholarchain-course-emr-ec2 / job-data:
  - `ReadHadoopYarnVerificationMarkers`: Allow s3:GetObject on arn:aws:s3:::scholarchain-course-reports-577638354140/reports/pipeline/hadoop-runs/run-*.json.
- kms GetKeyPolicy of the data key d1e38f78-5340-4ce6-8d89-8f409c292bf8:
  - `StepFunctionsLogDelivery`: Allow principal service delivery.logs.amazonaws.com kms:Decrypt on Resource "*", condition StringLike `kms:EncryptionContext:SourceArn` = arn:aws:logs:us-east-1:577638354140:*.
- ec2 DescribeVpcs scholarchain-course-vpc (vpc-0adb4d1ecef1b3511): tag `for-use-with-amazon-emr-managed-policies` = `true` is present, along with the standard project tags.
- stepfunctions DescribeStateMachine scholarchain-course-pipeline: **not readable**. KmsAccessDeniedException: the read-only principal lacks kms:Decrypt on the data key that encrypts the definition. As a result, the live definition was not inspected for Applications [Spark], `mapreduce.framework.name=yarn` or the `:4` task-definition references. The evidence for those changes is the apply log (aws_sfn_state_machine.pipeline modifications complete) and the approved plan. Smoke check S5 confirms the state machine is ACTIVE.
- cloudwatch DescribeAlarms StateValue=ALARM: none.

## Rollback

None. Verification passed. The service rollback target was empty because no services were running.

## Warnings

- During ECR login, docker printed: "WARNING! Your credentials are stored unencrypted in '/home/daniel/.docker/config.json'." The ECR login token (12 h) is stored unencrypted in the human's Docker config. A credential helper is a human or infra decision. deploy-engineer did not read the file.
- R2:scan reports 4 HIGH and 12 MEDIUM findings (0 CRITICAL), unchanged from the previous image.
- The evidence directory is untracked until the human commits it. A bounded pipeline run needs this evidence committed (including outputs.json, sha256 6748dfdd...) and its own approval record.

## Evidence (sha256)

| File | sha256 |
|---|---|
| apply.log | 415b3354635f018d557150c4356001bbf8543d2bd87b78ef9d3c42dcf2e6c4c1 |
| deployed-images.json | 59ad8dfaec3e3a6107d40edafa414bf08c96d3adb9d0dd68d5462e6eb9433d99 |
| deployment.json | 13eeda9d3b6050b0d94bdf18eb69133a3231d6a846dada1842015de35ca56acb |
| outputs.json | 6748dfddc78742dafdb39faedc2b5daae600dbabdaf4e51fb802cd37102a02ed |
| pre-deploy-state.json | 5f9fb9b3bb0a42fddbe83d5a5d68228f17664c200f22936cd2f6da915403d559 |
| prior-outputs.err | e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855 (empty) |
| smoke-test.json | a9a0332dd866eed2c69105002a4041b5f191145918a34f7e7f3ad2db63ec733a |
