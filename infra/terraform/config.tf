# Deployment configuration (human decision D1, Phase 12 repair 05): one committed file per
# environment, infra/config/scholarchain-config-<env>.yaml, used by every runtime.
#
#   ECS (services and pipeline tasks): the services image contains the file at
#     var.services_config_file (build-engineer packages it); SCHOLARCHAIN_CONFIG_FILE points there.
#   EMR (pipeline stages): this object, uploaded from the same file. Its key carries the file's
#     sha256, the bootstrap action verifies that checksum after download, and the state machine
#     and the standing cluster name the key literally, so the configuration a run uses is exactly
#     the one in the approved plan (and in the image built at the same commit).
#
# The file is read here, never edited: preconditions refuse a plan whose configuration disagrees
# with the infrastructure (queue timeouts, ports, vector index specification, placeholders), so a
# mismatch fails at plan time instead of at the first run.

locals {
  pipeline_config_path   = "${path.module}/../config/scholarchain-config-${var.environment}.yaml"
  pipeline_config_text   = file(local.pipeline_config_path)
  pipeline_config        = yamldecode(local.pipeline_config_text)
  pipeline_config_sha256 = sha256(local.pipeline_config_text)
  pipeline_config_key    = "config/${var.environment}/${local.pipeline_config_sha256}/scholarchain-config.yaml"

  # Every ${SCHOLARCHAIN_*} placeholder the file references.
  config_placeholders = sort(distinct(flatten(regexall("\\$\\{(SCHOLARCHAIN_[A-Z0-9_]+)\\}", local.pipeline_config_text))))

  # Dataset IDs of the raw zone (datasets/dataset-manifest.yaml portfolio.selected); each is the
  # first key segment of <dataset_id>/snapshot_date=YYYY-MM-DD/ in the raw bucket (raw-layout-v1).
  raw_dataset_ids = sort(["crossref", "dblp", "openalex", "opencitations", "orcid"])

  # The single source of the dblp snapshot date: hadoop.snapshots.dblp of the configuration. The
  # DTD directory below is derived from it, so Hadoop's check that SCHOLARCHAIN_DBLP_DTD_DIR is the
  # dblp snapshot prefix holds by construction.
  dblp_snapshot = try(tostring(local.pipeline_config.hadoop.snapshots.dblp), "")

  config_service_ports = {
    query-api    = try(local.pipeline_config.servicesRuntime.query.port, -1)
    jobs-api     = try(local.pipeline_config.servicesRuntime.jobs.port, -1)
    evidence-api = try(local.pipeline_config.servicesRuntime.evidence.port, -1)
    graph-api    = try(local.pipeline_config.servicesRuntime.graph.port, -1)
    explain-api  = try(local.pipeline_config.servicesRuntime.explain.port, -1)
  }
}

resource "terraform_data" "config_guards" {
  input = local.pipeline_config_sha256

  lifecycle {
    precondition {
      condition     = try(local.pipeline_config.configVersion, "") == "scholarchain-config-v1"
      error_message = "${local.pipeline_config_path}: configVersion must be scholarchain-config-v1."
    }
    precondition {
      condition     = alltrue([for p in local.config_placeholders : contains(keys(local.pipeline_environment), p)])
      error_message = "The configuration names placeholders that Terraform does not supply: ${join(", ", [for p in local.config_placeholders : p if !contains(keys(local.pipeline_environment), p)])}."
    }
    precondition {
      condition     = can(regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}$", local.dblp_snapshot))
      error_message = "hadoop.snapshots.dblp must be a YYYY-MM-DD date (it names the dblp snapshot prefix that holds the DTD)."
    }
    precondition {
      condition     = sort(keys(try(local.pipeline_config.hadoop.snapshots, {}))) == local.raw_dataset_ids
      error_message = "hadoop.snapshots must name exactly the raw-zone dataset IDs ${join(", ", local.raw_dataset_ids)}."
    }
    precondition {
      condition     = try(local.pipeline_config.s3Vectors.dimension, -1) == var.vector_dimension && try(local.pipeline_config.s3Vectors.distanceMetric, "") == var.vector_distance_metric
      error_message = "s3Vectors.dimension and distanceMetric must equal vector_dimension and vector_distance_metric."
    }
    precondition {
      condition     = try(tomap(local.pipeline_config.s3Vectors.indexes), tomap({})) == var.vector_indexes
      error_message = "s3Vectors.indexes must equal vector_indexes (same logical names and versioned index names)."
    }
    precondition {
      condition = (
        try(local.pipeline_config.embeddingQueue.visibilityTimeoutSeconds, -1) == var.embedding_queue_visibility_seconds &&
        try(local.pipeline_config.embeddingQueue.maxReceiveCount, -1) == var.embedding_queue_max_receive_count &&
        try(local.pipeline_config.embeddingQueue.receiveWaitTimeSeconds, -1) == var.queue_receive_wait_seconds
      )
      error_message = "embeddingQueue visibilityTimeoutSeconds, maxReceiveCount and receiveWaitTimeSeconds must equal embedding_queue_visibility_seconds, embedding_queue_max_receive_count and queue_receive_wait_seconds."
    }
    precondition {
      condition = (
        try(local.pipeline_config.servicesRuntime.query.jobVisibilityTimeoutSeconds, -1) == var.query_job_queue_visibility_seconds &&
        try(local.pipeline_config.servicesRuntime.query.jobMaxReceiveCount, -1) == var.query_job_queue_max_receive_count &&
        try(local.pipeline_config.servicesRuntime.query.jobReceiveWaitTimeSeconds, -1) == var.queue_receive_wait_seconds
      )
      error_message = "servicesRuntime.query job queue settings must equal query_job_queue_visibility_seconds, query_job_queue_max_receive_count and queue_receive_wait_seconds."
    }
    precondition {
      condition     = alltrue([for s, p in local.config_service_ports : p == local.services[s].port])
      error_message = "servicesRuntime.<service>.port must equal the ECS container ports in locals.tf (8081-8085)."
    }
    precondition {
      condition     = try(local.pipeline_config.neptune.port, -1) == 8182
      error_message = "neptune.port must be 8182, the cluster port of neptune.tf and the security groups."
    }
  }
}

resource "aws_s3_object" "pipeline_config" {
  bucket     = aws_s3_bucket.data["artifacts"].id
  key        = local.pipeline_config_key
  content    = local.pipeline_config_text
  kms_key_id = aws_kms_key.data.arn

  content_type = "application/yaml"

  depends_on = [terraform_data.config_guards]
}
