# ScholarChain service limits and Region availability

Owner: documentation-engineer. Phase 17, written 2026-11-28.

This page lists the service limits, quotas and Region facts that the implementation depends on. Each row names the
committed file the value comes from and the date the repository's evidence last verified it.

**How to read the "Verified" column.**
- A date means a committed file records that the value was read from AWS (API, console or documentation) or was
  observed in a run on that date. The file is named in the "Source" column.
- **UNVERIFIED (not re-checked in Phase 17)** means no committed evidence shows that the value was read from AWS. It
  may come from an author's memory, a code comment, or a page that was not re-read before use.
- Phase 17 is offline (`docs/agent-runs/phase-17/decision-01-scope.md`). Nothing on this page was re-read from AWS in
  Phase 17, and no web page was fetched for it. Every date below is the date of earlier evidence.
- "Project bound" means a limit this project sets for itself in configuration or Terraform. It is not an AWS limit.
  Project bounds are listed so that a reader can tell which numbers are AWS facts and which are design choices.

The environment was destroyed on 2026-11-27
([`reports/deployments/cleanup/20261127T044752Z/inventory-after-summary.md`](../reports/deployments/cleanup/20261127T044752Z/inventory-after-summary.md)).
A redeploy should re-check every row before relying on it.

---

## 1. Region

| Fact | Value | Source | Verified |
|---|---|---|---|
| Deployment Region | `us-east-1` (human decision 2026-11-08) | [`infra/terraform/variables.tf`](../infra/terraform/variables.tf) lines 29-33; [`infra/terraform/environments/course.tfvars`](../infra/terraform/environments/course.tfvars) | 2026-11-26 (last deployment `deployment.json`, field `region`) |
| Allowed account | one account ID, pinned by `allowed_account_ids` in `course.tfvars` (not repeated here) | `course.tfvars` | 2026-11-26 (deploy.sh gate 5, [deployment report](../reports/deployments/20261126T075813Z-b4ac4421c8a4/deployment-report.md)) |
| aws-mcp endpoint used for read-only inspection | `https://aws-mcp.us-east-1.api.aws/mcp` | [`docs/agents.md`](agents.md) section 8 | 2026-11-08 (agents.md section 8) |

## 2. Region availability of the services used

Each service below ran in `us-east-1` in the archived deployment. "Observed working" means a committed run used it
successfully on that date.

| Service and feature | What was checked | Source | Verified |
|---|---|---|---|
| Amazon Bedrock, Claude Haiku 4.5 through the US geographic inference profile `us.anthropic.claude-haiku-4-5-20251001-v1:0` (synthesis; verification model ID set to the same profile but not invoked) | Observed working: smoke query Q1 answered with 5 claims | [`smoke-test.json`](../reports/deployments/20261126T075813Z-b4ac4421c8a4/smoke-test.json) (`checkedAt` 2026-11-26T08:03:36Z); model IDs in [`variables.tf`](../infra/terraform/variables.tf) lines 459-479 | 2026-11-26 |
| Amazon Bedrock, Titan Text Embeddings V2 `amazon.titan-embed-text-v2:0` | Used for embeddings up to run p15-10k-04, then replaced by Voyage (Phase 15 decision-14) | [p15-10k-04 run report](../reports/deployments/pipeline-runs/20261124T203451Z-e254e0bd2126-p15-10k-04/run-report.md); `variables.tf` lines 431-437 | 2026-11-24 |
| Voyage AI `voyage-4-lite` (external API, not an AWS service) | Wrote 10,250 vectors, 0 throttles | [p15-10k-05 run report](../reports/deployments/pipeline-runs/20261125T064433Z-1948e70bdbdb-p15-10k-05/run-report.md) | 2026-11-25 |
| Amazon S3 Vectors | 10 indexes, dimension 1024, present (smoke check S3) | `smoke-test.json` checks `S3:*` | 2026-11-26 |
| Amazon Neptune engine 1.4.8.1 | Newest `neptune1.4` version listed by `DescribeDBEngineVersions` | `variables.tf` lines 710-713; [`infra/terraform/README.md`](../infra/terraform/README.md) lines 1984-1990 | 2026-11-08, re-listed 2026-11-19 |
| Neptune instance classes `db.t4g.medium` and `db.r8g.large` | Orderable for 1.4.8.1 in us-east-1 (`DescribeOrderableDBInstanceOptions`), including us-east-1c and us-east-1d | `variables.tf` lines 728-735; `infra/terraform/README.md` lines 1436-1447 | 2026-11-19 (t4g), 2026-11-26 (r8g) |
| Amazon EMR release `emr-spark-8.1.0` (Spark 4.1.1-amzn-0, Hadoop 3.4.2-amzn-3) | Listed by `ListReleaseLabels`; `DescribeReleaseLabel` shows the selectable applications are AmazonCloudWatchAgent, JupyterEnterpriseGateway, Livy and Spark. **Hadoop is not selectable**, but its runtime is installed | `variables.tf` lines 807-811; `infra/terraform/README.md` lines 257-270 | 2026-11-08 (label), 2026-11-17 (applications) |
| Amazon ECS on AWS Fargate | 6 services and 3 pipeline task families ran | [deployment report](../reports/deployments/20261126T075813Z-b4ac4421c8a4/deployment-report.md) | 2026-11-26 |
| AWS Step Functions (Standard), Amazon SQS, DynamoDB, ECR, ALB, ACM, Route 53, KMS, Secrets Manager, CloudWatch | All present and checked by the smoke test (S1-S6, H1-H4) | `smoke-test.json` | 2026-11-26 |
| ECR basic scanning, scan on push | Registry scanning `scanType BASIC`; the repository scans on push | `infra/terraform/README.md` lines 1655-1665 | 2026-11-15 |
| AWS CloudTrail | No trail is defined in Terraform. Diagnoses used the account's default event history (`LookupEvents`) | `grep cloudtrail infra/terraform/*.tf` finds comments only, for example `infra/terraform/iam.tf` lines 1125-1133 | 2026-11-17 (event cited in iam.tf) |

## 3. Amazon Bedrock models and quotas

| Quota or limit | Value | Source | Verified |
|---|---|---|---|
| Cross-region model inference requests per minute, Claude Haiku 4.5 (L-CCA5DF70) | 10, adjustable | [`docs/agent-runs/phase-15/decision-02-budget-runs.md`](agent-runs/phase-15/decision-02-budget-runs.md) item 5; re-read by the experiment runner into [`bedrock-quotas.json`](../experiments/d-query-load/raw/d-query-load-p15-10k-07-r1/bedrock-quotas.json) (d-query-load, started 2026-11-26T18:14:55Z) and [`bedrock-quotas.json`](../experiments/e0-fused-retrieval/raw/e0-fused-retrieval-p15-10k-07-r1/bedrock-quotas.json) (e0, started 2026-11-26T23:39:31Z) | 2026-11-26 |
| Cross-region model inference tokens per minute, Claude Haiku 4.5 (L-58BE175A) | 5,000,000, adjustable | decision-02 item 5 | 2026-11-19 |
| Global cross-region requests per minute, Claude Haiku 4.5 (L-E5084BBA) | 10, adjustable | decision-02 item 5 | 2026-11-19 |
| Global cross-region tokens per minute, Claude Haiku 4.5 (L-9A11C666) | 5,000,000, adjustable | decision-02 item 5 | 2026-11-19 |
| On-demand requests per minute, Titan Text Embeddings V2 (L-26C560CE) | 60, **not adjustable** | decision-02 item 5; [`infra/config/scholarchain-config-course.yaml`](../infra/config/scholarchain-config-course.yaml) lines 271-272 | 2026-11-19 |
| On-demand tokens per minute, Titan Text Embeddings V2 (L-DE641971) | 300,000, not adjustable | decision-02 item 5 | 2026-11-19 |
| In-Region on-demand Claude Haiku 4.5 quotas | Not read: the quota listing was partial (NextToken present) | decision-02 item 5 | UNVERIFIED (not re-checked in Phase 17) |
| Whether throttled Bedrock calls are billed | Not known | [`experiments/README.md`](../experiments/README.md) lines 488 and 735 | UNVERIFIED (not re-checked in Phase 17) |

How the implementation uses these quotas (project bounds):

| Setting | Value | Source |
|---|---|---|
| `models.bedrock.embeddingRequestsPerMinute` (Titan rate limiter) | 60, equal to L-26C560CE | config lines 271-272 and 290-291 |
| `operations.maxConcurrentLlmCalls` (ModelCallLimiter) | 8 | config line 314 |
| `operations.maxWorkflowRetries` | 2 (at most 3 paid model calls per call site per question) | config lines 301 and 313 |
| `ragRuntime.maxInputTokens` / `maxOutputTokens` / `maxClaims` | 24000 / 2048 / 9 | config lines 336-338 |
| Experiment D request pacing | at most 10 first attempts in any 60 s, equal to L-CCA5DF70 | [`docs/agent-runs/phase-15/decision-04-d-quota.md`](agent-runs/phase-15/decision-04-d-quota.md); `experiments/README.md` manifest table |

Voyage AI limits (external service, used for embeddings from Phase 15 decision-14):

| Limit | Value | Source | Verified |
|---|---|---|---|
| voyage-4-lite Tier 1 | 2,000 requests and 16M tokens per minute; per request at most 1,000 texts and 1M tokens | config lines 276-279 ("Voyage documentation read 2026-11-24") | 2026-11-24 |
| Configured client rates (project bound, half of Tier 1) | 1,000 requests and 8,000,000 tokens per minute; 128 texts and 120,000 tokens per request; 60 s request timeout | config lines 294-299 | n/a (project bound) |

## 4. Amazon S3 Vectors

The storage adapters, batchers and in-memory fakes enforce these limits from
[`modules/storage/src/main/scala/scholarchain/storage/limits/ServiceLimits.scala`](../modules/storage/src/main/scala/scholarchain/storage/limits/ServiceLimits.scala).
That file states (lines 6-10) that every S3 Vectors value marked `verified = true` was read on 2026-11-02 from the
AWS documentation pages it cites.

| Limit | Value | `ServiceLimits` constant | Verified |
|---|---|---|---|
| Vectors per PutVectors request | 500 | `S3VectorsPutBatchMax` | 2026-11-02 |
| Keys per GetVectors request | 100 | `S3VectorsGetBatchMax` | 2026-11-02 |
| Keys per DeleteVectors request | 500 | `S3VectorsDeleteBatchMax` | 2026-11-02 |
| QueryVectors results per page (the code's topK bound) | 100. The service accepts topK up to 10,000 with pagination; the code never follows continuation tokens | `S3VectorsTopKMax` | 2026-11-02 |
| Dimension range (float32) | 1 to 4096 | `S3VectorsDimensionMin`, `S3VectorsDimensionMax` | 2026-11-02 |
| Total metadata per vector | 40,000 bytes (conservative reading of "40 KB") | `S3VectorsTotalMetadataBytes` | 2026-11-02 |
| Filterable metadata per vector | 2,000 bytes (conservative reading of "2 KB") | `S3VectorsFilterableMetadataBytes` | 2026-11-02 |
| Metadata keys per vector | 50 | `S3VectorsMetadataKeysMax` | 2026-11-02 |
| Non-filterable keys per index; key name length | 10; 63 characters | `S3VectorsNonFilterableKeysMax`, `S3VectorsNonFilterableKeyNameMax` | 2026-11-02 |
| Vector key length | 1,024 characters | `S3VectorsKeyMaxLength` | 2026-11-02 |
| Bucket and index name length | 3 to 63 characters | `S3VectorsNameMinLength`, `S3VectorsNameMaxLength` | 2026-11-02 |
| Request payload | 20 MiB (the writer keeps a self-imposed 4 MiB budget per PutVectors) | `S3VectorsRequestPayloadBytes`, `S3VectorsPutPayloadBudgetBytes` | 2026-11-02 |
| Writes per index | 1,000 PutVectors plus DeleteVectors requests per second; 2,500 vectors inserted plus deleted per second | `S3VectorsWriteRequestsPerSecond`, `S3VectorsWriteVectorsPerSecond` | 2026-11-02 |
| Vectors per index | Not recorded in `ServiceLimits.scala` or any other committed file | none | UNVERIFIED (not re-checked in Phase 17) |
| Indexes per vector bucket | Not recorded; the deployment used 10 indexes (two sets of 5) | `smoke-test.json` checks `S3:*` | UNVERIFIED (not re-checked in Phase 17) |

Configured values (project bounds), from [`infra/config/scholarchain-config-course.yaml`](../infra/config/scholarchain-config-course.yaml)
lines 91-96, 254-256 and 335:

| Setting | Value |
|---|---|
| `s3Vectors.dimension` (must equal Terraform `vector_dimension`; validated to 256, 512 or 1024 in `variables.tf` lines 345-354) | 1024 |
| `s3Vectors.distanceMetric` | cosine |
| `s3Vectors.putBatchSize` | 500 |
| `s3Vectors.maxTopK` | 100 |
| `retrieval.vectorLimit` | 50 |
| `ragRuntime.semanticTopKPerIndex` | 5 |
| Vectors actually stored at 10K scale | 10,250 Voyage vectors in the `-v2` indexes ([p15-10k-07 run report](../reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-report.md) "Vector evidence") |

Observed behaviour (not a documented limit): a DeleteIndex call failed with AccessDenied right after the deny statement
in the bucket policy had been removed; the other 9 indexes were deleted in the same second. The cleanup record infers
that the policy change had not yet propagated
([`docs/agent-runs/phase-15/agent-report-147.md`](agent-runs/phase-15/agent-report-147.md) lines 10-13; 2026-11-27).

## 5. Amazon SQS

From `ServiceLimits.scala`. Its lines 212-215 state that the SQS values were read on 2026-11-02.

| Limit | Value | Constant | Verified |
|---|---|---|---|
| Message body size | 1 MiB (1,048,576 bytes) | `SqsMessageMaxBytes` | 2026-11-02 |
| Entries per SendMessageBatch or DeleteMessageBatch; batch payload | 10; 1 MiB | `SqsBatchMaxEntries`, `SqsBatchPayloadMaxBytes` | 2026-11-02 |
| Messages per ReceiveMessage | 10 | `SqsReceiveMaxMessages` | 2026-11-02 |
| Long-poll wait | 20 s | `SqsWaitTimeMaxSeconds` | 2026-11-02 |
| Visibility timeout | 0 s to 12 h (43,200 s) | `SqsVisibilityTimeoutMaxSeconds` | 2026-11-02 |
| Retention | 60 s to 14 days | `SqsRetentionMinSeconds`, `SqsRetentionMaxSeconds` | 2026-11-02 |
| In-flight messages, standard queue | about 120,000 | `SqsInFlightMax` | 2026-11-02 |
| Redrive `maxReceiveCount` upper bound | 1,000, marked `verified = false` in the code | `SqsMaxReceiveCountMax` | UNVERIFIED (not re-checked in Phase 17) |
| Billing chunk | every 64 KB of payload is one request | `SqsBilledChunkBytes` | 2026-11-02 |

Configured values (project bounds): embedding queue `maxReceiveCount` 5, visibility 1,200 s, receive batch 10,
`maxEnqueuePerRun` 20,000 (config lines 165-169); query-job queue `jobMaxReceiveCount` 3, visibility 360 s, receive
batch 2, worker concurrency 2 (config lines 402-407).

## 6. Amazon DynamoDB

`ServiceLimits.scala` lines 11-12 state that the DynamoDB, S3 and Neptune values "[were] recorded in Phase 7 without
access to the pages and [stay] `verified = false`". No later committed file records a re-read.

| Limit | Value used by the code | Verified |
|---|---|---|
| Item size | 400 KiB | UNVERIFIED (not re-checked in Phase 17) |
| Partition key / sort key length | 2,048 / 1,024 bytes | UNVERIFIED (not re-checked in Phase 17) |
| BatchWriteItem requests; TransactWriteItems actions; BatchGetItem items | 25; 100; 100 | UNVERIFIED (not re-checked in Phase 17) |
| Query page size | 1 MiB | UNVERIFIED (not re-checked in Phase 17) |
| Global secondary indexes per table (default quota) | 20 | UNVERIFIED (not re-checked in Phase 17) |
| TTL deletion | asynchronous, typically within days; readers filter on the TTL attribute | UNVERIFIED (not re-checked in Phase 17) |

Configuration that was observed in AWS: 8 tables, on-demand (`billing_mode = "PAY_PER_REQUEST"`,
[`infra/terraform/dynamodb.tf`](../infra/terraform/dynamodb.tf) line 19), every one ACTIVE with point-in-time recovery
enabled (`smoke-test.json` checks S1, 2026-11-26). The p15-10k-07 loaders made about 186,000 store calls with 0
throttles ([p15-10k-07 run report](../reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-report.md)
"Counts" and "Cost estimate"; 2026-11-26).

## 7. Amazon S3

| Limit | Value | Source | Verified |
|---|---|---|---|
| Object key length | 1,024 bytes | `ServiceLimits.S3KeyMaxBytes` (`verified = false`) | UNVERIFIED (not re-checked in Phase 17) |
| User-defined metadata | 2,048 bytes | `ServiceLimits.S3UserMetadataMaxBytes` (`verified = false`) | UNVERIFIED (not re-checked in Phase 17) |
| Bucket tag value characters | letters, digits, spaces and `+ - = . _ : / @` only; other characters are refused at CreateBucket (`InvalidTag`). Local plans, checkov and `terraform validate` do not catch it | [Phase 14 deploy 1 report](../reports/deployments/20261115T194642Z-c5b5694d5024/deployment-report.md) lines 30-35 | 2026-11-15 (observed: 7 buckets refused) |

## 8. Amazon Neptune

| Limit or setting | Value | Source | Verified |
|---|---|---|---|
| Service query timeout per request (project bound) | 5,000 ms (`neptune.queryTimeoutMs`) | config line 78 | n/a (project bound) |
| Cluster parameter `neptune_query_timeout` (server-side backstop) | 20,000 ms | `variables.tf` lines 773-776; [`infra/terraform/neptune.tf`](../infra/terraform/neptune.tf) lines 40-55 | n/a (configured value) |
| Default `neptune_query_timeout` when not set | 120,000 ms | `ServiceLimits.NeptuneDefaultQueryTimeoutMs` (`verified = false`) | UNVERIFIED (not re-checked in Phase 17) |
| Queued loader jobs per cluster | 64 | `ServiceLimits.NeptuneLoaderQueueMax` (`verified = false`) | UNVERIFIED (not re-checked in Phase 17) |
| `ExecuteOpenCypherQuery` has no per-query timeout field | confirmed from the AWS SDK for Java 2.57.6 model | `ServiceLimits.scala` lines 18-27 | Phase 7 (SDK inspection; date not given in the file) |
| Bulk load of the 10K graph on db.t4g.medium (2 vCPU, 4 GiB) | **Failed** with `LOAD_CANCELLED_DUE_TO_ERRORS` (OUT_OF_MEMORY) | [p15-10k-06 run report](../reports/deployments/pipeline-runs/20261125T191648Z-a25f84bf522e-p15-10k-06/run-report.md); `variables.tf` line 729 | 2026-11-25 (observed) |
| Bulk load of the same graph on db.r8g.large (2 vCPU, 16 GiB) | Completed: 195,491 nodes and 491,875 relationships; about 600 s of bulk-load wait | [p15-10k-07 run report](../reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-report.md) "NeptuneLoad" | 2026-11-26 (observed) |
| Instance classes allowed by Terraform validation (project bound) | `db.t4g.medium`, `db.r8g.large` | `variables.tf` lines 728-735 | n/a (project bound) |

## 9. Amazon ECS on AWS Fargate

| Limit or setting | Value | Source | Verified |
|---|---|---|---|
| Service task sizes (project bound) | query-api, graph-api and query-worker 512 CPU units / 1,024 MiB; jobs-api, evidence-api and explain-api 256 / 512 | `variables.tf` lines 664-698 | n/a (project bound) |
| Fargate CPU and memory combinations | The Terraform validation allows 256, 512 or 1,024 CPU units and 512-4,096 MiB in steps of 512, which its error message calls "the Fargate range for at most 1 vCPU" | `variables.tf` lines 676-697 | UNVERIFIED (not re-checked in Phase 17) |
| Pipeline task sizes (project bound) | storage-loader and embed-enqueue 1,024 CPU units / 8,192 MiB; embed-work 1,024 / 2,048 | `course.tfvars` (`pipeline_task_size`) | n/a (project bound) |
| Maximum tasks per service (project bound) | 2 (`max_tasks_per_service`) | `variables.tf` lines 555-558 | n/a |
| query-api autoscaling (project bound) | min 1, max 2; request target 4 per task per minute (`course.tfvars`); CPU target 60 %; scale-out cooldown 60 s; scale-in cooldown 300 s | `variables.tf` lines 568-630; `course.tfvars` | n/a |
| Measured scaling delay | desired count rose 300-420 s after the trigger; scale-in followed load end by 1,029.5-1,149.5 s | [`scaling_delays.csv`](../experiments/p16-evaluation/derived/p16-perf-tables-r1/scaling_delays.csv) (D-scaling, 2026-11-26) | 2026-11-26 (observed) |
| Account-level Fargate vCPU quota | Not read in any committed evidence | none | UNVERIFIED (not re-checked in Phase 17) |

## 10. Amazon EMR

| Limit or setting | Value | Source | Verified |
|---|---|---|---|
| Release label | `emr-spark-8.1.0`; the state machine refuses any other label | `variables.tf` lines 807-811 | 2026-11-08 |
| Selectable applications | `["Spark"]` only; requesting `Hadoop` fails with `ValidationException: Specified application: Hadoop is invalid.` | `infra/terraform/README.md` lines 257-265; [p14-sample-02 run report](../reports/deployments/pipeline-runs/20261117T005933Z-42dd358cf529-p14-sample-02/run-report.md) | 2026-11-17 (observed) |
| Instance type (project bound) | m5.xlarge for primary, core and task nodes (16 GiB) | `variables.tf` lines 829-833 | n/a |
| Managed scaling (project bound) | 1 core node at start; maximum 3 instances, validated to at most 6 | `variables.tf` lines 835-851 | n/a |
| EBS per node (project bound) | 64 GiB gp3, validated to 32-128 | `variables.tf` lines 858-867 | n/a |
| Step timeout and idle termination (project bound) | 60 minutes per EMR step; auto-termination after 3,600 s idle | `variables.tf` lines 869-878 and 891-894 | n/a |
| Entity-resolution JVM heap on the primary node (project bound) | 6 GiB for the samples and 10K inputs, 12 GiB for 50K (which needs a larger primary) | `variables.tf` lines 927-934 | n/a |
| Observed primary-node limit | a 10 GiB ER heap on the 16 GiB m5.xlarge primary ended in SIGTERM (ret 143) from an instance-controller restart under memory starvation | [`docs/incidents/2026-11-24-p15-10k-01-er-step-failure.md`](incidents/2026-11-24-p15-10k-01-er-step-failure.md) (Addendum A) | 2026-11-24 (observed; trigger UNVERIFIED in the incident) |
| EC2 On-Demand vCPU quota of the account | Not read in any committed evidence | none | UNVERIFIED (not re-checked in Phase 17) |

## 11. AWS Step Functions

| Limit or setting | Value | Source | Verified |
|---|---|---|---|
| Pipeline execution timeout (project bound) | 750 minutes in `course.tfvars`; Terraform validates 10-750 | `variables.tf` lines 880-887; `course.tfvars` | n/a |
| Maximum Standard workflow duration | one year | `infra/terraform/README.md` lines 891-892 | UNVERIFIED (not re-checked in Phase 17) |
| Bounded-pipeline script wait (project bound) | 770 minutes by default (`--max-wait-minutes`) | [`scripts/README.md`](../scripts/README.md) script table | n/a |

## 12. API throttles and quotas that the runs hit

| What happened | Limit involved | Evidence | Date |
|---|---|---|---|
| EmbedWork failed with 35 dead letters after Titan throttling | Titan V2 on-demand 60 requests per minute (L-26C560CE) | [p15-10k-04 run report](../reports/deployments/pipeline-runs/20261124T203451Z-e254e0bd2126-p15-10k-04/run-report.md) | 2026-11-24 |
| 497 Bedrock InvocationThrottles with one embedding worker | same Titan quota | `infra/terraform/README.md` line 2302 (run p14-sample-08) | 2026-11-18 |
| Experiment D redesigned to stay under the Haiku quota | L-CCA5DF70, 10 per minute | `decision-04-d-quota.md`; D-load and D-scaling ran with 0 throttles ([`experiments/README.md`](../experiments/README.md) manifest table) | 2026-11-26 |
| Read-only inspection refused `sqs GetQueueUrl` | not an AWS limit: a guard over-block (URL-returning operation) | [deployment report](../reports/deployments/20261126T075813Z-b4ac4421c8a4/deployment-report.md) "Health, alarms and Neptune" | 2026-11-26 |
| Several read-only checks were KMS-denied (ListVectors, artifact-registry GetItem, execution history) | read-only principal lacks `kms:Decrypt` on the data key (by design) | p15-10k-07 run report "Vector evidence" and "NeptuneLoad" | 2026-11-26 |

## 13. Project bounds that refused real inputs

These are not AWS limits. They are listed because two pipeline runs failed on them.

| Bound | Value now | Failure it caused | Source |
|---|---|---|---|
| `storageRuntime.load.maxRecords` | 1,500,000 (was 1,000,000, and 100,000 before that) | p15-10k-03 refused 1,065,082 export records (2026-11-24); p15-10k-05 refused 1,200,213 at NeptuneLoad (2026-11-25) | config lines 125-139; the two run reports under [`reports/deployments/pipeline-runs/`](../reports/deployments/pipeline-runs/) |
| `embedding_max_export_records_by_input` | samples 0, 10k 1,500,000, 50k 2,500,000 | (bounds the export above) | `course.tfvars` |
| API request body / question length | 65,536 bytes / 2,000 code points | none recorded | config lines 379 and 395 |
| Query time limits | min 23,000 ms, default 25,000 ms, max 45,000 ms; ALB idle timeout 130 s | Phase 14 deploys 3 and 4 abstained on the smoke query (`OUTPUT_INVALID`, retry skipped because the deadline would be exceeded) before these values were raised | config lines 344-362 and 396-398; [`infra/terraform/ingress.tf`](../infra/terraform/ingress.tf) line 24; [Phase 14 deploy 3 report](../reports/deployments/20261119T013909Z-539dba9b5dc2/deployment-report.md) |
| explain-api time limit | 6,000 ms (was 2,500 ms) | 504 TIMEOUT failed the Phase 15 deploy 3 smoke test | config lines 460-474; [`docs/incidents/2026-11-24-deploy3-explain-504.md`](incidents/2026-11-24-deploy3-explain-504.md) |
| Graph query bounds | `retrieval.graphLimit` 100, `maxPathDepth` 6 | none recorded | config lines 254-256 |
| Monthly AWS Budget | USD 25, notifications at 50 % and 80 % of actual spend | the human accepted exceeding it (`decision-02-budget-runs.md` item 1) | `variables.tf` lines 68-74; [`infra/terraform/foundation.tf`](../infra/terraform/foundation.tf) lines 337-347 |

## 14. What a redeploy must re-check

These rows have no committed AWS evidence, or their evidence is older than the destroyed environment:

1. Every row marked UNVERIFIED above: DynamoDB, S3, Neptune default timeouts and loader queue, S3 Vectors vectors per
   index and indexes per bucket, Fargate combinations, account vCPU quotas, the Step Functions maximum duration, and
   in-Region Haiku quotas.
2. The Bedrock quotas (last read 2026-11-26) and the Voyage tier (read 2026-11-24).
3. Neptune engine and instance-class availability (last read 2026-11-26) and the EMR release label (2026-11-08).

The deployment path in [`docs/runbook.md`](runbook.md) section 2 starts with a reviewed plan. The plan does not
check quotas, so these reads are a manual step before approval.
