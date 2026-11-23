# Phase 15 work order 10: entity-resolution-engineer, ER at the 10K and 50K scale and without OpenCitations

Issued by the orchestrator on 2026-11-22. Decisions: decision-07, decision-08 (OpenCitations dropped from ingestion). Evidence: agent-report-18.md, sections 1 and 3 (docs/agent-runs/phase-15/).

## Context

- ER runs as a single JVM on the EMR primary node (stage record `jvm`), with no candidate bound in the configuration and no Bedrock calls (`--adjudicator none`).
- Estimated mentions (UNVERIFIED): about 110-150k (10K) and 550-750k (50K).
- Estimated candidate pairs from blocks of at most 50 by surname and first initial: 0.3-2M (10K) and 1.5-10M (50K).
- OpenCitations will not be ingested (`hadoop.inputs.opencitations: []`). The citation features `citation.linked` and `citation.neighbourJaccard` (MatchPolicy.scala:317-318, 335) are then omitted, not defaulted (Features.scala:144-149).

## Questions and work

1. **Memory and time.**
   - Measure, or bound with evidence, ER memory and run time at both scales: a synthetic scale test in modules/entity-resolution/src/test/** with realistic name distributions, or a code argument.
   - Give the heap needed and the process limits the stage has today. If a bound is needed (candidates per block, total candidates, or streaming), implement it as a deterministic, versioned, counted control that never silently drops matches. Over-merging and splitting rules stay intact.
   - A new configuration value goes through domain-engineer: return BLOCKED-ON with the exact field specification. Do not edit modules/core.
2. **Assignments.** Confirm whether the assignments output (MatchDecision) is one row per resolved mention, and give its expected row counts.
3. **Policy validity without citations.** Does er-policy-v2 stay valid when the citation features are absent? Use the gold-set evaluation harness if the gold set allows it. Report precision, recall, F1 and the unresolved rate with and without citation features. If the thresholds need a change, propose it as a new policy version, with evidence. Do not change thresholds silently.
4. **Monitoring.** Name the blocking counters the 10K run should be read for before the 50K run is attempted.

## Gate

- Feature tests for any behaviour change. `sbt check` passes from the repository root, with its exact output in your report.
- Other agents are editing modules/hadoop, modules/storage and modules/rag at the same time. If the check fails only on files outside modules/entity-resolution, wait a few minutes and rerun it. Report the exact output and do not touch their files.
- No infra/config edits, no commits.

End with the common report contract (docs/agents.md section 10).
