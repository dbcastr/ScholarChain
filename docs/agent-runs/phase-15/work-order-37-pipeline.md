# Phase 15 work order 37: deploy-engineer, /run-pipeline p15-10k-04 (prompt-only, archived afterwards)

Archived by the orchestrator on 2026-11-24. The order was sent in the agent prompt only, so the tree held only P′ (e254e0b) and the approval record (6d387c0) when the run started.
- Run exactly once, as the whole tool call: `scripts/run-bounded-pipeline.sh --env course --approval-record docs/agent-runs/phase-15/pipeline-approval-p15-10k-04.md --outputs-file reports/deployments/20261124T164452Z-119551530f95/outputs.json`.
- Preflight (orchestrator):
  - clean tree;
  - outputs sha256 9c0e4690…;
  - job jars built at P′ (ScholarChain-Git-Sha e254e0b…, Dirty false);
  - the human verified that the live EmbedEnqueue carries `--max-export-records 1500000`.
- No changes to EMR capacity, Terraform, scripts or configuration. One attempt. On failure: collect evidence, do not retry, and name the owner.
- Report:
  - the stage timeline, including EmbedEnqueue against 900 s, the EmbedWork drain and NeptuneLoad;
  - counts: policyExclusions, vectors against 9,250 and 10,000, Neptune nodes and edges;
  - run IDs;
  - the ER preflight v2 line;
  - Neptune lock, DLQs, alarms, Bedrock usage, and cost against USD 10.
