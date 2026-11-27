#!/usr/bin/env bash
# Offline self-tests of scripts/lib/x2-gate.sh, the X2 gate of the cleanup script's --execute
# mode (Phase 15 work order 128). Owner: infra-engineer. Sources the libraries only; never
# executes the gated cleanup script, which it only reads (grep) to check the wiring (W).
#
# Policy: the cleanup-mode plan (X2) may only lift protections. Every change whose actions contain
# "delete" is refused (exit 80 in the script, nothing applied), except a replacement of a managed
# aws_ecs_task_definition (ECS normalization drift: AWS-returned defaults absent from the
# configuration force a replacement of an unchanged task definition; it holds no data).
#
#   G1 sc_x2_classify and sc_x2_select on synthetic `terraform show -json` plans:
#      - the observed cleanup plan of 2026-11-27 (nine task definitions ["delete","create"],
#        services, tables, buckets, the Neptune cluster and IAM policies updated in place)
#        refuses nothing and tolerates the nine, in plan order;
#      - a task definition ["create","delete"] (create before destroy) is tolerated;
#      - a task definition ["delete"] (delete-only) is refused;
#      - a deposed task definition object's ["delete"] is refused;
#      - a data-source entry (mode "data") of the task definition type is refused (not managed);
#      - a replacement of an aws_neptune_cluster, an aws_s3_bucket and an aws_dynamodb_table is
#        refused, as are a delete-only of each;
#      - a mix (the nine tolerated replacements plus one Neptune cluster replacement) refuses the
#        cluster and still lists the nine as tolerated;
#      - creates, updates, no-ops and reads produce no line; a plan without resource_changes
#        refuses nothing;
#      - a task definition delete/create whose mode is missing or null is refused (only mode
#        "managed" is tolerated; review of work order 128, finding 1);
#      - input that is not a plan fails, so the script stops with exit 30 instead of passing an
#        unread plan: empty stdin (no bytes, or whitespace only), not JSON, an array, a string,
#        an object without a string format_version ({}, a bucket delete without it, a number, a
#        null), resource_changes not an array, and two JSON values (finding 2);
#      - sc_x2_select refuses an unknown kind.
#   W  the cleanup script's wiring, read only: it sources the library; the X2 gate classifies the
#      plan with sc_x2_classify, takes the refusal list with sc_x2_select refuse into x2_deletes and
#      the tolerated list with sc_x2_select tolerate; the tolerated list is printed and written
#      through the CIDR filter; a non-empty refusal list still exits 80 before the X2 apply; the
#      old inline jq gate is gone; the header documents the exception.
#
# Runs under sc_t_isolate (stub aws and curl, no AWS credentials). No AWS call. Creates no
# repository path.
# The regexes below match literal shell text of the script under test.
# shellcheck disable=SC2016
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
sc_t_isolate
sc_t_tmp
SC_NAME="test-x2-gate-lib"
# shellcheck source=scripts/lib/common.sh
source "${SC_T_REPO}/scripts/lib/common.sh"
# shellcheck source=scripts/lib/x2-gate.sh
source "${SC_T_REPO}/scripts/lib/x2-gate.sh"

export STUB_LOG="${SC_T_TMP}/calls.log"
: >"$STUB_LOG"

# rc_of <args...>: runs them in a subshell; sets rc and out (stdout and stderr).
rc_of() {
  set +e
  out="$( ("$@") 2>&1)"
  rc=$?
  set -e
}
# classify <plan JSON>: sc_x2_classify on it; sets rc and cls (stdout only).
classify() {
  set +e
  cls="$(sc_x2_classify <<<"$1" 2>/dev/null)"
  rc=$?
  set -e
}

# change <address> <type> <actions JSON> [mode]: one resource_changes entry.
change() { jq -nc --arg a "$1" --arg t "$2" --argjson act "$3" --arg m "${4:-managed}" \
  '{address:$a, mode:$m, type:$t, change:{actions:$act, before:{}, after:{}}}'; }
plan() { jq -sc '{format_version:"1.2", resource_changes: .}'; }

td_families=('pipeline["embed-enqueue"]' 'pipeline["embed-work"]' 'pipeline["storage-loader"]'
  'service["evidence-api"]' 'service["explain-api"]' 'service["graph-api"]' 'service["jobs-api"]'
  'service["query-api"]' 'service["query-worker"]')
td_replaces() {
  local f
  for f in "${td_families[@]}"; do
    change "aws_ecs_task_definition.${f}" aws_ecs_task_definition '["delete","create"]'
  done
}
expected_tolerated="$(for f in "${td_families[@]}"; do printf 'aws_ecs_task_definition.%s delete/create\n' "$f"; done)"

observed="$({
  change 'aws_dynamodb_table.this["run-ledger"]' aws_dynamodb_table '["update"]'
  change 'aws_ecr_repository.services' aws_ecr_repository '["update"]'
  change 'aws_ecs_service.scaled["query-api"]' aws_ecs_service '["update"]'
  change 'aws_ecs_service.service["query-worker"]' aws_ecs_service '["update"]'
  td_replaces
  change 'aws_iam_role_policy.ecs_execution' aws_iam_role_policy '["update"]'
  change 'aws_neptune_cluster.graph[0]' aws_neptune_cluster '["update"]'
  change 'aws_s3_bucket.data["raw"]' aws_s3_bucket '["update"]'
  change 'aws_lb.api[0]' aws_lb '["update"]'
  change 'aws_cloudwatch_log_group.ecs["query-api"]' aws_cloudwatch_log_group '["no-op"]'
  change 'data.aws_iam_policy_document.ecs_execution' aws_iam_policy_document '["read"]' data
  change 'aws_s3_object.marker' aws_s3_object '["create"]'
} | plan)"

echo "G1 sc_x2_classify and sc_x2_select"
classify "$observed"
sc_t_eq "the observed cleanup plan is read" 0 "$rc"
sc_t_eq "the observed cleanup plan refuses nothing" "" "$(sc_x2_select refuse "$cls")"
sc_t_eq "the observed cleanup plan tolerates the nine task definition replacements, in plan order" \
  "$expected_tolerated" "$(sc_x2_select tolerate "$cls")"
sc_t_eq "creates, updates, no-ops and reads produce no line (nine lines in all)" 9 "$(grep -c . <<<"$cls")"

classify "$({ change 'aws_ecs_task_definition.service["query-api"]' aws_ecs_task_definition '["create","delete"]'; } | plan)"
sc_t_eq 'a task definition ["create","delete"] is tolerated' \
  'aws_ecs_task_definition.service["query-api"] create/delete' "$(sc_x2_select tolerate "$cls")"
sc_t_eq 'a task definition ["create","delete"] refuses nothing' "" "$(sc_x2_select refuse "$cls")"

classify "$({ change 'aws_ecs_task_definition.service["query-api"]' aws_ecs_task_definition '["delete"]'; } | plan)"
sc_t_eq 'a task definition ["delete"] (delete-only) is refused' \
  'aws_ecs_task_definition.service["query-api"] delete' "$(sc_x2_select refuse "$cls")"
sc_t_eq 'a task definition ["delete"] is not tolerated' "" "$(sc_x2_select tolerate "$cls")"

classify "$(jq -nc '{format_version:"1.2", resource_changes:[{address:"aws_ecs_task_definition.service[\"graph-api\"]", mode:"managed",
  type:"aws_ecs_task_definition", deposed:"00000001", change:{actions:["delete"], before:{}, after:null}}]}')"
sc_t_eq 'a deposed task definition object'"'"'s ["delete"] is refused' \
  'aws_ecs_task_definition.service["graph-api"] delete' "$(sc_x2_select refuse "$cls")"
classify "$(jq -nc '{format_version:"1.2", resource_changes:[{address:"aws_ecs_task_definition.service[\"graph-api\"]", mode:"managed",
  type:"aws_ecs_task_definition", deposed:"00000001", change:{actions:["delete","create"], before:{}, after:{}}}]}')"
sc_t_eq 'a deposed object is never tolerated, whatever its actions' "" "$(sc_x2_select tolerate "$cls")"

# Mode must be exactly "managed" (review of work order 128, finding 1): missing or null is refused.
classify "$(jq -nc '{format_version:"1.2", resource_changes:[{address:"aws_ecs_task_definition.service[\"jobs-api\"]",
  type:"aws_ecs_task_definition", change:{actions:["delete","create"], before:{}, after:{}}}]}')"
sc_t_eq "a task definition delete/create with no mode is refused" \
  'aws_ecs_task_definition.service["jobs-api"] delete/create' "$(sc_x2_select refuse "$cls")"
sc_t_eq "a task definition delete/create with no mode is not tolerated" "" "$(sc_x2_select tolerate "$cls")"
classify "$(jq -nc '{format_version:"1.2", resource_changes:[{address:"aws_ecs_task_definition.service[\"jobs-api\"]", mode:null,
  type:"aws_ecs_task_definition", change:{actions:["delete","create"], before:{}, after:{}}}]}')"
sc_t_eq "a task definition delete/create with a null mode is refused" \
  'aws_ecs_task_definition.service["jobs-api"] delete/create' "$(sc_x2_select refuse "$cls")"
sc_t_eq "a task definition delete/create with a null mode is not tolerated" "" "$(sc_x2_select tolerate "$cls")"

classify "$({ change 'data.aws_ecs_task_definition.x' aws_ecs_task_definition '["delete","create"]' data; } | plan)"
sc_t_eq "an entry of the task definition type that is not managed is refused" \
  'data.aws_ecs_task_definition.x delete/create' "$(sc_x2_select refuse "$cls")"

for t in aws_neptune_cluster aws_s3_bucket aws_dynamodb_table aws_s3vectors_index aws_kms_key; do
  for a in '["delete","create"]' '["create","delete"]' '["delete"]'; do
    classify "$({ change "${t}.x" "$t" "$a"; } | plan)"
    sc_t_eq "${t} ${a} is refused" "${t}.x $(jq -r 'join("/")' <<<"$a")" "$(sc_x2_select refuse "$cls")"
    sc_t_eq "${t} ${a} is not tolerated" "" "$(sc_x2_select tolerate "$cls")"
  done
done

mix="$({
  td_replaces
  change 'aws_neptune_cluster.graph[0]' aws_neptune_cluster '["delete","create"]'
  change 'aws_ecs_service.service["query-worker"]' aws_ecs_service '["update"]'
} | plan)"
classify "$mix"
sc_t_eq "a mix refuses the Neptune cluster replacement" 'aws_neptune_cluster.graph[0] delete/create' "$(sc_x2_select refuse "$cls")"
sc_t_eq "a mix still lists the nine tolerated task definition replacements" "$expected_tolerated" "$(sc_x2_select tolerate "$cls")"
mix2="$({
  change 'aws_s3_bucket.data["raw"]' aws_s3_bucket '["delete"]'
  change 'aws_ecs_task_definition.pipeline["embed-work"]' aws_ecs_task_definition '["delete"]'
  change 'aws_ecs_task_definition.pipeline["storage-loader"]' aws_ecs_task_definition '["create","delete"]'
} | plan)"
classify "$mix2"
sc_t_eq "a second mix refuses the bucket delete and the task definition delete-only, in plan order" \
  "$(printf '%s\n' 'aws_s3_bucket.data["raw"] delete' 'aws_ecs_task_definition.pipeline["embed-work"] delete')" \
  "$(sc_x2_select refuse "$cls")"

classify '{"format_version":"1.2"}'
sc_t_eq "a plan without resource_changes is read" 0 "$rc"
sc_t_eq "a plan without resource_changes refuses nothing" "" "$(sc_x2_select refuse "$cls")"
classify "$({ change 'aws_s3_object.marker' aws_s3_object '["create"]'; change 'aws_lb.api[0]' aws_lb '["update"]'; } | plan)"
sc_t_eq "a plan of creates and updates only produces no line" "" "$cls"

# Empty input and a missing format_version fail too (review of work order 128, finding 2): an
# empty `terraform show` output must never pass as "nothing to refuse".
delete_no_fv='{"resource_changes":[{"address":"aws_s3_bucket.data[\"raw\"]","mode":"managed","type":"aws_s3_bucket","change":{"actions":["delete"]}}]}'
for bad in '' ' ' 'not json' '[1,2]' '"plan"' '{}' '{"resource_changes":[]}' "$delete_no_fv" \
  '{"format_version":1.2,"resource_changes":[]}' '{"format_version":null}' \
  '{"format_version":"1.2","resource_changes":{"a":1}}' '{"format_version":"1.2","resource_changes":"x"}' \
  '{"format_version":"1.2"} {"format_version":"1.2"}'; do
  classify "$bad"
  sc_t_eq "input '${bad}' fails (the script then exits 30)" "nonzero" "$([[ "$rc" -ne 0 ]] && echo nonzero || echo zero)"
done
set +e
cls="$(sc_x2_classify </dev/null 2>/dev/null)"
rc=$?
set -e
sc_t_eq "a truly empty stdin (no bytes) fails" "nonzero" "$([[ "$rc" -ne 0 ]] && echo nonzero || echo zero)"
sc_t_eq "a truly empty stdin prints no line" "" "$cls"
rc_of sc_x2_select delete "refuse a b"
sc_t_eq "sc_x2_select refuses an unknown kind (exit 2)" 2 "$rc"
sc_t_grep "that refusal names the unknown kind" "unknown kind 'delete'" <(printf '%s\n' "$out")

echo "W the cleanup script's X2 wiring (read only; never executed)"
cs="${SC_T_REPO}/scripts/cleanup.sh"
sc_t_grep "it sources scripts/lib/x2-gate.sh" '^source "\$\(dirname "\$\{BASH_SOURCE\[0\]\}"\)/lib/x2-gate\.sh"$' "$cs"
line() { grep -nE -m1 -- "$1" "$cs" | cut -d: -f1 || true; }
l_plan="$(line '^sc_tf plan -input=false -no-color "\$\{var_args\[@\]\}" -var cleanup_mode=true -out="\$evidence/cleanup-mode\.tfplan"')"
l_class="$(line '^x2_changes="\$\(sc_tf show -json "\$evidence/cleanup-mode\.tfplan" \| sc_x2_classify\)" \|\|$')"
l_class_die="$(line '^  sc_die 30 "could not read the cleanup-mode plan"$')"
l_tol="$(line '^x2_tolerated="\$\(sc_x2_select tolerate "\$x2_changes"\)"$')"
l_ref="$(line '^x2_deletes="\$\(sc_x2_select refuse "\$x2_changes"\)"$')"
l_tol_print="$(line '^  printf .%s\\n. "\$x2_tolerated" \| sc_redact_ingress \| tee "\$evidence/cleanup-mode-tolerated\.txt"')"
l_if="$(line '^if \[\[ -n "\$x2_deletes" \]\]; then$')"
l_ref_print="$(line '^  printf .%s\\n. "\$x2_deletes" \| sc_redact_ingress \| tee "\$evidence/cleanup-mode-refused\.txt" >&2$')"
l_die80="$(line '^  sc_die 80 "the cleanup-mode plan would delete or replace the resources above')"
l_apply="$(line '^sc_tf apply -input=false -no-color "\$evidence/cleanup-mode\.tfplan"')"
for v in l_plan l_class l_class_die l_tol l_ref l_tol_print l_if l_ref_print l_die80 l_apply; do
  sc_t_eq "the script has the ${v#l_} line" "yes" "$([[ -n "${!v}" && "${!v}" -gt 0 ]] && echo yes || echo no)"
done
sc_t_eq "plan, classify (exit 30 on failure), select, print, refuse (exit 80) and apply are in that order" "yes" \
  "$([[ "${l_plan:-0}" -lt "${l_class:-0}" && "${l_class:-0}" -lt "${l_class_die:-0}" &&
    "${l_class_die:-0}" -lt "${l_tol:-0}" && "${l_tol:-0}" -lt "${l_ref:-0}" &&
    "${l_ref:-0}" -lt "${l_tol_print:-0}" && "${l_tol_print:-0}" -lt "${l_if:-0}" &&
    "${l_if:-0}" -lt "${l_ref_print:-0}" && "${l_ref_print:-0}" -lt "${l_die80:-0}" &&
    "${l_die80:-0}" -lt "${l_apply:-0}" ]] && echo yes || echo no)"
sc_t_eq "the refusal block is the line after the if (nothing else decides the refusal)" "yes" \
  "$([[ $((l_if + 1)) -eq "${l_ref_print:-0}" && $((l_if + 2)) -eq "${l_die80:-0}" ]] && echo yes || echo no)"
sc_t_nogrep "the old inline jq gate is gone" "select(.change.actions | index(\"delete\"))" "$cs"
sc_t_grep "the header documents the task definition exception" '^#      a replacement of an aws_ecs_task_definition\. ECS returns defaults that the configuration$' "$cs"
sc_t_grep "the header names ECS normalization drift" '\(ECS normalization drift\)' "$cs"
sc_t_grep "the header still documents the dry-run grammar" '^#   scripts/cleanup\.sh --env course --dry-run$' "$cs"

sc_t_eq "no AWS call was made" "" "$(cat "$STUB_LOG")"
sc_t_done "test-x2-gate-lib"
