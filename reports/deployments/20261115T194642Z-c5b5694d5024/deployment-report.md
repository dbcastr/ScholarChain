# Deployment report: Phase 14 deploy 1 (course), 20261115T194642Z-c5b5694d5024

Author: deploy-engineer. Result: **FAILED (APPLY_FAILED, exit 30). The apply was partial and the account now holds partly deployed infrastructure.**

## Command

```
scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/20261115T191558Z-defaults --approval-record docs/agent-runs/phase-14/plan-approval-1.md
```

Exit code 30 ("terraform apply failed (exit 1)"). Started 2026-11-15T19:46:42Z; deployment.json recorded 2026-11-15T19:48:42Z.

## Preflight (verified by deploy-engineer before execution and again by deploy.sh gates 1 to 5)

| Item | Value | Matches approval |
|---|---|---|
| Working tree | `git status --porcelain` empty | yes |
| HEAD (A1) | 9a492dcc51cddb1792c873478834593837a01f39, parent c5b5694; diff = `docs/agent-runs/phase-14/plan-approval-1.md` only | yes (gate 4 passed) |
| Approved commit (C1) | c5b5694d50246826c98b703907bf625815adf936 = plan metadata git_sha = image_tag | yes |
| Plan checksum | sha256(plan.tfplan) = f4519b73d15fce5124314d4437d01797a98c773a7b2532256639b366d732961f = metadata = record | yes |
| Plan | backend s3, variant defaults, tree_dirty false, placeholder_email false, 280/0/0/0 | yes |
| Account | 577638354140 (gate 5 STS check passed; in allowed_account_ids) | yes |
| Region / environment | us-east-1 / course | yes |
| Cost bound | USD 20 | recorded |
| Local image | scholarchain-services:c5b5694d... present, id sha256:33b6777fe134f0818b67e3d8c8dc352136cd8ee6e56025c4ef769aac21d19a99 | n/a |

## What happened

- The pre-deployment state was empty, so this was a first deployment: the plan only creates, there is no ECR repository yet, and the image push was deferred until after the apply.
- `terraform apply` of the approved plan file created **180 of 280** resources. It then failed on all seven `aws_s3_bucket.data[*]` buckets (raw, curated, graph, rag, reports, logs, artifacts) with `api error InvalidTag: The TagValue you have provided is invalid` (S3 CreateBucket HTTP 400; request IDs are in apply.log lines 459 to 501).
- Terraform did not attempt the resources that depend on those buckets (about 93). deploy.sh stopped with exit 30 before `outputs.json`, the image push, `deployed-images.json` and the smoke test.

## Root-cause evidence (diagnosis only; the fix belongs to infra-engineer)

`infra/terraform/data_lake.tf:17` sets `Purpose = each.value.purpose` on each data bucket. The values in `infra/terraform/locals.tf:35-41` contain `(`, `)`, `,`, `<` and `>` (for example `"raw source snapshots (S3Zone.Raw, <dataset_id>/snapshot_date=YYYY-MM-DD/)"`; the artifacts value contains commas). S3 bucket tag values allow only letters, digits, spaces and `+ - = . _ : / @`. Control case: `aws_s3_bucket.access_logs` gets the same provider `default_tags` but no `Purpose` tag, and it was created. Every local plan, checkov and `terraform validate` passed, because tag values are validated only by the S3 API at create time.

## Current AWS state (read-only aws-mcp inspection after the failure)

| Resource | State |
|---|---|
| ACM certificate `arn:aws:acm:us-east-1:577638354140:certificate/465e0d60-fce6-4a5b-9acb-dd46e1de3176` (api.scholarchaindcast24.click) | ISSUED, not in use, NotAfter 2027-06-01. The validation CNAME exists in zone Z0575830390C9CIRGE45K, and `aws_acm_certificate_validation.api[0]` completed. |
| NAT gateway `nat-07e966224cd244bbd` (EIP `eipalloc-03980eb77650dd70b`) | available (**billing about USD 1.08/day plus data processing**) |
| VPC endpoints | S3 and DynamoDB, both Gateway type (no hourly charge) |
| S3 buckets `scholarchain-course-*` | only `scholarchain-course-access-logs-577638354140`; **the raw bucket does not exist** |
| ECR repository `scholarchain/course/services` | created, **no images** (no push happened) |
| Step Functions | only `scholarchain-course-service-rollback`; the pipeline state machine was not created |
| ECS cluster | `scholarchain-course-cluster` (no services, as planned) |
| Other created resources | KMS key d1e38f78-5340-4ce6-8d89-8f409c292bf8 and alias, 8 DynamoDB tables, S3 Vectors bucket and 5 indexes, 4 SQS queues, SNS topic, budget `scholarchain-course-monthly`, 15 IAM roles, Secrets Manager secret (container only), log groups, metric filters, 5 alarms, VPC, subnets, routes, security groups, flow log, EMR security configuration |

Terraform state in the S3 backend records the 180 created resources. The approved plan file is now **stale** (applied in part) and cannot be reused.

## Deployed revisions and image digests

None. `deployed-images.json` was not written. ECR has no image, so there is no pushed digest. The local image ID is above for reference only.

## Smoke test

Not run: deploy.sh exits before the smoke step when the apply fails.

## Rollback

Not applicable and not run. deploy.sh does not call the rollback gate on APPLY_FAILED. `pre-deploy-state.json` records no services (first deployment), and `scripts/rollback.sh` rolls back only ECS service revisions. Removing the partial infrastructure would be destructive cleanup (a human decision). deploy-engineer did not re-plan, re-run, or call any other mutation.

## Evidence files (sha256)

```
48ab5c180ddda48fdd26e12064e797a3af26fb3b31d8b5459bdd24bc2f49feea  apply.log
b2b4cfacb59b83b0e7d82d8bcc557125025790ad3002a70498f54f9a2d1f6649  deployment.json
2c2d64017e33de7801a36cd161e48196e8d4fea68067b6ef12322ce2859ffd09  pre-deploy-state.json
e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855  prior-outputs.err (empty)
```

## Other observation

`sc_record_field` (`scripts/lib/common.sh:123`) keeps only the first token of a value, so deploy.sh logged "approved by Daniel" for `approved_by: Daniel Castro`. This is cosmetic: no gate compares that field. It is routed to infra-engineer as a low-priority note.
