# Phase 15 agent report 44: infra-engineer, work order 19 (dashboard repair after deploy 1)

Archived by the orchestrator on 2026-11-23, condensed from the agent's final report. The orchestrator verified `git diff HEAD | sha256sum` = b30f29c0…0565, equal to the check.sh before-and-after hash, and read the observability.tf diff.

STATUS: COMPLETE
OWNER: infra-engineer
WORK ORDER: docs/agent-runs/phase-15/work-order-19-infra.md

## Diagnosis
- Confirmed: `flatten()` at observability.tf:221 removes every level. 2 services × 2 rows × 7 values become 28 loose values, matching the 56 errors at widgets/11/metrics/0..27. Widget 11 = 9 base widgets + Neptune + ingress + services.
- The defect was visible in the approved plan: plan.txt lines 1587-1624 of 20261123T223954Z show a flat `metrics` list. Review lesson: check the nesting in dashboard diffs.
- validate and plan cannot catch it, because only PutDashboard checks the body. A local-backend plan shows the body as known after apply, so the mocked tftest is the only pre-apply check.

## Fixes (infra/terraform/observability.tf)
- **F1 (deploy 1 blocker):** `metrics = concat([], [for s in local.scaled_services : [row_running, row_desired]]...)`, which removes one level only and gives 4 rows.
- **F2 (sweep finding; rendering, not apply-blocking; the human may decline):**
  - The LLM usage widget had 5 Metrics Insights `SELECT` queries in one metrics array, and the EMR widget had 3. The docs allow at most one per metrics array.
  - Replaced with `SEARCH('{AWS/Bedrock,ModelId} MetricName="..."', 'Sum'|'Average')` and `SEARCH('{AWS/ElasticMapReduce,JobFlowId} ...', 'Average'|'Maximum')`, with `$${LABEL}` dynamic labels.
  - PutDashboard accepted the old form in Phase 14.

## Sweep
- All 12 widgets (course.tfvars) were checked against the documented body structure: types, the grid, region, view, period, stat, row shape, rendering keys, ids, markdown.
- There is no other CloudWatch JSON in HCL; alarms and autoscaling metrics are typed blocks.
- Observation: the Neptune widget's ServerlessDatabaseCapacity series stays empty on db.t4g.medium (left unchanged).
- Docs relied on:
  - CloudWatch-Dashboard-Body-Structure.html
  - cloudwatch-metrics-insights-limits.html
  - search-expression-syntax.html
  - graph-dynamic-labels.html

## New test
- `infra/terraform/tests/dashboard_body.tftest.hcl`: a mocked-provider plan with course.tfvars, asserting on `jsondecode(dashboard_body)`. Assertion kinds: count, metrics, render ×2, insights, widgets, layout.
- `scripts/tests/test-terraform-dashboard.sh` runs it in G9 with 5 mutations, each of which must fail: flatten restored; two Insights queries in one widget; overlap; `yAxis = "middle"`; a 90 s period.
- HEAD observability.tf fails the test with 4 assertion failures. With the fix: 1 passed. Self-test: 7 passed, 0 failed.

## IAM (task 4)
- The pipeline_states and service_rollback_states HCL is unchanged since eff5f23. Statement counts are 19 and 11, matching live.
- In plan 12c2b330 the only unknowns were the RunPipelineTasks task-definition ARNs without revision; the families are unchanged. service_rollback_states was only deferred, by pending dependencies.
- Next plan: both show `update in-place` with the policy known after apply. Expected effective change: none. pipeline_operator is the same.
- A live GetRolePolicy was not done: the guard refused the script (a dunder attribute, the agent's error) and it was not retried.

## Expected next S3-backend plan (UNVERIFIED estimate)
- add 0, destroy 0.
- Replace 9: 6 service and 3 pipeline task definitions (image tag).
- Change about 11: 6 services, the state machine, the dashboard (the one real content change: live 9 widgets -> 12), and 3 IAM policies (deferred reads, expected no-op).
- Terraform would print "9 to add, 11 to change, 9 to destroy".
- Not expected: pipeline_config, Neptune, emr_stage, pipeline_env, config_guards, autoscaling.

## Gates
- fmt pass; validate pass; bash -n and shellcheck pass.
- checkov 3.4.3: 809 passed, 0 failed, 29 skipped, on both the tree and HEAD.
- `./scripts/check.sh` at target/check/20261123T232015Z-75ef1bbb32cd: RESULT PASS, all 12 gates:
  - G5 sbt check 648 s;
  - G9 25 test files.
- Tree hashes before = after:
  - `git diff HEAD` b30f29c0… (14,081 bytes);
  - porcelain 8b51c351…;
  - untracked-content d5858af2… (12 files).
- Local-backend review plan 20261123T231804Z (dirty, not deployable): 343/0/0/0, summary identical to the previous local plan; leak scan pass. Checksum sha256:9be8afa2… (do not approve).
- Guard refusals, none retried: one aws-mcp script; an `rm -rf` of a scratch directory; a token diff parsed as naming a gated script.

FILES CREATED: infra/terraform/tests/dashboard_body.tftest.hcl, scripts/tests/test-terraform-dashboard.sh
FILES MODIFIED: infra/terraform/observability.tf, infra/terraform/README.md, scripts/README.md, scripts/tests/run-script-tests.sh (comment), scripts/tests/lib/terraform-copy.sh (comment)

HUMAN APPROVAL POINTS:
1. Accept or decline F2.
2. Code review, then commit.
3. Clean-tree S3-backend plan; check widget 11 nesting and the counts against the estimate.
4. Approve that checksum before deploy 2.

RISKS:
- The 12-widget body has never passed PutDashboard; the test encodes the documented schema, not the service validator.
- The estimate is unverified.
- SEARCH shows only metrics reported in the last 2 weeks.
