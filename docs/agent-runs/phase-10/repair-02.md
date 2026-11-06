# Phase 10 repair 02: remaining core configuration gaps before storage

## Finding routed

- Source: domain-engineer, agent-report-02.md, `STATUS: BLOCKED-ON build-engineer`.
- All five repair-01 core items are implemented. The rest of the `check` alias, with only `checkBuildPolicy` and `markTestRun` left out, passed with exit 0: core 337 and core2_13 337, services 78, and nothing failed.
- `sbt check` itself fails only at `checkBuildPolicy`, because three new placeholders are not in `configPlaceholderEnv`. That list belongs to build-engineer.
- In its RISKS, domain-engineer named gaps that storage-engineer would otherwise hit:
  1. No physical DynamoDB table names for the QueryJob and Idempotency tables.
  2. No job-queue bounds (DLQ, visibility timeout, receive wait, batch size, max receive count).
  3. No rule tying `http.maxRequestSeconds` to `query.maxTimeoutMs`.

## Orchestrator decisions

- Accepted domain-engineer's documented deviations:
  - `ServicesConfig` is a separate reader, not a new required field of `ScholarChainConfig`.
  - ISO-8601 timestamps.
  - `jobQueueUrl` instead of `jobQueueName`.
  - The `QueryExecutionMode` name.
  - The added RUNNING→RUNNING progress transition, which the Jobs API needs to report the current stage.
  - The rule that the job queue URL must differ from both embedding queue URLs.
- Gaps 1–3 are closed **inside `servicesRuntime`**, so `dynamodb.tables` and existing storage and rag fixtures are not broken:
  - the two table names as environment placeholders;
  - job-queue bounds, mirroring the existing embedding-queue settings and their ranges;
  - a cross-check that `http.maxRequestSeconds * 1000 > query.maxTimeoutMs`.
- Sequencing: domain-engineer first, then **one** build-engineer pass that forwards every new placeholder at once and also handles the repair-01 build items. One build-engineer run instead of two.

## Owner and change

- domain-engineer, fresh context, `modules/core/**` only. `checkBuildPolicy` is expected to fail on the unforwarded placeholders. Every other check step must pass, and the exact list of placeholder names must be reported for build-engineer.

## Pending routing

1. build-engineer: the placeholder names from repair-01 and repair-02; services Test-scope edges to rag/storage test fixtures; confirm `jdk.httpserver` is present in the services image; `sbt check` green.
2. storage-engineer, then rag-engineer (progress hook), then the service-engineer rerun, then code-reviewer.
