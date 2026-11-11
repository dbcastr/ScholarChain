# Phase 12, repair 01

Source: `review-report-01.md` (code-reviewer, `REQUEST_CHANGES`, 4 major findings).

## Findings routed

All twelve verified findings are owned by `infra-engineer`, and all of them are inside `infra/**` and `scripts/**`. They are routed together in one fresh context.

| # | Severity | Location | Summary |
|---|---|---|---|
| 1 | major | `infra/terraform/data_lake.tf:139-155` | The `DenyNonKmsObjectEncryption` statement denies every PutObject that omits the SSE header. That breaks pipeline uploads, the EMR stage `record` step, and future `S3ObjectStore` writes. |
| 2 | major | `scripts/deploy.sh:81-99`, `scripts/run-bounded-pipeline.sh:147-156`, `scripts/lib/common.sh:111-118` | The approval record must contain the SHA of the commit that contains it, which is impossible. Deploy and pipeline runs always refuse. |
| 3 | major | `infra/terraform/iam.tf:121`, `:166-167` | query-api lacks `GetQueueAttributes` on the job DLQ, so readiness never passes. query-worker lacks `SendMessage` on the job DLQ. |
| 4 | major | `scripts/smoke-test.sh:182-188` | The probe job ID breaks the `JobId` grammar, so the check gets 400 instead of 404 and a healthy deployment is rolled back. |
| 5 | minor | `scripts/rollback.sh:63-73` | The rollback authorization compares an ID with the same public state file. |
| 6 | minor | `scripts/deploy.sh:131` | A failure to read Terraform outputs is silently treated as a first deployment. |
| 7 | minor | `infra/terraform/emr.tf:136-145` | `image_tag` in the standing cluster's bootstrap args forces replacement on every commit, and nothing explains it. |
| 8 | minor | `infra/terraform/iam.tf:817-821` | release_deployer has unrestricted `ecs:UpdateService`, which bypasses the scale-change bounds. |
| 9 | minor | `infra/terraform/iam.tf:659-669` | The EMR policy actions have no resource-tag condition, and PassRole has no `iam:PassedToService` condition. |
| 10 | minor | `scripts/run-bounded-pipeline.sh:93-98` | The env file is sourced, so it can execute commands. |
| 11 | nit | `scripts/cleanup.sh:106-114`, `:151-155` | The inventory undercounts noncurrent versions. The X2 plan ignores recorded overrides. |
| 12 | nit | `infra/terraform/variables.tf:391-395`, `:227` | Some capacity variables have no bound. The CIDR check can be bypassed with split prefixes. |

The five reviewer UNVERIFIED items are also sent to infra-engineer, to verify against AWS documentation and fix where they are confirmed: logs-bucket lifecycle overlap, Neptune security-group egress, EMR local-disk KMS with `kms:ViaService`, the rds trust confused-deputy condition, and the CloudWatch alarm-metric cost.

## Deferred (not routed in this phase; presented to the human)

These are infra-engineer's BLOCKED-ON items 1 to 5. The code-reviewer assessed them as non-blocking for the Phase 12 gate:
1. Config file in the services image: build-engineer, after the human assigns ownership of the deployment config.
2. Loader and embedding entry points: storage-engineer and rag-engineer.
3. Dependency-level logs: service-engineer.
4. Raw-zone layout: needs a human decision, then dataset-engineer and hadoop-engineer.
5. Guard behaviour on gated scripts: factory-engineer, with human ratification.

## Change summary and rerun evidence

Pending. This section is appended in `repair-02.md` after infra-engineer reports.
