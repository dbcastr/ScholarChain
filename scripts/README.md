# ScholarChain operational and reproducibility scripts

Owner: infra-engineer. These scripts are the only reproducibility interface of the project: the
README reproduction steps and the final demonstration call them, and there is no CI workflow
(human decision, 2026-11-11). Terraform details, the deployment and pipeline approval flows, and
the cost estimates are in `infra/terraform/README.md`.

Every script uses bash strict mode (`set -euo pipefail`, IFS of newline and tab), prints greppable
step markers (`==> [<script>] STEP ...`) and one final `==> [<script>] RESULT PASS|FAIL ...`
line, exits with the codes of `scripts/lib/common.sh`, puts a timeout on every cloud call, retries
only idempotent reads, prompts for nothing, and never prints a secret, credential or profile value.
Each script's header comment is its full reference (`scripts/<name>.sh --help` prints it).

## Scripts, operators and command lines

| Script | Operator | Cloud | Command line |
|---|---|---|---|
| `check.sh` | anyone | none | `./scripts/check.sh` |
| `package.sh` | anyone | none (local Docker) | `./scripts/package.sh` |
| `plan.sh` | infra-engineer, human | reads only (plan) | `scripts/plan.sh --env course --local-backend --readonly-profile --review-placeholders [--all-toggles]` (review); `scripts/plan.sh --env course` (deploy path, S3 backend) |
| `deploy.sh` | deploy-engineer | writes (apply, push) | `scripts/deploy.sh --env course --plan-dir <plan dir> --approval-record docs/agent-runs/phase-NN/plan-approval.md` |
| `smoke-test.sh` | deploy.sh, rollback.sh, operators | reads + API calls | `scripts/smoke-test.sh --env course --expect-sha <sha> --outputs-file reports/deployments/<D>/outputs.json [--evidence-dir DIR]` |
| `rollback.sh` | deploy-engineer (own failed deployment), incident-responder | writes (state machine) | `scripts/rollback.sh --env course --state-file reports/deployments/<D>/pre-deploy-state.json --reason "<text>" --approval-record <file>` (or `--dry-run`) |
| `run-bounded-pipeline.sh` | deploy-engineer (cloud); module and test agents (`--local`) | writes (cloud mode) | `scripts/run-bounded-pipeline.sh --local`; `scripts/run-bounded-pipeline.sh --env course --approval-record <file> --outputs-file reports/deployments/<D>/outputs.json` |
| `run-experiment.sh` | experiment-engineer | reads + API calls | `scripts/run-experiment.sh --validate-manifest experiments/<id>/manifest.json`; `scripts/run-experiment.sh --manifest experiments/<id>/manifest.json --approval-record <file> --outputs-file <file> [--pipeline-run-manifest <file>] [--dry-run]` |
| `archive-evidence.sh` | deploy-engineer, experiment-engineer | none, or GetMetricData reads | `scripts/archive-evidence.sh --kind deployment --id <id> --plan-dir <dir>... --check-dir <dir>` (see its header for every source) |
| `cleanup.sh` | human architect (`--execute`); deploy-engineer (`--dry-run` inventory only) | reads (dry run); writes (execute) | `scripts/cleanup.sh --env course --dry-run`; `scripts/cleanup.sh --env course --execute --confirm course/<account> [--var-file FILE]...` |

The PreToolUse guard binds the gated scripts (deploy, rollback, cleanup, cloud
run-bounded-pipeline, run-experiment, archive-evidence) to their operators
(`docs/agents.md` section 7, D4).

## Environment variables (names only)

| Name | Used by | Purpose |
|---|---|---|
| `SCHOLARCHAIN_AWS_READONLY_PROFILE` | `plan.sh --readonly-profile` | AWS profile of the read-only principal for review plans (value never printed) |
| `AWS_PROFILE` | deploy, rollback, cloud pipeline, run-experiment, archive-evidence (metrics), cleanup, smoke-test | the operator's principal (deployment or pipeline-operator role for writes) |
| `TF_VAR_budget_notification_email` | `plan.sh`, `deploy.sh`, `cleanup.sh --execute` | budget alert address (sensitive; redacted in plans) |
| `TF_PLUGIN_CACHE_DIR` | `plan.sh`, `check.sh` (optional) | provider cache |
| `SCHOLARCHAIN_SMOKE_API_KEY` | `smoke-test.sh` (and `deploy.sh` when services and ingress are on) | bearer API key of the smoke-test principal; sent to curl on stdin |
| `SCHOLARCHAIN_API_BASE_URL` | `smoke-test.sh`, `deploy.sh` (services and ingress on), `run-experiment.sh` (query-load) | `https://<host>` that the ALB certificate names |
| `SCHOLARCHAIN_EXPERIMENT_API_KEY` | `run-experiment.sh` (query-load) | bearer API key of the experiment principal; sent to curl on stdin |
| `SC_AWS_TIMEOUT`, `SC_TF_TIMEOUT` | all (optional) | per-call AWS CLI timeout (default 120 s) and Terraform timeout (default 3600 s) |

## Human approval points

1. **Terraform plan** (`plan.sh`): the human reviews the printed summary (target account and
   Region, add/change/destroy/replace counts, stateful-resource actions, IAM changes, high-cost
   creations) and signs the plan checksum in `docs/agent-runs/phase-NN/plan-approval.md`
   (committed alone). `deploy.sh` refuses without it.
2. **Deployment** (`deploy.sh`): clean tree, S3-backend plan from a clean tree, checksum, record,
   account and Region gates. Cost bound in the record.
3. **Pipeline run**: one committed record per run (`run_id`, expiry, outputs checksum, Neptune
   opt-in); `infra/terraform/README.md`.
4. **Experiment run** (`run-experiment.sh`): one committed record per run binding the manifest's
   sha256, the commit, the account, the Region, the cost bound, `approved_by` and an expiry
   (`infra/terraform/README.md` "Human approval flow for an experiment run"). For kind
   `failure-recovery` the record may also carry the optional key `failure_trigger`: 1-64
   characters of `[A-Za-z0-9._-]` naming the approved safe failure the human triggers during the
   window (recorded as `runIds.failureTrigger`, never executed; refused for other kinds).
5. **Rollback** of an accepted release: a committed record bound to the state file's checksum.
6. **Cleanup** `--execute`: the human runs it in an interactive terminal with
   `--confirm <env>/<account>`, from a clean tree (evidence committed).

## Generated evidence

| Path | Written by | Tracked |
|---|---|---|
| `target/check/<stamp>-<sha12>/{check.log,summary.json}` | `check.sh` | no (Git-ignored) |
| `target/package/<stamp>-<sha12>/{package-manifest.json,SHA256SUMS,build.log}` | `package.sh` | no |
| `infra/terraform/.terraform/plans/<env>/<stamp>-<variant>/{plan.tfplan,plan.log,plan.txt,plan.sha256,summary.json,metadata.json}` | `plan.sh` | no (`plan.tfplan` holds input values: never commit or share) |
| `reports/deployments/<stamp>-<sha12>/{deployment.json,pre-deploy-state.json,outputs.json,deployed-images.json,smoke-test.json,apply.log}` | `deploy.sh`, `smoke-test.sh` | committed by the human |
| `reports/deployments/pipeline-runs/<stamp>-<sha12>-<run_id>/run-manifest.json` | cloud `run-bounded-pipeline.sh` | committed before the next run |
| `target/bounded-pipeline/<stamp>/run-manifest.json` | `run-bounded-pipeline.sh --local` | no |
| `experiments/<id>/raw/<run_id>/` | `run-experiment.sh` | committed before the next run (immutable) |
| `reports/deployments/<id>/evidence/`, `experiments/<id>/evidence/<archive>/` | `archive-evidence.sh` | committed by the operator's phase |
| `reports/deployments/cleanup/<stamp>/` | `cleanup.sh` | committed by the human |

## Known limitation: readiness through the ALB is inferred (accepted)

Human decision 2026-11-11 (Phase 13 repair 01): the ALB routes only `/v1/...` paths, so the
services' `/readyz` is not reachable from outside, and the target-group health check stays on
`/healthz`. `smoke-test.sh` therefore reports **health** as the ALB target health of each API
target group (H3; the ALB's own `/healthz` probes) and **readiness** as the requests the four
APIs actually served through the ALB (H4: query-api Q1, jobs-api H2, evidence-api E1, explain-api
X1). No readiness route is exposed for the smoke test. What this does not catch: a task that is
live but not ready passes H3 and fails only when one of those requests fails; graph-api serves no
smoke request, so its readiness is not checked (H3 only); and a dependency used only by other
requests can be broken without failing the smoke test. A routed readiness path or a `/readyz`
target-group health check would be a reviewed network-exposure change.

## Rollback behavior

- `deploy.sh` records the live task definition of every service before it applies
  (`pre-deploy-state.json`; an unreadable state stops the deployment). If the services do not
  settle or the smoke test fails, it writes `VERIFICATION_FAILED` and calls
  `rollback.sh --from-deploy`, which rolls each changed service back to its recorded revision
  through the service-rollback state machine (desired counts unchanged) and re-verifies the
  previous image tag. A first deployment has no previous revision; it ends
  `VERIFICATION_FAILED_NO_ROLLBACK_TARGET` (exit 50) for a human decision.
- Terraform state still names the newer revisions after a rollback: the follow-up is a reviewed
  plan of the previous or a fixed commit.
- A rollback of an accepted release needs a committed human record (incident-responder).
- The pipeline, experiments and archives change no deployed service; a failed run is recorded
  (status FAILED), never deleted.

## Offline self-tests

`scripts/tests/run-script-tests.sh` (gate G9 of `check.sh`) runs `scripts/tests/test-*.sh`. The
harness (`scripts/tests/lib/harness.sh`) puts stub `aws` and `curl` (`scripts/tests/stubs/`)
first on PATH, removes AWS credentials and the git repository-selection variables (`GIT_DIR`,
`GIT_WORK_TREE`, `GIT_INDEX_FILE`, ...), and refuses to run if a real `aws` or `curl` would
resolve. The tests cover:

- `smoke-test.sh` (`test-smoke-test.sh`): the pass path; a claim citing evidence outside the
  bundle; an evidence fetch failure; a duplicate created on replay, without the replay header,
  with the header but a new queryId, and with the header but another answer hash; a key reuse
  with another body that is accepted or gets the wrong error code; an executed plan beyond the
  configured bounds or without a plan; a wrong status on the error path; a missing API key;
  services off; an unhealthy target; the key never printed; every HTTP call with a timeout.
- `scripts/lib/experiment.sh` (`test-experiment-lib.sh`): the manifest contract, the optional
  `failure_trigger` key, the raw-result secret scan, and the run guard (a FAILED
  `run-record.json` with reason and times after a `set -e` failure, an `sc_die`, a failed
  command substitution, SIGTERM and SIGHUP; background clients stopped; nothing written before
  the raw directory exists or into an existing one), plus a static check that the runner is
  wired to the guard, and the clean-tree gate (exit 20) on a throwaway repository, also with a
  decoy `GIT_DIR`, `GIT_WORK_TREE` and `GIT_INDEX_FILE` exported.
- `scripts/lib/evidence.sh` and the shared secret scan (`test-evidence-lib.sh`): source
  confinement per option (outside the repository, wrong root, `..`, a symbolic link as the last
  or an intermediate component, with or without a trailing slash), links among listed files
  refused rather than skipped, credential and token file names, registry auth values, a scan
  that fails closed on unreadable files and reads past NUL bytes, and a `SHA256SUMS` that covers
  a nested `SHA256SUMS` and never lists itself, also when written a second time.
- `scripts/lib/metrics.sh` (`test-metrics-lib.sh`): query numbering and the GetMetricData export
  of a response larger than 131072 bytes (the single-argument limit), and a failed call.
- `test-script-docs.sh`: the documentation claims that the code must keep true (the plugin
  cache path of `check.sh` and its Git-ignore entry, the readiness limitation, the
  `failure_trigger` key in the three documents that describe the record).

They never execute a gated script.
