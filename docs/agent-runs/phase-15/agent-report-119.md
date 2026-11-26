# Phase 15 agent report 119: infra-engineer, review-report-32 findings 2, 3, 4 and 8 fixed (work order 99)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

## Orchestrator verification
- `git diff HEAD -- infra scripts | sha256sum` = 49f934f266d8f5d68e057abd20c7ad9d29f9e3f645bc2e1070fa492b9380b117. This includes the uncommitted work order 95 changes.
- Untracked:
  - scripts/tests/fixtures/experiment-cli-operations.txt fb619c1acba9a7486e03d6616f1f37f498467a6ab3cdb11fb1fa0a8058642a4c;
  - scripts/tests/test-experiment-cli-ops.sh 2382968fe0c131b8cb72dac678c1410e59fc5841b460704ef7cdd175a4f00600.
- The experiments diff is still 2d774fd5… (agent-report-118).
- target/check/20261126T100025Z-80743fd4fd92 (started 04:00:25 CST): "RESULT PASS all 12 gates passed".
  - The newest changed source file is infra/terraform/tests/scaling_alarms_experiment.tftest.hcl at 03:59:22; derive.py is at 03:30:04.
  - So this check covers the final tree of both work orders 98 and 99, which closes review-32 finding 7.

STATUS: COMPLETE
OWNER: infra-engineer

## Fixes
- **Finding 2 (security change):** iam.tf experiment_operator ReadProjectEmrClusters gains elasticmapreduce:ListBootstrapActions, with the same cluster/* ARN and Project ResourceTag condition. ListInstanceGroups is kept; ListInstanceFleets is not granted (instance-group clusters only).
  - The comments at iam.tf ~1402 and run-experiment.sh 137-139 are corrected.
  - The pinned action set in scaling_alarms_experiment.tftest.hcl is updated. The first check.sh run failed on it, which shows the test bites.
  - checkov on iam.tf: 283 passed, 0 failed.
  - Expected plan: 1 in-place aws_iam_role_policy update.
- **Finding 3:** each fixture operation is followed by an `iam <service> <operation> <action>…` record; describe-cluster records DescribeCluster, ListInstanceGroups and ListBootstrapActions. A test checks that every recorded action is granted by experiment_operator in iam.tf, and it fails on a copy without ListBootstrapActions or with a Deny.
- **Finding 4:** aws-calls.sh prints "? ?" for any non-plain service word (except the sc_aws definition). The residual (a non-literal command word, eval, or a forwarder outside the scanned files) is documented. A comment at common.sh:87 was reworded so it does not trip the stricter scanner.
- **Finding 8:**
  - New sc_experiment_write_through (writes `<dest>.partial`, renames only on success with non-empty output, otherwise removes the partial file).
  - fatal_read, history_read and soft_read all use it.
  - For C, GetExecutionHistory is soft (sc_experiment_history_read_soft), so the CloudWatch export always runs. A and B keep it fatal.
  - No AWS call redirects straight into a raw file.

## Tests
- test-experiment-cli-ops 79/0.
- test-experiment-lib 146/0, test-metrics-lib 28/0, test-script-docs 100/0, test-smoke-test 287/0, test-terraform-scaling 16/0, test-vpc-endpoints-lib 38/0.

## Risks
- For C, execution-history.json can now be an {"error"} placeholder. derive's finding 1 fix (agent-report-118) treats placeholders as unavailable.
- A signal mid-read may leave a `<file>.partial`, which is listed in the FAILED record.
- The IAM test checks action names only. Resources and conditions are left to plan review and the tftest.
