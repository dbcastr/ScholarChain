---
description: Route a controlled ScholarChain experiment or evaluation run to experiment-engineer using an approved, committed manifest
argument-hint: <experiment-manifest-path> <environment> <approval-record-path>
---

# /experiment

**Responsible agent:** `experiment-engineer`. You are the orchestrator: do not run experiments yourself.

Arguments: `$ARGUMENTS`

## Gates the orchestrator must confirm before delegating

1. The experiment manifest is committed under `experiments/` and names the commit SHA, dataset snapshot, configuration, resource limits, concurrency levels, duration, Region, and cost bound.
2. The human approved the manifest and cost bound (approval record path in the arguments).
3. The environment is deployed from an approved release (release record under `reports/releases/`).
4. No production change is pending for the commit under test.

## Work order to send

```text
Use the experiment-engineer agent to execute the approved ScholarChain experiment.
Manifest, environment, approval: $ARGUMENTS
Execute only scripts/run-experiment.sh with this manifest. Do not modify production algorithms,
configuration, infrastructure, or scaling policies. Do not tune during the run.
Raw results are immutable; a re-run gets a new run ID. Keep and report failed runs.
Record commit SHA, dataset snapshot, configuration, resource limits, start and end time, Region, run IDs.
Generate derived tables and plots from raw data with committed scripts; state limitations and cost.
Return the experiment-engineer report contract.
```

## After the agent returns

Present results to the human. Route defects to their owners; route the written evaluation narrative to documentation-engineer after raw outputs are frozen.
