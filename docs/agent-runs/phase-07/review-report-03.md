# Phase 07 review report 03 (code-reviewer, final delta review after repair loop 05), verbatim

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 7 final delta review. Covers agent-report-11 (core test data moved from `coauthor-graph-v1` to `coauthor-graph-v2`) and agent-report-12 (storage label change, plus the RM2 continuation bound to its researcher).
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN:
- `git status --short`; `git diff HEAD` on the oracle, coauthor-edge-v1.json, graph-edge-v1.json, StableIdContractSuite, ValidationSuite and Fixtures
- `find <repo> -newer docs/agent-runs/phase-07/review-report-02.md -type f` (excluding target/.git/.bsp/.metals/.bloop)
- `find <repo> -newer .claude/.last-test-run -type f` (same exclusions)
- `ls -l --time-style=full-iso` on the phase-07 evidence and the two marker files
- `grep -rn --exclude-dir=target --exclude-dir=.git --exclude-dir=agent-runs "coauthor-graph-v1" <repo>`
- grep for the old known answers (57dac54b..., 6c250006...) and the new ones (e1a269b5..., 50346875..., 9aad0821...), for the `schemaVersion` fields of all 10 wire examples, and for `metricWindows` callers in modules/ and tests/
- Read: MetricsLoader.scala:20-59 and 326-453, MetricWindowsSuite.scala (all), StorageFixtures.scala:1-95, StableIds.scala:80-239, agent-report-11/12, review-report-02 finding 2
- Blocked by the reviewer hook: `python3 -I .../stable-id-oracle.py`. The hook allows only `python3 -m json.tool`. Also blocked: a shell `for` loop, and two greps whose patterns contained `|` or `(`. I did not retry any of them.
TEST RESULTS: not run (reviewer is read-only). The cited result is agent-report-12: `sbt -batch check` exit=0, markTestRun at 2026-10-29 17:54:16.
VALIDATION RESULTS:
1. Known answers and label tests.
   - **Oracle not re-run.** The hook blocked execution, so I could not recompute the hashes myself.
   - What I did check at the source level:
     - In the oracle, the only input that changed for `coauthor-edge` is the label `coauthor-graph-v2` (stable-id-oracle.py:84). The domain tag `scholarchain:coauthor-edge:v1` and the input order [a, b, start, end, policy] are unchanged.
     - The new `coauthor-edge-policy-alt` vector (oracle :87-88) uses the same formula with `coauthor-graph-test-alt-v1`.
     - The `graph-edge` vector only picks up the new `edge` value.
     - The three new literals in StableIdContractSuite (:19, :244, :256) match the oracle output printed in agent-report-11 exactly, and they appear in the wire files (coauthor-edge-v1.json edgeId; graph-edge-v1.json edgeId and sourceEvidence).
     - sbt check passed with Scala producing exactly these literals, so Scala agrees with them.
     - No copy of the old IDs remains anywhere outside target/ and agent-runs.
   - Label sensitivity (StableIdContractSuite:238-245): it asserts inequality and also pins the exact alternate ID. Hashing the policy label is therefore a frozen requirement, not just "something differs".
   - IdMismatch (ValidationSuite:258): `Edge.copy(policyVersion = "coauthor-graph-test-alt-v1")` keeps the v2 edgeId. The alternate label matches the VersionLabel grammar (StableIds.scala:36), so validation reaches the formula check, and `assertRejects` (ValidationSuite:12-17) requires the IdMismatch code. agent-report-11's first failed run shows that a label off the grammar produced INVALID_VALUE instead, so this test does tell the two cases apart.
2. No core contract change in this delta.
   - The files changed since review-report-02 (22:06 on Oct 28) are exactly the ones agent-reports 11 and 12 list. No file under `modules/core/src/main/**` and no Spark file is newer than that review.
   - All 10 wire examples keep their `-v1` schemaVersion, including the nested evidence-v1 in evidence-bundle-v1.
   - The graph-edge policy label `graph-v1` is unchanged.
   - The core main files that show as modified in git status come from earlier repair loops I already reviewed.
3. RM2 continuation fix (MetricsLoader.scala:39-52, 406-453).
   - Token format is `R#<researcherId>|<sk>`.
   - Acceptance requires `a.startsWith("R#<rid>|R#<run>#M#<mv>#W#")` with something after the prefix. Then `substring(pk.length + 1)` returns exactly the sort key.
   - `ResearcherId.isValid` (StableIds.scala:229-233) accepts only `orcid:<canonical>` or `sc-researcher:<label>:<hex64>`. Neither form can contain `|`, and the requested ID is checked before any query (:422). A token issued for one researcher therefore cannot prefix-match another, in either direction: with `ab` vs `abc`, `|` ends the ID.
   - Tokens are only ever issued for valid IDs (:449).
   - Run and metric version stay bound because they are inside the prefix. The page size is still limited to 1..100 (:424). The query is still `pk` = this researcher with `begins_with` on the run/version prefix (:434).
   - Would the new test fail on the old code? Yes. The old code accepted any bare sort key with the right run/version prefix. In the test, r(0) (a valid `sc-researcher` ID, StorageFixtures.scala:91-94) given r(1)'s token gets Right with an empty page, which skips its only 2015-2026 window. So MetricWindowsSuite:129 fails, as agent-report-12's pre-fix run shows. Lines 135-136 (bare sort key refused) also fail on the old code.
   - Lines 131-132 show the token still continues r(1)'s own paging.
   - No callers outside storage, so the token format change breaks nothing.
4. `coauthor-graph-v1` outside target/, .git and agent-runs appears only in:
   - spark-local-bounded.yaml:22 (history comment)
   - CoauthorGraph.scala:239 (doc comment)
   - CoauthorGraphSuite.scala:231 (v1-vs-v2 comparison)
   - PipelineSuite.scala:864 (absence assertion)

   It is gone from core, storage, docs, datasets, scripts and the constitution.
5. Test marker. `.claude/.last-test-run` is dated 2026-10-29 17:54:16.902. The only non-generated file newer than it is docs/agent-runs/phase-07/agent-report-12.md, which is evidence, not source. Every changed source file is older, so the cited `sbt check` covers the current tree.
VERDICT: APPROVE
FINDINGS: none. Review-report-02 finding 2 is resolved: the RM2 continuation is now bound to researcher, run and metric version, and the test would fail on the previous code.
ASSUMPTIONS:
- File modification times reliably show what changed since review-report-02. The storage tree is untracked, so no git diff exists for it.
- The oracle output quoted verbatim in agent-report-11 is accurate. I could not re-execute it (see RISKS).
RISKS:
- Oracle re-execution was blocked by the reviewer shell fence. The orchestrator or the human can run `python3 -I /home/daniel/Projects/ScholarChain/modules/core/src/test/resources/scholarchain/core/stable-id-oracle.py` and confirm three lines: coauthor-edge = coauthor-e1a269b5be8e27f173bc8709ba37204c25f19f29760af6536a6f8d192b35bf06, coauthor-edge-policy-alt = coauthor-9aad08213c38bcc39a0b72e7ff95580ef5f99130aa01644be3c748c8661e8e2f, graph-edge = edge-50346875b91093b4fd973c6f1aa9dd9bd2a70494951bd548ecc24ece46be5c03.
- `metricVersion` is still not grammar-checked in `metricWindows`. This predates the delta and does not affect researcher binding.
- From review-report-02 (unchanged): the DynamoDB fake leaves out `lastEvaluatedKey` when Limit is hit exactly.
- The reviewer guard also rejects read-only greps whose patterns contain `|` or `(`. This is harmless over-blocking. If it matters, it is factory-engineer's to address, through the human.
MANUAL ACTION REQUIRED: Optionally run the oracle as above. Then human ratification and commit of Phase 7.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: orchestrator records this verdict under docs/agent-runs/phase-07/; human ratifies and commits Phase 7.
