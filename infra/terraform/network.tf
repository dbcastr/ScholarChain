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

  tags = { Name = "${local.prefix}-vpc" }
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

# EMR-managed groups: EMR writes their rules itself (documented behaviour for managed security
# groups), so Terraform declares them without rules and ignores rule drift.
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
resource "aws_vpc_security_group_ingress_rule" "alb_https" {
  for_each = toset(var.ingress_allowed_cidrs)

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
resource "aws_vpc_security_group_egress_rule" "workload_https_nat" {
  for_each = var.enable_nat ? local.workload_sgs : {}

  security_group_id = each.value
  description       = "HTTPS to AWS public endpoints through the NAT gateway"
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
}

# --- Neptune ingress -----------------------------------------------------------------------------
locals {
  neptune_clients = {
    api         = aws_security_group.api_tasks.id
    worker      = aws_security_group.worker_tasks.id
    loader      = aws_security_group.loader_tasks.id
    emr_primary = aws_security_group.emr_primary.id
    emr_core    = aws_security_group.emr_core.id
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
locals {
  endpoint_clients = {
    api         = aws_security_group.api_tasks.id
    worker      = aws_security_group.worker_tasks.id
    loader      = aws_security_group.loader_tasks.id
    emr_primary = aws_security_group.emr_primary.id
    emr_core    = aws_security_group.emr_core.id
    emr_service = aws_security_group.emr_service_access.id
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
