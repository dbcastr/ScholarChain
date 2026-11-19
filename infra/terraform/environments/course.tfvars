# course environment (human decisions 2026-11-08: Region us-east-1, environment course,
# cost bound USD 25/month). No secrets and no personal data: the alert address is
# TF_VAR_budget_notification_email, the allowed client CIDRs are TF_VAR_ingress_allowed_cidrs
# (Phase 14 repair 27; the repository is public), and the image tag is the Git SHA that
# scripts/plan.sh passes as TF_VAR_image_tag.
#
# Phase 14 deploy 2 (below) turns on the services and the ALB on top of deploy 1 (NAT). Neptune,
# the interface endpoints and the standing EMR cluster stay off. Every expensive tier is a
# reviewed change to this file (or a reviewed -var override recorded with the plan approval), and
# the cleanup script removes it afterwards.

environment = "course"
region      = "us-east-1"

# The approved account (supplied by the human architect on 2026-11-10; not a secret). The provider
# refuses to plan or apply against any other account, and scripts/deploy.sh refuses an empty list.
allowed_account_ids = ["577638354140"]

budget_limit_usd = 25

# Deploy 1 of Phase 14 (human decision 2026-11-14): foundations plus the NAT gateway, so the
# bounded pipeline's Fargate loader and embedding tasks and EMR have egress, and so the services
# reach Bedrock, S3 Vectors and the other AWS APIs without interface endpoints.
# Deploy 2 of Phase 14 (work order 15, repair 27): enable_services and enable_ingress on, to pass
# the Phase 14 gate (services healthy, image digests, an evidence-backed smoke query from the
# loaded sample data, no critical alarm). Neptune stays off: the served graph run was loaded
# without a Neptune graph (neptune_load false), and the smoke query (a top-5 ranking) is answered
# from the DynamoDB metric and ranking records and S3 Vectors, with no Neptune read.
enable_nat                 = true
enable_interface_endpoints = false
enable_services            = true
enable_ingress             = true
enable_neptune             = false
enable_emr                 = false
enable_flow_logs           = true

# Smallest counts that pass scripts/smoke-test.sh and the Phase 14 gate (infra/terraform/README.md
# "Phase 14 deploy 2"): the smoke test calls query-api (Q1, I1, I2, ERR), jobs-api (H2),
# evidence-api (E1) and explain-api (X1), one task each. graph-api stays at 0: with Neptune off it
# can be live but never ready (its readiness probe and every route read Neptune), and the smoke
# test does not call it. query-worker stays at 0: the smoke query is SYNC and runs in query-api;
# only ASYNC queries need the worker. Changing a count is an expensive scale change (reviewed plan
# plus human approval).
service_desired_counts = {
  query-api    = 1
  jobs-api     = 1
  evidence-api = 1
  graph-api    = 0
  explain-api  = 1
  query-worker = 0
}

# The runs the services serve: bounded pipeline run p14-sample-08 (reports/deployments/
# pipeline-runs/20261118T052900Z-b75d5aef8bc5-p14-sample-08/run-manifest.json). The graph run has
# its RunLedger manifest, 720 metric and ranking items, 86 name-index items and 222 vectors
# (amazon.titan-embed-text-v2:0, 1024 dimensions), and no Neptune graph.
services_graph_run_id = "run-ca9c3d303757ff3416c05498816b76591c6e63c00ff110cd29e5382812a3e765"
services_er_run_id    = "run-19fac4e6bd8f7f78cba4208025ac8dcb8d27a11f6ef09f0a3a4c7c4534519adf"

# The client addresses allowed to reach the ALB on 443 are NOT set here: export
# TF_VAR_ingress_allowed_cidrs (an HCL list such as '["<address>/32"]') before scripts/plan.sh and
# scripts/deploy.sh. plan.sh refuses this file if it assigns ingress_allowed_cidrs, and refuses an
# unset or empty value while enable_ingress is true (variables.tf, scripts/lib/ingress.sh).

# API hostname (dns.tf). The domain and its public hosted zone were registered by the human
# through Route 53 Domains and stay outside Terraform (read with a data source, never created,
# imported or deleted). The ACM certificate and its DNS validation record were created in deploy 1,
# so the certificate is already ISSUED when deploy 2 turns enable_ingress on.
api_hosted_zone_name = "scholarchaindcast24.click"
api_domain_name      = "api.scholarchaindcast24.click"

cleanup_mode = false
