# Phase 10 agent report 03: domain-engineer (core configuration gaps, repair-02)

Archived verbatim by the orchestrator.

```text
STATUS: BLOCKED-ON
OWNER: domain-engineer
WORK ORDER: Phase 10, repair-02. Inside the uncommitted `ServicesRuntimeConfig`, in modules/core only:
(1) physical DynamoDB table names for the query-job ledger and the idempotency records;
(2) job-queue bounds that mirror `embeddingQueue`;
(3) a cross-check that `http.maxRequestSeconds * 1000 > query.maxTimeoutMs`.
Plus the example config, ConfigFixtures, and ServicesRuntimeConfigSuite updates.

All three items are built and tested. `sbt check` fails only at `checkBuildPolicy`, as the work order predicted: build.sbt's `configPlaceholderEnv` does not yet list the new placeholders, and only build-engineer can change it. The rest of the check alias passed (exit 0). `ScholarChainConfig` and `dynamodb.tables` are unchanged, and no other existing contract changed.

FILES CREATED: none

FILES MODIFIED (all were already uncommitted from repair-01):
- /home/daniel/Projects/ScholarChain/modules/core/src/main/scala/scholarchain/core/config/ServicesRuntimeConfig.scala
- /home/daniel/Projects/ScholarChain/modules/core/src/main/scala/scholarchain/core/config/ConfigLoader.scala (doc comment only: "three placeholder keys" is now "six")
- /home/daniel/Projects/ScholarChain/modules/core/src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml (header comment, new `servicesRuntime.tables`, new job-queue keys)
- /home/daniel/Projects/ScholarChain/modules/core/src/test/scala/scholarchain/core/config/ConfigFixtures.scala (dummy values for the 3 new placeholders)
- /home/daniel/Projects/ScholarChain/modules/core/src/test/scala/scholarchain/core/config/ServicesRuntimeConfigSuite.scala (19 tests before, 26 now)

COMMANDS RUN (one sbt server for the whole run; `sbt --client shutdown` at the end printed "[info] disconnected", and pgrep then found no sbt JVM):
- `sbt --client "core/Test/compile; core2_13/Test/compile"`: [success], EXIT=0.
- `sbt --client "core/testOnly scholarchain.core.config.*; core2_13/testOnly scholarchain.core.config.*"`: "Passed: Total 126, Failed 0" on each Scala version, EXIT=0.
- Mutation check. I disabled each new rule in turn with a scripted edit, ran ServicesRuntimeConfigSuite, then restored the original source. `sha256sum -c` printed "OK" after the restore. Results:
  - tables-distinct rule removed: 1 test failed.
  - checkDynamoDb removed: 1 failed.
  - DLQ differs from job queue removed: 1 failed.
  - job DLQ differs from the embedding queues removed: 1 failed.
  - visibility rule removed: 1 failed.
  - long poll vs socketTimeoutMs removed: 1 failed.
  - long poll vs apiCallAttemptTimeoutMs removed: 1 failed.
  - maxRequestSeconds rule removed: 2 failed.
  - rounds computation forced to 1 round: 2 failed.
  - A first attempt at the rounds mutation didn't compile (unused value), so it proved nothing and I replaced it with the one above.
- `sbt --client check`: EXIT=1. Exact output:
  ```
  [info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
  [error] checkBuildPolicy: SCHOLARCHAIN_DDB_IDEMPOTENCY_TABLE is declared in modules/core/src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml but not forwarded by configPlaceholderEnv
  [error] checkBuildPolicy: SCHOLARCHAIN_DDB_QUERY_JOB_TABLE is declared in modules/core/src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml but not forwarded by configPlaceholderEnv
  [error] checkBuildPolicy: SCHOLARCHAIN_QUERY_JOB_DLQ_URL is declared in modules/core/src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml but not forwarded by configPlaceholderEnv
  [error] checkBuildPolicy: SCHOLARCHAIN_QUERY_JOB_QUEUE_URL is declared in modules/core/src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml but not forwarded by configPlaceholderEnv
  [error] checkBuildPolicy: SCHOLARCHAIN_SERVICES_ER_RUN_ID is declared in modules/core/src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml but not forwarded by configPlaceholderEnv
  [error] checkBuildPolicy: SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID is declared in modules/core/src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml but not forwarded by configPlaceholderEnv
  [error] checkBuildPolicy: 6 violation(s)
  [error] (checkBuildPolicy) checkBuildPolicy: 6 violation(s)
  [error] elapsed time: 1 s
  ```
  `scalafmtSbtCheck`, `scalafmtCheckAll` and the three test projects' scalafmt checks come before `checkBuildPolicy` in the alias, and none of them reported an error.
- The rest of the check alias in one command, leaving out only `checkBuildPolicy` and `markTestRun`: `scalafmtSbtCheck; scalafmtCheckAll; contractTests/scalafmtCheckAll; integrationTests/scalafmtCheckAll; endToEndTests/scalafmtCheckAll; Test/compile; contractTests/Test/compile; integrationTests/Test/compile; endToEndTests/Test/compile; test; contractTests/test`. Result: EXIT=0, "[success] elapsed time: 397 s (0:06:37.0)".
- One shell edit script was blocked by guard-dangerous.sh: its text contains `doc.envString`, which matches the `.env` secret-file pattern. I did not retry any form of it and made those edits with the Edit tool instead. No secret file was read.

TEST RESULTS (from the EXIT=0 run; 0 failed, no "==> X" lines):
- core 344 passed and core2_13 344 passed (was 337: +7 new tests).
- services 78 passed.
- Other projects' "Passed: Total" lines, in log order: 130; 296 (2 ignored); 249 (3 ignored); 101; 119; 135.
- contractTests 3 passed.
- The 5 ignored are the opt-in AWS suites.
- `.claude/.last-test-run` was not touched (still 15:19:20), because `sbt check` did not pass.

VALIDATION RESULTS:
- The example loads through both `ServicesRuntimeConfig.from` and `ServicesConfig.from`, and the result equals the frozen `Expected`.
- Error messages never quote resolved table names or URLs; tests assert this.
- Storage and rag fixtures are unaffected, because `ScholarChainConfig.from` is unchanged.

CONTRACT CHANGES AND AFFECTED CONSUMERS:
1. New `servicesRuntime.tables`, read into `ServicesTablesConfig(queryJobs, idempotency)` with an `.all` helper.
   - `queryJobs: "${SCHOLARCHAIN_DDB_QUERY_JOB_TABLE}"` and `idempotency: "${SCHOLARCHAIN_DDB_IDEMPOTENCY_TABLE}"`.
   - Validated like `dynamodb.tables`: each value must be exactly one placeholder resolving to a non-blank value, and the key set is exactly `TablesKeys`.
   - The two names must differ, else one error at `servicesRuntime.tables`.
   - New cross-section rule `checkDynamoDb`: neither name may equal any `dynamodb.tables` entry. Each collision is one error at `servicesRuntime.tables.<key>`, naming the colliding `dynamodb.tables` key.
   - `SectionKeys` now includes "tables", right after "binding". The case class has a new `tables` field after `binding`.
2. New `servicesRuntime.query` keys, mirroring `embeddingQueue`. Ranges come from the `EmbeddingQueueConfig` constants:
   - `jobDeadLetterQueueUrl`: placeholder `${SCHOLARCHAIN_QUERY_JOB_DLQ_URL}`, must be a standard SQS URL, and must differ from `jobQueueUrl` (in-section).
   - `jobMaxReceiveCount`: 1..1000.
   - `jobVisibilityTimeoutSeconds`: 1..43200.
   - `jobReceiveWaitTimeSeconds`: 0..20.
   - `jobReceiveBatchSize`: 1..10.
   - Not carried over: `maxEnqueuePerRun`. Query jobs are not run-scoped; the admission limits are `queueCapacity` and `workerConcurrency`.
   - Example values: DLQ placeholder, 3, 360, 10, 2.
   - The six placeholder keys are now: `binding.graphRunId`, `binding.erRunId`, `tables.queryJobs`, `tables.idempotency`, `query.jobQueueUrl`, `query.jobDeadLetterQueueUrl`.
3. Visibility rule (in-section; error at `query.jobVisibilityTimeoutSeconds`, and the message names the computed minimum):
   - The rule is `jobVisibilityTimeoutSeconds * 1000 > worstCaseJobBatchMs`.
   - `worstCaseJobBatchMs = ceil(jobReceiveBatchSize / min(workerConcurrency, jobReceiveBatchSize)) * maxTimeoutMs`. This mirrors the waves model of `EmbeddingQueueConfig.worstCaseBatchMs`.
   - The worst case is at most 10 * 300000 ms, which is below 43200 s, so every in-range configuration can satisfy the rule.
   - Public helpers: `worstCaseJobBatchMs` and `minJobVisibilityTimeoutSeconds`.
4. Long-poll rule (cross-section; error at `query.jobReceiveWaitTimeSeconds`): new `checkStorageHttp`, the same rule as `EmbeddingQueueConfig.checkLongPoll`: `jobReceiveWaitTimeSeconds * 1000 <` both `storageRuntime.http.socketTimeoutMs` and `apiCallAttemptTimeoutMs`.
5. `checkEmbeddingQueue` now also rejects a `jobDeadLetterQueueUrl` equal to either embedding queue URL, as an error at its own path.
6. Request bound (in-section; error at `servicesRuntime.http.maxRequestSeconds`): `http.maxRequestSeconds * 1000 > query.maxTimeoutMs`, strictly. It is checked only when both `http` and `query` read cleanly.
7. `ServicesConfig.from` now also reads `StorageHttpConfig` and `DynamoDbConfig` for the cross-section rules. Each rule is skipped when its section is itself broken; that section's own error is reported instead.

Consumers:
- storage-engineer: the job ledger, the idempotency repository, and the job queue / DLQ adapters read these fields.
- service-engineer: the query worker's receive loop.
- infra-engineer (later): Terraform must give the tables and queues these names and the SQS redrive and visibility values.
- No other module constructs these case classes (checked by grep), so nothing else breaks.

ASSUMPTIONS:
- The visibility rule assumes the query worker bounds each job's whole handling, ledger transitions included, by `query.maxTimeoutMs`. service-engineer must enforce that bound.
- Adding the long-poll rule assumes the job queue's SQS client uses the storage HTTP client settings, as the embedding queue does.
- Key naming: flat `job*` keys in `query`, next to the existing `jobQueueUrl`, rather than a nested mapping. Placeholder names follow the existing `SCHOLARCHAIN_DDB_*_TABLE` and `*_DLQ_URL` patterns.

RISKS:
- Because the request rule is strict and `maxRequestSeconds` tops out at 300, the largest valid `query.maxTimeoutMs` is now 299999, although its range is still 1..300000. A test pins this.
- The tree is not green until build-engineer forwards the six names.

MANUAL ACTION REQUIRED: None from the human. The orchestrator routes the build dependency.

BLOCKED-ON OWNER: build-engineer

BLOCKED-ON EVIDENCE:
- In /home/daniel/Projects/ScholarChain/build.sbt, add these six names to `configPlaceholderEnv`. This is the complete set of new names:
  - "SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID" (repair-01)
  - "SCHOLARCHAIN_SERVICES_ER_RUN_ID" (repair-01)
  - "SCHOLARCHAIN_QUERY_JOB_QUEUE_URL" (repair-01)
  - "SCHOLARCHAIN_QUERY_JOB_DLQ_URL" (repair-02)
  - "SCHOLARCHAIN_DDB_QUERY_JOB_TABLE" (repair-02)
  - "SCHOLARCHAIN_DDB_IDEMPOTENCY_TABLE" (repair-02)
- Change the "27 configuration placeholder names" comment near the top of build.sbt (line 23) to 33.
- The exact failing `checkBuildPolicy` output is quoted above; it is the only failing step.
- Then rerun `sbt check` and confirm it is green and that `markTestRun` touches the marker. The other repair-01 build items in repair-02.md still stand.

NEXT GATE: build-engineer forwards the names and gets `sbt check` green. Then storage-engineer, rag-engineer (progress hook), the service-engineer rerun, code-reviewer, and human ratification.
```
