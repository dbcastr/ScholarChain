# Phase 15 agent report 24: rag-engineer, work order 12 (retrievable work summaries; export limit for 50K)

Archived by the orchestrator on 2026-11-22, verbatim from the agent's final report. The work was resumed after the previous Claude Code session ended mid-round.

STATUS: COMPLETE
OWNER: rag-engineer
WORK ORDER: docs/agent-runs/phase-15/work-order-12-rag.md, resumed after the earlier session ended. Also covers the coordinator's addition: agent-report-21 question 3, the maxRecords limit on the embedding path and its effect on loadBatch.

## Summary
- **Work summaries now reach answers.** SEMANTIC_EXPLANATION and TOPIC_FILTER questions retrieve them; no other question class does.
- **A side problem had to be fixed too.** Once they were retrievable, the short work summaries pushed the targeted documents out of the context budget. I fixed that with a per-query selection rule (below).
- **The 50K embedding run is no longer blocked by the shared 1,000,000 limit.** embed-enqueue now takes its own record limit as a run flag.
- **50K needs a larger task.** A small memory measurement shows embed-enqueue will run out of memory at 50K in the current 4096 MiB task. 8192 MiB is needed, which is a scale change for the human to approve.
- `sbt check` passes, with exact output below.

## Part 1: work summaries retrievable (work order 12)
**The fix.** I widened the existing work-index query instead of reducing the work-summary share in a v2 selection policy. Embed-enqueue never writes `paper-abstract` units, so SEMANTIC_EXPLANATION had no work-level context at all. A smaller share would only have wasted fewer vectors; widening the query makes the 12% useful.
- `SemanticContextAgent` (`semantic-context-agent-v2`) now asks the `paper-abstract-v1` index for both `work-summary` and `paper-abstract` in one query (one `In` filter).
- It does this for SEMANTIC_EXPLANATION and TOPIC_FILTER only. The query count and `topK` are unchanged.
- `paper-abstract` stays in the filter because the library can still produce it (`SemanticUnits.abstractChunks`).
- The mapping of document types to plan operations is versioned as `semantic-query-plan-v2`.

**The crowding problem and the selection rule.** The fixture context budget is 4000 tokens. Work summaries are short, so they come out closest by distance and filled it:
- for "Who works on query optimization?" the topic summary dropped out;
- for "Explain what Esther Nakamura researches" her profile dropped to 4th place.

I tried a strict priority first. It over-corrected: topic summaries with no word in common with the question pushed out relevant work summaries. The final rule (`context-selection-v2`, in `SemanticContextBuilder`):
- each query's closest document is selected first;
- everything else is then added in distance order;
- with a single query this is exactly the old behaviour;
- the block is still written in (distance, key) order, so the `semantic-context-v1` schema and the prompts are unchanged.

**Versions recorded.** Every answer's audit `stageVersions` now includes `semantic-context-agent-v2`, `semantic-query-plan-v2` and `context-selection-v2`.

**Safety rules are unchanged.**
- Retrieved text stays escaped data inside the semantic block.
- Work summaries are text-chunk evidence only.
- A claim backed only by semantic context is at most PARTIALLY_SUPPORTED and labelled.
- Exact values still come only from graph and metric evidence.

## Part 2: maxRecords and loadBatch (agent-report-21 question 3)
**What I changed inside modules/rag, and why not just raise maxRecords.**
- **New run flag.** `embed-enqueue --max-export-records <1..5,000,000>`. Without it, the limit is still `storageRuntime.load.maxRecords`, so behaviour is unchanged.
  - The summary now reports `details.exportMaxRecords` and `details.exportRecordsDeclared`.
  - The limit is not a rag run parameter, because an export is either read whole or refused.
- **Why not count fewer datasets.** All five datasets are needed: `semantic-summaries` carries the path summaries. The real issue is that rag opens five datasets at once, while each loader opens one to four. Raising the shared value for rag would loosen every loader.
- **Less memory.** `BoundedIngestion.records` still checks every row, but now keeps only the collaboration-path rows of `semantic-summaries`, streaming the rest past. That dataset holds about one summary per researcher window and per work (about 170-320k rows at 50K).
- **loadBatch.** It is now `min(maxRecords, embeddingQueue.maxEnqueuePerRun)`. A run never holds more than that many units, so a bigger maxRecords could never change batching. Raising maxRecords to 1M or 3M leaves this path unchanged, and a test pins that.

**Row estimate.** At 50K the five datasets total about 1.2-2.3M rows by my per-dataset estimate (storage-engineer's estimate is 3-4M; both are unverified). That is above 1M, so the change was needed.

**Memory probe.** New opt-in program `EmbedEnqueueMemoryProbe`; `sbt check` compiles it but never runs it. Synthetic rows in the ratios of agent-report-18's 50K estimates, `-Xmx2g`, one JVM:

| Works | Rows | Live heap after decode (MB) | Live heap after unit preparation (MB) | Export bytes alone (MB) |
|---|---|---|---|---|
| 2,000 | 60,814 | 114 | 133 | 39 |
| 8,000 | 243,274 | 433 | 508 | 137 |

Growth is linear: about 1.2 KB per decoded row plus about 0.5 KB per row of export bytes. Extrapolated:
- **10K:** about 0.55 GB peak (about 0.8 GB with real rows, which are larger). Fits the current 4096 MiB task.
- **50K:** about 2.7 GB peak synthetic, 3.5-4 GB with real rows (UNVERIFIED factor). That exceeds the roughly 3 GB heap of a 4096 MiB task.

**Values for infra-engineer:**
- 10K run: no flag needed. The 1,000,000 default covers about 0.3-0.5M rows.
- 50K run: set `--max-export-records 2500000` in `cmd_enqueue`, and `pipeline_task_size["embed-enqueue"].memory` 4096 → 8192 (cpu stays 1024; Terraform allows it).
  - 2.5M rows is the most an 8192 MiB task can hold with headroom. An export above it is refused cleanly instead of running out of memory.
  - Before the 50K run, check `exportRecordsDeclared` from the 10K run. If 5 times that exceeds 2.5M, the export is too big for one task, and the render path needs streaming (a follow-up rag work order).

## Benchmark (offline, benchmark-queries-v1, fake-synthesis-v1)
| Metric | Before | After |
|---|---|---|
| Claim support rate | 97.5% (238 of 244 VERIFIED, 6 PARTIALLY_SUPPORTED) | 97.5% (238 of 244 VERIFIED, 6 PARTIALLY_SUPPORTED) |
| Unsupported or conflicting claims | 0 | 0 |
| Non-verified claims labelled | 100% | 100% |
| Abstention correct | 100% | 100% |
| Graph evidence recall | 66/66 | 66/66 |
| Expected semantic documents in context | 27/27 | 27/27 |
| MRR of the first expected document | 0.803 | 0.715 |
| Work-level items in context | 0 | 15 items in 4 of the 5 questions that ask for them |
| Questions not asking for work-level context that got it | 0 | 0 (now a test gate) |

- **Abstention:** bq-34 (low-confidence identity) still abstains before semantic retrieval, so work summaries never override it.
- **Why MRR fell:** the closer work summaries are now written ahead of the expected document in distance order. Every expected document is still present.
- **Other classes untouched:** in a one-off comparison, all 37 benchmark questions that do not ask for work-level context had exactly the same semantic context as before.
- **Mid-way result:** before the selection rule, recall had dropped to 26/27 (bq-27 lost its topic summary).
- **Caveat:** the fake model builds its claims from the evidence it is given, so the support rate is a pipeline consistency check, not a measured groundedness rate.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/workflow/WorkLevelContextSuite.scala (12 tests)
- /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/scale/EmbedEnqueueMemoryProbe.scala (opt-in `main`)

FILES MODIFIED (under /home/daniel/Projects/ScholarChain/modules/rag/src/):
- main/scala/scholarchain/rag/workflow/Evidence.scala: query plan v2, work-level group, version constants
- main/scala/scholarchain/rag/workflow/CollaborationWorkflow.scala: stage versions; SEMANTIC_DISABLED uses the version constant
- main/scala/scholarchain/rag/context/SemanticContextBuilder.scala: `buildByQuery` with the per-query rule; `build` unchanged for a single query
- main/scala/scholarchain/rag/ingest/BoundedIngestion.scala: streaming `records`, `openExport`, `MaxExportRecordsCap`
- main/scala/scholarchain/rag/cli/EmbeddingCommands.scala: `--max-export-records` and summary details. This file also carries uncommitted work-order-07 changes.
- main/scala/scholarchain/rag/embedding/EmbeddingPipeline.scala: loadBatch minimum
- main/scala/scholarchain/rag/selection/EmbeddingSelection.scala: comment only (untracked work-order-07 directory)
- test/scala/scholarchain/rag/context/SemanticContextSuite.scala: 1 new test for the selection rule
- test/scala/scholarchain/rag/workflow/BenchmarkSuite.scala: work-level report line and gate
- test/scala/scholarchain/rag/cli/EmbeddingCliSuite.scala: 4 new tests; the expected summary keys gain `exportMaxRecords` and `exportRecordsDeclared`

COMMANDS RUN:
- Earlier session: `sbt -batch "rag/testOnly ..."` several times, `rag/scalafmtCheckAll rag/test`, `sbt -batch check` three times (failed only on other agents' format checks at the time), and temporary diagnostic suites, now deleted.
- This session, all through the existing sbt server: `sbt --client "rag/testOnly ...EmbeddingCliSuite ...WorkLevelContextSuite"` (3 runs), `sbt --client rag/Test/compile`, `sbt --client "export rag/Test/fullClasspath"`, `java -Xmx2g -cp <cp> scholarchain.rag.scale.EmbedEnqueueMemoryProbe 2000` and `8000`, and `sbt --client check`.
- Only one sbt process ran at a time.

TEST RESULTS: the rag module has 405 tests, all passing (3 ignored); 388 before the earlier session. 17 are new: 12 in WorkLevelContextSuite, 1 in SemanticContextSuite, 4 in EmbeddingCliSuite. They cover:
- a work summary in the fake vector store is retrieved for SEMANTIC_EXPLANATION and for TOPIC_FILTER;
- 8 other question classes query exactly what they did before and get no work summaries;
- an injection-carrying work summary stays escaped data, and the answer does not abstain on its text;
- number, rank and bridge claims citing only a work summary are not verified, and the plan and graph evidence are unchanged;
- the topic summary and the resolved profile survive the budget;
- the versions are recorded;
- export limit: the default, a configured limit below the total, the flag in both directions, flag validation (exit 2), the run ID unchanged by the flag;
- non-path Spark summaries are checked but not kept, and a bad one still refuses the run;
- loadBatch.

The existing injection tests (PlannerInjectionSuite, SemanticContextSuite, the adversarial benchmark kinds) all pass.

VALIDATION RESULTS: `sbt --client check` from the repository root, exit 0, no edits after it started:
```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] scalafmt: Checking 4 Scala sources (/home/daniel/Projects/ScholarChain)...
[info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain)...
[info] scalafmt: Checking 3 Scala sources (/home/daniel/Projects/ScholarChain/modules/rag)...
[info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain/modules/rag)...
[info] Passed: Total 381, Failed 0, Errors 0, Passed 381
[info] Passed: Total 381, Failed 0, Errors 0, Passed 381
[info] Passed: Total 152, Failed 0, Errors 0, Passed 152
[info] Passed: Total 489, Failed 0, Errors 0, Passed 489, Ignored 2
[info] Passed: Total 405, Failed 0, Errors 0, Passed 405, Ignored 3
[info] Passed: Total 215, Failed 0, Errors 0, Passed 215
[info] Passed: Total 125, Failed 0, Errors 0, Passed 125
[info] Passed: Total 137, Failed 0, Errors 0, Passed 137
[info] Passed: Total 286, Failed 0, Errors 0, Passed 286
[info] Passed: Total 15, Failed 0, Errors 0, Passed 15
[info] Passed: Total 5, Failed 0, Errors 0, Passed 5
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] elapsed time: 612 s (0:10:12.0)
```
Full log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/c1d5cfaa-d0e5-409e-bece-e85df202a846/scratchpad/check-final.log

PROMPT AND MODEL VERSIONS: no prompt changed; prompts/** is untouched. No model identifier changed. New versions: `semantic-context-agent-v2` (was v1), `semantic-query-plan-v2`, `context-selection-v2`. The schemas `semantic-context-v1` and `graph-evidence-v2` and the template set `rag-templates-v1` are unchanged.

GROUNDEDNESS AND RETRIEVAL RESULTS: see the benchmark table above.

ASSUMPTIONS:
- Whether S3 Vectors accepts an `$in` filter on `documentType` was not checked in this session. The storage filter already renders `In`, and the fake store evaluates it.
- The 50K row counts and the factor for real rows being larger than synthetic ones (1.3-1.5x) are estimates.
- The export limit is a run flag set by Terraform, like `--max-units` and `--selection-target`, so no core configuration field is needed.

RISKS:
- No relevance cutoff: work hits with no word overlap (distance 1.0) can fill leftover budget (seen in bq-30). A maximum-distance setting would need a core configuration field (domain-engineer).
- The fixture uses a bag-of-words embedding; with Titan embeddings, relative distances may differ.
- 50K memory, as above. Reducing it further needs a streaming render path.
- The guard hook gave false positives on three of my heredoc and grep commands. I used the Edit tool instead and did not retry them.

MANUAL ACTION REQUIRED:
- infra-engineer, 50K run: add `--max-export-records 2500000` to `cmd_enqueue` (or a Terraform variable defaulting to unset) and set `pipeline_task_size["embed-enqueue"] = { cpu = 1024, memory = 8192 }`. The memory change needs human approval as a scale change.
- A new image and a reviewed deploy are needed for these changes to take effect.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: retrieval and groundedness evaluation, code review
