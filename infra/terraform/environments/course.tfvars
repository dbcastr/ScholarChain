# course environment (human decisions 2026-11-08: Region us-east-1, environment course,
# cost bound USD 25/month). No secrets: the alert address is TF_VAR_budget_notification_email and
# the image tag is the Git SHA that scripts/plan.sh passes as TF_VAR_image_tag.
#
# Every expensive tier is off and every service runs 0 tasks. Turning a tier on is a reviewed
# change to this file (or a reviewed -var override recorded with the plan approval), and
# scripts/cleanup.sh removes it afterwards.

environment = "course"
region      = "us-east-1"

# The approved account (supplied by the human architect on 2026-11-10; not a secret). The provider
# refuses to plan or apply against any other account, and scripts/deploy.sh refuses an empty list.
allowed_account_ids = ["577638354140"]

budget_limit_usd = 25

enable_nat                 = false
enable_interface_endpoints = false
enable_services            = false
enable_ingress             = false
enable_neptune             = false
enable_emr                 = false
enable_flow_logs           = true

service_desired_counts = {
  query-api    = 0
  jobs-api     = 0
  evidence-api = 0
  graph-api    = 0
  explain-api  = 0
  query-worker = 0
}

cleanup_mode = false
