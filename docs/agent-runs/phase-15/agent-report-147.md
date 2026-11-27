# Phase 15 agent report 147: deploy-engineer, cleanup after-inventory (work order 131, prompt-only)

Archived by the orchestrator on 2026-11-27, condensed from the agent's final report.

## Cleanup sequence (human-executed)
1. **First run, 20261127T004812Z:** `cleanup.sh --execute`, at HEAD c32f8f4. X2 refused it (exit 80) because of ECS task-definition normalization drift. Nothing was applied. The fix went through work orders 128 and 130, with review-report-43 APPROVE; the human committed it as a0acffc.
2. **Second run, 20261127T041036Z:** `cleanup.sh --execute`.
   - X1 found nothing to stop.
   - X2 applied, with 9 tolerated task-definition replacements.
   - X3 destroyed 347 of 350 addresses (the VPC was last), then failed with exit 30. `s3vectors:DeleteIndex` on collaboration-community-v1 hit AccessDenied, "explicit deny in a resource-based policy". X2 had already removed the deny statement (cleanup-mode-apply.log:84-85), and X3 had destroyed the policy (destroy-apply.log:267-271). The other 9 indexes were deleted in the same second. **Inference:** the policy change had not yet propagated.
   - X4 did not run.
3. **Human's targeted destroy**, run in their own terminal: `terraform destroy -var-file=environments/course.tfvars -var cleanup_mode=true` with `-target` on `aws_s3vectors_index.this["communities"]`, `aws_s3vectors_vector_bucket.semantic` and `aws_kms_key.data`. Output tail: "Destroy complete! Resources: 3 destroyed."
   - **Why not re-run cleanup.sh --execute:** X2 plans the full configuration with cleanup_mode=true and refuses only deletes. Against the near-empty state it would have planned, and applied, the re-creation of all 347 destroyed resources. Follow-up for infra-engineer, below.

## Vector count, recorded before deletion (orchestrator, answering the human)
- **10,250 Voyage -v2 vectors**, written by p15-10k-05 EmbedWork with 0 failures (agent-report-85:37). By type: researcher-profile 7,016, work-summary 1,230, community 1,025, institution 512, topic 419, path 48.
- p15-10k-07, the served run, refreshed the same 10,250 vectors (identical selectedChunkIdsSha256) and wrote none (agent-report-109:34, agent-report-92:19).
- **Cross-check:** experiment C's SQS metrics show 10,250 messages sent, received and deleted.
- **Not counted:** per-index counts were never observed (ListVectors is KMS-denied for the read-only profile). No count is recorded for the Titan -v1 indexes.

STATUS: COMPLETE
OWNER: deploy-engineer

## After-inventory
- **Command:** `scripts/cleanup.sh --env course --dry-run --var-file infra/terraform/environments/course.tfvars` (exact form). Result: RESULT PASS.
- **Evidence:** reports/deployments/cleanup/20261127T044752Z/:
  - inventory-before.txt, which is the after-inventory;
  - init.log;
  - inventory-after-summary.md.
- **Preflight:** HEAD a0acffc. The tree had one untracked evidence directory (20261127T041036Z), recorded as a deviation; the dry-run makes no changes.
- **T1 state:** 0 managed resources (4 data sources).
- **T3-T7:**
  - no EMR cluster or execution;
  - all 8 data buckets and the vector bucket absent;
  - Neptune, DynamoDB, S3 Vectors, ECR and S3 at 0;
  - no ACM certificate or API records;
  - no stack VPC.
  - **T2 (tagging API):** stale entries, each confirmed gone by a live call.
- **Live read-only checks (aws-mcp):**
  - KMS data key d1e38f78: PendingDeletion, DeletionDate 2026-12-04T04:43:36Z.
  - S3 Vectors: 0 buckets.
  - ECS: 0 clusters and 0 services; 243 ACTIVE task definitions (9 families x 27, kept by skip_destroy, free).
  - **All 0:** ELBv2, Neptune (snapshots included), DynamoDB, ECR, Secrets Manager (none pending deletion either), alarms, SQS, Step Functions, active EMR clusters and ACM.
  - Route 53: only NS and SOA records remain.

## Classification
- **(a) Kept on purpose, about $1.50/month:**
  - the state bucket, about 39 MB;
  - the bootstrap state KMS key f37313a1, $1/month;
  - the hosted zone, $0.50/month plus the domain renewal;
  - the data key while it is pending deletion; whether that bills is unverified, at most about $0.23;
  - the 243 task definitions, $0.
  - There is no lock table: the backend uses S3-native `use_lockfile`.
- **(b) Still billing, needs human action:** none.
- **(c) Other:**
  - The Container Insights log group /aws/ecs/containerinsights/scholarchain-course-cluster/performance. ECS created it outside Terraform; retention is 1 day, 8.9 MB, about $0.
  - The IAM user/role principal "ScholarChain", created by the human 2026-11-15. It is the decision-17 run principal. $0.
  - The Step Functions-managed EventBridge rule. $0.
  - **Pre-project items, outside scope:** stopped t2.micro i-05030e561fa1d8c2e (2024-12-19) with its 8 GiB gp3 volume, about $0.64/month; fs-daniel-bucket.

## Disclosures by the agent
- A `grep -rln skip_destroy infra/terraform` also scanned infra/terraform/bootstrap/state-backend/terraform.tfstate. Only the file name was printed, but a state file was read by the tool.
- Two aws-mcp scripts were refused by the guard (a variable service name, and an un-imported datetime). Neither made any call, and both were rewritten in the form the guard allows.

## Follow-ups
1. **infra-engineer: refuse creates in X2.** X2 should refuse any create that is not half of a tolerated task-definition replacement, so that re-running `--execute` after a partial X3 cannot rebuild the stack. Document the partial-destroy recovery: the targeted destroy used here, or a `--resume-destroy` mode.
2. **infra-engineer:** manage the Container Insights log group in Terraform, or have cleanup delete it.
3. **Documentation (Phase 17):**
   - task definitions are kept by skip_destroy (infra/terraform/README.md about lines 2648 and 2679, cleanup.sh "kept on purpose");
   - the S3 Vectors policy propagation race.
4. **Orchestrator:** re-query Cost Explorer on or after 2026-11-28.
