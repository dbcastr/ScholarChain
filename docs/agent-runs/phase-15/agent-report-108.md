# Phase 15 agent report 108: infra-engineer, graph-reset plan B (prompt-only work order 83), and the human apply (deploy 12)

Archived by the orchestrator on 2026-11-26.

## Plan B (infra-engineer, condensed)
- **Orchestrator verification:**
  - `sha256sum plan.tfplan` = 118bb675e1ebd87cddea403ac36979332003e3e8733cfb4d6ef52aa2e6061781;
  - summary.json: add 0, change 17, destroy 0, replace 13;
  - stateful_deletions_or_replacements = audit and slowquery log groups, aws_neptune_cluster.graph[0], aws_neptune_cluster_instance.graph[0];
  - high_cost_creations = the instance; instance_class_changes 0.
- **Prechecks** (orchestrator, read-only aws-mcp, just before approval): 0 RUNNING executions on scholarchain-course-pipeline and -service-rollback; `scholarchain-course-graph-final` absent.
- **Directory:** infra/terraform/.terraform/plans/course/20261126T035200Z-defaults. Commit 7a29e243067c3bcaf2b01af8a97f14fd0f2e3464 (course.tfvars: generation 2, db.r8g.large, protection true).
- **Replace (13, destroy before create):**
  - the cluster (scholarchain-course-graph → -g2; new cluster protected; the old cluster's delete takes final snapshot scholarchain-course-graph-final);
  - the instance (-graph-0 t4g.medium → -g2-0 db.r8g.large);
  - the audit and slowquery log groups;
  - 9 task definitions.
- **Update in place (17):**
  - the 6 services and the pipeline_env object;
  - 7 IAM policies: lock LeadingKeys → neptune-graph/scholarchain-course-graph-g2; neptune-db ARNs on the new cluster resource ID, known after apply;
  - the state machine, the dashboard and the neptune-cpu alarm.
- **Reused:** the subnet group, both parameter groups, the security group, the bulk-load role and the KMS key. No other deletion. No CIDR printed.

## Apply (human, own terminal; deploy 12)
- **Approval:** docs/agent-runs/phase-15/plan-approval-12.md, committed alone in ea93698 (`stateful_deletions_approved: 4`, cost bound USD 20).
- **Command:** `SC_TF_TIMEOUT=7200 scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261126T035200Z-defaults --approval-record docs/agent-runs/phase-15/plan-approval-12.md`
- **Result** (pasted by the human): `==> [smoke-test] RESULT PASS deployed revision 7a29e243067c3bcaf2b01af8a97f14fd0f2e3464 verified in course` and `==> [deploy] RESULT PASS deployed 7a29e243067c3bcaf2b01af8a97f14fd0f2e3464 (HEAD ea9369860123b81df12fa6336aaef216a6d45615) to course (577638354140/us-east-1); evidence reports/deployments/20261126T035850Z-7a29e243067c`
- **Orchestrator verification of the evidence:**
  - outputs.json sha256 1a5c22d173bc2832434eef3f0b578a1b907887e48aca93c07e2cbaab107feca1;
  - deployment.json SUCCEEDED; smoke-test.json failures 0;
  - apply.log "Apply complete! Resources: 13 added, 16 changed, 13 destroyed." (one planned policy re-read was a no-op);
  - outputs neptune_load_only: cluster_key scholarchain-course-graph-g2, lock_artifact neptune-graph/scholarchain-course-graph-g2, cluster_generation 2.
- **Orchestrator read-only verification** (aws-mcp, after the apply):
  - the only Neptune cluster is scholarchain-course-graph-g2: available, DeletionProtection true, member scholarchain-course-graph-g2-0;
  - instance scholarchain-course-graph-g2-0: db.r8g.large, available;
  - manual snapshot scholarchain-course-graph-final: available.
- **Lock:** the new lock key neptune-graph/scholarchain-course-graph-g2 has never been written, so it is free. Not read directly (the read-only principal lacks KMS on the table); the pipeline script's lock gate checks it at run time.
- deploy.sh wrote no deployment-report.md or release record; the human ran it. Those can be added by deploy-engineer later.
- The old lock items (neptune-graph/scholarchain-course-graph, CURRENT and run-cdd1c95b…) remain as the generation-1 record, per agent-report-96.
