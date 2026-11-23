# Phase 15 work order 12: rag-engineer, make embedded work summaries retrievable at runtime

Issued by the orchestrator on 2026-11-22. Evidence: agent-report-19.md, finding under GROUNDEDNESS AND RETRIEVAL RESULTS (docs/agent-runs/phase-15/).

## Problem

- SemanticContextAgent queries with `documentTypes = ["paper-abstract"]` (modules/rag/src/main/scala/scholarchain/rag/workflow/Evidence.scala:68).
- The embed-enqueue path writes `work-summary` units, so they are never retrieved at runtime.
- embedding-selection-v1 gives work-summary 12% of the target, which is about 1,100 of 9,250 vectors. The human's goal is up to 10,000 *real* vectors (decision-08), so vectors that can never reach an answer do not serve it.

## Goal

Make `work-summary` units retrievable where the workflow uses work-level semantic context (SEMANTIC_EXPLANATION and any other class that queries that index). Keep `paper-abstract` if it is still produced anywhere.

## Requirements

1. Retrieved text stays data, never instructions. The prompt-injection defences and evidence-ID citation rules stay intact.
2. Exact counts, paths and similar values still come from graph and metric stores only.
3. Version any changed query plan or retrieval parameter. Record it where the workflow records versions.
4. If a different fix is better, for example a v2 selection policy with a smaller work-summary share, explain why and implement only one, with tests.
5. Feature tests in modules/rag/src/test/** that would fail if the behaviour broke:
   - a work-summary unit in the fake vector store is retrieved for the relevant question class;
   - other classes are unaffected;
   - the injection tests still pass.
6. Report the claim support rate and abstention results from the offline benchmark, before and after.

## Gate

- `sbt check` passes from the repository root, with its exact output in your report.
- Other agents are editing modules/hadoop, modules/storage and modules/entity-resolution at the same time. If the check fails only on files outside modules/rag, wait a few minutes and rerun it. Report the exact output and do not touch their files.
- No commits.

End with the common report contract (docs/agents.md section 10).
