# Phase 04 test report: test-engineer, round 1 (verbatim)

STATUS: FAILED. The adversarial tests are written and run. `sbt check` fails because 9 of the new tests expose production defects. One more defect shows up only in the LocalJobRunner suite, which can't join `sbt check` until build-engineer wires it into the build (see BLOCKED-ON).
OWNER: test-engineer
WORK ORDER: Phase 04 test gate (docs/agent-runs/phase-04/prompt.md). Adversarial XML, Unicode, missing-field, duplicate-ID, common-name and giant-team cases against the real modules/hadoop code paths. I read agent-report.md, agent-report-02.md, agent-report-domain.md and repair-01.md. I edited nothing outside tests/**.

FILES CREATED (all under /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/):
- `scala/scholarchain/adversarial/hadoop/Adv.scala`: shared fixtures. It checks that every reject encodes through the core validator and round-trips as a core RejectRecord, and that every record is either accepted or rejected (`assertAccountedFor`).
- `scala/scholarchain/adversarial/hadoop/XmlAdversarialSuite.scala`: 23 tests.
- `scala/scholarchain/adversarial/hadoop/UnicodeAdversarialSuite.scala`: 15 tests.
- `scala/scholarchain/adversarial/hadoop/MissingFieldAdversarialSuite.scala`: 18 tests.
- `scala/scholarchain/adversarial/hadoop/DuplicateIdAdversarialSuite.scala`: 8 tests.
- `scala/scholarchain/adversarial/hadoop/ScaleAdversarialSuite.scala`: 7 tests.
- `scala-hadoop/scholarchain/adversarial/hadoop/pipeline/AdversarialPipelineSuite.scala`: 11 tests that run all five real MapReduce jobs on LocalJobRunner. Not yet compiled by the build (see BLOCKED-ON).

FILES MODIFIED: none.

COMMANDS RUN:
- `sbt adversarialTests/testOnly ...` for each suite, while developing.
- `sbt "show adversarialTests/Test/fork" "export adversarialTests/Test/fullClasspath"`.
  - Result: fork=false, and no hadoop-client jars on the classpath (hadoop's `Provided` dependencies don't propagate through `dependsOn`).
- A one-off session-only run (no build file edited): `sbt 'set adversarialTests/libraryDependencies ++= Seq(hadoop-client-api, hadoop-client-runtime, slf4j-simple % Test)' 'set adversarialTests/Test/fork := true' 'set adversarialTests/Test/javaOptions ++= (hadoop/Test/javaOptions).value' 'set adversarialTests/Test/unmanagedSourceDirectories += .../src/test/scala-hadoop' adversarialTests/scalafmtAll adversarialTests/scalafmtCheckAll 'adversarialTests/testOnly scholarchain.adversarial.hadoop.pipeline.*'`
- `sbt check`.

TEST RESULTS (`sbt check`, exit 1, output observed):
```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
[info] Passed: Total 175, Failed 0, Errors 0, Passed 175      (core, Scala 3)
[info] Passed: Total 175, Failed 0, Errors 0, Passed 175      (core2_12)
[info] Passed: Total 53, Failed 0, Errors 0, Passed 53        (hadoop)
[error] Failed: Total 71, Failed 9, Errors 0, Passed 62       (adversarialTests)
[error] (adversarialTests / Test / test) sbt.TestsFailedException: Tests unsuccessful
[error] Total time: 87 s (0:01:27.0), completed Oct 22, 2026, 12:59:43 AM
```
- Formatting, policy and compile all passed. Ignored: 0 everywhere.
- The alias stopped at `test`, so `contractTests/test` and `markTestRun` did not run. `.claude/.last-test-run` is unchanged (00:31:54); `.last-test-attempt` was touched at 00:58:09.
- adversarialTests by suite: Xml 23 (20 pass / 3 fail), Unicode 15 (10/5), MissingField 18 (17/1), DuplicateId 8 (8/0), Scale 7 (7/0).
- LocalJobRunner suite (session-only settings, not part of `sbt check`): 11 total, 10 passed, 1 failed, 0 ignored, 103.9 s.

**The 9 tests that block `sbt check`** (each fails because production behaviour is wrong, not because the test is):
1. Xml: "CDATA and comments are opaque to the entity pre-pass (a literal & in CDATA is legal)"
2. Xml: "a fake record inside a comment or CDATA is never read, wherever the split falls"
3. Xml: "a self-closing record with attributes does not swallow the records after it"
4. Unicode: "spacing combining marks (Indic vowel signs) do not split a name into extra tokens"
5. Unicode: "zero-width and soft-hyphen characters inside a word do not split the word"
6. Unicode: "blocking initials are whole code points, never a lone surrogate"
7. Unicode: "a reject excerpt cut at maxExcerptChars never splits a surrogate pair"
8. Unicode: "a full-width dblp homonym suffix is not left behind as a surname token"
9. MissingField: "OpenAlex/Crossref: wrongly typed fields are reported, not silently treated as absent"

VALIDATION RESULTS:
- scalafmtCheckAll passes on all 7 files, including the unwired tree under the session-only setting.
- Sources are ASCII only; every special character is a `\uXXXX` escape so reviewers can see invisible characters.
- XXE canary files never reached any output, in unit tests or in the whole pipeline run tree.
- The sbt JUnit XML reporter crashes (MalformedInputException) when a failure message contains a lone surrogate. My messages are escaped, so this did not happen in the final runs.

COVERAGE BY REQUIREMENT:
- **XML** (all pass unless listed under defects):
  - Unclosed and mismatched tags, bare `&`, unquoted attributes, a DOCTYPE inside a record.
  - `&amp;`, decimal and hex references, and all 96 DTD Latin-1 entities decode to the same text.
  - Undefined, case-variant and non-Latin-1 entities give UNKNOWN_ENTITY.
  - `&#0;`, `&#xD800;`, `&#x110000;`, an overlong entity name and a missing `;` give MALFORMED_XML.
  - XXE through SYSTEM, PUBLIC and parameter entities in the DTD; XXE through an ORCID internal subset; DOCTYPE path traversal or URL is refused.
  - Billion laughs: the DTD is refused, the ORCID parse finishes in under 10 s with MALFORMED_XML, and nothing is expanded.
  - DTD entities that try to inject markup become text.
  - CDATA and comments in fields; look-alike tags (`<articles>`, `<article-like>`, `<ARTICLE>`, `&lt;article&gt;`); an end tag inside a comment.
  - Every two-way split boundary on a file with entities, CDATA and multi-byte text.
  - A UTF-8 BOM; a truncated tail (TRUNCATED, exact rawLength); a record of exactly maxRecordBytes is COMPLETE and one byte more is OVERSIZE.
  - Pipeline: forced 4 KiB splits read 1105/1105 records, including a 50 KB record that spans about 12 splits.
- **Unicode:**
  - NFC and NFD give identical normalized names, keys and works, and the raw name is preserved; Zalgo text; ligatures, math letters and full-width letters fold.
  - Homoglyphs (Cyrillic а and е, Greek Ο in a DOI) are not folded and get distinct keys. This is current policy; see RISKS.
  - Bidi and BOM characters at token edges, Arabic names, RLO spoofing.
  - Emoji-only names become a CONTRACT_VIOLATION reject; supplementary-plane letters; references to surrogate code points are rejected.
  - Full-width and Arabic-Indic year digits give MALFORMED_YEAR; a full-width ORCID or DOI gives a value reject with the record kept.
- **Missing fields:**
  - dblp: no authors, no year or an empty year, no title or a blank title, editors only, missing, empty, blank or malformed key, an empty author element, year out of window or malformed.
  - OpenAlex works, authors, institutions, sources and topics: missing, null, wrong-kind or blank ids and names; malformed JSON; a nameless authorship; absent optional fields.
  - Crossref: missing, null or invalid DOI; missing or empty title; a nameless author; an impossible year.
  - ORCID: missing, empty or bad-checksum iD; missing or blank name; an empty or truncated file.
  - OpenCitations: missing or blank OCI, missing endpoints, malformed JSON, an endpoint whose only identifier is invalid.
  - Each case pins the reason code and the exact counter map.
- **Duplicate IDs:**
  - DOI case, resolver, display and percent-encoded variants collapse; non-variants stay distinct.
  - Two DOI variants in one record give one DOI and no reject; two different DOIs give MULTIPLE_DOIS with doi=None.
  - One DOI across dblp, OpenAlex and Crossref gives one work ID and one ID key.
  - One ORCID on different names gives one group (3 members, no conflict) and orcidEqual=1.
  - Lowercase `x` and bad checksums give INVALID_ORCID.
  - Pipeline: work.DUPLICATE 1, work.CONFLICT 2 (4 quarantined conflict records), WORK_ID_SHARED_WITHIN_SOURCE 2, teams CONFLICT 1 (one basis, one pair), identifiers DUPLICATE 1 / CONFLICT 1 with conflictTypes [dblp].
  - Every source has INPUT = ACCEPTED + REJECTED. There are 15 rejects, all valid core RejectRecords, with exact reason codes.
- **Common names** (pipeline): a block of exactly 50 is expanded (2 blocks × 1225 drafts, merged into 1225 candidates, DUPLICATE 1225). Blocks of 51 and 1000 give OVERSIZE_BLOCK 4, OVERSIZE_BLOCK_MEMBERS 2102 and 20 samples each, with no candidates from them. Spelling variants share R|wang|w; homonymSuffixConflict works.
- **Giant teams:**
  - pairCount checked against Python-computed values up to Int.MaxValue (n=65537 gives a result above Int.MaxValue; no overflow).
  - A 1000-author paper parsed from XML expands to 499,500 distinct canonical pairs; 1500 authors are expanded lazily.
  - Pipeline: 2 authors give 1 pair; 100 (the limit) give 4950; 101 and 1000 give OVERSIZE_AUTHOR_TEAM 2 and PAIRS_NOT_EXPANDED 504,550. Team-size buckets and statistics are exact.
- **Determinism:** default splits vs 4 KiB splits give byte-identical part files and the same run ID.

DEFECTS BY OWNER (all hadoop-engineer; paths under modules/hadoop/src/main/scala/scholarchain/hadoop/):
1. **HIGH**, pipeline test "mixed: two versions of one dblp key that differ in DOI are not both emitted".
   - Input: dblp key journals/adv/KD twice, once with `<ee>https://doi.org/10.9999/kd</ee>` and once without.
   - Expected: the two versions are detected as one source record (quarantined, or a conflict).
   - Actual: both works are emitted (doi:10.9999/kd and dblp:journals/adv/KD). `mention:dblp:journals/adv/KD#1` appears twice in mentions and twice in authorships, under different work IDs, so a stable ID collides.
   - Cause: conflict detection is grouped by work ID (jobs/NormalizeJob.scala:131). The identifiers job folds both into one member, so it does not notice either.
2. **MEDIUM-HIGH**, test #3.
   - Input: `<www key="homepages/adv/E1" mdate="2020-01-01"/>` followed by two valid articles.
   - Expected: 3 COMPLETE records.
   - Actual: one TRUNCATED record that swallows everything after it, up to maxRecordBytes (1 MiB in config). The records inside it get no reject of their own.
   - Cause: a self-closing tag is only recognised when `/` immediately follows the tag name (dblp/DblpRecordInputFormat.scala:236).
3. **MEDIUM**, test #9. Wrongly typed fields are treated as absent with no reject:
   - OpenAlex `"publication_year":"2020"` and `2020.5` give year None.
   - OpenAlex `authorships` as an object gives 0 authors.
   - Crossref `date-parts:[["2020"]]` gives year None.
   - Crossref `author` as an object gives 0 authors.
   - Locations: sources/JsonFields.scala:14,21; OpenAlexNormalizer.scala:239,312; CrossrefNormalizer.scala:71,87.
4. **MEDIUM**, test #5.
   - Input: "Hans Mül&shy;ler", where `&shy;` is declared by the dblp DTD (U+00AD), and the same name with U+200D, U+200C or U+2060 inside the word.
   - Expected: "hans muller".
   - Actual: "hans mul ler" or "hans mu ller", so the block key is wrong (R|ler|h).
   - Cause: format characters become token separators (text/TextNormalization.scala:28,34,75-78).
5. **MEDIUM**, test #4.
   - Input: Devanagari "अमित कुमार".
   - Expected: 2 tokens.
   - Actual: 4 tokens ("अम त कम र"). Spacing combining marks (category Mc) become separators (same file and lines).
6. **MEDIUM-LOW**, test #6.
   - Input: "𠮷 Lee" and "𠮟 Lee".
   - Expected: keys R|lee|𠮷 and R|lee|𠮟.
   - Actual: R|lee|\ud842 for both. The key holds a lone surrogate and two different initials share one block; `firstInitialEqual` has the same bug.
   - Cause: `take(1)` takes one UTF-16 unit instead of one code point (features/MatchFeatures.scala:108,156).
7. **LOW**, test #7. A reject excerpt cut at 2000 UTF-16 units can end in a lone high surrogate (sources/Normalized.scala:90).
8. **LOW**, test #1.
   - Input: `<![CDATA[Fast & Loose &uuml;]]><!-- &undeclared; -->`, which is well-formed XML.
   - Expected: accepted, with the CDATA text kept literally.
   - Actual: MALFORMED_XML reject, because the entity pre-pass does not skip CDATA or comments (dblp/DblpXml.scala:115-121).
9. **LOW**, test #2. A fake `<article>` inside a comment (the documented risk) or inside CDATA (new) is read as a record when a split boundary falls inside it.
   - Phantom reads happen at byte offsets 248-252 (comment case) and 97+ (CDATA case).
   - This breaks the "exactly once wherever splits fall" promise (dblp/DblpRecordInputFormat.scala:191-203).
10. **LOW**, test #8. "Wei Wang ００００１" normalizes to "wei wang 0001" (surname "0001"), because the homonym suffix is stripped before NFKD folding (text/TextNormalization.scala:75-77).

ASSUMPTIONS:
- Not folding homoglyphs (Cyrillic, Greek) is accepted policy; I wrote tests that pin current behaviour, not failing tests.
- A ZERO WIDTH SPACE (U+200B) inside a word may legitimately split it, so it is excluded from defect #4.
- The bounded-run config values (maxBlockSize 50, maxPairExpansionTeamSize 100, largeTeamThreshold 10) apply to the pipeline fixtures.

RISKS:
- The core RejectRecord validator (domain-engineer) accepts unpaired surrogates in rawExcerpt; Hadoop Text would replace them when writing. I observed this but have no failing test against core.
- A DTD with very long entity values could multiply record size after expansion, because maxRecordBytes bounds raw bytes only. Not tested; the DTD is treated as semi-trusted config.
- Wiring the pipeline suite adds about 105 s to `sbt check`.

MANUAL ACTION REQUIRED: the human decides whether `sbt check` may stay red until hadoop-engineer fixes defects 2-10, or whether to keep the failing tests as the repair target. I did not disable or ignore any test.

BLOCKED-ON OWNER: build-engineer (wiring the LocalJobRunner tree). hadoop-engineer owns all 10 defect fixes.
BLOCKED-ON EVIDENCE: adversarialTests needs, in Test scope:
- hadoop-client-api and hadoop-client-runtime at Versions.hadoop, and slf4j-simple at Versions.slf4jHadoop;
- `Test / fork := true`;
- `Test / javaOptions ++= jvm17Opens ++ simpleLoggerOpts ++ Seq("-Xmx2g")`;
- `Test / unmanagedSourceDirectories += baseDirectory.value / "src" / "test" / "scala-hadoop"`;
- checkBuildPolicy accepting these.

The exact session-only commands that ran it are in the COMMANDS RUN entry and in the suite's scaladoc.

NEXT GATE: the orchestrator reviews this pass/fail report. Defects 1-10 go to hadoop-engineer (and the RISKS note on the core validator to domain-engineer), the wiring goes to build-engineer, and `sbt check` is rerun after the repairs.
