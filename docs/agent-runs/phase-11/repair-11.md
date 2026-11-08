# Phase 11 repair 11: F1 chain step 3, rag never presents incomplete measures as exact (rag-engineer)

## Rerun evidence from the previous step

- `agent-report-09.md` (storage-engineer): `STATUS: COMPLETE`.
- Storage decodes, persists and returns the six completeness fields on every read path.
- Storage refuses each of these:
  - v1 rows and v1 stored items;
  - null, missing or wrongly typed flags;
  - contradicting flags (rejected as CORRUPT).
- `MetricKeys.valueComplete` / `StoredResearcherMetrics.valueComplete` encode the consumer rule. `RankedResearcher` carries `valueComplete` and `rankingIncompleteValues` / `rankingComplete`.
- storage 399/399, 2 ignored (8 new tests). Mutation runs show 4 to 6 of the 8 new tests fail on the old behaviour.
- `sbt check`: exit 1 at compile, only at sparkAnalytics main (WindowAnalytics.scala:865) and rag test (RagFixtures.scala:594, WorkflowWorld.scala:252).
- Added to the CoreJson strictness risk: uPickle reads the string `"true"` as boolean true.

## Owner and change

- rag-engineer, fresh context. Covers agent-report-07.md item 3, the rag part of agent-report-08.md, and storage's notes in agent-report-09.md:
  - fix the test-fixture compile breaks;
  - metric facts carry the completeness flags;
  - claim verification never yields a VERIFIED exact claim from an incomplete degree or structural measure, or from an exact rank in a ranking with incomplete values. Such claims are labelled lower-bound or partial with the left-out work IDs cited, or they are rejected;
  - version the glossary to v2;
  - plus the carried repair-05 item: `modules/rag/src/test/resources/scholarchain/rag/rag-config-v1.yaml:95` still says `policyVersion: "er-v1"`.
- Gate: `rag/test` green. The full `sbt check` is expected to stay red only at sparkAnalytics main, until step 4.
