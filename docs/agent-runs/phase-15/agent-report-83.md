# Phase 15 agent report 83: infra-engineer, Deploy B plan (work order 50, prompt-only)

Archived by the orchestrator on 2026-11-25, condensed from the agent's final report.
- **Preconditions (orchestrator):**
  - HEAD 7042af6, tree clean;
  - `git diff --diff-filter=M 40813b1 HEAD -- modules infra scripts | sha256sum` = e8340369…, equal to review-report-20, plus 2 reviewed rag test files;
  - local image present; plan environment variables present.
- **Orchestrator verification:**
  - `sha256sum plan.tfplan` = plan.sha256 = 9acce556f8c1130cedfa31c83e82d79ce69f09e5c939eb612d07feb2255a759f;
  - metadata tree_dirty false, git_sha = image_tag = 7042af6…, 577638354140, us-east-1;
  - plan.txt names `SCHOLARCHAIN_VOYAGE_API_KEY"` exactly 3 times.

STATUS: COMPLETE
OWNER: infra-engineer

## Plan (`scripts/plan.sh --env course`, RESULT PASS; directory infra/terraform/.terraform/plans/course/20261125T041630Z-defaults)
- Counts: change 19, replace 10 ("10 to add, 19 to change, 10 to destroy"). Stateful 0; high-cost 0; no cpu, memory or count change.
- **9 task definitions replaced:** image 7042af6; provider voyage; model voyage-4-lite. **The SCHOLARCHAIN_VOYAGE_API_KEY secret (voyage-api-key-XCjqvi) is only in embed-work, query-api and query-worker.**
- **IAM, 7 in place:**
  - ecs_execution adds `ReadVoyageApiKey` (GetSecretValue on that one ARN);
  - loader, query-api and query-worker: S3 Vectors ARNs move -v1 → -v2, and the Titan InvokeModel statements are removed (InvokeEmbeddingModel; InvokeOnDemandModels). The Haiku InvokeInferenceProfiles grant stays;
  - pipeline_states, pipeline_operator and service_rollback_states are re-read only, with identical Sids.
- **Config object replaced:** 242b7b7f… → 02091909…; the only content change is the 5 index names. pipeline_env (provider, model), state machine, 6 services and 4 terraform_data are updated in place. embedding_provider_binding is updated in place (not replaced, as review-20 expected); it is stateless either way.
- **Absent:** both index sets, the secret, DynamoDB, Neptune, network, ALB, KMS, ECR, EMR.
- Live read-only check: 10 indexes; the secret has 1 AWSCURRENT version.
- Recurring AWS cost delta: about $0. Titan embedding spend stops; Voyage is billed externally.
