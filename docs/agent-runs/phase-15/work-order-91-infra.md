# Phase 15 work order 91: infra-engineer, two comment fixes before the commit (review-report-31)

Issued by the orchestrator on 2026-11-26. The human prefers fixing minor findings.

## Fixes (comments only, no behaviour change)
1. **infra/terraform/environments/course.tfvars:100-101:** say that the two values reach the service task definitions **and the runtime_environment output** (outputs.tf:20-22), which experiment D's precondition reads from the deployment's outputs.json.
2. **scripts/run-experiment.sh:32:** the header documents `git_sha: <E, 40 hex>`. Restate it as the current HEAD at approval time: the clean commit holding every earlier run's committed evidence, with the record committed alone as its child (common.sh:78-83, 189-196). This must agree with experiments/README.md:180-191.

## Constraints
- Comments only.
- Run `bash -n` and `shellcheck` on scripts/run-experiment.sh, and run `terraform fmt -check`.
- Run `scripts/check.sh` because scripts/ changes, and report the exact RESULT line.
- Do not run the gated script itself. No plan, no AWS, no commit.
- Report `git diff HEAD -- infra scripts | sha256sum`.
