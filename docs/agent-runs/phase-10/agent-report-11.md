# Phase 10 agent report 11: service-engineer (review repair, repair-07 services part)

Archived verbatim by the orchestrator.

```text
STATUS: BLOCKED-ON
OWNER: service-engineer
WORK ORDER: Phase 10 repair-07 (code-review findings), services part, run in a fresh context. Covered: (A) adopt the core, storage and rag prerequisites; (B) explain scoped to the principal, per the human decision; (C) findings 1, 2, 3, 4, 5 and 8, plus the optional items. I edited only modules/services/**.

Summary: everything is done except the second half of finding 3. A takeover after the window is not yet single-flight across instances, because that needs an idempotency compare-and-swap in storage (details under BLOCKED-ON EVIDENCE). `sbt check` passed with EXIT=0 and `checkBuildPolicy: OK` appeared. Services went from 127 to 157 tests. Each finding's test fails on the old behavior: I checked this with 14 mutants that put the old logic back one spot at a time, and all 14 were killed.

Four things you should know before review:
- **A real orphan bug, found and fixed.** The old worker took over a stale job in place, running attempt n+1 under the attempt-n message. If that worker then died, the attempt-n message came back and was acked as SUPERSEDED, so the job stayed RUNNING with no message at all, until its TTL. Now every takeover, and every start from an older message, first enqueues a "carrier" message for the new attempt. That makes core's stale-attempt rule (and `QueryJobMessage.isSuperseded`, which the worker now uses) sound. Core's text is unchanged and still accurate.
- **The dead-letter drain sometimes re-enqueues instead of failing.** When the dead letter is an older attempt of a QUEUED job, the drain enqueues a message for the current attempt rather than failing the job. A newer message may already be live (for example after an ack failure), and failing would kill that attempt. The job still always ends: if the re-enqueued message is dead-lettered too, it has the current attempt and the job fails.
- **No ledger sweep.** Reasons below, under ASSUMPTIONS.
- **The whole query-api request is now bounded by `maxTimeoutMs`.** That covers the claim, the workflow and the completion, which core's drain rule assumes. A slow claim now shortens the workflow's time instead of extending the request.

FILES CREATED: none (only scratchpad files: the check log and the mutation script).

FILES MODIFIED (all under /home/daniel/Projects/ScholarChain/modules/services/src/; the whole tree is still untracked):
- main/scala/scholarchain/services/app/QueryService.scala
  - `AnswerEngine.answer(queryId, question, principalId, progress)` and `stored(queryId, principalId)`, calling rag `run(queryId, question, principalId, progress)` and `servableAnswer(ports, queryId, principalId)`.
  - New `RequestBudget`, the whole-request bound.
  - `inProgressWindowMs = maxTimeoutMs + storeTimeoutMs`.
  - `failUnqueued`: an unkeyed ASYNC job whose enqueue failed goes QUEUED -> RUNNING -> FAILED with `ENQUEUE_FAILED` (retryable).
- main/.../app/ReadServices.scala
  - `ExplainService.explain(principalId, queryId)`: when `!QueryAuditRecord.isRecordedFor`, it returns the same 404 as a missing audit, before the plan or bundle is read. The principal is never returned.
- main/.../app/JobService.scala: the job result calls `stored(queryId, principal)`.
- main/.../ops/Health.scala
  - The readiness result is cached for `readinessCacheMs`, with single-flight refresh.
  - All probes in a round run in parallel, and the whole round is bounded by `readinessProbeTimeoutMs`.
  - DRAINING bypasses the cache.
- main/.../worker/QueryWorker.scala
  - Last-delivery settling, the dead-letter drain, the stored-answer check, carriers, and stop handling.
  - `JobError.DeliveryExhausted`, and `object QueryWorker` (SettleRounds=3, OwnAttemptReasons).
- main/.../runtime/Composition.scala: readiness cache wiring and the read-only engine with a principal.
- main/.../runtime/ServiceProcess.scala: doc text only.
- main/.../routes/Routes.scala: the explain route passes the principal.
- main/.../http/JdkHttpServer.scala: `stop` now uses one shared `drainSeconds` deadline (before, it could wait up to twice that).
- Test code:
  - test/scala/scholarchain/services/ServiceFixtures.scala:
    - `auditFor` is query-audit-v2 with a principal (`Operator` = test-operator).
    - FakeEngine checks the principal and has `storedReads`/`storedFailure`.
    - SlowDynamo gained `idempotencyPutDelayMs`, `failJobPuts` and `beforeJobPut`.
    - New `AuditorKey` (test-auditor: explain:read and evidence:read).
    - `service(..., readinessCacheMs, nanoTime)`.
  - test/.../EndToEndSuite.scala, api/WireContractSuite.scala, ops/HealthSuite.scala, routes/QueryRoutesSuite.scala, routes/ReadRoutesSuite.scala, runtime/CompositionSuite.scala, worker/QueryWorkerSuite.scala.
  - test/resources/scholarchain/services/wire/explain-response-v1.json: "query-audit-v1" became "query-audit-v2". No principalId in the explain response.

COMMANDS RUN (one sbt server, through `sbt --client` only):
- `services/Test/compile` (baseline): 3 errors, exactly the rag signature changes.
- `services/compile`: [success].
- `services/Test/compile; services/test`:
  - First run: 135 tests, 1 expected failure (the window change).
  - Then 156, then 157 passing.
- Mutation run: `python3 -I <scratchpad>/mut/mutate.py`. It applied one mutant at a time, ran `services/testOnly` on the matching suites, then restored the file.
  - All 14 were killed (M1, M7 and M10 on a second run: the first M1 and M10 variants did not compile because of fatal unused-symbol warnings, and M7 survived until I strengthened the draining test).
  - `sha256sum -c` printed OK for all four mutated files, and no .orig-mut file remains.
- `services/scalafmtAll; services/Test/scalafmtAll`: reformatted 4 + 3 sources.
- `sbt --client check`: EXIT=0. Full log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/be43b2bc-ca98-439e-83e8-a11a2d0d68e3/scratchpad/check.log
- `sbt --client shutdown` printed "[info] disconnected". `pgrep -af "sbt|java"` then printed "no sbt JVM running".

TEST RESULTS (`sbt --client check`, EXIT=0, exact observed lines):
  [info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
  [info] checkBuildPolicy: OK (13 projects; policy self-test, module graph, services test-fixture edges (no test artifacts on services Compile/Runtime/assembly), Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
  [info] Passed: Total 361, Failed 0, Errors 0, Passed 361
  [info] Passed: Total 361, Failed 0, Errors 0, Passed 361
  [info] Passed: Total 157, Failed 0, Errors 0, Passed 157
  [info] Passed: Total 130, Failed 0, Errors 0, Passed 130
  [info] Passed: Total 364, Failed 0, Errors 0, Passed 364, Ignored 2
  [info] Passed: Total 260, Failed 0, Errors 0, Passed 260, Ignored 3
  [info] Passed: Total 101, Failed 0, Errors 0, Passed 101
  [info] Passed: Total 135, Failed 0, Errors 0, Passed 135
  [info] Passed: Total 119, Failed 0, Errors 0, Passed 119
  [info] Passed: Total 3, Failed 0, Errors 0, Passed 3
  [info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
  [success] elapsed time: 555 s (0:09:15.0)
- Totals: 1991 passed, 0 failed, 5 ignored (the opt-in AWS suites).
- Services: 157 (was 127). Per suite:

| Suite | Tests | Change |
|---|---|---|
| ApiKeys | 4 | |
| Resilience | 6 | |
| Pipeline | 10 | |
| GraphRoutes | 6 | |
| JobsRoutes | 6 | |
| ReadRoutes | 13 | +3 |
| WireContract | 37 | |
| Health | 9 | +5 |
| QueryRoutes | 23 | +5 |
| JdkHttpServer | 4 | |
| Composition | 9 | +1 |
| QueryWorker | 28 | +16 |
| EndToEnd | 2 | new assertions |

  The 28, 23, 13 + 2 and 9 + 9 totals match the mutation runs' testOnly totals.

VALIDATION RESULTS: scalafmt passes and checkBuildPolicy is OK. No dependency was added and nothing changed outside modules/services.

PER-FINDING TABLE (finding -> change -> test(s) -> status; "old" = what the test saw before this change; "Mx" = the mutant that killed it):

A. Prerequisites — DONE
- Change:
  - The principal goes to `run`: the authenticated one on SYNC, the job's `principalId` in the worker.
  - `stored` takes a principal and calls `servableAnswer` with it.
  - Fixtures use query-audit-v2, readinessCacheMs 5000 and drainSeconds 60.
  - The explain fixture lists query-audit-v2, and principalId is not exposed.
- Tests:
  - QueryRoutes "runs the workflow for the authenticated principal".
  - CompositionSuite ServerLimits drain 60.
  - WireContract explain fixture, byte for byte.
  - EndToEnd: the real workflow's stored audit has `principalId = Some(demo-client)`.

B. Explain scoped to the principal — DONE
- Change: `isRecordedFor` is checked before the plan or bundle is read. Otherwise the 404 is the same as for a missing audit.
- Tests:
  - ReadRoutes "explain is principal-scoped": owner 200; other principal 404 with a body identical to a missing audit apart from requestId and traceId; the body names neither the query ID nor the owner; evidence is still 200 for the other principal.
  - "checks the principal before reading the plan or bundle", by counting reads.
  - "a legacy query-audit-v1 audit ... 404" for both principals.
  - EndToEnd: other principal 404 on explain, 200 on evidence.
- Old: 200 for everyone. M8 killed 4 tests.

1 (major). Every job reaches a terminal state — DONE
- Change, last delivery: when a message on its last delivery ends unacked (any reason except RUNNING_ELSEWHERE), its job is settled.
  - Settle means re-read, then SUCCEEDED if a servable answer is stored, else FAILED with `TIMEOUT` (after the time limit) or `DELIVERY_EXHAUSTED`.
  - Writes are conditional; a lost race re-reads, up to 3 rounds. Then the message is acked.
- Change, drain: `drainDeadLetters()` does one bounded receive (receiveBatchSize, wait 0) per poll loop, using `receiveDeadLetters`/`ackDeadLetter`.
  - Not found, mismatched, terminal or superseded: ack only.
  - QUEUED with an older-attempt dead letter: re-enqueue the current attempt's message, then ack.
  - Running live elsewhere: keep the dead letter.
  - Anything else: settle (FAILED `DELIVERY_EXHAUSTED`, or SUCCEEDED), then ack.
- Change, carriers: every RUNNING attempt now has a queue message of its own attempt (this fixes the orphan bug described in the summary).
- Tests (QueryWorker):
  - "last delivery ... FAILED (DELIVERY_EXHAUSTED), visible through the Jobs API": status FAILED with the code; /result 200 FAILED, answer null. Old: QUEUED forever. M1.
  - "poison job whose every worker dies mid-run ends FAILED through the dead-letter drain, visible through GET /v1/jobs/{id} and /result". M2.
  - "last delivery that overruns ... FAILED (TIMEOUT)". M1, M13.
  - "dead letters of finished jobs are only acknowledged; the job record is untouched".
  - "dead letter of a job still running elsewhere is kept until stale, then FAILS". M2.
  - "terminal write is conditional: a lost race re-reads". M2, M13.
  - "dead letter of an older attempt ... enqueues the current attempt's message". M12.
  - "carrier cannot be enqueued -> job QUEUED, never orphaned". M4.
  - "worker that dies after taking over ... carrier recovers the job". Old: SUPERSEDED, then stuck RUNNING. M4.
- Ledger sweep: not added; see ASSUMPTIONS.

2. A stored answer completes the job before any rerun — DONE
- Change: before a takeover, or a rerun of a QUEUED job past attempt 1, `stored(queryId, job.principalId)` is checked.
  - Servable answer: SUCCEEDED (same attempt), then ack.
  - READ_FAILED: unacked (STORED_READ_FAILED).
  - Otherwise: continue.
- Tests:
  - "after a successful first run whose terminal write failed, the takeover completes the job from the stored answer without rerunning": engine calls stay 1, attempt stays 1, /result 200. Old: calls 2, attempt 2. M3.
  - "acknowledgement failed -> redelivery only acknowledges".
  - "stored-answer read failure ... nothing reruns". M3.

3. Idempotency — PARTLY DONE, PARTLY BLOCKED-ON storage-engineer
- (a) Window — DONE.
  - The window covers the whole original call: `inProgressWindowMs = maxTimeoutMs + storeTimeoutMs`.
  - The original request's whole handling is bounded by `RequestBudget(maxTimeoutMs)`, which starts before `createdAt`.
  - Tests:
    - The renamed "... once the whole original call (claim time plus the full time limit) has passed": 409 at +maxTimeoutMs and at +window-1 ms, rerun at +window. Old: reran at +maxTimeoutMs. M9.
    - "the whole synchronous request is bounded by maxTimeoutMs: a slow idempotency claim shortens the workflow's time": 504 within about 1.5 s. Old: 200 after about 1.8 s. M10.
- (b) Single-flight takeover after the window — BLOCKED-ON storage-engineer. It needs an idempotency compare-and-swap; the exact request is under BLOCKED-ON EVIDENCE. No test yet.

4. Drain — DONE
- Change:
  - A stopping worker starts no new wave and no job from a receive that returns after stop. Such messages are left for redelivery; a last delivery is re-enqueued as a fresh copy and acked, so a deployment never uses up a job's deliveries.
  - No dead-letter drain runs while stopping.
  - The HTTP server stop uses one `drainSeconds` deadline in total.
  - SYNC requests are bounded by `maxTimeoutMs`, which core keeps below the drain.
- Tests:
  - "starts no job from a receive that returns after stop". Old: the job ran. M5.
  - "hands a last delivery on as a fresh copy". M5.
  - "starts no new wave": calls 2 of 4. M5.
  - "shutdown lets the job in flight finish within drainSeconds, then stops polling".
  - The existing CompositionSuite graceful-drain test.
  - The budget test above.

5. Readiness cache — DONE
- Change: results cached for `readinessCacheMs` (configuration); single-flight refresh, so callers during a refresh get the previous result; DRAINING bypasses the cache; one parallel probe round bounded as a whole by `readinessProbeTimeoutMs`.
- Tests (HealthSuite):
  - "repeated calls within the TTL make one probe round": 25 calls, 1 round; a failure shows only after the TTL. Old: 25 rounds. M6.
  - "concurrent first callers share one probe round". M6.
  - "an expired result is refreshed by one caller while concurrent callers get the previous result". M6.
  - "draining bypasses the cache", including after the TTL has expired. M7.
  - "one probe round is bounded as a whole ...: probes run in parallel". M14.
- Test (CompositionSuite): "readiness is cached for the configured readinessCacheMs": 20 /readyz calls make 1 dependency read; DRAINING makes none. M6.

8. Unkeyed ASYNC enqueue failure — DONE
- Change: the job goes QUEUED -> RUNNING -> FAILED (`ENQUEUE_FAILED`, retryable), with conditional writes inside the request budget. A lost race means a worker owns the job. A keyed request keeps its QUEUED job, and a retry with the same key enqueues it.
- Tests (QueryRoutes):
  - The old test is renamed to what it actually covers: "a job-ledger create failure ... is a typed 502 and enqueues nothing". It now also asserts that no job was recorded.
  - New: "an unkeyed ASYNC request whose enqueue fails after the job was created leaves no orphan: the job is FAILED (ENQUEUE_FAILED)". Old: QUEUED. M11.
  - New: "a keyed ASYNC request whose enqueue fails keeps its QUEUED job; the same-key retry enqueues it".

Optional items — DONE
- `QueryJobMessage.isSuperseded` is used in `handle` and in the drain.
- `/healthz` is now compared byte for byte with health-v1.json (WireContractSuite).

ROUTE TABLE AND STATUS MAPPING
Every service also has:
- GET /healthz: no auth, 200, body equals health-v1.
- GET /readyz: no auth, cached; 200 READY, or 503 NOT_READY/DRAINING.
- GET /metrics: metrics:read scope, only when enabled.
- 404 for unknown routes, 405 with Allow, 413 for oversized bodies, 503 OVERLOADED from admission control.

| Service | Route | Scope | Statuses |
|---|---|---|---|
| query-api | POST /v1/query | query:write | 200 SYNC (Idempotent-Replayed on replay); 202 ASYNC job-reference with Location; 400 INVALID_JSON/INVALID_REQUEST; 401; 403; 404 (completed async key whose job expired); 409 IDEMPOTENCY_CONFLICT; 409 IDEMPOTENCY_IN_PROGRESS (retryable, Retry-After) while younger than maxTimeoutMs + query.timeoutMs; 415; 422 UNSUPPORTED_CONSTRAINT; 500; 502 DEPENDENCY_FAILED (an unkeyed ASYNC enqueue failure also marks the job FAILED ENQUEUE_FAILED); 503 CIRCUIT_OPEN/OVERLOADED; 504 TIMEOUT (workflow time limit, or the whole-request budget used up) |
| jobs-api | GET /v1/jobs/{jobId} | jobs:read | 200 job-status (FAILED carries the typed error: INVALID_REQUEST, INTERNAL, AUDIT_FAILED, ANSWER_WRITE_FAILED, TIMEOUT, WORKER_FAILED, ATTEMPTS_EXHAUSTED, DELIVERY_EXHAUSTED, ENQUEUE_FAILED); 400; 401; 403; 404 (missing or another principal's job, identical); 502/503/504 |
| jobs-api | GET /v1/jobs/{jobId}/result | jobs:read | 200 SUCCEEDED with the answer (servableAnswer for the caller); 200 FAILED with the typed error and no answer; 202 QUEUED/RUNNING (Retry-After); 404; 502 when the stored answer is not servable |
| evidence-api | GET /v1/evidence/{evidenceId}[?bundleId \| ?queryId] | evidence:read | 200 (shared across principals); 400; 404; 422; 502/503/504 |
| graph-api | GET /v1/graph/nodes/{nodeId} and /neighbors | graph:read | unchanged from agent-report-07 |
| explain-api | GET /v1/explain/{queryId} | explain:read | 200 only for the principal recorded on the query-audit-v2 record; 404 for a missing audit, another principal, or any v1 audit (identical body apart from the IDs); 400; 502/503/504 |

Error mapping is unchanged (StorageError, WorkflowError and NotServable to error-v1; requestId and traceId always present). PRINCIPAL_MISMATCH falls into the generic 502 "not servable".

TIMEOUT POLICY
- **query-api:** the whole request is bounded by `query.maxTimeoutMs` (`RequestBudget`, monotonic clock, started before validation and the claim).
  - Each store call gets min(`query.timeoutMs`, what remains).
  - The workflow gets min(client `timeoutMs`, what remains).
  - The best-effort completion runs only if time remains.
  - When nothing remains: 504.
- **Idempotency in-progress window:** maxTimeoutMs + query.timeoutMs from `createdAt`.
- **Worker:**
  - Each job's handling is bounded by maxTimeoutMs, with the terminal reserve `query.timeoutMs`.
  - Jobs run in waves of at most workerConcurrency.
  - Settling makes at most 3 conditional rounds.
  - The dead-letter drain does one receive per poll loop (receiveBatchSize, wait 0).
  - Attempts are bounded by jobMaxReceiveCount.
- **Readiness:** one parallel round bounded by `readinessProbeTimeoutMs`, cached for `readinessCacheMs`.
- **Drain:** HTTP gets `http.drainSeconds` in total. The worker gets `drainSeconds` for the current wave, and core guarantees `drainSeconds*1000 > maxTimeoutMs`.
- Other APIs keep their per-service `timeoutMs`.
- There are no service-level retries.

DEPENDENCY GRAPH
- The services sbt project depends on core, storage and rag only (plus Test-scope edges to rag and storage); `checkBuildPolicy: OK`.
- query-api: rag `run(q, question, principal, listener)` and `servableAnswer(ports, q, principal)`; storage IdempotencyRepository, QueryJobLedgerRepository, QueryJobQueue.
- query-worker: QueryJobQueue (`receive`, `ack`, `enqueue`, `receiveDeadLetters`, `ackDeadLetter`), the ledger, and the workflow with a ProgressReporter.
- jobs-api: ledger and servableAnswer.
- evidence-api: EvidenceBundleRepository and QueryAuditRepository.
- graph-api: GraphReader.
- explain-api: QueryAuditRepository (plus `isRecordedFor`), QuerySessionRepository, EvidenceBundleRepository.

AUTHENTICATION METHOD
- Unchanged: `Authorization: Bearer <API key>`, checked against SHA-256 digests from the `api-keys-v1` document in the environment variable named by `servicesRuntime.auth.apiKeysEnvVar`. Comparison is constant-time and each route requires one scope.
- Authorization is now principal-scoped for both jobs and explain (each answers 404 to other principals). Stored answers are served only to the principal recorded on their audit. Evidence is shared, as the human decided.
- Idempotency-Key is hashed immediately and never stored, logged or echoed.

ASSUMPTIONS
- **No ledger sweep, because a sweep would only cover rare incidents and needs new storage and Terraform work:**
  - Finding the stuck jobs needs a state index or a scan port on the QueryJob table. Neither exists, so it would mean a storage and Terraform change.
  - Every message we send is contract-valid (`enqueue` validates it), and storage decodes dead letters against the contract only. So a dead letter from our own producers is always readable.
  - What remains are incidents: tampered queue bodies, or dead letters left longer than DLQ retention because no worker ran for that long. Both are visible through reject records with the job ID.
  - Two orphans that clients cannot see are possible, and both expire at `jobTtlSeconds`:
    - an unkeyed ASYNC job whose enqueue and FAILED write both failed;
    - an unkeyed job whose RUNNING->FAILED write failed right after the start.
    - In both cases the client got a 502 without the job ID.
- A keyed ASYNC job with a failed enqueue, never retried with its key, stays QUEUED until its TTL. It can be reached only through that key.
- When settling a last delivery, an attempt is treated as the worker's own (so a recently updated job may be interrupted) only for JOB_TIME_LIMIT, WORKER_EXCEPTION, TERMINAL_WRITE_FAILED and REQUEUE_WRITE_FAILED. Everything else leaves a live RUNNING job to the drain.
- Messages received while stopping consume a receive count; only the last delivery is handed on.

RISKS
- No AWS service limit was verified (no docs tool): ECS stopTimeout against drainSeconds=60, ALB idle timeout, the SQS ApproximateReceiveCount after redrive.
- The carriers add one extra message per takeover or older-message start; the duplicate is acked later as ALREADY_FINISHED or SUPERSEDED.
- The TIMEOUT last-delivery test needs 2 settle rounds, because a late progress write wins the first race. SettleRounds=3 covers it. It passed in every run I saw, but it is a timing-dependent test.
- Unchanged from before: AwsRuntime and the positive path of `Composition.binding` are untested offline; Neptune openCypher features are unverified.

MANUAL ACTION REQUIRED: None from the human for this step. For infra-engineer later:
- the worker role needs sqs:ReceiveMessage and sqs:DeleteMessage on the job DLQ, plus SendMessage on both queues (carriers and re-enqueues);
- the ECS stopTimeout must be above 60 s.

BLOCKED-ON OWNER: storage-engineer (required). domain-engineer (optional, doc only).

BLOCKED-ON EVIDENCE:

storage-engineer: add an idempotency takeover compare-and-swap to `scholarchain.storage.dynamodb.IdempotencyRepository`:
  def takeOver(stale: IdempotencyRecord, next: IdempotencyRecord): Either[StorageError, ClaimOutcome]
- Preconditions (INVALID_REQUEST, no request sent):
  - Both records are valid under core's validator.
  - Both are IN_PROGRESS.
  - `next` equals `stale` except for `createdAt`, which is strictly later.
  - `next.createdAt < expiresAt`; `expiresAt` is unchanged and still in the future.
- Write: put `next` (payload, contentHash, TTL from expiresAt, claimedAt = next.createdAt, new writerToken) with `WriteCondition.AttributesEqual(state = IN_PROGRESS, requestHash = stale.requestHash, contentHash = ContentHash(json(stale)))`. The in-memory fake already supports this condition, because `complete` uses it.
- Results:
  - `Right(Claimed)`: written, or a ConditionFailed retry recognised as this call's own write (writerToken plus contentHash, as in claim and complete).
  - `Right(Existing(current))`: the stored record is live but differs (another takeover won, or the record was completed); returns it verified and decoded.
  - `Left(StorageError.NotFound)`: the stored record is absent or expired.
  - Error messages never quote keyHash or requestHash.
- Tests:
  - Two concurrent takeovers of the same stale record: exactly one Claimed, the other Existing(winner).
  - Takeover of a COMPLETED record: Existing.
  - Takeover after expiry: NotFound.
  - Lost-response retry recognised.
  - Preconditions refused with callCount 0.

After that, service-engineer will:
- in `QueryService.resume` (SYNC, IN_PROGRESS, past the window), call `takeOver(e, e.copy(createdAt = now))`:
  - Claimed: run under the taken record, then `complete(taken)`;
  - Existing: re-evaluate (COMPLETED replays; IN_PROGRESS is 409 IDEMPOTENCY_IN_PROGRESS);
  - NotFound: a fresh claim.
- add a test where two concurrent same-key retries after the window run the workflow exactly once and the loser gets 409.

domain-engineer (optional, doc only, no validator change): IdempotencyRecord's doc could say that the `createdAt` of an IN_PROGRESS record is when its current holder claimed it, which is either the first claim or a takeover of a stale record.

NEXT GATE: storage-engineer adds `takeOver`. Then service-engineer reruns in a fresh context for finding 3's single-flight part, followed by API tests, `sbt check`, the code-reviewer re-review and human ratification.
```
