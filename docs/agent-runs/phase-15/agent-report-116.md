# Phase 15 agent report 116: infra-engineer, experiment runner EMR fix, CLI audit and test (work order 95)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

## Orchestrator verification
- `git diff HEAD -- scripts | sha256sum` = 4f4b077b5e07dad0ba8dbebcf32fee60109eb5e4f52202c575f9ca41ed470563 (README.md, lib/experiment.sh, run-experiment.sh; 107 insertions and 18 deletions).
- New untracked files:
  - scripts/tests/test-experiment-cli-ops.sh, sha256 b3c3550a22b06fa62792b0301fb78de70a0e1c8a88e153832230aa242254e11c;
  - scripts/tests/fixtures/experiment-cli-operations.txt, sha256 0b91e4d31dc8d7c045e5fb6d1bcd789a37dfbe0c4153b7997f5d7e6f89a6a4de.
- `grep -c list-instance-groups scripts/run-experiment.sh` = 0.
- target/check/20261126T082432Z-80743fd4fd92: "RESULT PASS all 12 gates passed".

STATUS: COMPLETE
OWNER: infra-engineer

## Fix
- **ListInstanceGroups is gone.** emr-instance-groups.json is now written locally from the already collected emr-cluster.json `Cluster.InstanceGroups` (new sc_experiment_emr_instance_groups, no AWS call).
  - Name and shape are unchanged (`{"InstanceGroups":[...]}`), plus a `Source` provenance key.
  - Checked on the r1 emr-cluster.json: 2 groups (CORE and MASTER, m5.xlarge).
- **Failure policy:**
  - The instance-group copy is a soft read for every kind.
  - For A and B, the cluster lookup, describe-cluster and list-steps stay fatal.
  - For C, every EMR read is soft (emr_read and sc_experiment_emr_read_soft), so the CloudWatch export always runs.
  - The execution reads stay fatal.

## CLI audit (aws-cli/2.39.6)
- All 14 read operations used by the runner and its four sourced libraries are present: sts, stepfunctions ×2, emr ×5, s3api ×2, service-quotas, sqs, ecs, cloudwatch.
- The only missing operation was the removed emr list-instance-groups.

## Test
- scripts/tests/test-experiment-cli-ops.sh, 42/0, also run in G9 (31 test files).
  - An exact allowlist of the runner's CLI operations against a recorded fixture, which fails on any unlisted, stale or non-read operation. A synthetic copy of the old line is caught.
  - Behavioural tests of the instance-group copy (7 refusal cases).
  - The per-kind soft or fatal policy and static wiring checks.

## Risks
- describe-cluster probably calls ListInstanceGroups internally (UNVERIFIED), so the experiment_operator role's elasticmapreduce:ListInstanceGroups grant must stay.
- r1's output holds BootstrapActions although that role lacks ListBootstrapActions. Which principal was used is UNVERIFIED. Flagged only.
- The allowlist is a recorded check, not a live one.
