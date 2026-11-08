# Phase 11 repair 05: test fixtures tied to the old ER policy label (test-engineer)

## Rerun evidence from the previous step

- `agent-report-03.md` (domain-engineer, D3): `STATUS: BLOCKED-ON test-engineer`.
- D3 is fixed: the example names `er-policy-v2`. Explicit `contractTests/test` gives "Passed: Total 5, Failed 0, Errors 0, Passed 5".
- domain-engineer also aligned the example's Spark bridge and community parameter keys and `servicesRuntime.binding.metricVersion` (now `graph-metrics-v1`), and added a core pinning test (core 364/364).
- `sbt check`: exit 1. adversarialTests "Failed: Total 274, Failed 9, Errors 0, Passed 265". That is D1 ×2 and D2 ×1, plus 6 MetadataIdentityAdversarialSuite tests (:309, :326, :333, :343, :354, :366) whose fixtures hardcode `"er-v1"` while reading the corrected example.

## Owner and change

- test-engineer, fresh context. Align the MetadataIdentityAdversarialSuite candidate, provenance and marker fixtures (:214, :233, :245) with the configured ER policy. Read it from the config, not as a new hardcoded literal. Keep the "er-v9" negative case.
- Expected result afterwards: adversarialTests "Total 274, Failed 3", exactly D1 ×2 and D2 ×1.
- Scope is fixture alignment only. The bridge and k-core suites in `tests/spark-adversarial` come in the test-engineer rerun step, after the production repairs.

## Items carried forward, not routed in this step

- `modules/storage/src/test/resources/scholarchain/storage/storage-config-v1.yaml:89` (storage-engineer) and `modules/rag/src/test/resources/scholarchain/rag/rag-config-v1.yaml:95` (rag-engineer) still say `policyVersion: "er-v1"`. Nothing fails today.
  - Storage's fixture is added to the storage-engineer D1 work order.
  - Rag's fixture gets a short rag-engineer step later in the queue.
- Whether `graph-metrics-v1` is the intended deployment metric label: spark-engineer confirms it in its F1 work order.
