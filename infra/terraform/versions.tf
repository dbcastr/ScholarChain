# ScholarChain infrastructure root module. Owner: infra-engineer.
#
# Versions are pinned exactly. The AWS provider 6.72.0 is the release that was current on
# 2026-11-08 (Terraform Registry) and provides aws_s3vectors_vector_bucket, aws_s3vectors_index and
# aws_s3vectors_vector_bucket_policy, which this stack uses for the semantic tier. A version change
# is a reviewed diff plus a new plan, never an implicit upgrade. .terraform.lock.hcl records the
# provider checksums after `terraform init` and is committed with this directory.
terraform {
  required_version = "~> 1.17.0"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "= 6.72.0"
    }
  }
}
