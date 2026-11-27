# Cleanup after-inventory: environment course (577638354140, us-east-1)

Owner: deploy-engineer. Work order 131 (Phase 15). Written 2026-11-27 (UTC).

## Context

- Execute run: `reports/deployments/cleanup/20261127T041036Z/`. X2 applied. X3 destroyed 347 of 350 addresses, then exited 30 on S3 Vectors `DeleteIndex` (collaboration-community-v1, AccessDenied). X4 (inventory-after) never ran.
- The human then ran a targeted destroy of the 3 remaining addresses (`aws_s3vectors_index.this["communities"]`, `aws_s3vectors_vector_bucket.semantic`, `aws_kms_key.data`). The work order reports the result as "Destroy complete! Resources: 3 destroyed." deploy-engineer did not see that output.
- This directory holds the after-inventory. `inventory-before.txt` here was written by `scripts/cleanup.sh --env course --dry-run --var-file infra/terraform/environments/course.tfvars` at 2026-11-27T04:47:55Z (RESULT PASS, nothing changed). The script names its only inventory file "before", but in this run it serves as the after-inventory.

Repository state at the time: HEAD `a0acffcba731e7bbdf55852d2b18c7a288d96b2c`. The tree was not clean: `reports/deployments/cleanup/20261127T041036Z/` was untracked, and now this directory is too. Both are evidence in deploy-engineer territory.

## Dry-run result (inventory-before.txt in this directory)

- **T1 Terraform state:** only the 4 data sources remain (`aws_caller_identity`, `aws_iam_policy_document.kms_data`, `aws_partition`, `aws_region`). There are **0 managed resources** in state.
- **T3:** no active EMR cluster and no running pipeline execution.
- **T4:** all 8 data buckets and the vector bucket show as absent.
- **T5:** Neptune, DynamoDB, S3 Vectors, ECR, S3 and Other show 0. KMS shows 1 (the data key, now pending deletion).
- **T6:** no ACM certificate for the API hostname, and no records left for that hostname. The zone is kept.
- **T7:** the stack VPC is absent.
- **T2/T5 caveat:** T2 comes from the Resource Groups Tagging API, which keeps entries for deleted resources for a while. It still lists these, all with tags Project=scholarchain and Environment=course:
  - 13 EMR clusters
  - ECS tasks, services and the cluster
  - 1 security group and its rules
  - 2 VPC endpoints
  - the NAT gateway
  - the flow log
  - 243 task-definition revisions

  Each of these was checked with a live read-only API call (below). Apart from the task definitions, **none of them still exists**.

## Live read-only checks (aws-mcp, us-east-1)

| Check | Result |
|---|---|
| KMS DescribeKey d1e38f78-5340-4ce6-8d89-8f409c292bf8 | KeyState **PendingDeletion**, Enabled false, DeletionDate **2026-12-04T04:43:36Z** |
| KMS DescribeKey f37313a1-17c5-45ba-a4f0-23fda6e0bf4e (alias/scholarchain-tfstate) | Enabled, "scholarchain Terraform state" (bootstrap) |
| S3 Vectors ListVectorBuckets | 0 buckets |
| ECS ListClusters / ListServices (scholarchain-course-cluster) | 0 clusters / 0 services |
| ECS ACTIVE task definitions | 9 families x 27 revisions (1..27) = 243: evidence-api, explain-api, graph-api, jobs-api, pipeline-embed-enqueue, pipeline-embed-work, pipeline-storage-loader, query-api, query-worker |
| ECS application-autoscaling scalable targets | 0 |
| EC2 VPCs | only the default VPC vpc-08f2ea480be70a1cb |
| EC2 NAT gateways | nat-07e966224cd244bbd (scholarchain-course-nat), state **deleted** |
| EC2 Elastic IPs | 0 |
| EC2 VPC endpoints | 0 |
| EC2 flow logs | 0 |
| EC2 security groups | default and launch-wizard-1, both in the default VPC |
| EC2 ENIs | eni-05f2beea73a2b4781 (default VPC, the stopped instance's interface) |
| EC2 instances (not terminated) | i-05030e561fa1d8c2e, t2.micro, **stopped**, Name "1st", launched 2024-12-19, no public IP |
| EBS volumes / snapshots | vol-0f258abb57426b54f, gp3 8 GiB, in-use (created 2024-12-18) / 0 snapshots |
| ELBv2 load balancers / target groups | 0 / 0 |
| Neptune clusters / instances / cluster snapshots | 0 / 0 / 0 |
| DynamoDB tables | 0 (no state lock table exists: the backend uses `use_lockfile = true`, S3-native locking) |
| S3 buckets | scholarchain-tfstate-577638354140-us-east-1 (about 39 MB, versioned); fs-daniel-bucket (created 2025-05-14, 30 bytes) |
| ECR repositories | 0 |
| Secrets Manager ListSecrets (IncludePlannedDeletion) | 0 entries, including none pending deletion |
| CloudWatch log groups | /aws/ecs/containerinsights/scholarchain-course-cluster/performance (retention 1 day, 8.9 MB stored) |
| CloudWatch alarms / dashboards | 0 / 0 |
| SQS queues | 0 |
| SNS topics | 0 |
| Step Functions state machines | 0 |
| EMR active clusters / security configurations | 0 / 0 |
| ACM certificates | 0 |
| Cloud Map namespaces | 0 |
| Lambda functions | 0 |
| IAM roles containing "scholarchain" | `ScholarChain` (path /, created 2026-11-15, no tags, no description); no customer-managed policies |
| EventBridge rules | StepFunctionsGetEventsForECSTaskRule (ManagedBy states.amazonaws.com) |
| Route 53 zone Z0575830390C9CIRGE45K | records: scholarchaindcast24.click. NS, scholarchaindcast24.click. SOA (only). One hosted zone in the account. |

## Classification and residual monthly cost

Prices are us-east-1 list prices from memory; they were not checked against the pricing API in this run.

### (a) Expected keep

| Item | Est. monthly cost |
|---|---|
| State bucket scholarchain-tfstate-577638354140-us-east-1 (about 39 MB) | < $0.01 |
| State KMS key f37313a1 (bootstrap) | $1.00 |
| Data KMS key d1e38f78, pending deletion until 2026-12-04T04:43:36Z | <= $0.23 for the remaining window, then $0. Whether keys are billed while pending deletion is UNVERIFIED. |
| Hosted zone scholarchaindcast24.click (NS and SOA only) and the domain | $0.50, plus the annual domain renewal |
| 243 ACTIVE task-definition revisions (skip_destroy) | $0 |
| State lock table | Does not exist (S3-native lockfile); nothing to keep |

### (b) Still billing, needs human action

None. No ScholarChain resource that bills by the hour or by capacity is left (no NAT, EIP, ALB, Neptune, EMR, ECS, VPC endpoint, DynamoDB or S3 Vectors).

### (c) Other

| Item | Origin | Est. monthly cost |
|---|---|---|
| Log group /aws/ecs/containerinsights/scholarchain-course-cluster/performance | Created automatically by ECS Container Insights, outside Terraform, so X3 does not remove it. Retention is 1 day, so the stored data drains to near zero. | about $0.00 (8.9 MB x $0.03/GB). The empty group is free. Optional human delete. |
| IAM role `ScholarChain` | Created 2026-11-15, untagged, not a Terraform name (stack roles are scholarchain-course-*). Probably a human-created principal (read-only or deploy); inference. | $0. Human to confirm keep or remove. |
| EventBridge rule StepFunctionsGetEventsForECSTaskRule | Managed rule that Step Functions creates for ECS .sync integrations | $0 |
| EC2 i-05030e561fa1d8c2e (t2.micro, stopped, "1st"), vol-0f258abb57426b54f (gp3 8 GiB), eni-05f2beea73a2b4781, SG launch-wizard-1 | Launched 2024-12-19, before ScholarChain, in the default VPC; not a ScholarChain resource | about $0.64 (EBS 8 GiB x $0.08); the stopped instance itself is $0. Human decision; out of cleanup scope. |
| S3 bucket fs-daniel-bucket (30 bytes) | Created 2025-05-14; not ScholarChain | about $0.00 |
| Default VPC and default security group | AWS account defaults | $0 |
| NAT gateway nat-07e966224cd244bbd, state deleted | Leftover record of the destroyed NAT; it ages out | $0 |
| Tagging-API entries for 13 EMR clusters, ECS tasks, services and cluster, SG rules, VPC endpoints, flow log | Stale index entries; the live APIs show none of them exists | $0 |

**Residual totals:** about $1.50/month expected keep (state key and hosted zone), plus at most about $0.23 for the data key until 2026-12-04. Category (b) is $0. Category (c) is about $0.64/month, all of it the 2024 EC2 volume, which is not ScholarChain.

## Notes for the human

- The X3 failure and the targeted destroy that followed closed the run: Terraform state now holds no managed resource. X4 never ran inside the execute run. This directory's dry-run, together with the live checks above, stands in for it.
- The Container Insights log group survives cleanup because ECS creates it outside Terraform. Whether to manage it in Terraform or add it to cleanup is infra-engineer's decision.
- The data KMS key can be recovered (CancelKeyDeletion) until 2026-12-04T04:43:36Z. After that, any data encrypted with it, including backups or exports, cannot be read.
