# Phase 15 agent report 13: infra-engineer, WO-04 (query-api request target 4)

Archived by the orchestrator on 2026-11-20, verbatim from the agent's final report.

STATUS: COMPLETE
OWNER: infra-engineer
WORK ORDER: Phase 15 work order 04 (docs/agent-runs/phase-15/work-order-04-infra.md). Set the query-api request target to 4 in the course environment, following decision-05-request-target.md, and update the "target 10" prose.

The course environment now sets the request target to 4. The variables.tf default stays 10, and no other value changed. The full `./scripts/check.sh` passed all 12 gates after my last edit: target/check/20261120T002112Z-f8471f068571. Nothing was applied or deployed, and I ran no S3-backend plan.

FILES CREATED: none

FILES MODIFIED (all already part of the uncommitted C1' set):
- /home/daniel/Projects/ScholarChain/infra/terraform/environments/course.tfvars
  - New line `service_autoscaling_request_target = 4`, after `service_desired_counts`.
  - Its comment cites decision-05, the Haiku quota L-CCA5DF70 of 10 per minute (decision-04), and experiment D (experiments/d-query-scaling, experiments/README.md step 1e).
  - It also gives the arithmetic: at target 10, 3 minutes above 10 need 33 calls, and the quota allows 30.
  - Normal-use effect, as stated in the comment: more than 4 queries per minute for 3 minutes adds a second task, never more than 2. It is removed after about 15 quiet minutes (alarm shape UNVERIFIED). graph-api gets the same target in cycle 2.
- /home/daniel/Projects/ScholarChain/infra/terraform/autoscaling.tf (comment only)
  - The request-policy header now names the target variable, its default of 10 and the course value of 4, with the reason and the normal-use effect.
  - This file never had a literal 10. No HCL changed.
- /home/daniel/Projects/ScholarChain/infra/terraform/README.md, "G2, ECS autoscaling":
  - The requests bullet now reads "default 10 ... and 4 in the course environment".
  - The no-flap paragraph uses ceil(R / T), with T = 4 in course.
  - The timing-table header says "above the target, 4 requests per minute in the course environment".
  - New paragraph "Request target 4": why, the normal-use effect, about USD 0.025 per hour for the extra 0.5 vCPU / 1 GB task while it runs (query-api is 512/1024 in variables.tf), and the expected plan effect.
  - I replaced the outdated experiment D paragraph (5 clients, 19 per minute, throttled) with the step 1e design: 2 clients x 120 requests, 6-8 requests per minute, desired 2 at 3-5 minutes, desired 1 at 32-34 minutes, tail ends at 40.8 minutes, scale-out reliable up to about 20 s latency.
- scripts/README.md: not changed. It never states the target value.

COMMANDS RUN:
- Read-only reads and greps of the work order, decision-05, agent-reports 07 and 09, review-report-05, course.tfvars, autoscaling.tf, variables.tf, outputs.tf, both READMEs, the tftest and the d-query-scaling manifest.
- Edits with the Edit tool.
- `terraform fmt -check -recursive infra/terraform`
- `terraform -chdir=infra/terraform validate -no-color`
- `scripts/plan.sh --env course --local-backend --readonly-profile --review-placeholders`
- `terraform -chdir=infra/terraform show -json <plan.tfplan> | jq ...`: only the policy target values and one output were extracted. Nothing was written to disk.
- `bash scripts/tests/test-terraform-scaling.sh`
- `bash scripts/tests/test-script-docs.sh`
- `checkov -d infra/terraform --compact`, run with `--quiet` and then without it
- `./scripts/check.sh`, one run in the background
- The guard refused three commands. I did not retry any of them as written:
  1. A combined cat/grep whose `grep -v` pattern named Terraform state. I read the file with Read and ran the grep without that pattern.
  2. A python heredoc README edit, because its text named docs/agent-runs. I used the Edit tool instead.
  3. A combined find/grep/ls after the check, refused because it named gated scripts and mixed commands. I ran the grep and ls as separate calls and dropped the find. The ls timestamps cover the same question.

TEST RESULTS:
- test-terraform-scaling.sh:
  - "ok   scaling_alarms_experiment.tftest.hcl passes with course.tfvars: Success! 6 passed, 0 failed."
  - "ok   only target-tracking policies in the root module: static policy guard: OK (aws_appautoscaling_policy: cpu requests; no module call; no *.tf.json)"
  - All 7 mutations fail the test as intended.
  - "test-terraform-scaling: 16 passed, 0 failed", exit 0.
- test-script-docs.sh: "test-script-docs: 97 passed, 0 failed", exit 0.
- ./scripts/check.sh: results in /home/daniel/Projects/ScholarChain/target/check/20261120T002112Z-f8471f068571. Exit 0.
  - Gates:
    - G1 PASS 14s agent constitution (validate-agent-files.sh)
    - G2 PASS 160s hook regression cases (test-hooks.sh): "test-hooks: 796 passed, 0 failed"
    - G3 PASS 1s JSON configuration parse: "JSON SKIP experiments/example-query-load/manifest.json (deleted in the work tree)" / "JSON files parsed: 172 (8 untracked, not ignored); skipped: 1 deleted in the work tree"
    - G4 PASS 0s hook syntax (bash -n)
    - G5 PASS 858s sbt check: "[success] Total time: 825 s (0:13:45.0)" / "[info] markTestRun: all check steps passed; touched .../.claude/.last-test-run"
    - G6 PASS 62s dataset validation (offline): "validate-datasets: OK"
    - G7 PASS 0s shell syntax (bash -n)
    - G8 PASS 32s shellcheck: "shellcheck: no findings"
    - G9 PASS 754s script self-tests: "==> [script-tests] RESULT PASS 22 test files"
    - G10 PASS 1s terraform fmt -recursive -check
    - G11 PASS 14s terraform init -backend=false and validate
    - G12 PASS 0s test_derive.py: "Ran 27 tests in 0.173s" / "OK". This is 27 tests, against 26 in agent-report-09, so experiment-engineer's current files were the ones tested.
  - Final line: "==> [check] RESULT PASS all 12 gates passed".
  - The check started at 00:21:12Z (18:21:12 local). My last edit was README.md at 18:17:26 local, and nothing in infra/** or scripts/** was edited after that.
  - The check ran on the full current tree, including the modules/rag and experiments/** changes.

VALIDATION RESULTS:
- fmt: exit 0
- validate: "Success! The configuration is valid."
- bash -n: no script changed; G7 is clean on all scripts.
- shellcheck: G8 "no findings".
- checkov: "Passed checks: 809, Failed checks: 0, Skipped checks: 29", the same as agent-report-07.

PLAN SUMMARY (local-backend review plan against an empty state, not deployable):
- "add=341 change=0 destroy=0 replace=0". This is identical to agent-report-07: against an empty state the target is only a create attribute.
- Stateful resource actions 44 {"create":44}. Stateful deletions or replacements 0.
- IAM resource changes 34 {"create":34}. This change adds no IAM change.
- High-cost creations 8: aws_ecs_service.scaled["query-api"]; the evidence-api, explain-api, jobs-api and query-worker services; aws_lb.api[0]; aws_nat_gateway.main[0]; aws_neptune_cluster_instance.graph[0].
- High-cost capacity increases 1: aws_appautoscaling_target.service["query-api"] max_capacity none -> 2.
- Target value from the plan JSON:
  - `{"address":"aws_appautoscaling_policy.requests[\"query-api\"]","actions":["create"],"target_value":4}`
  - `{"address":"aws_appautoscaling_policy.cpu[\"query-api\"]","actions":["create"],"target_value":60}`
  - Output: `{"request_target_output":4}`. The plan text shows `request_target = 4`.
- PLAN CHECKSUM sha256:f6cf164382c028a952892b66bab32b0f551bb38184e14e28a6640dda52470780, directory infra/terraform/.terraform/plans/course/20261120T001801Z-defaults. This is a review plan only. The S3-backend plan is the authoritative one.
- Expected delta against deploy 14 in the S3-backend plan (per review-report-05), on top of the rest of C1':
  - one in-place update, `aws_appautoscaling_policy.requests["query-api"]` target_tracking_scaling_policy_configuration.target_value 10 -> 4;
  - the output change `service_autoscaling["query-api"].request_target` 10 -> 4;
  - nothing for graph-api, which is at count 0 and has no policy;
  - the tftest compares against the variable, so no test literal changed.
  - Caveat: the requests policy is itself new in C1' (deploy 14 had no autoscaling). In the S3-backend plan I therefore expect it to appear as a create with target_value 4, not as an in-place update. I believe review-report-05's "10 -> 4 in-place" wording describes the change against a C1' state without this decision. Under that reading, the target change adds no resource action to C1': the add/change/destroy counts equal C1' without it, and only the attribute value differs. Please confirm this at plan review.

REQUIRED ENVIRONMENT VARIABLES (names only): unchanged. AWS_PROFILE (via SCHOLARCHAIN_AWS_READONLY_PROFILE for plans), TF_VAR_budget_notification_email, TF_VAR_ingress_allowed_cidrs, SCHOLARCHAIN_SMOKE_API_KEY, optional SCHOLARCHAIN_API_BASE_URL, and SCHOLARCHAIN_EXPERIMENT_API_KEY for experiments.

HUMAN APPROVAL POINTS:
- The plan checksum and cost of the S3-backend C1' plan (plan-approval-15.md). Target 4 can add a second query-api task in normal use: about USD 0.025 per hour while it runs, maximum 2 tasks.
- No IAM, security or stateful change in this work order.

ASSUMPTIONS:
- The managed alarm shapes (3 of 3 high, 15 of 15 low) are UNVERIFIED. The README and course.tfvars label them so.
- The deploy 14 state has no autoscaling resources. That is the basis of the create-versus-update caveat above.

RISKS:
- Normal course use above 4 queries per minute, sustained for 3 minutes, now scales query-api to 2 tasks.
- experiments/d-query-scaling/manifest.json notes still say "service_autoscaling_request_target = 4 (now 10)". That file belongs to experiment-engineer. Its text becomes accurate only after the apply; until then it is not wrong.

MANUAL ACTION REQUIRED:
- After the apply, read the alarms read-only with `describe-alarms --alarm-name-prefix TargetTracking-service/scholarchain-course-cluster/query-api`. The run record's resourceLimits.serviceAutoscaling query-api request_target must read 4 before d-query-scaling runs.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: code review of the infrastructure diff, then human sign-off of the S3-backend plan. No apply.
