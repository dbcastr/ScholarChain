# Phase 10 repair 04: storage ports for jobs, idempotency, evidence, and graph paging

## Finding routed

- Source: service-engineer, agent-report-01.md, BLOCKED-ON EVIDENCE → storage-engineer, items 1–5. The scoping is from repair-01.md: items 4 and 5 are routed, and item 5 is limited to what is actually loaded into Neptune.
- Prerequisites in place:
  - Core contracts from agent-report-02 and agent-report-03: `QueryJob`, `IdempotencyRecord`, `QueryJobMessage`, `JobId`, `PrincipalId`, `IdempotencyRecordId`, and `ServicesConfig` with `servicesRuntime.tables` and the job-queue keys.
  - The build from agent-report-04. `sbt check` is green: EXIT=0, 1799 passed, marker touched.

## Owner and change

- storage-engineer, fresh context, `modules/storage/**` only. Each port comes with an in-memory fake, an AWS adapter where one applies, and contract tests:
  1. `QueryJobLedgerRepository`.
  2. `IdempotencyRepository`.
  3. `QueryJobQueue` plus an SQS adapter.
  4. Single-evidence lookup by evidence ID.
  5. Paged graph neighbors and node lookup.
- Any core or build gap is returned once as `BLOCKED-ON`.

## Pending routing

rag-engineer (progress hook), then the service-engineer rerun, then code-reviewer.
