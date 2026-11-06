# Phase 10 work order

Owning agent: `service-engineer` (`modules/services/**`). Possible prerequisite owners, routed only on `BLOCKED-ON`: `domain-engineer` (`modules/core/**`), `storage-engineer` (`modules/storage/**`), `rag-engineer` (`modules/rag/**`), `build-engineer` (build and packaging). Gate agents: `code-reviewer`, and the human architect. Source: the course specification, "Phase 10: expose the runtime through RESTful microservices".

```text
Use the service-engineer agent to implement ScholarChain RESTful microservices in Scala 3.

Required services:

1. Query API
- POST /v1/query
- Validate request.
- Create query ID and idempotency record.
- Start synchronous or asynchronous Graph-RAG workflow.
- Return answer or job reference.

2. Jobs API
- GET /v1/jobs/{jobId}
- GET /v1/jobs/{jobId}/result
- Report state, timestamps, stage, errors, and result link.

3. Evidence API
- GET /v1/evidence/{evidenceId}
- Return provenance, source record, source URI, graph path or text pointer, and compact supporting content.

4. Graph exploration API
- GET /v1/graph/nodes/{nodeId}
- GET /v1/graph/nodes/{nodeId}/neighbors
- Bound depth, edge types, result count, and timeout.

5. Explain and audit API
- GET /v1/explain/{queryId}
- Return QueryPlan, stages executed, prompt versions, model versions, evidence IDs, score components, counters, and verification status.
- Do not return hidden chain-of-thought.

6. Operations endpoints
- GET /healthz
- GET /readyz
- GET /metrics when the deployment model permits it

Required HTTP behavior:
- JSON request and response contracts.
- Path-based API versioning.
- Request IDs and trace IDs.
- Idempotency-Key support for POST operations.
- Pagination or cursoring for graph neighborhoods.
- Timeouts, bounded retries, and circuit breakers.
- Typed error model.
- Authentication and authorization appropriate to the course deployment.
- No secrets or raw credentials in responses or logs.
- Thin routes; application logic belongs in services and ports.

Required tests:
- Successful synchronous query.
- Asynchronous query path.
- Invalid JSON.
- Unsupported query constraint.
- Missing evidence.
- Idempotent repeated request.
- Timeout and downstream failure.
- Unauthorized request.
- Health and readiness distinction.
- Full query-to-evidence lifecycle with fakes.

Run sbt check.
Report route table, status-code mapping, timeout policy, dependency graph, authentication method, and exact test counts.
```

Gate (from the specification):

- Routes do not embed retrieval algorithms.
- Error responses include trace IDs.
- Health checks do not expose secrets.
- Request and response examples match contract tests.
- At least one end-to-end API test reaches an evidence-backed answer using bounded fixtures.

## Orchestrator sequencing

1. **service-engineer:** routes, REST models, error model, auth, idempotency, timeouts/retries/circuit breakers, health/readiness/metrics, runtime composition, per-service entry points, and API tests. Any `core`, `storage`, `rag`, or build dependency is returned once as `BLOCKED-ON` after all independent work is done.
2. **Prerequisite owners (only if blocked):** domain-engineer, storage-engineer, rag-engineer, and/or build-engineer, each in a fresh context, each with a repair record. Then service-engineer reruns in a fresh context.
3. **code-reviewer:** review of the whole phase diff. Findings are routed to owners.

Agents run sequentially because only one sbt process may run at a time on this machine.

## Orchestrator constraints added to every work order

### Repository state at the start of the phase

- Phase 9 is ratified and committed (`4525598` rag-engineer, `9c0eba2` human-gate). The tree is clean.
- `modules/services` is empty (only `.gitkeep`). The sbt project `services` depends on `core`, `storage`, `rag`; it has slf4j-api (compile) and logback-classic (Runtime) only, an assembly checked by `verifyServicesJar` (no Hadoop, Spark, Netty, or second AWS SDK HTTP client), and one image (`packaging/services/Dockerfile`) whose ECS task definition supplies the main class (for example `scholarchain.services.QueryApiMain`) as the container command.
- `modules/rag/.../workflow/CollaborationWorkflow.scala` is the library entry point: `run(queryId, question): Either[WorkflowError, WorkflowResult]`, `CollaborationWorkflow.servableAnswer(...)` (reads a stored answer and returns it only if servable, else `NotServable`), and constructors `fromStorage(...)` / `forErRun(...)`. `WorkflowError` codes: `INVALID_REQUEST`, `AUDIT_FAILED`, `ANSWER_WRITE_FAILED`, `INTERNAL`, and others in that file.
- `modules/core/.../model/Runtime.scala` and `Audit.scala` define `QueryPlan`, `EvidenceItem`, `EvidenceBundle`, `AnswerClaim`, `AnswerResponse`, `QueryAuditRecord`, `StageTiming`, `ModelAttempt`, `ClaimVerification`, `StageIssue`, `IdentityOutcome`. `core/config/RagRuntimeConfig.scala` and `ScholarChainConfig.scala` are the configuration contracts. Use these; do not create parallel records in `services`.
- `modules/storage` provides query audit (`dynamodb/QueryAudit.scala`), plan/answer persistence and evidence-bundle `put`/`get` (`dynamodb/Repositories.scala`), bounded parameterized graph templates and the `InMemoryGraph` fake (`neptune/GraphQueries.scala`, `neptune/InMemoryGraph.scala`), a `MessageQueue` port with an SQS adapter (`queue/`, `aws/SqsMessageQueue.scala`), retry helpers (`common/Retry.scala`), and service limits (`limits/ServiceLimits.scala`). As of this phase there is **no** query-job ledger and **no** idempotency-record port, and no lookup of a single evidence item by evidence ID outside its bundle; confirm by reading the code.

### Boundaries

- `services` depends on `core`, `storage`, `rag` only; it never imports `hadoop`, `entityResolution`, or `sparkAnalytics`. Routes are thin: they parse, validate, authenticate, call an application service, and map results to HTTP. No query planning, retrieval, fusion, graph traversal, or verification logic in `services`; graph access only through storage's allowlisted templates, answers only through rag's workflow.
- HTTP server: prefer the JDK built-in `com.sun.net.httpserver` (no new dependency, no Netty) and upickle for JSON. If you conclude a library is required, do not add it; return `BLOCKED-ON build-engineer` with the exact coordinates, scope, the reason, and its effect on `verifyServicesJar`.
- Each API (query, jobs, evidence, graph, explain) must be independently deployable and scalable: a separate main class per service in the one image, each with its own health/readiness, timeout, and concurrency configuration. The asynchronous path must not run a large graph expansion in the request thread of a fast endpoint.
- Any change to `modules/core/**` (for example a `QueryJob` record and job-state enum, an idempotency record, a services runtime configuration contract with ports, timeouts, concurrency, circuit-breaker and auth settings, REST wire contracts that belong in `core`) is `BLOCKED-ON domain-engineer` with exact fields, types, validation rules, and schema versions. Any storage port or template that does not exist (for example a job ledger and idempotency repository with DynamoDB conditional writes and in-memory fakes, single-evidence lookup, node lookup with bounded paged neighbors by edge type) is `BLOCKED-ON storage-engineer` with exact signatures and bounds. Any rag API change is `BLOCKED-ON rag-engineer`. Any build or packaging change is `BLOCKED-ON build-engineer`. Do all independent work first, then return `BLOCKED-ON` **once** listing every dependency together. Do not create stand-in copies of missing ports inside `services`.
- All environment-specific values (ports, timeouts, retry counts, breaker thresholds, page sizes, depth limits, auth secret references, table names) are configuration, never hardcoded. Auth credentials are referenced by Secrets Manager name/ARN in configuration and resolved at runtime; tests use local fakes. Never log or return secret values, Authorization headers, or Idempotency-Key values verbatim.

### Gate-driven requirements

- Every error response uses one typed error model and carries the request ID and trace ID; prove it in tests for 400, 401/403, 404, 409 (idempotency conflict: same key, different body), 422 (unsupported constraint), 429 or 503 (breaker open / overload), 504 (timeout), and 500.
- `/healthz` (liveness) and `/readyz` (dependency readiness) are distinct and tested: readiness fails when a required port is unavailable while liveness still passes; neither exposes configuration values, secrets, endpoints, or stack traces.
- Request and response examples are frozen as wire fixtures under `modules/services/src/test/**` and asserted by contract tests in both directions (decode then re-encode equals the fixture).
- At least one end-to-end API test drives `POST /v1/query` through a real in-process HTTP server and the real rag workflow over storage fakes and bounded fixtures (reuse rag's fixture graph/vectors/fake model where possible) to an evidence-backed answer, then follows its evidence IDs through `GET /v1/evidence/{id}` and `GET /v1/explain/{queryId}`.
- Idempotency: a repeated `POST` with the same key and body returns the original result without rerunning the workflow (assert the workflow ran once); same key with a different body is 409.
- Graph neighbors are paged with an opaque, tamper-evident or validated cursor; depth, edge types, page size, and timeout are bounded and tested at their limits.
- Explain returns only recorded audit fields; a test asserts no prompt bodies with reasoning, no hidden chain-of-thought, and no raw model transcripts are returned.

### Evidence, tests, and the cloud

- `sbt check` stays AWS-free and offline. No ScholarChain AWS infrastructure exists yet (Terraform is Phase 12, deployment Phase 14).
- Capture any service limits you rely on (for example ALB idle timeout, ECS health-check behavior, Secrets Manager caching) from current AWS documentation with URLs and the date read; mark anything unverified.
- Report the exact observed output of `sbt check`. A command is reported as passing only when its successful output was observed in that run. Only one sbt process may run at a time; machine memory is tight, so avoid parallel JVMs and shut down idle sbt servers.
- Do not commit, tag, or push. The human architect commits the phase.
