# Phase 04 agent report: domain-engineer, round 2, RejectRecord surrogate repair (verbatim)

This ran at the same time as hadoop-engineer round 4.

STATUS: COMPLETE (my item, defect 4, is fixed. `sbt check` still exits 1, but only because of 4 adversarial failures that belong to hadoop-engineer, test-report-02 items 1-3.)
OWNER: domain-engineer
WORK ORDER: Phase 04 repair, docs/agent-runs/phase-04/test-report-02.md, DEFECTS BY OWNER item 4 (RejectRecordUnicodeContractSuite).

CONTRACT RULE CHOSEN: option (a), applied to every core record.
- **Rule:** every String at any depth of every core record must be well-formed Unicode, meaning it contains no unpaired UTF-16 surrogate. "Any depth" covers top-level fields, Option contents, Vector elements, Map keys and values, and nested records.
- **Violation:** a malformed string is rejected with a new violation code, `MALFORMED_UNICODE`.
- **Where it is enforced:** in `Checks.structure`, so `Checks.record` gets it too. It runs right after the null scan and, like a null, it stops the record-specific checks. As a result, no other violation message can quote malformed text.
- **Message:** the violation message gives only the position, never the text: `unpaired UTF-16 surrogate at index <i>; text must be well-formed Unicode`.
- **Path format:** paths use the same `Prefix.index` form as NullScan, e.g. `RejectRecord.10` for rawExcerpt and `RejectRecord.8[0].2` for violations[0].message. Map entries are reported as `path{key}[i]` and `path[i]`, where i is the entry's position with keys sorted by IdOrdering. That makes the paths the same on Scala 3 and 2.12.
- **Effect on encode and decode:** `CoreJson.encode` refuses such a record (Left Invalid). `CoreJson.decode` also rejects JSON whose `\uD83E`-style escape decodes to a lone surrogate.
- **Why not option (b):** UTF-8 cannot represent a lone surrogate, and a lossless escape would only work for consumers that never re-encode the text.

AFFECTED RECORDS AND FIELDS: all 26 core validators route through `Checks.structure` or `Checks.record` (I checked each one by grep), so all of them are covered:
- **Records:** AuthorMention, WorkRecord, CanonicalResearcher, AuthorshipRecord, PublicationTeam, CoauthorPairCandidate, Venue, Institution, Topic, RejectRecord, ResearcherProfileEvidence, CitationLink, WorkAbstract, ExactIdGroup, MatchCandidate, CoauthorEdge, ResearcherMetrics, MatchDecision, GraphNode, GraphEdge, EvidenceItem, EvidenceBundle, QueryPlan, AnswerClaim, AnswerResponse, RunManifest.
- **Fields:** every String-typed field in each record, including nested ones (e.g. Provenance, AuthorMention inside WorkRecord.authors, RejectViolation, AnswerClaim inside AnswerResponse, RunManifest.parameters keys and values).
- **RejectRecord specifically:** stage, snapshot, inputFile, inputLocator, sourceRecordId, reasonCode, violations[*].path/code/message, rawExcerpt, rawContentHash, runId, producer, producerVersion, schemaVersion.
- **Free-text fields named in the work order:** WorkRecord.title, normalizedTitle and venueName; AuthorMention.rawName, normalizedName and rawAffiliations; CanonicalResearcher.displayName and nameVariants; Venue/Institution/Topic names; WorkAbstract.text; EvidenceItem.text; AnswerClaim.text and uncertainty; AnswerResponse.summary; RejectRecord.rawExcerpt and violation messages.
- **Not covered:** configuration contracts (ScholarChainConfig, HadoopConfig), which are not records.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/core/src/main/scala/scholarchain/core/ids/UnicodeText.scala: the shared helper, `UnicodeText.firstUnpairedSurrogate(s): Int` (-1 if well-formed) and `UnicodeText.isWellFormed(s): Boolean`.
- /home/daniel/Projects/ScholarChain/modules/core/src/test/scala/scholarchain/core/validation/UnicodeTextContractSuite.scala (9 tests):
  - the helper's indices
  - RejectRecord rawExcerpt: the three cases from the report, with exact path and code, and encode refuses
  - violation path and message
  - stage, inputFile, sourceRecordId and producer
  - the message never quotes the malformed text
  - paired emoji stays valid and round-trips through UTF-8
  - decode of a `\ud83e` JSON escape is rejected
  - the rule across records: WorkRecord.title, a nested AuthorMention.rawName, rawAffiliations, CanonicalResearcher.displayName, Venue.name, WorkAbstract.text, AnswerClaim.text, AnswerResponse nested claims, RunManifest.parameters key and value
  - 12 valid fixtures round-trip unchanged through UTF-8

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/core/src/main/scala/scholarchain/core/validation/Validation.scala: added `ViolationCode.MalformedUnicode = "MALFORMED_UNICODE"` and `object TextScan`, and `Checks.structure` now runs the text scan after the null scan. Reformatted with `sbt core/scalafmt`.
- /home/daniel/Projects/ScholarChain/modules/core/src/main/scala/scholarchain/core/ids/ExternalIdentifiers.scala: the DOI normalizer's private `hasUnpairedSurrogate` now calls `UnicodeText.isWellFormed`, so there is one implementation. DOI behaviour is unchanged.
(Other files in modules/core already showed as modified in git status before I started, from earlier Phase 04 rounds. I did not touch them in this repair.)

COMMANDS RUN:
- `sbt -batch "core/test" "core2_12/test" "contractTests/test"`
- `sbt -batch check` (first run failed only on scalafmtCheck for Validation.scala, which I had written via shell)
- `sbt -batch core/scalafmt`
- `sbt -batch check` (second run)

TEST RESULTS:
- core (Scala 3): `[info] Passed: Total 184, Failed 0, Errors 0, Passed 184` / `[success] Total time: 10 s`. UnicodeTextContractSuite: `0 failed, 0 ignored, 9 total`.
- core2_12 (Scala 2.12): `[info] Passed: Total 184, Failed 0, Errors 0, Passed 184` / `[success] Total time: 8 s`. It compiles and passes on both Scala versions.
- contractTests: `scholarchain.contracts.core.RejectRecordUnicodeContractSuite finished: 0 failed, 0 ignored, 3 total` / `[info] Passed: Total 3, Failed 0, Errors 0, Passed 3` / `[success]`. Both previously failing tests now pass.
- `sbt check` (second run): EXIT=1.
  - Format and compile steps: `[success]`.
  - core and core2_12: `Passed: Total 184` each.
  - hadoop module: `[info] Passed: Total 76, Failed 0, Errors 0, Passed 76`.
  - adversarialTests: `[error] Failed: Total 103, Failed 4, Errors 0, Passed 99`. The 4 failures:
    - TypedFieldPolicyAdversarialSuite "a whole-record reject never comes with 'record retained' rejects for the same record" (:116): report item 3, hadoop-engineer
    - TypedFieldPolicyAdversarialSuite "wrongly typed DOI and ORCID values are reported, not silently treated as absent" (:254): report item 2, hadoop-engineer
    - ScannerSyncAdversarialSuite "well-formed input with W < file: leaks only inside the documented residual region" (:157): report item 1, hadoop-engineer
    - ScannerSyncAdversarialSuite "a closed comment that starts after x + W is never read as records" (:182): report item 1, hadoop-engineer
  - None of the failures are mine. UnicodeAdversarialSuite and the other adversarial Hadoop suites pass with the new rule.
  - `.claude/.last-test-run` was therefore NOT updated (still 00:31). `.last-test-attempt` was updated at 02:15.

VALIDATION RESULTS: the previously failing contract test now passes. The new rule broke no existing core, hadoop, or adversarial test.

CONTRACT CHANGES AND AFFECTED CONSUMERS:
- New violation code `MALFORMED_UNICODE`, plus a stricter validator for every core record. A record containing a lone surrogate used to be accepted and was silently corrupted on write; it is now rejected. No wire format or schema version changed, since no valid record's bytes changed.
- Affected consumers:
  - **hadoop:** normalizers must not emit malformed text. They must either use a reject path whose rawExcerpt and messages are themselves well-formed, or repair or reject upstream. The report says Hadoop's excerpt and message fixes already guard this, and the hadoop tests pass.
  - **entityResolution, sparkAnalytics, storage, rag, services:** any text built from external input (e.g. LLM output in AnswerClaim.text, retrieved chunk text in EvidenceItem.text) will now fail encode if it is malformed, rather than being silently corrupted. Producers should sanitize or reject such text.

ASSUMPTIONS:
- Rejecting is preferred to replacing with U+FFFD, because core does not repair data.
- Index-based paths, consistent with NullScan, are acceptable. Field-name paths would need `productElementName`, which does not exist on Scala 2.12.

RISKS:
- A malformed string stops all other checks for that record, so its other violations show up only after the text is fixed. This is the same trade-off NullField already makes.
- The scan walks the entire record tree on every validate. The cost is linear in the record's size, about the same as the existing null scan.

MANUAL ACTION REQUIRED: none.
BLOCKED-ON OWNER: none for my item. For `sbt check` to pass, hadoop-engineer still has test-report-02 items 1-3.
BLOCKED-ON EVIDENCE: the 4 adversarialTests failures listed above.
NEXT GATE: contract tests, sbt check (once hadoop-engineer's items are fixed), code review, human ratification
