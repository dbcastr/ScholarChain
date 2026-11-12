# Phase 13 work order

Owning agent: `infra-engineer` (`scripts/**`, `infra/**`, optional `.github/workflows/**`). Script operators for the guard-bound scripts: `experiment-engineer` (`run-experiment.sh`, `archive-evidence.sh`) and `deploy-engineer` (`archive-evidence.sh`, the exact `cleanup.sh --dry-run` form). Reviewer: `code-reviewer` (read-only). Gate: the human architect. Source: the course specification, "Phase 13: create reproducible build, deployment, and experiment automation".

## Work order (verbatim from the specification)

```text
Use the infra-engineer agent to create or finalize the source-controlled automation under scripts/ and any optional GitHub Actions workflows that call those scripts.

Required scripts or equivalent commands:

1. scripts/check.sh
- Validate agent constitution files and JSON configuration.
- Run hook syntax checks.
- Run scalafmt check, sbt Test/compile, sbt test, contract validation, schema validation, and shell syntax checks.
- Run Terraform format and validate.
- Exit nonzero on any failed gate.

2. scripts/package.sh
- Build Hadoop and Spark artifacts.
- Build required service images.
- Record checksums and image tags derived from the Git commit SHA.

3. scripts/plan.sh
- Run Terraform plan for the selected environment.
- Record plan file, plan checksum, commit SHA, target account and Region, and a summary of add, change, destroy, IAM, and stateful-resource actions.
- Never apply automatically.

4. scripts/deploy.sh
- Refuse a dirty tree.
- Require an explicitly approved plan checksum or the documented human-approval mechanism.
- Apply or invoke the approved deployment path exactly as documented.
- Record deployed image digests and revisions.

5. scripts/smoke-test.sh
- Check health and readiness.
- Run a bounded researcher query.
- Fetch evidence for at least one returned claim.
- Verify idempotency and one expected error path.

6. scripts/run-bounded-pipeline.sh
- Run or submit the approved bounded Hadoop and Spark pipeline.
- Record dataset snapshot, run IDs, configuration, and output locations.

7. scripts/run-experiment.sh or an equivalent manifest-driven command
- Execute only approved experiment manifests.
- Record commit SHA, resource limits, start and end times, Region, and metric locations.

8. scripts/archive-evidence.sh
- Gather test reports, plan checksum, image digests, run manifests, selected CloudWatch metric exports, experiment outputs, and release metadata into a versioned evidence directory or approved S3 prefix.

9. scripts/cleanup.sh
- List resources targeted for removal.
- Require the documented human confirmation for destructive actions.
- Preserve required state, logs, or final reports according to the cleanup policy.

Automation requirements:
- Bash strict mode or an equivalently strict scripting language configuration.
- No secrets in source control or command output.
- Timeouts on cloud operations.
- Retry only safe idempotent actions.
- Greppable step markers and explicit exit codes.
- Commands must work from a clean checkout after documented prerequisites are installed.
- Optional GitHub Actions may call these scripts, but the scripts remain the authoritative reproducibility interface.

Run every non-destructive script in the bounded non-production environment.
Report command lines, required environment variables by name, human approval points, generated evidence, and rollback behavior.
```

Gate (from the specification):

- A clean checkout can run all non-cloud validation through the documented script.
- Terraform planning is reproducible and the plan checksum is archived.
- Deployment cannot proceed without the documented human approval.
- Smoke tests exercise a real bounded collaboration query.
- The same scripts are used in the README reproduction instructions and final demonstration.

## Human decisions recorded at phase start (2026-11-11)

| Decision | Answer |
|---|---|
| Smoke-test validation | **Offline self-tests now.** infra-engineer adds script self-tests under `scripts/` that put stub `aws` and `curl` executables first on PATH, so the query, evidence, idempotency and error-path logic of `smoke-test.sh` is exercised offline. The live run against real services is Phase 14, after the deploy. No local service stack is built in this phase. |
| GitHub Actions | **No workflow.** The scripts are the only reproducibility interface. The clean-checkout gate is proven locally by running `scripts/check.sh` in a fresh clone. |
| Evidence archive destination | **Local, in the operator's territory.** `archive-evidence.sh` writes `reports/deployments/<id>/evidence/` (deploy-engineer) or `experiments/<id>/evidence/` (experiment-engineer), with a checksum manifest. No cloud writes. An S3 upload may be added later only as a reviewed change. |
| Carried over from Phase 12 | Region `us-east-1`, environment `course`, cost bound USD 25 per month, account `577638354140`. Non-destructive plans use the read-only profile named by `SCHOLARCHAIN_AWS_READONLY_PROFILE` with the local backend. |

## Orchestrator sequencing

1. **infra-engineer** writes `check.sh`, `package.sh`, `run-experiment.sh` and `archive-evidence.sh`, and the smoke-test self-tests. It audits the six Phase 12 scripts against the requirements above and closes the gaps. It runs every non-destructive step it is allowed to run (below) and reports. It does not apply, deploy, or run cleanup.
2. **experiment-engineer** runs only the non-mutating paths of `run-experiment.sh` (`--help` and refusal of an unapproved or uncommitted manifest). **deploy-engineer** runs `archive-evidence.sh` in local mode for the Phase 13 plan evidence, and the exact `cleanup.sh --env course --dry-run` form if infra-engineer reports that it is read-only and meaningful with nothing deployed. The orchestrator decides this step after reading the infra-engineer report.
3. **code-reviewer** reviews the full Phase 13 diff read-only and returns `APPROVE` or `REQUEST_CHANGES`.
4. **Repair loop.** Findings go to the owning agent and are recorded as `repair-NN.md`, with re-review until `APPROVE` or human escalation.
5. **Human gate.** The human reviews, ratifies and commits. README reproduction instructions are written by documentation-engineer in Phase 17 from these scripts.

## Orchestrator constraints added to the work order

### Repository state at the start of the phase

- Phase 12 is ratified and committed (`8654364`, human-gate `109fb36`). The tree is clean.
- `scripts/` holds the Phase 12 scripts: `plan.sh`, `deploy.sh`, `rollback.sh`, `smoke-test.sh`, `run-bounded-pipeline.sh`, `cleanup.sh`, and `lib/common.sh`, `lib/provenance.sh`. Their approval-record flows are documented in `infra/terraform/README.md`. Keep those flows, the exit-code table in `lib/common.sh`, and the `cleanup.sh` argument grammar unchanged, unless a requirement above forces a change. The guard admits deploy-engineer's dry-run only in the exact form `scripts/cleanup.sh --env <env> --dry-run [--var-file <file>.tfvars]...`, so any change to that grammar is `BLOCKED-ON factory-engineer`.
- `.claude/settings.json` already lists all ten scripts. `./scripts/check.sh` (exact, no arguments) is allow-listed. The guard binds the gated scripts to their operators (`docs/agents.md` section 7, D4): `run-experiment.sh` to experiment-engineer, `archive-evidence.sh` to deploy-engineer and experiment-engineer, `deploy.sh`, `rollback.sh` and cloud `run-bounded-pipeline.sh` to deploy-engineer, and `cleanup.sh` to the human (deploy-engineer's dry-run is the only exception). **infra-engineer may only syntax-check and shellcheck those scripts. It must not execute them.** Use `run-bounded-pipeline.sh --local` only if it makes no cloud call.
- Tooling: Terraform v1.17.1, shellcheck, checkov, AWS CLI, Docker, sbt. Memory is about 11 GB: run at most one sbt process at a time, and check for a running sbt before you start one.

### Script requirements (in addition to the spec)

- **check.sh** is the non-cloud definition of done. It runs, in order, with a step marker each and a nonzero exit on the first failure (or a summary of all failures, documented): `.claude/hooks/validate-agent-files.sh`; `.claude/hooks/test-hooks.sh`; JSON parse of `.claude/settings.json` and `.mcp.json`; `bash -n` on the hooks; `sbt check` (format check, compile, all tests, contract tests, and markTestRun); `datasets/scripts/validate-datasets.sh`, if it runs offline (otherwise document why it is excluded); `bash -n` and `shellcheck` on `scripts/**`; the script self-tests; `terraform fmt -recursive -check` and `terraform init -backend=false` plus `terraform validate`. It needs no AWS credentials and makes no AWS call. Document the prerequisites (JDK, sbt, Terraform, shellcheck, Docker if needed, and network access to Maven and the Terraform registry).
- **package.sh** runs `sbt packageJobs` and `sbt dockerLocal`. It writes a package manifest under a generated, Git-ignored path with the sha256 of each job artifact, the image tag (the full commit SHA) and the local image ID. It records `dirty: true` when the tree is dirty. `deploy.sh` must keep refusing anything not built from the clean approved commit. It pushes nothing; the push stays in `deploy.sh`.
- **plan.sh** must record everything the spec lists. Check what Phase 12 already records, and add only what is missing.
- **deploy.sh** must record the deployed image digests (ECR digest, not only the tag) and the ECS task-definition revisions in its deployment evidence. Check, and add only what is missing.
- **smoke-test.sh** keeps checks R1-R4, S1-S6 and H1-H2. It adds, against the deployed APIs, with an API key from `SCHOLARCHAIN_SMOKE_API_KEY` sent on stdin and never printed:
  - a health and readiness check;
  - one bounded researcher query (`POST /v1/query`);
  - an evidence fetch for at least one evidence ID cited by a returned claim;
  - an idempotency check (the same request with the same idempotency key returns the same job or answer and creates no duplicate);
  - one expected error path.
  Derive the request and response shapes, header names, the idempotency semantics, the status codes and the evidence route from `modules/services` and `modules/core` (cite the files). Never guess them. Every HTTP call has a timeout. The query bound (depth, limit, time window) is explicit and recorded.
- **Smoke-test self-tests**, under `scripts/` (for example `scripts/tests/`): stub `aws` and `curl` on PATH. Cover the pass path, and a failing case for each new check (a missing claim evidence ID, a duplicate created on replay, a wrong status on the error path). The harness refuses to run if the real `aws` would resolve on PATH. The self-tests never execute a gated script. Do not give a self-test file a basename that matches a gated script name.
- **run-experiment.sh**:
  - executes only a manifest committed under `experiments/<id>/` (YAML or JSON, owned by experiment-engineer), and only with a committed human approval record under `docs/agent-runs/` that binds the manifest's sha256, the commit SHA, the account, the Region, the cost bound, `approved_by` and an expiry;
  - mirrors the pipeline approval flow in `infra/terraform/README.md` and refuses a dirty tree;
  - the manifest selects one experiment kind from a fixed allowlist (the spec Phase 15 experiments A-F) with bounded numeric parameters;
  - a manifest never supplies a command, path to execute, URL, or shell fragment, and cloud work goes only through the existing approved scripts or fixed AWS read operations;
  - records commit SHA, dataset snapshot, configuration, resource limits, start and end times (UTC), Region, run IDs and metric locations into `experiments/<id>/raw/<run>/`;
  - refuses to overwrite an existing raw directory, because raw results are immutable;
  - document the manifest schema in the script header and in `infra/terraform/README.md` (or a scripts README under `scripts/`).
- **archive-evidence.sh** gathers what the spec lists into the local destination decided above, writes a checksum manifest, never copies a secret or a state file, and refuses to overwrite an existing archive. It must have a mode that works before Phase 14 (no deployment): archive the Phase 13 plan metadata and checksum and the check.sh results.
- **cleanup.sh**: verify against the spec. It lists targets first, requires the documented confirmation, and preserves state, logs and final reports per a documented cleanup policy. Change only what is missing.
- Every script: `set -euo pipefail`, greppable `[scholarchain:<script>] STEP ...` markers (or the existing `lib/common.sh` convention), explicit exit codes from `lib/common.sh`, a timeout on every cloud call, retry only on idempotent reads, and no secret in output.

### Runs required in this phase (report the exact output of each)

1. `bash -n` and `shellcheck -x -P SCRIPTDIR -S style` on every script, with counts.
2. `./scripts/check.sh` in the working tree (exact invocation, no arguments).
3. **Clean-checkout proof:** clone HEAD into `/tmp/claude-1000/-home-daniel-Projects-ScholarChain/f3ab105b-e10f-4ba0-8862-c61418334db8/scratchpad/clean-checkout`, apply the Phase 13 working-tree changes (the tracked diff plus the new untracked files under `scripts/` and `infra/`), and run `./scripts/check.sh` there. Report the result and anything that only worked because of local, untracked state. Do not run it concurrently with step 2 (only one sbt at a time).
4. `./scripts/package.sh` in the working tree, with the manifest it wrote (the tree is dirty, so it must say so).
5. `scripts/plan.sh` for `course` defaults and all toggles, with the read-only profile and the local backend, as in Phase 12. Report add, change, destroy and replace counts, IAM and stateful actions, and the plan checksums. Compare them with the Phase 12 review plans (270/0/0/0 and 329/0/0/0). Explain any difference; if Terraform is unchanged there should be none.
6. `run-bounded-pipeline.sh --local`, only if it makes no cloud call.

### Guard notes

- `command -v` is refused by the guard. Use `which`.
- Write long, brace-heavy files with the Write tool, not Bash heredocs.
- A command that names a gated script without executing it may combine only with other read-only commands. Run read-only checks of gated scripts in their own tool call.
- Cloud inspection is read-only and goes only through aws-mcp `aws___run_script` with literal `call_boto3` calls, or through read-only AWS CLI. Each aws-mcp call raises a human prompt, so use them sparingly.

### Boundaries and evidence

- Write only under `scripts/**` and `infra/**`. Return changes needed elsewhere **once** as `BLOCKED-ON`, after all independent work is done, listing every dependency: `.gitignore` entries go to build-engineer; constitutional changes to factory-engineer; example manifests under `experiments/` to experiment-engineer; README text to documentation-engineer.
- Report command lines, required environment variables by name, human approval points, generated evidence paths, and rollback behavior, as the spec requires.
- A command is reported as passing only when its successful output was observed in that run. Do not commit, tag, or push.
