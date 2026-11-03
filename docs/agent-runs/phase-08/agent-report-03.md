# Phase 08 agent report 03 (domain-engineer, repair: embedding queue and worker configuration contract), verbatim

Note (orchestrator): this agent was interrupted when the previous Claude Code session exited and was resumed from its saved transcript; this is its single final report.

STATUS: BLOCKED-ON
OWNER: domain-engineer
WORK ORDER: Phase 08 repair. Add the `embeddingQueue` and `embeddingWorker` configuration contract to core, with no defaults, as fields on ScholarChainConfig. Include the cross-field long-poll rule against storageRuntime.http.

Summary: the core contract is finished and every core test passes on both Scala 3 and 2.13. `sbt -batch check` still fails. The only failure is `scholarchain.storage.StorageComponentsSuite`, because the storage-owned config fixture does not have the two new required sections. I did not edit that fixture; the exact YAML it needs is below.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/core/src/main/scala/scholarchain/core/config/EmbeddingConfig.scala (EmbeddingQueueConfig, EmbeddingWorkerConfig, EmbeddingQueueConfig.checkLongPoll, isQueueUrl, QueueUrlPattern)
- /home/daniel/Projects/ScholarChain/modules/core/src/test/scala/scholarchain/core/config/EmbeddingConfigSuite.scala (22 tests)

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/core/src/main/scala/scholarchain/core/config/ScholarChainConfig.scala: new fields `embeddingQueue` and `embeddingWorker` placed after `storageRuntime`. The reader accumulates their errors, and the long-poll rule is checked here.
- /home/daniel/Projects/ScholarChain/modules/core/src/main/scala/scholarchain/core/config/ConfigLoader.scala: doc comment only. The list of environment-specific keys now names SQS queue URLs.
- /home/daniel/Projects/ScholarChain/modules/core/src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml: adds both sections, and the header comment lists the two queue URL keys as placeholder-only.
- /home/daniel/Projects/ScholarChain/modules/core/src/test/scala/scholarchain/core/config/ConfigFixtures.scala: dummy env values `SCHOLARCHAIN_EMBEDDING_QUEUE_URL` and `SCHOLARCHAIN_EMBEDDING_DLQ_URL`, set to https://sqs.test-region-1.amazonaws.com/000000000000/dummy-embedding-{queue,dlq}

COMMANDS RUN:
- Earlier session: `sbt -batch "core/Test/compile" "core/testOnly scholarchain.core.config.*"`. Result: Passed, Total 81, Failed 0.
- Earlier session: two `sbt -batch check` runs. Both stopped at scalafmtCheck on a doc-comment wrap in ConfigLoader.scala. I fixed it with `sbt -batch "scalafmtOnly <ConfigLoader.scala>"`; the core project formatted it, and the other projects printed harmless "Failed to read" errors for the path, which is outside them.
- This session: one `sbt -batch check`, log at /tmp/claude-1000/-home-daniel-Projects-ScholarChain/b019f08f-86f8-496e-84d0-7afb2cf23967/scratchpad/check-final.log. No sbt process was left running afterwards (pgrep shows none).

TEST RESULTS (final `sbt -batch check`, exit=1): scalafmt and compile steps succeeded. Relevant lines from the log:
```
Test run scholarchain.core.config.EmbeddingConfigSuite finished: 0 failed, 0 ignored, 22 total   (core, Scala 3)
Test run scholarchain.core.config.EmbeddingConfigSuite finished: 0 failed, 0 ignored, 22 total   (core2_13)
[info] Passed: Total 243, Failed 0, Errors 0, Passed 243
[info] Passed: Total 243, Failed 0, Errors 0, Passed 243
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130
==> X scholarchain.storage.StorageComponentsSuite.initializationError 0.008s java.lang.IllegalStateException: ConfigError(embeddingQueue.queueUrl,required key is missing); ConfigError(embeddingQueue.deadLetterQueueUrl,required key is missing); ConfigError(embeddingQueue.maxReceiveCount,required key is missing); ConfigError(embeddingQueue.visibilityTimeoutSeconds,required key is missing); ConfigError(embeddingQueue.receiveWaitTimeSeconds,required key is missing); ConfigError(embeddingQueue.receiveBatchSize,required key is missing); ConfigError(embeddingQueue.maxEnqueuePerRun,required key is missing); ConfigError(embeddingWorker.maxMessages,required key is missing); ConfigError(embeddingWorker.maxDurationMs,required key is missing); ConfigError(embeddingWorker.concurrency,required key is missing)
[error] Failed: Total 228, Failed 1, Errors 0, Passed 227, Ignored 2
[error] Failed tests:
[error] 	scholarchain.storage.StorageComponentsSuite
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 119, Failed 0, Errors 0, Passed 119
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[error] (storage / Test / test) sbt.TestsFailedException: Tests unsuccessful
[error] Total time: 388 s (0:06:28.0), completed Nov 2, 2026, 9:29:48 PM
```
Because of that failure, markTestRun did not run and `.claude/.last-test-run` was not updated. `markTestAttempt` ran first.

VALIDATION RESULTS:
- EmbeddingConfigSuite covers:
  - valid load, through each section reader and through ScholarChainConfig
  - each missing key, at its own path
  - a missing section, which reports every key
  - every range at both edges and just outside them, through the section reader and ScholarChainConfig
  - queue URL placeholder rules: a literal value, a templated literal and an unset variable are each rejected
  - 4 accepted and 19 rejected URL grammar cases, for both keys; errors never contain the value
  - equal queue and DLQ URLs: two variables resolving to the same value, or one variable used for both keys
  - the long-poll rule: each bound separately at the strict edge (equal values are rejected), both bounds violated at once, wait 0 with 1 ms timeouts, the section reader alone does not apply it, and it is skipped while either section has its own errors
  - error accumulation across sections
- A test also checks that the committed example contains no concrete SQS URL and no 12-digit number.
- Existing ConfigSuite and StorageConfigSuite still pass.

CONTRACT CHANGES AND AFFECTED CONSUMERS:
- `embeddingQueue`, all keys required:
  - queueUrl and deadLetterQueueUrl use envString (exactly one ${SCHOLARCHAIN_...} placeholder, no surrounding text). The grammar is checked on the resolved value, the same way neptune.bulkLoadRoleArn is handled today. There was no conflict with the placeholder convention.
  - Grammar: `https://sqs\.[a-z]{2,}(-[a-z]+)*-[0-9]{1,2}\.amazonaws\.com/[0-9]{12}/[A-Za-z0-9_-]{1,80}`, full match. The DLQ must differ from queueUrl; that error is reported at embeddingQueue.deadLetterQueueUrl.
  - maxReceiveCount 1..1000, visibilityTimeoutSeconds 1..43200, receiveWaitTimeSeconds 0..20, receiveBatchSize 1..10, maxEnqueuePerRun 1..1000000.
- `embeddingWorker`, all keys required: maxMessages Int 1..1000000, maxDurationMs Long 1..86400000, concurrency Int 1..64.
- Long-poll rule, in ScholarChainConfig.from and public as `EmbeddingQueueConfig.checkLongPoll(queue, http)`:
  - receiveWaitTimeSeconds*1000 must be < storageRuntime.http.socketTimeoutMs and < storageRuntime.http.apiCallAttemptTimeoutMs. Those field names already existed as given.
  - Each violated bound is one error at embeddingQueue.receiveWaitTimeSeconds.
- Configuration precedence is unchanged: explicit path, then SCHOLARCHAIN_CONFIG_FILE, then placeholders from the environment, with no defaults.
- Schema version is unchanged at scholarchain-config-v1. The new sections are required within v1, as earlier storageRuntime.http additions were.
- Affected consumers:
  - storage: StorageComponents and AwsStorage take ScholarChainConfig, so they can now add fromConfig. Nobody constructs ScholarChainConfig positionally, so main code compiles.
  - hadoop, entity-resolution and spark read their own sections only and are unaffected (verified by grep and by their passing suites).

Other modules' fixtures that need the new sections (I did not edit any of them):
1. /home/daniel/Projects/ScholarChain/modules/storage/src/test/resources/scholarchain/storage/storage-config-v1.yaml. Add after the storageRuntime block. That fixture has socketTimeoutMs 5300 and apiCallAttemptTimeoutMs 4900, so receiveWaitTimeSeconds must be 4 or less. The values below are suggestions; I tried to keep them distinct from the fixture's existing numbers so wiring tests can tell keys apart:
```yaml
embeddingQueue:
  queueUrl: "${SCHOLARCHAIN_EMBEDDING_QUEUE_URL}"
  deadLetterQueueUrl: "${SCHOLARCHAIN_EMBEDDING_DLQ_URL}"
  maxReceiveCount: 11
  visibilityTimeoutSeconds: 45
  receiveWaitTimeSeconds: 1
  receiveBatchSize: 5
  maxEnqueuePerRun: 33

embeddingWorker:
  maxMessages: 31
  maxDurationMs: 123000
  concurrency: 13
```
2. /home/daniel/Projects/ScholarChain/modules/storage/src/test/scala/scholarchain/storage/StorageComponentsSuite.scala, in the `env` map of ConfigFixture. Add two distinct, grammatical dummy URLs, for example:
   `"SCHOLARCHAIN_EMBEDDING_QUEUE_URL" -> "https://sqs.us-east-1.amazonaws.com/123456789012/embedding-work-test"` and
   `"SCHOLARCHAIN_EMBEDDING_DLQ_URL" -> "https://sqs.us-east-1.amazonaws.com/123456789012/embedding-dlq-test"`.
No other fixture outside core goes through ScholarChainConfig.from. modules/hadoop/config/*, modules/entity-resolution/config/er-local.yaml and modules/spark/config/spark-local-bounded.yaml use their own section readers, and their suites passed.

ASSUMPTIONS:
- Only standard queues: `.fifo` names are rejected, as the requested name grammar implies.
- The commercial `amazonaws.com` partition only; `.amazonaws.com.cn` is rejected.
- The URL's region and account are not cross-checked against application.region or application.awsAccountId, because that was not requested and would forbid cross-account queues. It can be added if wanted.
- The core example uses receiveWaitTimeSeconds 10, because the example's apiCallAttemptTimeoutMs is 20000, so 20 would break the rule.

RISKS:
- Until storage-engineer updates its fixture and test env, `sbt check` stays red.
- Adding required sections inside v1 means any deployment config file must gain them before it loads.

MANUAL ACTION REQUIRED: None from the human beyond routing. The format hook calls `sbt --client`, but pgrep showed no sbt server running when I finished.

BLOCKED-ON OWNER: storage-engineer
BLOCKED-ON EVIDENCE: The final `sbt -batch check` fails only `scholarchain.storage.StorageComponentsSuite.initializationError`. Its ConfigFixture.config throws because the storage fixture lacks `embeddingQueue.*` and `embeddingWorker.*` (the full error is in TEST RESULTS). The fix is in modules/storage/** (files 1 and 2 above). After that, rerun `sbt check`.

NEXT GATE: storage-engineer fixture update, then contract tests, sbt check, code review, human ratification
