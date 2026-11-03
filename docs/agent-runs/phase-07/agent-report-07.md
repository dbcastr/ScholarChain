# Phase 07 agent report 07 (domain-engineer, repair loop 02a), verbatim

STATUS: BLOCKED-ON
OWNER: domain-engineer
WORK ORDER: Phase 7 repair loop 02a. Add the required `storageRuntime.http` configuration contract (AWS SDK Apache HTTP client pool and timeouts) to `StorageRuntimeConfig`, update the example config, add feature tests, and list every consumer outside `modules/core/**` that breaks.

The core contract is in place and core tests pass on Scala 3 and 2.13. `sbt check` still fails, and only for the expected reason: the storage-owned YAML fixture has no `storageRuntime.http` section yet, and I'm not allowed to edit it. Everything compiles. No sbt JVM is left running.

FILES CREATED: none. Both files below were already untracked from the earlier Phase 7 change, so git shows them as `??`.

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/core/src/main/scala/scholarchain/core/config/StorageRuntimeConfig.scala
  - New `final case class StorageHttpConfig(maxConnections: Int, connectionTimeoutMs: Int, socketTimeoutMs: Int, connectionAcquisitionTimeoutMs: Int, connectionTimeToLiveMs: Long, apiCallTimeoutMs: Int, apiCallAttemptTimeoutMs: Int)`.
  - Its companion `StorageHttpConfig.from(doc)` defines the cap constants `MaxConnections=200`, `MaxConnectionTimeoutMs=30000`, `MaxSocketTimeoutMs=300000`, `MaxConnectionAcquisitionTimeoutMs=60000`, `MaxConnectionTimeToLiveMs=3600000L` and `MaxApiCallTimeoutMs=300000`.
  - `StorageRuntimeConfig` gains a last field, `http: StorageHttpConfig`, read by `StorageRuntimeConfig.from`.
- /home/daniel/Projects/ScholarChain/modules/core/src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml: new `storageRuntime.http` block. Values: maxConnections 50, connectionTimeoutMs 2000, socketTimeoutMs 30000, connectionAcquisitionTimeoutMs 10000, connectionTimeToLiveMs 600000, apiCallTimeoutMs 60000, apiCallAttemptTimeoutMs 20000.
- /home/daniel/Projects/ScholarChain/modules/core/src/test/scala/scholarchain/core/config/StorageConfigSuite.scala:
  - The full-example test now expects the `http` value.
  - 10 new `storageRuntime.http` tests:
    - the full example parses
    - one range test per key, checking just inside and just outside both bounds, plus a non-integer value for some keys and a missing key
    - an `apiCallTimeoutMs` value just below the attempt timeout is reported at `storageRuntime.http.apiCallAttemptTimeoutMs`
    - an attempt timeout of 60001 fails with exactly one ordering error, and an attempt timeout equal to the call timeout is accepted
    - removing the whole section produces 7 "required key is missing" errors, one per key, from `StorageHttpConfig.from`, `StorageRuntimeConfig.from` and `ScholarChainConfig.from`
    - each key removed alone is reported at its own path

COMMANDS RUN:
- grep over `modules/**` and `tests/**` for `StorageRuntimeConfig(`, `StorageRetryConfig(` and `storageRuntime`, done before the change.
- `sbt --client shutdown`: "no sbt server is running", and no sbt JVM remained.
- `sbt -batch core/scalafmtAll check`, one process. The edits were made with Bash, so the format hook did not run; I formatted only the core project. Exit 1.

TEST RESULTS (exact final lines of `sbt check`):
```
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[info] Passed: Total 117, Failed 0, Errors 0, Passed 117
[error] (storage / Test / test) sbt.TestsFailedException: Tests unsuccessful
[error] Total time: 397 s (0:06:37.0), completed Oct 28, 2026, 8:03:47 PM
```
- Core: `StorageConfigSuite` 0 failed of 34 and `ConfigSuite` 0 failed of 25, on both Scala builds.
- Storage: `Failed: Total 156, Failed 1, Errors 0, Passed 155, Ignored 1`. The one failure is:
```
==> X scholarchain.storage.StorageComponentsSuite.initializationError 0.003s java.lang.IllegalStateException: ConfigError(storageRuntime.http.maxConnections,required key is missing); ConfigError(storageRuntime.http.connectionTimeoutMs,required key is missing); ConfigError(storageRuntime.http.socketTimeoutMs,required key is missing); ConfigError(storageRuntime.http.connectionAcquisitionTimeoutMs,required key is missing); ConfigError(storageRuntime.http.connectionTimeToLiveMs,required key is missing); ConfigError(storageRuntime.http.apiCallTimeoutMs,required key is missing); ConfigError(storageRuntime.http.apiCallAttemptTimeoutMs,required key is missing)
```
- Every other suite that ran passed, including the hadoop, spark and adversarial suites. Because `check` failed, `markTestRun` did not run.

VALIDATION RESULTS:
- Each new file still starts with `package scholarchain.core.config`.
- Each new YAML key appears exactly once in the example, which the range tests require.

CONTRACT CHANGES AND AFFECTED CONSUMERS:
- New config contract `storageRuntime.http`. All seven keys are required; none has a default.
  - maxConnections: Int, 1..200
  - connectionTimeoutMs: Int, 1..30000
  - socketTimeoutMs: Int, 1..300000
  - connectionAcquisitionTimeoutMs: Int, 1..60000
  - connectionTimeToLiveMs: Long, 1..3600000
  - apiCallTimeoutMs: Int, 1..300000
  - apiCallAttemptTimeoutMs: Int, 1..300000 and also no more than apiCallTimeoutMs. A violation is reported at `storageRuntime.http.apiCallAttemptTimeoutMs` with the message "apiCallAttemptTimeoutMs must be <= apiCallTimeoutMs". The ordering rule is checked only after all range checks pass, the same way `retry` does it.
- The bounds are the same as the hard caps storage-engineer already has in `HttpClientBounds` (modules/storage/src/main/scala/scholarchain/storage/aws/AwsClients.scala), so `HttpClientBounds.of` will accept every value core accepts.
- Config schema version: unchanged (`scholarchain-config-v1`); this adds required keys inside it.
- Consumer scan (grep done before the change):
  - Nothing outside core calls `StorageRuntimeConfig(` or `StorageRetryConfig(` with positional arguments. Storage uses only `.copy(loadMaxRecords = 10)` (StorageComponentsSuite.scala:260) and field reads (StorageComponents.scala:70,117,131,132,142,155; StorageComponentsSuite.scala:90). `http` is added as the last field, so all of these still compile. No compile breaks.
  - `tests/**`, `modules/rag` and `modules/services` have no references.
  - The one break is at runtime: /home/daniel/Projects/ScholarChain/modules/storage/src/test/resources/scholarchain/storage/storage-config-v1.yaml has no `http` section, so loading it now fails.

ASSUMPTIONS:
- The attempt timeout gets its own range check (1..300000) as well as the ordering rule, so a value over 300000 gets a range error rather than an ordering error.
- Unknown keys under `http` are not rejected, matching the `retry` section; only the dynamodb tables mapping uses `noExtraKeys`.

RISKS:
- Every configuration file without `storageRuntime.http` now fails to load, by design. Today that is only the storage fixture.
- Example values (50 connections, 60 s call budget, 20 s per attempt) are placeholders and need real tuning per environment.

MANUAL ACTION REQUIRED: none from the human. Storage-engineer needs to act (below).

BLOCKED-ON OWNER: storage-engineer

BLOCKED-ON EVIDENCE:
1. Required edit, /home/daniel/Projects/ScholarChain/modules/storage/src/test/resources/scholarchain/storage/storage-config-v1.yaml: insert directly after line 62 (`    rankingDepth: 2`, inside `storageRuntime:`) a block that satisfies the bounds above. For example:
```
  http:
    maxConnections: 4
    connectionTimeoutMs: 1000
    socketTimeoutMs: 5000
    connectionAcquisitionTimeoutMs: 1000
    connectionTimeToLiveMs: 60000
    apiCallTimeoutMs: 10000
    apiCallAttemptTimeoutMs: 5000
```
   This alone clears the `StorageComponentsSuite.initializationError`.
2. Recommended follow-up, not needed to compile: in modules/storage/src/main/scala/scholarchain/storage/aws/AwsClients.scala, build `HttpClientBounds` from `config.storageRuntime.http` (`HttpClientBounds.of(h.maxConnections, h.connectionTimeoutMs, h.socketTimeoutMs, h.connectionAcquisitionTimeoutMs, h.connectionTimeToLiveMs, h.apiCallTimeoutMs, h.apiCallAttemptTimeoutMs)`). Then update its doc comment (lines 23-25), which still says core has no HTTP-client contract, and add a storage test that the fixture values reach the client bounds.
3. After that, rerun `sbt check`. No further core change is expected.

NEXT GATE: storage-engineer repairs the fixture and wires the bounds, then `sbt check`, code review and human ratification.
