# Phase 16 work order 03: experiment-engineer, the approved offline runs (one per approval record)

Issued by the orchestrator on 2026-11-27. The human chose to run sequentially (one approval record, one run, one results commit). This work order is reused for each run. Only the run ID and the approval record change.

```text
Use the experiment-engineer agent to execute one approved Phase 16 offline evaluation run.

Run: <run_id>, experiment <experiment_id>, approval record docs/agent-runs/phase-16/experiment-approval-<run_id>.md
(committed by the human at HEAD).

1. Confirm the tree is clean and HEAD's only change since the record's git_sha is the record.
2. Execute only experiments/tools/offline_run.py with that manifest, run ID and record. The --work-dir goes in the
   session scratchpad, outside the repository. Do not change any tool, manifest or production file.
3. Whatever the outcome, keep the raw directory. A FAILED run is reported, never deleted or re-run under the same ID.
4. Generate the derived tables from the raw directory with the matching committed derive script, to its default
   output (experiments/p16-evaluation/derived/<run_id>/).
5. Report: the exit code and status, run record path and sha256, raw and derived file lists, the key measured values
   (facts only, no interpretation), anything surprising, and exactly which paths the human must commit.

Constraints: no cloud traffic, no gated scripts, no edits outside the run's raw directory and its derived output.
Never write in experiments/p16-answer-rating/ratings/. Do not retry guard refusals in another form. If the run
refuses (a gate exit before the raw directory exists), report the refusal verbatim and stop.
Return the experiment-engineer report contract.
```
