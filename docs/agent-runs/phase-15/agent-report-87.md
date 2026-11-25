# Phase 15 agent report 87: infra-engineer, course Neptune bulk-load wait 3600 s and pipeline timeout 750 min (work order 54)

Archived by the orchestrator on 2026-11-25, condensed from the agent's final report.
- Orchestrator verification (read-only):
  - check54.log (scratchpad, sha256 e1c29ea9…) ends `RESULT PASS all 12 gates passed`, exit 0;
  - deployed config sha256 still 8c534ca9… (work order 53 intact);
  - the only value line changed in scripts/run-bounded-pipeline.sh is `max_wait=740` → `max_wait=770`;
  - combined tracked diff (work orders 53 and 54), `git diff --diff-filter=M HEAD -- infra scripts | sha256sum` = 6b40edeaa63fa7c3f8faa8879837b26097dfcead1ed6384239104466d09d42f9 (14 files).

STATUS: COMPLETE
OWNER: infra-engineer

## Change
- course.tfvars: `neptune_load_max_wait_seconds = 3600` (task bound 4500 s, state timeout 4800 s) and `pipeline_timeout_minutes = 750` (worst case 44,340 s = 739 min, 11-minute margin). The module defaults stay 1800 and 720.
- **variables.tf: the pipeline_timeout_minutes validation cap goes from 720 to 750.** The README calls raising it a reviewed cost decision, so it needs the human's sign-off.
- **scripts/run-bounded-pipeline.sh: default wait 740 → 770 minutes**, so the script outlasts the 750-minute backstop (otherwise exit 71 while the execution runs).
- Tests:
  - course_inputs.tftest.hcl: worst-case pin 44340/750, a Neptune wait/bound assert, and 3 new runs (default 1800 worst case; 738 refused by toggle_guards; 751 refused by validation);
  - test-script-docs.sh checks 750 and 770.
- READMEs updated.

## Validation
- test-terraform-course-inputs 26/0 (course_inputs 22 passed); test-script-docs 100/0.
- **`scripts/check.sh`: RESULT PASS, all 12 gates** (target/check/20261125T074415Z-a9f2eafb9518; G5 695 s, G9 953 s).

## Expected plan delta versus agent-report-86 (from code)
- Only the pipeline state machine changes further, in place:
  - NeptuneLoad bound 2700 → 4500 and `--max-wait-seconds` 1800 → 3600;
  - NeptuneLoad TimeoutSeconds 3000 → 4800;
  - execution TimeoutSeconds 43200 → 45000.
- Counts unchanged (about 10 add, 11-14 change, 10 destroy). No stateful, IAM or cost-resource change.

RISKS:
- A bulk load longer than 3600 s still exits 7; a retry is safe.
- Course headroom is again 11 minutes.
- An explicit `--max-wait-minutes` ≤ 750 would exit 71 early.
