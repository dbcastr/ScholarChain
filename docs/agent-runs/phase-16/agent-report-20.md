# Phase 16 agent report 20: experiment-engineer, derive step for p16-deploy-records-r1

Condensed by the orchestrator. Values, hashes and findings are copied exactly. The human ran the collector at HEAD 84f4232 (decision-05). Its output was "SUCCEEDED raw results in /home/daniel/Projects/ScholarChain/experiments/p16-deploy-records/raw/p16-deploy-records-r1".

STATUS: COMPLETE
OWNER: experiment-engineer

## Validation
- **run-record.json:** SUCCEEDED, sha256 eba27ce7395749379330e14b0af8dd0c25b1b0035ba06f4d841fe8f3bce33c02.
- **Raw file:** deployment-checks.jsonl aa8d3ac10306ebc98fd7e1b9f309c68eb8dbec9fe73ff455d07e869901ca1911, 27 lines. It matches the record, and the directory holds no unlisted files.
- **Manifest:** eb3ad593d3f37a9119fdb52b252386b53852ad8f303585c3976e3ce176432d1a, which matches.
- **Collector:** offline_run.py 6229229e…591d and p16common.py 5257bfcf…3b20, both matching. deploy_records.py is 4de223a3f82d34eacf4e3242d70d060f0312f66fdfc07ebf6f3546b11ed7dc67.
- **Inputs:** none, by design. deploymentsDir is reports/deployments at the run commit.
- **Approval:** taken from run-record.json. sha256 e2f5103053ad075f76539823588faf18d3f12b2c97578ca2a1abb4220beddbee, expires 2026-11-30T12:00:00Z.
- **Commits:** commitSha 2c6c868, headSha 84f4232. The only difference between them is the approval record.
- **Refusals:** none.

## Measured facts (deploy-records-v1)
- **Derived files:**
  - deployment_checks.csv 3687ec41bc74904f2790d90b124d29301d92bfed841dcf5268ebadc3e79ed393
  - deployment_summary.csv 8129f79c2cbd09ee7784fb01b9e35217145975d883692153bf168fd59a59ba8d
  - summary.md e4e8b51bce6eaf39df19c8c8ac0703d4a76bf1525e0e9b5d49b96ec07057e120
  - derived-manifest.json a2c978dff361a4bd5fdf04287be1346d63e0fe058c24de7775141bc59253cb4d
- **Records:** 27 deployments, 14 in Phase 14 and 13 in Phase 15.
  - Outcomes: SUCCEEDED 20, APPLY_FAILED 2, VERIFICATION_FAILED_NO_ROLLBACK_TARGET 2, ROLLBACK_FAILED 2, ROLLED_BACK 1. The failures are kept as negative results.
- **Checks** (k/n, Clopper-Pearson 95%):

  | Check | k/n | CP 95% interval |
  |---|---|---|
  | approvalRecordCommitted | 27/27 | [0.872297, 1] |
  | planShaMatches | 27/27 | [0.872297, 1] |
  | gitShaMatches | 27/27 | [0.872297, 1] |
  | gitShaIsCommit | 27/27 | [0.872297, 1] |
  | headDescends | 27/27 | [0.872297, 1] |
  | reportPresent | 27/27 | [0.872297, 1] |
  | smokePresent | 25/27 | [0.757102, 0.9909] |
  | bound to an approved plan | 27/27 | [0.872297, 1] |

  - The two records missing a smoke test are exactly the two APPLY_FAILED deployments, 20261115T194642Z-c5b5694d5024 and 20261123T224734Z-cf94167280aa.
- **Failed and rolled-back deployments:**
  - ROLLED_BACK: 20261119T040908Z-f54ce9e35303
  - ROLLBACK_FAILED: 20261119T013909Z-539dba9b5dc2 and 20261124T041017Z-5960e0592a53
  - VERIFICATION_FAILED_NO_ROLLBACK_TARGET: 20261115T233002Z-2c20dbd83351 and 20261118T214058Z-77bd7d228376
  - The agent's interpretation, not measured: in ID order, a later SUCCEEDED deployment follows every failure, and each phase ends on a SUCCEEDED deployment.

## Limitations (not emitted by deploy-records-v1)
- No durations, no smoke pass/fail results (presence only), no rollback or recovery times, and no interval on 20/27 SUCCEEDED.
- These are offline consistency checks over committed records. A live re-deployment was out of scope (decision-01).

## Anomalies
1. Deployment 20261124T000249Z-f8b4c9315562 binds the misspelled approval path docs/agent-runs/phase-15/plan-aproval-2.md. Its deployment.json, line 8, records the same path. The file is committed and tracked, and its plan_sha256 and git_sha match, so the binding holds. This is a naming inconsistency in committed Phase 15 evidence.
   - Orchestrator note: the file is a human-owned committed record from a ratified phase. It is not renamed, because renaming would break the path recorded in deployment.json. The inconsistency goes into the write-up as a fact.
2. Every deployment comes from Phase 14 or Phase 15.

## Identifying metadata
The regex scan found no AWS account ID, no ARN, no amazonaws hostname and no /home/ path. Present: git SHAs, deployment IDs, approval paths, tool versions, and approvedBy "Daniel".

COST: USD 0.
