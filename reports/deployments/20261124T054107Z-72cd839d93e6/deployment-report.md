# Deployment report: 20261124T054107Z-72cd839d93e6 (Phase 15 deploy 4, course)

Author: deploy-engineer. Written 2026-11-24T05:50Z.

**Result: SUCCEEDED.**
- `scripts/deploy.sh` exited 0. `deployment.json` result: `SUCCEEDED`, recordedAt 2026-11-24T05:46:06Z.
- Apply: `Apply complete! Resources: 10 added, 10 changed, 10 destroyed.`
- Full smoke test of 72cd839: 72 checks, 72 PASS, 0 FAIL. `RESULT PASS deployed revision 72cd839d93e66489b1ddbe667f62278b0d6a063c verified in course`.
- X1 (explain) returned 200. explain-api logged `latencyMs 2849` for the smoke request, against the new limit of 6000 ms. Under the old 2500 ms limit this request would have timed out.
- No rollback was needed or run.
- **Live now:** the 6 services are on `:17` (72cd839), one PRIMARY deployment each, rollout COMPLETED. The pipeline task definitions are on `:17`, and the pipeline config object has the new key. Terraform state and the live services agree again; deploy 3 had left the services on `:15` while state named `:16`.

## Preflight (verified before execution)

| Check | Observed |
|---|---|
| Working tree | `git status --porcelain` empty. Checked at the start, and again at 05:40:57Z just before deploy.sh. deploy.sh gate 1 passed |
| HEAD | cbe368feab636c6fde7a57329ccbfc641a5257c9. Its parent is N. `git diff --name-status 72cd839 HEAD` lists only `A docs/agent-runs/phase-15/plan-approval-4.md`. deploy.sh gate 4 confirmed: "HEAD cbe368fe... = approved commit 72cd839d... plus only the approval record" |
| Approved commit N | 72cd839d93e66489b1ddbe667f62278b0d6a063c. It is the approval record's `git_sha` and the plan metadata's `git_sha` and `image_tag` |
| Plan | `infra/terraform/.terraform/plans/course/20261124T053409Z-defaults`<br>- backend s3, variant defaults, tree_dirty false, placeholders false.<br>- Terraform 1.17.1, AWS provider 6.72.0, var file infra/terraform/environments/course.tfvars.<br>- Counts: add 0, change 13, destroy 0, replace 10.<br>- summary.json: no stateful actions, no high-cost creations or capacity increases, 3 IAM updates (pipeline_operator, pipeline_states, service_rollback_states).<br>- plan.txt: 9 task definitions replaced (image services:5960e05 to services:72cd839, 9 of each). `aws_s3_object.pipeline_config` replaced, key `config/course/d6b42464.../scholarchain-config.yaml` to `config/course/a01f5d0f1ae78b05c89dbac28d75659266d121132d41d7d4abece1d4103028bf/scholarchain-config.yaml`. Updated in place: 6 services, 3 IAM role policies (documents read during apply), `aws_sfn_state_machine.pipeline`, and `terraform_data` config_dates, config_guards and config_input_binding.<br>This matches the expected contents in the work order |
| Plan checksum | `sha256sum plan.tfplan` = `plan.sha256` = metadata `plan_sha256` = approval record = 8fdae6460bc692d9f86fe3d6d1da6aae5cb1d80a0e8d1aff48c998aed23f8162. deploy.sh gate 3 passed |
| Approval record | `docs/agent-runs/phase-15/plan-approval-4.md` (committed in cbe368f): environment course, region us-east-1, account_id 577638354140, cost_bound_usd 20, approved_by Daniel |
| Account / Region | 577638354140 / us-east-1.<br>- aws-mcp read-only principal: STS GetCallerIdentity returned `user/ScholarChain-READONLY` in 577638354140.<br>- Deploy principal: deploy.sh gate 5 passed |
| Environment inputs | AWS_PROFILE, TF_VAR_budget_notification_email, TF_VAR_ingress_allowed_cidrs (1 CIDR block, equal to the plan's, per gate 5), SCHOLARCHAIN_SMOKE_API_KEY and SCHOLARCHAIN_AWS_READONLY_PROFILE are set. No values were printed |
| Local image | `scholarchain-services:72cd839d93e66489b1ddbe667f62278b0d6a063c`, ID sha256:c644df753953b966197c27a16d7b27c544b9036723d367c799f89a127564d275 |
| Running executions | 0 RUNNING on `scholarchain-course-pipeline` and 0 on `scholarchain-course-service-rollback` (ListExecutions, statusFilter RUNNING, just before the deploy) |
| IAM before (GetRolePolicy) | Full policy documents and per-statement Sid, Effect, sorted actions, resource count and condition presence captured.<br>- `scholarchain-course-pipeline-operator`/`pipeline`: 9 statements.<br>- `scholarchain-course-pipeline-states`/`pipeline`: 19 statements.<br>- `scholarchain-course-service-rollback-states`/`service-rollback`: 11 statements |
| Services before | All 6 on `:15` (f8b4c93), one PRIMARY deployment each, rollout COMPLETED. evidence-api, explain-api, jobs-api, query-api and query-worker at 1/1; graph-api at 0/0 |

## Execution

`scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261124T053409Z-defaults --approval-record docs/agent-runs/phase-15/plan-approval-4.md`

1. Gates 1 to 5 passed.
2. Pre-deployment state was recorded. Rollback target: `:15` for all 6 services. `previousImageTag` 5960e05, as Terraform state recorded it; the live services ran f8b4c93 on `:15`.
3. The image was pushed to ECR: tag 72cd839..., digest sha256:c644df753953b966197c27a16d7b27c544b9036723d367c799f89a127564d275. This equals the local image ID.
4. Apply: `Apply complete! Resources: 10 added, 10 changed, 10 destroyed.`
   - 9 task definitions replaced, now `:17`.
   - `aws_s3_object.pipeline_config` replaced (new key a01f5d0f...).
   - 6 services, the pipeline state machine, and the 3 `terraform_data` resources were modified.
   - No `Modifying` line for the 3 IAM role policies. Their deferred documents were read, and they were no-ops (confirmed below).
5. Services reached steady state on `:17`. deployed-images.json was written with `errors: []`.
6. Smoke test: 72/72 PASS. deploy.sh result PASS.

## Deployed revisions and image digests

| Item | Value |
|---|---|
| Image (ECR) | 577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services@sha256:c644df753953b966197c27a16d7b27c544b9036723d367c799f89a127564d275 (tag 72cd839d93e66489b1ddbe667f62278b0d6a063c) |
| Image scan | COMPLETE: CRITICAL 0, HIGH 4, MEDIUM 14, LOW 8 (smoke R2:scan) |
| Task definitions | Revision 17 of scholarchain-course-{evidence-api, explain-api, graph-api, jobs-api, query-api, query-worker, pipeline-embed-enqueue, pipeline-embed-work, pipeline-storage-loader}. All ACTIVE, all on services:72cd839 (smoke R3) |
| Running tasks | evidence-api 6b9ee02b..., explain-api fa64cbf7..., jobs-api 718ca289..., query-api aba6571f..., query-worker 02ce53c5.... All on `:17` and all reporting digest sha256:c644df75... (deployed-images.json). graph-api: desired 0 |
| Services (DescribeServices, after smoke) | All 6 on `:17`, one PRIMARY deployment each, rollout COMPLETED, last event "has reached a steady state". Rollout completion times (updatedAt): graph-api 05:41:55Z, query-api 05:43:56Z, jobs-api 05:44:04Z, explain-api 05:44:15Z, evidence-api 05:44:19Z, query-worker 05:45:12Z |

## Smoke test

Full smoke test of 72cd839 (smoke-test.json, checkedAt 2026-11-24T05:46:06Z): **72 checks, 72 PASS, 0 failures.**

| Group | Result |
|---|---|
| R1 to R4 | PASS: image tag, ECR presence, scan, 9 task definitions on the SHA, and 5 running services at count 1/1 with rollout COMPLETED on `:17`. graph-api desired 0 |
| S1 to S6 | PASS: 8 DynamoDB tables ACTIVE with PITR, 8 bucket public-access blocks, 5 vector indexes (dimension 1024), 4 queues, 2 state machines ACTIVE |
| H1 to H4 | PASS: 401 unauthenticated, 404 unknown job, ALB targets healthy, each API served a request |
| Q1 | PASS: POST /v1/query 200, queryId qry-eaa22422-497d-47fb-b50b-17545264b34d, abstained false |
| Q2 | PASS: 5 claims, 5 citing evidence, none missing from evidenceIds |
| E1 | PASS: GET /v1/evidence/ev-a81ba1d64f72...?bundleId=bundle-34e729f282aa... 200 with provenance |
| X1 | PASS: GET /v1/explain/{queryId} 200. Plan graphLimit 5, vectorLimit 5, maxPathDepth 6, window 2015 to 2026, all within the bounds |
| I1, I2, ERR | PASS: idempotent replay with the same queryId and answer hash; 409 IDEMPOTENCY_CONFLICT; 400 INVALID_REQUEST |

Request latencies, from CloudWatch Logs `/scholarchain/course/ecs/<service>` between 05:45 and 05:47Z (principal `smoke-test`, one request per route):

| Check | Route | Status | latencyMs | Limit |
|---|---|---|---|---|
| X1 | GET /v1/explain/{queryId} | 200 | **2849** | explain timeoutMs 6000 (was 2500) |
| E1 | GET /v1/evidence/{evidenceId} | 200 | **856** | evidence timeoutMs 2500 (unchanged) |
| Q1 | POST /v1/query | 200 | 10994 | smoke request timeoutMs 25000 |
| I1 | POST /v1/query (replay) | 200 | 589 | - |
| I2 | POST /v1/query | 409 | 24 | - |
| ERR | POST /v1/query | 400 | 1 | - |

Note: X1's 2849 ms is above the slowest explain request in the incident record (2765 ms, docs/incidents/2026-11-24-deploy3-explain-504.md). It is about 2.1 times below the new 6000 ms limit, and below the 5530 ms worst case that the config comment assumes.

## Post-deploy checks requested in the work order (read-only, aws-mcp)

1. **IAM role policies: unchanged.**
   - After the deploy: pipeline_operator 9, pipeline_states 19, service_rollback_states 11 statements.
   - pipeline_states and service_rollback_states: the per-statement Sid, sorted actions, resource count and condition presence match the pre-deploy capture exactly, in order.
   - pipeline_operator: the first automated comparison returned a mismatch. The cause was deploy-engineer's hand transcription of the before capture (`RunPipeline` was entered as having a Condition, but the raw capture shows none). The live canonical document was then returned in full and compared statement by statement with the pre-deploy canonical document. It is identical: the same 9 Sids, actions, resources and conditions.
   - No statement has a key other than Sid, Effect, Action, Resource or Condition, and all are Allow. apply.log shows no modification of these 3 resources.
2. **New config object (HeadObject):** `s3://scholarchain-course-artifacts-577638354140/config/course/a01f5d0f1ae78b05c89dbac28d75659266d121132d41d7d4abece1d4103028bf/scholarchain-config.yaml`
   - ContentLength 23423, ETag "c78eeb8befb3a89026df64bab1a1dc37", VersionId YcqlDOlNkV8fpBN8KskSYEHvSO6Dh5ud.
   - LastModified 2026-11-24T05:41:22Z, ContentType application/yaml, SSE aws:kms (key d1e38f78-5340-4ce6-8d89-8f409c292bf8).
   - outputs.json `pipeline_config`: input 10k, key equal to the above.
3. **Services:** all 6 on `:17`, rollout COMPLETED (table above).
4. **Neptune, alarms and queues:** see the next section.
5. **Pipeline state machine definition: not inspected.** As the work order directs, no read was attempted, because the read-only principal cannot decrypt it (KMS). apply.log has `aws_sfn_state_machine.pipeline: Modifications complete`. Per the plan, the change points the config argument at the new key a01f5d0f....

## Health and alarms (read-only, about 05:48Z)

- CloudWatch: 19 `scholarchain-course` metric alarms, 0 not OK.
- SQS: scholarchain-course-embedding, -embedding-dlq, -query-job and -query-job-dlq all have 0 visible, 0 in flight and 0 delayed messages.
- Neptune: cluster scholarchain-course-graph available (1.4.8.1). Instance scholarchain-course-graph-0 available, db.t4g.medium, not publicly accessible.
- Step Functions: 0 RUNNING pipeline executions. The most recent service-rollback executions are still deploy 3's `rollback-*-20261124T0415..Z` (SUCCEEDED), so no rollback ran during this deployment.

## Rollback

None. The verification passed, so the rollback gate was not triggered. deploy-engineer ran no mutation other than deploy.sh.

## Live state versus Terraform state

The drift that deploy 3 left (services `:15` live, `:16` in state) is resolved. The services, the pipeline task definitions, the pipeline state machine and the pipeline config object are all as applied from this plan. The plan is now applied and stale. Any further change needs a new plan and approval.

## Evidence (this directory)

| File | sha256 |
|---|---|
| apply.log | 3bf366184ea9d8ca2f6a2482e076e228542de8a16cbb1adfd9f49828e32837e1 |
| deployed-images.json | 2cd02fdb3d4b3a923f6089e2f5be0906a5a760e44423857559b9d16db48e5c16 |
| deployment.json (result SUCCEEDED) | 1f2ea42b70d47bba374533345366ed4bf31bc0ed3d1b1cedb0ef7c2c6bc2336c |
| outputs.json | 317dcc4211aae68dc290fffe3fffb20ab28f75e8053dac2aedf43a2af0d089ea |
| pre-deploy-state.json | c3cf3e321347232f40bddb07c917c9f616be466a266831692a97c4cd5bb676f6 |
| prior-outputs.err (empty) | e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855 |
| smoke-test.json (72/72 PASS) | b1f26b14f8020526a204ad88f1c767052e89a448ae595b219fc97f351ebe8697 |
| deployment-report.md | this file |

## Notes

- The plan's replacement of `aws_s3_object.pipeline_config` deleted the previous config object key `config/course/d6b42464.../scholarchain-config.yaml` (`Destruction complete` in apply.log). This was an approved plan action. Whether the bucket keeps a noncurrent version of that key was not checked.
- The deploy cost is negligible and within the USD 20 bound: 9 task definition revisions, 1 S3 object, 1 ECR image, and the replacement of the 5 running tasks at the same size and count. No new billable capacity.
- Two guard refusals occurred during read-only inspection, and neither was retried as a variant. First, an aws-mcp script that used the builtin `ord` was refused (not an allowlisted builtin). Second, a Bash command that used a shell variable as a file-path argument was refused, and was rerun with literal paths as the work order requires. No mutation was involved.
