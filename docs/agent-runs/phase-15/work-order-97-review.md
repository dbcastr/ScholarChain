# Phase 15 work order 97: code-reviewer, review the experiment runner fix (work order 95) and derive.py v11 (work order 96)

Issued by the orchestrator on 2026-11-26 after agent-reports 116 and 117.

## Scope (read-only, against HEAD 80743fd)
1. **scripts/:** `git diff HEAD -- scripts | sha256sum` = 4f4b077b5e07dad0ba8dbebcf32fee60109eb5e4f52202c575f9ca41ed470563 (run-experiment.sh, lib/experiment.sh, README.md). Plus the untracked new files:
   - scripts/tests/test-experiment-cli-ops.sh (sha256 b3c3550a…);
   - scripts/tests/fixtures/experiment-cli-operations.txt (sha256 0b91e4d3…).
2. **experiments/:** `git diff HEAD -- experiments | sha256sum` = 29c6b46169d88ad59aec5630b2d0853eef3bb0b57b0c148cb6e8dae5c6596050 (derive.py v11, test_derive.py, README.md).
3. **Context only, not under review:** the untracked failed run experiments/c-embedding-backlog/raw/ and derived/c-p15-10k-05-r1/ (agent-report-115). It is immutable and must stay as produced by derive v10.

## Focus
- **Runner:**
  - is the instance-group copy from emr-cluster.json correct and complete for derive's needs?
  - is the per-kind fatal or soft policy right? For C, the CloudWatch export must always run; for A/B the needed reads stay fatal.
  - are the fail_run reasons accurate?
  - can any path still lose the CloudWatch export for C?
  - check the CLI audit claims: are all 14 operations present, is there no hidden call, and does the allowlist scanner see every call (continuation lines, sc_retry wrappers)?
- **Test:** does test-experiment-cli-ops.sh bite (an unlisted operation, a stale entry, the old line)? Does it avoid executing the gated runner?
- **derive v11:**
  - correctness of the unreadable-file detection;
  - null-not-zero through the new helpers;
  - the A/B fallback cost and role-count change;
  - the Source key handling;
  - byte-identical re-runs;
  - is the 0-byte .jsonl exception justified by how the runner writes those files?
- **IAM:** the agent says describe-cluster probably calls ListInstanceGroups internally, so the experiment_operator grant must stay, and r1 had BootstrapActions without ListBootstrapActions in the role. Check infra/terraform/iam.tf read-only and say whether anything needs routing.
- Ownership; no secrets, CIDR or budget address.

## Constraints
- No sbt, no gated scripts (do not execute scripts/run-experiment.sh), no AWS.
- The check evidence is target/check/20261126T082432Z-80743fd4fd92 (RESULT PASS). Confirm its start time against the mtimes of the reviewed scripts files.
- Return APPROVE or REQUEST_CHANGES with file:line findings.
