# Deployment report: 20261125T173200Z-f94571963fbe (Phase 15 deploy 9, 10K-rerun fix, course)

Author: deploy-engineer. Work order 59 (prompt-only).

**Result: SUCCEEDED.**
- deploy.sh exited 0, and deployment.json reads `SUCCEEDED`.
- The smoke test passed 77/77.
- No rollback was run.
- The course environment now runs commit f945719 on task definitions `:22`. Embedding is still voyage / voyage-4-lite, and the pipeline config object is b5803b33... (storageRuntime.load.maxRecords 1500000).

## Preflight (recorded before execution)

| Check | Expected (approval / work order) | Observed | Match |
|---|---|---|---|
| Working tree | clean | `git status --porcelain` empty, before deploy and after | yes |
| Approved commit N | f94571963fbe0bae69dd8ff4ae8420715252b871 | HEAD 84b794c2d4ec32b061fc6743b62f25ef267ad1d5. `git diff --name-only N HEAD` lists only docs/agent-runs/phase-15/plan-approval-9.md | yes |
| Plan directory | infra/terraform/.terraform/plans/course/20261125T172244Z-defaults | present (metadata.json, plan.log, plan.sha256, plan.tfplan, plan.txt, summary.json) | yes |
| Plan checksum | 5ef85b95efe9cd67062983bce62678235ee94d896afb68f99c10ae307a09445c | `sha256sum plan.tfplan` matches, and so do plan.sha256 and metadata.json | yes |
| Plan metadata | tree_dirty false, git_sha = image_tag = N | tree_dirty false; git_sha and image_tag f945719...; Terraform 1.17.1, AWS provider 6.72.0; backend s3; var file infra/terraform/environments/course.tfvars; no placeholder email or ingress | yes |
| Plan content | 10 add, 14 change, 10 destroy; nothing stateful | plan.txt: `Plan: 10 to add, 14 to change, 10 to destroy.`<br>summary.json: change 14, replace 10 (9 task definitions + aws_s3_object.pipeline_config).<br>- stateful_deletions_or_replacements and stateful_actions: empty.<br>- No high-cost creations or capacity increases.<br>- IAM: 3 updates (pipeline_operator, pipeline_states, service_rollback_states), each from a data source "read during apply" | yes |
| Account | 577638354140 | STS GetCallerIdentity: 577638354140 (read-only principal); deploy.sh gate 5 also checked it | yes |
| Region | us-east-1 | us-east-1 | yes |
| Environment | course | course | yes |
| Cost bound | USD 20 | approval record cost_bound_usd 20 | yes |
| Approval record | docs/agent-runs/phase-15/plan-approval-9.md | environment course, region us-east-1, account_id 577638354140, git_sha N, plan_sha256 5ef85b95..., cost_bound_usd 20, approved_by Daniel | yes |
| Required environment variables (presence only) | set | TF_VAR_budget_notification_email, TF_VAR_ingress_allowed_cidrs, AWS_PROFILE and SCHOLARCHAIN_SMOKE_API_KEY are set. Values were not printed | yes |
| Local image | scholarchain-services:f945719... | image ID sha256:8297972a9d50e821563df1c0d1848e809599936618335c6165a6a11ae52e9324 (created 2026-11-25T11:19:41-06:00) | yes |
| Live state before deploy | - | 6 services on `:21` (7042af6), one deployment each. 0 RUNNING executions on scholarchain-course-pipeline and scholarchain-course-service-rollback | - |

## Execution

The command was run as the whole tool call, in the background so that a tool timeout could not interrupt the apply:

```
scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261125T172244Z-defaults --approval-record docs/agent-runs/phase-15/plan-approval-9.md
```

**Steps.** The script ran the following steps in order: preflight, gates 1-5 (clean tree, plan metadata, plan checksum, approval record and commit binding, account and Region), recorded the rollback target, pushed the image, applied the plan, waited for steady state, recorded digests and revisions, and ran the smoke test. It exited 0 (background task notification: exit code 0).

**Exit check.** After the exit notice, `pgrep` showed no remaining deploy.sh, smoke-test.sh or terraform process. The only match was the Terraform MCP server, which is not part of the deployment. Final line:

`RESULT PASS deployed f94571963fbe0bae69dd8ff4ae8420715252b871 (HEAD 84b794c2d4ec32b061fc6743b62f25ef267ad1d5) to course (577638354140/us-east-1); evidence reports/deployments/20261125T173200Z-f94571963fbe`

### Apply

apply.log line 70: `Apply complete! Resources: 10 added, 11 changed, 10 destroyed.` No line in the log matches "rror".

- **Created (10).**
  - 9 replacement task definitions (`:22`).
  - The replacement aws_s3_object.pipeline_config at key `config/course/b5803b330fd18eaa153043d7d89180d26958a50ad8f92518068deec893d63ddd/scholarchain-config.yaml`.
- **Destroyed (10).** These were exactly the planned replacements:
  - The 9 `:21` task definitions: evidence-api, explain-api, graph-api, jobs-api, query-api, query-worker, pipeline-embed-enqueue, pipeline-embed-work and pipeline-storage-loader (apply.log lines 1-19).
  - The previous pipeline_config object at key `config/course/02091909aa85ddf4c5fb4a8fba37785116393fdf5020a8ae9bb35205429dcec9/scholarchain-config.yaml` (lines 8, 29).
  - Both task definition resources set `skip_destroy = true` (infra/terraform/compute.tf lines 134 and 238), so the "destroy" removed the `:21` revisions from Terraform state only.
  - DescribeTaskDefinition shows all 9 `:21` revisions still **ACTIVE**, and they stay available as the rollback target.
  - The old config object is gone: ListObjectsV2 under `config/course/` returns only the b5803b33... key.
  - No other destroy appears in the log.
- **Modified (11).**
  - 6 ECS services (query-worker, graph-api, evidence-api, query-api, explain-api, jobs-api).
  - aws_sfn_state_machine.pipeline.
  - 4 terraform_data resources: config_dates, config_input_binding, config_guards and embedding_provider_binding.
- **IAM no-ops (3).** aws_iam_role_policy.pipeline_operator, pipeline_states and service_rollback_states were planned as in-place updates (deferred data-source re-reads). apply.log has **no line for any aws_iam_role_policy**, so no IAM modification was made. The 14 planned changes minus these 3 equal the 11 changed. This matches the pattern of deploys 5-8.
- Nothing stateful was deleted or replaced.
- The ECR push time of the tag is 2026-11-25T17:32:10Z.

## Deployed revisions and image digests

Image: `577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services@sha256:8297972a9d50e821563df1c0d1848e809599936618335c6165a6a11ae52e9324`, tag f94571963fbe0bae69dd8ff4ae8420715252b871. That digest matches all of the following:
- The local image ID (docker image inspect).
- deployment.json `imageDigest`.
- The ECR DescribeImages digest for the tag.
- The smoke image-scan digest (tag and scanned digest).
- The container digest of **every running service task** (5 of 5, below).

ECR scan: COMPLETE, CRITICAL 0, HIGH 4, MEDIUM 14, LOW 8. These are the same counts as deploys 7 and 8.

### Task definitions

Verified read-only with DescribeTaskDefinition. Only environment and secret **names** were inspected, plus the values of the provider and model env vars. No secret value was read, and GetSecretValue was never called.

| Family | Revision | Image tag | Status | cpu / memory | SCHOLARCHAIN_EMBEDDING_PROVIDER | SCHOLARCHAIN_EMBEDDING_MODEL_ID | Secrets (names) | SCHOLARCHAIN_VOYAGE_API_KEY secret |
|---|---|---|---|---|---|---|---|---|
| scholarchain-course-evidence-api | 22 | f94571963fbe | ACTIVE | 256 / 512 | voyage | voyage-4-lite | SCHOLARCHAIN_API_KEYS_DOCUMENT | absent |
| scholarchain-course-explain-api | 22 | f94571963fbe | ACTIVE | 256 / 512 | voyage | voyage-4-lite | SCHOLARCHAIN_API_KEYS_DOCUMENT | absent |
| scholarchain-course-graph-api | 22 | f94571963fbe | ACTIVE | 512 / 1024 | voyage | voyage-4-lite | SCHOLARCHAIN_API_KEYS_DOCUMENT | absent |
| scholarchain-course-jobs-api | 22 | f94571963fbe | ACTIVE | 256 / 512 | voyage | voyage-4-lite | SCHOLARCHAIN_API_KEYS_DOCUMENT | absent |
| scholarchain-course-query-api | 22 | f94571963fbe | ACTIVE | 512 / 1024 | voyage | voyage-4-lite | SCHOLARCHAIN_API_KEYS_DOCUMENT, SCHOLARCHAIN_VOYAGE_API_KEY | **present** |
| scholarchain-course-query-worker | 22 | f94571963fbe | ACTIVE | 512 / 1024 | voyage | voyage-4-lite | SCHOLARCHAIN_VOYAGE_API_KEY | **present** |
| scholarchain-course-pipeline-embed-enqueue | 22 | f94571963fbe | ACTIVE | 1024 / 8192 | voyage | voyage-4-lite | none | absent |
| scholarchain-course-pipeline-embed-work | 22 | f94571963fbe | ACTIVE | 1024 / 2048 | voyage | voyage-4-lite | SCHOLARCHAIN_VOYAGE_API_KEY | **present** |
| scholarchain-course-pipeline-storage-loader | 22 | f94571963fbe | ACTIVE | 1024 / 8192 | voyage | voyage-4-lite | none | absent |

**The Voyage requirement holds.** Exactly query-api, query-worker and embed-work carry the SCHOLARCHAIN_VOYAGE_API_KEY secret. All 9 families also carry the SCHOLARCHAIN_VOYAGE_API_KEY_SECRET_ARN env var (an ARN, not a value). outputs.json `embedding` agrees:
- provider voyage, model_id voyage-4-lite, voyage_key_injected true.
- embedding_services [query-api, query-worker], embedding_pipeline [embed-work].
- Active indexes are the -v2 set: paper-abstract-v2, collaboration-community-v2, collaboration-path-v2, researcher-profile-v2 and topic-institution-summary-v2.

outputs.json `pipeline_task_definition_arns` lists embed-enqueue, embed-work and storage-loader at `:22`.

### Services

Verified independently after the deploy with read-only ECS DescribeServices, ListTasks and DescribeTasks.

| Service | Task definition | Running / desired | Deployments | Running task digest (started) |
|---|---|---|---|---|
| evidence-api | :22 | 1/1 | 1 PRIMARY, rollout COMPLETED, failedTasks 0 | sha256:8297972a... (17:33:07Z) |
| explain-api | :22 | 1/1 | 1 PRIMARY, COMPLETED, 0 | sha256:8297972a... (17:33:15Z) |
| graph-api | :22 | 0/0 | 1 PRIMARY, COMPLETED, 0 | none (desired 0) |
| jobs-api | :22 | 1/1 | 1 PRIMARY, COMPLETED, 0 | sha256:8297972a... (17:33:08Z) |
| query-api | :22 | 1/1 | 1 PRIMARY, COMPLETED, 0 | sha256:8297972a... (17:33:13Z) |
| query-worker | :22 | 1/1 | 1 PRIMARY, COMPLETED, 0 | sha256:8297972a... (17:32:50Z) |

### Startup (CloudWatch Logs)

Read-only check of event names only, from 17:32:00Z:
- **query-api**, stream ecs/query-api/6fb3b3c9...: `warmup_completed` at 17:33:06.311Z, then `started` at 17:33:06.405Z.
- **query-worker**, stream ecs/query-worker/ab6f00ff...: `started` at 17:33:01.177Z, then `warmup_completed` at 17:33:01.461Z.
- **No startup failures.** A FilterLogEvents search for "startup" returned 0 events in both groups.

### Pipeline state machine (item 4)

**The live definition was NOT verified.** DescribeStateMachine on scholarchain-course-pipeline returned `KmsAccessDeniedException`: the read-only principal ScholarChain-READONLY is not allowed kms:Decrypt on key d1e38f78-5340-4ce6-8d89-8f409c292bf8. I did not work around this.

What is verified:
- apply.log line 61: `aws_sfn_state_machine.pipeline: Modifications complete`.
- Smoke S5: ACTIVE.
- 0 RUNNING executions.

What is only intended:
- The committed course.tfvars at f945719 sets `neptune_load_max_wait_seconds = 3600` (line 205) and `pipeline_timeout_minutes = 750` (line 212). Its comments state the NeptuneLoad task bound 3600 + 900 = 4500 s and the state TimeoutSeconds 4800 s, and 750 min is 45000 s.
- The plan renders the new definition as "known after apply". Its old values were: `--max-wait-seconds '1800'` with bound '2700', NeptuneLoad TimeoutSeconds 3000, and execution TimeoutSeconds 43200.
- So the intended values are --max-wait-seconds 3600, bound 4500, state TimeoutSeconds 4800 and execution TimeoutSeconds 45000, but they come from source, not from the live definition.

A principal with kms:Decrypt on that key (for example the human's deployment principal) can confirm the live values.

### Pipeline config object (item 5)

The key is `config/course/b5803b330fd18eaa153043d7d89180d26958a50ad8f92518068deec893d63ddd/scholarchain-config.yaml`, matching outputs.json `pipeline_config.key` and `sha256` (input 10k).

HeadObject (metadata): ContentLength 28057, LastModified 2026-11-25T17:32:16Z, SSE aws:kms.

**The object body was NOT read.** GetObject was denied with the same kms:Decrypt error on key d1e38f78..., and I did not work around it. Indirect evidence for `maxRecords: 1500000`:
- The key is content-addressed.
- `sha256sum` of the committed infra/config/scholarchain-config-course.yaml and infra/config/inputs/scholarchain-config-course-10k.yaml at f945719 is b5803b330fd18eaa153043d7d89180d26958a50ad8f92518068deec893d63ddd for both.
- Their size is 28057 bytes, equal to the object's ContentLength.
- Line 139 of both files reads `maxRecords: 1500000`.
- The plan diff shows `- maxRecords: 1000000` / `+ maxRecords: 1500000` (plan.txt lines 1902-1903).
- Smoke X1 reports configured bounds from config sha b5803b33...

## Smoke test (scripts/smoke-test.sh, run by deploy.sh)

smoke-test.json (schema smoke-test-v4, expectedSha N, checkedAt 2026-11-25T17:37:04Z): **77 results, 77 passed, 0 failures.**

| Group | Result |
|---|---|
| R1, R2 (incl. scan), R3 (9 task definitions), R4 (running services on `:22`, tag f94571963fbe) | all PASS |
| S1 DynamoDB tables / S2 bucket public access blocks | PASS |
| S3 vector indexes | PASS |
| S4 queues (4 reachable) | PASS |
| S5 pipeline state machine / S6 service-rollback state machine | ACTIVE / ACTIVE |
| H3 ALB targets (4 APIs) | all healthy |
| H1 401, H2 404 | PASS |
| Q1 POST /v1/query | 200, qry-c62ed51d-33f5-4561-8382-d89ee59242e0, abstained false |
| Q2 claims cite evidence | 5 claims, 5 citing, none missing |
| E1 evidence | 200 (ev-a81ba1d64f72..., bundle-23c3ffed108a...) with provenance |
| X1 explain | 200; graphLimit 5, vectorLimit 5, maxPathDepth 6, window 2015-2026, within configured bounds (100 / 50 / 6; config sha b5803b33...) |
| I1 idempotent replay | 200, Idempotent-Replayed true, same queryId, same answer hash |
| I2 conflicting body | 409 IDEMPOTENCY_CONFLICT |
| ERR blank question | 400 INVALID_REQUEST |
| H4 readiness through the ALB | query 200, jobs 404, evidence 200, explain 200 |

The Q1 answer hash is sha256:56cddd0f26db76a9511b5c63f1e749f5a32197a76198770eb2ba653a96595bd3.

## Health and alarms (read-only, after the smoke test)

- CloudWatch alarms with prefix scholarchain-course: 19 metric alarms, all OK, and 0 composite alarms.
- SQS (visible / in flight / delayed): embedding, embedding-dlq, query-job and query-job-dlq are all 0/0/0.
  - At deploy 8 the embedding queue held 1934 visible messages. It is now empty. This deploy did not touch it, and the cause was not investigated (it was presumably drained or purged between deploys).
- Neptune: cluster scholarchain-course-graph available; instance scholarchain-course-graph-0 available.
- Step Functions: 0 RUNNING executions on scholarchain-course-pipeline and scholarchain-course-service-rollback.

## Rollback

None was run. The rollback target recorded in pre-deploy-state.json is `:21` for all 6 services (previousImageTag 7042af6c08c7625c32871c8c04bc58b497bf62a4). Those revisions are still ACTIVE because of skip_destroy. Once this release is accepted, any rollback of it belongs to incident-responder.

## Guard refusals during verification (fail closed, no bypass)

- A Bash grep whose pattern began with `#` was refused as a dynamic command word. A later grep containing the word "timeout" was refused as the `timeout` wrapper. Both were reissued as literal greps without those tokens.
- `sha256sum *` combined with other commands was refused under D4. It was reissued as `sha256sum` with explicit file names.
- An aws-mcp script was refused for using the builtin `type`, which is on the deny list. It was rewritten without it.
- sqs GetQueueUrl was refused (an "url" operation). The queue URLs were taken from outputs.json instead.
- None of these involved a mutating or credential operation.

## Evidence (this directory)

| File | sha256 |
|---|---|
| apply.log | a50c93b946046e2c45afa2a78b3ba6ae7492353cf30625db19ce6da68b1b71c3 |
| deployed-images.json | 937af32af5857941f7818399271eadecca462273b41f1d025bdef673220221f9 |
| deployment.json | e11cf5fe5f79a6436d7813c0474c7f5a54d76640015f33c99922dd4ce8dbb82f |
| outputs.json | 0e3df394f53dd911b401f7fa0cf1235682e59e22740292bb65c05c69ac652a4a |
| pre-deploy-state.json | ec37994b63e3fcbdf18e0f9d03e77d632041402975e6a403f2f4d088949cb750 |
| prior-outputs.err | e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855 (empty) |
| smoke-test.json | 76148d9ed571fbed5b54d1cfba95ef2ccc3dcbd7eb4a7a10e512b752063dadf3 |

**outputs.json for the pipeline run:** reports/deployments/20261125T173200Z-f94571963fbe/outputs.json, sha256 0e3df394f53dd911b401f7fa0cf1235682e59e22740292bb65c05c69ac652a4a.

The plan in infra/terraform/.terraform/plans/course/20261125T172244Z-defaults is now applied and stale.
