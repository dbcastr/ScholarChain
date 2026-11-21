# Phase 15 review report 02: code-reviewer re-review of repair 01, and first review of experiments/**

Archived by the orchestrator on 2026-11-19, verbatim from the reviewer's final report.

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 15 review 02 (read-only). Scope 1: re-review of infra-engineer's repair 01 (the uncommitted infra/** and scripts/** diff, including the untracked autoscaling.tf, scaling_alarms_experiment.tftest.hcl, test-terraform-scaling.sh, plan-summary.jq and test-plan-summary.sh) against review-report-01 findings 1-7 and R-a/R-b, checking agent-report-04's claims against the files. Scope 2: first review of experiment-engineer's experiments/** (agent-reports 01, 03, 05, 06), including the deletion of experiments/example-query-load/manifest.json.
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN (all read-only):
- git diff --stat HEAD; git diff HEAD on deploy.sh, plan.sh, run-experiment.sh, lib/experiment.sh, lib/metrics.sh, iam.tf, variables.tf, outputs.tf, locals.tf, course.tfvars, the tftest and harness files; git show HEAD of the deleted manifest; git ls-files; git status --porcelain --ignored experiments
- Read: autoscaling.tf, the tftest, test-terraform-scaling.sh, plan-summary.jq, test-plan-summary.sh, deploy.sh 200-402, run-experiment.sh 200-330 / 544-593 / 690-845, lib/experiment.sh 40-180, lib/metrics.sh, derive.py (all), test_derive.py (most), experiments/README.md, review-report-01, repair-01, agent-report-04 and -06
- grep/sed/jq on: guard check_aws_segment and AWS_DESTRUCTIVE, check.sh json_parse, common.sh sc_retry, smoke-test.sh R4/H3, Hadoop counter names, CollaborationWorkflow abstention strings, maxConcurrentLlmCalls usage, the course config, the referenced pipeline manifests and outputs files, every manifest (notes length and forbidden characters), and the author's target/check/20261119T210352Z-f8471f068571 check.log and summary.json
- find -newermt: no infra/** or scripts/** file is newer than the check run (started 21:03:52Z). Only experiments/** files changed after it (step 1d).
- The guard refused two of my commands (a jq loop with `$f` as the command word, and a grep naming run-experiment.sh with a `max=` pattern). I did not retry variants; I used Read instead.

TEST RESULTS: not run (the reviewer is read-only). Cited from the evidence:
- check.log: G1, G2 and G4-G11 PASS. G5 "[success] Total time: 631 s"; G6 "validate-datasets: OK"; G9 "RESULT PASS 21 test files". G3 FAIL at line 59, "JSON FAIL experiments/example-query-load/manifest.json". summary.json shows treeDirty true and gitSha f8471f0.
- Self-test counts are from agent-report-04, not re-observed: test-terraform-scaling 14/0 ("Success! 6 passed", all 6 mutations fail the test), test-plan-summary 10/0, test-experiment-lib 146/0, test-metrics-lib 23/0.
- test_derive.py 20/20 OK is cited from agent-report-06 only. No gate runs it (see RISKS).

VALIDATION RESULTS (scope 1, each prior finding checked in the code):
- Finding 1 (major), FIXED:
  - The request policy (autoscaling.tf:85-129) tracks `FILL(requests, 0)` over AWS/ApplicationELB RequestCountPerTarget (Sum) of `aws_lb_target_group.api[each.key]`, target 10, with disable_scale_in = false. The CPU policy (:131-151) also has disable_scale_in = false.
  - Both have scale-in enabled, so Application Auto Scaling needs both policies ready before it scales in.
  - During d-query-scaling's load (19 per minute in total), 2 tasks see 9.5 per target. That is above the low alarm's 90 % threshold (9), and removing a task would give 19 > 10. So there is no scale-in during the load, whatever the CPU does.
  - After the load, FILL gives 0 and both policies are ready.
  - Tftest assertions :221-229 and mutations a (scale-in off), b (no FILL) and c (another service's target group) each break the test as intended. Each mutation's check regex confirms it was applied.
- Finding 2, FIXED: scaled_target_bounds (:54-61) gives min = max = 0 at count 0, [1, 2] with ingress, and min = max = count without ingress. The 0/0 target, no-ingress, cycle-2 and back-to-0 runs assert it, and mutation d covers it.
- Finding 3, FIXED, and plan.sh behaviour is preserved:
  - plan-summary.jq keeps every earlier field with identical semantics (the stateful list, the iam_* fields, high_cost_creations and resource_types).
  - `index != null` is equivalent to the old truthiness test, because jq treats 0 as true.
  - The new high_cost_capacity_increases flags an ECS desired_count raised on update and a scalable target's max_capacity raised on create or update.
  - The printed line handles a before value of 0 correctly (`0 // "none"` prints 0).
  - The other consumers (check.sh, archive-evidence.sh) only copy the file.
- Finding 4, FIXED: the counters now use the real names (ACCEPTED, GROUPS, EMITTED_PAIR, CANDIDATE_DRAFTS, `<kind>.MATCH_CANDIDATES`), which I confirmed in JobSupport.scala, IdentifierJob.scala and CandidateJobs.scala. A stage without a matching counter gives null.
- Finding 5, FIXED (run-experiment.sh collect_job_counters):
  - The size bound, count bound, failed get, failed decompress, failed parse, no job-level event, and failed listing each add a collectionErrors entry.
  - mapreduceJobHistoryFiles counts only kept files; mapreduceJobHistoryFilesAttempted counts every file read.
  - The PASS line now ends with collectionErrors=n.
- Finding 6, FIXED: each target group has a distinct mocked suffix and the deployer trust has a distinct JSON. The MFA statement (sts:AssumeRole, the deployer principals, aws:MultiFactorAuthPresent = true) is asserted, and mutation f covers it. Weak spot: see finding M1.
- Finding 7, FIXED: the course.tfvars comment now matches deletion protection and the README.
- R-b, FIXED: deploy.sh:345-356 polls a read-only `ecs describe-services` for desiredCount, at most 30 attempts 10 s apart (sc_retry, about 5 minutes).
  - The poll is bounded and runs before services-stable.
  - If desiredCount stays 0, it warns, sets verify_failed and goes on to the next service. The rollback gate then runs.
  - T1 checks that the poll comes before services-stable.
- R-a, FIXED: max_session_duration is 7200 (asserted in the tftest). maxDurationMinutes is now 1..100, the 100/101 boundary is tested in test-experiment-lib, and all 8 manifests are within the bound (30/45/25).
- servicequotas:GetServiceQuota is scoped to `arn:<p>:servicequotas:<region>:<account>:bedrock/<code>`, the documented quota ARN format. The variable is validated as at most 5 codes of the form `^L-[0-9A-F]{8}$`, and the runner re-checks that grammar.
- Guard: `service-quotas get-service-quota` passes check_aws_segment (a get-* operation that matches neither the credential nor the URL regex) and is not in AWS_DESTRUCTIVE. Note: the runner's own AWS calls run inside the gated script, which the guard does not inspect (residual 3); this answers only the hypothetical inline form.
- requests.csv columns 10-11:
  - sc_experiment_answer_outcome prints only tokens that match `^(true,[A-Z_]{1,64}|false,|,)$`, and a code must be one of the 14 known codes. A test with an AWS key and an IP address in the summary prints only "true,MODEL_TRANSIENT".
  - sc_experiment_raw_leaks still scans requests.csv (tested).
  - The summary strings it matches exist in CollaborationWorkflow.scala:453/458/463/507/618.
- No regression found in smoke-test.sh, which uses real desiredCount values for R4 and the configured counts only for H3.

VALIDATION RESULTS (scope 2):
- Manifests:
  - All 8 parse, their notes are 1116-1994 characters with no backquote, `$(` or backslash, and no string contains "://".
  - Each experimentId matches its directory, and the maxDurationMinutes, observeMinutes and scaleInTailMinutes bounds hold.
  - Cost bounds match the runner formula (lib/experiment.sh:136): d-query-load 4 x 16 x 0.10 = 6.40 (exact, since x64 is a power-of-two scaling) and d-query-scaling 1 x 120 x 0.10 = 12.00. Collection bounds are consistent with the series counts: A 15 EMR + 8 Neptune series; C about 29; F about 47 series and 320 GetQueueAttributes calls (20 min x 4 per min x 4 queues).
- Notes and README claims match the code: maxConcurrentLlmCalls is parsed only in core; dependencyConcurrency 16; maxTimeoutMs 45000 (worst case 23 x 60 s + 6 min of pauses = 29 min); deadline = started_epoch + max_minutes, so the tail is cut only when the load runs past about 19 min; the DLQ drain; the referenced outputs and pipeline manifests are tracked, are cloud runs and are bound to each other; the IAM wildcard covers the hadoop run=.../snapshot=... key.
- derive.py:
  - It verifies the sha256 of every listed raw file before reading anything and refuses a missing or changed file.
  - It reads only listed files and reports unlisted ones.
  - It writes only after every check passes, through `.partial` files and a rename.
  - Nearest-rank percentile is correct: 95/100.0 and 99/100.0 round below their exact values, so ceil never overshoots.
  - Throughput, the scale-event phases, scale-in after load end and the runner cross-checks are consistent with the runner's formats: requests.csv in 9 and 11 columns, levels.json {level,start,end}, observations.jsonl, the job-counters.json totals and hadoop stages, collectionErrors entries and `{"error":...}` placeholders, the metrics.sh labels, and queue names ending "-dlq".
  - Exceptions: findings M2 and M3.
- test_derive.py: hand-computed values, refusal paths, raw-tree hash checks and byte-identical re-runs. It would fail on most broken behaviour, for example the 892 summary row, the per-code counts and the malformed-row cases.
- example-query-load deletion is safe:
  - Outside docs/agent-runs, the only references are in experiments/README.md (the deletion note).
  - The runner's only scan of experiments/ is for raw/**/run-record.json (run-experiment.sh:284), and the file had no raw results.
- G3: confirmed caused only by the uncommitted deletion. check.sh json_parse (lines 144-146) runs jq on every `git ls-files '*.json'` path. A path deleted in the work tree is still in the index, so jq fails on the missing file. After the commit the path leaves the index and G3 passes (the 8 new manifests then become tracked and are valid JSON). The handling is itself a defect (finding M4).
- Ownership: infra-engineer changed only infra/** and scripts/**; experiment-engineer changed only experiments/**. No __pycache__ and no derived/ output is left in the tree.

VERDICT: APPROVE (no unresolved critical or major finding; finding 1 is fixed. The minor findings below should be routed, but none blocks.)

FINDINGS: severity | file:line | failure input | expected impact | owning agent

M1. minor | infra/terraform/tests/scaling_alarms_experiment.tftest.hcl:231-236 (header claim :23-26) | A later change adds a third resource, `resource "aws_appautoscaling_policy" "step_in" { policy_type = "StepScaling" ... }`, on query-api.
- The "scaling no-flap: only target-tracking policies" assertion iterates only over `merge(aws_appautoscaling_policy.requests, aws_appautoscaling_policy.cpu)`, whose policy_type is a literal that :183 and :210 already assert. It therefore cannot fail, and every test and mutation still passes.
- Impact: a step-scaling scale-in, which target tracking cannot veto, would bring the finding 1 flapping back undetected, while the error message claims this is guarded.
- Fix: a T1 static check that the module has exactly two aws_appautoscaling_policy resources, or a tftest assertion over every policy on the query-api resource_id.
- Owner: infra-engineer.

M2. minor | experiments/tools/derive.py:311-315 (README.md:14 claims "Refuses to write inside raw/") | `python3 -I experiments/tools/derive.py experiments/d-query-load/raw/R1 --out experiments/a-pipeline-baseline/raw/R0`.
- check_out_dir refuses only the same experiment's raw tree (`dirname(raw_dir)`), so about 20 derived files are written into another experiment's immutable raw run directory.
- That breaks the raw-immutability rule. A later derive of R0 then lists them as unlistedRawFiles.
- test_refuses_output_inside_raw covers only the same experiment.
- Fix: refuse any output path that has a `raw` component under experiments/ (or anything under `<repo>/experiments/*/raw`), and add a test for it.
- Owner: experiment-engineer.

M3. minor | experiments/tools/derive.py:1076, 1088-1092 (drain), 1288-1290 (per-target rate), 978 (EMR cost integral) | One CloudWatch series of a pair has no datapoint at a timestamp where the other has one.
- Example: ApproximateNumberOfMessagesNotVisible is missing while Visible = 0, or RunningTaskCount is missing for an ALB minute (Container Insights lag at a window edge).
- Effects:
  - The backlog treats the missing in-flight count as 0, so drainedUtc and drainTimeS_cloudwatch can mark the queue drained early.
  - requests_per_target treats a missing (or 0) task level as 1 task, so periodsAboveRequestTarget can be overstated up to 2x while 2 tasks run.
  - The cost integral treats a missing Core or Task datapoint as 0.
- These contradict the stated policy "missing, never 0" (README, docstring).
- Fix: use a timestamp only when both series are present (count the skipped ones), and leave per-target null when the task level is missing. Add a test with a gap.
- Owner: experiment-engineer.

M4. minor | scripts/check.sh:144-146 (G3 json_parse) | A change set that deletes a tracked *.json file (this phase), or adds new *.json files (this phase's 8 manifests).
- `git ls-files` includes the deleted index entry, so jq fails on the missing file (a false G3 FAIL until commit).
- Untracked new JSON is never parsed before commit, which is exactly when check.sh is the definition-of-done gate.
- Impact: the gate cannot pass for any change set with a JSON deletion, and it misses invalid new JSON.
- Fix: `git ls-files -z --cached --others --exclude-standard -- '*.json'`, skipping paths that do not exist (or excluding `git ls-files --deleted`). Add a self-test.
- Owner: infra-engineer.

ASSUMPTIONS:
- Two Application Auto Scaling behaviours come from the AWS documentation the author cites and were not observed in the account: scale-in requires every scale-in-enabled policy to be ready, and the ~90 % low-alarm threshold. The managed-alarm datapoint counts (3/3, 15/15) remain UNVERIFIED, as both authors state.
- That FILL is accepted in target-tracking metric math for ECS, and that MaxCapacity 0 holds an ECS service at 0, rest on documentation; neither was observed.
- test_derive.py and the shell self-tests were not run by me (the reviewer may not execute them); their counts are cited from the authors' reports.

RISKS:
- No gate runs experiments/tools/test_derive.py (check.sh and sbt check do not), so a regression in derive.py is caught only by a manual run. Consider routing a G9 or new-gate addition to infra-engineer.
- Bedrock quota L-CCA5DF70 = 10: D results will be dominated by throttled abstentions until it is raised. The manifests state this precondition.
- In d-query-scaling the second task may become healthy only as the load ends (documented).
- deploy.sh's desired-count poll prints up to 29 retry warnings on a 0/0 hold (cosmetic).
- The S3-backend plan remains the only proof of "has moved to" with no ECS replacement.

MANUAL ACTION REQUIRED:
- The human commits the example-query-load deletion with the change set; this clears G3, which is the only failing gate.
- Until M4 is fixed, the human validates new JSON by hand or relies on the experiment-engineer's --validate-manifest output.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: the orchestrator routes M1 and M4 to infra-engineer and M2 and M3 to experiment-engineer (non-blocking); then human ratification and the S3-backend plan review.
