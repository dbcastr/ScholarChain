#!/usr/bin/env bash
# Smoke test of a deployed ScholarChain environment. Owner: infra-engineer.
# Verifies that the deployed revision is the expected Git SHA, that the stack is healthy, and,
# when the APIs are running behind the ALB, that one real bounded collaboration query works end to
# end (answer, cited evidence, idempotent replay, expected error path).
#
# Usage:
#   scripts/smoke-test.sh --env course --expect-sha SHA --outputs-file FILE [--evidence-dir DIR]
#                         [--base-url https://host]
#   scripts/smoke-test.sh --env course --expect-sha SHA --ecs-only --cluster NAME --services a,b
#
#   --outputs-file  `terraform output -json` of the deployment (written by deploy.sh)
#   --base-url      HTTPS base URL of the APIs: the DNS name the ALB certificate is issued for.
#                   Default: SCHOLARCHAIN_API_BASE_URL, else https://<alb_dns_name> from the outputs
#                   (which fails TLS verification unless the certificate names that host).
#   --ecs-only      only the revision checks of the named services (used by rollback.sh)
#
# Inputs (environment, names only): SCHOLARCHAIN_SMOKE_API_KEY (a bearer API key whose SHA-256 is
# in the deployment's api-keys-v1 secret; required when the HTTP checks run; sent to curl on stdin,
# never on a command line, never printed or written), SCHOLARCHAIN_API_BASE_URL (optional, above),
# AWS_PROFILE (the operator's principal; every AWS call here is a read).
#
# Revision and stack checks (read-only AWS calls, each with a timeout):
#   R1 the outputs' image_tag equals --expect-sha;
#   R2 the image tag exists in ECR, and its scan reports no CRITICAL finding;
#   R3 every task definition (the six services and the three pipeline tasks: storage-loader,
#      embed-enqueue, embed-work) references <repository>:<expect-sha>;
#   R4 every service with desired > 0 runs desired tasks, all on that revision, rollout COMPLETED;
#   S1 the eight DynamoDB tables are ACTIVE with point-in-time recovery on;
#   S2 every bucket blocks all public access;
#   S3 every vector index exists; S4 every queue answers; S5 the pipeline state machine is ACTIVE;
#   S6 the service-rollback state machine is ACTIVE (the rollback path exists before it is needed).
#
# HTTP checks (only when an API service has desired > 0 and a base URL is known; otherwise they
# are skipped and the result says so). Every curl call has --connect-timeout 10 and --max-time.
# Contracts, from the code (never guessed):
#   routes and status codes     modules/services/src/main/scala/scholarchain/services/routes/Routes.scala
#   request and response shapes modules/services/src/main/scala/scholarchain/services/api/Wire.scala
#                               (query-request-v1, query-response-v1, evidence-response-v1,
#                               explain-response-v1) and modules/core/.../core/model/Runtime.scala
#                               (answer-response-v1: claims[].evidenceIds within evidenceIds)
#   idempotency semantics       modules/services/.../services/app/QueryService.scala and
#                               app/Idempotency.scala (Idempotency-Key header, 1..128 visible
#                               ASCII; same key and body replays with Idempotent-Replayed: true and
#                               the same queryId; same key, other body is 409 IDEMPOTENCY_CONFLICT)
#   error model                 modules/services/.../services/http/ApiError.scala (error-v1)
#   authentication              modules/services/.../services/auth/ApiKeys.scala (Bearer key)
#   ID grammars                 modules/core/.../core/ids/StableIds.scala (qry-, job-, ev-, bundle-)
#   ALB routing                 infra/terraform/ingress.tf, locals.tf (only /v1/... paths are
#                               routed; /healthz and /readyz are not reachable through the ALB)
#   H1  an unauthenticated GET /v1/jobs/{id} is refused with 401;
#   H2  an authenticated GET of an unknown, well-formed job ID (job-smoke-<epoch>) returns 404;
#   H3  health: every API service's ALB target group has at least desired-count targets and all of
#       them healthy (the ALB probes each task's /healthz, matcher 200; outputs api_target_groups);
#   H4  readiness: each API that the checks below call answered with its contract status through
#       the ALB (query-api Q1, jobs-api H2, evidence-api E1, explain-api X1); /readyz itself is not
#       routed by the ALB, so readiness is shown by served requests (graph-api: H3 only);
#   ACCEPTED LIMITATION (human decision 2026-11-11, Phase 13 repair 01): readiness is INFERRED,
#       not probed. No readiness route is exposed through the ALB, and the target groups' health
#       check stays on /healthz (liveness), not /readyz. Consequences: a task that is live but not
#       ready (for example, a store it depends on is unreachable) passes H3 and is detected only
#       when a request it serves fails in Q1, H2, E1 or X1; graph-api serves no smoke request, so
#       its readiness is not verified here (H3 health only); and a dependency that only some
#       requests use can be broken without failing this test. Changing this needs a reviewed
#       network-exposure change (a routed readiness path or a /readyz target-group check).
#   Q1  one bounded researcher query: POST /v1/query, mode SYNC, with an Idempotency-Key, returns
#       200, query-response-v1, status COMPLETED, a qry- ID and a non-abstaining answer;
#   Q2  the answer has at least one claim that cites evidence, and every evidence ID cited by any
#       claim is in the answer's evidenceIds (a missing claim evidence ID fails);
#   E1  GET /v1/evidence/{evidenceId}?bundleId={bundle} for one cited evidence ID returns 200,
#       evidence-response-v1, the same evidence and bundle IDs, and a provenance object;
#   X1  GET /v1/explain/{queryId} returns 200, explain-response-v1, the same query ID and a plan
#       whose graphLimit, vectorLimit and maxPathDepth are within the deployed configuration's
#       retrieval bounds (recorded with the plan's window);
#   I1  idempotency: the identical request with the same Idempotency-Key returns 200 with
#       Idempotent-Replayed: true, the same queryId and the same answer hash (no new query);
#   I2  the same Idempotency-Key with a different body returns 409 IDEMPOTENCY_CONFLICT;
#   ERR expected error path: a POST /v1/query with a blank question returns 400 error-v1
#       INVALID_REQUEST, retryable false, with a detail for the field "question".
# The query bound is explicit and recorded in smoke-test.json: the question names the window
# (2015-2024) and the ranking size (5); constraints.timeoutMs is servicesRuntime.query
# .defaultTimeoutMs of the committed configuration; the workflow's graphLimit, vectorLimit and
# maxPathDepth come from its retrieval section (query-request-v1 refuses those as client
# constraints with 422 UNSUPPORTED_CONSTRAINT), and X1 checks the executed plan against them.
# Cost: Q1 runs the workflow once (Bedrock, at most about USD 0.10 at the configured token
# bounds); I1 replays the stored answer and I2 and ERR are refused before the workflow runs.
#
# Self-tests: scripts/tests/test-smoke-test.sh runs this script offline against stub aws and curl.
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
http_record='null'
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

# ---------------------------------------------------------------------------------------------
# HTTP helpers. The API key goes to curl on stdin (-H @-), never on a command line.
# ---------------------------------------------------------------------------------------------
work=""
http_seq=0
HTTP_CODE="000"
HTTP_BODY=""
HTTP_HEADERS=""
http_cleanup() { [[ -z "$work" ]] || rm -rf -- "$work"; }

# http_call <METHOD> <path> <auth:yes|no> <body-file|-> <max-seconds> [extra header...]
http_call() {
  local method="$1" path="$2" auth="$3" body="$4" max="$5" h
  shift 5
  http_seq=$((http_seq + 1))
  HTTP_BODY="${work}/body-${http_seq}"
  HTTP_HEADERS="${work}/headers-${http_seq}"
  : >"$HTTP_BODY"
  : >"$HTTP_HEADERS"
  local -a args=(-sS -o "$HTTP_BODY" -D "$HTTP_HEADERS" -w '%{http_code}' --connect-timeout 10 --max-time "$max" -X "$method")
  for h in "$@"; do args+=(-H "$h"); done
  if [[ "$body" != "-" ]]; then
    args+=(-H 'Content-Type: application/json' --data-binary "@${body}")
  fi
  if [[ "$auth" == "yes" ]]; then
    HTTP_CODE="$(printf 'Authorization: Bearer %s\n' "$SCHOLARCHAIN_SMOKE_API_KEY" |
      curl "${args[@]}" -H @- "${base_url}${path}" 2>/dev/null)" || true
  else
    HTTP_CODE="$(curl "${args[@]}" "${base_url}${path}" 2>/dev/null)" || true
  fi
  [[ "$HTTP_CODE" =~ ^[0-9]{3}$ ]] || HTTP_CODE="000"
}

# body <jq filter>: a value from the last response body ("" when the body is not JSON).
body() { jq -r "$1" "$HTTP_BODY" 2>/dev/null || true; }
replayed_header() { tr -d '\r' <"$HTTP_HEADERS" | grep -qi '^idempotent-replayed:[[:space:]]*true[[:space:]]*$'; }

http_checks() {
  local cfg="${SC_REPO_ROOT}/infra/config/scholarchain-config-${env_name}.yaml"
  [[ -f "$cfg" ]] || sc_die 2 "deployment configuration not found: ${cfg#"$SC_REPO_ROOT"/}"
  local graph_limit vector_limit max_depth timeout_ms max_timeout_ms
  graph_limit="$(sc_yaml_scalar "$cfg" retrieval.graphLimit)"
  vector_limit="$(sc_yaml_scalar "$cfg" retrieval.vectorLimit)"
  max_depth="$(sc_yaml_scalar "$cfg" retrieval.maxPathDepth)"
  timeout_ms="$(sc_yaml_scalar "$cfg" servicesRuntime.query.defaultTimeoutMs)"
  max_timeout_ms="$(sc_yaml_scalar "$cfg" servicesRuntime.query.maxTimeoutMs)"
  local v
  for v in "$graph_limit" "$vector_limit" "$max_depth" "$timeout_ms" "$max_timeout_ms"; do
    [[ "$v" =~ ^[0-9]+$ ]] || sc_die 2 "cannot read the retrieval bounds and query time limits from ${cfg#"$SC_REPO_ROOT"/}"
  done
  # The whole request is bounded by maxTimeoutMs on the server; 15 s of margin for TLS and the ALB.
  local query_max=$((max_timeout_ms / 1000 + 15))

  sc_require_cmd curl
  work="$(mktemp -d "${TMPDIR:-/tmp}/scholarchain-smoke.XXXXXX")"
  chmod 700 "$work"
  trap http_cleanup EXIT

  sc_step "H1 unauthenticated request"
  # The probe satisfies the JobId grammar job-[0-9A-Za-z][0-9A-Za-z-]{0,63} (StableIds.scala
  # object JobId); a malformed ID gets 400, not 404.
  local probe_id
  probe_id="job-smoke-$(date -u +%s)"
  [[ "$probe_id" =~ ^job-[0-9A-Za-z][0-9A-Za-z-]{0,63}$ ]] || sc_die 2 "internal error: probe ID ${probe_id} breaks the JobId grammar"
  http_call GET "/v1/jobs/${probe_id}" no - 15
  check H1 "$([[ "$HTTP_CODE" == "401" ]] && echo true || echo false)" "unauthenticated GET /v1/jobs/{id} -> ${HTTP_CODE} (expected 401)"

  if ! sc_api_key_ok SCHOLARCHAIN_SMOKE_API_KEY; then
    check AUTH false "SCHOLARCHAIN_SMOKE_API_KEY is not set or not a well-formed key (32-512 b64token characters; value not printed): the query, evidence, idempotency and error-path checks cannot run"
    return
  fi

  sc_step "H2 authenticated lookup of an unknown job"
  http_call GET "/v1/jobs/${probe_id}" yes - 15
  local h2_code="$HTTP_CODE"
  check H2 "$([[ "$h2_code" == "404" ]] && echo true || echo false)" "authenticated GET /v1/jobs/{unknown} -> ${h2_code} (expected 404)"

  sc_step "Q1 bounded researcher query (POST /v1/query, SYNC, Idempotency-Key)"
  local question="Which 5 researchers had the most distinct coauthors between 2015 and 2024?"
  local idem_key
  idem_key="smoke-${expect_sha:0:12}-$(date -u +%Y%m%dT%H%M%SZ)-$$"
  [[ "$idem_key" =~ ^[!-~]{1,128}$ ]] || sc_die 2 "internal error: Idempotency-Key ${idem_key} breaks its grammar"
  jq -n --arg q "$question" --argjson t "$timeout_ms" '{question:$q, mode:"SYNC", constraints:{timeoutMs:$t}}' >"${work}/query.json"
  http_call POST /v1/query yes "${work}/query.json" "$query_max" "Idempotency-Key: ${idem_key}"
  local q_code="$HTTP_CODE" q_body="${work}/query-response.json"
  cp "$HTTP_BODY" "$q_body"
  local query_id abstained answer_hash bundle
  query_id="$(body '.queryId // empty')"
  # Not `// empty`: jq's alternative operator also replaces false.
  abstained="$(body '.answer.abstained | if type == "boolean" then tostring else empty end')"
  answer_hash="$(body '.answer.provenance.answerHash // empty')"
  bundle="$(body '.answer.evidenceBundleId // empty')"
  local q_ok=false
  if [[ "$q_code" == "200" && "$(body .schemaVersion)" == "query-response-v1" && "$(body .status)" == "COMPLETED" &&
    "$query_id" =~ ^qry-[0-9A-Za-z][0-9A-Za-z-]{0,63}$ && "$abstained" == "false" ]]; then
    q_ok=true
  fi
  check Q1 "$q_ok" "POST /v1/query -> ${q_code} queryId ${query_id:-none} abstained ${abstained:-n/a} (expected 200 query-response-v1 COMPLETED, abstained false)"

  sc_step "Q2 claims cite evidence in the answer's evidence bundle"
  local claims cited missing evidence_id
  claims="$(jq -r '(.answer.claims // []) | length' "$q_body" 2>/dev/null || echo 0)"
  cited="$(jq -r '[(.answer.claims // [])[] | select((.evidenceIds // []) | length > 0)] | length' "$q_body" 2>/dev/null || echo 0)"
  missing="$(jq -r '(.answer.evidenceIds // []) as $known | [(.answer.claims // [])[] | (.evidenceIds // [])[] | select(. as $e | $known | index($e) | not)] | unique | join(",")' "$q_body" 2>/dev/null || echo "unreadable")"
  # Prefer a VERIFIED claim's first evidence ID.
  evidence_id="$(jq -r '[(.answer.claims // [])[] | select((.evidenceIds // []) | length > 0)] | (map(select(.verificationStatus == "VERIFIED")) + .) | .[0].evidenceIds[0] // empty' "$q_body" 2>/dev/null || true)"
  local q2_ok=false
  if [[ "$q_ok" == "true" && "$claims" -gt 0 && "$cited" -gt 0 && -z "$missing" && "$evidence_id" =~ ^ev-[0-9a-f]{64}$ ]]; then
    q2_ok=true
  fi
  check Q2 "$q2_ok" "${claims} claim(s), ${cited} citing evidence; cited IDs missing from evidenceIds: ${missing:-none}"

  sc_step "E1 evidence of a cited claim"
  local e1_code="n/a"
  if [[ "$q2_ok" == "true" && "$bundle" =~ ^bundle-[0-9a-f]{64}$ ]]; then
    http_call GET "/v1/evidence/${evidence_id}?bundleId=${bundle}" yes - 15
    e1_code="$HTTP_CODE"
    check E1 "$([[ "$e1_code" == "200" && "$(body .schemaVersion)" == "evidence-response-v1" && "$(body .evidenceId)" == "$evidence_id" && "$(body .bundleId)" == "$bundle" && "$(body '.provenance | type')" == "object" ]] && echo true || echo false)" \
      "GET /v1/evidence/${evidence_id:0:15}...?bundleId=${bundle:0:19}... -> ${e1_code} (expected 200 evidence-response-v1 with provenance)"
  else
    check E1 false "no cited evidence ID and bundle ID to fetch (Q1/Q2 failed)"
  fi

  sc_step "X1 explanation and executed query bounds"
  local x1_code="n/a" plan='null'
  if [[ "$query_id" =~ ^qry-[0-9A-Za-z][0-9A-Za-z-]{0,63}$ ]]; then
    http_call GET "/v1/explain/${query_id}" yes - 15
    x1_code="$HTTP_CODE"
    plan="$(jq -c '.plan // null | if . == null then null else {graphLimit, vectorLimit, maxPathDepth, window} end' "$HTTP_BODY" 2>/dev/null || echo null)"
    check X1 "$([[ "$x1_code" == "200" && "$(body .schemaVersion)" == "explain-response-v1" && "$(body .queryId)" == "$query_id" && \
      "$(jq --argjson g "$graph_limit" --argjson v "$vector_limit" --argjson d "$max_depth" \
        'if . == null then false else (.graphLimit <= $g and .vectorLimit <= $v and .maxPathDepth <= $d) end' <<<"$plan")" == "true" ]] && echo true || echo false)" \
      "GET /v1/explain/{queryId} -> ${x1_code}; plan ${plan} within graphLimit ${graph_limit}, vectorLimit ${vector_limit}, maxPathDepth ${max_depth}"
  else
    check X1 false "no query ID to explain (Q1 failed)"
  fi

  sc_step "I1 idempotent replay (same Idempotency-Key, same body)"
  http_call POST /v1/query yes "${work}/query.json" "$query_max" "Idempotency-Key: ${idem_key}"
  local i1_code="$HTTP_CODE" i1_query i1_hash i1_replayed=false
  i1_query="$(body '.queryId // empty')"
  i1_hash="$(body '.answer.provenance.answerHash // empty')"
  replayed_header && i1_replayed=true
  check I1 "$([[ "$i1_code" == "200" && "$i1_replayed" == "true" && -n "$query_id" && "$i1_query" == "$query_id" && -n "$answer_hash" && "$i1_hash" == "$answer_hash" ]] && echo true || echo false)" \
    "replay -> ${i1_code}, Idempotent-Replayed ${i1_replayed}, queryId ${i1_query:-none} (first ${query_id:-none}), same answer hash $([[ -n "$answer_hash" && "$i1_hash" == "$answer_hash" ]] && echo true || echo false) (a different queryId would be a duplicate query)"

  sc_step "I2 same Idempotency-Key, different body"
  jq -n --arg q "${question} (idempotency conflict probe)" --argjson t "$timeout_ms" '{question:$q, mode:"SYNC", constraints:{timeoutMs:$t}}' >"${work}/conflict.json"
  http_call POST /v1/query yes "${work}/conflict.json" 30 "Idempotency-Key: ${idem_key}"
  local i2_code="$HTTP_CODE"
  check I2 "$([[ "$i2_code" == "409" && "$(body .error.code)" == "IDEMPOTENCY_CONFLICT" ]] && echo true || echo false)" "-> ${i2_code} $(body '.error.code // "no error code"') (expected 409 IDEMPOTENCY_CONFLICT)"

  sc_step "ERR expected error path (blank question)"
  jq -n --argjson t "$timeout_ms" '{question:"   ", mode:"SYNC", constraints:{timeoutMs:$t}}' >"${work}/blank.json"
  http_call POST /v1/query yes "${work}/blank.json" 30
  local err_code="$HTTP_CODE"
  check ERR "$([[ "$err_code" == "400" && "$(body .schemaVersion)" == "error-v1" && "$(body .error.code)" == "INVALID_REQUEST" && "$(body .error.retryable)" == "false" && "$(body '[.error.details[]? | .field] | index("question") != null')" == "true" ]] && echo true || echo false)" \
    "blank question -> ${err_code} $(body '.error.code // "no error code"') (expected 400 error-v1 INVALID_REQUEST on field question)"

  sc_step "H4 readiness through the ALB (served requests per API)"
  check H4:query-api "$([[ "$q_code" == "200" ]] && echo true || echo false)" "POST /v1/query served ${q_code}"
  check H4:jobs-api "$([[ "$h2_code" == "404" ]] && echo true || echo false)" "GET /v1/jobs/{id} served ${h2_code}"
  check H4:evidence-api "$([[ "$e1_code" == "200" ]] && echo true || echo false)" "GET /v1/evidence/{id} served ${e1_code}"
  check H4:explain-api "$([[ "$x1_code" == "200" ]] && echo true || echo false)" "GET /v1/explain/{id} served ${x1_code}"

  http_record="$(jq -n --arg base "$base_url" --arg q "$question" --argjson t "$timeout_ms" \
    --argjson g "$graph_limit" --argjson v "$vector_limit" --argjson d "$max_depth" --argjson maxt "$max_timeout_ms" \
    --arg cfg "${cfg#"$SC_REPO_ROOT"/}" --arg cfg_sha "$(sc_sha256 "$cfg")" --arg key "$idem_key" \
    --arg qid "$query_id" --arg bundle "$bundle" --arg ev "$evidence_id" --arg hash "$answer_hash" \
    --argjson plan "$plan" --argjson claims "${claims:-0}" \
    '{baseUrl:$base,
      query:{question:$q, mode:"SYNC", requestedWindow:{startYear:2015, endYear:2024}, requestedRankingSize:5,
             timeoutMs:$t, idempotencyKey:$key},
      configuredBounds:{file:$cfg, sha256:$cfg_sha, graphLimit:$g, vectorLimit:$v, maxPathDepth:$d, maxTimeoutMs:$maxt},
      executedPlan:$plan,
      result:{queryId:$qid, answerHash:$hash, claims:$claims, evidenceBundleId:$bundle, fetchedEvidenceId:$ev}}')"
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

  sc_step "H3 health: ALB target health of the API services"
  api_running="$(o '[.ecs_services.value | to_entries[] | select(.key != "query-worker") | .value] | add // 0')"
  if [[ "$api_running" -gt 0 && -n "$(o '.alb_dns_name.value // empty')" ]]; then
    for svc in $(o '.ecs_services.value | to_entries[] | select(.key != "query-worker" and .value > 0) | .key'); do
      desired="$(o ".ecs_services.value[\"${svc}\"]")"
      tg="$(o ".api_target_groups.value[\"${svc}\"] // empty")"
      if [[ "$tg" != arn:*:targetgroup/* ]]; then
        check "H3:${svc}" false "the outputs file names no target group for ${svc} (api_target_groups; apply the current Terraform)"
        continue
      fi
      states="$(sc_aws elbv2 describe-target-health --target-group-arn "$tg" --query 'TargetHealthDescriptions[].TargetHealth.State' --output json)" ||
        sc_die 40 "describe-target-health ${svc} failed"
      check "H3:${svc}" "$(jq --argjson n "$desired" 'length >= $n and all(.[]; . == "healthy")' <<<"$states")" \
        "targets $(jq -c . <<<"$states") (expected at least ${desired}, all healthy)"
    done
  else
    sc_info "H3 skipped: no API service running or no load balancer"
  fi

  sc_step "HTTP checks (H1, H2, Q1, Q2, E1, X1, I1, I2, ERR, H4)"
  [[ -n "$base_url" ]] || base_url="${SCHOLARCHAIN_API_BASE_URL:-}"
  [[ -n "$base_url" ]] || { alb="$(o '.alb_dns_name.value // empty')"; [[ -z "$alb" ]] || base_url="https://${alb}"; }
  if [[ -n "$base_url" && "$api_running" -gt 0 ]]; then
    sc_https_base_url "$base_url"
    http_checks
  else
    sc_info "HTTP checks skipped: no API task running or no base URL (enable_services and enable_ingress are off)"
  fi
fi

if [[ -n "$evidence" ]]; then
  mkdir -p "$evidence"
  jq -n --arg sha "$expect_sha" --arg env "$env_name" --arg at "$(sc_utc_now)" --argjson r "$results" --argjson f "$failures" \
    --argjson http "$http_record" \
    '{schemaVersion:"smoke-test-v2", environment:$env, expectedSha:$sha, checkedAt:$at, failures:$f, results:$r, http:$http}' >"${evidence}/smoke-test.json"
fi

if [[ "$failures" -gt 0 ]]; then
  sc_die 50 "${failures} smoke check(s) failed"
fi
sc_result "PASS deployed revision ${expect_sha} verified in ${env_name}"
