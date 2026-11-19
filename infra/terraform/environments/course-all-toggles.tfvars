# REVIEW-ONLY variant: every expensive toggle on, so validate and plan show every resource the
# work order requires. Use only together with course.tfvars, and only with
# `scripts/plan.sh --local-backend` (deploy.sh refuses local-backend plans).
#
# The run IDs and standing-cluster release below are syntactically valid PLACEHOLDERS for the
# plan, not decisions: the run IDs come from a completed bounded pipeline run. The API hostname
# and hosted zone mirror course.tfvars (human decisions 2026-11-14), so this plan reads the real
# human-owned zone and shows the certificate, its validation record and the alias record exactly
# as deploy 2 would create them. The models are the D3 defaults of variables.tf (Claude Haiku 4.5
# through the US inference profile; Titan Text Embeddings V2).
#
# The allowed client CIDRs are not set here (Phase 14 repair 27; personal data, public
# repository): they come from TF_VAR_ingress_allowed_cidrs. For a review plan without it,
# `scripts/plan.sh --review-placeholders` supplies the documentation range TEST-NET-1
# (RFC 5737; scripts/lib/ingress.sh) and records placeholder_ingress_cidrs in the metadata (deploy.sh refuses that plan).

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

api_hosted_zone_name = "scholarchaindcast24.click"
api_domain_name      = "api.scholarchaindcast24.click"

emr_allow_spot_task_capacity = true

# Placeholder release for the standing cluster (the Phase 11 human-gate commit). It deliberately
# differs from image_tag (HEAD) so the review plan shows that the cluster is pinned independently.
# A real value is a commit whose job jars the bounded-pipeline script uploaded to releases/<sha>/.
emr_standing_code_version = "02ce5bf65dc7d08c97bd44a327273b088c3b49f7"
