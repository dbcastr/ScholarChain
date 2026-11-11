# REVIEW-ONLY variant: every expensive toggle on, so validate and plan show every resource the
# work order requires. Use only together with course.tfvars, and only with
# `scripts/plan.sh --local-backend` (deploy.sh refuses local-backend plans).
#
# The run IDs, certificate ARN and standing-cluster release below are syntactically valid
# PLACEHOLDERS for the plan, not decisions: the run IDs come from a completed bounded pipeline
# run, and the certificate from ACM for a domain the human owns. The models are the D3 defaults
# of variables.tf (Claude Haiku 4.5 through the US inference profile; Titan Text Embeddings V2).

enable_nat                 = true
enable_interface_endpoints = true
enable_services            = true
enable_ingress             = true
enable_neptune             = true
enable_emr                 = true

service_desired_counts = {
  query-api    = 1
  jobs-api     = 1
  evidence-api = 1
  graph-api    = 1
  explain-api  = 1
  query-worker = 1
}

# Well-formed RunIds (run-<64 hex>) that no run has: a repeated-digit review placeholder.
services_graph_run_id = "run-1111111111111111111111111111111111111111111111111111111111111111"
services_er_run_id    = "run-2222222222222222222222222222222222222222222222222222222222222222"

ingress_allowed_cidrs   = ["203.0.113.0/24"]
ingress_certificate_arn = "arn:aws:acm:us-east-1:000000000000:certificate/00000000-0000-0000-0000-000000000000"

emr_allow_spot_task_capacity = true

# Placeholder release for the standing cluster (the Phase 11 human-gate commit). It deliberately
# differs from image_tag (HEAD) so the review plan shows that the cluster is pinned independently.
# A real value is a commit whose job jars the bounded-pipeline script uploaded to releases/<sha>/.
emr_standing_code_version = "02ce5bf65dc7d08c97bd44a327273b088c3b49f7"
