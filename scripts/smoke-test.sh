#!/usr/bin/env bash
# Smoke test of a deployed ScholarChain environment. Owner: infra-engineer.
# Verifies that the deployed revision is the expected Git SHA, that the stack is healthy, and,
# when the APIs are running behind the ALB, that one real bounded collaboration query works end to
# end (answer, cited evidence, idempotent replay, expected error path).
#
# Usage:
#   scripts/smoke-test.sh --env course --expect-sha SHA --outputs-file FILE [--evidence-dir DIR]
#                         [--base-url https://host] [--scan-poll-seconds N] [--scan-wait-seconds N]
#   scripts/smoke-test.sh --env course --expect-sha SHA --ecs-only --cluster NAME --services a,b
#
#   --outputs-file  `terraform output -json` of the deployment (written by deploy.sh)
#   --scan-poll-seconds  R2:scan poll interval, an integer from 1 to 60 (default 10)
#   --scan-wait-seconds  R2:scan maximum wait for a COMPLETE scan, an integer from 0 to 1800
#                   (default 300). deploy.sh passes neither, so a deployment always uses the
#                   defaults. Neither can make a check pass: only a COMPLETE scan with zero
#                   CRITICAL findings passes; a shorter wait can only fail sooner. Both values are
#                   recorded in smoke-test.json (imageScan).
#   --base-url      HTTPS base URL of the APIs: the DNS name the ALB certificate is issued for.
#                   Default: SCHOLARCHAIN_API_BASE_URL, else the outputs' api_base_url
#                   (https://<api_domain_name>, the host of the Terraform-managed certificate). The
#                   ALB's own DNS name is never used: the certificate does not name it. When API
#                   services run behind the ALB and no base URL is known, check HTTP fails.
#   --ecs-only      only the revision checks of the named services (used by rollback.sh)
#
# Inputs (environment, names only): SCHOLARCHAIN_SMOKE_API_KEY (a bearer API key whose SHA-256 is
# in the deployment's api-keys-v1 secret; required when the HTTP checks run; sent to curl on stdin,
# never on a command line, never printed or written), SCHOLARCHAIN_API_BASE_URL (optional, above),
# AWS_PROFILE (the operator's principal; every AWS call here is a read).
#
# Revision and stack checks (read-only AWS calls, each with a timeout):
#   R1 the outputs' image_tag equals --expect-sha;
#   R2 the image tag exists in ECR (DescribeImages);
#   R2:scan the scan of the image ECS runs reports no CRITICAL finding (Phase 14 repair 08):
#      - the image: when the tag is an image manifest (OCI image manifest or Docker v2 manifest
#        whose artifact type is an image config), that manifest's digest. When the tag is an
#        image index or Docker manifest list (for example a BuildKit build with a provenance
#        attestation), the index is read (BatchGetImage, index media types only) and the single
#        child image manifest for linux/amd64 is chosen (the task definitions' runtime platform
#        LINUX/X86_64, infra/terraform/compute.tf); attestation manifests
#        (vnd.docker.reference.type=attestation-manifest) are ignored, and zero or several
#        matching children fail; so do a failed BatchGetImage call and a non-empty failures[]
#        (the message names each failure code and reason). ECR basic scanning scanned the child
#        image and not the index in deploy 2 (observed by read-only inspection on 2026-11-15;
#        infra/terraform/README.md, section "ECR image scanning"), so the tag's own digest is
#        never queried for findings;
#      - the wait: DescribeImageScanFindings for that digest, every --scan-poll-seconds (default
#        10 s) for at most --scan-wait-seconds (default 300 s), that is at most
#        1 + wait/poll calls (31 at the defaults; each call also has the SC_AWS_TIMEOUT limit,
#        so a hanging API can stretch the wall time beyond the wait, never the number of calls).
#        IN_PROGRESS, PENDING, ScanNotFoundException (the scan is not
#        registered yet) and a failed call are polled again; COMPLETE stops the wait, and so do
#        FAILED, UNSUPPORTED_IMAGE and every other status (each fails at once);
#      - the verdict: PASS only on status COMPLETE with findingSeverityCounts.CRITICAL absent or
#        0. A timeout (still IN_PROGRESS or PENDING), no scan after the wait, or a call that
#        still fails at the end fails with a message naming the digest and the wait;
#      - the record: smoke-test.json "imageScan" holds the tag, the tag's digest and media type,
#        the scanned digest, how it was resolved, the platform, the status and description, the
#        severity counts, the CRITICAL count, the completion time, the number of polls and the
#        poll bounds used;
#      only read-only ECR calls: describe-images, batch-get-image, describe-image-scan-findings;
#   R3 every task definition (the six services and the three pipeline tasks: storage-loader,
#      embed-enqueue, embed-work) references <repository>:<expect-sha>;
#   R4 every service with desired > 0 runs desired tasks, all on that revision, rollout COMPLETED;
#   S1 the eight DynamoDB tables are ACTIVE with point-in-time recovery on;
#   S2 every bucket blocks all public access;
#   S3 every vector index of both embedding index sets exists (output vector_index_sets; the
#   active set serves the deployment, the inactive one is the target of a provider switch);
#   S4 every queue answers; S5 the pipeline state machine is ACTIVE;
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
# The query bound is explicit and recorded in smoke-test.json: the question names the ranking size
# ("top 5", the planner's TopN cue) and a window that is one of the configured analysis windows
# (graph.windows of the deployment configuration; the latest one, 2015-2026 in the course file).
# Exact metrics and rankings are stored only for those windows (metrics-load), and the workflow
# abstains on any other window (modules/rag ResolverGraphSuite "a window without stored metrics
# abstains"), so a window outside graph.windows could never pass Q1. constraints.timeoutMs is
# servicesRuntime.query.defaultTimeoutMs of the committed configuration; the workflow's
# graphLimit, vectorLimit and maxPathDepth come from its retrieval section (query-request-v1
# refuses those as client constraints with 422 UNSUPPORTED_CONSTRAINT), and X1 checks the executed
# plan against them.
# Time limits (Phase 14 repair 36): both are read from the configuration, never written here. In the
# course file constraints.timeoutMs is 25000 (was 20000), above operations.synchronousDeadlineMs
# 21000 (was 15000), so the workflow has room for one synthesis retry after an invalid first reply
# (deploys 3 and 4 abstained with the retry skipped) and still ends with its own audited result
# rather than a 504. The Q1 and I1 curl --max-time is maxTimeoutMs / 1000 + 15 = 60 s (maxTimeoutMs
# 45000 unchanged), above the 25 s client limit and below the ALB idle timeout (130 s,
# infra/terraform/ingress.tf); scripts/tests/test-config-rag-runtime.sh checks these relations.
# Cost: Q1 runs the workflow once (Bedrock, at most about USD 0.10 at the configured token
# bounds); I1 replays the stored answer and I2 and ERR are refused before the workflow runs.
#
# Abstention diagnostics (Phase 14 repair 31): when Q1 or the I1 replay returns an abstained answer,
# http.abstentions gets one entry for that check, so a failed Q1 names its cause (deploy 2 recorded
# only "abstained true"). Each entry holds the check, the queryId (qry- grammar), the claim count,
# the reason codes of the answer summary's "failed closed (CODE): CODE[: stop_reason]" texts
# (summaryReasonCodes; summaryStopReasons only from the fixed Converse list end_turn, max_tokens,
# stop_sequence, tool_use, guardrail_intervened, content_filtered), and, for Q1 when X1 got a 200
# explain record of the same queryId, the explain record's stage issues as {stage, code} and its
# model attempts as {attempt, outcome, outputTokens} (null when X1 was not read), the union of the
# codes (reasonCodes), the configuration's ragRuntime.maxOutputTokens, and the code pattern. Only
# values matching fixed grammars are kept (codes ^[A-Z][A-Z0-9_]{0,63}$, stages
# ^[a-z][a-z0-9-]{0,63}$, integers): never the summary, a claim or issue message text, evidence
# content, a model ID, the API key, the Authorization header or an IPv4 literal (an entry that
# would contain the key or an IPv4 literal is replaced by a note; the grammars already exclude
# both). The Q1 detail also names the summary's codes ("reasons CODE,CODE"). The diagnostics never
# change a check's result: an abstained answer still fails Q1.
#
# Warm-up (Phase 14 repair 30): each service binds its HTTP port only after its startup warm-up
# (at most 20 s for course), so a new task's ALB target turns healthy up to about 20 s later. No
# wait is added here: deploy.sh runs this script only after `aws ecs wait services-stable` (at most
# 40 polls of 15 s, bounded by SC_AWS_TIMEOUT 900 s per service), and with a load balancer a
# rollout reaches a single deployment only after the new tasks pass the target group's health
# check (interval 15 s, healthy threshold 2; infra/terraform/ingress.tf). ECS ignores failing ALB
# checks for health_check_grace_period_seconds 90 after a task starts (compute.tf), which covers
# JVM start, a 20 s warm-up and two passing checks (about 55 to 60 s).
#
# Evidence: --evidence-dir DIR receives smoke-test.json, schema smoke-test-v4 (v4 adds
# http.abstentions, Phase 14 repair 31; v3 added the imageScan object of R2:scan, Phase 14 repair
# 08; the other fields are those of v2).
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
# R2:scan bounds (header): poll interval and maximum wait, in seconds.
scan_poll=10
scan_wait=300
while [[ $# -gt 0 ]]; do
  case "$1" in
    --env) env_name="${2:-}"; shift 2 ;;
    --scan-poll-seconds) scan_poll="${2:-}"; shift 2 ;;
    --scan-wait-seconds) scan_wait="${2:-}"; shift 2 ;;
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
if ! [[ "$scan_poll" =~ ^[1-9][0-9]?$ ]] || ((scan_poll > 60)); then
  sc_die 2 "--scan-poll-seconds must be an integer from 1 to 60"
fi
if ! [[ "$scan_wait" =~ ^(0|[1-9][0-9]{0,3})$ ]] || ((scan_wait > 1800)); then
  sc_die 2 "--scan-wait-seconds must be an integer from 0 to 1800"
fi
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
work_cleanup() { [[ -z "$work" ]] || rm -rf -- "$work"; }
# ensure_work: a private temporary directory (R2:scan error text, HTTP bodies), removed on exit.
ensure_work() {
  [[ -z "$work" ]] || return 0
  work="$(mktemp -d "${TMPDIR:-/tmp}/scholarchain-smoke.XXXXXX")"
  chmod 700 "$work"
  trap work_cleanup EXIT
}

# ---------------------------------------------------------------------------------------------
# R2:scan helpers (header). Read-only ECR calls only.
# ---------------------------------------------------------------------------------------------
# The runtime platform of every task definition (infra/terraform/compute.tf runtime_platform
# LINUX / X86_64), in OCI platform terms. Keep each a plain literal on one line: the self-test
# (test-smoke-test.sh "platform") reads them and fails when any runtime_platform value in
# infra/terraform/*.tf does not map to them (X86_64 -> amd64, LINUX -> linux).
SCAN_OS="linux"
SCAN_ARCH="amd64"
INDEX_MEDIA_TYPES=("application/vnd.oci.image.index.v1+json" "application/vnd.docker.distribution.manifest.list.v2+json")
image_scan='null'

# is_image_manifest <manifest media type> <artifact media type>: true for an image manifest
# whose artifact type (the config media type) is an image config or absent.
is_image_manifest() {
  case "$1" in
    application/vnd.oci.image.manifest.v1+json | application/vnd.docker.distribution.manifest.v2+json) ;;
    *) return 1 ;;
  esac
  case "$2" in
    "" | application/vnd.oci.image.config.v1+json | application/vnd.docker.container.image.v1+json) return 0 ;;
    *) return 1 ;;
  esac
}

# resolve_scan_digest <repository> <tag digest> <tag media type> <tag artifact media type>: sets
# SCAN_DIGEST and SCAN_RESOLVED (manifest | index), or SCAN_RESOLVE_ERROR.
resolve_scan_digest() {
  local repo="$1" digest="$2" media="$3" artifact="$4" idx manifest
  SCAN_DIGEST=""
  SCAN_RESOLVED=""
  SCAN_RESOLVE_ERROR=""
  if is_image_manifest "$media" "$artifact"; then
    SCAN_DIGEST="$digest"
    SCAN_RESOLVED="manifest"
    return 0
  fi
  if [[ "$media" != "${INDEX_MEDIA_TYPES[0]}" && "$media" != "${INDEX_MEDIA_TYPES[1]}" ]]; then
    SCAN_RESOLVE_ERROR="the tag is neither an image manifest nor an image index (media type ${media:-none}, artifact type ${artifact:-none})"
    return 1
  fi
  if ! idx="$(sc_aws ecr batch-get-image --repository-name "$repo" --image-ids "imageDigest=${digest}" \
    --accepted-media-types "${INDEX_MEDIA_TYPES[@]}" 2>/dev/null)"; then
    SCAN_RESOLVE_ERROR="batch-get-image of the image index ${digest} failed"
    return 1
  fi
  # A non-empty failures[] refuses the answer even when an image is returned (Phase 14 repair 10).
  local failed_ids
  failed_ids="$(jq -r '(.failures // []) | if type == "array" and length > 0
      then map("\(.failureCode // "unknown"): \(.failureReason // "no reason")") | join("; ") else empty end' <<<"$idx" 2>/dev/null || true)"
  if [[ -n "$failed_ids" ]]; then
    SCAN_RESOLVE_ERROR="batch-get-image reported failures for the image index ${digest}: ${failed_ids:0:300}"
    return 1
  fi
  if ! manifest="$(jq -er 'if (.failures // []) == [] then .images[0].imageManifest // empty else empty end' <<<"$idx")"; then
    SCAN_RESOLVE_ERROR="batch-get-image returned no manifest for the image index ${digest}"
    return 1
  fi
  local list
  local -a picks=()
  if ! list="$(jq -r --arg os "$SCAN_OS" --arg arch "$SCAN_ARCH" '
      [.manifests[]?
       | select(.mediaType == "application/vnd.oci.image.manifest.v1+json"
                or .mediaType == "application/vnd.docker.distribution.manifest.v2+json")
       | select((.annotations["vnd.docker.reference.type"] // "") != "attestation-manifest")
       | select(.platform.os == $os and .platform.architecture == $arch)
       | .digest] | .[]' <<<"$manifest" 2>/dev/null)"; then
    SCAN_RESOLVE_ERROR="the image index ${digest} is not readable JSON"
    return 1
  fi
  [[ -z "$list" ]] || mapfile -t picks <<<"$list"
  if [[ ${#picks[@]} -ne 1 || ! "${picks[0]:-}" =~ ^sha256:[0-9a-f]{64}$ ]]; then
    SCAN_RESOLVE_ERROR="the image index ${digest} holds ${#picks[@]} ${SCAN_OS}/${SCAN_ARCH} image manifests (exactly one expected; attestations ignored)"
    return 1
  fi
  SCAN_DIGEST="${picks[0]}"
  SCAN_RESOLVED="index"
}

# scan_wait_for <repository> <digest>: polls DescribeImageScanFindings every $scan_poll seconds,
# at most 1 + scan_wait/scan_poll calls. Sets SCAN_STATUS (an ECR status, SCAN_NOT_FOUND or
# CALL_FAILED), SCAN_DESC, SCAN_COUNTS (JSON object), SCAN_COMPLETED_AT, SCAN_POLLS and SCAN_WAITED.
scan_wait_for() {
  local repo="$1" digest="$2" out max_polls=$((scan_wait / scan_poll + 1)) n=0
  ensure_work
  SCAN_STATUS=""
  SCAN_DESC=""
  SCAN_COUNTS='{}'
  SCAN_COMPLETED_AT=""
  SCAN_WAITED=0
  while :; do
    n=$((n + 1))
    if out="$(sc_aws ecr describe-image-scan-findings --repository-name "$repo" --image-id "imageDigest=${digest}" 2>"${work}/scan.err")" &&
      jq -e 'type == "object"' <<<"$out" >/dev/null 2>&1; then
      SCAN_STATUS="$(jq -r '.imageScanStatus.status // "NONE"' <<<"$out")"
      SCAN_DESC="$(jq -r '.imageScanStatus.description // ""' <<<"$out")"
      SCAN_DESC="${SCAN_DESC:0:300}"
      case "$SCAN_STATUS" in
        COMPLETE)
          SCAN_COUNTS="$(jq -c '.imageScanFindings.findingSeverityCounts // {}' <<<"$out")"
          SCAN_COMPLETED_AT="$(jq -r '.imageScanFindings.imageScanCompletedAt // "" | tostring' <<<"$out")"
          break
          ;;
        IN_PROGRESS | PENDING) ;;
        *) break ;;
      esac
    elif grep -q 'ScanNotFoundException' "${work}/scan.err" 2>/dev/null; then
      SCAN_STATUS="SCAN_NOT_FOUND"
      SCAN_DESC="no scan exists for the image"
    else
      SCAN_STATUS="CALL_FAILED"
      SCAN_DESC="$(tr '\n\t' '  ' <"${work}/scan.err" 2>/dev/null || true)"
      SCAN_DESC="${SCAN_DESC:0:300}"
    fi
    ((n < max_polls)) || break
    sleep "$scan_poll"
    SCAN_WAITED=$((SCAN_WAITED + scan_poll))
  done
  SCAN_POLLS="$n"
}

# check_image_scan <repository> <describe-images JSON of the tag>: R2:scan.
check_image_scan() {
  local repo="$1" images="$2" tag_digest tag_media tag_artifact critical ok=false detail
  tag_digest="$(jq -r '.imageDetails[0].imageDigest // ""' <<<"$images")"
  tag_media="$(jq -r '.imageDetails[0].imageManifestMediaType // ""' <<<"$images")"
  tag_artifact="$(jq -r '.imageDetails[0].artifactMediaType // ""' <<<"$images")"
  SCAN_STATUS="NOT_RUN"
  SCAN_DESC=""
  SCAN_COUNTS='{}'
  SCAN_COMPLETED_AT=""
  SCAN_POLLS=0
  SCAN_WAITED=0
  critical=""
  if [[ ! "$tag_digest" =~ ^sha256:[0-9a-f]{64}$ ]]; then
    SCAN_DIGEST=""
    SCAN_RESOLVED=""
    detail="describe-images returned no digest for ${repo}:${expect_sha:0:12}"
  elif ! resolve_scan_digest "$repo" "$tag_digest" "$tag_media" "$tag_artifact"; then
    detail="${SCAN_RESOLVE_ERROR}"
  else
    scan_wait_for "$repo" "$SCAN_DIGEST"
    local where
    if [[ "$SCAN_RESOLVED" == "index" ]]; then
      where="${SCAN_DIGEST} (${SCAN_OS}/${SCAN_ARCH} image of index ${tag_digest:0:19})"
    else
      where="${SCAN_DIGEST} (the tag's image manifest)"
    fi
    case "$SCAN_STATUS" in
      COMPLETE)
        critical="$(jq -r '.CRITICAL // 0' <<<"$SCAN_COUNTS")"
        [[ "$critical" == "0" ]] && ok=true
        detail="scan of ${where} COMPLETE: CRITICAL findings ${critical}; counts $(jq -c . <<<"$SCAN_COUNTS")"
        ;;
      IN_PROGRESS | PENDING)
        detail="scan of ${where} still ${SCAN_STATUS} after ${SCAN_WAITED}s (${SCAN_POLLS} polls, every ${scan_poll}s, at most ${scan_wait}s): timed out"
        ;;
      SCAN_NOT_FOUND)
        detail="no scan exists for ${where} after ${SCAN_WAITED}s (${SCAN_POLLS} polls, at most ${scan_wait}s): ScanNotFoundException; scan on push did not run for this image"
        ;;
      CALL_FAILED)
        detail="describe-image-scan-findings for ${where} still failing after ${SCAN_WAITED}s (${SCAN_POLLS} polls): ${SCAN_DESC:-no error text}"
        ;;
      *)
        detail="scan of ${where} ended with status ${SCAN_STATUS}: ${SCAN_DESC:-no description}"
        ;;
    esac
  fi
  check R2:scan "$ok" "$detail"
  image_scan="$(jq -n --arg repo "$repo" --arg tag "$expect_sha" --arg td "$tag_digest" --arg tm "$tag_media" \
    --arg ta "$tag_artifact" --arg sd "${SCAN_DIGEST:-}" --arg how "${SCAN_RESOLVED:-}" --arg platform "${SCAN_OS}/${SCAN_ARCH}" \
    --arg status "$SCAN_STATUS" --arg desc "$SCAN_DESC" --argjson counts "$SCAN_COUNTS" --arg critical "$critical" \
    --arg at "$SCAN_COMPLETED_AT" --argjson polls "$SCAN_POLLS" --argjson waited "$SCAN_WAITED" \
    --argjson poll "$scan_poll" --argjson wait "$scan_wait" --arg ok "$ok" \
    '{repository:$repo, tag:$tag, tagDigest:$td, tagMediaType:$tm, tagArtifactMediaType:$ta,
      scannedDigest:(if $sd == "" then null else $sd end), resolvedFrom:(if $how == "" then null else $how end),
      platform:$platform, status:$status, description:$desc, severityCounts:$counts,
      critical:(if $critical == "" then null else ($critical | tonumber) end),
      scanCompletedAt:(if $at == "" then null else $at end), polls:$polls, waitedSeconds:$waited,
      pollIntervalSeconds:$poll, maxWaitSeconds:$wait, passed:($ok == "true")}')"
}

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

# abstention_info <check id> <query response file> <explain response file or ""> <configured
# maxOutputTokens>: prints one JSON object of abstention diagnostics (header, "Abstention
# diagnostics"), or nothing when the response is not an abstained answer. Only values matching a
# fixed grammar are kept: reason codes ^[A-Z][A-Z0-9_]{0,63}$, stage names ^[a-z][a-z0-9-]{0,63}$,
# stop reasons from a fixed list, the qry- grammar, integers, and outcomes ^[A-Z][A-Z_]{0,31}$. No
# summary text, claim text, evidence content, issue message or model ID is copied. Finally the
# whole object is dropped (replaced by a stub naming why) if it would contain the API key or an
# IPv4 literal; the grammars already exclude both, so this is a backstop.
ABSTENTION_CODE_RE='^[A-Z][A-Z0-9_]{0,63}$'
abstention_info() {
  local check="$1" qfile="$2" xfile="$3" max_out="$4" rec
  [[ -n "$xfile" ]] || xfile=/dev/null
  jq -e 'type == "object"' "$xfile" >/dev/null 2>&1 || xfile=/dev/null
  rec="$(jq -c --arg check "$check" --arg code_re "$ABSTENTION_CODE_RE" --arg max_out "$max_out" \
    --slurpfile x "$xfile" '
    def is_code: type == "string" and test($code_re);
    def is_stage: type == "string" and test("^[a-z][a-z0-9-]{0,63}$");
    def is_int: type == "number" and . == floor and . >= 0 and . < 100000000;
    def distinct: reduce .[] as $c ([]; if any(.[]; . == $c) then . else . + [$c] end);
    if (.answer.abstained // null) != true then empty else
      ((.answer.summary // "") | if type == "string" then . else "" end) as $s
      | [$s | scan("failed closed \\(([A-Z][A-Z0-9_]{0,63})\\)(?:: ([A-Z][A-Z0-9_]{0,63})(?:: (end_turn|max_tokens|stop_sequence|tool_use|guardrail_intervened|content_filtered)\\b)?)?")] as $m
      | ([$m[] | .[0], .[1]] | map(select(is_code)) | distinct) as $sc
      | ([$m[] | .[2]] | map(select(type == "string")) | distinct) as $sr
      | (if ($x | length) == 0 then null else ($x[0].issues // [])
           | if type == "array" then [.[] | select(type == "object" and (.stage | is_stage) and (.code | is_code))
               | {stage, code}] | .[:20] else [] end end) as $xi
      | (if ($x | length) == 0 then null else ($x[0].modelAttempts // [])
           | if type == "array" then [.[] | select(type == "object" and (.attempt | is_int))
               | {attempt,
                  outcome: (.outcome | if type == "string" and test("^[A-Z][A-Z_]{0,31}$") then . else null end),
                  outputTokens: (.outputTokens | if is_int then . else null end)}] | .[:10] else [] end end) as $xa
      | {check: $check,
         queryId: (.queryId | if type == "string" and test("^qry-[0-9A-Za-z][0-9A-Za-z-]{0,63}$") then . else null end),
         claims: ((.answer.claims // []) | if type == "array" then length else 0 end),
         reasonCodes: (($sc + [($xi // [])[] | .code]) | distinct),
         summaryReasonCodes: $sc,
         summaryStopReasons: $sr,
         explainIssues: $xi,
         explainModelAttempts: $xa,
         configuredMaxOutputTokens: ($max_out | if test("^[0-9]{1,9}$") then tonumber else null end),
         codePattern: $code_re}
    end' "$qfile" 2>/dev/null)" || rec=""
  [[ -n "$rec" ]] || return 0
  if [[ -n "${SCHOLARCHAIN_SMOKE_API_KEY:-}" && "$rec" == *"${SCHOLARCHAIN_SMOKE_API_KEY}"* ]] ||
    [[ "$rec" =~ [0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3} ]]; then
    rec="$(jq -cn --arg check "$check" '{check:$check, dropped:"the diagnostics matched the API key or an IPv4 literal; nothing recorded"}')"
  fi
  printf '%s\n' "$rec"
}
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
  # Recorded with abstention diagnostics only (never a pass condition); empty when unreadable.
  local max_out_tokens
  max_out_tokens="$(sc_yaml_scalar "$cfg" ragRuntime.maxOutputTokens)"
  [[ "$max_out_tokens" =~ ^[0-9]{1,9}$ ]] || max_out_tokens=""
  # The whole request is bounded by maxTimeoutMs on the server; 15 s of margin for TLS and the ALB.
  local query_max=$((max_timeout_ms / 1000 + 15))
  # The query window: the latest configured analysis window (highest end year, then highest start
  # year) of graph.windows, the only windows with stored exact metrics and rankings.
  local windows w_start w_end
  windows="$(sc_yaml_scalar "$cfg" graph.windows | tr -d '[] ' | tr ',' '\n')"
  for v in $windows; do
    [[ "$v" =~ ^[0-9]{4}-[0-9]{4}$ ]] || sc_die 2 "graph.windows of ${cfg#"$SC_REPO_ROOT"/} has a malformed window: ${v}"
  done
  w_start="$(sort -t- -k2,2n -k1,1n <<<"$windows" | tail -n 1)"
  [[ -n "$w_start" ]] || sc_die 2 "cannot read graph.windows from ${cfg#"$SC_REPO_ROOT"/}"
  w_end="${w_start#*-}"
  w_start="${w_start%-*}"
  ((w_start <= w_end)) || sc_die 2 "graph.windows of ${cfg#"$SC_REPO_ROOT"/} has a window whose start year is after its end year"

  sc_require_cmd curl
  ensure_work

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
  # Planner cues (modules/rag .../workflow/QueryPlanner.scala): "top 5" (TopN, ranking size 5),
  # "distinct coauthors" (DISTINCT_COAUTHOR_COUNT), "between Y1 and Y2" (the plan window). No
  # researcher is named, so no name resolution is needed: RESEARCHER_RANKING over the stored ranking.
  local question="Who are the top 5 researchers with the most distinct coauthors between ${w_start} and ${w_end}?"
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
  # Abstention diagnostics (header): the reason codes of the answer summary, in the detail too.
  local q_reasons="" q_reasons_text=""
  if [[ "$abstained" == "true" ]]; then
    q_reasons="$(abstention_info Q1 "$q_body" "" "$max_out_tokens" | jq -r '(.reasonCodes // []) | join(",")' 2>/dev/null || true)"
    [[ "$q_reasons" =~ ^[A-Z0-9_,]{0,600}$ ]] || q_reasons=""
    q_reasons_text=" reasons ${q_reasons:-none}"
  fi
  check Q1 "$q_ok" "POST /v1/query -> ${q_code} queryId ${query_id:-none} abstained ${abstained:-n/a}${q_reasons_text} (expected 200 query-response-v1 COMPLETED, abstained false)"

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
  local x1_code="n/a" plan='null' x1_body=""
  if [[ "$query_id" =~ ^qry-[0-9A-Za-z][0-9A-Za-z-]{0,63}$ ]]; then
    http_call GET "/v1/explain/${query_id}" yes - 15
    x1_code="$HTTP_CODE"
    # Only a 200 explain record of this very query feeds the abstention diagnostics.
    if [[ "$x1_code" == "200" && "$(body .queryId)" == "$query_id" ]]; then
      x1_body="${work}/explain-response.json"
      cp "$HTTP_BODY" "$x1_body"
    fi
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
  local i1_body="${work}/replay-response.json"
  cp "$HTTP_BODY" "$i1_body"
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

  # Abstention diagnostics (header): one entry per query check (Q1, I1) whose answer abstained.
  # Recorded only; no check passes or fails because of them.
  local abstentions='[]' a_check a_rec
  local -A a_query=([Q1]="$q_body" [I1]="$i1_body") a_explain=([Q1]="$x1_body" [I1]="")
  for a_check in Q1 I1; do
    a_rec="$(abstention_info "$a_check" "${a_query[$a_check]}" "${a_explain[$a_check]}" "$max_out_tokens")"
    [[ -n "$a_rec" ]] || continue
    abstentions="$(jq -c --argjson e "$a_rec" '. + [$e]' <<<"$abstentions")"
    sc_info "${a_check} abstained: reason codes $(jq -r '(.reasonCodes // []) | if length == 0 then "none" else join(",") end' <<<"$a_rec"); explain issue codes $(jq -r 'if .explainIssues == null then "not read" else ([.explainIssues[] | .stage + ":" + .code] | if length == 0 then "none" else join(",") end) end' <<<"$a_rec")"
  done

  http_record="$(jq -n --arg base "$base_url" --arg q "$question" --argjson t "$timeout_ms" \
    --argjson ws "$w_start" --argjson we "$w_end" \
    --argjson g "$graph_limit" --argjson v "$vector_limit" --argjson d "$max_depth" --argjson maxt "$max_timeout_ms" \
    --arg cfg "${cfg#"$SC_REPO_ROOT"/}" --arg cfg_sha "$(sc_sha256 "$cfg")" --arg key "$idem_key" \
    --arg qid "$query_id" --arg bundle "$bundle" --arg ev "$evidence_id" --arg hash "$answer_hash" \
    --argjson plan "$plan" --argjson claims "${claims:-0}" --argjson abst "$abstentions" \
    '{baseUrl:$base,
      query:{question:$q, mode:"SYNC", requestedWindow:{startYear:$ws, endYear:$we}, requestedRankingSize:5,
             timeoutMs:$t, idempotencyKey:$key},
      configuredBounds:{file:$cfg, sha256:$cfg_sha, graphLimit:$g, vectorLimit:$v, maxPathDepth:$d, maxTimeoutMs:$maxt},
      executedPlan:$plan,
      result:{queryId:$qid, answerHash:$hash, claims:$claims, evidenceBundleId:$bundle, fetchedEvidenceId:$ev},
      abstentions:$abst}')"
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
  if tag_images="$(sc_aws ecr describe-images --repository-name "$repo_name" --image-ids "imageTag=${expect_sha}" 2>/dev/null)"; then
    check R2 true "${repo_name}:${expect_sha:0:12} exists"
    sc_step "R2:scan image scan (wait at most ${scan_wait}s, poll every ${scan_poll}s)"
    check_image_scan "$repo_name" "$tag_images"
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

  # Both index sets (Phase 15 decision-14, output vector_index_sets): the active set serves the
  # deployment and the inactive set is the target of a provider switch. Outputs of a stack without
  # vector_index_sets (before work order 43) give the one set in vector_indexes.
  sc_step "S3 vector indexes (both embedding index sets)"
  vb="$(o .vector_bucket.value)"
  for idx in $(o '[(.vector_index_sets.value // {active: .vector_indexes.value}) | to_entries[] | .value | to_entries[] | .value] | unique | .[]'); do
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
  [[ -n "$base_url" ]] || base_url="$(o '.api_base_url.value // empty')"
  if [[ -n "$base_url" && "$api_running" -gt 0 ]]; then
    sc_https_base_url "$base_url"
    http_checks
  elif [[ "$api_running" -gt 0 && -n "$(o '.alb_dns_name.value // empty')" ]]; then
    # APIs run behind a load balancer, but no URL names the certificate's host: fail, never skip.
    check HTTP false "API services run behind the ALB but no base URL is known (outputs api_base_url, SCHOLARCHAIN_API_BASE_URL or --base-url); the HTTP checks cannot run"
  else
    sc_info "HTTP checks skipped: no API task running or no base URL (enable_services and enable_ingress are off)"
  fi
fi

if [[ -n "$evidence" ]]; then
  mkdir -p "$evidence"
  jq -n --arg sha "$expect_sha" --arg env "$env_name" --arg at "$(sc_utc_now)" --argjson r "$results" --argjson f "$failures" \
    --argjson http "$http_record" --argjson scan "$image_scan" \
    '{schemaVersion:"smoke-test-v4", environment:$env, expectedSha:$sha, checkedAt:$at, failures:$f, results:$r,
      imageScan:$scan, http:$http}' >"${evidence}/smoke-test.json"
fi

if [[ "$failures" -gt 0 ]]; then
  sc_die 50 "${failures} smoke check(s) failed"
fi
sc_result "PASS deployed revision ${expect_sha} verified in ${env_name}"
