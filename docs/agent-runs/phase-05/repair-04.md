# Phase 05 repair 04: human ruling, no partial gold

Assembled by the orchestrator. Trigger: a human architect decision, not a review finding. The human ruled "Let's not do partial gold" (on the PARTIAL_GOLD top-level mode introduced in repair 01, finding 5). The human also ruled to keep the name rule `er-name-compat-v1` strict, and accepted the adjudication prompt placement under `modules/entity-resolution/**`.

| Change | Owner | Outcome | Evidence |
|---|---|---|---|
| Remove the PARTIAL_GOLD top-level mode | entity-resolution-engineer | Done. The top level is only GOLD or NOT_GOLD. Per-kind modes and the 200-pair floor per kind are unchanged. The report version moved to `er-evaluation-report-v3`. | agent-report-05.md. Before the main-code change, 3 of 13 EvaluationSuite tests failed on the old code. |

Top-level rule as implemented (an interpretation by the agent and orchestrator, still to be confirmed by the human): GOLD only if every entity kind that has items in the review queue has at least 200 eligible human labels. A kind with no queue items (WORK today) is NOT_EVALUATED and does not block. An unlabeled queue kind blocks GOLD.

## Rerun evidence: partly captured

The agent's third `sbt --client check` ended with these lines. Its exit status and the earlier output lines (including the entity-resolution and core totals) were not captured, so they are not shown here.

```
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] elapsed time: 310 s (0:05:10.0)
```

The `markTestRun` line can appear only if every earlier check step passed. The entity-resolution test count after this round was not observed.

No code-reviewer re-review was run for this round. It changed evaluation reporting only, not matching.
