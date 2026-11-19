# Phase 14 review report 04: code-reviewer (storage repair 01 re-review)

Archived verbatim by the orchestrator on 2026-11-15.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 14 re-review of storage-engineer repair 01 (docs/agent-runs/phase-14/repair-01.md, author report agent-report-04.md, against review-report-02.md findings 1-3). Read-only. Scope: the modules/storage changes against HEAD b8e614c. infra/**, scripts/** and docs/agent-runs/** are out of scope.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN (all read-only):
- `git diff` and `git diff -w` of modules/storage/src/main/scala/scholarchain/storage/rows/SparkLoadExport.scala
- `git diff` of LoaderCli.scala
- Read of RunManifestRecorder.scala, RecordRunManifestCommand.scala, RecordRunManifestSuite.scala, SparkLoadExport.scala, ObjectStore.scala (InMemoryObjectStore and ObjectStore.retrying), S3ObjectStore.scala, AwsErrors.scala, AwsDynamoStore.scala
- grep: every `checkAnchor` caller across modules/ and tests/; StorageComponents wiring of `objects`; LoadExportFixture.writeS3; tests that use ManifestHashMismatch or analyticsManifest; the U+FFFD literal in the suite (`grep -P "a\x{FFFD}b"`, which matched line 435)
- Read of the author's scratchpad mutate.py, `diff` of RunManifestRecorder.fixed.scala against the working file (identical), and grep of mutant.log
TEST RESULTS: not run (the reviewer is read-only and was told not to run sbt). Cited from agent-report-04.md: `sbt check` exit 0, and RecordRunManifestSuite 27/27. The mutant-run log in the scratchpad (mutant.log:109) shows "Failed: Total 27, Failed 7, Passed 20", and the 7 tests it names are the ones the report names.

VALIDATION RESULTS:

Finding 1 (anchor GET relabelled as TRANSIENT): FIXED.
- The `ReadFailed -> Transient` relabel is gone. RunManifestRecorder.scala:229-245 reads `graph-analytics-manifest.json` once through `source.read`. Each result is handled as follows:
  - `LimitExceeded` is Refused `LOAD_EXPORT_OVER_LIMIT`. `CliFailure.input` gives exit 4.
  - Any other error is `RecordFailure.Store(where, e)` and keeps its original StorageError. The command maps it to `CliFailure.store` with `e.code`, so ACCESS_DENIED gives exit 5 with ACCESS_DENIED, and TRANSIENT gives exit 5 with TRANSIENT.
  - `None` is Refused `LOAD_EXPORT_MISSING_ANALYTICS_MANIFEST` (exit 4).
  - Bytes go to `checkAnchorBytes`.
- The anchor is read once. The recorder no longer calls `SparkLoadExport.checkAnchor` (checked with grep), and test 1 asserts the exact GET sequence.
- The real S3 adapter (S3ObjectStore.scala:132-134) returns LimitExceeded from the content length before reading. So the exit-4 mapping matches production, not only the in-memory fake.

Finding 2 (NOT_CANONICAL compared text): FIXED.
- RunManifestRecorder.scala:171-175 refuses unless `java.util.Arrays.equals(canonical.getBytes(UTF_8), bytes)`.
- `contentHash = ContentHash.ofText(canonical)` (:266) is therefore always the sha256 of the S3 object.
- The test literal is a real U+FFFD (EF BF BD). The test asserts its own preconditions: the bad bytes decode to the same text and hash differently. Against the old text comparison it would have produced exit 0, so the reported before-fix result "Obtained 0, expected 4" is consistent.

Finding 3 (doc comment): FIXED and accurate (RecordRunManifestCommand.scala:21-23).
- AwsErrors messages carry only the operation, the error code, the HTTP status and the request ID (AwsErrors.scala:66-71).
- The DynamoDB operation label uses `table.name`, the logical table name. The physical name is resolved separately (AwsDynamoStore.scala:77, 85).
- So the graph bucket, inside the URIs, is the only configuration value that reaches logs, details or errors.

SparkLoadExport extraction: behaviour-preserving.
- `git diff -w` shows only three changes: the new `checkAnchorBytes` signature and scaladoc, the one-line delegation `case Right(Some(bytes)) => checkAnchorBytes(m, manifestBytes, bytes)`, and `bytes` renamed to `anchorBytes`.
- Nothing else changed in `checkAnchor` (:426-439): the read still uses `MaxManifestBytes`, a read error is still `LOAD_EXPORT_READ_FAILED`, and a missing anchor is still `LOAD_EXPORT_MISSING_ANALYTICS_MANIFEST`.
- Every content check, problem code, detail string and check order is identical (:447-491).
- `SparkLoadExport.open` (:410-420) is untouched. Its read count is the same (one manifest GET, one anchor GET).
- The only callers are `open` (:416) and the delegation inside `checkAnchor` itself. Nothing in tests/ or in other modules calls it.

Test strength and realism:
- FailingGets is wrapped below `ObjectStore.retrying`, the same layer as the real S3ObjectStore:
  - `Rt.openPorts` returns `failing` as the port, and StorageComponents.scala:89 wraps it with the retrier.
  - So TRANSIENT is retried and AccessDenied and LimitExceeded fail fast, as the AwsErrors scaladoc says happens in production.
  - Test 6's `.distinct` is the correct consequence of that retry, and it still proves that the anchor is never read.
- `putForeignForTest` overwrites the object (ObjectStore.scala:178-180), so the oversize-anchor and oversize-marker overrides really take effect.
- The before-fix failures (tests 2 and 4, the UTF-8 test, and test 6's own assertion bug) match what the old code would do.
- mutate.py applies M1-M5 together in one run, not one at a time. Analytically each failing test is hit by exactly one mutation, and mutant.log lists exactly the 7 tests the report names. So the attribution in the report holds.
- The recorder file is byte-identical to the author's saved fixed copy, so it was restored.

No regression since the last review:
- `validate` changes only in the byte comparison.
- `read`, `record` (put-if-absent, consistent read-back, CONFLICT handling), the marker branch of `checkCommitted`, the path validation in the command, and the three 4 MiB-bounded GETs are as I reviewed them before.
- The LoaderCli diff is still only the command registration and the scaladoc.

VERDICT: APPROVE

FINDINGS: severity | file:line | failure input | expected impact | owning agent

1. minor | modules/storage/src/main/scala/scholarchain/storage/loaders/RunManifestRecorder.scala:241-243 (test gap in modules/storage/src/test/scala/scholarchain/storage/cli/RecordRunManifestSuite.scala)
- Failure input: replace the `Right(Some(anchorBytes))` branch with `Right(())`, which drops the call to `SparkLoadExport.checkAnchorBytes`. Then use a run directory whose anchor exists but is wrong: a stale `loadExport.manifestSha256` (marker rewritten after the anchor), an anchor that names another run, or a wrong `schemaVersion`.
- What happens: all 27 tests still pass, and such a run would be recorded as committed.
  - No RecordRunManifestSuite test writes an anchor that is present but invalid. Every case uses `LoadExportFixture.analyticsManifest(runId, marker)` (line 187), or removes the anchor.
  - The "foreign" case is stopped earlier, by the marker's RunMismatch check at :213.
  - The content checks are tested only through `SparkLoadExport.open` (LoadExportSuite.scala:294, 303).
  - M5 replaced this line but did not remove the check.
- Why it is new: before this repair, the recorder called `SparkLoadExport.checkAnchor`, so its content checks could not be removed without also removing the read. Now they are a separate branch that can be removed on its own.
- Impact: today's code is correct. The risk is a future regression that no test catches, which would weaken the commit check and break the anchor-hash guarantee.
- Suggested fix: add one recorder test with a mismatched `manifestSha256`, asserting exit 4, problemCodes == [LOAD_EXPORT_MANIFEST_HASH_MISMATCH] and an empty RunLedger. Optionally add a second test where the anchor names another run (LOAD_EXPORT_RUN_MISMATCH).
- Owner: storage-engineer.

ASSUMPTIONS:
- The cited `sbt check` output is accurate. I did not run it.
- The real S3 adapter sits below `ObjectStore.retrying` in production, as it does in the tests (StorageComponents.scala:89).

RISKS:
- GetObject with no Content-Length (length -1) maps to LimitExceeded (S3ObjectStore.scala:132), which the recorder now turns into exit 4 for the anchor too. This existing adapter behaviour already applied to run-manifest.json and the marker. It is unrealistic for S3 GetObject, so it is not a finding.
- The review-report-02 IAM risk carries over: re-check the loader's GetObject and ListBucket grants on the graph run prefix when infra-engineer's work order 03 is reviewed. A missing grant now correctly surfaces as ACCESS_DENIED (exit 5).

MANUAL ACTION REQUIRED: none. The orchestrator may route the single minor finding to storage-engineer, at its discretion, before ratification.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: orchestrator decides whether to route minor finding 1. No critical or major findings remain for the storage scope of this repair. Human ratification follows, after the separate review of infra-engineer's concurrent work.
```
