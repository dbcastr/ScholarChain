# Deployment report: 20261119T062510Z-eff5f23a9e4b (Phase 14 deploy 14, course; services deploy 5)

Author: deploy-engineer. **Result: SUCCEEDED (deploy.sh exit 0; deployment.json result `SUCCEEDED`). Smoke test 70/70 PASS. No rollback.**

**What happened**
- deploy.sh applied the approved plan 87eadac4...: `Apply complete! Resources: 10 added, 8 changed, 10 destroyed.`
- Every running task runs revision :13 on the pushed eff5f23 image digest sha256:a7e5239269e1fb18cf4c8d69ac521e01a4ecd688bb156abac502d3f7a2d5f99b. That digest equals the local image ID named in the work order.
- Every :13 task logged warmup_completed.
- The bounded smoke query did **not** abstain. It returned 5 claims, and each claim cites evidence that is in the answer's evidence bundle. The evidence fetch (E1) returned 200 with provenance.
- This is the first deployment in Phase 14 where Q1, Q2 and E1 pass.
- One Haiku invocation in the smoke window, so no retry happened.
- All 13 alarms are OK.

**Current state**
- All six services are on revision :13 (eff5f23). Each has a single PRIMARY deployment with rollout COMPLETED and is in a steady state.
- The four API services are 1/1. graph-api and query-worker are 0/0 by design (Neptune off).
- Terraform state and the live services now agree: both reference :13. This resolves the :12-versus-:11 drift left by deploy 4's rollback.

No secret value, API key, or allowed client CIDR appears in this report or in the evidence files. A scan found 0 IPv4 literals in apply.log, outputs.json, deployed-images.json, deployment.json, pre-deploy-state.json, smoke-test.json and prior-outputs.err. Log excerpts were read with IPv4 masking.

## Preflight (law 2): all items matched the approval record

| Item | Observed | Approval record docs/agent-runs/phase-14/plan-approval-14.md |
|---|---|---|
| Working tree | `git status --porcelain` empty before deploy; deploy.sh gate 1 passed | clean tree required |
| HEAD | 5a8f3d785038d0e05b0ad23bb0aebead66cad049, child of eff5f23. `git diff --stat eff5f23 HEAD` lists only the approval record (7 insertions). deploy.sh gate 4 passed | - |
| Approved commit | plan metadata git_sha and image_tag eff5f23a9e4bf759970661794b12bcae5064be86 | git_sha eff5f23a9e4bf759970661794b12bcae5064be86 |
| Plan checksum | `sha256sum plan.tfplan` = 87eadac4dfdb73f9ec5eabf82db745c268d886d175de9ab1e2db012d96a7b42c. The same value is in metadata.json, and deploy.sh gate 3 passed | plan_sha256 87eadac4... (same) |
| Plan | infra/terraform/.terraform/plans/course/20261119T062028Z-defaults<br>- S3 backend, variant defaults, tree_dirty false, placeholder_email false, placeholder_ingress_cidrs false.<br>- Terraform 1.17.1, AWS provider 6.72.0, var file infra/terraform/environments/course.tfvars.<br>- Metadata counts: 0 add, 11 change, 0 destroy, 10 replace (plan.txt: "Plan: 10 to add, 11 to change, 10 to destroy.").<br>- summary.json: 0 stateful actions, 0 high-cost creations, 3 IAM updates (pipeline_operator, pipeline_states, service_rollback_states) | - |
| Account | 577638354140. deploy.sh gate 5: the caller account equals the approved account and is in allowed_account_ids | 577638354140 |
| Region | us-east-1 | us-east-1 |
| Environment | course | course |
| Cost bound | USD 20 | cost_bound_usd 20, approved_by Daniel |
| Local image | scholarchain-services:eff5f23..., image ID sha256:a7e5239269e1fb18cf4c8d69ac521e01a4ecd688bb156abac502d3f7a2d5f99b, per the work order. The ECR push reported the same digest. Package manifest target/package/20261119T061910Z-eff5f23a9e4b exists | - |

## Execution

1. `scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261119T062028Z-defaults --approval-record docs/agent-runs/phase-14/plan-approval-14.md`
   - Started 2026-11-19T06:25:10Z. Exited 0 at 06:29:29Z (deployment.json recordedAt).
   - **Gates 1 to 5** all passed.
   - **Pre-deployment state (rollback target):** the six services were on revision :11. pre-deploy-state.json previousImageTag is f54ce9e35303.... That value comes from the Terraform outputs at the time, which still described deploy 4's :12. The live services ran :11 / 539dba9 after deploy 4's rollback. The recorded per-service rollback targets are the :11 ARNs.
   - **Image push:** went to ECR. Pushed digest sha256:a7e5239269e1fb18cf4c8d69ac521e01a4ecd688bb156abac502d3f7a2d5f99b.
   - **Apply:** `Apply complete! Resources: 10 added, 8 changed, 10 destroyed.`
     - Replaced: the 9 task definitions (:12 to :13; skip_destroy keeps old revisions).
     - Replaced: aws_s3_object.pipeline_config. The new key is config/course/bf5e14fa0c281ca62f9611835bf879be02e1ac2f3cc633b4bbf9092c9c6d2001/scholarchain-config.yaml, and the old fa43d143 object was destroyed as planned.
     - Modified: terraform_data.config_guards, the 6 ECS services and aws_sfn_state_machine.pipeline.
     - The plan said 11 to change, but only 8 changed. The missing three are the IAM role policies pipeline_operator, pipeline_states and service_rollback_states, which appear nowhere in apply.log. Inference, not re-checked: they were no-ops at apply time because the rendered documents equalled the live ones, as in deploys 10 to 13.
   - **Stabilization:** deploy.sh's per-service `ecs wait services-stable`, bounded at 900 s per service, completed with no timeout warning. Steady-state times:
     - graph-api 06:26:01Z
     - query-worker 06:27:02Z
     - query-api 06:27:59Z
     - jobs-api 06:28:00Z
     - evidence-api 06:28:08Z
     - explain-api 06:28:13Z
   - **Revisions:** deployed-images.json was written with `errors: []`.
   - **Smoke test:** smoke-test.sh passed, 0 failures (checkedAt 06:29:29Z). The rollback gate was not triggered.
2. One read-only aws-mcp `aws___run_script` inspection after the deploy. All calls succeeded:
   - ECS DescribeServices, ListTasks and DescribeTasks.
   - Logs FilterLogEvents, two calls per API service (warm-up from 06:25Z, smoke window 06:28:50Z to 06:30:30Z).
   - CloudWatch DescribeAlarms.
   - CloudWatch GetMetricData (AWS/Bedrock).
   - The tool flagged the windowed FilterLogEvents results as possibly partial, because a nextToken was returned. Each window returned 15 to 18 events, consistent with the health-check cadence. Inference: the token is a FilterLogEvents interleaving artifact, not missing smoke events.

## Deployed revisions and image digests

Image: 577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services@sha256:a7e5239269e1fb18cf4c8d69ac521e01a4ecd688bb156abac502d3f7a2d5f99b, tag eff5f23a9e4bf759970661794b12bcae5064be86. Media type OCI image manifest, linux/amd64. Scan COMPLETE: CRITICAL 0, HIGH 4, MEDIUM 12, LOW 6.

Task definitions: revision 13 of scholarchain-course-{evidence-api, explain-api, graph-api, jobs-api, query-api, query-worker, pipeline-embed-enqueue, pipeline-embed-work, pipeline-storage-loader}, all ACTIVE on services:eff5f23....

From deployed-images.json and DescribeTasks (re-read after the smoke test):

| Service | Desired / running | Primary task definition | Rollout | Running task | Started (UTC) | Running task image digest |
|---|---|---|---|---|---|---|
| query-api | 1 / 1 | scholarchain-course-query-api:13 | COMPLETED | b2a30c031d02432fb2c08288994e3fa4 | 06:26:03Z | sha256:a7e52392... |
| jobs-api | 1 / 1 | scholarchain-course-jobs-api:13 | COMPLETED | 754e77ab16bf4196b979839c642b65b3 | 06:26:14Z | sha256:a7e52392... |
| evidence-api | 1 / 1 | scholarchain-course-evidence-api:13 | COMPLETED | 72d09f701b8d482e8a619d960fbb57c3 | 06:26:13Z | sha256:a7e52392... |
| explain-api | 1 / 1 | scholarchain-course-explain-api:13 | COMPLETED | 8c51a418b7714d2d80a5c2467617e2a4 | 06:26:31Z | sha256:a7e52392... |
| graph-api | 0 / 0 (by design: Neptune off) | scholarchain-course-graph-api:13 | COMPLETED | - | - | - |
| query-worker | 0 / 0 (by design) | scholarchain-course-query-worker:13 | COMPLETED | - | - | - |

- Every running task reports the pushed eff5f23 digest and is RUNNING.
- Each service has exactly one deployment (PRIMARY, failedTasks 0).
- ECS task healthStatus is UNKNOWN because no container health check is defined, as before. Health is shown by ALB target health (H3) and readiness (H4).

## Startup warm-up (CloudWatch Logs, /scholarchain/course/ecs/<service>)

| Service / task | Revision | Event | elapsedMs (budget 20000) | Steps |
|---|---|---|---|---|
| query-api b2a30c03... | :13 | warmup_completed | 677 | query-audit-store, query-session-store, job-ledger, idempotency-store, job-queue: all OK |
| jobs-api 754e77ab... | :13 | warmup_completed | 3501 | job-ledger, query-audit-store, query-session-store: all OK |
| evidence-api 72d09f70... | :13 | warmup_completed | 4492 | evidence-store, query-audit-store: all OK |
| explain-api 8c51a418... | :13 | warmup_completed | 4295 | query-audit-store, query-session-store, evidence-store: all OK |

No warmup_failed line was found between 06:25Z and 06:45Z.

## Smoke test (smoke-test-v4, checkedAt 2026-11-19T06:29:29Z): 70 checks, 70 PASS, 0 FAIL

All checks passed:
- **R1, R2, R2:scan:** tag eff5f23 in ECR, scan COMPLETE with 0 critical findings.
- **R3:** 9 of 9 task definitions on eff5f23.
- **R4:** 4 services 1/1 on :13 with rollout COMPLETED. graph-api and query-worker are desired 0.
- **S1 to S6:**
  - 8 DynamoDB tables ACTIVE with PITR;
  - 8 buckets with all four public-access blocks on;
  - 5 vector indexes at dimension 1024;
  - 4 queues reachable;
  - the pipeline and service-rollback state machines ACTIVE.
- **H3:** the 4 ALB target groups are healthy.
- **H1:** 401 unauthenticated. **H2:** 404 for an unknown job.
- **Q1:** 200 COMPLETED, abstained false.
- **Q2:** 5 claims, 5 citing evidence; no cited ID is missing from evidenceIds.
- **E1:** GET /v1/evidence/ev-a81ba1d64f72...?bundleId=bundle-81f13703448e... returned 200, evidence-response-v1 with provenance.
- **X1:** explain returned 200. The executed plan was graphLimit 5, vectorLimit 5, maxPathDepth 6, window 2015 to 2026, within the configured 100/50/6.
- **I1:** replay returned 200 with Idempotent-Replayed true, the same queryId and the same answer hash.
- **I2:** 409 IDEMPOTENCY_CONFLICT.
- **ERR:** 400 INVALID_REQUEST.
- **H4:** query-api 200, jobs-api 404, evidence-api 200, explain-api 200.

The smoke query was "Who are the top 5 researchers with the most distinct coauthors between 2015 and 2026?":
- Mode SYNC, timeoutMs 25000 (read from config), window 2015 to 2026, top 5.
- Idempotency key smoke-eff5f23a9e4b-20261119T062909Z-3402693.

| Field | Value |
|---|---|
| queryId | qry-87aa294e-fd9e-4a6d-8dca-66898654e36c |
| Abstained | **no** (http.abstentions is empty) |
| Claim count | 5 |
| Claims citing evidence | 5 of 5. Every cited ID is in the answer's evidenceIds |
| Cited evidence ID count | Not recorded. smoke-test.json keeps claim counts only, not the number of distinct cited IDs |
| Example evidence ID | ev-a81ba1d64f72b862f3ca6de3ce821dd7c28ca08038d1792bb3a7d779f9352a33 (the one E1 fetched) |
| Evidence bundle | bundle-81f13703448eaa85c73b6e84048b46d51aa847429acff89e97790d979bd9c1fd |
| Per-claim verification status | **Not observable to deploy-engineer.** smoke-test.json does not record verificationStatus. The query logs contain request lines only. The query-session table is KMS-encrypted beyond the read-only principal (as in deploy 4). smoke-test.sh picks E1's evidence from a VERIFIED claim when one exists, otherwise from the first citing claim, so E1 does not prove that any claim was VERIFIED |
| Example claim text | **Not observable.** smoke-test.json does not keep claim texts, and deploy-engineer did not call the API outside the approved script |
| Evidence fetch (E1) | PASS, 200 with provenance (evidence-api latency 1105 ms) |
| answerHash | sha256:9d675511fcd1bf614f37b8dc3b45a1a6243072da248fb6203a3d3cac4f6965c6 |
| Request latency | POST /v1/query 200 took 15798 ms, within the 21000 ms synchronous deadline. The replay took 472 ms. Explain took 1660 ms |
| Configuration | infra/config/scholarchain-config-course.yaml sha256 bf5e14fa0c281ca62f9611835bf879be02e1ac2f3cc633b4bbf9092c9c6d2001, maxTimeoutMs 45000 |

The window had no query_abstained log line, which is consistent with abstained false. The window had no `outputViolations`, ALIAS_RESEARCHER_ID or EXAMPLE_COPIED field in the query-api request logs. Explain issues were not recorded because the query did not abstain.

**Bedrock** (AWS/Bedrock, ModelId us.anthropic.claude-haiku-4-5-20251001-v1:0, 1-minute periods, 06:20Z to 06:45Z):
- **Invocations: 1**, in the 06:29 minute. So no synthesis retry happened.
- InputTokenCount 5785, OutputTokenCount 1339.
- InvocationLatency 11686 ms (maximum).
- InvocationClientErrors, InvocationServerErrors and InvocationThrottles had no datapoints.

Inference, not verified: the configured verification model is the same Haiku ID, and only one invocation was counted. So claim verification in this request made no separate Haiku call (deterministic verification), or such a call was not counted under this dimension.

## Health and alarms (DescribeAlarms after the smoke test)

All 13 scholarchain-course alarms are OK, and 0 are in ALARM. No alarm changed state during this deploy; the latest state update was 2026-11-18T21:45Z.
- api-5xx
- 2 DynamoDB throttle alarms
- 2 DLQ alarms
- 5 unhealthy-target alarms
- pipeline-failed
- query-job-backlog-age
- service-startup-failures

There are no composite alarms.

## Rollback

None. Verification passed, so deploy.sh did not run the rollback gate. If needed, the recorded rollback target in pre-deploy-state.json is revision :11 for all six services. **Any rollback of this release from now on belongs to incident-responder (`/rollback`).**

## Cost

Within the approved USD 20:
- one ECR push;
- one Haiku synthesis call (5785 input and 1339 output tokens);
- one short ECS rollout of 4 Fargate tasks;
- the unchanged running footprint (4 Fargate tasks, the ALB, NAT);
- no high-cost creations.

## Evidence files (untracked, for the human to commit)

reports/deployments/20261119T062510Z-eff5f23a9e4b/:

| File | sha256 |
|---|---|
| apply.log | 38138f3673b68077be935002e6ea3d481e9b9c60794b5082dafac56c2765124b |
| deployed-images.json | d85fdb721ef6054f180b53a771055d8a340d5ef06b0cfa1cbc5422e42e3d2bdb |
| deployment.json | 870e0650c4add3f145d8d69bd31ca2b022c500b2af4aa8787a98ac6c65f1d91e |
| outputs.json | f0eaea69e15099109fadaf357ab5d1099d457961c6294643447e4213c9055416 |
| pre-deploy-state.json | 9041bcc448e10f9383a6ac91d9763dfdbd9a2c1262002732b84dbf3d58445847 |
| smoke-test.json | 860f5d757a3b8e2c816f7ab32bd77e0b3eb686139d3dcdd74abaae0610489e62 |
| prior-outputs.err | empty (e3b0c442...) |
| deployment-report.md | this file |

The release record is reports/releases/20261119T062510Z-eff5f23a9e4b.md.

## Routing (for the orchestrator; deploy-engineer fixes none of these)

| Item | Owner |
|---|---|
| smoke-test.json does not record per-claim verificationStatus, the number of distinct cited evidence IDs, or claim texts. So whether the 5 claims were VERIFIED cannot be shown from deployment evidence. Optional: record per-claim verificationStatus and cited-ID counts (and, if wanted, claim texts that hold only IDs and numbers) | infra-engineer (scripts/smoke-test.sh) |
| The single Haiku call took 11.7 s, and the query took 15.8 s of the 21 s synchronous deadline. A retry would not fit if the first attempt failed. Observation only | rag-engineer / configuration owner, if it matters |
| pre-deploy-state.json previousImageTag reads the stale Terraform output (f54ce9e) rather than the live image (539dba9) after an out-of-band rollback. The per-service rollback ARNs (:11) are correct. Cosmetic | infra-engineer (scripts/deploy.sh) |
| Release acceptance of eff5f23 | human architect |
