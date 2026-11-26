# Phase 15 agent report 111: experiment-engineer, review-report-30's four minor findings fixed (work order 89)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

## Orchestrator verification
- `git diff HEAD -- experiments | sha256sum` = 075d6116b56b0d1bfb0d0e6650a362adc5d7b3f1818950e8500870bd01213083. It was fd50d0ed… at review-30.
- The five manifests are byte-identical to the reviewed ones:
  - A e868084c…
  - C 82fc90b3…
  - F 575ded2a…
  - d-query-load e3132b9c…
  - d-query-scaling 83e4ec0c…
- derive.py and test_derive.py are unchanged since review-30. test_derive.py: OK.

STATUS: COMPLETE
OWNER: experiment-engineer

## Changes (experiments/README.md only)
1. **Budget:** the "no runnable experiment needs cycle 2" bullet is marked superseded. D needs the rebind (work order 88, then plan and deploy); A, C and F do not.
2. **Approval fields:**
   - `git_sha` is the current HEAD at approval time, with the record committed alone as its child (common.sh:78-83, 189-196);
   - a record pinned to an older commit is refused with exit 21;
   - experiment_id, manifest_path and run_id are added to the common list (run-experiment.sh:219 required_keys).
3. **Citation:** the ER binding now cites CollaborationWorkflow.scala:1120 and StorageComponents.scala:115.
4. **Layout:** the manifest rule now states the enforced schema (lib/experiment.sh:113-116).

## Risks
- The header comment at scripts/run-experiment.sh:32 still says `git_sha: <E, 40 hex>`. It is optional to clarify, and is infra-engineer's file.
- Unchanged: G1 is UNVERIFIED, C's deadline is 2026-12-09, and G3 is stale under Voyage.
- The orchestrator did not send this README-only delta back to code-reviewer.
