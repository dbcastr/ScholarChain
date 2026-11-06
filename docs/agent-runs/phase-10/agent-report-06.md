# Phase 10 agent report 06: rag-engineer (stage-progress hook, repair-05)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: rag-engineer
WORK ORDER: Phase 10 repair-05. Add a stage-progress hook to `CollaborationWorkflow` so a job worker can report the current stage (from agent-report-01, BLOCKED-ON EVIDENCE → rag-engineer item 1). Only `modules/rag/**` was edited.

Summary: the hook is in and `sbt check` passed (EXIT=0, 1860 tests passed, 0 failed). No core change was needed. Listener failures are recorded as a counter only, not in the audit.

New public signatures (package `scholarchain.rag.workflow`):
  trait StageListener { def stageCompleted(stage: String, millis: Long): Unit }
  object StageListener { val NoOp: StageListener }

  // in CollaborationWorkflow
  def run(queryId: String, question: String): Either[WorkflowError, WorkflowResult]   // now calls the overload below with StageListener.NoOp
  def run(queryId: String, question: String, progress: StageListener): Either[WorkflowError, WorkflowResult]
  def stageListenerFailures: Long   // count of listener exceptions on this workflow instance, across all runs
`StageListener` has a single abstract method, so a Scala lambda can be passed for it.

How the hook behaves:
- **When it is called:** `Run.mark` records the stage timing first, then calls `progress.stageCompleted(name, millis)` on the calling thread with the timing it just recorded. Calls come in order and match the run's own stage timings one for one.
- **Stage names:** they are the existing literal names, all valid under `QueryAuditRecord.isStageName`:
  - full run: query-planner, researcher-resolver, collaboration-metrics, path-finder, community-analyst, semantic-context, evidence-builder, answer-synthesis, claim-verification, audit
  - refused or unparsed question: query-planner, audit
  - unresolved identity: query-planner, researcher-resolver, evidence-builder, audit
  - deadline passed during synthesis: claim-verification is not reported
- **Exceptions:** listener exceptions are caught (`NonFatal`), counted in `stageListenerFailures`, and dropped. The message is never kept, so nothing leaks. They are not recorded as a StageIssue, because that would change the audit record and break the rule that a throwing listener gives the same audit as the no-op. Fatal throwables (VM errors, interrupts) are not caught.
- **The `audit` stage:** it is reported before the audit record and the answer are written. A worker must take the final outcome from the value `run` returns.
- **Null listener:** the new overload returns `InvalidRequest("no progress listener")` and writes nothing. I chose this; tell me if you would rather treat null as a no-op.
- **Unchanged behavior:** the two-argument `run` gives the same result as before. `StageClock` and the audit contract are unchanged.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/workflow/StageListener.scala
- /home/daniel/Projects/ScholarChain/modules/rag/src/test/scala/scholarchain/rag/workflow/StageProgressSuite.scala (7 tests)

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/rag/src/main/scala/scholarchain/rag/workflow/CollaborationWorkflow.scala (+38/-3: the `run` overload, `Run.mark` calls the listener and counts failures, `stageListenerFailures`)

COMMANDS RUN:
- `sbt "rag/testOnly scholarchain.rag.workflow.StageProgressSuite"` → "Passed: Total 7, Failed 0, Errors 0, Passed 7", [success].
- `sbt check` (one process, log at /tmp/claude-1000/-home-daniel-Projects-ScholarChain/be43b2bc-ca98-439e-83e8-a11a2d0d68e3/scratchpad/check.log) → EXIT=0.
- `sbt shutdown`, to look for a leftover server (see RISKS).
- One combined command (sbt check followed by `ls` of the test marker) was blocked by guard-dangerous.sh: "Test markers ... are written only by the sbt check tasks." This was correct, since the `ls` named the marker file. I did not retry any variant; the rerun was plain `sbt check`.

TEST RESULTS (observed in the `sbt check` log):
- Per-project "Passed: Total" lines: 344, 344, 130, 78, 350 (Ignored 2), 256 (Ignored 3), 101, 119, 135, then the contract-test runs at 3.
- Sum 1860, Failed 0, Errors 0.
- The log ends with: `[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run`.

What each StageProgressSuite test checks, and why it would fail if the hook broke:
1. **Successful run:** the reported (stage, millis) sequence equals `audit.stageTimings` exactly, names equal the full ten-stage list, every name passes `isStageName`, answer-synthesis is 7 ms (manual clock), and the failure count is 0.
2. **Synchronous ordering:** every call is on the caller's thread. At evidence-builder no model call has happened yet; at answer-synthesis exactly one has. At audit, neither the audit record nor the answer is stored yet.
3. **Throwing listener vs no listener:** each runs in its own fresh storage world with the same query ID. `WorkflowResult` and the audit are equal (`==`), the answer is not an abstention, and no issue mentions the listener. Every stage is still reported after the throws, and `stageListenerFailures` is 10 (0 for the plain run).
4. **Deadline:** a model that takes deadline+1 ms gives a DEADLINE_EXCEEDED abstention, identical with the throwing listener and with NoOp. claim-verification is not reported, and the failure count equals the number of calls.
5. **Abstaining paths** (refused window, unparsed "Zhang", not-found "Nobody Atall"): each reports exactly the stages it reaches, equal to its audited timings, makes no model call, and reports the same stages with a throwing listener.
6. **Null listener:** INVALID_REQUEST, and no audit or plan is written.
7. **Invalid query ID or null question:** no stage is reported.

VALIDATION RESULTS: the scalafmt check passed as part of `sbt check`. I did not run a separate mutation test; tests 1, 3 and 5 directly cover the listener not being called, an exception escaping, and stages being missing.

PROMPT AND MODEL VERSIONS: unchanged. answer-synthesis-v1, semantic-context-preamble-v1, answer-synthesis-output-v1, collaboration-workflow-v1. No prompt, schema or stage-version change; the hook does not change the audit.

GROUNDEDNESS AND RETRIEVAL RESULTS: not affected (no retrieval, synthesis or verification change). The rag benchmark suite (BenchmarkSuite) ran inside `sbt check` and passed.

ASSUMPTIONS:
- Recording failures as a counter only is enough. Adding a StageIssue would contradict the work order's rule that a throwing listener yields an identical audit.
- The counter is per workflow instance, not per run. Services can read the difference before and after a run if they need a per-run count.
- On a repeated identical query, the listener reports this run's stage timings, while `run` returns the audit stored by the first run. Their millis can differ; this is documented on `StageListener`.

RISKS:
- The listener runs synchronously, so a slow listener adds its time to the next stage and to the deadline. This is documented; service-engineer should keep the per-stage job update bounded, or make it asynchronous on its side.
- After `sbt check`, one sbt server process is still running (PID 1661613: sbt-launch 2.0.11 with `--detach-stdio`, started 17:11:19, parent is a WSL terminal session started 14:46). My runs used sbt 1.12.15 in one-shot mode, and `sbt shutdown` did not stop it. It looks like the human's IDE or terminal server, so I did not kill it. The human may want to stop it, since memory is tight.

MANUAL ACTION REQUIRED: none. Optionally, check the sbt server above.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: service-engineer rerun (it can now call `run(queryId, question, progress)`), then code-reviewer reviews the phase diff, including retrieval and groundedness evaluation.
```
