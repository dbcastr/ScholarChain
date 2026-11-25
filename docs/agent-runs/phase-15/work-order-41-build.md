# Phase 15 work order 41: build-engineer, deploy-config dummy values for the embedding-provider placeholders

Issued by the orchestrator on 2026-11-24 under decision-14. Background: agent-report-72 (the new core contract).

## Task
`project/DeployConfig.scala` `dummyValues` (checkDeployConfig) must resolve the placeholders that infra-engineer will add to infra/config/scholarchain-config-course.yaml (work order 43, which follows). Fixed names:
- `SCHOLARCHAIN_EMBEDDING_PROVIDER`: dummy `bedrock`. It is consistent with the existing dummy `SCHOLARCHAIN_EMBEDDING_MODEL_ID` (a Titan ID), so the dummy config takes the bedrock path.
- `SCHOLARCHAIN_VOYAGE_API_KEY_SECRET_ARN`: dummy `arn:aws:secretsmanager:us-east-1:000000000000:secret:scholarchain-dummy-voyage-api-key`. Use the account and Region the other dummies use. If the dummy application account or Region differ from 000000000000 / us-east-1, match them and say so.

Infra will use a literal `https://api.voyageai.com/v1` for `apiBaseUrl`, so no placeholder is needed for it.

## Validation
- Add or adjust a build-policy test, if one exists for dummyValues.
- `sbt check` will still fail at checkDeployConfig until the course YAML has the new keys (infra, work order 43). It also fails in rag and storage tests until their fixtures are updated (work orders 40 and 42).
- Run `sbt check` anyway and report its exact output. Confirm the failures are only those known ones.

## Limits
- Write only project/** (build structure). No AWS calls.
- Return the common report contract.
