# Phase 15 work order 53: infra-engineer, raise storageRuntime.load.maxRecords for the Neptune load (fix option 1)

Issued by the orchestrator on 2026-11-25 under decision-14, after agent-report-85. The human chose fix option 1.

Status:
- p15-10k-05 failed at NeptuneLoad with exit 4: `LOAD_EXPORT_OVER_LIMIT 1200213 records declared > maxRecords 1000000`. Every earlier stage succeeded, including 10,250 Voyage vectors.
- The cause is `infra/config/scholarchain-config-course.yaml:128` `storageRuntime.load.maxRecords: 1000000`. Its comment (lines 120-126) estimated about 800k rows for the Neptune planner's four inputs.

**Only one agent runs at a time.**

## Task
1. Set `storageRuntime.load.maxRecords` to **1500000** in the deployed course config and in its input copies: `infra/config/inputs/scholarchain-config-course-10k.yaml` and `-50k.yaml`. Keep the 10k input byte-identical to the deployed file. Change nothing else in the config.
2. Update the comment above it with the observed figure (1,200,213 Neptune planner records on the 10k input, p15-10k-05), and state that the bound is shared with the metrics, name-index and assignment loads (observed 60,477 and 84,061 rows).
3. Update `infra/terraform/tests/course_inputs_filled.tftest.hcl:70-74` and any other test or script that pins 1000000 or the deployed config sha256.
4. Read-only facts to report (no fix):
   - the storage-loader task's cpu, memory and JVM heap settings (compute.tf, locals.tf);
   - whether anything in infra bounds the Neptune load in a way that 1.2M records would exceed: the state timeout, neptune_load_max_wait_seconds, csvRowsPerFile 100000 giving about 13 files, the S3 staging. Cite file:line.
5. **Validation:** the tftests and script tests, then **`scripts/check.sh` once at the end**, with its exact summary in the report. Report the new deployed config sha256.
6. **Expected plan** (from code; do not run plan.sh): the config object replaced, and which task definitions, state machine and services change. Confirm that no stateful resource changes.

## Limits
- Write only infra/** and scripts/**. No apply. Read-only aws-mcp only.
- Never print the client CIDR, the budget address or any credential, and never read the secret value.
- Return the common report contract.
