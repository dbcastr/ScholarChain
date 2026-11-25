# Deployment report: 20261125T042437Z-7042af6c08c7 (Phase 15 deploy 8, "Deploy B", course)

Author: deploy-engineer. Work order 51 (prompt-only).

**Result: SUCCEEDED.**
- deploy.sh exited 0, and deployment.json reads `SUCCEEDED`.
- The smoke test passed 77/77.
- No rollback was run.
- The course environment now runs commit 7042af6 with embedding provider voyage (model voyage-4-lite) and the -v2 vector index set active.

## Preflight (recorded before execution)

| Check | Expected (approval / work order) | Observed | Match |
|---|---|---|---|
| Working tree | clean | `git status --porcelain` empty | yes |
| Approved commit N | 7042af6c08c7625c32871c8c04bc58b497bf62a4 | HEAD b6d06e1547b50adf5dc95b2e8b8d0a580de7c764. `git diff --name-only N HEAD` lists only docs/agent-runs/phase-15/plan-approval-8.md | yes |
| Plan directory | infra/terraform/.terraform/plans/course/20261125T041630Z-defaults | present (metadata.json, plan.log, plan.sha256, plan.tfplan, plan.txt, summary.json) | yes |
| Plan checksum | 9acce556f8c1130cedfa31c83e82d79ce69f09e5c939eb612d07feb2255a759f | `sha256sum plan.tfplan` matches, and so do plan.sha256 and metadata.json | yes |
| Plan metadata | tree_dirty false, git_sha = image_tag = N | tree_dirty false; git_sha and image_tag 7042af6...; Terraform 1.17.1, AWS provider 6.72.0; var file infra/terraform/environments/course.tfvars; no placeholder email or ingress | yes |
| Plan content | 10 add, 19 change, 10 destroy; nothing stateful touched | summary.json: add 0, change 19, destroy 0, replace 10 (9 task definitions + aws_s3_object.pipeline_config).<br>- stateful_deletions_or_replacements and stateful_actions: empty.<br>- No high-cost creations or capacity increases.<br>- IAM: 7 updates (ecs_execution, loader, pipeline_operator, pipeline_states, service_rollback_states, task["query-api"], task["query-worker"]) | yes |
| Account | 577638354140 | STS GetCallerIdentity: 577638354140 (read-only principal); deploy.sh also checks it | yes |
| Region | us-east-1 | us-east-1 | yes |
| Environment | course | course | yes |
| Cost bound | USD 20 | approval record cost_bound_usd 20 | yes |
| Approval record | docs/agent-runs/phase-15/plan-approval-8.md | environment course, region us-east-1, account 577638354140, git_sha N, plan_sha256 9acce556..., cost_bound_usd 20, approved_by Daniel | yes |
| Required environment variables (presence only, plain shell test) | set | SCHOLARCHAIN_SMOKE_API_KEY, AWS_PROFILE, TF_VAR_budget_notification_email and TF_VAR_ingress_allowed_cidrs are set. Values were not printed | yes |
| Local image | scholarchain-services:7042af6c... | image ID sha256:bfe5f0ccc84f323dd5044127c3a534c3db0a11abad8117e4e046dde1b0930889 (created 2026-11-24T22:15:34-06:00) | yes |
| Live state before deploy | - | 6 services on `:20` (b8e1019), one deployment each. 0 RUNNING executions on scholarchain-course-pipeline and scholarchain-course-service-rollback | - |

## Execution

Command, run as the whole tool call in the background so that a tool timeout could not interrupt the apply:

```
scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261125T041630Z-defaults --approval-record docs/agent-runs/phase-15/plan-approval-8.md
```

The script passed its gates, recorded the rollback target, pushed the image, applied the plan, waited for steady state, recorded digests and ran the smoke test. It exited 0. Its final line:

`RESULT PASS deployed 7042af6c08c7625c32871c8c04bc58b497bf62a4 (HEAD b6d06e1547b50adf5dc95b2e8b8d0a580de7c764) to course (577638354140/us-east-1); evidence reports/deployments/20261125T042437Z-7042af6c08c7`

**Apply.** apply.log line 80: `Apply complete! Resources: 10 added, 16 changed, 10 destroyed.` The log has no lines matching "error".
- **Created (10).** 9 replacement task definitions (`:21`) and the replacement aws_s3_object.pipeline_config. The config object is content-addressed, so the new key is `config/course/02091909aa85ddf4c5fb4a8fba37785116393fdf5020a8ae9bb35205429dcec9/scholarchain-config.yaml`.
- **Destroyed (10).** The 9 superseded task definitions (`:20`, deregistered) and the previous pipeline_config object (key sha 242b7b7f...). This is the planned replacement. The object is configuration, not data.
- **Modified (16).**
  - 6 ECS services (evidence-api, explain-api, jobs-api, query-worker, scaled graph-api, scaled query-api).
  - aws_sfn_state_machine.pipeline.
  - aws_s3_object.pipeline_env.
  - 4 IAM role policies: ecs_execution (ReadVoyageApiKey), loader, task["query-api"] and task["query-worker"].
  - terraform_data config_dates, config_guards, config_input_binding and embedding_provider_binding.
- **Planned updates that were no-ops at apply (3).** aws_iam_role_policy.pipeline_operator, pipeline_states and service_rollback_states. The plan showed them as updates, and the apply produced no modification. 19 planned changes minus these 3 gives the 16 above. Deploys 5, 6 and 7 showed the same re-render pattern.
- Nothing stateful was deleted or replaced.
- The ECR push time of the tag is 2026-11-25T04:24:48Z.

## Deployed revisions and image digests

The image is `577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services@sha256:bfe5f0ccc84f323dd5044127c3a534c3db0a11abad8117e4e046dde1b0930889`, tag 7042af6c08c7625c32871c8c04bc58b497bf62a4.
- **It equals the local image ID** (docker image inspect). It also equals deployed-images.json, deployment.json, the ECR DescribeImages digest for the tag, and the digest of every running service task.
- ECR scan (DescribeImageScanFindings, and smoke R2:scan): COMPLETE, CRITICAL 0, HIGH 4, MEDIUM 14, LOW 8. These are the same counts as deploy 7.

Task definitions were verified read-only with DescribeTaskDefinition. Only environment and secret **names** were inspected (plus the provider and model env values). No secret value was read, and GetSecretValue was never called.

| Family | Revision | Image tag | Status | cpu / memory | SCHOLARCHAIN_EMBEDDING_PROVIDER | SCHOLARCHAIN_EMBEDDING_MODEL_ID | Secrets (names) | SCHOLARCHAIN_VOYAGE_API_KEY secret |
|---|---|---|---|---|---|---|---|---|
| scholarchain-course-evidence-api | 21 | 7042af6c08c7 | ACTIVE | 256 / 512 | voyage | voyage-4-lite | SCHOLARCHAIN_API_KEYS_DOCUMENT | absent |
| scholarchain-course-explain-api | 21 | 7042af6c08c7 | ACTIVE | 256 / 512 | voyage | voyage-4-lite | SCHOLARCHAIN_API_KEYS_DOCUMENT | absent |
| scholarchain-course-graph-api | 21 | 7042af6c08c7 | ACTIVE | 512 / 1024 | voyage | voyage-4-lite | SCHOLARCHAIN_API_KEYS_DOCUMENT | absent |
| scholarchain-course-jobs-api | 21 | 7042af6c08c7 | ACTIVE | 256 / 512 | voyage | voyage-4-lite | SCHOLARCHAIN_API_KEYS_DOCUMENT | absent |
| scholarchain-course-query-api | 21 | 7042af6c08c7 | ACTIVE | 512 / 1024 | voyage | voyage-4-lite | SCHOLARCHAIN_API_KEYS_DOCUMENT, SCHOLARCHAIN_VOYAGE_API_KEY | **present** |
| scholarchain-course-query-worker | 21 | 7042af6c08c7 | ACTIVE | 512 / 1024 | voyage | voyage-4-lite | SCHOLARCHAIN_VOYAGE_API_KEY | **present** |
| scholarchain-course-pipeline-embed-enqueue | 21 | 7042af6c08c7 | ACTIVE | 1024 / 8192 | voyage | voyage-4-lite | none | absent |
| scholarchain-course-pipeline-embed-work | 21 | 7042af6c08c7 | ACTIVE | 1024 / 2048 | voyage | voyage-4-lite | SCHOLARCHAIN_VOYAGE_API_KEY | **present** |
| scholarchain-course-pipeline-storage-loader | 21 | 7042af6c08c7 | ACTIVE | 1024 / 8192 | voyage | voyage-4-lite | none | absent |

All 9 families also carry the SCHOLARCHAIN_VOYAGE_API_KEY_SECRET_ARN env var (an ARN, not a value).

**The work order's Voyage requirement holds.** Exactly query-api, query-worker and embed-work carry the SCHOLARCHAIN_VOYAGE_API_KEY secret. The outputs agree (outputs.json `embedding`):
- provider voyage, model_id voyage-4-lite, voyage_key_injected true.
- embedding_services [query-api, query-worker], embedding_pipeline [embed-work].
- Active vector indexes are the -v2 set: paper-abstract-v2, collaboration-community-v2, collaboration-path-v2, researcher-profile-v2 and topic-institution-summary-v2.

Services, verified independently after the deploy (read-only ECS DescribeServices, ListTasks, DescribeTasks):

| Service | Task definition | Running / desired | Deployments | Running task digest (started) |
|---|---|---|---|---|
| evidence-api | :21 | 1/1 | 1 PRIMARY, rollout COMPLETED, failedTasks 0 | sha256:bfe5f0cc... (04:25:43Z) |
| explain-api | :21 | 1/1 | 1 PRIMARY, COMPLETED, 0 | sha256:bfe5f0cc... (04:25:43Z) |
| graph-api | :21 | 0/0 | 1 PRIMARY, COMPLETED, 0 | none (desired 0) |
| jobs-api | :21 | 1/1 | 1 PRIMARY, COMPLETED, 0 | sha256:bfe5f0cc... (04:25:46Z) |
| query-api | :21 | 1/1 | 1 PRIMARY, COMPLETED, **failedTasks 0** | sha256:bfe5f0cc... (04:25:47Z) |
| query-worker | :21 | 1/1 | 1 PRIMARY, COMPLETED, **failedTasks 0** | sha256:bfe5f0cc... (04:25:21Z) |

**Startup with the Voyage key (CloudWatch Logs, read-only, event names only).**
- /scholarchain/course/ecs/query-api, new task stream ecs/query-api/59e1bd4d... (first event 04:25:30Z): `warmup_completed` at 04:25:40.954Z, then `started` at 04:25:40.973Z. Request events with status 200 follow.
- /scholarchain/course/ecs/query-worker, new task stream ecs/query-worker/71232c38... (first event 04:25:21Z): `started` at 04:25:31.732Z, then `warmup_completed` at 04:25:32.011Z.
- No `startup_failed` event was found for either service after the deploy started. A FilterLogEvents search for "startup" from 04:24:37Z returned 0 events, and the unfiltered events list shows only the events above.
- Both services reached `started`, so startup, including the embedding-model guard against the active -v2 indexes, completed without a refusal. The logs carry no separate event name for the guard, so "guard passed" is inferred from `started`, not read from a dedicated line.

**Vector indexes** (S3 Vectors ListIndexes on scholarchain-course-vectors-577638354140): 10 indexes, the -v1 set and the -v2 set, unchanged by this deploy. Smoke S3 confirms dimension 1024 for all 10. The -v2 indexes were created empty in deploy 7, and this deploy did not populate them.

**Voyage secret** (Secrets Manager DescribeSecret, metadata only; GetSecretValue was never called): scholarchain/course/voyage-api-key has 1 version, staged AWSCURRENT. It is not scheduled for deletion. LastAccessedDate is 2026-11-25 (day granularity), which is consistent with the ECS execution role fetching the secret at task start.

**Pipeline state machine.** It was modified in place, and smoke S5 reports it ACTIVE. Its live definition was not read; it is UNVERIFIED, as in deploys 6 and 7 (the read-only principal gets KmsAccessDeniedException on DescribeStateMachine).

## Smoke test (scripts/smoke-test.sh, run by deploy.sh)

smoke-test.json (schema smoke-test-v4, expectedSha N, checkedAt 2026-11-25T04:29:38Z): **77 results, 77 passed, 0 failures.**

| Group | Result |
|---|---|
| R1, R2 (incl. scan), R3 (9 task definitions), R4 (running services on `:21`, tag 7042af6c08c7) | all PASS |
| S1 DynamoDB tables / S2 bucket public access blocks | PASS |
| S3 vector indexes, both sets (10, dimension 1024) | PASS |
| S4 queues (4 reachable) | PASS |
| S5 pipeline state machine / S6 service-rollback state machine | ACTIVE / ACTIVE |
| H3 ALB targets (4 APIs) | all healthy |
| H1 401, H2 404 | PASS |
| Q1 POST /v1/query | 200, qry-c812f92b-c069-4f49-b435-036a716deb8f, **abstained false** |
| Q2 claims cite evidence | 5 claims, 5 citing, none missing |
| E1 evidence | 200 (ev-a81ba1d64f72..., bundle-545e27630f6d...) with provenance |
| X1 explain | 200; graphLimit 5, vectorLimit 5, maxPathDepth 6, window 2015-2026, within configured bounds (config sha 02091909...) |
| I1 idempotent replay | 200, Idempotent-Replayed true, same queryId, same answer hash |
| I2 conflicting body | 409 IDEMPOTENCY_CONFLICT |
| ERR blank question | 400 INVALID_REQUEST |
| H4 readiness through the ALB | query 200, jobs 404, evidence 200, explain 200 |

Q1 answer hash: sha256:db05a855cbc5829f8f6fffe0eef1157a24919fceb66cb84d19835482a787f1d8. The -v2 indexes are empty, so the query's semantic context was presumably empty. The answer was not abstained, and its 5 claims cite graph evidence. Whether any vector hits were returned was not inspected.

## Health and alarms (read-only, after the smoke test)

- CloudWatch alarms with prefix scholarchain-course: 19 metric alarms, all OK.
- SQS (visible / in flight / delayed):
  - scholarchain-course-embedding 1934/0/0. These are the Titan messages left by the failed p15-10k-04 run. They were counted only and not touched. They are bedrock-era messages, and the embed-work task definition is now voyage. Disposing of them is a human decision (see risks).
  - embedding-dlq 0/0/0.
  - query-job 0/0/0.
  - query-job-dlq 0/0/0.
- Neptune: cluster scholarchain-course-graph available; instance scholarchain-course-graph-0 available.
- Step Functions: 0 RUNNING executions on scholarchain-course-pipeline and scholarchain-course-service-rollback.

## Rollback

None run. The rollback target recorded in pre-deploy-state.json is `:20` for all 6 services (previousImageTag b8e1019d63e864c3605b165c1810f7af4c191725). Once this release is accepted, any rollback of it belongs to incident-responder.

## Evidence (this directory)

| File | sha256 |
|---|---|
| apply.log | 686b28e9c52770c66447804b22f834351a10b0fe64fe5e7a2ec5c445ed994d54 |
| deployed-images.json | fb84a08224360f846e68fac8cfd2e2dd5104c9f15ec91483a41c8ac45ff525d6 |
| deployment.json | 07122ebeb1ce5b3edb1c07a0161d9263a17e81267d59658b1c01c7a03dec72fe |
| outputs.json | 1f106c8deaf9f8bc240e8e796629d334afd56942c72bebadaebb8f9b7cd03c63 |
| pre-deploy-state.json | f098db1b40c2dd9bac878d8cbeb1a73d33b2e591fc12ad983b90c785263b8d85 |
| prior-outputs.err | e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855 (empty) |
| smoke-test.json | 92e9780a100826df2199eb0a5976edd7b7eab1a379259096c23a0557e331b2cd |

The plan in infra/terraform/.terraform/plans/course/20261125T041630Z-defaults is now applied and stale.
