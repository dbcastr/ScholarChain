# Phase 15 decision 20: scope of the fused-retrieval evaluation

Recorded by the orchestrator on 2026-11-26 from the human architect's answers to the design in agent-report-130:
- "Can we do 30 questions, why does this take so long?"
- Response bodies: "Yes, keep response bodies"
- Ground truth: "Yes, I'll run the export"

## Decision
1. **30 questions, automatic labels only.** The design's minimum version is extended from 20 to 30 questions. Classes are chosen by experiment-engineer from agent-report-130 section 2: rankings, bridge/coreness/team size, direct coauthors, shortest paths, community/component, temporal comparison, semantic explanation, and 2 abstention controls.
   - Labels are deterministic rules from the ground-truth exports only.
   - No S3 Vectors catalog export and no human labelling. Semantic Recall is reported as not measured.
   - Topic and institution questions are included only if their labels can be derived from the exported files.
2. **Response bodies are kept in raw results** (responses, explain, evidence), unlike D. The runner's leak scan still runs.
3. **The human exports the ground truth** (p15-10k-07 Spark load exports researcher-metrics and coauthor-edges, plus semantic-summaries if needed for names) with their broader role. This is a decision-17 deviation, recorded in the inputs' provenance file. No agent principal can read these objects.
4. **Execution:** a new runner kind `query-set` (infra-engineer, work order 117) and the questions, label builder, manifest and derive v13 (experiment-engineer, work order 118) run in parallel on disjoint files.
   - derive v13 also carries the deferred review-report-35 minor findings 1-5 and a per-experiment synthesis-call bound (d-query-load 8, d-query-scaling 10), then a re-derive of d-query-scaling r1.
   - The work order also fixes the README items deferred from review-report-37: the options-table banner and the stale A and F rows.
6. **Question coverage (human, 2026-11-26).** The human pointed to the spec's minimum (docs/assignment/scholarchain-spec.md:465): "At least 30 benchmark questions covering coauthor breadth, maximum team size, direct collaboration, shortest paths, components, communities, bridge researchers, temporal change, topics, institutions, and evidence."
   - The 30 questions must cover all 11 categories, including topics, institutions and evidence. Labels come from the exports, with semantic-summaries added if topic and institution IDs need it.
   - The category names follow the existing offline suite `benchmark-queries-v1` (modules/rag/src/test/resources/scholarchain/rag/benchmark/benchmark-queries-v1.json: 41 fixture questions, rag-engineer). The live set is a separate, versioned 10K set under experiments/.
   - Spec :2136-2137 applies: benchmark questions and relevance labels are versioned, and evaluation data gets independent review (code-reviewer) before the run.
5. Cost bound per the runner formula, 30 × USD 0.10 = USD 3.00; expected about USD 0.5.
