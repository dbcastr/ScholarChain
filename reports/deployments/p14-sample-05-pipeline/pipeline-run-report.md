# Bounded pipeline run p14-sample-05: execution report

Owner: deploy-engineer. Result: **FAILED** (script exit 70). **The EMR security-group egress fix (plan 6baae8a8) works:** CreateCluster succeeded and the cluster reached WAITING in 5 min 18 s. The first pipeline stage, HadoopStage, then failed. `PipelineDriver` exited non-zero about 3 s after it started, before it submitted any YARN application (stage record `failure: driver-failed`, `mapreduceFramework: unverified`). The state machine terminated the cluster through its normal failure path, `TerminateAfterFailure`. No later stage ran.

## Preflight (verified before execution)

| Item | Value |
|---|---|
| Working tree | clean (`git status --porcelain` empty) |
| HEAD | `c05e7a77b17afeab24f286668df5463ea896db8c` = P plus only the approval record (script gate printed this) |
| Approved commit P (code version) | `656bdb4b929b99d2a72d11a709596f5e09fe0b37` (committed 2026-11-17T19:29:31Z) |
| Deployed commit C (image tag) | `85bddb7e3cc72e63674b7737e4db209d5f143db0` (plan `6baae8a8eeaa60f216cdac798c8d6264bb1d706db21ca69d9316039d6e6691e5`, deployment 20261117T191921Z-85bddb7e3cc7). C..P has 10 paths, all under reports/ or docs/agent-runs/ |
| Approval record | `docs/agent-runs/phase-14/pipeline-approval-p14-sample-05.md`: run_id p14-sample-05, approved by the human architect, expires 2026-11-20T12:00:00Z (64.5 h after commit R at 19:33:10Z), cost bound USD 10, neptune_load false |
| Outputs file | `reports/deployments/20261117T191921Z-85bddb7e3cc7/outputs.json`, sha256 `85d7ed20298aa370d283feafdef53354203f97c32d48a0c7605dd82da35c19e6` (matches the record) |
| Account / Region / environment | 577638354140 / us-east-1 / course (record, outputs and caller agree; the read-only caller is `ScholarChain-READONLY` in 577638354140) |
| Configuration | `infra/config/scholarchain-config-course.yaml` sha256 `afacc65229bf84ad0489d6f4eb78dc03bfb939400614956f75a12880a28f8cd0` = deployed (`config/course/afacc652.../scholarchain-config.yaml`) |
| Pipeline task definitions | storage-loader:6, embed-enqueue:6, embed-work:6 (image C) |
| Job jars (built at P, Git-Dirty false) | hadoop `23f73cbb505347dfae40469980f30913c760ccfed2b1e0f912cd18e3a2230359`; entity-resolution `ba82b28959f32dd26412b9c1bd2ec60efecbb7ea7da7b45467a1f3b7f56a57c3`; spark-analytics `faf58d4eb03c7e2f33c40b9a1b07e9364c0e22576ff99cb0079333a245ee225b` |
| Pre-run state (read-only) | No active EMR cluster. Primary sg-0bc31bc2d137b5071 and core sg-0ee23ce54efb84425 each have egress: tcp all to pl-63a5400a, all to primary+core, tcp 443 to 0.0.0.0/0, sg-01057d51f967c6e5a and sg-0e41b67e4c41fda57. The service-access group sg-0e41b67e4c41fda57 has no egress (ingress tcp 443 from 10.40.0.0/16). VPC endpoints: S3 and DynamoDB gateways and vpce-040b14bba21f3edb2 (emr-service-cell01) |

All script gates passed. The jars and SHA256SUMS were uploaded to `s3://scholarchain-course-artifacts-577638354140/releases/656bdb4b929b99d2a72d11a709596f5e09fe0b37/`.

## Command

```text
scripts/run-bounded-pipeline.sh --env course --approval-record docs/agent-runs/phase-14/pipeline-approval-p14-sample-05.md --outputs-file reports/deployments/20261117T191921Z-85bddb7e3cc7/outputs.json
```

The command ran with no wrapper and the default `--max-wait-minutes` (660). Exit code **70**: `RESULT FAIL exit=70 execution run-656bdb4b929b-p14-sample-05 ended FAILED; see the execution history and the EMR step logs in the logs bucket`. The full output is in `reports/deployments/pipeline-runs/20261117T194710Z-656bdb4b929b-p14-sample-05/script-output.log`.

## Execution

| Item | Value |
|---|---|
| Execution | `arn:aws:states:us-east-1:577638354140:execution:scholarchain-course-pipeline:run-656bdb4b929b-p14-sample-05` |
| Input | `{codeVersion: P, attempt: "1", adjudicator: "none", neptuneLoad: false}` |
| Start | 2026-11-17T19:37:45.144Z (script start 19:37:43Z; manifest recorded 19:47:14Z) |
| Status | FAILED. The stop time was not read: DescribeExecution needs kms:Decrypt, which the read-only principal lacks. It lies between the cluster's end at 19:46:10Z and the script's FAILED poll before 19:47:14Z |
| Dataset snapshots (configuration) | dblp 2026-10-03, openalex 2026-10-14, orcid 2025-10-20 (not ingested), crossref 2026-10-21, opencitations 2026-09-08 |

Per-state timeline (vended log group `/aws/vendedlogs/states/scholarchain-course-pipeline`):

| State | Entered | Exited | Duration | Outcome |
|---|---|---|---|---|
| ValidateRunInput | 19:37:45.166 | 19:37:45.166 | 0 s | passed |
| CreateCluster (createCluster.sync) | 19:37:45.166 | 19:43:48.670 | 6 min 3.5 s | **TaskSucceeded** |
| HadoopStage (addStep.sync) | 19:43:48.670 | 19:44:55.144 | 66.5 s | TaskFailed `States.TaskFailed`: step `s-0012311EHWWP6CHIFDB` FAILED |
| TerminateAfterFailure (terminateCluster) | 19:44:55.144 | (not read) | | TerminateJobFlows by `scholarchain-course-pipeline-states` at 19:44:55Z (CloudTrail); the cluster reached TERMINATED at 19:46:10Z |
| EntityResolutionStage, SparkStage, TerminateCluster, RecordRunManifest, MetricsLoad, NameIndexLoad, EmbedEnqueue, EmbedWork, NeptuneLoad | not entered | | | |

### Stage results

The Hadoop stage record (`s3://scholarchain-course-reports-577638354140/reports/pipeline/run-656bdb4b929b-p14-sample-05/hadoop.json`, embedded by the script in the run manifest):

| Field | Value |
|---|---|
| schemaVersion | pipeline-stage-record-v2 |
| status | FAILED |
| failure | `driver-failed`: `PipelineDriver` exited non-zero (`infra/emr/steps/scholarchain-stage.sh` line 354) |
| startedAt / endedAt | 19:43:50Z / 19:43:53Z (3 s) |
| runId / runDirectory | empty. The wrapper's failure path runs before it parses `runId=`, so it is not known whether the driver printed one |
| mapreduceFramework | **unverified**. No YARN verification marker: `reports/pipeline/hadoop-runs/` holds no object |
| yarnApplicationIds | [] |
| counters | none (no job ran, no pipeline-report.json was read) |

Before the driver started, the wrapper got past its python3 check and its read-only `yarn application -list`. Each of those would have failed with exit 3 and a different reason code. So YARN was reachable on the primary node.

**No Spark graph run ID exists, so `services_graph_run_id` for the next deploy is still unavailable.** There is no entity-resolution or Spark record, no RunLedger MANIFEST, and no MetricsLoad, NameIndexLoad, EmbedEnqueue or EmbedWork result. No vectors were written and no ECS pipeline task started, because those states were not entered. Neptune was not touched (neptuneLoad false).

## EMR cluster

| Item | Value |
|---|---|
| Cluster | `j-07194472L2U9ITNWXK21` (`scholarchain-course-pipeline-run-656bdb4b929b-p14-sample-05`), emr-spark-8.1.0 |
| Created / ready / ended | 19:37:45.476Z / 19:43:03.624Z / 19:46:10.297Z (lifetime 8 min 25 s) |
| Final state | TERMINATED, `USER_REQUEST` "Terminated by user request". The user was the state machine's `TerminateAfterFailure` state (`TerminateJobFlows` by the `scholarchain-course-pipeline-states` role, CloudTrail 19:44:55Z). Nobody terminated it manually |
| Steps | `hadoop-normalize` `s-0012311EHWWP6CHIFDB`: FAILED, created 19:43:48.949Z, ran 19:43:49.366Z to 19:43:55.748Z, FailureDetails "Unknown Error.", log `s3://scholarchain-course-logs-577638354140/logs/emr/j-07194472L2U9ITNWXK21/steps/s-0012311EHWWP6CHIFDB/` |
| Step log objects | controller.gz (1316 B), stderr.gz (859 B), stdout.gz (197 B), syslog.gz (219 B). Not read: they are SSE-KMS, and the read-only principal is denied kms:Decrypt on key d1e38f78-5340-4ce6-8d89-8f409c292bf8 (observed; consistent with the read-only boundary). The logs bucket holds 84 objects for the cluster in all, so node logs were delivered: **egress works** |
| NormalizedInstanceHours | 16 (2 x m5.xlarge, EMR's rounded-up reporting unit) |
| Active clusters after the run | none (the cluster is TERMINATED) |
| EMR endpoint | the existing `vpce-040b14bba21f3edb2` was reused; the VPC still has exactly 3 endpoints |

## Diagnosis (read-only)

1. **Verified: the plan 6baae8a8 egress fix resolved sample-04's failure.** CreateCluster succeeded, the cluster bootstrapped and accepted a step, and logs were pushed to S3. No VALIDATION_ERROR.
2. **Failing stage: HadoopStage, `PipelineDriver` exits non-zero within 3 s, before any YARN submission.** The decisive evidence is the step stderr (859 B gzipped), which the read-only principal cannot decrypt.
3. Indirect evidence (CloudTrail, 19:43-19:45Z, read-only):
   - There is no AccessDenied for any pipeline or EMR principal. The only denials are the read-only inspection user's kms:Decrypt attempts (DescribeExecution and GetObject).
   - In the driver's window (19:43:50-19:43:53Z) the EMR instance role `scholarchain-course-emr-ec2` made **no KMS call**. Its first is GenerateDataKey for the reports bucket at 19:43:54Z (the stage record write). Then come log pushes to the logs bucket at 19:44:36 and 19:44:43. A driver that read the SSE-KMS configuration or raw objects from S3 would normally show a kms:Decrypt, unless an S3 Bucket Key data key was cached from the bootstrap (UNVERIFIED). This suggests, without proving, that the driver failed before its first S3 read: in JVM or classpath start-up, argument parsing, or configuration resolution.
4. **Likely cause (UNVERIFIED hypothesis): the Spark-only release emr-spark-8.1.0.** It was adopted after sample-02, because that release offers no `Hadoop` application. It may not ship the MapReduce client libraries (`hadoop-mapreduce-client-*`) or a full `hadoop` launcher classpath for `HADOOP_CLASSPATH=$LIB/hadoop.jar hadoop scholarchain.hadoop.pipeline.PipelineDriver`. The job jar targets Hadoop 3.4.2, with Hadoop dependencies `Provided`. Sample-02's report already marked "the Spark-only release still runs MapReduce through YARN for a command-runner/hadoop step" as UNVERIFIED. This run is the first time that path executed. Other candidates the stderr would distinguish: a configuration resolution error in `PipelineDriver` (an unresolved placeholder in the EMR environment), or a jar or `$CONFIG` path problem on the primary node from the bootstrap action.
5. **Likely owner:** infra-engineer for the EMR release, applications, bootstrap and step wrapper (`infra/terraform/workflow.tf`, `infra/emr/**`). The owner is hadoop-engineer if the stderr shows a `PipelineDriver` argument or configuration error inside `modules/hadoop`. Someone holding a principal with kms:Decrypt on the data key must read `stderr.gz` and `controller.gz` first to route this definitively.

## Health and alarms

- CloudWatch alarm `scholarchain-course-pipeline-failed` fired. SNS published with KMS at 19:47:10Z (CloudTrail). This is expected for a failed execution.
- The deployed services were not touched by this run (services toggle off; pipeline task definitions :6 unchanged).

## Per-stage durations

| Stage | Duration |
|---|---|
| Script gates and jar upload | about 2 s (19:37:43 to 19:37:45) |
| CreateCluster | 6 min 3.5 s (cluster ready after 5 min 18 s) |
| HadoopStage | 66.5 s state time; step 6.4 s; driver 3 s |
| TerminateAfterFailure to TERMINATED | 75 s (19:44:55 to 19:46:10) |
| Total script wall time | about 9 min 31 s (19:37:43 to 19:47:14) |

## Cost estimate (UNVERIFIED list prices)

Two m5.xlarge instances for about 8.4 min (EC2 about USD 0.192/h plus EMR about USD 0.048/h each) come to about USD 0.07. Adding EBS, Step Functions transitions, S3, KMS and CloudWatch requests gives about **USD 0.1**. The standing NAT gateway is not included. This is well under the USD 10 bound.

## Evidence

- Run manifest: `reports/deployments/pipeline-runs/20261117T194710Z-656bdb4b929b-p14-sample-05/run-manifest.json` (sha256 `38812e6b804f62ccc5b005625c3a8604642bf543a87db989af46a609285f521e`, bounded-pipeline-run-v5, status FAILED)
- Script output: `reports/deployments/pipeline-runs/20261117T194710Z-656bdb4b929b-p14-sample-05/script-output.log` (sha256 `edf78a3b93790356ac5e985f10c14f65f7f86a49b3e414089e44f3c56d70658a`)
- Archive: `reports/deployments/p14-sample-05-pipeline/evidence/` (archive.json sha256 `bd3263da5988807d8132975ffe5cbab54011170300fd9060a523eec6d5612adc`, SHA256SUMS; `sha256sum -c` OK)
- This report: `reports/deployments/p14-sample-05-pipeline/pipeline-run-report.md`

## Rollback and follow-up

There was nothing to roll back. The run changes no deployed service, and the state machine terminated the cluster through its own failure path. Run ID p14-sample-05 is consumed, and no further execution was started. The Hadoop run ID derives from code version, configuration, snapshots and attempt. The driver failed before any sub-stage wrote output (no YARN application, no KMS write by the instance role before the record), so a leftover sub-stage directory is unlikely, but this is UNVERIFIED. The wrapper's retry hint recommends a new `--attempt` for any rerun at the same P.

Next steps:
1. A human with kms:Decrypt on the data key reads the four step logs above (read-only), above all `stderr.gz`.
2. The orchestrator routes the fix to infra-engineer (EMR release/applications/bootstrap) or hadoop-engineer (driver), based on the stderr.
3. After any fix: plan, human approval, deploy, committed evidence, then a new approval record and run ID.
