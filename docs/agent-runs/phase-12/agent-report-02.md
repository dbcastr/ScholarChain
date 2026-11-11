# Phase 12, agent report 02: infra-engineer (repair loop 01)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
I fixed findings 1-12 inside infra/** and scripts/** and checked the five UNVERIFIED items against AWS documentation. Three are confirmed and fixed. One was not confirmed, but I removed the overlap anyway. One was not confirmed and I left it unapplied, with the reason written in the code. Validation passes and both review plans ran. Nothing was applied or committed. I ran no gated script.

OWNER: infra-engineer
WORK ORDER: Phase 12, repair loop 01 (docs/agent-runs/phase-12/repair-01.md). Fix review-report-01 findings 1-12 and check the 5 UNVERIFIED items against the docs. The constraints in prompt.md are unchanged.

FILES CREATED: none in the repository. Scratch test files only: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5492ae19-ee34-48c2-bd54-a253ed505500/scratchpad/envtest/{fn.sh,t.sh,binding.sh}

FILES MODIFIED (all are untracked new files from this phase; no tracked file changed):
- /home/daniel/Projects/ScholarChain/infra/terraform/data_lake.tf
- /home/daniel/Projects/ScholarChain/infra/terraform/iam.tf
- /home/daniel/Projects/ScholarChain/infra/terraform/workflow.tf
- /home/daniel/Projects/ScholarChain/infra/terraform/outputs.tf
- /home/daniel/Projects/ScholarChain/infra/terraform/network.tf
- /home/daniel/Projects/ScholarChain/infra/terraform/emr.tf
- /home/daniel/Projects/ScholarChain/infra/terraform/variables.tf
- /home/daniel/Projects/ScholarChain/infra/terraform/locals.tf
- /home/daniel/Projects/ScholarChain/infra/terraform/observability.tf
- /home/daniel/Projects/ScholarChain/infra/terraform/ingress.tf
- /home/daniel/Projects/ScholarChain/infra/terraform/environments/course-all-toggles.tfvars
- /home/daniel/Projects/ScholarChain/infra/terraform/README.md
- /home/daniel/Projects/ScholarChain/infra/emr/steps/scholarchain-stage.sh
- /home/daniel/Projects/ScholarChain/scripts/lib/common.sh
- /home/daniel/Projects/ScholarChain/scripts/deploy.sh
- /home/daniel/Projects/ScholarChain/scripts/rollback.sh
- /home/daniel/Projects/ScholarChain/scripts/run-bounded-pipeline.sh
- /home/daniel/Projects/ScholarChain/scripts/smoke-test.sh
- /home/daniel/Projects/ScholarChain/scripts/cleanup.sh
- /home/daniel/Projects/ScholarChain/scripts/plan.sh (usage helper only)

COMMANDS RUN:
- Reads of the phase-12 evidence, all infra and script files, and the module code: QueryJobQueue.scala, SqsMessageQueue.scala, S3ObjectStore.scala, AwsRuntime.scala, Composition.scala, QueryWorker.scala, StableIds.scala.
- terraform fmt -recursive -check, then terraform validate (root and bootstrap).
- bash -n and shellcheck on the globs.
- checkov, run 3 times.
- scripts/plan.sh --help.
- scripts/plan.sh, run 3 times: defaults once, all-toggles twice. The second all-toggles run supersedes the first; see PLAN SUMMARY.
- Scratch tests: a copy of load_env_file, and sc_require_approved_commit against real repository history (read-only).
- Documentation: aws-docs search and read; aws-mcp search_documentation and read_documentation. No aws-mcp run_script calls this loop.
- Guard refusals (I did not retry variants; I switched to the Edit tool or Read, or dropped the cosmetic change):
  - two python heredocs whose text named gated scripts;
  - an `echo exit=$?` chain and an inline python whose text read as a dynamic command word;
  - an environment dump in a test;
  - an awk that named run-bounded-pipeline.sh;
  - a grep whose patterns contained AWS verbs.
  - Because of these refusals, one cosmetic dry-run printf in run-bounded-pipeline.sh was left unchanged.

TEST RESULTS:
- sbt check: not run. No Scala or build file changed, infra/** and scripts/** are outside the RELEVANT set of verify-tests-ran.sh, and the work order says not to start sbt otherwise.
- Env-file parser (a copy of the function from run-bounded-pipeline.sh):
  - The good file loads literally: a single-quoted `$(x)` value stays literal text.
  - All 6 hostile lines exit 2: `$(...)`, `"a$(...)"`, `OTHER=1`, an unquoted space, backticks, and an escaped quote.
  - The marker file that `$(touch ...)` would create was not created.
- sc_require_approved_commit (real history):
  - approved = HEAD with a tracked record under docs/agent-runs passes.
  - approved = HEAD~1 is refused with exit 21: the diff lists .claude/** etc., not only the record.
  - A record outside docs/agent-runs is refused with exit 21.
  - A malformed SHA is refused with exit 21.
  - A nonexistent commit is refused with exit 21.
  - Not exercised: the positive case where HEAD is C plus one commit that adds only the record. Agents cannot create commits.

VALIDATION RESULTS:
- terraform fmt -recursive -check: exit 0, no output.
- terraform validate:
  - root: "Success! The configuration is valid."
  - bootstrap/state-backend: "Success! The configuration is valid."
- bash -n: OK on all 9 files. These are scripts/{cleanup,deploy,plan,rollback,run-bounded-pipeline,smoke-test}.sh, scripts/lib/common.sh, infra/emr/bootstrap/install-scholarchain.sh and infra/emr/steps/scholarchain-stage.sh. All were checked through the globs, so the four gated scripts are now verified after their final edits.
- shellcheck 0.11.0, `-x -P SCRIPTDIR -S style scripts/*.sh scripts/lib/*.sh infra/emr/bootstrap/*.sh infra/emr/steps/*.sh`: exit 0, 0 findings.
- checkov 3.4.3, final run: passed 767, failed 0, skipped 28, parsing_errors 0, resource_count 251.
  - The intermediate run had 1 failure: CKV_AWS_300 on the logs lifecycle, after I first removed the duplicate abort. I fixed it by collapsing the lifecycle into one rule per bucket.
  - No new skips. The only skip text changed is the CKV2_AWS_28 rationale, which now cites the stricter CIDR validation.
- Secret scan by plan.sh: passed on both plans. The address is redacted, and no AKIA/ASIA pattern appears in plan.txt.

PLAN SUMMARY (scripts/plan.sh --local-backend --readonly-profile --review-placeholders, us-east-1, commit 26e878b with a dirty tree, so these are review plans only and deploy.sh refuses them):
- course defaults:
  - Plan: 255 to add, 0 to change, 0 to destroy; replace 0.
  - Stateful deletions or replacements: 0. High-cost creations: 0.
  - IAM changes: 32. These are 15 roles (new: service_rollback_states), 15 inline policies, 1 managed-policy attachment (AmazonEMRServicePolicy_v2) and 1 instance profile.
  - Checksum: sha256:0500f82169d1a82b3e87c51ce0c315605d5f7e2554701b0b1267196950b6cca2
  - Directory: infra/terraform/.terraform/plans/course/20261109T053217Z-defaults
  - Change from 252, net +3:
    - +5 resources: aws_sfn_state_machine.service_rollback, aws_cloudwatch_log_group.service_rollback, aws_iam_role.service_rollback_states, aws_iam_role_policy.service_rollback_states, aws_vpc_security_group_egress_rule.neptune_s3_gateway.
    - -2 alarms: aws_cloudwatch_metric_alarm.api_5xx and startup_failures now exist only with enable_services.
- all toggles on (review only):
  - Plan: 313 to add, 0 to change, 0 to destroy; replace 0.
  - Stateful deletions or replacements: 0. IAM changes: 32.
  - High-cost creations: 21, the same as before: 6 ECS services at 1 task, aws_emr_cluster.standing[0], aws_lb.api[0], aws_nat_gateway.main[0], 1 Neptune instance and 11 interface endpoints.
  - Checksum: sha256:dbf07344bfcee6ce454b15c0bb794bde73c1026124d699bddedf4e9ff4eaa044
  - Directory: infra/terraform/.terraform/plans/course/20261109T053516Z-all-toggles
  - Change from 308: +5, the same new resources.
  - The plan shows the standing cluster's bootstrap args pinned to 02ce5bf... while image_tag is 26e878b..., so the cluster no longer follows the commit.
  - Ignore the earlier all-toggles plan 20261109T053423Z (sha256:582fafa0...). It was superseded only to change that placeholder.
- In the plan, ecs:UpdateService appears only in data.aws_iam_policy_document.service_rollback_states.
- Cost (estimates; README table updated):
  - course defaults: about USD 1.50-6.90/month.
    - CloudWatch alarms: up to 20 alarm metrics, USD 0-2.00.
    - Dashboard: USD 0-3.00 (UNVERIFIED).
  - The service alarms add 11 alarm metrics (about USD 1.10/month) only while enable_services is on.
  - Toggle hourly rates are unchanged. The rollback state machine has no idle cost.

PER-FINDING TABLE (finding | fix | file:line):
1. Encryption deny blocked header-less PUTs.
   - The deny now applies only when the header is present and is not aws:kms (`Null`=false AND `StringNotEquals`), and the wrong comment is corrected: infra/terraform/data_lake.tf:135.
   - Explicit `--sse aws:kms --sse-kms-key-id`:
     - pipeline uploads (run-bounded-pipeline.sh:228 key, plus the upload in upload());
     - EMR stage records (infra/emr/steps/scholarchain-stage.sh `record`, key from new pipeline.env var SCHOLARCHAIN_EMR_DATA_KMS_KEY_ARN, emr.tf pipeline_env);
     - new output data_kms_key_arn: outputs.tf:90.
2. The approval binding was impossible to satisfy.
   - New sc_require_approved_commit: scripts/lib/common.sh:147. Approved SHA = the plan metadata's git_sha. HEAD must equal it or descend from it. `git diff --name-only C HEAD` must list only the record, which must be committed, unmodified, and under docs/agent-runs/. Anything else fails with exit 21.
   - sc_require_tracked_file now resolves repo-relative paths: common.sh:114.
   - deploy.sh: git_sha comes from the metadata (deploy.sh:95-97); the record's git_sha must equal the plan's (:111); the binding check is at :115; the image tag and local image name use the approved SHA.
   - run-bounded-pipeline.sh: the code version is the record's git_sha, plus the binding check (:193).
   - The exact human flow (commit code, then plan, then commit the record, then deploy) is in infra/terraform/README.md, "Human approval flow for a deployment (exact order)", and in the usage text of both scripts.
3. SQS IAM did not match the code.
   - Grants are now per action and per queue: task_role_specs sqs_send/sqs_receive/sqs_attrs (iam.tf:124, :174) and statements at iam.tf:262/271/280.
   - query-api: SendMessage(job queue); GetQueueAttributes(job queue and DLQ).
   - query-worker: SendMessage, ReceiveMessage, DeleteMessage and GetQueueAttributes on the job queue and the DLQ.
   - Each grant was re-derived from QueryJobQueue enqueue, receive, receiveDeadLetters, ack, ackDeadLetter, deadLetter and verify, and from the callers Composition.queryApi (readiness verify), AwsRuntime.worker (verify) and QueryWorker. SendMessageBatch is authorized as sqs:SendMessage; DeleteMessageBatch as sqs:DeleteMessage.
4. Smoke-test probe ID broke the JobId grammar.
   - probe_id is now `job-smoke-<epoch>`, with a regex self-check against `job-[0-9A-Za-z][0-9A-Za-z-]{0,63}`: scripts/smoke-test.sh:194.
   - New S6 check: the rollback state machine is ACTIVE.
5. Rollback authorization was not a real gate.
   - SCHOLARCHAIN_ROLLBACK_APPROVAL is removed.
   - --from-deploy now requires all of the following: deployment.json next to the state file with the same deploymentId; result VERIFICATION_FAILED (deploy.sh writes this just before calling, deploy.sh:250); a 40-hex gitSha; a record under 2 hours old; and, checked live against ECS, every service not already on its target running an image tagged with that gitSha (rollback.sh:143).
   - A manual rollback requires a committed --approval-record bound to sha256(state file), deploymentId, account, Region and environment.
   - Location: scripts/rollback.sh, usage header and authorization block.
6. A failure to read outputs became a silent first deployment.
   - A terraform output failure now exits 30.
   - Empty outputs are accepted only if the approved plan only creates resources.
   - Non-empty outputs must contain the cluster, services, image_tag, ECR URL and rollback state machine outputs.
   - Location: scripts/deploy.sh:145-164.
7. The standing EMR cluster was replaced at every commit.
   - The bootstrap args now use the new var.emr_standing_code_version, not image_tag (emr.tf:154-158). The variable is defined at variables.tf:379 with a 40-hex validation, and a toggle guard requires it when enable_emr is on (locals.tf:259).
   - The replacement is documented in code (emr.tf:92 "REPLACEMENT") and in README "Standing EMR cluster replacement".
   - The all-toggles placeholder is 02ce5bf...
8. release_deployer could scale services past the bounds.
   - ecs:UpdateService is removed from release_deployer. The docs show UpdateService has no desiredCount condition key; it supports only ecs:cluster, ecs:task-definition and similar keys.
   - Rollback now starts the new `<prefix>-service-rollback` state machine (workflow.tf:374). Its only task is aws-sdk:ecs:updateService with Cluster fixed and Service and TaskDefinition taken from the input. No other field can be set.
   - Its role (iam.tf:1027) allows UpdateService only on this cluster's services, with ArnEquals ecs:cluster and ArnLike ecs:task-definition = this stack's families.
   - release_deployer now has StartExecution, DescribeExecution and GetExecutionHistory on that state machine only, plus kms via states (iam.tf:895).
   - rollback.sh drives it.
9. EMR control-plane grants were too broad.
   - PutManagedScalingPolicy and PutAutoTerminationPolicy now require aws:ResourceTag/Project: iam.tf:708.
   - PassRole is split, with iam:PassedToService elasticmapreduce.amazonaws.com* for the service role and ec2.amazonaws.com* for the instance role: iam.tf:721, :732.
   - Also added: a tag condition on pipeline_operator ObserveClusters (iam.tf:963).
10. The env file was sourced and could run commands.
   - It is now parsed: load_env_file at scripts/run-bounded-pipeline.sh:56, replacing `source`.
   - Accepted forms: `SCHOLARCHAIN_*=` with a single-quoted literal, a double-quoted value without $, backtick or backslash, or bare [A-Za-z0-9_./:@%+,=-] text. Values are exported literally; any other line exits 2.
11. Cleanup inventory and X2 plan.
   - T4 now uses list-object-versions and reports current objects, all versions with bytes, and delete markers: cleanup.sh:121.
   - New repeatable --var-file option (cleanup.sh:57), passed to the X2 and X3 plans.
   - New X2 gate (cleanup.sh:178): if the cleanup-mode plan contains any delete or replace, it exits 80 and applies nothing, listing the addresses.
12. Unbounded capacity variables and a bypassable CIDR check.
   - Validation added:
     - max_tasks_per_service: integer 1-4 (variables.tf:421);
     - service_cpu: one of 256, 512 or 1024 (:432);
     - service_memory: 512-4096 MiB in steps of 512 (:450);
     - DynamoDB maxima: integers 1-1000 (:277, :288).
   - ingress_allowed_cidrs (:221): at most 8 canonical IPv4 blocks, each /16 or narrower, so 0.0.0.0/1 plus 128.0.0.0/1 is rejected. The CKV2_AWS_28 rationale is updated (ingress.tf:11), as is the network.tf comment.
- Extra, not a finding: every script's usage() now uses sc_usage (common.sh:31), which prints the header up to `set -euo pipefail` instead of a fixed, stale line range.

UNVERIFIED-ITEM CONCLUSIONS:
1. Logs-bucket lifecycle overlap. NOT confirmed as an apply error.
   - The S3 docs show overlapping filters, even with the same action type (Example 3), are accepted and resolved: https://docs.aws.amazon.com/AmazonS3/latest/userguide/lifecycle-conflicts.html
   - I removed the overlap anyway, at no cost: there is now one rule per bucket with abort, noncurrent expiry, and expiry for the logs bucket (data_lake.tf:86). checkov CKV_AWS_300 passes.
2. Neptune security-group egress. CONFIRMED.
   - The Neptune loader reads through the S3 gateway endpoint in the cluster's VPC: https://docs.aws.amazon.com/neptune/latest/userguide/bulk-load-data.html
   - Instances that use a gateway endpoint need security-group egress to the service prefix list: https://docs.aws.amazon.com/vpc/latest/privatelink/gateway-endpoints.html (section "Security").
   - Fix: egress TCP 443 to the S3 prefix list on the Neptune security group (network.tf:391).
   - The Neptune docs do not mention security groups explicitly, so this conclusion combines the two pages.
3. EMR local-disk encryption vs kms:ViaService. CONFIRMED.
   - Each node calls KMS directly: GenerateDataKey at launch and Decrypt on reboot. Source: https://docs.aws.amazon.com/kms/latest/developerguide/services-emr.html (section "Encrypting data on the storage volumes of cluster nodes").
   - Fix: a LocalDiskEncryptionKey statement with kms:GenerateDataKey and kms:Decrypt on the data key, without ViaService (iam.tf:631).
4. Confused-deputy condition on the rds.amazonaws.com loader trust. NOT confirmed for Neptune, so NOT applied.
   - The Neptune loader docs show the trust with no conditions: https://docs.aws.amazon.com/neptune/latest/userguide/bulk-load-tutorial-IAM-CreateRole.html
   - The RDS confused-deputy page covers RDS features, not the Neptune loader: https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/cross-service-confused-deputy-prevention.html
   - A condition on a key the service does not send would deny every load (LOAD_FAILED).
   - Mitigation: only a cluster the role is attached to can use it, and attaching requires iam:PassRole in this account. The rationale is in iam.tf above neptune_trust (iam.tf:431).
5. CloudWatch alarm-metric cost. CONFIRMED billing model.
   - Metric-math alarms are billed per metric in the expression; Metrics Insights alarms per metric analyzed: https://docs.aws.amazon.com/AmazonCloudWatch/latest/monitoring/cloudwatch_billing.html
   - Fix:
     - the README cost table is corrected;
     - the observability.tf header now counts alarm metrics;
     - the two service alarms are gated on enable_services (observability.tf:286, :323).
   - The defaults now have at most 20 alarm metrics. The USD 0.10 per alarm metric-month rate is still an UNVERIFIED list price.

REQUIRED ENVIRONMENT VARIABLES (names only):
- TF_VAR_budget_notification_email
- SCHOLARCHAIN_AWS_READONLY_PROFILE (plan.sh --readonly-profile)
- AWS_PROFILE (deployment principal)
- AWS_REGION
- TF_PLUGIN_CACHE_DIR (optional)
- SCHOLARCHAIN_SMOKE_API_KEY (optional; sent on stdin, never printed)
- Removed: SCHOLARCHAIN_ROLLBACK_APPROVAL.
- New non-secret value in the Terraform-generated pipeline.env: SCHOLARCHAIN_EMR_DATA_KMS_KEY_ARN.

HUMAN APPROVAL POINTS:
1. Deployment, in this order:
   - commit the code (C);
   - run `sbt dockerLocal` (and `sbt packageJobs`) at C;
   - run `scripts/plan.sh --env course` at C with a clean tree and the S3 backend;
   - write docs/agent-runs/phase-NN/plan-approval.md (environment, region, account_id, git_sha = C, plan_sha256, cost_bound_usd, approved_by) and commit only that file (A);
   - deploy-engineer runs deploy.sh at A.
   - Any other drift refuses.
2. Pipeline run: the same flow, with pipeline_run_approved: true. The run's code version is C.
3. Manual rollback: a committed record with rollback_deployment_id and rollback_state_sha256 (sha256 of pre-deploy-state.json), plus environment, region, account_id and approved_by.
4. Review all 32 IAM resources. New: the service-rollback-states role and policy. Changed: task-role SQS grants, the EMR instance KMS statement, EMR tag and PassedToService conditions, and release_deployer (no UpdateService; rollback via the state machine).
5. Changing emr_standing_code_version replaces the standing cluster. It is reviewed as a stateful replacement.
6. Cleanup: the human runs it, passing the deployment's extra var files with --var-file.
7. Unchanged from report 01: set allowed_account_ids, approve toggles as expensive scale changes, and run cleanup yourself.

ASSUMPTIONS:
1. When RunJobFlow implicitly authorizes PutManagedScalingPolicy and PutAutoTerminationPolicy, the new cluster's tags are already in the aws:ResourceTag context, because tags are applied at creation (UNVERIFIED). If not, RunJobFlow fails at the first pipeline run, before a cluster exists. The fix would then be to drop that one condition.
2. UpdateService through the Step Functions SDK integration needs no iam:PassRole for the task roles (UNVERIFIED). If ECS checks it, the rollback execution fails visibly, and a scoped PassRole with PassedToService ecs-tasks.amazonaws.com is the fix.
3. The previous report's assumptions still hold. Deferred BLOCKED-ON items 1-5 stay deferred and nothing changed in them, with one note on item 5: the glob form of bash -n and shellcheck passes the guard, so the four gated scripts are now verified.

RISKS:
- Only the refusal cases and the HEAD = C case of the commit binding were exercised. The C-plus-record descendant case is reasoned, not run, because agents cannot commit. Code review should check common.sh:147.
- deploy.sh refuses a prior state that lacks the service_rollback_state_machine_arn output. No stack is applied yet, so this only fails closed.
- Rollback leaves Terraform state out of date until a reviewed re-plan (unchanged).
- The CIDR floor of /16 may be too narrow for some client networks. Widening it is a reviewed variables.tf change.

MANUAL ACTION REQUIRED: none beyond the human approval points and the manual actions listed in report 01 (state bucket, allowed_account_ids, secret value, Bedrock access, ACM certificate and CIDRs).

BLOCKED-ON OWNER: none for this repair. Deferred items 1-5 from report 01 are unchanged and not re-raised.
BLOCKED-ON EVIDENCE: none.

NEXT GATE: code review of the infrastructure diff and human sign-off of the plan; no apply.
```
