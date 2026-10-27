# Phase 05 agent report: entity-resolution-engineer (repair round 4)

Archived verbatim by the orchestrator.

STATUS: COMPLETE
OWNER: entity-resolution-engineer
WORK ORDER: Phase 05 repair round 4. The human architect ruled "no partial gold". Top-level evaluation mode is now only GOLD or NOT_GOLD.

FILES CREATED: none
FILES MODIFIED (all under modules/entity-resolution/):
- src/main/scala/scholarchain/er/evaluation/Evaluation.scala
  - Removed Mode.PartialGold and the PARTIAL reason branch.
  - Replaced the top-level rule and rewrote the scaladoc.
  - Dropped the now-unused `evaluated` val, which the unused-symbol lint rejected.
  - Reason text now lists each kind's queue-item count.
  - ReportVersion bumped from er-evaluation-report-v2 to er-evaluation-report-v3.
- src/test/scala/scholarchain/er/evaluation/EvaluationSuite.scala
- gold/labeling-instructions.md: the 200-pair rule paragraph now states the new rule and the assumption.
- No other file mentioned PARTIAL_GOLD. A grep over modules/entity-resolution finds it only in the new test's name (it asserts the value is absent).

COMMANDS RUN:
- `sbt --client "entityResolution/testOnly scholarchain.er.evaluation.EvaluationSuite"`, run before the main-code change.
- `sbt --client fmt` (twice).
- `sbt --client check` (three runs). The first run failed scalafmtCheck and the second failed on the unused `evaluated` val. Both were fixed, and the third passed.
- One sbt server was used throughout, with no runMain.

TEST RESULTS: In the pre-change run, 3 of 13 EvaluationSuite tests failed on the old code, as intended.

Final `sbt --client check`: exit status was not captured, but the output ends with the lines below. The earlier lines of that output (the entity-resolution suite and the other modules) were not captured and are not quoted.
```
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
Test run scholarchain.contracts.core.RejectRecordUnicodeContractSuite started
scholarchain.contracts.core.RejectRecordUnicodeContractSuite: finished 0.061s
Test run scholarchain.contracts.core.RejectRecordUnicodeContractSuite finished: 0 failed, 0 ignored, 3 total 0.064s
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] elapsed time: 310 s (0:05:10.0)
```

PER-CHANGE TABLE
| Change | Test name | Observed failing before |
|---|---|---|
| RESEARCHER at 200 plus WORK queue items below 200 gives top-level NOT_GOLD, with RESEARCHER=GOLD and WORK=NOT_GOLD still visible and the reason naming WORK | "200 researcher labels with work items in the queue below 200 is NOT_GOLD at the top level" (replaces the PARTIAL_GOLD test; the per-path sufficiency assertions are kept) | yes (obtained PartialGold) |
| An unlabeled WORK queue item blocks GOLD (RESEARCHER=GOLD, WORK=NOT_EVALUATED) | "a queue work item with no label at all still blocks GOLD for 200 researcher labels" | yes (obtained Gold) |
| The mode is only ever GOLD or NOT_GOLD | "the report mode has no PARTIAL_GOLD value" | yes |
| RESEARCHER at 200 with no WORK queue items gives GOLD; WORK is NOT_EVALUATED | "200 researcher labels and no work items in the queue is GOLD; WORK is not evaluated" | no. The old code also gave GOLD, so this is a regression guard that pins the "kind with no queue items does not block" half of the rule. |
| 199 researcher plus 1 work is NOT_GOLD | existing test, unchanged | no. It passed before and after, as expected. |

TOP-LEVEL RULE AS IMPLEMENTED:
- queueKinds is the set of entity kinds with at least one item in the review queue.
- mode = GOLD iff queueKinds is non-empty and every kind in it has at least 200 eligible labels (HUMAN, MATCH or NON_MATCH, non-synthetic, decided in the run). Otherwise mode = NOT_GOLD.
- A kind with no queue items has its own mode NOT_EVALUATED, as before. It neither makes the top level GOLD nor blocks it.
- A queue kind below 200 makes the top level NOT_GOLD, whether it has some labels (per-kind NOT_GOLD) or none (per-kind NOT_EVALUATED).
- `--require-gold` passes only on GOLD. The CLI was not touched.
- Unchanged: the 200 floor per kind, the 30-pair slice rule, and the per-kind modes.

GOLD-SET METRICS: not rerun. No gold labels exist, and none were created. With zero human labels the top level is NOT_GOLD, as before.

THRESHOLDS AND POLICY VERSION: no matching thresholds or policy version changed (policy er-policy-v2 as before). Only the evaluation report version moved, from er-evaluation-report-v2 to er-evaluation-report-v3. I judged that a bump was warranted because the report's mode enum lost PARTIAL_GOLD and the modeReason text changed. No JSON key was added or removed.

HUMAN LABELS NEEDED: unchanged. The human labels still have to be written against the committed queue, with at least 200 eligible labels for each kind that has queue items.

ASSUMPTIONS (for the human to confirm):
- The top-level rule above is a conservative interpretation of "no partial gold".
- An unlabeled queue kind counts against GOLD. If the architect would rather judge only kinds that have labels, the rule changes to use labeled kinds.
- A kind with no queue items (WORK today) stays NOT_EVALUATED. The code uses NOT_EVALUATED rather than NOT_APPLICABLE.

RISKS:
- Consumers that read `schemaVersion` or `mode` must handle v3. A grep found none in this module's own code or docs.
- If WORK items are later added to the queue, the top level cannot reach GOLD until WORK also has 200 human labels.

MANUAL ACTION REQUIRED: confirm or amend the top-level rule above.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: gold-set evaluation and match-policy review
