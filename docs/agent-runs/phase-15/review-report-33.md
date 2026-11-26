# Phase 15 review report 33: code-reviewer, re-review after review-report-32 (work order 100; APPROVE, 5 minor findings)

Archived by the orchestrator on 2026-11-26, condensed from the reviewer's report.
- **Scope:** against HEAD 80743fd.
  - infra+scripts diff 49f934f2…b117 and experiments diff 2d774fd5…b6, both confirmed;
  - untracked fixture fb619c1a… and test 2382968f…;
  - check 20261126T100025Z (started 04:00:25 CST) is after every reviewed file, so finding 7 is closed;
  - r1 is unchanged.

VERDICT: APPROVE

## Verified fixed
- **Finding 1:** every count review-32 named is null with a reason when its source is unavailable, and the tests use assertIsNone, including the C {"error"} history placeholder (test_derive.py:1283-1323).
- **Finding 2:** ListBootstrapActions is in ReadProjectEmrClusters (iam.tf:1481-1495), with the same ARN and ResourceTag condition. It is +1 action only; the tftest pin (263-272) includes it; the comments are accurate.
- **Findings 3-6:** fixed as described.
- **Finding 8:**
  - write-through (experiment.sh:110-122) renames only on rc 0 with non-empty output, and leaves no partial file on a normal return; the EXIT trap lists a `.partial` left by a signal.
  - The history read is soft only for C, and the C CloudWatch export follows (run-experiment.sh:694-696).
  - derive handles the {"error"} history consistently.
- **omittedOutputs:** consistent across summary.json, derived-manifest.json and summary.md, deterministic, and disjoint from the written files.
- **Ownership:** clean; no secrets.

## Minor findings
1. **experiment-engineer:** derive.py:1609, 1666, 1681 (A/B) and 2062-2063 (D). paired({}, {}) reports the pairedTimestamps and skipped-timestamp diagnostics and perTargetPeriodsComputed/Skipped as 0 without an export, unlike the C equivalents, which are null.
2. **experiment-engineer:** derive.py:2737-2743. Re-deriving into an existing directory leaves a previously written file that is now omitted (for example r1's v10 queue_timeline.csv) next to a manifest that lists it as omitted. Remove omitted names from out_dir, or refuse.
3. **experiment-engineer:** derive.py:660-662 vs README:1089. metrics_long.csv, series_summary.csv and metrics_timeline.csv are not written without an export, and are not listed in omittedOutputs. List them or narrow the README.
4. **infra-engineer:** experiment.sh:110-122 with run-experiment.sh:500-505, 670-683. Write-through wraps the whole sc_retry, so partial output from a failed attempt is concatenated with a later attempt's output. derive would flag it as invalid JSON. Truncate per attempt, or reword the "no truncated raw file" claims (experiment.sh:107-109, run-experiment.sh:96-99).
5. **infra-engineer:** test-experiment-cli-ops.sh:128-141. policy_actions counts commented-out actions and a commented `effect`. The tftest pin backstops this today. Strip comments, or read the set from the tftest pin.

## Risks
- The IAM change needs a human-approved plan (expected: 1 in-place aws_iam_role_policy update). A and B are blocked under the approved role until it is applied; C r2 is not.
