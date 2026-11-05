# Phase 09 review report 05: code-reviewer (final review, R1-R3 and O1 scope)

Archived verbatim by the orchestrator.

## Phase 09 final review (code-reviewer): R1, R2, R3, O1 and the repair diff

**VERDICT: APPROVE.** The gate still holds. R1, R2 and R3 are fixed. O1 is fixed for both failure inputs in review-report-04, and every cited test would fail on a revert. There are no blocking findings.

There are two follow-ups, both minor and undisclosed by the owner. FU-1 matters most: it reaches the same impact as O1 (a value or rank credited to the wrong researcher and shown VERIFIED) by a route that O1's specified fix leaves open. Under your calibration it counts as a text-level gap, but the human should record it as a tracked follow-up, not as closed.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 09 final scoped review of R1, R2, R3 and O1 (review-report-04.md) and the latest repair (repair-07.md, agent-report-11.md). I read the evidence files as claims to check, not as facts.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN:
- ls / find:
  - `find . -newer docs/agent-runs/phase-09/review-report-04.md` (excluding target, .git, .bsp, .metals, .bloop) returned exactly the 9 work-order files, plus agent-report-11.md, repair-07.md and the two test markers. Nothing else changed.
  - ls --time-style=full-iso on the markers, the workflow and prompt directories, the scratchpad, and scratchpad/mutr.
- wc -l on the changed files.
- diff of scratchpad/mutr/{ClaimText,CollaborationWorkflow,Synthesis}.scala.bak against the current sources: all three identical. The mutation restores left the tested state in place.
- cat of answer-synthesis-v1.txt; `python3 -m json.tool` on the output schema (SCHEMA_OK).
- grep:
  - "ClaimText" in CollaborationWorkflow, Answer, ModelPort, Evidence and Synthesis;
  - "ClaimVerifier" in rag main;
  - "def identifiers" in ClaimText;
  - "package scholarchain.rag" in modules/services and tests (none found);
  - "AttributionSuite" in the owner's log.
- Read tool:
  - Synthesis.scala:280-1117;
  - ClaimText.scala:230-389 and :630-907;
  - CollaborationWorkflow.scala:90-209 and :380-709;
  - AttributionSuite.scala (all); BenchmarkSuite.scala:200-577;
  - prompt.md:60-109;
  - sbt-check-r.log:255-404 and :540-625.
- Blocked by guard-dangerous. I retried none of these as the same or a variant command.
  (1) A grep with `\|` alternation for toInt/ordinal/RankBefore in ClaimText.
  (2) A grep with `\|` for ClaimText/ClaimVerifier call sites.
  (3) A command that began with a shell variable assignment (L=<log>; ls; grep; tail).
  (4) A grep with `\|` for adversarial kind lines in the log.
  (5) diff with process substitution and `tr` (prompt before and after).
  After these I used the Read tool and single-pattern greps. (1), (2) and (4) are the known grep-pattern false positive, which is factory-engineer's to route. (5) is a genuine allowlist refusal, so I did not diff the prompt; I reviewed its current text instead.
TEST RESULTS: Not run: I am read-only and cannot run sbt. I relied on the owner's quoted output in agent-report-11: `sbt -batch check` exit=0; rag 238 passed / 3 ignored; storage 296 / 2 ignored; markTestRun at 10:24:20 PM.
Corroboration I observed:
- .claude/.last-test-run mtime is 2026-11-03 22:24:20.103, and .last-test-attempt is 22:17:20.314.
- Every changed source is older than the attempt; the latest is Synthesis.scala at 22:16:57.549, the final mutation restore, which is byte-identical to its backup.
- The log tail shows markTestRun and exit=0.
- The log shows:
  - AttributionSuite: 0 failed, 12 total;
  - ModelOutputSuite: 0 failed, 14 total (prompt and schema copies match their files);
  - CountRankYearSuite: 0 failed, 10 total;
  - honest benchmark: 238 VERIFIED, 6 PARTIALLY_SUPPORTED, 0 UNSUPPORTED, 0 CONFLICTING;
  - unnamed-publication-year 15/15 UNSUPPORTED, misattributed-researcher 135/135 UNSUPPORTED;
  - every kind with 0/41 summary leaks.
VALIDATION RESULTS:

Part 1, per finding:

R1. FIXED.
- Retrace of "Bruno Okafor had 1 distinct coauthor in 2019." with METRIC_VALUE(bruno, DCC, 2015-2026, 1), PUBLICATION(W1001, 2019) and evidence {brunoMetric, pubW1001}:
  - namesWork (Synthesis.scala:582-588) is false: the text holds no work ID and no quoted title.
  - So publicationYears (:597-598) is empty.
  - windows = {2015-2026}, and singleYearAllowed("in", 2019) is false (:468).
  - 2019 is unbacked, so the claim is UNSUPPORTED.
- The window-free pool is filtered the same way (:830). Without assertions-with-windows, a non-descriptive claim gets no cited PublicationFact year (:842 is descriptive-only).
- Revert check:
  - AttributionSuite:67-97 asserts the reason "2019 (as a year)", and that "The paper appeared in 2019." has it as its only reason. That kills M4.
  - :99-125 keep the honest named forms VERIFIED and the wrong year CONFLICTING.
- The residual "…in 2019 on openalex:W1001" is disclosed.

R2. FIXED.
- ordinalNumber (ClaimText.scala:730-735) reads at most 10 digits, then toIntOption, and never throws. It replaces `.toInt` at :755. "is 99999999999th", "ranks 2147483648th" and "the 99999999999th-largest" each give rank None, which is badRanks "not checkable", so UNSUPPORTED.
- Other parses are safe: BigDecimal, then toDouble (:288-293); Double.toInt saturates (:1058).
- The only ClaimText call sites are inside ClaimVerifier, which runs under the new guard.
- Revert check:
  - :129-169 throw NumberFormatException on a revert.
  - :171-203 gets an empty verdict list (VERIFICATION_FAILED abstention) on a revert, not [Unsupported].
  - :205-235 sees the exception escape run if the guard is removed.

R3. FIXED.
- RankBefore (ClaimText.scala:258-261) now matches `\bnumber\s+$` and `\bno\.\s*$`. So "one" and "1" become RANK 1, which RANK_POSITION rank=1 backs.
- The ImpliedRank rule (:708) gives rank 1, which is allowed.
- Measures are {DCC, Coauthors, Rank}, all legitimate for the MV+RANK pair.
- "Bruno." does not match, because `\b` fails inside "Bruno".
- No count can be laundered as a rank: the F1 backstop still requires the backed count whenever the measure is named.
- Revert check: AttributionSuite:254-264 (honest VERIFIED) and :279-286 (reason "1 (as a rank)") fail on a revert.

O1. FIXED for both review-report-04 inputs. One residual route remains; see FU-1.
- check returns used facts only for backing outcomes (Synthesis.scala:1075-1076).
- covered = assertion researchers and path nodes, plus the researchers of the used facts (:634-638).
- Input 1, rank-2 named with RANK_POSITION(rank-1): the rank-2 researcher is not covered, so uncoveredNames applies and the claim is UNSUPPORTED. Test :291-316.
- Input 2, Bruno with Alice's METRIC_VALUE: UNSUPPORTED by full name, by ID and by surname. Test :321-342.
- Both tests fail on a revert (M8).
- Honest coverage is kept: path nodes, edge endpoints, community-view coauthors and largest-team works (:368-460), and the benchmark is unchanged (M9 is killed by it).

Part 2, the repair diff:
- try/catch (CollaborationWorkflow.scala:464-519):
  - It wraps only `verifier(...)` and `AnswerPolicy.compose`, both pure computation. No storage call is inside, so it cannot swallow an audit or write failure.
  - The Left branch adds a sanitized issue (class simple name only), builds AnswerPolicy.abstain, and goes through the same persist path (Validator, putPlan, bundle, putChecked audit, putAnswer). So it really audits, and the test checks the answerHash, the issue, the attempts and servableAnswer.
  - NonFatal deliberately lets VirtualMachineError (StackOverflowError, OOM) and InterruptedException through. That is correct, and I found no concrete recursion path.
  - AnswerPolicy.abstain in the catch branch is outside the guard, as in every other abstention path, so this is not new.
- Package-private constructor (:115, `private[workflow]`):
  - The services module is in another package, and no file in modules/services or tests declares `package scholarchain.rag*`.
  - The public 8-argument constructor (:128-137) hard-wires ClaimVerifier.verify.
  - Services cannot inject a verifier without a same-package source file, which code review would see.
- namesWork: correct.
  - It checks the PUBLICATION assertion's own workId against the work-ID tokens in the text, or a cited PublicationFact of that workId whose title the text quotes (title-key-v1).
  - A quoted title must also pass badTitles, and a stated work ID must pass badWorks. So it cannot be named with an uncited work.
- Used-facts coverage:
  - No fail-open from non-backing checks.
  - covered still includes every assertion's researcherIds, whatever its outcome. A MISSING assertion yields at most PARTIALLY_SUPPORTED (labelled); a SUPPORTED one gives FU-1.
  - Honest-path regressions are fail-safe and disclosed ("Alice, Bruno's coauthor, has …").
- "number" / "no." rank context: fail-safe, as above. "number 2015" read as a rank is disclosed.
- New adversarial kinds:
  - unnamed-publication-year keeps the true METRIC_VALUE (multi-year window) and the true PUBLICATION, and drops only the work name. Under M1 and M3 it went to 15/15 VERIFIED, so it exercises R1.
  - misattributed-researcher replaces the owner ID with another researcher's ID and cites that researcher's record. That is exactly the "merely cited fact" route; under M8 it went to 135/135 VERIFIED.
  - Neither kind covers FU-1.
- Prompt and schema: consistent with the verifier on R1 (name the work), R3 (number one, no. 1), O1 (wording on which researchers may be named) and VERIFICATION_FAILED. The schema is valid JSON.

Part 3, gate:
- User text cannot become database code: holds. The diff touches no planner, template or query path.
- Ambiguous names do not silently resolve: holds. ResearcherResolver is unchanged (mtime 19:20).
- Every numerical and path claim has evidence IDs: holds (numericCited is 100% in the log).
- Unsupported claims are removed, weakened or labelled: holds structurally. FU-1 and FU-2 are text-level fail-opens of the class the human has accepted as follow-ups.
- Prompt injection tests: pass (0/41 leaks for every kind).
- Graph and semantic retrieval are evaluated separately: holds (log lines 341-348).
- Code review returns APPROVE: this report.

VERDICT: APPROVE

FINDINGS:

Blocking: none.

Follow-ups:

FU-1. minor (undisclosed; same impact as O1) | Synthesis.scala:634-637 (covered includes every assertion's researcherIds) and :1076 (both researchers of a pairwise check are used facts) | owner: rag-engineer
- Failure input, on the AttributionSuite pairRun bundle:
  - text "Bruno Okafor has <vA> distinct coauthors in 2015-2026.";
  - assertions: METRIC_VALUE(alice, DCC, 2015-2026, vA) and SAME_ or DIFFERENT_COMMUNITY(alice, bruno, 2015-2026), whichever is true (the suite's own :354-365 shows it VERIFIED);
  - evidenceIds: evA and evB.
- Trace:
  - claimShape passes (one count, no rank).
  - Both checks are SUPPORTED, and bruno is covered as an assertion researcher.
  - The measures are {DCC}, which are legitimate; countUnbound and countMissing do not fire.
  - Result: VERIFIED.
- Rank variant: RANK_POSITION(rank-1) + SAME_COMPONENT(rank-1, rank-2), text "<rank-2 name> has the most distinct coauthors in 2015-2026", citing both records. The result is VERIFIED.
- Impact: a number or rank is credited to the wrong researcher and shown VERIFIED. The model only has to add one true pairwise assertion.
- This is the review-report-04 fix as specified (it allowed assertion researchers). The verifier never binds a stated number to the researcher it is about.
- Suggested follow-up: when a claim has a single-researcher count or rank assertion, require that researcher to be named, and allow other named researchers only when the text also states their relation. Add an adversarial kind "misattributed-via-pair".

FU-2. minor (undisclosed; text-level) | Synthesis.scala:792-793 (factResearchers of a CommunityViewFact includes sameCommunityCoauthorIds) | owner: rag-engineer
- Failure input: "Carmen Diaz has <n> examined coauthors in other communities, including <a same-community coauthor>, in 2015-2026", with the true CROSS_COMMUNITY_COAUTHORS and the view cited.
- Result: VERIFIED, although the named person is not cross-community.
- Suggested follow-up: for CROSS_COMMUNITY_COAUTHORS, cover only the view's researcher and its crossCommunityCoauthorIds.

ASSUMPTIONS:
- I traced every input by hand and executed nothing.
- FU-1 relies on facts the suite itself shows: pairRun's SAME/DIFFERENT_COMMUNITY(alice, bruno) is VERIFIED (AttributionSuite:357-365), and Alice's METRIC_VALUE with evA and evB is VERIFIED (:337-342).
- The passing check is the owner's quoted output, corroborated by marker times, file timestamps, the identical mutation backups and the log.
- No git diff exists for the untracked rag files, so I reviewed "the repair diff" as the current state of the changed files plus the owner's per-finding table.
RISKS:
- Lexical verification stays heuristic. VERIFIED means "passed claim-text-v1", and the owner discloses the other gaps (pronouns, rank paraphrases, ordinals above "tenth", a named work's year anywhere in the sentence).
- Real-LLM fail-closed rates are untested, and stricter attribution and work-naming rules raise them.
- NonFatal does not cover StackOverflowError. I found no concrete path, but a pathological regex input would still escape unaudited.
MANUAL ACTION REQUIRED:
- Human: record FU-1 and FU-2 as tracked follow-ups with the repair-06 carry-overs, then ratify and commit Phase 09.
- After ratification, freeze answer-synthesis-v1, its output schema, and the claim-verification-v1, claim-text-v1 and collaboration-workflow-v1 labels.
- Optional: route the guard's grep `\|` false positive (blocks 1, 2 and 4) to factory-engineer.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: Human architect ratifies Phase 09 and commits; the orchestrator routes FU-1 and FU-2 to rag-engineer as follow-ups.
```
