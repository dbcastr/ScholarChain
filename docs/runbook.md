# ScholarChain runbook

Owner: documentation-engineer. Phase 17, written 2026-11-28.

This runbook covers deployment, smoke tests, bounded pipeline runs, common failures, rollback, incident escalation
and cleanup of the `course` environment.

**Replay status: local validation only.** Phase 17 is offline, and the environment was destroyed on 2026-11-27
([`docs/agent-runs/phase-17/decision-01-scope.md`](agent-runs/phase-17/decision-01-scope.md);
[`reports/deployments/cleanup/20261127T044752Z/inventory-after-summary.md`](../reports/deployments/cleanup/20261127T044752Z/inventory-after-summary.md)).
Only the local, non-cloud validation was replayed in Phase 17, on 2026-11-28
([`agent-report-02-docs-A.md`](agent-runs/phase-17/agent-report-02-docs-A.md) items 1, 4, 5, 6 and 8):
`./scripts/check.sh` (exit 0, 12 of 12 gates passed), `sbt check`, `terraform fmt -check` and `terraform validate`
(no backend, no state), `bash -n` on the scripts, and `--help` (which only prints the header) of
`scripts/plan.sh`, `./scripts/check.sh`, `scripts/package.sh` and `scripts/smoke-test.sh`. The final test run also
ran `sbt clean check`
([`test-report.md`](agent-runs/phase-17/test-report.md)). Every other command on this page, including every
cloud-facing procedure, was **not replayed in Phase 17**; each procedure cites the archived run that last used it,
with its date.
The commands are copied from the script headers and [`scripts/README.md`](../scripts/README.md), which is the
reference for every option and exit code.

Related documents: [`docs/agents.md`](agents.md) (ownership, escalation, the deterministic floor),
[`infra/terraform/README.md`](../infra/terraform/README.md) (Terraform, approval flows, cost estimates),
[`docs/service-limits.md`](service-limits.md), [`docs/threat-model.md`](threat-model.md),
[`docs/demo-script.md`](demo-script.md).

---

## 1. Who runs what

| Action | Operator | Human gate | Script |
|---|---|---|---|
| Full non-cloud validation | anyone | none | `./scripts/check.sh` |
| Build the services image | anyone (from a clean commit) | none | `sbt dockerLocal` or `./scripts/package.sh` |
| Terraform plan | infra-engineer or human | human reviews the summary and signs the checksum | `scripts/plan.sh` |
| Deploy an approved plan | deploy-engineer, through `/deploy` | committed `plan-approval` record | `scripts/deploy.sh` |
| Smoke test | `deploy.sh`, `rollback.sh`, operators | none | `scripts/smoke-test.sh` |
| Automatic rollback of a failed in-progress deployment | deploy-engineer, inside `deploy.sh` | reported to the human | `scripts/rollback.sh --from-deploy` |
| Rollback of an accepted release | incident-responder, through `/rollback` | committed rollback approval record | `scripts/rollback.sh --approval-record` |
| Bounded pipeline run in the cloud | deploy-engineer, through `/run-pipeline` | committed pipeline approval record | `scripts/run-bounded-pipeline.sh` |
| Incident diagnosis | incident-responder, through `/incident` | escalation for data, security, destructive actions | read-only inspection |
| Cleanup inventory | deploy-engineer (exact `--dry-run` form only) | the permission prompt | `scripts/cleanup.sh --dry-run` |
| Cleanup execution | **the human architect only** | the human runs it in their own terminal | `scripts/cleanup.sh --execute` |

Sources: [`scripts/README.md`](../scripts/README.md) "Scripts, operators and command lines";
[`docs/agents.md`](agents.md) section 4 (lifecycle routing) and section 7 ("Gated operational scripts");
[`.claude/commands/`](../.claude/commands/).

### Environment variables (names only)

`AWS_PROFILE` (operator principal), `AWS_REGION`, `SCHOLARCHAIN_AWS_READONLY_PROFILE` (review plans and agent
inspection), `TF_VAR_budget_notification_email`, `TF_VAR_ingress_allowed_cidrs`, `SCHOLARCHAIN_SMOKE_API_KEY`,
`SCHOLARCHAIN_API_BASE_URL` (optional), `SCHOLARCHAIN_EXPERIMENT_API_KEY`, `SC_AWS_TIMEOUT`, `SC_TF_TIMEOUT`,
`TF_PLUGIN_CACHE_DIR`. Meanings are in [`scripts/README.md`](../scripts/README.md) "Environment variables (names
only)". Never print, log or commit their values.

### Human-owned prerequisites outside Terraform

- The Terraform state backend (separate bootstrap module,
  [`infra/terraform/bootstrap/state-backend/main.tf`](../infra/terraform/bootstrap/state-backend/main.tf)).
- The API domain and its public hosted zone ([`infra/terraform/README.md`](../infra/terraform/README.md) "Domain and
  hosted zone").
- The Voyage API key, written by the human into the Terraform-created secret before any apply with
  `embedding_provider = "voyage"` ([`scripts/README.md`](../scripts/README.md) "Human approval points", item 5a).

---

## 2. Deployment

The deployment path is: commit C, build the image at C, plan at C, human approval record (commit A, a child of C that
changes only the record), then `/deploy`. This order comes from the header of [`scripts/deploy.sh`](../scripts/deploy.sh).

### 2.1 Validate and build (commit C)

```text
./scripts/check.sh
sbt dockerLocal
```

`check.sh` runs 12 gates (constitution, hook regression cases, JSON parse, hook syntax, `sbt check`, dataset
validation, shell syntax, shellcheck, script self-tests, `terraform fmt`, `terraform validate`, experiment
self-tests) with no AWS credentials. G9 and G11 may download the pinned Terraform provider when no cache holds it
(header of [`scripts/check.sh`](../scripts/check.sh)).

- **Archived run:** 12 of 12 gates passed, finished 2026-11-26T23:04:25Z, at `d21424e` with a dirty tree
  ([`reports/deployments/phase-15-final/evidence/checks/20261126T223133Z-d21424efd82f/summary.json`](../reports/deployments/phase-15-final/evidence/checks/20261126T223133Z-d21424efd82f/summary.json)).
- **Replayed in Phase 17 (2026-11-28):** `./scripts/check.sh` exited 0 with `RESULT PASS all 12 gates passed`
  ([`agent-report-02-docs-A.md`](agent-runs/phase-17/agent-report-02-docs-A.md) item 8). Its Git-ignored results
  directory `target/check/20261128T224624Z-7533bfbb9891/` was later removed by the final test run's
  `sbt clean check`. `sbt dockerLocal` was not replayed in Phase 17.

### 2.2 Plan (infra-engineer or human)

```text
scripts/plan.sh --env course
```

This is the deploy-path plan with the S3 backend, from a clean tree. A review-only plan that cannot be deployed is
`scripts/plan.sh --env course --local-backend --readonly-profile --review-placeholders [--all-toggles]`.

The plan writes `infra/terraform/.terraform/plans/<env>/<stamp>-<variant>/` with `plan.tfplan`, `plan.txt`,
`plan.sha256`, `summary.json` and `metadata.json`. `plan.tfplan` holds input values: never commit or share it
([`scripts/README.md`](../scripts/README.md) "Generated evidence").

The human checks the summary: account and Region, add/change/destroy/replace counts, stateful-resource actions, IAM
changes, high-cost creations and capacity increases.

- **Archived run:** plan `infra/terraform/.terraform/plans/course/20261126T075225Z-defaults`, sha256
  `2fd39e49cb34476489d948a5345ae52aec36be10c682f43887a29d594c63fec3`, add 0, change 10, destroy 0, replace 9, created
  2026-11-26T07:52:44Z ([deployment report](../reports/deployments/20261126T075813Z-b4ac4421c8a4/deployment-report.md)
  "Preflight"; [`docs/agent-runs/phase-15/agent-report-114.md`](agent-runs/phase-15/agent-report-114.md)). The plan
  directory itself is Git-ignored and is not in the repository.
- **Not replayed in Phase 17.**

### 2.3 Approval record (human, commit A)

The human writes one file under `docs/agent-runs/phase-NN/` and commits it alone. Format (from the
[`scripts/deploy.sh`](../scripts/deploy.sh) header):

```text
environment: course
region: us-east-1
account_id: <12 digits>
git_sha: <40 hex, the plan metadata's git_sha>
plan_sha256: <64 hex>
cost_bound_usd: <number>
approved_by: <name>
stateful_deletions_approved: <N>   (only for a plan with N stateful deletions or replacements)
```

- **Archived record:** [`docs/agent-runs/phase-15/plan-approval-13.md`](agent-runs/phase-15/plan-approval-13.md)
  (cost bound USD 20), committed alone in `ebfff5d` (deployment report "Preflight").

### 2.4 Deploy (deploy-engineer through `/deploy`)

The orchestrator confirms the gates in [`.claude/commands/deploy.md`](../.claude/commands/deploy.md), then
deploy-engineer runs, as the whole tool call:

```text
scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/<run> --approval-record docs/agent-runs/phase-NN/plan-approval-<n>.md
```

`deploy.sh` gates, in order, each before any mutation: clean tree; plan made by `plan.sh` with the S3 backend from a
clean tree; plan checksum equals metadata and record; record committed, unmodified, matching environment, Region,
SHA, checksum and account; caller account equals the approved account; and gate 6, which refuses a plan that deletes
or replaces a stateful resource without `stateful_deletions_approved` and an interactive terminal. It then records
`pre-deploy-state.json` (the rollback target), pushes the image tagged with the approved SHA (immutable), applies the
approved plan file, waits for services, runs the smoke test, and on failure runs the rollback gate.

Evidence: `reports/deployments/<UTC stamp>-<sha12>/` with `deployment.json`, `pre-deploy-state.json`, `outputs.json`,
`deployed-images.json`, `smoke-test.json` and `apply.log`. The human commits it.

- **Archived run (last successful deployment):** 2026-11-26,
  [`reports/deployments/20261126T075813Z-b4ac4421c8a4/`](../reports/deployments/20261126T075813Z-b4ac4421c8a4/).
  Command as recorded:
  `scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261126T075225Z-defaults --approval-record docs/agent-runs/phase-15/plan-approval-13.md`.
  Result SUCCEEDED; apply `9 added, 7 changed, 9 destroyed`; image digest
  `sha256:a9d266bc482fd000ccc0694776e2025cb993a9819c97d7da8ab703d8d2a52d51`; 77 of 77 smoke checks passed; no rollback
  ([`deployment.json`](../reports/deployments/20261126T075813Z-b4ac4421c8a4/deployment.json);
  [release record](../reports/releases/20261126T075813Z-b4ac4421c8a4.md)).
- **Track record:** 27 deployment records, all bound to an approved plan; 20 SUCCEEDED and 7 failures kept
  ([`docs/evaluation.md`](evaluation.md) section 7). Section 5 below lists the failures.
- **Not replayed in Phase 17.**

---

## 3. Smoke tests

`deploy.sh` runs the smoke test itself. An operator can run it alone (read-only AWS calls plus API calls):

```text
scripts/smoke-test.sh --env course --expect-sha <sha> --outputs-file reports/deployments/<D>/outputs.json [--evidence-dir DIR] [--scan-poll-seconds N] [--scan-wait-seconds N]
```

`rollback.sh` uses the ECS-only form:
`scripts/smoke-test.sh --env course --expect-sha SHA --ecs-only --cluster NAME --services a,b`
(header of [`scripts/smoke-test.sh`](../scripts/smoke-test.sh)).

| Group | What it checks |
|---|---|
| R1-R4 | image tag equals the expected SHA; the tag exists in ECR; the scan of the image ECS runs is COMPLETE with 0 CRITICAL findings; every task definition and running revision uses the SHA |
| S1-S6 | DynamoDB tables ACTIVE with point-in-time recovery; bucket public access blocks; vector indexes and dimension; queues reachable; state machines ACTIVE |
| H1-H4 | 401 without a key; 404 for an unknown job; ALB targets healthy; every API served a request |
| Q1, Q2 | one bounded `POST /v1/query` (SYNC) returns 200, not abstained; every cited evidence ID is in `evidenceIds` |
| E1, X1 | `GET /v1/evidence/{id}?bundleId=...` returns 200 with provenance; `GET /v1/explain/{queryId}` returns the executed plan within the configured bounds |
| I1, I2, ERR | idempotent replay returns the same queryId and answer hash; 409 `IDEMPOTENCY_CONFLICT`; 400 `INVALID_REQUEST` for a blank question |

- **Archived run:** 77 results, 0 failures, `checkedAt` 2026-11-26T08:03:36Z
  ([`smoke-test.json`](../reports/deployments/20261126T075813Z-b4ac4421c8a4/smoke-test.json)). Q1 asked "Who are the
  top 5 researchers with the most distinct coauthors between 2015 and 2026?" and returned query
  `qry-59aca681-8964-4a5a-97a3-5beea7442cff` with 5 claims, bundle
  `bundle-4c53942e00def8e631840cbb72f035c60913705e824f97658bf33ff779001d92`; E1 fetched evidence
  `ev-73eb6d76a246169b86ab87533382977e322e63534cafb2a0811cb30657434116`.
- **Not replayed in Phase 17.**

---

## 4. Bounded pipeline runs

### 4.1 Cloud run (deploy-engineer through `/run-pipeline`)

```text
scripts/run-bounded-pipeline.sh --env course --approval-record <file> --outputs-file reports/deployments/<D>/outputs.json
```

The run needs its own committed approval record (run ID, expiry, outputs checksum, Neptune opt-in, cost bound). It
waits at most `--max-wait-minutes` (default 770). The Neptune-only diagnostics form is
`scripts/run-bounded-pipeline.sh --env course --neptune-load-only --approval-record <file> --outputs-file reports/deployments/<D>/outputs.json [--dry-run]`
([`scripts/README.md`](../scripts/README.md)). Evidence: `reports/deployments/pipeline-runs/<stamp>-<sha12>-<run_id>/run-manifest.json`.

- **Archived run (last successful):** p15-10k-07, 2026-11-26, 1 h 21 min 15 s, script exit 0, Neptune loaded 195,491
  nodes and 491,875 relationships
  ([run report](../reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-report.md)).
- **Track record:** 16 run directories, 3 SUCCEEDED and 13 FAILED ([`docs/evaluation.md`](evaluation.md) section 7).
- **Not replayed in Phase 17.**

### 4.2 Local run (no cloud)

```text
scripts/run-bounded-pipeline.sh --local
```

It runs Hadoop, entity resolution and Spark on the committed samples with no AWS access and writes
`target/bounded-pipeline/<stamp>/run-manifest.json` (Git-ignored).

- **Last recorded run:** exit 0 on 2026-11-12, manifest `target/bounded-pipeline/20261112T194053Z/run-manifest.json`
  (not committed; recorded in [`docs/agent-runs/phase-13/gate-summary.md`](agent-runs/phase-13/gate-summary.md)
  line 38).
- **Not replayed in Phase 16 or Phase 17.** The Phase 17 human decision records this final-gate item as not performed
  ([`decision-01-scope.md`](agent-runs/phase-17/decision-01-scope.md)).

---

## 5. Common failures

Each row is a failure that happened in an archived run. "Fix" names what changed and who owned it, as recorded.

### 5.1 Deployment

| Symptom (deploy.sh result, exit) | Cause | Evidence (date) | Fix and owner |
|---|---|---|---|
| `APPLY_FAILED`, exit 30; 180 of 280 resources created; S3 `InvalidTag` on 7 buckets | bucket `Purpose` tag values contained characters S3 refuses; local plans, checkov and `terraform validate` do not catch it | [Phase 14 deploy 1](../reports/deployments/20261115T194642Z-c5b5694d5024/deployment-report.md) (2026-11-15) | diagnosis routed to infra-engineer (report line 33); the next deploy applied in full ([Phase 14 deploy 2](../reports/deployments/20261115T233002Z-2c20dbd83351/deployment-report.md)). Release record: NOT RELEASED ([release record](../reports/releases/20261115T194642Z-c5b5694d5024.md)) |
| `VERIFICATION_FAILED_NO_ROLLBACK_TARGET`, exit 50; only `R2:scan` failed ("CRITICAL findings: unknown") | the tag named an OCI image index; ECR scanned the child image manifest, and the check queried the tag | [Phase 14 deploy 2](../reports/deployments/20261115T233002Z-2c20dbd83351/deployment-report.md) (2026-11-15); [`scripts/README.md`](../scripts/README.md) "Image scan check R2:scan" | the check now resolves the linux/amd64 child manifest and polls a bounded wait (Phase 14 repair 08, infra-engineer) |
| `VERIFICATION_FAILED_NO_ROLLBACK_TARGET` or `ROLLED_BACK`, exit 50; the smoke query abstained (`OUTPUT_INVALID`, retry skipped because the deadline would be exceeded) | query time limits too tight for synthesis plus audit writes | [services deploy 2](../reports/deployments/20261118T214058Z-77bd7d228376/deployment-report.md) (2026-11-18); [deploy 3](../reports/deployments/20261119T013909Z-539dba9b5dc2/deployment-report.md) and [deploy 4](../reports/deployments/20261119T040908Z-f54ce9e35303/deployment-report.md) (2026-11-19) | time limits raised to min 23 s, default 25 s, max 45 s (Phase 14 repair 36; config comment lines 355-362 of [`infra/config/scholarchain-config-course.yaml`](../infra/config/scholarchain-config-course.yaml)) |
| `ROLLBACK_FAILED`, exit 61; rollback stopped on its first service with AccessDenied | the service-rollback role lacked `iam:PassRole` on the ECS execution role | [Phase 14 services deploy 3](../reports/deployments/20261119T013909Z-539dba9b5dc2/deployment-report.md) (2026-11-19) | IAM fixed (repairs 32-33, infra-engineer); first successful automatic rollback in the next deploy ([deploy 4](../reports/deployments/20261119T040908Z-f54ce9e35303/deployment-report.md)); test `infra/terraform/tests/service_rollback_passrole.tftest.hcl` |
| `APPLY_FAILED`, exit 30; 46 of 49 actions done; CloudWatch `PutDashboard` refused | invalid dashboard widget metrics | [Phase 15 deploy 1](../reports/deployments/20261123T224734Z-cf94167280aa/deployment-report.md) (2026-11-23) | dashboard metrics nesting fixed in commit `f8b4c93` (2026-11-23), which also added `infra/terraform/tests/dashboard_body.tftest.hcl` |
| `ROLLBACK_FAILED`, exit 61; X1 and H4 failed with explain 504 (2,678 ms); rollback executions all succeeded but the verification saw query-worker still IN_PROGRESS 8 s before it completed | explain time limit 2,500 ms too tight for a storage-cold first request; rollback verification does not wait for the last rollout | [Phase 15 deploy 3](../reports/deployments/20261124T041017Z-5960e0592a53/deployment-report.md) (2026-11-24); [incident](incidents/2026-11-24-deploy3-explain-504.md) | explain limit raised to 6,000 ms (Phase 15 work order 24); config lines 460-474 |
| After any rollback: Terraform state names the newer task definitions while services run the older ones | `rollback.sh` changes ECS only | [Phase 14 deploy 4 report](../reports/deployments/20261119T040908Z-f54ce9e35303/deployment-report.md) "Current state" | a reviewed plan of a fixed commit before the next deploy |

### 5.2 Bounded pipeline

| Symptom | Cause | Evidence (date) | Fix |
|---|---|---|---|
| FAILED before start: `StartExecution` refused | caller lacked `kms:GenerateDataKey` | [p14-sample-01](../reports/deployments/pipeline-runs/20261116T203052Z-52d6529830b0-p14-sample-01/run-report.md) (2026-11-16) | IAM (infra-engineer) |
| FAILED at CreateCluster: `Specified application: Hadoop is invalid.` | `emr-spark-8.1.0` does not offer Hadoop as an application | [p14-sample-02](../reports/deployments/pipeline-runs/20261117T005933Z-42dd358cf529-p14-sample-02/run-report.md) (2026-11-17) | request `["Spark"]` only; the Hadoop runtime is still installed ([`infra/terraform/README.md`](../infra/terraform/README.md) lines 257-270) |
| FAILED at CreateCluster: EMR log-encryption KMS permission | caller role lacked KMS permission for EMR logs | [p14-sample-03](../reports/deployments/pipeline-runs/20261117T043331Z-17b1a376b497-p14-sample-03/run-report.md) (2026-11-17) | IAM (infra-engineer) |
| Cluster never left STARTING; terminated with a validation error | EMR-managed security groups had no egress rule | [p14-sample-04](../reports/deployments/p14-sample-04-pipeline/pipeline-run-report.md) (2026-11-17) | egress rule (plan `6baae8a8`, per [p14-sample-05](../reports/deployments/p14-sample-05-pipeline/pipeline-run-report.md)) |
| Entity-resolution step FAILED after 8 min 15 s, no FailureDetails | 10 GiB ER heap on the 16 GiB primary; instance-controller restart sent SIGTERM (ret 143) | [p15-10k-01](../reports/deployments/pipeline-runs/20261124T010517Z-0cf78956af9b-p15-10k-01/run-report.md) (2026-11-24); [incident](incidents/2026-11-24-p15-10k-01-er-step-failure.md) | ER heap 6 GiB for 10K (`er_jvm_max_heap_gib_by_input`, [`infra/terraform/variables.tf`](../infra/terraform/variables.tf) lines 927-934) |
| NameIndexLoad exit 4: 1,961 NOT_ACCEPTED rejects over `--max-rejects 0` | 1,961 non-accepted assignments counted against a zero-reject bound | [p15-10k-02](../reports/deployments/pipeline-runs/20261124T065527Z-e1442f07fe82-p15-10k-02/run-report.md) (2026-11-24) | counted as policy exclusions; p15-10k-03 then passed NameIndexLoad with 1,961 exclusions, all CONFLICT, 0 rejected |
| EmbedEnqueue or NeptuneLoad exit 4: `LOAD_EXPORT_OVER_LIMIT` | export above `storageRuntime.load.maxRecords` (1,000,000 then) | [p15-10k-03](../reports/deployments/pipeline-runs/20261124T100413Z-9ab70a8004d5-p15-10k-03/run-report.md) (2026-11-24); [p15-10k-05](../reports/deployments/pipeline-runs/20261125T064433Z-1948e70bdbdb-p15-10k-05/run-report.md) (2026-11-25) | bound raised to 1,500,000 (config lines 125-139) |
| EmbedWork exit 4: 35 dead letters | Titan V2 throttled at 60 requests per minute (quota not adjustable) | [p15-10k-04](../reports/deployments/pipeline-runs/20261124T203451Z-e254e0bd2126-p15-10k-04/run-report.md) (2026-11-24) | embeddings moved to Voyage `voyage-4-lite` (Phase 15 decision-14) |
| NeptuneLoad exit 6: `LOAD_CANCELLED_DUE_TO_ERRORS` | Neptune bulk load out of memory on db.t4g.medium | [p15-10k-06](../reports/deployments/pipeline-runs/20261125T191648Z-a25f84bf522e-p15-10k-06/run-report.md) (2026-11-25) | new graph generation on db.r8g.large ([`infra/terraform/README.md`](../infra/terraform/README.md) "Replacing the graph") |
| A later run with `neptune_load: true` is refused at the lock gate | the graph lock is put-if-absent and never released after a successful load | [p15-10k-07](../reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-report.md) "NeptuneLoad" | human-approved graph reset ([`infra/terraform/README.md`](../infra/terraform/README.md) "Replacing the graph: human procedure") |

### 5.3 Experiments and cleanup

| Symptom | Cause | Evidence (date) | Fix |
|---|---|---|---|
| Experiment run FAILED: "list-instance-groups failed" | runner collection error | [`c-p15-10k-05-r1` run record](../experiments/c-embedding-backlog/raw/c-p15-10k-05-r1/run-record.json) (2026-11-26) | kept as a failed run; `c-p15-10k-05-r2` collected the same source run |
| `cleanup.sh --execute` exit 80 at X2 | ECS task-definition normalization drift planned replacements | [`reports/deployments/cleanup/20261127T004812Z/`](../reports/deployments/cleanup/20261127T004812Z/) (2026-11-27) | X2 tolerates task-definition replacements only (work orders 128 and 130; review-report-43) |
| `cleanup.sh --execute` exit 30 at X3; 347 of 350 destroyed; S3 Vectors `DeleteIndex` AccessDenied | the removed deny statement had probably not propagated (inference) | [`reports/deployments/cleanup/20261127T041036Z/`](../reports/deployments/cleanup/20261127T041036Z/); [`agent-report-147.md`](agent-runs/phase-15/agent-report-147.md) lines 10-13 (2026-11-27) | the human ran a targeted destroy of the last 3 addresses in their own terminal. **Do not re-run `--execute` after a partial destroy**: X2 would plan the re-creation of everything destroyed (same source, line 13) |
| Destroy may fail with DependencyViolation on the VPC | an EMR-created VPC endpoint (`NOT-TERRAFORM`) | `scripts/cleanup.sh` header (T7) | listed by T7; removal is a pending human decision |

---

## 6. Rollback

### 6.1 Automatic rollback of a failed in-progress deployment (deploy-engineer)

`deploy.sh` writes `VERIFICATION_FAILED` and calls:

```text
scripts/rollback.sh --env course --state-file reports/deployments/<id>/pre-deploy-state.json --reason "<text>" --from-deploy <deployment-id>
```

The rollback gate requires a `deployment.json` with result `VERIFICATION_FAILED` recorded within 2 hours, and the
failed revision live in ECS. Each service is moved back through the service-rollback state machine
(`ecs:UpdateService` with cluster, service and task definition only), then `smoke-test.sh --ecs-only` runs (header of
[`scripts/rollback.sh`](../scripts/rollback.sh)).

- **Archived runs:** ROLLED_BACK on 2026-11-19
  ([Phase 14 deploy 4](../reports/deployments/20261119T040908Z-f54ce9e35303/deployment-report.md)); rollback
  executions succeeded but the verification failed on timing on 2026-11-24
  ([Phase 15 deploy 3](../reports/deployments/20261124T041017Z-5960e0592a53/deployment-report.md)); failed on IAM on
  2026-11-19 ([Phase 14 deploy 3](../reports/deployments/20261119T013909Z-539dba9b5dc2/deployment-report.md)).
- **Not replayed in Phase 17.**

### 6.2 Rollback of an accepted release (incident-responder through `/rollback`)

1. The human approves the rollback and commits a record (format from the `rollback.sh` header):

   ```text
   environment: <env>
   region: <state file region>
   account_id: <state file account>
   rollback_deployment_id: <state file deploymentId>
   rollback_state_sha256: <sha256 of the state file>
   approved_by: <name>
   ```

2. The orchestrator checks the gates in [`.claude/commands/rollback.md`](../.claude/commands/rollback.md): approval,
   a target with a release record under `reports/releases/`, and a non-destructive change.
3. incident-responder may first run the read-only dry run:
   `scripts/rollback.sh --env course --state-file <file> --reason "<text>" --dry-run`
4. Then:
   `scripts/rollback.sh --env course --state-file reports/deployments/<id>/pre-deploy-state.json --reason "<text>" --approval-record <committed file>`
5. Afterwards Terraform state still names the newer revision. Follow with a reviewed plan of the previous or a fixed
   commit.

- **Archived runs: none.** No rollback approval record exists in the repository (`git ls-files | grep -i
  rollback-approval` is empty on 2026-11-28). This path was never executed in the cloud. Its gate logic is covered by
  `scripts/tests/test-rollback-target-lib.sh`.
- The rollback target of the last deployment was revision `:25` (image `7a29e24...`) for all 6 services
  ([deployment report](../reports/deployments/20261126T075813Z-b4ac4421c8a4/deployment-report.md) "Rollback"). The
  environment is now destroyed, so there is nothing to roll back.

---

## 7. Incident escalation

Escalation rules come from [`docs/agents.md`](agents.md) section 5. Every escalation stops autonomous work, returns a
report and waits for the human architect.

| Trigger | Who acts | What is allowed |
|---|---|---|
| Failed deployment verification | deploy-engineer, automatically | `rollback.sh --from-deploy` for its own deployment only; report to the human |
| Incident on an accepted release (`/incident`) | incident-responder | read-only diagnosis; incident report under `docs/incidents/`; approved rollback only |
| Data destruction (S3, DynamoDB, Neptune, vector indexes, raw results, evidence) | nobody; blocked by hooks and permissions | report the exact resources and impact; the human decides and executes |
| Security change (IAM, KMS, Secrets Manager, network exposure, authentication, MCP or permission settings, hooks) | the owner authors it; code-reviewer reviews | human approval before apply or ratification |
| Terraform apply | deploy-engineer, only through the approved deployment script | human-reviewed plan checksum, account, Region and cost |
| Expensive scale change | encoded in Terraform variables or experiment manifests | human approval with a cost estimate; direct CLI scaling is blocked |
| Ambiguous or missing ownership; floor weakening | nobody guesses | `BLOCKED-ON` the human architect |

Incident reports must mark each finding VERIFIED or UNVERIFIED and keep the original diagnosis when an addendum
changes it. Two examples: [`docs/incidents/2026-11-24-deploy3-explain-504.md`](incidents/2026-11-24-deploy3-explain-504.md)
and [`docs/incidents/2026-11-24-p15-10k-01-er-step-failure.md`](incidents/2026-11-24-p15-10k-01-er-step-failure.md)
(Addendum A refutes the first OOM hypothesis).

---

## 8. Cleanup

### 8.1 Inventory (deploy-engineer may run this exact form only)

```text
scripts/cleanup.sh --env course --dry-run [--var-file <file>.tfvars]...
```

The whole tool call must be exactly this form: no wrapper, assignment, pipe, redirection or extra flag
([`docs/agents.md`](agents.md) section 7, "Gated operational scripts"). It performs only read calls and writes
`reports/deployments/cleanup/<stamp>/inventory-before.txt` (sections T1-T7: state, tagged resources, EMR and
executions, bucket versions, categories, certificate and DNS records, VPC endpoints).

- **Archived runs:** baseline before any deployment, 2026-11-12
  ([`reports/deployments/cleanup/20261112T203910Z/inventory-before.txt`](../reports/deployments/cleanup/20261112T203910Z/inventory-before.txt));
  after-inventory, 2026-11-27T04:47:55Z, command
  `scripts/cleanup.sh --env course --dry-run --var-file infra/terraform/environments/course.tfvars`, RESULT PASS
  ([`reports/deployments/cleanup/20261127T044752Z/`](../reports/deployments/cleanup/20261127T044752Z/)).
- **Not replayed in Phase 17.**

### 8.2 Execution (the human architect only)

```text
scripts/cleanup.sh --env course --execute --confirm course/<account-id> [--var-file FILE]...
```

Requirements: an interactive terminal, `--confirm` equal to `<env>/<caller account>`, and a clean tree with all
evidence committed (exit 20 otherwise). Steps: X1 stops pipeline executions, EMR clusters and pipeline tasks; X2 plans
and applies `cleanup_mode=true` to lift protections and refuses (exit 80) any delete or replacement except tolerated
task-definition replacements; X3 plans and applies the destroy; X4 lists what remains (header of
[`scripts/cleanup.sh`](../scripts/cleanup.sh)).

What cleanup keeps on purpose: the remote-state bucket (bootstrap module), the data KMS key during its 7-day deletion
window, the human-owned hosted zone and domain, and task-definition revisions (`skip_destroy`).

- **Archived runs:** first execute refused at X2 on 2026-11-27 (`20261127T004812Z`); second execute on 2026-11-27
  (`20261127T041036Z`) destroyed 347 of 350 addresses and stopped at X3; the human then destroyed the last 3 with a
  targeted destroy ([`agent-report-147.md`](agent-runs/phase-15/agent-report-147.md) lines 6-13).
- **Final state:** 0 managed resources in Terraform state; nothing billing by the hour; about USD 1.50 per month kept
  on purpose (state key and hosted zone); data KMS key pending deletion until 2026-12-04T04:43:36Z; an untagged IAM
  role `ScholarChain` and the Container Insights log group remain outside Terraform
  ([inventory-after-summary.md](../reports/deployments/cleanup/20261127T044752Z/inventory-after-summary.md)).
- **Not replayed in Phase 17.** There is nothing left to clean up.

---

## 9. Evidence archiving

```text
scripts/archive-evidence.sh --kind deployment --id <id> --plan-dir <dir>... --check-dir <dir>
```

See the script header for every source. Archived run: `phase-15-final`, created 2026-11-27T00:18:17Z
([`reports/deployments/phase-15-final/evidence/archive.json`](../reports/deployments/phase-15-final/evidence/archive.json)).
Not replayed in Phase 17.
