---
description: Run a bounded ScholarChain data pipeline (Hadoop then Spark, then loads) in an approved environment through approved scripts via deploy-engineer
argument-hint: <environment> <dataset-snapshot> <bounded-manifest-or-subset> <approval-record-path>
---

# /run-pipeline

**Responsible agent:** `deploy-engineer` (operational cloud runs). Local bounded runs during implementation are done by the owning module agent with `scripts/run-bounded-pipeline.sh --local` or sbt. Pipeline runs that are part of an experiment go through `/experiment`. You are the orchestrator: do not run the pipeline yourself.

Arguments: `$ARGUMENTS`

## Gates the orchestrator must confirm before delegating

1. The human approved the environment, dataset snapshot, bounded subset, EMR capacity bounds, and cost estimate (approval record path in the arguments).
2. The infrastructure for the environment is deployed from an approved plan (release record exists).
3. The dataset snapshot is listed in `datasets/dataset-manifest.yaml`.
4. The commit is clean and `sbt check` passed for it.

## Work order to send

```text
Use the deploy-engineer agent to run the approved bounded ScholarChain pipeline.
Environment, snapshot, subset, approval: $ARGUMENTS
Execute only scripts/run-bounded-pipeline.sh with the approved parameters. Do not change EMR capacity,
scaling policies, Terraform, scripts, or configuration. Ephemeral EMR clusters must terminate through the
script's normal completion path, not through manual termination.
Record the dataset snapshot, run IDs, configuration, output locations, counters, and duration.
Archive evidence with scripts/archive-evidence.sh if approved.
Write the run report under reports/deployments/ and return the deploy-engineer report contract.
```

## After the agent returns

Present results to the human; route failures to the owning module agent (hadoop, entity-resolution, spark, storage) or to infra-engineer for script defects.
