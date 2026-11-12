# Phase 13, step 2b addendum: cleanup dry run run by the human

deploy-engineer's dry run failed at STS with `InvalidClientTokenId` (agent-report-03), because the session's default AWS credentials are invalid. The orchestrator verified that the read-only profile named by `SCHOLARCHAIN_AWS_READONLY_PROFILE` resolves to `arn:aws:iam::577638354140:user/ScholarChain-READONLY` and that the default credentials still fail (2026-11-12).

The human architect, who owns cleanup, ran the dry run with the read-only profile, as an in-session `!` command:

`AWS_PROFILE="$SCHOLARCHAIN_AWS_READONLY_PROFILE" scripts/cleanup.sh --env course --dry-run`

The script wrote `reports/deployments/cleanup/20261112T203910Z/inventory-before.txt` (31 lines). The orchestrator read it. Header: `course 577638354140 us-east-1 2026-11-12T20:39:10Z`.

| Section | Result |
|---|---|
| T1 Terraform state | no state available (no S3 backend file yet) |
| T2 tagged resources (Project=scholarchain, Environment=course) | none |
| T3 EMR clusters, pipeline executions, ECS tasks | none |
| T4 data a destroy deletes | all 8 data-lake buckets absent |
| Vector bucket | absent |
| T5 by cleanup category | 0 in every category |

This is the pre-deployment baseline: nothing ScholarChain-tagged exists in the account. The dry run made only reads and wrote the local inventory file.
