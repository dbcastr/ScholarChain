#!/usr/bin/env bash
# Offline consistency check of the read APIs' time limits in the deployment configuration. Owner:
# infra-engineer. Phase 15 work order 24 (fix F1 of INC-20261124-deploy3-explain-504,
# docs/incidents/2026-11-24-deploy3-explain-504.md).
#
# Deploy 3 failed smoke check X1 with a 504 TIMEOUT: explain-api's one store budget
# (servicesRuntime.explain.timeoutMs, 2500 ms then) covers 4 sequential DynamoDB calls plus hash
# verification and decode/encode on 0.25 vCPU, and every recorded explain request took 1558-2765
# ms (2 of 7 timed out). evidence-api's slowest recorded request took 954 ms against the same 2500
# ms. The relations checked here, for explain and evidence (<s>.timeoutMs):
#   - core's range of an instance timeoutMs (IntBound("timeoutMs", min, max) in
#     modules/core ServicesRuntimeConfig.scala, read only);
#   - headroom: timeoutMs >= HeadroomFactor (2) x the worst recorded latency of that route
#     (explain 2765 ms, so at least 5530; evidence 954 ms, so at least 1908);
#   - the smoke test does not cut the server limit short: timeoutMs + TransportMarginMs (5000 ms:
#     TLS, the ALB, authentication and routing; deploy 3 logged 2678 ms for a 2500 ms limit)
#     <= the curl --max-time of that check in scripts/smoke-test.sh (X1 for explain, E1 for
#     evidence) x 1000;
#   - the outer limits exceed it: http.drainSeconds * 1000 (a draining task finishes the request),
#     http.maxRequestSeconds * 1000 and the ALB idle_timeout (infra/terraform/ingress.tf) * 1000.
# No service calls explain or evidence over HTTP (query-api and jobs-api only return the explain
# link), so these are the only time limits around the two routes. The pinned values (explain 6000,
# evidence 2500) are checked too, and the rules are applied to scratch copies that must fail:
# explain 2500 (deploy 3), explain 5000, explain 10001 (over the smoke margin), explain 300001
# (outside core's range) and evidence 1500; plus a 10 s X1 curl limit and a 5 s ALB idle timeout.
# Reads files only; no AWS, network or sbt call; nothing in the repository is written.
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
sc_t_isolate
sc_t_tmp
SC_NAME="test-config-read-timeouts"
# shellcheck source=scripts/lib/common.sh
source "${SC_T_REPO}/scripts/lib/common.sh"

cfg="${SC_T_REPO}/infra/config/scholarchain-config-course.yaml"
core_src="${SC_T_REPO}/modules/core/src/main/scala/scholarchain/core/config/ServicesRuntimeConfig.scala"
smoke="${SC_T_REPO}/scripts/smoke-test.sh"
ingress="${SC_T_REPO}/infra/terraform/ingress.tf"

HeadroomFactor=2
ExplainWorstMs=2765
EvidenceWorstMs=954
TransportMarginMs=5000

echo "== inputs: core's timeoutMs range, the smoke test's X1 and E1 curl limits, the ALB idle timeout"
range="$(sed -n 's/^[[:space:]]*IntBound("timeoutMs",[[:space:]]*\([0-9][0-9]*\),[[:space:]]*\([0-9][0-9]*\)).*/\1 \2/p' "$core_src" | head -n 1)"
# shellcheck disable=SC2016 # the sed scripts match the literal ${...} text of smoke-test.sh
x1_lines="$(sed -n 's/^[[:space:]]*http_call GET "\/v1\/explain\/${query_id}" yes - \([0-9][0-9]*\)[[:space:]]*$/\1/p' "$smoke")"
# shellcheck disable=SC2016
e1_lines="$(sed -n 's/^[[:space:]]*http_call GET "\/v1\/evidence\/${evidence_id}?bundleId=${bundle}" yes - \([0-9][0-9]*\)[[:space:]]*$/\1/p' "$smoke")"
alb_idle="$(sed -n 's/^[[:space:]]*idle_timeout[[:space:]]*=[[:space:]]*\([0-9][0-9]*\)[[:space:]]*$/\1/p' "$ingress" | head -n 1)"
if [[ "$range" =~ ^[0-9]+\ [0-9]+$ && "$x1_lines" =~ ^[0-9]+$ && "$e1_lines" =~ ^[0-9]+$ && "$alb_idle" =~ ^[0-9]+$ ]]; then
  sc_t_pass "read core's timeoutMs range (${range/ /..}), X1 curl --max-time ${x1_lines} s, E1 curl --max-time ${e1_lines} s (one call each) and ALB idle_timeout ${alb_idle} s"
else
  sc_t_fail "read core's timeoutMs range, exactly one X1 and one E1 http_call with a literal --max-time, and the ALB idle_timeout (got '${range}', '${x1_lines}', '${e1_lines}', '${alb_idle}')"
  sc_t_done test-config-read-timeouts
fi
t_min="${range% *}"
t_max="${range#* }"

# route_errors <label> <timeoutMs> <worst ms> <curl max s> <drain s> <request s> <alb idle s>:
# prints nothing when every relation of the header holds; otherwise one line per violation.
route_errors() {
  local label="$1" t="$2" worst="$3" curl_s="$4" drain="$5" req="$6" alb="$7" floor
  if ! [[ "$t" =~ ^[0-9]{1,7}$ ]]; then
    printf '%s.timeoutMs is not an integer (got %s)\n' "$label" "${t:-missing}"
    return
  fi
  floor=$((HeadroomFactor * worst))
  ((t >= t_min && t <= t_max)) || printf '%s.timeoutMs %s is outside core range %s..%s\n' "$label" "$t" "$t_min" "$t_max"
  ((t >= floor)) || printf '%s.timeoutMs %s is below the headroom floor %s x %s ms = %s ms\n' "$label" "$t" "$HeadroomFactor" "$worst" "$floor"
  ((t + TransportMarginMs <= curl_s * 1000)) ||
    printf '%s.timeoutMs %s + %s ms transport margin exceeds the smoke curl --max-time %s s\n' "$label" "$t" "$TransportMarginMs" "$curl_s"
  ((drain * 1000 > t)) || printf 'http.drainSeconds %s s must exceed %s.timeoutMs %s\n' "$drain" "$label" "$t"
  ((req * 1000 > t)) || printf 'http.maxRequestSeconds %s s must exceed %s.timeoutMs %s\n' "$req" "$label" "$t"
  ((alb * 1000 > t)) || printf 'ALB idle_timeout %s s must exceed %s.timeoutMs %s\n' "$alb" "$label" "$t"
}

# config_errors <config file> [X1 curl s] [ALB idle s]: route_errors for explain and evidence.
config_errors() {
  local f="$1" x1="${2:-$x1_lines}" alb="${3:-$alb_idle}" drain req
  drain="$(sc_yaml_scalar "$f" servicesRuntime.http.drainSeconds)"
  req="$(sc_yaml_scalar "$f" servicesRuntime.http.maxRequestSeconds)"
  if ! [[ "$drain" =~ ^[0-9]{1,6}$ && "$req" =~ ^[0-9]{1,6}$ ]]; then
    printf 'http.drainSeconds (%s) or http.maxRequestSeconds (%s) is not an integer\n' "${drain:-missing}" "${req:-missing}"
    return
  fi
  route_errors explain "$(sc_yaml_scalar "$f" servicesRuntime.explain.timeoutMs)" "$ExplainWorstMs" "$x1" "$drain" "$req" "$alb"
  route_errors evidence "$(sc_yaml_scalar "$f" servicesRuntime.evidence.timeoutMs)" "$EvidenceWorstMs" "$e1_lines" "$drain" "$req" "$alb"
}

echo "== config: explain and evidence time limits have headroom and fit inside the outer limits"
sc_t_eq "course configuration: every read time-limit relation holds" "" "$(config_errors "$cfg")"
sc_t_eq "course configuration: explain.timeoutMs 6000 (F1, was 2500), evidence.timeoutMs 2500 (unchanged)" "6000,2500" \
  "$(sc_yaml_scalar "$cfg" servicesRuntime.explain.timeoutMs),$(sc_yaml_scalar "$cfg" servicesRuntime.evidence.timeoutMs)"
for input in samples 10k 50k; do
  f="${SC_T_REPO}/infra/config/inputs/scholarchain-config-course-${input}.yaml"
  sc_t_eq "input ${input}: every read time-limit relation holds" "" "$(config_errors "$f")"
done

echo "== config: the rules fail on scratch copies (never the repository file)"
# <label>|<sed expression>|<expected violation regex>|<X1 curl s or empty>|<ALB idle s or empty>
cases=(
  "explain 2500 (deploy 3)|/^  explain:\$/,/^    timeoutMs:/ s/^    timeoutMs: [0-9]*\$/    timeoutMs: 2500/|explain.timeoutMs 2500 is below the headroom floor 2 x 2765 ms = 5530 ms||"
  "explain 5000|/^  explain:\$/,/^    timeoutMs:/ s/^    timeoutMs: [0-9]*\$/    timeoutMs: 5000/|explain.timeoutMs 5000 is below the headroom floor||"
  "explain 10001 (over the X1 smoke margin)|/^  explain:\$/,/^    timeoutMs:/ s/^    timeoutMs: [0-9]*\$/    timeoutMs: 10001/|explain.timeoutMs 10001 \\+ 5000 ms transport margin exceeds the smoke curl --max-time 15 s||"
  "explain 300001 (outside core's range)|/^  explain:\$/,/^    timeoutMs:/ s/^    timeoutMs: [0-9]*\$/    timeoutMs: 300001/|explain.timeoutMs 300001 is outside core range 1..300000||"
  "evidence 1500|/^  evidence:\$/,/^    timeoutMs:/ s/^    timeoutMs: [0-9]*\$/    timeoutMs: 1500/|evidence.timeoutMs 1500 is below the headroom floor 2 x 954 ms = 1908 ms||"
  "X1 curl limit 10 s|s/^XNOCHANGE//|explain.timeoutMs 6000 \\+ 5000 ms transport margin exceeds the smoke curl --max-time 10 s|10|"
  "ALB idle timeout 5 s|s/^XNOCHANGE//|ALB idle_timeout 5 s must exceed explain.timeoutMs 6000||5"
)
n=0
for c in "${cases[@]}"; do
  n=$((n + 1))
  IFS='|' read -r label expr want x1 alb <<<"$c"
  out="${SC_T_TMP}/read-${n}.yaml"
  sed "$expr" "$cfg" >"$out"
  if [[ -z "$x1" && -z "$alb" ]] && cmp -s "$cfg" "$out"; then
    sc_t_fail "scratch copy '${label}' differs from the repository file"
    continue
  fi
  sc_t_grep "${label} is refused" "$want" <(config_errors "$out" "${x1:-$x1_lines}" "${alb:-$alb_idle}")
done
# The explain mutations change explain only (the evidence block keeps 2500, and jobs too).
sed '/^  explain:$/,/^    timeoutMs:/ s/^    timeoutMs: [0-9]*$/    timeoutMs: 2500/' "$cfg" >"${SC_T_TMP}/explain-only.yaml"
sc_t_eq "scratch explain mutation leaves jobs and evidence unchanged" "2500,2500,2500" \
  "$(sc_yaml_scalar "${SC_T_TMP}/explain-only.yaml" servicesRuntime.jobs.timeoutMs),$(sc_yaml_scalar "${SC_T_TMP}/explain-only.yaml" servicesRuntime.evidence.timeoutMs),$(sc_yaml_scalar "${SC_T_TMP}/explain-only.yaml" servicesRuntime.explain.timeoutMs)"

sc_t_done test-config-read-timeouts
