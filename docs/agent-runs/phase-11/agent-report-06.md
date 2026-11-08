# Phase 11 agent report 06: entity-resolution-engineer, repair-07 (F2, D2)

Archived verbatim by the orchestrator from the entity-resolution-engineer's final report.

```text
STATUS: COMPLETE
OWNER: entity-resolution-engineer
WORK ORDER: docs/agent-runs/phase-11/repair-07.md. F2 (major): an assignment with an open candidate link was served as ACCEPTED with confidence 1.0. D2 (minor): one WORK candidate whose two records share a work ID aborted the whole `Resolver.run`. Both are fixed inside `modules/entity-resolution/**` only. Nothing in core, storage or rag had to change, so there is no BLOCKED-ON.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/entity-resolution/src/test/scala/scholarchain/er/resolve/AssignmentConfidenceSuite.scala (7 tests)
- /home/daniel/Projects/ScholarChain/modules/entity-resolution/src/test/scala/scholarchain/er/resolve/CandidateRobustnessSuite.scala (3 tests)

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/entity-resolution/src/main/scala/scholarchain/er/resolve/Resolver.scala
- /home/daniel/Projects/ScholarChain/modules/entity-resolution/src/main/scala/scholarchain/er/pipeline/ResolveCli.scala (run report only)

CHANGES:

F2 fix (`Resolver.assignment`):
- **Rule:** a mention that is not in a contested ORCID group and has UNRESOLVED candidate links now gets confidence = min(old value, each open link's agreement, Math.nextDown(policy.thresholds.accept)).
  - Old value: the minimum confidence of its accepted links, or 1.0 if it has none.
  - Agreement with an open link of match score p: p if the link's two mentions ended in one cluster, 1 - p if they did not.
- **Outcome stays ACCEPTED on purpose.** Spark builds the graph only from ACCEPTED assignments (CanonicalGraph.scala:126). Using UNRESOLVED would drop every such mention from the researcher graph.
- **Recorded on the assignment:**
  - rule `UNRESOLVED_LINK_CONFIDENCE_CAP`;
  - reason `CONFIDENCE_CAPPED_BY_UNRESOLVED_LINK`, next to the existing `HAS_UNRESOLVED_CANDIDATE`;
  - feature `cluster.unresolvedLinkAgreementMin`;
  - the open links' candidate IDs, added to provenance `sourceRecordIds`.
- **How it reaches the runtime with no storage or rag change** (I read the code, did not edit it):
  - ResearcherNameIndexLoader.scala:643 serves min(assignment confidence) as the candidate's confidence.
  - rag's `identityAcceptThreshold` is `config.entityResolution.acceptThreshold` (WorkflowConfig.scala:232). That is the same config key as the ER policy's accept threshold.
  - A capped confidence is always strictly below it, so ResearcherResolver.scala:457 and :325 return LowConfidence instead of Resolved. This holds for both singleton and linked clusters.
  - The nextDown term covers configs where 1 - p could reach the accept threshold (reject threshold below 1 - accept).

D2 fix:
- A WORK candidate with `a.id == b.id` becomes `CandidateReject(SAME_WORK_ID)` before it is evaluated. The run then resolves everything else.

Other abort or robustness paths I reviewed:
- **Fixed, not an abort:** a contract-valid WORK candidate whose side names a source record that belongs to another work ID was decided over the wrong records. It is now `WORK_ID_MISMATCH`, mirroring the existing `MENTION_WORK_MISMATCH`. Reject reasons are now constants in a `CandidateReject` companion.
- **Checked, no other path where one contract-valid input throws:**
  - Researcher pair decisions: the source is a mention and the target a researcher ID, so they can never be equal, and core forbids identical candidate sides.
  - Features stay finite: the Jaccard denominator is at least 1; Jaro, JW and sigmoid outputs are bounded.
  - LLM confidence is range-checked.
  - `ResearcherId.fromOrcid(...).get` and `forCluster` only receive contract-validated ORCIDs, mention IDs and policy versions.
  - CanonicalResearcher fields come from validated mentions.
- **Unverified:** the `clustersWithInternalConflict` invariant throw (Resolver.scala, about line 315) is only safe if `Features.researcher` gives a symmetric verdict for equal-ORCID pairs. The ORCID guard orders a pair by mention ID; candidates are ordered by side key. These orders can differ, for example `#1` vs `#10`. I did not prove symmetry, so I did not change anything there.

Run report (additive; schema label kept at `er-run-report-v1`):
- `clustering.assignmentsCappedByUnresolvedLink`
- `clustering.acceptedAssignmentsBelowAcceptThreshold`
- `inputs.candidatesNotEvaluatedByReason`

COMMANDS RUN:
- Hadoop gold-sample input, needed because the old scratch export was gone:
  - `sbt --client "export hadoop/Test/fullClasspath"` and `"export entityResolution/Test/fullClasspath"`
  - `java ... scholarchain.hadoop.pipeline.PipelineDriver --config modules/hadoop/config/hadoop-local-er-gold.yaml --code-version 96654edab5f4288fbde0a2feaa6e4da6b785f0aa --attempt 1`, with env INPUT_ROOT=datasets/samples, OUTPUT_ROOT=scratchpad, and the DTD from hadoop test resources. Exit 0.
  - Hadoop run run-6ef799848711acbb7f3a6ee8759e3266bcd921b824672ff95715f73b05e95db6.
- ResolveCli (`--adjudicator none` and `fake`, er-local.yaml, decided-at 2026-10-24T00:00:00Z), then EvaluationCli (review-queue-er-gold-v1.jsonl, gold/labels, `--samples datasets/samples`). Run before the change and after it, all exit 0.
- Script: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/2ead6c40-da1c-46ed-a2e2-41bda3a1f4e5/scratchpad/er-eval.sh
- `sbt --client "entityResolution/testOnly ...AssignmentConfidenceSuite ...CandidateRobustnessSuite"`: 10/10 passed.
- Fail-on-old-code check: I temporarily restored the HEAD Resolver.scala and ResolveCli.scala (adding only the two rule-name constants so the tests compile).
  - 8 of 10 new tests failed: all F2, D2, WORK_ID_MISMATCH and run-report tests. D2 failed with the original `IllegalStateException ... SELF_PAIR`.
  - The 2 that passed are the fixture check and the "no open link keeps 1.0" control.
  - I then restored the new files.
- `sbt --client fmt`: reformatted 1 file. `git status` shows no files changed outside ER beyond the starting snapshot.
- `sbt --client check`: exit 0. `sbt --client contractTests/test`: passed.
- `sbt --client shutdown`: no sbt process remains.

TEST RESULTS:
`sbt check` ended with exit 0:
  [info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
  [success] elapsed time: 442 s (0:07:22.0)
Counts per project, from the "Passed: Total" lines and the per-package suite sums:

| Project | Passed | Failed | Ignored |
|---|---|---|---|
| core (JVM 3) | 364 | 0 | 0 |
| core2_13 | 364 | 0 | 0 |
| entityResolution | 140 | 0 | 0 |
| storage | 391 | 0 | 2 |
| rag | 260 | 0 | 3 |
| services | 194 | 0 | 0 |
| hadoop | 101 | 0 | 0 |
| adversarialTests | 274 | 0 | 0 |
| scholarchain.spark* suites | 119 | 0 | 0 |
| contractTests | 5 | 0 | 0 |

- entityResolution went from 130 to 140 (10 new tests).
- adversarialTests is 274/274, including the D2 test at EntityResolutionAdversarialSuite.scala:456, which failed before this change.
- Explicit `contractTests/test`: "Passed: Total 5, Failed 0, Errors 0, Passed 5".
- The .last-test-run timestamp (19:15:58) is newer than my last source edit (19:08:22).

VALIDATION RESULTS:
- The gold evaluation reports are byte-identical before and after (JSON compared), for both adjudicator modes. Every pair decision file is identical too, which is expected: no pair outcome, threshold or feature changed.
- Before and after share one run ID because the code-version argument is the HEAD SHA and the tree is uncommitted.

F2 effect on the gold-sample run, adjudicator none:
- Assignments with an open link at confidence 0.90 or higher went from 23 to 4. The remaining 4 are CONFLICT outcomes from the ORCID guard, which storage already excludes as NOT_ACCEPTED.
- Accepted assignments below 0.90 went from 0 to 19.
- Researchers with an open link served at 0.90 or higher went from 9 to 0.

Adjudicator fake:
- Assignments with an open link at 0.90 or higher went from 12 to 2 (both CONFLICT).
- Researchers with an open link served at 0.90 or higher went from 4 to 0.

GOLD-SET METRICS (RESEARCHER, mode GOLD, 225 eligible human labels; WORK NOT_EVALUATED with 0 items). Before = after for both modes.

Adjudicator none:

| Gold label | ACCEPTED | REJECTED | UNRESOLVED | CONFLICT |
|---|---|---|---|---|
| MATCH (199) | 189 | 5 | 2 | 3 |
| NON_MATCH (26) | 0 | 26 | 0 | 0 |

- Precision 1, recall 0.949748743718593, F1 0.9742268041237113.
- Coverage 0.9777777777777777, unresolved rate 0.008888888888888889, conflict rate 0.013333333333333334.
- By path:
  - DETERMINISTIC_BIBLIOGRAPHIC n=180: P 1, R 0.9943, GOLD.
  - EXACT_ID n=17: P 1, R 0.8235, insufficient.
  - PROBABILISTIC n=28: P 1, R 0.25, insufficient.
  - LLM_ADJUDICATED n=0.

Adjudicator fake (deterministic stand-in, not a model):
- Confusion matrix: MATCH 188 / 5 / 1 / 5; NON_MATCH 0 / 26 / 0 / 0.
- P 1, R 0.9447236180904522, F1 0.9715762273901808, coverage 0.9733, unresolved 0.0044, conflict 0.0222.

THRESHOLDS AND POLICY VERSION:
- Unchanged: er-policy-v2, accept 0.90, reject 0.15, LLM band 0.35 to 0.85 (er-local.yaml).
- The new cap uses no new tunable value: it reuses the configured accept threshold and the recorded pair score.
- I did not bump the policy version, because pair weights, rules and outcomes are unchanged. The assignment-confidence rule did change, and it is visible through the new rule code. Whether that needs a new policy label is a question for the match-policy review.

HUMAN LABELS NEEDED:
- No new items.
- The 5 AMBIGUOUS items from Phase 05 are still excluded and waiting for the architect: cand-0d874862, cand-3d4e6ec5, cand-42d2e367, cand-9fb2ef3e, cand-dff0e016.

ASSUMPTIONS:
- Runtime and ER are deployed from one config, so rag's identityAcceptThreshold equals the ER accept threshold. rag also already requires the same ER policy version.
- An UNRESOLVED pair's score can be read as its match probability for the agreement term.
- SAME_WORK_ID is a non-decision, like Hadoop's EXACT_ID_PAIR_SKIPPED.

RISKS:
- The cap is conservative. A split pair whose separation is already enforced by stronger constraints (for example, Y has a cannot-link to X's ORCID cluster) still lowers Y's confidence. The failure mode is LowConfidence at the runtime, never a wrong RESOLVED.
- Not changed, for match-policy review: an ACCEPTED link blocked by clustering (CLUSTER_CONSTRAINT, turned into CONFLICT) leaves its mentions at their old confidence. A singleton whose only link was blocked still gets 1.0. Applying 1 - p there would over-penalise cases where the blocking evidence is the stronger one, so it needs a policy decision.
- Unverified, as noted above: the internal-conflict invariant throw depends on feature symmetry for equal-ORCID pairs.
- Over-merge risk is unchanged: no pair outcome changed. The 26 NON_MATCH labels still give weak evidence against over-merging.

MANUAL ACTION REQUIRED:
- Human match-policy review: should the assignment-confidence change carry a new policy label, and should the CLUSTER_CONSTRAINT case above be handled?
- The orchestrator may ask test-engineer to add a cross-module test (ER output, then storage name index, then rag) showing that "John Smith" with an open link resolves as LowConfidence. ER tests can only assert confidence below the accept threshold, because the ER module may depend only on core.
- Scratch outputs are under /tmp/claude-1000/-home-daniel-Projects-ScholarChain/2ead6c40-da1c-46ed-a2e2-41bda3a1f4e5/scratchpad/ (hadoop-er-gold, hadoop-er-gold-head, er-before-none, er-before-fake, er-after-none, er-after-fake). `hadoop-er-gold` is a first Hadoop run made with a placeholder code version; it is unused.
- Nothing was committed.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: gold-set evaluation and match-policy review
```
