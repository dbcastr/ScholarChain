# Phase 10 agent report 07: service-engineer (rerun, repair-06)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: service-engineer
WORK ORDER: Phase 10 service-engineer rerun (repair-06). Finish the original work order now that the prerequisites have landed: Idempotency-Key, the async path with QueryWorkerMain and the Jobs API, the move to the new storage methods (evidence by ID, keyset neighbors, all loaded labels and edge types, core PrincipalId), six thin main classes, the real-workflow end-to-end gate test, and frozen fixtures for the new shapes. Only modules/services/** was edited.

Summary: every item is done, nothing is blocked, and `sbt check` passed with EXIT=0 (1909 passed, 0 failed). Services went from 78 to 127 tests. All 501 NOT_IMPLEMENTED responses are gone (the error code itself was removed). Six things you should know before review:
- Async jobs: when a worker loses a job's acknowledgement or takes over a stale job, it reruns the workflow under the same query ID. This relies on rag's documented idempotency per query ID.
- A failed keyed SYNC request keeps its key blocked: same-key retries get 409 IDEMPOTENCY_IN_PROGRESS until `query.maxTimeoutMs` has passed, then they rerun under the original query ID.
- I deviate from one core doc rule. A message with an older attempt than its job is skipped when the job is RUNNING, but processed when the job is QUEUED. Otherwise a failed re-enqueue would leave the job with no message.
- `graph-neighbors-v1` and `graph-node-v1` changed shape under the same version label. They were never released, only in my uncommitted pass-1 code.
- `AwsRuntime`, the code that opens the AWS clients, is compiled but no test exercises it. Everything it hands over goes through `Composition`, which is tested with fakes.
- I could not verify any AWS service limits (no AWS-docs tool).

FILES CREATED (all under /home/daniel/Projects/ScholarChain/modules/services/src/):
Main code:
- main/scala/scholarchain/services/Mains.scala: QueryApiMain, JobsApiMain, EvidenceApiMain, GraphApiMain, ExplainApiMain, QueryWorkerMain, in package `scholarchain.services`, matching the Dockerfile's example main class.
- main/scala/scholarchain/services/app/Idempotency.scala: key grammar and hash, `query-request-canonical-v1` request hash, timestamp helpers.
- main/scala/scholarchain/services/app/JobService.scala
- main/scala/scholarchain/services/worker/QueryWorker.scala: QueryWorker, ProgressReporter, WorkerSettings, JobOutcome, JobError.
- main/scala/scholarchain/services/runtime/Composition.scala
- main/scala/scholarchain/services/runtime/ServiceProcess.scala: ServiceRunner, WorkerRunner, HTTP time limits, SIGTERM drain.
- main/scala/scholarchain/services/runtime/AwsRuntime.scala

Tests:
- test/scala/scholarchain/services/GraphFixture.scala
- test/scala/scholarchain/services/EndToEndSuite.scala (2 tests)
- test/scala/scholarchain/services/routes/JobsRoutesSuite.scala (6)
- test/scala/scholarchain/services/worker/QueryWorkerSuite.scala (12)
- test/scala/scholarchain/services/runtime/CompositionSuite.scala (8)
- New frozen fixtures under test/resources/scholarchain/services/wire/: job-reference-v1.json, job-status-v1.json, job-status-failed-v1.json, job-result-v1.json, job-result-pending-v1.json

FILES MODIFIED (pass-1 files under the same root; everything under modules/services is still untracked):
- Main code:
  - main/.../http/ApiError.scala: removed NotImplemented; added IDEMPOTENCY_IN_PROGRESS (409, retryable).
  - main/.../http/Pipeline.scala: Retry-After is also sent with IDEMPOTENCY_IN_PROGRESS.
  - main/.../auth/ApiKeys.scala: uses core `PrincipalId`.
  - main/.../api/Wire.scala: QueryLinks lost `job`; new keyset Neighbor/NeighborsResponse; new JobLinks, JobReferenceResponse, JobStatusResponse, JobResultResponse.
  - main/.../app/Faults.scala, QueryService.scala, ReadServices.scala, GraphService.scala
  - main/.../routes/Routes.scala, main/.../runtime/ApiAssembly.scala
- Tests:
  - test/.../ServiceFixtures.scala: manual clock, in-memory job stores, slow store wrapper, QueryWorld, AsyncWorld, third test principal; the old FakeGraph was removed.
  - QueryRoutesSuite (18 tests), GraphRoutesSuite (6), ReadRoutesSuite (10), WireExamples, WireContractSuite (37), JdkHttpServerSuite (4), HealthSuite (4).
  - All wire fixtures were regenerated. The shapes that changed: query-response-v1 (links.job removed), graph-node-v1 (now a loaded-graph node), graph-neighbors-v1 (keyset shape).
- A temporary fixture generator (test/.../api/TmpFixtureGen.scala) was created, run once with `Test/runMain`, and deleted.

COMMANDS RUN: one sbt JVM throughout, the server the format hook had started (PID 1661613), used via `sbt --client`.
- Build and test, in order:
  - `services/compile`, then `services/Test/compile` twice: the first failed on two discarded-value errors in my tests; I fixed them.
  - `services/Test/runMain ...TmpFixtureGen <wire dir>`, then deleted the generator.
  - `services/test`: 4 failures, all fixed (below).
  - `services/testOnly` on the 3 failing suites: 45 passed.
  - `services/scalafmtAll; services/Test/scalafmtAll`, then `check`.
  - Finally `sbt --client shutdown`, which printed "[info] disconnected". `pgrep -c java` then showed count=0.
- After sbt was down I ran one small JVM: `java -Dsun.net.httpserver.maxReqTime=2 Probe.java`, then the same without the property (source in the scratchpad, see VALIDATION).
- One read-only grep was blocked by guard-dangerous.sh because its pattern text contained the AWS CLI word. I did not retry it and read those files directly instead.

TEST RESULTS: `sbt --client check` EXIT=0. Observed output:
  [info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
  [info] checkBuildPolicy: OK (13 projects; policy self-test, module graph, services test-fixture edges (no test artifacts on services Compile/Runtime/assembly), Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
  [info] Passed: Total 344, Failed 0, Errors 0, Passed 344
  [info] Passed: Total 344, Failed 0, Errors 0, Passed 344
  [info] Passed: Total 127, Failed 0, Errors 0, Passed 127
  [info] Passed: Total 130, Failed 0, Errors 0, Passed 130
  [info] Passed: Total 350, Failed 0, Errors 0, Passed 350, Ignored 2
  [info] Passed: Total 256, Failed 0, Errors 0, Passed 256, Ignored 3
  [info] Passed: Total 101, Failed 0, Errors 0, Passed 101
  [info] Passed: Total 119, Failed 0, Errors 0, Passed 119
  [info] Passed: Total 135, Failed 0, Errors 0, Passed 135
  [info] Passed: Total 3, Failed 0, Errors 0, Passed 3
  [info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
  [success] elapsed time: 395 s (0:06:35.0)
- Totals: 1909 passed, 0 failed, 5 ignored (the opt-in AWS suites). That is 1860 - 78 + 127.
- Services: 127 (was 78). Per suite: ApiKeys 4, Resilience 6, Pipeline 10, GraphRoutes 6, JobsRoutes 6, ReadRoutes 10, WireContract 37, Health 4, QueryRoutes 18, JdkHttpServer 4, Composition 8, QueryWorker 12, EndToEnd 2.
- Full log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/be43b2bc-ca98-439e-83e8-a11a2d0d68e3/scratchpad/check.log
- The 4 failures fixed before check:
  - A wire test whose query settings were below the fixture's timeoutMs.
  - A cursor test whose 4100-character cursor tripped the 4096-character query-string bound first. The cursor bound is now 3072.
  - An e2e assertion that assumed `s3://` source URIs, which core does not require (it requires non-blank).

VALIDATION RESULTS:
- scalafmt and checkBuildPolicy pass. No dependency was added (DefaultCredentialsProvider comes from the SDK auth module already on the classpath).
- JDK HTTP time limit, checked empirically. Two runs of the probe:
  - With `-Dsun.net.httpserver.maxReqTime=2`, the server closed an incomplete request: `read=-1 afterMs=2990`.
  - Without it: `read=-2 afterMs=6006` (no server-side cut; the client gave up at 6 s).
  - So the unit is seconds. I did not probe `maxRspTime` separately.
- I checked that no source file was emptied by the format hook; the pass-1 incident did not recur.

ROUTE TABLE AND STATUS MAPPING
Every service also has:
- GET /healthz: no auth, 200.
- GET /readyz: no auth, 200 READY, or 503 NOT_READY/DRAINING.
- GET /metrics: metrics:read scope, only when metricsEnabled.
- 404 for unknown routes, 405 with Allow, 413 for oversized bodies, 503 OVERLOADED from admission control.

| Service | Route | Scope | Statuses |
|---|---|---|---|
| query-api | POST /v1/query | query:write | 200 SYNC answer (`Idempotent-Replayed: true` on replay); 202 ASYNC `job-reference-v1` with Location /v1/jobs/{jobId}; 400 INVALID_JSON / INVALID_REQUEST (incl. malformed Idempotency-Key); 401; 403; 404 (completed async key whose job expired); 409 IDEMPOTENCY_CONFLICT; 409 IDEMPOTENCY_IN_PROGRESS (retryable, Retry-After); 415; 422 UNSUPPORTED_CONSTRAINT; 500; 502 DEPENDENCY_FAILED; 503 CIRCUIT_OPEN / OVERLOADED; 504 TIMEOUT |
| jobs-api | GET /v1/jobs/{jobId} | jobs:read | 200 `job-status-v1`; 400; 401; 403; 404 (missing, or another principal's job: identical response); 502/503/504 |
| jobs-api | GET /v1/jobs/{jobId}/result | jobs:read | 200 SUCCEEDED with the answer (via servableAnswer); 200 FAILED with the typed job error and no answer; 202 QUEUED/RUNNING (Retry-After); 404; 502 when the stored answer is not servable |
| evidence-api | GET /v1/evidence/{evidenceId}[?bundleId \| ?queryId] | evidence:read | 200 with no parameter (evidenceItemById); 400 (both scopes given, or malformed); 404; 422 when the evidence lookup bound is exceeded; 502/503/504 |
| graph-api | GET /v1/graph/nodes/{nodeId} | graph:read | 200 for any loaded label; 400; 404; 502/503/504 |
| graph-api | GET /v1/graph/nodes/{nodeId}/neighbors?edgeType*&window&depth&pageSize&cursor | graph:read | 200 keyset page with nextCursor; 400 (depth outside 1..MaxNeighborDepth=1, pageSize outside 1..maxPageSize, unknown type, window without COAUTHORED_WITH, bad or tampered cursor); 404 (empty first page and no such node); 422 (DERIVED_FROM, SUPPORTED_BY, unconfigured window); 502/503/504 |
| explain-api | GET /v1/explain/{queryId} | explain:read | 200; 400; 404; 502/503/504 |

How errors map:
- StorageError:
  - Invalid → 400
  - LimitExceeded → 422
  - Timeout → 504
  - Throttled → 503
  - Corrupt and everything else → 502
- WorkflowError:
  - INVALID_REQUEST → 400
  - AUDIT_FAILED, ANSWER_WRITE_FAILED → 502 (retryable)
  - INTERNAL → 500
- NotServable:
  - READ_FAILED → 502 (retryable)
  - all other codes → 502 "not servable"
- Error bodies use `error-v1` and always include requestId and traceId. A test covers every code. Messages are fixed text.

TIMEOUT POLICY
- SYNC query: the workflow runs on the query bulkhead under the client's `constraints.timeoutMs`, which must be within min..max (16/20/45 s in the example config); default `defaultTimeoutMs`, which is greater than `operations.synchronousDeadlineMs`. Over the limit: 504.
- Each query-api store call (claim, complete, ledger create/get, enqueue, stored-answer read) is limited to `query.timeoutMs`.
- Jobs, evidence, graph and explain each have their own `timeoutMs`. Readiness probes are limited per probe by `readinessProbeTimeoutMs`.
- Worker:
  - Each job's whole handling is limited to `query.maxTimeoutMs`. On overrun the job is interrupted and not acknowledged.
  - The workflow gets `maxTimeoutMs - query.timeoutMs - elapsed`; the reserved part is for the terminal ledger write.
  - Waiting for the progress reporter to stop takes at most `query.timeoutMs / 2`.
  - Requeues are limited by `jobMaxReceiveCount` attempts.
  - Jobs run in waves of at most `workerConcurrency`. That matches core's visibility rule.
- JDK server: `sun.net.httpserver.maxReqTime` and `maxRspTime` are set to `http.maxRequestSeconds` before any listener is created. Core requires that value to be greater than `maxTimeoutMs`.
- Drain: `http.drainSeconds` for API listeners and for worker shutdown.
- No service-level retries. Underneath: storage's Retrier, `neptune.queryTimeoutMs` per graph page, and the workflow deadline.
- An idempotency record counts as "in progress" for `query.maxTimeoutMs` after it was created.

DEPENDENCY GRAPH
- The services sbt project depends only on core, storage and rag (plus Test-scope test->test edges to rag and storage). No hadoop, entityResolution or spark.
- query-api: rag `CollaborationWorkflow.run(queryId, question, StageListener)` and `servableAnswer`; storage IdempotencyRepository, QueryJobLedgerRepository, QueryJobQueue.
- query-worker: QueryJobQueue, QueryJobLedgerRepository, and the workflow with a coalescing ProgressReporter.
- jobs-api: QueryJobLedgerRepository and `servableAnswer` (AuditPorts only; no Bedrock or Neptune).
- evidence-api: EvidenceBundleRepository (`evidenceItemById` EB5→EB2, `evidenceItem`) and QueryAuditRepository.
- graph-api: GraphReader (`node`, `neighborsPage`).
- explain-api: QueryAuditRepository, QuerySessionRepository, EvidenceBundleRepository.
- AWS wiring (AwsRuntime): `AwsStorage.servicePorts`, `queryJobQueue`, `graphExecutor`, `spec`; `BedrockEmbedder.fromConfig`; BedrockConverseModel over `BedrockInvokePort.client`; `CollaborationWorkflow.forErRun`.
- The graph binding comes from the run ledger manifest of `binding.graphRunId`, plus `graph.policyVersion` and `binding.metricVersion`.

AUTHENTICATION METHOD
- `Authorization: Bearer <API key>`. The service holds only SHA-256 digests, from an `api-keys-v1` document read only from the environment variable named in `servicesRuntime.auth.apiKeysEnvVar` (example: SCHOLARCHAIN_API_KEYS_DOCUMENT). Errors name the variable, never its value.
- Comparison is constant-time. Principal IDs use core's `PrincipalId` grammar. Each route requires one scope.
- Jobs are scoped to the submitting principal. Idempotency records are keyed by principal, operation and key hash.
- The Idempotency-Key is hashed immediately and is never stored, logged or echoed. Tests check responses, logs and every stored service-table item.

GATE CHECKLIST
- [x] Routes embed no retrieval algorithms. Routes parse, call one app service, and render. Graph access is storage's constant templates only; answers come only from rag's workflow and servableAnswer.
- [x] Error responses include trace IDs. PipelineSuite checks every ErrorCode, and route suites check 400, 401, 403, 404, 409 (both codes), 422, 500, 502, 503 and 504.
- [x] Health checks expose no secrets. They return fixed status words and check names; tests check that no endpoint, queue URL, account or exception text appears. Readiness can fail while liveness passes (job-queue DOWN test). Draining fails readiness.
- [x] Request and response examples match contract tests: 15 frozen fixtures, each checked in both directions, and the bytes the routes produce equal the fixtures for query, async reference, job status (succeeded and failed), job result (succeeded and pending), evidence, explain, node, neighbors, error and readiness.
- [x] End-to-end evidence-backed answer with bounded fixtures (EndToEndSuite):
  - Real JDK HTTP servers for query, evidence, explain and jobs, composed by `Composition`, over rag's real CollaborationWorkflow (EchoModel, WorkflowWorld storage fakes).
  - POST /v1/query reaches a non-abstaining answer with VERIFIED claims. Every cited evidence ID resolves through GET /v1/evidence/{id} with no query parameter, and GET /v1/explain/{queryId} agrees.
  - An Idempotency-Key replay runs the workflow no second time (runs=1, model requests=1).
  - The ASYNC path: 202, worker run in-process, SUCCEEDED with stage "audit", 200 result, then the same evidence and explain checks.
- [x] Required tests:
  - successful sync query; async path; invalid JSON; unsupported constraint; missing evidence; idempotent repeat; timeout and downstream failure; unauthorized; health vs readiness; full lifecycle.
  - Also: principal scoping, expired-key reclaim, concurrent in-progress duplicate, bounded requeue, takeover of stale jobs, duplicate delivery, non-blocking progress on a slow ledger, per-job time bound, graceful drain.

ASSUMPTIONS
- Completed-ASYNC replays only read the job. In-progress ASYNC replays finish the submission, which is safe: job create is put-if-absent and duplicate messages are deduplicated by the ledger.
- A job result for FAILED is 200 with state FAILED and the typed error. Clients must check `state`.
- `AwsRuntime.MaxObjectBytes` (4 MiB) is a services safety bound, not an environment value; no config key exists for it.
- The worker has no HTTP endpoint (core config gives it no port), so its ECS health check must be process-based.
- Main classes live in `scholarchain.services` to match the Dockerfile comment.

RISKS
- I verified no AWS service limit this run (no docs tool): ALB idle timeout against the 45 s sync maximum, ECS `secrets` injection, ECS stopTimeout against drainSeconds=20, and whether ECS deregisters a target before sending SIGTERM.
- A workflow thread that ignores interrupts can keep holding the worker's workflow bulkhead slot (queue size 0). Later jobs then fail as WORKER_FAILED and are requeued.
- Readiness cost: query-api calls GetQueueAttributes twice per probe, and graph-api runs one Neptune read per probe.
- The positive path of `Composition.binding`/`engine` (with a real run ledger manifest) and all of `AwsRuntime` are untested offline.
- The e2e test builds its `ServicesConfig` from the rag config plus storage's test runtime section directly, so the cross-section rules are not run there. They are covered in core.

MANUAL ACTION REQUIRED: None for this step.
- For infra-engineer later: the ECS task definitions must supply the API-key document variable and the six placeholders.
- Code review should cover the `graph-*-v1` shape change under an unchanged label.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: API tests, sbt check (green), code review of the whole Phase 10 diff, then human ratification.
```
