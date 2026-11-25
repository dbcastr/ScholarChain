# Phase 15 review report 19: code-reviewer, decision-14 change set (work orders 38, 40-45) (APPROVE)

Archived by the orchestrator on 2026-11-24, condensed from the reviewer's report.
- Scope: 53 tracked files (diff sha256 5f7a820e58e66ec342bcbe7f0f9f01c9f8976ec82ffaf2d9c49ca65bc8b74cb1, confirmed) plus 14 untracked files. The deployed config is byte-identical to the 10k input (242b7b7f…).

VERDICT: APPROVE (no critical or major findings)

## Verified
- **Ownership:** every file is in its owner's territory.
- **Secrets:**
  - no secret version or value in Terraform (foundation.tf:391-399);
  - execution-role GetSecretValue on the Voyage secret only, and only under voyage (iam.tf:100-109);
  - injection only into query-api, query-worker and embed-work, only under voyage (compute.tf:102-118), tested both ways;
  - core refuses literal or credential-shaped values;
  - redaction in VoyageApiKey, HttpPost, OutputRedactor and QueryEmbedding;
  - failure messages carry only the status or the exception class;
  - redirects disabled.
- **Model isolation:**
  - modelVersion is set on every runtime query (SemanticContextBuilder:199-204, BoundedIngestion sampleQueries);
  - the guard runs in the services, the CLI (exit 8 before any receive) and the bounded path;
  - Terraform ties the provider to the index set and the placeholders (config.tf:214-246);
  - S3 Vectors grants cover the active set only (iam.tf:39).
- **Plan risk:** the v1 index addresses are kept; no stateful replacement; worst case 709 min, pinned by tests; visibility 320,000 ms under 1,200 s.
- **RetryingEmbedder removal:** safe.
- **New suites:** non-vacuous.

## Findings (minor)
1. **rag, EmbeddingClient.scala:289-295, :332.** After a 400 on a coalesced batch, each per-text retry gets a fresh 320 s budget, so one received batch can take about 3,520 s. That is beyond the visibility timeout and the task bound, causing redelivery mid-processing. The comment at :163-167 is false on this path. Fix: one deadline across the whole embedDocuments call.
2. **rag, VoyageEmbedder.scala:104, :113.** `HttpRequest.timeout` stops at the response headers, so a stalled body read has no deadline. A thread can block without bound. Fix: bound the whole exchange (sendAsync().get(timeout), or a read deadline).
3. **rag, VoyageEmbedder.scala:278, :289; EmbeddingClients.scala:102.** Query embedding under voyage uses requestTimeoutSeconds (60 s) as its attempt bound; Bedrock used 20 s. The client time limits are 23-45 s, so a slow query gives a 504 instead of an audited abstention. Fix: min(requestTimeoutSeconds, apiCallAttemptTimeoutMs) for queries.
4. **infra, variables.tf:1151.** The token-overshoot wording is understated about 4× under voyage (10 × 32,000 tokens).
5. **infra, locals.tf:230 and README.md:716.** Both cite the removed `AwsRuntime.engineFor`.

## Risks
- **Bedrock-state throughput is below 60 requests per minute.** The limiter does not bank idle time and slices are serial. A bedrock run of 9,250 probably needs more than 3 sessions, and the stale Titan messages would also be embedded.
- **Per-process limiters:** query-api, query-worker and embed-work each pace to 60 requests per minute against one account quota.
- **Request-level Voyage 4xx** (404, 402, 422) is classed as Refused and dead-lettered per text without stopping at `--max-dead-letters`. A misconfiguration could move the queue to the DLQ. Bedrock behaves the same.
- **Legacy function overloads** cannot be checked by the guard; nothing in production uses them.
- **No docs/** page mentions Voyage** (third-party egress); documentation-engineer should follow up.
- **Deploy B:** the -v2 indexes are empty until the first run.

## Orchestrator routing
- Findings 1-3 do not affect Deploy A (bedrock state). They go to rag-engineer, and findings 4-5 to infra-engineer, in the Deploy B commit, together with the voyage flip (work order 46).
- The reviewer re-reviews that commit.
