# ScholarChain

Evidence-backed analysis of research collaboration with Scala 3, Hadoop MapReduce, Apache Spark,
AWS and Graph-RAG.

## Authors

- Student: `Daniel Castro`
- University email: `dcast24@uic.edu`

## Problem

Questions about research collaboration, such as who has the most distinct coauthors in a period,
how two researchers are connected, or which researchers bridge communities, need exact answers
from a large, messy bibliographic record in which one person appears under many name variants.
A language model alone invents such numbers. ScholarChain ingests the dblp computer-science
bibliography and three open enrichment datasets (OpenAlex, Crossref, ORCID), resolves author
mentions to canonical researchers, builds a temporal weighted coauthorship graph, computes graph
metrics, and answers natural-language questions through REST services whose every claim cites
evidence IDs that trace back to the source records.

## Contents

- [ScholarChain](#scholarchain)
  - [Authors](#authors)
  - [Problem](#problem)
  - [Contents](#contents)
  - [Architecture](#architecture)
  - [Agentic workflow](#agentic-workflow)
  - [Prerequisites](#prerequisites)
  - [Environment variables](#environment-variables)
  - [Build and test](#build-and-test)
  - [Packaging](#packaging)
  - [Terraform](#terraform)
  - [Deployment](#deployment)
  - [Bounded data run](#bounded-data-run)
  - [Query examples](#query-examples)
  - [Experiments and evaluation](#experiments-and-evaluation)
  - [Cleanup](#cleanup)
  - [Reproducing the agentic workflow](#reproducing-the-agentic-workflow)
  - [Reports and demonstration](#reports-and-demonstration)
  - [Known limitations](#known-limitations)
  - [Documentation and deliverable index](#documentation-and-deliverable-index)

**How to read the commands below.** Every command is labelled:
- **Replayed in Phase 17 (2026-11-28)**: run by documentation-engineer in this phase, with the
  observed result.
- **Not replayed in Phase 17**: a cloud or packaging command. The cloud environment was destroyed
  on 2026-11-27 and the human decided that Phase 17 runs offline
  ([`docs/agent-runs/phase-17/decision-01-scope.md`](docs/agent-runs/phase-17/decision-01-scope.md)).
  The label gives the last observed run and its evidence.

All commands run from the repository root.

## Architecture

```text
dblp, OpenAlex, Crossref, ORCID snapshots
  -> S3 raw zone (<dataset>/snapshot_date=YYYY-MM-DD/)
  -> EMR: Hadoop MapReduce (normalize, identifiers, blocking, candidates, teams)
  -> EMR: entity resolution (canonical researchers)
  -> EMR: Spark (temporal coauthorship graph, metrics, communities, bridges, k-core, paths, summaries)
  -> Fargate loaders: DynamoDB (run ledger, metrics, name index), Neptune (bulk load),
     S3 Vectors + S3 (embedded semantic summaries)
  -> ECS Fargate services behind an HTTPS ALB: query-api, jobs-api, evidence-api, explain-api,
     graph-api, query-worker (SQS); Amazon Bedrock (Claude Haiku 4.5) for answer synthesis;
     deterministic claim verification; audit records in DynamoDB
```

The pipeline is one Step Functions state machine; all infrastructure is Terraform under
[`infra/terraform/`](infra/terraform/). Full diagrams (build-time factory, module graph, data
pipeline, runtime query path, AWS topology) and the list of components that were not
implemented are in [`docs/architecture.md`](docs/architecture.md). The data flow with paths,
schema versions and ID formulas is in [`docs/data-lineage.md`](docs/data-lineage.md); the routes
are in [`docs/api-reference.md`](docs/api-reference.md).

## Agentic workflow

The repository was built by Claude Code. The main session is the orchestrator; 18 specialist
subagents each own a disjoint set of paths (the read-only code-reviewer owns none), and
subagents never call each other. Permission rules
and hooks block destructive commands, cloud mutations outside the approved scripts, and writes
outside an agent's territory. Each phase is one fresh session, reviewed by `code-reviewer` and
`test-engineer`, ratified and committed by the human architect, with its evidence under
[`docs/agent-runs/`](docs/agent-runs/).

The agent catalog, the one-writer ownership map, the lifecycle routing, the escalation rules and
the deterministic floor are in [`docs/agents.md`](docs/agents.md) (constitutional, owned by
factory-engineer; section 9 is the catalog with the invocation form
`Use the <agent> agent to ...`). Project commands: `/deploy`, `/rollback`, `/incident`,
`/run-pipeline`, `/experiment` ([`.claude/commands/`](.claude/commands/)). The shared project
memory is [`CLAUDE.md`](CLAUDE.md).

## Prerequisites

Versions are the pinned values of the repository. The "Observed" column is the output of
`java -version`, `terraform version`, `docker --version`, `jq --version`, `git --version`,
`shellcheck --version` and `python3 --version`, run read-only by documentation-engineer at
2026-11-29T00:28:20Z (2026-11-28 local time) during Phase 17 repair 01 and recorded in that
repair's agent report under [`docs/agent-runs/phase-17/`](docs/agent-runs/phase-17/). No earlier
Phase 17 report recorded tool versions. The AWS provider version comes from the Phase 17
`terraform init` replay ([`agent-report-02-docs-A.md`](docs/agent-runs/phase-17/agent-report-02-docs-A.md)
item 4).

| Tool | Required version | Source of the pin | Observed |
|---|---|---|---|
| JDK | 17 (`javaRelease`) | [`project/Versions.scala`](project/Versions.scala) | OpenJDK 17.0.21.1 (`openjdk version "17.0.21.1" 2026-11-17`) |
| sbt | 1.12.15 | [`project/build.properties`](project/build.properties) | not recorded |
| Scala | 3.3.8 and 2.13.17 (downloaded by sbt) | `project/Versions.scala` | not recorded |
| Terraform | `~> 1.17.0` | [`infra/terraform/versions.tf`](infra/terraform/versions.tf) | 1.17.1 (`Terraform v1.17.1 on linux_amd64`) |
| AWS provider | `= 6.72.0` (lock file committed) | `infra/terraform/versions.tf`, `.terraform.lock.hcl` | 6.72.0 (Phase 17 `terraform init`, from the lock file) |
| Docker with BuildKit | any with `--build-context` (packaging only) | [`scripts/package.sh`](scripts/package.sh) header | 29.10.0 (installed; not used in Phase 17) |
| jq, git, sha256sum, tar, timeout | any | `scripts/plan.sh` preflight | jq 1.8.1, git 2.53.0; the others not recorded |
| ShellCheck | 0.11.0 (`scripts/check.sh` G8) | `docs/agents.md` section 7 | 0.11.0 |
| Python 3 | 3 (`scripts/check.sh` G12) | `scripts/check.sh` header | 3.15.2 |
| AWS CLI, curl | no pinned version; needed for planning, deployment, pipeline, smoke test, cleanup | `scripts/README.md`, `scripts/plan.sh` preflight | not run |

Library versions (Hadoop 3.4.2, Spark 4.1.1, AWS SDK 2.57.6, upickle, munit, logback) are all in
`project/Versions.scala`; the services base image is pinned by digest there too.

**AWS prerequisites** (cloud paths only; [`infra/terraform/README.md`](infra/terraform/README.md),
"Human prerequisites"):
- an account in `allowed_account_ids` of
  [`infra/terraform/environments/course.tfvars`](infra/terraform/environments/course.tfvars), Region
  `us-east-1`;
- the Terraform state bucket, created once by a human with
  [`infra/terraform/bootstrap/state-backend/`](infra/terraform/bootstrap/state-backend/), and
  `infra/terraform/backends/course.s3.hcl` (template `course.s3.hcl.example`);
- a public hosted zone and domain for the API hostname (human-owned, read by Terraform);
- Bedrock model access to Claude Haiku 4.5 through the US inference profile, and for the Voyage
  embedding provider a Voyage API key written by the human into the Terraform-created secret;
- a read-only profile for review plans and a deployment principal for applies.

## Environment variables

Names only; never put values in the repository, in prompts or on command lines. Full table:
[`scripts/README.md`](scripts/README.md), "Environment variables (names only)".

| Name | Used by |
|---|---|
| `AWS_PROFILE`, `AWS_REGION` | deploy, rollback, cloud pipeline, experiments, evidence archive (metrics), cleanup, smoke test |
| `SCHOLARCHAIN_AWS_READONLY_PROFILE` | `plan.sh --readonly-profile`; the `aws-mcp` server (`docs/agents.md` section 8) |
| `SCHOLARCHAIN_AWS_REGION` | the `aws-mcp` server (optional) |
| `TF_VAR_budget_notification_email` | `plan.sh`, `deploy.sh`, `cleanup.sh --execute` |
| `TF_VAR_ingress_allowed_cidrs` | `plan.sh`, `deploy.sh`, `cleanup.sh --execute`; the ALB client CIDRs (personal data, never committed) |
| `SCHOLARCHAIN_SMOKE_API_KEY` | `smoke-test.sh`, `deploy.sh` |
| `SCHOLARCHAIN_API_BASE_URL` | `smoke-test.sh`, `deploy.sh` (optional), `run-experiment.sh` |
| `SCHOLARCHAIN_EXPERIMENT_API_KEY` | `run-experiment.sh` |
| `SCHOLARCHAIN_GITHUB_READONLY_TOKEN` | the `github` MCP server |
| `TF_PLUGIN_CACHE_DIR`, `SC_AWS_TIMEOUT`, `SC_TF_TIMEOUT` | optional |
| `SCHOLARCHAIN_*` configuration placeholders | supplied by Terraform to every runtime; local dummies in [`infra/config/local-pipeline.env.example`](infra/config/local-pipeline.env.example) |

## Build and test

```bash
sbt fmt              # format all Scala sources
sbt Test/compile     # compile main and test sources
sbt check            # definition of done: format check, build policy, compile, all tests,
                     # contract tests, then markTestRun
./scripts/check.sh   # full non-cloud validation: 12 gates (constitution, hooks, JSON, sbt check,
                     # datasets, shell syntax, shellcheck, script self-tests, terraform fmt and
                     # validate, experiment tool tests); no AWS call
```

**Replayed in Phase 17 (2026-11-28):**
- `sbt fmt`: exit 0; no Scala file changed (`git status` showed no modified source).
- `sbt Test/compile`: exit 0.
- `sbt check`: exit 0 in 11 min 42 s for the test step; `checkBuildPolicy: OK (14 projects ...)`;
  test totals per project 402, 402, 526 (2 ignored), 159, 445 (3 ignored), 224, 125, 137, 15, 286,
  and 5 contract tests: **2726 passed, 0 failed, 5 ignored**; `markTestRun` touched
  `.claude/.last-test-run`.
- `./scripts/check.sh`: exit 0, `RESULT PASS all 12 gates passed` (G5 `sbt check` 663 s, G9
  script self-tests 1068 s), recorded in
  [`agent-report-02-docs-A.md`](docs/agent-runs/phase-17/agent-report-02-docs-A.md) item 8 (the tree
  was dirty with the Phase 17 documents). Its results directory, the Git-ignored
  `target/check/20261128T224624Z-7533bfbb9891/`, no longer exists: the later `sbt clean check` of the
  final test run removed `target/`. The last archived run before Phase 17 also
  passed all 12 gates, on 2026-11-26
  ([`reports/deployments/phase-15-final/evidence/checks/20261126T223133Z-d21424efd82f/summary.json`](reports/deployments/phase-15-final/evidence/checks/20261126T223133Z-d21424efd82f/summary.json)).
- `.claude/hooks/validate-agent-files.sh`: `RESULT: PASS`.

**Final test run (test-engineer, Phase 17,
[`test-report.md`](docs/agent-runs/phase-17/test-report.md)):** `sbt clean check` passed in a clean
clone of 7533bfb and again in the working tree, each with **2726 passed, 0 failed, 5 ignored** (the
5 ignored are the opt-in AWS suites); `.claude/hooks/test-hooks.sh`: 796 passed, 0 failed.

The opt-in AWS test suites `sbt storageIntegration` and `sbt ragIntegration` need a deployed
environment and are never part of `sbt check`; not replayed.

## Packaging

```bash
sbt packageJobs      # the three EMR job jars (hadoop, entityResolution, sparkAnalytics), each
                     # stamped with ScholarChain-Git-Sha and ScholarChain-Git-Dirty
sbt dockerLocal      # services image scholarchain-services:<git sha> (-dirty on a dirty tree)
./scripts/package.sh # both, plus target/package/<stamp>-<sha12>/package-manifest.json and SHA256SUMS
```

**Not replayed in Phase 17** (excluded by the work order). Last observed: jars built at commit
0825c30 for pipeline run p15-10k-07 (checksums in its
[`run-manifest.json`](reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-manifest.json),
`jarProvenance`), and the image of commit b4ac442 pushed by deployment `20261126T075813Z-b4ac4421c8a4`
with digest `sha256:a9d266bc482fd000ccc0694776e2025cb993a9819c97d7da8ab703d8d2a52d51`
([`deployment-report.md`](reports/deployments/20261126T075813Z-b4ac4421c8a4/deployment-report.md)).

## Terraform

Format and validate (no backend, no state access; a private `TF_DATA_DIR` keeps the working data
that `plan.sh` uses untouched, as `scripts/check.sh` G11 does):

```bash
cd infra/terraform
terraform fmt -check -recursive
TF_DATA_DIR="$PWD/../../target/tf-validate" TF_PLUGIN_CACHE_DIR="$PWD/.terraform/plugin-cache" \
  terraform init -backend=false -input=false
TF_DATA_DIR="$PWD/../../target/tf-validate" terraform validate
cd ../..
```

**Replayed in Phase 17 (2026-11-28)**, exactly as above: `fmt -check` exit 0;
`init -backend=false` exit 0 (provider 6.72.0 from the plugin cache and the lock file);
`validate`: "Success! The configuration is valid."; `git status` showed no change under `infra/`.
The bootstrap module
`infra/terraform/bootstrap/state-backend` also validated. The Terraform test files
(`infra/terraform/tests/*.tftest.hcl`, mocked providers) run inside `./scripts/check.sh` G9.

Plan (never applies; [`scripts/plan.sh`](scripts/plan.sh)):

```bash
scripts/plan.sh --help
# review plan: empty local state, read-only profile, placeholder email and CIDR allowed
scripts/plan.sh --env course --local-backend --readonly-profile --review-placeholders [--all-toggles]
# deploy-path plan: S3 backend, from a clean committed tree
scripts/plan.sh --env course
```

Output: `infra/terraform/.terraform/plans/<env>/<stamp>-<variant>/` with `plan.tfplan` (never
commit or share), `plan.sha256` (what the human approves), `summary.json` and `metadata.json`.

- `scripts/plan.sh --help`: **replayed in Phase 17**, exit 0.
- Planning: **not replayed in Phase 17** (needs AWS). Last observed: the deploy-path plan
  `20261126T075225Z-defaults` at commit b4ac442, checksum
  `2fd39e49cb34476489d948a5345ae52aec36be10c682f43887a29d594c63fec3`, approved in
  [`docs/agent-runs/phase-15/plan-approval-13.md`](docs/agent-runs/phase-15/plan-approval-13.md)
  and recorded in the deployment report above. Archived review plans:
  [`reports/deployments/phase-13-plan/evidence/`](reports/deployments/phase-13-plan/evidence/).

The documented final state of the environment is **destroyed**: after the Phase 15 cleanup the
state held 0 managed resources
([`reports/deployments/cleanup/20261127T044752Z/inventory-after-summary.md`](reports/deployments/cleanup/20261127T044752Z/inventory-after-summary.md)).

## Deployment

Operator: deploy-engineer through `/deploy`, only after the human approves the plan checksum,
account, Region and cost bound. Human flow ([`scripts/deploy.sh`](scripts/deploy.sh) header and
[`infra/terraform/README.md`](infra/terraform/README.md), "Human approval flow for a deployment"):

1. Commit the code (commit C); build the image from the clean tree with `sbt dockerLocal`.
2. `scripts/plan.sh --env course` at C.
3. Write the approval record (`environment`, `region`, `account_id`, `git_sha` C, `plan_sha256`,
   `cost_bound_usd`, `approved_by`; plus `stateful_deletions_approved: <N>` only when the plan
   deletes or replaces N stateful resources) under `docs/agent-runs/phase-NN/` and commit only
   that file (commit A).
4. At A:

```bash
scripts/deploy.sh --env course \
  --plan-dir infra/terraform/.terraform/plans/course/<stamp>-defaults \
  --approval-record docs/agent-runs/phase-NN/plan-approval-NN.md
```

Gates before any mutation: clean tree; an S3-backend plan from a clean tree without review
placeholders; plan checksum equal to the metadata and the record; the record committed and
matching environment, Region, commit and checksum; caller account equal to the approved account;
for stateful deletions, the exact human-written count and an interactive terminal. Then it records
the pre-deploy ECS state, pushes the image tagged with the commit SHA, applies the approved plan
file, waits for the services, runs the smoke test, and on failure records `VERIFICATION_FAILED`
and rolls back through `scripts/rollback.sh --from-deploy`. Evidence goes to
`reports/deployments/<stamp>-<sha12>/`.

The smoke test (run by `deploy.sh`; also runnable on its own):

```bash
scripts/smoke-test.sh --env course --expect-sha <sha> \
  --outputs-file reports/deployments/<D>/outputs.json
```

Rollback of an accepted release is incident-responder'ph (`/rollback`, a committed human record):

```bash
scripts/rollback.sh --env course --state-file reports/deployments/<D>/pre-deploy-state.json \
  --reason "<text>" --approval-record <file>     # or --dry-run
```

**Not replayed in Phase 17.** Last observed 2026-11-26: deployment
[`reports/deployments/20261126T075813Z-b4ac4421c8a4/`](reports/deployments/20261126T075813Z-b4ac4421c8a4/),
command `scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261126T075225Z-defaults --approval-record docs/agent-runs/phase-15/plan-approval-13.md`,
result SUCCEEDED, smoke test 77/77 PASS. Recorded rollbacks: `20261119T040908Z-f54ce9e35303`
(ROLLED_BACK). Operation and common failures: [`docs/runbook.md`](docs/runbook.md).

## Bounded data run

Local (no AWS call, no approval; Hadoop in MapReduce local mode, entity resolution and Spark with
`local[2]` through sbt, on the committed samples in `modules/hadoop/local-raw-zone/`; defaults
`--config infra/config/inputs/scholarchain-config-course-samples.yaml` and
`--env-file infra/config/local-pipeline.env.example`; output and manifest under
`target/bounded-pipeline/<stamp>/`):

```bash
scripts/run-bounded-pipeline.sh --local
```

**Not performed in Phase 17** (human decision-01: "The bounded pipeline can be rerun" is recorded
as not performed). Last observed: 2026-11-12, exit 0, manifest
`target/bounded-pipeline/20261112T194053Z/run-manifest.json` (Git-ignored, not committed), reported
in [`docs/agent-runs/phase-13/gate-summary.md`](docs/agent-runs/phase-13/gate-summary.md). The
script's default configuration changed after that run (Phase 15 agent-report-26), so the current
form has not been run.

Cloud (operator deploy-engineer through `/run-pipeline`; one committed approval record per run
naming commit P, the outputs checksum, a new `run_id`, an expiry within 72 hours, the cost bound
and `neptune_load: true|false`; the job jars built at P with `sbt clean packageJobs`):

```bash
scripts/run-bounded-pipeline.sh --env course \
  --approval-record docs/agent-runs/phase-NN/pipeline-approval-<run_id>.md \
  --outputs-file reports/deployments/<D>/outputs.json
```

**Not replayed in Phase 17.** Last observed 2026-11-26: run p15-10k-07, command
`scripts/run-bounded-pipeline.sh --env course --approval-record docs/agent-runs/phase-15/pipeline-approval-p15-10k-07.md --outputs-file reports/deployments/20261126T035850Z-7a29e243067c/outputs.json`,
SUCCEEDED in 1 h 21 min with the Neptune load
([`run-report.md`](reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-report.md),
[`docs/agent-runs/phase-15/agent-report-109.md`](docs/agent-runs/phase-15/agent-report-109.md)).

## Query examples

The environment no longer exists, so these were **not replayed in Phase 17**. The request below
is the one the smoke test sent to deployment b4ac442 on 2026-11-26
([`smoke-test.json`](reports/deployments/20261126T075813Z-b4ac4421c8a4/smoke-test.json)). The key
is read from the environment by a shell builtin and passed to curl on standard input, so it never
appears in the process list:

```bash
printf 'Authorization: Bearer %s\n' "$SCHOLARCHAIN_SMOKE_API_KEY" |
  curl -sS --max-time 60 -H @- -H 'Content-Type: application/json' \
       -H 'Idempotency-Key: <unique key>' \
       -X POST "$SCHOLARCHAIN_API_BASE_URL/v1/query" \
       --data '{"question":"Who are the top 5 researchers with the most distinct coauthors between 2015 and 2026?","mode":"SYNC","constraints":{"timeoutMs":25000}}'
```

This curl line is a template written for this README; the smoke test itself builds its request
in `scripts/smoke-test.sh`. Recorded results of that request: HTTP 200, `queryId`
`qry-59aca681-8964-4a5a-97a3-5beea7442cff`, not abstained, 5 claims all citing evidence, evidence
fetch 200 with provenance, explain 200, idempotent replay with the same answer hash, 409 on key
reuse with another body, 400 on a blank question. Follow-up calls use the links in the response:

```text
GET /v1/evidence/{evidenceId}?bundleId={evidenceBundleId}    scope evidence:read
GET /v1/explain/{queryId}                                    scope explain:read
GET /v1/jobs/{jobId}  and  /v1/jobs/{jobId}/result           scope jobs:read (ASYNC mode)
```

A full recorded response body, its cited evidence item and its explain record (question "Who
are the top 5 researchers by number of coauthors between 1936 and 2026?", experiment e0 on the
same deployment) are in [`docs/api-reference.md`](docs/api-reference.md) section 4.2. An
unknown researcher name produces an audited abstention instead of an invented answer (same
section, 3.1).

## Experiments and evaluation

Experiments are run by experiment-engineer through `/experiment`, each with a committed manifest
and a committed human approval record ([`scripts/run-experiment.sh`](scripts/run-experiment.sh)
header):

```bash
scripts/run-experiment.sh --validate-manifest experiments/<id>/manifest.json
scripts/run-experiment.sh --manifest experiments/<id>/manifest.json \
  --approval-record <file> --outputs-file reports/deployments/<D>/outputs.json [--dry-run]
```

Raw results are immutable under `experiments/<id>/raw/<run_id>/`; derived tables and SVG plots
under `experiments/<id>/derived/`. Evidence archives:
`scripts/archive-evidence.sh --kind deployment --id <id> --plan-dir <dir>... --check-dir <dir>`
(deploy-engineer) and the experiment variant (experiment-engineer); last archive
[`reports/deployments/phase-15-final/evidence/`](reports/deployments/phase-15-final/evidence/).
**Not replayed in Phase 17** (all need AWS or are gated to their operators).

The offline derivation commands that regenerate the evaluation tables from the committed raw
results are listed in [`docs/evaluation.md`](docs/evaluation.md), Appendix A, together with the
commands replayed for that write-up. Results, uncertainty, threats to validity, missing data and
negative results are in `docs/evaluation.md`.

## Cleanup

`scripts/cleanup.sh` lists every targeted resource first (Terraform state, tagged resources,
EMR clusters, executions and tasks, bucket objects and versions, cleanup categories, the API
certificate and DNS records, VPC endpoints).

```bash
# Inventory only (read calls, writes reports/deployments/cleanup/<stamp>/). deploy-engineer may
# run exactly this form, as the whole tool call:
scripts/cleanup.sh --env course --dry-run [--var-file infra/terraform/environments/course.tfvars]

# Destroy. The human architect only, in an interactive terminal, from a clean tree:
scripts/cleanup.sh --env course --execute --confirm course/<account-id> [--var-file FILE]...
```

`--execute` stops running work, lifts deletion protection with a `cleanup_mode=true` plan (and
refuses if that plan would delete anything other than tolerated task-definition replacements),
destroys the stack, and lists what remains. It keeps the Terraform state bucket, the KMS key in
its 7-day window and the human-owned hosted zone. Policy: [`infra/terraform/README.md`](infra/terraform/README.md),
"Cleanup policy".

**Not replayed in Phase 17.** Last observed:
- 2026-11-27, `--execute` by the human:
  [`reports/deployments/cleanup/20261127T041036Z/`](reports/deployments/cleanup/20261127T041036Z/).
  The destroy removed 347 of 350 addresses, then stopped on an S3 Vectors `DeleteIndex`
  AccessDenied. The human removed the last 3 addresses with a targeted destroy.
- 2026-11-27, `--dry-run --var-file infra/terraform/environments/course.tfvars` as the after
  inventory:
  [`reports/deployments/cleanup/20261127T044752Z/`](reports/deployments/cleanup/20261127T044752Z/).
  0 managed resources remained. Retained items are explained in its
  `inventory-after-summary.md`, including an untagged IAM role `ScholarChain` outside Terraform.

## Reproducing the agentic workflow

1. Start Claude Code at the repository root (not under `/tmp`, which the ownership guard treats
   specially; [`docs/agent-runs/phase-13/gate-summary.md`](docs/agent-runs/phase-13/gate-summary.md)).
   Approve the project MCP servers when prompted (`enableAllProjectMcpServers` is false). The
   `aws-mcp` server needs `SCHOLARCHAIN_AWS_READONLY_PROFILE` exported before launch
   ([`docs/agents.md`](docs/agents.md) section 8).
2. Validate the agent system: `.claude/hooks/validate-agent-files.sh` (**replayed in Phase 17:
   `RESULT: PASS`**) and `.claude/hooks/test-hooks.sh` (synthetic hook cases; run as gate G2 of
   `./scripts/check.sh`).
3. Invoke agents only through the orchestrator, one phase per fresh session, for example
   `Use the hadoop-engineer agent to ...` with the work order of
   `docs/agent-runs/phase-NN/prompt.md`. The owner, gate and tools of each agent are in
   `docs/agents.md` sections 2, 4 and 9.
4. Replay a bounded phase: give the owning agent the archived `prompt.md` of that phase, let it
   run `sbt check`, then invoke `test-engineer` and `code-reviewer` as the phase's gates.
5. Compare the reproduced evidence with the archived run: the agent report, review verdicts and
   test counts in `docs/agent-runs/phase-NN/`, and the accepted commit in its `commit.txt`.

No phase was replayed end to end in Phase 17; steps 3-5 describe the procedure the archived
phases followed (`docs/agent-runs/README.md`).

## Reports and demonstration

- Final report: [`reports/final-report.md`](reports/final-report.md); figures under
  [`reports/figures/`](reports/figures/).
- Demonstration script: [`docs/demo-script.md`](docs/demo-script.md). **The demonstration video is
  not in the repository**; its link is to be added by the human.
- Deployed application: none; the environment was destroyed on 2026-11-27.
- Phase 17 final gate: the final test run passed
  ([`test-report.md`](docs/agent-runs/phase-17/test-report.md)); the release manifest is
  [`reports/releases/phase-17-final-release-manifest.md`](reports/releases/phase-17-final-release-manifest.md);
  code review returned APPROVE
  ([`review-report-02.md`](docs/agent-runs/phase-17/review-report-02.md)) after review 01's
  REQUEST_CHANGES was repaired in [`repair-01.md`](docs/agent-runs/phase-17/repair-01.md); review 02's
  3 minor findings were repaired in [`repair-02.md`](docs/agent-runs/phase-17/repair-02.md), and a
  confirmation review (review-report-03) follows. Item-by-item status:
  [`docs/deliverables.md`](docs/deliverables.md) section 8.
- Archived experiment results: [`experiments/`](experiments/); evaluation in
  [`docs/evaluation.md`](docs/evaluation.md).

## Known limitations

- **Offline final state.** The cloud environment is destroyed. Query, evidence and deployment
  examples come from archived evidence of deployment b4ac442 (2026-11-26); nothing cloud-facing
  was replayed in Phase 17.
- **The tested commit is not the deployed commit.** The final test run tested 7533bfb; the last
  deployment was b4ac442 (plan `2fd39e49...`, image `sha256:a9d266bc...`). Between them
  `modules/**`, `build.sbt`, `project/**`, `packaging/**` and `prompts/**` are unchanged;
  `scripts/**` (16 files) and `infra/terraform/iam.tf` changed, plus `infra/terraform/README.md`
  and one Terraform test. The image was not rebuilt from 7533bfb. The `iam.tf` change, an
  `elasticmapreduce:ListBootstrapActions` grant on `experiment_operator`, was not in deployment plan
  `2fd39e49`. It was applied by the Phase 15 cleanup-mode apply (X2,
  [`cleanup-mode-apply.log`](reports/deployments/cleanup/20261127T041036Z/cleanup-mode-apply.log)
  lines 88-89), whose `.tf` files are identical to 7533bfb, and was then destroyed by the X3
  destroy. The documented final state is destroyed, 0 managed resources
  ([`20261127T044752Z/`](reports/deployments/cleanup/20261127T044752Z/)). The pipeline run
  p15-10k-07 ran jars built at 0825c30 and the 7a29e24 image
  ([release manifest](reports/releases/phase-17-final-release-manifest.md) sections 1 and 5).
- **Local bounded pipeline not rerun in Phase 17**; its current default configuration has not
  been run (section "Bounded data run").
- **Input scale.** Only the 10K input (about 10,621 dblp works) was processed in the cloud. The
  50K input was not run: the entity-resolution heap on the m5.xlarge primary node is limited to
  6 GiB ([`docs/evaluation.md`](docs/evaluation.md) sections 9 and 10).
- **OpenCitations not ingested; arXiv, Semantic Scholar and Papers with Code not selected.**
- **No model-backed entity adjudication**: ambiguous pairs stay unresolved.
- **Answer coverage.** In the 33-question evaluation run, 21 answers abstained; every
  direct-collaboration, path and temporal question abstained (`docs/evaluation.md` section 4).
- **Graph metric disagreements.** The bridge score and several measures in the 2015-2026 window
  disagree with an independent recomputation (`docs/evaluation.md` section 2 and 10).
- **graph-api never ran in the cloud** (desired count 0); neighbors are served at depth 1 only.
- **Query constraints**: only `timeoutMs` is applied; `window`, `graphLimit`, `vectorLimit` and
  `maxPathDepth` are refused with 422.
- **One graph run per Neptune cluster**: a later graph run needs a human-approved graph reset.
- **Readiness through the ALB is inferred** from served requests; `/readyz` is not routed.
- **No OpenSearch tier, no OpenAPI document, no CI workflow.**
- **No demonstration video in the repository.**
- Full list with evidence: [`docs/architecture.md`](docs/architecture.md) section 7 and
  [`docs/evaluation.md`](docs/evaluation.md) sections 8-10.

## Documentation and deliverable index

| Document | Path |
|---|---|
| Deliverable index (every specification deliverable mapped to paths, with gaps) | [`docs/deliverables.md`](docs/deliverables.md) |
| Architecture | [`docs/architecture.md`](docs/architecture.md) |
| Data lineage | [`docs/data-lineage.md`](docs/data-lineage.md) |
| API reference | [`docs/api-reference.md`](docs/api-reference.md) |
| Threat model | [`docs/threat-model.md`](docs/threat-model.md) |
| Service limits and Region availability | [`docs/service-limits.md`](docs/service-limits.md) |
| Runbook | [`docs/runbook.md`](docs/runbook.md) |
| Evaluation | [`docs/evaluation.md`](docs/evaluation.md) |
| Demonstration script | [`docs/demo-script.md`](docs/demo-script.md) |
| Final report | [`reports/final-report.md`](reports/final-report.md) |
| Agent constitution | [`CLAUDE.md`](CLAUDE.md), [`docs/agents.md`](docs/agents.md) |
| Phase evidence | [`docs/agent-runs/`](docs/agent-runs/) |
| Scripts reference | [`scripts/README.md`](scripts/README.md) |
| Infrastructure reference | [`infra/terraform/README.md`](infra/terraform/README.md) |
| Datasets | [`datasets/README.md`](datasets/README.md), [`datasets/dataset-manifest.yaml`](datasets/dataset-manifest.yaml) |
| Deployments and releases | [`reports/deployments/`](reports/deployments/), [`reports/releases/`](reports/releases/); Phase 17 release manifest [`reports/releases/phase-17-final-release-manifest.md`](reports/releases/phase-17-final-release-manifest.md) (deploy-engineer; the human fills in the documentation commit and the release decision) |
| Incidents | [`docs/incidents/`](docs/incidents/) |
| Experiments | [`experiments/`](experiments/) |
