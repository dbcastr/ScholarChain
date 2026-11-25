# Course inputs, embedding rebalance, selection flags and stage sizing (Phase 15 work order 13;
# decisions 07 and 08; agent-reports 19 to 24; the timeouts of work order 43: embed-enqueue 1200 s,
# embed-work sessions 3300 s). The selection target and --max-units follow the provider state of
# environments/course.tfvars (work order 45): bedrock 9250 and 20000, voyage 10250 and 10500
# (decision-14), so this file passes in both states and the switch changes no test. The embedding
# provider switch itself is tests/embedding_provider.tftest.hcl and
# tests/embedding_provider_bedrock.tftest.hcl (the voyage hard bound 10500 is accepted there). A
# plan of the root module with a MOCKED AWS provider: no credentials, no AWS call, no state. Run by scripts/tests/test-terraform-course-inputs.sh with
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
    condition     = local.task_bound.enqueue == 1200 && local.task_bound.work == 3300 + 1200 + 60 && var.embed_work_max_iterations == 3
    error_message = "embedding timeouts: embed-enqueue's bound must be 1200 s and embed-work's 3300 + 1200 + 60 s, three sessions (work order 43)."
  }
  assert {
    condition     = var.enable_neptune && local.pipeline_worst_case_seconds == 44340 && var.pipeline_timeout_minutes == 750
    error_message = "timeouts: with Neptune and the course wait of 3600 s the worst case must be 44340 s (739 minutes) under pipeline_timeout_minutes 750 (work order 54; got ${local.pipeline_worst_case_seconds} s)."
  }
  assert {
    condition     = var.neptune_load_max_wait_seconds == 3600 && local.task_bound.neptune == 4500 && strcontains(local.cmd_neptune, "'4500', ") && strcontains(local.cmd_neptune, "'--max-wait-seconds', '3600'")
    error_message = "neptune-load: course.tfvars waits 3600 s for the bulk load (work order 54), so the task bound is 3600 + 900 = 4500 s and the command passes --max-wait-seconds 3600: ${local.cmd_neptune}"
  }
  # The two provider states of course.tfvars (work order 45): bedrock 9250 / 20000 (decision-08,
  # within the 9,900-call Bedrock capacity), voyage 10250 / 10500 (decision-14).
  assert {
    condition     = strcontains(local.cmd_enqueue, "'--selection-policy', 'embedding-selection-v1', '--selection-target', '${local.voyage_active ? 10250 : 9250}', '--max-candidate-units', '400000'")
    error_message = "selection: cmd_enqueue must pass embedding-selection-v1, the target of the ${var.embedding_provider} state (bedrock 9250, voyage 10250) and candidate cap 400000: ${local.cmd_enqueue}"
  }
  assert {
    condition     = strcontains(local.cmd_enqueue, "'--max-units', '${local.voyage_active ? 10500 : 20000}'") && strcontains(local.cmd_enqueue, "'--max-estimated-tokens', '10000000'")
    error_message = "selection: cmd_enqueue must pass the --max-units of the ${var.embedding_provider} state (bedrock 20000, voyage the decision-14 hard bound 10500) and --max-estimated-tokens 10000000 (about 3x the 3.2M tokens of 10,500 units): ${local.cmd_enqueue}"
  }
  assert {
    condition     = strcontains(local.cmd_work, "'--max-duration-seconds', '3300'") && strcontains(local.cmd_work, "'--max-input-tokens', '5000000'") && endswith(local.cmd_work, "'--max-dead-letters', '0'")
    error_message = "embed-work: --max-duration-seconds 3300, --max-input-tokens 5000000 and --max-dead-letters 0 (work order 43): ${local.cmd_work}"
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
    condition     = local.pipeline_worst_case_seconds == 39360
    error_message = "embedding timeouts: without Neptune the worst case must be 39360 s (656 minutes), got ${local.pipeline_worst_case_seconds}."
  }
}

# Work order 54: the variables.tf default wait (1800 s) keeps the earlier 709-minute worst case,
# inside the variables.tf default timeout of 720.
run "default_neptune_wait_worst_case" {
  command = plan
  variables {
    neptune_load_max_wait_seconds = 1800
    pipeline_timeout_minutes      = 720
  }
  assert {
    condition     = local.pipeline_worst_case_seconds == 42540 && local.task_bound.neptune == 2700
    error_message = "timeouts: at the 1800 s default wait the worst case must be 42540 s (709 minutes) and neptune-load's bound 2700 s (got ${local.pipeline_worst_case_seconds} s, ${local.task_bound.neptune} s)."
  }
}

# Work order 54: one minute below the 739-minute worst case of the course wait is refused by the
# toggle guard, and one above the raised validation bound (750) by the variable itself.
run "timeout_below_course_worst_case" {
  command = plan
  variables {
    pipeline_timeout_minutes = 738
  }
  expect_failures = [terraform_data.toggle_guards]
}

run "timeout_above_validation_bound" {
  command = plan
  variables {
    pipeline_timeout_minutes = 751
  }
  expect_failures = [var.pipeline_timeout_minutes]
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

# One above the decision-14 hard bound is refused by the validation (10500 itself is accepted in
# tests/embedding_provider.tftest.hcl, under voyage; the bedrock capacity guard refuses it).
run "target_above_cap" {
  command = plan
  variables {
    embedding_selection_target = 10501
  }
  expect_failures = [var.embedding_selection_target]
}

# The longer embed-enqueue bound fits only with the shorter embed-work sessions: the decision-08
# session length (3600 s) with Neptune is 43440 s (724 minutes) at the default Neptune wait, above
# 720, and 45240 s (754 minutes) with the course wait of 3600 s, above the course 750 (work order
# 54); refused.
run "enqueue_1200_with_3600_sessions_refused" {
  command = plan
  variables {
    embed_work_max_duration_seconds = 3600
  }
  expect_failures = [terraform_data.toggle_guards]
}

run "target_zero" {
  command = plan
  variables {
    embedding_selection_target = 0
  }
  expect_failures = [var.embedding_selection_target]
}

# Below the target of either provider state (bedrock 9250, voyage 10250).
run "target_above_max_units" {
  command = plan
  variables {
    embedding_max_units = 9249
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
