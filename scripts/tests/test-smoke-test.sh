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
# expected error path (ERR), and a missing API key; plus the skip path when no API runs. It also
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

# write_outputs <file> <services on: true|false>
write_outputs() {
  jq -n --arg repo "$REPO" --arg sha "$SHA" --argjson on "$2" '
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
     queues:{value:{"query-job":"https://sqs.us-east-1.amazonaws.com/111111111111/scholarchain-course-query-job"}},
     pipeline_state_machine_arn:{value:"arn:aws:states:us-east-1:111111111111:stateMachine:scholarchain-course-pipeline"},
     service_rollback_state_machine_arn:{value:"arn:aws:states:us-east-1:111111111111:stateMachine:scholarchain-course-service-rollback"},
     alb_dns_name:{value:(if $on then "scholarchain-course-api-1.us-east-1.elb.amazonaws.com" else "" end)},
     api_target_groups:{value:(if $on then (apis | map({(.): ("arn:aws:elasticloadbalancing:us-east-1:111111111111:targetgroup/scholarchain-course-" + . + "/0123456789abcdef")}) | add) else {} end)},
     toggles:{value:{services:$on, ingress:$on}}}' >"$1"
}

# run_case <name> <scenario> <with key: yes|no> <services: true|false>: runs the smoke test; sets
# CASE_DIR and CASE_RC.
run_case() {
  local name="$1" scenario="$2" with_key="$3" on="$4"
  CASE_DIR="${SC_T_TMP}/${name}"
  mkdir -p "${CASE_DIR}/state" "${CASE_DIR}/evidence"
  write_outputs "${CASE_DIR}/outputs.json" "$on"
  : >"${CASE_DIR}/calls.log"
  set +e
  if [[ "$with_key" == "yes" ]]; then
    STUB_LOG="${CASE_DIR}/calls.log" STUB_STATE="${CASE_DIR}/state" STUB_SCENARIO="$scenario" \
      SCHOLARCHAIN_SMOKE_API_KEY="$KEY" SCHOLARCHAIN_API_BASE_URL="https://api.scholarchain.example" \
      bash "${SC_T_REPO}/scripts/smoke-test.sh" --env course --expect-sha "$SHA" \
      --outputs-file "${CASE_DIR}/outputs.json" --evidence-dir "${CASE_DIR}/evidence" >"${CASE_DIR}/stdout" 2>"${CASE_DIR}/stderr"
  else
    STUB_LOG="${CASE_DIR}/calls.log" STUB_STATE="${CASE_DIR}/state" STUB_SCENARIO="$scenario" \
      SCHOLARCHAIN_API_BASE_URL="https://api.scholarchain.example" \
      bash "${SC_T_REPO}/scripts/smoke-test.sh" --env course --expect-sha "$SHA" \
      --outputs-file "${CASE_DIR}/outputs.json" --evidence-dir "${CASE_DIR}/evidence" >"${CASE_DIR}/stdout" 2>"${CASE_DIR}/stderr"
  fi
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
sc_t_grep "pass: RESULT PASS line" '^==> \[smoke-test\] RESULT PASS' "${CASE_DIR}/stdout"
no_leak pass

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

echo "== smoke-test: unhealthy ALB target"
export STUB_TG_STATE=unhealthy
run_case unhealthy pass yes true
unset STUB_TG_STATE
sc_t_eq "unhealthy-target: exit code 50" 50 "$CASE_RC"
sc_t_eq "unhealthy-target: H3 query-api failed" false "$(result H3:query-api)"

sc_t_done test-smoke-test
