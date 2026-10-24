# Phase 04 test report: test-engineer, round 3 (verbatim)

I've resolved the contradiction in favour of folding. `sbt check` still exits 1 and does not reach contractTests, because one new adversarial test exposes a hadoop-engineer defect.

STATUS: FAILED

OWNER: test-engineer

WORK ORDER: Phase 04 test gate, round 3 (docs/agent-runs/phase-04/prompt.md):
- resolve the conflict between MissingFieldAdversarialSuite.scala:439 and TypedFieldPolicyAdversarialSuite / test-report-02 defect 3;
- review hadoop round 4 (agent-report-04.md) against my tests and add adversarial cases for:
  - folding in all five normalizers
  - the corrected scanner bound
  - the typed-field audit list
  - INVALID_VENUE_ID, INVALID_INSTITUTION_ID, INVALID_COUNTRY_CODE, INVALID_FLAG
  - surrogate handling in SourceInput.reject under MALFORMED_UNICODE
I edited nothing outside tests/**.

CONTRADICTION RESOLUTION: I agree with folding (reject-folding-v1).
- The old line 439 required a recordRetained=true reject for a record that was wholly rejected. That is the shape defect 3 forbids, so the old line was the inconsistent test.
- MissingFieldAdversarialSuite "OpenCitations: an endpoint whose only identifier is invalid is rejected, not emptied" now requires, for input {"oci":"1-2","citing":"doi:not-a-doi","cited":"omid:br/2"}:
  - exactly one reject: (CONTRACT_VIOLATION, recordRetained=false, sourceRecordId Some("1-2"));
  - one folded violation (citing, IDENTIFIER_CONFLICT), placed after the record's own violations, whose message quotes "not-a-doi";
  - counters exactly opencitations.REJECTED 1 and SCHEMA_FAILURE 1 (no INVALID_IDENTIFIER).
- So the policy is stated in one place for every suite, Adv.assertAccountedFor (used by all adversarial normalizer suites) now enforces folding everywhere. A rejected record must have:
  - exactly one reject, and no recordRetained=true reject;
  - no other emission;
  - exactly 2 counter increments (REJECTED plus its reason counter).
  The TypedFieldPolicy scaladoc now states the folding rule.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/hadoop/RejectFoldingAdversarialSuite.scala (8 tests)
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/hadoop/TypedFieldAuditAdversarialSuite.scala (9 tests)
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/hadoop/MalformedUnicodeAdversarialSuite.scala (8 tests)

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/hadoop/MissingFieldAdversarialSuite.scala (the test at line 439, as above)
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/hadoop/Adv.scala (assertAccountedFor enforces folding)
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/hadoop/TypedFieldPolicyAdversarialSuite.scala (scaladoc only)
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/hadoop/ScannerSyncAdversarialSuite.scala
  - scaladoc now states the corrected bound;
  - new Layout.spanAt helper;
  - 2 new tests.

COMMANDS RUN:
- sbt adversarialTests/testOnly for each new or changed suite while developing.
- Three mutation checks, each reverted from a scratchpad backup:
  - reversed the expected fold order: the folding test fails;
  - renamed one audit path: the audit test fails;
  - dropped top-level comment spans from the residual region: the generated scanner test fails.
- sbt adversarialTests/scalafmtAll contractTests/scalafmtAll
- sbt -batch check. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/check-r3.log
- sbt -batch contractTests/test, run separately. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/contract-r3.log

TEST RESULTS:
`sbt check` exited 1. Observed output:
```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
[info] Passed: Total 184, Failed 0, Errors 0, Passed 184
[info] Passed: Total 184, Failed 0, Errors 0, Passed 184
==> X scholarchain.adversarial.hadoop.MalformedUnicodeAdversarialSuite.an emitted work never references an abstract that was rejected instead of emitted ... MalformedUnicodeAdversarialSuite.scala:284
[info] Passed: Total 88, Failed 0, Errors 0, Passed 88
[error] Failed: Total 130, Failed 1, Errors 0, Passed 129
[error] 	scholarchain.adversarial.hadoop.MalformedUnicodeAdversarialSuite
[error] (adversarialTests / Test / test) sbt.TestsFailedException: Tests unsuccessful
[error] Total time: 554 s (0:09:14.0)
```
- Formatting, build policy and Test/compile: success.
- Results by project (passed / failed / ignored):

| Project | Passed | Failed | Ignored |
|---|---|---|---|
| core | 184 | 0 | 0 |
| core2_12 | 184 | 0 | 0 |
| hadoop | 88 | 0 | 0 |
| adversarialTests | 129 | 1 | 0 |

- adversarialTests is 130 total: 103 before, plus 27 new.
- adversarialTests by suite (passed/total):
  - Pipeline 12/12
  - Xml 23/23
  - Unicode 19/19
  - DuplicateId 8/8
  - MissingField 18/18 (line 439 now passes)
  - Scale 7/7
  - TypedFieldPolicy 10/10
  - ScannerSync 8/8
  - RejectFolding 8/8
  - TypedFieldAudit 9/9
  - MalformedUnicode 7/8
- contractTests: not reached inside check. Run separately: "Passed: Total 3, Failed 0, Errors 0, Passed 3", exit 0.
- markTestRun did not run, so .claude/.last-test-run was not updated.

VALIDATION RESULTS:
- Folding policy: holds in all five normalizers and all five OpenAlex entity kinds.
- Corrected scanner bound: holds as written.
  - On 80 seeded generated files, 42 have split mismatches (5,242 boundaries). All of them lie inside the stated residual region.
  - The generated files plant `<![CDATA[`, `]]>` and fake records inside comments; `-->`, `<!--` and fake records inside CDATA; `<!-->` and `<!--->`; and comments and CDATA inside records.
- Typed-field audit: every listed field is reported at its exact path, and JSON null is silently absent. The fields covered:
  - 34 OpenAlex work fields;
  - 10 author-entity fields, plus institution, source and topic fields;
  - 11 Crossref fields;
  - 4 OpenCitations fields.
- No string with an unpaired surrogate reached any output.

COVERAGE BY REQUIREMENT:
- Folding (RejectFoldingAdversarialSuite): each case is paired with a retained control. The control has one reject per held violation, all retained, with exact counters. The folded case has:
  - one reject, recordRetained=false, own violations first;
  - the held (path, code) list in found order;
  - no held violation written twice;
  - counters REJECTED plus the reason counter only.
- Cases per normalizer:
  - dblp: CONTRACT_VIOLATION, folding ee INVALID_DOI then author[0].orcid INVALID_ORCID.
  - OpenAlex works:
    - CONTRACT_VIOLATION;
    - MISSING_TITLE (title of the wrong type);
    - authorships not an array;
    - a non-object authorship.
  - OpenAlex authors: MISSING_NAME and CONTRACT_VIOLATION.
  - OpenAlex institutions: INVALID_ROR and INVALID_COUNTRY_CODE folded into MISSING_NAME.
  - OpenAlex sources and topics: wrong types folded into MISSING_NAME.
  - Crossref: CONTRACT_VIOLATION, and MISSING_TITLE for both "T" and [5].
  - ORCID: INVALID_DOI folded into CONTRACT_VIOLATION.
  - OpenCitations:
    - IDENTIFIER_CONFLICT, INVALID_FLAG and WRONG_FIELD_TYPE folded into CONTRACT_VIOLATION;
    - a numeric endpoint becomes MISSING_ENDPOINT with the fold.
- Scanner bound: the generated test above, plus a hand-made case: a comment holding `<![CDATA[` and fake records, closed before x+W, never leaks.
- Typed-field audit: for each field, the wrong kind gives exactly one WRONG_FIELD_TYPE at its path, the record is retained, and INVALID_VALUE is 1; null gives no reject. The value is really absent afterwards:
  - a numeric DOI gives a work ID that is not doi:;
  - a bad venue id leaves no venue and no venue reference;
  - a numeric ORCID becomes None;
  - a bad country code keeps the institution without a country;
  - a non-object author keeps its position and raw name.
- New value rejects:
  - INVALID_FLAG: 9 bad spellings are never read as false; blank is absent; padded "  " is trimmed.
  - INVALID_COUNTRY_CODE: tested with us, Us, USA, U, U1, ÜS, full-width US, and "U S"; " GB " is accepted.
  - INVALID_VENUE_ID: 5 bad IDs; no Venue is emitted and the work has no venueId or venueName.
  - INVALID_INSTITUTION_ID: tested in institutions[0].id, affiliations institution_ids, last_known_institutions and affiliations.institution.id; the invalid ID never reaches mentions or profiles.
- Surrogates:
  - Each of 4 poisons (lone high, lone low, reversed pair, trailing high) was planted as a JSON \u escape into every string leaf and every object key of:
    - an OpenAlex work (more than 100 inputs);
    - an OpenAlex author;
    - a Crossref work;
    - an OpenCitations record.
    Every emission encodes as a valid core record and survives UTF-8 byte-exactly. Every record is accounted for.
  - ORCID: character references to surrogates are rejected validly.
  - An OCI with a surrogate is MISSING_KEY with no source record ID.
  - SourceInput.reject:
    - paths, messages and the excerpt are repaired with U+FFFD;
    - a bad source record ID is withheld (None plus a sourceRecordId MALFORMED_TEXT violation);
    - well-formed supplementary characters are unchanged;
    - the excerpt never splits a surrogate pair;
    - the reject round-trips through encode and decode.

DEFECTS BY OWNER:
1. hadoop-engineer, LOW-MEDIUM. MalformedUnicodeAdversarialSuite: "an emitted work never references an abstract that was rejected instead of emitted".
   - Inputs:
     - Crossref {"DOI":"10.1234/c","title":["T"],"abstract":"<p>Hello \ud83e world</p>"}
     - OpenAlex works {"id":"W1","title":"T","abstract_inverted_index":{"Hello":[0],"\ud83e":[1]}}
   - Expected: core says WorkRecord.abstractTextRef, when set, is the content hash of the work's WorkAbstract.text. If the abstract is rejected, no emitted work may point at it.
   - Actual: the work is accepted and emitted with abstractTextRef set:
     - Crossref: doi:10.1234/c, sha256:4683f96c05bb…
     - OpenAlex: openalex:W1, sha256:efaf8a30ffb3…
     The WorkAbstract is not emitted. Instead there is a DERIVED_CONTRACT_VIOLATION reject at abstract.WorkAbstract.4 or abstract_inverted_index.WorkAbstract.4 (MALFORMED_UNICODE). The reference dangles, and its hash comes from text UTF-8 cannot represent.
   - Cause: abstractTextRef = abs.map(_.contentHash) is set on the WorkRecord before the abstract passes c.keep:
     - CrossrefNormalizer.scala:222 vs :234
     - OpenAlexNormalizer.scala:419 vs :436
   - This became reachable with domain round 2's MALFORMED_UNICODE rule. Before it, the abstract was emitted and silently corrupted on write.
   - How to fix is the owner's choice, for example: check the abstract first and clear abstractTextRef when it is rejected.

ASSUMPTIONS:
- I read the scaladoc's "a record that contains a nested record-element start tag" literally. A record whose inner comment or CDATA holds a fake start tag therefore counts as residual. I also count every comment and CDATA span, at top level or inside a record, as residual.
- Generated records are shorter than W, so the OVERSIZE-cut assumption is not exercised by the generator. The existing OVERSIZE test covers that.
- I pinned held-violation order to the documented "order they were found", for example dblp ee before author ORCIDs.

RISKS:
- Not tested as failing because no normalizer can reach it: if the source record ID is ill-formed, RejectCollector.reject repeats the sourceRecordId MALFORMED_TEXT violation. Each held reject already carries one, and SourceInput.reject adds another. All current source record IDs are validated or normalized first.
- INVALID_INSTITUTION_ID for affiliations institution_ids uses the path "authorships[0].affiliations[0].institution_ids" without the element index. Two bad IDs give identical paths. The same applies to dblp "ee" and ORCID "works.external-id".
- OpenAlex ids.doi and ids.openalex are always skipped. A record with ids.doi but no top-level doi loses the DOI without a reject. Real OpenAlex records always have both, so this is not reported as a defect.
- sbt check now takes about 9 minutes, up from about 4. Most of the increase is AdversarialPipelineSuite, which took 419 s this run against 144 s in round 2, which I attribute to CPU contention from the parallel suites. The generated scanner test alone takes 3 s, or 32 s under contention.
- Producer versions are still *-normalize-v1 even though reject shapes changed (hadoop's own risk; I agree it needs review).

MANUAL ACTION REQUIRED: The human decides whether sbt check stays red until defect 1 is fixed. I disabled or ignored no test. contractTests passes when run separately (3/3).

BLOCKED-ON OWNER: hadoop-engineer (defect 1).

BLOCKED-ON EVIDENCE: the 1 failing adversarial test above, with its inputs, expected and actual behaviour, and cause lines. All other projects pass.

NEXT GATE: the orchestrator reviews this exact pass/fail report and routes defect 1 to hadoop-engineer. Then sbt check is rerun; it must pass adversarialTests to reach contractTests and markTestRun. Then code review.
