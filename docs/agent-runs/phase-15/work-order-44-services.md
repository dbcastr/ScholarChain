# Phase 15 work order 44: service-engineer, wire the configured embedding provider into the runtime services

Issued by the orchestrator on 2026-11-24 under decision-14. Inputs: agent-report-76 (rag API, "Services API" section), agent-report-74 (storage guard), agent-report-75 (infra: SCHOLARCHAIN_VOYAGE_API_KEY injected into query-api and query-worker only, under voyage).

**Only one agent runs at a time.**

## Task (modules/services only)
1. **Use the configured client.** In AwsRuntime.engineFor (modules/services/src/main/scala/scholarchain/services/runtime/AwsRuntime.scala, about :54-65), replace `BedrockEmbedder.fromConfig(...)` with `scholarchain.rag.embedding.EmbeddingClients.fromConfig(c.config.scholarChain, creds, sys.env)`.
   - Add the returned AutoCloseable to the closed clients.
   - Treat Left as a startup failure, with no secret in the message.
2. **Pass the client as a QueryEmbedder.** Change Composition.engine's `embedQuery` function parameter to `embedder: QueryEmbedder`, and pass the client to `CollaborationWorkflow.forErRun(...)`, so that the embedder's own model label is checked by rag's guard.
3. **Health and readiness.**
   - A Voyage misconfiguration (missing key, model mismatch) must stop the service from starting or becoming ready, consistent with how the services treat other startup Lefts today.
   - Only query-api and query-worker open the embedder. jobs, evidence, explain and graph must not need the key. Keep that true.
   - Logs and errors must never contain the key.
4. **Tests in modules/services/src/test:**
   - a voyage config with the key present opens the Voyage client;
   - a missing key gives a startup failure, with the key absent from the output;
   - a bedrock config behaves as before;
   - the non-embedding services start without the key;
   - redaction.
   - Use rag's fixtures or fakes. No network.
5. `sbt -batch check` once at the end, with its exact output in the report. It was green after rag-engineer (agent-report-76).

## Limits
- Write only modules/services/**. No AWS or Voyage calls.
- Return the common report contract.
