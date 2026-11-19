# Bounded pipeline run p14-sample-04: execution report

Owner: deploy-engineer. Result: **FAILED** (script exit 70). The EMR cluster never left STARTING. EMR then terminated it with a validation error because the EMR-managed security groups have no egress rule. No pipeline stage ran.

## Preflight (verified before execution)

| Item | Value |
|---|---|
| Working tree | clean (`git status --porcelain` empty) |
| HEAD | `31fa6b43b13fdde8eead70c263955f8f6a01010d` = P plus only the approval record |
| Approved commit P (code version) | `590760952a5fa35d1d2bf310299dd5b5ca42b403` |
| Deployed commit C (image tag) | `e5d402d0e5bb2c22c2e784c2c46ad8f9e42a61f9` (plan 2c7419de); C..P has 10 paths, all under reports/ or docs/agent-runs/ |
| Approval record | `docs/agent-runs/phase-14/pipeline-approval-p14-sample-04.md` (run_id p14-sample-04, approved by the human architect, expires 2026-11-19T18:00:00Z, cost bound USD 10, neptune_load false) |
| Outputs file | `reports/deployments/20261117T064002Z-e5d402d0e5bb/outputs.json`, sha256 `fe56a0acec3dce128439529790aaa2a8772227c9c4ed1c1f38f6d76aaf6ca7ee` (matches record) |
| Account / Region / environment | 577638354140 / us-east-1 / course (record, outputs and caller agree; script gate) |
| Configuration | `infra/config/scholarchain-config-course.yaml` sha256 `afacc65229bf84ad0489d6f4eb78dc03bfb939400614956f75a12880a28f8cd0` = deployed |
| Toggles | nat true, interface_endpoints false, emr false (transient only), neptune false, services false, ingress false |
| Pipeline task definitions | storage-loader:5, embed-enqueue:5, embed-work:5 (image C) |
| Job jars (built at P, Git-Dirty false) | hadoop `e42f924bd2ae9b4c1428b9f9d53d2ff66a54c06e592bac171985f88a22728b9a`; entity-resolution `527b62ea7dfe39a4bc07d5c4fcb6a3bb259f28062874c8a78410058a5ef94ba2`; spark-analytics `9de483b669ed1a82d380154aaf3121428b39427ed4f90809bc887f43735f3758` |

All script gates passed. The jars and SHA256SUMS were uploaded to `s3://scholarchain-course-artifacts-577638354140/releases/590760952a5fa35d1d2bf310299dd5b5ca42b403/`.

## Command

```text
scripts/run-bounded-pipeline.sh --env course --approval-record docs/agent-runs/phase-14/pipeline-approval-p14-sample-04.md --outputs-file reports/deployments/20261117T064002Z-e5d402d0e5bb/outputs.json
```

The command ran with no timeout wrapper. Exit code **70**: `RESULT FAIL exit=70 execution run-590760952a5f-p14-sample-04 ended FAILED`.

## Execution

| Item | Value |
|---|---|
| Execution | `arn:aws:states:us-east-1:577638354140:execution:scholarchain-course-pipeline:run-590760952a5f-p14-sample-04` |
| Input | `{codeVersion: P, attempt: "1", adjudicator: "none", neptuneLoad: false}` |
| Start / stop | 2026-11-17T06:49:38.544Z / 2026-11-17T07:24:05.460Z (34 min 27 s) |
| Status | FAILED, error `ScholarChain.PipelineFailed` |
| Dataset snapshots (configuration) | dblp 2026-10-03, openalex 2026-10-14, orcid 2025-10-20 (not ingested), crossref 2026-10-21, opencitations 2026-09-08 |

Per-state timeline (vended log group `/aws/vendedlogs/states/scholarchain-course-pipeline`):

| State | Entered | Exited | Duration | Outcome |
|---|---|---|---|---|
| ValidateRunInput | 06:49:38.568 | 06:49:38.568 | 0 s | passed |
| CreateCluster (createCluster.sync) | 06:49:38.568 | 07:24:05.360 | 34 min 27 s | TaskFailed `States.TaskFailed` (cluster TERMINATED_WITH_ERRORS) |
| PipelineFailed | 07:24:05.360 | 07:24:05.460 | | Fail |
| HadoopStage, EntityResolutionStage, SparkStage, TerminateCluster, RecordRunManifest, MetricsLoad, NameIndexLoad, EmbedEnqueue, EmbedWork, NeptuneLoad | not entered | | | |

Stage results: there are no stage run IDs, no stage records under `s3://scholarchain-course-reports-577638354140/reports/pipeline/run-590760952a5f-p14-sample-04/` (empty), and no marker under `reports/pipeline/hadoop-runs/` (empty). There are no counters or record counts and no YARN application IDs. No Spark graph run ID or run directory exists, so **`services_graph_run_id` for deploy 2 is still unavailable**. There is no RunLedger MANIFEST, no embedding chunks were enqueued and no vectors were written. No ECS pipeline tasks ran (ListTasks STOPPED on `scholarchain-course-cluster`: 0).

## EMR cluster

| Item | Value |
|---|---|
| Cluster | `j-06593701VZKBQVVVFXB5` (`scholarchain-course-pipeline-run-590760952a5f-p14-sample-04`), emr-spark-8.1.0, Spark 4.1.1, security configuration `scholarchain-course-emr` |
| Instances | primary i-0e001af06c71f505b and core i-05f822d3e3a50cd55, m5.xlarge on-demand, subnet-008bedaf4a663db22 (app, us-east-1c); launched 06:49:45/46 and passed EC2 status checks |
| Created / ended | 06:49:38.871Z / 07:20:58.842Z (31 min 20 s) |
| Final state | **TERMINATED_WITH_ERRORS**, code `VALIDATION_ERROR`: "The security group sg-0bc31bc2d137b5071 for the master instance i-0e001af06c71f505b does not have any egress rule". Both instances TERMINATED (INSTANCE_FAILURE). EMR terminated it; nobody terminated it manually. |
| Active clusters after the run | none (ListClusters STARTING/BOOTSTRAPPING/RUNNING/WAITING/TERMINATING: 0) |
| EMR logs | none under `s3://scholarchain-course-logs-577638354140/logs/emr/j-06593701VZKBQVVVFXB5/`, because the nodes had no egress to push them |

## Diagnosis (read-only)

1. **Root cause: the EMR-managed security groups have no egress rules.** DescribeSecurityGroups shows:
   - `scholarchain-course-emr-primary` (sg-0bc31bc2d137b5071) has egress `[]`.
   - `scholarchain-course-emr-core` (sg-0ee23ce54efb84425) has egress `[]`.
   - `scholarchain-course-emr-service-access` (sg-0e41b67e4c41fda57) has egress `[]` and ingress tcp 443 from 10.40.0.0/16.

   EMR added only the intra-cluster ingress rules (tcp/udp/icmp between primary and core). The app route table (NAT 0.0.0.0/0 plus the S3 and DynamoDB gateway endpoints), the open S3 gateway endpoint policy and the default NACL (allow all) are not the cause.
2. **Node symptoms** (EC2 GetConsoleOutput on both nodes; the output contains EMR-internal pre-signed URLs with session tokens, which are not reproduced here):
   - the SSM agent fails with `dial tcp 13.217.78.180:443: i/o timeout`;
   - `servicegatewayclient.service` times out;
   - the instance controller repeatedly fails `Failed to fetch extraInstanceData` from the EMR-owned instance-data S3 bucket and ends with `RuntimeException: Failed to read extraInstanceData` at about 07:04;
   - the nodes stayed BOOTSTRAPPING until EMR's validation terminated the cluster.
3. **Terraform source** (`infra/terraform/network.tf`, resources `aws_security_group.emr_primary`, `emr_core`, `emr_service_access`): the groups are declared without rules and with `lifecycle { ignore_changes = [ingress, egress] }`. The comment says "EMR writes their rules itself". However, the Terraform AWS provider removes the default allow-all egress rule when it creates a security group, and EMR did not add egress. The groups need explicit egress, for example to the NAT/0.0.0.0/0 on 443 and to the S3 and DynamoDB prefix lists, plus the service-access rules EMR requires for private subnets. That design is infra-engineer's call. The sample-03 cluster terminated after 6 s on KMS, before this check could fire, so this defect is newly exposed.

## KMS, endpoint and log-delivery observations (CloudTrail, 06:49-07:30 UTC, 149 KMS events)

- **The plan 2c7419de fix works.** The `scholarchain-course-pipeline-states` role called `kms:GenerateDataKey` through elasticmapreduce.amazonaws.com at 06:49:40 with encryption context `aws:elasticmapreduce:clusterId = j-06593701VZKBQVVVFXB5`, and the call was allowed. A Decrypt by the same role through EMR was also allowed. This was sample-03's failure point. aws:SourceArn and aws:SourceAccount are not visible in these EMR-invoked events.
- The `scholarchain-course-emr-service` role (through elasticmapreduce) succeeded at DescribeKey, 4 GenerateDataKeyWithoutPlaintext calls (EBS volume contexts `aws:ebs:id`) and 6 CreateGrant calls (grantee `ec2.us-east-1.amazonaws.com` and the `aws:ec2-infrastructure` instance roles, operations Decrypt, constrained by `encryptionContextSubset aws:ebs:id`). EBS decrypts by ebs.amazonaws.com and aws:ec2-infrastructure also succeeded, so **EBS encryption and instance launch worked**. AWS Internal retired 6 grants at termination.
- No KMS events from `elasticmapreduce.amazonaws.com` as a service principal and none from persistentappui appeared in the window. LUKS local-disk encryption, managed-policy tags and the bootstrap action could not be evaluated, because the nodes never got network egress.
- Pipeline principals and EMR principals had **no KMS AccessDenied**. The only denial was the read-only inspection user (`ScholarChain-READONLY`) calling DescribeExecution, because the state machine data is KMS-encrypted and the read-only principal lacks kms:Decrypt.
- **EMR endpoint:** the existing EMR-created `vpce-040b14bba21f3edb2` (aws.api.us-east-1.emr-service-cell01, created 04:32:00 during sample-03) was **reused**, and no new endpoint was created. The VPC still has exactly 3 endpoints.
- **Vended logs:** delivery.logs.amazonaws.com Decrypt calls (5, context SourceArn `arn:aws:logs:us-east-1:577638354140:*`, SourceAccount 577638354140) succeeded, and the state machine's vended log group received all 11 execution events.

## Cost estimate (UNVERIFIED list prices)

Two m5.xlarge instances for about 31 min (EC2 about USD 0.192/h plus EMR about USD 0.048/h each) come to about USD 0.25. Adding EBS, Step Functions transitions, S3 and KMS requests (cents) gives about **USD 0.3**. The standing NAT gateway is not included. This is well under the USD 10 bound.

## Evidence

- Run manifest: `reports/deployments/pipeline-runs/20261117T072406Z-590760952a5f-p14-sample-04/run-manifest.json` (sha256 `d29731463111a73290889998039625b450eea7db79dd88b48d586c462a492d1d`, bounded-pipeline-run-v5, status FAILED)
- Archive: `reports/deployments/p14-sample-04-pipeline/evidence/` (archive.json, SHA256SUMS; `sha256sum -c` OK)
- This report: `reports/deployments/p14-sample-04-pipeline/pipeline-run-report.md`

## Rollback and follow-up

There was nothing to roll back: the run changes no deployed service, and EMR terminated the cluster through its own validation path. Run ID p14-sample-04 is consumed, and no further execution was started. The next run needs an infra-engineer fix for EMR security-group egress, a reviewed plan, human approval, apply, committed evidence and a new approval record.
