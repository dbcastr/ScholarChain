# Phase 15 work order 49: rag-engineer, review-19 findings 1-3 (Voyage client time bounds)

Issued by the orchestrator on 2026-11-25 under decision-14. The findings are in review-report-19 (read it). The background is your agent-report-76.

Status:
- Deploy A (bedrock state, b8e1019) is live (agent-report-80).
- The human has written the Voyage key into the secret: one version, AWSCURRENT, checked through DescribeSecret metadata only.
- The human reports the training opt-out is done.
- These fixes go into the Deploy B commit, together with infra's voyage flip (work order 46, next).

**Only one agent runs at a time.**

## Findings to fix (modules/rag only)
1. **One deadline per received batch** (EmbeddingClient.scala:289-295 with :332; the false claim at :163-167 and :176-179).
   - Today, after a 400 on a coalesced batch, each per-text retry starts a new chain with a fresh 320 s budget, so one batch can run about 3,520 s, past the 1,200 s visibility timeout and the task bound.
   - Carry **one deadline across the whole embedDocuments call, including splits and per-text retries**, so that a received batch always stays inside the per-message limit that core's visibility rule assumes.
   - Make the code comment true, and add a test proving the bound on the split path.
2. **Bound the whole HTTP exchange** (VoyageEmbedder.scala:104, :113).
   - `HttpRequest.timeout` stops at the response headers, so a body that stalls mid-read blocks with no deadline.
   - Bound the full exchange, including reading the body: for example `sendAsync(...).orTimeout(...)` / `.get(timeout)`, or a deadline-checked read. Cancel or close on timeout.
   - Add a test with a fake port or server that stalls the body, proving the attempt ends at the bound and is classed as transient.
3. **Shorter query-time attempt bound** (VoyageEmbedder.scala:278, :289; EmbeddingClients.scala:102).
   - Query embedding under voyage uses requestTimeoutSeconds (60 s); Bedrock used apiCallAttemptTimeoutMs (20 s).
   - Client time limits are 23-45 s, so a slow query gives a 504 instead of the audited abstention.
   - Use `min(requestTimeoutSeconds, storageRuntime.http.apiCallAttemptTimeoutMs)` for query attempts, or an equivalent existing bound. If a new config key is truly needed, stop with BLOCKED-ON domain-engineer instead.
   - Add a test that a slow query embedding ends within the query bound and yields SEMANTIC_UNAVAILABLE (abstention path), not a timeout error.

## Also
- Do not change the API surface service-engineer uses (EmbeddingClients.fromConfig, QueryEmbedder), unless it is unavoidable. If you change it, say exactly how.
- `sbt -batch check` once at the end, with its exact output in the report.

## Limits
- Write only modules/rag/**. No AWS calls, no live Voyage calls, and no key anywhere.
- Return the common report contract.
