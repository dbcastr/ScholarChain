#!/usr/bin/env bash
# Remove the ScholarChain course environment. Owner: infra-engineer. Operator: the HUMAN
# ARCHITECT only (deploy-engineer may produce the --dry-run inventory). Agents are blocked from
# running this script by the permission deny rule and the guard hook.
#
# Usage:
#   scripts/cleanup.sh --env course --dry-run
#   scripts/cleanup.sh --env course --execute --confirm "course/<account-id>" [--var-file FILE]...
#
#   --var-file FILE  extra Terraform variable file(s) the deployed plan used on top of
#                    environments/<env>.tfvars (repeatable; same order as at plan time). The
#                    var_files list in the deployed plan's metadata.json names them.
#
# Both modes first LIST every targeted resource (no mutation):
#   T1 resources in the Terraform state (terraform state list, read-only)
#   T2 resources tagged Project=scholarchain, Environment=<env> (Resource Groups Tagging API),
#      which also finds resources outside the state (for example transient EMR clusters)
#   T3 active EMR clusters named <project>-<env>-*, running pipeline executions, and running
#      tasks of the environment's ECS cluster (the pipeline's loader and embedding tasks)
#   T4 per data bucket: current objects, ALL object versions (current and noncurrent, which a
#      force-destroy of a versioned bucket also deletes) with their bytes, and delete markers
#   T5 the T2 resources grouped by the cleanup categories of the course specification, each with
#      what cleanup does to it (local text processing of the T2 list; no further AWS call)
#   T6 the API certificate and the DNS records Terraform created for it (infra/terraform/dns.tf):
#      ACM certificates for api_domain_name, and the records of that hostname (the alias A record
#      and the ACM validation CNAME) in the human-owned zone api_hosted_zone_name. Both names are
#      read from environments/<env>.tfvars and the --var-file files (the last value wins)
#      (scripts/lib/api-hostname.sh sc_tfvar_dns_name and sc_api_dns_inventory).
#   T7 the VPC endpoints in the stack VPC, each marked terraform or NOT-TERRAFORM, the EMR-created
#      one (Name = emr-service-vpce, created by EMR for emr-spark-8.x private-subnet clusters)
#      marked EMR-CREATED (scripts/lib/vpc-endpoints.sh sc_vpce_inventory). The destroy (X3) does
#      not remove a NOT-TERRAFORM endpoint, and while one exists the subnets, security groups and
#      VPC it uses may fail to delete (DependencyViolation). This script LISTS it only; whether
#      --execute should remove it is a pending human decision (Phase 14 repair 15).
# --dry-run stops after the inventory and exits 0. It performs only read calls (sts
# get-caller-identity, terraform init and state list when a backend file exists, tagging
# get-resources, emr list-clusters, stepfunctions list-executions, ecs list-tasks, s3api
# head-bucket and list-object-versions, s3vectors list-indexes, acm list-certificates, route53
# list-hosted-zones-by-name and list-resource-record-sets, ec2 describe-vpcs and
# describe-vpc-endpoints) and writes only the local inventory file. With nothing deployed every section reports "absent" or an empty list, which is the
# "before" baseline the specification asks for.
#
# Cleanup policy (what is preserved; infra/terraform/README.md "Cleanup policy"):
#   - Evidence required for grading lives in Git (reports/, experiments/, docs/agent-runs/), not
#     in the cloud. --execute therefore refuses a dirty tree: every inventory, run manifest,
#     deployment record and archive must be committed first (scripts/archive-evidence.sh gathers
#     them). Cloud copies (the reports and logs buckets, CloudWatch logs) are deleted by the
#     destroy after their evidence is committed.
#   - Terraform state is kept: the remote-state bucket belongs to the separate bootstrap module
#     and is never touched here.
#   - The data KMS key enters its 7-day deletion window (recoverable during it) and is listed as
#     retained by X4. The API-key secret is deleted without a recovery window in cleanup mode
#     (foundation.tf recovery_window_in_days = 0): it holds only key digests, re-created on the
#     next deployment.
#   - The domain registration and its public hosted zone are human-owned and outside Terraform
#     (the stack reads the zone with a data source). Nothing here changes them: the destroy (X3)
#     deletes only the records Terraform created in the zone (the API alias record and the ACM
#     validation record) and the certificate, and this script makes no Route 53 or ACM write call.
#
# --execute additionally requires: an interactive terminal on stdin (explicit human invocation;
# no prompt is shown, the check only refuses non-interactive callers), --confirm equal to
# "<env>/<caller account>", the environment "course" (the only one with a cleanup mode), and a
# clean source tree (all evidence committed; exit 20 otherwise). It:
#   X1 stops running pipeline executions, terminates active environment EMR clusters, and stops
#      running pipeline tasks (task definition families <project>-<env>-pipeline-*), so the ECS
#      cluster can be deleted;
#   X2 plans cleanup_mode=true with the same variable files as the deployment (lifts deletion
#      protection; full plan printed) and REFUSES (exit 80, nothing applied) if that plan would
#      delete or replace anything: X2 may only lift protections. A delete in X2 means the variable
#      files differ from the deployed ones (for example a tier enabled by another var file); pass
#      them with --var-file. One exception is tolerated and listed (cleanup-mode-tolerated.txt):
#      a replacement of an aws_ecs_task_definition. ECS returns defaults that the configuration
#      omits (empty capabilities.add, systemControls, volumesFrom, portMappings; hostPort equal to
#      the container port), so a re-plan of an unchanged stack can replace every task definition
#      (ECS normalization drift). A task definition holds no data, its old revision stays
#      registered (skip_destroy), and X3 removes it from the state anyway. A delete-only action
#      of any type, and a replace or delete of any other type, is still refused
#      (scripts/lib/x2-gate.sh). Only then is the X2 plan applied. The applied replacements
#      register a new revision per family and move the services to it (a rolling deployment that
#      X3 then ends by destroying the services);
#   X3 plans and applies a destroy with cleanup_mode=true (full plan printed);
#   X4 lists what remains (after inventory), including what cleanup deliberately keeps:
#      the remote-state bucket (bootstrap module), the KMS key during its 7-day deletion window,
#      and the human-owned hosted zone and domain registration. A NOT-TERRAFORM VPC endpoint (T7)
#      is not removed by any step; if X3 fails on DependencyViolation, the T7 list names the cause.
#
# Allowed client CIDRs (Phase 14 repairs 27 and 28; scripts/lib/ingress.sh): the ALB client rule's
# state address carries the operator's CIDR, so the T1 state list, the X2 refusal list, the X2
# tolerated list and the X2/X3 plan and apply output pass through sc_redact_ingress before they are
# printed or written to
# the evidence files (both modes; the dry run needs no input for it). The filter hides every IPv4
# literal on alb_https lines, on `# (because key [...]` reason lines and inside alb_https plan
# blocks, so the deployed value is hidden even when the variable is unset or different. On every
# exit, an EXIT trap passes each evidence .log and .txt file to sc_ingress_scrub_file, which
# replaces every IPv4 literal of a file in which sc_ingress_leak_scan still finds a trace.
# --execute refuses the same variable file assignments and empty values as scripts/plan.sh
# (sc_ingress_preflight), and, before any mutation, needs TF_VAR_ingress_allowed_cidrs to equal
# the CIDRs of the ALB client rule in the state whenever the state holds it
# (sc_ingress_state_match, exit 11 when unset or different).
#
# Evidence: reports/deployments/cleanup/<stamp>/ (inventory-before.txt, inventory-after.txt, logs).
# Exit codes: 0 done (or dry run); 2 usage; 11 input missing; 22 account mismatch; 30 terraform;
# 40 AWS; 80 gate refused.
set -euo pipefail
IFS=$'\n\t'
SC_NAME="cleanup"
# shellcheck source=scripts/lib/common.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/common.sh"
# shellcheck source=scripts/lib/api-hostname.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/api-hostname.sh"
# shellcheck source=scripts/lib/vpc-endpoints.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/vpc-endpoints.sh"
# shellcheck source=scripts/lib/ingress.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/ingress.sh"
# shellcheck source=scripts/lib/x2-gate.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/x2-gate.sh"

usage() { sc_usage "${BASH_SOURCE[0]}"; }

env_name=""
mode=""
confirm=""
extra_var_files=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    --env) env_name="${2:-}"; shift 2 ;;
    --dry-run) mode="dry-run"; shift ;;
    --execute) mode="execute"; shift ;;
    --confirm) confirm="${2:-}"; shift 2 ;;
    --var-file)
      [[ -f "${2:-}" ]] || sc_die 2 "--var-file needs an existing file"
      extra_var_files+=("$(cd "$(dirname "$2")" && pwd)/$(basename "$2")")
      shift 2
      ;;
    -h | --help) usage; exit 0 ;;
    *) usage >&2; sc_die 2 "unknown argument: $1" ;;
  esac
done
[[ -n "$env_name" && -n "$mode" ]] || { usage >&2; sc_die 2 "--env and one of --dry-run or --execute are required"; }
sc_validate_env_name "$env_name"

sc_step "preflight"
sc_require_cmd aws terraform jq git timeout
env_tfvars="$(sc_env_tfvars "$env_name")"
region="$(sed -n 's/^region[[:space:]]*=[[:space:]]*"\([a-z0-9-]*\)".*/\1/p' "$env_tfvars" | head -n 1)"
export AWS_REGION="${region:-us-east-1}"
project="scholarchain"
prefix="${project}-${env_name}"

# T6 names: environments/<env>.tfvars, then the --var-file files in order; the last value wins
# (scripts/lib/api-hostname.sh).
api_host="$(sc_tfvar_dns_name api_domain_name "$env_tfvars" "${extra_var_files[@]}")"
api_zone="$(sc_tfvar_dns_name api_hosted_zone_name "$env_tfvars" "${extra_var_files[@]}")"
account="$(sc_caller_account)" || sc_die 40 "sts get-caller-identity failed"
sc_info "account ${account}, Region ${AWS_REGION}, environment ${env_name}"

if [[ "$mode" == "execute" ]]; then
  sc_step "gate: explicit human invocation"
  [[ -t 0 ]] || sc_die 80 "--execute requires an interactive terminal (human invocation); agents may only run --dry-run"
  [[ "$env_name" == "course" ]] || sc_die 80 "cleanup is defined only for the course environment"
  [[ "$confirm" == "${env_name}/${account}" ]] || sc_die 80 "--confirm must be exactly \"${env_name}/<caller account>\" for the account these credentials belong to"
  sc_step "gate: evidence committed (clean source tree)"
  sc_require_clean_tree
fi

evidence="${SC_REPO_ROOT}/reports/deployments/cleanup/$(sc_utc_stamp)"
mkdir -p "$evidence"
# Allowed client CIDRs (header): on every exit, a refusal included, each evidence log or text file
# in which sc_ingress_leak_scan still finds a trace has every IPv4 literal replaced
# (sc_ingress_scrub_file). Local files only; the exit status is kept.
scrub_evidence() {
  local f
  for f in "$evidence"/*.log "$evidence"/*.txt; do
    if [[ -f "$f" ]]; then
      sc_ingress_scrub_file "$f" || sc_warn "${f#"$SC_REPO_ROOT"/} may still hold an allowed client CIDR trace; inspect it locally before committing"
    fi
  done
  return 0
}
trap scrub_evidence EXIT

backend_file="${SC_TF_DIR}/backends/${env_name}.s3.hcl"
state_available=false
if [[ -f "$backend_file" ]]; then
  export SC_TF_WORKDIR="$SC_TF_DIR"
  if sc_tf init -input=false -no-color -lockfile=readonly "-backend-config=${backend_file}" >"$evidence/init.log" 2>&1; then
    state_available=true
  else
    sc_warn "terraform init failed (see init.log); T1 is skipped"
  fi
else
  sc_warn "no ${backend_file#"$SC_REPO_ROOT"/}: no remote state to list (T1 skipped)"
fi

inventory() {
  local out="$1" t2
  # The T2 list, kept for the T5 grouping (a private temporary file, removed below).
  t2="$(mktemp "${TMPDIR:-/tmp}/scholarchain-cleanup-t2.XXXXXX")"
  {
    echo "# ScholarChain cleanup inventory: ${env_name} ${account} ${AWS_REGION} $(sc_utc_now)"
    echo "## T1 Terraform state"
    if $state_available; then
      sc_tf state list -no-color 2>&1 | sc_redact_ingress || echo "(state list failed)"
    else
      echo "(no state available)"
    fi
    echo "## T2 tagged resources (Project=${project}, Environment=${env_name})"
    sc_aws resourcegroupstaggingapi get-resources \
      --tag-filters "Key=Project,Values=${project}" "Key=Environment,Values=${env_name}" \
      --query 'ResourceTagMappingList[].ResourceARN' --output text | tr '\t' '\n' | tee "$t2" || echo "(tagging API call failed)"
    echo "## T3 active EMR clusters and running pipeline executions"
    sc_aws emr list-clusters --active --query "Clusters[?starts_with(Name, '${prefix}')].[Id,Name,Status.State]" --output text || echo "(list-clusters failed)"
    local sm="arn:aws:states:${AWS_REGION}:${account}:stateMachine:${prefix}-pipeline"
    sc_aws stepfunctions list-executions --state-machine-arn "$sm" --status-filter RUNNING \
      --query 'executions[].executionArn' --output text 2>/dev/null | tr '\t' '\n' || echo "(no state machine or no running execution)"
    sc_aws ecs list-tasks --cluster "${prefix}-cluster" --desired-status RUNNING \
      --query 'taskArns' --output text 2>/dev/null | tr '\t' '\n' || echo "(no ECS cluster or no running task)"
    echo "## T4 data that a destroy deletes (per bucket: current objects; all versions, current and noncurrent, with bytes; delete markers)"
    local b
    for b in raw curated graph rag reports logs artifacts access-logs; do
      local name="${prefix}-${b}-${account}"
      if sc_aws s3api head-bucket --bucket "$name" >/dev/null 2>&1; then
        # Every bucket is versioned, and force_destroy deletes every version, so the count is
        # taken over all versions (list-object-versions), not only current objects.
        # shellcheck disable=SC2016 # the backticks are JMESPath literals, not shell expansions
        SC_AWS_TIMEOUT=600 sc_aws s3api list-object-versions --bucket "$name" \
          --query '[length(Versions[?IsLatest] || `[]`), length(Versions || `[]`), sum(Versions[].Size || `[0]`), length(DeleteMarkers || `[]`)]' --output text |
          awk -v n="$name" '{printf "%s current_objects=%s all_versions=%s all_versions_bytes=%s delete_markers=%s\n", n, $1, $2, $3, $4}' ||
          echo "${name} (listing failed)"
      else
        echo "${name} (absent)"
      fi
    done
    echo "## vector bucket"
    sc_aws s3vectors list-indexes --vector-bucket-name "${prefix}-vectors-${account}" --query 'indexes[].indexName' --output text 2>/dev/null |
      tr '\t' '\n' || echo "${prefix}-vectors-${account} (absent)"
    echo "## T5 tagged resources by cleanup category (what cleanup does)"
    categorize <"$t2"
    echo "## T6 API certificate and DNS records (destroyed by X3; the hosted zone and the domain are human-owned and kept)"
    sc_api_dns_inventory "$api_host" "$api_zone"
    echo "## T7 VPC endpoints in the stack VPC (NOT-TERRAFORM ones, such as EMR's emr-service-vpce, are not removed by X3; listed only)"
    sc_vpce_inventory "$project" "$env_name"
  } | tee "$out"
  rm -f -- "$t2"
}

# categorize: reads ARNs (one per line) and prints them under the cleanup categories of the
# course specification ("Cleanup requirements"), with the treatment of each category.
categorize() {
  awk -F: '
    BEGIN {
      n = split("emr ecs network neptune dynamodb vectors opensearch ecr s3 state kms dns zone other", order, " ")
      label["emr"] = "Ephemeral EMR resources: transient clusters terminated (X1); EMR configuration destroyed (X3)"
      label["ecs"] = "ECS services and tasks: pipeline tasks stopped (X1); services, task definitions, cluster destroyed (X3)"
      label["network"] = "Load balancers and networking: ALB, target groups, VPC, subnets, NAT, endpoints destroyed (X3)"
      label["neptune"] = "Neptune: deletion protection lifted (X2), cluster destroyed without a final snapshot (X3)"
      label["dynamodb"] = "DynamoDB tables: deletion protection lifted (X2), tables destroyed (X3)"
      label["vectors"] = "S3 Vectors indexes and vector bucket: deletion denial lifted (X2), destroyed (X3)"
      label["opensearch"] = "Optional OpenSearch: not implemented in this stack"
      label["ecr"] = "ECR images: repository and images destroyed (X3)"
      label["s3"] = "S3 buckets: emptied (all versions) and destroyed (X3) after the evidence is committed to Git"
      label["state"] = "Terraform state: kept (bootstrap module; never touched by cleanup)"
      label["kms"] = "KMS and Secrets Manager: key scheduled for deletion (7-day window, retained meanwhile); API-key secret deleted without recovery window (X3)"
      label["dns"] = "ACM certificate of the API hostname: destroyed (X3) with its validation and alias records (listed in T6)"
      label["zone"] = "Route 53 hosted zone or domain: human-owned, outside Terraform, never touched by cleanup (kept)"
      label["other"] = "Other tagged resources (IAM, logs, alarms, queues, state machines, ...): destroyed (X3)"
    }
    /^arn:/ {
      svc = $3; res = $6; c = "other"
      if (svc == "elasticmapreduce") c = "emr"
      else if (svc == "ecs") c = "ecs"
      else if (svc == "elasticloadbalancing" || svc == "ec2") c = "network"
      else if (svc == "rds" || svc == "neptune-db") c = "neptune"
      else if (svc == "dynamodb") c = "dynamodb"
      else if (svc == "s3vectors") c = "vectors"
      else if (svc == "es" || svc == "aoss") c = "opensearch"
      else if (svc == "ecr") c = "ecr"
      else if (svc == "s3") c = (res ~ /tfstate|terraform-state/) ? "state" : "s3"
      else if (svc == "kms" || svc == "secretsmanager") c = "kms"
      else if (svc == "acm") c = "dns"
      else if (svc == "route53" || svc == "route53domains") c = "zone"
      items[c] = items[c] "  - " $0 "\n"; count[c]++
    }
    END {
      for (i = 1; i <= n; i++) {
        c = order[i]
        printf "### %s: %d\n", label[c], count[c] + 0
        printf "%s", items[c]
      }
    }'
}

sc_step "inventory before cleanup (read-only)"
inventory "$evidence/inventory-before.txt"

if [[ "$mode" == "dry-run" ]]; then
  sc_result "PASS dry run: inventory written to ${evidence#"$SC_REPO_ROOT"/}/inventory-before.txt; nothing was changed"
  exit 0
fi

$state_available || sc_die 80 "no Terraform state available; cleanup of untracked resources is a manual, human-reviewed action"
sc_require_env TF_VAR_budget_notification_email
# Allowed client CIDRs (header), before any mutation: the variable files and the value
# (sc_ingress_preflight), then the value against the ALB client rule's CIDRs in the state list,
# which is captured and never printed (sc_ingress_state_match; exit 11 when unset or different).
sc_ingress_preflight false "$env_tfvars" "${extra_var_files[@]}"
state_addrs="$(sc_tf state list -no-color 2>/dev/null || true)"
sc_ingress_state_match "$state_addrs"
image_tag="$(sc_tf output -raw image_tag 2>/dev/null || true)"
[[ "$image_tag" =~ ^[0-9a-f]{40}$ ]] || image_tag="$(sc_git_sha)"
export TF_VAR_image_tag="$image_tag" TF_IN_AUTOMATION=1 TF_INPUT=0

sc_step "X1 stop running pipeline executions and terminate environment EMR clusters"
sm="arn:aws:states:${AWS_REGION}:${account}:stateMachine:${prefix}-pipeline"
for arn in $(sc_aws stepfunctions list-executions --state-machine-arn "$sm" --status-filter RUNNING --query 'executions[].executionArn' --output text 2>/dev/null | tr '\t' '\n'); do
  sc_info "stop ${arn}"
  sc_aws stepfunctions stop-execution --execution-arn "$arn" --cause "scripts/cleanup.sh" >/dev/null || sc_die 40 "stop-execution failed"
done
mapfile -t clusters < <(sc_aws emr list-clusters --active --query "Clusters[?starts_with(Name, '${prefix}')].Id" --output text | tr '\t' '\n' | sed '/^$/d')
if [[ ${#clusters[@]} -gt 0 ]]; then
  sc_info "terminate ${clusters[*]}"
  sc_aws emr terminate-clusters --cluster-ids "${clusters[@]}" || sc_die 40 "terminate-clusters failed"
fi
# Pipeline tasks have no ECS service, so the destroy would not stop them, and a cluster with
# running tasks cannot be deleted. Stopping an execution already asks Step Functions to stop its
# task (best effort); this catches any task left running. Only the pipeline families are stopped;
# service tasks end when Terraform deletes their services.
for family in storage-loader embed-enqueue embed-work; do
  mapfile -t tasks < <(sc_aws ecs list-tasks --cluster "${prefix}-cluster" --family "${prefix}-pipeline-${family}" \
    --desired-status RUNNING --query 'taskArns' --output text 2>/dev/null | tr '\t' '\n' | sed '/^$/d')
  for task in "${tasks[@]}"; do
    sc_info "stop ${task}"
    sc_aws ecs stop-task --cluster "${prefix}-cluster" --task "$task" --reason "scripts/cleanup.sh" >/dev/null ||
      sc_die 40 "stop-task ${task} failed"
  done
done

var_args=("-var-file=${env_tfvars}")
for f in "${extra_var_files[@]}"; do
  var_args+=("-var-file=${f}")
done
sc_info "variable files: ${env_tfvars#"$SC_REPO_ROOT"/} ${extra_var_files[*]:-}"

sc_step "X2 lift deletion protection (cleanup_mode=true); full plan follows (allowed client CIDR redacted)"
sc_tf plan -input=false -no-color "${var_args[@]}" -var cleanup_mode=true -out="$evidence/cleanup-mode.tfplan" 2>&1 |
  sc_redact_ingress | tee "$evidence/cleanup-mode-plan.log" || sc_die 30 "cleanup-mode plan failed"
sc_step "X2 gate: the cleanup-mode plan may only lift protections (no delete, no replace except task definitions)"
x2_changes="$(sc_tf show -json "$evidence/cleanup-mode.tfplan" | sc_x2_classify)" ||
  sc_die 30 "could not read the cleanup-mode plan"
x2_tolerated="$(sc_x2_select tolerate "$x2_changes")"
x2_deletes="$(sc_x2_select refuse "$x2_changes")"
if [[ -n "$x2_tolerated" ]]; then
  sc_info "tolerated in X2 (aws_ecs_task_definition replacements: ECS normalization drift; no data; X3 removes them from the state):"
  printf '%s\n' "$x2_tolerated" | sc_redact_ingress | tee "$evidence/cleanup-mode-tolerated.txt" | sed 's/^/    tolerated replacement: /'
fi
if [[ -n "$x2_deletes" ]]; then
  printf '%s\n' "$x2_deletes" | sc_redact_ingress | tee "$evidence/cleanup-mode-refused.txt" >&2
  sc_die 80 "the cleanup-mode plan would delete or replace the resources above, so the variable files differ from the deployed ones; nothing was applied. Re-run with the deployment's --var-file(s), or review the destroy separately"
fi
sc_tf apply -input=false -no-color "$evidence/cleanup-mode.tfplan" 2>&1 | sc_redact_ingress |
  tee "$evidence/cleanup-mode-apply.log" || sc_die 30 "cleanup-mode apply failed"

sc_step "X3 destroy (cleanup_mode=true); full plan follows (allowed client CIDR redacted)"
sc_tf plan -destroy -input=false -no-color "${var_args[@]}" -var cleanup_mode=true -out="$evidence/destroy.tfplan" 2>&1 |
  sc_redact_ingress | tee "$evidence/destroy-plan.log" || sc_die 30 "destroy plan failed"
sc_tf apply -input=false -no-color "$evidence/destroy.tfplan" 2>&1 | sc_redact_ingress | tee "$evidence/destroy-apply.log" ||
  sc_die 30 "destroy apply failed; re-run --dry-run to see what remains (a DependencyViolation on a subnet, security group or the VPC can mean a NOT-TERRAFORM VPC endpoint listed in T7)"

sc_step "X4 inventory after cleanup"
inventory "$evidence/inventory-after.txt"
sc_info "kept on purpose: the remote-state bucket (bootstrap module), the KMS key in its 7-day deletion window, and the human-owned hosted zone and domain registration (outside Terraform)"
sc_result "PASS cleanup of ${env_name} in ${account}; evidence ${evidence#"$SC_REPO_ROOT"/}"
