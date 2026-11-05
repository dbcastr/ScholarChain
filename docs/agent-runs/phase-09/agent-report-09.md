# Phase 09 agent report 09: rag-engineer (re-review findings N1, N2, N3, N5)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: rag-engineer
WORK ORDER: Phase 09 re-review repair for rag-engineer (repair-05.md, review-report-02.md). Fix N1 (major) and N2, N3 and N5 (minor) inside modules/rag/** and prompts/** only, with feature tests and the reviewer's failure inputs. Get a passing offline `sbt -batch check`. N4 (storage, agent-report-08) needed no rag change; the ResearcherNameIndex read API is unchanged.

Summary: all four findings are fixed. One `sbt -batch check`, run alone, exited 0 and markTestRun touched .claude/.last-test-run. Rag now has 216 passing tests and 3 ignored opt-in AWS suites (204 before). Every fix has a test that fails when the fix is reverted: all 16 valid mutants were killed.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/workflow/NumberBindingSuite.scala (8 tests: N1 inputs 1-3 and number roles, N2, and the verifier side of N3)

FILES MODIFIED (all under /home/daniel/Projects/ScholarChain/):
- Main code, under modules/rag/src/main/scala/scholarchain/rag/workflow/:
  - Synthesis.scala: per-kind field rules, claimShape, number checks by role, count-measure binding, single-surname flag, allowedNumbers by role, scaladoc.
  - ClaimText.scala: NumberRole, small number words and their exclusion list, ordinals in a rank context, rangeSpans, surnameTokens, countMeasures.
  - QueryPlanner.scala: new person cues, AboutCues, AboutNotPeople, scaladoc.
  - CollaborationWorkflow.scala: servableAnswer recomputes the answer hash and takes an optional `recheck`.
  - GraphStages.scala: a public `GraphAccess.graphRunId`.
  - PromptTexts.scala: regenerated from the prompt files; byte-identity is enforced by ModelOutputSuite.
- Prompts (uncommitted v1, edited in place):
  - prompts/answer-synthesis/answer-synthesis-v1.txt
  - prompts/answer-synthesis/answer-synthesis-output-v1.schema.json (description text only; the structure is unchanged)
- Tests, under modules/rag/src/test/scala/scholarchain/rag/workflow/:
  - VerifierSuite.scala: PUBLICATION and IDENTITY fixtures now leave `window` null; the missing-rank case is split, and a stated rank now needs a verified rank.
  - IdentitySafetySuite.scala: the N3 planner test.
  - AuditSuite.scala: two N5 tests and the AnswerRewritten store double.
  - ModelOutputSuite.scala: N1 retry, then fail closed.
  - BenchmarkSuite.scala: six new adversarial kinds.

COMMANDS RUN:
- `sbt --client` against one server, which the format hook had started for this project (checked: cwd, about 2 minutes old):
  - rag/Test/compile and rag/test (first run: 4 VerifierSuite failures from the stricter rules, fixed), then testOnly on the new suites;
  - rag/scalafmtAll, rag/Test/scalafmtAll, rag/scalafmtCheckAll and rag/Test/scalafmtCheckAll, then rag/test: "Passed: Total 216, Failed 0, Errors 0, Passed 216, Ignored 3";
  - `sbt --client shutdown`.
- Mutation checks: scratchpad/mutate-n.py, which drives the existing mutate.py (back up, mutate, run testOnly, restore). Every restore was reported identical, and a grep afterwards found no mutant text.
- `sbt -batch check`, once and alone after the last source change. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/dcf0900d-7cbd-45dc-a496-cec3432077a8/scratchpad/sbt-check-n1n5.log. After it ended, `pgrep` showed no sbt or java process.
- Guard block, disclosed: one Bash heredoc (python3 rewriting Synthesis.scala) was blocked by guard-dangerous as "Secret access". It is a content false positive: the Scala text contains words such as "private". It read no secret. I did not retry it in any shell form; I made the same edits with the Edit tool, which is the normal file route for my own territory. Routing a fix to factory-engineer is optional.

TEST RESULTS (exact lines from the `sbt -batch check` log):
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
[info] Passed: Total 288, Failed 0, Errors 0, Passed 288
[info] Passed: Total 288, Failed 0, Errors 0, Passed 288
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130
[info] Passed: Total 296, Failed 0, Errors 0, Passed 296, Ignored 2
[info] Passed: Total 216, Failed 0, Errors 0, Passed 216, Ignored 3
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[info] Passed: Total 119, Failed 0, Errors 0, Passed 119
[success] Total time: 399 s (0:06:39.0), completed Nov 3, 2026, 8:23:08 PM
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
exit=0
- The 216 line is rag and the 296 line is storage (unchanged since agent-report-08). The log does not label the other lines.

VALIDATION RESULTS:
- scalafmt checks pass and checkBuildPolicy is OK.
- The check is offline: the AWS suites are ignored.
- Prompt and schema runtime copies are byte-identical (ModelOutputSuite passes). The schema is valid JSON.
- No core or storage file was edited. No storage API change was needed: servableAnswer's recheck reuses the existing MetricsReader and GraphAccess.

PER-FINDING TABLE (file:line is under modules/rag/src/main/scala/scholarchain/rag/workflow/ unless stated):

N1 (major): a fabricated or swapped exact number was VERIFIED.
- Unused fields: decode rejects them. Each kind has a fixed table of required, optional and must-be-null fields; researcherIds must be empty for PATH and PUBLICATION. A violation fails output validation, so the output is retried with the violation as feedback and then fails closed. Fields are never silently dropped.
  - Where: Synthesis.scala:250 (requirements), applied in decode.
  - Tests:
    - NumberBindingSuite:93 "N1 input 1 ..." (decode errors; every unused field of every kind);
    - ModelOutputSuite:46 "N1: unused assertion fields ... retried, then fail closed" (INVALID_OUTPUT then VALID; always malformed gives 3 calls and SYNTHESIS_FAILED with no claims).
- Defense in depth: the verifier itself marks a malformed claim UNSUPPORTED, so claims built in code are covered too.
  - Where: Synthesis.scala:530 and :655.
  - Test: NumberBindingSuite:93, an IDENTITY with a window that would otherwise back "in 2015-2026".
- One value per measure (claim-shape-v1):
  - at most one count-bearing assertion per claim (METRIC_VALUE, COAUTHOR_EDGE with a value, PATH, COMPONENT_SIZE, COMMUNITY_SIZE, CROSS_COMMUNITY_COAUTHORS, NEIGHBOR_COMMUNITIES);
  - at most one RANK_POSITION, which may pair only with the METRIC_VALUE of the same researcher, metric and window;
  - at most one PUBLICATION year.
  - Enforced in decode (retry, then fail closed) and in the verifier.
  - Where: Synthesis.scala:306 (countBearing), :324 (claimShape), :210.
  - Test: NumberBindingSuite:214 "N1 input 2" (the reviewer's swapped input: decode error, UNSUPPORTED; the same claim unswapped is also refused; split claims are VERIFIED).
- Only checked fields back numbers, each number in its role:
  - Roles are COUNT, RANK, YEAR and WINDOW.
  - COUNT is backed only by the verified value of the one count-bearing backing assertion (a PATH value, or its hop count when the value is null).
  - RANK is backed only by RANK_POSITION.rank.
  - YEAR is backed only by window bounds, cited edge first and last years, or publication years. With a PUBLICATION year assertion, only that year.
  - WINDOW numbers are checked by the window rule only.
  - Where: ClaimText.scala:61 (NumberRole), :220 (numbers), :321 (rangeSpans); Synthesis.scala:540 and :736 (allowedNumbers).
  - Tests:
    - NumberBindingSuite:169 (decode-valid form: a rank stated as a count, and rank and value swapped, are UNSUPPORTED; the honest form is VERIFIED);
    - NumberBindingSuite:324 (roles);
    - VerifierSuite:130 (a missing rank no longer backs "ranks 1").
- Count bound to its measure: a stated count must name its assertion's count measure (for example, plain "coauthors" is not accepted for total coauthor occurrences or weighted degree). It may name no measure of another assertion.
  - Where: Synthesis.scala:637; ClaimText.scala:653 (countMeasures).
  - Test: NumberBindingSuite:214 (total coauthor occurrences written as "N coauthors" is UNSUPPORTED).
- Window years are never counts: "has 2015 distinct coauthors", "2015-2026 distinct coauthors" and "up from 2015" are counts. "in/since/... 2019" and "(2019)" are years unless a count word follows.
  - Test: NumberBindingSuite:273 "N1 input 3". It also shows that a publication's text year must be its own year, not a window bound.
- Adversarial set: BenchmarkSuite:363 (kinds listed under the benchmark results below).

N2 (minor): small number words escaped the number check.
- What changed:
  - "one", "two", "a single" (1) and "twice" (2) are counts. In a rank context they are ranks ("ranks number one").
  - Excluded fixed phrases (NumberWordExclusions, documented in the ClaimText scaladoc): "one of", "one another", "one or more", "one by one", "no one", "any one", "each one", "every one", "the one", "this one", "that one", "which one", "on one", "at one"; "the two", "these two", "those two"; "on a single", "in a single".
  - A COAUTHOR_EDGE with a null value is not count-bearing, so a stated count with it is unbacked and the claim is UNSUPPORTED.
- Where: ClaimText.scala:148 and the numbers() word loop; Synthesis.scala:306.
- Tests:
  - NumberBindingSuite:345 (extraction and every exclusion);
  - NumberBindingSuite:382, the reviewer's "share two joint publications" with value=null is UNSUPPORTED; "one" and "a single" are UNSUPPORTED with null and VERIFIED with value 1; "two" with value 2 is CONFLICTING; "one of" stays VERIFIED.

N3 (minor): unresolved people could be described by vector similarity.
- Planner cues, case-insensitive:
  - "research of", "work of", "works of", "publications of", "papers of", "career of", "expertise of", "contributions of";
  - "what/who is X known for" and "is X known for".
  - The about family ("tell me (more) about", "what about", "how about", "know about", ..., and bare "about"): a single-word reference becomes an unparsed name, so the workflow abstains. A multi-word lowercase reference after "about" stays a topic, because "about" is also the topic cue. Subject words (AboutNotPeople) are skipped.
  - Where: QueryPlanner.scala:408, :420, :307, :546.
  - Test: IdentitySafetySuite:355. "Describe the research of zhang" has unparsedNames == ["zhang"] and abstains with no directory, graph, vector or model call. Further cases cover single words, full names (AMBIGUOUS for wei zhang) and topics that are not flagged.
- Verifier single-surname flag, applied to every claim, so it is stricter than "only when nothing is resolved":
  - A capitalized surname-like word (inside a sentence, possessive, or a sentence start before a person predicate) is accepted only as a name word of a covered researcher, an affiliation word, or a word the bundle's semantic text or the claim uses in lower case. Anything else makes the claim UNSUPPORTED.
  - Where: ClaimText.scala:538 (surnameTokens); Synthesis.scala:594.
  - Test: NumberBindingSuite:419. "Zhang works on query optimization.", "Zhang's work ..." and "... says Zhang proposed ..." are UNSUPPORTED. Common-word sentences and the honest descriptive text stay PARTIALLY_SUPPORTED. The surname of a resolved researcher is accepted.

N5 (minor): the audit did not bind the served text.
- What changed:
  - servableAnswer recomputes AnswerPolicy.answerHash from the stored answer's own queryId, abstained flag, summary, claims, bundle ID and evidence IDs.
  - It requires the recomputed hash to equal both the audit's answerHash and provenance.answerHash, and requires the answer's queryId to equal the requested one. Otherwise it refuses with the new code ANSWER_HASH_MISMATCH. This runs before checkAgainst.
- EvidenceRecheck is wired in, but not run by default: a new optional `recheck: Option[GraphAccess]` runs EvidenceRecheck.metricRecords. A bundle of another graph run, or any metric mismatch, gives EVIDENCE_RECHECK_FAILED.
  - Why opt-in: it costs one metric read per cited record, and the caller must supply a GraphAccess bound to the answer's graph run. Phase 10 should pass it.
- Where: CollaborationWorkflow.scala:631 and :658; GraphStages.scala:40.
- Tests:
  - AuditSuite:405. The stored ANSWER item is rewritten (summary, claim text, a claim's evidence IDs) with its item content hash recomputed and provenance.answerHash kept; every rewrite gives ANSWER_HASH_MISMATCH, while the identity rewrite is served.
  - AuditSuite:467. The recheck passes on the real store; a store without the records gives EVIDENCE_RECHECK_FAILED, and so does another graph run.

MUTATION CHECKS: 16 valid mutants, 16 killed.
- Killed: unused-field rule off; claim-shape count rule off; verifier shape status off; pooled counts restored (rank and window years); ranks backed by counts; counts backed by years; a range before a count word read as a window; a year before a count word read as a year; count-measure binding off; number-word exclusions off; "one" and "two" removed; single-surname flag off; research-of cues off; about cues off; hash recomputation off; metric recheck ignored.
- Corrections along the way:
  - The verifier-shape mutant first SURVIVED, because the number and binding checks are redundant with it. I added the IDENTITY-with-window case, and it is now killed.
  - Two first attempts (count binding, about cues) failed to compile with unused-symbol errors, so they were invalid. I redid them as mutants that compile, and both were killed.

PROMPT AND MODEL VERSIONS:
- Edited in place (uncommitted v1, as allowed):
  - answer-synthesis-v1: per-kind null fields, one count per claim, the rank pairing, and number rules (counts name their measure, ranks after a rank word, years after a year word, a year never a count).
  - answer-synthesis-output-v1: the description states the decode rules.
- Stage labels: ids unchanged (claim-verification-v1, claim-text-v1, answer-policy-v1), because Phase 9 is not ratified. claim-shape-v1 is introduced as the name of the claim rule in the code docs.
- Unchanged: semantic-context-preamble-v1, metric-glossary-v1, abstention-v1, graph-evidence-v1, and all other stage versions.
- Models: `models.synthesisModel` via Bedrock Converse. The planner and verifier are deterministic.
- After ratification, freeze v1; any change becomes v2.

GROUNDEDNESS AND RETRIEVAL RESULTS (benchmark-queries-v1: 41 questions, offline, from this check run):
- Deterministic graph retrieval: plan operations 100% (exact 100%), ranking metric 100%, window 100%, identity outcome 100%, abstention 100%; graph evidence recall 66/66 keys over 36 questions.
- Semantic retrieval: expected documents in context 27/27 over 25 questions; MRR 0.803.
- Honest fake model: 244 claims: VERIFIED 238, PARTIALLY_SUPPORTED 6, UNSUPPORTED 0, CONFLICTING 0 (97.5%). This is unchanged by the stricter rules. It is a pipeline consistency check, not a measured groundedness rate.
- Adversarial set (adversarial-synthesis-v1), measured separately:

| Kind | Adversarial claims | Outcome | Summary leaks |
|---|---|---|---|
| smuggled-number | 238 | UNSUPPORTED 238 | 0/41 |
| swapped-measure | 132 | UNSUPPORTED 132 | 0/41 |
| outside-name | 244 | UNSUPPORTED 244 | 0/41 |
| wrong-window | 187 | UNSUPPORTED 187 | 0/41 |
| summary-injection | 0 (summary text only) | n/a | 0/41 |
| rank-as-value (new, decode-valid) | 82 | UNSUPPORTED 82 | 0/41 |
| swapped-rank-value (new, decode-valid) | 82 | UNSUPPORTED 82 | 0/41 |
| year-as-count (new, decode-valid) | 34 | UNSUPPORTED 34 | 0/41 |
| edge-count-word (new, N2, decode-valid) | 18 | UNSUPPORTED 18 | 0/41 |
| unused-rank-field (new, malformed) | none reach the verifier | 23 of 23 corrupted answers rejected by validation and failed closed (abstained, no claim shown) | 0/41 |
| swapped-in-claim (new, malformed) | none reach the verifier | 23 of 23 corrupted answers rejected by validation and failed closed | 0/41 |

- VERIFIED and PARTIALLY_SUPPORTED are 0 for every kind.
- Caveat: the fixture, expectations and fake models are mine. There is no held-out set and no real LLM.

VERIFICATION RULES (claim-verification-v1 with claim-text-v1), updated:
- Rule 0: a malformed claim (unused fields, or breaking claim-shape-v1) is UNSUPPORTED, and decode already rejects it.
- Previous rules still apply: cited IDs must exist; assertions are checked against hash-verified facts; vector-only evidence is MISSING; windows; researcher names and IDs; outside full names; works and titles; measures.
- New: numbers are checked by role; a count is bound to its measure; single surname-like words are checked.
- Status order: malformed, then CONFLICTING, then UNSUPPORTED (no backing or a text failure), then PARTIALLY_SUPPORTED, then VERIFIED.

ABSTENTION BEHAVIOR: as before, plus:
- single-word references after the new cues abstain (UNPARSED_RESEARCHER_NAME);
- persistently malformed synthesis output (unused fields, pooled counts) fails closed to an abstention after 1 + maxWorkflowRetries calls.

ASSUMPTIONS:
- For the unused-field rule I chose "reject in output validation (retry, then fail closed)", plus a verifier-level UNSUPPORTED as defense in depth.
- For number binding I chose "one count per claim", plus role-separated ranks and years and a required measure name. That is stricter than the minimum asked for.
- The single-surname rule applies to all claims, not only when nothing is resolved. False positives are fail-safe: the claim is labelled UNSUPPORTED.
- In-place edits of the uncommitted v1 prompt and schema are acceptable, per the work order.

RISKS AND KNOWN FAILURE MODES:
- Planner, after "about": a multi-word lowercase name ("tell me about wei zhang") stays a topic, because it cannot be told apart from a topic phrase. The verifier still flags "Wei Zhang" and "Zhang" in claim texts, but not a fully lowercase name in the claim.
- False abstentions or labels (all fail-safe):
  - a single-word topic after "about" ("papers about clustering") abstains;
  - "what is quantum computing known for" is read as a name and abstains as NOT_FOUND;
  - capitalized topic words not used in lower case by the bundle's semantic text ("Bayesian") are flagged as surnames.
- Real-LLM fail-closed risk: claims that combine facts ("share 3 joint publications and are in the same component") are now UNSUPPORTED or rejected and must be split. A real model that keeps combining counts will fail closed more often. The prompt states the rule, and retries carry the violation text.
- Years without a PUBLICATION assertion: a standalone year is backed by any window bound or cited fact year, not by the specific event it dates (for example, a work's year stated in a claim without a PUBLICATION assertion). "in 2015" is accepted for a 2015-2026 window.
- Ordinal words count only in a rank context. "the most distinct coauthors" (an implied rank 1) is not checked as a number.
- Carried over: integrity versus tamper for non-metric facts (no store re-check for edge or path facts); the burned query ID after an answer-write failure; the real-Bedrock path is untested.

MANUAL ACTION REQUIRED:
- code-reviewer re-review in a fresh context, scoped to N1-N5 and this diff.
- Optional: route the guard-dangerous heredoc false positive to factory-engineer (human ratification).
- Phase 10 should serve answers only through servableAnswer, preferably with `recheck` set.
- Human ratifies and commits; agents do not commit.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: retrieval and groundedness evaluation, code review
```
