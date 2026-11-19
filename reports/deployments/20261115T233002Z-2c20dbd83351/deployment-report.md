# Deployment report: Phase 14 deploy 2 (course redeploy), 20261115T233002Z-2c20dbd83351

Author: deploy-engineer. Result: **FAILED at verification (deploy.sh exit 50, `VERIFICATION_FAILED_NO_ROLLBACK_TARGET`).** The apply ran in full (101 added, 0 changed, 0 destroyed) and the image was pushed. 38 of 39 smoke checks passed. The single failure is `R2:scan` ("CRITICAL findings: unknown"): ECR holds no scan for the image. No ECS service existed before the deploy, so the rollback gate had no target and did not run.

## Command

```
scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261115T215425Z-defaults --approval-record docs/agent-runs/phase-14/plan-approval-2.md
```

Exit code 50, final line: `==> [deploy] RESULT FAIL exit=50 verification failed and there is no previous revision to roll back to (first deployment)`. Started about 23:30:02Z. deployment.json was last written at 2026-11-15T23:34:38Z.

## Preflight (deploy-engineer checked these before running; deploy.sh gates 1 to 5 then passed)

| Item | Value | Matches approval |
|---|---|---|
| Working tree | `git status --porcelain` empty before the run | yes |
| HEAD | 9fdde59f23030918f3d4039deddfcac26e67a546. `git diff --stat 2c20dbd..HEAD` = `docs/agent-runs/phase-14/plan-approval-2.md` only | yes (gate 4: "HEAD 9fdde59 = approved commit 2c20dbd plus only the approval record") |
| Approved commit | 2c20dbd8335191f45b2bab41834b529021f8aafa = plan metadata git_sha = image_tag | yes |
| Plan checksum | sha256(plan.tfplan) = 18dd707bbaebf264ea900d60dfdadf49d6a45ba3ef29db7be63dcba56cdc4be0 = plan.sha256 = metadata = record | yes |
| Plan | backend s3, variant defaults, tree_dirty false, placeholder_email false, 101 add / 0 change / 0 destroy / 0 replace, no stateful deletions, no high-cost creations; Terraform 1.17.1, AWS provider 6.72.0 | yes |
| Account | 577638354140 (gate 5 STS check and allowed_account_ids passed) | yes |
| Region / environment | us-east-1 / course | yes |
| Cost bound | USD 20 (approved_by recorded in the approval record) | recorded |

## What happened

1. Pre-deployment state: the state from deploy 1 had outputs, so the ECR URL was known. pre-deploy-state.json has cluster `scholarchain-course-cluster`, previousImageTag `c5b5694d...` (the partial deploy 1 state), and `services: {}`.
2. Image push before the apply: `scholarchain-services:2c20dbd8...` was pushed to `577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services:2c20dbd8335191f45b2bab41834b529021f8aafa`. Pushed digest `sha256:34d7ea50a14256cadc697db9249998612160f5d3f567dfbbdd5eaa2321cfa001`, at 2026-11-15T23:32:40Z.
3. `terraform apply` of the approved plan file: `Apply complete! Resources: 101 added, 0 changed, 0 destroyed.` The 7 data buckets were created this time (no InvalidTag).
4. Stabilization wait: no services have desired > 0 (services off), so there was nothing to wait for.
5. deployed-images.json was written with no errors (see below).
6. smoke-test.sh: 38 PASS, 1 FAIL (`R2:scan`). The HTTP checks and H3 were skipped by design (services and ingress off).
7. Rollback gate: `VERIFICATION_FAILED`, then `VERIFICATION_FAILED_NO_ROLLBACK_TARGET`, because pre-deploy-state.json lists no services. rollback.sh was not called.

## Root cause of R2:scan (diagnosis only; the fix is not deploy-engineer's)

smoke-test.sh line 388 runs `ecr describe-image-scan-findings --image-id imageTag=<sha>` and maps any error to `unknown`, which fails the check. The read-only aws-mcp inspection after the run found:

- The tagged digest `sha256:34d7ea50...` has manifest media type `application/vnd.oci.image.index.v1+json`, so it is an **OCI image index**, not a single image manifest. It references two untagged children, both pushed at 23:32:40Z: `sha256:b2e01acc35bac72bec665ae5232f30c6da37a5d486c669465a661c28585a2d52` (the image, artifact type `application/vnd.oci.image.config.v1+json`) and `sha256:63d81baa176a39629af04f20e2da58a2a2a70f77d70bc7d87d15fd21ed99068d` (a Docker attestation manifest, `application/vnd.docker.attestation.manifest.v1+json`). The local image ID `sha256:34d7ea50...` equals the index digest. That is consistent with a Docker build that emits an index with a provenance attestation.
- `DescribeImageScanFindings` for the tag returns `ScanNotFoundException: Image scan does not exist`. `DescribeImages` reports no `imageScanStatus` on the index or on either child, so no scan was started at all. A scan that was only slow would show IN_PROGRESS.
- Repository `scanOnPush: true`, tag mutability IMMUTABLE. Registry scanning configuration: `scanType: BASIC`, `rules: []`.
- UNVERIFIED: why the child image manifest was not scanned on push either. Candidate explanations are (a) ECR basic scan-on-push not scanning images pushed as an OCI index, or (b) the empty registry-level rules overriding the repository-level `scanOnPush`. Both need confirming against AWS documentation. Separately, R2:scan has a race: it reads findings about one minute after the push and treats IN_PROGRESS as a failure.

Possible remedies, for infra-engineer, build-engineer and the human to choose from: make the check resolve the index to its image child and wait a bounded time for a completed scan; build a single-platform image without the attestation (packaging is build-engineer's); or make basic scanning explicit in Terraform (a registry scanning rule). deploy-engineer made none of these changes.

## Deployed revisions and image digests (deployed-images.json, errors: [])

| Name | Task definition | Image |
|---|---|---|
| evidence-api | scholarchain-course-evidence-api:1 (ACTIVE) | services:2c20dbd8335191f45b2bab41834b529021f8aafa |
| explain-api | scholarchain-course-explain-api:1 (ACTIVE) | same |
| graph-api | scholarchain-course-graph-api:1 (ACTIVE) | same |
| jobs-api | scholarchain-course-jobs-api:1 (ACTIVE) | same |
| query-api | scholarchain-course-query-api:1 (ACTIVE) | same |
| query-worker | scholarchain-course-query-worker:1 (ACTIVE) | same |
| pipeline-embed-enqueue | scholarchain-course-pipeline-embed-enqueue:1 (ACTIVE) | same |
| pipeline-embed-work | scholarchain-course-pipeline-embed-work:1 (ACTIVE) | same |
| pipeline-storage-loader | scholarchain-course-pipeline-storage-loader:1 (ACTIVE) | same |

Image reference: `577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services@sha256:34d7ea50a14256cadc697db9249998612160f5d3f567dfbbdd5eaa2321cfa001`. Running services: none (ECS ListServices on the cluster returns 0 services).

## Outputs needed next (outputs.json)

| Output | Value |
|---|---|
| Raw bucket | scholarchain-course-raw-577638354140 |
| Artifacts bucket | scholarchain-course-artifacts-577638354140 |
| ECR repository URL | 577638354140.dkr.ecr.us-east-1.amazonaws.com/scholarchain/course/services (digest above) |
| Pipeline state machine | arn:aws:states:us-east-1:577638354140:stateMachine:scholarchain-course-pipeline (S5 ACTIVE) |
| Service rollback state machine | arn:aws:states:us-east-1:577638354140:stateMachine:scholarchain-course-service-rollback (S6 ACTIVE) |
| Certificate | arn:aws:acm:us-east-1:577638354140:certificate/465e0d60-fce6-4a5b-9acb-dd46e1de3176 (api.scholarchaindcast24.click, zone Z0575830390C9CIRGE45K) |
| Toggles | nat true; services, ingress, emr, neptune, interface_endpoints, cleanup_mode all false |
| api_base_url / alb_dns_name | empty (ingress off) |

## Health and alarms (read-only aws-mcp inspection after the run)

- The S3 buckets `scholarchain-course-*` now exist: access-logs, artifacts, curated, graph, logs, rag, raw and reports (all `-577638354140`), which is the 7 data buckets plus access-logs. All 8 pass S2 (public access blocked).
- CloudWatch alarms with prefix `scholarchain-course`: dynamodb-read-throttles, dynamodb-write-throttles, embedding-dlq-not-empty, pipeline-failed (new), query-job-backlog-age and query-job-dlq-not-empty are all OK.
- The 8 DynamoDB tables are ACTIVE with PITR on (S1), the 5 vector indexes have dimension 1024 (S3), and the 4 queues are reachable (S4).

## Rollback

None was run. deploy.sh's gate recorded `VERIFICATION_FAILED_NO_ROLLBACK_TARGET`, because no ECS service existed before the deploy. rollback.sh rolls back only ECS service revisions. The failing check concerns ECR scan metadata, not a running workload. Removing the applied infrastructure would be destructive cleanup and is a human decision. deploy-engineer did not re-plan, re-run, re-run the smoke test, or call any mutation.

## Evidence files (sha256, as written by deploy.sh)

```
a47bd426a4b2b2b95b0ad7008aafdca55ba0665055d15059c087c360d7ee85a3  apply.log
483969bd9d6fce7e59d9312593812dcdcd355c979306b342562dadf44967d0b9  deployed-images.json
33e3d43613d11f75b69961851f52c5416def758d5fe78cb3dd38352c7a206aac  deployment.json
755dff595a7aa3477c171778081a57d42eb858082cba903cfe7bb9883091ed68  outputs.json
107f645c8b3ac347957d45f22d2f8cc7b303af9fcf82fe46943a240b637e76d2  pre-deploy-state.json
e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855  prior-outputs.err (empty)
a42088aa7cc6f7233e454854aebfe11947b8b80d015c1f2a1cdfa52cb4678c32  smoke-test.json
```

## Warnings and other observations

- Docker printed `WARNING! Your credentials are stored unencrypted in '/home/daniel/.docker/config.json'` after the ECR login. The stored ECR token expires after about 12 hours. A credential helper would avoid storing it in plain text (human workstation setting).
- The approved plan 18dd707b is now fully applied, so it is stale and cannot be reused.
- The NAT gateway is still on (about USD 1.08/day plus data processing), as approved.
- `approved_by` is logged by its first token only (the cosmetic `sc_record_field` note from deploy 1, still open).
