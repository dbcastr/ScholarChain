# Phase 09 review report 03: code-reviewer (third review, after repair-05)

Archived verbatim by the orchestrator.

**VERDICT: APPROVE.** N1–N5 are fixed, the gate holds, and I found no new critical or major defect. I found three new minor issues where a false statement can still be marked VERIFIED, plus one minor, fail-safe planner regression. They don't block the gate under your calibration. F1 is about a 10-line fix and isn't disclosed in any owner report yet, so you may want it repaired before ratification.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 09 third review. Read-only adversarial review of the whole Phase 9 working-tree diff against HEAD 5f6b1e3, tracked and untracked (modules/core/**, modules/storage/**, modules/rag/**, prompts/**). Part 1: check N1-N5. Part 2: review the repair diff. Part 3: re-check the gate items. The evidence files (prompt.md, review-report.md, review-report-02.md, repair-05.md, agent-report-08.md, agent-report-09.md) were read as claims to check, not as facts.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN:
- git status --short; git diff --stat; find (file lists; files newer than review-report-02.md; files newer than .claude/.last-test-run); wc -l; ls -l --time-style=full-iso on the two test markers; grep -n "erRunId" ResearcherNameIndex.scala; grep -n "Conflict" ResearcherNameIndexLoader.scala; python3 -m json.tool on answer-synthesis-output-v1.schema.json (SCHEMA_OK).
- Read tool on: the evidence files; Synthesis.scala (all); ClaimText.scala (all); Answer.scala (all); QueryPlanner.scala 230-589; CollaborationWorkflow.scala 480-741; GraphStages.scala 25-49; ResearcherNameIndexLoader.scala 240-399 and 690-904; ResearcherNameIndex.scala 535-624; NumberBindingSuite (all); AuditSuite 380-567; BenchmarkSuite 220-445; IdentitySafetySuite 340-432; ModelOutputSuite 40-119; answer-synthesis-v1.txt; rag-config-v1.yaml 130-153.
- Blocked by guard-dangerous. I retried none of them as shell commands.
  (1) `find ... | xargs wc -l`: xargs is not on my allowlist. I then ran `wc -l` with explicit globs, which is a separate allowlisted command.
  (2) A grep with `\|` alternations on QueryPlanner.scala ("AboutNotPeople\" read as a command).
  (3) A grep with `\|` alternations on ResearcherNameIndexLoader.scala ("def" read as a command). This one was my mistake: I repeated the alternation form after it had been blocked once.
  - After (2) and (3) I read the same files with the Read tool, and ran a separate single-pattern grep ("Conflict"). Either may count as a "variant", so I am disclosing it.
  - (2) and (3) are the same grep-pattern false positive that both earlier reviews reported. They are factory-engineer's to route, under human ratification.
TEST RESULTS: Not run. I am read-only and sbt is not on my allowlist. I relied on the owners' quoted output, not my own observation:
- agent-report-09 quotes `sbt -batch check` exit=0: rag 216 passed / 3 ignored; storage 296 / 2 ignored; core 288 in both variants; markTestRun touched .claude/.last-test-run at 8:23:08 PM.
- agent-report-08 quotes the earlier storage check: 296 / 2 ignored.
- Corroboration I did observe, which supports but does not prove the claim:
  - .claude/.last-test-run has mtime 2026-11-03 20:23:08, which matches the quoted completion time;
  - no file under modules/ or prompts/ is newer than that marker;
  - the files modified since review-report-02 are exactly the files the two owner reports list, and no core file is among them.
VALIDATION RESULTS:
Part 1, per finding. I traced each reviewer failure input through the new code and read each cited test to check that it would fail on a revert.

N1. FIXED.
- Input 1: METRIC_VALUE with rank=7, or RANK_POSITION with value=99.
  - `requirements` (Synthesis.scala:250-303) rejects every field a kind does not use. decode applies it (:207), so the output is retried, then fails closed.
  - The verifier marks such a claim UNSUPPORTED (:531-533, :655).
  - allowedNumbers now takes only the checked field of each kind (:736-761).
  - Tests: NumberBindingSuite:93-167, plus the decode-valid form at :169-210; ModelOutputSuite:45-88.
- Input 2: two METRIC_VALUEs in one claim.
  - claimShape (:324-344) allows at most one count-bearing assertion. The rank may pair only with the METRIC_VALUE of the same researcher, metric and window.
  - Count-measure binding (:635-644) blocks "N coauthors" for TOTAL_COAUTHOR_OCCURRENCES.
  - Test: NumberBindingSuite:214-269.
- Input 3: "has 2015 distinct coauthors in 2015-2026".
  - 2015 takes the Count role because a count word follows it (ClaimText.scala:280-286). A Count is backed only by the count-bearing value, so the claim is UNSUPPORTED.
  - Test: NumberBindingSuite:273-322.
- Revert coverage: each of these tests asserts UNSUPPORTED, or a specific decode error, for an input that was VERIFIED under the pooled code. The owner reports 16 of 16 mutants killed. I did not re-run them.

N2. FIXED for the reviewer's inputs.
- "one", "two", "a single" and "twice" are now counts (ClaimText.scala:103-125, 297-300).
- A COAUTHOR_EDGE with a null value is not count-bearing (Synthesis.scala:311), so a stated count with it is unbacked.
- Test: NumberBindingSuite:382-415 asserts UNSUPPORTED for "share two joint publications" with value=null, and for "one" and "a single". It would fail on a revert.
- The exclusion list is documented and tested (:345-380).
- Residual: see F1. "once" and the tens words are still not read.

N3. FIXED.
- New PersonCues (QueryPlanner.scala:408-410) and AboutCues (:420-423).
- "Describe the research of zhang" yields unparsedNames ["zhang"] and abstains with no directory, graph, vector or model call. Test: IdentitySafetySuite:355-366.
- The verifier's single-surname flag (ClaimText.scala:538-557; Synthesis.scala:593-604) marks "Zhang works on ..." UNSUPPORTED. Test: NumberBindingSuite:419-449.
- Both tests fail on a revert.

N4. FIXED.
- Build time: an excluded record with name keys that cannot be marked refuses the build (ResearcherNameIndexLoader.scala:271-282, 308-350).
- Write time: any marker put that does not succeed, other than CONFLICT, refuses the load (:789-798).
- Write order: markers of steps 1, 3 and 4b are written before any name entry of step 4c (:801-870).
- CONFLICT on a marker put is correctly non-refusing:
  - the marker sort key is `<policy>#<run>#!<markerId>` (ResearcherNameIndex.scala:413-414), so a CONFLICT means a different item occupies exactly that slot under the same name key;
  - the reader turns any item there into either a marker, which gives AMBIGUOUS, or a CORRUPT error that fails closed (:596-616). The key therefore stays marked or fails closed, and is never resolvable.
- Tests: the owner's three mutants were each killed. I did not re-run them. I read the loader code, not ResearcherNameIndexSuite line by line.
- Accepted residual: an excluded row whose names cannot be read at all has no key to mark. This is inherent: there is nothing to collide on.

N5. FIXED.
- servableAnswer recomputes AnswerPolicy.answerHash from the stored queryId, abstained flag, summary, claims (via writeJs, so text, evidence IDs, status and label), bundle ID and evidence IDs.
- It requires that hash to equal both the audit's answerHash and provenance.answerHash, and the queryId to match (CollaborationWorkflow.scala:643-662).
- The optional recheck refuses another graph run, or any metric mismatch (:674-691).
- Tests: AuditSuite:405-465 (the summary rewrite alone would be served by the old code, so the test fails on a revert) and :467-517.
- Limit: the hash is an integrity check, not a MAC. A writer that can rewrite both the answer item and the audit item is not detected. This is consistent with the disclosed limit of finding 8.

Part 2, repair diff:
- Per-kind field rules and claim-shape-v1: honest multi-fact answers can still be expressed.
  - One count plus non-count relations in one claim is allowed, for example SAME_COMMUNITY with COMMUNITY_SIZE, or a rank with its value.
  - Several counts must be split into separate claims. maxClaims is 30 in rag-config-v1 and the ranking depth is 10, so ranking answers fit.
  - The owner's honest benchmark is unchanged: 238 of 244 VERIFIED.
  - Cost, fail-safe: a temporal comparison ("grew from 3 to 7") cannot be one verified claim. It becomes two verified claims with no comparative wording.
- Number roles:
  - Swaps between rank and count are caught.
  - Year to count is caught.
  - Count to year needs a 4-digit number after a year preposition with no count word after it. That is unrealistic for real counts.
  - Remaining fail-opens are F1, F2 and F3 below.
- Number-word exclusions: correct as documented. They only suppress extraction in the listed phrases.
- Planner cues: no new query text reaches any store; names still pass NameGrammar and NameKey. The new false abstentions are fail-safe (F4).
- servableAnswer and recheck: correct, as described under N5.
- Storage write order: correct, as described under N4.
- Adversarial benchmark: each kind exercises what it claims.
  - rank-as-value and swapped-rank-value keep both RANK_POSITION and METRIC_VALUE and differ only in the text roles.
  - year-as-count uses the window start as the count.
  - edge-count-word nulls the edge value.
  - The two malformed kinds stay malformed on every retry, so they test fail-closed.
  - None of them covers F1, F2 or F3.

Part 3, gate items:
- User text never becomes database code: holds. No new templates; cue names become expression values only.
- Ambiguous names do not silently resolve: holds. N4 is closed, and "known for" with a full name resolves to AMBIGUOUS (IdentitySafetySuite:386-391).
- Every numerical and path claim has evidence IDs: holds. Typed assertions are checked against hash-verified cited facts.
- Unsupported claims are removed, weakened or labelled: holds structurally. F1-F3 are wording gaps in the text heuristic.
- Prompt injection is handled: holds. The summary is still built only from verified claim texts, and summary-injection gives 0 of 41 leaks.
- Graph and semantic retrieval are evaluated separately: holds, as reported in agent-report-09.
- Code review returns APPROVE: this report.

VERDICT: APPROVE

FINDINGS (none blocking):

F1. minor | modules/rag/src/main/scala/scholarchain/rag/workflow/ClaimText.scala:103-125 (NumberWords stops at "twenty"; "once" and "thrice" are missing while "twice" is present) and :293-300; Synthesis.scala:635-641 (count binding applies only when a count is extracted)
- Failure input A, on the NumberBindingSuite fixture: METRIC_VALUE(bruno, DCC, 2015-2026, value=1), citing brunoMetric, with text "Bruno Okafor has thirty distinct coauthors in 2015-2026."
  - No number is extracted, the measure is legitimate, and countUnbound is false.
  - Result: VERIFIED.
- Failure input A2: the same claim with text "thirty-one distinct coauthors".
  - "one" is read as 1 and is backed by value=1.
  - Result: VERIFIED.
- Failure input B: COAUTHOR_EDGE(a, b, window, value=null) for any edge with a joint count other than 1, with text "A and B coauthored only once in 2015-2026."
  - No number and no measure are found.
  - Result: VERIFIED.
- Impact: a fabricated count is shown VERIFIED with no label. The prompt's "write numbers as plain digits" makes this unlikely from a compliant model, and it is not in the owner's known failure modes.
- Fix:
  - add "once", "thrice" and thirty through ninety, and read hyphenated compounds as one number;
  - better, add a structural backstop: when a claim has a count-bearing assertion and its text names that assertion's count measure, the asserted value must appear as a COUNT in the text;
  - add the inputs above to NumberBindingSuite and the adversarial set.
- Owner: rag-engineer.

F2. minor | ClaimText.scala:201-205 (RankBefore), :301-304 (ordinals only in a rank context), :625 (the Rank measure matches only "rank"/"ranked"/"ranking")
- Failure input: a METRIC_VALUE with the researcher's true value, for a researcher whose stored rank is 2, with text "X has the most distinct coauthors in 2015-2026." Variants: "X is second by distinct coauthors", "X is the top collaborator".
- Result: VERIFIED. No RANK_POSITION is needed for the implied rank.
- Impact: a false superlative is shown VERIFIED on ranking questions, which are the main benchmark type. The owner discloses this in agent-report-09 RISKS.
- Fix: treat superlatives ("the most", "highest", "top", "leading", "more ... than anyone") as the Rank measure with an implied rank of 1. Rank is legitimate only through RANK_POSITION, so the claim would then need RANK_POSITION rank=1. Add a test.
- Owner: rag-engineer.

F3. minor | ClaimText.scala:206-208 (YearBefore) with Synthesis.scala:544 and :743-759 (window bounds and cited fact years back any YEAR)
- Failure input: METRIC_VALUE(bruno, DCC, 2015-2026, value=1) with text "Bruno Okafor had 1 distinct coauthor in 2026."
  - 2026 takes the Year role and is backed as a window bound. No range is stated, so the window rule never runs.
  - Result: VERIFIED.
  - The same happens with the year of any cited, unasserted publication.
- Impact: a value is attributed to a narrower window than its record covers, and shown VERIFIED. Disclosed in agent-report-09 RISKS.
- Fix: for a windowed count assertion, accept a single year only as "since/from <start>" or "until/through <end>", or with "in <y>" when start == end == y.
- Owner: rag-engineer.

F4. minor, fail-safe, follow-up | QueryPlanner.scala:420-423 and :546-579
- Failure input: "Which papers are about clustering?" or "research about blockchain".
- Result: a single-word topic after "about" abstains with UNPARSED_RESEARCHER_NAME.
- Impact: availability only. Disclosed.
- Fix: in Phase 10 or later, add an allowlist of topic words or a vocabulary check against the topic index.
- Owner: rag-engineer.

HUMAN-GATE ITEMS (reviewer opinion; the human decides):
- COMMUNITY_RECORDS_UNAVAILABLE gap: acceptable to defer. It is unchanged this round.
  - Partial views verify at most as PARTIALLY_SUPPORTED, and every community-view answer carries the gap note first.
  - Track the follow-up: spark-engineer exports community and community-edge records, then storage-engineer adds the reader.
- In-place edits of the uncommitted v1 prompt and schema: acceptable.
  - prompts/answer-synthesis/ is still untracked and has never been ratified.
  - The schema change is description text only, and it is valid JSON.
  - After ratification, freeze answer-synthesis-v1 and answer-synthesis-output-v1.
  - The stage version labels (claim-verification-v1, claim-text-v1) also changed meaning in place this round. Any post-ratification fix, including F1-F3, must bump them, because audits record them.
  - Pinning file content hashes in ModelOutputSuite is advisable.
- Audit residual risk (a burned query ID): acceptable. It fails closed, it costs availability not integrity, and nothing unaudited is servable.
  - N5 strengthens this: the served text is now bound to the audit hash.
  - Phase 10 should:
    - issue query IDs server-side, per attempt;
    - map AUDIT_FAILED and ANSWER_WRITE_FAILED to "retry with a new query ID";
    - serve only through servableAnswer, with `recheck` set.

ASSUMPTIONS:
- I traced F1-F3 through the code by hand and did not execute them. F1 input A uses the fixture value of 1 that NumberBindingSuite uses.
- The passing `sbt check` is the owners' quoted output, corroborated only by marker and file timestamps.
- Classifying F1-F3 as minor follows the earlier reviewer's precedent for N2, a lexical fail-open. The structural binding that N1 required is now in place.
RISKS:
- My coverage favoured the repair diff and the gate paths. Unchanged Phase 9 code, and ResearcherNameIndexSuite, were not re-read line by line.
- Text-level verification is inherently incomplete: there will always be paraphrases the extractor does not read. VERIFIED means "passed claim-text-v1", not "proven". The final report should say this.
- Claim-shape-v1 may increase fail-closed rates with a real LLM. The real Bedrock path is untested in this phase.
MANUAL ACTION REQUIRED:
- Human: rule on the three gate items. Decide whether F1, a small and undisclosed fix, is repaired before ratification or tracked with F2-F4 as follow-ups.
- Orchestrator: route F1-F4 to rag-engineer, now or as tracked follow-ups. Optionally route the guard grep false positives to factory-engineer.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: Human architect ratifies Phase 09 and commits. Any F1 repair needs a fresh owner-observed `sbt check` and a scoped re-review.
```
