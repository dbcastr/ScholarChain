# Network: one VPC in local.az_count Availability Zones with three subnet tiers.
#   public  : only the ALB (when enable_ingress) and the NAT gateway (when enable_nat).
#   app     : Fargate tasks, EMR nodes, interface endpoints. Default route to the NAT gateway only
#             when enable_nat; otherwise AWS services are reached through VPC endpoints.
#   data    : Neptune. No route to the internet at all; S3 and DynamoDB gateway endpoints only.
# The S3 and DynamoDB gateway endpoints cost nothing and keep pipeline traffic off the NAT.

locals {
  emr_tag = { "for-use-with-amazon-emr-managed-policies" = "true" }
}

resource "aws_vpc" "main" {
  cidr_block           = var.vpc_cidr
  enable_dns_support   = true
  enable_dns_hostnames = true

  # for-use-with-amazon-emr-managed-policies = true (Phase 14 repair 14). From emr-spark-8.0.0 on,
  # EMR provisions a VPC endpoint (service aws.api.<region>.emr-service-cell01, tag Name =
  # emr-service-vpce) in the VPC of a private-subnet cluster; AmazonEMRServicePolicy_v2 allows
  # ec2:CreateVpcEndpoint only when the VPC, subnet and security group carry this tag (statement
  # CreateAndModifyEmrServiceVPCEndpoint, policy version v6). "To launch clusters with v2 managed
  # policies in VPCs, you must tag those VPCs with the predefined user tag."
  # https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-managed-iam-policies.html
  # https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-clusters-in-a-vpc.html
  tags = merge(local.emr_tag, { Name = "${local.prefix}-vpc" })
}

# The default security group allows nothing (every resource uses a role-specific group).
resource "aws_default_security_group" "default" {
  vpc_id = aws_vpc.main.id

  tags = { Name = "${local.prefix}-default-deny" }
}

resource "aws_internet_gateway" "main" {
  vpc_id = aws_vpc.main.id

  tags = { Name = "${local.prefix}-igw" }
}

resource "aws_subnet" "public" {
  count = local.az_count

  vpc_id                  = aws_vpc.main.id
  availability_zone       = local.azs[count.index]
  cidr_block              = cidrsubnet(var.vpc_cidr, 8, count.index)
  map_public_ip_on_launch = false

  tags = { Name = "${local.prefix}-public-${local.azs[count.index]}", Tier = "public" }
}

resource "aws_subnet" "app" {
  count = local.az_count

  vpc_id            = aws_vpc.main.id
  availability_zone = local.azs[count.index]
  cidr_block        = cidrsubnet(var.vpc_cidr, 4, count.index + 1)

  tags = merge(local.emr_tag, { Name = "${local.prefix}-app-${local.azs[count.index]}", Tier = "app" })
}

resource "aws_subnet" "data" {
  count = local.az_count

  vpc_id            = aws_vpc.main.id
  availability_zone = local.azs[count.index]
  cidr_block        = cidrsubnet(var.vpc_cidr, 8, 200 + count.index)

  tags = { Name = "${local.prefix}-data-${local.azs[count.index]}", Tier = "data" }
}

resource "aws_route_table" "public" {
  vpc_id = aws_vpc.main.id

  tags = { Name = "${local.prefix}-public" }
}

resource "aws_route" "public_internet" {
  route_table_id         = aws_route_table.public.id
  destination_cidr_block = "0.0.0.0/0"
  gateway_id             = aws_internet_gateway.main.id
}

resource "aws_route_table_association" "public" {
  count = local.az_count

  subnet_id      = aws_subnet.public[count.index].id
  route_table_id = aws_route_table.public.id
}

resource "aws_route_table" "app" {
  vpc_id = aws_vpc.main.id

  tags = merge(local.emr_tag, { Name = "${local.prefix}-app" })
}

resource "aws_route_table_association" "app" {
  count = local.az_count

  subnet_id      = aws_subnet.app[count.index].id
  route_table_id = aws_route_table.app.id
}

resource "aws_route_table" "data" {
  vpc_id = aws_vpc.main.id

  tags = { Name = "${local.prefix}-data" }
}

resource "aws_route_table_association" "data" {
  count = local.az_count

  subnet_id      = aws_subnet.data[count.index].id
  route_table_id = aws_route_table.data.id
}

# ---------------------------------------------------------------------------------------------
# Controlled egress: one NAT gateway (toggle). A single gateway is a deliberate cost choice for the
# course environment; an AZ outage in its zone stops egress for the other zone.
# ---------------------------------------------------------------------------------------------
resource "aws_eip" "nat" {
  count = var.enable_nat ? 1 : 0

  domain = "vpc"

  tags = { Name = "${local.prefix}-nat" }
}

resource "aws_nat_gateway" "main" {
  count = var.enable_nat ? 1 : 0

  allocation_id = aws_eip.nat[0].id
  subnet_id     = aws_subnet.public[0].id

  tags = { Name = "${local.prefix}-nat" }

  depends_on = [aws_internet_gateway.main]
}

resource "aws_route" "app_nat" {
  count = var.enable_nat ? 1 : 0

  route_table_id         = aws_route_table.app.id
  destination_cidr_block = "0.0.0.0/0"
  nat_gateway_id         = aws_nat_gateway.main[0].id
}

# ---------------------------------------------------------------------------------------------
# VPC endpoints
# ---------------------------------------------------------------------------------------------
resource "aws_vpc_endpoint" "s3" {
  vpc_id            = aws_vpc.main.id
  service_name      = "com.amazonaws.${local.region}.s3"
  vpc_endpoint_type = "Gateway"
  route_table_ids   = [aws_route_table.app.id, aws_route_table.data.id]

  tags = { Name = "${local.prefix}-s3" }
}

resource "aws_vpc_endpoint" "dynamodb" {
  vpc_id            = aws_vpc.main.id
  service_name      = "com.amazonaws.${local.region}.dynamodb"
  vpc_endpoint_type = "Gateway"
  route_table_ids   = [aws_route_table.app.id, aws_route_table.data.id]

  tags = { Name = "${local.prefix}-dynamodb" }
}

resource "aws_vpc_endpoint" "interface" {
  for_each = var.enable_interface_endpoints ? toset(var.interface_endpoint_services) : toset([])

  vpc_id              = aws_vpc.main.id
  service_name        = "com.amazonaws.${local.region}.${each.value}"
  vpc_endpoint_type   = "Interface"
  private_dns_enabled = true
  subnet_ids          = slice(aws_subnet.app[*].id, 0, min(var.interface_endpoint_subnet_count, local.az_count))
  security_group_ids  = [aws_security_group.endpoints.id]

  tags = { Name = "${local.prefix}-${each.value}" }
}

# ---------------------------------------------------------------------------------------------
# Flow logs to the access-logs bucket (S3 delivery; no CloudWatch ingestion cost).
# ---------------------------------------------------------------------------------------------
resource "aws_flow_log" "vpc" {
  count = var.enable_flow_logs ? 1 : 0

  vpc_id                   = aws_vpc.main.id
  traffic_type             = "ALL"
  log_destination_type     = "s3"
  log_destination          = "${aws_s3_bucket.access_logs.arn}/vpc-flow-logs/"
  max_aggregation_interval = 600

  tags = { Name = "${local.prefix}-flow-logs" }

  depends_on = [aws_s3_bucket_policy.access_logs]
}

# ---------------------------------------------------------------------------------------------
# Security groups, chained by service role. No group admits a broad CIDR except the ALB, whose
# sources are the reviewed var.ingress_allowed_cidrs (validation: at most 8 canonical blocks, each
# /16 or narrower, so 0.0.0.0/0 and split equivalents such as 0.0.0.0/1 are rejected).
# ---------------------------------------------------------------------------------------------
resource "aws_security_group" "alb" {
  name        = "${local.prefix}-alb"
  description = "Internet-facing ALB: HTTPS from approved client CIDRs only"
  vpc_id      = aws_vpc.main.id

  tags = { Name = "${local.prefix}-alb" }
}

resource "aws_security_group" "api_tasks" {
  name        = "${local.prefix}-api-tasks"
  description = "ScholarChain API tasks: ingress only from the ALB"
  vpc_id      = aws_vpc.main.id

  tags = { Name = "${local.prefix}-api-tasks" }
}

resource "aws_security_group" "worker_tasks" {
  name        = "${local.prefix}-worker-tasks"
  description = "ScholarChain query worker tasks: no ingress"
  vpc_id      = aws_vpc.main.id

  tags = { Name = "${local.prefix}-worker-tasks" }
}

# Pipeline loader and embedding tasks (compute.tf aws_ecs_task_definition.pipeline): no ingress;
# egress to the gateway and interface endpoints, the NAT gateway when it exists, and Neptune on
# 8182 for neptune-load (the bulk loader's StartLoaderJob and GetLoaderJobStatus calls go to the
# writer endpoint).
resource "aws_security_group" "loader_tasks" {
  #checkov:skip=CKV2_AWS_5:Attached by ECS RunTask at run time; the bounded-pipeline state machine passes it in NetworkConfiguration (workflow.tf local.ecs_run_common), which checkov cannot resolve inside the definition JSON.
  name        = "${local.prefix}-loader-tasks"
  description = "ScholarChain pipeline loader and embedding tasks: no ingress"
  vpc_id      = aws_vpc.main.id

  tags = { Name = "${local.prefix}-loader-tasks" }
}

# The description still names EMR, but since Phase 14 repair 20 EMR is not a Neptune client
# (neptune_clients below). It is left unchanged on purpose: in the AWS provider a description
# change forces replacement of the security group, which a stale word does not justify.
resource "aws_security_group" "neptune" {
  name        = "${local.prefix}-neptune"
  description = "Neptune: 8182 from runtime readers, worker, loaders and EMR only"
  vpc_id      = aws_vpc.main.id

  tags = { Name = "${local.prefix}-neptune" }
}

resource "aws_security_group" "endpoints" {
  name        = "${local.prefix}-endpoints"
  description = "Interface VPC endpoints: 443 from ScholarChain workloads only"
  vpc_id      = aws_vpc.main.id

  tags = { Name = "${local.prefix}-endpoints" }
}

# EMR-managed groups (custom, passed to RunJobFlow and the standing cluster). Who writes which rule
# (Phase 14 repair 19; https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-man-sec-groups.html):
#   - EMR writes the INBOUND rules: "When you create a new cluster, Amazon EMR checks the rules in
#     the managed security groups that you specify, and then creates any missing *inbound* rules".
#     For these groups that is all ICMP/TCP/UDP between primary and core, and HTTPS 443 from the
#     VPC CIDR on the service-access group (attached to EMR's service VPC endpoint on
#     emr-spark-8.x). Terraform declares none of them, so it never creates a duplicate
#     (InvalidPermission.Duplicate) and never deletes one.
#   - Terraform writes the OUTBOUND rules (aws_vpc_security_group_egress_rule.emr below). EMR does
#     not add them to custom groups ("Amazon EMR does not add this rule when you use a custom
#     managed security group"), and the AWS provider removes the default allow-all egress when it
#     creates a group. Pipeline run p14-sample-04: cluster j-06593701VZKBQVVVFXB5 stayed in
#     bootstrap for 31 min (SSM, the service gateway client and the EMR instance-data bucket all
#     timed out) and EMR terminated it with VALIDATION_ERROR "The security group ... for the
#     master instance ... does not have any egress rule".
# Coexistence: the groups declare no inline rules, so the provider does not manage the inline rule
# sets (an omitted ingress/egress is not reconciled), and ignore_changes = [ingress, egress] keeps
# it that way even if someone adds an inline block by mistake. Each standalone rule resource owns
# exactly one rule ID (sgr-...), so EMR's rules are invisible to Terraform and Terraform's rules
# are not touched by EMR (it only adds missing inbound rules).
resource "aws_security_group" "emr_primary" {
  #checkov:skip=CKV2_AWS_5:Attached by EMR at cluster creation (aws_emr_cluster and the Step Functions RunJobFlow parameters).
  name                   = "${local.prefix}-emr-primary"
  description            = "EMR-managed security group for the primary node"
  vpc_id                 = aws_vpc.main.id
  revoke_rules_on_delete = true

  tags = merge(local.emr_tag, { Name = "${local.prefix}-emr-primary" })

  lifecycle {
    ignore_changes = [ingress, egress]
  }
}

resource "aws_security_group" "emr_core" {
  #checkov:skip=CKV2_AWS_5:Attached by EMR at cluster creation (aws_emr_cluster and the Step Functions RunJobFlow parameters).
  name                   = "${local.prefix}-emr-core"
  description            = "EMR-managed security group for core and task nodes"
  vpc_id                 = aws_vpc.main.id
  revoke_rules_on_delete = true

  tags = merge(local.emr_tag, { Name = "${local.prefix}-emr-core" })

  lifecycle {
    ignore_changes = [ingress, egress]
  }
}

resource "aws_security_group" "emr_service_access" {
  #checkov:skip=CKV2_AWS_5:Attached by EMR at cluster creation (aws_emr_cluster and the Step Functions RunJobFlow parameters).
  name                   = "${local.prefix}-emr-service-access"
  description            = "EMR-managed service access group (private subnets)"
  vpc_id                 = aws_vpc.main.id
  revoke_rules_on_delete = true

  tags = merge(local.emr_tag, { Name = "${local.prefix}-emr-service-access" })

  lifecycle {
    ignore_changes = [ingress, egress]
  }
}

# --- ALB rules ---------------------------------------------------------------------------------
# var.ingress_allowed_cidrs is sensitive (Phase 14 repair 27), and Terraform refuses a sensitive
# for_each, so the set is unmarked here. This is deliberate and keeps the deployed rule unchanged:
#   - the instance key stays the CIDR string, so the address in the state
#     (alb_https["<cidr>"]) is the same and a plan with the same value moves nothing; keying by
#     index or hash would destroy and re-create the rule (a moved block would have to name the
#     address, and so the value, in a committed file);
#   - cidr_ipv4 stays unmarked as it is in the state: a sensitive attribute would plan an
#     in-place "sensitivity only" update of the existing rule.
# The value therefore appears in Terraform's output wherever this resource is listed (refresh
# lines, plan headers and their `# (because key [...])` reason lines, diffs, apply progress,
# diagnostics). The scripts filter that output (scripts/lib/ingress.sh sc_redact_ingress): the
# exact values of TF_VAR_ingress_allowed_cidrs on every line, and, whatever the environment holds,
# every IPv4 literal on lines that name alb_https, on reason lines, inside alb_https plan blocks
# and in diagnostics whose `with` line names alb_https, so an old or deployed value that is not in
# the environment is hidden in those places, and not elsewhere. As a backstop, plan.sh scans its
# files (exit 31) and deploy.sh and cleanup.sh scrub their evidence files when a scan for the exact
# values and for IPv4 literals in a wider alb_https scope still finds a trace
# (sc_ingress_leak_scan, sc_ingress_scrub_file).
resource "aws_vpc_security_group_ingress_rule" "alb_https" {
  for_each = nonsensitive(toset(var.ingress_allowed_cidrs))

  security_group_id = aws_security_group.alb.id
  description       = "HTTPS from approved client CIDR"
  cidr_ipv4         = each.value
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
}

resource "aws_vpc_security_group_egress_rule" "alb_to_api" {
  for_each = local.api_services

  security_group_id            = aws_security_group.alb.id
  description                  = "ALB to ${each.key}"
  referenced_security_group_id = aws_security_group.api_tasks.id
  ip_protocol                  = "tcp"
  from_port                    = each.value.port
  to_port                      = each.value.port
}

resource "aws_vpc_security_group_ingress_rule" "api_from_alb" {
  for_each = local.api_services

  security_group_id            = aws_security_group.api_tasks.id
  description                  = "${each.key} from the ALB"
  referenced_security_group_id = aws_security_group.alb.id
  ip_protocol                  = "tcp"
  from_port                    = each.value.port
  to_port                      = each.value.port
}

# --- Workload egress (API tasks, worker tasks, pipeline loader tasks) ---------------------------
locals {
  workload_sgs = {
    api    = aws_security_group.api_tasks.id
    worker = aws_security_group.worker_tasks.id
    loader = aws_security_group.loader_tasks.id
  }
  # (workload, destination) pairs for HTTPS egress to the free gateway endpoints.
  workload_prefix_egress = {
    for pair in setproduct(keys(local.workload_sgs), ["s3", "dynamodb"]) : "${pair[0]}-${pair[1]}" => {
      sg  = local.workload_sgs[pair[0]]
      pl  = pair[1] == "s3" ? aws_vpc_endpoint.s3.prefix_list_id : aws_vpc_endpoint.dynamodb.prefix_list_id
      dst = pair[1]
    }
  }
}

resource "aws_vpc_security_group_egress_rule" "workload_gateway_endpoints" {
  for_each = local.workload_prefix_egress

  security_group_id = each.value.sg
  description       = "HTTPS to the ${each.value.dst} gateway endpoint"
  prefix_list_id    = each.value.pl
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
}

resource "aws_vpc_security_group_egress_rule" "workload_interface_endpoints" {
  for_each = local.workload_sgs

  security_group_id            = each.value
  description                  = "HTTPS to interface VPC endpoints"
  referenced_security_group_id = aws_security_group.endpoints.id
  ip_protocol                  = "tcp"
  from_port                    = 443
  to_port                      = 443
}

resource "aws_vpc_security_group_egress_rule" "workload_neptune" {
  for_each = local.workload_sgs

  security_group_id            = each.value
  description                  = "Neptune (openCypher over HTTPS, IAM-authenticated)"
  referenced_security_group_id = aws_security_group.neptune.id
  ip_protocol                  = "tcp"
  from_port                    = 8182
  to_port                      = 8182
}

# HTTPS to AWS APIs that have no endpoint in the VPC (for example Bedrock or S3 Vectors when the
# interface endpoints are off). Exists only when the NAT gateway exists.
# Phase 15 decision-14 (work order 43): this is also the path of the Voyage API
# (api.voyageai.com:443) for embed-work (loader group), query-api (api group) and query-worker
# (worker group); no new rule is added. The rule is already the narrowest one the design allows:
# Voyage publishes no fixed address range or prefix list, security groups cannot filter by host
# name, and the three groups that embed already hold exactly this rule. The toggle guards refuse
# embedding_provider = "voyage" without enable_nat. The description is left unchanged on purpose
# (the rule's purpose is HTTPS through the NAT gateway; a description edit is a needless diff).
resource "aws_vpc_security_group_egress_rule" "workload_https_nat" {
  for_each = var.enable_nat ? local.workload_sgs : {}

  security_group_id = each.value
  description       = "HTTPS to AWS public endpoints through the NAT gateway"
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
}

# --- EMR primary and core egress (Phase 14 repair 19) --------------------------------------------
# Private-subnet cluster on emr-spark-8.1.0 with the NAT gateway, the S3 and DynamoDB gateway
# endpoints and EMR's service VPC endpoint (aws.api.<region>.emr-service-cell01, security group
# emr_service_access). Source of the minimum rules: "Editing outbound rules" and the private-subnet
# tables of https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-man-sec-groups.html. The
# default the documentation describes, all traffic to 0.0.0.0/0, is NOT used; instead:
#   <g>-to-primary, <g>-to-core  all traffic to the primary and core groups (documented minimum:
#                     YARN, HDFS, Spark shuffle and the step traffic between the nodes);
#   <g>-service-access  TCP 443 to the service-access group ("a minimum requirement for Amazon EMR
#                     5.30.0 and later to connect to Amazon S3 over https. For Amazon EMR 8.0.0 and
#                     later and Amazon EMR Spark 8.0.0 and later, this rule is also required for
#                     the primary instance to communicate with the cluster manager through the VPC
#                     endpoint"; documented for primary and core);
#   <g>-s3            all TCP to the S3 prefix list (documented minimum, through the S3 gateway
#                     endpoint: the bootstrap and job artifacts, the data buckets, the log bucket,
#                     the AL2023 and EMR repositories and the EMR instance-data buckets
#                     aws157-instance-data-{0,1}-prod-<region>, which emr-spark-8.x requires;
#                     https://docs.aws.amazon.com/emr/latest/ManagementGuide/private-subnet-iampolicy.html);
#   <g>-interface-endpoints  TCP 443 to this stack's interface endpoints (when they are enabled:
#                     kms, sts, elasticmapreduce, monitoring, logs, ...; the endpoints group already
#                     admits the EMR groups, endpoint_clients below);
#   <g>-https-nat     TCP 443 to 0.0.0.0/0 when the NAT gateway exists: AWS APIs with no endpoint
#                     in the VPC. The instance role calls KMS directly for local-disk encryption
#                     (iam.tf LocalDiskEncryptionKey) and EMR DescribeCluster; agents on the
#                     node (CloudWatch agent, SSM agent) try their services too. Not in the EMR
#                     minimum, which assumes those services are reachable another way; HTTPS only,
#                     never all traffic. Without the NAT gateway, the interface endpoints must
#                     cover local.emr_node_endpoint_services (guard key aws_api_path below).
# Not added, with the reason: TCP 9443 to the service-access group (EMR releases 7.x and earlier
# only); DynamoDB (no EMR role or job uses it: the instance role grants no dynamodb action); Neptune
# 8182 (no EMR stage connects to Neptune; neptune-load runs as an ECS task). DNS (AmazonProvidedDNS),
# the instance metadata service and Amazon Time Sync are not filtered by security groups
# (https://docs.aws.amazon.com/vpc/latest/userguide/AmazonDNS-concepts.html). The service-access
# group gets no egress: on emr-spark-8.x it is attached only to the interface endpoint, which
# answers connections (security groups are stateful) and initiates none.
locals {
  emr_instance_sgs = {
    primary = aws_security_group.emr_primary.id
    core    = aws_security_group.emr_core.id
  }

  emr_egress_rules = merge(
    {
      for p in setproduct(keys(local.emr_instance_sgs), keys(local.emr_instance_sgs)) : "${p[0]}-to-${p[1]}" => {
        group       = p[0]
        description = "All traffic to the EMR ${p[1]} group (YARN, HDFS, Spark)"
        protocol    = "-1"
        from        = tonumber(null)
        to          = tonumber(null)
        cidr        = tostring(null)
        prefix_list = tostring(null)
        ref         = local.emr_instance_sgs[p[1]]
      }
    },
    {
      for g in keys(local.emr_instance_sgs) : "${g}-service-access" => {
        group       = g
        description = "HTTPS to the EMR service VPC endpoint (cluster manager)"
        protocol    = "tcp"
        from        = 443
        to          = 443
        cidr        = tostring(null)
        prefix_list = tostring(null)
        ref         = aws_security_group.emr_service_access.id
      }
    },
    {
      for g in keys(local.emr_instance_sgs) : "${g}-s3" => {
        group       = g
        description = "All TCP to the S3 gateway endpoint (EMR documented minimum)"
        protocol    = "tcp"
        from        = 0
        to          = 65535
        cidr        = tostring(null)
        prefix_list = aws_vpc_endpoint.s3.prefix_list_id
        ref         = tostring(null)
      }
    },
    {
      for g in keys(local.emr_instance_sgs) : "${g}-interface-endpoints" => {
        group       = g
        description = "HTTPS to interface VPC endpoints"
        protocol    = "tcp"
        from        = 443
        to          = 443
        cidr        = tostring(null)
        prefix_list = tostring(null)
        ref         = aws_security_group.endpoints.id
      }
    },
    {
      for g in(var.enable_nat ? keys(local.emr_instance_sgs) : []) : "${g}-https-nat" => {
        group       = g
        description = "HTTPS to AWS public endpoints through the NAT gateway"
        protocol    = "tcp"
        from        = 443
        to          = 443
        cidr        = "0.0.0.0/0"
        prefix_list = tostring(null)
        ref         = tostring(null)
      }
    },
  )
}

resource "aws_vpc_security_group_egress_rule" "emr" {
  for_each = local.emr_egress_rules

  security_group_id            = local.emr_instance_sgs[each.value.group]
  description                  = each.value.description
  ip_protocol                  = each.value.protocol
  from_port                    = each.value.from
  to_port                      = each.value.to
  cidr_ipv4                    = each.value.cidr
  prefix_list_id               = each.value.prefix_list
  referenced_security_group_id = each.value.ref
}

# EMR network guard: the documented minimum egress of each EMR instance group, judged on the
# planned rule resources (not on local.emr_egress_rules), so a rule dropped from the map, an empty
# for_each or a narrowed port fails the plan through the preconditions on
# aws_sfn_state_machine.pipeline and aws_emr_cluster.standing (and tests/emr_network.tftest.hcl).
# try(): from_port and to_port are null for the all-traffic rules.
#
# aws_api_path (Phase 14 repair 20): the nodes call AWS APIs other than S3 and the cluster manager
# themselves, so each group needs a path to them: the NAT gateway (route and TCP 443 to
# 0.0.0.0/0), or interface endpoints, with private DNS, for every service in
# local.emr_node_endpoint_services (and TCP 443 to the endpoints' group, which admits the group).
# Without either (enable_nat = false and enable_interface_endpoints = false, the variables.tf
# defaults) a transient pipeline cluster would hang in bootstrap like p14-sample-04, so the plan
# fails instead. The services, from the instance role (iam.tf data.aws_iam_policy_document.emr_ec2)
# and the step and bootstrap scripts (which call only S3):
#   kms               LocalDiskEncryptionKey: each node calls KMS directly at launch for the LUKS
#                     data key (aws_emr_security_configuration.this, AwsKms);
#   elasticmapreduce  DescribeOwnCluster: the regional EMR API (DescribeCluster, ListSteps, ...).
# S3 is reached through the gateway endpoint and the cluster manager through EMR's own service VPC
# endpoint. The instance role grants no CloudWatch, CloudWatch Logs, SSM or STS action, so those
# are not required.
locals {
  emr_node_endpoint_services = ["elasticmapreduce", "kms"]
  emr_node_endpoints_planned = [
    for e in aws_vpc_endpoint.interface : trimprefix(e.service_name, "com.amazonaws.${local.region}.")
    if e.vpc_endpoint_type == "Interface" && e.private_dns_enabled == true
  ]
  emr_node_endpoints_missing = sort(tolist(setsubtract(local.emr_node_endpoint_services, local.emr_node_endpoints_planned)))

  emr_egress_required = {
    for g, id in local.emr_instance_sgs : g => {
      to_primary = anytrue([
        for r in aws_vpc_security_group_egress_rule.emr :
        r.security_group_id == id && r.ip_protocol == "-1" && r.referenced_security_group_id == aws_security_group.emr_primary.id
      ])
      to_core = anytrue([
        for r in aws_vpc_security_group_egress_rule.emr :
        r.security_group_id == id && r.ip_protocol == "-1" && r.referenced_security_group_id == aws_security_group.emr_core.id
      ])
      service_access_443 = anytrue([
        for r in aws_vpc_security_group_egress_rule.emr :
        r.security_group_id == id && r.ip_protocol == "tcp" && try(r.from_port <= 443 && r.to_port >= 443, false) &&
        r.referenced_security_group_id == aws_security_group.emr_service_access.id
      ])
      s3_prefix_list = anytrue([
        for r in aws_vpc_security_group_egress_rule.emr :
        r.security_group_id == id && r.ip_protocol == "tcp" && try(r.from_port <= 80 && r.to_port >= 443, false) &&
        r.prefix_list_id == aws_vpc_endpoint.s3.prefix_list_id
      ])
      https_nat = !var.enable_nat || anytrue([
        for r in aws_vpc_security_group_egress_rule.emr :
        r.security_group_id == id && r.ip_protocol == "tcp" && try(r.from_port <= 443 && r.to_port >= 443, false) &&
        r.cidr_ipv4 == "0.0.0.0/0"
      ])
      aws_api_path = (
        (length(aws_route.app_nat) > 0 && anytrue([
          for r in aws_vpc_security_group_egress_rule.emr :
          r.security_group_id == id && r.ip_protocol == "tcp" && try(r.from_port <= 443 && r.to_port >= 443, false) &&
          r.cidr_ipv4 == "0.0.0.0/0"
        ])) ||
        (length(local.emr_node_endpoints_missing) == 0 && anytrue([
          for r in aws_vpc_security_group_egress_rule.emr :
          r.security_group_id == id && r.ip_protocol == "tcp" && try(r.from_port <= 443 && r.to_port >= 443, false) &&
          r.referenced_security_group_id == aws_security_group.endpoints.id
          ]) && anytrue([
          for r in aws_vpc_security_group_ingress_rule.endpoint_clients :
          r.referenced_security_group_id == id && r.ip_protocol == "tcp" && try(r.from_port <= 443 && r.to_port >= 443, false)
        ]))
      )
    }
  }
  emr_egress_violations = sort(flatten([
    for g, req in local.emr_egress_required : [for k, ok in req : "${g}:${k}" if !ok]
  ]))
}

# --- Neptune ingress -----------------------------------------------------------------------------
# No EMR group (Phase 14 repair 20): no EMR step, bootstrap action or job connects to Neptune. The
# Spark stage only writes load manifests (modules/spark LoadManifests: "calls no AWS API"), and
# the bulk load runs as the ECS task storage-loader neptune-load (workflow.tf NeptuneLoad) with the
# loader group.
locals {
  neptune_clients = {
    api    = aws_security_group.api_tasks.id
    worker = aws_security_group.worker_tasks.id
    loader = aws_security_group.loader_tasks.id
  }
}

# Neptune bulk loader: the loader reads the load files from S3 through the S3 gateway endpoint of
# the cluster's VPC (https://docs.aws.amazon.com/neptune/latest/userguide/bulk-load-data.html),
# and instances that use a gateway endpoint need security-group egress to the service's prefix
# list (https://docs.aws.amazon.com/vpc/latest/privatelink/gateway-endpoints.html, section
# "Security"). Terraform removes the default allow-all egress, so this is the group's only egress.
resource "aws_vpc_security_group_egress_rule" "neptune_s3_gateway" {
  security_group_id = aws_security_group.neptune.id
  description       = "HTTPS to the S3 gateway endpoint (bulk loader reads graph/neptune-load/)"
  prefix_list_id    = aws_vpc_endpoint.s3.prefix_list_id
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
}

resource "aws_vpc_security_group_ingress_rule" "neptune_clients" {
  for_each = local.neptune_clients

  security_group_id            = aws_security_group.neptune.id
  description                  = "Neptune from ${each.key}"
  referenced_security_group_id = each.value
  ip_protocol                  = "tcp"
  from_port                    = 8182
  to_port                      = 8182
}

# --- Interface endpoint ingress ------------------------------------------------------------------
# Not the EMR service-access group (Phase 14 repair 20): on emr-spark-8.x it is attached only to
# EMR's service VPC endpoint, which answers connections and initiates none.
locals {
  endpoint_clients = {
    api         = aws_security_group.api_tasks.id
    worker      = aws_security_group.worker_tasks.id
    loader      = aws_security_group.loader_tasks.id
    emr_primary = aws_security_group.emr_primary.id
    emr_core    = aws_security_group.emr_core.id
  }
}

resource "aws_vpc_security_group_ingress_rule" "endpoint_clients" {
  for_each = local.endpoint_clients

  security_group_id            = aws_security_group.endpoints.id
  description                  = "HTTPS from ${each.key}"
  referenced_security_group_id = each.value
  ip_protocol                  = "tcp"
  from_port                    = 443
  to_port                      = 443
}
