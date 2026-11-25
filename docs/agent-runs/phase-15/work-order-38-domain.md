# Phase 15 work order 38: domain-engineer, configuration contract for a selectable embedding provider (Bedrock or Voyage)

Issued by the orchestrator on 2026-11-24 under decision-14 (read it first, together with agent-report-70).

## Goal
`models` gets an explicit embedding provider. Exactly one provider is active per deployment. The Voyage settings are validated fail-closed. Consumers:
- rag-engineer: embed-work, embed-enqueue, and query-time embedding in the RAG workflow;
- service-engineer: runtime composition;
- infra-engineer: the rendered course config and the local example.

## Required contract (names are a proposal; keep them unless they clash with existing conventions, and report the final names)
- `models.embeddingProvider`: `bedrock` | `voyage`. **Required.** No silent default: a config without it fails to load with a clear message. Provide a migration note for existing config files (infra/config/scholarchain-config-course.yaml, local examples, test fixtures). infra-engineer updates the rendered course config in a later order. Tell me every file outside modules/core that needs the key.
- `models.embeddingModel`: unchanged meaning, the model ID for the selected provider (`amazon.titan-embed-text-v2:0` or `voyage-4-lite`). Validate that the ID belongs to the selected provider's family, if that check belongs in core. Otherwise leave it to rag-engineer and say so.
- A `voyage` section, required when the provider is `voyage` and ignored or optional when it is `bedrock`:
  - `apiBaseUrl`: https only;
  - `apiKeySecretArn`: an ARN-shaped reference only. **Never the key itself.** A value that does not look like an ARN is refused;
  - `maxTextsPerRequest`: 1 to 1000;
  - `maxTokensPerRequest`: 1 to 1,000,000;
  - `requestsPerMinute`: at least 1;
  - `tokensPerMinute`: at least 1;
  - `requestTimeoutSeconds`: bounded.
  - Choose upper bounds that keep the course values safely under Voyage Tier 1 (2,000 requests per minute, 16M tokens per minute). Tier 1 is not a hard-coded truth, so allow headroom: the bounds are sanity checks, and the deployed values sit below the account tier.
  - The output dimension is not a separate key. It is `s3Vectors.dimension`, which must be 1024 for voyage-4-lite: one of 256, 512, 1024 or 2048. Validate if that belongs in core.
- Optional, if it fits the existing `embeddingWorker` or `models` shape: a request-rate setting for the Bedrock path (for example requests per minute), so that rag-engineer can pace Titan to its 60-per-minute quota. Propose it, implement it if it is small, and say so.
- Environment-variable substitution follows the existing `${VAR}` convention (see models.embeddingModel and `${SCHOLARCHAIN_EMBEDDING_MODEL_ID}` in infra/config). Report the variable names you expect infra to provide.

## Also
- Stable IDs, serialization and schema versions: if the config schema has a version, bump it as the conventions require.
- The embedding model version label (EmbeddingModelVersion lives in modules/rag) is rag-engineer's. Do not change rag.
- Feature tests in modules/core/src/test that would fail if the contract broke:
  - a missing provider is refused;
  - an unknown provider is refused;
  - voyage without its section is refused;
  - a key-looking value in `apiKeySecretArn` is refused;
  - out-of-range batch and rate values are refused;
  - a valid bedrock config loads and a valid voyage config loads.
- `sbt check` must pass, with its exact output in the report. If existing tests in other modules break because they lack the new key, list them with owners. Do not edit outside modules/core. If the repository cannot pass `sbt check` without other owners' fixture updates, return BLOCKED-ON with the exact list, and keep your core change complete.

## Limits
- Write only modules/core/**. No AWS calls.
- Return the common report contract.
