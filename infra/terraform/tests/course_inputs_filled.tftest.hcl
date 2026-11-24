# A course input with its retrieval dates filled in (Phase 15 work orders 13 and 17). Run by
# scripts/tests/test-terraform-course-inputs.sh only in a private copy in which the deployed file is
# a byte-identical copy of the committed 10k or 50k input file (openalex and crossref 2026-11-23,
# the retrieval date of the return set) and an extra variable file sets pipeline_input.
# The plan must pass with the input's values. A mocked AWS provider: no credentials, no AWS call.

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

run "filled_input" {
  command = plan

  assert {
    condition     = contains(["10k", "50k"], var.pipeline_input)
    error_message = "this test runs only with pipeline_input 10k or 50k (extra variable file)."
  }
  assert {
    condition     = local.config_snapshots == { dblp = "2026-10-03", openalex = "2026-11-23", orcid = "2026-10-22", crossref = "2026-11-23" }
    error_message = "snapshots: dblp 2026-10-03, orcid 2026-10-22, the filled retrieval dates, and no opencitations key (got ${jsonencode(local.config_snapshots)})."
  }
  assert {
    condition     = length(local.config_input_globs) == 8 && alltrue([for g in local.config_input_globs : startswith(g, "subset-v2-${var.pipeline_input}/")]) && length(local.config_inputs["opencitations"]) == 0
    error_message = "inputs: eight globs, all under subset-v2-${var.pipeline_input}/, and no opencitations input (got ${jsonencode(local.config_inputs)})."
  }
  assert {
    condition     = jsonencode(local.config_datasets_with_inputs) == jsonencode(["crossref", "dblp", "openalex", "orcid"])
    error_message = "inputs: dblp, OpenAlex, Crossref and ORCID are ingested (got ${jsonencode(local.config_datasets_with_inputs)})."
  }
  assert {
    condition = (
      local.pipeline_config.hadoop.partitions == { normalize = 6, identifiers = 3, blocking = 6, candidates = 6, teams = 6 } &&
      local.pipeline_config.storageRuntime.load.maxRecords == 1000000 &&
      local.pipeline_config.storageRuntime.http.maxConnections >= 8 &&
      local.pipeline_config.sparkAnalytics.shufflePartitions == 8 && local.pipeline_config.sparkAnalytics.graphPartitions == 8
    )
    error_message = "values: partitions 6/3/6/6/6, maxRecords 1000000, maxConnections >= 8, Spark partitions 8."
  }
  assert {
    condition     = strcontains(local.cmd_enqueue, "--max-export-records") == (var.pipeline_input == "50k") && (var.pipeline_input != "50k" || endswith(local.cmd_enqueue, "'--max-export-records', '2500000'"))
    error_message = "export limit: 2500000 for 50k, none for 10k: ${local.cmd_enqueue}"
  }
  assert {
    condition     = endswith(local.pipeline_definition.States.EntityResolutionStage.Parameters.Step.HadoopJarStep["Args.$"], "'--jvm-max-heap', '${var.pipeline_input == "50k" ? 12 : 6}g')")
    error_message = "ER heap: 6g for 10k (work order 22), 12g for 50k (refused on an m5.xlarge primary; scripts/tests/test-terraform-course-inputs.sh plans the 50k copy with a larger primary node)."
  }
  assert {
    condition     = output.pipeline_config.input == var.pipeline_input && output.pipeline_config.input_file == "infra/config/inputs/scholarchain-config-course-${var.pipeline_input}.yaml"
    error_message = "outputs: pipeline_config names the input and its file."
  }
}
