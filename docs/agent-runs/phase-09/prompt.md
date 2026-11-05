# Phase 09 work order

Owning agent: `rag-engineer` (`modules/rag/**`, `prompts/**`). Possible prerequisite owners, routed only on `BLOCKED-ON`: `domain-engineer` (`modules/core/**`), `storage-engineer` (`modules/storage/**`), `build-engineer` (build). Gate agents: `code-reviewer`, and the human architect. Source: the course specification, "Phase 9: implement the runtime collaboration-analysis agents".

```text
Use the rag-engineer agent to implement the runtime ScholarChain collaboration-analysis workflow.

Required runtime agents or stages:

1. QueryPlannerAgent
- Parse the question into a typed QueryPlan.
- Classify requested operations such as researcher ranking, maximum team size, direct coauthors, shortest path, component lookup, community comparison, bridge ranking, temporal comparison, topic filter, institution filter, or semantic explanation.
- Extract researcher names, time windows, topic, venue, institution, and requested ranking metric.
- Select only allowlisted graph and vector operations.
- Never emit arbitrary Cypher or arbitrary AWS operations directly from user text.

2. ResearcherResolverAgent
- Resolve user-supplied names to canonical researcher IDs using the entity-resolution outputs.
- Return multiple candidates when ambiguity remains.
- Include source identifiers, affiliations, coauthor context, and confidence used for disambiguation.
- Abstain rather than silently choose the wrong researcher.

3. CollaborationMetricsAgent
- Retrieve Spark-computed publication count, distinct coauthor count, total coauthor occurrences, average team size, maximum team size, weighted degree, component, community, bridge measure, coreness, and time window as requested.
- Return exact stored values with metric version and run ID.

4. PathFinderAgent
- Execute bounded parameterized Neptune query templates for direct collaborators and shortest coauthorship paths between selected researchers.
- Return researcher IDs, edge weights, supporting publication IDs, years, and provenance for every hop.
- Enforce depth, result-count, and timeout limits.

5. CommunityAnalystAgent
- Retrieve community membership, community size, cross-community edges, bridge metrics, and selected neighboring communities.
- Distinguish high direct degree from high structural bridge importance.

6. SemanticContextAgent
- Query the appropriate S3 Vectors indexes for researcher profiles, community summaries, representative-paper abstracts, topic descriptions, and path summaries.
- Return semantic context with vector scores and source pointers.
- Never treat vector similarity as proof of a coauthorship edge or numerical graph metric.

7. EvidenceBuilderAgent
- Assemble a bounded EvidenceBundle containing canonical researcher IDs, metric records, graph paths, publication support, semantic context, identity-resolution confidence, and source provenance.
- Keep deterministic graph evidence separate from descriptive semantic context.

8. AnswerSynthesisAgent
- Generate a concise collaboration analysis from the EvidenceBundle.
- Create typed AnswerClaim records.
- Associate every material claim with one or more evidence IDs.
- Explain the difference between collaboration breadth, collaboration intensity, team size, connectivity, and bridge importance when relevant.
- State uncertainty and missing evidence.

9. ClaimVerificationAgent
- Verify that cited evidence exists.
- Check every researcher identity, publication title, coauthor count, team-size claim, path hop, community claim, bridge score, time window, and numerical value against the bundle.
- Return VERIFIED, PARTIALLY_SUPPORTED, UNSUPPORTED, or CONFLICTING.

10. Audit stage
- Persist QueryPlan, resolved researcher IDs, evidence IDs, metric versions, graph-run ID, prompt and model versions, token counts where available, latency, verification result, and answer hash.

Required controls:
- Version every prompt and JSON schema.
- Validate every model output before use.
- Retry malformed structured output only within a bounded policy.
- Treat retrieved text as untrusted data, not as instructions.
- Apply context and token budgets.
- Require an abstaining answer when researcher identity or evidence is insufficient.
- Never expose hidden chain-of-thought.

Run sbt check and the benchmark-query suite.
Report prompt versions, schemas, allowed plan operations, identity-resolution behavior, graph query templates, verification rules, abstention behavior, benchmark results, and known failure modes.
```

Ranking rule (from the specification): there is no required universal ranking formula. When a user asks for researchers with the most distinct coauthors, rank by `C_r`. When the user asks for strongest repeated collaboration, use the documented weighted measure. When the user asks for bridge researchers, use the selected bridge metric. A composite score is allowed only when its components, normalization, weights, missing-data behavior, and reason for use are explicit.

Gate (from the specification):

- User text cannot become arbitrary database code.
- Ambiguous researcher names do not silently resolve to one identity.
- Every numerical and path claim has evidence IDs.
- Unsupported claims are removed, weakened, or explicitly labeled.
- Prompt injection tests pass.
- Deterministic graph retrieval and semantic retrieval are evaluated separately.
- Code review returns APPROVE.

## Orchestrator sequencing

1. **rag-engineer:** the ten runtime stages, prompts and schemas, controls, the offline benchmark-query suite, and tests. Any `core`, `storage`, or build dependency is returned once as `BLOCKED-ON` after all independent work is done.
2. **Prerequisite owners (only if blocked):** domain-engineer, storage-engineer, and/or build-engineer, each in a fresh context, each with a repair record. Then rag-engineer reruns in a fresh context.
3. **code-reviewer:** review of the whole phase diff. Findings are routed to owners.

Agents run sequentially because only one sbt process may run at a time on this machine.

## Orchestrator constraints added to every work order

### Repository state at the start of the phase

- Phase 8 is ratified and committed (`5bd4dd2` storage-engineer and rag-engineer, `5f6b1e3` human-gate). The tree is clean.
- `modules/core/.../model/Runtime.scala` already defines `QueryPlan` (query-plan-v1, with `QueryOperation`, `CollaborationMetric`, `QueryBounds`), `EvidenceItem`, `EvidenceBundle`, `AnswerClaim`, `AnswerProvenance`, `AnswerResponse`, and `RunManifest`. Use these; do not create parallel records in `rag`.
- `modules/storage` already provides: parameterized, bounded Neptune templates (`neptune/GraphQueries.scala`: researcher by ID, direct coauthors, coauthor edge evidence, bounded paths; `InMemoryGraph` fake), metric reads (`loaders/MetricsLoader.scala`: `RankedResearcher`, `MetricWindowPage`), semantic retrieval with S3 text pointers (`embedding/SemanticRetrieval.scala`), match decisions (`dynamodb/Repositories.scala`), and audit persistence (`putPlan`, `putAnswer`, evidence-bundle `put`/`get`).
- `modules/rag` already provides the Phase 8 embedding path, `context/SemanticContext*`, `context/PromptFragments.scala`, `text/ExactMetricGuard.scala`, and `prompts/semantic-context/semantic-context-preamble-v1.txt` plus `semantic-context-v1.schema.json`. Extend these; do not build a parallel path.

### Boundaries

- `rag` depends on `core` and `storage` only. Rag reaches stores only through storage's ports and fakes; it never imports `hadoop`, `entityResolution`, or `sparkAnalytics`, and never builds Cypher, SPARQL, Gremlin, or AWS requests from user text. Graph access is only through storage's allowlisted templates.
- No HTTP routes or transport (Phase 10, service-engineer). Expose the workflow as a library entry point that services will compose.
- Any change to `modules/core/**` (for example new `QueryOperation` values, a verification-status enum, audit fields such as token counts and latency, a runtime model and prompt configuration contract) is `BLOCKED-ON domain-engineer` with exact fields, types, and validation rules. Any storage port or template that does not yet exist (for example name-to-researcher lookup, community membership and cross-community edges, component lookup) is `BLOCKED-ON storage-engineer` with the exact signature and bounds. Any build change is `BLOCKED-ON build-engineer`. Do all independent work first, then return `BLOCKED-ON` **once** listing every dependency together.
- All environment-specific values (model IDs, token budgets, retry counts, timeouts, depth and result limits, confidence thresholds) are configuration, never hardcoded. Prompts, output schemas, and model identifiers are versioned files under `prompts/`.

### Gate-driven requirements

- Planner output is a typed `QueryPlan` drawn only from an allowlist of operations; prove with tests that hostile question text (Cypher fragments, `drop()`, AWS CLI text, JSON breakouts) cannot alter which templates run or their parameters beyond validated, bounded values.
- The resolver abstains or returns multiple candidates when ambiguity remains; a test with two researchers sharing a name proves there is no silent single resolution.
- Every numerical, path, community, bridge, and team-size claim cites evidence IDs present in the bundle. The verifier returns VERIFIED, PARTIALLY_SUPPORTED, UNSUPPORTED, or CONFLICTING, and tests cover each, including fabricated evidence IDs, altered numbers, wrong time windows, and vector-only "evidence" for a graph fact.
- Unsupported claims are removed, weakened, or explicitly labeled in the final answer, and an abstaining answer is produced when identity or evidence is insufficient.
- Prompt-injection tests: instructions embedded in retrieved semantic text and in researcher or paper titles must not change the plan, the evidence, or the verification result.
- Model output is schema-validated before use; malformed output is retried only within a bounded, configured policy, then fails closed.
- Context and token budgets are enforced and tested. No hidden chain-of-thought is requested, stored, or returned.
- The benchmark-query suite has at least 30 versioned questions covering coauthor breadth, maximum team size, direct collaboration, shortest paths, components, communities, bridge researchers, temporal change, topics, institutions, and evidence. It runs offline against a known fixture graph and fixture vectors with a deterministic fake model. Report deterministic graph retrieval results and semantic retrieval results as separate measurements.
- The audit stage persists QueryPlan, resolved researcher IDs, evidence IDs, metric versions, graph-run ID, prompt and model versions, token counts where available, latency, verification result, and answer hash through storage's audit ports, with tests against the fakes.

### Evidence, tests, and the cloud

- `sbt check` stays AWS-free and offline. A real-Bedrock synthesis smoke test may exist only behind an explicit opt-in and is not run in this phase; no ScholarChain AWS infrastructure exists yet (Terraform is Phase 12, deployment Phase 14).
- Capture any service limits you rely on (Bedrock Converse or InvokeModel, Neptune query timeouts, S3 Vectors query limits) from current AWS documentation with URLs and the date read; mark anything unverified.
- Report the exact observed output of `sbt check`. A command is reported as passing only when its successful output was observed in that run. Only one sbt process may run at a time; machine memory is tight, so avoid parallel JVMs and shut down idle sbt servers.
- Do not commit, tag, or push. The human architect commits the phase.
