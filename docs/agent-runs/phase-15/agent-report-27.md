# Phase 15 agent report 27: storage-engineer, repair 05 item 4 (fatal errors in loader write workers)

Archived by the orchestrator on 2026-11-22, verbatim from the agent's final report.

STATUS: COMPLETE. Repair-05 item 4 (review 07a finding 1) is fixed: a fatal error in a loader write worker now fails the load instead of returning a partial success. `sbt check` passed through the existing sbt server, and `.claude/.last-test-run` was updated at 19:08:08. The hadoop `LocalRawZoneSuite` failure from my previous report no longer occurs (125/125 passed).
OWNER: storage-engineer
WORK ORDER: docs/agent-runs/phase-15/repair-05.md item 4 (docs/agent-runs/phase-15/review-report-07a.md finding 1), within work order 09.

**The fix** (`BoundedParallel.scala`):
- The worker now catches every Throwable (`case e: Throwable`) instead of `NonFatal`. It records the first one, sets `stopped`, and `run` rethrows it on the calling thread after all workers are joined. This matches the sequential path, where the error simply propagates. So `MetricsLoader.write` and `ResearcherNameIndexLoader.write` can never return a Right with partial counts.
- The unused `NonFatal` import is removed.
- The scaladoc now says what happens: any Throwable, fatal errors included, stops the run, no further element starts, and the first one is rethrown after all workers finish.

**The tests** (three new, in `LoaderScaleSuite`):
- `BoundedParallel: a fatal Error in a worker reaches the caller; nothing starts after it`: a task throws `StackOverflowError` with concurrency 4.
- `metrics-load: a fatal Error in a concurrent put fails the load, never a partial success`: a fake store throws `LinkageError` from one researcher's put, sequential and with concurrency 8.
- `name-index-load: a fatal Error in a concurrent put fails the load, never a partial success`: same, with `InternalError` from a candidate's put.
- munit's `intercept` does not catch fatal errors, so the tests use a small `thrown[T]` helper that catches Throwable and fails if the call returned normally (that is, a Right).
- Mutation check: with the old `NonFatal` catch put back, all three failed (Failed: Total 20, Failed 3). With the fix restored, all 20 pass.

FILES CREATED: none in this repair.

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/common/BoundedParallel.scala
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/loaders/LoaderScaleSuite.scala

The earlier work order 09 changes, already reported, are still in the working tree uncommitted. They are listed in my previous report and include BoundedParallel.scala and LoaderScaleSuite.scala (both new files), StorageComponents, LoaderCommands, DynamoStore, MetricsLoader, ResearcherNameIndexLoader, NeptuneLoadPlanner, OpenCypherCsv, StorageFixtures, LoaderCliSuite and scale/LoaderScaleProbe.scala.

COMMANDS RUN: all through `sbt --client` against the existing detached server (pid 6822); I started no second sbt process.
- `sbt --client "storage/scalafmtCheckAll; storage/testOnly scholarchain.storage.loaders.LoaderScaleSuite"`: 2 failed, 1 skipped, because `intercept` let the fatal errors escape. I then added the `thrown` helper.
- `sbt --client "storage/scalafmtAll; storage/scalafmtCheckAll; storage/testOnly scholarchain.storage.loaders.LoaderScaleSuite"`: Passed: Total 20, Failed 0.
- Mutation run with the old catch: Failed: Total 20, Failed 3. Fix restored and confirmed with grep.
- `sbt --client check`

TEST RESULTS: `LoaderScaleSuite` Passed: Total 20, Failed 0. Storage module inside `sbt check`: Passed: Total 492, Failed 0, Errors 0, Passed 492, Ignored 2.

VALIDATION RESULTS (`sbt --client check`, exact summary lines; exit 0):
```
[info] Passed: Total 381, Failed 0, Errors 0, Passed 381
[info] Passed: Total 381, Failed 0, Errors 0, Passed 381
[info] Passed: Total 152, Failed 0, Errors 0, Passed 152
[info] Passed: Total 492, Failed 0, Errors 0, Passed 492, Ignored 2
[info] Passed: Total 215, Failed 0, Errors 0, Passed 215
[info] Passed: Total 405, Failed 0, Errors 0, Passed 405, Ignored 3
[info] Passed: Total 125, Failed 0, Errors 0, Passed 125
[info] Passed: Total 286, Failed 0, Errors 0, Passed 286
[info] Passed: Total 15, Failed 0, Errors 0, Passed 15
[info] Passed: Total 137, Failed 0, Errors 0, Passed 137
[info] Passed: Total 5, Failed 0, Errors 0, Passed 5
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] elapsed time: 646 s (0:10:46.0)
```

IDEMPOTENCY AND BOUNDS EVIDENCE:
- Unchanged from the previous report. The concurrency bound, sequential parity, replay, conflict and throttling tests all still pass in the 20-test suite.
- New: after a fatal error no further element starts; the test bounds the started count below 17.
- New: a fatal error now fails the load whether it runs sequentially or concurrently.

ASSUMPTIONS:
- Rethrowing the fatal error on the caller thread is the intended behaviour, matching the sequential path. In production, `-XX:+ExitOnOutOfMemoryError` still ends the JVM on an out-of-memory error.

RISKS:
- Writes already in flight when a fatal error happens (at most 7 others) may still complete. They are idempotent, and the load is reported as failed, so a rerun completes it.

MANUAL ACTION REQUIRED: none for this repair. The infra-engineer and rag-engineer items from the previous work order 09 report still stand:
- maxRecords 1,000,000;
- an optional 8192 MB storage-loader task for the 10K Neptune run;
- rag's 50K export-open total against maxRecords.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none

NEXT GATE: code review of the repair, then contract tests and bounded load test.
