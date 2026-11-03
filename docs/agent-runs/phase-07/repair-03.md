# Phase 07 repair loop 03: removing graph policy v1 from test data, and review-report-02 finding 2

Assembled by the orchestrator. Source: `review-report-02.md` (code-reviewer, `APPROVE`, two minor findings) and a human decision.

## Human decision

- The human asked: "Can we get rid of coauthor-graph-c1 since the deployment will be v2?" (read as `coauthor-graph-v1`). The orchestrator routed removal of the label from `core` and `storage` test data, kept four intentional Spark mentions (the v1→v2 history comment in `modules/spark/config/spark-local-bounded.yaml`, the doc comment in `CoauthorGraph.scala`, the v1-vs-v2 comparison test, and the absence assertion in `PipelineSuite.scala`), and left `docs/agent-runs/**` history unchanged. Because storage-engineer had to run anyway, review-report-02 finding 2 was folded into the same pass, and the human was told so.

## Routing, in order

| Step | Owner | Work routed | Result | Evidence |
|---|---|---|---|---|
| 05a | domain-engineer | `coauthor-graph-v1` → `coauthor-graph-v2` across `modules/core/src/test/**`; recompute dependent known answers with the independent oracle; keep a label-sensitivity test | `STATUS: COMPLETE`. Two known answers changed (coauthor edge, graph edge) plus one new pinned alternate-label vector. The orchestrator's suggested alternate label `coauthor-graph-test-alt` violated the version-label grammar and failed the first `sbt check`; `coauthor-graph-test-alt-v1` used instead. `sbt check` passed on the second run (1441 s, slow under memory pressure). | `agent-report-11.md` |
| 05b | storage-engineer | Same label change in two storage test files; review-report-02 finding 2 (RM2 continuation not bound to researcher) | `STATUS: COMPLETE`. Continuation is now `R#<researcherId>|<sk>` and refused for another researcher; the new test failed before the fix. `sbt check` passed (553 s). | `agent-report-12.md` |
| review | code-reviewer | Delta review of 05a and 05b | `APPROVE`, no findings. Oracle re-execution was blocked by the reviewer's shell fence; the reviewer verified the inputs at source level and recommended that the human run the oracle. | `review-report-03.md` |

## Not routed

- review-report-02 finding 1 (IAM handoff wording: runtime `s3vectors:GetVectors`; bulk-load role `s3:ListBucket` belongs on the bucket ARN with an `s3:prefix` condition): carried into the Phase 12 infra-engineer work order; the agent report is a record and is not edited.
- The orchestrator did not run the oracle on the reviewer's behalf (the reviewer's fence denied it); it is offered to the human as an optional manual check.
