# Phase 12, repair 02: rerun evidence for repair 01

Owner: `infra-engineer`, working in a fresh context. The full report is in `agent-report-02.md`.

## Change summary

All twelve findings in `review-report-01.md` were addressed inside `infra/**` and `scripts/**`. The per-finding table, with file:line for each fix, is in `agent-report-02.md`. The main changes:

1. **Encryption deny.** The S3 bucket policy denies only a wrong SSE header, not a missing one. Explicit `--sse aws:kms` was added to the pipeline uploads and the EMR stage records.
2. **Approval binding.** The approved SHA now comes from the plan metadata. HEAD must equal it, or descend from it through a diff that contains only the committed approval record under `docs/agent-runs/`. The flow is documented in `infra/terraform/README.md`.
3. **SQS permissions.** Grants are per action and per queue, including the job DLQ, re-derived from QueryJobQueue and its callers.
4. **Smoke probe ID.** It is now `job-smoke-<epoch>`, with a grammar self-check.
5. **Rollback gate.** The automatic path requires a VERIFICATION_FAILED deployment record under 2 hours old, checked against live ECS. A manual rollback needs a committed approval record bound to the state-file checksum.
6. **Terraform output failure.** It now fails loudly (exit 30).
7. **Standing EMR cluster.** It uses its own `emr_standing_code_version`, and its replacement is documented.
8. **Rollback scope.** `ecs:UpdateService` was removed from release_deployer. Rollback goes through a new single-purpose `service-rollback` state machine that can set only the task definition.
9. **EMR conditions.** EMR policy actions are tag-conditioned, and PassRole is split with `iam:PassedToService`.
10. **Env file.** It is parsed, not sourced.
11. **Cleanup.** The cleanup inventory counts all object versions. `--var-file` was added, and the X2 step refuses to apply a plan that contains a delete or replace.
12. **Validation bounds.** Bounds were added for ECS and DynamoDB capacity. The CIDR rule now requires /16 or narrower, with at most 8 blocks.

UNVERIFIED items:
- Neptune S3 egress: confirmed and fixed.
- EMR local-disk KMS: confirmed and fixed.
- CloudWatch alarm-metric cost: confirmed. The service alarms are gated and the README is corrected.
- Lifecycle overlap: not confirmed, but rules were collapsed anyway.
- rds trust condition: not confirmed for Neptune and not applied. The rationale is in code.

## Rerun evidence (infra-engineer, as reported)

- `terraform fmt -recursive -check`: exit 0. `terraform validate`, root and bootstrap: Success.
- checkov 3.4.3: passed 767, failed 0, skipped 28 (no new skips).
- `bash -n` on all 9 scripts: OK. `shellcheck -x -P SCRIPTDIR -S style` (globs): exit 0, 0 findings.
- Plan, `course` defaults: 255 add, 0 change, 0 destroy, 0 replace. IAM 32. High-cost 0. sha256:0500f82169d1a82b3e87c51ce0c315605d5f7e2554701b0b1267196950b6cca2.
- Plan, all toggles (review only): 313 add, 0 change, 0 destroy, 0 replace. IAM 32. High-cost 21. sha256:dbf07344bfcee6ce454b15c0bb794bde73c1026124d699bddedf4e9ff4eaa044.

## Orchestrator re-verification (observed in this session, 2026-11-08)

Run from the repository root:
- `shellcheck -x -P SCRIPTDIR -S style scripts/*.sh scripts/lib/*.sh infra/emr/bootstrap/*.sh infra/emr/steps/*.sh`: exit 0, no output.
- `bash -n` on every script: no failures.

Run in `infra/terraform`:
- `terraform fmt -recursive -check`: exit 0.
- `terraform validate -no-color`: "Success! The configuration is valid."

`git status --porcelain` shows only untracked files under `docs/agent-runs/phase-12/`, `infra/` and `scripts/`, and no tracked file is modified.

## Next

code-reviewer re-reviews the complete Phase 12 diff (`review-report-02.md`).
