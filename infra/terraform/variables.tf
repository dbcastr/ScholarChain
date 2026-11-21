# Input variables. Environment values live in environments/<env>.tfvars (no secrets). Values that
# must never be committed (the alert e-mail address) have no default and are passed as TF_VAR_*.

# ---------------------------------------------------------------------------------------------
# Identity of the deployment
# ---------------------------------------------------------------------------------------------

variable "project" {
  description = "Project name; prefix of every resource name and the Project tag."
  type        = string
  default     = "scholarchain"

  validation {
    condition     = can(regex("^[a-z][a-z0-9-]{2,20}$", var.project))
    error_message = "project must be 3-21 lowercase letters, digits or hyphens."
  }
}

variable "environment" {
  description = "Environment name (human decision 2026-11-08: course)."
  type        = string

  validation {
    condition     = can(regex("^[a-z][a-z0-9-]{1,11}$", var.environment))
    error_message = "environment must be 2-12 lowercase letters, digits or hyphens."
  }
}

variable "region" {
  description = "AWS Region (human decision 2026-11-08: us-east-1)."
  type        = string
  default     = "us-east-1"
}

variable "allowed_account_ids" {
  description = "Account IDs the provider may act on. Set to the approved account before any apply; scripts/deploy.sh refuses an empty list."
  type        = list(string)
  default     = []

  validation {
    condition     = alltrue([for a in var.allowed_account_ids : can(regex("^[0-9]{12}$", a))])
    error_message = "allowed_account_ids entries must be 12-digit account IDs."
  }
}

variable "owner" {
  description = "Owner tag value (a team or role name, not a personal e-mail)."
  type        = string
  default     = "scholarchain-course-team"
}

variable "cost_center" {
  description = "CostCenter tag value."
  type        = string
  default     = "cs441-course"
}

variable "repository" {
  description = "Repository tag value."
  type        = string
  default     = "ScholarChain"
}

# ---------------------------------------------------------------------------------------------
# Cost and safety
# ---------------------------------------------------------------------------------------------

variable "budget_limit_usd" {
  description = "Monthly AWS Budget limit in USD (human decision 2026-11-08: 25)."
  type        = number
  default     = 25

  validation {
    condition     = var.budget_limit_usd > 0 && var.budget_limit_usd <= 500
    error_message = "budget_limit_usd must be in (0, 500]."
  }
}

variable "budget_notification_email" {
  description = "Address that receives budget and alarm notifications. No default; pass as TF_VAR_budget_notification_email. Never commit it."
  type        = string
  sensitive   = true

  validation {
    condition     = can(regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$", var.budget_notification_email))
    error_message = "budget_notification_email must be an e-mail address."
  }
}

variable "activate_cost_allocation_tags" {
  description = "Activate the Project and Environment cost-allocation tags (works only in a management or standalone account; course member accounts usually cannot)."
  type        = bool
  default     = false
}

variable "cleanup_mode" {
  description = "Explicit cleanup mode. false: deletion protection on DynamoDB, Neptune, the ALB and S3 bucket policies; no force-destroy. true: protections are lifted so scripts/cleanup.sh can destroy the course environment. Only a human sets it, and only through scripts/cleanup.sh."
  type        = bool
  default     = false
}

variable "log_retention_days" {
  description = "CloudWatch Logs retention for every ScholarChain log group (storage is about USD 0.03/GB-month; ingestion, not retention, dominates the cost)."
  type        = number
  default     = 365

  validation {
    condition     = contains([7, 14, 30, 60, 90, 120, 150, 180, 365], var.log_retention_days)
    error_message = "log_retention_days must be a CloudWatch Logs retention value between 7 and 365."
  }
}

variable "s3_log_expiration_days" {
  description = "Days after which objects in the logs and access-logs buckets expire."
  type        = number
  default     = 90
}

variable "noncurrent_version_expiration_days" {
  description = "Days after which noncurrent S3 object versions expire (bounded storage cost)."
  type        = number
  default     = 30
}

# ---------------------------------------------------------------------------------------------
# Expensive-tier toggles (all off in the course defaults; each is a reviewed variable change)
# ---------------------------------------------------------------------------------------------

variable "enable_nat" {
  description = "Create one NAT gateway (USD 0.045/h plus USD 0.045/GB, us-east-1 Price List). Required for egress to services without a VPC endpoint."
  type        = bool
  default     = false
}

variable "enable_interface_endpoints" {
  description = "Create the interface VPC endpoints in var.interface_endpoint_services (USD 0.01/h per endpoint per subnet)."
  type        = bool
  default     = false
}

variable "enable_services" {
  description = "Create the six ECS services and the Cloud Map namespace. Task definitions always exist; services run var.service_desired_counts tasks."
  type        = bool
  default     = false
}

variable "enable_ingress" {
  description = "Create the internet-facing HTTPS Application Load Balancer for the five APIs (requires enable_services, api_domain_name and api_hosted_zone_name: the listener uses the Terraform-managed, DNS-validated certificate of dns.tf)."
  type        = bool
  default     = false
}

variable "enable_neptune" {
  description = "Create the Neptune cluster and its instances."
  type        = bool
  default     = false
}

variable "enable_emr" {
  description = "Create a standing EMR cluster with an idle auto-termination policy. Bounded pipeline runs do not need it: the Step Functions state machine creates and terminates a transient cluster per run."
  type        = bool
  default     = false
}

variable "enable_flow_logs" {
  description = "VPC flow logs to the access-logs bucket (near-zero cost for an idle VPC)."
  type        = bool
  default     = true
}

# ---------------------------------------------------------------------------------------------
# Network
# ---------------------------------------------------------------------------------------------

variable "vpc_cidr" {
  description = "VPC CIDR block."
  type        = string
  default     = "10.40.0.0/16"
}

variable "availability_zone_ids" {
  description = "Availability Zone IDs (account-independent) of the subnets, in subnet order. Pinned by ID so a new AZ in the Region can never reorder subnets and force replacements."
  type        = list(string)
  default     = ["use1-az1", "use1-az2"]

  validation {
    condition     = length(var.availability_zone_ids) >= 2 && length(var.availability_zone_ids) <= 3 && length(distinct(var.availability_zone_ids)) == length(var.availability_zone_ids)
    error_message = "availability_zone_ids must list 2 or 3 distinct zone IDs."
  }
}

variable "interface_endpoint_services" {
  description = "Interface endpoint service suffixes (com.amazonaws.<region>.<suffix>) created when enable_interface_endpoints is true. The default list is what Fargate tasks and EMR need without a NAT gateway."
  type        = list(string)
  default = [
    "ecr.api",
    "ecr.dkr",
    "logs",
    "secretsmanager",
    "sqs",
    "sts",
    "kms",
    "bedrock-runtime",
    "s3vectors",
    "elasticmapreduce",
    "monitoring",
  ]
}

variable "interface_endpoint_subnet_count" {
  description = "Number of private application subnets that receive an endpoint network interface (1 halves the hourly cost; 2 survives an AZ outage)."
  type        = number
  default     = 1

  validation {
    condition     = var.interface_endpoint_subnet_count >= 1 && var.interface_endpoint_subnet_count <= 3
    error_message = "interface_endpoint_subnet_count must be 1-3."
  }
}

# Phase 14 repair 27: the allowed client CIDR is personal data (the operator's address) and the
# repository is public, so no committed file holds it. It comes ONLY from the environment as
# TF_VAR_ingress_allowed_cidrs (for example '["<address>/32"]'), like budget_notification_email:
# scripts/plan.sh refuses an environment variable file that assigns it, and refuses an empty or
# unset value while enable_ingress is true (scripts/lib/ingress.sh). sensitive = true keeps the
# value out of Terraform's own rendering of this variable. The ALB rule (network.tf) keys its
# instances by the CIDR string, so the instance address carries the value: the scripts filter it
# from plan.log, plan.txt, apply.log and the cleanup logs (sc_redact_ingress, which also hides
# IPv4 literals in alb_https contexts that are not in the environment, such as an old CIDR), then
# plan.sh scans for a trace (exit 31) and deploy.sh and cleanup.sh scrub their evidence files
# (network.tf comment). The toggle guards (locals.tf) refuse enable_ingress with an empty list.
variable "ingress_allowed_cidrs" {
  description = "Client CIDR blocks allowed to reach the ALB on 443. Sensitive: pass only as TF_VAR_ingress_allowed_cidrs, never in a committed file. Required (non-empty) when enable_ingress is true; with enable_ingress false an empty list means no client rule."
  type        = list(string)
  default     = []
  sensitive   = true

  # A prefix-length floor instead of a literal 0.0.0.0/0 check: split prefixes such as 0.0.0.0/1
  # plus 128.0.0.0/1 would otherwise open the listener to the internet. /16 is the widest block a
  # reviewed client network (for example a campus range) needs; at most 8 blocks; each block must
  # be canonical (no host bits), so the reviewed text is the effective range.
  validation {
    condition = length(var.ingress_allowed_cidrs) <= 8 && alltrue([
      for c in var.ingress_allowed_cidrs :
      can(cidrnetmask(c)) && can(regex("^[0-9.]+/[0-9]+$", c)) &&
      try(tonumber(split("/", c)[1]) >= 16, false) &&
      try(cidrhost(c, 0) == split("/", c)[0], false)
    ])
    error_message = "ingress_allowed_cidrs: at most 8 canonical IPv4 CIDR blocks, each /16 or narrower (0.0.0.0/0 and split equivalents such as 0.0.0.0/1 are rejected)."
  }
}

# ---------------------------------------------------------------------------------------------
# API hostname (dns.tf). The domain and its public hosted zone are human-owned and outside
# Terraform; these two values only name them. Both empty: no certificate, no DNS record, and
# enable_ingress is refused.
# ---------------------------------------------------------------------------------------------

variable "api_hosted_zone_name" {
  description = "Name of the existing, human-owned public Route 53 hosted zone (no trailing dot) that holds the API hostname. Read with a data source; Terraform never creates, imports or deletes it. Empty disables the certificate and DNS records."
  type        = string
  default     = ""

  validation {
    condition = var.api_hosted_zone_name == "" || (
      length(var.api_hosted_zone_name) <= 253 &&
      can(regex("^([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$", var.api_hosted_zone_name))
    )
    error_message = "api_hosted_zone_name must be empty or a lowercase DNS name without a trailing dot (for example example.org)."
  }
}

variable "api_domain_name" {
  description = "API hostname: the name the ACM certificate is issued for (DNS-validated in api_hosted_zone_name) and, with enable_ingress, the alias record to the ALB. The API base URL is https://<api_domain_name>. At most 64 characters: it is the certificate's DomainName (Common Name), which ACM RequestCertificate limits to 64 octets including periods (RFC 5280; https://docs.aws.amazon.com/acm/latest/APIReference/API_RequestCertificate.html). Empty disables the certificate and DNS records."
  type        = string
  default     = ""

  # The 64-octet bound is checked here so a longer name fails the plan, not RequestCertificate in
  # the middle of an apply (review-report-01 finding 3).
  validation {
    condition = var.api_domain_name == "" || (
      length(var.api_domain_name) <= 64 &&
      can(regex("^([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$", var.api_domain_name)) &&
      var.api_hosted_zone_name != "" &&
      (var.api_domain_name == var.api_hosted_zone_name || endswith(var.api_domain_name, ".${var.api_hosted_zone_name}"))
    )
    error_message = "api_domain_name must be empty or a lowercase DNS name of at most 64 characters (ACM's limit for a certificate's first domain name; no wildcard, no trailing dot) inside api_hosted_zone_name, which must then be set too."
  }
}

# Pipeline inputs: no variable. The Hadoop input root is the raw bucket root and the dblp DTD
# directory is the dblp snapshot prefix of hadoop.snapshots.dblp in the deployment configuration
# (decision D2, raw-layout-v1; locals.tf runtime_environment and config.tf).

# ---------------------------------------------------------------------------------------------
# DynamoDB
# ---------------------------------------------------------------------------------------------

variable "dynamodb_max_read_request_units" {
  description = "On-demand maximum read request units per table and per GSI (a hard cost bound; requests above it are throttled)."
  type        = number
  default     = 400

  validation {
    condition     = var.dynamodb_max_read_request_units >= 1 && var.dynamodb_max_read_request_units <= 1000 && floor(var.dynamodb_max_read_request_units) == var.dynamodb_max_read_request_units
    error_message = "dynamodb_max_read_request_units must be an integer 1-1000; a higher cap is an expensive scale change made in a reviewed diff."
  }
}

variable "dynamodb_max_write_request_units" {
  description = "On-demand maximum write request units per table and per GSI."
  type        = number
  default     = 400

  validation {
    condition     = var.dynamodb_max_write_request_units >= 1 && var.dynamodb_max_write_request_units <= 1000 && floor(var.dynamodb_max_write_request_units) == var.dynamodb_max_write_request_units
    error_message = "dynamodb_max_write_request_units must be an integer 1-1000; a higher cap is an expensive scale change made in a reviewed diff."
  }
}

# ---------------------------------------------------------------------------------------------
# S3 Vectors (values from modules/core/src/test/resources/scholarchain/core/config/
# scholarchain-config-v1.example.yaml `s3Vectors`, and modules/storage/.../vectors/VectorModel.scala)
# ---------------------------------------------------------------------------------------------

variable "vector_dimension" {
  description = "Embedding dimension of every vector index (s3Vectors.dimension; Titan Text Embeddings V2 supports 256, 512, 1024)."
  type        = number
  default     = 1024

  validation {
    condition     = contains([256, 512, 1024], var.vector_dimension)
    error_message = "vector_dimension must be 256, 512 or 1024 (EmbeddingModelVersion.TitanTextV2.supportedDimensions)."
  }
}

variable "vector_distance_metric" {
  description = "Distance metric of every vector index (s3Vectors.distanceMetric)."
  type        = string
  default     = "cosine"

  validation {
    condition     = contains(["cosine", "euclidean"], var.vector_distance_metric)
    error_message = "vector_distance_metric must be cosine or euclidean (core VectorDistanceMetric)."
  }
}

variable "vector_indexes" {
  description = "Logical index -> versioned index name (s3Vectors.indexes). Changing a name creates a new index; the old one is destroyed only through a reviewed plan."
  type        = map(string)
  default = {
    researchers       = "researcher-profile-v1"
    communities       = "collaboration-community-v1"
    abstracts         = "paper-abstract-v1"
    paths             = "collaboration-path-v1"
    topicInstitutions = "topic-institution-summary-v1"
  }

  validation {
    condition     = alltrue([for n in values(var.vector_indexes) : can(regex("^[a-z0-9][a-z0-9-]{1,59}-v[1-9][0-9]*$", n))])
    error_message = "vector index names must be versioned (name-vN), lowercase, 3-63 characters."
  }
}

# ---------------------------------------------------------------------------------------------
# Bedrock models
# ---------------------------------------------------------------------------------------------

variable "embedding_model_id" {
  description = "Embedding model ID (models.embeddingModel). Default from modules/rag/.../embedding/EmbeddingModelVersion.scala (Titan Text Embeddings V2)."
  type        = string
  default     = "amazon.titan-embed-text-v2:0"
}

# Human decision D3 (2026-11-10): Claude Haiku 4.5 for synthesis and verification. Bedrock
# ListFoundationModels in us-east-1 (read-only, 2026-11-10) lists
# anthropic.claude-haiku-4-5-20251001-v1:0 with inferenceTypesSupported = [INFERENCE_PROFILE]
# only, so it is invoked through the US geographic inference profile, which ListInferenceProfiles
# shows routing to us-east-1, us-east-2 and us-west-2. The core configuration requires all three
# model placeholders in every runtime (the whole document is resolved), so these are never empty.
variable "synthesis_model_id" {
  description = "Answer-synthesis model or inference-profile ID (models.synthesisModel). D3: Claude Haiku 4.5 through the US inference profile."
  type        = string
  default     = "us.anthropic.claude-haiku-4-5-20251001-v1:0"

  validation {
    condition     = can(regex("^[a-z0-9-]+(\\.[a-z0-9-]+)+(:[0-9]+)?$", var.synthesis_model_id))
    error_message = "synthesis_model_id must be a Bedrock model or inference-profile ID."
  }
}

variable "verification_model_id" {
  description = "Claim-verification model or inference-profile ID (models.verificationModel). Required by the configuration contract but not invoked at runtime (rag verification is deterministic); D3 sets it to the synthesis model."
  type        = string
  default     = "us.anthropic.claude-haiku-4-5-20251001-v1:0"

  validation {
    condition     = can(regex("^[a-z0-9-]+(\\.[a-z0-9-]+)+(:[0-9]+)?$", var.verification_model_id))
    error_message = "verification_model_id must be a Bedrock model or inference-profile ID."
  }
}

variable "inference_profile_regions" {
  description = "Destination Regions of each geographic inference-profile prefix used by a model ID above (the foundation model is granted in each, through the profile only). us: observed with bedrock ListInferenceProfiles in us-east-1 on 2026-11-10 for us.anthropic.claude-haiku-4-5-20251001-v1:0."
  type        = map(list(string))
  default = {
    us = ["us-east-1", "us-east-2", "us-west-2"]
  }
}

# ---------------------------------------------------------------------------------------------
# Runtime compute
# ---------------------------------------------------------------------------------------------

variable "image_tag" {
  description = "Immutable services image tag: the 40-hex Git commit SHA built by `sbt dockerLocal`. scripts/plan.sh passes the current HEAD."
  type        = string

  validation {
    condition     = can(regex("^[0-9a-f]{40}$", var.image_tag))
    error_message = "image_tag must be a 40-character lowercase Git SHA (never a mutable tag or a -dirty build)."
  }
}

variable "emr_standing_code_version" {
  description = "Release (40-hex Git SHA under releases/<sha>/ in the artifacts bucket) that the optional standing EMR cluster installs. Required when enable_emr is true. Deliberately separate from image_tag: bootstrap arguments force replacement of aws_emr_cluster, so changing this value replaces the standing cluster (see emr.tf)."
  type        = string
  default     = ""

  validation {
    condition     = var.emr_standing_code_version == "" || can(regex("^[0-9a-f]{40}$", var.emr_standing_code_version))
    error_message = "emr_standing_code_version must be empty or a 40-character lowercase Git SHA."
  }
}

variable "services_config_file" {
  description = "Path of the deployment configuration inside the services image (SCHOLARCHAIN_CONFIG_FILE of every task definition). build-engineer copies infra/config/scholarchain-config-<env>.yaml there (decision D1)."
  type        = string
  default     = "/opt/scholarchain/config/scholarchain-config.yaml"
}

variable "services_graph_run_id" {
  description = "Graph run the services serve (SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID; a core RunId run-<64 hex>). Required when enable_services is true. Pipeline runtimes never get it (locals.tf pipeline_environment)."
  type        = string
  default     = ""

  validation {
    condition     = var.services_graph_run_id == "" || can(regex("^run-[0-9a-f]{64}$", var.services_graph_run_id))
    error_message = "services_graph_run_id must be empty or a RunId (run-<64 lowercase hex>)."
  }
}

variable "services_er_run_id" {
  description = "Entity-resolution run the services serve (SCHOLARCHAIN_SERVICES_ER_RUN_ID; a core RunId run-<64 hex>). Required when enable_services is true."
  type        = string
  default     = ""

  validation {
    condition     = var.services_er_run_id == "" || can(regex("^run-[0-9a-f]{64}$", var.services_er_run_id))
    error_message = "services_er_run_id must be empty or a RunId (run-<64 lowercase hex>)."
  }
}

variable "service_desired_counts" {
  description = "Desired task count per service. Course default 0 (no idle Fargate cost). A change is an expensive scale change: reviewed plan plus human approval."
  type        = map(number)
  default = {
    query-api    = 0
    jobs-api     = 0
    evidence-api = 0
    graph-api    = 0
    explain-api  = 0
    query-worker = 0
  }
}

variable "max_tasks_per_service" {
  description = "Upper bound on any service's desired count (enforced by the toggle guards in locals.tf)."
  type        = number
  default     = 2

  validation {
    condition     = var.max_tasks_per_service >= 1 && var.max_tasks_per_service <= 4 && floor(var.max_tasks_per_service) == var.max_tasks_per_service
    error_message = "max_tasks_per_service must be an integer 1-4; raising this bound is an expensive scale change made in a reviewed diff."
  }
}

# ECS service autoscaling (autoscaling.tf; query-api and graph-api: [min, max] while their count is
# above 0). Raising the maximum is an expensive scale change (reviewed plan plus human approval).
variable "service_autoscaling_min_tasks" {
  description = "Minimum task count of an autoscaled service (count above 0 and enable_ingress). A scaled service's service_desired_counts value must be 0 (target held at min = max = 0) or within [min, max] (toggle guards)."
  type        = number
  default     = 1

  validation {
    condition     = var.service_autoscaling_min_tasks >= 1 && var.service_autoscaling_min_tasks <= 4 && floor(var.service_autoscaling_min_tasks) == var.service_autoscaling_min_tasks
    error_message = "service_autoscaling_min_tasks must be an integer 1-4 (a scaled service is taken to 0 through service_desired_counts, never through this minimum)."
  }
}

variable "service_autoscaling_max_tasks" {
  description = "Maximum task count of an autoscaled service (at most max_tasks_per_service, at least service_autoscaling_min_tasks; toggle guards)."
  type        = number
  default     = 2

  validation {
    condition     = var.service_autoscaling_max_tasks >= 1 && var.service_autoscaling_max_tasks <= 4 && floor(var.service_autoscaling_max_tasks) == var.service_autoscaling_max_tasks
    error_message = "service_autoscaling_max_tasks must be an integer 1-4; raising it is an expensive scale change made in a reviewed diff."
  }
}

variable "service_autoscaling_request_target" {
  description = "Target of the request policy: ALB requests per task per minute, FILL(RequestCountPerTarget, 0) (scale-out and scale-in; autoscaling.tf). The services' requests are I/O-bound and take seconds (Bedrock), so a low target is deliberate."
  type        = number
  default     = 10

  validation {
    condition     = var.service_autoscaling_request_target >= 1 && var.service_autoscaling_request_target <= 1000
    error_message = "service_autoscaling_request_target must be 1-1000 requests per task per minute."
  }
}

variable "service_autoscaling_cpu_target" {
  description = "Target average CPU utilization (%) of the CPU policy: a second scale-out trigger, and a second condition for scale-in (both policies must be ready)."
  type        = number
  default     = 60

  validation {
    condition     = var.service_autoscaling_cpu_target >= 10 && var.service_autoscaling_cpu_target <= 90
    error_message = "service_autoscaling_cpu_target must be 10-90 (%)."
  }
}

variable "service_autoscaling_scale_out_cooldown_seconds" {
  description = "Scale-out cooldown of both policies (seconds)."
  type        = number
  default     = 60

  validation {
    condition     = var.service_autoscaling_scale_out_cooldown_seconds >= 0 && var.service_autoscaling_scale_out_cooldown_seconds <= 3600 && floor(var.service_autoscaling_scale_out_cooldown_seconds) == var.service_autoscaling_scale_out_cooldown_seconds
    error_message = "service_autoscaling_scale_out_cooldown_seconds must be an integer 0-3600."
  }
}

variable "service_autoscaling_scale_in_cooldown_seconds" {
  description = "Scale-in cooldown of both policies (seconds). Short enough that a scale-in falls inside an experiment's metric tail."
  type        = number
  default     = 300

  validation {
    condition     = var.service_autoscaling_scale_in_cooldown_seconds >= 0 && var.service_autoscaling_scale_in_cooldown_seconds <= 3600 && floor(var.service_autoscaling_scale_in_cooldown_seconds) == var.service_autoscaling_scale_in_cooldown_seconds
    error_message = "service_autoscaling_scale_in_cooldown_seconds must be an integer 0-3600."
  }
}

# Experiment runner (iam.tf experiment_operator, output experiment_bedrock_quota_codes).
variable "experiment_bedrock_quota_codes" {
  description = "Amazon Bedrock Service Quotas codes that scripts/run-experiment.sh reads (GetServiceQuota, read-only) into query-load runs' resourceLimits. Default: L-CCA5DF70, 'Cross-region model inference requests per minute for Anthropic Claude Haiku 4.5' (the synthesis model; observed 2026-11-19, applied value 10 in this account). Change it together with the synthesis model."
  type        = list(string)
  default     = ["L-CCA5DF70"]

  validation {
    condition     = length(var.experiment_bedrock_quota_codes) <= 5 && alltrue([for c in var.experiment_bedrock_quota_codes : can(regex("^L-[0-9A-F]{8}$", c))])
    error_message = "experiment_bedrock_quota_codes holds at most 5 Service Quotas codes of the form L-XXXXXXXX (upper-case hex)."
  }
}

# API latency alarms (observability.tf aws_cloudwatch_metric_alarm.api_latency_p95).
variable "api_latency_p95_threshold_seconds" {
  description = "p95 ALB TargetResponseTime (seconds) above which an API's latency alarm fires (3 of 5 one-minute periods). query-api's synchronous deadline is operations.synchronousDeadlineMs 21000 of the configuration."
  type        = map(number)
  default = {
    query-api    = 20
    jobs-api     = 2
    evidence-api = 2
    graph-api    = 2
    explain-api  = 2
  }

  validation {
    condition     = alltrue([for k, v in var.api_latency_p95_threshold_seconds : contains(["query-api", "jobs-api", "evidence-api", "graph-api", "explain-api"], k) && v > 0 && v <= 120])
    error_message = "api_latency_p95_threshold_seconds keys must be API service names and each value 0-120 seconds (the ALB idle timeout is 130 s)."
  }
}

variable "service_cpu" {
  description = "Fargate CPU units per task, per service."
  type        = map(number)
  default = {
    query-api    = 512
    jobs-api     = 256
    evidence-api = 256
    graph-api    = 512
    explain-api  = 256
    query-worker = 512
  }

  validation {
    condition     = alltrue([for k, v in var.service_cpu : contains([256, 512, 1024], v)])
    error_message = "service_cpu values must be 256, 512 or 1024 CPU units (more than 1 vCPU per task is an expensive scale change)."
  }
}

variable "service_memory" {
  description = "Fargate memory (MiB) per task, per service."
  type        = map(number)
  default = {
    query-api    = 1024
    jobs-api     = 512
    evidence-api = 512
    graph-api    = 1024
    explain-api  = 512
    query-worker = 1024
  }

  validation {
    condition     = alltrue([for k, v in var.service_memory : v >= 512 && v <= 4096 && v % 512 == 0])
    error_message = "service_memory values must be 512-4096 MiB in steps of 512 (the Fargate range for at most 1 vCPU)."
  }
}

variable "ecr_keep_images" {
  description = "Number of tagged images the ECR lifecycle policy keeps (older ones expire; rollback needs at least the previous release)."
  type        = number
  default     = 10
}

# ---------------------------------------------------------------------------------------------
# Neptune
# ---------------------------------------------------------------------------------------------

variable "neptune_engine_version" {
  description = "Neptune engine version (1.4.8.1 is the newest neptune1.4 version listed by DescribeDBEngineVersions in us-east-1 on 2026-11-08)."
  type        = string
  default     = "1.4.8.1"
}

variable "neptune_parameter_group_family" {
  description = "Parameter group family matching neptune_engine_version."
  type        = string
  default     = "neptune1.4"
}

variable "neptune_serverless" {
  description = "Use Neptune Serverless (db.serverless) instead of a provisioned instance class."
  type        = bool
  default     = false
}

variable "neptune_instance_class" {
  description = "Provisioned instance class (db.t4g.medium: USD 0.093/h Standard, us-east-1 Price List; orderable for 1.4.8.1)."
  type        = string
  default     = "db.t4g.medium"
}

variable "neptune_serverless_min_ncu" {
  description = "Serverless minimum capacity (NCU)."
  type        = number
  default     = 1
}

variable "neptune_serverless_max_ncu" {
  description = "Serverless maximum capacity (NCU); bounds cost."
  type        = number
  default     = 4

  validation {
    condition     = var.neptune_serverless_max_ncu <= 16
    error_message = "neptune_serverless_max_ncu above 16 is an expensive scale change; raise this bound in a reviewed diff."
  }
}

variable "neptune_reader_count" {
  description = "Read replicas in addition to the writer (0: the reader endpoint resolves to the writer)."
  type        = number
  default     = 0

  validation {
    condition     = var.neptune_reader_count >= 0 && var.neptune_reader_count <= 1
    error_message = "neptune_reader_count must be 0 or 1 in this environment."
  }
}

variable "neptune_backup_retention_days" {
  description = "Automated backup retention."
  type        = number
  default     = 7
}

variable "neptune_query_timeout_ms" {
  description = "Cluster-wide neptune_query_timeout (ms). The services bound each query at neptune.queryTimeoutMs (5000 in the example config); this is a server-side backstop."
  type        = number
  default     = 20000
}

# ---------------------------------------------------------------------------------------------
# EMR (release from project/Versions.scala: emr-spark-8.1.0, Hadoop 3.4.2, Spark 4.1.1, Scala 2.13)
# ---------------------------------------------------------------------------------------------

variable "emr_release_label" {
  description = "EMR release label. Must match project/Versions.scala (ListReleaseLabels in us-east-1 returned emr-spark-8.1.0 on 2026-11-08) and must have an entry in local.emr_release_applications (workflow.tf), recorded from DescribeReleaseLabel; the pipeline state machine's precondition refuses any other label."
  type        = string
  default     = "emr-spark-8.1.0"
}

# Phase 14 repair 14: emr-spark-8.1.0 is an application-specific release whose selectable
# applications are AmazonCloudWatchAgent, JupyterEnterpriseGateway, Livy and Spark only
# (DescribeReleaseLabel, us-east-1, 2026-11-17); RunJobFlow refused [Hadoop, Spark] in pipeline run
# p14-sample-02. Hadoop 3.4.2 (hadoop CLI, MapReduce, YARN, HDFS) is installed as components, not
# as a selectable application (infra/terraform/README.md "EMR release and applications").
variable "emr_applications" {
  description = "Applications of the transient pipeline cluster and the standing cluster. Every name must be selectable on var.emr_release_label (local.emr_release_applications); the pipeline state machine's precondition refuses a plan otherwise."
  type        = list(string)
  default     = ["Spark"]

  validation {
    condition     = length(var.emr_applications) > 0 && length(distinct(var.emr_applications)) == length(var.emr_applications) && contains(var.emr_applications, "Spark")
    error_message = "emr_applications must be a non-empty list of distinct names that includes Spark (the Spark stage needs it)."
  }
}

variable "emr_instance_type" {
  description = "Instance type of primary, core and task nodes (m5.xlarge: EC2 USD 0.192/h + EMR USD 0.048/h, us-east-1 Price List)."
  type        = string
  default     = "m5.xlarge"
}

variable "emr_core_count" {
  description = "Core nodes at cluster start."
  type        = number
  default     = 1
}

variable "emr_max_capacity_instances" {
  description = "Managed scaling maximum, in instances (primary excluded). Bounded default capacity."
  type        = number
  default     = 3

  validation {
    condition     = var.emr_max_capacity_instances >= 1 && var.emr_max_capacity_instances <= 6
    error_message = "emr_max_capacity_instances above 6 is an expensive scale change; raise this bound in a reviewed diff."
  }
}

variable "emr_allow_spot_task_capacity" {
  description = "Let managed scaling add Spot task nodes above the on-demand core capacity. Task nodes hold no HDFS data, and YARN reruns tasks lost with a reclaimed node, so a Spot loss costs time, not data."
  type        = bool
  default     = false
}

variable "emr_ebs_size_gb" {
  description = "gp3 EBS volume per node (GiB). Bounded: 7 nodes x 128 GiB is about USD 0.10/h of gp3 (estimate, USD 0.08 per GB-month)."
  type        = number
  default     = 64

  validation {
    condition     = var.emr_ebs_size_gb == floor(var.emr_ebs_size_gb) && var.emr_ebs_size_gb >= 32 && var.emr_ebs_size_gb <= 128
    error_message = "emr_ebs_size_gb must be an integer of 32-128 GiB; a larger volume is an expensive scale change made in a reviewed diff."
  }
}

variable "emr_idle_timeout_seconds" {
  description = "Auto-termination after this much idle time (standing and transient clusters). It bounds the idle tail of a cluster left by a timed-out execution: at the largest validated size (primary plus 6 m5.xlarge, about USD 1.80/h) 2 hours cost about USD 3.60 (estimate)."
  type        = number
  default     = 3600

  validation {
    condition     = var.emr_idle_timeout_seconds == floor(var.emr_idle_timeout_seconds) && var.emr_idle_timeout_seconds >= 600 && var.emr_idle_timeout_seconds <= 7200
    error_message = "emr_idle_timeout_seconds must be an integer of 600-7200 (10 minutes to 2 hours); a longer idle tail is an expensive scale change made in a reviewed diff."
  }
}

variable "pipeline_timeout_minutes" {
  description = "Hard timeout of one bounded pipeline execution (Step Functions TimeoutSeconds, 10-720), a backstop above the per-stage bounds; the toggle guards require it to cover their sum plus the RunTask start-failure retry waits of every ECS launch (576 minutes with the course defaults, 629 with Neptune). scripts/run-bounded-pipeline.sh waits 660 minutes by default (--max-wait-minutes), above this default. EMR billing is bounded separately by emr_stage_timeout_minutes, because the cluster is terminated before the loader and embedding stages, which run on Fargate (about USD 0.05-0.06 per task-hour)."
  type        = number
  default     = 640

  validation {
    condition     = var.pipeline_timeout_minutes >= 10 && var.pipeline_timeout_minutes <= 720
    error_message = "pipeline_timeout_minutes must be 10-720."
  }
}

variable "emr_stage_timeout_minutes" {
  description = "Timeout of each of the three EMR steps (Hadoop, entity resolution, Spark). A step that reaches it fails the execution and the cluster is terminated, so EMR billing for one run is bounded by about 3 times this value plus cluster start and termination."
  type        = number
  default     = 60

  validation {
    condition     = var.emr_stage_timeout_minutes == floor(var.emr_stage_timeout_minutes) && var.emr_stage_timeout_minutes >= 10 && var.emr_stage_timeout_minutes <= 240
    error_message = "emr_stage_timeout_minutes must be an integer of 10-240; a longer EMR step is an expensive scale change made in a reviewed diff."
  }
}

# ---------------------------------------------------------------------------------------------
# Loader and embedding stages of the pipeline (ECS RunTask on Fargate after the EMR cluster is
# terminated). Flags and bounds from the entry-point interfaces of
# scholarchain.storage.cli.StorageLoaderMain and scholarchain.rag.cli.RagEmbeddingMain (Phase 12
# agent reports 06 and 07). Every value is a hard bound; raising one is a reviewed change.
# ---------------------------------------------------------------------------------------------

variable "loader_task_timeout_seconds" {
  description = "In-container wall-clock bound of metrics-load and name-index-load (their interface bound is 'minutes, bounded by maxRecords and retry')."
  type        = number
  default     = 1800

  validation {
    condition     = var.loader_task_timeout_seconds == floor(var.loader_task_timeout_seconds) && var.loader_task_timeout_seconds >= 300 && var.loader_task_timeout_seconds <= 7200
    error_message = "loader_task_timeout_seconds must be an integer of 300-7200."
  }
}

variable "record_manifest_task_timeout_seconds" {
  description = "In-container wall-clock bound of record-run-manifest (pipeline state RecordRunManifest). The command makes at most 3 S3 GETs (each capped at 4 MiB) and 3 DynamoDB calls (1 PutItem, at most 2 GetItems), so a normal run takes seconds of JVM start plus sub-second calls. 300 s also covers two calls that each exhaust the course configuration's own budget (storageRuntime.retry.maxElapsedMs 60 s plus one last attempt of http.apiCallTimeoutMs 60 s, about 120 s per call); a longer stall is a sustained outage, where ending the stage (exit 124, LoadStageFailed) is the intended result and a rerun is safe (put-if-absent; an identical replay exits 0). 780 s or more would let every call exhaust its own budget, so a store failure surfaces as exit 5 instead of 124."
  type        = number
  default     = 300

  validation {
    condition     = var.record_manifest_task_timeout_seconds == floor(var.record_manifest_task_timeout_seconds) && var.record_manifest_task_timeout_seconds >= 120 && var.record_manifest_task_timeout_seconds <= 900
    error_message = "record_manifest_task_timeout_seconds must be an integer of 120-900."
  }
}

variable "loader_max_rejects" {
  description = "--max-rejects of every loader except record-run-manifest (which has no such flag) and of embed-enqueue: rejected records (for example a row without provenance) above it fail the stage. 0: any rejected record fails the run."
  type        = number
  default     = 0

  validation {
    condition     = var.loader_max_rejects == floor(var.loader_max_rejects) && var.loader_max_rejects >= 0 && var.loader_max_rejects <= 10000
    error_message = "loader_max_rejects must be an integer of 0-10000."
  }
}

variable "name_index_max_ids_per_list" {
  description = "--max-ids-per-list of name-index-load (1-1000)."
  type        = number
  default     = 100

  validation {
    condition     = var.name_index_max_ids_per_list == floor(var.name_index_max_ids_per_list) && var.name_index_max_ids_per_list >= 1 && var.name_index_max_ids_per_list <= 1000
    error_message = "name_index_max_ids_per_list must be an integer of 1-1000."
  }
}

variable "neptune_load_max_wait_seconds" {
  description = "--max-wait-seconds of neptune-load (polling of the Neptune bulk-load job; exit 7 when not terminal in time). The task bound adds 900 s for planning and file IO."
  type        = number
  default     = 1800

  validation {
    condition     = var.neptune_load_max_wait_seconds == floor(var.neptune_load_max_wait_seconds) && var.neptune_load_max_wait_seconds >= 60 && var.neptune_load_max_wait_seconds <= 7200
    error_message = "neptune_load_max_wait_seconds must be an integer of 60-7200."
  }
}

variable "neptune_load_poll_interval_seconds" {
  description = "--poll-interval-seconds of neptune-load (1-600, at most neptune_load_max_wait_seconds; toggle guard in locals.tf)."
  type        = number
  default     = 30

  validation {
    condition     = var.neptune_load_poll_interval_seconds == floor(var.neptune_load_poll_interval_seconds) && var.neptune_load_poll_interval_seconds >= 1 && var.neptune_load_poll_interval_seconds <= 600
    error_message = "neptune_load_poll_interval_seconds must be an integer of 1-600."
  }
}

variable "embed_enqueue_timeout_seconds" {
  description = "In-container wall-clock bound of embed-enqueue (it has no wall clock of its own; rag-engineer suggests about 3600 s)."
  type        = number
  default     = 3600

  validation {
    condition     = var.embed_enqueue_timeout_seconds == floor(var.embed_enqueue_timeout_seconds) && var.embed_enqueue_timeout_seconds >= 300 && var.embed_enqueue_timeout_seconds <= 7200
    error_message = "embed_enqueue_timeout_seconds must be an integer of 300-7200."
  }
}

variable "embedding_max_units" {
  description = "--max-units of embed-enqueue (effective: the minimum with embeddingQueue.maxEnqueuePerRun of the configuration)."
  type        = number
  default     = 20000

  validation {
    condition     = var.embedding_max_units == floor(var.embedding_max_units) && var.embedding_max_units >= 1 && var.embedding_max_units <= 100000
    error_message = "embedding_max_units must be an integer of 1-100000."
  }
}

variable "embedding_max_estimated_tokens" {
  description = "--max-estimated-tokens of embed-enqueue: the run is refused before any write when the estimate (characters / 3) exceeds it. 10 million Titan Text Embeddings V2 tokens are about USD 0.20 (USD 0.02 per million input tokens, list price)."
  type        = number
  default     = 10000000

  validation {
    condition     = var.embedding_max_estimated_tokens == floor(var.embedding_max_estimated_tokens) && var.embedding_max_estimated_tokens >= 1 && var.embedding_max_estimated_tokens <= 100000000
    error_message = "embedding_max_estimated_tokens must be an integer of 1-100000000 (USD 2 at the Titan V2 list price)."
  }
}

variable "embed_work_max_messages" {
  description = "--max-messages of one embed-work session (effective: the minimum with embeddingWorker.maxMessages)."
  type        = number
  default     = 15000

  validation {
    condition     = var.embed_work_max_messages == floor(var.embed_work_max_messages) && var.embed_work_max_messages >= 1 && var.embed_work_max_messages <= 100000
    error_message = "embed_work_max_messages must be an integer of 1-100000."
  }
}

variable "embed_work_max_duration_seconds" {
  description = "--max-duration-seconds of one embed-work session (effective: the minimum with embeddingWorker.maxDurationMs). The task bound adds the embedding queue visibility timeout plus 60 s, because one batch in flight may still finish after receiving stops."
  type        = number
  default     = 900

  validation {
    condition     = var.embed_work_max_duration_seconds == floor(var.embed_work_max_duration_seconds) && var.embed_work_max_duration_seconds >= 60 && var.embed_work_max_duration_seconds <= 3600
    error_message = "embed_work_max_duration_seconds must be an integer of 60-3600."
  }
}

variable "embed_work_max_input_tokens" {
  description = "--max-input-tokens of one embed-work session (Bedrock-reported tokens; overshoot at most receiveBatchSize x 8192 = 81920 tokens). Across sessions the spend is bounded by embed_work_max_iterations x (this + 81920)."
  type        = number
  default     = 5000000

  validation {
    condition     = var.embed_work_max_input_tokens == floor(var.embed_work_max_input_tokens) && var.embed_work_max_input_tokens >= 1 && var.embed_work_max_input_tokens <= 50000000
    error_message = "embed_work_max_input_tokens must be an integer of 1-50000000 (USD 1 per session at the Titan V2 list price)."
  }
}

variable "embed_work_max_dead_letters" {
  description = "--max-dead-letters of embed-work (poison messages moved to the DLQ above it fail the stage). 0: any dead letter fails the run."
  type        = number
  default     = 0

  validation {
    condition     = var.embed_work_max_dead_letters == floor(var.embed_work_max_dead_letters) && var.embed_work_max_dead_letters >= 0 && var.embed_work_max_dead_letters <= 10000
    error_message = "embed_work_max_dead_letters must be an integer of 0-10000."
  }
}

variable "embed_work_max_iterations" {
  description = "Maximum embed-work sessions per execution. A session that exits 9 (stopped at a bound, or messages still in flight) is rerun after embed_work_retry_wait_seconds until this many sessions ran; then the execution fails with ScholarChain.EmbeddingIncomplete. Any other non-zero exit fails at once."
  type        = number
  default     = 3

  validation {
    condition     = var.embed_work_max_iterations == floor(var.embed_work_max_iterations) && var.embed_work_max_iterations >= 1 && var.embed_work_max_iterations <= 10
    error_message = "embed_work_max_iterations must be an integer of 1-10."
  }
}

variable "embed_work_retry_wait_seconds" {
  description = "Wait before rerunning an embed-work session that exited 9 (no task runs during the wait). Messages left in flight become visible again only after the embedding queue visibility timeout, so the toggle guards require at least embedding_queue_visibility_seconds (1200 by default)."
  type        = number
  default     = 1200

  validation {
    condition     = var.embed_work_retry_wait_seconds == floor(var.embed_work_retry_wait_seconds) && var.embed_work_retry_wait_seconds >= 1 && var.embed_work_retry_wait_seconds <= 3600
    error_message = "embed_work_retry_wait_seconds must be an integer of 1-3600."
  }
}

variable "pipeline_task_size" {
  description = "Fargate size of the pipeline tasks (CPU units, memory MiB). Loaders and enqueue hold up to 1 GiB of compressed input in memory (storage and rag interface: 1 vCPU / 4 GB); embed-work handles small messages (1 vCPU / 2 GB)."
  type        = map(object({ cpu = number, memory = number }))
  default = {
    storage-loader = { cpu = 1024, memory = 4096 }
    embed-enqueue  = { cpu = 1024, memory = 4096 }
    embed-work     = { cpu = 1024, memory = 2048 }
  }

  validation {
    condition = (
      sort(keys(var.pipeline_task_size)) == sort(["storage-loader", "embed-enqueue", "embed-work"]) &&
      alltrue([for k, v in var.pipeline_task_size : v.cpu == 1024 && v.memory >= 2048 && v.memory <= 8192 && v.memory % 1024 == 0])
    )
    error_message = "pipeline_task_size needs exactly storage-loader, embed-enqueue and embed-work, each 1024 CPU units and 2048-8192 MiB in steps of 1024 (more is an expensive scale change)."
  }
}

# ---------------------------------------------------------------------------------------------
# SQS (values from scholarchain-config-v1.example.yaml embeddingQueue and servicesRuntime.query)
# ---------------------------------------------------------------------------------------------

variable "embedding_queue_visibility_seconds" {
  description = "embeddingQueue.visibilityTimeoutSeconds (must exceed the worst-case batch time; 1200 in the example config)."
  type        = number
  default     = 1200
}

variable "embedding_queue_max_receive_count" {
  description = "embeddingQueue.maxReceiveCount (redrive to the DLQ after this many receives)."
  type        = number
  default     = 5
}

variable "query_job_queue_visibility_seconds" {
  description = "servicesRuntime.query.jobVisibilityTimeoutSeconds (360 in the example config)."
  type        = number
  default     = 360
}

variable "query_job_queue_max_receive_count" {
  description = "servicesRuntime.query.jobMaxReceiveCount (3 in the example config)."
  type        = number
  default     = 3
}

variable "queue_receive_wait_seconds" {
  description = "Long-poll wait (embeddingQueue.receiveWaitTimeSeconds and query.jobReceiveWaitTimeSeconds, both 10)."
  type        = number
  default     = 10
}

# ---------------------------------------------------------------------------------------------
# Deployment principals
# ---------------------------------------------------------------------------------------------

variable "deployer_principal_arns" {
  description = "IAM principals allowed to assume the release-deployer and pipeline-operator roles. Empty: any principal of this account that has MFA and an sts:AssumeRole grant."
  type        = list(string)
  default     = []
}
