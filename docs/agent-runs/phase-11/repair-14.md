# Phase 11 repair 14: test-engineer rerun after the production repairs

## Rerun evidence from the previous step

- `agent-report-12.md` (service-engineer): `STATUS: COMPLETE`.
- EndToEndSuite now follows rag's prompt identifiers.
- The frozen wire fixtures were decoupled from rag version labels; they now use fake-owned labels.
- Two new real-HTTP tests prove a PARTIALLY_SUPPORTED lower-bound claim reaches the client with its `uncertainty` label, both synchronously and asynchronously. Dropping the label in a mutation run fails both tests.
- services 196/196.
- `sbt check`: exit 1, only at adversarialTests Test/compile (EvidenceWorld.scala:50-51).

## Open human decision recorded for the gate (not routed; does not block)

- `GET /v1/explain` carries each claim's status but not its uncertainty label, because core's `query-audit-v2` audit record never stores the label. Options:
  - (a) keep explain as a status-only audit view;
  - (b) `query-audit-v3` through domain → rag → storage → services;
  - (c) a services-only join via the session answer.
- Orchestrator recommendation: (a) for Phase 11. Answer-bearing responses already carry the label.

## Owner and change

test-engineer, fresh context. Write only under `tests/**`.

1. Fix the compile break at `tests/adversarial/.../support/EvidenceWorld.scala:50-51`: a positional `MetricFact` call that is missing the six v2 completeness fields. Check other adversarial suites whose expectations changed by design. For example, an edge-count claim checked against a bundle that holds no endpoint metric record is now PARTIALLY_SUPPORTED. Update an expectation only where the production change was intended, and justify each update.
2. Write bridge, k-core, degree, component and path known-graph suites in the new `tests/spark-adversarial` project (B1, repair-03).
3. Add a cross-module test for F2: ER output with an open candidate link, then storage's name index, then rag's resolver, which must return LowConfidence and not Resolved.
4. Add a cross-module test for F1: an oversize-team MEMBER researcher, from Spark export rows through storage's decoder and MetricsLoader to rag's verifier. The coauthor count must never be VERIFIED. Go through the Spark load-export row format (versioned JSON); do not depend on Spark code from a Scala 3 project.
5. Rerun all 21 categories and report the final exact counts.

Gate: `sbt check` fully green (markTestRun touched), plus an explicit `contractTests/test`.
