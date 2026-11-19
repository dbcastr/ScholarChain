#!/usr/bin/env bash
# Offline self-tests of scripts/lib/rollback-target.sh, the target-family gate of rollback.sh
# (Phase 14 repair 33, review 35). Owner: infra-engineer. Sources the libraries only; never
# executes the gated rollback.sh (lib/harness.sh), which it only reads.
#
# Review 35: the service-rollback role may pass every service task role (repair 32), so a target
# task definition of another service's family (query-worker to a query-api revision) would run
# that service's code under its task role. rollback.sh must refuse it (exit 62) before any AWS
# call or state machine execution.
#
#   L1 sc_rollback_prefix: the prefix of "<prefix>-cluster", checked against the state machine
#      "<prefix>-service-rollback"; exit 62 for a cluster without the suffix, a state machine of
#      another prefix or name, and a state machine value that is not an ARN.
#   L2 sc_rollback_target_check: the normal case (every service on a revision of its own family)
#      passes silently; exit 62, with a message naming the service, the target and the expected
#      family, for another service's family (the review 35 case), a pipeline family, another
#      stack's family, a longer family with the service's family as prefix, a wildcard family,
#      another account or Region, the short family:revision form, revision 0 or *, and a malformed
#      or empty service name.
#   W  the wiring in rollback.sh, read only: the library is sourced; the gate block is exactly the
#      expected six lines; it runs before the authorization gate (so also for --dry-run), the
#      account check (the first AWS call) and the first start-execution; exit 62 is documented in
#      rollback.sh and common.sh.
#   G  the gate block itself: the test's OWN copy of the six lines (W proves rollback.sh holds the
#      identical text; nothing read from rollback.sh is run) is evaluated in a subshell against
#      pre-deploy-state fixtures: the normal record passes; query-worker -> query-api, a pipeline
#      target, and a cluster/state machine of different prefixes exit 62; no AWS call is made
#      (the stub aws logs every call; the log stays empty).
#
# Runs under sc_t_isolate (stub aws and curl, no AWS credentials). Creates no repository path.
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
sc_t_isolate
sc_t_tmp
SC_NAME="test-rollback-target-lib"
# shellcheck source=scripts/lib/common.sh
source "${SC_T_REPO}/scripts/lib/common.sh"
# shellcheck source=scripts/lib/rollback-target.sh
source "${SC_T_REPO}/scripts/lib/rollback-target.sh"

export STUB_LOG="${SC_T_TMP}/calls.log"
: >"$STUB_LOG"

P="scholarchain-course"
ACCT="111122223333"
REG="us-east-1"
SM="arn:aws:states:${REG}:${ACCT}:stateMachine:${P}-service-rollback"
SERVICES=(query-api jobs-api evidence-api graph-api explain-api query-worker)

# td <family> <revision> [region] [account]: a task definition revision ARN.
td() { printf 'arn:aws:ecs:%s:%s:task-definition/%s:%s' "${3:-$REG}" "${4:-$ACCT}" "$1" "$2"; }

# prefix_of <cluster> <state machine>: runs sc_rollback_prefix in a subshell; sets rc and out.
prefix_of() {
  set +e
  out="$( (sc_rollback_prefix "$1" "$2") 2>&1)"
  rc=$?
  set -e
}

# check <service> <task definition> [region] [account]: runs sc_rollback_target_check in a
# subshell with prefix $P; sets rc and out (stdout and stderr).
check() {
  set +e
  out="$( (sc_rollback_target_check "$P" "$1" "$2" "${3:-$REG}" "${4:-$ACCT}") 2>&1)"
  rc=$?
  set -e
}

# refused <label> <fragment>: the last check exited 62 and its output holds <fragment>.
refused() {
  sc_t_eq "$1: exit 62" 62 "$rc"
  sc_t_grep "$1: the refusal names the reason" "$2" <(printf '%s\n' "$out")
}

echo "L1 sc_rollback_prefix"
prefix_of "${P}-cluster" "$SM"
sc_t_eq "the record's cluster and state machine name one prefix: passes" 0 "$rc"
sc_t_eq "the prefix is the cluster name without -cluster" "$P" "$out"
prefix_of "scholarchain-other-cluster" "$SM"
refused "a state machine of another prefix" 'is not scholarchain-other-service-rollback'
prefix_of "$P" "$SM"
refused "a cluster not named <prefix>-cluster" 'is not named <prefix>-cluster'
prefix_of "${P}-cluster" "arn:aws:states:${REG}:${ACCT}:stateMachine:${P}-pipeline"
refused "the pipeline state machine instead of the service-rollback one" "is not ${P}-service-rollback"
prefix_of "${P}-cluster" "${P}-service-rollback"
refused "a state machine name that is not an ARN" "is not ${P}-service-rollback"

echo "L2 sc_rollback_target_check"
for svc in "${SERVICES[@]}"; do
  check "$svc" "$(td "${P}-${svc}" 7)"
  sc_t_eq "${svc} on a revision of its own family (${P}-${svc}:7): passes" 0 "$rc"
  sc_t_eq "${svc} on its own family: prints nothing" "" "$out"
done
check query-worker "$(td "${P}-query-api" 12)"
refused "query-worker to a query-api revision (the review 35 case)" \
  "^ERROR \[test-rollback-target-lib\] query-worker: target arn:aws:ecs:us-east-1:111122223333:task-definition/${P}-query-api:12 is of family ${P}-query-api, not ${P}-query-worker"
sc_t_grep "the refusal ends with a RESULT FAIL exit=62 line" '^==> \[test-rollback-target-lib\] RESULT FAIL exit=62 ' <(printf '%s\n' "$out")
check query-api "$(td "${P}-query-worker" 3)"
refused "query-api to a query-worker revision" "is of family ${P}-query-worker, not ${P}-query-api"
check query-api "$(td "${P}-pipeline-load" 2)"
refused "a pipeline family" "is of family ${P}-pipeline-load, not ${P}-query-api"
check query-api "$(td "scholarchain-prod-query-api" 4)"
refused "another stack's family" "is of family scholarchain-prod-query-api, not ${P}-query-api"
check query-api "$(td "${P}-query-api-v2" 4)"
refused "a longer family that starts with the service's family" "is of family ${P}-query-api-v2, not ${P}-query-api"
check query-api "arn:aws:ecs:${REG}:${ACCT}:task-definition/${P}-*:4"
refused "a wildcard family" "is not a task definition revision ARN"
check query-api "$(td "${P}-query-api" 7 us-west-2)"
refused "another Region" "is in account ${ACCT}, Region us-west-2, not the record's account ${ACCT}, Region ${REG}"
check query-api "$(td "${P}-query-api" 7 "$REG" 444455556666)"
refused "another account" "is in account 444455556666, Region ${REG}, not the record's account ${ACCT}"
check query-api "${P}-query-api:7"
refused "the short family:revision form" "is not a task definition revision ARN"
check query-api "$(td "${P}-query-api" 0)"
refused "revision 0" "is not a task definition revision ARN"
check query-api "arn:aws:ecs:${REG}:${ACCT}:task-definition/${P}-query-api:*"
refused "revision *" "is not a task definition revision ARN"
check query-api ""
refused "an empty target" "is not a task definition revision ARN"
check 'query-api"' "$(td "${P}-query-api" 7)"
refused "a malformed service name" 'the record names a malformed service'
check "" "$(td "${P}-" 7)"
refused "an empty service name" 'the record names a malformed service'

echo "W rollback.sh wiring (read only; rollback.sh is never executed)"
rb="${SC_T_REPO}/scripts/rollback.sh"
header() { awk '/^set -euo pipefail/ { exit } { print }' "$1"; }
# shellcheck disable=SC2016 # literal shell text of rollback.sh
sc_t_grep "rollback.sh sources scripts/lib/rollback-target.sh" \
  '^source "\$\(dirname "\$\{BASH_SOURCE\[0\]\}"\)/lib/rollback-target\.sh"$' "$rb"
# The gate block, exactly. G below evaluates this text (the test's copy), never rollback.sh's.
# shellcheck disable=SC2016 # literal shell text of rollback.sh
GATE='sc_step "gate: target families"
prefix="$(sc_rollback_prefix "$cluster" "$rollback_sm")" || exit $?
for svc in $(s '"'"'.services | keys[]'"'"'); do
  sc_rollback_target_check "$prefix" "$svc" "$(s ".services[\"${svc}\"]")" "$(s .region)" "$(s .account)"
done
sc_info "every target is a revision of its own service'"'"'s family (${prefix}-<service>)"'
block="$(awk '/^sc_step "gate: target families"$/ { on = 1 } on { print } on && /^sc_info "every target is a revision / { exit }' "$rb")"
sc_t_eq "rollback.sh's gate block is exactly the expected six lines" "$GATE" "$block"
sc_t_eq "rollback.sh has exactly one gate block" 1 "$(grep -c '^sc_step "gate: target families"$' "$rb")"
gate_line="$(grep -n '^sc_step "gate: target families"$' "$rb" | head -n 1 | cut -d: -f1)"
auth_line="$(grep -n '^sc_step "gate: authorization"$' "$rb" | head -n 1 | cut -d: -f1)"
first_aws_line="$(grep -n -E 'sc_aws |sc_caller_account\)' "$rb" | head -n 1 | cut -d: -f1)"
start_line="$(grep -n 'stepfunctions start-execution' "$rb" | head -n 1 | cut -d: -f1)"
first_exit0="$(awk 'NR > 1 && /exit 0/ && !/--help/ { print NR; exit }' "$rb")"
if [[ -n "$gate_line" && -n "$auth_line" && -n "$first_aws_line" && -n "$start_line" && -n "$first_exit0" ]] &&
  ((gate_line < auth_line && gate_line < first_aws_line && gate_line < start_line && gate_line < first_exit0)); then
  sc_t_pass "the gate runs before the authorization gate, the first AWS call, the first start-execution and every exit 0 (lines ${gate_line} < ${auth_line}, ${first_aws_line}, ${start_line}, ${first_exit0})"
else
  sc_t_fail "the gate runs before authorization, AWS calls, start-execution and exit 0 (lines ${gate_line:-?}, ${auth_line:-?}, ${first_aws_line:-?}, ${start_line:-?}, ${first_exit0:-?})"
fi
sc_t_grep "rollback.sh documents exit 62" '^# .*62 rollback target$' <(header "$rb")
sc_t_grep "common.sh documents exit 62" '^#   62 rollback target refused' "${SC_T_REPO}/scripts/lib/common.sh"
sc_t_eq "rollback.sh keeps no inline copy of the family comparison" "" \
  "$(grep -n 'task-definition/' "$rb" | grep -v '^[0-9]*:#' || true)"

echo "G the gate block against pre-deploy-state fixtures (the test's copy of the six lines)"
# record <file> <cluster> <state machine> <services JSON>: a pre-deploy-state-v1 fixture.
record() {
  jq -n --arg c "$2" --arg sm "$3" --argjson svcs "$4" --arg a "$ACCT" --arg r "$REG" \
    '{schemaVersion:"pre-deploy-state-v1", deploymentId:"20261119T000000Z-0000000", account:$a,
      region:$r, cluster:$c, previousImageTag:"", rollbackStateMachineArn:$sm, services:$svcs}' >"$1"
}
own="$(for svc in "${SERVICES[@]}"; do printf '%s\t%s\n' "$svc" "$(td "${P}-${svc}" 7)"; done |
  jq -R -s -c 'split("\n") | map(select(length > 0) | split("\t") | {(.[0]): .[1]}) | add')"
# gate <state file>: evaluates GATE in a subshell as rollback.sh would after its preflight reads;
# sets rc and out.
gate() {
  set +e
  out="$(
    (
      state_file="$1"
      s() { jq -r "$1" "$state_file"; }
      cluster="$(s .cluster)"
      # shellcheck disable=SC2034 # read by the evaluated gate text
      rollback_sm="$(s .rollbackStateMachineArn)"
      eval "$GATE"
    ) 2>&1
  )"
  rc=$?
  set -e
}
f="${SC_T_TMP}/pre-deploy-state.json"
record "$f" "${P}-cluster" "$SM" "$own"
gate "$f"
sc_t_eq "the normal record (every service on its own family): passes" 0 "$rc"
sc_t_grep "the gate prints its step marker" '^==> \[test-rollback-target-lib\] STEP gate: target families$' <(printf '%s\n' "$out")
sc_t_grep "the gate reports the families it accepted" "every target is a revision of its own service's family \\(${P}-<service>\\)" <(printf '%s\n' "$out")

record "$f" "${P}-cluster" "$SM" "$(jq -c --arg t "$(td "${P}-query-api" 12)" '."query-worker" = $t' <<<"$own")"
gate "$f"
refused "a record sending query-worker to a query-api revision" "query-worker: target .* is of family ${P}-query-api, not ${P}-query-worker"
sc_t_nogrep "the refused record never reaches the final info line" "every target is a revision" <(printf '%s\n' "$out")

record "$f" "${P}-cluster" "$SM" "$(jq -c --arg t "$(td "${P}-pipeline-load" 1)" '."jobs-api" = $t' <<<"$own")"
gate "$f"
refused "a record sending jobs-api to a pipeline revision" "jobs-api: target .* is of family ${P}-pipeline-load, not ${P}-jobs-api"

record "$f" "scholarchain-other-cluster" "$SM" "$own"
gate "$f"
refused "a record whose cluster and state machine name different prefixes" 'is not scholarchain-other-service-rollback'

sc_t_eq "no AWS call was made (the stub aws logged nothing)" "" "$(cat "$STUB_LOG")"

sc_t_done "test-rollback-target-lib"
