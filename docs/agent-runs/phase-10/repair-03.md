# Phase 10 repair 03: build prerequisites

## Findings routed

- Source 1: domain-engineer, agent-report-03.md, `STATUS: BLOCKED-ON build-engineer`.
  - Core is complete for repair-01 and repair-02. The rest of the check alias, run without `checkBuildPolicy` and `markTestRun`, passed with exit 0: core 344, core2_13 344, services 78, and nothing failed.
  - `checkBuildPolicy` fails because six placeholders are not forwarded: `SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID`, `SCHOLARCHAIN_SERVICES_ER_RUN_ID`, `SCHOLARCHAIN_QUERY_JOB_QUEUE_URL`, `SCHOLARCHAIN_QUERY_JOB_DLQ_URL`, `SCHOLARCHAIN_DDB_QUERY_JOB_TABLE`, and `SCHOLARCHAIN_DDB_IDEMPOTENCY_TABLE`.
- Source 2: service-engineer, agent-report-01.md, build-engineer items:
  1. Allow the services Test-scope edges `rag % "compile->compile;test->test"` and `storage % "compile->compile;test->test"` in `BuildPolicy.checkGraph`. The services jar must not change.
  2. Verify that `jdk.httpserver` is present in the services image.

## Owner and change

- build-engineer, fresh context. It edits only the build files it owns (`build.sbt`, `project/**`, `packaging/**`). The result is a green `sbt check` with the marker touched.

## Disclosed for the human gate

- domain-engineer had one shell edit script blocked by guard-dangerous.sh. The script's text contained `doc.envString`, which matches the `.env` secret-file pattern. It was not retried, the edit was made with the Edit tool instead, and no secret file was read. This is a false positive in a factory-engineer-owned hook; it has not been routed.

## Pending routing

storage-engineer, then rag-engineer (progress hook), then the service-engineer rerun, then code-reviewer.
