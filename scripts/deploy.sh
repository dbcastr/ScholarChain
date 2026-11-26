#!/usr/bin/env bash
# Deploy one approved ScholarChain plan. Owner: infra-engineer. Operator: deploy-engineer, only
# after the human architect has approved the plan checksum, account, Region and cost.
#
# Usage:
#   scripts/deploy.sh --env course --plan-dir infra/terraform/.terraform/plans/course/<run> \
#                     --approval-record docs/agent-runs/phase-NN/plan-approval.md
#
# Human flow, in this order (a commit cannot contain its own SHA, so the approval is a later
# commit that changes nothing but the record):
#   1. commit the code (commit C) and, from that clean commit, build the image (`sbt dockerLocal`
#      tags it scholarchain-services:<C>);
#   2. plan at C from the clean tree with the S3 backend: scripts/plan.sh --env <env>
#      (metadata.json records git_sha C and the plan checksum);
#   3. write the approval record under docs/agent-runs/ with git_sha C (from metadata.json) and
#      the plan checksum, and commit ONLY that file (commit A, a child of C);
#   4. deploy-engineer runs this script at A with the plan directory from step 2.
#
# Gates, in order (each failure stops before any mutation):
#   1. the source tree is clean (no uncommitted or untracked files);
#   2. the plan was made by scripts/plan.sh with the S3 backend, from a clean tree, with no review
#      placeholders, variant "defaults", and its image tag equals its git_sha (= approved commit C);
#   3. sha256(plan.tfplan) equals the plan metadata AND the approval record;
#   4. the approval record is committed and unmodified under docs/agent-runs/, names this
#      environment, Region, the plan's git_sha, the plan checksum and an account, and has
#      `approved_by` and `cost_bound_usd`; HEAD equals C or descends from it with a diff limited
#      to the approval record (any other drift refuses: re-plan and re-approve);
#   5. the caller's account equals the approved account, and the plan's allowed_account_ids
#      contains it;
#   6. (Phase 15 work order 66; scripts/lib/stateful-gate.sh) when the plan deletes or replaces any
#      stateful resource (the plan summary's stateful_deletions_or_replacements: Neptune cluster or
#      instance, DynamoDB table, S3 bucket, vector bucket or index, queue, KMS key, secret, ECR
#      repository, log group, EMR cluster), the record must carry
#      `stateful_deletions_approved: <exactly that count>` (a plain decimal 1-9999, compared as a
#      string) AND standard input must be an interactive terminal. The terminal check refuses
#      ordinary non-interactive callers only (a pty-allocating wrapper would pass it); the
#      controls are the exact count, which only the human writes in the committed record, and the
#      permission prompt, and by procedure the human architect runs such a plan in their own
#      terminal. A plan without such a change is unaffected.
# Approval record format (one "key: value" per line, written and committed by the human):
#   environment: course
#   region: us-east-1
#   account_id: <12 digits>
#   git_sha: <40 hex, the plan metadata's git_sha>
#   plan_sha256: <64 hex>
#   cost_bound_usd: 25
#   approved_by: <name>
#   stateful_deletions_approved: <N>   (only for a plan with N stateful deletions or replacements;
#                                        the human then runs this script in their own terminal)
#
# Then: record the pre-deployment ECS state (rollback target; a failure to read the current state
# stops the deployment), push the services image tagged with the approved SHA (immutable),
# `terraform apply <approved plan file>` (never a fresh plan, never -auto-approve), wait for
# services, run scripts/smoke-test.sh against the approved SHA, and on a failed verification
# record VERIFICATION_FAILED and run the rollback gate (scripts/rollback.sh --from-deploy).
#
# Deployed revisions: after the services settle and before the smoke test, deployed-images.json
# records the ECR image digest of the approved tag (sha256:..., not only the tag), every service
# and pipeline task definition's family, revision and image, and for every running service its
# primary task definition and the image digests its running tasks report. deployment.json carries
# the digest. If these reads fail after a passing smoke test, the record says
# SUCCEEDED_EVIDENCE_INCOMPLETE and the script exits 40 (no rollback: verification passed).
#
# Smoke-test inputs: when the plan enables services and ingress, SCHOLARCHAIN_SMOKE_API_KEY (a
# bearer API key whose digest is in the API-key secret; sent to curl on stdin, never printed) is
# required, and the plan must carry the api_base_url output (https://<api_domain_name>, the host
# of the Terraform-managed ALB certificate). SCHOLARCHAIN_API_BASE_URL is optional; when set it
# must equal that output. Gate 5 refuses before any mutation when the key is missing or malformed,
# the output is missing or malformed, or the two URLs differ.
#
# Evidence: reports/deployments/<UTC stamp>-<sha12>/ (deployment.json, pre-deploy-state.json,
# outputs.json, deployed-images.json, smoke-test.json, apply.log). It is untracked when this script ends, so the tree
# is dirty until the human commits it. A later bounded pipeline run does NOT reuse this approval
# record: it needs that evidence committed (commit P, including outputs.json) and its own record
# naming P, the outputs.json checksum, a run_id and an expiry (scripts/run-bounded-pipeline.sh,
# infra/terraform/README.md "Human approval flow for a bounded pipeline run").
#
# Inputs (names only): AWS_PROFILE (deployment principal), TF_VAR_budget_notification_email,
# TF_VAR_ingress_allowed_cidrs (only when the approved plan's ingress_allowed_cidrs is not empty;
# it must hold the same CIDRs), SCHOLARCHAIN_SMOKE_API_KEY (only when services and ingress are
# on), SCHOLARCHAIN_API_BASE_URL (optional; must equal the plan's api_base_url when set).
# Allowed client CIDRs (Phase 14 repair 27; scripts/lib/ingress.sh): gate 2 refuses a plan made
# with the review placeholder (placeholder_ingress_cidrs, or metadata older than the flag); gate 5
# (sc_ingress_plan_inputs) refuses a plan that enables ingress with no CIDR, and, when the plan
# has CIDRs, an unset, malformed or different TF_VAR_ingress_allowed_cidrs. The apply output is
# passed through sc_redact_ingress before it is printed or saved to apply.log (every IPv4 literal
# on alb_https lines, such as `...alb_https["<old cidr>"]: Destroying...`, and the exact values);
# then sc_ingress_scrub_file replaces every IPv4 literal of apply.log if the scan still finds a
# trace there.
# The first apply also waits for the ACM certificate of the API hostname to be issued
# (infra/terraform/dns.tf, bounded at 30 minutes inside the SC_TF_TIMEOUT of 3600 s).
# Exit codes: scripts/lib/common.sh (2 malformed input, 11 missing input, 20 dirty tree,
# 21 approval mismatch, 22 account mismatch, 23 plan metadata refused, 24 image missing,
# 30 terraform, 40 AWS, 50 smoke failed, 61 rollback failed).
set -euo pipefail
IFS=$'\n\t'
SC_NAME="deploy"
# shellcheck source=scripts/lib/common.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/common.sh"
# shellcheck source=scripts/lib/api-hostname.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/api-hostname.sh"
# shellcheck source=scripts/lib/ingress.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/ingress.sh"
# shellcheck source=scripts/lib/stateful-gate.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/stateful-gate.sh"

usage() { sc_usage "${BASH_SOURCE[0]}"; }

env_name=""
plan_dir=""
approval=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --env) env_name="${2:-}"; shift 2 ;;
    --plan-dir) plan_dir="${2:-}"; shift 2 ;;
    --approval-record) approval="${2:-}"; shift 2 ;;
    -h | --help) usage; exit 0 ;;
    *) usage >&2; sc_die 2 "unknown argument: $1" ;;
  esac
done
[[ -n "$env_name" && -n "$plan_dir" && -n "$approval" ]] || { usage >&2; sc_die 2 "--env, --plan-dir and --approval-record are required"; }
sc_validate_env_name "$env_name"

sc_step "preflight"
sc_require_cmd terraform aws docker jq git sha256sum timeout
sc_require_env TF_VAR_budget_notification_email
plan_dir="$(cd "$plan_dir" && pwd)"
meta="${plan_dir}/metadata.json"
plan_file="${plan_dir}/plan.tfplan"
[[ -f "$meta" && -f "$plan_file" ]] || sc_die 23 "plan directory lacks metadata.json or plan.tfplan"

sc_step "gate 1: clean source tree"
sc_require_clean_tree
head_sha="$(sc_git_sha)"

sc_step "gate 2: plan metadata"
m() { jq -r "$1" "$meta"; }
[[ "$(m .schemaVersion)" == "scholarchain-plan-metadata-v1" ]] || sc_die 23 "unknown plan metadata schema"
[[ "$(m .backend)" == "s3" ]] || sc_die 23 "the plan used the $(m .backend) backend; only S3-backend plans are deployable"
[[ "$(m .environment)" == "$env_name" ]] || sc_die 23 "the plan is for environment $(m .environment)"
[[ "$(m .variant)" == "defaults" ]] || sc_die 23 "the plan variant $(m .variant) is review-only"
[[ "$(m .tree_dirty)" == "false" ]] || sc_die 23 "the plan was made from a dirty tree"
[[ "$(m .placeholder_email)" == "false" ]] || sc_die 23 "the plan used the review placeholder address"
[[ "$(m .placeholder_ingress_cidrs)" == "false" ]] ||
  sc_die 23 "the plan used the review placeholder client CIDR, or predates the ingress CIDR check (placeholder_ingress_cidrs is $(m .placeholder_ingress_cidrs)); re-plan with TF_VAR_ingress_allowed_cidrs exported"
git_sha="$(m .git_sha)"
[[ "$git_sha" =~ ^[0-9a-f]{40}$ ]] || sc_die 23 "the plan metadata git_sha is not a 40-hex SHA"
[[ "$(m .image_tag)" == "$git_sha" ]] || sc_die 23 "the plan's image tag $(m .image_tag) is not its own commit ${git_sha}"
region="$(m .region)"

sc_step "gate 3: plan checksum"
actual_sha="$(sc_sha256 "$plan_file")"
[[ "$actual_sha" == "$(m .plan_sha256)" ]] || sc_die 21 "plan.tfplan checksum ${actual_sha} differs from its metadata"

sc_step "gate 4: human approval record and commit binding"
sc_require_tracked_file "$approval"
for key in environment region account_id git_sha plan_sha256 cost_bound_usd approved_by; do
  [[ -n "$(sc_record_field "$approval" "$key")" ]] || sc_die 21 "approval record lacks '${key}:'"
done
[[ "$(sc_record_field "$approval" environment)" == "$env_name" ]] || sc_die 21 "approval record environment differs"
[[ "$(sc_record_field "$approval" region)" == "$region" ]] || sc_die 21 "approval record Region differs"
[[ "$(sc_record_field "$approval" git_sha)" == "$git_sha" ]] || sc_die 21 "approval record git_sha differs from the plan's git_sha ${git_sha}"
[[ "$(sc_record_field "$approval" plan_sha256)" == "$actual_sha" ]] || sc_die 21 "approval record plan checksum differs from plan.tfplan"
approved_account="$(sc_record_field "$approval" account_id)"
[[ "$approved_account" =~ ^[0-9]{12}$ ]] || sc_die 21 "approval record account_id is not 12 digits"
sc_require_approved_commit "$git_sha" "$approval"
sc_info "approved by $(sc_record_field "$approval" approved_by); cost bound USD $(sc_record_field "$approval" cost_bound_usd)"

sc_step "gate 5: account and Region"
export AWS_REGION="$region"
caller_account="$(sc_caller_account)" || sc_die 40 "sts get-caller-identity failed"
[[ "$caller_account" == "$approved_account" ]] || sc_die 22 "credentials belong to account ${caller_account}, approval names ${approved_account}"
export SC_TF_WORKDIR="$SC_TF_DIR"
backend_file="${SC_TF_DIR}/backends/${env_name}.s3.hcl"
[[ -f "$backend_file" ]] || sc_die 11 "missing ${backend_file}"
sc_tf init -input=false -no-color -lockfile=readonly "-backend-config=${backend_file}" >/dev/null || sc_die 30 "terraform init failed"
plan_json="$(sc_tf show -json "$plan_file")" || sc_die 30 "terraform show -json of the approved plan failed"
allowed="$(jq -r '.variables.allowed_account_ids.value // [] | join(",")' <<<"$plan_json")"
[[ ",${allowed}," == *",${approved_account},"* ]] || sc_die 22 "the plan's allowed_account_ids (${allowed:-empty}) does not contain the approved account"
# The smoke test's HTTP checks run when services and ingress are on; their inputs must exist now,
# not after the apply (a missing key would otherwise fail verification and trigger a rollback).
# The base URL is the approved plan's api_base_url output (https://<api_domain_name>, the host the
# Terraform-managed certificate names); smoke-test.sh reads the same value from outputs.json.
# scripts/lib/api-hostname.sh (exit 11 key missing or SCHOLARCHAIN_API_BASE_URL differs, 23
# output missing, 2 malformed URL); its self-test is scripts/tests/test-api-hostname-lib.sh.
sc_api_smoke_inputs "$plan_json"
# The allowed client CIDRs of the approved plan (scripts/lib/ingress.sh; header). Before any
# mutation; exits 2, 11 or 23, naming the variable only.
sc_ingress_plan_inputs "$plan_json"

sc_step "gate 6: stateful deletions or replacements (data destruction is human-executed)"
# Before any mutation (scripts/lib/stateful-gate.sh; header gate 6). The list is the plan
# summary's, computed from the approved plan file itself.
stateful_deletions="$(sc_stateful_deletions "$plan_json")" || sc_die 30 "could not summarize the approved plan's stateful changes"
stdin_interactive=false
[[ -t 0 ]] && stdin_interactive=true
sc_stateful_gate "$stateful_deletions" "$(sc_record_field "$approval" stateful_deletions_approved)" "$stdin_interactive"

evidence="${SC_REPO_ROOT}/reports/deployments/$(sc_utc_stamp)-${git_sha:0:12}"
mkdir -p "$evidence"
deployment_id="$(basename "$evidence")"
sc_info "evidence: ${evidence#"$SC_REPO_ROOT"/}"

image_digest=""
write_record() {
  jq -n --arg id "$deployment_id" --arg env "$env_name" --arg sha "$git_sha" --arg head "$head_sha" \
    --arg plan "$actual_sha" --arg approval "${approval#"$SC_REPO_ROOT"/}" \
    --arg account "$approved_account" --arg region "$region" --arg result "$1" \
    --arg at "$(sc_utc_now)" --arg digest "$image_digest" \
    '{schemaVersion:"scholarchain-deployment-v1", deploymentId:$id, environment:$env, gitSha:$sha,
      headSha:$head, planSha256:$plan, approvalRecord:$approval, account:$account, region:$region,
      imageDigest:(if $digest == "" then null else $digest end),
      result:$result, recordedAt:$at}' >"${evidence}/deployment.json"
}

# record_deployed <outputs.json>: writes deployed-images.json (read-only ECR and ECS calls) and
# sets image_digest. Returns non-zero when any read fails; the file then lists the failures.
record_deployed() {
  local out="$1" repo_url repo_name ok=0 tds='[]' svcs='[]' errors='[]' svc td desc
  repo_url="$(jq -r '.ecr_repository_url.value // empty' "$out")"
  repo_name="${repo_url#*/}"
  if image_digest="$(sc_retry 3 5 sc_aws ecr describe-images --repository-name "$repo_name" \
    --image-ids "imageTag=${git_sha}" --query 'imageDetails[0].imageDigest' --output text)" &&
    [[ "$image_digest" == sha256:* ]]; then
    sc_info "deployed image ${repo_url}:${git_sha} digest ${image_digest}"
  else
    image_digest=""
    errors="$(jq -c '. + ["ecr describe-images for the approved tag failed"]' <<<"$errors")"
    ok=1
  fi
  while IFS=$'\t' read -r svc td; do
    [[ -n "$svc" ]] || continue
    if desc="$(sc_retry 3 5 sc_aws ecs describe-task-definition --task-definition "$td" \
      --query 'taskDefinition.{arn:taskDefinitionArn,family:family,revision:revision,status:status,image:containerDefinitions[0].image}' --output json)"; then
      tds="$(jq -c --arg n "$svc" --argjson d "$desc" '. + [{name:$n} + $d]' <<<"$tds")"
    else
      errors="$(jq -c --arg n "$svc" '. + ["describe-task-definition " + $n + " failed"]' <<<"$errors")"
      ok=1
    fi
  done < <(jq -r '((.task_definition_arns.value // {}) | to_entries[] | "\(.key)\t\(.value)"),
                   ((.pipeline_task_definition_arns.value // {}) | to_entries[] | "pipeline-\(.key)\t\(.value)")' "$out")
  local c
  c="$(jq -r '.ecs_cluster_name.value // empty' "$out")"
  for svc in $(jq -r '.ecs_services.value // {} | to_entries[] | select(.value > 0) | .key' "$out"); do
    local primary arns digests
    if primary="$(sc_aws ecs describe-services --cluster "$c" --services "$svc" --query 'services[0].taskDefinition' --output text)" &&
      arns="$(sc_aws ecs list-tasks --cluster "$c" --service-name "$svc" --desired-status RUNNING --query 'taskArns' --output json)"; then
      digests='[]'
      if [[ "$(jq 'length' <<<"$arns")" -gt 0 ]]; then
        local -a task_arns
        mapfile -t task_arns < <(jq -r '.[]' <<<"$arns")
        digests="$(sc_aws ecs describe-tasks --cluster "$c" --tasks "${task_arns[@]}" \
          --query 'tasks[].{task:taskArn,taskDefinition:taskDefinitionArn,imageDigest:containers[0].imageDigest}' --output json)" ||
          { digests='[]'; errors="$(jq -c --arg n "$svc" '. + ["describe-tasks " + $n + " failed"]' <<<"$errors")"; ok=1; }
      fi
      svcs="$(jq -c --arg n "$svc" --arg p "$primary" --argjson t "$digests" '. + [{service:$n, primaryTaskDefinition:$p, runningTasks:$t}]' <<<"$svcs")"
    else
      errors="$(jq -c --arg n "$svc" '. + ["describe-services or list-tasks " + $n + " failed"]' <<<"$errors")"
      ok=1
    fi
  done
  jq -n --arg id "$deployment_id" --arg sha "$git_sha" --arg repo "$repo_url" --arg digest "$image_digest" \
    --argjson tds "$tds" --argjson svcs "$svcs" --argjson errors "$errors" --arg at "$(sc_utc_now)" \
    '{schemaVersion:"deployed-images-v1", deploymentId:$id, imageTag:$sha, repository:$repo,
      imageDigest:(if $digest == "" then null else $digest end),
      imageReference:(if $digest == "" then null else ($repo + "@" + $digest) end),
      taskDefinitions:$tds, services:$svcs, errors:$errors, recordedAt:$at}' >"${evidence}/deployed-images.json"
  return "$ok"
}

sc_step "record pre-deployment state (rollback target)"
# Fail loudly: an unreadable state must never be mistaken for a first deployment, because the
# rollback target would then be silently empty.
if ! prior_outputs="$(sc_tf output -json -no-color 2>"${evidence}/prior-outputs.err")"; then
  cat "${evidence}/prior-outputs.err" >&2
  sc_die 30 "terraform output failed; refusing to deploy without a readable rollback target (see ${evidence#"$SC_REPO_ROOT"/}/prior-outputs.err)"
fi
jq -e 'type == "object"' >/dev/null <<<"$prior_outputs" || sc_die 30 "terraform output did not return a JSON object"
if [[ "$(jq 'length' <<<"$prior_outputs")" -eq 0 ]]; then
  # A genuinely first deployment has empty state, so its plan only creates. Anything else (an
  # update, delete or replace) means state exists but its outputs are missing: refuse.
  non_create="$(jq '[.resource_changes[]? | .change.actions | select(. != ["create"] and . != ["no-op"] and . != ["read"])] | length' <<<"$plan_json")"
  [[ "$non_create" -eq 0 ]] || sc_die 30 "the state has no outputs but the plan changes or deletes ${non_create} existing resource(s); refusing"
  sc_info "first deployment: the state has no outputs and the plan only creates resources"
else
  for key in ecs_cluster_name ecs_services image_tag ecr_repository_url service_rollback_state_machine_arn; do
    jq -e --arg k "$key" 'has($k)' >/dev/null <<<"$prior_outputs" ||
      sc_die 30 "the current state lacks the output ${key}; refusing to deploy without a complete rollback target"
  done
fi
cluster="$(jq -r '.ecs_cluster_name.value // empty' <<<"$prior_outputs")"
services_json='{}'
if [[ -n "$cluster" ]]; then
  for svc in $(jq -r '.ecs_services.value // {} | keys[]' <<<"$prior_outputs"); do
    td="$(sc_aws ecs describe-services --cluster "$cluster" --services "$svc" --query 'services[0].taskDefinition' --output text)" || sc_die 40 "describe-services ${svc} failed"
    [[ "$td" == arn:* ]] || sc_die 40 "describe-services ${svc} returned no task definition (${td})"
    services_json="$(jq --arg s "$svc" --arg td "$td" '. + {($s): $td}' <<<"$services_json")"
  done
fi
jq -n --arg id "$deployment_id" --arg account "$approved_account" --arg region "$region" \
  --arg cluster "$cluster" --arg prev "$(jq -r '.image_tag.value // empty' <<<"$prior_outputs")" \
  --arg rollback_sm "$(jq -r '.service_rollback_state_machine_arn.value // empty' <<<"$prior_outputs")" \
  --argjson services "$services_json" \
  '{schemaVersion:"pre-deploy-state-v1", deploymentId:$id, account:$account, region:$region,
    cluster:$cluster, previousImageTag:$prev, rollbackStateMachineArn:$rollback_sm,
    services:$services}' >"${evidence}/pre-deploy-state.json"
write_record "STARTED"

ecr_url="$(jq -r '.ecr_repository_url.value // empty' <<<"$prior_outputs")"
local_image="scholarchain-services:${git_sha}"

push_image() {
  local repo_url="$1" repo_name
  repo_name="${repo_url#*/}"
  docker image inspect "$local_image" >/dev/null 2>&1 || sc_die 24 "local image ${local_image} not found; build it with 'sbt dockerLocal' at the approved commit ${git_sha} (before committing the approval record)"
  if sc_aws ecr describe-images --repository-name "$repo_name" --image-ids "imageTag=${git_sha}" >/dev/null 2>&1; then
    sc_info "image ${git_sha} already in ECR (tags are immutable)"
    return 0
  fi
  sc_info "pushing ${local_image} to ${repo_url}:${git_sha}"
  sc_aws ecr get-login-password --region "$region" --output text |
    docker login --username AWS --password-stdin "${repo_url%%/*}" >/dev/null || sc_die 40 "ECR login failed"
  docker tag "$local_image" "${repo_url}:${git_sha}"
  timeout 1800 docker push "${repo_url}:${git_sha}" || sc_die 40 "docker push failed"
  local pushed
  pushed="$(sc_aws ecr describe-images --repository-name "$repo_name" --image-ids "imageTag=${git_sha}" --query 'imageDetails[0].imageDigest' --output text)" || sc_die 40 "pushed image not found"
  sc_info "pushed digest ${pushed}"
}

sc_step "push services image tagged with the approved Git SHA"
image_pushed=false
if [[ -n "$ecr_url" ]]; then
  push_image "$ecr_url"
  image_pushed=true
else
  sc_info "no ECR repository yet (first deployment); the image is pushed after apply"
fi

sc_step "terraform apply of the approved plan file (full output follows, allowed client CIDR redacted)"
set +e
sc_tf apply -input=false -no-color "$plan_file" 2>&1 | sc_redact_ingress | tee "${evidence}/apply.log"
apply_status=${PIPESTATUS[0]}
set -e
# Backstop (scripts/lib/ingress.sh): if the scan still finds an allowed client CIDR trace in
# apply.log, every IPv4 literal in the file is replaced. Never changes the apply's outcome.
sc_ingress_scrub_file "${evidence}/apply.log" ||
  sc_warn "apply.log may still hold an allowed client CIDR trace; inspect it locally before committing the evidence"
if [[ "$apply_status" -ne 0 ]]; then
  write_record "APPLY_FAILED"
  sc_die 30 "terraform apply failed (exit ${apply_status}); see ${evidence#"$SC_REPO_ROOT"/}/apply.log"
fi
sc_tf output -json >"${evidence}/outputs.json" || sc_die 30 "terraform output after apply failed"

if ! $image_pushed; then
  sc_step "push services image (first deployment)"
  push_image "$(jq -r .ecr_repository_url.value "${evidence}/outputs.json")"
fi

verify_failed=false
cluster="$(jq -r .ecs_cluster_name.value "${evidence}/outputs.json")"
sc_step "wait for services to reach a steady state"
# service_has_tasks <cluster> <service>: true when ECS reports a desired count above 0. An
# autoscaled service (infra/terraform/autoscaling.tf) gets its count from Application Auto Scaling
# asynchronously after Terraform registers or raises its scalable target (Phase 15 cycle 2:
# graph-api 0 -> 1). services-stable on a desired count of 0 succeeds at once, so without this
# wait the smoke test could see desired 1 and running 0 (Phase 15 repair 01, reviewer risk R-b).
service_has_tasks() {
  local d
  d="$(sc_aws ecs describe-services --cluster "$1" --services "$2" --query 'services[0].desiredCount' --output text)" || return 1
  [[ "$d" =~ ^[0-9]+$ ]] && ((d > 0))
}
for svc in $(jq -r '.ecs_services.value | to_entries[] | select(.value > 0) | .key' "${evidence}/outputs.json"); do
  # Idempotent read, retried: at most 30 x 10 s.
  if ! sc_retry 30 10 service_has_tasks "$cluster" "$svc"; then
    sc_warn "service ${svc} is configured above 0 but its desired count stayed 0 for 5 minutes (scalable target not applied?)"
    verify_failed=true
    continue
  fi
  if ! SC_AWS_TIMEOUT=900 sc_aws ecs wait services-stable --cluster "$cluster" --services "$svc"; then
    sc_warn "service ${svc} did not stabilize within 15 minutes"
    verify_failed=true
  fi
done

sc_step "record deployed image digest and task definition revisions (deployed-images.json)"
revisions_recorded=true
if ! record_deployed "${evidence}/outputs.json"; then
  revisions_recorded=false
  sc_warn "some deployed revisions could not be read; see ${evidence#"$SC_REPO_ROOT"/}/deployed-images.json"
fi
write_record "APPLIED"

sc_step "smoke test against the deployed revision"
if ! $verify_failed; then
  if ! "${SC_REPO_ROOT}/scripts/smoke-test.sh" --env "$env_name" --expect-sha "$git_sha" \
    --outputs-file "${evidence}/outputs.json" --evidence-dir "$evidence"; then
    verify_failed=true
  fi
fi

if $verify_failed; then
  sc_step "rollback gate (verification failed)"
  # rollback.sh --from-deploy accepts only a deployment record in this state (see its gate).
  write_record "VERIFICATION_FAILED"
  if [[ -n "$(jq -r '.services | keys[]?' "${evidence}/pre-deploy-state.json")" ]]; then
    if "${SC_REPO_ROOT}/scripts/rollback.sh" --env "$env_name" --state-file "${evidence}/pre-deploy-state.json" \
      --reason "deployment ${deployment_id} failed verification" --from-deploy "$deployment_id"; then
      write_record "ROLLED_BACK"
      sc_die 50 "verification failed; services were rolled back to the recorded revisions (Terraform state now drifts; see rollback output)"
    fi
    write_record "ROLLBACK_FAILED"
    sc_die 61 "verification failed and the automatic rollback failed; escalate to incident-responder"
  fi
  write_record "VERIFICATION_FAILED_NO_ROLLBACK_TARGET"
  sc_die 50 "verification failed and there is no previous revision to roll back to (first deployment)"
fi

if ! $revisions_recorded; then
  write_record "SUCCEEDED_EVIDENCE_INCOMPLETE"
  sc_die 40 "deployed and verified, but the deployed image digest or task definition revisions could not all be read; re-read them (read-only) and add them to ${evidence#"$SC_REPO_ROOT"/} before committing the evidence"
fi
write_record "SUCCEEDED"
sc_result "PASS deployed ${git_sha} (HEAD ${head_sha}) to ${env_name} (${approved_account}/${region}); evidence ${evidence#"$SC_REPO_ROOT"/}"
