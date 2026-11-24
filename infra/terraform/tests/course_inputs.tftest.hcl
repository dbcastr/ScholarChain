# Course inputs, embedding rebalance, selection flags and stage sizing (Phase 15 work order 13;
# decisions 07 and 08; agent-reports 19 to 24). A plan of the root module with a MOCKED AWS provider:
# no credentials, no AWS call, no state. Run by scripts/tests/test-terraform-course-inputs.sh with
# environments/course.tfvars against the repository files (the deployed file is the 10k input,
# deploy 1; Phase 15 work order 17). The deployed-file variants (the 10k and 50k input files with
# the placeholder put back, and as committed) are tests/course_inputs_unfilled.tftest.hcl and
# tests/course_inputs_filled.tftest.hcl, run by the same script in private copies.
#
# Runs that pass carry assertions; runs that must be refused name exactly the checkable object
# that refuses them (expect_failures).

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

run "course_values" {
  command = plan

  assert {
    condition     = var.pipeline_input == "10k" && terraform_data.config_input_binding.input.pipeline_input == "10k"
    error_message = "course inputs: course.tfvars must select the 10k input for deploy 1 (work order 17)."
  }
  assert {
    condition     = local.task_bound.enqueue == 900 && local.task_bound.work == 3600 + 1200 + 60
    error_message = "embedding rebalance: embed-enqueue's bound must be 900 s and embed-work's 3600 + 1200 + 60 s (decision-08)."
  }
  assert {
    condition     = var.enable_neptune && local.pipeline_worst_case_seconds == 43140 && var.pipeline_timeout_minutes == 720
    error_message = "embedding rebalance: with Neptune the worst case must be 43140 s (719 minutes) under pipeline_timeout_minutes 720 (got ${local.pipeline_worst_case_seconds} s)."
  }
  assert {
    condition     = strcontains(local.cmd_enqueue, "'--selection-policy', 'embedding-selection-v1', '--selection-target', '9250', '--max-candidate-units', '400000'")
    error_message = "selection: cmd_enqueue must pass embedding-selection-v1, target 9250 and candidate cap 400000: ${local.cmd_enqueue}"
  }
  assert {
    condition     = endswith(local.cmd_enqueue, "'--max-export-records', '1500000'")
    error_message = "export limit: the 10k input must pass --max-export-records 1500000 (course.tfvars; work order 33, the 10K export declares 1,065,082 records): ${local.cmd_enqueue}"
  }
  assert {
    condition = (
      aws_ecs_task_definition.pipeline["storage-loader"].memory == "8192" &&
      aws_ecs_task_definition.pipeline["embed-enqueue"].memory == "8192" &&
      aws_ecs_task_definition.pipeline["embed-work"].memory == "2048" &&
      alltrue([for k, t in aws_ecs_task_definition.pipeline : t.cpu == "1024"])
    )
    error_message = "task memory: storage-loader and embed-enqueue must be 8192 MiB, embed-work 2048, every task 1024 CPU units (course.tfvars, flagged scale change)."
  }
  assert {
    condition     = endswith(local.pipeline_definition.States.HadoopStage.Parameters.Step.HadoopJarStep["Args.$"], "'--split-max-bytes', '33554432')")
    error_message = "dblp splits: the Hadoop step must pass --split-max-bytes 33554432."
  }
  assert {
    condition     = endswith(local.pipeline_definition.States.EntityResolutionStage.Parameters.Step.HadoopJarStep["Args.$"], "'--adjudicator', $.adjudicator, '--jvm-max-heap', '6g')")
    error_message = "ER heap: the entity-resolution step must pass --jvm-max-heap 6g for the 10k input (work order 22)."
  }
  assert {
    condition     = local.er_heap_headroom_gib == 10 && local.emr_instance_memory_gib["m5.xlarge"] - local.er_heap_headroom_gib == 6 && local.er_jvm_max_heap_gib == 6
    error_message = "ER headroom: m5.xlarge keeps the measured 10 GiB headroom, so the 6 GiB 10k heap is the most it allows (work order 22; got headroom ${local.er_heap_headroom_gib})."
  }
  assert {
    condition     = sort(keys(local.er_heap_headroom_gib_by_type)) == sort(keys(local.emr_instance_memory_gib)) && alltrue([for k, h in local.er_heap_headroom_gib_by_type : h >= 10 && h < local.emr_instance_memory_gib[k]])
    error_message = "ER headroom: every instance type with a recorded memory has a headroom of at least the measured m5.xlarge 10 GiB and below its memory."
  }
  assert {
    condition     = local.emr_instance_groups[0].InstanceType == "m5.xlarge" && local.emr_instance_groups[1].InstanceType == "m5.xlarge"
    error_message = "EMR: primary and core stay m5.xlarge (instance type unchanged in work order 13)."
  }
  assert {
    condition     = length(local.config_unfilled_dates) == 0 && length(local.config_globs_outside_input) == 0
    error_message = "course inputs: the 10k input has every date and every glob under subset-v2-10k/."
  }
  assert {
    condition     = local.config_snapshots == { dblp = "2026-10-03", openalex = "2026-11-23", orcid = "2026-10-22", crossref = "2026-11-23" }
    error_message = "course inputs: snapshots dblp 2026-10-03, orcid 2026-10-22, and the retrieval date 2026-11-23 of the return set for openalex and crossref (got ${jsonencode(local.config_snapshots)})."
  }
  assert {
    condition     = length(local.config_input_globs) == 8 && alltrue([for g in local.config_input_globs : startswith(g, "subset-v2-10k/")]) && local.pipeline_config_sha256 == sha256(local.pipeline_input_text)
    error_message = "course inputs: eight globs under subset-v2-10k/, and the deployed checksum is the 10k input file's."
  }
}

run "no_neptune_worst_case" {
  command = plan
  variables {
    enable_neptune = false
  }
  assert {
    condition     = local.pipeline_worst_case_seconds == 39960
    error_message = "embedding rebalance: without Neptune the worst case must be 39960 s (666 minutes), got ${local.pipeline_worst_case_seconds}."
  }
}

run "selection_off_is_the_earlier_command" {
  command = plan
  # The export bound omitted as well (course.tfvars sets 10k to 1500000 since work order 33), so the
  # command is exactly the earlier one.
  variables {
    embedding_selection_policy            = "none"
    embedding_max_export_records_by_input = { samples = 0, "10k" = 0, "50k" = 2500000 }
  }
  assert {
    condition     = !strcontains(local.cmd_enqueue, "--selection") && !strcontains(local.cmd_enqueue, "--max-candidate-units") && endswith(local.cmd_enqueue, "'--max-rejects', '0'")
    error_message = "selection: with policy none cmd_enqueue must end with --max-rejects and carry no selection flag: ${local.cmd_enqueue}"
  }
}

run "per_input_values_follow_the_input" {
  command = plan
  variables {
    embedding_max_export_records_by_input = { samples = 0, "10k" = 2500000, "50k" = 0 }
    er_jvm_max_heap_gib_by_input          = { samples = 6, "10k" = 5, "50k" = 6 }
  }
  assert {
    condition     = endswith(local.cmd_enqueue, "'--max-export-records', '2500000'")
    error_message = "export limit: the selected input's value must be passed as --max-export-records: ${local.cmd_enqueue}"
  }
  assert {
    condition     = endswith(local.pipeline_definition.States.EntityResolutionStage.Parameters.Step.HadoopJarStep["Args.$"], "'--jvm-max-heap', '5g')")
    error_message = "ER heap: the selected input's heap (5) must be passed."
  }
}

run "larger_primary_node_only" {
  command = plan
  variables {
    emr_primary_instance_type    = "r5.2xlarge"
    er_jvm_max_heap_gib_by_input = { samples = 6, "10k" = 44, "50k" = 12 }
  }
  assert {
    condition     = local.emr_instance_groups[0].InstanceType == "r5.2xlarge" && local.emr_instance_groups[1].InstanceType == "m5.xlarge"
    error_message = "option (b): emr_primary_instance_type changes the primary node only."
  }
  assert {
    condition     = local.er_heap_headroom_gib == 20 && endswith(local.pipeline_definition.States.EntityResolutionStage.Parameters.Step.HadoopJarStep["Args.$"], "'--jvm-max-heap', '44g')")
    error_message = "option (b): r5.2xlarge has the derived 20 GiB headroom, so 44 GiB (64 - 20) is accepted."
  }
}

run "larger_primary_above_its_headroom" {
  command = plan
  variables {
    emr_primary_instance_type    = "r5.2xlarge"
    er_jvm_max_heap_gib_by_input = { samples = 6, "10k" = 45, "50k" = 12 }
  }
  expect_failures = [terraform_data.toggle_guards]
}

run "r5_xlarge_primary_bound" {
  command = plan
  variables {
    emr_primary_instance_type    = "r5.xlarge"
    er_jvm_max_heap_gib_by_input = { samples = 6, "10k" = 19, "50k" = 12 }
  }
  assert {
    condition     = local.er_heap_headroom_gib == 13 && local.er_jvm_max_heap_gib == 19
    error_message = "option (b): r5.xlarge has the derived 13 GiB headroom, so 19 GiB (32 - 13) is accepted."
  }
}

run "target_above_cap" {
  command = plan
  variables {
    embedding_selection_target = 10001
  }
  expect_failures = [var.embedding_selection_target]
}

run "target_zero" {
  command = plan
  variables {
    embedding_selection_target = 0
  }
  expect_failures = [var.embedding_selection_target]
}

run "target_above_max_units" {
  command = plan
  variables {
    embedding_max_units = 5000
  }
  expect_failures = [terraform_data.toggle_guards]
}

run "candidate_cap_below_target" {
  command = plan
  variables {
    embedding_max_candidate_units = 9000
  }
  expect_failures = [terraform_data.toggle_guards]
}

run "export_records_out_of_range" {
  command = plan
  variables {
    embedding_max_export_records_by_input = { samples = 0, "10k" = 0, "50k" = 5000001 }
  }
  expect_failures = [var.embedding_max_export_records_by_input]
}

# Work order 22: the measured m5.xlarge headroom (10 GiB) refuses the 10 GiB heap of pipeline run
# p15-10k-01, and every heap above 6 GiB.
run "headroom_refuses_the_p15_10k_01_heap" {
  command = plan
  variables {
    er_jvm_max_heap_gib_by_input = { samples = 6, "10k" = 10, "50k" = 12 }
  }
  expect_failures = [terraform_data.toggle_guards]
}

run "heap_one_above_the_m5_xlarge_bound" {
  command = plan
  variables {
    er_jvm_max_heap_gib_by_input = { samples = 6, "10k" = 7, "50k" = 12 }
  }
  expect_failures = [terraform_data.toggle_guards]
}

run "heap_above_primary_memory" {
  command = plan
  variables {
    er_jvm_max_heap_gib_by_input = { samples = 6, "10k" = 13, "50k" = 12 }
  }
  expect_failures = [terraform_data.toggle_guards]
}

run "heap_on_unrecorded_instance_type" {
  command = plan
  variables {
    emr_instance_type = "c5.xlarge"
  }
  expect_failures = [terraform_data.toggle_guards]
}

run "unknown_input" {
  command = plan
  variables {
    pipeline_input = "100k"
  }
  expect_failures = [var.pipeline_input]
}

run "input_declared_but_not_deployed" {
  command = plan
  variables {
    pipeline_input = "50k"
    # The 50k heap (12 GiB) does not fit an m5.xlarge primary (work order 22); a larger primary
    # isolates the binding refusal from the heap guard.
    emr_primary_instance_type = "r5.2xlarge"
  }
  expect_failures = [terraform_data.config_input_binding]
}
