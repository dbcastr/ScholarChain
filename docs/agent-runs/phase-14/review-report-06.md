# Phase 14 review report 06: code-reviewer (storage repair 03 re-review)

Archived verbatim by the orchestrator on 2026-11-15.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Re-review of storage-engineer's Phase 14 repair 03 (docs/agent-runs/phase-14/repair-03.md), which closes finding 1 of review-report-04.md (a test gap: no recorder test used an anchor that exists but is invalid). Author's report: docs/agent-runs/phase-14/agent-report-06.md. Scope: the test suite, plus confirming that no storage main file changed.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN (all read-only):
- sha256sum on RunManifestRecorder.scala
- cmp of the recorder against the author's backup in the scratchpad
- find -newer and find -cnewer under modules/storage/src, compared with the time of review-report-04.md
- ls --time-style=full-iso on the storage main files, the suite, .claude/.last-test-run and the scratchpad artifacts
- git status --short modules/storage
- grep on SparkLoadExport.scala, LoadExportFixture.scala, LoaderCli.scala, Hashing.scala, LoadExportSuite.scala, mutant.log and check.log
- Read of RecordRunManifestSuite.scala (all 704 lines), RunManifestRecorder.scala:195-254, RecordRunManifestCommand.scala and LoadExportSuite.scala:285-324
TEST RESULTS: not run (the reviewer is read-only). The author reports `sbt check` exit 0. check.log shows RecordRunManifestSuite with "0 failed, 0 ignored, 32 total". .claude/.last-test-run has mtime 01:21:21, later than the suite's mtime of 01:08:33.

VALIDATION RESULTS:

The recorder is unchanged since review-report-04:
- sha256sum gives 414afba60d3c3f77c8c2ef4795593a7a29f42638294e54f8391ae5425ce39f82, which matches the author's value.
- `cmp` against the scratchpad backup RunManifestRecorder.orig.scala prints nothing, so the files are identical.
- The backup was taken with `cp -p`. It keeps mtime 2026-11-15 00:31:39, which is before review-report-04.md was written (00:48:40). So the restored content is the version I reviewed.
- Lines 241-243 still hold the `Right(Some(anchorBytes)) => SparkLoadExport.checkAnchorBytes(...)` branch.
- The recorder's ctime is newer, which the mutation and restore explain.

No other storage main file changed:
- No file under modules/storage/src has an mtime after review-report-04.md except RecordRunManifestSuite.scala.
- No file has a ctime after it except the suite and the recorder.
- `git status --short modules/storage` lists the same five entries as at session start.

Finding 1 is CLOSED. Five new tests are at RecordRunManifestSuite.scala:623-661.

Fixtures and check order. checkAnchorBytes (SparkLoadExport.scala:447-491) checks in this order: JSON parse, schemaVersion, hash well-formedness, loadExport naming, runId, hash equality. Each test fails exactly one check:
1. :623 writes `analyticsManifest(m.runId, marker+"\n")`. Every field is valid, the hash is well-formed (ContentHash.ofBytes), and the runId matches. Only hash equality fails, giving LOAD_EXPORT_MANIFEST_HASH_MISMATCH. The detail "records <stale>" appears only in the :486-487 message.
2. :633 sets only `loadExport.manifestSha256` to a well-formed hash of other text. Only hash equality fails.
3. :639 writes `analyticsManifest(erRun, markerBytes)`. The hash is correct and the naming is valid, so only the runId check (:477) fails. The asserted detail "graph-analytics-manifest.json names run <erRun>, load-exports/_manifest.json names <m.runId>" matches :480-481 exactly. It differs from the marker's RUN_MISMATCH text at RunManifestRecorder.scala:216, so the test cannot pass on the marker's check.
4. :649 changes only schemaVersion to v0. The first content check (:466) fails with UNSUPPORTED_SCHEMA, and the detail matches :469.
5. :658 writes "{not json". The parse fails, giving MALFORMED_MANIFEST with the detail "graph-analytics-manifest.json: not JSON" (:453, :458).

The marker stays valid:
- `runWithAnchor` (:597-606) writes the normal committed run, whose marker is `commitFiles(m.runId)`, and then overwrites only the anchor.
- `putForeignForTest` overwrites the object (ObjectStore.scala:178).
- The precondition at :599-601 asserts that the marker parses and names m.runId. `markerBytes` is the same deterministic `ujson.write` output that writeRun stores.

The assertions are not vacuous (:612-621):
- exit 4, through assertRefused :237
- problemCodes equal to exactly Vector(code); the command emits the distinct codes, sorted
- written=false
- an empty RunLedger
- `dynamo.writeCount == 0`, which is meaningful because a fresh Rt starts at 0
- the exact GET sequence [run-manifest.json, marker, anchor]
- `summary("error")` containing the detail. The CliFailure.input message holds "code detail" (RecordRunManifestCommand.scala:51), and LoaderCli.scala:162 emits it.
The helpers do not mask failures: each helper either asserts directly or returns the Rt, and nothing catches an exception.

The mutant evidence is consistent:
- mutant.log shows "compiling 1 Scala source", which fits a single-file change to the recorder.
- It shows exactly the 5 new tests failing, all at :237 with obtained 0 and expected 4, and "Failed: Total 32, Failed 5, Errors 0, Passed 27".
- The stack frames :614, :630 and :636 match the current file, so the suite did not change after the mutant run (suite mtime 01:08:33, mutant run finished 01:09:24).
- The log shows `run_manifest_recorded` with outcome CREATED. So under the mutant, an invalid-anchor run would have been recorded, and each test catches the branch being skipped.

VERDICT: APPROVE
FINDINGS: none

ASSUMPTIONS:
- The author's `sbt check` exit 0 and the logs in the scratchpad are accurate. I read them but did not reproduce them.
- The mutation itself is known only from the diff in the author's report. The mutant log is consistent with that diff.

RISKS:
- Pre-existing and outside finding 1, so not a finding: no test I could find exercises the `loadExport must name load-exports/_manifest.json with schema ...` branch of checkAnchorBytes (SparkLoadExport.scala:473-476). A grep of modules/storage/src/test and tests/ found no edit of `loadExport.manifest` or `loadExport.schemaVersion`. If that one check were deleted, no test would notice. The orchestrator may route it to storage-engineer as an optional hardening item.
- The new tests pin the detail strings of checkAnchorBytes. The author says this is intended, because the detail is what distinguishes the anchor's RUN_MISMATCH from the marker's.

MANUAL ACTION REQUIRED: none
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: No critical, major or minor findings remain in the storage scope of repair 03. Human ratification follows, after the separate review of infra-engineer's concurrent work (infra/**, scripts/**), which was out of scope here.
```
