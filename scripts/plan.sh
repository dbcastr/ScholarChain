#!/usr/bin/env bash
# Terraform plan for one ScholarChain environment. Owner: infra-engineer. NEVER applies.
#
# Usage:
#   scripts/plan.sh --env course [--local-backend] [--all-toggles] [--readonly-profile]
#                   [--review-placeholders] [--image-tag SHA]
#
#   --env ENV              environment; reads infra/terraform/environments/ENV.tfvars
#   --local-backend        plan against an EMPTY local state in a private temporary copy of
#                          infra/ (Phase 12 review plans). Without it the S3 backend configured by
#                          infra/terraform/backends/ENV.s3.hcl is used (deploy path).
#   --all-toggles          add environments/ENV-all-toggles.tfvars (review only: every expensive
#                          tier on, so the plan shows every resource). Requires --local-backend.
#   --readonly-profile     AWS_PROFILE from SCHOLARCHAIN_AWS_READONLY_PROFILE (value never printed)
#   --review-placeholders  when TF_VAR_budget_notification_email is unset, use the reserved
#                          address budget-alerts@example.invalid, and when enable_ingress is true
#                          and TF_VAR_ingress_allowed_cidrs is unset, the documentation range
#                          TEST-NET-1 (review plans only; each recorded in the metadata, and
#                          deploy.sh refuses such a plan)
#   --image-tag SHA        services image tag (default: git HEAD)
#
# Inputs (environment, names only): TF_VAR_budget_notification_email (sensitive),
# TF_VAR_ingress_allowed_cidrs (sensitive; required when enable_ingress is true in the variable
# files), SCHOLARCHAIN_AWS_READONLY_PROFILE (with --readonly-profile), TF_PLUGIN_CACHE_DIR
# (optional).
#
# Allowed client CIDRs (Phase 14 repair 27; scripts/lib/ingress.sh): they come only from
# TF_VAR_ingress_allowed_cidrs. A variable file that assigns ingress_allowed_cidrs is refused
# (exit 2); enable_ingress true with the variable unset or an empty list is refused (exit 11)
# unless --review-placeholders supplies the placeholder; enable_ingress false with it unset only
# warns (a teardown plan). The ALB rule's instance address carries the value, so the plan and show
# output is passed through sc_redact_ingress before it is printed or saved (the exact values, and
# every IPv4 literal on alb_https lines, on `# (because key [...]` reason lines and inside alb_https
# plan blocks, so an old or deployed value not in the environment is hidden too). plan.log,
# plan.txt and summary.json are then scanned (sc_ingress_leak_scan: the exact values, and any IPv4
# literal in an alb_https context whatever the environment holds); a trace is exit 31.
#
# Output directory (gitignored, under .terraform/):
#   infra/terraform/.terraform/plans/<env>/<UTC stamp>-<variant>/
#     plan.tfplan   binary plan (contains input values; never commit or share)
#     plan.log      full plan output as printed (the allowed client CIDR redacted)
#     plan.txt      `terraform show` of the plan (the allowed client CIDR redacted)
#     plan.sha256   checksum of plan.tfplan (what the human approves)
#     summary.json  add/change/destroy/replace counts, every action on a stateful resource type
#                   (creations included) and the deletions or replacements among them, IAM
#                   changes with per-action counts, high-cost creations, resource types
#     metadata.json git SHA, dirty flag, target account and Region, backend, variant, var
#                   files, versions, plan file and directory, checksum, counts, and the review
#                   placeholder flags placeholder_email and placeholder_ingress_cidrs
#
# Target account: read once with sts get-caller-identity (read-only, timeout, retried) before
# planning, recorded in metadata.json, and required to be in the environment's
# allowed_account_ids (exit 22 otherwise; the provider refuses other accounts too).
#
# Exit codes: see scripts/lib/common.sh (0 success; 2 usage; 10/11 missing tool or input;
# 22 account not allowed; 30 terraform failure; 31 secret-like text in the plan output; 40 AWS).
set -euo pipefail
IFS=$'\n\t'
SC_NAME="plan"
# shellcheck source=scripts/lib/common.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/common.sh"
# shellcheck source=scripts/lib/ingress.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/ingress.sh"

usage() { sc_usage "${BASH_SOURCE[0]}"; }

env_name=""
local_backend=false
all_toggles=false
readonly_profile=false
review_placeholders=false
image_tag=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    --env) env_name="${2:-}"; shift 2 ;;
    --local-backend) local_backend=true; shift ;;
    --all-toggles) all_toggles=true; shift ;;
    --readonly-profile) readonly_profile=true; shift ;;
    --review-placeholders) review_placeholders=true; shift ;;
    --image-tag) image_tag="${2:-}"; shift 2 ;;
    -h | --help) usage; exit 0 ;;
    *) usage >&2; sc_die 2 "unknown argument: $1" ;;
  esac
done

[[ -n "$env_name" ]] || { usage >&2; sc_die 2 "--env is required"; }
sc_validate_env_name "$env_name"
if $all_toggles && ! $local_backend; then
  sc_die 2 "--all-toggles is a review variant and requires --local-backend"
fi

sc_step "preflight"
sc_require_cmd terraform jq git sha256sum tar timeout aws
tf_version="$(terraform version -json | jq -r .terraform_version)"
[[ "$tf_version" == 1.17.* ]] || sc_die 10 "Terraform 1.17.x required (found ${tf_version})"
sc_info "terraform ${tf_version}"

env_tfvars="$(sc_env_tfvars "$env_name")"
var_files=("$env_tfvars")
variant="defaults"
if $all_toggles; then
  toggles_tfvars="${SC_TF_DIR}/environments/${env_name}-all-toggles.tfvars"
  [[ -f "$toggles_tfvars" ]] || sc_die 2 "missing ${toggles_tfvars}"
  var_files+=("$toggles_tfvars")
  variant="all-toggles"
fi

git_sha="$(sc_git_sha)"
tree_dirty=false
if sc_tree_dirty; then
  tree_dirty=true
  sc_warn "the source tree is dirty: this plan is for review only (deploy.sh refuses it)"
fi
if [[ -z "$image_tag" ]]; then
  image_tag="$git_sha"
fi
[[ "$image_tag" =~ ^[0-9a-f]{40}$ ]] || sc_die 2 "--image-tag must be a 40-hex Git SHA"
export TF_VAR_image_tag="$image_tag"

placeholder_email=false
if [[ -z "${TF_VAR_budget_notification_email:-}" ]]; then
  if $review_placeholders; then
    export TF_VAR_budget_notification_email="budget-alerts@example.invalid"
    placeholder_email=true
    sc_warn "TF_VAR_budget_notification_email unset: using the reserved review address (deploy.sh refuses this plan)"
  else
    sc_die 11 "TF_VAR_budget_notification_email is not set (or pass --review-placeholders for a review plan)"
  fi
fi

# Allowed client CIDRs (header; scripts/lib/ingress.sh). Exits 2 or 11 before any AWS call.
sc_ingress_preflight "$review_placeholders" "${var_files[@]}"
placeholder_ingress="$SC_INGRESS_PLACEHOLDER"

if $readonly_profile; then
  sc_use_readonly_profile
fi
export AWS_REGION
AWS_REGION="$(sc_env_region "$env_name")"

sc_step "target account and Region"
# stderr is discarded: an AWS CLI profile error message would name the profile.
account_id="$(sc_retry 3 5 sc_caller_account 2>/dev/null)" ||
  sc_die 40 "sts get-caller-identity failed (credentials for the target account are required to plan; error text suppressed because it can name the profile)"
[[ "$account_id" =~ ^[0-9]{12}$ ]] || sc_die 40 "sts get-caller-identity returned no 12-digit account"
allowed_accounts="$(sed -n 's/^allowed_account_ids[[:space:]]*=[[:space:]]*\[\(.*\)\].*/\1/p' "$env_tfvars" | tr -d ' "' | head -n 1)"
if [[ -n "$allowed_accounts" && ",${allowed_accounts}," != *",${account_id},"* ]]; then
  sc_die 22 "the credentials belong to account ${account_id}, which is not in allowed_account_ids of ${env_tfvars#"$SC_REPO_ROOT"/} (${allowed_accounts})"
fi
sc_info "TARGET account ${account_id} Region ${AWS_REGION}"
export TF_IN_AUTOMATION=1
export TF_INPUT=0
export TF_PLUGIN_CACHE_DIR="${TF_PLUGIN_CACHE_DIR:-${SC_TF_DIR}/.terraform/plugin-cache}"
mkdir -p "$TF_PLUGIN_CACHE_DIR"

run_dir="${SC_TF_DIR}/.terraform/plans/${env_name}/$(sc_utc_stamp)-${variant}"
mkdir -p "$run_dir"
sc_info "output directory: ${run_dir#"$SC_REPO_ROOT"/}"

sc_step "format check"
terraform fmt -recursive -check "$SC_TF_DIR" || sc_die 30 "terraform fmt -check failed; run terraform fmt -recursive infra/terraform"

if $local_backend; then
  sc_step "prepare private copy with a local backend (review plan; nothing in the repository changes)"
  work_root="$(mktemp -d "${TMPDIR:-/tmp}/scholarchain-plan.XXXXXX")"
  trap 'rm -rf "$work_root"' EXIT
  mkdir -p "$work_root/infra"
  # infra/config holds the deployment configuration that config.tf reads and uploads (D1).
  tar -C "${SC_REPO_ROOT}/infra" --exclude='.terraform' --exclude='*.tfstate' --exclude='*.tfstate.*' \
    --exclude='*.tfplan' -cf - terraform emr config | tar -C "$work_root/infra" -xf -
  rm -rf "$work_root/infra/terraform/bootstrap"
  cat >"$work_root/infra/terraform/zz_local_backend_override.tf" <<EOF
# Generated by scripts/plan.sh --local-backend (temporary copy only).
terraform {
  backend "local" {
    path = "${work_root}/review.tfstate"
  }
}
EOF
  export SC_TF_WORKDIR="$work_root/infra/terraform"
  backend="local"
  init_args=(-input=false -no-color -lockfile=readonly)
else
  backend_file="${SC_TF_DIR}/backends/${env_name}.s3.hcl"
  [[ -f "$backend_file" ]] || sc_die 11 "missing ${backend_file#"$SC_REPO_ROOT"/} (S3 backend not configured; use --local-backend for a review plan)"
  export SC_TF_WORKDIR="$SC_TF_DIR"
  backend="s3"
  init_args=(-input=false -no-color -lockfile=readonly "-backend-config=${backend_file}")
fi

sc_step "terraform init (backend=${backend})"
sc_tf init "${init_args[@]}" || sc_die 30 "terraform init failed"

sc_step "terraform validate"
sc_tf validate -no-color || sc_die 30 "terraform validate failed"

plan_args=(-input=false -no-color "-out=${run_dir}/plan.tfplan")
for f in "${var_files[@]}"; do
  plan_args+=("-var-file=${f}")
done
if [[ "$backend" == "local" ]]; then
  plan_args+=(-lock=false)
fi

sc_step "terraform plan (variant=${variant}; full output follows, allowed client CIDR redacted, and is saved to plan.log)"
set +e
sc_tf plan "${plan_args[@]}" 2>&1 | sc_redact_ingress | tee "${run_dir}/plan.log"
plan_status=${PIPESTATUS[0]}
set -e
[[ "$plan_status" -eq 0 ]] || sc_die 30 "terraform plan failed (exit ${plan_status}); see ${run_dir#"$SC_REPO_ROOT"/}/plan.log"

sc_step "terraform show (allowed client CIDR redacted)"
sc_tf show -no-color "${run_dir}/plan.tfplan" | sc_redact_ingress >"${run_dir}/plan.txt" || sc_die 30 "terraform show failed"

sc_step "checksum"
plan_sha256="$(sc_sha256 "${run_dir}/plan.tfplan")"
printf '%s  plan.tfplan\n' "$plan_sha256" >"${run_dir}/plan.sha256"

sc_step "summary (computed from the JSON plan in memory; the JSON is not written to disk)"
stateful_types='["aws_s3_bucket","aws_dynamodb_table","aws_neptune_cluster","aws_neptune_cluster_instance","aws_s3vectors_vector_bucket","aws_s3vectors_index","aws_sqs_queue","aws_kms_key","aws_secretsmanager_secret","aws_ecr_repository","aws_cloudwatch_log_group","aws_emr_cluster"]'
sc_tf show -json "${run_dir}/plan.tfplan" | jq --argjson stateful "$stateful_types" '
  def acts: .change.actions;
  def is_replace: (acts | index("create")) != null and (acts | index("delete")) != null;
  [.resource_changes[] | select((acts != ["no-op"]) and (acts != ["read"]))] as $rc
  | {
      add:     ([$rc[] | select(acts == ["create"])] | length),
      change:  ([$rc[] | select(acts == ["update"])] | length),
      destroy: ([$rc[] | select(acts == ["delete"])] | length),
      replace: ([$rc[] | select(is_replace)] | length),
      stateful_deletions_or_replacements:
        [$rc[] | select(.type as $t | $stateful | index($t)) | select((acts | index("delete")) != null) | .address],
      stateful_actions:
        [$rc[] | select(.type as $t | $stateful | index($t)) | {address, actions: acts}],
      stateful_action_counts:
        ([$rc[] | select(.type as $t | $stateful | index($t)) | (acts | join("/"))] | group_by(.) | map({(.[0]): length}) | add // {}),
      iam_changes:
        [$rc[] | select(.type | startswith("aws_iam_")) | {address, actions: acts}],
      iam_action_counts:
        ([$rc[] | select(.type | startswith("aws_iam_")) | (acts | join("/"))] | group_by(.) | map({(.[0]): length}) | add // {}),
      high_cost_creations:
        [$rc[] | select((acts | index("create")) != null)
               | select(.type == "aws_nat_gateway" or .type == "aws_neptune_cluster_instance"
                        or .type == "aws_emr_cluster" or .type == "aws_lb"
                        or (.type == "aws_vpc_endpoint" and .change.after.vpc_endpoint_type == "Interface")
                        or (.type == "aws_ecs_service" and (.change.after.desired_count // 0) > 0))
               | .address],
      resource_types: ([$rc[] | .type] | group_by(.) | map({(.[0]): length}) | add // {})
    }' >"${run_dir}/summary.json" || sc_die 30 "could not summarize the plan"

sc_step "secret scan of plan output"
# Shared pattern (scripts/lib/common.sh SC_LEAK_PATTERNS); only file:line is ever printed.
if sc_leak_scan "${run_dir}/plan.log" "${run_dir}/plan.txt"; then
  sc_leak_scan_report "${run_dir}/plan.log" "${run_dir}/plan.txt" | sed "s|^${run_dir}/|    secret-like text at |" >&2
  sc_die 31 "secret-like text found in the plan output; inspect ${run_dir#"$SC_REPO_ROOT"/} locally and do not share it"
fi
if ! $placeholder_email && grep -Fq -- "$TF_VAR_budget_notification_email" "${run_dir}/plan.log" "${run_dir}/plan.txt"; then
  sc_die 31 "the notification address appears in the plan output (it must be redacted as sensitive)"
fi
if sc_ingress_leak_scan "${run_dir}/plan.log" "${run_dir}/plan.txt" "${run_dir}/summary.json"; then
  sc_die 31 "the allowed client CIDR appears in the plan output (value not printed); inspect ${run_dir#"$SC_REPO_ROOT"/} locally and do not share it"
fi
sc_info "no secret-like text found; the notification address and the allowed client CIDR are redacted"

sc_step "metadata"
provider_version="$(sed -n '/registry.terraform.io\/hashicorp\/aws/,/}/s/^[[:space:]]*version[[:space:]]*=[[:space:]]*"\(.*\)"/\1/p' "${SC_TF_DIR}/.terraform.lock.hcl" | head -n 1)"
jq -n \
  --arg env "$env_name" --arg variant "$variant" --arg backend "$backend" \
  --arg git_sha "$git_sha" --argjson tree_dirty "$tree_dirty" --arg image_tag "$image_tag" \
  --arg tf "$tf_version" --arg provider "$provider_version" --arg region "$AWS_REGION" \
  --arg sha "$plan_sha256" --arg created "$(sc_utc_now)" --arg account "$account_id" \
  --arg plan_dir "${run_dir#"$SC_REPO_ROOT"/}" \
  --argjson placeholder_email "$placeholder_email" \
  --argjson placeholder_ingress "$placeholder_ingress" \
  --argjson summary "$(cat "${run_dir}/summary.json")" \
  --args '{
    schemaVersion: "scholarchain-plan-metadata-v1",
    environment: $env, variant: $variant, backend: $backend, account_id: $account, region: $region,
    git_sha: $git_sha, tree_dirty: $tree_dirty, image_tag: $image_tag,
    terraform_version: $tf, aws_provider_version: $provider,
    var_files: $ARGS.positional, placeholder_email: $placeholder_email,
    placeholder_ingress_cidrs: $placeholder_ingress,
    plan_file: "plan.tfplan", plan_dir: $plan_dir, plan_sha256: $sha, created_at: $created,
    counts: {add: $summary.add, change: $summary.change, destroy: $summary.destroy, replace: $summary.replace}
  }' "${var_files[@]#"$SC_REPO_ROOT"/}" >"${run_dir}/metadata.json"

sc_step "plan summary"
printf 'TARGET account %s Region %s environment %s variant %s commit %s%s\n' "$account_id" "$AWS_REGION" \
  "$env_name" "$variant" "$git_sha" "$($tree_dirty && echo ' (dirty tree)' || true)"
jq -r '"add=\(.add) change=\(.change) destroy=\(.destroy) replace=\(.replace)",
       "stateful resource actions: \(.stateful_actions | length) \(.stateful_action_counts | tojson)",
       "stateful deletions or replacements: \(.stateful_deletions_or_replacements | length)",
       (.stateful_deletions_or_replacements[] | "  - \(.)"),
       "IAM resource changes: \(.iam_changes | length) \(.iam_action_counts | tojson)",
       "high-cost creations: \(.high_cost_creations | length)",
       (.high_cost_creations[] | "  - \(.)")' "${run_dir}/summary.json"
printf 'PLAN CHECKSUM sha256:%s\n' "$plan_sha256"
printf 'PLAN DIRECTORY %s\n' "${run_dir#"$SC_REPO_ROOT"/}"
sc_result "PASS variant=${variant} backend=${backend} (plan only; nothing was applied)"
