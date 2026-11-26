# Deployment report: 20261126T035850Z-7a29e243067c (Phase 15 deploy 12, graph-reset plan B, course)

Author: deploy-engineer, written after the fact in work order 93 (prompt-only). **The human architect ran this deployment in their own terminal.** deploy-engineer did not run it. This report is built only from:
- the committed evidence in this directory, left unchanged;
- the committed plan directory and approval record;
- the orchestrator's verification archived in docs/agent-runs/phase-15/agent-report-108.md.

deploy-engineer made no AWS calls for this report. Live facts quoted from agent-report-108 are the orchestrator's observations, not re-observed here.

**Result: SUCCEEDED.**
- deployment.json reads `SUCCEEDED`. The human pasted deploy.sh's final line: `RESULT PASS deployed 7a29e243067c3bcaf2b01af8a97f14fd0f2e3464 (HEAD ea9369860123b81df12fa6336aaef216a6d45615) to course (577638354140/us-east-1)`.
- Smoke test of 7a29e24: 77/77 passed, failures 0.
- Neptune was reset to generation 2: cluster scholarchain-course-graph-g2 (protected), instance scholarchain-course-graph-g2-0 on db.r8g.large. The generation-1 cluster was deleted with final snapshot scholarchain-course-graph-final.
- No rollback.

## Preflight and approval (from the committed records)

| Item | Value |
|---|---|
| Approved commit | 7a29e243067c3bcaf2b01af8a97f14fd0f2e3464. It equals the approval record git_sha and deployment.json gitSha |
| HEAD at deployment | ea9369860123b81df12fa6336aaef216a6d45615 (deployment.json headSha). Re-checked here with git: its parent is 7a29e24, and its diff is `docs/agent-runs/phase-15/plan-approval-12.md` alone (12 insertions) |
| Plan | infra/terraform/.terraform/plans/course/20261126T035200Z-defaults. `sha256sum plan.tfplan` re-computed here = 118bb675e1ebd87cddea403ac36979332003e3e8733cfb4d6ef52aa2e6061781 = approval record = deployment.json planSha256 |
| Plan summary | `Plan: 13 to add, 17 to change, 13 to destroy.` (add 0, change 17, destroy 0, replace 13).<br>stateful_deletions_or_replacements: aws_cloudwatch_log_group.neptune["audit"], aws_cloudwatch_log_group.neptune["slowquery"], aws_neptune_cluster.graph[0], aws_neptune_cluster_instance.graph[0] |
| Approval record | docs/agent-runs/phase-15/plan-approval-12.md, committed alone in ea93698: course, us-east-1, account 577638354140, cost_bound_usd 20, approved_by Daniel, `stateful_deletions_approved: 4`. It names the 4 resources above |
| Command (human, own terminal) | `SC_TF_TIMEOUT=7200 scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261126T035200Z-defaults --approval-record docs/agent-runs/phase-15/plan-approval-12.md` |
| Prechecks (orchestrator, read-only, before approval) | 0 RUNNING executions on scholarchain-course-pipeline and scholarchain-course-service-rollback. Snapshot scholarchain-course-graph-final absent |
| Gate 6 | The plan has 4 stateful deletions or replacements. deploy.sh requires the record's exact count and an interactive terminal, so the human ran it |

## Apply (apply.log)

`Apply complete! Resources: 13 added, 16 changed, 13 destroyed.`
- **Destroyed and re-created (13):**
  - the 9 `:24` task definitions, replaced by `:25`;
  - aws_neptune_cluster_instance.graph[0]: destroyed after 9m9s, created after 8m40s;
  - aws_neptune_cluster.graph[0]: destroyed after 2m32s, with the final snapshot; created after 33s;
  - the audit and slowquery log groups.
- **Modified (16):**
  - aws_cloudwatch_metric_alarm.neptune_cpu[0] and aws_cloudwatch_dashboard.main;
  - the 6 ECS services;
  - aws_s3_object.pipeline_env and aws_sfn_state_machine.pipeline;
  - 6 inline IAM policies: task["query-worker"], task["graph-api"], task["query-api"], loader, pipeline_states and pipeline_operator.
- **No-op (1):** the plan listed 17 in-place updates. aws_iam_role_policy.service_rollback_states has no modification line in apply.log. Only its data document's `Reading...` and `Read complete` lines appear, so the re-read document was unchanged and Terraform skipped it (17 = 16 + 1).
- No other deletion. The subnet group, both parameter groups, the security group, the bulk-load role and the KMS key were reused (agent-report-108).

## Deployed revisions and image digests (deployed-images.json, errors [])

ECR image: 577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services@sha256:848a2b890da20d034d4030fd0001f58af5c89fb78835393340b949849a0ee779 (tag 7a29e243067c3bcaf2b01af8a97f14fd0f2e3464)

| Family | Revision | Running |
|---|---|---|
| scholarchain-course-evidence-api | 25 | 1/1, primary `:25`, task digest = ECR digest |
| scholarchain-course-explain-api | 25 | 1/1, same |
| scholarchain-course-jobs-api | 25 | 1/1, same |
| scholarchain-course-query-api | 25 | 1/1, same |
| scholarchain-course-query-worker | 25 | 1/1, same |
| scholarchain-course-graph-api | 25 | desired 0 |
| scholarchain-course-pipeline-embed-enqueue | 25 | pipeline task |
| scholarchain-course-pipeline-embed-work | 25 | pipeline task |
| scholarchain-course-pipeline-storage-loader | 25 | pipeline task |

All 9 task definitions are ACTIVE, with image `.../scholarchain/course/services:7a29e243067c3bcaf2b01af8a97f14fd0f2e3464`.

## Smoke test (smoke-test.json, smoke-test-v4)

Checked at 2026-11-26T04:21:34Z. 77 results, 77 passed, failures 0.
- R1 to R4: image tag, ECR presence, and an image scan that is COMPLETE with CRITICAL 0, HIGH 40, MEDIUM 63, LOW 8. All 9 task definitions are on the SHA. Running revisions are `:25`; graph-api has desired 0.
- Q1: query qry-ed9f7a69-d079-45c5-852e-03ed336b64d6, abstained false.
- Q2: 5 claims, all 5 citing evidence.
- Answer hash sha256:271c0a262d65c6cae483579182d122505e13e3e8b88911c802a709a36f518f9c. Bundle bundle-b9f2f96c0f9e6f58fc95646b33d9aacb4e85defb3f790d02ddb17f604e1f7532. Evidence ev-a81ba1d64f72b862f3ca6de3ce821dd7c28ca08038d1792bb3a7d779f9352a33.
- E1 and X1 PASS. Executed plan: graphLimit 5, vectorLimit 5, maxPathDepth 6, window 2015-2026. Config infra/config/scholarchain-config-course.yaml sha256 b5803b330fd18eaa153043d7d89180d26958a50ad8f92518068deec893d63ddd.
- The services still read the earlier 1K runs: ER run run-19fac4e6bd8f7f78cba4208025ac8dcb8d27a11f6ef09f0a3a4c7c4534519adf, graph run run-ca9c3d303757ff3416c05498816b76591c6e63c00ff110cd29e5382812a3e765 (outputs.json runtime_environment).

## Outputs (outputs.json)

- image_tag 7a29e243067c3bcaf2b01af8a97f14fd0f2e3464.
- ecs_services: evidence-api 1, explain-api 1, graph-api 0, jobs-api 1, query-api 1, query-worker 1.
- neptune_load_only: supported true, mode neptune-load-only, schema neptune-load-only-v1, cluster_key scholarchain-course-graph-g2, lock_artifact neptune-graph/scholarchain-course-graph-g2, cluster_generation 2.
- Models: synthesis and verification us.anthropic.claude-haiku-4-5-20251001-v1:0; embedding voyage / voyage-4-lite.

## Health (orchestrator, read-only aws-mcp after the apply; agent-report-108)

- The only Neptune cluster is scholarchain-course-graph-g2: available, DeletionProtection true, member scholarchain-course-graph-g2-0.
- Instance scholarchain-course-graph-g2-0: db.r8g.large, available.
- Manual snapshot scholarchain-course-graph-final: available.
- Lock key neptune-graph/scholarchain-course-graph-g2 has never been written, so it is free. It was not read directly. The generation-1 lock items remain as the record.
- Alarm and queue states were not recorded for this deployment.

## Rollback

None. Verification passed. The pre-deploy-state.json rollback target is `:24` (image 5b8bf8ea3101c1364b1b9be054960e49052e111d) for all 6 services. That release is now superseded by deploy 13. A service rollback cannot restore the generation-1 graph. Its only copy is snapshot scholarchain-course-graph-final, and a restore is a human decision.

## Evidence files (sha256, re-computed in work order 93; unchanged)

| File | sha256 |
|---|---|
| outputs.json | 1a5c22d173bc2832434eef3f0b578a1b907887e48aca93c07e2cbaab107feca1 |
| deployed-images.json | 3f5451e020c7fbe6fb1f85dc4071e23d4e4039961c93e4893fae37bc5561e412 |
| deployment.json | 893b44d623a57329b8607b51469005defc1db2fa81cdea82289de74819157eb8 |
| smoke-test.json | 9380e5f957bccbe44cb9de59626b2d0a50f521e54be039c20378ac6203833dd4 |
| pre-deploy-state.json | 3d31aca59bd80ed64c9c48c3b6b0beebb3940d7b7463143ef8054347038ee334 |
| apply.log | 77f34a730541b8b45d0059ff010fb282cc95e55daeeaa16ff2078b9ec650fa71 |
| prior-outputs.err | empty (e3b0c442...b855) |
