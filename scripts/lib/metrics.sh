# shellcheck shell=bash
# CloudWatch metric selection and export for scripts/run-experiment.sh and
# scripts/archive-evidence.sh. Owner: infra-engineer. Sourced after common.sh, never executed.
#
# Only one AWS operation is used: cloudwatch GetMetricData (read-only), with a timeout, retried
# because it is idempotent. The metric sets are fixed here and built from the deployment outputs
# file (`terraform output -json`), so no caller (and no manifest) can name another namespace,
# metric or resource. A series without datapoints (for example a metric the account never emitted)
# is kept with empty Values, so an empty result is visible, not silently dropped.

# sc_cw_q <id> <namespace> <metric> <stat> <period> <dimensions JSON object> <label>: one
# MetricDataQuery as compact JSON (ids must be unique per request; the caller numbers them).
sc_cw_q() {
  jq -nc --arg id "$1" --arg ns "$2" --arg m "$3" --arg stat "$4" --argjson p "$5" --argjson d "$6" --arg l "$7" \
    '{Id:$id, Label:$l, ReturnData:true,
      MetricStat:{Metric:{Namespace:$ns, MetricName:$m, Dimensions:($d | to_entries | map({Name:.key, Value:(.value | tostring)}))},
                  Period:$p, Stat:$stat}}'
}

# The query sets. Each prints compact JSON queries (one per line) for the deployment in <outputs>.
# Counters are numbered globally by sc_cw_number, so the sets may be combined.

# Services under load (experiment D, archive): ECS service CPU and memory, Container Insights task
# counts, ALB target metrics per API target group, the query-job queues, DynamoDB throttles and
# consumed capacity, and the synthesis model's Bedrock calls.
sc_cw_set_services() {
  local out="$1" period="$2" cluster svc q t m
  cluster="$(jq -r '.ecs_cluster_name.value // empty' "$out")"
  for svc in $(jq -r '.ecs_services.value // {} | keys[]' "$out"); do
    for m in CPUUtilization MemoryUtilization; do
      sc_cw_q x AWS/ECS "$m" Average "$period" "$(jq -nc --arg c "$cluster" --arg s "$svc" '{ClusterName:$c, ServiceName:$s}')" "ecs ${svc} ${m}"
    done
    for m in RunningTaskCount DesiredTaskCount; do
      sc_cw_q x ECS/ContainerInsights "$m" Average "$period" "$(jq -nc --arg c "$cluster" --arg s "$svc" '{ClusterName:$c, ServiceName:$s}')" "ecs ${svc} ${m}"
    done
  done
  # ALB target metrics carry both the TargetGroup and LoadBalancer dimensions (Terraform output
  # api_metric_dimensions); without that output no ALB series is requested.
  local dims
  for svc in $(jq -r '.api_metric_dimensions.value // {} | keys[]' "$out"); do
    dims="$(jq -c --arg s "$svc" '.api_metric_dimensions.value[$s] | {TargetGroup, LoadBalancer}' "$out")"
    sc_cw_q x AWS/ApplicationELB RequestCount Sum "$period" "$dims" "alb ${svc} RequestCount"
    sc_cw_q x AWS/ApplicationELB HTTPCode_Target_5XX_Count Sum "$period" "$dims" "alb ${svc} HTTPCode_Target_5XX_Count"
    sc_cw_q x AWS/ApplicationELB HTTPCode_Target_4XX_Count Sum "$period" "$dims" "alb ${svc} HTTPCode_Target_4XX_Count"
    for q in p50 p95 p99; do
      sc_cw_q x AWS/ApplicationELB TargetResponseTime "$q" "$period" "$dims" "alb ${svc} TargetResponseTime ${q}"
    done
  done
  for q in $(jq -r '.queues.value // {} | to_entries[] | select(.key | test("query-job")) | .value' "$out"); do
    sc_cw_queue_metrics "${q##*/}" "$period"
  done
  for t in $(jq -r '.dynamodb_tables.value // {} | to_entries[] | .value' "$out"); do
    for m in ReadThrottleEvents WriteThrottleEvents ConsumedReadCapacityUnits ConsumedWriteCapacityUnits; do
      sc_cw_q x AWS/DynamoDB "$m" Sum "$period" "$(jq -nc --arg t "$t" '{TableName:$t}')" "dynamodb ${t} ${m}"
    done
  done
  sc_cw_bedrock "$(jq -r '.runtime_environment.value.SCHOLARCHAIN_SYNTHESIS_MODEL_ID // empty' "$out")" "$period" synthesis
  sc_cw_neptune "$out" "$period"
}

# sc_cw_neptune <outputs> <period>: the AWS/Neptune cluster series (Phase 15 work order 02, G5)
# when the deployment has enable_neptune (outputs toggles.neptune) and a writer endpoint whose
# first DNS label is the cluster identifier (DBClusterIdentifier). Nothing otherwise. Neptune
# publishes request rates, queue depth, errors, CPU, memory and the buffer cache hit ratio, but
# no per-query latency (https://docs.aws.amazon.com/neptune/latest/userguide/cw-metrics.html).
sc_cw_neptune() {
  local out="$1" period="$2" cluster m dims
  [[ "$(jq -r '.toggles.value.neptune // false' "$out")" == "true" ]] || return 0
  cluster="$(jq -r '.neptune_endpoints.value.writer // empty' "$out")"
  cluster="${cluster%%.*}"
  [[ "$cluster" =~ ^[a-z][a-z0-9-]{0,62}$ ]] || return 0
  dims="$(jq -nc --arg c "$cluster" '{DBClusterIdentifier:$c}')"
  for m in CPUUtilization FreeableMemory BufferCacheHitRatio MainRequestQueuePendingRequests; do
    sc_cw_q x AWS/Neptune "$m" Average "$period" "$dims" "neptune ${m}"
  done
  for m in TotalRequestsPerSec OpenCypherRequestsPerSec TotalClientErrorsPerSec TotalServerErrorsPerSec; do
    sc_cw_q x AWS/Neptune "$m" Average "$period" "$dims" "neptune ${m}"
  done
}

# The pipeline kinds A and B: the transient cluster's EMR set, plus Neptune for the NeptuneLoad
# stage when the deployment has it.
sc_cw_set_pipeline() {
  local cluster_id="$1" out="$2" period="$3"
  sc_cw_set_emr "$cluster_id" "$period"
  sc_cw_neptune "$out" "$period"
}

# The embedding stages (experiment C): the embedding queue and its dead-letter queue, the embed
# task families (Container Insights), and the embedding model's Bedrock calls.
sc_cw_set_embedding() {
  local out="$1" period="$2" cluster prefix q fam m
  cluster="$(jq -r '.ecs_cluster_name.value // empty' "$out")"
  prefix="${cluster%-cluster}"
  for q in $(jq -r '.queues.value // {} | to_entries[] | select(.key | test("embedding")) | .value' "$out"); do
    sc_cw_queue_metrics "${q##*/}" "$period"
  done
  for fam in embed-enqueue embed-work storage-loader; do
    for m in TaskCount CpuUtilized MemoryUtilized; do
      sc_cw_q x ECS/ContainerInsights "$m" Average "$period" \
        "$(jq -nc --arg c "$cluster" --arg f "${prefix}-pipeline-${fam}" '{ClusterName:$c, TaskDefinitionFamily:$f}')" "ecs family ${fam} ${m}"
    done
  done
  # Bedrock publishes the embedding calls only under the bedrock provider (Phase 15 decision-14):
  # voyage-4-lite is called through the Voyage API, so there is no AWS/Bedrock series for it.
  # Outputs without SCHOLARCHAIN_EMBEDDING_PROVIDER predate the switch and are bedrock.
  if [[ "$(jq -r '.runtime_environment.value.SCHOLARCHAIN_EMBEDDING_PROVIDER // "bedrock"' "$out")" == "bedrock" ]]; then
    sc_cw_bedrock "$(jq -r '.runtime_environment.value.SCHOLARCHAIN_EMBEDDING_MODEL_ID // empty' "$out")" "$period" embedding
  fi
}

# EMR capacity and YARN (experiments A and B) for one cluster ID (JobFlowId).
sc_cw_set_emr() {
  local cluster_id="$1" period="$2" m dims
  dims="$(jq -nc --arg j "$cluster_id" '{JobFlowId:$j}')"
  for m in TotalUnitsRequested TotalUnitsRunning TotalNodesRequested TotalNodesRunning CoreNodesRunning \
    CoreNodesPending TaskNodesRunning TaskNodesPending YARNMemoryAvailablePercentage ContainerAllocated \
    ContainerPending AppsRunning AppsPending HDFSUtilization IsIdle; do
    sc_cw_q x AWS/ElasticMapReduce "$m" Maximum "$period" "$dims" "emr ${m}"
  done
}

# Failure and recovery (experiment F): every queue, and the services' task counts.
sc_cw_set_recovery() {
  local out="$1" period="$2" cluster svc q m
  cluster="$(jq -r '.ecs_cluster_name.value // empty' "$out")"
  for q in $(jq -r '.queues.value // {} | to_entries[] | .value' "$out"); do
    sc_cw_queue_metrics "${q##*/}" "$period"
  done
  for svc in $(jq -r '.ecs_services.value // {} | keys[]' "$out"); do
    for m in RunningTaskCount DesiredTaskCount PendingTaskCount; do
      sc_cw_q x ECS/ContainerInsights "$m" Average "$period" "$(jq -nc --arg c "$cluster" --arg s "$svc" '{ClusterName:$c, ServiceName:$s}')" "ecs ${svc} ${m}"
    done
  done
  sc_cw_neptune "$out" "$period"
}

# sc_cw_queue_metrics <queue name> <period>
sc_cw_queue_metrics() {
  local name="$1" period="$2" m dims
  dims="$(jq -nc --arg q "$name" '{QueueName:$q}')"
  for m in ApproximateNumberOfMessagesVisible ApproximateNumberOfMessagesNotVisible ApproximateAgeOfOldestMessage; do
    sc_cw_q x AWS/SQS "$m" Maximum "$period" "$dims" "sqs ${name} ${m}"
  done
  for m in NumberOfMessagesSent NumberOfMessagesReceived NumberOfMessagesDeleted; do
    sc_cw_q x AWS/SQS "$m" Sum "$period" "$dims" "sqs ${name} ${m}"
  done
}

# sc_cw_bedrock <model id> <period> <role>: nothing when the model ID is empty.
sc_cw_bedrock() {
  local model="$1" period="$2" role="$3" m dims
  [[ -n "$model" ]] || return 0
  dims="$(jq -nc --arg m "$model" '{ModelId:$m}')"
  for m in Invocations InvocationThrottles InvocationClientErrors InvocationServerErrors InputTokenCount OutputTokenCount; do
    sc_cw_q x AWS/Bedrock "$m" Sum "$period" "$dims" "bedrock ${role} ${m}"
  done
  sc_cw_q x AWS/Bedrock InvocationLatency Average "$period" "$dims" "bedrock ${role} InvocationLatency average"
  sc_cw_q x AWS/Bedrock InvocationLatency p95 "$period" "$dims" "bedrock ${role} InvocationLatency p95"
}

# sc_cw_number: reads compact queries (one per line) and prints one JSON array with unique ids
# m1, m2, ... (GetMetricData allows at most 500 queries per request; more is refused, exit 2).
sc_cw_number() {
  local arr n
  arr="$(jq -sc 'to_entries | map(.value + {Id: ("m" + ((.key + 1) | tostring))})')"
  n="$(jq 'length' <<<"$arr")"
  ((n <= 500)) || sc_die 2 "internal error: ${n} metric queries exceed the GetMetricData limit of 500"
  printf '%s\n' "$arr"
}

# sc_cw_export <queries.json> <start UTC> <end UTC> <out.json>: GetMetricData for the window,
# all pages (the AWS CLI follows NextToken), written as {window, queries, results}. Times are
# YYYY-MM-DDTHH:MM:SSZ. Returns non-zero (and leaves no <out.json>) when the call or the
# conversion fails.
# The response reaches jq on stdin (printf is a shell builtin), never as one argv string: Linux
# refuses a single execve argument over 131072 bytes (MAX_ARG_STRLEN, E2BIG), and a multi-series
# export over tens of minutes is larger than that (Phase 13 review F1; self-test
# scripts/tests/test-metrics-lib.sh uses a response of more than 131072 bytes).
sc_cw_export() {
  local queries="$1" start="$2" end="$3" out="$4" raw
  if ! raw="$(SC_AWS_TIMEOUT=300 sc_retry 3 10 sc_aws cloudwatch get-metric-data \
    --metric-data-queries "file://${queries}" --start-time "$start" --end-time "$end" --scan-by TimestampAscending)"; then
    return 1
  fi
  if ! printf '%s\n' "$raw" | jq --arg s "$start" --arg e "$end" --slurpfile q "$queries" \
    '. as $r | {schemaVersion:"cloudwatch-export-v1", window:{start:$s, end:$e}, queries:$q[0],
      results:($r.MetricDataResults // []), messages:($r.Messages // [])}' >"${out}.partial"; then
    rm -f -- "${out}.partial"
    return 1
  fi
  mv -f -- "${out}.partial" "$out"
}
