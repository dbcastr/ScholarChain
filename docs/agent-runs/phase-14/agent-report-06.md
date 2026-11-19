# Phase 14 agent report 06: storage-engineer (repair 03)

Archived verbatim by the orchestrator on 2026-11-15.

```text
STATUS: COMPLETE
OWNER: storage-engineer
WORK ORDER: Phase 14 repair 03 (docs/agent-runs/phase-14/repair-03.md). Closes the test gap in review-report-04.md finding 1: before this change, no recorder test wrote a graph-analytics-manifest.json anchor that exists but is invalid. Only tests changed; no production code changed.

FILES CREATED: none

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/cli/RecordRunManifestSuite.scala
  - New section "an anchor that exists but is invalid", placed after the missing-anchor test.
  - Helper `markerBytes`: the valid marker that `commitFiles(m.runId)` writes.
  - Helper `editedAnchor`: the valid anchor JSON with one field edited.
  - Helper `runWithAnchor`: lays out a committed run of `m` and replaces only the anchor. It first asserts that `SparkLoadExport.parseManifest(marker)` succeeds and names `m.runId`, so the marker checks pass and only the anchor check can refuse.
  - Helper `assertAnchorRefused`: asserts exit 4 (through the existing `assertRefused`), problemCodes equal to exactly `Vector(code)`, written=false, an empty RunLedger, zero DynamoDB writes, the GET sequence [run-manifest.json, marker, anchor], and that the summary error contains the detail text produced by `checkAnchorBytes`. The detail check tells the anchor's RUN_MISMATCH apart from the marker's.
  - Five new tests:
    1. Stale hash: the anchor records the sha256 of an earlier marker of the same run (the marker bytes plus "\n"). Expects LOAD_EXPORT_MANIFEST_HASH_MISMATCH and the detail "records <stale hash>".
    2. The anchor's manifestSha256 is a well-formed hash of other content. Expects LOAD_EXPORT_MANIFEST_HASH_MISMATCH.
    3. The anchor names another run (erRun) but holds the correct hash of this run's marker. Expects LOAD_EXPORT_RUN_MISMATCH and the detail "graph-analytics-manifest.json names run <erRun>, load-exports/_manifest.json names <m.runId>".
    4. The anchor's schemaVersion is "graph-analytics-manifest-v0". Expects LOAD_EXPORT_UNSUPPORTED_SCHEMA and the detail "schemaVersion must be graph-analytics-manifest-v1".
    5. The anchor is not JSON. Expects LOAD_EXPORT_MALFORMED_MANIFEST and the detail "not JSON".
- RunManifestRecorder.scala was edited temporarily for the mutant run and then restored byte for byte (see below). Its sha256 is 414afba60d3c3f77c8c2ef4795593a7a29f42638294e54f8391ae5425ce39f82 before and after.

COMMANDS RUN:
1. `sbt -batch "storage/testOnly scholarchain.storage.cli.RecordRunManifestSuite"`: "Passed: Total 32, Failed 0, Errors 0, Passed 32". The suite went from 27 to 32 tests.
2. Mutant setup:
   - Backed up the recorder with `cp -p` to /tmp/claude-1000/-home-daniel-Projects-ScholarChain/1f13dded-dc61-4dcd-bee9-41390920e474/scratchpad/repair03/RunManifestRecorder.orig.scala. sha256sum showed the same value for both files.
   - Edited the branch. The diff against the backup:
     241,243c241
     <       case Right(Some(anchorBytes)) =>
     <         SparkLoadExport.checkAnchorBytes(m, markerBytes, anchorBytes).left
     <           .map(ps => RecordFailure.Refused(ps.map(x => p(x.code, x.detail))))
     ---
     >       case Right(Some(_)) => Right(()) // MUTANT: skips SparkLoadExport.checkAnchorBytes
3. The same testOnly against the mutant gave sbt exit 1 and "[error] Failed: Total 32, Failed 5, Errors 0, Passed 27".
   - The 5 failures are exactly the 5 new tests.
   - Each fails at the exit-code assertion, RecordRunManifestSuite.scala:237. The log shows run_manifest_read and then run_manifest_recorded with outcome CREATED, so under the mutant each invalid-anchor run is recorded as committed.
   - The 27 existing tests still pass, which confirms the gap the reviewer described.
   - Full log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/1f13dded-dc61-4dcd-bee9-41390920e474/scratchpad/repair03/mutant.log
4. Restore: `cp -p` from the backup, then `cmp` printed nothing and exited 0 ("cmp: identical"). sha256 is 414afba6...ce39f82, the same as before the mutation. A second `cmp` after `sbt check` also reported the files identical.
5. `sbt -batch check` from the repository root: exit 0.
   - Full log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/1f13dded-dc61-4dcd-bee9-41390920e474/scratchpad/repair03/check.log
   - Filtered summary, as observed:
     sbt check exit 0
     [success] Total time: 0 s ... (format/compile steps, all [success])
     [warn] multiple main classes detected: run 'show discoveredMainClasses' to see the list
     Test run scholarchain.storage.cli.RecordRunManifestSuite finished: 0 failed, 0 ignored, 32 total 2.278s
     [info] Passed: Total 381, Failed 0, Errors 0, Passed 381
     [info] Passed: Total 381, Failed 0, Errors 0, Passed 381
     [info] Passed: Total 140, Failed 0, Errors 0, Passed 140
     [info] Passed: Total 457, Failed 0, Errors 0, Passed 457, Ignored 2
     [info] Passed: Total 292, Failed 0, Errors 0, Passed 292, Ignored 3
     [info] Passed: Total 196, Failed 0, Errors 0, Passed 196
     [info] Passed: Total 116, Failed 0, Errors 0, Passed 116
     [info] Passed: Total 15, Failed 0, Errors 0, Passed 15
     [info] Passed: Total 286, Failed 0, Errors 0, Passed 286
     [info] Passed: Total 137, Failed 0, Errors 0, Passed 137
     [success] Total time: 673 s (0:11:13.0), completed Nov 15, 2026, 1:21:20 AM
     [info] Passed: Total 5, Failed 0, Errors 0, Passed 5
     [info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
     [success] Total time: 0 s, completed Nov 15, 2026, 1:21:21 AM
   - .claude/.last-test-run has mtime 2026-11-15 01:21:21, later than the suite's last edit at 01:08:33.

TEST RESULTS:
- RecordRunManifestSuite: 32/32 pass on the real code. Against the mutant, 5 fail (the 5 new tests) and 27 pass.
- `sbt check`: exit 0, with no failures in any module.

VALIDATION RESULTS:
- `git status --short modules/storage` shows the same entries as at session start. This repair changed only the content of the already-untracked RecordRunManifestSuite.scala.
- Nothing outside modules/storage was touched. infra/** and scripts/** were not read or edited.

IDEMPOTENCY AND BOUNDS EVIDENCE:
- Each invalid-anchor case asserts zero DynamoDB writes (`rt.dynamo.writeCount == 0`) and an empty RunLedger, so the refusal happens before any write.
- Each case asserts exactly three bounded GETs (manifest, marker, anchor), so the anchor is read once and nothing else is read.
- The existing idempotent-replay and CONFLICT tests are unchanged and pass.

ASSUMPTIONS:
- `LoadExportFixture.writeS3` overwrites an existing object. The existing oversize-anchor test already depends on this (ObjectStore putForeignForTest), and here the passing tests on the real code together with the failing tests on the mutant confirm the replaced anchor takes effect.
- The order of checks in `checkAnchorBytes` (schema, then hash well-formedness, then loadExport naming, then runId, then hash equality) decides which single code each fixture produces. The fixtures are built so that exactly one check fails.

RISKS:
- The tests pin the detail strings that `checkAnchorBytes` produces. If that wording changes, these tests must be updated, which is intended: the detail check is what tells the anchor's RUN_MISMATCH apart from the marker's.

MANUAL ACTION REQUIRED: none
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: contract tests and bounded load test, code review (code-reviewer re-check of review-report-04 finding 1)
```
