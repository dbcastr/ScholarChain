# Phase 12, repair 03

Source: `review-report-02.md` (code-reviewer, **APPROVE**, with 2 minor findings, 4 nits and UNVERIFIED items U1 to U5).

Human decision (2026-11-08): **fix now**. All six findings go to infra-engineer in one more repair loop, followed by a short code-reviewer re-review.

## Findings routed to infra-engineer

| # | Severity | Location | Summary |
|---|---|---|---|
| 1 | minor | `scripts/run-bounded-pipeline.sh:211-226` | Jars built at an earlier commit can be uploaded and labelled with the approved commit C. Wrong provenance. |
| 2 | minor | `infra/terraform/README.md:63-67`, `scripts/run-bounded-pipeline.sh:25-28`, `scripts/deploy.sh:130-131` | The documented combined deploy-then-pipeline approval flow can never pass. Evidence in `reports/deployments/` dirties the tree or the approved diff. |
| 3 | nit | `scripts/lib/common.sh:113-132` | A committed symlink is accepted as the approval record. |
| 4 | nit | `scripts/run-bounded-pipeline.sh:130-132` | Local mode refuses only `s3://`. `s3a://`, `s3n://` and `https://` pass. |
| 5 | nit | `infra/terraform/variables.tf:581-591` | No bounds on `emr_idle_timeout_seconds` or `emr_ebs_size_gb`. |
| 6 | nit | `scripts/run-bounded-pipeline.sh:184-193` | A pipeline approval allows unlimited runs. There is no nonce, count or expiry. |

Also sent to infra-engineer, at its discretion: the reviewer's suggested hedge for U1 (a second statement conditioned on `aws:RequestTag/Project`), and the rollback.sh header disclosure for the finding-5 residual from review 02.

## Out of scope for infra-engineer

If finding 1 needs `sbt packageJobs` to embed the Git SHA in the jars or in a sidecar file, that change is owned by build-engineer. infra-engineer implements a script-side check it can own, and returns any build change as `BLOCKED-ON build-engineer`.

## Change summary and rerun evidence

Pending, in `repair-04.md`.
