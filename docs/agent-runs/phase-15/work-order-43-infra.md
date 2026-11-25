# Phase 15 work order 43: infra-engineer, Voyage provider infrastructure, v2 vector indexes, course config, 10,000-vector targets

Issued by the orchestrator on 2026-11-24 under decision-14 (read it first). Inputs:
- agent-report-70: p15-10k-04, Titan at 60 requests per minute;
- agent-report-71: storage analysis, option (ii), `<base>-v2` indexes;
- agent-report-72: core contract;
- agent-report-73: build dummies.

**Only one agent runs at a time** (decision-14, amended). Run sbt and check.sh yourself; no other agent is active.

## 1. Course config (infra/config/scholarchain-config-course.yaml and the 3 byte-identical input files)
Under `models`:
- `embeddingProvider: "${SCHOLARCHAIN_EMBEDDING_PROVIDER}"`. Use the placeholder, not a literal: build-engineer's dummies (agent-report-73) require it.
- `bedrock: { embeddingRequestsPerMinute: 60 }`.
- A `voyage` section with all seven keys:
  - `apiBaseUrl: "https://api.voyageai.com/v1"` (literal);
  - `apiKeySecretArn: "${SCHOLARCHAIN_VOYAGE_API_KEY_SECRET_ARN}"`;
  - `maxTextsPerRequest`: choose; 128 suggested;
  - `maxTokensPerRequest`: choose, at most tokensPerMinute; for example 120000;
  - `requestsPerMinute: 1000`;
  - `tokensPerMinute: 8000000`;
  - `requestTimeoutSeconds`: choose; about 60.
- `models.embeddingModel` stays `${SCHOLARCHAIN_EMBEDDING_MODEL_ID}`.
- `s3Vectors.indexes` must name the **active** provider's index set. If the YAML cannot switch sets by placeholder, propose the mechanism. For example, one placeholder per index name, or a rendered file, but the deployed copy must stay byte-identical to the committed input files. If a new placeholder is needed, list it for build-engineer (DeployConfig dummies) and stop at that point with BLOCKED-ON, rather than editing project/**.
- Keep every existing invariant (the SQS visibility rules and the others noted in the file).

## 2. Terraform
- **Provider switch:** `variable "embedding_provider"` (`bedrock` | `voyage`; module default `bedrock`; course.tfvars `voyage`). It drives:
  - `SCHOLARCHAIN_EMBEDDING_PROVIDER`;
  - `SCHOLARCHAIN_EMBEDDING_MODEL_ID` (`amazon.titan-embed-text-v2:0` or `voyage-4-lite`);
  - the active index set, through a precondition that ties them together.
- **v2 index set:**
  - 5 more S3 Vectors indexes, `<base>-v2`, same spec (1024, cosine, float32, same non-filterable keys), in the same bucket;
  - v1 kept;
  - IAM loader_semantic path list (iam.tf:384) covers both sets;
  - the config.tf:121-124 precondition compares against the active set;
  - outputs and smoke coverage: decide and justify whether the smoke check covers the active set or both.
- **Voyage secret:**
  - `aws_secretsmanager_secret` for the Voyage API key, with **no secret version and no value in Terraform**. The human writes the value.
  - KMS as for the existing api_keys_document secret.
  - The ARN is provided as `SCHOLARCHAIN_VOYAGE_API_KEY_SECRET_ARN` wherever the config is rendered.
- **Key injection:** follow the existing api_keys_document pattern (compute.tf:134-136, execution-role GetSecretValue at iam.tf:91-92).
  - Inject the key as the env var `SCHOLARCHAIN_VOYAGE_API_KEY` into the task definitions that embed: pipeline embed-work, and the services that embed query text at runtime.
  - Determine which services from modules/services (AwsRuntime.scala:54-65) and modules/rag (read-only), and list them.
  - Only when the provider is voyage, so a bedrock deployment injects nothing and needs no secret value.
  - The env var name is fixed; rag-engineer reads it.
  - **Gotcha:** ECS fails task start if the secret has no value. State clearly in the report that the human must write the secret value **before** deploying with the provider set to voyage, or propose a safe ordering.
- **Egress:** embed-work and the embedding services must reach `api.voyageai.com:443` through the NAT gateway. Verify the security-group egress rules (network.tf around :229) and the NAT toggle. Add the narrowest rule the design allows, for example HTTPS to 0.0.0.0/0 only for those task security groups, and justify it. No other network change.
- **Embedding loop values (course):**
  - `embedding_selection_target` 10250;
  - `embedding_max_units` (the hard bound) 10500;
  - the related token bounds (embedding_max_estimated_tokens and similar) scaled so that about 10,500 units fit, using about 305 tokens per unit observed in agent-report-70;
  - `embed_work_max_dead_letters`: keep 0, or justify a small value;
  - embed-work session count and duration may stay.
  - **Note:** rag-engineer raises the code caps (MaxTargetCap and MaxVectorsCap, 10000 today) in work order 42. Make the Terraform validations allow 10250 and 10500. If rag's caps are still 10000 when you test, the tftest should still pass on Terraform values alone.
- **EmbedEnqueue timeout:** 720 s for 9,250 units (900 s bound) gives about 800-820 s projected at 10,250-10,500. Raise `embed_enqueue_timeout_seconds` (for example to 1200) and recheck the worst-case stage-sum precondition against the 720-minute cap. With Voyage the embed-work sessions finish early, but the bound is computed on the maximums. Adjust iterations or duration only if needed, and justify.
- **Tests:** update or extend the tftests (course_inputs*, etc.) and scripts/tests for:
  - the provider switch;
  - the index-set tie;
  - secret injection only under voyage;
  - the targets.
  - Fix the two stale comments from review-18 at the same time: scripts/README.md:584 and scripts/tests/test-terraform-course-inputs.sh:11.

## 3. Validation
- terraform fmt and validate, checkov, the script tests.
- `scripts/check.sh` once at the end, with its exact output in the report. Expected remaining failures: the rag and services test fixtures (rag-engineer, work order 42, next), and possibly storage, if work order 40 is not yet complete. Report exactly which.
- Do not run scripts/plan.sh in this order.

## Limits
- Write only infra/** and scripts/**.
- No apply. Read-only aws-mcp only.
- Never print the client CIDR, budget address or any credential.
- Return the common report contract, including the human approval points and the deploy ordering for the secret value.
