# Deployment report: 20261124T000249Z-f8b4c9315562 (Phase 15 deploy 2, course; fix forward after deploy 1 APPLY_FAILED)

Author: deploy-engineer. Written 2026-11-24T00:15Z.

**Result: SUCCEEDED.**
- `scripts/deploy.sh` exited 0 and wrote `deployment.json` result `SUCCEEDED`.
- The full smoke test passed: 72 checks, 72 PASS, 0 FAIL.
- No rollback.

## Preflight (verified before execution)

| Check | Observed |
|---|---|
| Working tree | `git status --porcelain` empty |
| HEAD | 8ecbb5d354da8ad6650cd5f2f6f301fff231b9ee, a child of the approved commit C'. `git diff --name-only f8b4c93 HEAD` lists only `docs/agent-runs/phase-15/plan-aproval-2.md` (the filename is spelled as the human wrote it) |
| Approved commit C' | f8b4c9315562a4cf66d093554180d92b13119f71. It is the approval record's `git_sha` and the plan metadata's `git_sha` and `image_tag` |
| Plan | `infra/terraform/.terraform/plans/course/20261123T235240Z-defaults`<br>- backend s3, variant defaults, tree_dirty false, placeholders false.<br>- Terraform 1.17.1, AWS provider 6.72.0, var file infra/terraform/environments/course.tfvars.<br>- Counts: add 0, change 11, destroy 0, replace 9.<br>- summary.json: no stateful actions, no high-cost creations or capacity increases, 3 IAM updates |
| Plan checksum | `sha256sum plan.tfplan` = `plan.sha256` = metadata = approval record = e385e020e6271bd909e873e8d0c1ed1c1746f5260596911f7580ebe731011dfb |
| Approval record | `docs/agent-runs/phase-15/plan-aproval-2.md` (committed in 8ecbb5d): environment course, region us-east-1, account_id 577638354140, cost_bound_usd 20, approved_by the human architect |
| Account / Region | 577638354140 / us-east-1.<br>- aws-mcp read-only principal: STS GetCallerIdentity.<br>- Deploy principal: deploy.sh gate 5 passed |
| Environment inputs | AWS_PROFILE, TF_VAR_budget_notification_email, TF_VAR_ingress_allowed_cidrs (1 CIDR block, equal to the plan's, per gate 5) and SCHOLARCHAIN_SMOKE_API_KEY are set. SCHOLARCHAIN_API_BASE_URL is unset, so the plan's api_base_url is used. No values were printed |
| Local image | `scholarchain-services:f8b4c9315562a4cf66d093554180d92b13119f71`, ID sha256:c0a90c568bcc2b7127deba8bf4120368401167fb8c000ed3063b2963c0c10842 |
| ECR before the deploy | Tag f8b4c93... absent (DescribeImages returned ImageNotFoundException) |
| Running pipeline executions | 0 RUNNING on `scholarchain-course-pipeline` and on `scholarchain-course-service-rollback` (ListExecutions, statusFilter RUNNING, just before the deploy) |
| Live state before the deploy | All six services on `:14` (cf94167), single PRIMARY deployment, rollout COMPLETED. Neptune cluster available. Dashboard `scholarchain-course-overview`: 9 widgets. IAM statement counts: pipeline_operator 9, pipeline_states 19, service_rollback_states 11 |

## Execution

`scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261123T235240Z-defaults --approval-record docs/agent-runs/phase-15/plan-aproval-2.md`

1. Gates 1 to 5 passed. deploy.sh printed "HEAD 8ecbb5d... = approved commit f8b4c93... plus only the approval record docs/agent-runs/phase-15/plan-aproval-2.md" and "approved by Daniel; cost bound USD 20".
2. The pre-deployment state was recorded (`pre-deploy-state.json`): all six services on `:14`, previous image tag cf94167280aaa8f37ab36d7d9dbed49b0c072846.
3. The image was pushed: digest sha256:c0a90c568bcc2b7127deba8bf4120368401167fb8c000ed3063b2963c0c10842 (ECR pushedAt 2026-11-24T00:02:59Z).
4. `terraform apply` of the approved plan file: `Apply complete! Resources: 9 added, 8 changed, 9 destroyed.`
   - **9 replacements:** the 9 task definitions, from `:14` to `:15`. The "Destruction complete" lines deregister nothing, because skip_destroy keeps the old revisions: all nine `:14` revisions are still ACTIVE (DescribeTaskDefinition, read-only).
   - **8 in-place updates:** the 6 ECS services (task_definition), `aws_sfn_state_machine.pipeline` and `aws_cloudwatch_dashboard.main`. This is the step that failed in deploy 1, and it succeeded in 1 s.
   - **3 planned updates were no-ops:** `aws_iam_role_policy.pipeline_operator`, `pipeline_states` and `service_rollback_states`. The plan showed them as updates because their `data.aws_iam_policy_document` inputs were deferred ("known after apply"). Those documents depend on the replaced task-definition ARNs. During the apply the three documents were read (`Read complete` for pipeline_states, service_rollback_states and pipeline_operator). There was no "Modifying" line for any role policy, so the provider found no difference and made no IAM call. The live statements were confirmed unchanged (see below). This explains the difference between the plan's 11 changes and the apply's 8.
5. The steady-state wait passed for every service with a desired count above 0.
6. `deployed-images.json` was written with `errors: []`.
7. `scripts/smoke-test.sh --env course --expect-sha f8b4c93... --outputs-file .../outputs.json --evidence-dir ...` (run by deploy.sh) returned `RESULT PASS deployed revision f8b4c9315562a4cf66d093554180d92b13119f71 verified in course`.
8. deploy.sh printed `RESULT PASS deployed f8b4c9315562a4cf66d093554180d92b13119f71 (HEAD 8ecbb5d354da8ad6650cd5f2f6f301fff231b9ee) to course (577638354140/us-east-1)` and exited 0.

## Deployed revisions and image digests (read-only re-check after deploy.sh, about 00:10Z)

| Item | Value |
|---|---|
| ECR `scholarchain/course/services:f8b4c9315562a4cf66d093554180d92b13119f71` | sha256:c0a90c568bcc2b7127deba8bf4120368401167fb8c000ed3063b2963c0c10842. This equals the local image ID, the digest deploy.sh pushed, and the digest every running task reports |
| Image scan (this digest) | COMPLETE: CRITICAL 0, HIGH 4, MEDIUM 12, LOW 6 |
| evidence-api, explain-api, jobs-api, query-api | 1/1 each on `scholarchain-course-<svc>:15`, pending 0, single PRIMARY deployment, rollout COMPLETED. ALB targets healthy (smoke H3) |
| query-worker | **1/1 running** on `scholarchain-course-query-worker:15`, single PRIMARY deployment, rollout COMPLETED |
| graph-api | 0/0 on `:15`, matching the plan (scalable target 0-0) |
| Pipeline task definitions | `scholarchain-course-pipeline-{storage-loader, embed-enqueue, embed-work}:15`, all ACTIVE, image `services:f8b4c93...` |
| Neptune | Cluster `scholarchain-course-graph` available, engine 1.4.8.1. Instance `scholarchain-course-graph-0` available, db.t4g.medium, not publicly accessible |
| Dashboard `scholarchain-course-overview` | **12 widgets** (deploy 1 left it at 9). Widget 12 (index 11) is "Autoscaled services: running and desired tasks (Container Insights)", the widget whose metrics failed validation in deploy 1. Its body was accepted |
| Pipeline state machine | ACTIVE (smoke S5). Service-rollback state machine ACTIVE (smoke S6) |

### IAM role policies (GetRolePolicy, before and after the apply)

| Role / policy | Statements before (and in deploy 1) | Statements after | Change |
|---|---|---|---|
| scholarchain-course-pipeline-operator / pipeline | 9 | 9: RunPipeline, ObserveExecutions, UploadRunInputs, ReadRunOutputs, ListRunBuckets, ObserveClusters, UseDataKeyThroughS3AndStates, ReadNeptuneGraphLock, DecryptGraphLockReadThroughDynamoDB | none (identical IDs and order) |
| scholarchain-course-pipeline-states / pipeline | 19 | 19: CreateTaggedClusters, OperateOwnClusters, ClusterPoliciesOfOwnClusters, ClusterPoliciesOfTaggedRunJobFlow, PassEmrServiceRole, PassEmrInstanceRole, EmrCleanupServiceLinkedRole, SyncIntegrationRules, RunPipelineTasks, ObserveAndStopPipelineTasks, TagPipelineTasksOnRun, PassPipelineTaskRoles, ReadStageRecords, DecryptStageRecords, LogDelivery, Tracing, StateMachineEncryption, StateMachineLogDeliveryEncryption, EmrLogEncryptionThroughEmr | none (identical IDs and order) |
| scholarchain-course-service-rollback-states / service-rollback | 11 | 11: UpdateServiceEvidenceApi, UpdateServiceExplainApi, UpdateServiceGraphApi, UpdateServiceJobsApi, UpdateServiceQueryApi, UpdateServiceQueryWorker, PassServiceTaskRoles, LogDelivery, Tracing, StateMachineEncryption, StateMachineLogDeliveryEncryption | none (identical IDs and order) |

Only statement IDs were compared, not statement bodies. Terraform made no update call, which implies that the configured documents at f8b4c93 equal the live policies: the plan refreshed the live policy and the apply found no diff. Deploy 1's concern was that `pipeline_states` might be stale for the new state machine. It is therefore not supported: the configuration requires no statement change. This is an inference from the no-op, not a statement-by-statement diff.

## Smoke test

Full smoke test, run by deploy.sh against `outputs.json` (`smoke-test.json`, schema smoke-test-v4, checkedAt 2026-11-24T00:08:06Z): **72 checks, 72 PASS, 0 FAIL.**

- R1 (image tag), R2 (image in ECR), R2:scan (CRITICAL 0).
- R3: all 9 task definitions reference f8b4c93....
- R4: 16 checks. Count, rollout and revision `:15` with image tag f8b4c9315562 for evidence-api, explain-api, jobs-api, query-api and query-worker; graph-api desired 0.
- S1: 8 DynamoDB tables ACTIVE with PITR. S2: 8 buckets with all four public access blocks. S3: 5 vector indexes, dimension 1024. S4: 4 queues reachable. S5 and S6: state machines ACTIVE.
- H3: ALB targets healthy for the 4 API services.
- H1: unauthenticated request returns 401. H2: authenticated lookup of an unknown job returns 404.
- Q1: POST /v1/query returns 200, queryId qry-8031797f-e523-407d-8062-3607645ff66a, not abstained.
- Q2: 5 claims, all 5 citing evidence; no cited ID is missing from evidenceIds.
- E1: GET /v1/evidence/ev-a81ba1d64f72...?bundleId=bundle-182ab42d73aa... returns 200 with provenance.
- X1: the executed plan (graphLimit 5, vectorLimit 5, maxPathDepth 6, window 2015-2026) is within the configured bounds of graphLimit 100, vectorLimit 50, maxPathDepth 6 (config sha256 d6b42464...).
- I1: idempotent replay gives the same queryId and the same answer hash. I2: same key with a different body returns 409 IDEMPOTENCY_CONFLICT. ERR: a blank question returns 400 INVALID_REQUEST.
- H4: each of the 4 APIs served a request through the ALB.

## Health and alarms

- 19 `scholarchain-course` metric alarms, all OK, 0 in ALARM (DescribeAlarms after the deploy).
- 0 RUNNING executions on both state machines after the deploy.

## Rollback

Not performed, because verification passed and no alarm fired. The rollback target recorded in `pre-deploy-state.json` is revision `:14` (cf94167) for all six services, and all nine `:14` revisions are still ACTIVE. Once the human accepts this release, any rollback belongs to incident-responder.

## Evidence (this directory)

| File | sha256 |
|---|---|
| apply.log (0 IPv4 literals) | 0d91ac5a1fcc305866d9c9d5e87b296d12e1872b0d2651b84596780cd511eb9e |
| deployed-images.json | 96f277f35ebe3250da386ba984bc2e0aedd9333649add118c57cf8ff0175e0af |
| deployment.json (`SUCCEEDED`) | b351db2e4bfae9f37589990b149fef8a47fc00f3da05726e6dfdc0c17d3139f4 |
| outputs.json | baec7730afbe1b7571a9caa8cc1b60fccdec2ab00d058e1c19f20f717b185f2b |
| pre-deploy-state.json | 79d949470831e178a67ff9abc4d27dd3f44a4c067663bfb8ae53a8b34da7ec49 |
| prior-outputs.err (empty) | e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855 |
| smoke-test.json | e87b4e2832b00b553e2235649061c3ecd7beac0301ffb5d8d69f83ccdc9ed0e2 |

The deploy.sh console output is not stored in this directory. Its apply section is `apply.log`, and its other lines are quoted above.

## Notes

- The approved plan is now applied and stale. Do not reuse it.
- The evidence directory is untracked, so the tree is dirty until the human commits it. A bounded pipeline run needs this evidence committed (including `outputs.json`) and its own approval record (`scripts/run-bounded-pipeline.sh`).
- Optional confirmation, not required by deploy.sh: a fresh `scripts/plan.sh --env course` from the committed tree should report no changes, which would confirm that the three IAM policies and the rest of the state match the configuration. That plan was not run here.
