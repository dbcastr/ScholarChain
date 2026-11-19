# Deployment report: 20261118T214058Z-77bd7d228376 (Phase 14 deploy 2 of the services, course)

Author: deploy-engineer. **Result: FAILED (deploy.sh exit 50, deployment.json result `VERIFICATION_FAILED_NO_ROLLBACK_TARGET`).**

The apply succeeded, and the services run the approved revision on the approved image digest. The smoke test failed 8 checks. On a diagnostic re-run 4 of them still failed, all from one cause: the bounded researcher query abstains. deploy.sh found no earlier service revision to roll back to, so no rollback was performed. The services stay up on revision 10.

No secret value, API key, or allowed client CIDR appears in this report or in the evidence files. A scan found 0 IPv4 literals in apply.log, outputs.json, deployed-images.json, smoke-test.json and smoke-rerun-1/smoke-test.json.

## Preflight (law 2): all items matched the approval record

| Item | Observed | Approval record docs/agent-runs/phase-14/plan-approval-11.md |
|---|---|---|
| Working tree | `git status --porcelain` empty before deploy; deploy.sh gate 1 passed | clean tree required |
| HEAD | d5a4c2f9032b72ffa6d642f325ece13b4a178071, child of 77bd7d2; `git diff --stat 77bd7d2 HEAD` = only the approval record (deploy.sh gate 4 confirmed) | - |
| Approved commit | plan metadata git_sha and image_tag 77bd7d22837614845f4d8f7df1d598ab68584bc6 | git_sha 77bd7d22837614845f4d8f7df1d598ab68584bc6 |
| Plan checksum | sha256(plan.tfplan) = 3cba909f72ca3f5b9f9a426c2c68130237e1d0405e899c2a2328088d98b3ba07 (also in metadata.json and plan.sha256) | plan_sha256 3cba909f... (same) |
| Plan | infra/terraform/.terraform/plans/course/20261118T213343Z-defaults; S3 backend, variant defaults, tree_dirty false, placeholder_email false, placeholder_ingress_cidrs false, Terraform 1.17.1, var file infra/terraform/environments/course.tfvars | - |
| Account | 577638354140 (deploy.sh gate 5: caller account = approved account, in allowed_account_ids) | 577638354140 |
| Region | us-east-1 | us-east-1 |
| Environment | course | course |
| Cost bound | USD 20 | cost_bound_usd 20, approved_by Daniel |
| Smoke inputs | SCHOLARCHAIN_SMOKE_API_KEY present (value not printed); base URL https://api.scholarchaindcast24.click from the plan's api_base_url | - |
| Client CIDR | TF_VAR_ingress_allowed_cidrs: 1 CIDR block, equal to the plan's (values not printed) | - |

## Execution

1. `scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261118T213343Z-defaults --approval-record docs/agent-runs/phase-14/plan-approval-11.md` started 2026-11-18T21:40:58Z and exited 50 at 21:47:24Z.
   - Pre-deployment state recorded: previous image tag 3d9675fc3812a48d7be17ced7dad9b0003ba7bb9, `services: {}`, because no service ran before this deployment.
   - Pushed scholarchain-services:77bd7d2... to ECR: digest sha256:f50ebafc63778c53ee9bf9275ba5c98f54bc7e34b86ad57e6337febfce999f35, equal to the local image ID named in the work order.
   - `Apply complete! Resources: 41 added, 2 changed, 9 destroyed.`
     - The plan said 41 to add, 4 to change, 9 to destroy. The two missing changes are aws_iam_role_policy.pipeline_operator and pipeline_states. Their planned policy was `(known after apply)`, and the apply log shows no modification for either.
     - Read-only GetRolePolicy after the apply shows 7 and 19 statements, with task-definition family wildcards (`...:task-definition/scholarchain-course-pipeline-*:*`). Inference: the final values equalled the live documents, so Terraform treated them as no-ops (same as in deploy 10).
     - Modified: terraform_data.toggle_guards and aws_sfn_state_machine.pipeline.
   - Every service with desired > 0 reached a steady state within the 900 s per-service bound.
   - deployed-images.json written with no read errors.
   - smoke-test.sh exited 50 with 8 failures.
   - Rollback gate: deployment.json was set to VERIFICATION_FAILED, then to VERIFICATION_FAILED_NO_ROLLBACK_TARGET, because pre-deploy-state.json has no services. rollback.sh was not invoked, and no manual mutation followed.
2. Diagnostic re-run, evidence only. It does not change the deployment result. `scripts/smoke-test.sh --env course --expect-sha 77bd7d22837614845f4d8f7df1d598ab68584bc6 --outputs-file reports/deployments/20261118T214058Z-77bd7d228376/outputs.json --evidence-dir reports/deployments/20261118T214058Z-77bd7d228376/smoke-rerun-1` ran at about 21:52:41Z and exited 50 with 4 failures.
3. Read-only inspection through aws-mcp `call_boto3`:
   - CloudWatch DescribeAlarms (twice), ListMetrics, GetMetricData (AWS/Bedrock)
   - Logs DescribeLogGroups and FilterLogEvents
   - DynamoDB DescribeTable
   - DynamoDB Query on query-session: AccessDenied, because KMS decrypt is beyond the read-only principal
   - ECS ListServices and DescribeServices
   - IAM GetRolePolicy

## Deployed revisions and image digests

- Image: 577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services@sha256:f50ebafc63778c53ee9bf9275ba5c98f54bc7e34b86ad57e6337febfce999f35, tag 77bd7d22837614845f4d8f7df1d598ab68584bc6.
- Scan COMPLETE: CRITICAL 0, HIGH 4, MEDIUM 12, LOW 6.
- Task definitions: revision 10 of scholarchain-course-{evidence-api, explain-api, graph-api, jobs-api, query-api, query-worker, pipeline-embed-enqueue, pipeline-embed-work, pipeline-storage-loader}, all ACTIVE and all on services:77bd7d2.... This replaces revision 9 (services:3d9675f...).
- Running services (DescribeServices after the re-run):

| Service | Desired / running | Task definition | Rollout | Running task image digest |
|---|---|---|---|---|
| query-api | 1 / 1 | scholarchain-course-query-api:10 | COMPLETED | sha256:f50ebafc... |
| jobs-api | 1 / 1 | scholarchain-course-jobs-api:10 | COMPLETED | sha256:f50ebafc... |
| evidence-api | 1 / 1 | scholarchain-course-evidence-api:10 | COMPLETED | sha256:f50ebafc... |
| explain-api | 1 / 1 | scholarchain-course-explain-api:10 | COMPLETED | sha256:f50ebafc... |
| graph-api | 0 / 0 (by design: Neptune off) | scholarchain-course-graph-api:10 | COMPLETED | - |
| query-worker | 0 / 0 (by design) | scholarchain-course-query-worker:10 | COMPLETED | - |

graph-api has no running task, so /v1/graph/* is expected to return 503. The smoke test calls no /v1/graph/* route (H3 covers only target groups with targets), so the 503 was not observed in this run and is not a failure.

## Smoke results

Initial run (smoke-test.json, 21:47:24Z): 8 failures. All R1-R4, S1-S6, H3 and H1 checks passed.

| Check | Initial run | Re-run (smoke-rerun-1, 21:53:02Z) |
|---|---|---|
| H2 authenticated unknown job | FAIL: 504 (expected 404) | PASS: 404 |
| Q1 bounded query | FAIL: 200, qry-bfbb0fb7-8700-48aa-a911-d4ec5fca231a, abstained true | FAIL: 200, qry-358b9131-1075-4127-aab6-caaa300a73a0, abstained true |
| Q2 claims cite evidence | FAIL: 0 claims | FAIL: 0 claims |
| E1 evidence of a cited claim | FAIL: nothing to fetch | FAIL: nothing to fetch |
| X1 explain | FAIL: 504, plan null | PASS: 200, plan graphLimit 5, vectorLimit 5, maxPathDepth 6, window 2015-2026, within bounds 100/50/6 |
| I1 idempotent replay | PASS | PASS |
| I2 idempotency conflict | PASS: 409 | PASS: 409 |
| ERR blank question | PASS: 400 INVALID_REQUEST | PASS |
| H4 query-api / jobs-api / evidence-api / explain-api | PASS / FAIL 504 / FAIL n/a / FAIL 504 | PASS / PASS 404 / FAIL n/a / PASS 200 |

Smoke query: "Who are the top 5 researchers with the most distinct coauthors between 2015 and 2026?" (SYNC, timeoutMs 20000, window 2015-2026, top 5).

- **Outcome:** HTTP 200, query-response-v1, but the answer **abstained**, with 0 claims and no cited evidence IDs. The answer is not evidence-backed.
- **Bundles:** bundle-7492eaa5758dff041fd0859f931eed28e874335eaff888aa1b3b81b525752717 (initial) and bundle-622d07ea342dab14007a12c46360653cad004b6fcabbffb2e25daa1a483bc3da (re-run). The read-only principal cannot read their contents.
- **Verification status:** not recorded by the smoke test, and not readable through the API path the smoke test uses.

### Diagnosis (evidence, with inference marked)

1. **First-request 504s cleared on the re-run (cold start).**
   - Evidence: the jobs-api and explain-api logs show the application itself returning `status 504, errorCode TIMEOUT` after 2824 ms and 2765 ms. Each was the first non-health request the new task served. The ALB did not time out.
   - Evidence: the configured services dependency timeout is 3000 ms (infra/config/scholarchain-config-course.yaml line 276). On the re-run the same routes answered 404 and 200.
   - Inference: the first dependency call of a new task (SDK client, credential and TLS initialization) exceeds the 3 s budget.
   - Owner: service-engineer (warm-up or first-call budget) and infra-engineer (readiness inference in smoke-test.sh, which is the accepted limitation of 2026-11-11).
2. **The query abstains every time (persistent).**
   - Evidence: CloudWatch AWS/Bedrock metrics for us.anthropic.claude-haiku-4-5-20251001-v1:0 show 3 invocations: 21:47 (latency 14630 ms), 21:52 (8836 ms) and 21:53 (8518 ms). There were 0 client errors, 0 server errors and 0 throttles, and **OutputTokenCount was exactly 2048 every time**.
   - Evidence: the configured synthesis cap is `maxOutputTokens: 2048` (infra/config/scholarchain-config-course.yaml line 234).
   - Evidence: modules/rag/src/main/scala/scholarchain/rag/workflow/ModelPort.scala lines 217-219 reject such a reply with `OUTPUT_BUDGET_EXCEEDED: <n> tokens > 2048` or `OUTPUT_TRUNCATED: max_tokens`.
   - Inference: every synthesis output was truncated at the cap and failed closed. In the initial query, the one 14.6 s call left no time for a retry within synchronousDeadlineMs 15000. In the re-run query, the retry was also truncated. Both ended in an abstention.
   - **The verbatim Haiku validation or verification failure message was NOT observed.** The query-api logs carry only request lines and no abstention reason. The smoke test does not record missingEvidence or the failure code. The stored session and bundle items are KMS-encrypted beyond the read-only principal (Query: AccessDeniedException, kms:Decrypt).
   - Owners: rag-engineer (synthesis output budget, prompt answer-synthesis-v2 output size, and logging the abstention reason) and infra-engineer (the maxOutputTokens value lives in infra/config/**; smoke-test.sh could record the abstention code and missingEvidence).

## Health and alarms

- ALB target health: all 4 API target groups have 1 healthy target (H3, both runs).
- Alarms: 13 scholarchain-course alarms, all OK at both reads (after the deploy, and after the re-run at about 21:55Z). The 7 new alarms are api-5xx and the 5 unhealthy-target alarms, all OK, plus service-startup-failures, also OK.
- api-5xx last changed at 21:41:37Z ("no datapoints ... NonBreaching"). The two application 504s at about 21:47 did not move it to ALARM in the reads taken.
- 0 alarms in ALARM.

## Rollback

- deploy.sh's rollback gate ran. pre-deploy-state.json lists no services (services were off before this deployment), so the script recorded VERIFICATION_FAILED_NO_ROLLBACK_TARGET and stopped with exit 50.
- rollback.sh was not run, and no manual mutation was performed.
- The services remain on revision 10 (77bd7d2). The image rollback target 3d9675fc3812a48d7be17ced7dad9b0003ba7bb9 (revision 9) applies to the task definitions only. No earlier service revision exists.
- Any further action is a human decision: keep the stack up for a fix, or have incident-responder handle it, or run a reviewed plan that turns services and ingress off again.

## Evidence files (sha256)

| File | sha256 |
|---|---|
| apply.log | be3e6bd83907f63cd476b98862e4484d7d426579852d16cbbeb7622d61bc0add |
| deployed-images.json | 4d9fdc1923a32f6af4fc3d9edff3f573884804294966ec289e8106a9881a00aa |
| deployment.json | 3a49f1dcbdd8a2bf35eb21e221927730834b7e3ea4d77a987a7fbcebddf7e141 |
| outputs.json | b5708dad152b726433789b015fbbc226baa02c260275df7876a558e72445e11a |
| pre-deploy-state.json | 35861c86ba6dbd38a2a3d0d65f8a00768bf4bf663081c5320352037fc511b2d2 |
| smoke-test.json | a76721f7cfac740ef2817307c7ae3b7697f15cf536d744e8700d4fd28a1ac6d9 |
| smoke-rerun-1/smoke-test.json | 1dda320ff9ed03adee5755ec59d88f4cba63861f342d64cfc726d09bfb45e9ec |
| prior-outputs.err | empty |

All files are untracked, for the human to commit.
