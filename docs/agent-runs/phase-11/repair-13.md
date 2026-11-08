# Phase 11 repair 13: services follow-up to the v2 prompt (service-engineer)

## Rerun evidence from the previous step

- `agent-report-11.md` (spark-engineer, F1 chain step 4): `STATUS: COMPLETE`.
- Spark emits `researcher-metrics-v2`. The metric flags and counts come from the same data as `edge-measure-exclusions`, so the two cannot disagree.
- sparkAnalytics 137/137. Mutation runs: 3 and 6 of 12 tests fail.
- Local bounded runs at limits 100 and 10: storage's strict decoder accepted 80/80 metric rows in each, 0 rejected. In the limit-10 run, every non-empty window contains MEMBER and COMPONENT rows.
- `sbt check`: exit 1, at Test/compile only, in adversarialTests (EvidenceWorld.scala:50-51, test-engineer).
- Results by project when run separately:
  - all green except services 192/194, both failures at EndToEndSuite.scala:194;
  - adversarialTests does not compile.
- **The F1 runtime chain (core → storage → rag → spark) is complete.**
- New observation for the human gate: the guard hook falsely blocks shell heredocs that contain `.key` (as in `work.key`) as secret access. This was seen twice (agent-report-07, agent-report-11). It is constitutional (factory-engineer) and not routed.

## Finding routed

- `modules/services/src/test/scala/scholarchain/services/EndToEndSuite.scala:194` asserts `promptVersions.contains("answer-synthesis-v1")`. rag now sends `answer-synthesis-v2` on purpose (agent-report-10.md), and this causes 2 test failures.

## Owner and change

- service-engineer, fresh context.
  - Reference the rag prompt identifier instead of a literal.
  - Confirm that REST responses carry each claim's PARTIALLY_SUPPORTED status and its `uncertainty` label unchanged, and add an API test showing a lower-bound claim reaches the client with its label.
  - Check that no other services test or fixture pins a v1 rag version that moved to v2.
- Gate: `services/test` green. The full `sbt check` is expected red only at adversarialTests compile (test-engineer, next).
