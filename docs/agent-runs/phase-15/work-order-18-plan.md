# Phase 15 work order 18: infra-engineer (deploy 1 plan, S3 backend)

Routed by the orchestrator on 2026-11-23 on the human instruction "have infra-engineer run scripts/plan.sh --env course".

Preconditions checked by the orchestrator (read-only):
- HEAD 04277ae61b167872868b4d96254fa9e51b51b0d6 (C3), working tree clean.
- infra/terraform/backends/course.s3.hcl exists.
- course.tfvars: `enable_ingress = true`, `pipeline_input = "10k"`.
- Session environment: AWS_PROFILE=ScholarChain (deployment profile); TF_VAR_budget_notification_email, TF_VAR_ingress_allowed_cidrs, SCHOLARCHAIN_SMOKE_API_KEY and SCHOLARCHAIN_AWS_READONLY_PROFILE set (tested with `-n` only; no value read).
- Three earlier checks were not routed: the session lacked the budget address, then also AWS_PROFILE and the client CIDRs, then AWS_PROFILE and the client CIDRs. The human relaunched Claude Code each time.

Work order: run exactly `scripts/plan.sh --env course` (S3 backend, no other flags). Never print the allowed client CIDR, the budget address or any credential. No apply, no edits, no commits.

Report: target account and Region, the add/change/destroy/replace counts, every stateful action (especially any deletion or replacement), IAM changes, high-cost creations and capacity increases, the alb_https change status, the leak-scan result, the plan checksum and directory, and the metadata dirty flag. Explain each change that is not expected from C2 and C3 (the 10K config upload, the 8192 MiB tasks, the embedding timeouts, the partitions, the ER heap, the dblp split). Separately, check read-only whether the services image for 04277ae exists in ECR, and say whether deploy 1 has to build it.
