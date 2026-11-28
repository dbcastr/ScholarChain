# Phase 16 repair 07: end-of-phase tooling fix (derive scripts only)

Recorded by the orchestrator on 2026-11-28 under decision-07.

## Owner and scope
- Owner: experiment-engineer.
- Files it may change: experiments/tools/** and experiments/p16-evaluation/PLAN.md (a footnote only), plus the re-derived directories under experiments/p16-evaluation/derived/.
- It does not touch raw directories or manifests, and it starts no collector run.

## Items
1. **owner_test_tables.py** (agent-report-13, anomalies 1-2):
   - fix the section-header parsing, so that the SEMANTIC RETRIEVAL lines in benchmark_lines.csv carry their own section;
   - print the Spark measure table and the phase-06 k-core caveat in summary.md only for the Spark suites.
   - Re-derive p16-rag-benchmark-r1 and p16-spark-known-graphs-r1. Apart from version and hash fields, the Spark output must not change.
2. **answer_audit.py** (agent-report-14, anomaly 4):
   - claim_support.csv puts the bootstrap interval of "mean claim support per answer" in the wilson_low and wilson_high columns. Move it to correctly labelled columns, and make summary.md agree.
   - Re-derive p16-answer-audit-r1.
3. **perf_tables.py** (review-report-06):
   - finding 1: fail closed when the D-scaling "after" segment is empty, with a test;
   - add a summary.md limitation line, written from the data, that the EMR Running-increase delay is left-censored when the trigger is the first sample of the export window.
   - Re-derive p16-perf-tables-r1.
4. **factory_metrics.py and test_factory_metrics.py** (review-report-07, findings 1-3):
   - reword the CADENCE_RULE text, so it no longer claims that all approval commits are outside the cadence;
   - fix the stale docstring header and the test docstring overclaim.
   - Re-derive p16-factory-evidence-r1.
5. **PLAN.md:758:** add a footnote recording that the first-pass reliability label covers phases 14-16 (repair-06). The pre-registered text stays as it is.

A read-only code-reviewer check follows, and then the human commits.

## Rerun evidence: agent report 21 (experiment-engineer), condensed by the orchestrator. Values are copied exactly.

STATUS: COMPLETE. OWNER: experiment-engineer.

- **Tools (old -> new):**
  - owner_test_tables.py: test-inventory-v1 -> v2; 37b6bdcf…81a7 -> 807dc2648aef749eeba4bd7e81cb68fb3cb8c367eaaf09d4f36b13c3061ae458
  - answer_audit.py: answer-audit-v3 -> v4, with RULES_VERSION staying answer-audit-v3; 7cfacaee…16ce -> f8db2235eadc5e66ecd326dce1fd4687a436910f5defebe9a3bd3eede8f53da3
  - perf_tables.py: perf-tables-v2 -> v3; ac4d9096…4be8 -> 7313189466f4c62274e67aceae505b6daf1fd59f5cfa2985100172b30214b8b0
  - factory_metrics.py: factory-metrics-v4 -> v5; beedb4d3…6639 -> 7e033c14f7be4d35ce0d85bf62604805ba7d1411ba5edc5124c7509fc036660a
  - test_owner_test_tables.py -> d3d301f8…4c45; test_answer_audit.py -> bc6570a1…dbef; test_perf_tables.py -> c442523b…3e58; test_factory_metrics.py -> beb54ece…85d1
- **Tests:** all 11 Phase 16 self-tests are OK, 171 tests in total. Each set of new tests fails against the previous tool version, except the stated regression guards.
- **Re-derive changes:**
  - p16-spark-known-graphs-r1: only the version and hash fields in summary.md and derived-manifest.json changed.
  - p16-rag-benchmark-r1:
    - benchmark_lines.csv: the 4 SEMANTIC RETRIEVAL rows are relabelled;
    - summary.md: the Spark measure table and the k-core caveat are removed;
    - measure_coverage.csv and test_inventory.csv are byte-identical.
  - p16-answer-audit-r1:
    - claim_support.csv gains bootstrap_low and bootstrap_high, and the mean-row interval 0.685714-1 moved into them, with no value changed;
    - summary.md is updated;
    - the other 8 CSVs are byte-identical, and p16-answer-audit-r1-retrieval is untouched.
  - p16-perf-tables-r1: all 7 CSVs are byte-identical. summary.md adds the left-censoring line (trigger ContainerPending 85 at 04:34:00Z is the first sample; export window start 04:24:20Z).
  - p16-factory-evidence-r1:
    - 12 CSVs are byte-identical, including disclosure_candidates (still unclassified) and commits_outside_cadence (41 rows);
    - hook_block_candidates.csv changed only in the version token;
    - summary.md has the new cadence wording.
- **PLAN.md:** a "Repair 07 changes" subsection was added at the end of section 15. Line 758 is not rewritten.
- **Determinism:** rag, spark, perf and factory were re-derived twice and came out identical.
- **Guard refusals** (quoted exactly in the agent report; none retried):
  1. "Raw experiment results are immutable…". A grep pattern containing "cp" in a command that named a raw path triggered it.
  2. A heredoc over-block on bracket text ("names a gated operational script without executing it ('], [None] * 4')"). The same edit was then made with the Edit tool. The orchestrator accepts this: docs/agents.md section 7 lists heredoc over-blocks as known and names the file tools as the route for them. The guard checks shell command text, and the edit stays within the agent's own territory, so the file tool does not get around a protection.
  3. A glued `$h:` expansion in a git command, which the agent replaced with literal git commands as the guard advises.
- **sbt check:** not run. No Scala changed, and verify-tests-ran.sh does not gate experiments/.
- **Cost:** USD 0.
