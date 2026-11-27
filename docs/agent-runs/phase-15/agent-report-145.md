# Phase 15 agent report 145: infra-engineer, cleanup X2 gate false positive (work order 128, prompt-only)

Archived by the orchestrator on 2026-11-27, condensed from the agent's final report.

## Trigger
The human's first `scripts/cleanup.sh --env course --execute --confirm course/577638354140` (clean tree at c32f8f4) failed with exit 80 at the X2 gate. Nothing was applied: X1 found no running executions, clusters or pipeline tasks, and the X2 plan was refused before apply. Evidence: reports/deployments/cleanup/20261127T004812Z/ (cleanup-mode-plan.log, cleanup-mode-refused.txt, init.log, inventory-before.txt; cleanup-mode.tfplan is git-ignored by `*.tfplan`).
- **Plan totals:** 9 to add, 55 to change, 9 to destroy.
- **The 9 refused addresses:** every aws_ecs_task_definition (3 pipeline, 6 service). Each is replaced only because of container_definitions normalization drift, that is, AWS-returned defaults absent from config:
  - `capabilities.add = []`, `systemControls = []` and `volumesFrom = []`;
  - `portMappings = []` in the pipeline families;
  - `hostPort` 8081-8085.
- No image, command, environment, CPU or memory change. The orchestrator and the agent each tallied this independently.
- The old refusal message ("the variable files differ") was wrong here: environments/course.tfvars is always passed.
- **Orchestrator check:** the budget address does not appear in any file in the evidence directory (checked by comparison, not printed).

## Orchestrator verification
sha256 of the changed files matches the report:
- cleanup.sh: cb9aa4b7…
- lib/x2-gate.sh: 25da1575…
- tests/test-x2-gate-lib.sh: 49d43783…
- README.md: cd8caac1…

STATUS: COMPLETE
OWNER: infra-engineer

## Change
- **New scripts/lib/x2-gate.sh:**
  - `sc_x2_classify` reads `terraform show -json` on stdin. For each change with a delete action it prints `tolerate` or `refuse`.
  - **Tolerate only when** the entry is managed, of type aws_ecs_task_definition, not deposed, and its actions are exactly delete/create (either order). Everything else is refused.
  - Invalid JSON, or a resource_changes that is not an array, fails the gate (exit 30).
- **cleanup.sh:**
  - The X2 gate classifies in one pipe, so the plan JSON is never held in a variable or on disk.
  - Tolerated entries are redacted, written to cleanup-mode-tolerated.txt (scrubbed by the EXIT trap) and printed as `tolerated replacement:`.
  - The refusal path, redaction and exit codes 80 and 30 are unchanged.
  - The header comment explains the tolerance.
- **scripts/README.md:** the library and its test are listed.
- **Why the script and not Terraform:** a Terraform fix would need its own reviewed apply before cleanup could run, and it would break again when the provider or ECS defaults change.

## Tests
- **test-x2-gate-lib.sh: 72 passed, 0 failed.**
  - **Cases:** the observed plan; create/delete; delete-only; deposed; non-managed; Neptune, S3, DynamoDB, S3 Vectors and KMS (replace and delete); mixes; invalid input; plus wiring checks on cleanup.sh.
  - **Mutation checks:** removing the type check gives 22 FAIL, removing the exact-actions check 3 FAIL, removing the deposed check 1 FAIL.
- **Existing tests:** test-ingress-cidrs 151/0, test-script-docs 100/0, test-vpc-endpoints-lib 38/0, test-api-hostname-lib 53/0, test-stateful-gate-lib 44/0.
- bash -n and shellcheck (G8 form): clean.
- **Not run:** full scripts/check.sh, run-script-tests.sh, sbt check, terraform fmt/validate, and any plan.

## Effects reported for the rerun
1. **Revisions.** compute.tf sets skip_destroy = true, so each replacement registers revision 27 and leaves revision 26 registered.
2. **Services.** The 6 ECS services roll to revision 27. wait_for_steady_state = false, so X3 starts while the rollouts are still running. Images and config are identical. X3 destroys the services first, as before.
3. **State machine.** It is updated in place. No schedule exists that could start a run.
4. **IAM policies.** 23 IAM policies render as known after apply (deferred data sources). Inference: they are rendered from the same config.
5. **Leftover task definitions.** Because of skip_destroy, X3 leaves every task-definition revision registered. They hold no data and cost nothing, but the T5 label "destroyed (X3)" is inaccurate.

## Follow-ups (not done)
- infra/terraform/README.md (around line 2648) still says X2 refuses any delete or replace.
- The T5 label for task definitions.
- Optional Terraform `skip_destroy = !var.cleanup_mode`; whether that forces a replacement is unverified.
