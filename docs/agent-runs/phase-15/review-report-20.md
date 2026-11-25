# Phase 15 review report 20: code-reviewer, Deploy B change set (work orders 46 and 49) (APPROVE)

Archived by the orchestrator on 2026-11-25, condensed from the reviewer's report.
- Scope: the tracked diff on HEAD 40813b1, sha256 e8340369d7a623fe806467da518be1ae95c6e971085a337a989530e7fd318a12 (12 files, confirmed), plus 2 new rag test suites.
- The deployed config and the 10k input are byte-identical, sha256 02091909aa85ddf4c5fb4a8fba37785116393fdf5020a8ae9bb35205429dcec9.

VERDICT: APPROVE (no findings)

## Verified
- **Review-19 finding 1 closed** (EmbeddingClient.scala:300, :317, :322-330, :374).
  - One deadline per embedDocuments call, shared by request groups and per-text retries. Attempts start only while they can finish.
  - Course budget 319,975 ms, under 1,200 s. Query and Bedrock document paths unchanged.
- **Finding 2 closed** (VoyageEmbedder.scala:115-144, :182-220).
  - sendAsync, BoundedBody and get(timeout) bound the whole exchange, with cancellation on timeout or interrupt (JDK 17).
  - Classification, the response-size bound, redirects-off and key redaction are intact.
- **Finding 3 closed.** The query attempt is min(provider, apiCallAttemptTimeoutMs) = 20,000 ms under voyage, with the constructor range-checked. Bedrock has no functional change.
- **The new tests would fail without the fixes.** Timing fragility is acceptable.
- **Infra:**
  - exactly 23 value lines; the rest is comments and descriptions;
  - finding 4 closed (81,920 tokens under bedrock, 320,000 under voyage, matching the rag code);
  - finding 5 closed (no `engineFor` reference remains).
- **Expected Deploy B plan, from code:**
  - key injected only into query-api, query-worker and embed-work (locals.tf:177, :222; compute.tf:209, :102-118);
  - `ReadVoyageApiKey` scoped to the one secret (iam.tf:102-109);
  - vector grants move to the -v2 set (iam.tf:39, :240, :484);
  - Titan InvokeModel removed under voyage (locals.tf:331, :347-348); the synthesis and verification profile grants stay;
  - no stateful replacement: both index sets use for_each independent of the provider; the preconditions hold; enable_nat is true;
  - **terraform_data.embedding_provider_binding will show as replaced. This is expected and stateless.**

## Risks (not findings)
- The voyage worst-case query embedding is about 22 s against a 21 s synchronous deadline and a 23 s minimum client limit. That is the same as Bedrock (parity), with little margin.
- Texts that miss the shared deadline are redelivered, each using one receive.
- Carried over: the -v2 indexes are empty until the first Voyage run; queue purge before p15-10k-05; switching back to bedrock needs its own apply; plan effects UNVERIFIED until plan.sh runs.
