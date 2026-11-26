# Phase 15 review report 31: code-reviewer, the services rebind and the README-only experiments delta (work order 90; APPROVE, 2 minor findings)

Archived by the orchestrator on 2026-11-26, condensed from the reviewer's report.
- **Scope:** against HEAD b90f754, the infra diff 20d3aa33f2d746d9752f9f7b6f16552829b508f3bc8fbb8eb76a198ebd71ad7e (course.tfvars only) and the experiments diff 075d6116b56b0d1bfb0d0e6650a362adc5d7b3f1818950e8500870bd01213083. Both hashes were confirmed.

VERDICT: APPROVE

## Verified
- **README only:** nothing but the README changed since review-30. The five manifest sha256 values match agent-report-110, and the derive files predate work order 87.
- **Run IDs:** these are p15-10k-07's stageRunIds (spark run-ae9b974a…, entity-resolution run-5ca9b969…), and the run SUCCEEDED. Every comment fact is supported by run-report.md.
- **Versions:** the deployed config sha256 b5803b33… equals the run's configSha256, with er-policy-v2, coauthor-graph-v2 and graph-metrics-v1.
- **Value flow:** complete. runtime_environment → the service task definitions and the runtime_environment output. The pipeline and EMR get the sentinel. IAM uses the family, not the ARN.
- **Smoke Q1:** dataset-independent. The 2015-2026 distinct-coauthor ranking exists (2,400 = 3 windows × 8 metrics × 100 depth). Deploy 12 answered Q1 with 5 cited claims without Neptune. Q1 is likely to answer without abstaining, and the rollback covers the rest.
- **graph-api:** D and F do not depend on it. query-api and query-worker open their own engine (Composition.scala:569-595), and the runner calls only /v1/query and /v1/explain. D is ready after this deploy with graph-api at 0.
- **review-30:** all four findings are fixed accurately.

## Findings
1. **Minor, corrects agent-report-112:** the expected plan is **9 add, 7 change, 9 destroy**, not 6/6/6.
   - deploy.sh:148 binds image_tag to the plan's commit, so all 9 task definitions (6 services and 3 pipeline tasks) change image, and aws_sfn_state_machine.pipeline updates in place. The precedent is 20261124T164452Z-119551530f95/apply.log, "9 added, 7 changed, 9 destroyed".
   - At plan review, the 6 service task-definition diffs should show the two new run IDs, and the 3 pipeline task definitions only the image change, keeping the run-000… sentinel.
2. **Minor:** course.tfvars:100-101 says only the service task definitions read the values. The runtime_environment output (outputs.tf:20-22) carries them too, and D's precondition relies on that.

## Risks
- Q1 abstention on the 10K data cannot be checked offline.
- Moving HEAD invalidates experiment records pinned to an earlier HEAD (common.sh:189-196).
- scripts/run-experiment.sh:32 still documents `git_sha: <E, 40 hex>`.
