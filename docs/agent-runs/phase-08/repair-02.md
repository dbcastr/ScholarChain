# Phase 08 repair 02: code-review findings (review-report.md, REQUEST_CHANGES)

## Orchestrator verification

- Finding 3 confirmed by the orchestrator: `modules/rag/src/test/scala/scholarchain/rag/text/TextSuite.scala` is 1 byte, modified 2026-11-02 22:09:16, before the passing `sbt check` (markTestRun 22:25:57). agent-report-05.md's claims about guard and TextBuilder tests were therefore not backed by a test in that run.
- Finding 4 confirmed: `modules/rag/src/test/scala/scholarchain/rag/scratch/ScratchSuite.scala` is 1 byte.

## Routing (sequential; one sbt process at a time)

| Order | Owner | Findings | Change |
|---|---|---|---|
| 1 | domain-engineer | 9 | Cross-field rule tying `embeddingQueue.visibilityTimeoutSeconds` to worst-case batch processing time |
| 2 | build-engineer | 1 | `--exclude-tags=AwsIntegration` on rag/Test; forked opt-in `ragIntegration` configuration; checkBuildPolicy drift check |
| 3 | storage-engineer | 5, 6, 7, 10 (storage), plus fixture fallout from 1 | Verify queue on worker startup; metadata refresh or explicit handling when text and model are unchanged but filter metadata changed; refuse dot/empty pointer segments; de-flake concurrency test |
| 4 | rag-engineer | 2, 3, 8, 10 (rag), plus fixture fallout | Run-scoped opt-in ingestion with `it-*` indexes and cleanup; restore TextSuite with failing-if-broken tests; bind before embedding; de-flake concurrency test |
| 5 | code-reviewer | all | Re-review |
| — | human architect | 4 | Delete the leftover ScratchSuite.scala file and its directory (agents are blocked from deleting) |

## Rerun evidence

Recorded in the following agent reports and the re-review.
