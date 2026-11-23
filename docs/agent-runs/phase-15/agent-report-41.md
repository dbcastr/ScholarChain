# Phase 15 agent report 41: infra-engineer, work order 18 (S3-backend plan, first run; dirty tree, not deployable)

Archived by the orchestrator on 2026-11-23, condensed from the agent's final report. The full attribution is kept because the rerun (agent-report-42) did not repeat it.

STATUS: COMPLETE (review only: tree_dirty true, because work-order-18-plan.md was untracked)
OWNER: infra-engineer
WORK ORDER: docs/agent-runs/phase-15/work-order-18-plan.md

## Plan run
- `scripts/plan.sh --env course` ran once, exit 0: `RESULT PASS variant=defaults backend=s3 (plan only; nothing was applied)`. Every step passed.
- tree_dirty true. The only dirty path was the untracked work-order file.
- Target account 577638354140, Region us-east-1, git_sha and image_tag 04277ae61b167872868b4d96254fa9e51b51b0d6, terraform 1.17.1, aws provider 6.72.0. No placeholders.
- Checksum sha256:60eb5ac13ba5ce5c10ad1c8ba8df5933ad7a24cc563ae3d44dd383df2a487b42 (do not use). Directory infra/terraform/.terraform/plans/course/20261123T222943Z-defaults.

## Summary
- add=21, change=18, destroy=0, replace=10. Terraform prints "31 to add, 18 to change, 10 to destroy" because each replacement counts twice.
- Stateful: 4 creates and 0 deletions or replacements:
  - Neptune cluster: deletion protection on, encrypted with the data CMK, IAM DB auth, 7-day backups, final snapshot required, engine 1.4.8.1;
  - db.t4g.medium instance, not public;
  - Neptune audit and slowquery log groups: 365 days, KMS.
- Replacements not counted as stateful:
  - pipeline_config: content-addressed key bf5e14fa… -> d6b42464…; the versioned bucket keeps the old version;
  - 9 ECS task definitions: skip_destroy keeps revision 13.
- IAM, create 2 and update 7:
  - create the experiment_operator role and policy (read-only; MFA-gated trust; 7200 s sessions; GetServiceQuota on bedrock/L-CCA5DF70);
  - loader +NeptuneBulkLoad;
  - pipeline_operator +ReadNeptuneGraphLock and +DecryptGraphLockReadThroughDynamoDB;
  - graph-api, query-api and query-worker task roles +ReadGraph;
  - pipeline_states and service_rollback_states: same statement IDs, only the task-definition ARNs become unknown.
- High-cost: the Neptune db.t4g.medium instance.
- Capacity: query-api autoscaling max 2 (min 1); query-worker 0 -> 1; storage-loader and embed-enqueue 4096 -> 8192 MiB.
- alb_https: no change. Leak scan: pass.

## Attribution
The S3 state was still the Phase 14 deployment (image eff5f23a, Neptune off). C1' had never been applied.
- **C1':**
  - Neptune (5 resources plus 2 log groups);
  - the neptune_cpu alarm and 5 api_latency_p95 alarms;
  - autoscaling targets and policies for query-api (1/2, request target 4, CPU 60) and graph-api (0/0); the service resources moved to `scaled[...]`;
  - query-worker desired 1;
  - experiment_operator;
  - the Neptune IAM statements;
  - dashboard widgets;
  - the Neptune endpoints in pipeline_env;
  - new outputs.
- **C2:**
  - 8192 MiB tasks;
  - in the state machine: embedding timeouts (embed-work 900 -> 3600 s, enqueue 3600 -> 900 s, pipeline 640 -> 720 min), embedding-selection-v1 flags (target 9250, cap 400000), `--split-max-bytes 33554432`, `--jvm-max-heap 10g`;
  - the emr_stage script hash;
  - the config_dates and config_input_binding guards;
  - config content: maxRecords 1,000,000, opencitations removed, partitions 6/3/6/6/6.
- **C3:** the 10K config (sha256 d6b42464…); the subset-v2-10k globs; dates crossref and openalex 2026-11-23, orcid 2026-10-22; `pipeline_input = "10k"`.
- **Every commit:** the image tag changes, so every task definition and service is replaced or updated.
- Unattributed: none. Limit: the container and state-machine definitions are known only after apply, so their values were checked against the committed HCL.

## ECR
- No image tagged 04277ae. The newest is eff5f23a…, pushed 2026-11-19T06:25Z.
- eff5f23a is not an ancestor of HEAD (provenance note).
- The guard refused a grep of scripts/deploy.sh and a git show loop that named run-bounded-pipeline.sh. Neither was retried.

## Risks
Replacing pipeline_config deletes the old key, so apply with no pipeline execution running.

NEXT GATE: clean-tree rerun.
