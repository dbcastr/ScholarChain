# EMR network guard (Phase 14 repair 19). A plan of the root module with a MOCKED AWS provider: no
# credentials, no AWS call, no state. Run by scripts/tests/test-terraform-emr-network.sh (gate G9
# of scripts/check.sh) with environments/course.tfvars, and with course.tfvars plus
# course-all-toggles.tfvars (interface endpoints and the standing cluster present).
#
# The defect it catches: bounded pipeline run p14-sample-04 launched cluster j-06593701VZKBQVVVFXB5
# in the private app subnet, and EMR terminated it after 31 min in bootstrap with VALIDATION_ERROR
# "The security group sg-0bc31bc2d137b5071 for the master instance i-0e001af06c71f505b does not
# have any egress rule". The three EMR-managed groups were declared with no rules: EMR adds only
# the missing INBOUND rules to custom managed groups, the AWS provider removes the default
# allow-all egress, so the nodes reached neither S3 nor EMR's service VPC endpoint.
# Source of the required rules:
# https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-man-sec-groups.html (private-subnet
# tables and "Editing outbound rules").
#
# Assertions (error_message prefix "emr network[<group>] <rule>:"), on the planned
# aws_vpc_security_group_egress_rule.emr instances, for the primary and the core group:
#   any        the group has at least one Terraform-managed egress rule (the p14-sample-04 state);
#   primary    all traffic to the primary group;
#   core       all traffic to the core group;
#   service    TCP 443 to the service-access group (cluster manager through EMR's service VPC
#              endpoint on emr-spark-8.x; S3 over HTTPS for EMR 5.30.0 and later);
#   s3         all TCP (at least 80 to 443) to the S3 gateway endpoint's prefix list;
#   nat        with the NAT gateway, TCP 443 to 0.0.0.0/0, and no such rule without it;
#   endpoints  TCP 443 to the interface endpoints' group, which admits the group on 443.
# And, not per group:
#   guard      local.emr_egress_violations is empty (the precondition on the state machine and the
#              standing cluster refuses the plan otherwise; Phase 14 repair 20 added the key
#              aws_api_path: the NAT gateway, or interface endpoints for every service in
#              local.emr_node_endpoint_services);
#   ownership  aws_vpc_security_group_egress_rule.emr holds rules on the primary and core groups only;
#   exact      (Phase 14 repair 20) the set of planned security-group rules that name an EMR group,
#              as the rule's group or as its referenced group, is EXACTLY the expected set below,
#              one tuple direction|group|protocol|from|to|target per rule, compared as sorted
#              lists (so a duplicate fails as well). So a broader port range, another protocol,
#              another destination (a CIDR, a prefix list, another group), any Terraform ingress
#              rule on an EMR group (EMR writes those; a Terraform copy would fail with
#              InvalidPermission.Duplicate), or an EMR group as the source of any ingress other
#              than the endpoints group's TCP 443 fails the test. The tuples come from the
#              aws_vpc_security_group_ingress_rule and aws_vpc_security_group_egress_rule resources
#              listed between the "rule-coverage" markers. Since repair 21 a rule is left out only
#              when its group and its referenced group (if any) are both one of the known non-EMR
#              mock IDs (sg-mock-other, sg-mock-endpoints), so a rule on a literal sg- ID, a
#              variable or a data-source ID is compared too, and fails.
#              What enforces that the list is complete is the N1 text scan of
#              scripts/tests/test-terraform-emr-network.sh over infra/terraform/*.tf: it refuses a
#              rule resource of those two types (any name Terraform accepts) missing from the list,
#              any aws_security_group_rule resource, any inline ingress or egress block, attribute
#              or dynamic block in an aws_security_group or aws_default_security_group, any
#              *.tf.json file, any module block, any resource or data header not in the terraform
#              fmt form, any literal sg- ID in a .tf or environment file, and any
#              aws_security_group(s) data source. Residuals, covered by code review only: the scan
#              is text, not HCL (it fails closed on what it does not parse, as listed); it does not
#              look for rules created by other means (a provisioner, another resource type that
#              writes rules); and this assertion sees only the rule instances of the mocked plan
#              with the variable files the test passes, so a rule whose count or for_each is empty
#              under the mock (a data-source collection, a variable no tested file sets) is not
#              compared;
#   wiring     CreateCluster and the standing cluster use the three groups asserted here.
# Runs without the NAT gateway (variables set in the run block, so they do not depend on the
# variable files passed on the command line):
#   no_nat_no_endpoints_refused           enable_nat = false and enable_interface_endpoints = false
#                                         (the variables.tf defaults): the plan must fail on the
#                                         pipeline state machine's precondition (EMR network guard);
#   no_nat_endpoints_without_kms_refused  interface endpoints on, but without kms: must fail too;
#   no_nat_with_endpoints                 interface endpoints on with the default services: passes,
#                                         with no CIDR egress on the EMR groups.

mock_provider "aws" {
  override_during = plan

  mock_resource "aws_kms_key" {
    defaults = {
      arn    = "arn:aws:kms:us-east-1:111122223333:key/00000000-0000-4000-8000-000000000000"
      key_id = "00000000-0000-4000-8000-000000000000"
    }
  }
  # Every other security group gets one known ID, so the ownership assertion can compare the
  # security_group_id of each rule during the plan (the EMR groups are overridden below).
  mock_resource "aws_security_group" {
    defaults = { id = "sg-mock-other" }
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

# Distinct, known IDs, so "a rule references group X" is a real comparison.
override_resource {
  target          = aws_security_group.emr_primary
  override_during = plan
  values          = { id = "sg-mock-emr-primary" }
}
override_resource {
  target          = aws_security_group.emr_core
  override_during = plan
  values          = { id = "sg-mock-emr-core" }
}
override_resource {
  target          = aws_security_group.emr_service_access
  override_during = plan
  values          = { id = "sg-mock-emr-service-access" }
}
override_resource {
  target          = aws_security_group.endpoints
  override_during = plan
  values          = { id = "sg-mock-endpoints" }
}
override_resource {
  target          = aws_vpc_endpoint.s3
  override_during = plan
  values          = { id = "vpce-mock-s3", prefix_list_id = "pl-mock-s3" }
}
override_resource {
  target          = aws_vpc_endpoint.dynamodb
  override_during = plan
  values          = { id = "vpce-mock-dynamodb", prefix_list_id = "pl-mock-dynamodb" }
}

variables {
  budget_notification_email = "budget-alerts@example.invalid"
  image_tag                 = "0000000000000000000000000000000000000000"
  # TEST-NET-1 (RFC 5737): the real list comes only from TF_VAR_ingress_allowed_cidrs.
  ingress_allowed_cidrs = ["192.0.2.0/24"]
}

run "emr_security_group_egress" {
  command = plan

  # ---- primary ---------------------------------------------------------------------------------
  assert {
    condition     = length([for r in aws_vpc_security_group_egress_rule.emr : r if r.security_group_id == "sg-mock-emr-primary"]) > 0
    error_message = "emr network[primary] any: the EMR primary group has no egress rule (pipeline run p14-sample-04: VALIDATION_ERROR, no egress rule)"
  }
  assert {
    condition     = anytrue([for r in aws_vpc_security_group_egress_rule.emr : r.security_group_id == "sg-mock-emr-primary" && r.ip_protocol == "-1" && r.referenced_security_group_id == "sg-mock-emr-primary"])
    error_message = "emr network[primary] primary: no all-traffic egress from the primary group to itself"
  }
  assert {
    condition     = anytrue([for r in aws_vpc_security_group_egress_rule.emr : r.security_group_id == "sg-mock-emr-primary" && r.ip_protocol == "-1" && r.referenced_security_group_id == "sg-mock-emr-core"])
    error_message = "emr network[primary] core: no all-traffic egress from the primary group to the core group (YARN, HDFS)"
  }
  assert {
    condition     = anytrue([for r in aws_vpc_security_group_egress_rule.emr : r.security_group_id == "sg-mock-emr-primary" && r.ip_protocol == "tcp" && r.from_port == 443 && r.to_port == 443 && r.referenced_security_group_id == "sg-mock-emr-service-access"])
    error_message = "emr network[primary] service: no TCP 443 egress from the primary group to the service-access group (cluster manager through the EMR service VPC endpoint)"
  }
  assert {
    condition     = anytrue([for r in aws_vpc_security_group_egress_rule.emr : r.security_group_id == "sg-mock-emr-primary" && r.ip_protocol == "tcp" && try(r.from_port <= 80 && r.to_port >= 443, false) && r.prefix_list_id == "pl-mock-s3"])
    error_message = "emr network[primary] s3: no TCP egress (80 to 443 at least) from the primary group to the S3 prefix list"
  }
  assert {
    condition     = anytrue([for r in aws_vpc_security_group_egress_rule.emr : r.security_group_id == "sg-mock-emr-primary" && r.ip_protocol == "tcp" && r.from_port == 443 && r.to_port == 443 && r.cidr_ipv4 == "0.0.0.0/0"]) == var.enable_nat
    error_message = "emr network[primary] nat: TCP 443 egress to 0.0.0.0/0 must exist exactly when enable_nat (KMS local-disk encryption, EMR, CloudWatch)"
  }
  assert {
    condition     = anytrue([for r in aws_vpc_security_group_egress_rule.emr : r.security_group_id == "sg-mock-emr-primary" && r.ip_protocol == "tcp" && r.from_port == 443 && r.to_port == 443 && r.referenced_security_group_id == "sg-mock-endpoints"]) && anytrue([for r in aws_vpc_security_group_ingress_rule.endpoint_clients : r.referenced_security_group_id == "sg-mock-emr-primary" && r.from_port == 443])
    error_message = "emr network[primary] endpoints: no TCP 443 path from the primary group to the interface endpoints' group"
  }

  # ---- core ------------------------------------------------------------------------------------
  assert {
    condition     = length([for r in aws_vpc_security_group_egress_rule.emr : r if r.security_group_id == "sg-mock-emr-core"]) > 0
    error_message = "emr network[core] any: the EMR core group has no egress rule"
  }
  assert {
    condition     = anytrue([for r in aws_vpc_security_group_egress_rule.emr : r.security_group_id == "sg-mock-emr-core" && r.ip_protocol == "-1" && r.referenced_security_group_id == "sg-mock-emr-primary"])
    error_message = "emr network[core] primary: no all-traffic egress from the core group to the primary group"
  }
  assert {
    condition     = anytrue([for r in aws_vpc_security_group_egress_rule.emr : r.security_group_id == "sg-mock-emr-core" && r.ip_protocol == "-1" && r.referenced_security_group_id == "sg-mock-emr-core"])
    error_message = "emr network[core] core: no all-traffic egress from the core group to itself"
  }
  assert {
    condition     = anytrue([for r in aws_vpc_security_group_egress_rule.emr : r.security_group_id == "sg-mock-emr-core" && r.ip_protocol == "tcp" && r.from_port == 443 && r.to_port == 443 && r.referenced_security_group_id == "sg-mock-emr-service-access"])
    error_message = "emr network[core] service: no TCP 443 egress from the core group to the service-access group"
  }
  assert {
    condition     = anytrue([for r in aws_vpc_security_group_egress_rule.emr : r.security_group_id == "sg-mock-emr-core" && r.ip_protocol == "tcp" && try(r.from_port <= 80 && r.to_port >= 443, false) && r.prefix_list_id == "pl-mock-s3"])
    error_message = "emr network[core] s3: no TCP egress (80 to 443 at least) from the core group to the S3 prefix list"
  }
  assert {
    condition     = anytrue([for r in aws_vpc_security_group_egress_rule.emr : r.security_group_id == "sg-mock-emr-core" && r.ip_protocol == "tcp" && r.from_port == 443 && r.to_port == 443 && r.cidr_ipv4 == "0.0.0.0/0"]) == var.enable_nat
    error_message = "emr network[core] nat: TCP 443 egress to 0.0.0.0/0 must exist exactly when enable_nat"
  }
  assert {
    condition     = anytrue([for r in aws_vpc_security_group_egress_rule.emr : r.security_group_id == "sg-mock-emr-core" && r.ip_protocol == "tcp" && r.from_port == 443 && r.to_port == 443 && r.referenced_security_group_id == "sg-mock-endpoints"]) && anytrue([for r in aws_vpc_security_group_ingress_rule.endpoint_clients : r.referenced_security_group_id == "sg-mock-emr-core" && r.from_port == 443])
    error_message = "emr network[core] endpoints: no TCP 443 path from the core group to the interface endpoints' group"
  }

  # ---- not per group ---------------------------------------------------------------------------
  assert {
    condition     = length(local.emr_egress_violations) == 0
    error_message = "emr network[all] guard: local.emr_egress_violations is not empty: ${jsonencode(local.emr_egress_violations)}"
  }
  assert {
    condition = alltrue([
      for r in aws_vpc_security_group_egress_rule.emr : contains(["sg-mock-emr-primary", "sg-mock-emr-core"], r.security_group_id)
    ])
    error_message = "emr network[all] ownership: aws_vpc_security_group_egress_rule.emr holds a rule outside the primary and core groups"
  }
  # exact: every rule of every rule resource of the root module, as a tuple, compared as sorted
  # lists, so a duplicate counts too. Phase 14 repair 21: a rule is left out only when it provably
  # names no EMR group, that is when its group AND its referenced group (if any) are one of the two
  # known non-EMR mock IDs (sg-mock-other, which every security group without an override gets,
  # and sg-mock-endpoints). A rule that names an EMR group, or a group ID that is none of the mock
  # IDs (a literal sg- ID, a variable, a data source: the mock provider gives those a random
  # value), is kept and must be in the expected set, so it fails. N1 of
  # scripts/tests/test-terraform-emr-network.sh compares the resources between the rule-coverage
  # markers with the rule resources declared in infra/terraform/*.tf.
  assert {
    condition = sort([for o in flatten([
      # rule-coverage: begin
      [for r in aws_vpc_security_group_egress_rule.emr : { d = "out", r = r }],
      [for r in aws_vpc_security_group_egress_rule.alb_to_api : { d = "out", r = r }],
      [for r in aws_vpc_security_group_egress_rule.workload_gateway_endpoints : { d = "out", r = r }],
      [for r in aws_vpc_security_group_egress_rule.workload_interface_endpoints : { d = "out", r = r }],
      [for r in aws_vpc_security_group_egress_rule.workload_neptune : { d = "out", r = r }],
      [for r in aws_vpc_security_group_egress_rule.workload_https_nat : { d = "out", r = r }],
      [for r in [aws_vpc_security_group_egress_rule.neptune_s3_gateway] : { d = "out", r = r }],
      [for r in aws_vpc_security_group_ingress_rule.alb_https : { d = "in", r = r }],
      [for r in aws_vpc_security_group_ingress_rule.api_from_alb : { d = "in", r = r }],
      [for r in aws_vpc_security_group_ingress_rule.neptune_clients : { d = "in", r = r }],
      [for r in aws_vpc_security_group_ingress_rule.endpoint_clients : { d = "in", r = r }],
      # rule-coverage: end
      ]) : "${o.d}|${o.r.security_group_id}|${o.r.ip_protocol}|${o.r.from_port == null ? "*" : o.r.from_port}|${o.r.to_port == null ? "*" : o.r.to_port}|${join("+", compact([o.r.referenced_security_group_id, o.r.prefix_list_id, o.r.cidr_ipv4, o.r.cidr_ipv6]))}" if !(contains(["sg-mock-other", "sg-mock-endpoints"], o.r.security_group_id) && (o.r.referenced_security_group_id == null || contains(["sg-mock-other", "sg-mock-endpoints"], o.r.referenced_security_group_id)))
      ]) == sort(concat([
        "out|sg-mock-emr-primary|-1|*|*|sg-mock-emr-primary",
        "out|sg-mock-emr-primary|-1|*|*|sg-mock-emr-core",
        "out|sg-mock-emr-primary|tcp|443|443|sg-mock-emr-service-access",
        "out|sg-mock-emr-primary|tcp|0|65535|pl-mock-s3",
        "out|sg-mock-emr-primary|tcp|443|443|sg-mock-endpoints",
        "out|sg-mock-emr-core|-1|*|*|sg-mock-emr-primary",
        "out|sg-mock-emr-core|-1|*|*|sg-mock-emr-core",
        "out|sg-mock-emr-core|tcp|443|443|sg-mock-emr-service-access",
        "out|sg-mock-emr-core|tcp|0|65535|pl-mock-s3",
        "out|sg-mock-emr-core|tcp|443|443|sg-mock-endpoints",
        "in|sg-mock-endpoints|tcp|443|443|sg-mock-emr-primary",
        "in|sg-mock-endpoints|tcp|443|443|sg-mock-emr-core",
        ], var.enable_nat ? [
        "out|sg-mock-emr-primary|tcp|443|443|0.0.0.0/0",
        "out|sg-mock-emr-core|tcp|443|443|0.0.0.0/0",
    ] : []))
    error_message = "emr network[all] exact: the security-group rules that name an EMR group are not exactly the expected set (direction|group|protocol|from|to|target: EMR egress to both EMR groups, 443 to the service-access group, 0-65535 to the S3 prefix list, 443 to the endpoints group, 443 to 0.0.0.0/0 only with the NAT gateway, and the endpoints group's 443 ingress from primary and core; nothing else, no duplicate)"
  }
  assert {
    condition = (
      local.pipeline_definition.States.CreateCluster.Parameters.Instances.EmrManagedMasterSecurityGroup == "sg-mock-emr-primary" &&
      local.pipeline_definition.States.CreateCluster.Parameters.Instances.EmrManagedSlaveSecurityGroup == "sg-mock-emr-core" &&
      local.pipeline_definition.States.CreateCluster.Parameters.Instances.ServiceAccessSecurityGroup == "sg-mock-emr-service-access" &&
      alltrue([for c in aws_emr_cluster.standing : c.ec2_attributes[0].emr_managed_master_security_group == "sg-mock-emr-primary" && c.ec2_attributes[0].emr_managed_slave_security_group == "sg-mock-emr-core" && c.ec2_attributes[0].service_access_security_group == "sg-mock-emr-service-access"])
    )
    error_message = "emr network[all] wiring: CreateCluster or the standing cluster no longer uses the EMR groups asserted here (update this test)"
  }
}

# Neither the NAT gateway nor interface endpoints: the EMR nodes would have no path to KMS
# (local-disk encryption) or the regional EMR API, so the plan must fail on the guard. The other
# toggles are set here so the run does not depend on the variable files (enable_services needs
# egress too, through terraform_data.toggle_guards, and the standing cluster carries the same
# precondition).
run "no_nat_no_endpoints_refused" {
  command = plan

  variables {
    # Provider fixture (Phase 15 work orders 43 and 45): the toggle guards refuse voyage without
    # NAT, and EMR egress does not depend on the embedding provider, so these no-NAT runs plan
    # bedrock in either provider state of course.tfvars: the Bedrock set takes the index names the
    # configuration carries (the active set of the first run), the Voyage set disjoint -v9 names,
    # so the provider binding holds, with the bedrock-sized target. A test fixture, not a
    # deployable state.
    embedding_provider         = "bedrock"
    embedding_selection_target = 9250
    vector_indexes             = run.emr_security_group_egress.vector_indexes
    voyage_vector_indexes      = { researchers = "researcher-profile-v9", communities = "collaboration-community-v9", abstracts = "paper-abstract-v9", paths = "collaboration-path-v9", topicInstitutions = "topic-institution-summary-v9" }
    enable_nat                 = false
    enable_interface_endpoints = false
    enable_services            = false
    enable_ingress             = false
    enable_emr                 = false
  }

  expect_failures = [aws_sfn_state_machine.pipeline]
}

run "no_nat_endpoints_without_kms_refused" {
  command = plan

  variables {
    # Provider fixture (Phase 15 work orders 43 and 45): the toggle guards refuse voyage without
    # NAT, and EMR egress does not depend on the embedding provider, so these no-NAT runs plan
    # bedrock in either provider state of course.tfvars: the Bedrock set takes the index names the
    # configuration carries (the active set of the first run), the Voyage set disjoint -v9 names,
    # so the provider binding holds, with the bedrock-sized target. A test fixture, not a
    # deployable state.
    embedding_provider          = "bedrock"
    embedding_selection_target  = 9250
    vector_indexes              = run.emr_security_group_egress.vector_indexes
    voyage_vector_indexes       = { researchers = "researcher-profile-v9", communities = "collaboration-community-v9", abstracts = "paper-abstract-v9", paths = "collaboration-path-v9", topicInstitutions = "topic-institution-summary-v9" }
    enable_nat                  = false
    enable_interface_endpoints  = true
    interface_endpoint_services = ["ecr.api", "ecr.dkr", "logs", "secretsmanager", "sqs", "sts", "bedrock-runtime", "s3vectors", "elasticmapreduce", "monitoring"]
    enable_services             = false
    enable_ingress              = false
    enable_emr                  = false
  }

  expect_failures = [aws_sfn_state_machine.pipeline]
}

run "no_nat_with_endpoints" {
  command = plan

  variables {
    # Provider fixture (Phase 15 work orders 43 and 45): the toggle guards refuse voyage without
    # NAT, and EMR egress does not depend on the embedding provider, so these no-NAT runs plan
    # bedrock in either provider state of course.tfvars: the Bedrock set takes the index names the
    # configuration carries (the active set of the first run), the Voyage set disjoint -v9 names,
    # so the provider binding holds, with the bedrock-sized target. A test fixture, not a
    # deployable state.
    embedding_provider         = "bedrock"
    embedding_selection_target = 9250
    vector_indexes             = run.emr_security_group_egress.vector_indexes
    voyage_vector_indexes      = { researchers = "researcher-profile-v9", communities = "collaboration-community-v9", abstracts = "paper-abstract-v9", paths = "collaboration-path-v9", topicInstitutions = "topic-institution-summary-v9" }
    enable_nat                 = false
    enable_interface_endpoints = true
    enable_services            = false
    enable_ingress             = false
    enable_emr                 = false
  }

  assert {
    condition     = length(local.emr_egress_violations) == 0 && length(local.emr_node_endpoints_missing) == 0
    error_message = "emr network[all] no-nat: with the default interface endpoints and no NAT gateway the guard must pass: ${jsonencode(local.emr_egress_violations)}, missing ${jsonencode(local.emr_node_endpoints_missing)}"
  }
  assert {
    condition     = length(aws_route.app_nat) == 0 && alltrue([for r in aws_vpc_security_group_egress_rule.emr : r.cidr_ipv4 == null && r.cidr_ipv6 == null])
    error_message = "emr network[all] no-nat: without the NAT gateway no EMR egress rule may name a CIDR (no https-nat rule)"
  }
  assert {
    condition     = length(aws_vpc_security_group_egress_rule.emr) == 10
    error_message = "emr network[all] no-nat: expected the 10 EMR egress rules without the two https-nat rules"
  }
}
