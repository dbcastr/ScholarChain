# Provider configuration. Credentials come from the caller's environment (AWS_PROFILE or the
# default chain); no credential, profile name or account ID is written in this repository.
provider "aws" {
  region = var.region

  # Refuse to run against any account other than the one the human approved for this environment
  # (when set). An empty list means "not yet pinned" and is allowed only for review plans.
  allowed_account_ids = length(var.allowed_account_ids) > 0 ? var.allowed_account_ids : null

  # Required tags on every taggable resource. `Project` and `Environment` are the cost-allocation
  # tags (activate them in Billing; see var.activate_cost_allocation_tags).
  default_tags {
    tags = local.required_tags
  }
}

data "aws_caller_identity" "current" {}

data "aws_partition" "current" {}

data "aws_region" "current" {}

data "aws_availability_zones" "available" {
  state = "available"

  filter {
    name   = "zone-id"
    values = var.availability_zone_ids
  }
}

# Static per-Region account that writes Application Load Balancer access logs (no API call).
data "aws_elb_service_account" "current" {}
