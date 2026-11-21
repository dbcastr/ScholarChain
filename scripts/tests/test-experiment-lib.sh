#!/usr/bin/env bash
# Offline self-tests of the experiment manifest contract (scripts/lib/experiment.sh), which
# scripts/run-experiment.sh enforces before any approval, AWS or HTTP step. Owner: infra-engineer.
# Sources the library only; never executes the gated script.
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
sc_t_isolate
sc_t_tmp
SC_NAME="test-experiment-lib"
# shellcheck source=scripts/lib/common.sh
source "${SC_T_REPO}/scripts/lib/common.sh"
# shellcheck source=scripts/lib/experiment.sh
source "${SC_T_REPO}/scripts/lib/experiment.sh"

# manifest <id> <jq update applied to a valid query-load manifest>: writes and prints the path.
manifest() {
  local id="$1" update="$2" f
  f="${SC_T_TMP}/${id}-$RANDOM.json"
  jq -n --arg id "$id" '{schemaVersion:"scholarchain-experiment-manifest-v1", experimentId:$id, kind:"query-load",
    environment:"course", region:"us-east-1", costBoundUsd:5, maxDurationMinutes:60,
    parameters:{concurrencyLevels:[1,2,4,8], requestsPerLevel:10, pauseBetweenLevelsSeconds:30, metricPeriodSeconds:60}}' |
    jq "$update" >"$f"
  printf '%s\n' "$f"
}

# expect_valid <description> <file> <id>
expect_valid() {
  local errs
  errs="$(sc_experiment_manifest_errors "$2" "$3")"
  sc_t_eq "$1" "" "$errs"
}

# expect_error <description> <file> <id> <regex the reasons must match>
expect_error() {
  local errs
  errs="$(sc_experiment_manifest_errors "$2" "$3")"
  if [[ -n "$errs" ]] && grep -Eq -- "$4" <<<"$errs"; then
    sc_t_pass "$1"
  else
    sc_t_fail "$1 (reasons: ${errs:-none})"
  fi
}

echo "== experiment manifest: valid manifests of every runnable kind"
expect_valid "query-load manifest is valid" "$(manifest exp-d-load '.')" exp-d-load
for k in pipeline-baseline pipeline-burst embedding-backlog; do
  expect_valid "${k} manifest is valid" "$(manifest "exp-${k}" ".kind = \"${k}\" | .parameters = {metricPeriodSeconds: 300}")" "exp-${k}"
done
expect_valid "failure-recovery manifest is valid" \
  "$(manifest exp-f '.kind = "failure-recovery" | .parameters = {observeMinutes: 30, pollSeconds: 30, metricPeriodSeconds: 60}')" exp-f
expect_valid "retrieval-modes manifest is schema-valid (the runner refuses it separately)" \
  "$(manifest exp-e '.kind = "retrieval-modes" | .parameters = {questions: 10}')" exp-e
expect_valid "maxDurationMinutes 100 (the session-bound maximum) is valid" "$(manifest exp-m '.maxDurationMinutes = 100')" exp-m
expect_valid "notes are allowed as plain text" "$(manifest exp-n '.notes = "Baseline at minimum capacity; see the approval record."')" exp-n

echo "== experiment manifest: refusals"
expect_error "id must equal the directory" "$(manifest exp-a '.')" exp-b 'directory name exp-b'
expect_error "unknown kind" "$(manifest exp-a '.kind = "shell"')" exp-a '^kind must be one of'
expect_error "unknown top-level key (a command)" "$(manifest exp-a '.command = "make all"')" exp-a 'unknown top-level key: command'
expect_error "a URL anywhere is refused" "$(manifest exp-a '.notes = "see https://example.invalid/x"')" exp-a 'must not contain a URL'
# shellcheck disable=SC2016 # the $( is the literal shell fragment under test, not an expansion
expect_error "shell fragment in notes" "$(manifest exp-a '.notes = "run $(id)"')" exp-a '^notes must be text'
expect_error "unknown parameter (a path)" "$(manifest exp-a '.parameters.script = "x.sh"')" exp-a 'parameters.script is not a parameter'
expect_error "missing parameter" "$(manifest exp-a 'del(.parameters.requestsPerLevel)')" exp-a 'parameters.requestsPerLevel is required'
expect_error "string where an integer is required" "$(manifest exp-a '.parameters.requestsPerLevel = "10"')" exp-a 'requestsPerLevel must be an integer'
expect_error "concurrency above 100" "$(manifest exp-a '.parameters.concurrencyLevels = [1, 200]')" exp-a 'concurrencyLevels must be'
expect_error "concurrency not increasing" "$(manifest exp-a '.parameters.concurrencyLevels = [4, 2]')" exp-a 'concurrencyLevels must be'
expect_error "more than six levels" "$(manifest exp-a '.parameters.concurrencyLevels = [1,2,3,4,5,6,7]')" exp-a 'concurrencyLevels must be'
expect_error "fewer requests than clients" "$(manifest exp-a '.parameters.concurrencyLevels = [1, 50] | .parameters.requestsPerLevel = 20')" exp-a 'at least the largest concurrency level'
expect_error "estimated cost above the bound" "$(manifest exp-a '.parameters.requestsPerLevel = 100')" exp-a 'exceeds costBoundUsd 5'
expect_error "cost bound above 25" "$(manifest exp-a '.costBoundUsd = 30')" exp-a 'costBoundUsd must be'
expect_error "duration above 720 minutes" "$(manifest exp-a '.maxDurationMinutes = 721')" exp-a 'maxDurationMinutes must be'
expect_error "duration above 100 minutes (one experiment-operator session)" "$(manifest exp-a '.maxDurationMinutes = 101')" exp-a 'maxDurationMinutes must be an integer 1..100'
expect_error "period not 60 or 300" "$(manifest exp-a '.parameters.metricPeriodSeconds = 30')" exp-a 'metricPeriodSeconds must be one of 60, 300'
expect_error "wrong schema version" "$(manifest exp-a '.schemaVersion = "v0"')" exp-a 'schemaVersion must be'
expect_error "observeMinutes longer than the run" \
  "$(manifest exp-f '.kind = "failure-recovery" | .maxDurationMinutes = 10 | .parameters = {observeMinutes: 30, pollSeconds: 30, metricPeriodSeconds: 60}')" exp-f 'observeMinutes must not exceed'
bad="${SC_T_TMP}/not-json.json"
printf '{"schemaVersion":' >"$bad"
expect_error "invalid JSON" "$bad" exp-a 'not valid JSON'

echo "== experiment manifest: optional scaleInTailMinutes (Phase 15 work order 02, G2/G5)"
expect_valid "a manifest without scaleInTailMinutes stays valid (optional)" "$(manifest exp-t '.')" exp-t
expect_valid "scaleInTailMinutes 20 is valid" "$(manifest exp-t '.parameters.scaleInTailMinutes = 20')" exp-t
expect_error "scaleInTailMinutes above 30" "$(manifest exp-t '.parameters.scaleInTailMinutes = 31')" exp-t 'scaleInTailMinutes must be an integer 0..30'
expect_error "scaleInTailMinutes not an integer" "$(manifest exp-t '.parameters.scaleInTailMinutes = 2.5')" exp-t 'scaleInTailMinutes must be an integer'
expect_error "scaleInTailMinutes longer than the run" "$(manifest exp-t '.maxDurationMinutes = 10 | .parameters.scaleInTailMinutes = 20')" exp-t 'scaleInTailMinutes must not exceed maxDurationMinutes'
expect_error "scaleInTailMinutes on another kind" \
  "$(manifest exp-f '.kind = "failure-recovery" | .parameters = {observeMinutes: 30, pollSeconds: 30, metricPeriodSeconds: 60, scaleInTailMinutes: 5}')" exp-f 'scaleInTailMinutes is not a parameter of kind failure-recovery'
sc_t_eq "the tail adds no query cost" "4" "$(sc_experiment_query_cost "$(manifest exp-t '.parameters.scaleInTailMinutes = 20')")"

echo "== query-load question from graph.windows (G8)"
cfg_q="${SC_T_TMP}/config-q.yaml"
printf 'graph:\n  policyVersion: "x"\n  windows: ["1936-2026", "2003-2014", "2015-2026"]\n' >"$cfg_q"
sc_t_eq "the question names the latest window (the smoke test's)" \
  "Who are the top 5 researchers with the most distinct coauthors between 2015 and 2026?" "$(sc_experiment_query_question "$cfg_q")"
sc_t_eq "the committed course configuration gives a window of graph.windows" \
  "Who are the top 5 researchers with the most distinct coauthors between 2015 and 2026?" \
  "$(sc_experiment_query_question "${SC_T_REPO}/infra/config/scholarchain-config-course.yaml")"
printf 'graph:\n  windows: ["2015-20x6"]\n' >"$cfg_q"
sc_t_eq "a malformed window is refused" refused "$(sc_experiment_query_question "$cfg_q" || echo refused)"
printf 'graph:\n  policyVersion: "x"\n' >"$cfg_q"
sc_t_eq "missing graph.windows is refused" refused "$(sc_experiment_query_question "$cfg_q" || echo refused)"

echo "== query-load: abstained flag and code per request (Phase 15 repair 01, experiment R5)"
resp="${SC_T_TMP}/resp.json"
outcome() { printf '%s' "$1" >"$resp"; sc_experiment_answer_outcome "$resp"; }
qr() { jq -cn --argjson a "$1" --arg s "$2" '{schemaVersion:"query-response-v1", queryId:"qry-1", mode:"SYNC", status:"COMPLETED",
  answer:{schemaVersion:"answer-response-v1", queryId:"qry-1", abstained:$a, summary:$s, claims:[], evidenceBundleId:"b", evidenceIds:[], provenance:{}}, links:{explain:"x", evidence:[]}}'; }
sc_t_eq "an answered query" "false," "$(outcome "$(qr false 'Alice Example has the most coauthors.')")"
sc_t_eq "Bedrock throttling (synthesis failed closed)" "true,MODEL_TRANSIENT" \
  "$(outcome "$(qr true 'Answer synthesis failed closed (MODEL_TRANSIENT): ThrottlingException rate exceeded')")"
sc_t_eq "claim verification failed closed" "true,VERIFICATION_FAILED" \
  "$(outcome "$(qr true 'Claim verification failed closed (VERIFICATION_FAILED): x')")"
sc_t_eq "deadline abstention" "true,DEADLINE_EXCEEDED" "$(outcome "$(qr true 'The workflow deadline of 21000 ms passed during synthesis.')")"
sc_t_eq "no evidence" "true,NO_EVIDENCE" "$(outcome "$(qr true 'No deterministic graph evidence answers this question.')")"
sc_t_eq "an unlisted code in the summary is not copied" "true,UNKNOWN" "$(outcome "$(qr true 'failed closed (DROP_TABLE_X): x')")"
sc_t_eq "an abstention without a recognised pattern" "true,UNKNOWN" "$(outcome "$(qr true 'The model declined.')")"
sc_t_eq "an error reply (no answer)" "," "$(outcome '{"error":{"code":"RATE_LIMITED","message":"slow down"}}')"
sc_t_eq "a 202 without an answer" "," "$(outcome '{"schemaVersion":"query-response-v1","queryId":"qry-2","status":"QUEUED","answer":null}')"
sc_t_eq "a non-JSON body" "," "$(outcome '<html>502 Bad Gateway</html>')"
sc_t_eq "an empty body" "," "$(outcome '')"
sc_t_eq "abstained not a boolean" "," "$(outcome "$(jq -cn '{answer:{abstained:"true", summary:"x"}}')")"
secret_out="$(outcome "$(qr true "Answer synthesis failed closed (MODEL_TRANSIENT): key AKIAABCDEFGHIJKLMNOP 192.0.2.7")")"
sc_t_eq "only fixed tokens are printed (no summary text)" "true,MODEL_TRANSIENT" "$secret_out"
csv="${SC_T_TMP}/requests.csv"
{
  echo "$SC_EXPERIMENT_REQUESTS_CSV_HEADER"
  echo "1,1,1,0,10,10,200,0,qry-a,false,"
  echo "1,1,2,0,10,10,200,0,qry-b,true,MODEL_TRANSIENT"
  echo "1,1,3,0,10,10,200,0,qry-c,true,MODEL_TRANSIENT"
  echo "1,1,4,0,10,10,200,0,qry-d,true,DEADLINE_EXCEEDED"
  echo "1,1,5,0,10,10,503,0,SERVICE_UNAVAILABLE,,"
  echo "1,1,6,0,10,10,200,0,qry-old"
} >"$csv"
sc_t_eq "the header keeps the nine Phase 13 columns first" \
  "level,client,seq,start_epoch_ms,end_epoch_ms,latency_ms,http_status,curl_exit,query_id_or_error" \
  "$(cut -d, -f1-9 <<<"$SC_EXPERIMENT_REQUESTS_CSV_HEADER")"
sc_t_eq "request outcomes: 200s, answered, abstained, per code" \
  '{"abstained":3,"abstentionCodes":{"DEADLINE_EXCEEDED":1,"MODEL_TRANSIENT":2},"answered":1,"http200":5,"requests":6}' \
  "$(sc_experiment_request_outcomes "$csv")"
scan_dir="${SC_T_TMP}/raw-csv"
mkdir -p "$scan_dir"
cp "$csv" "${scan_dir}/requests.csv"
if sc_experiment_raw_leaks "$scan_dir" >/dev/null; then sc_t_fail "a clean requests.csv passes the raw secret scan"; else sc_t_pass "a clean requests.csv passes the raw secret scan"; fi
printf '1,1,7,0,10,10,200,0,qry-e,true,%s%s\n' "AKIA" "ABCDEFGHIJKLMNOP" >>"${scan_dir}/requests.csv"
sc_t_eq "the raw secret scan still covers requests.csv" "requests.csv:8 " "$(sc_experiment_raw_leaks "$scan_dir" || echo none)"
# shellcheck disable=SC2016 # literal script text to find, not expansions
sc_t_grep "the runner writes the outcome as the last CSV columns" '"\$qid" "\$outcome" >>"\$csv"$' "${SC_T_REPO}/scripts/run-experiment.sh"
# shellcheck disable=SC2016
sc_t_grep "the runner writes the shared header" '^  echo "\$SC_EXPERIMENT_REQUESTS_CSV_HEADER" >"\$\{raw\}/requests\.csv"$' "${SC_T_REPO}/scripts/run-experiment.sh"

echo "== A/B job counters from MapReduce job history and the Hadoop report (G5)"
jh="${SC_T_TMP}/job.jhist"
{
  echo 'Avro-Json'
  echo '{"type":"JOB_SUBMITTED","event":{"org.apache.hadoop.mapreduce.jobhistory.JobSubmitted":{"jobid":"job_1_0001","jobName":"scholarchain-normalize"}}}'
  echo '{"type":"TASK_STARTED","event":{"org.apache.hadoop.mapreduce.jobhistory.TaskStarted":{"taskid":"task_1"}}}'
  echo '{"type":"JOB_FINISHED","event":{"org.apache.hadoop.mapreduce.jobhistory.JobFinished":{"jobid":"job_1_0001","finishedMaps":4,"finishedReduces":2,"failedMaps":1,"failedReduces":0,"killedMaps":0,"killedReduces":0,"totalCounters":{"name":"TOTAL_COUNTERS","groups":[{"name":"org.apache.hadoop.mapreduce.JobCounter","counts":[{"name":"TOTAL_LAUNCHED_MAPS","value":5},{"name":"TOTAL_LAUNCHED_REDUCES","value":2}]},{"name":"org.apache.hadoop.mapreduce.TaskCounter","counts":[{"name":"REDUCE_SHUFFLE_BYTES","value":12345},{"name":"MAP_INPUT_RECORDS","value":100},{"name":"MAP_OUTPUT_RECORDS","value":90},{"name":"REDUCE_INPUT_RECORDS","value":90},{"name":"REDUCE_OUTPUT_RECORDS","value":80}]}]}}}}'
  echo '{"type":"JOB_SUBMITTED","event":{"org.apache.hadoop.mapreduce.jobhistory.JobSubmitted":{"jobid":"job_1_0002","jobName":"scholarchain-teams"}}}'
  echo '{"type":"JOB_FAILED","event":{"org.apache.hadoop.mapreduce.jobhistory.JobUnsuccessfulCompletion":{"jobid":"job_1_0002","finishedMaps":1,"finishedReduces":0,"jobStatus":"FAILED"}}}'
} >"$jh"
ev="${SC_T_TMP}/events.jsonl"
sc_experiment_jhist_events "$jh" >"$ev"
sc_t_eq "only job-level events are kept (header and task events dropped)" 4 "$(wc -l <"$ev" | tr -d ' ')"
hrep="${SC_T_TMP}/pipeline-report.json"
# Real counter names only (modules/hadoop .../mr/JobSupport.scala Counters, NormalizeJob,
# Normalized.counter "<dataset>.<KIND>", TeamJob, CandidateJobs): no job defines OUTPUT_RECORDS.
jq -n '{schemaVersion:"hadoop-pipeline-report-v1", runId:"run-x", stages:[
  {stage:"normalize", status:"RAN", counters:{"scholarchain.normalize/dblp.INPUT_RECORDS":70, "scholarchain.normalize/openalex.INPUT_RECORDS":30,
    "scholarchain.normalize/dblp.ACCEPTED":60, "scholarchain.normalize/openalex.ACCEPTED":28,
    "scholarchain.normalize/dblp.REJECTED":10, "scholarchain.normalize/openalex.REJECTED":2,
    "scholarchain.normalize/dblp.SCHEMA_FAILURE":4, "scholarchain.normalize/work.WORK_ID_SHARED_WITHIN_SOURCE":3}},
  {stage:"teams", status:"RAN", counters:{"scholarchain.teams/INPUT_RECORDS":88, "scholarchain.teams/TEAMS":40,
    "scholarchain.teams/AUTHORSHIPS":120, "scholarchain.teams/EMITTED_PAIR":150, "scholarchain.teams/DUPLICATE":2}},
  {stage:"candidates", status:"RAN", counters:{"scholarchain.candidates/INPUT_RECORDS":30,
    "scholarchain.candidates/researcher.MATCH_CANDIDATES":9, "scholarchain.candidates/venue.MATCH_CANDIDATES":3}},
  {stage:"blocking", status:"EMPTY_INPUT", counters:{}},
  {stage:"future-stage", status:"RAN", counters:{"scholarchain.future-stage/INPUT_RECORDS":5}}]}' >"$hrep"
counters="${SC_T_TMP}/job-counters.json"
sc_experiment_job_counters "$ev" "$hrep" "" >"$counters"
sc_t_eq "schema" experiment-job-counters-v1 "$(jq -r .schemaVersion "$counters")"
sc_t_eq "two MapReduce jobs, named from JOB_SUBMITTED" "scholarchain-normalize,scholarchain-teams" "$(jq -r '[.mapreduce.jobs[].jobName] | join(",")' "$counters")"
sc_t_eq "launched maps, shuffle bytes and records of the finished job" "5,2,12345,100,80" \
  "$(jq -r '.mapreduce.jobs[0] | [.launchedMaps, .launchedReduces, .shuffleBytes, .mapInputRecords, .reduceOutputRecords] | join(",")' "$counters")"
sc_t_eq "the failed job is reported FAILED, not dropped" "SUCCEEDED,FAILED" "$(jq -r '[.mapreduce.jobs[].status] | join(",")' "$counters")"
sc_t_eq "totals: jobs, failed jobs, failed maps, shuffle bytes" "2,1,1,12345" \
  "$(jq -r '.mapreduce.totals | [.jobs, .failedJobs, .failedMaps, .shuffleBytes] | join(",")' "$counters")"
sc_t_eq "normalize: input, output (<dataset>.ACCEPTED) and rejected records" "100,88,12" \
  "$(jq -r '.hadoop.stages[0] | [.inputRecords, .outputRecords, .rejectedRecords] | join(",")' "$counters")"
sc_t_eq "teams: output is EMITTED_PAIR (TEAMS and AUTHORSHIPS stay in counters)" "88,150,40" \
  "$(jq -r '.hadoop.stages[1] | [.inputRecords, .outputRecords, .counters["scholarchain.teams/TEAMS"]] | join(",")' "$counters")"
sc_t_eq "candidates: output sums <kind>.MATCH_CANDIDATES" "30,12" \
  "$(jq -r '.hadoop.stages[2] | [.inputRecords, .outputRecords] | join(",")' "$counters")"
sc_t_eq "an empty sub-stage has no invented count (null, not 0)" "null,null,^CANDIDATE_DRAFTS$" \
  "$(jq -r '.hadoop.stages[3] | [.inputRecords, .outputRecords, .outputCounter] | map(tostring) | join(",")' "$counters")"
sc_t_eq "an unknown stage name has no output counter" "5,null,null" \
  "$(jq -r '.hadoop.stages[4] | [.inputRecords, .outputRecords, .outputCounter] | map(tostring) | join(",")' "$counters")"
sc_t_eq "the output counter policy is recorded" hadoop-stage-output-counters-v1 "$(jq -r .hadoop.outputCounterPolicy "$counters")"
# The policy names only counters the Hadoop source defines (review-report-01 finding 4).
hsrc="${SC_T_REPO}/modules/hadoop/src/main/scala/scholarchain/hadoop"
for c in '"GROUPS"' '"CANDIDATE_DRAFTS"' 'val Accepted = "ACCEPTED"' 'val EmittedPair = "EMITTED_PAIR"' '.MATCH_CANDIDATES"' 'val Rejected = "REJECTED"' 'val Input = "INPUT_RECORDS"'; do
  if grep -rqF -- "$c" "$hsrc"; then sc_t_pass "the Hadoop source defines ${c}"; else sc_t_fail "the Hadoop source defines ${c}"; fi
done
if grep -rqF 'OUTPUT_RECORDS' "$hsrc"; then
  sc_t_fail "no Hadoop job defines an OUTPUT_RECORDS counter (update the output counter policy)"
else
  sc_t_pass "no Hadoop job defines an OUTPUT_RECORDS counter"
fi
sc_t_eq "Spark task metrics are a recorded gap (null, with a reason)" "false,null" "$(jq -r '[.spark.available, .spark.shuffleBytes] | map(tostring) | join(",")' "$counters")"
sc_experiment_job_counters "" "" "" >"$counters"
sc_t_eq "no sources: every part says unavailable" "false,false,false" \
  "$(jq -r '[.mapreduce.available, .hadoop.available, .spark.available] | map(tostring) | join(",")' "$counters")"

echo "== experiment manifest: cost estimate and pipeline kinds"
sc_t_eq "query-load cost estimate" "4" "$(sc_experiment_query_cost "$(manifest exp-d-load '.')")"
if sc_experiment_is_pipeline_kind embedding-backlog && ! sc_experiment_is_pipeline_kind query-load; then
  sc_t_pass "pipeline kinds are A, B and C"
else
  sc_t_fail "pipeline kinds are A, B and C"
fi

echo "== experiment manifest: sc_experiment_require_manifest exits 25 and lists the reasons"
set +e
(sc_experiment_require_manifest "$(manifest exp-a '.kind = "shell"')" exp-a) >"${SC_T_TMP}/req.out" 2>&1
rc=$?
set -e
sc_t_eq "refusal exit code" 25 "$rc"
sc_t_grep "refusal lists the reason" 'manifest error: kind must be one of' "${SC_T_TMP}/req.out"

echo "== approval record: optional failure_trigger (Phase 13 review F8)"
trig() { if sc_experiment_failure_trigger_ok "$1" "$2"; then echo accepted; else echo refused; fi; }
sc_t_eq "absent trigger, failure-recovery" accepted "$(trig failure-recovery "")"
sc_t_eq "absent trigger, query-load" accepted "$(trig query-load "")"
sc_t_eq "token trigger, failure-recovery" accepted "$(trig failure-recovery stop-one-query-worker-task)"
sc_t_eq "trigger on another kind is refused" refused "$(trig query-load stop-one-query-worker-task)"
sc_t_eq "trigger with a shell character is refused" refused "$(trig failure-recovery 'stop;reboot')"
sc_t_eq "trigger longer than 64 characters is refused" refused "$(trig failure-recovery "$(printf 'x%.0s' {1..65})")"

echo "== raw results: secret scan before the final record (Phase 13 review F3)"
raw_scan="${SC_T_TMP}/raw-scan"
mkdir -p "${raw_scan}/sub"
printf 'level,client\n1,1\n' >"${raw_scan}/requests.csv"
printf '{}\n' >"${raw_scan}/sub/cloudwatch.json"
# The record itself is excluded (it is written after the scan and scanned on its own).
printf '{"note":"%s%s"}\n' "AKIA" "ABCDEFGHIJKLMNOP" >"${raw_scan}/run-record.json"
if sc_experiment_raw_leaks "$raw_scan" >/dev/null; then sc_t_fail "clean raw results pass"; else sc_t_pass "clean raw results pass"; fi
printf 'x\nkey %s%s\n' "AKIA" "ABCDEFGHIJKLMNOP" >"${raw_scan}/sub/events.json"
leaks="$(sc_experiment_raw_leaks "$raw_scan" || echo none)"
sc_t_eq "a secret in a nested raw file is found, by relative path and line" "sub/events.json:2 " "$leaks"
if grep -q ABCDEFGHIJKLMNOP <<<"$leaks"; then sc_t_fail "the locations never contain the text"; else sc_t_pass "the locations never contain the text"; fi

echo "== run guard: every unplanned exit or signal leaves a FAILED run-record.json (Phase 13 review F3)"
driver="${SC_T_TMP}/guard-driver.sh"
cat >"$driver" <<'DRIVER'
#!/usr/bin/env bash
# Synthetic runner for the run-guard self-test: the same guard calls, in the same order, as the
# experiment runner (install, mkdir, activate, steps, recorded), with a stub record writer.
set -euo pipefail
IFS=$'\n\t'
SC_NAME="guard-driver"
# shellcheck source=/dev/null
source "$1/scripts/lib/common.sh"
# shellcheck source=/dev/null
source "$1/scripts/lib/experiment.sh"
raw="$2"
scenario="$3"
started="2026-11-11T10:00:00Z"
writer() {
  jq -n --arg r "$1" --arg a "$started" --arg e "$(sc_utc_now)" \
    '{status:"FAILED", reason:$r, startedAt:$a, endedAt:$e}' >"${raw}/run-record.json"
}
sc_run_guard_install writer
[[ "$scenario" != "before-mkdir" ]] || false
mkdir "$raw"
sc_run_guard_activate
sc_run_step "collect"
tmpd="$(mktemp -d "${TMPDIR:-/tmp}/scholarchain-guard.XXXXXX")"
SC_RUN_TMPDIRS+=("$tmpd")
printf '%s\n' "$tmpd" >"${raw}.tmpdir"
case "$scenario" in
  errexit) false ;;
  die) sc_die 40 "simulated AWS failure" ;;
  substitution) when="$(date -u -d "not a date" +%s)"; echo "$when" ;;
  signal)
    sleep 300 &
    SC_RUN_PIDS+=("$!")
    printf '%s\n' "$!" >"${raw}.child"
    : >"${raw}.ready"
    while :; do sleep 0.1; done
    ;;
  explicit)
    writer "explicit reason"
    sc_run_guard_recorded
    sc_die 72 "explicit failure"
    ;;
  success)
    jq -n '{status:"SUCCEEDED", reason:null}' >"${raw}/run-record.json"
    sc_run_guard_recorded
    ;;
esac
DRIVER

# guard_case <name> <scenario> [signal]: runs the driver; sets G_RAW and G_RC.
guard_case() {
  local name="$1" scenario="$2" sig="${3:-}" pid i
  G_RAW="${SC_T_TMP}/guard-${name}/raw"
  mkdir -p "$(dirname "$G_RAW")"
  [[ "$scenario" != "exists" ]] || { mkdir -p "$G_RAW"; printf '{"status":"SUCCEEDED","owner":"earlier run"}\n' >"${G_RAW}/run-record.json"; }
  set +e
  if [[ -n "$sig" ]]; then
    bash "$driver" "$SC_T_REPO" "$G_RAW" "$scenario" >"${G_RAW}.out" 2>&1 &
    pid=$!
    for ((i = 0; i < 100; i++)); do [[ -e "${G_RAW}.ready" ]] && break; sleep 0.1; done
    kill "-${sig}" "$pid"
    wait "$pid"
    G_RC=$?
  else
    bash "$driver" "$SC_T_REPO" "$G_RAW" "$scenario" >"${G_RAW}.out" 2>&1
    G_RC=$?
  fi
  set -e
}
rec() { jq -r "$1" "${G_RAW}/run-record.json" 2>/dev/null || echo "no record"; }
tmp_gone() { if [[ -s "${G_RAW}.tmpdir" && ! -e "$(cat "${G_RAW}.tmpdir")" ]]; then echo yes; else echo no; fi; }

guard_case errexit errexit
sc_t_eq "set -e failure: exit 72" 72 "$G_RC"
sc_t_eq "set -e failure: status FAILED" FAILED "$(rec .status)"
sc_t_eq "set -e failure: the reason names the exit code and step" "unplanned exit (exit code 1) during step: collect" "$(rec .reason)"
sc_t_eq "set -e failure: start and end times recorded" true "$(rec '(.startedAt | test("Z$")) and (.endedAt | test("^[0-9]{4}-.*Z$"))')"
sc_t_eq "set -e failure: the temporary directory is removed" yes "$(tmp_gone)"
sc_t_grep "set -e failure: RESULT FAIL exit=72 line" 'RESULT FAIL exit=72 unplanned exit' "${G_RAW}.out"

guard_case die die
sc_t_eq "sc_die: exit 72" 72 "$G_RC"
sc_t_eq "sc_die: the reason names its exit code" "unplanned exit (exit code 40) during step: collect" "$(rec .reason)"

guard_case substitution substitution
sc_t_eq "failed date in a command substitution: exit 72" 72 "$G_RC"
sc_t_eq "failed date in a command substitution: status FAILED" FAILED "$(rec .status)"

for sig in TERM HUP; do
  guard_case "signal-${sig}" signal "$sig"
  sc_t_eq "SIG${sig}: exit 72" 72 "$G_RC"
  sc_t_eq "SIG${sig}: the reason names the signal and step" "interrupted by signal ${sig} during step: collect" "$(rec .reason)"
  child="$(cat "${G_RAW}.child" 2>/dev/null || echo 0)"
  if [[ "$child" =~ ^[0-9]+$ && "$child" -gt 1 ]] && ! kill -0 "$child" 2>/dev/null; then
    sc_t_pass "SIG${sig}: the background client was stopped"
  else
    sc_t_fail "SIG${sig}: the background client was stopped"
    [[ ! "$child" =~ ^[0-9]+$ || "$child" -le 1 ]] || kill "$child" 2>/dev/null || true
  fi
  sc_t_eq "SIG${sig}: the temporary directory is removed" yes "$(tmp_gone)"
done

guard_case explicit explicit
sc_t_eq "explicit failure: exit 72" 72 "$G_RC"
sc_t_eq "explicit failure: its own reason is kept" "explicit reason" "$(rec .reason)"

guard_case success success
sc_t_eq "success: exit 0" 0 "$G_RC"
sc_t_eq "success: the SUCCEEDED record is kept" SUCCEEDED "$(rec .status)"
sc_t_eq "success: the temporary directory is removed" yes "$(tmp_gone)"

guard_case before before-mkdir
sc_t_eq "failure before the raw directory exists: plain exit code" 1 "$G_RC"
sc_t_eq "failure before the raw directory exists: nothing is created" no "$([[ -e "$G_RAW" ]] && echo yes || echo no)"

guard_case exists exists
sc_t_eq "an existing raw directory: mkdir fails with a plain exit code" 1 "$G_RC"
sc_t_eq "an existing raw directory: the earlier run's record is untouched" "earlier run" "$(rec .owner)"

echo "== run guard: the experiment runner is wired to it (static check of the script text)"
runner="${SC_T_REPO}/scripts/run-experiment.sh"
line_of() { grep -n -F -m 1 -- "$1" "$runner" | cut -d: -f1; }
# The single-quoted arguments below are literal script text to find, not expansions.
l_install="$(line_of 'sc_run_guard_install record_failed')"
# shellcheck disable=SC2016
l_mkdir="$(line_of 'mkdir "$raw"')"
l_activate="$(line_of 'sc_run_guard_activate')"
# shellcheck disable=SC2016
l_scan="$(line_of 'leaks="$(sc_experiment_raw_leaks "$raw")"')"
l_success="$(line_of 'status="SUCCEEDED"')"
if [[ -n "$l_install" && -n "$l_mkdir" && -n "$l_activate" ]] && ((l_install < l_mkdir && l_mkdir < l_activate)); then
  sc_t_pass "guard installed before mkdir of the raw directory and activated after it"
else
  sc_t_fail "guard installed before mkdir of the raw directory and activated after it (lines ${l_install:-?} ${l_mkdir:-?} ${l_activate:-?})"
fi
if [[ -n "$l_scan" && -n "$l_success" ]] && ((l_scan < l_success)); then
  sc_t_pass "the raw secret scan runs before the SUCCEEDED record"
else
  sc_t_fail "the raw secret scan runs before the SUCCEEDED record (lines ${l_scan:-?} ${l_success:-?})"
fi
sc_t_eq "the runner sets no trap of its own (it would replace the guard's)" 0 "$(grep -cE '^[[:space:]]*trap[[:space:]]' "$runner" || true)"
# shellcheck disable=SC2016
l_trigger="$(line_of 'sc_experiment_failure_trigger_ok "$kind" "$failure_trigger"')"
# shellcheck disable=SC2016
l_commit="$(line_of 'sc_require_approved_commit "$git_sha" "$approval"')"
if [[ -n "$l_trigger" && -n "$l_commit" ]] && ((l_trigger < l_commit && l_trigger < l_mkdir)); then
  sc_t_pass "failure_trigger is validated at the approval gate, before any raw write"
else
  sc_t_fail "failure_trigger is validated at the approval gate, before any raw write (lines ${l_trigger:-?} ${l_commit:-?})"
fi

echo "== job history collection: no file is dropped silently (static check; review-report-01 finding 5)"
jh_body="$(awk '/^collect_job_counters\(\) [{]/ { on = 1 } on { print } on && /^}$/ { exit }' "$runner")"
# shellcheck disable=SC2016 # literal script text to find, not an expansion
for msg in 'above the bound of' 's3 get-object of job history' 'decompression of job history' 'parse of job history' \
  'holds no job-level event' 'job history files; ${over_count} more were skipped' 's3 list-objects-v2 of the EMR log prefix failed'; do
  if grep -F -- "jhist_error \"" <<<"$jh_body" | grep -qF -- "$msg"; then
    sc_t_pass "collectionErrors entry: ${msg}"
  else
    sc_t_fail "collectionErrors entry: ${msg}"
  fi
done
sc_t_eq "no decompression or parse failure is swallowed (|| : > or || true)" 0 \
  "$(grep -cE 'gzip -dc[^|]*\|\| *:|sc_experiment_jhist_events[^|]*\|\| *true' <<<"$jh_body" || true)"
sc_t_eq "no skip goes only to the terminal (sc_warn inside the collector)" 0 "$(grep -c 'sc_warn' <<<"$jh_body" || true)"
# shellcheck disable=SC2016
sc_t_grep "jhist_error appends to collectionErrors" "^  collection_errors=\"\\\$\\(jq -c --arg e \"\\\$1\" '\\. \\+ \\[\\{file:\"mapreduce-job-events\\.jsonl\", error:\\\$e\\}\\]'" "$runner"
# shellcheck disable=SC2016
sc_t_grep "the PASS line reports the collection error count" '^sc_result "PASS experiment .* collectionErrors=\$\{cerr_n\}' "$runner"

# Phase 13 repair 02 (optional note): the dirty-tree gate (exit 20) cannot be reached through
# run-experiment.sh with an uncommitted manifest, because the committed-manifest gate (exit 21)
# runs first. So the library check it calls, sc_require_clean_tree, is exercised directly against a
# throwaway repository (git init only; nothing is staged or committed).
#
# Review-report-03 T1: every git step of this case runs with the repository-selection variables
# cleared (sc_t_git_env_clear), so an inherited GIT_DIR, GIT_WORK_TREE or GIT_INDEX_FILE cannot
# redirect it to another repository. The second block below proves it with a decoy repository.

# clean_tree_case <name>: initialises the throwaway repository ${SC_T_TMP}/<name>, runs the gate on
# it while it is clean (rc_clean) and after adding untracked.txt (rc_dirty). The gate's output of
# the second run is in ${SC_T_TMP}/<name>.out.
clean_tree_case() {
  local repo="${SC_T_TMP}/$1"
  (
    sc_t_git_env_clear
    git init -q "$repo"
  )
  set +e
  (
    sc_t_git_env_clear
    SC_REPO_ROOT="$repo" sc_require_clean_tree
  ) >"${SC_T_TMP}/$1.out" 2>&1
  rc_clean=$?
  printf 'x\n' >"${repo}/untracked.txt"
  (
    sc_t_git_env_clear
    SC_REPO_ROOT="$repo" sc_require_clean_tree
  ) >"${SC_T_TMP}/$1.out" 2>&1
  rc_dirty=$?
  set -e
}

echo "== clean-tree gate (sc_require_clean_tree, exit 20)"
clean_tree_case tree-repo
sc_t_eq "a clean tree passes the gate" 0 "$rc_clean"
sc_t_eq "an untracked file makes the tree dirty: exit 20" 20 "$rc_dirty"
sc_t_grep "the refusal lists the offending file" 'untracked\.txt' "${SC_T_TMP}/tree-repo.out"
l_clean="$(grep -n 'sc_require_clean_tree' "${SC_T_REPO}/scripts/run-experiment.sh" | head -n 1 | cut -d: -f1)"
if [[ -n "$l_clean" ]]; then sc_t_pass "run-experiment.sh calls sc_require_clean_tree (line ${l_clean})"; else sc_t_fail "run-experiment.sh calls sc_require_clean_tree"; fi

# The decoy is a second throwaway repository under the private SC_T_TMP, with an untracked file of
# its own. No variable here ever names the real repository.
echo "== clean-tree gate with an inherited GIT_DIR, GIT_WORK_TREE and GIT_INDEX_FILE (review T1)"
decoy="${SC_T_TMP}/decoy-repo"
git init -q "$decoy"
printf 'x\n' >"${decoy}/decoy-only.txt"
case "$decoy" in
  "${SC_T_TMP}"/*) sc_t_pass "the decoy repository is inside the private test directory" ;;
  *)
    sc_t_fail "the decoy repository is inside the private test directory (${decoy})"
    exit 1
    ;;
esac
export GIT_DIR="${decoy}/.git" GIT_WORK_TREE="$decoy" GIT_INDEX_FILE="${decoy}/.git/index"
clean_tree_case tree-repo-inherited
sc_t_git_env_clear
sc_t_eq "with a decoy GIT_DIR exported, the clean throwaway tree still passes" 0 "$rc_clean"
sc_t_eq "with a decoy GIT_DIR exported, the untracked file still gives exit 20" 20 "$rc_dirty"
sc_t_grep "the refusal lists the test's own untracked file" 'untracked\.txt' "${SC_T_TMP}/tree-repo-inherited.out"
sc_t_nogrep "the refusal does not list the decoy's file" 'decoy-only.txt' "${SC_T_TMP}/tree-repo-inherited.out"
if [[ -d "${SC_T_TMP}/tree-repo-inherited/.git" ]]; then
  sc_t_pass "git init created the test's own repository, not a reinitialised decoy"
else
  sc_t_fail "git init created the test's own repository, not a reinitialised decoy"
fi

echo "== harness: sc_t_isolate clears inherited git repository variables (review T1)"
# The single-quoted program is run by the child bash; $1 is its first argument.
# shellcheck disable=SC2016
iso_vars="$(GIT_DIR="${decoy}/.git" GIT_WORK_TREE="$decoy" GIT_INDEX_FILE="${decoy}/.git/index" \
  bash -c 'source "$1"; sc_t_isolate; printf "%s|%s|%s\n" "${GIT_DIR-unset}" "${GIT_WORK_TREE-unset}" "${GIT_INDEX_FILE-unset}"' \
  _ "${SC_T_DIR}/lib/harness.sh")"
sc_t_eq "sc_t_isolate unsets GIT_DIR, GIT_WORK_TREE and GIT_INDEX_FILE" "unset|unset|unset" "$iso_vars"

sc_t_done test-experiment-lib
