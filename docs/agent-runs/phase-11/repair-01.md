# Phase 11 repair 01: routing of review-report findings (round 1)

## Source

- `review-report.md` (code-reviewer, full repository at HEAD `96654ed`), verdict `REQUEST_CHANGES`, with three verified major findings (F1, F2, F3), three minor findings (F4, F5, F7), one nit (F6), and two unverified items (U1, U2).
- The test-engineer report is still pending when this record is written. Its failing tests are routed in a later repair record.

## Findings grouped by owner

| Finding | Severity | Owner | Routing |
|---|---|---|---|
| F1: oversize-team works are excluded from the edge-derived metrics without any flag (`HadoopExport.scala:78-87`, `TeamStats.scala:59-82`, `WindowAnalytics.scala:158-235`) | major | spark-engineer | Routed. If a core field is needed, the change is a dependent change for domain-engineer, returned as `BLOCKED-ON`. |
| F2: assignments with UNRESOLVED candidate links are emitted as ACCEPTED with confidence 1.0 (`Resolver.scala:447-464, 481`) | major | entity-resolution-engineer | Routed. If storage's name index or rag must honour a new field, those are dependent changes, returned as `BLOCKED-ON`. |
| F3: the reviewer's read-only shell allowlist can be bypassed (`guard-dangerous.sh:224-225, 309-330, 339-341`) | major | factory-engineer | Routed by human decision (see below). The diff is prepared for ratification. |
| F4: format-scala.sh runs at the root aggregate, a write can land late after the timeout, and the path is unquoted (`format-scala.sh:37-41`) | minor | factory-engineer | Routed by human decision. |
| F5: the Stop/SubagentStop test gate ignores `agent_type` and blocks the read-only reviewer (`verify-tests-ran.sh:24-57`) | minor | factory-engineer | Routed by human decision. |
| F6: quoted `\|` and `(` cause false-positive refusals, and `sed -n` is not allowlisted (`guard-dangerous.sh:76, 225`) | nit | factory-engineer | Routed by human decision. |
| F7: range downloads have no byte cap when a server ignores Range (`datasets/scripts/common.sh:101-121`) | minor | dataset-engineer | Routed. |
| U1: root cause of the Phase 10 empty `JsonBody.scala` | unverified | factory-engineer | Folded into F4. factory-engineer reports whether it confirmed the cause. |
| U2: path templates filter windows only after the variable-length expansion (`GraphQueries.scala:95-107`) | unverified | storage-engineer | Not routed for a fix. It fails closed (timeout), and it needs a bounded Neptune load test, which cannot run before Phase 12/14 infrastructure exists. Recorded as a residual risk for the human gate. |

## Human decisions (recorded by the orchestrator from the human architect's answers in this session)

- **F3–F6 (constitutional):** "Prepare diff now." factory-engineer prepares the complete hook diff with its audits in Phase 11. Nothing takes effect as policy until the human ratifies the change and restarts the session.
- **Commit f920af1 process note** ("Upgrade Scala to 2.13 for Spark", human-made, touching build-engineer, dependency-updater, and domain-engineer files with no agent report or review record): "Disclose only." It is recorded here and in the human-gate risks. No retroactive agent run.

## Sequencing

Only one sbt process may run at a time. Hook scripts take effect for running agents as soon as they are edited, so factory-engineer waits until test-engineer has finished.

1. test-engineer finishes its first pass. Its report is archived as `test-report.md`, and its failing tests are grouped by owner in `repair-02.md`.
2. factory-engineer: F3–F6 (and U1), fresh context, constitutional diff, `validate-agent-files.sh`, `bash -n`, and audits. It does not need sbt.
3. spark-engineer: F1, plus any Spark-owned failing tests. Fresh context; ends with `sbt check`.
4. entity-resolution-engineer: F2, plus any ER-owned failing tests. Fresh context; ends with `sbt check`.
5. dataset-engineer: F7. Fresh context; dataset validation.
6. Further owners, as the test report requires.
7. test-engineer reruns the relevant adversarial tests, and code-reviewer re-reviews the complete diff.
