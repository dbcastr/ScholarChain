# Phase 15 review report 32: code-reviewer, the runner EMR fix (work order 95) and derive.py v11 (work order 96) (work order 97; REQUEST_CHANGES)

Archived by the orchestrator on 2026-11-26, condensed from the reviewer's report.
- **Scope:** against HEAD 80743fd. scripts diff 4f4b077b…0563 and experiments diff 29c6b461…6050, both confirmed. New test files b3c3550a… and 0b91e4d3…. r1 is unchanged.

VERDICT: REQUEST_CHANGES

## Verified
- **Check timing:** check 20261126T082432Z started after every scripts file was changed. derive v11 was changed after the check ended, so G12 ran the v10 suite (35 tests).
- **CLI audit:** at the CLI-command level, the 14 pairs are complete with no extra or stale entry. The test bites (unlisted, stale, the old line) and never executes the runner.
- **Runner policy is correct as written:**
  - A/B lookup, describe-cluster and list-steps are fatal (run-experiment.sh:628, 459-467).
  - C's EMR reads are all soft (628-630), so the CloudWatch export follows (656-658).
  - The instance-group copy is soft for every kind (639-640).
  - The fail_run reasons are accurate.
- **The copy is complete:** the CLI's describe-cluster puts the ListInstanceGroups response into Cluster.InstanceGroups unchanged.
- **derive v11:**
  - unreadable-file detection is correct;
  - the Source key is handled correctly;
  - the A/B fallback cost and role counts become null;
  - output is deterministic;
  - the 0-byte .jsonl exception is justified (run-experiment.sh:520, 823).
- **Ownership:** clean; no secrets.

## Findings
1. **major, experiment-engineer:** derive.py:772-776, 2420-2423, 1650-1651, 1402/1552, 1674-1679/2110-2114. With an unreadable execution-history.json, emr-steps.json or requests.csv, v11 lists the file but still reports measured zeros:
   - execution failureEvents and states;
   - C embedWorkSessions, sessionReruns, active seconds and the history column;
   - A/B steps and failedSteps;
   - D requests, ok, errors, outcomeUnknown and recomputed outcomes.

   This breaks "never 0". history_events, the step count and load_requests must signal "unavailable", the dependent counts must be null, and tests must cover it.
2. **major, infra-engineer (Terraform, human-approved plan):** the CLI's describe-cluster always calls DescribeCluster, ListInstanceGroups (ListInstanceFleets for fleet clusters) and ListBootstrapActions, and fails if any of them fails (awscli describecluster.py `_run_main_command`). The experiment_operator role (iam.tf:1473-1482) lacks elasticmapreduce:ListBootstrapActions.
   - Under the documented principal, A/B describe-cluster is denied (exit 72 before CloudWatch); for C it is a soft error.
   - r1 must have run under a broader principal.
   - The ListInstanceGroups grant must stay (verified).
   - The comments at iam.tf:1402 and run-experiment.sh:137-139 are false.
   - Fix: add the grant and correct both comments.
3. **minor, infra-engineer:** the allowlist fixture and the scripts/README audit are CLI-level. Record the composite API calls of `emr describe-cluster`.
4. **minor, infra-engineer:** in scripts/tests/lib/aws-calls.sh:27, 36 and test-experiment-cli-ops.sh:55, a dynamic service word (`sc_aws "$svc" op`) is skipped silently, and wrapper-forwarded calls are unseen. Print "? ?" for a non-plain service word.
5. **minor, experiment-engineer:** derive.py:870-880, 1425-1432. With instance groups unavailable, emr_instances.csv shows role "" and added/removed `false`, and emr_instance_events.csv is empty, which reads as "no workers". Leave those cells empty and note why.
6. **minor, experiment-engineer:** derive.py:494-507, README:1065. Only .json and .jsonl are decoded. A non-UTF-8 requests.csv raises an uncaught UnicodeDecodeError (main catches only DeriveError, line 2476).
7. **minor, evidence:** after the repairs, re-run scripts/check.sh so G12 covers the final derive.
8. **minor, infra-engineer:** run-experiment.sh:610-611, 466. For C, a failing get-execution-history still loses the CloudWatch export, whose window needs only describe-execution (599-605). Fatal direct redirects leave 0-byte raw files, which is how finding 1 arises. Consider a soft history read for C and partial-file writes for fatal reads.

## Risks
- C r2 is not blocked by finding 2: its EMR reads are soft, and CloudWatch is kept.
- A and B are blocked under the approved role until finding 2 is applied.
