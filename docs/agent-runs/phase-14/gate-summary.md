# Phase 14 gate summary for commit C1 (assembled by the orchestrator)

This is not the human gate record. The human architect writes `human-gate.md` and `commit.txt`. Nothing in Phase 14 has been committed, planned on the S3 backend, applied or deployed. The only AWS changes so far were made by the human: the state bucket bootstrap, the domain registration and the `ScholarChain` role.

## Where Phase 14 stands

The spec's Phase 14 gate (healthy services, image digests, an evidence-backed smoke query, no critical alarm, an archived report) is reached in stages (step-00-preflight.md, as amended in conversation):

| Stage | What | Status |
|---|---|---|
| H1 | State bucket bootstrap | **Done by the human**: bucket `scholarchain-tfstate-577638354140-us-east-1` and key `alias/scholarchain-tfstate`, verified read-only |
| H2 | API domain and hosted zone | **Done by the human**: `scholarchaindcast24.click`, zone `Z0575830390C9CIRGE45K` (step-01-domain.md) |
| H3 | Deployment principal | **Done by the human**: role `ScholarChain`, AdministratorAccess, used through profile `ScholarChain` (step-02-deploy-role.md) |
| **C1** | Code and infrastructure for deploy 1 and the pipeline | **Ready for your review**: all reviews APPROVE |
| C1 plan | `scripts/plan.sh --env course` at C1 (S3 backend) | Next |
| A1 | `plan-approval-1.md` committed alone | Next (human) |
| Deploy 1 | foundations + NAT + certificate, services off | Next (deploy-engineer) |
| Pipeline | sample upload (human), record, run | After deploy 1 |
| C2 / Deploy 2 | services + ingress on, `services_graph_run_id`, smoke key; full smoke test | After the pipeline |

## What C1 contains

| Area | Owner | Orders | Reviews |
|---|---|---|---|
| ACM certificate and DNS records in the human-owned zone; listener wiring; `ingress_certificate_arn` removed; deploy-1 tfvars (NAT on, allowlist IP); outputs | infra-engineer | WO-01 | review-01 APPROVE |
| `record-run-manifest` storage CLI step (the production writer of the RunLedger MANIFEST that query-api and query-worker need at startup) | storage-engineer | WO-02, repairs 01 and 03 | review-02, -04, -06 APPROVE |
| RecordRunManifest state in the pipeline; timing bounds (640 min timeout, 660 min wait); the 64-character ACM limit | infra-engineer | WO-03 | review-03 APPROVE |
| Script library `api-hostname.sh` (deploy.sh gate 5 and cleanup T6), its tests, the read-only scanner, synthetic fixtures, override protection, the bounded eval | infra-engineer | WO-03, repairs 02 and 04 | review-03, -05, -07 APPROVE |

Final coherence pass (review-report-07): every change maps to an archived order; no stray files; no constitutional or build file changed; the state machine's command matches the storage CLI flags; `backends/course.s3.hcl` is absent.

## Evidence

- Last full run after the last edit: `./scripts/check.sh` 11/11 PASS, `target/check/20261115T072532Z-b8e614c5eb50` (agent-report-07). It includes `sbt check` with 0 failures and the script self-tests (6 files, 472 assertions).
- Review plans (local backend, not deployable): defaults 280/0/0/0, all toggles 333/0/0/0. No stateful deletion or replacement; IAM unchanged at 32 creates; high-cost: NAT gateway only (defaults).
- checkov 3.4.3: 764 passed, 0 failed, 23 skipped (existing inline skips).

## Your approval points

| # | Point | Source |
|---|---|---|
| 1 | NAT gateway in deploy 1, about USD 1.20 a day (USD 36.50 a month if left on); turn it off within about two weeks to stay within the USD 25 budget | AR-01 |
| 2 | `ingress_certificate_arn` removed; the listener takes only the Terraform-managed, issued certificate | AR-01 |
| 3 | deploy.sh takes the API base URL from the approved plan; `SCHOLARCHAIN_API_BASE_URL` becomes optional and must match if set | AR-01 |
| 4 | Smoke question changed to "top 5 ... between 2015 and 2026" (the old 2015-2024 window has no stored ranking and always abstained) | AR-01 |
| 5 | `pipeline_timeout_minutes` 620 to 640; `--max-wait-minutes` 640 to 660; manifest step bound 300 s | AR-03 |
| 6 | deploy.sh gate 5 and cleanup T6 moved into `scripts/lib/api-hostname.sh` (unreadable plan JSON now refuses, exit 23) | AR-03 |
| 7 | Synthetic write-call fixtures instead of copies of cleanup.sh in the test (orchestrator default, recorded in repair-02.md; reversible) | AR-03, repair-02 |
| 8 | `SC_API_BASE_URL_FROM_PLAN` removed from the library; run-script-tests.sh has a new exit 2 when a test override is set | AR-05 |

## Accepted residuals (repair loop closed after repair 04, as announced to the human)

- review-07 nits:
  - the harness and test-script-docs headers differ slightly;
  - a missing lead-in line in the test header;
  - scripts/README.md does not mention the bounded eval.
- review-05 and -07 risks:
  - the copy tripwire and the read-only scanner are heuristics;
  - fixture file names cause guard over-blocks on shell commands (agents use Read);
  - the scanner's line continuation can cross file boundaries;
  - check.sh's override warning is not recorded in check.log (now documented);
  - exact-text coupling between check.sh's loop and the test (intended).
- review-06: no test covers the `loadExport` naming branch of `checkAnchorBytes`. It predates Phase 14; optional storage-engineer hardening.
- review-02 and -03: whether a missing S3 key surfaces as 404 (exit 4) or 403 (exit 5) under the prefix-conditioned ListBucket grant is UNVERIFIED. It is diagnostic only, so confirm it on the first pipeline run.
- agent-report-02: a `rag` BenchmarkSuite timeout under load (flaky, 30 s munit timeout); route it to rag-engineer later.
- Not checked: `servicesRuntime.binding.erRunId` against the graph manifest's `inputRunIds` (service-engineer, optional).
- Disclose in human-gate.md: the domain registration and zone, and the `ScholarChain` role, are human-made and outside Terraform.
- Note for the human: the reviewer saw a Git-ignored `.env` file at the repository root (not read, not changed in this phase). CLAUDE.md requires placeholder files not to start with `.env`. Check that it holds no secret that belongs in Secrets Manager.

## Your next steps, in order

1. Write `infra/terraform/backends/course.s3.hcl` from the bootstrap output, with `<env>` changed to `course`:
   `AWS_PROFILE=ScholarChain terraform -chdir=infra/terraform/bootstrap/state-backend output -raw backend_config`
2. Review the diff (`git diff`, plus the untracked files listed in `git status`), then commit C1. The commit holds everything in the working tree: the code, the backend file and `docs/agent-runs/phase-14/**`. `plan.sh` and `deploy.sh` require a clean tree, and the later approval commit may contain only the approval record.
3. From the clean C1 tree, build the services image and the jobs: `./scripts/package.sh`.
4. Restart Claude Code with the deployment profile and the budget address in its environment (for example `AWS_PROFILE=ScholarChain TF_VAR_budget_notification_email=... claude`). Then ask the orchestrator to have infra-engineer run `scripts/plan.sh --env course`.
5. Review the plan summary (account, Region, counts, no destroy or replacement, IAM, NAT cost). Write `docs/agent-runs/phase-14/plan-approval-1.md` (`environment`, `region`, `account_id`, `git_sha`, `plan_sha256`, `cost_bound_usd`, `approved_by`) and commit only that file (A1).
6. The orchestrator routes `/deploy` to deploy-engineer at A1.

Before the pipeline run (after deploy 1): enable Bedrock model access for Claude Haiku 4.5 and Titan Text Embeddings V2 in us-east-1, and upload the bounded samples to the raw bucket (infra/terraform/README.md "Raw-zone inputs").

