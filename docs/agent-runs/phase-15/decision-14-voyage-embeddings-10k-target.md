# Phase 15 decision 14: add Voyage AI voyage-4-lite as a selectable embedding provider; aim for at least 10,000 vectors (recorded by the orchestrator, 2026-11-24)

Context: p15-10k-04 failed at EmbedWork session 2 (agent-report-70). Bedrock Titan Text Embeddings V2 on-demand is capped at 60 requests per minute (L-26C560CE, not adjustable). Throttled retries used up SQS receives, and 35 messages were dead-lettered. Result: 7,316 of 9,250 vectors.

## Human statements (verbatim)
- "I already have instructor aproval and the deadline is now sunday night."
- "Lets go with voyage. Then lets try to reach the 10,000 vectors target. And I will opt out of training on the voyage account."
- Earlier in the same exchange: "I don't want to get rid of our bedrock configuration due to requirements but can we have both setup but only 1 running?"

## Decisions
1. **Instructor approval for a non-Bedrock embedding endpoint: obtained** (human statement). This meets spec line 423: "Amazon Bedrock or an instructor-approved model endpoint". The approval is recorded on the human's word; the human holds the evidence.
2. **Deadline: Sunday 2026-11-29, night** (was Wednesday 2026-11-25, 23:00 CST).
3. **Embedding provider is a configuration switch with exactly one provider active per deployment:**
   - `bedrock` uses Titan V2, as today, and remains a supported, tested provider.
   - `voyage` uses voyage-4-lite at 1024 dimensions with float output, through the Voyage API. The key is held in AWS Secrets Manager.
   - Pipeline embedding (embed-work) and query-time embedding always use the same provider and model version. Vectors from one model are never searched with query vectors from the other.
   - The course environment selects `voyage` once the change is deployed.
4. **Vector target: at least 10,000 real vectors per run** (spec line 463).
   - The orchestrator proposes a selection target of 10,250 and a hard bound of 10,500, so that a few rejects still leave at least 10,000.
   - Both values replace decision-08's "up to 10k" upper bound for Voyage runs.
   - The human may override these numbers at plan review.
   - Real units only; no padding. 78,785 eligible units exist at 10K (agent-report-70).
5. **Data protection:** the human opts the Voyage organisation out of training (zero-day retention) before the first Voyage run. The orchestrator asks for confirmation at the pipeline approval.
6. **Secret handling:**
   - Terraform creates the secret resource with no value.
   - The human writes the API key value outside the repository.
   - No agent reads, prints or passes the key.
7. **Process:** at most 2 subagents run in parallel (decision-08). Round 1 is domain-engineer (configuration contract) and storage-engineer (read-only vector-index analysis).
   - **Amended later the same day.** WSL crashed while build-engineer (work order 41) and storage-engineer (work order 40) were both running sbt. Human instruction (verbatim): "maybe we should let this run 1 agent at a time? continue work".
   - **From then on, only one subagent runs at a time.** Both interrupted agents are resumed one after the other, each from its saved transcript, with partial work kept.

## Rate figures (Voyage documentation, read 2026-11-24 through the web-fetch agent; pages dated 2026-08 to 2026-11)
- voyage-4-lite, Tier 1: 2,000 requests per minute, 16M tokens per minute.
- Per request: at most 1,000 texts and 1M tokens.
- Dimensions 1024 (default), 256, 512 or 2048.
- Price: USD 0.02 per million tokens; the first 200M tokens are free.
- Training opt-out gives "zero-day retention".
