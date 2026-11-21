# Phase 15 review report 06: code-reviewer, final review before the C1' commit

Archived by the orchestrator on 2026-11-20, verbatim from the reviewer's final report.

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 15 review 06 (read-only, final, short) before the human commits C1'. Scope: WO-04 request target 4 (infra-engineer, agent-report-13), experiment-engineer step 1f (agent-report-12, derive.py v7), and the final check evidence target/check/20261120T002112Z-f8471f068571.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN (all read-only):
- git diff of course.tfvars; git ls-tree -r and git grep "appautoscaling|service_autoscaling" at eff5f23a9e4b (the deploy 14 commit)
- grep, sed -n, jq and Read on: the work order, decision-05, agent-reports 07, 12 and 13, review-report-05, course.tfvars, autoscaling.tf, variables.tf, outputs.tf, infra/terraform/README.md, experiments/README.md, the d-query-scaling manifest, derive.py, test_derive.py, the scaling tftest, and the deploy 14 files (apply.log, outputs.json, deployment.json, pre-deploy-state.json, deployment-report.md)
- ls --full-time and jq on the check run; tail of check.log
- find -newer with the check's summary.json as reference (catches edits after the check finished), and find -newer with target/check as reference (that directory's mtime is 18:21:12.668, the check start; no later run directory exists)
TEST RESULTS: not run (the reviewer is read-only). Observed artefacts: check.log ends "==> [check] RESULT PASS all 12 gates passed", and G12 shows "Ran 27 tests ... OK".
VALIDATION RESULTS:
1. WO-04, request target 4
   - course.tfvars adds one value, `service_autoscaling_request_target = 4`, plus its comment.
   - variables.tf:512-521 still has `default = 10` and validation 1-1000.
   - The local-backend plan count add=341 equals agent-report-07, which supports "no other resource value changed".
   - autoscaling.tf changed only in comments (lines 25-29). HCL line 99 still reads `target_value = var.service_autoscaling_request_target`.
   - The tftest (line 193) compares against the variable, not a literal.
   - The README "G2, ECS autoscaling" prose (lines 1251-1253, 1280, 1305, 1316-1332, 1339-1360) matches the code: default 10, course value 4, max 2 tasks, the ceil(R/T) arithmetic and the normal-use effect.
   - scripts/README.md never stated the value, so leaving it unchanged is correct.
   - **The author's caveat is CONFIRMED.** Deploy 14 had no autoscaling:
     - At commit eff5f23a9e4b there is no infra/terraform/autoscaling.tf, and `git grep appautoscaling|service_autoscaling` over infra/terraform finds nothing.
     - The deploy 14 outputs.json has no `service_autoscaling` output.
     - apply.log shows query-api as `aws_ecs_service.service["query-api"]`, not `.scaled`.
     - Deploy 14 is the most recent directory under reports/deployments.
   - What the human should check in the S3-backend C1' plan. There is NO in-place update for the target:
     - `aws_appautoscaling_policy.requests["query-api"]` is a CREATE with target_tracking_scaling_policy_configuration.target_value = 4.
     - `aws_appautoscaling_policy.cpu["query-api"]` is a create with target 60.
     - `aws_appautoscaling_target.service["query-api"]` is a create with min 1, max 2.
     - The `service_autoscaling` output is new (not "changed"), with query-api request_target = 4.
     - graph-api has no requests policy (its target is 0/0).
     - The target value adds no resource action to C1'. Only the attribute value differs.
   - Review-report-05 (lines 82-83 and 131) and WO-04 line 16 said "in-place update 10 -> 4". That expectation was wrong against the deploy 14 state. The same wording reached two committed docs (findings 1 and 2).
2. Step 1f, derive.py v7
   - The constant is at derive.py:173 and the generator is v7 (line 162).
   - The bedrockSynthesis fields (lines 1487-1502) are null unless the Invocations series is non-empty with a 60 s period. Points are floats (line 466), so no None comparison occurs.
   - The strict `>` matches "8 is within the bound".
   - The test (test_derive.py:1030-1069) covers 8, 9, a 300 s series and an empty series, with exact-value assertions. The reported mutations (`>=`, period check removed) would fail it.
   - The D notes no longer say "whatever the latency". The d-query-scaling notes state the 8/10 first-attempt bound plus retries.
3. Final evidence
   - summary.json: gitSha f8471f06 (HEAD), passed true, all 12 gates passed with exit 0, finishedAt 2026-11-20T00:52:48Z. The check started at 00:21:12Z.
   - `find -newer` against summary.json over infra, scripts, modules/rag, experiments, project, build.sbt, .scalafmt.conf and packaging: no output.
   - `find -newer` against the check start over infra, scripts, modules, experiments, project, build files, packaging, datasets, .claude and tests: only the generated .claude/.last-test-run and .claude/.last-test-attempt.
   - So no in-scope source changed after the check started, and the evidence covers the final tree.
VERDICT: APPROVE (no critical or major findings; three minor documentation and wording findings, which the human may have repaired before or after the commit)
FINDINGS:
1. minor | infra/terraform/README.md:1333-1336
   - Failure input: the human reads "Plan effect against the deploy 14 state: one in-place update of aws_appautoscaling_policy.requests["query-api"] (target_value 10 -> 4) and the output ... 10 -> 4" while reviewing the S3-backend plan.
   - Expected impact: the plan shows a create with target_value 4 and a new output, because deploy 14 had no autoscaling resources (evidence above). A reviewer looking for the stated update finds none, may doubt a correct plan, or may miss what to verify. The README contradicts its own author's caveat in agent-report-13.
   - Fix: reword to "against deploy 14 the policy is a create with target_value 4 and the service_autoscaling output is new; against a C1' state without decision-05 it would be an in-place 10 -> 4".
   - Owning agent: infra-engineer.
2. minor | experiments/README.md:144
   - Failure input: "Expected plan: an in-place update of aws_appautoscaling_policy.requests["query-api"], target_value 10 -> 4".
   - Expected impact: the same wrong plan expectation, because the value goes into C1' and the policy does not exist in the deployed state.
   - Owning agent: experiment-engineer.
3. minor | experiments/tools/derive.py:1840-1843 (and experiments/README.md:597)
   - Failure input: a d-query-scaling run at an answered latency of 15 s or less, with 9-10 first-attempt synthesis Invocations in one calendar minute and no retries. The d-query-scaling notes allow this ("10, the quota, if 4 successive latencies average 15 s or less").
   - Expected impact: summary.md prints "the D design allows 8 first attempts per minute, so retries or other callers added calls". That is a false causal attribution in derived evidence. It also contradicts README:600 ("a measured comparison, not a cause") and the report's own limitation. The bound of 8 is d-query-load's and is applied to every query-load run.
   - Separately, README:597 says firstAttemptBoundNote states that "the series is account-wide for the model ID". It does not (that text is in the `scope` field).
   - Fix: drop the "so ..." clause, or word it as "retries, faster first attempts or other callers can add calls". Correct the README row.
   - Owning agent: experiment-engineer.
ASSUMPTIONS:
- Deploy 14 (20261119T062510Z-eff5f23a9e4b) is the live state that the S3-backend plan compares against. It is the latest deployment directory, and no later apply evidence exists.
- The target/check directory's mtime (18:21:12.668 local) marks the check start. It matches the run ID and agent-report-13.
RISKS:
- My review-report-05 stated the expected delta as an in-place update. That statement is superseded by this review's create-with-4 expectation for the plan-approval-15 record.
- The managed alarm shapes (3 of 3, 15 of 15) remain UNVERIFIED until the post-apply describe-alarms read.
- The d-query-scaling notes say "(now 10)". That text becomes stale after the apply. It is accurate until then.
MANUAL ACTION REQUIRED:
- At S3-backend plan review, check for a create of aws_appautoscaling_policy.requests["query-api"] with target_value 4, not an update. Also check the cpu policy and the scalable target (min 1, max 2) as creates, and the service_autoscaling output as new.
- Decide whether to route findings 1-3 for repair before committing C1'. None of them blocks the commit.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: the orchestrator routes the minor findings (1 to infra-engineer; 2 and 3 to experiment-engineer) at the human's discretion. Then the human runs the S3-backend plan review and approval, and commits C1'.
