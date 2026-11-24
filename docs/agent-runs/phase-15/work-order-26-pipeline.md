# Phase 15 work order 26: deploy-engineer (/run-pipeline, p15-10k-02)

Routed by the orchestrator on 2026-11-24 on the human instruction "run the pipeline". It was recorded here after the run: the order was sent in the agent prompt only, so the tree stayed clean for the script's gates.

Preconditions checked by the orchestrator (read-only):
- HEAD b79ca9c = P e1442f07fe8221a403562a0772d532f40be711ed plus docs/agent-runs/phase-15/pipeline-approval-p15-10k-02.md only; tree clean.
- outputs.json (reports/deployments/20261124T054107Z-72cd839d93e6/) sha256 317dcc42…, equal to the record.
- Committed config infra/config/scholarchain-config-course.yaml sha256 a01f5d0f…, equal to the deployed pipeline_config.
- 72cd839..P changes only reports/ and docs/agent-runs/.
- Jar-manifest check: refused by the guard and not retried; the script's own jar-provenance gate was the authority.

Work order:
- Run exactly `scripts/run-bounded-pipeline.sh --env course --approval-record docs/agent-runs/phase-15/pipeline-approval-p15-10k-02.md --outputs-file reports/deployments/20261124T054107Z-72cd839d93e6/outputs.json` once.
- Do not change EMR capacity, scaling, Terraform, scripts or configuration. The cluster terminates through the normal path.
- Report the full stage timeline, EmbedEnqueue duration against 900 s (decision-08), counts, the Neptune load, DLQ, alarms, cost against USD 10, and the ER memory evidence (preflight line, peak RSS, minimum MemAvailable).
- On failure: no rerun, repair or cleanup; collect evidence and report.

Result: agent-report-58 (FAILED at NameIndexLoad).
