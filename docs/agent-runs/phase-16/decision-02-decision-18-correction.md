# Phase 16 decision 02: correction note to Phase 15 decision-18 item 2

Recorded by the orchestrator on 2026-11-27, under Phase 16 decision-01 (D4), which the human accepted ("yes that's fine").

This note does not edit Phase 15's decision-18. The evidence is append-only, so the correction is recorded here.

## Correction
- Phase 15 decision-18 item 2, and derive.py v12/v13 (derive.py:1222 and :1431), state that Spark task and shuffle metrics were not collected for experiment A.
- That is incorrect. Experiment A's raw `experiments/a-pipeline-baseline/raw/a-p15-10k-07-r1/spark-run-report.json` (sha256 770c0cf178d700ec67db66d6e2406d49bdabcbbd58eb3f9f3c0d157c6f37a6ae), field `.spark.totals`, holds:
  - tasks 16,780;
  - stages 1,702;
  - jobs 731;
  - shuffle read 1,854,361,823 bytes;
  - shuffle write 1,725,921,831 bytes.
- Verified independently by code-reviewer (review-report-01, VALIDATION RESULTS, F1).

## Consequence
- The Phase 16 derivation reports these totals from the existing raw file. No raw file changes.
- documentation-engineer uses this note, not decision-18 item 2, for the Spark metrics in Phase 17.
