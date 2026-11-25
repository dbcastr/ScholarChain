# Phase 15 work order 39: storage-engineer, vector-index readiness for a second embedding model (read-only analysis)

Issued by the orchestrator on 2026-11-24 under decision-14 (read it first, together with agent-report-70).

## Context
- Voyage voyage-4-lite (1024 dimensions, float) is being added as a selectable embedding provider beside Bedrock Titan V2 (1024 dimensions, normalized).
- Only one provider is active per deployment. Pipeline and query-time embedding use the same provider.
- The S3 Vectors indexes already hold Titan vectors: earlier runs, plus 7,316 vectors from p15-10k-04 (rag run run-8d8eedf0…).
- The services are bound to graph run run-ca9c3d30… (course.tfvars:95).

## Questions (answer from code, with file:line references)
1. **Index layout.** What indexes exist? S5 in the smoke test says 5. What are their dimension, distance metric and metadata schema (filterable versus non-filterable keys)? Where are they defined (infra/terraform/vectors.tf, read-only) and consumed (modules/storage S3 Vectors adapter)?
2. **Model isolation at query time.** When the runtime queries S3 Vectors, what filter does it apply: graph run, rag run, `embeddingModelVersion`, unit type? Could a Voyage query vector ever be compared with Titan vectors in the same index? Answer under both conditions:
   - (a) the services stay bound to the old graph run;
   - (b) the services are rebound to a new Voyage-embedded graph run.
3. **Recommendation.** One of:
   - (i) **same indexes plus a mandatory filter** on `embeddingModelVersion` or the run. Say whether that filter exists today or must be added, by whom, and whether the key is filterable;
   - (ii) **separate indexes per model family.** Terraform work for infra-engineer, plus config index names.
   - Give the trade-offs: cost, the S3 Vectors limits you know from the code or docs in the repository, migration, and rollback to Bedrock.
4. **Write path.** Does the vector write path (put-if-absent and the content-hash or "unchanged" logic keyed by text content hash plus model version, spec line 1454) treat a Voyage vector for the same unit as new rather than as a conflict with an existing Titan vector? Give file:line references.
5. **Throughput.** With embedding no longer the bottleneck (Voyage handles about 10,250 units in minutes), what limits the vector write rate in our adapter: batch size per PutVectors call, concurrency, any configured bounds? Estimate the write time for about 10,250 vectors.
6. **Anything in modules/storage that must change** for the Voyage provider. For example, a hardcoded Titan assumption, the dimension, normalization, or a metadata field. List file:line and the minimal change. Do not implement it.

## Limits
- Read-only. No edits, no AWS calls.
- You may read infra/terraform, modules/rag and modules/services read-only.
- Return the common report contract with a clear recommendation.
