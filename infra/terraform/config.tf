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
# with the infrastructure (queue timeouts, ports, vector index specification, placeholders, the
# embedding provider and its index set), so a mismatch fails at plan time instead of at the first
# run.
#
# Course inputs (Phase 15 work order 13): each input (samples, 10k, 50k) has a reviewed input file,
# infra/config/inputs/scholarchain-config-<env>-<input>.yaml. var.pipeline_input names the input
# the deployed file reads; the deployed file must be a byte-identical copy of that input file
# (terraform_data.config_input_binding), and no snapshot date may still be the
# RETRIEVAL-DATE-UNSET placeholder (terraform_data.config_dates).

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

  # ---- Course inputs (Phase 15 work order 13; variables.tf pipeline_input) --------------------
  # The input files: infra/config/inputs/scholarchain-config-<env>-<input>.yaml, one per input
  # (samples, 10k, 50k), complete scholarchain-config-v1 documents; the two dblp-subset-v2 inputs
  # differ only in their hadoop.inputs globs. A deploy copies the selected file byte for byte over
  # the deployed file (the image and EMR read only that one, decision D1).
  pipeline_input_file = "${path.module}/../config/inputs/scholarchain-config-${var.environment}-${var.pipeline_input}.yaml"
  pipeline_input_text = try(file(local.pipeline_input_file), "")
  # The raw-zone directory every glob of the input lives in, inside each dataset's snapshot prefix
  # (datasets/dataset-manifest.yaml storage.course_run_prefix and hadoop_globs_recommended).
  pipeline_input_dir = var.pipeline_input == "samples" ? "samples/" : "subset-v2-${var.pipeline_input}/"

  # Fail-closed placeholder of a retrieval date that is not known yet (the OpenAlex and Crossref
  # API subsets take the UTC date their retrieval started). It is not a YYYY-MM-DD date, so core's
  # loader refuses it too (HadoopConfig readSnapshots), and config_dates below refuses the plan.
  config_date_placeholder = "RETRIEVAL-DATE-UNSET"
  # Non-comment lines that still hold the placeholder anywhere (the file headers mention it in
  # comments, which do not count).
  config_placeholder_lines = regexall("(?m)^[^#\\n]*${local.config_date_placeholder}", local.pipeline_config_text)

  config_snapshots = { for k, v in try(local.pipeline_config.hadoop.snapshots, {}) : k => tostring(v) }
  config_inputs    = { for k, v in try(local.pipeline_config.hadoop.inputs, {}) : k => [for g in v : tostring(g)] }
  # hadoop.inputs entity key -> raw-zone dataset ID (core HadoopInputPaths).
  input_entity_dataset = {
    dblp                 = "dblp"
    openalexWorks        = "openalex"
    openalexAuthors      = "openalex"
    openalexInstitutions = "openalex"
    openalexSources      = "openalex"
    openalexTopics       = "openalex"
    crossrefWorks        = "crossref"
    orcidSummaries       = "orcid"
    opencitations        = "opencitations"
  }
  config_datasets_with_inputs = sort(distinct([
    for k, globs in local.config_inputs : lookup(local.input_entity_dataset, k, "unknown:${k}") if length(globs) > 0
  ]))
  config_input_globs = flatten(values(local.config_inputs))
  # Snapshot dates that are not YYYY-MM-DD (the placeholder among them), by dataset.
  config_unfilled_dates = sort([for k, v in local.config_snapshots : k if !can(regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}$", v))])
  # Globs outside the selected input's directory.
  config_globs_outside_input = [for g in local.config_input_globs : g if !startswith(g, local.pipeline_input_dir)]

  # The single source of the dblp snapshot date: hadoop.snapshots.dblp of the configuration. The
  # DTD directory below is derived from it, so Hadoop's check that SCHOLARCHAIN_DBLP_DTD_DIR is the
  # dblp snapshot prefix holds by construction.
  dblp_snapshot = try(tostring(local.pipeline_config.hadoop.snapshots.dblp), "")

  # ---- Embedding provider (Phase 15 decision-14; variables.tf embedding_provider) -------------
  config_vector_indexes = try(tomap(local.pipeline_config.s3Vectors.indexes), tomap({}))
  # Base name of a versioned index name (storage VectorIndexCatalog.baseName strips -vN).
  index_base_names = {
    for p, set in local.vector_index_sets : p => { for k, n in set : k => replace(n, "/-v[1-9][0-9]*$/", "") }
  }
  config_models = try(local.pipeline_config.models, {})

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
    # Phase 15 work order 13: hadoop.snapshots names raw-zone datasets only, and every dataset that
    # has inputs (core refuses inputs without a snapshot); a dataset without inputs may have no key,
    # so the course inputs drop opencitations (decision-08) while the samples file keeps it.
    precondition {
      condition = (
        length(setsubtract(keys(local.config_snapshots), local.raw_dataset_ids)) == 0 &&
        length(setsubtract(local.config_datasets_with_inputs, keys(local.config_snapshots))) == 0
      )
      error_message = "hadoop.snapshots may name only the raw-zone dataset IDs ${join(", ", local.raw_dataset_ids)}, and must name every dataset that has hadoop.inputs globs (datasets with inputs: ${join(", ", local.config_datasets_with_inputs)}; snapshot keys: ${join(", ", sort(keys(local.config_snapshots)))})."
    }
    precondition {
      condition     = try(local.pipeline_config.s3Vectors.dimension, -1) == var.vector_dimension && try(local.pipeline_config.s3Vectors.distanceMetric, "") == var.vector_distance_metric
      error_message = "s3Vectors.dimension and distanceMetric must equal vector_dimension and vector_distance_metric."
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

# Course inputs, part 1 (Phase 15 work order 13): every snapshot date is filled in. The OpenAlex and
# Crossref subsets were retrieved after this guard was written, so their dates were the placeholder
# RETRIEVAL-DATE-UNSET in the input files until the return set (datasets/subsets/subset-v2/) gave
# the UTC date each retrieval started (2026-11-23, filled in by work order 17). The guard stays for
# every later input or re-retrieval. A deployed file that still holds the placeholder, or any
# snapshot that is not a YYYY-MM-DD date, refuses the plan here (core's loader and sbt check's
# checkDeployConfig refuse it as well). A separate checkable object, so a test can name exactly
# this refusal (tests/course_inputs_unfilled.tftest.hcl).
resource "terraform_data" "config_dates" {
  input = local.pipeline_config_sha256

  lifecycle {
    precondition {
      condition     = length(local.config_unfilled_dates) == 0 && length(local.config_placeholder_lines) == 0
      error_message = "${local.pipeline_config_path}: hadoop.snapshots dates not filled in (${local.config_date_placeholder} or not YYYY-MM-DD): ${join(", ", local.config_unfilled_dates)}${length(local.config_placeholder_lines) > 0 ? "; ${local.config_date_placeholder} is still on ${length(local.config_placeholder_lines)} non-comment line(s)" : ""}. Fill in the retrieval dates from datasets/subsets/subset-v2/ in infra/config/inputs/ and copy the input file again (infra/terraform/README.md \"Course inputs\")."
    }
  }
}

# Course inputs, part 2: the deployed file is the input that pipeline_input names: byte-identical
# to that input's file (so its checksum is that file's checksum), with each hadoop.inputs glob in
# the input's raw-zone directory (samples/ or subset-v2-<input>/), so a configuration cannot read a
# mix of inputs, or the samples by mistake.
resource "terraform_data" "config_input_binding" {
  input = {
    pipeline_input = var.pipeline_input
    config_sha256  = local.pipeline_config_sha256
  }

  lifecycle {
    precondition {
      condition     = local.pipeline_input_text != "" && local.pipeline_input_text == local.pipeline_config_text
      error_message = "pipeline_input = \"${var.pipeline_input}\": ${local.pipeline_config_path} must be a byte-identical copy of ${local.pipeline_input_file} (${local.pipeline_input_text == "" ? "that file is missing or empty" : "the files differ: deployed sha256 ${local.pipeline_config_sha256}, input sha256 ${sha256(local.pipeline_input_text)}"}). Copy the input file over the deployed file, or set pipeline_input to the input the deployed file reads."
    }
    precondition {
      condition     = length(local.config_input_globs) > 0 && length(local.config_globs_outside_input) == 0
      error_message = "pipeline_input = \"${var.pipeline_input}\": every hadoop.inputs glob must start with ${local.pipeline_input_dir} (outside it: ${join(", ", local.config_globs_outside_input)})."
    }
  }
}

# Embedding provider binding (Phase 15 decision-14, work order 43). One provider is active per
# deployment, and the pipeline and every service read the same file and environment, so pipeline
# embedding and query embedding use the same model. This object ties the switch to the file:
#   - s3Vectors.indexes names exactly the ACTIVE index set (vector_indexes under bedrock,
#     voyage_vector_indexes under voyage). Queries carry no model filter of their own (agent-report
#     71), so a provider with the other set's names would search Titan vectors with Voyage query
#     vectors (or the reverse) without any error; the plan is refused instead. Switching provider
#     is therefore embedding_provider plus the five index names of the deployed file and its input
#     files (a reviewed copy, like a change of input).
#   - models.embeddingProvider, models.embeddingModel and models.voyage.apiKeySecretArn are the
#     placeholders Terraform supplies (SCHOLARCHAIN_EMBEDDING_PROVIDER and _MODEL_ID from the switch,
#     the secret's ARN), never literals that could disagree with the switch. The section of the
#     active provider is present (core requires it; checked here at plan time too).
#   - The two index sets have the same logical names and base names, and no name in common
#     (core's catalog needs exactly one index per base name; one index is bound to one model).
# A separate checkable object, so a test can name exactly this refusal
# (tests/embedding_provider.tftest.hcl).
resource "terraform_data" "embedding_provider_binding" {
  input = {
    embedding_provider = var.embedding_provider
    config_sha256      = local.pipeline_config_sha256
  }

  lifecycle {
    precondition {
      condition     = local.config_vector_indexes == local.active_vector_indexes
      error_message = "embedding_provider = \"${var.embedding_provider}\": s3Vectors.indexes of ${local.pipeline_config_path} must name the ${var.embedding_provider} index set ${jsonencode(local.active_vector_indexes)} (got ${jsonencode(local.config_vector_indexes)}). Vectors of one model are never searched with query vectors of the other: switch the provider and the index names of the deployed file and the input files together (infra/terraform/README.md \"Embedding provider\")."
    }
    precondition {
      condition = (
        try(local.config_models.embeddingProvider, "") == "$${SCHOLARCHAIN_EMBEDDING_PROVIDER}" &&
        try(local.config_models.embeddingModel, "") == "$${SCHOLARCHAIN_EMBEDDING_MODEL_ID}" &&
        try(local.config_models.voyage.apiKeySecretArn, "") == "$${SCHOLARCHAIN_VOYAGE_API_KEY_SECRET_ARN}"
      )
      error_message = "models.embeddingProvider, models.embeddingModel and models.voyage.apiKeySecretArn must be exactly the placeholders $${SCHOLARCHAIN_EMBEDDING_PROVIDER}, $${SCHOLARCHAIN_EMBEDDING_MODEL_ID} and $${SCHOLARCHAIN_VOYAGE_API_KEY_SECRET_ARN}, so the provider, the model and the secret ARN come from embedding_provider and the secret resource, never from a literal."
    }
    precondition {
      condition     = can(local.config_models[var.embedding_provider])
      error_message = "embedding_provider = \"${var.embedding_provider}\": the configuration has no models.${var.embedding_provider} section (core requires the active provider's section)."
    }
    precondition {
      condition = (
        sort(keys(var.vector_indexes)) == sort(keys(var.voyage_vector_indexes)) &&
        local.index_base_names.bedrock == local.index_base_names.voyage &&
        length(setintersection(values(var.vector_indexes), values(var.voyage_vector_indexes))) == 0
      )
      error_message = "vector_indexes and voyage_vector_indexes must have the same logical names and the same base name per logical name (name-vN without -vN), and no index name in common (one index is bound to one embedding model)."
    }
  }
}

resource "aws_s3_object" "pipeline_config" {
  bucket     = aws_s3_bucket.data["artifacts"].id
  key        = local.pipeline_config_key
  content    = local.pipeline_config_text
  kms_key_id = aws_kms_key.data.arn

  content_type = "application/yaml"

  depends_on = [terraform_data.config_guards, terraform_data.config_dates, terraform_data.config_input_binding, terraform_data.embedding_provider_binding]
}
