# Phase 15 work order 01: infra-engineer, enable Neptune (cycle 1)

Use the infra-engineer agent to prepare the Phase 15 Neptune enablement (cycle 1 of 2) for the course environment. Human decision: docs/agent-runs/phase-15/decision-neptune-on.md.

Change:
- `infra/terraform/environments/course.tfvars`: `enable_neptune = true`. Keep the default db.t4g.medium writer (`neptune_serverless` false, `neptune_reader_count` 0) unless you find a documented reason not to.
- Keep `service_desired_counts` unchanged (graph-api 0, query-worker 0) and keep `services_graph_run_id` and `services_er_run_id` unchanged. Cycle 2 (graph-api to 1, the new graph run) is a later order after a pipeline run with `neptune_load: true`.
- Update the comments in course.tfvars that say Neptune stays off. Update `infra/terraform/README.md` where it describes the course deploy state, if needed.

Verify and report:
- What the toggle creates: the cluster, instance, subnet and parameter groups, security groups, IAM changes (runtime `neptune-db:ReadDataViaQuery`, loader, bulk-load role, pipeline graph-lock read), log groups, alarms and dashboard widgets, and the state machine's NeptuneLoad path.
- Whether any running service changes (task definition env such as the Neptune endpoints, so a services rollout) and whether deploy.sh stabilization or smoke-test.sh could be affected with graph-api at 0.
- Whether graph-api's readiness passes against an EMPTY Neptune cluster, from the services source (`modules/services/**`, read-only). Cycle 2 depends on the answer.
- That the pipeline with `neptune_load: true` works with this change: the approval-record key, the graph-lock item, the NeptuneLoad stage, and run-bounded-pipeline.sh. Name anything missing and its owner as BLOCKED-ON.
- The cost: hourly and daily, with sources. Snapshots, deletion protection, and what disabling later implies.
- Run `terraform fmt -check` and `validate`, the local-backend review plans (defaults, and the course variant if your tooling has one): counts, no stateful deletion or replacement, IAM delta, and high-cost creations. Also run `./scripts/check.sh` with exact output.

Do not run `scripts/plan.sh` against the S3 backend: it needs a clean tree, and the human commits this change first. Do not apply or deploy. End with the common report contract.
