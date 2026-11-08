# Phase 11 repair 10: F1 chain step 2, storage support for `researcher-metrics-v2` (storage-engineer)

## Rerun evidence from the previous step

- `agent-report-08.md` (domain-engineer): `STATUS: BLOCKED-ON storage-engineer; rag-engineer; spark-engineer`.
- `ResearcherMetrics` is now `researcher-metrics-v2`. It has six completeness fields and a strict reader that refuses JSON null in number and boolean fields.
- v1 is refused (UNSUPPORTED_SCHEMA_VERSION), as a deliberate cut-over.
- core 380/380 and core2_13 380/380.
- `sbt check`: exit 1 at compile. Failing compiles:
  - sparkAnalytics main (WindowAnalytics.scala:865)
  - storage test (StorageFixtures.scala:198)
  - rag test (RagFixtures.scala:594, WorkflowWorld.scala:252)
- Risk carried to the human gate: other core records still read a JSON null as 0 or false in number and boolean fields. domain-engineer recommends a general CoreJson fix as a separate work order.

## Owner and change

- storage-engineer, fresh context. Make the changes listed in agent-report-08.md under "storage-engineer (modules/storage)":
  - SparkExportRows strict field list;
  - SparkLoadExport schema label;
  - MetricsLoader stores and returns the six fields (`value`, `StoredResearcherMetrics`);
  - fixtures.
- Consumer rule exposed to callers: degree measures are exact only when `degreeMeasuresComplete`; structural measures only when `structuralMeasuresComplete`.
- Gate: `storage/test` green. The full `sbt check` is expected to stay red, at sparkAnalytics main and rag test only, until steps 3 and 4.
