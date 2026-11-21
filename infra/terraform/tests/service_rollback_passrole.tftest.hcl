# Service-rollback PassRole guard (Phase 14 repair 32; iam.tf service_rollback_states
# PassServiceTaskRoles). A plan of the root module with a MOCKED AWS provider: no credentials, no
# AWS call, no state. Run by scripts/tests/test-terraform-service-rollback-passrole.sh (gate G9 of
# scripts/check.sh) with the committed environment variable files, for example
#   terraform -chdir=infra/terraform test -filter=tests/service_rollback_passrole.tftest.hcl \
#     -var-file=environments/course.tfvars
#
# The defect it catches: deploy 3's automatic rollback (scripts/rollback.sh --from-deploy, execution
# rollback-query-api-20261119T014347Z of the service-rollback state machine) failed on its first
# service with "is not authorized to perform: iam:PassRole on resource: ...role/<prefix>-ecs-execution".
# UpdateService to a task definition that names an execution role and a task role needs
# iam:PassRole on both. The role had ecs:UpdateService only, and smoke check S6 only checks that
# the state machine is ACTIVE, so the defect stayed invisible until a real rollback.
#
# Every assertion's error_message starts with "passrole <kind>:". It asserts that:
#   binding   the service-rollback state machine runs as role service_rollback_states and the
#             inline role policy service_rollback_states is attached to it (that the policy takes
#             data.aws_iam_policy_document.service_rollback_states.json is checked statically by
#             the script named above, because the policy attribute is unknown during a plan);
#   count     the document has exactly one Allow statement that may grant iam:PassRole (the exact
#             action, or a trailing-wildcard action that covers it, or any NotAction statement);
#   shape     that statement is exactly: Allow iam:PassRole, no NotResource, exactly one condition,
#             StringEquals iam:PassedToService = ["ecs-tasks.amazonaws.com"];
#   wildcard  no resource of that statement contains "*" or "?";
#   resources its resources are exactly the execution role and the six service task roles (seven
#             distinct ARNs, the mocked role ARNs below);
#   coverage  for every service, the execution role and the task role that its task definition
#             (aws_ecs_task_definition.service[<service>]) names are among those resources, and
#             every service has a task definition;
#   update    (Phase 14 repair 33, review 35: with every service task role passable, one service
#             must not be switchable to another service's task definition)
#     count     exactly one Allow statement that may grant ecs:UpdateService (the exact action, a
#               trailing-wildcard action that covers it, or any NotAction statement) per service;
#     shape     each is exactly: Allow ecs:UpdateService, no NotAction or NotResource, exactly one
#               resource, exactly two conditions, ArnEquals ecs:cluster = [the cluster] and ArnLike
#               ecs:task-definition = [one value];
#     wildcard  that resource is one named service of this cluster (no * or ?, so never
#               service/<cluster>/*) and that value is one named family with any revision
#               (task-definition/<family>:*, so never <prefix>-*:*);
#     binding   every statement allows on the service named in its resource only that service's own
#               family (<prefix>-<service>), every service has such a statement, and each
#               service's task definition family is <prefix>-<service>;
#     service   every ECS service (when enabled) is named by its local.services key on this
#               cluster, so the ARNs in the statements are the services' real ARNs.
# Not modelled (code review covers them): a wildcard in the middle of an action, other roles or
# managed policies attached to the role, and permission boundaries or SCPs.

# override_during = plan: the mocked computed attributes (ARNs, IDs) are known during the plan, so
# the statement's resources can be compared with the role ARNs without an apply.
mock_provider "aws" {
  override_during = plan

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

# Distinct, known ARNs per role, so "the statement names role X" is a real comparison.
override_resource {
  target          = aws_iam_role.service_rollback_states
  override_during = plan
  values = {
    arn = "arn:aws:iam::111122223333:role/mock-service-rollback-states"
    id  = "mock-service-rollback-states"
  }
}
override_resource {
  target          = aws_iam_role.ecs_execution
  override_during = plan
  values = {
    arn = "arn:aws:iam::111122223333:role/mock-ecs-execution"
    id  = "mock-ecs-execution"
  }
}
override_resource {
  target          = aws_ecs_cluster.main
  override_during = plan
  values = {
    arn = "arn:aws:ecs:us-east-1:111122223333:cluster/mock-cluster"
    id  = "arn:aws:ecs:us-east-1:111122223333:cluster/mock-cluster"
  }
}
override_resource {
  target          = aws_iam_role.loader
  override_during = plan
  values = {
    arn = "arn:aws:iam::111122223333:role/mock-loader"
    id  = "mock-loader"
  }
}
override_resource {
  target          = aws_iam_role.task["query-api"]
  override_during = plan
  values          = { arn = "arn:aws:iam::111122223333:role/mock-query-api-task", id = "mock-query-api-task" }
}
override_resource {
  target          = aws_iam_role.task["jobs-api"]
  override_during = plan
  values          = { arn = "arn:aws:iam::111122223333:role/mock-jobs-api-task", id = "mock-jobs-api-task" }
}
override_resource {
  target          = aws_iam_role.task["evidence-api"]
  override_during = plan
  values          = { arn = "arn:aws:iam::111122223333:role/mock-evidence-api-task", id = "mock-evidence-api-task" }
}
override_resource {
  target          = aws_iam_role.task["graph-api"]
  override_during = plan
  values          = { arn = "arn:aws:iam::111122223333:role/mock-graph-api-task", id = "mock-graph-api-task" }
}
override_resource {
  target          = aws_iam_role.task["explain-api"]
  override_during = plan
  values          = { arn = "arn:aws:iam::111122223333:role/mock-explain-api-task", id = "mock-explain-api-task" }
}
override_resource {
  target          = aws_iam_role.task["query-worker"]
  override_during = plan
  values          = { arn = "arn:aws:iam::111122223333:role/mock-query-worker-task", id = "mock-query-worker-task" }
}

# Inputs that the environment files leave to the operator (placeholders, never real values).
variables {
  budget_notification_email = "budget-alerts@example.invalid"
  image_tag                 = "0000000000000000000000000000000000000000"
  # TEST-NET-1 (RFC 5737): the real list comes only from TF_VAR_ingress_allowed_cidrs.
  ingress_allowed_cidrs = ["192.0.2.0/24"]
}

run "service_rollback_passrole" {
  command = plan

  assert {
    condition = (
      aws_sfn_state_machine.service_rollback.role_arn == aws_iam_role.service_rollback_states.arn &&
      aws_iam_role_policy.service_rollback_states.role == aws_iam_role.service_rollback_states.id
    )
    error_message = "passrole binding: the service-rollback state machine no longer runs as role service_rollback_states with its role policy service_rollback_states (update this test with the new role or role policy)"
  }

  assert {
    condition = length([
      for s in data.aws_iam_policy_document.service_rollback_states.statement : s
      if coalesce(s.effect, "Allow") == "Allow" && (
        try(length(s.not_actions), 0) > 0 ||
        anytrue([
          for a in(s.actions == null ? [] : tolist(s.actions)) :
          lower(a) == "iam:passrole" || (endswith(a, "*") && startswith("iam:passrole", lower(trimsuffix(a, "*"))))
        ])
      )
    ]) == 1
    error_message = "passrole count: service_rollback_states must have exactly one Allow statement that may grant iam:PassRole (UpdateService to a task definition needs iam:PassRole on its execution and task roles; Phase 14 repair 32)"
  }

  assert {
    condition = alltrue([
      for s in data.aws_iam_policy_document.service_rollback_states.statement : (
        try(length(s.not_actions), 0) == 0 &&
        try(length(s.not_resources), 0) == 0 &&
        toset(s.actions) == toset(["iam:PassRole"]) &&
        length(s.condition) == 1 &&
        one(s.condition).test == "StringEquals" &&
        one(s.condition).variable == "iam:PassedToService" &&
        toset(one(s.condition).values) == toset(["ecs-tasks.amazonaws.com"])
      )
      if coalesce(s.effect, "Allow") == "Allow" && (
        try(length(s.not_actions), 0) > 0 ||
        anytrue([
          for a in(s.actions == null ? [] : tolist(s.actions)) :
          lower(a) == "iam:passrole" || (endswith(a, "*") && startswith("iam:passrole", lower(trimsuffix(a, "*"))))
        ])
      )
    ])
    error_message = "passrole shape: the service_rollback_states PassRole statement must be exactly: Allow iam:PassRole, exactly one condition StringEquals iam:PassedToService = [ecs-tasks.amazonaws.com], no NotAction or NotResource"
  }

  assert {
    condition = alltrue(flatten([
      for s in data.aws_iam_policy_document.service_rollback_states.statement : [
        for r in(s.resources == null ? [] : tolist(s.resources)) : !strcontains(r, "*") && !strcontains(r, "?")
      ]
      if coalesce(s.effect, "Allow") == "Allow" && (
        try(length(s.not_actions), 0) > 0 ||
        anytrue([
          for a in(s.actions == null ? [] : tolist(s.actions)) :
          lower(a) == "iam:passrole" || (endswith(a, "*") && startswith("iam:passrole", lower(trimsuffix(a, "*"))))
        ])
      )
    ]))
    error_message = "passrole wildcard: the service_rollback_states PassRole statement must name its roles exactly, with no * or ? in a resource"
  }

  assert {
    condition = anytrue([
      for s in data.aws_iam_policy_document.service_rollback_states.statement :
      try(toset(s.actions) == toset(["iam:PassRole"]), false) &&
      length(s.resources) == 7 &&
      toset(s.resources) == toset(concat(
        ["arn:aws:iam::111122223333:role/mock-ecs-execution"],
        [for k in ["query-api", "jobs-api", "evidence-api", "graph-api", "explain-api", "query-worker"] : "arn:aws:iam::111122223333:role/mock-${k}-task"]
      ))
    ])
    error_message = "passrole resources: the service_rollback_states PassRole statement must name exactly the execution role and the six service task roles (seven distinct ARNs; not the loader role)"
  }

  assert {
    condition = (
      toset(keys(aws_ecs_task_definition.service)) == toset(keys(local.services)) &&
      alltrue([
        for k, td in aws_ecs_task_definition.service : anytrue([
          for s in data.aws_iam_policy_document.service_rollback_states.statement :
          try(toset(s.actions) == toset(["iam:PassRole"]), false) &&
          contains(s.resources, td.execution_role_arn) && contains(s.resources, td.task_role_arn)
        ])
      ])
    )
    error_message = "passrole coverage: the service_rollback_states PassRole statement must name the execution role and the task role of every service task definition (compute.tf aws_ecs_task_definition.service), or a rollback of that service fails with AccessDenied"
  }

  # The UpdateService assertions below (Phase 14 repair 33) select the statements that may grant
  # ecs:UpdateService the same way the PassRole assertions above select PassRole statements.
  assert {
    condition = length([
      for s in data.aws_iam_policy_document.service_rollback_states.statement : s
      if coalesce(s.effect, "Allow") == "Allow" && (
        try(length(s.not_actions), 0) > 0 ||
        anytrue([
          for a in(s.actions == null ? [] : tolist(s.actions)) :
          lower(a) == "ecs:updateservice" || (endswith(a, "*") && startswith("ecs:updateservice", lower(trimsuffix(a, "*"))))
        ])
      )
    ]) == length(local.services)
    error_message = "passrole update count: service_rollback_states must have exactly one Allow statement that may grant ecs:UpdateService per service (six; one statement over all services lets a service be switched to another service's task definition; Phase 14 repair 33)"
  }

  assert {
    condition = alltrue([
      for s in data.aws_iam_policy_document.service_rollback_states.statement : (
        try(length(s.not_actions), 0) == 0 &&
        try(length(s.not_resources), 0) == 0 &&
        try(toset(s.actions) == toset(["ecs:UpdateService"]), false) &&
        try(length(s.resources), 0) == 1 &&
        length(s.condition) == 2 &&
        length([
          for c in s.condition : c if c.test == "ArnEquals" && c.variable == "ecs:cluster" && toset(c.values) == toset([aws_ecs_cluster.main.arn])
        ]) == 1 &&
        length([
          for c in s.condition : c if c.test == "ArnLike" && c.variable == "ecs:task-definition" && length(c.values) == 1
        ]) == 1
      )
      if coalesce(s.effect, "Allow") == "Allow" && (
        try(length(s.not_actions), 0) > 0 ||
        anytrue([
          for a in(s.actions == null ? [] : tolist(s.actions)) :
          lower(a) == "ecs:updateservice" || (endswith(a, "*") && startswith("ecs:updateservice", lower(trimsuffix(a, "*"))))
        ])
      )
    ])
    error_message = "passrole update shape: every ecs:UpdateService statement of service_rollback_states must be exactly: Allow ecs:UpdateService on exactly one resource, with exactly the conditions ArnEquals ecs:cluster = [the cluster] and ArnLike ecs:task-definition = [one family], no NotAction or NotResource"
  }

  assert {
    condition = alltrue([
      for s in data.aws_iam_policy_document.service_rollback_states.statement : (
        alltrue([
          for r in(s.resources == null ? [] : tolist(s.resources)) :
          can(regex("^arn:aws:ecs:us-east-1:111122223333:service/[A-Za-z0-9_-]+/[A-Za-z0-9_-]+$", r))
        ]) &&
        alltrue(flatten([
          for c in s.condition : [
            for v in c.values : can(regex("^arn:aws:ecs:us-east-1:111122223333:task-definition/[A-Za-z0-9_-]+:\\*$", v))
          ] if c.variable == "ecs:task-definition"
        ]))
      )
      if coalesce(s.effect, "Allow") == "Allow" && (
        try(length(s.not_actions), 0) > 0 ||
        anytrue([
          for a in(s.actions == null ? [] : tolist(s.actions)) :
          lower(a) == "ecs:updateservice" || (endswith(a, "*") && startswith("ecs:updateservice", lower(trimsuffix(a, "*"))))
        ])
      )
    ])
    error_message = "passrole update wildcard: every ecs:UpdateService statement of service_rollback_states must name one service of the cluster (never service/<cluster>/*) and allow one named family with any revision (task-definition/<family>:*, never <prefix>-*:*)"
  }

  assert {
    condition = (
      toset(keys(aws_ecs_task_definition.service)) == toset(keys(local.services)) &&
      alltrue([for k, td in aws_ecs_task_definition.service : td.family == "${local.prefix}-${k}"]) &&
      alltrue([
        for k in keys(local.services) : length([
          for s in data.aws_iam_policy_document.service_rollback_states.statement : s
          if try(toset(s.actions) == toset(["ecs:UpdateService"]), false) &&
          try(toset(s.resources) == toset(["arn:aws:ecs:us-east-1:111122223333:service/${aws_ecs_cluster.main.name}/${k}"]), false)
        ]) == 1
      ]) &&
      alltrue([
        for s in data.aws_iam_policy_document.service_rollback_states.statement : try(
          contains(keys(local.services), split("/", one(s.resources))[2]) &&
          split("/", one(s.resources))[1] == aws_ecs_cluster.main.name &&
          length([
            for c in s.condition : c
            if c.variable == "ecs:task-definition" &&
            toset(c.values) == toset(["arn:aws:ecs:us-east-1:111122223333:task-definition/${aws_ecs_task_definition.service[split("/", one(s.resources))[2]].family}:*"])
          ]) == 1,
          false
        )
        if coalesce(s.effect, "Allow") == "Allow" && (
          try(length(s.not_actions), 0) > 0 ||
          anytrue([
            for a in(s.actions == null ? [] : tolist(s.actions)) :
            lower(a) == "ecs:updateservice" || (endswith(a, "*") && startswith("ecs:updateservice", lower(trimsuffix(a, "*"))))
          ])
        )
      ])
    )
    error_message = "passrole update binding: every service must have exactly one ecs:UpdateService statement on its own ARN (service/<cluster>/<service>), and every such statement must allow only the task definition family of the service in its resource (<prefix>-<service>); a service bound to another service's family would run that service's code under its task role (review 35)"
  }

  assert {
    condition = alltrue([
      for k, svc in local.ecs_services_all : svc.name == k && svc.cluster == aws_ecs_cluster.main.id
    ])
    error_message = "passrole update service: every ECS service must be named by its local.services key on the cluster (compute.tf aws_ecs_service.service and .scaled), or the ARNs in the service-rollback UpdateService statements are not the services' ARNs"
  }
}
