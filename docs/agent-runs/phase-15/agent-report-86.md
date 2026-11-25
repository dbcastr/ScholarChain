# Phase 15 agent report 86: infra-engineer, storageRuntime.load.maxRecords 1,000,000 → 1,500,000 (work order 53)

Archived by the orchestrator on 2026-11-25, condensed from the agent's final report.
- Orchestrator verification (read-only):
  - `sha256sum` deployed config = 10k input = 8c534ca9bb5620dcf96074ce2dd012d85668988282aab8602538dcb0acd137ba (was 02091909…);
  - the only non-comment line in the deployed config diff is `maxRecords: 1000000` → `1500000`;
  - check.log (scratchpad, sha256 17e13993…) ends `RESULT PASS all 12 gates passed`, exit 0.

STATUS: COMPLETE
OWNER: infra-engineer

## Change
- maxRecords 1500000 in the deployed course config and the 10k and 50k inputs. The samples input is unchanged (100000). The 50k input is the 10k file with the name substituted (rule C1), sha256 afc0d7bf….
- The comment cites 1,200,213 observed Neptune planner records (agent-report-85) and the shared-bound trade-off (metrics 60,477 and name index 84,061 observed). It states that the larger input's Neptune load is expected to exceed the bound.
- Tests and docs updated to the new value:
  - course_inputs_filled.tftest.hcl:70,74;
  - scripts/tests/lib/config-inputs.py and test-config-course-inputs.sh;
  - both READMEs; variables.tf (comment only).
- No test pinned the old config sha.

## Validation
- test-config-course-inputs 25/0; test-terraform-course-inputs 26/0; test-terraform-embedding-provider 47/0.
- **`scripts/check.sh`: RESULT PASS, all 12 gates** (target/check/20261125T070242Z-a9f2eafb9518; G5 898 s, G9 962 s). checkDeployConfig OK, sha 8c534ca9….

## Read-only facts
- storage-loader: cpu 1024, memory 8192 MiB (course.tfvars:188-192), with MaxRAMPercentage 75, so about a 6 GiB heap. The synthetic 10K planner peaked at 1.7 GB of 3 GB. 1.2M real rows is estimated to fit (not measured).
- **The Neptune bulk-load wait is neptune_load_max_wait_seconds = 1800 (default; variables.tf:999-1003)**, with an in-container bound of 2,700 s and a state timeout of 3,000 s. db.t4g.medium throughput for 1.2M records has not been measured. This is the most likely remaining limit; exit 7 on timeout, and a rerun is safe.
- pipeline_timeout_minutes 720 against a 709-minute worst case.

## Expected plan (from code; plan.sh not run)
- The config object is replaced (content-addressed key 8c534ca9…).
- 9 task definitions are replaced for the new image tag.
- In place: the state machine, 6 services, 4 terraform_data, and 3 IAM policies that are re-read only.
- About "10 to add, 11-14 to change, 10 to destroy". No stateful, IAM-content or cost change.

RISKS:
- The 50k Neptune load is expected to exceed 1.5M.
- The shared bound is looser.
- The 1800 s Neptune wait on db.t4g.medium.
- Vector reuse or duplication on rerun is unverified.
