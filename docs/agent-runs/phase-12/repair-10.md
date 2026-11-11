# Phase 12, repair 10: step 5 verified; step 6 routed to build-engineer

## Step 5 (infra-engineer, `agent-report-11.md`): orchestrator re-verification

Each check was run independently from the repository root, in its own tool call:
- `terraform fmt -recursive -check` (infra/terraform): exit 0.
- `terraform validate`: "Success! The configuration is valid."
- `shellcheck -x -P SCRIPTDIR -S style scripts/*.sh scripts/lib/*.sh infra/emr/bootstrap/*.sh infra/emr/steps/*.sh`: exit 0.
- `bash -n` on the 10 scripts: exit 0.
- Plan checksums: each recorded `plan.sha256` equals `sha256sum plan.tfplan`.
  - `20261111T030744Z-defaults`: f7f832889ce4c03ae97ddfdadfb634fa3ac6f24a36ca933df365e179a999718c
  - `20261111T030801Z-all-toggles`: 6592d0960eb206a2f74ca49b5109545e459b0f2fd12df9b03f116236b8a147f4
- checkov was not re-run by the orchestrator. The figure 799/0/29 is infra-engineer's.

No BLOCKED-ON items.

New human approval points raised in agent-report-11 (for gate-summary at step 8):
- `pipeline_timeout_minutes` 180 -> 600, with `emr_stage_timeout_minutes` = 60;
- the loader and embedding bounds, including `loader_max_rejects` = 0 and `embed_work_max_dead_letters` = 0;
- the IAM policy content changes and the loader security group;
- the course inputs are the committed samples, with no ORCID;
- the Phase 14 first-run checks listed under RISKS.

## Step 6 routed

build-engineer: package `infra/config/scholarchain-config-course.yaml` byte-identically at `/opt/scholarchain/config/scholarchain-config.yaml`, and add an `sbt check` policy check that loads the committed file through the core loaders with shape-valid dummy values, plus a negative self-test. Then `sbt check` and `sbt dockerLocal`, comparing the sha256 inside the image.

## Step 6 (build-engineer, `agent-report-12.md`): orchestrator re-verification

- `sha256sum infra/config/scholarchain-config-course.yaml` = afacc65229bf84ad0489d6f4eb78dc03bfb939400614956f75a12880a28f8cd0, which equals the in-image value reported by dockerLocal.
- The last-test-run marker was touched at 2026-11-10 22:20:26. No file under modules/, project/, packaging/, tests/, infra/config/ or build.sbt is newer.
- check2.log: 11 lines of "Failed 0, Errors 0", the markTestRun line present at line 817, and 0 lines containing "error".
- Guard over-blocks (for factory-engineer; not blocking):
  - A combined `find` plus `grep -E` command was refused under the gated-script whole-command rule.
  - A Bash heredoc that only appends to this evidence file was refused, because its text named the test-marker file.

The open points in agent-report-11 ASSUMPTIONS 1 are resolved: all six readers accept the course config. One defect was found and fixed by build-engineer: BuildKit's `--chmod` on COPY also applied to the parent directory it created implicitly.

## Step 7 routed

code-reviewer: full adversarial review of the Phase 12 working-tree change against HEAD 26e878b, with a focus on the cross-module seams (Terraform and Step Functions against the Scala CLIs, config agreement, IAM against the real access paths, and the build check).
