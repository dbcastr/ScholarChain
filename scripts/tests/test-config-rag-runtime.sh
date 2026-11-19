#!/usr/bin/env bash
# Offline consistency check of the deployment configuration's answer-synthesis bounds. Owner:
# infra-engineer. Phase 14 repair 31: ragRuntime.maxClaims of
# infra/config/scholarchain-config-course.yaml must lie in core's frozen range and must not exceed
# the claim budget that the answer-synthesis-v3 prompt can ask for at the configured output cap:
#
#   claimBudget <= (maxOutputTokens - OutputEnvelopeTokens) / ClaimTokenBound   (integer division)
#
# (modules/rag Synthesis.scala claimBudget). With maxOutputTokens 2048 and both constants 200 that
# is 9; deploy 2 ran with maxClaims 12, so the decoder accepted replies the output cap could not
# hold. The ranges and constants are read from the Scala sources (read only); a value that cannot
# be read fails the test instead of passing it. The same rule is then applied to scratch copies
# with maxClaims 12, 0 and 51, which must fail. Reads files only; no AWS, network or sbt call.
# core's own loader check of the same file runs in `sbt check` (checkDeployConfig, owner
# build-engineer).
# Phase 14 repair 36 adds the query time limits: operations.synchronousDeadlineMs leaves room for
# one synthesis retry, every accepted client time limit exceeds it, and the ALB idle timeout and the
# smoke test's curl limit exceed servicesRuntime.query.maxTimeoutMs (section at the end).
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
sc_t_isolate
sc_t_tmp
SC_NAME="test-config-rag-runtime"
# shellcheck source=scripts/lib/common.sh
source "${SC_T_REPO}/scripts/lib/common.sh"

cfg="${SC_T_REPO}/infra/config/scholarchain-config-course.yaml"
core_src="${SC_T_REPO}/modules/core/src/main/scala/scholarchain/core/config/RagRuntimeConfig.scala"
rag_src="${SC_T_REPO}/modules/rag/src/main/scala/scholarchain/rag/workflow/Synthesis.scala"

# int_bound <key>: "min max" of IntBound("<key>", min, max) in core's RagRuntimeConfig.
int_bound() {
  sed -n "s/^[[:space:]]*IntBound(\"$1\",[[:space:]]*\([0-9][0-9]*\),[[:space:]]*\([0-9][0-9]*\)).*/\1 \2/p" "$core_src" | head -n 1
}
# scala_int <name>: the value of `val <name> = <integer>` in Synthesis.scala.
scala_int() {
  sed -n "s/^[[:space:]]*val $1 = \([0-9][0-9]*\)[[:space:]]*$/\1/p" "$rag_src" | head -n 1
}

claims_range="$(int_bound maxClaims)"
envelope="$(scala_int OutputEnvelopeTokens)"
per_claim="$(scala_int ClaimTokenBound)"
if [[ "$claims_range" =~ ^[0-9]+\ [0-9]+$ && "$envelope" =~ ^[0-9]+$ && "$per_claim" =~ ^[1-9][0-9]*$ ]]; then
  sc_t_pass "read core's maxClaims range (${claims_range/ /..}) and rag's OutputEnvelopeTokens ${envelope}, ClaimTokenBound ${per_claim}"
else
  sc_t_fail "read core's maxClaims range and rag's OutputEnvelopeTokens and ClaimTokenBound (got '${claims_range}', '${envelope}', '${per_claim}')"
  sc_t_done test-config-rag-runtime
fi
claims_min="${claims_range% *}"
claims_max="${claims_range#* }"

# budget_errors <config file>: prints nothing when ragRuntime.maxClaims is within core's range and
# at most the claim budget of ragRuntime.maxOutputTokens; otherwise one line naming the violation.
budget_errors() {
  local claims out budget
  claims="$(sc_yaml_scalar "$1" ragRuntime.maxClaims)"
  out="$(sc_yaml_scalar "$1" ragRuntime.maxOutputTokens)"
  if ! [[ "$claims" =~ ^[0-9]{1,6}$ && "$out" =~ ^[0-9]{1,6}$ ]]; then
    printf 'ragRuntime.maxClaims (%s) or maxOutputTokens (%s) is not an integer\n' "${claims:-missing}" "${out:-missing}"
    return
  fi
  budget=$(((out - envelope) / per_claim))
  if ((claims < claims_min || claims > claims_max)); then
    printf 'ragRuntime.maxClaims %s is outside core range %s..%s\n' "$claims" "$claims_min" "$claims_max"
  elif ((claims > budget)); then
    printf 'ragRuntime.maxClaims %s exceeds the claim budget (%s - %s) / %s = %s\n' "$claims" "$out" "$envelope" "$per_claim" "$budget"
  fi
}

echo "== config: ragRuntime.maxClaims agrees with the answer-synthesis claim budget"
sc_t_eq "course configuration: maxClaims within core's range and <= (maxOutputTokens - ${envelope}) / ${per_claim}" "" "$(budget_errors "$cfg")"
sc_t_eq "course configuration: maxClaims is 9 at maxOutputTokens 2048 (repair 31)" "9,2048" \
  "$(sc_yaml_scalar "$cfg" ragRuntime.maxClaims),$(sc_yaml_scalar "$cfg" ragRuntime.maxOutputTokens)"

echo "== config: the rule fails on scratch copies (never the repository file)"
for bad in 12 0 51; do
  sed "s/^  maxClaims: [0-9]*$/  maxClaims: ${bad}/" "$cfg" >"${SC_T_TMP}/config-${bad}.yaml"
  if [[ "$(sc_yaml_scalar "${SC_T_TMP}/config-${bad}.yaml" ragRuntime.maxClaims)" != "$bad" ]]; then
    sc_t_fail "scratch copy with maxClaims ${bad} was written"
    continue
  fi
  sc_t_grep "maxClaims ${bad} is refused" "ragRuntime.maxClaims ${bad} (exceeds the claim budget|is outside core range)" \
    <(budget_errors "${SC_T_TMP}/config-${bad}.yaml")
done

# ---- Query time limits (Phase 14 repair 36) ------------------------------------------------------
# Deploys 3 and 4 abstained because the synthesis retry was skipped: rag retries only while the time
# left before operations.synchronousDeadlineMs is at least the last attempt's latency (modules/rag
# ModelPort.scala StructuredCaller). Deploy 4 measured about 1761 ms of stages before synthesis and
# a 7153 ms first attempt, so one retry needs a deadline of at least 1761 + 2 * 7153 = 16067 ms
# (RetryFloorMs). The relations checked here are core's rules (ServicesRuntimeConfig, also checked
# by core's loader in `sbt check`, checkDeployConfig) plus the deployment's own:
#   - minTimeoutMs > synchronousDeadlineMs: every accepted client time limit (the workflow runs
#     under min(client timeoutMs, what is left of maxTimeoutMs), modules/services QueryService.scala)
#     lets the workflow reach its own deadline and audited abstention;
#   - synchronousDeadlineMs >= RetryFloorMs;
#   - the ALB idle timeout (infra/terraform/ingress.tf) * 1000 > maxTimeoutMs, and the smoke test's
#     query curl --max-time (maxTimeoutMs / 1000 + 15, scripts/smoke-test.sh) < the idle timeout.
RetryFloorMs=16067
alb_idle="$(sed -n 's/^[[:space:]]*idle_timeout[[:space:]]*=[[:space:]]*\([0-9][0-9]*\)[[:space:]]*$/\1/p' "${SC_T_REPO}/infra/terraform/ingress.tf" | head -n 1)"
# shellcheck disable=SC2016 # the sed script matches the literal $(( )) text of smoke-test.sh
smoke_margin="$(sed -n 's/^[[:space:]]*local query_max=\$((max_timeout_ms \/ 1000 + \([0-9][0-9]*\)))[[:space:]]*$/\1/p' "${SC_T_REPO}/scripts/smoke-test.sh" | head -n 1)"
if [[ "$alb_idle" =~ ^[0-9]+$ && "$smoke_margin" =~ ^[0-9]+$ ]]; then
  sc_t_pass "read the ALB idle_timeout (${alb_idle} s) and the smoke test's query curl margin (${smoke_margin} s)"
else
  sc_t_fail "read the ALB idle_timeout and the smoke test's query_max formula (got '${alb_idle}', '${smoke_margin}')"
  sc_t_done test-config-rag-runtime
fi

# time_errors <config file>: prints nothing when the query time limits satisfy every relation above;
# otherwise one line per violated relation.
time_errors() {
  local f="$1" deadline min def max store req drain attempt call v
  deadline="$(sc_yaml_scalar "$f" operations.synchronousDeadlineMs)"
  min="$(sc_yaml_scalar "$f" servicesRuntime.query.minTimeoutMs)"
  def="$(sc_yaml_scalar "$f" servicesRuntime.query.defaultTimeoutMs)"
  max="$(sc_yaml_scalar "$f" servicesRuntime.query.maxTimeoutMs)"
  store="$(sc_yaml_scalar "$f" servicesRuntime.query.timeoutMs)"
  req="$(sc_yaml_scalar "$f" servicesRuntime.http.maxRequestSeconds)"
  drain="$(sc_yaml_scalar "$f" servicesRuntime.http.drainSeconds)"
  attempt="$(sc_yaml_scalar "$f" storageRuntime.http.apiCallAttemptTimeoutMs)"
  call="$(sc_yaml_scalar "$f" storageRuntime.http.apiCallTimeoutMs)"
  for v in "$deadline" "$min" "$def" "$max" "$store" "$req" "$drain" "$attempt" "$call"; do
    if ! [[ "$v" =~ ^[0-9]{1,6}$ ]]; then
      printf 'a query time limit is not an integer (got %s)\n' "${v:-missing}"
      return
    fi
  done
  for v in "$min" "$def" "$max"; do
    ((v >= 1 && v <= 300000)) || printf 'query timeout %s is outside core range 1..300000\n' "$v"
  done
  ((min <= def && def <= max)) || printf 'minTimeoutMs %s <= defaultTimeoutMs %s <= maxTimeoutMs %s does not hold\n' "$min" "$def" "$max"
  ((def > deadline)) || printf 'defaultTimeoutMs %s must be > synchronousDeadlineMs %s\n' "$def" "$deadline"
  ((min > deadline)) || printf 'minTimeoutMs %s must be > synchronousDeadlineMs %s\n' "$min" "$deadline"
  ((2 * store < max)) || printf '2 * query.timeoutMs %s must be < maxTimeoutMs %s\n' "$store" "$max"
  ((max - 2 * store > deadline)) || printf 'maxTimeoutMs - 2 * query.timeoutMs = %s must be > synchronousDeadlineMs %s\n' "$((max - 2 * store))" "$deadline"
  ((req * 1000 > max)) || printf 'http.maxRequestSeconds * 1000 must be > maxTimeoutMs %s\n' "$max"
  ((drain * 1000 > max)) || printf 'http.drainSeconds * 1000 must be > maxTimeoutMs %s\n' "$max"
  ((attempt <= call)) || printf 'apiCallAttemptTimeoutMs %s must be <= apiCallTimeoutMs %s\n' "$attempt" "$call"
  ((deadline >= RetryFloorMs)) || printf 'synchronousDeadlineMs %s is below the one-retry floor %s ms\n' "$deadline" "$RetryFloorMs"
  ((alb_idle * 1000 > max)) || printf 'ALB idle_timeout %s s must exceed maxTimeoutMs %s\n' "$alb_idle" "$max"
  ((max / 1000 + smoke_margin < alb_idle)) || printf 'smoke query curl max %s s must be < ALB idle_timeout %s s\n' "$((max / 1000 + smoke_margin))" "$alb_idle"
  ((max / 1000 + smoke_margin > def / 1000)) || printf 'smoke query curl max %s s must exceed defaultTimeoutMs %s\n' "$((max / 1000 + smoke_margin))" "$def"
}

echo "== config: query time limits leave room for one synthesis retry (repair 36)"
sc_t_eq "course configuration: every query time-limit relation holds" "" "$(time_errors "$cfg")"
sc_t_eq "course configuration: deadline 21000, min 23000, default 25000, max 45000 (repair 36)" "21000,23000,25000,45000" \
  "$(sc_yaml_scalar "$cfg" operations.synchronousDeadlineMs),$(sc_yaml_scalar "$cfg" servicesRuntime.query.minTimeoutMs),$(sc_yaml_scalar "$cfg" servicesRuntime.query.defaultTimeoutMs),$(sc_yaml_scalar "$cfg" servicesRuntime.query.maxTimeoutMs)"
# shellcheck disable=SC2016 # the pattern is the literal script line, not an expansion
sc_t_eq "smoke test reads constraints.timeoutMs from defaultTimeoutMs (no literal)" "1" \
  "$(grep -c 'timeout_ms="$(sc_yaml_scalar "$cfg" servicesRuntime.query.defaultTimeoutMs)"' "${SC_T_REPO}/scripts/smoke-test.sh")"

echo "== config: the time-limit rules fail on scratch copies (never the repository file)"
# <label>|<sed expression>|<expected violation regex>
time_cases=(
  "deadline 15000 (deploy 4)|s/^  synchronousDeadlineMs: [0-9]*$/  synchronousDeadlineMs: 15000/|below the one-retry floor"
  "minTimeoutMs equal to the deadline|s/^    minTimeoutMs: [0-9]*$/    minTimeoutMs: 21000/|minTimeoutMs 21000 must be > synchronousDeadlineMs"
  "defaultTimeoutMs below minTimeoutMs|s/^    defaultTimeoutMs: [0-9]*$/    defaultTimeoutMs: 22000/|minTimeoutMs 23000 <= defaultTimeoutMs 22000"
  "deadline at the default|s/^  synchronousDeadlineMs: [0-9]*$/  synchronousDeadlineMs: 25000/|defaultTimeoutMs 25000 must be > synchronousDeadlineMs"
  "maxTimeoutMs beyond the ALB idle timeout|s/^    maxTimeoutMs: [0-9]*$/    maxTimeoutMs: 119000/|smoke query curl max 134 s must be < ALB idle_timeout"
)
n=0
for c in "${time_cases[@]}"; do
  n=$((n + 1))
  label="${c%%|*}"
  rest="${c#*|}"
  expr="${rest%%|*}"
  want="${rest#*|}"
  sed "$expr" "$cfg" >"${SC_T_TMP}/time-${n}.yaml"
  if cmp -s "$cfg" "${SC_T_TMP}/time-${n}.yaml"; then
    sc_t_fail "scratch copy '${label}' differs from the repository file"
    continue
  fi
  sc_t_grep "${label} is refused" "$want" <(time_errors "${SC_T_TMP}/time-${n}.yaml")
done

sc_t_done test-config-rag-runtime
