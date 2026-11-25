# Phase 15 agent report 90: infra-engineer, plan for the 10K rerun fix (work order 58, prompt-only)

Archived by the orchestrator on 2026-11-25, condensed from the agent's final report.
- **Preconditions (orchestrator):**
  - HEAD f945719, tree clean;
  - `git diff --diff-filter=M 54e82e8 f945719 -- infra scripts | sha256sum` = df64a53d…, equal to review-report-22;
  - local image present; plan environment variables present.
- **Orchestrator verification:**
  - `sha256sum plan.tfplan` = plan.sha256 = 5ef85b95efe9cd67062983bce62678235ee94d896afb68f99c10ae307a09445c;
  - metadata: tree_dirty false, git_sha = image_tag = f94571963fbe0bae69dd8ff4ae8420715252b871, account 577638354140, us-east-1, course;
  - "Plan: 10 to add, 14 to change, 10 to destroy."
  - summary.json: stateful actions none, high-cost none, IAM 3 updates;
  - resource types: ecs_service 6, ecs_task_definition 9, iam_role_policy 3, s3_object 1, sfn_state_machine 1, plus 4 terraform_data;
  - plan.txt names SCHOLARCHAIN_VOYAGE_API_KEY twice, both inside the config object text (a comment and the secret-ARN placeholder).

STATUS: COMPLETE
OWNER: infra-engineer

## Plan (`scripts/plan.sh --env course`, RESULT PASS; directory infra/terraform/.terraform/plans/course/20261125T172244Z-defaults)
- **10 replaced:**
  - 9 task definitions: image 7042af6 → f945719; the rest is API-normalisation noise; cpu, memory and secrets are not in the diff;
  - the pipeline config object: key 02091909… → b5803b33…; the only non-comment content change is `maxRecords: 1000000 → 1500000`.
- **14 updated in place:**
  - 6 services: only task_definition (:21 → new);
  - the pipeline state machine: definition known after apply;
  - 4 terraform_data: config sha only;
  - 3 IAM role policies (pipeline_operator, pipeline_states, service_rollback_states): deferred policy-document re-reads with identical Sids (9, 19, 11) and statements.
- **State machine values from source** (the plan defers the definition):
  - NeptuneLoad command bound 2700 → 4500;
  - max wait 1800 → 3600;
  - TimeoutSeconds 3000 → 4800;
  - execution TimeoutSeconds 43200 → 45000.
- **Absent:** DynamoDB, Neptune, S3 buckets, S3 Vectors, KMS, secrets, network, ALB, ECR, EMR; no cpu, memory or count change; no new recurring cost.
- The Voyage secret stays only in embed-work, query-api and query-worker (no secrets diff; source compute.tf, locals.tf).
- Two read-only commands were guard-refused and not retried (an awk with `$1`, a grep containing `timeout`).
