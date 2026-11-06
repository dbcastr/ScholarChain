# Phase 10 agent report 10: rag-engineer (review repair, repair-07 rag part)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: rag-engineer
WORK ORDER: Phase 10 repair-07, rag part: switch the workflow to `query-audit-v2`. I added the authenticated principal to both `CollaborationWorkflow.run` entry points and record it on the audit. A different principal reusing a query ID now fails closed, and `servableAnswer` is scoped by principal. I edited only modules/rag/**.

The rag work is done and its tests pass (260, up from 256). `sbt check` still fails (EXIT=1), and every failure is in modules/services. That was expected until service-engineer runs; the 3 errors are quoted under BLOCKED-ON EVIDENCE.

NEW PUBLIC SIGNATURES (package scholarchain.rag.workflow):
  // CollaborationWorkflow (instance)
  def run(queryId: String, question: String, principalId: String): Either[WorkflowError, WorkflowResult]
  def run(queryId: String, question: String, principalId: String, progress: StageListener): Either[WorkflowError, WorkflowResult]
  // The old run(queryId, question) and run(queryId, question, progress) are gone.
  // object CollaborationWorkflow
  val PrincipalMismatch = "PRINCIPAL_MISMATCH"
  def servableAnswer(ports: AuditPorts, queryId: String, principalId: String, recheck: Option[GraphAccess] = None): Either[NotServable, AnswerResponse]

HOW IT BEHAVES:
- **Order of input checks in `run`:**
  1. A malformed query ID: INVALID_REQUEST "malformed query ID".
  2. A principal that fails `PrincipalId.isValid` (null included): INVALID_REQUEST "malformed principal ID".
  3. A null question, then a null listener: INVALID_REQUEST.
  - In every case nothing is written, no stage is reported and no model is called.
- **Audit record:** it is now `QueryAuditRecord(SchemaVersion = "query-audit-v2", qid, Some(principalId), questionHash, ...)`. Its `schemaVersions` list now contains "query-audit-v2", because it uses `QueryAuditRecord.SchemaVersion`. Abstaining paths (refused plan, unparsed name, unresolved name, deadline, verification failure) record the principal too.
- **Replay path (`writeAudit` on CONFLICT):** the principal is checked before `checkAgainst`. If `checkPrincipal(prior, principalId)` finds a problem, the run returns AUDIT_FAILED "query audit: the audit stored for this query ID was not recorded for this principal; use a new query ID".
  - The message does not name the other principal.
  - The prior audit is never returned, and the answer is never written.
  - A stored legacy v1 audit has no principal, so a replay over it also fails closed.
  - The owner's identical replay is unchanged: idempotent, outcome Unchanged.
- **servableAnswer: yes, it must check the principal, so I changed its signature.** It is the other place that returns a stored answer for a query ID: job results, idempotent SYNC replays, and the read-only jobs-api engine.
  - Why: services checks job or idempotency ownership first, but without this check a mismatch between the job's principal and the audited principal could still serve another principal's answer. Now that the audit records the principal, the check is cheap and fails closed.
  - When the code is returned:
    - Before any read, if the principal is malformed.
    - Right after the audit is read and before anything else of the answer is examined, if the stored audit was not recorded for the caller. This includes any v1 audit, which serves nobody.
  - The other NotServable codes and their order are unchanged (NO_ANSWER, UNAUDITED, then the hash, bundle, audit and re-check codes).
  - Services' `Faults.notServable` already maps any code other than READ_FAILED to the generic "not servable" dependency fault, so it needs no change.
- **Not changed:** no prompt, output schema, stage version or workflow version changed. `checkAgainst` is not affected. Evidence stays shared, as the human decided.

FILES CREATED: none in this repair. StageListener.scala and StageProgressSuite.scala are from repair-05 and still untracked.

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/workflow/CollaborationWorkflow.scala
  - the `run` overloads with `principalId` and the principal check
  - `Run` carries the principal
  - `writeAudit` checks the principal
  - `auditRecord` writes `Some(r.principal)`
  - `servableAnswer` gains `principalId` and `PrincipalMismatch`
  - doc text now says query-audit-v2
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/workflow/WorkflowConfig.scala: doc text at lines 81, 95 and 110 changed from v1 to v2.
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/workflow/StageListener.scala: the NoOp doc now names `run(queryId, question, principalId)`.
- /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/workflow/WorkflowHarness.scala: adds `val Principal = "demo-client"`.
- /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/workflow/AuditSuite.scala
  - the v2 assertions
  - `principalId == Some(demo-client)` and `checkForWrite` is empty
  - the `schemaVersions` list contains v2 and not v1
  - 4 new tests (listed under TEST RESULTS)
  - the `AuditAsLegacyV1` read wrapper
- /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/workflow/StageProgressSuite.scala: every call now passes a principal; the invalid-request test adds a malformed principal (no stage reported, no audit written).
- Call sites updated with `WorkflowHarness.Principal` (72 `run`/`servableAnswer` calls in total, inserted by a paren-aware script in the scratchpad, then scalafmt) under /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/workflow/: AttributionSuite, BenchmarkSuite, ClaimTextSuite, CommunityTeamSuite, CommunityViewSuite, CountRankYearSuite, IdentitySafetySuite, ModelOutputSuite, NameIndexDirectorySuite, NumberBindingSuite, PlannerInjectionSuite, ResolverGraphSuite, SubjectRuleSuite, VerifierSuite.

COMMANDS RUN (one sbt server through `sbt --client`; none was running at the start):
- `sbt --client "rag/scalafmtAll; rag/Test/scalafmtAll"`: "Reformatted 1 Scala sources", "Reformatted 15 Scala sources", [success].
- `sbt --client "rag/Test/compile"`: [success], EXIT=0.
- `sbt --client "rag/test"`: "Passed: Total 260, Failed 0, Errors 0, Passed 260, Ignored 3", [success], EXIT=0.
- Mutation check: `python3 -I <scratchpad>/mutate.py`. It applied one mutant at a time to CollaborationWorkflow.scala, ran `rag/testOnly` on AuditSuite and StageProgressSuite, then restored the file. All 5 mutants were killed:
  - writeAudit principal check removed: 2 failures (the cross-principal test and the legacy-v1 test)
  - run principal validation removed: 2 (StageProgressSuite invalid requests, AuditSuite malformed principal)
  - servableAnswer pre-read principal check removed: 1
  - servableAnswer audit principal check removed: 2
  - auditRecord writing a constant "demo-client": 2
  - Afterwards `sha256sum -c` printed "CollaborationWorkflow.scala: OK".
- `sbt --client "rag/scalafmtCheckAll; rag/Test/scalafmtCheck; scalafmtSbtCheck; rag/Test/compile; rag/test"`: EXIT=0, "Passed: Total 260, Failed 0, Errors 0, Passed 260, Ignored 3", [success].
- `sbt --client check`, run once: EXIT=1. The log is 28 lines with 24 [error] lines, all under modules/services/src/main. Exact tail:
  [info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
  [info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain)...
  [info] scalafmt: Checking 2 Scala sources (/home/daniel/Projects/ScholarChain)...
  [info] compiling 3 Scala sources to .../modules/services/target/scala-3.3.8/classes ...
  [error] -- [E007] Type Mismatch Error: .../modules/services/src/main/scala/scholarchain/services/app/QueryService.scala:43:31
  [error] 43 |      w.run(queryId, question, progress).map(_.answer)
  [error]    |          Found:    (progress : scholarchain.rag.workflow.StageListener)
  [error]    |          Required: String
  [error] -- [E171] Type Error: .../modules/services/src/main/scala/scholarchain/services/app/QueryService.scala:45:42
  [error] 45 |      CollaborationWorkflow.servableAnswer(ports, queryId)
  [error]    |missing argument for parameter principalId of method servableAnswer in object CollaborationWorkflow: (ports: scholarchain.rag.workflow.AuditPorts, queryId: String,
  [error]    |  principalId: String, recheck: Option[scholarchain.rag.workflow.GraphAccess]): ...
  [error] -- [E171] Type Error: .../modules/services/src/main/scala/scholarchain/services/runtime/Composition.scala:383:42
  [error] 383 |      CollaborationWorkflow.servableAnswer(ports, queryId)
  [error]     |missing argument for parameter principalId of method servableAnswer ...
  [error] three errors found
  [error] (services / Compile / compileIncremental) Compilation failed
  [error] elapsed time: 3 s
- `sbt --client shutdown` printed "[info] disconnected"; pgrep then printed "no sbt JVM running".

TEST RESULTS:
- rag: 260 passed, 0 failed, 3 ignored (opt-in AWS suites). Before this repair it was 256, so +4 tests.
- New AuditSuite tests:
  1. "the authenticated principal is recorded in the stored audit": for the principals demo-client, analyst-7 and 0:
     - The stored audit equals the returned one, with `principalId = Some(p)` and schema v2.
     - `isRecordedFor` is true for p and false for someone-else.
     - `servableAnswer(ports, qid, p)` returns the answer.
     - The three abstaining paths also record analyst-7.
  2. "a malformed principal is an INVALID_REQUEST: nothing is written, no stage is reported": for null, "", "Not A Principal", "Demo-Client", "-demo", "demo_client", "demo-client\n" and 65 × "a":
     - Both overloads return INVALID_REQUEST "malformed principal ID".
     - The listener sees no stage and there is no model request.
     - No plan, answer or audit is stored.
     - `servableAnswer` returns PRINCIPAL_MISMATCH.
  3. "the same query ID under another principal fails closed and serves nothing of the first":
     - Same question, evidence and model output; only the principal differs ("other-client").
     - The run returns AUDIT_FAILED, and the message does not contain "demo-client".
     - The stored audit and answer are unchanged.
     - `servableAnswer` returns PRINCIPAL_MISMATCH for other-client and the answer for demo-client.
     - The owner's replay is still idempotent (audit outcome Unchanged).
  4. "a stored legacy query-audit-v1 audit (no principal) serves its answer to nobody": the stored audit is read back re-encoded as v1.
     - `servableAnswer` returns PRINCIPAL_MISMATCH.
     - A replay returns AUDIT_FAILED.
     - The stored answer is unchanged.
- StageProgressSuite: a malformed principal reports no stage and writes no audit.
- Other modules: not run on their own. `sbt check` stopped at services compilation. `.claude/.last-test-run` was not touched.

VALIDATION RESULTS:
- The rag scalafmt checks and scalafmtSbtCheck pass.
- checkBuildPolicy: not confirmed. No "checkBuildPolicy" line appeared in the check log before the services compile error, the same as domain-engineer and storage-engineer saw.

PROMPT AND MODEL VERSIONS: unchanged.
- Prompts: answer-synthesis-v1, semantic-context-preamble-v1 and the abstention prompt.
- Output schema: answer-synthesis-output-v1.
- Workflow: collaboration-workflow-v1, with all stage versions as before.
- The only changed schema reference is the audit schema, now query-audit-v2.
- No model identifiers changed.

GROUNDEDNESS AND RETRIEVAL RESULTS:
- No retrieval, synthesis, verification or answer-policy logic changed.
- BenchmarkSuite (the offline benchmark-query and groundedness suite) ran inside `rag/test` and passed, with its existing assertions unchanged apart from the added principal argument.
- Abstention behavior is unchanged except for the new INVALID_REQUEST on a malformed principal, which happens before any stage.

ASSUMPTIONS:
- Argument order is `run(queryId, question, principalId[, progress])`. Because `progress` moved to fourth place, services' old three-argument call fails to compile instead of silently changing meaning.
- `servableAnswer` returns PRINCIPAL_MISMATCH, not NO_ANSWER, on a principal mismatch. Services maps it to the same generic fault, and callers have already proved they own the job or idempotency record, so this reveals nothing new. If services wants explain-style 404 semantics here, that is decided in services.
- Rejecting a malformed principal at the workflow entry point is enough. The workflow does not authenticate; services passes the principal it authenticated, or the job's principalId in the worker.

RISKS:
- A cross-principal reuse of a query ID is detected only at the audit write. By then the plan (if absent) and the content-derived bundle may already have been written idempotently, and both are shared or immutable. A practical race only exists if query IDs were client-chosen; services generates them as UUIDs (`QueryService.newQueryIds`).
- Changing the `servableAnswer` signature also breaks services' `AnswerEngine.stored(queryId)`. That seam needs a principal parameter (see below).

MANUAL ACTION REQUIRED: none from the human.

BLOCKED-ON OWNER: service-engineer (next in the repair-07 sequence). Nothing blocks rag itself.

BLOCKED-ON EVIDENCE (what service-engineer needs to change):
- QueryService.scala:43: `w.run(queryId, question, principalId, progress)`. Thread the authenticated principal through `AnswerEngine.answer`; the worker passes the job's `principalId`.
- QueryService.scala:45 and Composition.scala:383: `CollaborationWorkflow.servableAnswer(ports, queryId, principalId)`. This means `AnswerEngine.stored(queryId)` needs a principal parameter, and the job-result and idempotent-replay paths pass the principal they authenticated (or the job's or record's principal, which they already check equals the caller).
- Optional: map NotServable PRINCIPAL_MISMATCH explicitly. Today it falls into the generic "not servable" fault, which is safe.
- Explain scoping (`QueryAuditRecord.isRecordedFor`) and the other repair-07 findings stay with service-engineer, as in agent-report-08.

NEXT GATE: service-engineer repair-07, then `sbt check` green with markTestRun observed, then code-reviewer re-review (including retrieval and groundedness evaluation), then human ratification.
```
