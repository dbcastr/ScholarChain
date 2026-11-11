# Phase 12: values the human supplied (not secrets)

| Date | Value | Use |
|---|---|---|
| 2026-11-10 | AWS account ID `577638354140` | infra-engineer sets `allowed_account_ids = ["577638354140"]` in `infra/terraform/environments/course.tfvars` (repair 05, step 6). It goes into the approval records' `account_id` and the state bucket name (`scholarchain-tfstate-577638354140-us-east-1`). |
