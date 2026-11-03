# Phase 08 review report (code-reviewer, whole phase diff), verbatim

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 08 gate review. A read-only adversarial review of the whole Phase 8 diff: build, core, storage, rag and prompts. It covers the six spec gates and the extra focus areas listed in the work order.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN: `git status`, `git diff` (build.sbt, project/, modules/core, modules/storage main), rg/grep/find/wc/cat/ls over modules/, prompts/, tests/ and docs/agent-runs/phase-08/, `python3 -m json.tool` on the schema, and `find -newer .claude/.last-test-run`. Some command forms were blocked by the guard (pipes with `\|`, parentheses, `cd`, `xargs`, `sed`); I did not retry those forms and used plain rg/find instead. I did not run sbt.
TEST RESULTS: Not run (the reviewer is read-only). The last `sbt check` pass is cited from agent-report-05.md: exit 0, markTestRun at 22:25:57. I confirmed that no file under modules/, prompts/, project/ or build.sbt changed after .claude/.last-test-run. Note that the passing run did not include TextSuite, which was emptied at 22:09, before the 22:19 attempt.
VALIDATION RESULTS: prompts/semantic-context/semantic-context-v1.schema.json parses as valid JSON. The module boundaries hold: storage and core never import scholarchain.rag, and rag has no Hadoop, Spark or sibling-job imports. I found no hardcoded region, account or queue URL in rag or storage main code. The Titan model-ID pattern is a family allowlist; the model ID itself comes from config.

VERDICT: REQUEST_CHANGES

GATE VERIFICATION (with code evidence)
1. **Same key cannot silently refer to different text: HOLDS.**
   - The key is `ChunkId.of(entityId, summaryVersion, documentType, chunkOrdinal, textHash)`.
   - `VectorWriter.precheck` recomputes the key from the record's own metadata and rejects a mismatch as KEY_TEXT_MISMATCH (modules/storage/.../vectors/VectorWriter.scala:108, VectorModel.scala `VectorKeys.bindsText`).
   - Before PutVectors, the writer reads stored metadata (GetVectors without vector data). A different textHash or model is EXISTING_CONFLICT and is never overwritten (VectorWriter.scala:240-262).
   - Concurrent writers: the text is identical by construction, because the hash is in the key. The S3 text is put-if-absent. The model is serialized by the conditional ArtifactRegistry binding (IndexState.scala:49-91).
   - Residual race, disclosed by storage: two writers of the same key, text and model can both PutVectors, and the later runId wins.
2. **Model version stored with every vector, and no index mixes models: HOLDS.**
   - `modelVersion` is filterable metadata and is required on decode (VectorModel.scala:73, 203).
   - `VectorIndexBinder` is called on all three write paths: VectorLoader.scala:204, EmbeddingEnqueuer.scala:131 and EmbeddingWorker.scala:564.
   - Caveat: the public `StorageComponents.vectorWriter` (StorageComponents.scala:90) bypasses the binder. No main-code caller uses it outside storage.
3. **Text fetchable through the S3 pointer and confined: HOLDS.**
   - `SemanticTextStore.resolve` checks the text bucket, the `semantic-context/` prefix and the `/<chunkId>.json` suffix, then that the document's chunk, index and hash equal the vector's (RunArtifacts.scala, `checkLocation` and `resolve`).
   - Tested at S3Suite.scala:262-310 and in RetrievalSmokeSuite.
   - See minor finding 7 on dot segments.
4. **Retrieval smoke tests are not tautological: HOLDS.**
   - Each test case goes through InMemoryVectorStore QueryVectors and the S3 read, and asserts that the expected neighbour is strictly closest and that its text phrase is present (RetrievalSmokeSuite.scala:122-133).
   - Hiding the S3 object moves the hit to `unresolved` (lines 178-202).
5. **Exact metrics never come from vectors: DESIGN HOLDS, TEST COVERAGE DOES NOT.**
   - Render inputs carry no metric fields (RenderInputs.scala).
   - TextBuilder refuses digits in template text.
   - `checkRendered` and `scan` exist; the context carries the fixed Authority text and `numbersAuthoritative=false`, and decode validates both.
   - But the direct tests for the guard and TextBuilder are missing (major finding 3).
6. **Cost and object counts reported; harnesses bounded, cannot run in `sbt check`, clean up only their own objects: PARTIAL.**
   - The storage harness meets all of this:
     - opt-in through the forked `storageIntegration` alias plus `--exclude-tags` (build.sbt:389-405);
     - scope is `it-<random>`;
     - objects and vectors are recorded before each write, and cleanup refuses anything unrecorded or outside an `it-*` index.
   - The rag harness does not (major findings 1 and 2).
   - Both reports contain cost formulas and object counts.

FINDINGS (severity | file:line | failure input | expected impact | owning agent)

1. **major | build.sbt:410-424 (rag settings; compare storage's build.sbt:389-405) and modules/rag/src/test/scala/scholarchain/rag/integration/RagIntegrationProfile.scala:59-62 | rag's AWS suites can run inside `sbt check` | build-engineer**
   - Failure input: the operator does what the report and the properties file tell them. They set `enabled=true` in modules/rag/src/test/resources/scholarchain/rag/rag-integration.properties for the opt-in run, with `SCHOLARCHAIN_RAG_IT=1` and SCHOLARCHAIN_CONFIG_FILE exported. They then run `sbt check`, which is the definition of done.
   - Impact: rag/Test has no `--exclude-tags=AwsIntegration` and no forked integration configuration. So `sbt check` runs BedrockSmokeSuite and AwsIngestionSuite in-process: real Bedrock calls, plus up to 10,000 vectors written into the deployment's indexes. This breaks the CLAUDE.md rule that `sbt check` is AWS-free. The only guards are two manual switches.
   - Fix:
     - add `--exclude-tags=AwsIntegration` to rag/Test;
     - add a forked `ragIntegration` config that forwards exactly RagIntegrationProfile.AllVars plus the config placeholders;
     - add a checkBuildPolicy drift check against RagIntegrationProfile.
   - build-engineer and rag-engineer both flagged this, but nobody fixed it.

2. **major | modules/rag/src/main/scala/scholarchain/rag/ingest/BoundedIngestion.scala:283-323 and modules/rag/src/test/scala/scholarchain/rag/integration/AwsSuites.scala:65-115 | rag's opt-in ingestion is not scoped to a run prefix and creates a permanent model binding with no cleanup | rag-engineer**
   - The work order requires the harness to be "scoped to a run prefix".
   - `runAws` uses `StorageComponents.system(config, ports)`, so it writes into the deployment rag bucket (`semantic-context/<index>/<chunkId>.json`), into the five production indexes, and writes the put-if-absent ArtifactRegistry record `vector-index-binding/<index>`.
   - Failure input: a trial run whose `models.embeddingModel` is a different but valid ID for the same model, such as `us.amazon.titan-embed-text-v2:0` or an ARN form instead of `amazon.titan-embed-text-v2:0`. The labels differ (EmbeddingModelVersion.scala:78-79).
   - Impact: every production index is permanently bound to the trial label. Every later production load fails with CONFLICT ("a new model needs a new index version"). The trial vectors stay in production indexes. Agents cannot delete them; only the human can.
   - Combined with finding 1, this can be triggered from `sbt check`.
   - Fix: inject a run-scoped `SemanticTextStore` locate and `it-*` index specs, as the storage harness does. Or document and gate the run explicitly as the real production ingestion, with human approval, and keep it out of the test tree.

3. **major | modules/rag/src/test/scala/scholarchain/rag/text/TextSuite.scala (1 byte, emptied at 22:09) and modules/rag/src/main/scala/scholarchain/rag/text/{ExactMetricGuard,RenderedText,TextNormalization}.scala | the exact-metric guard and TextBuilder have no tests that would fail if they broke, and the report states test claims that are false | rag-engineer**
   - I searched the whole test tree:
     - `checkRendered`, `isYear` and `TextBuilder` have no test references;
     - `ExactMetricGuard.scan` is exercised only through one Spark-style sentence (UnitsSuite.scala:134-138, SemanticContextSuite.scala:303-317);
     - normalization is exercised only through one template test (TemplatesSuite.scala:106-119).
   - Failure input: replace `checkRendered` with `Vector.empty`; or make `TextBuilder.fixed` accept digits; or drop `co-?authors?` or `k-core` from MetricTerms; or make `isYear` accept 5-digit runs. All rag tests would still pass.
   - Impact: layer 2 of the gate-5 enforcement is untested, and layer 3 is barely tested.
   - agent-report-05 claims "All 13 Spark-style metric sentences are detected; years, windows and numbers inside IDs are not" and that TextBuilder refuses digits. No such test exists. This violates DoD item 2 and the honest-report rule.
   - Fix: restore TextSuite.

4. **minor | modules/rag/src/test/scala/scholarchain/rag/scratch/ScratchSuite.scala (1 byte) | a leftover dead file in the test tree | human architect deletes it; rag-engineer removes any reference**
   - The guard blocks agents from deleting files. TextSuite.scala is also a 1-byte file today (see finding 3).

5. **minor | modules/storage/.../embedding/EmbeddingWorker.scala:155-174 and modules/rag/.../embedding/EmbeddingPipeline.scala:389-398 | `verifyEmbeddingQueue` is never called on the worker path | storage-engineer**
   - The report says "verifyEmbeddingQueue refuses a mismatch at startup", but the only callers are tests.
   - Failure input: the Terraform queue has no redrive policy, or a maxReceiveCount that differs from config.
   - Impact: transiently failing messages cycle until retention expires (repeated Bedrock cost), and the EMB#DLQ REDRIVE ledger records are false.
   - Fix: make `run` (or `EmbeddingPipeline.work`) verify the queue first.

6. **minor | modules/storage/.../embedding/IndexState.scala:121-151 and EmbeddingEnqueuer.scala:144-149 | skip-unchanged compares only (textHash, model), so changes to other metadata are never applied | storage-engineer, with rag-engineer for the design decision**
   - Failure input: a second graph run in which a researcher's rendered text is unchanged but the run-scoped `communityId` (set by Templates.scala:309), `metricVersion` or `runId` changed.
   - Impact: the unit is skipped as Unchanged. Re-putting the text would be EXISTING_CONFLICT anyway. The researcher-profile vector keeps the first run's communityId facet, so a `communityId` filter for the new run returns stale or empty results.
   - Storage disclosed the conflict but not the stale-filter consequence.

7. **minor | modules/storage/.../s3/RunArtifacts.scala (`SemanticTextStore.checkLocation`) | the pointer check does not refuse dot or empty segments | storage-engineer**
   - Failure input: `s3://<ragBucket>/semantic-context/../reports/x/<chunkId>.json` passes the prefix and suffix checks.
   - S3 keys are literal on the server, and document validation (chunk, index, hash) limits the impact. This is a hardening issue.
   - Fix: refuse `.`, `..` and empty segments.

8. **minor | modules/rag/.../embedding/EmbeddingPipeline.scala:191-252 | the direct path binds index and model only after embedding | rag-engineer**
   - Failure input: an index already bound to model A, and new (Absent) units under model B.
   - Impact: every Absent unit is embedded (Bedrock spend), and only then does `VectorLoader.load` fail with a binding CONFLICT. The queued enqueuer binds before doing any work.
   - Fix: call `storage.indexBinder.bind` before `embedAll`.

9. **minor | modules/core/.../config/EmbeddingConfig.scala and EmbeddingWorker.scala | no rule ties `visibilityTimeoutSeconds` to the worst-case batch processing time, and there is no visibility heartbeat | domain-engineer (rule) and storage-engineer**
   - Worst-case batch time is roughly `ceil(receiveBatchSize/concurrency) × apiCallTimeoutMs` plus retries.
   - Failure input: a small visibility timeout with slow Bedrock calls.
   - Impact: duplicate deliveries and repeated embedding cost. Correctness is still preserved by the EMB#DONE check and the writer's existing-key check.

10. **minor | modules/storage/src/test/scala/scholarchain/storage/StorageComponentsSuite.scala:416-422 and modules/rag/src/test/scala/scholarchain/rag/embedding/EmbeddingPipelineSuite.scala:200-201 | timing-dependent assertions | storage-engineer and rag-engineer**
    - The storage test asserts a concurrency peak of exactly 5 (and 2) using 150 ms sleeps; the rag test asserts a peak of at least 2 using 15 ms sleeps.
    - Under GC or CPU pressure on this memory-tight machine, these can fail without any defect.

ASSUMPTIONS:
- S3 Vectors returns stored metadata in a form equal to the written `MetaValue` map: numbers as doubles and lists in the same order. If it does not, every rerun becomes EXISTING_CONFLICT. This cannot be verified offline.
- The AWS SDK v2 does not normalize `..` in S3 keys. Not verified (finding 7).
- The enqueue budget reserves before it claims. Races and crashes can therefore over-count, which only refuses more work, never less; I treated this as acceptable. BUDGET_EXHAUSTED units already have their S3 text written, which is harmless.

RISKS:
- The model-version label contains the full model ID. With an inference-profile ARN, the account ID and Region end up in every vector's metadata and in the binding. The base ID and a profile ID for the same model also give different labels.
- The rag cost cap applies to the pre-run estimate only. Retries allow up to maxVectors × retry.maxAttempts calls, and the actual-cost check happens after the run.
- `SemanticContextRetriever.retrieve` does not bound the number of ContextQuery entries.
- Unicode normalization is applied to rag renderings but not to accepted external (Spark) texts placed in the context. JSON escaping still keeps the block intact.

MANUAL ACTION REQUIRED:
- The human deletes modules/rag/src/test/scala/scholarchain/rag/scratch/ScratchSuite.scala and its directory. The guard blocks agent deletion.
- The bounded 10,000-vector AWS ingestion is deferred to the cloud phases, as the reports state. Do not enable rag-integration.properties until findings 1 and 2 are fixed.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator routes the findings to their owners:
- build-engineer: finding 1;
- rag-engineer: findings 2, 3, 8 and part of 10;
- storage-engineer: findings 5, 6, 7 and part of 10;
- domain-engineer: finding 9;
- human: finding 4.

Then `sbt check` is rerun and I re-review.
