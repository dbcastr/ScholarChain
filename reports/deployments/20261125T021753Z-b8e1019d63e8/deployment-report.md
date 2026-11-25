# Deployment report: 20261125T021753Z-b8e1019d63e8 (Phase 15 deploy 7, "Deploy A", course)

Author: deploy-engineer. Work order 48 (prompt-only), the rerun of deploy 7.

**Result: SUCCEEDED.**
- deploy.sh exited 0, and deployment.json reads `SUCCEEDED`.
- The smoke test passed 77/77, and it now covers both vector index sets.
- No rollback was run.

**First attempt (for the record).** deploy.sh refused at gate 5 (exit 11), before any mutation, because SCHOLARCHAIN_SMOKE_API_KEY was unset after a WSL reboot. It created no evidence directory. The human restored the variable. This rerun used the same commit, plan and approval.

## Preflight (recorded before execution)

| Check | Expected (approval / work order) | Observed | Match |
|---|---|---|---|
| Working tree | clean | `git status --porcelain` empty | yes |
| Approved commit N | b8e1019d63e864c3605b165c1810f7af4c191725 | HEAD 8c028fdd543f1b0a605d44da52c37a80f4c7dc00. `git diff --name-only N HEAD` lists only docs/agent-runs/phase-15/plan-approval-7.md | yes |
| Plan directory | infra/terraform/.terraform/plans/course/20261125T014346Z-defaults | present (metadata.json, plan.log, plan.sha256, plan.tfplan, plan.txt, summary.json) | yes |
| Plan checksum | 0bd535704d0a46f56cfc584f3e5801a2d9bc17298466bdff95f9eac3ab797d50 | `sha256sum plan.tfplan` matches, and so do plan.sha256 and metadata.json | yes |
| Plan metadata | tree_dirty false, git_sha = image_tag = N | tree_dirty false; git_sha and image_tag b8e1019...; Terraform 1.17.1, AWS provider 6.72.0; var file infra/terraform/environments/course.tfvars; no placeholder email or ingress | yes |
| Plan content | 17 add, 16 change, 10 destroy; nothing stateful deleted or replaced | summary.json: add 7, change 16, destroy 0, replace 10 (10 replacements = 9 task definitions + aws_s3_object.pipeline_config).<br>- Stateful actions: create only (5 aws_s3vectors_index.voyage, aws_secretsmanager_secret.voyage_api_key).<br>- stateful_deletions_or_replacements: empty.<br>- No high-cost creations or capacity increases.<br>- IAM: 5 updates (ecs_execution, loader, pipeline_operator, pipeline_states, service_rollback_states) | yes |
| Account | 577638354140 | STS GetCallerIdentity: 577638354140 (read-only principal); deploy.sh gate 5 also checks it | yes |
| Region | us-east-1 | AWS_REGION us-east-1 | yes |
| Environment | course | course | yes |
| Cost bound | USD 20 | approval record cost_bound_usd 20 | yes |
| Approval record | docs/agent-runs/phase-15/plan-approval-7.md | environment course, region us-east-1, account 577638354140, git_sha N, plan_sha256 0bd53570..., cost_bound_usd 20, approved_by Daniel | yes |
| Required environment variables (presence only, plain shell test) | set | SCHOLARCHAIN_SMOKE_API_KEY, AWS_PROFILE, TF_VAR_budget_notification_email, TF_VAR_ingress_allowed_cidrs and AWS_REGION are set. SCHOLARCHAIN_API_BASE_URL is unset (optional). Values were not printed | yes |
| Local image | scholarchain-services:b8e1019... | image ID sha256:891635985017d0f047a8e219f45f92f05dcfce4a7f00074e188a52fb1b076326 (created 2026-11-24T19:36:45-06:00) | yes |
| Live state before deploy | - | 6 services on `:19` (1195515), one deployment each. 0 RUNNING executions on scholarchain-course-pipeline and scholarchain-course-service-rollback | - |

## Execution

Command, run as the whole tool call in the background so that a tool timeout could not interrupt the apply:

```
scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261125T014346Z-defaults --approval-record docs/agent-runs/phase-15/plan-approval-7.md
```

The script passed its gates, recorded the rollback target, pushed the image, applied the plan, waited for steady state, recorded digests and ran the smoke test. It exited 0. Its final line:

`RESULT PASS deployed b8e1019d63e864c3605b165c1810f7af4c191725 (HEAD 8c028fdd543f1b0a605d44da52c37a80f4c7dc00) to course (577638354140/us-east-1); evidence reports/deployments/20261125T021753Z-b8e1019d63e8`

**Apply.** apply.log line 88: `Apply complete! Resources: 17 added, 12 changed, 10 destroyed.` The log has no lines matching "error".
- **Created (17).**
  - aws_secretsmanager_secret.voyage_api_key.
  - 5 aws_s3vectors_index.voyage (abstracts, communities, paths, researchers, topicInstitutions).
  - terraform_data.embedding_provider_binding.
  - 9 replacement task definitions.
  - The replacement aws_s3_object.pipeline_config.
- **Destroyed (10).**
  - The 9 superseded task definitions (`:19`, deregistered).
  - The previous aws_s3_object.pipeline_config. The config object is content-addressed, so the old key was removed and the new key `config/course/242b7b7ffc732fc31c917ce3884f93a7f9dc8340b2f754f29e58dc61822adde9/scholarchain-config.yaml` was written. This is the planned replacement, and the object is configuration, not data.
- **Modified (12).**
  - 6 ECS services (evidence-api, explain-api, jobs-api, query-worker, scaled graph-api, scaled query-api).
  - aws_sfn_state_machine.pipeline.
  - aws_s3_object.pipeline_env.
  - aws_iam_role_policy.loader.
  - terraform_data config_dates, config_guards and config_input_binding.
- **Planned updates that were no-ops at apply (4).** aws_iam_role_policy.ecs_execution, pipeline_operator, pipeline_states and service_rollback_states. The plan showed them as updates, and the apply produced no modification. The plan's 16 changes minus these 4 gives the 12 above, which is the same re-render pattern as deploys 5 and 6.
- Nothing stateful was deleted or replaced.
- The ECR push time of the tag is 2026-11-25T02:18:07Z.

## Deployed revisions and image digests

The image is `577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services@sha256:891635985017d0f047a8e219f45f92f05dcfce4a7f00074e188a52fb1b076326`, tag b8e1019d63e864c3605b165c1810f7af4c191725.
- **It equals the local image ID** (docker image inspect). It also equals deployed-images.json, deployment.json, the ECR DescribeImages digest for the tag, and the digest of every running service task.
- ECR scan (DescribeImageScanFindings, and smoke R2:scan): COMPLETE, CRITICAL 0, HIGH 4, MEDIUM 14, LOW 8. These are the same counts as deploy 6.

Task definitions, verified read-only with DescribeTaskDefinition. Environment and secret **names** only were inspected. No secret value was read.

| Family | Revision | Image tag | Status | cpu / memory | SCHOLARCHAIN_EMBEDDING_PROVIDER | SCHOLARCHAIN_VOYAGE_API_KEY_SECRET_ARN env | Secrets (names) | SCHOLARCHAIN_VOYAGE_API_KEY secret |
|---|---|---|---|---|---|---|---|---|
| scholarchain-course-evidence-api | 20 | b8e1019d63e8 | ACTIVE | 256 / 512 | bedrock | present | SCHOLARCHAIN_API_KEYS_DOCUMENT | absent |
| scholarchain-course-explain-api | 20 | b8e1019d63e8 | ACTIVE | 256 / 512 | bedrock | present | SCHOLARCHAIN_API_KEYS_DOCUMENT | absent |
| scholarchain-course-graph-api | 20 | b8e1019d63e8 | ACTIVE | 512 / 1024 | bedrock | present | SCHOLARCHAIN_API_KEYS_DOCUMENT | absent |
| scholarchain-course-jobs-api | 20 | b8e1019d63e8 | ACTIVE | 256 / 512 | bedrock | present | SCHOLARCHAIN_API_KEYS_DOCUMENT | absent |
| scholarchain-course-query-api | 20 | b8e1019d63e8 | ACTIVE | 512 / 1024 | bedrock | present | SCHOLARCHAIN_API_KEYS_DOCUMENT | absent |
| scholarchain-course-query-worker | 20 | b8e1019d63e8 | ACTIVE | 512 / 1024 | bedrock | present | none | absent |
| scholarchain-course-pipeline-embed-enqueue | 20 | b8e1019d63e8 | ACTIVE | 1024 / 8192 | bedrock | present | none | absent |
| scholarchain-course-pipeline-embed-work | 20 | b8e1019d63e8 | ACTIVE | 1024 / 2048 | bedrock | present | none | absent |
| scholarchain-course-pipeline-storage-loader | 20 | b8e1019d63e8 | ACTIVE | 1024 / 8192 | bedrock | present | none | absent |

The work order's Voyage requirement holds: query-api, query-worker and embed-work carry no SCHOLARCHAIN_VOYAGE_API_KEY secret, and neither does any other family. The outputs agree: `embedding.provider` is bedrock, `voyage_key_injected` is false, model_id is amazon.titan-embed-text-v2:0, and the active vector indexes are the -v1 set.

Services, verified independently after the deploy (read-only ECS DescribeServices, ListTasks, DescribeTasks):

| Service | Task definition | Running / desired | Deployments | Running task digest |
|---|---|---|---|---|
| evidence-api | :20 | 1/1 | 1 PRIMARY, rollout COMPLETED, failedTasks 0 | sha256:89163598... |
| explain-api | :20 | 1/1 | 1 PRIMARY, COMPLETED, 0 | sha256:89163598... |
| graph-api | :20 | 0/0 | 1 PRIMARY, COMPLETED, 0 | none (desired 0) |
| jobs-api | :20 | 1/1 | 1 PRIMARY, COMPLETED, 0 | sha256:89163598... |
| query-api | :20 | 1/1 | 1 PRIMARY, COMPLETED, 0 | sha256:89163598... |
| query-worker | :20 | 1/1 | 1 PRIMARY, COMPLETED, 0 | sha256:89163598... |

**Vector indexes** (S3 Vectors ListIndexes on scholarchain-course-vectors-577638354140): 10 indexes. They are the existing -v1 set and the 5 new -v2 indexes: collaboration-community-v2, collaboration-path-v2, paper-abstract-v2, researcher-profile-v2 and topic-institution-summary-v2. Smoke S3 confirms dimension 1024 for all 10.

**Voyage secret** (Secrets Manager DescribeSecret, metadata only; GetSecretValue was never called): scholarchain/course/voyage-api-key exists. It was created 2026-11-25T02:18:15Z, is encrypted with a KMS key and is not scheduled for deletion. The response has **no VersionIdsToStages key, so the secret has no version**, as planned.

**Pipeline state machine.** It was modified in place, and smoke S5 reports it ACTIVE. Its live definition was not read in this run. In deploy 6, DescribeStateMachine returned KmsAccessDeniedException for the read-only principal, so the live definition is UNVERIFIED.

## Smoke test (scripts/smoke-test.sh, run by deploy.sh)

smoke-test.json (schema smoke-test-v4, expectedSha N, checkedAt 2026-11-25T02:24:22Z): **77 results, 77 passed, 0 failures.** The count rose from deploy 6's 72 because S3 now checks both index sets (10 instead of 5).

| Group | Result |
|---|---|
| R1, R2 (incl. scan), R3 (9 task definitions), R4 (16 running-service checks on `:20`, tag b8e1019d63e8) | all PASS |
| S1 DynamoDB (8 tables ACTIVE, PITR ENABLED) | PASS |
| S2 bucket public access blocks (8 buckets) | PASS |
| S3 vector indexes, both sets (10, dimension 1024) | PASS |
| S4 queues (4 reachable) | PASS |
| S5 pipeline state machine / S6 service-rollback state machine | ACTIVE / ACTIVE |
| H3 ALB targets (4 APIs) | all healthy |
| H1 401, H2 404 | PASS |
| Q1 POST /v1/query | 200, qry-51d71aa5-63c6-496f-b637-6480d93a154f, abstained false |
| Q2 claims cite evidence | 5 claims, 5 citing, none missing |
| E1 evidence | 200 (ev-a81ba1d64f72..., bundle-e662994d64b9...) with provenance |
| X1 explain | 200; graphLimit 5, vectorLimit 5, maxPathDepth 6, window 2015-2026, within bounds |
| I1 idempotent replay | 200, Idempotent-Replayed true, same queryId, same answer hash |
| I2 conflicting body | 409 IDEMPOTENCY_CONFLICT |
| ERR blank question | 400 INVALID_REQUEST |
| H4 readiness through the ALB | query 200, jobs 404, evidence 200, explain 200 |

## Health and alarms (read-only, after the smoke test)

- CloudWatch alarms with prefix scholarchain-course: 19 metric alarms, all OK.
- SQS (visible / in flight / delayed):
  - scholarchain-course-embedding 1934/0/0. These are the Titan messages left by the failed p15-10k-04 run. They were counted only and not touched.
  - embedding-dlq 0/0/0.
  - query-job 0/0/0.
  - query-job-dlq 0/0/0.
- Neptune: cluster scholarchain-course-graph available; instance scholarchain-course-graph-0 available.
- Step Functions: 0 RUNNING executions on scholarchain-course-pipeline and scholarchain-course-service-rollback.

## Rollback

None run. The rollback target recorded in pre-deploy-state.json is `:19` for all 6 services (previousImageTag 119551530f95144e7ebcc510d2b054a4751ca46b). Once this release is accepted, any rollback of it belongs to incident-responder.

## Evidence (this directory)

| File | sha256 |
|---|---|
| apply.log | a3dd812262f9038d022e3acdd6ace6b6898b6f55f7adfb12aea3a325dc4eab04 |
| deployed-images.json | ce1bd3ccb79a50553483e90ae771a7922e23aa666ba08dd93f40884f1d48b1b6 |
| deployment.json | 1bce7a1f641bc457c9877ee2d176c83aa9a25ee130ce0642587d1d54d286761d |
| outputs.json | 38b339550e313314cbbb5d7c554bbf89dca6cc38783e7419911e3f301dc69853 |
| pre-deploy-state.json | 2a9d654b6ba8295f748dae4cb838270308f3776cef6370f10fb3d22d6c2939ad |
| prior-outputs.err | e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855 (empty) |
| smoke-test.json | 8ac769d9de0e5dd32932e44c39451b1f2822f34ab7b610210235c2f21d8060e7 |

The plan in infra/terraform/.terraform/plans/course/20261125T014346Z-defaults is now applied and stale.
