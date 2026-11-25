#!/usr/bin/env bash
# Offline self-tests of the CloudWatch export helpers (scripts/lib/metrics.sh) against the stub
# aws. Owner: infra-engineer. Sources the libraries only; never executes a gated script.
#
# Phase 13 review F1: sc_cw_export once passed the whole GetMetricData response to jq as one argv
# string, which Linux refuses above 131072 bytes (MAX_ARG_STRLEN, E2BIG). The large-response case
# below fails if the response ever goes back on a command line.
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
sc_t_isolate
sc_t_tmp
SC_NAME="test-metrics-lib"
# shellcheck source=scripts/lib/common.sh
source "${SC_T_REPO}/scripts/lib/common.sh"
# shellcheck source=scripts/lib/metrics.sh
source "${SC_T_REPO}/scripts/lib/metrics.sh"

# sc_retry pauses between attempts; the failure case below would otherwise wait 20 s.
sleep() { :; }

export STUB_LOG="${SC_T_TMP}/calls.log"
: >"$STUB_LOG"
START="2026-11-11T10:00:00Z"
END="2026-11-11T12:00:00Z"

echo "== metrics: query numbering"
queries="${SC_T_TMP}/queries.json"
sc_cw_set_emr j-STUBCLUSTER1 60 | sc_cw_number >"$queries"
sc_t_eq "the EMR set has 15 numbered queries" 15 "$(jq 'length' "$queries")"
sc_t_eq "ids are m1..m15 in order" "m1,m15" "$(jq -r '[.[0].Id, .[-1].Id] | join(",")' "$queries")"
sc_t_eq "ids are unique" 15 "$(jq '[.[].Id] | unique | length' "$queries")"
set +e
(for i in $(seq 1 501); do sc_cw_q x AWS/SQS NumberOfMessagesSent Sum 60 '{}' "q${i}"; done | sc_cw_number >/dev/null) 2>"${SC_T_TMP}/err"
rc=$?
set -e
sc_t_eq "more than 500 queries are refused (exit 2)" 2 "$rc"

echo "== metrics: export of a response larger than 131072 bytes"
export STUB_CW_POINTS=400
resp_bytes="$(aws --no-cli-pager --output json cloudwatch get-metric-data --metric-data-queries "file://${queries}" \
  --start-time "$START" --end-time "$END" --scan-by TimestampAscending | wc -c | tr -d ' ')"
if ((resp_bytes > 131072)); then
  sc_t_pass "the stub response is ${resp_bytes} bytes, above the 131072-byte single-argument limit"
else
  sc_t_fail "the stub response is ${resp_bytes} bytes; the test needs more than 131072"
fi
out="${SC_T_TMP}/cloudwatch.json"
set +e
sc_cw_export "$queries" "$START" "$END" "$out" 2>"${SC_T_TMP}/err"
rc=$?
set -e
sc_t_eq "sc_cw_export succeeds on the large response" 0 "$rc"
sc_t_eq "the export has the schema version" cloudwatch-export-v1 "$(jq -r .schemaVersion "$out" 2>/dev/null)"
sc_t_eq "the export keeps every series" 15 "$(jq '.results | length' "$out" 2>/dev/null)"
sc_t_eq "the export keeps every datapoint" 6000 "$(jq '[.results[].Values | length] | add' "$out" 2>/dev/null)"
sc_t_eq "the export records the window" "${START},${END}" "$(jq -r '[.window.start, .window.end] | join(",")' "$out" 2>/dev/null)"
sc_t_eq "the export embeds the queries" 15 "$(jq '.queries | length' "$out" 2>/dev/null)"
sc_t_eq "no partial file is left" no "$([[ -e "${out}.partial" ]] && echo yes || echo no)"
sc_t_grep "the call used the queries file and TimestampAscending" 'cloudwatch get-metric-data --metric-data-queries file://.*--scan-by TimestampAscending' "$STUB_LOG"

echo "== metrics: a failed call writes nothing"
out2="${SC_T_TMP}/cloudwatch-failed.json"
set +e
STUB_CW_FAIL=1 sc_cw_export "$queries" "$START" "$END" "$out2" 2>"${SC_T_TMP}/err"
rc=$?
set -e
sc_t_eq "sc_cw_export returns non-zero when GetMetricData fails" 1 "$rc"
sc_t_eq "no export file is written on failure" no "$([[ -e "$out2" || -e "${out2}.partial" ]] && echo yes || echo no)"
sc_t_eq "the failed call was retried three times" 3 "$(grep -c 'cloudwatch get-metric-data' "$STUB_LOG" | awk '{print $1 - 2}')"

echo "== metrics: AWS/Neptune series only with enable_neptune (Phase 15 work order 02, G5)"
outputs_with() {
  jq -n --argjson n "$1" --arg w "$2" '{ecs_cluster_name:{value:"scholarchain-course-cluster"},
    ecs_services:{value:{"query-api":1}}, queues:{value:{}}, dynamodb_tables:{value:{}},
    runtime_environment:{value:{}}, toggles:{value:{neptune:$n}}, neptune_endpoints:{value:{writer:$w, reader:$w}}}'
}
on="${SC_T_TMP}/outputs-neptune-on.json"
off="${SC_T_TMP}/outputs-neptune-off.json"
outputs_with true "scholarchain-course-graph.cluster-abc123.us-east-1.neptune.amazonaws.com" >"$on"
outputs_with false "neptune-disabled.invalid" >"$off"
sc_t_eq "Neptune on: 8 AWS/Neptune queries in the services set" 8 \
  "$(sc_cw_set_services "$on" 60 | sc_cw_number | jq '[.[] | select(.MetricStat.Metric.Namespace == "AWS/Neptune")] | length')"
sc_t_eq "the dimension is the cluster identifier (first label of the writer endpoint)" "scholarchain-course-graph" \
  "$(sc_cw_set_services "$on" 60 | sc_cw_number | jq -r '[.[] | select(.MetricStat.Metric.Namespace == "AWS/Neptune")][0].MetricStat.Metric.Dimensions[0] | select(.Name == "DBClusterIdentifier") | .Value')"
sc_t_eq "OpenCypherRequestsPerSec is requested" 1 \
  "$(sc_cw_set_services "$on" 60 | sc_cw_number | jq '[.[] | select(.MetricStat.Metric.MetricName == "OpenCypherRequestsPerSec")] | length')"
sc_t_eq "Neptune off: no AWS/Neptune query" 0 \
  "$(sc_cw_set_services "$off" 60 | sc_cw_number | jq '[.[] | select(.MetricStat.Metric.Namespace == "AWS/Neptune")] | length')"
sc_t_eq "the pipeline set is the EMR set plus Neptune (15 + 8)" 23 "$(sc_cw_set_pipeline j-STUBCLUSTER1 "$on" 300 | sc_cw_number | jq 'length')"
sc_t_eq "the pipeline set without Neptune is the EMR set" 15 "$(sc_cw_set_pipeline j-STUBCLUSTER1 "$off" 300 | sc_cw_number | jq 'length')"
sc_t_eq "the recovery set includes Neptune when on" 8 \
  "$(sc_cw_set_recovery "$on" 60 | sc_cw_number | jq '[.[] | select(.MetricStat.Metric.Namespace == "AWS/Neptune")] | length')"

echo "== metrics: Bedrock embedding series only under the bedrock provider (Phase 15 work order 43)"
emb_outputs() {
  jq -n --argjson env "$1" '{ecs_cluster_name:{value:"scholarchain-course-cluster"}, queues:{value:{}},
    runtime_environment:{value:$env}}'
}
emb_bedrock="${SC_T_TMP}/outputs-emb-bedrock.json"
emb_voyage="${SC_T_TMP}/outputs-emb-voyage.json"
emb_legacy="${SC_T_TMP}/outputs-emb-legacy.json"
emb_outputs '{"SCHOLARCHAIN_EMBEDDING_PROVIDER":"bedrock","SCHOLARCHAIN_EMBEDDING_MODEL_ID":"amazon.titan-embed-text-v2:0"}' >"$emb_bedrock"
emb_outputs '{"SCHOLARCHAIN_EMBEDDING_PROVIDER":"voyage","SCHOLARCHAIN_EMBEDDING_MODEL_ID":"voyage-4-lite"}' >"$emb_voyage"
emb_outputs '{"SCHOLARCHAIN_EMBEDDING_MODEL_ID":"amazon.titan-embed-text-v2:0"}' >"$emb_legacy"
sc_t_eq "bedrock: 8 AWS/Bedrock embedding queries" 8 \
  "$(sc_cw_set_embedding "$emb_bedrock" 60 | sc_cw_number | jq '[.[] | select(.MetricStat.Metric.Namespace == "AWS/Bedrock")] | length')"
sc_t_eq "bedrock: the ModelId dimension is the Titan model" "amazon.titan-embed-text-v2:0" \
  "$(sc_cw_set_embedding "$emb_bedrock" 60 | sc_cw_number | jq -r '[.[] | select(.MetricStat.Metric.Namespace == "AWS/Bedrock")][0].MetricStat.Metric.Dimensions[0].Value')"
sc_t_eq "voyage: no AWS/Bedrock query" 0 \
  "$(sc_cw_set_embedding "$emb_voyage" 60 | sc_cw_number | jq '[.[] | select(.MetricStat.Metric.Namespace == "AWS/Bedrock")] | length')"
sc_t_eq "voyage: the ECS family series stay (3 families x 3 metrics)" 9 \
  "$(sc_cw_set_embedding "$emb_voyage" 60 | sc_cw_number | jq '[.[] | select(.MetricStat.Metric.Namespace == "ECS/ContainerInsights")] | length')"
sc_t_eq "outputs without the provider (before the switch) are bedrock" 8 \
  "$(sc_cw_set_embedding "$emb_legacy" 60 | sc_cw_number | jq '[.[] | select(.MetricStat.Metric.Namespace == "AWS/Bedrock")] | length')"

sc_t_done test-metrics-lib
