#!/usr/bin/env bash
# Offline self-tests of scripts/smoke-test.sh against stub aws and curl. Owner: infra-engineer.
# Covers the pass path and failing cases for each HTTP check added in Phase 13: a claim citing
# an evidence ID outside the answer's evidence bundle (Q2), an evidence fetch that fails (E1), a
# replay that creates a new query (I1: once without the Idempotent-Replayed header, and, after
# Phase 13 review F4, once WITH the header but a new queryId and once with the header but another
# answer hash, so the queryId and answer-hash comparison is tested on its own), a key reuse with
# another body that is accepted or answered with the wrong error code (I2), an executed plan
# beyond the configured graphLimit, vectorLimit or maxPathDepth, with no plan, for another queryId,
# with another schemaVersion or with a non-200 status (X1; review-report-02 R1), a wrong status on the
# expected error path (ERR), and a missing API key; plus the skip path when no API runs. Phase 14
# work order 01: the base URL comes from the outputs' api_base_url when SCHOLARCHAIN_API_BASE_URL
# is unset (never from the ALB's DNS name), running APIs with no known base URL fail (check HTTP),
# and the query names the latest configured analysis window and "top 5". Phase 14 repair 08
# (R2:scan): a plain image manifest tag, an OCI index and a Docker manifest list resolved to their
# single linux/amd64 image (attestations ignored, also one that claims linux/amd64), an index with
# zero or two such images, a tag that is another artifact, CRITICAL > 0 on a manifest and on the
# index's image, IN_PROGRESS then COMPLETE, a timeout, ScanNotFoundException until the end and
# then COMPLETE, FAILED and UNSUPPORTED_IMAGE without waiting, a failing call, the poll-bound
# validation, the imageScan record (schema smoke-test-v3), and a static check that smoke-test.sh
# makes only the three read-only ECR calls. Phase 14 repair 10 adds: an explicit "CRITICAL": 0,
# PENDING then COMPLETE, --scan-wait-seconds 0 (one findings call; COMPLETE passes, IN_PROGRESS
# fails), a failing batch-get-image, a batch-get-image failures[] entry, describe-images without a
# digest, and a check that SCAN_OS/SCAN_ARCH match every runtime_platform value in
# infra/terraform/*.tf (read only; scratch ARM64, single-line, Windows and non-literal copies
# must fail). Phase 14 repair 31 adds: an abstained answer (synthesis truncated at max_tokens, the
# deploy 2 failure) still fails Q1, and http.abstentions records the queryId, the claim count, the
# summary's reason codes and stop reason, the explain record's stage issue codes and model attempt
# numbers, with malformed codes dropped and no summary text, issue message, model ID, question
# text, IPv4 literal or key recorded; and the same when the explain record cannot be read
# (schema smoke-test-v4). It also
# asserts that the API key never appears in any output, evidence file or curl command line, and
# that every curl call has a timeout. No real AWS or HTTP call is possible (harness sc_t_isolate
# refuses to run otherwise).
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"

sc_t_isolate
sc_t_tmp

SHA="$(printf 'a%.0s' {1..40})"
REPO="111111111111.dkr.ecr.us-east-1.amazonaws.com/scholarchain-course-services"
KEY="StubKey-$(printf 'k%.0s' {1..40})"
export STUB_SHA="$SHA" STUB_REPO="$REPO" STUB_KEY="$KEY"

# write_outputs <file> <services on: true|false> [api_base_url output; default when on:
# https://api.outputs.example]
write_outputs() {
  local base="${3-https://api.outputs.example}"
  jq -n --arg repo "$REPO" --arg sha "$SHA" --argjson on "$2" --arg base "$base" '
    def svcs: ["query-api","jobs-api","evidence-api","graph-api","explain-api","query-worker"];
    def apis: ["query-api","jobs-api","evidence-api","graph-api","explain-api"];
    {region:{value:"us-east-1"}, account_id:{value:"111111111111"}, image_tag:{value:$sha},
     ecr_repository_url:{value:$repo}, ecs_cluster_name:{value:"scholarchain-course-cluster"},
     ecs_services:{value:(if $on then (svcs | map({(.): 1}) | add) else {} end)},
     task_definition_arns:{value:(svcs | map({(.): ("arn:aws:ecs:us-east-1:111111111111:task-definition/" + . + ":7")}) | add)},
     pipeline_task_definition_arns:{value:(["storage-loader","embed-enqueue","embed-work"] | map({(.): ("arn:aws:ecs:us-east-1:111111111111:task-definition/p-" + . + ":3")}) | add)},
     dynamodb_tables:{value:{"artifact-registry":"scholarchain-course-artifact-registry","query-audit":"scholarchain-course-query-audit"}},
     buckets:{value:{raw:"scholarchain-course-raw-111111111111", reports:"scholarchain-course-reports-111111111111"}},
     vector_bucket:{value:"scholarchain-course-vectors-111111111111"},
     vector_indexes:{value:{metrics:"metric-summaries"}},
     vector_index_sets:{value:{bedrock:{researchers:"researcher-profile-v1"}, voyage:{researchers:"researcher-profile-v2"}}},
     queues:{value:{"query-job":"https://sqs.us-east-1.amazonaws.com/111111111111/scholarchain-course-query-job"}},
     pipeline_state_machine_arn:{value:"arn:aws:states:us-east-1:111111111111:stateMachine:scholarchain-course-pipeline"},
     service_rollback_state_machine_arn:{value:"arn:aws:states:us-east-1:111111111111:stateMachine:scholarchain-course-service-rollback"},
     alb_dns_name:{value:(if $on then "scholarchain-course-api-1.us-east-1.elb.amazonaws.com" else "" end)},
     api_base_url:{value:(if $on then $base else "" end)},
     api_target_groups:{value:(if $on then (apis | map({(.): ("arn:aws:elasticloadbalancing:us-east-1:111111111111:targetgroup/scholarchain-course-" + . + "/0123456789abcdef")}) | add) else {} end)},
     toggles:{value:{services:$on, ingress:$on}}}' >"$1"
  # CASE_NO_INDEX_SETS=1: outputs of a stack from before Phase 15 work order 43 (no vector_index_sets).
  if [[ -n "${CASE_NO_INDEX_SETS:-}" ]]; then
    jq 'del(.vector_index_sets)' "$1" >"$1.tmp" && mv -- "$1.tmp" "$1"
  fi
}

# run_case <name> <scenario> <with key: yes|no> <services: true|false>: runs the smoke test; sets
# CASE_DIR and CASE_RC. CASE_ENV_BASE_URL (default https://api.scholarchain.example; empty means
# unset) is exported as SCHOLARCHAIN_API_BASE_URL; CASE_OUTPUTS_BASE_URL, when set, replaces the
# outputs' api_base_url (empty means no URL in the outputs). CASE_ECR selects the stub's ECR
# scenario (STUB_ECR; default manifest); CASE_SCAN_ARGS holds extra smoke-test.sh words separated
# by spaces (the documented --scan-poll-seconds and --scan-wait-seconds options).
run_case() {
  local name="$1" scenario="$2" with_key="$3" on="$4"
  local env_base="${CASE_ENV_BASE_URL-https://api.scholarchain.example}"
  CASE_DIR="${SC_T_TMP}/${name}"
  mkdir -p "${CASE_DIR}/state" "${CASE_DIR}/evidence"
  if [[ -n "${CASE_OUTPUTS_BASE_URL+x}" ]]; then
    write_outputs "${CASE_DIR}/outputs.json" "$on" "$CASE_OUTPUTS_BASE_URL"
  else
    write_outputs "${CASE_DIR}/outputs.json" "$on"
  fi
  : >"${CASE_DIR}/calls.log"
  local -a env_args=(STUB_LOG="${CASE_DIR}/calls.log" STUB_STATE="${CASE_DIR}/state" STUB_SCENARIO="$scenario")
  [[ "$with_key" != "yes" ]] || env_args+=(SCHOLARCHAIN_SMOKE_API_KEY="$KEY")
  [[ -z "$env_base" ]] || env_args+=(SCHOLARCHAIN_API_BASE_URL="$env_base")
  [[ -z "${CASE_ECR:-}" ]] || env_args+=(STUB_ECR="$CASE_ECR")
  local -a extra=()
  [[ -z "${CASE_SCAN_ARGS:-}" ]] || IFS=' ' read -r -a extra <<<"$CASE_SCAN_ARGS"
  set +e
  env "${env_args[@]}" bash "${SC_T_REPO}/scripts/smoke-test.sh" --env course --expect-sha "$SHA" \
    --outputs-file "${CASE_DIR}/outputs.json" --evidence-dir "${CASE_DIR}/evidence" "${extra[@]}" >"${CASE_DIR}/stdout" 2>"${CASE_DIR}/stderr"
  CASE_RC=$?
  set -e
}

# result <check id>: true, false, or missing, from the case's smoke-test.json.
result() {
  jq -r --arg c "$1" '[.results[] | select(.check == $c) | .passed] | if length == 0 then "missing" else (.[0] | tostring) end' \
    "${CASE_DIR}/evidence/smoke-test.json" 2>/dev/null || echo "missing"
}

no_leak() {
  sc_t_nogrep "$1: the API key appears in no output or evidence file" "$KEY" \
    "${CASE_DIR}/stdout" "${CASE_DIR}/stderr" "${CASE_DIR}/evidence/smoke-test.json" "${CASE_DIR}/calls.log"
  if grep -E '^curl ' "${CASE_DIR}/calls.log" | grep -qv -- '--max-time'; then
    sc_t_fail "$1: every curl call has --max-time"
  else
    sc_t_pass "$1: every curl call has --max-time"
  fi
  sc_t_nogrep "$1: no Authorization header on a curl command line" "Authorization" "${CASE_DIR}/calls.log"
}

echo "== smoke-test: pass path"
run_case pass pass yes true
sc_t_eq "pass: exit code" 0 "$CASE_RC"
for c in R1 R2 R2:scan R3:query-api R4:query-api:revision S1:scholarchain-course-query-audit S5 S6 \
  H1 H2 H3:query-api H3:explain-api Q1 Q2 E1 X1 I1 I2 ERR H4:query-api H4:jobs-api H4:evidence-api H4:explain-api; do
  sc_t_eq "pass: ${c} passed" true "$(result "$c")"
done
sc_t_eq "pass: no failures recorded" 0 "$(jq -r .failures "${CASE_DIR}/evidence/smoke-test.json")"
sc_t_eq "pass: executed plan recorded" 6 "$(jq -r .http.executedPlan.maxPathDepth "${CASE_DIR}/evidence/smoke-test.json")"
sc_t_eq "pass: configured bound recorded" 100 "$(jq -r .http.configuredBounds.graphLimit "${CASE_DIR}/evidence/smoke-test.json")"
sc_t_eq "pass: requested window recorded" 2015 "$(jq -r .http.query.requestedWindow.startYear "${CASE_DIR}/evidence/smoke-test.json")"
sc_t_eq "pass: requested window end recorded" 2026 "$(jq -r .http.query.requestedWindow.endYear "${CASE_DIR}/evidence/smoke-test.json")"
# Phase 14 work order 01: the window must be a configured analysis window (graph.windows), the
# only windows with stored rankings; the workflow abstains on any other window.
cfg_windows="$(sed -n 's/^  windows:[[:space:]]*\[\(.*\)\].*/\1/p' "${SC_T_REPO}/infra/config/scholarchain-config-course.yaml" | head -n 1 | tr -d '" ')"
recorded_window="$(jq -r '.http.query.requestedWindow | "\(.startYear)-\(.endYear)"' "${CASE_DIR}/evidence/smoke-test.json")"
if [[ -n "$cfg_windows" && ",${cfg_windows}," == *",${recorded_window},"* ]]; then
  sc_t_pass "pass: the requested window ${recorded_window} is one of graph.windows (${cfg_windows})"
else
  sc_t_fail "pass: the requested window ${recorded_window} is one of graph.windows (${cfg_windows})"
fi
sc_t_grep "pass: the question asks for the top 5 in that window" \
  'top 5 researchers with the most distinct coauthors between 2015 and 2026\?' \
  <(jq -r .http.query.question "${CASE_DIR}/evidence/smoke-test.json")
sc_t_grep "pass: SCHOLARCHAIN_API_BASE_URL takes precedence over the outputs" '^curl .*https://api\.scholarchain\.example/v1/' "${CASE_DIR}/calls.log"
sc_t_nogrep "pass: the outputs URL is not used when the variable is set" "api.outputs.example" "${CASE_DIR}/calls.log"
sc_t_grep "pass: RESULT PASS line" '^==> \[smoke-test\] RESULT PASS' "${CASE_DIR}/stdout"
sc_t_eq "pass: no abstention recorded for a non-abstaining answer" '[]' "$(jq -c .http.abstentions "${CASE_DIR}/evidence/smoke-test.json")"
sc_t_nogrep "pass: no abstention line printed" 'abstained: reason codes' "${CASE_DIR}/stdout"
no_leak pass
# Phase 15 work order 43 (decision-14): S3 checks every index of both embedding index sets
# (vector_index_sets), not only the active set in vector_indexes.
sc_t_eq "pass: S3 checks the Bedrock set's index" true "$(result S3:researcher-profile-v1)"
sc_t_eq "pass: S3 checks the Voyage set's index" true "$(result S3:researcher-profile-v2)"
sc_t_eq "pass: with vector_index_sets, vector_indexes is not read" missing "$(result S3:metric-summaries)"
sc_t_grep "pass: get-index was called for the Voyage set's index" 's3vectors get-index .*--index-name researcher-profile-v2' "${CASE_DIR}/calls.log"

echo "== smoke-test: outputs without vector_index_sets (stack before work order 43)"
CASE_NO_INDEX_SETS=1 run_case legacy-index-sets pass yes true
sc_t_eq "legacy-index-sets: exit code" 0 "$CASE_RC"
sc_t_eq "legacy-index-sets: S3 falls back to vector_indexes" true "$(result S3:metric-summaries)"
sc_t_eq "legacy-index-sets: no set index is checked" missing "$(result S3:researcher-profile-v2)"

echo "== smoke-test: a claim cites an evidence ID missing from the answer's evidence bundle"
run_case missing missing-evidence yes true
sc_t_eq "missing-evidence: exit code 50" 50 "$CASE_RC"
sc_t_eq "missing-evidence: Q2 failed" false "$(result Q2)"
sc_t_eq "missing-evidence: E1 failed (nothing valid to fetch)" false "$(result E1)"
sc_t_eq "missing-evidence: Q1 still passed" true "$(result Q1)"
no_leak missing-evidence

echo "== smoke-test: the cited evidence cannot be fetched"
run_case ev404 evidence-404 yes true
sc_t_eq "evidence-404: exit code 50" 50 "$CASE_RC"
sc_t_eq "evidence-404: E1 failed" false "$(result E1)"
sc_t_eq "evidence-404: H4 evidence-api failed" false "$(result H4:evidence-api)"
sc_t_eq "evidence-404: Q2 passed" true "$(result Q2)"

echo "== smoke-test: the replay creates a duplicate query"
run_case dup duplicate-replay yes true
sc_t_eq "duplicate-replay: exit code 50" 50 "$CASE_RC"
sc_t_eq "duplicate-replay: I1 failed" false "$(result I1)"
sc_t_eq "duplicate-replay: Q1 passed" true "$(result Q1)"
sc_t_eq "duplicate-replay: I2 passed" true "$(result I2)"
no_leak duplicate-replay

# detail <check id>: the detail text of a check in the case's smoke-test.json.
detail() {
  jq -r --arg c "$1" '[.results[] | select(.check == $c) | .detail][0] // ""' "${CASE_DIR}/evidence/smoke-test.json" 2>/dev/null || true
}

echo "== smoke-test: the replay claims Idempotent-Replayed but carries a new queryId (review F4)"
run_case replaynewq replay-new-query yes true
sc_t_eq "replay-new-query: exit code 50" 50 "$CASE_RC"
sc_t_eq "replay-new-query: I1 failed although the replay header was present" false "$(result I1)"
sc_t_grep "replay-new-query: the replay header was seen" 'Idempotent-Replayed true' <(detail I1)
sc_t_grep "replay-new-query: the detail names the new queryId" 'queryId qry-stub-2 \(first qry-stub-1\)' <(detail I1)
sc_t_eq "replay-new-query: Q1 passed" true "$(result Q1)"
sc_t_eq "replay-new-query: I2 passed" true "$(result I2)"

echo "== smoke-test: the replay claims Idempotent-Replayed, same queryId, other answer hash (review F4)"
run_case replaynewh replay-new-hash yes true
sc_t_eq "replay-new-hash: exit code 50" 50 "$CASE_RC"
sc_t_eq "replay-new-hash: I1 failed" false "$(result I1)"
sc_t_grep "replay-new-hash: same queryId, different hash in the detail" 'queryId qry-stub-1 \(first qry-stub-1\), same answer hash false' <(detail I1)

echo "== smoke-test: the same Idempotency-Key with another body is accepted (review F4)"
run_case conflictok conflict-accepted yes true
sc_t_eq "conflict-accepted: exit code 50" 50 "$CASE_RC"
sc_t_eq "conflict-accepted: I2 failed" false "$(result I2)"
sc_t_eq "conflict-accepted: I1 passed" true "$(result I1)"
sc_t_grep "conflict-accepted: the detail shows the 200" '^-> 200 ' <(detail I2)

echo "== smoke-test: the same Idempotency-Key with another body is 409 with another code (review F4)"
run_case conflictcode conflict-wrong-code yes true
sc_t_eq "conflict-wrong-code: exit code 50" 50 "$CASE_RC"
sc_t_eq "conflict-wrong-code: I2 failed" false "$(result I2)"
sc_t_grep "conflict-wrong-code: the detail shows the code" '^-> 409 CONFLICT ' <(detail I2)

echo "== smoke-test: the executed plan exceeds the configured bounds or is missing (review F4)"
run_case overbound explain-over-bound yes true
sc_t_eq "explain-over-bound: exit code 50" 50 "$CASE_RC"
sc_t_eq "explain-over-bound: X1 failed" false "$(result X1)"
sc_t_eq "explain-over-bound: explain-api still served 200 (H4)" true "$(result H4:explain-api)"
sc_t_eq "explain-over-bound: the executed plan is recorded as served" 101 "$(jq -r .http.executedPlan.graphLimit "${CASE_DIR}/evidence/smoke-test.json")"
run_case overdepth explain-over-depth yes true
sc_t_eq "explain-over-depth: exit code 50" 50 "$CASE_RC"
sc_t_eq "explain-over-depth: X1 failed" false "$(result X1)"
run_case noplan explain-no-plan yes true
sc_t_eq "explain-no-plan: exit code 50" 50 "$CASE_RC"
sc_t_eq "explain-no-plan: X1 failed" false "$(result X1)"
sc_t_eq "explain-no-plan: Q1, I1 and I2 passed" "true,true,true" "$(result Q1),$(result I1),$(result I2)"

# Phase 13 review-report-02 R1: one scenario per remaining X1 condition (vectorLimit bound, queryId
# equality, schemaVersion, HTTP status), each violating only that condition, so removing any
# single X1 condition from smoke-test.sh fails this suite.
echo "== smoke-test: each remaining X1 condition fails on its own (review R1)"
run_case overvector explain-over-vector yes true
sc_t_eq "explain-over-vector: exit code 50" 50 "$CASE_RC"
sc_t_eq "explain-over-vector: X1 failed" false "$(result X1)"
sc_t_eq "explain-over-vector: the executed plan is recorded as served" 51 "$(jq -r .http.executedPlan.vectorLimit "${CASE_DIR}/evidence/smoke-test.json")"
sc_t_eq "explain-over-vector: the configured bound is 50" 50 "$(jq -r .http.configuredBounds.vectorLimit "${CASE_DIR}/evidence/smoke-test.json")"
sc_t_eq "explain-over-vector: Q1, E1, I1, I2 and H4 explain-api passed" "true,true,true,true,true" \
  "$(result Q1),$(result E1),$(result I1),$(result I2),$(result H4:explain-api)"
run_case otherquery explain-other-query yes true
sc_t_eq "explain-other-query: exit code 50" 50 "$CASE_RC"
sc_t_eq "explain-other-query: X1 failed" false "$(result X1)"
sc_t_eq "explain-other-query: graph, vector and depth bounds were within limits" "100,50,6" \
  "$(jq -r '.http.executedPlan | "\(.graphLimit),\(.vectorLimit),\(.maxPathDepth)"' "${CASE_DIR}/evidence/smoke-test.json")"
sc_t_eq "explain-other-query: Q1 and H4 explain-api passed" "true,true" "$(result Q1),$(result H4:explain-api)"
run_case wrongschema explain-wrong-schema yes true
sc_t_eq "explain-wrong-schema: exit code 50" 50 "$CASE_RC"
sc_t_eq "explain-wrong-schema: X1 failed" false "$(result X1)"
sc_t_eq "explain-wrong-schema: Q1 and H4 explain-api passed" "true,true" "$(result Q1),$(result H4:explain-api)"
run_case wrongstatus explain-wrong-status yes true
sc_t_eq "explain-wrong-status: exit code 50" 50 "$CASE_RC"
sc_t_eq "explain-wrong-status: X1 failed" false "$(result X1)"
sc_t_grep "explain-wrong-status: the detail shows the 202" '^GET /v1/explain/\{queryId\} -> 202;' <(detail X1)
sc_t_eq "explain-wrong-status: H4 explain-api failed" false "$(result H4:explain-api)"
sc_t_eq "explain-wrong-status: Q1, I1 and I2 passed" "true,true,true" "$(result Q1),$(result I1),$(result I2)"

echo "== smoke-test: wrong status on the expected error path"
run_case wrongerr wrong-error-status yes true
sc_t_eq "wrong-error-status: exit code 50" 50 "$CASE_RC"
sc_t_eq "wrong-error-status: ERR failed" false "$(result ERR)"
sc_t_eq "wrong-error-status: I1 passed" true "$(result I1)"

# Phase 14 repair 31: an abstained answer records diagnosable reason data (deploy 2 recorded only
# "abstained true") without changing pass/fail, and records nothing beyond the allowed grammars.
# abst <jq path>: a compact value of the case's first abstention entry.
abst() { jq -c ".http.abstentions[0]${1}" "${CASE_DIR}/evidence/smoke-test.json" 2>/dev/null || echo "unreadable"; }
# abst_no_leak <case>: none of the stub summary's or issue message's private text is recorded or
# printed (prose, issue message, an IPv4 literal, the question in the diagnostics, the model ID).
abst_no_leak() {
  local f
  for f in "STUB-SUMMARY-PROSE" "STUB-ISSUE-MESSAGE" "10.20.30.40" "10.1.2.3" "STUBMODELID" "lower_case" "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"; do
    sc_t_nogrep "$1: '${f}' appears in no output or evidence file" "$f" \
      "${CASE_DIR}/stdout" "${CASE_DIR}/stderr" "${CASE_DIR}/evidence/smoke-test.json"
  done
  if jq -c '.http.abstentions' "${CASE_DIR}/evidence/smoke-test.json" | grep -qE '[0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}|top 5|researchers|cannot answer|STUB|Bearer'; then
    sc_t_fail "$1: the abstention entries hold no IPv4 literal, question text or summary"
  else
    sc_t_pass "$1: the abstention entries hold no IPv4 literal, question text or summary"
  fi
  sc_t_eq "$1: the question is recorded once (http.query.question only)" 1 \
    "$(grep -o 'top 5 researchers' "${CASE_DIR}/evidence/smoke-test.json" | wc -l | tr -d ' ')"
}

echo "== smoke-test: an abstained answer (synthesis truncated at max_tokens) records its reason (repair 31)"
run_case abstained abstained-truncated yes true
sc_t_eq "abstained: exit code 50 (pass/fail unchanged)" 50 "$CASE_RC"
sc_t_eq "abstained: Q1 failed" false "$(result Q1)"
sc_t_eq "abstained: Q2 and E1 failed (no claim)" "false,false" "$(result Q2),$(result E1)"
sc_t_eq "abstained: X1, I1, I2 and ERR passed" "true,true,true,true" "$(result X1),$(result I1),$(result I2),$(result ERR)"
sc_t_grep "abstained: the Q1 detail names the summary's reason codes" \
  'abstained true reasons SYNTHESIS_FAILED,OUTPUT_TRUNCATED \(expected' <(detail Q1)
sc_t_eq "abstained: two entries (Q1, then the I1 replay)" '["Q1","I1"]' "$(jq -c '[.http.abstentions[].check]' "${CASE_DIR}/evidence/smoke-test.json")"
sc_t_eq "abstained: queryId recorded" '"qry-stub-1"' "$(abst .queryId)"
sc_t_eq "abstained: claim count recorded" 0 "$(abst .claims)"
sc_t_eq "abstained: summary reason codes (malformed ones dropped)" '["SYNTHESIS_FAILED","OUTPUT_TRUNCATED"]' "$(abst .summaryReasonCodes)"
sc_t_eq "abstained: summary stop reason" '["max_tokens"]' "$(abst .summaryStopReasons)"
sc_t_eq "abstained: explain stage issues (malformed stage or code dropped, no message)" \
  '[{"stage":"answer-synthesis","code":"OUTPUT_TRUNCATED"}]' "$(abst .explainIssues)"
sc_t_eq "abstained: explain model attempts (numbers and outcome only, no model ID)" \
  '[{"attempt":1,"outcome":"INVALID_OUTPUT","outputTokens":2048}]' "$(abst .explainModelAttempts)"
sc_t_eq "abstained: union of reason codes" '["SYNTHESIS_FAILED","OUTPUT_TRUNCATED"]' "$(abst .reasonCodes)"
sc_t_eq "abstained: configured maxOutputTokens recorded from the course configuration" \
  "$(sed -n 's/^  maxOutputTokens:[[:space:]]*\([0-9][0-9]*\)[[:space:]]*$/\1/p' "${SC_T_REPO}/infra/config/scholarchain-config-course.yaml" | head -n 1)" \
  "$(abst .configuredMaxOutputTokens)"
sc_t_eq "abstained: the I1 entry has the same codes and no explain read" '["SYNTHESIS_FAILED","OUTPUT_TRUNCATED"],null' \
  "$(jq -c '.http.abstentions[1] | .summaryReasonCodes, .explainIssues' "${CASE_DIR}/evidence/smoke-test.json" | paste -sd, -)"
sc_t_grep "abstained: the log line names the codes" \
  'Q1 abstained: reason codes SYNTHESIS_FAILED,OUTPUT_TRUNCATED; explain issue codes answer-synthesis:OUTPUT_TRUNCATED' "${CASE_DIR}/stdout"
abst_no_leak abstained
no_leak abstained

echo "== smoke-test: an abstained answer whose explain record cannot be read (repair 31)"
run_case abstnoexp abstained-explain-404 yes true
sc_t_eq "abstained-explain-404: exit code 50" 50 "$CASE_RC"
sc_t_eq "abstained-explain-404: Q1 and X1 failed" "false,false" "$(result Q1),$(result X1)"
sc_t_eq "abstained-explain-404: summary codes still recorded" '["SYNTHESIS_FAILED","OUTPUT_TRUNCATED"]' "$(abst .reasonCodes)"
sc_t_eq "abstained-explain-404: explain issues and attempts null (not read)" "null,null" "$(abst .explainIssues),$(abst .explainModelAttempts)"
sc_t_eq "abstained-explain-404: queryId recorded" '"qry-stub-1"' "$(abst .queryId)"
abst_no_leak abstained-explain-404
no_leak abstained-explain-404

echo "== smoke-test: APIs running but no API key"
run_case nokey pass no true
sc_t_eq "no-key: exit code 50" 50 "$CASE_RC"
sc_t_eq "no-key: AUTH failed" false "$(result AUTH)"
sc_t_eq "no-key: H1 still ran and passed" true "$(result H1)"
sc_t_eq "no-key: Q1 did not run" missing "$(result Q1)"
sc_t_grep "no-key: the message names the variable" 'SCHOLARCHAIN_SMOKE_API_KEY is not set' "${CASE_DIR}/stdout"

echo "== smoke-test: services off (course defaults): HTTP checks skipped"
run_case off pass yes false
sc_t_eq "services-off: exit code" 0 "$CASE_RC"
sc_t_grep "services-off: skip is reported" 'HTTP checks skipped' "${CASE_DIR}/stdout"
if grep -q '^curl ' "${CASE_DIR}/calls.log"; then sc_t_fail "services-off: curl was not called"; else sc_t_pass "services-off: curl was not called"; fi
sc_t_eq "services-off: http record is null" null "$(jq -c .http "${CASE_DIR}/evidence/smoke-test.json")"

echo "== smoke-test: base URL from the outputs' api_base_url (SCHOLARCHAIN_API_BASE_URL unset)"
CASE_ENV_BASE_URL="" run_case outurl pass yes true
sc_t_eq "outputs-url: exit code" 0 "$CASE_RC"
sc_t_eq "outputs-url: Q1 passed" true "$(result Q1)"
sc_t_grep "outputs-url: curl calls go to the outputs' api_base_url" '^curl .*https://api\.outputs\.example/v1/' "${CASE_DIR}/calls.log"
sc_t_nogrep "outputs-url: the ALB DNS name is never called" "elb.amazonaws.com" "${CASE_DIR}/calls.log"
sc_t_eq "outputs-url: base URL recorded" "https://api.outputs.example" "$(jq -r .http.baseUrl "${CASE_DIR}/evidence/smoke-test.json")"

echo "== smoke-test: APIs behind the ALB but no base URL anywhere: fail, never skip"
CASE_ENV_BASE_URL="" CASE_OUTPUTS_BASE_URL="" run_case nourl pass yes true
sc_t_eq "no-base-url: exit code 50" 50 "$CASE_RC"
sc_t_eq "no-base-url: HTTP check failed" false "$(result HTTP)"
sc_t_eq "no-base-url: Q1 did not run" missing "$(result Q1)"
if grep -q '^curl ' "${CASE_DIR}/calls.log"; then sc_t_fail "no-base-url: curl was not called"; else sc_t_pass "no-base-url: curl was not called"; fi
sc_t_nogrep "no-base-url: the skip message is not printed" "HTTP checks skipped" "${CASE_DIR}/stdout"

echo "== smoke-test: unhealthy ALB target"
export STUB_TG_STATE=unhealthy
run_case unhealthy pass yes true
unset STUB_TG_STATE
sc_t_eq "unhealthy-target: exit code 50" 50 "$CASE_RC"
sc_t_eq "unhealthy-target: H3 query-api failed" false "$(result H3:query-api)"

# ---------------------------------------------------------------------------------------------
# R2:scan (Phase 14 repair 08). Services off, so only the revision and stack checks run. The stub
# digests (scripts/tests/stubs/aws): index 1..1, linux/amd64 image 2..2, attestation 3..3,
# linux/arm64 image 4..4. The stub refuses a findings query by tag and answers
# ScanNotFoundException for the index digest, as ECR did in deploy 2.
# ---------------------------------------------------------------------------------------------
D_IDX="sha256:$(printf '1%.0s' {1..64})"
D_IMG="sha256:$(printf '2%.0s' {1..64})"

# scan <jq path>: a value of the case's imageScan record.
scan() { jq -r ".imageScan${1}" "${CASE_DIR}/evidence/smoke-test.json" 2>/dev/null || echo "unreadable"; }
# scan_calls <pattern>: the number of logged aws calls matching the extended regex.
scan_calls() { grep -cE -- "$1" "${CASE_DIR}/calls.log" || true; }

# scan_case <name> <STUB_ECR scenario> [smoke-test options]: services off.
scan_case() {
  local name="$1" ecr="$2" words
  shift 2
  words="$(IFS=' '; printf '%s' "$*")"
  CASE_ECR="$ecr" CASE_SCAN_ARGS="$words" run_case "$name" pass yes false
}

echo "== smoke-test R2:scan: the pass path records the scan of a plain image manifest"
run_case scanpass pass yes false
sc_t_eq "scan-manifest: exit code" 0 "$CASE_RC"
sc_t_eq "scan-manifest: schema smoke-test-v4" smoke-test-v4 "$(jq -r .schemaVersion "${CASE_DIR}/evidence/smoke-test.json")"
sc_t_eq "scan-manifest: R2:scan passed" true "$(result R2:scan)"
sc_t_eq "scan-manifest: scanned digest is the tag's manifest" "$D_IMG" "$(scan .scannedDigest)"
sc_t_eq "scan-manifest: resolved from the manifest" manifest "$(scan .resolvedFrom)"
sc_t_eq "scan-manifest: status, CRITICAL count, polls" "COMPLETE,0,1" "$(scan .status),$(scan .critical),$(scan .polls)"
sc_t_eq "scan-manifest: severity counts recorded" '{"HIGH":3,"MEDIUM":1}' "$(jq -c .imageScan.severityCounts "${CASE_DIR}/evidence/smoke-test.json")"
sc_t_eq "scan-manifest: default bounds recorded (poll 10 s, wait 300 s)" "10,300" "$(scan .pollIntervalSeconds),$(scan .maxWaitSeconds)"
sc_t_eq "scan-manifest: completion time recorded" "2026-11-15T23:32:51+00:00" "$(scan .scanCompletedAt)"
sc_t_eq "scan-manifest: no batch-get-image for a plain manifest" 0 "$(scan_calls '^aws .* ecr batch-get-image ')"
sc_t_eq "scan-manifest: no findings query by tag" 0 "$(scan_calls 'describe-image-scan-findings .*imageTag=')"

echo "== smoke-test R2:scan: an OCI image index resolves to its linux/amd64 image (attestation ignored)"
scan_case scanindex index
sc_t_eq "scan-index: exit code" 0 "$CASE_RC"
sc_t_eq "scan-index: R2:scan passed" true "$(result R2:scan)"
sc_t_eq "scan-index: tag digest and media type recorded" "${D_IDX},application/vnd.oci.image.index.v1+json" "$(scan .tagDigest),$(scan .tagMediaType)"
sc_t_eq "scan-index: scanned digest is the linux/amd64 child" "$D_IMG" "$(scan .scannedDigest)"
sc_t_eq "scan-index: resolved from the index, platform linux/amd64" "index,linux/amd64" "$(scan .resolvedFrom),$(scan .platform)"
sc_t_eq "scan-index: one batch-get-image of the index digest" 1 "$(scan_calls "^aws .* ecr batch-get-image .*imageDigest=${D_IDX}")"
sc_t_eq "scan-index: findings queried for the child digest" 1 "$(scan_calls "describe-image-scan-findings .*imageDigest=${D_IMG}")"
sc_t_eq "scan-index: findings never queried for the index digest" 0 "$(scan_calls "describe-image-scan-findings .*imageDigest=${D_IDX}")"
sc_t_grep "scan-index: the detail names the child and the index" "image of index ${D_IDX:0:19}\\) COMPLETE: CRITICAL findings 0" <(detail R2:scan)

echo "== smoke-test R2:scan: a Docker manifest list resolves to its Docker v2 amd64 manifest"
scan_case scandocker index-docker
sc_t_eq "scan-docker-list: exit code" 0 "$CASE_RC"
sc_t_eq "scan-docker-list: scanned digest is the amd64 child" "$D_IMG" "$(scan .scannedDigest)"

echo "== smoke-test R2:scan: an attestation that claims linux/amd64 is still ignored"
scan_case scanattamd index-att-amd64
sc_t_eq "scan-attestation-amd64: exit code" 0 "$CASE_RC"
sc_t_eq "scan-attestation-amd64: scanned digest is the image, not the attestation" "$D_IMG" "$(scan .scannedDigest)"

echo "== smoke-test R2:scan: CRITICAL findings in the index's image fail (the deploy 2 image)"
scan_case scanidxcrit index-critical
sc_t_eq "scan-index-critical: exit code 50" 50 "$CASE_RC"
sc_t_eq "scan-index-critical: R2:scan failed" false "$(result R2:scan)"
sc_t_eq "scan-index-critical: CRITICAL count and scanned digest recorded" "2,${D_IMG}" "$(scan .critical),$(scan .scannedDigest)"
sc_t_grep "scan-index-critical: the detail shows the count" 'COMPLETE: CRITICAL findings 2; counts \{"CRITICAL":2,' <(detail R2:scan)
sc_t_eq "scan-index-critical: the other checks still ran (S6 passed)" true "$(result S6)"

echo "== smoke-test R2:scan: an index without exactly one linux/amd64 image fails"
scan_case scannoamd index-no-amd64
sc_t_eq "scan-index-no-amd64: exit code 50" 50 "$CASE_RC"
sc_t_eq "scan-index-no-amd64: R2:scan failed" false "$(result R2:scan)"
sc_t_grep "scan-index-no-amd64: the detail names the count" 'holds 0 linux/amd64 image manifests' <(detail R2:scan)
sc_t_eq "scan-index-no-amd64: no findings query" 0 "$(scan_calls 'describe-image-scan-findings')"
sc_t_eq "scan-index-no-amd64: no scanned digest recorded" null "$(scan .scannedDigest)"
scan_case scantwoamd index-two-amd64
sc_t_eq "scan-index-two-amd64: exit code 50" 50 "$CASE_RC"
sc_t_grep "scan-index-two-amd64: the detail names the count" 'holds 2 linux/amd64 image manifests' <(detail R2:scan)

echo "== smoke-test R2:scan: a tag that is neither an image manifest nor an index fails"
scan_case scanartifact other-artifact
sc_t_eq "scan-other-artifact: exit code 50" 50 "$CASE_RC"
sc_t_grep "scan-other-artifact: the detail names the artifact type" 'neither an image manifest nor an image index .*attestation' <(detail R2:scan)

echo "== smoke-test R2:scan: CRITICAL > 0 on a plain manifest fails"
scan_case scancrit critical
sc_t_eq "scan-critical: exit code 50" 50 "$CASE_RC"
sc_t_eq "scan-critical: R2:scan failed with CRITICAL 1" "false,1" "$(result R2:scan),$(scan .critical)"

echo "== smoke-test R2:scan: IN_PROGRESS, then COMPLETE within the wait"
scan_case scanprogress progress --scan-poll-seconds 1 --scan-wait-seconds 5
sc_t_eq "scan-progress: exit code" 0 "$CASE_RC"
sc_t_eq "scan-progress: R2:scan passed" true "$(result R2:scan)"
sc_t_eq "scan-progress: three polls, two intervals waited" "3,2" "$(scan .polls),$(scan .waitedSeconds)"
sc_t_eq "scan-progress: the bounds used are recorded" "1,5" "$(scan .pollIntervalSeconds),$(scan .maxWaitSeconds)"

echo "== smoke-test R2:scan: still IN_PROGRESS at the end of the wait (timeout)"
scan_case scantimeout in-progress --scan-poll-seconds 1 --scan-wait-seconds 2
sc_t_eq "scan-timeout: exit code 50" 50 "$CASE_RC"
sc_t_eq "scan-timeout: R2:scan failed" false "$(result R2:scan)"
sc_t_eq "scan-timeout: bounded to 1 + wait/poll = 3 polls" "3,3" "$(scan .polls),$(scan_calls 'describe-image-scan-findings')"
sc_t_grep "scan-timeout: the detail says timed out" "still IN_PROGRESS after 2s \\(3 polls, every 1s, at most 2s\\): timed out" <(detail R2:scan)
sc_t_eq "scan-timeout: status recorded" IN_PROGRESS "$(scan .status)"

echo "== smoke-test R2:scan: ScanNotFoundException until the end of the wait"
scan_case scannotfound not-found --scan-poll-seconds 1 --scan-wait-seconds 2
sc_t_eq "scan-not-found: exit code 50" 50 "$CASE_RC"
sc_t_eq "scan-not-found: R2:scan failed" false "$(result R2:scan)"
sc_t_eq "scan-not-found: polled 3 times, status SCAN_NOT_FOUND" "3,SCAN_NOT_FOUND" "$(scan .polls),$(scan .status)"
sc_t_grep "scan-not-found: the detail names the digest and the exception" "no scan exists for ${D_IMG} .*after 2s.*ScanNotFoundException" <(detail R2:scan)

echo "== smoke-test R2:scan: ScanNotFoundException first, then COMPLETE (scan registered late)"
scan_case scanlate not-found-then-complete --scan-poll-seconds 1 --scan-wait-seconds 5
sc_t_eq "scan-late: exit code" 0 "$CASE_RC"
sc_t_eq "scan-late: passed after 2 polls" "true,2" "$(result R2:scan),$(scan .polls)"

echo "== smoke-test R2:scan: FAILED and UNSUPPORTED_IMAGE fail at once, without waiting"
scan_case scanfailed failed --scan-poll-seconds 1 --scan-wait-seconds 5
sc_t_eq "scan-failed: exit code 50" 50 "$CASE_RC"
sc_t_eq "scan-failed: one poll, status FAILED" "1,FAILED" "$(scan .polls),$(scan .status)"
sc_t_grep "scan-failed: the detail names the status" 'ended with status FAILED: The scan failed\.' <(detail R2:scan)
scan_case scanunsupported unsupported --scan-poll-seconds 1 --scan-wait-seconds 5
sc_t_eq "scan-unsupported: exit code 50" 50 "$CASE_RC"
sc_t_eq "scan-unsupported: one poll, status UNSUPPORTED_IMAGE" "1,UNSUPPORTED_IMAGE" "$(scan .polls),$(scan .status)"

echo "== smoke-test R2:scan: a findings call that keeps failing"
scan_case scancallerr call-error --scan-poll-seconds 1 --scan-wait-seconds 1
sc_t_eq "scan-call-error: exit code 50" 50 "$CASE_RC"
sc_t_eq "scan-call-error: status CALL_FAILED after 2 polls" "CALL_FAILED,2" "$(scan .status),$(scan .polls)"
sc_t_grep "scan-call-error: the detail carries the error" 'still failing after 1s \(2 polls\): .*AccessDeniedException' <(detail R2:scan)

# Phase 14 repair 10 (code-reviewer minor findings on repair 08): the cases below.
echo "== smoke-test R2:scan: an explicit \"CRITICAL\": 0 in the counts passes"
scan_case scancritzero critical-zero
sc_t_eq "scan-critical-zero: exit code" 0 "$CASE_RC"
sc_t_eq "scan-critical-zero: R2:scan passed with CRITICAL 0" "true,0" "$(result R2:scan),$(scan .critical)"
sc_t_eq "scan-critical-zero: the explicit zero is recorded in the counts" '{"CRITICAL":0,"HIGH":2}' "$(jq -c .imageScan.severityCounts "${CASE_DIR}/evidence/smoke-test.json")"
sc_t_grep "scan-critical-zero: the detail shows CRITICAL findings 0" 'COMPLETE: CRITICAL findings 0; counts \{"CRITICAL":0,"HIGH":2\}' <(detail R2:scan)

echo "== smoke-test R2:scan: PENDING, then COMPLETE within the wait (polled again, not failed)"
scan_case scanpending pending-then-complete --scan-poll-seconds 1 --scan-wait-seconds 5
sc_t_eq "scan-pending: exit code" 0 "$CASE_RC"
sc_t_eq "scan-pending: R2:scan passed" true "$(result R2:scan)"
sc_t_eq "scan-pending: two polls, one interval waited, status COMPLETE" "2,1,COMPLETE" "$(scan .polls),$(scan .waitedSeconds),$(scan .status)"
sc_t_eq "scan-pending: two findings calls" 2 "$(scan_calls 'describe-image-scan-findings')"

echo "== smoke-test R2:scan: --scan-wait-seconds 0 makes exactly one findings call"
scan_case scanwait0ok manifest --scan-wait-seconds 0
sc_t_eq "scan-wait-0-complete: exit code" 0 "$CASE_RC"
sc_t_eq "scan-wait-0-complete: R2:scan passed" true "$(result R2:scan)"
sc_t_eq "scan-wait-0-complete: exactly one findings call, one poll, nothing waited" "1,1,0" \
  "$(scan_calls 'describe-image-scan-findings'),$(scan .polls),$(scan .waitedSeconds)"
sc_t_eq "scan-wait-0-complete: wait 0 recorded" 0 "$(scan .maxWaitSeconds)"
scan_case scanwait0prog in-progress --scan-wait-seconds 0
sc_t_eq "scan-wait-0-in-progress: exit code 50" 50 "$CASE_RC"
sc_t_eq "scan-wait-0-in-progress: R2:scan failed" false "$(result R2:scan)"
sc_t_eq "scan-wait-0-in-progress: exactly one findings call, one poll, nothing waited" "1,1,0" \
  "$(scan_calls 'describe-image-scan-findings'),$(scan .polls),$(scan .waitedSeconds)"
sc_t_grep "scan-wait-0-in-progress: the detail says timed out" "still IN_PROGRESS after 0s \\(1 polls, every 10s, at most 0s\\): timed out" <(detail R2:scan)

echo "== smoke-test R2:scan: a failing batch-get-image of the index fails"
scan_case scanbgierr index-bgi-error
sc_t_eq "scan-bgi-error: exit code 50" 50 "$CASE_RC"
sc_t_eq "scan-bgi-error: R2:scan failed" false "$(result R2:scan)"
sc_t_grep "scan-bgi-error: the detail names the call and the index digest" "^batch-get-image of the image index ${D_IDX} failed$" <(detail R2:scan)
sc_t_eq "scan-bgi-error: one batch-get-image call, no findings query" "1,0" \
  "$(scan_calls '^aws .* ecr batch-get-image '),$(scan_calls 'describe-image-scan-findings')"
sc_t_eq "scan-bgi-error: no scanned digest recorded" null "$(scan .scannedDigest)"

echo "== smoke-test R2:scan: batch-get-image with a non-empty failures[] fails (even with an image returned)"
scan_case scanbgifail index-bgi-failures
sc_t_eq "scan-bgi-failures: exit code 50" 50 "$CASE_RC"
sc_t_eq "scan-bgi-failures: R2:scan failed" false "$(result R2:scan)"
sc_t_grep "scan-bgi-failures: the detail names the failure code and reason" \
  "^batch-get-image reported failures for the image index ${D_IDX}: ImageNotFound: Requested image not found$" <(detail R2:scan)
sc_t_eq "scan-bgi-failures: no findings query" 0 "$(scan_calls 'describe-image-scan-findings')"
sc_t_eq "scan-bgi-failures: no scanned digest recorded" null "$(scan .scannedDigest)"

echo "== smoke-test R2:scan: describe-images returns no digest"
scan_case scannodigest no-digest
sc_t_eq "scan-no-digest: exit code 50" 50 "$CASE_RC"
sc_t_eq "scan-no-digest: R2 passed (the tag exists), R2:scan failed" "true,false" "$(result R2),$(result R2:scan)"
sc_t_grep "scan-no-digest: the detail says so" "^describe-images returned no digest for scholarchain-course-services:${SHA:0:12}$" <(detail R2:scan)
sc_t_eq "scan-no-digest: no batch-get-image, no findings query" "0,0" \
  "$(scan_calls '^aws .* ecr batch-get-image '),$(scan_calls 'describe-image-scan-findings')"
sc_t_eq "scan-no-digest: status NOT_RUN, no digests recorded" "NOT_RUN,,null" "$(scan .status),$(scan .tagDigest),$(scan .scannedDigest)"

echo "== smoke-test R2:scan: the poll bounds are validated"
for bad in "--scan-poll-seconds 0" "--scan-poll-seconds 61" "--scan-poll-seconds 08" "--scan-wait-seconds 1801" \
  "--scan-wait-seconds -1" "--scan-wait-seconds 5s"; do
  scan_case scanbad manifest "${bad%% *}" "${bad#* }"
  sc_t_eq "scan-bounds: '${bad}' is refused with exit 2" 2 "$CASE_RC"
done

# ---------------------------------------------------------------------------------------------
# R2:scan platform (Phase 14 repair 10): smoke-test.sh picks the index child for SCAN_OS/SCAN_ARCH.
# Those must be the task definitions' runtime platform in infra/terraform (read only here). Every
# operating_system_family and cpu_architecture occurrence is counted, also several on one line
# (single-line blocks), and each must be a string literal that maps to SCAN_OS (LINUX -> linux,
# WINDOWS_SERVER_* -> windows) and SCAN_ARCH (X86_64 -> amd64, ARM64 -> arm64). A value that maps
# to nothing (a variable, an unknown literal) fails, and so does a mention not in `key = value`
# form or a runtime_platform block without both attributes, so the check cannot pass by not seeing.
# ---------------------------------------------------------------------------------------------
smoke_src="${SC_T_REPO}/scripts/smoke-test.sh"
SCAN_OS_SRC="$(sed -n 's/^SCAN_OS="\([a-z0-9]*\)"$/\1/p' "$smoke_src")"
SCAN_ARCH_SRC="$(sed -n 's/^SCAN_ARCH="\([a-z0-9]*\)"$/\1/p' "$smoke_src")"

# platform_check <tf file...>: sets PLAT_ERR (empty when every value maps to SCAN_OS/SCAN_ARCH)
# and PLAT_BLOCKS, PLAT_OS_N, PLAT_ARCH_N (occurrence counts over all files).
platform_check() {
  local f m key val want got words
  PLAT_ERR=""
  PLAT_BLOCKS=0
  PLAT_OS_N=0
  PLAT_ARCH_N=0
  words=0
  for f in "$@"; do
    PLAT_BLOCKS=$((PLAT_BLOCKS + $({ grep -oE '\bruntime_platform\b' "$f" || true; } | wc -l)))
    words=$((words + $({ grep -oE '\b(operating_system_family|cpu_architecture)\b' "$f" || true; } | wc -l)))
    while IFS= read -r m; do
      key="${m%%=*}"
      key="${key//[[:space:]]/}"
      val="${m#*=}"
      val="${val//[[:space:]]/}"
      got=""
      if [[ "$key" == "operating_system_family" ]]; then
        PLAT_OS_N=$((PLAT_OS_N + 1))
        want="SCAN_OS ${SCAN_OS_SRC}"
        case "$val" in
          '"LINUX"') got="linux" ;;
          '"WINDOWS_SERVER_'*) got="windows" ;;
        esac
        [[ -n "$got" && "$got" == "$SCAN_OS_SRC" ]] ||
          PLAT_ERR+="${f##*/}: ${key} ${val:-<none>} maps to ${got:-nothing}, not smoke-test.sh ${want}; "
      else
        PLAT_ARCH_N=$((PLAT_ARCH_N + 1))
        want="SCAN_ARCH ${SCAN_ARCH_SRC}"
        case "$val" in
          '"X86_64"') got="amd64" ;;
          '"ARM64"') got="arm64" ;;
        esac
        [[ -n "$got" && "$got" == "$SCAN_ARCH_SRC" ]] ||
          PLAT_ERR+="${f##*/}: ${key} ${val:-<none>} maps to ${got:-nothing}, not smoke-test.sh ${want}; "
      fi
    done < <(grep -oE '\b(operating_system_family|cpu_architecture)[[:space:]]*=[[:space:]]*[^[:space:],}]*' "$f" || true)
  done
  ((words == PLAT_OS_N + PLAT_ARCH_N)) ||
    PLAT_ERR+="$((words - PLAT_OS_N - PLAT_ARCH_N)) mention(s) not in key = value form; "
  ((PLAT_OS_N >= 1 && PLAT_ARCH_N >= 1)) || PLAT_ERR+="no runtime platform value found; "
  ((PLAT_OS_N == PLAT_BLOCKS && PLAT_ARCH_N == PLAT_BLOCKS)) ||
    PLAT_ERR+="${PLAT_BLOCKS} runtime_platform block(s) but ${PLAT_OS_N} operating_system_family and ${PLAT_ARCH_N} cpu_architecture value(s); "
}

echo "== smoke-test R2:scan: SCAN_OS/SCAN_ARCH match the task definitions' runtime_platform"
if [[ "$(grep -c '^SCAN_OS=' "$smoke_src"),$(grep -c '^SCAN_ARCH=' "$smoke_src")" == "1,1" && -n "$SCAN_OS_SRC" && -n "$SCAN_ARCH_SRC" ]]; then
  sc_t_pass "platform: smoke-test.sh sets SCAN_OS and SCAN_ARCH once each (${SCAN_OS_SRC}/${SCAN_ARCH_SRC})"
else
  sc_t_fail "platform: smoke-test.sh sets SCAN_OS and SCAN_ARCH once each, as plain literals"
fi
compute_tf="${SC_T_REPO}/infra/terraform/compute.tf"
platform_check "$compute_tf"
sc_t_eq "platform: compute.tf runtime_platform values map to SCAN_OS/SCAN_ARCH ${SCAN_OS_SRC}/${SCAN_ARCH_SRC}" "" "$PLAT_ERR"
if ((PLAT_BLOCKS >= 1)); then
  sc_t_pass "platform: compute.tf has ${PLAT_BLOCKS} runtime_platform block(s) (${PLAT_OS_N} os, ${PLAT_ARCH_N} arch values checked)"
else
  sc_t_fail "platform: compute.tf has at least one runtime_platform block"
fi
tf_all=("${SC_T_REPO}"/infra/terraform/*.tf)
platform_check "${tf_all[@]}"
sc_t_eq "platform: every runtime_platform in infra/terraform/*.tf (${#tf_all[@]} files) maps to ${SCAN_OS_SRC}/${SCAN_ARCH_SRC}" "" "$PLAT_ERR"

# Negative cases on scratch copies (never the repository file): the check must fail on each.
plat_dir="${SC_T_TMP}/platform"
mkdir -p "$plat_dir"
sed 's/"X86_64"/"ARM64"/g' "$compute_tf" >"${plat_dir}/compute-arm64.tf"
platform_check "${plat_dir}/compute-arm64.tf"
sc_t_grep "platform: a compute.tf switched to ARM64 fails (arm64 is not SCAN_ARCH amd64)" \
  'cpu_architecture "ARM64" maps to arm64, not smoke-test.sh SCAN_ARCH amd64' <(printf '%s\n' "$PLAT_ERR")
printf '%s\n' 'resource "aws_ecs_task_definition" "a" {' '  runtime_platform {' \
  '    operating_system_family = "LINUX"' '    cpu_architecture        = "X86_64"' '  }' '}' \
  'resource "aws_ecs_task_definition" "b" {' '  runtime_platform { cpu_architecture = "ARM64" }' '}' >"${plat_dir}/single-line.tf"
platform_check "${plat_dir}/single-line.tf"
sc_t_grep "platform: an ARM64 value in a single-line block fails" 'cpu_architecture "ARM64" maps to arm64' <(printf '%s\n' "$PLAT_ERR")
sc_t_eq "platform: the single-line block is counted (2 blocks, 2 arch values)" "2,2" "${PLAT_BLOCKS},${PLAT_ARCH_N}"
printf '%s\n' 'runtime_platform { operating_system_family = "LINUX", cpu_architecture = "ARM64" }' >"${plat_dir}/one-line-two.tf"
platform_check "${plat_dir}/one-line-two.tf"
sc_t_grep "platform: two values on one line are both checked (ARM64 fails)" 'cpu_architecture "ARM64"' <(printf '%s\n' "$PLAT_ERR")
sc_t_eq "platform: two values on one line are both counted" "1,1" "${PLAT_OS_N},${PLAT_ARCH_N}"
printf '%s\n' 'runtime_platform {' '  operating_system_family = "WINDOWS_SERVER_2022_CORE"' '  cpu_architecture = var.cpu_architecture' '}' >"${plat_dir}/non-literal.tf"
platform_check "${plat_dir}/non-literal.tf"
sc_t_grep "platform: a Windows family fails (windows is not SCAN_OS linux)" 'operating_system_family "WINDOWS_SERVER_2022_CORE" maps to windows' <(printf '%s\n' "$PLAT_ERR")
sc_t_grep "platform: a non-literal architecture fails (maps to nothing)" 'cpu_architecture var.cpu_architecture maps to nothing' <(printf '%s\n' "$PLAT_ERR")

echo "== smoke-test R2:scan: ECR calls in smoke-test.sh are read-only"
# shellcheck source=scripts/tests/lib/aws-calls.sh
source "${SC_T_DIR}/lib/aws-calls.sh"
sc_t_eq "smoke-test.sh calls exactly these ECR operations" \
  "ecr batch-get-image,ecr describe-image-scan-findings,ecr describe-images" \
  "$(sc_t_aws_service_ops 'ecr' "${SC_T_REPO}/scripts/smoke-test.sh" | LC_ALL=C sort -u | paste -sd, -)"

sc_t_done test-smoke-test
