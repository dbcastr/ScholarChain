# Phase 10 review report 02: code-reviewer (re-review after repair-07 and repair-08)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 10 re-review after repair-07 and repair-08. A fresh read-only adversarial review of the whole uncommitted Phase 10 diff against HEAD 9c0eba2: build.sbt, project/BuildPolicy.scala, and the changed and untracked files under modules/core, modules/storage, modules/rag and modules/services. I read docs/agent-runs/phase-10/** only as context (prompt.md, review-report.md, repair-07.md, repair-08.md, agent-report-08 to agent-report-14) and treated every claim in it as unverified.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN: git status --porcelain; git diff --stat; git diff on core Audit/Validation/ConfigLoader/StableIds/stable-id-oracle/WireContractSuite, storage QueryAudit/DynamoStore/Items/AwsStorage; find, wc, grep and rg over the changed files; the Read tool on every repaired main file and the main test suites (QueryService, Idempotency, Resilience, QueryWorker, Health, ReadServices, JobService, Routes, JdkHttpServer, ServiceProcess, Composition, storage QueryJobs and QueryJobQueue, core ServicesRuntimeConfig and Jobs, rag CollaborationWorkflow 600-830, the services IdempotencyTakeOverSuite, QueryWorkerSuite, ResilienceSuite, ReadRoutesSuite, EndToEndSuite and WireContractSuite). The hook blocked a few grep invocations that contained a pipe or parentheses inside the pattern; I reran them as rg -e or with simpler patterns. Nothing was retried in a way that writes.
TEST RESULTS: Not run, because sbt is not on my allowlist. agent-report-14 says `sbt --client check` gave EXIT=0 with 2022 passed, 0 failed, 5 ignored, plus 10 sequential green services/test runs. I have not verified this.
VALIDATION RESULTS:

Prior findings, checked against the code:

| # | Severity | Status | Evidence |
|---|---|---|---|
| 1 | major | RESOLVED | Last-delivery settling: QueryWorker.scala:277-281 and 461-479 (settle at 429-455, conditional writes, at most 3 re-read rounds). The dead-letter drain runs once per poll loop (QueryWorker.scala:288-293 and 308-311); per-letter handling is at 491-521. Storage receive and ack of dead letters: QueryJobQueue.scala:287-317. Carrier messages close the takeover orphan case (QueryWorker.scala:349-357, 367-378). Tests: QueryWorkerSuite:278-303, 305-329, 331-361, 386-409, 467-492. |
| 2 | minor | RESOLVED | storedFirst runs before a takeover (QueryWorker.scala:361) and before a rerun of a QUEUED job past attempt 1 (QueryWorker.scala:357, 385-397). Test: QueryWorkerSuite:496-514 (engine calls stay at 1). |
| 3 | minor | RESOLVED | (a) The window now covers the whole original request (QueryService.scala:173), and the whole request is bounded by RequestBudget (QueryService.scala:58-68, 213). (b) The takeover is single-flight: services calls storage takeOver (QueryService.scala:477-505); storage's condition is `#a0=state AND #a1=requestHash AND #a2=contentHash(stale) AND #ttl > :now` (QueryJobs.scala:436-467, Items.scala AttributesEqualAndLive); ownership is decided only by `Claimed`. The near-expiry guard is at QueryService.scala:485-486, and the takeover runs inside the budget (QueryService.scala:489). Tests: services IdempotencyTakeOverSuite:65-125 (real threads, CyclicBarrier, 10 rounds), 166-207, 209-233, 235-262, 264-302. |
| 4 | minor | RESOLVED, with the residual noted in new finding N2 | Core rule `drainSeconds*1000 > maxTimeoutMs` (ServicesRuntimeConfig.scala:550-555) and `query.timeoutMs < maxTimeoutMs` (ServicesRuntimeConfig.scala:473-477). No wave and no job starts after stop (QueryWorker.scala:248-258); a last delivery is handed on as a fresh copy (QueryWorker.scala:482-488); the HTTP server stops under one shared deadline (JdkHttpServer.scala:162-168). |
| 5 | minor | RESOLVED | Readiness is cached for `readinessCacheMs` with a single-flight refresh, one parallel probe round bounded as a whole, and DRAINING bypasses the cache (Health.scala:106-169; wiring at Composition.scala:159-164). Core rule `readinessCacheMs >= readinessProbeTimeoutMs`: ServicesRuntimeConfig.scala:418-423. |
| 6 | minor | RESOLVED | A malformed message never fails the receive and never drops the valid messages decoded with it (QueryJobQueue.scala:269-283, 385-418). |
| 7 | minor | RESOLVED | Jobs.scala:553-564 matches the worker. The YAML comment now lists all six placeholders (example YAML:171-178), matching ServicesRuntimeConfig.PlaceholderKeys (ServicesRuntimeConfig.scala:212-219). The IdempotencyRecord `createdAt` meaning is documented at Jobs.scala:444-452. |
| 8 | minor | RESOLVED | An unkeyed ASYNC request whose enqueue fails ends FAILED with ENQUEUE_FAILED (QueryService.scala:314-316, 332-342). The test was renamed, and a new test covers the orphan case (QueryRoutesSuite:300-317). |

Explain principal-scoping is implemented end to end, per the human decision:
- core: query-audit-v2 carries `principalId: Option[String]` with strict reads per version, and the v1 writer drops the key (Audit.scala, the `rw` join). The validator requires a well-formed principal for v2 and forbids one for v1. Helpers: `isRecordedFor` (Audit.scala:520), `checkPrincipal` (530), `checkForWrite` (557). The committed v1 fixtures still round-trip byte for byte (core WireContractSuite: frozenAs query-audit-v1 and v1-abstained, plus the four new v1/v2 tests).
- storage: `put` and `putChecked` refuse records through `checkForWrite` before any request is sent (QueryAudit.scala:60, 80).
- rag: the principal is validated at the entry point (CollaborationWorkflow.scala:237) and recorded on the audit (693). A replay under another principal fails closed (660-664). `servableAnswer` checks the principal before any read and right after the audit is read (779, 785).
- services: explain returns 404 before the plan or bundle is read when `isRecordedFor` is false (ReadServices.scala:177-186; route at Routes.scala:110-114). Every caller of `stored` passes the principal: QueryService.scala:260, JobService.scala:50, QueryWorker.scala:387 and 435. Tests: ReadRoutesSuite:291-315, 317-364, 366-385; EndToEndSuite:214-222. Evidence stays shared, but see new finding N1.

Specification gate:
1. Routes do not embed retrieval algorithms: PASS. Routes.scala:29-117 parse, authenticate, call one service method and render. Graph access goes only through GraphReader; answers come only from AnswerEngine, which wraps rag `run` and `servableAnswer` (QueryService.scala:42-48).
2. Error responses include trace IDs: PASS. Pipeline.scala:144-147 uses `ErrorResponse.of(e, requestId, traceId)`, and 169 sets the X-Trace-Id header (body shape at ApiError.scala:63-95). The new 409, 502 and 504 paths all return ApiError through this pipeline.
3. Health checks do not expose secrets: PASS. Probes return Boolean only, and responses carry fixed status words and check names (Health.scala:21, 104-118). DRAINING returns only the last check names and statuses.
4. Request and response examples match the contract tests: PASS. Services WireContractSuite:28-37 checks fixtures in both directions, and 44+ compares route bytes to the fixtures. explain-response-v1.json now lists query-audit-v2 and has no principalId.
5. An end-to-end API test reaches an evidence-backed answer with bounded fixtures: PASS. EndToEndSuite:199-232 (SYNC, real workflow, evidence and explain, replay runs=1) and 234+ (ASYNC through the worker).

Boundaries and ownership:
- services main imports only scholarchain.core, storage, rag and services.
- Every changed file sits in its owner's territory per docs/agents.md: core belongs to domain-engineer, storage to storage-engineer, rag to rag-engineer, services to service-engineer, and build.sbt and project/BuildPolicy.scala to build-engineer. No file outside those territories (apart from docs/agent-runs) is touched.

Secrets and contracts:
- No secret, Authorization or Idempotency-Key value is logged or returned. The worker logs carry IDs only (QueryWorker.scala:220-239). Reject records hold no body text (QueryJobQueue.scala:355-379).
- No environment-specific value is hardcoded. Reclaims=1 and SettleRounds=3 are algorithm constants.
- Contracts: the new stable IDs (JobId, PrincipalId, IdempotencyRecordId) are additions only, with oracle entries. query-audit-v2 is a new version, and v1 stays readable.

VERDICT: APPROVE
No critical or major finding remains. The three minor findings below should be routed to their owners, and N1 needs the human architect's reading of the evidence decision. This verdict rests on reading the code only, since I could not run sbt.

FINDINGS (verified; severity | file:line | failure input | expected impact | owning agent):

N1. minor | modules/services/src/main/scala/scholarchain/services/app/ReadServices.scala:85-96 (route Routes.scala:70-77), contradicting the claim at ReadServices.scala:153-155
- Failure input: principal B holds evidence:read and calls `GET /v1/evidence/{ev}?queryId=qry-<A's query>`. The query ID is resolved through A's audit with no `isRecordedFor` check.
- Observable differences: if no audit exists, B gets 404 "no audited query has this query ID" (line 90). If the audit exists but does not cite that evidence, B gets 404 "the query's evidence bundle has no evidence item with this ID" (lines 92-94). Otherwise B gets 200 with A's bundleId (lines 103, 124).
- Expected impact: B can confirm that A's query ID exists, learn which evidence IDs it cites, and learn its bundle ID. That is audit-derived linkage, not shared evidence content, and the explain doc's claim "query IDs cannot be probed across principals" is false.
- The practical risk is low, because query IDs are random UUIDs.
- Fix options: apply `isRecordedFor` to the `queryId` scope (returning the same 404 for a missing or foreign audit), or drop the claim and record that the human accepts this.
- Owner: service-engineer. The human architect should confirm whether "evidence stays shared" was meant to cover the `?queryId=` lookup.

N2. minor | modules/services/src/main/scala/scholarchain/services/worker/QueryWorker.scala:277-281 (lastDelivery runs after the wave deadline), also 251-255 (release) and 308-311 (dead-letter drain); claims at modules/core/src/main/scala/scholarchain/core/config/ServicesRuntimeConfig.scala:47-50 and 116-119 and modules/services/src/main/scala/scholarchain/services/runtime/ServiceProcess.scala:36-39
- Failure input: a configuration at the edge of the rules, for example `maxTimeoutMs` 45999 with `drainSeconds` 46, or `jobVisibilityTimeoutSeconds` at floor(worst/1000)+1. Add a receive with `receiveBatchSize` > `workerConcurrency` that contains last-delivery messages.
- Each wave waits up to `maxTimeoutMs`. Then, outside that deadline, it settles each last delivery one after another: a ledger read, a stored-answer read, up to 3 conditional rounds, and an ack.
- Expected impact:
  - The documented "whole handling within maxTimeoutMs" bound, which the drain and visibility rules rely on with as little as 1 ms of margin, can be exceeded.
  - At SIGTERM, ECS may kill the worker mid-settle.
  - Messages of later waves can become visible again before they are handled, so another worker receives them and their receive counts go up.
  - No data is lost: ledger compare-and-swap writes deduplicate, and redrive plus the dead-letter drain recover the job.
- Fix options: bound settling by the wave deadline, or document and add a margin in core.
- Owner: service-engineer (worker); domain-engineer if core adds a margin or corrects the documentation.

N3. minor (documentation drift) | modules/services/src/main/scala/scholarchain/services/api/Wire.scala:212
- Failure input: the ExplainResponse doc still says it carries "only fields recorded by the `query-audit-v1` record", but producers now write query-audit-v2 and v1 audits are never served.
- Expected impact: the contract documentation misleads readers. There is no runtime effect.
- Owner: service-engineer.

UNVERIFIED CONCERNS (not findings):
- Bulkhead memory growth (Resilience.scala:126-140) in a pathological case:
  - If all `maxConcurrent` workers are stuck forever in tasks that ignore interrupts, each later call takes a permit, queues a FutureTask, times out, gives the permit back, and leaves a cancelled FutureTask in the unbounded LinkedBlockingQueue.
  - Memory then grows with the call rate until a worker frees up.
  - The cause is pathological, and `ThreadPoolExecutor.purge` would bound the growth.
- Remaining wall-clock assertions:
  - QueryWorkerSuite:232-235: < maxTimeoutMs + 400 ms.
  - HealthSuite:55-59 and 263-265: margins of at least 1 s.
  - These could still flake under extreme GC pauses. The two previously flaky tests now synchronise on latches and interrupts.
- Clock skew between instances could still make a takeover and a fresh claim both succeed near `expiresAt`. The services near-expiry guard (QueryService.scala:485) closes this unless skew exceeds `inProgressWindowMs`.
- failUnqueued (QueryService.scala:332-342): if the enqueue really succeeded but its response was lost, and the RUNNING->FAILED write also fails, a later redelivery can take the job over and run it. That spends Bedrock cost on a job whose ID the client never received.
- No AWS limit was verified:
  - ECS stopTimeout against drainSeconds=60;
  - ALB idle timeout;
  - whether SQS ApproximateReceiveCount carries over on redrive;
  - Neptune openCypher features.
- AwsRuntime and the positive path of `Composition.binding`/`engine` have no offline tests.
- The graph, evidence and explain `timeoutMs` (up to 300000) is not tied to `drainSeconds`. This is a known risk from agent-report-08.
- `sbt check` was not observed by me.

ASSUMPTIONS:
- The agent reports describe intent only. Every status above was checked against the code at the cited lines.
- Rag's write order (plan, bundle, audit, then answer; CollaborationWorkflow.scala:612-625) is what makes NO_ANSWER the in-progress signal QueryService relies on.
- Ownership was judged by which files changed against territory. Authorship cannot be proven from an uncommitted tree.

RISKS:
- The worker's carrier, settle and drain design is intricate. Its soundness rests on every RUNNING attempt keeping a message of its own attempt, and on OwnAttemptReasons only covering the attempt this worker itself ran. Both hold barring clock skew between workers.
- A workflow thread that ignores interrupts can still run alongside a takeover holder. Rag then fails one of the two closed with AUDIT_FAILED; nothing unaudited is served.

MANUAL ACTION REQUIRED: The human architect should decide whether the `?queryId=` evidence lookup (N1) falls under "evidence stays shared" or should be principal-scoped like explain.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator routes N1-N3 to their owners: N1 and N3 to service-engineer, N2 to service-engineer and optionally domain-engineer. Whoever is routed reruns `sbt check` and reports the observed output. Then the human architect ratifies the phase.
```
