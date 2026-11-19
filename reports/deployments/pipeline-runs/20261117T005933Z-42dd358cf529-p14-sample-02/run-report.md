# Bounded pipeline run p14-sample-02: FAILED at CreateCluster (EMR release has no Hadoop application)

Owner: deploy-engineer. Kind: failure report. The script wrote `run-manifest.json` in this
directory (status FAILED, no stage records), so run_id p14-sample-02 is now used.

## Command (exactly as approved)

```
scripts/run-bounded-pipeline.sh --env course --approval-record docs/agent-runs/phase-14/pipeline-approval-p14-sample-02.md --outputs-file reports/deployments/20261117T004237Z-1f535c00de43/outputs.json
```

- Exit code: **70** (run failed). No wrapper; the script used its default 660-minute wait.
- Script output: `script-output.log` (sha256 `349dbd1f721389ec96a088653d0f7d8bf60108c1c176b5bf93a535d266796394`).
- Run manifest: `run-manifest.json` (bounded-pipeline-run-v5, sha256 `824550bc8f91340414cd0c4ed99d887850ee413dcbdb88afd98bddf4d7de5777`).
- Timeline (UTC, from CloudTrail and the manifest): gates from about 00:58:40, run_id/no-execution
  gate DescribeExecution 00:58:45 (ExecutionDoesNotExist), jar uploads 00:58:49 to 00:58:57,
  StartExecution 00:59:02, execution 00:59:02.220 to 00:59:02.811 (**0.59 s**), first poll
  00:59:33 (FAILED), manifest recorded 00:59:38. Total script time about 1 minute.

## Preflight (verified before execution)

| Item | Value |
|---|---|
| HEAD | `02915409590c67dcdc1b38df85f99232e1f79c01` = P plus only the approval record |
| Approved commit P | `42dd358cf52933b44198ee5eb916a632e2c1bb68` |
| Deployed commit C (image_tag) | `1f535c00de43461b521edcb82ca83f0c6ce787f2`. C..P: 10 paths, all under reports/ or docs/agent-runs/ |
| Working tree | clean (`git status --porcelain` empty) |
| Approval record | `docs/agent-runs/phase-14/pipeline-approval-p14-sample-02.md`: run_id p14-sample-02, expires 2026-11-19T12:00:00Z, cost bound USD 10, neptune_load false, approved_by Daniel |
| Outputs file sha256 | `0360a26b5a9a5cbd2bea55f58db87871ee6ae1f52b4032393f7f327fadfec94d` (matches the record) |
| Configuration | `infra/config/scholarchain-config-course.yaml` sha256 `afacc65229bf84ad0489d6f4eb78dc03bfb939400614956f75a12880a28f8cd0` = deployed key `config/course/afacc652.../scholarchain-config.yaml` |
| Account / Region / env | 577638354140 / us-east-1 / course (credentials, record and outputs agree) |
| Dataset snapshots (hadoop.snapshots) | dblp 2026-10-03, openalex 2026-10-14, orcid 2025-10-20 (configured, not ingested), crossref 2026-10-21, opencitations 2026-09-08 |
| Pipeline task definitions | storage-loader:3, embed-enqueue:3, embed-work:3 (image C) |

Every script gate passed: tree, record binding, outputs binding, unused run_id, configuration,
C..P diff, egress, Neptune opt-in (false), account, no existing execution, jar provenance.

## What happened

1. Jar provenance passed (all built at P, Git-Dirty false). They were uploaded to
   `s3://scholarchain-course-artifacts-577638354140/releases/42dd358cf52933b44198ee5eb916a632e2c1bb68/`
   with SHA256SUMS, under SSE-KMS:
   - hadoop.jar `ca6c0816b29e2cdeb19cf761d384d0dbf7cde92f660c334498dbe6f5a75be6f2` (11,851,247 B)
   - entity-resolution.jar `4d673a3898bb2881d448e778e523a4b9a0d1957797ec0bb11ea3e02f36a38410` (11,729,364 B)
   - spark-analytics.jar `5d2e6ba8075af23cc8303a1d28a419b7fa87ef92c7dd08f2de4934722739dd92` (3,591,372 B)
2. **StartExecution succeeded.** Execution
   `arn:aws:states:us-east-1:577638354140:execution:scholarchain-course-pipeline:run-42dd358cf529-p14-sample-02`.
   The plan 4993d714 KMS fix works for StartExecution.
3. ValidateRunInput passed: input `{codeVersion: P, attempt: "1", adjudicator: none, neptuneLoad: false}`.
   The vended log event id 6 is `TaskStarted` on `elasticmapreduce:createCluster.sync`.
4. **CreateCluster failed.** CloudTrail `RunJobFlow` at 00:59:02Z by
   `assumed-role/scholarchain-course-pipeline-states` returned:

```
errorCode: ValidationException
errorMessage: Specified application: Hadoop is invalid.
releaseLabel: emr-spark-8.1.0
applications: [{name: Hadoop}, {name: Spark}]
```

   CreateCluster's Catch routes to PipelineFailed. No cluster was created, so there was nothing
   to terminate. HadoopStage and every later state did not run.

## Read-only post-failure inspection (aws-mcp, ScholarChain-READONLY)

- `DescribeExecution` and `GetExecutionHistory`: refused with KmsAccessDeniedException
  (kms:Decrypt on the data key). The read-only principal cannot read the encrypted history.
- `ListExecutions`: one execution, `run-42dd358cf529-p14-sample-02`, FAILED,
  start 00:59:02.220Z, stop 00:59:02.811Z.
- `ListClusters` created after 00:30Z: **0**. Active clusters (STARTING to TERMINATING): **0**.
- Stage records `s3://scholarchain-course-reports-577638354140/reports/pipeline/run-42dd358cf529-p14-sample-02/`: empty.
- `DescribeReleaseLabel emr-spark-8.1.0` (us-east-1): applications are AmazonCloudWatchAgent
  1.300034.0, JupyterEnterpriseGateway 2.6.0, Livy 0.9.0 and Spark 4.1.1. **There is no Hadoop
  application.** `ListReleaseLabels` (first page) lists emr-7.14.0 down to emr-6.11.1. It does
  not list emr-spark-8.1.0, which `DescribeReleaseLabel` accepts.
- `/aws/vendedlogs/states/scholarchain-course-pipeline`: **1 event** for this execution (one
  stream, `states/scholarchain-course-pipeline/2026-11-17-00/00000000`): `TaskStarted` id 6,
  previous id 5, at 1794877142546 ms (00:59:02.546Z). Events 1 to 5 and the TaskFailed and
  ExecutionFailed events were not delivered.
- CloudTrail KMS calls by the pipeline-states role (00:59:02 to 00:59:03Z):
  - `kms:Decrypt` with encryption context `aws:states:stateMachineArn = ...:stateMachine:scholarchain-course-pipeline`:
    all succeeded (6 sessions).
  - `kms:GenerateDataKey` with that context: 1 succeeded (session OexoHv...).
  - `kms:GenerateDataKey`: **9 AccessDenied** ("no identity-based policy allows"), sourceIP and
    userAgent `states.amazonaws.com`. CloudTrail records no requestParameters for the denied
    calls, so their encryption context is not visible.
- CloudWatch alarm `scholarchain-course-pipeline-failed`: ALARM since 01:00:10Z. The
  `scholarchain-course-pipeline-failed` EventBridge rule and the alarm both published to the SNS topic
  `scholarchain-course-alerts`.

## Diagnosis and owners

1. **Root cause (verified): EMR release and applications mismatch.** Owner: **infra-engineer**.
   - `var.emr_release_label` defaults to `emr-spark-8.1.0` (`infra/terraform/variables.tf:590-593`).
   - The state machine requests `Applications = [{Name = "Hadoop"}, {Name = "Spark"}]`
     (`infra/terraform/workflow.tf:492-493`).
   - The optional standing cluster has the same pair (`infra/terraform/emr.tf:110-111`, gated by
     `enable_emr`).
   - The application-specific release emr-spark-8.1.0 offers no Hadoop application, so
     RunJobFlow refuses it. This is a design decision, not a one-line fix. HadoopStage runs a
     MapReduce job (an architecture invariant), and the job jars target Hadoop 3.4.2 and Spark
     4.1.1 on Scala 2.13 (`project/Versions.scala`, build-engineer and dependency-updater).
     Options to weigh include:
     - dropping `Hadoop` from Applications, if the Spark-only release still runs MapReduce
       through YARN for a `command-runner`/`hadoop jar` step (UNVERIFIED);
     - moving to a standard emr-7.x release, whose Spark build and Scala version may not match
       the 2.13 jar (UNVERIFIED).
   - The choice probably needs the human architect and may route a version change to
     build-engineer. A new plan, code review and an approved deploy are needed before the
     next run.
2. **Secondary (observed; cause UNVERIFIED): 9 denied `kms:GenerateDataKey` calls by the
   pipeline-states role.** Only 1 of the execution's history events reached the vended log group.
   One possible cause: Step Functions log delivery for an encrypted state machine with
   `include_execution_data = true` requests a data key under an encryption context other than
   `aws:states:stateMachineArn`. If so, the `StateMachineEncryption` StringEquals condition
   (`infra/terraform/iam.tf:997-1006`) refuses it, and so does the `LogDelivery` statement
   (`iam.tf:965` onward), which grants no KMS. This did not stop the execution, which reached
   CreateCluster. But it leaves the pipeline's audit log incomplete, and the read-only principal
   cannot read the execution history either. Owner: **infra-engineer** (an IAM change, so a
   security change: code-reviewer and human approval). The same pattern probably applies to
   `service_rollback_states` (`iam.tf:1319-1328`; UNVERIFIED, not exercised).

No application module failed: no Hadoop, entity-resolution, Spark, storage or RAG code ran.

## Not produced (no EMR cluster was created)

- Per-stage durations after CreateCluster.
- Spark graph run ID and run directory. **services_graph_run_id for deploy 2 is still
  unavailable.**
- RunLedger MANIFEST outcome (RecordRunManifest did not run).
- Counters and record counts.
- Embedding counts (chunks enqueued, vectors written).
- EMR cluster ID.

## Cost

About USD 0.00. No EMR cluster, Fargate task or Bedrock call ran. Charges are about 27 MB of new
S3 objects under `releases/42dd358.../`, four PUTs, a handful of KMS requests, one Step Functions
execution with about 7 state transitions, one alarm notification and the CloudTrail and Logs
volume. All of it is well under USD 0.01. Cost bound: USD 10.

## Next run

run_id p14-sample-02 is consumed: the manifest records it, and Step Functions refuses the
execution name for 90 days. A later run needs the infra fix deployed, this evidence committed, a
new P, jars rebuilt at P, and a new approval record with a new run_id.
