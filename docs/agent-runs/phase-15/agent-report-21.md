# Phase 15 agent report 21: storage-engineer, work order 09 (loaders at the 10K and 50K scale)

Archived by the orchestrator on 2026-11-22, verbatim from the agent's final report. The work was resumed after the previous Claude Code session ended mid-round; the human limited parallel agents to 2 (decision-08).

Orchestrator note: the single gate failure (`LocalRawZoneSuite`) comes from dataset-engineer's in-progress manifest change for OpenAlex (work order 11), not from storage. It is routed to dataset-engineer, and to hadoop-engineer if the test must follow the intended manifest.

STATUS: BLOCKED-ON (repository gate only). The storage work for work order 09 is done. Format check and compile passed in `sbt check`, and all 489 storage tests passed. `sbt check` itself failed, on one hadoop test. The cause is dataset-engineer's uncommitted change to `datasets/dataset-manifest.yaml`, not anything in storage or entity-resolution, so waiting will not clear it.

OWNER: storage-engineer
WORK ORDER: docs/agent-runs/phase-15/work-order-09-storage.md (decisions 07 and 08; agent-report-18 sections 1 and 4)

## Answers to the four questions

**1. Memory at 10K and 50K, within the current 4 GB task (about a 3072 MB heap)**

Measured with a new scale probe on synthetic rows in the Spark and `core` shapes, run in its own JVM with `-Xmx3072m`. The services image sets MaxRAMPercentage=75, so a 4096 MB task gets about a 3072 MB heap.

| Load | Rows | Result before the fixes | Peak live heap after GC now |
|---|---|---|---|
| Neptune planner, 10K upper estimate | 767,000 (nodes 75k, edges 260k, coauthor-edges 180k, supporting 252k) | **Out of memory** | **1727 MB**. Plan built in 43 s with 0 rejects; 7 CSV files, 331 MB; the plan itself keeps 819 MB |
| MetricsLoad prepare, 50K upper estimate | 230,000 | not measured | 967 MB (63 s) |
| NameIndex build, 50K upper estimate | 100,000 researchers + 750,000 assignments | not measured | 1030 MB (63 s); the result keeps 182 MB |

The fixes are in storage code:
- **Neptune planner:** it kept every accepted row's parsed JSON tree (`SourceRow`) only to read its location and hash later. It now keeps just those two strings (`RowRef`). This fixed the out-of-memory error; a run with only this fix peaked at 2102 MB.
- **CSV rendering:** each file is now written into one builder instead of a list of line strings plus a join. Output is byte-identical. This brought the peak from 2102 MB to 1727 MB and the time from 110 s to 43 s.
- **NameIndex builder:** it used to read every input row into a list before decoding (850k rows at 50K). It now decodes rows as they stream. The "over maxRecords" refusal works as before, before anything is written, and names the first over-bound input in the order researchers, assignments, institution nodes.

Recommendation for infra-engineer and the human (a scale change, not my edit): the synthetic 10K Neptune load fits in 4096 MB with about 44% headroom. Real rows are larger (titles, more properties and sources), so I recommend `pipeline_task_size["storage-loader"].memory` 4096 → 8192 for the 10K Neptune run, keeping cpu 1024. Fargate allows that pair. It costs roughly $0.02 more per run (UNVERIFIED price). 50K needs no change: no Neptune load, and about 1 GB live.

**2. Write time: bounded concurrency is implemented for MetricsLoad and NameIndexLoad**

- The bound is min(8, `storageRuntime.http.maxConnections`), hard cap 32; the course config's 50 connections gives 8. There is no `core` field for it, so it is a documented constant (reason in `BoundedParallel.scala`): 8 writers at about 4-10 ms per PutItem give 800-2000 puts/s. That stays under the 4000 write units/s a new on-demand table accepts, and turns the 20-50 minute sequential estimate into minutes (estimated, not measured in AWS).
- If the human wants the bound in configuration, domain-engineer could add `storageRuntime.load.writeConcurrency`: an integer 1..32, required, course value 8. This is optional and does not block anything.
- **Idempotency and conditional writes are unchanged:**
  - every write is still put-if-absent with content comparison;
  - writes that share a primary key run in order on one worker;
  - each phase finishes before the next starts, so markers are still written before any name entry;
  - outcomes are applied in input order, so counts, rejects and rankings equal the sequential load;
  - after a fatal error no new write starts, and writes already in flight finish (a rerun completes the load).
- **Throttling:** retried with the existing jittered backoff (`storageRuntime.retry`) and counted. Both reports gain `storeCalls` (calls, retries, throttled), and the CLI output gains `details.storeCalls` with the `writeConcurrency` used.

**3. maxRecords**

1,000,000 covers the 10K Neptune planner (at most about 800k) and the 50K MetricsLoad (at most 230k), researchers (at most 100k) and assignments (at most 750k). It is read in these places:
- **The Spark export reader** (`StorageComponents.openLoadExport` → `SparkLoadExport.open`): the declared record total, **summed over the requested datasets**. Used by:
  - neptune-load (4 datasets);
  - metrics-load (`researcher-metrics`);
  - name-index-load with `--graph-run-dir` (`graph-nodes`, all node types);
  - **rag's embedding path** (`EmbeddingCommands`, `BoundedIngestion`), which sums 5 datasets: graph-nodes, graph-edges, coauthor-edges, researcher-metrics, semantic-summaries.
- **NeptuneLoadPlanner**: the 4 inputs counted together.
- **MetricsLoader** prepare/load.
- **The name-index bounds**: each input separately (researchers, assignments, institution nodes).
- **vector-load** (`EmbeddedUnitFile.read`): declared lines.
- **rag `DirectEmbeddingBounds.loadBatch`**: units per vector-load batch.

Risk for rag-engineer and infra-engineer: rag's 50K embedding open sums 5 datasets, which could be 3-4M rows and so be refused at 1M (UNVERIFIED). Raising the value also raises rag's `loadBatch`.

**4. Assignments**

They are not one row per *resolved* mention. They are one MatchDecision per clustered mention, whatever the outcome (ACCEPTED, CONFLICT, ...), from every source that has a work record in the run (dblp, OpenAlex and Crossref mentions all reach ER). Mentions without a work record get none. Evidence: `Resolver.scala` builds assignments as `clusters.flatMap(members => members.map(assignment(...)))`, and `MatchContext.orphanMentions` excludes mentions without works. The builder groups decisions by `sourceId` and indexes a researcher only when it has exactly `mentionCount` ACCEPTED decisions. So report-18's 100-150k / 500-750k (about 3x the dblp mentions) is plausible.

## Files

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/common/BoundedParallel.scala (WriteConcurrency, StoreCallStats/StoreCallCounts, BoundedParallel)
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/loaders/LoaderScaleSuite.scala (17 tests)
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/scale/LoaderScaleProbe.scala (opt-in `main`, never run by `sbt check`)

FILES MODIFIED (all under /home/daniel/Projects/ScholarChain/modules/storage/src/):
- main/scala/scholarchain/storage/StorageComponents.scala (`loadWriteConcurrency` wiring)
- main/scala/scholarchain/storage/cli/LoaderCommands.scala (`details.storeCalls`)
- main/scala/scholarchain/storage/dynamodb/DynamoStore.scala (counted `ImmutableWrites.put`/`get`, `keyString`)
- main/scala/scholarchain/storage/loaders/MetricsLoader.scala (concurrent writes, `storeCalls`)
- main/scala/scholarchain/storage/loaders/ResearcherNameIndexLoader.scala (phased concurrent writes, `storeCalls`, streaming builder; the "max is ambiguous" error is fixed by renaming to `limit`)
- main/scala/scholarchain/storage/neptune/NeptuneLoadPlanner.scala (`RowRef`)
- main/scala/scholarchain/storage/neptune/OpenCypherCsv.scala (single-builder rendering)
- test/scala/scholarchain/storage/StorageFixtures.scala (thread-safe fake clock and sleeper)
- test/scala/scholarchain/storage/cli/LoaderCliSuite.scala (asserts `storeCalls`)

## Commands and results

COMMANDS RUN:
- `sbt -batch storage/Test/compile` (several times)
- `sbt -batch "storage/testOnly ...LoaderScaleSuite"`
- `sbt -batch storage/scalafmtAll storage/scalafmtCheckAll storage/test`
- `sbt -batch "export storage/Test/fullClasspath"`
- `java -Xmx3072m -cp <cp> scholarchain.storage.scale.LoaderScaleProbe neptune 10000 | metrics 115000 | nameindex 100000 750000`
- `sbt -batch check`

Only one sbt process ran at a time.

TEST RESULTS:
- `storage/scalafmtAll` reformatted 1 file, and `scalafmtCheckAll` then passed. DynamoStore.scala now passes the format check (the earlier "not formatted" finding is resolved).
- `storage/test`: Passed: Total 489, Failed 0, Errors 0, Passed 489, Ignored 2.
- Mutation check: with the committed planner restored, the Neptune row-retention test failed; with the fix it passes.

VALIDATION RESULTS (`sbt check` exact summary, finished Nov 22 2026 4:56:10 PM). Format and compile steps all `[success]`, then:
```
[info] Passed: Total 381, Failed 0, Errors 0, Passed 381
[info] Passed: Total 381, Failed 0, Errors 0, Passed 381
[info] Passed: Total 152, Failed 0, Errors 0, Passed 152
[info] Passed: Total 489, Failed 0, Errors 0, Passed 489, Ignored 2
[info] Passed: Total 401, Failed 0, Errors 0, Passed 401, Ignored 3
[info] Passed: Total 215, Failed 0, Errors 0, Passed 215
[info] Passed: Total 137, Failed 0, Errors 0, Passed 137
[error] Failed: Total 125, Failed 1, Errors 0, Passed 124
[error] Failed tests:
[error] 	scholarchain.hadoop.config.LocalRawZoneSuite
[info] Passed: Total 286, Failed 0, Errors 0, Passed 286
[info] Passed: Total 15, Failed 0, Errors 0, Passed 15
[error] (hadoop / Test / test) sbt.TestsFailedException: Tests unsuccessful
[error] Total time: 653 s (0:10:53.0), completed Nov 22, 2026, 4:56:10 PM
```
The failing assertion is `LocalRawZoneSuite.scala:46`: expected Crossref, obtained OpenAlex. `.last-test-attempt` was updated at 16:56:28; `.last-test-run` was not.

IDEMPOTENCY AND BOUNDS EVIDENCE (all in LoaderScaleSuite):
- **Bound reached and never exceeded:** a gated fake store sees exactly 4 calls in flight for metrics with concurrency 4, 5 for the name index with 5, and 1 when sequential.
- **Same result as sequential:** concurrent and sequential writes give identical reports, identical table contents and identical top-k rankings, for both loaders.
- **Idempotent replay:** a concurrent rerun writes nothing and reports everything Unchanged.
- **Conflicts still detected:**
  - metrics: exactly 8 EXISTING_CONFLICT rejects, stored records untouched, conflicting researchers left out of the rankings, same as sequential;
  - name index: the conflicting candidates are refused and their keys marked, same as sequential.
- **Throttling counted:** every first put is throttled; `storeCalls` = (2×items, items, items) and the final table equals the sequential one. Throttling beyond the retry budget gives THROTTLED.
- **Executor:** results come back in input order, same-key writes run in order, no element starts after a stop, and a task's exception reaches the caller.
- **Memory regressions:** weak-reference tests show the planner and the builder keep no parsed row (0 still reachable).
- **Configuration:** the composition wires `WriteConcurrency` from `http.maxConnections` (6 in the test config); the CLI reports `storeCalls.writeConcurrency` = 6.
- **maxRecords refusal** still names the over-bound input.

## Assumptions, risks, manual actions

ASSUMPTIONS:
- The probe's row shapes and ratios match report-18's upper estimates (4 mentions per work, 2.5 researchers per work, 18 coauthor edges per work, 1.4 supporting works per edge).
- In-Region PutItem takes about 4-10 ms (UNVERIFIED).
- A loader task's heap is 75% of task memory.

RISKS:
- Real rows are larger than synthetic ones, hence the 8192 MB recommendation for the 10K Neptune run.
- At 50K, rag's export open, which sums 5 datasets, may exceed maxRecords 1M.
- After a fatal error, up to 7 writes already in flight may still complete. They are idempotent, and the refusal message counts them.
- DynamoDB throughput and write time are not measured in AWS: the bounded AWS profile was not approved by this work order and was not run.

MANUAL ACTION REQUIRED:
- **infra-engineer, in infra/config (both configs):** `storageRuntime.load.maxRecords: 1000000`. Keep `storageRuntime.http.maxConnections` at 8 or more (50 today) so the bound is 8. Optionally lower `storageRuntime.neptune.csvRowsPerFile` (100000) to shrink memory spikes while rendering.
- **infra-engineer and the human, Terraform scale change:** `pipeline_task_size["storage-loader"] = { cpu = 1024, memory = 8192 }` for the 10K Neptune run (recommended, not required by the measurement).
- **rag-engineer:** check the 50K embedding open against maxRecords, and the effect of a 1M `loadBatch`.

BLOCKED-ON OWNER: dataset-engineer (or hadoop-engineer, if the manifest change is intended and the test must change). The orchestrator routes.

BLOCKED-ON EVIDENCE:
- The uncommitted `datasets/dataset-manifest.yaml` diff changes the OpenAlex `raw_prefix` to `s3://${SCHOLARCHAIN_RAW_BUCKET}/openalex/snapshot_date=YYYY-MM-DD/`, with a note: "Course runs: YYYY-MM-DD is the UTC date the API subset retrieval started".
- `modules/hadoop/src/test/scala/scholarchain/hadoop/config/LocalRawZoneSuite.scala:46` allows a `YYYY-MM-DD` date only for Crossref.
- No storage or entity-resolution file is involved.

NEXT GATE: contract tests and bounded load test, code review. Rerun `sbt check` after the manifest/hadoop mismatch is resolved.
