#!/usr/bin/env bash
# Offline self-tests of scripts/lib/neptune-load-only.sh, the Neptune load-only (diagnostics) mode
# of the bounded-pipeline script (Phase 15 work order 66, Task A). Owner: infra-engineer. Sources
# the libraries only; never executes the gated bounded-pipeline script, which it only reads (W).
#
#   L1 values: sc_nlo_graph_run_id_ok (run-<64 hex> only), sc_nlo_run_dir (the canonical Spark run
#      directory), sc_nlo_execution_name (neptune-load-only-<sha12>-<run id>, at most 80
#      characters), sc_nlo_input_json (exactly {mode, graphRunId}: no codeVersion and no
#      neptuneLoad, so an older state machine refuses it), sc_nlo_manifest_relpath_ok.
#   L2 sc_nlo_check_outputs on synthetic outputs: the announced mode passes; a missing output is
#      exit 11; supported false, another schema, mode, cluster key or lock artifact, and a missing
#      timeout are exit 21.
#   L3 sc_nlo_check_source_manifest on the COMMITTED p15-10k-06 run manifest
#      (reports/deployments/pipeline-runs/20261125T191648Z-a25f84bf522e-p15-10k-06/run-manifest.json)
#      for graph run run-cdd1c95b..., which passes and prints its run ID, and on copies of it, each
#      with one defect (no Neptune opt-in, another cluster, another Spark run, another run
#      directory, another schema, a local run), each exit 21.
#   L4 sc_nlo_lock_verdict: held (exactly the run), free (no item), other:<run>, invalid.
#   L5 sc_nlo_default_wait_minutes: course values (4800 s state timeout, 180 s retry waits) give 88.
#   L6 sc_nlo_outcome and sc_nlo_result on synthetic DescribeExecution answers: exit 6 recorded
#      (both key casings, and the TaskFailed path) is exit 0 with the expected-outcome message;
#      LOAD_COMPLETED is exit 0; a recorded 6 with task exit 5, an unreadable output, FAILED (with
#      the error name) and garbage are exit 70; RUNNING is 71. sc_nlo_log_stream names
#      pipeline/storage-loader/<task id>.
#   W  the wiring in the bounded-pipeline script, read only: it sources the library, parses
#      --neptune-load-only, requires the load-only record keys and refuses pipeline_run_approved in
#      them (and neptune_load_only_approved in a pipeline record), and in the load-only branch
#      calls the checks, the inverse lock gate before start-execution, and exits before the job
#      jar gate.
#
# Runs under sc_t_isolate (stub aws and curl, no AWS credentials). No AWS call: the stub logs every
# call and the log must stay empty. Creates no repository path.
# The regexes below match literal shell text of the scripts under test.
# shellcheck disable=SC2016
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
sc_t_isolate
sc_t_tmp
SC_NAME="test-neptune-load-only-lib"
# shellcheck source=scripts/lib/common.sh
source "${SC_T_REPO}/scripts/lib/common.sh"
# shellcheck source=scripts/lib/neptune-load-only.sh
source "${SC_T_REPO}/scripts/lib/neptune-load-only.sh"

export STUB_LOG="${SC_T_TMP}/calls.log"
: >"$STUB_LOG"

GID="run-cdd1c95b655543b07a423fb6f343f1144019e0a9b67a73a13ce31817b072ff4e"
OTHER="run-0000000000000000000000000000000000000000000000000000000000000000"
BUCKET="scholarchain-course-graph-577638354140"
KEY="scholarchain-course-graph"
SRC="${SC_T_REPO}/reports/deployments/pipeline-runs/20261125T191648Z-a25f84bf522e-p15-10k-06/run-manifest.json"

# call <function> <args...>: runs it in a subshell; sets rc and out (stdout and stderr).
call() {
  set +e
  out="$( ("$@") 2>&1)"
  rc=$?
  set -e
}
# refused <label> <code> <fragment>
refused() {
  sc_t_eq "$1: exit $2" "$2" "$rc"
  sc_t_grep "$1: the refusal names the reason" "$3" <(printf '%s\n' "$out")
}

echo "L1 values"
call sc_nlo_graph_run_id_ok "$GID"
sc_t_eq "a run-<64 hex> graph run ID is accepted" 0 "$rc"
for bad in "run-CDD1" "run-${GID#run-}0" "${GID#run-}" "run-${GID#run-}/x" "" "run-*"; do
  call sc_nlo_graph_run_id_ok "$bad"
  sc_t_eq "graph run ID '${bad}' is refused" 1 "$rc"
done
sc_t_eq "the run directory is the canonical Spark one" \
  "s3://${BUCKET}/graph/spark-graph-analytics/run=${GID}/" "$(sc_nlo_run_dir "$BUCKET" "$GID")"
name="$(sc_nlo_execution_name "dfeca3d4fa525d1c4b4fef96619b3910b5eecdf8" "p15-10k-06-diag-0123456789012345678901")"
sc_t_eq "the execution name is neptune-load-only-<sha12>-<run id>" "neptune-load-only-dfeca3d4fa52-p15-10k-06-diag-0123456789012345678901" "$name"
long="$(sc_nlo_execution_name "dfeca3d4fa525d1c4b4fef96619b3910b5eecdf8" "a234567890123456789012345678901234567890")"
sc_t_eq "a 40-character run id keeps the execution name within 80 characters" "yes" "$([[ ${#long} -le 80 ]] && echo yes || echo no)"
sc_t_eq "the input is exactly {mode, graphRunId}" \
  "{\"mode\":\"neptune-load-only\",\"graphRunId\":\"${GID}\"}" "$(sc_nlo_input_json "$GID")"
sc_t_eq "the input has no codeVersion and no neptuneLoad" "false" \
  "$(sc_nlo_input_json "$GID" | jq 'has("codeVersion") or has("neptuneLoad")')"
call sc_nlo_manifest_relpath_ok "reports/deployments/pipeline-runs/20261125T191648Z-a25f84bf522e-p15-10k-06/run-manifest.json"
sc_t_eq "a pipeline run manifest path is accepted" 0 "$rc"
for bad in "reports/deployments/pipeline-runs/../x/run-manifest.json" "reports/deployments/x/run-manifest.json" \
  "reports/deployments/pipeline-runs/a/b/run-manifest.json" "reports/deployments/pipeline-runs/a/manifest.json" \
  "/reports/deployments/pipeline-runs/a/run-manifest.json" ""; do
  call sc_nlo_manifest_relpath_ok "$bad"
  sc_t_eq "manifest path '${bad}' is refused" 1 "$rc"
done

echo "L2 sc_nlo_check_outputs"
good="${SC_T_TMP}/outputs-good.json"
jq -n --arg k "$KEY" '{neptune_load_only:{value:{supported:true, schema:"neptune-load-only-v1", mode:"neptune-load-only",
  cluster_key:$k, lock_artifact:("neptune-graph/" + $k), cluster_generation:1,
  log_group:"/scholarchain/course/ecs/pipeline-storage-loader", log_stream_prefix:"pipeline/storage-loader/",
  state_timeout_seconds:4800, start_retry_wait_seconds:180}}}' >"$good"
call sc_nlo_check_outputs "$good" "$KEY"
sc_t_eq "outputs announcing the mode for this cluster pass" 0 "$rc"
# variant <name> <jq filter>: a copy of the good outputs with one change.
variant() { jq "$2" "$good" >"${SC_T_TMP}/outputs-$1.json"; printf '%s' "${SC_T_TMP}/outputs-$1.json"; }
call sc_nlo_check_outputs "$(variant missing 'del(.neptune_load_only)')" "$KEY"
refused "outputs of a deployment before work order 66" 11 'predates the Neptune load-only mode'
call sc_nlo_check_outputs "$(variant unsupported '.neptune_load_only.value.supported = false')" "$KEY"
refused "supported false" 21 'does not support the Neptune load-only mode'
call sc_nlo_check_outputs "$(variant schema '.neptune_load_only.value.schema = "neptune-load-only-v2"')" "$KEY"
refused "another schema" 21 'schema is not neptune-load-only-v1'
call sc_nlo_check_outputs "$(variant mode '.neptune_load_only.value.mode = "x"')" "$KEY"
refused "another mode name" 21 'mode name is not neptune-load-only'
call sc_nlo_check_outputs "$good" "scholarchain-course-graph-g2"
refused "a cluster key that differs from the writer endpoint's" 21 'cluster_key differs'
call sc_nlo_check_outputs "$(variant lock '.neptune_load_only.value.lock_artifact = "neptune-graph/other"')" "$KEY"
refused "another lock artifact" 21 'lock_artifact is not neptune-graph/scholarchain-course-graph'
call sc_nlo_check_outputs "$(variant timeout 'del(.neptune_load_only.value.state_timeout_seconds)')" "$KEY"
refused "no state timeout" 21 'lacks its state timeout'

echo "L3 sc_nlo_check_source_manifest (the committed p15-10k-06 run manifest)"
if [[ -f "$SRC" ]]; then
  call sc_nlo_check_source_manifest "$SRC" "$GID" "$BUCKET" "$KEY"
  sc_t_eq "the p15-10k-06 manifest is the source of graph run run-cdd1c95b...: passes" 0 "$rc"
  sc_t_eq "it prints the source run ID" "p15-10k-06" "$(jq -r .runId <<<"$out" 2>/dev/null || true)"
  sc_t_eq "it prints the source execution status" "FAILED" "$(jq -r .status <<<"$out" 2>/dev/null || true)"
else
  sc_t_fail "the committed p15-10k-06 run manifest is missing: ${SRC#"$SC_T_REPO"/}"
fi
# src_variant <name> <jq filter>: a copy of the committed manifest with one defect.
src_variant() { jq "$2" "$SRC" >"${SC_T_TMP}/src-$1.json"; printf '%s' "${SC_T_TMP}/src-$1.json"; }
call sc_nlo_check_source_manifest "$(src_variant noopt '.neptuneLoad = false')" "$GID" "$BUCKET" "$KEY"
refused "a source run without the Neptune opt-in" 21 'did not opt in to the Neptune load'
call sc_nlo_check_source_manifest "$SRC" "$GID" "$BUCKET" "scholarchain-course-graph-g2"
refused "a source run checked against another cluster (after a replacement)" 21 'names another cluster than scholarchain-course-graph-g2'
call sc_nlo_check_source_manifest "$SRC" "$OTHER" "$BUCKET" "$KEY"
refused "another graph run ID" 21 "Spark run ID is not ${OTHER}"
call sc_nlo_check_source_manifest "$(src_variant dir '.outputLocations.stages.spark = "s3://x/graph/spark-graph-analytics/run=y/"')" "$GID" "$BUCKET" "$KEY"
refused "another Spark run directory" 21 'Spark run directory is not s3://scholarchain-course-graph-577638354140/'
call sc_nlo_check_source_manifest "$(src_variant schema '.schemaVersion = "bounded-pipeline-run-v4"')" "$GID" "$BUCKET" "$KEY"
refused "another manifest schema" 21 'is not bounded-pipeline-run-v5'
call sc_nlo_check_source_manifest "$(src_variant local '.mode = "local"')" "$GID" "$BUCKET" "$KEY"
refused "a local run" 21 'is not a cloud run'
printf 'not json\n' >"${SC_T_TMP}/src-garbage.json"
call sc_nlo_check_source_manifest "${SC_T_TMP}/src-garbage.json" "$GID" "$BUCKET" "$KEY"
refused "a manifest that is not JSON" 21 'is not a JSON object'

echo "L4 sc_nlo_lock_verdict"
held="$(jq -nc --arg r "$GID" '{Item:{artifactName:{S:"neptune-graph/x"}, version:{S:"CURRENT"}, runId:{S:$r}}}')"
sc_t_eq "a lock held by exactly the graph run: held" "held" "$(sc_nlo_lock_verdict "$held" "$GID")"
sc_t_eq "no lock item: free" "free" "$(sc_nlo_lock_verdict '{}' "$GID")"
sc_t_eq "a lock held by another graph run: other:<run>" "other:${OTHER}" "$(sc_nlo_lock_verdict "$held" "$OTHER" | sed "s/${GID}/${OTHER}/")"
other_item="$(jq -nc --arg r "$OTHER" '{Item:{runId:{S:$r}}}')"
sc_t_eq "another holder is named" "other:${OTHER}" "$(sc_nlo_lock_verdict "$other_item" "$GID")"
sc_t_eq "an item without a runId: invalid" "invalid" "$(sc_nlo_lock_verdict '{"Item":{"version":{"S":"CURRENT"}}}' "$GID")"
sc_t_eq "a runId that is not a string: invalid" "invalid" "$(sc_nlo_lock_verdict '{"Item":{"runId":{"N":"1"}}}' "$GID")"
sc_t_eq "not JSON: invalid" "invalid" "$(sc_nlo_lock_verdict 'garbage' "$GID")"
sc_t_eq "empty: invalid" "invalid" "$(sc_nlo_lock_verdict '' "$GID")"
sc_t_eq "a JSON array: invalid" "invalid" "$(sc_nlo_lock_verdict '[]' "$GID")"

echo "L5 sc_nlo_default_wait_minutes"
sc_t_eq "course: 4800 s state timeout + 180 s retry waits -> 88 minutes" "88" "$(sc_nlo_default_wait_minutes 4800 180)"
sc_t_eq "the largest bound (wait 7200 + 900 + margin 300 = 8400 s, + 180 s) -> 148 minutes" "148" "$(sc_nlo_default_wait_minutes 8400 180)"
sc_t_eq "a partial minute rounds up: 4801 + 180 s -> 89 minutes" "89" "$(sc_nlo_default_wait_minutes 4801 180)"
call sc_nlo_default_wait_minutes "x" 180
sc_t_eq "a non-numeric timeout fails" 1 "$rc"

echo "L6 sc_nlo_outcome and sc_nlo_result"
TASK="arn:aws:ecs:us-east-1:111122223333:task/scholarchain-course-cluster/0123456789abcdef0123456789abcdef"
# exec_json <status> <output JSON or ""> [error]: a DescribeExecution answer.
exec_json() {
  jq -nc --arg s "$1" --arg o "$2" --arg e "${3:-}" \
    '{executionArn:"arn:aws:states:us-east-1:111122223333:execution:p:x", status:$s, startDate:"2026-11-26T10:00:00Z"}
     + (if $o == "" then {} else {output:$o} end) + (if $e == "" then {} else {error:$e, cause:"c"} end)'
}
upper="$(jq -nc --arg t "$TASK" --arg g "$GID" '{mode:"neptune-load-only", graphRunId:$g, graphLock:{Item:{runId:{S:$g}}},
  records:{spark:{parsed:{runId:$g, runDirectory:"s3://b/graph/spark-graph-analytics/run=x/"}}},
  lastTask:{TaskArn:$t, TaskDefinitionArn:"arn:aws:ecs:us-east-1:111122223333:task-definition/f:23", StoppedReason:"Essential container in task exited",
    Containers:[{ExitCode:6}], Overrides:{ContainerOverrides:[{Command:["4500","java","neptune-load"]}]}},
  loadOnlyOutcome:{outcome:"LOAD_FAILED_ERRORS_REQUESTED", neptuneLoadExitCode:6}}')"
o="$(sc_nlo_outcome "$(exec_json SUCCEEDED "$upper")")"
sc_t_eq "exit 6: the recorded outcome is read" "LOAD_FAILED_ERRORS_REQUESTED 6 6" "$(jq -r '"\(.outcome) \(.recordedExitCode) \(.taskExitCode)"' <<<"$o")"
sc_t_eq "exit 6: the task ARN is read" "$TASK" "$(jq -r .taskArn <<<"$o")"
sc_t_eq "exit 6: the command is read" '["4500","java","neptune-load"]' "$(jq -c .command <<<"$o")"
sc_t_eq "exit 6: the lock holder the state machine read" "$GID" "$(jq -r .graphLockHolder <<<"$o")"
r="$(sc_nlo_result "$o")"
sc_t_eq "exit 6 is the expected diagnostics outcome: script exit 0" "0" "${r%%$'\t'*}"
sc_t_grep "exit 6: the message says the loader requested its stored errors" 'a recorded load failed and the loader requested its stored errors \(the expected diagnostics outcome\)' <(printf '%s\n' "$r")
sc_t_grep "exit 6: the message points to the details or a 'details unavailable' line" 'check the log stream for the loader details or a "loader details of <id> unavailable" line$' <(printf '%s\n' "$r")
sc_t_eq "exit 6: the message does not claim the errors were logged" "0" "$(grep -c -E 'logged|were written' <<<"$r" || true)"
sc_t_eq "the log stream is pipeline/storage-loader/<task id>" "pipeline/storage-loader/0123456789abcdef0123456789abcdef" \
  "$(sc_nlo_log_stream "pipeline/storage-loader/" "$TASK")"
sc_t_eq "no task ARN: no log stream" "" "$(sc_nlo_log_stream "pipeline/storage-loader/" "")"

lower="$(jq -c '.lastTask = {taskArn:.lastTask.TaskArn, containers:[{exitCode:6}]}' <<<"$upper")"
o="$(sc_nlo_outcome "$(exec_json SUCCEEDED "$lower")")"
sc_t_eq "lower-case keys: exit code and task ARN read" "6 ${TASK}" "$(jq -r '"\(.taskExitCode) \(.taskArn)"' <<<"$o")"
r="$(sc_nlo_result "$o")"
sc_t_eq "lower-case keys: script exit 0" "0" "${r%%$'\t'*}"

failedpath="$(jq -c '.loadOnlyExit = {task:.lastTask} | del(.lastTask)' <<<"$upper")"
o="$(sc_nlo_outcome "$(exec_json SUCCEEDED "$failedpath")")"
sc_t_eq "TaskFailed path: the parsed cause gives exit 6 and the task" "6 ${TASK}" "$(jq -r '"\(.taskExitCode) \(.taskArn)"' <<<"$o")"
r="$(sc_nlo_result "$o")"
sc_t_eq "TaskFailed path with exit 6: script exit 0" "0" "${r%%$'\t'*}"

completed="$(jq -c '.loadOnlyOutcome = {outcome:"LOAD_COMPLETED", neptuneLoadExitCode:0} | .lastTask.Containers = [{ExitCode:0}]' <<<"$upper")"
r="$(sc_nlo_result "$(sc_nlo_outcome "$(exec_json SUCCEEDED "$completed")")")"
sc_t_eq "LOAD_COMPLETED: script exit 0" "0" "${r%%$'\t'*}"
sc_t_grep "LOAD_COMPLETED: the message says so" 'exit 0: every recorded load reports LOAD_COMPLETED' <(printf '%s\n' "$r")

mismatch="$(jq -c '.lastTask.Containers = [{ExitCode:5}]' <<<"$upper")"
r="$(sc_nlo_result "$(sc_nlo_outcome "$(exec_json SUCCEEDED "$mismatch")")")"
sc_t_eq "a recorded 6 with task exit 5: script exit 70" "70" "${r%%$'\t'*}"

o="$(sc_nlo_outcome "$(exec_json SUCCEEDED "not json")")"
sc_t_eq "an unreadable output: outputReadable false" "false" "$(jq -r .outputReadable <<<"$o")"
r="$(sc_nlo_result "$o")"
sc_t_eq "an unreadable output: script exit 70" "70" "${r%%$'\t'*}"

r="$(sc_nlo_result "$(sc_nlo_outcome "$(exec_json FAILED "" ScholarChain.NeptuneLoadOnlyLockNotHeldByRun)")")"
sc_t_eq "FAILED: script exit 70" "70" "${r%%$'\t'*}"
sc_t_grep "FAILED: the message names the error" 'ended FAILED \(ScholarChain.NeptuneLoadOnlyLockNotHeldByRun\)' <(printf '%s\n' "$r")

r="$(sc_nlo_result "$(sc_nlo_outcome "$(exec_json RUNNING "")")")"
sc_t_eq "RUNNING: script exit 71" "71" "${r%%$'\t'*}"

r="$(sc_nlo_result "$(sc_nlo_outcome "garbage")")"
sc_t_eq "garbage: script exit 70" "70" "${r%%$'\t'*}"

echo "W the bounded-pipeline script's wiring (read only; the script is never executed)"
bp="${SC_T_REPO}/scripts/run-bounded-pipeline.sh"
# shellcheck disable=SC2016 # literal shell text of the script
sc_t_grep "it sources scripts/lib/neptune-load-only.sh" \
  '^source "\$\(dirname "\$\{BASH_SOURCE\[0\]\}"\)/lib/neptune-load-only\.sh"$' "$bp"
sc_t_grep "it parses --neptune-load-only" '^    --neptune-load-only\) load_only=true; shift ;;$' "$bp"
sc_t_grep "load-only records need the graph run keys" \
  '^  record_keys\+=\(neptune_load_only_approved graph_run_id graph_run_manifest graph_run_manifest_sha256\)$' "$bp"
sc_t_grep "pipeline records still need pipeline_run_approved and neptune_load" '^  record_keys\+=\(pipeline_run_approved neptune_load\)$' "$bp"
sc_t_grep "a load-only record carrying pipeline_run_approved is refused" 'must not carry pipeline_run_approved' "$bp"
sc_t_grep "a pipeline record carrying neptune_load_only_approved is refused" 'must not carry neptune_load_only_approved' "$bp"
# line <regex>: the first line number matching it in the script (0 when absent).
line() { grep -nE -m1 -- "$1" "$bp" | cut -d: -f1 || true; }
l_outputs="$(line '^  sc_nlo_check_outputs "\$outputs" "\$cluster_key"$')"
l_diag="$(line 'merge-base --is-ancestor "\$SC_NLO_DIAGNOSTICS_COMMIT" "\$deployed_commit"')"
l_source="$(line 'sc_nlo_check_source_manifest "\$\{SC_REPO_ROOT\}/\$\{graph_run_manifest_rel\}"')"
l_branch="$(line '^if \$load_only; then$')"
l_verdict="$(line 'lock_verdict="\$\(sc_nlo_lock_verdict "\$lock_item" "\$graph_run_id"\)"')"
l_held="$(line '^    held\) sc_info ')"
l_start="$(line 'stepfunctions start-execution --state-machine-arn "\$state_machine" --name "\$execution" \\$')"
l_result="$(line 'sc_nlo_result "\$outcome"')"
l_jars="$(line '^sc_step "gate: job jar provenance')"
for v in l_outputs l_diag l_source l_verdict l_held l_start l_result l_jars; do
  sc_t_eq "the script has the ${v#l_} line" "yes" "$([[ -n "${!v}" && "${!v}" -gt 0 ]] && echo yes || echo no)"
done
sc_t_eq "the outputs, diagnostics and source-manifest gates precede the lock gate" "yes" \
  "$([[ "${l_outputs:-0}" -lt "${l_verdict:-0}" && "${l_diag:-0}" -lt "${l_verdict:-0}" && "${l_source:-0}" -lt "${l_verdict:-0}" ]] && echo yes || echo no)"
sc_t_eq "the inverse lock gate (verdict, then only 'held' continues) precedes the first load-only start-execution" "yes" \
  "$([[ "${l_verdict:-0}" -lt "${l_held:-0}" && "${l_held:-0}" -lt "${l_start:-0}" ]] && echo yes || echo no)"
sc_t_eq "the load-only branch (with its start-execution and result) ends before the job jar gate" "yes" \
  "$([[ "${l_start:-0}" -lt "${l_jars:-0}" && "${l_result:-0}" -lt "${l_jars:-0}" ]] && echo yes || echo no)"
# Every load-only start-execution uses the load-only input, which sc_nlo_input_json builds.
sc_t_grep "the load-only input comes from sc_nlo_input_json" '^  input="\$\(sc_nlo_input_json "\$graph_run_id"\)"$' "$bp"
# The load-only branch ends with an exit on every path before the pipeline's own code.
branch_tail="$(awk -v s="${l_start:-0}" -v e="${l_jars:-0}" 'NR > s && NR < e' "$bp")"
sc_t_grep "the load-only branch exits 0 on the expected outcomes" '^    exit 0$' <(printf '%s\n' "$branch_tail")
sc_t_grep "the load-only branch dies with the result code otherwise" '^  sc_die "\$result_code" ' <(printf '%s\n' "$branch_tail")
[[ -n "$l_branch" ]] || sc_t_fail "the script has no load-only branch"

sc_t_eq "no AWS call was made" "" "$(cat "$STUB_LOG")"
sc_t_done "test-neptune-load-only-lib"
