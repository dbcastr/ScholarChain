# Runtime compute: one ECR repository (immutable Git-SHA tags, scan on push), one ECS cluster,
# six Fargate task definitions from the one services image (packaging/services/Dockerfile; the
# task supplies the main class as the container command), six services with independent desired
# counts (course default 0), Cloud Map private DNS for internal discovery, and three transient
# pipeline task definitions (storage loaders and embedding; run only by the pipeline state machine).
#
# Consolidation decision: the specification lists query, graph retrieval, vector retrieval,
# ranking, answer synthesis, verification and workers. The implemented services
# (modules/services/.../Mains.scala) run graph retrieval, vector retrieval, ranking, synthesis
# and verification inside the query workflow (rag CollaborationWorkflow) of query-api and
# query-worker, and expose graph reads as graph-api; jobs, evidence and explain are read APIs.
# Each of the six processes is its own ECS service, so each scales independently.

resource "aws_ecr_repository" "services" {
  name                 = "${var.project}/${var.environment}/services"
  image_tag_mutability = "IMMUTABLE"
  force_delete         = var.cleanup_mode

  # ECR basic scanning on push (no charge; no Inspector enhanced scanning). The registry scanning
  # configuration has no rules, so this repository setting is the effective one (verified
  # 2026-11-15: scanFrequency SCAN_ON_PUSH). No account-wide registry rule is managed here; see
  # README "ECR image scanning" for when one would be needed and its blast radius.
  image_scanning_configuration {
    scan_on_push = true
  }

  encryption_configuration {
    encryption_type = "KMS"
    kms_key         = aws_kms_key.data.arn
  }
}

resource "aws_ecr_lifecycle_policy" "services" {
  repository = aws_ecr_repository.services.name

  policy = jsonencode({
    rules = [
      {
        rulePriority = 1
        description  = "Expire untagged images after 7 days"
        selection = {
          tagStatus   = "untagged"
          countType   = "sinceImagePushed"
          countUnit   = "days"
          countNumber = 7
        }
        action = { type = "expire" }
      },
      {
        rulePriority = 2
        description  = "Keep the newest ${var.ecr_keep_images} images (rollback needs the previous release)"
        selection = {
          tagStatus   = "any"
          countType   = "imageCountMoreThan"
          countNumber = var.ecr_keep_images
        }
        action = { type = "expire" }
      },
    ]
  })
}

resource "aws_ecs_cluster" "main" {
  name = "${local.prefix}-cluster"

  setting {
    name  = "containerInsights"
    value = "enabled"
  }
}

resource "aws_ecs_cluster_capacity_providers" "main" {
  cluster_name       = aws_ecs_cluster.main.name
  capacity_providers = ["FARGATE", "FARGATE_SPOT"]

  default_capacity_provider_strategy {
    capacity_provider = "FARGATE"
    weight            = 1
    base              = 0
  }
}

resource "aws_cloudwatch_log_group" "service" {
  for_each = local.services

  name              = "${local.log_group_prefix}/ecs/${each.key}"
  retention_in_days = var.log_retention_days
  kms_key_id        = aws_kms_key.data.arn
}

locals {
  container_environment = concat(
    [for k in sort(keys(local.runtime_environment)) : { name = k, value = local.runtime_environment[k] }],
    [{ name = "SCHOLARCHAIN_CONFIG_FILE", value = var.services_config_file }]
  )

  # Phase 15 decision-14: the Voyage API key, injected by ECS from Secrets Manager by ARN (the
  # api_keys_document pattern below), into the task definitions that embed (locals.tf `embeds`:
  # query-api and query-worker; embed-work below), and only under voyage. A bedrock deployment
  # injects nothing, so it needs no secret value. ECS refuses to start a task whose secret has no
  # value, so the human writes it before the apply that selects voyage (README "Embedding provider").
  voyage_api_key_secret = local.voyage_active ? [{
    name      = local.voyage_api_key_env_var
    valueFrom = aws_secretsmanager_secret.voyage_api_key.arn
  }] : []

  # The ECS secrets of each task definition (names and ARNs only), by service and by pipeline task
  # (tests/embedding_provider*.tftest.hcl assert on these maps).
  service_secrets = {
    for k, v in local.services : k => concat(
      v.needs_secret ? [{
        name      = "SCHOLARCHAIN_API_KEYS_DOCUMENT"
        valueFrom = aws_secretsmanager_secret.api_keys_document.arn
      }] : [],
      v.embeds ? local.voyage_api_key_secret : []
    )
  }
  pipeline_secrets = { for k, v in local.pipeline_tasks : k => v.embeds ? local.voyage_api_key_secret : [] }
}

resource "aws_ecs_task_definition" "service" {
  for_each = local.services

  family                   = "${local.prefix}-${each.key}"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = tostring(var.service_cpu[each.key])
  memory                   = tostring(var.service_memory[each.key])
  execution_role_arn       = aws_iam_role.ecs_execution.arn
  task_role_arn            = aws_iam_role.task[each.key].arn

  # Earlier revisions stay registered, so scripts/rollback.sh can return a service to the
  # revision recorded before a deployment.
  skip_destroy = true

  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "X86_64"
  }

  # Writable scratch space for the JVM; the root filesystem is read-only.
  volume {
    name = "tmp"
  }

  container_definitions = jsonencode([
    {
      name                   = each.key
      image                  = "${aws_ecr_repository.services.repository_url}:${var.image_tag}"
      essential              = true
      command                = [each.value.main_class]
      user                   = "10001:10001"
      readonlyRootFilesystem = true
      privileged             = false
      stopTimeout            = 120
      environment            = local.container_environment
      secrets                = local.service_secrets[each.key]
      portMappings = each.value.api ? [{
        name          = each.key
        containerPort = each.value.port
        protocol      = "tcp"
      }] : []
      mountPoints = [{ sourceVolume = "tmp", containerPath = "/tmp", readOnly = false }]
      linuxParameters = {
        initProcessEnabled = true
        capabilities       = { drop = ["ALL"] }
      }
      logConfiguration = {
        logDriver = "awslogs"
        options = {
          awslogs-group         = aws_cloudwatch_log_group.service[each.key].name
          awslogs-region        = local.region
          awslogs-stream-prefix = "ecs"
        }
      }
    }
  ])
}

# ---------------------------------------------------------------------------------------------
# Pipeline tasks (decision D5): the storage loaders and the embedding entry points, on the same
# services image, run by the bounded-pipeline state machine (workflow.tf) with ECS RunTask .sync
# after the EMR cluster is terminated. They are transient: no service, no desired count, so their
# idle cost is zero. All three run under the loader role (iam.tf) with the pipeline environment
# (services-binding sentinel; locals.tf). The only secret is the Voyage API key, for embed-work
# only and only under embedding_provider = voyage (Phase 15 decision-14).
#
#   storage-loader : scholarchain.storage.cli.StorageLoaderMain <record-run-manifest|neptune-load|
#                    metrics-load|name-index-load|vector-load> (one family; the subcommand is in
#                    the command)
#   embed-enqueue  : scholarchain.rag.cli.RagEmbeddingMain embed-enqueue
#   embed-work     : scholarchain.rag.cli.RagEmbeddingMain embed-work (smaller task)
#
# Hard wall-clock bound: the entry point is `timeout --signal=TERM --kill-after=60`, and the state
# machine passes the bound in seconds as the first command word, followed by the image's own java
# command line (packaging/services/Dockerfile ENTRYPOINT `java -cp /opt/scholarchain/app.jar`).
# A task that reaches its bound exits 124 (137 if it ignores TERM), which fails the stage, so a
# hung task stops even if Step Functions cannot stop it. The task definition's own command (used
# only when the task is run without the state machine's override) is the bounded usage call.
# ---------------------------------------------------------------------------------------------
locals {
  services_image_jar = "/opt/scholarchain/app.jar"

  # embeds: the task calls the embedding model (rag embed-work; embed-enqueue only renders,
  # selects and queues units, and the loaders never embed).
  pipeline_tasks = {
    storage-loader = { main_class = "scholarchain.storage.cli.StorageLoaderMain", embeds = false }
    embed-enqueue  = { main_class = "scholarchain.rag.cli.RagEmbeddingMain", embeds = false }
    embed-work     = { main_class = "scholarchain.rag.cli.RagEmbeddingMain", embeds = true }
  }

  pipeline_container_environment = concat(
    [for k in sort(keys(local.pipeline_environment)) : { name = k, value = local.pipeline_environment[k] }],
    [{ name = "SCHOLARCHAIN_CONFIG_FILE", value = var.services_config_file }]
  )
}

resource "aws_cloudwatch_log_group" "pipeline_task" {
  for_each = local.pipeline_tasks

  name              = "${local.log_group_prefix}/ecs/pipeline-${each.key}"
  retention_in_days = var.log_retention_days
  kms_key_id        = aws_kms_key.data.arn
}

resource "aws_ecs_task_definition" "pipeline" {
  for_each = local.pipeline_tasks

  family                   = "${local.prefix}-pipeline-${each.key}"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = tostring(var.pipeline_task_size[each.key].cpu)
  memory                   = tostring(var.pipeline_task_size[each.key].memory)
  execution_role_arn       = aws_iam_role.ecs_execution.arn
  task_role_arn            = aws_iam_role.loader.arn

  # The state machine names a revision; earlier revisions stay registered for the evidence trail.
  skip_destroy = true

  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "X86_64"
  }

  volume {
    name = "tmp"
  }

  # The secrets key is present only when the task receives a secret (embed-work under voyage), so
  # the other pipeline task definitions keep exactly their earlier container definition.
  container_definitions = jsonencode([merge(
    {
      name                   = each.key
      image                  = "${aws_ecr_repository.services.repository_url}:${var.image_tag}"
      essential              = true
      entryPoint             = ["timeout", "--signal=TERM", "--kill-after=60"]
      command                = ["300", "java", "-cp", local.services_image_jar, each.value.main_class]
      user                   = "10001:10001"
      readonlyRootFilesystem = true
      privileged             = false
      stopTimeout            = 120
      environment            = local.pipeline_container_environment
      mountPoints            = [{ sourceVolume = "tmp", containerPath = "/tmp", readOnly = false }]
      linuxParameters = {
        initProcessEnabled = true
        capabilities       = { drop = ["ALL"] }
      }
      logConfiguration = {
        logDriver = "awslogs"
        options = {
          awslogs-group         = aws_cloudwatch_log_group.pipeline_task[each.key].name
          awslogs-region        = local.region
          awslogs-stream-prefix = "pipeline"
        }
      }
    },
    { for k, v in { secrets = local.pipeline_secrets[each.key] } : k => v if length(v) > 0 }
  )])
}

# ---------------------------------------------------------------------------------------------
# Internal service discovery (Cloud Map private DNS; the hosted zone costs USD 0.50/month, so it
# exists only with the services).
# ---------------------------------------------------------------------------------------------
resource "aws_service_discovery_private_dns_namespace" "internal" {
  count = var.enable_services ? 1 : 0

  name        = "${var.environment}.${var.project}.internal"
  description = "ScholarChain internal service discovery"
  vpc         = aws_vpc.main.id
}

resource "aws_service_discovery_service" "api" {
  for_each = var.enable_services ? local.api_services : {}

  name = each.key

  dns_config {
    namespace_id   = aws_service_discovery_private_dns_namespace.internal[0].id
    routing_policy = "MULTIVALUE"

    dns_records {
      ttl  = 10
      type = "A"
    }
  }
}

# ECS services, in two resources (Phase 15 work order 02, G2):
#   aws_ecs_service.service  fixed count: Terraform owns desired_count (service_desired_counts).
#   aws_ecs_service.scaled   the autoscaled services (local.scaled_services: query-api and
#                            graph-api). Application Auto Scaling owns desired_count after
#                            creation, so Terraform ignores it (lifecycle below). Each has a
#                            scalable target in autoscaling.tf whose registration moves the
#                            running count into its bounds (RegisterScalableTarget): [min, max]
#                            while service_desired_counts is above 0, min = max = 0 at 0.
# One resource cannot ignore desired_count for some instances only (lifecycle is static), and the
# fixed-count services (for example query-worker) must keep following service_desired_counts.
# The moved blocks below keep the deployed query-api and graph-api services in place (no
# replacement). The two bodies are identical apart from for_each, the desired_count comment and
# lifecycle; keep them in step.
resource "aws_ecs_service" "service" {
  for_each = var.enable_services ? { for k, v in local.services : k => v if !contains(local.scaled_services, k) } : {}

  name                               = each.key
  cluster                            = aws_ecs_cluster.main.id
  task_definition                    = aws_ecs_task_definition.service[each.key].arn
  desired_count                      = lookup(var.service_desired_counts, each.key, 0)
  deployment_minimum_healthy_percent = 100
  deployment_maximum_percent         = 200
  enable_ecs_managed_tags            = true
  propagate_tags                     = "SERVICE"
  enable_execute_command             = false
  wait_for_steady_state              = false
  health_check_grace_period_seconds  = var.enable_ingress && each.value.api ? 90 : null

  capacity_provider_strategy {
    capacity_provider = "FARGATE"
    weight            = 1
  }

  network_configuration {
    subnets          = aws_subnet.app[*].id
    security_groups  = [each.value.api ? aws_security_group.api_tasks.id : aws_security_group.worker_tasks.id]
    assign_public_ip = false
  }

  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }

  dynamic "service_registries" {
    for_each = each.value.api ? [1] : []
    content {
      registry_arn = aws_service_discovery_service.api[each.key].arn
    }
  }

  dynamic "load_balancer" {
    for_each = var.enable_ingress && each.value.api ? [1] : []
    content {
      target_group_arn = aws_lb_target_group.api[each.key].arn
      container_name   = each.key
      container_port   = each.value.port
    }
  }

  depends_on = [
    terraform_data.toggle_guards,
    aws_iam_role_policy.task,
    aws_iam_role_policy.ecs_execution,
    aws_lb_listener.https,
  ]
}

resource "aws_ecs_service" "scaled" {
  for_each = var.enable_services ? { for k, v in local.services : k => v if contains(local.scaled_services, k) } : {}

  name            = each.key
  cluster         = aws_ecs_cluster.main.id
  task_definition = aws_ecs_task_definition.service[each.key].arn
  # Creation value only; afterwards Application Auto Scaling owns it (lifecycle below).
  desired_count                      = lookup(var.service_desired_counts, each.key, 0)
  deployment_minimum_healthy_percent = 100
  deployment_maximum_percent         = 200
  enable_ecs_managed_tags            = true
  propagate_tags                     = "SERVICE"
  enable_execute_command             = false
  wait_for_steady_state              = false
  health_check_grace_period_seconds  = var.enable_ingress && each.value.api ? 90 : null

  capacity_provider_strategy {
    capacity_provider = "FARGATE"
    weight            = 1
  }

  network_configuration {
    subnets          = aws_subnet.app[*].id
    security_groups  = [each.value.api ? aws_security_group.api_tasks.id : aws_security_group.worker_tasks.id]
    assign_public_ip = false
  }

  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }

  dynamic "service_registries" {
    for_each = each.value.api ? [1] : []
    content {
      registry_arn = aws_service_discovery_service.api[each.key].arn
    }
  }

  dynamic "load_balancer" {
    for_each = var.enable_ingress && each.value.api ? [1] : []
    content {
      target_group_arn = aws_lb_target_group.api[each.key].arn
      container_name   = each.key
      container_port   = each.value.port
    }
  }

  depends_on = [
    terraform_data.toggle_guards,
    aws_iam_role_policy.task,
    aws_iam_role_policy.ecs_execution,
    aws_lb_listener.https,
  ]

  lifecycle {
    ignore_changes = [desired_count]
  }
}

moved {
  from = aws_ecs_service.service["query-api"]
  to   = aws_ecs_service.scaled["query-api"]
}

moved {
  from = aws_ecs_service.service["graph-api"]
  to   = aws_ecs_service.scaled["graph-api"]
}

# Every ECS service, fixed and scaled, by service name.
locals {
  ecs_services_all = merge(aws_ecs_service.service, aws_ecs_service.scaled)
}
