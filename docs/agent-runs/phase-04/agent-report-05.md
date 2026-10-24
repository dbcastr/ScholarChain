# Phase 04 agent report: hadoop-engineer, round 5, derived-reference repair (verbatim)

STATUS: COMPLETE
OWNER: hadoop-engineer
WORK ORDER: Phase 04, round 5 (docs/agent-runs/phase-04/prompt.md). This round covered three things: (1) test-report-03 defect 1, where a work kept its reference to a derived entity that had been rejected; (2) adding the element index to reject paths for array elements; (3) no producer or normalizer version bump. I changed files only under modules/hadoop/**.

Summary: the work no longer points at a rejected abstract, venue, institution or topic. `sbt check` exited 0, including all 130 adversarial tests, contractTests and markTestRun. Two paths named in item 2 are pinned by tests in tests/** and still have no index; they need test-engineer.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/test/scala/scholarchain/hadoop/sources/DerivedReferenceSuite.scala (7 feature tests)

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/main/scala/scholarchain/hadoop/sources/Normalized.scala: new `NormalizeSupport.passes[A: Validator](a): Boolean`. It checks a derived entity's contract without holding a reject.
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/main/scala/scholarchain/hadoop/sources/JsonFields.scala: new `TypedFields.strsAt`, which returns each string with its element path `at.name[i]`. `strs` now calls it, so its behaviour is unchanged.
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/main/scala/scholarchain/hadoop/sources/CrossrefNormalizer.scala: `abstractTextRef` and `venueId` are set only when the derived WorkAbstract or Venue passes its contract. `venueName` stays, because it is the source's own text. Scaladoc updated.
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/main/scala/scholarchain/hadoop/sources/OpenAlexNormalizer.scala:
  - `venueId` and `venueName` come only from a Venue that passes. Both fields come from the Venue, which matches the INVALID_VENUE_ID behaviour.
  - A mention's `institutionIds` keeps only derived Institutions that pass, plus `affiliations[].institution_ids`.
  - `topicIds` keeps nameless topic IDs (unchanged) plus named Topics that pass.
  - `abstractTextRef` is set only when the WorkAbstract passes.
  - Derived-reject paths now use the source element path instead of a flattened or filtered index (details under RISKS).
  - INVALID_INSTITUTION_ID for `institution_ids` now carries the element index. Scaladoc updated.
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/main/scala/scholarchain/hadoop/dblp/DblpNormalizer.scala: `venueId` is set only when the derived Venue passes. Scaladoc updated.
- /home/daniel/Projects/ScholarChain/modules/hadoop/src/test/scala/scholarchain/hadoop/sources/RejectPolicyRound4Suite.scala: my own expectation changed to `authorships[0].affiliations[0].institution_ids[1]`.

Design note: before building the work, each derived entity is checked with `passes`, and the work references only the ones that pass. The DERIVED_CONTRACT_VIOLATION reject is still produced by `c.keep`, and only after the work passes its own validation, exactly as before. So whole-record rejects and their folded violation lists are unchanged.

AUDIT OF DERIVED REFERENCES:

| Normalizer | Reference | Before | Now |
|---|---|---|---|
| Crossref | abstractTextRef to WorkAbstract | dangling (the defect) | fixed |
| Crossref | venueId to Venue | could dangle in principle (needs a malformed venue name, which also rejects the work) | fixed |
| OpenAlex works | abstractTextRef | dangling (the defect) | fixed |
| OpenAlex works | venueId/venueName to Venue | dangling, reachable (a lone surrogate in `primary_location.source.type` or `issn`) | fixed |
| OpenAlex works | mention institutionIds to Institution | dangling, reachable (a malformed institution `display_name`) | fixed |
| OpenAlex works | topicIds to Topic | dangling, reachable (a malformed topic `display_name`) | fixed |
| dblp | venueId to Venue | could dangle in principle; XML cannot carry lone surrogates | fixed, no test (unreachable from XML) |
| ORCID, OpenCitations, OpenAlex author/institution/source/topic entities | – | no derived entities | nothing to fix |

ITEM 2, INDEX-LESS PATHS:
- Changed: OpenAlex `authorships[i].affiliations[j].institution_ids` is now `...institution_ids[k]`. The only test in tests/** that checks it is TypedFieldAuditAdversarialSuite.scala:378, and it uses `startsWith`, so the indexed path is compatible.
- Not changed, because tests/** pins them. Please route to test-engineer:
  - dblp `"ee"` (INVALID_DOI), pinned at tests/adversarial/src/test/scala/scholarchain/adversarial/hadoop/RejectFoldingAdversarialSuite.scala:112 as `("ee", "INVALID_DOI")`.
  - ORCID `"works.external-id"` (INVALID_DOI), pinned at the same file, line 321, as `("works.external-id", "INVALID_DOI")`.
  - If test-engineer moves both pins to indexed forms (for example `ee[1]` and `works.external-id[0]`), I can change the paths in a later round.
- Not changed and not pinned: ORCID `"organization"` (INVALID_ROR). The ROR list is built from the ROR-disambiguated organizations only, so an index there would not match the element's position in the source document. I left it alone.
- dblp `"ee"` MULTIPLE_DOIS is a violation about the whole array, so it correctly has no index.

COMMANDS RUN:
- `sbt -batch "hadoop/testOnly scholarchain.hadoop.sources.DerivedReferenceSuite scholarchain.hadoop.sources.RejectPolicyRound4Suite"`: 15/15 passed.
- Mutation check: I temporarily removed the fixes (abstract reference, venue, institution and topic filtering, and the element path), ran DerivedReferenceSuite, and all 7 tests failed. I then restored the files from a scratchpad backup and checked by grep that the fixes were back.
- Two local bounded runs (a, b) of `sbt -batch "hadoop/runMain scholarchain.hadoop.pipeline.PipelineDriver --config modules/hadoop/config/hadoop-local-bounded.yaml --code-version <HEAD sha> --attempt 1"`. Inputs: SCHOLARCHAIN_HADOOP_INPUT_ROOT=datasets/samples and SCHOLARCHAIN_DBLP_DTD_DIR set to the test-resources dtd directory. Both exited 0.
- First `sbt -batch check`: exit 1, at the scalafmtCheck step before compiling or testing ("scalafmt: 4 files must be formatted (modules/hadoop)").
- `sbt -batch hadoop/scalafmtAll`: reformatted 4 files.
- `sbt -batch check` again: exit 0. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/check-r5.log
- Formatting changed source after runs a and b, so I did two more bounded runs (c, d) on the final code. Both exited 0.

TEST RESULTS: final `sbt check` exited 0. Exact filtered output:
```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
[info] Passed: Total 184, Failed 0, Errors 0, Passed 184
[info] Passed: Total 184, Failed 0, Errors 0, Passed 184
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130
[info] Passed: Total 95, Failed 0, Errors 0, Passed 95
[success] Total time: 636 s (0:10:36.0), completed Oct 22, 2026, 6:18:15 AM
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[success] Total time: 1 s, completed Oct 22, 2026, 6:18:15 AM
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
```

| Project | Passed / total | Notes |
|---|---|---|
| core | 184/184 | |
| core2_12 | 184/184 | |
| adversarialTests | 130/130 | includes MalformedUnicodeAdversarialSuite:284, which now passes |
| hadoop | 95/95 | 88 before, plus 7 new |
| contractTests | 3/3 | |

markTestRun ran.

VALIDATION RESULTS:
- Determinism: runs c and d produced identical masked checksums for all 74 output files. The masking replaces the run ID, the output root and configHash. Runs a and b were also identical to each other.
- Sample results are unchanged from round 4. Every masked output file of run c matches round 4's out-c. All five counter reports (normalize, identifiers, blocking, candidates, teams) are byte-identical to round 4. The samples contain no rejected derived entities, so this was expected.
- Feature tests in DerivedReferenceSuite:
  1. Crossref: a rejected abstract leaves `abstractTextRef` None; an emitted abstract is referenced by its hash.
  2. OpenAlex: the same check for the abstract.
  3. OpenAlex: a rejected Venue leaves the work with no venueId and no venueName.
  4. OpenAlex: a rejected Institution is removed from the mention, unless an affiliation references it on its own.
  5. OpenAlex: a rejected Topic is not in topicIds, a nameless topic ID still is, and the reject path is `topics[2]`.
  6. All four kinds at once: every reference on the work points to an emitted entity.
  7. Two bad `institution_ids` give the distinct paths `[0]` and `[2]`.
  Each test also checks exact counters (ACCEPTED plus DERIVED_REJECTED, or INVALID_IDENTIFIER).

COUNTERS AND REJECTS (samples, identical to round 4):
- normalize:
  - dblp: INPUT 30, ACCEPTED 21, REJECTED 9 (UNSUPPORTED_RECORD 6, MISSING_REQUIRED_FIELD 3), INVALID_IDENTIFIER 1
  - openalex: 19 in, 19 accepted
  - crossref: 11 in, 11 accepted
  - orcid: INPUT 7, ACCEPTED 5, REJECTED 2 (MISSING_REQUIRED_FIELD 1, UNSUPPORTED_RECORD 1)
  - opencitations: 134 in, 134 accepted, INVALID_IDENTIFIER 2
  - DUPLICATE: venue 30, institution 5, topic 1
  - written: works 42, mentions 85, venues 12, institutions 12, topics 32, profiles 7, citations 134, rejects 14
- Stats: maxTeamSize 12 and largestPairExpansion 66 (both doi:10.5555/scholarchain-synthetic.0004); largestBlock 7 (R|ilsa|v); largestIdGroup 6 (orcid:0000-0000-0000-001X).

OUTPUT PATHS (under /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5bb50156-aaea-4c05-9e87-d6b8415aa9a8/scratchpad/r5/):
- out-c/run=run-5ead4dd37ebb7d8d69b854775b0512ffe927877f4d94b062da1e3a03ffd15c40/snapshot=crossref-2026-10-21_dblp-2026-10-03_openalex-2026-10-14_opencitations-2026-09-08_orcid-2025-10-20/
- out-d/run=run-ad289e658b78da07be5ef829b3b29b0a5f67101284ec5ac659f96807dd78392f/ (same snapshot directory)
- Earlier runs out-a and out-b; logs run-a.log through run-d.log; masked checksums a.sums, b.sums, c.sums, d.sums, r4c2.sums

ASSUMPTIONS:
- An ID referenced on its own, with no derived entity built from that reference, stays on the work as before: an `affiliations[].institution_ids` element, or a topic with no display name. Only references whose entity was derived from this record and then rejected are removed.
- Crossref and dblp keep `venueName` when the Venue is rejected, because there `venueName` is the source text and is already kept when no venueId can be derived. OpenAlex removes both fields, because both come from the Venue.
- The derived-entity rejects that cause a reference to be removed already exist (DERIVED_CONTRACT_VIOLATION, record retained, DERIVED_REJECTED). No extra reject or counter is added for the removal.

RISKS:
- Derived-reject paths changed. They were not pinned by any test in tests/**.
  - OpenAlex derived Institution: was `institutions[k]` (k flattened across all authorships), now `authorships[i].institutions[j]`.
  - OpenAlex derived Topic: was `topics[k]` (k counted among named topics only), now `topics[<source index>]`.
  - The old paths could name the wrong element.
- A topic with a blank-after-trim display name counts as nameless, so its ID is kept. A topic whose display name contains a lone surrogate is rejected, so its ID is removed. This follows the rule above, but a reviewer may want to look at it.
- Producer and normalizer versions are still `*-normalize-v1`, as instructed. Output content changes only for inputs with rejected derived entities. code-reviewer will rule on the version bump.
- `sbt check` takes about 10.5 minutes, mostly adversarialTests.

MANUAL ACTION REQUIRED: route the two pinned index-less paths to test-engineer if the indexed forms are wanted: dblp `ee` (RejectFoldingAdversarialSuite.scala:112) and ORCID `works.external-id` (RejectFoldingAdversarialSuite.scala:321).

BLOCKED-ON OWNER: none

BLOCKED-ON EVIDENCE: none

NEXT GATE: test-engineer re-runs the adversarial gate (and moves the two pinned paths if the orchestrator routes them); code-reviewer reviews, including the version-bump ruling; deterministic output checks are done (local runs c and d are identical).
