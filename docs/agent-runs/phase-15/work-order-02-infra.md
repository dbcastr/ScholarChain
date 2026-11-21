# Phase 15 work order 02: infra-engineer, close the infrastructure gaps (same change set as WO-01)

Human instruction to the orchestrator (2026-11-19), verbatim: "Actually lets fix all out infra gaps first"

Source of the gaps: docs/agent-runs/phase-15/agent-report-01.md (experiment-engineer, gaps G1-G10), with evidence as file:line. This order covers the gaps that infra-engineer owns. It extends WO-01 (Neptune cycle 1). Both land in ONE change set, one human commit and one plan. That is required by G7: run-bounded-pipeline.sh:93-95 refuses a pipeline run whose commit differs from the deployed commit outside reports/** and docs/agent-runs/**.

Orchestrator defaults (the human interrupted the question that offered them; each is reversible at plan review, and you report each one):
- G1: a Terraform-managed principal, not a manual IAM edit (CLAUDE.md: all AWS infrastructure through Terraform).
- G2: autoscaling on query-api and graph-api.
- Experiment E (G9) and service dependency-latency logging (G10) are NOT in this order. They belong to rag-engineer, service-engineer and domain-engineer and stay out of scope.

## Gaps to close

1. **G1, experiment read principal.** Add a least-privilege, read-only experiment-operator role (or extend an existing operator role, if that is cleaner and still least-privilege). It must allow exactly the reads `scripts/run-experiment.sh` makes for every kind:
   - Step Functions DescribeExecution and GetExecutionHistory, with the kms:Decrypt that the CMK-encrypted state machine requires (workflow.tf:814-816), scoped through kms:ViaService or an encryption-context condition;
   - EMR ListClusters, DescribeCluster, ListSteps, ListInstanceGroups, ListInstances (if G5 needs it) and GetManagedScalingPolicy;
   - CloudWatch GetMetricData;
   - SQS GetQueueAttributes on the stack's queues;
   - ECS DescribeServices, ListTasks and DescribeTasks on the stack's cluster;
   - whatever else the runner calls; check every `call` in scripts/run-experiment.sh and scripts/lib/*.sh.
   No write or data-plane secret reads. Document how the human assumes it (profile name, trust policy) as MANUAL ACTION. Also decide whether `run-experiment.sh:433` should keep failing the run when GetManagedScalingPolicy is denied. A missing grant should still be visible in the run record and never silently dropped.
2. **G2, ECS autoscaling.** Add `aws_appautoscaling_target` and target-tracking policies (CPU or ALBRequestCountPerTarget; justify the choice) for query-api and graph-api:
   - Bounds: minimum 1, maximum 2, within `max_tasks_per_service` (variables.tf:477-485). Express them as variables with validation.
   - Add `lifecycle { ignore_changes = [desired_count] }`, or an equivalent, on scaled services (compute.tf:283-338), and explain how deploy.sh stabilization and rollback still behave.
   - graph-api stays at desired 0 in this cycle, as in WO-01, so its scalable target must not force it to 1 before Neptune holds a graph. Design the switch, for example creating the target only when the service's desired count is above 0, and state how cycle 2 turns it on.
   - Make scale-in observable within an experiment window: say what the cooldowns are.
   - Also assess G3 (embedding workers are sequential Step Functions RunTask sessions, workflow.tf:680-736, so they have no backlog-per-task scaling). Either propose a design that would scale them on SQS backlog, naming any service-engineer or rag-engineer code it needs (do not implement code outside your territory), or write a justification for the current bounded design that the evaluation can cite. Do not implement G3 unless it is purely infrastructure and small.
3. **G4, latency alarms.** Add p95 target-response-time alarms per API target group, at least for query-api and graph-api, with the thresholds as variables. Add them to the dashboard.
4. **G5, Experiment A counters.** The runner must record input and output record counts, MapReduce and Spark task counts, shuffle bytes, and failures for A and B. Read them from sources that already exist (stage reports in S3, step stderr counters, EMR ListInstances or ListSteps, the Hadoop pipeline-report.json), add the matching read grants to G1, and write them as raw files with sha256 in run-record.json.
5. **G5, Neptune metrics.** Add the AWS/Neptune series (for example CPU, Gremlin requests, query latency where published, and buffer cache) to the relevant CloudWatch sets in scripts/lib/metrics.sh when enable_neptune is set.
6. **G5 and G2, scale-in tail.** Add a bounded manifest parameter, owned by the experiment schema in scripts/lib/experiment.sh, so query-load keeps sampling metrics after the last request long enough to capture a target-tracking scale-in. Keep the cost estimate correct.
7. **G8, query-load question.** The fixed question uses 2015-2024, which is not in graph.windows. Use a window that has a stored ranking, consistent with smoke-test.sh. Also consider a bounded, allowlisted second question that reads Neptune (DIRECT_COAUTHORS or SHORTEST_PATH for a researcher in the sample), selected by a manifest enum, never free text, so D measures Neptune latency once cycle 2 binds a Neptune graph. If you add one, say how the researcher is chosen without hardcoding environment values.
8. **G6, Experiment B burst.** Design how B runs a higher partition count, or a larger input, without changing Experiment A's baseline configuration. Ideally a per-run selector in the pipeline approval record or run input with bounded values, so A and B both run from the same deployed commit without another deploy. If that is not possible, say so and propose the smallest alternative. A larger input itself is dataset-engineer's; name it as BLOCKED-ON if needed.
9. **Experiment F dead-letter path.** F needs query-worker running to show retry and DLQ behaviour (maxReceiveCount 3; Composition.scala:483-486, read-only). Propose `query-worker = 1` in course.tfvars with its cost, and include it in the change set as a clearly flagged item that the human approves at plan review. Do NOT add a failure-injection script: a new script that mutates ECS would need a guard binding, which is a constitutional change. Instead, document the human-run safe trigger (for example, stopping one task) as MANUAL ACTION.

## Rules

- Write only infra/** and scripts/**. Update infra/terraform/README.md (Cost table, course state, scaling and alarms) and scripts/README.md.
- Add or extend tests for each change: the scripts/tests self-tests for the runner, the schema and metrics, and the Terraform tests (tftest) for autoscaling bounds, alarms and IAM scope.
- Do not touch experiments/**. If the manifest schema changes, list exactly which experiment manifests become invalid and what parameter they need, so the orchestrator can route that to experiment-engineer before the commit.
- Do not run scripts/plan.sh against the S3 backend, apply or deploy.
- Run terraform fmt -check, validate, the local-backend review plans (counts, no stateful deletion or replacement, the IAM delta, high-cost creations), checkov, and `./scripts/check.sh`, with exact output.
- Give a cost delta per item and in total, standing per day and per experiment.
- End with the common report contract.
