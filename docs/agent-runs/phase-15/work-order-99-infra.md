# Phase 15 work order 99: infra-engineer, fix review-report-32 findings 2, 3, 4 and 8

Issued by the orchestrator on 2026-11-26.

## Fixes
1. **Finding 2 (major, security change):** in infra/terraform/iam.tf (experiment_operator, ReadProjectEmrClusters, about 1473-1482), add `elasticmapreduce:ListBootstrapActions`, scoped like the existing EMR read grants. Keep ListInstanceGroups (verified needed: the CLI's describe-cluster calls DescribeCluster, ListInstanceGroups or ListInstanceFleets, and ListBootstrapActions, and fails if any fails).
   - Correct the false comments at iam.tf:~1402 and scripts/run-experiment.sh:137-139.
   - Do not widen anything else.
   - Run fmt, validate and the IAM-related scripts/tests.
   - No plan; the orchestrator will request one.
2. **Finding 3:** record the composite API calls of `emr describe-cluster` (DescribeCluster, ListInstanceGroups/ListInstanceFleets, ListBootstrapActions) next to that entry in scripts/tests/fixtures/experiment-cli-operations.txt and the scripts/README.md audit. If feasible, add a test that the experiment_operator policy in iam.tf grants every API action the fixture records.
3. **Finding 4:** in scripts/tests/lib/aws-calls.sh (about 27, 36), print "? ?" when the word after aws/sc_aws is not a plain service word, so the allowlist test fails on dynamic calls. State the residual (wrapper-forwarded calls) in the test or README if it cannot be closed.
4. **Finding 8:**
   - For kind C, make get-execution-history a soft read, so the CloudWatch export (whose window comes from describe-execution only) always runs.
   - Make fatal reads write through a temporary file that is moved into place only on success, so a failed fatal read leaves no 0-byte or truncated raw file. Or remove the partial file and record why. Choose and justify.
   - Extend scripts/tests to cover both.

## Constraints
- infra/** and scripts/** only. experiment-engineer is concurrently editing experiments/**; do not touch it.
- Do not run scripts/run-experiment.sh, plan.sh or anything gated.
- Run bash -n, shellcheck, terraform fmt -check and validate, the relevant scripts/tests, and scripts/check.sh. check.sh runs the derive self-tests too; if experiment-engineer's files are mid-edit, say so.
- Report the exact RESULT line and `git diff HEAD -- infra scripts | sha256sum`, plus the sha256 of any new untracked file.
- Never print secrets, the client CIDR or the budget address. No AWS mutation, no commit.
