# Deployment report: 20261126T033810Z-5b8bf8ea3101 (Phase 15 deploy 11, graph-reset plan A, course)

Author: deploy-engineer. Work order 82 (prompt-only; not written into the repository).

**Result: SUCCEEDED.**
- deploy.sh exited 0, and deployment.json reads `SUCCEEDED`.
- Full smoke test of 5b8bf8e: 77/77 PASS, 0 FAIL.
- Neptune cluster scholarchain-course-graph now has DeletionProtection false. It is available, and its instance is still db.t4g.medium.
- No rollback.

## Preflight (verified before execution)

| Item | Value | Check |
|---|---|---|
| Working tree | `git status --porcelain` empty | clean |
| HEAD | d31af5eda96299933d6f77207733fff0b74a2dca | It is the only commit after 5b8bf8e. Its diff is `docs/agent-runs/phase-15/plan-approval-11.md` alone (7 insertions). See the HEAD note below |
| Approved commit | 5b8bf8ea3101c1364b1b9be054960e49052e111d | equals the plan metadata git_sha and image_tag, and the approval record git_sha |
| Plan | infra/terraform/.terraform/plans/course/20261126T033255Z-defaults | backend s3, variant defaults, tree_dirty false, placeholder_email false, placeholder_ingress_cidrs false, Terraform 1.17.1, AWS provider 6.72.0, var file infra/terraform/environments/course.tfvars, created 2026-11-26T03:33:15Z |
| Plan checksum | sha256 3bccdf7aa6c3bbd985f96792d6a4647d6f52ada169afdc9dcefef41444a1f51a | `sha256sum plan.tfplan` = plan.sha256 = metadata.json = approval record = work order |
| Plan summary | add 0, change 11, destroy 0, replace 9 (`Plan: 9 to add, 11 to change, 9 to destroy.`)<br>- stateful_deletions_or_replacements []<br>- stateful_actions: aws_neptune_cluster.graph[0] update only (plan.txt: `deletion_protection = true -> false`, 35 unchanged attributes)<br>- instance_class_changes []<br>- high-cost creations and increases [] | Matches the work order:<br>- 9 task definitions replaced.<br>- Updated: 6 ECS services, aws_sfn_state_machine.pipeline, 3 inline IAM policies (data documents read during apply) and the Neptune cluster |
| Account / Region / environment | 577638354140 / us-east-1 / course | approval record; deploy.sh gate 5 confirmed the caller account |
| Approval record | docs/agent-runs/phase-15/plan-approval-11.md (approved_by Daniel, cost_bound_usd 20) | Committed alone in d31af5e. No stateful_deletions_approved field; gate 6 passed without one |
| Inputs (presence only, values never printed) | AWS_PROFILE, TF_VAR_budget_notification_email, TF_VAR_ingress_allowed_cidrs and SCHOLARCHAIN_SMOKE_API_KEY are set. SCHOLARCHAIN_API_BASE_URL is unset; it is optional, and the base URL came from the plan's api_base_url | ok |
| Local image | scholarchain-services:5b8bf8ea3101c1364b1b9be054960e49052e111d, image ID sha256:d9be9a9d7dbef898d046a2ef8f72b02c46857a456cc62b73aba085f833b566b6 | present |
| Pre-deploy live state (read-only aws-mcp) | Neptune cluster available with DeletionProtection true; instance -0 db.t4g.medium, available; 0 RUNNING executions on the pipeline and service-rollback state machines | ok |

**HEAD note.** The work order named HEAD as c77916f. The actual HEAD is d31af5e:
- Both commits have parent 5b8bf8e and the same subject.
- c77916f is not on any branch. It is the earlier version of the approval commit, and its record still had the two stray git-command lines.
- d31af5e removes only those two lines. Every `key: value` field is identical, and each matches the work order.
- deploy.sh gate 4 bound HEAD d31af5e to approved commit 5b8bf8e plus only the approval record.

## Execution

Command (the whole tool call):
`scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261126T033255Z-defaults --approval-record docs/agent-runs/phase-15/plan-approval-11.md`

- Gates 1 to 6 passed. Gate 6: "the plan deletes or replaces no stateful resource".
- Image pushed: tag 5b8bf8ea3101c1364b1b9be054960e49052e111d, digest sha256:d9be9a9d7dbef898d046a2ef8f72b02c46857a456cc62b73aba085f833b566b6. It equals the local image ID.
- Apply: `Apply complete! Resources: 9 added, 8 changed, 9 destroyed.`
  - The 9 task definitions were replaced (`:23` to `:24`).
  - Modified:
    - aws_neptune_cluster.graph[0] (`Modifications complete after 30s`)
    - the 6 ECS services
    - aws_sfn_state_machine.pipeline
  - None of the 3 aws_iam_role_policy resources has a line in apply.log. Their policy documents were read during apply and came back unchanged, so Terraform applied no change to them. That explains 8 changed against the plan's 11 (11 = 8 + 3), the same pattern as deploy 10.
  - The only destroys were the 9 `:23` task definitions. Nothing stateful was deleted or replaced.
- Stabilization: deploy.sh's bounded wait for steady state finished, and every service with a count above 0 reached rollout COMPLETED.

## Deployed revisions and image digests

ECR image: 577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services@sha256:d9be9a9d7dbef898d046a2ef8f72b02c46857a456cc62b73aba085f833b566b6

| Family | Revision | Status | Running |
|---|---|---|---|
| scholarchain-course-evidence-api | 24 | ACTIVE | 1/1, PRIMARY only, rollout COMPLETED, failedTasks 0, task digest = ECR digest |
| scholarchain-course-explain-api | 24 | ACTIVE | 1/1, same |
| scholarchain-course-jobs-api | 24 | ACTIVE | 1/1, same |
| scholarchain-course-query-api | 24 | ACTIVE | 1/1, same |
| scholarchain-course-query-worker | 24 | ACTIVE | 1/1, same |
| scholarchain-course-graph-api | 24 | ACTIVE | 0/0 (desired 0), PRIMARY `:24`, rollout COMPLETED |
| scholarchain-course-pipeline-embed-enqueue | 24 | ACTIVE | pipeline task (not a service) |
| scholarchain-course-pipeline-embed-work | 24 | ACTIVE | pipeline task |
| scholarchain-course-pipeline-storage-loader | 24 | ACTIVE | pipeline task |

Every task definition's image is `.../scholarchain/course/services:5b8bf8ea3101c1364b1b9be054960e49052e111d`. deployed-images.json has `errors: []`. Each of the 5 running tasks reports image digest sha256:d9be9a9d...566b6. Read-only ECS DescribeServices after the deploy confirmed the revisions, counts and rollout states in the table.

## Smoke test (scripts/smoke-test.sh, run by deploy.sh)

`RESULT PASS deployed revision 5b8bf8ea3101c1364b1b9be054960e49052e111d verified in course`. 77 results, 77 passed, 0 failures, checked at 2026-11-26T03:44:03Z.
- R1 to R4:
  - image tag and ECR presence
  - image scan COMPLETE: CRITICAL 0, HIGH 40, MEDIUM 63, LOW 8
  - all 9 task definitions on the SHA
  - running revisions `:24`
- S1 to S6: 8 DynamoDB tables ACTIVE with PITR, bucket public access blocks, 10 vector indexes (dimension 1024), 4 queues, and both state machines ACTIVE.
- H1 to H4, Q1, Q2, E1, X1, I1, I2 and ERR all PASS.
  - Query qry-51f98c73-774c-4ac9-9887-b90b1b2918ff: abstained false, 5 claims, all citing evidence.
  - Answer hash sha256:2cc0ad76227c3b2c1e64ce8872b543f15558be1014a743f1e45d0b3ebd7c4034.
  - Bundle bundle-ce59a7db33f0516920410c5bcb14f9aeb9658174ae6e92ab72cf5066f9f3d49b.
  - Evidence ev-a81ba1d64f72b862f3ca6de3ce821dd7c28ca08038d1792bb3a7d779f9352a33.
  - Executed plan: graphLimit 5, vectorLimit 5, maxPathDepth 6, window 2015-2026. Config sha256 b5803b33...3ddd.

## Health, alarms and Neptune (read-only aws-mcp inspection after the deploy)

- Neptune DescribeDBClusters: scholarchain-course-graph has **DeletionProtection false** and status **available**. Engine 1.4.8.1. The only member is scholarchain-course-graph-0, the writer.
- Neptune DescribeDBInstances: scholarchain-course-graph-0 is **db.t4g.medium** and **available**, with PendingModifiedValues {}.
- CloudWatch: 19 metric alarms with the prefix scholarchain-course, all OK.
- SQS: embedding, embedding-dlq, query-job and query-job-dlq are all at 0 visible / 0 in flight / 0 delayed.
- Step Functions: 0 RUNNING executions on scholarchain-course-pipeline and on scholarchain-course-service-rollback.
- The pipeline state machine's live definition was not read. The smoke test reports it ACTIVE.

## Rollback

None. Verification passed. The rollback target in pre-deploy-state.json is `:23` (image 103690d530f20fc7b8438d98fb35bdff1da14050) for all 6 services. Rollback of this release, once accepted, belongs to incident-responder. A service rollback would not restore Neptune deletion protection: that is Terraform state and needs a new approved plan.

## Evidence files (sha256)

| File | sha256 |
|---|---|
| outputs.json | 9d716196467a366009dac7eeb4b746ce60810379da5eebf846eb27417ea9243b |
| deployed-images.json | b5b396d5cd7e9db7ff0165765972db8e0b2237659064c59c7dd60580b6faf783 |
| deployment.json | 5e399140dd23dbb6b42e2f3046a1667fe1b45bfe778d832b19f43c5506465d99 |
| smoke-test.json | 66ac9047706915164a824df7efbe6d33fc89f25eb490b998536f5ac26e6bb6ba |
| pre-deploy-state.json | 27e8001148aa43471653db15d2ffdcaa33671ad610246e4ceeaa86978cbe9dfb |
| apply.log | 0fbdcbf55e64f0b869486ec0bf9e4f33b683a608b918a4a857a3e841b91be38d |
| prior-outputs.err | empty (e3b0c442...b855) |
