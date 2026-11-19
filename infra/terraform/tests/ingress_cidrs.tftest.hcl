# Allowed client CIDRs of the ALB (Phase 14 repair 27; variables.tf ingress_allowed_cidrs,
# network.tf alb_https, locals.tf toggle guards). A plan of the root module with a MOCKED AWS
# provider: no credentials, no AWS call, no state. Run by scripts/tests/test-terraform-ingress.sh
# (gate G9 of scripts/check.sh) with environments/course.tfvars, for example
#   terraform -chdir=infra/terraform test -filter=tests/ingress_cidrs.tftest.hcl \
#     -var-file=environments/course.tfvars
# Every CIDR here is from the RFC 5737 documentation ranges, never a real address.
#
# What it pins:
#   - the variable is sensitive, and the ALB rule is still keyed by the CIDR string with an
#     unmarked cidr_ipv4: the address alb_https["<cidr>"] and the attribute marks are those of the
#     state written before the variable became sensitive, so a plan with the same value plans no
#     change to the existing rule (no re-keying, no "sensitivity only" in-place update);
#   - the toggle guard refuses enable_ingress with an empty list (the environment variable unset);
#   - with enable_ingress false an empty list is accepted and creates no rule;
#   - the variable's own validation still refuses 0.0.0.0/0.

mock_provider "aws" {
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

# Inputs that the environment files leave to the operator (placeholders, never real values).
variables {
  budget_notification_email = "budget-alerts@example.invalid"
  image_tag                 = "0000000000000000000000000000000000000000"
  ingress_allowed_cidrs     = ["192.0.2.0/24"]
}

run "rule_keyed_by_cidr_with_unmarked_attribute" {
  command = plan

  assert {
    condition     = var.enable_ingress && var.enable_services
    error_message = "ingress cidrs: the test expects course.tfvars to turn on services and ingress (Phase 14 deploy 2)"
  }
  assert {
    condition     = issensitive(var.ingress_allowed_cidrs)
    error_message = "ingress cidrs: ingress_allowed_cidrs must be sensitive (variables.tf)"
  }
  assert {
    condition     = keys(aws_vpc_security_group_ingress_rule.alb_https) == ["192.0.2.0/24"]
    error_message = "ingress cidrs: the ALB rule must stay keyed by the CIDR string (a new key would destroy and re-create the deployed rule)"
  }
  assert {
    condition     = aws_vpc_security_group_ingress_rule.alb_https["192.0.2.0/24"].cidr_ipv4 == "192.0.2.0/24"
    error_message = "ingress cidrs: cidr_ipv4 must be the CIDR of its key"
  }
  assert {
    condition     = !issensitive(aws_vpc_security_group_ingress_rule.alb_https["192.0.2.0/24"].cidr_ipv4)
    error_message = "ingress cidrs: cidr_ipv4 must stay unmarked, as in the state (a sensitive attribute plans an in-place sensitivity-only update of the deployed rule)"
  }
  assert {
    condition = (
      aws_vpc_security_group_ingress_rule.alb_https["192.0.2.0/24"].ip_protocol == "tcp" &&
      aws_vpc_security_group_ingress_rule.alb_https["192.0.2.0/24"].from_port == 443 &&
      aws_vpc_security_group_ingress_rule.alb_https["192.0.2.0/24"].to_port == 443 &&
      aws_vpc_security_group_ingress_rule.alb_https["192.0.2.0/24"].description == "HTTPS from approved client CIDR"
    )
    error_message = "ingress cidrs: the rule's protocol, ports or description changed (any change re-creates or updates the deployed rule)"
  }
}

run "one_rule_per_cidr" {
  command = plan
  variables {
    ingress_allowed_cidrs = ["192.0.2.0/24", "198.51.100.7/32"]
  }

  assert {
    condition     = length(aws_vpc_security_group_ingress_rule.alb_https) == 2
    error_message = "ingress cidrs: one rule per CIDR"
  }
}

run "ingress_refuses_an_empty_list" {
  command = plan
  variables {
    ingress_allowed_cidrs = []
  }
  expect_failures = [terraform_data.toggle_guards]
}

run "ingress_off_accepts_an_empty_list" {
  command = plan
  variables {
    enable_ingress        = false
    ingress_allowed_cidrs = []
  }

  assert {
    condition     = length(aws_vpc_security_group_ingress_rule.alb_https) == 0
    error_message = "ingress cidrs: no client rule without CIDRs"
  }
}

run "validation_refuses_the_whole_internet" {
  command = plan
  variables {
    ingress_allowed_cidrs = ["0.0.0.0/0"]
  }
  expect_failures = [var.ingress_allowed_cidrs]
}
