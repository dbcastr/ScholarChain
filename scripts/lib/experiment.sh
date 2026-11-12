# shellcheck shell=bash
# Experiment manifest contract for scripts/run-experiment.sh. Owner: infra-engineer. Sourced after
# common.sh, never executed. Kept here so the validation is exercised by the offline self-tests
# (scripts/tests/test-experiment-lib.sh) without running the gated script.
#
# Manifest: experiments/<experimentId>/manifest.json, committed, owned by experiment-engineer.
# JSON only (no YAML parser is trusted here). Exactly these top-level keys ("notes" optional):
#   {
#     "schemaVersion": "scholarchain-experiment-manifest-v1",
#     "experimentId":  "<3-40 of [a-z0-9-]; equals the directory name>",
#     "kind":          "<one of the six kinds below>",
#     "environment":   "course",
#     "region":        "us-east-1",
#     "costBoundUsd":  <number, 0 < x <= 25: the most this run may spend>,
#     "maxDurationMinutes": <integer 1..720: wall-clock bound of the run>,
#     "parameters":    { <exactly the kind's parameters, all bounded integers> },
#     "notes":         "<optional text, at most 2000 characters, never executed>"
#   }
# Kinds (course specification, Phase 15 experiments A-F) and their parameters:
#   pipeline-baseline  (A)  metricPeriodSeconds 60|300
#   pipeline-burst     (B)  metricPeriodSeconds 60|300
#   embedding-backlog  (C)  metricPeriodSeconds 60|300
#       A, B and C collect the metrics of ONE committed cloud pipeline run (run-manifest.json of
#       scripts/run-bounded-pipeline.sh, run by deploy-engineer under its own approval): the
#       execution and its history, the transient EMR cluster (steps, instance groups, managed
#       scaling policy) and CloudWatch series (EMR capacity and YARN for A and B; the embedding
#       queues, embed task metrics and embedding-model calls for C). The scale knob of B (a larger
#       input or capacity) is a reviewed Terraform or configuration change, not a manifest value.
#   query-load         (D)  concurrencyLevels [1-6 strictly increasing integers 1..100],
#                           requestsPerLevel 1..200 (>= the largest level, so every client sends
#                           at least one request), pauseBetweenLevelsSeconds 0..600,
#                           metricPeriodSeconds 60|300.
#                           Estimated cost: levels x requestsPerLevel x USD 0.10 (the per-question
#                           upper bound in infra/terraform/README.md "Cost") must be <= costBoundUsd.
#   retrieval-modes    (E)  questions 1..50. Validated, but run-experiment.sh refuses to run it:
#                           query-request-v1 has no retrieval-mode selector (modules/services/.../
#                           api/Wire.scala), so graph-only, vector-only and fused retrieval cannot
#                           be chosen through the deployed API.
#   failure-recovery   (F)  observeMinutes 1..120 (<= maxDurationMinutes), pollSeconds 15..300,
#                           metricPeriodSeconds 60|300. The script only OBSERVES (queues, dead-letter
#                           queues, ECS services and their events, CloudWatch); the safe failure is
#                           triggered by the human through an approved path, never by the script.
# Every string except notes is checked against a fixed grammar, and no string may contain "://",
# so a manifest can never supply a command, a path to execute, a URL or a shell fragment.

SC_EXPERIMENT_SCHEMA="scholarchain-experiment-manifest-v1"
SC_EXPERIMENT_KINDS='["pipeline-baseline","pipeline-burst","embedding-backlog","query-load","retrieval-modes","failure-recovery"]'
SC_EXPERIMENT_MAX_COST_USD=25
# Upper bound of one synchronous question at the configured token bounds (README "Cost").
SC_EXPERIMENT_USD_PER_QUESTION=0.10
SC_EXPERIMENT_PARAMS='{
  "pipeline-baseline": {"metricPeriodSeconds": {"oneOf": [60, 300]}},
  "pipeline-burst":    {"metricPeriodSeconds": {"oneOf": [60, 300]}},
  "embedding-backlog": {"metricPeriodSeconds": {"oneOf": [60, 300]}},
  "query-load": {
    "concurrencyLevels":         {"list": true, "min": 1, "max": 100, "maxItems": 6},
    "requestsPerLevel":          {"min": 1, "max": 200},
    "pauseBetweenLevelsSeconds": {"min": 0, "max": 600},
    "metricPeriodSeconds":       {"oneOf": [60, 300]}
  },
  "retrieval-modes":  {"questions": {"min": 1, "max": 50}},
  "failure-recovery": {
    "observeMinutes":      {"min": 1, "max": 120},
    "pollSeconds":         {"min": 15, "max": 300},
    "metricPeriodSeconds": {"oneOf": [60, 300]}
  }
}'

# sc_experiment_is_pipeline_kind <kind>: A, B and C collect a committed pipeline run.
sc_experiment_is_pipeline_kind() {
  [[ "$1" == "pipeline-baseline" || "$1" == "pipeline-burst" || "$1" == "embedding-backlog" ]]
}

# sc_experiment_manifest_errors <file> <expected-id>: one reason per line; nothing when valid.
sc_experiment_manifest_errors() {
  local file="$1" id="$2"
  if ! jq -e . "$file" >/dev/null 2>&1; then
    echo "the manifest is not valid JSON"
    return 0
  fi
  jq -r --arg id "$id" --arg schema "$SC_EXPERIMENT_SCHEMA" --argjson kinds "$SC_EXPERIMENT_KINDS" \
    --argjson maxcost "$SC_EXPERIMENT_MAX_COST_USD" --argjson usdq "$SC_EXPERIMENT_USD_PER_QUESTION" \
    --argjson spec "$SC_EXPERIMENT_PARAMS" '
    def isint: type == "number" and . == floor;
    def between($a; $b): isint and . >= $a and . <= $b;
    def grammar($re): type == "string" and test($re);
    if type != "object" then "the manifest is not a JSON object" else
    ["schemaVersion","experimentId","kind","environment","region","costBoundUsd","maxDurationMinutes","parameters"] as $required
    | ($required + ["notes"]) as $allowed
    | . as $m
    | (
        ((keys - $allowed)[] | "unknown top-level key: \(.)"),
        (($required - keys)[] | "missing key: \(.)"),
        (if .schemaVersion == $schema then empty else "schemaVersion must be \($schema)" end),
        (if (.experimentId | grammar("^[a-z0-9][a-z0-9-]{2,39}$")) then empty else "experimentId must be 3-40 characters of [a-z0-9-]" end),
        (if .experimentId == $id then empty else "experimentId must equal the manifest directory name \($id)" end),
        (if (.kind | type) == "string" and ($kinds | any(. == $m.kind)) then empty else "kind must be one of: \($kinds | join(", "))" end),
        (if (.environment | grammar("^[a-z][a-z0-9-]{1,11}$")) then empty else "environment must be an environment name ([a-z][a-z0-9-]{1,11})" end),
        (if (.region | grammar("^[a-z]{2}(-[a-z]+)+-[0-9]$")) then empty else "region must be an AWS Region code" end),
        (if (.costBoundUsd | type) == "number" and .costBoundUsd > 0 and .costBoundUsd <= $maxcost then empty else "costBoundUsd must be a number greater than 0 and at most \($maxcost)" end),
        (if (.maxDurationMinutes | between(1; 720)) then empty else "maxDurationMinutes must be an integer 1..720" end),
        (if has("notes") | not then empty
         elif (.notes | type) == "string" and (.notes | length) <= 2000 and ((.notes | test("`|\\$\\(|\\\\")) | not) then empty
         else "notes must be text of at most 2000 characters without backquotes, $( or backslashes" end),
        ([.. | strings | select(test("://"))] | if length > 0 then "the manifest must not contain a URL (\"://\")" else empty end),
        (if (.parameters | type) != "object" then "parameters must be an object"
         else
           .kind as $k | .parameters as $p | (if ($k | type) == "string" then ($spec[$k] // null) else null end) as $s
           | if $s == null then empty else
               ((($p | keys) - ($s | keys))[] | "parameters.\(.) is not a parameter of kind \($k)"),
               ((($s | keys) - ($p | keys))[] | "parameters.\(.) is required for kind \($k)"),
               ($s | to_entries[] | .key as $n | .value as $r | select($p | has($n)) | $p[$n] as $v
                 | if $r.list then
                     (if ($v | type) == "array" and ($v | length) >= 1 and ($v | length) <= $r.maxItems
                         and all($v[]; between($r.min; $r.max)) and $v == ($v | unique)
                      then empty
                      else "parameters.\($n) must be 1-\($r.maxItems) strictly increasing integers in \($r.min)..\($r.max)" end)
                   elif $r.oneOf then
                     (if ($r.oneOf | index([$v])) != null then empty else "parameters.\($n) must be one of \($r.oneOf | map(tostring) | join(", "))" end)
                   else
                     (if ($v | between($r.min; $r.max)) then empty else "parameters.\($n) must be an integer \($r.min)..\($r.max)" end)
                   end),
               (if $k == "query-load" and ($p.concurrencyLevels | type) == "array" and ($p.requestsPerLevel | type) == "number" then
                  (if ($p.concurrencyLevels | max) > $p.requestsPerLevel then "parameters.requestsPerLevel must be at least the largest concurrency level" else empty end),
                  (($p.concurrencyLevels | length) * $p.requestsPerLevel * $usdq) as $est
                  | (if ($m.costBoundUsd | type) == "number" and $est > $m.costBoundUsd
                     then "estimated query cost USD \($est * 100 | round / 100) (\($p.concurrencyLevels | length) levels x \($p.requestsPerLevel) requests x USD \($usdq)) exceeds costBoundUsd \($m.costBoundUsd)" else empty end)
                else empty end),
               (if $k == "failure-recovery" and ($p.observeMinutes | type) == "number" and ($m.maxDurationMinutes | type) == "number"
                   and $p.observeMinutes > $m.maxDurationMinutes
                then "parameters.observeMinutes must not exceed maxDurationMinutes" else empty end)
             end
         end)
      )
    end' "$file"
}

# sc_experiment_require_manifest <file> <expected-id>: exit 25 with every reason when invalid.
sc_experiment_require_manifest() {
  local errors line
  errors="$(sc_experiment_manifest_errors "$1" "$2")"
  if [[ -n "$errors" ]]; then
    while IFS= read -r line; do printf '    manifest error: %s\n' "$line" >&2; done <<<"$errors"
    sc_die 25 "the experiment manifest ${1#"$SC_REPO_ROOT"/} is refused ($(wc -l <<<"$errors" | tr -d ' ') reason(s) above)"
  fi
}

# sc_experiment_query_cost <manifest>: estimated USD of a query-load manifest (2 decimals).
sc_experiment_query_cost() {
  jq -r --argjson usdq "$SC_EXPERIMENT_USD_PER_QUESTION" \
    '(.parameters.concurrencyLevels | length) * .parameters.requestsPerLevel * $usdq * 100 | round / 100' "$1"
}

# sc_experiment_failure_trigger_ok <kind> <value>: the optional approval-record key
# failure_trigger. Empty is always accepted. A value is accepted only for kind failure-recovery and
# only as 1-64 characters of [A-Za-z0-9._-] (a token naming the approved safe failure that the
# human triggers during the observation window, for example stop-one-query-worker-task); it is
# recorded as runIds.failureTrigger and never executed.
sc_experiment_failure_trigger_ok() {
  [[ -z "$2" ]] && return 0
  [[ "$1" == "failure-recovery" && "$2" =~ ^[A-Za-z0-9._-]{1,64}$ ]]
}

# sc_experiment_raw_leaks <raw dir>: true (0) when any raw result file (run-record.json and its
# partial file excluded) holds secret-like text or cannot be scanned (sc_leak_scan fails closed);
# prints the locations as "<path relative to the raw dir>:<line>" (or ":unreadable"), separated
# by spaces, never the matching text. False (1) when every file is clean or there is no file.
sc_experiment_raw_leaks() {
  local raw="$1" f l
  local -a scan_files=()
  while IFS= read -r -d '' f; do scan_files+=("$f"); done < <(
    find "$raw" -type f ! -name run-record.json ! -name .run-record.json.partial -print0 | LC_ALL=C sort -z
  )
  ((${#scan_files[@]} > 0)) || return 1
  sc_leak_scan "${scan_files[@]}" || return 1
  while IFS= read -r l; do printf '%s ' "${l#"$raw"/}"; done < <(sc_leak_scan_report "${scan_files[@]}")
  return 0
}

# ---------------------------------------------------------------------------------------------
# Run guard of the experiment runner (Phase 13 review F3). Once the raw directory of a run exists,
# an unplanned exit (a set -e failure, an sc_die, a jq or date error) or a signal (INT, TERM, HUP)
# still leaves run-record.json with status FAILED, the reason (the exit code or the signal, and
# the last step) and the start and end times; the script then exits 72. Background clients listed
# in SC_RUN_PIDS are stopped and directories listed in SC_RUN_TMPDIRS are removed on every exit.
# Exercised by scripts/tests/test-experiment-lib.sh.
#   sc_run_guard_install <writer>  before the raw directory is created; `<writer> <reason>` must
#                                  write a FAILED run-record.json and return (never exit)
#   sc_run_guard_activate          right after the raw directory is created (before that, the
#                                  guard never writes, so it cannot touch another run's directory)
#   sc_run_step <text>             a step marker; the guard reports the last one
#   sc_run_guard_recorded          after the final run-record.json is written (SUCCEEDED, or an
#                                  explicit FAILED); from then on the guard only cleans up
# ---------------------------------------------------------------------------------------------
SC_RUN_WRITER=""
SC_RUN_ACTIVE=false
SC_RUN_RECORDED=false
SC_RUN_STEP="start"
SC_RUN_SIGNAL=""
SC_RUN_PIDS=()
SC_RUN_TMPDIRS=()

sc_run_guard_install() {
  SC_RUN_WRITER="$1"
  trap '_sc_run_on_signal INT 2' INT
  trap '_sc_run_on_signal TERM 15' TERM
  trap '_sc_run_on_signal HUP 1' HUP
  trap '_sc_run_on_exit' EXIT
}
sc_run_guard_activate() { SC_RUN_ACTIVE=true; }
sc_run_guard_recorded() { SC_RUN_RECORDED=true; }
sc_run_step() {
  SC_RUN_STEP="$*"
  sc_step "$@"
}

_sc_run_on_signal() {
  SC_RUN_SIGNAL="$1"
  exit $((128 + $2))
}

_sc_run_on_exit() {
  local rc=$? pid dir reason
  trap - EXIT INT TERM HUP
  set +e
  for pid in "${SC_RUN_PIDS[@]}"; do kill "$pid" 2>/dev/null; done
  for pid in "${SC_RUN_PIDS[@]}"; do wait "$pid" 2>/dev/null; done
  for dir in "${SC_RUN_TMPDIRS[@]}"; do
    [[ -z "$dir" || ! -d "$dir" ]] || rm -rf -- "$dir"
  done
  if [[ "$SC_RUN_ACTIVE" == "true" && "$SC_RUN_RECORDED" != "true" ]]; then
    if [[ -n "$SC_RUN_SIGNAL" ]]; then
      reason="interrupted by signal ${SC_RUN_SIGNAL} during step: ${SC_RUN_STEP}"
    else
      reason="unplanned exit (exit code ${rc}) during step: ${SC_RUN_STEP}"
    fi
    if [[ -n "$SC_RUN_WRITER" ]] && "$SC_RUN_WRITER" "$reason"; then
      printf 'ERROR [%s] %s; run-record.json written with status FAILED (commit it; failed runs are never discarded)\n' "$SC_NAME" "$reason" >&2
    else
      printf 'ERROR [%s] %s; run-record.json could NOT be written: record the run by hand\n' "$SC_NAME" "$reason" >&2
    fi
    sc_result "FAIL exit=72 ${reason}" >&2
    exit 72
  fi
  exit "$rc"
}
