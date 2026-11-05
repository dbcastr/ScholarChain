# Phase 09 agent report 04: rag-engineer (adopt core and storage ports)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: rag-engineer
WORK ORDER: Phase 09 rerun (docs/agent-runs/phase-09/repair-03.md). Adopt the core contracts (agent-report-02.md) and storage ports (agent-report-03.md): the ragRuntime fixture section, config.ragRuntime, core QueryAuditRecord/ModelAttempt/StageTiming/StageIssue persisted through putChecked, core NameKey.of, no "no-model" sentinel, the ResearcherNameIndex adapter, metricsWithCommunitySize, GraphReader.works. Reach a passing `sbt check`. I edited only modules/rag/** and prompts/**. Nothing is BLOCKED-ON.

Result: `sbt -batch check` passes end to end with markTestRun (exit=0). Rag has 178 tests passing and 3 opt-in AWS suites ignored. Workflow tests went from 46 to 61.

FILES CREATED (all under /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/workflow/):
- NameIndexDirectorySuite.scala (6 tests): the storage-index adapter.
- CommunityTeamSuite.scala (6 tests): community size and largest-team works.

FILES MODIFIED:
- modules/rag/src/test/resources/scholarchain/rag/rag-config-v1.yaml: the ragRuntime section (same values as agent-report-02).
- Main code, under modules/rag/src/main/scala/scholarchain/rag/workflow/:
  - WorkflowConfig.scala:
    - RagRuntimeSettings is removed. `WorkflowConfig.from(config, binding)` is the only constructor and takes `settings = config.ragRuntime`. It re-checks the core ranges and `semanticTopKPerIndex <= vectorLimit`, and adds `erPolicyVersion`.
    - HardMaxRetries is removed: retries come from `operations.maxWorkflowRetries` and are also stopped by the workflow deadline.
    - New: the WorkflowClock port (monotonic nanos plus a wall clock), StageClock, and the Issues sanitizer.
  - ModelPort.scala: StructuredCaller uses the core ModelAttempt (with modelId), monotonic latency, and a `deadlinePassed` stop.
  - ResearcherResolver.scala:
    - local NameKey removed; uses core `NameKey.of`;
    - new production adapter `NameIndexDirectory` (ResearcherNameIndex to ResearcherDirectory);
    - uses the core IdentityOutcomeStatus;
    - full-page rule and the ER policy check.
  - Facts.scala:
    - `MetricFact.communitySize`;
    - `CommunityCount.communitySize`, `CommunityViewFact.communitySize`;
    - `PublicationFact.maximumTeamOf`;
    - AffiliationRef with an Option name;
    - `IdentityFact.sourceIdsTruncated`;
    - TitleKey (title-key-v1).
  - GraphStages.scala: metricRecord uses metricsWithCommunitySize (checks run, policy and metricRecordId); largest-team works come from `GraphReader.works`; community sizes on the views; an honest community-records gap. The local StageIssue is removed.
  - Evidence.scala: core StageIssue. MaxQueries is replaced by the bound maxResearcherNames + 5 document types. The merges handle the new fields.
  - Synthesis.scala: COMMUNITY_SIZE assertion and check; titles compared with TitleKey; deadline passed to synthesis.
  - Answer.scala: the NoModel sentinel is removed; affiliation labels.
  - CollaborationWorkflow.scala:
    - core QueryAuditRecord, written through `QueryAuditRepository.putChecked`;
    - AuditWrites gains `audit`, and AuditPorts gains `audits`;
    - recordedAt; idempotent rerun;
    - `fromStorage(..., nameIndex, ...)` and `forErRun(..., erRunId, ...)` (both return Either);
    - modelIds come from the actual attempts.
  - PromptTexts.scala: the COMMUNITY_SIZE kind, kept identical to the files (test-enforced).
- /home/daniel/Projects/ScholarChain/prompts/answer-synthesis/answer-synthesis-v1.txt and answer-synthesis-output-v1.schema.json: the COMMUNITY_SIZE assertion kind.
- Tests, under modules/rag/src/test/:
  - WorkflowHarness.scala: ManualWorkflowClock; `config(key -> value*)` rewrites YAML lines and loads through the real core loader; build over storage's InMemoryResearcherNameIndex through the adapter; the EchoModel makes COMMUNITY_SIZE and largest-team PUBLICATION claims.
  - WorkflowWorld.scala: storage ResearcherNameCandidates (Lena's institution has no name); RecordingNameIndex; real community sizes, where the fixture used to write a constant 3.
  - AuditSuite.scala: rewritten, with 3 new tests.
  - ModelOutputSuite.scala: the cap test is replaced by a config-plus-deadline retry test and a config re-check test.
  - ResolverGraphSuite.scala and PlannerInjectionSuite.scala: adapted.
  - BenchmarkSuite.scala: `communitysize:` and `maxteam:` keys.
  - resources/.../benchmark/benchmark-queries-v1.json: bq-07 gains a maxteam key; new bq-40 (community size) and bq-41 (largest-team works, including the hostile title).
  - integration/SynthesisSmokeSuite.scala: WorkflowClock; bounds from config.

COMMANDS RUN:
- `sbt --client` (rag/compile, rag/Test/compile, rag/testOnly, rag/scalafmtAll, rag/Test/scalafmtAll, rag/test), through the one server the format hook started, then `sbt --client shutdown`.
- Mutation checks. Each file was backed up to the scratchpad, mutated, tested, and restored, and every restore was confirmed by diff. All 7 mutations were killed:
  - full page counted with `>` instead of `>=`;
  - ORCID/OpenAlex merge dropped;
  - stage-clock clamp removed;
  - sanitizer bypassed;
  - COMMUNITY_SIZE check always supported;
  - idempotent-rerun path disabled;
  - community size dropped from MetricFact.
- `sbt -batch check`, run once, alone, after the last source change. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/dcf0900d-7cbd-45dc-a496-cec3432077a8/scratchpad/sbt-check-rerun.log. No sbt JVM is running now.
- One Bash command was BLOCKED by guard-dangerous ("Secret access denied"). It was a python heredoc that edits WorkflowWorld.scala, and its text contained the Scala expression `x.key`, which the private-key pattern matched. No secret file was involved. I did not retry it in the shell; I made the same edits with the Edit tool. Please confirm this is acceptable; the false positive may be worth a note to factory-engineer.

TEST RESULTS (exact lines from the final `sbt -batch check`):
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
[info] Passed: Total 287, Failed 0, Errors 0, Passed 287
[info] Passed: Total 287, Failed 0, Errors 0, Passed 287
[info] Passed: Total 178, Failed 0, Errors 0, Passed 178, Ignored 3
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130
[info] Passed: Total 284, Failed 0, Errors 0, Passed 284, Ignored 2
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 119, Failed 0, Errors 0, Passed 119
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[success] Total time: 393 s (0:06:33.0), completed Nov 3, 2026, 6:13:48 PM
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
exit=0

Workflow suites, all with 0 failures:
- PlannerInjectionSuite 10
- ResolverGraphSuite 11
- VerifierSuite 7
- ModelOutputSuite 13
- AuditSuite 7
- NameIndexDirectorySuite 6
- CommunityTeamSuite 6
- BenchmarkSuite 1
- SynthesisSmokeSuite: ignored (opt-in, not run)

VALIDATION RESULTS:
- The scalafmt check passed and checkBuildPolicy is OK.
- The check stays offline; the AWS suites show as ignored.
- Every persisted audit record passed the core Validator and `QueryAuditRecord.checkAgainst` through putChecked. Tests read the stored records back.

PROMPT AND MODEL VERSIONS:
- Prompts:
  - answer-synthesis-v1 now lists the COMMUNITY_SIZE kind;
  - semantic-context-preamble-v1, metric-glossary-v1, abstention-v1.
- Schemas:
  - answer-synthesis-output-v1: 13 kinds, adding COMMUNITY_SIZE;
  - graph-evidence-v1, semantic-context-v1, query-audit-v1 (core).
- I edited answer-synthesis-v1 and its output schema in place rather than bumping to v2. v1 was never ratified or committed. Please confirm.
- Stage versions:
  - collaboration-workflow-v1, query-planner-v1, researcher-resolver-v1, collaboration-metrics-v1, path-finder-v1, community-analyst-v1, semantic-context-agent-v1, evidence-builder-v1;
  - claim-verification-v1, answer-policy-v1, fact-text-v1;
  - name-key-v1 (core), title-key-v1 (new), name-index-directory-v1.
- Models:
  - Synthesis is `models.synthesisModel` via Bedrock Converse. Each ModelAttempt records its modelId.
  - modelIds is the distinct set of models actually called. It is empty for an abstention where no model was called. The planner and verifier are deterministic.

ALLOWED PLAN OPERATIONS:
- Unchanged: only the core QueryOperation enum, from fixed keyword rules and character grammars.
- Top-N, depth and the vector top-k are clipped to configuration.
- Ranking uses the named measure only; there is no composite score.

IDENTITY-RESOLUTION BEHAVIOR:
- Production is NameIndexDirectory over storage's ResearcherNameIndex: DynamoDB EL4/EL5 through `CollaborationWorkflow.forErRun`; tests use InMemoryResearcherNameIndex.
- The index must match `entityResolution.policyVersion`. Every candidate is re-checked: ID, ER run equals the provenance run, policy, confidence.
- sourceIds is the canonical set of accepted mention IDs, `orcid:<iD>` and the OpenAlex author IDs. `sourceIdsTruncated` is set when the index kept fewer IDs than exist.
- Affiliations carry `name: Option`: an unnamed institution is shown by its ID and never matches an institution name.
- A name with no name-key-v1 key is NOT_FOUND and is never looked up.
- Exactly `resolverCandidateLimit` results is AMBIGUOUS ("possibly more") and never resolves, even with limit 1 (tested).
- RESOLVED needs exactly one remaining candidate with confidence >= acceptThreshold. Otherwise the answer abstains and lists the candidates. Wei Zhang stays AMBIGUOUS.
- IdentityOutcome.researcherId is set exactly when RESOLVED.

GRAPH QUERY TEMPLATES:
- Only storage's templates: researcher-by-id-v1, direct-coauthors-v1, coauthor-edge-by-id-v1, works-by-ids-v1, paths-depth-1..6-v1.
- works-by-ids-v1 now also serves `GraphReader.works` for largest-team works:
  - one request per question;
  - at most `plan.graphLimit` distinct IDs and `ragRuntime.maxWorksPerEdge` per researcher;
  - resolved researchers come first, so a ranking cannot crowd them out.
- Metrics come only from MetricsReader: `metricsWithCommunitySize` and the stored top-k. A read from another run or policy, or with a mismatched metricRecordId, is refused as CORRUPT.

VERIFICATION RULES (claim-verification-v1): as in the first pass, plus:
- COMMUNITY_SIZE: exact integer against the cited metric record's communitySize. A wrong value or wrong window is CONFLICTING; no stored size counts as missing; vector-only evidence is UNSUPPORTED (tested).
- Titles are compared with title-key-v1, which keeps trailing numbers, instead of the person-name key, which strips 4-digit suffixes (tested: a "...optimizers 2" title is CONFLICTING).
- Largest-team PUBLICATION claims verify against the works-by-ids facts.

ABSTENTION BEHAVIOR:
- Unchanged cases: refused plan, unresolved identity, no graph evidence, a window without metrics, input budget exceeded, deadline, invalid output after the bounded retries, nothing verified.
- New: retries stop when the deadline passes, even if configured retries remain (tested: 3 of 6 attempts).
- Abstentions without a model call have empty modelIds.
- Every abstention is audited. Any audit write failure (AccessDenied, Throttled after retries) returns AuditFailed and no answer (tested).
- A repeated identical query returns the stored first audit record (writes all UNCHANGED). A different question under the same query ID fails closed.

GROUNDEDNESS AND RETRIEVAL RESULTS (benchmark-queries-v1: 41 questions, 16 categories, offline, fake-synthesis-v1):
- Deterministic graph retrieval:
  - plan operations 100% (exact 100%), ranking metric 100%, window 100%;
  - identity outcome 100%, abstention 100%;
  - graph evidence recall 66/66 keys over 36 questions.
- Semantic retrieval (descriptive context only), measured separately: expected documents in context 27/27 over 25 questions; MRR 0.723.
- Groundedness:
  - 244 claims: VERIFIED 238, PARTIALLY_SUPPORTED 6, UNSUPPORTED 0, CONFLICTING 0;
  - claim support rate 97.5%;
  - every non-verified claim is labelled;
  - every numeric verified claim cites graph evidence.
- Caveat: the fixture, the expectations and the fake model are mine. There is no held-out set and no real LLM.

AWS LIMITS RELIED ON: no new limits. The Bedrock Converse, Neptune timeout and S3 Vectors limits are carried from agent-report-01 (read 2026-11-03) and were not re-read in this run. The audit item size relies on DynamoDB's item limit, which storage owns; I did not verify it from documentation in this run.

ASSUMPTIONS:
- Services supply the GraphBinding and the ER run ID (`forErRun`).
- Community size comes only from metric records. Neighbour communities are those of the examined direct coauthors, now with their stored sizes.
- The input and output format limits `QueryPlanner.MaxQuestionCodePoints` (2000) and `AnswerPolicy.MaxSummaryChars` (4000) remain contract constants. Core has no config key for them; an optional domain follow-up could add them. Every runtime resource bound is configured.

RISKS AND KNOWN FAILURE MODES:
- Carried from the first pass:
  - the rule-based planner misses unusual phrasings;
  - spelled-out numbers are not checked;
  - qualitative wording can remain in a verified summary;
  - metric facts and the stored communitySize are not covered by any content hash.
- Community-level records are reported as missing evidence (COMMUNITY_RECORDS_UNAVAILABLE): full member lists and cross-community edge counts. Per repair-03 the human architect must accept or reject this gap.
- `operations.maxWorkflowRetries` has no upper range in core. Retries are now bounded by it and by the deadline only.
- An idempotent rerun returns the first run's timings and recordedAt.
- The real-Bedrock path is still untested.

MANUAL ACTION REQUIRED:
- Review the guard false positive above.
- Accept or reject the community-records gap, and the in-place edit of the v1 prompt and schema.
- code-reviewer review of the whole phase diff.
- Ratify and commit (agents do not commit).

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none. Optional and not blocking: spark-engineer and storage-engineer for a CommunityReader; domain-engineer for a range on maxWorkflowRetries and config keys for the two contract limits.
NEXT GATE: retrieval and groundedness evaluation, code review
```
