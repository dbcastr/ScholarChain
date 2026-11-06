# Phase 10 agent report 01: service-engineer (REST microservices, first pass)

Archived verbatim by the orchestrator.

```text
STATUS: BLOCKED-ON
OWNER: service-engineer
WORK ORDER: Phase 10, from docs/agent-runs/phase-10/prompt.md: put the runtime behind RESTful microservices (query, jobs, evidence, graph, explain, operations).

Summary: I built everything that doesn't depend on a missing port. That covers the HTTP layer, the error model, auth, request and trace IDs, timeouts, circuit breakers and admission control, health/readiness/metrics, the evidence, explain and graph APIs, the synchronous query path, frozen wire contracts, and a query-to-evidence lifecycle test with fakes over real HTTP. `sbt check` passed, and the services module has 78 passing tests.

These parts are not done and need other owners (full list in BLOCKED-ON EVIDENCE):
- Async queries and the Jobs API: no job ledger.
- Idempotency-Key: no idempotency store. Requests that use either of these get an explicit 501 instead of being silently ignored.
- The per-service main classes: no services config contract.
- The gate's end-to-end test through the real rag workflow: the build only allows plain compile edges between modules, so services tests can't reuse rag's fixtures.

So far I only use storage/rag/core APIs that already exist. I made no copies of missing ports.

FILES CREATED (all under /home/daniel/Projects/ScholarChain/modules/services/):
Main code:
- src/main/scala/scholarchain/services/http/Http.scala: request/response model, bounded target parsing.
- .../http/ApiError.scala: typed error model `error-v1`.
- .../http/RequestIds.scala
- .../http/Router.scala
- .../http/Pipeline.scala: auth, routing, response headers, structured access log, metrics.
- .../http/JsonBody.scala: strict JSON decoding.
- .../http/JdkHttpServer.scala: com.sun.net.httpserver adapter with admission control and a body-size cap.
- .../auth/ApiKeys.scala
- .../resilience/Resilience.scala: BreakerPolicy, CircuitBreaker, Bulkhead, Downstream.
- .../ops/Metrics.scala, .../ops/Health.scala
- .../api/Wire.scala: REST wire contracts.
- .../app/Faults.scala, .../app/ReadServices.scala (EvidenceService, ExplainService), .../app/GraphService.scala (with NeighborCursor), .../app/QueryService.scala (with AnswerEngine)
- .../routes/Routes.scala: thin route tables.
- .../runtime/ApiAssembly.scala: ServiceKind, ApiBackend, per-service pipeline.
- src/main/resources/logback.xml: one JSON object per line.

Tests:
- src/test/scala/scholarchain/services/ServiceFixtures.scala
- api/WireExamples.scala, api/WireContractSuite.scala
- http/PipelineSuite.scala, http/JdkHttpServerSuite.scala
- auth/ApiKeysSuite.scala
- resilience/ResilienceSuite.scala
- ops/HealthSuite.scala
- routes/QueryRoutesSuite.scala, routes/ReadRoutesSuite.scala, routes/GraphRoutesSuite.scala
- src/test/resources/scholarchain/services/wire/: query-request-v1, query-request-async-v1, query-response-v1, error-unsupported-constraint-v1, evidence-response-v1, explain-response-v1, graph-node-v1, graph-neighbors-v1, health-v1, readiness-v1 (.json)

FILES MODIFIED: none. I also removed an empty, untracked stray directory tree, modules/services/modules/core/src/main/scala/scholarchain/core/config (no files in it).

COMMANDS RUN: `sbt --client services/compile`, `services/Test/compile`, `services/test`, `services/testOnly ...`, `services/scalafmtAll; services/test`, and `services/Test/runMain` once with a temporary fixture generator, which I deleted afterwards. Then `sbt --client check` and `sbt --client shutdown`. All of these went through the single sbt server the format hook started, so only one sbt JVM ran at a time, and it has been shut down.

TEST RESULTS (`sbt check`, observed this run): EXIT=0. The log shows "checkBuildPolicy: OK (13 projects; ...)" and ends with "markTestRun: all check steps passed; touched .../.claude/.last-test-run" and "[success] elapsed time: 394 s".
- Services: "Passed: Total 78, Failed 0, Errors 0, Passed 78".
- Contract tests: "Passed: Total 3".
- The other "Passed: Total" lines, in log order: 288, 288, 130, 296 (2 ignored), 249 (3 ignored), 101, 119, 135. That makes 1687 passed, 0 failed, 5 ignored. The output is interleaved, so I can't reliably say which line belongs to which project.

VALIDATION RESULTS: scalafmt and checkBuildPolicy pass. No dependency was added; the server uses the JDK's jdk.httpserver module, and java.net.http is used only in tests.

ROUTE TABLE AND STATUS MAPPING
Every service also has: GET /healthz (no auth, 200), GET /readyz (no auth, 200 or 503 with NOT_READY/DRAINING), GET /metrics (metrics:read scope, only when enabled, Prometheus text). Every service can also return 404 NOT_FOUND, 405 METHOD_NOT_ALLOWED (with Allow), 413 PAYLOAD_TOO_LARGE, and 503 OVERLOADED when admission control refuses a request.

| Service | Route | Scope | Statuses |
|---|---|---|---|
| query-api | POST /v1/query | query:write | 200 synchronous answer with links; 400 INVALID_JSON / INVALID_REQUEST (strict types); 401; 403; 415; 422 UNSUPPORTED_CONSTRAINT (window, graphLimit, vectorLimit, maxPathDepth, which the workflow can't apply); 501 NOT_IMPLEMENTED (ASYNC mode, Idempotency-Key; a malformed key is 400); 502 DEPENDENCY_FAILED (AUDIT_FAILED, ANSWER_WRITE_FAILED); 500 INTERNAL; 503 CIRCUIT_OPEN; 504 TIMEOUT |
| jobs-api | GET /v1/jobs/{jobId}, GET /v1/jobs/{jobId}/result | jobs:read | 401/403, then 501 (no job ledger) |
| evidence-api | GET /v1/evidence/{evidenceId}?bundleId=… or ?queryId=… | evidence:read | 200; 400; 404; 502; 503; 504 |
| graph-api | GET /v1/graph/nodes/{nodeId} | graph:read | 200 (researcher or work node); 400; 404; 502/503/504 |
| graph-api | GET /v1/graph/nodes/{nodeId}/neighbors?window&edgeType*&depth&pageSize&cursor | graph:read | 200 (paged, cursor, truncatedAtBound); 400 (bounds, invalid or tampered cursor); 404; 422 (depth>1, edge types other than COAUTHORED_WITH, work nodes, unconfigured window); 502/503/504 |
| explain-api | GET /v1/explain/{queryId} | explain:read | 200; 400; 404; 502/503/504 |

How errors map:
- Store errors: StorageError Invalid → 400; Timeout → 504; Throttled → 503; Corrupt and everything else → 502.
- Workflow errors: INVALID_REQUEST → 400; AUDIT_FAILED or ANSWER_WRITE_FAILED → 502 (retryable); INTERNAL → 500.
- Every error body is `{"schemaVersion":"error-v1","error":{code,status,message,retryable,requestId,traceId,details}}`. A test checks every ErrorCode for both IDs; the set covers 400, 401, 403, 404, 405, 409, 413, 415, 422, 500, 501, 502, 503 and 504.
- Messages are fixed text. Downstream messages, exception messages and stack traces are never returned.

TIMEOUT POLICY
- Every dependency call runs inside a Bulkhead with a time limit. When the limit passes, the worker is interrupted and the client gets 504 TIMEOUT.
- Query: the client may set `constraints.timeoutMs`, which must be within the configured min..max; otherwise the default applies.
- Evidence, explain and graph: one time limit per service.
- Readiness: each probe has its own timeout and runs on a separate small bulkhead.
- Inner bounds still apply underneath: `neptune.queryTimeoutMs` on each Cypher request, the storage Retrier's attempt and elapsed-time caps, the workflow deadline `operations.synchronousDeadlineMs` (which ends in an audited abstention), and `operations.maxWorkflowRetries`.
- The services add no retries of their own. Storage and rag already retry, and a second layer would only multiply load.
- Each dependency has a circuit breaker: N consecutive failures open it for `openMs`, then a limited number of half-open trial calls run. Client faults don't count as failures, and a rejected trial gives its slot back.
- Admission control: fixed worker threads plus a bounded queue. Anything beyond that gets an immediate 503 OVERLOADED with Retry-After.
- Required ordering: workflow deadline < query default timeout ≤ query max timeout < ALB idle timeout. The ALB value is not verified (see RISKS).

DEPENDENCY GRAPH
- services depends only on core, storage and rag. No hadoop, entityResolution or sparkAnalytics.
- query-api: rag CollaborationWorkflow.run (planning, retrieval, synthesis, verification, audit). The workflow in turn uses storage's graph, metrics, vectors and audit ports, plus Bedrock.
- evidence-api: EvidenceBundleRepository.evidenceItem (access pattern EB2) and QueryAuditRepository.get (EB4).
- explain-api: QueryAuditRepository, QuerySessionRepository.getPlan, EvidenceBundleRepository.get.
- graph-api: GraphReader (templates researcher-by-id-v1, works-by-ids-v1, direct-coauthors-v1).
- jobs-api: needs the job ledger (blocked).

AUTHENTICATION METHOD
- `Authorization: Bearer <API key>`. Keys are 32–512 characters of the RFC 6750 b64token alphabet.
- The service holds only SHA-256 digests of keys. These come from an `api-keys-v1` JSON document stored as an AWS Secrets Manager secret. A presented key is hashed and compared against every digest with MessageDigest.isEqual.
- Each route requires one scope: query:write, jobs:read, evidence:read, graph:read, explain:read, or metrics:read. Missing, malformed or unknown keys get 401 with WWW-Authenticate; a valid key without the scope gets 403.
- /healthz and /readyz are open because load-balancer and container health checks can't send credentials. They return only fixed status words and check names.
- Logs contain the principal ID, never the Authorization header, the Idempotency-Key, query parameter values or request bodies.

ASSUMPTIONS
- Plan for delivering the secret: the ECS task definition's `secrets` block (owned by infra) injects the secret value into an environment variable, and the service reads that variable; no Secrets Manager SDK is needed. I have not verified this against AWS docs this run.
- The JRE base image (eclipse-temurin 17 JRE) includes the jdk.httpserver module. I have not verified this; build-engineer should run `java --list-modules` in the image.
- Evidence lookups require `bundleId` or `queryId` as a query parameter. An item's score and text depend on the bundle, and no lookup by evidence ID alone exists yet.
- The neighbor cursor is validated, not cryptographically keyed: a checksum plus a check that its parameters match the request plus offset bounds. A forged cursor can therefore only address a page of the same bounded neighborhood.

RISKS
- I couldn't check any AWS service limit against current documentation: I have no AWS-docs or web tool. Unverified items: ALB idle timeout (default 60 s), the fact that ALB health checks can't send headers, ECS `secrets` injection, and ECS container health checks.
- The JDK HTTP server has no default slow-request timeout. The plan is to set `sun.net.httpserver.maxReqTime`/`maxRspTime` from configuration in the main classes, once the config contract exists.
- When admission control refuses a request, the response is written on the server's accepting thread, so a very slow client could hold that thread briefly.
- Graph paging is offset-based on top of the existing template. Each page reads offset + pageSize + 1 rows, capped at the configured result bound, and a neighborhood larger than that bound is flagged with truncatedAtBound. Keyset paging needs storage.
- During testing the format hook (`sbt --client scalafmtOnly`) once left a newly written file (JsonBody.scala) empty. I rewrote the file; sbt check is green.

MANUAL ACTION REQUIRED: None from the human for this step. The orchestrator needs to route the dependencies below.

BLOCKED-ON OWNER: domain-engineer, storage-engineer, build-engineer, rag-engineer (one small item).

BLOCKED-ON EVIDENCE (everything I need, listed once)

domain-engineer (modules/core):
1. New config section `servicesRuntime` in ScholarChainConfig. Every key is required, nothing is defaulted, and unknown keys are rejected.
   - `binding.graphRunId` and `binding.erRunId`: environment placeholders, each a RunId.
   - `binding.metricVersion`: literal VersionLabel. GraphBinding sources come from `runLedger.getManifest(graphRunId)`.
   - `auth.apiKeysEnvVar`: literal, matching `[A-Z][A-Z0-9_]{0,127}`.
   - `metricsEnabled`: boolean.
   - `http.maxBodyBytes` 256..1048576; `http.drainSeconds` 0..120; `http.maxRequestSeconds` 1..300; `http.host`: literal.
   - For each of query, jobs, evidence, graph, explain:
     - `port` 1..65535
     - `workerThreads` 1..512
     - `queueCapacity` 1..10000
     - `dependencyConcurrency` 1..1024
     - `dependencyQueue` 0..10000
     - `timeoutMs` 1..300000
     - `breaker.failureThreshold` 1..100
     - `breaker.openMs` 100..600000
     - `breaker.halfOpenMaxCalls` 1..10
     - `readinessProbeTimeoutMs` 1..10000
   - Query-specific:
     - `query.maxQuestionCodePoints` 1..10000
     - `query.minTimeoutMs`, `query.defaultTimeoutMs`, `query.maxTimeoutMs`, with min ≤ default ≤ max and default > `operations.synchronousDeadlineMs`
     - `query.idempotencyTtlSeconds` 3600..2592000
     - `query.jobTtlSeconds` 3600..34560000
     - `query.jobQueueName`: placeholder
     - `query.workerConcurrency` 1..64
   - `graph.defaultPageSize` and `graph.maxPageSize`: 1..`retrieval.graphLimit`, with default ≤ max.
   - `evidence.maxContentCodePoints` 0..20000.
2. `JobId`: grammar `job-[0-9A-Za-z][0-9A-Za-z-]{0,63}` plus `fromUuid`.
3. `QueryJob` record, schema `query-job-v1`. Fields:
   - jobId, queryId, principalId (`[a-z0-9][a-z0-9-]{0,63}`)
   - questionHash (ContentHash)
   - state, a QueryJobState enum: QUEUED, RUNNING, SUCCEEDED, FAILED
   - stage: Option, a QueryAuditRecord stage name
   - attempt ≥ 1
   - createdAt, updatedAt, startedAt (Option), finishedAt (Option): UTC instants in recordedAt format
   - error: Option[QueryJobError(code `[A-Z][A-Z0-9_]{0,63}`, message ≤ 300 code points with no control characters, retryable)]
   - version: Long ≥ 0
   Rules:
   - error is present exactly when state is FAILED.
   - finishedAt is present exactly when the state is terminal; startedAt is present unless QUEUED.
   - Timestamps never go backwards.
   - Allowed transitions: QUEUED→RUNNING, RUNNING→SUCCEEDED|FAILED|QUEUED (retry, attempt+1).
4. `IdempotencyRecord`, schema `idempotency-record-v1`. Fields:
   - principalId
   - operation (literal "POST /v1/query")
   - keyHash: ContentHash of the key (never the raw key)
   - requestHash: ContentHash of the canonical body
   - queryId, jobId (Option), mode (SYNC or ASYNC)
   - state: IN_PROGRESS or COMPLETED
   - createdAt, expiresAt (epoch seconds, greater than createdAt)
   Also an `IdempotencyRecordId`: sha256 over ["scholarchain:idempotency:v1", principalId, operation, keyHash].
5. `QueryJobMessage`, schema `query-job-message-v1`. Fields: jobId, queryId, principalId, question (1..maxQuestionCodePoints), questionHash (must equal ContentHash.ofText(question)), enqueuedAt, attempt.

storage-engineer (modules/storage, each with an in-memory fake and contract tests):
1. `QueryJobLedgerRepository`, on a new logical table QueryJob with TTL attribute `expiresAt`:
   - `create(job): Either[StorageError, WriteOutcome]`: conditional attribute_not_exists; an identical record returns Unchanged, a different one returns Conflict.
   - `get(jobId): Either[StorageError, Option[QueryJob]]`: verifies the payload hash.
   - `transition(current, next): Either[StorageError, QueryJob]`: conditional on version; uses core's transition rules; a lost race returns ConditionFailed.
2. `IdempotencyRepository`:
   - `claim(rec): Either[StorageError, ClaimOutcome]`, where ClaimOutcome is Claimed or Existing(record). Conditional on not existing or expired.
   - `complete(rec, queryId, jobId): Either[StorageError, IdempotencyRecord]`: conditional on IN_PROGRESS.
   - `get(principalId, keyHash)`.
3. `QueryJobQueue` built on MessageQueue: `enqueue(QueryJobMessage)`, `receive(max, waitSeconds)`, `ack`, plus an SQS adapter. Its bounds go through the servicesRuntime config.
4. Lookup by evidence ID alone: a sparse GSI `byEvidence` (evidenceId → bundleId, KEYS_ONLY) and `EvidenceBundleRepository.evidenceItemById(evidenceId): Either[StorageError, Option[(String, EvidenceItem)]]`, returning the first committed bundle in IdOrdering. Only needed if the API must work without bundleId/queryId.
5. Graph:
   - `GraphReader.neighborsPage(nodeId, edgeTypes: Set[GraphEdgeType], window: Option[TimeWindow], policyVersion, depth 1..maxDepth, after: Option[NeighborKey], limit 1..maxLimit): Either[StorageError, NeighborPage(items: Vector[NeighborHit(nodeId, label, edgeType, edgeId, hops, props)], last: Option[NeighborKey])]`. One constant template per (edge type, depth), keyset paging, InMemoryGraph support.
   - `GraphReader.node(nodeId)` for Venue, Institution and Topic labels.

build-engineer:
1. BuildPolicy.checkGraph currently requires plain compile edges between modules. Allow the services Test-scope edges `rag % "compile->compile;test->test"` and `storage % "compile->compile;test->test"`, so the gate's end-to-end test can drive POST /v1/query through the real CollaborationWorkflow with rag's WorkflowHarness, WorkflowWorld and EchoModel fixtures. The services jar is unaffected: Test scope only, so verifyServicesJar doesn't change.
2. Verify that jdk.httpserver is present in the services image (`docker run --rm <image> java --list-modules | grep jdk.httpserver`).

rag-engineer:
1. A stage-progress hook so the Jobs API can report the current stage: `CollaborationWorkflow.run(queryId: String, question: String, progress: StageListener): Either[WorkflowError, WorkflowResult]`, with `trait StageListener { def stageCompleted(stage: String, millis: Long): Unit }`. It is called synchronously at each `mark`; exceptions thrown by the listener are swallowed; stage names follow isStageName.
2. Optional, not blocking: per-query plan overrides (window, graphLimit, vectorLimit, maxPathDepth), clamped to the configured bounds. Until this exists those constraints stay 422.

After these land, my rerun would:
- add the idempotency layer (same key and same body replays the original answer via CollaborationWorkflow.servableAnswer without rerunning, which a test checks; same key with a different body gets 409);
- add the async path: 202 with a job reference, a query-worker main that consumes the queue, and the Jobs API with state, timestamps, stage, error and result link;
- write the six main classes (QueryApiMain, JobsApiMain, EvidenceApiMain, GraphApiMain, ExplainApiMain, QueryWorkerMain), composed from AwsStorage.ports / graphExecutor, BedrockEmbedder, BedrockConverseModel and servicesRuntime;
- add the real-workflow end-to-end test: POST /v1/query, then /v1/evidence, then /v1/explain.

NEXT GATE: Route the dependencies above to their owners in fresh contexts, rerun service-engineer, then code-reviewer reviews the whole phase diff and the human ratifies.
```
