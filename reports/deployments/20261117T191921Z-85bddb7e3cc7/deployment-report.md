# Deployment report: 20261117T191921Z-85bddb7e3cc7 (Phase 14 deploy 7, course)

Author: deploy-engineer. Result: **SUCCEEDED**. `scripts/deploy.sh` exited 0, and 39 of 39 smoke checks passed. The release is not accepted until the human architect reviews this report.

## Work order

Deploy repairs 19-21 (EMR security-group egress, removal of the unused EMR ingress rules) after pipeline run p14-sample-04 failed on EMR security-group egress.

Command run (exactly as approved):

```
scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261117T191034Z-defaults --approval-record docs/agent-runs/phase-14/plan-approval-7.md
```

## Preflight (checked by deploy-engineer before execution, then by the deploy.sh gates)

| Check | Observed | Approved | Match |
|---|---|---|---|
| Working tree | `git status --porcelain` empty | clean | yes |
| HEAD | cffc6d25c8efa3f1518c2158a925929911fa46f1. Its parent is 85bddb7, and the commit changes only `docs/agent-runs/phase-14/plan-approval-7.md` (1 file, 7 insertions) | 85bddb7 plus the record | yes |
| Plan commit (metadata.json git_sha, tree_dirty false, image_tag) | 85bddb7e3cc72e63674b7737e4db209d5f143db0 | 85bddb7e3cc72e63674b7737e4db209d5f143db0 | yes |
| plan.tfplan sha256 (sha256sum, plan.sha256 and metadata.json) | 6baae8a8eeaa60f216cdac798c8d6264bb1d706db21ca69d9316039d6e6691e5 | same | yes |
| Account | 577638354140 (metadata.json; read-only STS GetCallerIdentity; deploy.sh gate 5) | 577638354140 | yes |
| Region | us-east-1 | us-east-1 | yes |
| Environment | course (variant defaults, S3 backend, placeholder_email false) | course | yes |
| Cost bound | USD 20 (approval record). The plan has no high-cost creations, and the services, ingress, Neptune and EMR toggles stay off | USD 20 | yes |
| Approved by | Daniel (approval record) | | |
| Plan counts | 12 add / 3 change / 3 destroy / 9 replace (`Plan: 21 to add, 3 to change, 12 to destroy`). No stateful deletions or replacements. Terraform 1.17.1, AWS provider 6.72.0 | expected set in the work order | yes, resource by resource |
| Smoke inputs | enable_services and enable_ingress are false, so SCHOLARCHAIN_SMOKE_API_KEY is not required (it is unset) | | |

deploy.sh gates 1-5 (clean tree, plan metadata, plan checksum, approval record and commit binding, account and Region) all passed. Gate 4 printed: `HEAD cffc6d25... = approved commit 85bddb7e... plus only the approval record docs/agent-runs/phase-14/plan-approval-7.md`.

## Execution

- Pre-deployment state (rollback target): previous image tag e5d402d0e5bb2c22c2e784c2c46ad8f9e42a61f9, no running services (`pre-deploy-state.json`). Task definition revision 5 of every family stays ACTIVE (read back for the storage-loader and query-api families).
- Image push: `scholarchain-services:85bddb7e...` was pushed to `577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services:85bddb7e3cc72e63674b7737e4db209d5f143db0`. Digest sha256:fdb76cf7d5dd0d7e2af35807cbba21e3cfbc1fd2eb9632dd890c0f21af35e66b, which equals the local image ID.
- Apply: `Apply complete! Resources: 21 added, 1 changed, 12 destroyed.`
  - Created: the 12 `aws_vpc_security_group_egress_rule.emr[...]` rules (primary and core: `https-nat`, `interface-endpoints`, `s3`, `service-access`, `to-core`, `to-primary`).
  - Destroyed: `aws_vpc_security_group_ingress_rule.neptune_clients["emr_primary"]` (sgr-08efc51b85af4e463), `neptune_clients["emr_core"]` (sgr-0051f8aa2158e9d1d) and `endpoint_clients["emr_service"]` (sgr-0266f3be3ee92e38a).
  - Replaced (destroyed, then created): `aws_ecs_task_definition.service["evidence-api" | "explain-api" | "graph-api" | "jobs-api" | "query-api" | "query-worker"]` and `aws_ecs_task_definition.pipeline["embed-enqueue" | "embed-work" | "storage-loader"]`, now at revision 6.
  - Modified: `aws_sfn_state_machine.pipeline`.
  - **Compared with the approved plan:** the plan lists 3 in-place updates, but the apply reports 1. `aws_iam_role_policy.pipeline_states` and `aws_iam_role_policy.pipeline_operator` were planned as updates only because their `data.aws_iam_policy_document` sources were deferred to apply time. The plan says "will be read during apply" because they depend on the replaced task definitions. Both were read during apply, produced the same JSON, and resolved to no-ops; neither policy appears as modified in apply.log. The read-back below confirms that both policies are identical to the pre-apply baseline. The same thing happened in deploys 5 and 6. Nothing outside the plan was touched, and no stateful resource was replaced or destroyed.
- Stabilization: `ecs_services` is empty (services and ingress are off), so the bounded `ecs wait services-stable` step (900 s per service) had nothing to wait on.

## Deployed revisions and image digests

| Item | Value |
|---|---|
| ECR digest | sha256:fdb76cf7d5dd0d7e2af35807cbba21e3cfbc1fd2eb9632dd890c0f21af35e66b |
| Manifest | application/vnd.oci.image.manifest.v1+json (artifact application/vnd.oci.image.config.v1+json, linux/amd64), 126891703 bytes, pushed 2026-11-17T19:19:28Z |
| Local image ID | sha256:fdb76cf7d5dd0d7e2af35807cbba21e3cfbc1fd2eb9632dd890c0f21af35e66b (equals the ECR digest) |
| Task definitions | Revision 6 of scholarchain-course-{evidence-api, explain-api, graph-api, jobs-api, query-api, query-worker, pipeline-embed-enqueue, pipeline-embed-work, pipeline-storage-loader}. All are ACTIVE and on services:85bddb7e... (deployed-images.json; smoke R3). Revisions 1-5 stay ACTIVE |
| pipeline_task_definition_arns | embed-enqueue `arn:aws:ecs:us-east-1:577638354140:task-definition/scholarchain-course-pipeline-embed-enqueue:6`; embed-work `...:scholarchain-course-pipeline-embed-work:6`; storage-loader `...:scholarchain-course-pipeline-storage-loader:6` |
| outputs.json | `reports/deployments/20261117T191921Z-85bddb7e3cc7/outputs.json`, sha256 **85d7ed20298aa370d283feafdef53354203f97c32d48a0c7605dd82da35c19e6** |

## Smoke test (scripts/smoke-test.sh, run by deploy.sh)

`RESULT PASS deployed revision 85bddb7e3cc72e63674b7737e4db209d5f143db0 verified in course`. smoke-test.json: 39 results, 39 passed, 0 failures.

- R1: image_tag passed. R2: the image is in ECR.
- R2:scan: scan of sha256:fdb76cf7... (the tag's image manifest, linux/amd64) COMPLETE. CRITICAL 0; HIGH 4, MEDIUM 12, LOW 6. Polled once, waited 0 s.
- R3 (9 checks), S1 DynamoDB tables (8, ACTIVE, PITR on), S2 bucket public access blocks (8), S3 vector indexes (5, dimension 1024), S4 queues (4), S5 pipeline state machine ACTIVE, S6 service-rollback state machine ACTIVE.
- Skipped by design: H3 and the HTTP checks (no API service and no load balancer, because services and ingress are off). R4 has no running services.

## Read-only post-deploy verification (aws-mcp, ScholarChain-READONLY principal)

A baseline was read before the apply and compared with a read-back after it.

| Check | Result |
|---|---|
| EMR primary sg-0bc31bc2d137b5071 egress | 0 rules before. **6 after:** all traffic to core sg-0ee23ce54efb84425 (sgr-0fab4e4da7621c207); all traffic to primary itself (sgr-0be952b332e63b9e7); tcp 443 to 0.0.0.0/0 via NAT (sgr-0a81e16396a898ffb); tcp 443 to interface endpoints sg-01057d51f967c6e5a (sgr-08c0a802f64ada6b1); tcp 0-65535 to S3 prefix list pl-63a5400a (sgr-0cf8d27b8a08c919f); tcp 443 to EMR service endpoint sg-0e41b67e4c41fda57 (sgr-0fd06d598ce782911) |
| EMR core sg-0ee23ce54efb84425 egress | 0 rules before. **6 after:** all traffic to primary (sgr-0957074eddf462f1a); all traffic to core itself (sgr-095966e16c3ff8087); tcp 443 to 0.0.0.0/0 via NAT (sgr-0fb2d7ca2fd5c670b); tcp 443 to interface endpoints (sgr-07dac7791817b4337); tcp 0-65535 to pl-63a5400a (sgr-0b04d86d371c2d3aa); tcp 443 to EMR service endpoint (sgr-00b9d3ef5505731ac) |
| Removed ingress | sgr-08efc51b85af4e463, sgr-0051f8aa2158e9d1d and sgr-0266f3be3ee92e38a were present before. A DescribeSecurityGroupRules filter on these IDs returns 0 rules after |
| IAM scholarchain-course-pipeline-operator / pipeline | 7 statements before and 7 after. The canonical comparison (statements sorted by content, Action and Resource lists sorted) is identical: 0 added, 0 removed |
| IAM scholarchain-course-pipeline-states / pipeline | 19 statements before and 19 after. Identical: 0 added, 0 removed |
| Pipeline state machine | ACTIVE, revisionId 6b9526cb-2855-407c-998a-db69b063f92c, role scholarchain-course-pipeline-states, encrypted with CUSTOMER_MANAGED_KMS_KEY d1e38f78-... (DescribeStateMachine, METADATA_ONLY) |

**State machine definition: not verified directly.** The definition is encrypted with the data KMS key, and the read-only principal has no `kms:Decrypt` (`KmsAccessDeniedException` on DescribeStateMachine). A CloudTrail LookupEvents read of UpdateStateMachine was refused by the guard for an incidental construct in the script, and the guard instructs not to retry variants, so it was not retried. Indirect evidence:

- The approved plan shows that the old definition references pipeline task definitions `:5` and embed-enqueue `--code-version e5d402d0e5bb2c22c2e784c2c46ad8f9e42a61f9`, and that the new definition is "(known after apply)".
- In `infra/terraform/workflow.tf`, the definition takes `TaskDefinition` from `aws_ecs_task_definition.pipeline[...].arn` (lines 430 and 690) and `--code-version` from `var.image_tag` (line 393).
- apply.log shows `aws_sfn_state_machine.pipeline: Modifications complete` after all three pipeline task definitions were created at revision 6.
- The outputs report `image_tag = 85bddb7e3cc72e63674b7737e4db209d5f143db0` and the pipeline task definition ARNs at `:6`.

A direct check needs a principal with `kms:Decrypt` through Step Functions, for example the next bounded pipeline run's execution history, or a human read.

## Health and alarms

- CloudWatch DescribeAlarms with StateValue ALARM: 0 metric, 0 composite.
- ECS cluster scholarchain-course-cluster: no services (ListServices is empty).
- Pipeline and service-rollback state machines ACTIVE (S5, S6).

## Rollback

None. The deployment succeeded, so no rollback gate was triggered. Rollback target if needed later (incident-responder, since the release would then be accepted): image tag e5d402d0e5bb2c22c2e784c2c46ad8f9e42a61f9, task definition revision 5.

## Warnings

- docker: "Your credentials are stored unencrypted in '/home/daniel/.docker/config.json'". This is a host configuration warning and existed before this deployment.
- Image scan: 4 HIGH findings (CRITICAL 0), the same counts as deploys 5 and 6.
- The approved plan is now applied and stale. Any further change needs a new plan.
- Whether the egress rules fix the EMR cluster start can only be shown by a new, separately approved bounded pipeline run. That run was not performed here.

## Evidence files (this directory)

| File | sha256 |
|---|---|
| apply.log | 0cc415023f525654913166a5191be9314249c8dc9056858afead2529fa1290d2 |
| deployed-images.json | 05289817489c23b66fe9593b628ae8b4d5d5f0e72b4d7947d483f84f6ebc1883 |
| deployment.json (result SUCCEEDED, recordedAt 2026-11-17T19:20:51Z) | 9d3f63c8e68c33c43f5dc00375532fbb82a1fa8652e760583ad9a202467dc03e |
| outputs.json | 85d7ed20298aa370d283feafdef53354203f97c32d48a0c7605dd82da35c19e6 |
| pre-deploy-state.json | c91db794c797a1b53f14b107c936264a495273f759040353c533665ae2460862 |
| prior-outputs.err (empty) | e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855 |
| smoke-test.json | c7f83e2f170babddc621934610e3ebab263f1f76186f44e07b2dd77df3320ed7 |
