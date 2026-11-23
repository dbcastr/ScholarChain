# Phase 15 work order 09: storage-engineer, loaders at the 10K and 50K scale

Issued by the orchestrator on 2026-11-22. Decisions: decision-07, decision-08. Evidence: agent-report-18.md, sections 1 and 4 (docs/agent-runs/phase-15/).

## Context

The course runs move from the 256 KiB sample to about 10,000 works (10K run, with the Neptune load) and about 50,000 works (50K run, `neptune_load: false`). Estimated rows (UNVERIFIED):
- MetricsLoad: 30-64k (10K), 110-230k (50K).
- NameIndexLoad: researchers 15-28k / 55-100k; assignments 100-150k / 500-750k.
- Neptune planner, counted together (NeptuneLoadPlanner.scala:359-363): 250-800k (10K only).

`storageRuntime.load.maxRecords` is 100,000 today. The planned value is about 1,000,000.

## Questions and work

1. **Memory.** Can the loaders and the Neptune load planner handle these row counts within the current 4 GB task (task memory comes from Terraform)? Give evidence: a bounded scale test with synthetic rows, a measurement, or a code argument about streaming versus holding rows. If a task needs more memory, say how much. That would be a scale change for infra-engineer and the human, not your edit.
2. **Write time.** MetricsLoad and NameIndexLoad write sequentially with conditional puts (MetricsLoader.scala:405-433). At 50K that is estimated at 20-50 minutes against `loader_task_timeout_seconds` 1800, and the 720-minute pipeline cap leaves no room to raise loader timeouts.
   - Implement bounded write concurrency, or batching where conditional semantics allow, keeping idempotency, conditional-write audit semantics and provenance.
   - The concurrency bound must be explicit. If it needs a configuration value that does not exist in the core configuration contract, do not edit modules/core. Return `BLOCKED-ON domain-engineer` with the exact field specification, or use a documented constant and say why.
   - Respect DynamoDB on-demand throttling: retries with backoff, counted.
3. **maxRecords.** Confirm a value that covers the 10K Neptune planner and the 50K MetricsLoad and assignments, about 1,000,000. Name every loader that reads it. infra-engineer sets it in infra/config.
4. **Assignments.** Confirm from the code whether NameIndexLoad's assignments input is one row per resolved mention.

## Tests and gate

- Feature tests in modules/storage/src/test/** that would fail if the behaviour broke:
  - concurrency bounded;
  - idempotent replay;
  - conditional-write conflicts still detected;
  - throttling retries counted;
  - the result identical to sequential writes.
- `sbt check` passes from the repository root, with its exact output in your report. Other agents are editing modules/hadoop, modules/entity-resolution and modules/rag at the same time. If the check fails only on files outside modules/storage, wait a few minutes and rerun it. Report the exact output and do not touch their files.
- No Terraform, no infra/config edits, no commits.

End with the common report contract (docs/agents.md section 10).
