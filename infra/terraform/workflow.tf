# Workflow and messaging: SQS queues with dead-letter queues, the bounded-pipeline state machine,
# and EventBridge failure rules.

# ---------------------------------------------------------------------------------------------
# SQS. Standard queues (the adapters send no MessageGroupId: modules/storage/.../aws/
# SqsMessageQueue.scala). Redrive counts and visibility timeouts are the example configuration's
# embeddingQueue and servicesRuntime.query values; the deployment configuration must agree, because
# core validates visibilityTimeoutSeconds against the worst-case processing time.
# Dead-letter queues keep messages 14 days; each accepts redrive only from its own source queue.
# The query worker drains the job DLQ (modules/services/.../worker/QueryWorker.scala), so the job
# DLQ is consumed at runtime; the embedding DLQ is inspected by operators.
# ---------------------------------------------------------------------------------------------
locals {
  queues = {
    embedding = {
      visibility = var.embedding_queue_visibility_seconds
      max_recv   = var.embedding_queue_max_receive_count
    }
    query-job = {
      visibility = var.query_job_queue_visibility_seconds
      max_recv   = var.query_job_queue_max_receive_count
    }
  }
}

resource "aws_sqs_queue" "embedding_dlq" {
  name                              = "${local.prefix}-embedding-dlq"
  message_retention_seconds         = 1209600
  visibility_timeout_seconds        = var.embedding_queue_visibility_seconds
  receive_wait_time_seconds         = var.queue_receive_wait_seconds
  kms_master_key_id                 = aws_kms_key.data.arn
  kms_data_key_reuse_period_seconds = 300
}

resource "aws_sqs_queue" "embedding" {
  name                              = "${local.prefix}-embedding"
  message_retention_seconds         = 345600
  visibility_timeout_seconds        = var.embedding_queue_visibility_seconds
  receive_wait_time_seconds         = var.queue_receive_wait_seconds
  kms_master_key_id                 = aws_kms_key.data.arn
  kms_data_key_reuse_period_seconds = 300

  redrive_policy = jsonencode({
    deadLetterTargetArn = aws_sqs_queue.embedding_dlq.arn
    maxReceiveCount     = var.embedding_queue_max_receive_count
  })
}

resource "aws_sqs_queue" "query_job_dlq" {
  name                              = "${local.prefix}-query-job-dlq"
  message_retention_seconds         = 1209600
  visibility_timeout_seconds        = var.query_job_queue_visibility_seconds
  receive_wait_time_seconds         = var.queue_receive_wait_seconds
  kms_master_key_id                 = aws_kms_key.data.arn
  kms_data_key_reuse_period_seconds = 300
}

resource "aws_sqs_queue" "query_job" {
  name                              = "${local.prefix}-query-job"
  message_retention_seconds         = 345600
  visibility_timeout_seconds        = var.query_job_queue_visibility_seconds
  receive_wait_time_seconds         = var.queue_receive_wait_seconds
  kms_master_key_id                 = aws_kms_key.data.arn
  kms_data_key_reuse_period_seconds = 300

  redrive_policy = jsonencode({
    deadLetterTargetArn = aws_sqs_queue.query_job_dlq.arn
    maxReceiveCount     = var.query_job_queue_max_receive_count
  })
}

resource "aws_sqs_queue_redrive_allow_policy" "embedding_dlq" {
  queue_url = aws_sqs_queue.embedding_dlq.id
  redrive_allow_policy = jsonencode({
    redrivePermission = "byQueue"
    sourceQueueArns   = [aws_sqs_queue.embedding.arn]
  })
}

resource "aws_sqs_queue_redrive_allow_policy" "query_job_dlq" {
  queue_url = aws_sqs_queue.query_job_dlq.id
  redrive_allow_policy = jsonencode({
    redrivePermission = "byQueue"
    sourceQueueArns   = [aws_sqs_queue.query_job.arn]
  })
}

locals {
  all_queues = {
    embedding     = aws_sqs_queue.embedding
    embedding-dlq = aws_sqs_queue.embedding_dlq
    query-job     = aws_sqs_queue.query_job
    query-job-dlq = aws_sqs_queue.query_job_dlq
  }
}

data "aws_iam_policy_document" "queue_tls_only" {
  for_each = local.all_queues

  statement {
    sid       = "DenyInsecureTransport"
    effect    = "Deny"
    actions   = ["sqs:*"]
    resources = [each.value.arn]
    principals {
      type        = "*"
      identifiers = ["*"]
    }
    condition {
      test     = "Bool"
      variable = "aws:SecureTransport"
      values   = ["false"]
    }
  }

  statement {
    sid       = "DenyOtherAccounts"
    effect    = "Deny"
    actions   = ["sqs:*"]
    resources = [each.value.arn]
    principals {
      type        = "*"
      identifiers = ["*"]
    }
    condition {
      test     = "StringNotEquals"
      variable = "aws:PrincipalAccount"
      values   = [local.account_id]
    }
  }
}

resource "aws_sqs_queue_policy" "tls_only" {
  for_each = local.all_queues

  queue_url = each.value.id
  policy    = data.aws_iam_policy_document.queue_tls_only[each.key].json
}

# ---------------------------------------------------------------------------------------------
# Bounded pipeline (STANDARD state machine):
#
#   ValidateRunInput                                                        (neptuneLoad flag)
#   -> CreateCluster -> HadoopStage -> EntityResolutionStage -> SparkStage  (transient EMR cluster)
#   -> TerminateCluster                                                     (EMR billing ends here)
#   -> ReadEntityResolutionRecord -> ReadSparkRecord -> CheckStageRecords   (run IDs and run dirs)
#   -> RecordRunManifest                    (RunLedger MANIFEST item of the Spark graph run)
#   -> MetricsLoad -> NameIndexLoad -> EmbedEnqueue
#   -> EmbedWork (rerun while it exits 9, at most embed_work_max_iterations)
#   [-> NeptuneLoadOptedIn -> NeptuneLoad, only when enable_neptune; NeptuneLoad runs only when
#       the execution input's neptuneLoad is true, else the run goes to PipelineSucceeded]
#   -> PipelineSucceeded
#
# Neptune last (review-report-05 F1): one Neptune cluster holds exactly one graph run for ever
# (storage NeptuneLoader's put-if-absent lock, ArtifactRegistry item (neptune-graph/<cluster>,
# CURRENT); any other graph run is CONFLICT, exit 8). The load is an explicit per-run opt-in
# (approval record `neptune_load: true|false`, passed as neptuneLoad), refused by
# scripts/run-bounded-pipeline.sh when the cluster already holds a graph run, and it runs after
# metrics, the name index and embeddings, so a CONFLICT or any other NeptuneLoad failure still
# fails the execution but never skips those stages. ValidateRunInput refuses, before any EMR
# spend, an input whose neptuneLoad is not a boolean, or is true when enable_neptune is false.
#
# Exit codes: every ECS RunTask .sync state checks, on success too, that the task's only
# (essential) container exited 0 (Containers[0].ExitCode; both key casings are accepted because
# the casing of the .sync output is not documented: Phase 14 first-run check). embed-work exit 9
# goes to the rerun loop; any other code goes to LoadStageFailed; a task description without a
# numeric exit code goes to TaskExitCodeMissing. The States.TaskFailed Catch path is kept.
#
# EMR stages: EMR steps running infra/emr/steps/scholarchain-stage.sh. Each step has a timeout
# (emr_stage_timeout_minutes); any caught failure terminates the cluster. An execution that hits
# its overall TimeoutSeconds before termination leaves it to the cluster's idle auto-termination
# (var.emr_idle_timeout_seconds), which cleanup.sh also reports; the toggle guards keep the
# overall timeout above the sum of the stage bounds, so the stage timeouts fire first.
#
# Loader and embedding stages (decision D5): ECS RunTask .sync of the pipeline task definitions
# (compute.tf) on Fargate in the private app subnets with the loader security group, after the
# cluster is terminated, so they add no EMR cost. The run IDs and canonical run directories come
# from the EMR stage records the step script writes to
# s3://<reports>/reports/pipeline/<execution>/<stage>.json (schema pipeline-stage-record-v2),
# read with aws-sdk:s3:getObject and checked before any loader runs. Each task gets its
# in-container wall-clock bound as the first command word (compute.tf), and the state's
# TimeoutSeconds is that bound plus ecs_start_margin_seconds for provisioning and image pull.
# A non-zero exit fails the execution (LoadStageFailed), except embed-work's exit 9 ("stopped at a
# bound or messages still in flight; rerun to continue"), which is rerun after
# embed_work_retry_wait_seconds until embed_work_max_iterations sessions ran
# (then EmbeddingIncomplete). The wait is at least the embedding queue's visibility timeout
# (toggle guard in locals.tf), so messages a session left in flight are visible again when the
# next session starts.
#
# RecordRunManifest (Phase 14 work order 03; storage interface in docs/agent-runs/phase-14/
# agent-report-02.md, ITEM 5): storage-loader `record-run-manifest` reads the Spark run's
# run-manifest.json, requires its commit marker (load-exports/_manifest.json anchored by
# graph-analytics-manifest.json) and its provenance, and writes the RunLedger MANIFEST item
# put-if-absent (an identical replay is UNCHANGED, exit 0). query-api and query-worker bind only to
# a graph run with that item, so it runs first among the Fargate stages: an uncommitted or
# provenance-less run is refused (exit 4) before any loader writes, and a different item already
# stored for the run is CONFLICT (exit 8, operator action). It has no --max-rejects flag.
#
# Execution input (built by scripts/run-bounded-pipeline.sh):
#   { "codeVersion": "<40-hex Git SHA of the job jars>", "attempt": "1", "adjudicator": "none",
#     "neptuneLoad": true|false }
# The configuration is not an input: the bootstrap action installs the Terraform-managed object
# config/<env>/<sha256>/scholarchain-config.yaml named literally below (config.tf). A pipeline
# input must not carry "mode" (ValidateRunInput refuses it), so it can never be read as the
# load-only input below.
#
# Neptune load-only mode (Phase 15 work order 66, Task A; only with enable_neptune). Input, built by
# scripts/run-bounded-pipeline.sh --neptune-load-only:
#   { "mode": "neptune-load-only", "graphRunId": "run-<64 hex>" }
# No codeVersion and no neptuneLoad: a state machine without this mode (deployed before work order
# 66) refuses the input at ValidateRunInput (RunInputInvalid) before any EMR spend.
#   ValidateRunInput -> NeptuneLoadOnlyReadLock (one consistent DynamoDB GetItem of the graph lock
#   item (neptune-graph/<cluster>, CURRENT), the only key the role may read)
#   -> NeptuneLoadOnlyLockHeldByRun (the lock's runId must equal graphRunId: the inverse lock gate,
#      so this mode can only rerun the neptune-load of the graph run that already holds the cluster;
#      a free cluster or another holder fails NeptuneLoadOnlyLockNotHeldByRun, nothing runs)
#   -> NeptuneLoadOnlyRunDirectory (the canonical Spark run directory
#      s3://<graph>/graph/spark-graph-analytics/run=<graphRunId>/, derived, never an input)
#   -> NeptuneLoadOnly (the SAME storage-loader neptune-load command, task definition, bound and
#      network as NeptuneLoad: --graph-run-id, --graph-run-dir, --max-rejects, --max-wait-seconds,
#      --poll-interval-seconds; so the plan hash and the RunLedger load claims are the pipeline's:
#      a claimed load is never resubmitted, the recorded load IDs are polled, and on a failed load
#      the loader requests its stored errors and logs them, or a "details unavailable" line when
#      that request fails)
#   -> exit 0: NeptuneLoadOnlyLoadCompleted, exit 6: NeptuneLoadOnlyErrorsRequested (the expected
#      diagnostics outcome), each a Pass that records {outcome, neptuneLoadExitCode} at
#      $.loadOnlyOutcome, then NeptuneLoadOnlySucceeded; any other exit code, a timeout or a start
#      failure: NeptuneLoadOnlyFailed (so the pipeline-failed alert fires).
# No EMR cluster, no other stage. The mode cannot load a graph run into a free cluster (the lock
# gate), and it resubmits nothing the run already claimed; it would submit only a load of that same
# run that was never claimed, which is the loader's own resume behaviour for the lock holder.
# ---------------------------------------------------------------------------------------------
locals {
  emr_ebs = {
    EbsBlockDeviceConfigs = [{
      VolumeSpecification = { VolumeType = "gp3", SizeInGB = var.emr_ebs_size_gb }
      VolumesPerInstance  = 1
    }]
    EbsOptimized = true
  }

  # The primary node's type: emr_primary_instance_type when set (decision-08 option (b)), else
  # emr_instance_type like every other node.
  emr_primary_instance_type = var.emr_primary_instance_type != "" ? var.emr_primary_instance_type : var.emr_instance_type

  emr_instance_groups = concat(
    [
      { Name = "primary", InstanceRole = "MASTER", Market = "ON_DEMAND", InstanceType = local.emr_primary_instance_type, InstanceCount = 1, EbsConfiguration = local.emr_ebs },
      { Name = "core", InstanceRole = "CORE", Market = "ON_DEMAND", InstanceType = var.emr_instance_type, InstanceCount = var.emr_core_count, EbsConfiguration = local.emr_ebs },
    ],
    var.emr_allow_spot_task_capacity ? [
      { Name = "task-spot", InstanceRole = "TASK", Market = "SPOT", InstanceType = var.emr_instance_type, InstanceCount = 0, EbsConfiguration = local.emr_ebs },
    ] : []
  )

  emr_compute_limits = merge(
    {
      UnitType             = "Instances"
      MinimumCapacityUnits = var.emr_core_count
      MaximumCapacityUnits = var.emr_max_capacity_instances
    },
    var.emr_allow_spot_task_capacity ? {
      MaximumCoreCapacityUnits     = var.emr_core_count
      MaximumOnDemandCapacityUnits = var.emr_core_count
      } : {
      MaximumOnDemandCapacityUnits = var.emr_max_capacity_instances
    }
  )

  # Used by the pipeline's RunJobFlow (CreateCluster Configurations) and the standing cluster
  # (configurations_json).
  #
  # mapred-site (Phase 14 repair 15): mapreduce.framework.name = yarn, so the HadoopStage MapReduce
  # jobs are submitted to YARN and cannot fall back to Hadoop's built-in default "local"
  # (LocalJobRunner on the primary node) on emr-spark-8.1.0, where Hadoop is not a selected
  # application. mapred-site is a classification of this release ("Change values in the MapReduce
  # application's mapred-site.xml file",
  # https://docs.aws.amazon.com/emr/latest/ReleaseGuide/emr-spark810-release.html, table
  # "emr-spark-8.1.0 classifications", read 2026-11-17). infra/emr/steps/scholarchain-stage.sh
  # also passes -D mapreduce.framework.name=yarn and fails the stage unless YARN lists the jobs.
  # yarn-site is deliberately not set: no AWS page documents the default
  # yarn.nodemanager.aux-services of a Spark-only emr-spark-8 cluster, and overriding that list
  # could remove Spark's own shuffle service (README "EMR release and applications", risk).
  # No classpath property and no *-env classification (Phase 14 repair 22): a classification
  # replaces EMR's default classpath, which holds the S3A connector's AWS SDK v2 jars; the step
  # script appends those jars per job instead (README "EMR S3 classpath",
  # tests/emr_release.tftest.hcl).
  emr_configurations = [
    {
      Classification = "spark-defaults"
      Properties = {
        "spark.dynamicAllocation.enabled"      = "true"
        "spark.dynamicAllocation.maxExecutors" = tostring(var.emr_max_capacity_instances * 2)
      }
    },
    {
      Classification = "mapred-site"
      Properties = {
        "mapreduce.framework.name" = "yarn"
      }
    },
  ]

  # The cluster tags include for-use-with-amazon-emr-managed-policies = true (local.emr_tag,
  # network.tf): the EMR service role's AmazonEMRServicePolicy_v2 allows ec2:RunInstances and
  # ec2:CreateFleet for the cluster's instances and volumes only with that request tag
  # (statement CreateEMRTaggedInstancesAndVolumes, policy version v6 read 2026-11-17), and EMR
  # propagates the cluster tags to them. "You must pass the predefined user tag
  # for-use-with-amazon-emr-managed-policies = true when you provision the cluster"
  # (https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-managed-iam-policies.html).
  emr_tags = [for k, v in merge(local.required_tags, local.emr_tag) : { Key = k, Value = v }]

  # EMR release guard (Phase 14 repair 14). Pipeline run p14-sample-02 failed at CreateCluster:
  # RunJobFlow refused Applications [Hadoop, Spark] with "ValidationException: Specified
  # application: Hadoop is invalid." because emr-spark-8.1.0 is an application-specific release
  # ("AWS runtime for Apache Spark") whose selectable applications do not include Hadoop.
  # Selectable applications per release label, recorded from emr DescribeReleaseLabel in us-east-1
  # on 2026-11-17 (the documentation's application table also lists Delta, Hudi and Iceberg, which
  # DescribeReleaseLabel does not return, so they are not recorded here). A new release label needs a
  # new dated entry from DescribeReleaseLabel in the same reviewed change.
  emr_release_applications = {
    "emr-spark-8.1.0" = ["AmazonCloudWatchAgent", "JupyterEnterpriseGateway", "Livy", "Spark"]
  }
  emr_release_recorded = contains(keys(local.emr_release_applications), var.emr_release_label)
  # Requested applications that the configured release does not offer (empty when valid).
  emr_application_violations = sort(tolist(setsubtract(
    toset(var.emr_applications),
    toset(try(local.emr_release_applications[var.emr_release_label], []))
  )))

  # Memory (GiB) of the EMR instance types this stack may use, for the entity-resolution heap guard
  # (toggle guards: the selected input's er_jvm_max_heap_gib_by_input value <= the primary node's
  # memory - local.er_heap_headroom_gib_by_type of that type).
  # Recorded from the EC2 instance type specifications (https://docs.aws.amazon.com/ec2/latest/
  # instancetypes/gp.html and mo.html; not re-read in this change). Another type needs an entry,
  # checked with ec2 DescribeInstanceTypes, in the same reviewed change (Phase 15 decision-08
  # option (b): a larger primary node for the 50K run only).
  emr_instance_memory_gib = {
    "m5.xlarge"  = 16
    "m5.2xlarge" = 32
    "m5.4xlarge" = 64
    "r5.xlarge"  = 32
    "r5.2xlarge" = 64
    "r5.4xlarge" = 128
  }
  # Primary-node memory (GiB) that the entity-resolution heap must leave free, per instance type
  # (Phase 15 work order 22, after pipeline run p15-10k-01). It replaces the earlier flat 4 GiB,
  # which was never measured: at -Xmx10g on an m5.xlarge primary the node starved (no swap, CPU at
  # 99.8 %), the EMR instance controller restarted, and the step's process was stopped with SIGTERM
  # (ret 143; docs/incidents/2026-11-24-p15-10k-01-er-step-failure.md, work order 22 evidence).
  #
  # m5.xlarge, MEASURED from the primary's instance-state.log-2026-11-24-00-45 (`free -m` at
  # 00:47:53, after the Hadoop stage and 92 s before ResolveCli started; read by the human from
  # s3://<logs>/logs/emr/j-020841118FHF2H3D1AKQ/node/i-0e43b98313c0a93f7/daemons/instance-state/):
  #   total 15791 MiB visible to the OS, used 7022, available 8398, no swap; 15 daemon JVMs with an
  #   RSS sum of about 7110 MiB (two hadoop-user JVMs at 1861 and 835 MiB the largest).
  #   Not available to ResolveCli, against the nominal 16 GiB (16384 MiB) this guard compares with:
  #     16384 - 8398                                             = 7986 MiB
  #     (593 MiB the OS never sees + 7393 MiB of daemons, kernel and unreclaimable cache)
  #   ResolveCli's own memory outside -Xmx (metaspace, code cache, G1 remembered sets and marking
  #     bitmaps, thread stacks, direct buffers; an estimate, not measured with NMT) = 1024 MiB
  #   Margin for daemon growth during the step (their configured -Xmx are higher than their RSS:
  #     the EMR defaults on m5.xlarge are ResourceManager, proxy and job history 2416 MiB each and
  #     NameNode 1843 MiB), the stage's own aws/hadoop client processes and the page cache the
  #     resolver's reads and writes need                             = 1024 MiB
  #   Sum 10034 MiB = 9.80 GiB, rounded up: 10 GiB, so at most 16 - 10 = 6 GiB of heap. The old
  #   10 GiB is refused. 6 GiB + about 1 GiB non-heap = 7 GiB of the 8.2 GiB that was available.
  # Other types, DERIVED (not measured; re-measure from the instance-state log of the first run on
  # the type and replace the value in a reviewed change): the measured 7393 MiB of daemons, kernel
  # and cache, plus the 2048 MiB of non-heap and margin above, plus the increase of the documented
  # EMR default heaps of the primary daemons over m5.xlarge (ResourceManager, proxy, job history,
  # NameNode; https://docs.aws.amazon.com/emr/latest/ReleaseGuide/emr-hadoop-daemons.html, read
  # 2026-11-24; whether emr-spark-8.1.0 applies the same table is UNVERIFIED), plus 3.6 % of the
  # nominal memory for the part the OS does not see (593 of 16384 MiB on m5.xlarge), rounded up
  # (the same formula gives 10 for m5.xlarge):
  #   m5.2xlarge, r5.xlarge (daemon heaps 2744 x 3 + 3481 = 11713 MiB, +2622): 13 GiB
  #   m5.4xlarge, r5.2xlarge (3399 x 3 + 6758 = 16955 MiB, +7864): 20 GiB
  #   r5.4xlarge (4710 x 3 + 13312 = 27442 MiB, +18351): 32 GiB
  # An instance type needs an entry here and in emr_instance_memory_gib, or the plan is refused.
  er_heap_headroom_gib_by_type = {
    "m5.xlarge"  = 10
    "m5.2xlarge" = 13
    "m5.4xlarge" = 20
    "r5.xlarge"  = 13
    "r5.2xlarge" = 20
    "r5.4xlarge" = 32
  }
  er_heap_headroom_recorded = contains(keys(local.er_heap_headroom_gib_by_type), local.emr_primary_instance_type)
  er_heap_headroom_gib      = lookup(local.er_heap_headroom_gib_by_type, local.emr_primary_instance_type, 0)
  er_jvm_max_heap_gib       = lookup(var.er_jvm_max_heap_gib_by_input, var.pipeline_input, 0)

  stage_script = "/opt/scholarchain/bin/scholarchain-stage.sh"

  # ---- Bounds ---------------------------------------------------------------------------------
  emr_stage_timeout_seconds = var.emr_stage_timeout_minutes * 60
  ecs_start_margin_seconds  = 300
  record_read_timeout       = 60
  # In-container wall-clock bound per stage (seconds), from the entry-point interface tables.
  task_bound = {
    record_manifest = var.record_manifest_task_timeout_seconds
    metrics         = var.loader_task_timeout_seconds
    name_index      = var.loader_task_timeout_seconds
    neptune         = var.neptune_load_max_wait_seconds + 900
    enqueue         = var.embed_enqueue_timeout_seconds
    work            = var.embed_work_max_duration_seconds + var.embedding_queue_visibility_seconds + 60
  }
  # Longest an execution can take when every stage runs to its own bound: 1800 s each for cluster
  # creation and termination (neither has a state timeout; termination must keep trying), the
  # three EMR steps, two record reads with retries, the loader stages, and every embed-work
  # session plus the waits between them, and the RunTask start-failure retry waits of every ECS
  # launch (ecs_retry below: 60 + 120 s each when a task could not start). The toggle guards
  # require pipeline_timeout_minutes to cover it.
  ecs_start_retry_wait_seconds = sum([
    for i in range(local.ecs_retry[0].MaxAttempts) :
    local.ecs_retry[0].IntervalSeconds * pow(local.ecs_retry[0].BackoffRate, i)
  ])
  # ECS launches: record-run-manifest, metrics-load, name-index-load, embed-enqueue, neptune-load
  # (only with enable_neptune), and every embed-work session.
  ecs_launches_worst_case = 4 + (var.enable_neptune ? 1 : 0) + var.embed_work_max_iterations
  pipeline_worst_case_seconds = (
    1800 + 3 * local.emr_stage_timeout_seconds + 1800 +
    2 * (3 * local.record_read_timeout + 30) +
    (local.task_bound.record_manifest + local.ecs_start_margin_seconds) +
    (local.task_bound.metrics + local.ecs_start_margin_seconds) +
    (local.task_bound.name_index + local.ecs_start_margin_seconds) +
    (var.enable_neptune ? local.task_bound.neptune + local.ecs_start_margin_seconds : 0) +
    (local.task_bound.enqueue + local.ecs_start_margin_seconds) +
    var.embed_work_max_iterations * (local.task_bound.work + local.ecs_start_margin_seconds) +
    (var.embed_work_max_iterations - 1) * var.embed_work_retry_wait_seconds +
    local.ecs_launches_worst_case * local.ecs_start_retry_wait_seconds
  )

  # ---- ECS RunTask ----------------------------------------------------------------------------
  ecs_run_common = {
    Cluster              = aws_ecs_cluster.main.arn
    LaunchType           = "FARGATE"
    PlatformVersion      = "LATEST"
    PropagateTags        = "TASK_DEFINITION"
    EnableExecuteCommand = false
    NetworkConfiguration = {
      AwsvpcConfiguration = {
        Subnets        = aws_subnet.app[*].id
        SecurityGroups = [aws_security_group.loader_tasks.id]
        AssignPublicIp = "DISABLED"
      }
    }
  }
  # RunTask returned Failures (for example no capacity): the task never started, so a retry is
  # safe. Every command is idempotent anyway (put-if-absent writes, ledger claims).
  ecs_retry   = [{ ErrorEquals = ["AmazonECS.Unknown"], IntervalSeconds = 60, MaxAttempts = 2, BackoffRate = 2 }]
  ecs_catch   = [{ ErrorEquals = ["States.ALL"], ResultPath = "$.error", Next = "LoadStageFailed" }]
  java_prefix = "'java', '-cp', '${local.services_image_jar}'"

  spark_run_id  = "$.records.spark.parsed.runId"
  spark_run_dir = "$.records.spark.parsed.runDirectory"
  er_run_id     = "$.records.entityResolution.parsed.runId"
  er_run_dir    = "$.records.entityResolution.parsed.runDirectory"

  storage_loader = "'scholarchain.storage.cli.StorageLoaderMain'"
  rag_embedding  = "'scholarchain.rag.cli.RagEmbeddingMain'"

  # No --max-rejects: record-run-manifest does not take it (an unknown flag is exit 2).
  cmd_record_manifest = join(", ", [
    "'${local.task_bound.record_manifest}'", local.java_prefix, local.storage_loader, "'record-run-manifest'",
    "'--graph-run-id'", local.spark_run_id, "'--graph-run-dir'", local.spark_run_dir,
  ])
  cmd_metrics = join(", ", [
    "'${local.task_bound.metrics}'", local.java_prefix, local.storage_loader, "'metrics-load'",
    "'--graph-run-id'", local.spark_run_id, "'--graph-run-dir'", local.spark_run_dir,
    "'--max-rejects'", "'${var.loader_max_rejects}'",
  ])
  cmd_name_index = join(", ", [
    "'${local.task_bound.name_index}'", local.java_prefix, local.storage_loader, "'name-index-load'",
    "'--er-run-id'", local.er_run_id, "'--er-run-dir'", local.er_run_dir,
    "'--graph-run-id'", local.spark_run_id, "'--graph-run-dir'", local.spark_run_dir,
    "'--max-ids-per-list'", "'${var.name_index_max_ids_per_list}'", "'--max-rejects'", "'${var.loader_max_rejects}'",
  ])
  cmd_neptune = join(", ", [
    "'${local.task_bound.neptune}'", local.java_prefix, local.storage_loader, "'neptune-load'",
    "'--graph-run-id'", local.spark_run_id, "'--graph-run-dir'", local.spark_run_dir,
    "'--max-rejects'", "'${var.loader_max_rejects}'",
    "'--max-wait-seconds'", "'${var.neptune_load_max_wait_seconds}'",
    "'--poll-interval-seconds'", "'${var.neptune_load_poll_interval_seconds}'",
  ])
  # --code-version is the services image tag: the code that runs in the task (var.image_tag, the
  # same value the task definition's image names).
  # Selection flags (Phase 15 agent-report-19): none with embedding_selection_policy "none", which
  # is exactly the earlier command; otherwise the policy, the target and the candidate cap.
  # --max-export-records (agent-report-24): only when the selected input's value is above 0.
  enqueue_selection_args = var.embedding_selection_policy == "none" ? [] : [
    "'--selection-policy'", "'${var.embedding_selection_policy}'",
    "'--selection-target'", "'${var.embedding_selection_target}'",
    "'--max-candidate-units'", "'${var.embedding_max_candidate_units}'",
  ]
  enqueue_max_export_records = lookup(var.embedding_max_export_records_by_input, var.pipeline_input, 0)
  enqueue_export_args        = local.enqueue_max_export_records > 0 ? ["'--max-export-records'", "'${local.enqueue_max_export_records}'"] : []
  cmd_enqueue = join(", ", concat([
    "'${local.task_bound.enqueue}'", local.java_prefix, local.rag_embedding, "'embed-enqueue'",
    "'--graph-run-id'", local.spark_run_id, "'--graph-run-dir'", local.spark_run_dir,
    "'--code-version'", "'${var.image_tag}'", "'--attempt'", "$.attempt",
    "'--max-units'", "'${var.embedding_max_units}'",
    "'--max-estimated-tokens'", "'${var.embedding_max_estimated_tokens}'",
    "'--max-rejects'", "'${var.loader_max_rejects}'",
  ], local.enqueue_selection_args, local.enqueue_export_args))
  cmd_work = join(", ", [
    "'${local.task_bound.work}'", local.java_prefix, local.rag_embedding, "'embed-work'",
    "'--max-messages'", "'${var.embed_work_max_messages}'",
    "'--max-duration-seconds'", "'${var.embed_work_max_duration_seconds}'",
    "'--max-input-tokens'", "'${var.embed_work_max_input_tokens}'",
    "'--max-dead-letters'", "'${var.embed_work_max_dead_letters}'",
  ])

  # Stage order (review-report-05 F1; Phase 14 work order 03): RecordRunManifest -> MetricsLoad ->
  # NameIndexLoad -> EmbedEnqueue -> EmbedWork loop [-> NeptuneLoadOptedIn -> NeptuneLoad] ->
  # PipelineSucceeded. Each ECS state is followed by its exit-code check "<state>Exit" (below),
  # which goes to `next` only on exit 0. record-run-manifest's other codes (1 internal, 2 usage,
  # 3 config, 4 manifest refused, 5 store failure, 8 conflict) all go to LoadStageFailed.
  after_embed_work = var.enable_neptune ? "NeptuneLoadOptedIn" : "PipelineSucceeded"

  run_task = {
    RecordRunManifest = { task = "storage-loader", cmd = local.cmd_record_manifest, bound = local.task_bound.record_manifest, next = "MetricsLoad" }
    MetricsLoad       = { task = "storage-loader", cmd = local.cmd_metrics, bound = local.task_bound.metrics, next = "NameIndexLoad" }
    NameIndexLoad     = { task = "storage-loader", cmd = local.cmd_name_index, bound = local.task_bound.name_index, next = "EmbedEnqueue" }
    EmbedEnqueue      = { task = "embed-enqueue", cmd = local.cmd_enqueue, bound = local.task_bound.enqueue, next = "EmbedWorkInit" }
    NeptuneLoad       = { task = "storage-loader", cmd = local.cmd_neptune, bound = local.task_bound.neptune, next = "PipelineSucceeded" }
  }
  run_task_enabled = { for name, s in local.run_task : name => s if name != "NeptuneLoad" || var.enable_neptune }

  # The .sync result (the ECS task description) is kept at $.lastTask, overwritten by each ECS
  # state, so the execution payload stays bounded (one task description, a few KB).
  loader_states = {
    for name, s in local.run_task_enabled : name => {
      Type           = "Task"
      Resource       = "arn:${local.partition}:states:::ecs:runTask.sync"
      TimeoutSeconds = s.bound + local.ecs_start_margin_seconds
      Parameters = merge(local.ecs_run_common, {
        TaskDefinition = aws_ecs_task_definition.pipeline[s.task].arn
        Overrides = {
          ContainerOverrides = [{ Name = s.task, "Command.$" = "States.Array(${s.cmd})" }]
        }
      })
      ResultPath = "$.lastTask"
      Retry      = local.ecs_retry
      Catch      = local.ecs_catch
      Next       = "${name}Exit"
    }
  }

  # Exit-code rules. The pipeline task definitions have exactly one container, which is essential
  # (compute.tf), so Containers[0] is the essential container. The ECS DescribeTasks Container
  # shape has `exitCode` (https://docs.aws.amazon.com/AmazonECS/latest/APIReference/
  # API_Container.html); Step Functions returns the task description as the .sync result
  # (https://docs.aws.amazon.com/step-functions/latest/dg/connect-ecs.html,
  # https://docs.aws.amazon.com/step-functions/latest/apireference/API_TaskSucceededEventDetails.html:
  # "the full JSON response from a resource"), but neither page documents the key casing, so both
  # Containers[0].ExitCode and containers[0].exitCode are accepted (Phase 14 first-run check).
  # Each rule guards with IsPresent and IsNumeric before NumericEquals (the "And with IsPresent"
  # pattern of https://docs.aws.amazon.com/step-functions/latest/dg/state-choice.html), so an
  # absent or non-numeric code never matches.
  #   task  : the success output at $.lastTask;
  #   cause : embed-work's States.TaskFailed cause, parsed to $.embedExit.task.
  #   loadonly : the load-only NeptuneLoadOnly state's States.TaskFailed cause, parsed to
  #              $.loadOnlyExit.task.
  # code6 is used only by the load-only states (neptune-load exit 6: a recorded load failed; the
  # loader requested its stored errors, and logged them or a "details unavailable" line).
  exit_code_paths = ["Containers[0].ExitCode", "containers[0].exitCode"]
  exit_rules = {
    for root_key, root in { task = "$.lastTask", cause = "$.embedExit.task", loadonly = "$.loadOnlyExit.task" } : root_key => {
      code0 = { Or = [for p in local.exit_code_paths : { And = [
        { Variable = "${root}.${p}", IsPresent = true },
        { Variable = "${root}.${p}", IsNumeric = true },
        { Variable = "${root}.${p}", NumericEquals = 0 },
      ] }] }
      code9 = { Or = [for p in local.exit_code_paths : { And = [
        { Variable = "${root}.${p}", IsPresent = true },
        { Variable = "${root}.${p}", IsNumeric = true },
        { Variable = "${root}.${p}", NumericEquals = 9 },
      ] }] }
      code6 = { Or = [for p in local.exit_code_paths : { And = [
        { Variable = "${root}.${p}", IsPresent = true },
        { Variable = "${root}.${p}", IsNumeric = true },
        { Variable = "${root}.${p}", NumericEquals = 6 },
      ] }] }
      present = { Or = [for p in local.exit_code_paths : { And = [
        { Variable = "${root}.${p}", IsPresent = true },
        { Variable = "${root}.${p}", IsNumeric = true },
      ] }] }
    }
  }

  # "<state>Exit" for every loader state: exit 0 -> next stage; another numeric code ->
  # LoadStageFailed; no numeric exit code -> TaskExitCodeMissing.
  loader_exit_states = {
    for name, s in local.run_task_enabled : "${name}Exit" => {
      Type = "Choice"
      Choices = [
        merge(local.exit_rules.task.code0, { Next = s.next }),
        merge(local.exit_rules.task.present, { Next = "LoadStageFailed" }),
      ]
      Default = "TaskExitCodeMissing"
    }
  }

  # Neptune opt-in (only when enable_neptune): ValidateRunInput already refused a non-boolean, so
  # the Default is unreachable and fails closed.
  neptune_opt_in_states = var.enable_neptune ? {
    NeptuneLoadOptedIn = {
      Type = "Choice"
      Choices = [
        { Variable = "$.neptuneLoad", BooleanEquals = true, Next = "NeptuneLoad" },
        { Variable = "$.neptuneLoad", BooleanEquals = false, Next = "PipelineSucceeded" },
      ]
      Default = "RunInputInvalid"
    }
  } : {}

  # neptuneLoad must be a boolean; with enable_neptune = false it must be false. A pipeline input
  # has no "mode" (work order 66: only the load-only input carries one).
  run_input_rule = {
    And = concat(
      [
        { Variable = "$.mode", IsPresent = false },
        { Variable = "$.neptuneLoad", IsPresent = true }, { Variable = "$.neptuneLoad", IsBoolean = true },
      ],
      var.enable_neptune ? [] : [{ Variable = "$.neptuneLoad", BooleanEquals = false }]
    )
  }

  # ---- Neptune load-only mode (Phase 15 work order 66, Task A; header above) -----------------
  neptune_load_only_mode = "neptune-load-only"
  # The load-only input: mode exactly "neptune-load-only" and a string graphRunId of the run-*
  # shape (the loader checks the full RunId form and that the run directory belongs to it).
  neptune_load_only_rule = {
    And = [
      { Variable = "$.mode", IsPresent = true },
      { Variable = "$.mode", IsString = true },
      { Variable = "$.mode", StringEquals = local.neptune_load_only_mode },
      { Variable = "$.graphRunId", IsPresent = true },
      { Variable = "$.graphRunId", IsString = true },
      { Variable = "$.graphRunId", StringMatches = "run-*" },
    ]
  }
  # The state's TimeoutSeconds, as for NeptuneLoad; the script's default wait derives from it
  # (output neptune_load_only).
  neptune_load_only_timeout_seconds = local.run_task.NeptuneLoad.bound + local.ecs_start_margin_seconds

  # A for expression, not a conditional: the two branches of `cond ? {...} : {}` would need the same
  # object type.
  neptune_load_only_states = { for name, state in {
    NeptuneLoadOnlyReadLock = {
      Type           = "Task"
      Resource       = "arn:${local.partition}:states:::dynamodb:getItem"
      TimeoutSeconds = local.record_read_timeout
      Parameters = {
        TableName            = aws_dynamodb_table.this["artifact-registry"].name
        Key                  = { artifactName = { S = local.neptune_lock_artifact }, version = { S = "CURRENT" } }
        ConsistentRead       = true
        ProjectionExpression = "runId"
      }
      ResultPath = "$.graphLock"
      Retry      = [{ ErrorEquals = ["States.ALL"], IntervalSeconds = 10, MaxAttempts = 2, BackoffRate = 2 }]
      Catch      = [{ ErrorEquals = ["States.ALL"], ResultPath = "$.error", Next = "NeptuneLoadOnlyFailed" }]
      Next       = "NeptuneLoadOnlyLockHeldByRun"
    }
    NeptuneLoadOnlyLockHeldByRun = {
      Type = "Choice"
      Choices = [{
        And = [
          { Variable = "$.graphLock.Item.runId.S", IsPresent = true },
          { Variable = "$.graphLock.Item.runId.S", IsString = true },
          { Variable = "$.graphLock.Item.runId.S", StringEqualsPath = "$.graphRunId" },
        ]
        Next = "NeptuneLoadOnlyRunDirectory"
      }]
      Default = "NeptuneLoadOnlyLockNotHeldByRun"
    }
    # The same place NeptuneLoad's command reads the run ID and run directory from
    # (local.spark_run_id, local.spark_run_dir), so the command is literally the pipeline's.
    NeptuneLoadOnlyRunDirectory = {
      Type = "Pass"
      Parameters = {
        spark = {
          parsed = {
            "runId.$"        = "$.graphRunId"
            "runDirectory.$" = "States.Format('s3://${aws_s3_bucket.data["graph"].bucket}/${local.graph_run_prefix}{}/', $.graphRunId)"
          }
        }
      }
      ResultPath = "$.records"
      Next       = "NeptuneLoadOnly"
    }
    NeptuneLoadOnly = {
      Type           = "Task"
      Resource       = "arn:${local.partition}:states:::ecs:runTask.sync"
      TimeoutSeconds = local.neptune_load_only_timeout_seconds
      Parameters = merge(local.ecs_run_common, {
        TaskDefinition = aws_ecs_task_definition.pipeline[local.run_task.NeptuneLoad.task].arn
        Overrides = {
          ContainerOverrides = [{ Name = local.run_task.NeptuneLoad.task, "Command.$" = "States.Array(${local.run_task.NeptuneLoad.cmd})" }]
        }
      })
      ResultPath = "$.lastTask"
      Retry      = local.ecs_retry
      Catch = [
        { ErrorEquals = ["States.TaskFailed"], ResultPath = "$.loadOnlyError", Next = "NeptuneLoadOnlyExitCode" },
        { ErrorEquals = ["States.ALL"], ResultPath = "$.error", Next = "NeptuneLoadOnlyFailed" },
      ]
      Next = "NeptuneLoadOnlyExit"
    }
    NeptuneLoadOnlyExit = {
      Type = "Choice"
      Choices = [
        merge(local.exit_rules.task.code0, { Next = "NeptuneLoadOnlyLoadCompleted" }),
        merge(local.exit_rules.task.code6, { Next = "NeptuneLoadOnlyErrorsRequested" }),
        merge(local.exit_rules.task.present, { Next = "NeptuneLoadOnlyFailed" }),
      ]
      Default = "TaskExitCodeMissing"
    }
    # States.TaskFailed path: the cause is the stopped task's description as JSON (as for EmbedWork).
    NeptuneLoadOnlyExitCode = {
      Type       = "Pass"
      Parameters = { "task.$" = "States.StringToJson($.loadOnlyError.Cause)" }
      ResultPath = "$.loadOnlyExit"
      Next       = "NeptuneLoadOnlyExited6"
    }
    NeptuneLoadOnlyExited6 = {
      Type    = "Choice"
      Choices = [merge(local.exit_rules.loadonly.code6, { Next = "NeptuneLoadOnlyErrorsRequested" })]
      Default = "NeptuneLoadOnlyFailed"
    }
    NeptuneLoadOnlyLoadCompleted = {
      Type       = "Pass"
      Result     = { outcome = "LOAD_COMPLETED", neptuneLoadExitCode = 0 }
      ResultPath = "$.loadOnlyOutcome"
      Next       = "NeptuneLoadOnlySucceeded"
    }
    NeptuneLoadOnlyErrorsRequested = {
      Type       = "Pass"
      Result     = { outcome = "LOAD_FAILED_ERRORS_REQUESTED", neptuneLoadExitCode = 6 }
      ResultPath = "$.loadOnlyOutcome"
      Next       = "NeptuneLoadOnlySucceeded"
    }
    NeptuneLoadOnlySucceeded = { Type = "Succeed" }
    NeptuneLoadOnlyLockNotHeldByRun = {
      Type  = "Fail"
      Error = "ScholarChain.NeptuneLoadOnlyLockNotHeldByRun"
      Cause = "Load-only mode: the Neptune graph lock (ArtifactRegistry neptune-graph/<cluster>, CURRENT) is not held by the input's graphRunId (free, or held by another graph run). Nothing ran: this mode only reruns the neptune-load of the graph run that already holds the cluster."
    }
    NeptuneLoadOnlyFailed = {
      Type  = "Fail"
      Error = "ScholarChain.NeptuneLoadOnlyFailed"
      Cause = "Load-only mode: the graph lock could not be read, or neptune-load ended with an exit code other than 0 or 6, timed out or could not start. See the execution history and the log group /<prefix>/ecs/pipeline-storage-loader (stream pipeline/storage-loader/<task id>)."
    }
  } : name => state if var.enable_neptune }

  record_reader = {
    ReadEntityResolutionRecord = { stage = "entity-resolution", path = "$.records.entityResolution", next = "ReadSparkRecord" }
    ReadSparkRecord            = { stage = "spark", path = "$.records.spark", next = "CheckStageRecords" }
  }

  record_states = {
    for name, r in local.record_reader : name => {
      Type           = "Task"
      Resource       = "arn:${local.partition}:states:::aws-sdk:s3:getObject"
      TimeoutSeconds = local.record_read_timeout
      Parameters = {
        Bucket  = aws_s3_bucket.data["reports"].bucket
        "Key.$" = "States.Format('reports/pipeline/{}/${r.stage}.json', $$.Execution.Name)"
      }
      ResultSelector = { "parsed.$" = "States.StringToJson($.Body)" }
      ResultPath     = r.path
      Retry          = [{ ErrorEquals = ["States.ALL"], IntervalSeconds = 10, MaxAttempts = 2, BackoffRate = 2 }]
      Catch          = [{ ErrorEquals = ["States.ALL"], ResultPath = "$.error", Next = "StageRecordsInvalid" }]
      Next           = r.next
    }
  }

  emr_states = {
    CreateCluster = {
      Type     = "Task"
      Resource = "arn:${local.partition}:states:::elasticmapreduce:createCluster.sync"
      # Applications: Spark only on emr-spark-8.1.0 (var.emr_applications). The HadoopStage
      # MapReduce job runs on the Hadoop 3.4.2 components (hadoop CLI, hadoop-mapred, YARN, HDFS)
      # that the release installs; Hadoop is not a selectable application there (README "EMR
      # release and applications"). The state machine's precondition checks the names.
      Parameters = {
        "Name.$"              = "States.Format('${local.prefix}-pipeline-{}', $$.Execution.Name)"
        ReleaseLabel          = var.emr_release_label
        Applications          = [for a in var.emr_applications : { Name = a }]
        ServiceRole           = aws_iam_role.emr_service.arn
        JobFlowRole           = aws_iam_instance_profile.emr_ec2.name
        LogUri                = "s3://${aws_s3_bucket.data["logs"].bucket}/logs/emr/"
        LogEncryptionKmsKeyId = aws_kms_key.data.arn
        SecurityConfiguration = aws_emr_security_configuration.this.name
        VisibleToAllUsers     = true
        StepConcurrencyLevel  = 1
        AutoTerminationPolicy = { IdleTimeout = var.emr_idle_timeout_seconds }
        ManagedScalingPolicy  = { ComputeLimits = local.emr_compute_limits }
        Configurations        = local.emr_configurations
        Tags                  = local.emr_tags
        Instances = {
          Ec2SubnetId                   = aws_subnet.app[0].id
          EmrManagedMasterSecurityGroup = aws_security_group.emr_primary.id
          EmrManagedSlaveSecurityGroup  = aws_security_group.emr_core.id
          ServiceAccessSecurityGroup    = aws_security_group.emr_service_access.id
          KeepJobFlowAliveWhenNoSteps   = true
          TerminationProtected          = false
          InstanceGroups                = local.emr_instance_groups
        }
        BootstrapActions = [{
          Name = "install-scholarchain"
          ScriptBootstrapAction = {
            Path     = "s3://${aws_s3_bucket.data["artifacts"].bucket}/${aws_s3_object.emr_bootstrap.key}"
            "Args.$" = "States.Array('${aws_s3_bucket.data["artifacts"].bucket}', $.codeVersion, '${aws_s3_object.pipeline_config.key}', '${aws_s3_object.pipeline_env.key}')"
          }
        }]
      }
      ResultSelector = { "ClusterId.$" = "$.ClusterId" }
      ResultPath     = "$.cluster"
      Catch          = [{ ErrorEquals = ["States.ALL"], ResultPath = "$.error", Next = "PipelineFailed" }]
      Next           = "HadoopStage"
    }
    HadoopStage = {
      Type           = "Task"
      Resource       = "arn:${local.partition}:states:::elasticmapreduce:addStep.sync"
      TimeoutSeconds = local.emr_stage_timeout_seconds
      Parameters = {
        "ClusterId.$" = "$.cluster.ClusterId"
        Step = {
          Name            = "hadoop-normalize"
          ActionOnFailure = "CONTINUE"
          HadoopJarStep = {
            Jar = "command-runner.jar"
            # --split-max-bytes: -D mapreduce.input.fileinputformat.split.maxsize for the jobs
            # (variables.tf hadoop_split_max_bytes; Phase 15 agent-report-20).
            "Args.$" = "States.Array('bash', '${local.stage_script}', 'hadoop', '--code-version', $.codeVersion, '--attempt', $.attempt, '--execution', $$.Execution.Name, '--split-max-bytes', '${var.hadoop_split_max_bytes}')"
          }
        }
      }
      ResultPath = "$.stages.hadoop"
      Catch      = [{ ErrorEquals = ["States.ALL"], ResultPath = "$.error", Next = "TerminateAfterFailure" }]
      Next       = "EntityResolutionStage"
    }
    EntityResolutionStage = {
      Type           = "Task"
      Resource       = "arn:${local.partition}:states:::elasticmapreduce:addStep.sync"
      TimeoutSeconds = local.emr_stage_timeout_seconds
      Parameters = {
        "ClusterId.$" = "$.cluster.ClusterId"
        Step = {
          Name            = "entity-resolution"
          ActionOnFailure = "CONTINUE"
          HadoopJarStep = {
            Jar = "command-runner.jar"
            # --jvm-max-heap: -Xmx of ResolveCli (variables.tf er_jvm_max_heap_gib_by_input; Phase
            # 15 agent-report-22).
            "Args.$" = "States.Array('bash', '${local.stage_script}', 'entity-resolution', '--code-version', $.codeVersion, '--attempt', $.attempt, '--execution', $$.Execution.Name, '--adjudicator', $.adjudicator, '--jvm-max-heap', '${local.er_jvm_max_heap_gib}g')"
          }
        }
      }
      ResultPath = "$.stages.entityResolution"
      Catch      = [{ ErrorEquals = ["States.ALL"], ResultPath = "$.error", Next = "TerminateAfterFailure" }]
      Next       = "SparkStage"
    }
    SparkStage = {
      Type           = "Task"
      Resource       = "arn:${local.partition}:states:::elasticmapreduce:addStep.sync"
      TimeoutSeconds = local.emr_stage_timeout_seconds
      Parameters = {
        "ClusterId.$" = "$.cluster.ClusterId"
        Step = {
          Name            = "spark-graph-analytics"
          ActionOnFailure = "CONTINUE"
          HadoopJarStep = {
            Jar      = "command-runner.jar"
            "Args.$" = "States.Array('bash', '${local.stage_script}', 'spark', '--code-version', $.codeVersion, '--attempt', $.attempt, '--execution', $$.Execution.Name)"
          }
        }
      }
      ResultPath = "$.stages.spark"
      Catch      = [{ ErrorEquals = ["States.ALL"], ResultPath = "$.error", Next = "TerminateAfterFailure" }]
      Next       = "TerminateCluster"
    }
    TerminateCluster = {
      Type       = "Task"
      Resource   = "arn:${local.partition}:states:::elasticmapreduce:terminateCluster.sync"
      Parameters = { "ClusterId.$" = "$.cluster.ClusterId" }
      ResultPath = "$.terminated"
      Retry      = [{ ErrorEquals = ["States.ALL"], IntervalSeconds = 30, MaxAttempts = 3, BackoffRate = 2 }]
      Catch      = [{ ErrorEquals = ["States.ALL"], ResultPath = "$.error", Next = "PipelineFailed" }]
      Next       = "ReadEntityResolutionRecord"
    }
    TerminateAfterFailure = {
      Type       = "Task"
      Resource   = "arn:${local.partition}:states:::elasticmapreduce:terminateCluster.sync"
      Parameters = { "ClusterId.$" = "$.cluster.ClusterId" }
      ResultPath = "$.terminated"
      Retry      = [{ ErrorEquals = ["States.ALL"], IntervalSeconds = 30, MaxAttempts = 3, BackoffRate = 2 }]
      Next       = "PipelineFailed"
    }
  }

  check_and_embed_states = {
    ValidateRunInput = {
      Type = "Choice"
      Choices = concat(
        var.enable_neptune ? [merge(local.neptune_load_only_rule, { Next = "NeptuneLoadOnlyReadLock" })] : [],
        [merge(local.run_input_rule, { Next = "CreateCluster" })]
      )
      Default = "RunInputInvalid"
    }
    CheckStageRecords = {
      Type = "Choice"
      Choices = [{
        And = [
          { Variable = "${local.er_run_id}", IsPresent = true },
          { Variable = "${local.er_run_dir}", IsPresent = true },
          { Variable = "${local.spark_run_id}", IsPresent = true },
          { Variable = "${local.spark_run_dir}", IsPresent = true },
          { Variable = "$.records.entityResolution.parsed.schemaVersion", StringEquals = "pipeline-stage-record-v2" },
          { Variable = "$.records.entityResolution.parsed.status", StringEquals = "SUCCEEDED" },
          { Variable = local.er_run_id, StringMatches = "run-*" },
          { Variable = local.er_run_dir, StringMatches = "s3://${aws_s3_bucket.data["curated"].bucket}/curated/entity-resolution/run=*/" },
          { Variable = "$.records.spark.parsed.schemaVersion", StringEquals = "pipeline-stage-record-v2" },
          { Variable = "$.records.spark.parsed.status", StringEquals = "SUCCEEDED" },
          { Variable = local.spark_run_id, StringMatches = "run-*" },
          { Variable = local.spark_run_dir, StringMatches = "s3://${aws_s3_bucket.data["graph"].bucket}/graph/spark-graph-analytics/run=*/" },
        ]
        Next = "RecordRunManifest"
      }]
      Default = "StageRecordsInvalid"
    }
    EmbedWorkInit = {
      Type       = "Pass"
      Result     = { iteration = 1 }
      ResultPath = "$.embedLoop"
      Next       = "EmbedWork"
    }
    EmbedWork = {
      Type           = "Task"
      Resource       = "arn:${local.partition}:states:::ecs:runTask.sync"
      TimeoutSeconds = local.task_bound.work + local.ecs_start_margin_seconds
      Parameters = merge(local.ecs_run_common, {
        TaskDefinition = aws_ecs_task_definition.pipeline["embed-work"].arn
        Overrides = {
          ContainerOverrides = [{ Name = "embed-work", "Command.$" = "States.Array(${local.cmd_work})" }]
        }
      })
      ResultPath = "$.lastTask"
      Retry      = local.ecs_retry
      Catch = [
        { ErrorEquals = ["States.TaskFailed"], ResultPath = "$.embedError", Next = "EmbedWorkExitCode" },
        { ErrorEquals = ["States.ALL"], ResultPath = "$.error", Next = "LoadStageFailed" },
      ]
      Next = "EmbedWorkExit"
    }
    # Success output: 0 -> drained, continue; 9 -> rerun loop; other -> failed; none -> missing.
    EmbedWorkExit = {
      Type = "Choice"
      Choices = [
        merge(local.exit_rules.task.code0, { Next = local.after_embed_work }),
        merge(local.exit_rules.task.code9, { Next = "EmbedWorkSessionsLeft" }),
        merge(local.exit_rules.task.present, { Next = "LoadStageFailed" }),
      ]
      Default = "TaskExitCodeMissing"
    }
    # States.TaskFailed path (kept): the cause is the stopped task's description as JSON.
    EmbedWorkExitCode = {
      Type       = "Pass"
      Parameters = { "task.$" = "States.StringToJson($.embedError.Cause)" }
      ResultPath = "$.embedExit"
      Next       = "EmbedWorkExited9"
    }
    EmbedWorkExited9 = {
      Type    = "Choice"
      Choices = [merge(local.exit_rules.cause.code9, { Next = "EmbedWorkSessionsLeft" })]
      Default = "LoadStageFailed"
    }
    EmbedWorkSessionsLeft = {
      Type    = "Choice"
      Choices = [{ Variable = "$.embedLoop.iteration", NumericLessThan = var.embed_work_max_iterations, Next = "EmbedWorkWait" }]
      Default = "EmbeddingIncomplete"
    }
    EmbedWorkWait = {
      Type    = "Wait"
      Seconds = var.embed_work_retry_wait_seconds
      Next    = "EmbedWorkNextSession"
    }
    EmbedWorkNextSession = {
      Type       = "Pass"
      Parameters = { "iteration.$" = "States.MathAdd($.embedLoop.iteration, 1)" }
      ResultPath = "$.embedLoop"
      Next       = "EmbedWork"
    }
    PipelineSucceeded = { Type = "Succeed" }
    PipelineFailed = {
      Type  = "Fail"
      Error = "ScholarChain.PipelineFailed"
      Cause = "An EMR stage failed; the cluster was terminated. See the EMR step logs under the logs bucket and the execution history."
    }
    StageRecordsInvalid = {
      Type  = "Fail"
      Error = "ScholarChain.StageRecordsInvalid"
      Cause = "The entity-resolution or Spark stage record under reports/pipeline/<execution>/ is missing, unreadable or not a SUCCEEDED pipeline-stage-record-v2 with a canonical run directory. No loader ran; the EMR cluster was terminated."
    }
    LoadStageFailed = {
      Type  = "Fail"
      Error = "ScholarChain.LoadStageFailed"
      Cause = "A loader or embedding task failed (non-zero exit, timeout or start failure). The EMR cluster was already terminated. See the task's log group under /scholarchain/<env>/ecs/pipeline-* and the execution history; every loader is idempotent, so a new approved run resumes. record-run-manifest exit 4: the Spark run is uncommitted or lacks provenance (nothing written); exit 8: the run ledger already holds a different manifest for the run (operator action; never overwritten)."
    }
    EmbeddingIncomplete = {
      Type  = "Fail"
      Error = "ScholarChain.EmbeddingIncomplete"
      Cause = "embed-work still exited 9 (stopped at a bound or messages in flight) after embed_work_max_iterations sessions. The queued work is kept; a new approved run continues it."
    }
    TaskExitCodeMissing = {
      Type  = "Fail"
      Error = "ScholarChain.TaskExitCodeMissing"
      Cause = "An ECS task returned without a numeric exit code in Containers[0].ExitCode or containers[0].exitCode, so its success cannot be confirmed. The EMR cluster was already terminated. See the execution history ($.lastTask) and the task's log group."
    }
    RunInputInvalid = {
      Type  = "Fail"
      Error = "ScholarChain.RunInputInvalid"
      Cause = "The execution input's neptuneLoad is missing or not a boolean, or is true while enable_neptune is false, or the input carries a mode that this deployment does not accept (the load-only mode needs enable_neptune and a run-* graphRunId). Nothing ran (no EMR cluster was created). scripts/run-bounded-pipeline.sh sets neptuneLoad from the approval record's neptune_load."
    }
  }

  pipeline_definition = {
    Comment        = "ScholarChain bounded pipeline: transient EMR cluster (Hadoop -> entity resolution -> Spark), then Fargate loaders and embeddings, and the opt-in Neptune load last. Input mode neptune-load-only (enable_neptune only) reruns only the neptune-load of the graph run that holds the Neptune lock."
    TimeoutSeconds = var.pipeline_timeout_minutes * 60
    StartAt        = "ValidateRunInput"
    States = merge(
      local.emr_states, local.record_states, local.loader_states, local.loader_exit_states,
      local.neptune_opt_in_states, local.check_and_embed_states, local.neptune_load_only_states
    )
  }
}

resource "aws_cloudwatch_log_group" "pipeline" {
  name              = "/aws/vendedlogs/states/${local.prefix}-pipeline"
  retention_in_days = var.log_retention_days
  kms_key_id        = aws_kms_key.data.arn
}

resource "aws_sfn_state_machine" "pipeline" {
  name       = local.state_machine_names["pipeline"]
  role_arn   = aws_iam_role.pipeline_states.arn
  type       = "STANDARD"
  definition = jsonencode(local.pipeline_definition)

  logging_configuration {
    log_destination = "${aws_cloudwatch_log_group.pipeline.arn}:*"
    # Execution data is the run input (Git SHA, attempt, adjudicator, neptuneLoad), EMR and ECS API results
    # (task descriptions with the command overrides, which hold run IDs, S3 URIs and bounds) and
    # the stage records; it holds no secret, and full history is the pipeline's audit trail.
    include_execution_data = true
    level                  = "ALL"
  }

  tracing_configuration {
    enabled = true
  }

  encryption_configuration {
    type                              = "CUSTOMER_MANAGED_KMS_KEY"
    kms_key_id                        = aws_kms_key.data.arn
    kms_data_key_reuse_period_seconds = 300
  }

  # Phase 14 repair 14: refuse at plan time what RunJobFlow would refuse at run time.
  lifecycle {
    precondition {
      condition     = local.emr_release_recorded && length(local.emr_application_violations) == 0
      error_message = "EMR release guard: release label ${var.emr_release_label} is ${local.emr_release_recorded ? "recorded" : "NOT recorded in local.emr_release_applications (record its DescribeReleaseLabel applications first)"}; applications not selectable on it: ${jsonencode(local.emr_application_violations)}."
    }
    # Phase 14 repair 19 (network.tf local.emr_egress_required): run p14-sample-04's cluster was
    # terminated after 31 min in bootstrap because its security groups had no egress.
    precondition {
      condition     = length(local.emr_egress_violations) == 0
      error_message = "EMR network guard: the EMR instance security groups lack required egress (group:rule): ${jsonencode(local.emr_egress_violations)}. aws_api_path needs enable_nat, or enable_interface_endpoints with interface endpoints for ${jsonencode(local.emr_node_endpoint_services)} (missing: ${jsonencode(local.emr_node_endpoints_missing)})."
    }
  }
}

# ---------------------------------------------------------------------------------------------
# Service rollback: one fixed-parameter UpdateService call. The deployment principal
# (release-deployer) starts it instead of holding ecs:UpdateService, because UpdateService has no
# IAM condition key for desiredCount. The Parameters block is the whole interface: Cluster is
# fixed to this stack's cluster, Service and TaskDefinition come from the input
# ({"service": "<name>", "taskDefinition": "<task definition ARN>"}), and no other field
# (DesiredCount, NetworkConfiguration, CapacityProviderStrategy, ...) can be set, so the desired
# count stays what Terraform declared. The role (iam.tf service_rollback_states) accepts, for each
# service, only task definitions of that service's own family (Phase 14 repair 33). Idle cost:
# none (Standard workflow, per transition).
# ---------------------------------------------------------------------------------------------
resource "aws_cloudwatch_log_group" "service_rollback" {
  name              = "/aws/vendedlogs/states/${local.prefix}-service-rollback"
  retention_in_days = var.log_retention_days
  kms_key_id        = aws_kms_key.data.arn
}

resource "aws_sfn_state_machine" "service_rollback" {
  name     = local.state_machine_names["service_rollback"]
  role_arn = aws_iam_role.service_rollback_states.arn
  type     = "STANDARD"
  definition = jsonencode({
    Comment        = "ScholarChain service rollback: UpdateService with a recorded task definition only."
    TimeoutSeconds = 300
    StartAt        = "UpdateTaskDefinitionOnly"
    States = {
      UpdateTaskDefinitionOnly = {
        Type     = "Task"
        Resource = "arn:${local.partition}:states:::aws-sdk:ecs:updateService"
        Parameters = {
          Cluster            = aws_ecs_cluster.main.arn
          "Service.$"        = "$.service"
          "TaskDefinition.$" = "$.taskDefinition"
        }
        ResultSelector = {
          "serviceArn.$"     = "$.Service.ServiceArn"
          "taskDefinition.$" = "$.Service.TaskDefinition"
          "desiredCount.$"   = "$.Service.DesiredCount"
        }
        End = true
      }
    }
  })

  logging_configuration {
    log_destination = "${aws_cloudwatch_log_group.service_rollback.arn}:*"
    # Execution data is a service name and a task definition ARN; no secret.
    include_execution_data = true
    level                  = "ALL"
  }

  tracing_configuration {
    enabled = true
  }

  encryption_configuration {
    type                              = "CUSTOMER_MANAGED_KMS_KEY"
    kms_key_id                        = aws_kms_key.data.arn
    kms_data_key_reuse_period_seconds = 300
  }
}

# ---------------------------------------------------------------------------------------------
# EventBridge: failures of the pipeline, of EMR clusters of this environment, and of ECS task
# launches and deployments go to the alert topic.
# ---------------------------------------------------------------------------------------------
locals {
  event_rules = {
    pipeline-failed = {
      description = "Bounded pipeline execution failed, timed out or was aborted"
      pattern = {
        source      = ["aws.states"]
        detail-type = ["Step Functions Execution Status Change"]
        detail = {
          status          = ["FAILED", "TIMED_OUT", "ABORTED"]
          stateMachineArn = [aws_sfn_state_machine.pipeline.arn]
        }
      }
    }
    emr-cluster-failed = {
      description = "An EMR cluster of this environment terminated with errors"
      pattern = {
        source      = ["aws.emr"]
        detail-type = ["EMR Cluster State Change"]
        detail = {
          state = ["TERMINATED_WITH_ERRORS"]
          name  = [{ prefix = local.prefix }]
        }
      }
    }
    ecs-task-failed-to-start = {
      description = "An ECS task of this environment failed to start"
      pattern = {
        source      = ["aws.ecs"]
        detail-type = ["ECS Task State Change"]
        detail = {
          clusterArn = [aws_ecs_cluster.main.arn]
          lastStatus = ["STOPPED"]
          stopCode   = ["TaskFailedToStart"]
        }
      }
    }
    ecs-deployment-failed = {
      description = "An ECS service deployment of this environment failed"
      pattern = {
        source      = ["aws.ecs"]
        detail-type = ["ECS Deployment State Change"]
        resources   = [{ prefix = "arn:${local.partition}:ecs:${local.region}:${local.account_id}:service/${aws_ecs_cluster.main.name}/" }]
        detail = {
          eventName = ["SERVICE_DEPLOYMENT_FAILED"]
        }
      }
    }
  }
}

resource "aws_cloudwatch_event_rule" "alerts" {
  for_each = local.event_rules

  name          = "${local.prefix}-${each.key}"
  description   = each.value.description
  event_pattern = jsonencode(each.value.pattern)
}

resource "aws_cloudwatch_event_target" "alerts" {
  for_each = local.event_rules

  rule      = aws_cloudwatch_event_rule.alerts[each.key].name
  target_id = "alerts-topic"
  arn       = aws_sns_topic.alerts.arn
}
