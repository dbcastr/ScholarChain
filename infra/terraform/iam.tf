# IAM. Separate roles per job, each scoped to the resources and actions its code uses:
#
#   runtime (ECS task roles, one per service)  -> data-plane reads; writes only where the service
#                                                 writes (TableDesigns access patterns)
#   ecs-execution                              -> image pull, log delivery, the API-key document
#                                                 secret by ARN, and the Voyage API-key secret
#                                                 under embedding_provider = voyage only
#   loader (pipeline loader and embedding      -> exactly the StorageLoaderMain and RagEmbeddingMain
#           ECS tasks)                            interface tables: pipeline tables, run-directory
#                                                 reads, put-if-absent outputs, vectors, Neptune
#                                                 loader actions, embedding queue, embedding model
#   neptune-bulk-load (assumed by Neptune)     -> read graph/neptune-load/ only
#   emr-service / emr-ec2                      -> EMR control plane / job data access
#   pipeline-states (Step Functions)           -> transient EMR clusters tagged for this project,
#                                                 the three pipeline ECS task definitions, the
#                                                 EMR stage records, and (Neptune load-only mode,
#                                                 enable_neptune only) the one graph lock item
#   service-rollback-states (Step Functions)   -> UpdateService with a recorded task definition only,
#                                                 passing only the service task definitions' roles
#   release-deployer / pipeline-operator       -> deployment execution, separate from runtime
#
# Action lists are derived from the SDK calls in modules/storage/src/main/scala/scholarchain/
# storage/aws/*.scala (DynamoDB GetItem, PutItem, Query; S3 GetObject, HeadObject, PutObject,
# ListObjectsV2; SQS SendMessageBatch, ReceiveMessage, DeleteMessageBatch, GetQueueAttributes;
# S3 Vectors CreateIndex, GetIndex, GetVectorBucket, PutVectors, GetVectors, QueryVectors,
# DeleteVectors; Neptune data API ExecuteOpenCypherQuery, StartLoaderJob, GetLoaderJobStatus),
# modules/rag (Bedrock InvokeModel and Converse, which is authorized as bedrock:InvokeModel) and
# modules/services (which calls which).
#
# Terraform apply itself is NOT run by any role defined here: it runs under the human-held
# administrative principal that the human approves for each apply (docs/agents.md section 5).

locals {
  table_arns     = { for k, t in aws_dynamodb_table.this : k => t.arn }
  all_table_arns = values(local.table_arns)
  all_index_arns = [for a in local.all_table_arns : "${a}/index/*"]
  # S3 Vectors data-plane grants cover the ACTIVE index set only (Phase 15 decision-14): a voyage
  # deployment cannot read or write the Titan-bound -v1 indexes and a bedrock deployment cannot
  # touch the Voyage-bound -v2 indexes, so IAM backs storage's one-model-per-index binding.
  vector_index_arn = sort([for i in values(local.voyage_active ? aws_s3vectors_index.voyage : aws_s3vectors_index.this) : i.index_arn])
  neptune_db_arn   = var.enable_neptune ? "arn:${local.partition}:neptune-db:${local.region}:${local.account_id}:${aws_neptune_cluster.graph[0].cluster_resource_id}/*" : ""

  kms_via_services = [for s in ["dynamodb", "s3", "sqs", "s3vectors", "secretsmanager", "logs"] : "${s}.${local.region}.amazonaws.com"]
}

data "aws_iam_policy_document" "ecs_tasks_trust" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["ecs-tasks.amazonaws.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [local.account_id]
    }
    condition {
      test     = "ArnLike"
      variable = "aws:SourceArn"
      values   = ["arn:${local.partition}:ecs:${local.region}:${local.account_id}:*"]
    }
  }
}

# ---------------------------------------------------------------------------------------------
# ECS task execution role (shared by all task definitions): pull the one services image, write
# to the ScholarChain ECS log groups, read the API-key document secret by ARN.
# ---------------------------------------------------------------------------------------------
resource "aws_iam_role" "ecs_execution" {
  name               = "${local.prefix}-ecs-execution"
  description        = "ECS task execution: image pull, logs, API-key secret by ARN"
  assume_role_policy = data.aws_iam_policy_document.ecs_tasks_trust.json
}

data "aws_iam_policy_document" "ecs_execution" {
  statement {
    sid       = "EcrAuthorization"
    actions   = ["ecr:GetAuthorizationToken"]
    resources = ["*"]
  }

  statement {
    sid       = "PullServicesImage"
    actions   = ["ecr:BatchCheckLayerAvailability", "ecr:BatchGetImage", "ecr:GetDownloadUrlForLayer"]
    resources = [aws_ecr_repository.services.arn]
  }

  statement {
    sid       = "WriteServiceLogs"
    actions   = ["logs:CreateLogStream", "logs:PutLogEvents"]
    resources = concat([for g in aws_cloudwatch_log_group.service : "${g.arn}:*"], [for g in aws_cloudwatch_log_group.pipeline_task : "${g.arn}:*"])
  }

  statement {
    sid       = "ReadApiKeysDocument"
    actions   = ["secretsmanager:GetSecretValue"]
    resources = [aws_secretsmanager_secret.api_keys_document.arn]
  }

  # Phase 15 decision-14: ECS injects the Voyage API key into embed-work, query-api and
  # query-worker (compute.tf) only under voyage, so only then may the execution role read it.
  dynamic "statement" {
    for_each = local.voyage_active ? [1] : []
    content {
      sid       = "ReadVoyageApiKey"
      actions   = ["secretsmanager:GetSecretValue"]
      resources = [aws_secretsmanager_secret.voyage_api_key.arn]
    }
  }

  statement {
    sid       = "DecryptWithDataKey"
    actions   = ["kms:Decrypt"]
    resources = [aws_kms_key.data.arn]
    condition {
      test     = "StringEquals"
      variable = "kms:ViaService"
      values   = ["secretsmanager.${local.region}.amazonaws.com", "ecr.${local.region}.amazonaws.com"]
    }
  }
}

resource "aws_iam_role_policy" "ecs_execution" {
  name   = "execution"
  role   = aws_iam_role.ecs_execution.id
  policy = data.aws_iam_policy_document.ecs_execution.json
}

# ---------------------------------------------------------------------------------------------
# Runtime task roles: one per service. Every service reads the pipeline and service tables it
# serves (the binding and readiness checks read RunLedger, ArtifactRegistry and the audit
# tables); only query-api and query-worker write, and only to the tables their access patterns
# write. Neptune access is read-only (ReadDataViaQuery on the reader endpoint).
# ---------------------------------------------------------------------------------------------
locals {
  task_role_specs = {
    query-api = {
      write_tables = ["query-job", "idempotency", "query-session", "evidence-bundle"]
      read_rag     = true
      vectors      = true
      bedrock      = true
      neptune      = true
      sqs_send     = [aws_sqs_queue.query_job.arn]
      sqs_receive  = []
      sqs_attrs    = [aws_sqs_queue.query_job.arn, aws_sqs_queue.query_job_dlq.arn]
    }
    jobs-api = {
      write_tables = []
      read_rag     = false
      vectors      = false
      bedrock      = false
      neptune      = false
      sqs_send     = []
      sqs_receive  = []
      sqs_attrs    = []
    }
    evidence-api = {
      write_tables = []
      read_rag     = true
      vectors      = false
      bedrock      = false
      neptune      = false
      sqs_send     = []
      sqs_receive  = []
      sqs_attrs    = []
    }
    graph-api = {
      write_tables = []
      read_rag     = false
      vectors      = false
      bedrock      = false
      neptune      = true
      sqs_send     = []
      sqs_receive  = []
      sqs_attrs    = []
    }
    explain-api = {
      write_tables = []
      read_rag     = true
      vectors      = false
      bedrock      = false
      neptune      = false
      sqs_send     = []
      sqs_receive  = []
      sqs_attrs    = []
    }
    query-worker = {
      write_tables = ["query-job", "query-session", "evidence-bundle"]
      read_rag     = true
      vectors      = true
      bedrock      = true
      neptune      = true
      sqs_send     = [aws_sqs_queue.query_job.arn, aws_sqs_queue.query_job_dlq.arn]
      sqs_receive  = [aws_sqs_queue.query_job.arn, aws_sqs_queue.query_job_dlq.arn]
      sqs_attrs    = [aws_sqs_queue.query_job.arn, aws_sqs_queue.query_job_dlq.arn]
    }
  }
}

resource "aws_iam_role" "task" {
  for_each = local.task_role_specs

  name               = "${local.prefix}-${each.key}-task"
  description        = "Runtime role of ${each.key}"
  assume_role_policy = data.aws_iam_policy_document.ecs_tasks_trust.json
}

data "aws_iam_policy_document" "task" {
  for_each = local.task_role_specs

  statement {
    sid       = "ReadTables"
    actions   = ["dynamodb:GetItem", "dynamodb:Query"]
    resources = concat(local.all_table_arns, local.all_index_arns)
  }

  dynamic "statement" {
    for_each = length(each.value.write_tables) > 0 ? [1] : []
    content {
      sid       = "ConditionalPutOwnTables"
      actions   = ["dynamodb:PutItem"]
      resources = [for t in each.value.write_tables : local.table_arns[t]]
    }
  }

  dynamic "statement" {
    for_each = each.value.read_rag ? [1] : []
    content {
      sid       = "ReadSemanticContext"
      actions   = ["s3:GetObject"]
      resources = ["${aws_s3_bucket.data["rag"].arn}/semantic-context/*"]
    }
  }

  dynamic "statement" {
    for_each = each.value.vectors ? [1] : []
    content {
      sid       = "QueryVectors"
      actions   = ["s3vectors:QueryVectors", "s3vectors:GetVectors", "s3vectors:GetIndex"]
      resources = local.vector_index_arn
    }
  }

  dynamic "statement" {
    for_each = each.value.vectors ? [1] : []
    content {
      sid       = "DescribeVectorBucket"
      actions   = ["s3vectors:GetVectorBucket"]
      resources = [aws_s3vectors_vector_bucket.semantic.vector_bucket_arn]
    }
  }

  # Bedrock (locals.tf bedrock_*): on-demand models in this Region; inference profiles in this
  # Region; and each profile's foundation model in its destination Regions, only through that
  # profile (bedrock:InferenceProfileArn).
  dynamic "statement" {
    for_each = each.value.bedrock && length(local.bedrock_direct_arns) > 0 ? [1] : []
    content {
      sid       = "InvokeOnDemandModels"
      actions   = ["bedrock:InvokeModel"]
      resources = sort(values(local.bedrock_direct_arns))
    }
  }

  dynamic "statement" {
    for_each = each.value.bedrock && length(local.bedrock_profiles) > 0 ? [1] : []
    content {
      sid       = "InvokeInferenceProfiles"
      actions   = ["bedrock:InvokeModel"]
      resources = sort([for p in values(local.bedrock_profiles) : p.profile_arn])
    }
  }

  dynamic "statement" {
    for_each = each.value.bedrock ? { for i, id in sort(keys(local.bedrock_profiles)) : i => local.bedrock_profiles[id] } : {}
    content {
      sid       = "InvokeModelThroughProfile${statement.key}"
      actions   = ["bedrock:InvokeModel"]
      resources = statement.value.model_arns
      condition {
        test     = "StringEquals"
        variable = "bedrock:InferenceProfileArn"
        values   = [statement.value.profile_arn]
      }
    }
  }

  dynamic "statement" {
    for_each = each.value.neptune && var.enable_neptune ? [1] : []
    content {
      sid       = "ReadGraph"
      actions   = ["neptune-db:ReadDataViaQuery", "neptune-db:GetQueryStatus"]
      resources = [local.neptune_db_arn]
    }
  }

  # SQS grants per action and per queue ARN, from the QueryJobQueue calls each service makes
  # (modules/storage/.../queue/QueryJobQueue.scala; SqsMessageQueue sends SendMessageBatch, which
  # is authorized as sqs:SendMessage, and DeleteMessageBatch, authorized as sqs:DeleteMessage):
  #   query-api    enqueue -> SendMessage(job queue); verify (readiness, Composition.queryApi) ->
  #                GetQueueAttributes(job queue, job DLQ)
  #   query-worker verify (AwsRuntime.worker) -> GetQueueAttributes(both); receive and ack ->
  #                ReceiveMessage, DeleteMessage(job queue); malformed message -> SendMessage(DLQ)
  #                plus DeleteMessage(job queue); receiveDeadLetters, ackDeadLetter ->
  #                ReceiveMessage, DeleteMessage(DLQ); retries and re-enqueues -> SendMessage(job queue)
  dynamic "statement" {
    for_each = length(each.value.sqs_send) > 0 ? [1] : []
    content {
      sid       = "SendQueryJobMessages"
      actions   = ["sqs:SendMessage"]
      resources = each.value.sqs_send
    }
  }

  dynamic "statement" {
    for_each = length(each.value.sqs_receive) > 0 ? [1] : []
    content {
      sid       = "ReceiveAndDeleteQueryJobMessages"
      actions   = ["sqs:ReceiveMessage", "sqs:DeleteMessage"]
      resources = each.value.sqs_receive
    }
  }

  dynamic "statement" {
    for_each = length(each.value.sqs_attrs) > 0 ? [1] : []
    content {
      sid       = "VerifyQueryJobQueues"
      actions   = ["sqs:GetQueueAttributes"]
      resources = each.value.sqs_attrs
    }
  }

  statement {
    sid       = "UseDataKeyThroughServices"
    actions   = ["kms:Decrypt", "kms:Encrypt", "kms:GenerateDataKey", "kms:DescribeKey"]
    resources = [aws_kms_key.data.arn]
    condition {
      test     = "StringEquals"
      variable = "kms:ViaService"
      values   = local.kms_via_services
    }
  }
}

resource "aws_iam_role_policy" "task" {
  for_each = local.task_role_specs

  name   = "runtime"
  role   = aws_iam_role.task[each.key].id
  policy = data.aws_iam_policy_document.task[each.key].json
}

# ---------------------------------------------------------------------------------------------
# Loader role: the task role of the three pipeline task definitions (compute.tf
# aws_ecs_task_definition.pipeline), which run scholarchain.storage.cli.StorageLoaderMain
# (record-run-manifest, neptune-load, metrics-load, name-index-load, vector-load) and
# scholarchain.rag.cli.RagEmbeddingMain (embed-enqueue, embed-work). Every grant below is one row
# of the entry-point interface tables (Phase 12 agent-report-06 for storage, agent-report-07 for
# rag; Phase 14 agent-report-02 ITEM 5 for record-run-manifest), and nothing else:
#
#   DynamoDB GetItem, conditional PutItem, Query
#     neptune-load, vector-load, embed-*  RunLedger, ArtifactRegistry
#     record-run-manifest                 RunLedger (PutItem attribute_not_exists, consistent
#                                         GetItem; no Query)
#     metrics-load                        ResearcherMetricCache
#     name-index-load                     EntityLinkCache
#     (Query also on these tables' GSIs: the repositories query byStage, byTarget and byRun;
#      modules/storage/.../dynamodb/Repositories.scala.)
#   S3 ListBucket + GetObject (run directories that are read)
#     graph   graph/spark-graph-analytics/run=<id>/   record-run-manifest (3 manifests; ListBucket
#                                                     so a missing key is 404, not 403),
#                                                     neptune-load, metrics-load, name-index-load
#                                                     (institution names), embed-enqueue
#     curated curated/entity-resolution/run=<id>/     name-index-load
#     rag     semantic-context/embedded-units/run=<id>/ vector-load
#   S3 PutObject (If-None-Match) + GetObject/HeadObject on a 412 (HeadObject is authorized as
#   s3:GetObject)
#     graph   graph/neptune-load/run=*/*              neptune-load
#     rag     semantic-context/<index>/run=*/*        vector-load, embed-enqueue (embed-work reads);
#             <index> of both index sets (Phase 15 work order 43: the semantic text documents are
#             model-independent data, and the Voyage run writes its own under the -v2 names)
#     rag     semantic-context/rag-embedding/run=*/run-manifest.json   embed-enqueue
#     reports reports/storage-load/run=*/rejects/*    every command
#   SQS     embedding queue: SendMessage (enqueue), ReceiveMessage, DeleteMessage (work),
#           GetQueueAttributes (both); DLQ: SendMessage (work), GetQueueAttributes (both)
#   S3 Vectors GetIndex, GetVectors, PutVectors on the configured (active) index set
#   Bedrock InvokeModel on the embedding model (embed-work; embedding_provider bedrock only, the
#           Voyage API is reached over HTTPS with the injected key and needs no IAM grant)
#   Neptune StartLoaderJob, GetLoaderJobStatus on the cluster (neptune-load; enable_neptune)
#   KMS     Decrypt, GenerateDataKey (and DescribeKey) on the data key, only through S3, SQS,
#           DynamoDB and S3 Vectors
#
# Removed from the earlier draft because no interface row uses them: s3vectors:QueryVectors,
# s3vectors:DeleteVectors, s3vectors:GetVectorBucket, neptune-db:ReadDataViaQuery, kms:Encrypt,
# and reads of curated/* and graph/* outside the run directories above.
# ---------------------------------------------------------------------------------------------
locals {
  graph_run_prefix = "graph/spark-graph-analytics/run="
  er_run_prefix    = "curated/entity-resolution/run="
  vector_input_dir = "semantic-context/embedded-units/run="

  loader_tables   = ["run-ledger", "artifact-registry", "researcher-metric-cache", "entity-link-cache"]
  loader_semantic = [for n in local.vector_index_name_list : "${aws_s3_bucket.data["rag"].arn}/semantic-context/${n}/run=*/*"]
  loader_rejects  = "${aws_s3_bucket.data["reports"].arn}/reports/storage-load/run=*/rejects/*"
  loader_kms_via  = [for s in ["s3", "sqs", "dynamodb", "s3vectors"] : "${s}.${local.region}.amazonaws.com"]
  loader_list_spec = {
    graph   = local.graph_run_prefix
    curated = local.er_run_prefix
    rag     = local.vector_input_dir
  }
}

resource "aws_iam_role" "loader" {
  name               = "${local.prefix}-loader-task"
  description        = "Pipeline loader and embedding tasks: storage loaders and rag embedding"
  assume_role_policy = data.aws_iam_policy_document.ecs_tasks_trust.json
}

data "aws_iam_policy_document" "loader" {
  statement {
    sid       = "PipelineTables"
    actions   = ["dynamodb:GetItem", "dynamodb:PutItem", "dynamodb:Query"]
    resources = [for t in local.loader_tables : local.table_arns[t]]
  }

  statement {
    sid       = "QueryPipelineTableIndexes"
    actions   = ["dynamodb:Query"]
    resources = [for t in local.loader_tables : "${local.table_arns[t]}/index/*"]
  }

  dynamic "statement" {
    for_each = local.loader_list_spec
    content {
      sid       = "ListRunDirectory${title(statement.key)}"
      actions   = ["s3:ListBucket"]
      resources = [aws_s3_bucket.data[statement.key].arn]
      condition {
        test     = "StringLike"
        variable = "s3:prefix"
        values   = ["${statement.value}*"]
      }
    }
  }

  statement {
    sid     = "ReadRunDirectories"
    actions = ["s3:GetObject"]
    resources = [
      "${aws_s3_bucket.data["graph"].arn}/${local.graph_run_prefix}*/*",
      "${aws_s3_bucket.data["curated"].arn}/${local.er_run_prefix}*/*",
      "${aws_s3_bucket.data["rag"].arn}/${local.vector_input_dir}*/*",
    ]
  }

  statement {
    sid     = "WriteLoadOutputsPutIfAbsent"
    actions = ["s3:PutObject", "s3:GetObject"]
    resources = concat(
      [
        "${aws_s3_bucket.data["graph"].arn}/graph/neptune-load/run=*/*",
        "${aws_s3_bucket.data["rag"].arn}/semantic-context/rag-embedding/run=*/run-manifest.json",
        local.loader_rejects,
      ],
      local.loader_semantic
    )
  }

  statement {
    sid       = "EmbeddingQueue"
    actions   = ["sqs:SendMessage", "sqs:ReceiveMessage", "sqs:DeleteMessage", "sqs:GetQueueAttributes"]
    resources = [aws_sqs_queue.embedding.arn]
  }

  statement {
    sid       = "EmbeddingDeadLetterQueue"
    actions   = ["sqs:SendMessage", "sqs:GetQueueAttributes"]
    resources = [aws_sqs_queue.embedding_dlq.arn]
  }

  statement {
    sid       = "Vectors"
    actions   = ["s3vectors:GetIndex", "s3vectors:GetVectors", "s3vectors:PutVectors"]
    resources = local.vector_index_arn
  }

  dynamic "statement" {
    for_each = length(local.embedding_direct_arns) > 0 ? [1] : []
    content {
      sid       = "InvokeEmbeddingModel"
      actions   = ["bedrock:InvokeModel"]
      resources = local.embedding_direct_arns
    }
  }

  # Only if the embedding model is configured as an inference profile (not the case for Titan
  # Text Embeddings V2, which is on demand): the profile, and its model through the profile.
  dynamic "statement" {
    for_each = local.embedding_profiles
    content {
      sid       = "InvokeEmbeddingProfile"
      actions   = ["bedrock:InvokeModel"]
      resources = [statement.value.profile_arn]
    }
  }

  dynamic "statement" {
    for_each = local.embedding_profiles
    content {
      sid       = "InvokeEmbeddingModelThroughProfile"
      actions   = ["bedrock:InvokeModel"]
      resources = statement.value.model_arns
      condition {
        test     = "StringEquals"
        variable = "bedrock:InferenceProfileArn"
        values   = [statement.value.profile_arn]
      }
    }
  }

  dynamic "statement" {
    for_each = var.enable_neptune ? [1] : []
    content {
      sid       = "NeptuneBulkLoad"
      actions   = ["neptune-db:StartLoaderJob", "neptune-db:GetLoaderJobStatus"]
      resources = [local.neptune_db_arn]
    }
  }

  statement {
    sid       = "UseDataKeyThroughServices"
    actions   = ["kms:Decrypt", "kms:GenerateDataKey", "kms:DescribeKey"]
    resources = [aws_kms_key.data.arn]
    condition {
      test     = "StringEquals"
      variable = "kms:ViaService"
      values   = local.loader_kms_via
    }
  }
}

resource "aws_iam_role_policy" "loader" {
  name   = "loader"
  role   = aws_iam_role.loader.id
  policy = data.aws_iam_policy_document.loader.json
}

# ---------------------------------------------------------------------------------------------
# Neptune bulk-load role: assumed by Neptune (rds.amazonaws.com) for StartLoaderJob. Reads only
# the bulk-load files (S3Layout.neptuneLoadFile: graph/neptune-load/run=<runId>/plan=<hash>/).
# ---------------------------------------------------------------------------------------------
# Trust: rds.amazonaws.com with no aws:SourceAccount/aws:SourceArn condition, exactly as the
# Neptune loader documentation shows it (https://docs.aws.amazon.com/neptune/latest/userguide/
# bulk-load-tutorial-IAM-CreateRole.html). Neptune does not document that the loader's AssumeRole
# carries those keys (the RDS confused-deputy page covers RDS features only:
# https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/cross-service-confused-deputy-prevention.html),
# and a condition on a key the service does not send denies every load (LOAD_FAILED). The role is
# usable only by a cluster it is attached to, and attaching it (AddRoleToDBCluster) requires
# iam:PassRole on this role, which only this account's principals can hold. Revisit if Neptune
# documents the keys.
data "aws_iam_policy_document" "neptune_trust" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["rds.amazonaws.com"]
    }
  }
}

resource "aws_iam_role" "neptune_bulk_load" {
  name               = "${local.prefix}-neptune-bulk-load"
  description        = "Assumed by Neptune to read bulk-load files"
  assume_role_policy = data.aws_iam_policy_document.neptune_trust.json
}

data "aws_iam_policy_document" "neptune_bulk_load" {
  statement {
    sid       = "ListLoadPrefix"
    actions   = ["s3:ListBucket"]
    resources = [aws_s3_bucket.data["graph"].arn]
    condition {
      test     = "StringLike"
      variable = "s3:prefix"
      values   = ["graph/neptune-load/*"]
    }
  }

  statement {
    sid       = "ReadLoadFiles"
    actions   = ["s3:GetObject"]
    resources = ["${aws_s3_bucket.data["graph"].arn}/graph/neptune-load/*"]
  }

  statement {
    sid       = "DecryptLoadFiles"
    actions   = ["kms:Decrypt"]
    resources = [aws_kms_key.data.arn]
    condition {
      test     = "StringEquals"
      variable = "kms:ViaService"
      values   = ["s3.${local.region}.amazonaws.com"]
    }
  }
}

resource "aws_iam_role_policy" "neptune_bulk_load" {
  name   = "bulk-load"
  role   = aws_iam_role.neptune_bulk_load.id
  policy = data.aws_iam_policy_document.neptune_bulk_load.json
}

# ---------------------------------------------------------------------------------------------
# EMR service role: the AWS managed AmazonEMRServicePolicy_v2 (it acts only on resources tagged
# for-use-with-amazon-emr-managed-policies=true, which network.tf sets on the VPC, the app subnets,
# the app route table and the EMR security groups, and which the cluster tags carry for the
# instances and volumes; the VPC tag lets EMR create its emr-service-vpce endpoint for emr-spark-8
# private-subnet clusters), plus PassRole for this stack's instance role and the KMS grants EBS
# encryption needs.
# ---------------------------------------------------------------------------------------------
data "aws_iam_policy_document" "emr_service_trust" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["elasticmapreduce.amazonaws.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [local.account_id]
    }
  }
}

resource "aws_iam_role" "emr_service" {
  name               = "${local.prefix}-emr-service"
  description        = "EMR service role (AmazonEMRServicePolicy_v2)"
  assume_role_policy = data.aws_iam_policy_document.emr_service_trust.json
}

resource "aws_iam_role_policy_attachment" "emr_service_managed" {
  role       = aws_iam_role.emr_service.name
  policy_arn = "arn:${local.partition}:iam::aws:policy/service-role/AmazonEMRServicePolicy_v2"
}

data "aws_iam_policy_document" "emr_service_inline" {
  statement {
    sid       = "PassInstanceRole"
    actions   = ["iam:PassRole"]
    resources = [aws_iam_role.emr_ec2.arn]
    condition {
      test     = "StringEquals"
      variable = "iam:PassedToService"
      values   = ["ec2.amazonaws.com"]
    }
  }

  # EBS root and storage volume encryption (security configuration EnableEbsEncryption) needs the
  # service role as a key user (https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-encryption-enable.html,
  # "Enabling EBS encryption by providing additional permissions for KMS keys"); EMR log
  # encryption needs kms:DescribeKey on this role (emr-plan-debugging.html; observed succeeding in
  # p14-sample-03 as a direct call by the ElasticMapReduceSession, so it stays unconditioned).
  statement {
    sid       = "EbsEncryption"
    actions   = ["kms:Decrypt", "kms:Encrypt", "kms:GenerateDataKeyWithoutPlaintext", "kms:ReEncrypt*", "kms:DescribeKey"]
    resources = [aws_kms_key.data.arn]
  }

  # EC2 creates the KMS grant for each encrypted volume on this role's behalf. Least privilege per
  # the EBS User Guide: "do not allow full access to kms:CreateGrant. Instead, use the
  # kms:GrantIsForAWSResource condition key"
  # (https://docs.aws.amazon.com/ebs/latest/userguide/ebs-encryption-requirements.html).
  # Phase 14 repair 17: split out of EbsEncryption, which allowed kms:CreateGrant unconditioned.
  statement {
    sid       = "EbsEncryptionGrants"
    actions   = ["kms:CreateGrant"]
    resources = [aws_kms_key.data.arn]
    condition {
      test     = "Bool"
      variable = "kms:GrantIsForAWSResource"
      values   = ["true"]
    }
  }
}

resource "aws_iam_role_policy" "emr_service_inline" {
  name   = "scholarchain"
  role   = aws_iam_role.emr_service.id
  policy = data.aws_iam_policy_document.emr_service_inline.json
}

# ---------------------------------------------------------------------------------------------
# EMR instance role: reads inputs and artifacts, writes curated/graph/reports/logs prefixes.
# Output committers need DeleteObject on their own output prefixes (never on raw).
# ---------------------------------------------------------------------------------------------
data "aws_iam_policy_document" "ec2_trust" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["ec2.amazonaws.com"]
    }
  }
}

resource "aws_iam_role" "emr_ec2" {
  name               = "${local.prefix}-emr-ec2"
  description        = "EMR instance role: job data access"
  assume_role_policy = data.aws_iam_policy_document.ec2_trust.json
}

resource "aws_iam_instance_profile" "emr_ec2" {
  name = "${local.prefix}-emr-ec2"
  role = aws_iam_role.emr_ec2.name
}

data "aws_iam_policy_document" "emr_ec2" {
  statement {
    sid       = "ListJobBuckets"
    actions   = ["s3:ListBucket", "s3:GetBucketLocation"]
    resources = [for k in ["raw", "curated", "graph", "reports", "logs", "artifacts"] : aws_s3_bucket.data[k].arn]
  }

  # Raw inputs in the dataset manifest layout (decision D2, raw-layout-v1):
  # <dataset_id>/snapshot_date=YYYY-MM-DD/... for the five manifest dataset IDs (config.tf
  # raw_dataset_ids), and nothing else in the raw bucket.
  statement {
    sid     = "ReadInputsAndArtifacts"
    actions = ["s3:GetObject"]
    resources = concat([for d in local.raw_dataset_ids : "${aws_s3_bucket.data["raw"].arn}/${d}/snapshot_date=*/*"], [
      "${aws_s3_bucket.data["curated"].arn}/curated/*",
      "${aws_s3_bucket.data["graph"].arn}/graph/*",
      "${aws_s3_bucket.data["artifacts"].arn}/emr/*",
      "${aws_s3_bucket.data["artifacts"].arn}/releases/*",
      "${aws_s3_bucket.data["artifacts"].arn}/config/*",
    ])
  }

  statement {
    sid     = "WriteJobOutputs"
    actions = ["s3:PutObject", "s3:DeleteObject", "s3:AbortMultipartUpload", "s3:ListMultipartUploadParts"]
    resources = [
      "${aws_s3_bucket.data["curated"].arn}/curated/*",
      "${aws_s3_bucket.data["graph"].arn}/graph/*",
      "${aws_s3_bucket.data["reports"].arn}/reports/*",
      "${aws_s3_bucket.data["logs"].arn}/logs/emr/*",
    ]
  }

  # Hadoop YARN verification markers (Phase 14 repair 16): scholarchain-stage.sh reads
  # reports/pipeline/hadoop-runs/<runId>.json back when a rerun skips sub-stages as already
  # complete (it writes the marker under WriteJobOutputs above). Read only that key pattern; the
  # instance role reads nothing else in the reports bucket.
  statement {
    sid       = "ReadHadoopYarnVerificationMarkers"
    actions   = ["s3:GetObject"]
    resources = ["${aws_s3_bucket.data["reports"].arn}/reports/pipeline/hadoop-runs/run-*.json"]
  }

  statement {
    sid = "DescribeOwnCluster"
    actions = [
      "elasticmapreduce:DescribeCluster",
      "elasticmapreduce:ListBootstrapActions",
      "elasticmapreduce:ListInstanceGroups",
      "elasticmapreduce:ListInstances",
      "elasticmapreduce:ListSteps",
    ]
    resources = ["arn:${local.partition}:elasticmapreduce:${local.region}:${local.account_id}:cluster/*"]
    condition {
      test     = "StringEquals"
      variable = "aws:ResourceTag/Project"
      values   = [var.project]
    }
  }

  statement {
    sid       = "UseDataKeyThroughS3"
    actions   = ["kms:Decrypt", "kms:Encrypt", "kms:GenerateDataKey", "kms:DescribeKey"]
    resources = [aws_kms_key.data.arn]
    condition {
      test     = "StringEquals"
      variable = "kms:ViaService"
      values   = ["s3.${local.region}.amazonaws.com", "ec2.${local.region}.amazonaws.com"]
    }
  }

  # Local-disk encryption (aws_emr_security_configuration.this, EncryptionKeyProviderType AwsKms):
  # each node calls KMS itself at launch (GenerateDataKey for the LUKS password) and on reboot
  # (Decrypt), with the instance-profile credentials. These are direct calls, not calls through
  # another service, so the kms:ViaService condition above would deny them.
  # Source: https://docs.aws.amazon.com/kms/latest/developerguide/services-emr.html
  # (section "Encrypting data on the storage volumes of cluster nodes").
  # The same statement meets the EMR log-encryption prerequisite "The Amazon EC2 instance profile
  # used for your cluster must have permission to use kms:GenerateDataKey"
  # (https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-plan-debugging.html); the log
  # objects themselves are SSE-KMS uploads under UseDataKeyThroughS3 (Phase 14 repair 17 audit).
  statement {
    sid       = "LocalDiskEncryptionKey"
    actions   = ["kms:GenerateDataKey", "kms:Decrypt"]
    resources = [aws_kms_key.data.arn]
  }
}

resource "aws_iam_role_policy" "emr_ec2" {
  name   = "job-data"
  role   = aws_iam_role.emr_ec2.id
  policy = data.aws_iam_policy_document.emr_ec2.json
}

# ---------------------------------------------------------------------------------------------
# Step Functions role for the bounded pipeline: create, step and terminate EMR clusters that carry
# this project's tag; pass the two EMR roles; read the EMR stage records; run the three pipeline
# ECS task definitions and pass their two roles; manage the managed EventBridge rules of the .sync
# integrations; deliver logs and traces.
# ---------------------------------------------------------------------------------------------
data "aws_iam_policy_document" "states_trust" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["states.amazonaws.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [local.account_id]
    }
    condition {
      test     = "ArnLike"
      variable = "aws:SourceArn"
      values   = [local.state_machine_arns["pipeline"]]
    }
  }
}

resource "aws_iam_role" "pipeline_states" {
  name               = "${local.prefix}-pipeline-states"
  description        = "Step Functions role of the bounded pipeline"
  assume_role_policy = data.aws_iam_policy_document.states_trust.json
}

data "aws_iam_policy_document" "pipeline_states" {
  statement {
    sid       = "CreateTaggedClusters"
    actions   = ["elasticmapreduce:RunJobFlow", "elasticmapreduce:AddTags"]
    resources = ["*"]
    condition {
      test     = "StringEquals"
      variable = "aws:RequestTag/Project"
      values   = [var.project]
    }
  }

  statement {
    sid = "OperateOwnClusters"
    actions = [
      "elasticmapreduce:DescribeCluster",
      "elasticmapreduce:TerminateJobFlows",
      "elasticmapreduce:AddJobFlowSteps",
      "elasticmapreduce:DescribeStep",
      "elasticmapreduce:CancelSteps",
    ]
    resources = ["arn:${local.partition}:elasticmapreduce:${local.region}:${local.account_id}:cluster/*"]
    condition {
      test     = "StringEquals"
      variable = "aws:ResourceTag/Project"
      values   = [var.project]
    }
  }

  # RunJobFlow with ManagedScalingPolicy and AutoTerminationPolicy also authorizes these two
  # actions on the new cluster. Both actions support aws:ResourceTag on the cluster resource
  # (https://docs.aws.amazon.com/service-authorization/latest/reference/list_emr.html), and the
  # cluster carries Project because CreateTaggedClusters only allows a RunJobFlow that sets it.
  statement {
    sid       = "ClusterPoliciesOfOwnClusters"
    actions   = ["elasticmapreduce:PutManagedScalingPolicy", "elasticmapreduce:PutAutoTerminationPolicy"]
    resources = ["arn:${local.partition}:elasticmapreduce:${local.region}:${local.account_id}:cluster/*"]
    condition {
      test     = "StringEquals"
      variable = "aws:ResourceTag/Project"
      values   = [var.project]
    }
  }

  # Hedge for the implicit authorization during RunJobFlow (UNVERIFIED whether the new cluster's
  # tags are already in the aws:ResourceTag context then): the same two actions are also allowed
  # when the request carries Project = var.project, which RunJobFlow's Tags do. Statements are
  # ORed, and a direct PutManagedScalingPolicy or PutAutoTerminationPolicy call has no Tags
  # parameter, so aws:RequestTag/Project is absent and StringEquals cannot match: outside a
  # RunJobFlow that tags the new cluster for this project, this statement grants nothing.
  statement {
    sid       = "ClusterPoliciesOfTaggedRunJobFlow"
    actions   = ["elasticmapreduce:PutManagedScalingPolicy", "elasticmapreduce:PutAutoTerminationPolicy"]
    resources = ["arn:${local.partition}:elasticmapreduce:${local.region}:${local.account_id}:cluster/*"]
    condition {
      test     = "StringEquals"
      variable = "aws:RequestTag/Project"
      values   = [var.project]
    }
  }

  # Each role may be passed only to the service that uses it, as in AmazonEMRFullAccessPolicy_v2
  # (https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-iam-roles.html#emr-iam-roles-passrole).
  statement {
    sid       = "PassEmrServiceRole"
    actions   = ["iam:PassRole"]
    resources = [aws_iam_role.emr_service.arn]
    condition {
      test     = "StringLike"
      variable = "iam:PassedToService"
      values   = ["elasticmapreduce.amazonaws.com*"]
    }
  }

  statement {
    sid       = "PassEmrInstanceRole"
    actions   = ["iam:PassRole"]
    resources = [aws_iam_role.emr_ec2.arn]
    condition {
      test     = "StringLike"
      variable = "iam:PassedToService"
      values   = ["ec2.amazonaws.com*"]
    }
  }

  statement {
    sid       = "EmrCleanupServiceLinkedRole"
    actions   = ["iam:CreateServiceLinkedRole"]
    resources = ["arn:${local.partition}:iam::${local.account_id}:role/aws-service-role/elasticmapreduce.amazonaws.com*/AWSServiceRoleForEMRCleanup*"]
    condition {
      test     = "StringLike"
      variable = "iam:AWSServiceName"
      values   = ["elasticmapreduce.amazonaws.com*"]
    }
  }

  statement {
    sid     = "SyncIntegrationRules"
    actions = ["events:PutTargets", "events:PutRule", "events:DescribeRule"]
    resources = [
      "arn:${local.partition}:events:${local.region}:${local.account_id}:rule/StepFunctionsGetEventsForEMRRunJobFlowRule",
      "arn:${local.partition}:events:${local.region}:${local.account_id}:rule/StepFunctionsGetEventsForEMRAddJobFlowStepsRule",
      "arn:${local.partition}:events:${local.region}:${local.account_id}:rule/StepFunctionsGetEventsForEMRTerminateJobFlowsRule",
      "arn:${local.partition}:events:${local.region}:${local.account_id}:rule/StepFunctionsGetEventsForECSTaskRule",
    ]
  }

  # Loader and embedding stages (decision D5): ecs:runTask.sync of the three pipeline task
  # definitions in this cluster only, as the Step Functions ECS integration requires
  # (https://docs.aws.amazon.com/step-functions/latest/dg/connect-ecs.html): RunTask on the task
  # definition revisions; StopTask (Step Functions' cancel of an aborted .sync task) and
  # DescribeTasks on tasks of this cluster; TagResource for the tags RunTask propagates from the
  # task definition (tag-on-create authorization, RunTask only); PassRole for the two roles the
  # task definitions name, to ECS tasks only.
  statement {
    sid       = "RunPipelineTasks"
    actions   = ["ecs:RunTask"]
    resources = [for t in aws_ecs_task_definition.pipeline : "${t.arn_without_revision}:*"]
    condition {
      test     = "ArnEquals"
      variable = "ecs:cluster"
      values   = [aws_ecs_cluster.main.arn]
    }
  }

  statement {
    sid       = "ObserveAndStopPipelineTasks"
    actions   = ["ecs:StopTask", "ecs:DescribeTasks"]
    resources = ["arn:${local.partition}:ecs:${local.region}:${local.account_id}:task/${aws_ecs_cluster.main.name}/*"]
    condition {
      test     = "ArnEquals"
      variable = "ecs:cluster"
      values   = [aws_ecs_cluster.main.arn]
    }
  }

  statement {
    sid       = "TagPipelineTasksOnRun"
    actions   = ["ecs:TagResource"]
    resources = ["arn:${local.partition}:ecs:${local.region}:${local.account_id}:task/${aws_ecs_cluster.main.name}/*"]
    condition {
      test     = "StringEquals"
      variable = "ecs:CreateAction"
      values   = ["RunTask"]
    }
  }

  statement {
    sid       = "PassPipelineTaskRoles"
    actions   = ["iam:PassRole"]
    resources = [aws_iam_role.loader.arn, aws_iam_role.ecs_execution.arn]
    condition {
      test     = "StringEquals"
      variable = "iam:PassedToService"
      values   = ["ecs-tasks.amazonaws.com"]
    }
  }

  # The EMR stage records (scholarchain-stage.sh) carry the entity-resolution and Spark run IDs
  # and run directories that the loader stages need; the state machine reads them with
  # aws-sdk:s3:getObject after the cluster is terminated.
  statement {
    sid       = "ReadStageRecords"
    actions   = ["s3:GetObject"]
    resources = ["${aws_s3_bucket.data["reports"].arn}/reports/pipeline/*"]
  }

  statement {
    sid       = "DecryptStageRecords"
    actions   = ["kms:Decrypt"]
    resources = [aws_kms_key.data.arn]
    condition {
      test     = "StringEquals"
      variable = "kms:ViaService"
      values   = ["s3.${local.region}.amazonaws.com"]
    }
  }

  # Neptune load-only mode (Phase 15 work order 66, Task A; workflow.tf NeptuneLoadOnlyReadLock;
  # only with enable_neptune): one consistent GetItem of the storage NeptuneLoader's graph lock
  # item, so the state machine itself refuses to run neptune-load for a graph run that does not
  # already hold the cluster. dynamodb:LeadingKeys limits the read to that one partition key, the
  # same scope the pipeline-operator role has for its pre-run check; no other table, key or action.
  dynamic "statement" {
    for_each = var.enable_neptune ? [1] : []
    content {
      sid       = "ReadNeptuneGraphLockForLoadOnly"
      actions   = ["dynamodb:GetItem"]
      resources = [aws_dynamodb_table.this["artifact-registry"].arn]
      condition {
        test     = "ForAllValues:StringEquals"
        variable = "dynamodb:LeadingKeys"
        values   = [local.neptune_lock_artifact]
      }
    }
  }

  # The table is encrypted with the data key (dynamodb.tf); DynamoDB decrypts the table key on
  # behalf of the caller. Decrypt only, only through DynamoDB (a kms:ViaService naming DynamoDB,
  # never Step Functions, so the state machine KMS guard's grant rule accepts it).
  dynamic "statement" {
    for_each = var.enable_neptune ? [1] : []
    content {
      sid       = "DecryptGraphLockReadThroughDynamoDB"
      actions   = ["kms:Decrypt"]
      resources = [aws_kms_key.data.arn]
      condition {
        test     = "StringEquals"
        variable = "kms:ViaService"
        values   = ["dynamodb.${local.region}.amazonaws.com"]
      }
    }
  }

  statement {
    sid = "LogDelivery"
    actions = [
      "logs:CreateLogDelivery",
      "logs:GetLogDelivery",
      "logs:UpdateLogDelivery",
      "logs:DeleteLogDelivery",
      "logs:ListLogDeliveries",
      "logs:PutResourcePolicy",
      "logs:DescribeResourcePolicies",
      "logs:DescribeLogGroups",
    ]
    resources = ["*"]
  }

  statement {
    sid       = "Tracing"
    actions   = ["xray:PutTraceSegments", "xray:PutTelemetryRecords", "xray:GetSamplingRules", "xray:GetSamplingTargets"]
    resources = ["*"]
  }

  # The state machine is encrypted with the data key (workflow.tf encryption_configuration). To
  # start and run an execution of a Standard workflow, Step Functions calls kms:GenerateDataKey and
  # kms:Decrypt with THIS role's credentials, directly and not through a forward access session,
  # so a kms:ViaService condition never matches here (it "only applies for Forward access
  # sessions"); Step Functions warns that ViaService on an execution role "can prevent a new
  # execution from starting" (Phase 14 repair 12: StartExecution of p14-sample-01 failed with
  # KmsAccessDeniedException). The documented scope is the encryption context Step Functions sends,
  # aws:states:stateMachineArn = this state machine's ARN (observed in CloudTrail for both state
  # machines). The ARN is built in locals.tf, not read from the resource (no dependency on it).
  # https://docs.aws.amazon.com/step-functions/latest/dg/encryption-at-rest.html
  # https://docs.aws.amazon.com/kms/latest/developerguide/conditions-kms.html
  statement {
    sid       = "StateMachineEncryption"
    actions   = ["kms:Decrypt", "kms:GenerateDataKey"]
    resources = [aws_kms_key.data.arn]
    condition {
      test     = "StringEquals"
      variable = "kms:EncryptionContext:aws:states:stateMachineArn"
      values   = [local.state_machine_arns["pipeline"]]
    }
  }

  # Log delivery of the encrypted execution history (Phase 14 repair 14). In pipeline run
  # p14-sample-02 this role's kms:GenerateDataKey was denied 9 times by states.amazonaws.com
  # while every call with the aws:states:stateMachineArn context succeeded, and the vended log
  # group received 1 of the execution's history events. Documented execution-role statement for an
  # encrypted state machine with CloudWatch Logs integration: kms:GenerateDataKey with
  # kms:EncryptionContext:SourceArn = this account's CloudWatch Logs ARNs (StringLike; see
  # local.state_machine_log_source_arn_pattern). The key policy's StepFunctionsLogDelivery
  # statement (foundation.tf) lets delivery.logs.amazonaws.com decrypt it.
  # https://docs.aws.amazon.com/step-functions/latest/dg/encryption-at-rest.html
  statement {
    sid       = "StateMachineLogDeliveryEncryption"
    actions   = ["kms:GenerateDataKey"]
    resources = [aws_kms_key.data.arn]
    condition {
      test     = "StringLike"
      variable = "kms:EncryptionContext:SourceArn"
      values   = [local.state_machine_log_source_arn_pattern]
    }
  }

  # EMR log encryption with the data key (Phase 14 repairs 17 and 18). CreateCluster sets
  # LogEncryptionKmsKeyId = the data key (workflow.tf local.emr_states). In pipeline run
  # p14-sample-03, EMR called kms:GenerateDataKey on the data key with THIS role's credentials
  # (CloudTrail 2026-11-17T04:32:01Z: userIdentity assumed-role/<prefix>-pipeline-states, invokedBy
  # elasticmapreduce.amazonaws.com, AccessDenied "no identity-based policy allows"), and terminated
  # the cluster 6 s after RunJobFlow with "Missing Permission to KMS KEY". The EMR Management Guide
  # states that "The User IAM Role must have permission to use kms:GenerateDataKey and kms:Decrypt"
  # and gives the statement with two conditions: kms:ViaService =
  # elasticmapreduce.<region>.amazonaws.com and kms:EncryptionContext:aws:elasticmapreduce:clusterId
  # like j-* (https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-plan-debugging.html,
  # "To encrypt log files stored in Amazon S3 with an AWS KMS customer managed key").
  # What CloudTrail shows (orchestrator's read-only LookupEvents, GenerateDataKey,
  # 2026-11-17T04:31:50Z-04:32:10Z): the denied 04:32:01Z event has NO requestParameters field at
  # all, while every successful event in that window has requestParameters with an
  # encryptionContext. The run report's "encryptionContext: none" transcribed the missing field. So
  # the encryption context EMR sends is UNKNOWN (repair 18, code review of repair 17).
  # Conditions (repair 18):
  #   kms:ViaService = EMR in this Region, StringEquals, MANDATORY. kms:ViaService "only applies for
  #   Forward access sessions" (https://docs.aws.amazon.com/kms/latest/developerguide/conditions-kms.html),
  #   and the denied call was one (assumed-role credentials, invokedBy elasticmapreduce), so the key
  #   is present on exactly the calls this statement is for. Only EMR, acting on a request this role
  #   made to EMR, can use the statement; the role cannot call KMS with it directly.
  #   kms:EncryptionContext:aws:elasticmapreduce:clusterId like j-*, StringLikeIfExists. Checked
  #   when EMR sends the context, not required. Trade-off: if EMR omits the context, EMR may
  #   generate or decrypt data keys under any context for this role; it is still limited to EMR in
  #   this Region, to these two actions and to the data key.
  statement {
    sid       = "EmrLogEncryptionThroughEmr"
    actions   = ["kms:GenerateDataKey", "kms:Decrypt"]
    resources = [aws_kms_key.data.arn]
    condition {
      test     = "StringEquals"
      variable = "kms:ViaService"
      values   = ["elasticmapreduce.${local.region}.amazonaws.com"]
    }
    condition {
      test     = "StringLikeIfExists"
      variable = "kms:EncryptionContext:aws:elasticmapreduce:clusterId"
      values   = ["j-*"]
    }
  }
}

resource "aws_iam_role_policy" "pipeline_states" {
  name   = "pipeline"
  role   = aws_iam_role.pipeline_states.id
  policy = data.aws_iam_policy_document.pipeline_states.json
}

# ---------------------------------------------------------------------------------------------
# Deployment execution, separate from runtime:
#   release-deployer : push the services image (immutable SHA tags), upload job artifacts and
#                      configuration, read ECS state, and start the service-rollback state machine
#                      that returns services to a recorded task definition revision (deploy and
#                      rollback scripts). It cannot call ecs:UpdateService itself.
#   pipeline-operator: start, observe and stop bounded pipeline executions
#                      (scripts/run-bounded-pipeline.sh); with enable_neptune, also read the one
#                      Neptune graph-lock item before a run that opts in to the Neptune load.
# Neither can change IAM, networking, data stores or Terraform state.
# ---------------------------------------------------------------------------------------------
locals {
  deployer_principals = length(var.deployer_principal_arns) > 0 ? var.deployer_principal_arns : ["arn:${local.partition}:iam::${local.account_id}:root"]
}

data "aws_iam_policy_document" "deployer_trust" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "AWS"
      identifiers = local.deployer_principals
    }
    condition {
      test     = "Bool"
      variable = "aws:MultiFactorAuthPresent"
      values   = ["true"]
    }
  }
}

resource "aws_iam_role" "release_deployer" {
  name                 = "${local.prefix}-release-deployer"
  description          = "Deployment execution: image push, artifact upload, ECS rollout and rollback"
  assume_role_policy   = data.aws_iam_policy_document.deployer_trust.json
  max_session_duration = 3600
}

data "aws_iam_policy_document" "release_deployer" {
  statement {
    sid       = "EcrAuthorization"
    actions   = ["ecr:GetAuthorizationToken"]
    resources = ["*"]
  }

  statement {
    sid = "PushServicesImage"
    actions = [
      "ecr:BatchCheckLayerAvailability",
      "ecr:InitiateLayerUpload",
      "ecr:UploadLayerPart",
      "ecr:CompleteLayerUpload",
      "ecr:PutImage",
      "ecr:BatchGetImage",
      "ecr:DescribeImages",
      "ecr:DescribeImageScanFindings",
    ]
    resources = [aws_ecr_repository.services.arn]
  }

  # Job jars only. The deployment configuration object (config/<env>/<sha256>/) is written by
  # Terraform under the human-approved apply principal (config.tf), never by a script role.
  statement {
    sid       = "UploadReleaseArtifacts"
    actions   = ["s3:PutObject", "s3:GetObject"]
    resources = ["${aws_s3_bucket.data["artifacts"].arn}/releases/*"]
  }

  statement {
    sid       = "ListArtifacts"
    actions   = ["s3:ListBucket"]
    resources = [aws_s3_bucket.data["artifacts"].arn]
  }

  statement {
    sid       = "ReadEcs"
    actions   = ["ecs:DescribeServices", "ecs:DescribeTasks", "ecs:ListTasks", "ecs:DescribeClusters"]
    resources = ["*"]
    condition {
      test     = "ArnEquals"
      variable = "ecs:cluster"
      values   = [aws_ecs_cluster.main.arn]
    }
  }

  statement {
    sid       = "ReadTaskDefinitions"
    actions   = ["ecs:DescribeTaskDefinition", "ecs:ListTaskDefinitions"]
    resources = ["*"]
  }

  # No ecs:UpdateService here: UpdateService has no condition key for desiredCount
  # (https://docs.aws.amazon.com/service-authorization/latest/reference/list_ecs.html), so a direct
  # grant could scale a service beyond max_tasks_per_service. Rollback goes through the
  # service-rollback state machine (workflow.tf), whose only task passes Cluster, Service and
  # TaskDefinition to UpdateService and nothing else; desired counts stay what Terraform set.
  statement {
    sid       = "StartServiceRollback"
    actions   = ["states:StartExecution", "states:DescribeStateMachine"]
    resources = [aws_sfn_state_machine.service_rollback.arn]
  }

  statement {
    sid       = "ObserveServiceRollback"
    actions   = ["states:DescribeExecution", "states:GetExecutionHistory"]
    resources = ["arn:${local.partition}:states:${local.region}:${local.account_id}:execution:${aws_sfn_state_machine.service_rollback.name}:*"]
  }

  statement {
    sid       = "UseDataKeyThroughS3EcrAndStates"
    actions   = ["kms:Decrypt", "kms:GenerateDataKey", "kms:DescribeKey"]
    resources = [aws_kms_key.data.arn]
    condition {
      test     = "StringEquals"
      variable = "kms:ViaService"
      values   = ["s3.${local.region}.amazonaws.com", "ecr.${local.region}.amazonaws.com", "states.${local.region}.amazonaws.com"]
    }
  }
}

resource "aws_iam_role_policy" "release_deployer" {
  name   = "release"
  role   = aws_iam_role.release_deployer.id
  policy = data.aws_iam_policy_document.release_deployer.json
}

resource "aws_iam_role" "pipeline_operator" {
  name                 = "${local.prefix}-pipeline-operator"
  description          = "Starts and observes bounded pipeline executions"
  assume_role_policy   = data.aws_iam_policy_document.deployer_trust.json
  max_session_duration = 3600
}

data "aws_iam_policy_document" "pipeline_operator" {
  statement {
    sid       = "RunPipeline"
    actions   = ["states:StartExecution", "states:DescribeStateMachine", "states:ListExecutions"]
    resources = [aws_sfn_state_machine.pipeline.arn]
  }

  statement {
    sid       = "ObserveExecutions"
    actions   = ["states:DescribeExecution", "states:GetExecutionHistory", "states:StopExecution"]
    resources = ["arn:${local.partition}:states:${local.region}:${local.account_id}:execution:${aws_sfn_state_machine.pipeline.name}:*"]
  }

  # Job jars only (releases/<sha>/); the configuration is the Terraform-managed object (config.tf).
  statement {
    sid       = "UploadRunInputs"
    actions   = ["s3:PutObject", "s3:GetObject"]
    resources = ["${aws_s3_bucket.data["artifacts"].arn}/releases/*"]
  }

  statement {
    sid       = "ReadRunOutputs"
    actions   = ["s3:GetObject"]
    resources = ["${aws_s3_bucket.data["reports"].arn}/reports/*", "${aws_s3_bucket.data["logs"].arn}/logs/emr/*"]
  }

  statement {
    sid       = "ListRunBuckets"
    actions   = ["s3:ListBucket"]
    resources = [aws_s3_bucket.data["artifacts"].arn, aws_s3_bucket.data["reports"].arn, aws_s3_bucket.data["logs"].arn]
  }

  statement {
    sid       = "ObserveClusters"
    actions   = ["elasticmapreduce:DescribeCluster", "elasticmapreduce:ListSteps", "elasticmapreduce:DescribeStep"]
    resources = ["arn:${local.partition}:elasticmapreduce:${local.region}:${local.account_id}:cluster/*"]
    condition {
      test     = "StringEquals"
      variable = "aws:ResourceTag/Project"
      values   = [var.project]
    }
  }

  statement {
    sid       = "UseDataKeyThroughS3AndStates"
    actions   = ["kms:Decrypt", "kms:GenerateDataKey", "kms:DescribeKey"]
    resources = [aws_kms_key.data.arn]
    condition {
      test     = "StringEquals"
      variable = "kms:ViaService"
      values   = ["s3.${local.region}.amazonaws.com", "states.${local.region}.amazonaws.com"]
    }
  }

  # Pre-run Neptune graph-lock check (review-report-05 F1; only with enable_neptune): one
  # consistent GetItem of the storage NeptuneLoader's lock item (neptune-graph/<cluster>, CURRENT)
  # in ArtifactRegistry, where <cluster> is the first DNS label of the writer endpoint, i.e. the
  # cluster identifier (LoaderCommands.scala NeptuneLoadCommand.clusterKey). dynamodb:LeadingKeys
  # limits the read to that one partition key; no other table, key or action.
  dynamic "statement" {
    for_each = var.enable_neptune ? [1] : []
    content {
      sid       = "ReadNeptuneGraphLock"
      actions   = ["dynamodb:GetItem"]
      resources = [aws_dynamodb_table.this["artifact-registry"].arn]
      condition {
        test     = "ForAllValues:StringEquals"
        variable = "dynamodb:LeadingKeys"
        values   = [local.neptune_lock_artifact]
      }
    }
  }

  # The table is encrypted with the data key (dynamodb.tf); DynamoDB decrypts the table key on
  # behalf of the caller (https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/
  # encryption.usagenotes.html). Decrypt only, only through DynamoDB.
  dynamic "statement" {
    for_each = var.enable_neptune ? [1] : []
    content {
      sid       = "DecryptGraphLockReadThroughDynamoDB"
      actions   = ["kms:Decrypt"]
      resources = [aws_kms_key.data.arn]
      condition {
        test     = "StringEquals"
        variable = "kms:ViaService"
        values   = ["dynamodb.${local.region}.amazonaws.com"]
      }
    }
  }
}

resource "aws_iam_role_policy" "pipeline_operator" {
  name   = "pipeline"
  role   = aws_iam_role.pipeline_operator.id
  policy = data.aws_iam_policy_document.pipeline_operator.json
}

# ---------------------------------------------------------------------------------------------
# Experiment operator (Phase 15 work order 02, G1): the principal scripts/run-experiment.sh runs
# under. Read-only, and exactly the calls the runner and scripts/lib/metrics.sh make:
#   A, B, C  stepfunctions DescribeExecution, GetExecutionHistory (pipeline executions; the state
#            machine is encrypted with the data key, so kms:Decrypt through Step Functions with
#            the documented encryption context aws:states:stateMachineArn = the pipeline state
#            machine, https://docs.aws.amazon.com/step-functions/latest/dg/encryption-at-rest.html);
#            emr ListClusters, ListSteps, ListInstances, GetManagedScalingPolicy, and the three
#            actions of the AWS CLI's composite describe-cluster command: DescribeCluster,
#            ListInstanceGroups and ListBootstrapActions (awscli customizations/emr
#            describecluster.py calls all three and fails when any is denied; a fleet cluster
#            would call ListInstanceFleets instead of ListInstanceGroups, but the pipeline creates
#            instance-group clusters only, workflow.tf Instances.InstanceGroups, so it is not
#            granted; Phase 15 review-report-32 finding 2; clusters tagged Project = this
#            project; the recorded CLI-to-action map is
#            scripts/tests/fixtures/experiment-cli-operations.txt); s3 GetObject of the
#            Hadoop pipeline report (curated/hadoop/run=*/.../reports/pipeline-report.json; the
#            run directories come from the committed run manifest's stage records), the Spark run report
#            (graph/spark-graph-analytics/run=*/reports/spark-run-report.json) and the EMR logs
#            (logs/emr/*, ListBucket on that prefix) for the job counters, with kms:Decrypt
#            through S3 only
#   D, F     sqs GetQueueAttributes (the four stack queues); ecs DescribeServices (this cluster)
#   D        servicequotas GetServiceQuota on the Bedrock quotas in experiment_bedrock_quota_codes
#   all      cloudwatch GetMetricData (no resource-level permissions exist for it)
# No write, no data-plane secret read, no DynamoDB, no Neptune, no Bedrock. sts:GetCallerIdentity
# needs no permission. Assumed with MFA by a deployer principal, like the other operator roles
# (MANUAL ACTION: an AWS CLI profile with role_arn = output experiment_operator_role_arn and
# duration_seconds = 7200).
# Session length (Phase 15 repair 01, reviewer risk R-a): 7200 s, so a run of up to
# maxDurationMinutes 100 (the schema bound in scripts/lib/experiment.sh) plus its gates, final
# CloudWatch export and record fits in one MFA session; the runner cannot refresh an MFA session
# without a prompt. A read-only role, so the longer session adds no write capability. Role
# chaining caps any session at one hour whatever this value
# (https://docs.aws.amazon.com/IAM/latest/UserGuide/id_roles_use_switch-role-console.html), so the
# full 2 hours need a source profile with an IAM user's credentials and mfa_serial; an IAM Identity
# Center (SSO) or other assumed-role source is role chaining and gets 1 hour, which still covers
# every manifest of up to 45 minutes when the session is fresh (infra/terraform/README.md
# "Experiment-operator session").
# ---------------------------------------------------------------------------------------------
locals {
  experiment_operator_session_seconds = 7200
}

resource "aws_iam_role" "experiment_operator" {
  name                 = "${local.prefix}-experiment-operator"
  description          = "Read-only collection for scripts/run-experiment.sh"
  assume_role_policy   = data.aws_iam_policy_document.deployer_trust.json
  max_session_duration = local.experiment_operator_session_seconds
}

data "aws_iam_policy_document" "experiment_operator" {
  statement {
    sid       = "ReadPipelineExecutions"
    actions   = ["states:DescribeExecution", "states:GetExecutionHistory"]
    resources = ["arn:${local.partition}:states:${local.region}:${local.account_id}:execution:${local.state_machine_names.pipeline}:*"]
  }

  statement {
    sid       = "DecryptExecutionDataThroughStepFunctions"
    actions   = ["kms:Decrypt"]
    resources = [aws_kms_key.data.arn]
    condition {
      test     = "StringEquals"
      variable = "kms:ViaService"
      values   = ["states.${local.region}.amazonaws.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "kms:EncryptionContext:aws:states:stateMachineArn"
      values   = [local.state_machine_arns.pipeline]
    }
  }

  # ListClusters has no resource-level permission (resource "*" only).
  statement {
    sid       = "ListEmrClusters"
    actions   = ["elasticmapreduce:ListClusters"]
    resources = ["*"]
  }

  statement {
    sid = "ReadProjectEmrClusters"
    actions = [
      "elasticmapreduce:DescribeCluster",
      "elasticmapreduce:ListBootstrapActions",
      "elasticmapreduce:ListSteps",
      "elasticmapreduce:ListInstanceGroups",
      "elasticmapreduce:ListInstances",
      "elasticmapreduce:GetManagedScalingPolicy",
    ]
    resources = ["arn:${local.partition}:elasticmapreduce:${local.region}:${local.account_id}:cluster/*"]
    condition {
      test     = "StringEquals"
      variable = "aws:ResourceTag/Project"
      values   = [var.project]
    }
  }

  statement {
    sid     = "ReadRunReports"
    actions = ["s3:GetObject"]
    resources = [
      "${aws_s3_bucket.data["curated"].arn}/curated/hadoop/run=*/reports/pipeline-report.json",
      "${aws_s3_bucket.data["graph"].arn}/${local.graph_run_prefix}*/reports/spark-run-report.json",
      "${aws_s3_bucket.data["logs"].arn}/logs/emr/*",
    ]
  }

  statement {
    sid       = "ListEmrLogs"
    actions   = ["s3:ListBucket"]
    resources = [aws_s3_bucket.data["logs"].arn]
    condition {
      test     = "StringLike"
      variable = "s3:prefix"
      values   = ["logs/emr/*"]
    }
  }

  statement {
    sid       = "DecryptRunReportsThroughS3"
    actions   = ["kms:Decrypt"]
    resources = [aws_kms_key.data.arn]
    condition {
      test     = "StringEquals"
      variable = "kms:ViaService"
      values   = ["s3.${local.region}.amazonaws.com"]
    }
  }

  statement {
    sid       = "ReadQueueDepth"
    actions   = ["sqs:GetQueueAttributes"]
    resources = [for q in values(local.all_queues) : q.arn]
  }

  statement {
    sid       = "ReadServices"
    actions   = ["ecs:DescribeServices"]
    resources = ["arn:${local.partition}:ecs:${local.region}:${local.account_id}:service/${aws_ecs_cluster.main.name}/*"]
    condition {
      test     = "ArnEquals"
      variable = "ecs:cluster"
      values   = [aws_ecs_cluster.main.arn]
    }
  }

  # GetMetricData supports no resource-level permission (resource "*" only).
  statement {
    sid       = "ReadMetrics"
    actions   = ["cloudwatch:GetMetricData"]
    resources = ["*"]
  }

  # D (Phase 15 repair 01): the applied Bedrock quotas of the synthesis model, read-only and
  # limited to the listed quota resources (Service Quotas resource type "quota",
  # https://docs.aws.amazon.com/service-authorization/latest/reference/list_service-quotas.html).
  dynamic "statement" {
    for_each = length(var.experiment_bedrock_quota_codes) > 0 ? [1] : []
    content {
      sid       = "ReadModelQuotas"
      actions   = ["servicequotas:GetServiceQuota"]
      resources = [for c in var.experiment_bedrock_quota_codes : "arn:${local.partition}:servicequotas:${local.region}:${local.account_id}:bedrock/${c}"]
    }
  }
}

resource "aws_iam_role_policy" "experiment_operator" {
  name   = "experiment"
  role   = aws_iam_role.experiment_operator.id
  policy = data.aws_iam_policy_document.experiment_operator.json
}

# ---------------------------------------------------------------------------------------------
# Service-rollback state machine role (workflow.tf aws_sfn_state_machine.service_rollback). It may
# call UpdateService on each of this cluster's services only with a task definition of that
# service's own family (repair 33). UpdateService supports the ecs:cluster and ecs:task-definition condition keys,
# and the task-definition key is always present because the state machine always sends
# TaskDefinition. The definition passes no DesiredCount, network or capacity setting, so a
# rollback cannot change capacity. It may pass exactly the roles the service task definitions
# name (the execution role and the six service task roles) to ECS tasks (repair 32).
# ---------------------------------------------------------------------------------------------
data "aws_iam_policy_document" "service_rollback_trust" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["states.amazonaws.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [local.account_id]
    }
    condition {
      test     = "ArnLike"
      variable = "aws:SourceArn"
      values   = [local.state_machine_arns["service_rollback"]]
    }
  }
}

resource "aws_iam_role" "service_rollback_states" {
  name               = "${local.prefix}-service-rollback-states"
  description        = "Step Functions role of the service-rollback state machine"
  assume_role_policy = data.aws_iam_policy_document.service_rollback_trust.json
}

data "aws_iam_policy_document" "service_rollback_states" {
  # Phase 14 repair 33 (review 35): one UpdateService statement per service, binding that
  # service's ARN to that service's task definition family only. With PassServiceTaskRoles below
  # the role may pass every service task role, so a single statement over service/<cluster>/*
  # with family <prefix>-*:* would let one service be switched to another service's task
  # definition (query-worker running query-api code under query-api's task role). The service
  # name is the local.services key (compute.tf aws_ecs_service.service: name = each.key) and the
  # family is that service's task definition family (compute.tf aws_ecs_task_definition.service:
  # family = "<prefix>-<service>"). The ecs:cluster condition is kept. scripts/rollback.sh refuses
  # the same mismatch before it starts any execution (scripts/lib/rollback-target.sh). Guarded by
  # infra/terraform/tests/service_rollback_passrole.tftest.hcl (assertions "passrole update").
  dynamic "statement" {
    for_each = sort(keys(local.services))
    content {
      sid       = "UpdateService${join("", [for p in split("-", statement.value) : title(p)])}"
      actions   = ["ecs:UpdateService"]
      resources = ["arn:${local.partition}:ecs:${local.region}:${local.account_id}:service/${aws_ecs_cluster.main.name}/${statement.value}"]
      condition {
        test     = "ArnEquals"
        variable = "ecs:cluster"
        values   = [aws_ecs_cluster.main.arn]
      }
      condition {
        test     = "ArnLike"
        variable = "ecs:task-definition"
        values   = ["arn:${local.partition}:ecs:${local.region}:${local.account_id}:task-definition/${aws_ecs_task_definition.service[statement.value].family}:*"]
      }
    }
  }

  # Phase 14 repair 32. UpdateService to a task definition that names an execution role and a task
  # role requires the caller to hold iam:PassRole on both roles: deploy 3's automatic rollback
  # (execution rollback-query-api-20261119T014347Z) failed with "is not authorized to perform:
  # iam:PassRole on resource: ...role/<prefix>-ecs-execution". Every service task definition
  # (compute.tf aws_ecs_task_definition.service) names the shared execution role and its own task
  # role (aws_iam_role.task[<service>]), so the resources are exactly those seven roles, passed
  # only to ECS tasks, the condition AmazonECS_FullAccess uses for task roles
  # (https://docs.aws.amazon.com/aws-managed-policy/latest/reference/AmazonECS_FullAccess.html,
  # TasksPassRolePolicy; https://docs.aws.amazon.com/codepipeline/latest/userguide/
  # action-reference-ECS.html, IamPassRolePermissions). The loader role of the pipeline task
  # definitions is deliberately absent: the rollback only returns services to service revisions.
  # Guarded by infra/terraform/tests/service_rollback_passrole.tftest.hcl.
  statement {
    sid       = "PassServiceTaskRoles"
    actions   = ["iam:PassRole"]
    resources = concat([aws_iam_role.ecs_execution.arn], [for k in sort(keys(local.services)) : aws_iam_role.task[k].arn])
    condition {
      test     = "StringEquals"
      variable = "iam:PassedToService"
      values   = ["ecs-tasks.amazonaws.com"]
    }
  }

  statement {
    sid = "LogDelivery"
    actions = [
      "logs:CreateLogDelivery",
      "logs:GetLogDelivery",
      "logs:UpdateLogDelivery",
      "logs:DeleteLogDelivery",
      "logs:ListLogDeliveries",
      "logs:PutResourcePolicy",
      "logs:DescribeResourcePolicies",
      "logs:DescribeLogGroups",
    ]
    resources = ["*"]
  }

  statement {
    sid       = "Tracing"
    actions   = ["xray:PutTraceSegments", "xray:PutTelemetryRecords", "xray:GetSamplingRules", "xray:GetSamplingTargets"]
    resources = ["*"]
  }

  # Execution-role use of the state machine's key, scoped by the Step Functions encryption context
  # to this state machine only; never kms:ViaService (see StateMachineEncryption in pipeline_states
  # above, Phase 14 repair 12).
  statement {
    sid       = "StateMachineEncryption"
    actions   = ["kms:Decrypt", "kms:GenerateDataKey"]
    resources = [aws_kms_key.data.arn]
    condition {
      test     = "StringEquals"
      variable = "kms:EncryptionContext:aws:states:stateMachineArn"
      values   = [local.state_machine_arns["service_rollback"]]
    }
  }

  # Log delivery of the encrypted execution history; same documented statement as
  # StateMachineLogDeliveryEncryption in pipeline_states above (Phase 14 repair 14). Not yet
  # exercised by a run of this state machine; it logs with the same settings (level ALL,
  # include_execution_data) and the same key.
  statement {
    sid       = "StateMachineLogDeliveryEncryption"
    actions   = ["kms:GenerateDataKey"]
    resources = [aws_kms_key.data.arn]
    condition {
      test     = "StringLike"
      variable = "kms:EncryptionContext:SourceArn"
      values   = [local.state_machine_log_source_arn_pattern]
    }
  }
}

resource "aws_iam_role_policy" "service_rollback_states" {
  name   = "service-rollback"
  role   = aws_iam_role.service_rollback_states.id
  policy = data.aws_iam_policy_document.service_rollback_states.json
}
