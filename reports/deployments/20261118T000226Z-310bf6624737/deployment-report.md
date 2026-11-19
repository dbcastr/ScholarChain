# Deployment report: 20261118T000226Z-310bf6624737 (Phase 14 deploy 8, course)

Author: deploy-engineer. Result: **SUCCEEDED**. `scripts/deploy.sh` exited 0, and 39 of 39 smoke checks passed. The release is not accepted until the human architect reviews this report.

## Work order

Deploy repairs 22-24 (Hadoop/MapReduce S3A classpath from the EMR Spark configuration, effective-classpath preflight in the EMR stage script) after pipeline run p14-sample-05 failed in the Hadoop driver. Re-create the alerts email subscription (drift: the earlier unconfirmed subscription was auto-deleted; the human approved re-creating it).

Command run (exactly as approved):

```
scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261117T233704Z-defaults --approval-record docs/agent-runs/phase-14/plan-approval-8.md
```

## Preflight (checked by deploy-engineer before execution, then by the deploy.sh gates)

| Check | Observed | Approved | Match |
|---|---|---|---|
| Working tree | `git status --porcelain` empty (checked twice, the second time immediately before execution) | clean | yes |
| HEAD | b3430803421d6b959baaf0fe7a8bcaf246e9c480. Its parent is 310bf66, and the commit changes only `docs/agent-runs/phase-14/plan-approval-8.md` (1 file, 7 insertions) | 310bf66 plus the record | yes |
| Plan commit (metadata.json git_sha, tree_dirty false, image_tag) | 310bf6624737c42fc2a0fb201c38d8588ab91aee | 310bf6624737c42fc2a0fb201c38d8588ab91aee | yes |
| plan.tfplan sha256 (sha256sum, plan.sha256 and metadata.json) | d47ad1f4c8b749b001226aad8196e282e410cde63e47a3e77f4401d1abac1108 | same | yes |
| Account | 577638354140 (metadata.json; read-only STS GetCallerIdentity; deploy.sh gate 5) | 577638354140 | yes |
| Region | us-east-1 | us-east-1 | yes |
| Environment | course (variant defaults, S3 backend, placeholder_email false) | course | yes |
| Cost bound | USD 20 (approval record). The plan has no high-cost creations; services, ingress, Neptune and EMR toggles stay off | USD 20 | yes |
| Approved by | Daniel (approval record) | | |
| Plan counts | 1 add / 4 change / 0 destroy / 9 replace (`Plan: 10 to add, 4 to change, 9 to destroy`). No stateful deletions or replacements. Terraform 1.17.1, AWS provider 6.72.0 | expected set in the work order | yes, resource by resource |
| Local image | scholarchain-services:310bf66... present, ID sha256:61dc61945ed40b67b9586b63b3496c8252b48af7d921c1f1b1d7b760a8a25f7c | | |
| Inputs (names only) | AWS_PROFILE set; TF_VAR_budget_notification_email set; SCHOLARCHAIN_SMOKE_API_KEY unset (not required: enable_services and enable_ingress are false) | | |

deploy.sh gates 1-5 all passed. Gate 4 printed: `HEAD b3430803421d6b959baaf0fe7a8bcaf246e9c480 = approved commit 310bf6624737c42fc2a0fb201c38d8588ab91aee plus only the approval record docs/agent-runs/phase-14/plan-approval-8.md` and `approved by Daniel; cost bound USD 20`.

## Execution

- Pre-deployment state (rollback target): previous image tag 85bddb7e3cc72e63674b7737e4db209d5f143db0, no running services (`pre-deploy-state.json`). Task definition revision 6 stays ACTIVE (read back for pipeline-storage-loader:6).
- Image push: `scholarchain-services:310bf66...` pushed to `577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services:310bf6624737c42fc2a0fb201c38d8588ab91aee`, digest sha256:61dc61945ed40b67b9586b63b3496c8252b48af7d921c1f1b1d7b760a8a25f7c (equals the local image ID).
- Apply: `Apply complete! Resources: 10 added, 2 changed, 9 destroyed.`
  - Replaced (destroyed, then created): `aws_ecs_task_definition.service["evidence-api" | "explain-api" | "graph-api" | "jobs-api" | "query-api" | "query-worker"]` and `aws_ecs_task_definition.pipeline["embed-enqueue" | "embed-work" | "storage-loader"]`, now at revision 7.
  - Created: `aws_sns_topic_subscription.alerts_email` (arn:aws:sns:us-east-1:577638354140:scholarchain-course-alerts:54aaba01-9861-4748-9109-714c33461a41).
  - Modified: `aws_s3_object.emr_stage`, `aws_sfn_state_machine.pipeline`.
  - **Compared with the approved plan:** the plan lists 4 in-place updates; the apply reports 2. `aws_iam_role_policy.pipeline_states` and `pipeline_operator` were planned as updates only because their `data.aws_iam_policy_document` sources were deferred to apply time. Both were read during apply (apply.log lines 37-40 and 45-46), produced unchanged JSON, and resolved to no-ops, as the work order anticipated and as in deploys 5-7. The read-back below confirms both policies are identical to the pre-apply baseline. Nothing outside the plan was touched; no stateful resource was replaced or destroyed.
- Stabilization: `ecs_services` is empty (services and ingress off), so the bounded `ecs wait services-stable` step had nothing to wait on. ListServices on scholarchain-course-cluster returns 0 services.

## Deployed revisions and image digests

| Item | Value |
|---|---|
| ECR digest | sha256:61dc61945ed40b67b9586b63b3496c8252b48af7d921c1f1b1d7b760a8a25f7c (`application/vnd.oci.image.manifest.v1+json`, artifact `application/vnd.oci.image.config.v1+json`, linux/amd64) |
| Local image ID | sha256:61dc61945ed40b67b9586b63b3496c8252b48af7d921c1f1b1d7b760a8a25f7c (equals the ECR digest) |
| Task definitions | Revision 7 of scholarchain-course-{evidence-api, explain-api, graph-api, jobs-api, query-api, query-worker, pipeline-embed-enqueue, pipeline-embed-work, pipeline-storage-loader}. All ACTIVE, all on services:310bf6624737c42fc2a0fb201c38d8588ab91aee (deployed-images.json; smoke R3; independent DescribeTaskDefinition read-back). Revision 6 stays ACTIVE |
| pipeline_task_definition_arns | embed-enqueue `arn:aws:ecs:us-east-1:577638354140:task-definition/scholarchain-course-pipeline-embed-enqueue:7`; embed-work `...:scholarchain-course-pipeline-embed-work:7`; storage-loader `...:scholarchain-course-pipeline-storage-loader:7` |
| outputs.json | `reports/deployments/20261118T000226Z-310bf6624737/outputs.json`, sha256 **d12c86c35ae100a7d3cd9844a66a32c5740dc41a4f2871efd0503393044554e5** |

## Smoke test (scripts/smoke-test.sh, run by deploy.sh)

`RESULT PASS deployed revision 310bf6624737c42fc2a0fb201c38d8588ab91aee verified in course`. smoke-test.json: 39 results, all `passed: true`, `failures: 0`.

- R1 image_tag; R2 image in ECR.
- R2:scan: scan of sha256:61dc6194... COMPLETE. CRITICAL 0; HIGH 4, MEDIUM 12, LOW 6. 3 polls, waited 20 s (bound 300 s).
- R3 (9 checks), S1 DynamoDB tables (8, ACTIVE, PITR on), S2 bucket public access blocks (8), S3 vector indexes (5, dimension 1024), S4 queues (4), S5 pipeline state machine ACTIVE, S6 service-rollback state machine ACTIVE.
- Skipped by design: H3 and the HTTP checks (no API service and no load balancer). R4 has no running services.

## Read-only post-deploy verification (aws-mcp, ScholarChain-READONLY principal)

A baseline was read before the apply and compared with a read-back after it.

| Check | Before | After | Result |
|---|---|---|---|
| S3 `scholarchain-course-artifacts-577638354140/emr/steps/scholarchain-stage.sh` | VersionId V7Dacs2QmbMlS_XCaIAKfIRnnzWcELvd, 33180 bytes, ETag e3506236d25ef0e1a78add6567948073, 2026-11-17T04:13:57Z | VersionId tnns5TyQozYdSIOtZuK5UxO4ctwCssCt (IsLatest), **55507 bytes**, ETag 0f20371b602d5df3e185b84edc59aa4d, 2026-11-18T00:02:35Z, SSE aws:kms with key d1e38f78-... | New version uploaded. Size equals the local `infra/emr/steps/scholarchain-stage.sh` at 310bf66 (55507 bytes, md5 6b3accc4145ef365e01ce4b6ba85f8bc). See the ETag note below |
| IAM scholarchain-course-pipeline-operator / pipeline | 7 statements | 7 statements | Canonical statements (sorted by content, list values sorted) identical: 0 added, 0 removed |
| IAM scholarchain-course-pipeline-states / pipeline | 19 statements | 19 statements | Identical: 0 added, 0 removed |
| SNS topic scholarchain-course-alerts | 0 subscriptions | 1 subscription: protocol email, SubscriptionArn `PendingConfirmation`, owner 577638354140. Topic attributes: SubscriptionsConfirmed 0, SubscriptionsPending 1, SubscriptionsDeleted 1 | As expected. The endpoint value is intentionally not recorded |
| Task definitions (9 families) | revision 6, services:85bddb7e... | revision 7, ACTIVE, services:310bf66... | As expected |
| Pipeline state machine | ACTIVE, revisionId 6b9526cb-2855-407c-998a-db69b063f92c | ACTIVE, revisionId e6d518ba-9e21-46ca-9e24-cc9a992ff9c4 | Updated by the apply. Definition content not readable by the read-only principal (KMS), as in deploy 7 |
| CloudWatch alarms in ALARM | none | none | |
| ECS services | none | none | services toggle off |

**ETag note (the work order expected ETag/MD5 6b3accc4145ef365e01ce4b6ba85f8bc; this was not observed and cannot be).** The object is encrypted with SSE-KMS, and for SSE-KMS objects S3 does not return the content MD5 as the ETag. The baseline shows the same thing: the previous version's ETag e3506236... differs from its Terraform source_hash d71b9f59.... The new object's ETag is 0f20371b602d5df3e185b84edc59aa4d. The content MD5 was therefore verified only indirectly: Terraform applied the planned `source_hash` change d71b9f59... -> 6b3accc4... (apply.log: `aws_s3_object.emr_stage: Modifications complete`), the local file at the approved commit has md5 6b3accc4145ef365e01ce4b6ba85f8bc, and the stored object's size (55507) equals the local file size. A byte-level check would need a GetObject with `kms:Decrypt`, which the read-only principal does not hold and which was not attempted.

## Rollback

None required. Rollback target if needed later (incident-responder, accepted release): image tag 85bddb7e3cc72e63674b7737e4db209d5f143db0, task definition revision 6.

## Evidence files (sha256)

| File | sha256 |
|---|---|
| apply.log | a9ec3a5adbd7ef240a5143b3dbe8100a7de5c264a0c6a38c5cabe2bb4e5c977b |
| deployed-images.json | e96019c506956b40d5e4d22a2e62aa1e91da65b36171e4ffa39b77f232439727 |
| deployment.json | a02fdbb8c5a146c72d3733c5fc1b5c4784a4857d82d9bde144eefabc02ed19a5 |
| outputs.json | d12c86c35ae100a7d3cd9844a66a32c5740dc41a4f2871efd0503393044554e5 |
| pre-deploy-state.json | 7a65edfb59f6e57afe5e1e2916a1df3706c7f109049d5ff45f9e368c2edabe82 |
| prior-outputs.err | e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855 (empty) |
| smoke-test.json | 58770ba0fb08efa8c510d34a623f045409c75f39dc94052369d7b958e5e11e53 |

## Manual actions for the human

1. Confirm the alerts email subscription from the confirmation message (SNS keeps a pending email subscription for about 3 days; if it lapses again, the next plan shows the same drift).
2. Commit this evidence directory (including outputs.json) and the release record; the next bounded pipeline approval names that commit and the outputs.json sha256 above.
