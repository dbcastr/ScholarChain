# Phase 12, review report 01: code-reviewer (initial review)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Phase 12 adversarial read-only review of infra/** and scripts/** (Terraform, EMR scripts, operational scripts), the plan summaries, and infra-engineer report 01.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN: Read-only commands only: git status/diff, find, grep, wc, cat, jq on plan summary.json and metadata.json, grep on plan.txt and plan.log for secrets. I read every Terraform, EMR and script file plus the module code the infrastructure must serve. I did not read binary plans or state, and I ran nothing that writes.
TEST RESULTS: Not run (the reviewer is read-only). The orchestrator observed shellcheck and bash -n passing on all scripts; I relied on that and did not repeat them.
VALIDATION RESULTS: Plan counts match the plan files. Defaults: 252 add, 0 change, 0 destroy, 0 replace, 0 stateful deletions, 30 IAM changes, 0 high-cost creations. All toggles: 308 add, 0 replace, 21 high-cost creations, 30 IAM changes. No .tf or script file is newer than the last plan. The plan text holds no e-mail address; the SNS endpoint shows as "(sensitive value)". The 13 checkov skip annotations expand to 28 resource skips, matching the report.

VERDICT: REQUEST_CHANGES (4 major findings)

FINDINGS (severity | file:line | failure input | expected impact | owning agent)

1. major | infra/terraform/data_lake.tf:139-155 (statement DenyNonKmsObjectEncryption)
- Failure input: any PutObject that does not send `x-amz-server-side-encryption`. The condition is `StringNotEquals s3:x-amz-server-side-encryption = aws:kms`. Under IAM rules, a negated operator whose key is absent from the request evaluates to true, so the Deny matches. The comment at lines 139-140 ("a request without the header gets the bucket default") is wrong.
- Concrete failures:
  - scripts/run-bounded-pipeline.sh:215: `aws s3 cp` with no `--sse aws:kms`, so every jar and config upload gets AccessDenied (exit 40).
  - infra/emr/steps/scholarchain-stage.sh:79-81: `record` uses `aws s3 cp` with no `--sse`, so every stage dies with exit 5 after its work succeeds, and the pipeline always fails.
  - modules/storage/.../aws/S3ObjectStore.scala:56-66: putIfAbsent sets no SSE, so every future loader write is denied (semantic text, Neptune load files, reject records).
  - EMRFS writes are fine (the security configuration sets SSE-KMS), and so are aws_s3_object resources (kms_key_id).
- Expected impact: the cloud pipeline and storage loading cannot complete.
- Fix: deny only when the header is present and differs, by adding `Null s3:x-amz-server-side-encryption = false` to the same statement, or drop the statement and rely on default encryption.
- Owner: infra-engineer

2. major | scripts/deploy.sh:81-99 and scripts/run-bounded-pipeline.sh:147-156 (with scripts/lib/common.sh:111-118)
- Failure input: any real approval. The checks require all of the following at once:
  - the plan was made at HEAD from a clean tree (deploy.sh:81, 83);
  - the approval record is committed and unmodified at HEAD (deploy.sh:92);
  - the record contains `git_sha: <HEAD>` (deploy.sh:98; run-bounded-pipeline.sh:156);
  - the record contains the checksum of a plan made at HEAD (deploy.sh:99).
- A commit cannot contain its own SHA. A record committed after planning moves HEAD, so the plan's git_sha no longer equals HEAD.
- Expected impact: the deploy path and cloud pipeline runs always refuse. They fail closed, but Phase 14 is unusable.
- Fix: compare the record's git_sha with the plan metadata's git_sha. Require HEAD to descend from it, with a diff limited to the approval record path (for example docs/agent-runs/**).
- Owner: infra-engineer

3. major | infra/terraform/iam.tf:121 (query-api sqs_send) and iam.tf:166-167 (query-worker)
- Failure inputs:
  - query-api readiness calls `queue.verify()` (Composition.scala:231). verify reads attributes of the job DLQ (QueryJobQueue.scala:449-454), but query-api has `sqs:GetQueueAttributes` only on the job queue. Result: AccessDenied, and /readyz is permanently not-ready.
  - query-worker copies a malformed job to the DLQ with SendMessageBatch (QueryJobQueue.scala:280, 392). The worker has `sqs:SendMessage` only on the job queue. Result: AccessDenied, logged as "dead-letter copy failed", and the message lingers until SQS redrive.
- Expected impact: the IAM does not match the SDK calls of the code it serves (gate criteria 2 and 7). Readiness is wrong for query-api.
- Fix: add the DLQ ARN to query-api's GetQueueAttributes and to query-worker's SendMessage.
- Owner: infra-engineer

4. major | scripts/smoke-test.sh:182-188
- Failure input: `probe_id="smoke-<epoch>"` does not match the JobId grammar `job-[0-9A-Za-z][0-9A-Za-z-]{0,63}` (core StableIds.scala:669). JobService.scala:31-35 therefore returns INVALID_REQUEST 400, not 404, so H2 fails on every healthy deployment when SCHOLARCHAIN_SMOKE_API_KEY is set.
- Expected impact: deploy.sh:204-217 treats this as a failed verification and automatically rolls back a healthy deployment.
- Fix: use `job-smoke-<epoch>`.
- Owner: infra-engineer

5. minor | scripts/rollback.sh:63-73
- Failure input: `--from-deploy <id>` is "authorized" by comparing it with deploymentId read from the same state file, so anyone can pass the ID from the file. Nothing checks that the deployment actually failed or is the caller's in-progress deployment (for example deployment.json result STARTED). SCHOLARCHAIN_ROLLBACK_APPROVAL is the same public ID.
- Expected impact: the manual-approval gate can be bypassed at script level. The permission prompt (`ask`) on rollback.sh is the only real control.
- Owner: infra-engineer

6. minor | scripts/deploy.sh:131
- Failure input: `sc_tf output -json 2>/dev/null || printf '{}'`. If reading the state fails (permissions, backend), the script continues silently as a "first deployment" and records no services in pre-deploy-state.json.
- Expected impact: a failed verification then ends with "no previous revision" instead of rolling back. This is fail-quiet.
- Owner: infra-engineer

7. minor | infra/terraform/emr.tf:136-145
- Failure input: the bootstrap_action args of aws_emr_cluster.standing include var.image_tag, and bootstrap_action forces replacement. With enable_emr=true, every plan at a new commit replaces the standing cluster (HDFS lost). plan.sh lists it as a stateful replacement.
- Expected impact: a replacement on every commit that no code comment or README text explains (gate criterion 1).
- Owner: infra-engineer

8. minor | infra/terraform/iam.tf:817-821
- Failure input: release_deployer has `ecs:UpdateService` on every service in the cluster with no restriction. It can change desiredCount, the capacity provider or the network configuration outside Terraform and above max_tasks_per_service.
- Expected impact: an expensive-scale-change bypass for the deployment principal. The policy states it is meant only for task-definition rollback.
- Owner: infra-engineer

9. minor | infra/terraform/iam.tf:659-669
- Failure input: PutManagedScalingPolicy and PutAutoTerminationPolicy apply to every EMR cluster in the account with no `aws:ResourceTag/Project` condition. PassEmrRoles has no `iam:PassedToService` condition.
- Expected impact: broader than needed.
- Owner: infra-engineer

10. minor | scripts/run-bounded-pipeline.sh:93-98
- Failure input: an env file line such as `SCHOLARCHAIN_X=$(any command)` passes the prefix-only regex, and `source` then executes it.
- Expected impact: the "--local makes no cloud calls, guaranteed" claim is overstated. Parse NAME=value lines instead of sourcing them.
- Owner: infra-engineer

11. nit | scripts/cleanup.sh:106-114 and cleanup.sh:151-155
- T4 counts only current object versions, but force_destroy on versioned buckets deletes noncurrent versions too, so the inventory understates the data destroyed.
- X2 builds its plan from course.tfvars only, so tiers that were enabled by a recorded -var override are destroyed already in X2, without a pause between plan and apply. A human runs it.
- Owner: infra-engineer

12. nit | infra/terraform/variables.tf:391-395 and variables.tf:227
- max_tasks_per_service, service_cpu, service_memory and the DynamoDB maxima have no validation bound, unlike the EMR and Neptune bounds.
- The ingress CIDR check rejects only the literal 0.0.0.0/0; 0.0.0.0/1 plus 128.0.0.0/1 pass. The CKV2_AWS_28 skip rationale relies on this check.
- Owner: infra-engineer

UNVERIFIED (could not prove from files alone):
- data_lake.tf:81-88 and 108-110: the logs bucket has two rules with empty filters that both carry AbortIncompleteMultipartUpload. S3 may reject this at apply ("overlapping prefixes ... same action type").
- network.tf:219-225: the Neptune security group has no egress rule, and Terraform removes the default egress at creation. It is unknown whether Neptune bulk-loader traffic to the S3 gateway endpoint needs security-group egress.
- iam.tf:579-588: EMR LocalDiskEncryption with AwsKms may make direct KMS calls from the instance role. The kms:ViaService condition (s3, ec2) would deny them.
- iam.tf:397-405: the rds.amazonaws.com trust has no aws:SourceAccount condition. I did not confirm whether Neptune supports confused-deputy conditions for loader roles.
- observability.tf:2 and README.md:73: the CloudWatch free tier is 10 alarm *metrics*. The metric-math alarms (5 and 6 metrics) and the two Metrics Insights alarms likely total about 25-30, so roughly USD 1.5-2/month more than the table. Still within USD 25.
- Plan checksums were not recomputed (reading binary plans is out of scope).

VERIFIED AS CORRECT
- Gate 4 (capacity): every toggle defaults to off in variables.tf and course.tfvars, and ECS desired counts are 0. The EMR maximum is <=6 (default 3), Neptune readers <=1, serverless <=16 NCU, and DynamoDB is capped at 400 read and 400 write request units. The README totals are plausible; the toggle arithmetic checks out.
- Gate 3 (nothing public): every bucket has a public-access block, and the bucket, SQS and vector policies contain only Deny statements plus log-delivery service principals. Neptune is private in subnets with no route. Security groups are chained by role. The ALB is HTTPS-only and limited to allowed CIDRs.
- Gate 5 (secrets): the API-key secret is referenced by ARN only, with no value. No e-mail address or account ID is committed (only placeholders).
- Gate 9 (ownership): no tracked file changed; all new files are under infra/**, scripts/** and docs/agent-runs/**.
- Contracts that match:
  - DynamoDB keys, GSIs, projections and TTL match TableDesigns.scala.
  - The five vector index names, 1024 dimensions, cosine metric and the non-filterable keys match VectorModel.scala and the example config.
  - The SCHOLARCHAIN_* environment variables injected into ECS match the non-test variables the modules read.
  - The ECS commands match the six objects in Mains.scala.
  - The EMR step entry points and flags match PipelineDriver, ResolveCli and GraphAnalyticsJob.
  - Queue visibility, receive counts and DLQ retention satisfy QueryJobQueue.verify.
- Checkov skips: every justification is accurate and acceptable for the course. CKV_AWS_18 on the state bucket ("CloudTrail covers") is weak but acceptable.

BLOCKED-ON ITEMS (assessment)
1. Config file missing from the services image.
- Blocks Phase 12? No. enable_services is false, so no task runs. It blocks any enable_services deployment in Phase 14.
- Owner: build-engineer (packaging/services/Dockerfile), after the human assigns ownership of the deployment config file. That file must use ports 8081-8085 and the SQS values Terraform sets.
2. No loader or embedding entry points.
- Blocks Phase 12? No; defer. It blocks end-to-end loading.
- Owners:
  - storage-engineer: entry points for the Neptune bulk-load planner (NeptuneLoadPlanner), MetricsLoader, ResearcherNameIndexLoader and VectorLoader.
  - rag-engineer: the embedding worker entry point. It must compose storage's EmbeddingWorker (which lives in modules/storage) with rag's BedrockEmbedder, and rag is the module allowed to depend on both.
- infra-engineer then adds the loader task definitions and state-machine states. Finding 1 must be fixed first.
3. Missing dependency-level logs.
- Blocks Phase 12? No; defer. The S3 Vectors client metric gap is disclosed.
- Owner: service-engineer.
4. Raw-zone layout mismatch.
- Blocks Phase 12? No. It must be resolved before the first cloud pipeline run.
- Owners: the human decides the canonical layout; then dataset-engineer (manifest) with hadoop-engineer (inputs), plus storage-engineer if S3Layout changes. infra-engineer then updates the hadoop_input_prefix default.
5. Guard blocks checks on gated scripts.
- Blocks Phase 12? No. The orchestrator's shellcheck and bash -n runs cover this phase.
- Owner: factory-engineer, with human ratification. Also reconcile the settings deny on cleanup.sh with docs/agents.md, which says deploy-engineer produces the --dry-run inventory.

ASSUMPTIONS: IAM condition semantics for absent keys are as AWS documents them. aws_emr_cluster bootstrap_action forces replacement. ApiError INVALID_REQUEST maps to 400 (ApiError.scala:13).
RISKS: The findings marked UNVERIFIED could each surface at apply or first run in Phase 14.
MANUAL ACTION REQUIRED: none from the reviewer.
BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: The orchestrator routes findings 1-12 to infra-engineer, then I re-review after repair. The BLOCKED-ON items go to their named owners in later phases.
```
