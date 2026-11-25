# Phase 15 work order 40: storage-engineer, model-binding guard and model filter for S3 Vectors

Issued by the orchestrator on 2026-11-24 under decision-14. Background: agent-report-71 (your work order 39 analysis). The orchestrator chose **option (ii): a separate `<base>-v2` index set for Voyage**.

## Task 0 (added after agent-report-72)
Update the test fixture `modules/storage/src/test/resources/scholarchain/storage/storage-config-v1.yaml` for the new required core keys. Add under `models`: `embeddingProvider: "bedrock"` and `bedrock: { embeddingRequestsPerMinute: 60 }`. The contract is in agent-report-72. With that, the 58 failing storage tests should pass: StorageComponentsSuite, LoaderCliSuite, RecordRunManifestSuite, LoaderScaleSuite and QueryJobQueueSuite.

## Task (modules/storage only)
1. **`VectorIndexBinder.boundModel(spec): Either[StorageError, Option[String]]`.** A read-only lookup of the `vector-index-binding/<index>` ArtifactRegistry record (next to IndexState.scala:49).
   - Add a convenience check over a configured index catalog plus an expected model label. It returns a typed error naming each index bound to a different model.
   - An unbound (empty) index is acceptable. The first write binds it.
   - rag-engineer and service-engineer will call it at startup, so keep the API small and document it.
2. **`VectorQueryFilters.modelVersion: Option[String] = None`.** Append it at the end so existing callers compile unchanged. Render it as an equality filter on the filterable `modelVersion` metadata key. rag-engineer will set it on every runtime query.
3. **Feature tests in modules/storage/src/test, using the local fakes:**
   - the binding check passes for a matching model and for an unbound index;
   - it fails for a mismatched model;
   - the filter is rendered when set and absent when None;
   - a query with a modelVersion filter does not return vectors of another model in the fake.
4. `sbt check` passes, with its exact output in the report.

## Limits
- Write only modules/storage/**. No AWS calls.
- No change to the ID formulas, the binder's write semantics, or existing records.
- Return the common report contract, with the final API signatures for consumers.
