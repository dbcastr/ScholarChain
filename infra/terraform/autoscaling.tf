# ECS service autoscaling (Phase 15 work order 02, G2; repaired in Phase 15 repair 01): Application
# Auto Scaling target tracking on query-api and graph-api (compute.tf aws_ecs_service.scaled).
#
# Scalable target (symmetric switch, repair 01 finding 2). Every scaled service has a scalable
# target while enable_services is on:
#   count > 0 and enable_ingress   [service_autoscaling_min_tasks, service_autoscaling_max_tasks],
#                                  with the two policies below;
#   count = 0                      min = max = 0, no policy: the registration holds the service at
#                                  0 tasks;
#   count > 0, no ingress          min = max = count, no policy (no request metric to follow).
# "If the specified resource is ... active ..., it changes the resource's current capacity to a
# value that is inside of this range", also on an update of an existing target
# (https://docs.aws.amazon.com/autoscaling/application/APIReference/API_RegisterScalableTarget.html;
# ECS services accept a minimum of 0, and MinCapacity=0,MaxCapacity=0 is the documented way to
# take a target to zero: https://docs.aws.amazon.com/autoscaling/application/userguide/application-auto-scaling-tutorial.html).
# So setting a scaled service to 0 in service_desired_counts stops its tasks (Terraform ignores
# desired_count on these services, the target does not), and cycle 2 turns graph-api on by
# setting its count to 1: the bounds change from 0/0 to min/max and the update starts one task.
#
# Policies (two per autoscaled service, both target tracking, both with scale-in enabled):
#   requests  The scaling metric. Customized metric math FILL(requests, 0) over
#             AWS/ApplicationELB RequestCountPerTarget (Sum, one minute) of the service's own
#             target group: requests per task per minute, with 0 for a minute without a datapoint,
#             so the metric never has insufficient data and the policy can scale in once the load
#             ends. Target: service_autoscaling_request_target, default 10 in variables.tf; the
#             course environment sets 4 (course.tfvars, Phase 15 work order 04, decision-05:
#             under the Haiku quota of 10 per minute only a target below 10 can be reached
#             without throttling; experiment D, d-query-scaling). With target 4, more than 4
#             requests per minute for 3 minutes adds the second task (max 2). AWS documents FILL(m1,0) as the way to use 0 when no metric is reported
#             (https://docs.aws.amazon.com/comprehend/latest/dg/targettracking.html, "Considerations")
#             and metric math in target tracking for ECS services
#             (https://docs.aws.amazon.com/autoscaling/application/userguide/application-auto-scaling-target-tracking-metric-math.html;
#             not supported only for Keyspaces, DynamoDB, EMR, MSK and Neptune targets). Observed in
#             this account on 2026-11-19 (GetMetricData, 6 hours, one-minute periods): ALB published
#             RequestCountPerTarget = 0 every minute for every target group with healthy targets,
#             nothing for graph-api's empty target group, and FILL(m, 0) returned 360 zeros for both.
#   cpu       ECSServiceAverageCPUUtilization: a second scale-out trigger for CPU-bound load, and a
#             second condition for scale-in.
# Why this does not flap (repair 01 finding 1): "It will scale out ... if any of the target
# tracking policies are ready for scale out, but will scale in only if all of the target tracking
# policies (with the scale-in portion enabled) are ready to scale in", and with several policies
# it "scales based on the policy that provides the largest capacity"
# (https://docs.aws.amazon.com/autoscaling/application/userguide/target-tracking-scaling-policy-overview.html,
# "Multiple scaling policies"; the same rule on the ECS page
# https://docs.aws.amazon.com/AmazonECS/latest/developerguide/service-autoscaling-targettracking.html).
# While requests keep arriving at R per minute in total, the request policy asks for ceil(R /
# target) tasks and "won't scale-in if it calculates that removing a minimum unit of capacity would
# likely bring the metric back above the target value" (same overview page), so the CPU policy
# (idle CPU during I/O-bound load) can no longer remove a task during the load. Once the load ends,
# FILL turns the missing datapoints into 0, both policies are ready, and the service scales in to
# the minimum. The timing (alarm datapoints and cooldowns) is in README.md "Phase 15 work order 02", paragraph "G2, ECS autoscaling".

locals {
  # Fixed set: moving a service between aws_ecs_service.service and .scaled needs a moved block.
  scaled_services = ["query-api", "graph-api"]

  # Scalable-target bounds of every scaled service while enable_services is on (see the header).
  scaled_target_bounds = {
    for s in local.scaled_services : s => (
      var.enable_ingress && lookup(var.service_desired_counts, s, 0) > 0
      ? { min = var.service_autoscaling_min_tasks, max = var.service_autoscaling_max_tasks }
      : { min = lookup(var.service_desired_counts, s, 0), max = lookup(var.service_desired_counts, s, 0) }
    )
    if var.enable_services
  }

  # The services whose count follows the load (the ones with policies).
  autoscaled = {
    for s in local.scaled_services : s => s
    if var.enable_services && var.enable_ingress && lookup(var.service_desired_counts, s, 0) > 0
  }

  # Metric math IDs of the request policy (must start with a lowercase letter).
  request_metric_id = "requests"
  request_load_id   = "load"
}

resource "aws_appautoscaling_target" "service" {
  for_each = local.scaled_target_bounds

  service_namespace  = "ecs"
  scalable_dimension = "ecs:service:DesiredCount"
  resource_id        = "service/${aws_ecs_cluster.main.name}/${aws_ecs_service.scaled[each.key].name}"
  min_capacity       = each.value.min
  max_capacity       = each.value.max
  # No resource tags beyond the provider default_tags (tags.tf audits every explicit `tags`).
}

resource "aws_appautoscaling_policy" "requests" {
  for_each = local.autoscaled

  name               = "${local.prefix}-${each.key}-requests"
  policy_type        = "TargetTrackingScaling"
  service_namespace  = aws_appautoscaling_target.service[each.key].service_namespace
  scalable_dimension = aws_appautoscaling_target.service[each.key].scalable_dimension
  resource_id        = aws_appautoscaling_target.service[each.key].resource_id

  target_tracking_scaling_policy_configuration {
    target_value       = var.service_autoscaling_request_target
    disable_scale_in   = false
    scale_out_cooldown = var.service_autoscaling_scale_out_cooldown_seconds
    scale_in_cooldown  = var.service_autoscaling_scale_in_cooldown_seconds

    customized_metric_specification {
      metrics {
        id          = local.request_metric_id
        label       = "ALB requests per target per minute (${each.key})"
        return_data = false

        metric_stat {
          stat = "Sum"

          metric {
            namespace   = "AWS/ApplicationELB"
            metric_name = "RequestCountPerTarget"

            dimensions {
              name  = "TargetGroup"
              value = aws_lb_target_group.api[each.key].arn_suffix
            }
          }
        }
      }

      metrics {
        id          = local.request_load_id
        label       = "Requests per task per minute, 0 without traffic (${each.key})"
        expression  = "FILL(${local.request_metric_id}, 0)"
        return_data = true
      }
    }
  }
}

resource "aws_appautoscaling_policy" "cpu" {
  for_each = local.autoscaled

  name               = "${local.prefix}-${each.key}-cpu"
  policy_type        = "TargetTrackingScaling"
  service_namespace  = aws_appautoscaling_target.service[each.key].service_namespace
  scalable_dimension = aws_appautoscaling_target.service[each.key].scalable_dimension
  resource_id        = aws_appautoscaling_target.service[each.key].resource_id

  target_tracking_scaling_policy_configuration {
    target_value = var.service_autoscaling_cpu_target
    # Enabled on purpose: a scale-in then needs BOTH policies ready (low requests and low CPU).
    disable_scale_in   = false
    scale_out_cooldown = var.service_autoscaling_scale_out_cooldown_seconds
    scale_in_cooldown  = var.service_autoscaling_scale_in_cooldown_seconds

    predefined_metric_specification {
      predefined_metric_type = "ECSServiceAverageCPUUtilization"
    }
  }
}
