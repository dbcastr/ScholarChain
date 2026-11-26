#!/usr/bin/env bash
# Offline self-tests of scripts/lib/stateful-gate.sh, deploy.sh gate 6 (Phase 15 work order 66,
# Task B). Owner: infra-engineer. Sources the libraries only; never executes the gated deploy.sh,
# which it only reads (W).
#
# Policy: deleting or replacing a stateful resource is data destruction, which the human architect
# executes, never an agent. deploy.sh must refuse such a plan unless the approval record carries
# stateful_deletions_approved: <exactly that count> AND standard input is an interactive terminal.
# The terminal check refuses ordinary non-interactive callers only (a pty-allocating wrapper would
# pass it); the controls are the human-written exact count and the permission prompt, and by
# procedure the human runs such a plan in their own terminal (review-report-25 finding 1).
#
#   S1 sc_stateful_deletions on synthetic `terraform show -json` plans: an image-only plan (task
#      definitions replaced, services and policies updated) and the graph-reset procedure's first
#      plan (the Neptune cluster updated in place: deletion protection off) list nothing; the
#      second plan (generation 2: cluster, instance and the two Neptune log groups replaced, a
#      state machine and IAM policies updated) lists exactly those four addresses. Pure deletions
#      are listed too, not only replacements (review-report-25 finding 3): a Neptune cluster
#      ["delete"] (for example enable_neptune = false), a DynamoDB table ["create","delete"]
#      (create before destroy) and a deposed object's ["delete"]; a stateless pure delete is not.
#      Mutating the stateful_deletions_or_replacements filter of scripts/lib/plan-summary.jq (line
#      40 then, line 51 since work order 76) to `select(is_replace)` makes the pure-delete
#      cases fail (checked by hand in work order 68, then restored byte-identical).
#   S2 sc_stateful_gate: nothing to approve passes for any caller; the four replacements are
#      refused (exit 21) without the record key, with a count of 3 or 5, with a non-numeric count,
#      with a count that is not a plain decimal 1-9999 (010 against 8 deletions, which octal shell
#      arithmetic would accept; a 20-digit value that 64-bit arithmetic would wrap; 0, +4, " 4",
#      "4 ", 4.0, 04 and others), and with the right count from a non-interactive caller; they
#      pass only with the right count and an interactive caller. A list that is not a JSON array
#      is refused.
#   W  deploy.sh, read only: it sources the library, computes the list from the approved plan's
#      JSON, passes the record's stateful_deletions_approved and whether stdin is a terminal, and
#      runs the gate before the evidence directory, the image push and terraform apply.
#
# Runs under sc_t_isolate (stub aws and curl, no AWS credentials). No AWS call. Creates no
# repository path.
# The regexes below match literal shell text of the scripts under test.
# shellcheck disable=SC2016
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
sc_t_isolate
sc_t_tmp
SC_NAME="test-stateful-gate-lib"
# shellcheck source=scripts/lib/common.sh
source "${SC_T_REPO}/scripts/lib/common.sh"
# shellcheck source=scripts/lib/stateful-gate.sh
source "${SC_T_REPO}/scripts/lib/stateful-gate.sh"

export STUB_LOG="${SC_T_TMP}/calls.log"
: >"$STUB_LOG"

# rc_of <args...>: runs them in a subshell; sets rc and out.
rc_of() {
  set +e
  out="$( ("$@") 2>&1)"
  rc=$?
  set -e
}

# change <address> <type> <actions JSON> [after JSON]: one resource_changes entry.
change() { jq -nc --arg a "$1" --arg t "$2" --argjson act "$3" --argjson after "${4:-{\}}" \
  '{address:$a, type:$t, change:{actions:$act, before:{}, after:$after}}'; }
plan() { jq -sc '{resource_changes: .}'; }

image_only="$({
  change 'aws_ecs_task_definition.service["query-api"]' aws_ecs_task_definition '["delete","create"]'
  change 'aws_ecs_task_definition.pipeline["storage-loader"]' aws_ecs_task_definition '["create","delete"]'
  change 'aws_ecs_service.service["query-api"]' aws_ecs_service '["update"]'
  change 'aws_sfn_state_machine.pipeline' aws_sfn_state_machine '["update"]'
  change 'aws_iam_role_policy.pipeline_states' aws_iam_role_policy '["update"]'
  change 'aws_neptune_cluster.graph[0]' aws_neptune_cluster '["no-op"]'
} | plan)"
unlock="$({
  change 'aws_neptune_cluster.graph[0]' aws_neptune_cluster '["update"]' '{"deletion_protection":false}'
} | plan)"
generation2="$({
  change 'aws_neptune_cluster.graph[0]' aws_neptune_cluster '["delete","create"]'
  change 'aws_neptune_cluster_instance.graph[0]' aws_neptune_cluster_instance '["delete","create"]'
  change 'aws_cloudwatch_log_group.neptune["audit"]' aws_cloudwatch_log_group '["delete","create"]'
  change 'aws_cloudwatch_log_group.neptune["slowquery"]' aws_cloudwatch_log_group '["delete","create"]'
  change 'aws_sfn_state_machine.pipeline' aws_sfn_state_machine '["update"]'
  change 'aws_iam_role_policy.pipeline_operator' aws_iam_role_policy '["update"]'
  change 'aws_s3_object.pipeline_env' aws_s3_object '["update"]'
} | plan)"

echo "S1 sc_stateful_deletions"
sc_t_eq "an image-only plan lists no stateful deletion" "[]" "$(sc_stateful_deletions "$image_only")"
sc_t_eq "the procedure's first plan (protection off, in place) lists none" "[]" "$(sc_stateful_deletions "$unlock")"
g2="$(sc_stateful_deletions "$generation2")"
sc_t_eq "the procedure's second plan lists the cluster, the instance and both log groups" \
  '["aws_neptune_cluster.graph[0]","aws_neptune_cluster_instance.graph[0]","aws_cloudwatch_log_group.neptune[\"audit\"]","aws_cloudwatch_log_group.neptune[\"slowquery\"]"]' "$g2"
# Pure deletions (review-report-25 finding 3). A deposed object is a separate resource_changes
# entry with the same address, a "deposed" key and the action ["delete"].
neptune_off="$({
  change 'aws_neptune_cluster.graph[0]' aws_neptune_cluster '["delete"]'
  change 'aws_ecs_task_definition.service["query-api"]' aws_ecs_task_definition '["delete"]'
  change 'aws_sfn_state_machine.pipeline' aws_sfn_state_machine '["update"]'
} | plan)"
sc_t_eq 'a Neptune cluster ["delete"] is listed (a stateless pure delete is not)' \
  '["aws_neptune_cluster.graph[0]"]' "$(sc_stateful_deletions "$neptune_off")"
table_cbd="$({
  change 'aws_dynamodb_table.run_ledger' aws_dynamodb_table '["create","delete"]'
  change 'aws_iam_role_policy.pipeline_states' aws_iam_role_policy '["update"]'
} | plan)"
sc_t_eq 'a DynamoDB table ["create","delete"] (create before destroy) is listed' \
  '["aws_dynamodb_table.run_ledger"]' "$(sc_stateful_deletions "$table_cbd")"
deposed="$({
  change 'aws_neptune_cluster_instance.graph[0]' aws_neptune_cluster_instance '["no-op"]'
  jq -nc '{address:"aws_neptune_cluster_instance.graph[0]", type:"aws_neptune_cluster_instance",
    deposed:"00000001", change:{actions:["delete"], before:{}, after:null}}'
} | plan)"
sc_t_eq 'a deposed stateful object'"'"'s ["delete"] is listed' \
  '["aws_neptune_cluster_instance.graph[0]"]' "$(sc_stateful_deletions "$deposed")"

echo "S2 sc_stateful_gate"
for who in true false; do
  rc_of sc_stateful_gate "[]" "" "$who"
  sc_t_eq "no stateful deletion, interactive=${who}: passes" 0 "$rc"
done
rc_of sc_stateful_gate "$g2" "" false
sc_t_eq "four replacements, no record key, non-interactive caller: exit 21" 21 "$rc"
sc_t_grep "the refusal says the human executes it and names the record key" "carries 'stateful_deletions_approved: 4'" <(printf '%s\n' "$out")
sc_t_grep "the refusal lists each address" '^    stateful deletion or replacement: aws_neptune_cluster.graph\[0\]$' <(printf '%s\n' "$out")
rc_of sc_stateful_gate "$g2" "" true
sc_t_eq "four replacements, no record key, interactive caller: exit 21" 21 "$rc"
for n in 3 5; do
  rc_of sc_stateful_gate "$g2" "$n" true
  sc_t_eq "four replacements, record approves ${n}: exit 21" 21 "$rc"
done
rc_of sc_stateful_gate "$g2" "four" true
sc_t_eq "a non-numeric count: exit 21" 21 "$rc"
# A plain decimal 1-9999 only, compared as a string (review-report-25 finding 4).
eight="$(jq -nc '[range(8) | "aws_dynamodb_table.t\(.)"]')"
rc_of sc_stateful_gate "$eight" 8 true
sc_t_eq "eight deletions, record approves 8, interactive: passes" 0 "$rc"
rc_of sc_stateful_gate "$eight" "010" true
sc_t_eq "eight deletions, record approves 010 (octal 8 in shell arithmetic): exit 21" 21 "$rc"
sc_t_grep "that refusal names the plain decimal requirement" 'must be a plain decimal count from 1 to 9999' <(printf '%s\n' "$out")
for bad in "18446744073709551620" "0" "+4" " 4" "4 " "4.0" "04" "10000" "-4" "4e0" "0x4"; do
  rc_of sc_stateful_gate "$g2" "$bad" true
  sc_t_eq "four replacements, record approves '${bad}': exit 21" 21 "$rc"
done
rc_of sc_stateful_gate "$g2" 4 false
sc_t_eq "the right count from a non-interactive caller: exit 21" 21 "$rc"
sc_t_grep "that refusal names the terminal requirement" 'not an interactive terminal' <(printf '%s\n' "$out")
rc_of sc_stateful_gate "$g2" 4 true
sc_t_eq "the right count from an interactive caller: passes" 0 "$rc"
rc_of sc_stateful_gate "not json" 4 true
sc_t_eq "a list that is not a JSON array: exit 21" 21 "$rc"
rc_of sc_stateful_gate '{"a":1}' 4 true
sc_t_eq "a JSON object instead of an array: exit 21" 21 "$rc"

echo "W deploy.sh wiring (read only; deploy.sh is never executed)"
dp="${SC_T_REPO}/scripts/deploy.sh"
# shellcheck disable=SC2016 # literal shell text of deploy.sh
sc_t_grep "deploy.sh sources scripts/lib/stateful-gate.sh" \
  '^source "\$\(dirname "\$\{BASH_SOURCE\[0\]\}"\)/lib/stateful-gate\.sh"$' "$dp"
line() { grep -nE -m1 -- "$1" "$dp" | cut -d: -f1 || true; }
l_list="$(line '^stateful_deletions="\$\(sc_stateful_deletions "\$plan_json"\)"')"
l_tty="$(line '^\[\[ -t 0 \]\] && stdin_interactive=true$')"
l_gate="$(line '^sc_stateful_gate "\$stateful_deletions" "\$\(sc_record_field "\$approval" stateful_deletions_approved\)" "\$stdin_interactive"$')"
l_evidence="$(line '^mkdir -p "\$evidence"$')"
l_push="$(line '^  push_image "\$ecr_url"$')"
l_apply="$(line 'sc_tf apply -input=false -no-color "\$plan_file"')"
for v in l_list l_tty l_gate l_evidence l_push l_apply; do
  sc_t_eq "deploy.sh has the ${v#l_} line" "yes" "$([[ -n "${!v}" && "${!v}" -gt 0 ]] && echo yes || echo no)"
done
sc_t_eq "the gate runs after the list and the terminal check" "yes" \
  "$([[ "${l_list:-0}" -lt "${l_gate:-0}" && "${l_tty:-0}" -lt "${l_gate:-0}" ]] && echo yes || echo no)"
sc_t_eq "the gate runs before the evidence directory, the image push and terraform apply" "yes" \
  "$([[ "${l_gate:-0}" -lt "${l_evidence:-0}" && "${l_gate:-0}" -lt "${l_push:-0}" && "${l_gate:-0}" -lt "${l_apply:-0}" ]] && echo yes || echo no)"

sc_t_eq "no AWS call was made" "" "$(cat "$STUB_LOG")"
sc_t_done "test-stateful-gate-lib"
