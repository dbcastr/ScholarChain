# Phase 15 work order 88: infra-engineer, rebind the services to run p15-10k-07

Issued by the orchestrator on 2026-11-26 after agent-report-110 (readiness finding). The human explicitly allowed this agent to run while code-reviewer reviews work order 86, an exception to one subagent at a time. The two scopes do not overlap: infra/ against experiments/.

## Goal
An uncommitted diff that binds the runtime services to the p15-10k-07 runs. This is experiment D's precondition.

## Change
In infra/terraform/environments/course.tfvars:89-96:
- `services_graph_run_id = "run-ae9b974a679e96a4e4afe09036355e6c83d30df9c1bc19969ce1e15769559576"` (p15-10k-07 graph run; RunLedger manifest CREATED, contentHash sha256:e63c89bb…);
- `services_er_run_id = "run-5ca9b969db36930b85310ead4aa0a545ed789e46e3357370bda83b2e36e59b6d"` (p15-10k-07 ER run);
- rewrite the comment above them to cite reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-manifest.json and the facts in agent-report-109: 195,491 nodes / 491,875 relationships in Neptune g2; 58,077 metric + 2,400 ranking items; 84,061 name-index items; 10,250 Voyage -v2 vectors.

## Check and report (read-only)
- Every place these two variables flow: task-definition environment, IAM conditions if any, smoke-test expectations, state machine, dashboards. Confirm the expected plan is only in-place service updates plus task-definition replacements, with no stateful change. State that expectation in the report.
- **Smoke test:** does scripts/smoke-test.sh assume p14-sample-08 data (for example the expected top-5 ranking, researcher names, or vector counts)? If it would fail against the 10K data, fix it within scripts/ and say exactly what changed and why.
- Any validation in variables.tf or locals.tf on the run-ID format or binding that must still pass.

## Constraints
- Author and validate only: `terraform fmt -check`, `terraform validate`, the scripts/tests that cover the services binding and the smoke test, and `scripts/check.sh` if scripts/ change.
- No plan.sh, no apply, no deploy, no commit. Do not touch experiments/** (under review) or the paused work order 85 scope (pipeline_input, EMR sizing).
- Never print the client CIDR, the budget address, the smoke API key or any secret. No `terraform show -json` listings.
- aws-mcp read-only only if needed.
- Return the infra-engineer report contract with `git diff HEAD -- infra scripts | sha256sum`.
