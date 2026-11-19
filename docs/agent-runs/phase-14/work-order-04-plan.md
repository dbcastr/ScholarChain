# Phase 14 work order 04: infra-engineer (C1 deployable plan)

Routed by the orchestrator on 2026-11-15 on the human instruction "run the plan".

Preconditions checked by the orchestrator (read-only):
- HEAD c5b5694 (C1), working tree clean.
- infra/terraform/backends/course.s3.hcl is committed (written by the human).
- Session environment: AWS_PROFILE=ScholarChain; TF_VAR_budget_notification_email set (value not read); SCHOLARCHAIN_AWS_READONLY_PROFILE set.
- The human accepted approval points 1-8 and the residuals (gate-summary.md).

Work order sent:

```text
Use the infra-engineer agent for Phase 14 work order 04: produce the deployable Terraform plan for deploy 1 at commit C1.

Context: HEAD is c5b5694 (C1), tree clean. infra/terraform/backends/course.s3.hcl exists (human-written from the state-backend bootstrap output). The session environment has AWS_PROFILE=ScholarChain (the human's deployment profile) and TF_VAR_budget_notification_email set; never print that value. Gate evidence: docs/agent-runs/phase-14/gate-summary.md and agent-report-01.md / agent-report-03.md (your earlier review plans: 280/0/0/0 defaults).

1. Run exactly: scripts/plan.sh --env course
   (S3 backend; no --local-backend, no --all-toggles, no --review-placeholders, no --readonly-profile.) Plan only. Never apply, never import, never touch state with any other command, never modify any file.
2. If it fails, do not work around it by changing code, tfvars or the backend file. Report the exact error, exit code and your diagnosis, and stop. If a fix in infra/** or scripts/** is needed, describe it and return BLOCKED-ON infra-engineer (yourself) so the orchestrator can route a repair through review.
3. On success, report from the plan directory (do not paste plan.tfplan or anything sensitive):
   - the plan directory path;
   - plan.sha256 (the checksum the human approves);
   - from metadata.json: git SHA, dirty flag, account ID, Region, backend, variant, var files, Terraform and provider versions;
   - from summary.json: add/change/destroy/replace counts, any deletion or replacement of a stateful resource, IAM changes with counts, high-cost creations, the resource types;
   - confirmation that the account is 577638354140 and the Region us-east-1;
   - the ACM certificate and Route 53 validation records planned for api.scholarchaindcast24.click in zone Z0575830390C9CIRGE45K, and that the hosted zone is a data source (not managed);
   - NAT on, ingress and services off, allowlist <allowed client CIDR>, as in course.tfvars;
   - any difference from your earlier local review plan (280 adds) and why;
   - an estimated daily and monthly cost for what is planned, with the NAT gateway called out, and a suggested cost_bound_usd for the approval record.

Return the report contract (the common report contract in the agent constitution, section 10), including PLAN SUMMARY and HUMAN APPROVAL POINTS.
```
