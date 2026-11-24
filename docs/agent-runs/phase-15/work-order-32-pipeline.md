# Phase 15 work order 32: deploy-engineer, /run-pipeline p15-10k-03 (prompt-only, archived afterwards)

Archived by the orchestrator on 2026-11-24. The order was sent in the agent prompt only, so the tree held just P (9ab70a8) and the approval record (84bc595) when the run started.
- Run exactly, once, as the whole tool call: `scripts/run-bounded-pipeline.sh --env course --approval-record docs/agent-runs/phase-15/pipeline-approval-p15-10k-03.md --outputs-file reports/deployments/20261124T085001Z-5f3eecf16c44/outputs.json`.
- Preflight: clean tree; HEAD = P plus the approval record only; outputs sha256 7f1a9573… equals the record.
- No changes to EMR capacity, Terraform, scripts or configuration. EMR terminates through the script's normal path.
- Report: stage timeline; EmbedEnqueue duration against 900 s (decision-08); EmbedWork drain; counts (policyExclusions, vectors against 9,250 and 10,000, Neptune nodes and edges); DLQs; alarms; cost against USD 10; the ER preflight v2 line and the memoryPreflight version.
- One attempt. On failure: collect evidence, do not retry, and name the owner.
