# EMR release and launch-permission guard (Phase 14 repair 14). A plan of the root module with a
# MOCKED AWS provider: no credentials, no AWS call, no state. Run by
# scripts/tests/test-terraform-emr-release.sh (gate G9 of scripts/check.sh) with
# environments/course.tfvars, and with course.tfvars plus course-all-toggles.tfvars (standing
# cluster present). The refusals are asserted by tests/emr_release_guard.tftest.hcl.
#
# The defect it catches: bounded pipeline run p14-sample-02 failed at CreateCluster because
# RunJobFlow refused Applications [Hadoop, Spark] on the application-specific release
# emr-spark-8.1.0 ("ValidationException: Specified application: Hadoop is invalid."). Its
# selectable applications are AmazonCloudWatchAgent, JupyterEnterpriseGateway, Livy and Spark
# (emr DescribeReleaseLabel, us-east-1, 2026-11-17); Hadoop 3.4.2 (hadoop CLI, MapReduce, YARN,
# HDFS) is installed as components
# (https://docs.aws.amazon.com/emr/latest/ReleaseGuide/emr-spark810-release.html).
# It also asserts the tags that AmazonEMRServicePolicy_v2 (policy version v6) requires to launch a
# cluster in this VPC, which no earlier run reached: the cluster tags carry
# for-use-with-amazon-emr-managed-policies = true (RunInstances and CreateFleet request-tag
# condition), and so do the VPC (emr-spark-8.x creates the EMR service VPC endpoint in it), the
# app subnets and the three EMR-managed security groups
# (https://docs.aws.amazon.com/emr/latest/ManagementGuide/emr-managed-iam-policies.html).
# Phase 14 repair 15 adds the mapred-site classification mapreduce.framework.name = yarn on both
# clusters (review finding: without it the HadoopStage could run in Hadoop's LocalJobRunner on the
# primary node; https://docs.aws.amazon.com/emr/latest/ReleaseGuide/emr-spark810-release.html lists
# mapred-site among the emr-spark-8.1.0 classifications).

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

# Distinct, known IDs, so "CreateCluster uses the tagged subnet and groups" is a real comparison.
override_resource {
  target          = aws_subnet.app
  override_during = plan
  values          = { id = "subnet-mock-app" }
}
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

# Inputs that the environment files leave to the operator (placeholders, never real values).
variables {
  budget_notification_email = "budget-alerts@example.invalid"
  image_tag                 = "0000000000000000000000000000000000000000"
  # TEST-NET-1 (RFC 5737): the real list comes only from TF_VAR_ingress_allowed_cidrs.
  ingress_allowed_cidrs = ["192.0.2.0/24"]
}

run "emr_release_applications_and_launch_tags" {
  command = plan

  # The recorded selectable applications of emr-spark-8.1.0 (DescribeReleaseLabel, 2026-11-17).
  assert {
    condition     = local.emr_release_applications["emr-spark-8.1.0"] == ["AmazonCloudWatchAgent", "JupyterEnterpriseGateway", "Livy", "Spark"]
    error_message = "emr release: the recorded applications of emr-spark-8.1.0 changed; re-record them from emr DescribeReleaseLabel with the date"
  }
  assert {
    condition     = local.emr_release_recorded && length(local.emr_application_violations) == 0
    error_message = "emr release: var.emr_release_label is not recorded, or var.emr_applications holds a name it does not offer: ${jsonencode(local.emr_application_violations)}"
  }

  # What the state machine really sends to RunJobFlow: local.pipeline_definition, which
  # aws_sfn_state_machine.pipeline encodes as its definition (the rendered string is unknown during
  # a mocked plan; scripts/tests/test-terraform-emr-release.sh E1 checks statically that the
  # definition is exactly jsonencode(local.pipeline_definition)).
  assert {
    condition     = local.pipeline_definition.States.CreateCluster.Parameters.ReleaseLabel == var.emr_release_label
    error_message = "emr release: CreateCluster does not use var.emr_release_label"
  }
  assert {
    condition = (
      tolist([for a in local.pipeline_definition.States.CreateCluster.Parameters.Applications : a.Name]) == tolist(var.emr_applications) &&
      alltrue([
        for a in local.pipeline_definition.States.CreateCluster.Parameters.Applications :
        contains(local.emr_release_applications[var.emr_release_label], a.Name)
      ])
    )
    error_message = "emr applications: CreateCluster requests an application that var.emr_release_label does not offer, or not exactly var.emr_applications"
  }
  assert {
    condition = !contains(
      [for a in local.pipeline_definition.States.CreateCluster.Parameters.Applications : a.Name],
      "Hadoop"
    )
    error_message = "emr applications: CreateCluster requests Hadoop, which emr-spark-8.1.0 refuses (pipeline run p14-sample-02)"
  }
  assert {
    condition = alltrue([
      for c in aws_emr_cluster.standing : c.release_label == var.emr_release_label && c.applications == toset(var.emr_applications)
    ])
    error_message = "emr applications: the standing cluster does not use var.emr_release_label and exactly var.emr_applications"
  }

  # MapReduce on YARN (Phase 14 repair 15): both clusters carry the mapred-site classification
  # mapreduce.framework.name = yarn, so the HadoopStage jobs cannot fall back to Hadoop's built-in
  # default "local" (LocalJobRunner) on emr-spark-8.1.0, where Hadoop is not a selected application.
  assert {
    condition = contains(
      local.pipeline_definition.States.CreateCluster.Parameters.Configurations,
      { Classification = "mapred-site", Properties = { "mapreduce.framework.name" = "yarn" } }
    )
    error_message = "emr mapreduce: the CreateCluster Configurations lack mapred-site mapreduce.framework.name = yarn, so the HadoopStage could run in LocalJobRunner"
  }
  assert {
    condition = length([
      for c in local.pipeline_definition.States.CreateCluster.Parameters.Configurations : c
      if c.Classification == "mapred-site"
    ]) == 1
    error_message = "emr mapreduce: the CreateCluster Configurations hold more than one mapred-site classification"
  }
  assert {
    condition = alltrue([
      for c in aws_emr_cluster.standing : contains(
        jsondecode(c.configurations_json),
        { Classification = "mapred-site", Properties = { "mapreduce.framework.name" = "yarn" } }
      )
    ])
    error_message = "emr mapreduce: the standing cluster lacks mapred-site mapreduce.framework.name = yarn"
  }
  # yarn-site is deliberately not set (workflow.tf local.emr_configurations); a yarn-site override
  # of the aux-services list could remove Spark's shuffle service.
  assert {
    condition = !anytrue([
      for c in local.pipeline_definition.States.CreateCluster.Parameters.Configurations : c.Classification == "yarn-site"
    ])
    error_message = "emr mapreduce: a yarn-site classification appeared; review its effect on yarn.nodemanager.aux-services (Spark shuffle) and update this test"
  }

  # EMR-provided S3 classpath (Phase 14 repair 22). The step script reads the jar paths of EMR's
  # S3A connector and the AWS SDK v2 from spark.driver/executor.extraClassPath on the node and
  # appends them per job (infra/emr/steps/scholarchain-stage.sh). A classification that sets a
  # classpath property replaces EMR's value instead of appending to it
  # (https://repost.aws/knowledge-center/emr-spark-classnotfoundexception), and an *-env
  # classification can replace HADOOP_CLASSPATH or SPARK_DIST_CLASSPATH, so neither is allowed on
  # either cluster.
  assert {
    condition = !anytrue(flatten([
      for c in local.pipeline_definition.States.CreateCluster.Parameters.Configurations : [
        for k in keys(try(c.Properties, {})) : length(regexall("(?i)classpath", k)) > 0
      ]
    ]))
    error_message = "emr classpath: a CreateCluster classification sets a classpath property, which replaces the EMR default (S3A and AWS SDK v2 jars); the step script appends per job instead"
  }
  assert {
    condition = !anytrue(flatten([
      for s in aws_emr_cluster.standing : [
        for c in jsondecode(s.configurations_json) : [
          for k in keys(try(c.Properties, {})) : length(regexall("(?i)classpath", k)) > 0
        ]
      ]
    ]))
    error_message = "emr classpath: a standing-cluster classification sets a classpath property, which replaces the EMR default (S3A and AWS SDK v2 jars)"
  }
  assert {
    condition = !anytrue([
      for c in local.pipeline_definition.States.CreateCluster.Parameters.Configurations :
      contains(["hadoop-env", "spark-env", "mapred-env", "yarn-env"], c.Classification)
    ])
    error_message = "emr classpath: an *-env classification appeared on CreateCluster; review whether it replaces HADOOP_CLASSPATH or SPARK_DIST_CLASSPATH (the EMR S3 classpath) and update this test"
  }

  # Launch permissions of AmazonEMRServicePolicy_v2: the managed-policy tag.
  assert {
    condition = contains(
      local.pipeline_definition.States.CreateCluster.Parameters.Tags,
      { Key = "for-use-with-amazon-emr-managed-policies", Value = "true" }
    )
    error_message = "emr tags: the CreateCluster Tags lack for-use-with-amazon-emr-managed-policies = true, so the EMR service role cannot launch the instances"
  }
  assert {
    condition     = alltrue([for c in aws_emr_cluster.standing : lookup(c.tags, "for-use-with-amazon-emr-managed-policies", "") == "true"])
    error_message = "emr tags: the standing cluster lacks for-use-with-amazon-emr-managed-policies = true"
  }
  assert {
    condition     = lookup(aws_vpc.main.tags, "for-use-with-amazon-emr-managed-policies", "") == "true"
    error_message = "emr tags: the VPC lacks for-use-with-amazon-emr-managed-policies = true, so EMR cannot create its service VPC endpoint (emr-spark-8.x private subnets)"
  }
  assert {
    condition = alltrue(concat(
      [for s in aws_subnet.app : lookup(s.tags, "for-use-with-amazon-emr-managed-policies", "") == "true"],
      [for g in [aws_security_group.emr_primary, aws_security_group.emr_core, aws_security_group.emr_service_access] :
      lookup(g.tags, "for-use-with-amazon-emr-managed-policies", "") == "true"]
    ))
    error_message = "emr tags: an app subnet or an EMR-managed security group lacks for-use-with-amazon-emr-managed-policies = true"
  }
  assert {
    condition = (
      local.pipeline_definition.States.CreateCluster.Parameters.Instances.Ec2SubnetId == aws_subnet.app[0].id &&
      local.pipeline_definition.States.CreateCluster.Parameters.Instances.EmrManagedMasterSecurityGroup == aws_security_group.emr_primary.id &&
      local.pipeline_definition.States.CreateCluster.Parameters.Instances.EmrManagedSlaveSecurityGroup == aws_security_group.emr_core.id &&
      local.pipeline_definition.States.CreateCluster.Parameters.Instances.ServiceAccessSecurityGroup == aws_security_group.emr_service_access.id
    )
    error_message = "emr tags: CreateCluster no longer uses the tagged app subnet and EMR security groups asserted above (update this test)"
  }
}
