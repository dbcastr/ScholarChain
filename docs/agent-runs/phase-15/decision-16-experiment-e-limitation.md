# Phase 15 decision 16: experiment E (retrieval modes) is not implemented and is reported as a limitation

Recorded by the orchestrator on 2026-11-26 from the human architect's words: "Ok we will note this as a limitation to explain later."

## Context
- Experiment E (graph-only vs S3-Vectors-only vs fused retrieval) is blocked by G9, which is open (experiments/README.md:1092). The query API's QueryRequest (Wire.scala: question, mode SYNC or ASYNC, constraints) has no retrieval-mode selector, and scripts/run-experiment.sh refuses kind retrieval-modes (exit 25).
- **The system always runs fused retrieval.** Every query builds one evidence bundle (Evidence.scala:241) with two separate lists:
  - `graphEvidence`: deterministic facts from the metric and ranking store (by the bound graph run), the name index (by the bound ER run), and Neptune edges, paths and communities. Only these support counts, paths, components, communities, bridges and k-core values.
  - `semanticContext`: S3 Vectors items, descriptive only. The question is embedded with Voyage; the document groups queried depend on the plan (semantic-query-plan-v2, Evidence.scala:24-47).
- Unblocking E would need:
  - a reviewed retrieval-mode switch in the RAG workflow (rag-engineer);
  - an API field or an offline evaluation entry point (service-engineer or rag-engineer);
  - runner support (infra-engineer).

## Decision
- E is not built in this project. It is reported as a limitation, not hidden. The final report and docs/evaluation.md state that only the fused mode exists, and why.
- E's manifest stays as committed (a not-runnable draft), and no approval record is written for it.

## Consequences
- **Phase 16 retrieval evaluation:** the spec asks for graph-only, vector-only and fused results. Only the fused mode can be measured, so the missing comparison is part of the same limitation.
- The rest of the experiment plan is unchanged: A, C, D (load and scaling), F and b0 on the 10K input; B depends on the 50K decision.
- documentation-engineer carries this into the limitations sections in Phase 17.
