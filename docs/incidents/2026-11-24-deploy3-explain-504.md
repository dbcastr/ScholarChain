# Incident INC-20261124-deploy3-explain-504: explain-api 504 TIMEOUT failed the deploy 3 smoke test

Owner: incident-responder. Diagnosis only (read-only). No recovery action was executed by incident-responder; the automatic rollback had already run inside deploy.sh (deploy-engineer, agent-report-53).

Every finding is marked **VERIFIED** (observed in this diagnosis, with its source) or **UNVERIFIED** (inferred, or a documented default not checked in this build).

## 1. Identity

| Field | Value |
|---|---|
| Incident ID | INC-20261124-deploy3-explain-504 |
| Environment, account, Region | course, 577638354140, us-east-1 |
| Deployment | reports/deployments/20261124T041017Z-5960e0592a53/ (deploy 3, commit 5960e0592a53f09d8b1e6c93095a23f1956d546a, image digest sha256:c8a37b3a5474931b23ec8c5f5d728c0f9c2bceda04d88b9df091f1464d0a543f, plan f4b80cac..., result ROLLBACK_FAILED) |
| Failed checks | X1 (`GET /v1/explain/{queryId} -> 504; plan null ...`) and H4:explain-api (smoke-test.json, checkedAt 04:15:21Z) |
| Smoke query | qry-805b4473-4726-4246-94d6-1679dfd154f5 (Q1 200, 5 claims; bundle bundle-3e51bc32a72e9bf70c25f06c95075db8283ce88274871a324be97eebe84d0a0e) |
| Failing request | requestId req-963b257bcb1da15c48d65175915ce050, traceId 1-6b050f55-097ea8573ecd33a027d23d9a, principal smoke-test |
| Serving task | explain-api task 5bfcc7b2d2894b04a29c6a6f14187b4d, task definition scholarchain-course-explain-api:16 (256 CPU units, 512 MiB) |
| Comparison (deploy 2, passed) | requestId req-9e67b2b0c040fc9a54dc10f0cc98249c, traceId 1-6b04d563-29020d852dd64e1c50fa26f1, task dd50556ceae24346bf25c8a0197f05cd, :15, 200 in 1944 ms |
| Trace store | X-Ray BatchGetTraces returns no trace for either trace ID. The trace ID only correlates the ALB and application log lines; no per-call timing exists (VERIFIED) |

## 2. Start, end, detection, impact

- **Start:** 2026-11-24T04:15:17.569Z, the start of the failing explain request (log time 04:15:20.247Z minus latencyMs 2678). (VERIFIED, `/scholarchain/course/ecs/explain-api`)
- **End:** 2026-11-24T04:19:53Z, when the automatic rollback finished and all 6 services were steady on `:15` (f8b4c93). The rolled-back explain task b34ec746cfce49018d0003bae41b90f7 began listening at 04:16:47.672Z. (VERIFIED, ECS DescribeServices and explain-api log; deployment-report.md)
- **Detection source:** the deploy.sh post-deploy smoke test (`scripts/smoke-test.sh`, checks X1 and H4:explain-api). No CloudWatch alarm fired. (VERIFIED)
- **User-visible impact:** one 504 to the smoke-test principal. In 04:11-04:16Z every non-health request to query-api, evidence-api, jobs-api and explain-api came from the smoke-test principal or was the unauthenticated H1 probe, so no other caller was affected. (VERIFIED, log filter on non-`/healthz` lines.) **Latent impact:** the first explain request on any new explain-api task can return 504. 2 of the 7 retained explain requests did (section 5).

## 3. Timeline (UTC, 2026-11-24)

| Time | Event | Source | Status |
|---|---|---|---|
| 04:10:27 | Image 5960e05 pushed (127,306,711 bytes; deploy 2's image: 127,307,691 bytes) | ECR DescribeImages | VERIFIED |
| 04:11:12 | explain-api `:16` task 5bfcc7b2 JVM start | explain-api log | VERIFIED |
| 04:11:32.655 | explain-api `warmup_completed`, elapsedMs **5594**, 3 steps OK (query-audit-store, query-session-store, evidence-store) | explain-api log | VERIFIED |
| 04:11:32.847 | explain-api `started` (listening) | explain-api log | VERIFIED |
| 04:11:15-04:11:26 | Other `:16` warmups: evidence-api 2989 ms, query-api 888 ms (512 CPU units), jobs-api 5400 ms | service logs | VERIFIED |
| 04:15:05 | Smoke H1 401, H2 404 (jobs-api, 133 ms) | jobs-api log | VERIFIED |
| 04:15:05.6-04:15:16.6 | Q1 POST /v1/query 200, 10997 ms | query-api log | VERIFIED |
| 04:15:17.429 | E1 evidence 200, 676 ms | evidence-api log | VERIFIED |
| 04:15:17.569-04:15:20.247 | **X1 explain 504 TIMEOUT, 2678 ms**. First non-health request on this task, 225 s after warmup | explain-api log | VERIFIED |
| 04:15 (minute) | DynamoDB: evidence-bundle Query 2 calls, max 1.8 ms, max 5 items returned; GetItem 6 calls, max 35 ms; query-session GetItem 3 calls, max 10.1 ms; 0 throttles | CloudWatch AWS/DynamoDB | VERIFIED |
| 04:15 (minute) | explain task 5bfcc7b2: StorageReadBytes 27,353,088 -> 28,864,512 (**+1,511,424 bytes**); CpuUtilized 2.00 units (neighbouring minutes 1.95 and 1.93) | Container Insights performance log | VERIFIED |
| 04:15:20.8-04:15:21.1 | I1 replay 200 (424 ms), I2 409, ERR 400 | query-api log | VERIFIED |
| 04:15:35-04:16:07 | rollback.sh starts 6 service-rollback executions (all SUCCEEDED) | deployment-report.md | VERIFIED (report) |
| 04:16:47.658 | Rolled-back explain task b34ec746 (`:15`, f8b4c93) `warmup_completed` 3588 ms | explain-api log | VERIFIED |
| 04:19:45 | deploy.sh records ROLLBACK_FAILED (query-worker rollout IN_PROGRESS) | deployment.json | VERIFIED (report) |
| 04:19:53 | query-worker rollout COMPLETED; all services on `:15` | deployment-report.md; DescribeServices now | VERIFIED |

## 4. What explain does, and the time limit that fired

- **Route:** `ExplainService.explain` (modules/services/src/main/scala/scholarchain/services/app/ReadServices.scala lines 191-211) runs one `store.call(timeoutMs)` on the `audit-store` Downstream. The service is built in Composition.scala lines 380-400 with `i.timeoutMs` from `servicesRuntime.explain.timeoutMs`. (VERIFIED, code)
- **Time limit:** `servicesRuntime.explain.timeoutMs: 2500` (infra/config/scholarchain-config-course.yaml line 396). `Downstream.call` maps a bulkhead timeout to `504 TIMEOUT` ("the audit-store dependency did not answer in time"), in Resilience.scala lines 224-227. The 2678 ms logged is the 2500 ms limit plus routing and authentication around it. (VERIFIED, code and config)
- **Work done inside that one 2500 ms budget**, sequentially on one bulkhead thread:
  1. DynamoDB GetItem of the audit item (evidence-bundle table), then content-hash verification and decoding of `QueryAuditRecord` (QueryAudit.scala lines 86-111).
  2. GetItem of the PLAN item (query-session table), then verification and decoding of `QueryPlan` (Repositories.scala lines 514-527).
  3. GetItem of the bundle HEADER, then a Query of the `EV#` items (paged), then verification and decoding of every item. The bundle is then re-encoded and its hash compared with the header (Repositories.scala lines 698-727 and 765-806).
  4. Building `ExplainResponse`.

  The retrier (`storageRuntime.retry`: 5 attempts, 100-5000 ms backoff) can add delay inside the same budget. (VERIFIED, code)
- **Downstream services:** DynamoDB only. explain does not call Neptune, S3, S3 Vectors, Bedrock or another service (AwsRuntime.scala line 19 and Composition.explainApi). (VERIFIED, code)
- **Warmup coverage:** explain's warmup (Composition.scala lines 239-244) makes three GetItem calls on never-stored probe keys. Each returns "absent", so the warmup never exercises the Query path, the hash verification, or the JSON decoding and encoding of the audit, plan, bundle and response types. A real request pays all of those for the first time. (VERIFIED, code)
- **Connections:** AwsClients.scala lines 136-145 build the Apache client with `useIdleConnectionReaper(true)` and no `connectionMaxIdleTime`. The SDK default idle time is 60 s (UNVERIFIED for this SDK build: documented default). The warmup ran 225 s (deploy 3) and 254 s (deploy 2) before the explain call, so both requests most likely opened new TLS connections. This affects both deploys equally, so it does not explain the difference between them. (UNVERIFIED)

## 5. Explain latency history (all retained explain requests)

The explain-api log group keeps 365 days. Every explain request it holds came from a smoke test. Task storage class and CPU come from ECS Container Insights: per-task performance records (1-day retention) for 2026-11-24, and the service-level `StorageReadBytes` and `CpuUtilized` metrics for 2026-11-18/19.

| Request (UTC) | Release | Task warmup | Task storage class (StorageReadBytes) | CPU in the request minute (units of 256) | Latency | Result |
|---|---|---|---|---|---|---|
| 11-18 21:47:24 | 77bd7d2 (before warmup existed) | none | hot (389,120 flat) | 26.3 | 2765 ms | **504 TIMEOUT** |
| 11-18 21:53:02 | 77bd7d2, same task, 2nd request | none | hot | 16.8 | 1641 ms | 200 |
| 11-19 01:43:36 | 539dba9 | 4906 ms | **cold** (19,746,816 -> 21,204,992, +1.46 MB in the request minute) | 1.7 (idle level) | 2215 ms | 200 |
| 11-19 04:13:26 | f54ce9e | 2798 ms | hot | 16.1 | 1558 ms | 200 |
| 11-19 06:29:29 | eff5f23 | 4295 ms | hot (serving task) | 16.2 | 1660 ms | 200 |
| 11-24 00:08:05 | f8b4c93 (deploy 2) | 4283 ms | hot (389,120 for the task's whole life) | 8.2 | 1944 ms | 200 |
| 11-24 04:15:20 | 5960e05 (deploy 3) | 5594 ms | **cold** (+1.51 MB in the request minute) | 2.0 (idle level) | 2678 ms | **504 TIMEOUT** |

Findings:
- **The margin was always thin and is not specific to this rollout.** Every explain request on record took 1558-2765 ms against a 2500 ms limit, and 2 of 7 exceeded it. There is no warm, steady-state explain measurement. Even the second request on the 77bd7d2 task, 5.5 minutes after the first, took 1641 ms. (VERIFIED)
- **Two latency signatures.** Hot-class tasks show a large CPU rise in the request minute and take 1.5-1.9 s with warmup in place, which looks CPU-bound on 0.25 vCPU. Cold-class tasks read about 1.5 MB from task storage during the request, show no measurable CPU rise, and take 2.2-2.7 s, which looks I/O-bound. The storage and latency observations are VERIFIED. That the cold class is caused by image-layer file reads that miss the page cache is UNVERIFIED. The per-minute CPU averaging semantics are UNVERIFIED, so the CPU column is indicative only.
- **The storage class varies per task and does not depend on the image.** In the same windows, f8b4c93 tasks were cold too: evidence-api d8beb60e (28.4 MB) and jobs-api 2295adab (24.8 MB). 5960e05 tasks were hot too: evidence-api 063dc483, query-api a610b512 and query-worker dc46d5bb. ECR holds no SOCI index (artifact types: OCI image config only). The two images differ in size by 980 bytes. (VERIFIED)
- **The same effect replicates on evidence-api.** In deploy 2, E1 ran on a cold evidence-api task (+774 KB in the request minute) and took 954 ms. In deploy 3, E1 ran on a hot task and took 676 ms. evidence-api makes 2 GetItem calls and decodes one item, so it stays well inside its 2500 ms limit. (VERIFIED)
- **CPU size matters for cold JVM work.** query-api (512 units) finished a 5-step warmup in 888 ms. The 256-unit services took 2798-5594 ms for 2-3 steps. (VERIFIED)
- **The running f8b4c93 explain task (b34ec746) is hot class** (389,120 bytes). Its HTTP path was not re-tested. f8b4c93 has the same exposure: on a cold task, or with slower DynamoDB, it would most likely 504 the same way. (VERIFIED for the class; the exposure is UNVERIFIED but follows from the identical code and configuration.)

## 6. Root cause (ranked)

1. **Root cause (VERIFIED in mechanism, UNVERIFIED in the cause of the task class).** The explain route puts four sequential DynamoDB round trips, plus first-time verification and decoding of the audit, plan and bundle and the response encoding, under a single 2500 ms limit (`servicesRuntime.explain.timeoutMs`), on a 0.25 vCPU task. The startup warmup does not exercise that path. Explain latency on a new task therefore sits at 62-111% of the limit. Deploy 3's explain task drew the storage-cold class, read 1.5 MB from storage during the request, and finished at 2678 ms. Deploy 2's task was hot and finished at 1944 ms.
2. **Not the cause: DynamoDB.** Server latency was at most 46 ms per call across all three smoke windows, there were 0 read throttles, and the Query returned 5 items in 1.8 ms. The per-minute call counts in deploy 3 equal those of deploy 2 (Query 2, GetItem 6, session GetItem 3). Network Rx in the request minute was similar (1090 versus 1104). So the timed-out request most likely still completed its reads after the limit had fired. (VERIFIED)
3. **Not the cause: a code, configuration or task-definition regression.** `git diff f8b4c93 5960e05 -- modules prompts infra/config` is empty (orchestrator fact). Task definitions explain-api `:15` and `:16` have the same CPU (256), memory (512), environment variable names, secret names and run-ID bindings; only the image tag differs. (VERIFIED for explain-api)
4. **Not differential: idle connection reaping.** It costs both deploys a new TLS handshake (section 4). (UNVERIFIED)

## 7. Recovery action

- None by incident-responder. The automatic rollback of the failed in-progress deployment (deploy.sh -> rollback.sh --from-deploy, deploy-engineer) restored all 6 services to `:15` (f8b4c93). deploy-engineer re-verified them ECS-only (16/16). (VERIFIED, DescribeServices now: one PRIMARY deployment per service, rollout COMPLETED, explain-api 1/1 on `:15`)
- No HTTP request was sent to the live API in this diagnosis, and no AWS mutation was made.

## 8. Data-integrity assessment

- **No integrity impact.** The explain path only reads (GetItem and Query; ExplainService.read). A 504 writes nothing. The Q1 query's writes completed, and the I1 replay returned the same answer hash. The rollback changed only the ECS service task definitions. No pipeline execution has run since p15-10k-01 (FAILED, 00:25:56Z). (VERIFIED)

## 9. Mixed state, Terraform drift, and the path to a consistent release

**State now (VERIFIED):**

| Resource | Live | Terraform state |
|---|---|---|
| 6 ECS services | `:15` (f8b4c93) | `:16` |
| Task definitions `:15` and `:16` | both ACTIVE; explain-api differs only by image tag | `:16` |
| Pipeline task definitions, state machine, EMR stage script | 5960e05 (`:16`; stage script VersionId rW4DTjNL...; state machine heap 6g UNVERIFIED live because of KMS) | same |
| Runtime configuration | sha256 d6b42464... in both releases | same |

- **The drift is benign and self-healing.** The application code and configuration of f8b4c93 and 5960e05 are identical. The next plan at a new commit refreshes the services, sees `:15`, and moves them to new revisions. No state surgery, manual ECS update or import is needed, and none may be performed by an agent.
- **Recommended path:**
  1. The human commits the evidence: deploy 3's directory, the release record, agent reports 52 and 53, work-order 23, and this report.
  2. infra-engineer applies fix F1 below (and the rollback.sh rollout-wait fix already routed from agent-report-53). service-engineer applies F2 if the human wants it in this phase. code-reviewer reviews, and `sbt check` passes.
  3. The human commits fix commit N.
  4. `scripts/plan.sh` at N. Expected changes: 9 task definitions replaced, 6 services updated (the plan will show the services moving from the live `:15`), and the configuration object updated (new configuration sha256). The human approves the checksum, account, Region and cost.
  5. deploy-engineer runs deploy.sh at N, with the full smoke test.
  6. Only then, the next bounded pipeline run against deploy N's outputs.
- **Redeploying 5960e05 unchanged ("transient: redeploy") is not recommended.** It would pass or fail depending on which storage class the new task draws, and 2 of the 7 recorded explain requests failed.
- **A bounded pipeline run on the current mixed state should wait.** It is not unsafe for data: the services are pinned to graph run run-ca9c3d30... through task-definition environment variables, and a new run does not change what they serve. But:
  - Deploy 3 is not an accepted release. Its outputs.json records `image_tag` 5960e05 for services that run f8b4c93, so a run manifest bound to it would misstate the serving image.
  - Binding deploy 2's outputs instead would misstate the pipeline task definitions, the state machine and the stage script, which are all 5960e05.
  - F1 changes the configuration sha256 (pipeline_config.sha256), so a run made now is bound to a configuration that the next release supersedes.
  - The state machine's ER heap of 6g is UNVERIFIED live.
  - deploy.sh requires 0 RUNNING executions, so a pipeline run would hold back the fix deployment for its whole duration.

  This is a human decision if the 10K measurements are urgent.

## 10. Recommended fixes and owners

| # | Fix | Owner | Why | Evidence that would confirm or reject it |
|---|---|---|---|---|
| F1 (primary, smallest) | Raise `servicesRuntime.explain.timeoutMs` from 2500 to about 6000 ms in infra/config/scholarchain-config-course.yaml. The only validation is the range 1..300000. It stays far below the smoke curl limit (15 s), `http.maxRequestSeconds` (120 s) and the ALB idle timeout (130 s). Optionally raise `evidence.timeoutMs` too (cold E1 took 954 ms of 2500). Add a config check that the explain limit has headroom over the measured worst case | infra-engineer (infra/config, scripts/tests) | The maximum observed is 2765 ms. DynamoDB time is under 50 ms per call, so the budget is spent inside the JVM, and a longer limit does not put load on the dependency | After redeploy, explain `latencyMs` on the first request stays under the new limit on both task classes. If a cold-class request still exceeds 6 s, the problem is not the budget |
| F2 (durable) | (a) Extend explain's warmup to cover the whole request path: a Query of the `EV#` prefix on a probe bundle key, plus verifying, decoding and encoding an in-memory audit, plan and bundle fixture and rendering an ExplainResponse (CPU-only, no data, no new permission). (b) Log per-stage timings in explain (audit, plan, bundle header, bundle items, decode and encode). Add feature tests in modules/services/src/test | service-engineer | Removes the first-request cost that the warmup currently leaves to real requests, and makes the next timeout attributable without guessing from Container Insights | With (b) in place, the per-stage log of the first request shows where the time goes. The first-request latency on a hot task should drop well below 1.5 s |
| F3 (optional, scale change) | Raise `service_cpu` for explain-api from 256 to 512 units (Terraform tfvars). Cost about USD 0.24/day for +0.25 vCPU at the Fargate list price (UNVERIFIED price) | infra-engineer; **human approves the scale and cost** | The 512-unit query-api warms up 3-6 times faster than the 256-unit services | It helps the CPU-bound hot class. If cold-class requests stay above 2 s at 512 units, I/O dominates and F1 and F2 are the levers |
| F4 (optional) | Make the SDK HTTP client's idle-connection time configurable (or enable TCP keepalive), so connections from the warmup are still open at the first request | storage-engineer (AwsClients); a new configuration key needs domain-engineer (core config contract) | Saves one TLS handshake per call after idle periods | Small gain; it does not explain the deploy 2 versus deploy 3 difference |
| Not recommended | Retrying X1 or adding an explain warm-up request in smoke-test.sh | (infra-engineer) | It would hide a real first-request 504 that users would also see. smoke-test.sh could instead record explain `latencyMs` as evidence | - |

## 11. Follow-up owners

- **infra-engineer:** F1 (configuration and its check); rollback.sh should wait for rolloutState COMPLETED before its ECS-only smoke test (from agent-report-53); optionally, smoke-test.sh records X1 latency; F3 Terraform change if the human approves it.
- **service-engineer:** F2 (warmup coverage, per-stage timing, feature tests).
- **storage-engineer / domain-engineer:** F4, optional.
- **test-engineer:** a cross-module test that explain's warmup steps cover every storage access the explain route makes (GetItem and Query on the same tables).
- **deploy-engineer:** re-plan and deploy at the fix commit after human approval; then the bounded pipeline run.
- **documentation-engineer:** a runbook entry for "first-request 504 TIMEOUT on a read API after a rollout" that cites this report.
- **human architect:** commit the evidence; approve the plan and any scale change; decide when the pipeline runs; decide on kms:Decrypt for the read-only principal (raised in agent-report-53, a security change).

## 12. Preventive test or control

- A configuration check (scripts/tests, infra-engineer) that `servicesRuntime.explain.timeoutMs` keeps headroom over the measured worst-case explain latency.
- A services feature test (service-engineer) that explain's warmup covers the Query path and the decoding path, plus a cross-module coverage test (test-engineer).
- Per-stage timing in the explain log, and smoke-test.sh recording X1 `latencyMs`, so the margin is tracked in every deployment's evidence.

## 13. Evidence queried (read-only, aws-mcp)

- CloudWatch Logs FilterLogEvents: `/scholarchain/course/ecs/{explain-api, query-api, evidence-api, jobs-api}` in narrow windows (04:10-04:25Z, 00:00-00:15Z on 2026-11-24; 21:30-22:10Z on 2026-11-18; 01:30-01:55Z, 04:00-04:25Z and 06:15-06:40Z on 2026-11-19); `/aws/ecs/containerinsights/scholarchain-course-cluster/performance` (Type Task) in 2026-11-24 windows. DescribeLogGroups.
- CloudWatch GetMetricData: AWS/DynamoDB SuccessfulRequestLatency, ReturnedItemCount, ConsumedReadCapacityUnits and ReadThrottleEvents (evidence-bundle and query-session tables); AWS/ECS CPUUtilization; ECS/ContainerInsights CpuUtilized, StorageReadBytes, NetworkRx/TxBytes and MemoryUtilized.
- ECS ListServices, DescribeServices, DescribeClusters, ListTasks, DescribeTaskDefinition (explain-api `:15` and `:16`; only names and non-secret fields compared). ECR DescribeImages. X-Ray BatchGetTraces. Step Functions ListStateMachines and ListExecutions.
- Repository: smoke-test.json of every deployment under reports/deployments/, deployment reports of 77bd7d2, f8b4c93 and 5960e05, and the code and configuration cited above.
