# Phase 14 preflight (orchestrator, 2026-11-12)

Checked the `/deploy` gates (`.claude/commands/deploy.md`) and the deployment approval flow (`infra/terraform/README.md`, "Human approval flow for a deployment") at HEAD `b8e614c` (human-gate: phase 13). Nothing was planned, applied, or deployed.

## Gate status

| # | Gate | Status | Evidence |
|---|---|---|---|
| 1 | Committed approval record (`docs/agent-runs/phase-14/plan-approval.md`) naming commit, plan checksum, account, Region, environment, cost bound | **Missing** | No such file. It can only be written after a deployable plan exists (gate 2). |
| 2 | Deployable plan from `scripts/plan.sh --env course` (S3 backend, clean tree) | **Missing**, blocked by gate 2a | The only plans so far are Phase 13 review plans (local backend, dirty tree, placeholders), which deploy.sh refuses by design. |
| 2a | Terraform state backend | **Missing** | `infra/terraform/backends/course.s3.hcl` does not exist (only the `.example`). The Phase 13 cleanup inventory (`reports/deployments/cleanup/20261112T203910Z/`) shows no ScholarChain resource in the account, so the state bucket from `infra/terraform/bootstrap/state-backend` has not been created. |
| 3 | `sbt check` passed for the commit being deployed | Met for the Phase 13 code (phase-13 gate-summary). It must be re-observed at the commit that is planned if that commit differs. | |
| 4 | Clean working tree | Met at session start (`git status` clean at `b8e614c`) | |
| 5 | Approved course environment | `course` (the only environment configured) | Human confirms in the approval record |

## Carried from Phase 13 (open)

- Credentials: the session's default AWS credentials returned `InvalidClientTokenId`. Deploy-engineer needs a valid `AWS_PROFILE` for the deployment principal.
- Smoke test: create the smoke-test API key, add its digest to the API-key secret, and export `SCHOLARCHAIN_SMOKE_API_KEY` and `SCHOLARCHAIN_API_BASE_URL` (deploy.sh requires both when services and ingress are on).
- `TF_VAR_budget_notification_email` must be set for plan.sh and deploy.sh.

## Required order (human steps marked H)

1. H: bootstrap the state bucket once (`terraform -chdir=infra/terraform/bootstrap/state-backend init / plan -out=bootstrap.tfplan / apply bootstrap.tfplan`). Agents cannot run `terraform apply`.
2. H (or infra-engineer from the bootstrap output): write `infra/terraform/backends/course.s3.hcl` from the `backend_config` output, then commit it. This is commit `C`.
3. At clean `C`: `sbt check`, then build the services image (`sbt dockerLocal`, or `scripts/package.sh`) tagged with `C`.
4. infra-engineer (or the human): `scripts/plan.sh --env course`. The human reviews the summary: account, Region, counts, no destroy or replacement, IAM changes, high-cost creations, cost estimate.
5. H: write `docs/agent-runs/phase-14/plan-approval.md` (`environment`, `region`, `account_id`, `git_sha`, `plan_sha256`, `cost_bound_usd`, `approved_by`) and commit only that file. This is commit `A`.
6. Orchestrator routes `/deploy` to deploy-engineer at `A`.
