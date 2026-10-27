# Phase 05 review report: code-reviewer (round 3, focused)

Archived verbatim by the orchestrator. The review was interrupted once by an API usage limit and resumed from where it stopped. This is the final report.

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 05 focused re-review, round 3. I checked the repairs for round-2 findings A and B and the scaladoc nit. Scope was the changed files under modules/entity-resolution/** (all untracked against HEAD 46cc1a3). Inputs: docs/agent-runs/phase-05/review-report-02.md and agent-report-03.md.
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN:
- Read in full:
  - ReviewQueue.scala
  - EvaluationCli.scala
  - ReviewQueueSuite.scala
  - OrcidGuardSuite.scala
  - PipelineCliSuite.scala, lines 210-327
- `find` over the datasets/samples sidecars, plus `cat` of the synthetic dblp sidecar.
- `grep` of the core SourceType wire values (Enums.scala:28-37).
- `ls -l --time-style=full-iso` on the ER main sources and the test markers.
- `find -newer .claude/.last-test-run` over the module: no output, so no module file is newer than the passing marker.
- `diff` of the scratchpad Resolver.scala.bak against the current Resolver.scala: identical.
- `tail` of the agent's r2/check2.log.
- `grep` for review and evaluation imports in main code, and over labeling-instructions.md.
- The guard blocked two commands: `cd`, and a `grep` whose `test(` pattern it split. I did not retry either; I used Read instead.

TEST RESULTS: Not run (the reviewer is read-only; I did not start sbt).
- What I saw: .last-test-attempt is at 23:47:21 and .last-test-run at 23:52:23. check2.log ends with "markTestRun: all check steps passed" and "[success] elapsed time: 303 s".
- No ER file is newer than .last-test-run.
- I could not confirm the 123-test count independently.

VALIDATION RESULTS:

1. Finding A: CLOSED.
   - Strict flag parsing (ReviewQueue.scala:109-133):
     - The only accepted flag lines are exactly `synthetic: true` or `synthetic: false`.
     - A missing, repeated, indented or otherwise non-canonical flag line is refused: a quoted value, yes/True, a trailing comment, an empty value, or a trailing space.
     - Exactly one top-level `dataset:` line is required.
     - `sourceRecordIds` now throws instead of failing open (line 192-193).
     - Tested at ReviewQueueSuite:208-240.
   - Subdirectory root: `requireSources` (ReviewQueue.scala:164-176) is called by the queue CLI after reading the export and before writing (line 351). It is also called by EvaluationCli (line 70).
     - Sidecar dataset names match the SourceType wire values (dblp, openalex, orcid, crossref, opencitations).
     - Tested at ReviewQueueSuite:242-262, including that no output file is written, and at PipelineCliSuite:291-293.
   - Missing manifest: refused at EvaluationCli.scala:71-72; tested at PipelineCliSuite:321-326.
   - Run-ID mismatch: refused at EvaluationCli.scala:78-82. The code is correct but untested (finding C).
   - Hash and count drift: refused at EvaluationCli.scala:83-94. The hash check is tested at PipelineCliSuite:284-290, with a queue built against an internally consistent root that has no synthetic records.
   - Per-item flag drift: EvaluationCli.scala:95-104 rechecks every side of every item in whatever queue is passed. It uses the same `flagOf` rule as the builder (ReviewQueue.scala:179-180, 213), so it covers any future queue, not only the committed file. Tested at PipelineCliSuite:302-319, where the flipped item is rehashed so only the flag check can catch it.

2. Finding B: CLOSED. The test discriminates (OrcidGuardSuite:215-239).
   - Fixtures B1 and B2 are dblp homonyms with suffixes 0001 and 0002 that share contested ORCID C. There is no B1-B2 candidate; line 222 asserts that only the D-A and D-B decisions exist. BD is a Crossref mention with no ORCID.
   - The test asserts:
     - the researcher IDs differ (line 225);
     - neither is `orcid:`-anchored;
     - exactly one link is ACCEPTED;
     - exactly one is CONFLICT, with TRANSITIVE_CANNOT_LINK and CLUSTER_CONSTRAINT;
     - `assertAgreement` holds.
   - If the policy rejected either link on its own, the count assertions would fail, so the test cannot pass vacuously.
   - This matches my round-2 trace and the agent's reported mutation run (1 of 114 failed).

3. Matching semantics are unchanged.
   - Resolver.scala is byte-identical to the scratchpad backup. The backup was taken at 23:37:13, after my round-2 report at 23:35:49.
   - features/, policy/, Clustering, OrcidGroupGuard and Normalize all date from 23:23 or earlier, before my round-2 review.
   - Only evaluation/ imports review (EvaluationCli.scala:11, Evaluation.scala:14). No matching package (resolve, policy, features, text, ids, input, adjudication, pipeline) imports review, evaluation or SyntheticSamples.
   - I found no new leakage path. The synthetic-ID set flows only into queue flags and evaluation verification.

4. No new correctness or determinism regressions.
   - Sidecars are sorted by path, errors come out in that sorted order, `setHash` sorts the IDs, and the missing-source list is sorted.
   - The agent reports that the regenerated queue is byte-identical to the committed one.
   - The labeling instructions document `--samples datasets/samples` (lines 61-64, 74, 77-78).
   - The scaladoc nit is fixed (Evaluation.scala:221, 226).

VERDICT: APPROVE. There is no unresolved critical or major finding. One new minor finding follows. This is code review only; the gold-set gate stays open with 0 human labels.

FINDINGS:

C. minor | modules/entity-resolution/src/main/scala/scholarchain/er/evaluation/EvaluationCli.scala:76-82 and 92-94 (tests belong in modules/entity-resolution/src/test/scala/scholarchain/er/pipeline/PipelineCliSuite.scala)
- Problem: three of the fail-closed checks the repair claims have no test: the review-queue stage check, the item run-ID versus manifest run-ID check, and the `syntheticIdCount` check.
  - A `grep` of the ER test tree finds no test that reaches these refusals.
  - The tests at ReviewQueueSuite:109-118 check the committed artifact, not the refusal path.
- Failure input: delete EvaluationCli.scala:76-82, or invert the run-ID comparison. By my trace, every current suite still passes. Then a queue paired with the manifest of another queue built from the same samples would be accepted, and the evaluation would attribute labels to the wrong queue run.
- Impact:
  - The provenance binding between the queue items and their run manifest is unguarded against regression.
  - The per-item flag recheck limits the damage, so synthetic exclusion still holds.
  - This conflicts with definition-of-done item 2 (every behavior change has a feature test).
- Fix direction: in PipelineCliSuite, add (a) a test that rewrites the queue manifest's runId, or an item's provenance.runId, and asserts the refusal; and (b) a test that changes `pipelineStage` and asserts the refusal. Optionally add a count-only mismatch test.
- Owner: entity-resolution-engineer

ASSUMPTIONS:
- Resolver.scala.bak is the round-2-approved version. It was taken 2 minutes after my round-2 report, and the agent states it was the pre-mutation copy.
- The tests I traced as passing on mutation were traced, not run.

RISKS:
- A root that covers every source but is deliberately incomplete or edited still passes, as long as the same root is used for both the queue CLI and EvaluationCli. Passing the real `datasets/samples` to EvaluationCli catches it. The agent disclosed this, and it requires deliberate misuse.
- Strict sidecar parsing couples both CLIs to dataset-engineer's sidecar format. That is intended fail-closed behaviour; a format change in sc_datasets.py must be coordinated.
- Nit: `SyntheticSamples.sidecars` (ReviewQueue.scala:96) does not close the `Files.walk` stream. This is negligible for CLI use.
- Carried over: whole-group cannot-link under-merge risk (strictness ruling pending); test-set contamination; run IDs embed HEAD 46cc1a3 while the ER code is uncommitted; quadratic ORCID-group check.

MANUAL ACTION REQUIRED:
1. Carried over: rule on er-name-compat-v1 strictness and on the whole-group cannot-link; confirm the slice minimum of 30, the PARTIAL_GOLD semantics and the prompt placement.
2. Decide whether minor finding C must be fixed before ratification.
3. Label the regenerated queue (run-ee540a6d…), passing `--samples datasets/samples` at evaluation.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator routes minor finding C to entity-resolution-engineer (optional, at the human's discretion). Then come human phase ratification and the gold-set gate (at least 200 eligible human labels per kind).
