# Phase 15 agent report 79: infra-engineer, Deploy A plan (work order 47, prompt-only)

Archived by the orchestrator on 2026-11-25, condensed from the agent's final reports.
- **First attempt:** plan.sh stopped at preflight with exit 11. TF_VAR_budget_notification_email, TF_VAR_ingress_allowed_cidrs and AWS_PROFILE were unset after the WSL reboot. Nothing was planned. The human restored the variables, and the orchestrator checked them by presence only.
- **Preconditions (orchestrator):**
  - HEAD b8e1019, tree clean;
  - `git diff --diff-filter=MD 7653bae HEAD -- modules infra scripts project | sha256sum` = 5f7a820e…, equal to the reviewed set (review-report-19), plus 14 added files;
  - local image present.
- **Orchestrator verification:**
  - `sha256sum plan.tfplan` = plan.sha256 = 0bd535704d0a46f56cfc584f3e5801a2d9bc17298466bdff95f9eac3ab797d50;
  - metadata tree_dirty false, backend s3, git_sha = image_tag = b8e1019…, 577638354140, us-east-1.

STATUS: COMPLETE
OWNER: infra-engineer

## Plan (`scripts/plan.sh --env course`, RESULT PASS; directory infra/terraform/.terraform/plans/course/20261125T014346Z-defaults)
- Counts: add 7, change 16, replace 10 ("17 to add, 16 to change, 10 to destroy"). Stateful: 6 creates, 0 deletions or replacements. High-cost: 0.
- **New:**
  - aws_secretsmanager_secret.voyage_api_key (scholarchain/course/voyage-api-key, data CMK, 7-day recovery window, **no secret version anywhere in the plan**);
  - 5 aws_s3vectors_index.voyage (-v2: float32, 1024, cosine, same non-filterable keys);
  - terraform_data.embedding_provider_binding.
- **9 task definitions replaced:** image b8e1019, plus env SCHOLARCHAIN_EMBEDDING_PROVIDER=bedrock and SCHOLARCHAIN_VOYAGE_API_KEY_SECRET_ARN. **No SCHOLARCHAIN_VOYAGE_API_KEY secret under bedrock**, confirmed from code and from the output voyage_key_injected=false.
- **Config object:** key a01f5d0f… → 242b7b7f… (provider placeholder, bedrock rate 60, voyage section of placeholders and limits, concurrency 4 → 10). pipeline_env object updated in place.
- **State machine in place:** EmbedEnqueue TimeoutSeconds 1200 → 1500 and EmbedWork 5160 → 4860, task bounds plus margins.
- **6 services:** task_definition only.
- **IAM, 5 in place:**
  - the loader gains the 5 -v2 semantic-context paths;
  - ecs_execution has the same 5 statements, **no ReadVoyageApiKey**;
  - pipeline_operator, pipeline_states and service_rollback_states are re-read only, so effectively unchanged.
- **Not touched:** v1 indexes, DynamoDB, Neptune, network, KMS, ECR.
- Recurring cost delta: about +USD 0.40 per month (the secret).
- The b8e1019 image was not yet in ECR; deploy.sh pushes it.
