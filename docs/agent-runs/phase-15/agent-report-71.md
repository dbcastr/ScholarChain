# Phase 15 agent report 71: storage-engineer, vector-index readiness for a second embedding model (work order 39, read-only)

Archived by the orchestrator on 2026-11-24, condensed from the agent's final report. No files changed; no AWS calls.

STATUS: COMPLETE
OWNER: storage-engineer

## Recommendation: (ii) separate indexes per model family (`<base>-v2` for Voyage)
Option (i), the same indexes plus a filter, is refused by today's code:
- Each index is bound to one model by an immutable ArtifactRegistry record, `vector-index-binding/<index>`, put-if-absent (IndexState.scala:22-30, :49-91). The v1 indexes are bound to Titan. A Voyage writer gets CONFLICT "a new model needs a new index version" (IndexState.scala:78-83), both in the enqueuer (EmbeddingEnqueuer.scala:148-151) and in the worker (EmbeddingWorker.scala:652-658).
- The vector key is the core ChunkId, which carries no model (StableIds.scala:490-516; VectorModel.scala:494-503).
- Making (i) work would need a frozen-ID change, removal of the one-model-per-index invariant, and deletion of binding records (data destruction).

## Facts
- **Indexes:** 5, all v1: researcher-profile, collaboration-community, paper-abstract, collaboration-path, topic-institution-summary (variables.tf:367-376; config yaml:88-93). float32, dimension 1024, cosine (vectors.tf:24-38).
- **Naming:** the catalog strips `-vN` and requires exactly one configured index per base name (VectorModel.scala:336, :345-356). So the Voyage set must be `<base>-v2`, and the config names one set at a time.
- **No model filter at query time.** Queries filter on documentType, plus researcherId and window (Evidence.scala:66-79). The runId filter is never set. The only query-side check is the dimension, and both models are 1024.
  - With provider=voyage and the v1 names, Voyage queries would silently compare against Titan vectors.
  - Pipeline and services read the same config file, so provider and index names switch together.
- **Write path under (ii):** Voyage units are Absent in v2, so they are written. The v2 indexes bind to Voyage on the first write. The work ID includes the model.
- **Throughput:** S3 Vectors is not the limit (PutVectors 500 per call; 1,000 requests/s and 2,500 vectors/s per index; ServiceLimits.scala:80-180).
  - The worker's per-batch serial pipeline is: 10 messages; about 51 AWS calls; embedding at concurrency 4 with one text per call, because the TextEmbedder port takes a single text (EmbeddingWorker.scala:62-66, :496-507).
  - The estimate (latencies UNVERIFIED) is 4-10 vectors/s, so about 17-45 min for 10,250 vectors, at about 240-600 Voyage requests per minute.
- **EmbedEnqueue:** 9,250 units took 720 s (bound 900 s). Linear scaling gives about 800-820 s at 10,250-10,500, about 10% headroom.
- **modules/storage needs no change for Voyage** under (ii). No Titan reference exists in main code.
- **Recommended additions:**
  - `VectorIndexBinder.boundModel(spec)`, a read-only startup check so that rag and services refuse a configured index bound to another model;
  - optionally, a `modelVersion` field in VectorQueryFilters (the key is filterable).

## Work by owner under (ii)
- **infra-engineer:**
  - v2 index set (same spec) next to v1;
  - a provider-keyed index map plus a precondition tying the provider to its index set;
  - the config.tf:121-124 precondition updated;
  - the iam.tf:384 loader_semantic path list extended;
  - outputs and smoke coverage;
  - the embed-enqueue bound.
- **rag-engineer:**
  - a Voyage EmbeddingFamily and label (for example `voyage-4-lite/voyage-codec-v1/dim-1024/norm/float`; EmbeddingModelVersion.scala:40-47, :98);
  - a multi-text embedding port;
  - the query filter and the startup check.
- **service-engineer:** AwsRuntime.scala:54-65 hard-codes BedrockEmbedder.

## Risks
- **The 1,934 queued Titan messages of rag run run-8d8eedf0… would be dead-lettered as MODEL_MISMATCH** by a Voyage worker (EmbeddingWorker.scala:444-452). With `--max-dead-letters 0`, the first Voyage session would exit 4. A human decision is needed before the first Voyage run; purging is data destruction.
- The v2 indexes are empty between the deploy and the first Voyage run, so semantic context is empty during that time.
- A wrong provider and index combination retrieves across models silently, unless the precondition or the startup check is added.
- Rollback to Bedrock means setting the config back to bedrock and v1. The v1 vectors are untouched.
