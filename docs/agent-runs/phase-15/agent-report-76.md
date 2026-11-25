# Phase 15 agent report 76: rag-engineer, Voyage provider, batching, Titan pacing, model guard and filter, caps (work order 42)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report.

STATUS: COMPLETE
OWNER: rag-engineer

## Change (modules/rag; prompts untouched)
- **New files:**
  - EmbeddingClient.scala: interfaces, call policy, a paced and retrying client, and a merge adapter for concurrent worker calls;
  - EmbeddingClients.scala: provider selection;
  - EmbeddingRateLimiter.scala: requests and tokens per minute, fake-clock testable;
  - VoyageEmbedder.scala: key handling, a JDK HttpClient port (no new dependency), codec.
- **Modified:**
  - EmbeddingModelVersion: VoyageText4Lite family, label `voyage-4-lite/voyage-codec-v1/dim-1024/norm/float`; the provider and family must match.
  - BedrockEmbedder: also an EmbeddingClient; paced; richer stats.
  - EmbeddingCli and EmbeddingCommands: configured client; key read at startup; model guard; key redaction; embedding summary.
  - BoundedIngestion: EmbeddingClient types; guard; model filter; MaxVectorsCap 12000.
  - SemanticContextBuilder and CollaborationWorkflow: QueryEmbedder; modelVersion on every search; `checkEmbeddingModel`.
  - EmbeddingSelection: MaxTargetCap 12000.
  - The rag-config-v1.yaml fixture gains the new keys.
- **Deleted (working tree only):** RetryingEmbedder.scala and its test, replaced by the new client.

## Validation
- **`sbt -batch check`: exit 0, all modules green, markTestRun touched.** checkDeployConfig OK (sha256 4ab25726…).
  - core 402 (×2), ER 159, rag 436 (3 ignored), storage 507 (2 ignored), services 215, plus 125, 15, 286 and 137, and the 5-test step.
  - New suites: VoyageEmbedderSuite 21/21, EmbeddingModelGuardSuite 3/3.
- **Covered:**
  - provider selection, with queries on the same provider;
  - request shape, batching limits and order recovery;
  - response checks;
  - 429/5xx retried in-process with 0 redeliveries, at unit and CLI level, for both Voyage and Bedrock;
  - the rate limiter;
  - the key never in logs or errors, even when echoed in a 401;
  - a missing key gives exit 3 before any receive;
  - Titan paced to 60 requests per minute with 0 throttles;
  - a mismatched binding gives exit 8 before any work;
  - the query filter;
  - caps of 10250 and 10500 accepted, 12001 refused;
  - Titan messages under a Voyage worker dead-lettered as MODEL_MISMATCH.
- **No core rule change needed.** The request bound sits inside the per-message limit (course: 320 s; worst case 960 s per batch, under the 1200 s visibility timeout). rag refuses `requestTimeoutSeconds` above apiCallTimeoutMs.

## Services API (work order 44)
- AwsRuntime.engineFor: replace `BedrockEmbedder.fromConfig` with `EmbeddingClients.fromConfig(config, creds, sys.env): Either[String, (ResilientEmbeddingClient, AutoCloseable)]`, and close the AutoCloseable.
- Pass the client (a QueryEmbedder) to `CollaborationWorkflow.forErRun(..., embedder: QueryEmbedder, ...)`; Composition.engine's `embedQuery` becomes `embedder: QueryEmbedder`.
- forErRun runs the model guard and returns Left on a mismatch.

## Risks
- With course `embeddingWorker.concurrency` 4, each request carries ≤ 4 texts: about 2,600 requests for 10,250 units, fine at 1000 requests per minute. Optionally set concurrency 10 (infra) for one request per receive batch.
- A 401/403 mid-session stops the session after one slice. An invalid key is detected only on the first request.
- The Voyage API facts were not re-checked against the docs (no web access). Notably, no `truncation` field is sent; texts over 32,000 characters are refused.
- Under bedrock, 10,250 units are unreachable at 60 requests per minute (infra guard ≤ 9,900).
