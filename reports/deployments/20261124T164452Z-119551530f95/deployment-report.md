# Deployment report: 20261124T164452Z-119551530f95 (Phase 15 deploy 6, course)

Author: deploy-engineer. Work order 36 (prompt-only).

**Result: SUCCEEDED.**
- deploy.sh exited 0, and deployment.json reads `SUCCEEDED`.
- The smoke test passed 72/72.
- No rollback was run.

## Preflight (recorded before execution)

| Check | Expected (approval / work order) | Observed | Match |
|---|---|---|---|
| Working tree | clean | `git status --porcelain` empty | yes |
| Approved commit N | 119551530f95144e7ebcc510d2b054a4751ca46b | HEAD 38ead33d71f5031c77afe6c902147452864519be. `git diff --stat N HEAD` shows only docs/agent-runs/phase-15/plan-approval-6.md (+7) | yes |
| Plan directory | infra/terraform/.terraform/plans/course/20261124T163735Z-defaults | present | yes |
| Plan checksum | b5728695eb0711955337a241fa943b2508d5f0df0a0d1035d1ee4f03a37851e8 | `sha256sum plan.tfplan` matches, and plan.sha256 and metadata.json agree | yes |
| Plan metadata | tree_dirty false, git_sha = image_tag = N | tree_dirty false; git_sha and image_tag are 1195515...; Terraform 1.17.1, AWS provider 6.72.0; var file infra/terraform/environments/course.tfvars; no placeholder email or ingress | yes |
| Plan content | 9 task definitions replaced; state machine, 6 services and 3 IAM policies updated; nothing stateful | summary.json: add 0, change 10, destroy 0, replace 9.<br>- No stateful actions.<br>- No high-cost creations or capacity increases.<br>- IAM: 3 updates (pipeline_operator, pipeline_states, service_rollback_states).<br>- Resource types: 6 aws_ecs_service, 9 aws_ecs_task_definition, 3 aws_iam_role_policy, 1 aws_sfn_state_machine.<br>- No emr_stage object | yes |
| Account | 577638354140 | STS GetCallerIdentity: 577638354140 (read-only principal) | yes |
| Region | us-east-1 | us-east-1 | yes |
| Environment | course | course | yes |
| Approval record | docs/agent-runs/phase-15/plan-approval-6.md | environment course, region us-east-1, account 577638354140, git_sha N, plan_sha256 b5728695..., cost_bound_usd 20, approved_by Daniel | yes |
| Local image | scholarchain-services:1195515... | image ID sha256:fc4a52025ce669be6ff60c7c4d6132248657796a3688ff42dc7af75baff047a0 (created 2026-11-24T16:34:37Z) | yes |
| Live state before deploy | - | 6 services on `:18` (5f3eecf), one PRIMARY deployment each, rollout COMPLETED, failedTasks 0. 0 RUNNING executions on the pipeline and service-rollback state machines | - |

## Execution

Command (whole tool call, background so that a tool timeout could not interrupt the apply):

```
scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261124T163735Z-defaults --approval-record docs/agent-runs/phase-15/plan-approval-6.md
```

The script passed gates 1-5 (clean tree, plan metadata, plan checksum, approval and commit binding, account and Region), recorded the rollback target, pushed the image, applied, waited for steady state, recorded digests and ran the smoke test. It exited 0. Its final line:

`RESULT PASS deployed 119551530f95144e7ebcc510d2b054a4751ca46b (HEAD 38ead33d71f5031c77afe6c902147452864519be) to course (577638354140/us-east-1); evidence reports/deployments/20261124T164452Z-119551530f95`

**Apply.** apply.log reads: `Apply complete! Resources: 9 added, 7 changed, 9 destroyed.`
- 9 task definitions were replaced (destroy then create).
- The 7 in-place modifications were the 6 ECS services (evidence-api, explain-api, jobs-api, query-worker, scaled graph-api, scaled query-api) and aws_sfn_state_machine.pipeline.
- The 3 IAM role policies, planned as re-renders, produced no modification at apply time. The plan's 10 changes minus these 3 no-ops gives the 7 above. This is the same pattern as deploy 5.
- The ECR push time of the tag is 2026-11-24T16:45:01Z.

## Deployed revisions and image digests

The image is `577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services@sha256:fc4a52025ce669be6ff60c7c4d6132248657796a3688ff42dc7af75baff047a0`, tag 119551530f95144e7ebcc510d2b054a4751ca46b.
- **It equals the local image ID** (docker image inspect), the digest reported by the push, deployed-images.json, and the ECR DescribeImages digest for the tag.
- ECR scan COMPLETE (smoke R2:scan): CRITICAL 0, HIGH 4, MEDIUM 14, LOW 8. These are the same counts as deploy 5.
- The digest differs from deploy 5's (sha256:06f6b286...) although the 5f3eecf..1195515 diff touches no application source. The image was rebuilt for the new commit. Not investigated further.

| Family | Revision | Image tag | Status | cpu / memory |
|---|---|---|---|---|
| scholarchain-course-evidence-api | 19 | 1195515... | ACTIVE | - |
| scholarchain-course-explain-api | 19 | 1195515... | ACTIVE | - |
| scholarchain-course-graph-api | 19 | 1195515... | ACTIVE | - |
| scholarchain-course-jobs-api | 19 | 1195515... | ACTIVE | - |
| scholarchain-course-query-api | 19 | 1195515... | ACTIVE | - |
| scholarchain-course-query-worker | 19 | 1195515... | ACTIVE | - |
| scholarchain-course-pipeline-embed-enqueue | 19 | 1195515... | ACTIVE | 1024 / 8192 |
| scholarchain-course-pipeline-embed-work | 19 | 1195515... | ACTIVE | 1024 / 2048 |
| scholarchain-course-pipeline-storage-loader | 19 | 1195515... | ACTIVE | 1024 / 8192 |

Services, verified independently after the deploy (read-only ECS DescribeServices, ListTasks, DescribeTasks):

| Service | Task definition | Running / desired | Deployments | Running task digest |
|---|---|---|---|---|
| evidence-api | :19 | 1/1 | 1 PRIMARY, rollout COMPLETED, failedTasks 0 | sha256:fc4a5202... |
| explain-api | :19 | 1/1 | 1 PRIMARY, COMPLETED, 0 | sha256:fc4a5202... |
| graph-api | :19 | 0/0 | 1 PRIMARY, COMPLETED, 0 | none (desired 0) |
| jobs-api | :19 | 1/1 | 1 PRIMARY, COMPLETED, 0 | sha256:fc4a5202... |
| query-api | :19 | 1/1 | 1 PRIMARY, COMPLETED, 0 | sha256:fc4a5202... |
| query-worker | :19 | 1/1 | 1 PRIMARY, COMPLETED, 0 | sha256:fc4a5202... |

**State machine and EmbedEnqueue `--max-export-records 1500000`: UNVERIFIED live.**
- aws_sfn_state_machine.pipeline was modified in place, and S5 reports it ACTIVE.
- A read-only DescribeStateMachine returned `KmsAccessDeniedException` (no kms:Decrypt for the read-only principal), so the deployed definition was not read. No workaround was attempted.
- Supporting evidence (not live verification):
  - At N, infra/terraform/environments/course.tfvars sets `embedding_max_export_records_by_input = { samples = 0, "10k" = 1500000, "50k" = 2500000 }`, and infra/terraform/workflow.tf:468 renders `'--max-export-records', '<value>'` when the value is above 0.
  - The applied plan was produced from N with that var file.
  - The live embed-enqueue `:19` task definition has 8192 MiB memory, as course.tfvars `pipeline_task_size` requires.
- The plan text shows the definition as a full re-render whose new value is known only after apply, so the argument is not legible in plan.txt either.

## Smoke test (scripts/smoke-test.sh, run by deploy.sh)

smoke-test.json (schema smoke-test-v4, expectedSha N, checkedAt 2026-11-24T16:50:05Z): **72 results, 72 passed, 0 failures.**

| Group | Result |
|---|---|
| R1-R4 revision, image, scan, task definitions, running services | all PASS (R4 revision checks on `:19` with tag 119551530f95) |
| S1 DynamoDB (8 tables ACTIVE, PITR ENABLED) | PASS |
| S2 bucket public access blocks (8 buckets) | PASS |
| S3 vector indexes (5, dimension 1024) | PASS |
| S4 queues (4 reachable) | PASS |
| S5 pipeline state machine / S6 service-rollback state machine | ACTIVE / ACTIVE |
| H3 ALB targets (4 APIs) | all healthy |
| H1 401, H2 404 | PASS |
| Q1 POST /v1/query | 200, qry-05326d22-b85b-4a84-b37f-d5f9e338837a, abstained false |
| Q2 claims cite evidence | 5 claims, 5 citing, none missing |
| E1 evidence | 200 (ev-a81ba1d64f72..., bundle-9bcfb5097ba0...) with provenance |
| X1 explain | 200; graphLimit 5, vectorLimit 5, maxPathDepth 6, window 2015-2026, within bounds |
| I1 idempotent replay | 200, Idempotent-Replayed true, same queryId, same answer hash |
| I2 conflicting body | 409 IDEMPOTENCY_CONFLICT |
| ERR blank question | 400 INVALID_REQUEST |
| H4 readiness through the ALB | query 200, jobs 404, evidence 200, explain 200 |

Service-side latencies were not collected for this deploy.

## Health and alarms (read-only, after the smoke test)

- CloudWatch alarms with prefix scholarchain-course: 19, all OK.
- SQS (visible / in flight / delayed): scholarchain-course-embedding 0/0/0, embedding-dlq 0/0/0, query-job 0/0/0, query-job-dlq 0/0/0.
- Neptune: cluster scholarchain-course-graph available; instance scholarchain-course-graph-0 available.
- Step Functions: 0 RUNNING executions on scholarchain-course-pipeline and scholarchain-course-service-rollback.

## Rollback

None run. The rollback target recorded in pre-deploy-state.json is `:18` for all 6 services (previousImageTag 5f3eecf16c44553f31ddcf48747035967daf40ed). Once this release is accepted, any rollback of it belongs to incident-responder.

## Evidence (this directory)

| File | sha256 |
|---|---|
| apply.log | b56c3671e23136f43e06770c2ed3fd77ce223ad42c0f73736fa0b1777ea02b76 |
| deployed-images.json | 66d5f6a3e0bbf857cc78e3564dfd3165786fd6555bfeeb0c328a5e9bfbb2653e |
| deployment.json | 907ec09659845bc64f6ce0613e06fb614bd67ef49018684c43592ea6e0a60dcd |
| outputs.json | 9c0e46906251e24ee1e2e6431f150a3d1d1fec25f0bccbb00d0f69286c91a7f6 |
| pre-deploy-state.json | bc8c16934a232ed626dfeb1e457ca0370adce091abcce243f920f060853749ad |
| prior-outputs.err | e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855 (empty) |
| smoke-test.json | ba5e4cfef006140ed9ba21b3038bc31b51c06571ef3deae7933dcaea23c4b855 |

The plan in infra/terraform/.terraform/plans/course/20261124T163735Z-defaults is now applied and stale.
