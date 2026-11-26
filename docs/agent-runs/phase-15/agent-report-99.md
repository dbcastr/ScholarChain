# Phase 15 agent report 99: infra-engineer, plan 10 (prompt-only work order 71)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report. Work order 71 was sent in the agent prompt only, so the tree stayed clean.
- **Orchestrator verification:**
  - `sha256sum plan.tfplan` = plan.sha256 = 428e1a2355aa20c4399d80a79c5fd9a51ae6eeb3c544cf1ca56d6b9893a04214;
  - summary.json: add 0, change 10, destroy 0, replace 9, stateful_deletions_or_replacements 0.

STATUS: COMPLETE
OWNER: infra-engineer

## Plan
- **Directory:** infra/terraform/.terraform/plans/course/20261126T000803Z-defaults
- **Target:** account 577638354140, us-east-1, course, commit 103690d530f20fc7b8438d98fb35bdff1da14050, Terraform 1.17.1, aws provider 6.72.0. tree_dirty false, no placeholders.
- **Checks:** plan.sh RESULT PASS (fmt, init, validate; the secret scan redacted the email and CIDR).
- **"Plan: 9 to add, 10 to change, 9 to destroy"**, all 9 add/destroy pairs being replacements:
  - **Replace:** aws_ecs_task_definition.pipeline[embed-enqueue, embed-work, storage-loader] and service[evidence-api, explain-api, graph-api, jobs-api, query-api, query-worker]. Only the image tag changes (f94571963fbe → 103690d) plus AWS-filled values.
  - **Update in place:**
    - the 6 ECS services (task_definition only);
    - aws_sfn_state_machine.pipeline (definition);
    - aws_iam_role_policy.pipeline_states, which gains ReadNeptuneGraphLockForLoadOnly (GetItem on the artifact registry with LeadingKeys neptune-graph/scholarchain-course-graph) and DecryptGraphLockReadThroughDynamoDB (kms:Decrypt with ViaService dynamodb);
    - pipeline_operator and service_rollback_states, deferred re-reads with no content change (same statements and length).
  - **No-op:** 331 resources, including the whole Neptune cluster and instance, the parameter and subnet groups, the Neptune log groups, every DynamoDB table, S3 and S3 Vectors resource, KMS and the secrets.
- **Stateful deletions or replacements: 0. High-cost: 0.**
- **Policy size:** pipeline_states is estimated at about 6,116 characters after apply, against the 10,240 limit (5,565 today). The method reproduced the two unchanged policies' lengths exactly.
- **Difference from the expectation:** the pipeline_operator re-read, with no content change. The same happened in the deploy-9 plan.

## Notes
- **Privacy:** one ad-hoc `terraform show -json` listing printed the allowed client CIDR in the agent's own tool output, as part of a security-group rule address. It was not written to any file or report.
