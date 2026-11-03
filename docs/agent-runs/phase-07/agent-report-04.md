# Phase 07 agent report 04 (build-engineer, repair loop 02), verbatim

STATUS: COMPLETE
OWNER: build-engineer
WORK ORDER: Phase 7 repair loop 02. Add AWS SDK for Java v2 (BOM line, s3, dynamodb, s3vectors, neptunedata, one sync HTTP client, async clients excluded) to `storage`; keep the runtime policy (AWS SDK allowed on runtime classpaths, Hadoop/Spark still forbidden) and verify the services jar; exclude the munit tag `AwsIntegration` from `sbt check` and add a separate forked `storageIntegration` alias; decide on sso/ssooidc (Test) and DynamoDBLocal (Test).

The SDK is in and `sbt check` passes, but only on the second run. The first run failed because an extra sbt server, started by the formatter hook after my edits, used up RAM and swap (details under TEST RESULTS and RISKS).

FILES CREATED: none

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/project/Versions.scala: new ledger entry `awsSdk = "2.57.6"`, with how it was confirmed.
- /home/daniel/Projects/ScholarChain/project/BuildPolicy.scala: `awsSdk` added to `checkLedger`. New rules:
  - `approvedAwsHttpClient = "apache-client"` and the list of forbidden SDK clients (`netty-nio-client`, `apache5-client`, `url-connection-client`, `aws-crt-client`).
  - `testOnlyLibraries` (sso, ssooidc must be Test scope, checked in `checkDependencies`).
  - `checkRuntimeClasspaths`, run on the storage Runtime, storage Test, rag Runtime and services Runtime classpaths. It requires every `software.amazon.awssdk` module to equal `Versions.awsSdk`, requires apache-client and no other SDK HTTP client, and refuses `io.netty`, AWS SDK v1 (`com.amazonaws`) and Hadoop/Spark.
  - `inspectServicesJar`, used by `verifyServicesJar`.
- /home/daniel/Projects/ScholarChain/build.sbt:
  - Environment-input header updated.
  - `awsSdkModule` helper that puts the four HTTP-client exclusions on every SDK dependency; they travel with storage to rag and services.
  - Storage dependencies added.
  - `Test / testOptions += --exclude-tags=AwsIntegration`.
  - New `awsIntegration` configuration (extends Test). Settings are inside `inConfig`: `--include-tags=AwsIntegration`, `fork := true`, `-Xmx512m`, `envVars` built only from the four `SCHOLARCHAIN_STORAGE_IT*` names when the task runs, and `forkOptions` re-scoped to this configuration.
  - Merge rule: `filterDistinctLines` for `software/amazon/awssdk/**/execution.interceptors`.
  - New task `services/verifyServicesJar`; `dockerLocal` now builds through it.
  - `checkBuildPolicy` calls `checkRuntimeClasspaths`.
  - New alias `storageIntegration` = `storage/AwsIntegration/test`.

COMMANDS RUN:
- Maven Central checks with curl (POMs downloaded to the scratchpad only):
  - `bom/maven-metadata.xml` and `s3vectors/maven-metadata.xml`: both show `<release>2.57.6</release>`, lastUpdated 20261028.
  - The 2.57.6 BOM lists s3, dynamodb, s3vectors, neptunedata, apache-client, url-connection-client, sso and ssooidc.
  - All their 2.57.6 jars return HTTP 200.
  - The `services-2.57.6.pom` parent declares `apache5-client` and `netty-nio-client` at runtime scope, which is why both are excluded.
  - s3vectors versions start at 2.32.0.
  - The DynamoDBLocal 2.6.1 POM was inspected.
- `jar tf` on the lm-coursier 2.1.13 jar that sbt 1.12.15 uses: no BOM support.
- `sbt -batch scalafmtSbt checkBuildPolicy services/verifyServicesJar`: verify failed because my first inspector demanded `execution.interceptors` files. The 2.57.6 jars contain none, and no `codegen-resources/` either (checked with `jar tf` on every SDK jar). I fixed the inspector and removed a dead codegen-resources merge rule.
- `sbt -batch scalafmtSbt reload checkBuildPolicy services/verifyServicesJar "show services/Runtime/managedClasspath"`: OK.
- `sbt -batch storageIntegration 'set storage/libraryDependencies ++= Seq(<netty-nio-client>, <sso at Compile>)' checkBuildPolicy`: a deliberate in-session mutation, not saved. Shown under VALIDATION RESULTS.
- `sbt -batch "show storage/AwsIntegration/..." ...` and `inspect storage/AwsIntegration/forkOptions`: this found a real bug. Assigned outside `inConfig`, `forkOptions` read the project-level `storage / envVars` and `storage / javaOptions`, so the variables would not have reached the forked JVM. Fixed. Afterwards `inspect` shows `storage / AwsIntegration / envVars` and `storage / AwsIntegration / javaOptions`, and `show` gives `ForkOptions(..., Vector(-Xmx512m), false, Map(), Some(true))`.
- `sbt -batch scalafmtSbt reload ... storageIntegration`: OK.
- `sbt -batch check` (run 1): FAILED, see below.
- `sbt --client shutdown`: stopped the hook-started server (PID 721910).
- `sbt -batch Test/compile check services/verifyServicesJar` (run 2): exit 0.
- A python zip comparison: all 11 non-class, non-META-INF resources of the runtime SDK and httpcomponents jars are present in the services jar, and no sso classes are in it.
- Not run: `storageIntegration` with `SCHOLARCHAIN_STORAGE_IT=1` (incomplete profile, to show the loud failure). The permission classifier denied it and I did not retry. Nothing was run with credentials and nothing contacted AWS.

TEST RESULTS:
- `sbt check` run 1: FAILED (exit 1, 2939 s). Three Hadoop LocalJobRunner tests in adversarialTests timed out:
  - `AdversarialPipelineSuite` "scale: output is byte-identical..." (1053 s against 900 s)
  - `ScaleAdversarialSuite` "pair expansion is lazy..." (551 s against 30 s)
  - `ScannerSyncAdversarialSuite` "generated files..." (271 s against 30 s)
  - Cause: the format-scala.sh PostToolUse hook runs `sbt --client scalafmtOnly` on each `.scala` edit (no scalafmt CLI is installed), so my edits to project/*.scala started an sbt server. It held 1.4 GB next to the check JVMs. Swap was at 2047/2048 MB and memory PSI over 300 s was some=79, full=72. After I shut the server down, the same tree passed unchanged.
- `sbt check` run 2: PASSED. Exact final lines:
```
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[success] Total time: 408 s (0:06:48.0), completed Oct 28, 2026, 6:31:39 PM
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[success] Total time: 0 s, completed Oct 28, 2026, 6:31:39 PM
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Oct 28, 2026, 6:31:39 PM
```
  - Run 2 also printed `checkBuildPolicy: OK (13 projects; ...)`.
  - Other summaries: core and core2_13 211/211 each; storage `Passed: Total 109, Failed 0, Errors 0, Passed 109, Ignored 1`; then 130, 101 and 96 passed.
- Integration suite excluded from check (run 2 log): `Test run scholarchain.storage.integration.AwsStorageIntegrationSuite finished: 0 failed, 1 ignored, 0 total`. Its 2 tests did not run. `IntegrationGateSuite` (untagged, offline) still runs: 4 total.
- `storageIntegration` with all four variables unset (checked by name): only the 2 tagged tests are selected, and both are skipped by the suite's `assume`:
```
==> s ...AwsStorageIntegrationSuite.S3 put-if-absent against the real service is idempotent and refuses overwrite skipped
==> s ...AwsStorageIntegrationSuite.DynamoDB conditional put against the real service: Created, then Unchanged skipped
[info] Passed: Total 2, Failed 0, Errors 0, Passed 0, Skipped 2, Ignored 9
```
  (The 9 ignored are suites with no tagged tests.)

VALIDATION RESULTS:
- Services jar (fresh build, final merge strategy, jar hash a484cb4285ec41e8f6aad88bd38326844b73c14f, 28.2 MB):
```
[info] verifyServicesJar: OK scholarchain-services-0.1.0.jar (15343 entries; org/apache/spark/=0, org/apache/hadoop/=0, netty/async=0, other SDK HTTP clients=0, codegen-resources/=0, execution.interceptors files kept=0, META-INF/services files kept=5)
```
  - `META-INF/services/software.amazon.awssdk.http.SdkHttpService` lists only `ApacheSdkHttpService`.
  - Every service jar's `SdkWarmUpProvider` file is merged with filterDistinctLines ("4 file(s) merged using strategy 'FilterDistinctLines'"), and the inspector confirms every line from the runtime classpath is still there.
  - SDK 2.57.6 ships no `execution.interceptors` or `codegen-resources` files. The interceptor merge rule stays as a guard, and nothing the SDK needs is dropped.
- The policy rejects regressions. With the mutation, `checkBuildPolicy` failed with 49 violations, for example:
  - `services resolves software.amazon.awssdk:netty-nio-client:2.57.6; the only AWS SDK HTTP client allowed is apache-client`
  - `services resolves software.amazon.awssdk:apache5-client:2.57.6 ...`
  - `services resolves io.netty:netty-codec-http:4.1.138.Final; Netty must not reach runtime classpaths`
  - `storage: software.amazon.awssdk:sso:2.57.6 is for the opt-in integration suite and must be Test scope, found 'compile'`
- The rule against Hadoop/Spark on runtime classpaths (`checkBundledClasspaths`, `checkGraph`, and now `checkRuntimeClasspaths`) still passes.

COORDINATES AND VERSIONS ADDED:
- `storage`, Compile scope: `software.amazon.awssdk:s3:2.57.6`, `software.amazon.awssdk:dynamodb:2.57.6`, `software.amazon.awssdk:s3vectors:2.57.6`, `software.amazon.awssdk:neptunedata:2.57.6`, `software.amazon.awssdk:apache-client:2.57.6`.
- `storage`, Test scope: `software.amazon.awssdk:sso:2.57.6`, `software.amazon.awssdk:ssooidc:2.57.6`.
- Excluded on every one of them: `software.amazon.awssdk:{apache5-client, aws-crt-client, netty-nio-client, url-connection-client}`.
- BOM: `software.amazon.awssdk:bom:2.57.6` is recorded as the ledger release line, but it is not declared as a dependency. sbt 1.12's lm-coursier cannot import Maven BOMs, so a pom-only entry would do nothing. `checkRuntimeClasspaths` enforces what the BOM guarantees instead: every SDK module resolves to 2.57.6.
- Third-party jars that arrive transitively on the services runtime classpath: httpclient 4.5.13, httpcore 4.4.16, commons-codec 1.17.1, commons-logging 1.2, reactive-streams 1.0.4, plus `crt-core` 2.57.6 (a small interface jar, not the native aws-crt).
- HTTP client choice: apache-client. It gives a bounded, configurable connection pool (max connections, acquisition timeout, connection TTL, idle reaper) for long-running concurrent Fargate services. url-connection-client can't configure pool size or TTL; it relies on JDK `http.maxConnections` keep-alive. apache-client and its jars add 1.62 MB to a 28.2 MB jar.
- sso/ssooidc (Test only): ProfileCredentialsProvider loads them reflectively for IAM Identity Center profiles, which `SCHOLARCHAIN_STORAGE_IT_PROFILE` will usually be. Deployed services use their ECS task role, and the policy keeps both modules out of every non-Test scope. Confirmed absent from the services jar.
- DynamoDBLocal: declined.
  - 2.6.1 (latest, July 2025) depends on sqlite4java native artifacts (`.so`/`.dll`/`.dylib` types). Those must be extracted and set through `sqlite4java.library.path` in a forked JVM.
  - It pulls AWS SDK v1 (`aws-java-sdk-core`, `aws-java-sdk-dynamodb`) plus SDK v2 cognito, pinpoint, dynamodb-enhanced and url-connection-client onto the Test classpath. That would break the one-HTTP-client and SDK-alignment rules.
  - The main jar alone is 9.7 MB, and it would add another in-process or forked server to a `check` that already runs out of memory on this 7 GB machine.
  - Its license is the "DynamoDB Local License Agreement", not an OSI license, which would need human review.
  - storage-engineer should keep using fakes plus the opt-in suite.

VERSION LEDGER: scala 3.3.8; scala213 2.13.17; javaRelease 17; hadoop 3.4.2 (Provided); spark 4.1.1 (Provided); upickle 4.4.3; slf4j 2.0.17; logback 1.5.38 (Runtime); slf4jHadoop 1.7.36 (Test); **awsSdk 2.57.6 (new)**; munit 1.3.6 (Test); scalafmt 3.11.5; sbt 1.12.15; plugins sbt-scalafmt 2.6.2, sbt-assembly 2.5.0, sbt-projectmatrix 0.11.0; javaRuntimeImage eclipse-temurin:17.0.20.1_1-jre-noble@sha256:07fa0356…c537dd.

MODULE DEPENDENCY GRAPH (unchanged): core (+core2_13) <- hadoop, entityResolution, storage; core2_13 <- sparkAnalytics; storage <- rag; storage and rag <- services. tests/* depend on modules with test->compile only. The only new dependencies are external (AWS SDK in storage). The SDK reaches rag and services through storage by design. No Hadoop or Spark on any runtime classpath.

ENVIRONMENT INPUTS: `sbt check` reads none. Only `storageIntegration` reads `SCHOLARCHAIN_STORAGE_IT`, `SCHOLARCHAIN_STORAGE_IT_PROFILE`, `SCHOLARCHAIN_STORAGE_IT_REGION` and `SCHOLARCHAIN_STORAGE_IT_BUCKET` when it runs, and forwards only the ones that are set to its forked JVM. Other inputs: `git` and `docker` on PATH (dockerLocal).

ASSUMPTIONS:
- 2.57.6 is the right pin even though it was published the same day (2026-10-28), because the work order asked for the most current confirmable 2.x.
- The orchestrator's two options were url-connection-client and apache-client. I stayed within them even though the SDK's own default in 2.57 is apache5-client.

RISKS:
- Apache HttpClient 4.x is in maintenance mode and the SDK now defaults to apache5-client. Switching means changing `approvedAwsHttpClient`, the exclusion set and the inspector's expected provider; that needs a work order.
- commons-logging 1.2 is not bridged to SLF4J, so HttpClient's own logging goes to JUL. A Runtime-scope `jcl-over-slf4j` on services could fix that later.
- A forked JVM inherits sbt's whole process environment; sbt cannot clear it. The build forwards only the four names, and storage-engineer's adapters should use the explicit profile and Region, not the default credential chain.
- `sbt check` is close to the memory limit: three forked `-Xmx2g` test JVMs plus the sbt driver. Any second sbt JVM, including the server that format-scala.sh starts on `.scala` edits, can turn the Hadoop timing tests into timeouts. Agents should run `sbt --client shutdown` before `check`, or the hook could be changed (factory-engineer). A `concurrentRestrictions` limit on forked tests could also be added later (build-engineer).
- `IntegrationGateSuite` "without SDK adapters an enabled run fails loudly" expects the text "BLOCKED-ON build-engineer". storage-engineer must update it when writing the real `AwsPorts`.

MANUAL ACTION REQUIRED:
- Human: confirm the same-day SDK pin and the apache-client choice (versus apache5-client) at ratification.
- Optionally run `storageIntegration` yourself with credentials once Terraform resources exist; agents must not.

BLOCKED-ON OWNER: none. Route the next step to storage-engineer (fresh rerun to write the SDK adapters). The format-hook memory interplay is noted for factory-engineer, but nothing blocks on it.
BLOCKED-ON EVIDENCE: none.
NEXT GATE: sbt check and code review, then human ratification. No commit was made, and no sbt process is left running: I shut down the hook-started server, and the batch runs exited.
