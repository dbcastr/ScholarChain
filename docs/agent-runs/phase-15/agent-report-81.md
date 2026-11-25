# Phase 15 agent report 81: rag-engineer, review-19 findings 1-3 (Voyage client time bounds) (work order 49)

Archived by the orchestrator on 2026-11-25, condensed from the agent's final report.

STATUS: COMPLETE
OWNER: rag-engineer

## Fixes (modules/rag: EmbeddingClient, VoyageEmbedder, EmbeddingClients, one line in BedrockEmbedder)
1. **One deadline per received batch.**
   - `embedDocuments` sets one deadline. Every request group, every per-text retry after a 400, every attempt and every backoff share it.
   - A text whose turn comes after the deadline fails as Transient without a request, counted in budgetRefusals.
   - The comments are corrected.
2. **Whole HTTP exchange bounded.**
   - `JdkHttpPort.post` uses `sendAsync` with a `BoundedBody` subscriber and `.get(timeoutMs)`, which covers connect, send, headers and the full body.
   - On timeout, the subscription and the exchange are cancelled, and the result is classed as Retryable. Oversized bodies are refused.
3. **Query attempt bound** = min(requestTimeoutSeconds × 1000, apiCallAttemptTimeoutMs). No new config key.
   - The VoyageEmbedder constructor gains `queryAttemptTimeoutMs`; its only caller is EmbeddingClients.voyage.
   - The Bedrock query policy uses the same min, with no behaviour change.
- **Unchanged:** the API surface used by services (EmbeddingClients.fromConfig/of/voyage, QueryEmbedder), prompts, and model labels.

## Validation
- **`sbt -batch check`: exit 0, markTestRun touched.** Totals: 402, 402, 159, 224, 507 (2 ignored), rag 445 (3 ignored; was 436), 125, 15, 137, 286, 5.
- New: VoyageTimeBoundsSuite 8/8 (loopback server that stalls the body or the headers) and QueryEmbeddingBoundSuite 1/1. Each test fails without its fix.
  - A refused batch's per-text retries stay within one budget, with 4 budget refusals.
  - A stalled body ends at the bound (about 1 s instead of about 60 s).
  - A stalled query ends at the query bound and gives SEMANTIC_UNAVAILABLE (abstention), not a timeout.
- VoyageEmbedderSuite 21/21, BenchmarkSuite 24/24, PlannerInjectionSuite 11/11, VerifierSuite 7/7.

## Risks
- Texts left unsent at the deadline are redelivered by SQS, each using one receive. This is the intended trade-off.
- The three real-socket tests depend on timing; the margins are generous.
