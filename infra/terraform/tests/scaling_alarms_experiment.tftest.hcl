# ECS autoscaling, API latency alarms and the experiment-operator role (Phase 15 work order 02:
# G2 autoscaling.tf and compute.tf aws_ecs_service.scaled, G4 observability.tf api_latency_p95,
# G1 iam.tf experiment_operator; repaired in Phase 15 repair 01). A plan of the root module with a
# MOCKED AWS provider: no credentials, no AWS call, no state. Run by
# scripts/tests/test-terraform-scaling.sh (gate G9 of scripts/check.sh) with
# environments/course.tfvars, for example
#   terraform -chdir=infra/terraform test -filter=tests/scaling_alarms_experiment.tftest.hcl \
#     -var-file=environments/course.tfvars
#
# Every assertion's error_message starts with "scaling <kind>:", "latency <kind>:" or
# "experiment <kind>:". It asserts that:
#   scaling split      query-api and graph-api are aws_ecs_service.scaled (desired_count ignored),
#                      every other service aws_ecs_service.service, and no service is in both;
#   scaling switch     every scaled service has a scalable target (ECS DesiredCount of its own
#                      service): [min, max] = the autoscaling variables while its count is above
#                      0, min = max = 0 at 0 (course.tfvars: graph-api, held at 0), min = max =
#                      count without ingress; policies exist only for the [min, max] targets;
#   scaling policies   per autoscaled service: a request policy on the metric math
#                      FILL(requests, 0) over AWS/ApplicationELB RequestCountPerTarget (Sum) of
#                      that service's own target group, and an ECSServiceAverageCPUUtilization
#                      policy, both target tracking with scale-in ENABLED and the configured
#                      targets and cooldowns;
#   scaling no-flap    review-report-01 finding 1: Application Auto Scaling scales in only when
#                      every policy with scale-in enabled is ready, so the request policy (which
#                      follows the load) must have scale-in enabled and its metric must never be
#                      missing (FILL). "No other policy may scale in alone" (for example a
#                      StepScaling policy on query-api, which target tracking cannot veto) is NOT
#                      asserted here: a terraform test reaches resources only by address and cannot
#                      enumerate every aws_appautoscaling_policy of the module, so an assertion over
#                      the two known policies could never fail (Phase 15 repair 02, review-report-02
#                      finding M1). scripts/tests/test-terraform-scaling.sh checks it statically
#                      (T1: the root module declares exactly the policies cpu and requests, no
#                      module call and no *.tf.json), and its mutation g (an extra StepScaling
#                      policy on query-api) must fail;
#   scaling zero       a scaled service set back to 0 keeps a 0/0 target (its tasks stop) and
#                      loses its policies;
#   scaling no-ingress without ingress the targets hold the configured count, with no policy;
#   scaling cycle2     with graph-api at 1 both services get 1..2 targets and both policies;
#   scaling guards     a scaled count outside [min, max], or max above max_tasks_per_service, is
#                      refused by the toggle guards;
#   latency alarms     one p95 TargetResponseTime alarm per API target group (distinct mocked
#                      target-group suffixes, so a wrong service's target group fails) with the
#                      configured threshold, 3 of 5 one-minute periods, missing data not breaching;
#   experiment actions the experiment-operator document grants exactly the runner's read actions,
#                      no others, and only Allow statements;
#   experiment kms     every kms statement is kms:Decrypt only, on the data key only, with a
#                      kms:ViaService condition (Step Functions with the pipeline state machine's
#                      encryption context, or S3);
#   experiment scope   the role's trust is the deployer trust document (a distinct mocked JSON),
#                      and that document allows only sts:AssumeRole by the deployer principals with
#                      aws:MultiFactorAuthPresent = true; the session is 7200 s.

mock_provider "aws" {
  override_during = plan

  mock_resource "aws_kms_key" {
    defaults = {
      arn    = "arn:aws:kms:us-east-1:111122223333:key/00000000-0000-4000-8000-000000000000"
      key_id = "00000000-0000-4000-8000-000000000000"
    }
  }
  mock_resource "aws_lb" {
    defaults = { arn = "arn:aws:elasticloadbalancing:us-east-1:111122223333:loadbalancer/app/mock-alb/0123456789abcdef", arn_suffix = "app/mock-alb/0123456789abcdef" }
  }
  mock_resource "aws_lb_target_group" {
    defaults = { arn = "arn:aws:elasticloadbalancing:us-east-1:111122223333:targetgroup/mock-tg/0123456789abcdef", arn_suffix = "targetgroup/mock-tg/0123456789abcdef" }
  }
  mock_resource "aws_ecs_cluster" {
    defaults = { arn = "arn:aws:ecs:us-east-1:111122223333:cluster/mock-cluster" }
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

# Distinct target-group suffixes per API (review-report-01 finding 6), so "the policy or alarm
# uses this service's own target group" is a real comparison.
override_resource {
  target          = aws_lb_target_group.api["query-api"]
  override_during = plan
  values          = { arn = "arn:aws:elasticloadbalancing:us-east-1:111122223333:targetgroup/mock-query-api/1111111111111111", arn_suffix = "targetgroup/mock-query-api/1111111111111111" }
}
override_resource {
  target          = aws_lb_target_group.api["graph-api"]
  override_during = plan
  values          = { arn = "arn:aws:elasticloadbalancing:us-east-1:111122223333:targetgroup/mock-graph-api/2222222222222222", arn_suffix = "targetgroup/mock-graph-api/2222222222222222" }
}
override_resource {
  target          = aws_lb_target_group.api["jobs-api"]
  override_during = plan
  values          = { arn = "arn:aws:elasticloadbalancing:us-east-1:111122223333:targetgroup/mock-jobs-api/3333333333333333", arn_suffix = "targetgroup/mock-jobs-api/3333333333333333" }
}
override_resource {
  target          = aws_lb_target_group.api["evidence-api"]
  override_during = plan
  values          = { arn = "arn:aws:elasticloadbalancing:us-east-1:111122223333:targetgroup/mock-evidence-api/4444444444444444", arn_suffix = "targetgroup/mock-evidence-api/4444444444444444" }
}
override_resource {
  target          = aws_lb_target_group.api["explain-api"]
  override_during = plan
  values          = { arn = "arn:aws:elasticloadbalancing:us-east-1:111122223333:targetgroup/mock-explain-api/5555555555555555", arn_suffix = "targetgroup/mock-explain-api/5555555555555555" }
}
# A distinct JSON for the deployer trust document, so "the role uses the deployer trust" fails for
# any other policy document (they keep the mock default).
override_data {
  target          = data.aws_iam_policy_document.deployer_trust
  override_during = plan
  values          = { json = "{\"Version\":\"2012-10-17\",\"Statement\":[{\"Sid\":\"mock-deployer-trust\"}]}" }
}

# Inputs that the environment files leave to the operator (placeholders, never real values).
variables {
  budget_notification_email = "budget-alerts@example.invalid"
  image_tag                 = "0000000000000000000000000000000000000000"
  # TEST-NET-1 (RFC 5737): the real list comes only from TF_VAR_ingress_allowed_cidrs.
  ingress_allowed_cidrs = ["192.0.2.0/24"]
}

run "course_cycle1" {
  command = plan

  assert {
    condition     = var.enable_services && var.enable_ingress && lookup(var.service_desired_counts, "query-api", 0) == 1 && lookup(var.service_desired_counts, "graph-api", 0) == 0
    error_message = "scaling setup: the test expects course.tfvars with services and ingress on, query-api at 1 and graph-api at 0 (Phase 15 cycle 1)"
  }

  assert {
    condition = (
      toset(keys(aws_ecs_service.scaled)) == toset(["query-api", "graph-api"]) &&
      length(setintersection(toset(keys(aws_ecs_service.scaled)), toset(keys(aws_ecs_service.service)))) == 0 &&
      toset(concat(keys(aws_ecs_service.scaled), keys(aws_ecs_service.service))) == toset(keys(local.services))
    )
    error_message = "scaling split: query-api and graph-api must be aws_ecs_service.scaled, every other service aws_ecs_service.service, each service exactly once"
  }

  assert {
    condition = toset(keys(aws_appautoscaling_target.service)) == toset(["query-api", "graph-api"]) && alltrue([
      for k, t in aws_appautoscaling_target.service : (
        t.service_namespace == "ecs" &&
        t.scalable_dimension == "ecs:service:DesiredCount" &&
        t.resource_id == "service/${local.prefix}-cluster/${k}"
      )
    ])
    error_message = "scaling switch: every scaled service needs a scalable target on the ECS DesiredCount of its own service"
  }

  assert {
    condition = (
      aws_appautoscaling_target.service["query-api"].min_capacity == var.service_autoscaling_min_tasks &&
      aws_appautoscaling_target.service["query-api"].max_capacity == var.service_autoscaling_max_tasks &&
      aws_appautoscaling_target.service["query-api"].min_capacity == 1 &&
      aws_appautoscaling_target.service["query-api"].max_capacity == 2
    )
    error_message = "scaling switch: query-api (count 1) must be scaled within min 1 and max 2 (the autoscaling variables)"
  }

  assert {
    condition     = aws_appautoscaling_target.service["graph-api"].min_capacity == 0 && aws_appautoscaling_target.service["graph-api"].max_capacity == 0
    error_message = "scaling switch: graph-api at 0 must be held at 0 by a 0/0 target (a target with min 1 would start it before Neptune holds a graph)"
  }

  assert {
    condition     = keys(aws_appautoscaling_policy.requests) == ["query-api"] && keys(aws_appautoscaling_policy.cpu) == ["query-api"]
    error_message = "scaling switch: policies only for the services whose count follows the load (query-api in cycle 1; none for graph-api held at 0)"
  }

  assert {
    condition = alltrue([
      for k, p in aws_appautoscaling_policy.requests : (
        p.policy_type == "TargetTrackingScaling" &&
        p.resource_id == aws_appautoscaling_target.service[k].resource_id &&
        one(p.target_tracking_scaling_policy_configuration).target_value == var.service_autoscaling_request_target &&
        one(p.target_tracking_scaling_policy_configuration).scale_out_cooldown == var.service_autoscaling_scale_out_cooldown_seconds &&
        one(p.target_tracking_scaling_policy_configuration).scale_in_cooldown == var.service_autoscaling_scale_in_cooldown_seconds &&
        length(one(p.target_tracking_scaling_policy_configuration).predefined_metric_specification) == 0 &&
        length(one(one(p.target_tracking_scaling_policy_configuration).customized_metric_specification).metrics) == 2 &&
        length([
          for m in one(one(p.target_tracking_scaling_policy_configuration).customized_metric_specification).metrics : m
          if m.id == "requests" && m.return_data == false && length(m.metric_stat) == 1 &&
          one(m.metric_stat).stat == "Sum" &&
          one(one(m.metric_stat).metric).namespace == "AWS/ApplicationELB" &&
          one(one(m.metric_stat).metric).metric_name == "RequestCountPerTarget" &&
          [for d in one(one(m.metric_stat).metric).dimensions : "${d.name}=${d.value}"] == ["TargetGroup=${aws_lb_target_group.api[k].arn_suffix}"]
        ]) == 1 &&
        length([
          for m in one(one(p.target_tracking_scaling_policy_configuration).customized_metric_specification).metrics : m
          if m.return_data == true && m.expression == "FILL(requests, 0)" && length(m.metric_stat) == 0
        ]) == 1
      )
    ])
    error_message = "scaling policies: the request policy must track FILL(requests, 0) over AWS/ApplicationELB RequestCountPerTarget (Sum) of the service's own target group, with the configured target and cooldowns"
  }

  assert {
    condition = alltrue([
      for k, p in aws_appautoscaling_policy.cpu : (
        p.policy_type == "TargetTrackingScaling" &&
        p.resource_id == aws_appautoscaling_target.service[k].resource_id &&
        one(p.target_tracking_scaling_policy_configuration).target_value == var.service_autoscaling_cpu_target &&
        one(p.target_tracking_scaling_policy_configuration).scale_out_cooldown == var.service_autoscaling_scale_out_cooldown_seconds &&
        one(p.target_tracking_scaling_policy_configuration).scale_in_cooldown == var.service_autoscaling_scale_in_cooldown_seconds &&
        one(one(p.target_tracking_scaling_policy_configuration).predefined_metric_specification).predefined_metric_type == "ECSServiceAverageCPUUtilization"
      )
    ])
    error_message = "scaling policies: the CPU policy must be target tracking on ECSServiceAverageCPUUtilization with the configured target and cooldowns"
  }

  assert {
    condition = alltrue([
      for k, _ in local.autoscaled : (
        one(aws_appautoscaling_policy.requests[k].target_tracking_scaling_policy_configuration).disable_scale_in == false &&
        one(aws_appautoscaling_policy.cpu[k].target_tracking_scaling_policy_configuration).disable_scale_in == false
      )
    ])
    error_message = "scaling no-flap: the request policy must have scale-in enabled, so that a scale-in needs it ready too (otherwise the CPU policy alone scales in during I/O-bound load and the service flaps), and the CPU policy keeps scale-in enabled so it vetoes a scale-in under CPU-bound load"
  }

  assert {
    condition = toset(keys(aws_cloudwatch_metric_alarm.api_latency_p95)) == toset(keys(local.api_services)) && alltrue([
      for k, a in aws_cloudwatch_metric_alarm.api_latency_p95 : (
        a.namespace == "AWS/ApplicationELB" &&
        a.metric_name == "TargetResponseTime" &&
        a.extended_statistic == "p95" &&
        a.period == 60 && a.evaluation_periods == 5 && a.datapoints_to_alarm == 3 &&
        a.threshold == var.api_latency_p95_threshold_seconds[k] &&
        a.comparison_operator == "GreaterThanThreshold" &&
        a.treat_missing_data == "notBreaching" &&
        a.dimensions["TargetGroup"] == aws_lb_target_group.api[k].arn_suffix &&
        startswith(a.dimensions["TargetGroup"], "targetgroup/mock-${k}/") &&
        a.dimensions["LoadBalancer"] == aws_lb.api[0].arn_suffix
      )
    ])
    error_message = "latency alarms: every API target group needs a p95 TargetResponseTime alarm on its OWN target group with its configured threshold, 3 of 5 one-minute periods, missing data not breaching"
  }

  assert {
    condition     = var.api_latency_p95_threshold_seconds["query-api"] == 20 && var.api_latency_p95_threshold_seconds["graph-api"] == 2
    error_message = "latency alarms: the default thresholds are query-api 20 s (below the 21 s synchronous deadline) and graph-api 2 s"
  }

  assert {
    condition = toset(flatten([for s in data.aws_iam_policy_document.experiment_operator.statement : s.actions])) == toset([
      "states:DescribeExecution", "states:GetExecutionHistory", "kms:Decrypt",
      "elasticmapreduce:ListClusters", "elasticmapreduce:DescribeCluster", "elasticmapreduce:ListSteps",
      "elasticmapreduce:ListInstanceGroups", "elasticmapreduce:ListInstances", "elasticmapreduce:GetManagedScalingPolicy",
      "elasticmapreduce:ListBootstrapActions",
      "s3:GetObject", "s3:ListBucket", "sqs:GetQueueAttributes", "ecs:DescribeServices", "cloudwatch:GetMetricData",
      "servicequotas:GetServiceQuota",
    ])
    error_message = "experiment actions: the experiment-operator role must grant exactly the runner's read actions (describe-cluster of the AWS CLI is composite: DescribeCluster, ListInstanceGroups, ListBootstrapActions; review-report-32 finding 2)"
  }

  assert {
    condition = alltrue([
      for s in data.aws_iam_policy_document.experiment_operator.statement : (
        toset(s.resources) == toset(["arn:aws:servicequotas:us-east-1:111122223333:bedrock/L-CCA5DF70"])
      )
      if contains(s.actions, "servicequotas:GetServiceQuota")
    ]) && jsonencode(var.experiment_bedrock_quota_codes) == jsonencode(["L-CCA5DF70"]) && jsonencode(output.experiment_bedrock_quota_codes) == jsonencode(["L-CCA5DF70"])
    error_message = "experiment actions: servicequotas:GetServiceQuota only on the listed Bedrock quota resources (L-CCA5DF70, Claude Haiku 4.5 cross-region requests per minute), the codes the runner reads from the outputs"
  }

  assert {
    condition = alltrue([
      for s in data.aws_iam_policy_document.experiment_operator.statement :
      coalesce(s.effect, "Allow") == "Allow" && length(coalesce(s.not_actions, [])) == 0 && length(coalesce(s.not_resources, [])) == 0
    ])
    error_message = "experiment actions: only plain Allow statements (no NotAction or NotResource)"
  }

  assert {
    condition = alltrue([
      for s in data.aws_iam_policy_document.experiment_operator.statement : (
        toset(s.actions) == toset(["kms:Decrypt"]) &&
        toset(s.resources) == toset([aws_kms_key.data.arn]) &&
        length([for c in s.condition : c if c.variable == "kms:ViaService" && c.test == "StringEquals"]) == 1 &&
        (
          (
            toset(one([for c in s.condition : c.values if c.variable == "kms:ViaService"])) == toset(["states.us-east-1.amazonaws.com"]) &&
            length([for c in s.condition : c if c.test == "StringEquals" && c.variable == "kms:EncryptionContext:aws:states:stateMachineArn" && toset(c.values) == toset([local.state_machine_arns.pipeline])]) == 1
          ) ||
          toset(one([for c in s.condition : c.values if c.variable == "kms:ViaService"])) == toset(["s3.us-east-1.amazonaws.com"])
        )
      )
      if contains(s.actions, "kms:Decrypt")
    ])
    error_message = "experiment kms: every kms statement must be kms:Decrypt only on the data key, through Step Functions with the pipeline state machine's encryption context, or through S3"
  }

  assert {
    condition = alltrue([
      for s in data.aws_iam_policy_document.experiment_operator.statement :
      alltrue([for a in s.actions : can(regex("^(states:(Describe|Get)|kms:Decrypt$|elasticmapreduce:(List|Describe|Get)|s3:(GetObject|ListBucket)$|sqs:GetQueueAttributes$|ecs:DescribeServices$|cloudwatch:GetMetricData$|servicequotas:GetServiceQuota$)", a))])
    ])
    error_message = "experiment actions: every action must be a read (Describe, Get, List)"
  }

  assert {
    condition = (
      aws_iam_role.experiment_operator.assume_role_policy == data.aws_iam_policy_document.deployer_trust.json &&
      strcontains(aws_iam_role.experiment_operator.assume_role_policy, "mock-deployer-trust")
    )
    error_message = "experiment scope: the experiment-operator role must use the deployer trust document (MFA), like the other operator roles"
  }

  assert {
    condition = (
      length(data.aws_iam_policy_document.deployer_trust.statement) == 1 &&
      toset(one(data.aws_iam_policy_document.deployer_trust.statement).actions) == toset(["sts:AssumeRole"]) &&
      coalesce(one(data.aws_iam_policy_document.deployer_trust.statement).effect, "Allow") == "Allow" &&
      length(one(data.aws_iam_policy_document.deployer_trust.statement).principals) == 1 &&
      one(one(data.aws_iam_policy_document.deployer_trust.statement).principals).type == "AWS" &&
      toset(one(one(data.aws_iam_policy_document.deployer_trust.statement).principals).identifiers) == toset(local.deployer_principals) &&
      length([
        for c in one(data.aws_iam_policy_document.deployer_trust.statement).condition : c
        if c.test == "Bool" && c.variable == "aws:MultiFactorAuthPresent" && toset(c.values) == toset(["true"])
      ]) == 1
    )
    error_message = "experiment scope: the deployer trust must allow only sts:AssumeRole by the deployer principals with aws:MultiFactorAuthPresent = true"
  }

  assert {
    condition     = aws_iam_role.experiment_operator.max_session_duration == 7200
    error_message = "experiment scope: the experiment-operator session is 7200 s (a run of up to maxDurationMinutes 100 plus collection; reviewer risk R-a)"
  }
}

run "scaled_service_back_to_zero" {
  command = plan

  variables {
    service_desired_counts = {
      query-api    = 0
      jobs-api     = 1
      evidence-api = 1
      graph-api    = 0
      explain-api  = 1
      query-worker = 1
    }
  }

  assert {
    condition = toset(keys(aws_appautoscaling_target.service)) == toset(["query-api", "graph-api"]) && alltrue([
      for k, t in aws_appautoscaling_target.service : t.min_capacity == 0 && t.max_capacity == 0
    ]) && length(aws_appautoscaling_policy.requests) == 0 && length(aws_appautoscaling_policy.cpu) == 0
    error_message = "scaling zero: a scaled service set to 0 keeps a 0/0 scalable target, which stops its tasks, and has no policy (review-report-01 finding 2)"
  }
}

run "no_ingress_holds_count" {
  command = plan

  variables {
    enable_ingress        = false
    ingress_allowed_cidrs = []
  }

  assert {
    condition = (
      aws_appautoscaling_target.service["query-api"].min_capacity == 1 && aws_appautoscaling_target.service["query-api"].max_capacity == 1 &&
      aws_appautoscaling_target.service["graph-api"].min_capacity == 0 && aws_appautoscaling_target.service["graph-api"].max_capacity == 0 &&
      length(aws_appautoscaling_policy.requests) == 0 && length(aws_appautoscaling_policy.cpu) == 0
    )
    error_message = "scaling no-ingress: without ingress there is no request metric, so each target holds the configured count (min = max) and no policy exists (a CPU-only policy would flap)"
  }
}

run "course_cycle2_graph_api_on" {
  command = plan

  variables {
    service_desired_counts = {
      query-api    = 1
      jobs-api     = 1
      evidence-api = 1
      graph-api    = 1
      explain-api  = 1
      query-worker = 1
    }
  }

  assert {
    condition = (
      toset(keys(aws_appautoscaling_target.service)) == toset(["query-api", "graph-api"]) &&
      alltrue([for k, t in aws_appautoscaling_target.service : t.min_capacity == 1 && t.max_capacity == 2]) &&
      toset(keys(aws_appautoscaling_policy.requests)) == toset(["query-api", "graph-api"]) &&
      toset(keys(aws_appautoscaling_policy.cpu)) == toset(["query-api", "graph-api"])
    )
    error_message = "scaling cycle2: with graph-api at 1 both scaled services must get 1..2 targets and both policies"
  }

  assert {
    condition = length([
      for m in one(one(aws_appautoscaling_policy.requests["graph-api"].target_tracking_scaling_policy_configuration).customized_metric_specification).metrics : m
      if m.id == "requests" && [for d in one(one(m.metric_stat).metric).dimensions : d.value] == ["targetgroup/mock-graph-api/2222222222222222"]
    ]) == 1
    error_message = "scaling cycle2: graph-api's request policy must read graph-api's own target group"
  }
}

run "guard_scaled_count_above_max" {
  command = plan

  variables {
    max_tasks_per_service = 4
    service_desired_counts = {
      query-api    = 3
      jobs-api     = 1
      evidence-api = 1
      graph-api    = 0
      explain-api  = 1
      query-worker = 1
    }
  }

  expect_failures = [terraform_data.toggle_guards]
}

run "guard_max_above_service_bound" {
  command = plan

  variables {
    service_autoscaling_max_tasks = 3
  }

  expect_failures = [terraform_data.toggle_guards]
}
