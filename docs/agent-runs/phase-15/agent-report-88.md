# Phase 15 agent report 88: rag-engineer, read-only: does the 10K rerun reuse or duplicate the -v2 vectors? (work order 56)

Archived by the orchestrator on 2026-11-25, condensed from the agent's final report.
- Orchestrator verification (read-only):
  - scripts/run-bounded-pipeline.sh:570-625 judges the run only by the Step Functions execution status (PASS on SUCCEEDED). There is no vector-count or `written` gate.
  - In p15-10k-05, embed-work session 2 with an empty queue exited 0 (agent-report-85).

STATUS: COMPLETE
OWNER: rag-engineer

## Answer: the rerun **reuses** the 10,250 vectors; it is safe as is
- **Keys:** `ChunkId.of(entityId, sourceVersion=template, documentType, ordinal, textHash)` (StableIds.scala:490-515; SemanticUnits.scala:186-198). No run ID or code version is in the key; runId and textRef are metadata only (VectorModel.scala:51-75).
  - `git diff --stat 1948e70 HEAD -- modules prompts datasets` is empty, and the config diff changes only maxRecords.
  - Same text gives the same keys. Selection is a total order ending with the chunk ID (EmbeddingSelection.scala:125-126, 253-335).
- **Enqueue:** a key with the same textHash and model is Unchanged (IndexState.scala:240-270). It is refreshed in place with the new run's metadata, without embedding (EmbeddingEnqueuer.scala:188-266; VectorWriter.scala:66-76, 165-200), and recorded as `EMB#DONE METADATA_REFRESHED`.
  - **Expected summary: `enqueued 0, already 0, unchanged 0, refreshed ≈10250`.** No Voyage tokens; embed-work `received 0`, exit 0. The indexes stay at 10,250 vectors, now owned by the new rag run.
- **No conflicts:** manifests and text documents are run-scoped; a second binding with the same model gives AlreadyBound; EXISTING_CONFLICT needs a different textHash under the same key, which cannot happen.
- **No per-index vector cap** on the pipeline path (MaxVectorsCap 12,000 applies only to integration `it-*` indexes).
- **Retrieval:** semantic queries have no runId filter (Evidence.scala:73-80; the services binding has no rag run). If some text did change, old-run vectors would stay retrievable as descriptive context only. Exact metrics come from Neptune, and evidence IDs stay consistent (SemanticContext.scala:287).

## Checks for the rerun (deploy-engineer)
- embed-enqueue: expect `enqueued 0`, `refreshed ≈10250`. **Any `enqueued > 0` means Spark or ER nondeterminism.** Report it rather than accept it silently.
- embed-work: expect `written 0`. The ≥10,000-vector evidence is then `refreshed` (ledger METADATA_REFRESHED under the new rag run) plus p15-10k-05's 10,250 writes.

RISKS:
- Spark and ER byte-determinism is assumed, not verified.
- embed-enqueue refresh duration is unverified (expected below 671.6 s).
- The services must be rebound to the new graph run after a successful NeptuneLoad.
- A later hardening option (not needed now): a rag-run binding plus a runId query filter (domain, infra, service and rag engineers).
