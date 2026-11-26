# Phase 15 agent report 113: infra-engineer, review-report-31's two comment fixes (work order 91)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

## Orchestrator verification
- `git diff HEAD -- infra scripts | sha256sum` = 6f5c84c29300b941c1ff5c49d91582a246ddf213d51bee0fd5dd89170e1e7af4. This covers course.tfvars and scripts/run-experiment.sh.
- target/check/20261126T070634Z-b90f75472f75/check.log: `==> [check] RESULT PASS all 12 gates passed`.

STATUS: COMPLETE
OWNER: infra-engineer

## History
- The first run (stopped by accident by the human during check.sh) made both edits.
- A second run checked them, changed nothing, and ran every check to completion.

## Fixes (comments only)
1. **course.tfvars:** the comment above services_graph_run_id says the values reach the service task definitions and the runtime_environment output (outputs.tf:20-22), and that the pipeline gets the sentinel (locals.tf:316-320). The run-ID values are unchanged from the work order 88 version reviewed in review-31.
2. **scripts/run-experiment.sh:28, 32-36:** git_sha is the current HEAD at approval time (E for the first run), with the record committed alone as its child (common.sh:78-83, 189-196). This agrees with experiments/README.md:180-191.

## Checks
- `bash -n` and `shellcheck -x` on run-experiment.sh: clean.
- `terraform fmt -check -recursive`: exit 0.
- scripts/check.sh: all 12 gates passed, including G5 sbt check (741 s), G9 30 script test files, G11 validate and G12 test_derive.py.

## Next
- The human commits.
- At plan review, expect 9 add, 7 change, 9 destroy (review-31 finding 1).
