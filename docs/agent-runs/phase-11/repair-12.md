# Phase 11 repair 12: F1 chain step 4, Spark emits `researcher-metrics-v2` (spark-engineer)

## Rerun evidence from the previous step

- `agent-report-10.md` (rag-engineer): `STATUS: COMPLETE` for rag.
- Incomplete measures are never VERIFIED. They are either PARTIALLY_SUPPORTED with a lower-bound, upper-bound or not-exact label citing the left-out works, or CONFLICTING/UNSUPPORTED for isolation claims the omission disproves.
- Versions moved to v2: glossary, answer-synthesis prompt, graph-evidence schema and stage versions. The rag test config label is aligned to `er-policy-v2`.
- rag 270/270, 3 ignored (10 new; 7 of them fail with the rules disabled).
- Offline benchmark unchanged: support rate 97.5%, adversarial variants 100% rejected.
- `sbt check`: exit 1, only at sparkAnalytics main compile (WindowAnalytics.scala:865).
- Follow-ups reported:
  - services: EndToEndSuite.scala:194 expects `answer-synthesis-v1` (2 failures). Routed in repair-13.
  - tests/**: EvidenceWorld.scala:50-51 positional `MetricFact` (compile). Routed in the test-engineer rerun.
- Design choices flagged for the code-reviewer and human:
  - SAME_COMPONENT and path existence stay exact. Adding the left-out edges can merge components but never split them.
  - COAUTHOR_EDGE joint counts are PARTIAL unless one endpoint is known to be degree-complete.

## Owner and change

- spark-engineer, fresh context. Covers agent-report-07.md item 4 and the spark section of agent-report-08.md:
  - fill the six fields from the exclusion data already computed in WindowAnalytics;
  - `ResearcherMetricsRow` and its export carry them, labelled `researcher-metrics-v2`;
  - fix the spark test fixtures;
  - add tests that the fields agree with the `edge-measure-exclusions` rows.
- Also requested by spark-engineer itself in agent-report-07: add `oversize-teams` to the pipeline's data-flow comment.
- Gate: `sparkAnalytics/test` green, plus a local bounded run showing v2 rows that storage's strict decoder accepts. The full `sbt check` is expected red only at services EndToEndSuite:194 and adversarialTests compile, both already routed.
