# Phase 10 agent report 08: domain-engineer (review repair, repair-07 core part)

Archived verbatim by the orchestrator.

```text
STATUS: BLOCKED-ON
OWNER: domain-engineer
WORK ORDER: Phase 10 repair-07, core part. (1) Record the submitting principal on the query audit, with a schema-version decision. (2) Finding 4: a drain-vs-timeout config rule. (3) Finding 5: a per-service readiness cache TTL. (4) Finding 7: fix the contract text in the example YAML and in the Jobs.scala stale-attempt doc. I edited only modules/core/**.

All four items are done and tested. Core passes on both Scala versions: 361 tests each, up from 344. `sbt check` fails, as expected: rag main and the storage tests no longer compile against the new core contract, and services is blocked behind them. Those modules belong to storage-engineer, rag-engineer and service-engineer, so I left them alone. The exact failures are under BLOCKED-ON EVIDENCE.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/core/src/test/resources/scholarchain/core/wire/query-audit-v2.json
- /home/daniel/Projects/ScholarChain/modules/core/src/test/resources/scholarchain/core/wire/query-audit-v2-abstained.json
  - Both were derived by script from the committed v1 files. The only differences are the schemaVersion value, the "query-audit-v2" entry in schemaVersions, and `"principalId":"demo-client"` added right after queryId.

FILES MODIFIED (all under /home/daniel/Projects/ScholarChain/modules/core/):
- src/main/scala/scholarchain/core/model/Audit.scala
- src/main/scala/scholarchain/core/model/Jobs.scala (still untracked from earlier Phase 10 work)
- src/main/scala/scholarchain/core/config/ServicesRuntimeConfig.scala (untracked)
- src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml
- src/test/scala/scholarchain/core/Fixtures.scala
- src/test/scala/scholarchain/core/json/WireContractSuite.scala
- src/test/scala/scholarchain/core/validation/QueryAuditSuite.scala
- src/test/scala/scholarchain/core/config/ServicesRuntimeConfigSuite.scala (untracked)
- src/test/scala/scholarchain/core/model/JobContractSuite.scala (untracked)
- The committed v1 audit fixtures (query-audit-v1.json, query-audit-v1-abstained.json) are unchanged.

COMMANDS RUN:
All sbt commands went through `sbt --client` against one server. A server JVM was already running when I started (pid 1790021, started with --detach-stdio), and I used it. I shut it down at the end: `sbt --client shutdown` printed "[info] disconnected", and pgrep then printed "no sbt JVM running".
- `sbt --client "core/Test/compile; core2_13/Test/compile"`: [success].
- `sbt --client "core/test; core2_13/test"`: "Passed: Total 361, Failed 0" twice. Repeated after the test tightening below, with the same result.
- Mutation check: a Python script (`python3 -I`, kept in the scratchpad) disabled each new rule in turn, ran the relevant suites, then restored the file. `sha256sum -c` printed OK for all four mutated files.
  - All 15 mutations were killed: drain rule, terminal-write-reservation rule, readiness-cache rule, drainSeconds range, readinessCacheMs range, YAML comment losing a placeholder key, YAML comment losing the drain rule, v2 principal required, v1 principal forbidden, v2 reader requiring the key, v1 reader rejecting the key, v1 writer omitting the key, isRecordedFor validating the caller, checkForWrite refusing v1, isSuperseded requiring RUNNING.
  - The first pass had 2 survivors and I tightened those tests:
    - The YAML placeholder-sentence check now parses the exact list instead of matching a substring.
    - The v2 missing-key test now asserts the explicit message. upickle also rejects the missing key on its own.
- `sbt --client check`, first run: EXIT=1 at scalafmt ("3 files must be formatted" for core and core2_13). These were files I had edited with a script, so the format hook never ran on them. `sbt --client "core/scalafmtAll; core2_13/scalafmtAll"` reformatted 3 sources.
- `sbt --client check`, second run: EXIT=1. Exact tail:
  [info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
  [error] -- [E171] Type Error: .../modules/storage/src/test/scala/scholarchain/storage/ServicesStorageFixtures.scala:44:57
  [error] 44 |  private def instance(port: Int) = ServiceInstanceConfig(port, 16, 100, 8, 32, 2500, breaker, 2000)
  [error]    |missing argument for parameter readinessCacheMs of method apply in object ServiceInstanceConfig ...
  [error] -- [E007] Type Mismatch Error: .../modules/rag/src/main/scala/scholarchain/rag/workflow/CollaborationWorkflow.scala:663:6
  [error] 663 |      questionHash,
  [error]     |      Found:    (questionHash : String)
  [error]     |      Required: Option[String]
  ... (positional shift errors down to line 697)
  [error] 18 errors found
  [error] 20 errors found
  [error] (rag / Compile / compileIncremental) Compilation failed
  [error] (storage / Test / compileIncremental) Compilation failed
- `sbt --client "scalafmtSbtCheck; scalafmtCheckAll; core/test; core2_13/test; hadoop/test; entityResolution/test; sparkAnalytics/test"`: EXIT=0, "[success] elapsed time: 219 s". These are the modules that do not depend on storage or rag.
- One shell edit script was blocked by guard-dangerous.sh (secret-file pattern match). I did not retry any form of it and made those test edits with the Edit tool. No secret file was read.

TEST RESULTS:
- core: 361 passed. core2_13: 361 passed. Before this repair it was 344 each, so +17 tests.
- The other "Passed: Total" lines in the EXIT=0 run, in log order: 101, 130, 119 (hadoop, entityResolution, sparkAnalytics), 0 failed.
- storage, rag and services: not compiled or run, because of the contract change above.
- contractTests: not run.
- `.claude/.last-test-run` was not touched; its timestamp is still 17:55:08.

VALIDATION RESULTS:
- The frozen v2 fixtures are reproduced byte for byte by the encoder and decode back to the fixtures.
- The committed v1 fixtures still decode, and now also re-encode byte for byte, because the v1 writer drops the principal key.
- The example config loads through both `ServicesRuntimeConfig.from` and `ServicesConfig.from`.
- Not verified: `checkBuildPolicy` has not passed in my runs. In `sbt check` the compile failures are reported right after it with no checkBuildPolicy error, but run alone, the same compile failures appear. So whether it passed is unconfirmed. This repair adds no placeholders (readinessCacheMs and drainSeconds are literals).

CONTRACT CHANGES AND AFFECTED CONSUMERS:

1. Query audit with a principal: new schema `query-audit-v2`.
   - Decision: a new schema version, following core's work-v1 → work-v2 convention.
     - `SchemaVersion = "query-audit-v2"` is the version producers write.
     - `LegacySchemaVersionV1 = "query-audit-v1"` is read-only.
     - `SupportedSchemaVersions = Set(v1, v2)`.
   - Why: query-audit-v1 is committed and frozen, so changing it in place breaks the contract. Making the principal optional inside v1 would let the current version leave it out, which breaks the "rejected, not defaulted" rule. Dropping v1 entirely would turn any stored v1 audit into a decode failure instead of an invisible record.
   - New field `principalId: Option[String]`, placed right after `queryId`, with no default, so every place that builds an audit must supply it.
   - Reading is strict per version:
     - A v2 object must contain the key. A missing key is MALFORMED_JSON ("query-audit-v2 requires the principalId key").
     - In v2, a null, empty or malformed principal is MISSING_PROVENANCE at `principalId`.
     - A v1 object must not contain the key. If it does, that is MALFORMED_JSON; otherwise it decodes with `principalId = None`.
     - A v1 record that carries a principal is INCONSISTENT.
   - Writing: v2 always writes the key; v1 is written without it.
   - New helpers:
     - `QueryAuditRecord.isRecordedFor(r, principalId): Boolean`: true only when the caller is a well-formed PrincipalId equal to the recorded one. It is false for every v1 record. This is the explain authorization rule.
     - `QueryAuditRecord.checkPrincipal(r, principalId): Vector[Violation]`: ID_MISMATCH when the principals differ, MISSING_PROVENANCE when either side is missing or malformed.
     - `QueryAuditRecord.checkForWrite(r)`: the validator's violations plus UNSUPPORTED_SCHEMA_VERSION for a v1 record, so every newly stored audit names its principal.
   - `checkAgainst` is unchanged.
   - Sample v2 record (start of query-audit-v2.json): `{"schemaVersion":"query-audit-v2","queryId":"qry-example-1","principalId":"demo-client","questionHash":"sha256:2181ea0a...","plannerVersion":"query-planner-v1",...`
   - No ID formula, pair rule or config-precedence rule changed.

2. Finding 4: drain rule.
   - `http.drainSeconds * 1000 > query.maxTimeoutMs`, strictly. The error is at `servicesRuntime.http.drainSeconds`, and it is checked only when both http and query read cleanly.
   - `drainSeconds` range is now 1..120. 0 can never satisfy the rule, and 120 is the largest ECS task stopTimeout.
   - As a result, the largest valid `maxTimeoutMs` is now 119999 (a test pins this).
   - Example: drainSeconds is now 60 (was 20).
   - Added rule: `query.timeoutMs < query.maxTimeoutMs`, error at `servicesRuntime.query.timeoutMs`.
     - `query.timeoutMs` is the worker's terminal-write reservation, which sits inside the maxTimeoutMs deadline, so covering maxTimeoutMs also covers it.
     - The rule matches the existing `WorkerSettings` require in services, so a config that core accepts can no longer crash the worker at startup.
   - What the rule relies on (documented in QueryServiceConfig and ServicesHttpConfig): maxTimeoutMs bounds the whole handling of both a query-api request and one worker job, and a stopping worker starts no further job.

3. Finding 5: readiness cache.
   - New required key `readinessCacheMs` on every service, range 1000..60000, no default.
   - Rule: `readinessCacheMs >= readinessProbeTimeoutMs`, error at `servicesRuntime.<service>.readinessCacheMs`. A probe round therefore ends or times out before its result expires.
   - Effect: at most one probe round per TTL per instance (at most 1/s at the lower bound), and readiness lags a dependency failure by at most about a minute plus one probe round (at the upper bound).
   - It is a new last field of `ServiceInstanceConfig` and the last entry of `InstanceIntBounds`. Example value: 5000 everywhere.

4. Finding 7: contract text.
   - Example YAML:
     - The servicesRuntime comment now lists all six placeholders and every in-section and cross-section rule.
     - New constant `ServicesRuntimeConfig.PlaceholderKeys`.
     - A test fails if the YAML's placeholder values, the comment's placeholder list, the comment's rule list, or the file header drift from it.
   - Jobs.scala now states the stale-attempt rule exactly as QueryWorker.handle implements it:
     - Terminal job: skipped.
     - QUEUED job: the job's current attempt is started, whatever the message's attempt.
     - RUNNING job with `m.attempt < job.attempt`: superseded, so skipped.
     - RUNNING job with `m.attempt >= job.attempt`: left unacked while the attempt is live, and may take over once it is stale.
     - New helper `QueryJobMessage.isSuperseded(m, job)`, with a test.

Consumers: services, storage and rag (details below). hadoop, entity-resolution and spark are unaffected (their tests pass).

ASSUMPTIONS:
- v1 audits stay readable but are visible to nobody (explain returns 404) and can no longer be written.
- The drain rule assumes services bound the whole handling of a SYNC request by maxTimeoutMs, and that a stopping worker starts no new wave and no job from a receive that returns after stop. That is finding 4's services part.
- The fixture principal is "demo-client", the same as JobFixtures.

RISKS:
- `drainSeconds` and `readinessCacheMs` apply to all services, but graph/evidence/explain `timeoutMs` (up to 300000) is not tied to the drain, because core cannot know how many dependency calls those requests make.
- Infra (later): the ECS stopTimeout must exceed drainSeconds (60 in the example), and readinessCacheMs should be read together with the ALB health-check interval.

MANUAL ACTION REQUIRED: None from the human. The orchestrator routes the items below, in the repair-07 order: storage, then rag, then services.

BLOCKED-ON OWNER: storage-engineer, rag-engineer, service-engineer. No build-engineer change is needed, because no placeholder was added.

BLOCKED-ON EVIDENCE (exact changes needed):

storage-engineer:
- ServicesStorageFixtures.scala:44: add a `readinessCacheMs` argument to `ServiceInstanceConfig(...)` (for example 5000, at least the probe timeout 2000).
- ServicesStorageFixtures.scala:68: change `ServicesHttpConfig(..., 20, 120)` to drainSeconds of at least 46 (for example 60), so the fixture stays a valid config.
- QueryAuditRepositorySuite.scala:108-137, 232, 249: pass `principalId = Some(...)` as the third field, and use `QueryAuditRecord.SchemaVersion` instead of the "query-audit-v1" literal in schemaVersions.
- QueryAudit.scala `put` and `putChecked`: refuse with `QueryAuditRecord.checkForWrite` instead of the plain validator, so v1 and principal-less records are INVALID_REQUEST. Tests should cover: the principal survives a round trip, a v2 without a principal is refused, a v1 is refused, and a stored v1 still reads back. Update the doc's v1 wording.

rag-engineer:
- CollaborationWorkflow.scala:660-697: pass `Some(principalId)` right after `r.qid`.
- Add `principalId: String` to both `run` entry points (around lines 203-214). A malformed value is INVALID_REQUEST via `PrincipalId.isValid`.
- `writeAudit`, conflict path (around lines 633-637): also require `QueryAuditRecord.checkPrincipal(prior, principalId).isEmpty`, otherwise AUDIT_FAILED.
- Tests: AuditSuite.scala:62, 83 currently expect "query-audit-v1"; every call to `run` needs a principal.
- Doc text at CollaborationWorkflow.scala:26 and 92 and WorkflowConfig.scala:81, 95, 110 still says query-audit-v1.

service-engineer:
- Explain: `ExplainService.explain` takes the authenticated principal. When `!QueryAuditRecord.isRecordedFor(audit, principal)`, return the same 404 as for a missing audit, before reading the plan or bundle.
- Pass the principal into rag `run` from QueryService (SYNC) and from QueryWorker (the job's principalId).
- ServiceFixtures.scala:185-201: add the principal and the v2 schema version. explain-response-v1.json:73 lists "query-audit-v1" and becomes "query-audit-v2". The explain response does not expose principalId.
- Health: cache readiness for `readinessCacheMs` with a single-flight refresh, and let DRAINING bypass the cache.
- Worker and SYNC paths: meet the drain assumption above (finding 4).
- Optional: use `QueryJobMessage.isSuperseded` in QueryWorker.handle.

NEXT GATE: storage-engineer, then rag-engineer, then service-engineer repairs. Then `sbt check` green with markTestRun observed, code-reviewer re-review, and human ratification.
```
