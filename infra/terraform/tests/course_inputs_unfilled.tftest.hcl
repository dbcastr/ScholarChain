# The fail-closed retrieval-date placeholder (Phase 15 work order 13). Run by
# scripts/tests/test-terraform-course-inputs.sh only in a private copy in which the 10k or 50k input
# file has its two filled retrieval dates put back to RETRIEVAL-DATE-UNSET (openalex and crossref
# snapshot; the committed files hold 2026-11-23 since work order 17), the deployed file is a
# byte-identical copy of it, and an extra variable file sets pipeline_input to that input. The binding
# holds (same bytes, globs under subset-v2-<input>/), so the plan must be refused by exactly
# terraform_data.config_dates and nothing else. A mocked AWS provider: no credentials, no AWS call.

mock_provider "aws" {
  override_during = plan

  mock_resource "aws_kms_key" {
    defaults = {
      arn    = "arn:aws:kms:us-east-1:111122223333:key/00000000-0000-4000-8000-000000000000"
      key_id = "00000000-0000-4000-8000-000000000000"
    }
  }
  mock_data "aws_caller_identity" {
    defaults = { account_id = "111122223333" }
  }
  mock_data "aws_partition" {
    defaults = { partition = "aws" }
  }
  mock_data "aws_region" {
    defaults = { region = "us-east-1", name = "us-east-1" }
  }
  mock_data "aws_availability_zones" {
    defaults = {
      zone_ids = ["use1-az1", "use1-az2", "use1-az4"]
      names    = ["us-east-1a", "us-east-1b", "us-east-1c"]
    }
  }
  mock_data "aws_iam_policy_document" {
    defaults = { json = "{\"Version\":\"2012-10-17\",\"Statement\":[]}" }
  }
  mock_data "aws_elb_service_account" {
    defaults = { arn = "arn:aws:iam::127311923021:root" }
  }
  mock_data "aws_route53_zone" {
    defaults = { zone_id = "Z00000000000000000000" }
  }
}

variables {
  budget_notification_email = "budget-alerts@example.invalid"
  image_tag                 = "0000000000000000000000000000000000000000"
  ingress_allowed_cidrs     = ["192.0.2.0/24"]
}

run "unfilled_dates_refused" {
  command         = plan
  expect_failures = [terraform_data.config_dates]
}
