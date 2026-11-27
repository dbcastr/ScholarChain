# Phase 16 work order 02: experiment-engineer, offline collector, manifests and evaluation scripts

Issued by the orchestrator on 2026-11-27. Basis:
- PLAN.md (sha256 ac9bafde…, review-report-02 APPROVE);
- decision-01 (offline only, with the defaults);
- decision-02 (the decision-18 correction).

```text
Use the experiment-engineer agent to build the Phase 16 offline evaluation tooling from the approved plan.

Read first: experiments/p16-evaluation/PLAN.md; docs/agent-runs/phase-16/review-report-02.md (two minor findings);
docs/agent-runs/phase-16/decision-01-offline-scope.md; docs/agent-runs/phase-16/decision-02-decision-18-correction.md.

Scope (PLAN.md section 12.1, offline only, USD 0):
1. Fold review-report-02's two minor findings into PLAN.md before writing the matching scripts:
   (1) make D-scaling's before/after split the primary interval;
   (2) pre-register the ER cluster rule and the treatment of the census stratum.
   Add a "Repair 02 changes" line for each.
2. The offline collector and manifest schema of PLAN.md section 1, with approval-record checks that mirror
   scripts/run-experiment.sh:294-316 (minus account_id and outputs_sha256), and its self-test.
3. A committed manifest plus a standard-library Python script with a self-test for each offline item in 12.1:
   - p16-repro-regen
   - p16-er-gold
   - p16-graph-integrity
   - p16-spark-known-graphs
   - p16-rag-benchmark
   - p16-answer-audit, with retrieval tables
   - the performance derivations (derive v14 or perf_tables.py; report experiment A's Spark totals per decision-02)
   - p16-factory-evidence
   - p16-clean-build
   - make_rating_sheet.py and ratings_derive.py (the human's ratings decision is still open; build the tools anyway)
   - deploy_records.py
4. Self-tests for every script, on synthetic data in a temporary directory.

Constraints:
- Do NOT run any manifest against real inputs. Each run needs the human's approval record first.
- Produce no raw results. experiments/*/raw/** stays immutable.
- No cloud traffic. No gated scripts. No production change. Write only under experiments/**.
- Do not write in experiments/p16-answer-rating/ratings/ (human only).
- The bounded-pipeline replay is deploy-engineer's. Name it as a follow-up; do not script around it.
- If the guard refuses a harmless command, do not retry it in another form. Record it, as you did before.
- Run every self-test and `sbt check`, and report the exact output.

Return the experiment-engineer report contract. List each manifest with its sha256, so the human can write
approval records.
```
