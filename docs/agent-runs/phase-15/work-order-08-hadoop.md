# Phase 15 work order 08: hadoop-engineer, combine per-iD ORCID files into bounded splits (H-1)

Issued by the orchestrator on 2026-11-22. Decisions: decision-07, decision-08. Evidence: agent-report-17.md and agent-report-18.md, section 2 "hadoop-engineer change H-1" (docs/agent-runs/phase-15/).

## Problem

- The course runs will ingest ORCID as one v3.0 record XML per iD: about 7-18k files for 10K and 25-65k for 50K. They are extracted from the ORCID 2026 Public Data File and laid out as `orcid/snapshot_date=2026-10-22/subset-v2-{10k,50k}/<last3>/<iD>.xml`.
- Today `WholeFileInputFormat` is unsplittable and `NormalizeJob` registers each expanded file with its own `MultipleInputs.addInputPath` (NormalizeJob.scala:153-157). So every file becomes one map task and one job-configuration entry, which is likely past `emr_stage_timeout_minutes` 60 at 50K.

## Goal

ORCID inputs must run in a bounded number of map tasks, with byte-identical normalize output.

## Requirements

1. Add a combining whole-file input format, for example `CombineWholeFileInputFormat extends CombineFileInputFormat[Text, BytesWritable]`.
   - It delivers exactly one record per file, keyed by the file path as today, so `JobWiring.relativeName`, provenance and `OrcidMapper` stay unchanged.
   - The maximum split size is bounded. If the bound needs a configuration value that does not exist in the core configuration contract (modules/core, owner domain-engineer), do not edit modules/core. Use a documented constant, or return `STATUS: BLOCKED-ON domain-engineer` with the exact field specification. Say which you chose and why.
2. Register ORCID inputs per directory or glob, not one path per expanded file.
   - Keep the driver's under-prefix validation and every existing input check.
   - Locked records (`error:error` documents) must still become counted rejects.
3. Leave the other inputs (dblp, OpenAlex, Crossref) unchanged, unless the same per-file registration problem applies to them at these sizes. If it does, report it instead of changing it.
4. Tests in modules/hadoop/src/test/**:
   - N synthetic per-iD files give at most ceil(totalBytes / maxSplit) splits, and normalize output identical to the `WholeFileInputFormat` path;
   - error documents are still counted;
   - relative names and provenance are unchanged.
5. Also check that one uncompressed dblp subset XML of 70-250 MB splits across several mappers with `DblpRecordInputFormat`. State the evidence: a test, or a code reference.
6. Partition advice for experiment B (the 50K burst run): recommend `hadoop.partitions.*` values. Today's are 4/2/4/2/4. Do not edit infra/config; infra-engineer owns it.

## Gate

- `sbt check` passes from the repository root, with its exact output in your report.
- Other agents (storage-engineer, entity-resolution-engineer, rag-engineer) are editing their own modules at the same time. If the check fails only on files outside modules/hadoop, wait a few minutes and rerun it. Report the exact output either way, and do not touch their files.
- No commits.

End with the common report contract (docs/agents.md section 10).
