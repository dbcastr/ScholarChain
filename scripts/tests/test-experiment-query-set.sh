#!/usr/bin/env bash
# Offline self-tests of the experiment kind query-set (Phase 15 work order 117; decisions 19 and
# 20): the manifest parameters, the question set, the one-question-at-a-time loop against the stub
# curl (order, pacing, evidence-read caps, the deadline cut, the host policy, the raw file shapes),
# the raw file hashes of run-record.json, the leak scan over kept response bodies, and the FAILED
# rule. Owner: infra-engineer. Sources the libraries only; never executes the gated
# scripts/run-experiment.sh (its wiring is checked statically) and makes no AWS call (stub aws and
# curl first on PATH). The loop's clock and sleep are replaced by a simulated clock, so no test
# waits. The HEAD-blob check runs in a --shared --no-checkout clone of this repository under the
# private temporary directory: one file is checked out from the clone's HEAD (this repository's
# HEAD commit), nothing is committed anywhere, and this repository is only read.
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
sc_t_isolate
sc_t_tmp
SC_NAME="test-experiment-query-set"
# shellcheck source=scripts/lib/common.sh
source "${SC_T_REPO}/scripts/lib/common.sh"
# shellcheck source=scripts/lib/experiment.sh
source "${SC_T_REPO}/scripts/lib/experiment.sh"
# As run-experiment.sh does: the ingress-address check of sc_qs_leaks lives in ingress.sh.
# shellcheck source=scripts/lib/ingress.sh
source "${SC_T_REPO}/scripts/lib/ingress.sh"

runner="${SC_T_REPO}/scripts/run-experiment.sh"
lib="${SC_T_REPO}/scripts/lib/experiment.sh"
SHA_A="$(printf 'a%.0s' {1..64})"

# manifest <id> <jq update applied to a valid query-set manifest>: writes and prints the path.
manifest() {
  local id="$1" update="$2" f
  f="${SC_T_TMP}/${id}-$RANDOM.json"
  jq -n --arg id "$id" --arg sha "$SHA_A" '{schemaVersion:"scholarchain-experiment-manifest-v1", experimentId:$id, kind:"query-set",
    environment:"course", region:"us-east-1", costBoundUsd:3, maxDurationMinutes:60,
    parameters:{questionCount:30, pauseBetweenQuestionsSeconds:15, maxEvidenceReadsPerQuery:60,
      evidenceReadsPerSecond:2, metricPeriodSeconds:60, questionsSha256:$sha}}' | jq "$update" >"$f"
  printf '%s\n' "$f"
}
expect_valid() { sc_t_eq "$1" "" "$(sc_experiment_manifest_errors "$2" "$3")"; }
expect_error() {
  local errs
  errs="$(sc_experiment_manifest_errors "$2" "$3")"
  if [[ -n "$errs" ]] && grep -Eq -- "$4" <<<"$errs"; then sc_t_pass "$1"; else sc_t_fail "$1 (reasons: ${errs:-none})"; fi
}

echo "== query-set manifest: accepted"
expect_valid "a 30-question manifest at the USD 3.00 bound (30 x 0.10, decision-20) is valid" "$(manifest exp-qs '.')" exp-qs
expect_valid "the bounds: 1 question, pause 6, no evidence reads, 1 read/s, period 300" \
  "$(manifest exp-qs '.parameters += {questionCount:1, pauseBetweenQuestionsSeconds:6, maxEvidenceReadsPerQuery:0, evidenceReadsPerSecond:1, metricPeriodSeconds:300}')" exp-qs
expect_valid "the bounds: 40 questions at USD 4, pause 90, 250 reads, 5 reads/s" \
  "$(manifest exp-qs '.costBoundUsd = 4 | .parameters += {questionCount:40, pauseBetweenQuestionsSeconds:90, maxEvidenceReadsPerQuery:250, evidenceReadsPerSecond:5}')" exp-qs
expect_valid "36 questions at USD 3.60 (agent-report-130's bound)" "$(manifest exp-qs '.costBoundUsd = 3.6 | .parameters.questionCount = 36')" exp-qs
sc_t_eq "query-set cost estimate: 30 x USD 0.10" "3" "$(sc_experiment_query_cost "$(manifest exp-qs '.')")"
sc_t_eq "query-load cost estimate unchanged" "4" \
  "$(sc_experiment_query_cost "$(manifest exp-ql '.kind = "query-load" | .parameters = {concurrencyLevels:[1,2,4,8], requestsPerLevel:10, pauseBetweenLevelsSeconds:30, metricPeriodSeconds:60}')")"
expect_valid "retrieval-modes stays schema-valid (the runner refuses it separately)" "$(manifest exp-e '.kind = "retrieval-modes" | .parameters = {questions: 10}')" exp-e

echo "== query-set manifest: refused"
expect_error "questionCount 0" "$(manifest exp-qs '.parameters.questionCount = 0')" exp-qs 'questionCount must be an integer 1\.\.40'
expect_error "questionCount 41" "$(manifest exp-qs '.costBoundUsd = 5 | .parameters.questionCount = 41')" exp-qs 'questionCount must be an integer 1\.\.40'
expect_error "pause 5" "$(manifest exp-qs '.parameters.pauseBetweenQuestionsSeconds = 5')" exp-qs 'pauseBetweenQuestionsSeconds must be an integer 6\.\.120'
expect_error "pause 121" "$(manifest exp-qs '.parameters.pauseBetweenQuestionsSeconds = 121')" exp-qs 'pauseBetweenQuestionsSeconds must be an integer 6\.\.120'
expect_error "maxEvidenceReadsPerQuery 251" "$(manifest exp-qs '.parameters.maxEvidenceReadsPerQuery = 251')" exp-qs 'maxEvidenceReadsPerQuery must be an integer 0\.\.250'
expect_error "maxEvidenceReadsPerQuery -1" "$(manifest exp-qs '.parameters.maxEvidenceReadsPerQuery = -1')" exp-qs 'maxEvidenceReadsPerQuery must be an integer 0\.\.250'
expect_error "evidenceReadsPerSecond 0" "$(manifest exp-qs '.parameters.evidenceReadsPerSecond = 0')" exp-qs 'evidenceReadsPerSecond must be an integer 1\.\.5'
expect_error "evidenceReadsPerSecond 6" "$(manifest exp-qs '.parameters.evidenceReadsPerSecond = 6')" exp-qs 'evidenceReadsPerSecond must be an integer 1\.\.5'
expect_error "evidenceReadsPerSecond 1.5" "$(manifest exp-qs '.parameters.evidenceReadsPerSecond = 1.5')" exp-qs 'evidenceReadsPerSecond must be an integer'
expect_error "metricPeriodSeconds 30" "$(manifest exp-qs '.parameters.metricPeriodSeconds = 30')" exp-qs 'metricPeriodSeconds must be one of 60, 300'
expect_error "questionsSha256 missing" "$(manifest exp-qs 'del(.parameters.questionsSha256)')" exp-qs 'parameters\.questionsSha256 is required for kind query-set'
expect_error "questionsSha256 upper case" "$(manifest exp-qs '.parameters.questionsSha256 |= ascii_upcase')" exp-qs 'questionsSha256 must be a string matching'
expect_error "questionsSha256 of 63 characters" "$(manifest exp-qs '.parameters.questionsSha256 |= .[1:]')" exp-qs 'questionsSha256 must be a string matching'
expect_error "questionsSha256 a number" "$(manifest exp-qs '.parameters.questionsSha256 = 1234')" exp-qs 'questionsSha256 must be a string matching'
expect_error "questionsSha256 a path" "$(manifest exp-qs '.parameters.questionsSha256 = "../questions.json"')" exp-qs 'questionsSha256 must be a string matching'
expect_error "a string where an integer is required" "$(manifest exp-qs '.parameters.questionCount = "30"')" exp-qs 'questionCount must be an integer'
expect_error "a question-file path parameter is not a parameter" "$(manifest exp-qs '.parameters.questionsFile = "x.json"')" exp-qs 'parameters\.questionsFile is not a parameter of kind query-set'
expect_error "a query-load parameter on query-set" "$(manifest exp-qs '.parameters.requestsPerLevel = 10')" exp-qs 'parameters\.requestsPerLevel is not a parameter of kind query-set'
expect_error "a query-set parameter on query-load" \
  "$(manifest exp-ql '.kind = "query-load" | .parameters = {concurrencyLevels:[1], requestsPerLevel:1, pauseBetweenLevelsSeconds:0, metricPeriodSeconds:60, questionCount:3}')" exp-ql \
  'parameters\.questionCount is not a parameter of kind query-load'
expect_error "cost above the bound (30 x 0.10 > 2.99)" "$(manifest exp-qs '.costBoundUsd = 2.99')" exp-qs 'estimated query cost USD 3 \(30 questions x USD 0\.10?\) exceeds costBoundUsd 2\.99'
expect_error "pauses longer than maxDurationMinutes (39 x 120 s >= 60 min)" \
  "$(manifest exp-qs '.costBoundUsd = 4 | .parameters += {questionCount:40, pauseBetweenQuestionsSeconds:120}')" exp-qs 'the pauses alone .*4680 s.* do not fit in maxDurationMinutes 60'
expect_error "a URL in a parameter value" "$(manifest exp-qs '.parameters.questionsSha256 = "https://x"')" exp-qs 'must not contain a URL'
expect_error "questionsSha256 with a trailing newline (jq \$ matches before it; review-report-38)" \
  "$(manifest exp-qs '.parameters.questionsSha256 += "\n"')" exp-qs 'questionsSha256 must be a string matching'
expect_error "questionsSha256 with a newline in front" "$(manifest exp-qs '.parameters.questionsSha256 = "x\n" + .parameters.questionsSha256')" exp-qs 'questionsSha256 must be a string matching'
expect_error "the shared grammar refuses a line break for the existing kinds too (environment)" "$(manifest exp-qs '.environment = "course\n"')" exp-qs '^environment must be'
expect_error "the shared grammar refuses a line break (region)" "$(manifest exp-qs '.region = "us-east-1\nx"')" exp-qs '^region must be'

echo "== question set: shape, sha256 and count"
qset() { # qset <file> <jq expression producing the document>
  jq -n "$2" >"$1"
}
q_ok="${SC_T_TMP}/questions-ok.json"
qset "$q_ok" '{schemaVersion:"scholarchain-question-set-v1", questions:[
  {questionId:"q01-ranking", question:"Who are the top 5 researchers with the most distinct coauthors between 2015 and 2026?"},
  {questionId:"q02_coauthors", question:"Who are the direct coauthors of sc-researcher:abc123 between 2015 and 2026?"},
  {questionId:"q03", question:"Explain the \"bridge\" role of sc-researcher:def456 (d'\''après 2015-2026), 50% & <more>."}]}'
qerr() { sc_experiment_questions_errors "$1" "${2:-$(sc_sha256 "$1")}" "${3:-3}"; }
expect_q_error() { # <description> <file> <regex> [sha] [count]
  local errs
  errs="$(qerr "$2" "${4:-}" "${5:-}")"
  if [[ -n "$errs" ]] && grep -Eq -- "$3" <<<"$errs"; then sc_t_pass "$1"; else sc_t_fail "$1 (reasons: ${errs:-none})"; fi
}
sc_t_eq "a valid question set" "" "$(qerr "$q_ok")"
expect_q_error "sha256 differs from questionsSha256" "$q_ok" 'differs from parameters\.questionsSha256' "$SHA_A"
expect_q_error "count differs from questionCount" "$q_ok" 'has 3 questions, parameters\.questionCount is 4' "" 4
qf="${SC_T_TMP}/questions-x.json"
mutate() { jq "$1" "$q_ok" >"$qf"; }
mutate '.schemaVersion = "scholarchain-question-set-v0"'
expect_q_error "wrong schemaVersion" "$qf" 'schemaVersion must be scholarchain-question-set-v1'
mutate '.labels = {}'
expect_q_error "an unknown top-level key" "$qf" 'unknown top-level key of the question set: labels'
mutate 'del(.schemaVersion)'
expect_q_error "a missing top-level key" "$qf" 'missing key of the question set: schemaVersion'
mutate '.questions[0].expectedPlan = "RANKING"'
expect_q_error "an unknown question key (labels belong elsewhere)" "$qf" 'questions\[0\] has an unknown key: expectedPlan'
mutate 'del(.questions[1].question)'
expect_q_error "a question without text" "$qf" 'questions\[1\] lacks question'
mutate '.questions = {}'
expect_q_error "questions not an array" "$qf" 'questions must be an array'
mutate '.questions = []'
expect_q_error "no question" "$qf" 'must hold 1-40 questions' "" 0
for bad in 'Q01' '-q01' 'q/01' 'q.01' 'q 01' "$(printf 'q%.0s' {1..65})" ''; do
  mutate ".questions[0].questionId = \"${bad}\""
  expect_q_error "questionId '${bad:0:20}' refused" "$qf" 'questions\[0\]\.questionId must be 1-64 characters'
done
mutate '.questions[0].questionId = "q01\n"'
expect_q_error "a questionId with a trailing newline (jq \$ matches before it; review-report-38)" "$qf" 'questions\[0\]\.questionId must be 1-64 characters'
mutate '.questions[0].questionId = "x\nq01"'
expect_q_error "a questionId with a newline in front" "$qf" 'questions\[0\]\.questionId must be 1-64 characters'
mutate ".questions[0].questionId = \"$(printf 'q%.0s' {1..64})\""
sc_t_eq "a 64-character questionId is accepted" "" "$(qerr "$qf")"
mutate '.questions[2].questionId = "q01-ranking"'
expect_q_error "duplicate questionId" "$qf" 'questionId q01-ranking is not unique'
mutate '.questions[0].questionId = 7'
expect_q_error "a numeric questionId" "$qf" 'questionId must be'
mutate '.questions[0].question = ""'
expect_q_error "an empty question" "$qf" 'question must be 1-500 code points'
mutate '.questions[0].question = "     "'
expect_q_error "a question of spaces only" "$qf" 'must not be only spaces'
mutate '.questions[0].question = ("é" * 500)'
sc_t_eq "500 code points (1000 bytes of UTF-8) are accepted" "" "$(qerr "$qf")"
mutate '.questions[0].question = ("é" * 501)'
expect_q_error "501 code points are refused" "$qf" 'question must be 1-500 code points'
mutate '.questions[0].question = 42'
expect_q_error "a non-string question" "$qf" 'question must be a string'
for cp in 0 7 9 10 13 27 127 133 159 8232 8233 8238 8294 8297; do
  mutate ".questions[0].question = (\"Who \" + ([${cp}] | implode) + \" ranks?\")"
  expect_q_error "code point U+$(printf '%04X' "$cp") refused" "$qf" 'control, line-separator or bidirectional-control'
done
# shellcheck disable=SC2016 # literal fragments under test, not expansions
for frag in 'see https://x.example/a' 'run `id`' 'run $(id)' 'a\\b'; do
  mutate ".questions[0].question = \"Who ${frag}?\""
  expect_q_error "fragment '${frag}' refused" "$qf" 'must not contain "://", a backquote'
done
printf '{"schemaVersion":' >"$qf"
expect_q_error "invalid JSON" "$qf" 'not valid JSON'
jq -n '{schemaVersion:"scholarchain-question-set-v1", questions:[range(40) | {questionId:"q\(.)", question:("x" * 1700)}]}' >"$qf"
expect_q_error "a file above 65536 bytes" "$qf" 'above the bound of 65536'
ln -s "$q_ok" "${SC_T_TMP}/questions-link.json"
expect_q_error "a symbolic link" "${SC_T_TMP}/questions-link.json" 'missing or a symbolic link' "$SHA_A"
expect_q_error "a missing file" "${SC_T_TMP}/absent.json" 'missing or a symbolic link' "$SHA_A"
set +e
(sc_experiment_require_questions "$qf" "$SHA_A" 3) >"${SC_T_TMP}/rq.out" 2>&1
rc=$?
set -e
sc_t_eq "sc_experiment_require_questions exits 25" 25 "$rc"
sc_t_grep "and lists the reason" 'question set error: .*above the bound' "${SC_T_TMP}/rq.out"
sc_t_nogrep "no question text is printed by the checks" 'Who are the top 5' "${SC_T_TMP}/rq.out"

echo "== question set: committed and identical to its HEAD blob (sc_require_tracked_file, exit 21)"
# A --shared --no-checkout clone of this repository: HEAD is this repository's HEAD commit, and one
# committed file is checked out from it. Nothing is staged or committed anywhere.
clone="${SC_T_TMP}/clone"
(
  sc_t_git_env_clear
  # Hooks off (core.hooksPath=/dev/null): no user-global git hook runs in the test.
  git -c core.hooksPath=/dev/null clone -q --shared --no-checkout "$SC_T_REPO" "$clone"
  git -C "$clone" -c core.hooksPath=/dev/null checkout -q HEAD -- scripts/lib/common.sh
)
tracked() { # tracked <path inside the clone> -> exit code of the gate
  local rc=0
  (
    sc_t_git_env_clear
    SC_REPO_ROOT="$clone" sc_require_tracked_file "$1" "question set"
  ) >"${SC_T_TMP}/tracked.out" 2>&1 || rc=$?
  echo "$rc"
}
sc_t_eq "a committed file identical to its HEAD blob passes" 0 "$(tracked "${clone}/scripts/lib/common.sh")"
printf '\n' >>"${clone}/scripts/lib/common.sh"
sc_t_eq "the same file changed after the commit: exit 21" 21 "$(tracked "${clone}/scripts/lib/common.sh")"
sc_t_grep "the refusal names the change" 'question set has uncommitted changes' "${SC_T_TMP}/tracked.out"
mkdir -p "${clone}/experiments/exp-qs"
cp "$q_ok" "${clone}/experiments/exp-qs/questions.json"
sc_t_eq "an uncommitted question set: exit 21" 21 "$(tracked "${clone}/experiments/exp-qs/questions.json")"
sc_t_grep "the refusal says not committed" 'question set is not committed' "${SC_T_TMP}/tracked.out"
ln -s questions.json "${clone}/experiments/exp-qs/link.json"
sc_t_eq "a symbolic link: exit 21" 21 "$(tracked "${clone}/experiments/exp-qs/link.json")"

echo "== the runner is wired to the question-set gate (static check of the script text)"
line_of() { grep -n -F -m 1 -- "$1" "$runner" | cut -d: -f1; }
# shellcheck disable=SC2016 # literal script text to find, not expansions
l_qpath="$(line_of 'questions="${SC_REPO_ROOT}/experiments/${id}/questions.json"')"
# shellcheck disable=SC2016
l_qtracked="$(line_of 'sc_require_tracked_file "$questions" "question set"')"
# shellcheck disable=SC2016
l_qvalid="$(line_of 'sc_experiment_require_questions "$questions" "$(m .parameters.questionsSha256)" "$(m .parameters.questionCount)"')"
l_clean="$(line_of 'sc_require_clean_tree')"
# shellcheck disable=SC2016
l_mkdir="$(line_of 'mkdir "$raw"')"
if [[ -n "$l_qpath" && -n "$l_qtracked" && -n "$l_qvalid" && -n "$l_clean" && -n "$l_mkdir" ]] &&
  ((l_qpath < l_qtracked && l_qtracked < l_qvalid && l_qvalid < l_clean && l_qvalid < l_mkdir)); then
  sc_t_pass "the fixed path experiments/<id>/questions.json is committed-checked, then validated, before the clean-tree gate and any raw write"
else
  sc_t_fail "question-set gate order (lines ${l_qpath:-?} ${l_qtracked:-?} ${l_qvalid:-?} ${l_clean:-?} ${l_mkdir:-?})"
fi
sc_t_grep "kind retrieval-modes is still refused by the runner" '^  sc_die 25 "kind retrieval-modes cannot run through the deployed API' "$runner"
sc_t_grep "the runner dispatches query-set to run_query_set" '^  query-set\) run_query_set ;;$' "$runner"
# shellcheck disable=SC2016 # literal script text to find, not expansions
sc_t_grep "--validate-manifest validates the question set too" '^    sc_experiment_require_questions "\$\(dirname "\$validate_only"\)/questions\.json" \\$' "$runner"
sc_t_grep "query-set needs explain-api" "explain-api\"\\] // 0'\\)\" -gt 0 \\]\\] \\|\\| sc_die 25" "$runner"

# ---------------------------------------------------------------------------------------------
# The loop against the stub curl, with a simulated clock.
# ---------------------------------------------------------------------------------------------
export STUB_LOG="${SC_T_TMP}/curl.log" STUB_STATE="${SC_T_TMP}/stub-state"
mkdir -p "$STUB_STATE"
KEY="qsk_$(printf 'K%.0s' {1..40})"
export STUB_KEY="$KEY" SCHOLARCHAIN_EXPERIMENT_API_KEY="$KEY"
BASE="https://api.scholarchain.example.test"
HOST="api.scholarchain.example.test"
T0=1767225600000
FAKE_MS=$T0
SLEEPS=()
sc_qs_now_ms() { printf '%s\n' "$FAKE_MS"; }
sc_qs_sleep_ms() {
  (($1 > 0)) || return 0
  SLEEPS+=("$1")
  FAKE_MS=$((FAKE_MS + $1))
}
EV1="ev-$(printf '1%.0s' {1..64})"
EV2="ev-$(printf '2%.0s' {1..64})"
BUNDLE="bundle-$(printf 'b%.0s' {1..64})"

# qs_case <name> <scenario> <questions file> <cap> <rate> <pause> <deadline offset s> [base url]
# Runs sc_qs_run; sets QS_RAW, QS_SUM, T_RC and QS_OUT; the stub log is reset first.
qs_case() {
  local name="$1" scenario="$2" qfile="$3" cap="$4" rate="$5" pause="$6" off="$7" base="${8:-$BASE}" work
  QS_RAW="${SC_T_TMP}/raw-${name}"
  work="${SC_T_TMP}/work-${name}"
  QS_SUM="${work}/summary.json"
  QS_OUT="${SC_T_TMP}/out-${name}.txt"
  mkdir -p "$QS_RAW" "$work"
  : >"$STUB_LOG"
  FAKE_MS=$T0
  SLEEPS=()
  T_RC=0
  export STUB_SCENARIO="$scenario"
  sc_qs_run "$qfile" "$QS_RAW" "$work" "$base" 25000 60 "$pause" "$cap" "$rate" \
    $((T0 / 1000 + off)) "$QS_SUM" >"$QS_OUT" 2>&1 || T_RC=$?
}
sumf() { jq -r "$1" "$QS_SUM" 2>/dev/null || echo "no summary"; }
# calls: "<METHOD> <path>" per logged curl call, IDs abbreviated (EV1, EV2, BUNDLE).
calls() {
  awk '{ m = ""; for (i = 1; i <= NF; i++) if ($i == "-X") m = $(i + 1); print m, $NF }' "$STUB_LOG" |
    sed -e 's|https://[^/ ]*||' -e 's/\\//g' -e "s/${EV1}/EV1/g" -e "s/${EV2}/EV2/g" -e "s/${BUNDLE}/BUNDLE/g"
}
joined() { tr '\n' ';' | sed 's/;$//'; }

echo "== loop: order, pacing, request shape (scenario pass, 3 questions, cap 5, 2 reads/s, pause 7 s)"
qs_case pass pass "$q_ok" 5 2 7 3600
sc_t_eq "exit 0" 0 "$T_RC"
sc_t_eq "strictly sequential: query, its explain, its evidence, then the next question" \
  "$(printf '%s;' 'POST /v1/query' 'GET /v1/explain/qry-stub-unkeyed' 'GET /v1/evidence/EV1?bundleId=BUNDLE' 'GET /v1/evidence/EV2?bundleId=BUNDLE' \
    'POST /v1/query' 'GET /v1/explain/qry-stub-unkeyed' 'GET /v1/evidence/EV1?bundleId=BUNDLE' 'GET /v1/evidence/EV2?bundleId=BUNDLE' \
    'POST /v1/query' 'GET /v1/explain/qry-stub-unkeyed' 'GET /v1/evidence/EV1?bundleId=BUNDLE' 'GET /v1/evidence/EV2?bundleId=BUNDLE' | sed 's/;$//')" \
  "$(calls | joined)"
sc_t_eq "pacing: 500 ms between evidence reads (2/s, start to start), 7000 ms pause between questions, none after the last" \
  "500 7000 500 7000 500" "$(IFS=' '; echo "${SLEEPS[*]}")"
sc_t_eq "every call has --max-time: 60 s for the query, 15 s for explain and evidence reads" \
  "60 15 15 15 60 15 15 15 60 15 15 15" "$(awk '{ for (i = 1; i <= NF; i++) if ($i == "--max-time") print $(i + 1) }' "$STUB_LOG" | tr '\n' ' ' | sed 's/ $//')"
sc_t_eq "every call sends the key on stdin (-H @-)" 12 "$(grep -c -- '-H @-' "$STUB_LOG" || true)"
sc_t_eq "the query sends Content-Type application/json and a body file" 3 "$(grep -c -- "-X POST -H Content-Type:\\\\ application/json --data-binary" "$STUB_LOG" || true)"
sc_t_nogrep "the key never appears on a command line" "$KEY" "$STUB_LOG"
sc_t_nogrep "no Authorization header on a command line" "Authorization" "$STUB_LOG"
sc_t_nogrep "the question text never appears on a command line (body built with jq --arg into a file)" "distinct coauthors" "$STUB_LOG"
sc_t_grep "one greppable step marker per question" '^==> \[test-experiment-query-set\] STEP query-set: question 3/3 q03$' "$QS_OUT"
sc_t_eq "summary counts" "3 3 0 false false 3 3 3 6 6 6 0 0 0" \
  "$(sumf '[.questionsPlanned, .questionsSent, .questionsNotSent, .deadlineReached, .stoppedOnAuthFailure, .queryHttp200, .explainRequested, .explainHttp200, .evidenceIdsListed, .evidenceReadsRequested, .evidenceHttp200, .evidenceSkippedByCap, .evidenceSkippedByDeadline, .evidenceSkippedMalformed] | map(tostring) | join(" ")')"
sc_t_eq "summary schema and host policy" "query-set-summary-v1 api-host-relativized-v1" "$(sumf '"\(.schemaVersion) \(.hostPolicy)"')"
sc_t_eq "no failure reason for a complete run" "" "$(sc_qs_failure_reason 0 "$QS_SUM")"

echo "== raw file shapes (pass)"
sc_t_eq "requests.csv header: query-load's columns plus question_id" "${SC_EXPERIMENT_REQUESTS_CSV_HEADER},question_id" "$(head -n 1 "${QS_RAW}/requests.csv")"
sc_t_eq "requests.csv: one line per question, 12 columns each" "3 12" \
  "$(awk -F, 'NR > 1 { n++; if (NF != 12) bad = 1 } END { print n, (bad ? "bad" : 12) }' "${QS_RAW}/requests.csv")"
sc_t_eq "requests.csv: level 1, client 1, seq = ordinal, status 200, curl 0, queryId, answered, question_id" \
  "1,1,1,200,0,qry-stub-unkeyed,false,,q01-ranking|1,1,2,200,0,qry-stub-unkeyed,false,,q02_coauthors|1,1,3,200,0,qry-stub-unkeyed,false,,q03" \
  "$(awk -F, -v OFS=, 'NR > 1 { print $1, $2, $3, $7, $8, $9, $10, $11, $12 }' "${QS_RAW}/requests.csv" | tr '\n' '|' | sed 's/|$//')"
sc_t_eq "requests.csv: latency = end - start" "ok" "$(awk -F, 'NR > 1 && $6 != $5 - $4 { bad = 1 } END { print bad ? "bad" : "ok" }' "${QS_RAW}/requests.csv")"
sc_t_eq "request outcomes (runIds.requestOutcomes) read the same columns" \
  '{"abstained":0,"abstentionCodes":{},"answered":3,"http200":3,"requests":3}' "$(sc_experiment_request_outcomes "${QS_RAW}/requests.csv")"
keys_of() { jq -c -s '[.[] | keys] | unique' "$1"; }
sc_t_eq "responses.jsonl: {questionId, httpStatus, bodyKind, body}" '[["body","bodyKind","httpStatus","questionId"]]' "$(keys_of "${QS_RAW}/responses.jsonl")"
sc_t_eq "responses.jsonl: the kept body is the parsed query-response-v1" "3 query-response-v1 json 200" \
  "$(jq -s -r '"\(length) \(.[0].body.schemaVersion) \(.[0].bodyKind) \(.[0].httpStatus)"' "${QS_RAW}/responses.jsonl")"
sc_t_eq "explain.jsonl: one line per question with timing, linkUsed, skipped, body" \
  '[["body","bodyKind","curlExit","endEpochMs","httpStatus","latencyMs","linkUsed","queryId","questionId","skipped","startEpochMs"]]' "$(keys_of "${QS_RAW}/explain.jsonl")"
sc_t_eq "explain.jsonl: the API's relative link was used; body kept" "3 true explain-response-v1 null" \
  "$(jq -s -r '"\(length) \(all(.[]; .linkUsed)) \(.[0].body.schemaVersion) \(.[0].skipped)"' "${QS_RAW}/explain.jsonl")"
sc_t_eq "evidence.jsonl: one line per read with the documented keys" \
  '[["body","bodyKind","bundleId","curlExit","endEpochMs","evidenceId","httpStatus","latencyMs","linkUsed","ordinal","queryId","questionId","skipped","startEpochMs"]]' \
  "$(keys_of "${QS_RAW}/evidence.jsonl")"
sc_t_eq "evidence.jsonl: ordinals, IDs, link used only where the API gave one (EV1), bodies kept" \
  "q01-ranking 1 EV1 true 200|q01-ranking 2 EV2 false 200|q02_coauthors 1 EV1 true 200" \
  "$(jq -r '"\(.questionId) \(.ordinal) \(.evidenceId) \(.linkUsed) \(.body.schemaVersion | sub("evidence-response-v1"; "200"))"' "${QS_RAW}/evidence.jsonl" |
    sed -e "s/${EV1}/EV1/" -e "s/${EV2}/EV2/" | head -n 3 | tr '\n' '|' | sed 's/|$//')"
sc_t_eq "evidence.jsonl: the bundle of the answer" "$BUNDLE" "$(jq -r -s '[.[].bundleId] | unique | join(",")' "${QS_RAW}/evidence.jsonl")"
sc_t_eq "every JSONL line is one compact JSON object" "ok" \
  "$(cat "${QS_RAW}"/*.jsonl | jq -e -s 'all(.[]; type == "object")' >/dev/null && echo ok || echo bad)"

echo "== raw file hashes for run-record.json (sc_experiment_raw_hashes)"
cp "$q_ok" "${QS_RAW}/questions.json"
printf '[]\n' >"${QS_RAW}/bedrock-quotas.json"
printf '{"MetricDataResults":[]}\n' >"${QS_RAW}/cloudwatch.json"
printf '{"status":"SUCCEEDED"}\n' >"${QS_RAW}/run-record.json"
printf 'partial\n' >"${QS_RAW}/.run-record.json.partial"
hashes="$(SC_REPO_ROOT="$SC_T_TMP" sc_experiment_raw_hashes "$QS_RAW")"
sc_t_eq "every raw file except run-record.json and its partial file, in path order, relative to the repository root" \
  "raw-pass/bedrock-quotas.json raw-pass/cloudwatch.json raw-pass/evidence.jsonl raw-pass/explain.jsonl raw-pass/questions.json raw-pass/requests.csv raw-pass/responses.jsonl" \
  "$(jq -r '[.[].path] | join(" ")' <<<"$hashes")"
bad_sums=""
while IFS=$'\t' read -r p h; do
  [[ "$(sha256sum "${SC_T_TMP}/${p}" | cut -d' ' -f1)" == "$h" ]] || bad_sums+="${p} "
done < <(jq -r '.[] | "\(.path)\t\(.sha256)"' <<<"$hashes")
sc_t_eq "each recorded sha256 is the file's sha256" "" "$bad_sums"
sc_t_eq "the question set copy carries the sha256 the manifest binds" "$(sc_sha256 "$q_ok")" \
  "$(jq -r '.[] | select(.path | endswith("/questions.json")) | .sha256' <<<"$hashes")"
rm -f "${QS_RAW}/run-record.json" "${QS_RAW}/.run-record.json.partial"
# shellcheck disable=SC2016 # literal script text to find, not expansions
sc_t_grep "write_run_record takes the hashes from sc_experiment_raw_hashes" '^  files="\$\(sc_experiment_raw_hashes "\$raw"\)" \|\| return 1$' "$runner"
# shellcheck disable=SC2016
sc_t_grep "run_query_set copies the committed question set into the raw directory" '^  cp -- "\$questions" "\$\{raw\}/questions\.json"$' "$runner"
# shellcheck disable=SC2016
sc_t_grep "run_query_set records runIds.questionsSha256" "'\\. \\+ \\{questionsFile:\\\$f, questionsSha256:\\\$s\\}'" "$runner"
# shellcheck disable=SC2016
sc_t_grep "run_query_set fails the run when the copy's sha256 differs" 'fail_run "the copy of the question set does not have the manifest.s questionsSha256"' "$runner"

echo "== evidence-read caps"
qs_case cap1 pass "$q_ok" 1 2 7 3600
sc_t_eq "cap 1: one evidence read per question, the rest counted" "3 3 6 3" \
  "$(sumf '"\(.evidenceReadsRequested) \(.evidenceSkippedByCap) \(.evidenceIdsListed) \(.evidenceHttp200)"')"
sc_t_eq "cap 1: only the first ID is read" "1" "$(jq -r -s '[.[].ordinal] | unique | join(",")' "${QS_RAW}/evidence.jsonl")"
qs_case cap0 pass "$q_ok" 0 2 7 3600
sc_t_eq "cap 0: no evidence read, no evidence line, every ID counted" "0 6 0" \
  "$(sumf '"\(.evidenceReadsRequested) \(.evidenceSkippedByCap)"') $(grep -c . "${QS_RAW}/evidence.jsonl" || true)"
sc_t_eq "cap 0: no GET /v1/evidence" 0 "$(grep -c '/v1/evidence/' "$STUB_LOG" || true)"
sc_t_eq "cap 0: explain is still read right after each query" "POST /v1/query;GET /v1/explain/qry-stub-unkeyed;POST /v1/query;GET /v1/explain/qry-stub-unkeyed;POST /v1/query;GET /v1/explain/qry-stub-unkeyed" \
  "$(calls | joined)"
qs_case rate5 pass "$q_ok" 5 5 6 3600
sc_t_eq "5 reads/s: 200 ms between evidence reads; pause 6 s" "200 6000 200 6000 200" "$(IFS=' '; echo "${SLEEPS[*]}")"

echo "== malformed evidence IDs are never put into a URL"
qs_case malformed query-set-malformed-evidence "$q_ok" 5 2 7 3600
sc_t_eq "three lines per question: EV1 read with the API link, the malformed ID skipped, EV2 read with a built path" \
  "1 EV1 true null 200|2 null false malformed evidence ID null|3 EV2 false null 200" \
  "$(jq -r 'select(.questionId == "q01-ranking") | "\(.ordinal) \(.evidenceId) \(.linkUsed) \(.skipped) \(.httpStatus)"' "${QS_RAW}/evidence.jsonl" |
    sed -e "s/${EV1}/EV1/" -e "s/${EV2}/EV2/" | tr '\n' '|' | sed 's/|$//')"
sc_t_eq "the malformed IDs are counted" "3 6" "$(sumf '"\(.evidenceSkippedMalformed) \(.evidenceReadsRequested)"')"
sc_t_nogrep "no request names the malformed ID" 'ev-..' "$STUB_LOG"

echo "== line breaks in IDs (review-report-38 findings 1 and 3)"
qs_case nlev query-set-newline-evidence "$q_ok" 5 2 7 3600
sc_t_eq "a server evidence ID with a newline: exit 0, the run goes on" 0 "$T_RC"
sc_t_eq "it is recorded as skipped (malformed), the next ID is read" \
  "1 null malformed evidence ID null|2 EV2 null 200" \
  "$(jq -r 'select(.questionId == "q01-ranking") | "\(.ordinal) \(.evidenceId) \(.skipped) \(.httpStatus)"' "${QS_RAW}/evidence.jsonl" |
    sed -e "s/${EV2}/EV2/" | tr '\n' '|' | sed 's/|$//')"
sc_t_eq "three malformed IDs counted, three reads" "3 3" "$(sumf '"\(.evidenceSkippedMalformed) \(.evidenceReadsRequested)"')"
sc_t_eq "no request was built from it (no GET for the ID without its newline)" 0 "$(grep -c "/v1/evidence/${EV1}" "$STUB_LOG" || true)"
q_nl="${SC_T_TMP}/questions-newline.json"
jq '.questions[0].questionId = "q01\n"' "$q_ok" >"$q_nl"
qs_case nlqid pass "$q_nl" 5 2 7 3600
sc_t_eq "a questionId with a trailing newline reaching the loop: local failure (exit 1) before any request" "1 0" \
  "$T_RC $(grep -c . "$STUB_LOG" || true)"
jq '.questions[0].question = 7' "$q_ok" >"$q_nl"
qs_case nonstr pass "$q_nl" 5 2 7 3600
sc_t_eq "a non-string question reaching the loop: exit 1 before any request" "1 0" "$T_RC $(grep -c . "$STUB_LOG" || true)"
jq '.questions += [{questionId: "q04"}]' "$q_ok" >"$q_nl"
qs_case missingq pass "$q_nl" 5 2 7 3600
sc_t_eq "a question without text after valid ones: the loop stops there (exit 1), never sends \"null\"" "1 3" \
  "$T_RC $(grep -c -- '-X POST' "$STUB_LOG" || true)"
sc_t_nogrep "no request body was the text null" '"question":"null"' "${QS_RAW}/responses.jsonl"

echo "== a query response without a well-formed queryId"
qs_case badqid query-set-bad-query-id "$q_ok" 5 2 7 3600
sc_t_eq "no explain read; the skip is recorded with queryId null" "no well-formed queryId in the query response null" \
  "$(jq -r '"\(.skipped) \(.queryId)"' "${QS_RAW}/explain.jsonl" | head -n 1)"
sc_t_eq "evidence lines carry queryId null too (as explain), never an empty string" "null" \
  "$(jq -r -s '[.[].queryId] | unique | map(tostring) | join(",")' "${QS_RAW}/evidence.jsonl")"

echo "== incomplete replies: HTTP 200 with curl exit 28 is not a 200 (review-report-38 finding 5)"
qs_case exit28 query-200-exit-28 "$q_ok" 5 2 7 3600
sc_t_eq "requests.csv keeps status 200 and curl exit 28" "200,28|200,28|200,28" \
  "$(awk -F, -v OFS=, 'NR > 1 { print $7, $8 }' "${QS_RAW}/requests.csv" | tr '\n' '|' | sed 's/|$//')"
sc_t_eq "responses.jsonl keeps httpStatus 200 (the truncated body is text)" "200 text" \
  "$(jq -r '"\(.httpStatus) \(.bodyKind)"' "${QS_RAW}/responses.jsonl" | head -n 1)"
sc_t_eq "not counted as HTTP 200; no explain or evidence read follows" "0 0 0" "$(sumf '"\(.queryHttp200) \(.explainRequested) \(.evidenceReadsRequested)"')"
sc_t_eq "the skip names the incomplete reply" "query HTTP 200 with curl exit 28 (incomplete reply)" "$(jq -r .skipped "${QS_RAW}/explain.jsonl" | head -n 1)"
sc_t_eq "a run of incomplete replies only is FAILED" \
  "no question got a complete HTTP 200 reply (curl exit 0) from POST /v1/query (3 sent); the run measures nothing" "$(sc_qs_failure_reason "$T_RC" "$QS_SUM")"

echo "== curl --max-filesize (the reviewer's risk)"
qs_case maxfs pass "$q_ok" 5 2 7 3600
sc_t_eq "every call passes --max-filesize ${SC_QS_BODY_MAX_BYTES}" 12 "$(grep -c -- "--max-filesize ${SC_QS_BODY_MAX_BYTES} " "$STUB_LOG" || true)"
saved_max="$SC_QS_BODY_MAX_BYTES"
SC_QS_BODY_MAX_BYTES=3000
qs_case oversize evidence-oversize "$q_ok" 5 2 7 3600
SC_QS_BODY_MAX_BYTES="$saved_max"
sc_t_eq "an evidence reply above the limit: status 200, curl exit 63, no body kept" "200 63 empty" \
  "$(jq -r '"\(.httpStatus) \(.curlExit) \(.bodyKind)"' "${QS_RAW}/evidence.jsonl" | sort -u)"
sc_t_eq "such replies are not counted as HTTP 200; queries and explain records below the limit are" "0 6 3 3" \
  "$(sumf '"\(.evidenceHttp200) \(.evidenceReadsRequested) \(.queryHttp200) \(.explainHttp200)"')"

echo "== links that are not exactly the built paths are never followed"
qs_case foreign query-set-foreign-links "$q_ok" 5 2 7 3600
sc_t_eq "explain and evidence go to the paths built from the validated IDs" \
  "POST /v1/query;GET /v1/explain/qry-stub-unkeyed;GET /v1/evidence/EV1?bundleId=BUNDLE;GET /v1/evidence/EV2?bundleId=BUNDLE" \
  "$(calls | head -n 4 | joined)"
sc_t_eq "no foreign link was used" "false false" \
  "$(jq -s -r '[.[].linkUsed] | unique | map(tostring) | join(",")' "${QS_RAW}/explain.jsonl") $(jq -s -r '[.[].linkUsed] | unique | map(tostring) | join(",")' "${QS_RAW}/evidence.jsonl")"
sc_t_nogrep "no request went to another host" 'foreign.example.org' "$STUB_LOG"
sc_t_nogrep "no request followed the jobs link" '/v1/jobs/' "$STUB_LOG"
sc_t_nogrep "no request carried the extra parameter" 'queryId=qry-x' "$STUB_LOG"

echo "== maxDurationMinutes: no question and no evidence read starts past the deadline"
qs_case deadline pass "$q_ok" 5 2 10 15
sc_t_eq "deadline 15 s, pause 10 s: two questions asked, the third not" "2 1 true q03" \
  "$(sumf '"\(.questionsSent) \(.questionsNotSent) \(.deadlineReached) \(.notSentQuestionIds | join(","))"')"
sc_t_eq "only two queries were sent" 2 "$(grep -c -- '-X POST' "$STUB_LOG" || true)"
sc_t_eq "requests.csv holds the two questions asked" 2 "$(($(wc -l <"${QS_RAW}/requests.csv") - 1))"
sc_t_grep "the cut is reported" 'question 3 of 3 and later not asked' "$QS_OUT"
sc_t_eq "a cut run with answers is not FAILED" "" "$(sc_qs_failure_reason 0 "$QS_SUM")"
qs_case deadline0 pass "$q_ok" 5 2 10 0
sc_t_eq "deadline already passed: nothing sent, all three listed" "0 3 q01-ranking,q02_coauthors,q03" \
  "$(sumf '"\(.questionsSent) \(.questionsNotSent) \(.notSentQuestionIds | join(","))"')"
sc_t_eq "no call was made" 0 "$(grep -c . "$STUB_LOG" || true)"
sc_t_eq "a run that sent nothing is FAILED" "no question was sent (maxDurationMinutes was reached before the first question)" "$(sc_qs_failure_reason 0 "$QS_SUM")"
qs_case evdeadline pass "$q_ok" 2 1 10 1
sc_t_eq "deadline 1 s at 1 read/s: the second evidence read is skipped, no further question" "1 1 1 true" \
  "$(sumf '"\(.questionsSent) \(.evidenceReadsRequested) \(.evidenceSkippedByDeadline) \(.deadlineReached)"')"
sc_t_eq "the skipped read has a line naming the reason" "2 maxDurationMinutes reached null" \
  "$(jq -r 'select(.skipped != null) | "\(.ordinal) \(.skipped) \(.httpStatus)"' "${QS_RAW}/evidence.jsonl")"

echo "== host policy: absolute links and the host in bodies (api-host-relativized-v1)"
qs_case hosts query-set-absolute-links "$q_ok" 5 2 7 3600
sc_t_eq "exit 0" 0 "$T_RC"
sc_t_eq "links are relativized before writing" "/v1/explain/qry-stub-unkeyed /v1/evidence/EV1?bundleId=BUNDLE" \
  "$(jq -r '"\(.body.links.explain) \(.body.links.evidence[0])"' "${QS_RAW}/responses.jsonl" | head -n 1 | sed -e "s/${EV1}/EV1/" -e "s/${BUNDLE}/BUNDLE/")"
sc_t_eq "other mentions of the host (any case, with a port) become <api-host> or a relative path" "Docs at /v1/docs and at <api-host>." \
  "$(jq -r '.body.answer.summary' "${QS_RAW}/responses.jsonl" | head -n 1)"
sc_t_eq "the explain body's absolute self link is relativized" "/v1/explain/qry-stub-unkeyed" "$(jq -r '.body.self' "${QS_RAW}/explain.jsonl" | head -n 1)"
sc_t_eq "after relativization the API's links equal the built paths and are used" "true true" \
  "$(jq -s -r '"\(all(.[]; .linkUsed))"' "${QS_RAW}/explain.jsonl") $(jq -r 'select(.ordinal == 1) | .linkUsed' "${QS_RAW}/evidence.jsonl" | sort -u)"
sc_t_eq "requests went to the base URL only" 1 "$(awk '{ print $NF }' "$STUB_LOG" | sed -E 's|^(https://[^/]*)/.*|\1|' | sort -u | grep -c . || true)"
if grep -rqiF -- "$HOST" "$QS_RAW"; then sc_t_fail "no raw file holds the API host"; else sc_t_pass "no raw file holds the API host"; fi
sc_t_eq "bodies in which the host was rewritten are counted (3 responses, 3 explain records)" 6 "$(sumf .bodiesWithApiHost)"
if sc_qs_raw_leaks "$QS_RAW" "$HOST" >/dev/null; then sc_t_fail "the query-set leak scan passes the rewritten raw files"; else sc_t_pass "the query-set leak scan passes the rewritten raw files"; fi
if sc_experiment_raw_leaks "$QS_RAW" >/dev/null; then sc_t_fail "the shared secret scan passes them"; else sc_t_pass "the shared secret scan passes them"; fi

echo "== host policy: sc_qs_line on single bodies"
body="${SC_T_TMP}/body.txt"
line() { printf '%s' "$1" >"$body"; sc_qs_line '{"questionId":"q"}' "$body" "$HOST"; }
sc_t_eq "an object key holding the host is rewritten too" '{"<api-host>":"/x"}' \
  "$(line "{\"${HOST}\":\"https://${HOST}:8443/x\"}" | jq -c .body)"
sc_t_eq "another host is left as it is" '"https://other.example.org/a"' "$(line '"https://other.example.org/a"' | jq -c .body)"
sc_t_eq "a longer name containing the host is rewritten (never left half-visible)" '"<api-host>.evil"' "$(line "\"${HOST^^}.evil\"" | jq -c .body)"
sc_t_eq "a non-JSON body is kept as text, rewritten" '{"bodyKind":"text","body":"<html>502 at <api-host></html>"}' \
  "$(line "<html>502 at ${HOST}</html>" | jq -c '{bodyKind, body}')"
sc_t_eq "a non-JSON body is capped at 4096 code points" "4096" "$(line "$(printf 'é%.0s' {1..5000})" | jq '.body | length')"
straddle="$(line "$(printf 'a%.0s' {1..4093})${HOST} and more")"
sc_t_eq "a host straddling code point 4096 is rewritten before the cut (no host prefix left; review-report-38 finding 4)" "4096 false <ap" \
  "$(jq -r '"\(.body | length) \(.body | ascii_downcase | contains("api")) \(.body[-3:])"' <<<"$straddle")"
sc_t_eq "an empty body" '{"bodyKind":"empty","body":null}' "$(line '' | jq -c '{bodyKind, body}')"
head -c $((SC_QS_BODY_MAX_BYTES + 1)) /dev/zero | tr '\0' 'a' >"$body"
sc_t_eq "a body above 4 MiB is omitted with its size" "omitted $((SC_QS_BODY_MAX_BYTES + 1)) null" \
  "$(sc_qs_line '{"questionId":"q"}' "$body" "$HOST" | jq -r '"\(.bodyKind) \(.bodyBytes) \(.body)"')"
sc_t_eq "no request: bodyKind none" '{"bodyKind":"none","body":null}' "$(sc_qs_line '{"questionId":"q"}' - "$HOST" | jq -c '{bodyKind, body}')"
sc_t_eq "the host of a base URL with a port" "api.example.test" "$(sc_qs_api_host 'https://API.Example.test:8443')"

echo "== FAILED on HTTP failure paths"
STUB_KEY="other_$(printf 'Z%.0s' {1..40})"
export STUB_KEY
qs_case unauth pass "$q_ok" 5 2 7 3600
sc_t_eq "HTTP 401 on the first query: exit 3, the loop stops at once" "3 1" "$T_RC $(grep -c . "$STUB_LOG" || true)"
sc_t_eq "the stop and the questions not asked are in the summary" "true 1 2 q02_coauthors,q03" \
  "$(sumf '"\(.stoppedOnAuthFailure) \(.questionsSent) \(.questionsNotSent) \(.notSentQuestionIds | join(","))"')"
sc_t_eq "the 401 reply is recorded" "401 401" \
  "$(jq -r .httpStatus "${QS_RAW}/responses.jsonl") $(awk -F, 'NR == 2 { print $7 }' "${QS_RAW}/requests.csv")"
sc_t_grep "the FAILED reason names the authorization failure" '^HTTP 401 or 403 from the API: .* stopped after 1 of 3 questions$' <(sc_qs_failure_reason "$T_RC" "$QS_SUM")
export STUB_KEY="$KEY"
qs_case ev403 evidence-403 "$q_ok" 5 2 7 3600
sc_t_eq "HTTP 403 on an evidence read: exit 3 right after it" "3" "$T_RC"
sc_t_eq "calls: query, explain, one evidence read" "POST /v1/query;GET /v1/explain/qry-stub-unkeyed;GET /v1/evidence/EV1?bundleId=BUNDLE" "$(calls | joined)"
sc_t_eq "the 403 evidence reply is recorded" "403" "$(jq -r .httpStatus "${QS_RAW}/evidence.jsonl")"
sc_t_grep "FAILED reason" '^HTTP 401 or 403 from the API' <(sc_qs_failure_reason "$T_RC" "$QS_SUM")
qs_case q503 query-503 "$q_ok" 5 2 7 3600
sc_t_eq "HTTP 503 on every query: exit 0, every question still asked once (no re-ask)" "0 3 3 0" \
  "$T_RC $(grep -c -- '-X POST' "$STUB_LOG" || true) $(sumf '"\(.questionsSent) \(.queryHttp200)"')"
sc_t_eq "no explain or evidence read follows a failed query; the skip is recorded" "query HTTP 503|query HTTP 503|query HTTP 503" \
  "$(jq -r .skipped "${QS_RAW}/explain.jsonl" | tr '\n' '|' | sed 's/|$//')"
sc_t_eq "requests.csv carries the error code" "503,SERVICE_UNAVAILABLE,," "$(awk -F, -v OFS=, 'NR == 2 { print $7, $9, $10, $11 }' "${QS_RAW}/requests.csv")"
sc_t_eq "a run in which no question got HTTP 200 is FAILED" "no question got a complete HTTP 200 reply (curl exit 0) from POST /v1/query (3 sent); the run measures nothing" \
  "$(sc_qs_failure_reason "$T_RC" "$QS_SUM")"
sc_t_eq "a local failure of the loop is FAILED" "the query-set loop failed locally (exit 1)" "$(sc_qs_failure_reason 1 "$QS_SUM")"
jq '.queryHttp200 = 1' "$QS_SUM" >"${SC_T_TMP}/partial-summary.json"
sc_t_eq "some failed questions do not fail the run" "" "$(sc_qs_failure_reason 0 "${SC_T_TMP}/partial-summary.json")"
sc_t_eq "an unreadable summary is FAILED" "the query-set summary is unreadable" "$(sc_qs_failure_reason 0 "${SC_T_TMP}/absent.json")"
# The runner turns every reason into fail_run (a FAILED run-record.json, exit 72), after recording
# the summary; static check of run_query_set.
qs_body="$(awk '/^run_query_set\(\) [{]/ { on = 1 } on { print } on && /^}$/ { exit }' "$runner")"
# shellcheck disable=SC2016 # literal script text to find, not expansions
l_run="$(grep -n -F 'sc_qs_run "${raw}/questions.json" "$raw" "$work" "$base_url" "$timeout_ms" "$max" "$pause" "$cap" "$rate" "$deadline" "$summary" || qs_rc=$?' <<<"$qs_body" | cut -d: -f1)"
# shellcheck disable=SC2016
l_rec="$(grep -n -F 'querySet:$s[0]' <<<"$qs_body" | cut -d: -f1)"
# shellcheck disable=SC2016
l_reason="$(grep -n -F 'qs_reason="$(sc_qs_failure_reason "$qs_rc" "$summary")"' <<<"$qs_body" | cut -d: -f1)"
# shellcheck disable=SC2016
l_fail="$(grep -n -F '[[ -z "$qs_reason" ]] || fail_run "$qs_reason"' <<<"$qs_body" | cut -d: -f1)"
if [[ -n "$l_run" && -n "$l_rec" && -n "$l_reason" && -n "$l_fail" ]] && ((l_run < l_rec && l_rec < l_reason && l_reason < l_fail)); then
  sc_t_pass "run_query_set: loop, summary into runIds.querySet, then fail_run on any failure reason"
else
  sc_t_fail "run_query_set wiring (lines ${l_run:-?} ${l_rec:-?} ${l_reason:-?} ${l_fail:-?})"
fi
sc_t_eq "run_query_set makes no AWS CLI call of its own (Bedrock quotas and CloudWatch through the query-load helpers)" "" \
  "$(grep -nE '(^|[^A-Za-z0-9_])(sc_)?aws[[:space:]]' <<<"$qs_body" || true)"
qs_lib="$(awk '/^# Kind query-set \(Phase 15 work order 117/ { on = 1 } on && /^# Run guard of the experiment runner/ { exit } on { print }' "$lib")"
sc_t_eq "the query-set library section makes no AWS CLI call" "" "$(grep -nE '(^|[^A-Za-z0-9_])(sc_)?aws[[:space:]]+[a-z]' <<<"$qs_lib" | grep -v '^[0-9]*:#' || true)"

echo "== leak scan over kept bodies (sc_qs_leaks)"
scan="${SC_T_TMP}/raw-scan"
mkdir -p "$scan"
cp "${SC_T_TMP}/raw-pass/responses.jsonl" "${SC_T_TMP}/raw-pass/evidence.jsonl" "$scan/"
printf '{"title":"DOI 10.1145/3292500.3330701, release 1.2.3.4, and 198.51.100.230"}\n' >"${scan}/benign.jsonl"
export TF_VAR_ingress_allowed_cidrs='["198.51.100.23/32"]'
if sc_qs_raw_leaks "$scan" "$HOST" >/dev/null; then sc_t_fail "clean bodies, a DOI, a version number and a longer address pass"; else sc_t_pass "clean bodies, a DOI, a version number and a longer address pass"; fi
leak_case() { # leak_case <description> <text> <expected location>
  local f="${scan}/case.jsonl" got
  printf '{"a":1}\n{"content":"%s"}\n' "$2" >"$f"
  got="$(sc_qs_raw_leaks "$scan" "$HOST" || echo none)"
  sc_t_eq "$1" "$3" "$got"
  if [[ -n "$2" ]] && grep -qF -- "$2" <<<"$got"; then sc_t_fail "$1: the location never holds the text"; fi
  rm -f "$f"
}
leak_case "the experiment API key in a body" "token ${KEY} here" "case.jsonl:2 "
leak_case "the API host in a body (upper case)" "see ${HOST^^}" "case.jsonl:2 "
leak_case "an IPv4 CIDR" "allowed 203.0.113.7/32 only" "case.jsonl:2 "
leak_case "an address of TF_VAR_ingress_allowed_cidrs" "from 198.51.100.23 today" "case.jsonl:2 "
printf '{"content":"plain"}\n' >"${scan}/case.jsonl"
sc_t_eq "without scripts/lib/ingress.sh the ingress check fails closed (agent-report-139)" "ingress-address-scan:unavailable " \
  "$(unset -f sc_ingress_address_locations; sc_qs_leaks "$scan" "$HOST" "${scan}/case.jsonl" || echo none)"
rm -f "${scan}/case.jsonl"
sc_t_eq "sc_qs_leaks reads no ingress variable itself (only scripts/lib/ingress.sh does)" "" \
  "$(awk '/^sc_qs_leaks\(\) [{]/ { on = 1 } on { print } on && /^}$/ { exit }' "$lib" | grep -E '\$\{?TF_VAR_ingress_allowed_cidrs' || true)"
leak_case "plain text passes" "plain text" "none"
unset TF_VAR_ingress_allowed_cidrs
printf 'x\n' >"${scan}/unreadable.jsonl"
chmod 000 "${scan}/unreadable.jsonl"
if [[ -r "${scan}/unreadable.jsonl" ]]; then
  sc_t_pass "an unreadable file is a location (skipped: running as a user who can read mode 000 files)"
else
  sc_t_eq "an unreadable file is a location (fail closed)" "unreadable.jsonl:unreadable " "$(sc_qs_raw_leaks "$scan" "$HOST" || echo none)"
fi
chmod 600 "${scan}/unreadable.jsonl"
rm -f "${scan}/unreadable.jsonl"
printf '{"runId":"r","x":"%s"}\n' "$HOST" >"${scan}/run-record.json"
if sc_qs_raw_leaks "$scan" "$HOST" >/dev/null; then sc_t_fail "run-record.json is left to its own check"; else sc_t_pass "run-record.json is left to its own check"; fi
sc_t_eq "the record's own check finds the host" "run-record.json:1 " "$(sc_qs_leaks "$scan" "$HOST" "${scan}/run-record.json" || echo none)"
# shellcheck disable=SC2016 # literal script text to find, not expansions
l_scan_qs="$(line_of 'if [[ "$kind" == "query-set" ]] && leaks="$(sc_qs_raw_leaks "$raw" "$api_host")"; then')"
l_success="$(line_of 'status="SUCCEEDED"')"
# shellcheck disable=SC2016
l_rec_qs="$(line_of 'if [[ -n "$(sc_experiment_record_leaks "${raw}/run-record.json" "$kind" "$api_host")" ]]; then')"
# shellcheck disable=SC2016
l_scan_all="$(line_of 'leaks="$(sc_experiment_raw_leaks "$raw")"')"
if [[ -n "$l_scan_qs" && -n "$l_success" && -n "$l_rec_qs" && -n "$l_scan_all" ]] && ((l_scan_all < l_scan_qs && l_scan_qs < l_success && l_success < l_rec_qs)); then
  sc_t_pass "the runner runs the shared scan, then the query-set scan, before SUCCEEDED, and checks the record after it"
else
  sc_t_fail "runner scan order (lines ${l_scan_all:-?} ${l_scan_qs:-?} ${l_success:-?} ${l_rec_qs:-?})"
fi

echo "== FAILED runs are leak-scanned too (review-report-38 finding 2)"
fl="${SC_T_TMP}/raw-failed"
mkdir -p "$fl"
cp "${SC_T_TMP}/raw-pass/responses.jsonl" "$fl/"
sc_t_eq "clean raw files: no locations" "" "$(sc_experiment_failed_leaks "$fl" query-set "$HOST")"
sc_t_eq "a missing raw directory: nothing, no failure" "" "$(sc_experiment_failed_leaks "${SC_T_TMP}/no-such-raw" query-set "$HOST")"
printf '{"content":"k %s"}\n' "$KEY" >"${fl}/evidence.jsonl"
printf 'x\nkey %s%s\n' "AKIA" "ABCDEFGHIJKLMNOP" >"${fl}/requests.csv"
sc_t_eq "query-set: the shared scan, then the query-set scan, locations only" "requests.csv:2 evidence.jsonl:1 " \
  "$(sc_experiment_failed_leaks "$fl" query-set "$HOST")"
sc_t_eq "another kind: the shared scan only" "requests.csv:2 " "$(sc_experiment_failed_leaks "$fl" query-load "")"
printf '{"x":"%s"}\n' "$HOST" >"${fl}/run-record.json"
sc_t_eq "the record: a query-set value (the host)" "run-record.json " "$(sc_experiment_record_leaks "${fl}/run-record.json" query-set "$HOST")"
sc_t_eq "the record: the host is not a shared pattern for another kind" "" "$(sc_experiment_record_leaks "${fl}/run-record.json" query-load "")"
printf '{"x":"%s%s"}\n' "AKIA" "ABCDEFGHIJKLMNOP" >"${fl}/run-record.json"
sc_t_eq "the record: a shared pattern for any kind" "run-record.json " "$(sc_experiment_record_leaks "${fl}/run-record.json" query-load "")"
sc_t_eq "no record: nothing" "" "$(sc_experiment_record_leaks "${fl}/absent.json" query-set "$HOST")"
sc_t_eq "the reason note: locations only, and the human decides" \
  "; the leak scan of the raw results found secret-like text or a refused value at a.jsonl:1 b.csv:2 (the text is not printed): the human decides before committing" \
  "$(sc_experiment_leak_note "a.jsonl:1 b.csv:2 ")"

# The runner's two FAILED-path functions, copied here; the copy must equal the runner's text (read
# only, never run), and a synthetic driver runs the copy under the real run guard.
# shellcheck disable=SC2016 # literal function text (copied and compared), not expansions
FAILED_LEAK_SCAN_FN='failed_leak_scan() {
  [[ "$leak_scan_done" == "true" ]] && return 0
  leak_hits="$(sc_experiment_failed_leaks "$raw" "$kind" "$api_host")"
  [[ -z "$leak_hits" ]] || reason="${reason}$(sc_experiment_leak_note "$leak_hits")"
  leak_scan_done=true
}'
# shellcheck disable=SC2016
RECORD_FAILED_FN='record_failed() {
  status="FAILED"
  reason="$1"
  failed_leak_scan
  write_run_record || return 1
  leak_hits+="$(sc_experiment_record_leaks "${raw}/run-record.json" "$kind" "$api_host")"
  SC_RUN_LEAK_HITS="$leak_hits"
}'
fn_text() { awk -v f="^$1\\\\(\\\\) [{]" '$0 ~ f { on = 1 } on { print } on && /^}$/ { exit }' "$runner"; }
sc_t_eq "the runner's failed_leak_scan is the tested copy" "$FAILED_LEAK_SCAN_FN" "$(fn_text failed_leak_scan)"
sc_t_eq "the runner's record_failed (the guard's writer) is the tested copy" "$RECORD_FAILED_FN" "$(fn_text record_failed)"
fail_body="$(fn_text fail_run)"
l_fscan="$(grep -n -m 1 '^  failed_leak_scan$' <<<"$fail_body" | cut -d: -f1)"
l_fwrite="$(grep -n -m 1 'write_run_record' <<<"$fail_body" | cut -d: -f1)"
# shellcheck disable=SC2016 # literal script text to find, not expansions
l_frec="$(grep -n -m 1 -F 'leak_hits+="$(sc_experiment_record_leaks "${raw}/run-record.json" "$kind" "$api_host")"' <<<"$fail_body" | cut -d: -f1)"
if [[ -n "$l_fscan" && -n "$l_fwrite" && -n "$l_frec" ]] && ((l_fscan < l_fwrite && l_fwrite < l_frec)); then
  sc_t_pass "fail_run scans the raw files before the FAILED record and the record after it"
else
  sc_t_fail "fail_run scan order (lines ${l_fscan:-?} ${l_fwrite:-?} ${l_frec:-?})"
fi
sc_t_eq "fail_run's message on a hit says the human decides, never commit" 1 \
  "$(grep -c 'the human decides how to handle them before anything is committed"$' <<<"$fail_body" || true)"
driver="${SC_T_TMP}/failed-scan-driver.sh"
# shellcheck disable=SC2016 # literal driver text, expanded by the driver, not here
{
  printf '%s\n' '#!/usr/bin/env bash' 'set -euo pipefail' "IFS=\$'\\n\\t'" 'SC_NAME="failed-scan-driver"' \
    '# shellcheck source=/dev/null' 'source "$1/scripts/lib/common.sh"' '# shellcheck source=/dev/null' 'source "$1/scripts/lib/experiment.sh"' \
    '# shellcheck source=/dev/null' 'source "$1/scripts/lib/ingress.sh"' \
    'raw="$2"; kind="$3"; api_host="$4"; plant="$5"' 'leak_hits=""; leak_scan_done=false; status=""; reason=""' \
    "write_run_record() { jq -n --arg s \"\$status\" --arg r \"\$reason\" '{status:\$s, reason:\$r}' >\"\${raw}/run-record.json\"; }"
  printf '%s\n' "$FAILED_LEAK_SCAN_FN" "$RECORD_FAILED_FN"
  printf '%s\n' 'sc_run_guard_install record_failed' 'mkdir "$raw"' 'sc_run_guard_activate' \
    'printf "{\"n\":1}\n" >"${raw}/requests.csv"' \
    '[[ "$plant" != "key" ]] || printf "{\"content\":\"%s\"}\n" "$SCHOLARCHAIN_EXPERIMENT_API_KEY" >"${raw}/evidence.jsonl"' \
    'sc_run_step "query-set: question 2/3 q02"' \
    '# interrupt: the first scan (fail_run'"'"'s, here called directly) is cut by SIGTERM before it' \
    '# completes; the guard'"'"'s writer must scan again (the second call reports a location).' \
    'if [[ "$plant" == "interrupt" ]]; then' \
    '  sc_experiment_failed_leaks() {' \
    '    if [[ ! -e "${raw}.first-scan" ]]; then : >"${raw}.first-scan"; kill -TERM "$PPID_MAIN"; sleep 1; return 0; fi' \
    '    : >"${raw}.second-scan"; printf "rescanned.jsonl:9 "' \
    '  }' \
    '  PPID_MAIN=$$' \
    '  reason="explicit failure"' \
    '  failed_leak_scan' \
    '  sleep 5' \
    'fi' \
    'false'
} >"$driver"
fs_case() { # fs_case <name> <plant>: runs the driver; sets FS_RAW, FS_RC
  FS_RAW="${SC_T_TMP}/fs-${1}/raw"
  mkdir -p "$(dirname "$FS_RAW")"
  FS_RC=0
  bash "$driver" "$SC_T_REPO" "$FS_RAW" query-set "$HOST" "$2" >"${FS_RAW}.out" 2>&1 || FS_RC=$?
}
fs_case leak key
sc_t_eq "an unplanned failure with a key in a body: exit 72, status FAILED" "72 FAILED" "$FS_RC $(jq -r .status "${FS_RAW}/run-record.json" 2>/dev/null)"
sc_t_eq "the FAILED reason names the step and the location, and says the human decides" \
  "unplanned exit (exit code 1) during step: query-set: question 2/3 q02; the leak scan of the raw results found secret-like text or a refused value at evidence.jsonl:1 (the text is not printed): the human decides before committing" \
  "$(jq -r .reason "${FS_RAW}/run-record.json" 2>/dev/null)"
sc_t_nogrep "neither the record nor the output holds the key" "$KEY" "${FS_RAW}/run-record.json" "${FS_RAW}.out"
sc_t_grep "the guard's message says the human decides before committing" 'the leak scan found secret-like text or a refused value at evidence\.jsonl:1 .*the human decides how to handle them before anything is committed' "${FS_RAW}.out"
sc_t_nogrep "and never says to commit" 'commit it; failed runs are never discarded' "${FS_RAW}.out"
sc_t_eq "the guard's output names the hit once (the writer cannot rewrite the guard's own reason; review-report-39)" 1 \
  "$(grep -o 'evidence\.jsonl:1' "${FS_RAW}.out" | grep -c . || true)"
fs_case interrupt interrupt
sc_t_eq "a scan interrupted by SIGTERM: exit 72, the guard's writer scanned again" "72 yes yes" \
  "$FS_RC $([[ -e "${FS_RAW}.first-scan" ]] && echo yes || echo no) $([[ -e "${FS_RAW}.second-scan" ]] && echo yes || echo no)"
sc_t_eq "the FAILED reason names the signal and the location of the second scan" \
  "interrupted by signal TERM during step: query-set: question 2/3 q02; the leak scan of the raw results found secret-like text or a refused value at rescanned.jsonl:9 (the text is not printed): the human decides before committing" \
  "$(jq -r .reason "${FS_RAW}/run-record.json" 2>/dev/null)"
sc_t_grep "and the guard says the human decides" 'at rescanned\.jsonl:9 .*the human decides how to handle them before anything is committed' "${FS_RAW}.out"
fs_case clean none
sc_t_eq "a clean FAILED run: exit 72, no leak note in the reason" "72 unplanned exit (exit code 1) during step: query-set: question 2/3 q02" \
  "$FS_RC $(jq -r .reason "${FS_RAW}/run-record.json" 2>/dev/null)"
sc_t_grep "and the guard says to commit it" 'commit it; failed runs are never discarded' "${FS_RAW}.out"

sc_t_done test-experiment-query-set
