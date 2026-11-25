# Phase 15 agent report 74: storage-engineer, model-binding guard and model filter (work order 40)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report. The run was interrupted by the WSL crash, then resumed alone; the partial edits were intact.

STATUS: BLOCKED-ON (storage done; `sbt check` stops at checkDeployConfig on infra's course YAML)
OWNER: storage-engineer

## Change (modules/storage)
- Fixture storage-config-v1.yaml: `embeddingProvider: "bedrock"` and `bedrock.embeddingRequestsPerMinute: 60`. The 58 previously failing storage tests pass.
- IndexState.scala: a read-only binding lookup and catalog check. VectorModel.scala: `VectorQueryFilters.modelVersion`.
- New suite: IndexModelBindingSuite, 10 tests.

## API for consumers
```scala
// VectorIndexBinder (StorageComponents.indexBinder)
def boundModel(spec: VectorIndexSpec): Either[StorageError, Option[String]]
def checkModel(catalog: VectorIndexCatalog, expectedModel: String)
    : Either[ModelBindingCheckError, Vector[IndexModelBinding]]
// ModelBindingCheckError: InvalidModel | Mismatched(expectedModel, vectorBucket, indexes) | Unreadable(indexName, cause)
// VectorQueryFilters(..., runId, modelVersion: Option[String] = None) -> {"modelVersion":{"$eq":m}}
```
- An unbound index passes.
- A different model fails, and so does the same model with a different binding hash.
- An unreadable or malformed binding fails closed.
- The check never writes.
- Suggested startup call: `components.indexBinder.checkModel(components.vectorCatalog, label)`. On Left, refuse to start. Set `modelVersion = Some(label)` on every runtime query.

## Validation
- `sbt -batch storage/test`: Passed 507, Failed 0, Ignored 2 (the AWS integration suites).
- `sbt -batch check`: exit 1 at checkDeployConfig, the same 4 violations as agent-report-73 (course YAML lacks the keys). The format and compile steps passed.

## Risks
- `checkModel` refuses the Titan-bound v1 catalog under a Voyage label, as intended. Protection depends on rag and services calling it and setting the filter.
- The live S3 Vectors `$eq` behaviour matches the fake by assumption.
