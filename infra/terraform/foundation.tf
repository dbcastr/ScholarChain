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

  # Step Functions log delivery (Phase 14 repair 14). With a customer managed key on a state
  # machine and CloudWatch Logs integration, "you must allow delivery.logs.amazonaws.com to do
  # kms:Decrypt action from your AWS KMS key policy"
  # (https://docs.aws.amazon.com/step-functions/latest/dg/encryption-at-rest.html). The documented
  # statement has no condition; this one is limited to data keys whose encryption context names a
  # CloudWatch Logs ARN of this account and Region (the context the execution roles' documented
  # StateMachineLogDeliveryEncryption statements generate them under, iam.tf; KMS decrypts only
  # with the same context), so the service cannot use the key for anything else.
  statement {
    sid       = "StepFunctionsLogDelivery"
    actions   = ["kms:Decrypt"]
    resources = ["*"]
    principals {
      type        = "Service"
      identifiers = ["delivery.logs.amazonaws.com"]
    }
    condition {
      test     = "StringLike"
      variable = "kms:EncryptionContext:SourceArn"
      values   = [local.state_machine_log_source_arn_pattern]
    }
  }

  # EMR log encryption (Phase 14 repairs 17 and 18). Both pipeline clusters (workflow.tf
  # CreateCluster) and the optional standing cluster (emr.tf) set the log-encryption key to this
  # key. The EMR Management Guide lists as a prerequisite: "You must also configure the KMS key to
  # allow the persistentappui.elasticmapreduce.amazonaws.com and elasticmapreduce.amazonaws.com
  # Service Principals to kms:GenerateDataKey, kms:GenerateDataKeyWithoutPlaintext and kms:Decrypt",
  # with two service-principal statements conditioned on aws:SourceArn = the account's EMR
  # clusters, kms:EncryptionContext:aws:elasticmapreduce:clusterId = j-* and (read/write) kms:ViaService
  # = S3, and calls these conditions a recommended "security best practice"
  # (https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-plan-debugging.html, "To encrypt
  # log files stored in Amazon S3 with an AWS KMS customer managed key"). Service principals are
  # not covered by the account-root delegation, so these must be in the key policy.
  #
  # Repair 18 (code review of repair 17): what EMR's service principals send is UNVERIFIED. No
  # EMR service-principal KMS call on this account is in CloudTrail (LookupEvents
  # GenerateDataKeyWithoutPlaintext, GenerateDataKey and Decrypt, 2026-11-10 to 2026-11-17: none
  # from elasticmapreduce.amazonaws.com or persistentappui; p14-sample-03 stopped at the role's
  # denied call first). The IAM reference gives aws:SourceArn and aws:SourceAccount the same
  # availability ("only when the call to your resource is being made directly by an AWS service
  # principal on behalf of a resource for which the configuration triggered the service-to-service
  # request") and notes "not all service integrations require the use of this global condition key"
  # (https://docs.aws.amazon.com/IAM/latest/UserGuide/reference_policies_condition-keys.html), so
  # neither is documented as always sent. Each documented statement is therefore a pair that differs
  # only in which source key is mandatory: ...BySourceArn (ArnLike aws:SourceArn) and
  # ...BySourceAccount (StringEquals aws:SourceAccount). Every other key, including the other
  # source key, is checked with an ...IfExists operator: it must match when present and does not
  # fail when absent.
  # Trade-off: a call is allowed when at least one of aws:SourceArn / aws:SourceAccount is present
  # and names this account (and Region, for SourceArn), and every documented key that is present
  # matches. It is denied when EMR sends neither source key; the guide's own statements need
  # aws:SourceArn (plain StringLike), so that case would break the documented configuration too.
  # Accepted widening against the guide: a call without the cluster-ID context, or (read/write
  # statement) a direct call that does not come through S3, is no longer denied by those keys;
  # the cross-account confused-deputy scope (source account or this account's clusters) stays
  # mandatory. No other principal, action or key is added.
  statement {
    sid       = "EmrValidateLogEncryptionKeyBySourceArn"
    actions   = ["kms:GenerateDataKeyWithoutPlaintext"]
    resources = ["*"]
    principals {
      type        = "Service"
      identifiers = ["elasticmapreduce.amazonaws.com"]
    }
    condition {
      test     = "ArnLike"
      variable = "aws:SourceArn"
      values   = [local.emr_cluster_arn_pattern]
    }
    condition {
      test     = "StringEqualsIfExists"
      variable = "aws:SourceAccount"
      values   = [local.account_id]
    }
    condition {
      test     = "StringLikeIfExists"
      variable = "kms:EncryptionContext:aws:elasticmapreduce:clusterId"
      values   = ["j-*"]
    }
  }

  statement {
    sid       = "EmrValidateLogEncryptionKeyBySourceAccount"
    actions   = ["kms:GenerateDataKeyWithoutPlaintext"]
    resources = ["*"]
    principals {
      type        = "Service"
      identifiers = ["elasticmapreduce.amazonaws.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [local.account_id]
    }
    condition {
      test     = "ArnLikeIfExists"
      variable = "aws:SourceArn"
      values   = [local.emr_cluster_arn_pattern]
    }
    condition {
      test     = "StringLikeIfExists"
      variable = "kms:EncryptionContext:aws:elasticmapreduce:clusterId"
      values   = ["j-*"]
    }
  }

  statement {
    sid       = "EmrPersistentAppUiLogsBySourceArn"
    actions   = ["kms:Decrypt", "kms:GenerateDataKey"]
    resources = ["*"]
    principals {
      type        = "Service"
      identifiers = ["elasticmapreduce.amazonaws.com", "persistentappui.elasticmapreduce.amazonaws.com"]
    }
    condition {
      test     = "ArnLike"
      variable = "aws:SourceArn"
      values   = [local.emr_cluster_arn_pattern]
    }
    condition {
      test     = "StringEqualsIfExists"
      variable = "aws:SourceAccount"
      values   = [local.account_id]
    }
    condition {
      test     = "StringLikeIfExists"
      variable = "kms:EncryptionContext:aws:elasticmapreduce:clusterId"
      values   = ["j-*"]
    }
    condition {
      test     = "StringEqualsIfExists"
      variable = "kms:ViaService"
      values   = ["s3.${local.region}.amazonaws.com"]
    }
  }

  statement {
    sid       = "EmrPersistentAppUiLogsBySourceAccount"
    actions   = ["kms:Decrypt", "kms:GenerateDataKey"]
    resources = ["*"]
    principals {
      type        = "Service"
      identifiers = ["elasticmapreduce.amazonaws.com", "persistentappui.elasticmapreduce.amazonaws.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [local.account_id]
    }
    condition {
      test     = "ArnLikeIfExists"
      variable = "aws:SourceArn"
      values   = [local.emr_cluster_arn_pattern]
    }
    condition {
      test     = "StringLikeIfExists"
      variable = "kms:EncryptionContext:aws:elasticmapreduce:clusterId"
      values   = ["j-*"]
    }
    condition {
      test     = "StringEqualsIfExists"
      variable = "kms:ViaService"
      values   = ["s3.${local.region}.amazonaws.com"]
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

# ---------------------------------------------------------------------------------------------
# Voyage AI API key (Phase 15 decision-14). Terraform creates only the secret container, encrypted
# with the data key like the API-key document above; it never holds a version or a value, and no
# agent reads, prints or passes the key. The human writes the value out of band
# (infra/terraform/README.md "Embedding provider"). The secret exists under both providers,
# because the configuration's models.voyage.apiKeySecretArn placeholder must resolve everywhere;
# only with embedding_provider = "voyage" do the execution role read it and ECS inject it as
# SCHOLARCHAIN_VOYAGE_API_KEY into embed-work, query-api and query-worker (compute.tf). ECS cannot
# start such a task while the secret has no value, so the value is written BEFORE the apply that
# selects voyage. USD 0.40/month per secret (list price).
# ---------------------------------------------------------------------------------------------
resource "aws_secretsmanager_secret" "voyage_api_key" {
  #checkov:skip=CKV2_AWS_57:The value is an API key issued by an external provider (Voyage AI dashboard); a human rotates it there and writes the new value. There is no Lambda rotation target for it.
  name                    = "${var.project}/${var.environment}/voyage-api-key"
  description             = "Voyage AI API key for the voyage embedding provider (decision-14); value set out of band by a human, never by Terraform."
  kms_key_id              = aws_kms_key.data.arn
  recovery_window_in_days = var.cleanup_mode ? 0 : 7
}
