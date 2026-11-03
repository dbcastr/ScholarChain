# Phase 08 repair 01: embedding queue and worker configuration

## Finding routed

- Source: storage-engineer, agent-report-02.md, `STATUS: BLOCKED-ON domain-engineer`.
- Need: a `core` configuration contract for the SQS embedding queue and worker bounds (queue and DLQ URLs, max receives, visibility timeout, long-poll wait, receive batch size, per-run enqueue cap, worker max messages, max duration, concurrency), plus a cross-field long-poll vs HTTP timeout rule.
- Also open from agent-report-02.md: `sbt -batch check` was killed for low memory (not a test failure). The orchestrator found an idle sbt server holding about 1 GB with swap full and shut it down (`sbt --client shutdown`), after which available memory rose from about 2.3 GB to 3.9 GB.

## Owner and change

- domain-engineer added `EmbeddingQueueConfig` and `EmbeddingWorkerConfig` to `ScholarChainConfig` with `EmbeddingConfigSuite` (22 tests); see agent-report-03.md.
- The agent was interrupted when the Claude Code session exited and was resumed from its transcript.

## Rerun evidence

- `sbt -batch check` exit=1: core 243/243 on Scala 3 and 2.13; the only failure is `scholarchain.storage.StorageComponentsSuite.initializationError`, because the storage-owned config fixture lacks the new required sections (agent-report-03.md, TEST RESULTS).

## Next routing

- storage-engineer (fresh context): add the sections to its fixture and test env, wire `fromConfig` for `EmbeddingQueueBounds` and `EmbeddingWorkerBounds` in `StorageComponents`, and get `sbt -batch check` passing.
