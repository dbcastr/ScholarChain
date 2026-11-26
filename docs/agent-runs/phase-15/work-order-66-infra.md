# Phase 15 work order 66: infra-engineer, a gated Neptune diagnostics run and a human-run graph-reset mechanism

Issued by the orchestrator on 2026-11-25. The human agreed ("I agree. Lets do it.") after these facts:
- the cluster is private;
- there is no bastion and no VPN, and ECS Exec is off (compute.tf:333, :389);
- the console cannot query Neptune, and creating resources by clicking is forbidden.

HEAD dfeca3d, tree clean. **Only one agent runs at a time.**

## Background
- **p15-10k-06** (agent-report-92): the vertex bulk load cb882447-f76b-47da-945f-921d4aebf802 ended LOAD_CANCELLED_DUE_TO_ERRORS, and neptune-load exited 6.
  - The relationship load is 951e7773-dcf9-4644-a390-801885649659.
  - The lock is held by graph run run-cdd1c95b655543b07a423fb6f343f1144019e0a9b67a73a13ce31817b072ff4e (incomplete), and the cluster probably holds partial vertices.
  - Spark run dir: s3://scholarchain-course-graph-577638354140/graph/spark-graph-analytics/run=run-cdd1c95b655543b07a423fb6f343f1144019e0a9b67a73a13ce31817b072ff4e/
- **The storage change committed in dfeca3d** (agent-reports 93-95; review-reports 23 and 24 APPROVE):
  - on a failed load, neptune-load now fetches and logs Neptune's loader errors (codes, file tail, record number, privacy-bounded);
  - **rerunning neptune-load for the same graph run with the same arguments resubmits nothing** (the lock is Unchanged for the same run, and the claims give AlreadySubmitted). It polls the recorded load IDs, logs the errors and exits 6 again.
  - The planner is unchanged, so the plan hash should be identical (48086334…).
- **Policy constraints:**
  - the graph reset is data destruction; the human approves and executes it, and no agent runs it (infra/terraform/README.md:1070-1078);
  - **the guard binds each gated operational script to its operator agent** (docs/agents.md section 7, D4). A new gated script would need a constitutional change by factory-engineer and a session restart. **So prefer extending an existing gated script** (scripts/run-bounded-pipeline.sh, deploy-engineer) over a new script name. If you conclude a new script is unavoidable, stop and return BLOCKED-ON factory-engineer with the reason.

## Task A: diagnostics-only NeptuneLoad run (implement)
- deploy-engineer must be able to run, through an approved script path, **only** the neptune-load step for an **existing** graph run, with the deployed storage-loader image. No EMR, no other stages.
- **Gate it like a pipeline run:**
  - a committed human approval record that names the existing graph run ID (and its spark run dir, or a way to derive it from the committed run manifest of that run), the outputs sha256 and an expiry;
  - a clean tree;
  - the record bound to the deployed commit;
  - **an inverse lock gate:** the lock item must be held by exactly that graph run. Refuse otherwise.
- **Choose and justify the mechanism**, with least privilege and no new broad IAM. For example:
  - (i) a state machine input mode that runs only NeptuneLoad (using the existing state role and task definition; ValidateRunInput checks it);
  - (ii) a direct ECS RunTask of the storage-loader task definition by the operator principal (this needs an IAM change; say exactly which).
- Pass the same neptune-load arguments as the pipeline (graph run ID, graph run dir, --max-rejects, --max-wait-seconds, --poll-interval-seconds), so the plan hash and claims match.
- Record the result like a pipeline run (run manifest or report under reports/deployments/pipeline-runs/ or a sibling directory), including where the neptune-load log stream is. The script's result must not depend on exit 6: a diagnostics run that ends with exit 6 and logged errors is the expected outcome. Say how the script reports it.

## Task B: graph-reset mechanism (implement it default-off, so the next plan has no destructive change)
- Give the human a reviewed, Terraform-based way to get an empty graph store and a free lock. For example, a variable (default the current value) whose change replaces the Neptune cluster and instances, giving a new cluster identifier and so a new lock key, because the lock key is the first DNS label of the endpoint (LoaderCommands.scala NeptuneLoadCommand.clusterKey).
- **Analyse and document:**
  - deletion protection, final snapshot, the parameter group, subnet group and security group reuse;
  - endpoint propagation to the services, the config object and the bulk-load role;
  - downtime and cost;
  - the orphaned old lock item (harmless, or should the human delete it? Give the exact human CLI command, but do not run it);
  - how deploy.sh and plan.sh treat a stateful replacement (does deploy.sh refuse? Should the human run the apply for that one plan?).
- If replacing the cluster is the wrong tool, say why and propose the alternative. **Do not add any repository code that clears Neptune data.**
- Update infra/terraform/README.md (the "Replacing the graph" and "A failed load is not resumable" bullets) with the exact human procedure.

## Validation and limits
- Tests for the new script mode and any Terraform validation, `terraform fmt -check`/`validate`, bash -n, shellcheck, then `scripts/check.sh` once at the end with its exact summary.
- **The next plan must have no stateful or destructive change while Task B's variable stays at its default.** State the expected plan: storage image change, plus whatever Task A adds.
- Write only infra/** and scripts/**. No plan.sh, no apply, no AWS mutations, no commit. Never print credentials.
- Return the common report contract, with the exact human approval-record format for Task A and the human procedure for Task B.
