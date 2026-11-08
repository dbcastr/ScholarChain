# Phase 11 repair 09: F1 runtime chain, step 1 — `researcher-metrics-v2` completeness fields (domain-engineer)

## Rerun evidence from the previous step

- `agent-report-07.md` (spark-engineer, F1): `STATUS: BLOCKED-ON domain-engineer, then storage-engineer, then rag-engineer, then spark-engineer`.
- What spark-engineer finished:
  - Spark reads `oversize-teams`. A manifest without it is refused.
  - It writes `edge-measure-exclusions` (`edge-measure-exclusion-v1`; scope MEMBER or COMPONENT) and reports the exclusions in the run report and the profiles (`graph-summary-v2`).
  - No metric value changed.
- 15 new Spark tests (sparkAnalytics 134). 4 of 5 known-graph tests fail when given the old, empty oversize input.
- Local bounded runs (limits 100 and 10): every process exited 0, and the occurrences reconcile.
- **`sbt check`: exit 0**, with markTestRun touched.
- Carried item resolved: `graph-metrics-v1` is the correct deployment metric label. `collaboration-metrics-v1` is rag's workflow stage name.

## Human decision (recorded by the orchestrator from the human architect's answer in this session)

- F1 runtime handling: **"Full v2 chain now"**.
- In Phase 11, run domain → storage → rag → spark. Flag both degree measures and structural measures.
- Incomplete values become lower-bound or labelled claims, never VERIFIED.

## Chain (sequential; each step in a fresh context)

1. **domain-engineer (this step):** `ResearcherMetrics` gets the six fields specified in agent-report-07.md BLOCKED-ON EVIDENCE item 1, under schema `researcher-metrics-v2`. Validators, wire fixtures and contract tests are updated.
2. storage-engineer: strict row decoding for v2, plus persisting and returning the fields in MetricsLoader (item 2).
3. rag-engineer: no VERIFIED exact claim from incomplete measures, and glossary v2 (item 3). The rag `er-v1` test-fixture label carried from repair-05 joins this step.
4. spark-engineer: fill the fields and emit v2 (item 4).
5. Then test-engineer reruns: the bridge and k-core suites, the F2 cross-module LowConfidence test, and an F1 cross-module test that a MEMBER researcher's coauthor count is never served as VERIFIED. Then dataset-engineer F7, then the code-reviewer re-review.
