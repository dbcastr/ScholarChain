# Phase 12, repair 04: rerun evidence for repair 03, and build routing

## infra-engineer result (`agent-report-03.md`)

Findings 1 to 6 from `review-report-02.md` are fixed inside `infra/**` and `scripts/**`. The optional U1 hedge (`aws:RequestTag/Project`) and the rollback.sh disclosure were also applied. The status is `BLOCKED-ON build-engineer`, for the build half of finding 1 only.

Summary:
1. **Jar provenance.** The jar check is in the new `scripts/lib/provenance.sh`. It requires the jar manifest attributes `ScholarChain-Git-Sha`, `ScholarChain-Git-Dirty` and `ScholarChain-Job`, plus heuristic mtime checks. Until the build stamps these attributes, cloud mode refuses every jar (exit 24). That is fail-closed by design.
2. **Pipeline approval.** Each pipeline run needs its own record. Its git_sha is P, the commit with the deployment evidence, and the record binds `outputs_sha256`. A deployment record no longer approves a pipeline run. Documented in `infra/terraform/README.md`.
3. **Approval records.** Symlinked records are refused, and record values are read from the HEAD blob.
4. **Local mode.** Any non-`file://` URL is refused, and AWS endpoint and credential variables are unset.
5. **EMR bounds.** `emr_idle_timeout_seconds` is 600 to 7200 and `emr_ebs_size_gb` is 32 to 128.
6. **One run per record.** A pipeline record needs a `run_id`, which is refused if reused, and an `expires_utc` of at most 72 hours. A deterministic Step Functions execution name limits each record to one execution.

Reported evidence: a scratch test suite (39 pass, 0 fail). fmt and validate pass. checkov passed 767, failed 0, skipped 28. shellcheck and `bash -n` pass on all 10 scripts.

New review plans supersede the plans from report 02:
- `course` defaults: 255 add, 0 change, 0 destroy, 0 replace. IAM 32. sha256:978c16d4e8e95975ea31ae211274cd0bab6c8e5dc2105948d4d6bea3eeefcc23
- All toggles: 313 add, 0 change, 0 destroy, 0 replace. IAM 32. High-cost 21. sha256:1c188d27334a3d9b1ce1c09beb5f9df8aae52071ff1749d1c9989e52c309a928

## Orchestrator re-verification (observed 2026-11-09)

Run from the repository root:
- `shellcheck -x -P SCRIPTDIR -S style scripts/*.sh scripts/lib/*.sh infra/emr/bootstrap/*.sh infra/emr/steps/*.sh`: exit 0, no output.
- `bash -n` on every script, including `scripts/lib/provenance.sh`: no failures.
- `terraform -chdir=infra/terraform fmt -recursive -check`: exit 0.
- `terraform -chdir=infra/terraform validate -no-color`: "Success! The configuration is valid."

No tracked file is modified.

## Routed: build-engineer (build half of finding 1)

This falls under the human's "fix now" decision for finding 1. It is a build change, so code-reviewer reviews it.

Requested contract, from `agent-report-03.md`:
- In `build.sbt` (`jobAssemblyBase`, used by `hadoop`, `entityResolution` and `sparkAnalytics`), each job assembly jar's `META-INF/MANIFEST.MF` main section gets three attributes:
  - `ScholarChain-Git-Sha: <40 lowercase hex>`, from `git rev-parse HEAD`;
  - `ScholarChain-Git-Dirty: true|false`, which is true when `git status --porcelain --untracked-files=normal` is non-empty;
  - `ScholarChain-Job: hadoop|entityResolution|sparkAnalytics`.
- The values are computed when the assembly runs, not when sbt loads.
- A build-policy check verifies them.

## Next

1. build-engineer implements the attributes and runs `sbt check` and `sbt packageJobs`.
2. code-reviewer reviews the repair-03 diff together with the build change (`review-report-03.md`).
