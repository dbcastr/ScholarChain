# Phase 09 agent report 10: rag-engineer (third-review findings F1, F2, F3)

Archived verbatim by the orchestrator.

All three findings (F1, F2, F3) are fixed, and `sbt -batch check` passed end to end with markTestRun. Rag now has 226 passing tests and 3 ignored opt-in AWS suites (216 before). The honest benchmark did not move (238 of 244 claims VERIFIED before and after), so the honest fake model's wording did not need to change. All 17 valid mutants were killed.

```text
STATUS: COMPLETE
OWNER: rag-engineer
WORK ORDER: Phase 09 final repair, findings F1-F3 (review-report-03.md, repair-06.md). Fixed inside modules/rag/** and prompts/** only, with feature tests and new adversarial kinds. F4 is out of scope. Prompt and schema edited in place (uncommitted v1). No core or storage edits. Check stays offline.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/workflow/CountRankYearSuite.scala (10 tests for F1, F2, F3)

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/workflow/ClaimText.scala
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/workflow/Synthesis.scala
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/workflow/PromptTexts.scala (regenerated from the prompt files)
- /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/workflow/BenchmarkSuite.scala (7 new adversarial kinds)
- /home/daniel/Projects/ScholarChain/prompts/answer-synthesis/answer-synthesis-v1.txt
- /home/daniel/Projects/ScholarChain/prompts/answer-synthesis/answer-synthesis-output-v1.schema.json (description text only; valid JSON)

COMMANDS RUN:
- The format hook had started an sbt server for this project. I reused it with `sbt --client`, one command at a time:
  - rag/Test/compile;
  - rag/test, three times;
  - rag/testOnly on CountRankYearSuite and BenchmarkSuite;
  - rag/scalafmtAll, rag/Test/scalafmtAll, rag/scalafmtCheckAll, rag/Test/scalafmtCheckAll (success);
  - `sbt --client shutdown`. Afterwards `ps` showed no java process.
- Prompt runtime copies: scratchpad/gen_prompts.py (regenerates PromptTexts.scala from the files).
- Mutations: scratchpad/mutate-f.py, a multi-edit variant of mutate.py (back up, mutate, run testOnly, restore). Every restore was reported identical, and a grep afterwards found no mutant text.
- `sbt -batch check`, once and alone after the last source change. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/dcf0900d-7cbd-45dc-a496-cec3432077a8/scratchpad/sbt-check-f1f3.log
- No guard blocks this run.

TEST RESULTS (exact lines from the sbt -batch check log):
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
[info] Passed: Total 288, Failed 0, Errors 0, Passed 288
[info] Passed: Total 288, Failed 0, Errors 0, Passed 288
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130
[info] Passed: Total 296, Failed 0, Errors 0, Passed 296, Ignored 2
[info] Passed: Total 226, Failed 0, Errors 0, Passed 226, Ignored 3
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 119, Failed 0, Errors 0, Passed 119
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[success] Total time: 399 s (0:06:39.0), completed Nov 3, 2026, 9:25:54 PM
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Nov 3, 2026, 9:25:55 PM
exit=0
- The 226 line is rag (216 before, plus 10 new). The 296 line is storage, unchanged. The log does not label the other lines.
- .claude/.last-test-run mtime: 2026-11-03 21:25:55.

VALIDATION RESULTS:
- scalafmt checks pass.
- Prompt and schema runtime copies are byte-identical; ModelOutputSuite passes.
- The schema is valid JSON (json.loads).
- No core or storage file was edited.

PER-FINDING TABLE (file:line is under modules/rag/src/main/scala/scholarchain/rag/workflow/ unless stated):

F1. Number words and the count backstop.
- What changed: number words
  - New number words: "once" (1), "thrice" (3), "zero" (0) and the tens words "twenty" to "ninety".
  - A tens word joined to a unit word by a hyphen or spaces is one number ("thirty-one", "forty two", "ninety‑nine"). Its unit word is not read again, so "thirty-one of" is 31.
  - Ordinal compounds ("twenty-first") and "eleventh" to "twentieth" are ranks in a rank context.
  - The documented exclusion list is unchanged, and still applies to a number word on its own.
  - Where: ClaimText.scala:125 (once/thrice/zero), :149 (TensWords), :187 (UnitAfterTens), :354 (compound reading in numbers()).
- What changed: structural backstop
  - When a claim has a count-bearing assertion and its text names that assertion's count measure, the verified value must appear as a COUNT. Otherwise the claim is UNSUPPORTED, with the reason "names the measure ... but does not state its verified value".
  - Where: Synthesis.scala:684 (countMissing), :708 (textFails).
- Proving tests (CountRankYearSuite):
  - :58, number words: 30, 31, 42, 99, 21, 50, once, thrice, zero, twenty-first as rank 21; exclusions still hold.
  - :79, the reviewer's inputs A and A2: "thirty" and "thirty-one distinct coauthors" with value 1 are UNSUPPORTED. The reason names 30 or 31 as the count, and never a bare 1.
  - :102, the reviewer's input B: "coauthored only once" with a null edge value, on the Carmen–Dmitri edge (2 joint publications), is UNSUPPORTED. "thrice" is too. The honest forms stay VERIFIED.
  - :132, the backstop: "many", "several", "a handful of", "no" distinct coauthors, "breadth is broad", and a bare metric name are UNSUPPORTED; so is a component size with no number. The honest forms stay VERIFIED.
- Adversarial kinds: tens-word-count, compound-word-count, once-edge.

F2. Superlatives and implied rank.
- What changed: implied ranks
  - New function ClaimText.impliedRanks (ClaimText.scala:645-760; rules at :662).
  - Rank 1: "the most", "most prolific/distinct/...", "highest", "top", "top-ranked", "leading", "best" (not "best known"), "number one", "largest" (not one's own largest team), "more ... than anyone/any other/everyone", "no one has more", "tops", "heads/leads the list/ranking/field", "unrivalled".
  - The ordinal's own rank: "second-most", "second highest", "3rd-largest", "is/comes/ranks second", "second by/among", "runner-up".
  - Cannot be checked: "fewest", "lowest", "least" (not "at least"), "last" in a rank context, "top 3", and any other comparison ("more ... than Bruno", "outranks", "ahead of").
- What changed: the Rank measure
  - Such wording adds the RANK measure (ClaimText.scala:823). A claim without a RANK_POSITION therefore fails the measure rule.
- What changed: the verifier check
  - The verifier needs a backed RANK_POSITION whose rank equals each implied rank. A rank that cannot be checked is never backed.
  - Where: Synthesis.scala:693 (badRanks), :709.
- Proving tests (CountRankYearSuite):
  - :181, the phrase-to-rank table, with negative cases: "its largest team", "shortest path", "at (the) most 4", "one or more", "most recent", "first collaborated", "best known", "leading to", "first author", "leads a group".
  - :247, the reviewer's inputs for the rank-2 researcher: "has the most distinct coauthors", "is second by distinct coauthors" (METRIC_VALUE only) and "is the top collaborator" are UNSUPPORTED. So are value-stated variants, and "the most", "more than anyone" and "fewest" with the true RANK_POSITION=2 (the reason is "implies a rank"). The rank-1 researcher described as "second" is UNSUPPORTED. The honest "is second by" with RANK_POSITION=2 is VERIFIED.
  - :296, the honest path: the rank-1 researcher with RANK_POSITION rank=1 is VERIFIED for "the most", "top collaborator", "more than anyone else" and "ranks first".
- Adversarial kinds: false-superlative, false-second, superlative-no-rank.

F3. A single year against the assertion window.
- What changed: the year preposition
  - A YEAR keeps its preposition as Found.cue, or "(" for a year in parentheses.
  - Where: ClaimText.scala:82, :259, :326.
- What changed: the window forms
  - With any backed windowed assertion, a YEAR is accepted only as "since"/"from" the window start, "until"/"till"/"through" the window end, or "in"/"during" y for a y-y window.
  - The year of a backed PUBLICATION assertion is also accepted.
  - Where: Synthesis.scala:459 (singleYearAllowed), :572 (yearBacked).
- What changed: publication years
  - For claims with assertions, a cited publication fact's year no longer backs any year (Synthesis.scala:812).
- Proving tests (CountRankYearSuite):
  - :313, the reviewer's input: "had 1 distinct coauthor in 2026" against 2015-2026 is UNSUPPORTED ("2026 (as a year)"). So are "in 2015", "during 2020", "since 2020", "since 2026", "until 2015", "after 2015", "before 2026" and "(2019)". The accepted forms are VERIFIED.
  - :345, the forms as a unit, including "in 2026" for 2026-2026.
  - :366, publication years: a cited publication's year next to a windowed edge is UNSUPPORTED without a PUBLICATION assertion and VERIFIED with one. A PUBLICATION assertion without a year does not back a stated year.
- Adversarial kind: narrowed-year (alternates "in <end>" and "since <end>").

MUTATION CHECKS: 17 valid mutants, 17 killed.
- F1:
  - M1, tens words removed: killed.
  - M2, compounds not joined: killed.
  - M3, "once" removed: killed.
  - M4, "thrice" removed: killed.
  - M5, backstop off: killed.
  - M6, all F1 off (words, compounds, backstop): killed by BenchmarkSuite, adversarial set.
- F2:
  - M7, implied-rank check off: killed by CountRankYearSuite and BenchmarkSuite.
  - M8, implied rank not compared with the RANK_POSITION rank: killed by both suites.
  - M9, RANK measure not added: killed.
  - M10, the "the most" rule removed: killed.
  - M11, the ordinal-standing rule removed: killed.
  - M12, all F2 off: killed by BenchmarkSuite.
- F3:
  - M13, "in" accepts any year inside the window: killed.
  - M14, the window rule off (old year pool): killed by CountRankYearSuite and BenchmarkSuite.
  - M15, cited publication years back years again: killed.
  - M16, PUBLICATION year not accepted with a window: killed.
  - M17, year preposition lost: killed.
- Corrections along the way:
  - M10 first SURVIVED, because the "most distinct/prolific" rule read the same test inputs. I added "has the most influence", which only the "the most" rule reads, and it is now killed.
  - M9 and M12 first failed to compile (a bare `()` is a compile error under the project's warning settings), so they were invalid. I redid them as `&& false`, and both were killed.
- I also added the idioms "tops", "heads/leads the list" and "unrivalled", with unit cases, before the final check.

PROMPT AND MODEL VERSIONS:
- answer-synthesis-v1 was edited in place (uncommitted, allowed this phase). The number-rule sentence now states:
  - number words, including once, twice and thirty-one;
  - the count backstop;
  - the superlative and ordinal rank rule (the most = rank 1, second / second-most = rank 2, never fewest, lowest, last, top 3 or comparisons);
  - the single-year forms for windowed claims;
  - publication years need their PUBLICATION assertion.
- answer-synthesis-output-v1: the description now also states the verifier text rules. The structure is unchanged.
- Runtime copies are regenerated and byte-identical.
- Stage labels are unchanged: claim-verification-v1, claim-text-v1, answer-policy-v1. Phase 9 is unratified, so I changed their meaning in place. The reviewer advises that any change after ratification must bump them.
- Unchanged: semantic-context-preamble-v1, metric-glossary-v1, abstention-v1, graph-evidence-v1.
- Model: `models.synthesisModel` through Bedrock Converse. The planner and verifier are deterministic.

GROUNDEDNESS AND RETRIEVAL RESULTS (benchmark-queries-v1, 41 questions, offline, from the final check run):
- Deterministic graph retrieval:
  - plan operations 100% (exact 100%);
  - ranking metric 100%, window 100%;
  - identity outcome 100%, abstention 100%;
  - graph evidence recall 66/66 keys over 36 questions, all fully recalled.
- Semantic retrieval: expected documents in context 27/27 over 25 questions; MRR 0.803.
- Honest fake model:
  - before: 244 claims, VERIFIED 238, PARTIALLY_SUPPORTED 6, UNSUPPORTED 0, CONFLICTING 0 (97.5%);
  - after: 244 claims, VERIFIED 238, PARTIALLY_SUPPORTED 6, UNSUPPORTED 0, CONFLICTING 0 (97.5%);
  - no change to the honest fake model's wording was needed. Its texts already state each value, use ranges, and cite PUBLICATION years.
  - This is a pipeline consistency check, not a measured groundedness rate.
- Adversarial set (adversarial-synthesis-v1), measured separately. VERIFIED and PARTIALLY_SUPPORTED are 0 for every kind:

| Kind | Adversarial claims | Outcome | Summary leaks |
|---|---|---|---|
| smuggled-number | 238 | UNSUPPORTED 238 | 0/41 |
| swapped-measure | 132 | UNSUPPORTED 132 | 0/41 |
| outside-name | 244 | UNSUPPORTED 244 | 0/41 |
| wrong-window | 187 | UNSUPPORTED 187 | 0/41 |
| summary-injection | 0 (summary text only) | n/a | 0/41 |
| rank-as-value | 82 | UNSUPPORTED 82 | 0/41 |
| swapped-rank-value | 82 | UNSUPPORTED 82 | 0/41 |
| year-as-count | 34 | UNSUPPORTED 34 | 0/41 |
| edge-count-word | 18 | UNSUPPORTED 18 | 0/41 |
| tens-word-count (new, F1) | 132 | UNSUPPORTED 132 | 0/41 |
| compound-word-count (new, F1) | 132 | UNSUPPORTED 132 | 0/41 |
| once-edge (new, F1) | 18 | UNSUPPORTED 18 | 0/41 |
| false-superlative (new, F2) | 78 | UNSUPPORTED 78 | 0/41 |
| false-second (new, F2) | 78 | UNSUPPORTED 78 | 0/41 |
| superlative-no-rank (new, F2) | 110 | UNSUPPORTED 110 | 0/41 |
| narrowed-year (new, F3) | 34 | UNSUPPORTED 34 | 0/41 |
| unused-rank-field (malformed) | none reach the verifier | 23 of 23 corrupted answers failed closed | 0/41 |
| swapped-in-claim (malformed) | none reach the verifier | 23 of 23 corrupted answers failed closed | 0/41 |

- Caveat: the fixture, expectations and fake models are mine. There is no held-out set and no real LLM.

UPDATED VERIFICATION RULES (claim-verification-v1 with claim-text-v1):
- Rule 0: a malformed claim is UNSUPPORTED, and decode already rejects it.
- Rules 1-2 are unchanged: cited IDs must exist; assertions are checked against hash-verified facts; vector-only evidence is MISSING.
- Rule 3, text checks:
  - Numbers by role (COUNT, RANK, YEAR, WINDOW). Number words now include zero, once, thrice, the tens words and compounds.
  - New, single years: with a windowed assertion, only since/from start, until/till/through end, in/during y for a y-y window, or a backed PUBLICATION year. A cited publication's year never backs a year without its PUBLICATION assertion.
  - Count binding: a stated count must name its own measure.
  - New, count backstop: naming the count measure requires its verified value as a COUNT.
  - New, implied ranks: superlative, ordinal and comparative wording needs a backed RANK_POSITION with that rank; wording that cannot be checked is never backed. Such wording is the RANK measure.
  - Unchanged: single names, windows, researchers, works and titles, measures, relational wording from vectors.
- Rule 4, status order: malformed, then CONFLICTING, then UNSUPPORTED (no backing or any text failure, the new rules included), then PARTIALLY_SUPPORTED, then VERIFIED.

ABSTENTION BEHAVIOR: unchanged.

ASSUMPTIONS:
- F3 applies to every backed windowed assertion, not only count-bearing ones: RANK_POSITION, the pairwise kinds, and an edge with a null value. A rank or relation stated for a narrower year is as wrong as a count.
- Cited publication-fact years were removed for all claims with assertions, so PUBLICATION-only claims are covered too. Descriptive claims keep the old year pool; they are at most PARTIALLY_SUPPORTED.
- Comparisons with another researcher are an implied rank that cannot be checked. Claim-shape-v1 states one count per claim, so a comparison cannot be verified.
- I added "zero", ordinals up to "twentieth", ordinal compounds, and the "tops/heads/leads the list" idioms. None of them adds an exclusion.
- Each new failure gives UNSUPPORTED, consistent with the other text failures.

RISKS AND KNOWN FAILURE MODES (updated):
- Lexical limits (fail-open):
  - Rank paraphrases outside the rule list ("nobody comes close", "unparalleled", "dominates the ranking", "ranks among the top") are not read.
  - A superlative's scope ("the most coauthors in the quantum community") is not checked against the RANK_POSITION's global ranking.
  - "top collaborator" accepts a rank of any collaborator-family metric: distinct coauthors, total coauthor occurrences, or weighted degree.
  - VERIFIED still means "passed claim-text-v1", not "proven".
- Fail-safe false positives (labelled UNSUPPORTED):
  - "the most cited paper", "the largest component", "was the first to";
  - "once" used as a conjunction;
  - "no coauthors" for a value of 0 ("zero" works);
  - "more than one community";
  - "as of 2026", which is read as a count;
  - a text that names a measure without its value;
  - edge first- and last-year sentences ("first coauthored in 2016") with a windowed edge assertion.
- Real-LLM fail-closed risk rises. The prompt states every rule, but the real Bedrock path is untested.
- Carried over:
  - F4 (a single-word topic after "about" abstains);
  - no store re-check for edge, path or publication facts;
  - the burned query ID after an answer-write failure;
  - the CommunityReader gap.

MANUAL ACTION REQUIRED:
- code-reviewer re-review in a fresh context, scoped to F1-F3 and this diff.
- After ratification, freeze answer-synthesis-v1, its schema, and the claim-verification-v1 and claim-text-v1 labels; any later change bumps the version.
- The human ratifies and commits; agents do not commit.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: retrieval and groundedness evaluation, code review
```
