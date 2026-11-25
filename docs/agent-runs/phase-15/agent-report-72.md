# Phase 15 agent report 72: domain-engineer, embedding provider configuration contract (work order 38)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report.

STATUS: BLOCKED-ON (fixtures owned by others; the core contract is complete)
OWNER: domain-engineer

## Change (modules/core only)
- New file: EmbeddingProviderConfig.scala. Rewritten: `ModelsConfig` in ScholarChainConfig.scala, plus a cross-section rule in `ScholarChainConfig.from`.
- New suite: ModelsConfigSuite, 21 tests passing. The core example YAML gains `embeddingProvider: "bedrock"` and `bedrock.embeddingRequestsPerMinute: 60`.
- `configVersion` stays `scholarchain-config-v1`. Repository convention: required sections added under v1, such as embeddingQueue and ragRuntime. Stable IDs and wire records are unchanged.

## Contract
- `models.embeddingProvider`: `bedrock` | `voyage`. Required, no default. A literal or one `${SCHOLARCHAIN_...}` placeholder.
- `models.embeddingModel`: unchanged. Under voyage it must match `voyage-[a-z0-9][a-z0-9.-]{0,62}`; under bedrock it must not start with `voyage`. Exact model support stays in rag's EmbeddingFamily.
- `models.bedrock.embeddingRequestsPerMinute`: 1..6000, required under bedrock (Titan: 60).
- `models.voyage.*`, required under voyage, with unknown keys refused:
  - `apiBaseUrl`: https, no trailing `/`;
  - `apiKeySecretArn`: exactly one placeholder, resolving to a Secrets Manager ARN, with no credential-shaped secret name;
  - `maxTextsPerRequest`: 1..1000;
  - `maxTokensPerRequest`: 1..1,000,000, and at most tokensPerMinute;
  - `requestsPerMinute`: 1..6000;
  - `tokensPerMinute`: 1..48,000,000;
  - `requestTimeoutSeconds`: 1..300.
- Suggested course values: 1000 requests per minute and 8,000,000 tokens per minute, half of Tier 1.
- The inactive provider's section is optional, but validated if present.
- Under voyage: `s3Vectors.dimension` must be in {256, 512, 1024, 2048}, and the secret ARN's account and Region must equal `application.awsAccountId` and `application.region`.
- Scala API:
  - `ModelsConfig(embeddingModel, synthesisModel, verificationModel, embedding: EmbeddingProviderConfig)`;
  - sealed `BedrockEmbeddingConfig` | `VoyageEmbeddingConfig`;
  - `EmbeddingProvider.{Bedrock, Voyage}`;
  - `ModelsConfig.checkEmbeddingDeployment(...)`.
- Environment variables:
  - `SCHOLARCHAIN_VOYAGE_API_KEY_SECRET_ARN`, required whenever a voyage section is present;
  - `SCHOLARCHAIN_EMBEDDING_PROVIDER`, recommended;
  - `SCHOLARCHAIN_EMBEDDING_MODEL_ID`, existing.

## Validation
- `sbt check` exit 1, at `checkDeployConfig`: infra/config/scholarchain-config-course.yaml lacks `models.embeddingProvider`. The format check and compilation of all modules passed.
- Diagnostic `sbt test`:
  - core 402/402; entity-resolution, hadoop, spark and tests/adversarial pass;
  - rag 206/290, services 108/200 and storage 58/456 failed. Every failure traces to the missing key in test fixtures.

## Blocked on
- infra-engineer: the course config and the 3 byte-identical input files.
- rag-engineer: the rag-config-v1.yaml fixture, which also fixes services.
- storage-engineer: the storage-config-v1.yaml fixture.
- build-engineer: project/DeployConfig.scala dummyValues for new placeholders.

## Risks
- `requestTimeoutSeconds` is not tied to the SQS visibility rule. If rag batches many messages per Voyage request, core may need a rule revision.
- With both sections in one file, the voyage placeholders must resolve even under bedrock.
