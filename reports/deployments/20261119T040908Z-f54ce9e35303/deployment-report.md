# Deployment report: 20261119T040908Z-f54ce9e35303 (Phase 14 deploy 13, course; services deploy 4)

Author: deploy-engineer. **Result: FAILED verification, automatic rollback SUCCEEDED (deploy.sh exit 50; deployment.json result `ROLLED_BACK`).**

**What happened**
- The approved plan a7dcc529... was applied: `Apply complete! Resources: 9 added, 8 changed, 9 destroyed.`
- Every running task ran revision :12 on the pushed f54ce9e image digest. Every task logged warmup_completed.
- The smoke test failed 4 of its 70 checks, all from one cause: the bounded researcher query abstained again with `OUTPUT_INVALID` at answer-synthesis. The retry was skipped because the deadline would be exceeded.
- deploy.sh ran the rollback gate. All six service rollbacks through the service-rollback state machine SUCCEEDED. This is the first successful use of the repaired rollback role (repairs 32-33).
- rollback.sh then verified the restored revision: R4 PASS for all services on :11 / 539dba9.

**Current state**
- All six services run revision :11 (539dba9, digest sha256:f760138a...) in a steady state with a single PRIMARY deployment each. The four API services are 1/1.
- **Terraform state drifts.** It references the :12 task definitions, but the services run :11 (rollback.sh warning). Before a later deploy, a reviewed plan of a fixed commit is needed (plan.sh, human approval, deploy.sh).
- All 13 alarms are OK.
- The live behaviour is unchanged from before this deploy: :11 abstains on the smoke query as well (deploy 3 evidence).

No secret value, API key, or allowed client CIDR appears in this report or in the evidence files. A scan found 0 IPv4 literals in apply.log, outputs.json, deployed-images.json, deployment.json, pre-deploy-state.json and smoke-test.json. Log excerpts below were read with IPv4 masking.

## Preflight (law 2): all items matched the approval record

| Item | Observed | Approval record docs/agent-runs/phase-14/plan-approval-13.md |
|---|---|---|
| Working tree | `git status --porcelain` empty before deploy; deploy.sh gate 1 passed | clean tree required |
| HEAD | 3f1326eb14703d20cfbd25041db5bd79deca2ad5, child of f54ce9e. `git diff --stat f54ce9e HEAD` lists only the approval record (7 insertions). deploy.sh gate 4: "HEAD 3f1326eb... = approved commit f54ce9e... plus only the approval record" | - |
| Approved commit | plan metadata git_sha and image_tag f54ce9e35303f579c25b652c9753807de7be76ef | git_sha f54ce9e35303f579c25b652c9753807de7be76ef |
| Plan checksum | `sha256sum plan.tfplan` = a7dcc529b1d3f420e93878c74aedcf987934ec05ee3e7889480f5e4759c2178d (also in metadata.json and plan.sha256; deploy.sh gate 3 passed) | plan_sha256 a7dcc529... (same) |
| Plan | infra/terraform/.terraform/plans/course/20261119T040457Z-defaults: S3 backend, variant defaults, tree_dirty false, placeholder_email false, placeholder_ingress_cidrs false, Terraform 1.17.1, AWS provider 6.72.0, var file infra/terraform/environments/course.tfvars. Counts: 0 add, 10 change, 0 destroy, 9 replace. summary.json: 0 stateful actions, 0 high-cost creations, 3 IAM updates (pipeline_operator, pipeline_states, service_rollback_states) | - |
| Account | 577638354140 (deploy.sh gate 5: the caller account equals the approved account and is in allowed_account_ids) | 577638354140 |
| Region | us-east-1 | us-east-1 |
| Environment | course | course |
| Cost bound | USD 20 | cost_bound_usd 20, approved_by Daniel |
| Local image | scholarchain-services:f54ce9e..., image ID sha256:2b379543ed1b1f6cb49975b061e2001a15bc6853a903828f06e6c3ad21ba4aeb (`docker image inspect`) | (work order: same ID) |
| Smoke inputs | deploy.sh: "smoke-test inputs present (API key value not printed; base URL https://api.scholarchaindcast24.click from the plan)" | - |
| Client CIDR | deploy.sh: TF_VAR_ingress_allowed_cidrs has 1 CIDR block, equal to the plan's (values not printed) | - |

## Execution

1. `scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261119T040457Z-defaults --approval-record docs/agent-runs/phase-14/plan-approval-13.md` started at 2026-11-19T04:09:08Z and exited 50 at about 04:17:01Z (deployment.json recordedAt).
   - **Pre-deployment state (rollback target):** previous image tag 539dba9b5dc25ab2d97ce0fdd0fca134a8c749c4. The six services were on revision :11.
   - **Image push:** scholarchain-services:f54ce9e... went to ECR with digest sha256:2b379543ed1b1f6cb49975b061e2001a15bc6853a903828f06e6c3ad21ba4aeb, equal to the local image ID.
   - **Apply:** `Apply complete! Resources: 9 added, 8 changed, 9 destroyed.`
     - Replaced: 9 task definitions (revision :11 to :12; skip_destroy keeps :11).
     - Modified: aws_iam_role_policy.service_rollback_states, the 6 ECS services and aws_sfn_state_machine.pipeline.
     - The plan said 10 to change. The two missing changes are aws_iam_role_policy.pipeline_operator and pipeline_states: their policy documents were read, but no modification was logged. Inference, not re-checked: they were no-ops because the final documents equalled the live ones, as in deploys 10 to 12.
   - **Stabilization:** deploy.sh's per-service `ecs wait services-stable` (bounded at 900 s per service) completed with no timeout warning. The :12 tasks logged warmup_completed between 04:10:01Z and 04:10:19Z; graph-api and query-worker reached a steady state at 04:10:04Z and 04:10:54Z.
   - **Revisions:** deployed-images.json was written with no read errors.
   - **Smoke test:** smoke-test.sh exited 50 with 4 failures (checkedAt 04:13:26Z).
   - **Rollback gate:** deploy.sh ran rollback.sh (`--from-deploy 20261119T040908Z-f54ce9e35303`, reason "deployment 20261119T040908Z-f54ce9e35303 failed verification"). The rollback passed (see Rollback), and deploy.sh recorded ROLLED_BACK and exited 50.
2. Read-only inspection through aws-mcp `call_boto3`, after the deploy:
   - ECS DescribeServices, ListTasks and DescribeTasks.
   - Step Functions ListExecutions (service-rollback state machine).
   - CloudTrail LookupEvents (UpdateService, 04:09 to 04:30Z).
   - CloudWatch DescribeAlarms and GetMetricData (AWS/Bedrock).
   - Logs FilterLogEvents (query-api, explain-api, evidence-api, jobs-api).
   - DynamoDB DescribeTable. A DynamoDB Query of the query-session table for the smoke queryId was refused with KMS AccessDenied, because the table is KMS-encrypted and the read-only principal has no kms:Decrypt. So the detailed OUTPUT_INVALID reason could not be read.
   - One aws-mcp script was refused by the guard before it ran, because I used `json` without `import json`. I added the import and resubmitted with the same read-only operations.

## Deployed revisions and image digests (before the rollback)

Image: 577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services@sha256:2b379543ed1b1f6cb49975b061e2001a15bc6853a903828f06e6c3ad21ba4aeb, tag f54ce9e35303f579c25b652c9753807de7be76ef. Scan COMPLETE: CRITICAL 0, HIGH 4, MEDIUM 12, LOW 6.

Task definitions: revision 12 of scholarchain-course-{evidence-api, explain-api, graph-api, jobs-api, query-api, query-worker, pipeline-embed-enqueue, pipeline-embed-work, pipeline-storage-loader}, all ACTIVE on services:f54ce9e.... Revision 11 (services:539dba9...) is retained.

From deployed-images.json and smoke R4:

| Service | Desired / running | Primary task definition | Rollout | Running task | Running task image digest |
|---|---|---|---|---|---|
| query-api | 1 / 1 | scholarchain-course-query-api:12 | COMPLETED | fcbaa4fc09ac4c10b9545a4d806ac844 | sha256:2b379543... |
| jobs-api | 1 / 1 | scholarchain-course-jobs-api:12 | COMPLETED | 718000f5938d41b28b63276f06eb80c3 | sha256:2b379543... |
| evidence-api | 1 / 1 | scholarchain-course-evidence-api:12 | COMPLETED | 7340451e827f4bdb883d9c7f6d35d55b | sha256:2b379543... |
| explain-api | 1 / 1 | scholarchain-course-explain-api:12 | COMPLETED | 27da6a07181a4fb6b541fd86109dd553 | sha256:2b379543... |
| graph-api | 0 / 0 (by design: Neptune off) | scholarchain-course-graph-api:12 | COMPLETED | - | - |
| query-worker | 0 / 0 (by design) | scholarchain-course-query-worker:12 | COMPLETED | - | - |

The deployed image digest equalled the pushed f54ce9e digest on every running task.

## Startup warm-up (CloudWatch Logs, /scholarchain/course/ecs/<service>)

| Service / task | Revision | Event | Time (UTC) | elapsedMs (budget 20000) | Steps |
|---|---|---|---|---|---|
| query-api fcbaa4fc... | :12 | warmup_completed | 04:10:01Z | 665 | query-audit-store, query-session-store, job-ledger, idempotency-store, job-queue: all OK |
| explain-api 27da6a07... | :12 | warmup_completed | 04:10:02Z | 2798 | query-audit-store, query-session-store, evidence-store: all OK |
| evidence-api 7340451e... | :12 | warmup_completed | 04:10:17Z | 4199 | evidence-store, query-audit-store: all OK |
| jobs-api 718000f5... | :12 | warmup_completed | 04:10:19Z | 4694 | job-ledger, query-audit-store, query-session-store: all OK |
| query-api 58423477... | :11 (after rollback) | warmup_completed | 04:14:40Z | 614 | all OK |
| evidence-api f18f82d7... | :11 (after rollback) | warmup_completed | 04:14:38Z | 3798 | all OK |
| explain-api 8044b798... | :11 (after rollback) | warmup_completed | 04:14:56Z | 5002 | all OK |
| jobs-api 0e84bcd2... | :11 (after rollback) | warmup_completed | 04:15:02Z | 4997 | all OK |

No warmup_failed line was found between 04:09Z and 04:30Z.

## Smoke test (smoke-test-v4, checkedAt 2026-11-19T04:13:26Z): 70 checks, 66 PASS, 4 FAIL

- PASS:
  - R1, R2 and R2:scan.
  - R3: 9 of 9 task definitions on f54ce9e.
  - R4: 4 services 1/1 on :12, rollout COMPLETED; graph-api and query-worker desired 0.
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

The smoke query was "Who are the top 5 researchers with the most distinct coauthors between 2015 and 2026?" (SYNC, timeoutMs 20000, window 2015 to 2026, top 5, idempotency key smoke-f54ce9e35303-20261119T041312Z-2918363):

| Field | Value |
|---|---|
| queryId | qry-be422860-0573-4628-95b8-0b4c60829d15 |
| Abstained | yes |
| Claim count | 0 |
| Cited evidence IDs | 0 (none to cite, so no example). Evidence bundle bundle-aa1a34f30353061757631a3873ce6a321733f7678477905e0733d16209fec26f |
| Claim verification statuses | none (no claims) |
| Evidence fetch (E1) | FAIL: nothing to fetch |
| answerHash | sha256:d23c82eaf0714d0c9f93b7cdaecbf6c3dd207892460e16ab9db4ec822037a9df |
| http.abstentions[] Q1 | reasonCodes SYNTHESIS_FAILED, DEADLINE_EXCEEDED, OUTPUT_INVALID. summaryReasonCodes SYNTHESIS_FAILED, DEADLINE_EXCEEDED. summaryStopReasons [] (empty). explainIssues answer-synthesis:OUTPUT_INVALID (the only issue; **no REPLY_* code**). explainModelAttempts [attempt 1, INVALID_OUTPUT, outputTokens 1340]. configuredMaxOutputTokens 2048 |
| http.abstentions[] I1 | the same queryId (replay): SYNTHESIS_FAILED, DEADLINE_EXCEEDED; explain not read |
| query_abstained log | query-api, task fcbaa4fc..., 04:13:24.391Z: abstentionReason OUTPUT_INVALID, abstentionStage answer-synthesis, modelAttempts 1, modelStopReason end_turn, outputTokens 1340, maxOutputTokens 2048, retriesStoppedByDeadline true. **No replyShape field** (seven fields only) |
| Request | POST /v1/query 200, latencyMs 10518 (04:13:24.491Z). The replay took 449 ms |

Bedrock, AWS/Bedrock, ModelId us.anthropic.claude-haiku-4-5-20251001-v1:0, 1-minute periods from 04:05 to 04:25Z:
- One invocation, in the 04:13 minute.
- OutputTokenCount 1340, InputTokenCount 4856, InvocationLatency 6807 ms (maximum).
- No client-error, server-error or throttle datapoints. global.anthropic.claude-haiku-4-5-20251001-v1:0 and the base model ID had no datapoints in the window.
- The reason is OUTPUT_INVALID, not MODEL_PERMANENT, so there is no Bedrock error class to quote.

Reading (observation and inference, not a fix):
- **Inference from the source at f54ce9e (modules/rag/.../Abstention.scala logFields, CollaborationWorkflow.scala recordReplyShapes):**
  - `replyShape` is logged only when the last reply was rejected for its outer shape.
  - A REPLY_* audit issue is recorded for every shape class other than a bare JSON object (REPLY_JSON_OBJECT).
  - Both are absent, so the reply most likely passed the outer-shape check as a bare JSON object. The deploy 3 cause (NOT_A_JSON_OBJECT) appears fixed.
  - OUTPUT_INVALID then came from a later validation step (output schema or claim checks). Which step, and why, could not be read: the explain issue carries only the code in smoke-test.json, and the audit table is KMS-encrypted beyond the read-only principal.
- The model stopped normally (end_turn) at 1340 of 2048 tokens.
- The one-shot retry was skipped (retriesStoppedByDeadline true). About 10.5 s of the 20000 ms request deadline had been used, and one call takes about 6.8 s.

## Health and alarms (DescribeAlarms after the rollback)

All 13 alarms are OK; 0 are in ALARM. No state change during this deploy (latest state update 2026-11-18T21:45Z):
- api-5xx
- 2 DynamoDB throttle alarms
- 2 DLQ alarms
- 5 unhealthy-target alarms
- pipeline-failed
- query-job-backlog-age
- service-startup-failures

The ALB targets of the four API services were healthy on :12 (H3). After the rollback, the :11 tasks passed rollback.sh's R4 check (1/1, rollout COMPLETED). The ECS task healthStatus is UNKNOWN, which means no container health check is defined, the same as before.

## Rollback

1. **Gates passed.** deploy.sh's rollback gate ran rollback.sh --from-deploy. These gates passed:
   - target families: every target is a revision of its own service's family;
   - authorization (automatic rollback of this failed deployment);
   - account and Region;
   - target revisions: :12 to :11 for all six services, taken from pre-deploy-state.json.
2. **All six executions SUCCEEDED.** The executions of arn:aws:states:us-east-1:577638354140:stateMachine:scholarchain-course-service-rollback:

   | Service | Execution | Start (UTC) | Stop (UTC) | Status | CloudTrail UpdateService (principal scholarchain-course-service-rollback-states) |
   |---|---|---|---|---|---|
   | query-api | rollback-query-api-20261119T041338Z | 04:13:40.039 | 04:13:40.879 | SUCCEEDED | 04:13:40Z, query-api:11, no error |
   | query-worker | rollback-query-worker-20261119T041344Z | 04:13:46.352 | 04:13:46.914 | SUCCEEDED | 04:13:46Z, query-worker:11, no error |
   | evidence-api | rollback-evidence-api-20261119T041351Z | 04:13:52.684 | 04:13:53.479 | SUCCEEDED | 04:13:53Z, evidence-api:11, no error |
   | explain-api | rollback-explain-api-20261119T041357Z | 04:13:59.017 | 04:13:59.943 | SUCCEEDED | 04:13:59Z, explain-api:11, no error |
   | jobs-api | rollback-jobs-api-20261119T041403Z | 04:14:05.312 | 04:14:06.253 | SUCCEEDED | 04:14:06Z, jobs-api:11, no error |
   | graph-api | rollback-graph-api-20261119T041410Z | 04:14:11.564 | 04:14:12.407 | SUCCEEDED | 04:14:12Z, graph-api:11, no error |

3. **Steady state.** ECS reports a steady state for each service: graph-api 04:14:58Z, query-worker 04:15:08Z, query-api 04:16:20Z, evidence-api 04:16:38Z, explain-api 04:16:50Z, jobs-api 04:16:56Z.
4. **Restored revision verified.** rollback.sh's revision check passed: "deployed revision 539dba9b5dc25ab2d97ce0fdd0fca134a8c749c4 verified in course". DescribeTasks afterwards shows 4 running tasks, all on :11, all with image digest sha256:f760138a7900f3bfe4824bbf79bb65a535f369034572b396c33cb5f572ead346 (tag 539dba9b5dc2): query-api 58423477..., evidence-api f18f82d7..., explain-api 8044b798..., jobs-api 0e84bcd2.... Each service has one PRIMARY deployment on :11.
5. **The rollback IAM repair works.** In deploy 3, the same path failed on iam:PassRole; this time UpdateService succeeded for all six services.
6. **Drift and limits.**
   - Terraform state still references the :12 task definitions (rollback.sh WARN). The pipeline task definitions (:12) and the state machine and IAM policy updates of this plan were applied and are not rolled back: rollback.sh rolls back ECS services only.
   - The pipeline state machine now references the :12 pipeline task definitions (inference from the plan: it was re-rendered with them; not re-checked).
   - No manual mutation, retry or redrive was done.

## Cost

Within the approved USD 20:
- one ECR push;
- one Haiku synthesis call (4856 input and 1340 output tokens);
- two short ECS rollouts of 4 Fargate tasks (deploy and rollback);
- the same running footprint as before (4 Fargate tasks and the ALB);
- no high-cost creations.

## Evidence files (untracked, for the human to commit)

reports/deployments/20261119T040908Z-f54ce9e35303/:

| File | sha256 |
|---|---|
| apply.log | 6e1a78767b898022203232c621d7676cfc2ed41c0475804af0a307cf9ee0204a |
| deployed-images.json | 33b3646b2b51efeb0f940f66c7688bfc7452afd260e34556be50368c2f2ab0ba |
| deployment.json | 9dcaf94b3afbe8626647e71d6aa63a62d5422189abb60817f9319b93c9b877de |
| outputs.json | e556862ab6c71c3e2899aaa6f65551cf526bd37958901e30959cc65cf409abab |
| pre-deploy-state.json | 4eab7cab24d845ca5e74db14791f02405e6df728cea99d3b5e4b42b429669040 |
| smoke-test.json | 172f2b3695f26ff05da1f104ec90b4e1c35857ab016414f024ab4f664e62f8af |
| prior-outputs.err | empty (e3b0c442...) |
| deployment-report.md | this file |

The release record is reports/releases/20261119T040908Z-f54ce9e35303.md.

## Routing (for the orchestrator; deploy-engineer fixes none of these)

| Item | Owner |
|---|---|
| Synthesis still abstains with OUTPUT_INVALID (end_turn, 1340 tokens), with no REPLY_* code, so the reply most likely passed the shape check and failed a later validation step. The specific failing validation is not visible to operators: neither the smoke output, the logs, nor the read-only principal shows it. A safe, code-only sub-reason in the explain issue or the log line (for example a schema-path or verifier code) would make the next diagnosis possible. The retry is still skipped under the 20000 ms deadline | rag-engineer (prompt, output schema, verification, diagnostics); deadline and retry budget per the owning module or configuration owner |
| Terraform drift: state references :12, services run :11. A later deploy needs a fresh reviewed plan of a fixed commit | infra-engineer (plan.sh), human architect (approval) |
| Optional: smoke-test.sh records only stage and code for explain issues. Recording the issue message, which holds codes and numbers only, would surface sub-reasons | infra-engineer |
| Disposition of the live state (:11, which abstains like :12) | human architect |
