# Phase 15 agent report 112: infra-engineer, services rebound to the p15-10k-07 runs (work order 88)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

## Orchestrator verification
- `git diff HEAD -- infra scripts | sha256sum` = 20d3aa33f2d746d9752f9f7b6f16552829b508f3bc8fbb8eb76a198ebd71ad7e. 1 file (course.tfvars), 14 lines added and 7 removed.
- The new values are `services_graph_run_id = "run-ae9b974a679e…59576"` and `services_er_run_id = "run-5ca9b969db36…36e59b6d"`, matching agent-report-109.

STATUS: COMPLETE
OWNER: infra-engineer

## Change
- course.tfvars:90-103: both run IDs plus a rewritten comment, citing the p15-10k-07 run manifest and its counts.

## Validation
- `terraform fmt -check -recursive`: exit 0.
- `terraform validate`: Success.
- test-smoke-test: 287/0.
- test-terraform-service-rollback-passrole: 38/0 (a mocked plan with course.tfvars, including the run-ID format checks).
- test-terraform-scaling: 16/0.
- test-terraform-dashboard: 7/0.

## Expected plan (from the code; no plan was run)
- The values flow only into locals.runtime_environment (locals.tf:293-294), then the service container environment (compute.tf:92-95, 156) and the runtime_environment output. The pipeline uses a fixed sentinel (locals.tf:316-320). There are no IAM, state machine, dashboard or script references.
- **Expected counts:** 6 to add, 6 to change, 6 to destroy.
  - The 6 service task definitions are replaced (skip_destroy keeps the old revisions).
  - The 6 ECS services are updated in place.
  - There is no stateful, IAM or high-cost change.
  - Any other count is drift and must be explained.

## Smoke test
- Unchanged and dataset-independent. Q1 asks for the top 5 by distinct coauthors in the latest window, 2015-2026, which the 10K config contains. It has no expected names or counts.

## Risks
- Whether Q1 answers without abstaining on the 10K data is not checkable offline. If it abstains, deploy.sh's verification fails and the service rollback starts.
- graph-api stays at desired 0. Scaling it up would be a separate reviewed change.
- infra/terraform/README.md:1711-1718 (the Phase 14 history section) still names the p14-sample-08 runs.
