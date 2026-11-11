# Remote state design (documented here; NOT initialized in Phase 12).
#
# The deploy path (Phase 14, deploy-engineer) uses an S3 backend:
#
#   terraform init -backend-config=backends/course.s3.hcl
#
# backends/course.s3.hcl names the state bucket, the key and the Region. The state bucket is
# created once, by a human, from infra/terraform/bootstrap/state-backend (a separate root module
# with its own local state), before the first apply. That module creates:
#   - an S3 bucket with versioning, SSE-KMS (its own customer managed key), public access block,
#     BucketOwnerEnforced ownership, a TLS-only bucket policy and a noncurrent-version lifecycle;
#   - no DynamoDB lock table: Terraform >= 1.10 locks with an S3 lock object (`use_lockfile =
#     true`), and the S3 backend's `dynamodb_table` argument is deprecated. The lock object lives
#     next to the state object and is covered by the same bucket policy and encryption.
#
# The block below is a partial configuration: every value comes from the -backend-config file, so
# no account-specific name is committed here.
#
# Phase 12 plans use a LOCAL backend only: scripts/plan.sh --local-backend copies this directory
# to a private temporary directory, adds a `backend "local"` override there, and plans against an
# empty local state. Nothing in the repository is modified, and a local-backend plan can never be
# applied by scripts/deploy.sh (it refuses plans whose metadata says backend=local).
terraform {
  backend "s3" {}
}
