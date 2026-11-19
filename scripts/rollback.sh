#!/usr/bin/env bash
# Roll ECS services back to the task definition revisions recorded before a deployment.
# Owner: infra-engineer. Operators: deploy-engineer (automatically, only for its own failed
# deployment, through deploy.sh --from-deploy) and incident-responder (after human approval).
#
# Usage:
#   scripts/rollback.sh --env course --state-file reports/deployments/<id>/pre-deploy-state.json \
#                       --reason "<text>" --from-deploy <deployment-id>        # deploy.sh only
#   scripts/rollback.sh --env course --state-file reports/deployments/<id>/pre-deploy-state.json \
#                       --reason "<text>" --approval-record <committed file>   # manual, approved
#   scripts/rollback.sh --env course --state-file <file> --reason "<text>" --dry-run
#
# Rollback gate (all must hold, else exit 60 with no mutation):
#   - the state file is a pre-deploy-state-v1 record with a cluster, at least one service and the
#     service-rollback state machine ARN;
#   - (exit 62, before any AWS call and also for --dry-run; Phase 14 repair 33) the cluster is
#     named <prefix>-cluster, the state machine <prefix>-service-rollback, and every service's
#     target is a task definition revision ARN of the record's account and Region whose family is
#     <prefix>-<service>, never another service's family (scripts/lib/rollback-target.sh; the
#     service-rollback role enforces the same binding, iam.tf service_rollback_states);
#   - authorization, exactly one of:
#     a) --from-deploy <id>: the deployment.json next to the state file is a
#        scholarchain-deployment-v1 record with deploymentId <id> (= the state file's), result
#        VERIFICATION_FAILED (deploy.sh writes it immediately before calling this script), a
#        40-hex gitSha, recorded within the last 2 hours; and every service that is not already
#        on its target currently runs a task definition whose image tag is that gitSha, i.e. the
#        failed deployment's revision is what is live (checked against ECS, not the file);
#     b) --approval-record FILE: a committed, unmodified record (human-written, for example
#        docs/agent-runs/phase-NN/rollback-approval.md) with
#          environment: <env>
#          region: <state file region>
#          account_id: <state file account>
#          rollback_deployment_id: <state file deploymentId>
#          rollback_state_sha256: <sha256 of the state file>
#          approved_by: <name>
#        The checksum binds the approval to this exact state file;
#   - the caller's account and Region equal the state file's;
#   - every target task definition revision is still ACTIVE.
# --dry-run prints the current and target revision of every service and stops (read-only; no
# authorization needed).
#
# Not a security boundary: path a) trusts deployment.json and the state file, which are local,
# self-attested files (--state-file may be any path). Anyone who can write two JSON files can
# claim VERIFICATION_FAILED with the live gitSha and roll services back to any ACTIVE revision of
# each service's own task definition family; capacity cannot change (the state machine passes no
# DesiredCount). The controls are outside this script: the `ask` permission prompt on every run,
# the guard's binding of this script to deploy-engineer and incident-responder, and the
# service-rollback role's scope (this cluster, each service only its own family). Path b) binds a
# committed human record, read from its HEAD blob, to the state file's checksum.
#
# What it does: for each service not already on its target, one execution of the
# service-rollback state machine (Terraform workflow.tf), whose only task calls
# ecs:UpdateService with Cluster, Service and TaskDefinition and nothing else, so desired counts
# and network settings stay what Terraform declared. Then it waits for a steady state and runs
# scripts/smoke-test.sh against the previous image tag. Terraform state still references the newer
# revision afterwards: the follow-up is a reviewed plan of the previous (or a fixed) commit.
#
# Exit codes: 0 rolled back and verified (or dry run); 2 usage; 21 approval record not a
# committed regular file identical to its HEAD blob (sc_require_tracked_file); 22 account mismatch;
# 40 AWS call failed; 60 gate refused; 61 rollback or its verification failed; 62 rollback target
# refused (a target task definition outside its service's own family, or a record whose cluster
# and state machine do not name one stack prefix).
set -euo pipefail
IFS=$'\n\t'
SC_NAME="rollback"
# shellcheck source=scripts/lib/common.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/common.sh"
# shellcheck source=scripts/lib/rollback-target.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/rollback-target.sh"

usage() { sc_usage "${BASH_SOURCE[0]}"; }

env_name=""
state_file=""
reason=""
dry_run=false
from_deploy=""
approval=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --env) env_name="${2:-}"; shift 2 ;;
    --state-file) state_file="${2:-}"; shift 2 ;;
    --reason) reason="${2:-}"; shift 2 ;;
    --dry-run) dry_run=true; shift ;;
    --from-deploy) from_deploy="${2:-}"; shift 2 ;;
    --approval-record) approval="${2:-}"; shift 2 ;;
    -h | --help) usage; exit 0 ;;
    *) usage >&2; sc_die 2 "unknown argument: $1" ;;
  esac
done
[[ -n "$env_name" && -n "$state_file" && -n "$reason" ]] || { usage >&2; sc_die 2 "--env, --state-file and --reason are required"; }
[[ -z "$from_deploy" || -z "$approval" ]] || sc_die 2 "--from-deploy and --approval-record are mutually exclusive"
sc_validate_env_name "$env_name"

sc_step "preflight"
sc_require_cmd aws jq timeout sha256sum git
[[ -f "$state_file" ]] || sc_die 60 "state file not found: ${state_file}"
s() { jq -r "$1" "$state_file"; }
[[ "$(s .schemaVersion)" == "pre-deploy-state-v1" ]] || sc_die 60 "not a pre-deploy-state-v1 record"
deployment_id="$(s .deploymentId)"
cluster="$(s .cluster)"
previous_tag="$(s '.previousImageTag // empty')"
rollback_sm="$(s '.rollbackStateMachineArn // empty')"
[[ -n "$cluster" && "$(s '.services | length')" -gt 0 ]] || sc_die 60 "the record holds no services to roll back"
[[ "$rollback_sm" == arn:*:states:*:stateMachine:* ]] || sc_die 60 "the record names no service-rollback state machine (rollbackStateMachineArn)"

sc_step "gate: target families"
prefix="$(sc_rollback_prefix "$cluster" "$rollback_sm")" || exit $?
for svc in $(s '.services | keys[]'); do
  sc_rollback_target_check "$prefix" "$svc" "$(s ".services[\"${svc}\"]")" "$(s .region)" "$(s .account)"
done
sc_info "every target is a revision of its own service's family (${prefix}-<service>)"

sc_step "gate: authorization"
failed_sha=""
if [[ -n "$from_deploy" ]]; then
  [[ "$from_deploy" == "$deployment_id" ]] || sc_die 60 "--from-deploy ${from_deploy} does not match the record (${deployment_id})"
  dep="$(dirname "$state_file")/deployment.json"
  [[ -f "$dep" ]] || sc_die 60 "no deployment.json next to the state file"
  d() { jq -r "$1" "$dep"; }
  [[ "$(d .schemaVersion)" == "scholarchain-deployment-v1" ]] || sc_die 60 "deployment.json is not a scholarchain-deployment-v1 record"
  [[ "$(d .deploymentId)" == "$deployment_id" ]] || sc_die 60 "deployment.json names deployment $(d .deploymentId)"
  [[ "$(d .result)" == "VERIFICATION_FAILED" ]] || sc_die 60 "deployment ${deployment_id} is in state $(d .result), not VERIFICATION_FAILED"
  failed_sha="$(d .gitSha)"
  [[ "$failed_sha" =~ ^[0-9a-f]{40}$ ]] || sc_die 60 "deployment.json gitSha is not a 40-hex SHA"
  recorded_epoch="$(date -u -d "$(d .recordedAt)" +%s 2>/dev/null)" || sc_die 60 "deployment.json recordedAt is not a timestamp"
  (($(date -u +%s) - recorded_epoch <= 7200)) || sc_die 60 "the failed-deployment record is older than 2 hours; a later rollback needs --approval-record"
  sc_info "automatic rollback of failed deployment ${deployment_id} (revision ${failed_sha}); live revisions are checked below"
elif [[ -n "$approval" ]]; then
  sc_require_tracked_file "$approval"
  for key in environment region account_id rollback_deployment_id rollback_state_sha256 approved_by; do
    [[ -n "$(sc_record_field "$approval" "$key")" ]] || sc_die 60 "approval record lacks '${key}:'"
  done
  [[ "$(sc_record_field "$approval" environment)" == "$env_name" ]] || sc_die 60 "approval record environment differs"
  [[ "$(sc_record_field "$approval" region)" == "$(s .region)" ]] || sc_die 60 "approval record Region differs from the state file"
  [[ "$(sc_record_field "$approval" account_id)" == "$(s .account)" ]] || sc_die 60 "approval record account differs from the state file"
  [[ "$(sc_record_field "$approval" rollback_deployment_id)" == "$deployment_id" ]] || sc_die 60 "approval record names another deployment"
  [[ "$(sc_record_field "$approval" rollback_state_sha256)" == "$(sc_sha256 "$state_file")" ]] || sc_die 60 "approval record checksum differs from the state file"
  sc_info "manual rollback of ${deployment_id} approved by $(sc_record_field "$approval" approved_by)"
elif $dry_run; then
  sc_info "dry run: no authorization needed"
else
  sc_die 60 "no authorization: pass --from-deploy (deploy.sh only) or --approval-record <committed human approval>"
fi
sc_info "reason: ${reason}"

sc_step "gate: account and Region"
export AWS_REGION
AWS_REGION="$(s .region)"
caller="$(sc_caller_account)" || sc_die 40 "sts get-caller-identity failed"
[[ "$caller" == "$(s .account)" ]] || sc_die 22 "credentials belong to ${caller}, the record to $(s .account)"

sc_step "gate: target revisions"
declare -A target
for svc in $(s '.services | keys[]'); do
  td="$(s ".services[\"${svc}\"]")"
  status="$(sc_aws ecs describe-task-definition --task-definition "$td" --query 'taskDefinition.status' --output text)" || sc_die 40 "describe-task-definition ${td} failed"
  [[ "$status" == "ACTIVE" ]] || sc_die 60 "target revision ${td} is ${status}"
  current="$(sc_aws ecs describe-services --cluster "$cluster" --services "$svc" --query 'services[0].taskDefinition' --output text)" || sc_die 40 "describe-services ${svc} failed"
  printf '    %-14s current=%s\n    %-14s target =%s\n' "$svc" "$current" "" "$td"
  if [[ "$current" == "$td" ]]; then
    sc_info "${svc} is already on its target revision; skipped"
    continue
  fi
  if [[ -n "$failed_sha" ]]; then
    image="$(sc_aws ecs describe-task-definition --task-definition "$current" --query 'taskDefinition.containerDefinitions[0].image' --output text)" ||
      sc_die 40 "describe-task-definition ${current} failed"
    [[ "$image" == *":${failed_sha}" ]] ||
      sc_die 60 "${svc} runs ${image}, not the failed deployment's revision ${failed_sha}; an automatic rollback would revert someone else's change"
  fi
  target["$svc"]="$td"
done

if $dry_run; then
  sc_result "PASS dry run; nothing changed"
  exit 0
fi
if [[ ${#target[@]} -eq 0 ]]; then
  sc_result "PASS nothing to roll back: every service is already on its recorded revision"
  exit 0
fi

sc_step "roll back services through the service-rollback state machine"
for svc in "${!target[@]}"; do
  sc_info "${svc} -> ${target[$svc]}"
  input="$(jq -nc --arg s "$svc" --arg td "${target[$svc]}" '{service:$s, taskDefinition:$td}')"
  exec_arn="$(sc_aws stepfunctions start-execution --state-machine-arn "$rollback_sm" \
    --name "rollback-${svc}-$(sc_utc_stamp)" --input "$input" --query executionArn --output text)" ||
    sc_die 61 "start-execution for ${svc} failed"
  deadline=$(($(date +%s) + 300))
  status="RUNNING"
  while [[ "$status" == "RUNNING" ]] && (($(date +%s) <= deadline)); do
    sleep 5
    status="$(sc_retry 3 5 sc_aws stepfunctions describe-execution --execution-arn "$exec_arn" --query status --output text)" ||
      sc_die 61 "describe-execution for ${svc} failed"
  done
  [[ "$status" == "SUCCEEDED" ]] || sc_die 61 "rollback execution for ${svc} ended ${status}: ${exec_arn}"
done

sc_step "wait for a steady state"
for svc in "${!target[@]}"; do
  SC_AWS_TIMEOUT=900 sc_aws ecs wait services-stable --cluster "$cluster" --services "$svc" ||
    sc_die 61 "service ${svc} did not stabilize after the rollback"
done

sc_step "verify the restored revision"
if [[ -n "$previous_tag" ]]; then
  "${SC_REPO_ROOT}/scripts/smoke-test.sh" --env "$env_name" --expect-sha "$previous_tag" --ecs-only \
    --cluster "$cluster" --services "$(IFS=,; echo "${!target[*]}")" ||
    sc_die 61 "the restored revision failed its smoke test"
else
  sc_warn "the record has no previous image tag; revision verification skipped"
fi

sc_warn "Terraform state still references the newer task definitions: run a reviewed plan of the previous or a fixed commit (plan.sh, human approval, deploy.sh)"
sc_result "PASS rolled back ${deployment_id} in ${env_name}"
