# Phase 15 work order 56: rag-engineer, read-only question: does the 10K rerun reuse or duplicate the -v2 vectors?

Issued by the orchestrator on 2026-11-25 under decision-14. **Read-only: no file writes, no sbt.** Only one agent runs at a time.

Background (agent-report-85):
- p15-10k-05 (code version 1948e70) wrote 10,250 Voyage vectors into the five -v2 indexes under rag run run-6f687d1d… (graph run run-6b5e4145…).
- The next run is at a new commit, so it gets new Hadoop, ER, Spark and rag run IDs. The input is the same, and the selection policy and target (embedding-selection-v1, 10,250) are the same.

## Questions (answer each from code, with file:line)
1. Vector keys: what is a vector's key in the -v2 indexes (unit ID, rag run, graph run, content hash)? Will the rerun's units have the **same keys** as p15-10k-05's, or new ones?
2. embed-enqueue's `already` / `unchanged` / `refreshed` counters: under what conditions does the rerun skip units already in the index? Would it re-embed all 10,250 (Voyage tokens, about 32 minutes) or skip them?
3. If the keys differ, the indexes would hold about 20,500 vectors. What do query-api and query-worker retrieve:
   - only vectors of the bound graph or rag run (which filter, which file:line), or
   - the nearest vectors across both runs?
   Is there any correctness risk for answers or evidence IDs?
4. Does anything in the rerun refuse or fail because p15-10k-05's vectors or its rag run manifest already exist (CONFLICT-style exits)?
5. Does any cap count vectors per index regardless of run (MaxVectorsCap 12,000, max_units 10,500)? Would 20,500 vectors trip one?
6. Recommendation: is the rerun safe as is? If not, name the smallest change and its owner.

## Limits
- Read-only. Never print credentials. No aws-mcp. Return the common report contract with STATUS and the answers.
