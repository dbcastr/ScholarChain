# Phase 15 work order 54: infra-engineer, Neptune bulk-load wait for the 10K rerun (follow-up to work order 53)

Issued by the orchestrator on 2026-11-25 under decision-14, after agent-report-86.

Reason: agent-report-86 names `neptune_load_max_wait_seconds` = 1800 (default) as the most likely remaining limit for the 1.2M-record Neptune bulk load on db.t4g.medium. If the load exceeds the wait, it exits 7, and the whole about-2-hour run fails late. Raising the wait costs nothing unless the load actually takes that long, and it goes in the same commit as work order 53.

**Only one agent runs at a time.**

## Task
1. In `infra/terraform/environments/course.tfvars`, set `neptune_load_max_wait_seconds = 3600`, with a comment citing agent-report-85/86 (1,200,213 records, db.t4g.medium throughput not measured). Leave the module default unchanged.
2. Raise `pipeline_timeout_minutes` in course.tfvars only as far as the locals.tf worst-case precondition requires (709 minutes plus the added 30, rounded up with a small margin). Update the related comments (course.tfvars:156 and any worst-case figures in the READMEs or tests).
3. Update any test or script that pins 1800 for course or the 720-minute pipeline timeout.
4. Validation: the targeted terraform and script tests, then **`scripts/check.sh` once at the end**, with its exact summary in the report.
5. Expected plan delta against agent-report-86 (from code; do not run plan.sh): the state machine's NeptuneLoad TimeoutSeconds and command bound, and the execution timeout. Confirm that nothing else changes.

## Limits
- Write only infra/** and scripts/**. No apply. Read-only aws-mcp only.
- Never print the client CIDR, the budget address or any credential.
- Return the common report contract.
