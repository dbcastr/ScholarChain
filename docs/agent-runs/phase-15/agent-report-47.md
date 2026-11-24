# Phase 15 agent report 47: deploy-engineer, bounded pipeline run p15-10k-01 (FAILED)

Archived by the orchestrator on 2026-11-23, condensed from the agent's final report.
- Evidence: reports/deployments/pipeline-runs/20261124T010517Z-0cf78956af9b-p15-10k-01/. It holds run-manifest.json (written by the script, schema bounded-pipeline-run-v5) and run-report.md (written by the agent). It was uncommitted when this report was archived.
- Orchestrator verification (read-only), from run-manifest.json:
  - runId p15-10k-01, status FAILED, the execution ARN below;
  - approvalRecord docs/agent-runs/phase-15/pipeline-approval-p15-10k-01.md;
  - exactly one stage record: hadoop, SUCCEEDED, 00:30:53-00:46:32, 5 YARN applications. There is no entity-resolution record.

STATUS: FAILED
OWNER: deploy-engineer
WORK ORDER: work-order-21-pipeline.md.

## Run
- The approved bounded-pipeline script, with `--env course --approval-record docs/agent-runs/phase-15/pipeline-approval-p15-10k-01.md --outputs-file reports/deployments/20261124T000249Z-f8b4c9315562/outputs.json`: exit 70, "execution run-0cf78956af9b-p15-10k-01 ended FAILED".
- Execution: arn:aws:states:us-east-1:577638354140:execution:scholarchain-course-pipeline:run-0cf78956af9b-p15-10k-01.
- Configuration sha256 d6b42464… (input 10k).
- Snapshots: dblp 2026-10-03, orcid 2026-10-22, crossref 2026-11-23, openalex 2026-11-23.
- The preflight passed every check:
  - clean tree, and HEAD = P plus the approval record only;
  - outputs sha256, account, Region and environment;
  - the Neptune lock was absent;
  - jar provenance for P;
  - C..P has 13 paths, all under reports/ or docs/agent-runs/.

## Timeline (UTC, 2026-11-24)
| Stage | Time | Result |
|---|---|---|
| CreateCluster j-020841118FHF2H3D1AKQ (1 + 1 m5.xlarge, on-demand) | 00:25:56-00:30:44 (4 min 48 s) | OK |
| HadoopStage (normalize, identifiers, blocking, candidates, teams) | 00:30:52-00:46:34 (15 min 42 s) | COMPLETED |
| EntityResolutionStage, step s-02486453MOD7AHJ4ES32 | 00:49:25-00:57:40 (8 min 15 s) | **FAILED**, no EMR FailureDetails, no stage record |
| TerminateAfterFailure | cluster ended 01:04:43 | normal failure path (USER_REQUEST by the state machine) |
| Spark, RecordRunManifest, MetricsLoad, NameIndexLoad, EmbedEnqueue, EmbedWork, NeptuneLoad | | not reached |

- Hadoop run ID run-986dfd90…. Its output stays in the curated bucket. No counters were collected.
- About 7 minutes between the ER failure and the cluster ending are unexplained.
- The Step Functions error and cause were not observed. The execution history is encrypted, and the read-only principal has no kms:Decrypt on key d1e38f78-….

## Results against the work order
- EmbedEnqueue against 900 s: **not measured**. It is still unverified before a 50K run.
- Counts: none produced. 0 vectors embedded.
- Neptune load: not reached. The lock was absent before the run. It was not re-read afterwards, because of the same KMS denial.
- Embedding queue and DLQ: 0 and 0.
- Alarms: only the two query-api scale-in AlarmLow alarms.
- Cost: about USD 0.35 of EMR, against the USD 10 bound.

## Notes
- The agent's aws-mcp GetObject script for the step logs was refused by the guard because it used the builtin `type`. It was not retried.
- The step logs are unread:
  - s3://scholarchain-course-logs-577638354140/logs/emr/j-020841118FHF2H3D1AKQ/steps/s-02486453MOD7AHJ4ES32/ (stderr.gz 174 B, stdout.gz 560 B, controller.gz 1338 B, syslog.gz 140 B);
  - the YARN container logs under the cluster prefix.
- No evidence archive was created, because none was approved for this run.

RISKS:
- The approval record p15-10k-01 is consumed, and the execution name cannot be reused.
- Partial outputs remain in S3: the Hadoop run directory, the release jars and hadoop.json. Nothing was cleaned up or repaired.

BLOCKED-ON OWNER: decided from the step logs.
- entity-resolution-engineer, for an application error in the ER job;
- infra-engineer, for a step-argument, classpath, memory or input-path problem in the state machine.

NEXT GATE:
1. The human commits the run evidence.
2. Diagnose the ER step logs.
3. Route the fix.
4. A rerun needs a new run_id and approval record. If code changes, it also needs a new P, new jars and probably a deploy.
