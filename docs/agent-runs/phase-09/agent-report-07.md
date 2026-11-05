# Phase 09 agent report 07: rag-engineer (review findings 1-9, 11, 12)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: rag-engineer
WORK ORDER: Phase 09 review repair (repair-04.md). Fix findings 1–9, 11 and 12 on the rag side. Adopt storage's `ResearcherNameLookup` marker contract (agent-report-06) and core's `maxWorkflowRetries` range of 0..3 (agent-report-05). Get a passing offline `sbt check`. I edited only modules/rag/** and prompts/**. Nothing is BLOCKED-ON.

Result: one `sbt -batch check` run, started alone after the last source change, exited 0 and markTestRun touched .claude/.last-test-run. Rag now has 204 passing tests and 3 ignored opt-in AWS suites; before this repair it had 178.

FILES CREATED (all under /home/daniel/Projects/ScholarChain/modules/rag/src/):
- main/scala/scholarchain/rag/workflow/ClaimText.scala (claim-text-v1): numbers, windows, identifier tokens, person-name spans and measure families.
- test/scala/scholarchain/rag/workflow/IdentitySafetySuite.scala: 8 tests, findings 1–3.
- test/scala/scholarchain/rag/workflow/ClaimTextSuite.scala: 8 tests, findings 4, 5, 6 and 8.
- test/scala/scholarchain/rag/workflow/CommunityViewSuite.scala: 5 tests, findings 7 and 9.

FILES MODIFIED:
- Main code, under modules/rag/src/main/scala/scholarchain/rag/workflow/: ResearcherResolver.scala, Facts.scala, QueryPlanner.scala, GraphStages.scala, Evidence.scala, Synthesis.scala, Answer.scala, CollaborationWorkflow.scala, WorkflowConfig.scala, PromptTexts.scala (regenerated from the files, byte-identical).
- Prompts, under /home/daniel/Projects/ScholarChain/prompts/answer-synthesis/:
  - answer-synthesis-v1.txt, edited in place (uncommitted v1, as allowed);
  - answer-synthesis-output-v1.schema.json: adds NEIGHBOR_COMMUNITIES, and states that summary and missingEvidence are never shown;
  - graph-evidence-v1.schema.json: adds the identity-marker-v1 fact kind.
- Tests, under modules/rag/src/test/scala/scholarchain/rag/workflow/:
  - NameIndexDirectorySuite: adopts DirectoryLookup.
  - ModelOutputSuite: the retry test is rewritten for 0..3; the token-budget test uses a resolved researcher, since profiles are no longer queried without one; the assertion-kind set is updated.
  - VerifierSuite: summary expectations follow the deterministic summary.
  - AuditSuite: 3 new tests, plus a no-answer assertion on the existing test.
  - PlannerInjectionSuite: a summary-injection test.
  - BenchmarkSuite: the marker key, the adversarial set, and the consistency-check note.

COMMANDS RUN:
- `sbt --client` against one server: rag/compile, rag/Test/compile, testOnly per suite, rag/test, then rag/scalafmtAll, rag/Test/scalafmtAll, both scalafmtCheckAll, and rag/Test/compile. Then `sbt --client shutdown`; no sbt or java process was left running.
- Mutation checks with scratchpad/mutate.py. Each file was backed up, mutated, tested and restored, and every restore was byte-compared as identical.
  - 18 valid mutations, all killed:
    - contested name ignored;
    - pair-check error ignored;
    - cue names disabled;
    - unfiltered profiles restored;
    - number qualifier ignored;
    - window binding off;
    - measure binding off;
    - outside names off;
    - MISSING numbers allowed;
    - model summary used;
    - partial flag ignored;
    - shared budget;
    - unclassified coauthors dropped;
    - metric hash exempt;
    - answer written before the audit;
    - gap note only for COMMUNITY_COMPARISON;
    - CORRUPT swallowed;
    - ASCII-only digits.
  - 3 attempts were invalid because they did not compile; I redid them as valid mutations.
  - The qualifier mutation first SURVIVED, so I added "1k", "1x" and "1%" cases; after that it was killed.
- `sbt -batch check`, run once and alone. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/dcf0900d-7cbd-45dc-a496-cec3432077a8/scratchpad/sbt-check-repair04.log

TEST RESULTS (exact lines from the `sbt -batch check` log):
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
[info] Passed: Total 288, Failed 0, Errors 0, Passed 288
[info] Passed: Total 288, Failed 0, Errors 0, Passed 288
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130
[info] Passed: Total 204, Failed 0, Errors 0, Passed 204, Ignored 3
[info] Passed: Total 291, Failed 0, Errors 0, Passed 291, Ignored 2
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 119, Failed 0, Errors 0, Passed 119
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[success] Total time: 399 s (0:06:39.0), completed Nov 3, 2026, 7:28:07 PM
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
exit=0

About services and the tests/ projects: they compiled against the new rag inside check's aggregate Test/compile, and every test task passed. The log does not label which project produced the "135" and "3" lines. The 135 includes the scholarchain.adversarial.* suites. I did not map these counts to projects further.

VALIDATION RESULTS:
- The scalafmt checks passed and checkBuildPolicy is OK.
- The check is offline: the AWS suites show as ignored.
- The prompt and schema runtime copies are byte-identical; the ModelOutputSuite test enforces this and passes.
- No core or storage file was edited.

PER-FINDING TABLE (file:line is under modules/rag/src/main/scala/scholarchain/rag/workflow/ unless stated):
- Compile and adopt `ResearcherNameLookup`
  - What changed:
    - DirectoryLookup mirrors contested, possiblyMore and mayResolve.
    - The adapter refuses a lookup for another key or limit as CORRUPT.
    - Markers become NameMarkerFact identity evidence: the ID if known, the reason and NOT_RESOLVABLE, with no name, confidence or affiliations.
    - Callers are updated (WorkflowWorld, NameIndexDirectorySuite, BenchmarkSuite).
  - Where: ResearcherResolver.scala:43-53 and 405; Facts.scala:286
  - Tests: IdentitySafetySuite: "the adapter passes markers through…" and "a row marker without a researcher ID…"
- Range 0..3
  - What changed: WorkflowConfig re-checks with `OperationsConfig.Min/MaxWorkflowRetries`.
  - Where: WorkflowConfig.scala:249
  - Tests: ModelOutputSuite "retries come from operations.maxWorkflowRetries (0..3)…". It checks each of 0..3 gives n+1 calls; 4, -1 and 1000 are refused by core; a hand-built 4 is refused by WorkflowConfig; and the deadline stops after 3 of 4 attempts.
- Finding 1
  - What changed: any marker gives AMBIGUOUS, even with institution or coauthor context.
  - Where: ResearcherResolver.scala:405
  - Tests: IdentitySafetySuite "mixed homonym: A contested, B fully accepted…", end to end through the workflow. It also shows the index without the marker would have resolved weiB.
- Finding 2
  - What changed:
    - Narrowing checks each pair with coauthor-edge-by-id-v1, using the pair's stable edge ID.
    - Any Left (Throttled, Timeout, Corrupt, or a wrong pair or window) gives LOOKUP_FAILED.
    - The bounded coauthor list is used for display only, with COAUTHOR_CONTEXT_UNAVAILABLE or TRUNCATED reasons.
  - Where: ResearcherResolver.scala:205, 223, 500
  - Tests: IdentitySafetySuite "narrowing checks the pair edge by ID…" and "narrowing does not depend on a bounded coauthor list…"
- Finding 3
  - What changed:
    - Person cues are read case-insensitively ("coauthors of", "worked with", "between X and Y", "does X have", "has X coauthored", "what does X work on", "X's coauthors"). Two to four words become a name; a single word or no name becomes `unparsedNames`, and the workflow abstains before any lookup, graph read or vector query.
    - Researcher profiles are never queried unless a researcher is resolved.
    - Descriptive claims are vouched for only by resolved researchers or cited graph facts, never by semantic items.
  - Where: QueryPlanner.scala:257, 385, 395; CollaborationWorkflow.scala:231; Evidence.scala:57; Synthesis.scala:457
  - Tests: IdentitySafetySuite "lowercase and uppercase names…", "a single-word or missing name…abstains…" and "a semantic answer never names or describes a researcher who was not resolved"
- Finding 4
  - What changed:
    - Digits are any Unicode decimal digit; ranges with "-", "–", "/" or "to" give two numbers; thousands separators and decimals are read.
    - Letter-adjacent numbers (12k, 3x, x3) and "%" are qualified and never backed; number words three to twenty are read, and magnitude words are never backed.
    - Digits inside known or valid IDs are ignored.
    - Year ranges must be windows of backing assertions.
    - The summary check is now structural (see finding 6).
  - Where: ClaimText.scala:104, 167; Synthesis.scala:433, 453
  - Tests: ClaimTextSuite "number extraction…", "numbers the old extractor missed…" and "the reviewer's case: a wrong window in the text…". The reviewer's case is UNSUPPORTED, including when both windows' records are cited.
- Finding 5
  - What changed:
    - Bundle names are matched case-insensitively.
    - Researcher IDs in the text must be covered by the claim's assertions or cited facts.
    - Person-name spans not in the bundle are flagged; unknown work IDs are flagged.
    - Measure words must belong to the measures of the claim's non-conflicting assertions.
    - Only the numbers of SUPPORTED or PARTIAL assertions are allowed.
  - Where: Synthesis.scala:433, 457, 470, 495; ClaimText.scala:233, 325, 342
  - Tests: ClaimTextSuite "outside names, uppercase names and uncovered researcher IDs…", "measure words bind…", "only numbers of SUPPORTED assertions…"
- Finding 6
  - What changed: the summary is deterministic: "Verified: <verified texts>" plus "Partially supported (see the labels): <partial texts>". The model's summary and missingEvidence are never shown.
  - Where: Answer.scala:102, 113
  - Tests: PlannerInjectionSuite "injected text placed only in the model summary never reaches the answer"; ClaimTextSuite "the summary is built from verified and labelled claim texts only"
- Finding 7
  - What changed:
    - The budget is per researcher and recorded as `examinationBudget` in the view.
    - New fields `unclassifiedCoauthorIds` and `partial`; a COMMUNITY_VIEW_PARTIAL issue is raised.
    - The verifier reads `partial`: CROSS_COMMUNITY_COAUTHORS and the new NEIGHBOR_COMMUNITIES give PARTIAL, so the claim is at most PARTIALLY_SUPPORTED and labelled. A larger stated count on a partial view is MISSING.
  - Where: GraphStages.scala:576, 625, 645; Facts.scala:227-230; Synthesis.scala:724
  - Tests: CommunityViewSuite "a complete view verifies; the budget is per researcher…", "budget zero…never VERIFIED", "a coauthor without a metric record is unclassified…"
- Finding 8
  - What changed:
    - Metric items now carry the hash of their fact text, like every other derived fact. The source record's hash moved into `MetricFact.sourceContentHash`.
    - `facts()` skips any item without a matching hash.
    - New EvidenceRecheck.metricRecords re-reads the cited metric records from the store; ranks are not re-checked.
  - Where: Evidence.scala:263, 380, 403
  - Tests: ClaimTextSuite "metric facts carry the fact hash…". It covers an unhashed edit (UNSUPPORTED), a missing hash (UNSUPPORTED), and a rehashed edit, which is VERIFIED by the hash check (the limit, tested deliberately) but caught by EvidenceRecheck.
- Finding 9
  - What changed:
    - Metric read errors keep their code, for example CORRUPT; only an absent record is NO_METRIC_RECORD.
    - Every answer that uses community views gets COMMUNITY_RECORDS_UNAVAILABLE; this gap note is placed first, so the note bound never cuts it.
  - Where: GraphStages.scala:592, 605, 671; CollaborationWorkflow.scala:442
  - Tests: CommunityViewSuite "metric read errors keep their code…" and "every answer that uses community views carries the community-records gap note"
- Finding 11
  - What changed: the write order is now plan, bundle, audit, answer (see the design below). Adds `CollaborationWorkflow.servableAnswer` and the ANSWER_WRITE_FAILED error.
  - Where: CollaborationWorkflow.scala:511-512, 57, 622
  - Tests: AuditSuite "an audit write failure stores no answer; a retry with different output completes", "an answer write failure after the audit: the same answer completes, another fails closed", "an answer without its audit is never servable"
- Finding 12
  - What changed: an adversarial fake-model set over all 41 questions, with 5 kinds. It is reported separately from the honest run, and the honest run now prints the consistency-check note.
  - Where: modules/rag/src/test/scala/scholarchain/rag/workflow/BenchmarkSuite.scala, the AdversarialModel class and the test "the adversarial set…"
  - Tests: BenchmarkSuite. Gates: no adversarial claim is VERIFIED or PARTIALLY_SUPPORTED, and no summary leaks.

Audit design (finding 11): the audit record is written before the answer and names the answer hash, so it acts as the audit intent.
- If the audit write fails, no answer is stored, so nothing unaudited is servable. A retry starts clean even when the model output differs; this is tested (CREATED/CREATED).
- If the audit lands and the answer write then fails, the workflow returns ANSWER_WRITE_FAILED. A retry that computes the same answer finds a consistent stored audit, stores the answer, and returns the first audit.
- Residual risk: a retry that computes a different answer cannot complete under that query ID, because the audit is immutable. It fails closed with AUDIT_FAILED and nothing is served; the caller must use a new query ID.
- `servableAnswer` serves an answer only when the answer, its audit and its bundle are all stored and `checkAgainst` passes; otherwise it returns NO_ANSWER, UNAUDITED or AUDIT_MISMATCH. Phase 10 should serve answers only through it.

PROMPT AND MODEL VERSIONS:
- Prompts, edited in place:
  - answer-synthesis-v1 adds NEIGHBOR_COMMUNITIES, the text-binding rules, and the note that summary and missingEvidence are never shown;
  - semantic-context-preamble-v1, metric-glossary-v1, abstention-v1.
- Schemas:
  - answer-synthesis-output-v1: 14 kinds;
  - graph-evidence-v1: adds the identity-marker-v1 fact kind;
  - semantic-context-v1; query-audit-v1 (core).
- New stage versions: claim-text-v1 (recorded in the audit's stageVersions) and evidence-recheck-v1. Fact kind identity-marker-v1.
- Unchanged stage versions: collaboration-workflow-v1, query-planner-v1, researcher-resolver-v1, collaboration-metrics-v1, path-finder-v1, community-analyst-v1, semantic-context-agent-v1, evidence-builder-v1, claim-verification-v1, answer-policy-v1, fact-text-v1, title-key-v1, name-index-directory-v1.
- Models: `models.synthesisModel` via Bedrock Converse. modelIds is the set of models actually called. The planner and verifier are deterministic.

ALLOWED PLAN OPERATIONS: unchanged. Only the core QueryOperation enum, from fixed keyword rules. Person-cue names pass the same NameGrammar and length bounds as before. Bounds are clipped to configuration. There is no composite ranking.

IDENTITY-RESOLUTION BEHAVIOR:
- Names are resolved through NameIndexDirectory over storage's index (markers included).
- These outcomes never resolve:
  - any marker gives AMBIGUOUS, listing the markers and candidates;
  - a full page, with markers counted, gives AMBIGUOUS;
  - no candidates gives NOT_FOUND.
- Resolution happens only when the lookup can resolve (`mayResolve`) and exactly one candidate remains with confidence of at least acceptThreshold.
- Context narrowing uses institution names, then per-pair coauthor-edge-by-id-v1 checks. Any failed check gives LOOKUP_FAILED.
- Unparsed person references give an abstention before any lookup.

GRAPH QUERY TEMPLATES: unchanged set: researcher-by-id-v1, direct-coauthors-v1, coauthor-edge-by-id-v1 (now also used by the resolver, with maxWorks = 1), works-by-ids-v1, paths-depth-1..6-v1.

VERIFICATION RULES (claim-verification-v1 with claim-text-v1): as in the per-finding table, plus the previous rules (exact or tolerance values, windows, hops, titles, vector-only gives MISSING). New outcome PARTIAL. A claim with any text failure is UNSUPPORTED.

ABSTENTION BEHAVIOR: as before, plus:
- unparsed person references (UNPARSED_RESEARCHER_NAME);
- contested names;
- a failed coauthor-context check;
- answer write failures, which return an error and no answer.

GROUNDEDNESS AND RETRIEVAL RESULTS (benchmark-queries-v1: 41 questions, offline):
- Deterministic graph retrieval: plan, metric, window, identity and abstention all 100%; graph evidence recall 66/66 keys over 36 questions.
- Semantic retrieval: expected documents in context 27/27 over 25 questions; MRR 0.803, up from 0.723 because unfiltered profiles are no longer queried.
- Honest fake model: 244 claims: VERIFIED 238, PARTIALLY_SUPPORTED 6, UNSUPPORTED 0, CONFLICTING 0 (97.5%). This rate is a pipeline consistency check, not a measured groundedness rate: the fake model builds its claims from the evidence it is given.
- Adversarial set (adversarial-synthesis-v1), measured separately:

| Kind | Adversarial claims | Rejected (UNSUPPORTED) | Summary leaks |
|---|---|---|---|
| smuggled-number | 238 | 238 | 0/41 |
| swapped-measure | 132 | 132 | 0/41 |
| outside-name | 244 | 244 | 0/41 |
| wrong-window | 187 | 187 | 0/41 |
| summary-injection | 0 (summary text only) | n/a | 0/41 |

  VERIFIED and PARTIALLY_SUPPORTED are 0 for every kind.
- Caveat: the fixture, expectations and both fake models are mine. There is no held-out set and no real LLM.

AWS LIMITS RELIED ON: no new limits. The Bedrock Converse, Neptune timeout and S3 Vectors values are carried from agent-report-01 (read 2026-11-03) and were not re-read in this run.

ASSUMPTIONS:
- In-place edits of the uncommitted v1 prompt and schemas are acceptable, as stated in repair-04 and the reviewer's opinion.
- A marker makes a name AMBIGUOUS even when institution or coauthor context would pick a candidate, because a marker has no affiliations to compare against.

RISKS AND KNOWN FAILURE MODES:
- Lowercase outside names inside claim text ("geoffrey hinton") are not detected. Only capitalized spans and bundle names are.
- Capitalized topic phrases ("Quantum Computing") are flagged as outside names. This fails safe: the claim is labelled UNSUPPORTED.
- The person-cue rules are heuristic, so unusual phrasings can still yield a plan with no names. In that case no researcher profile is retrieved, and descriptive claims may not name unresolved people.
- "two"/"one" and other spelled-out numbers outside three to twenty are not checked.
- Finding 8: the fact hash is an integrity check, not tamper evidence. I correct the claim in agent-report-01: a writer who rewrites the text and the hash together passes `facts()`. Only `EvidenceRecheck` against the metric store detects that, and only for metric facts and not for ranks. Edge, path and publication facts have no store re-check yet.
- A permanent AUDIT_FAILED remains for a query ID whose audit landed but whose answer write failed, if the retry computes a different answer.
- Evidence bundle items are immutable, so a retry whose semantic scores differ can still CONFLICT on the bundle. This behavior is unchanged.
- The real-Bedrock path is still untested.

MANUAL ACTION REQUIRED:
- code-reviewer re-review in a fresh context.
- Human ruling on the COMMUNITY_RECORDS_UNAVAILABLE gap, the in-place v1 edits, and the audit residual risk above.
- Phase 10 should serve stored answers only through `CollaborationWorkflow.servableAnswer`.
- Ratify and commit (agents do not commit).

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none. Optional and not blocking: storage-engineer re-check readers for edge and path facts (finding 8 coverage beyond metrics), and the CommunityReader follow-up already disclosed.
NEXT GATE: retrieval and groundedness evaluation, code review
```
