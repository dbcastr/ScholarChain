# Phase 15 work order 34: storage-engineer, rerun safety of the loaders after p15-10k-03 (read-only analysis)

Issued by the orchestrator on 2026-11-24. Human decision: "fix it and rerun".

## Context
p15-10k-03 failed at EmbedEnqueue after these loaders succeeded (agent-report-65):
- RecordRunManifest;
- MetricsLoad, which created 58,077 metric items and 2,400 ranking items for graph run run-e59f99ab…;
- NameIndexLoad, which created 40,672 candidates and 1,961 policy exclusions for ER run run-31771c68….

Planned next attempt: p15-10k-04, at a new commit that changes only one Terraform value (the embed-enqueue `--max-export-records`). That means:
- a new services image tag;
- jars rebuilt by `sbt clean packageJobs` from unchanged Scala source;
- the same dataset snapshots (dblp 2026-10-03, orcid 2026-10-22, crossref 2026-11-23, openalex 2026-11-23).

Agent-report 59 and 60 warned: "Do not rerun NameIndexLoad alone against ER run run-83b49299… (put-if-absent conflict)".

## Questions (answer from the code, with file:line references)
1. **Run IDs.** How are the hadoop, ER and spark run IDs derived? Which inputs feed them: input content hashes, code or jar version, git SHA, image tag, attempt or execution name? Will p15-10k-04 reproduce run-31771c68… and run-e59f99ab…, or get new IDs?
   - Read modules/hadoop, modules/entity-resolution, modules/spark and modules/core read-only, plus infra/terraform/workflow.tf and scripts read-only.
   - Note that the jars embed provenance hashes (hadoop 7307f529…, ER 549b7b4a…, spark 6f9eeb02… at P 9ab70a8). State whether `sbt clean packageJobs` at a new commit with unchanged source yields byte-identical jars, and whether that matters to the run IDs.
2. **Loader behaviour when the IDs repeat.** For RecordRunManifest, MetricsLoad and NameIndexLoad, state what happens when the run ID's items already exist with identical content:
   - Is the existing content skipped as already loaded (idempotent)? Or does it count as a conflict, a reject, or a failure?
   - Is it counted against `--max-rejects`?
   - Does a manifest or registry record (for example "run already recorded") refuse the run?
3. **Loader behaviour when the IDs are new.** Confirm the loads write fresh items without touching the p15-10k-03 items. Then estimate the extra DynamoDB items and cost.
4. **Downstream.** Does anything later in the pipeline require the loaders to have created items in this execution? Consider EmbedEnqueue, EmbedWork and the Neptune load, which read the graph run and the registry.
5. **Verdict.** One of:
   - SAFE TO RERUN AS IS;
   - SAFE WITH CONDITION (name the condition);
   - UNSAFE (name the owner and the minimal fix).

## Limits
- This is a read-only analysis. Do not edit code. If a fix is needed, describe it and return BLOCKED-ON with the owner.
- No AWS calls. The tables are KMS-encrypted for agents.
- Return the common report contract. `sbt check` is not required, since no source changes.
