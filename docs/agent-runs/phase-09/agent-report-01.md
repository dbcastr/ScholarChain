# Phase 09 agent report 01: rag-engineer (runtime workflow, first pass)

Archived verbatim by the orchestrator.

```text
STATUS: BLOCKED-ON
OWNER: rag-engineer
WORK ORDER: Phase 09, docs/agent-runs/phase-09/prompt.md. Build the runtime ScholarChain collaboration-analysis workflow: ten stages as a library entry point, versioned prompts and schemas, controls, an offline benchmark of 30 or more questions, and tests.

The workflow, prompts, schemas, controls, benchmark and tests are all done, and `sbt check` passes offline. I am returning BLOCKED-ON, once, for the `core` and `storage` items listed at the end. Without them, production wiring has no name-to-researcher lookup, part of the audit record is not stored durably, and the runtime bounds are not read from configuration. No build change is needed.

FILES CREATED:
- modules/rag/src/main/scala/scholarchain/rag/workflow/WorkflowConfig.scala (GraphBinding, RagRuntimeSettings, WorkflowConfig)
- modules/rag/src/main/scala/scholarchain/rag/workflow/ModelPort.scala (ModelClient, the Bedrock Converse adapter, StructuredCaller, JsonSchemaSubset)
- modules/rag/src/main/scala/scholarchain/rag/workflow/Facts.scala (typed deterministic facts, `fact-text-v1`)
- modules/rag/src/main/scala/scholarchain/rag/workflow/QueryPlanner.scala
- modules/rag/src/main/scala/scholarchain/rag/workflow/ResearcherResolver.scala (includes the ResearcherDirectory seam and NameKey)
- modules/rag/src/main/scala/scholarchain/rag/workflow/GraphStages.scala (CollaborationMetrics, PathFinder and CommunityAnalyst agents)
- modules/rag/src/main/scala/scholarchain/rag/workflow/Evidence.scala (SemanticContextAgent, GraphEvidenceBlock, EvidenceBuilder)
- modules/rag/src/main/scala/scholarchain/rag/workflow/Synthesis.scala (AnswerSynthesisAgent, ClaimVerifier, Prompts)
- modules/rag/src/main/scala/scholarchain/rag/workflow/Answer.scala (AnswerPolicy)
- modules/rag/src/main/scala/scholarchain/rag/workflow/CollaborationWorkflow.scala (entry point, audit stage, QueryAuditRecord)
- modules/rag/src/main/scala/scholarchain/rag/workflow/PromptTexts.scala (byte-identical runtime copies of the prompts/ files, enforced by a test)
- prompts/answer-synthesis/answer-synthesis-v1.txt, answer-synthesis-output-v1.schema.json, graph-evidence-v1.schema.json, metric-glossary-v1.txt, abstention-v1.txt
- modules/rag/src/test/resources/scholarchain/rag/benchmark/benchmark-queries-v1.json (39 questions)
- modules/rag/src/test/scala/scholarchain/rag/workflow/: WorkflowWorld.scala (fixture world), WorkflowHarness.scala (fake models, harness), BenchmarkSuite.scala, PlannerInjectionSuite.scala, ResolverGraphSuite.scala, VerifierSuite.scala, ModelOutputSuite.scala, AuditSuite.scala
- modules/rag/src/test/scala/scholarchain/rag/integration/SynthesisSmokeSuite.scala (opt-in real-Bedrock test, tagged AwsIntegration; not run)

FILES MODIFIED: none. No tracked file changed; all work is new files in modules/rag/** and prompts/**. The Phase 8 code (SemanticContextRetriever and the semantic-context-v1 block encoding, SemanticContext.toEvidenceItem, PromptFragments.SemanticContextPreamble, TokenEstimate, ExactMetricGuard, BedrockErrors) is reused unchanged rather than duplicated.

COMMANDS RUN:
- `sbt --client` (rag/compile, rag/testOnly, rag/scalafmt, rag/test) through the single sbt server the format hook had started, then `sbt --client shutdown`.
- `sbt -batch check`, run twice, one at a time. Both passed; the second run is after the last source change. No sbt JVM is running now.
- curl of public AWS documentation pages into the scratchpad (read only).
- One Bash command was BLOCKED by guard-dangerous because a hostile test question I passed as shell text contained literal AWS CLI S3 deletion text. I did not retry it. Since then no shell command carries such text. In the test sources the AWS CLI and SQL hostile strings are built from fragments at run time (PlannerInjectionSuite `awsCli` and `sqlDrop`) and are never executed. Please confirm this is acceptable.

TEST RESULTS: exact observed output of the final `sbt -batch check`, scratchpad log sbt-check-2.log:
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain)...
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
==> i scholarchain.rag.integration.BedrockSmokeSuite ignored
==> i scholarchain.rag.integration.SynthesisSmokeSuite ignored
==> i scholarchain.rag.integration.AwsIngestionSuite ignored
[info] Passed: Total 252, Failed 0, Errors 0, Passed 252
[info] Passed: Total 252, Failed 0, Errors 0, Passed 252
[info] Passed: Total 162, Failed 0, Errors 0, Passed 162, Ignored 3      <- rag
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130
[info] Passed: Total 250, Failed 0, Errors 0, Passed 250, Ignored 2
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 119, Failed 0, Errors 0, Passed 119
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[success] Total time: 397 s (0:06:37.0), completed Nov 3, 2026, 4:52:00 PM
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
exit=0
The 46 new workflow tests pass:
- PlannerInjectionSuite: 10
- ResolverGraphSuite: 11
- VerifierSuite: 7
- ModelOutputSuite: 12
- AuditSuite: 4
- BenchmarkSuite: 1
- SynthesisSmokeSuite: 1, ignored (opt-in only)

VALIDATION RESULTS:
- scalafmt check: passed.
- checkBuildPolicy: OK.
- `sbt check` stays AWS-free and offline; the AWS-tagged suites show as ignored.
- Prompt and schema runtime copies are byte-identical to their files (test).
- The graph evidence blocks of real runs validate against graph-evidence-v1 (test).

PROMPT AND MODEL VERSIONS:
- Prompts:
  - answer-synthesis-v1: the system prompt. It asks for the JSON object only, with no reasoning or chain of thought, and treats all blocks as data.
  - semantic-context-preamble-v1: Phase 8, reused.
  - metric-glossary-v1: deterministic note explaining the measures.
  - abstention-v1: deterministic abstention text.
- Schemas:
  - answer-synthesis-output-v1: closed objects and no reasoning field. It defines 12 assertion kinds: METRIC_VALUE, RANK_POSITION, COAUTHOR_EDGE, PATH, SAME_COMPONENT, DIFFERENT_COMPONENT, SAME_COMMUNITY, DIFFERENT_COMMUNITY, COMPONENT_SIZE, CROSS_COMMUNITY_COAUTHORS, PUBLICATION, IDENTITY.
  - graph-evidence-v1: the escaped deterministic evidence block.
  - semantic-context-v1: Phase 8.
- Other versions: query-planner-v1, researcher-resolver-v1, collaboration-metrics-v1, path-finder-v1, community-analyst-v1, semantic-context-agent-v1, evidence-builder-v1, claim-verification-v1, answer-policy-v1, fact-text-v1, name-key-v1, graph-path-id-v1, answer-hash-v1, query-audit-v1, collaboration-workflow-v1.
- Models:
  - Synthesis: `models.synthesisModel`, called through Bedrock Converse.
  - Planner: deterministic, so the plan's modelId and promptVersion are null.
  - Verifier: deterministic; `models.verificationModel` is not called.
  - Answers produced without any model call record modelIds = ["no-model"] (see the domain request below).
- Every answer records its prompt and model versions; the audit record also lists every stage and schema version.

ALLOWED PLAN OPERATIONS:
- Only the core QueryOperation enum: RESEARCHER_RANKING, MAXIMUM_TEAM_SIZE, DIRECT_COAUTHORS, SHORTEST_PATH, COMPONENT_LOOKUP, COMMUNITY_COMPARISON, BRIDGE_RANKING, TEMPORAL_COMPARISON, TOPIC_FILTER, INSTITUTION_FILTER, SEMANTIC_EXPLANATION.
- Operations and the metric come from fixed keyword rules. Names, IDs, institutions and topics pass fixed character grammars and length bounds.
- Requested top N and hop depth are clipped to configuration and noted in the answer.
- Ranking rule: the plan ranks by the measure the question names: breadth (DISTINCT_COAUTHOR_COUNT), strongest repeated collaboration (WEIGHTED_DEGREE), bridges (BRIDGE_SCORE), team size, publications, or coreness. A question with no named measure gets no ranking. There is no composite score.

IDENTITY-RESOLUTION BEHAVIOR:
- Researcher IDs in the question resolve only when the directory knows them.
- Names are looked up by `name-key-v1`. With several candidates, a plan institution or a researcher already resolved who is a direct coauthor may narrow them to one.
- RESOLVED only when exactly one candidate remains and its confidence is at least `entityResolution.acceptThreshold`. Otherwise AMBIGUOUS, LOW_CONFIDENCE, NOT_FOUND or LOOKUP_FAILED. A full candidate page never resolves.
- Every candidate carries its source IDs, affiliations, confidence and coauthor context, as IDENTITY_RESOLUTION evidence.
- Any unresolved name gives an abstaining answer listing the candidates, without calling the model.
- Proven by test: the two fixture researchers named "Wei Zhang" stay AMBIGUOUS. They resolve only with "at Network Science Institute" (institution) or "with Greta Lindqvist" (coauthor context).

GRAPH QUERY TEMPLATES:
- Only storage's GraphReader templates: researcher-by-id-v1, direct-coauthors-v1, coauthor-edge-by-id-v1, works-by-ids-v1 (inside edge evidence), and paths-depth-1..6-v1. The depth used is `plan.maxPathDepth`, at most `retrieval.maxPathDepth`.
- Limits: `plan.graphLimit` (at most `retrieval.graphLimit`), `maxPaths`, `maxEdgeEvidenceFetches`; timeout from `neptune.queryTimeoutMs`.
- Metrics come only from MetricsReader: point reads and the stored exact top-k.
- A test records every request: only template texts, and only validated IDs, integers and the policy version as parameters, including for 10 hostile questions (Cypher, `drop()`, Gremlin, AWS CLI text, SQL, JSON breakout, block-tag spoofing, control characters).

VERIFICATION RULES (claim-verification-v1):
- The verifier is deterministic and reads only the evidence bundle; facts are parsed back from the evidence text.
- Cited evidence IDs not in the bundle (fabricated) are removed.
- Each assertion is checked against cited deterministic facts. Numbers are exact for counts and within 0.005 for averages, weighted degree and bridge score. Windows, path node sequence and hop count, joint counts, component and community IDs, publication title and year, and RESOLVED identity are also checked.
- An assertion cited only by semantic (vector) evidence counts as missing.
- Claim text checks:
  - every number must be an assertion value or a year in cited evidence;
  - every researcher name must be covered by the claim's evidence;
  - every quoted title must be a cited publication;
  - a descriptive claim that states a graph relation from vector evidence only is unsupported.
- Statuses: CONFLICTING if any assertion contradicts the evidence; UNSUPPORTED if nothing valid is cited, no assertion is supported, or the text fails; PARTIALLY_SUPPORTED if some assertions are missing, IDs were removed, or the claim is descriptive; VERIFIED otherwise.
- Tampered fact text (content-hash mismatch) is not treated as evidence.
- Answer policy: VERIFIED claims kept unlabelled; PARTIALLY_SUPPORTED kept with a label; CONFLICTING and UNSUPPORTED kept only with an explicit label and never used in the summary. The model's summary is used only when no claim is CONFLICTING or UNSUPPORTED and its numbers and names pass the checks; otherwise a deterministic summary of the verified claims replaces it.
- Tests cover all four statuses: fabricated IDs, altered numbers, wrong window, wrong hops, wrong joint count, wrong year, wrong component, vector-only evidence for graph facts, an ambiguous identity cited as resolved, and verification of the persisted bundle.

ABSTENTION BEHAVIOR (fail closed): the answer abstains in each of these cases:
- a refused plan (bad window, too many or too long names, question too long);
- an unresolved identity;
- no graph evidence for a graph question, or no evidence at all;
- a window without stored metrics;
- the prompt does not fit the input budget even without semantic context (no model call);
- the workflow deadline (`operations.synchronousDeadlineMs`) passes;
- the model output is still invalid after 1 + `operations.maxWorkflowRetries` attempts (capped at 3 retries), or a permanent model failure occurs;
- no claim is VERIFIED or PARTIALLY_SUPPORTED.

Every abstention is audited. If an audit write fails, the workflow returns an error and no answer.

GROUNDEDNESS AND RETRIEVAL RESULTS: benchmark-queries-v1, 39 questions in 16 categories, offline, fixture graph and vectors, deterministic fake model:
- Deterministic graph retrieval:
  - plan operations 100% (exact match 100%), ranking metric 100%, window 100%;
  - identity outcome 100%, abstention 100%;
  - graph evidence recall 58/58 keys over 34 questions.
- Semantic retrieval, measured separately:
  - expected documents found in context: 27/27 over 25 questions;
  - MRR 0.723.
- Groundedness:
  - 212 claims: 206 VERIFIED, 6 PARTIALLY_SUPPORTED (descriptive semantic claims), 0 UNSUPPORTED, 0 CONFLICTING;
  - claim support rate 97.2%;
  - every non-verified claim is labelled;
  - every numeric verified claim cites graph evidence.
- In the injection tests, injected claims from a "gullible" fake model are all UNSUPPORTED and labelled, while plan, graph evidence and the other verdicts are unchanged.
- Caveat: I wrote the fixture, the expectations and the fake model together with the implementation. There is no held-out set, and the fake model only measures the pipeline, not a real LLM.

AWS LIMITS RELIED ON (read 2026-11-03 by curl of the public pages):
- Bedrock Converse (https://docs.aws.amazon.com/bedrock/latest/APIReference/API_runtime_Converse.html):
  - fields system, messages, inferenceConfig;
  - stopReason values include max_tokens;
  - errors: Throttling 429, ModelNotReady 429, ModelTimeout 408, ModelError 424, ServiceUnavailable 503, InternalServer 500, Validation 400, AccessDenied 403, ResourceNotFound 404.
- API_runtime_InferenceConfiguration.html: maxTokens at least 1; temperature 0 to 1.
- API_runtime_TokenUsage.html: inputTokens, outputTokens and totalTokens are required integers.
- Neptune (https://docs.aws.amazon.com/neptune/latest/userguide/parameters.html): neptune_query_timeout 10 to 2,147,483,647 ms, default 120,000; the lowest of the configured timeouts wins.
- S3 Vectors (https://docs.aws.amazon.com/AmazonS3/latest/userguide/s3-vectors-limitations.html): top-K up to 10,000 per QueryVectors request, up to 100 results per page. This bound is storage's; rag adds at most 6 queries per question, each with at most `plan.vectorLimit` results.
- Unverified: per-model context windows and output caps of the configured synthesis model. These are bounded only by maxInputTokens and maxOutputTokens.

ASSUMPTIONS:
- Services (Phase 10) supply GraphBinding: graph run ID, graph policy, metric version, and the dataset snapshots from the artifact registry and the run manifest.
- Until core has a ragRuntime config section, RagRuntimeSettings values are constructor parameters.
- TEMPORAL_COMPARISON reads all configured windows.
- A named-researcher metric question ("how many coauthors does X have") is planned as RESEARCHER_RANKING with names.
- Runtime path IDs use `graph-path:<window>:<hex>` (content-addressed), which cannot collide with Spark's `path:` IDs.

RISKS AND KNOWN FAILURE MODES:
- The rule-based planner misses unusual phrasings (they fall back to SEMANTIC_EXPLANATION or an abstention). Title-case phrases can be taken for names, which leads to a conservative NOT_FOUND abstention.
- The number check does not see spelled-out numbers ("three") or digits next to "-" or ":".
- A model summary can still contain unverifiable qualitative wording when every claim is verified.
- Metric facts cannot be checked for tampering, because Spark provenance has no content hash.
- Community sizes and community-level records are reported missing.
- Cross-community views are bounded and may be truncated (flagged in the evidence).
- The directory port has no production implementation yet.
- The real-Bedrock path is untested; its smoke suite exists but was not run.

MANUAL ACTION REQUIRED:
- Review the guard-block incident above and the fragment-built hostile strings.
- Ratify the phase.
- Commit (agents do not commit).

BLOCKED-ON OWNER: domain-engineer; storage-engineer. build-engineer: none.

BLOCKED-ON EVIDENCE:

domain-engineer (modules/core):
1. A `ragRuntime` configuration section (no defaults, no extra keys, no environment placeholders) with these fields and ranges. Cross-check: semanticTopKPerIndex must not exceed retrieval.vectorLimit.

   | Field | Type | Range |
   |---|---|---|
   | defaultRankingSize | Int | 1..100 |
   | maxResearcherNames | Int | 1..10 |
   | maxNameLength | Int | 8..200 |
   | maxFilterTermLength | Int | 8..200 |
   | resolverCandidateLimit | Int | 1..50 |
   | coauthorContextSize | Int | 0..25 |
   | maxEdgeEvidenceFetches | Int | 0..50 |
   | maxWorksPerEdge | Int | 1..20 |
   | maxPaths | Int | 1..10 |
   | maxGraphEvidenceItems | Int | 1..500 |
   | maxGraphEvidenceTokens | Int | 64..200000 |
   | semanticTopKPerIndex | Int | 1..100 |
   | maxInputTokens | Int | 256..1000000 |
   | maxOutputTokens | Int | 64..32768 |
   | maxClaims | Int | 1..50 |
   | temperature | Double | 0..1 |

2. A `QueryAuditRecord` (query-audit-v1) with a validator. Fields and rules:

   | Field | Type | Rule |
   |---|---|---|
   | queryId | String | QueryId |
   | questionHash | String | ContentHash |
   | plannerVersion | String | VersionLabel |
   | operations | Vector[QueryOperation] | |
   | resolvedResearcherIds | Vector[String] | ResearcherId |
   | identityOutcomes | Vector[(query String, at most 200 chars; status)] | status is one of RESOLVED, AMBIGUOUS, LOW_CONFIDENCE, NOT_FOUND, LOOKUP_FAILED |
   | evidenceBundleId | String | EvidenceBundleId |
   | graphEvidenceIds, semanticEvidenceIds, omittedEvidenceIds | Vector[String] | distinct EvidenceIds |
   | metricVersions | Vector[String] | VersionLabel |
   | graphRunId | String | RunId |
   | graphPolicyVersion | String | VersionLabel |
   | promptVersions | Vector[String] | non-empty VersionLabels |
   | schemaVersions, stageVersions | Vector[String] | VersionLabels |
   | modelIds | Vector[String] | non-empty tokens |
   | modelAttempts | Vector[attempt >= 1, outcome, inputTokens Option[Int >= 0], outputTokens Option[Int >= 0], latencyMs >= 0] | outcome is one of VALID, INVALID_OUTPUT, MODEL_FAILURE |
   | inputTokens, outputTokens | Option[Long >= 0] | |
   | inputTokenEstimate | Option[Int] | |
   | stageTimings | Vector[(stage, millis >= 0)] | |
   | latencyMs | Long | >= 0 |
   | verification | Vector[(ClaimId, VerificationStatus)] | claim IDs distinct |
   | abstained | Boolean | |
   | answerHash | String | ContentHash; must equal the answer's |
   | issues | Vector[(stage, code, message)] | message at most 300 chars |
   | recordedAt | String | ISO-8601 instant; data only, never an input to an ID |

   The rag-local version is `CollaborationWorkflow.QueryAuditRecord`.

3. AnswerProvenance: allow empty `modelIds` when `abstained == true` and no model was called. Today rag writes the sentinel "no-model".

4. Optional, not blocking:
   - a core GraphPathId formula (rag uses graph-path-id-v1 locally);
   - a shared `name-key-v1` formula;
   - a `RESEARCHER_METRICS` operation;
   - `QueryPlan.comparisonWindows: Vector[TimeWindow]`.

storage-engineer (modules/storage):
1. A name index, `ResearcherNameIndex`, with storage-owned record `ResearcherNameCandidate`:
   - Record fields: researcherId, displayName, sourceIds, affiliations (institutionId, name), confidence (0 to 1, the minimum over accepted decisions), erPolicyVersion, erRunId, sourceUri, provenance (provenance.runId must equal erRunId).
   - `candidatesByName(nameKey: String, limit: Int): Either[StorageError, Vector[ResearcherNameCandidate]]`:
     - nameKey is computed with name-key-v1;
     - only ACCEPTED decisions under the configured ER policy;
     - ordered by researcher ID (IdOrdering);
     - limit 1..50, otherwise INVALID;
     - read-only, with retries through the Retrier.
   - `candidateById(researcherId: String): Either[StorageError, Option[ResearcherNameCandidate]]`.
   - rag adapts it to its `ResearcherDirectory` seam.
   - The underlying data needs display names and affiliations in the ER outputs; please route this to entity-resolution-engineer if needed.
2. Community reads:
   - expose the stored `communitySize` attribute: `MetricsReader.metricsWithCommunitySize(researcherId, window, metricVersion, graphRunId): Either[StorageError, Option[(ResearcherMetrics, Option[Long])]]`;
   - optionally `CommunityReader.community(graphRunId, window, metricVersion, communityId, limit 1..graphLimit)`, returning size, a bounded member sample, and bounded neighbour-community edge counts, with provenance.
3. A public `GraphReader.works(workIds: Vector[String], limit: Int)` on works-by-ids-v1 (limit within the graph bound; IDs validated), for the titles of maximum-team works.
4. `QueryAuditRepository.put(record): Either[StorageError, WriteOutcome]` and `get(queryId)`: immutable conditional writes, never expiring (EvidenceBundle-table style). This depends on domain item 2.

NEXT GATE: retrieval and groundedness evaluation, code review. After the prerequisites, rerun rag-engineer in a fresh context to adapt to the core and storage ports, then code-reviewer reviews the whole phase diff.
```
