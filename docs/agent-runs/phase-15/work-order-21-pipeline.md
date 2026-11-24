# Phase 15 work order 21: deploy-engineer (bounded pipeline run p15-10k-01)

Routed by the orchestrator on 2026-11-23 on the human instruction "run the pipeline" (/run-pipeline). The order was sent in the agent prompt only, so the tree stayed clean for the run.

Preconditions checked by the orchestrator (read-only):
- HEAD 6b77e8d, a child of P 0cf78956af9b5c4ae8c2dde8d344f617de0d9b62 that adds only docs/agent-runs/phase-15/pipeline-approval-p15-10k-01.md; tree clean.
- Deploy 2 (C f8b4c93) SUCCEEDED (agent-report-46); outputs.json committed in 0cf7895, sha256 baec7730…, equal to the approval record.
- Approval record: course, us-east-1, 577638354140, run_id p15-10k-01, expires 2026-11-26T12:00:00Z, cost bound USD 10, pipeline_run_approved true, neptune_load true.

Work order: run only the approved bounded-pipeline script with `--env course --approval-record docs/agent-runs/phase-15/pipeline-approval-p15-10k-01.md --outputs-file reports/deployments/20261124T000249Z-f8b4c9315562/outputs.json`. Make no change to EMR capacity, scaling, Terraform, scripts or configuration. Record the stage durations, the EmbedEnqueue time against 900 s (decision-08), counts, the Neptune load, DLQ, alarms and cost against USD 10. Write the run report under reports/deployments/.

Result: agent-report-47 (FAILED at EntityResolutionStage).
