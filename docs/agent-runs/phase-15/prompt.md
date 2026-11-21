# Phase 15 work order

Human instruction to the orchestrator (2026-11-19), verbatim: `Start phase 15`

Owning agent: `experiment-engineer` (writes `experiments/**` and `load-tests/**`; executes only `scripts/run-experiment.sh` with a committed, human-approved manifest). Pipeline runs that experiments A-C measure: `deploy-engineer` through `scripts/run-bounded-pipeline.sh` (`/run-pipeline`). Gate: the human architect. Source: the course specification, "Phase 15: run the data pipeline and elasticity experiments", and `.claude/commands/experiment.md`.

## Work order (verbatim from the specification)

```text
Use the experiment-engineer agent to execute approved ScholarChain data and elasticity experiments without modifying production algorithms.

Experiment A: Hadoop and Spark baseline
- Run the bounded corpus at minimum EMR capacity.
- Record input records, output records, task counts, duration, shuffle, failures, and estimated cost.

Experiment B: Hadoop and Spark burst
- Run a larger manifest or higher partition count.
- Observe EMR managed scaling or the approved instance-fleet response.
- Record requested, provisioned, and released capacity over time.

Experiment C: embedding backlog
- Enqueue a controlled number of text chunks.
- Observe SQS queue depth, embedding-worker task count, throughput, retry count, and drain time.

Experiment D: query load
- Run at least four concurrency levels such as 1, 10, 50, and 100 concurrent clients, adjusted for budget.
- Measure p50, p95, p99 latency, throughput, error rate, ECS task count, CPU, memory, Neptune latency, DynamoDB throttles, vector-query latency, and LLM latency.

Experiment E: retrieval modes
- Compare graph-only, S3-Vectors-only, and fused retrieval.
- If OpenSearch is implemented, compare the hot or hybrid tier as a fourth mode.

Experiment F: failure and recovery
- Trigger one safe failure such as a worker termination, transient downstream failure, or poison message.
- Show retry, dead-letter, idempotency, and recovery behavior.

Rules:
- Every experiment has a committed YAML or JSON manifest.
- Raw metrics are immutable after collection.
- Derived plots and tables are reproducible from scripts.
- Record commit SHA, dataset snapshot, configuration, resource limits, start and end time, Region, and run IDs.
- Never silently discard failed runs.
- Do not tune the implementation during a run and report the result as one experiment.

Produce raw data, plots, a results summary, and a limitations section.
```

## Gate (verbatim from the specification)

- At least one scale-out and one scale-in event are shown.
- Metrics use synchronized timestamps.
- Raw experiment data is preserved.
- Costs and limits are stated.
- Failures are reported, not edited out of existence.

## Orchestrator staging

Step 1 (no cloud traffic): experiment-engineer drafts the manifests, the derivation scripts, and a feasibility and gap report against the deployed state (deploy 14, eff5f23, Neptune off, graph-api and query-worker at 0). The human then reviews and commits the manifests and approves each run separately (`experiment-approval-<run_id>.md`), as `scripts/run-experiment.sh` requires.
