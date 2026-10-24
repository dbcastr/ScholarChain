# Phase 04 agent report: hadoop-engineer, round 3, adversarial defect repair (verbatim)

STATUS: BLOCKED-ON
OWNER: hadoop-engineer
WORK ORDER: Phase 04, round 3 (docs/agent-runs/phase-04/prompt.md). Fix the 10 defects in test-report.md "DEFECTS BY OWNER" and my round-2 risk (OpenAlex silently filtered derived records). All fixes are in modules/hadoop/** only. I edited nothing under tests/**, build.sbt or project/**.

**Summary.** All 10 defects and the round-2 risk are fixed, and each fix has feature tests (hadoop went from 53 to 76 tests, all passing). The 9 previously failing unit-level adversarial tests now pass, and so does the pipeline test for defect 1. `sbt check` is still red, for one reason: the fix for defect 1 has to change counts that two other pipeline tests pinned while the bug was present. Those expectations belong to test-engineer, so this is BLOCKED-ON them. Every new value is listed below and was observed in the run output.

## Fixes and policy

1. **HIGH: one source record could emit two works.**
   - The normalize work shuffle key is now `work\t<source>|<sourceRecordId>` (sort key: sha256 of the JSON). Before, it was keyed by work ID.
   - Differing versions of one source record are all quarantined, whatever their work IDs (reason SOURCE_RECORD_VERSIONS_DIFFER, counted as work.CONFLICT). Identical copies are emitted once, as before. This is the same rule K1 already followed, so one source record yields at most one work and mention IDs stay unique.
   - `work.WORK_ID_SHARED_WITHIN_SOURCE` is kept: a new count-only shuffle record `workid\t<workId>` (empty value) feeds it.
   - Abstracts are now keyed by `<source>|<sourceRecordId>` too.
   - Conflict groupKey for works changed from `work\t<workId>|<src>|<srid>` to `work\t<src>|<srid>`.
2. **Self-closing records with attributes.** The record reader now tracks the start tag, honouring quoted attributes, so a start tag closed by `/>` is a COMPLETE record. The end tag is still matched everywhere, so an unbalanced quote cannot swallow later records.
3. **Wrongly typed JSON fields.** Policy, stated in the normalizer docs:
   - **Whole-record reject** for collections that define the team: OpenAlex `authorships` or Crossref `author` that is not an array. Reason WRONG_FIELD_TYPE, counted as SCHEMA_FAILURE. A work without its author list would publish a false team.
   - **Value reject, record kept** for:
     - OpenAlex `publication_year` that is not a whole number below 1e9: WRONG_FIELD_TYPE, or MALFORMED_YEAR for a fractional or huge number.
     - OpenAlex `topics` or `authorships[i].institutions` that is not an array.
     - Crossref dates: wrong type gives WRONG_FIELD_TYPE, a fractional year gives MALFORMED_YEAR. All four date keys are checked, and the year comes from the first well-formed one. `null`, `[]` and `[[null]]` mean "unknown" and are absent, not rejected.
     - New counter `<src>.INVALID_VALUE`.
4. and 5. **Format characters and spacing marks** (policy `text-normalization-v2`):
   - Format characters (Cf) are removed, not treated as separators. ZERO WIDTH SPACE U+200B stays a word break.
   - Spacing combining marks (Mc) are word characters. Non-spacing marks (Mn) are still folded.
6. **Initials.** Blocking initials, `firstInitialEqual` and the `firstNameEqual` length check now use code points (`TextNormalization.firstCodePoint` and `codePointLength`).
7. **Excerpts and messages.** A reject excerpt never ends in half a surrogate pair. Violation messages have unpaired surrogates replaced by U+FFFD.
8. **Entity pre-pass.** It copies CDATA sections and comments verbatim.
9. **Fake records in comments or CDATA at split boundaries** (scanner format `dblp-record-boundary-v2`, documented in the scaladoc).
   - **How it works:** the readers on either side of a split boundary `x` agree on a synchronization point computed only from bytes at and after `x`. Within a window W = maxRecordBytes, any `-->`, `]]>` or record end tag counts as a "poison"; the sync point is the first record start tag found after the last poison. The scanner now also skips CDATA sections at the top level. Each reader looks ahead at most W bytes.
   - **Residual bound:** a record can be read twice or missed only if, at some split boundary x, one of these is still open at x+W (1 MiB in the config):
     - a comment or CDATA section that contains a record start tag, or
     - an OVERSIZE record with a nested record start tag.
   - **Why not exact:** an exact split-local fix is impossible, because a comment that does not close within the bytes a reader may scan looks the same as top-level text.
   - **Test evidence:** the adversarial exactly-once test passes. My test `residual bound: ...` shows the bound exactly: a window of 100 bytes leaks the phantom record, while 200 and 1000 bytes do not.
10. **Full-width homonym suffix.** The suffix is now stripped after NFKD folding, so `homonymSuffix` returns ASCII `0001` for full-width digits too.
11. **Round-2 risk: silently filtered derived records.** A derived Venue, Institution, Topic or WorkAbstract that fails its core contract becomes a reject (DERIVED_CONTRACT_VIOLATION, record kept, counter `<src>.DERIVED_REJECTED`) through `NormalizeSupport.checkDerived`. The same silent filter existed in Crossref (venue, plus an unvalidated abstract) and in dblp (venue); both are fixed. This path cannot be reached from current parser output, so the test drives `checkDerived` directly with an invalid Venue.
12. **Extra, found during verification: arbitrary representative in identifier groups.** When several citations repeat one citation-endpoint ref, the member kept in an identifier group depended on map-task merge order. The sort key is now `<ref>\t<sourceRecordId>`, so the smallest source record ID wins and the choice depends on content only.

FILES CREATED (/home/daniel/Projects/ScholarChain/modules/hadoop/src/test/scala/scholarchain/hadoop/):
- text/UnicodeNormalizationSuite.scala (7 tests)
- dblp/DblpMarkupSuite.scala (8 tests)
- sources/TypedFieldsSuite.scala (7 tests)

FILES MODIFIED (/home/daniel/Projects/ScholarChain/modules/hadoop/src/):
- main/scala/scholarchain/hadoop/dblp/DblpRecordInputFormat.scala (scanner rewrite)
- main/scala/scholarchain/hadoop/dblp/DblpXml.scala
- main/scala/scholarchain/hadoop/dblp/DblpNormalizer.scala
- main/scala/scholarchain/hadoop/text/TextNormalization.scala
- main/scala/scholarchain/hadoop/features/MatchFeatures.scala
- main/scala/scholarchain/hadoop/sources/Normalized.scala
- main/scala/scholarchain/hadoop/sources/JsonFields.scala
- main/scala/scholarchain/hadoop/sources/OpenAlexNormalizer.scala
- main/scala/scholarchain/hadoop/sources/CrossrefNormalizer.scala
- main/scala/scholarchain/hadoop/jobs/NormalizeJob.scala
- main/scala/scholarchain/hadoop/jobs/IdentifierJob.scala
- main/scala/scholarchain/hadoop/mr/JobSupport.scala (counters INVALID_VALUE, DERIVED_REJECTED)
- test/scala/scholarchain/hadoop/pipeline/PipelineIntegrationSuite.scala: the edge fixture gains the KD pair with and without a DOI, and a self-closing `<www .../>`.
- test/scala/scholarchain/hadoop/features/FeaturesAndIdentifiersSuite.scala (+1 test)

COMMANDS RUN:
- `sbt hadoop/Test/compile`, `sbt hadoop/scalafmtAll hadoop/test`, `sbt adversarialTests/test`, `sbt check`.
- The local bounded pipeline, twice per code state, with the SCHOLARCHAIN_* variables as in round 2:
  `sbt "hadoop/runMain scholarchain.hadoop.pipeline.PipelineDriver -D mapreduce.framework.name=local -D fs.defaultFS=file:/// --config modules/hadoop/config/hadoop-local-bounded.yaml --code-version $(git rev-parse HEAD) --attempt 1"`
- sha256 tree diffs between runs, and comparisons against round 2's output.
- Two commands were blocked by guard-dangerous.sh. I did not retry either.
  - An `rm -rf` of non-existent scratchpad folders. I used new folder names instead.
  - An `ls` of the .claude test-marker files. This looks like a false positive for a read-only listing.
- Defects found in my own code while working, and fixed: `StringBuilder.append(text, i, stop)` was auto-tupled (it appended a tuple), and a scanner owned records when `end = 0`.

TEST RESULTS:
`sbt adversarialTests/test` (exit 1, observed):
```
==> X ...AdversarialPipelineSuite.mixed: duplicate and conflicting source records are deduplicated or quarantined ... AdversarialPipelineSuite.scala:506
==> X ...AdversarialPipelineSuite.mixed: one DOI on two dblp works keeps one team basis and records the conflict ... AdversarialPipelineSuite.scala:542
Test run scholarchain.adversarial.hadoop.pipeline.AdversarialPipelineSuite finished: 2 failed, 0 ignored, 11 total 103.131s
Test run scholarchain.adversarial.hadoop.XmlAdversarialSuite finished: 0 failed, 0 ignored, 23 total 0.21s
Test run scholarchain.adversarial.hadoop.UnicodeAdversarialSuite finished: 0 failed, 0 ignored, 15 total 0.038s
Test run scholarchain.adversarial.hadoop.DuplicateIdAdversarialSuite finished: 0 failed, 0 ignored, 8 total 0.018s
Test run scholarchain.adversarial.hadoop.MissingFieldAdversarialSuite finished: 0 failed, 0 ignored, 18 total 0.047s
Test run scholarchain.adversarial.hadoop.ScaleAdversarialSuite finished: 0 failed, 0 ignored, 7 total 0.781s
[error] Failed: Total 82, Failed 2, Errors 0, Passed 80
[error] (adversarialTests / Test / test) sbt.TestsFailedException: Tests unsuccessful
[error] Total time: 106 s (0:01:46.0), completed Oct 22, 2026, 1:48:19 AM
```
`sbt check` (exit 1, observed; markTestRun did not run):
```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
[info] Passed: Total 175, Failed 0, Errors 0, Passed 175
[info] Passed: Total 175, Failed 0, Errors 0, Passed 175
[info] Passed: Total 76, Failed 0, Errors 0, Passed 76
[error] Failed: Total 82, Failed 2, Errors 0, Passed 80
[error] Failed tests:
[error] 	scholarchain.adversarial.hadoop.pipeline.AdversarialPipelineSuite
[error] (adversarialTests / Test / test) sbt.TestsFailedException: Tests unsuccessful
[error] Total time: 198 s (0:03:18.0), completed Oct 22, 2026, 1:51:56 AM
```
- build-engineer's wiring is live: the LocalJobRunner pipeline suite now runs inside `sbt check` (11 tests, 9 pass).
- Defect 1's own test ("two versions of one dblp key that differ in DOI are not both emitted") passes.

**The 2 failing tests: their expectations are stale.** Each pins counts that included the defect-1 duplicate KD works. Observed values (counters from the run log; the rest read from the run's /tmp/adv-mixed-out* output tree):

| Expectation | Was | Now |
|---|---|---|
| work.CONFLICT (line 506) | 2 | 3 (K1, W902 and now KD) |
| normalize/conflicts records (line 513) | 4 | 6 (groupKeys `work\tdblp\|journals/adv/KD` ×2 added) |
| ws.size | 10 | 8 |
| teams INPUT_RECORDS (line 542) | 10 | 8 |
| teams TEAMS | 7 | 5 |
| teams SINGLE_AUTHOR_TEAM | 6 | 4 |

Unchanged: work.DUPLICATE 1, WORK_ID_SHARED_WITHIN_SOURCE 2, conflict reason/disposition, SKIPPED_NON_TEAM_SOURCE 2, teams CONFLICT 1, EMITTED_PAIR 1. I also checked the assertions after line 542 against the output; all still hold: the teams conflict, the G1 pair, identifiers DUPLICATE/CONFLICT 1/1, and the `doi:10.9999/shared` members.

VALIDATION RESULTS:
- **Determinism (final code):** two runs gave runId `run-2f15d20492105a9b58ae28d0238c8d3cafc1b7db0c125cf592a23d9d78782dac`, 74 files each, `diff` IDENTICAL. The checksum-list sha256 was `f59696a53d90a52a2a0dacd632eab7c3656d976b5c4a5a42a13e0642a27ae448` for both. The earlier code state (before item 12) was also identical across its two runs.
- **Run ID differs from round 2** because the run ID hashes the resolved config, which includes the output-root string (r2-out vs r3b-out).
- **Changes against round 2's samples output** (run IDs masked):
  - All five counter reports are identical, and so are all pipeline stats.
  - Every exported dataset has an identical record set, except identifiers/groups. There, 14 of 23 groups changed only the citation-endpoint representative's `sourceRecordId` and `provenance.sourceRecordIds` (item 12). Membership and counts are unchanged.
  - The works and mentions part files hold the same records but are partitioned differently (works per part 13/11/8/10 became 13/6/9/14), because the work shuffle key changed.
  - run-manifest.json now names `text-normalization-v2`.
  - Normalization v2 changed no sample name, key or ID.
- **PipelineIntegrationSuite:** the samples test's frozen counters are unchanged. Edge-fixture values changed on purpose because I added records:

  | Value | Was | Now |
  |---|---|---|
  | dblp.INPUT_RECORDS | 68 | 71 |
  | work.CONFLICT | 1 | 2 |
  | conflicts | 2 | 4 |
  | rejects | TRUNCATED | TRUNCATED, UNSUPPORTED_RECORD_TYPE (the www record) |

  New assertions: WORK_ID_SHARED_WITHIN_SOURCE 2, written.works 64, mention IDs unique.

COUNTERS AND REJECTS (samples, run-2f15d204...):

| Stage | Counters |
|---|---|
| normalize | dblp INPUT 30 / ACCEPTED 21 / REJECTED 9 (UNSUPPORTED_RECORD 6, MISSING_REQUIRED_FIELD 3), INVALID_IDENTIFIER 1 |
| | openalex 19/19 |
| | crossref 11/11 |
| | orcid 7 / ACCEPTED 5 / REJECTED 2 |
| | opencitations 134/134, INVALID_IDENTIFIER 2 |
| | venue.DUPLICATE 30, institution.DUPLICATE 5, topic.DUPLICATE 1 |
| | written: works 42, mentions 85, venues 12, institutions 12, topics 32, profiles 7, citations 134, rejects 14 |
| identifiers | INPUT 183, GROUPS 23, SINGLETON_KEY 477, REPEATED_MEMBER 387 |
| blocking | INPUT 42, BLOCKS 102, SINGLETON_BLOCK 47, CANDIDATE_DRAFTS 163, EXACT_ID_PAIR_SKIPPED 27 |
| candidates | INPUT 163, DUPLICATE 77, MATCH_CANDIDATES 86 |
| teams | INPUT 42, TEAMS 21, AUTHORSHIPS 47, EMITTED_PAIR 92, LARGE_AUTHOR_TEAM 1, SINGLE_AUTHOR_TEAM 12, SKIPPED_NON_TEAM_SOURCE 21 |

- No INVALID_VALUE or DERIVED_REJECTED counts on the samples.
- Maximum team size 12, largest pair expansion 66 (both `doi:10.5555/scholarchain-synthetic.0004`).
- Largest blocking group 7 (`R|ilsa|v`); largest exact-ID group 6.

OUTPUT PATHS (all under /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/):
- Final run: r3b-out/run=run-2f15d20492105a9b58ae28d0238c8d3cafc1b7db0c125cf592a23d9d78782dac/snapshot=crossref-2026-10-21_dblp-2026-10-03_openalex-2026-10-14_opencitations-2026-09-08_orcid-2025-10-20/
- Twin run (moved aside): r3b-run1/ (same relative path)
- Checksum lists: r3b-run1.sha, r3b-run2.sha
- Logs: r3-check-final.log, r3-adv-final.log, r3b-run1.log, r3b-run2.log
- Before item 12: r3-run1/ and r3-out/ (identical to each other)

ASSUMPTIONS:
- Quarantining every version of a source record that has differing versions (rather than picking one) follows the existing K1 rule. The work order's "at most one work" allows zero.
- dblp record elements do not nest. Comments and CDATA sections longer than maxRecordBytes are not expected in dblp releases.
- The `blocking-v1` and `match-features-v1` version strings are kept. Only keys that used to hold lone surrogates change, so I did not bump them. Bumping them would also mean changing the YAML config strings that the adversarial suite pins.

RISKS:
- The residual of item 9 (bound above) is not detectable by a split-local reader. gzip dblp input is read whole and is not affected.
- Each uncompressed split reader now looks ahead up to maxRecordBytes (1 MiB) past its boundary. That is under 1% extra I/O at 128 MB splits.
- The tree is dirty and HEAD is f212c958, so the round-1 caveat about run IDs still applies.

MANUAL ACTION REQUIRED: none from the human now. The orchestrator routes the stale expectations to test-engineer.

BLOCKED-ON OWNER: test-engineer
BLOCKED-ON EVIDENCE: tests/adversarial/src/test/scala-hadoop/scholarchain/adversarial/hadoop/pipeline/AdversarialPipelineSuite.scala pins pre-fix counts:
- line 506: work.CONFLICT 2 → 3
- line 513: conflicts.size 4 → 6
- the line after it: ws.size 10 → 8
- lines 530-541: teams INPUT_RECORDS 10 → 8, TEAMS 7 → 5, SINGLE_AUTHOR_TEAM 6 → 4

These changes follow directly from defect 1 (KD is quarantined as one source record). All are observed values. `sbt check` passes everything else (core 175+175, hadoop 76, adversarial 80/82).

NEXT GATE: test-engineer updates the two stale expectations, then `sbt check` is rerun. After that: code-reviewer reviews the modules/hadoop diff (scanner sync design, NormalizeJob key change, typed-field policy), then an EMR sample run through infra-engineer and deploy-engineer, then human ratification.
