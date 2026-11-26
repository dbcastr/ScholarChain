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
#     "kind":          "<one of the seven kinds below>",
#     "environment":   "course",
#     "region":        "us-east-1",
#     "costBoundUsd":  <number, 0 < x <= 25: the most this run may spend>,
#     "maxDurationMinutes": <integer 1..100: wall-clock bound of the run; it must fit, with the
#                           gates and the final export, in one 2-hour experiment-operator session
#                           (infra/terraform/iam.tf experiment_operator)>,
#     "parameters":    { <exactly the kind's parameters: bounded integers, plus the one
#                        string questionsSha256 of kind query-set (64 lowercase hex)> },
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
#   query-set               (Phase 15 work order 117; the fused-retrieval evaluation of decisions 19
#                           and 20) questionCount 1..40, pauseBetweenQuestionsSeconds 6..120,
#                           maxEvidenceReadsPerQuery 0..250, evidenceReadsPerSecond 1..5,
#                           metricPeriodSeconds 60|300, and questionsSha256 (the only string
#                           parameter: \A[0-9a-f]{64}\z, 64 lowercase hex with no line break,
#                           the sha256 of the committed question set
#                           experiments/<experimentId>/questions.json, see SC_EXPERIMENT_QUESTION_SET_SCHEMA
#                           below). Estimated cost: questionCount x USD 0.10 must be <= costBoundUsd.
#                           The pauses alone, (questionCount - 1) x pauseBetweenQuestionsSeconds,
#                           must be shorter than maxDurationMinutes (otherwise the deadline would
#                           always cut the run). The questions are asked strictly one at a time
#                           (sc_qs_run below), never re-asked.
# Every string except notes is checked against a fixed grammar, and no string may contain "://",
# so a manifest can never supply a command, a path to execute, a URL or a shell fragment.

SC_EXPERIMENT_SCHEMA="scholarchain-experiment-manifest-v1"
SC_EXPERIMENT_KINDS='["pipeline-baseline","pipeline-burst","embedding-backlog","query-load","retrieval-modes","failure-recovery","query-set"]'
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
  },
  "query-set": {
    "questionCount":                {"min": 1, "max": 40},
    "pauseBetweenQuestionsSeconds": {"min": 6, "max": 120},
    "maxEvidenceReadsPerQuery":     {"min": 0, "max": 250},
    "evidenceReadsPerSecond":       {"min": 1, "max": 5},
    "metricPeriodSeconds":          {"oneOf": [60, 300]},
    "questionsSha256":              {"pattern": "\\A[0-9a-f]{64}\\z"}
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
    # In jq regular expressions (Oniguruma, Perl syntax) $ also matches before a final newline, so
    # "value\n" satisfies "^...$" (review-report-38 finding 1). No grammar value may hold a line
    # break; new patterns use \A...\z as well.
    def grammar($re): type == "string" and (test("[\\n\\r]") | not) and test($re);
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
                   elif $r.pattern then
                     (if ($v | grammar($r.pattern)) then empty else "parameters.\($n) must be a string matching \($r.pattern)" end)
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
                then "parameters.observeMinutes must not exceed maxDurationMinutes" else empty end),
               # query-set: cost and pauses. The 1e-9 tolerance keeps n x 0.10 == bound accepted
               # whatever the floating-point rounding of the product.
               (if $k == "query-set" and ($p.questionCount | isint) then
                  ($p.questionCount * $usdq) as $est
                  | (if ($m.costBoundUsd | type) == "number" and $est > $m.costBoundUsd + 1e-9
                     then "estimated query cost USD \($est * 100 | round / 100) (\($p.questionCount) questions x USD \($usdq)) exceeds costBoundUsd \($m.costBoundUsd)" else empty end),
                    (if ($p.pauseBetweenQuestionsSeconds | isint) and ($m.maxDurationMinutes | isint)
                        and ($p.questionCount - 1) * $p.pauseBetweenQuestionsSeconds >= $m.maxDurationMinutes * 60
                     then "the pauses alone ((questionCount - 1) x pauseBetweenQuestionsSeconds = \(($p.questionCount - 1) * $p.pauseBetweenQuestionsSeconds) s) do not fit in maxDurationMinutes \($m.maxDurationMinutes)" else empty end)
                else empty end)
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

# sc_experiment_query_cost <manifest>: estimated USD of a query-load or query-set manifest
# (2 decimals): levels x requestsPerLevel x USD 0.10, or questionCount x USD 0.10.
sc_experiment_query_cost() {
  jq -r --argjson usdq "$SC_EXPERIMENT_USD_PER_QUESTION" '
    if .kind == "query-set" then .parameters.questionCount * $usdq * 100 | round / 100
    else (.parameters.concurrencyLevels | length) * .parameters.requestsPerLevel * $usdq * 100 | round / 100 end' "$1"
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

# sc_experiment_raw_hashes <raw dir>: the metricLocations.rawFiles array of run-record.json, one
# compact JSON array of {path, sha256} for every regular file under the raw directory except
# run-record.json and its partial file, in byte order of the path; each path is relative to
# SC_REPO_ROOT. Fails when a file cannot be hashed. (Moved here from run-experiment.sh
# write_run_record in Phase 15 work order 117, unchanged, so the self-test can check it.)
sc_experiment_raw_hashes() {
  local raw="$1" files='[]' f h partial="${1}/.run-record.json.partial"
  while IFS= read -r -d '' f; do
    [[ "$f" == "${raw}/run-record.json" || "$f" == "$partial" ]] && continue
    h="$(sc_sha256 "$f")" || return 1
    files="$(jq -c --arg p "${f#"$SC_REPO_ROOT"/}" --arg h "$h" '. + [{path:$p, sha256:$h}]' <<<"$files")" || return 1
  done < <(find "$raw" -type f -print0 | LC_ALL=C sort -z)
  printf '%s\n' "$files"
}

# ---------------------------------------------------------------------------------------------
# Kind query-set (Phase 15 work order 117; decisions 19 and 20): a committed question set, asked
# one question at a time through the deployed API, with the explain record and the evidence of
# every answer read right after it. Exercised by scripts/tests/test-experiment-query-set.sh with
# the stub curl; run-experiment.sh only wires these functions to its gates and its run record.
#
# Question set: experiments/<experimentId>/questions.json, committed by experiment-engineer,
# byte-identical to its HEAD blob, sha256 equal to parameters.questionsSha256, at most 65536 bytes.
# Exactly this shape (no other key at either level; JSON, any whitespace):
#   {
#     "schemaVersion": "scholarchain-question-set-v1",
#     "questions": [
#       {"questionId": "<1-64 of [a-z0-9_-], starting with [a-z0-9]; unique; no line break>",
#        "question":   "<1-500 Unicode code points, not only spaces>"},
#       ...                      (exactly parameters.questionCount entries, asked in this order)
#     ]
#   }
# A question holds no control character (U+0000-U+001F, U+007F-U+009F), no line or paragraph
# separator (U+2028, U+2029), no bidirectional control (U+202A-U+202E, U+2066-U+2069), and none of
# "://", a backquote, "$(" or a backslash. The text goes into the request body only through
# jq --arg (never through a shell word or a URL).
#
# Run loop (sc_qs_run), strictly sequential, no automatic re-ask of any question:
#   1. POST /v1/query {question, mode: SYNC, constraints: {timeoutMs: defaultTimeoutMs}}, the key
#      on curl's stdin (-H @-), never on the command line, curl --max-time maxTimeoutMs/1000 + 15;
#   2. right after it, GET /v1/explain/{queryId} (only for HTTP 200 with a well-formed queryId;
#      the explain record is principal-scoped and expires after 24 h);
#   3. for each of the first maxEvidenceReadsPerQuery IDs of answer.evidenceIds, in order,
#      GET /v1/evidence/{id}?bundleId={answer.evidenceBundleId}, started at most
#      evidenceReadsPerSecond per second (start to start). The API's own link (links.explain,
#      links.evidence[]) is used when, after host relativization, it is exactly the path built from
#      the validated IDs; any other link is never followed (response data is untrusted), and the
#      path is built from the IDs instead (linkUsed false). IDs are checked against the core
#      grammars first (queryId qry-[0-9A-Za-z][0-9A-Za-z-]{0,63}, evidence ID ev-<64 hex>, bundle
#      bundle-<64 hex>); a malformed one is recorded as skipped and never put into a URL;
#   4. the pause (pauseBetweenQuestionsSeconds) before the next question.
#   Read requests (explain, evidence) have curl --max-time SC_QS_READ_MAX_SECONDS (15 s, as the
#   smoke test's E1 and X1). Every request has curl --max-filesize SC_QS_BODY_MAX_BYTES. No new question starts once the deadline (maxDurationMinutes from
#   the run start) is reached or would be reached by the pause; no evidence read starts past the
#   deadline either (each is recorded as skipped). An HTTP 401 or 403 from any call stops the
#   loop at once (exit 3): the key is not accepted or lacks query:write, explain:read or
#   evidence:read, so every further call would fail the same way. Every other HTTP failure
#   (4xx, 5xx, 429, a curl timeout) is recorded and the loop goes on with the next step.
#
# Raw files written by sc_qs_run into the raw directory (run-experiment.sh adds run-record.json,
# questions.json, bedrock-quotas.json and cloudwatch.json; every file's sha256 is in
# run-record.json metricLocations.rawFiles):
#   requests.csv      SC_EXPERIMENT_QUERY_SET_CSV_HEADER: query-load's eleven columns plus
#                     question_id, one line per POST /v1/query; level and client are 1, seq is the
#                     question's ordinal (1-based) in questions.json.
#   responses.jsonl   one line per POST /v1/query: {questionId, httpStatus, bodyKind, body}
#   explain.jsonl     one line per question sent: {questionId, queryId, httpStatus, curlExit,
#                     startEpochMs, endEpochMs, latencyMs, linkUsed, skipped, bodyKind, body}
#   evidence.jsonl    one line per evidence ID within maxEvidenceReadsPerQuery: {questionId,
#                     queryId, bundleId, ordinal, evidenceId, httpStatus, curlExit, startEpochMs,
#                     endEpochMs, latencyMs, linkUsed, skipped, bodyKind, body}; ordinal is the
#                     1-based position in answer.evidenceIds; IDs beyond the cap get no line (they
#                     are counted in the summary)
#   httpStatus is the integer status, or null when curl got no HTTP reply (curlExit then says
#   why) or the call was skipped (skipped then names the reason; otherwise skipped is null).
#   httpStatus is the status curl reported, also when curl then ended the transfer (curlExit 28
#   for --max-time, 63 for --max-filesize): a reply is complete only with httpStatus 200 AND
#   curlExit 0 (sc_qs_ok), and only such a reply counts in the summary's *Http200 counters and is
#   followed by explain and evidence reads. queryId is null in explain and evidence lines when the
#   query response had no well-formed queryId.
#   bodyKind: "json" (body is the parsed JSON reply), "text" (a non-JSON reply, body is its first
#   SC_QS_TEXT_MAX_CHARS code points), "empty" (no body bytes), "omitted" (a reply above
#   SC_QS_BODY_MAX_BYTES; body null, bodyBytes its size) or "none" (no request was made).
#   Response bodies are kept (human decision-20). Host policy api-host-relativized-v1: in every
#   string and object key of a body, each "http(s)://<API host>[:port]" prefix is removed (an
#   absolute link becomes the relative path the API also serves) and each other occurrence of the
#   API host is replaced by "<api-host>", case-insensitively, before anything is written (a
#   non-JSON body is rewritten before it is cut to SC_QS_TEXT_MAX_CHARS); so the
#   query-set leak scan (sc_qs_raw_leaks) never finds the operator's own host, which it refuses.
# Summary (sc_qs_run's <summary file>, recorded as runIds.querySet): schema query-set-summary-v1,
#   questionsPlanned, questionsSent, questionsNotSent, notSentQuestionIds, deadlineReached,
#   stoppedOnAuthFailure, queryHttp200, explainRequested, explainHttp200, evidenceIdsListed,
#   evidenceReadsRequested, evidenceHttp200, evidenceSkippedByCap, evidenceSkippedByDeadline,
#   evidenceSkippedMalformed, bodiesWithApiHost (bodies in which the host was relativized or
#   replaced), the loop parameters, and hostPolicy.
# ---------------------------------------------------------------------------------------------
# shellcheck disable=SC2034 # used by scripts/run-experiment.sh and the self-tests
SC_EXPERIMENT_QUESTION_SET_SCHEMA="scholarchain-question-set-v1"
SC_EXPERIMENT_QUESTION_SET_MAX_BYTES=65536
# shellcheck disable=SC2034
SC_EXPERIMENT_QUERY_SET_CSV_HEADER="${SC_EXPERIMENT_REQUESTS_CSV_HEADER},question_id"
SC_QS_READ_MAX_SECONDS=15
SC_QS_BODY_MAX_BYTES=$((4 * 1024 * 1024))
SC_QS_TEXT_MAX_CHARS=4096
SC_QS_HOST_POLICY="api-host-relativized-v1"
# jq regular expressions (Oniguruma, Perl syntax): \A and \z anchor the whole string; $ would also
# match before a final newline (review-report-38 findings 1 and 3).
SC_EXPERIMENT_QUESTION_ID_RE='\A[a-z0-9][a-z0-9_-]{0,63}\z'
SC_QS_QUERY_ID_RE='\Aqry-[0-9A-Za-z][0-9A-Za-z-]{0,63}\z'
SC_QS_EVIDENCE_ID_RE='\Aev-[0-9a-f]{64}\z'
SC_QS_BUNDLE_ID_RE='\Abundle-[0-9a-f]{64}\z'
# State of one sc_qs_http call (read by sc_qs_run).
QS_BASE=""
QS_CODE="000"
QS_RC=0
QS_T0=0
QS_T1=0

# sc_experiment_questions_errors <file> <expected sha256> <expected count>: one reason per line;
# nothing when the question set is valid. Purely local; prints no question text.
sc_experiment_questions_errors() {
  local file="$1" want_sum="$2" want_n="$3" size sum
  if [[ -L "$file" || ! -f "$file" ]]; then
    echo "the question set ${file##*/} is missing or a symbolic link"
    return 0
  fi
  size="$(wc -c <"$file" | tr -d ' ')"
  if ((size > SC_EXPERIMENT_QUESTION_SET_MAX_BYTES)); then
    echo "the question set is ${size} bytes, above the bound of ${SC_EXPERIMENT_QUESTION_SET_MAX_BYTES}"
    return 0
  fi
  sum="$(sc_sha256 "$file")"
  [[ "$sum" == "$want_sum" ]] || echo "sha256 of the question set (${sum}) differs from parameters.questionsSha256 (${want_sum})"
  if ! jq -e . "$file" >/dev/null 2>&1; then
    echo "the question set is not valid JSON"
    return 0
  fi
  jq -r --arg schema "$SC_EXPERIMENT_QUESTION_SET_SCHEMA" --arg n "$want_n" --arg idre "$SC_EXPERIMENT_QUESTION_ID_RE" '
    def badcp: . < 32 or (. >= 127 and . <= 159) or . == 8232 or . == 8233
      or (. >= 8234 and . <= 8238) or (. >= 8294 and . <= 8297);
    if type != "object" then "the question set is not a JSON object" else
      ((keys - ["schemaVersion", "questions"])[] | "unknown top-level key of the question set: \(.)"),
      ((["schemaVersion", "questions"] - keys)[] | "missing key of the question set: \(.)"),
      (if .schemaVersion == $schema then empty else "the question set schemaVersion must be \($schema)" end),
      (if (.questions | type) != "array" then "questions must be an array"
       else
         (if (.questions | length) == ($n | tonumber? // -1) then empty
          else "the question set has \(.questions | length) questions, parameters.questionCount is \($n)" end),
         (if (.questions | length) >= 1 and (.questions | length) <= 40 then empty else "the question set must hold 1-40 questions" end),
         (.questions | to_entries[] | .key as $i | .value as $q | "questions[\($i)]" as $at
          | if ($q | type) != "object" then "\($at) is not an object" else
              ((($q | keys) - ["questionId", "question"])[] | "\($at) has an unknown key: \(.)"),
              ((["questionId", "question"] - ($q | keys))[] | "\($at) lacks \(.)"),
              (if ($q.questionId | type) == "string" and ($q.questionId | test($idre)) then empty
               else "\($at).questionId must be 1-64 characters of [a-z0-9_-] starting with [a-z0-9]" end),
              (if ($q.question | type) != "string" then "\($at).question must be a string"
               else
                 ($q.question) as $t
                 | (if ($t | length) >= 1 and ($t | length) <= 500 then empty else "\($at).question must be 1-500 code points" end),
                   (if ($t | test("[^ ]")) then empty else "\($at).question must not be only spaces" end),
                   (if any($t | explode[]; badcp) then "\($at).question holds a control, line-separator or bidirectional-control character" else empty end),
                   (if ($t | test("://|`|\\$\\(|\\\\")) then "\($at).question must not contain \"://\", a backquote, $( or a backslash" else empty end)
               end)
            end),
         ([.questions[] | objects | .questionId | strings] | group_by(.) | map(select(length > 1) | .[0])[]
          | "questionId \(.) is not unique")
       end)
    end' "$file"
}

# sc_experiment_require_questions <file> <expected sha256> <expected count>: exit 25 with every
# reason when the question set is invalid.
sc_experiment_require_questions() {
  local errors line
  errors="$(sc_experiment_questions_errors "$1" "$2" "$3")"
  if [[ -n "$errors" ]]; then
    while IFS= read -r line; do printf '    question set error: %s\n' "$line" >&2; done <<<"$errors"
    sc_die 25 "the question set ${1#"$SC_REPO_ROOT"/} is refused ($(wc -l <<<"$errors" | tr -d ' ') reason(s) above)"
  fi
}

# sc_qs_now_ms, sc_qs_sleep_ms <ms>: the loop's clock and pause (the self-test replaces both with
# a simulated clock, so pacing and the deadline are checked without waiting).
sc_qs_now_ms() { date -u +%s%3N; }
sc_qs_sleep_ms() {
  (($1 > 0)) || return 0
  sleep "$(printf '%d.%03d' $(($1 / 1000)) $(($1 % 1000)))"
}

# sc_qs_api_host <base url>: the lower-case host of an https://<host>[:port] base URL.
sc_qs_api_host() {
  local h="${1#https://}"
  h="${h%%/*}"
  h="${h%%:*}"
  [[ "$h" =~ ^[A-Za-z0-9.-]{1,253}$ ]] || return 1
  printf '%s\n' "${h,,}"
}

# sc_qs_http <method> <path> <body file or -> <max seconds> <out file>: one API call to
# ${QS_BASE}<path>, the bearer key from SCHOLARCHAIN_EXPERIMENT_API_KEY on curl's stdin (never an
# argument). Sets QS_CODE (3 digits, 000 without a reply), QS_RC (curl's exit) and QS_T0/QS_T1
# (epoch ms). Never fails; the reply body is in <out file>.
sc_qs_http() {
  local method="$1" path="$2" body="$3" max="$4" out="$5"
  # --max-filesize: curl refuses a reply above SC_QS_BODY_MAX_BYTES (exit 63) when its size is
  # announced, and newer curl versions also stop a transfer that grows past it; sc_qs_line's
  # "omitted" rule stays as the backstop for a curl that writes more.
  local -a args=(-sS -o "$out" -w '%{http_code}' --connect-timeout 10 --max-time "$max"
    --max-filesize "$SC_QS_BODY_MAX_BYTES" -X "$method")
  [[ "$body" == "-" ]] || args+=(-H 'Content-Type: application/json' --data-binary "@${body}")
  : >"$out"
  QS_RC=0
  QS_T0="$(sc_qs_now_ms)"
  QS_CODE="$(printf 'Authorization: Bearer %s\n' "${SCHOLARCHAIN_EXPERIMENT_API_KEY:-}" |
    curl "${args[@]}" -H @- "${QS_BASE}${path}" 2>/dev/null)" || QS_RC=$?
  QS_T1="$(sc_qs_now_ms)"
  [[ "$QS_CODE" =~ ^[0-9]{3}$ ]] || QS_CODE="000"
}

# sc_qs_status_json: QS_CODE as a JSON value (null for 000).
sc_qs_status_json() {
  if [[ "$QS_CODE" == "000" ]]; then echo null; else echo "$((10#$QS_CODE))"; fi
}

# sc_qs_timing_json: {httpStatus, curlExit, startEpochMs, endEpochMs, latencyMs} of the last call.
sc_qs_timing_json() {
  jq -nc --argjson s "$(sc_qs_status_json)" --argjson rc "$QS_RC" --argjson t0 "$QS_T0" --argjson t1 "$QS_T1" \
    '{httpStatus:$s, curlExit:$rc, startEpochMs:$t0, endEpochMs:$t1, latencyMs:($t1 - $t0)}'
}

# sc_qs_line <meta JSON object> <reply file or -> <API host>: one compact JSONL line, meta plus
# bodyKind and body, the body read from the file (never passed as an argument, so its size is not
# bounded by the argument limit) with the host policy applied (see the section header).
sc_qs_line() {
  local meta="$1" resp="$2" host="$3" bytes hre
  if [[ "$resp" == "-" ]]; then
    jq -nc --argjson m "$meta" '$m + {bodyKind:"none", body:null}'
    return
  fi
  bytes="$(wc -c <"$resp" | tr -d ' ')" || return 1
  if ((bytes > SC_QS_BODY_MAX_BYTES)); then
    jq -nc --argjson m "$meta" --argjson n "$bytes" '$m + {bodyKind:"omitted", bodyBytes:$n, body:null}'
    return
  fi
  # The host holds only [a-z0-9.-]; its dots are escaped for the regular expression.
  hre="${host//./\\.}"
  jq -nc --argjson m "$meta" --rawfile raw "$resp" --arg hre "$hre" --argjson cap "$SC_QS_TEXT_MAX_CHARS" '
    def scrub: if $hre == "" then . else gsub("https?://" + $hre + "(:[0-9]{1,5})?"; ""; "i") | gsub($hre; "<api-host>"; "i") end;
    def clean: walk(if type == "string" then scrub elif type == "object" then with_entries(.key |= scrub) else . end);
    # A non-JSON body is scrubbed BEFORE it is cut, so a host that straddles the cut can never
    # leave a prefix the leak scan does not match (review-report-38 finding 4).
    (if ($raw | test("\\A\\s*\\z")) then {k: "empty", b: null}
     else (try {k: "json", b: ($raw | fromjson)} catch {k: "text", b: ($raw | scrub | .[0:$cap])}) end) as $x
    | $m + {bodyKind: $x.k, body: ($x.b | clean)}'
}

# sc_qs_extract <response line file>: the IDs and links of one query response line (after the host
# policy), unit-separator (0x1F) delimited: first "<queryId>␟<bundleId>␟<explain link>", then one
# "<ordinal>␟<evidenceId>␟<evidence link>" per entry of answer.evidenceIds. A malformed ID, and a
# link that is not exactly the path built from the validated IDs, is printed as an empty field.
sc_qs_extract() {
  jq -r --arg qre "$SC_QS_QUERY_ID_RE" --arg ere "$SC_QS_EVIDENCE_ID_RE" --arg bre "$SC_QS_BUNDLE_ID_RE" '
    def ok($re): type == "string" and test($re);
    (.body | if type == "object" then . else {} end) as $o
    | ($o.queryId | if ok($qre) then . else "" end) as $q
    | ($o.answer | if type == "object" then . else {} end) as $a
    | ($a.evidenceBundleId | if ok($bre) then . else "" end) as $b
    | ($o.links | if type == "object" then . else {} end) as $l
    | ([$l.evidence | if type == "array" then .[] else empty end | strings]) as $evl
    | (if $q != "" and $l.explain == "/v1/explain/\($q)" then $l.explain else "" end) as $xl
    | ([$q, $b, $xl] | join("\u001f")),
      (($a.evidenceIds | if type == "array" then . else [] end) | to_entries[]
       | (.value | if ok($ere) then . else "" end) as $e
       | (if $e != "" and $b != "" then "/v1/evidence/\($e)?bundleId=\($b)" else "" end) as $want
       | [(.key + 1 | tostring), $e, (if $want != "" and any($evl[]; . == $want) then $want else "" end)] | join("\u001f"))' "$1"
}

# sc_qs_auth_failed: true when the last call got HTTP 401 or 403.
sc_qs_auth_failed() { [[ "$QS_CODE" == "401" || "$QS_CODE" == "403" ]]; }

# sc_qs_ok: true when the last call got HTTP 200 AND curl exited 0. curl reports the status of the
# headers even when --max-time or --max-filesize ends the transfer mid-body (exit 28 or 63), so a
# 200 alone can carry a truncated body (review-report-38 finding 5). Only a complete 200 counts in
# the summary's *Http200 counters and the FAILED rule, and only it is followed by explain and
# evidence reads; the raw lines keep httpStatus and curlExit as received.
sc_qs_ok() { [[ "$QS_CODE" == "200" && "$QS_RC" == "0" ]]; }

# sc_qs_run <questions.json> <raw dir> <work dir> <base url> <timeoutMs> <query curl max s>
#           <pause s> <max evidence reads> <evidence reads per s> <deadline epoch s> <summary file>
# The query-set loop (see the section header). Writes requests.csv, responses.jsonl,
# explain.jsonl and evidence.jsonl into <raw dir> and the summary JSON into <summary file>.
# Returns 0 when the loop ran to its end or to the deadline, 3 when it stopped on an HTTP 401 or
# 403 (the summary and the raw files are still written), 1 on a local failure (jq, a write).
# Every command checks its own result: callers run it as `sc_qs_run ... || rc=$?`, where set -e
# is not in force.
sc_qs_run() {
  local qfile="$1" raw="$2" work="$3" base="$4" tmo="$5" qmax="$6" pause="$7" cap="$8" rate="$9"
  local deadline="${10}" sumout="${11}"
  local host n i k interval qid question resp line qapi bundle xlink ord ev elink path meta outcome qref
  local sent=0 q200=0 x_req=0 x200=0 ev_listed=0 ev_req=0 ev200=0 cut_cap=0 cut_deadline=0 malformed=0 host_bodies=0
  local deadline_hit=false auth_stop=false last_ev_start="" now wait listed skip link_used
  local -a ids=() entries=()
  QS_BASE="$base"
  host="$(sc_qs_api_host "$base")" || return 1
  # The IDs are read one by one by index, each checked against the grammar again (with \A...\z),
  # so a value with a line break can never split into two IDs and shift the others
  # (review-report-38 finding 1); their count must equal the number of questions.
  n="$(jq -r '.questions | if type == "array" then length else -1 end' "$qfile")" || return 1
  [[ "$n" =~ ^[0-9]+$ ]] && ((n > 0 && rate > 0)) || return 1
  for ((i = 0; i < n; i++)); do
    qid="$(jq -r --argjson i "$i" --arg re "$SC_EXPERIMENT_QUESTION_ID_RE" \
      '.questions[$i].questionId | if type == "string" and test($re) then . else error("malformed questionId") end' "$qfile")" || return 1
    ids+=("$qid")
  done
  ((${#ids[@]} == n)) || return 1
  interval=$((1000 / rate))
  resp="${work}/qs-reply"
  line="${work}/qs-line.json"
  printf '%s\n' "$SC_EXPERIMENT_QUERY_SET_CSV_HEADER" >"${raw}/requests.csv" || return 1
  : >"${raw}/responses.jsonl" || return 1
  : >"${raw}/explain.jsonl" || return 1
  : >"${raw}/evidence.jsonl" || return 1

  for ((i = 0; i < n; i++)); do
    qid="${ids[i]}"
    if ((i > 0)); then
      now="$(sc_qs_now_ms)" || return 1
      if (((now + pause * 1000) / 1000 >= deadline)); then
        deadline_hit=true
        sc_warn "maxDurationMinutes would be reached by the pause; question $((i + 1)) of ${n} and later not asked"
        break
      fi
      sc_qs_sleep_ms $((pause * 1000))
    fi
    now="$(sc_qs_now_ms)" || return 1
    if ((now / 1000 >= deadline)); then
      deadline_hit=true
      sc_warn "maxDurationMinutes reached; question $((i + 1)) of ${n} and later not asked"
      break
    fi
    sc_run_step "query-set: question $((i + 1))/${n} ${qid}"

    # 1. The query (the text only through jq --arg). The text of the same index as the ID; a
    #    non-string or empty question is a local failure (the gate already refuses both).
    question="$(jq -r --argjson i "$i" '.questions[$i].question | if type == "string" and length > 0 then . else error("malformed question") end' "$qfile")" || return 1
    [[ -n "$question" ]] || return 1
    jq -n --arg q "$question" --argjson t "$tmo" '{question:$q, mode:"SYNC", constraints:{timeoutMs:$t}}' >"${work}/qs-query.json" || return 1
    sc_qs_http POST /v1/query "${work}/qs-query.json" "$qmax" "$resp"
    sent=$((sent + 1))
    ! sc_qs_ok || q200=$((q200 + 1))
    if grep -qiF -- "$host" "$resp" 2>/dev/null; then host_bodies=$((host_bodies + 1)); fi
    qref="$(jq -r '.queryId // .error.code // empty' "$resp" 2>/dev/null | tr -cd 'A-Za-z0-9_-' | cut -c1-128 || true)"
    outcome="$(sc_experiment_answer_outcome "$resp")"
    printf '1,1,%s,%s,%s,%s,%s,%s,%s,%s,%s\n' "$((i + 1))" "$QS_T0" "$QS_T1" "$((QS_T1 - QS_T0))" "$QS_CODE" "$QS_RC" \
      "$qref" "$outcome" "$qid" >>"${raw}/requests.csv" || return 1
    meta="$(jq -nc --arg q "$qid" --argjson s "$(sc_qs_status_json)" '{questionId:$q, httpStatus:$s}')" || return 1
    sc_qs_line "$meta" "$resp" "$host" >"$line" || return 1
    cat -- "$line" >>"${raw}/responses.jsonl" || return 1
    if sc_qs_auth_failed; then
      auth_stop=true
      break
    fi

    # 2. The explain record, right after the query.
    qapi=""
    bundle=""
    xlink=""
    entries=()
    if sc_qs_ok; then
      mapfile -t entries < <(sc_qs_extract "$line") || return 1
      IFS=$'\x1f' read -r qapi bundle xlink <<<"${entries[0]:-}" || true
      entries=("${entries[@]:1}")
      # Checked again in bash (POSIX ERE: $ is the end of the string) before any URL is built.
      [[ "$qapi" =~ ^qry-[0-9A-Za-z][0-9A-Za-z-]{0,63}$ ]] || qapi=""
      [[ "$bundle" =~ ^bundle-[0-9a-f]{64}$ ]] || bundle=""
      [[ -n "$qapi" && "$xlink" == "/v1/explain/${qapi}" ]] || xlink=""
    fi
    if [[ -n "$qapi" ]]; then
      path="${xlink:-/v1/explain/${qapi}}"
      link_used=false
      [[ -z "$xlink" ]] || link_used=true
      sc_qs_http GET "$path" - "$SC_QS_READ_MAX_SECONDS" "$resp"
      x_req=$((x_req + 1))
      ! sc_qs_ok || x200=$((x200 + 1))
      if grep -qiF -- "$host" "$resp" 2>/dev/null; then host_bodies=$((host_bodies + 1)); fi
      meta="$(jq -nc --arg q "$qid" --arg id "$qapi" --argjson t "$(sc_qs_timing_json)" --argjson l "$link_used" \
        '{questionId:$q, queryId:$id} + $t + {linkUsed:$l, skipped:null}')" || return 1
      sc_qs_line "$meta" "$resp" "$host" >>"${raw}/explain.jsonl" || return 1
      if sc_qs_auth_failed; then
        auth_stop=true
        break
      fi
    else
      if sc_qs_ok; then
        skip="no well-formed queryId in the query response"
      elif [[ "$QS_CODE" == "200" ]]; then
        skip="query HTTP 200 with curl exit ${QS_RC} (incomplete reply)"
      else
        skip="query HTTP ${QS_CODE}"
      fi
      meta="$(jq -nc --arg q "$qid" --arg s "$skip" '{questionId:$q, queryId:null, httpStatus:null, curlExit:null,
        startEpochMs:null, endEpochMs:null, latencyMs:null, linkUsed:false, skipped:$s}')" || return 1
      sc_qs_line "$meta" - "$host" >>"${raw}/explain.jsonl" || return 1
    fi

    # 3. The evidence of the answer, at most cap IDs, paced start to start.
    listed="${#entries[@]}"
    ev_listed=$((ev_listed + listed))
    if ((listed > cap)); then
      cut_cap=$((cut_cap + listed - cap))
      entries=("${entries[@]:0:cap}")
    fi
    for ((k = 0; k < ${#entries[@]}; k++)); do
      IFS=$'\x1f' read -r ord ev elink <<<"${entries[k]}" || true
      [[ "$ord" =~ ^[0-9]{1,6}$ ]] || return 1
      [[ "$ev" =~ ^ev-[0-9a-f]{64}$ ]] || ev=""
      [[ -n "$ev" && -n "$bundle" && "$elink" == "/v1/evidence/${ev}?bundleId=${bundle}" ]] || elink=""
      skip=""
      if [[ -z "$ev" ]]; then
        skip="malformed evidence ID"
        malformed=$((malformed + 1))
      elif [[ -z "$bundle" ]]; then
        skip="no well-formed evidenceBundleId in the query response"
        malformed=$((malformed + 1))
      else
        if [[ -n "$last_ev_start" ]]; then
          now="$(sc_qs_now_ms)" || return 1
          wait=$((last_ev_start + interval - now))
          sc_qs_sleep_ms "$wait"
        fi
        now="$(sc_qs_now_ms)" || return 1
        if ((now / 1000 >= deadline)); then
          skip="maxDurationMinutes reached"
          deadline_hit=true
          cut_deadline=$((cut_deadline + 1))
        fi
      fi
      if [[ -n "$skip" ]]; then
        meta="$(jq -nc --arg q "$qid" --arg id "$qapi" --arg b "$bundle" --argjson o "$ord" --arg e "$ev" --arg s "$skip" \
          '{questionId:$q, queryId:(if $id == "" then null else $id end), bundleId:(if $b == "" then null else $b end), ordinal:$o,
            evidenceId:(if $e == "" then null else $e end), httpStatus:null, curlExit:null, startEpochMs:null,
            endEpochMs:null, latencyMs:null, linkUsed:false, skipped:$s}')" || return 1
        sc_qs_line "$meta" - "$host" >>"${raw}/evidence.jsonl" || return 1
        continue
      fi
      path="${elink:-/v1/evidence/${ev}?bundleId=${bundle}}"
      link_used=false
      [[ -z "$elink" ]] || link_used=true
      sc_qs_http GET "$path" - "$SC_QS_READ_MAX_SECONDS" "$resp"
      last_ev_start="$QS_T0"
      ev_req=$((ev_req + 1))
      ! sc_qs_ok || ev200=$((ev200 + 1))
      if grep -qiF -- "$host" "$resp" 2>/dev/null; then host_bodies=$((host_bodies + 1)); fi
      meta="$(jq -nc --arg q "$qid" --arg id "$qapi" --arg b "$bundle" --argjson o "$ord" --arg e "$ev" \
        --argjson t "$(sc_qs_timing_json)" --argjson l "$link_used" \
        '{questionId:$q, queryId:(if $id == "" then null else $id end), bundleId:$b, ordinal:$o, evidenceId:$e} + $t + {linkUsed:$l, skipped:null}')" || return 1
      sc_qs_line "$meta" "$resp" "$host" >>"${raw}/evidence.jsonl" || return 1
      if sc_qs_auth_failed; then
        auth_stop=true
        break 2
      fi
    done
  done

  rm -f -- "$resp" "$line" "${work}/qs-query.json"
  jq -n --argjson planned "$n" --argjson sent "$sent" --argjson dl "$deadline_hit" --argjson auth "$auth_stop" \
    --argjson q200 "$q200" --argjson xr "$x_req" --argjson x200 "$x200" --argjson el "$ev_listed" --argjson er "$ev_req" \
    --argjson e200 "$ev200" --argjson cc "$cut_cap" --argjson cd "$cut_deadline" --argjson mf "$malformed" \
    --argjson hb "$host_bodies" --argjson pause "$pause" --argjson cap "$cap" --argjson rate "$rate" \
    --argjson qmax "$qmax" --argjson rmax "$SC_QS_READ_MAX_SECONDS" --arg policy "$SC_QS_HOST_POLICY" \
    '{schemaVersion:"query-set-summary-v1", questionsPlanned:$planned, questionsSent:$sent,
      questionsNotSent:($planned - $sent), notSentQuestionIds:$ARGS.positional[$sent:],
      deadlineReached:$dl, stoppedOnAuthFailure:$auth, queryHttp200:$q200,
      explainRequested:$xr, explainHttp200:$x200, evidenceIdsListed:$el, evidenceReadsRequested:$er,
      evidenceHttp200:$e200, evidenceSkippedByCap:$cc, evidenceSkippedByDeadline:$cd,
      evidenceSkippedMalformed:$mf, bodiesWithApiHost:$hb, hostPolicy:$policy,
      parameters:{pauseBetweenQuestionsSeconds:$pause, maxEvidenceReadsPerQuery:$cap,
        evidenceReadsPerSecond:$rate, queryCurlMaxSeconds:$qmax, readCurlMaxSeconds:$rmax}}' \
    --args "${ids[@]}" >"$sumout" || return 1
  if $auth_stop; then return 3; fi
  return 0
}

# sc_qs_failure_reason <sc_qs_run exit code> <summary file>: the reason a query-set run is FAILED,
# or nothing when it is not. FAILED: a local failure of the loop (exit other than 0 and 3), an
# HTTP 401 or 403 (exit 3), no question sent, or no POST /v1/query answered with a complete HTTP
# 200 (sc_qs_ok: status 200 and curl exit 0; every
# question failed: the run measures nothing). A run with some failed questions is not FAILED;
# the failures are in requests.csv and the summary.
sc_qs_failure_reason() {
  local rc="$1" sum="$2"
  case "$rc" in
    0) ;;
    3)
      jq -r '"HTTP 401 or 403 from the API: the experiment key is not accepted or lacks query:write, explain:read or evidence:read; the loop stopped after \(.questionsSent) of \(.questionsPlanned) questions"' "$sum" 2>/dev/null ||
        echo "HTTP 401 or 403 from the API; the loop stopped"
      return 0
      ;;
    *)
      echo "the query-set loop failed locally (exit ${rc})"
      return 0
      ;;
  esac
  jq -r 'if (.questionsSent | type) != "number" then "the query-set summary is unreadable"
    elif .questionsSent == 0 then "no question was sent (maxDurationMinutes was reached before the first question)"
    elif .queryHttp200 == 0 then "no question got a complete HTTP 200 reply (curl exit 0) from POST /v1/query (\(.questionsSent) sent); the run measures nothing"
    else empty end' "$sum" 2>/dev/null || echo "the query-set summary is unreadable"
}

# sc_qs_leaks <base dir> <API host> <file...>: true (0) when any file holds the experiment API key
# (SCHOLARCHAIN_EXPERIMENT_API_KEY, when set), the API host (case-insensitive), an IPv4 CIDR
# (a.b.c.d/n), or an address of TF_VAR_ingress_allowed_cidrs (when set; found by
# sc_ingress_address_locations of scripts/lib/ingress.sh, the only reader of that variable, which
# the caller must have sourced: otherwise the location "ingress-address-scan:unavailable" is
# reported, fail closed); prints the locations as
# "<path relative to base dir>:<line>" separated by spaces, never the matching text. Fails closed:
# a file that cannot be read is a location (":unreadable"). False (1) when every file is clean.
# The key and the addresses reach grep through a process substitution, never as arguments.
sc_qs_leaks() {
  local base="$1" host="$2" f l
  shift 2
  local -a files=("$@") locs=()
  ((${#files[@]} > 0)) || return 1
  for f in "${files[@]}"; do
    if [[ ! -f "$f" || ! -r "$f" ]]; then locs+=("${f#"$base"/}:unreadable"); fi
  done
  while IFS= read -r l; do
    [[ -n "$l" ]] && locs+=("${l#"$base"/}")
  done < <(
    {
      if [[ -n "${SCHOLARCHAIN_EXPERIMENT_API_KEY:-}" ]]; then
        grep -FHna -f <(printf '%s\n' "$SCHOLARCHAIN_EXPERIMENT_API_KEY") -- "${files[@]}" 2>/dev/null | cut -d: -f1,2
      fi
      if [[ -n "$host" ]]; then
        grep -iFHna -- "$host" "${files[@]}" 2>/dev/null | cut -d: -f1,2
      fi
      grep -EHna -- '(^|[^0-9.])[0-9]{1,3}(\.[0-9]{1,3}){3}/[0-9]{1,2}([^0-9]|$)' "${files[@]}" 2>/dev/null | cut -d: -f1,2
      # The ingress addresses: only scripts/lib/ingress.sh reads that variable
      # (test-ingress-cidrs.sh). run-experiment.sh sources it; without it the scan fails closed.
      if declare -F sc_ingress_address_locations >/dev/null; then
        sc_ingress_address_locations "${files[@]}"
      else
        printf '%s\n' "ingress-address-scan:unavailable"
      fi
    } | LC_ALL=C sort -u
  )
  ((${#locs[@]} > 0)) || return 1
  for l in "${locs[@]}"; do printf '%s ' "$l"; done
  return 0
}

# sc_qs_raw_leaks <raw dir> <API host>: sc_qs_leaks over every raw file except run-record.json
# and its partial file (the record is checked on its own after it is written).
sc_qs_raw_leaks() {
  local raw="$1" host="$2" f
  local -a scan_files=()
  while IFS= read -r -d '' f; do scan_files+=("$f"); done < <(
    find "$raw" -type f ! -name run-record.json ! -name .run-record.json.partial -print0 | LC_ALL=C sort -z
  )
  sc_qs_leaks "$raw" "$host" "${scan_files[@]}"
}

# ---------------------------------------------------------------------------------------------
# Leak scans of a FAILED run (review-report-38 finding 2). run-experiment.sh's fail_run and its
# run-guard writer record_failed run the success path's scans before every FAILED record, so a
# failed run's raw files (a query-set run keeps response bodies) are never handed over for commit
# unscanned. A hit's locations (never the text) go into the reason, and the final message then
# says the human decides before committing, instead of "commit them".
# ---------------------------------------------------------------------------------------------

# sc_experiment_failed_leaks <raw dir> <kind> <API host or "">: the locations of
# sc_experiment_raw_leaks, plus sc_qs_raw_leaks for kind query-set, space-separated, or nothing
# when the raw files are clean or the directory does not exist. Never fails.
sc_experiment_failed_leaks() {
  local raw="$1" kind="$2" host="$3" out="" l
  [[ -n "$raw" && -d "$raw" ]] || return 0
  if l="$(sc_experiment_raw_leaks "$raw")"; then out+="$l"; fi
  if [[ "$kind" == "query-set" ]] && l="$(sc_qs_raw_leaks "$raw" "$host")"; then out+="$l"; fi
  printf '%s' "$out"
}

# sc_experiment_record_leaks <run-record.json> <kind> <API host or "">: prints "run-record.json "
# when the written record holds secret-like text (SC_LEAK_PATTERNS) or, for query-set, a value
# sc_qs_leaks refuses; nothing otherwise (also when the record does not exist). Never fails.
sc_experiment_record_leaks() {
  local rec="$1" kind="$2" host="$3"
  [[ -f "$rec" ]] || return 0
  if sc_leak_scan "$rec"; then
    printf 'run-record.json '
  elif [[ "$kind" == "query-set" ]] && sc_qs_leaks "$(dirname "$rec")" "$host" "$rec" >/dev/null; then
    printf 'run-record.json '
  fi
  return 0
}

# sc_experiment_leak_note <locations>: the text appended to a FAILED reason for leak-scan hits.
sc_experiment_leak_note() {
  printf '; the leak scan of the raw results found secret-like text or a refused value at %s (the text is not printed): the human decides before committing' "${1% }"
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
# Set by the writer when its leak scans found something (locations only, never text); the guard's
# final message then says the human decides before committing (review-report-38 finding 2).
SC_RUN_LEAK_HITS=""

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
  # The guard's own reason has a private name: a writer that assigns `reason` (run-experiment.sh
  # record_failed appends the leak-scan note to it) must not change, through bash's dynamic
  # scoping, the text printed below, which names the hits once on its own (review-report-39).
  local rc=$? pid dir _sc_guard_reason
  trap - EXIT INT TERM HUP
  set +e
  for pid in "${SC_RUN_PIDS[@]}"; do kill "$pid" 2>/dev/null; done
  for pid in "${SC_RUN_PIDS[@]}"; do wait "$pid" 2>/dev/null; done
  for dir in "${SC_RUN_TMPDIRS[@]}"; do
    [[ -z "$dir" || ! -d "$dir" ]] || rm -rf -- "$dir"
  done
  if [[ "$SC_RUN_ACTIVE" == "true" && "$SC_RUN_RECORDED" != "true" ]]; then
    if [[ -n "$SC_RUN_SIGNAL" ]]; then
      _sc_guard_reason="interrupted by signal ${SC_RUN_SIGNAL} during step: ${SC_RUN_STEP}"
    else
      _sc_guard_reason="unplanned exit (exit code ${rc}) during step: ${SC_RUN_STEP}"
    fi
    if [[ -n "$SC_RUN_WRITER" ]] && "$SC_RUN_WRITER" "$_sc_guard_reason"; then
      if [[ -n "$SC_RUN_LEAK_HITS" ]]; then
        printf 'ERROR [%s] %s; run-record.json written with status FAILED; the leak scan found secret-like text or a refused value at %s (the text is not printed): the human decides how to handle them before anything is committed\n' "$SC_NAME" "$_sc_guard_reason" "${SC_RUN_LEAK_HITS% }" >&2
      else
        printf 'ERROR [%s] %s; run-record.json written with status FAILED (commit it; failed runs are never discarded)\n' "$SC_NAME" "$_sc_guard_reason" >&2
      fi
    else
      printf 'ERROR [%s] %s; run-record.json could NOT be written: record the run by hand\n' "$SC_NAME" "$_sc_guard_reason" >&2
    fi
    sc_result "FAIL exit=72 ${_sc_guard_reason}" >&2
    exit 72
  fi
  exit "$rc"
}
