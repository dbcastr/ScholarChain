# Phase 12, agent report 15: storage-engineer (repair 11 step 11c: F3 metrics-load, plus vector-load)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: storage-engineer
WORK ORDER: Phase 12 (reopened), repair 11, step 11c. Finding F3 (minor) from review-report-05: metrics-load wrote to DynamoDB before it applied `--max-rejects`.

Summary: metrics-load now checks `--max-rejects` before any DynamoDB write. When the rejects are over the bound it writes no metric item and no ranking item. While checking item 4, I found vector-load had the same defect and fixed it the same way. The new tests failed on the old code (17 items left in the table; 1 vector written) and pass now. `sbt check` passes with 2374 tests passed, 0 failed, 5 ignored.

FILES CREATED: none

FILES MODIFIED (all under modules/storage/**):
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/loaders/MetricsLoader.scala
  - Split `load` into `prepare`, which validates rows and builds every metric item with no DynamoDB call, and `write(plan)`.
  - New `MetricsLoadPlan`; its constructor is `private[loaders]`, so only the loader can build one.
  - `prepare` also runs `WritePolicy.check` on each metric item, so OVERSIZE items are rejected before any write.
  - `load` is still `prepare` then `write`, with the same API and the same report.
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/StorageComponents.scala: new `prepareMetrics`; `loadMetrics` now calls `prepareMetrics` and then `write`.
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/cli/LoaderCommands.scala
  - metrics-load: `prepareMetrics`, then the gate, then `metricsLoader.write`, then the existing check on all rejects after the write. The doc comment now describes this order.
  - vector-load: gate on decode rejects plus `VectorLoader.precheck` before any write. The doc comment is updated.
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/loaders/VectorLoader.scala
  - The store-free checks in `admit` are moved into a new `check`; behaviour is unchanged.
  - New public `precheck(runId, units)`. It makes no store call and lists only rejects that `load` is certain to produce, so it never overstates them.
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/vectors/VectorWriter.scala: new `requestBudgetBytes` accessor.
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/cli/LoaderCli.scala: the `ExitCodes.Input` doc comment and the `--help` exit-code text now state that validation rejects refuse the load before any item is loaded.
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/cli/LoaderCliSuite.scala
  - Replaced the old metrics test (it asserted the old order) with "metrics-load: rejects over --max-rejects refuse the load before any DynamoDB write (exit 4)".
  - Added "vector-load: a unit the loader rejects over --max-rejects stops the load before any write".
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/loaders/LoadersSuite.scala: added "metrics prepare validates and rejects without any DynamoDB call; write stores the plan" and "vector precheck finds exactly the store-free rejects of a load, without any store call".

Other storage files already showed as modified or untracked in git status (ResearcherNameIndexLoader, S3Layout, S3Suite, ResearcherNameIndexSuite, and the untracked cli/ directory). Those changes come from earlier repairs. In the files where I worked, my diff contains only my changes.

COMMANDS RUN:
- `pgrep -fa sbt-launch` and `ps` before each sbt run. No other sbt was running; the only match was pgrep's own command line, and `ps` showed only my JVMs.
- `sbt -batch "storage/testOnly scholarchain.storage.cli.LoaderCliSuite"`, run with the new tests and the old CLI order (to show the failure).
- `sbt -batch storage/scalafmtAll "storage/testOnly ..."`, `sbt -batch storage/scalafmtAll storage/test` (twice), then `sbt -batch check`.
- The shell guard refused one Python heredoc edit (a false match for scripts/deploy.sh). As the guard instructs, I did not retry a variant and made the same edits with the Edit tool. I did not run or name any gated script.

TEST RESULTS:
- Run against the old CLI order, both new CLI tests failed (2 failed, 19 passed, 21 total):
  - metrics: `LoaderCliSuite.scala:417 assertEquals(rt.dynamo.itemCount(LogicalTable.ResearcherMetricCache), 0, "no item written")` returned 17. The failed run had left 17 metric and ranking items.
  - vector: `LoaderCliSuite.scala:854 assertEquals(rt.vectors.vectorWriteCount, 0, "no vector written")` returned 1.
- After the fix, `sbt -batch storage/test` gave: `[info] Passed: Total 425, Failed 0, Errors 0, Passed 425, Ignored 2`. Baseline was 422 with 2 ignored; I added 3 tests and replaced 1.
- `sbt -batch check` exited 0. Passed lines, exactly as printed:
  - `[info] Passed: Total 381, Failed 0, Errors 0, Passed 381`
  - `[info] Passed: Total 381, Failed 0, Errors 0, Passed 381`
  - `[info] Passed: Total 425, Failed 0, Errors 0, Passed 425, Ignored 2`
  - `[info] Passed: Total 140, Failed 0, Errors 0, Passed 140`
  - `[info] Passed: Total 196, Failed 0, Errors 0, Passed 196`
  - `[info] Passed: Total 292, Failed 0, Errors 0, Passed 292, Ignored 3`
  - `[info] Passed: Total 116, Failed 0, Errors 0, Passed 116`
  - `[info] Passed: Total 15, Failed 0, Errors 0, Passed 15`
  - `[info] Passed: Total 137, Failed 0, Errors 0, Passed 137`
  - `[info] Passed: Total 286, Failed 0, Errors 0, Passed 286`
  - `[success] Total time: 1087 s (0:18:07.0), completed Nov 10, 2026, 11:36:59 PM`
  - `[info] Passed: Total 5, Failed 0, Errors 0, Passed 5`
  - `[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run`
- Sum: 2374 passed, 0 failed, 5 ignored. That is the baseline (2371 / 0 / 5) plus the 3 new tests.

VALIDATION RESULTS:
1. metrics-load (required items 1 and 2):
   - It now runs `prepareMetrics`, which makes no DynamoDB call, then the gate.
   - Over the bound: exit 4, `written` false, `loaded` 0, no metric or ranking item, and `writeCount` 0.
   - Within the bound: the same as before. It writes the valid items and their rankings, reports the reject and exits 0, and a rerun writes nothing.
   - I followed name-index-load exactly: `if (rejects.size > maxRejects) LoaderSteps.rejects(...)`, which writes the rejects report to S3 put-if-absent and then refuses. vector-load uses the same pattern.
2. Feature test (item 3): it asserts exit 4, `itemCount(ResearcherMetricCache) == 0`, `writeCount == 0`, an empty top-K, and the report contents. It then checks that a within-bound run writes 3 metric items plus their ranking items and that `loaded` equals the number of items in the table. It failed against the old order, as shown above.
3. Other loaders (item 4):
   - neptune-load: already gates `plan.rejects` before opening the bulk loader. No change.
   - name-index-load: already gates the build rejects before any write. No change. One residual is listed under RISKS.
   - **vector-load: fixed.** Before, a line that decoded but failed the loader's own checks only produced its reject after other units' index bindings (DynamoDB) and text documents (S3) were written. The valid vectors were then written too, and only then did the run fail with exit 4. The checks involved were dimension, document type, TextUnit or provenance-content validation, model version, and vector rules such as a zero vector under cosine. It now gates on decode rejects plus `precheck` before any write. The new test shows no vector, no DynamoDB write, and only the rejects report object written.
4. Docs and help (item 5): updated the metrics-load and vector-load command doc comments, the `ExitCodes.Input` doc comment, and the `--help` text for exit code 4. `LoaderCli.usage` prints that text.

IDEMPOTENCY AND BOUNDS EVIDENCE:
- Metric and ranking items are still put-if-absent with content comparison. The tests show a rerun with `writeCount` unchanged and `loaded` 0.
- The rejects report is put-if-absent. The tests show the refused run and the later within-bound run produce an identical report.
- `storageRuntime.load.maxRecords` and the ranking-depth bounds are still enforced in `prepare`.
- `precheck` reports one OVERSIZE per (index, key) and at most one reject per unit, and every unit it lists is also rejected by `load`. So the pre-write gate never refuses a load that the old order would have accepted.
- The new LoadersSuite tests check that prepare and precheck make no calls: DynamoDB `callCount` 0, object and vector `writeCount` 0. The precheck test also checks that precheck's rejects match the loader's rejects record for record.
- No AWS integration profile was run (not approved, and not needed).

ASSUMPTIONS:
- Writing the rejects report before refusing is acceptable, because neptune-load, name-index-load and vector-load all do it.
- The new `written` and `metricItemsPlanned` fields in the metrics-load summary are additive. I found no consumer of the metrics-load summary details outside the storage module.

RISKS:
- Some rejects can only be found during the write, and they can still fail the bound after items were written. This is the same for all loaders and is now documented on `ExitCodes.Input`:
  - an EXISTING_CONFLICT (an item of this run already stored with other content) in metrics-load, name-index-load and vector-load;
  - name-index-load OVERSIZE candidates (the builder already caps list sizes, and existing tests reach this path only by injecting a failure);
  - for vector-load, duplicate keys inside the load and service rejections.
- Existing behaviour, made more likely by gating before the write: the rejects report is put-if-absent. If a refused run's report differs from a later rerun's report (for example because a write-time conflict appears only in the rerun), the rerun stops with a store failure on the report. In the normal case the two reports are identical, and the tests show this.

MANUAL ACTION REQUIRED: none. Agents do not commit.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none

NEXT GATE: contract tests and bounded load test, code review. code-reviewer should re-review F3 and the vector-load change.
```
