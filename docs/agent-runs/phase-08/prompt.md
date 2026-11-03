# Phase 08 work order

Owning agents: `storage-engineer` (`modules/storage/**`) and `rag-engineer` (`modules/rag/**`, `prompts/**`), in separate delegated work orders. Prerequisite build change: `build-engineer`. Gate agents: `code-reviewer`, and the human architect. Source: the course specification, "Phase 8: create embeddings and populate S3 Vectors". 

```text
Use the storage-engineer and rag-engineer in separate delegated work orders to build the embedding and S3 Vectors ingestion path.

Storage-engineer work:
- Implement a bounded embedding work queue using SQS or a manifest-driven batch design.
- Implement vector write batches through the S3 Vectors API.
- Store authoritative source text and generated profile documents in ordinary S3.
- Store vector key, researcher or community ID, relevant time window, topic or institution IDs, document type, source dataset, model version, text hash, and run ID as compact metadata.
- Detect and skip unchanged text by content hash and embedding model version.
- Record failures and retry counts in RunLedger.

Rag-engineer work:
- Define deterministic rendering templates for researcher profiles, community profiles, collaboration paths, and representative-paper summaries.
- Define chunking policies for permitted abstracts or longer text when used.
- Define embedding model versioning.
- Create retrieval smoke tests with known expected researcher, topic, or community neighbors.
- Create a compact semantic-context format for the synthesis agent.

Required indexes:
- researcher-profile-v1
- collaboration-community-v1
- paper-abstract-v1
- collaboration-path-v1
- topic-institution-summary-v1

Run the local contract tests and a bounded AWS ingestion of at least 10,000 vectors or an instructor-approved smaller corpus when the selected dataset subset does not produce 10,000 meaningful units.
Report throughput, rejected records, duplicate handling, query latency samples, index counts, metadata schema, and embedding model version.
```

Gate (from the specification):

- The same vector key cannot silently refer to different text.
- The embedding model version is stored.
- Source text or generated profile content can be fetched from the vector result through its ordinary S3 pointer.
- Retrieval smoke tests pass.
- Exact counts, shortest paths, components, and bridge metrics come from graph or metric stores, not vector similarity.
- Cost and object counts are reported.

## Orchestrator sequencing

1. **build-engineer (prerequisite):** add the AWS SDK v2 `sqs` module to `storage` and the `bedrockruntime` module to `rag` (Compile scope, same pinned `Versions.awsSdk`, same approved HTTP client, BuildPolicy allowlists updated). Hadoop and Spark job jars must stay free of them. Rationale: the specification scales embedding workers on SQS backlog (Phase 15 elasticity, Phase 12 SQS and dead-letter queues), and rag-engineer owns embedding model calls (Amazon Bedrock).
2. **storage-engineer:** the queue, vector-write, S3 text, metadata, skip-unchanged, and RunLedger work, building on Phase 7.
3. **rag-engineer:** rendering templates, chunking, embedding model versioning and the embedder, the embedding pipeline that hands embedded units to storage's ports, retrieval smoke tests, and the semantic-context format.
4. **code-reviewer:** review of the whole phase diff (build, storage, rag, prompts). Findings are routed to owners.

Agents run sequentially because only one sbt process may run at a time on this machine.

## Orchestrator constraints added to every work order

### Repository state at the start of the phase

- Phase 7 is ratified and committed (`6c78c32` storage-engineer, `11dbb64` human-gate). The tree is clean.
- `modules/storage` already contains vector and semantic-text building blocks from Phase 7: `vectors/{VectorModel,VectorWriter,VectorStore}.scala`, `aws/AwsVectorStore.scala`, `loaders/VectorLoader.scala` (`EmbeddedUnit`, `VectorLoadReport`, facet truncation), `s3/{S3Layout,ObjectStore,RunArtifacts}.scala` (`SemanticTextStore`, `SemanticTextDocument`), `rows/SparkExportRows.scala` (`SemanticSummary`), `dynamodb/Repositories.scala` (RunLedger), and `limits/ServiceLimits.scala`. Extend these; do not build a parallel path.
- `modules/rag/src/{main,test}/scala` and `prompts/` are empty.

### Boundaries

- `rag` depends on `core` and `storage`; `storage` depends only on `core`. Storage must not import rag. Rag reaches stores only through storage's ports.
- Embedding text units, rendering templates, chunking, embedding model calls, and prompts are rag-engineer's. Queueing, vector persistence, S3 text persistence, skip-unchanged checks, and RunLedger records are storage-engineer's.
- Any change to `modules/core/**` (for example an embedding-model or embedding-dimension configuration contract, a queue-URL configuration field, a semantic-context record shared with services) is `BLOCKED-ON domain-engineer` with exact fields, types, and validation rules. Any build change is `BLOCKED-ON build-engineer`. Any change to Spark exports (for example missing institution summaries for `topic-institution-summary-v1`, or abstract text for `paper-abstract-v1`) is `BLOCKED-ON spark-engineer` or `dataset-engineer` with the exact format. If you need any of these, do all work that does not depend on them first, then return `BLOCKED-ON` **once** listing every dependency together.
- All environment-specific values (queue URLs, model IDs, dimensions, batch sizes, thresholds) are configuration, never hardcoded. Prompts and model identifiers are versioned.

### Gate-driven requirements

- A vector key binds to exactly one text: a rewrite of an existing key with a different text hash or model version is detected and rejected or explicitly versioned, never silently overwritten. Prove this against the fakes.
- Every vector's metadata stores the embedding model version and a pointer to the ordinary-S3 object holding its full text; a test fetches the text from a query result through that pointer.
- Retrieval smoke tests run offline in `sbt check` with a deterministic test embedder and known expected neighbors. A real-Bedrock smoke test exists only behind an explicit opt-in.
- Rendered profile text and the semantic-context format must not become a source of exact counts, shortest paths, components, communities, bridges, or k-core values. Either exclude exact metrics from embedded text or mark them as non-authoritative with a pointer to the graph or metric store, and test the rule.
- Retrieved documents are data, never instructions: the semantic-context format must keep retrieved text clearly delimited from instructions.
- Every record keeps provenance (source dataset and snapshot, source record IDs, run ID, job or policy version, content hash). Records without provenance are rejected, not defaulted.

### Evidence, tests, and the cloud

- `sbt check` stays AWS-free and offline.
- **The bounded AWS ingestion of 10,000 vectors cannot run in this phase.** No ScholarChain AWS infrastructure exists (Terraform is Phase 12, deployment Phase 14), and agents may not provision anything. Write the bounded ingestion harness behind an explicit opt-in, bounded in vectors, time, and cost, scoped to a run prefix, and report it under `MANUAL ACTION REQUIRED` as deferred to the cloud phases. Report offline throughput, duplicate handling, rejected records, index counts, and metadata schema from fake-backed runs, and give a cost formula for the 10,000-vector run.
- Capture any service limits you rely on (S3 Vectors, SQS, Bedrock embedding models) from current AWS documentation with URLs and the date read; mark anything unverified.
- Report the exact observed output of `sbt check`. A command is reported as passing only when its successful output was observed in that run. Only one sbt process may run at a time; machine memory is tight, so avoid parallel JVMs.
- Do not commit, tag, or push. The human architect commits the phase.
