# Phase 15 work order 60: deploy-engineer, /run-pipeline p15-10k-06 (prompt-only, archived afterwards)

Issued by the orchestrator on 2026-11-25 after the human said "run the pipeline". The order was sent in the agent prompt only, so the tree held only P (a25f84b) and the approval record (7301ccf) when the run started.
- Run exactly once, as the whole tool call: `scripts/run-bounded-pipeline.sh --env course --approval-record docs/agent-runs/phase-15/pipeline-approval-p15-10k-06.md --outputs-file reports/deployments/20261125T173200Z-f94571963fbe/outputs.json`.
- **Preflight (orchestrator):**
  - clean tree;
  - outputs sha256 0e3df394…;
  - jars rebuilt at P by the human;
  - deploy 9 live (agent-report-91);
  - the human confirmed the live state machine: 45000 / 4800 / bound 4500 / max wait 3600;
  - all queues 0/0/0 at deploy.
- The record has two stray trailing lines (git add, git commit). sc_record_field (scripts/lib/common.sh:122-127) reads only `key: value` lines, so they are ignored. The record was not edited.
- This was the rerun after p15-10k-05 (LOAD_EXPORT_OVER_LIMIT): a completely new execution, expected to reuse the 10,250 -v2 vectors (agent-report-88).
- One attempt. No changes to capacity, Terraform, scripts or configuration. No purge, deletion or reset. No credentials printed. No KMS workaround.
- **Report:**
  - the stage timeline;
  - the embed-enqueue summary (any `enqueued > 0` reported as possible nondeterminism);
  - vector evidence;
  - NeptuneLoad (export count against 1,500,000, status, duration, exit code, lock state);
  - run IDs and the ER preflight line;
  - DLQs, alarms, EMR, cost;
  - the RESULT line and evidence sha256 values.
