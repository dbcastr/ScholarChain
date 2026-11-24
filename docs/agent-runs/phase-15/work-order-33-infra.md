# Phase 15 work order 33: infra-engineer, raise the 10K embed-enqueue export bound

Issued by the orchestrator on 2026-11-24. Human decision: "fix it and rerun" (after agent-report-65).

## Problem
p15-10k-03 failed at EmbedEnqueue: `LOAD_EXPORT_OVER_LIMIT 1065082 records declared > maxRecords 1000000` (agent-report-65).
- `embedding_max_export_records_by_input["10k"] = 0` (infra/terraform/variables.tf:1037-1044), so `--max-export-records` is left out (workflow.tf:467-468). The bound then falls back to storageRuntime.load.maxRecords, which is 1,000,000.
- Course already sizes embed-enqueue at 8192 MiB (environments/course.tfvars:141-143). The variable comment says 2,500,000 is the most that size holds.

## Task
1. Set the course 10K bound to a value above 1,065,082 and at or below 2,500,000. The orchestrator suggests 1,500,000, which leaves about 40% headroom. Choose the value and justify it in the report.
   - Prefer a course-environment override (environments/course.tfvars) to changing the module default. If you change the default instead, say why.
   - Update the explanatory comments: variables.tf:1031-1036, the variable description, and course.tfvars:127-130.
   - Fix infra/terraform/README.md wherever it states the 10K bound.
2. Confirm from the code that the change touches nothing but the embed-enqueue command line:
   - the Step Functions definition: one added `--max-export-records` argument in the enqueue state;
   - no change to task size, IAM, or other states;
   - the rag run ID is not affected (agent-report-24 says the flag does not change it; verify against modules/rag EmbeddingCommands.scala, read-only).
3. In the same order, fix the review-17 minor at infra/terraform/README.md:117, if it is a documentation-only fix.
4. Validation:
   - `terraform fmt -check` and `terraform validate`;
   - a terraform test or script test that pins the 10K enqueue arguments, if one exists (add or update one if the existing tests assert the 10K command line);
   - `scripts/check.sh`, with its exact output in the report.
5. Do not run scripts/plan.sh in this order. The plan runs after the human commits the change, from a clean tree.
6. Estimate the memory for 1,065,082 records at 8192 MiB from the agent-report-24 sizing, and state it.

## Limits
- Write only under infra/** and scripts/**. No apply, deploy, or AWS mutation.
- Read-only aws-mcp calls only.
- Never print the client CIDR, budget address, or any credential.
- Return the common report contract.
