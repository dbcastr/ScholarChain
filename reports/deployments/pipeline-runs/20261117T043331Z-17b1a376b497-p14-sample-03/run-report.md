# Bounded pipeline run p14-sample-03: FAILED at CreateCluster (EMR log-encryption KMS permission on the caller role)

Owner: deploy-engineer. Kind: failure report. The script wrote `run-manifest.json` in this
directory (status FAILED, no stage records), so run_id p14-sample-03 is now used.

## Command (exactly as approved)

```
scripts/run-bounded-pipeline.sh --env course --approval-record docs/agent-runs/phase-14/pipeline-approval-p14-sample-03.md --outputs-file reports/deployments/20261117T041338Z-c180e3dee876/outputs.json
```

- Exit code: **70** (run failed). No wrapper; the script used its default 660-minute wait.
- Script output: `script-output.log` (sha256 `811707a64c6608aa1cf278ed6d22e398cccd13577b841d8d823c00d9b7a121b2`).
- Run manifest: `run-manifest.json` (bounded-pipeline-run-v5, sha256 `73bf7a9d9ab88a3a7e29ac8149f30c5b5c12588bbbf6ceaa480f1421a1b310fc`).
- Evidence archive: `reports/deployments/p14-sample-03-pipeline/evidence/` (archive-evidence.sh, PASS, 1 file).

## Timeline (UTC; manifest, vended logs, CloudTrail, EMR)

| Time | Event |
|---|---|
| ~04:31:15 | Script started; every gate passed |
| 04:31:43 to 04:31:55 | Jar and SHA256SUMS uploads (SSE-KMS) to `releases/17b1a376.../` |
| 04:31:55 | Manifest `startedAt` |
| 04:31:56.560 | ExecutionStarted (event 1); ValidateRunInput passed; CreateCluster TaskScheduled/TaskStarted |
| 04:31:56.844 | Cluster `j-0201955WC9R4GSGG3Y3` created (RunJobFlow succeeded, Applications [Spark] only) |
| 04:32:00.752 | EMR created interface endpoint `vpce-040b14bba21f3edb2` (emr-service-vpce) in the stack VPC |
| 04:32:01 | **kms:GenerateDataKey AccessDenied** for `assumed-role/scholarchain-course-pipeline-states` (invokedBy elasticmapreduce.amazonaws.com) |
| 04:32:02.969 | Cluster TERMINATED_WITH_ERRORS: "Missing Permission to KMS KEY - check IAM, EMR, Ec2 Roles and KMS key Permission" |
| 04:33:01.441 | CreateCluster TaskFailed (event 8), Catch to PipelineFailed |
| 04:33:01.545 | ExecutionFailed, error `ScholarChain.PipelineFailed` (execution duration 64.985 s) |
| 04:33:35 | Manifest recorded; script exit 70 at ~04:33:40 |

Per-stage durations: ValidateRunInput <1 ms; CreateCluster 64.9 s (cluster lifetime 6.1 s, the
rest is the `.sync` poll). No later state ran (HadoopStage, EntityResolution, Spark,
RecordRunManifest, MetricsLoad, NameIndexLoad, EmbedEnqueue, EmbedWork, NeptuneLoad: not entered).

## Preflight (verified before execution)

| Item | Value |
|---|---|
| HEAD | `63e7ef84110b8b73e3f7601970775e409f2e29df` = P plus only the approval record |
| Approved commit P | `17b1a376b4979cd7ee135f4ee404a15d791d69dc` |
| Deployed commit C (image_tag) | `c180e3dee876331cc6e7444f23e3868a7b38f0a0`. C..P: 10 paths, all under reports/ or docs/agent-runs/ |
| Working tree | clean (`git status --porcelain` empty) |
| Approval record | run_id p14-sample-03, expires 2026-11-19T12:00:00Z, cost bound USD 10, neptune_load false, approved_by Daniel |
| Outputs file sha256 | `6748dfddc78742dafdb39faedc2b5daae600dbabdaf4e51fb802cd37102a02ed` (matches the record) |
| Configuration | sha256 `afacc65229bf84ad0489d6f4eb78dc03bfb939400614956f75a12880a28f8cd0` = deployed key |
| Account / Region / env | 577638354140 / us-east-1 / course |
| Dataset snapshots | dblp 2026-10-03, openalex 2026-10-14, orcid 2025-10-20 (configured, not ingested), crossref 2026-10-21, opencitations 2026-09-08 |
| Pipeline task definitions | storage-loader:4, embed-enqueue:4, embed-work:4 (image C) |
| Jars (built at P, Git-Dirty false) | hadoop `9e4ec903...16a1`, entity-resolution `45406eb4...720f`, spark-analytics `ed598765...bdc` |

## Root cause

CloudTrail, 04:32:01Z, event source kms.amazonaws.com:

```
eventName: GenerateDataKey
userIdentity: arn:aws:sts::577638354140:assumed-role/scholarchain-course-pipeline-states/RQXm...
invokedBy: elasticmapreduce.amazonaws.com
errorCode: AccessDenied
errorMessage: ... is not authorized to perform: kms:GenerateDataKey on resource:
  arn:aws:kms:us-east-1:577638354140:key/d1e38f78-5340-4ce6-8d89-8f409c292bf8
  because no identity-based policy allows the kms ...
encryptionContext: none
```

The request was made with the credentials of the RunJobFlow caller (the pipeline-states role),
not the EMR service role or the EC2 instance profile. The EMR service role's `DescribeKey` on
the same key at 04:32:01 succeeded. RunJobFlow sets `LogEncryptionKmsKeyId` = the data key. The
security configuration `scholarchain-course-emr` also uses that key (EBS local disk and SSE-KMS).
The role's only inline policy, `pipeline`, has three KMS statements, and none of them matches a
call made with no encryption context through EMR:

- `DecryptStageRecords`: kms:Decrypt only, `kms:ViaService = s3.us-east-1.amazonaws.com`
- `StateMachineEncryption`: GenerateDataKey/Decrypt, needs encryption context `aws:states:stateMachineArn`
- `StateMachineLogDeliveryEncryption`: GenerateDataKey, needs encryption context `SourceArn` like `arn:aws:logs:...`

Inference (not verified against AWS documentation in this run): EMR checks at cluster start
that the cluster creator can use the log-encryption key. It does this by calling GenerateDataKey
with the caller's forward-access credentials. The pipeline-states role needs a KMS grant on the
data key that EMR can use, for example kms:GenerateDataKey (and possibly kms:Decrypt or
kms:DescribeKey) conditioned on `kms:ViaService = elasticmapreduce.us-east-1.amazonaws.com` or on
`kms:CallerAccount`. The exact statement belongs to infra-engineer, and a new plan needs human
approval.

**Owner: infra-engineer** (state-machine IAM role, Terraform). This is not an application defect.

## Answers to the open questions

| Question | Result |
|---|---|
| Does a Spark-only emr-spark-8.1.0 cluster launch? | **CreateCluster is accepted** (Applications [Spark 4.1.1], OS 2023.12.20261102.0, tags include for-use-with-amazon-emr-managed-policies=true). The cluster terminated during provisioning, before any instance launched (no RunInstances or CreateFleet in CloudTrail, NormalizedInstanceHours 0). Instance tagging and bootstrap were therefore **not exercised**. |
| EMR service VPC endpoint | **Yes.** `vpce-040b14bba21f3edb2`, service `aws.api.us-east-1.emr-service-cell01`, Interface, available, in stack VPC `vpc-0adb4d1ecef1b3511`. Tags: Name=emr-service-vpce, for-use-with-amazon-emr-managed-policies=true. **EMR created it at 04:32:00.752Z (not Terraform), and it persists after the cluster.** |
| MapReduce on YARN (mapreduce_shuffle, JobHistory, counters) | Not answered: HadoopStage did not run |
| Hadoop stage record has mapreduceFramework "yarn" with yarnApplicationIds | No stage record exists: `reports/pipeline/run-17b1a376b497-p14-sample-03/` is empty |
| Marker under reports/pipeline/hadoop-runs/ | None: the prefix is empty |
| RecordRunManifest / MetricsLoad / NameIndexLoad / EmbedEnqueue / EmbedWork | Not reached |
| kms AccessDenied for the pipeline-states role in CloudTrail | **Yes, one**: the GenerateDataKey above (04:32:01Z, via EMR). The role's Step Functions Decrypt/GenerateDataKey calls (states context and logs SourceArn context) all succeeded |
| /aws/vendedlogs/states/scholarchain-course-pipeline received the events | **Yes, all 11 events** (ids 1 to 11, ExecutionStarted to ExecutionFailed) in stream `states/scholarchain-course-pipeline/2026-11-17-04/00000000`. The plan e78adb8a log-delivery fix works (p14-sample-02 delivered 1 event) |

## Run outputs

- Spark graph run ID and run directory: **none** (Spark did not run). There is no value for
  `services_graph_run_id`.
- RunLedger MANIFEST outcome: **not recorded** (RecordRunManifest not reached).
- Counters and record counts: none. Embeddings: 0 chunks enqueued, 0 vectors written.
- Stage records: none. EMR logs `s3://scholarchain-course-logs-577638354140/logs/emr/j-0201955WC9R4GSGG3Y3/`: empty (no instance ever started).
- Release artifacts (persist): `s3://scholarchain-course-artifacts-577638354140/releases/17b1a376b4979cd7ee135f4ee404a15d791d69dc/` (hadoop.jar, entity-resolution.jar, spark-analytics.jar, SHA256SUMS).

## Cluster termination

`j-0201955WC9R4GSGG3Y3` is **TERMINATED_WITH_ERRORS** (EndDateTime 04:32:02.969Z), terminated
by EMR itself during provisioning. No manual termination took place. Active clusters
(STARTING to TERMINATING) before the run: 0. After the run, the only cluster created since 04:30Z
is this terminated one.

## Health and alarms

- `scholarchain-course-pipeline-failed` is in ALARM (state change 04:34:10Z). This is expected
  for a failed execution.
- The EventBridge rules `scholarchain-course-emr-cluster-failed` (04:32:04Z) and
  `scholarchain-course-pipeline-failed` (04:33:01Z) published to SNS `scholarchain-course-alerts`.
- No rollback applies: a pipeline run is not a deployment, and nothing was changed.

## Estimated cost

About USD 0.00 for the run: no EC2 instance launched, the cluster had 0 normalized instance
hours, and the only other usage was about 27 MB of S3 PUT and storage, plus Step Functions
transitions and KMS requests worth fractions of a cent. Ongoing cost: the EMR-created interface
endpoint `vpce-040b14bba21f3edb2` costs about USD 0.01 per AZ-hour plus data processing until it
is removed (not verified against current pricing). Well within the USD 10 bound.

## Not done (by policy)

No re-run, no new execution, no workaround, and no IAM, Terraform, script or configuration
change. The next run needs an infra-engineer fix, a new plan, human approval and deploy, new
evidence commit P, rebuilt jars, and a new approval record with a new run_id.
