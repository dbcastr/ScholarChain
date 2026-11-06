# Phase 10 repair 06: service-engineer rerun on the completed prerequisites

## Prerequisites delivered

- core (agent-report-02 and agent-report-03):
  - `ServicesConfig` / `servicesRuntime`, including tables and job-queue keys
  - `JobId`, `PrincipalId`, `IdempotencyRecordId`
  - `QueryJob` with its transitions, including RUNNING→RUNNING progress
  - `IdempotencyRecord`, `QueryJobMessage`
- build (agent-report-04): six placeholders forwarded; services→rag and services→storage `test->test` edges; services jar byte-identical; `jdk.httpserver` present in the base image.
- storage (agent-report-05):
  - `QueryJobLedgerRepository`, `IdempotencyRepository`, `QueryJobQueue`
  - `evidenceItemById`
  - `GraphReader.node` and `GraphReader.neighborsPage` with keyset paging over every loaded edge type, maximum depth 1
  - `AwsStorage.servicePorts` and `AwsStorage.queryJobQueue`
- rag (agent-report-06): `StageListener` and `run(queryId, question, progress)`.
- Latest `sbt check`: EXIT=0, 1860 passed, 0 failed, marker touched.

## Owner and change

service-engineer, fresh context, `modules/services/**` only. It completes the original work order:
- idempotency;
- the asynchronous path, a query worker, and the Jobs API;
- six main classes;
- a real-workflow end-to-end test.

It also switches to the new storage methods:
- evidence lookup by ID alone, with `bundleId`/`queryId` kept as optional disambiguators;
- keyset paging for neighbors;
- all loaded edge types;
- node lookup for every loaded label.

It applies these constraints:
- the per-job `query.maxTimeoutMs` bound that core's visibility rule assumes;
- bounded, non-blocking job updates from the stage listener;
- a JDK HTTP server request/response time limit taken from configuration;
- the core `PrincipalId` grammar in place of the local copy.

## Disclosed for the human gate

- After rag-engineer's run, one sbt server JVM is still running, using about 850 MB of memory (PID 1661613, launcher `/usr/bin/sbt`). It started at about 17:11 during the agent's run, so it is most likely the server that the format hook's `sbt --client` started, not an IDE. The orchestrator did not kill it. The next agent's `sbt --client` commands connect to the same server, so only one sbt JVM will run, and the agent shuts it down with `sbt --client shutdown` at the end.
- rag-engineer had one command blocked by guard-dangerous.sh because it named the test-marker file in an `ls`. The block was correct, and the command was not retried.
