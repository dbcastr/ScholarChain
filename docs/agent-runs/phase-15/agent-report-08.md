# Phase 15 agent report 08: experiment-engineer, repair 02 (M2 and M3)

Archived by the orchestrator on 2026-11-19, verbatim from the agent's final report. (agent-report-07.md is reserved for the infra-engineer repair 02 report.)

STATUS: COMPLETE
OWNER: experiment-engineer
WORK ORDER: Phase 15 repair 02, experiment-engineer part (review-report-02 findings M2 and M3). Fix experiments/tools/derive.py, add tests, update experiments/README.md where its claims change, and run `python3 -I -W error::ResourceWarning experiments/tools/test_derive.py`. Limits: no AWS calls, no runs, no commits, writes only under experiments/**.

Both findings are fixed. The self-test now has 24 cases (it had 20) and all 24 pass. I also reverted each fix in a scratch copy, and each revert made one of the new tests fail.

FILES CREATED: none in the repository. One scratch file: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/c1d5cfaa-d0e5-409e-bece-e85df202a846/scratchpad/mutate02.py (the revert check).

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/experiments/tools/derive.py (sha256 0a75287e002010aa3b39b6e3e2b515e7fdd1a4be4b545c3f36da41a02f464a9d). The generator version is now scholarchain-experiment-derive-v5 because the derived outputs gain fields.
- /home/daniel/Projects/ScholarChain/experiments/tools/test_derive.py (sha256 2fbac8cba11d55b0660b0735529121c6b271096d370096275e00138c6ff257db)
- /home/daniel/Projects/ScholarChain/experiments/README.md (sha256 34cef5e7f14f7ff89d75a768c10493d62150445a7c33dc838ba9d7a0c45a2dcb)

CHANGES:
- **M2 (the `--out` check):**
  - New function `raw_tree_of(path)`. `check_out_dir` now resolves the output path with realpath and refuses it if the result has the components `experiments/<x>/raw` anywhere: any experiment, any checkout, including through symlinks and `..`.
  - The refusal happens before anything is written, as before.
  - The docstring, the `--out` help text and README line 14 now say "any experiments/<id>/raw/ tree".
- **M3 (paired series):** new function `paired(a, b)` returns the timestamps where both series have a datapoint, plus the count of timestamps where only one does.
  - **SQS backlog and drain (C):** backlog = Visible + NotVisible only where both are present. Otherwise the backlog cell in queue_timeline.csv is empty. Peak and drain use paired timestamps only. New summary fields `embedding.backlogPairedTimestamps` and `backlogTimestampsSkippedOneSeriesMissing`.
  - **Per-target rate (D):** the rate is null, and never above target, when RunningTaskCount has no datapoint for the ALB minute or its level is 0. The CSV, the summary counts and scaling.svg all follow this rule. New fields `queryLoad.scaling.perTargetPeriodsComputed` and `perTargetPeriodsSkipped`, which counts `albWithoutRunningTaskCount`, `runningTaskCountWithoutAlb` and `runningTaskLevelZero`. The `definitions` text is updated.
  - **EMR cost integral (A, B):** Core + Task is integrated over paired timestamps only.
    - cost_estimate.json gains `pairedTimestamps`, `timestampsSkippedOneSeriesMissing` and `integralIsLowerBound` (true when anything was skipped, because the skipped periods are left out).
    - With no paired timestamp at all, the existing labelled fallback is used (requested CORE/TASK count at collection x lifetime), and the method text says why.
    - New field `emr.costIntegralTimestampsSkippedOneSeriesMissing`.
  - **Additional fixes in the same class (not named in the work order):**
    - The EMR provisioned-series fallback (CoreNodesRunning + TaskNodesRunning, used when TotalNodesRunning is empty) is now paired too. New field `emr.provisionedTimestampsSkippedOneSeriesMissing` (null when TotalNodesRunning is used).
    - The Bedrock `estimatedUsd` is now null unless both token series have datapoints. It used to fill a missing series with 0.
- **Tests:**
  - New: `test_refuses_output_inside_another_experiments_raw_tree`. It targets another experiment's raw run directory, a path below it, its raw root, a `..` path, a symlink and a path below the symlink. It also runs the command-line `main()` and expects exit code 3 with REFUSED. It checks that nothing in the other raw tree changed and that nothing was written. Two positive controls are allowed: another experiment's `derived/`, and a directory named `raw` outside `experiments/<id>/`.
  - New gap tests, one per pair:
    - `test_emr_paired_series_gap`: the integral is 1800 s (filling the gaps with 0 would give 2700), 3 timestamps paired, 2 skipped, lower bound true. The provisioned fallback gives 1 scale-out and 1 scale-in.
    - `test_embedding_backlog_paired_series_gap`: the queue drains at k=6, not at k=3 where only Visible=0 is known. The drain time is 300 s, with 5 timestamps paired and 2 skipped.
    - `test_per_target_rate_paired_series_gap`: 2 periods above target with the longest run 1 (filling the gaps would give 4 and 4). The skipped counts are {1, 1, 1}, and the Bedrock estimate is null when the output-token series is missing.
  - Updated: `test_pipeline_capacity_events_and_cost`. Its fixture has an empty TaskNodesRunning series. That series is no longer read as 0, so the test now expects the labelled fallback: 1500 s for core plus 1500 s for the primary, with 0 paired and 4 skipped timestamps. `test_deterministic_output` now expects v5.
- **README:** the status line, the Layout row for derive.py, the self-test command (now the exact gate command), and a new section "derive.py v5 (Phase 15 repair 02)" with one row per change. The old sentence "The self-test has 20 cases" is replaced by "24 cases" in the v5 section.

COMMANDS RUN:
- Read: repair-02.md, review-report-02.md, agent-report-06.md, and the relevant parts of derive.py, test_derive.py and README.md. I also grepped infra/terraform to confirm the pipeline cluster has a TASK instance group (workflow.tf:220, "task-spot", InstanceCount 0).
- `python3 -I -W error::ResourceWarning experiments/tools/test_derive.py` four times: two expected failures while updating, then OK, then the final OK below.
- `python3 -I .../scratchpad/mutate02.py`: 6 reverts, each run against a scratch copy, all 6 caught.
- git status, find (no `__pycache__`, `derived/` or `raw/` left under experiments/), sha256sum, and an ast parse of both files.
- The guard refused three commands, all false positives on file text, and I did not retry variants:
  - a grep that named a gated script while I looked for EMR config;
  - a `python3 -` heredoc edit whose text matched a gated-script glob;
  - a grep with a "raw/ (refused" pattern.

  I used the Edit tool instead.
- No AWS, terraform, sbt or git-write commands.

TEST RESULTS (exact output of the final run, `python3 -I -W error::ResourceWarning experiments/tools/test_derive.py` from the repository root, exit 0; unittest printed the earlier test lines above these):
```
test_bedrock_throttles_flagged_per_minute (__main__.DeriveTests.test_bedrock_throttles_flagged_per_minute) ... ok
test_dead_letter_seen_only_in_cloudwatch (__main__.DeriveTests.test_dead_letter_seen_only_in_cloudwatch) ... ok
test_deterministic_output (__main__.DeriveTests.test_deterministic_output) ... ok
test_embedding_backlog_paired_series_gap (__main__.DeriveTests.test_embedding_backlog_paired_series_gap) ... ok
test_embedding_drain_and_retries (__main__.DeriveTests.test_embedding_drain_and_retries) ... ok
test_emr_paired_series_gap (__main__.DeriveTests.test_emr_paired_series_gap) ... ok
test_failure_recovery_timeline (__main__.DeriveTests.test_failure_recovery_timeline) ... ok
test_per_target_rate_paired_series_gap (__main__.DeriveTests.test_per_target_rate_paired_series_gap) ... ok
test_percentile_nearest_rank (__main__.DeriveTests.test_percentile_nearest_rank) ... ok
test_pipeline_capacity_events_and_cost (__main__.DeriveTests.test_pipeline_capacity_events_and_cost) ... ok
test_pipeline_counters_instances_and_collection_errors (__main__.DeriveTests.test_pipeline_counters_instances_and_collection_errors) ... ok
test_pipeline_soft_reads_all_failed (__main__.DeriveTests.test_pipeline_soft_reads_all_failed) ... ok
test_query_load_answered_abstained_and_quotas (__main__.DeriveTests.test_query_load_answered_abstained_and_quotas) ... ok
test_query_load_levels (__main__.DeriveTests.test_query_load_levels) ... ok
test_query_load_scaling_tail_and_bedrock (__main__.DeriveTests.test_query_load_scaling_tail_and_bedrock) ... ok
test_record_without_collection_errors_field (__main__.DeriveTests.test_record_without_collection_errors_field) ... ok
test_refuses_changed_or_missing_raw_file (__main__.DeriveTests.test_refuses_changed_or_missing_raw_file) ... ok
test_refuses_output_inside_another_experiments_raw_tree (__main__.DeriveTests.test_refuses_output_inside_another_experiments_raw_tree) ... ok
test_refuses_output_inside_raw (__main__.DeriveTests.test_refuses_output_inside_raw) ... ok
test_refuses_wrong_layout (__main__.DeriveTests.test_refuses_wrong_layout) ... ok
test_requests_csv_malformed_refused (__main__.DeriveTests.test_requests_csv_malformed_refused) ... ok
test_runner_outcome_mismatch_and_quota_read_failure (__main__.DeriveTests.test_runner_outcome_mismatch_and_quota_read_failure) ... ok
test_time_parsing_and_format (__main__.DeriveTests.test_time_parsing_and_format) ... ok
test_unrecovered_episode_is_reported (__main__.DeriveTests.test_unrecovered_episode_is_reported) ... ok

----------------------------------------------------------------------
Ran 24 tests in 0.052s

OK
```
Each revert was caught by a test that failed:
- "M2 same-experiment only": test_refuses_output_inside_another_experiments_raw_tree
- "EMR cost union with 0": test_emr_paired_series_gap
- "provisioned union with 0": test_emr_paired_series_gap
- "backlog union with 0": test_embedding_backlog_paired_series_gap
- "per-target missing level = 1": test_per_target_rate_paired_series_gap
- "bedrock usd missing = 0": test_per_target_rate_paired_series_gap

Final line: "all mutations killed".

sbt check was not run. Only experiments/** changed, which is outside the test-gate pattern, as in the earlier steps. The test still runs with infra-engineer's exact command: standard library only, `-I` safe, and no bytecode is written.

VALIDATION RESULTS: no manifest changed, so no `--validate-manifest` run was needed. After the tests, git status shows no `__pycache__`, no `derived/` and no `raw/` under experiments/.

RUN RECORDS: none; no experiment ran.
RAW RESULT LOCATIONS: none.

DERIVED RESULTS AND LIMITATIONS:
- No derived results, because there are no runs.
- Behaviour change for real runs: if CloudWatch never publishes TaskNodesRunning, the EMR integral now uses the labelled fallback (requested count at collection x lifetime) instead of treating task nodes as 0. The cluster has a TASK group with count 0, so the series is expected to exist, but this is UNVERIFIED. The emr-instances.json timeline estimate is still reported as an independent second estimate.
- With skipped timestamps the EMR integral is a lower bound, and it is labelled as one.

COST: USD 0.

ASSUMPTIONS:
- In this tool, a "paired series" is any sum or ratio of two CloudWatch series. On that basis I also fixed the provisioned-series fallback and the Bedrock estimate, beyond the three items named in the work order.
- An ALB minute with no RunningTaskCount datapoint is still written as a row of requests_per_target.csv with empty rate cells. A RunningTaskCount minute with no ALB datapoint is counted but gets no row, which matches the earlier row set.

RISKS:
- Not changed, outside M3: derive_failure (F) reads a missing `pending` in a runner sample as 0 when it declares recovery (`(pending or 0) == 0`). This is one field of a single ECS describe-services sample, where pendingCount is normally present, not a pair of CloudWatch series. If the orchestrator wants it under the same rule, it is a one-line change plus a test.
- The README and docstring still describe v4 as history. Any write-up that cites earlier derive outputs should cite the generator version.

MANUAL ACTION REQUIRED: none beyond the existing ones: the human commits experiments/** with the cycle-1 change set, including the example-query-load deletion.
BLOCKED-ON OWNER: none.
BLOCKED-ON EVIDENCE: none.
NEXT GATE: review-report-03 (focused re-review of M2 and M3), then human ratification. After that, a reproducible run and immutable raw results reviewed by the human.
