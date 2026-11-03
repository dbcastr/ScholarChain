# Phase 07 agent report 11 (domain-engineer, repair loop 05a: remove graph policy v1 from core test data), verbatim

STATUS: COMPLETE
OWNER: domain-engineer
WORK ORDER: Phase 7 repair loop 05a. Replace the graph policy label `coauthor-graph-v1` with `coauthor-graph-v2` everywhere in `modules/core/**`, recompute the dependent known answers with the independent Python oracle, keep a test that proves the label is a hashed input, and leave formulas and wire schema versions unchanged.

Summary: `coauthor-graph-v1` no longer appears anywhere in `modules/core`. Only two frozen IDs changed, Scala and the oracle agree on all of them, and `sbt check` passed on the second run.

**Deviation from the work order:** the suggested alternate label `coauthor-graph-test-alt` is not a valid policy version. The grammar in StableIds.scala:36 (`[a-z][a-z0-9]*(-[a-z0-9]+)*-v[1-9][0-9]*`) requires a `-v<N>` ending. The first `sbt check` run failed for exactly this reason: StableIdContractSuite rejected it with "invalid policy version", and ValidationSuite:258 got INVALID_VALUE instead of ID_MISMATCH. I used `coauthor-graph-test-alt-v1` instead. It is obviously synthetic and does not contain the substring `coauthor-graph-v1`.

FILES CREATED: none

FILES MODIFIED (all edits for this work order; every path is under /home/daniel/Projects/ScholarChain/modules/core/src/test/):
- resources/scholarchain/core/stable-id-oracle.py: label changed to v2; added a `coauthor-edge-policy-alt` vector that uses `coauthor-graph-test-alt-v1`.
- resources/scholarchain/core/config/scholarchain-config-v1.example.yaml: `graph.policyVersion` is now "coauthor-graph-v2".
- resources/scholarchain/core/wire/coauthor-edge-v1.json: `policyVersion` and `provenance.producerVersion` are now v2; new `edgeId`.
- resources/scholarchain/core/wire/graph-edge-v1.json: `producerVersion` is now v2; new `edgeId` and `sourceEvidence`.
- resources/scholarchain/core/wire/{evidence-bundle,evidence,graph-node,institution,researcher-metrics,topic,venue}-v1.json: only `provenance.producerVersion` changed to v2. No ID or hash changed in these files.
- scala/scholarchain/core/Fixtures.scala: `GraphProvenance.producerVersion`, the `EdgeId` input and `Edge.policyVersion` are now v2.
- scala/scholarchain/core/ids/StableIdContractSuite.scala: new `Policy = "coauthor-graph-v2"` constant, new CoauthorKnown and graph-edge expected values. The label-sensitivity test now pins the exact alternate-label ID as well as asserting inequality.
- scala/scholarchain/core/validation/ValidationSuite.scala:258: the alternate label used to prove IdMismatch was `coauthor-graph-v2`, which is now the base label and would have stopped proving anything. It is now `coauthor-graph-test-alt-v1`.
(The other modified or untracked core files in git status come from earlier repair loops; this loop did not touch them.)

COMMANDS RUN:
- `python3 -I stable-id-oracle.py`, before and after the change, diffed (output below)
- `grep -rn "coauthor-graph-v1" modules/core --exclude-dir=target`: no matches, grep exit=1
- Parsed `schemaVersion` of the 9 edited wire files against `git show HEAD`: all identical (for example graph-edge-v1 -> graph-edge-v1, evidence-v1 -> evidence-v1). No file was renamed.
- `sbt --client shutdown`, then a check that no java process remained, before each run. Only one sbt process ran at a time. No JVM was left at the end.
- `sbt -batch check` run 1: FAILED (exit=1). Failing tests: StableIdContractSuite "coauthor edge ID varies with window and policy version" and ValidationSuite "IDs that disagree with their formula are rejected", both caused by the invalid alternate label. Error lines: `[error] (core / Test / test) sbt.TestsFailedException`, same for core2_13.
- `sbt -batch check` run 2, after the fix: PASSED (exit=0).

TEST RESULTS (run 2, final lines exactly as printed):
```
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 119, Failed 0, Errors 0, Passed 119
[success] Total time: 1441 s (0:24:01.0), completed Oct 29, 2026, 5:39:42 PM
Test run scholarchain.contracts.core.RejectRecordUnicodeContractSuite finished: 0 failed, 0 ignored, 3 total 0.129s
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[success] Total time: 1 s, completed Oct 29, 2026, 5:39:43 PM
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Oct 29, 2026, 5:39:43 PM
exit=0
```
Core suites passed under both Scala 3 and 2.13 with 0 failed: StableIdContractSuite 29, WireContractSuite 49, ValidationSuite 50, ConfigSuite 25, StorageConfigSuite 34, HashingContractSuite 8, ExternalIdentifierSuite 17, UnicodeTextContractSuite 9.

VALIDATION RESULTS:
Oracle diff (before vs after). Only these lines differ; the other 23 vectors are byte-identical:
```
< coauthor-edge coauthor-57dac54bf83f092430550c0a977045bdea21c3a6ee97b849c28a12165e1dfcb8
< graph-edge edge-6c250006c3f14b6a4410d28a0aa8a25b05b135b18759d69bfd9045ff7543a1bd
> coauthor-edge coauthor-e1a269b5be8e27f173bc8709ba37204c25f19f29760af6536a6f8d192b35bf06
> coauthor-edge-policy-alt coauthor-9aad08213c38bcc39a0b72e7ff95580ef5f99130aa01644be3c748c8661e8e2f
> graph-edge edge-50346875b91093b4fd973c6f1aa9dd9bd2a70494951bd548ecc24ece46be5c03
```

Old and new known answers:

| Known answer | Old (`coauthor-graph-v1`) | New (`coauthor-graph-v2`) |
|---|---|---|
| CoauthorEdgeId(A, B, 2015, 2026, policy) | coauthor-57dac54bf83f092430550c0a977045bdea21c3a6ee97b849c28a12165e1dfcb8 | coauthor-e1a269b5be8e27f173bc8709ba37204c25f19f29760af6536a6f8d192b35bf06 |
| GraphEdgeId(COAUTHORED_WITH, A, B, "graph-v1", [coauthor edge]) | edge-6c250006c3f14b6a4410d28a0aa8a25b05b135b18759d69bfd9045ff7543a1bd | edge-50346875b91093b4fd973c6f1aa9dd9bd2a70494951bd548ecc24ece46be5c03 |
| CoauthorEdgeId with `coauthor-graph-test-alt-v1` (new pinned vector) | n/a (the old test only asserted inequality against `coauthor-graph-v2`) | coauthor-9aad08213c38bcc39a0b72e7ff95580ef5f99130aa01644be3c748c8661e8e2f |

These did not change, and the oracle confirms it:
- Evidence IDs (`ev-997df07f...`, `ev-2a62ae68...`) hash (type, referenceId, runId).
- Bundle IDs (`bundle-4643921b...`) hash (queryId, evidence IDs).
- The chunk, run and metric IDs, and the content and answer hashes, hash fixed texts.

None of these read `provenance.producerVersion`, so evidence-v1, evidence-bundle-v1 and answer-response-v1 keep their IDs.

Scala and the oracle agree: every expected value in StableIdContractSuite is an oracle output, and the suite passes on Scala 3 and 2.13. WireContractSuite (49/49) confirms that the fixtures, built from Scala-computed IDs, encode exactly to the updated wire files.

CONTRACT CHANGES AND AFFECTED CONSUMERS: No formula, field order, encoding, schema version or main-source code changed. Only test data and the example config moved to v2. Consumers that copied the old frozen coauthor or graph-edge example IDs into their own fixtures would hold stale literals; Spark already runs with v2 according to the orchestrator. `graph-v1`, the graph-edge policy label, is a different label and was deliberately left unchanged.

ASSUMPTIONS: The "neutral synthetic" alternate label must satisfy the frozen version-label grammar, hence `coauthor-graph-test-alt-v1`. The `producerVersion` fields in wire provenance count as occurrences that must change; they affect no hash.

RISKS: Low. If the human wants a label without any `-v` suffix, the grammar would have to change, which is a contract change. Stale copies of the label in `modules/core/target/**` are generated output and get rebuilt.

MANUAL ACTION REQUIRED: Human ratification and commit.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: contract tests (passed), sbt check (passed, output above), code review, human ratification
