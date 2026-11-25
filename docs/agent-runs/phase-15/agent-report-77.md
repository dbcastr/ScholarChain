# Phase 15 agent report 77: service-engineer, configured embedding provider in the runtime services (work order 44)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report.

STATUS: COMPLETE
OWNER: service-engineer

## Change (modules/services)
- **New: QueryEmbedding.scala.**
  - `open(env)(opened)` prefixes a Left with `query embedder:` and redacts the key. If opening throws, only the exception class name is reported.
  - `redact(text, env)` replaces SCHOLARCHAIN_VOYAGE_API_KEY, as given and trimmed, with `<redacted>`.
- **AwsRuntime:**
  - the embedder is now `QueryEmbedding.open(env)(EmbeddingClients.fromConfig(cfg, creds, env))`, closed with the other clients;
  - env is threaded from ServiceProcess;
  - openers are lazy;
  - `common` closes its clients on a storage failure.
- **Composition:**
  - `engine(..., embedder: QueryEmbedder, ...)` runs `checkEmbeddingModel` first, then `forErRun(..., embedder, ...)`;
  - new `opening`, `openEngine`, `Openers`, `service`, `openWorker`, all with reverse-order close on failure;
  - only QueryApi opens the job queue and the engine; GraphApi opens only the graph executor; Jobs, Evidence and Explain open nothing more.
- **ServiceProcess:** `startupFailedLine`, with the reason redacted.
- **CompositionSuite:** the guard now stops the fixture's unsupported model `embed-test` first. The assertion was updated.

## Validation
- **`sbt -batch check`: exit 0, markTestRun touched.** services 224 (+9 QueryEmbeddingSuite); every other module unchanged and green; checkDeployConfig OK.
- **QueryEmbeddingSuite covers:**
  - voyage with a key: one query POST, input_type query, Bearer;
  - the voyage engine guard;
  - a missing or blank key: startup refused, nothing opened, the key never shown;
  - bedrock as before;
  - a provider mismatch in both directions;
  - the four other services start under voyage with no key;
  - redaction, including a 401 that echoes the headers.
- No route, status, timeout or auth change. A startup Left gives one `startup_failed` line and exit 1, before readiness.

## Risks
- The AWS client constructors are still untested offline. The composition logic is tested.
- The -v2 indexes are empty until a Voyage run. A Titan-bound index under a voyage config refuses startup, as intended, so the deploy order in agent-report-75 must be followed.
- An invalid key is detected only on the first query.
