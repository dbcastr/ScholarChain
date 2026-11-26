# Neptune (toggle enable_neptune). Encrypted with the data key, IAM database authentication on
# (runtime readers get neptune-db:ReadDataViaQuery only; the loader gets the loader actions), in
# the data subnets with no internet route, audit and slow-query logs exported to KMS-encrypted log
# groups, 7-day backups, deletion protection and a final snapshot outside cleanup mode.
#
# The bulk-load role (iam.tf, aws_iam_role.neptune_bulk_load) is attached to the cluster; the
# loader passes its ARN in StartLoaderJob (modules/storage/.../aws/AwsNeptune.scala), and the
# Neptune loader reads graph/neptune-load/ through the S3 gateway endpoint of the data subnets.
#
# Graph reset (Phase 15 work order 66, Task B): the cluster identifier carries
# var.neptune_cluster_generation (locals.tf; generation 1 is the original <prefix>-graph). A new
# generation replaces the cluster, its instances and the two log groups below (their names carry
# the identifier); the subnet group, both parameter groups, the security group and the bulk-load
# role are reused unchanged. Outside cleanup mode the old cluster is deleted with the final
# snapshot <old identifier>-final (kept, not managed by Terraform), which needs the protection
# lifted first by var.neptune_deletion_protection = false in a separate, earlier plan. Human
# procedure only: infra/terraform/README.md "Replacing the graph".

resource "aws_neptune_subnet_group" "graph" {
  count = var.enable_neptune ? 1 : 0

  name        = "${local.prefix}-graph"
  description = "ScholarChain Neptune data subnets"
  subnet_ids  = aws_subnet.data[*].id
}

resource "aws_neptune_cluster_parameter_group" "graph" {
  count = var.enable_neptune ? 1 : 0

  name        = "${local.prefix}-graph-cluster"
  family      = var.neptune_parameter_group_family
  description = "ScholarChain Neptune cluster parameters"

  parameter {
    name  = "neptune_enable_audit_log"
    value = "1"
  }

  parameter {
    name  = "neptune_query_timeout"
    value = tostring(var.neptune_query_timeout_ms)
  }
}

resource "aws_neptune_parameter_group" "graph" {
  count = var.enable_neptune ? 1 : 0

  name        = "${local.prefix}-graph-instance"
  family      = var.neptune_parameter_group_family
  description = "ScholarChain Neptune instance parameters"

  parameter {
    name  = "neptune_query_timeout"
    value = tostring(var.neptune_query_timeout_ms)
  }
}

resource "aws_cloudwatch_log_group" "neptune" {
  for_each = var.enable_neptune ? toset(["audit", "slowquery"]) : toset([])

  name              = "/aws/neptune/${local.neptune_cluster_identifier}/${each.value}"
  retention_in_days = var.log_retention_days
  kms_key_id        = aws_kms_key.data.arn
}

resource "aws_neptune_cluster" "graph" {
  #checkov:skip=CKV2_AWS_58:deletion_protection is local.protect && var.neptune_deletion_protection, true unless the human sets cleanup_mode through scripts/cleanup.sh or runs the graph-reset procedure; checkov cannot evaluate the expression.
  count = var.enable_neptune ? 1 : 0

  cluster_identifier                    = local.neptune_cluster_identifier
  engine                                = "neptune"
  engine_version                        = var.neptune_engine_version
  neptune_subnet_group_name             = aws_neptune_subnet_group.graph[0].name
  neptune_cluster_parameter_group_name  = aws_neptune_cluster_parameter_group.graph[0].name
  neptune_instance_parameter_group_name = aws_neptune_parameter_group.graph[0].name
  vpc_security_group_ids                = [aws_security_group.neptune.id]
  port                                  = 8182

  storage_encrypted                   = true
  kms_key_arn                         = aws_kms_key.data.arn
  iam_database_authentication_enabled = true
  iam_roles                           = [aws_iam_role.neptune_bulk_load.arn]
  enable_cloudwatch_logs_exports      = ["audit", "slowquery"]

  backup_retention_period      = var.neptune_backup_retention_days
  preferred_backup_window      = "07:00-08:00"
  preferred_maintenance_window = "sun:08:30-sun:09:30"
  copy_tags_to_snapshot        = true
  # neptune_deletion_protection (default true) lifts the protection for Neptune alone: the first
  # plan of the human graph-reset procedure (README "Replacing the graph"). Neptune applies the
  # change immediately, whatever apply_immediately says, and without an outage.
  deletion_protection         = local.protect && var.neptune_deletion_protection
  skip_final_snapshot         = var.cleanup_mode
  final_snapshot_identifier   = var.cleanup_mode ? null : "${local.neptune_cluster_identifier}-final"
  apply_immediately           = false
  allow_major_version_upgrade = false

  dynamic "serverless_v2_scaling_configuration" {
    for_each = var.neptune_serverless ? [1] : []
    content {
      min_capacity = var.neptune_serverless_min_ncu
      max_capacity = var.neptune_serverless_max_ncu
    }
  }

  tags = { Name = local.neptune_cluster_identifier }

  depends_on = [aws_cloudwatch_log_group.neptune]
}

resource "aws_neptune_cluster_instance" "graph" {
  count = var.enable_neptune ? 1 + var.neptune_reader_count : 0

  identifier                   = "${local.neptune_cluster_identifier}-${count.index}"
  cluster_identifier           = aws_neptune_cluster.graph[0].id
  engine                       = "neptune"
  engine_version               = var.neptune_engine_version
  instance_class               = var.neptune_serverless ? "db.serverless" : var.neptune_instance_class
  neptune_parameter_group_name = aws_neptune_parameter_group.graph[0].name
  neptune_subnet_group_name    = aws_neptune_subnet_group.graph[0].name
  publicly_accessible          = false
  auto_minor_version_upgrade   = true
  promotion_tier               = count.index
  apply_immediately            = false

  tags = { Name = "${local.neptune_cluster_identifier}-${count.index}", Role = count.index == 0 ? "writer" : "reader" }
}
