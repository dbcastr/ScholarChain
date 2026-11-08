# Phase 11 agent report 14: rag-engineer, repair-17 (R2-2, edge-count completeness must be cited)

Archived verbatim by the orchestrator from the rag-engineer's final report.

```text
STATUS: COMPLETE
OWNER: rag-engineer
WORK ORDER: Phase 11, repair 17, finding R2-2 (minor). Source: docs/agent-runs/phase-11/repair-17.md and review-report-02.md, finding 2.

Summary: a COAUTHOR_EDGE joint count is now exact (SUPPORTED, so the claim can be VERIFIED) only when the claim itself cites one of two things:
- an in-window metric record of an endpoint with complete degree measures, or
- a structurally complete in-window path through the edge.
Completeness facts in the bundle that the claim does not cite never strengthen it. The doc comment now says exactly this, and it is true. The failure input from the review is now PARTIALLY_SUPPORTED and carries the lower-bound label. I saw the new test fail against the old rule.

FILES CREATED: none. CompletenessSuite.scala was already untracked from this phase; I extended it.

FILES MODIFIED (all absolute):
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/workflow/Synthesis.scala
  - New `ClaimVerifier.edgeCountEvidence(e, facts)`. The COAUTHOR_EDGE check calls it on the `cited` facts only, and the fact it relies on is recorded as used.
  - `Completeness` is now keyed by evidence ID. `edgeCountComplete` is removed. What remains is `incompleteResearchers`, `edgeIncompleteEndpoints` and a new `edgeCountEvidenceIds`, and these are used only to restrict or to explain.
  - Rewrote the doc comment (it was at :673) and the rule-5 header bullet.
  - New wording for the lower-bound reason when the bundle has uncited completeness evidence: "... the claim cites no metric record or structurally complete path that shows complete coauthor counts for either researcher ... (cite <evidenceIds> with the edge to state it as exact)".
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/workflow/PromptTexts.scala: runtime copies of the two prompt files below, byte-identical to them (checked with diff).
- /home/daniel/Projects/ScholarChain/prompts/answer-synthesis/answer-synthesis-v2.txt
- /home/daniel/Projects/ScholarChain/prompts/answer-synthesis/metric-glossary-v2.txt
- /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/workflow/CompletenessSuite.scala: 4 new tests; the existing worldC Alice-Bruno assertion is updated.
- /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/workflow/WorkflowHarness.scala: `EchoModel` follows the new prompt rule. An edge claim also cites the same-window degree-complete endpoint records and the complete paths through the edge (`EchoModel.edgeCompleteness`).
- VerifierSuite.scala, ClaimTextSuite.scala, NumberBindingSuite.scala, AttributionSuite.scala, SubjectRuleSuite.scala and CountRankYearSuite.scala, all under /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/workflow/:
  - 6 tests had expected VERIFIED for an exact joint count that cited only the edge, relying on uncited bundle completeness, which is exactly the behaviour R2-2 removes.
  - Each now cites the endpoint record (brunoMetric, or the in-window endpoint record that is degree-complete).
  - NumberBindingSuite and CountRankYearSuite also assert that the edge-only form is PARTIALLY_SUPPORTED.
  - No assertion was loosened.

COMMANDS RUN:
1. `sbt -batch "rag/testOnly scholarchain.rag.workflow.CompletenessSuite"`, with the old rule temporarily restored (the cited-facts argument swapped for all bundle facts, which is the same predicate as the old `edgeCountComplete`): "Failed: Total 14, Failed 4". The new uncited test failed at CompletenessSuite.scala:302 with "Obtained Verified(), expected PartiallySupported()". The path test (edge-only part, :369) and the updated worldC assertion (:250) failed the same way. The fourth failure was a precondition bug in my own new test, fixed afterwards.
2. I restored the new rule (verified by grep) and fixed the test: CompletenessSuite "Passed: Total 14, Failed 0".
3. `sbt -batch fmt`.
4. `sbt -batch check`, first run: EXIT=1. The 6 rag tests above failed (status Verified expected, PartiallySupported obtained). Everything else was green, including all of tests/**.
5. Updated those 6 tests, then `sbt -batch fmt "rag/testOnly scholarchain.rag.workflow.*"`: "Passed: Total 157, Failed 0".
6. `sbt -batch check`, final run: EXIT=0. Only one sbt process ran at a time.

TEST RESULTS (final `sbt -batch check`; exact final lines):
```
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 15, Failed 0, Errors 0, Passed 15
[info] Passed: Total 137, Failed 0, Errors 0, Passed 137
[info] Passed: Total 285, Failed 0, Errors 0, Passed 285
[success] Total time: 596 s (0:09:56.0), completed Nov 7, 2026, 10:45:44 AM
[info] Passed: Total 5, Failed 0, Errors 0, Passed 5
[success] Total time: 1 s, completed Nov 7, 2026, 10:45:44 AM
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Nov 7, 2026, 10:45:44 AM
```
- rag: "Passed: Total 274, Failed 0, Errors 0, Passed 274, Ignored 3". The 3 ignored are the AWS integration suites. Before this repair rag had 270 tests; I added 4.
- CompletenessSuite: 14/14.
- Other projects: 380, 380, 140, 399 (2 ignored), 196, 101, 15, 137, 285 and 5 passed.
- markTestAttempt and markTestRun were both touched.

VALIDATION RESULTS:
1. Required feature tests, in CompletenessSuite under "R2-2":
   - "an edge-count claim citing only the edge stays a labelled lower bound (R2-2)" (worldC, Alice-Bruno edge; the bundle holds Bruno's degree-complete record, uncited):
     - status PARTIALLY_SUPPORTED, check PARTIAL with incomplete=true;
     - the reason starts "lower bound: N joint" and names Bruno's evidence ID;
     - the label starts "Partially supported: COAUTHOR_EDGE: lower bound:";
     - the outcome is the same as for a bundle with no metric or path facts at all;
     - "exactly" wording is UNSUPPORTED.
     - This test FAILED against the old code (seen; see command 1).
   - "the same edge-count claim citing the degree-complete endpoint record is VERIFIED": VERIFIED with no label. Negative controls stay PARTIALLY_SUPPORTED: a cited degree-incomplete endpoint record (Esther, a MEMBER) and a cited degree-complete record of a researcher who is not an endpoint (Bruno, on the Carmen-Esther edge).
   - "the same edge-count claim citing a structurally complete path through the edge is VERIFIED" (complete world):
     - edge only: PARTIALLY_SUPPORTED, and the reason names the path ID;
     - edge plus path, with no metric record cited: VERIFIED;
     - edge plus a cited path that is not structurally complete (worldC): PARTIALLY_SUPPORTED.
   - "answer-synthesis-v2 and metric-glossary-v2 ask an exact joint count to cite its proof": pins the new prompt sentences.
2. Other rules audited (item 2). None strengthens a claim from uncited facts after this change:
   - `Completeness.incompleteResearchers` (whole bundle): only refuses absence wording. Restricts.
   - `edgeIncompleteEndpoints` and `edgeCountEvidenceIds` (whole bundle): used only in the reason text after the check is already PARTIAL. They explain and never upgrade.
   - The PATH check uses the cited path's own `incompleteEndpoints`. METRIC_VALUE, RANK_POSITION, COMPONENT_SIZE, COMMUNITY_SIZE and SAME_/DIFFERENT_* use only cited metric records. Community-view checks use only the cited view.
   - The exact-wording rule reads only this claim's checks. Restricts.
   - Outside completeness: `knownIds`, `names`, `affiliationNames` and `lowerWords` are whole-bundle inputs to the text tokenizer and person-name detection. They keep ID tokens from being read as numbers and keep institution names or common words from being flagged as outside person names. They never make an assertion SUPPORTED or a value exact. I did not change them; see RISKS.

PROMPT AND MODEL VERSIONS:
- answer-synthesis-v2 and metric-glossary-v2 were edited in place, with no new version. They are still unreleased: both files are untracked (`git status`: `?? prompts/answer-synthesis/answer-synthesis-v2.txt`, `?? .../metric-glossary-v2.txt`), the phase is uncommitted, and nothing outside this repository records their content hash.
- Before this repair, neither text told the model to cite the endpoint metric record for an exact joint count. v2 said only "cite the metric record or path" for bound values.
- Added to answer-synthesis-v2 (sent to the model): "A COAUTHOR_EDGE joint publication count is exact only when the same claim also cites the evidence that shows it: the metric record of either of its two researchers for the same window with degreeMeasuresComplete true, or a path for the same window whose edgeIds contain the edge and whose incompleteEndpoints is empty; cite that evidenceId together with the edge's evidenceId when you state an exact joint count. Without it, the joint count is shown as a lower bound."
- metric-glossary-v2 is not sent to the model; it is the user-facing glossary appended to the answer summary. I added one sentence saying that a joint count is exact only when the statement cites such a record or path.
- Unchanged: claim-verification-v2 (the version label was not bumped, since it is the same unreleased phase), answer-synthesis-output-v1, graph-evidence-v2, abstention-v1, and fake-synthesis-v1 (EchoModel; test only).

GROUNDEDNESS AND RETRIEVAL RESULTS (BenchmarkSuite, offline, final run):
- graph evidence recall: 66/66 keys (100.0%) over 36 questions; questions fully recalled: 100.0%.
- claim support rate (VERIFIED / all): 97.5%, the same as agent-report-10. Non-verified claims labelled: 100.0%.
- identity resolution outcome: 100.0%; abstention: 100.0%.
- Model-output corruption cases fail closed, with 0 summary leaks.
- The rate is unchanged because EchoModel now follows the v2 rule and cites the proof. A real model that ignores the rule gets labelled lower bounds, not false VERIFIED claims.

ASSUMPTIONS:
- Editing v2 in place is allowed because v2 has never been committed or deployed (untracked in this phase).
- One cited degree-complete endpoint is enough, as before. A left-out work is missing from a pair's count only when both researchers are its members.
- Changing the existing rag tests to cite the endpoint record follows from the intended behaviour change. They are my own tests, not tests/**.

RISKS:
- A real model that does not cite the endpoint record will see exact joint counts shown as PARTIALLY_SUPPORTED. That is safe, but it may lower the live support rate until the model follows the new v2 sentence. The reason text names the uncited evidence IDs to make this clear.
- Edge-count questions whose bundle holds no endpoint metric record or complete path still cannot reach VERIFIED. This is unchanged from before.
- The whole-bundle tokenizer inputs listed under VALIDATION item 2 are out of R2-2's scope. They exempt institution names and common words from outside-name detection but never upgrade an assertion. A reviewer may want to look at them separately.

MANUAL ACTION REQUIRED: none for this finding. R2-1 (factory-engineer) and the R2-3 human decision are separate.
BLOCKED-ON OWNER: none. All of tests/** passed (adversarial 285, plus 101, 137, 15 and 5); no test-engineer change is needed.
BLOCKED-ON EVIDENCE: none
NEXT GATE: retrieval and groundedness evaluation, then code review (code-reviewer re-review of R2-2 together with the R2-1 hook diff).
```
