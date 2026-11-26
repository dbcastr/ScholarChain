# Phase 15 decision 19: experiment E stays a limitation; fused retrieval is evaluated

Recorded by the orchestrator on 2026-11-26 from the human architect's words: "Lets make note of the limitation but lets also just have some reuslts of fused retrieval".

## Decision
1. **Experiment E** (graph-only vs vector-only vs fused) stays unbuilt and reported as a limitation, as decision-16 records. No retrieval-mode switch is added.
2. **Fused retrieval** (the only mode the system has) is evaluated on a labelled question set against the deployed services (deploy 13, p15-10k-07). This covers the spec's Phase 16 retrieval group (Recall@K, Precision@K where labels support it, MRR, nDCG with graded labels) for the fused mode only, and supplies answer-quality inputs where they come at no extra cost.
3. The design is proposed by experiment-engineer, the owner of evaluations (work order 116), before anything is built or run: the questions, the labels and how they are derived, what the API exposes, any runner change (infra-engineer), cost and time. The human approves the design, then the manifest and cost bound, as for every experiment.

## Consequences
- The write-up states that only fused results exist and why (decision-16). The graph-only and vector-only rows are reported as not measured.
