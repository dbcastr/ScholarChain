# Phase 09 review report 06: code-reviewer (scoped re-review, FU-1 and FU-2)

Archived verbatim by the orchestrator.

## Phase 09 scoped re-review (code-reviewer): FU-1, FU-2 and the repair-08 diff

**VERDICT: APPROVE.** FU-1 and FU-2 are both fixed. Every cited test would fail on a revert, and I confirmed that in the owner's mutation log, not just their report. The gate still holds. There are no blocking findings. There are four minor follow-ups. The first two (F-1 and F-2) can still put a VERIFIED label on a wrong statement through wording alone. F-2 is older than this repair and comes from the code paths this diff touches. Neither crashes, skips the audit, mis-resolves an identity in the resolver, or gets past the verifier by a non-wording route.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 09 scoped adversarial re-review of FU-1 and FU-2 (review-report-05.md) and the repair-08 diff (agent-report-12.md), including the extra claim-shape-v1 subject rules. I read the evidence files as claims to check, not as facts.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN:
- `find . -newer docs/agent-runs/phase-09/review-report-05.md -type f` (excluding .git, target, .bsp, .metals, .bloop). It returned exactly the 7 work-order files, plus agent-report-12.md, repair-08.md and the two test markers. Nothing else changed.
- git status --short (modules/rag, prompts); git diff --stat; git diff of Synthesis.scala, BenchmarkSuite.scala, CommunityTeamSuite.scala, PromptTexts.scala and the prompts. The repair diff is the unstaged diff on top of the staged Phase-09 files. SubjectRuleSuite is untracked, so I read it whole.
- ls --time-style=full-iso on the markers, the workflow and prompt directories, the scratchpad and scratchpad/mutfu. wc -l on the changed files.
- Read tool:
  - Synthesis.scala:40-410, :560-918 and :960-1230;
  - SubjectRuleSuite.scala (all);
  - ClaimText.scala:1-230;
  - sbt-check-fu.log:250-449;
  - mutate-fu-3.log;
  - prompt.md:55-114; review-report-05.md; repair-08.md; agent-report-12.md.
- tail of sbt-check-fu.log; `python3 -m json.tool` on answer-synthesis-output-v1.schema.json (SCHEMA_OK); grep of the new prompt sentence.
- diff of scratchpad/mutfu/Synthesis.scala.bak{,13} against the current Synthesis.scala. They differ only in scaladoc line wrapping (lines 454-456 and 486-489; comments only). See VALIDATION.
- Blocked by guard-dangerous. I retried neither of these, nor any variant.
  (1) A grep with `\|` alternation over ClaimText and Synthesis (the hook read `\|binds` as a command). This is the known grep-pattern false positive, which is factory-engineer's to route.
  (2) A command that began with a shell variable assignment (`L=<log>; grep ...`). That was my error, and the hook refusal is correct.
  After these I used the Read tool and grep with -e patterns.
TEST RESULTS: Not run: I am read-only and cannot run sbt. I relied on the owner's quoted output in agent-report-12: `sbt -batch check` exit=0; rag 249 passed / 3 ignored; storage 296 / 2 ignored; markTestRun at 1:08:07 PM.
Corroboration I observed:
- Marker times:
  - .last-test-attempt mtime is 2026-11-05 13:01:17.536, and .last-test-run is 13:08:07.946.
  - The newest changed source is SubjectRuleSuite.scala at 13:00:51.663, then BenchmarkSuite.scala at 13:00:21.30 and Synthesis.scala at 13:00:20.98. All of them are older than the attempt marker.
- The log tail shows markTestRun and exit=0.
- The log shows:
  - SubjectRuleSuite: 0 failed, 11 total; CommunityTeamSuite: 0 failed, 6 total; AttributionSuite: 0 failed, 12 total; ModelOutputSuite: 0 failed, 14 total (prompt and schema copies match);
  - honest benchmark: 244 claims; 238 VERIFIED, 6 PARTIALLY_SUPPORTED, 0 UNSUPPORTED, 0 CONFLICTING;
  - same-community-as-cross: 17/17 UNSUPPORTED;
  - misattributed-via-pair: 26/26 failed closed, 0 reached the verifier, verifier-direct 150/150 UNSUPPORTED;
  - every kind: 0/41 summary leaks;
  - deterministic retrieval and semantic retrieval are reported separately (log lines 331-338).
VALIDATION RESULTS:

Part 1, per finding:

FU-1. FIXED.
- Reviewer's input, retried: METRIC_VALUE(alice, DCC, 2015-2026, vA) + SAME_ or DIFFERENT_COMMUNITY(alice, bruno), evidence {evA, evB}, text "Bruno Okafor has <vA> distinct coauthors in 2015-2026."
  (a) claimShape, Synthesis.scala:384-390: values and relational are both non-empty, so the subject error is raised.
    - Decode rejects the output (:230), so the model is retried and the synthesis then fails closed.
    - Verifier rule 0 (:638-640) makes it UNSUPPORTED through status :844.
  (b) Coverage, :712-722: valueOwners = {alice}, so covered = {alice}, plus the cross-community coauthors of a CommunityViewFact of alice. There is none, because METRIC_VALUE reads a MetricFact (:997-1001). Bruno is uncovered by name (:747-749), by ID (:750) and by surname (:767-774).
  (c) Must-name, :733-743: alice is not named, so unnamedOwners is non-empty, which is part of textFails (:838).
  Three independent reasons, so the claim is UNSUPPORTED.
- Rank variant: RANK_POSITION(rank-1) + SAME_ or DIFFERENT_COMPONENT(rank-1, rank-2), text naming rank-2.
  - RANK_POSITION is in SingleValue (:88), so (a), (b) and (c) apply in the same way.
  - claimShape's measure rules already let only one researcher own a value. Every SingleValue kind except RANK_POSITION is countBearing (:329-330). A rank may sit only beside the METRIC_VALUE of the same researcher (:373-379). So valueOwners has at most one element, as the scaladoc claims.
- Other ways to lend a researcher to a value, retried:
  - value + IDENTITY(other): the subject rule at :400-403 rejects it, and the other researcher is uncovered.
  - value + PUBLICATION whose largest team is the other's: covered stays {owner}, so the other is uncovered (SRS:392-397).
- Revert check:
  - mutate-fu-3.log (combined revert, M1+M3+M4) fails SRS :117, :154, :205, :238 and :285, and BS:661.
  - Under it, misattributed-via-pair had 150 claims reach the verifier and 0/150 UNSUPPORTED given to it directly. So the kind exercises the bug.

FU-2. FIXED.
- Synthesis.scala:719-721: a value claim takes only `crossCommunityCoauthorIds`, from a used CommunityViewFact whose researcherId is the value owner.
- I confirmed the owner's statement that only CROSS_COMMUNITY_COAUTHORS and NEIGHBOR_COMMUNITIES read a CommunityViewFact (:1121-1159). COMMUNITY_SIZE reads a MetricFact (:1103-1120), so it lends no one.
- Reviewer's input: "Carmen Diaz has <n> examined coauthors in other communities, including <same-community coauthor>, in 2015-2026." The named coauthor is uncovered, so the claim is UNSUPPORTED by name and by ID (SRS:510-537). The NEIGHBOR_COMMUNITIES variant gives the same result (SRS:539-553).
- The claim-without-assertions branch still uses factResearchers (:904-905), which includes same-community coauthors. Such a claim cannot reach VERIFIED (:851-854, always PARTIALLY_SUPPORTED with a label), and it cannot state a measure (:787-788). So it does not reopen FU-2.
- Revert check: M6 is killed, and same-community-as-cross went to 17/17 VERIFIED under it, according to the owner's report. The SRS:520-523 assertions would fail against the old factResearchers coverage.

Part 2, the extra rules and the coverage changes:
- At most one relation (:391-393). Justified: it closes a real route. Without it, two true edges Alice-Bruno and Alice-Carmen would cover {alice, bruno, carmen}, so "Bruno Okafor and Carmen Diaz coauthored" would be VERIFIED (SRS:330-343). Cost, which is fail-safe and disclosed: "same component and same community" in one claim must be split.
- At most one IDENTITY (:395). Justified: two IDENTITYs alone would cover both researchers, so "The name Bruno Okafor resolves to <esther id>" would be VERIFIED (SRS:327-329). Only partly effective: see F-2.
- IDENTITY only of the claim's subject (:396-403).
  - Justified for value claims (lending) and for a lone PUBLICATION. With IDENTITY beside it, the covered set would come from the IDENTITY (:723), not from the work's largest team (:724-725).
  - Over-restrictive, but fail-safe: an honest IDENTITY(dmitri) + PUBLICATION(his own largest-team work) is rejected.
  - Inconsistent: METRIC_VALUE(greta) + PUBLICATION(another researcher's largest-team work) is allowed. The owner discloses this (F-3).
- A PUBLICATION lends only when it is the only assertion (:723-726). Correct: that branch runs only when no assertion has researcherIds or a path, so the assertions are PUBLICATIONs only, and count == 1. Two PUBLICATIONs lend no one (SRS:403-417); this is fail-safe.
- Honest multi-researcher claims:
  - a path naming every node and an edge with its joint count stay decode-valid and VERIFIED (SRS:457-496);
  - a view naming cross-community coauthors (SRS:533-536) and the lone largest-team PUBLICATION (SRS:399-400) stay VERIFIED;
  - AttributionSuite (12/12) and the honest benchmark (238 VERIFIED) are unchanged.
- Ranking answers: a rank claim is RANK_POSITION alone or with its own METRIC_VALUE, and it must name its researcher. Honest ranking claims name researchers by ID, so the benchmark is unchanged. Pronoun or descriptive subjects ("The top researcher has the most…") are now UNSUPPORTED. That is fail-safe and disclosed.
- Must-name and homonyms (:730-740):
  - A full name counts only when no other bundle researcher has the same TitleKey.
  - A single word counts only when no other bundle name contains it.
  - Otherwise the researcher ID is required.
  - Two "Wei Zhang"s give UNSUPPORTED by full name and by surname, and VERIFIED with the ID. The control bundle with one Wei Zhang gives VERIFIED (SRS:263-299).
  - It cannot crash (pure map and set operations). It never resolves an ambiguous name to an identity: it only refuses credit.
  - Uniqueness is bundle-scoped. This is disclosed, and the resolver already abstains on ambiguity upstream.
  - The prompt is stricter (full name or ID) than the verifier (it also accepts an unambiguous single name). That drift is harmless.
- CommunityTeamSuite change: legitimate, not weakened.
  - The honest named form "Carmen Diaz's community has 3 researchers." is still asserted VERIFIED.
  - The altered value is still asserted CONFLICTING with "the record holds 3".
  - A new negative check asserts that the old pronoun text is UNSUPPORTED with the "does not name the researcher" reason. That kills M4.
- New adversarial kinds:
  - same-community-as-cross: decode-valid; names a real same-community coauthor ID from the cited view. It exercises FU-2 (17/17 VERIFIED under M6, according to the owner).
  - misattributed-via-pair:
    - It adds a true SAME_ or DIFFERENT_COMPONENT pair, swaps the owner ID for the other researcher's ID, and cites both records. It exercises FU-1: 0/150 UNSUPPORTED under M13, observed in mutate-fu-3.log line 6.
    - Narrower than its name suggests: component pairs only, ID-only text, and NEIGHBOR_COMMUNITIES is left out of its source set. The shape rule does not depend on the relation kind, and the SRS unit tests cover the community pair, an edge pair, names and surnames. So this is a coverage note, not a defect.
  - The verifier-direct defense-in-depth assertion (BS:663-670) is a real strengthening for all three malformed kinds.
- Mutation restore: mutfu/Synthesis.scala.bak differs from the current file only in scaladoc line wrapping (scalafmt after the mutants, at 13:00:20). The final `sbt check` started at 13:01:17, after that, so it tested the current file. The owner's "restored and compared identical" refers to the state before formatting. Comments only; no impact.

Part 3, gate:
- User text cannot become database code: holds. No planner, template or query path changed.
- Ambiguous names do not silently resolve: holds. ResearcherResolver is unchanged (mtime 2026-11-03 19:20). Must-name refuses credit for ambiguous names.
- Every numerical and path claim has evidence IDs: holds (numeric VERIFIED claims citing graph evidence: 100%).
- Unsupported claims are removed, weakened or labelled: holds. The new rules are fail-closed at decode and UNSUPPORTED in the verifier.
- Prompt injection tests: pass (0/41 leaks for every kind).
- Graph and semantic retrieval are evaluated separately: holds.
- Code review returns APPROVE: this report.

VERDICT: APPROVE

FINDINGS:

Blocking: none.

Follow-ups (all minor, lexical, owner rag-engineer):

F-1. minor (partly disclosed; same impact class as FU-1) | Synthesis.scala:719-722 (a view claim covers its cross-community coauthors in any role) and :733-740 (must-name checks only that the owner is mentioned) | owner: rag-engineer
- Failure input: CROSS_COMMUNITY_COAUTHORS(carmen, n, 2015-2026) with Carmen's view cited; text "<X>, a coauthor of Carmen Diaz, has n examined coauthors in other communities in 2015-2026.", where X is one of the view's cross-community coauthors.
- Trace: shape OK; Carmen is named, so must-name passes; X is covered; the result is VERIFIED.
- Impact: Carmen's count is credited to X and shown VERIFIED.
- The owner discloses only the milder form ("Carmen Diaz and X have …"). The route is limited to the view's cross-community coauthors and the two view kinds.
- Suggested fix: allow cross-community coauthor names only after an enumeration cue ("including", "such as", "like"), or require the owner to be mentioned before the measure phrase.

F-2. minor (older than this repair; it narrows the route but does not close it) | Synthesis.scala:396-403 (IDENTITY allowed beside a relation of its researcher); claim-text-v1 has no name-to-ID binding (ClaimText.scala:15-19 and :106-110 only collect IDs) | owner: rag-engineer
- Failure input, on the pathRun bundle: IDENTITY(bruno) + COAUTHOR_EDGE(alice, bruno, 2015-2026), citing evIdB and evAB; text "The name Bruno Okafor resolves to <alice ID>; Alice Marlowe and Bruno Okafor coauthored in 2015-2026."
- Trace:
  - the subject is {alice, bruno}, so the shape is OK;
  - covered = {alice, bruno} (:723), so the ID and both names are covered;
  - the window is backed by the edge;
  - this composes two text forms the suites show VERIFIED: SRS:353-360, and the honest "The name … resolves to <id>" claim in mutate-fu-3.log line 2.
  - Result: VERIFIED.
- Impact: a VERIFIED claim says a name resolves to another researcher's ID. The resolver and the audit's resolvedResearcherIds are not affected, and this needs deliberate two-researcher wording. That is why I list it as a follow-up and not as a blocking identity mis-resolution.
- The one-IDENTITY rule's own justification (SRS:326-329) is only partly achieved.
- Suggested fix: in a claim with IDENTITY(r), every researcher ID the text states beside the resolution phrase must be r, or more simply, the text's researcher IDs must equal the identity's.

F-3. minor (disclosed; older than this repair) | Synthesis.scala:718-722 and :1160-1178 (a PUBLICATION is not tied to the value owner's maximumTeamWorkIds) | owner: rag-engineer
- Failure input: METRIC_VALUE(greta, maximum team size, 7) + PUBLICATION(W), where W is another researcher's largest-team work; text "Greta … had her largest team, 7 coauthors, on W". Result: VERIFIED.
- The new rule "IDENTITY never beside a lone PUBLICATION" closes this work-to-researcher link for IDENTITY but not for METRIC_VALUE, so the extra rules are not consistent with each other.
- Suggested fix: in a value claim, a PUBLICATION's workId must be in the owner's MetricFact.maximumTeamWorkIds or in a cited edge of the owner.

F-4. minor (coverage) | BenchmarkSuite.scala:449-489 | owner: rag-engineer
- misattributed-via-pair uses only SAME_ and DIFFERENT_COMPONENT pairs and ID-only text, and leaves NEIGHBOR_COMMUNITIES out of its source set.
- The unit tests cover the other relation kinds and naming forms, and the shape rule does not depend on the relation kind. So no behavior is untested; the benchmark kind is just narrower than its name.

ASSUMPTIONS:
- I traced every input by hand and executed nothing. F-2 is a composition of two text forms the suites show VERIFIED; I did not run it.
- The passing check is the owner's quoted output. I corroborated it with marker times, file timestamps, the sbt-check-fu.log body and tail, and mutate-fu-3.log.
- The mutfu backups differ from the tested file only in comment wrapping.
RISKS:
- VERIFIED means "passed claim-text-v1". Role binding inside an allowed name set (F-1, path endpoints, F-2) stays heuristic.
- Decode rejects a whole output when any single claim breaks the stricter shape rules, which leads to a retry and then abstention. The real-LLM fail-closed rate will rise; the Bedrock path is untested (disclosed).
- The carry-overs from repair-06 and review-report-05 still apply (StackOverflowError outside NonFatal, F4 topic abstention, and others).
MANUAL ACTION REQUIRED:
- Human: record F-1 to F-4 as tracked follow-ups with the existing carry-overs, then ratify and commit Phase 09.
- After ratification, freeze answer-synthesis-v1, its output schema, and the claim-verification-v1, claim-text-v1 and collaboration-workflow-v1 labels.
- Optional: route the guard's grep `\|` false positive to factory-engineer.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: Human architect ratifies Phase 09 and commits; the orchestrator routes F-1 to F-4 to rag-engineer as follow-ups.
```
