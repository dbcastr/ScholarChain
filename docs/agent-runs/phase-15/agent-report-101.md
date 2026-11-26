# Phase 15 agent report 101: deploy-engineer, Neptune load-only diagnostics run p15-10k-06-diag-01 (prompt-only work order 73): root cause OUT_OF_MEMORY_ERROR

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.
- **Orchestrator verification:**
  - reports/deployments/pipeline-runs/20261126T003822Z-acfdc5da3d60-p15-10k-06-diag-01/run-manifest.json sha256 c02767a4a6a4e69b522ef1095cf25b88060bf13cb3d9fa4db0e0bb4a29911420;
  - infra/terraform/variables.tf:728-732: neptune_instance_class default db.t4g.medium, and course.tfvars does not override it;
  - the loader submits failOnError TRUE, queueRequest TRUE, updateSingleCardinalityProperties FALSE and parallelism from `neptune.loadParallelism` (AwsNeptune.scala:42-45).

STATUS: COMPLETE
OWNER: deploy-engineer

## Run
- **Record:** docs/agent-runs/phase-15/neptune-load-only-approval-p15-10k-06-diag-01.md (commit 60c921a, a child of P acfdc5d). Outputs reports/deployments/20261126T001556Z-103690d530f2/outputs.json (5cad255a…).
- **Command:** `scripts/run-bounded-pipeline.sh --env course --neptune-load-only --approval-record … --outputs-file …`, exit 0. All gates passed, including the lock held by exactly run-cdd1c95b….
- **Verdict:** `RESULT PASS load-only execution neptune-load-only-acfdc5da3d60-p15-10k-06-diag-01: neptune-load exit 6: a recorded load failed and the loader requested its stored errors (the expected diagnostics outcome); …`
- **Execution:** SUCCEEDED, 2026-11-26T00:33:16Z to 00:37:56Z. Outcome LOAD_FAILED_ERRORS_REQUESTED, task exit 6, storage-loader:23, task 46caf14c4a3f44289350e329085e02f3.
- **Log:** /scholarchain/course/ecs/pipeline-storage-loader, stream pipeline/storage-loader/46caf14c4a3f44289350e329085e02f3 (7 events, read with read-only access).

## Loader diagnostics (verbatim)
```
neptune-load: load cb882447-f76b-47da-945f-921d4aebf802 status=LOAD_CANCELLED_DUE_TO_ERRORS totalRecords=30628 totalTimeSpent=6.0 insertErrors=1 parsingErrors=0 datatypeMismatchErrors=0 retryNumber=0 totalDuplicates=0 feedCount=LOAD_FAILED:1,LOAD_NOT_STARTED:6 errorCodes=OUT_OF_MEMORY_ERROR
neptune-load: load cb882447-f76b-47da-945f-921d4aebf802 failed feed nodes/AuthorMention-00000.csv LOAD_FAILED
neptune-load: load cb882447-f76b-47da-945f-921d4aebf802 error 1/1 code=OUT_OF_MEMORY_ERROR file=nodes/AuthorMention-00000.csv record=0 message="Out of memory error. Resume load and try again."
neptune-load: load 951e7773-dcf9-4644-a390-801885649659 status=LOAD_FAILED_BECAUSE_DEPENDENCY_NOT_SATISFIED totalRecords=0 totalTimeSpent=0.0 insertErrors=0 parsingErrors=0 datatypeMismatchErrors=0 retryNumber=0 totalDuplicates=0 feedCount=LOAD_NOT_STARTED:9 errorCodes=-
neptune-load: Neptune load cb882447-f76b-47da-945f-921d4aebf802: LOAD_CANCELLED_DUE_TO_ERRORS (loader error codes: OUT_OF_MEMORY_ERROR)
```
- **Root cause:** a server-side out-of-memory error on the Neptune writer while inserting the first vertex file (AuthorMention, 139,941 rows), after 30,628 records in 6 s. It is not a parsing or format error: parsingErrors 0, datatypeMismatchErrors 0.
- The relationship load never started (dependency not satisfied). There are no "details unavailable" lines, and no names or values in the logs.
- **Summary:**
  - nothing resubmitted (both loads ALREADY_SUBMITTED; 17 files already present); plan hash 48086334…;
  - nodes: AuthorMention 139,941, Institution 1,397, Researcher 42,633, Topic 419, Venue 468, Work 10,633;
  - relationships: AFFILIATED_WITH 22,598, AUTHORED 49,064, COAUTHORED_WITH 242,251 (not selected), HAS_TOPIC 29,349, PUBLISHED_IN 10,633, RESOLVES_TO 137,980.

## Risks and next steps
- The writer instance (db.t4g.medium) is likely too small for the loader's parallelism (inference).
- Rerunning load-only unchanged only reproduces exit 6, because the loader does not resubmit claimed loads.
- The lock remains held by run-cdd1c95b….
- The evidence directory must be committed before any further run.
