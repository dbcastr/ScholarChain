# Phase 07 agent report 12 (storage-engineer, repair loop 05b: v2 fixtures and RM2 continuation binding), verbatim

STATUS: COMPLETE
OWNER: storage-engineer
WORK ORDER: Phase 7 repair loop 05b. (1) Change the graph policy label in storage test data from `coauthor-graph-v1` to `coauthor-graph-v2`. (2) Fix review-report-02 finding 2: an RM2 continuation must be tied to its researcher. No other changes.

Summary: both items are done. An RM2 continuation token from researcher X is now refused when used for researcher Y. Before the fix, the new test failed on the current code. After the fix, `sbt -batch check` passed in 577 s.

FILES CREATED: none

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/StorageFixtures.scala (line 38: `val Policy = "coauthor-graph-v2"`)
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/resources/scholarchain/storage/storage-config-v1.yaml (line 80: `policyVersion: "coauthor-graph-v2"`)
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/loaders/MetricsLoader.scala:
  - Added `MetricKeys.metricWindowsCursor(researcherId, sk)`, which builds `R#<researcherId>|<sk>`.
  - Added `MetricKeys.metricWindowsCursorPrefix(researcherId, runId, metricVersion)`.
  - `MetricsReader.metricWindows` now does three things:
    - It refuses an invalid researcher ID (`ResearcherId.isValid`; valid IDs never contain `|`, so one researcher's token cannot prefix-match another's).
    - It accepts `after` only if it starts with the requested researcher+run+version cursor prefix and is longer than it. Only then does it take the sort key out and use it as ExclusiveStartKey.
    - It returns `next` as a researcher-bound cursor.
  - The run and metric-version check is kept, because the prefix contains them.
  - The doc comment now says what the code does.
  - Added the `ResearcherId` import.
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/loaders/MetricWindowsSuite.scala:
  - The old test at line 105 is renamed to "RM2: a continuation from another run or metric version is refused, not followed". It gained a metric-version case and a small `refused` helper.
  - New test "RM2: a continuation from another researcher in the same run is refused, not followed":
    - r(1)'s first-page token (which ends at window 2015-2026) is refused for r(0). Before the fix, following it would have silently skipped r(0)'s only 2015-2026 window.
    - The same token still returns r(1)'s second window.
    - A bare sort key is refused for both researchers.
    - A malformed researcher ID `R#x|y` is refused.

Note: git shows these storage paths as untracked (`??`). The storage tree was never committed, so `git diff` cannot show only this loop's changes.

COMMANDS RUN:
- `grep -rn "coauthor-graph-v1" modules/storage --exclude-dir=target`
  - Before: 2 hits (StorageFixtures.scala:38, storage-config-v1.yaml:80).
  - After: no hits (grep exit=1).
- Grep for pinned hex IDs or hashes and for `policyVersion` assertions in storage tests: none depend on the label literal. NeptuneLoadSuite.scala:78 compares against the `Policy` value, not a literal. No ID or hash needed updating, and no second synthetic label was needed.
- `sbt --client "storage/testOnly scholarchain.storage.loaders.MetricWindowsSuite"`, before the fix, on the server the format hook had started. It failed as expected:
  `==> X scholarchain.storage.loaders.MetricWindowsSuite.RM2: a continuation from another researcher in the same run is refused, not followed ... MetricWindowsSuite.scala:129 assertion failed` / `129: assert(refused(reader.metricWindows(r(0), GraphRun, MetricVersion, 1, fromR1.next)))` / `[error] Failed: Total 5, Failed 1, Errors 0, Passed 4`
- The same command after the fix: `[info] Passed: Total 5, Failed 0, Errors 0, Passed 5`
- `sbt --client shutdown`, then confirmed no sbt or java JVM remained.
- A single `sbt -batch check`, run in the background and waited on. No second sbt process ran.

TEST RESULTS: exact final lines of `sbt -batch check` (exit=0):
```
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[info] Passed: Total 119, Failed 0, Errors 0, Passed 119
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[success] Total time: 553 s (0:09:13.0), completed Oct 29, 2026, 5:54:15 PM
Test run scholarchain.contracts.core.RejectRecordUnicodeContractSuite started
scholarchain.contracts.core.RejectRecordUnicodeContractSuite: finished 0.191s
Test run scholarchain.contracts.core.RejectRecordUnicodeContractSuite finished: 0 failed, 0 ignored, 3 total 0.202s
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[success] Total time: 1 s, completed Oct 29, 2026, 5:54:16 PM
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Oct 29, 2026, 5:54:16 PM
```
- All test-group totals in the log: 221, 221, 190 (1 ignored), 130, 135, 119, 101, 3. Every group has 0 failed and 0 errors.
- MetricWindowsSuite ran 5 tests, all passed.
- Time and memory: 577 s wall clock (553 s sbt total), so about 9.6 minutes, not the 24 seen last time. Before the run there was about 3.2 GB free (4.26 GB available) and swap was full (2048/2048 MB). After it, about 3.6 GB free.

VALIDATION RESULTS:
- No `coauthor-graph-v1` remains under modules/storage outside target/.
- No sbt or java process is left running.

IDEMPOTENCY AND BOUNDS EVIDENCE:
- No write paths changed.
- RM2 reads are still capped at 1..100 per page, and the existing limit tests pass.
- Paging stays inside one researcher's partition and one run and metric-version prefix. The token's researcher binding is now checked, alongside run and version.

ASSUMPTIONS:
- RM2 continuation tokens are opaque and nothing outside modules/storage uses them (grep found no callers in rag, services or tests). Changing the token format therefore breaks no consumer.
- Refusing an invalid researcher ID in `metricWindows` is part of this fix: the binding is only sound if researcher IDs never contain `|`.

RISKS:
- Any token issued before this change, which was a bare sort key, is now refused with Invalid. Only in-flight paging would be affected, and nothing is deployed yet.
- The review's note about the DynamoDB fake still applies: it returns no `lastEvaluatedKey` when Limit is hit exactly, while the real service returns one and the caller then reads one extra empty page.

MANUAL ACTION REQUIRED: none from me. The human architect ratifies and commits.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: contract tests and bounded load test, code review
