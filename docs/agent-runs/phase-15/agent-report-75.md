# Phase 15 agent report 75: infra-engineer, Voyage provider infrastructure, v2 indexes, course config, targets (work order 43)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report.

STATUS: COMPLETE (a deploy-ordering decision is needed)
OWNER: infra-engineer

## Change
- **Course config** (the deployed file is byte-identical to the 10k input; sha256 4ab25726…):
  - `embeddingProvider: "${SCHOLARCHAIN_EMBEDDING_PROVIDER}"`; `bedrock.embeddingRequestsPerMinute: 60`;
  - voyage section: https://api.voyageai.com/v1, `${SCHOLARCHAIN_VOYAGE_API_KEY_SECRET_ARN}`, texts/request 128, tokens/request 120000, 1000 requests per minute, 8M tokens per minute, timeout 60 s (equal to apiCallTimeoutMs, so the SQS visibility rule holds);
  - `s3Vectors.indexes` names the -v2 set.
- **Terraform:**
  - `embedding_provider` (default bedrock; course voyage), `voyage_embedding_model_id`, `voyage_vector_indexes`;
  - `aws_s3vectors_index.voyage`: 5 indexes, same spec; v1 addresses unchanged;
  - `terraform_data.embedding_provider_binding` ties the provider, the placeholders and the active index set together;
  - `aws_secretsmanager_secret.voyage_api_key`: data KMS key, **no version and no value**;
  - IAM: data-plane vector ARNs cover the active set; loader_semantic covers both sets; execution-role ReadVoyageApiKey only under voyage;
  - `SCHOLARCHAIN_VOYAGE_API_KEY` is injected only under voyage, into **query-api, query-worker and pipeline embed-work** only;
  - guards: voyage requires enable_nat; under bedrock, target ≤ 9,900 (iterations × duration × requests per minute);
  - course: target 10250, hard bound 10500; enqueue timeout 900 → 1200 s; embed-work session 3600 → 3300 s. Worst case 709 min with Neptune, 656 without, under the 720-minute cap.
- **Network:** no new rule. The existing workload_https_nat (443 through NAT) covers it, and security groups cannot filter by hostname.
- **Smoke test:** checks both index sets. metrics.sh reads the Bedrock embedding series only under bedrock.
- **Review-18 minors fixed:** scripts/README.md:584 and test-terraform-course-inputs.sh:11.
- **New tests:** embedding_provider(.\_bedrock).tftest.hcl and test-terraform-embedding-provider.sh, with mutations that fail as intended.

## Validation
- fmt, validate, shellcheck and bash -n pass. checkov: 810 passed, 0 failed (new skip CKV2_AWS_57 on the human-rotated Voyage secret).
- `scripts/check.sh` (one run) exit 90:
  - **G5 FAIL**: checkDeployConfig now OK (35 placeholders). core 402/402, storage 507/0. rag 206/290 and services 5/215 fail, all from the rag fixture's missing key (work order 42).
  - **G9 FAIL**: test-terraform-emr-network.sh, broken by the new voyage-needs-NAT guard. Fixed with a bedrock fixture; that test alone now passes 40/0. check.sh was not re-run.

## Deploy ordering (approval points)
1. Terraform creates the secret empty, and ECS cannot start a task whose secret has no value. So the **first apply must be a bedrock-state commit**:
   - embedding_provider bedrock and the -v1 index names in the deployed file and the 3 inputs (tested as P2);
   - it creates the secret and the v2 indexes and injects nothing.
2. The human writes the key into the secret.
3. The human opts out of Voyage training.
4. **Second apply: the voyage-state commit.**
5. Before the first Voyage run: the human decides on the 1,934 queued Titan messages. A Voyage worker dead-letters them as MODEL_MISMATCH.

## Risks
- After the voyage deploy the -v2 indexes are empty until a Voyage run, so semantic context is empty (smoke Q1 may abstain; UNVERIFIED).
- The services stay bound to the old graph run until rebound.
- The config hash changed, so the next run gets new IDs throughout.
- A switch back to bedrock needs a target ≤ 9,900.
