# Phase 15 review report 07a: code-reviewer, Scala modules of the 10K/50K round

Archived by the orchestrator on 2026-11-22, verbatim from the reviewer's final report.

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: docs/agent-runs/phase-15/review-order-07.md, review 07a (modules/hadoop, modules/entity-resolution, modules/storage, modules/rag; claims of agent-report-19, -20, -21, -22, -24). Base is HEAD 5c60817.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN: only read-only commands: git status, git diff (per module and per file), cat/sed -n/grep/ls/find over the changed and untracked files, their callers and their tests, and `python3 -I -m json.tool` on target/check/20261123T002100Z-5c6081785bc1/summary.json. I ran no sbt.
TEST RESULTS: not run (the reviewer is read-only). I observed: target/check/20261123T002100Z-5c6081785bc1/summary.json has "passed": true for all 12 gates (G5 sbt check exit 0, gitSha 5c60817, treeDirty true, finished 2026-11-23T00:42:44Z). `find modules -name '*.scala' -newer` that summary (excluding target/) returned nothing, so no Scala source changed after that check.
VALIDATION RESULTS: I checked each focus item of 07a against the code.

- **H-1 parity and the file pin (hadoop): verified.**
  - The driver (PipelineDriver.scala:197-243) and `CombineWholeFileInputFormat.expand` (CombineWholeFileInputFormat.scala:111-120) expand the same globs the same way: globStatus, files only, distinct, sorted. Both compare qualified paths in `fingerprint`.
  - `listStatus` fails before any task when there is no pin or when the file set differs.
  - `register` refuses globs containing ',' or ';' and refuses a second registration per job. Only ORCID uses this format, so DelegatingInputFormat makes one group and one getSplits call.
  - Files are never split; `nextKeyValue` refuses offset != 0 and files over 2 GiB.
  - The keys are the qualified file path, as before.
  - The parity test compares every output file byte for byte against the old WholeFileInputFormat wiring under LocalJobRunner (CombineWholeFileInputFormatSuite.scala:279-295).
  - dblp, OpenAlex, Crossref and OpenCitations wiring is unchanged.
- **ER (entity-resolution): verified.**
  - Byte identity:
    - `foreachLine` (ExportReader.scala:93-126) splits on '\n' only and keeps the old 1-based line numbers. Blank lines are skipped, as with the old `split('\n')`.
    - `Out.writeLines` writes the same bytes as `mkString` for valid strings.
    - `CandidatePool` and `Features.sharedBoxes` swap only object identity. Map types and keys are unchanged, so iteration order is unchanged. +0.0 and -0.0 keep their separate boxes.
    - The Resolver shares one Provenance value without changing it.
    - `PolicyV2.termRule` gives the same strings.
  - The memory preflight runs before decoding and never drops a candidate:
    - it either refuses with exit 2 and writes nothing, or proceeds;
    - `warn` and `enforce` write identical pair decisions (MemoryPreflightSuite.scala:62-99);
    - the verdict and timings go to stderr only.
- **Storage loaders: verified, apart from finding 1.**
  - Every write is still put-if-absent with content comparison (DynamoStore.scala:234-280).
  - Writes with the same key run in order on one worker, grouped by `keyString` over the primary key.
  - Phases are sequential, so all markers are written before any name entry.
  - Outcomes are applied in input order.
  - Metrics: CONFLICT and LIMIT_EXCEEDED stay rejects; any other error is fatal, as before.
  - Throttled answers are counted through `StoreCallStats.observe`.
  - The production Retrier uses ThreadLocalRandom, and InMemoryDynamoStore is synchronized.
  - The streamed name-index `Bounded` iterator still refuses limit+1 rows, because assemble drains every input with foreach. The boundary is tested: maxRecords 10 passes, 9 is refused (LoaderScaleSuite.scala:154-183).
  - Neptune `RowRef` and the single-builder CSV produce the same output as before, including the header-only case.
- **Embedding selection (rag): verified.**
  - The 10,000 bound is enforced three times: at parse (`f.int(..., 1, MaxTargetCap)`), in `SelectionSettings.of`, and by a `require` against MaxEnqueuePerRunCap.
  - No padding: the selected chunk IDs are distinct, and the quotas sum to min(target, available).
  - Determinism: every ranking is a total order ending in the chunk ID, and the output is in IdOrdering.
  - Provenance: the `embeddingSelection.*` parameters, including `selectedChunkIdsSha256`, feed `RunId.of`. Keys that collide with base parameters are refused.
  - `rebind` changes only `runId`. The chunk ID binds the entity, version, type, ordinal and text hash, not the run ID, so vector keys are unchanged. Every unit on this path is rag-rendered under the base run, so the refusal of foreign units cannot fire on real input.
  - With no selection policy the run is unchanged: an empty extra map gives exactly `parameters`.
- **Retrieval (rag): verified.**
  - Work summaries are queried only for SEMANTIC_EXPLANATION and TOPIC_FILTER, through one `$in` filter on the `paper-abstract` index, which the storage catalog maps to both types (VectorModel.scala:328). That filter was already rendered as `$in` before this change.
  - Retrieved items stay escaped data in the semantic block. The verifier and prompts are unchanged.
  - BenchmarkSuite now fails if work-level items reach a question whose plan does not ask for them.
  - A single query keeps v1 ordering.
- **Export-limit flag: verified.**
  - Validated at parse, 1..5,000,000.
  - The byte bound is the same `MaxCompressedBytesCap` that `openLoadExport` uses.
  - It is not a run parameter.
  - Keeping only the path summaries does not change rendering: GraphRenderInputs already filtered to `collaboration-path`, and `pathSummaries` has no other reader.
  - `loadBatch` = min(maxRecords, maxEnqueuePerRun) is correct, because the session's maxUnits is maxEnqueuePerRun.
- **GraphRenderInputs index: verified.** It produces the same coauthor pairs as the old scan, and a self-pair is counted once.
- **Ownership: verified.** Every changed or untracked file is inside its owner's module. rag imports only core and storage, and nothing imports hadoop or spark.

VERDICT: APPROVE (no critical or major finding; two minor findings to route)

FINDINGS:
1. minor | modules/storage/src/main/scala/scholarchain/storage/common/BoundedParallel.scala:125-130 (callers MetricsLoader.scala:456-457, ResearcherNameIndexLoader.scala:876, 893, 935, 983)
   - **Failure input:** a write task on a worker thread throws a fatal Throwable that `NonFatal` does not catch. Examples: StackOverflowError, NoClassDefFoundError or another LinkageError, InternalError.
   - **Mechanism:**
     - The worker thread dies through the default uncaught-exception handler. `failure` stays null and `stopped` stays false.
     - The rest of that worker's group, and any group it would have taken next, get result None. If every worker dies (for example a LinkageError on first use of an SDK class), every result is None.
     - The callers treat None as "not started after a stop" (`case (_, None) => None`, `o.foreach`), so the item is skipped silently.
     - `MetricsLoader.write` / `ResearcherNameIndexLoader.write` then return Right with partial or zero counts, and the CLI reports success.
   - **Impact:**
     - A partial load is reported as success. Metric items, and the rank items derived from them, are missing.
     - Name-index candidates are missing, and so are their name entries.
     - The sequential path (`workers <= 1`) propagates the same Throwable, so behaviour now depends on the concurrency.
     - The scaladoc (lines 86-87: "A task that throws stops the run; the first throwable is rethrown") is false for these Throwables.
     - The services image sets `-XX:+ExitOnOutOfMemoryError` (packaging/services/Dockerfile:38), so OutOfMemoryError is covered. The other fatal Throwables are not.
     - LoaderScaleSuite.scala:657-664 tests only an IllegalStateException.
   - **Fix (storage-engineer):** catch every Throwable in the worker (record it and set `stopped`), rethrow it after join, and add a test that throws a fatal Error.
   - **Owner:** storage-engineer.
2. minor | modules/entity-resolution/src/main/scala/scholarchain/er/pipeline/ResolveCli.scala:44-56 (doc claim "The bytes written are the same as before")
   - **Failure input:** a record string that holds an unpaired UTF-16 surrogate.
   - **Mechanism:** `Files.newBufferedWriter` uses a REPORT encoder, so it throws MalformedInputException part-way through a file. The old `String.getBytes(UTF_8)` wrote '?' instead.
   - **Impact:** the run fails with a partly written output file instead of writing a substituted byte. The byte-identity claim holds for every well-formed string.
   - **Reachability is not verified:** Hadoop's Text output normally replaces malformed input. I report it only because the scaladoc and agent-report-22 state unconditional byte identity.
   - **Fix:** either qualify the claim, or use an encoder with `onMalformedInput(REPLACE)` to keep the old bytes.
   - **Owner:** entity-resolution-engineer.

ASSUMPTIONS:
- The Hadoop behaviour I relied on (DelegatingInputFormat grouping, CombineFileInputFormat packing with node and rack minimums of 0, and zero-length files kept as one block) is from Hadoop 3 source as I know it. I did not re-read the jar. The LocalJobRunner parity test exercises the real path, including split serialization.
- Copies of a unit that share a chunk ID share entity, type and text, because the chunk ID binds them. If two copies ever differed only in window, `byChunk.values.map(_.head)` in EmbeddingSelection.scala:345 could rank by an input-order-dependent window. I found no producer of such copies.

RISKS:
- A pin mismatch surfaces as an IOException thrown by `job.waitForCompletion` (JobSubmitter.writeSplits). The driver's structured "stage normalize: job failed" error and its pipeline report are skipped. It still fails closed, with a non-zero exit and no output directory created. The suite tests `getSplits` directly, not the driver path.
- `context-selection-v2` heads: when a query's closest hit is also returned closer by another query, the dedup gives it to the other query. The first query's head then becomes its next-closest item, which may be far but still goes ahead of closer items. This is benign for grounding (context data only) but can waste budget. The offline MRR fell from 0.803 to 0.715, as reported.
- New tuning constants are versioned code constants rather than core configuration fields: `WriteConcurrency.Default`=8, `DefaultMaxSplitBytes`=64 MiB, the MemoryPreflight coefficients and the selection shares. The reports name the optional domain-engineer route for each. I did not raise them as findings because they are policy and performance constants, not environment values.
- agent-report-22's comparison of the ER outputs with HEAD was observed before the session restart, and its scratch evidence was wiped. The code-level equivalence holds by inspection (finding 2 aside), but there is no retained artifact.
- The memory and throughput figures are synthetic and not measured in AWS (UNVERIFIED in the reports). The scale changes (8192 MiB tasks, ER `-Xmx`) are in review 07b's scope.

MANUAL ACTION REQUIRED: none from this review. The orchestrator routes finding 1 to storage-engineer and finding 2 to entity-resolution-engineer. Both are minor and do not block commit C2 if the human accepts them as follow-ups.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: orchestrator routes findings to owners; re-review after repair (or human accepts the minor findings as follow-ups), then review 07b's verdict and the human gate for C2.
