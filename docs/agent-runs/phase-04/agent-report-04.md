# Phase 04 agent report: hadoop-engineer, round 4, test-report-02 defects 1-3 (verbatim)

This round stopped partway through because of an API usage limit, then resumed and finished. The report below is its final hand-back.

STATUS: BLOCKED-ON
OWNER: hadoop-engineer
WORK ORDER: Phase 04 round 4, test-report-02 defects 1-3 (modules/hadoop/** only), plus checking hadoop against core's new MALFORMED_UNICODE rule.

All three defects are fixed and each has feature tests. The 4 adversarial tests that round 2 reported as failing now pass. `sbt check` still fails on one test, and it fails because of the defect-3 fix. MissingFieldAdversarialSuite.scala:439 (`assert(rs.exists(x => x.reasonCode == "IDENTIFIER_CONFLICT" && x.recordRetained))`) requires the output that defect 3 forbids: a reject marked "record retained" on a record that was wholly rejected. TypedFieldPolicyAdversarialSuite ("a whole-record reject never comes with 'record retained' rejects") and work-order item 3 require the opposite, so no implementation can pass both. I did not work around it.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/test/scala/scholarchain/hadoop/sources/RejectPolicyRound4Suite.scala (8 tests)
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/test/scala/scholarchain/hadoop/dblp/DblpRound4Suite.scala (4 tests)

FILES MODIFIED (all under /home/daniel/Projects/ScholarChain/modules/hadoop/src/main/scala/scholarchain/hadoop/):
- dblp/DblpRecordInputFormat.scala: `SyncView.feed` and the class scaladoc (defect 1).
- sources/JsonFields.scala: new `TypedFields` accessors (str, obj, arr, objs, strs). They report a value of the wrong JSON type at its path instead of returning None.
- sources/Normalized.scala:
  - New `RejectCollector` (folding policy `reject-folding-v1`).
  - `SourceInput.reject` now makes every string well-formed (details under defect 4).
  - New `isWellFormed` and `MalformedText`.
- sources/OpenAlexNormalizer.scala, sources/CrossrefNormalizer.scala, sources/OpenCitationsNormalizer.scala: typed reads everywhere, rejects go through the collector, scaladoc updated.
- dblp/DblpNormalizer.scala, sources/OrcidNormalizer.scala: rejects go through the collector. They had the same defect-3 pattern: value rejects plus CONTRACT_VIOLATION, and DBLP's INVALID_WORK_ID dropped held value rejects.
- dblp/DblpXml.scala: a DTD character reference to a surrogate, a value above U+10FFFF, or one too long to parse is now an unsupported entity. Before, it put an unpaired surrogate into the text, or threw.

**Defect 1 (scanner):**
- After L, a comment or CDATA section that the sync view entered itself now ends only at its own terminator (`-->` or `]]>`). The terminator must also lie wholly after the opener, as the reader's `skipThrough` requires, so `<!-->` does not close a comment. Every poison still moves L, whatever the state, so L is unchanged.
- The scaladoc now states the bound exactly. A record can be read twice or missed only if one of these is open at x+W:
  - any comment or CDATA section, whatever it contains;
  - a record that contains a nested record start tag.
- This drops the old "contains a record start tag" qualifier for comments and CDATA. A comment that is open at L and contains `<![CDATA[` can mislead the view, then a later `]]>` can release it inside another comment. One assumption is stated: an OVERSIZE cut does not fall inside a comment or CDATA section.
- Mutation check: with the old "every poison resets to top level" rule put back, 2 of the 4 DblpRound4Suite tests fail. The file was restored afterwards.

**Defect 2 (typed fields), audit of every `str`/`strs`/`arr`/`path` call on a present field.** A wrongly typed value now becomes WRONG_FIELD_TYPE at its path, counted as INVALID_VALUE.
- OpenAlex works:
  - doi, title, display_name, type, ids (not an object), primary_location and its source (id, display_name, type, issn[i]).
  - Each authorship: a non-object is reported and read as empty, so author positions are never renumbered. Its author object, raw_author_name, author.display_name/orcid/id, institutions[i] (and their id/ror/display_name), affiliations[i].institution_ids[j], raw_affiliation_strings[i].
  - topics[i].id and topics[i].display_name.
  - abstract_inverted_index: not an object, or positions that are not whole numbers, gives one reject and no abstract.
- OpenAlex authors: orcid, last_known_institutions[i].id, affiliations[i].institution.id, the name-variant arrays.
- OpenAlex sources and topics: type, issn, description.
- Crossref: title[i], container-title, type, abstract, each author (non-object reported), given/family/name/ORCID, affiliation[i].name.
- OpenCitations: creation, timespan.
- Values that used to be dropped silently are now value rejects:
  - INVALID_VENUE_ID: a source ID that does not normalize.
  - INVALID_INSTITUTION_ID: an invalid ID in affiliations or last_known_institutions.
  - INVALID_COUNTRY_CODE (INVALID_VALUE): a country code that is not 2 uppercase letters.
  - INVALID_FLAG (INVALID_VALUE): journal_sc or author_sc other than yes/no. These used to read as `false`.
- Key fields (OpenAlex `id`, Crossref `DOI`, `oci`, `citing`, `cited`) were already whole-record rejects. Their message now names the JSON kind, for example "DOI is a number where a string is required".
- A wrongly typed DOI leaves the work on its `openalex:W…` ID, but now with a reject. This matches the existing INVALID_DOI policy.

**Defect 3: I chose folding.**
- A wholly rejected record gives exactly one reject, with recordRetained=false and the record's own violations first.
- The held value violations follow, in the order they were found, keeping their own path and code.
- Only REJECTED plus the reason counter are counted.
- A retained record still writes each value reject on its own, with its counter.
- Applied in all five normalizers.

**Defect 4 (unpaired surrogates under core's MALFORMED_UNICODE rule):**
- Every reject is built by `SourceInput.reject`. It now:
  - replaces unpaired surrogates in violation paths with U+FFFD (paths can quote JSON object keys, for example `ids.<key>`), as it already did for messages and now also for the excerpt;
  - withholds a source record ID that contains one: it is set to None and a `sourceRecordId` MALFORMED_TEXT violation is added. An identifier is never altered.
- An OCI containing one is MISSING_KEY.
- Accepted records containing one fail core validation and become CONTRACT_VIOLATION rejects.
- Tested with JSON-escaped lone surrogates in an ids key, a title, an ORCID, an OCI and an endpoint. Every reject validates and round-trips byte-exact through UTF-8.
- The bounded-run output (all JSON part files): 792 records, 0 strings with unpaired surrogates.

COMMANDS RUN:
- `sbt hadoop/Test/compile`, then `sbt hadoop/testOnly …` and `adversarialTests/testOnly …` while developing.
- The mutation check described under defect 1.
- `sbt hadoop/scalafmtAll hadoop/Test/scalafmtAll`
- `sbt -batch check`. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/check-r4.log
- `sbt contractTests/test`, run separately.
- Two local bounded runs: `hadoop/runMain scholarchain.hadoop.pipeline.PipelineDriver --config modules/hadoop/config/hadoop-local-bounded.yaml --code-version f212c958cd5be743a5edc89829c559f6ac0b8555 --attempt 1`, with the input root set to datasets/samples and the DTD directory set to the test-resources dtd directory.
- My first two run attempts failed with "code version must be a 40-hex Git SHA" because I passed a non-SHA string. They are not counted.

TEST RESULTS: `sbt check` exited 1. Exact output:
```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
[info] Passed: Total 184, Failed 0, Errors 0, Passed 184
[info] Passed: Total 184, Failed 0, Errors 0, Passed 184
==> X scholarchain.adversarial.hadoop.MissingFieldAdversarialSuite.OpenCitations: an endpoint whose only identifier is invalid is rejected, not emptied 0.024s munit.FailException: tests/adversarial/src/test/scala/scholarchain/adversarial/hadoop/MissingFieldAdversarialSuite.scala:439
[info] Passed: Total 88, Failed 0, Errors 0, Passed 88
[error] Failed: Total 103, Failed 1, Errors 0, Passed 102
[error] Failed tests:
[error] 	scholarchain.adversarial.hadoop.MissingFieldAdversarialSuite
[error] (adversarialTests / Test / test) sbt.TestsFailedException: Tests unsuccessful
[error] Total time: 247 s (0:04:07.0), completed Oct 22, 2026, 5:32:12 AM
```
- core 184/0/0 twice; hadoop 88/0/0 (76 before, plus 12 new); adversarialTests 102 of 103 pass.
- ScannerSync 6/6 and TypedFieldPolicy 10/10 now pass, and AdversarialPipelineSuite passes.
- contractTests was not reached inside check. Run separately: `[info] Passed: Total 3, Failed 0, Errors 0, Passed 3`.
- markTestRun did not run, so `.last-test-run` is unchanged.

VALIDATION RESULTS:
- **Determinism:** the two bounded runs (out-c and out-d) produced the same 69 output files after masking the run ID and output root. The run IDs and configHash differ only because the config includes the output-root string, the same as in round 3.
- **Compared with round 3's samples output (r3b-out):** all five counter reports are byte-identical, and all 13 datasets have identical record sets. The samples counters and stats did not change.

COUNTERS AND REJECTS (samples, unchanged):

| Stage | Counters |
|---|---|
| normalize | dblp INPUT 30 / ACCEPTED 21 / REJECTED 9 (UNSUPPORTED_RECORD 6, MISSING_REQUIRED_FIELD 3), INVALID_IDENTIFIER 1 |
| | openalex 19/19; crossref 11/11 |
| | orcid 7 / ACCEPTED 5 / REJECTED 2 |
| | opencitations 134/134, INVALID_IDENTIFIER 2 |
| | written rejects 14; no INVALID_VALUE |
| identifiers, blocking, candidates, teams | identical to round 3 |

- Stats: maxTeamSize 12 and largestPairExpansion 66 (both doi:10.5555/scholarchain-synthetic.0004), largestBlock 7 (R|ilsa|v), largestIdGroup 6.

OUTPUT PATHS (under /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/r4/):
- out-c/run=run-29276b5b6a884dd134aa7c5699e711f5e5e3e95d047fad0dfc34eaf5546c0b58/snapshot=crossref-2026-10-21_dblp-2026-10-03_openalex-2026-10-14_opencitations-2026-09-08_orcid-2025-10-20/
- out-d/run=run-8c66b49e104bb5a6d5de833e456a5825130a669899617afaac43a2dbef483682/ (same snapshot directory)
- Logs: run-c.log and run-d.log. Masked checksum lists: cn.sums and dn.sums.

ASSUMPTIONS:
- An empty or blank JSON string means absent. JSON null and null array elements also mean absent.
- A non-object authorship or Crossref author is read as empty, so its nameless mention makes the whole work fail its contract. The type report is folded into that reject.
- Normalizer version strings stay `*-normalize-v1`, as in round 3.

RISKS:
- Producer versions were not bumped even though reject shapes and some value rejects changed. The reviewer may want v2.
- Two kinds of path change in rejects:
  - Path indices now count the position in the source array, including nulls.
  - An OpenAlex institution-entity path is now `ror` instead of `.ror`.

MANUAL ACTION REQUIRED: the human or orchestrator decides the conflict between MissingFieldAdversarialSuite.scala:439 and test-report-02 defect 3 / TypedFieldPolicyAdversarialSuite. My recommendation is to change line 439 to require that the single whole-record reject contains a violation with path `citing` and code IDENTIFIER_CONFLICT. RejectPolicyRound4Suite already checks exactly that.

BLOCKED-ON OWNER: test-engineer (tests/adversarial)

BLOCKED-ON EVIDENCE: input `{"oci":"1-2","citing":"doi:not-a-doi","cited":"omid:br/2"}` now produces exactly one reject: CONTRACT_VIOLATION, recordRetained=false, with violations including (`citing`, IDENTIFIER_CONFLICT). Counters are opencitations.REJECTED 1 and SCHEMA_FAILURE 1. Line 439 requires a separate recordRetained=true IDENTIFIER_CONFLICT reject, which item 3 forbids. Every other test passes.

NEXT GATE: test-engineer updates line 439, then `sbt check` is rerun and must reach contractTests; then code review.
