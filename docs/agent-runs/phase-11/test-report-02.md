# Phase 11 test report 02: test-engineer rerun (repair-14)

Archived verbatim by the orchestrator from the test-engineer's final report.

```text
STATUS: COMPLETE
OWNER: test-engineer
WORK ORDER: docs/agent-runs/phase-11/repair-14.md. Rerun after the production repairs: fix the EvidenceWorld compile break, add the Spark known-graph suites, add the F2 and F1 cross-module tests, and report coverage for all 21 categories.

**Summary:** `sbt check` is fully green. It exited 0 in 549 s and ended with "[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run". No production defect was found and no test is left failing. 26 new tests were added: 15 Spark, 11 cross-module.

FILES CREATED (all under tests/**):
- Spark known-graph project (`sparkAdversarialTests`, under /home/daniel/Projects/ScholarChain/tests/spark-adversarial/src/test/):
  - resources/log4j2.properties
  - scala/scholarchain/sparkadversarial/LocalSpark.scala: our own local SparkSession fixture.
  - scala/scholarchain/sparkadversarial/UpstreamRun.scala: writes a Hadoop run in the graph-export-manifest-v1 layout (9 datasets, Hadoop's team-limit rule) and an ER run directory. Records are built with `core` constructors and `CoreJson.encode`. The oversize-team-v1 record is written field by field in Hadoop's contract names, not with Spark's reader codec.
  - scala/scholarchain/sparkadversarial/AnalyticsRun.scala: runs the real `GraphAnalyticsPipeline.run` and reads the published Parquet back. It uses the committed spark-local-bounded.yaml, read in place, with 3 checked substitutions:
    - windows become 2003-2014 and 2015-2026; 2003-2014 is an empty window in the same run;
    - maxSourceResearchers 64 and maxPairs 1000, so every pair gets a path row.
  - scala/scholarchain/sparkadversarial/KnownGraphPipelineSuite.scala (10 tests)
  - scala/scholarchain/sparkadversarial/OversizeTeamLimitSuite.scala (4 tests)
  - scala/scholarchain/sparkadversarial/EmptyInputSuite.scala (1 test)
- Cross-module tests (Scala 3), under /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/crossmodule/:
  - OpenLinkIdentityCrossModuleSuite.scala (F2, 4 tests)
  - IncompleteMetricsCrossModuleSuite.scala (F1, 7 tests)

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/support/EvidenceWorld.scala: I checked the current `MetricFact` signature (modules/rag/.../workflow/Facts.scala:59-86), which has 6 fields after `coreness` and before `ranks`. I inserted `0L, Vector.empty, 0L, None, true, true` after `Some(2),` with a comment. That is a complete record, exactly as rag-engineer suggested.
- No file outside tests/** was touched. A temporary score-probe suite was created and deleted. The oversize-record line in UpstreamRun.scala was mutated temporarily and restored; `cmp` confirms the restored file is identical.

EXPECTATION CHANGES: none needed. After the compile fix, adversarialTests passed 274/274 unchanged. Every existing edge-count claim test (ModelOutputAdversarialSuite.scala:196, 213, 235, 252, 266, 385) bundles `metricItem` together with `edgeItem`. That metric record is complete and in-window, so under the new edge rule those claims stay VERIFIED by design. No assertion was loosened.

COMMANDS RUN (one sbt server at a time via `sbt --client`; shut down at the end, and pgrep shows no sbt or java process):
- adversarialTests/Test/compile; adversarialTests/test: Passed 274/274.
- sparkAdversarialTests/Test/compile, then sparkAdversarialTests/test:
  - first run: 10/15. The 5 failures were my reader: an empty dataset directory has no Parquet part file. Fixed in the test.
  - second run: 15/15.
- adversarialTests/testOnly crossmodule.*:
  - The first run failed because of two fixture errors of mine:
    - ujson writes a Scala Long as a JSON string. Storage correctly rejected it as MALFORMED_ROW.
    - "J. Smith" vs "John Smith" scores 0.329 under the contract example's thresholds (reject 0.35, accept 0.93), so the pair was REJECTED rather than UNRESOLVED.
  - Both were fixed. A temporary probe showed the same names with one shared coauthor score 0.844, inside the band and on different name keys.
  - Final run: 11/11.
- Mutation checks:
  - Fixture without the oversize record (what Spark effectively saw before F1): OversizeTeamLimitSuite failed 2 of 4 (the MEMBER and COMPONENT tests). Fixture restored.
  - Two contrast tests that stay in the tree prove sensitivity:
    - F1: the same Xia row in pre-F1 form, with no omission and both flags true, VERIFIES "0 distinct coauthors".
    - F2: the same open-link ER output with confidence put back to 1.0 RESOLVES "John Smith".
- `sbt fmt`: success, and no file outside my own changed (git status compared before and after).
- `sbt check`: exit 0.
- `contractTests/test; integrationTests/test; endToEndTests/test`: exit 0.
- `sbt --client shutdown`.
- Logs are in /tmp/claude-1000/-home-daniel-Projects-ScholarChain/2ead6c40-da1c-46ed-a2e2-41bda3a1f4e5/scratchpad/: check-r14.log, explicit-r14.log, sadv-test2.log, sadv-mut.log, xmod3.log, adv-test1.log.

TEST RESULTS (exact, from `sbt check`; I matched projects to their "Passed: Total" lines by suite totals):

| Project | Passed | Failed | Ignored |
|---|---|---|---|
| core | 380 | 0 | 0 |
| core2_13 | 380 | 0 | 0 |
| entityResolution | 140 | 0 | 0 |
| storage | 399 | 0 | 2 |
| rag | 270 | 0 | 3 |
| services | 196 | 0 | 0 |
| hadoop | 101 | 0 | 0 |
| sparkAnalytics | 137 | 0 | 0 |
| adversarialTests | 285 (274 existing + 11 new) | 0 | 0 |
| sparkAdversarialTests | 15 (new) | 0 | 0 |
| contractTests | 5 | 0 | 0 |

- Explicit `contractTests/test`: "Passed: Total 5, Failed 0, Errors 0, Passed 5".
- `integrationTests/test` and `endToEndTests/test`: success, but both projects contain 0 tests.
- checkBuildPolicy: OK (14 projects).
- markTestAttempt and markTestRun were both touched.

VALIDATION RESULTS: format checks passed; Test/compile passed for all projects; no compiler warnings in the new files. No AWS was used.

COVERAGE BY REQUIREMENT (21 categories; "new" means added in this repair):
1. Malformed and truncated DBLP XML: Hadoop adversarial suites (Xml, ScannerSync, MissingField, AdversarialPipeline). Unchanged, passing.
2. Unicode and confusables: Unicode and MalformedUnicode suites, MetadataIdentity, PromptInjection. Passing.
3. Duplicate and conflicting DOIs: DuplicateId and the ER suite. The D2 test (EntityResolutionAdversarialSuite:456) now passes.
4. Common names and reordered author lists: ER suite, passing. New: the F2 suite resolves J. Smith and John Smith end to end, for both the open-link and accepted cases.
5. Very large blocking groups: Scale and ER suites. Passing.
6. Edges with unresolved or conflicting endpoints: GraphAdversarialSuite. The two D1 tests (:353, :368) now pass.
7. Empty and disconnected graphs:
   - GraphAdversarialSuite (runtime side);
   - new: the empty 2003-2014 window of a real Spark run (no row in 10 per-window datasets);
   - new: EmptyInputSuite (a run with no papers completes with empty outputs);
   - new: six disconnected components with DIFFERENT_COMPONENT path rows.
8. Known-graph cases. **The first-pass gaps for bridges and k-core are closed** (KnownGraphPipelineSuite, through the real Spark job):
   - Distinct and weighted degree for all 24 researchers: a 2-paper edge counts as 1 coauthor.
   - Barbell:
     - two communities of 3, each with 3 internal edges and 1 cross-community edge;
     - exactly one community-edge row (edgeCount 1, joint 1), which is the bridge edge;
     - cross-community degree 1 for a3 and a4, 0 for the others; metric bridgeScore matches;
     - betweenness 6.0 for a3 and a4, 0 for the others (sampledSources 24, not truncated).
   - Coreness: K4 = 3, its pendant 1, barbell 2, star and path 1, isolated 0, d1/d2 1.
   - Components: sizes {6, 5, 5, 5, 2, 1}, with exact members and ID formula; largest fraction 6/24.
   - Star versus path:
     - betweenness: star centre 6; path 0, 3, 4, 3, 0; K4's k4 = 3;
     - every one of the 253 seeded pairs has a path row with the hand-computed hop count, valid hops and cited edge IDs;
     - unique shortest paths follow the hand-drawn route exactly (a1→a3→a4→a5 across the bridge, joint counts {1, 2, 2}).
   - Self-pair and duplicate pair: exactly one PAIR_SELF_AFTER_RESOLUTION violation, with the exact subject; a single d1-d2 edge with joint count 2 and supporting works {D1, D2}; 23 canonical edges; d1 team measures 2/2/1.
9. Large teams and common-name resolution:
   - Scale and Graph suites.
   - New: OversizeTeamLimitSuite at limit 3:
     - below the limit: b1, b2 complete;
     - exactly at the limit: the T1 clique stays complete (distinct 2, coreness 2, flags T,T, no exclusion row);
     - above the limit: o1..o4 are MEMBER, with flags F,F, O1 cited, 3 omitted occurrences, limit 3, and weighted + omitted = total;
     - c1 is COMPONENT, with flags T,F;
     - no edge among O1's authors.
   - New: the F2 resolver path.
10. Missing metadata: MetadataIdentity. Passing.
11. Duplicate vector keys and stale model versions: Storage suite. Passing.
12. Prompt injection: PromptInjection suite. Passing.
13. Malformed LLM JSON and fabricated IDs: ModelOutput suite. Passing.
14. Unsupported claims: ModelOutput suite. New: the F1 suite checks that incomplete measures are never VERIFIED (details below).
15. Neptune timeout: Graph and API suites. Passing.
16. DynamoDB conditional writes: Storage suite. Passing.
17. S3 Vectors throttling: Storage suite. Passing.
18. Replay and idempotency: API suite. Passing.
19. API authentication, malformed bodies and timeouts: API suite. Passing.
20. Logging redaction: API suite. Passing.
21. Configuration omissions: ConfigOmission suite and contracts. The D3 contract test now passes (5/5).

F2 CROSS-MODULE TEST (OpenLinkIdentityCrossModuleSuite):
- Path: Hadoop DblpNormalizer, then `Resolver.run` (policy from the contract example's entityResolution section), then `CoreJson`-encoded researchers and assignments, then `ResearcherNameIndexLoader` into an InMemoryDynamoStore, then `ResearcherNameIndex.fromConfig`, then `NameIndexDirectory`, then `ResearcherResolver`.
- Premise check: rag's identityAcceptThreshold equals the ER accept threshold.
- Open link:
  - the pair is UNRESOLVED with 0.35 <= p < 0.93;
  - both assignments are ACCEPTED with confidence exactly 1 - p;
  - the index load has 0 rejects, and the candidate keeps the capped confidence;
  - "John Smith" and "J. Smith" each return LOW_CONFIDENCE with no chosen researcher.
- Control: three shared coauthors give ACCEPTED, and the name is RESOLVED to that researcher.
- Contrast: the pre-F2 confidence of 1.0 gives RESOLVED.

F1 CROSS-MODULE TEST (IncompleteMetricsCrossModuleSuite):
- Inputs: hand-built researcher-metrics-v2 load-export rows in a gzip graph-load-export-v1 export, anchored in graph-analytics-manifest.json:
  - Xia: MEMBER, distinct 0, O1 left out;
  - Zed: MEMBER, distinct 1;
  - Yan: COMPONENT.
- Storage path: `SparkLoadExport.open` and `SparkExportRows`, then `MetricsLoader` (3 created, 0 rejects), then `MetricsReader`. The flags come back intact, and the top-k ranking reports rankingComplete = false.
- Rag path: `GraphAccess.metricRecord` and `metricFact`, then `EvidenceBuilder`, then `ClaimVerifier`, then `AnswerPolicy`.
- Verdicts:
  - "Xia has 0 distinct coauthors": CONFLICTING, and the label cites O1. Weighted degree 0, coreness 0 and component size 1 are also CONFLICTING.
  - "isolated", "no coauthors" and "never collaborated": never VERIFIED (UNSUPPORTED or CONFLICTING).
  - Zed "at least 1": PARTIALLY_SUPPORTED, with a label containing "lower bound" and O1. The "exactly 1" wording is UNSUPPORTED.
  - Controls: Xia's publication count is VERIFIED; Yan's distinct count is VERIFIED; Yan's component size is PARTIALLY_SUPPORTED.
- v1 end to end:
  - an export that declares researcher-metrics-v1 is refused whole with LOAD_EXPORT_DATASET_SCHEMA_MISMATCH;
  - a v1 row, or a v1 body relabelled v2, inside a v2 export: decode fails, 0 items are created, there is exactly 1 reject (MALFORMED_ROW or CONTRACT_VIOLATION), and rag's metricRecord returns Right(None).

DEFECTS BY OWNER: none. D1 (storage), D2 (ER) and D3 (domain) from the first pass are verified fixed by their original tests, which now pass.

ASSUMPTIONS:
- The F1 rows mirror Spark's LoadJson encoding (integers as JSON numbers, None as null, ProvRow sources as "dblp/<snapshot>"), as described in agent-report-11. Real Spark output is checked by sparkAnalytics' own tests and by spark-engineer's decoder run.
- The Spark known-graph runs override 3 bounded values of the committed config (windows and path seed/pair bounds). Everything else is as committed. Betweenness is exact only because each fixture has at most 32 vertices.
- The in-memory DynamoDB, Neptune and Spark local mode stand in for EMR and AWS.

RISKS:
- The barbell community result relies on hand analysis of synchronous label propagation with weight-2 triangle edges against a weight-1 bridge, which holds for any vertex ordering. Communities of the other components (star and path oscillate) are deliberately not asserted.
- An empty Spark dataset is published as a Parquet directory with no part file, which has no schema. Parquet consumers must treat it as empty, as my reader does; storage reads the JSONL load export, so this is not a defect today.
- The cross-module tests use verifier-level rag, not the full CollaborationWorkflow with a model. The services end-to-end label path is covered by services' own tests (agent-report-12).
- Live AWS behaviour is still untested.
- GET /v1/explain still carries no uncertainty label. That is an open human decision, outside this order.

MANUAL ACTION REQUIRED: human review and commit with Phase 11; nothing was committed.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator reviews this exact pass/fail report; then code review and human ratification of Phase 11.
```
