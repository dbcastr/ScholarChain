# Deployment report: Phase 14 deploy 3 (patched-image redeploy, course), 20261116T192811Z-21b601a6fb0b

Author: deploy-engineer. Result: **SUCCEEDED (deploy.sh exit 0, deployment.json `result: SUCCEEDED`).** The patched services image was pushed as a single linux/amd64 OCI image manifest. The approved plan applied (`9 added, 1 changed, 9 destroyed`), and all 39 smoke checks passed, including `R2:scan` (scan COMPLETE, 0 CRITICAL). No rollback was needed. Services and ingress stay off, so nothing had to stabilize and the HTTP and H3 checks were skipped by design.

## Command

```
scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261116T192256Z-defaults --approval-record docs/agent-runs/phase-14/plan-approval-3.md
```

The script exited 0. Final line: `==> [deploy] RESULT PASS deployed 21b601a6fb0b7ff0562f7b47f7e6ff8a02a86e42 (HEAD b94404f29c07f68b7032d24559fa3de531932e0b) to course (577638354140/us-east-1); evidence reports/deployments/20261116T192811Z-21b601a6fb0b`. The run started at 19:28:11Z, and deployment.json was last written at 2026-11-16T19:30:28Z.

## Preflight (deploy-engineer checked these before the run; deploy.sh gates 1 to 5 then passed)

| Item | Value | Matches approval |
|---|---|---|
| Working tree | `git status --porcelain` was empty before the run | yes |
| HEAD | b94404f29c07f68b7032d24559fa3de531932e0b. `git diff --stat 21b601a..HEAD` shows only `docs/agent-runs/phase-14/plan-approval-3.md` | yes (gate 4: "HEAD b94404f = approved commit 21b601a plus only the approval record") |
| Approved commit | 21b601a6fb0b7ff0562f7b47f7e6ff8a02a86e42, equal to the plan metadata git_sha and to image_tag | yes |
| Plan checksum | sha256(plan.tfplan) = 327766408b9d08dca497220045e8ce10a67c143bf834962b7c6d282610498db6, equal to plan.sha256, the metadata and the record | yes |
| Plan | Backend s3, variant defaults, tree_dirty false, placeholder_email false. 0 add / 3 change / 0 destroy / 9 replace. No stateful actions and no high-cost creations. IAM: 2 role-policy updates. Terraform 1.17.1, AWS provider 6.72.0 | yes |
| Account | 577638354140. The gate 5 STS check and allowed_account_ids both passed; the aws-mcp read-only STS check also returned 577638354140 | yes |
| Region / environment | us-east-1 / course | yes |
| Cost bound | USD 20, approved_by Daniel | recorded |
| Local image | `scholarchain-services:21b601a6...`, ID sha256:a626c4e489327fc89ead2650004ada73d5249bcd5ad57c912a129aa11238fd32, linux/amd64 | present |

## What happened

1. Pre-deployment state: pre-deploy-state.json records cluster `scholarchain-course-cluster`, previousImageTag `2c20dbd8335191f45b2bab41834b529021f8aafa` and `services: {}`, so there was no running-service rollback target.
2. Image push: the image went to `577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services:21b601a6fb0b7ff0562f7b47f7e6ff8a02a86e42`. The pushed digest is `sha256:a626c4e489327fc89ead2650004ada73d5249bcd5ad57c912a129aa11238fd32` (manifest size 2003), pushed at 2026-11-16T19:28:29Z. The digest equals the local image ID.
3. `terraform apply` of the approved plan file: `Apply complete! Resources: 9 added, 1 changed, 9 destroyed.` The 9 task definitions were replaced as revision 2. Because of skip_destroy, revision 1 of each family stays ACTIVE (verified below). `aws_sfn_state_machine.pipeline` was modified in place.
4. The plan listed 3 in-place updates, but the apply reported 1 changed. `aws_iam_role_policy.pipeline_states` and `aws_iam_role_policy.pipeline_operator` showed `(known after apply)` only because their data-source policy documents are read during apply. Both documents resolved unchanged: pipeline_states references the pipeline families with the wildcard revision `:*`, and pipeline_operator has no task-definition references. Terraform therefore performed no update on them. The live policies were read after the apply: pipeline_states has 5050 characters and references `scholarchain-course-pipeline-{embed-enqueue,embed-work,storage-loader}:*`; pipeline_operator has 1800 characters. This is a smaller change than approved, not a larger one.
5. Stabilization wait: no services have desired count > 0, so there was nothing to wait for.
6. deployed-images.json was written with `errors: []`.
7. smoke-test.sh: 39 checks, 39 PASS, 0 failures. H3 and the HTTP checks were skipped by design.
8. Rollback gate: not entered, because verification passed.

## Image

| Field | Value |
|---|---|
| Tag | 21b601a6fb0b7ff0562f7b47f7e6ff8a02a86e42 |
| Digest | sha256:a626c4e489327fc89ead2650004ada73d5249bcd5ad57c912a129aa11238fd32 |
| Manifest media type | `application/vnd.oci.image.manifest.v1+json`: a **single image manifest, not an index**, with no attestation child |
| Artifact (config) media type | `application/vnd.oci.image.config.v1+json` |
| Platform | linux/amd64 |
| Size | 126894855 bytes |

Sources: ECR DescribeImages (aws-mcp, read-only) and smoke-test.json `imageScan`.

## Smoke test R2:scan (smoke-test.json `imageScan`)

| Field | Value |
|---|---|
| scannedDigest | sha256:a626c4e489327fc89ead2650004ada73d5249bcd5ad57c912a129aa11238fd32 (resolvedFrom `manifest`, tagMediaType `application/vnd.oci.image.manifest.v1+json`) |
| status | COMPLETE ("The scan was completed successfully.") at 2026-11-16T19:28:43Z |
| severityCounts | HIGH 4, MEDIUM 12, LOW 6 |
| critical | 0 |
| polls / waitedSeconds | 1 / 0 (maxWaitSeconds 300) |
| passed | true |

Independent read-only check (ECR DescribeImageScanFindings): status COMPLETE with the same counts and 22 findings in total. CRITICAL: none. HIGH: CVE-2026-82560 (1 finding) and CVE-2026-84243 (3 findings). CVE-2026-111497 is **not** among the findings. One detail: ECR DescribeImages returns no `imageScanStatus` or `imageScanFindingsSummary` field for this image, although DescribeImageScanFindings reports COMPLETE. The smoke test uses the latter.

## Task definition revisions (deployed-images.json and ECS ListTaskDefinitions)

| Family (scholarchain-course-) | New revision | Image | ACTIVE revisions after the apply |
|---|---|---|---|
| evidence-api | 2 | services:21b601a6... | 1, 2 |
| explain-api | 2 | services:21b601a6... | 1, 2 |
| graph-api | 2 | services:21b601a6... | 1, 2 |
| jobs-api | 2 | services:21b601a6... | 1, 2 |
| query-api | 2 | services:21b601a6... | 1, 2 |
| query-worker | 2 | services:21b601a6... | 1, 2 |
| pipeline-embed-enqueue | 2 | services:21b601a6... | 1, 2 |
| pipeline-embed-work | 2 | services:21b601a6... | 1, 2 |
| pipeline-storage-loader | 2 | services:21b601a6... | 1, 2 |

Smoke R3 passed for all 9 families: each references `services:21b601a6fb0b7ff0562f7b47f7e6ff8a02a86e42`. Revision 1 still references the old image `2c20dbd8...` (an index digest with no scan).

## Pipeline state machine

- `scholarchain-course-pipeline`: status ACTIVE (smoke S5 PASS), revisionId `2988c251-014b-4dad-bfbf-5fe8f4a793f5`. Terraform reported `Modifications complete after 2s`.
- Before the apply, the plan showed five `TaskDefinition` fields: embed-enqueue:1, embed-work:1 and storage-loader:1 (three times). Each changed to `(known after apply)`, and the outputs now give `pipeline_task_definition_arns` = embed-enqueue:2, embed-work:2 and storage-loader:2.
- **The live definition's task-definition references were not verified.** The definition is encrypted with the data KMS key (key/d1e38f78-5340-4ce6-8d89-8f409c292bf8). DescribeStateMachine with the read-only principal `ScholarChain-READONLY` failed with KmsAccessDeniedException (kms:Decrypt). With `includedData=METADATA_ONLY` it succeeds but returns no readable references. The change to `:2` is inferred from the plan and the outputs; it was not observed.

## Health and alarms

- ECS services in the cluster: none (services off).
- CloudWatch alarms in ALARM state: none (DescribeAlarms StateValue=ALARM returned 0 metric and 0 composite alarms).
- Smoke S1 to S6 PASS: 8 DynamoDB tables ACTIVE with PITR, 8 buckets with all four public-access-block settings, 5 vector indexes (dimension 1024), 4 queues reachable, and the pipeline and service-rollback state machines ACTIVE.

## Warnings

- The `docker login` from deploy.sh printed: "Your credentials are stored unencrypted in '/home/daniel/.docker/config.json'". The ECR token is stored there until it expires (12 h). This belongs to the human workstation setup (credential helper), not to the deployment.
- Plan versus apply count: 3 changes planned, 1 applied (see step 4).
- The image still has 4 HIGH findings (CVE-2026-82560, CVE-2026-84243 x3). The smoke policy fails only on CRITICAL.
- The approved plan is now applied and stale.

## Rollback

None. Verification passed, so the rollback gate was not entered. There were no running services in any case.

## Evidence (sha256)

| File | sha256 |
|---|---|
| apply.log | 8acc39a0fc52b46652eba0e8bd6ca6e03ed4a314e1826bce09338cd5cdb6f96f |
| deployed-images.json | e004ae53a6a3ec4041045f62404ab532ece89e77dff22ea94f86752270aa1b95 |
| deployment.json | 6531ae36f53ac149c9f155a40b00a27c413ccd8426cc81cbedc32268e6eae8f3 |
| outputs.json | 9d4d7c3c7c3f4eac77b9fd1ace50fcf5cb5f894dab7fc0556014504b2151e48b |
| pre-deploy-state.json | 570b5a909f9e33e29b64a7cd16058f12716d504cdfc850f040d42d0131b11ee3 |
| prior-outputs.err | e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855 (empty) |
| smoke-test.json | 32d1b9b14092d27fb172f1f9beb1391d7fe1a2c895503800e0dba2b4bc8b558d |
