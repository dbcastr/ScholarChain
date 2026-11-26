# Outputs read by scripts/deploy.sh, scripts/smoke-test.sh, scripts/rollback.sh,
# scripts/run-bounded-pipeline.sh and scripts/cleanup.sh. No output is sensitive: secrets are
# referenced by ARN, never by value.

output "environment" {
  description = "Environment name."
  value       = var.environment
}

output "account_id" {
  description = "Account the stack is deployed to."
  value       = local.account_id
}

output "region" {
  description = "Region of the stack."
  value       = local.region
}

output "runtime_environment" {
  description = "Non-secret SCHOLARCHAIN_* values of the runtime configuration contract."
  value       = local.runtime_environment
}

output "api_keys_secret_arn" {
  description = "Secrets Manager ARN of the api-keys-v1 document (value set out of band)."
  value       = aws_secretsmanager_secret.api_keys_document.arn
}

output "buckets" {
  description = "Bucket name per zone."
  value       = merge({ for k, b in aws_s3_bucket.data : k => b.bucket }, { access_logs = aws_s3_bucket.access_logs.bucket })
}

output "vector_bucket" {
  description = "S3 Vectors bucket name."
  value       = aws_s3vectors_vector_bucket.semantic.vector_bucket_name
}

output "vector_indexes" {
  description = "Logical index -> index name of the ACTIVE index set (the one s3Vectors.indexes of the deployed configuration names; embedding_provider selects it)."
  value       = { for k, i in(local.voyage_active ? aws_s3vectors_index.voyage : aws_s3vectors_index.this) : k => i.index_name }
}

# Both index sets (Phase 15 decision-14). scripts/smoke-test.sh S3 checks every index of both: the
# inactive set is the target of a provider switch (a switch back to bedrock serves the Titan
# vectors already in the -v1 indexes), so a missing or broken inactive index is found before a
# switch needs it, not after.
output "vector_index_sets" {
  description = "Embedding provider -> (logical index -> index name), both index sets."
  value = {
    bedrock = { for k, i in aws_s3vectors_index.this : k => i.index_name }
    voyage  = { for k, i in aws_s3vectors_index.voyage : k => i.index_name }
  }
}

output "embedding" {
  description = "Active embedding provider and model, and the Voyage API-key secret ARN (never its value; injected into the embedding task definitions only under voyage)."
  value = {
    provider              = var.embedding_provider
    model_id              = local.active_embedding_model_id
    voyage_secret_arn     = aws_secretsmanager_secret.voyage_api_key.arn
    voyage_key_injected   = local.voyage_active
    embedding_services    = local.embedding_services
    embedding_pipeline    = [for k, t in local.pipeline_tasks : k if t.embeds]
    active_vector_indexes = local.active_vector_indexes
  }
}

output "dynamodb_tables" {
  description = "Logical table -> physical table name."
  value       = { for k, t in aws_dynamodb_table.this : k => t.name }
}

output "queues" {
  description = "Queue name -> URL."
  value       = { for k, q in local.all_queues : k => q.url }
}

output "ecr_repository_url" {
  description = "Services image repository (tags are Git SHAs)."
  value       = aws_ecr_repository.services.repository_url
}

output "ecs_cluster_name" {
  description = "ECS cluster name."
  value       = aws_ecs_cluster.main.name
}

output "ecs_services" {
  description = "Service name -> configured desired count, service_desired_counts (empty when enable_services is false). For an autoscaled service (service_autoscaling with policies) the running count may be anywhere in [min_tasks, max_tasks]; this value is then the configured starting count. 0 means no task: a scaled service at 0 has a scalable target with min = max = 0, which holds it at 0."
  value       = { for k, _ in local.ecs_services_all : k => lookup(var.service_desired_counts, k, 0) }
}

output "service_autoscaling" {
  description = "Scaled service -> scalable target bounds and policies (autoscaling.tf). A service whose count follows the load has two policies; a service held at a fixed count (0, or no ingress) has min_tasks = max_tasks and no policy. Read by scripts/run-experiment.sh into the run record's resource limits."
  value = {
    for k, t in aws_appautoscaling_target.service : k => {
      min_tasks              = t.min_capacity
      max_tasks              = t.max_capacity
      follows_load           = contains(keys(local.autoscaled), k)
      request_target         = contains(keys(local.autoscaled), k) ? var.service_autoscaling_request_target : null
      request_metric         = contains(keys(local.autoscaled), k) ? "FILL(AWS/ApplicationELB RequestCountPerTarget Sum per minute, 0)" : null
      cpu_target             = contains(keys(local.autoscaled), k) ? var.service_autoscaling_cpu_target : null
      scale_out_cooldown_sec = contains(keys(local.autoscaled), k) ? var.service_autoscaling_scale_out_cooldown_seconds : null
      scale_in_cooldown_sec  = contains(keys(local.autoscaled), k) ? var.service_autoscaling_scale_in_cooldown_seconds : null
      policies               = compact([try(aws_appautoscaling_policy.requests[k].name, ""), try(aws_appautoscaling_policy.cpu[k].name, "")])
    }
  }
}

output "experiment_bedrock_quota_codes" {
  description = "Bedrock Service Quotas codes that scripts/run-experiment.sh reads for query-load runs (variable experiment_bedrock_quota_codes; granted to the experiment-operator role)."
  value       = var.experiment_bedrock_quota_codes
}

output "experiment_operator_role_arn" {
  description = "Read-only role that scripts/run-experiment.sh runs under (iam.tf experiment_operator; assumed with MFA by a deployer principal)."
  value       = aws_iam_role.experiment_operator.arn
}

output "task_definition_arns" {
  description = "Service -> task definition ARN of this revision."
  value       = { for k, t in aws_ecs_task_definition.service : k => t.arn }
}

output "pipeline_task_definition_arns" {
  description = "Pipeline task (storage-loader, embed-enqueue, embed-work) -> task definition ARN of this revision; the state machine runs exactly these revisions."
  value       = { for k, t in aws_ecs_task_definition.pipeline : k => t.arn }
}

output "pipeline_config" {
  description = "Deployment configuration (decision D1): the committed file, its sha256, the artifacts-bucket key the EMR bootstrap installs (the services image carries the same file at services_config_file), and the course input it reads (pipeline_input; the file is a byte-identical copy of input_file)."
  value = {
    file                = "infra/config/scholarchain-config-${var.environment}.yaml"
    sha256              = local.pipeline_config_sha256
    key                 = aws_s3_object.pipeline_config.key
    services_image_path = var.services_config_file
    input               = var.pipeline_input
    input_file          = "infra/config/inputs/scholarchain-config-${var.environment}-${var.pipeline_input}.yaml"
  }
}

output "image_tag" {
  description = "Git SHA the task definitions reference."
  value       = var.image_tag
}

output "pipeline_state_machine_arn" {
  description = "Bounded pipeline state machine."
  value       = aws_sfn_state_machine.pipeline.arn
}

output "service_rollback_state_machine_arn" {
  description = "State machine that rolls one ECS service back to a recorded task definition (scripts/rollback.sh); it cannot change desired counts."
  value       = aws_sfn_state_machine.service_rollback.arn
}

output "data_kms_key_arn" {
  description = "ARN of the data KMS key (explicit SSE-KMS key ID for script uploads; not a secret)."
  value       = aws_kms_key.data.arn
}

output "artifacts_bucket" {
  description = "Artifacts bucket (releases/<sha>/, config/<sha>/, emr/)."
  value       = aws_s3_bucket.data["artifacts"].bucket
}

output "neptune_endpoints" {
  description = "Neptune writer and reader endpoints (placeholder hostnames when disabled)."
  value       = { writer = local.neptune_writer_endpoint, reader = local.neptune_reader_endpoint }
}

output "neptune_load_only" {
  description = "The pipeline state machine's Neptune load-only input mode (Phase 15 work order 66, Task A; workflow.tf). scripts/run-bounded-pipeline.sh --neptune-load-only requires supported = true and this schema, checks cluster_key against the writer endpoint, and derives its default wait from the state timeout and the RunTask start-retry waits. The neptune-load log stream of a run is <log_stream_prefix><task id> in log_group."
  value = {
    supported                = var.enable_neptune
    schema                   = "neptune-load-only-v1"
    mode                     = local.neptune_load_only_mode
    cluster_key              = var.enable_neptune ? lower(local.neptune_cluster_identifier) : ""
    lock_artifact            = var.enable_neptune ? local.neptune_lock_artifact : ""
    cluster_generation       = var.neptune_cluster_generation
    log_group                = aws_cloudwatch_log_group.pipeline_task["storage-loader"].name
    log_stream_prefix        = "pipeline/storage-loader/"
    state_timeout_seconds    = local.neptune_load_only_timeout_seconds
    start_retry_wait_seconds = local.ecs_start_retry_wait_seconds
  }
}

output "alb_dns_name" {
  description = "ALB DNS name (empty when enable_ingress is false)."
  value       = var.enable_ingress ? aws_lb.api[0].dns_name : ""
}

output "api_base_url" {
  description = "HTTPS base URL of the APIs, https://<api_domain_name> (empty when enable_ingress is false). scripts/deploy.sh and scripts/smoke-test.sh use it; the certificate names exactly this host."
  value       = var.enable_ingress && local.api_dns_enabled ? "https://${var.api_domain_name}" : ""
}

output "api_certificate" {
  description = "The Terraform-managed ACM certificate of the API hostname (dns.tf) and the human-owned zone that validates it; empty values when api_domain_name is unset. The ARN is that of the issued certificate (it exists only after DNS validation completed)."
  value = {
    domain_name      = var.api_domain_name
    certificate_arn  = one(aws_acm_certificate_validation.api[*].certificate_arn)
    hosted_zone_name = var.api_hosted_zone_name
    hosted_zone_id   = one(data.aws_route53_zone.api[*].zone_id)
    alias_record     = one(aws_route53_record.api_alias[*].fqdn)
  }
}

output "api_target_groups" {
  description = "API service -> ALB target group ARN (empty when enable_ingress is false); scripts/smoke-test.sh reads target health (the ALB's /healthz probes) from these."
  value       = { for k, tg in aws_lb_target_group.api : k => tg.arn }
}

output "api_metric_dimensions" {
  description = "API service -> CloudWatch AWS/ApplicationELB dimensions (TargetGroup and LoadBalancer ARN suffixes) for the experiment and evidence metric exports (empty when enable_ingress is false)."
  value = {
    for k, tg in aws_lb_target_group.api : k => {
      TargetGroup  = tg.arn_suffix
      LoadBalancer = aws_lb.api[0].arn_suffix
    }
  }
}

output "service_discovery_namespace" {
  description = "Cloud Map namespace (empty when enable_services is false)."
  value       = var.enable_services ? aws_service_discovery_private_dns_namespace.internal[0].name : ""
}

output "toggles" {
  description = "Expensive-tier toggles of this apply."
  value = {
    nat                 = var.enable_nat
    interface_endpoints = var.enable_interface_endpoints
    services            = var.enable_services
    ingress             = var.enable_ingress
    neptune             = var.enable_neptune
    emr                 = var.enable_emr
    cleanup_mode        = var.cleanup_mode
  }
}

output "deployment_roles" {
  description = "Deployment execution roles (separate from runtime)."
  value = {
    release_deployer  = aws_iam_role.release_deployer.arn
    pipeline_operator = aws_iam_role.pipeline_operator.arn
  }
}

output "dashboard_name" {
  description = "CloudWatch dashboard."
  value       = aws_cloudwatch_dashboard.main.dashboard_name
}
