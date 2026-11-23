# Deployment report: 20261123T224734Z-cf94167280aa (Phase 15 deploy 1, course)

Author: deploy-engineer. Written 2026-11-23T23:03Z.

**Result: FAILED.**
- `scripts/deploy.sh` exited 30 and wrote `deployment.json` result `APPLY_FAILED`.
- The Terraform apply partly succeeded: 46 of the 49 planned resource actions completed. `aws_cloudwatch_dashboard.main` failed. Two IAM role policy updates were never started.
- The live ECS services run the new revision, and the read-only revision checks pass.
- The full smoke test did not run, because deploy.sh stops before writing `outputs.json` when the apply fails.
- No rollback was performed (see "Rollback" below).

## Preflight (verified before execution)

| Check | Observed |
|---|---|
| Working tree | `git status --porcelain` empty |
| HEAD | 75ef1bbb32cdfeae0a7367e1bb5e8ab2503bfb4a, whose parent is the approved commit C. `git diff --name-only C HEAD` lists only `docs/agent-runs/phase-15/plan-approval-1.md` |
| Approved commit C | cf94167280aaa8f37ab36d7d9dbed49b0c072846 (approval record `git_sha`, plan metadata `git_sha` and `image_tag`) |
| Plan | `infra/terraform/.terraform/plans/course/20261123T223954Z-defaults`<br>- backend s3, variant defaults, tree_dirty false, placeholders false.<br>- Terraform 1.17.1, AWS provider 6.72.0.<br>- Counts: add 21, change 18, destroy 0, replace 10 |
| Plan checksum | `sha256sum plan.tfplan` = `plan.sha256` = metadata = approval record = 12c2b3306a5abef23865051621939f70504941640d0ced94f50db3a4f396c561 |
| Approval record | `docs/agent-runs/phase-15/plan-approval-1.md` (committed): environment course, region us-east-1, account 577638354140, cost_bound_usd 20, approved_by the human architect |
| Account / Region | 577638354140 / us-east-1.<br>- aws-mcp read-only principal: STS GetCallerIdentity.<br>- Deploy principal: deploy.sh gate 5 passed, and the plan's allowed_account_ids contains the account |
| Environment inputs | AWS_PROFILE, TF_VAR_budget_notification_email, TF_VAR_ingress_allowed_cidrs (1 CIDR block, equal to the plan's) and SCHOLARCHAIN_SMOKE_API_KEY are set. SCHOLARCHAIN_API_BASE_URL is unset, so the plan's api_base_url is used. No values were printed |
| Local image | `scholarchain-services:cf94167...`, ID sha256:01b09aed28caac32d82ac37a241e6e235fb185809711f59fa8cd9a0a7a6f2922 |
| Running pipeline executions | 0 RUNNING on `scholarchain-course-pipeline` and on `scholarchain-course-service-rollback` (ListExecutions, statusFilter RUNNING, just before the deploy) |

## Execution

`scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261123T223954Z-defaults --approval-record docs/agent-runs/phase-15/plan-approval-1.md`

1. Gates 1-5 passed. deploy.sh printed "HEAD 75ef1bb... = approved commit cf94167... plus only the approval record" and "approved by Daniel; cost bound USD 20".
2. The pre-deployment state was recorded (`pre-deploy-state.json`): all six services were on revision :13, previous image tag eff5f23a9e4bf759970661794b12bcae5064be86.
3. Image push: 3 new layers, the rest already existed. The pushed digest is sha256:01b09aed28caac32d82ac37a241e6e235fb185809711f59fa8cd9a0a7a6f2922 (ECR pushedAt 22:47:43Z).
4. `terraform apply` of the approved plan file exited 1 with this error:

```text
Error:  CloudWatch Dashboard
  with aws_cloudwatch_dashboard.main,
  on observability.tf line 233, in resource "aws_cloudwatch_dashboard" "main":
Cause: operation error CloudWatch: PutDashboard, , InvalidParameterInput: The
dashboard body is invalid, there are 56 validation errors: [ { "dataPath":
"/widgets/11/properties/metrics/0", "message": "Should be array" }, ...
"Field \"metrics\" has to be an array of array of strings, with an optional
metricRenderer object as last element" } ... (metrics/0 .. metrics/27) ]
```

   Widget index 11 (the 12th widget) has 28 `metrics` entries that are not arrays. This is a defect in `infra/terraform/observability.tf` at commit C, so it is routed to infra-engineer.
5. deploy.sh wrote `APPLY_FAILED` and exited 30. Because the apply failed, it did not write `outputs.json`, did not run the services-stable wait, `deployed-images.json` or the smoke test, and did not run the rollback gate.

## Exact state after the partial apply

Applied: 46 of the 49 planned actions. They are recorded in `apply.log` (63 "complete after" lines, including 7 data-source reads).
- **All 21 creates:**
  - Neptune: subnet group, cluster parameter group, instance parameter group, cluster `scholarchain-course-graph`, and instance `scholarchain-course-graph-0` (11m23s).
  - The 2 Neptune log groups (audit, slowquery).
  - Alarms: 5 API latency p95 alarms and neptune_cpu.
  - Autoscaling: targets for query-api (1-2) and graph-api (0-0), and the 2 query-api policies.
  - IAM: the experiment_operator role and its policy.
  - `terraform_data.config_dates` and `config_input_binding`.
- **All 10 replacements:** 9 task definitions (:13 to :14; the old revisions are kept by skip_destroy) and `aws_s3_object.pipeline_config`. The new key is `config/course/d6b42464.../scholarchain-config.yaml`, equal to sha256 of `infra/config/scholarchain-config-course.yaml`. The old key is gone from the listing; the versioned bucket keeps the old version.
- **15 of the 18 in-place updates:**
  - The 6 ECS services.
  - IAM role policies: `loader`, `pipeline_operator` and `task["graph-api"|"query-api"|"query-worker"]`.
  - S3 objects `emr_stage` and `pipeline_env`.
  - `aws_sfn_state_machine.pipeline`.
  - `terraform_data.config_guards`.

Not applied: 3 actions.
- `aws_cloudwatch_dashboard.main` (failed). The live dashboard is still the earlier 9-widget version.
- `aws_iam_role_policy.pipeline_states`: no "Modifying" line. The live policy still holds the earlier 19 statements.
- `aws_iam_role_policy.service_rollback_states`: no "Modifying" line. The live policy still holds the earlier 11 statements, which grant UpdateService on each of the six services for its own family `:*`, so revisions :13 and :14 are both covered.

The new content of both policies is "known after apply" in the plan, so the missing permissions cannot be read from `plan.txt`.

Terraform state: the S3 object `course/scholarchain.tfstate` was written at 22:59:46Z, and there is no `.tflock` object, so the lock was released (ListObjectsV2 on the state prefix; the state was not read). The approved plan is now partly applied and stale, and must not be reused.

## Deployed revisions and image digests (read-only, 23:00Z)

| Item | Value |
|---|---|
| ECR `scholarchain/course/services:cf94167280aaa8f37ab36d7d9dbed49b0c072846` | sha256:01b09aed28caac32d82ac37a241e6e235fb185809711f59fa8cd9a0a7a6f2922. This equals the local image ID and the digest every running task reports |
| Image scan (this digest) | COMPLETE 22:47:53Z: CRITICAL 0, HIGH 4, MEDIUM 12, LOW 6 |
| evidence-api, explain-api, jobs-api, query-api | 1/1 each on `scholarchain-course-<svc>:14`, single PRIMARY deployment, rollout COMPLETED, steady state (22:51Z) |
| query-worker | 1/1 on `scholarchain-course-query-worker:14`, rollout COMPLETED, steady state at 22:52:41Z (desired 0 -> 1 as planned) |
| graph-api | 0/0 on `:14`, matching the plan: scalable target min 0, max 0 |
| Pipeline task definitions | storage-loader :14 (cpu 1024, memory 8192), embed-enqueue :14 (1024 / 8192), embed-work :14 (1024 / 2048). All ACTIVE, image `services:cf94167...` |
| Neptune | Cluster `scholarchain-course-graph` available, engine 1.4.8.1, storage encrypted, IAM auth enabled. Instance `scholarchain-course-graph-0` available, db.t4g.medium, not publicly accessible |

## Smoke test

The full smoke test (R1-R3, S*, the HTTP query, evidence) **did not run**. It needs `outputs.json`, which deploy.sh writes only after a successful apply, and deploy-engineer must not run terraform to produce it.

Read-only revision checks ran instead:

`scripts/smoke-test.sh --env course --expect-sha cf94167280aaa8f37ab36d7d9dbed49b0c072846 --ecs-only --cluster scholarchain-course-cluster --services evidence-api,explain-api,graph-api,jobs-api,query-api,query-worker`

Result: 16 checks, 16 PASS (count, rollout and revision for the five running services, and graph-api desired 0). It ended with `RESULT PASS deployed revision cf94167280aaa8f37ab36d7d9dbed49b0c072846 verified in course`.

## Alarms

19 `scholarchain-course` alarms, all OK and none in ALARM (all "no datapoints, treated as NonBreaching"). This includes the 6 new alarms (5 latency p95, neptune-cpu).

## Rollback

Not performed.
- The approved rollback policy in `scripts/deploy.sh` runs the rollback gate only on a verification failure. On an apply failure it stops with `APPLY_FAILED`.
- `scripts/rollback.sh --from-deploy` requires `deployment.json` result `VERIFICATION_FAILED`, and that record was not altered.
- The live services passed the read-only revision checks, and no alarm fired.
- Recorded rollback target, if the human decides to roll back: revision :13 (eff5f23) for all six services, in `pre-deploy-state.json`. That is now a manual rollback with an approval record (`rollback.sh --approval-record`), routed through incident-responder. A rollback would not undo the Neptune, IAM, alarm, state machine or config changes.

## Evidence (this directory)

| File | sha256 |
|---|---|
| apply.log (no IPv4 literal present) | 4fa96a738225c345fbcd0ec104263fa18f57a9bc5eb6e27c6150652e330794d1 |
| deployment.json (`APPLY_FAILED`) | 7dd63189bfd2140fbc74580357f8e449d13f8c3669cc8d954c1ceb5acedfb9aa |
| pre-deploy-state.json | 7409f8854b4970aaab467af54fd83a4e9883638e1e508e680116dc411fd08f8b |
| prior-outputs.err (empty) | e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855 |

There is no `outputs.json`, `deployed-images.json` or `smoke-test.json`: deploy.sh stopped before those steps. The revisions and digests above come from read-only aws-mcp calls by deploy-engineer.

## Required follow-up

1. **infra-engineer:** fix widget 11 of `aws_cloudwatch_dashboard.main` (`infra/terraform/observability.tf`). Each `metrics` entry must be an array of strings, with an optional renderer object as the last element. Also explain why `pipeline_states` and `service_rollback_states` were not started, and what permissions they add.
2. **Human:** new commit, `scripts/plan.sh` from the clean tree (expected: the dashboard and the two policies, plus anything the fix changes), new approval record, then redeploy through deploy-engineer.
3. Until then, do not start a bounded pipeline run. The pipeline state machine definition is new, but its role policy (`pipeline_states`) is the earlier one, so a run may fail on permissions (UNVERIFIED).
