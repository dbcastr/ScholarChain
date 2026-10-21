---
description: Route an approved ScholarChain deployment to deploy-engineer after verifying every human gate
argument-hint: <commit-sha> <environment> <plan-checksum> <approval-record-path>
---

# /deploy

**Responsible agent:** `deploy-engineer`. You are the orchestrator: do not run deployment commands yourself.

Arguments: `$ARGUMENTS`

## Gates the orchestrator must confirm before delegating

Stop and report `BLOCKED-ON human architect` if any item is missing:

1. A human approval record exists (normally `docs/agent-runs/phase-NN/human-gate.md`) that names the exact commit SHA, Terraform plan checksum, AWS account, Region, environment, and cost bounds.
2. The plan was produced by `scripts/plan.sh` (infra-engineer) and code-reviewer returned `APPROVE` for the infrastructure diff.
3. `sbt check` passed for the commit being deployed (evidence in the phase record).
4. The working tree is clean (`git status --porcelain` is empty).
5. The target environment is an approved course environment named in the approval record.

## Work order to send

```text
Use the deploy-engineer agent to deploy the exact approved ScholarChain commit and Terraform plan.
Commit, environment, plan checksum, approval record: $ARGUMENTS
Requirements:
- Refuse a dirty working tree; record commit SHA, plan checksum, account, Region, environment.
- Execute only approved source-controlled scripts (scripts/deploy.sh, scripts/smoke-test.sh, scripts/rollback.sh for this deployment only).
- Do not edit Terraform, scripts, configuration, or application source.
- Wait for stabilization with a bounded timeout; verify image digests and task revisions.
- On failure, collect evidence and follow the approved rollback policy. No destructive data repair.
- Write the deployment report under reports/deployments/ and the release record under reports/releases/.
Return the deploy-engineer report contract.
```

## After the agent returns

- Present the report to the human. Archive it under `docs/agent-runs/phase-NN/agent-report.md`.
- Any script or Terraform defect is routed to `infra-engineer`; never patched by deploy-engineer or the orchestrator.
- The deployment is accepted only when the human records the decision in `human-gate.md`.

Floor reminders: `terraform apply` and destroy are blocked for ordinary tool calls; `scripts/deploy.sh` is executable only by deploy-engineer and prompts the human for permission.
