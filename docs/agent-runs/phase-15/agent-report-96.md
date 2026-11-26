# Phase 15 agent report 96: infra-engineer, gated Neptune load-only diagnostics run and default-off graph reset (work order 66)

Archived by the orchestrator on 2026-11-25, condensed from the agent's final report.
- **Orchestrator verification:**
  - `git diff HEAD -- infra scripts | sha256sum` = b0bb0181e8ee7c212b9ad17889161a0ac6251af1a97d15bd422801be6b078265 (matches the report);
  - new files (sha256):
    - infra/terraform/tests/neptune_load_only.tftest.hcl 1825a282…
    - scripts/lib/neptune-load-only.sh bc5712df…
    - scripts/lib/stateful-gate.sh 9cd09fdd…
    - scripts/tests/test-neptune-load-only-lib.sh dd133235…
    - scripts/tests/test-stateful-gate-lib.sh 7ec827f9…
    - scripts/tests/test-terraform-neptune-load-only.sh 97fdfc71…
  - check log target/check/20261125T214125Z-dfeca3d4fa52: "==> [check] RESULT PASS all 12 gates passed";
  - environments/course.tfvars sets neither new variable, so the defaults apply (generation 1, deletion protection true).

STATUS: COMPLETE
OWNER: infra-engineer

## Task A: load-only mode (state machine input mode, option i)
- **Input:** `{"mode":"neptune-load-only","graphRunId":"run-<64hex>"}`; exists only with enable_neptune.
- **States:**
  - ValidateRunInput routes the input to NeptuneLoadOnlyReadLock (a consistent DynamoDB GetItem of neptune-graph/<cluster>, CURRENT);
  - NeptuneLoadOnlyLockHeldByRun continues only if the lock's runId equals graphRunId; otherwise it fails in NeptuneLoadOnlyLockNotHeldByRun;
  - the run dir is derived (`s3://<graph>/graph/spark-graph-analytics/run=<id>/`), never taken from the input;
  - NeptuneLoadOnly reuses the pipeline's NeptuneLoad task definition, command, bound (4800 s), retry and network, so the plan hash and claims match.
- **Outcomes:**
  - exit 0 records LOAD_COMPLETED, and exit 6 records LOAD_FAILED_ERRORS_LOGGED. Both end in Succeed.
  - Any other exit, a timeout or a start failure ends in NeptuneLoadOnlyFailed, and the alarm fires.
- **Isolation:**
  - No EMR or other stage is reachable (tftest-asserted).
  - A pipeline input must have no `mode`, and an older state machine refuses the load-only input with RunInputInvalid.
- **IAM:**
  - pipeline-operator: unchanged.
  - pipeline-states gets two statements, only with enable_neptune:
    - dynamodb:GetItem on ArtifactRegistry with `ForAllValues:StringEquals dynamodb:LeadingKeys = [neptune-graph/<cluster>]`;
    - kms:Decrypt via DynamoDB.
  - Option ii (operator RunTask + PassRole with a free command override) was rejected.
- **New output** `neptune_load_only`: schema neptune-load-only-v1, cluster key, lock artifact, generation, log group `/scholarchain/course/ecs/pipeline-storage-loader`, stream prefix `pipeline/storage-loader/`, timeouts.
- **Script:** `scripts/run-bounded-pipeline.sh --env course --neptune-load-only --approval-record <rec> --outputs-file reports/deployments/<D>/outputs.json [--max-wait-minutes M] [--dry-run]`. It refuses `--local`, `--attempt` and `--adjudicator`. Library: scripts/lib/neptune-load-only.sh.
  - **Gates before StartExecution:**
    - the existing cloud gates;
    - enable_neptune and the mode announced for the writer endpoint's cluster key;
    - the deployed commit descends from dfeca3d;
    - the graph run manifest is committed, matches its sha256, and is a v5 cloud run that opted in to the Neptune load on this cluster with Spark run = graph_run_id;
    - account match;
    - the inverse lock gate (held by exactly graph_run_id);
    - no execution of the same name exists.
  - Default wait 88 min in course.
  - **Result:** SUCCEEDED with LOAD_FAILED_ERRORS_LOGGED gives `RESULT PASS … (the expected diagnostics outcome)`, exit 0. LOAD_COMPLETED gives exit 0. Inconsistent output, FAILED, TIMED_OUT or ABORTED gives 70; still running gives 71.
  - **Evidence:** reports/deployments/pipeline-runs/<stamp>-<P12>-<run_id>/run-manifest.json (neptune-load-only-run-v1), including `neptuneLoadLog` {Region, log group, stream `pipeline/storage-loader/<task id>`}.

### Human approval-record format (commit alone, as a child of P)
```
environment: course
region: us-east-1
account_id: 577638354140
git_sha: <P: commit holding the new deployment's committed outputs.json>
outputs_sha256: <sha256sum of reports/deployments/<D>/outputs.json>
run_id: <new, 6-40 of [a-z0-9-], e.g. p15-10k-06-diag-01>
expires_utc: <YYYY-MM-DDTHH:MM:SSZ, at most 72 h after the record commit>
cost_bound_usd: 1
approved_by: <name>
neptune_load_only_approved: true
graph_run_id: run-cdd1c95b655543b07a423fb6f343f1144019e0a9b67a73a13ce31817b072ff4e
graph_run_manifest: reports/deployments/pipeline-runs/20261125T191648Z-a25f84bf522e-p15-10k-06/run-manifest.json
graph_run_manifest_sha256: ede2234cc79ce6334d74ccad4a088984ec9fcdedef3b60b9b62be242c24a2c44
```
It must not carry `pipeline_run_approved`.

## Task B: default-off graph reset by cluster replacement
- **Variables:**
  - `neptune_cluster_generation` (default 1; N ≥ 2 gives `scholarchain-course-graph-g<N>`; validated 1-99). Changing it replaces the cluster, the instance and the two Neptune log groups, which gives a new endpoint and a new, free lock key.
  - `neptune_deletion_protection` (default true; effective = protect && var).
- **Why replacement, not alternatives:**
  - fast reset keeps the endpoint (so the old lock stays) and needs an in-VPC client, which would be repository code that clears data;
  - a PITR restore gains nothing.
- **Deletion protection:** it must be lifted first, in its own plan (in place, no outage). Otherwise the API deletes the instance and then fails on the cluster.
- **Final snapshot:**
  - per-generation name (`scholarchain-course-graph-final` for generation 1), not managed by Terraform;
  - USD 0.021/GB-month.
- **Reused:**
  - the subnet group, the parameter groups, the security group and the bulk-load role.
- **Propagation:**
  - the new endpoints replace 9 task definitions and roll the services;
  - pipeline.env, the IAM neptune-db ARNs, the lock LeadingKeys, the state machine's lock key, the dashboard and the alarm are updated in place.
- **Downtime and cost:**
  - about 30-60 min without Neptune (UNVERIFIED);
  - destroy happens before create, so there is no double billing;
  - run with `SC_TF_TIMEOUT=7200`.
- **Old lock items:**
  - harmless, because no role can read the old key any more;
  - recommended: keep them, and never reuse generation 1;
  - the report gives the exact human delete-item command (conditional on runId); not run.
- **Old claims:** run-cdd1c95b cannot be loaded into the new cluster. The next load is a new pipeline run.
- **deploy.sh gate 6 (new, scripts/lib/stateful-gate.sh):** refuses any plan with a stateful deletion or replacement (exit 21) unless the record has `stateful_deletions_approved: <exact count>` and stdin is a TTY. So the human applies plan B in their own terminal.
- **Rollback caveat:** an automatic rollback after plan B would point the services at the deleted endpoint. This is unlikely, because the smoke test reads no Neptune.
- **Human procedure** (README "Replacing the graph: human procedure"):
  0. prerequisites: the diagnostics are done and the snapshot name is free;
  1. plan A, which sets protection to false (0 stateful deletions);
  2. plan B, which sets generation 2 and protection back to true (exactly 4 stateful replacements: the cluster, the instance, and the audit and slowquery log groups);
  3. the record adds `stateful_deletions_approved: 4`;
  4. the human applies with `SC_TF_TIMEOUT=7200 scripts/deploy.sh …` in their own terminal;
  5. read-only verification;
  6. a new pipeline run.

## Validation
- terraform fmt -check and validate: PASS. terraform test of the new tftest: PASS, both with course.tfvars and with generation 3 and protection false.
- bash -n and shellcheck: PASS.
- Tests:
  - test-neptune-load-only-lib 106/0, test-stateful-gate-lib 27/0, test-terraform-neptune-load-only 20/0 (8 mutations fail as expected);
  - manual library mutations fail, and the code was restored byte-identical.
- checkov: 771 passed, 0 failed, 24 skipped (same as HEAD).
- **scripts/check.sh:** `==> [check] RESULT PASS all 12 gates passed`. G5 sbt check took 643 s with all modules at 0 failures; G9 "RESULT PASS 30 test files".

## Expected next plan (defaults)
- Replace: 6 service and 3 pipeline task definitions (new image tag).
- Update in place: the ECS services, aws_sfn_state_machine.pipeline, aws_iam_role_policy.pipeline_states, possibly service_rollback_states.
- New output: neptune_load_only.
- Stateful deletions or replacements: 0. High-cost: none.

## Risks
- The 88-min default wait can exceed a 1-hour MFA session.
- Gate 6 also blocks routine plans that replace any stateful resource (intended).
- The rollback caveat after plan B. The downtime estimate is UNVERIFIED.
- The Step Functions DynamoDB getItem and the Choice/Format behaviour have not been exercised live.
- terraform fmt realigned some unrelated lines (whitespace only).
