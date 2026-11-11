# Foundation: encryption key, alert topic, budget, secret reference, cost-allocation tags.

# ---------------------------------------------------------------------------------------------
# One customer managed key for every ScholarChain data store (S3 data buckets, DynamoDB, SQS, SNS,
# Secrets Manager, CloudWatch Logs, S3 Vectors, Neptune, EMR, ECR). One key costs USD 1/month;
# per-store keys would add USD 1/month each without changing who can decrypt, because access is
# granted per principal and per service through IAM (the key policy delegates to IAM) and
# kms:ViaService conditions.
# ---------------------------------------------------------------------------------------------
data "aws_iam_policy_document" "kms_data" {
  #checkov:skip=CKV_AWS_109:Key policy. "Resource *" in a key policy means this key only; the account-root statement is the AWS default that delegates key access to IAM policies, which are scoped per role.
  #checkov:skip=CKV_AWS_111:Key policy. "Resource *" in a key policy means this key only (see CKV_AWS_109).
  #checkov:skip=CKV_AWS_356:Key policy. "Resource *" in a key policy means this key only (see CKV_AWS_109).
  statement {
    sid       = "AccountAdministration"
    actions   = ["kms:*"]
    resources = ["*"]
    principals {
      type        = "AWS"
      identifiers = ["arn:${local.partition}:iam::${local.account_id}:root"]
    }
  }

  statement {
    sid = "CloudWatchLogs"
    actions = [
      "kms:Encrypt",
      "kms:Decrypt",
      "kms:ReEncrypt*",
      "kms:GenerateDataKey*",
      "kms:Describe*",
    ]
    resources = ["*"]
    principals {
      type        = "Service"
      identifiers = ["logs.${local.region}.amazonaws.com"]
    }
    condition {
      test     = "ArnLike"
      variable = "kms:EncryptionContext:aws:logs:arn"
      values   = ["arn:${local.partition}:logs:${local.region}:${local.account_id}:log-group:*"]
    }
  }

  # https://docs.aws.amazon.com/AmazonS3/latest/userguide/s3-vectors-data-encryption.html
  statement {
    sid       = "S3VectorsIndexing"
    actions   = ["kms:Decrypt"]
    resources = ["*"]
    principals {
      type        = "Service"
      identifiers = ["indexing.s3vectors.amazonaws.com"]
    }
    condition {
      test     = "ArnLike"
      variable = "aws:SourceArn"
      values   = ["arn:${local.partition}:s3vectors:${local.region}:${local.account_id}:bucket/*"]
    }
    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [local.account_id]
    }
    condition {
      test     = "ForAnyValue:StringEquals"
      variable = "kms:EncryptionContextKeys"
      values   = ["aws:s3vectors:arn", "aws:s3vectors:resource-id"]
    }
  }

  # CloudWatch alarms and EventBridge rules publish to the KMS-encrypted alert topic.
  statement {
    sid       = "AlertPublishers"
    actions   = ["kms:Decrypt", "kms:GenerateDataKey*"]
    resources = ["*"]
    principals {
      type        = "Service"
      identifiers = ["cloudwatch.amazonaws.com", "events.amazonaws.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [local.account_id]
    }
  }
}

resource "aws_kms_key" "data" {
  description             = "${local.prefix} data encryption key"
  enable_key_rotation     = true
  rotation_period_in_days = 365
  deletion_window_in_days = var.cleanup_mode ? 7 : 30
  policy                  = data.aws_iam_policy_document.kms_data.json

  tags = { Name = "${local.prefix}-data" }
}

resource "aws_kms_alias" "data" {
  name          = "alias/${local.prefix}-data"
  target_key_id = aws_kms_key.data.key_id
}

# ---------------------------------------------------------------------------------------------
# Alert topic (CloudWatch alarms, EventBridge failure rules). The subscription address is the
# same sensitive variable as the budget; AWS sends a confirmation e-mail that a human must accept.
# ---------------------------------------------------------------------------------------------
resource "aws_sns_topic" "alerts" {
  name              = "${local.prefix}-alerts"
  kms_master_key_id = aws_kms_key.data.arn
}

data "aws_iam_policy_document" "alerts_topic" {
  statement {
    sid       = "AccountOwner"
    actions   = ["SNS:GetTopicAttributes", "SNS:SetTopicAttributes", "SNS:Subscribe", "SNS:ListSubscriptionsByTopic", "SNS:Publish"]
    resources = [aws_sns_topic.alerts.arn]
    principals {
      type        = "AWS"
      identifiers = ["arn:${local.partition}:iam::${local.account_id}:root"]
    }
  }

  statement {
    sid       = "AlarmAndEventPublishers"
    actions   = ["SNS:Publish"]
    resources = [aws_sns_topic.alerts.arn]
    principals {
      type        = "Service"
      identifiers = ["cloudwatch.amazonaws.com", "events.amazonaws.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [local.account_id]
    }
  }

  statement {
    sid       = "DenyInsecureTransport"
    effect    = "Deny"
    actions   = ["SNS:Publish"]
    resources = [aws_sns_topic.alerts.arn]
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
}

resource "aws_sns_topic_policy" "alerts" {
  arn    = aws_sns_topic.alerts.arn
  policy = data.aws_iam_policy_document.alerts_topic.json
}

resource "aws_sns_topic_subscription" "alerts_email" {
  topic_arn = aws_sns_topic.alerts.arn
  protocol  = "email"
  endpoint  = var.budget_notification_email
}

# ---------------------------------------------------------------------------------------------
# Budget: USD 25/month for the account (human decision 2026-11-08). Account-wide on purpose, so
# untagged spend is counted too. Alerts at 50 % and 80 % actual and 100 % forecast and actual.
# ---------------------------------------------------------------------------------------------
resource "aws_budgets_budget" "monthly" {
  name         = "${local.prefix}-monthly"
  budget_type  = "COST"
  limit_amount = format("%.2f", var.budget_limit_usd)
  limit_unit   = "USD"
  time_unit    = "MONTHLY"

  dynamic "notification" {
    for_each = [
      { threshold = 50, type = "ACTUAL" },
      { threshold = 80, type = "ACTUAL" },
      { threshold = 100, type = "ACTUAL" },
      { threshold = 100, type = "FORECASTED" },
    ]
    content {
      comparison_operator        = "GREATER_THAN"
      threshold                  = notification.value.threshold
      threshold_type             = "PERCENTAGE"
      notification_type          = notification.value.type
      subscriber_email_addresses = [var.budget_notification_email]
    }
  }
}

resource "aws_ce_cost_allocation_tag" "this" {
  for_each = var.activate_cost_allocation_tags ? toset(["Project", "Environment"]) : toset([])

  tag_key = each.value
  status  = "Active"
}

# ---------------------------------------------------------------------------------------------
# API-key digest document (api-keys-v1, modules/services/.../auth/ApiKeys.scala). Terraform creates
# only the secret container; it never holds the value. A human writes the value out of band
# (it contains SHA-256 digests of API keys, never the keys), and ECS injects it into the API
# tasks as SCHOLARCHAIN_API_KEYS_DOCUMENT by ARN.
# ---------------------------------------------------------------------------------------------
resource "aws_secretsmanager_secret" "api_keys_document" {
  #checkov:skip=CKV2_AWS_57:The value is a document of API-key SHA-256 digests that a human rotates by issuing new keys; there is no Lambda rotation target for it.
  name                    = "${var.project}/${var.environment}/api-keys-document"
  description             = "api-keys-v1 document (SHA-256 digests and scopes) for the ScholarChain APIs; value set out of band."
  kms_key_id              = aws_kms_key.data.arn
  recovery_window_in_days = var.cleanup_mode ? 0 : 7
}
