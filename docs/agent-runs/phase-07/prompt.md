# Phase 07 work order

Owning agent: `storage-engineer` (`modules/storage/**`, sbt project `storage`). Gate agents: `code-reviewer`, and the human architect. Source: the course specification, "Phase 7: implement storage adapters and loading".

```text
Use the storage-engineer agent to implement ports, adapters, loaders, and contract tests for the ScholarChain storage layer.

Required adapters:

1. Ordinary S3
- Raw, curated, graph, semantic-context, reports, and logs prefixes.
- Versioned object keys and run manifests.
- Content hashes and source references.

2. Neptune
- Bulk loader manifests for Researcher, Work, Venue, Institution, Topic, and selected context nodes.
- Load AUTHORED, COAUTHORED_WITH, PUBLISHED_IN, AFFILIATED_WITH, HAS_TOPIC, RESOLVES_TO, DERIVED_FROM, and SUPPORTED_BY relationships as required by the implemented graph model.
- Store coauthor-edge properties including jointPublicationCount, firstCollaborationYear, lastCollaborationYear, selected time window, and evidence pointer.
- Store researcher collaboration metrics needed for bounded runtime lookup when appropriate.
- Use idempotent identifiers and parameterized openCypher queries.
- Give runtime services read-only graph credentials.

3. DynamoDB
- RunLedger table.
- EntityLinkCache table.
- QuerySession table.
- EvidenceBundle table.
- ArtifactRegistry table.
- Optional ResearcherMetricCache table when justified by access patterns.
- Explicit partition and sort keys.
- Conditional writes for idempotency.
- TTL only where data is genuinely disposable.

4. S3 Vectors
- Create and query vector-bucket and index abstractions.
- Store embeddings with stable vector keys and compact filterable metadata.
- Store long text or generated profiles in ordinary S3 and keep only references in vector metadata.
- Support metadata filters for researcher, year window, source, topic, institution, community, and document type when permitted by service limits.
- Batch writes, retry transient failures, and record rejected vectors.

5. Optional OpenSearch
- Only when the team implements hybrid lexical and vector retrieval or a measured hot tier.
- Define synchronization from durable S3 and S3 Vectors data.
- Do not make OpenSearch an undocumented second source of truth.

Required vector indexes:
- researcher-profile-v1
- collaboration-community-v1
- paper-abstract-v1
- collaboration-path-v1
- topic-institution-summary-v1

Required tests:
- Serialization and deserialization.
- Idempotent reload.
- Missing and malformed metadata.
- Duplicate vector keys.
- Neptune coauthor-edge endpoint and evidence validation.
- DynamoDB conditional-write behavior.
- Local fakes or test containers where possible.
- Bounded AWS integration tests behind an explicit profile.

Run sbt check and the bounded storage integration suite.
Report schemas, keys, indexes, metadata fields, batch sizes, retry policy, idempotency strategy, service limits captured from current documentation, and cleanup procedures.
```

Gate (from the specification):

- Long text is not stuffed into vector metadata.
- Neptune graph identifiers match Spark output identifiers.
- COAUTHORED_WITH edges can be traced to supporting work evidence.
- DynamoDB keys support stated access patterns.
- Loaders are idempotent.
- AWS integration tests are bounded and separately enabled.
- The reviewer approves schema and failure-handling behavior.

## Orchestrator constraints added to the work order

### Repository state at the start of the phase

- Phase 6 is ratified and committed (`f6cfcb5` spark-engineer, `d1dbb0d` human-gate). The tree is clean.
- `modules/storage/src/{main,test}/scala` are empty: this is a from-scratch implementation. `modules/storage/target/**` is generated and not evidence.

### Module, language, and dependency boundaries

- `storage` is Scala 3 (`Versions.scala` = 3.3.8) and may depend only on `core.jvm(Versions.scala)`. It must not depend on `hadoop`, `entityResolution`, `sparkAnalytics`, `rag`, or `services`. `rag` and `services` depend on `storage`, so nothing Hadoop- or Spark-shaped may enter its compile or runtime classpath (CLAUDE.md rule 3: Hadoop and Spark jars must not reach service images).
- The only declared dependencies today are `core` (which brings `upickle`) and `slf4j-api`. There is **no AWS SDK** on the classpath. Adding any dependency (AWS SDK v2 service clients for S3, DynamoDB, S3 Vectors, Neptune data plane, an HTTP client, a SigV4 signer, a container-test library) is a build change owned by build-engineer. Do not edit `build.sbt` or `project/**`.
- Spark exports are **Parquet**. Do not add a Parquet or Hadoop reader to `storage` to consume them. If loading needs a different export format from Spark (for example Neptune openCypher bulk-load CSV, or JSON Lines for DynamoDB and S3 Vectors loaders), that is a change in `modules/spark/**` and is `BLOCKED-ON spark-engineer` with the exact format specification (files, columns, typing, header rules, quoting, partitioning).
- `-Werror` is on. Any change to `modules/core/**` (for example a DynamoDB table-name or Neptune load-role configuration contract, a vector-metadata record, or a storage-key ID formula) is `BLOCKED-ON domain-engineer` with the exact fields, types, and validation rules. Configuration contracts live in `core`; do not define a parallel configuration record in `storage`.

### How to sequence the work so one session makes maximal progress

1. Do all SDK-free work now, inside `modules/storage/**`: ports (traits) for each store; pure key, layout, schema, and item-mapping logic; Neptune bulk-load manifest and openCypher query templates (parameterized, bounded depth, size, and timeout); DynamoDB table schemas, access patterns, and conditional-write semantics; S3 Vectors key and metadata mapping with a metadata-size and filterable-key budget; batching and a retry policy with a deterministic, injectable clock and backoff; rejected-record capture; and in-memory fakes that enforce the same semantics the real service enforces (conditional-check failure, duplicate keys, batch-size limits, metadata limits). Every required test above that can run against fakes runs in `sbt check`.
2. Build loaders against a format-neutral row source so that the format question above does not block them, and prove idempotent reload against the fakes.
3. If real SDK adapters, Spark export changes, or `core` contract changes are needed, return `STATUS: BLOCKED-ON` once, with **every** dependency listed together (owner, exact coordinates or fields, scope, and reason) so the orchestrator can route them in parallel. You will be rerun in a fresh context with the repairs in place to write the SDK adapters.

### Contracts to build on, not reinvent

- `core` already defines `GraphNode` (`graph-node-v1`), `GraphEdge` (`graph-edge-v1`), `CoauthorEdge` (`coauthor-edge-v1`), `ResearcherMetrics` (`researcher-metrics-v1`), `MatchDecision`, `EvidenceItem`, `EvidenceBundle`, `QueryPlan`, `AnswerResponse`, `RunManifest`, `Provenance`, `TimeWindow`, and the stable-ID functions in `scholarchain.core.ids`. Configuration: `StorageConfig` (raw, curated, graph, rag buckets), `NeptuneConfig` (endpoint, port, query timeout), `S3VectorsConfig` (vector bucket, logical name -> versioned index name), `RetrievalConfig`, `OperationsConfig`. Use these; vertex and edge IDs are the stable IDs from `core` and are never regenerated.
- Spark's descriptive load manifests are written by `modules/spark/src/main/scala/scholarchain/spark/exports/LoadManifests.scala` (`load-manifests/{neptune,dynamodb,...}.json` in each Spark run directory). Honor them: COAUTHORED_WITH rows are undirected and already canonical (`fromId < toId`), the loader must not create a reversed duplicate, load either the `graph-edges` COAUTHORED_WITH rows or the window-scoped `coauthor-edges`, not both, and respect the `windowGraphExclusion` rule. The DynamoDB keys Spark proposes are proposals; you own the final table design and must justify each key by an access pattern.
- Every stored record keeps provenance (source dataset and snapshot, source record identifiers, run ID, job or policy version, content hash where applicable). Records without provenance are rejected into a rejected-record output, not defaulted.

### Service limits

- Capture current S3 Vectors, Neptune bulk loader and openCypher, and DynamoDB limits from current AWS documentation (you have no AWS-docs MCP tools; cite the documentation URLs you relied on and the date read, and mark any value you could not verify as unverified). Encode limits as configuration or named constants with the source cited, and test that the fakes and batchers enforce them.

### Evidence, tests, and the cloud

- `sbt check` must stay AWS-free and offline. Default tests use fakes.
- **The bounded AWS storage integration suite cannot be run in this phase.** No ScholarChain AWS infrastructure exists: Terraform is Phase 12 and deployment is Phase 14, and agents are forbidden from console or CLI provisioning. Write the integration suite so it is excluded from `sbt check` and enabled only behind an explicit opt-in (an environment variable or sbt configuration naming a profile), bounded in item count, vector count, time, and cost, and cleaning up only what it created under a run-scoped prefix. Do not run it, do not create AWS resources, and report it under `MANUAL ACTION REQUIRED` as deferred to the cloud phases. If the opt-in needs an sbt configuration or test tag wired into `build.sbt`, that is part of the build-engineer request.
- Read-only graph credentials for runtime services, buckets, tables, indexes, and IAM are Terraform (infra-engineer, Phase 12). Here, express them as requirements in your report (which principal needs which actions on which resources) and keep the runtime-facing graph port read-only by type.
- Retrieval fusion, embedding text, and model calls belong to rag-engineer; do not create anything under `prompts/**`.
- Report the exact observed output of `sbt check`. Report a command as passing only when its successful output was observed in that run. Only one sbt process may run at a time.
- Do not commit, tag, or push. The human architect commits the phase.
