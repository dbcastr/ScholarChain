# Phase 15 review report 01: code-reviewer on the infra-engineer change set (WO-01 and WO-02)

Archived by the orchestrator on 2026-11-19, verbatim from the reviewer's final report.

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 15 review 01 (read-only). Scope: the uncommitted infra/** and scripts/** diff against HEAD f8471f0, plus the untracked infra/terraform/autoscaling.tf, infra/terraform/tests/scaling_alarms_experiment.tftest.hcl and scripts/tests/test-terraform-scaling.sh. Author: infra-engineer (WO-01 and WO-02). I checked the claims in docs/agent-runs/phase-15/agent-report-02.md against the files.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN (all read-only):
- git diff --stat and git diff on infra and scripts
- reads of every changed file and their callers: deploy.sh, smoke-test.sh, rollback.sh, cleanup.sh, plan.sh, lib/common.sh, lib/metrics.sh, lib/experiment.sh, iam.tf (deployer_trust, pipeline_operator), foundation.tf (kms_data), neptune.tf, workflow.tf, outputs.tf, variables.tf
- the deploy 14 evidence: reports/deployments/20261119T062510Z-eff5f23a9e4b/ (outputs.json, apply.log)
- the p14-sample-08 run manifest
- Hadoop PipelineDriver.scala and JobSupport.scala, Spark GraphAnalyticsPipeline.scala (report paths and counter names)
- target/check/20261119T191733Z-f8471f068571/check.log and summary.json
- find -newer to confirm that no source changed after the check run
- Two greps that named gated scripts were refused by the guard. I read those files with the Read tool instead and did not retry variants.
TEST RESULTS: not run (the reviewer is read-only). Observed in the author's check.log:
- G9 "RESULT PASS 20 test files"
- test-terraform-scaling "10 passed, 0 failed", including "Success! 4 passed, 0 failed." and all three mutations failing the test as intended
- test-experiment-lib "102 passed, 0 failed"; test-metrics-lib "23 passed, 0 failed"
- G5 sbt PASS; G1-G4, G7, G8, G10, G11 PASS
- G6 FAIL
No infra/** or scripts/** file is newer than the check summary.
VALIDATION RESULTS:
- G6 is environmental and unrelated to this diff. check.log lines 939-1010 show "ModuleNotFoundError: No module named 'yaml'" and then "validate-datasets: FAILED". The importers are datasets/scripts/lib/sc_datasets.py, verify-upstream.sh and the tests. datasets/** and scripts/check.sh have no changes (git status is clean for both; datasets last changed in 5db0b6e).
- The moved blocks match the deployed state. apply.log lines 44-59 show the deploy 14 addresses `aws_ecs_service.service["query-api"]` and `["graph-api"]`. The bodies of `.service` (compute.tf:296-349) and `.scaled` (compute.tf:351-408) are identical apart from for_each, the comment and lifecycle. I expect "has moved to" with in-place task-definition updates and no replacement. The real S3-backend plan stays authoritative.
- Every consumer of `ecs_services` keys on service names and on `> 0`, so the switch to configured counts does not break any of them. Consumers checked: deploy.sh:222/264/272/340, smoke-test.sh:758/807-810, lib/metrics.sh:29/125, run-experiment.sh:296/410/710/723.
- rollback.sh passes only the task definition (rollback.sh:186, header lines 45-46), so desired counts are kept.
- cleanup.sh destroys everything (X3). The AAS target depends on the service, so it is destroyed first.
- The ALBRequestCountPerTarget resource_label is `<lb arn_suffix>/<tg arn_suffix>` (autoscaling.tf:72), which is the documented format.
- The p95 alarm is correct: AWS/ApplicationELB TargetResponseTime, both dimensions, extended_statistic p95, 3 of 5 one-minute periods, notBreaching, SNS alert and OK actions.
- Bounds hold: variable validation 1-4, a toggle guard min <= max <= max_tasks_per_service (default 2), and a scaled count of 0 or within [min, max].
- experiment_operator is read-only and least-privilege:
  - The only write-capable or secret path is none: no PutObject, no secret value, no pre-signed URL.
  - Every AWS operation in run-experiment.sh, lib/experiment.sh and lib/metrics.sh maps to a granted action: s3api get-object and list-objects-v2, emr list-instances/list-clusters/describe-cluster/list-steps/list-instance-groups/get-managed-scaling-policy, stepfunctions describe-execution/get-execution-history, sqs get-queue-attributes, ecs describe-services, cloudwatch get-metric-data, and STS (needs no permission).
  - The S3 resource patterns match the real run directories (curated/hadoop/run=.../snapshot=.../reports/pipeline-report.json; graph/spark-graph-analytics/run=.../reports/spark-run-report.json; logs/emr/<cluster>/ from workflow.tf:549).
  - kms:Decrypt requires ViaService states plus the stateMachineArn encryption context, or ViaService S3. The key policy delegates to IAM through the account root (foundation.tf:14-22).
  - The trust is the existing MFA deployer trust.
- The Neptune task-role, loader and pipeline_operator GetItem/LeadingKeys grants already existed and are `enable_neptune`-gated (iam.tf:1303-1335). They are unchanged; the toggle only activates them.
- Neptune: deletion protection is `!cleanup_mode`, the final snapshot `<id>-final` is taken outside cleanup mode, and apply_immediately is false (neptune.tf:80-83).
- G8: the question is built from graph.windows. sc_yaml_scalar strips the quotes and the sort picks 2015-2026, with the same wording as smoke-test.sh:588.
- The new raw files are written only inside the new raw directory, are hashed by write_run_record, and are covered by sc_experiment_raw_leaks.
- Ownership: only infra-engineer territory (infra/**, scripts/**) changed in scope.
- Cost arithmetic checks out: query-worker 0.5 vCPU / 1 GB = USD 0.0247/h; 3.8 + 2.23 + 0.62 = USD 6.65/day.

VERDICT: REQUEST_CHANGES

FINDINGS: severity | file:line | failure input | expected impact | owning agent

1. major | infra/terraform/autoscaling.tf:55-96 (request policy disable_scale_in = true at :66; CPU policy disable_scale_in = false at :88) | Sustained I/O-bound load on query-api: Bedrock waits keep CPU below about 54 % (90 % of the 60 % target). That is the design's own premise in autoscaling.tf:18-20 and README "Why request count".
- Application Auto Scaling scales in when every policy with scale-in enabled is ready. Here that is only the CPU policy, so the request policy cannot veto a scale-in.
- The CPU low alarm is already in ALARM at idle, and CloudWatch re-invokes Auto Scaling actions every minute while an alarm stays in ALARM. So right after the request policy scales out to 2, the CPU policy computes ceil(2 x low CPU / 60) = 1 and scales in again once the 60 s scale-out cooldown passes.
- Expected result: query-api oscillates between 1 and 2 tasks, about once per 300 s scale-in cooldown, for as long as the load lasts. Each oscillation starts and stops a Fargate task.
- Experiment D, the purpose of G2, would record flapping rather than a scale-out followed by a scale-in after the load. The report's claim that CPU performs the scale-in only after the load ends does not hold.
- Fix direction: drive scale-in from the request metric itself, for example a customized metric-math target (`FILL(m1,0)` on RequestCountPerTarget) with scale-in enabled. Then either drop the CPU policy or set disable_scale_in = true on it. Alternatively, use a step-scaling scale-in. Re-assert in the tftest.
- Owner: infra-engineer.

2. minor | infra/terraform/autoscaling.tf:38-41 (and comment :11-14) | A later reviewed change sets query-api (or graph-api after cycle 2) to 0 in course.tfvars to save cost.
- The scalable target and policies are destroyed, but desired_count is ignored, so the tasks keep running.
- The `ecs_services` output then reports 0, so deploy.sh skips the wait and H3, and run-experiment.sh:296 refuses query-load, while 1-2 tasks are still billed. This is documented, but it is a silent drift between configuration and reality.
- A symmetric design avoids it: always register a target with min = max = 0 when the configured count is 0. Registration then holds the count at 0, and cycle 2 just changes the bounds.
- Owner: infra-engineer.

3. minor | scripts/plan.sh:241-247 (consequence of this diff) | The S3-backend plan of this change set.
- `high_cost_creations` lists only creations, and ECS services only when they are created with desired > 0.
- Against the deploy 14 state, query-worker 0→1 is an update, and the new `aws_appautoscaling_target` (max 2) is not matched by any rule. So summary.json will flag only the Neptune instance.
- The human's cost review then depends on reading the README and the report, not the plan summary.
- Fix: also flag ECS desired-count increases on update, and aws_appautoscaling_target max_capacity.
- Owner: infra-engineer.

4. minor | scripts/lib/experiment.sh:245 and scripts/tests/test-experiment-lib.sh:120 | A real Hadoop pipeline-report.json.
- The Hadoop driver keeps only `scholarchain.*` groups (PipelineDriver.scala:419-425), and no job defines an OUTPUT_RECORDS counter (JobSupport.scala:11-35). So `hadoop.stages[].outputRecords` is always null in production.
- The test passes only because its fixture invents `scholarchain.normalize/OUTPUT_RECORDS`. That is a test that would pass if the behaviour were broken, and a README/report claim ("sub-stage input and output record counters") the source does not support.
- The G5 output counts then depend on the UNVERIFIED jhist path.
- Fix: use the real output-side counters (ACCEPTED, EMITTED_PAIR, ...) or record a reason, and use a fixture with the real counter names.
- Owner: infra-engineer.

5. minor | scripts/run-experiment.sh:485-486, 490-491 (and the PASS line at :762) | A corrupt or truncated *.jhist.gz, a jq failure on a history file, a file above 50 MB, or more than 50 files.
- `gzip -dc ... || : >"${f}.txt"` and `sc_experiment_jhist_events ... || true` drop the file silently.
- The size and count skips go only to sc_warn on the terminal. None of them reaches collectionErrors or run-record.json, and `mapreduceJobHistoryFiles` still counts a file whose decompression failed.
- job-counters.json can then show `available: true` with missing jobs, or "no MapReduce job history events were found", under status SUCCEEDED with a PASS line that does not mention collection errors. This contradicts "never silently dropped".
- Fix: add each of these cases to collectionErrors, and include the collectionErrors count in the result line.
- Owner: infra-engineer.

6. minor | infra/terraform/tests/scaling_alarms_experiment.tftest.hcl:216-219, :65-67 and :44-46 | The checks are vacuous because the mocked data source gives every aws_iam_policy_document the same `json`, and every aws_lb_target_group the same `arn_suffix`.
- The "experiment scope" assertion would still pass if experiment_operator's trust used any other policy document. The MFA condition itself is never asserted.
- The resource_label assertion (:129) and the latency-alarm dimension assertion (:159-160) would pass with another service's target group.
- Fix: assert on data.aws_iam_policy_document.deployer_trust.statement (MFA condition, principals) and on the role's reference, and give each target group a distinct mock arn_suffix (override_resource per key).
- Owner: infra-engineer.

7. minor | infra/terraform/environments/course.tfvars:37-38 | A reader follows the comment "Turning Neptune off again destroys the cluster (after a final snapshot)".
- With cleanup_mode false, deletion protection is on (neptune.tf:80). A plan that only sets enable_neptune = false deletes the instance and then fails on the cluster, as the author's own README section "Turning Neptune off later" says.
- The tfvars comment contradicts the README and could lead to a half-destroyed, still-billed cluster.
- Owner: infra-engineer.

ASSUMPTIONS:
- The AAS semantics behind finding 1 come from the AWS documentation that autoscaling.tf itself quotes (scale-in only when all scale-in-enabled policies are ready) and from CloudWatch's documented per-minute re-invocation for Auto Scaling actions. I did not observe them in this account.
- RegisterScalableTarget moving an ACTIVE service's capacity into [min, max] is accepted as cited by the author; I did not verify it.
- That EMR archives *.jhist under logs/emr/<cluster>/ remains UNVERIFIED, as the author states.

RISKS:
- Cycle 2 race: deploy.sh:340 may run `ecs wait services-stable` on graph-api before Application Auto Scaling has raised its desired count from 0. The waiter succeeds trivially, and smoke-test R4 can then see desired 1 with running 0 and roll back. Re-check this in the cycle 2 review.
- experiment_operator max_session_duration is 3600 (iam.tf, role definition) while maxDurationMinutes allows up to 720. A D run with a 20-minute tail, or a long F run, can outlive the MFA session before the final GetMetricData, which ends the run as FAILED. Neither README mentions this.
- The budget is projected to be exceeded within about 2 days, as the author reports.
- The real S3-backend plan is the only proof of "has moved to" with no ECS destroy.

MANUAL ACTION REQUIRED: none from the reviewer. The human should check finding 3 by hand in the S3-backend plan (query-worker 0→1 and the new scalable target) until plan.sh flags them.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: the orchestrator routes findings 1-7 to infra-engineer; re-review after the repair. Finding 1 (major) blocks approval.
