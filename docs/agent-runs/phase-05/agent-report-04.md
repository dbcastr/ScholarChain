# Phase 05 agent report: entity-resolution-engineer (repair round 3)

Archived verbatim by the orchestrator.

STATUS: COMPLETE
OWNER: entity-resolution-engineer
WORK ORDER: Phase 05 repair round 3. Close review-03 minor finding C by adding tests for three fail-closed checks in EvaluationCli.verifyQueue (pipeline stage, run ID, syntheticIdCount). Show by mutation that each test catches its check. Optional nit: close the Files.walk stream in SyntheticSamples.sidecars.

FILES CREATED: none in the repository. Scratch files only:
- /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5f4cf023-703b-48c6-9dbc-fffcd3e6e716/scratchpad/EvaluationCli.scala.bak
- /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5f4cf023-703b-48c6-9dbc-fffcd3e6e716/scratchpad/ReviewQueue.scala.bak
- /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5f4cf023-703b-48c6-9dbc-fffcd3e6e716/scratchpad/check.log

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/entity-resolution/src/test/scala/scholarchain/er/pipeline/PipelineCliSuite.scala
  - Adds 4 tests and 4 helpers: manifestPath, readManifest, writeManifest, rebindItems.
  - writeManifest rebuilds the manifest with RunManifest.create. The replacement is therefore a valid run-manifest-v1 with a recomputed runId, so the decode step passes and the check under test is reached.
  - rebindItems rewrites provenance.runId on chosen items and rehashes them.
  - In the stage and count tests, all items are moved to the new manifest's runId. That makes each test differ from a valid queue in one field only, so only its target check can refuse it.
- /home/daniel/Projects/ScholarChain/modules/entity-resolution/src/main/scala/scholarchain/er/review/ReviewQueue.scala, line 96 (optional nit, the only main-code change).
  - Was: `Files.walk(samplesRoot).iterator().asScala.toVector`
  - Now: `scala.util.Using.resource(Files.walk(samplesRoot))(_.iterator().asScala.toVector)`
  - The vector is fully built before the stream closes, so the output and its ordering are unchanged.
- EvaluationCli.scala: changed only temporarily for the mutations. It is restored and byte-identical to the backup:
  - `diff` printed nothing (IDENTICAL).
  - `cmp` succeeded.
  - sha256 47407a12eefd191d0e0ec108b30799fc74a2f0d9b11092fa9f67ea76a2a0633e, both before and after.

PER-CHECK TABLE:
| Check (EvaluationCli.scala) | Mutation applied | Test name | Observed failing under mutation |
|---|---|---|---|
| (a) item provenance.runId vs manifest.runId (line 78) | `queue.find(_.provenance.runId != manifest.runId)` -> `queue.find(_ => false)` | "evaluation refuses a queue paired with the manifest of another queue run (run ID)" (the manifest's runId differs, via attempt+1) | yes (FailException at PipelineCliSuite.scala:379) |
| (a) same check, item side | same mutation | "evaluation refuses a queue with one item whose provenance run ID is another run's" (only the last item is moved to a foreign valid run ID and rehashed) | yes (FailException at :404) |
| (b) pipelineStage == ReviewQueue.Producer (line 76) | condition -> `true` | "evaluation refuses a queue whose manifest names another pipeline stage" (stage entity-resolution.resolve; items follow the new runId) | yes (FailException at :419; only this test failed, 1 of 12) |
| (c) syntheticIdCount (line 92), hash still matching | condition -> `true` | "evaluation refuses a queue manifest whose syntheticIdCount alone disagrees" (count+1; the test asserts the hash is unchanged; items follow the new runId) | yes (FailException at :444; only this test failed, 1 of 12) |

Under the run-ID mutation, exactly the two run-ID tests failed (2 of 12). Each test also asserts the exact refusal text and that no er-evaluation-report.json was written. I restored the file between mutations and confirmed with `diff` that it was IDENTICAL each time. I did not run the "inverted comparison" variant the reviewer mentioned; the disabled-check mutation covers it.

COMMANDS RUN:
- `sbt --client "entityResolution/testOnly scholarchain.er.pipeline.PipelineCliSuite"`
  - First run: compile error (a discarded `Path` value in a helper). I fixed it with `: Unit`.
  - Then: 12 of 12 passed against unmutated code.
- The same testOnly once under each of the 3 mutations. Results are in the table.
- `cp -p` of the backup, `diff`, `cmp`, `sha256sum` to restore and verify.
- `sbt --client check`, the only sbt process; it used the existing server.

TEST RESULTS: `sbt --client check` exited 0. The entity-resolution suite went from 123 to 127 tests: "Passed: Total 127, Failed 0, Errors 0, Passed 127", and PipelineCliSuite reported "0 failed, 0 ignored, 12 total". Exact final output:
```
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] elapsed time: 304 s (0:05:04.0)
```
Every module total in the log shows Failed 0 (101, 127, 135, 185, 3). No file under modules/ is newer than .claude/.last-test-run.

VALIDATION RESULTS:
- Mutation evidence is in the table above.
- EvaluationCli.scala is byte-identical to its pre-mutation backup.
- I made no other main-code change.

GOLD-SET METRICS: Unchanged; this round adds tests only. The gate stays open with 0 human labels, so the evaluation mode is NOT_GOLD.

THRESHOLDS AND POLICY VERSION: Unchanged (er-policy-v2, from config/er-local.yaml). Matching code was not touched.

HUMAN LABELS NEEDED: Unchanged. The queue run-ee540a6d… needs labels, at least 200 eligible per kind. Evaluate with `--samples datasets/samples`.

ASSUMPTIONS:
- The Files.walk change does not alter the committed review queue. Sidecar ordering and content are the same, and the full test suite passed. I did not regenerate the queue file to compare bytes.
- labeling-instructions.md shows a later mtime than EvaluationCli.scala (2026-10-22 23:47) because of an earlier round. I did not touch it.

RISKS:
- The tests depend on the refusal message text. A rewording in EvaluationCli would require updating them, which is intended for a fail-closed contract.
- Carried over from review-03: the whole-group cannot-link under-merge strictness ruling is pending; test-set contamination; run IDs embed HEAD 46cc1a3 while the ER code is uncommitted; the ORCID-group check is quadratic.

MANUAL ACTION REQUIRED:
- Human: rule on er-name-compat-v1 strictness and on the whole-group cannot-link (carried over).
- Human: label the review queue.
- Code-reviewer: optionally re-verify finding C and the one-line ReviewQueue.scala nit.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: gold-set evaluation and match-policy review (human phase ratification; gold-set gate needs at least 200 eligible human labels per kind)
