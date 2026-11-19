# Bounded pipeline run p14-sample-01: FAILED before start (StartExecution refused, KMS)

Owner: deploy-engineer. Kind: failure report. No `run-manifest.json` exists: the script exits
with code 40 before its evidence step, so it wrote no manifest. This file is not named
`run-manifest.json`, so the run_id gate (`sc_require_run_id_unused`) does not read it.

## Command (exactly as approved)

```
scripts/run-bounded-pipeline.sh --env course --approval-record docs/agent-runs/phase-14/pipeline-approval-p14-sample-01.md --outputs-file reports/deployments/20261116T192811Z-21b601a6fb0b/outputs.json
```

- Exit code: **40** (AWS). Script output: `script-output.log` in this directory
  (sha256 `730013499cf4e4b471079ea8f52addfca8cf579aa47cc50c10719e8c077d3ba3`).
- Started about 2026-11-16T20:29Z. StartExecution was refused at 20:30:52Z. The script ended at
  about 20:30:53Z, so it ran for about 1.5 minutes.

## Preflight (verified before execution)

| Item | Value |
|---|---|
| HEAD | `cd0eda36c6c57f1d3ce685a6095c16d50a1b5a71` = P plus only the approval record |
| Approved commit P | `52d6529830b0de665e6d27c1d6c2784ebfd1faf2` |
| Deployed commit C (image_tag) | `21b601a6fb0b7ff0562f7b47f7e6ff8a02a86e42`. C..P: 10 paths, all under reports/ or docs/agent-runs/ |
| Working tree | clean (`git status --porcelain` empty) |
| Approval record | `docs/agent-runs/phase-14/pipeline-approval-p14-sample-01.md`: run_id p14-sample-01, expires 2026-11-18T23:00:00Z, cost bound USD 10, neptune_load false |
| Outputs file sha256 | `9d4d7c3c7c3f4eac77b9fd1ace50fcf5cb5f894dab7fc0556014504b2151e48b` (matches the record) |
| Configuration | `infra/config/scholarchain-config-course.yaml` sha256 `afacc65229bf84ad0489d6f4eb78dc03bfb939400614956f75a12880a28f8cd0`, equal to the deployed key `config/course/afacc652.../scholarchain-config.yaml` |
| Account / Region / env | 577638354140 / us-east-1 / course (credentials, record and outputs agree) |
| Dataset snapshots (hadoop.snapshots) | dblp 2026-10-03, openalex 2026-10-14, orcid 2025-10-20 (configured, not ingested: orcidSummaries is empty), crossref 2026-10-21, opencitations 2026-09-08 |
| Egress | NAT enabled. Neptune, services and ingress are off |

Every script gate passed: tree, record binding, outputs binding, unused run_id, configuration,
C..P diff, egress, Neptune opt-in, account, no existing execution, jar provenance.

## What happened

1. Jar provenance passed. All three jars were built at P with Git-Dirty false:
   - hadoop.jar `3f91ca04e2d372e7a4111c9932c355512690a30bb5e81fc975fcc1f2fba8dcd4`
   - entity-resolution.jar `973a59b36f7a2c922de7a57a510f889dc27a0fe32e80d68f4c9572b56dd9674a`
   - spark-analytics.jar `43bfcd6714a0491862af3f06a8af70b5eb271fd6cf49eccebf9c575a4a25d972`
2. Upload succeeded: `s3://scholarchain-course-artifacts-577638354140/releases/52d6529830b0de665e6d27c1d6c2784ebfd1faf2/`
   now holds hadoop.jar, entity-resolution.jar, spark-analytics.jar and SHA256SUMS
   (20:30:38Z to 20:30:52Z, SSE-KMS). These objects stay there. A later run at the same P keeps
   them if their checksums match.
3. StartExecution of `run-52d6529830b0-p14-sample-01` on
   `arn:aws:states:us-east-1:577638354140:stateMachine:scholarchain-course-pipeline` failed:

```
KmsAccessDeniedException ... User: arn:aws:sts::577638354140:assumed-role/scholarchain-course-pipeline-states/BsFoBFZvyiZnqfJDrNjyWkrRUacMgGki
is not authorized to perform: kms:GenerateDataKey on resource:
arn:aws:kms:us-east-1:577638354140:key/d1e38f78-5340-4ce6-8d89-8f409c292bf8
because no identity-based policy allows the kms:GenerateDataKey action
```

## Read-only post-failure inspection (aws-mcp)

- Step Functions `ListExecutions` on the pipeline state machine returns **0 executions**. No
  execution was created, and no stage ran.
- `s3://scholarchain-course-reports-577638354140/reports/pipeline/run-52d6529830b0-p14-sample-01/`
  is empty, so no stage records exist.
- EMR `ListClusters` created after 2026-11-16T20:00Z returns **0 clusters**, and there are no
  active clusters. No EMR cluster was created, so none needs to terminate.
- KMS key `d1e38f78-...` is `alias/scholarchain-course-data` ("scholarchain-course data
  encryption key"), CUSTOMER managed, Enabled. It is the state machine's encryption key:
  `DescribeStateMachine` with the read-only principal also fails with KmsAccessDenied
  (kms:Decrypt) on this key.
- IAM role `scholarchain-course-pipeline-states` has one inline policy, `pipeline`, and no
  attached policies. Its KMS statements:
  - `DecryptStageRecords`: kms:Decrypt on the key, condition `kms:ViaService = s3.us-east-1.amazonaws.com`
  - `StateMachineEncryption`: kms:GenerateDataKey and kms:Decrypt on the key, condition
    `kms:ViaService = states.us-east-1.amazonaws.com`
- CloudTrail `GenerateDataKey` at 2026-11-16T20:30:52Z: errorCode AccessDenied, principal is the
  assumed-role session above, and `invokedBy`, `sourceIPAddress` and `userAgent` are all
  `states.amazonaws.com`. The S3 calls just before it used `fas.s3.amazonaws.com`, which is a
  forward-access session. The Step Functions call was not.

## Diagnosis (for infra-engineer; root cause UNVERIFIED)

The role's only grant of kms:GenerateDataKey requires `kms:ViaService = states.us-east-1.amazonaws.com`.
Step Functions makes the call itself with the role's own credentials (it assumed the role), not
as a forward-access request on behalf of a caller. The likely explanation is that KMS does not
set `kms:ViaService` for such a call. Then the condition never matches, no identity-based policy
allows the action, and every StartExecution on this state machine fails. This has not been
checked against AWS documentation. The AWS examples for Step Functions customer-managed-key
encryption scope the grant with `kms:EncryptionContext:aws:states:stateMachineArn` instead
(also UNVERIFIED here).

- Source: `infra/terraform/iam.tf` lines 986-995 (`data.aws_iam_policy_document.pipeline_states`,
  statement `StateMachineEncryption`).
- The same conditioned statement is at `infra/terraform/iam.tf` lines 1305-1314
  (`service_rollback_states`). That rollback state machine is probably affected the same way
  (latent and UNVERIFIED; it was not exercised in this run).
- Owner: **infra-engineer** (Terraform IAM). A fix is an IAM change, which is a security change:
  it needs code-reviewer, a new plan, human approval of the plan, and a deploy.

## Not produced (the run never started)

Execution ARN (none was created), per-stage durations, Spark graph run ID and run directory,
RunLedger MANIFEST outcome, counters and record counts, embedding counts, EMR cluster ID. The
first cloud run of RecordRunManifest and of the Fargate exit-code checks has still not happened.

## Cost

About USD 0.00. No EMR cluster, Fargate task or Bedrock call ran. The only charges are about
27 MB of S3 storage, four PUTs and a handful of KMS requests, all well under USD 0.01.

## Archive

Not run. `scripts/archive-evidence.sh --pipeline-run` archives `run-manifest.json`, which this
run did not produce. This report and `script-output.log` are the evidence.
