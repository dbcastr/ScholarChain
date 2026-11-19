# EMR release guard refusals (Phase 14 repair 14). A plan of the root module with a MOCKED AWS
# provider: no credentials, no AWS call, no state. Run by
# scripts/tests/test-terraform-emr-release.sh with environments/course.tfvars only (enable_emr =
# false there, so only the pipeline state machine carries the precondition; with the standing
# cluster present it would fail as well, which these runs do not expect).
#
# Each run must fail exactly on the named checkable object:
#   p14_sample_02_applications  Applications [Hadoop, Spark] (the p14-sample-02 request) on
#                               emr-spark-8.1.0: the state machine's precondition;
#   unrecorded_release          a release label without a DescribeReleaseLabel record
#                               (emr-7.14.0): the state machine's precondition;
#   spark_required              applications without Spark: the variable validation.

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
  # TEST-NET-1 (RFC 5737): the real list comes only from TF_VAR_ingress_allowed_cidrs.
  ingress_allowed_cidrs = ["192.0.2.0/24"]
}

run "p14_sample_02_applications" {
  command = plan
  variables {
    emr_applications = ["Hadoop", "Spark"]
  }
  expect_failures = [aws_sfn_state_machine.pipeline]
}

run "unrecorded_release" {
  command = plan
  variables {
    emr_release_label = "emr-7.14.0"
  }
  expect_failures = [aws_sfn_state_machine.pipeline]
}

run "spark_required" {
  command = plan
  variables {
    emr_applications = ["Livy"]
  }
  expect_failures = [var.emr_applications]
}
