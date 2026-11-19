# Phase 14 step 02: deployment principal (human prerequisite)

Human statement (2026-11-14): the IAM role to use for deployment is `ScholarChain`.

Read-only verification by the orchestrator (aws-mcp `run_script`, human-approved prompt), account `577638354140`:

| Field | Value |
|---|---|
| ARN | `arn:aws:iam::577638354140:role/ScholarChain` |
| Created | 2026-11-15T01:33:59Z (UTC). Human-made, outside Terraform |
| Attached policies | `AdministratorAccess` (AWS managed); no inline policies; no permissions boundary |
| Trust policy | `sts:AssumeRole` for `arn:aws:iam::577638354140:root`, no condition: any principal in the account whose own policy allows assuming this role |
| Max session duration | 3600 s |
| Last used | never |

Disclose in `human-gate.md`: the deployment role is human-made, outside Terraform.

Hardening to consider (human decision):
- narrow the trust policy to the one principal that deploys;
- raise the maximum session duration above one hour.
