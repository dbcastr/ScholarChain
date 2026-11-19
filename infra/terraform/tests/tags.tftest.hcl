# Tag guard test (Phase 14 repairs 05 and 06; tags.tf). A plan of the root module with a MOCKED AWS
# provider: no credentials, no AWS call, no state. Run by scripts/tests/test-terraform-tags.sh
# (gate G9 of scripts/check.sh) with the committed environment variable files, for example
#   terraform -chdir=infra/terraform test -var-file=environments/course.tfvars
# The mocked data sources return fixed, well-formed values; only the tag rules are under test.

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
  # TEST-NET-1 (RFC 5737): the real list comes only from TF_VAR_ingress_allowed_cidrs.
  ingress_allowed_cidrs = ["192.0.2.0/24"]
}

# The committed configuration passes the guard, and the bucket Purpose values are the repaired ones.
run "committed_tags_are_valid" {
  command = plan

  assert {
    condition     = length(local.tag_violations) == 0
    error_message = "tag violations: ${join("; ", local.tag_violations)}"
  }
  assert {
    condition     = aws_s3_bucket.data["raw"].tags["Purpose"] == "raw source snapshots S3Zone.Raw dataset_id/snapshot_date=YYYY-MM-DD/"
    error_message = "unexpected raw bucket Purpose tag"
  }
  assert {
    condition     = length([for k, b in local.data_buckets : k if can(regex(local.tag_charset_re, b.purpose))]) == 7
    error_message = "every data bucket Purpose value must match tag_charset_re"
  }
  # The audit sees the default tags, the RunJobFlow tags, all seven data buckets and the
  # access-logs bucket.
  assert {
    condition = alltrue(concat(
      [for k in ["raw", "curated", "graph", "rag", "reports", "logs", "artifacts"] : contains(keys(local.tag_audit), "aws_s3_bucket.data[\"${k}\"]")],
      [for s in ["aws_s3_bucket.access_logs", "provider default_tags (local.required_tags)", "workflow.tf RunJobFlow Tags (local.emr_tags)"] : contains(keys(local.tag_audit), s)],
    ))
    error_message = "tag_audit does not cover the expected sources"
  }
  # The four S3 objects (no own tags, only the provider default_tags) are audited with the S3
  # object limit of 10; other resources keep 50.
  assert {
    condition = alltrue([
      for s in ["aws_s3_object.pipeline_config", "aws_s3_object.emr_bootstrap", "aws_s3_object.emr_stage", "aws_s3_object.pipeline_env"] :
      contains(keys(local.tag_audit), s) && local.tag_count_limit[s] == 10 && length(merge(local.required_tags, local.tag_audit[s])) <= 10
    ])
    error_message = "the S3 objects are not audited with the 10-tag limit"
  }
  assert {
    condition     = local.tag_count_limit["aws_s3_bucket.data[\"raw\"]"] == 50 && local.tag_count_limit["provider default_tags (local.required_tags)"] == 50
    error_message = "the general tag limit is not 50"
  }
}

# Each forbidden form in a provider default tag (it reaches every resource) fails the plan.
run "refuses_parentheses_and_comma" {
  command = plan
  variables {
    owner = "course team (cs441, fall)"
  }
  expect_failures = [terraform_data.tag_guards]
}

run "refuses_angle_brackets" {
  command = plan
  variables {
    repository = "<ScholarChain>"
  }
  expect_failures = [terraform_data.tag_guards]
}

# `@` is valid for S3, EC2 and EMR but not for DynamoDB, which also receives the default tags.
run "refuses_at_sign" {
  command = plan
  variables {
    owner = "course-team@university"
  }
  expect_failures = [terraform_data.tag_guards]
}

run "refuses_aws_prefix" {
  command = plan
  variables {
    cost_center = "AWS:billing"
  }
  expect_failures = [terraform_data.tag_guards]
}

run "refuses_value_longer_than_256" {
  command = plan
  variables {
    cost_center = join("", [for i in range(257) : "a"])
  }
  expect_failures = [terraform_data.tag_guards]
}

# A resource-level tag (not a default tag): the subnet Name tags embed the Availability Zone
# names, here mocked with a forbidden character.
run "refuses_invalid_resource_tag" {
  command = plan
  override_data {
    target = data.aws_availability_zones.available
    values = {
      zone_ids = ["use1-az1", "use1-az2", "use1-az4"]
      names    = ["us-east-1a,", "us-east-1b", "us-east-1c"]
    }
  }
  expect_failures = [terraform_data.tag_guards]
}

# Key rules (repair 06), through var.tag_guard_probes: a tag map audited as if an S3 bucket sent
# it, so the key branch of tags.tf is exercised without changing a real tag. Each probe breaks
# exactly one key rule.
run "refuses_key_with_parenthesis" {
  command = plan
  variables {
    tag_guard_probes = { "aws_s3_bucket.probe_key" = { "Team(x)" = "v" } }
  }
  expect_failures = [terraform_data.tag_guards]
}

run "refuses_empty_key" {
  command = plan
  variables {
    tag_guard_probes = { "aws_s3_bucket.probe_key" = { "" = "v" } }
  }
  expect_failures = [terraform_data.tag_guards]
}

run "refuses_key_longer_than_128" {
  command = plan
  variables {
    tag_guard_probes = { "aws_s3_bucket.probe_key" = { (join("", [for i in range(129) : "k"])) = "v" } }
  }
  expect_failures = [terraform_data.tag_guards]
}

run "refuses_aws_prefix_key" {
  command = plan
  variables {
    tag_guard_probes = { "aws_s3_bucket.probe_key" = { "AWS:team" = "v" } }
  }
  expect_failures = [terraform_data.tag_guards]
}

# Boundary: a 128-character key of allowed characters passes.
run "accepts_key_of_128" {
  command = plan
  variables {
    tag_guard_probes = { "aws_s3_bucket.probe_key" = { (join("", [for i in range(128) : "k"])) = "v" } }
  }
  assert {
    condition     = length(local.tag_violations) == 0
    error_message = "a valid 128-character key was refused: ${join("; ", local.tag_violations)}"
  }
}

# Count rules (repair 06). The provider default_tags hold 7 keys, so 3 extra keys make 10 and 4
# make 11 on an S3 object; 43 extra keys make 50 and 44 make 51 on any other resource.
run "accepts_ten_tags_on_s3_object" {
  command = plan
  variables {
    tag_guard_probes = { "aws_s3_object.probe_count" = { for i in range(3) : "Extra${i}" => "v" } }
  }
  assert {
    condition     = length(local.tag_violations) == 0 && local.tag_count_limit["aws_s3_object.probe_count"] == 10
    error_message = "10 tags on an S3 object were refused: ${join("; ", local.tag_violations)}"
  }
}

run "refuses_eleven_tags_on_s3_object" {
  command = plan
  variables {
    tag_guard_probes = { "aws_s3_object.probe_count" = { for i in range(4) : "Extra${i}" => "v" } }
  }
  expect_failures = [terraform_data.tag_guards]
}

run "accepts_fifty_tags_on_bucket" {
  command = plan
  variables {
    tag_guard_probes = { "aws_s3_bucket.probe_count" = { for i in range(43) : "Extra${i}" => "v" } }
  }
  assert {
    condition     = length(local.tag_violations) == 0
    error_message = "50 tags on an S3 bucket were refused: ${join("; ", local.tag_violations)}"
  }
}

run "refuses_fifty_one_tags_on_bucket" {
  command = plan
  variables {
    tag_guard_probes = { "aws_s3_bucket.probe_count" = { for i in range(44) : "Extra${i}" => "v" } }
  }
  expect_failures = [terraform_data.tag_guards]
}

# A probe key must be TYPE.probe_NAME, so a probe can never replace a real audit entry.
run "refuses_probe_named_like_a_resource" {
  command = plan
  variables {
    tag_guard_probes = { "aws_vpc.main" = {} }
  }
  expect_failures = [var.tag_guard_probes]
}
