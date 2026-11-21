# Phase 15 agent report 02: infra-engineer, WO-01 and WO-02 (one change set)

Archived by the orchestrator on 2026-11-19, verbatim from the agent's final report.

STATUS: COMPLETE. Both work orders are authored and validated. One gate of `./scripts/check.sh` failed, G6 (dataset validation). That failure is environmental and not caused by this diff: details under TEST RESULTS and BLOCKED-ON. Nothing was applied or deployed, and `scripts/plan.sh` was not run against the S3 backend.
OWNER: infra-engineer
WORK ORDER: Phase 15 WO-01 (Neptune cycle 1, docs/agent-runs/phase-15/work-order-01-infra.md) plus WO-02 (infra gaps G1, G2, G3, G4, G5, G6, G8 and the query-worker item for Experiment F; docs/agent-runs/phase-15/work-order-02-infra.md). One change set, one commit, one plan.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/infra/terraform/autoscaling.tf
- /home/daniel/Projects/ScholarChain/infra/terraform/tests/scaling_alarms_experiment.tftest.hcl
- /home/daniel/Projects/ScholarChain/scripts/tests/test-terraform-scaling.sh

FILES MODIFIED:
- infra/terraform/environments/course.tfvars: `enable_neptune = true`, `query-worker = 1` (flagged), comments
- infra/terraform/compute.tf: services split into `aws_ecs_service.service` (fixed count) and `aws_ecs_service.scaled` (`ignore_changes = [desired_count]`); moved blocks for query-api and graph-api; `local.ecs_services_all`
- infra/terraform/iam.tf: new `experiment_operator` role and policy
- infra/terraform/variables.tf: autoscaling bounds, targets and cooldowns; `api_latency_p95_threshold_seconds`
- infra/terraform/locals.tf: two autoscaling toggle guards
- infra/terraform/observability.tf: `api_latency_p95` alarms and two dashboard widgets
- infra/terraform/outputs.tf: `ecs_services` (configured counts), `service_autoscaling`, `experiment_operator_role_arn`
- infra/terraform/tests/service_rollback_passrole.tftest.hcl: iterates `local.ecs_services_all`
- infra/terraform/README.md: new sections "Phase 15 cycle 1" and "Phase 15 work order 02"; cost and layout updates
- scripts/run-experiment.sh: question built from config, `soft_read`/`collectionErrors`, GetManagedScalingPolicy no longer fatal, A/B counters, scale-in tail, Neptune metric sets
- scripts/lib/experiment.sh: optional `scaleInTailMinutes`; `sc_experiment_query_question`, `sc_experiment_jhist_events`, `sc_experiment_job_counters`
- scripts/lib/metrics.sh: `sc_cw_neptune`, `sc_cw_set_pipeline`
- scripts/tests/test-experiment-lib.sh, scripts/tests/test-metrics-lib.sh: new cases
- scripts/tests/run-script-tests.sh, scripts/tests/lib/terraform-copy.sh, scripts/README.md: list the new test; docs

COMMANDS RUN (all non-mutating):
- terraform fmt -check -recursive, terraform init -backend=false -lockfile=readonly and terraform validate in infra/terraform. The init used the repository's .terraform directory and did not pass backend config; plan.sh and deploy.sh re-init with the backend file anyway.
- scripts/plan.sh --env course --local-backend --readonly-profile --review-placeholders, three times: baseline before the edit, after WO-01, after WO-01 plus WO-02.
- scripts/plan.sh --env course --local-backend --all-toggles --readonly-profile --review-placeholders
- checkov -d infra/terraform, twice
- bash -n and shellcheck -x -P SCRIPTDIR -S style on the changed scripts
- the new and changed self-tests
- ./scripts/check.sh
- aws-mcp read-only calls:
  - neptune DescribeDBClusters, DescribeDBClusterSnapshots, DescribeDBEngineVersions, DescribeOrderableDBInstanceOptions, DescribeDBClusterParameterGroups, DescribeDBSubnetGroups
  - pricing GetProducts (AmazonNeptune, us-east-1)
  - ce GetCostAndUsage (month to date and daily); budgets DescribeBudgets
- Documentation reads: AAS RegisterScalableTarget, the ECS target-tracking page, Step Functions encryption at rest, the Neptune metrics list.
- Two of my shell commands were refused by the guard (grep with a pipe pattern beside a gated script name; python heredocs that matched the secret pattern). I switched to the Read and Edit tools and did not retry variants.

TEST RESULTS (exact):
- check.sh summary:
  G1 PASS 11s; G2 PASS 151s; G3 PASS 1s; G4 PASS 0s; G5 PASS 832s sbt check; G6 FAIL 42s dataset validation (offline); G7 PASS 0s; G8 PASS 25s; G9 PASS 671s "RESULT PASS 20 test files"; G10 PASS 0s; G11 PASS 14s.
  "CHECK RESULTS target/check/20261119T191733Z-f8471f068571" then "==> [check] RESULT FAIL 1 gate(s) failed".
- G5 sbt: every module "Passed ... Failed 0" (381, 140, 472, 353, 215, 15, 116, 137, 286, 5), then "[success] Total time: 794 s".
- G6 cause, from the log: `ModuleNotFoundError: No module named 'yaml'` then "FAIL dblp: fetch-dblp.sh default DTD name and sha256 equal the manifest pin" then "validate-datasets: FAILED". Python's PyYAML is not installed here. datasets/** is untouched by this change and was last changed in 5db0b6e.
- New and changed self-tests:
  - test-terraform-scaling: 10 passed, 0 failed. That includes "Success! 4 passed, 0 failed." and three mutations that each make the test fail, as intended.
  - test-experiment-lib: 102 passed, 0 failed.
  - test-metrics-lib: 23 passed, 0 failed.
- The 7 draft manifests under experiments/ were checked against the new schema by calling the library function directly; all are valid. I did not run run-experiment.sh.

VALIDATION RESULTS:
- fmt: exit 0, no diff
- validate: "Success! The configuration is valid."
- bash -n and shellcheck: clean
- checkov: "Passed checks: 809, Failed checks: 0, Skipped checks: 29" (790 passed before the change, same 29 skips)

PLAN SUMMARY (local-backend review plans, empty state; not deployable):
- Baseline, Neptune off: add=322, sha256:895e3b82b898dd67abf051941c173b4f735694023e5198dda1f3af4067492f57
- WO-01 only: add=330, stateful creations 44, high-cost 7; sha256:4f7db8d098af191e1de4170dcc022bdd7981508815c7524084264f94356dacb4
- WO-01 plus WO-02 (the change set): add=340 change=0 destroy=0 replace=0; stateful actions 44 (all create); stateful deletions or replacements 0; IAM resource changes 34; high-cost creations 8 (the NAT gateway, the ALB, the Neptune instance and the five services at 1). sha256:06fe7f270163f6d8b42f574f42a21f571c10b76027cff951a682d4490c275cfd. Directory: infra/terraform/.terraform/plans/course/20261119T191413Z-defaults
- All-toggles review variant: add=356, stateful 45 (all create), deletions or replacements 0, IAM 34, high-cost 21; sha256:908dea33c23d42a2705f6435e92c9b773f873854e3dc381115f300997fea04eb
- What the change set adds, compared address by address:
  - Neptune (8): subnet group, cluster parameter group, instance parameter group, 2 log groups, cluster, instance, CPU alarm
  - Autoscaling (3): `aws_appautoscaling_target.service["query-api"]`, `aws_appautoscaling_policy.requests["query-api"]`, `aws_appautoscaling_policy.cpu["query-api"]`
  - Latency alarms (5): one per API
  - IAM (2): `aws_iam_role.experiment_operator` and its policy
  - query-api and graph-api move to `aws_ecs_service.scaled`
- Comparing the off and on plans, no stateful resource's planned attributes change. No DynamoDB, S3, S3 Vectors, SQS, KMS or Secrets resource depends on `enable_neptune`.
- Expected delta against the deploy 14 state; the real S3-backend plan is authoritative:
  - create 18;
  - replace 9 (the 6 service and 3 pipeline task definitions: new image tag and Neptune endpoints);
  - update in place: the 4 fixed services (new revision; query-worker also 0 to 1), the state machine (NeptuneLoad path), the dashboard, and the role policies task[query-api, graph-api, query-worker], loader, pipeline_operator, plus pipeline_states and possibly service_rollback_states (re-rendered);
  - "has moved to" for `aws_ecs_service.service["query-api"]` and `["graph-api"]`, with no ECS service destroyed;
  - no stateful deletion or replacement.
- IAM changes:
  - task roles of query-api, graph-api and query-worker: + `neptune-db:ReadDataViaQuery` and `GetQueryStatus` on the cluster
  - loader: + `neptune-db:StartLoaderJob` and `GetLoaderJobStatus`
  - pipeline_operator: + `dynamodb:GetItem` on ArtifactRegistry, limited by LeadingKeys to `neptune-graph/scholarchain-course-graph`; + `kms:Decrypt` through DynamoDB
  - new experiment_operator role (MFA deployer trust), read-only:
    - states DescribeExecution and GetExecutionHistory on pipeline executions
    - kms:Decrypt through Step Functions with the pipeline state machine's encryption context
    - EMR List, Describe and GetManagedScalingPolicy on clusters tagged with the project
    - s3 GetObject of the Hadoop and Spark run reports and logs/emr/*; ListBucket on logs/emr/; kms:Decrypt through S3
    - sqs GetQueueAttributes on the four queues
    - ecs DescribeServices on this cluster
    - cloudwatch GetMetricData
- High-cost items: the db.t4g.medium Neptune instance, and query-worker at 1 (flagged).

WO-01 FINDINGS:
- Running services: all task definitions change, so deploy.sh rolls the running APIs. Since WO-02 sets query-worker to 1, deploy.sh also waits for it to stabilize.
  - query-api builds its Neptune client but makes no Neptune call at startup, readiness or warm-up (Composition.scala queryApi, warmUpSteps).
  - The smoke query reads no Neptune, and the smoke test records graph-api as desired 0.
  - Neptune creation fits inside deploy.sh's 3600 s apply bound (instance creation time UNVERIFIED).
- graph-api against an EMPTY cluster becomes READY. The probe is `reader.node(probe ID)`, and GraphReader.node returns Right(None) when no vertex is found (GraphQueries.scala). Readiness therefore does not prove a graph is loaded. Cycle 2 must check NeptuneLoad's exit 0 and the lock item's runId instead.
- The Neptune-loading pipeline run works with this change and nothing is missing:
  - the record key `neptune_load: true` is accepted once outputs show `toggles.neptune` true;
  - the lock key is `neptune-graph/scholarchain-course-graph`, matching `LoaderCommands.clusterKey`;
  - the pipeline-operator grant for reading it is added;
  - NeptuneLoad runs last, bound 2700 s; the worst case is 629 minutes, under the 640-minute state machine timeout, and the script waits 660.
  - Run IDs will be new, because the resolved configuration now holds the real Neptune endpoints.
- Turning Neptune off later:
  - With cleanup_mode false the cluster has deletion protection, and no variable lifts it for Neptune alone. A plan that only sets `enable_neptune = false` deletes the instance and then fails on the cluster, leaving storage billed.
  - Use cleanup.sh, which destroys without a final snapshot, or a reviewed change first, for example a Neptune-only protection variable.
  - Outside cleanup mode the deletion leaves the final snapshot `scholarchain-course-graph-final` (USD 0.021/GB-month). Terraform does not manage it, and a second enable/disable cycle would collide with its name.

WO-02 DECISIONS (each reversible at plan review):
- G1: a Terraform-managed experiment-operator role.
  - GetManagedScalingPolicy, and every later collection read, is no longer fatal. A failure writes `{"error":...}` to the raw file and adds an entry to run-record.json `collectionErrors`. The status stays SUCCEEDED, but the gap is visible and never dropped.
- G2: autoscaling on query-api and graph-api, min 1, max 2.
  - Two policies per service: ALBRequestCountPerTarget (target 10 requests per task per minute, scale-out only) and ECS CPU (target 60 %, also does the scale-in). ALB publishes no datapoint without requests, and insufficient data blocks scale-in, so the request policy alone would never scale in.
  - Cooldowns: scale-out 60 s, scale-in 300 s. Expect the scale-in about 15-20 minutes after load ends (managed low alarm, UNVERIFIED).
  - The scalable target exists only while the service's count is above 0. graph-api therefore stays at 0 now; cycle 2 sets it to 1 and the registration starts one task.
  - Known asymmetry: setting a scaled service back to 0 does not stop its tasks. Use cleanup or a reviewed change.
  - Deploys no longer reset scaled counts; rollback passes only the task definition, so counts are kept.
- G3: not implemented; a justification and a design are in the README. The work is bounded per run, and the limit is the Bedrock quota (497 throttles with one worker in p14-sample-08), not worker count. Backlog scaling would need a daemon mode of embed-work (rag-engineer code).
- G4: p95 TargetResponseTime alarms for all 5 APIs (query-api 20 s, the others 2 s; 3 of 5 one-minute periods), plus dashboard widgets.
- G5:
  - A/B now also collect emr-instances.json, hadoop-pipeline-report.json, spark-run-report.json, mapreduce-job-events.jsonl (from *.jhist under the EMR log prefix) and job-counters.json. All are hashed in run-record.json.
  - With enable_neptune, the services, recovery and pipeline metric sets include 8 AWS/Neptune series. Neptune publishes no per-query latency.
  - D has the optional `scaleInTailMinutes` (0-30) to keep the metric window open for the scale-in.
- G6: design only (selector `pipeline_profile: baseline|burst` choosing between two configuration objects). Partitions alone on the 256 KiB corpus very likely show no managed-scaling response, and a larger input is dataset-engineer's. B runs after cycle 2, so the selector can land with that deploy at no extra cost.
- G8: the question is built from the latest graph.windows entry (2015-2026), worded as in smoke-test.sh. A Neptune-reading question is deferred until graph-api runs (design in the README). Runner changes are not bound by the C..P rule for experiments, so this can land after the pipeline run without a deploy.
- F: query-worker = 1 is flagged for the human. No failure-injection script was added.

COST (Price List and Budgets read on 2026-11-19):
- Neptune db.t4g.medium: USD 0.093/h, USD 2.23/day, USD 67.89/month. Storage USD 0.10/GB-month, I/O USD 0.20 per million, backups and snapshots USD 0.021/GB-month.
- WO-02 standing cost per item:
  - query-worker: USD 0.59/day
  - G2 managed alarms: about USD 0.01/day (USD 0.30/month)
  - G4 alarms: about USD 0.02/day (USD 0.50/month)
  - G1, G5, G6, G8: USD 0
- WO-02 total: about USD 0.62/day (USD 0.03 without query-worker). Per experiment: a second query-api task at USD 0.0247/h only while scaled out, and under USD 0.001 of extra reads.
- Whole environment after this change: about USD 6.65/day.
- Month to date: USD 10.87 of the USD 25 budget (forecast USD 13.65 before this change). The remaining USD 14.13 lasts about 2.1 days, before pipeline runs (about USD 0.20-0.30 each for the sample) and Bedrock.

REQUIRED ENVIRONMENT VARIABLES (names only): AWS_PROFILE, TF_VAR_budget_notification_email, TF_VAR_ingress_allowed_cidrs, SCHOLARCHAIN_SMOKE_API_KEY, optional SCHOLARCHAIN_API_BASE_URL. For experiments: AWS_PROFILE set to the experiment-operator profile, SCHOLARCHAIN_EXPERIMENT_API_KEY, SCHOLARCHAIN_API_BASE_URL.

HUMAN APPROVAL POINTS:
1. Neptune running cost, and the budget overrun risk above.
2. query-worker = 1: approve or set it back to 0.
3. The IAM changes, including the new experiment-operator role.
4. In the real S3-backend plan: "has moved to" for both scaled services and no ECS service destroyed.
5. The plan checksum, account, Region and cost bound in the plan-approval record.

ASSUMPTIONS:
- The managed target-tracking alarm timing (about 15 datapoints) is UNVERIFIED.
- That EMR archives *.jhist files under the log URI is UNVERIFIED. If it does not, job-counters.json says `available: false`.
- Step Functions uses the encryption context aws:states:stateMachineArn when the operator reads executions (documented for execution roles).

RISKS:
- The budget will be exceeded within about 2 days.
- query-worker has never run in the cloud. If it fails to start, deploy.sh's verification fails and the services are rolled back.
- Scale-out in D needs a sustained level of 3 minutes or more above 10 requests per task per minute. The current d-query-load draft (16 requests per level) will not scale out.
- Spark task counts and shuffle bytes remain a recorded gap.
- Turning Neptune off later needs the deletion-protection change described above.
- The real delta for the moved services is visible only in the S3-backend plan.

MANUAL ACTION REQUIRED:
- Commit the change set with the experiment manifests, or commit the manifests only after the pipeline run (C..P rule).
- Then: `sbt dockerLocal`, then `scripts/plan.sh --env course` from the clean tree, then the approval record, then deploy-engineer runs deploy.sh.
- Create an AWS CLI profile for the experiment-operator role: role_arn = output `experiment_operator_role_arn`, source_profile = a principal allowed by `deployer_principal_arns`, mfa_serial = your MFA device, region us-east-1.
- Experiment F trigger (human, your own credentials, during the observation window; never an agent):
  - stop one task: `aws ecs stop-task --cluster scholarchain-course-cluster --task <query-worker task ARN> --reason experiment-F`
  - and/or send a malformed message: `aws sqs send-message --queue-url <query-job queue URL> --message-body '{"malformed":true}'`. The worker sends it to the dead-letter queue. The dlq_not_empty alarm fires and stays in ALARM until the message expires (4 days) or you purge it, which is a destructive human decision.
- Install PyYAML so check.sh G6 can pass.

BLOCKED-ON OWNER:
- experiment-engineer: d-query-load needs `scaleInTailMinutes` of about 20 and a sustained level to show the autoscaling. Its notes about 2015-2024 and "no autoscaling" are out of date. No manifest became invalid.
- dataset-engineer: the larger input for B (G6), and the PyYAML dependency of dataset validation (G6 failure, or human environment).
- spark-engineer: Spark task metrics in spark-run-report.json (optional G5 gap).
- rag-engineer: embed-work daemon mode, only if G3 backlog scaling is wanted.

BLOCKED-ON EVIDENCE: check.log at target/check/20261119T191733Z-f8471f068571 (G6: ModuleNotFoundError: No module named 'yaml'); README "Phase 15 work order 02" (the G3 and G6 designs).

NEXT GATE: code review of the infrastructure diff, then human sign-off of the S3-backend plan and its cost. No apply.
