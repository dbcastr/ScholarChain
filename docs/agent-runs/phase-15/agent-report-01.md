# Phase 15 agent report 01: experiment-engineer, step 1 (preparation)

Archived by the orchestrator on 2026-11-19, verbatim from the agent's final report.

STATUS: BLOCKED-ON
OWNER: experiment-engineer
WORK ORDER: Phase 15 step 1, preparation only. Manifests for A-F, derivation scripts, and a feasibility and gap report covering Neptune off (a) and on (b). No experiment traffic, no AWS calls, no runs, no commits.

Step 1 is done: 7 manifests pass offline validation and the derivation tool passes its tests. The overall status is BLOCKED-ON because the cloud runs need fixes owned by others, listed under BLOCKED-ON OWNER. The biggest one: no principal exists that can make the runner's AWS reads (G1).

FILES CREATED (all untracked, under experiments/ only):
- /home/daniel/Projects/ScholarChain/experiments/README.md (layout, manifest table, gaps G1-G10, execution order)
- /home/daniel/Projects/ScholarChain/experiments/a-pipeline-baseline/manifest.json (sha256 05909ba4…)
- /home/daniel/Projects/ScholarChain/experiments/b-pipeline-burst/manifest.json (f0056fca…)
- /home/daniel/Projects/ScholarChain/experiments/b0-emr-scaling-sample-07/manifest.json (318ad10f…; an extra I propose, see A-C below)
- /home/daniel/Projects/ScholarChain/experiments/c-embedding-backlog/manifest.json (1f9a0c8f…)
- /home/daniel/Projects/ScholarChain/experiments/d-query-load/manifest.json (54df0055…)
- /home/daniel/Projects/ScholarChain/experiments/e-retrieval-modes/manifest.json (8f44298e…)
- /home/daniel/Projects/ScholarChain/experiments/f-failure-recovery/manifest.json (76e35087…)
- /home/daniel/Projects/ScholarChain/experiments/tools/derive.py
- /home/daniel/Projects/ScholarChain/experiments/tools/test_derive.py

FILES MODIFIED: none. experiments/example-query-load was left as is. I recommend deleting it: it is marked "NOT FOR EXECUTION" and d-query-load replaces it, so it could only be approved by mistake. The human decides.

COMMANDS RUN:
- Read-only inspection (cat, sed -n, grep, jq, git diff/log/ls-files, sha256sum) and the Read tool.
- `scripts/run-experiment.sh --validate-manifest <each manifest>`, once per manifest.
- `python3 -I [-W error::ResourceWarning] experiments/tools/test_derive.py`.
- One scratchpad check that the SVGs are well-formed XML.
- No AWS, terraform, sbt or pipeline commands. Two of my read-only commands were refused by the guard (a `| head` next to run-bounded-pipeline.sh, and a shell loop). I switched to the Read tool and did not retry variants.

TEST RESULTS:
- `python3 -I -W error::ResourceWarning experiments/tools/test_derive.py`: "Ran 11 tests in 0.037s / OK".
- The tests use synthetic run directories built in a temporary directory. They check hand-computed percentiles, error rate and throughput; EMR scale-out and scale-in detection and the cost integral; SQS drain time and redeliveries; ECS time to recover and dead-letter changes; an unrecovered episode reported for a FAILED run; that raw files are unchanged after derivation; that a second run gives byte-identical output; and the refusals (output inside raw/, a changed or missing raw file, a wrong directory layout).
- `sbt check` was not run. No Scala or other sbt-visible file changed: experiments/** does not match the RELEVANT pattern in .claude/hooks/verify-tests-ran.sh:42, and build.sbt does not reference it.

VALIDATION RESULTS (exact output, one call per manifest):
- `==> [run-experiment] STEP validate manifest (offline)` then `==> [run-experiment] RESULT PASS manifest experiments/a-pipeline-baseline/manifest.json is valid (kind pipeline-baseline); validation only, nothing was run`
- The same PASS lines for b-pipeline-burst (pipeline-burst), b0-emr-scaling-sample-07 (pipeline-burst), c-embedding-backlog (embedding-backlog), d-query-load (query-load), e-retrieval-modes (retrieval-modes) and f-failure-recovery (failure-recovery).
- F was revalidated after a notes edit, and passed again.

RUN RECORDS: none. No experiment ran.
RAW RESULT LOCATIONS: none yet. Runs will write experiments/<id>/raw/<run_id>/, and `python3 -I experiments/tools/derive.py experiments/<id>/raw/<run_id>` writes experiments/<id>/derived/<run_id>/.

DERIVED RESULTS AND LIMITATIONS (the tool):
- Standard library only; matplotlib is not installed, so plots are self-contained SVG.
- For every kind it writes:
  - a synchronized UTC timeline of all CloudWatch series;
  - a series summary that keeps empty series visible;
  - summary.json and summary.md;
  - derived-manifest.json with the input, output and script checksums.
- Per kind:
  - A/B: stages, failures, EMR steps, capacity over time, scale events (scale-out/in per series; termination listed separately), cost estimate at USD 0.24 per instance-hour.
  - C: queue timeline, embed sessions, drain time (from CloudWatch and from the execution history), redeliveries, throughput.
  - D: p50/p95/p99 (nearest rank), throughput, error rate and CloudWatch aggregates per concurrency level; requests per minute.
  - F: service timeline, recovery episodes (time to recover), dead-letter changes, service events.
- Limits:
  - Resolution is the CloudWatch period: 300 s for EMR, 60 s otherwise.
  - p99 over 16 requests is the maximum.
  - The cost figures are estimates, not a bill.

FEASIBILITY BY EXPERIMENT (evidence as file:line)

Prerequisites shared by every run:
- **G1: no IAM principal can make the runner's reads.**
  - The pipeline_operator role (infra/terraform/iam.tf:1240-1340) has only EMR DescribeCluster, ListSteps and DescribeStep (iam.tf:1281). It lacks emr ListClusters, ListInstanceGroups and GetManagedScalingPolicy, cloudwatch GetMetricData, sqs GetQueueAttributes and ecs DescribeServices.
  - The read-only principal was denied GetManagedScalingPolicy (reports/deployments/p14-sample-07-pipeline/pipeline-run-report.md:113), and run-experiment.sh:433 calls fail_run on that error.
  - The state machine is encrypted with the data CMK (workflow.tf:814-816), so DescribeExecution and GetExecutionHistory also need kms:Decrypt through Step Functions.
  - Result: A, B and C would end FAILED. D and F need cloudwatch, sqs and ecs reads.
- **G7: ordering rule for new pipeline runs.** run-bounded-pipeline.sh:93-95 refuses a run when the deployed commit C and the run commit P differ outside reports/** and docs/agent-runs/**. Committing experiments/**, or any runner fix under scripts/**, after the Neptune cycle-1 deploy would block the baseline pipeline run until another deploy.
- Today, eff5f23..HEAD changes only docs/agent-runs and reports (checked with git diff --name-only).

**A (Hadoop/Spark baseline)**
- (a) Neptune off: no new pipeline run is needed. The committed run p14-sample-08 is the bounded corpus at minimum capacity: 1 core node, limits 1..3, no capacity change (p14-sample-08 report:153-159), about USD 0.20 (report:202). It is SUCCEEDED, and its outputsFile is reports/deployments/20261118T043134Z-3d9675fc3812/outputs.json, which the runner requires (run-experiment.sh:245).
  - Limitation: that pipeline run predates the manifest. Its code version is b75d5ae, not eff5f23. Between them, the only pipeline-side change is infra/config, and only services-runtime values changed.
- (b) Neptune on: A is a new run with neptune_load: true, started by deploy-engineer.
- **Gap G5:** the runner does not collect input/output record counts, MapReduce/Spark task counts or shuffle bytes, and the stage records do not hold them either. Owner: infra-engineer (for example, read the step stderr counters or stage reports, with the matching read grants).

**B (burst)**
- **Gap G6:** "larger manifest or higher partition count" is a reviewed config change, not a manifest value (scripts/lib/experiment.sh:26-28).
  - Partitions: infra/config/scholarchain-config-course.yaml:171-173 and 432-437. Owner: infra-engineer.
  - Larger input: owner dataset-engineer. The sample rule caps samples at 256 KiB (datasets/dataset-manifest.yaml:30). The human uploads the input.
  - Either way a new deployment follows (deploy-engineer), because the config sha256 is bound to the pipeline run.
- Managed scaling is deployed on the transient cluster: workflow.tf:224-235 and 555 (min emr_core_count 1, max emr_max_capacity_instances 3; no Spot task group, variables.tf:647-651). A scale-out is not guaranteed.
- b0 alternative: p14-sample-07 reported a core instance added at 03:18:58 during the Hadoop stage and one replaced at 03:25:10 (p14-sample-07 report:112-113).
  - b0 collects that run. It is labelled an incidental observation on the bounded corpus, not the B the specification asks for.
  - The pipeline run FAILED later at NameIndexLoad, and that is reported, not hidden.
  - It is the cheapest candidate for the gate's EMR scale-out evidence. Whether the 03:25:10 change was a scale-in or a replacement needs the CloudWatch series.

**C (embedding backlog)**
- Feasible on p14-sample-08: 222 units, 2 sessions, 497 Bedrock throttles, a 20-minute rerun wait (report:11, 107-109). In case (b), use the new baseline run.
- Deadline: 60 s CloudWatch data is kept 15 days, so the p14-sample-08 series must be collected before about 2026-12-03.
- Gap G3: the embed worker is a sequential Step Functions RunTask (workflow.tf:680-736). Task count is 0 or 1, and no backlog scaling exists.

**D (query load)**
- Runnable at the deployed state: query-api has 1 task (course.tfvars:44-51).
- Levels 1/4/8/16 x 16 requests. The runner's bound is 4 x 16 x USD 0.10 = USD 6.40. Levels 1/10/50/100 would need requestsPerLevel >= 100, a bound of USD 40, above the schema maximum of 25 (experiment.sh:48 and 123-127).
- **G8:** the runner's fixed question names 2015-2024 (run-experiment.sh:129). That window is not in graph.windows (config:148). The planner only adds a note (rag QueryPlanner.scala:159-160), so D probably measures an empty-ranking path (UNVERIFIED). The smoke test uses 2015-2026 (smoke-test.sh:588). Owner: infra-engineer.
- No ECS autoscaling exists (G2), so the task count stays at 1.
- Not measured:
  - Neptune latency: the ranking path reads no Neptune (README:848-857), and sc_cw_set_services has no AWS/Neptune series (metrics.sh:26-58).
  - Vector latency: no CloudWatch source (observability.tf:18-23; G10).
- Prerequisites for the run:
  - SCHOLARCHAIN_EXPERIMENT_API_KEY and SCHOLARCHAIN_API_BASE_URL are exported by the human.
  - The client IP must be inside TF_VAR_ingress_allowed_cidrs.

**E (retrieval modes)**
- Confirmed refused: run-experiment.sh:186-188. QueryRequest has only question, mode (SYNC/ASYNC) and constraints (Wire.scala:19-21, 53-56). OpenSearch is not implemented.
- The manifest is a validated draft only.

**F (failure and recovery)**
- Runnable now with failure_trigger stop-one-query-api-task. The ECS scheduler replaces the task and the ALB health check recovers (alb_unhealthy, observability.tf:375-391). This shows recovery, not DLQ or idempotency.
- Dead-letter path: needs query-worker at 1 (a Terraform change, USD 0.0247/h; course.tfvars:50) plus a malformed message sent by the human. The job queue dead-letters malformed messages (Composition.scala:483-486); maxReceiveCount is 3 (variables.tf:909-912).
- The runner never exercises idempotency.
- The human must trigger the failure through a path they approve. No repository script injects failures (infra-engineer could add one).

REQUIRED SCALING RULES vs DEPLOYED TERRAFORM

| Component | Required rule | Deployed | Status |
|---|---|---|---|
| EMR | Managed scaling with bounded min and max | ManagedScalingPolicy on the transient RunJobFlow (workflow.tf:224-235, 555): min 1, max 3 instances (variables.tf:630-642); standing cluster policy emr.tf:194 (off) | Present |
| Embedding workers | ECS target or step scaling on SQS backlog per task | No ECS service; sequential RunTask sessions; no aws_appautoscaling_* anywhere in infra/ (grep) | Missing (G3) |
| Graph retriever | ECS target tracking plus a latency alarm | graph-api has desired 0 and a fixed count (compute.tf:283-289); no autoscaling; no latency alarm (observability.tf:211-391 has DLQ, job age, DynamoDB throttles, pipeline, 5xx, startup, Neptune CPU and ALB unhealthy alarms only) | Missing (G2, G4) |
| Vector retriever | ECS target tracking | No separate service: S3 Vectors is queried in-process by query-api (locals.tf:168-217) | Missing (architecture plus G2) |
| Rank and synthesis | Queue, CPU or request scaling with a bounded max | In-process in query-api (SYNC) and query-worker (ASYNC); fixed counts; max_tasks_per_service 2 (variables.tf:477-485) is a guard, not a policy | Missing (G2) |
| DynamoDB | On-demand or autoscaled | PAY_PER_REQUEST (dynamodb.tf:19); throttle alarms (observability.tf:248-266) | Present |
| Step Functions and SQS | Retry and dead-letter policy | Redrive maxReceiveCount 5 (embedding) and 3 (query-job), DLQs (workflow.tf:26-70, 72-86); ECS Retry (workflow.tf:357); EMR and S3 Retry/Catch (529, 642, 651); embed rerun loop (700-736); DLQ alarms (observability.tf:211-230) | Present |

Also: aws_ecs_service has no lifecycle ignore_changes on desired_count (compute.tf:283-338), so infra-engineer must add one together with autoscaling.

GATE "one scale-out and one scale-in event":
- Without changes, the only candidates are EMR managed scaling: b0 (sample-07), or a B burst run that may show nothing.
- A reliable ECS scale-out and scale-in under D needs G2: target tracking on query-api, max 2, plus lifecycle ignore. infra-engineer authors it, the human approves the plan, deploy-engineer applies it.
- Target-tracking scale-in normally waits about 15 minutes of low load, and D's metric window ends one period after the last request (run-experiment.sh:531-534). Capturing the scale-in needs a runner tail parameter (infra-engineer) or an F-kind observation run afterwards.

CASE (b), NEPTUNE ON (the human has decided this: docs/agent-runs/phase-15/decision-neptune-on.md)

What each experiment gains:
- A: the run gains a measured NeptuneLoad stage. The EMR measurement is unchanged, and A must be a new run.
- D: no gain without infra-engineer changes. The fixed ranking question reads no Neptune, the service set has no AWS/Neptune series, and graph routes are never called. Needed: a question that reads Neptune (DIRECT_COAUTHORS or SHORTEST_PATH) for a researcher present in the sample, Neptune metrics, and ideally dependency-latency logging by service-engineer (G10).
- graph-api scaling evidence: with cycle 2 (graph-api at 1) the ALB target, CPU and task series for graph-api become non-empty, but without traffic or autoscaling they show nothing. Needed: G2/G4 plus a runner route for /v1/graph.
- E: graph-only retrieval becomes meaningful for path, coauthor, community and bridge questions, but E stays blocked by G9.
- F: gains stop-one-graph-api-task, a lower-impact trigger (now in F's notes).
- B and C: unchanged.

Manifests: no schema change is needed. A and C notes already cover both cases, and F's notes were updated.

Order changes:
1. The human commits these manifests, plus any G1/G8 runner fixes by infra-engineer, before or with the cycle-1 commit, so the cycle-1 commit C' contains them (G7).
2. Cycle-1 deploy.
3. Baseline pipeline run with neptune_load: true.
4. Collect A and C on it.
5. Cycle 2: graph-api to 1, and services_graph_run_id and services_er_run_id (course.tfvars:57-58) set to that run. The services bind one graph run (Composition.scala:430-440), and Neptune can hold only that one.
6. Run F, then D.
7. B last, with neptune_load: false.

Which run to load into Neptune: I recommend A, not B.
- A is the canonical bounded corpus behind the Phase 14 smoke evidence.
- The cluster holds one graph run for ever, and a failed load can be recovered only by a human graph reset (infra/terraform/README.md:612-641).
- B's changed partitions or input add Neptune load time and failure risk that have nothing to do with EMR scaling.
- NeptuneLoad runs after EMR, so loading it would not improve B's measurement either.

PROPOSED ORDER AND HUMAN APPROVAL POINTS (case b):
- H1: decide G1 (which principal) and accept or fix G8; decide B (new run or b0 only) and whether to request G2. Commit the manifests and runner fixes with cycle 1.
- H2: approve the cycle-1 plan; deploy-engineer deploys.
- H3: approve the pipeline record (neptune_load: true); deploy-engineer runs it; commit the evidence.
- H4, H5: one experiment approval record each for A and C (and optionally b0, then A and C on p14-sample-08 for comparison). Commit raw results after each run.
- H6: approve the cycle-2 plan (rebinding, graph-api 1, optionally G2 autoscaling); deploy.
- H7: F record with failure_trigger; the human triggers the failure during the window.
- H8: D record; the human exports the API key.
- H9 (optional): B config plan, deploy, pipeline record (neptune_load: false), then the B record.
- Case (a) fallback: after G1, run A, b0 and C on the committed runs, then F, then D. No deploys are needed.

COST:
- Collection bounds: USD 0.10 each for A, B, b0, C and F. Actual cost is under USD 0.01 each (GetMetricData at USD 0.01 per 1000 metrics; UNVERIFIED list price).
- D: USD 6.40 by the runner formula (README "Cost" line in the toggle table: USD 0.10 per question, worst case). The expected Bedrock cost is about USD 0.5-1 (UNVERIFIED until token counts are collected).
- E: USD 3.00 if it is ever unblocked.
- Pipeline runs: baseline about USD 0.20-0.30 (sample-08 actual). B about USD 0.5-1.0 (primary plus up to 3 core at about USD 0.99/h, README:1166-1172).
- **Main cost driver: the standing environment.**
  - Case (a): about USD 3.8/day (README:917-919).
  - Case (b): about USD 6.0/day with Neptune (USD 0.093/h, variables.tf:553); about USD 6.6/day with graph-api at 1 (USD 0.0247/h).
- Estimates:
  - Case (a): one day, about USD 4-5 expected; total declared bounds USD 6.90.
  - Case (b): two days, about USD 13-15 expected, including the environment.
- November spend so far is unknown to me (no AWS calls). NAT has been running since 2026-11-15, plus 8 pipeline runs and services. Case (b) may exceed the USD 25 monthly budget.

ASSUMPTIONS:
- EMR publishes CloudWatch metrics every 5 minutes, hence period 300 for A and B.
- CloudWatch keeps 60 s data for 15 days and 300 s data for 63 days. EMR keeps terminated-cluster metadata for about 2 months (UNVERIFIED).
- Container Insights publishes TaskCount per TaskDefinitionFamily (UNVERIFIED). If that series is empty, C falls back to the execution history.

RISKS:
- B may show no scale-out.
- D may measure an abstention path (G8).
- The 60 s data for C on p14-sample-08 expires about 2026-12-03.
- Stopping the only query-api task causes about 1-3 minutes of query errors.
- Budget overrun in case (b).

MANUAL ACTION REQUIRED:
- Check actual November spend in AWS Budgets before approving.
- Choose the AWS_PROFILE for run-experiment.sh (G1).
- Commit the manifests and tools in the G7-safe order.
- Decide on example-query-load.
- Export the D inputs.
- Trigger F's failure.
- Write one experiment-approval record per run.

BLOCKED-ON OWNER:
- infra-engineer: G1 (experiment-operator read role, including kms:Decrypt through Step Functions, or a non-fatal GetManagedScalingPolicy call); G2 (ECS autoscaling with lifecycle ignore); G4 (latency alarms); G5 (runner counters, ListInstances, Neptune metrics, D scale-in tail); G6 (partition config); G8 (query-load question); optionally a failure-injection script.
- deploy-engineer: deploys and pipeline runs (G7 order).
- dataset-engineer: a larger B input, if chosen.
- rag-engineer, service-engineer and domain-engineer (if a core contract field is needed): E retrieval-mode selector (G9) and dependency-latency logging (G10).
- Human architect: G1 principal choice, budget, approvals.

BLOCKED-ON EVIDENCE:
- iam.tf:1240-1340 and 1281; workflow.tf:814-816; run-experiment.sh:129, 186-188, 433, 531-534; p14-sample-07 report:112-113.
- No aws_appautoscaling_* resource in infra/; compute.tf:283-338; observability.tf:18-23 and 211-391.
- metrics.sh:26-58; Wire.scala:53-56; config:148, 171-173, 432-437; run-bounded-pipeline.sh:93-95.

NEXT GATE: the human reviews and commits the manifests and tools. After that: reproducible runs and immutable raw results, reviewed by the human.
