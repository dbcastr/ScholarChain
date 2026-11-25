# Phase 15 work order 52: deploy-engineer, /run-pipeline p15-10k-05 (prompt-only, archived afterwards)

Archived by the orchestrator on 2026-11-25 under decision-14. The order was sent in the agent prompt only, so the tree held only P (1948e70) and the approval record (a9f2eaf) when the run started.
- Run exactly once, as the whole tool call: `scripts/run-bounded-pipeline.sh --env course --approval-record docs/agent-runs/phase-15/pipeline-approval-p15-10k-05.md --outputs-file reports/deployments/20261125T042437Z-7042af6c08c7/outputs.json`.
- Preflight (orchestrator):
  - clean tree;
  - outputs sha256 1f106c8d…;
  - job jars built at P;
  - embedding queue and DLQ purged by the human (0/0).
- First run on Voyage voyage-4-lite (-v2 indexes). Target 10,250 vectors (at least 10,000), bound 10,500; Neptune load included.
- No changes to EMR capacity, Terraform, scripts or configuration. One attempt. On failure: collect evidence, do not retry, and name the owner.
- Report:
  - the stage timeline, including EmbedEnqueue against 1,200 s, the EmbedWork sessions and NeptuneLoad;
  - counts: vectors against 10,000 / 10,250 / 10,500, Voyage requests, 429s, dead letters, Neptune nodes and edges;
  - run IDs and the ER preflight line;
  - Neptune lock, DLQs, alarms, and cost against USD 10.
