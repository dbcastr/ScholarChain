# Phase 08 agent report 05 (rag-engineer, step 3: templates, embedder, pipeline, smoke tests, semantic context), verbatim

## Phase 08 step 3 (rag-engineer)

The rag embedding path is built and the single final `sbt -batch check` passed (exit 0; markTestRun ran; the log has 0 `[error]` lines). rag has 91 tests: 89 passed, and the 2 opt-in AWS suites were skipped as designed. No core, storage, build or Spark change was needed.

Nothing was run against AWS. Nothing outside `modules/rag/**` and `prompts/**` was touched, nothing was committed, and no sbt process was left running.

```text
STATUS: COMPLETE
OWNER: rag-engineer
WORK ORDER: Phase 08 step 3 (docs/agent-runs/phase-08/prompt.md plus the orchestrator work order):
  rendering templates, chunking policy, embedding model versioning, Bedrock embedder, embedding
  pipeline over storage's ports, offline retrieval smoke tests, semantic-context format,
  exact-metric rule, and an opt-in bounded AWS ingestion path (not run).

FILES CREATED (all under /home/daniel/Projects/ScholarChain/):

Main code (modules/rag/src/main/scala/scholarchain/rag/):
- text/TextNormalization.scala: text-normalization-v1
- text/RenderedText.scala: TextBuilder; literal spans
- text/ExactMetricGuard.scala: exact-metric-guard-v1
- render/RenderInputs.scala: render input records and RenderProvenance
- render/Templates.scala: the 6 templates, set rag-templates-v1
- render/GraphRenderInputs.scala: assembles render inputs from Spark load-export records
- chunk/ChunkingPolicy.scala: abstract-chunking-v1 and abstract-permission-v1
- units/SemanticUnits.scala: PreparedUnit, RagRun, provenance, Spark-summary guard
- embedding/EmbeddingModelVersion.scala: version label and startup checks
- embedding/TitanV2Codec.scala: titan-text-v2-codec-v1
- embedding/BedrockEmbedder.scala: InvokeModelPort, SDK adapter, error mapping, thread-safe embedder
- embedding/EmbeddingPipeline.scala: direct path and queued path
- context/SemanticContext.scala: semantic-context-v1 records, encode/decode, validation, toEvidenceItem
- context/SemanticContextBuilder.scala: budget fitting, and SemanticContextRetriever (the read path)
- context/PromptFragments.scala: runtime copy of the prompt fragment
- ingest/BoundedIngestion.scala: EmbeddingCost, IngestionCaps, plan/run/runAws, query-latency sampling

Tests (modules/rag/src/test/scala/scholarchain/rag/):
- RagFixtures.scala: fakes Env, HashedBagOfWords embedder, BreakableObjectStore, synthetic world
- text/TextSuite.scala, render/TemplatesSuite.scala, render/GraphRenderInputsSuite.scala
- units/UnitsSuite.scala, embedding/EmbedderSuite.scala, embedding/EmbeddingPipelineSuite.scala
- context/RetrievalSmokeSuite.scala, context/SemanticContextSuite.scala (also holds PromptArtifactsSuite and a mini JSON Schema validator)
- ingest/BoundedIngestionSuite.scala, ingest/ThroughputSuite.scala
- integration/RagIntegrationProfile.scala, integration/AwsSuites.scala (BedrockSmokeSuite, AwsIngestionSuite)

Test resources (modules/rag/src/test/resources/scholarchain/rag/):
- rag-config-v1.yaml
- rag-integration.properties (enabled=false)

Prompt artifacts:
- prompts/semantic-context/semantic-context-preamble-v1.txt
- prompts/semantic-context/semantic-context-v1.schema.json

Leftover:
- modules/rag/src/test/scala/scholarchain/rag/scratch/ScratchSuite.scala is a leftover calibration
  file, now emptied to 1 byte. Its removal is under MANUAL ACTION REQUIRED.

FILES MODIFIED: none outside the new files. prompts/.gitkeep was left as it is.

COMMANDS RUN:
- Read-only curl of these pages, read 2026-11-02:
  - https://docs.aws.amazon.com/bedrock/latest/userguide/model-parameters-titan-embed-text.html
  - https://docs.aws.amazon.com/bedrock/latest/userguide/titan-embedding-models.html
  - https://docs.aws.amazon.com/bedrock/latest/APIReference/API_runtime_InvokeModel.html
  - https://aws.amazon.com/bedrock/pricing/ and its price data file
    https://b0.p.awsstatic.com/pricing/2.0/meteredUnitMaps/bedrock/USD/current/bedrock.json
- Iteration through the one sbt server that the format hook started (`sbt --client`):
  rag/compile, rag/Test/compile, rag/testOnly, rag/test, rag/scalafmtAll, rag/Test/scalafmtAll,
  rag/scalafmtCheckAll, rag/Test/scalafmtCheckAll. Last result:
  "Passed: Total 91, Failed 0, Errors 0, Passed 89, Skipped 2".
- `sbt --client shutdown`. pgrep then showed no sbt process.
- `sbt -batch check`, run once in the background. Log:
  /tmp/claude-1000/-home-daniel-Projects-ScholarChain/b019f08f-86f8-496e-84d0-7afb2cf23967/scratchpad/check-rag.log
- Blocked by guard-dangerous.sh: a recursive `rm` of my own scratch test directory. I did not retry
  any variant; I emptied the file with the Write tool instead.

TEST RESULTS (exact lines from the final sbt -batch check log, colour codes stripped):
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration env)
==> s scholarchain.rag.integration.BedrockSmokeSuite.Bedrock Titan V2 embeds with the configured dimension, unit length and sensible neighbours skipped 0.087s
==> s scholarchain.rag.integration.AwsIngestionSuite.bounded render -> Bedrock -> S3 Vectors ingestion within the vector, time and cost caps skipped 0.083s
[info] Passed: Total 243, Failed 0, Errors 0, Passed 243
[info] Passed: Total 243, Failed 0, Errors 0, Passed 243
THROUGHPUT direct: render+prepare 3000 units in 3376 ms (889 units/s); embed+store in 4212 ms (712 units/s, 60 PutVectors); skip-unchanged rerun in 254 ms
THROUGHPUT queued: enqueue 1000 in 498 ms (100 SendMessageBatch); worker 1000 in 1868 ms (535 units/s, 201 receives)
[info] Passed: Total 91, Failed 0, Errors 0, Passed 89, Skipped 2      (rag)
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130
[info] Passed: Total 242, Failed 0, Errors 0, Passed 242, Ignored 2   (storage, unchanged)
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 119, Failed 0, Errors 0, Passed 119
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[success] Total time: 381 s (0:06:21.0), completed Nov 2, 2026, 10:25:57 PM
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
exit=0

VALIDATION RESULTS:
- scalafmt check, compile (-Werror) and checkBuildPolicy all pass inside sbt check.
- The rag tests read no environment variable unless both gates are open, so sbt check stays offline.
- The prompt artifacts are checked byte-for-byte against their runtime copies (PromptArtifactsSuite).
- Real encoded blocks are validated against the committed JSON Schema file.

PROMPT AND MODEL VERSIONS:
- Prompt fragment: semantic-context-preamble-v1, file
  prompts/semantic-context/semantic-context-preamble-v1.txt. The runtime copy is
  PromptFragments.SemanticContextPreamble; each answer records its ID and contentHash.
- Context schema: semantic-context-v1, file prompts/semantic-context/semantic-context-v1.schema.json.
- Templates (each template ID becomes the TextUnit summaryVersion):
  - researcher-profile-template-v1 (researcher-profile)
  - community-profile-template-v1 (community-summary)
  - collaboration-path-template-v1 (collaboration-path)
  - work-summary-template-v1 (work-summary: the representative-paper summary, stored in paper-abstract-v1)
  - topic-summary-template-v1 (topic-summary)
  - institution-summary-template-v1 (institution-summary)
  - The set is rag-templates-v1.
- Other policies: text-normalization-v1, exact-metric-guard-v1, abstract-chunking-v1,
  abstract-permission-v1, token-estimate-v1.
- Embedding model version label: <models.embeddingModel>/titan-text-v2-codec-v1/dim-<s3Vectors.dimension>/norm/float
  - Example: amazon.titan-embed-text-v2:0/titan-text-v2-codec-v1/dim-1024/norm/float
  - Test fixture: .../dim-256/norm/float
  - The model ID comes only from config. Accepted IDs: the base model ID, a <geo>. inference
    profile ID, or the ARN of either; any other model is refused at startup.
  - The dimension must be 256, 512 or 1024 and is taken from s3Vectors.dimension.
  - normalize=true and embeddingTypes=["float"] are part of codec v1, so they are inside the label.
  - Titan V2 has no input-type parameter, so queries and documents use the same request.
  - The label matches storage's grammar, and parse() is its exact inverse.
  - checkStartup refuses an embedder whose label or dimension differs from the config, or any index
    whose dimension differs.
- The rag run ID is core RunId.of("rag-embedding", ...) with the graph run as input run. Its
  parameters pin the template set, chunking policy, abstract permission, normalization, guard and
  model version.

GROUNDEDNESS AND RETRIEVAL RESULTS:

Sample rendered outputs (pinned as golden tests; byte-identical on repeat and when input lists are permuted):
- "Researcher profile: Alice Marlowe (sc-researcher:er-v1:2c0f...1818). Analysis window 2015 to 2026. Research topics: Quantum error correction; Query optimization; Surface codes. Institutions: Institute for Quantum Computing. Representative works: "Lattice surgery for topological quantum memories" (2022, Quantum Information Letters); "Quantum algorithms for database search" (2021, Journal of Data Management); "Fault tolerant surface code decoding with neural decoders" (2019, Quantum Information Letters). Example coauthors in this window: Bruno Okafor; Carmen Diaz. Descriptive context only. Exact counts, paths, components, communities, bridge and k-core values are in the graph and metric stores."
- "Collaboration path (path-2015-2026-alice-esther) from Alice Marlowe to Esther Nakamura. Analysis window 2015 to 2026. Route: Alice Marlowe -> Carmen Diaz -> Esther Nakamura. Links: Alice Marlowe and Carmen Diaz coauthored "Quantum algorithms for database search" (2021); Carmen Diaz and Esther Nakamura coauthored "Query engines for protein structure databases" (2022). Descriptive rendering of a verified path. The authoritative path, its length and its edges are in the graph store."
- "Representative paper: "Learned cardinality estimation for cost based optimizers". Year: 2020. Venue: Journal of Data Management. Authors: Dmitri Volkov. Topics: Query optimization."
- "Topic: Molecular dynamics. Example works: "Molecular dynamics sampling of membrane channels" (2020, Bioinformatics Methods). Researchers working on this topic: Felix Andersen. Institutions active in this topic: Center for Computational Biology."

Rendering rules:
- Unicode: NFC first. Every Cc, Cf (bidi and zero-width included), Zl, Zp and whitespace character
  becomes one space; runs of spaces collapse; the text is trimmed. Unpaired surrogates are refused.
  Each field has a code-point limit, and an over-long value ends in "...".
- Double quotes inside titles become single quotes, so a title cannot close its quotation.
- Lists are deduplicated by ID, then sorted (names by normalized name then ID under core IdOrdering;
  works by year descending, then title, then ID), then cut. Each cut is reported.
- Template text is ASCII with no digits; the only numbers written are years.
- A rendering is at most 8,000 code points, so renderings are never chunked.
- Provenance of each unit:
  - sources and sourceRecordIds come from the input records;
  - runId is the rag run; producer is rag.render (or rag.chunk for abstract chunks);
  - producerVersion is the template or chunking policy version;
  - contentHash is the text hash.
  An input without sources or record IDs is rejected with MISSING_PROVENANCE, never defaulted.

Chunking policy, abstract-chunking-v1:
- Chunks of at most 1,200 code points, about 255 tokens at AWS's 4.7 characters per token.
- A chunk ends at the last ". ", "! " or "? " at or after 600 code points; otherwise at the last
  space at or after 600; otherwise exactly at 1,200.
- Consecutive chunks overlap by 150 code points, moved forward to the next word start.
- Ordinals are 0-based; a one-chunk document has ordinal 0. Offsets are code points of the
  normalized text.
- A document needing more than 64 chunks is refused, never cut.
- No abstracts are permitted yet: abstract-permission-v1 permits no source. Evidence:
  - datasets/dataset-manifest.yaml open question DQ-05 (abstract policy, a human decision);
  - samples drop abstract_inverted_index (manifest lines 246, 319);
  - Crossref abstracts keep publisher copyright (manifest 518-527; datasets/licenses/license-records.md lines 25-27).
  The policy is therefore tested on fixtures only, using a test-only permission.

Bedrock embedder (Titan Text Embeddings V2), from the docs read 2026-11-02:
- Request: InvokeModel through the AWS SDK v2 sync client, with application/json content type and accept.
- Request body: {"inputText":...,"dimensions":d,"normalize":true,"embeddingTypes":["float"]}
- Response: "embedding" plus "inputTextTokenCount". "embeddingsByType.float" is used when
  "embedding" is absent, and must equal it when both are present.
- Limits: 8,192 tokens or 50,000 characters of input; output sizes 1,024, 512 or 256;
  throttled by requests per minute.
- Checks: exact dimension; every component finite after conversion to float32.
- Error mapping:
  - Transient: ThrottlingException, ServiceUnavailable, InternalServer, ModelTimeout, ModelNotReady,
    ServiceQuotaExceeded, ModelError (424), other 429/5xx/408, client timeouts, network errors.
  - Permanent: ValidationException, AccessDenied, ResourceNotFound, other 4xx, inputs that are
    empty, over 50,000 characters or contain an unpaired surrogate, wrong dimension, non-finite values.
- Error messages never contain the input text.
- The SDK client has SDK retries off and uses the storageRuntime.http bounds through storage's
  AwsClients helpers.
- Thread safety: immutable state plus atomic counters. Tested with 400 concurrent calls from 16
  threads, and in the queued path through storage's worker.

Embedding pipeline:
- Direct path: TextUnit.validate, run check, index routing, duplicate collapse, then
  embeddingIndexState.check. Only Absent units are embedded; Conflict units are rejected with
  EXISTING_CONFLICT. Embedding is bounded and parallel, retried under storageRuntime.retry, then
  stored with vectorLoader.load in batches of storageRuntime.load.maxRecords.
- Bounds: embeddingQueue.maxEnqueuePerRun (a larger input is refused whole),
  embeddingWorker.maxMessages (model calls), embeddingWorker.maxDurationMs,
  embeddingWorker.concurrency.
- Queued path: embeddingEnqueuer.enqueue, then embeddingWorker.run(embedder), after the startup
  check. Tested with the BedrockEmbedder over a fake InvokeModel.
- Proven against the fakes:
  - rerun: 40 skipped as unchanged, 0 model calls;
  - changed text: new key, old vector kept unchanged;
  - another model version: all 40 rejected as EXISTING_CONFLICT, and a new key fails storage's index binding (Conflict);
  - bounds: max-embed-calls stops at 5 and a rerun resumes; max-duration stops after 3 calls;
    peak concurrency stays at or below 4;
  - transient-then-success retries; permanent failures get EMBED_REJECTED; exhausted retries get RETRIES_EXHAUSTED;
  - wrong-size and NaN vectors are rejected; units of another run get RUN_MISMATCH.

Index counts from the fixture run (synthetic world: 8 researchers, 14 works, 8 topics, 4 institutions, 4 communities, 2 paths):

| Index | Vectors |
|---|---|
| researcher-profile-v1 | 8 |
| collaboration-community-v1 | 4 |
| collaboration-path-v1 | 2 |
| paper-abstract-v1 | 14 |
| topic-institution-summary-v1 | 12 (8 topic, 4 institution) |
| Total | 40 |

- Rejected 0. A rerun leaves all 40 unchanged.
- Queued path: 40 enqueued, 40 written, 0 dead-lettered. A second enqueue sends 0 requests.

Retrieval smoke tests (RetrievalSmokeSuite; deterministic hashed bag-of-words embedder, 256 dims, cosine; every query goes through the vector query and the S3 text read; the expected neighbour must be strictly closest). Expected nearest neighbour per query:
- researcher-profile:
  - "surface code decoding lattice surgery topological": Alice
  - "learned cardinality estimation cost based optimizers": Dmitri
  - "molecular dynamics membrane channels": Felix
  - "logical qubit thresholds biased noise": Bruno
- community-summary:
  - "join ordering query optimization skewed workloads": comm-databases
  - "graph neural networks community detection label propagation": comm-networks
  - "quantum error correction surface codes": comm-quantum
- topic-summary: "protein structure prediction antibody loops": openalex:T105
- collaboration-path:
  - "Bruno Okafor": path-...-bruno-carmen
  - "Esther Nakamura": path-...-alice-esther
- work-summary: "learned cardinality estimation": openalex:W1005
- institution-summary (with a document-type filter): I203
- Researcher and window filters.
- Full context for "lattice surgery and surface code decoding": Alice, comm-quantum, T102.
- Broken read path: when the S3 object is hidden, the hit moves to `unresolved` (NOT_FOUND) and is
  left out of the context.

Semantic-context format, semantic-context-v1:
- Block fields: schemaVersion, authority (fixed text, checked on decode), tokenBudget
  (retrieval.contextTokenBudget), estimatedTokens (token-estimate-v1, ceil(UTF-8 bytes / 3), of the
  whole encoding), truncated, omittedKeys (at most 100), items.
- Item fields: evidenceId (= EvidenceId.of(type, vectorKey, runId)), evidenceType, vectorKey,
  indexName, documentType, entityId, researcherIds, topicIds, institutionIds, communityId, window,
  chunkOrdinal, distance, modelVersion, textHash, textRef (s3:// pointer), summaryVersion,
  metricVersion, runId, provenance, numbersAuthoritative (always false), containsNumbers,
  metricStatementsDetected, textTruncated, text.
- Items are ordered by (distance, key).
- Budget: when the next item does not fit, it is cut at a code-point boundary (if at least 120
  code points remain); otherwise it and all later items are omitted and listed.
- Encoding: compact JSON with <, >, &, U+2028 and U+2029 written as \u escapes, between fixed lines
  `<semantic_context schema="semantic-context-v1">` and `</semantic_context>`. decode() checks all
  rules and refuses tampered blocks.
- Prompt-injection tests cover a title, a generated profile name, an abstract chunk and arbitrary
  retrieved text: each stays as inert data inside exactly one block.
- toEvidenceItem produces core semantic EvidenceItems that the EvidenceBundle validator accepts.

Exact-metric rule, enforced in three layers and tested:
1. Render inputs have no field for any count, size, score, rank, path length, component or k-core
   value (a test checks the field names). Metrics are used only to choose which examples to name,
   never printed.
2. ExactMetricGuard.checkRendered: in template text, with literals masked, every digit run must be
   a year. TextBuilder refuses digits in template text.
3. ExactMetricGuard.scan: a metric term next to a stand-alone non-year number. All 13 Spark-style
   metric sentences are detected; years, windows and numbers inside IDs are not.
   - Spark semantic-summary-v1 units are refused with EXACT_METRIC_IN_TEXT
     (SemanticUnits.fromSparkSummary).
   - In the context format, numbersAuthoritative is false and metricStatementsDetected is computed
     for every item.
- Collaboration renderings end with a fixed sentence pointing exact values to the graph and metric
  stores; metricVersion is kept as the pointer.

Offline throughput (in-memory fakes; not AWS numbers):
- Final check run (JVM busy with other suites):
  - direct: render+prepare 3,000 units at 889 units/s; embed+store at 712 units/s (60 PutVectors); skip-unchanged rerun 254 ms;
  - queued: enqueue 1,000 in 498 ms (100 SendMessageBatch); worker at 535 units/s (201 receives).
- Earlier warm rag-only run: about 5,270, 3,708 and 1,850 units/s for the same three steps.

ASSUMPTIONS:
- No core change was needed:
  - the Bedrock client reuses storageRuntime.http and application.region;
  - the direct-path bounds reuse embeddingQueue.maxEnqueuePerRun, embeddingWorker.* and
    storageRuntime.load.maxRecords and storageRuntime.retry;
  - normalize and embedding type are fixed codec policy, carried in the label.
- Representative-paper summaries use storage's existing `work-summary` document type, so they are
  stored in paper-abstract-v1.
- The semantic-context format stays inside rag, because Phase 9 synthesis is rag's. Services reach
  it through the core EvidenceItem produced by toEvidenceItem.
- Path renderings start from the endpoint that is smaller under IdOrdering (coauthorship is undirected).

RISKS:
- The smoke tests use a hashed bag-of-words embedder. They prove the plumbing (render, embed,
  store, query, pointer read, context), not the semantic quality of Titan.
- BoundedIngestion.records (decoding a VerifiedLoadExport) is tested only in the opt-in AWS suite,
  because storage's VerifiedLoadExport constructor is private.
- The concurrency test's lower bound (peak of at least 2) depends on thread timing.
- The AWS suites run in-process and read sys.env. They skip unless enabled=true is set in the
  properties file AND SCHOLARCHAIN_RAG_IT=1, but no build-level tag exclusion or forked JVM exists
  for rag yet.
- Bedrock pricing: the unit "per 1,000 input tokens" is taken from the page's column header. The
  rendered value was not visible as text; the raw data file gives 0.00002, which agrees with known
  Titan prices. Partly verified.
- Spark's semantic-summary-v1 texts state exact metrics. rag never embeds them; a Spark change is
  optional, not needed.

MANUAL ACTION REQUIRED:
1. Delete the leftover empty file
   modules/rag/src/test/scala/scholarchain/rag/scratch/ScratchSuite.scala and its directory.
   guard-dangerous.sh blocked my recursive delete, and I did not retry it.
2. The bounded AWS ingestion is deferred to the cloud phases (12, 14, 15). Not run.
   - Prerequisites:
     - Terraform resources (buckets, the 5 indexes with storage's non-filterable keys, DynamoDB, Bedrock model access);
     - a Spark graph run in the graph bucket;
     - a deployment config at SCHOLARCHAIN_CONFIG_FILE with its placeholder variables;
     - SCHOLARCHAIN_RAG_IT=1, SCHOLARCHAIN_RAG_IT_PROFILE, SCHOLARCHAIN_RAG_IT_GRAPH_RUN_ID and
       SCHOLARCHAIN_RAG_IT_CODE_VERSION (plus _REGION, _MODEL_ID and _DIMENSION for the smoke test);
     - enabled=true set locally in rag-integration.properties.
   - Run with: sbt "rag/testOnly scholarchain.rag.integration.*"
   - Caps: at most 10,000 vectors; 1,800,000 ms (hard cap 3,600,000); estimated cost at most USD 0.50
     (hard cap 5). A run that would exceed its estimate is refused before any call. Model calls are
     capped at maxVectors × retry.maxAttempts.
   - The run reports per-index counts, rejects (written to the reports zone), actual tokens and USD,
     and query latency samples.
   - Bedrock cost, to add to storage's formula from agent-report-02:
       cost_bedrock = T / 1000 × P
     - P = USD 0.00002 per 1,000 input tokens (Titan V2 on-demand, us-east-1; batch is USD 0.00001;
       read 2026-11-02, unit partly verified).
     - Before a run, T is estimated as Σ ceil(chars / 3) per text.
     - Example at 10,000 units averaging 600 characters (an assumption): about 2.0M tokens, about USD 0.04.
     - Worst case at the 8,000-code-point cap: about 26.7M tokens, about USD 0.53.
     - Query embeddings are negligible (about 10 tokens each).
   - Phase total: storage's run (under USD 0.10) plus Bedrock, about USD 0.15 typical and under
     USD 0.65 worst case.
3. IAM for infra-engineer:
   - bedrock:InvokeModel on arn:aws:bedrock:<region>::foundation-model/amazon.titan-embed-text-v2:0
     (foundation-model ARNs have no account ID), granted to:
     - the embedding worker role (queued path);
     - the ingestion or pipeline role (direct path);
     - the runtime query role (query embedding).
   - If models.embeddingModel is a cross-Region inference profile, also grant the
     inference-profile ARN and the foundation-model ARN in every destination Region. This is from
     prior knowledge, not re-read this session (unverified).
   - Model access for Titan Text Embeddings V2 must be enabled in the account and Region.
   - Storage's IAM list in agent-report-02 still applies.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none

Optional follow-ups, none needed to complete this step:
- build-engineer:
  - add `--exclude-tags=AwsIntegration` to rag/Test;
  - add a forked `ragIntegration` configuration that forwards exactly RagIntegrationProfile.AllVars,
    plus SCHOLARCHAIN_CONFIG_FILE and that file's placeholder names;
  - add a checkBuildPolicy drift check against
    modules/rag/src/test/scala/scholarchain/rag/integration/RagIntegrationProfile.scala,
    as for storage.
- spark-engineer: consider removing exact metric sentences from semantic-summary-v1, or marking them.
- human: resolve DQ-05 (abstract permission).

NEXT GATE: retrieval and groundedness evaluation, code review (code-reviewer over the whole phase diff)
```
