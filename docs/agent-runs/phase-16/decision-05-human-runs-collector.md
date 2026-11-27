# Phase 16 decision 05: the human runs the offline collector command; agents derive

Recorded by the orchestrator on 2026-11-27.

## Context
- guard-dangerous refuses any agent shell command that names a `docs/agent-runs/**` path (agent-report-08). The offline collector takes the approval record's path as `--approval-record`, so no agent can start an approved run.
- The orchestrator offered three options:
  - the human runs the one collector command per run;
  - factory-engineer adds a ratified guard exception;
  - the collector is changed to locate the record by itself.
  The orchestrator recommended the first. It did not run the command itself, because that would route around the guard.
- The human had already decided not to pursue guard fixes in Phase 16 (decision-04).

## Decision
- The human ran the collector command for p16-repro-regen-r1 with the `!` prefix in the orchestrator session. That is the human's acceptance of the first option, which continues for every remaining run.
- Procedure per run:
  1. The human commits one approval record.
  2. The human runs `python3 -I experiments/tools/offline_run.py --manifest <manifest> --approval-record <record> --work-dir /home/daniel/scholarchain-scratch/p16-work`.
  3. experiment-engineer verifies the raw directory and generates the derived tables.
  4. The human commits the raw and derived results, together with the orchestrator's evidence files.
- Work order 03 stays in force for steps 3 and 5 of its text. Its step 2 (executing the collector) is now the human's.

## Run 1 evidence
- p16-repro-regen-r1: the human's collector output was "SUCCEEDED raw results in .../experiments/p16-repro-regen/raw/p16-repro-regen-r1".
- The derivation (agent-report-09) found 7 of 7 Phase 15 derived directories IDENTICAL, 112 of 112 files equal. The derived-manifest.json files were compared as JSON with generator.path normalised.
