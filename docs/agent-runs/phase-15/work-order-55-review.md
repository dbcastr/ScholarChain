# Phase 15 work order 55: code-reviewer, review the 10K-rerun fix (work orders 53 and 54)

Issued by the orchestrator on 2026-11-25 under decision-14.

Scope: the tracked working-tree diff on HEAD a9f2eaf over infra/** and scripts/**, 14 files. `git diff --diff-filter=M HEAD -- infra scripts | sha256sum` = 6b40edeaa63fa7c3f8faa8879837b26097dfcead1ed6384239104466d09d42f9. Confirm the sha first.

Background:
- p15-10k-05 failed at NeptuneLoad with LOAD_EXPORT_OVER_LIMIT 1,200,213 > 1,000,000 (agent-report-85).
- Work order 53 raised storageRuntime.load.maxRecords to 1,500,000 (agent-report-86).
- Work order 54 raised the course Neptune bulk-load wait to 3600 s and the course pipeline timeout to 750 minutes. That needed the validation cap raised 720 → 750 and the run-bounded-pipeline.sh default wait raised 740 → 770 (agent-report-87).

## Check
1. **Correctness of the bounds chain:**
   - neptune-load task bound and state timeout;
   - the worst-case sum against pipeline_timeout_minutes (locals.tf toggle guard);
   - the script wait above the execution timeout;
   - the poll-interval guard.
2. The config change is exactly one value line; the 10k input is byte-identical to the deployed file; the 50k input follows rule C1.
3. Does the shared maxRecords raise put the metrics, name-index or assignment loads, or the Neptune planner heap (storage-loader 8192 MiB, about 6 GiB heap), at risk at 1.2M rows? Cite storage code (NeptuneLoadPlanner, LoaderCommands).
4. The gated script edit (run-bounded-pipeline.sh) changes only the default wait and comments.
5. Do the tests fail without the change (the new tftest runs, test-script-docs)?
6. Stale figures: any remaining 720, 740, 1800 or 1,000,000 references that are now wrong for course.
7. Expected plan from code: in-place state machine, config object replaced, task definitions for the new image; no stateful, IAM or cost change.

Return APPROVE or REQUEST_CHANGES with verified findings (file:line). Read-only; do not run sbt or plan.sh.
