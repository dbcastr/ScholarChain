# Bounded pipeline run p14-sample-06: execution report

Owner: deploy-engineer. Result: **FAILED** (script exit 70).

**The Hadoop S3A classpath fix (plan d47ad1f4, repairs 22-24) works.** HadoopStage SUCCEEDED on YARN: `mapreduceFramework: yarn`, five MapReduce applications, all five sub-stages RAN, and the verification marker was published. This is the first cloud run in which a Hadoop stage completed.

The next stage, **EntityResolutionStage, failed 22 s after it started.** `ResolveCli` exited non-zero about 1 s after launch (inference below). The state machine terminated the cluster through its normal failure path, `TerminateAfterFailure`. No Spark, RecordRunManifest, MetricsLoad, NameIndexLoad, EmbedEnqueue, EmbedWork or NeptuneLoad state ran.

## Preflight (verified before execution)

| Item | Value |
|---|---|
| Working tree | clean (`git status --porcelain` empty) |
| HEAD | `a9d9e9c48ad8249bce53c85e7f0dc3c070d2d59f` = P plus only the approval record (the script's gate printed this) |
| Approved commit P (code version) | `6214a85bbb8446d3b31a7c40256e61e8ea58ded8` (committed 2026-11-18T00:27:12Z) |
| Deployed commit C (image tag) | `310bf6624737c42fc2a0fb201c38d8588ab91aee` (plan d47ad1f4, deployment 20261118T000226Z-310bf6624737). C..P has 10 paths, all under reports/ or docs/agent-runs/ |
| Approval record | `docs/agent-runs/phase-14/pipeline-approval-p14-sample-06.md`: run_id p14-sample-06, approved by the human architect, expires 2026-11-20T18:00:00Z, cost bound USD 10, neptune_load false |
| Outputs file | `reports/deployments/20261118T000226Z-310bf6624737/outputs.json`, sha256 `d12c86c35ae100a7d3cd9844a66a32c5740dc41a4f2871efd0503393044554e5` (equals the record) |
| Account / Region / environment | 577638354140 / us-east-1 / course. The record, the outputs and the caller agree. The read-only caller is `ScholarChain-READONLY` |
| Configuration | `infra/config/scholarchain-config-course.yaml` sha256 `afacc65229bf84ad0489d6f4eb78dc03bfb939400614956f75a12880a28f8cd0` = deployed |
| Pipeline task definitions | storage-loader:7, embed-enqueue:7, embed-work:7 (image C) |
| Job jars (built at P, Git-Dirty false) | hadoop `85e7b935d383f7fe5ba9a2eb8d44684ad3b68c7bca2a5f45bdcb0d17a1790f61`; entity-resolution `03508a0aeccfe8d84b037314bf7ff7406cfdadae35d33ccb02aad204967ac211`; spark-analytics `071d1801b555d1ae4e8026b3515b7710b825d12a6e3553a16b9dbd81ff553273` |
| Pre-run state (read-only) | No active EMR cluster. No execution named run-6214a85bbb84-p14-sample-06. Earlier executions are sample-02 to sample-05, all FAILED |

All script gates passed. The jars and SHA256SUMS were uploaded to `s3://scholarchain-course-artifacts-577638354140/releases/6214a85bbb8446d3b31a7c40256e61e8ea58ded8/`.

## Command

```text
scripts/run-bounded-pipeline.sh --env course --approval-record docs/agent-runs/phase-14/pipeline-approval-p14-sample-06.md --outputs-file reports/deployments/20261118T000226Z-310bf6624737/outputs.json
```

The command ran with no wrapper, the default `--max-wait-minutes` (660), `--attempt 1` and `--adjudicator none`. It ran as a background tool call so that it could outlive the tool timeout. Exit code **70**: `RESULT FAIL exit=70 execution run-6214a85bbb84-p14-sample-06 ended FAILED`. The full output is in `reports/deployments/pipeline-runs/20261118T005002Z-6214a85bbb84-p14-sample-06/script-output.log`.

## Execution

| Item | Value |
|---|---|
| Execution | `arn:aws:states:us-east-1:577638354140:execution:scholarchain-course-pipeline:run-6214a85bbb84-p14-sample-06` |
| Input | `{codeVersion: P, attempt: "1", adjudicator: "none", neptuneLoad: false}` |
| Start / end | ExecutionStarted 00:34:51.894Z; ExecutionFailed 00:49:43.596Z (`ScholarChain.PipelineFailed`: "An EMR stage failed; the cluster was terminated.") |
| Script | started 00:34:50Z (manifest `startedAt`); manifest recorded 00:50:06Z |
| Dataset snapshots (configuration) | dblp 2026-10-03, openalex 2026-10-14, orcid 2025-10-20, crossref 2026-10-21, opencitations 2026-09-08 |

Per-state timeline (vended log group `/aws/vendedlogs/states/scholarchain-course-pipeline`):

| State | Entered | Exited | Duration | Outcome |
|---|---|---|---|---|
| ValidateRunInput | 00:34:51.917 | 00:34:51.917 | 0 s | passed |
| CreateCluster (createCluster.sync) | 00:34:51.917 | 00:39:54.342 | 5 min 2.4 s | TaskSucceeded (cluster ready after 4 min 47 s) |
| HadoopStage (addStep.sync) | 00:39:54.342 | 00:46:44.382 | 6 min 50.0 s | **TaskSucceeded**: step `s-082303725LKTTUPT610J` COMPLETED |
| EntityResolutionStage (addStep.sync) | 00:46:44.382 | 00:47:45.881 | 61.5 s | TaskFailed `States.TaskFailed`: step `s-10034781HC4XC55UY2G2` FAILED, "Unknown Error." |
| TerminateAfterFailure (terminateCluster.sync) | 00:47:45.881 | 00:49:43.476 | 1 min 57.6 s | TaskSucceeded. TerminateJobFlows by `scholarchain-course-pipeline-states` at 00:47:46Z (CloudTrail) |
| PipelineFailed (Fail) | 00:49:43.476 | | | ExecutionFailed |
| SparkStage, TerminateCluster, RecordRunManifest, MetricsLoad, NameIndexLoad, EmbedEnqueue, EmbedWork, NeptuneLoad | not entered | | | |

### Hadoop stage (SUCCEEDED)

The script embedded the stage record (`s3://scholarchain-course-reports-577638354140/reports/pipeline/run-6214a85bbb84-p14-sample-06/hadoop.json`) in the run manifest:

| Field | Value |
|---|---|
| status | SUCCEEDED (pipeline-stage-record-v2) |
| runId | `run-da3e89fa99f90e83d1793205256eb57ebd7dc031c943c3bcbe8b1a6150bf43c2` |
| runDirectory | `s3://scholarchain-course-curated-577638354140/curated/hadoop/run=run-da3e89fa99f90e83d1793205256eb57ebd7dc031c943c3bcbe8b1a6150bf43c2/snapshot=crossref-2026-10-21_dblp-2026-10-03_openalex-2026-10-14_opencitations-2026-09-08_orcid-2025-10-20` |
| startedAt / endedAt | 00:39:56Z / 00:46:05Z (6 min 9 s) |
| mapreduceFramework | **yarn** |
| yarnApplicationIds | application_1794962334013_0001 (normalize), _0002 (identifiers), _0003 (blocking), _0004 (candidates), _0005 (teams). Every sub-stage outcome is RAN, verified by this execution |
| YARN verification marker | `s3://scholarchain-course-reports-577638354140/reports/pipeline/hadoop-runs/run-da3e89fa99f90e83d1793205256eb57ebd7dc031c943c3bcbe8b1a6150bf43c2.json` (1379 B, 00:46:06Z) |

Sub-stage timing, from the `_SUCCESS` object times. The run directory's `run-manifest.json` was written at 00:40:42Z, so the wrapper preflight and the driver start took about 46 s.

| Sub-stage | `_SUCCESS` at | Approx. duration |
|---|---|---|
| normalize | 00:42:13 | 1 min 31 s |
| identifiers | 00:43:21 | 68 s |
| blocking | 00:44:15 | 54 s |
| candidates | 00:44:58 | 43 s |
| teams | 00:45:55 | 57 s |
| reports and export manifest | 00:46:00 | 5 s |

Output: 73 objects, 710,381 bytes. Size per dataset directory, from a read-only ListObjectsV2:

- normalize/: works 103,780 B; citations 119,257 B; mentions 64,711 B; rejects 13,101 B; topics 16,401 B; venues 6,889 B; institutions 5,907 B; profiles 1,294 B.
- identifiers/: groups 37,041 B.
- blocking/: drafts 122,706 B.
- candidates/: match-candidates 106,251 B.
- teams/: pairs 60,257 B; authorships 26,760 B; teams 12,377 B.

**Counters were not read.** They are in `reports/pipeline-report.json` and `reports/{normalize,identifiers,blocking,candidates,teams}-counters.json` under the run directory, plus `graph-export-manifest.json`. The objects are SSE-KMS and the read-only principal has no kms:Decrypt. The record does not embed counters. The dblp OVERSIZE escalation field (`dblpRecordBoundary.escalation` in `pipeline-report.json`) is therefore UNVERIFIED for this run, and a human must read it before the Hadoop output is accepted.

### Entity-resolution stage (FAILED)

| Field | Value |
|---|---|
| Stage record | `s3://scholarchain-course-reports-577638354140/reports/pipeline/run-6214a85bbb84-p14-sample-06/entity-resolution.json` (384 B) |
| status | FAILED; runId and runDirectory empty. **No `failure` reason code**: by design only the Hadoop record carries one (wrapper header lines 136-137) |
| startedAt / endedAt | 00:46:45Z / 00:47:07Z (22 s) |
| EMR step | `entity-resolution` `s-10034781HC4XC55UY2G2`, ran 00:46:45.020Z to 00:47:09.160Z, FAILED, FailureDetails "Unknown Error." |
| Step logs (SSE-KMS, not readable by the read-only principal) | `s3://scholarchain-course-logs-577638354140/logs/emr/j-0671282178RN1V9FG1DX/steps/s-10034781HC4XC55UY2G2/` holds **stderr.gz (516 B)**, stdout.gz (461 B), controller.gz (1333 B), syslog.gz (140 B) |
| Output | nothing under `curated/entity-resolution/` (ListObjectsV2 is empty) |

No entity-resolution or Spark run ID exists, so **`services_graph_run_id` for the next deploy is still unavailable**. There is no RunLedger MANIFEST, and no MetricsLoad, NameIndexLoad or embedding result. The vector count is 0, because no embedding state ran. No ECS pipeline task started: ListTasks on `scholarchain-course-cluster` returns no running or stopped task. Neptune was not touched (neptuneLoad false).

## EMR cluster

| Item | Value |
|---|---|
| Cluster | `j-0671282178RN1V9FG1DX` (`scholarchain-course-pipeline-run-6214a85bbb84-p14-sample-06`), emr-spark-8.1.0, Spark 4.1.1, us-east-1c |
| Created / ready / ended | 00:34:52.205Z / 00:39:39.384Z / 00:49:00.820Z (lifetime 14 min 9 s) |
| Final state | TERMINATED, `USER_REQUEST`. The "user" was the state machine's `TerminateAfterFailure` state (TerminateJobFlows by the `scholarchain-course-pipeline-states` role, CloudTrail 00:47:46Z). Nobody terminated it manually |
| Steps | `hadoop-normalize` `s-082303725LKTTUPT610J` COMPLETED (00:39:55.210 to 00:46:07.434); `entity-resolution` `s-10034781HC4XC55UY2G2` FAILED |
| Hadoop step logs | `s3://scholarchain-course-logs-577638354140/logs/emr/j-0671282178RN1V9FG1DX/steps/s-082303725LKTTUPT610J/` (controller, stderr 313 B, stdout 1446 B, syslog) |
| Log objects for the cluster | 383 |
| NormalizedInstanceHours | 16 (2 x m5.xlarge) |
| Active clusters after the run | none |

## Diagnosis (read-only)

1. **Verified: repairs 22-24 fixed sample-05's failure.** The S3A classpath preflight passed, the Hadoop driver ran, and five MapReduce jobs ran on YARN and wrote S3A output with `_SUCCESS` markers. The stage published its verification marker and a SUCCEEDED record.
2. **Failing stage: EntityResolutionStage. Inferred failure point: `ResolveCli` (`infra/emr/steps/scholarchain-stage.sh` lines 925-929).** The reasoning:
   - Only two paths in the wrapper write a FAILED entity-resolution record with no `failure` field. One is `s3_classpath_fail` (line 595), which runs before any S3 read. The other is the `ResolveCli` failure branch (line 928).
   - The copy-to-local failure (line 923) and the publish failures (lines 932-938) call `die` without writing a record. The record exists (the instance role called GenerateDataKey for the reports bucket at 00:47:08Z).
   - CloudTrail shows the instance role `scholarchain-course-emr-ec2` (i-005d925956b01867b) making six kms:Decrypt calls for the curated bucket between 00:47:03 and 00:47:07Z. That is the `hadoop fs -copyToLocal` of the Hadoop export, which runs after the classpath resolution. It also made no GenerateDataKey for the curated bucket, so nothing was published.
   - So the classpath step passed, the copy ran, and the `java -cp entity-resolution.jar scholarchain.er.pipeline.ResolveCli ...` pipeline returned non-zero. The step wrapper runs with `set -euo pipefail`.
3. **Timing (inference; S3 Bucket Keys may cache data keys, so Decrypt calls do not map one-to-one to object reads).** The last curated Decrypt and the record's `endedAt` are both at 00:47:07Z. `ResolveCli` therefore failed within about 1 s of starting. That points to an early `Left` (exit 2, `entity-resolution: <message>` on stderr) or an early exception. Candidates are argument parsing, `ConfigLoader.load` or `EntityResolutionConfig.from`, `MatchPolicy.fromConfig`, `ExportReader.read`, `RunManifest.create`, or the manifest encoding. A failure during resolution itself is unlikely. UNVERIFIED.
4. **Ruled out (read-only):**
   - A missing input dataset. The export holds match-candidates, mentions, works, profiles and citations, and the manifest paths are relative (`PipelineDriver.scala` line 668).
   - A class-file version problem. The ER classes are major version 61 (Java 17), the same JVM ran the Hadoop job, and the jar is an assembly with 5160 entries including the Scala, upickle and ujson classes.
   - IAM. CloudTrail from 00:34:40 to 00:50:10Z (785 events) holds **no AccessDenied or other error for any pipeline, EMR, Step Functions or ECS principal**. The only errors came from the human's root console session (free-tier, Security Hub and object-lock lookups) and EMR's routine `testInstance` DescribeInstances probe.
5. **First cloud execution of this path.** This is the first run in which `ResolveCli` has run from the assembled jar on EMR against cloud-produced Hadoop output. Earlier cloud runs never reached the stage, and local mode runs ER through sbt against the committed local raw zone.
6. **Decisive evidence needed:** `stderr.gz` (516 B) at the step log path above. It holds the wrapper's `ERROR [scholarchain-stage] entity-resolution stage failed` and the `ResolveCli` message or stack trace. `stdout.gz` holds the wrapper's step lines.
7. **Likely owner:** entity-resolution-engineer (`modules/entity-resolution`, `ResolveCli`, `ExportReader`) if stderr shows an `entity-resolution: ...` validation message or an exception in module code. domain-engineer if the error comes from `core` (`ConfigLoader`, `RunManifest`, `CoreJson`). infra-engineer if it comes from the wrapper's arguments, `$CONFIG` or `$LIB`, or the EMR environment. A human with kms:Decrypt on key d1e38f78-5340-4ce6-8d89-8f409c292bf8 must read the stderr first to route this definitively.
8. **Observability gap (for infra-engineer, optional):** the entity-resolution and Spark FAILED records carry no reason code and no stderr excerpt. With them, a read-only operator could route the failure without decrypting logs.

## Health and alarms

- The CloudWatch alarm `scholarchain-course-pipeline-failed` is in ALARM since 00:50:10Z. This is expected for a failed execution.
- Every other `scholarchain-course-*` alarm is OK: the DynamoDB read and write throttles, embedding-dlq-not-empty, query-job-backlog-age and query-job-dlq-not-empty.
- The deployed services were not touched (services toggle off; pipeline task definitions :7 unchanged).

## Per-stage durations

| Stage | Duration |
|---|---|
| Script gates and jar upload | about 2 s (start to ExecutionStarted) |
| CreateCluster | 5 min 2.4 s (cluster ready after 4 min 47 s) |
| HadoopStage | 6 min 50.0 s state time; step 6 min 12.2 s; record 6 min 9 s |
| EntityResolutionStage | 61.5 s state time; step 24.1 s; record 22 s |
| TerminateAfterFailure | 1 min 57.6 s (cluster TERMINATED at 00:49:00.8Z) |
| Total script wall time | about 15 min 16 s (00:34:50 to 00:50:06) |

## Cost estimate (UNVERIFIED list prices)

Two m5.xlarge instances for about 14.2 min. At about USD 0.192/h for EC2 plus about USD 0.048/h for EMR, per instance, that is about USD 0.11. EBS, Step Functions transitions, S3, KMS and CloudWatch requests bring it to about **USD 0.15**. The standing NAT gateway is not included. This is well under the USD 10 bound.

## Evidence

- Run manifest: `reports/deployments/pipeline-runs/20261118T005002Z-6214a85bbb84-p14-sample-06/run-manifest.json` (sha256 `93caf44df184c93e6a7e5880ac6f31b3375f62a6493c480c58a2f1adf38fdbbe`, bounded-pipeline-run-v5, status FAILED)
- Script output: `reports/deployments/pipeline-runs/20261118T005002Z-6214a85bbb84-p14-sample-06/script-output.log` (sha256 `b4c71659830c0e4811b2655c042b5546f1686ba9c9f13e846dd8cca2655af536`)
- Archive: `reports/deployments/p14-sample-06-pipeline/evidence/` (archive.json sha256 `73933e16d827c0caabae2eb399069398a90775e1f22ad89021f292ff932f5da1`, SHA256SUMS; `sha256sum -c` OK)
- This report: `reports/deployments/p14-sample-06-pipeline/pipeline-run-report.md`

## Rollback and follow-up

There was nothing to roll back. The run changed no deployed service, and the state machine terminated the cluster through its own failure path. Run ID p14-sample-06 is consumed, and no further execution was started.

The Hadoop output `run-da3e89fa...` is complete and stays in the curated bucket. The Hadoop run ID derives from the code version, configuration, snapshots and attempt. A rerun at a new P therefore produces a new Hadoop run ID and does not collide with it. A rerun at the same P would need a new `--attempt`.

Next steps:
1. A human with kms:Decrypt on the data key reads (read-only) `s3://scholarchain-course-logs-577638354140/logs/emr/j-0671282178RN1V9FG1DX/steps/s-10034781HC4XC55UY2G2/stderr.gz`, and if needed `stdout.gz` in the same prefix.
2. The same human reads `reports/pipeline-report.json` in the Hadoop run directory and confirms that `dblpRecordBoundary.escalation` is `none`, then records the Hadoop counters.
3. The orchestrator routes the fix to entity-resolution-engineer, domain-engineer or infra-engineer, based on the stderr.
4. After any fix: the owner's gates, then plan, approval and deploy if infrastructure changed. Then commit the evidence, rebuild the jars at the new P, and write a new approval record with a new run ID.
