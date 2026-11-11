# Phase 12, repair 05: scope extension from the human's decisions (2026-11-10)

The human architect reopened Phase 12. The earlier phase commits were reset, and the changes remain staged. The open items from `gate-summary.md` are now decided and become part of Phase 12. They are not a separate phase.

## Human decisions

| # | Open item | Decision |
|---|---|---|
| D1 | Owner of the deployment config file used by the services and the pipeline | **infra-engineer** owns one config per environment at `infra/config/scholarchain-config-<env>.yaml` (first: `course`). `infra/**` is already infra-engineer's territory, so no constitutional change is needed. build-engineer copies the file into the services image at `/opt/scholarchain/config/scholarchain-config.yaml` (the value of `SCHOLARCHAIN_CONFIG_FILE`). The cloud pipeline uses the same committed file. |
| D2 | Canonical raw-zone S3 layout | **The dataset manifest layout**: `s3://<raw-bucket>/<dataset_id>/snapshot_date=YYYY-MM-DD/`. |
| D3 | Bedrock models for synthesis and verification | **Claude Haiku 4.5 for both**, as a start. The human named this model. The embedding model stays Titan Text Embeddings V2 (1024 dimensions). |
| D4 | Guard behaviour on gated scripts | **Both fixes.** The owner may run read-only checks (`bash -n`, `shellcheck`) on gated scripts. deploy-engineer may run `scripts/cleanup.sh --dry-run` only. Every other cleanup form stays human-only. |
| D5 | Loader and embedding entry points | **Build them now, within Phase 12**, before Phase 13. |

Unchanged: review-report-03's M1, M2, N1 to N3 (infra-engineer) and N4 and N5 (build-engineer) stay deferred to Phase 13. M3 (binding the config file to the approval record) is expected to become simpler under D1. infra-engineer may close it if it falls out naturally.

## Routing and order

Only one sbt process may run at a time. Hook scripts are read on every tool call, so the guard change runs while no other agent is active.

| Step | Owner | Work |
|---|---|---|
| 1 | factory-engineer | D4: the guard and settings change, with audits and hook regression cases. code-reviewer reviews it. The human ratifies, and the session restarts before the change is relied on. |
| 2 | storage-engineer | D2: `S3Layout.rawObject` uses `<dataset_id>/snapshot_date=YYYY-MM-DD/`. D5: runnable entry points for NeptuneLoadPlanner, MetricsLoader, ResearcherNameIndexLoader and VectorLoader, with feature tests. `sbt check`. |
| 3 | rag-engineer | D5: an embedding-worker entry point that composes storage's EmbeddingWorker with rag's BedrockEmbedder, with feature tests. `sbt check`. |
| 4 | hadoop-engineer | D2: the Hadoop inputs read the manifest snapshot prefixes, through configuration globs or resolved from `hadoop.snapshots` (hadoop-engineer chooses and documents which). `sbt check`. |
| 5 | build-engineer | D1: the services image contains the infra-owned config file at the fixed path. A build-policy check confirms it. `sbt check` and `sbt dockerLocal`. |
| 6 | infra-engineer | D1: writes `infra/config/scholarchain-config-course.yaml`. D2: updates `hadoop_input_prefix` and `dblp_dtd_prefix` and their validation. D3: sets the model IDs after a read-only check of the exact Bedrock ID. D5: adds loader and embedding ECS task definitions and Step Functions stages after Spark, with scoped IAM. Re-plans both variants. |
| 7 | code-reviewer | Re-reviews the complete Phase 12 diff. |
| 8 | orchestrator | Updates `gate-summary.md` for the human gate. |

## Human actions (not routed to an agent)

- Bedrock model access in us-east-1 for Claude Haiku 4.5 (the Anthropic first-use form) and Titan Text Embeddings V2.
- A deployment IAM principal and profile (`AWS_PROFILE` for `deploy.sh` and `cleanup.sh`), separate from the read-only profile.
- Give infra-engineer the account ID for `allowed_account_ids` (it is not secret). Export `TF_VAR_budget_notification_email`; never commit it.
- The state bucket, created from `infra/terraform/bootstrap/state-backend`, followed by `backends/course.s3.hcl`. Needed before the Phase 14 plan.
- After apply: the API-key secret value. Before enabling ingress: the ACM certificate and client CIDRs.

## Change summary and rerun evidence

Appended in `repair-06.md` and later records as each step reports.
