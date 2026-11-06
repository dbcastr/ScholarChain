# Phase 10 agent report 13: domain-engineer (idempotency documentation, repair-08)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: domain-engineer
WORK ORDER: Phase 10, repair-08, domain-engineer part (documentation only). Rewrite the IdempotencyRecord doc so it says what `createdAt` means now that takeovers exist. Correct any other core idempotency doc text that takeovers made inaccurate. No change to validators, fields, schemas or the wire format. I edited only modules/core/**. Nothing is committed.

Summary: I changed only doc comments, in three places: the IdempotencyRecord doc, the IdempotencyState doc, and the `maxTimeoutMs` doc. Nothing a test can observe changed. The first two `sbt check` runs each failed on a different timing-dependent services test. Both suites pass when run alone. The third run passed with EXIT=0.

FILES CREATED: none

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/core/src/main/scala/scholarchain/core/model/Jobs.scala (uncommitted from this phase)
  1. **IdempotencyRecord scaladoc (requested).** New paragraph after the field rules. It says the validator checks only the field rules, and then defines `createdAt`:
     - For an IN_PROGRESS record, `createdAt` is the time its current holder claimed it: either the first claim of the key or a takeover of a stale IN_PROGRESS record.
     - A takeover replaces the stored record with one that is identical except for a strictly later `createdAt`. `expiresAt` is kept, so a takeover never extends the lifetime and `createdAt < expiresAt` still holds.
     - A record can be taken over more than once, and `createdAt` only moves forward.
     - A COMPLETED record keeps the `createdAt` of the IN_PROGRESS record it completed. So it is the last claim time, not necessarily when the key was first seen. I checked this against storage's `complete`, which builds the result with `claimed.copy(state = Completed, jobId = ...)` (QueryJobs.scala around line 356).
     - Deciding staleness and performing the takeover belong to services and storage, not to this contract.
  2. **IdempotencyState scaladoc (correction).** It said "claimed and running (IN_PROGRESS)". That was inaccurate once takeovers exist, because an IN_PROGRESS record may belong to a holder that stopped. It now reads "claimed by a holder and not yet finished (IN_PROGRESS)". It adds that IN_PROGRESS does not prove the holder is still running, and that a stale IN_PROGRESS record can be taken over (with a link to IdempotencyRecord).
- /home/daniel/Projects/ScholarChain/modules/core/src/main/scala/scholarchain/core/config/ServicesRuntimeConfig.scala (uncommitted from this phase)
  3. **`maxTimeoutMs` scaladoc (precision).** The whole-handling bound listed "(idempotency claim, workflow, completion)". It now says "(idempotency claim or takeover, workflow, completion)". The format hook re-wrapped the rest of that paragraph; the words are unchanged.
- I checked other core idempotency text and left it unchanged because it is still accurate:
  - the IdempotencyRecordId formula doc (StableIds.scala);
  - the IdempotentOperation doc;
  - the `servicesRuntime.tables` doc;
  - the `idempotencyTtlSeconds` bounds.

COMMANDS RUN (one sbt server, `sbt --client` only):
- An sbt server was already running when I started (probably started by the format hook). I reused it.
- `sbt --client check` (run 1): EXIT=1. Core and all other modules passed. Services had 1 failure in `scholarchain.services.resilience.ResilienceSuite`, "the bulkhead times out slow work and rejects work beyond its capacity" (ResilienceSuite.scala:57): expected `Left(TimedOut)`, obtained `Left(Rejected)`.
- `sbt --client "services/testOnly scholarchain.services.resilience.ResilienceSuite"`: Passed: Total 6, Failed 0.
- `sbt --client check` (run 2): EXIT=1. Services had 1 failure, this time in a different suite: `scholarchain.services.worker.QueryWorkerSuite`, "a non-retryable workflow error fails the job at once" (QueryWorkerSuite.scala:130): expected `Failed(job-route-0001, INTERNAL)`, obtained `Unacked(job-route-0001, TERMINAL_WRITE_FAILED)`.
- `sbt --client "services/testOnly scholarchain.services.worker.QueryWorkerSuite"`: Passed: Total 28, Failed 0.
- `sbt --client check` (run 3): EXIT=0. Log: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/be43b2bc-ca98-439e-83e8-a11a2d0d68e3/scratchpad/repair08-domain/check3.log
- `sbt --client shutdown` printed "[info] disconnected". `pgrep -af "sbt|java"` then printed "no sbt JVM running".
- One read-only `ls` of `.claude/.last-test-run` was blocked by guard-dangerous (test-marker policy). I did not retry it.

TEST RESULTS (run 3, `sbt --client check`, exact observed lines):
  [info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
  [info] checkBuildPolicy: OK (13 projects; policy self-test, module graph, services test-fixture edges (no test artifacts on services Compile/Runtime/assembly), Scala versions, scopes, AWS SDK allowlist, bundled classpaths, pins, mirrors, storageIntegration and ragIntegration env)
  [info] Passed: Total 361, Failed 0, Errors 0, Passed 361
  [info] Passed: Total 361, Failed 0, Errors 0, Passed 361
  [info] Passed: Total 157, Failed 0, Errors 0, Passed 157
  [info] Passed: Total 130, Failed 0, Errors 0, Passed 130
  [info] Passed: Total 381, Failed 0, Errors 0, Passed 381, Ignored 2
  [info] Passed: Total 260, Failed 0, Errors 0, Passed 260, Ignored 3
  [info] Passed: Total 101, Failed 0, Errors 0, Passed 101
  [info] Passed: Total 135, Failed 0, Errors 0, Passed 135
  [info] Passed: Total 119, Failed 0, Errors 0, Passed 119
  [info] Passed: Total 3, Failed 0, Errors 0, Passed 3
  [info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
  [success] elapsed time: 541 s (0:09:01.0)
  EXIT=0
- Totals: 2008 passed, 0 failed, 5 ignored. This matches storage's agent-report-12 total, so no test count changed.

VALIDATION RESULTS:
- Doc-only diff: no validator, field, codec, schema-version or wire-example change.
- The frozen wire examples (idempotency-record-v1.json and the others) still pass WireContractSuite and JobContractSuite as part of `sbt check`.
- scalafmt check passes and checkBuildPolicy is OK.
- No new test was added, because no behaviour changed; the work order asked for documentation only.

CONTRACT CHANGES AND AFFECTED CONSUMERS:
- No contract change. The documentation now states the meaning that storage's `IdempotencyRepository.takeOver` (agent-report-12) and service-engineer's planned `QueryService.resume` already rely on.
- The modules that read this documentation are storage (takeOver, complete) and services (resume, the in-progress window). Neither needs a code change because of this edit.

ASSUMPTIONS:
- The "strictly later createdAt, expiresAt kept, identical otherwise" rule is documented as the contract's meaning only. Storage enforces it as a takeOver precondition; core's validator does not check it (it cannot see the previous record).

RISKS:
- **Flaky services tests (owner: service-engineer; I did not touch them).** Two timing-dependent tests failed under full-suite load and passed when run alone:
  - ResilienceSuite:57. A bulkhead with capacity 1 and queue 0 gets a second `run` right after the first returns. It can be `Rejected` before the first task's slot is released.
  - QueryWorkerSuite:130. The terminal write ran out of its time reservation under load, giving `TERMINAL_WRITE_FAILED`.
  - These failures can make `sbt check` fail for reasons unrelated to the change being tested. I recommend routing them to service-engineer.

MANUAL ACTION REQUIRED: None. Optionally, the orchestrator could route the two flaky services tests above to service-engineer.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none

NEXT GATE: service-engineer uses `takeOver` in `QueryService.resume` and adds the concurrent-retry test (it could also stabilise the two flaky tests). Then contract tests and the code-reviewer re-review of the whole phase diff, then human ratification.
```
