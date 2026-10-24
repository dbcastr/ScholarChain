# Phase 04 test report: test-engineer, round 2 (verbatim)

STATUS: FAILED. I verified all six stale counts by hand, updated them, and the pipeline suite now passes 12/12. `sbt check` still exits 1 because 4 new adversarial tests expose 3 hadoop-engineer defects. A fourth defect, owned by domain-engineer, shows up in a new contract test that I ran separately, because `sbt check` stops before it reaches contractTests.

OWNER: test-engineer

WORK ORDER: Phase 04 test gate, round 2 (docs/agent-runs/phase-04/prompt.md):
1. Verify the stale pipeline counts by hand.
2. Fix them and the suite scaladoc.
3. Add adversarial cases for hadoop-engineer's round-3 policies.
4. Test the core RejectRecord surrogate risk.

I edited nothing outside tests/**.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/hadoop/ScannerSyncAdversarialSuite.scala (6 tests)
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/hadoop/TypedFieldPolicyAdversarialSuite.scala (10 tests)
- /home/daniel/Projects/ScholarChain/tests/contracts/src/test/scala/scholarchain/contracts/core/RejectRecordUnicodeContractSuite.scala (3 tests)

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala-hadoop/scholarchain/adversarial/hadoop/pipeline/AdversarialPipelineSuite.scala
  - Scaladoc: "NOT YET WIRED" replaced with the wired state and how to run the suite alone.
  - Stale counts updated, each with a comment naming the records behind it.
  - Stronger assertions: conflicts grouped per groupKey, KD absent from works, and the exact set of 8 emitted works.
  - New test: "identifiers: a repeated citation endpoint is represented by its smallest OCI, always". It runs the pipeline twice, with the input file contents swapped between the runs.
- /home/daniel/Projects/ScholarChain/tests/adversarial/src/test/scala/scholarchain/adversarial/hadoop/UnicodeAdversarialSuite.scala
  - Scaladoc now says `text-normalization-v2`.
  - 4 new tests: supplementary-plane Cf removal, U+200B still a word break, Cf-only names and titles rejected, Cf inside a homonym suffix.

COMMANDS RUN:
- `sbt adversarialTests/testOnly ...` for ScannerSync, TypedFieldPolicy and Unicode while developing.
- `sbt contractTests/test`.
- `sbt adversarialTests/scalafmtAll contractTests/scalafmtAll` (test trees only).
- `sbt -batch check`. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/check-r2.log

TEST RESULTS:
`sbt check` exited 1. Observed output:
```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
[info] Passed: Total 175, Failed 0, Errors 0, Passed 175
[info] Passed: Total 175, Failed 0, Errors 0, Passed 175
[info] Passed: Total 76, Failed 0, Errors 0, Passed 76
[error] Failed: Total 103, Failed 4, Errors 0, Passed 99
[error] Failed tests:
[error] 	scholarchain.adversarial.hadoop.TypedFieldPolicyAdversarialSuite
[error] 	scholarchain.adversarial.hadoop.ScannerSyncAdversarialSuite
[error] (adversarialTests / Test / test) sbt.TestsFailedException: Tests unsuccessful
[error] Total time: 235 s (0:03:55.0), completed Oct 22, 2026, 2:10:40 AM
```
- Formatting, build policy and compile all passed.
- core 175/0/0, core2_12 175/0/0, hadoop 76/0/0 (passed/failed/ignored).
- adversarialTests: 103 total, 99 passed, 4 failed, 0 ignored.

| Suite | Total | Passed | Failed |
|---|---|---|---|
| AdversarialPipelineSuite | 12 | 12 | 0 |
| Xml | 23 | 23 | 0 |
| Unicode | 19 | 19 | 0 |
| DuplicateId | 8 | 8 | 0 |
| MissingField | 18 | 18 | 0 |
| Scale | 7 | 7 | 0 |
| TypedFieldPolicy | 10 | 8 | 2 |
| ScannerSync | 6 | 4 | 2 |

- contractTests/test did not run inside check because the alias stops at `test`. I ran it separately: 3 total, 1 passed, 2 failed, 0 ignored.
- markTestRun did not run, so `.claude/.last-test-run` is unchanged (00:31:54). `.last-test-attempt` was touched at 02:06:25.

VALIDATION RESULTS: I checked each claimed value against the fixture by hand. All six match the fix's semantics and the observed run.
- **work.CONFLICT 2→3:** one per source record whose versions differ. That is K1 (titles differ), KD (one version has a DOI) and openalex W902.
- **conflicts.size 4→6:** two quarantined versions each for K1, KD and W902. The groupKeys are now pinned.
- **ws.size 10→8:** dblp accepts 11 records. K1×2 and KD×2 are quarantined and SAME's duplicate is collapsed, which leaves G1, G2, N1, SAME, O1 and O2. Add W901 and crossref 10.9999/cr1 for 8.
- **teams INPUT_RECORDS 10→8:** the 8 works.
- **TEAMS 7→5:** of the 6 dblp works, G1 and G2 share doi:10.9999/shared and form one team. SKIPPED_NON_TEAM_SOURCE stays at 2 (W901 and the crossref work).
- **SINGLE_AUTHOR_TEAM 6→4:** N1, SAME, O1 and O2. Before the fix, KD's two versions added 2 teams and 2 single-author teams.
- **Unchanged:** identifiers DUPLICATE/CONFLICT stay 1/1. KD's two versions shared one ref, so they never formed a group.

COVERAGE BY REQUIREMENT:
- **Typed-field policy:**
  - Every non-array kind of OpenAlex `authorships` and Crossref `author` (object, string, number, boolean) gives exactly one whole-record WRONG_FIELD_TYPE reject with the SCHEMA_FAILURE counter. These pass.
  - `null` and `[]` collections are treated as absent. These pass.
  - Every wrong type and shape of `publication_year` is one retained reject with INVALID_VALUE, and `2020.0` is accepted. These pass.
  - `topics` and `institutions` of the wrong kind are value rejects. These pass.
  - Every Crossref date key is checked, the year comes from the first well-formed one, and `null`, `[]`, `[[null]]` and `[[]]` are absent. These pass.
  - Huge years never wrap to 2020. These pass.
  - Two tests FAIL (defects 2 and 3 below).
- **Scanner sync:**
  - Exactly once at every split when the file is smaller than W. Passes.
  - An OVERSIZE record with a nested tag leaks only inside its documented region. Passes.
  - Self-closing records (quoted `>` and `/>`, spaces, newlines) are exact at every split. Passes.
  - An unbalanced quote fabricates nothing and loses nothing without a reject. Passes.
  - Two tests FAIL (defect 1 below).
- **Cf and U+200B:** all 4 new tests pass. Tag characters (supplementary-plane Cf) are removed whole. U+200B splits words even next to a removed Cf. Names or titles made only of format characters are rejected, not accepted as empty. Cf inside "00‍01" does not hide the homonym suffix, and the raw name keeps it.
- **Identifier representative:**
  - Passes. The member kept is OCI "10-1": it wins in byte order, where numeric order would pick "9-1".
  - Swapping which map task holds which citation gives identical members and provenance.
  - Counters: GROUPS 1, SINGLETON_KEY 4, REPEATED_MEMBER 4.

DEFECTS BY OWNER:
1. **hadoop-engineer, LOW.** ScannerSyncAdversarialSuite: "a closed comment that starts after x + W is never read as records" and "well-formed input with W < file: leaks only inside the documented residual region".
   - Input (maxRecordBytes 256): article M1 with the legal text `a --> b` in its title, then `<!--<article key="journals/adv/PHANTOM-M">...</article><www key="homepages/adv/PHANTOM-W"/>-->`, then M2.
   - Expected: no phantom record. The comment spans [326, 526), so it opens after x+W and is outside the stated residual bound.
   - Actual: at boundaries 1..70, the reader for [x, end) returns `<www key="homepages/adv/PHANTOM-W"/>` at offset 487. The larger fixture fails at boundaries 246..310 the same way.
   - Cause: in step 2 of sync(x) (DblpRecordInputFormat.scala, `SyncView.feed`), the scan correctly enters a comment that opened after L. But the fake `</article>` inside that comment counts as a poison and resets the state to top-level, so the next fake start tag becomes sync(x).
   - The scaladoc's residual bound ("open at x+W") is therefore not true as written. The fix belongs to the owner. One option: after L, only `-->` or `]]>` ends a comment or CDATA the view itself entered.
   - In production (W = 1 MiB) this needs a comment or CDATA holding a record end tag and then a start tag, which dblp does not contain.
2. **hadoop-engineer, MEDIUM.** TypedFieldPolicyAdversarialSuite: "wrongly typed DOI and ORCID values are reported, not silently treated as absent".
   - Inputs: OpenAlex `"doi":101`, OpenAlex `"doi":["https://doi.org/10.1234/x"]`, OpenAlex `authorships[0].author.orcid: 18250097`, Crossref `author[0].ORCID: {...}`.
   - Expected: a reject at that path. Both normalizers' scaladoc says "a present value is never treated as absent without a reject".
   - Actual: no reject, and the value is silently dropped. The work ID becomes `openalex:W7` / `openalex:W8` instead of a DOI ID, and the ORCID becomes None. That silently changes a stable ID and loses an exact-ID join key.
   - Cause: `JsonFields.str` returns None for any non-string value (OpenAlexNormalizer.scala:235 and 292, CrossrefNormalizer.scala:172).
3. **hadoop-engineer, LOW-MEDIUM.** TypedFieldPolicyAdversarialSuite: "a whole-record reject never comes with 'record retained' rejects for the same record".
   - Inputs:
     - OpenAlex `publication_year:"2020"` plus a nameless authorship.
     - OpenAlex `doi:"not-a-doi"` plus a nameless authorship.
     - Crossref `date-parts:[["2020"]]` plus a nameless author.
   - Expected: (works 0, whole rejects 1, retained rejects 0).
   - Actual: (0, 1, 1) for each. A reject marked recordRetained=true is written for a record that was not retained, and INVALID_VALUE or INVALID_IDENTIFIER counts a value that was never written.
   - Cause: `c.collected ++ contractReject` (OpenAlexNormalizer.scala:376) and `collect(valueRejects.result()) ++ rejected` (CrossrefNormalizer.scala:232). The INVALID_DOI case already behaved this way before round 3; the typed-field fix extends it to more fields.
4. **domain-engineer, LOW** (this was the round-1 RISK). RejectRecordUnicodeContractSuite, 2 failing tests.
   - Input: a RejectRecord with an unpaired surrogate in `rawExcerpt` (`"<title>cut \ud83e"`, `"\udd16 tail"`, `"x\udd16\ud83ey"`) or in a violation message.
   - Expected: `CoreJson.encode` either refuses the record or writes it so that it survives a UTF-8 round trip unchanged.
   - Actual: encode accepts it, and after a UTF-8 write the surrogate becomes `?` (for example `<title>cut ?`). The decoded record is valid but not equal to the original.
   - The control case (a correctly paired emoji) passes. Hadoop's own output is now guarded by its excerpt and message fixes; the gap is in the core contract.

ASSUMPTIONS:
- "Smallest sourceRecordId" means the byte order of the shuffle sort key, as IdentifierJob documents. The test pins byte order on purpose ("10-1" wins over "9-1").
- An unbalanced quote in a start tag is malformed input. I only require that nothing is fabricated or silently lost, not a particular recovery.
- A ZERO WIDTH SPACE before a homonym suffix ("Wang​0001") leaves "0001" as a token. I treated that as consistent with the stated policy ("a space and four digits"), not as a defect.

RISKS:
- `sbt check` now takes about 4 minutes. The pipeline suite takes 144 s, up from 104 s, because of the two runs for the identifier-representative test.
- Fixing defect 2 for DOIs adds reject rows, and may change work IDs only where the source has a malformed DOI field.

MANUAL ACTION REQUIRED: the human decides whether `sbt check` stays red until defects 1-4 are fixed, or whether defect 1 (only reachable with comments after the prolog, which dblp does not contain) is accepted as a documented residual with a corrected scaladoc bound. I disabled or ignored no test.

BLOCKED-ON OWNER: hadoop-engineer (defects 1-3), domain-engineer (defect 4).

BLOCKED-ON EVIDENCE: the 4 failing adversarialTests and the 2 failing contractTests listed above, with the inputs and expected and actual values given there.

NEXT GATE: the orchestrator reviews this exact pass/fail report and routes defects 1-3 to hadoop-engineer and defect 4 to domain-engineer. Then `sbt check` is rerun; contractTests only runs inside it once adversarialTests is green.
