# Phase 15 work order 61: storage-engineer, diagnose the first Neptune bulk-load failure (p15-10k-06)

Issued by the orchestrator on 2026-11-25 after agent-report-92.
- **Facts:**
  - the vertex load cb882447… ended LOAD_CANCELLED_DUE_TO_ERRORS about 30 s in; neptune-load exit 6;
  - 195,491 nodes and 491,875 relationships planned in 17 files;
  - this was the first real bulk load;
  - the row-level errors were never logged (AwsNeptune.scala:61-72 reads only overallStatus.status).
- **Format facts given to the agent** (AWS docs bulk-load-tutorial-format-opencypher.html and load-api-reference-load.html, read 2026-11-25):
  - headers and system columns;
  - ID uniqueness;
  - the type list, with no array types for openCypher;
  - userProvidedEdgeIds, updateSingleCardinalityProperties, failOnError, queueRequest and dependencies.
- **Task:**
  1. Rank the causes with file:line evidence, by reproducing the planner's files from a fixture and checking the source prefix and the load parameters. Return BLOCKED-ON infra-engineer if the cause is role, S3 or KMS access.
  2. On a non-success status, log the loader details and errors (codes, counts, the first few errorLogs entries, truncated, never full data rows), with a feature test.
  3. Fix only defects proven against the documented format, with feature tests. List the rest as hypotheses.
  4. Do not change ID formulas, lock semantics or exit codes silently. Lock release is out of scope (the graph reset is human-only).
- **Limits:** write only modules/storage/**. No AWS, no Terraform, no scripts, no commit. Finish with `sbt check`.
