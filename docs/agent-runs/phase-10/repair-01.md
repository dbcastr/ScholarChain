# Phase 10 repair 01: core prerequisites for the REST microservices

## Finding routed

- Source: service-engineer, agent-report-01.md, `STATUS: BLOCKED-ON domain-engineer; storage-engineer; build-engineer; rag-engineer`.
- service-engineer's independent work is complete. The observed `sbt check` exited with code 0, and services had 78 tests passing. The HTTP layer, error model, auth, resilience, health, the evidence/explain/graph APIs, and the synchronous query path are in place. ASYNC mode, Idempotency-Key, and the Jobs API currently return an explicit 501.
- Core needs (domain-engineer), from agent-report-01.md BLOCKED-ON EVIDENCE items 1–5:
  1. A `servicesRuntime` configuration section.
  2. `JobId`.
  3. `QueryJob` (`query-job-v1`), with `QueryJobState` and transition rules.
  4. `IdempotencyRecord` (`idempotency-record-v1`) and `IdempotencyRecordId`.
  5. `QueryJobMessage` (`query-job-message-v1`).

## Orchestrator scoping decisions

- **Evidence lookup by ID alone (storage item 4): routed.** The specification's route is `GET /v1/evidence/{evidenceId}` with no required query parameter. `bundleId`/`queryId` stay as optional disambiguators.
- **Paged graph neighbors (storage item 5): routed**, limited to edge types and node labels that are actually loaded into Neptune today. Storage reports which ones those are and does not invent new ones.
- **rag per-query plan overrides (rag item 2): not routed.** Window, graphLimit, vectorLimit, and maxPathDepth stay 422 UNSUPPORTED_CONSTRAINT, which the "unsupported query constraint" test needs.

## Owner and change

- domain-engineer, fresh context. Work order: the five core items above, with validators, frozen wire fixtures, and contract tests. Edits only under `modules/core/**`. If another module's fixture breaks, it is listed as `BLOCKED-ON` and not edited.

## Pending routing (sequential, one sbt process at a time)

1. storage-engineer, fresh context, after core lands: `QueryJobLedgerRepository`, `IdempotencyRepository`, `QueryJobQueue` plus the SQS adapter, `evidenceItemById` with a `byEvidence` index, and `GraphReader.neighborsPage` / `node`. Each comes with an in-memory fake and contract tests.
2. build-engineer, fresh context: services Test-scope edges `rag % "compile->compile;test->test"` and `storage % "compile->compile;test->test"` in the build policy; confirm that `jdk.httpserver` is present in the services image.
3. rag-engineer, fresh context: a `StageListener` progress hook on `CollaborationWorkflow.run`.
4. service-engineer reruns in a fresh context.
5. code-reviewer reviews the whole phase diff.

## Disclosed for the human gate

- service-engineer reports that the PostToolUse format hook (`sbt --client scalafmtOnly`) once left a newly written Scala file (`JsonBody.scala`) empty. The agent rewrote it, and `sbt check` passed afterwards. This is a possible defect in a factory-engineer-owned hook (`.claude/hooks/format-scala.sh`). It has not been routed in this phase, because a hook change is constitutional and needs human ratification.
- service-engineer had no AWS-docs or web tool, so these AWS limits are not verified: ALB idle timeout, ALB health checks without headers, ECS `secrets` injection, and ECS container health checks. They remain open for infra-engineer in Phase 12.
- service-engineer removed an empty, untracked stray directory tree, `modules/services/modules/core/src/main/scala/scholarchain/core/config`, which contained no files.
