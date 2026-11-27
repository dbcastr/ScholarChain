# Phase 16 decision 01: offline-only evaluation with the proposed defaults

Recorded by the orchestrator on 2026-11-27 from the human architect's words: "yes that's fine".

## What was asked
The orchestrator asked: "Scope: offline only, with the defaults? The defaults are: experiment-engineer writes its own offline scripts, the 5 ambiguous ER items are reported as excluded, and I record a short decision-18 correction note."

## Decision (PLAN.md section 11)
- **D9:** offline only. No redeploy and no AWS traffic in Phase 16. The redeploy scope (PLAN.md 12.2) is not performed. Its gaps (graph-only and vector-only retrieval, real-data edge and path validity, run-to-run variability) are reported as missing data and limitations.
- **D1:** experiment-engineer writes its own offline collector and manifests under `experiments/**`, with the approval-record checks that mirror `scripts/run-experiment.sh` (PLAN.md section 1). Each offline run still needs its own human approval record.
- **D2:** the 5 AMBIGUOUS ER gold items are reported as excluded. No extra labelling is done.
- **D4:** experiment A's raw `spark-run-report.json` does contain Spark task and shuffle totals (review-report-01, finding F1 confirmed). The orchestrator records the correction to decision-18 item 2 as a separate note. The derivation reports the totals.
- **D5:** no scan of local session transcripts. Hook blocks are reported from committed evidence only, as a lower bound.
- **D7:** the provenance spot-check runs offline against the local subset-v2 10K files (review-report-01, finding 2). It needs no human action.

## Still open
- **D6:** the human was asked whether to rate the 33 answers. The human asked for the instructions; no answer yet.
- **D3:** custody of the off-repo inputs (the full export and subset-v2 on the human's disk).
- **D8:** classification of the out-of-cadence commits.
