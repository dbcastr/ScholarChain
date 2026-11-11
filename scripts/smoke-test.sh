#!/usr/bin/env bash
# Read-only smoke test of a deployed ScholarChain environment. Owner: infra-engineer.
# Verifies that the deployed revision is the expected Git SHA and that the stack is healthy.
#
# Usage:
#   scripts/smoke-test.sh --env course --expect-sha SHA --outputs-file FILE [--evidence-dir DIR]
#                         [--base-url https://host]
#   scripts/smoke-test.sh --env course --expect-sha SHA --ecs-only --cluster NAME --services a,b
#
#   --outputs-file  `terraform output -json` of the deployment (written by deploy.sh)
#   --base-url      HTTPS base URL of the APIs (default: the ALB DNS name from the outputs)
#   --ecs-only      only the revision checks of the named services (used by rollback.sh)
#
# Checks (all read-only):
#   R1 the outputs' image_tag equals --expect-sha;
#   R2 the image tag exists in ECR, and its scan reports no CRITICAL finding;
#   R3 every task definition (the six services and the three pipeline tasks: storage-loader,
#      embed-enqueue, embed-work) references <repository>:<expect-sha>;
#   R4 every service with desired > 0 runs desired tasks, all on that revision, rollout COMPLETED;
#   S1 the eight DynamoDB tables are ACTIVE with point-in-time recovery on;
#   S2 every bucket blocks all public access;
#   S3 every vector index exists; S4 every queue answers; S5 the pipeline state machine is ACTIVE;
#   S6 the service-rollback state machine is ACTIVE (the rollback path exists before it is needed);
#   H1 (APIs running and a base URL known) an unauthenticated API call is refused with 401;
#   H2 (SCHOLARCHAIN_SMOKE_API_KEY set) an authenticated lookup of an unknown, well-formed job
#      ID (job-smoke-<epoch>, valid under the core JobId grammar) returns 404.
#      The key is sent on stdin to curl and never printed.
#
# Exit codes: 0 all checks passed; 2 usage; 10 tool missing; 40 AWS call failed; 50 a check failed.
set -euo pipefail
IFS=$'\n\t'
SC_NAME="smoke-test"
# shellcheck source=scripts/lib/common.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/common.sh"

usage() { sc_usage "${BASH_SOURCE[0]}"; }

env_name=""
expect_sha=""
outputs=""
evidence=""
base_url=""
ecs_only=false
cluster=""
services_csv=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --env) env_name="${2:-}"; shift 2 ;;
    --expect-sha) expect_sha="${2:-}"; shift 2 ;;
    --outputs-file) outputs="${2:-}"; shift 2 ;;
    --evidence-dir) evidence="${2:-}"; shift 2 ;;
    --base-url) base_url="${2:-}"; shift 2 ;;
    --ecs-only) ecs_only=true; shift ;;
    --cluster) cluster="${2:-}"; shift 2 ;;
    --services) services_csv="${2:-}"; shift 2 ;;
    -h | --help) usage; exit 0 ;;
    *) usage >&2; sc_die 2 "unknown argument: $1" ;;
  esac
done
[[ -n "$env_name" ]] || sc_die 2 "--env is required"
sc_validate_env_name "$env_name"
[[ "$expect_sha" =~ ^[0-9a-f]{40}$ ]] || sc_die 2 "--expect-sha must be a 40-hex Git SHA"
sc_require_cmd aws jq timeout

failures=0
results='[]'
check() {
  local id="$1" ok="$2" detail="$3"
  if [[ "$ok" == "true" ]]; then
    printf '    PASS %s %s\n' "$id" "$detail"
  else
    printf '    FAIL %s %s\n' "$id" "$detail"
    failures=$((failures + 1))
  fi
  results="$(jq --arg id "$id" --arg ok "$ok" --arg d "$detail" '. + [{check:$id, passed:($ok=="true"), detail:$d}]' <<<"$results")"
}

# check_service <cluster> <service>: R4 for one service.
check_service() {
  local c="$1" svc="$2" desc desired running td rollout tasks images
  desc="$(sc_aws ecs describe-services --cluster "$c" --services "$svc")" || sc_die 40 "describe-services ${svc} failed"
  desired="$(jq -r '.services[0].desiredCount' <<<"$desc")"
  running="$(jq -r '.services[0].runningCount' <<<"$desc")"
  td="$(jq -r '.services[0].taskDefinition' <<<"$desc")"
  rollout="$(jq -r '[.services[0].deployments[] | select(.status=="PRIMARY") | .rolloutState][0] // "UNKNOWN"' <<<"$desc")"
  if [[ "$desired" -eq 0 ]]; then
    check "R4:${svc}" true "desired 0 (not running; revision checked by R3)"
    return
  fi
  check "R4:${svc}:count" "$([[ "$running" -eq "$desired" ]] && echo true || echo false)" "running ${running}/${desired}"
  check "R4:${svc}:rollout" "$([[ "$rollout" == "COMPLETED" ]] && echo true || echo false)" "primary rollout ${rollout}"
  tasks="$(sc_aws ecs list-tasks --cluster "$c" --service-name "$svc" --desired-status RUNNING --query 'taskArns' --output json)" || sc_die 40 "list-tasks ${svc} failed"
  local -a task_arns
  mapfile -t task_arns < <(jq -r '.[]' <<<"$tasks")
  if [[ ${#task_arns[@]} -gt 0 ]]; then
    images="$(sc_aws ecs describe-tasks --cluster "$c" --tasks "${task_arns[@]}" \
      --query 'tasks[].{td:taskDefinitionArn,image:containers[0].image}' --output json)" || sc_die 40 "describe-tasks ${svc} failed"
    check "R4:${svc}:revision" "$(jq --arg td "$td" --arg sha "$expect_sha" 'all(.[]; .td == $td and (.image | endswith(":" + $sha)))' <<<"$images")" \
      "running tasks use ${td##*/} with image tag ${expect_sha:0:12}"
  fi
}

if $ecs_only; then
  [[ -n "$cluster" && -n "$services_csv" ]] || sc_die 2 "--ecs-only needs --cluster and --services"
  sc_step "revision checks (ECS only)"
  IFS=',' read -r -a svcs <<<"$services_csv"
  for svc in "${svcs[@]}"; do
    check_service "$cluster" "$svc"
  done
else
  [[ -n "$outputs" && -f "$outputs" ]] || sc_die 2 "--outputs-file is required"
  o() { jq -r "$1" "$outputs"; }
  export AWS_REGION
  AWS_REGION="$(o .region.value)"
  cluster="$(o .ecs_cluster_name.value)"

  sc_step "R1 image tag of the deployment"
  check R1 "$([[ "$(o .image_tag.value)" == "$expect_sha" ]] && echo true || echo false)" "outputs image_tag $(o .image_tag.value)"

  sc_step "R2 image in ECR"
  repo_url="$(o .ecr_repository_url.value)"
  repo_name="${repo_url#*/}"
  if sc_aws ecr describe-images --repository-name "$repo_name" --image-ids "imageTag=${expect_sha}" >/dev/null 2>&1; then
    check R2 true "${repo_name}:${expect_sha:0:12} exists"
    critical="$(sc_aws ecr describe-image-scan-findings --repository-name "$repo_name" --image-id "imageTag=${expect_sha}" \
      --query 'imageScanFindings.findingSeverityCounts.CRITICAL' --output text 2>/dev/null || echo "unknown")"
    check R2:scan "$([[ "$critical" == "None" || "$critical" == "0" ]] && echo true || echo false)" "CRITICAL findings: ${critical}"
  else
    check R2 false "${repo_name}:${expect_sha:0:12} not found"
  fi

  sc_step "R3 task definitions reference the Git SHA"
  for svc in $(o '.task_definition_arns.value | keys[]'); do
    td="$(o ".task_definition_arns.value[\"${svc}\"]")"
    image="$(sc_aws ecs describe-task-definition --task-definition "$td" --query 'taskDefinition.containerDefinitions[0].image' --output text)" || sc_die 40 "describe-task-definition ${svc} failed"
    check "R3:${svc}" "$([[ "$image" == "${repo_url}:${expect_sha}" ]] && echo true || echo false)" "${image##*/}"
  done
  for task in $(o '(.pipeline_task_definition_arns.value // {}) | keys[]'); do
    td="$(o ".pipeline_task_definition_arns.value[\"${task}\"]")"
    image="$(sc_aws ecs describe-task-definition --task-definition "$td" --query 'taskDefinition.containerDefinitions[0].image' --output text)" || sc_die 40 "describe-task-definition pipeline-${task} failed"
    check "R3:pipeline-${task}" "$([[ "$image" == "${repo_url}:${expect_sha}" ]] && echo true || echo false)" "${image##*/}"
  done
  [[ -n "$(o '(.pipeline_task_definition_arns.value // {}) | keys[]')" ]] ||
    check "R3:pipeline" false "the outputs file lists no pipeline task definitions (apply the current Terraform)"

  sc_step "R4 running services"
  for svc in $(o '.ecs_services.value | keys[]'); do
    check_service "$cluster" "$svc"
  done

  sc_step "S1 DynamoDB tables"
  for t in $(o '.dynamodb_tables.value | to_entries[] | .value'); do
    status="$(sc_aws dynamodb describe-table --table-name "$t" --query 'Table.TableStatus' --output text)" || sc_die 40 "describe-table ${t} failed"
    pitr="$(sc_aws dynamodb describe-continuous-backups --table-name "$t" --query 'ContinuousBackupsDescription.PointInTimeRecoveryDescription.PointInTimeRecoveryStatus' --output text)" || sc_die 40 "describe-continuous-backups ${t} failed"
    check "S1:${t}" "$([[ "$status" == "ACTIVE" && "$pitr" == "ENABLED" ]] && echo true || echo false)" "${status} PITR ${pitr}"
  done

  sc_step "S2 bucket public access blocks"
  for b in $(o '.buckets.value | to_entries[] | .value'); do
    pab="$(sc_aws s3api get-public-access-block --bucket "$b" --query 'PublicAccessBlockConfiguration' --output json)" || sc_die 40 "get-public-access-block ${b} failed"
    check "S2:${b}" "$(jq 'all(.[]; . == true)' <<<"$pab")" "all four settings on"
  done

  sc_step "S3 vector indexes"
  vb="$(o .vector_bucket.value)"
  for idx in $(o '.vector_indexes.value | to_entries[] | .value'); do
    if dim="$(sc_aws s3vectors get-index --vector-bucket-name "$vb" --index-name "$idx" --query 'index.dimension' --output text)"; then
      check "S3:${idx}" true "dimension ${dim}"
    else
      check "S3:${idx}" false "get-index failed"
    fi
  done

  sc_step "S4 queues"
  for q in $(o '.queues.value | to_entries[] | .value'); do
    if sc_aws sqs get-queue-attributes --queue-url "$q" --attribute-names QueueArn >/dev/null; then
      check "S4:${q##*/}" true "reachable"
    else
      check "S4:${q##*/}" false "get-queue-attributes failed"
    fi
  done

  sc_step "S5 pipeline state machine"
  sm_status="$(sc_aws stepfunctions describe-state-machine --state-machine-arn "$(o .pipeline_state_machine_arn.value)" --query status --output text)" || sc_die 40 "describe-state-machine failed"
  check S5 "$([[ "$sm_status" == "ACTIVE" ]] && echo true || echo false)" "$sm_status"

  sc_step "S6 service-rollback state machine"
  rb_arn="$(o '.service_rollback_state_machine_arn.value // empty')"
  if [[ -n "$rb_arn" ]] && rb_status="$(sc_aws stepfunctions describe-state-machine --state-machine-arn "$rb_arn" --query status --output text)"; then
    check S6 "$([[ "$rb_status" == "ACTIVE" ]] && echo true || echo false)" "$rb_status"
  else
    check S6 false "service-rollback state machine missing or not describable"
  fi

  sc_step "H1/H2 HTTP checks"
  [[ -n "$base_url" ]] || { alb="$(o '.alb_dns_name.value // empty')"; [[ -n "$alb" ]] && base_url="https://${alb}"; }
  api_running="$(o '[.ecs_services.value | to_entries[] | select(.key != "query-worker") | .value] | add // 0')"
  if [[ -n "$base_url" && "$api_running" -gt 0 ]]; then
    sc_require_cmd curl
    # The probe must satisfy the JobId grammar job-[0-9A-Za-z][0-9A-Za-z-]{0,63}
    # (modules/core .../StableIds.scala object JobId); a malformed ID gets 400, not 404.
    probe_id="job-smoke-$(date -u +%s)"
    [[ "$probe_id" =~ ^job-[0-9A-Za-z][0-9A-Za-z-]{0,63}$ ]] || sc_die 2 "internal error: probe ID ${probe_id} breaks the JobId grammar"
    code="$(curl -sS -o /dev/null -w '%{http_code}' --max-time 15 "${base_url}/v1/jobs/${probe_id}" || echo 000)"
    check H1 "$([[ "$code" == "401" ]] && echo true || echo false)" "unauthenticated GET /v1/jobs/{id} -> ${code} (expected 401)"
    if [[ -n "${SCHOLARCHAIN_SMOKE_API_KEY:-}" ]]; then
      code="$(printf 'Authorization: Bearer %s\n' "$SCHOLARCHAIN_SMOKE_API_KEY" |
        curl -sS -o /dev/null -w '%{http_code}' --max-time 15 -H @- "${base_url}/v1/jobs/${probe_id}" || echo 000)"
      check H2 "$([[ "$code" == "404" ]] && echo true || echo false)" "authenticated GET /v1/jobs/{random} -> ${code} (expected 404)"
    else
      sc_info "H2 skipped: SCHOLARCHAIN_SMOKE_API_KEY not set"
    fi
  else
    sc_info "H1/H2 skipped: no API task running or no base URL"
  fi
fi

if [[ -n "$evidence" ]]; then
  mkdir -p "$evidence"
  jq -n --arg sha "$expect_sha" --arg env "$env_name" --arg at "$(sc_utc_now)" --argjson r "$results" --argjson f "$failures" \
    '{schemaVersion:"smoke-test-v1", environment:$env, expectedSha:$sha, checkedAt:$at, failures:$f, results:$r}' >"${evidence}/smoke-test.json"
fi

if [[ "$failures" -gt 0 ]]; then
  sc_die 50 "${failures} smoke check(s) failed"
fi
sc_result "PASS deployed revision ${expect_sha} verified in ${env_name}"
