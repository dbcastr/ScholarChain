# Phase 15 work order 42: rag-engineer, Voyage voyage-4-lite embedding provider, batching, Titan pacing, query-time selection, 10,000+ caps

Issued by the orchestrator on 2026-11-24 under decision-14 (read it first). Inputs:
- agent-report-70: why Titan failed;
- agent-report-71: storage analysis;
- agent-report-72: core contract, `ModelsConfig.embedding: EmbeddingProviderConfig`;
- agent-report-74: storage's model guard and filter API, archived when work order 40 completes.

**Only one agent runs at a time.**

## Voyage API facts (Voyage docs read 2026-11-24; re-check anything you depend on in the docs at https://docs.voyageai.com/reference/embeddings-api if you have web access; otherwise treat these as given)
- Request: `POST {apiBaseUrl}/embeddings` with header `Authorization: Bearer <key>` and JSON body `{"input": [texts], "model": "voyage-4-lite", "input_type": "document" | "query", "output_dimension": 1024, "output_dtype": "float"}`.
- Response: `data[i].embedding` (with `index`) and `usage.total_tokens`.
- Limits:
  - at most 1,000 texts and 1M tokens per request;
  - context 32,000 tokens per text;
  - Tier 1: 2,000 requests per minute, 16M tokens per minute.
- Errors: HTTP 429 on rate limit; 5xx are transient.

## Tasks (modules/rag and prompts/** only)
0. **Fixture:** `modules/rag/src/test/resources/scholarchain/rag/rag-config-v1.yaml` gets the new required keys (`embeddingProvider: "bedrock"`, `bedrock.embeddingRequestsPerMinute: 60`). Then the 206 rag and 5 services failures (agent-report-73) should pass.
1. **Provider abstraction.** One embedding interface used by:
   - embed-work (EmbeddingWorker and the TextEmbedder port);
   - the direct and bounded path (BoundedIngestion);
   - runtime query embedding (CollaborationWorkflow and SemanticContextBuilder).

   It is selected from `ModelsConfig.embedding`. BedrockEmbedder stays and is the bedrock implementation. Remove the concrete-type couplings (BoundedIngestion.scala:291, :319, :358, :417, :505; EmbeddingCommands.scala:606).
2. **Voyage family and label.** A Voyage `EmbeddingFamily` and `EmbeddingModelVersion` for voyage-4-lite at dimension 1024, codec label for example `voyage-codec-v1`, and normalization as Voyage returns it. The label must pass storage's grammar (IndexState.scala:11). A Voyage label differs from every Titan label, so the rag run ID and work IDs change (expected).
3. **VoyageEmbedder:**
   - JDK `java.net.http.HttpClient`, so no new dependency. If you believe one is needed, stop with BLOCKED-ON build-engineer.
   - Batched requests up to `maxTextsPerRequest` and `maxTokensPerRequest`.
   - `input_type` "document" for units and "query" at query time.
   - `output_dimension` = `s3Vectors.dimension`.
   - A client-side rate limiter honouring `requestsPerMinute` and `tokensPerMinute`.
   - 429 and 5xx retried in-process with bounded backoff, **without** letting a throttle use up an SQS receive.
   - Timeout from `requestTimeoutSeconds`.
   - The API key is read from env var `SCHOLARCHAIN_VOYAGE_API_KEY`: a fixed name, injected by ECS from Secrets Manager (work order 43). A missing or empty key fails at startup with a clear message that never prints the value.
   - The key is never logged, never put in an exception message, and redacted from any request dump.
   - Strict response validation: count, order (by index), dimension, finite values, no zero vector.
4. **embed-work batching.**
   - With Voyage, embed one receive batch, or several receive batches up to `maxTextsPerRequest`, in a single request instead of one call per text.
   - Keep idempotency, the ledger and the dead-letter semantics.
   - Check the core rule on visibility and call timeout (agent-report-72 risk). If batching needs a core rule change, stop with BLOCKED-ON domain-engineer and give the exact rule.
5. **Titan pacing (Bedrock stays usable).**
   - Pace Bedrock calls to `models.bedrock.embeddingRequestsPerMinute` (60) with a shared limiter.
   - Throttles are retried in-process instead of returning the message to the queue, so that a Bedrock run no longer burns SQS receives (the p15-10k-04 failure mode).
6. **Startup model guard and query filter.**
   - At pipeline and runtime startup, call storage's binding check (agent-report-74, work order 40): refuse to run if a configured index is bound to a model other than the configured one. An unbound index is fine.
   - Set `VectorQueryFilters.modelVersion` on every runtime vector query.
7. **Caps:**
   - raise `EmbeddingSelection.MaxTargetCap` and `BoundedIngestion.MaxVectorsCap` from 10000, to, for example, 12000;
   - keep a hard ceiling and justify it;
   - so that infra's course values of target 10250 and hard bound 10500 are accepted.
   - Keep the selection quotas consistent.
8. **Queued Titan messages.** A Voyage worker dead-letters leftover Titan messages as MODEL_MISMATCH (EmbeddingWorker.scala:444-452). Do not change that semantic. The human will purge the queue before the first Voyage run. Just confirm the behaviour in the report.

## Tests (modules/rag/src/test), all offline with fakes
- The provider is selected by config, and query embedding uses the same provider.
- Voyage request JSON shape: batching respects text and token limits; input_type document versus query; output_dimension.
- Response validation failures.
- 429 and 5xx retried without consuming a receive.
- The rate limiter enforces requests and tokens per minute (use a fake clock).
- The key is never present in logs or errors.
- A missing key fails at startup.
- Titan pacing.
- The startup guard refuses a mismatched binding.
- The query filter is set.
- The caps accept 10250 and 10500.

## Validation
- `sbt -batch check` once at the end, with its exact output in the report.
- Expected remaining failure: checkDeployConfig, if work order 43 (infra, course YAML) has not landed yet. Report exactly which failures remain.

## Limits
- Write only modules/rag/** and prompts/**. No AWS calls, no live Voyage calls, and no key anywhere.
- Return the common report contract, including the API the services must call (service-engineer, work order 44, is next).
