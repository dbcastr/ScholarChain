# Deployment report: 20261119T013909Z-539dba9b5dc2 (Phase 14 deploy 3 of the services, course)

Author: deploy-engineer. **Result: FAILED (deploy.sh exit 61; deployment.json result `ROLLBACK_FAILED`).**

**What happened**
- The approved plan was applied.
- Every running task runs revision :11 on the approved image digest.
- The smoke test failed 4 of its 70 checks, all from one cause: the bounded researcher query abstained (`OUTPUT_INVALID` at answer-synthesis; the retry was skipped because the deadline would be exceeded).
- deploy.sh then ran the rollback gate. The automatic rollback failed on its first service, query-api. The service-rollback state machine's IAM role is not allowed `iam:PassRole` on the ECS execution role, so ECS refused `UpdateService` with AccessDenied.
- rollback.sh stopped at that failure. No service was changed, and no manual mutation followed.

**Current state**
- All six services remain on revision :11 (539dba9), in a steady state, consistent with Terraform state. There is no drift, because the rollback made no change.
- The four API services are healthy, and all 13 alarms are OK.

No secret value, API key, or allowed client CIDR appears in this report or in the evidence files. A scan found 0 IPv4 literals in apply.log, outputs.json, deployed-images.json, deployment.json, pre-deploy-state.json and smoke-test.json.

## Preflight (law 2): all items matched the approval record

| Item | Observed | Approval record docs/agent-runs/phase-14/plan-approval-12.md |
|---|---|---|
| Working tree | `git status --porcelain` empty before deploy; deploy.sh gate 1 passed | clean tree required |
| HEAD | cf5421220e2402144bf90f39b4a8b3b97e0db2a3, child of 539dba9. `git diff --name-only 539dba9 HEAD` lists only the approval record, and deploy.sh gate 4 confirmed it | - |
| Approved commit | plan metadata git_sha and image_tag 539dba9b5dc25ab2d97ce0fdd0fca134a8c749c4 | git_sha 539dba9b5dc25ab2d97ce0fdd0fca134a8c749c4 |
| Plan checksum | sha256(plan.tfplan) = 31a816ed1eeb1f519b1dc7e6eb7ac86a81368293f226d39edf4c41dd0621b644 (also in metadata.json and plan.sha256) | plan_sha256 31a816ed... (same) |
| Plan | infra/terraform/.terraform/plans/course/20261119T005941Z-defaults: S3 backend, variant defaults, tree_dirty false, placeholder_email false, placeholder_ingress_cidrs false, Terraform 1.17.1, AWS provider 6.72.0, var file infra/terraform/environments/course.tfvars. summary.json: 0 stateful actions, 0 high-cost creations, 2 IAM updates (pipeline_operator, pipeline_states) | - |
| Account | 577638354140 (deploy.sh gate 5: the caller account equals the approved account and is in allowed_account_ids) | 577638354140 |
| Region | us-east-1 | us-east-1 |
| Environment | course | course |
| Cost bound | USD 20 | cost_bound_usd 20, approved_by Daniel |
| Local image | scholarchain-services:539dba9..., image ID sha256:f760138a7900f3bfe4824bbf79bb65a535f369034572b396c33cb5f572ead346 | (work order) |
| Smoke inputs | SCHOLARCHAIN_SMOKE_API_KEY present (value not printed); base URL https://api.scholarchaindcast24.click from the plan's api_base_url | - |
| Client CIDR | TF_VAR_ingress_allowed_cidrs: 1 CIDR block, equal to the plan's (values not printed) | - |

## Execution

1. `scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261119T005941Z-defaults --approval-record docs/agent-runs/phase-14/plan-approval-12.md` started at 2026-11-19T01:39:09Z and exited 61 at about 01:43:54Z.
   - **Pre-deployment state (rollback target):** previous image tag 77bd7d22837614845f4d8f7df1d598ab68584bc6. The six services were on revision :10.
   - **Image push:** scholarchain-services:539dba9... went to ECR with digest sha256:f760138a7900f3bfe4824bbf79bb65a535f369034572b396c33cb5f572ead346, equal to the local image ID.
   - **Apply:** `Apply complete! Resources: 10 added, 8 changed, 10 destroyed.`
     - Replaced: 9 task definitions (revision :10 to :11; skip_destroy keeps :10) and aws_s3_object.pipeline_config. The old key config/course/afacc652.../scholarchain-config.yaml was deleted, as the human accepted. The new key is config/course/fa43d143b0ed61a5696ed603ba17dbc3ccd1b60e3ff70c2d37dd490189a11d0f/scholarchain-config.yaml.
     - Modified: the 6 ECS services, aws_sfn_state_machine.pipeline and terraform_data.config_guards.
     - The plan said 10 to change. The two missing changes are aws_iam_role_policy.pipeline_operator and pipeline_states, which logged no modification. Inference, not re-checked this run: they were no-ops because the final documents equalled the live ones, as in deploys 10 and 11.
   - **Stabilization:** every service with desired > 0 reached a steady state within the 900 s per-service bound (ECS events: explain-api 01:41:55Z, evidence-api 01:42:02Z, query-api 01:42:17Z, jobs-api 01:42:25Z).
   - **Revisions:** deployed-images.json was written with no read errors.
   - **Smoke test:** smoke-test.sh exited 50 with 4 failures.
   - **Rollback gate:** deploy.sh set deployment.json to VERIFICATION_FAILED and ran `scripts/rollback.sh --env course --state-file .../pre-deploy-state.json --reason "deployment 20261119T013909Z-539dba9b5dc2 failed verification" --from-deploy 20261119T013909Z-539dba9b5dc2`. The rollback failed with exit 61, and deployment.json was set to ROLLBACK_FAILED. See the Rollback section.
2. Read-only inspection through aws-mcp `call_boto3`, after the deploy:
   - Step Functions DescribeExecution (`includedData` METADATA_ONLY). The full form and GetExecutionHistory were refused with KmsAccessDeniedException, because the state machine data is KMS-encrypted and the read-only principal has no kms:Decrypt.
   - CloudTrail LookupEvents (UpdateService, 01:43 to 01:50Z).
   - ECS DescribeServices and DescribeTaskDefinition.
   - IAM ListRolePolicies, ListAttachedRolePolicies and GetRolePolicy (scholarchain-course-service-rollback-states).
   - CloudWatch DescribeAlarms, ListMetrics and GetMetricData (AWS/Bedrock).
   - Logs DescribeLogGroups and FilterLogEvents.

## Deployed revisions and image digests

Image: 577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services@sha256:f760138a7900f3bfe4824bbf79bb65a535f369034572b396c33cb5f572ead346, tag 539dba9b5dc25ab2d97ce0fdd0fca134a8c749c4. Scan COMPLETE: CRITICAL 0, HIGH 4, MEDIUM 12, LOW 6.

Task definitions: revision 11 of scholarchain-course-{evidence-api, explain-api, graph-api, jobs-api, query-api, query-worker, pipeline-embed-enqueue, pipeline-embed-work, pipeline-storage-loader}, all on services:539dba9.... Revision 10 (services:77bd7d2...) is retained.

| Service | Desired / running | Task definition (DescribeServices after the failed rollback) | Rollout | Running task | Running task image digest |
|---|---|---|---|---|---|
| query-api | 1 / 1 | scholarchain-course-query-api:11 | COMPLETED | f03ad63b6a804ea49bfda06c9b782cea | sha256:f760138a... |
| jobs-api | 1 / 1 | scholarchain-course-jobs-api:11 | COMPLETED | fd37ec67dbbe41a5b294159ca0d2198b | sha256:f760138a... |
| evidence-api | 1 / 1 | scholarchain-course-evidence-api:11 | COMPLETED | 818cfa4cff794d1e8efac9bf1dfc3c5e | sha256:f760138a... |
| explain-api | 1 / 1 | scholarchain-course-explain-api:11 | COMPLETED | 477a9ae84b9841ab8f991908bb57d215 | sha256:f760138a... |
| graph-api | 0 / 0 (by design: Neptune off) | scholarchain-course-graph-api:11 | COMPLETED | - | - |
| query-worker | 0 / 0 (by design) | scholarchain-course-query-worker:11 | COMPLETED | - | - |

Each service has a single PRIMARY deployment. The deployed image digest equals the pushed 539dba9 digest on every running task.

## Startup warm-up (CloudWatch Logs, /scholarchain/course/ecs/<service>)

| Service / task | Event | Time (UTC) | elapsedMs (budget 20000) | Steps |
|---|---|---|---|---|
| query-api f03ad63b... | warmup_completed | 01:40:00Z | 798 | query-audit-store, query-session-store, job-ledger, idempotency-store, job-queue: all OK |
| explain-api 477a9ae8... | warmup_completed | 01:40:09Z | 4906 | query-audit-store, query-session-store, evidence-store: all OK |
| evidence-api 818cfa4c... | warmup_completed | 01:40:10Z | 3593 | evidence-store, query-audit-store: all OK |
| jobs-api fd37ec67... | warmup_completed | 01:40:27Z | 4795 | job-ledger, query-audit-store, query-session-store: all OK |

No warmup_failed line was found between 01:39Z and 02:30Z.

## Smoke test (smoke-test-v4, checkedAt 2026-11-19T01:43:36Z): 70 checks, 66 PASS, 4 FAIL

- PASS:
  - R1, R2 and R2:scan.
  - R3: 9 of 9 task definitions on 539dba9.
  - R4: 4 services 1/1 on :11, rollout COMPLETED; graph-api and query-worker desired 0.
  - S1 to S6: 8 DynamoDB tables ACTIVE with PITR, 8 buckets with public access blocked, 5 vector indexes at dimension 1024, 4 queues, both state machines ACTIVE.
  - H3: 4 ALB target groups healthy.
  - H1 (401), H2 (404).
  - X1: plan graphLimit 5, vectorLimit 5, maxPathDepth 6, window 2015 to 2026, within the configured 100/50/6.
  - I1: replay, same queryId and answer hash.
  - I2 (409 IDEMPOTENCY_CONFLICT), ERR (400 INVALID_REQUEST).
  - H4 for query-api, jobs-api and explain-api.
- FAIL:
  - Q1: 200 COMPLETED, abstained true.
  - Q2: 0 claims.
  - E1: no cited evidence to fetch.
  - H4 evidence-api: not exercised, because E1 had nothing to fetch.

The smoke query was "Who are the top 5 researchers with the most distinct coauthors between 2015 and 2026?" (SYNC, timeoutMs 20000, window 2015 to 2026, top 5):

| Field | Value |
|---|---|
| queryId | qry-cf00dc3a-2c8b-4db9-bf37-fe7f4c01f639 |
| Abstained | yes |
| Claim count | 0 |
| Cited evidence IDs | 0 (none to cite, so no example). Evidence bundle bundle-d13c977d3dc6d81428105c77a592c04b043189c3c388b026d57303d470ac9cf4 |
| Claim verification statuses | none (no claims) |
| answerHash | sha256:126746a11d6323e5e90d81deb28f2d8a71c0d4243254df29f7f432812dd3e078 |
| http.abstentions[] Q1 | reasonCodes SYNTHESIS_FAILED, DEADLINE_EXCEEDED, OUTPUT_INVALID. summaryReasonCodes SYNTHESIS_FAILED, DEADLINE_EXCEEDED. summaryStopReasons [] (empty). explainIssues answer-synthesis:OUTPUT_INVALID. explainModelAttempts [attempt 1, INVALID_OUTPUT, outputTokens 1051]. configuredMaxOutputTokens 2048 |
| http.abstentions[] I1 | the same queryId (replay): SYNTHESIS_FAILED, DEADLINE_EXCEEDED; explain not read |
| query_abstained log | query-api, task f03ad63b..., 01:43:33Z: abstentionReason OUTPUT_INVALID, abstentionStage answer-synthesis, modelAttempts 1, modelStopReason end_turn, outputTokens 1051, maxOutputTokens 2048, retriesStoppedByDeadline true |

Bedrock, AWS/Bedrock, ModelId us.anthropic.claude-haiku-4-5-20251001-v1:0, 1-minute periods from 01:38 to 01:50Z:
- One invocation, in the 01:43 minute.
- OutputTokenCount 1051, InputTokenCount 4776, InvocationLatency 6590 ms.
- No client-error, server-error or throttle datapoints. global.anthropic.claude-haiku-4-5 had no datapoints in the window.

Reading (observation, not a fix):
- The deploy 2 cause, truncation at 2048 tokens, did not recur: the model stopped with end_turn at 1051 tokens.
- The output then failed schema or verification validation (OUTPUT_INVALID).
- The one-shot retry was skipped because the remaining time of the 20000 ms request deadline was judged insufficient.
- Q1 still fails.

## Health and alarms (DescribeAlarms after the rollback attempt)

All 13 alarms are OK; 0 are in ALARM:
- api-5xx
- 2 DynamoDB throttle alarms
- 2 DLQ alarms
- 5 unhealthy-target alarms
- pipeline-failed
- query-job-backlog-age
- service-startup-failures

The ALB targets of the four API services are healthy (H3).

## Rollback

1. **Gates passed.** deploy.sh's rollback gate ran rollback.sh --from-deploy. Its authorization, account and Region, and target revision gates passed. The targets were revision :10 for all six services, taken from pre-deploy-state.json.
2. **First service failed.** rollback.sh started the service-rollback state machine for its first service, query-api (target scholarchain-course-query-api:10). The execution arn:aws:states:us-east-1:577638354140:execution:scholarchain-course-service-rollback:rollback-query-api-20261119T014347Z ran from 01:43:49.523Z to 01:43:50.010Z and ended **FAILED**. It is REDRIVABLE; it was not redriven. DescribeExecution with METADATA_ONLY carries no error or cause, and the execution history is KMS-encrypted beyond the read-only principal.
3. **Cause (CloudTrail).** The UpdateService event at 01:43:49Z from role scholarchain-course-service-rollback-states has errorCode `AccessDenied`. Its message: "... is not authorized to perform: iam:PassRole on resource: arn:aws:iam::577638354140:role/scholarchain-course-ecs-execution because no identity-based policy allows the iam:PassRole action".
4. **Policy confirmed.** The role's only policy is the inline `service-rollback`, with no attached policies. It allows `ecs:UpdateService`, limited to the course cluster and scholarchain-course-* task definitions, plus log delivery, X-Ray and KMS for the state machine. It grants no `iam:PassRole`, so the rollback path cannot switch a service to a task definition that has an execution role.
5. **rollback.sh stopped.** It stopped at the first failure (exit 61). No other service was attempted. deploy.sh recorded ROLLBACK_FAILED and exited 61 ("escalate to incident-responder").
6. **Nothing changed.** No service was modified: the denied call has no effect, and DescribeServices shows a single PRIMARY deployment on :11 for every service. deploy-engineer did not retry the rollback, redrive the execution, or make any manual mutation.
7. **Context.** S6 checks only that the service-rollback state machine is ACTIVE. Before this run there is no record in reports/deployments/ of an exercised service rollback, so this defect was latent.
8. **Rollback target behaviour.** Per the work order, the target :10 (77bd7d2) also abstains on the smoke query (deploy 2 evidence, reports/deployments/20261118T214058Z-77bd7d228376/).

## Cost

Within the approved USD 20:
- one ECR push;
- one Haiku synthesis call (4776 input and 1051 output tokens);
- the same running footprint as deploy 2 (4 Fargate tasks and the ALB), unchanged by this plan;
- no high-cost creations.

## Evidence files (untracked, for the human to commit)

reports/deployments/20261119T013909Z-539dba9b5dc2/:

| File | sha256 |
|---|---|
| apply.log | 3325fb70781a7e7debd587e7a5a03db90ad0516b66e1abdd46cbb1239fe3ed6b |
| deployed-images.json | 6a8572173d7c77113333afa5ad871c8388760ee08b8e4a1addf65fae1f1c2034 |
| deployment.json | 65c21b165490da2c166c8a2ae2cc8b652374e8707b5028ba844e7ce65edb52a3 |
| outputs.json | 59a74ec06b10ea8c3eb015c59c9d12a3dc2f1b544acc134f650b46e40ba90114 |
| pre-deploy-state.json | e5337f48273e1d1bebfe44db6ce7ef0332a718ed258a603a872bbbb7bb515a1d |
| smoke-test.json | ffbd3051373cc9cddaf572c0e7b383a4c13ae2a671cb15d865bf57cd56f606bc |
| prior-outputs.err | empty |
| deployment-report.md | this file |

The release record is reports/releases/20261119T013909Z-539dba9b5dc2.md.

## Routing (for the orchestrator; deploy-engineer fixes none of these)

| Item | Owner |
|---|---|
| Rollback IAM defect: scholarchain-course-service-rollback-states lacks `iam:PassRole` on the ECS execution role (and on the task roles, which UpdateService also passes), presumably limited by `iam:PassedToService` ecs-tasks.amazonaws.com. This is a security change: code review and human approval are needed before apply. A smoke or test check that exercises the rollback permission (beyond ACTIVE) would have caught it | infra-engineer |
| Synthesis output fails validation (OUTPUT_INVALID at 1051 tokens, end_turn), and the retry is skipped under the 20000 ms deadline | rag-engineer (prompt, output schema, verification); deadline and retry budget per the owning module or configuration owner |
| Disposition of the live state: keep :11 (abstains like :10), or roll back to :10 once rollback works. A rollback outside this deployment's own gate belongs to incident-responder, with human approval | human architect; incident-responder |
