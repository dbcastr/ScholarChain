# Phase 08 agent report 06 (domain-engineer, repair 02 step 1: visibility-timeout rule, finding 9), verbatim

STATUS: BLOCKED-ON
OWNER: domain-engineer
WORK ORDER: Phase 08 repair 02, step 1 (finding 9). Add a cross-field rule tying `embeddingQueue.visibilityTimeoutSeconds` to the worst-case time a worker needs for one received batch. Apply it in ScholarChainConfig.from and expose it publicly. Add contract tests and update core fixtures. List what other modules' fixtures need.

Summary: the rule is in core and every core test passes on Scala 3 and on 2.13. `sbt -batch check` still fails, and only because of the rag test fixture: it uses visibilityTimeoutSeconds 45, but its own values need at least 59, and one rag test that sets concurrency to 1 needs at least 147. That file belongs to rag-engineer, so I did not edit it. The exact change is below. The storage fixture already satisfies the rule and storage tests passed.

FILES CREATED: none new in this step. EmbeddingConfig.scala and EmbeddingConfigSuite.scala were already untracked from agent-report-03; this step changed them.

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/core/src/main/scala/scholarchain/core/config/EmbeddingConfig.scala: adds public `EmbeddingQueueConfig.worstCaseBatchMs`, `minVisibilityTimeoutSeconds` and `checkVisibilityTimeout`, and updates the scaladoc.
- /home/daniel/Projects/ScholarChain/modules/core/src/main/scala/scholarchain/core/config/ScholarChainConfig.scala: applies the rule next to checkLongPoll, only when embeddingQueue, embeddingWorker and storageRuntime all read without errors.
- /home/daniel/Projects/ScholarChain/modules/core/src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml: visibilityTimeoutSeconds goes from 300 to 1200, plus a comment showing the formula and the example's own bound (960000 ms, so the minimum is 961 s).
- /home/daniel/Projects/ScholarChain/modules/core/src/test/scala/scholarchain/core/config/EmbeddingConfigSuite.scala: 9 new tests (31 in total). The visibility range test is reworked, the batch-size and concurrency range tests now start from visibility 43200, and a `Knobs` helper lives in the companion object (Scala 2.13 fails the build on an outer-reference warning otherwise).
- ConfigFixtures.scala: unchanged in this step.

Public API (for storage-engineer to re-apply):
```scala
def worstCaseBatchMs(receiveBatchSize: Int, concurrency: Int, retry: StorageRetryConfig, http: StorageHttpConfig): Long
def minVisibilityTimeoutSeconds(receiveBatchSize: Int, concurrency: Int, retry: StorageRetryConfig, http: StorageHttpConfig): Long
def checkVisibilityTimeout(queue: EmbeddingQueueConfig, worker: EmbeddingWorkerConfig, retry: StorageRetryConfig, http: StorageHttpConfig): R[Unit]
```

FORMULA (exact, all in Long arithmetic):
```
parallel = min(embeddingWorker.concurrency, embeddingQueue.receiveBatchSize)
rounds   = ceil(receiveBatchSize / parallel)
perChain = retry.maxAttempts * http.apiCallTimeoutMs + (retry.maxAttempts - 1) * retry.maxDelayMs
worst    = rounds * perChain
rule:    visibilityTimeoutSeconds * 1000 > worst      (strict)
minimum: floor(worst / 1000) + 1
```
The field names are the real ones (`StorageRetryConfig.maxAttempts`, `maxDelayMs`; `StorageHttpConfig.apiCallTimeoutMs`), so no substitution was needed.

Why it is shaped this way:
- One difference from the work order's wording: the backoff is multiplied by `rounds`, not added once. Each wave of parallel messages can go through its own full retry chain, so adding the backoff once would understate the bound.
- `storage/common/Retry.scala` caps each jittered delay at `maxDelayMs`, so `(maxAttempts - 1) * maxDelayMs` bounds the backoff of one chain.
- `retry.maxElapsedMs` is deliberately left out. The retrier checks it only before sleeping, so an attempt that starts just inside the budget can still run a full `apiCallTimeoutMs`.
- With every field at its maximum the bound is 10 * (10 * 300000 + 9 * 30000) = 32,700,000 ms. That is below the 43,200 s visibility cap, so every in-range configuration can satisfy the rule (a test checks this).

Error behaviour:
- A violation is one ConfigError at `embeddingQueue.visibilityTimeoutSeconds`. The message names the worst-case time and the minimum, for example "...worst-case batch processing time 58520 ms (...); minimum visibilityTimeoutSeconds is 59".
- The rule is skipped while any participating section (embeddingQueue, embeddingWorker, or anything under storageRuntime) has its own errors.
- If a config built in code has a participating value out of range, `checkVisibilityTimeout` returns an error at that field's path instead of crashing. `worstCaseBatchMs` called directly throws IllegalArgumentException.

COMMANDS RUN:
1. `sbt -batch "core/scalafmt" "core/Test/scalafmt" "core/testOnly scholarchain.core.config.*"`: exit 0. ConfigSuite 25, StorageConfigSuite 34, EmbeddingConfigSuite 31; "Passed: Total 90, Failed 0".
2. `sbt -batch check` (first run): exit 1. core2_13 Test/compile failed with "EmbeddingConfigSuite.scala:528:28: The outer reference in this type test cannot be checked at run time." I fixed it by moving `Knobs` to the companion object.
3. `sbt -batch "core/Test/scalafmt" "core2_13/testOnly scholarchain.core.config.EmbeddingConfigSuite" "core/testOnly scholarchain.core.config.EmbeddingConfigSuite"`: "Passed: Total 31, Failed 0" on both.
4. `sbt -batch check` (final): exit 1. Full log at /tmp/claude-1000/-home-daniel-Projects-ScholarChain/b019f08f-86f8-496e-84d0-7afb2cf23967/scratchpad/check-r02.log. No sbt server was started (I never used the Edit tool, so the format hook did not run), and pgrep shows no sbt process afterwards.

TEST RESULTS (final `sbt -batch check`, ANSI codes stripped):
```
Test run scholarchain.core.config.EmbeddingConfigSuite finished: 0 failed, 0 ignored, 31 total   (core)
Test run scholarchain.core.config.EmbeddingConfigSuite finished: 0 failed, 0 ignored, 31 total   (core2_13)
[info] Passed: Total 252, Failed 0, Errors 0, Passed 252
[info] Passed: Total 252, Failed 0, Errors 0, Passed 252
[error] Failed: Total 84, Failed 56, Errors 0, Passed 26, Skipped 2
[error] Failed tests:
[error] 	scholarchain.rag.context.SemanticContextSuite
[error] 	scholarchain.rag.ingest.BoundedIngestionSuite
[error] 	scholarchain.rag.embedding.EmbeddingPipelineSuite
[error] 	scholarchain.rag.embedding.BedrockEmbedderSuite
[error] 	scholarchain.rag.ingest.ThroughputSuite
[error] 	scholarchain.rag.embedding.TitanV2CodecSuite
[error] 	scholarchain.rag.units.SemanticUnitsSuite
[error] 	scholarchain.rag.context.RetrievalSmokeSuite
[error] 	scholarchain.rag.units.ChunkingSuite
[error] 	scholarchain.rag.embedding.EmbeddingModelVersionSuite
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130
[info] Passed: Total 242, Failed 0, Errors 0, Passed 242, Ignored 2
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 119, Failed 0, Errors 0, Passed 119
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[error] (rag / Test / test) sbt.TestsFailedException: Tests unsuccessful
[error] Total time: 523 s (0:08:43.0), completed Nov 2, 2026, 10:54:07 PM
```
- All 56 rag failures are the same IllegalStateException from loading rag-config-v1.yaml. 55 of them say "minimum visibilityTimeoutSeconds is 59". The other one is the `concurrency: 4` → `concurrency: 1` edit in EmbeddingPipelineSuite's maxDurationMs test, which says "is 147".
- Format and compile steps passed. markTestRun did not run, so `.claude/.last-test-run` was not updated.

VALIDATION RESULTS (new contract tests in EmbeddingConfigSuite):
- Strict edge on the example: worst 960000 ms. 960 is rejected with "960000 ms" and "minimum visibilityTimeoutSeconds is 961" in the message; 961 loads; 1 is rejected with a single error.
- Each participating field moves the bound. Every case checks the computed worst, rejects worst/1000 and accepts worst/1000 + 1:
  - receiveBatchSize 8, 3 and 1: 640000, 320000 (the min(concurrency, batch) clamp) and 320000
  - concurrency 1, 5, 10 and 64: 3200000, 640000, 320000 and 320000
  - maxAttempts 1, 2 and 10: 180000, 375000 and 1935000
  - maxDelayMs 10000 and 30000: 1020000 and 1260000
  - apiCallTimeoutMs 30000 and 300000: 510000 and 4560000
- A bound that is not a whole second rounds the minimum up: maxDelayMs 5001 gives 960012 ms, so 960 is rejected and 961 accepted.
- Fields outside the formula leave the bound unchanged: baseDelayMs, maxElapsedMs (1 and 300000), apiCallAttemptTimeoutMs, socketTimeoutMs, receiveWaitTimeSeconds, maxReceiveCount, maxMessages, maxDurationMs.
- All participating fields at their maxima: 32,700,000 ms; 32700 is rejected and 32701 accepted.
- Section readers alone do not apply the rule; the public `checkVisibilityTimeout` does (961 passes, 960 and 1 fail).
- Programmatic out-of-range inputs give errors at their own paths; `worstCaseBatchMs` throws IllegalArgumentException.
- Skip on section error: with visibility 1, an error in queue maxReceiveCount, worker maxMessages, retry maxElapsedMs, http maxConnections or metrics.rankingDepth is reported alone. So is an out-of-range concurrency (0) or maxAttempts (11).
- A visibility violation and a long-poll violation are reported together, in that order: receiveWaitTimeSeconds, then visibilityTimeoutSeconds.
- The existing long-poll, URL, missing-key and range tests are unchanged and pass.

FIXTURES LOADED THROUGH ScholarChainConfig.from (from a grep of modules/ and tests/):
1. modules/core/src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml (core): worst 3 * (5 * 60000 + 4 * 5000) = 960000. Now visibility 1200, so it passes.
2. /home/daniel/Projects/ScholarChain/modules/storage/src/test/resources/scholarchain/storage/storage-config-v1.yaml: batch 5 and concurrency 13 give 1 round; 3 * 9700 + 2 * 80 = 29260 ms, so the minimum is 30. It has 45, which passes, and no change is needed.
   - Caveat for storage-engineer: StorageComponentsSuite:418 builds `cfg.copy(embeddingWorker = ...concurrency = 2)`. That gives 3 rounds, 87780 ms, minimum 88. It is not re-validated today. If storage re-applies `checkVisibilityTimeout` in StorageComponents, that test also needs `visibilityTimeoutSeconds >= 88` in its copy.
3. /home/daniel/Projects/ScholarChain/modules/rag/src/test/resources/scholarchain/rag/rag-config-v1.yaml: FAILS. Batch 5 and concurrency 4 give 2 rounds, 2 * 29260 = 58520 ms, minimum 59. Also, EmbeddingPipelineSuite's "embeddingWorker.maxDurationMs" test edits the text to `concurrency: 1`, which gives 5 rounds, 146300 ms, minimum 147. No other rag text edit touches a participating field. Minimal change:
   ```yaml
   embeddingQueue:
     ...
     visibilityTimeoutSeconds: 147   # was 45; >= 147 needed for the concurrency-1 test, >= 59 for the base fixture
   ```
4. modules/rag/src/test/scala/scholarchain/rag/integration/AwsSuites.scala loads the environment's config file at runtime (opt-in AWS). That deployment config must satisfy the rule; no committed file is involved.
5. Entity-resolution's ConfigLoader uses (er-local.yaml) read only EntityResolutionConfig, so they are unaffected.

CONTRACT CHANGES AND AFFECTED CONSUMERS:
- New cross-section rule within scholarchain-config-v1. The schema version is unchanged and no config keys were added; precedence is unchanged (explicit path, then SCHOLARCHAIN_CONFIG_FILE, then env placeholders, no defaults).
- storage: can call `EmbeddingQueueConfig.checkVisibilityTimeout(cfg.embeddingQueue, cfg.embeddingWorker, cfg.storageRuntime.retry, cfg.storageRuntime.http)` in StorageComponents (see the caveat above).
- rag: its fixture must change (see above).
- hadoop, entity-resolution and spark are unaffected; their suites passed.

ASSUMPTIONS:
- Each message is modelled as one retried call chain bounded by `storageRuntime.http.apiCallTimeoutMs`, as the work order specified. The worker actually makes several calls per message (S3 get, DynamoDB checks, the embed call, vector put, completion put, delete), and the Bedrock call may use rag's own client and timeouts. So the rule rules out the reviewed failure mode but is not a full upper bound on per-message time. A stricter bound would need a per-message call count or a separate embedder timeout, which means new config keys; the work order did not allow that.
- The rule is skipped when any part of storageRuntime has errors (for example metrics.rankingDepth), not only retry or http. This matches how checkLongPoll gates on the whole storageRuntime section.

RISKS:
- `sbt check` stays red until rag-engineer changes rag-config-v1.yaml.
- Deployment config files need visibility timeouts that grow with retries and timeouts; the example now uses 1200 s. A long visibility timeout delays redelivery after a worker crash. The review's heartbeat suggestion (extending visibility while a batch is in flight) is storage-engineer's call and is not covered here.

MANUAL ACTION REQUIRED: none beyond routing. No sbt process is left running.

BLOCKED-ON OWNER: rag-engineer
BLOCKED-ON EVIDENCE: The final `sbt -batch check` fails only in rag/Test: 56 tests in 10 suites, each with "ConfigError(embeddingQueue.visibilityTimeoutSeconds, ... worst-case batch processing time 58520 ms ...; minimum visibilityTimeoutSeconds is 59)", plus one with minimum 147. Fix: in /home/daniel/Projects/ScholarChain/modules/rag/src/test/resources/scholarchain/rag/rag-config-v1.yaml, change `visibilityTimeoutSeconds: 45` to `visibilityTimeoutSeconds: 147` or more. This fits step 4 of repair-02 ("fixture fallout").

NEXT GATE: rag-engineer fixture change (and the optional storage re-application), then contract tests, sbt check, code review, human ratification
