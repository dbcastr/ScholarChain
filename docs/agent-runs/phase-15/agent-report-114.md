# Phase 15 agent report 114: plan 13 (infra-engineer, work order 92) and deploy 13 (deploy-engineer, work order 93): services rebound to p15-10k-07, SUCCEEDED

Archived by the orchestrator on 2026-11-26, condensed from both agents' final reports. Both work orders were prompt-only, so the tree stayed clean.

## Work order 92 history
- The orchestrator first wrote work order 92 as a file in docs/agent-runs. infra-engineer correctly refused to plan with that untracked file in the tree, because sc_tree_dirty (common.sh:76) counts untracked files, and plan.sh:113-116 would mark the plan review-only.
- The orchestrator moved the file to its scratchpad and re-issued the same text inline. The text was: run exactly `scripts/plan.sh --env course` at HEAD b4ac442; expect 9/7/9 per review-31; report any drift exactly.

## Plan 13 (infra-engineer)
- **Directory:** infra/terraform/.terraform/plans/course/20261126T075225Z-defaults. git_sha b4ac4421c8a47572fe4b6b7b6281b5072f6e52e8, tree_dirty false. `RESULT PASS`.
- **Orchestrator verification:** `sha256sum plan.tfplan` = 2fd39e49cb34476489d948a5345ae52aec36be10c682f43887a29d594c63fec3. summary.json: add 0, change 10, replace 9; no stateful deletions, high-cost creations or instance class changes. `git diff --stat 7a29e24 b4ac442 -- infra scripts modules` shows only course.tfvars and scripts/run-experiment.sh.
- **Terraform:** "Plan: 9 to add, 10 to change, 9 to destroy."
  - Replaced: 6 service and 3 pipeline task definitions, with the image 7a29e243… → b4ac4421….
  - The service definitions also change GRAPH_RUN_ID run-ca9c3d30… → run-ae9b974a… and ER_RUN_ID run-19fac4e6… → run-5ca9b969…. The pipeline definitions have no environment diff.
  - Updated in place: the 6 services and the pipeline state machine.
- **Drift against review-31's 9/7/9:** 3 IAM role policy updates (pipeline_operator, pipeline_states, service_rollback_states), all deferred data-source reads ("known after apply").
  - The orchestrator judged them noise: no IAM source changed, and plan A showed the same 3, which deploy 11 recorded as no-ops (agent-reports 106-107).
  - Review-31's figure came from an apply log, which does not count no-ops.
  - Presented to the human, who approved.

## Approval
- docs/agent-runs/phase-15/plan-approval-13.md, committed alone in ebfff5d. Checksum and git_sha were verified by the orchestrator. Cost bound USD 20. No stateful deletions.

## Deploy 13 (deploy-engineer)
- **Command:** `scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261126T075225Z-defaults --approval-record docs/agent-runs/phase-15/plan-approval-13.md`, exit 0.
- **Orchestrator verification:**
  - reports/deployments/20261126T075813Z-b4ac4421c8a4/outputs.json sha256 22a4ef3e9666a17eb0ff8474dcddd124d6fb9d1bb2f0f725a1869ca00ce2c0ab;
  - apply.log "Apply complete! Resources: 9 added, 7 changed, 9 destroyed.";
  - deployment.json result SUCCEEDED; smoke-test.json failures 0;
  - outputs runtime_environment SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID run-ae9b974a… and SCHOLARCHAIN_SERVICES_ER_RUN_ID run-5ca9b969….
- **The 3 IAM policies:** no-ops. apply.log has only the data-source "Reading…/Read complete" lines.
- **Smoke:** `RESULT PASS deployed revision b4ac4421… verified in course`, 77/77 passed.
  - Q1 on the 10K data: COMPLETED, abstained false, 5 claims (qry-59aca681…).
  - Q2: all claims cite evidence in evidenceIds.
- **Image:** services@sha256:a9d266bc482fd000ccc0694776e2025cb993a9819c97d7da8ab703d8d2a52d51, equal to the local image. Scan CRITICAL 0, HIGH 40, MEDIUM 63.
- **Revisions:** all 9 families at :26. Five services 1/1 with rollout COMPLETED; graph-api 0/0. The pipeline task definitions keep the run-000… sentinel.
- **Health:** 19/19 alarms OK; 0 running executions; Neptune g2 available and protected on db.r8g.large. Queue depths were not read: the guard refused sqs GetQueueUrl, a documented URL over-block, and it was not retried.
- **Rollback:** none (target :25).
- **Evidence:** reports/deployments/20261126T075813Z-b4ac4421c8a4/ and reports/releases/20261126T075813Z-b4ac4421c8a4.md.
- **Deploy 12 records added from its committed evidence:** reports/deployments/20261126T035850Z-7a29e243067c/deployment-report.md and reports/releases/20261126T035850Z-7a29e243067c.md. Its existing files are unchanged.

## Next
- The human commits the 4 untracked report paths and this report.
- **Experiments:** D's approval records use outputs_sha256 22a4ef3e…. The services now serve p15-10k-07 consistently.
- **Order:** C (deadline 2026-12-09), A, F, D load, D scaling. Each record names the HEAD at its approval.
