# Phase 14 agent report 04: storage-engineer (repair 01)

Archived verbatim by the orchestrator on 2026-11-15.

```text
STATUS: COMPLETE
OWNER: storage-engineer
WORK ORDER: Phase 14 repair 01 (docs/agent-runs/phase-14/repair-01.md). Fix findings 1-3 of review-report-02.md in the record-run-manifest change.

FILES CREATED: none. The three record-run-manifest files are still untracked from work order 02 and were edited here.
FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/loaders/RunManifestRecorder.scala (untracked, from WO 02)
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/rows/SparkLoadExport.scala (tracked; a pure extraction, details below)
- /home/daniel/Projects/ScholarChain/modules/storage/src/main/scala/scholarchain/storage/cli/RecordRunManifestCommand.scala (untracked; doc comment only)
- /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/cli/RecordRunManifestSuite.scala (untracked; 8 new tests and a test-only `FailingGets` wrapper)
Nothing outside modules/storage was touched. infra/**, scripts/** and LoaderCli.scala were not edited by me.

FINDING-BY-FINDING REPAIR EVIDENCE

Finding 1: the anchor GET failure was relabelled as TRANSIENT.
- Fix in SparkLoadExport.scala: I split `checkAnchor`'s content checks out into a new public, pure function `checkAnchorBytes(m, manifestBytes, anchorBytes)`. `checkAnchor` now reads the anchor and delegates to it, so its behaviour for `SparkLoadExport.open` is unchanged. `git diff -w` shows only the new signature, the delegation, and `bytes` renamed to `anchorBytes`. Every check is the same: schema, loadExport reference, run ID, and manifestSha256.
- Fix in RunManifestRecorder.scala: removed the `ReadFailed -> StorageError.Transient` relabel. A new private `checkAnchor` reads `graph-analytics-manifest.json` directly through `source.read` (capped at 4 MiB) and handles each result:
  - `LimitExceeded` becomes Refused `LOAD_EXPORT_OVER_LIMIT` (exit 4).
  - Any other error becomes `RecordFailure.Store(<anchor uri>, <the original StorageError>)`, so a 403 stays ACCESS_DENIED and a transient error stays TRANSIENT (exit 5).
  - None becomes Refused `LOAD_EXPORT_MISSING_ANALYTICS_MANIFEST` (exit 4).
  - Some(bytes) goes to `checkAnchorBytes`; its problems are refused (exit 4).
  The anchor is still read exactly once.
- New tests. Each asserts the exit code, the exact problemCodes, `written=false`, an empty RunLedger, and which GETs happened. `FailingGets` makes the GET of one named key fail:
  1. "a committed run is read with exactly three GETs: manifest, commit marker, anchor"
  2. "a 403 on the anchor GET keeps ACCESS_DENIED (exit 5) and writes nothing"
  3. "a transient failure on the anchor GET stays TRANSIENT (exit 5) and writes nothing"
  4. "an anchor over 4 MiB is a contract refusal (LOAD_EXPORT_OVER_LIMIT, exit 4)"
  5. "a missing anchor is refused (LOAD_EXPORT_MISSING_ANALYTICS_MANIFEST, exit 4)"
  6. "a 403 or transient failure on the commit-marker GET keeps its code (exit 5)"
  7. "a commit marker over 4 MiB is a contract refusal (LOAD_EXPORT_OVER_LIMIT, exit 4)"
- Failing before the fix (all new tests run against the unfixed recorder, result 4 failed / 27):
  - Test 2: exit 5 but `Vector(TRANSIENT) lacks ACCESS_DENIED`; the error text was "graph-analytics-manifest.json: ACCESS_DENIED: s3:GetObject denied: TRANSIENT: ...".
  - Test 4: "Obtained 5, expected 4"; the error was "LIMIT_EXCEEDED ... 4194305 bytes > 4194304: TRANSIENT".
  - The fourth failure was test 6, but it was a bug in my test, not in the code: a TRANSIENT GET is retried within the configured attempts, so the marker key appears three times. I changed that assertion to `.distinct`.
- Tests 1, 3, 5, 6 and 7 cover behaviour that was already correct before the fix, so they could not fail against the unfixed code. To show they catch regressions, I applied 5 temporary mutations to the fixed recorder with /tmp/claude-1000/-home-daniel-Projects-ScholarChain/1f13dded-dc61-4dcd-bee9-41390920e474/scratchpad/mutate.py, ran the suite, then restored the file (`cmp` against the backup printed RESTORED). The result was 7 failed / 27:
  - M1: marker oversize turned into Store(Transient). Test 7 failed (obtained 5, expected 4).
  - M2: marker GET error turned into Transient. Test 6 failed (`Vector(TRANSIENT) lacks ACCESS_DENIED`).
  - M3: missing anchor turned into Store(Transient). Test 5 and the existing unanchored test failed (obtained 5).
  - M4: anchor GET error turned into Refused READ_FAILED. Tests 2 and 3 failed (obtained 4, `LOAD_EXPORT_READ_FAILED`).
  - M5: the anchor read twice via `SparkLoadExport.checkAnchor`. Test 1 failed (4 GETs, expected 3).
- After the fix: 27/27 pass.

Finding 2: NOT_CANONICAL compared decoded text, not bytes.
- Fix: `validate` now refuses NOT_CANONICAL when `!java.util.Arrays.equals(canonical.getBytes(UTF_8), bytes)`, comparing by content. Because accepted bytes always equal the canonical bytes, the stored and logged `ContentHash.ofText(canonical)` is always the sha256 of the S3 object. I updated the scaladoc to say this.
- New test: "an invalid UTF-8 byte in a parameters value is refused (NOT_CANONICAL, exit 4)".
  - It builds a valid manifest whose parameter value is "a�b", then replaces the canonical EF BF BD bytes with a lone 0xFF.
  - Preconditions it asserts: the bad bytes decode to the canonical text, and they hash differently from the canonical bytes.
  - It asserts exit 4, problemCodes == [RUN_MANIFEST_NOT_CANONICAL], nothing written, and the bad hash named in the error.
  - It also asserts that the canonical bytes of the same manifest are accepted and that the reported contentHash equals `ContentHash.ofBytes` of the S3 bytes.
- Failing before the fix: "Obtained 0, expected 4". The unfixed code accepted the bytes and wrote the item (CREATED), with a contentHash that is not the S3 object's. This confirms the reviewer's finding.
- After the fix: it passes.

Finding 3: the doc comment overstated what is not logged.
- RecordRunManifestCommand.scala now reads: "nothing else of the manifest is logged. No secret is logged, and no configuration value other than the graph bucket name inside the run directory URI and the manifest URI (also in the summary details and in error messages)."
- This is documentation only; there is no behaviour change, so no test.

COMMANDS RUN:
- `sbt -batch "storage/testOnly scholarchain.storage.cli.RecordRunManifestSuite"` before the fix: Failed 4, Passed 23, Total 27 (expected; shown above).
- `sbt -batch "storage/testOnly scholarchain.storage.cli.RecordRunManifestSuite scholarchain.storage.rows.*"` after the fix: Passed: Total 51, Failed 0 (RecordRunManifestSuite 27, LoadExportSuite 14, SparkExportRowsSuite 10).
- `python3 -I .../scratchpad/mutate.py <recorder>` plus the suite run, then restore: Failed 7, Passed 20 (expected); the file was restored byte-identical.
- `sbt -batch check`, first run: FAILED at scalafmtCheck because my reworded doc comment in RecordRunManifestCommand.scala was not formatted.
- `sbt -batch "storage/scalafmtOnly src/main/scala/scholarchain/storage/cli/RecordRunManifestCommand.scala"`: re-wrapped one line, whitespace only.
- `sbt -batch check`, second run: exit 0.

TEST RESULTS: `sbt check` passed, exit 0. Exact tail of the output:
Test run scholarchain.storage.cli.RecordRunManifestSuite finished: 0 failed, 0 ignored, 27 total 2.247s
[info] Passed: Total 381, Failed 0, Errors 0, Passed 381
[info] Passed: Total 381, Failed 0, Errors 0, Passed 381
[info] Passed: Total 140, Failed 0, Errors 0, Passed 140
[info] Passed: Total 452, Failed 0, Errors 0, Passed 452, Ignored 2
[info] Passed: Total 292, Failed 0, Errors 0, Passed 292, Ignored 3
[info] Passed: Total 196, Failed 0, Errors 0, Passed 196
[info] Passed: Total 116, Failed 0, Errors 0, Passed 116
[info] Passed: Total 15, Failed 0, Errors 0, Passed 15
[info] Passed: Total 286, Failed 0, Errors 0, Passed 286
[info] Passed: Total 137, Failed 0, Errors 0, Passed 137
[success] Total time: 584 s (0:09:44.0), completed Nov 15, 2026, 12:42:43 AM
[info] Passed: Total 5, Failed 0, Errors 0, Passed 5
[success] Total time: 1 s, completed Nov 15, 2026, 12:42:43 AM
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Nov 15, 2026, 12:42:44 AM
A grep of the full log for `[error]`, `Failed: Total` and a non-zero "N failed" found nothing. `.claude/.last-test-run` is timestamped 2026-11-15 00:42:43.

VALIDATION RESULTS: scalafmtCheck, compile, all module tests and the tests/ contract suites passed inside `sbt check`. No AWS profile was run; the work order did not approve one.

IDEMPOTENCY AND BOUNDS EVIDENCE:
- Still at most three S3 GETs for one run, each capped at 4 MiB with the size checked before the read.
- Test 1 asserts the exact GET sequence [run-manifest.json, load-exports/_manifest.json, graph-analytics-manifest.json]. Mutation M5 shows a second anchor read would be caught.
- TRANSIENT GETs are retried only within the configured retry attempts (3 observed in the test runtime).
- Every refusal and store failure leaves the RunLedger empty, which each new test asserts.
- The put-if-absent write and the read-back are unchanged.

ASSUMPTIONS:
- An oversize anchor gets the same problem code as an oversize marker, `LOAD_EXPORT_OVER_LIMIT` (`ExportProblem.OverLimit`).
- The store-failure description for the anchor is its full `s3://` URI, matching how the marker is reported.

RISKS:
- `SparkLoadExport.scala` is committed code shared with the Neptune load-export path (`open`). The change is a pure extraction, and LoadExportSuite (14) and the full `sbt check` pass, but the reviewer should look at that file too.
- The review-report-02 IAM risk is unchanged: if infra-engineer's work order 03 changes the loader policy, a GET 403 now correctly surfaces as ACCESS_DENIED (exit 5).

MANUAL ACTION REQUIRED: none.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: code-reviewer re-review of the four storage files (RunManifestRecorder, SparkLoadExport, RecordRunManifestCommand, RecordRunManifestSuite); contract tests passed; bounded load test not applicable to this repair.
```
