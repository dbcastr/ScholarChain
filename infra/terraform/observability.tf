# Observability: log-derived metrics, one dashboard, a bounded set of alarms.
#
# Alarm cost is per ALARM METRIC, not per alarm: a metric-math alarm is billed for every metric in
# its expression, and a Metrics Insights query alarm for every metric its query analyzes
# (https://docs.aws.amazon.com/AmazonCloudWatch/latest/monitoring/cloudwatch_billing.html). The
# course defaults have 6 alarms = 4 standard alarm metrics (2 DLQ, 1 job age, 1 pipeline) plus 2
# DynamoDB throttle query alarms that analyze up to 8 table metrics each (up to 16). The two
# service alarms (5 + 6 metrics) exist only with enable_services. The five API p95 latency alarms
# (Phase 15 work order 02) exist only with enable_ingress, and Application Auto Scaling adds its
# own managed target-tracking alarms (autoscaling.tf). README.md has the estimate.
#
# Metric sources:
#   API latency and errors : CloudWatch Logs metric filters on the services' one-JSON-object-per-
#                            line request log (modules/services/.../http/Pipeline.scala event
#                            "request" with service, route, status, latencyMs; logback.xml prints
#                            the message only).
#   startup and job errors : events "startup_failed" (ServiceProcess.scala) and
#                            "job_message_rejected" (Composition.rejectLog).
#   EMR, ECS, SQS, Neptune, DynamoDB, Step Functions: AWS namespaces.
#   LLM usage              : AWS/Bedrock InputTokenCount, OutputTokenCount, Invocations,
#                            InvocationLatency, InvocationThrottles per ModelId.
#   S3 Vectors clients     : GAP. S3 Vectors publishes no CloudWatch metrics that this stack could
#                            find, and the services expose dependency outcomes only on the
#                            authenticated Prometheus endpoint GET /metrics, not in logs. The
#                            dashboard shows query-api latency as the proxy until the services log
#                            dependency calls (see the Phase 12 report, BLOCKED-ON).

locals {
  metric_namespace = "ScholarChain/${var.environment}"

  service_metric_filters = merge(
    { for s, _ in local.api_services : "${s}-latency" => {
      service = s
      name    = "RequestLatencyMs"
      pattern = "{ $.event = \"request\" }"
      value   = "$.latencyMs"
      unit    = "Milliseconds"
    } },
    { for s, _ in local.api_services : "${s}-5xx" => {
      service = s
      name    = "Http5xx"
      pattern = "{ $.event = \"request\" && $.status >= 500 }"
      value   = "1"
      unit    = "Count"
    } },
    { for s, _ in local.api_services : "${s}-4xx" => {
      service = s
      name    = "Http4xx"
      pattern = "{ $.event = \"request\" && $.status >= 400 && $.status < 500 }"
      value   = "1"
      unit    = "Count"
    } },
    { for s, _ in local.services : "${s}-startup-failed" => {
      service = s
      name    = "StartupFailures"
      pattern = "{ $.event = \"startup_failed\" }"
      value   = "1"
      unit    = "Count"
    } },
    { for s in ["query-api", "query-worker"] : "${s}-job-rejected" => {
      service = s
      name    = "JobMessagesRejected"
      pattern = "{ $.event = \"job_message_rejected\" }"
      value   = "1"
      unit    = "Count"
    } },
  )
}

resource "aws_cloudwatch_log_metric_filter" "service" {
  for_each = local.service_metric_filters

  name           = "${local.prefix}-${each.key}"
  log_group_name = aws_cloudwatch_log_group.service[each.value.service].name
  pattern        = each.value.pattern

  metric_transformation {
    name       = each.value.name
    namespace  = local.metric_namespace
    value      = each.value.value
    unit       = each.value.unit
    dimensions = { Service = "$.service" }
  }
}

# ---------------------------------------------------------------------------------------------
# Dashboard
# ---------------------------------------------------------------------------------------------
locals {
  queue_names = [for q in values(local.all_queues) : q.name]
  table_names = [for t in values(aws_dynamodb_table.this) : t.name]

  dashboard_widgets = concat(
    [
      {
        type = "metric", x = 0, y = 0, width = 12, height = 6
        properties = {
          title   = "API latency p95 (ms), from request logs", region = local.region, stat = "p95", period = 300, view = "timeSeries"
          metrics = [for s, _ in local.api_services : [local.metric_namespace, "RequestLatencyMs", "Service", s]]
        }
      },
      {
        type = "metric", x = 12, y = 0, width = 12, height = 6
        properties = {
          title = "API errors (5xx and 4xx), startup failures, rejected job messages", region = local.region, stat = "Sum", period = 300, view = "timeSeries"
          metrics = concat(
            [for s, _ in local.api_services : [local.metric_namespace, "Http5xx", "Service", s]],
            [for s, _ in local.api_services : [local.metric_namespace, "Http4xx", "Service", s]],
            [for s, _ in local.services : [local.metric_namespace, "StartupFailures", "Service", s]],
            [for s in ["query-api", "query-worker"] : [local.metric_namespace, "JobMessagesRejected", "Service", s]],
          )
        }
      },
      {
        type = "metric", x = 0, y = 6, width = 12, height = 6
        properties = {
          title = "ECS CPU and memory utilization (%)", region = local.region, stat = "Average", period = 300, view = "timeSeries"
          metrics = concat(
            [for s, _ in local.services : ["AWS/ECS", "CPUUtilization", "ClusterName", aws_ecs_cluster.main.name, "ServiceName", s]],
            [for s, _ in local.services : ["AWS/ECS", "MemoryUtilization", "ClusterName", aws_ecs_cluster.main.name, "ServiceName", s]],
          )
        }
      },
      {
        type = "metric", x = 12, y = 6, width = 12, height = 6
        properties = {
          title = "SQS depth and oldest message age", region = local.region, stat = "Maximum", period = 300, view = "timeSeries"
          metrics = concat(
            [for n in local.queue_names : ["AWS/SQS", "ApproximateNumberOfMessagesVisible", "QueueName", n]],
            [for n in local.queue_names : ["AWS/SQS", "ApproximateAgeOfOldestMessage", "QueueName", n, { yAxis = "right" }]],
          )
        }
      },
      {
        type = "metric", x = 0, y = 12, width = 12, height = 6
        properties = {
          title = "DynamoDB consumed capacity and throttles", region = local.region, stat = "Sum", period = 300, view = "timeSeries"
          metrics = concat(
            [for n in local.table_names : ["AWS/DynamoDB", "ConsumedWriteCapacityUnits", "TableName", n]],
            [for n in local.table_names : ["AWS/DynamoDB", "ConsumedReadCapacityUnits", "TableName", n]],
            [for n in local.table_names : ["AWS/DynamoDB", "WriteThrottleEvents", "TableName", n, { yAxis = "right" }]],
          )
        }
      },
      {
        type = "metric", x = 12, y = 12, width = 12, height = 6
        properties = {
          title = "LLM usage (Amazon Bedrock tokens, invocations, throttles, latency)", region = local.region, period = 300, view = "timeSeries"
          # Search expressions, one series per ModelId. Not Metrics Insights queries: "One metrics
          # array can include no more than one Metrics Insights query"
          # (https://docs.aws.amazon.com/AmazonCloudWatch/latest/monitoring/CloudWatch-Dashboard-Body-Structure.html),
          # while one graph may hold up to 100 search expressions
          # (https://docs.aws.amazon.com/AmazonCloudWatch/latest/monitoring/search-expression-syntax.html).
          # $${LABEL} is the CloudWatch dynamic label of each returned metric (HCL escape of ${LABEL}).
          metrics = [
            [{ expression = "SEARCH('{AWS/Bedrock,ModelId} MetricName=\"InputTokenCount\"', 'Sum')", id = "tin", label = "input tokens $${LABEL}" }],
            [{ expression = "SEARCH('{AWS/Bedrock,ModelId} MetricName=\"OutputTokenCount\"', 'Sum')", id = "tout", label = "output tokens $${LABEL}" }],
            [{ expression = "SEARCH('{AWS/Bedrock,ModelId} MetricName=\"Invocations\"', 'Sum')", id = "inv", label = "invocations $${LABEL}" }],
            [{ expression = "SEARCH('{AWS/Bedrock,ModelId} MetricName=\"InvocationThrottles\"', 'Sum')", id = "thr", label = "throttles $${LABEL}" }],
            [{ expression = "SEARCH('{AWS/Bedrock,ModelId} MetricName=\"InvocationLatency\"', 'Average')", id = "lat", label = "latency ms $${LABEL}", yAxis = "right" }],
          ]
        }
      },
      {
        type = "metric", x = 0, y = 18, width = 12, height = 6
        properties = {
          title = "EMR clusters (all ScholarChain clusters, by JobFlowId)", region = local.region, period = 300, view = "timeSeries"
          # Search expressions, one series per JobFlowId (see the LLM usage widget: at most one
          # Metrics Insights query per metrics array).
          metrics = [
            [{ expression = "SEARCH('{AWS/ElasticMapReduce,JobFlowId} MetricName=\"YARNMemoryAvailablePercentage\"', 'Average')", id = "mem", label = "YARN memory available % $${LABEL}" }],
            [{ expression = "SEARCH('{AWS/ElasticMapReduce,JobFlowId} MetricName=\"ContainerPending\"', 'Maximum')", id = "pend", label = "containers pending $${LABEL}" }],
            [{ expression = "SEARCH('{AWS/ElasticMapReduce,JobFlowId} MetricName=\"AppsFailed\"', 'Maximum')", id = "fail", label = "apps failed $${LABEL}" }],
          ]
        }
      },
      {
        type = "metric", x = 12, y = 18, width = 12, height = 6
        properties = {
          title = "Bounded pipeline executions", region = local.region, stat = "Sum", period = 300, view = "timeSeries"
          metrics = [
            ["AWS/States", "ExecutionsStarted", "StateMachineArn", aws_sfn_state_machine.pipeline.arn],
            ["AWS/States", "ExecutionsSucceeded", "StateMachineArn", aws_sfn_state_machine.pipeline.arn],
            ["AWS/States", "ExecutionsFailed", "StateMachineArn", aws_sfn_state_machine.pipeline.arn],
            ["AWS/States", "ExecutionsTimedOut", "StateMachineArn", aws_sfn_state_machine.pipeline.arn],
          ]
        }
      },
      {
        type = "text", x = 0, y = 24, width = 24, height = 3
        properties = {
          markdown = "**S3 Vectors clients:** no CloudWatch metric source exists yet (S3 Vectors publishes none that this stack found; the services expose dependency outcomes only on the authenticated `/metrics` endpoint). Use query-api latency and 5xx above as the proxy. Neptune widgets appear when `enable_neptune` is true."
        }
      },
    ],
    var.enable_neptune ? [
      {
        type = "metric", x = 0, y = 27, width = 24, height = 6
        properties = {
          title = "Neptune", region = local.region, stat = "Average", period = 300, view = "timeSeries"
          metrics = [
            ["AWS/Neptune", "CPUUtilization", "DBClusterIdentifier", local.neptune_cluster_identifier],
            ["AWS/Neptune", "TotalRequestsPerSec", "DBClusterIdentifier", local.neptune_cluster_identifier],
            ["AWS/Neptune", "MainRequestQueuePendingRequests", "DBClusterIdentifier", local.neptune_cluster_identifier],
            ["AWS/Neptune", "ServerlessDatabaseCapacity", "DBClusterIdentifier", local.neptune_cluster_identifier, { yAxis = "right" }],
          ]
        }
      },
    ] : [],
    # Phase 15 work order 02 (G2, G4): API p95 latency against its alarm threshold, and the task
    # counts of the autoscaled services.
    var.enable_ingress ? [
      {
        type = "metric", x = 0, y = 33, width = 12, height = 6
        properties = {
          title = "API p95 target response time (s; alarms at api_latency_p95_threshold_seconds)", region = local.region, stat = "p95", period = 60, view = "timeSeries"
          metrics = [
            for s in sort(keys(local.api_services)) :
            ["AWS/ApplicationELB", "TargetResponseTime", "TargetGroup", aws_lb_target_group.api[s].arn_suffix, "LoadBalancer", aws_lb.api[0].arn_suffix, { label = s }]
          ]
        }
      },
    ] : [],
    var.enable_services ? [
      {
        type = "metric", x = 12, y = 33, width = 12, height = 6
        properties = {
          title = "Autoscaled services: running and desired tasks (Container Insights)", region = local.region, stat = "Average", period = 60, view = "timeSeries"
          # One level of nesting removed, never more: each entry of `metrics` must stay an array
          # of strings with an optional final rendering object. flatten() removes every level
          # and turned these 4 rows into 28 loose values, which PutDashboard refused in deploy 1
          # of Phase 15 ("Should be array" at /widgets/11/properties/metrics/0..27; work order 19).
          # concat(<list of row lists>...) joins the per-service row lists only. Guarded by
          # tests/dashboard_body.tftest.hcl.
          metrics = concat([], [
            for s in local.scaled_services : [
              ["ECS/ContainerInsights", "RunningTaskCount", "ClusterName", aws_ecs_cluster.main.name, "ServiceName", s, { label = "${s} running" }],
              ["ECS/ContainerInsights", "DesiredTaskCount", "ClusterName", aws_ecs_cluster.main.name, "ServiceName", s, { label = "${s} desired" }],
            ]
          ]...)
        }
      },
    ] : []
  )
}

resource "aws_cloudwatch_dashboard" "main" {
  dashboard_name = "${local.prefix}-overview"
  dashboard_body = jsonencode({ widgets = local.dashboard_widgets })
}

# ---------------------------------------------------------------------------------------------
# Alarms -> alert topic
# ---------------------------------------------------------------------------------------------
resource "aws_cloudwatch_metric_alarm" "dlq_not_empty" {
  for_each = {
    embedding-dlq = aws_sqs_queue.embedding_dlq.name
    query-job-dlq = aws_sqs_queue.query_job_dlq.name
  }

  alarm_name          = "${local.prefix}-${each.key}-not-empty"
  alarm_description   = "Messages were dead-lettered on ${each.value}."
  namespace           = "AWS/SQS"
  metric_name         = "ApproximateNumberOfMessagesVisible"
  dimensions          = { QueueName = each.value }
  statistic           = "Maximum"
  period              = 300
  evaluation_periods  = 1
  threshold           = 0
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alerts.arn]
  ok_actions          = [aws_sns_topic.alerts.arn]
}

resource "aws_cloudwatch_metric_alarm" "query_job_age" {
  alarm_name          = "${local.prefix}-query-job-backlog-age"
  alarm_description   = "The oldest query job has waited longer than servicesRuntime.query.maxTimeoutMs allows a client to wait."
  namespace           = "AWS/SQS"
  metric_name         = "ApproximateAgeOfOldestMessage"
  dimensions          = { QueueName = aws_sqs_queue.query_job.name }
  statistic           = "Maximum"
  period              = 300
  evaluation_periods  = 2
  threshold           = 300
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alerts.arn]
  ok_actions          = [aws_sns_topic.alerts.arn]
}

resource "aws_cloudwatch_metric_alarm" "dynamodb_throttles" {
  for_each = { read = "ReadThrottleEvents", write = "WriteThrottleEvents" }

  alarm_name          = "${local.prefix}-dynamodb-${each.key}-throttles"
  alarm_description   = "DynamoDB ${each.key} requests were throttled (on-demand maximum throughput reached or a hot key)."
  evaluation_periods  = 1
  threshold           = 0
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alerts.arn]
  ok_actions          = [aws_sns_topic.alerts.arn]

  metric_query {
    id          = "throttles"
    expression  = "SELECT SUM(${each.value}) FROM SCHEMA(\"AWS/DynamoDB\", TableName)"
    period      = 300
    return_data = true
  }
}

resource "aws_cloudwatch_metric_alarm" "pipeline_failed" {
  alarm_name          = "${local.prefix}-pipeline-failed"
  alarm_description   = "A bounded pipeline execution failed or timed out."
  namespace           = "AWS/States"
  metric_name         = "ExecutionsFailed"
  dimensions          = { StateMachineArn = aws_sfn_state_machine.pipeline.arn }
  statistic           = "Sum"
  period              = 300
  evaluation_periods  = 1
  threshold           = 0
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alerts.arn]
}

resource "aws_cloudwatch_metric_alarm" "api_5xx" {
  # Only while the services exist: with enable_services off no task can emit the metric, and each
  # metric in the expression is a billed alarm metric.
  count = var.enable_services ? 1 : 0

  alarm_name          = "${local.prefix}-api-5xx"
  alarm_description   = "The APIs returned more than 5 server errors in 5 minutes (request-log metric filters)."
  evaluation_periods  = 1
  threshold           = 5
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alerts.arn]
  ok_actions          = [aws_sns_topic.alerts.arn]

  metric_query {
    id          = "total"
    expression  = "SUM(METRICS())"
    label       = "API 5xx"
    return_data = true
  }

  dynamic "metric_query" {
    for_each = keys(local.api_services)
    content {
      id = "m${metric_query.key}"
      metric {
        namespace   = local.metric_namespace
        metric_name = "Http5xx"
        dimensions  = { Service = metric_query.value }
        stat        = "Sum"
        period      = 300
      }
    }
  }

  depends_on = [aws_cloudwatch_log_metric_filter.service]
}

resource "aws_cloudwatch_metric_alarm" "startup_failures" {
  # Only while the services exist (see api_5xx).
  count = var.enable_services ? 1 : 0

  alarm_name          = "${local.prefix}-service-startup-failures"
  alarm_description   = "A service process refused to start (configuration, secret or dependency error)."
  evaluation_periods  = 1
  threshold           = 0
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alerts.arn]

  metric_query {
    id          = "total"
    expression  = "SUM(METRICS())"
    label       = "startup failures"
    return_data = true
  }

  dynamic "metric_query" {
    for_each = keys(local.services)
    content {
      id = "m${metric_query.key}"
      metric {
        namespace   = local.metric_namespace
        metric_name = "StartupFailures"
        dimensions  = { Service = metric_query.value }
        stat        = "Sum"
        period      = 300
      }
    }
  }

  depends_on = [aws_cloudwatch_log_metric_filter.service]
}

resource "aws_cloudwatch_metric_alarm" "neptune_cpu" {
  count = var.enable_neptune ? 1 : 0

  alarm_name          = "${local.prefix}-neptune-cpu"
  alarm_description   = "Neptune CPU above 80 % for 15 minutes."
  namespace           = "AWS/Neptune"
  metric_name         = "CPUUtilization"
  dimensions          = { DBClusterIdentifier = local.neptune_cluster_identifier }
  statistic           = "Average"
  period              = 300
  evaluation_periods  = 3
  threshold           = 80
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alerts.arn]
  ok_actions          = [aws_sns_topic.alerts.arn]
}

# API latency (Phase 15 work order 02, G4): p95 ALB TargetResponseTime per API target group, above
# api_latency_p95_threshold_seconds in 3 of 5 one-minute periods. Missing data (no requests in a
# minute; ALB then reports nothing) is not breaching. One alarm metric each (5 with ingress).
resource "aws_cloudwatch_metric_alarm" "api_latency_p95" {
  for_each = var.enable_ingress ? local.api_services : {}

  alarm_name          = "${local.prefix}-${each.key}-latency-p95"
  alarm_description   = "${each.key} p95 target response time above ${lookup(var.api_latency_p95_threshold_seconds, each.key, 2)} s in 3 of 5 minutes."
  namespace           = "AWS/ApplicationELB"
  metric_name         = "TargetResponseTime"
  dimensions          = { LoadBalancer = aws_lb.api[0].arn_suffix, TargetGroup = aws_lb_target_group.api[each.key].arn_suffix }
  extended_statistic  = "p95"
  period              = 60
  evaluation_periods  = 5
  datapoints_to_alarm = 3
  threshold           = lookup(var.api_latency_p95_threshold_seconds, each.key, 2)
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alerts.arn]
  ok_actions          = [aws_sns_topic.alerts.arn]
}

resource "aws_cloudwatch_metric_alarm" "alb_unhealthy" {
  for_each = var.enable_ingress ? local.api_services : {}

  alarm_name          = "${local.prefix}-${each.key}-unhealthy-targets"
  alarm_description   = "${each.key} has unhealthy ALB targets."
  namespace           = "AWS/ApplicationELB"
  metric_name         = "UnHealthyHostCount"
  dimensions          = { LoadBalancer = aws_lb.api[0].arn_suffix, TargetGroup = aws_lb_target_group.api[each.key].arn_suffix }
  statistic           = "Maximum"
  period              = 60
  evaluation_periods  = 5
  threshold           = 0
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alerts.arn]
  ok_actions          = [aws_sns_topic.alerts.arn]
}
