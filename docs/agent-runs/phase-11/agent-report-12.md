# Phase 11 agent report 12: service-engineer, repair-13 (services follow-up to the v2 prompt)

Archived verbatim by the orchestrator from the service-engineer's final report.

```text
STATUS: COMPLETE (services scope; the gate is met: `services/test` passes 196/196). `sbt check` stopped where it was expected to, at the adversarialTests Test/compile step (test-engineer). One design gap is open for a human decision: explain carries each claim's status but not its uncertainty label. See ROUTE TABLE and MANUAL ACTION REQUIRED.
OWNER: service-engineer
WORK ORDER: docs/agent-runs/phase-11/repair-13.md (services follow-up to the answer-synthesis-v2 prompt).

FILES CREATED: none

FILES MODIFIED (test-only; no main source changed, `git diff -- modules/services/src/main` is empty)
- /home/daniel/Projects/ScholarChain/modules/services/src/test/scala/scholarchain/services/EndToEndSuite.scala
  - Task 1, the line-194 failure: the test now checks `promptVersions.contains(Prompts.AnswerSynthesis.id)` and `stageVersions == w.built.workflow.stageVersions`. Both come from rag itself, so the suite follows rag's versioning and contains no version literals.
  - Task 3: `World` now takes a `WorkflowWorld.Loaded` parameter. Two new real-HTTP tests run over rag's incomplete world. It is built like CompletenessSuite's worldC: `withUnexpandedTeam(Set("carmen","esther"), componentOf("esther") -- members)`, using `UnexpandedWork` and `PairExpansionLimit`.
- /home/daniel/Projects/ScholarChain/modules/services/src/test/scala/scholarchain/services/ServiceFixtures.scala
  - The FakeEngine's stored records now use named labels that clearly belong to the fake: `PlannerVersion="fake-planner-v1"`, `BuilderVersion="fake-evidence-builder-v1"`, `PromptVersions=Vector("fake-synthesis-prompt-v1")`, `StageVersions=Vector("fake-workflow-v1", PlannerVersion, "fake-claim-verifier-v1")`.
  - These replace the literals answer-synthesis-v1, claim-verification-v1, query-planner-v1, collaboration-workflow-v1 and evidence-builder-v1. A doc comment explains why.
  - The metric item's provenance now uses `MetricVersion` instead of repeating the literal.
- /home/daniel/Projects/ScholarChain/modules/services/src/test/resources/scholarchain/services/wire/query-response-v1.json, job-result-v1.json, explain-response-v1.json: the same label strings changed to the fake labels. Nothing else changed: no shape, hash or ID.

DECISION ON THE FROZEN WIRE FIXTURES (task 2): the version strings are incidental, so I decoupled them.
- The REST contract freezes the field names, their shape, and the fact that recorded `plannerVersion`, `promptVersions` and `stageVersions` are passed through unchanged. It does not freeze their values; those are rag data.
- The fixture records come from a fake engine, not rag. Writing rag's identifiers into them meant every rag version bump would either break the frozen examples or leave them looking stale.
- With fake-owned labels, the examples stay byte-stable however rag versions move. Rag's live values are checked only in EndToEndSuite, against rag's own constants.
- Other searches:
  - `researcher-metrics-v1` appears in services only as a metricVersion label: `MetricVersion`, `MetricRecordId`, the audit's `metricVersions`, and now the provenance producerVersion. It is never used as a schema. Left as is, as the work order allows.
  - No services file mentions metric-record, graph-path, community-view, graph-evidence, metric-glossary, fact-text, answer-policy, path-finder, collaboration-metrics, community-analyst, or er-policy versions.
  - `sc-researcher:er-v1:...` node IDs come from storage's StorageFixtures and are not rag versions.
  - Stage names without a version (QueryWorkerSuite, JobsRoutesSuite) are unaffected.

COMMANDS RUN (one sbt process at a time; none is left running, `pgrep` shows 0)
- `sbt -batch fmt services/test`: exit 0, `Passed: Total 196, Failed 0, Errors 0, Passed 196`. That is the 194 existing tests plus 2 new; EndToEndSuite 4/4.
- Mutation run:
  - I backed up QueryService.scala and JobService.scala to the scratchpad and changed `QueryService.response` and `JobService.result` to drop every claim's `uncertainty`.
  - `sbt -batch "services/testOnly ...EndToEndSuite ...WireContractSuite"`: exit 1, `Failed: Total 41, Failed 2, Passed 39`.
  - Both new tests failed at EndToEndSuite.scala:340, the byte-for-byte claim comparison.
  - WireContractSuite stayed 37/37. Its frozen labels are null, so it cannot catch a dropped label; that gap is why the new tests exist.
  - Files restored, and `cmp` confirms they are byte-identical.
- `sbt -batch check`: exit 1 (below).
- An earlier shell heredoc that edited EndToEndSuite was blocked by guard-dangerous. This is the known false positive on `.key` (here `_.key`), reported in agent-report-07 and agent-report-11. I did not retry it in shell and made the edit with the Edit tool instead.

TEST RESULTS
- services: 196 passed, 0 failed, 0 ignored.
- New tests:
  1. "synchronous: a lower-bound claim reaches the client PARTIALLY_SUPPORTED with its label intact". POST /v1/query asks "How many distinct coauthors does Carmen Diaz have?".
     - Rag's recorded answer (QuerySession) holds Carmen's DISTINCT_COAUTHOR_COUNT claim as PARTIALLY_SUPPORTED. Its label contains "lower bound" and `UnexpandedWork`.
     - Every claim's raw wire `verificationStatus` string and raw `uncertainty` value equal the recorded ones exactly, and the whole wire answer decodes to the recorded AnswerResponse.
     - The cited evidence of the lower-bound claims resolves (200).
     - GET /v1/explain lists the same claim IDs and statuses, PARTIALLY_SUPPORTED included.
     - The idempotent replay (`idempotent-replayed: true`) returns the identical answer JSON, and the workflow runs only once.
  2. "asynchronous: GET /v1/jobs/{id}/result carries the lower-bound claim and its label". ASYNC submit, then a worker poll, then the job result. Same checks, plus explain.

VALIDATION RESULTS (`sbt check`, exit 1, observed)
- markTestAttempt touched .claude/.last-test-attempt. The scalafmt checks passed, and compile and build-policy steps succeeded.
- It stops only at `(adversarialTests / Test / compileIncremental) Compilation failed`, with two E007 errors:
  - tests/adversarial/src/test/scala/scholarchain/adversarial/support/EvidenceWorld.scala:50:4 (`Vector.empty`: found Vector[Nothing], required Long);
  - EvidenceWorld.scala:51:4 (`None`: found None.type, required Vector[String]).
- These are the expected test-engineer items. The check aborts at Test/compile, so no test counts come out of `sbt check`; the services counts above are from `services/test`.
- markTestRun did not run, so the Stop-hook marker is still stale until test-engineer's fix lets `sbt check` pass.

ROUTE TABLE AND STATUS MAPPING (unchanged in this repair; how claim status and label travel)
- POST /v1/query, sync 200 `query-response-v1`: `answer` is core's AnswerResponse, passed through unchanged. Each claim carries `verificationStatus`, one of VERIFIED, PARTIALLY_SUPPORTED, UNSUPPORTED or CONFLICTING, plus `uncertainty` (string or null). Nothing is truncated or renamed. Async returns 202 `job-reference-v1`.
- GET /v1/jobs/{id}/result: 200 `job-result-v1` with the same AnswerResponse, served by rag's `servableAnswer`. Returns 202 while pending and 404 for an unknown job or another principal's job.
- GET /v1/explain/{queryId}: 200 `explain-response-v1`. `verification.claims` is core's `ClaimVerification(claimId, status)`, so the status (PARTIALLY_SUPPORTED included) arrives intact, but there is no `uncertainty` field. The label is not dropped by services: core's `query-audit-v2` audit record, written by rag, never stores it, and explain is defined as the audit's recorded fields. Returns 404 for an unknown query or another principal's query.
- Error model, timeouts and auth are unchanged: `error-v1`, per-request trace and request IDs, a whole-request budget bounded by `query.maxTimeoutMs`, and API-key Bearer auth with scopes.

ASSUMPTIONS
- The REST contract's "uncertainty with every answer" (spec item 15) applies to answer-bearing responses, meaning the query result and the job result. Explain is an audit view and was not designed to carry claim text or labels.
- Rag's EchoModel restates Carmen's distinct coauthor count, and claim-verification-v2 labels it as a lower bound in worldC (CompletenessSuite test 3). The new tests check this as a precondition and would fail loudly if rag changed it.

RISKS
- Explain clients see PARTIALLY_SUPPORTED without the reason. A sync caller who loses the POST response can recover the label only through an idempotent replay, which lasts while the idempotency record and session copy live.
- The fake-label change rewrites three frozen wire examples once. Field shapes and hashes are unchanged; only label strings differ.

MANUAL ACTION REQUIRED: human decision on whether GET /v1/explain must also carry claim uncertainty labels. Options:
  (a) Keep it as it is (status only), documented as the audit view. No change needed.
  (b) Durable fix: core adds `uncertainty: Option[String]` to `ClaimVerification`, which means a new audit schema `query-audit-v3` (domain-engineer). Rag records it in `CollaborationWorkflow` audit assembly, around line 737, `ClaimVerification(c.claimId, c.verificationStatus)` (rag-engineer). Storage decodes it (storage-engineer). Services then adds the field to explain under `explain-response-v2`.
  (c) Services-only, interim: explain also reads the session answer, accepts it only if its answerHash matches the audit's, and joins the labels. This depends on the session TTL, as `plan` already does, and is still a contract change (`explain-response-v2`).
  I made no change pending this decision.

BLOCKED-ON OWNER: none for this order. Follow-up for a green `sbt check`: test-engineer, tests/adversarial/.../support/EvidenceWorld.scala:50-51, as already routed. If option (b) is chosen: domain-engineer, then rag-engineer and storage-engineer, then service-engineer.
BLOCKED-ON EVIDENCE: logs in /tmp/claude-1000/-home-daniel-Projects-ScholarChain/2ead6c40-da1c-46ed-a2e2-41bda3a1f4e5/scratchpad/: services-test-r13.log, services-mutation-r13.log, check-r13.log.
NEXT GATE: API tests, sbt check (after test-engineer's EvidenceWorld fix), code review including the decision to decouple the wire-fixture labels and the explain-label question.
```
