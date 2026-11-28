# Deployment records (deploy-records-v1), run p16-deploy-records-r1

27 deployment records; results {'APPLY_FAILED': 2, 'ROLLBACK_FAILED': 2, 'ROLLED_BACK': 1, 'SUCCEEDED': 20, 'VERIFICATION_FAILED_NO_ROLLBACK_TARGET': 2}. Failed and rolled-back deployments are kept as negative results. A live re-deployment was not performed (offline scope).

| check | k | n | share |
|---|---|---|---|
| approvalRecordCommitted | 27 | 27 | 1 |
| planShaMatches | 27 | 27 | 1 |
| gitShaMatches | 27 | 27 | 1 |
| gitShaIsCommit | 27 | 27 | 1 |
| headDescends | 27 | 27 | 1 |
| reportPresent | 27 | 27 | 1 |
| smokePresent | 25 | 27 | 0.925926 |
| bound to an approved plan (first five checks) | 27 | 27 | 1 |
