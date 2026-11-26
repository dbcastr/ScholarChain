# Neptune load-only mode and the graph-reset variables (Phase 15 work order 66; workflow.tf
# local.neptune_load_only_states, iam.tf ReadNeptuneGraphLockForLoadOnly, neptune.tf, variables.tf
# neptune_cluster_generation and neptune_deletion_protection, outputs.tf neptune_load_only). A plan
# of the root module with a MOCKED AWS provider: no credentials, no AWS call, no state. Run by
# scripts/tests/test-terraform-neptune-load-only.sh (gate G9 of scripts/check.sh) with
# environments/course.tfvars, for example
#   terraform -chdir=infra/terraform test -filter=tests/neptune_load_only.tftest.hcl \
#     -var-file=environments/course.tfvars
#
# Why: pipeline run p15-10k-06 left the Neptune graph lock held by graph run
# run-cdd1c95b... after a failed bulk load (agent-report-92). The load-only mode reruns only that
# run's neptune-load so the loader requests Neptune's stored loader errors and logs them, or a
# "details unavailable" line when that request fails; it must never run EMR or another stage,
# never load a graph run into a free cluster, and pass exactly the pipeline's neptune-load
# command. The graph-reset variables must keep the deployed cluster unchanged at their defaults.
#
# Every error_message starts with "load-only <kind>:" or "graph-reset <kind>:".
#   load-only input      ValidateRunInput's first choice is the load-only rule (mode exactly
#                        neptune-load-only, a run-* graphRunId) to NeptuneLoadOnlyReadLock; its
#                        second is the pipeline rule, which requires mode to be absent, to
#                        CreateCluster;
#   load-only closure    every Next, Default, Choices[*].Next and Catch[*].Next of every state names
#                        an existing state;
#   load-only isolation  every target of a NeptuneLoadOnly* state is a NeptuneLoadOnly* state or
#                        TaskExitCodeMissing (no EMR, record, loader or embedding state), and only
#                        ValidateRunInput leads into a NeptuneLoadOnly* state;
#   load-only lock       NeptuneLoadOnlyReadLock is one consistent dynamodb:getItem of
#                        (neptune-graph/<cluster>, CURRENT) in ArtifactRegistry, and
#                        NeptuneLoadOnlyLockHeldByRun continues only when the lock's runId equals
#                        graphRunId (default: NeptuneLoadOnlyLockNotHeldByRun, a Fail state);
#   load-only rundir     the run directory is derived from graphRunId as
#                        s3://<graph bucket>/graph/spark-graph-analytics/run=<id>/, the same shape
#                        CheckStageRecords accepts for the pipeline;
#   load-only command    NeptuneLoadOnly's Parameters, TimeoutSeconds and Retry are exactly
#                        NeptuneLoad's (same task definition, command, bound, network);
#   load-only outcome    exit 0 -> NeptuneLoadOnlyLoadCompleted, exit 6 (success output or the
#                        TaskFailed cause) -> NeptuneLoadOnlyErrorsRequested, each recording
#                        {outcome, neptuneLoadExitCode} at $.loadOnlyOutcome before the Succeed
#                        state; any other numeric code -> NeptuneLoadOnlyFailed;
#   load-only iam        pipeline_states has exactly one dynamodb statement: GetItem on the
#                        ArtifactRegistry table only, ForAllValues:StringEquals dynamodb:LeadingKeys
#                        = [the lock artifact], and the pipeline-operator's lock read names the same
#                        key; its DynamoDB decrypt is kms:Decrypt through DynamoDB only;
#   load-only output     output neptune_load_only names the mode, the schema, the lock and the state
#                        timeout;
#   load-only off        with enable_neptune = false there is no NeptuneLoadOnly* state, no lock
#                        statement, and ValidateRunInput has only the pipeline rule;
#   graph-reset default  generation 1 and protection on: identifier <prefix>-graph, deletion
#                        protection true, final snapshot <prefix>-graph-final, instance
#                        <prefix>-graph-0, log groups /aws/neptune/<prefix>-graph/{audit,slowquery};
#   graph-reset gen2     generation 2: identifier <prefix>-graph-g2 everywhere (cluster, instance,
#                        final snapshot, log groups, lock key in the state machine, both IAM lock
#                        reads and the output), deletion protection on; the subnet group, both
#                        parameter groups and the security group keep their names (reused);
#   graph-reset unlock   neptune_deletion_protection = false lifts the cluster's protection and
#                        changes nothing else of its identity;
#   graph-reset refused  generation 0 and 2.5 are refused by the variable's validation.
#   graph-reset class    (Phase 15 work order 74) plan B's lines (generation 2, db.r8g.large,
#                        protection on) create the new writer <prefix>-graph-g2-0 on db.r8g.large
#                        with the reused instance parameter group; generation 2 on db.t4g.medium
#                        (the later scale-back) keeps the writer's identifier; a class outside
#                        the reviewed list (db.r8g.xlarge) is refused by the variable's
#                        validation.

mock_provider "aws" {
  override_during = plan

  mock_resource "aws_kms_key" {
    defaults = {
      arn    = "arn:aws:kms:us-east-1:111122223333:key/00000000-0000-4000-8000-000000000000"
      key_id = "00000000-0000-4000-8000-000000000000"
    }
  }
  mock_resource "aws_dynamodb_table" {
    defaults = { arn = "arn:aws:dynamodb:us-east-1:111122223333:table/mock-table" }
  }
  mock_resource "aws_ecs_task_definition" {
    defaults = {
      arn                  = "arn:aws:ecs:us-east-1:111122223333:task-definition/mock-family:1"
      arn_without_revision = "arn:aws:ecs:us-east-1:111122223333:task-definition/mock-family"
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

# Inputs that the environment files leave to the operator (placeholders, never real values).
variables {
  budget_notification_email = "budget-alerts@example.invalid"
  image_tag                 = "0000000000000000000000000000000000000000"
  # TEST-NET-1 (RFC 5737): the real list comes only from TF_VAR_ingress_allowed_cidrs.
  ingress_allowed_cidrs = ["192.0.2.0/24"]
}

run "load_only_states" {
  command = plan

  # The graph-reset variables at their defaults, whatever the environment file holds (after a human
  # graph reset, course.tfvars carries a later generation; run variables take precedence).
  variables {
    neptune_cluster_generation  = 1
    neptune_deletion_protection = true
  }

  assert {
    condition     = var.enable_neptune
    error_message = "load-only setup: the test expects course.tfvars with enable_neptune"
  }

  assert {
    condition = (
      length(local.pipeline_definition.States.ValidateRunInput.Choices) == 2 &&
      local.pipeline_definition.States.ValidateRunInput.Choices[0].Next == "NeptuneLoadOnlyReadLock" &&
      contains(local.pipeline_definition.States.ValidateRunInput.Choices[0].And, { Variable = "$.mode", StringEquals = "neptune-load-only" }) &&
      contains(local.pipeline_definition.States.ValidateRunInput.Choices[0].And, { Variable = "$.graphRunId", StringMatches = "run-*" }) &&
      contains(local.pipeline_definition.States.ValidateRunInput.Choices[0].And, { Variable = "$.graphRunId", IsString = true }) &&
      local.pipeline_definition.States.ValidateRunInput.Choices[1].Next == "CreateCluster" &&
      contains(local.pipeline_definition.States.ValidateRunInput.Choices[1].And, { Variable = "$.mode", IsPresent = false }) &&
      contains(local.pipeline_definition.States.ValidateRunInput.Choices[1].And, { Variable = "$.neptuneLoad", IsBoolean = true }) &&
      local.pipeline_definition.States.ValidateRunInput.Default == "RunInputInvalid"
    )
    error_message = "load-only input: ValidateRunInput must route mode neptune-load-only with a run-* graphRunId to NeptuneLoadOnlyReadLock first, and a pipeline input (no mode, boolean neptuneLoad) to CreateCluster"
  }

  assert {
    condition = alltrue(flatten([
      for name, s in local.pipeline_definition.States : [
        for t in compact(concat(
          [try(s.Next, ""), try(s.Default, "")],
          [for c in try(s.Choices, []) : c.Next],
          [for c in try(s.Catch, []) : c.Next],
        )) : contains(keys(local.pipeline_definition.States), t)
      ]
    ]))
    error_message = "load-only closure: every state target (Next, Default, Choices, Catch) must name an existing state"
  }

  assert {
    condition = alltrue(flatten([
      for name, s in local.pipeline_definition.States : [
        for t in compact(concat(
          [try(s.Next, ""), try(s.Default, "")],
          [for c in try(s.Choices, []) : c.Next],
          [for c in try(s.Catch, []) : c.Next],
        )) : startswith(t, "NeptuneLoadOnly") || t == "TaskExitCodeMissing"
      ] if startswith(name, "NeptuneLoadOnly")
      ])) && alltrue(flatten([
      for name, s in local.pipeline_definition.States : [
        for t in compact(concat(
          [try(s.Next, ""), try(s.Default, "")],
          [for c in try(s.Choices, []) : c.Next],
          [for c in try(s.Catch, []) : c.Next],
        )) : !startswith(t, "NeptuneLoadOnly")
      ] if !startswith(name, "NeptuneLoadOnly") && name != "ValidateRunInput"
    ])) && length([for name, s in local.pipeline_definition.States : name if startswith(name, "NeptuneLoadOnly")]) == 12
    error_message = "load-only isolation: the 12 NeptuneLoadOnly* states may lead only to each other or TaskExitCodeMissing (no EMR, record, loader or embedding state), and only ValidateRunInput may lead into them"
  }

  assert {
    condition = (
      endswith(local.pipeline_definition.States.NeptuneLoadOnlyReadLock.Resource, ":states:::dynamodb:getItem") &&
      local.pipeline_definition.States.NeptuneLoadOnlyReadLock.Parameters.TableName == aws_dynamodb_table.this["artifact-registry"].name &&
      local.pipeline_definition.States.NeptuneLoadOnlyReadLock.Parameters.Key == { artifactName = { S = "neptune-graph/${local.prefix}-graph" }, version = { S = "CURRENT" } } &&
      local.pipeline_definition.States.NeptuneLoadOnlyReadLock.Parameters.ConsistentRead == true &&
      local.pipeline_definition.States.NeptuneLoadOnlyReadLock.Next == "NeptuneLoadOnlyLockHeldByRun" &&
      local.pipeline_definition.States.NeptuneLoadOnlyLockHeldByRun.Default == "NeptuneLoadOnlyLockNotHeldByRun" &&
      local.pipeline_definition.States.NeptuneLoadOnlyLockNotHeldByRun.Type == "Fail" &&
      length(local.pipeline_definition.States.NeptuneLoadOnlyLockHeldByRun.Choices) == 1 &&
      local.pipeline_definition.States.NeptuneLoadOnlyLockHeldByRun.Choices[0].Next == "NeptuneLoadOnlyRunDirectory" &&
      contains(local.pipeline_definition.States.NeptuneLoadOnlyLockHeldByRun.Choices[0].And, { Variable = "$.graphLock.Item.runId.S", StringEqualsPath = "$.graphRunId" }) &&
      contains(local.pipeline_definition.States.NeptuneLoadOnlyLockHeldByRun.Choices[0].And, { Variable = "$.graphLock.Item.runId.S", IsPresent = true })
    )
    error_message = "load-only lock: NeptuneLoadOnlyReadLock must read (neptune-graph/<cluster>, CURRENT) consistently from ArtifactRegistry, and only a lock held by graphRunId may continue (otherwise NeptuneLoadOnlyLockNotHeldByRun)"
  }

  assert {
    condition = (
      local.pipeline_definition.States.NeptuneLoadOnlyRunDirectory.Parameters.spark.parsed["runId.$"] == "$.graphRunId" &&
      local.pipeline_definition.States.NeptuneLoadOnlyRunDirectory.Parameters.spark.parsed["runDirectory.$"] == "States.Format('s3://${aws_s3_bucket.data["graph"].bucket}/graph/spark-graph-analytics/run={}/', $.graphRunId)" &&
      local.pipeline_definition.States.NeptuneLoadOnlyRunDirectory.ResultPath == "$.records" &&
      contains(local.pipeline_definition.States.CheckStageRecords.Choices[0].And, { Variable = local.spark_run_dir, StringMatches = "s3://${aws_s3_bucket.data["graph"].bucket}/graph/spark-graph-analytics/run=*/" })
    )
    error_message = "load-only rundir: the run directory must be s3://<graph bucket>/graph/spark-graph-analytics/run=<graphRunId>/ at $.records.spark.parsed, the shape CheckStageRecords accepts"
  }

  assert {
    condition = (
      # The network values (subnet and security group IDs) are unknown in a mocked plan, so the
      # shared part is compared by key set here, and test-terraform-neptune-load-only.sh checks
      # statically that both states take it from merge(local.ecs_run_common, ...).
      toset(keys(local.pipeline_definition.States.NeptuneLoadOnly.Parameters)) == toset(keys(local.pipeline_definition.States.NeptuneLoad.Parameters)) &&
      local.pipeline_definition.States.NeptuneLoadOnly.Parameters.TaskDefinition == local.pipeline_definition.States.NeptuneLoad.Parameters.TaskDefinition &&
      jsonencode(local.pipeline_definition.States.NeptuneLoadOnly.Parameters.Overrides) == jsonencode(local.pipeline_definition.States.NeptuneLoad.Parameters.Overrides) &&
      local.pipeline_definition.States.NeptuneLoadOnly.Parameters.LaunchType == local.pipeline_definition.States.NeptuneLoad.Parameters.LaunchType &&
      local.pipeline_definition.States.NeptuneLoadOnly.Parameters.EnableExecuteCommand == false &&
      local.pipeline_definition.States.NeptuneLoadOnly.TimeoutSeconds == local.pipeline_definition.States.NeptuneLoad.TimeoutSeconds &&
      jsonencode(local.pipeline_definition.States.NeptuneLoadOnly.Retry) == jsonencode(local.pipeline_definition.States.NeptuneLoad.Retry) &&
      local.pipeline_definition.States.NeptuneLoadOnly.Resource == local.pipeline_definition.States.NeptuneLoad.Resource &&
      strcontains(local.pipeline_definition.States.NeptuneLoad.Parameters.Overrides.ContainerOverrides[0]["Command.$"], "'neptune-load', '--graph-run-id', $.records.spark.parsed.runId, '--graph-run-dir', $.records.spark.parsed.runDirectory, '--max-rejects'")
    )
    error_message = "load-only command: NeptuneLoadOnly must run exactly NeptuneLoad's Parameters (task definition, neptune-load command and arguments, network), TimeoutSeconds and Retry"
  }

  assert {
    condition = (
      local.pipeline_definition.States.NeptuneLoadOnlyExit.Choices[0] == merge(local.exit_rules.task.code0, { Next = "NeptuneLoadOnlyLoadCompleted" }) &&
      local.pipeline_definition.States.NeptuneLoadOnlyExit.Choices[1] == merge(local.exit_rules.task.code6, { Next = "NeptuneLoadOnlyErrorsRequested" }) &&
      local.pipeline_definition.States.NeptuneLoadOnlyExit.Choices[2] == merge(local.exit_rules.task.present, { Next = "NeptuneLoadOnlyFailed" }) &&
      length(local.pipeline_definition.States.NeptuneLoadOnlyExit.Choices) == 3 &&
      local.pipeline_definition.States.NeptuneLoadOnlyExited6.Choices == [merge(local.exit_rules.loadonly.code6, { Next = "NeptuneLoadOnlyErrorsRequested" })] &&
      local.pipeline_definition.States.NeptuneLoadOnlyExited6.Default == "NeptuneLoadOnlyFailed" &&
      local.pipeline_definition.States.NeptuneLoadOnly.Catch[0] == { ErrorEquals = ["States.TaskFailed"], ResultPath = "$.loadOnlyError", Next = "NeptuneLoadOnlyExitCode" } &&
      local.pipeline_definition.States.NeptuneLoadOnlyErrorsRequested.Result == { outcome = "LOAD_FAILED_ERRORS_REQUESTED", neptuneLoadExitCode = 6 } &&
      local.pipeline_definition.States.NeptuneLoadOnlyLoadCompleted.Result == { outcome = "LOAD_COMPLETED", neptuneLoadExitCode = 0 } &&
      local.pipeline_definition.States.NeptuneLoadOnlyErrorsRequested.ResultPath == "$.loadOnlyOutcome" &&
      local.pipeline_definition.States.NeptuneLoadOnlyErrorsRequested.Next == "NeptuneLoadOnlySucceeded" &&
      local.pipeline_definition.States.NeptuneLoadOnlySucceeded.Type == "Succeed" &&
      local.pipeline_definition.States.NeptuneLoadOnlyFailed.Type == "Fail" &&
      strcontains(jsonencode(local.exit_rules.task.code6), "\"NumericEquals\":6")
    )
    error_message = "load-only outcome: exit 0 -> NeptuneLoadOnlyLoadCompleted, exit 6 (success output or TaskFailed cause) -> NeptuneLoadOnlyErrorsRequested, each recording {outcome, neptuneLoadExitCode} at $.loadOnlyOutcome, then Succeed; any other numeric code -> NeptuneLoadOnlyFailed"
  }

  assert {
    condition = length([
      for s in data.aws_iam_policy_document.pipeline_states.statement : s
      if length([for a in s.actions : a if startswith(a, "dynamodb:")]) > 0
      ]) == 1 && alltrue([
      for s in data.aws_iam_policy_document.pipeline_states.statement : (
        toset(s.actions) == toset(["dynamodb:GetItem"]) &&
        coalesce(s.effect, "Allow") == "Allow" &&
        toset(s.resources) == toset([aws_dynamodb_table.this["artifact-registry"].arn]) &&
        length(s.condition) == 1 &&
        one(s.condition).test == "ForAllValues:StringEquals" &&
        one(s.condition).variable == "dynamodb:LeadingKeys" &&
        toset(one(s.condition).values) == toset(["neptune-graph/${local.prefix}-graph"])
      )
      if length([for a in s.actions : a if startswith(a, "dynamodb:")]) > 0
      ]) && anytrue([
      for s in data.aws_iam_policy_document.pipeline_states.statement : (
        toset(s.actions) == toset(["kms:Decrypt"]) &&
        length(s.condition) == 1 &&
        one(s.condition).test == "StringEquals" &&
        one(s.condition).variable == "kms:ViaService" &&
        toset(one(s.condition).values) == toset(["dynamodb.us-east-1.amazonaws.com"])
      )
      ]) && anytrue([
      for s in data.aws_iam_policy_document.pipeline_operator.statement : (
        toset(s.actions) == toset(["dynamodb:GetItem"]) && toset(one(s.condition).values) == toset(["neptune-graph/${local.prefix}-graph"])
      )
    ])
    error_message = "load-only iam: pipeline_states must have exactly one dynamodb statement, Allow dynamodb:GetItem on the ArtifactRegistry table with ForAllValues:StringEquals dynamodb:LeadingKeys = [the lock artifact], a kms:Decrypt through DynamoDB only, and the pipeline-operator lock read must name the same key"
  }

  assert {
    condition = (
      output.neptune_load_only.supported == true &&
      output.neptune_load_only.schema == "neptune-load-only-v1" &&
      output.neptune_load_only.mode == "neptune-load-only" &&
      output.neptune_load_only.cluster_key == "${local.prefix}-graph" &&
      output.neptune_load_only.lock_artifact == "neptune-graph/${local.prefix}-graph" &&
      output.neptune_load_only.cluster_generation == 1 &&
      output.neptune_load_only.log_group == aws_cloudwatch_log_group.pipeline_task["storage-loader"].name &&
      output.neptune_load_only.log_stream_prefix == "pipeline/storage-loader/" &&
      output.neptune_load_only.state_timeout_seconds == local.pipeline_definition.States.NeptuneLoad.TimeoutSeconds &&
      output.neptune_load_only.start_retry_wait_seconds == local.ecs_start_retry_wait_seconds
    )
    error_message = "load-only output: output neptune_load_only must name the mode, schema neptune-load-only-v1, the cluster key and lock artifact, the storage-loader log group and stream prefix, and NeptuneLoad's state timeout"
  }

  assert {
    condition = (
      aws_neptune_cluster.graph[0].cluster_identifier == "${local.prefix}-graph" &&
      aws_neptune_cluster.graph[0].deletion_protection == true &&
      aws_neptune_cluster.graph[0].skip_final_snapshot == false &&
      aws_neptune_cluster.graph[0].final_snapshot_identifier == "${local.prefix}-graph-final" &&
      aws_neptune_cluster_instance.graph[0].identifier == "${local.prefix}-graph-0" &&
      aws_cloudwatch_log_group.neptune["audit"].name == "/aws/neptune/${local.prefix}-graph/audit" &&
      aws_cloudwatch_log_group.neptune["slowquery"].name == "/aws/neptune/${local.prefix}-graph/slowquery"
    )
    error_message = "graph-reset default: with generation 1 and protection on, the cluster must keep identifier <prefix>-graph, deletion protection, final snapshot <prefix>-graph-final, instance <prefix>-graph-0 and its log group names (no Neptune change in the default plan)"
  }
}

run "load_only_off_without_neptune" {
  command = plan

  variables {
    enable_neptune = false
  }

  assert {
    condition = (
      length([for name, s in local.pipeline_definition.States : name if startswith(name, "NeptuneLoadOnly")]) == 0 &&
      length(local.pipeline_definition.States.ValidateRunInput.Choices) == 1 &&
      local.pipeline_definition.States.ValidateRunInput.Choices[0].Next == "CreateCluster" &&
      contains(local.pipeline_definition.States.ValidateRunInput.Choices[0].And, { Variable = "$.mode", IsPresent = false }) &&
      length([
        for s in data.aws_iam_policy_document.pipeline_states.statement : s
        if length([for a in s.actions : a if startswith(a, "dynamodb:")]) > 0
      ]) == 0 &&
      output.neptune_load_only.supported == false
    )
    error_message = "load-only off: with enable_neptune = false there must be no NeptuneLoadOnly* state, no DynamoDB statement in pipeline_states, only the pipeline rule (no mode) in ValidateRunInput, and supported = false"
  }
}

run "graph_reset_generation_2" {
  command = plan

  variables {
    neptune_cluster_generation  = 2
    neptune_deletion_protection = true
  }

  assert {
    condition = (
      aws_neptune_cluster.graph[0].cluster_identifier == "${local.prefix}-graph-g2" &&
      aws_neptune_cluster.graph[0].deletion_protection == true &&
      aws_neptune_cluster.graph[0].final_snapshot_identifier == "${local.prefix}-graph-g2-final" &&
      aws_neptune_cluster_instance.graph[0].identifier == "${local.prefix}-graph-g2-0" &&
      aws_cloudwatch_log_group.neptune["audit"].name == "/aws/neptune/${local.prefix}-graph-g2/audit" &&
      aws_cloudwatch_log_group.neptune["slowquery"].name == "/aws/neptune/${local.prefix}-graph-g2/slowquery" &&
      local.pipeline_definition.States.NeptuneLoadOnlyReadLock.Parameters.Key.artifactName.S == "neptune-graph/${local.prefix}-graph-g2" &&
      output.neptune_load_only.cluster_key == "${local.prefix}-graph-g2" &&
      output.neptune_load_only.lock_artifact == "neptune-graph/${local.prefix}-graph-g2" &&
      output.neptune_load_only.cluster_generation == 2 &&
      anytrue([
        for s in data.aws_iam_policy_document.pipeline_states.statement : (
          toset(s.actions) == toset(["dynamodb:GetItem"]) && toset(one(s.condition).values) == toset(["neptune-graph/${local.prefix}-graph-g2"])
        )
      ]) &&
      anytrue([
        for s in data.aws_iam_policy_document.pipeline_operator.statement : (
          toset(s.actions) == toset(["dynamodb:GetItem"]) && toset(one(s.condition).values) == toset(["neptune-graph/${local.prefix}-graph-g2"])
        )
      ])
    )
    error_message = "graph-reset gen2: generation 2 must name <prefix>-graph-g2 for the cluster, instance, final snapshot, log groups, the state machine's lock key, both IAM lock reads and the output, with deletion protection on"
  }

  assert {
    condition = (
      aws_neptune_subnet_group.graph[0].name == "${local.prefix}-graph" &&
      aws_neptune_cluster_parameter_group.graph[0].name == "${local.prefix}-graph-cluster" &&
      aws_neptune_parameter_group.graph[0].name == "${local.prefix}-graph-instance" &&
      aws_security_group.neptune.name == "${local.prefix}-neptune" &&
      aws_neptune_cluster.graph[0].neptune_subnet_group_name == aws_neptune_subnet_group.graph[0].name &&
      aws_neptune_cluster.graph[0].neptune_cluster_parameter_group_name == aws_neptune_cluster_parameter_group.graph[0].name
    )
    error_message = "graph-reset gen2: the subnet group, both parameter groups and the security group must keep their names, so a new generation reuses them"
  }
}

run "graph_reset_protection_lifted" {
  command = plan

  variables {
    neptune_cluster_generation  = 1
    neptune_deletion_protection = false
  }

  assert {
    condition = (
      aws_neptune_cluster.graph[0].deletion_protection == false &&
      aws_neptune_cluster.graph[0].cluster_identifier == "${local.prefix}-graph" &&
      aws_neptune_cluster.graph[0].final_snapshot_identifier == "${local.prefix}-graph-final" &&
      aws_neptune_cluster.graph[0].skip_final_snapshot == false
    )
    error_message = "graph-reset unlock: neptune_deletion_protection = false must lift the cluster's protection and keep its identifier and final snapshot"
  }
}

run "graph_reset_generation_0_refused" {
  command = plan

  variables {
    neptune_cluster_generation = 0
  }
  expect_failures = [var.neptune_cluster_generation]
}

run "graph_reset_generation_fraction_refused" {
  command = plan

  variables {
    neptune_cluster_generation = 2.5
  }
  expect_failures = [var.neptune_cluster_generation]
}

# Plan B of the graph reset (work order 74): exactly the three course.tfvars lines of README
# "Replacing the graph: human procedure", step 2.
run "graph_reset_plan_b_class" {
  command = plan

  variables {
    neptune_cluster_generation  = 2
    neptune_instance_class      = "db.r8g.large"
    neptune_deletion_protection = true
    neptune_serverless          = false
    neptune_reader_count        = 0
  }

  assert {
    condition = (
      length(aws_neptune_cluster_instance.graph) == 1 &&
      aws_neptune_cluster_instance.graph[0].instance_class == "db.r8g.large" &&
      aws_neptune_cluster_instance.graph[0].identifier == "${local.prefix}-graph-g2-0" &&
      aws_neptune_cluster_instance.graph[0].neptune_parameter_group_name == aws_neptune_parameter_group.graph[0].name &&
      aws_neptune_cluster_instance.graph[0].publicly_accessible == false &&
      aws_neptune_cluster.graph[0].cluster_identifier == "${local.prefix}-graph-g2" &&
      aws_neptune_cluster.graph[0].deletion_protection == true &&
      aws_neptune_parameter_group.graph[0].family == var.neptune_parameter_group_family
    )
    error_message = "graph-reset class: plan B (generation 2, db.r8g.large, protection on) must create the single writer <prefix>-graph-g2-0 on db.r8g.large, private, with the reused instance parameter group, in a protected <prefix>-graph-g2 cluster"
  }
}

# The later scale-back (README "After the load: scaling the writer back"): generation 2 on
# db.t4g.medium keeps the writer's identity, so the class is an in-place modification, not a new
# instance. (The variable's default, db.t4g.medium, is checked statically by
# scripts/tests/test-terraform-neptune-load-only.sh, because after step 2 of "Replacing the graph"
# (plan B) course.tfvars carries plan B's class, db.r8g.large; before it, the class there is unset.)
run "graph_reset_scale_back_class" {
  command = plan

  variables {
    neptune_cluster_generation  = 2
    neptune_instance_class      = "db.t4g.medium"
    neptune_deletion_protection = true
    neptune_serverless          = false
    neptune_reader_count        = 0
  }

  assert {
    condition = (
      aws_neptune_cluster_instance.graph[0].instance_class == "db.t4g.medium" &&
      aws_neptune_cluster_instance.graph[0].identifier == "${local.prefix}-graph-g2-0" &&
      aws_neptune_cluster_instance.graph[0].apply_immediately == false
    )
    error_message = "graph-reset class: generation 2 on db.t4g.medium must keep the writer <prefix>-graph-g2-0 (an in-place class change, applied in the maintenance window: apply_immediately false)"
  }
}

run "graph_reset_class_refused" {
  command = plan

  variables {
    neptune_instance_class = "db.r8g.xlarge"
  }
  expect_failures = [var.neptune_instance_class]
}
