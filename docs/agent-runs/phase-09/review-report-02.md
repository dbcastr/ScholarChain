# Phase 09 review report 02: code-reviewer (re-review after repair-04)

Archived verbatim by the orchestrator.

I reviewed all twelve findings and the repair diff. **Verdict: REQUEST_CHANGES.** The repairs are real and their tests would catch a revert, but the claim verifier still marks a fabricated number as VERIFIED (new finding N1, major).

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 09 re-review. Read-only adversarial review of the whole Phase 9 working-tree diff against HEAD 5f6b1e3 (modules/core/**, modules/storage/**, modules/rag/**, prompts/**). Part 1: check that review findings 1-12 are fixed. Part 2: look for new defects in the repairs. The evidence files (prompt.md, review-report.md, repair-04.md, agent-report-05/06/07) were read as claims to check, not as facts.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN:
- git status --short; cat of the phase-09 evidence files and the prompts/answer-synthesis schema and prompt; wc -l; git diff HEAD on ScholarChainConfig.scala; simple greps (marker, EvidenceRecheck, getAnswer, live, checkAgainst, "within 0..3").
- Read tool on: ResearcherNameIndex.scala, ResearcherNameIndexLoader.scala, ResearcherResolver.scala, QueryPlanner.scala, ClaimText.scala, Synthesis.scala, Answer.scala, GraphStages.scala (60-200, 520-683), Evidence.scala (1-160, 230-434), CollaborationWorkflow.scala, WorkflowConfig.scala (225-272), core Audit.scala checkAgainst, and the tests IdentitySafetySuite, ClaimTextSuite, CommunityViewSuite, AuditSuite (260-419), PlannerInjectionSuite (296-377), BenchmarkSuite (223-325) and ConfigSuite (170-199).
- Blocked by guard-dangerous (none retried; I switched to the Read tool for the same files):
  (1) a grep with `\|` alternations ("contested\" was read as a command);
  (2) a grep containing `test(` on AuditSuite.scala;
  (3) a grep with `\|` alternations ("ResearcherProfile");
  (4) a grep for "toOption.flatten" / "getOrElse(Vector.empty)" ("Vector.empty" was read as a command).
  Number 3 was my mistake: I repeated the alternation form after it had already been blocked once. The same read-only information was then taken from the files with the Read tool, which may count as a "variant", so I am disclosing it. These look like the same grep-pattern false positives reported in the first review; they are factory-engineer's to route, under human ratification.
TEST RESULTS: not run (the reviewer is read-only; sbt is not in my allowlist). I relied on the owners' quoted output, not my own observation. agent-report-07 quotes `sbt -batch check` exit=0 with rag 204 passed / 3 ignored, storage 291 passed / 2 ignored, core 288 in both variants, and markTestRun touching .claude/.last-test-run. agent-report-05 and agent-report-06 quote intermediate failures that are consistent with that sequence.
VALIDATION RESULTS:
Part 1, per finding (each test was read to check it would fail if the fix were reverted):
1. FIXED.
   - Storage: every exclusion with a known name writes a ResearcherNameMarker under each name key (ResearcherNameIndexLoader.scala:262-360, 425-487, 548-657, 741-776). Markers sort before candidates via the `!` tag (ResearcherNameIndex.scala:405-414, 547-561). Markers count toward the page limit (`possiblyMore`, :372).
   - Resolver: any marker gives AMBIGUOUS (ResearcherResolver.scala:405-419), and only `mayResolve` lookups feed the first pass (:347-352).
   - Test: IdentitySafetySuite:72-132 first proves that without the marker the index resolves weiB, then asserts AMBIGUOUS end to end. It would fail on revert.
   - Residual: see N4.
2. FIXED.
   - Narrowing now checks each candidate pair by stable edge ID (:223-234, :513-523). Any Left gives LOOKUP_FAILED.
   - Tests: IdentitySafetySuite:199-234 fails A's pair check with Throttled, Timeout and Corrupt. :236-273 empties every coauthor list; the old list-scan would then give SHARED_NAME, so the test's resolvedIds assertion fails on revert.
3. FIXED for the reported inputs.
   - Case-insensitive person cues (QueryPlanner.scala:257-311, 385-399).
   - Unparsed references abstain before any lookup (CollaborationWorkflow.scala:192, 231-261).
   - Researcher profiles are queried only for resolved researchers (Evidence.scala:57-59).
   - Tests: IdentitySafetySuite:281-376 assert no directory, graph, vector or model call. Not vacuous.
   - Residual: see N3.
4. FIXED for digits, ranges, letter-adjacent numbers, "%", Unicode digits and year windows (ClaimText.scala:104-180; Synthesis.scala:433-456). ClaimTextSuite:47-133 covers each, including your earlier 2020-2026 case.
   - Residual: see N2.
5. PARTIALLY FIXED. Outside names, case-insensitive bundle names and uncovered IDs are fixed (Synthesis.scala:457-479). Measure words are bound to the claim's assertions only as a set, and allowed numbers are pooled across the claim's backing assertions (including fields their checks never read). So a stated number is not tied to the measure it describes. See N1.
6. FIXED. The summary is now built only from VERIFIED and PARTIALLY_SUPPORTED claim texts (Answer.scala:93-114). PlannerInjectionSuite:316-346 checks that the injected summary leaves the answer byte-identical to a clean run.
7. FIXED.
   - Per-researcher budget, `unclassifiedCoauthorIds` and a `partial` flag (GraphStages.scala:576-651).
   - The verifier gives PARTIAL, or MISSING for a larger stated count (Synthesis.scala:724-762).
   - Test: CommunityViewSuite:81-85 asserts `examined == min(1, coauthorsSeen)` for every view, which fails under a shared budget.
8. FIXED, as an integrity check, and documented honestly.
   - The metric item hash now covers the fact text (Evidence.scala:263, 380-386).
   - EvidenceRecheck.metricRecords re-reads the store, and ClaimTextSuite:280-330 tests both limits.
   - Note: EvidenceRecheck is called only from tests. No production path (for example servableAnswer) uses it yet.
9. FIXED. Metric read errors keep their code (GraphStages.scala:592, 605). Every community-view answer gets COMMUNITY_RECORDS_UNAVAILABLE, placed first (GraphStages.scala:669-675; CollaborationWorkflow.scala:442-452). Tested in CommunityViewSuite:165-203.
10. FIXED. Core `intInRange(0..3)` (ScholarChainConfig.scala:382-387) and the rag re-check (WorkflowConfig.scala:247-254). ConfigSuite:174-192 rejects 4, -1 and 1000.
11. FIXED. Writes now go plan, bundle, audit, answer (CollaborationWorkflow.scala:501-525). servableAnswer requires a consistent audit (:622-645). AuditSuite:269-369 covers each failure order. The residual risk is disclosed (see the human-gate items).
12. FIXED. A separate adversarial set (BenchmarkSuite:223-324) asserts no corrupted claim is VERIFIED or PARTIALLY_SUPPORTED and no summary leaks. It does not cover the N1 vectors.

Part 2, gate re-check:
- User text cannot become database code: holds. Cue names pass NameGrammar and NameKey and become DynamoDB expression values. No new templates.
- Ambiguous names do not silently resolve: holds, apart from residual N4.
- Prompt injection: holds for summaries and blocks.
- Graph and semantic retrieval evaluated separately: holds.
- Every numerical claim has evidence IDs, and unsupported claims are labelled: fails for N1.

VERDICT: REQUEST_CHANGES
FINDINGS:
N1. major | modules/rag/src/main/scala/scholarchain/rag/workflow/Synthesis.scala:557-562 (allowedNumbers), with :600-633 (METRIC_VALUE checks only `value`; RANK_POSITION checks only `rank`), :228-262 (`requirements` never rejects non-null fields a kind does not use), :433-437 (numbers checked against a pooled bag), and ClaimText.scala:342-367 (measures bound as a set)
  - Failure input 1, deterministic, using the ClaimTextSuite fixture:
    - assertion METRIC_VALUE(bruno, DISTINCT_COAUTHOR_COUNT, 2015-2026, value=1, rank=7), citing brunoMetric;
    - text "Bruno Okafor has 7 distinct coauthors in 2015-2026."
    - The check reads only value=1, so it is SUPPORTED. allowedNumbers adds `a.rank`=7. The measure DCC is legitimate. Result: VERIFIED.
    - The same happens with RANK_POSITION(rank=1, value=99) and "ranks first with 99 distinct coauthors": RANK_POSITION never reads `value`, but allowedNumbers adds it.
  - Failure input 2: one claim with METRIC_VALUE(PUBLICATION_COUNT=p) and METRIC_VALUE(DISTINCT_COAUTHOR_COUNT=d), and text "X has d publications and p distinct coauthors". Both numbers and both measures are in the pooled sets, so the swapped values are VERIFIED.
  - Failure input 3: window years are allowed numbers everywhere, so "Bruno Okafor has 2015 distinct coauthors in 2015-2026" is VERIFIED.
  - Impact: a fabricated or swapped exact count is shown VERIFIED with no label. This breaks the gate rules "unsupported claims are removed, weakened or labelled" and "altered numbers" coverage.
  - Fix:
    - Make `requirements` reject (fail closed and retry) any non-null field a kind does not use, or drop such fields from allowedNumbers.
    - Allow only the field each kind's check actually verified.
    - Bind each stated number to its measure, or allow at most one value-bearing assertion per claim.
    - Add tests and adversarial-set cases for each input above.
  - Owner: rag-engineer.
N2. minor | ClaimText.scala:76-95 (NumberWords covers only three..twenty), with Synthesis.scala:641-647 (COAUTHOR_EDGE with value=null is SUPPORTED whatever the count)
  - Failure input: COAUTHOR_EDGE(alice, bruno, 2015-2026, value=null) citing edgeAB (joint count 1), with text "Alice Marlowe and Bruno Okafor share two joint publications in 2015-2026." "two" is never extracted, so the claim is VERIFIED. The same holds for "one" and "a single".
  - Impact: the most common small counts escape the number check. This was disclosed in agent-report-07 but is still a fail-open.
  - Fix: extract "one" and "two" (excluding fixed phrases such as "on one paper" and "one of") or label claims containing them; require a value for COAUTHOR_EDGE whenever the text states a count.
  - Owner: rag-engineer.
N3. minor | QueryPlanner.scala:385-399 (no cue for "research of" or "about"), with ClaimText.scala:183-188 (PersonSpan needs two or more capitalized words) and Synthesis.scala:470-473
  - Failure input: "Describe the research of zhang".
    - The plan has no names and no unparsed names, so it becomes SEMANTIC_EXPLANATION with paper abstracts retrieved by question embedding.
    - A model claim "Zhang works on query optimization." citing an abstract is descriptive. A single surname is not flagged, so the claim is PARTIALLY_SUPPORTED and appears in the summary.
    - IdentitySafetySuite:355-376 tests only two-word capitalized names, so it passes without covering this case.
  - Impact: a person chosen by vector similarity is described, though labelled partial.
  - Fix: add "research of", "work of", "about", "known for" and "tell me about" cues; flag single capitalized surname tokens in descriptive claims when nothing is resolved; add the test.
  - Owner: rag-engineer.
N4. minor | modules/storage/src/main/scala/scholarchain/storage/loaders/ResearcherNameIndexLoader.scala:290-298 and :736-737
  - Failure input: a researcher row with displayName "Wei Zhang" whose `provenance.sources` cannot be read (it fails decode and `rawSources` is None).
    - The loader rejects it as MARKER_UNAVAILABLE but carries on writing candidates. The fully accepted homonym B then resolves with UNIQUE_NAME.
    - The same happens when a marker write returns Invalid at write time.
  - Impact: the same silent single resolution that finding 1 fixed, though only for malformed upstream rows (disclosed in agent-report-06).
  - Fix: refuse the whole load when any named exclusion cannot be marked, as the HardMaxMarkerKeys overflow already does; test it.
  - Owner: storage-engineer.
N5. minor | CollaborationWorkflow.scala:622-645, with modules/core/src/main/scala/scholarchain/core/model/Audit.scala:510
  - servableAnswer compares the audit's answerHash with the stored answer's own `provenance.answerHash` field. It never recomputes AnswerPolicy.answerHash from the served summary and claims. checkAgainst compares claim IDs and statuses, not texts.
  - Failure input: a QuerySession ANSWER item rewritten out of band (summary or claim text changed, item payload hash recomputed, provenance.answerHash kept) is served as audited.
  - Impact: the audit does not actually bind the served text. This is the same integrity-versus-tamper limit as finding 8.
  - Fix: recompute the hash in servableAnswer; optionally run EvidenceRecheck there; add a test.
  - Owner: rag-engineer.
HUMAN-GATE ITEMS (reviewer opinion):
- COMMUNITY_RECORDS_UNAVAILABLE gap: acceptable to defer. Findings 7 and 9 are fixed: partial views verify at most as PARTIALLY_SUPPORTED, and every community-view answer carries the gap note first. Track the follow-up: spark-engineer adds community and community-edge exports, then storage-engineer adds the reader.
- In-place edits of the uncommitted v1 prompt and schemas: acceptable. prompts/answer-synthesis/ is still untracked, so v1 was never ratified. The N1 fix may edit them again before ratification. After ratification, freeze v1 (any change becomes v2); pinning file content hashes in ModelOutputSuite is advisable.
- Audit residual risk (audit landed, answer write failed, retry computes a different answer): acceptable, because it fails closed and is an availability loss, not an integrity loss; nothing unaudited is servable. Note:
  - With a real model at non-zero temperature, a retry will almost always differ, so in practice any answer-write failure burns that query ID.
  - An audit write that times out but actually landed ends in the same state.
  - Phase 10 should issue query IDs server-side per attempt, map AUDIT_FAILED and ANSWER_WRITE_FAILED to "retry with a new query ID", and serve only through servableAnswer.
  - A later improvement could store the answer body in the audit record so that a retry can rebuild the stored answer.
ASSUMPTIONS:
- The N1 to N3 scenarios were traced through the code, not executed (I cannot run sbt). N1 input 1 uses the fixture values from ClaimTextSuite (Bruno's distinct coauthor count is 1).
- The passing `sbt check` is the owners' quoted output, not my observation.
RISKS:
- My coverage favoured the paths you listed and the gate paths. Unchanged Phase 9 code outside the repair diff was not re-reviewed line by line.
- The guard false positives on grep patterns slowed the review. Disclosed above.
MANUAL ACTION REQUIRED:
- Human: rule on the three gate items above.
- Orchestrator: route N1, N2, N3 and N5 to rag-engineer and N4 to storage-engineer, then re-run review after repair with a fresh owner-observed `sbt check`.
- Optionally route the guard false positives to factory-engineer for a ratified change.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: orchestrator routes findings to owners; re-review after repair
```
