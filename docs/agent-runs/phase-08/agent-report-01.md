# Phase 08 agent report 01 (build-engineer, prerequisite: SQS and Bedrock Runtime SDK modules), verbatim

STATUS: COMPLETE
OWNER: build-engineer
WORK ORDER: Phase 08 step 1 (docs/agent-runs/phase-08/prompt.md, "Orchestrator sequencing"). Add AWS SDK v2 `sqs` to storage and `bedrockruntime` to rag, both Compile scope. Use `awsSdkModule`, the pinned `Versions.awsSdk`, and the one approved HTTP client. Update BuildPolicy so `checkBuildPolicy` accepts exactly these additions. Job jars stay SDK-free and `verifyServicesJar` keeps passing. No other dependency, version value, or module edge changes.

FILES CREATED: none

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/build.sbt
  - storage: added `awsSdkModule("sqs")`.
  - rag: added `awsSdkModule("bedrockruntime")`, plus `awsSdkModule("sso") % Test` and `awsSdkModule("ssooidc") % Test`.
  - checkBuildPolicy: now also checks the resolved `rag/Test` classpath, and runs two new checks, `checkAwsSdkDeclarations` and `checkJobJarAwsSdk`.
- /home/daniel/Projects/ScholarChain/project/BuildPolicy.scala
  - New `allowedAwsSdkModules`: the exact SDK modules each project may declare, with their scope.
    - storage: s3, dynamodb, s3vectors, neptunedata, sqs, apache-client (compile); sso, ssooidc (test).
    - rag: bedrockruntime (compile); sso, ssooidc (test).
    - Every other project: none.
  - New `checkAwsSdkDeclarations`. It fails when a declared SDK module is not on the list, has the wrong scope, or is declared twice. It also fails when a listed entry is not declared, or when a declaration does not exclude all of `otherAwsHttpClients` (that is, it was not declared with `awsSdkModule`).
  - New `checkJobJarAwsSdk`: the hadoop, entityResolution and sparkAnalytics job jars may contain no software.amazon.awssdk module on their bundled classpaths.
  - `inspectJobJar` now counts `software/amazon/awssdk/` entries and fails if there are any.
  - The comment on `testOnlyLibraries` now mentions rag.
- /home/daniel/Projects/ScholarChain/project/Versions.scala: only the comment on the `awsSdk` entry changed (it lists sqs, bedrockruntime and the rag SSO modules, and points to the allowlist). No version value changed.

COMMANDS RUN (one sbt process at a time, never in parallel):
1. `sbt -batch scalafmtSbtCheck checkBuildPolicy "show storage/libraryDependencies" "show rag/libraryDependencies" "export services/Runtime/managedClasspath" "export rag/Test/managedClasspath" packageJobs services/verifyServicesJar`: FAILED at scalafmtSbtCheck because two comments in the project/*.scala files were not formatted.
2. `sbt -batch scalafmtSbt`: reformatted those 2 files. The change was comment line-wrapping only (I diffed it).
3. The same command as step 1: EXIT=0.
4. `sbt -batch check`: EXIT=0. It ran as a background task and I read the full log.

TEST RESULTS (`sbt -batch check`, observed output):
```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration env)
[info] Passed: Total 221, Failed 0, Errors 0, Passed 221
[info] Passed: Total 221, Failed 0, Errors 0, Passed 221
[info] Passed: Total 190, Failed 0, Errors 0, Passed 190, Ignored 1
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 119, Failed 0, Errors 0, Passed 119
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[success] Total time: 0 s, completed Nov 2, 2026, 7:53:53 PM
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 0 s, completed Nov 2, 2026, 7:53:53 PM
[exited with code 0]
```
- The whole check took 404 s. The log has 0 `[error]` lines.
- .claude/.last-test-run has mtime 2026-11-02 19:53:53.

VALIDATION RESULTS (from command 3, observed):
- checkBuildPolicy: OK, including the new AWS SDK allowlist check.
- Declared dependencies:
  - storage: s3, dynamodb, s3vectors, neptunedata, sqs, apache-client, all at 2.57.6; sso and ssooidc at 2.57.6:test.
  - rag: bedrockruntime 2.57.6; sso and ssooidc at 2.57.6:test.
- Resolved services Runtime classpath: every software.amazon.awssdk jar is 2.57.6, and the only HTTP client is apache-client with httpclient-4.5.13.
  - New transitive jars: sqs, bedrockruntime, aws-query-protocol, eventstream, http-auth-aws-eventstream.
  - No netty, apache5-client, url-connection-client, aws-crt-client, sso or ssooidc.
- rag/Test classpath: the same set plus sso and ssooidc.
- verifyJobJar (every job jar has software/amazon/awssdk/=0, spark=0, hadoop=0):
  - hadoop: OK, 5034 entries.
  - entityResolution: OK, 5010 entries.
  - sparkAnalytics: OK, 1204 entries.
- verifyServicesJar: OK, 17038 entries (spark=0, hadoop=0, netty/async=0, other SDK HTTP clients=0, META-INF/services files kept=5).
- Inside the services assembly jar (checked with Python zipfile): services/sqs 520 entries, services/bedrockruntime 1054, services/sso 0, services/ssooidc 0, io/netty 0.

VERSION LEDGER: no value changed. awsSdk=2.57.6, scala=3.3.8, scala213=2.13.17, hadoop=3.4.2, spark=4.1.1, upickle=4.4.3, slf4j=2.0.17, slf4jHadoop=1.7.36, logback=1.5.38, munit=1.3.6, scalafmt=3.11.5, sbt=1.12.15. Plugins: sbt-scalafmt 2.6.2, sbt-assembly 2.5.0, sbt-projectmatrix 0.11.0. The ledger file is still project/Versions.scala.

MODULE DEPENDENCY GRAPH: unchanged.
- core: none. core2_13 is the same module.
- hadoop, entityResolution, storage: core.
- sparkAnalytics: core2_13.
- rag: core, storage.
- services: core, storage, rag.
- contractTests, adversarialTests, integrationTests, endToEndTests: test->compile on core, hadoop, entityResolution, storage, rag, services.

ENVIRONMENT INPUTS: unchanged. The build still reads only the eight SCHOLARCHAIN_STORAGE_IT* variables, and only inside storageIntegration. No new variable was added.

ASSUMPTIONS:
- I added Test-scope sso/ssooidc to rag. The phase prompt requires an opt-in real-Bedrock smoke test, the existing integration setup uses named (SSO) profiles, and storage's Test-scope modules do not carry over to rag through dependsOn. Without them, ProfileCredentialsProvider cannot resolve sso_* profiles. The policy check keeps them Test-only, and they are absent from the image.
- "Accepts exactly these additions" means a closed per-project allowlist, enforced in both directions.

RISKS:
- Bedrock streaming is not available. Its streaming operations (for example InvokeModelWithResponseStream and ConverseStream) need an async client, but the Netty async client is excluded by policy. rag-engineer must use the synchronous calls (InvokeModel or Converse). Adding an async client would be a policy change routed to build-engineer.
- The build does not forward any environment variables to the rag smoke test. If rag-engineer's opt-in test needs a forked JVM with specific variables (like storageIntegration), that is a later build change. If the test reads sys.env directly inside `rag/test`, it must skip unless explicitly enabled, so `sbt check` stays AWS-free. code-reviewer should check this.
- The image grows by about 1,574 SDK entries; the services assembly jar is 31.3 MB.

MANUAL ACTION REQUIRED: none. Nothing is committed (the human commits after ratification).
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: sbt check and code review, then human ratification. After that, storage-engineer runs (Phase 08 step 2).
