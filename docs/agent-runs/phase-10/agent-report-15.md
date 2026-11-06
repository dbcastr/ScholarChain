# Phase 10 agent report 15: service-engineer (re-review minor findings, repair-09)

Archived verbatim by the orchestrator.

Preface from the agent: All three findings are fixed and nothing is blocked. `sbt --client check` passed with EXIT=0, 2031 tests passed, 0 failed, 5 ignored. `services/test` then passed 3 more times in a row at 180/180. Only files under `modules/services/**` changed, and nothing is committed.

```text
STATUS: COMPLETE
OWNER: service-engineer
WORK ORDER: Phase 10 repair-09 (review-report-02 findings N1 to N3), fresh context, `modules/services/**` only, no commit.

FILES CREATED: none (the tree under modules/services/src is still untracked)

FILES MODIFIED (all under /home/daniel/Projects/ScholarChain/modules/services/src/):
- main/scala/scholarchain/services/app/ReadServices.scala (N1)
  - `EvidenceService.get` now takes the caller's principal as its first parameter.
  - A `queryId` lookup resolves the audit only when `QueryAuditRecord.isRecordedFor(audit, caller)`.
  - New `EvidenceService.UnknownQuery`, which is the same error as `ExplainService.NotFound`.
  - The EvidenceService and ExplainService docs are corrected.
- main/scala/scholarchain/services/routes/Routes.scala (N1): the evidence route passes `Routes.principal(ctx)`.
- main/scala/scholarchain/services/worker/QueryWorker.scala (N2)
  - Wave deadline, settle reserve, a new settle pool, and deadline-bounded settle, release and dead-letter drain.
  - Constant `QueryWorker.RunningElsewhere`.
  - Docs updated.
- main/scala/scholarchain/services/runtime/ServiceProcess.scala (N2): WorkerRunner doc.
- main/scala/scholarchain/services/api/Wire.scala (N3): ExplainResponse doc.
- test/scala/scholarchain/services/routes/ReadRoutesSuite.scala: +5 tests.
- test/scala/scholarchain/services/worker/QueryWorkerSuite.scala: +4 tests, plus helpers `Hang` and `tight`. `StopOnReceive` and `stoppingWorker` gained optional `beforeSend` and `settings` parameters.

COMMANDS RUN (one sbt JVM throughout, `sbt --client` only):
- `services/Test/compile`: success.
- `services/testOnly` on QueryWorkerSuite and ReadRoutesSuite:
  - 49 passed with only the N1 tests added;
  - 53 passed once the N2 tests were added.
- Mutation check: `python3 -I <scratchpad>/mut09/mutate.py`. It applies one mutant at a time, runs testOnly on the matching suite, and restores the file. Afterwards `sha256sum -c` printed OK for QueryWorker.scala and ReadServices.scala, and no `.orig-mut` file was left. Results are in the per-finding table.
- First `sbt --client check`: EXIT=1. It stopped at `[error] scalafmt: 2 files must be formatted (.../modules/services)`, because my scripted edits never went through the format hook.
- `services/scalafmtAll; services/Test/scalafmtAll`: reformatted 2 sources.
- Second `sbt --client check`: EXIT=0. Full log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/be43b2bc-ca98-439e-83e8-a11a2d0d68e3/tasks/bzjjko1ae.output
- `services/test` 3 times in a row.
- `sbt --client shutdown` printed "[info] disconnected". `ps -eo comm | grep -cx java` then printed 0, so no JVM remains.

TEST RESULTS (`sbt --client check`, exact observed lines):
  EXIT=0
  [info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
  [info] checkBuildPolicy: OK (13 projects; policy self-test, module graph, services test-fixture edges (no test artifacts on services Compile/Runtime/assembly), Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
  [info] Passed: Total 361, Failed 0, Errors 0, Passed 361
  [info] Passed: Total 361, Failed 0, Errors 0, Passed 361
  [info] Passed: Total 180, Failed 0, Errors 0, Passed 180
  [info] Passed: Total 130, Failed 0, Errors 0, Passed 130
  [info] Passed: Total 381, Failed 0, Errors 0, Passed 381, Ignored 2
  [info] Passed: Total 260, Failed 0, Errors 0, Passed 260, Ignored 3
  [info] Passed: Total 101, Failed 0, Errors 0, Passed 101
  [info] Passed: Total 135, Failed 0, Errors 0, Passed 135
  [info] Passed: Total 119, Failed 0, Errors 0, Passed 119
  [info] Passed: Total 3, Failed 0, Errors 0, Passed 3
  [info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
  [success] elapsed time: 407 s (0:06:47.0)
- Totals: 2031 passed (was 2022), 0 failed, 5 ignored (the opt-in AWS suites).
- Services went from 171 to 180 tests: ReadRoutesSuite 13 -> 18, QueryWorkerSuite 31 -> 35.

Repeated services runs (exact lines):
  run 1: [info] Passed: Total 180, Failed 0, Errors 0, Passed 180  [success] elapsed time: 10 s
  run 2: [info] Passed: Total 180, Failed 0, Errors 0, Passed 180  [success] elapsed time: 10 s
  run 3: [info] Passed: Total 180, Failed 0, Errors 0, Passed 180  [success] elapsed time: 10 s
- The `rc=0` my loop printed is the exit code of the sed pipe, not of sbt. The pass/fail evidence is the `Passed`/`[success]` lines above.

VALIDATION RESULTS:
- Mutation check: 8 of 8 mutants killed.
- scalafmt check passes and checkBuildPolicy is OK. No build, dependency or wire-fixture change.

ROUTE TABLE AND STATUS MAPPING (changes only):
- `GET /v1/evidence/{evidenceId}?queryId=q` (scope evidence:read):
  - The audit is used only if it was recorded for the caller.
  - If there is no audit, the audit belongs to another principal, or it is a legacy query-audit-v1 audit, the caller gets 404 NOT_FOUND "no audited query has this query ID". This is byte-identical to explain's 404 apart from requestId and traceId.
  - That decision is made before the citations are compared or the bundle is read.
  - The recording principal still gets 200, or 404 "the query's evidence bundle has no evidence item with this ID" when its own query does not cite that evidence.
- Unchanged:
  - `GET /v1/evidence/{id}` and `?bundleId=` stay shared for any evidence:read principal.
  - 400 for malformed or double scopes.
  - 401/403 come from the pipeline.
- No other route, path or wire change.

TIMEOUT POLICY (changes, query worker):
- Each wave has a deadline of start + `query.maxTimeoutMs`. Jobs, acknowledgements and the settling of the wave's last deliveries all end by it.
- A last delivery's job ends `terminalReserveMs` (`query.timeoutMs`) before the wave deadline, so a job that overran still has that much time to be settled.
  - Its workflow therefore gets maxTimeoutMs - 2*terminalReserveMs minus what was already spent.
  - If that is 0 or less, the attempt ends as TIMEOUT: it is requeued while attempts remain, otherwise FAILED.
- Settles run in parallel on a new settle pool (`concurrency` threads).
  - A settle not finished by the deadline is cancelled (interrupted) and gives Unacked SETTLE_TIME_LIMIT.
  - No task starts once its deadline has passed.
- Once stop is set, all further work ends within `maxTimeoutMs` of the last instant stop was seen unset. That instant precedes SIGTERM, so core's `drainSeconds*1000 > maxTimeoutMs` covers this work.
  - The wave in flight ends by its own deadline.
  - Hand-offs of last deliveries in later waves share that deadline (Unacked STOPPING when cut off).
  - A dead-letter drain in flight ends within maxTimeoutMs of its stop check (Unacked DEAD_LETTER_TIME_LIMIT).
  - `run()` takes the instant before each stop check and passes it in.
- The dead-letter drain now handles its letters in parallel (they were sequential before) and is bounded as a whole by maxTimeoutMs, which is within the dead-letter queue's visibility timeout of rounds*maxTimeoutMs.
- This also tightens the stale-RUNNING rule: a worker's own writes now end within maxTimeoutMs of the job's last update, so a job older than that really has been abandoned.

AUTHENTICATION METHOD: unchanged (bearer API keys). Only the authorization of the queryId evidence scope changed (N1).

PER-FINDING TABLE (finding -> change -> test(s) -> status):

N1, `?queryId=` exposed another principal's audit -> DONE
- Change: `isRecordedFor` is checked first, and a foreign or missing audit returns the one `UnknownQuery` 404 before the bundle is read. The doc at ReadServices (formerly ~153-155) is now true and names the evidence `queryId` scope as the only other audit read, under the same rule. The `bundleId` and ID-only lookups are unchanged.
- Tests (ReadRoutesSuite):
  - "evidence by queryId is principal-scoped": owner gets 200; another principal gets 404 identical to a missing query and to explain's 404, with no bundle ID or query ID in the body.
  - "another principal cannot tell a query that exists but does not cite the evidence from no such query": 8 probes (2 queries x 2 evidence IDs x the auditor and reader principals) give one error shape.
  - "a legacy query-audit-v1 audit ... 404 for everybody": its bundle stays readable by bundleId.
  - "evidence by ID alone and by bundleId stays shared": the auditor and reader get JSON identical to the owner's.
  - "the queryId scope checks the principal before comparing citations or reading the bundle": counting store. A foreign lookup reads exactly one item, the audit `QA#<queryId>`. The owner also reads the bundle. A missing query costs the same number of reads as a foreign one.
- Mutants killed:
  - M6, no check (the old behaviour): 4 tests failed.
  - M7, check placed after the citation check: killed by the indistinguishability test.
  - M8, bundle read before the check: killed by the read-counting test.

N2, last-delivery settling ran after the wave deadline (also release and the dead-letter drain) -> DONE, no core change needed for the bound described in TIMEOUT POLICY
- Change: as described under TIMEOUT POLICY.
- Tests (QueryWorkerSuite). Every hung store call ends only when interrupted; the 20 s cap is hit only by the old code. Each test asserts the interrupt and that the hung thread has exited. No wall-clock assertion was added.
  - "a last delivery's settling ends by the wave deadline...": gives Unacked SETTLE_TIME_LIMIT, the FAILED write never lands, then the redrive and `drainDeadLetters` end the job FAILED DELIVERY_EXHAUSTED.
  - "the dead-letter drain ends within maxTimeoutMs...": the hung letter gives DEAD_LETTER_TIME_LIMIT while the other letter is still settled; the next drain recovers the hung one.
  - "handing on a last delivery while stopping ends within maxTimeoutMs...": gives Unacked STOPPING; no job starts.
  - "after stop, a later wave's hand-off shares the deadline of the wave in flight...": deterministic, because no task starts after the deadline. Outcomes are [SETTLE_TIME_LIMIT, STOPPING], the engine ran once, and no fresh copy was sent.
  - The existing "last delivery that overruns ... TIMEOUT" test now depends on the settle reserve.
- Mutants killed:
  - M1, settle unbounded after the wave (the old behaviour): 2 tests failed.
  - M2, no reserve: the TIMEOUT test failed.
  - M3, release unbounded (the old behaviour): 2 failed.
  - M4, drain unbounded and sequential (the old behaviour): 1 failed.
  - M5, release given a fresh deadline: 1 failed.

N3, ExplainResponse doc said query-audit-v1 -> DONE
- Change: the doc now says query-audit-v2, served only to the recorded principal; v1 audits are never served (404); the principal is not a field.
- Test: documentation only, no behaviour change. The explain fixture and contract tests are unchanged and pass.

ASSUMPTIONS:
- The recording principal keeps the specific "not cited" 404 message, since it already knows its own query exists. Only other principals get the single 404.
- A settle that throws reports its `late` reason too (for example SETTLE_TIME_LIMIT). This only affects log detail; the message stays unacknowledged either way.

RISKS:
- These are outside the worker's control, so I did not return BLOCKED-ON:
  - Millisecond timer jitter after a deadline.
  - Network latency between SQS starting a message's visibility timer and the worker receiving it.
  - The gap between SIGTERM and ECS `stopTimeout`.
  - At configuration edges where core's strict `>` rules leave only 1 ms of margin, these can still go a few ms past visibility or drain.
  - The consequence would be one extra delivery or a kill mid-write. Conditional writes and the redrive/drain make both harmless.
  - If wanted, domain-engineer could add a margin, for example `jobVisibilityTimeoutSeconds*1000 >= worstCaseJobBatchMs + 1000` and `drainSeconds*1000 >= maxTimeoutMs + 1000`.
- When stop is set during a long poll of `receiveWaitSeconds*1000 >= maxTimeoutMs`, last deliveries from that receive are not handed on (the deadline has already passed). SQS redrives them and the drain fails them as DELIVERY_EXHAUSTED instead of rerunning them. This is the price of keeping within the drain bound.
- Still open from before: a cancelled task that ignores interrupts keeps its pool thread until it ends. Later tasks queue behind it but stay deadline-bounded.
- No AWS behaviour was verified; sbt check is offline.

MANUAL ACTION REQUIRED: None. If you want the residual margin closed in core, it would be a separate routing to domain-engineer.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: API tests, sbt check, code review (code-reviewer may re-review N2 if it is judged non-trivial), then human ratification.
```
