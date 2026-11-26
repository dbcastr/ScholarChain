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
#     "maxDurationMinutes": <integer 1..100: wall-clock bound of the run; it must fit, with the
#                           gates and the final export, in one 2-hour experiment-operator session
#                           (infra/terraform/iam.tf experiment_operator)>,
#     "parameters":    { <exactly the kind's parameters, all bounded integers> },
#     "notes":         "<optional text, at most 2000 characters, never executed>"
#   }
# Kinds (course specification, Phase 15 experiments A-F) and their parameters:
#   pipeline-baseline  (A)  metricPeriodSeconds 60|300
#   pipeline-burst     (B)  metricPeriodSeconds 60|300
#   embedding-backlog  (C)  metricPeriodSeconds 60|300
#       A, B and C collect the metrics of ONE committed cloud pipeline run (run-manifest.json of
#       scripts/run-bounded-pipeline.sh, run by deploy-engineer under its own approval): the
#       execution and its history, the transient EMR cluster (steps, instance groups from the
#       describe-cluster output, managed scaling policy) and CloudWatch series (EMR capacity and YARN for A and B; the embedding
#       queues, embed task metrics and embedding-model calls for C). The scale knob of B (a larger
#       input or capacity) is a reviewed Terraform or configuration change, not a manifest value.
#   query-load         (D)  concurrencyLevels [1-6 strictly increasing integers 1..100],
#                           requestsPerLevel 1..200 (>= the largest level, so every client sends
#                           at least one request), pauseBetweenLevelsSeconds 0..600,
#                           metricPeriodSeconds 60|300, and the OPTIONAL scaleInTailMinutes 0..30
#                           (default 0; at most maxDurationMinutes): after the last request the
#                           runner keeps the metric window open this long, so a target-tracking
#                           scale-in of query-api (Phase 15 work order 02, G2; expected about
#                           15-20 minutes after the load ends) falls inside the CloudWatch export.
#                           The tail sends no request, so it adds no query cost.
#                           The question is fixed by the runner, never by the manifest: the
#                           top-5 distinct-coauthor ranking in the latest window of graph.windows
#                           (sc_experiment_query_question; the smoke test's question).
#                           Estimated cost: levels x requestsPerLevel x USD 0.10 (the per-question
#                           upper bound in infra/terraform/README.md "Cost") must be <= costBoundUsd.
#   retrieval-modes    (E)  questions 1..50. Validated, but run-experiment.sh refuses to run it:
#                           query-request-v1 has no retrieval-mode selector (modules/services/.../
#                           api/Wire.scala), so graph-only, vector-only and fused retrieval cannot
#                           be chosen through the deployed API.
#   failure-recovery   (F)  observeMinutes 1..120 (<= maxDurationMinutes, so at most 100), pollSeconds 15..300,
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
    "metricPeriodSeconds":       {"oneOf": [60, 300]},
    "scaleInTailMinutes":        {"min": 0, "max": 30, "optional": true}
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

# sc_experiment_emr_read_soft <kind>: true when a failed EMR read of run-experiment.sh is a recorded
# soft read (collectionErrors) rather than a failed run (Phase 15 work order 95). Only C
# (embedding-backlog): its derivation reads no emr-* file, and its CloudWatch export must not be
# lost to an EMR read. A and B measure the EMR cluster, so a failed cluster lookup,
# DescribeCluster or ListSteps ends their run.
sc_experiment_emr_read_soft() {
  [[ "$1" == "embedding-backlog" ]]
}

# sc_experiment_history_read_soft <kind>: true when a failed GetExecutionHistory of
# run-experiment.sh is a recorded soft read rather than a failed run (Phase 15 review-report-32
# finding 8). Only C (embedding-backlog): its CloudWatch export needs only the window from
# DescribeExecution, so it must not be lost to the history read; derive.py treats the history
# placeholder as unavailable. A and B keep it fatal (their step and failure tables are built from
# the history).
sc_experiment_history_read_soft() {
  [[ "$1" == "embedding-backlog" ]]
}

# sc_experiment_write_through <destination> <command...>: runs the command with stdout to
# <destination>.partial and renames that file to <destination> only when the command succeeds
# and its output is not empty. Otherwise the partial file is removed, <destination> is not
# created, and the command's exit code (1 for an empty output) is returned. stderr is left to the
# caller. Used for every raw read of run-experiment.sh (fatal and soft), so a failed read never
# leaves a 0-byte or truncated raw file that could later be read as data (review-report-32
# finding 8).
# Retried reads (review-report-33 finding 4): when the command is
# `sc_retry <attempts> <pause> <read...>` (how run-experiment.sh writes every retried read), the
# retry is unwrapped here and each attempt writes to a freshly truncated <destination>.partial
# (sc_experiment_attempt_into). The kept file then holds only the output of the attempt that
# succeeded, never a failed attempt's partial output followed by a later attempt's. The attempts,
# pause, warnings and exit code are sc_retry's (scripts/lib/common.sh). A retry hidden inside
# another command (a function that calls sc_retry itself) is not unwrapped; the runner passes
# sc_retry directly (scripts/tests/test-experiment-cli-ops.sh checks the call sites).
sc_experiment_write_through() {
  local dest="$1" rc=0
  shift
  if [[ "${1:-}" == "sc_retry" ]] && (($# >= 4)); then
    local attempts="$2" pause="$3"
    shift 3
    sc_retry "$attempts" "$pause" sc_experiment_attempt_into "${dest}.partial" "$@" || rc=$?
  else
    "$@" >"${dest}.partial" || rc=$?
  fi
  if ((rc == 0)) && [[ -s "${dest}.partial" ]]; then
    mv -f -- "${dest}.partial" "$dest" && return 0
    rc=$?
  fi
  rm -f -- "${dest}.partial"
  ((rc != 0)) || rc=1
  return "$rc"
}

# sc_experiment_attempt_into <file> <command...>: one attempt of a retried raw read; the command's
# stdout replaces <file> (truncated first, so nothing of an earlier attempt remains).
sc_experiment_attempt_into() {
  local out="$1"
  shift
  "$@" >"$out"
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
        (if (.maxDurationMinutes | between(1; 100)) then empty else "maxDurationMinutes must be an integer 1..100 (one 2-hour experiment-operator session)" end),
        (if has("notes") | not then empty
         elif (.notes | type) == "string" and (.notes | length) <= 2000 and ((.notes | test("`|\\$\\(|\\\\")) | not) then empty
         else "notes must be text of at most 2000 characters without backquotes, $( or backslashes" end),
        ([.. | strings | select(test("://"))] | if length > 0 then "the manifest must not contain a URL (\"://\")" else empty end),
        (if (.parameters | type) != "object" then "parameters must be an object"
         else
           .kind as $k | .parameters as $p | (if ($k | type) == "string" then ($spec[$k] // null) else null end) as $s
           | if $s == null then empty else
               ((($p | keys) - ($s | keys))[] | "parameters.\(.) is not a parameter of kind \($k)"),
               ((([$s | to_entries[] | select(.value.optional != true) | .key]) - ($p | keys))[] | "parameters.\(.) is required for kind \($k)"),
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
               (if $k == "query-load" and ($p.scaleInTailMinutes | type) == "number" and ($m.maxDurationMinutes | type) == "number"
                   and $p.scaleInTailMinutes > $m.maxDurationMinutes
                then "parameters.scaleInTailMinutes must not exceed maxDurationMinutes" else empty end),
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

# sc_experiment_query_question <configuration file>: the query-load question (Phase 15 work order
# 02, G8). The latest window of graph.windows (highest end year, then highest start year), the only
# windows with stored exact metrics and rankings, exactly as scripts/smoke-test.sh chooses it, in
# the smoke test's wording (planner cues "top 5", "distinct coauthors", "between Y1 and Y2"; no
# researcher is named). Fails (1, nothing printed) when graph.windows is missing or malformed.
sc_experiment_query_question() {
  local windows v latest start end
  windows="$(sc_yaml_scalar "$1" graph.windows | tr -d '[] ' | tr ',' '\n')"
  [[ -n "$windows" ]] || return 1
  for v in $windows; do
    [[ "$v" =~ ^[0-9]{4}-[0-9]{4}$ ]] || return 1
  done
  latest="$(sort -t- -k2,2n -k1,1n <<<"$windows" | tail -n 1)"
  start="${latest%-*}"
  end="${latest#*-}"
  ((start <= end)) || return 1
  printf 'Who are the top 5 researchers with the most distinct coauthors between %s and %s?\n' "$start" "$end"
}

# Header of query-load's requests.csv. Columns 1-9 are those of Phase 13; abstained and
# abstention_code (sc_experiment_answer_outcome) were appended in Phase 15 repair 01, so a reader
# that selects columns by name or by position 1-9 is unaffected.
# shellcheck disable=SC2034 # used by scripts/run-experiment.sh and the self-test
SC_EXPERIMENT_REQUESTS_CSV_HEADER="level,client,seq,start_epoch_ms,end_epoch_ms,latency_ms,http_status,curl_exit,query_id_or_error,abstained,abstention_code"

# The abstention codes of modules/rag .../workflow/Abstention.scala (abstention-reason-v1).
SC_EXPERIMENT_ABSTENTION_CODES='["PLAN_REFUSED","UNPARSED_RESEARCHER_NAME","IDENTITY_UNRESOLVED","NO_EVIDENCE","DEADLINE_EXCEEDED","CONTEXT_BUDGET_EXCEEDED","OUTPUT_TRUNCATED","OUTPUT_BUDGET_EXCEEDED","OUTPUT_INVALID","MODEL_TRANSIENT","MODEL_PERMANENT","MODEL_ABSTAINED","NO_VERIFIED_CLAIM","VERIFICATION_FAILED"]'

# sc_experiment_answer_outcome <query response file>: one CSV fragment "<abstained>,<code>" for
# requests.csv (Phase 15 repair 01, experiment-engineer risk R5: an abstention is HTTP 200, so the
# status alone counts it as a success).
#   abstained  true or false from query-response-v1 .answer.abstained; empty when the body has no
#              boolean there (an error, a non-200 reply, an unreadable body).
#   code       empty unless abstained. The response carries no structured code, so it is derived
#              from the answer summary (policy abstention-from-summary-v1): "failed closed (<CODE>)"
#              with <CODE> one of SC_EXPERIMENT_ABSTENTION_CODES (synthesis and verification
#              failures, for example MODEL_TRANSIENT on Bedrock throttling), "The workflow deadline
#              of <n> ms passed" -> DEADLINE_EXCEEDED, "No deterministic graph evidence" or "No
#              evidence (graph or semantic)" -> NO_EVIDENCE, anything else UNKNOWN. The audited code
#              is in the query's explain record (GET /v1/explain/<queryId> issues), and queryId is
#              in the same CSV line.
# Only these fixed tokens are printed: no summary text, claim, evidence or model output.
sc_experiment_answer_outcome() {
  local out
  out="$(jq -r --argjson known "$SC_EXPERIMENT_ABSTENTION_CODES" '
    if type != "object" or (.answer | type) != "object" or (.answer.abstained | type) != "boolean" then ","
    elif .answer.abstained == false then "false,"
    else
      ((.answer.summary // "") | if type == "string" then . else "" end) as $s
      | ([$s | scan("failed closed \\(([A-Z][A-Z0-9_]{0,63})\\)") | .[0] | select(. as $c | $known | index($c) != null)] | .[0]) as $fc
      | if $fc != null then "true,\($fc)"
        elif ($s | test("The workflow deadline of [0-9]+ ms passed")) then "true,DEADLINE_EXCEEDED"
        elif ($s | test("No deterministic graph evidence|No evidence \\(graph or semantic\\)")) then "true,NO_EVIDENCE"
        else "true,UNKNOWN" end
    end' "$1" 2>/dev/null | head -n 1)" || out=""
  [[ "$out" =~ ^(true,[A-Z_]{1,64}|false,|,)$ ]] || out=","
  printf '%s\n' "$out"
}

# sc_experiment_request_outcomes <requests.csv>: one compact JSON object (keys sorted) counting
# requests, HTTP 200 replies, answered (abstained false) and abstained replies, and abstentions
# per code; recorded as runIds.requestOutcomes. Lines from before Phase 15 repair 01 (9 columns)
# count as neither answered nor abstained.
sc_experiment_request_outcomes() {
  awk -F, 'NR > 1 { n++; if ($7 == "200") ok++; if ($10 == "true") { ab++; c[$11]++ } else if ($10 == "false") ans++ }
    END { printf "{\"requests\":%d,\"http200\":%d,\"answered\":%d,\"abstained\":%d,\"abstentionCodes\":{", n, ok, ans, ab
          s = ""; for (k in c) if (k ~ /^[A-Z_]{1,64}$/) { printf "%s\"%s\":%d", s, k, c[k]; s = "," }
          printf "}}\n" }' "$1" | jq -cS .
}

# sc_experiment_jhist_events <job history file>: the job-level events of one MapReduce job history
# file (Avro-JSON: a first line "Avro-Json", then one JSON event per line), one compact JSON
# object per line: JOB_SUBMITTED, JOB_FINISHED and the unsuccessful completions JOB_FAILED,
# JOB_KILLED, JOB_ERROR. Lines that are not JSON (the header) are skipped. Task-level events are
# not kept: the job counters already total them.
sc_experiment_jhist_events() {
  jq -c -R 'fromjson? | select(type == "object" and ((.type // "") | test("^JOB_(SUBMITTED|FINISHED|FAILED|KILLED|ERROR)$")))' "$1"
}

# sc_experiment_job_counters <events.jsonl or ""> <hadoop pipeline-report.json or ""> <spark run report or "">:
# the A/B counter summary (schema experiment-job-counters-v1) from sources that exist already:
#   mapreduce  per MapReduce job from its history events: name, status, launched, finished,
#              failed and killed map and reduce tasks, shuffle bytes and map/reduce record counts
#              (JobCounter and TaskCounter totals), plus totals over all jobs;
#   hadoop     per sub-stage of the Hadoop driver's pipeline-report.json: status, every counter,
#              and three sums of the driver's real scholarchain.<stage>/<name> counters
#              (modules/hadoop .../mr/JobSupport.scala Counters and the jobs; the driver keeps only
#              the scholarchain.* groups, and no job defines an OUTPUT_RECORDS counter):
#                inputRecords     names INPUT_RECORDS or <dataset>.INPUT_RECORDS;
#                rejectedRecords  names REJECTED or <dataset>.REJECTED (normalize);
#                outputRecords    the stage's output-side counter (policy
#                                 hadoop-stage-output-counters-v1): normalize <dataset>.ACCEPTED,
#                                 identifiers GROUPS, teams EMITTED_PAIR (coauthor pairs; TEAMS
#                                 and AUTHORSHIPS stay in counters), blocking CANDIDATE_DRAFTS,
#                                 candidates <kind>.MATCH_CANDIDATES; null for another stage name
#                                 or when the stage reported no such counter (never 0 invented);
#              the matched counter pattern is recorded as outputCounter;
#   spark      the Spark run report's presence; task counts and shuffle bytes are NOT in any
#              source that outlives the transient cluster (a recorded gap, never a zero).
# A missing source gives {"available": false} for that part, never an invented value.
sc_experiment_job_counters() {
  local ev="$1" hr="$2" sr="$3" ev_json='[]' hr_json='null' sr_json='null'
  if [[ -n "$ev" && -s "$ev" ]]; then ev_json="$(jq -sc . "$ev")" || return 1; fi
  if [[ -n "$hr" && -s "$hr" ]]; then hr_json="$(jq -c . "$hr")" || return 1; fi
  if [[ -n "$sr" && -s "$sr" ]]; then sr_json="$(jq -c '{schemaVersion, runId}' "$sr")" || return 1; fi
  jq -n --argjson ev "$ev_json" --argjson hr "$hr_json" --argjson sr "$sr_json" '
    def inner: .event | to_entries[0].value;
    def counter($n): [(.totalCounters.groups // [])[] | (.counts // [])[] | select(.name == $n) | .value] | add;
    ([$ev[] | select(.type == "JOB_SUBMITTED") | inner | {key: .jobid, value: .jobName}] | from_entries) as $names
    | [ $ev[] | select(.type != "JOB_SUBMITTED") | .type as $t | inner
        | {jobId: .jobid, jobName: ($names[.jobid] // null),
           status: (if $t == "JOB_FINISHED" then "SUCCEEDED" else (.jobStatus // ($t | sub("^JOB_"; ""))) end),
           finishedMaps, finishedReduces, failedMaps: (.failedMaps // null), failedReduces: (.failedReduces // null),
           killedMaps: (.killedMaps // null), killedReduces: (.killedReduces // null),
           launchedMaps: counter("TOTAL_LAUNCHED_MAPS"), launchedReduces: counter("TOTAL_LAUNCHED_REDUCES"),
           shuffleBytes: counter("REDUCE_SHUFFLE_BYTES"),
           mapInputRecords: counter("MAP_INPUT_RECORDS"), mapOutputRecords: counter("MAP_OUTPUT_RECORDS"),
           reduceInputRecords: counter("REDUCE_INPUT_RECORDS"), reduceOutputRecords: counter("REDUCE_OUTPUT_RECORDS")} ] as $jobs
    | def total($k): [$jobs[][$k] | numbers] | add;
    {schemaVersion: "experiment-job-counters-v1",
     mapreduce: (if ($jobs | length) == 0 then {available: false, reason: "no MapReduce job history events were found in the EMR logs"}
                 else {available: true, jobs: $jobs,
                       totals: {jobs: ($jobs | length), failedJobs: ([$jobs[] | select(.status != "SUCCEEDED")] | length),
                                launchedMaps: total("launchedMaps"), launchedReduces: total("launchedReduces"),
                                failedMaps: total("failedMaps"), failedReduces: total("failedReduces"),
                                shuffleBytes: total("shuffleBytes"), mapInputRecords: total("mapInputRecords"),
                                reduceOutputRecords: total("reduceOutputRecords")}} end),
     hadoop: (if $hr == null then {available: false, reason: "the Hadoop pipeline-report.json was not read"}
              else
                {"normalize": "^[A-Za-z0-9_-]+[.]ACCEPTED$", "identifiers": "^GROUPS$", "teams": "^EMITTED_PAIR$",
                 "blocking": "^CANDIDATE_DRAFTS$", "candidates": "^[A-Za-z0-9_-]+[.]MATCH_CANDIDATES$"} as $out
                | def csum($re): [(.counters // {}) | to_entries[] | select(.key | sub("^[^/]*/"; "") | test($re)) | .value] | add;
                {available: true, runId: $hr.runId, outputCounterPolicy: "hadoop-stage-output-counters-v1",
                 stages: [($hr.stages // [])[] | (.stage // "" | tostring) as $st | {stage, status,
                   inputRecords: csum("^([A-Za-z0-9_-]+[.])?INPUT_RECORDS$"),
                   rejectedRecords: csum("^([A-Za-z0-9_-]+[.])?REJECTED$"),
                   outputRecords: (if $out[$st] == null then null else csum($out[$st]) end),
                   outputCounter: ($out[$st] // null),
                   counters: (.counters // {})}]} end),
     spark: {available: ($sr != null), report: $sr, taskCounts: null, shuffleBytes: null,
             reason: "Spark task counts and shuffle bytes are not kept by any source that outlives the transient EMR cluster (no event log in S3; the Spark run report holds no task metrics)"}}'
}

# sc_experiment_emr_instance_groups <emr-cluster.json>: the content of emr-instance-groups.json
# for the pipeline kinds (Phase 15 work order 95). The installed AWS CLI (aws-cli/2.39.6) has no
# EMR ListInstanceGroups command (`emr help` lists only the instance-fleet and instance listings),
# and run c-p15-10k-05-r1 failed on it client-side. The CLI's describe-cluster output, already
# collected as emr-cluster.json, carries Cluster.InstanceGroups for an INSTANCE_GROUP cluster (the
# collection type the Terraform pipeline creates), with the same instance-group fields. This
# function copies them into the ListInstanceGroups response shape that
# experiments/tools/derive.py reads ({"InstanceGroups": [...]}: Id, Name, InstanceGroupType,
# Market, InstanceType, RequestedInstanceCount, RunningInstanceCount, Status, ...), plus a "Source"
# object naming the raw file and field it came from. Purely local (no AWS call). Fails (prints
# nothing) when the file is not JSON, holds a failure placeholder, is an INSTANCE_FLEET cluster, or
# has no instance group with a string Id, InstanceGroupType and InstanceType.
sc_experiment_emr_instance_groups() {
  jq -e '.Cluster? // empty
    | select(type == "object" and .InstanceCollectionType == "INSTANCE_GROUP")
    | select((.InstanceGroups | type) == "array" and (.InstanceGroups | length) > 0)
    | select(all(.InstanceGroups[]; type == "object" and (.Id | type) == "string"
        and (.InstanceGroupType | type) == "string" and (.InstanceType | type) == "string"))
    | {InstanceGroups, Source: {file: "emr-cluster.json", field: "Cluster.InstanceGroups"}}' "$1" 2>/dev/null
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
