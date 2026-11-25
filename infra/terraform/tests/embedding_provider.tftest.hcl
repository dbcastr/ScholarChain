# Embedding provider switch, voyage side (Phase 15 decision-14, work orders 43 and 45). A plan of the
# root module with a MOCKED AWS provider: no credentials, no AWS call, no state. Run ONLY by
# scripts/tests/test-terraform-embedding-provider.sh with environments/course.tfvars in the voyage
# state of the switch: in a private copy whose deployed configuration and 10k input name the -v2
# index set and whose environments/zz-provider.tfvars sets embedding_provider = "voyage", target
# 10250 and embedding_max_units 10500 (the state Deploy B applies, work order 46), and also on the
# repository files as committed whenever course.tfvars selects voyage. The bedrock side is
# tests/embedding_provider_bedrock.tftest.hcl, run by the same script.
#
# Every assertion's error_message starts with "provider <kind>:". It asserts that, under voyage:
#   env        SCHOLARCHAIN_EMBEDDING_PROVIDER voyage, SCHOLARCHAIN_EMBEDDING_MODEL_ID voyage-4-lite,
#              SCHOLARCHAIN_VOYAGE_API_KEY_SECRET_ARN the secret's ARN, in the services and the
#              pipeline environment;
#   injection  SCHOLARCHAIN_VOYAGE_API_KEY (valueFrom the secret's ARN) in exactly query-api,
#              query-worker and embed-work; no other task definition has it, and storage-loader
#              and embed-enqueue receive no secret (compute.tf local.service_secrets and
#              local.pipeline_secrets, which the task definitions use; the container definitions
#              themselves are unknown during a mocked plan);
#   iam        the execution role reads the Voyage secret; the loader role has no Bedrock embedding
#              grant; no on-demand Bedrock model is granted (Haiku is reached through its profile);
#   indexes    the S3 Vectors grants cover the -v2 set only, the semantic-context write paths cover
#              both sets (10 paths), and the vector_indexes output is the -v2 set;
#   targets    the decision-14 hard bound 10500 is accepted as a target under voyage; the state's
#              own values (10250 / 10500) and the timeouts are tests/course_inputs.tftest.hcl.
# Runs that must be refused name exactly the checkable object that refuses them.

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

run "voyage_state" {
  command = plan

  assert {
    condition     = var.embedding_provider == "voyage" && terraform_data.embedding_provider_binding.input.embedding_provider == "voyage"
    error_message = "provider env: this plan must select voyage (the voyage state, decision-14)."
  }
  assert {
    condition = alltrue([for e in [local.runtime_environment, local.pipeline_environment] : (
      e.SCHOLARCHAIN_EMBEDDING_PROVIDER == "voyage" &&
      e.SCHOLARCHAIN_EMBEDDING_MODEL_ID == "voyage-4-lite" &&
      e.SCHOLARCHAIN_VOYAGE_API_KEY_SECRET_ARN == "arn:aws:secretsmanager:us-east-1:111122223333:secret:scholarchain/course/voyage-api-key-AbCdEf"
    )])
    error_message = "provider env: the services and pipeline environments must carry provider voyage, model voyage-4-lite and the Voyage secret's ARN."
  }
  assert {
    condition     = !contains(keys(local.runtime_environment), "SCHOLARCHAIN_VOYAGE_API_KEY")
    error_message = "provider env: the API key is never a plain environment value (only an ECS secret)."
  }
  # local.service_secrets and local.pipeline_secrets are exactly the task definitions' secrets
  # (compute.tf); the container definitions themselves are not known during a mocked plan.
  assert {
    condition = jsonencode(sort([
      for k, ss in local.service_secrets : k if contains([for s in ss : s.name], "SCHOLARCHAIN_VOYAGE_API_KEY")
    ])) == jsonencode(["query-api", "query-worker"])
    error_message = "provider injection: exactly query-api and query-worker (the services that embed query text) must receive SCHOLARCHAIN_VOYAGE_API_KEY."
  }
  assert {
    condition = alltrue(flatten([
      for k, ss in merge(local.service_secrets, local.pipeline_secrets) : [
        for s in ss : s.valueFrom == "arn:aws:secretsmanager:us-east-1:111122223333:secret:scholarchain/course/voyage-api-key-AbCdEf" if s.name == "SCHOLARCHAIN_VOYAGE_API_KEY"
      ]
    ]))
    error_message = "provider injection: SCHOLARCHAIN_VOYAGE_API_KEY must come from the Voyage secret's ARN."
  }
  assert {
    condition = (
      contains([for s in local.service_secrets["query-api"] : s.name], "SCHOLARCHAIN_API_KEYS_DOCUMENT") &&
      !contains([for s in local.service_secrets["query-worker"] : s.name], "SCHOLARCHAIN_API_KEYS_DOCUMENT") &&
      alltrue([for k in ["jobs-api", "evidence-api", "graph-api", "explain-api"] : jsonencode([for s in local.service_secrets[k] : s.name]) == jsonencode(["SCHOLARCHAIN_API_KEYS_DOCUMENT"])])
    )
    error_message = "provider injection: the API-key document injection is unchanged (every API has it, query-worker has not), and jobs, evidence, graph and explain get nothing else."
  }
  assert {
    condition     = jsonencode(local.pipeline_secrets["embed-work"]) == jsonencode([{ name = "SCHOLARCHAIN_VOYAGE_API_KEY", valueFrom = "arn:aws:secretsmanager:us-east-1:111122223333:secret:scholarchain/course/voyage-api-key-AbCdEf" }])
    error_message = "provider injection: embed-work must receive exactly SCHOLARCHAIN_VOYAGE_API_KEY from the Voyage secret."
  }
  assert {
    condition     = length(local.pipeline_secrets["storage-loader"]) == 0 && length(local.pipeline_secrets["embed-enqueue"]) == 0
    error_message = "provider injection: storage-loader and embed-enqueue never embed and must receive no secret (so their container definitions get no secrets key)."
  }
  assert {
    condition = length([
      for s in data.aws_iam_policy_document.ecs_execution.statement : s
      if s.sid == "ReadVoyageApiKey" && s.actions == toset(["secretsmanager:GetSecretValue"]) &&
      s.resources == toset(["arn:aws:secretsmanager:us-east-1:111122223333:secret:scholarchain/course/voyage-api-key-AbCdEf"])
    ]) == 1
    error_message = "provider iam: the execution role must read exactly the Voyage secret (GetSecretValue) under voyage."
  }
  assert {
    condition     = length([for s in data.aws_iam_policy_document.loader.statement : s if startswith(coalesce(s.sid, "-"), "InvokeEmbedding")]) == 0 && length(local.embedding_direct_arns) == 0 && length(local.embedding_profiles) == 0
    error_message = "provider iam: under voyage the loader role must have no Bedrock embedding grant."
  }
  assert {
    condition     = length(local.bedrock_direct_arns) == 0 && !contains(keys(local.bedrock_models), "amazon.titan-embed-text-v2:0") && !contains(keys(local.bedrock_models), "voyage-4-lite")
    error_message = "provider iam: under voyage no embedding model is a Bedrock model (only the Haiku inference profile stays)."
  }
  assert {
    condition     = length(local.vector_index_arn) == 5 && alltrue([for a in local.vector_index_arn : endswith(a, "/index/voyage-set")])
    error_message = "provider indexes: the S3 Vectors grants must cover the five -v2 (Voyage) indexes only."
  }
  assert {
    condition     = length(local.loader_semantic) == 10 && jsonencode(local.vector_index_name_list) == jsonencode(sort(concat(values(var.vector_indexes), values(var.voyage_vector_indexes))))
    error_message = "provider indexes: the loader's semantic-context paths must cover both index sets (5 + 5)."
  }
  assert {
    condition     = tomap(output.vector_indexes) == var.voyage_vector_indexes && tomap(output.vector_index_sets.bedrock) == var.vector_indexes && tomap(output.vector_index_sets.voyage) == var.voyage_vector_indexes
    error_message = "provider indexes: vector_indexes must be the active (-v2) set, and vector_index_sets both sets."
  }
  assert {
    condition     = local.config_vector_indexes == var.voyage_vector_indexes && alltrue([for n in values(var.voyage_vector_indexes) : endswith(n, "-v2")]) && alltrue([for n in values(var.vector_indexes) : endswith(n, "-v1")])
    error_message = "provider indexes: the deployed configuration must name the -v2 set; the Bedrock set stays -v1."
  }
  assert {
    condition     = length(aws_s3vectors_index.this) == 5 && length(aws_s3vectors_index.voyage) == 5 && alltrue([for i in aws_s3vectors_index.voyage : i.dimension == 1024 && i.distance_metric == "cosine" && i.data_type == "float32"])
    error_message = "provider indexes: both sets exist (5 + 5), the -v2 set with the same spec (1024, cosine, float32)."
  }
  assert {
    condition     = jsonencode(output.embedding.embedding_services) == jsonencode(["query-api", "query-worker"]) && jsonencode(output.embedding.embedding_pipeline) == jsonencode(["embed-work"]) && output.embedding.voyage_key_injected
    error_message = "provider injection: the embedding output must list query-api, query-worker and embed-work, injected."
  }
}

# Work order 43: the decision-14 hard bound is accepted as a target under voyage (the validation
# allows up to 10500; the bedrock capacity guard would refuse it).
run "target_at_hard_bound" {
  command = plan
  variables {
    embedding_selection_target = 10500
    embedding_max_units        = 10500
  }
  assert {
    condition     = strcontains(local.cmd_enqueue, "'--selection-target', '10500'") && strcontains(local.cmd_enqueue, "'--max-units', '10500'")
    error_message = "provider targets: target 10500 (the decision-14 hard bound) must be accepted under voyage: ${local.cmd_enqueue}"
  }
}

# The switch alone, without the configuration's index names: refused, so Titan query vectors can
# never search the Voyage-bound -v2 indexes. Target 9000 keeps the bedrock capacity guard quiet.
run "bedrock_with_voyage_index_names_refused" {
  command = plan
  variables {
    embedding_provider         = "bedrock"
    embedding_selection_target = 9000
  }
  expect_failures = [terraform_data.embedding_provider_binding]
}

# Voyage is reachable only through the NAT gateway: interface endpoints alone do not suffice. The
# bedrock copy accepts the same toggles (tests/embedding_provider_bedrock.tftest.hcl).
run "voyage_without_nat_refused" {
  command = plan
  variables {
    enable_nat                 = false
    enable_interface_endpoints = true
  }
  expect_failures = [terraform_data.toggle_guards]
}

# The inactive set must not share a name with the active one (one index, one model).
run "index_sets_overlap_refused" {
  command = plan
  variables {
    vector_indexes = {
      researchers       = "researcher-profile-v2"
      communities       = "collaboration-community-v1"
      abstracts         = "paper-abstract-v1"
      paths             = "collaboration-path-v1"
      topicInstitutions = "topic-institution-summary-v1"
    }
  }
  expect_failures = [terraform_data.embedding_provider_binding]
}

# Each logical index has the same base name in both sets (core's catalog needs one per base name).
run "index_base_names_differ_refused" {
  command = plan
  variables {
    vector_indexes = {
      researchers       = "researcher-v1"
      communities       = "collaboration-community-v1"
      abstracts         = "paper-abstract-v1"
      paths             = "collaboration-path-v1"
      topicInstitutions = "topic-institution-summary-v1"
    }
  }
  expect_failures = [terraform_data.embedding_provider_binding]
}

run "unknown_provider_refused" {
  command = plan
  variables {
    embedding_provider = "openai"
  }
  expect_failures = [var.embedding_provider]
}

run "voyage_model_as_bedrock_model_refused" {
  command = plan
  variables {
    embedding_model_id = "voyage-4-lite"
  }
  expect_failures = [var.embedding_model_id]
}
