# Phase 15 agent report 04: infra-engineer, repair 01 (review-report-01 findings plus additions)

Archived by the orchestrator on 2026-11-19, verbatim from the agent's final report.

STATUS: COMPLETE. All seven review findings, reviewer risks R-a and R-b, and both coordinator additions are fixed. The major finding (query-api flapping between 1 and 2 tasks) is fixed and pinned by tests. One gate of `./scripts/check.sh` fails, G3, because of a file outside my territory (details below). G6 now passes. Nothing was applied or deployed, and no S3-backend plan was run.

OWNER: infra-engineer

WORK ORDER: Phase 15 repair 01, review-report-01 findings 1-7 plus R-a and R-b, on the WO-01/WO-02 change set. Two additions from the coordinator: (a) the dead-letter-queue claim and the D-scaling timing, from agent-report-03; (b) R5 from agent-report-05, the abstained flag per request plus the optional quota read.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/scripts/lib/plan-summary.jq
- /home/daniel/Projects/ScholarChain/scripts/tests/test-plan-summary.sh
- /home/daniel/Projects/ScholarChain/infra/terraform/autoscaling.tf (rewritten; untracked since WO-02)
- /home/daniel/Projects/ScholarChain/infra/terraform/tests/scaling_alarms_experiment.tftest.hcl (rewritten)
- /home/daniel/Projects/ScholarChain/scripts/tests/test-terraform-scaling.sh (rewritten)

FILES MODIFIED (this repair):
- /home/daniel/Projects/ScholarChain/infra/terraform/outputs.tf
- /home/daniel/Projects/ScholarChain/infra/terraform/variables.tf
- /home/daniel/Projects/ScholarChain/infra/terraform/iam.tf
- /home/daniel/Projects/ScholarChain/infra/terraform/locals.tf
- /home/daniel/Projects/ScholarChain/infra/terraform/compute.tf
- /home/daniel/Projects/ScholarChain/infra/terraform/environments/course.tfvars
- /home/daniel/Projects/ScholarChain/infra/terraform/README.md
- /home/daniel/Projects/ScholarChain/scripts/plan.sh
- /home/daniel/Projects/ScholarChain/scripts/deploy.sh
- /home/daniel/Projects/ScholarChain/scripts/run-experiment.sh
- /home/daniel/Projects/ScholarChain/scripts/lib/experiment.sh
- /home/daniel/Projects/ScholarChain/scripts/tests/test-experiment-lib.sh
- /home/daniel/Projects/ScholarChain/scripts/README.md
- I did not touch experiments/**.

WHAT CHANGED, BY FINDING:

1. Finding 1 (major, flapping)
   - Root cause: the CPU policy was the only policy allowed to scale in, so idle CPU during I/O-bound load removed the second task again.
   - The request policy now tracks the metric math `FILL(requests, 0)` over AWS/ApplicationELB RequestCountPerTarget (Sum, per minute) of the service's own target group, target 10, with scale-in enabled.
   - The CPU policy keeps scale-in enabled, so a scale-in now needs both policies ready.
   - Why this stops the flapping, per the docs: Application Auto Scaling "will scale in only if all of the target tracking policies (with the scale-in portion enabled) are ready to scale in", and with several policies it scales to "the policy that provides the largest capacity". Target tracking also "won't scale-in if ... removing a minimum unit of capacity would likely bring the metric back above the target value". So while total load stays above 10 requests per minute, there is no scale-in whatever the CPU does. Once the load ends, FILL gives 0 and the service scales in.
   - Docs relied on:
     - https://docs.aws.amazon.com/autoscaling/application/userguide/target-tracking-scaling-policy-overview.html
     - https://docs.aws.amazon.com/AmazonECS/latest/developerguide/service-autoscaling-targettracking.html
     - https://docs.aws.amazon.com/autoscaling/application/userguide/application-auto-scaling-target-tracking-metric-math.html
     - FILL(m1,0) for "use a value of 0 when no metric is reported": https://docs.aws.amazon.com/comprehend/latest/dg/targettracking.html
   - Observed with read-only GetMetricData on 2026-11-19 (6 hours, 1-minute periods):
     - The ALB publishes RequestCountPerTarget = 0 every minute for target groups with healthy targets, and nothing for graph-api's empty group.
     - FILL returned 360 zeros for both.
     - So the earlier premise, "no datapoint without requests", was wrong.
   - tftest `scaling no-flap` assertions pin the configuration: both policies have scale-in enabled, the metric uses FILL on the service's own target group, and only target-tracking policies exist.
   - Mutations that must fail the test, and do: request policy scale-in disabled again, FILL removed, another service's target group.
   - README "G2, ECS autoscaling" now explains the timing and the D-scaling load (below).
2. Finding 2: every scaled service now has a scalable target.
   - Count above 0 with ingress: bounds 1..2.
   - Count 0: min = max = 0, which holds the service at 0 tasks. This is the documented way to take a target to zero (https://docs.aws.amazon.com/autoscaling/application/userguide/application-auto-scaling-tutorial.html; RegisterScalableTarget API reference).
   - No ingress: min = max = count, and no policy.
   - Setting a scaled service back to 0 now stops its tasks. Cycle 2 just changes graph-api's count from 0 to 1, which raises the bounds to 1..2.
3. Finding 3: plan.sh's summary program moved to scripts/lib/plan-summary.jq.
   - It adds `high_cost_capacity_increases`: an ECS desired_count raised on update, or a scalable target's max_capacity raised on create or update.
   - The printed summary shows them. test-plan-summary.sh covers it (10 passed).
4. Finding 4: the Hadoop counters now use the real counter names.
   - Policy hadoop-stage-output-counters-v1 per stage: normalize `<dataset>.ACCEPTED`, identifiers GROUPS, teams EMITTED_PAIR, blocking CANDIDATE_DRAFTS, candidates `<kind>.MATCH_CANDIDATES`. Each stage also gets inputRecords and rejectedRecords.
   - An empty or unknown stage gets null, never an invented 0.
   - The test fixture now uses only real counter names. The test also checks that the Hadoop source defines each named counter and that no OUTPUT_RECORDS counter exists.
5. Finding 5: no job-history file is dropped silently any more.
   - Each case is a collectionErrors entry: over the size bound, over the count bound (with the number skipped), a failed get, a failed decompress, a failed parse, no job-level event, or a failed listing.
   - mapreduceJobHistoryFiles counts only the files whose events were kept. A new mapreduceJobHistoryFilesAttempted field counts every file read.
   - The PASS line now prints `collectionErrors=<n>`, plus a warning when n > 0. Static self-test checks cover this.
6. Finding 6: the test assertions are no longer vacuous.
   - Each API target group gets a distinct mocked suffix.
   - The deployer trust gets a distinct mocked JSON.
   - Its statement is asserted: only sts:AssumeRole, by the deployer principals, with aws:MultiFactorAuthPresent = true. The "other-trust" mutation fails the test.
7. Finding 7: the course.tfvars comment now says not to set enable_neptune = false alone. It points to cleanup.sh or a reviewed change that lifts Neptune's deletion protection.

R-a (session length):
- experiment_operator max_session_duration is now 7200 s.
- The manifest schema bound maxDurationMinutes drops from 1..720 to 1..100. That leaves 20 minutes for the gates, the final export and the record.
- Role chaining caps any session at 1 hour (https://docs.aws.amazon.com/IAM/latest/UserGuide/id_roles_use_switch-role-console.html). With an SSO source profile you get 1 hour, which covers the current manifests (at most 45 minutes) if you assume the role right before the run. README section "Experiment-operator session".

R-b (cycle-2 race, fixed now): before `services-stable`, deploy.sh now waits until ECS reports a desired count above 0, retrying a read-only describe at most 30 times, 10 s apart. Without this, the wait succeeds at once on desired 0. A static check of the order is in test-terraform-scaling T1.

Addition (a), dead-letter queue: I checked the code (read-only) and agent-report-03 is right; agent-report-02's claim was wrong.
- QueryJobQueue.scala:182-205 copies a malformed body to the dead-letter queue and deletes it.
- QueryWorker.run (lines 458-495) drains the dead-letter queue after every poll, recording and deleting malformed dead letters.
- So the dead-letter queue empties within seconds. The dlq_not_empty alarm (Maximum over 300 s, 1 of 1) may fire for one period or not at all, and goes back to OK without a purge.
- The README Experiment F paragraph now documents both triggers correctly. The wrong text was only in agent-report-02 (the coordinator archive), not in any repository file.

Addition (a), expected timing for d-query-scaling under the fixed policy (5 clients, about 19 requests per minute for about 6.3 minutes, then a 25-minute tail):
- Managed-alarm datapoints are UNVERIFIED: I assumed 3 of 3 for the high alarm and 15 of 15 for the low one. Check them after the apply with `aws cloudwatch describe-alarms --alarm-name-prefix TargetTracking-service/scholarchain-course-cluster/query-api`.
- Desired count 2 at t ≈ 3-5 min.
- Second task healthy at t ≈ 5-7 min, about when the load ends. So it may serve little traffic; at least 10 minutes of load would let both tasks serve.
- No scale-in during the load: at 2 tasks each serves 9.5 per minute, and removing one would give 19 > 10.
- Desired count 1 at t ≈ 22-24 min; running count 1 at t ≈ 24-26 min.
- The tail ends at t ≈ 31.3 min, which leaves about 5-7 minutes of margin.

Addition (b), R5 (abstentions in requests.csv):
- requests.csv gets two columns appended, after the unchanged nine: `abstained,abstention_code`.
- Values come from `sc_experiment_answer_outcome`, which prints fixed tokens only:
  - `false,` for an answer;
  - `true,<CODE>`, where CODE is one of the 14 abstention-reason-v1 codes taken from "failed closed (CODE)" in the summary (for example MODEL_TRANSIENT), or DEADLINE_EXCEEDED or NO_EVIDENCE matched from the summary text, otherwise UNKNOWN;
  - `,` for an error or a body that is not JSON.
- No summary text is ever written. The response carries no structured code, so the summary-derived code is best-effort; the audited code is in the explain record of the queryId on the same line.
- New field runIds.requestOutcomes: {requests, http200, answered, abstained, abstentionCodes}.
- The raw secret scan still covers the file (tested).
- Optional quota read, added:
  - New variable experiment_bedrock_quota_codes (default ["L-CCA5DF70"]) and a matching output.
  - New IAM statement ReadModelQuotas: servicequotas:GetServiceQuota only on arn:aws:servicequotas:<region>:<account>:bedrock/<code>.
  - query-load does a soft read into bedrock-quotas.json and resourceLimits.bedrockQuotas.
  - IMPORTANT: a read-only GetServiceQuota call shows L-CCA5DF70 ("Cross-region model inference requests per minute for Anthropic Claude Haiku 4.5") is applied at **10** in this account. d-query-scaling's 19 or more per minute will be throttled, giving MODEL_TRANSIENT abstentions at HTTP 200. The request-count scale-out still happens, but latency and success figures will be dominated by throttling. This answers agent-report-03 R3.

COMMANDS RUN (all non-mutating):
- terraform fmt -check -recursive, terraform validate, terraform providers schema -json (a local read)
- scripts/plan.sh --env course --local-backend --readonly-profile --review-placeholders, final run plus earlier runs
- scripts/plan.sh ... --all-toggles, run before the quota change only
- checkov -d infra/terraform, several times
- bash -n and shellcheck -x -P SCRIPTDIR -S style on every changed script
- The changed self-tests, and ./scripts/check.sh (two runs on intermediate trees, one final)
- aws-mcp reads: elbv2 DescribeTargetGroups and DescribeLoadBalancers, cloudwatch GetMetricData, service-quotas GetServiceQuota
- Documentation reads as cited above
- Several of my commands were refused by the guard (a pipe or heredoc next to a gated script name, `$` inside sed or grep patterns, a heredoc mentioning the agent-runs path). I switched to the Read and Edit tools and did not retry variants.
- An attempt to stop a check run that was going stale was denied by auto mode; I let it finish and re-ran.

TEST RESULTS (final check: target/check/20261119T210352Z-f8471f068571):
- Gates:
  - G1 PASS 10s
  - G2 PASS 82s
  - G3 FAIL 0s: "JSON FAIL experiments/example-query-load/manifest.json"
  - G4 PASS 0s
  - G5 PASS 661s sbt check ("[success] Total time: 631 s")
  - G6 PASS 40s ("validate-datasets: OK"; the earlier PyYAML failure no longer occurs)
  - G7 PASS 0s
  - G8 PASS 15s
  - G9 PASS 410s ("==> [script-tests] RESULT PASS 21 test files")
  - G10 PASS 0s
  - G11 PASS 7s
- Final line: "==> [check] RESULT FAIL 1 gate(s) failed".
- Why G3 fails: git status shows ` D experiments/example-query-load/manifest.json`. It is a tracked file deleted in the working tree by someone else, in experiment-engineer's territory (agent-report-03 asked the human to decide on deleting it). I did not cause or touch it. Committing or reverting the deletion clears G3.
- Self-tests:
  - test-experiment-lib: 146 passed, 0 failed
  - test-metrics-lib: 23 passed, 0 failed
  - test-plan-summary: 10 passed, 0 failed
  - test-terraform-scaling: 14 passed, 0 failed, including "Success! 6 passed, 0 failed." and all 6 mutations failing the test as intended
- All 9 current experiment manifests are valid under the new schema (checked with the library function, not the runner). None became invalid.

VALIDATION RESULTS:
- fmt: exit 0
- validate: "Success! The configuration is valid."
- bash -n: clean
- shellcheck: clean
- checkov: "Passed checks: 809, Failed checks: 0, Skipped checks: 29". An intermediate parse error in the tftest was removed.

PLAN SUMMARY (local-backend review plan against empty state, so not deployable):
- Defaults (final tree): add=341 change=0 destroy=0 replace=0.
  - Stateful actions 44, all creates. Stateful deletions or replacements 0.
  - IAM resource changes 34, all creates.
  - High-cost creations 8: the NAT gateway, the ALB, the Neptune instance, and five services at 1.
  - High-cost capacity increases 1: aws_appautoscaling_target.service["query-api"] max_capacity none -> 2.
  - PLAN CHECKSUM sha256:2b415c267fee8c7f81beb1db768dfb0e26a69ee6daaaed913cb5695d947c7013, directory infra/terraform/.terraform/plans/course/20261119T210321Z-defaults.
  - Versus agent-report-02 (add=340): +1 is graph-api's 0/0 target. The experiment_operator policy gains ReadModelQuotas; max_session_duration is 7200.
- All-toggles (run before the quota change, so stale): add=356, 0 stateful deletions or replacements, IAM 34, high-cost 21, 2 capacity increases; sha256:c598fc8e5190a4f150f02ce7477719ccb25a516a83a5890364139d2cd157a9e9.
- Expected against deploy 14 (the S3-backend plan is authoritative): in addition to agent-report-02's delta, two new scalable targets (query-api 1/2, graph-api 0/0) and four managed alarms. plan.sh should now flag query-worker desired_count 0 -> 1 and query-api max_capacity -> 2 as capacity increases.
- IAM delta of this repair: experiment_operator max session 3600 -> 7200 s, and + servicequotas:GetServiceQuota on bedrock/L-CCA5DF70 only.

SCHEMA AND RUNNER CHANGES THE MANIFESTS AND derive.py DEPEND ON (for experiment-engineer):
- maxDurationMinutes bound 1..720 -> 1..100. No manifest becomes invalid.
- requests.csv: columns 10 and 11 appended (`abstained`, `abstention_code`); columns 1-9 unchanged. derive.py should split ok counts and latencies by `abstained`.
- New run-record fields:
  - runIds.requestOutcomes
  - resourceLimits.bedrockQuotas plus a new raw file, bedrock-quotas.json
  - runIds.mapreduceJobHistoryFilesAttempted (mapreduceJobHistoryFiles now counts kept files only)
  - in job-counters.json: hadoop.outputCounterPolicy and per-stage rejectedRecords and outputCounter; outputRecords keeps its name with the corrected meaning
  - the PASS line ends with `collectionErrors=<n>`
- service_autoscaling output: entries for graph-api (0/0) are now present. New fields follows_load and request_metric; cpu_target and the cooldowns are null when the service does not follow the load.

REQUIRED ENVIRONMENT VARIABLES (names only): AWS_PROFILE, TF_VAR_budget_notification_email, TF_VAR_ingress_allowed_cidrs, SCHOLARCHAIN_SMOKE_API_KEY, optional SCHOLARCHAIN_API_BASE_URL; for experiments SCHOLARCHAIN_EXPERIMENT_API_KEY and SCHOLARCHAIN_API_BASE_URL.

HUMAN APPROVAL POINTS:
- Everything from agent-report-02, plus:
- The experiment-operator session raised to 7200 s.
- The new quota read grant.
- The Bedrock quota of 10 per minute against D's design. A quota increase is your decision and happens outside Terraform.
- In the S3-backend plan: "has moved to" for both scaled services, the two new targets, and the capacity-increase lines.

ASSUMPTIONS:
- Managed-alarm datapoint counts (3/3 high, 15/15 low) are UNVERIFIED. Verify with describe-alarms after the apply.
- MaxCapacity 0 on an ECS target relies on the documented 0/0 scheduled-action example; I did not observe it in this account.
- Abstention codes taken from the summary text depend on rag wording; anything unmatched becomes UNKNOWN.

RISKS:
- Bedrock throttling (quota 10 per minute) will dominate D's results.
- In d-query-scaling the second task may come up only as the load ends.
- The budget risk from agent-report-02 remains.

MANUAL ACTION REQUIRED:
- Experiment-operator AWS CLI profile: role_arn = output experiment_operator_role_arn, mfa_serial, `duration_seconds = 7200`, region us-east-1. The full 2 hours need a source profile with IAM-user credentials; an SSO source gets 1 hour.
- Resolve the deletion of experiments/example-query-load/manifest.json so G3 passes.
- After the apply, run the read-only describe-alarms check before D.
- Optionally request a Bedrock quota increase for L-CCA5DF70.

BLOCKED-ON OWNER: none. G3 is for experiment-engineer or the human: decide on the deleted manifest.

BLOCKED-ON EVIDENCE: target/check/20261119T210352Z-f8471f068571/check.log line 61, "JSON FAIL experiments/example-query-load/manifest.json"; git status shows " D experiments/example-query-load/manifest.json".

NEXT GATE: code-reviewer re-review (review-report-02), then human sign-off of the S3-backend plan and its cost. No apply.
