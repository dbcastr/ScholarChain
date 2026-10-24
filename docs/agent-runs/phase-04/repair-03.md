# Phase 04 repair 03: code-review round 1 findings

Assembled by the orchestrator. Trigger: review-report.md, VERDICT REQUEST_CHANGES (1 major, 3 minor), with rulings (a)-(d).

| Finding | Owner | Outcome | Evidence |
|---|---|---|---|
| 1 (major): the graph-export manifest declared the wrong partition keys for works, author-mentions and abstracts | hadoop-engineer | Fixed. The manifest now uses `partition-key-template-v1` templates that match the real shuffle keys. An independent per-record test in the hadoop module and a multi-source adversarial test both check this; a mutation that restored the old key failed the test. | agent-report-06.md, test-report-04.md |
| 2 (minor): identical retained rejects were collapsed without being counted | hadoop-engineer, test-engineer (pins moved first) | Fixed. Paths are indexed `ee[i]`, `works.external-id[k]` and `organization[k]`; collapsed copies are counted as `reject.DUPLICATE`; pipeline-report.json gains a `rejectReconciliation` section. | agent-report-06.md, test-report-04.md |
| 3 (minor): OversizeBlock had no provenance, and its sample size was hardcoded | hadoop-engineer, domain-engineer | Fixed. OversizeBlock and ConflictRecord carry Provenance. A new required core config key, `hadoop.blocking.oversizeSampleMembers` (1..maxBlockSize), has replaced a temporary default. | agent-report-06.md, agent-report-domain-03.md, agent-report-06b.md |
| 4 (minor): BuildPolicy scaladoc was attached to the wrong definition | build-engineer | Fixed (comment placement only). | agent-report-build-03.md |
| Ruling (c): report dblp TRUNCATED/OVERSIZE counts | hadoop-engineer | pipeline-report.json `dblpRecordBoundary` section and a CLI escalation line. | agent-report-06.md |

Rulings (a) (no version bump; labels freeze at this phase's commit) and (d) (10-minute check acceptable) needed no change.

## Intermediate failures (recorded honestly)

- The orchestrator scheduled hadoop-engineer, test-engineer and build-engineer in parallel, and also ran its own `sbt check`. The concurrent sbt JVMs caused severe CPU and memory contention:
  - build-engineer's check took 1h39m and failed on timeouts only (core 4 and 5, hadoop 2);
  - one sbt build-definition run failed with NoClassDefFoundError;
  - test-engineer's adversarial fork was killed (exit 137).
  The orchestrator's own background check was stopped. After that the work was serialized, with one sbt process at a time.
- hadoop-engineer and test-engineer both stopped once on API usage limits, then resumed.
- Adding the required core key turned the check red (21 "required key is missing" failures) until the hadoop config and the adversarial suite's config text were updated. That was an expected hand-off.

## Final rerun evidence (test-engineer, run 3; the only sbt process running; exit 0)

```
core:             Passed: Total 185, Failed 0, Errors 0, Passed 185
core2_12:         Passed: Total 185, Failed 0, Errors 0, Passed 185
hadoop:           Passed: Total 101, Failed 0, Errors 0, Passed 101
adversarialTests: Passed: Total 135, Failed 0, Errors 0, Passed 135
contractTests:    Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
```
