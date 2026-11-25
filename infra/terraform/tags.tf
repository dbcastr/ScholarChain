# Tag guard (Phase 14 repair 05). Deploy 1 stopped partway because S3 CreateBucket rejected the
# Purpose tag of all seven data buckets ("InvalidTag: The TagValue you have provided is invalid"):
# the values held `(`, `)`, `,`, `<` and `>`. terraform validate, the review plans and checkov all
# passed, because only the service API checks tag characters. This guard makes the same mistake
# fail at `terraform plan`, before any apply, for every tag map this configuration sends.
#
# Rule (the strictest documented rule among the services this stack tags):
#   - keys and values hold only Unicode letters, Unicode numbers, the space character and
#     `+ - = . _ : /`. DynamoDB allows exactly this set ("letters, white space, and numbers, plus
#     the following special characters: + - = . _ : /", https://docs.aws.amazon.com/amazondynamodb/
#     latest/developerguide/Tagging.html#TaggingRestrictions). S3 (https://docs.aws.amazon.com/
#     AmazonS3/latest/userguide/tagging.html), EMR and EC2 (https://docs.aws.amazon.com/emr/latest/
#     ManagementGuide/emr-plan-tags-restrictions.html) also allow `@`; it is refused here because
#     the provider default_tags reach the DynamoDB tables too. Tabs and other white space are
#     refused as well (only the space character is allowed).
#   - a key is 1 to 128 characters, a value at most 256;
#   - neither a key nor a value starts with `aws:` in any letter case (reserved; EMR documents the
#     prefix as reserved for values too);
#   - at most 50 tags per resource after the provider default_tags are merged in ("Maximum tags
#     per resource: 50", https://docs.aws.amazon.com/tag-editor/latest/userguide/
#     best-practices-and-strats.html, "Tag naming limits and requirements"), except S3 objects,
#     which allow at most 10 ("You can associate up to 10 tags with an object", https://
#     docs.aws.amazon.com/AmazonS3/latest/userguide/object-tagging.html). The aws_s3_object
#     resources set no `tags` but receive the provider default_tags, so they are audited too
#     (repair 06). The limit is chosen by the resource type at the start of the audit key.
#
# Coverage (repair 06 adds the S3 objects and var.tag_guard_probes): the provider default_tags (local.required_tags; they reach every taggable resource,
# the ECS tasks through propagate_tags and PropagateTags, and the task definitions), the tags the
# pipeline state machine passes to RunJobFlow (local.emr_tags), and the `tags` argument of every
# resource that sets one. scripts/tests/test-terraform-tags.sh fails when a resource sets `tags`
# but is missing from local.tag_audit below, and runs tests/tags.tftest.hcl (a mocked-provider plan,
# no AWS call) so a violation fails scripts/check.sh as well as the plan.
#
# Limitation: Terraform evaluates the precondition at plan only when every audited tag value is
# known then. Today every tag is built from variables, constants and data sources, so it is. A tag
# whose value is known only after apply (for example a computed ARN) would defer this check to
# apply, after the tagged resources; keep tag values plan-time constants.
#
# var.tag_guard_probes is test input only (tests/tags.tftest.hcl): extra tag maps audited as if a
# resource of the named type sent them, so the key and count rules are exercised without changing
# a real tag. No environment file sets it, no resource receives it, and a probe can only add
# violations: its key must be TYPE.probe_NAME, and a real audit entry wins over any probe.
#
# This file creates no AWS resource. terraform_data.tag_guards is state-only (no input), so it
# never changes after its first creation.

variable "tag_guard_probes" {
  description = "Test only (tests/tags.tftest.hcl): extra tag maps that the tag guard audits as if a resource of the named type sent them; keys are TYPE.probe_NAME. Never set in an environment file; no resource receives these tags."
  type        = map(map(string))
  default     = {}
  nullable    = false

  validation {
    condition     = alltrue([for k in keys(var.tag_guard_probes) : can(regex("^aws_[a-z0-9_]+\\.probe_[a-z0-9_]+$", k))])
    error_message = "Each tag_guard_probes key must be TYPE.probe_NAME, for example aws_s3_object.probe_count."
  }
}

locals {
  tag_charset_re = "^[\\p{L}\\p{N} +=._:/-]*$"

  # Tags per resource, with the provider default_tags merged in: tag_count_limits by resource type
  # (the leading [a-z0-9_]+ of the audit key), otherwise tag_count_limit_default. See the header.
  tag_count_limit_default = 50
  tag_count_limits        = { aws_s3_object = 10 }

  # Address (or source) -> the tag map Terraform sends. Count and for_each resources contribute one
  # entry per instance (none when a toggle is off).
  tag_audit = merge(
    { "provider default_tags (local.required_tags)" = local.required_tags },
    { "workflow.tf RunJobFlow Tags (local.emr_tags)" = { for t in local.emr_tags : t.Key => t.Value } },
    # data_lake.tf
    { for k, r in aws_s3_bucket.data : "aws_s3_bucket.data[\"${k}\"]" => r.tags },
    { "aws_s3_bucket.access_logs" = aws_s3_bucket.access_logs.tags },
    # dynamodb.tf
    { for k, r in aws_dynamodb_table.this : "aws_dynamodb_table.this[\"${k}\"]" => r.tags },
    # foundation.tf
    { "aws_kms_key.data" = aws_kms_key.data.tags },
    # vectors.tf
    { "aws_s3vectors_vector_bucket.semantic" = aws_s3vectors_vector_bucket.semantic.tags },
    { for k, r in aws_s3vectors_index.this : "aws_s3vectors_index.this[\"${k}\"]" => r.tags },
    { for k, r in aws_s3vectors_index.voyage : "aws_s3vectors_index.voyage[\"${k}\"]" => r.tags },
    # neptune.tf
    { for i, r in aws_neptune_cluster.graph : "aws_neptune_cluster.graph[${i}]" => r.tags },
    { for i, r in aws_neptune_cluster_instance.graph : "aws_neptune_cluster_instance.graph[${i}]" => r.tags },
    # emr.tf
    { for i, r in aws_emr_cluster.standing : "aws_emr_cluster.standing[${i}]" => r.tags },
    # dns.tf
    { for i, r in aws_acm_certificate.api : "aws_acm_certificate.api[${i}]" => r.tags },
    # network.tf
    { "aws_vpc.main" = aws_vpc.main.tags },
    { "aws_default_security_group.default" = aws_default_security_group.default.tags },
    { "aws_internet_gateway.main" = aws_internet_gateway.main.tags },
    { for i, r in aws_subnet.public : "aws_subnet.public[${i}]" => r.tags },
    { for i, r in aws_subnet.app : "aws_subnet.app[${i}]" => r.tags },
    { for i, r in aws_subnet.data : "aws_subnet.data[${i}]" => r.tags },
    { "aws_route_table.public" = aws_route_table.public.tags },
    { "aws_route_table.app" = aws_route_table.app.tags },
    { "aws_route_table.data" = aws_route_table.data.tags },
    { for i, r in aws_eip.nat : "aws_eip.nat[${i}]" => r.tags },
    { for i, r in aws_nat_gateway.main : "aws_nat_gateway.main[${i}]" => r.tags },
    { "aws_vpc_endpoint.s3" = aws_vpc_endpoint.s3.tags },
    { "aws_vpc_endpoint.dynamodb" = aws_vpc_endpoint.dynamodb.tags },
    { for k, r in aws_vpc_endpoint.interface : "aws_vpc_endpoint.interface[\"${k}\"]" => r.tags },
    { for i, r in aws_flow_log.vpc : "aws_flow_log.vpc[${i}]" => r.tags },
    { "aws_security_group.alb" = aws_security_group.alb.tags },
    { "aws_security_group.api_tasks" = aws_security_group.api_tasks.tags },
    { "aws_security_group.worker_tasks" = aws_security_group.worker_tasks.tags },
    { "aws_security_group.loader_tasks" = aws_security_group.loader_tasks.tags },
    { "aws_security_group.neptune" = aws_security_group.neptune.tags },
    { "aws_security_group.endpoints" = aws_security_group.endpoints.tags },
    { "aws_security_group.emr_primary" = aws_security_group.emr_primary.tags },
    { "aws_security_group.emr_core" = aws_security_group.emr_core.tags },
    { "aws_security_group.emr_service_access" = aws_security_group.emr_service_access.tags },
    # config.tf and emr.tf: no `tags` argument (null; merge() of null is {}), only the provider
    # default_tags; S3 objects allow at most 10 tags.
    { "aws_s3_object.pipeline_config" = merge(aws_s3_object.pipeline_config.tags) },
    { "aws_s3_object.emr_bootstrap" = merge(aws_s3_object.emr_bootstrap.tags) },
    { "aws_s3_object.emr_stage" = merge(aws_s3_object.emr_stage.tags) },
    { "aws_s3_object.pipeline_env" = merge(aws_s3_object.pipeline_env.tags) },
  )

  # The audited maps plus the test probes; a real entry wins over a probe with the same key.
  tag_sources = merge(var.tag_guard_probes, local.tag_audit)

  tag_count_limit = {
    for src, tags in local.tag_sources : src => lookup(local.tag_count_limits, regex("^[a-z0-9_]+", src), local.tag_count_limit_default)
  }

  tag_violations = flatten([
    for src, tags in local.tag_sources : concat(
      [
        for k, v in tags : "${src}: key \"${k}\" (allowed: letters, digits, space, + - = . _ : /; 1-128 characters; no aws: prefix)"
        if !can(regex(local.tag_charset_re, k)) || length(k) < 1 || length(k) > 128 || startswith(lower(k), "aws:")
      ],
      [
        for k, v in tags : "${src}: ${k} = \"${v}\" (allowed: letters, digits, space, + - = . _ : /; at most 256 characters; no aws: prefix)"
        if !can(regex(local.tag_charset_re, v)) || length(v) > 256 || startswith(lower(v), "aws:")
      ],
      length(merge(local.required_tags, tags)) > local.tag_count_limit[src] ? [
        "${src}: ${length(merge(local.required_tags, tags))} tags with the provider default_tags (at most ${local.tag_count_limit[src]} for this resource type)"
      ] : [],
    )
  ])
}

resource "terraform_data" "tag_guards" {
  lifecycle {
    precondition {
      condition     = length(local.tag_violations) == 0
      error_message = "Invalid AWS tags (the service API would refuse them at create time; see tags.tf): ${join("; ", local.tag_violations)}"
    }
  }
}
