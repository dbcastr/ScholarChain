# ScholarChain REST API reference

Owner: documentation-engineer (Phase 17). This reference is taken from the route definitions in
`modules/services`, not from the course specification. The specification's minimum surface is in
`docs/assignment/scholarchain-spec.md` section "REST API contract"; the differences are listed at
the end of this file.

No machine-readable OpenAPI document exists in the repository. This file and the frozen wire
examples under
[`modules/services/src/test/resources/scholarchain/services/wire/`](../modules/services/src/test/resources/scholarchain/services/wire/)
are the API specification. `WireContractSuite`
([`modules/services/src/test/scala/scholarchain/services/api/WireContractSuite.scala`](../modules/services/src/test/scala/scholarchain/services/api/WireContractSuite.scala))
checks those examples against the codecs on every `sbt check`.

## 1. Services and routing

One image holds six process entry points
([`Mains.scala`](../modules/services/src/main/scala/scholarchain/services/Mains.scala)). Each API
service mounts only its own routes plus the operations routes
([`ApiAssembly.scala`](../modules/services/src/main/scala/scholarchain/services/runtime/ApiAssembly.scala)).

| Service | Main class | Port | ALB path patterns | Routes |
|---|---|---|---|---|
| query-api | `scholarchain.services.QueryApiMain` | 8081 | `/v1/query`, `/v1/query/*` | `POST /v1/query` |
| jobs-api | `scholarchain.services.JobsApiMain` | 8082 | `/v1/jobs/*` | `GET /v1/jobs/{jobId}`, `GET /v1/jobs/{jobId}/result` |
| evidence-api | `scholarchain.services.EvidenceApiMain` | 8083 | `/v1/evidence/*` | `GET /v1/evidence/{evidenceId}` |
| graph-api | `scholarchain.services.GraphApiMain` | 8084 | `/v1/graph/*` | `GET /v1/graph/nodes/{nodeId}`, `GET /v1/graph/nodes/{nodeId}/neighbors` |
| explain-api | `scholarchain.services.ExplainApiMain` | 8085 | `/v1/explain/*` | `GET /v1/explain/{queryId}` |
| query-worker | `scholarchain.services.QueryWorkerMain` | none | none | no HTTP routes (consumes the query-job SQS queue) |

Every API service also serves `GET /healthz`, `GET /readyz` and, when `servicesRuntime.metricsEnabled`
is true, `GET /metrics`
([`Routes.scala`](../modules/services/src/main/scala/scholarchain/services/routes/Routes.scala),
`OpsRoutes`).

Sources: ports from `servicesRuntime.<service>.port` in
[`infra/config/scholarchain-config-course.yaml`](../infra/config/scholarchain-config-course.yaml);
path patterns and main classes from `local.services` in
[`infra/terraform/locals.tf`](../infra/terraform/locals.tf); the ALB listener rule in
[`infra/terraform/ingress.tf`](../infra/terraform/ingress.tf).

**Exposure.** The Application Load Balancer forwards only the `/v1/...` path patterns above, over
HTTPS. `/healthz` is used by the target-group health check. `/readyz` and `/metrics` are not
reachable through the ALB (human decision recorded in
[`scripts/README.md`](../scripts/README.md), "Known limitation: readiness through the ALB is
inferred").

**What ran in the cloud.** In every recorded deployment that lists service counts, graph-api had a
desired count of 0, so the graph routes were never served in the cloud. They are covered by tests
only (`GraphRoutesSuite`, `GraphNeighborsSuite`). The last deployment ran query-api, jobs-api,
evidence-api, explain-api and query-worker at 1 task each
([`reports/deployments/20261126T075813Z-b4ac4421c8a4/deployment-report.md`](../reports/deployments/20261126T075813Z-b4ac4421c8a4/deployment-report.md)).
The `ASYNC` query mode appears in no archived cloud request; it is covered by `JobsRoutesSuite`,
`QueryRoutesSuite` and `QueryWorkerSuite`.

## 2. Common behavior

### 2.1 Authentication and scopes

- `Authorization: Bearer <key>`. A key is 32 to 512 characters of `[A-Za-z0-9._~+/=-]`. Anything
  else is treated as malformed and is never hashed, logged or echoed
  ([`ApiKeys.scala`](../modules/services/src/main/scala/scholarchain/services/auth/ApiKeys.scala)).
- The services hold only SHA-256 digests of keys, in an `api-keys-v1` document that ECS injects
  from AWS Secrets Manager into the variable named by `servicesRuntime.auth.apiKeysEnvVar`
  (`SCHOLARCHAIN_API_KEYS_DOCUMENT`). Comparison is constant time.
- Each route requires exactly one scope:

| Scope | Routes |
|---|---|
| `query:write` | `POST /v1/query` |
| `jobs:read` | `GET /v1/jobs/{jobId}`, `GET /v1/jobs/{jobId}/result` |
| `evidence:read` | `GET /v1/evidence/{evidenceId}` |
| `graph:read` | `GET /v1/graph/nodes/{nodeId}`, `GET /v1/graph/nodes/{nodeId}/neighbors` |
| `explain:read` | `GET /v1/explain/{queryId}` |
| `metrics:read` | `GET /metrics` |
| none | `GET /healthz`, `GET /readyz` |

A missing, malformed or unknown key gives `401 UNAUTHENTICATED` with
`WWW-Authenticate: Bearer realm="scholarchain"`. A valid key without the route's scope gives
`403 FORBIDDEN` with detail `{"field":"scope","issue":"<scope>"}`
([`Pipeline.scala`](../modules/services/src/main/scala/scholarchain/services/http/Pipeline.scala)).

**Principal scoping.** Jobs and explain records are visible only to the principal that created
them. Another principal's job or query gets the same `404` as an unknown one, so IDs cannot be
probed across principals (`JobService`, `ExplainService`). Evidence items are shared by ID and by
`bundleId`; the `queryId` scope of the evidence route is principal-scoped like explain
([`ReadServices.scala`](../modules/services/src/main/scala/scholarchain/services/app/ReadServices.scala)).

### 2.2 Request pipeline and headers

Every request goes through the same pipeline (`HttpPipeline` in `Pipeline.scala`):

1. Request and trace IDs. The request ID is the client's `X-Request-Id` when it matches
   `[A-Za-z0-9][A-Za-z0-9._:-]{0,127}`, otherwise `req-<32 hex>`. The trace ID is the `Root` of
   `X-Amzn-Trace-Id`, else the trace ID of a W3C `traceparent`, else a generated
   `1-<8 hex>-<24 hex>` ([`RequestIds.scala`](../modules/services/src/main/scala/scholarchain/services/http/RequestIds.scala)).
2. Target parsing and routing. Unknown path: `404 NOT_FOUND`. Known path, wrong method:
   `405 METHOD_NOT_ALLOWED` with `Allow`.
3. Authentication and authorization (2.1).
4. The route handler. An exception becomes `500 INTERNAL`; its message is not returned.
5. Response headers on every response: `X-Request-Id`, `X-Trace-Id`, `Cache-Control: no-store`,
   `X-Content-Type-Options: nosniff`.
6. One structured access-log line (service, IDs, method, route template, status, error code,
   latency, principal ID). Headers, query values, bodies and exception messages are never logged.

A repeated query parameter is `400 INVALID_REQUEST` with detail `<name>: repeated`
([`Router.scala`](../modules/services/src/main/scala/scholarchain/services/http/Router.scala)).

### 2.3 Error model (`error-v1`)

Every error response has this body
([`ApiError.scala`](../modules/services/src/main/scala/scholarchain/services/http/ApiError.scala)):

```json
{"schemaVersion":"error-v1",
 "error":{"code":"INVALID_REQUEST","status":400,"message":"the query request is invalid",
          "retryable":false,"requestId":"req-...","traceId":"1-...",
          "details":[{"field":"question","issue":"must not be blank"}]}}
```

`message` is a fixed sentence chosen by the services. It never carries downstream error text,
configuration values, credentials or request payloads. The closed set of codes:

| Code | HTTP | Retryable | Raised when |
|---|---|---|---|
| `INVALID_JSON` | 400 | no | body is not JSON |
| `INVALID_REQUEST` | 400 | no | wrong shape, unknown or mistyped field, malformed ID, out-of-range parameter |
| `UNAUTHENTICATED` | 401 | no | missing, malformed or unknown bearer key |
| `FORBIDDEN` | 403 | no | key lacks the route's scope |
| `NOT_FOUND` | 404 | no | unknown path, or the resource does not exist for this principal |
| `METHOD_NOT_ALLOWED` | 405 | no | path exists with another method |
| `IDEMPOTENCY_CONFLICT` | 409 | no | `Idempotency-Key` reused with a different body |
| `IDEMPOTENCY_IN_PROGRESS` | 409 | yes | a request with the same key is still running |
| `PAYLOAD_TOO_LARGE` | 413 | no | body above `servicesRuntime.http.maxBodyBytes` |
| `UNSUPPORTED_MEDIA_TYPE` | 415 | no | POST body is not `application/json` |
| `UNSUPPORTED_CONSTRAINT` | 422 | no | a valid but unsupported option (see 3.1 and 3.6) |
| `INTERNAL` | 500 | yes | unexpected failure |
| `DEPENDENCY_FAILED` | 502 | yes | a store or model call failed |
| `OVERLOADED` | 503 | yes | the service's worker queue is full |
| `CIRCUIT_OPEN` | 503 | yes | a dependency circuit breaker is open |
| `NOT_READY` | 503 | yes | the service is not ready |
| `TIMEOUT` | 504 | yes | the request did not finish within its time limit |

`OVERLOADED`, `CIRCUIT_OPEN`, `NOT_READY` and `IDEMPOTENCY_IN_PROGRESS` also carry `Retry-After: 1`.

### 2.4 Limits

| Limit | Value | Source |
|---|---|---|
| Path length | 2048 characters | `Target.MaxPathLength`, [`Http.scala`](../modules/services/src/main/scala/scholarchain/services/http/Http.scala) |
| Query string | 4096 characters, at most 32 parameters | `Http.scala` |
| Request body | 65536 bytes (code range 256..1048576) | `servicesRuntime.http.maxBodyBytes`; [`JdkHttpServer.scala`](../modules/services/src/main/scala/scholarchain/services/http/JdkHttpServer.scala) |
| Question length | 2000 code points | `servicesRuntime.query.maxQuestionCodePoints` |
| Query time limit (`constraints.timeoutMs`) | 23000..45000 ms, default 25000 | `servicesRuntime.query.minTimeoutMs`, `maxTimeoutMs`, `defaultTimeoutMs` |
| Workflow deadline | 21000 ms | `operations.synchronousDeadlineMs` |
| Per-service store time limit | query 3000, jobs 2500, evidence 2500, graph 4000, explain 6000 ms | `servicesRuntime.<service>.timeoutMs` |
| Evidence content | 4000 code points (`contentTruncated` says whether it was cut) | `servicesRuntime.evidence.maxContentCodePoints` |
| Neighbor page size | default 25, at most 100 | `servicesRuntime.graph.defaultPageSize`, `maxPageSize` |
| Neighbor depth | 1 | `LoadedGraphSchema.MaxNeighborDepth`, [`GraphQueries.scala`](../modules/storage/src/main/scala/scholarchain/storage/neptune/GraphQueries.scala) |
| Neighbor cursor | at most 3072 characters | `NeighborCursor.MaxLength`, [`GraphService.scala`](../modules/services/src/main/scala/scholarchain/services/app/GraphService.scala) |
| `Idempotency-Key` | 1..128 visible ASCII characters | [`Idempotency.scala`](../modules/services/src/main/scala/scholarchain/services/app/Idempotency.scala) |
| Idempotency window | 86400 s | `servicesRuntime.query.idempotencyTtlSeconds` |
| Job retention | 604800 s | `servicesRuntime.query.jobTtlSeconds` |
| Workers and queue per service | query 32 threads / 200 queued; others 16 / 100 | `servicesRuntime.<service>.workerThreads`, `queueCapacity` |

All configuration values are from
[`infra/config/scholarchain-config-course.yaml`](../infra/config/scholarchain-config-course.yaml)
(the deployed course configuration, a copy of the 10k input). The ALB idle timeout is 130 s
([`infra/terraform/ingress.tf`](../infra/terraform/ingress.tf)).

## 3. Routes

### 3.1 `POST /v1/query`

Scope `query:write`. Body `query-request-v1`
([`Wire.scala`](../modules/services/src/main/scala/scholarchain/services/api/Wire.scala),
`QueryRequest`); unknown keys are rejected and JSON types are checked strictly
(`QueryRequest.shapeErrors`).

| Field | Type | Required | Rule |
|---|---|---|---|
| `question` | string | yes | not blank, at most 2000 code points, no control characters other than tab, CR, LF |
| `mode` | `"SYNC"` or `"ASYNC"` | no (default `SYNC`) | |
| `constraints.timeoutMs` | integer | no | 23000..45000; otherwise `400 INVALID_REQUEST` |
| `constraints.window`, `graphLimit`, `vectorLimit`, `maxPathDepth` | | no | part of the contract, but setting any of them gives `422 UNSUPPORTED_CONSTRAINT` (`constraints.<field>: unsupported`). State the window in the question instead |

Optional header `Idempotency-Key`. With a key, a replay of the same body by the same principal
within the idempotency window returns the stored result with `Idempotent-Replayed: true` and the
same `queryId`. The same key with another body gives `409 IDEMPOTENCY_CONFLICT`; a key still in
progress gives `409 IDEMPOTENCY_IN_PROGRESS`. The raw key is never stored; the record ID is
`idem-<hex64>` over principal, operation and the key's hash
([`StableIds.scala`](../modules/core/src/main/scala/scholarchain/core/ids/StableIds.scala),
`IdempotencyRecordId`).

Responses:

| Status | Body | When |
|---|---|---|
| 200 | `query-response-v1`: `schemaVersion`, `queryId` (`qry-...`), `mode`, `status`, `answer` (`answer-response-v1`), `links.explain`, `links.evidence[]` | `SYNC` |
| 202 | `job-reference-v1`: `jobId` (`job-...`), `queryId`, `mode`, `state`, `links.job`, `links.result`, `links.explain`; header `Location: /v1/jobs/{jobId}` | `ASYNC` |
| 400, 401, 403, 409, 413, 415, 422, 500, 502, 503, 504 | `error-v1` | see 2.3 |

The answer (`AnswerResponse` in
[`Runtime.scala`](../modules/core/src/main/scala/scholarchain/core/model/Runtime.scala)) holds
`abstained`, `summary`, `claims[]` (each `claimId`, `text`, `evidenceIds`, `verificationStatus`
one of `VERIFIED`, `PARTIALLY_SUPPORTED`, `UNSUPPORTED`, `CONFLICTING`, and `uncertainty`, which is
required for every status other than `VERIFIED`), `evidenceBundleId`, `evidenceIds` and
`provenance` (`graphRunId`, `plannerVersion`, `promptVersions`, `modelIds`, `answerHash`). Every
evidence ID a claim cites must be in `evidenceIds`; core's validator rejects any other answer.
`links.evidence[i]` is `/v1/evidence/{id}?bundleId={evidenceBundleId}`.

An abstention is a 200 with `abstained: true`, no unsupported claim, and a summary that lists the
reasons. Example: question q31 of the e0 run asked about a researcher name that does not exist and
got `abstained: true` with "'Zorvath Quillenbeck' is NOT_FOUND: no researcher with this name in
the entity-resolution outputs"
([`experiments/e0-fused-retrieval/raw/e0-fused-retrieval-p15-10k-07-r1/responses.jsonl`](../experiments/e0-fused-retrieval/raw/e0-fused-retrieval-p15-10k-07-r1/responses.jsonl)).

### 3.2 `GET /v1/jobs/{jobId}`

Scope `jobs:read`. `jobId` must match `job-[0-9A-Za-z][0-9A-Za-z-]{0,63}` (`400` otherwise).
Response `200 job-status-v1`: `jobId`, `queryId`, `state` (`query-job-v1` state), `stage` (last
workflow stage reported), `attempt`, `createdAt`, `updatedAt`, `startedAt`, `finishedAt`, `error`
(FAILED only, fixed text) and `links`. The question is never returned. Unknown job, or a job of
another principal: `404 NOT_FOUND` (`JobService` in
[`JobService.scala`](../modules/services/src/main/scala/scholarchain/services/app/JobService.scala)).

### 3.3 `GET /v1/jobs/{jobId}/result`

Scope `jobs:read`. Response `job-result-v1` (`jobId`, `queryId`, `state`, `answer`, `error`,
`links`):

| Job state | Status | Body |
|---|---|---|
| `SUCCEEDED` | 200 | the audited answer and its links |
| `QUEUED`, `RUNNING` | 202 with `Retry-After: 1` | no answer yet |
| `FAILED` | 200 | the job error, no answer |

### 3.4 `GET /v1/evidence/{evidenceId}`

Scope `evidence:read`. `evidenceId` must match `ev-<64 hex>`. Optional query parameters, at most
one of them (both: `400`):

| Parameter | Format | Effect |
|---|---|---|
| `bundleId` | `bundle-<64 hex>` | the item exactly as that bundle cited it (with that bundle's score) |
| `queryId` | `qry-...` | resolved to the query's bundle through its audit record; principal-scoped |
| neither | | the item from the first committed bundle that cites it |

Response `200 evidence-response-v1`: `evidenceId`, `bundleId`, `evidenceType`, `deterministic`,
`referenceId`, `researcherIds`, `workId`, `window`, `sourceUri`, `sourceRecordIds`, `provenance`
(`sources[]` of dataset and snapshot, `sourceRecordIds`, `runId`, `producer`, `producerVersion`,
`contentHash`), `graphPath` (graph-path evidence), `textPointer` (`chunkId`, `sourceUri`; semantic
evidence), `score`, `content` (compact supporting content, at most 4000 code points) and
`contentTruncated`. Content is data, never instructions. `404` when no committed bundle has the
item.

### 3.5 `GET /v1/explain/{queryId}`

Scope `explain:read`. Response `200 explain-response-v1` built only from the query's
`query-audit-v2` record, its stored `QueryPlan` and its stored bundle's scores: `recordedAt`,
`questionHash`, `plannerVersion`, `plan`, `operations`, `identityOutcomes`, `stagesExecuted[]`
(stage and milliseconds), `stageVersions`, `promptVersions`, `schemaVersions`, `modelIds`,
`modelAttempts`, `graphRunId`, `graphPolicyVersion`, `metricVersions`, `evidence` (graph,
semantic and omitted evidence IDs), `scoreComponents`, `counters` (evidence items, model attempts,
tokens, latency, claims, issues), `verification` (`abstained`, `answerHash`, per-claim verdicts)
and `issues`. There is no field for prompt text, model replies or reasoning; the audit never
records them. An audit not recorded for the caller, or a legacy `query-audit-v1` record, gives the
same `404` as a missing one.

### 3.6 `GET /v1/graph/nodes/{nodeId}` and `GET /v1/graph/nodes/{nodeId}/neighbors`

Scope `graph:read`. Not served in any recorded cloud deployment (section 1).

- `nodeId` must be the stable ID of a loaded node label: Researcher, AuthorMention, Work, Venue,
  Institution or Topic (`400` otherwise; `404` when absent).
- Node response `200 graph-node-v1`: `nodeId`, `nodeType`, `properties` (scalars as strings).
- Neighbors parameters (`GraphService.neighbors`):

| Parameter | Rule |
|---|---|
| `edgeType` (repeatable) | default: every loaded type (`COAUTHORED_WITH`, `AUTHORED`, `RESOLVES_TO`, `PUBLISHED_IN`, `AFFILIATED_WITH`, `HAS_TOPIC`). Unknown: `400`. Known but not loaded (`DERIVED_FROM`, `SUPPORTED_BY`): `422` |
| `window` | `YYYY-YYYY`, only together with `COAUTHORED_WITH` (`400` otherwise); a window the graph was not built for is `422` (course windows: `1936-2026`, `2003-2014`, `2015-2026`, from `graph.windows`) |
| `depth` | 1..1 |
| `pageSize` | 1..100, default 25 |
| `cursor` | opaque, bound to the request (node, window, edge types, depth, page size); another request's cursor is `400` |

- Neighbors response `200 graph-neighbors-v1`: `nodeId`, `window`, `edgeTypes`, `depth`,
  `pageSize`, `items[]` (`nodeId`, `nodeType`, `edgeType`, `edgeId`, `direction` `OUT`/`IN`/
  `UNDIRECTED`, `hops`, `edgeProperties` including the loader's `sc_` provenance properties,
  `nodeProperties`) and `nextCursor` (null on the last page). Every read is one bounded,
  parameterized openCypher template (`node-by-id-v1`, `neighbors-page-v1`,
  `neighbors-page-window-v1`).

### 3.7 Operations routes

| Route | Auth | Response |
|---|---|---|
| `GET /healthz` | none | `200 health-v1` `{"schemaVersion":"health-v1","service":"<id>","status":"UP"}` |
| `GET /readyz` | none | `readiness-v1` with `status` and `checks[]` (name, status); `200` when `READY`, `503` otherwise |
| `GET /metrics` | `metrics:read` | Prometheus text, present only when `metricsEnabled` (true in the course file) |

Frozen examples: `health-v1.json` and `readiness-v1.json` in the wire directory.

## 4. Recorded examples (archived cloud evidence)

The cloud environment was destroyed on 2026-11-27
([`reports/deployments/cleanup/20261127T044752Z/inventory-after-summary.md`](../reports/deployments/cleanup/20261127T044752Z/inventory-after-summary.md)).
None of these calls was replayed in Phase 17. The host is shown as `<api-host>`; the real host is
in the archived evidence. Keys are never recorded.

### 4.1 Smoke test of the last deployment (b4ac442, 2026-11-26)

From [`reports/deployments/20261126T075813Z-b4ac4421c8a4/smoke-test.json`](../reports/deployments/20261126T075813Z-b4ac4421c8a4/smoke-test.json)
(`smoke-test-v4`, 77 results, 0 failures, checked 2026-11-26T08:03:36Z):

```text
POST https://<api-host>/v1/query
Authorization: Bearer <SCHOLARCHAIN_SMOKE_API_KEY>
Idempotency-Key: smoke-b4ac4421c8a4-20261126T080321Z-318068
Content-Type: application/json

{"question":"Who are the top 5 researchers with the most distinct coauthors between 2015 and 2026?",
 "mode":"SYNC","constraints":{"timeoutMs":25000}}
```

| Check | Recorded result |
|---|---|
| Q1 | 200, `queryId` `qry-59aca681-8964-4a5a-97a3-5beea7442cff`, abstained false |
| Q2 | 5 claims, 5 citing evidence, no cited ID missing from `evidenceIds` |
| E1 | `GET /v1/evidence/ev-73eb6d76...?bundleId=bundle-4c53942e...` 200 with provenance |
| X1 | `GET /v1/explain/{queryId}` 200; executed plan graphLimit 5, vectorLimit 5, maxPathDepth 6, window 2015-2026 |
| I1 | replay 200, `Idempotent-Replayed: true`, same `queryId` and answer hash `sha256:45fbe7ba...` |
| I2 | same key, other body: 409 `IDEMPOTENCY_CONFLICT` |
| ERR | blank question: 400 `INVALID_REQUEST` on field `question` |
| H1, H2 | unauthenticated `GET /v1/jobs/{id}` 401; authenticated unknown job 404 |

`smoke-test.json` stores the request and these summaries, not the full response bodies.

### 4.2 Full response bodies (experiment e0, same deployment)

[`experiments/e0-fused-retrieval/raw/e0-fused-retrieval-p15-10k-07-r1/`](../experiments/e0-fused-retrieval/raw/e0-fused-retrieval-p15-10k-07-r1/)
was recorded against the same deployment (its `run-record.json` binds
`reports/deployments/20261126T075813Z-b4ac4421c8a4/outputs.json`) and keeps the bodies, with the
API host relativized. Question q02, "Who are the top 5 researchers by number of coauthors between
1936 and 2026?", abridged from `responses.jsonl`:

```json
{"schemaVersion":"query-response-v1","queryId":"qry-c7946149-522c-4f3e-962e-1df1d6932965",
 "mode":"SYNC","status":"COMPLETED",
 "links":{"explain":"/v1/explain/qry-c7946149-522c-4f3e-962e-1df1d6932965","evidence":["... 5 links ..."]},
 "answer":{"schemaVersion":"answer-response-v1","abstained":false,
   "summary":"Verified: orcid:0000-0002-7547-7204 ranks 1 with 237 distinct coauthors in 1936-2026. ...",
   "claims":[{"claimId":"claim-1",
              "text":"orcid:0000-0002-7547-7204 ranks 1 with 237 distinct coauthors in 1936-2026.",
              "evidenceIds":["ev-cfad4fd908f5ef2949cb4a1325b00809bd16acdf00276ec29d620a951c4389d0"],
              "verificationStatus":"VERIFIED","uncertainty":null},
             "... claims 2 to 5, all VERIFIED ..."],
   "evidenceBundleId":"bundle-54838b3bc06f9e4703c0a885d50cb0b1813b6e8d190731fb49472ec5ea6d12fd",
   "provenance":{"graphRunId":"run-ae9b974a679e96a4e4afe09036355e6c83d30df9c1bc19969ce1e15769559576",
                 "plannerVersion":"query-planner-v1","promptVersions":["answer-synthesis-v6"],
                 "modelIds":["us.anthropic.claude-haiku-4-5-20251001-v1:0"],
                 "answerHash":"sha256:a819bca9a56b795119793edbd9eeb8b6047396068e493c1472ee3b69a385f57d"}}}
```

The evidence item cited by claim-1 (`evidence.jsonl`, 200 in 144 ms, abridged):

```json
{"schemaVersion":"evidence-response-v1",
 "evidenceId":"ev-cfad4fd908f5ef2949cb4a1325b00809bd16acdf00276ec29d620a951c4389d0",
 "evidenceType":"METRIC_RECORD","deterministic":true,
 "referenceId":"metric-09d05074462f38874d5f50757523d6a34730866de35dd2def825f5dbfb9d579b",
 "researcherIds":["orcid:0000-0002-7547-7204"],"window":{"startYear":1936,"endYear":2026},
 "sourceUri":"dynamodb:researcher-metric-cache/R#orcid:0000-0002-7547-7204/R#run-ae9b974a...#M#graph-metrics-v1#W#1936-2026",
 "provenance":{"sources":[{"source":"crossref","snapshot":"2026-11-23"},{"source":"dblp","snapshot":"2026-10-03"},
                          {"source":"openalex","snapshot":"2026-11-23"},{"source":"orcid","snapshot":"2026-10-22"}],
               "sourceRecordIds":["orcid:0000-0002-7547-7204"],
               "runId":"run-ae9b974a679e96a4e4afe09036355e6c83d30df9c1bc19969ce1e15769559576",
               "producer":"spark.researcher-metrics","producerVersion":"graph-metrics-v1",
               "contentHash":"sha256:fbe476a131e518109216fa82e3676c12516c8aa656d45d7f30050cf3e601ef70"},
 "content":"{\"$type\":\"MetricFact\",...,\"distinctCoauthorCount\":237,...}","contentTruncated":false}
```

The explain record of the same query (`explain.jsonl`, 200 in 595 ms) shows the deterministic plan
(`operations: ["RESEARCHER_RANKING"]`, `rankingMetric: "DISTINCT_COAUTHOR_COUNT"`, window
1936-2026), ten stages from `query-planner` to `audit` (answer synthesis took 5802 ms of 5880 ms),
one model attempt, 5728 input and 1225 output tokens, and `verification.abstained: false`.

The e0 run is also the source of the retrieval and answer-quality results in
[`docs/evaluation.md`](evaluation.md). Of its 33 questions, 21 abstained; the evaluation reports
this as a negative result.

## 5. Differences from the specification's REST contract

| Specification item | Implementation |
|---|---|
| `POST /v1/query` with constraints (window, limits, path depth) | Route exists; only `timeoutMs` is applied. The other constraints are refused with `422 UNSUPPORTED_CONSTRAINT`, not ignored (`QueryService.validate`) |
| `GET /v1/jobs/{jobId}` | Implemented, plus `GET /v1/jobs/{jobId}/result` |
| `GET /v1/evidence/{evidenceId}` | Implemented, with the optional `bundleId` or `queryId` scope |
| `GET /v1/graph/nodes/{nodeId}/neighbors` | Implemented at depth 1 only, plus `GET /v1/graph/nodes/{nodeId}`; graph-api was never run in the cloud |
| `GET /v1/explain/{queryId}` | Implemented |
| OpenAPI contract | Not produced. This reference and the frozen wire examples stand in for it |
