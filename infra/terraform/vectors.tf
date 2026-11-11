# S3 Vectors: one vector bucket and the five required indexes. Index names, dimension and metric
# come from the `s3Vectors` section of the configuration contract (example:
# modules/core/src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml);
# the required base names and non-filterable keys from modules/storage/src/main/scala/
# scholarchain/storage/vectors/VectorModel.scala (VectorIndexCatalog.Required,
# VectorMetadata.NonFilterableKeys). The runtime describes indexes and never creates them
# (IndexProvisioning.DescribeOnly), so Terraform is the only creator.
#
# Encryption: SSE-KMS with the data key, set at bucket creation (immutable afterwards); the indexes
# inherit it. The key policy grants indexing.s3vectors.amazonaws.com kms:Decrypt (foundation.tf).

resource "aws_s3vectors_vector_bucket" "semantic" {
  vector_bucket_name = local.vector_bucket_name
  force_destroy      = var.cleanup_mode

  encryption_configuration = [{
    sse_type    = "aws:kms"
    kms_key_arn = aws_kms_key.data.arn
  }]

  tags = { Name = local.vector_bucket_name }
}

resource "aws_s3vectors_index" "this" {
  for_each = var.vector_indexes

  vector_bucket_name = aws_s3vectors_vector_bucket.semantic.vector_bucket_name
  index_name         = each.value
  data_type          = "float32"
  dimension          = var.vector_dimension
  distance_metric    = var.vector_distance_metric

  metadata_configuration {
    non_filterable_metadata_keys = local.vector_non_filterable_keys
  }

  tags = { Name = each.value, LogicalIndex = each.key }
}

# Only principals of this account (or AWS services acting for it) may use the bucket, only over
# TLS, and outside cleanup mode nobody may delete the bucket or an index.
data "aws_iam_policy_document" "vector_bucket" {
  statement {
    sid       = "DenyOtherAccounts"
    effect    = "Deny"
    actions   = ["s3vectors:*"]
    resources = [aws_s3vectors_vector_bucket.semantic.vector_bucket_arn, "${aws_s3vectors_vector_bucket.semantic.vector_bucket_arn}/*"]
    principals {
      type        = "*"
      identifiers = ["*"]
    }
    condition {
      test     = "StringNotEquals"
      variable = "aws:PrincipalAccount"
      values   = [local.account_id]
    }
    condition {
      test     = "BoolIfExists"
      variable = "aws:PrincipalIsAWSService"
      values   = ["false"]
    }
  }

  statement {
    sid       = "DenyInsecureTransport"
    effect    = "Deny"
    actions   = ["s3vectors:*"]
    resources = [aws_s3vectors_vector_bucket.semantic.vector_bucket_arn, "${aws_s3vectors_vector_bucket.semantic.vector_bucket_arn}/*"]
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

  dynamic "statement" {
    for_each = local.protect ? [1] : []
    content {
      sid       = "DenyDeletionOutsideCleanupMode"
      effect    = "Deny"
      actions   = ["s3vectors:DeleteVectorBucket", "s3vectors:DeleteIndex", "s3vectors:DeleteVectorBucketPolicy"]
      resources = [aws_s3vectors_vector_bucket.semantic.vector_bucket_arn, "${aws_s3vectors_vector_bucket.semantic.vector_bucket_arn}/*"]
      principals {
        type        = "*"
        identifiers = ["*"]
      }
    }
  }
}

resource "aws_s3vectors_vector_bucket_policy" "semantic" {
  vector_bucket_arn = aws_s3vectors_vector_bucket.semantic.vector_bucket_arn
  policy            = data.aws_iam_policy_document.vector_bucket.json
}
