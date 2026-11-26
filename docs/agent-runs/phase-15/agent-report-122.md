# Phase 15 agent report 122: experiment-engineer, experiment C run c-p15-10k-05-r2 (work order 105, prompt-only; SUCCEEDED)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

## Orchestrator verification
- **Before the run:**
  - the tree was clean at HEAD 5a64256, which holds only experiment-approval-c-p15-10k-05-r2.md;
  - its parent is git_sha 558745d;
  - the manifest (82fc90b3…), outputs.json (1f106c8d…) and pipeline run-manifest (0886a49c…) hashes match the record.
- **After the run:**
  - raw/c-p15-10k-05-r2/run-record.json sha256 0049bd2034acc7935459eccd6f1319ed2c9bd0da278b227cff30a2a791f25337, status SUCCEEDED;
  - derived/c-p15-10k-05-r2/summary.md sha256 4009a5bf164b67d78d997ed33eb3c780c6a2fbeb3c9853708130b0368aa76adc;
  - git status shows only the two new untracked r2 directories. r1 is untouched.

STATUS: COMPLETE
OWNER: experiment-engineer

## Run
- **Command:** a single tool call, `scripts/run-experiment.sh --manifest experiments/c-embedding-backlog/manifest.json --approval-record docs/agent-runs/phase-15/experiment-approval-c-p15-10k-05-r2.md --outputs-file reports/deployments/20261125T042437Z-7042af6c08c7/outputs.json --pipeline-run-manifest reports/deployments/pipeline-runs/20261125T064433Z-1948e70bdbdb-p15-10k-05/run-manifest.json`. The run id comes from the approval record.
- **Result:** every gate passed and the raw-result secret scan passed. `RESULT PASS`, collectionErrors 0, exit 0. Collection ran 2026-11-26T16:04:43Z to 16:04:49Z.
- **Derive:** derive.py v11 produced DERIVED. A re-derive into the scratchpad was byte-identical (`diff -r`).
- **Principal (decision-17):** the IAM user `ScholarChain`, not the experiment-operator role, so this is the **decision-17 fallback**. The name comes from `sts get-caller-identity` in the same session right after the run; run-record.json has no principal field.
- **Cost:** not measured. The estimate is about USD 0.0003 (one GetMetricData export of 21 series), against the 0.1 bound.

## Measured results (source execution p15-10k-05, embedding stages)
- **The source execution ended FAILED** at NeptuneLoad (LoadStageFailed, record-run-manifest exit 4), after the embedding stages. It ran 04:41:26Z-06:44:17Z on 2026-11-25. summary.md flags this in its first line.
- **Messages:** 10,250 sent, received and deleted; 0 redeliveries; DLQ maximum 0.
- **Backlog:** enqueue peaked at 10,250 at 05:49Z, then drained roughly linearly at about 280-350 messages per minute and reached 0 at 06:22Z. In-flight never exceeded 10.
- **Drain time:**
  - CloudWatch, first send to empty: 2,100 s;
  - execution history, EmbedEnqueue exit to the last session exit: 3,236.9 s, including the 1,200.1 s EmbedWorkWait.
- **Stages:** EmbedEnqueue 719.7 s. Embed-work ran 2 sequential sessions (1,975.8 s and 61.0 s), one task each. No scaling policy is deployed.
- **Throughput:** 5.03 messages per active embed-work second.
- **Embedding-model metrics:** Voyage provider, so invocations and throttles are null (not measured).

## Interpretation (agent, labelled)
- The queue was empty about 26 s before session 1 exited.
- The 1,200 s wait and session 2 ran against an empty queue, so about 37% of the history-based drain time is the fixed wait.

## Limitations
1. Step Functions durations include ECS provisioning.
2. The Container Insights TaskCount series for the embed and loader families are empty (3 of 21).
3. Voyage request and token counts are only in the pipeline-run evidence.
4. CloudWatch values are 60 s aggregates of SQS approximate counts.
5. The source run is not a successful end-to-end pipeline.
6. failures.csv holds truncated causes with internal VPC addresses.

## Notes
- guard-dangerous refused a read-only `awk '{print $2}'`, treating `$2` as a dynamic command word. The agent did not retry it. This over-block is not in the documented list; it is for factory-engineer or the human, and not blocking.
- archive-evidence.sh was not run (not approved in this work order).
