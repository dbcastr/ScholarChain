# Deployment report: Phase 14 deploy 4 (Step Functions KMS grant fix, course), 20261117T004237Z-1f535c00de43

Author: deploy-engineer. Result: **SUCCEEDED (deploy.sh exit 0, deployment.json `result: SUCCEEDED`).** The image for commit 1f535c0 was pushed as a single linux/amd64 OCI image manifest. The approved plan applied (`9 added, 3 changed, 9 destroyed`), and all 39 smoke checks passed, including `R2:scan` (scan COMPLETE, 0 CRITICAL). The new `StateMachineEncryption` conditions are live on both execution roles (read back below). No rollback was needed. Services and ingress stay off, so nothing had to stabilize and the HTTP and H3 checks were skipped by design.

## Command

```
scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261117T003414Z-defaults --approval-record docs/agent-runs/phase-14/plan-approval-4.md
```

The script exited 0. Final line: `==> [deploy] RESULT PASS deployed 1f535c00de43461b521edcb82ca83f0c6ce787f2 (HEAD 9171a9cf23b1856a49be6f5914601999d8c4e883) to course (577638354140/us-east-1); evidence reports/deployments/20261117T004237Z-1f535c00de43`. The run started at 00:42:37Z, and deployment.json was written at 2026-11-17T00:44:09Z.

## Preflight (checked by deploy-engineer before the run; deploy.sh gates 1 to 5 then passed)

| Item | Value | Matches approval |
|---|---|---|
| Working tree | `git status --porcelain` was empty before the run | yes |
| HEAD | 9171a9cf23b1856a49be6f5914601999d8c4e883. `git diff --stat 1f535c0..HEAD` shows only `docs/agent-runs/phase-14/plan-approval-4.md` (7 insertions) | yes (gate 4: "HEAD 9171a9c = approved commit 1f535c0 plus only the approval record") |
| Approved commit | 1f535c00de43461b521edcb82ca83f0c6ce787f2, equal to the plan metadata git_sha and image_tag | yes |
| Plan checksum | sha256(plan.tfplan) = 4993d7141c57d71dfa1fa3bd2bb882c686798492d938f7d2540524cd997b2616, equal to the metadata and the record | yes |
| Plan | Backend s3, variant defaults, tree_dirty false, placeholder_email false. 0 add / 4 change / 0 destroy / 9 replace. No stateful actions, no high-cost creations. IAM: 3 role-policy updates. Terraform 1.17.1, AWS provider 6.72.0 | yes |
| Account | 577638354140 (gate 5 passed; aws-mcp STS GetCallerIdentity returned 577638354140, principal ScholarChain-READONLY) | yes |
| Region / environment | us-east-1 / course | yes |
| Cost bound | USD 20, approved_by Daniel | recorded |
| Local image | `scholarchain-services:1f535c00...`, ID sha256:42b686292062d9df7e00d3a274a09d60e2677853e657a42b4547d67070072f52 | present; equals pushed digest |

## What happened

1. Pre-deployment state: cluster `scholarchain-course-cluster`, previousImageTag `21b601a6fb0b7ff0562f7b47f7e6ff8a02a86e42`, `services: {}` (no running-service rollback target).
2. Image push to `577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services:1f535c00de43461b521edcb82ca83f0c6ce787f2`: digest `sha256:42b686292062d9df7e00d3a274a09d60e2677853e657a42b4547d67070072f52` (manifest size 2003), pushed 2026-11-17T00:42:44Z.
3. `terraform apply` of the approved plan file: `Apply complete! Resources: 9 added, 3 changed, 9 destroyed.` The 9 task definitions were replaced as revision 3 (skip_destroy keeps revisions 1 and 2 ACTIVE, verified below). Changed: `aws_iam_role_policy.service_rollback_states`, `aws_iam_role_policy.pipeline_states`, `aws_sfn_state_machine.pipeline`.
4. The plan listed 4 in-place updates; the apply changed 3. `aws_iam_role_policy.pipeline_operator` showed a recomputed document in the plan (its data source is read at apply time). The data source resolved unchanged and Terraform made no update. Live read-back: 1800 characters, 7 statements (RunPipeline, ObserveExecutions, UploadRunInputs, ReadRunOutputs, ListRunBuckets, ObserveClusters, UseDataKeyThroughS3AndStates), the same length as after deploy 3. This is a smaller change than approved, not a larger one.
5. Stabilization wait: no services with desired count > 0, so nothing to wait for.
6. deployed-images.json written with `errors: []`.
7. smoke-test.sh: 39 checks, 39 PASS, 0 failures. H3 and the HTTP checks were skipped by design.
8. Rollback gate: not entered.

## Image

| Field | Value |
|---|---|
| Tag | 1f535c00de43461b521edcb82ca83f0c6ce787f2 |
| Digest | sha256:42b686292062d9df7e00d3a274a09d60e2677853e657a42b4547d67070072f52 |
| Manifest media type | `application/vnd.oci.image.manifest.v1+json` (single image manifest, not an index) |
| Artifact (config) media type | `application/vnd.oci.image.config.v1+json` |
| Platform | linux/amd64 |
| Size | 126891700 bytes |

Sources: ECR DescribeImages (aws-mcp, read-only) and smoke-test.json `imageScan`.

## Smoke test R2:scan (smoke-test.json `imageScan`)

| Field | Value |
|---|---|
| scannedDigest | sha256:42b686292062d9df7e00d3a274a09d60e2677853e657a42b4547d67070072f52 (resolvedFrom `manifest`) |
| status | COMPLETE ("The scan was completed successfully."), scanCompletedAt 2026-11-16T18:42:55-06:00 |
| severityCounts | HIGH 4, MEDIUM 12, LOW 6 |
| critical | 0 |
| polls / waitedSeconds | 1 / 0 (maxWaitSeconds 300) |
| passed | true |

## Task definition revisions (deployed-images.json and ECS ListTaskDefinitions)

| Family (scholarchain-course-) | New revision | Image | ACTIVE revisions after the apply |
|---|---|---|---|
| evidence-api | 3 | services:1f535c00... | 1, 2, 3 |
| explain-api | 3 | services:1f535c00... | 1, 2, 3 |
| graph-api | 3 | services:1f535c00... | 1, 2, 3 |
| jobs-api | 3 | services:1f535c00... | 1, 2, 3 |
| query-api | 3 | services:1f535c00... | 1, 2, 3 |
| query-worker | 3 | services:1f535c00... | 1, 2, 3 |
| pipeline-embed-enqueue | 3 | services:1f535c00... | 1, 2, 3 |
| pipeline-embed-work | 3 | services:1f535c00... | 1, 2, 3 |
| pipeline-storage-loader | 3 | services:1f535c00... | 1, 2, 3 |

Smoke R3 passed for all 9 families. outputs.json `pipeline_task_definition_arns`: embed-enqueue `...:task-definition/scholarchain-course-pipeline-embed-enqueue:3`, embed-work `...:task-definition/scholarchain-course-pipeline-embed-work:3`, storage-loader `...:task-definition/scholarchain-course-pipeline-storage-loader:3`.

## IAM policy read-back (aws-mcp iam ListRolePolicies + GetRolePolicy, read-only)

Role `scholarchain-course-pipeline-states`, inline policy `pipeline` (5133 characters, 17 statements):

```json
{"Sid":"StateMachineEncryption","Effect":"Allow","Action":["kms:GenerateDataKey","kms:Decrypt"],
 "Resource":"arn:aws:kms:us-east-1:577638354140:key/d1e38f78-5340-4ce6-8d89-8f409c292bf8",
 "Condition":{"StringEquals":{"kms:EncryptionContext:aws:states:stateMachineArn":"arn:aws:states:us-east-1:577638354140:stateMachine:scholarchain-course-pipeline"}}}
```

Role `scholarchain-course-service-rollback-states`, inline policy `service-rollback` (1283 characters, 4 statements):

```json
{"Sid":"StateMachineEncryption","Effect":"Allow","Action":["kms:GenerateDataKey","kms:Decrypt"],
 "Resource":"arn:aws:kms:us-east-1:577638354140:key/d1e38f78-5340-4ce6-8d89-8f409c292bf8",
 "Condition":{"StringEquals":{"kms:EncryptionContext:aws:states:stateMachineArn":"arn:aws:states:us-east-1:577638354140:stateMachine:scholarchain-course-service-rollback"}}}
```

Neither statement carries a `kms:ViaService` condition any more. Each is scoped to its own state machine ARN.

## Pipeline state machines

- `scholarchain-course-pipeline`: ACTIVE (smoke S5 PASS), revisionId `98b412ba-c8b8-46a2-9bc2-588329892330` (was `2988c251-...` after deploy 3), role `scholarchain-course-pipeline-states`, CUSTOMER_MANAGED_KMS_KEY key/d1e38f78-..., data key reuse 300 s.
- `scholarchain-course-service-rollback`: ACTIVE (smoke S6 PASS), role `scholarchain-course-service-rollback-states`, same key.
- The live definition's task-definition references (`:3`) were not read. DescribeStateMachine was called with `includedData=METADATA_ONLY` because the read-only principal lacks kms:Decrypt. The change to `:3` is inferred from the plan and outputs.json.

## Health and alarms

- ECS services in the cluster: none (services off).
- CloudWatch alarms in ALARM state: none (0 metric, 0 composite).
- Smoke S1 to S6 PASS: 8 DynamoDB tables ACTIVE with PITR, 8 buckets with all four public-access-block settings, 5 vector indexes (dimension 1024), 4 queues reachable, both state machines ACTIVE.

## Warnings

- `docker login` printed: "Your credentials are stored unencrypted in '/home/daniel/.docker/config.json'". Workstation setup (credential helper), not a deployment defect.
- Plan versus apply count: 4 changes planned, 3 applied (pipeline_operator was a no-op; see step 4).
- The image still has 4 HIGH findings; the smoke policy fails only on CRITICAL.
- The fix is deployed but not yet exercised: no StartExecution has been attempted since the apply. Whether p14-sample-01's KmsAccessDeniedException is resolved is confirmed only by the next approved pipeline run.
- The approved plan is now applied and stale.

## Rollback

None. Verification passed; the rollback gate was not entered.

## Evidence (sha256)

| File | sha256 |
|---|---|
| apply.log | 84cb1d1b054d3e74ae24086efdff2763958fa0f500bf862e24d54e68248406ec |
| deployed-images.json | 9115237b2d4048f19274f029cbaf79d09032e012a230644a39a9ef50d444e490 |
| deployment.json | 2e6c72a21b0378cb9e31c283b770bc74e7671d463a8097a4256b49501dfe02ab |
| outputs.json | 0360a26b5a9a5cbd2bea55f58db87871ee6ae1f52b4032393f7f327fadfec94d |
| pre-deploy-state.json | 33ee007473ec095b8605dfb8765d7c9737ebda2dae8ed4ae3266edf652e7f288 |
| prior-outputs.err | e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855 (empty) |
| smoke-test.json | f649e6cd1e59c819c6e83ce2a38161886a5027e9fb6df56c39667dc9e4a822f4 |
