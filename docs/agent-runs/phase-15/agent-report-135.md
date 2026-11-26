# Phase 15 agent report 135: experiment-engineer, derive v13 follows the repaired query-set raw schema (work order 118 part B follow-up)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

## Orchestrator verification
- `git diff HEAD -- experiments | sha256sum` = 760d04be828705e9fcc351ec555165237d37a6c000e085c236b600f47d4bf562 (tracked files).
- derive.py fa741603…496c.
- test_derive.py: Ran 57 tests, OK.
- experiments/e0-fused-retrieval/ does not exist yet; the human's export is pending.

STATUS: COMPLETE for this repair. The questions, labels and manifest are BLOCKED-ON the human's export.
OWNER: experiment-engineer

## Change
- **Complete replies only** (`qs_complete`): HTTP 200, curl exit 0, bodyKind json, and not skipped.
  - The query exit is read from requests.csv curl_exit (column 8) by question_id; an unknown exit is incomplete.
  - Exits 28 and 63, the new skip reason and 404s are counted in `evidenceLinesNotJudged`, never scored as 0.
  - A null queryId is accepted.
- **New per-question columns:** queryCurlExit, queryComplete, explainCurlExit, explainComplete, explainSkipped.
- **`querySet.completeness`:** complete query and explain replies against questionsSent.
  - summary.md opens with **EXPLAIN INCOMPLETE** or **QUERY INCOMPLETE** (or **… REPLIES UNKNOWN** when a raw file is absent) and notes that the runner still records SUCCEEDED.
  - Missing retrieval values are null, never 0.
- **Tests:** test_query_set_incomplete_replies (new); extensions to the scoring and missing-explain tests. 57 OK.
- **d-query-scaling r1 re-derived** with the final derive.py. Raw sha256s are unchanged, and the re-derive is reproducible under `diff -r`.
- **README:** the v13 query-set row is updated.

## Open
- The planner finding from agent-report-133 (an ID after a person cue is read as an unparsed name; owner rag-engineer) is still to be routed or documented. Human decision pending.
