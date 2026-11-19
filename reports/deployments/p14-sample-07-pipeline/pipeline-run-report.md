# Bounded pipeline run p14-sample-07: execution report

Owner: deploy-engineer. Result: **FAILED** (script exit 70).

**Repair 25 works.** HadoopStage, EntityResolutionStage and SparkStage all SUCCEEDED on EMR. This is the first cloud run in which entity resolution and Spark completed. The ER and Spark records both carry `jvm` = Java 17 (`/usr/lib/jvm/jre-17`, source `hadoop-envvars`, class version 61 = jar class version 61). The state machine terminated the cluster through its normal `TerminateCluster` state. RecordRunManifest (CREATED) and MetricsLoad (720 items) succeeded.

**The run failed in NameIndexLoad.** The storage-loader task (`storage-loader:8`) exited 4 after about 4 s. It refused the entity-resolution run directory: `LOAD_EXPORT_UNLISTED_FILE researchers/; LOAD_EXPORT_UNLISTED_FILE assignments/`. The cause is zero-byte S3 directory-marker objects in the ER run directory (see the diagnosis). EmbedEnqueue, EmbedWork and NeptuneLoad did not run.

## Preflight (verified before execution)

| Item | Value |
|---|---|
| Working tree | clean (`git status --porcelain` empty) |
| HEAD | `d3e1d3f34c63ec61181461eb2835c618a97f79bb` = P plus only the approval record (the script's gate printed this) |
| Approved commit P (code version) | `1fcd4ad627ed245c6eb0fa44ba6d695af1f984c5` (committed 2026-11-18T03:01:55Z) |
| Deployed commit C (image tag) | `2a49cb01bee9897d4ba77af52f4b85b00423bbe5` (plan d6908f77, deployment 20261118T025021Z-2a49cb01bee9). C..P has 10 paths, all under reports/ or docs/agent-runs/ |
| Approval record | `docs/agent-runs/phase-14/pipeline-approval-p14-sample-07.md`: run_id p14-sample-07, approved by the human architect, expires 2026-11-20T18:00:00Z, cost bound USD 10, neptune_load false |
| Outputs file | `reports/deployments/20261118T025021Z-2a49cb01bee9/outputs.json`, sha256 `cf8d6979104a372cbe2d95e691b12583ffa24af6e394045a3102af422359b1e2` (equals the record) |
| Account / Region / environment | 577638354140 / us-east-1 / course. The record, the outputs and the caller agree. The read-only inspection principal is `ScholarChain-READONLY` |
| Configuration | `infra/config/scholarchain-config-course.yaml` sha256 `afacc65229bf84ad0489d6f4eb78dc03bfb939400614956f75a12880a28f8cd0` = deployed (key `config/course/afacc652.../scholarchain-config.yaml`) |
| Pipeline task definitions (outputs) | storage-loader:8, embed-enqueue:8, embed-work:8 |
| Job jars (built at P, Git-Dirty false; provenance gate passed) | hadoop `14c1f895189da4ce48208fb959aebb4fae83d01c90f5cf0f72f00f9b701804f6`; entity-resolution `c660d5e484e2e45e72b369411f3035d8558118dbfcd6ab18bc9f2233ee3d23fb`; spark-analytics `9950cbc68ee7f5c2ecf729db9c71f9dd4b209b2ada2778ca172b15fad4ae6d16` |
| Pre-run state (read-only) | No active EMR cluster. 5 earlier executions, none named run-1fcd4ad627ed-p14-sample-07 (the script's own gate also confirmed ExecutionDoesNotExist) |

All script gates passed. The jars and SHA256SUMS were uploaded to `s3://scholarchain-course-artifacts-577638354140/releases/1fcd4ad627ed245c6eb0fa44ba6d695af1f984c5/`.

## Command

```text
scripts/run-bounded-pipeline.sh --env course --approval-record docs/agent-runs/phase-14/pipeline-approval-p14-sample-07.md --outputs-file reports/deployments/20261118T025021Z-2a49cb01bee9/outputs.json
```

The command ran with no wrapper, the default `--max-wait-minutes` (660), `--attempt 1` and `--adjudicator none`. It ran as a background tool call. Exit code **70**: `RESULT FAIL exit=70 execution run-1fcd4ad627ed-p14-sample-07 ended FAILED`. The full output is in `reports/deployments/pipeline-runs/20261118T033102Z-1fcd4ad627ed-p14-sample-07/script-output.log`.

## Execution

| Item | Value |
|---|---|
| Execution | `arn:aws:states:us-east-1:577638354140:execution:scholarchain-course-pipeline:run-1fcd4ad627ed-p14-sample-07` |
| Input | `{codeVersion: P, attempt: "1", adjudicator: "none", neptuneLoad: false}` |
| Start / end | ExecutionStarted 03:10:04.285Z; ExecutionFailed 03:30:37.204Z (`ScholarChain.LoadStageFailed`) |
| Script | started 03:10:02Z (manifest `startedAt`); manifest recorded 03:31:07Z |
| Dataset snapshots (configuration) | dblp 2026-10-03, openalex 2026-10-14, orcid 2025-10-20, crossref 2026-10-21, opencitations 2026-09-08 |

DescribeExecution and GetExecutionHistory are refused for the read-only principal (KmsAccessDeniedException on key d1e38f78-5340-4ce6-8d89-8f409c292bf8). The timeline below comes from the vended log group `/aws/vendedlogs/states/scholarchain-course-pipeline` (69 events).

| State | Entered (UTC) | Exited (UTC) | Duration | Outcome |
|---|---|---|---|---|
| ValidateRunInput | 03:10:04.308 | 03:10:04.308 | 0 s | passed |
| CreateCluster (createCluster.sync) | 03:10:04.308 | 03:15:49.865 | 5 min 45.6 s | TaskSucceeded (cluster ready at 03:15:20.8, 5 min 16 s after creation) |
| HadoopStage (addStep.sync) | 03:15:49.865 | 03:21:48.802 | 5 min 58.9 s | **TaskSucceeded**: step `s-06264441DV9X7FSNVP8X` COMPLETED |
| EntityResolutionStage (addStep.sync) | 03:21:48.802 | 03:22:45.346 | 56.5 s | **TaskSucceeded**: step `s-003671527EV01B2B04IF` COMPLETED |
| SparkStage (addStep.sync) | 03:22:45.346 | 03:25:51.020 | 3 min 5.7 s | **TaskSucceeded**: step `s-07897912DUH60GKRP3CQ` COMPLETED |
| TerminateCluster (terminateCluster.sync) | 03:25:51.020 | 03:27:51.654 | 2 min 0.6 s | TaskSucceeded (cluster TERMINATED at 03:27:38.3) |
| ReadEntityResolutionRecord / ReadSparkRecord / CheckStageRecords | 03:27:51.654 | 03:27:52.252 | 0.6 s | succeeded |
| RecordRunManifest (ecs runTask.sync) | 03:27:52.252 | 03:28:47.096 | 54.8 s | TaskSucceeded, task exit 0, outcome CREATED |
| MetricsLoad (ecs runTask.sync) | 03:28:47.096 | 03:29:45.734 | 58.6 s | TaskSucceeded, task exit 0, 720 loaded |
| NameIndexLoad (ecs runTask.sync) | 03:29:45.734 | 03:30:37.127 | 51.4 s | **TaskFailed** `States.TaskFailed`: container exit code 4 |
| LoadStageFailed (Fail) | 03:30:37.127 | | | ExecutionFailed `ScholarChain.LoadStageFailed` |
| EmbedEnqueue, EmbedWork, NeptuneLoad | not entered | | | (NeptuneLoad would be skipped anyway: neptuneLoad false) |

## Run IDs and output locations

| Stage | Run ID | Run directory | Objects / bytes (ListObjectsV2) |
|---|---|---|---|
| Hadoop | `run-da66dd4b66d881a084042b3630c9b5c5432886d099e57c46dd9a32835c39ab25` | `s3://scholarchain-course-curated-577638354140/curated/hadoop/run=run-da66dd4b66d881a084042b3630c9b5c5432886d099e57c46dd9a32835c39ab25/snapshot=crossref-2026-10-21_dblp-2026-10-03_openalex-2026-10-14_opencitations-2026-09-08_orcid-2025-10-20` | 73 / 710,381 B (normalize 31, teams 17, blocking 9, reports 6, identifiers 5, candidates 3, run-manifest.json, graph-export-manifest.json). No directory markers |
| Entity resolution | `run-b424fabbed09aadc3a79978637580616a070e904b1c47ff645e426d2661d71a9` | `s3://scholarchain-course-curated-577638354140/curated/entity-resolution/run=run-b424fabbed09aadc3a79978637580616a070e904b1c47ff645e426d2661d71a9/` | 24 / 448,588 B: 13 data and report objects plus **11 zero-byte directory markers** (listed in the diagnosis) |
| **Spark graph** | **`run-34a0c96874df837ec5145717f230cd8a43c1eda806456f379adff65789a68fa2`** | `s3://scholarchain-course-graph-577638354140/graph/spark-graph-analytics/run=run-34a0c96874df837ec5145717f230cd8a43c1eda806456f379adff65789a68fa2/` | 127 / 1,328,360 B (graph-nodes 13, graph-edges 13, load-exports 13, semantic-summaries 11, researcher-metrics 7, coauthor-edges 7, bridges 7, path-evidence 7, supporting-work-ids 7, communities 6, components 6, distance-estimates 6, community-edges 5, load-manifests 5, temporal-changes 3, integrity-violations 2, reports 2, work-identity-links 2, edge-measure-exclusions 1, input-rejects 1, run-manifest.json, graph-analytics-manifest.json). Three markers: the run root, `load-manifests/`, `reports/` |
| Stage records | | `s3://scholarchain-course-reports-577638354140/reports/pipeline/run-1fcd4ad627ed-p14-sample-07/` | 3: hadoop.json 1841 B, entity-resolution.json 790 B, spark.json 778 B |
| Hadoop YARN marker | | `s3://scholarchain-course-reports-577638354140/reports/pipeline/hadoop-runs/run-da66dd4b66d881a084042b3630c9b5c5432886d099e57c46dd9a32835c39ab25.json` | |

The Spark graph run's MANIFEST was recorded in the run ledger. RecordRunManifest logged `outcome CREATED`, content hash `sha256:45194070423eb1b5a175cb18cdd6e79adb6bb030bd99641bc53b9af47aff9563` of `.../run-manifest.json`.

## Stage records

The script read the three records during its own run and embedded them whole in the run manifest. I made no separate SSE-KMS read: the read-only principal has no kms:Decrypt.

- **hadoop**: SUCCEEDED, 03:15:51Z to 03:21:41Z (5 min 50 s). `mapreduceFramework: yarn`. YARN applications `application_1794971650223_0001` to `_0005` (normalize, identifiers, blocking, candidates, teams), all RAN and verified by this execution.
- **entity-resolution**: SUCCEEDED, 03:21:50Z to 03:22:28Z (38 s). `jvm` = `{javaHome: /usr/lib/jvm/jre-17, javaBinary: /usr/lib/jvm/jre-17/bin/java, javaSource: hadoop-envvars, javaSpecificationVersion: "17", javaClassVersion: 61, jarClassVersion: 61}`. No `failure` member.
- **spark**: SUCCEEDED, 03:22:46Z to 03:25:40Z (2 min 54 s). `jvm` is identical to the entity-resolution value. No `failure` member.

**Counters were not read.** The Hadoop counters (`reports/pipeline-report.json` and `reports/*-counters.json` in the Hadoop run directory), the ER report (`reports/er-run-report.json`, 3508 B) and the Spark reports are SSE-KMS, and the read-only principal has no kms:Decrypt. The record does not embed counters. The loader summaries give these counts: MetricsLoad loaded 720 items (80 metric items, 640 ranking items; 0 skipped, 0 rejected, no duplicates). RecordRunManifest loaded 1.

## ECS pipeline tasks (task-definition revisions actually used)

All three tasks used **`scholarchain-course-pipeline-storage-loader:8`**. Image `services:2a49cb01bee9897d4ba77af52f4b85b00423bbe5`, digest `sha256:b15d43d289fab1cb37b8e2d9c2c09d91f9b5ed3a94c5c00df2869529c8edfc02`. Started by AWS Step Functions in cluster `scholarchain-course-cluster`. This confirms that the state machine references revision :8 for the storage loader. No embed-enqueue or embed-work task started, so their revisions (:8 in the outputs) are **not confirmed by this run**.

| State | Task | Started / stopped | Command | Exit |
|---|---|---|---|---|
| RecordRunManifest | `43ade302d9c441ebbd94b5961aaaa429` | 03:28:14.4 / 03:28:45.9 | `record-run-manifest --graph-run-id run-34a0c968... --graph-run-dir s3://.../graph/spark-graph-analytics/run=run-34a0c968.../` (timeout 300) | 0 (OK, CREATED, 4.8 s) |
| MetricsLoad | `193d0d6d148842558b6f9e8f4c8e5972` | 03:29:08.4 / 03:29:44.5 | `metrics-load ... --max-rejects 0` (timeout 1800) | 0 (OK, 720 loaded, 10.7 s) |
| NameIndexLoad | `8c97d8f652ca4fda9f3bc8cc962795fb` | 03:30:04.7 / 03:30:35.9 | `name-index-load --er-run-id run-b424fabb... --er-run-dir s3://.../curated/entity-resolution/run=run-b424fabb.../ --graph-run-id run-34a0c968... --graph-run-dir ... --max-ids-per-list 100 --max-rejects 0` (timeout 1800) | **4** |

NameIndexLoad log (`/scholarchain/course/ecs/pipeline-storage-loader`, stream `pipeline/storage-loader/8c97d8f652ca4fda9f3bc8cc962795fb`):

```text
name-index-load: entity-resolution run s3://scholarchain-course-curated-577638354140/curated/entity-resolution/run=run-b424fabbed09aadc3a79978637580616a070e904b1c47ff645e426d2661d71a9/ refused: LOAD_EXPORT_UNLISTED_FILE researchers/; LOAD_EXPORT_UNLISTED_FILE assignments/
{"schemaVersion":"storage-loader-summary-v1","command":"name-index-load","status":"FAILED","exitCode":4,"runId":"run-b424fabb...","loaded":0,"skipped":0,"rejected":0,"durationMs":4249,"details":{},"error":"... refused: LOAD_EXPORT_UNLISTED_FILE researchers/; LOAD_EXPORT_UNLISTED_FILE assignments/"}
```

Nothing was written to the name index (`loaded 0`, `details {}`).

## EMR cluster

| Item | Value |
|---|---|
| Cluster | `j-00212323SMBL2REWWGS3` (`scholarchain-course-pipeline-run-1fcd4ad627ed-p14-sample-07`), emr-spark-8.1.0, Spark 4.1.1, us-east-1c, instance groups |
| Created / ready / ended | 03:10:04.577Z / 03:15:20.768Z / 03:27:38.314Z (lifetime 17 min 34 s) |
| Termination path | TERMINATED, `USER_REQUEST`. The "user" is the state machine's normal `TerminateCluster` state: CloudTrail TerminateJobFlows at 03:25:51Z by `assumed-role/scholarchain-course-pipeline-states`, `jobFlowIds [j-00212323SMBL2REWWGS3]`. Nobody terminated it manually |
| Steps | `hadoop-normalize` `s-06264441DV9X7FSNVP8X` COMPLETED (03:15:50.3 to 03:21:42.5); `entity-resolution` `s-003671527EV01B2B04IF` COMPLETED (03:21:49.5 to 03:22:31.6); `spark-graph-analytics` `s-07897912DUH60GKRP3CQ` COMPLETED (03:22:46.2 to 03:25:42.2) |
| Step logs (SSE-KMS) | `s3://scholarchain-course-logs-577638354140/logs/emr/j-00212323SMBL2REWWGS3/steps/<step-id>/`: hadoop stderr 313 B, stdout 1448 B; ER stderr 49 B, stdout 1707 B; Spark stderr 402,101 B, stdout 7327 B |
| Instances (all m5.xlarge, on demand) | primary `i-03f9bb42f8c398d44` 03:10:12 to 03:27:38. Core: `i-01d341f222d1075ec` 03:10:12 to 03:25:10; `i-07b6d2ca29d4b0c74` 03:18:58 to 03:27:38; `i-0580d79d1e888659d` 03:25:10 to 03:27:38. At most 2 core instances ran at once |
| Core capacity changes | One core instance was added during the Hadoop stage, and one was replaced at 03:25:10. My inference is that EMR managed scaling did this, within the approved Terraform policy (`workflow.tf` `emr_compute_limits`: minimum `emr_core_count`, maximum `emr_max_capacity_instances`, default 3). GetManagedScalingPolicy is denied for the read-only principal (UNVERIFIED). No agent changed capacity |
| NormalizedInstanceHours | 24 |
| Active clusters after the run | none |

## Diagnosis (read-only)

1. **Verified: repair 25 fixed sample-06's failure.** ResolveCli ran on the Hadoop JVM (Java 17) and produced an ER run with a run manifest. The Spark job ran on YARN on Java 17 and produced a graph run. Both records carry the `jvm` member, and the class-version preflight passed (61 = 61).
2. **Failing state: NameIndexLoad. Cause (verified in code and listing): S3 directory markers in the ER run directory.**
   - The ER run directory holds 11 zero-byte objects whose keys end in `/`. They are the run root (`run=run-b424fabb.../`), `adjudication/`, `assignments/`, `decisions/`, `decisions/accepted/`, `decisions/conflict/`, `decisions/rejected/`, `decisions/unresolved/`, `pair-decisions/`, `rejects/`, `reports/` and `researchers/`. All have timestamps 03:22:22 to 03:22:26Z, during the ER stage's publication. The wrapper publishes the local run directory with `hadoop fs -copyFromLocal` (`infra/emr/steps/scholarchain-stage.sh`, "Entity-resolution publication"), and the S3A connector writes directory markers for the directories it creates. That this is the mechanism is an inference.
   - `modules/storage/src/main/scala/scholarchain/storage/loaders/ErRunInput.scala` lines 106-116 (`dataset(dir)`) list the prefix `<runDir>/<dir>/`, strip the prefix from every key, and add `LOAD_EXPORT_UNLISTED_FILE "<dir>/<name>"` for every name that is not a part file. The marker key `researchers/` becomes the empty name, so it is reported as exactly `researchers/`. The same happens for `assignments/`, which matches the log line character for character.
   - MetricsLoad passed on the Spark run, which has markers only at the run root, `load-manifests/` and `reports/`. Its dataset directories (Spark's own S3A writes) have no markers, and `SparkLoadExport` checks only the declared dataset directories.
3. **Ownership of the fix (a decision for the orchestrator and the human).** The storage loader's strict listing and the wrapper's publication disagree about the publication contract.
   - **storage-engineer** (`modules/storage`, `ErRunInput.dataset`): accept a zero-byte object whose key equals the listed prefix (the S3 directory-marker convention), possibly also in `SparkLoadExport` and `EmbeddedUnitFile` (line 372, used by the embedding stages), with a feature test.
   - **infra-engineer** (`infra/emr/steps/scholarchain-stage.sh`): publish the ER run without directory markers.
   - Either fix needs a new plan, an approval and a deploy if the image or the wrapper changes.
   - Risk to check: the embedding stages (`EmbeddedUnitFile`) have the same kind of unlisted-file check. Whether the markers in the Spark run (`load-manifests/`, root) would trip EmbedEnqueue or EmbedWork is UNVERIFIED, because they did not run.
4. **No IAM, network or capacity problem was observed.** Every EMR step and ECS task started, ran and stopped normally. The failure is a deterministic data-contract refusal (exit 4), not a timeout or a start failure.

## Health and alarms

- `scholarchain-course-pipeline-failed` is in ALARM since 03:31:10Z. This is expected for a failed execution.
- dynamodb-read-throttles, dynamodb-write-throttles, embedding-dlq-not-empty, query-job-backlog-age and query-job-dlq-not-empty are all OK.
- No ECS task is running. No EMR cluster is active. The deployed services were not touched (services toggle off).

## Per-stage durations (summary)

| Stage | State duration | Notes |
|---|---|---|
| ValidateRunInput | 0 s | |
| CreateCluster | 5 min 45.6 s | ready after 5 min 16 s |
| HadoopStage | 5 min 58.9 s | step 5 min 52.2 s; record 5 min 50 s |
| EntityResolutionStage | 56.5 s | step 42.1 s; record 38 s |
| SparkStage | 3 min 5.7 s | step 2 min 56.1 s; record 2 min 54 s |
| TerminateCluster | 2 min 0.6 s | cluster ended 03:27:38.3 |
| RecordRunManifest | 54.8 s | task run 31.5 s; loader 4.8 s |
| MetricsLoad | 58.6 s | task run 36.0 s; loader 10.7 s |
| NameIndexLoad | 51.4 s | FAILED; task run 31.2 s; loader 4.2 s |
| EmbedEnqueue / EmbedWork | not run | |
| Execution total | 20 min 32.9 s | 03:10:04.3 to 03:30:37.2 |
| Script wall time | about 21 min 5 s | 03:10:02 to 03:31:07 |

## Cost estimate (UNVERIFIED list prices)

EMR instance time was about 43.6 instance-minutes of m5.xlarge (primary 17.4, cores 15.0 + 8.7 + 2.5), or 0.73 instance-hours. At about USD 0.192/h for EC2 plus USD 0.048/h for EMR, that is about USD 0.17. The rest is small: three Fargate tasks (1 vCPU, about 100 s in total), 721 DynamoDB writes, EBS, S3, KMS, Step Functions (69 events) and CloudWatch. The total is about **USD 0.25**. The standing NAT gateway is not included. This is well under the USD 10 bound.

## Evidence

- Run manifest: `reports/deployments/pipeline-runs/20261118T033102Z-1fcd4ad627ed-p14-sample-07/run-manifest.json` (sha256 `5580bb87b18eb5de5b3eb6d109c91af6da2a95ad94c8fc3300f97f79a71ba2a0`, bounded-pipeline-run-v5, status FAILED, all three stage records embedded)
- Script output: `reports/deployments/pipeline-runs/20261118T033102Z-1fcd4ad627ed-p14-sample-07/script-output.log` (sha256 `797f812415f02d6196a3ceb27a866a9650813014865331bf4fecdabd29ca2e61`)
- Archive: `reports/deployments/p14-sample-07-pipeline/evidence/` (archive.json sha256 `a47e5f9850f5bd9e31d8bb915cd0eb94db14a62d41350c0ae6d8ddffb2b46df8`, SHA256SUMS; `sha256sum -c` OK)
- This report: `reports/deployments/p14-sample-07-pipeline/pipeline-run-report.md`

## Rollback and follow-up

There was nothing to roll back. No deployed service changed, and the state machine terminated the cluster through its normal path. Run ID p14-sample-07 is consumed, and no further execution was started.

These effects persist, and all were written by idempotent loaders:
- the RunLedger MANIFEST of graph run `run-34a0c968...`;
- 80 metric items and 640 ranking items for that graph run;
- the Hadoop, ER and Spark outputs listed above.

The name index and the vectors are empty for this run. **The Spark graph run ID is `run-34a0c96874df837ec5145717f230cd8a43c1eda806456f379adff65789a68fa2`.** Before it is used as deploy 2's `services_graph_run_id`, note that this graph run has a manifest and metrics but no name index and no embeddings. A pipeline rerun at a new P produces a new graph run ID, because run IDs derive from the code version.

Next steps:
1. The orchestrator routes the directory-marker contract mismatch to storage-engineer or infra-engineer (diagnosis point 3). The human decides the owner if it is ambiguous.
2. Optionally, a human with kms:Decrypt on key d1e38f78-5340-4ce6-8d89-8f409c292bf8 reads (read-only) `reports/pipeline-report.json` in the Hadoop run directory and confirms that `dblpRecordBoundary.escalation` is `none`, then records the Hadoop and ER counters (`reports/er-run-report.json` in the ER run directory).
3. After the fix: the owner's gates, then plan, approval and deploy if the image or infrastructure changed. Then commit this evidence, rebuild the jars at the new P, and write a new approval record with a new run ID.
