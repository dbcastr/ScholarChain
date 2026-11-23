# CloudWatch dashboard body structure (Phase 15 work order 19; observability.tf
# aws_cloudwatch_dashboard.main). A plan of the root module with a MOCKED AWS provider: no
# credentials, no AWS call, no state. Run by scripts/tests/test-terraform-dashboard.sh (gate G9 of
# scripts/check.sh) with environments/course.tfvars, for example
#   terraform -chdir=infra/terraform test -filter=tests/dashboard_body.tftest.hcl \
#     -var-file=environments/course.tfvars
#
# The defect it catches: deploy 1 of Phase 15 (reports/deployments/20261123T224734Z-cf94167280aa)
# ended APPLY_FAILED because PutDashboard refused the body with 56 validation errors at
# /widgets/11/properties/metrics/0..27: "Should be array" and "Field "metrics" has to be an array
# of array of strings, with an optional metricRenderer object as last element". The autoscaled-
# services widget wrapped its rows in flatten(), which removes every level of nesting, so 4 rows of
# 7 values became 28 loose values. terraform validate and plan cannot see this: the body is a
# string to the provider, and only the CloudWatch API checks its structure.
#
# The assertions run on the rendered body (jsondecode of the planned dashboard_body), so they see
# exactly the JSON that PutDashboard would receive. Every error_message starts with
# "dashboard <kind>:". Reference: the CloudWatch dashboard body structure,
# https://docs.aws.amazon.com/AmazonCloudWatch/latest/monitoring/CloudWatch-Dashboard-Body-Structure.html
#   count     with course.tfvars (services, ingress and Neptune on) there are 12 widgets, and the
#             autoscaled-services widget (index 11) has one RunningTaskCount and one
#             DesiredTaskCount row per autoscaled service (2 x 2 = 4 rows);
#   metrics   every entry of every metric widget's `metrics` is an array (never a bare string or
#             object), non-empty, whose elements are strings, except that the LAST element may be
#             one rendering-properties object (a metric row ends with it optionally; an expression
#             row is exactly that one object);
#   render    every rendering-properties object uses only the documented keys (color, label,
#             period, stat, visible, yAxis, id, expression, region, accountId); yAxis is left or
#             right; an id starts with a lowercase letter and is unique in its widget; an
#             expression row has an expression and an id; a metric row has a namespace and a
#             metric name before its options;
#   insights  at most one Metrics Insights query (an expression starting with SELECT) per metrics
#             array ("One metrics array can include no more than one Metrics Insights query");
#   widgets   every widget is a metric or text widget with integer x 0-23, y >= 0, width 1-24,
#             height 1-1000 and x + width <= 24; a metric widget has a non-empty metrics array,
#             region = the stack Region, a view of the documented set, a period that is a multiple
#             of 60 (at least 60) and a documented statistic when set; a text widget has only a
#             non-empty markdown (and optionally background);
#   layout    no two widgets overlap on the grid.
# Not modelled: dimension names valid for a namespace, metric existence, and render-time limits
# other than the Metrics Insights one (500 metrics per graph, 100 search expressions per graph);
# the course widgets stay far below both.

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
  # The pipeline widget names the state machine ARN; without a default it is unknown during the
  # plan, and so would be the whole rendered body.
  mock_resource "aws_sfn_state_machine" {
    defaults = { arn = "arn:aws:states:us-east-1:111122223333:stateMachine:mock-state-machine" }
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

run "course_dashboard" {
  command = plan

  assert {
    condition     = var.enable_services && var.enable_ingress && var.enable_neptune
    error_message = "dashboard setup: the test expects course.tfvars with services, ingress and Neptune on, so that every conditional widget is rendered"
  }

  assert {
    condition = (
      length(jsondecode(aws_cloudwatch_dashboard.main.dashboard_body).widgets) == 12 &&
      startswith(jsondecode(aws_cloudwatch_dashboard.main.dashboard_body).widgets[11].properties.title, "Autoscaled services") &&
      length(jsondecode(aws_cloudwatch_dashboard.main.dashboard_body).widgets[11].properties.metrics) == 2 * length(local.scaled_services)
    )
    error_message = "dashboard count: with services, ingress and Neptune on the dashboard has 12 widgets, and widget 11 (autoscaled services) has one running and one desired row per autoscaled service"
  }

  assert {
    condition = alltrue(flatten([
      for w in jsondecode(aws_cloudwatch_dashboard.main.dashboard_body).widgets : [
        for row in try(w.properties.metrics, []) : try(
          startswith(jsonencode(row), "[") && length(row) >= 1 && alltrue([
            for i, e in row : startswith(jsonencode(e), "\"") || (i == length(row) - 1 && startswith(jsonencode(e), "{"))
          ]),
          false
        )
      ] if w.type == "metric"
    ]))
    error_message = "dashboard metrics: every entry of a metric widget's metrics must be an array of strings with an optional rendering-properties object as its last element (never a bare string or object; flatten() removes every nesting level, so join row lists with concat(<list of row lists>...))"
  }

  assert {
    condition = alltrue(flatten([
      for w in jsondecode(aws_cloudwatch_dashboard.main.dashboard_body).widgets : [
        for row in try(w.properties.metrics, []) : try(
          startswith(jsonencode(row[length(row) - 1]), "{") ? (
            length(setsubtract(keys(row[length(row) - 1]), ["color", "label", "period", "stat", "visible", "yAxis", "id", "expression", "region", "accountId"])) == 0 &&
            contains(["left", "right"], lookup(row[length(row) - 1], "yAxis", "left")) &&
            can(regex("^[a-z][A-Za-z0-9_]*$", lookup(row[length(row) - 1], "id", "a"))) &&
            (length(row) == 1 ? (lookup(row[length(row) - 1], "expression", "") != "" && lookup(row[length(row) - 1], "id", "") != "") : length(row) >= 3)
          ) : length(row) >= 2,
          false
        )
      ] if w.type == "metric"
    ]))
    error_message = "dashboard render: a rendering-properties object may use only color, label, period, stat, visible, yAxis, id, expression, region and accountId; yAxis is left or right; an id starts with a lowercase letter; an expression row has an expression and an id; a metric row has a namespace and a metric name"
  }

  assert {
    condition = alltrue([
      for w in jsondecode(aws_cloudwatch_dashboard.main.dashboard_body).widgets : try(
        length([for row in w.properties.metrics : try(row[length(row) - 1].id, "") if try(row[length(row) - 1].id, "") != ""]) ==
        length(distinct([for row in w.properties.metrics : try(row[length(row) - 1].id, "") if try(row[length(row) - 1].id, "") != ""])),
        false
      ) if w.type == "metric"
    ])
    error_message = "dashboard render: every id must be unique within its widget"
  }

  assert {
    condition = alltrue([
      for w in jsondecode(aws_cloudwatch_dashboard.main.dashboard_body).widgets : try(
        length([
          for row in w.properties.metrics : 1
          if startswith(jsonencode(row[length(row) - 1]), "{") && startswith(upper(trimspace(lookup(row[length(row) - 1], "expression", ""))), "SELECT")
        ]) <= 1,
        false
      ) if w.type == "metric"
    ])
    error_message = "dashboard insights: a metrics array may hold at most one Metrics Insights query (expression starting with SELECT); use one widget per query or SEARCH expressions"
  }

  assert {
    condition = alltrue([
      for w in jsondecode(aws_cloudwatch_dashboard.main.dashboard_body).widgets : try(
        contains(["metric", "text"], w.type) &&
        floor(w.x) == w.x && w.x >= 0 && w.x <= 23 &&
        floor(w.y) == w.y && w.y >= 0 &&
        floor(w.width) == w.width && w.width >= 1 && w.width <= 24 &&
        floor(w.height) == w.height && w.height >= 1 && w.height <= 1000 &&
        w.x + w.width <= 24 &&
        (
          w.type == "metric" ? (
            startswith(jsonencode(w.properties.metrics), "[") && length(w.properties.metrics) >= 1 && length(w.properties.metrics) <= 500 &&
            w.properties.region == "us-east-1" &&
            contains(["timeSeries", "singleValue", "gauge", "bar", "pie", "table"], lookup(w.properties, "view", "timeSeries")) &&
            (lookup(w.properties, "period", 300) >= 60 && lookup(w.properties, "period", 300) % 60 == 0) &&
            can(regex("^(SampleCount|Average|Sum|Minimum|Maximum|p[0-9]{1,2}(\\.[0-9]+)?)$", lookup(w.properties, "stat", "Average")))
            ) : (
            length(setsubtract(keys(w.properties), ["markdown", "background"])) == 0 &&
            trimspace(w.properties.markdown) != ""
          )
        ),
        false
      )
    ])
    error_message = "dashboard widgets: every widget must be a metric or text widget on the 24-column grid (integer x 0-23, y >= 0, width 1-24, height 1-1000, x + width <= 24); a metric widget needs 1-500 metrics, the stack Region, a documented view, a period that is a multiple of 60 and a documented stat; a text widget only a non-empty markdown (and background)"
  }

  assert {
    condition = alltrue(flatten([
      for i, a in jsondecode(aws_cloudwatch_dashboard.main.dashboard_body).widgets : [
        for j, b in jsondecode(aws_cloudwatch_dashboard.main.dashboard_body).widgets : !(
          a.x < b.x + b.width && b.x < a.x + a.width && a.y < b.y + b.height && b.y < a.y + a.height
        ) if j > i
      ]
    ]))
    error_message = "dashboard layout: two widgets overlap on the grid"
  }
}
