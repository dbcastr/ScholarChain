# Phase 04 test report: test-engineer, round 4, code-review repair (verbatim)

This round stopped partway through because of an API usage limit, then resumed and finished. The report below is its final hand-back and covers the whole round.

STATUS: COMPLETE
OWNER: test-engineer
WORK ORDER: Phase 04 review repair (docs/agent-runs/phase-04/prompt.md, review-report.md ruling (b), findings 1 and 2). Move the reject-path pins to indexed form. Add adversarial tests showing that repeated invalid values give distinct rejects and that counters match the reject lines. Optionally, pin the graph-export manifest partitionKey against the real part-file assignment. Coordinator update after the interruption: add `oversizeSampleMembers: 20` to the pipeline-suite config text and run `sbt check` to markTestRun.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/hadoop/RepeatedRejectFixtures.scala (shared fixtures and expected paths)
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/hadoop/RepeatedValueRejectAdversarialSuite.scala (3 tests, normalizer level)

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/hadoop/RejectFoldingAdversarialSuite.scala
  - Line 112: `("ee", "INVALID_DOI")` is now `("ee[0]", "INVALID_DOI")`. The fixture has one `<ee>`.
  - Line 321: `("works.external-id", "INVALID_DOI")` is now `("works.external-id[0]", "INVALID_DOI")`. The fixture has one external-id element.
  - No other test in tests/** pinned `ee`, `works.external-id` or ORCID `organization`. The `("ror", "INVALID_ROR")` pins are OpenAlex institution scalar fields, not repeated elements, so they are unchanged.
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala-hadoop/scholarchain/adversarial/hadoop/pipeline/AdversarialPipelineSuite.scala
  - Added fixture D (`repeated`), a LocalJobRunner run of all five jobs, with 2 new tests (described under COVERAGE).
  - Added `oversizeSampleMembers: 20` after `maxBlockSize: 50` in the suite's config YAML.
  - No other config text exists in tests/**.

COMMANDS RUN:
- `sbt -batch "adversarialTests/Test/scalafmt" "adversarialTests/testOnly ...RejectFoldingAdversarialSuite ...RepeatedValueRejectAdversarialSuite"`
  - First attempt failed to compile: a deprecated `Ordering.Iterable` in my new pipeline test. I fixed it.
  - Second attempt: 11 passed, 0 failed.
- `sbt -batch check` (run 1, before the interruption): stopped at `hadoop/Compile/scalafmtCheck`. Two hadoop-engineer files were unformatted at that point (OrcidNormalizer.scala, PipelineDriver.scala), from their in-progress round 6.
- `sbt -batch adversarialTests/Test/scalafmtCheck adversarialTests/Compile/scalafmtCheck test` (before the interruption):
  - adversarial: 135 total, 1 failed. It was my manifest test: hadoop-engineer had moved the manifest to `{field}` placeholders (`partition-key-template-v1`) and my resolver only understood `<field>`. The obtained keys showed all three works in part 0, which is correct for source-record keys.
  - hadoop: 101 total, 3 failed (their in-progress round).
  - I rewrote the resolver to the declared `partition-key-template-v1` syntax: `{dot.path}` placeholders, the tab is a real tab. The test also asserts the manifest's `partitionKeySyntax`.
- `sbt -batch "adversarialTests/testOnly ...AdversarialPipelineSuite -- *repeated*"`: 3 passed, 0 failed. The filter also matched the existing "a repeated citation endpoint" test.
- `sbt -batch check` (run 2, before the interruption):
  - hadoop: 101 total, 1 failed (DblpRound4Suite:106, hadoop-engineer's in-progress state).
  - The adversarialTests fork died with exit code 137 (killed, likely out of memory with other JVMs running), giving "Error: Total 0".
- After resuming: added the config key, then `sbt -batch check` (run 3). This was the only sbt process I started. A detached sbt 2.0.11 server, probably BSP, was already running and is not mine.

TEST RESULTS (sbt check run 3, final, EXIT=0):
- core (both Scala versions): Passed: Total 185, Failed 0, Errors 0, Passed 185 (each).
- hadoop: Passed: Total 101, Failed 0, Errors 0, Passed 101.
- adversarialTests: Passed: Total 135, Failed 0, Errors 0, Passed 135.
  - AdversarialPipelineSuite: 14 total, 0 failed, 0 ignored (174.6 s).
  - RejectFoldingAdversarialSuite: 8 total, 0 failed, 0 ignored.
  - RepeatedValueRejectAdversarialSuite: 3 total, 0 failed, 0 ignored.
- contractTests: Passed: Total 3, Failed 0, Errors 0, Passed 3.
- Final line: `[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run`.
- Ignored: 0 in every suite.

VALIDATION RESULTS:
- Format check passed for all projects in run 3.
- Run 3 reached contractTests and markTestRun.

COVERAGE BY REQUIREMENT:
- Pins (items 1 to 3): moved to `ee[0]` and `works.external-id[0]`. There was no existing `organization` pin; new ones are below.
- Finding 2, normalizer level (RepeatedValueRejectAdversarialSuite):
  - dblp: `<ee>` landing page, then the same invalid DOI link twice. Expects `ee[1]` and `ee[2]`.
  - ORCID: organization[0] is Ringgold-disambiguated; organization[1] (employment) and organization[2] (education) carry the same invalid ROR. external-id[0] is an EID; external-id[1] and [2] are the same invalid DOI in two work-summaries. Expects `organization[1]`, `organization[2]`, `works.external-id[1]` and `works.external-id[2]`.
  - Every element of an earlier ordinal is valid or of a different type. An implementation that counts only failing values, or only DOI-typed values, therefore fails.
  - Each case asserts: exactly the expected (path, code) multiset; every encoded reject differs byte for byte; INVALID_IDENTIFIER equals the number of rejects; ACCEPTED is 1; no index-less `ee`, `works.external-id` or `organization` path remains.
  - I did not observe these tests failing on the old code (production had already changed when I first ran them). The old code emits the index-less paths, so the path assertions would fail on it.
- Finding 2, pipeline level (fixture D, "each repeated invalid value is its own reject line; counters match lines"):
  - normalize/rejects holds exactly 6 retained single-violation lines with the expected indexed paths.
  - dblp.INVALID_IDENTIFIER = 2, orcid.INVALID_IDENTIFIER = 4, written.rejects = 6, and there are 6 lines on disk.
  - The sum of INVALID_IDENTIFIER, INVALID_VALUE and REJECTED counters equals the reject line count.
  - Every record is ACCEPTED.
- Finding 1, optional item 5 (fixture D, "works and mentions of a multi-source work ID sit where the manifest key says"):
  - doi:10.9999/multi comes from dblp, crossref and openalex.
  - For the works and author-mentions datasets, every record's part file equals StablePartition(rendered manifest partitionKey, reducers).
  - The test checks that the fixture discriminates: the work-ID key falls in partition 2 and the source-record keys in partition 0, so the old `work\t<workId>` manifest would fail it.
  - Abstracts are not covered: there are no abstract records in fixture D.

DEFECTS BY OWNER: none open. hadoop-engineer's round 6 makes every new and moved test pass.

ASSUMPTIONS:
- Ordinal semantics follow the work order: `ee[i]` counts all `<ee>` elements in the record; `works.external-id[k]` counts all external-id elements in the document, whatever their type or relationship; `organization[k]` counts all organization elements in the document.
- The ORCID fixture has no external-ids outside works and uses an empty group-level `<common:external-ids/>`. Group-level and non-works external-id counting is therefore not pinned.

RISKS:
- In run 2 the adversarialTests fork was killed (exit 137) while other JVMs were running. With several sbt or Metals JVMs alive, the memory for the 14 LocalJobRunner tests is marginal.
- Fixture D adds about one more full pipeline run. AdversarialPipelineSuite now takes 174.6 s, and run 3 took several minutes in total.

MANUAL ACTION REQUIRED: none.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator reviews this exact pass/fail report, then the code-reviewer re-review of the repair diff.
