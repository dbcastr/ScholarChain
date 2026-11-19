# State machine KMS guard (Phase 14 repairs 12 and 13). A plan of the root module with a MOCKED AWS
# provider: no credentials, no AWS call, no state. Run by
# scripts/tests/test-terraform-state-machine-kms.sh (gate G9 of scripts/check.sh) with the
# committed environment variable files.
#
# The defect it catches: StartExecution of the KMS-encrypted pipeline state machine failed with
# KmsAccessDeniedException because the role's only kms:GenerateDataKey grant required
# kms:ViaService = states.<region>.amazonaws.com. Step Functions calls KMS with the execution
# role's own credentials, not through a forward access session, so kms:ViaService never matches
# (https://docs.aws.amazon.com/kms/latest/developerguide/conditions-kms.html, kms:ViaService:
# "only applies for Forward access sessions"); the documented execution-role statement allows
# kms:Decrypt and kms:GenerateDataKey on the key with the condition
# kms:EncryptionContext:aws:states:stateMachineArn = the state machine ARN
# (https://docs.aws.amazon.com/step-functions/latest/dg/encryption-at-rest.html).
#
# For every state machine (each aws_sfn_state_machine of the root module), this test asserts, in
# assertions whose error_message starts with the marker "kms[<state machine>] <kind>:", that:
#   name     the resource's name is the one locals.tf builds the ARN from (so the condition names it);
#   binding  it is encrypted with the customer managed data key and runs as role R, and the inline
#            role policy P is attached to R (the policy attribute of P is unknown during a plan, so
#            that P's policy is data.aws_iam_policy_document.<D>.json, the document checked below,
#            is checked statically in infra/terraform/*.tf by the script named below);
#   count    that document has exactly one statement carrying the
#            kms:EncryptionContext:aws:states:stateMachineArn condition that grants the data key;
#   shape    every statement carrying that condition is exactly: Allow kms:Decrypt and
#            kms:GenerateDataKey on the data key, with exactly one condition, StringEquals
#            kms:EncryptionContext:aws:states:stateMachineArn = [that state machine's ARN];
#   grant    every Allow statement that may grant kms:Decrypt or kms:GenerateDataKey on the data
#            key (the data key ARN, or a trailing-wildcard resource or action that covers it, or any
#            NotAction/NotResource statement) carries either that encryption-context condition
#            (StringEquals, exactly [that state machine's ARN]) or a StringEquals kms:ViaService
#            condition whose values all name a service other than Step Functions (the pipeline
#            role's DecryptStageRecords, ViaService s3, passes), or is exactly the log-delivery
#            statement (kms:GenerateDataKey only, on the data key only, one condition StringLike
#            kms:EncryptionContext:SourceArn = ["arn:aws:logs:us-east-1:111122223333:*"], the
#            mocked account's and Region's CloudWatch Logs ARNs); so a second, unconditioned grant
#            of the key fails (Phase 14 repairs 13 and 14);
#   viaservice no statement of that document carries a kms:ViaService condition naming Step
#            Functions;
#   logdelivery that document has exactly one statement carrying a kms:EncryptionContext:SourceArn
#            condition, and it is exactly: Allow kms:GenerateDataKey on the data key, StringLike
#            kms:EncryptionContext:SourceArn = [local.state_machine_log_source_arn_pattern] (the
#            documented execution-role statement for log delivery of an encrypted state machine;
#            pipeline run p14-sample-02 had 9 denied kms:GenerateDataKey calls and 1 delivered log
#            event without it; Phase 14 repair 14).
# Two further assertions (not per state machine): local.state_machine_log_source_arn_pattern is
# arn:aws:logs:us-east-1:111122223333:* for the mocked account and Region, and the data key policy
# has exactly one delivery.logs.amazonaws.com statement, exactly Allow kms:Decrypt with one
# condition, StringLike kms:EncryptionContext:SourceArn = [that pattern].
# EMR log, EBS and local-disk encryption with the data key (Phase 14 repair 17; pipeline run
# p14-sample-03 terminated its cluster with "Missing Permission to KMS KEY" because EMR's
# kms:GenerateDataKey with the RunJobFlow caller's credentials was denied). Sources:
# https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-plan-debugging.html (log encryption),
# https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-encryption-enable.html (EBS),
# https://docs.aws.amazon.com/ebs/latest/userguide/ebs-encryption-requirements.html (CreateGrant).
#   kms[pipeline] emrlogs     CreateCluster's LogEncryptionKmsKeyId is the data key, and
#            pipeline_states has exactly one EMR statement (a kms:ViaService naming EMR or the
#            aws:elasticmapreduce:clusterId encryption context), exactly: Allow kms:Decrypt and
#            kms:GenerateDataKey on the data key, StringEquals kms:ViaService =
#            [elasticmapreduce.us-east-1.amazonaws.com] (mandatory), StringLikeIfExists
#            kms:EncryptionContext:aws:elasticmapreduce:clusterId = [j-*] (repair 18: the context
#            EMR sends is unknown; the denied CloudTrail event has no requestParameters). The
#            pipeline grant assertion accepts kms:ViaService naming EMR only in that exact shape.
#   kms key policy emrlogs    the two documented EMR service-principal statements, each as a pair
#            (repair 18): one with mandatory ArnLike aws:SourceArn = this account's and Region's
#            clusters, the other with mandatory StringEquals aws:SourceAccount = this account; every
#            other documented key (the other source key, the cluster-ID context, kms:ViaService =
#            S3) with an ...IfExists operator.
#   kms emr_service ebsgrants every kms:CreateGrant of the EMR service role is exactly CreateGrant on
#            the data key with Bool kms:GrantIsForAWSResource = true.
#   kms emr prerequisites     the EMR service role has an unconditioned kms:DescribeKey and the EMR
#            instance role an unconditioned kms:GenerateDataKey and kms:Decrypt on the data key.
# scripts/tests/test-terraform-state-machine-kms.sh checks that every aws_sfn_state_machine in
# infra/terraform/*.tf, whatever its encryption type, has all seven marked assertions here, each
# referring to that state machine, its role and its policy document (coverage, not a mere
# mention), that the role policy named in the binding assertion takes its policy from that
# document, and that private copies with known defects fail this test (mutations).
# Not modelled by the grant assertion (code review covers them): a wildcard in the middle of a
# resource ARN or action, the "?" wildcard, other roles or managed policies attached to R, and the
# key policy apart from its delivery.logs.amazonaws.com statement.

# override_during = plan: the mocked computed attributes (ARNs, IDs) are known during the plan, so
# the policy documents' resources can be compared with aws_kms_key.data.arn without an apply.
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

# Distinct, known values per role, so "the state machine uses role X" is a real comparison.
override_resource {
  target          = aws_iam_role.pipeline_states
  override_during = plan
  values = {
    arn = "arn:aws:iam::111122223333:role/mock-pipeline-states"
    id  = "mock-pipeline-states"
  }
}
override_resource {
  target          = aws_iam_role.service_rollback_states
  override_during = plan
  values = {
    arn = "arn:aws:iam::111122223333:role/mock-service-rollback-states"
    id  = "mock-service-rollback-states"
  }
}

# Inputs that the environment files leave to the operator (placeholders, never real values).
variables {
  budget_notification_email = "budget-alerts@example.invalid"
  image_tag                 = "0000000000000000000000000000000000000000"
  # TEST-NET-1 (RFC 5737): the real list comes only from TF_VAR_ingress_allowed_cidrs.
  ingress_allowed_cidrs = ["192.0.2.0/24"]
}

run "state_machine_kms_statements" {
  command = plan

  # The ARNs the conditions name are the documented state machine ARN form, for the mocked
  # account, Region and partition.
  assert {
    condition = local.state_machine_arns == {
      pipeline         = "arn:aws:states:us-east-1:111122223333:stateMachine:${local.prefix}-pipeline"
      service_rollback = "arn:aws:states:us-east-1:111122223333:stateMachine:${local.prefix}-service-rollback"
    }
    error_message = "local.state_machine_arns is not the state machine ARN form"
  }

  # The log-delivery SourceArn pattern is this account's and Region's CloudWatch Logs ARNs, nothing
  # wider (Phase 14 repair 14).
  assert {
    condition     = local.state_machine_log_source_arn_pattern == "arn:aws:logs:us-east-1:111122223333:*"
    error_message = "local.state_machine_log_source_arn_pattern is not arn:<partition>:logs:<region>:<account>:*"
  }

  # Key policy: exactly one statement names delivery.logs.amazonaws.com, and it is exactly Allow
  # kms:Decrypt with one condition, StringLike kms:EncryptionContext:SourceArn = [that pattern].
  assert {
    condition = length([
      for s in data.aws_iam_policy_document.kms_data.statement : s
      if anytrue([for p in s.principals : contains(p.identifiers, "delivery.logs.amazonaws.com")])
      ]) == 1 && alltrue([
      for s in data.aws_iam_policy_document.kms_data.statement : (
        toset(s.actions) == toset(["kms:Decrypt"]) &&
        coalesce(s.effect, "Allow") == "Allow" &&
        length(s.principals) == 1 &&
        one(s.principals).type == "Service" &&
        toset(one(s.principals).identifiers) == toset(["delivery.logs.amazonaws.com"]) &&
        length(s.condition) == 1 &&
        one(s.condition).test == "StringLike" &&
        one(s.condition).variable == "kms:EncryptionContext:SourceArn" &&
        toset(one(s.condition).values) == toset([local.state_machine_log_source_arn_pattern])
      )
      if anytrue([for p in s.principals : contains(p.identifiers, "delivery.logs.amazonaws.com")])
    ])
    error_message = "kms key policy logdelivery: the data key policy must have exactly one delivery.logs.amazonaws.com statement, exactly: Allow kms:Decrypt, StringLike kms:EncryptionContext:SourceArn = [local.state_machine_log_source_arn_pattern] (Phase 14 repair 14)"
  }

  # Key policy, EMR log encryption (Phase 14 repairs 17 and 18): exactly four statements name an
  # EMR service principal. They are the two documented ones, each as a pair that differs only in
  # which source key is mandatory (repair 18: neither aws:SourceArn nor aws:SourceAccount is
  # documented as always sent):
  #   validate  elasticmapreduce.amazonaws.com: kms:GenerateDataKeyWithoutPlaintext, 3 conditions;
  #   logs      elasticmapreduce.amazonaws.com and persistentappui.elasticmapreduce.amazonaws.com:
  #             kms:Decrypt, kms:GenerateDataKey, 4 conditions, the 4th StringEqualsIfExists
  #             kms:ViaService = [S3 in the Region].
  # Every one has exactly one aws:SourceArn condition (ArnLike or ArnLikeIfExists, = this account's
  # and Region's clusters), exactly one aws:SourceAccount condition (StringEquals or
  # StringEqualsIfExists, = this account), exactly one of those two with the mandatory operator
  # (ArnLike or StringEquals), and StringLikeIfExists
  # kms:EncryptionContext:aws:elasticmapreduce:clusterId = [j-*]; per shape, exactly one statement
  # makes aws:SourceArn mandatory (so the other makes aws:SourceAccount mandatory).
  assert {
    condition = (
      local.emr_cluster_arn_pattern == "arn:aws:elasticmapreduce:us-east-1:111122223333:cluster/j-*" &&
      length([
        for s in data.aws_iam_policy_document.kms_data.statement : s
        if anytrue([for p in s.principals : length(setintersection(p.identifiers, ["elasticmapreduce.amazonaws.com", "persistentappui.elasticmapreduce.amazonaws.com"])) > 0])
        ]) == 4 && length([
        for s in data.aws_iam_policy_document.kms_data.statement : s
        if anytrue([for p in s.principals : length(setintersection(p.identifiers, ["elasticmapreduce.amazonaws.com", "persistentappui.elasticmapreduce.amazonaws.com"])) > 0]) &&
        toset(s.actions) == toset(["kms:GenerateDataKeyWithoutPlaintext"])
        ]) == 2 && alltrue([
        for want in [["kms:GenerateDataKeyWithoutPlaintext"], ["kms:Decrypt", "kms:GenerateDataKey"]] : length([
          for s in data.aws_iam_policy_document.kms_data.statement : s
          if anytrue([for p in s.principals : length(setintersection(p.identifiers, ["elasticmapreduce.amazonaws.com", "persistentappui.elasticmapreduce.amazonaws.com"])) > 0]) &&
          toset(s.actions) == toset(want) &&
          length([for c in s.condition : c if c.test == "ArnLike" && c.variable == "aws:SourceArn"]) == 1
        ]) == 1
        ]) && alltrue([
        for s in data.aws_iam_policy_document.kms_data.statement : (
          coalesce(s.effect, "Allow") == "Allow" &&
          length(s.principals) == 1 &&
          one(s.principals).type == "Service" &&
          length([
            for c in s.condition : c if contains(["ArnLike", "ArnLikeIfExists"], c.test) && c.variable == "aws:SourceArn" &&
            toset(c.values) == toset(["arn:aws:elasticmapreduce:us-east-1:111122223333:cluster/j-*"])
          ]) == 1 &&
          length([
            for c in s.condition : c if contains(["StringEquals", "StringEqualsIfExists"], c.test) && c.variable == "aws:SourceAccount" &&
            toset(c.values) == toset(["111122223333"])
          ]) == 1 &&
          length([
            for c in s.condition : c if(c.test == "ArnLike" && c.variable == "aws:SourceArn") || (c.test == "StringEquals" && c.variable == "aws:SourceAccount")
          ]) == 1 &&
          length([
            for c in s.condition : c if c.test == "StringLikeIfExists" &&
            c.variable == "kms:EncryptionContext:aws:elasticmapreduce:clusterId" && toset(c.values) == toset(["j-*"])
            ]) == 1 && (
            (
              toset(s.actions) == toset(["kms:GenerateDataKeyWithoutPlaintext"]) &&
              toset(one(s.principals).identifiers) == toset(["elasticmapreduce.amazonaws.com"]) &&
              length(s.condition) == 3
              ) || (
              toset(s.actions) == toset(["kms:Decrypt", "kms:GenerateDataKey"]) &&
              toset(one(s.principals).identifiers) == toset(["elasticmapreduce.amazonaws.com", "persistentappui.elasticmapreduce.amazonaws.com"]) &&
              length(s.condition) == 4 &&
              length([
                for c in s.condition : c if c.test == "StringEqualsIfExists" && c.variable == "kms:ViaService" &&
                toset(c.values) == toset(["s3.us-east-1.amazonaws.com"])
              ]) == 1
            )
          )
        )
        if anytrue([for p in s.principals : length(setintersection(p.identifiers, ["elasticmapreduce.amazonaws.com", "persistentappui.elasticmapreduce.amazonaws.com"])) > 0])
      ])
    )
    error_message = "kms key policy emrlogs: the data key policy must have exactly four EMR log-encryption statements, the two documented ones (elasticmapreduce kms:GenerateDataKeyWithoutPlaintext; elasticmapreduce and persistentappui kms:Decrypt, kms:GenerateDataKey with StringEqualsIfExists kms:ViaService = S3) each as a pair, one with mandatory ArnLike aws:SourceArn = [local.emr_cluster_arn_pattern] and StringEqualsIfExists aws:SourceAccount, the other with mandatory StringEquals aws:SourceAccount and ArnLikeIfExists aws:SourceArn, all with StringLikeIfExists kms:EncryptionContext:aws:elasticmapreduce:clusterId = [j-*] (Phase 14 repairs 17 and 18)"
  }

  # EMR service role, EBS encryption grants (Phase 14 repair 17): every statement that may allow
  # kms:CreateGrant is exactly kms:CreateGrant on the data key with Bool kms:GrantIsForAWSResource =
  # true, and there is exactly one.
  assert {
    condition = length([
      for s in data.aws_iam_policy_document.emr_service_inline.statement : s
      if anytrue([
        for a in(s.actions == null ? [] : tolist(s.actions)) :
        lower(a) == "kms:creategrant" || (endswith(a, "*") && startswith("kms:creategrant", lower(trimsuffix(a, "*"))))
      ])
      ]) == 1 && alltrue([
      for s in data.aws_iam_policy_document.emr_service_inline.statement : (
        coalesce(s.effect, "Allow") == "Allow" &&
        toset(s.actions) == toset(["kms:CreateGrant"]) &&
        toset(s.resources) == toset([aws_kms_key.data.arn]) &&
        length(s.condition) == 1 &&
        one(s.condition).test == "Bool" &&
        one(s.condition).variable == "kms:GrantIsForAWSResource" &&
        toset(one(s.condition).values) == toset(["true"])
      )
      if anytrue([
        for a in(s.actions == null ? [] : tolist(s.actions)) :
        lower(a) == "kms:creategrant" || (endswith(a, "*") && startswith("kms:creategrant", lower(trimsuffix(a, "*"))))
      ])
    ])
    error_message = "kms emr_service ebsgrants: the EMR service role must allow kms:CreateGrant on the data key in exactly one statement, exactly: kms:CreateGrant, Bool kms:GrantIsForAWSResource = true (Phase 14 repair 17)"
  }

  # EMR log and local-disk encryption prerequisites (Phase 14 repair 17): the EMR service role may
  # kms:DescribeKey the data key without a condition (observed as a direct call by EMR), and the EMR
  # instance role may kms:GenerateDataKey and kms:Decrypt it without a condition (the nodes call KMS
  # directly for the LUKS key; log-encryption prerequisite).
  assert {
    condition = anytrue([
      for s in data.aws_iam_policy_document.emr_service_inline.statement :
      coalesce(s.effect, "Allow") == "Allow" && contains(s.actions, "kms:DescribeKey") &&
      toset(s.resources) == toset([aws_kms_key.data.arn]) && length(s.condition) == 0
      ]) && anytrue([
      for s in data.aws_iam_policy_document.emr_ec2.statement :
      coalesce(s.effect, "Allow") == "Allow" && contains(s.actions, "kms:GenerateDataKey") && contains(s.actions, "kms:Decrypt") &&
      toset(s.resources) == toset([aws_kms_key.data.arn]) && length(s.condition) == 0
    ])
    error_message = "kms emr prerequisites: the EMR service role needs an unconditioned kms:DescribeKey and the EMR instance role an unconditioned kms:GenerateDataKey and kms:Decrypt on the data key (EMR log and local-disk encryption; Phase 14 repair 17)"
  }

  # ---- pipeline -------------------------------------------------------------------------------
  assert {
    condition     = aws_sfn_state_machine.pipeline.name == local.state_machine_names["pipeline"]
    error_message = "kms[pipeline] name: aws_sfn_state_machine.pipeline is not named local.state_machine_names[\"pipeline\"], so the KMS condition does not name it"
  }
  assert {
    condition = (
      one(aws_sfn_state_machine.pipeline.encryption_configuration).type == "CUSTOMER_MANAGED_KMS_KEY" &&
      one(aws_sfn_state_machine.pipeline.encryption_configuration).kms_key_id == aws_kms_key.data.arn &&
      aws_sfn_state_machine.pipeline.role_arn == aws_iam_role.pipeline_states.arn &&
      aws_iam_role_policy.pipeline_states.role == aws_iam_role.pipeline_states.id
    )
    error_message = "kms[pipeline] binding: the pipeline state machine no longer uses the data key with role pipeline_states and its role policy pipeline_states (update this test with the new key, role or role policy)"
  }
  assert {
    condition = length([
      for s in data.aws_iam_policy_document.pipeline_states.statement : s
      if contains(s.resources, aws_kms_key.data.arn) && length(setintersection(s.actions, ["kms:Decrypt", "kms:GenerateDataKey"])) > 0 &&
      anytrue([for c in s.condition : c.variable == "kms:EncryptionContext:aws:states:stateMachineArn"])
    ]) == 1
    error_message = "kms[pipeline] count: pipeline_states must have exactly one data-key statement scoped by kms:EncryptionContext:aws:states:stateMachineArn"
  }
  assert {
    condition = alltrue([
      for s in data.aws_iam_policy_document.pipeline_states.statement : (
        toset(s.actions) == toset(["kms:Decrypt", "kms:GenerateDataKey"]) &&
        toset(s.resources) == toset([aws_kms_key.data.arn]) &&
        coalesce(s.effect, "Allow") == "Allow" &&
        length(s.condition) == 1 &&
        one(s.condition).test == "StringEquals" &&
        toset(one(s.condition).values) == toset([local.state_machine_arns["pipeline"]])
      )
      if anytrue([for c in s.condition : c.variable == "kms:EncryptionContext:aws:states:stateMachineArn"])
    ])
    error_message = "kms[pipeline] shape: the pipeline_states encryption-context statement must be exactly: Allow kms:Decrypt, kms:GenerateDataKey on the data key, StringEquals kms:EncryptionContext:aws:states:stateMachineArn = [the pipeline state machine ARN]"
  }
  assert {
    condition = alltrue([
      for s in data.aws_iam_policy_document.pipeline_states.statement : (
        anytrue([
          for c in s.condition : c.test == "StringEquals" &&
          lower(c.variable) == "kms:encryptioncontext:aws:states:statemachinearn" &&
          toset(c.values) == toset([local.state_machine_arns["pipeline"]])
        ]) ||
        # kms:ViaService naming services other than Step Functions and EMR (DecryptStageRecords, S3).
        # EMR is accepted only in the exact log-encryption shape below (Phase 14 repair 17).
        anytrue([
          for c in s.condition : c.test == "StringEquals" && lower(c.variable) == "kms:viaservice" &&
          length(c.values) > 0 && alltrue([
            for v in c.values : !startswith(lower(v), "states.") && !startswith(lower(v), "elasticmapreduce.")
          ])
        ]) ||
        # The log-delivery statement (Phase 14 repair 14), exactly: kms:GenerateDataKey only, on the
        # data key only, one condition StringLike kms:EncryptionContext:SourceArn = [this account's
        # and Region's CloudWatch Logs ARN pattern].
        try(
          try(length(s.not_actions), 0) == 0 && try(length(s.not_resources), 0) == 0 &&
          toset([for a in s.actions : lower(a)]) == toset(["kms:generatedatakey"]) &&
          toset(s.resources) == toset([aws_kms_key.data.arn]) &&
          length(s.condition) == 1 &&
          one(s.condition).test == "StringLike" &&
          lower(one(s.condition).variable) == "kms:encryptioncontext:sourcearn" &&
          toset(one(s.condition).values) == toset(["arn:aws:logs:us-east-1:111122223333:*"]),
          false
        ) ||
        # The EMR log-encryption statement (Phase 14 repairs 17 and 18), exactly: kms:Decrypt and
        # kms:GenerateDataKey, on the data key only, exactly two conditions: StringEquals
        # kms:ViaService = ["elasticmapreduce.us-east-1.amazonaws.com"] (the mocked Region;
        # mandatory) and StringLikeIfExists kms:EncryptionContext:aws:elasticmapreduce:clusterId =
        # ["j-*"] (repair 18: the context EMR sends is unknown). Plain StringLike is not accepted.
        try(
          try(length(s.not_actions), 0) == 0 && try(length(s.not_resources), 0) == 0 &&
          toset([for a in s.actions : lower(a)]) == toset(["kms:decrypt", "kms:generatedatakey"]) &&
          toset(s.resources) == toset([aws_kms_key.data.arn]) &&
          length(s.condition) == 2 &&
          length([
            for c in s.condition : c if c.test == "StringEquals" && lower(c.variable) == "kms:viaservice" &&
            toset(c.values) == toset(["elasticmapreduce.us-east-1.amazonaws.com"])
          ]) == 1 &&
          length([
            for c in s.condition : c if c.test == "StringLikeIfExists" &&
            lower(c.variable) == "kms:encryptioncontext:aws:elasticmapreduce:clusterid" && toset(c.values) == toset(["j-*"])
          ]) == 1,
          false
        )
      )
      if coalesce(s.effect, "Allow") == "Allow" && (
        try(length(s.not_actions), 0) > 0 || try(length(s.not_resources), 0) > 0 || (
          anytrue([
            for r in(s.resources == null ? [] : tolist(s.resources)) :
            r == aws_kms_key.data.arn || (endswith(r, "*") && startswith(aws_kms_key.data.arn, trimsuffix(r, "*")))
          ]) &&
          anytrue([
            for a in(s.actions == null ? [] : tolist(s.actions)) :
            contains(["kms:decrypt", "kms:generatedatakey"], lower(a)) || (endswith(a, "*") && (
              startswith("kms:decrypt", lower(trimsuffix(a, "*"))) || startswith("kms:generatedatakey", lower(trimsuffix(a, "*")))
            ))
          ])
        )
      )
    ])
    error_message = "kms[pipeline] grant: pipeline_states grants kms:Decrypt or kms:GenerateDataKey on the data key in a statement scoped neither by the pipeline state machine's encryption context nor by kms:ViaService naming a service other than Step Functions and EMR, and that is neither the exact log-delivery nor the exact EMR log-encryption statement"
  }
  assert {
    condition = alltrue(flatten([
      for s in data.aws_iam_policy_document.pipeline_states.statement : [
        for c in s.condition : !(c.variable == "kms:ViaService" && anytrue([for v in c.values : startswith(v, "states.")]))
      ]
    ]))
    error_message = "kms[pipeline] viaservice: pipeline_states has a kms:ViaService condition naming Step Functions; Step Functions calls KMS with the execution role directly, so it never matches (Phase 14 repair 12)"
  }
  assert {
    condition = length([
      for s in data.aws_iam_policy_document.pipeline_states.statement : s
      if anytrue([for c in s.condition : lower(c.variable) == "kms:encryptioncontext:sourcearn"])
      ]) == 1 && alltrue([
      for s in data.aws_iam_policy_document.pipeline_states.statement : (
        toset(s.actions) == toset(["kms:GenerateDataKey"]) &&
        toset(s.resources) == toset([aws_kms_key.data.arn]) &&
        coalesce(s.effect, "Allow") == "Allow" &&
        length(s.condition) == 1 &&
        one(s.condition).test == "StringLike" &&
        toset(one(s.condition).values) == toset([local.state_machine_log_source_arn_pattern])
      )
      if anytrue([for c in s.condition : lower(c.variable) == "kms:encryptioncontext:sourcearn"])
    ])
    error_message = "kms[pipeline] logdelivery: pipeline_states must have exactly one log-delivery statement, exactly: Allow kms:GenerateDataKey on the data key, StringLike kms:EncryptionContext:SourceArn = [local.state_machine_log_source_arn_pattern] (Phase 14 repair 14)"
  }
  # EMR log encryption (Phase 14 repairs 17 and 18): CreateCluster encrypts the cluster logs with
  # the data key, so the role that calls RunJobFlow (this one) must hold exactly one statement that
  # EMR can use on its behalf. Pipeline run p14-sample-03 failed without it (kms:GenerateDataKey
  # AccessDenied via elasticmapreduce.amazonaws.com). One exact shape is pinned: the documented
  # statement with kms:ViaService = EMR mandatory (StringEquals) and the cluster-ID context checked
  # only when present (StringLikeIfExists; repair 18). Plain StringLike (the repair 17 shape, which
  # fails if EMR omits the context), StringLike kms:ViaService, a wider clusterId value, or no
  # kms:ViaService all fail.
  assert {
    condition = (
      local.emr_states["CreateCluster"].Parameters.LogEncryptionKmsKeyId == aws_kms_key.data.arn &&
      length([
        for s in data.aws_iam_policy_document.pipeline_states.statement : s
        if anytrue([
          for c in s.condition : lower(c.variable) == "kms:encryptioncontext:aws:elasticmapreduce:clusterid" || (
            lower(c.variable) == "kms:viaservice" && anytrue([for v in c.values : startswith(lower(v), "elasticmapreduce.")])
          )
        ])
        ]) == 1 && alltrue([
        for s in data.aws_iam_policy_document.pipeline_states.statement : (
          coalesce(s.effect, "Allow") == "Allow" &&
          toset(s.actions) == toset(["kms:Decrypt", "kms:GenerateDataKey"]) &&
          toset(s.resources) == toset([aws_kms_key.data.arn]) &&
          length(s.condition) == 2 &&
          length([
            for c in s.condition : c if c.test == "StringEquals" && c.variable == "kms:ViaService" &&
            toset(c.values) == toset(["elasticmapreduce.us-east-1.amazonaws.com"])
          ]) == 1 &&
          length([
            for c in s.condition : c if c.test == "StringLikeIfExists" &&
            c.variable == "kms:EncryptionContext:aws:elasticmapreduce:clusterId" && toset(c.values) == toset(["j-*"])
          ]) == 1
        )
        if anytrue([
          for c in s.condition : lower(c.variable) == "kms:encryptioncontext:aws:elasticmapreduce:clusterid" || (
            lower(c.variable) == "kms:viaservice" && anytrue([for v in c.values : startswith(lower(v), "elasticmapreduce.")])
          )
        ])
      ])
    )
    error_message = "kms[pipeline] emrlogs: CreateCluster sets LogEncryptionKmsKeyId = the data key, so pipeline_states must have exactly one EMR statement, exactly: Allow kms:Decrypt, kms:GenerateDataKey on the data key, StringEquals kms:ViaService = [elasticmapreduce.<region>.amazonaws.com], StringLikeIfExists kms:EncryptionContext:aws:elasticmapreduce:clusterId = [j-*] (Phase 14 repairs 17 and 18; p14-sample-03)"
  }

  # ---- service rollback -----------------------------------------------------------------------
  assert {
    condition     = aws_sfn_state_machine.service_rollback.name == local.state_machine_names["service_rollback"]
    error_message = "kms[service_rollback] name: aws_sfn_state_machine.service_rollback is not named local.state_machine_names[\"service_rollback\"], so the KMS condition does not name it"
  }
  assert {
    condition = (
      one(aws_sfn_state_machine.service_rollback.encryption_configuration).type == "CUSTOMER_MANAGED_KMS_KEY" &&
      one(aws_sfn_state_machine.service_rollback.encryption_configuration).kms_key_id == aws_kms_key.data.arn &&
      aws_sfn_state_machine.service_rollback.role_arn == aws_iam_role.service_rollback_states.arn &&
      aws_iam_role_policy.service_rollback_states.role == aws_iam_role.service_rollback_states.id
    )
    error_message = "kms[service_rollback] binding: the service-rollback state machine no longer uses the data key with role service_rollback_states and its role policy service_rollback_states (update this test with the new key, role or role policy)"
  }
  assert {
    condition = length([
      for s in data.aws_iam_policy_document.service_rollback_states.statement : s
      if contains(s.resources, aws_kms_key.data.arn) && length(setintersection(s.actions, ["kms:Decrypt", "kms:GenerateDataKey"])) > 0 &&
      anytrue([for c in s.condition : c.variable == "kms:EncryptionContext:aws:states:stateMachineArn"])
    ]) == 1
    error_message = "kms[service_rollback] count: service_rollback_states must have exactly one data-key statement scoped by kms:EncryptionContext:aws:states:stateMachineArn"
  }
  assert {
    condition = alltrue([
      for s in data.aws_iam_policy_document.service_rollback_states.statement : (
        toset(s.actions) == toset(["kms:Decrypt", "kms:GenerateDataKey"]) &&
        toset(s.resources) == toset([aws_kms_key.data.arn]) &&
        coalesce(s.effect, "Allow") == "Allow" &&
        length(s.condition) == 1 &&
        one(s.condition).test == "StringEquals" &&
        toset(one(s.condition).values) == toset([local.state_machine_arns["service_rollback"]])
      )
      if anytrue([for c in s.condition : c.variable == "kms:EncryptionContext:aws:states:stateMachineArn"])
    ])
    error_message = "kms[service_rollback] shape: the service_rollback_states encryption-context statement must be exactly: Allow kms:Decrypt, kms:GenerateDataKey on the data key, StringEquals kms:EncryptionContext:aws:states:stateMachineArn = [the service-rollback state machine ARN]"
  }
  assert {
    condition = alltrue([
      for s in data.aws_iam_policy_document.service_rollback_states.statement : (
        anytrue([
          for c in s.condition : c.test == "StringEquals" &&
          lower(c.variable) == "kms:encryptioncontext:aws:states:statemachinearn" &&
          toset(c.values) == toset([local.state_machine_arns["service_rollback"]])
        ]) ||
        anytrue([
          for c in s.condition : c.test == "StringEquals" && lower(c.variable) == "kms:viaservice" &&
          length(c.values) > 0 && alltrue([for v in c.values : !startswith(lower(v), "states.")])
        ]) ||
        # The log-delivery statement (Phase 14 repair 14), exactly as in the pipeline grant assertion.
        try(
          try(length(s.not_actions), 0) == 0 && try(length(s.not_resources), 0) == 0 &&
          toset([for a in s.actions : lower(a)]) == toset(["kms:generatedatakey"]) &&
          toset(s.resources) == toset([aws_kms_key.data.arn]) &&
          length(s.condition) == 1 &&
          one(s.condition).test == "StringLike" &&
          lower(one(s.condition).variable) == "kms:encryptioncontext:sourcearn" &&
          toset(one(s.condition).values) == toset(["arn:aws:logs:us-east-1:111122223333:*"]),
          false
        )
      )
      if coalesce(s.effect, "Allow") == "Allow" && (
        try(length(s.not_actions), 0) > 0 || try(length(s.not_resources), 0) > 0 || (
          anytrue([
            for r in(s.resources == null ? [] : tolist(s.resources)) :
            r == aws_kms_key.data.arn || (endswith(r, "*") && startswith(aws_kms_key.data.arn, trimsuffix(r, "*")))
          ]) &&
          anytrue([
            for a in(s.actions == null ? [] : tolist(s.actions)) :
            contains(["kms:decrypt", "kms:generatedatakey"], lower(a)) || (endswith(a, "*") && (
              startswith("kms:decrypt", lower(trimsuffix(a, "*"))) || startswith("kms:generatedatakey", lower(trimsuffix(a, "*")))
            ))
          ])
        )
      )
    ])
    error_message = "kms[service_rollback] grant: service_rollback_states grants kms:Decrypt or kms:GenerateDataKey on the data key in a statement scoped neither by the service-rollback state machine's encryption context nor by kms:ViaService naming a service other than Step Functions"
  }
  assert {
    condition = alltrue(flatten([
      for s in data.aws_iam_policy_document.service_rollback_states.statement : [
        for c in s.condition : !(c.variable == "kms:ViaService" && anytrue([for v in c.values : startswith(v, "states.")]))
      ]
    ]))
    error_message = "kms[service_rollback] viaservice: service_rollback_states has a kms:ViaService condition naming Step Functions; Step Functions calls KMS with the execution role directly, so it never matches (Phase 14 repair 12)"
  }
  assert {
    condition = length([
      for s in data.aws_iam_policy_document.service_rollback_states.statement : s
      if anytrue([for c in s.condition : lower(c.variable) == "kms:encryptioncontext:sourcearn"])
      ]) == 1 && alltrue([
      for s in data.aws_iam_policy_document.service_rollback_states.statement : (
        toset(s.actions) == toset(["kms:GenerateDataKey"]) &&
        toset(s.resources) == toset([aws_kms_key.data.arn]) &&
        coalesce(s.effect, "Allow") == "Allow" &&
        length(s.condition) == 1 &&
        one(s.condition).test == "StringLike" &&
        toset(one(s.condition).values) == toset([local.state_machine_log_source_arn_pattern])
      )
      if anytrue([for c in s.condition : lower(c.variable) == "kms:encryptioncontext:sourcearn"])
    ])
    error_message = "kms[service_rollback] logdelivery: service_rollback_states must have exactly one log-delivery statement, exactly: Allow kms:GenerateDataKey on the data key, StringLike kms:EncryptionContext:SourceArn = [local.state_machine_log_source_arn_pattern] (Phase 14 repair 14)"
  }
}
