# Phase 15 agent report 73: build-engineer, deploy-config dummy placeholders (work order 41)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report. The run was interrupted by the WSL crash, then resumed alone; the partial edit was intact.

STATUS: COMPLETE (`sbt check` exits 1 only for the known reasons, owned by others)
OWNER: build-engineer

## Change: project/DeployConfig.scala (+31/-3)
- New dummies:
  - `SCHOLARCHAIN_EMBEDDING_PROVIDER` = `bedrock`;
  - `SCHOLARCHAIN_VOYAGE_API_KEY_SECRET_ARN` = `arn:aws:secretsmanager:us-east-1:000000000000:secret:scholarchain-dummy-voyage-api-key`.
- 3 negative self-test cases added to `DeployConfig.selfTest`. The loader must refuse:
  - an unknown provider;
  - voyage together with a Titan model ID;
  - a non-ARN secret reference.

## Validation
- `sbt check` exit 1 at checkDeployConfig, with 4 violations:
  - 2: the new placeholders are not yet used by the course YAML;
  - 2: the new self-test cases cannot pass while the course YAML lacks `models.embeddingProvider`.
- A diagnostic gate run against a scratch copy of the course YAML, with work-order-43-shaped `models` keys added: VERIFY ERRORS 0, 35 placeholders covered, self-test passes. So all 4 violations clear when infra adds the keys.
- Diagnostic `sbt test`:
  - only rag (206/290) and services (5/215) fail, all with `models.embeddingProvider` missing in the rag fixture (work order 42);
  - storage passes, including storage-engineer's partial work order 40 edits;
  - core 402/402.

## Assumptions and risks
- infra must use the provider **placeholder** (not a literal) and include a `voyage` section. Otherwise the dummy entries become unused and need a build-engineer rerun.
