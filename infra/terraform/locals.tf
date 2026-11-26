locals {
  prefix     = "${var.project}-${var.environment}"
  account_id = data.aws_caller_identity.current.account_id
  partition  = data.aws_partition.current.partition
  region     = data.aws_region.current.region
  az_count   = length(var.availability_zone_ids)
  az_by_id   = zipmap(data.aws_availability_zones.available.zone_ids, data.aws_availability_zones.available.names)
  azs        = [for id in var.availability_zone_ids : local.az_by_id[id]]

  required_tags = {
    Project            = var.project
    Environment        = var.environment
    Owner              = var.owner
    CostCenter         = var.cost_center
    Repository         = var.repository
    ManagedBy          = "terraform"
    DataClassification = "public-research-metadata"
  }

  # Persistent-resource protection is on unless the human has entered cleanup mode.
  protect = !var.cleanup_mode

  # Step Functions state machines (workflow.tf). The names and ARNs are built here from the prefix,
  # account, Region and partition, not read from the aws_sfn_state_machine resources, so that a
  # state machine's own role (trust policy and the KMS encryption-context condition in iam.tf) can
  # name it without depending on it. The state machine depends on its role; a role policy that
  # referenced the state machine would be created only after the state machine (whose creation
  # checks the role's logging permissions), and a later depends_on from the state machine on its
  # role policy would become a cycle (Phase 14 repair 12). tests/state_machine_kms.tftest.hcl
  # asserts that the resources use these names.
  state_machine_names = {
    pipeline         = "${local.prefix}-pipeline"
    service_rollback = "${local.prefix}-service-rollback"
  }
  state_machine_arns = {
    for k, n in local.state_machine_names : k => "arn:${local.partition}:states:${local.region}:${local.account_id}:stateMachine:${n}"
  }

  # Log delivery of the KMS-encrypted state machines (Phase 14 repair 14). With a customer managed
  # key and CloudWatch Logs integration, the execution role calls kms:GenerateDataKey with the
  # encryption context SourceArn = a CloudWatch Logs ARN of this account and Region, and
  # delivery.logs.amazonaws.com decrypts that data key (KMS decrypts only with the same encryption
  # context). The documentation's execution-role example is StringEquals
  # kms:EncryptionContext:SourceArn = "arn:aws:logs:<region>:<account>:*"; iam.tf and foundation.tf
  # use StringLike with that same value, which matches it whether Step Functions sends the literal
  # value or a log-group ARN of this account and Region, and nothing outside them.
  # https://docs.aws.amazon.com/step-functions/latest/dg/encryption-at-rest.html
  state_machine_log_source_arn_pattern = "arn:${local.partition}:logs:${local.region}:${local.account_id}:*"

  # EMR clusters of this account and Region (cluster IDs are j-<id>): the aws:SourceArn scope of the
  # data key policy's EMR log-encryption statements (foundation.tf, Phase 14 repair 17).
  # https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-plan-debugging.html
  emr_cluster_arn_pattern = "arn:${local.partition}:elasticmapreduce:${local.region}:${local.account_id}:cluster/j-*"

  # -------------------------------------------------------------------------------------------
  # Data lake. One bucket per zone (modules/storage/src/main/scala/scholarchain/storage/s3/
  # S3Layout.scala S3Zone: raw, curated, graph, semantic-context -> ragBucket, reports, logs),
  # plus the artifacts bucket (job jars, EMR scripts, rendered pipeline environment) and the
  # access-logs bucket (S3 server access logs, VPC flow logs, ALB logs; SSE-S3 because those log
  # deliveries do not support SSE-KMS targets). Inside each bucket the zone prefix of S3Layout is
  # kept (`curated/`, `graph/`, `semantic-context/`, `reports/`, `logs/`), except the raw zone:
  # raw objects live at the bucket root in the dataset manifest layout
  # `<dataset_id>/snapshot_date=YYYY-MM-DD/` (decision D2; S3Layout.rawObject, Hadoop
  # raw-layout-v1), so the raw zone prefix is empty.
  #
  # `purpose` is the bucket's Purpose tag value, so it may hold only letters, digits, spaces and
  # `+ - = . _ : /` (at most 256 characters). Deploy 1 failed on CreateBucket InvalidTag because
  # these values held `(`, `)`, `,`, `<` and `>` (Phase 14 repair 05); tags.tf refuses such a plan.
  # -------------------------------------------------------------------------------------------
  data_buckets = {
    raw       = { zone_prefix = "", purpose = "raw source snapshots S3Zone.Raw dataset_id/snapshot_date=YYYY-MM-DD/" }
    curated   = { zone_prefix = "curated/", purpose = "Hadoop and entity-resolution outputs S3Zone.Curated" }
    graph     = { zone_prefix = "graph/", purpose = "Spark graph outputs and Neptune bulk-load files S3Zone.Graph" }
    rag       = { zone_prefix = "semantic-context/", purpose = "semantic text documents S3Zone.SemanticContext" }
    reports   = { zone_prefix = "reports/", purpose = "run reports and rejected records S3Zone.Reports" }
    logs      = { zone_prefix = "logs/", purpose = "application and EMR logs S3Zone.Logs" }
    artifacts = { zone_prefix = "", purpose = "job jars / EMR bootstrap and step scripts / pipeline environment" }
  }
  bucket_names = merge(
    { for k, _ in local.data_buckets : k => "${local.prefix}-${k}-${local.account_id}" },
    { access_logs = "${local.prefix}-access-logs-${local.account_id}" }
  )

  # -------------------------------------------------------------------------------------------
  # DynamoDB. Keys, GSIs and TTL from modules/storage/src/main/scala/scholarchain/storage/
  # dynamodb/TableDesigns.scala (all key attributes are strings, per its header comment).
  # -------------------------------------------------------------------------------------------
  dynamodb_tables = {
    run-ledger = {
      env_var = "SCHOLARCHAIN_DDB_RUN_LEDGER_TABLE"
      hash    = "runId"
      range   = "recordKey"
      gsis    = [{ name = "byStage", hash = "pipelineStage", range = "stageSortKey", projection = "KEYS_ONLY" }]
      ttl     = null
    }
    entity-link-cache = {
      env_var = "SCHOLARCHAIN_DDB_ENTITY_LINK_CACHE_TABLE"
      hash    = "sourceId"
      range   = "policyRun"
      gsis    = [{ name = "byTarget", hash = "targetId", range = "targetSortKey", projection = "ALL" }]
      ttl     = null
    }
    query-session = {
      env_var = "SCHOLARCHAIN_DDB_QUERY_SESSION_TABLE"
      hash    = "queryId"
      range   = "recordKey"
      gsis    = []
      ttl     = "expiresAt"
    }
    evidence-bundle = {
      env_var = "SCHOLARCHAIN_DDB_EVIDENCE_BUNDLE_TABLE"
      hash    = "bundleId"
      range   = "recordKey"
      gsis = [
        { name = "byQuery", hash = "queryId", range = "bundleId", projection = "KEYS_ONLY" },
        { name = "byEvidence", hash = "evidenceId", range = "bundleId", projection = "KEYS_ONLY" },
      ]
      ttl = null
    }
    artifact-registry = {
      env_var = "SCHOLARCHAIN_DDB_ARTIFACT_REGISTRY_TABLE"
      hash    = "artifactName"
      range   = "version"
      gsis    = [{ name = "byRun", hash = "runId", range = "artifactVersionKey", projection = "ALL" }]
      ttl     = null
    }
    researcher-metric-cache = {
      env_var = "SCHOLARCHAIN_DDB_RESEARCHER_METRIC_CACHE_TABLE"
      hash    = "pk"
      range   = "sk"
      gsis    = []
      ttl     = null
    }
    query-job = {
      env_var = "SCHOLARCHAIN_DDB_QUERY_JOB_TABLE"
      hash    = "jobId"
      range   = "recordKey"
      gsis    = []
      ttl     = "expiresAt"
    }
    idempotency = {
      env_var = "SCHOLARCHAIN_DDB_IDEMPOTENCY_TABLE"
      hash    = "recordId"
      range   = "recordKey"
      gsis    = []
      ttl     = "expiresAt"
    }
  }

  # -------------------------------------------------------------------------------------------
  # S3 Vectors. Non-filterable keys from modules/storage/src/main/scala/scholarchain/storage/
  # vectors/VectorModel.scala VectorMetadata.NonFilterableKeys; an index whose spec differs is a
  # CONFLICT for the loader (VectorIndexes.ensure), so these must match exactly.
  # -------------------------------------------------------------------------------------------
  vector_bucket_name         = "${local.prefix}-vectors-${local.account_id}"
  vector_non_filterable_keys = ["chunkOrdinal", "metricVersion", "summaryVersion", "textHash", "textRef"]
  # Both index sets (variables.tf vector_indexes and voyage_vector_indexes; Phase 15 decision-14).
  vector_index_name_list = sort(distinct(concat(values(var.vector_indexes), values(var.voyage_vector_indexes))))
  # Generation 1 keeps the original identifier, so the default plan has no Neptune change; a later
  # generation replaces the cluster (variables.tf neptune_cluster_generation, Phase 15 work order
  # 66). The storage loader's graph lock key is the first DNS label of the writer endpoint, i.e.
  # this identifier (LoaderCommands.scala NeptuneLoadCommand.clusterKey), so a new generation has
  # a new, free lock.
  neptune_cluster_identifier   = var.neptune_cluster_generation == 1 ? "${local.prefix}-graph" : "${local.prefix}-graph-g${var.neptune_cluster_generation}"
  neptune_lock_artifact        = "neptune-graph/${lower(local.neptune_cluster_identifier)}"
  neptune_disabled_placeholder = "neptune-disabled.invalid"

  # -------------------------------------------------------------------------------------------
  # Services. One image, six main classes (modules/services/src/main/scala/scholarchain/services/
  # Mains.scala). Ports equal servicesRuntime.<service>.port of the deployment configuration
  # (infra/config/scholarchain-config-<env>.yaml; config.tf refuses a plan where they differ).
  # Routes from
  # modules/services/src/main/scala/scholarchain/services/routes/Routes.scala.
  # -------------------------------------------------------------------------------------------
  services = {
    query-api = {
      main_class    = "scholarchain.services.QueryApiMain"
      port          = 8081
      api           = true
      path_patterns = ["/v1/query", "/v1/query/*"]
      priority      = 10
      needs_secret  = true
      embeds        = true
    }
    jobs-api = {
      main_class    = "scholarchain.services.JobsApiMain"
      port          = 8082
      api           = true
      path_patterns = ["/v1/jobs/*"]
      priority      = 20
      needs_secret  = true
      embeds        = false
    }
    evidence-api = {
      main_class    = "scholarchain.services.EvidenceApiMain"
      port          = 8083
      api           = true
      path_patterns = ["/v1/evidence/*"]
      priority      = 30
      needs_secret  = true
      embeds        = false
    }
    graph-api = {
      main_class    = "scholarchain.services.GraphApiMain"
      port          = 8084
      api           = true
      path_patterns = ["/v1/graph/*"]
      priority      = 40
      needs_secret  = true
      embeds        = false
    }
    explain-api = {
      main_class    = "scholarchain.services.ExplainApiMain"
      port          = 8085
      api           = true
      path_patterns = ["/v1/explain/*"]
      priority      = 50
      needs_secret  = true
      embeds        = false
    }
    query-worker = {
      main_class    = "scholarchain.services.QueryWorkerMain"
      port          = 0
      api           = false
      path_patterns = []
      priority      = 0
      needs_secret  = false
      embeds        = true
    }
  }
  api_services = { for k, v in local.services : k => v if v.api }

  # -------------------------------------------------------------------------------------------
  # Embedding provider (Phase 15 decision-14; variables.tf embedding_provider). `embeds` above marks
  # the services that embed query text at runtime: query-api and query-worker, the two processes
  # whose engine opens the embedder (modules/services/.../runtime/Composition.scala openEngine,
  # reached from Composition.service for query-api and Composition.openWorker for the worker, with
  # the embedder opener from AwsRuntime's Openers; jobs, evidence, explain and graph never embed).
  # Of the pipeline tasks only embed-work embeds
  # (compute.tf local.pipeline_tasks; rag embed-work needsModel = true, embed-enqueue false).
  # Under voyage exactly these task definitions receive SCHOLARCHAIN_VOYAGE_API_KEY from Secrets
  # Manager (compute.tf), and the execution role may read that one secret (iam.tf); under bedrock
  # nothing is injected and the secret needs no value.
  # -------------------------------------------------------------------------------------------
  voyage_active         = var.embedding_provider == "voyage"
  vector_index_sets     = { bedrock = var.vector_indexes, voyage = var.voyage_vector_indexes }
  active_vector_indexes = local.vector_index_sets[var.embedding_provider]
  embedding_model_ids = {
    bedrock = var.embedding_model_id
    voyage  = var.voyage_embedding_model_id
  }
  active_embedding_model_id = local.embedding_model_ids[var.embedding_provider]
  # The environment variable rag reads the Voyage API key from (fixed name; never a config key).
  voyage_api_key_env_var = "SCHOLARCHAIN_VOYAGE_API_KEY"
  embedding_services     = sort([for k, v in local.services : k if v.embeds])

  neptune_writer_endpoint = var.enable_neptune ? aws_neptune_cluster.graph[0].endpoint : local.neptune_disabled_placeholder
  neptune_reader_endpoint = var.enable_neptune ? aws_neptune_cluster.graph[0].reader_endpoint : local.neptune_disabled_placeholder

  # -------------------------------------------------------------------------------------------
  # Runtime configuration contract: every ${SCHOLARCHAIN_*} placeholder of the configuration file
  # that is not a secret (grep -rhoE '"SCHOLARCHAIN_[A-Z0-9_]+"' modules). The API-key document
  # (SCHOLARCHAIN_API_KEYS_DOCUMENT) and the Voyage API key (SCHOLARCHAIN_VOYAGE_API_KEY) are NOT
  # here: ECS injects them from Secrets Manager by ARN.
  # -------------------------------------------------------------------------------------------
  runtime_environment = merge(
    {
      SCHOLARCHAIN_ENVIRONMENT                = var.environment
      SCHOLARCHAIN_AWS_REGION                 = local.region
      SCHOLARCHAIN_AWS_ACCOUNT_ID             = local.account_id
      SCHOLARCHAIN_RAW_BUCKET                 = aws_s3_bucket.data["raw"].bucket
      SCHOLARCHAIN_CURATED_BUCKET             = aws_s3_bucket.data["curated"].bucket
      SCHOLARCHAIN_GRAPH_BUCKET               = aws_s3_bucket.data["graph"].bucket
      SCHOLARCHAIN_RAG_BUCKET                 = aws_s3_bucket.data["rag"].bucket
      SCHOLARCHAIN_REPORTS_BUCKET             = aws_s3_bucket.data["reports"].bucket
      SCHOLARCHAIN_LOGS_BUCKET                = aws_s3_bucket.data["logs"].bucket
      SCHOLARCHAIN_VECTOR_BUCKET              = aws_s3vectors_vector_bucket.semantic.vector_bucket_name
      SCHOLARCHAIN_NEPTUNE_ENDPOINT           = local.neptune_writer_endpoint
      SCHOLARCHAIN_NEPTUNE_READER_ENDPOINT    = local.neptune_reader_endpoint
      SCHOLARCHAIN_NEPTUNE_BULK_LOAD_ROLE_ARN = aws_iam_role.neptune_bulk_load.arn
      SCHOLARCHAIN_EMBEDDING_QUEUE_URL        = aws_sqs_queue.embedding.url
      SCHOLARCHAIN_EMBEDDING_DLQ_URL          = aws_sqs_queue.embedding_dlq.url
      SCHOLARCHAIN_QUERY_JOB_QUEUE_URL        = aws_sqs_queue.query_job.url
      SCHOLARCHAIN_QUERY_JOB_DLQ_URL          = aws_sqs_queue.query_job_dlq.url
      SCHOLARCHAIN_EMBEDDING_PROVIDER         = var.embedding_provider
      SCHOLARCHAIN_EMBEDDING_MODEL_ID         = local.active_embedding_model_id
      # The ARN of the Voyage API-key secret, never its value (models.voyage.apiKeySecretArn). Set
      # under both providers: the voyage section is in the configuration either way, and core
      # resolves every placeholder. The key itself is injected by ECS, under voyage only.
      SCHOLARCHAIN_VOYAGE_API_KEY_SECRET_ARN = aws_secretsmanager_secret.voyage_api_key.arn
      SCHOLARCHAIN_SYNTHESIS_MODEL_ID        = var.synthesis_model_id
      SCHOLARCHAIN_VERIFICATION_MODEL_ID     = var.verification_model_id
      SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID     = var.services_graph_run_id
      SCHOLARCHAIN_SERVICES_ER_RUN_ID        = var.services_er_run_id
      # Raw-zone root and dblp snapshot prefix (raw-layout-v1, decision D2). Hadoop refuses any key
      # prefix on the input root, and a DTD directory other than the dblp snapshot prefix of
      # hadoop.snapshots.dblp, which is read from the configuration file (config.tf).
      SCHOLARCHAIN_HADOOP_INPUT_ROOT  = "s3://${aws_s3_bucket.data["raw"].bucket}/"
      SCHOLARCHAIN_HADOOP_OUTPUT_ROOT = "s3://${aws_s3_bucket.data["curated"].bucket}/curated/hadoop/"
      SCHOLARCHAIN_DBLP_DTD_DIR       = "s3://${aws_s3_bucket.data["raw"].bucket}/dblp/snapshot_date=${local.dblp_snapshot}/"
    },
    { for k, t in local.dynamodb_tables : t.env_var => aws_dynamodb_table.this[k].name }
  )

  # -------------------------------------------------------------------------------------------
  # Pipeline environment (EMR stages and the loader and embedding ECS tasks). The core loader
  # resolves the whole configuration, so the two services-binding placeholders must be set even
  # though no pipeline stage reads servicesRuntime (Hadoop reads `hadoop`, entity resolution
  # `entityResolution`, Spark `graph` and `sparkAnalytics`, the loaders and the embedding entry
  # points ScholarChainConfig, which has no servicesRuntime section). The binding names the runs
  # the services serve, which a pipeline run produces, so the pipeline always gets this fixed,
  # well-formed sentinel (a RunId that no run can have: 64 zero hex digits). Because it never
  # changes, the resolved configuration hash, which is part of every pipeline run ID, does not
  # change when the human later binds the services to a run.
  # -------------------------------------------------------------------------------------------
  pipeline_unbound_run_id = "run-${join("", [for _ in range(64) : "0"])}"
  pipeline_environment = merge(local.runtime_environment, {
    SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID = local.pipeline_unbound_run_id
    SCHOLARCHAIN_SERVICES_ER_RUN_ID    = local.pipeline_unbound_run_id
  })

  # -------------------------------------------------------------------------------------------
  # Bedrock model ARNs (InvokeModel; Converse is authorized as bedrock:InvokeModel).
  #   On-demand model ID (amazon.titan-embed-text-v2:0): the foundation model in this Region.
  #   Geographic inference profile ID (<geo>.<model>, for example the D3 synthesis model
  #   us.anthropic.claude-haiku-4-5-20251001-v1:0, which supports INFERENCE_PROFILE invocation
  #   only): the profile ARN in this Region, plus the foundation model in every Region the profile
  #   routes to, conditioned on bedrock:InferenceProfileArn so the model is reachable only through
  #   that profile (https://docs.aws.amazon.com/bedrock/latest/userguide/
  #   geographic-cross-region-inference.html). The destination Regions come from
  #   var.inference_profile_regions; global profiles are not supported (toggle guard).
  # -------------------------------------------------------------------------------------------
  bedrock_geo_re = "^(us|eu|apac|jp|au|ca|us-gov|global)\\."
  bedrock_models = {
    # The embedding model is a Bedrock model only under bedrock (under voyage it is called through
    # the Voyage API and gets no Bedrock grant).
    for id in distinct(compact([local.voyage_active ? "" : var.embedding_model_id, var.synthesis_model_id, var.verification_model_id])) : id => {
      profile = can(regex(local.bedrock_geo_re, id))
      geo     = can(regex(local.bedrock_geo_re, id)) ? regex(local.bedrock_geo_re, id)[0] : ""
      base    = replace(id, "/^(us|eu|apac|jp|au|ca|us-gov|global)\\./", "")
    }
  }
  bedrock_direct_arns = {
    for id, m in local.bedrock_models : id => "arn:${local.partition}:bedrock:${local.region}::foundation-model/${id}" if !m.profile
  }
  bedrock_profiles = {
    for id, m in local.bedrock_models : id => {
      profile_arn = "arn:${local.partition}:bedrock:${local.region}:${local.account_id}:inference-profile/${id}"
      model_arns  = [for r in lookup(var.inference_profile_regions, m.geo, []) : "arn:${local.partition}:bedrock:${r}::foundation-model/${m.base}"]
    } if m.profile
  }
  # The embedding model alone (loader role); empty under voyage.
  embedding_direct_arns = [for id, a in local.bedrock_direct_arns : a if !local.voyage_active && id == var.embedding_model_id]
  embedding_profiles    = { for id, p in local.bedrock_profiles : id => p if !local.voyage_active && id == var.embedding_model_id }

  log_group_prefix = "/${var.project}/${var.environment}"

  # Upper bound of the Titan calls the embed-work sessions can make (toggle guards, bedrock only).
  bedrock_embed_capacity = var.embed_work_max_iterations * floor(var.embed_work_max_duration_seconds / 60) * try(local.pipeline_config.models.bedrock.embeddingRequestsPerMinute, 0)
}

# Toggle consistency guards: a plan fails here, with a reason, instead of producing a stack that
# cannot work (for example Fargate tasks in private subnets with no route to ECR).
resource "terraform_data" "toggle_guards" {
  input = {
    services = var.enable_services
    ingress  = var.enable_ingress
    emr      = var.enable_emr
  }

  lifecycle {
    precondition {
      condition     = !var.enable_services || var.enable_nat || var.enable_interface_endpoints
      error_message = "enable_services needs egress: set enable_nat or enable_interface_endpoints."
    }
    # Phase 15 decision-14: api.voyageai.com is reachable only through the NAT gateway (no VPC
    # endpoint exists for it); embed-work, query-api and query-worker reach it on 443 through the
    # existing workload_https_nat rules (network.tf).
    precondition {
      condition     = !local.voyage_active || var.enable_nat
      error_message = "embedding_provider = \"voyage\" requires enable_nat: the Voyage API (api.voyageai.com:443) has no VPC endpoint, so embed-work, query-api and query-worker reach it only through the NAT gateway."
    }
    precondition {
      condition     = !var.enable_emr || var.enable_nat || var.enable_interface_endpoints
      error_message = "enable_emr needs egress to the EMR service: set enable_nat or enable_interface_endpoints."
    }
    precondition {
      condition     = !var.enable_emr || var.emr_standing_code_version != ""
      error_message = "enable_emr requires emr_standing_code_version (the 40-hex release the standing cluster installs; changing it replaces the cluster)."
    }
    precondition {
      condition     = !var.enable_ingress || (var.enable_services && local.api_dns_enabled)
      error_message = "enable_ingress requires enable_services, api_domain_name and api_hosted_zone_name (the HTTPS listener uses only the Terraform-managed, DNS-validated certificate; dns.tf)."
    }
    # Phase 14 repair 27: the client CIDRs come only from TF_VAR_ingress_allowed_cidrs; an ALB
    # with no client rule would serve nobody, so an unset or empty value refuses the plan here as
    # well as in scripts/plan.sh. Only the count is read (the message names no value).
    precondition {
      condition     = !var.enable_ingress || length(var.ingress_allowed_cidrs) > 0
      error_message = "enable_ingress requires ingress_allowed_cidrs: export TF_VAR_ingress_allowed_cidrs with the allowed client CIDR list (it is never set in a committed file)."
    }
    precondition {
      condition     = (var.api_domain_name == "") == (var.api_hosted_zone_name == "")
      error_message = "Set both api_domain_name and api_hosted_zone_name, or neither."
    }
    precondition {
      condition     = !var.enable_services || (var.services_graph_run_id != "" && var.services_er_run_id != "")
      error_message = "enable_services requires services_graph_run_id and services_er_run_id (the runs a completed pipeline run produced)."
    }
    precondition {
      condition     = alltrue([for id, m in local.bedrock_models : !m.profile || (m.geo != "global" && length(lookup(var.inference_profile_regions, m.geo, [])) > 0)])
      error_message = "Every inference-profile model ID needs a geographic prefix listed in inference_profile_regions (global profiles are not supported)."
    }
    precondition {
      condition     = var.pipeline_timeout_minutes * 60 >= local.pipeline_worst_case_seconds
      error_message = "pipeline_timeout_minutes must cover the sum of the pipeline's per-stage bounds plus the RunTask start-failure retry waits of every ECS launch (${ceil(local.pipeline_worst_case_seconds / 60)} minutes with these variables), so every stage ends on its own timeout first."
    }
    # review-report-05 F4: an embed-work session that exits 9 because messages it left for
    # redelivery are still in flight is rerun only after those messages are visible again;
    # with a shorter wait the next session sees an empty queue and exits 9 again.
    precondition {
      condition     = var.embed_work_retry_wait_seconds >= var.embedding_queue_visibility_seconds
      error_message = "embed_work_retry_wait_seconds must be at least embedding_queue_visibility_seconds, so messages left in flight are visible again when the next embed-work session starts."
    }
    # review-report-05 F5: cross-flag rules that the pipeline CLIs enforce at run time, checked at
    # plan time so a run cannot fail with a usage error (exit 2) after the EMR spend.
    #   neptune-load: --poll-interval-seconds <= --max-wait-seconds
    #   (modules/storage/.../cli/LoaderCommands.scala NeptuneLoadCommand.parse).
    precondition {
      condition     = var.neptune_load_poll_interval_seconds <= var.neptune_load_max_wait_seconds
      error_message = "neptune_load_poll_interval_seconds must not exceed neptune_load_max_wait_seconds (neptune-load refuses --poll-interval-seconds above --max-wait-seconds with a usage error)."
    }
    #   embed-enqueue with a selection policy (Phase 15 agent-report-19; rag EmbeddingCommands
    #   parse and EmbeddingSelection): --selection-target <= --max-units, --max-candidate-units >=
    #   --selection-target, and the target within embeddingQueue.maxEnqueuePerRun of the
    #   configuration (the unit cap is the minimum of the two; a larger target is exit 3 after the
    #   export is read).
    precondition {
      condition = var.embedding_selection_policy == "none" || (
        var.embedding_selection_target <= var.embedding_max_units &&
        var.embedding_selection_target <= try(local.pipeline_config.embeddingQueue.maxEnqueuePerRun, 0) &&
        var.embedding_max_candidate_units >= var.embedding_selection_target
      )
      error_message = "embedding selection: embedding_selection_target (${var.embedding_selection_target}) must not exceed embedding_max_units (${var.embedding_max_units}) or embeddingQueue.maxEnqueuePerRun of the configuration (${try(local.pipeline_config.embeddingQueue.maxEnqueuePerRun, "missing")}), and embedding_max_candidate_units (${var.embedding_max_candidate_units}) must be at least the target."
    }
    # Phase 15 work order 43 (decision-14, agent-report-70): under bedrock, the selection must fit
    # the request capacity of the embed-work sessions at models.bedrock.embeddingRequestsPerMinute of
    # the configuration (one Titan call per unit): iterations x floor(duration / 60) x rate. This is
    # an upper bound, not a guarantee: run p15-10k-04 lost receives to throttled retries at 9,250 of
    # 10,800. It refuses the course environment's bedrock state with the 10,250 target of its voyage
    # state (9,900 calls with three 3300 s sessions at 60 per minute; environments/course.tfvars).
    precondition {
      condition     = local.voyage_active || var.embedding_selection_policy == "none" || var.embedding_selection_target <= local.bedrock_embed_capacity
      error_message = "embedding_provider = \"bedrock\": embedding_selection_target (${var.embedding_selection_target}) exceeds the Bedrock request capacity of the embed-work sessions, embed_work_max_iterations x floor(embed_work_max_duration_seconds / 60) x models.bedrock.embeddingRequestsPerMinute = ${local.bedrock_embed_capacity} (one Titan call per unit). Lower the target or use voyage."
    }
    # Phase 15 agent-report-22 and work order 22: the selected input's entity-resolution heap fits
    # the primary node with the measured (m5.xlarge) or derived headroom of its instance type left
    # for the node's daemons and the JVM's non-heap memory, on an instance type whose memory and
    # headroom are recorded (workflow.tf local.emr_instance_memory_gib and
    # local.er_heap_headroom_gib_by_type). On m5.xlarge: at most 6 GiB.
    precondition {
      condition = (
        contains(keys(local.emr_instance_memory_gib), local.emr_primary_instance_type) &&
        local.er_heap_headroom_recorded &&
        local.er_jvm_max_heap_gib <= lookup(local.emr_instance_memory_gib, local.emr_primary_instance_type, 0) - local.er_heap_headroom_gib
      )
      error_message = "er_jvm_max_heap_gib_by_input[\"${var.pipeline_input}\"] (${local.er_jvm_max_heap_gib} GiB) must be at most the memory of the EMR primary node type ${local.emr_primary_instance_type} minus its headroom of ${local.er_heap_headroom_gib} GiB (${contains(keys(local.emr_instance_memory_gib), local.emr_primary_instance_type) && local.er_heap_headroom_recorded ? "${local.emr_instance_memory_gib[local.emr_primary_instance_type] - local.er_heap_headroom_gib} GiB" : "memory or headroom NOT recorded in local.emr_instance_memory_gib / local.er_heap_headroom_gib_by_type (workflow.tf); record them first"}). A larger heap needs a larger primary node (emr_primary_instance_type), an expensive scale change with its own plan and cost approval."
    }
    precondition {
      condition     = alltrue([for k, n in var.service_desired_counts : contains(keys(local.services), k) && n >= 0 && n <= var.max_tasks_per_service])
      error_message = "service_desired_counts keys must be service names and each count must be within 0..max_tasks_per_service."
    }
    # Phase 15 work order 02 (G2): autoscaling bounds within the service guard, and a scaled
    # service's configured count either 0 (target held at min = max = 0) or inside [min, max], so that the
    # count Terraform creates the service with is one the autoscaler keeps.
    precondition {
      condition     = var.service_autoscaling_min_tasks <= var.service_autoscaling_max_tasks && var.service_autoscaling_max_tasks <= var.max_tasks_per_service
      error_message = "service_autoscaling_min_tasks <= service_autoscaling_max_tasks <= max_tasks_per_service must hold."
    }
    precondition {
      condition = alltrue([
        for s in local.scaled_services : lookup(var.service_desired_counts, s, 0) == 0 ||
        (lookup(var.service_desired_counts, s, 0) >= var.service_autoscaling_min_tasks && lookup(var.service_desired_counts, s, 0) <= var.service_autoscaling_max_tasks)
      ])
      error_message = "service_desired_counts of an autoscaled service (${join(", ", local.scaled_services)}) must be 0 or within service_autoscaling_min_tasks..service_autoscaling_max_tasks."
    }
    precondition {
      condition     = var.emr_core_count >= 1 && var.emr_core_count <= var.emr_max_capacity_instances
      error_message = "emr_core_count must be within 1..emr_max_capacity_instances."
    }
  }
}
