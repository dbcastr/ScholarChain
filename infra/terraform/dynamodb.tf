# DynamoDB: the eight tables of modules/storage/src/main/scala/scholarchain/storage/dynamodb/
# TableDesigns.scala (six pipeline tables of core `dynamodb.tables`, two service tables of
# `servicesRuntime.tables`).
#
# Capacity: on-demand (PAY_PER_REQUEST). The workload is bursty (bulk loads during a bounded
# pipeline run, then near-idle runtime reads), on-demand has no idle cost, and on_demand_throughput
# caps each table and index at var.dynamodb_max_*_request_units, so a runaway loader is throttled
# instead of billed. Provisioned capacity with autoscaling would bill idle capacity every hour.
#
# Point-in-time recovery is on for every table: the audit tables (RunLedger, EvidenceBundle,
# ArtifactRegistry, EntityLinkCache) are the provenance record, and for the TTL tables PITR is
# cheap (charged per GB, and those tables are small). Deletion protection is on outside cleanup
# mode. TTL is set only where TableDesigns declares it (QuerySession, QueryJob, Idempotency).

resource "aws_dynamodb_table" "this" {
  for_each = local.dynamodb_tables

  name                        = "${local.prefix}-${each.key}"
  billing_mode                = "PAY_PER_REQUEST"
  hash_key                    = each.value.hash
  range_key                   = each.value.range
  deletion_protection_enabled = local.protect
  table_class                 = "STANDARD"

  on_demand_throughput {
    max_read_request_units  = var.dynamodb_max_read_request_units
    max_write_request_units = var.dynamodb_max_write_request_units
  }

  dynamic "attribute" {
    for_each = toset(distinct(concat(
      [each.value.hash, each.value.range],
      flatten([for g in each.value.gsis : [g.hash, g.range]])
    )))
    content {
      name = attribute.value
      type = "S"
    }
  }

  dynamic "global_secondary_index" {
    for_each = each.value.gsis
    content {
      name            = global_secondary_index.value.name
      projection_type = global_secondary_index.value.projection

      key_schema {
        attribute_name = global_secondary_index.value.hash
        key_type       = "HASH"
      }
      key_schema {
        attribute_name = global_secondary_index.value.range
        key_type       = "RANGE"
      }

      on_demand_throughput {
        max_read_request_units  = var.dynamodb_max_read_request_units
        max_write_request_units = var.dynamodb_max_write_request_units
      }
    }
  }

  dynamic "ttl" {
    for_each = each.value.ttl == null ? [] : [each.value.ttl]
    content {
      attribute_name = ttl.value
      enabled        = true
    }
  }

  point_in_time_recovery {
    enabled = true
  }

  server_side_encryption {
    enabled     = true
    kms_key_arn = aws_kms_key.data.arn
  }

  tags = { Name = "${local.prefix}-${each.key}", ConfigEnvVar = each.value.env_var }
}
