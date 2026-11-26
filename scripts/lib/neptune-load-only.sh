# shellcheck shell=bash
# Neptune load-only (diagnostics) mode of the bounded-pipeline script (Phase 15 work order 66,
# Task A). Owner: infra-engineer. Sourced after common.sh, never executed. Every function here is a
# pure check on values and local files: no AWS call and no git command, so
# scripts/tests/test-neptune-load-only-lib.sh exercises them offline. The script makes the AWS
# calls (one DynamoDB GetItem, DescribeExecution, StartExecution) and passes their JSON in.
#
# What the mode is (infra/terraform/workflow.tf "Neptune load-only mode"): one execution of the
# pipeline state machine with the input {"mode": "neptune-load-only", "graphRunId": "<run>"} runs
# only the storage-loader neptune-load of a graph run that ALREADY holds the Neptune graph lock,
# with exactly the pipeline's arguments. The loader then resubmits nothing (the lock is Unchanged
# for the same run and every claimed load is AlreadySubmitted), polls the recorded load IDs and,
# on a failed load, requests Neptune's stored loader errors and logs them, or a "details
# unavailable" line when that request fails (storage work orders 61 and 63).

SC_NLO_MODE="neptune-load-only"
# The state machine contract the deployment outputs must announce (output neptune_load_only.schema).
SC_NLO_SCHEMA="neptune-load-only-v1"
# Used by the sourcing script (run manifest schema).
# shellcheck disable=SC2034
SC_NLO_MANIFEST_SCHEMA="neptune-load-only-run-v1"
# The storage loader-error diagnostics (Phase 15 work orders 61 and 63, review-reports 23 and 24,
# committed in dfeca3d). The deployed image (outputs image_tag) must descend from it: an older
# image would end with exit 6 again without logging Neptune's stored errors. Used by the sourcing
# script.
# shellcheck disable=SC2034
SC_NLO_DIAGNOSTICS_COMMIT="dfeca3d4fa525d1c4b4fef96619b3910b5eecdf8"
# The source run manifest schema that records the Neptune opt-in and the lock check.
SC_NLO_SOURCE_SCHEMA="bounded-pipeline-run-v5"

# sc_nlo_graph_run_id_ok <id>: a core RunId, run-<64 lowercase hex>.
sc_nlo_graph_run_id_ok() { [[ "$1" =~ ^run-[0-9a-f]{64}$ ]]; }

# sc_nlo_run_dir <graph bucket> <graph run id>: the canonical Spark run directory, exactly as the
# state machine derives it (NeptuneLoadOnlyRunDirectory) and as CheckStageRecords accepts it.
sc_nlo_run_dir() { printf 's3://%s/graph/spark-graph-analytics/run=%s/\n' "$1" "$2"; }

# sc_nlo_execution_name <approved sha> <run id>: neptune-load-only-<sha12>-<run id> (at most 71
# characters for a 40-character run id; Step Functions allows 80).
sc_nlo_execution_name() { printf '%s-%s-%s\n' "$SC_NLO_MODE" "${1:0:12}" "$2"; }

# sc_nlo_input_json <graph run id>: the execution input. No codeVersion and no neptuneLoad, so a
# state machine without this mode refuses it at ValidateRunInput before any EMR spend.
sc_nlo_input_json() { jq -nc --arg m "$SC_NLO_MODE" --arg g "$1" '{mode:$m, graphRunId:$g}'; }

# sc_nlo_manifest_relpath_ok <repository-relative path>: a committed pipeline run manifest path,
# reports/deployments/pipeline-runs/<dir>/run-manifest.json, one directory level, no "..".
sc_nlo_manifest_relpath_ok() {
  [[ "$1" =~ ^reports/deployments/pipeline-runs/[A-Za-z0-9._-]+/run-manifest\.json$ && "$1" != *..* ]]
}

# sc_nlo_check_outputs <outputs.json> <cluster key>: the deployment's state machine has the
# load-only mode (output neptune_load_only from Terraform), for the cluster whose key the writer
# endpoint gives. Exit 11 when the output is missing (deploy the work order 66 Terraform first),
# 21 when it disagrees.
sc_nlo_check_outputs() {
  local out="$1" key="$2"
  jq -e '.neptune_load_only.value | type == "object"' "$out" >/dev/null 2>&1 ||
    sc_die 11 "the outputs file has no neptune_load_only output: the deployed state machine predates the Neptune load-only mode (deploy the work order 66 Terraform through a reviewed plan first)"
  jq -e '.neptune_load_only.value.supported == true' "$out" >/dev/null ||
    sc_die 21 "the deployment does not support the Neptune load-only mode (neptune_load_only.supported is not true; it needs enable_neptune)"
  [[ "$(jq -r '.neptune_load_only.value.schema // empty' "$out")" == "$SC_NLO_SCHEMA" ]] ||
    sc_die 21 "the deployment's load-only schema is not ${SC_NLO_SCHEMA}"
  [[ "$(jq -r '.neptune_load_only.value.mode // empty' "$out")" == "$SC_NLO_MODE" ]] ||
    sc_die 21 "the deployment's load-only mode name is not ${SC_NLO_MODE}"
  [[ "$(jq -r '.neptune_load_only.value.cluster_key // empty' "$out")" == "$key" ]] ||
    sc_die 21 "neptune_load_only.cluster_key differs from the cluster key of the writer endpoint (${key})"
  [[ "$(jq -r '.neptune_load_only.value.lock_artifact // empty' "$out")" == "neptune-graph/${key}" ]] ||
    sc_die 21 "neptune_load_only.lock_artifact is not neptune-graph/${key}"
  jq -e '(.neptune_load_only.value.state_timeout_seconds | type == "number" and . > 0)
         and (.neptune_load_only.value.start_retry_wait_seconds | type == "number" and . >= 0)
         and (.neptune_load_only.value.log_group | type == "string" and length > 0)
         and (.neptune_load_only.value.log_stream_prefix | type == "string" and length > 0)' "$out" >/dev/null ||
    sc_die 21 "neptune_load_only lacks its state timeout, start-retry wait, log group or log stream prefix"
}

# sc_nlo_default_wait_minutes <state timeout s> <start retry wait s>: the default --max-wait-minutes
# of a load-only run: the NeptuneLoadOnly state's own bound plus the RunTask start-retry waits,
# rounded up to minutes, plus 5 minutes for the lock read and the state transitions.
sc_nlo_default_wait_minutes() {
  local t="$1" r="$2"
  [[ "$t" =~ ^[0-9]+$ && "$r" =~ ^[0-9]+$ ]] || return 1
  printf '%s\n' $(((t + r + 59) / 60 + 5))
}

# sc_nlo_check_source_manifest <run-manifest.json> <graph run id> <graph bucket> <cluster key>:
# the committed manifest of the pipeline run that produced the graph run and took the lock. It must
# be a bounded-pipeline-run-v5 cloud run that opted in to the Neptune load against this cluster,
# whose Spark stage is the graph run, and whose Spark run directory is the canonical one the state
# machine derives. Prints one compact JSON object for the run manifest; exit 21 otherwise.
sc_nlo_check_source_manifest() {
  local m="$1" id="$2" bucket="$3" key="$4" dir
  dir="$(sc_nlo_run_dir "$bucket" "$id")"
  jq -e 'type == "object"' "$m" >/dev/null 2>&1 || sc_die 21 "the source run manifest is not a JSON object"
  [[ "$(jq -r '.schemaVersion // empty' "$m")" == "$SC_NLO_SOURCE_SCHEMA" ]] ||
    sc_die 21 "the source run manifest is not ${SC_NLO_SOURCE_SCHEMA} (found $(jq -r '.schemaVersion // "none"' "$m"))"
  [[ "$(jq -r '.mode // empty' "$m")" == "cloud" ]] || sc_die 21 "the source run manifest is not a cloud run"
  jq -e '.neptuneLoad == true' "$m" >/dev/null ||
    sc_die 21 "the source run did not opt in to the Neptune load (neptuneLoad is not true), so it cannot have taken the graph lock"
  jq -e --arg k "$key" '.neptuneGraphLock.checkedBeforeStart == true and .neptuneGraphLock.clusterKey == $k' "$m" >/dev/null ||
    sc_die 21 "the source run's Neptune lock check names another cluster than ${key} (the cluster was replaced since, or the manifest is not from this deployment)"
  [[ "$(jq -r '.stageRunIds.spark // empty' "$m")" == "$id" ]] ||
    sc_die 21 "the source run manifest's Spark run ID is not ${id}"
  [[ "$(jq -r '.outputLocations.stages.spark // empty' "$m")" == "$dir" ]] ||
    sc_die 21 "the source run manifest's Spark run directory is not ${dir}"
  jq -c '{runId, executionArn, status, codeVersion, deployedImageTag}' "$m"
}

# sc_nlo_lock_verdict <dynamodb get-item JSON> <graph run id>: prints
#   held          the lock item exists and its runId is the graph run (the only verdict that passes);
#   free          no lock item (the cluster holds no graph run: there is nothing to diagnose);
#   other:<run>   another graph run holds the cluster;
#   invalid       not a JSON object, or an item without a string runId.
sc_nlo_lock_verdict() {
  jq -r --arg r "$2" '
    if type != "object" then "invalid"
    elif (has("Item") | not) then "free"
    elif ((.Item.runId.S? // null) | type) != "string" then "invalid"
    elif .Item.runId.S == $r then "held"
    else "other:" + .Item.runId.S end' <<<"${1:-null}" 2>/dev/null || printf 'invalid\n'
}

# sc_nlo_outcome <describe-execution JSON>: one compact JSON summary of a load-only execution,
# taken from its status, error and cause and from its output (the state the Succeed state ends
# with): the outcome the state machine recorded at $.loadOnlyOutcome, the ECS task's exit code,
# ARN, task definition, stop reason and command (the success output $.lastTask, or the parsed
# TaskFailed cause $.loadOnlyExit.task; both key casings), the lock holder the state machine read
# and the run directory it derived. Unreadable or absent output gives nulls, never an error.
sc_nlo_outcome() {
  jq -c '
    . as $d
    | (try ($d.output | fromjson) catch null) as $o
    | (if ($o | type) == "object" then ($o.lastTask // $o.loadOnlyExit.task // null) else null end) as $t
    | def tv(a; b): if ($t | type) == "object" then ($t | (a // b // null)) else null end;
    {
      status: ($d.status // null),
      error: ($d.error // null),
      cause: (if ($d.cause | type) == "string" then $d.cause[0:600] else null end),
      startDate: ($d.startDate // null),
      stopDate: ($d.stopDate // null),
      outputReadable: (($o | type) == "object"),
      outcome: (if ($o | type) == "object" then ($o.loadOnlyOutcome.outcome // null) else null end),
      recordedExitCode: (if ($o | type) == "object" then ($o.loadOnlyOutcome.neptuneLoadExitCode // null) else null end),
      taskExitCode: tv(.Containers[0].ExitCode; .containers[0].exitCode),
      taskArn: tv(.TaskArn; .taskArn),
      taskDefinitionArn: tv(.TaskDefinitionArn; .taskDefinitionArn),
      stoppedReason: tv(.StoppedReason; .stoppedReason),
      command: tv(.Overrides.ContainerOverrides[0].Command; .overrides.containerOverrides[0].command),
      graphLockHolder: (if ($o | type) == "object" then ($o.graphLock.Item.runId.S // null) else null end),
      runDirectory: (if ($o | type) == "object" then ($o.records.spark.parsed.runDirectory // null) else null end)
    }' <<<"${1:-null}" 2>/dev/null || jq -nc '{status:null, outputReadable:false}'
}

# sc_nlo_result <outcome JSON>: "<exit code><TAB><message>" for the script's RESULT line. The
# diagnostics run is judged by the outcome the state machine recorded, not by exit 6 alone:
#   0   SUCCEEDED with outcome LOAD_FAILED_ERRORS_REQUESTED (recorded 6; the task's code, when read,
#       is 6): the expected diagnostics outcome. A recorded load failed and the loader requested
#       its stored errors; exit 6 does not prove the details were logged (the detail request can
#       fail), so the stream holds either the loader details or a "loader details of <id>
#       unavailable" line;
#   0   SUCCEEDED with outcome LOAD_COMPLETED (recorded 0; task code 0 when read): every recorded
#       load reports LOAD_COMPLETED;
#   70  SUCCEEDED without a consistent recorded outcome, or FAILED, TIMED_OUT or ABORTED;
#   71  still RUNNING when the wait ended.
sc_nlo_result() {
  jq -r '
    def code_ok(c): (.recordedExitCode == c) and (.taskExitCode == null or .taskExitCode == c);
    if .status == "SUCCEEDED" and .outcome == "LOAD_FAILED_ERRORS_REQUESTED" and code_ok(6) then
      "0\tneptune-load exit 6: a recorded load failed and the loader requested its stored errors (the expected diagnostics outcome); check the log stream for the loader details or a \"loader details of <id> unavailable\" line"
    elif .status == "SUCCEEDED" and .outcome == "LOAD_COMPLETED" and code_ok(0) then
      "0\tneptune-load exit 0: every recorded load reports LOAD_COMPLETED"
    elif .status == "SUCCEEDED" then
      "70\tthe execution succeeded without a consistent recorded load-only outcome (outcome \(.outcome // "none"), recorded exit \(.recordedExitCode // "none"), task exit \(.taskExitCode // "none"))"
    elif .status == "RUNNING" then
      "71\tthe execution is still RUNNING (its state timeout still applies)"
    else
      "70\tthe execution ended \(.status // "UNKNOWN") (\(.error // "no error name"))"
    end' <<<"${1:-null}" 2>/dev/null || printf '70\tunreadable execution outcome\n'
}

# sc_nlo_log_stream <log stream prefix> <task ARN>: <prefix><task id>, or nothing without a task.
sc_nlo_log_stream() {
  [[ "$2" == arn:*:ecs:*:task/* ]] || return 0
  printf '%s%s\n' "$1" "${2##*/}"
}
