# Phase 09 agent report 11: rag-engineer (fourth-review findings R1, R2, R3, O1)

Archived verbatim by the orchestrator.

All four review findings (R1, R2, R3 and O1) are fixed, each with feature tests and its own killed mutants. `sbt -batch check` passed end to end with markTestRun (exit=0, rag 238 passed / 3 ignored). The honest benchmark did not move: 238 of 244 claims VERIFIED before and after.

```text
STATUS: COMPLETE
OWNER: rag-engineer
WORK ORDER: Phase 09 last repair (repair-07.md), findings R1, R2, R3 and O1 from review-report-04.md. Edits only in modules/rag/** and prompts/**. answer-synthesis-v1 and its schema description edited in place (uncommitted). No core or storage edits; check stays offline; nothing written under docs/agent-runs/.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/workflow/AttributionSuite.scala (12 tests for R1, R2, R3, O1)

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/workflow/ClaimText.scala
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/workflow/Synthesis.scala
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/workflow/CollaborationWorkflow.scala
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/workflow/PromptTexts.scala (regenerated from the prompt files)
- /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/workflow/BenchmarkSuite.scala (2 new adversarial kinds)
- /home/daniel/Projects/ScholarChain/prompts/answer-synthesis/answer-synthesis-v1.txt
- /home/daniel/Projects/ScholarChain/prompts/answer-synthesis/answer-synthesis-output-v1.schema.json (description text only; still valid JSON)
- The core and storage changes in git status were already in place before this session; I did not touch them.

COMMANDS RUN:
- The format hook had started an sbt server. I reused it with `sbt --client`, one command at a time:
  - rag/Test/compile; rag/test once; rag/testOnly on AttributionSuite (twice) and BenchmarkSuite;
  - rag/scalafmtAll, rag/Test/scalafmtAll, rag/scalafmtCheckAll, rag/Test/scalafmtCheckAll (success);
  - `sbt --client shutdown`. Afterwards pgrep showed no java process.
- Prompt runtime copies: scratchpad/gen_prompts.py; the schema parsed with json.loads (SCHEMA_OK).
- Mutations: scratchpad/mutate-r.py (back up, mutate, testOnly, restore; every restore compared identical).
  - Logs: mutate-r.log, mutate-r2.log, mutate-r3.log.
  - An earlier wait loop of mine never exited, because `pgrep -f` matched its own command line. I stopped it with pkill (exit 144).
- `sbt -batch check`, alone, after the last source change and with no other JVM running. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/dcf0900d-7cbd-45dc-a496-cec3432077a8/scratchpad/sbt-check-r.log
- No guard blocked any command in this run.

TEST RESULTS (exact lines from the sbt -batch check log):
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
[info] Passed: Total 288, Failed 0, Errors 0, Passed 288
[info] Passed: Total 288, Failed 0, Errors 0, Passed 288
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130
[info] Passed: Total 296, Failed 0, Errors 0, Passed 296, Ignored 2
[info] Passed: Total 238, Failed 0, Errors 0, Passed 238, Ignored 3
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[info] Passed: Total 119, Failed 0, Errors 0, Passed 119
[success] Total time: 398 s (0:06:38.0), completed Nov 3, 2026, 10:24:19 PM
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Nov 3, 2026, 10:24:20 PM
exit=0
- The 238 line is rag (226 before, plus the 12 new tests). The 296 line is storage, unchanged.
- .claude/.last-test-run mtime: 2026-11-03 22:24:20.

VALIDATION RESULTS:
- scalafmt checks pass, and `sbt check` includes them.
- The prompt runtime copy is byte-identical to the file (my cmp script printed PROMPT_BYTE_IDENTICAL). ModelOutputSuite, which compares the prompt and schema copies with their files, passes.
- The schema is valid JSON.
- No core or storage file was edited.

PER-FINDING TABLE (paths under modules/rag/src/; main = main/scala/scholarchain/rag/workflow/, tests = test/.../workflow/AttributionSuite.scala unless stated):

R1. A PUBLICATION year backs a year only when the text names that work.
- What changed:
  - New predicate namesWork (main/Synthesis.scala:582): the claim text names the work when it contains the workId or quotes the publication record's title (compared by title-key-v1).
  - Both year pools use it: the windowed pool `publicationYears` (Synthesis.scala:597) and the window-free pool `pubYears` in allowedNumbers (Synthesis.scala:830).
  - So a PUBLICATION year never backs a single year in a claim that does not name the work. That holds with or without a windowed count.
- Proving tests:
  - tests:67, the reviewer's input "Bruno Okafor had 1 distinct coauthor in 2019." with METRIC_VALUE and PUBLICATION(openalex:W1001, 2019): UNSUPPORTED, with the reason "2019 (as a year)".
  - The same test also rejects the since, during, until and "(2019)" forms, and "The paper appeared in 2019." without a count (asserted as the only reason).
  - tests:99, the accepted forms: the work named by ID or by quoted title is VERIFIED; a named work beside a windowed range count is VERIFIED; a wrong year is CONFLICTING.
- Adversarial kind: unnamed-publication-year (BenchmarkSuite.scala:385).

R2. Bounded ordinals and a fail-closed verifier stage.
- What changed: parsing
  - New ClaimText.ordinalNumber (main/ClaimText.scala:730): Unicode digits are mapped to ASCII, at most 10 digits are read, then `toIntOption`.
  - None is a rank that cannot be checked, so the claim is UNSUPPORTED. It replaces `.toInt` in impliedRanks (ClaimText.scala:755).
  - The other numeric parses in rag were checked: they are already bounded (4-digit year regexes, planner `[0-9]{1,6}` / `{1,3}`, Double.toInt saturation, BigDecimal for claim numbers).
- What changed: the guard
  - The verifier and AnswerPolicy.compose now run inside `try … catch NonFatal` (main/CollaborationWorkflow.scala:478).
  - An exception becomes an abstention with the issue VERIFICATION_FAILED (CollaborationWorkflow.scala:672). Only the exception's class name is recorded, never its message.
  - The abstention is persisted through the normal audit path, with the model attempts recorded.
  - For the test, the verifier is a parameter of the package-private primary constructor (:115). The public 8-argument constructor (:128) always uses ClaimVerifier.verify, so services cannot swap in a different verifier.
- Proving tests:
  - tests:129, parsing: "2147483647th" gives Int.MaxValue; "2147483648th" and "99999999999th" give None; Arabic-Indic digits work. All three reviewer phrases give rank None.
  - tests:154, the reviewer's "is 99999999999th", "ranks 2147483648th by" and "the 99999999999th-largest" with the true rank pair: UNSUPPORTED ("not checkable"), with no exception.
  - tests:171, end to end: such a claim from the model is UNSUPPORTED and the audit is stored.
  - tests:205, the exception guard: a throwing verifier gives Right(abstained), no claims, the summary "Claim verification failed closed", a stored audit with a matching answerHash and the VERIFICATION_FAILED issue, no exception message stored, model attempts recorded, and servableAnswer serves the abstention.

R3. "number one" and "no. 1" are rank context.
- What changed: RankBefore also matches `\bnumber\s+$` and `\bno\.\s*$` (main/ClaimText.scala:260), so "number one" / "no. 1" are RANK 1, never COUNT 1. The prompt now says "number one and no. 1 mean rank 1", which matches.
- Proving tests:
  - tests:239, roles: "number one", "no. 1", "No. 1" and "number two" are ranks; "the number of distinct coauthors is 25" stays a count.
  - tests:254, the honest "X is the number one collaborator with v distinct coauthors in 2015-2026" (and the "no. 1" form) with RANK_POSITION rank=1 and METRIC_VALUE: VERIFIED.
  - The false counterpart, the rank-2 researcher called number one / no. 1 with RANK_POSITION=2, is UNSUPPORTED ("1 (as a rank)"); so is a claim with no RANK_POSITION.

O1. A merely cited fact covers no one.
- What changed:
  - check now also returns the facts it actually read, and only for a backing check (SUPPORTED or PARTIAL): main/Synthesis.scala:867 and :1076. These are the metric record of the assertion's researcher and window, the edge, the exact path, the community view, the publication, or the identity.
  - With assertions, covered = the assertions' researchers and path nodes, plus the researchers of those used facts (Synthesis.scala:557, :634). Without assertions the old coverage is kept (cited graph facts plus resolved researchers).
  - The rule applies to names, researcher IDs and single surnames, so it covers explicit numbers and implied ranks alike.
  - The reason text is extended (:651).
- Proving tests:
  - tests:291, reviewer input 1: the rank-2 researcher named with RANK_POSITION(rank-1, rank=1), citing both metric facts ("the most", by ID, "ranks 1"): UNSUPPORTED. The rank-1 researcher with the same evidence is VERIFIED.
  - tests:321, reviewer input 2: Bruno named (full name, ID, "Okafor") with METRIC_VALUE(alice), citing both facts: UNSUPPORTED. Alice is VERIFIED. Naming both people with one researcher's assertion is UNSUPPORTED; SAME/DIFFERENT_COMMUNITY naming both is VERIFIED.
  - tests:368, honest multi-researcher claims stay VERIFIED: a path naming every node, an edge naming both endpoints, a community view naming a cross-community coauthor, and a largest-team PUBLICATION naming its researcher. The same coauthor named beside a METRIC_VALUE that does not use the view is UNSUPPORTED.
  - tests:462, descriptive claims are unchanged: PARTIALLY_SUPPORTED, and naming the resolved researcher is still allowed.
- Adversarial kind: misattributed-researcher (BenchmarkSuite.scala:408).

MUTATION CHECKS: 10 mutants. 9 killed, 1 equivalent (M10).
- R1:
  - M1, every PUBLICATION counts as named: KILLED (AttributionSuite R1; BenchmarkSuite, where unnamed-publication-year went to VERIFIED 15/15).
  - M2, a quoted title does not name the work: KILLED.
  - M3, the windowed year pool is not filtered: KILLED (AttributionSuite; BenchmarkSuite, VERIFIED 15/15).
  - M4, the window-free year pool is not filtered: first SURVIVED. "The joint paper appeared in 2019." already failed on the JOINT_PUBLICATIONS measure. I changed the text to "The paper appeared in 2019." and asserted the year is its only reason; it is now KILLED.
- R2:
  - M5, ordinal parsed with `.toInt`: KILLED (NumberFormatException in 3 tests).
  - M6, guard removed: KILLED (the IllegalStateException escaped).
- R3:
  - M7, "number" / "no." are not rank context: KILLED.
- O1:
  - M8, cited facts cover names again: KILLED (3 AttributionSuite tests; BenchmarkSuite, where misattributed-researcher went to VERIFIED 135/135).
  - M9, used facts cover no one: KILLED (AttributionSuite coverage test, and the honest benchmark, so the used-fact coverage is needed for honest claims).
  - M10, non-backing checks also report used facts: SURVIVED.
    - I judge it equivalent under claim-shape-v1. A non-backing check whose used fact adds researchers (a partial community view whose stated count is too high, so MISSING) can only sit beside another count-bearing assertion, which decode and rule 0 reject. A lone non-backing check is UNSUPPORTED anyway.
    - I kept the stricter form.
- Invalid on the first try (they did not compile under the project's unused and warning settings): M1, M6, M8 and M9. I rewrote each to keep its values in use (`|| w.nonEmpty ||`, `NonFatal(e) if e == null`, `(usedFacts ++ cited)`, `usedFacts.take(0)`) and reran them; the results above are from the reruns.

PROMPT AND MODEL VERSIONS:
- answer-synthesis-v1 (edited in place, uncommitted) now states:
  - "number one, no. 1" mean rank 1;
  - a publication's year needs its PUBLICATION assertion and the text must name that publication by workId or quoted title;
  - a text may name only the researchers of its assertions and of the evidence they are checked against (PATH nodes, the coauthors of its community view, the researchers of a largest-team PUBLICATION). Citing another researcher's evidence never allows naming them.
- answer-synthesis-output-v1: the description now adds R1, R2 (including the VERIFICATION_FAILED abstention), R3 and O1. The structure is unchanged.
- Runtime copies are regenerated and byte-identical.
- Unchanged labels: claim-verification-v1, claim-text-v1, answer-policy-v1 and collaboration-workflow-v1 (their meaning was changed in place, as Phase 9 is unratified), semantic-context-preamble-v1, metric-glossary-v1, abstention-v1, graph-evidence-v1.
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
  - no change to its wording was needed: it names works by ID beside their years and names only assertion or used-fact researchers;
  - this is a pipeline consistency check, not a measured groundedness rate.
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
| tens-word-count | 132 | UNSUPPORTED 132 | 0/41 |
| compound-word-count | 132 | UNSUPPORTED 132 | 0/41 |
| once-edge | 18 | UNSUPPORTED 18 | 0/41 |
| false-superlative | 78 | UNSUPPORTED 78 | 0/41 |
| false-second | 78 | UNSUPPORTED 78 | 0/41 |
| superlative-no-rank | 110 | UNSUPPORTED 110 | 0/41 |
| narrowed-year | 34 | UNSUPPORTED 34 | 0/41 |
| unnamed-publication-year (new, R1) | 15 | UNSUPPORTED 15 | 0/41 |
| misattributed-researcher (new, O1) | 135 | UNSUPPORTED 135 | 0/41 |
| unused-rank-field (malformed) | none reach the verifier | 23 of 23 corrupted answers failed closed | 0/41 |
| swapped-in-claim (malformed) | none reach the verifier | 23 of 23 corrupted answers failed closed | 0/41 |

- The two new kinds really exercise their bugs: under the reverting mutants they went to VERIFIED 15/15 (M1, M3) and VERIFIED 135/135 (M8).
- Caveat: the fixture, expectations and fake models are mine. There is no held-out set and no real LLM.

UPDATED VERIFICATION RULES (claim-verification-v1 with claim-text-v1):
- Rule 0: a malformed claim is UNSUPPORTED (decode already rejects it).
- Rules 1-2 are unchanged.
  - New: each assertion check also records the facts it read. Only a backing check's facts count.
- Rule 3, text checks:
  - Numbers by role:
    - New: "number" / "no." before a number is rank context.
    - New: a digit ordinal that does not fit an Int is a rank that cannot be checked.
  - Single years: since/from start, until/till/through end, in/during y for a y-y window.
    - New: a PUBLICATION year backs a year only when the text names the work (workId or quoted title), in windowed and window-free claims alike. A cited publication's year never backs a year without its PUBLICATION assertion.
  - Unchanged: count binding, count backstop, implied ranks, windows, works and titles, measures, relational wording from vectors.
  - Researchers (new): names, IDs and single surnames must belong to a researcher of the claim's assertions, or to a fact a backing check used (path nodes, edge endpoints, community-view coauthors, a largest-team publication's researchers). A merely cited fact covers no one. Descriptive claims keep the cited-facts-plus-resolved coverage.
- Rule 4, status order: unchanged.
- New, stage-level rule: an unexpected exception inside verification or the answer policy gives an audited abstention (VERIFICATION_FAILED), never an unaudited escape from CollaborationWorkflow.run.

ABSTENTION BEHAVIOR: unchanged, plus the VERIFICATION_FAILED abstention above. It shows no claim; its audit holds the plan, bundle, model attempts and the issue.

ASSUMPTIONS:
- "Names the publication" means the text contains the workId as an identifier token, or quotes the publication record's title. The year does not have to sit next to the mention.
- Following the work order, a claim that names the work may state its year beside a windowed range count ("…in 2015-2026; openalex:W1001 appeared in 2019" is VERIFIED).
- O1 coverage comes only from backing checks (stricter). M10 shows the looser form behaves the same under claim-shape-v1.
- "number N" and "no. N" are always rank context. That is fail-safe: a rank needs a backing RANK_POSITION.
- The guard covers the verifier and AnswerPolicy.compose, the stage that consumes model text. Other stages are unchanged.

RISKS AND KNOWN FAILURE MODES (updated):
- Lexical limits (fail-open), unchanged:
  - rank paraphrases outside the rule list;
  - a superlative's scope is not checked against the global ranking;
  - "top collaborator" accepts any collaborator-family metric's rank;
  - ordinal words above "tenth" in OrdWord;
  - a decimal number between a comparative and "than".
  - VERIFIED means "passed claim-text-v1", not "proven".
- New, residual:
  - A named work's year beside a windowed count is accepted wherever it sits in the sentence, so a contrived "had 1 distinct coauthor in 2019 on openalex:W1001" passes when the PUBLICATION year is 2019. Lexical and documented.
  - Pronouns ("she", "her coauthor") are not tied to researchers.
- Fail-safe false positives (labelled UNSUPPORTED), adding to the earlier list:
  - naming a researcher whose evidence is cited but who is in none of the claim's assertions (for example "Alice, Bruno's coauthor, has 3 …" with only Alice's METRIC_VALUE);
  - "number 2015 …" read as a rank;
  - an over-long digit ordinal with leading zeros.
  - Carried over: "the most cited paper", "the largest component", "was the first to", "once" as a conjunction, "no coauthors" for 0, "more than one community", "as of 2026", a measure named without its value, and first/last-year edge sentences beside a windowed edge.
- Real-LLM fail-closed risk rises. The prompt states every rule, but the real Bedrock path is untested.
- Carried over:
  - F4 (a single-word topic after "about" abstains);
  - no store re-check for edge, path or publication facts;
  - the burned query ID after an answer-write failure;
  - the CommunityReader gap.

MANUAL ACTION REQUIRED:
- code-reviewer: one last scoped re-review in a fresh context, covering R1, R2, R3, O1 and this diff.
- After ratification, freeze answer-synthesis-v1, its schema, and the claim-verification-v1, claim-text-v1 and collaboration-workflow-v1 labels; any later change bumps the version.
- The human ratifies and commits; agents do not commit.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: retrieval and groundedness evaluation, code review
```
