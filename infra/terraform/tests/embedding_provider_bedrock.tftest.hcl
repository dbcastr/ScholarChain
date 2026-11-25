# Embedding provider switch, bedrock side (Phase 15 decision-14, work orders 43 and 45). A plan of
# the root module with a MOCKED AWS provider: no credentials, no AWS call, no state. Run ONLY by
# scripts/tests/test-terraform-embedding-provider.sh with environments/course.tfvars in the bedrock
# state of the switch: in a private copy whose deployed configuration and 10k input name the -v1
# index set and whose environments/zz-provider.tfvars sets embedding_provider = "bedrock", target
# 9250 and embedding_max_units 20000, and also on the repository files as committed whenever
# course.tfvars selects bedrock (work order 45). It is the first apply of the documented safe
# ordering (Deploy A, infra/terraform/README.md "Embedding provider"): the Voyage secret and the -v2
# indexes are created, nothing is injected and no secret value is needed.
#
# Every assertion's error_message starts with "provider <kind>:". It asserts that, under bedrock:
# the environments carry bedrock, the Titan model and the Voyage secret's ARN; no task definition
# receives SCHOLARCHAIN_VOYAGE_API_KEY and no pipeline task has a secrets key; the execution role
# does not read the Voyage secret; the loader invokes exactly Titan; the S3 Vectors grants cover the
# -v1 set only; and the capacity guard (9,900 Titan calls) accepts 9900 and refuses 9901 and the
# course's Voyage target 10250. Interface endpoints without NAT plan under bedrock, and voyage with
# the -v1 names is refused.

mock_provider "aws" {
  override_during = plan

  mock_resource "aws_kms_key" {
    defaults = {
      arn    = "arn:aws:kms:us-east-1:111122223333:key/00000000-0000-4000-8000-000000000000"
      key_id = "00000000-0000-4000-8000-000000000000"
    }
  }
  mock_data "aws_caller_identity" {
    defaults = { account_id = "111122223333" }
  }
  mock_data "aws_partition" {
    defaults = { partition = "aws" }
  }
  mock_data "aws_region" {
    defaults = { region = "us-east-1", name = "us-east-1" }
  }
  mock_data "aws_availability_zones" {
    defaults = {
      zone_ids = ["use1-az1", "use1-az2", "use1-az4"]
      names    = ["us-east-1a", "us-east-1b", "us-east-1c"]
    }
  }
  mock_data "aws_iam_policy_document" {
    defaults = { json = "{\"Version\":\"2012-10-17\",\"Statement\":[]}" }
  }
  mock_data "aws_elb_service_account" {
    defaults = { arn = "arn:aws:iam::127311923021:root" }
  }
  mock_data "aws_route53_zone" {
    defaults = { zone_id = "Z00000000000000000000" }
  }
}

# Distinct, known ARNs, so "names the Voyage secret" and "the -v2 set" are real comparisons.
override_resource {
  target          = aws_secretsmanager_secret.voyage_api_key
  override_during = plan
  values = {
    arn = "arn:aws:secretsmanager:us-east-1:111122223333:secret:scholarchain/course/voyage-api-key-AbCdEf"
    id  = "arn:aws:secretsmanager:us-east-1:111122223333:secret:scholarchain/course/voyage-api-key-AbCdEf"
  }
}
override_resource {
  target          = aws_secretsmanager_secret.api_keys_document
  override_during = plan
  values = {
    arn = "arn:aws:secretsmanager:us-east-1:111122223333:secret:scholarchain/course/api-keys-document-GhIjKl"
    id  = "arn:aws:secretsmanager:us-east-1:111122223333:secret:scholarchain/course/api-keys-document-GhIjKl"
  }
}
override_resource {
  target          = aws_s3vectors_index.this
  override_during = plan
  values = {
    index_arn = "arn:aws:s3vectors:us-east-1:111122223333:bucket/mock-vectors/index/bedrock-set"
  }
}
override_resource {
  target          = aws_s3vectors_index.voyage
  override_during = plan
  values = {
    index_arn = "arn:aws:s3vectors:us-east-1:111122223333:bucket/mock-vectors/index/voyage-set"
  }
}


variables {
  budget_notification_email = "budget-alerts@example.invalid"
  image_tag                 = "0000000000000000000000000000000000000000"
  # TEST-NET-1 (RFC 5737): the real list comes only from TF_VAR_ingress_allowed_cidrs.
  ingress_allowed_cidrs = ["192.0.2.0/24"]
}

run "bedrock_state" {
  command = plan

  assert {
    condition     = var.embedding_provider == "bedrock" && local.config_vector_indexes == var.vector_indexes
    error_message = "provider env: this plan must select bedrock with the -v1 names in its configuration (the bedrock state)."
  }
  assert {
    condition = alltrue([for e in [local.runtime_environment, local.pipeline_environment] : (
      e.SCHOLARCHAIN_EMBEDDING_PROVIDER == "bedrock" &&
      e.SCHOLARCHAIN_EMBEDDING_MODEL_ID == "amazon.titan-embed-text-v2:0" &&
      e.SCHOLARCHAIN_VOYAGE_API_KEY_SECRET_ARN == "arn:aws:secretsmanager:us-east-1:111122223333:secret:scholarchain/course/voyage-api-key-AbCdEf"
    )])
    error_message = "provider env: under bedrock the environments carry provider bedrock, the Titan model and (still) the Voyage secret's ARN, which the configuration's voyage section resolves."
  }
  assert {
    condition = length(flatten([
      for k, ss in merge(local.service_secrets, local.pipeline_secrets) : [
        for s in ss : k if s.name == "SCHOLARCHAIN_VOYAGE_API_KEY"
      ]
    ])) == 0 && length(local.voyage_api_key_secret) == 0
    error_message = "provider injection: under bedrock no task definition may receive SCHOLARCHAIN_VOYAGE_API_KEY (a bedrock deployment needs no secret value)."
  }
  assert {
    condition = alltrue([for k, ss in local.pipeline_secrets : length(ss) == 0]) && alltrue([
      for k, ss in local.service_secrets : jsonencode([for s in ss : s.name]) == jsonencode(k == "query-worker" ? [] : ["SCHOLARCHAIN_API_KEYS_DOCUMENT"])
    ])
    error_message = "provider injection: under bedrock no pipeline task receives a secret (no secrets key, exactly the container definitions from before work order 43), and the services keep exactly the API-key document injection."
  }
  assert {
    condition     = length([for s in data.aws_iam_policy_document.ecs_execution.statement : s if coalesce(s.sid, "-") == "ReadVoyageApiKey"]) == 0
    error_message = "provider iam: under bedrock the execution role must not read the Voyage secret."
  }
  assert {
    condition = length([
      for s in data.aws_iam_policy_document.loader.statement : s
      if coalesce(s.sid, "-") == "InvokeEmbeddingModel" && s.resources == toset(["arn:aws:bedrock:us-east-1::foundation-model/amazon.titan-embed-text-v2:0"])
    ]) == 1
    error_message = "provider iam: under bedrock the loader role invokes exactly the Titan embedding model."
  }
  assert {
    condition     = length(local.vector_index_arn) == 5 && alltrue([for a in local.vector_index_arn : endswith(a, "/index/bedrock-set")])
    error_message = "provider indexes: under bedrock the S3 Vectors grants cover the five -v1 indexes only."
  }
  assert {
    condition     = length(local.loader_semantic) == 10 && tomap(output.vector_indexes) == var.vector_indexes
    error_message = "provider indexes: semantic-context paths cover both sets; vector_indexes is the -v1 set."
  }
  assert {
    condition     = length(aws_s3vectors_index.voyage) == 5 && output.embedding.voyage_key_injected == false
    error_message = "provider indexes: the Voyage set exists under bedrock too (it is the switch target), and no key is injected."
  }
}

# Bedrock capacity guard: three 3300 s sessions at 60 Titan calls per minute are 9,900 calls.
run "bedrock_target_at_capacity" {
  command = plan
  variables {
    embedding_selection_target = 9900
  }
  assert {
    condition     = local.bedrock_embed_capacity == 9900
    error_message = "provider targets: the Bedrock capacity of 3 x floor(3300 / 60) x 60 must be 9900 (got ${local.bedrock_embed_capacity})."
  }
}

run "bedrock_target_above_capacity_refused" {
  command = plan
  variables {
    embedding_selection_target = 9901
  }
  expect_failures = [terraform_data.toggle_guards]
}

# The course's Voyage target (10250) under bedrock: refused.
run "bedrock_with_voyage_target_refused" {
  command = plan
  variables {
    embedding_selection_target = 10250
  }
  expect_failures = [terraform_data.toggle_guards]
}

# The same toggles that refuse voyage are accepted under bedrock (interface endpoints reach AWS APIs).
run "bedrock_endpoints_without_nat" {
  command = plan
  variables {
    enable_nat                 = false
    enable_interface_endpoints = true
  }
  assert {
    condition     = length(aws_nat_gateway.main) == 0
    error_message = "provider targets: bedrock with interface endpoints and no NAT gateway must plan."
  }
}

# The switch to voyage without the -v2 names: refused.
run "voyage_with_bedrock_index_names_refused" {
  command = plan
  variables {
    embedding_provider = "voyage"
  }
  expect_failures = [terraform_data.embedding_provider_binding]
}
