#!/usr/bin/env bash
# Run ONE approved ScholarChain experiment manifest and record its raw results. Owner:
# infra-engineer. Operator: experiment-engineer only, after the human architect approves the
# manifest, commit, account, Region and cost bound (route via /experiment).
#
# Usage:
#   scripts/run-experiment.sh --validate-manifest experiments/<id>/manifest.json
#   scripts/run-experiment.sh --manifest experiments/<id>/manifest.json \
#                             --approval-record docs/agent-runs/phase-NN/experiment-approval-<run_id>.md \
#                             --outputs-file reports/deployments/<D>/outputs.json \
#                             [--pipeline-run-manifest reports/deployments/pipeline-runs/<run>/run-manifest.json] \
#                             [--dry-run]
#
#   --validate-manifest  offline schema check of a manifest (no approval, no AWS, no writes)
#   --dry-run            every gate below, including the read-only account check, then print
#                        what would run; nothing is written and no experiment traffic is sent
#
# Manifest schema (JSON, committed under experiments/<id>/, owned by experiment-engineer): see
# scripts/lib/experiment.sh (the six kinds of the specification's Phase 15 experiments A-F and
# their bounded integer parameters). A manifest never supplies a command, a path to execute, a URL
# or a shell fragment; cloud work goes only through fixed read operations listed below and, for
# query-load, through the deployed API at SCHOLARCHAIN_API_BASE_URL.
#
# Human approval flow (mirrors the bounded-pipeline flow in infra/terraform/README.md):
#   1. experiment-engineer commits the manifest (and, for kinds A-C, the evidence of the pipeline
#      run it measures is already committed). Call that commit E; the tree is clean at E.
#   2. The human writes docs/agent-runs/phase-NN/experiment-approval-<run_id>.md and commits ONLY
#      that file (commit R, a child of E):
#        experiment_id: <id>
#        manifest_path: experiments/<id>/manifest.json
#        manifest_sha256: <sha256sum of the manifest>
#        git_sha: <E, 40 hex>
#        environment: course
#        region: us-east-1
#        account_id: <12 digits>
#        outputs_sha256: <sha256sum of the --outputs-file>
#        pipeline_run_manifest_sha256: <sha256sum of the pipeline run manifest; kinds A-C only>
#        run_id: <6-40 of [a-z0-9-], new for every run>
#        expires_utc: <YYYY-MM-DDTHH:MM:SSZ, at most 72 hours after commit R>
#        cost_bound_usd: <equal to the manifest's costBoundUsd>
#        approved_by: <name>
#        experiment_run_approved: true
#        failure_trigger: <optional; kind failure-recovery only: 1-64 of [A-Za-z0-9._-] naming
#                          the approved safe failure the human triggers during the window, for
#                          example stop-one-query-worker-task; recorded as runIds.failureTrigger,
#                          never executed; refused (21) for other kinds or another grammar>
#   3. experiment-engineer runs this script at R.
#   4. The raw results (experiments/<id>/raw/<run_id>/) are committed before any later run.
#
# Gates (each failure stops before any experiment traffic or raw write):
#   - the manifest is a committed regular file at experiments/<id>/manifest.json, identical to
#     its HEAD blob (21 otherwise), and valid (25);
#   - kind retrieval-modes is refused (25): query-request-v1 has no retrieval-mode selector;
#   - clean tree (20); the record is a committed regular file under docs/agent-runs/, identical to
#     its HEAD blob, with every key above, experiment_run_approved true, and values equal to the
#     manifest (path, sha256, id, environment, Region, cost bound); expires_utc in the future and
#     at most 72 hours after the record's commit; HEAD = E plus only the record (21);
#   - the outputs file is committed under reports/deployments/ with the recorded sha256 (21);
#   - kinds A-C: the pipeline run manifest is committed under reports/deployments/pipeline-runs/,
#     has the recorded sha256, is a cloud run of the same outputs file, and names an execution
#     (21); its execution has ended (25);
#   - run_id unused: experiments/<id>/raw/<run_id>/ does not exist (26: raw results are immutable)
#     and no run-record.json under experiments/ records it (21);
#   - the caller's account equals the record and the outputs file (22);
#   - query-load: SCHOLARCHAIN_EXPERIMENT_API_KEY is a well-formed key and SCHOLARCHAIN_API_BASE_URL
#     an https base URL (11), and the deployment runs query-api (25).
#
# What each kind does (all AWS calls are reads with timeouts; reads are retried):
#   pipeline-baseline, pipeline-burst (A, B): stepfunctions DescribeExecution and
#     GetExecutionHistory of the pipeline run; emr ListClusters (the transient cluster
#     <prefix>-pipeline-<execution name>), DescribeCluster, ListSteps, ListInstanceGroups,
#     GetManagedScalingPolicy; cloudwatch GetMetricData for the EMR capacity and YARN set.
#   embedding-backlog (C): the same execution reads, plus GetMetricData for the embedding queues,
#     the embed task families and the embedding model.
#   query-load (D): for each concurrency level, that many concurrent clients send
#     requestsPerLevel synchronous POST /v1/query requests in total (fixed question, no
#     Idempotency-Key, constraints.timeoutMs = servicesRuntime.query.defaultTimeoutMs, curl
#     --max-time = maxTimeoutMs + 15 s), one CSV line per request; then GetMetricData for the
#     service set (ECS, Container Insights, ALB, query-job queues, DynamoDB, the synthesis model).
#     Clients stop starting requests when maxDurationMinutes is reached.
#   failure-recovery (F): every pollSeconds for observeMinutes: sqs GetQueueAttributes of every
#     queue and ecs DescribeServices of every running service, one JSON line per sample; then the
#     services' recent events and GetMetricData for the recovery set. The safe failure itself is
#     triggered by the human through an approved path during the window; this script never
#     triggers one.
#
# Raw results (immutable once written): experiments/<id>/raw/<run_id>/
#   run-record.json  scholarchain-experiment-run-v1: commit SHA (E) and HEAD, manifest path and
#                    sha256, approval record, account, Region, dataset snapshots (from the
#                    committed configuration), configuration file and sha256, resource limits
#                    (manifest bounds, the deployment's toggles and desired counts, and for A-C the
#                    EMR cluster's instance groups and managed scaling limits), start and end
#                    times (UTC; for A-C also the pipeline execution's start and stop), run IDs
#                    (this run_id, the pipeline run's run and stage run IDs, the execution ARN),
#                    status (SUCCEEDED or FAILED, never dropped), and the metric locations (every
#                    raw file with its sha256, the CloudWatch namespaces and the window)
#   and the kind's files (execution.json, execution-history.json, emr-*.json, requests.csv,
#   observations.jsonl, service-events.json, cloudwatch.json).
# A failure after the raw directory exists still writes run-record.json with status FAILED, the
# reason and the start and end times, and the script exits 72; failed runs are never silently
# discarded. This covers explicit failures and, through the run guard in scripts/lib/experiment.sh
# (an EXIT trap and INT, TERM and HUP traps installed before the raw directory is created), every
# unplanned exit and signal: the reason then names the exit code or the signal and the last step.
# On any exit the guard also stops the query-load clients and removes their temporary directory.
# The raw files are scanned for secret-like text (SC_LEAK_PATTERNS) BEFORE the final record is
# written: a match records status FAILED with the file:line locations (never the text) and exits
# 72, so SUCCEEDED is never left behind for a run whose results must first be reviewed.
#
# Inputs (names only): AWS_PROFILE (the operator's principal), SCHOLARCHAIN_EXPERIMENT_API_KEY and
# SCHOLARCHAIN_API_BASE_URL (query-load only; the key goes to curl on stdin and is never printed).
# Exit codes: 0 done (or dry run, or valid manifest); 2 usage; 10 tool missing; 11 input missing;
# 20 dirty tree; 21 approval; 22 account; 25 manifest refused; 26 raw directory exists; 40 AWS;
# 72 experiment run failed.
set -euo pipefail
IFS=$'\n\t'
SC_NAME="run-experiment"
# shellcheck source=scripts/lib/common.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/common.sh"
# shellcheck source=scripts/lib/provenance.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/provenance.sh"
# shellcheck source=scripts/lib/experiment.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/experiment.sh"
# shellcheck source=scripts/lib/metrics.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/metrics.sh"

usage() { sc_usage "${BASH_SOURCE[0]}"; }

SC_EXPERIMENT_APPROVAL_MAX_SECONDS=$((72 * 3600))
QUERY_LOAD_QUESTION="Which 5 researchers had the most distinct coauthors between 2015 and 2024?"

manifest=""
validate_only=""
approval=""
outputs=""
pipeline_manifest=""
dry_run=false
while [[ $# -gt 0 ]]; do
  case "$1" in
    --manifest) manifest="${2:-}"; shift 2 ;;
    --validate-manifest) validate_only="${2:-}"; shift 2 ;;
    --approval-record) approval="${2:-}"; shift 2 ;;
    --outputs-file) outputs="${2:-}"; shift 2 ;;
    --pipeline-run-manifest) pipeline_manifest="${2:-}"; shift 2 ;;
    --dry-run) dry_run=true; shift ;;
    -h | --help) usage; exit 0 ;;
    *) usage >&2; sc_die 2 "unknown argument: $1" ;;
  esac
done
sc_require_cmd jq git sha256sum timeout

# manifest_id <path>: the experiment ID from experiments/<id>/manifest.json, or failure.
manifest_id() {
  local rel
  rel="$(sc_repo_relpath "$1")" || return 1
  [[ "$rel" =~ ^experiments/([a-z0-9][a-z0-9-]{2,39})/manifest\.json$ ]] || return 1
  printf '%s\n' "${BASH_REMATCH[1]}"
}

if [[ -n "$validate_only" ]]; then
  [[ -z "$manifest$approval$outputs$pipeline_manifest" ]] || sc_die 2 "--validate-manifest takes no other option"
  sc_step "validate manifest (offline)"
  [[ -f "$validate_only" && ! -L "$validate_only" ]] || sc_die 25 "manifest not found (or a symbolic link): ${validate_only}"
  id="$(manifest_id "$validate_only")" || sc_die 25 "the manifest must be experiments/<id>/manifest.json inside the repository"
  sc_experiment_require_manifest "$validate_only" "$id"
  kind="$(jq -r .kind "$validate_only")"
  sc_result "PASS manifest experiments/${id}/manifest.json is valid (kind ${kind}); validation only, nothing was run"
  exit 0
fi

[[ -n "$manifest" && -n "$approval" && -n "$outputs" ]] ||
  { usage >&2; sc_die 2 "--manifest, --approval-record and --outputs-file are required (or --validate-manifest)"; }

sc_step "gate: committed, valid manifest"
sc_require_tracked_file "$manifest" "experiment manifest"
id="$(manifest_id "$manifest")" || sc_die 25 "the manifest must be experiments/<id>/manifest.json inside the repository"
manifest_rel="experiments/${id}/manifest.json"
sc_experiment_require_manifest "$manifest" "$id"
m() { jq -r "$1" "$manifest"; }
kind="$(m .kind)"
env_name="$(m .environment)"
region="$(m .region)"
cost_bound="$(m .costBoundUsd)"
max_minutes="$(m .maxDurationMinutes)"
manifest_sum="$(sc_sha256 "$manifest")"
sc_info "experiment ${id}: kind ${kind}, ${env_name}/${region}, cost bound USD ${cost_bound}, at most ${max_minutes} minutes"
if [[ "$kind" == "retrieval-modes" ]]; then
  sc_die 25 "kind retrieval-modes cannot run through the deployed API: query-request-v1 (modules/services/src/main/scala/scholarchain/services/api/Wire.scala) has no retrieval-mode selector, so graph-only, vector-only and fused retrieval cannot be chosen per request; it needs a reviewed rag or services change first"
fi

sc_step "gate: clean source tree"
sc_require_clean_tree

sc_step "gate: approval record and commit binding"
sc_require_tracked_file "$approval"
required_keys=(experiment_id manifest_path manifest_sha256 git_sha environment region account_id outputs_sha256 run_id expires_utc cost_bound_usd approved_by experiment_run_approved)
if sc_experiment_is_pipeline_kind "$kind"; then required_keys+=(pipeline_run_manifest_sha256); fi
for key in "${required_keys[@]}"; do
  [[ -n "$(sc_record_field "$approval" "$key")" ]] || sc_die 21 "approval record lacks '${key}:'"
done
r() { sc_record_field "$approval" "$1"; }
[[ "$(r experiment_run_approved)" == "true" ]] || sc_die 21 "approval record does not approve an experiment run"
[[ "$(r experiment_id)" == "$id" ]] || sc_die 21 "approval record experiment_id differs from ${id}"
[[ "$(r manifest_path)" == "$manifest_rel" ]] || sc_die 21 "approval record manifest_path differs from ${manifest_rel}"
[[ "$(r manifest_sha256)" == "$manifest_sum" ]] || sc_die 21 "approval record manifest_sha256 differs from sha256(${manifest_rel}) ${manifest_sum}"
[[ "$(r environment)" == "$env_name" ]] || sc_die 21 "approval record environment differs from the manifest"
[[ "$(r region)" == "$region" ]] || sc_die 21 "approval record Region differs from the manifest"
jq -en --arg a "$(r cost_bound_usd)" --argjson b "$cost_bound" '($a | tonumber? // null) == $b' >/dev/null ||
  sc_die 21 "approval record cost_bound_usd ($(r cost_bound_usd)) differs from the manifest's costBoundUsd (${cost_bound})"
approved_account="$(r account_id)"
[[ "$approved_account" =~ ^[0-9]{12}$ ]] || sc_die 21 "approval record account_id is not 12 digits"
run_id="$(r run_id)"
[[ "$run_id" =~ ^[a-z0-9][a-z0-9-]{5,39}$ ]] || sc_die 21 "approval record run_id must be 6-40 characters of [a-z0-9-]"
expires_utc="$(r expires_utc)"
sc_require_record_window "$approval" "$expires_utc" "$SC_EXPERIMENT_APPROVAL_MAX_SECONDS"
failure_trigger="$(r failure_trigger)"
sc_experiment_failure_trigger_ok "$kind" "$failure_trigger" ||
  sc_die 21 "approval record failure_trigger is accepted only for kind failure-recovery and only as 1-64 characters of [A-Za-z0-9._-]"
git_sha="$(r git_sha)"
sc_require_approved_commit "$git_sha" "$approval"
sc_info "run ${run_id} approved by $(r approved_by) until ${expires_utc}"

sc_step "gate: committed deployment outputs bound to the record"
sc_require_tracked_file "$outputs" "outputs file"
outputs_rel="$(sc_repo_relpath "$outputs")"
[[ "$outputs_rel" == reports/deployments/* ]] || sc_die 21 "the outputs file must be committed deployment evidence under reports/deployments/ (found ${outputs_rel})"
outputs_sum="$(sc_sha256 "$outputs")"
[[ "$outputs_sum" == "$(r outputs_sha256)" ]] || sc_die 21 "sha256 of ${outputs_rel} differs from the record's outputs_sha256"
o() { jq -r "$1" "$outputs"; }
[[ "$(o .region.value)" == "$region" ]] || sc_die 21 "the deployment's Region $(o .region.value) differs from the manifest's ${region}"
export AWS_REGION="$region"

pipeline_rel=""
pipeline_sum=""
if sc_experiment_is_pipeline_kind "$kind"; then
  sc_step "gate: committed pipeline run manifest bound to the record"
  [[ -n "$pipeline_manifest" ]] || sc_die 11 "kind ${kind} measures one pipeline run: --pipeline-run-manifest is required"
  sc_require_tracked_file "$pipeline_manifest" "pipeline run manifest"
  pipeline_rel="$(sc_repo_relpath "$pipeline_manifest")"
  [[ "$pipeline_rel" == reports/deployments/pipeline-runs/*/run-manifest.json ]] ||
    sc_die 21 "the pipeline run manifest must be committed under reports/deployments/pipeline-runs/ (found ${pipeline_rel})"
  pipeline_sum="$(sc_sha256 "$pipeline_manifest")"
  [[ "$pipeline_sum" == "$(r pipeline_run_manifest_sha256)" ]] || sc_die 21 "sha256 of ${pipeline_rel} differs from the record's pipeline_run_manifest_sha256"
  p() { jq -r "$1" "$pipeline_manifest"; }
  [[ "$(p .mode)" == "cloud" ]] || sc_die 21 "the pipeline run manifest is not a cloud run"
  [[ "$(p .outputsFile)" == "$outputs_rel" ]] || sc_die 21 "the pipeline run used $(p .outputsFile), not ${outputs_rel}"
  execution_arn="$(p '.executionArn // empty')"
  [[ "$execution_arn" == arn:*:states:*:execution:* ]] || sc_die 21 "the pipeline run manifest names no execution ARN"
else
  [[ -z "$pipeline_manifest" ]] || sc_die 2 "--pipeline-run-manifest belongs to the pipeline kinds (A-C) only"
fi

sc_step "gate: run_id ${run_id} unused and the raw directory new"
raw_root="${SC_REPO_ROOT}/experiments/${id}/raw"
raw="${raw_root}/${run_id}"
[[ ! -e "$raw" && ! -L "$raw" ]] || sc_die 26 "experiments/${id}/raw/${run_id}/ already exists; raw results are immutable (use a new run_id and record)"
while IFS= read -r -d '' rec; do
  if [[ "$(jq -r '.runId // empty' "$rec" 2>/dev/null)" == "$run_id" ]]; then
    sc_die 21 "run_id ${run_id} was already used (${rec#"$SC_REPO_ROOT"/}); one approval record authorizes one run"
  fi
done < <(find "${SC_REPO_ROOT}/experiments" -path '*/raw/*' -name run-record.json -type f -print0 2>/dev/null)

sc_step "gate: account"
sc_require_cmd aws
caller="$(sc_retry 3 5 sc_caller_account 2>/dev/null)" || sc_die 40 "sts get-caller-identity failed (error text suppressed: it can name the profile)"
[[ "$caller" == "$approved_account" && "$caller" == "$(o .account_id.value)" ]] ||
  sc_die 22 "credentials (${caller}), approval record (${approved_account}) and deployment ($(o .account_id.value)) do not name the same account"

base_url=""
if [[ "$kind" == "query-load" ]]; then
  sc_step "gate: query-load inputs"
  sc_require_cmd curl
  sc_api_key_ok SCHOLARCHAIN_EXPERIMENT_API_KEY ||
    sc_die 11 "SCHOLARCHAIN_EXPERIMENT_API_KEY must hold a well-formed API key (32-512 b64token characters; value not printed)"
  sc_require_env SCHOLARCHAIN_API_BASE_URL
  base_url="$SCHOLARCHAIN_API_BASE_URL"
  sc_https_base_url "$base_url"
  [[ "$(o '.ecs_services.value["query-api"] // 0')" -gt 0 ]] || sc_die 25 "the deployment runs no query-api task (ecs_services in ${outputs_rel})"
  sc_info "API ${base_url}; estimated query cost USD $(sc_experiment_query_cost "$manifest") (bound USD ${cost_bound})"
fi

config="${SC_REPO_ROOT}/infra/config/scholarchain-config-${env_name}.yaml"
[[ -f "$config" ]] || sc_die 11 "deployment configuration not found: ${config#"$SC_REPO_ROOT"/}"
period="$(m '.parameters.metricPeriodSeconds // 60')"

if $dry_run; then
  sc_step "dry run: what would run"
  case "$kind" in
    pipeline-baseline | pipeline-burst | embedding-backlog)
      printf '    collect execution %s (history, EMR cluster, CloudWatch %s s) into experiments/%s/raw/%s/\n' "$execution_arn" "$period" "$id" "$run_id" ;;
    query-load)
      printf '    levels %s x %s requests to %s/v1/query, then CloudWatch (%s s) into experiments/%s/raw/%s/\n' \
        "$(m '.parameters.concurrencyLevels | map(tostring) | join(",")')" "$(m .parameters.requestsPerLevel)" "$base_url" "$period" "$id" "$run_id" ;;
    failure-recovery)
      printf '    observe for %s minutes every %s s, then CloudWatch (%s s) into experiments/%s/raw/%s/\n' \
        "$(m .parameters.observeMinutes)" "$(m .parameters.pollSeconds)" "$period" "$id" "$run_id" ;;
  esac
  sc_result "PASS dry run; nothing written, no experiment traffic sent (the record stays unused)"
  exit 0
fi

# ---------------------------------------------------------------------------------------------
# Run. From here on every failure writes run-record.json with status FAILED (never discarded):
# explicit failures through fail_run, every other exit or signal through the run guard
# (scripts/lib/experiment.sh), which is installed before the raw directory is created and
# activated right after.
# ---------------------------------------------------------------------------------------------
started_at="$(sc_utc_now)"
started_epoch="$(date -u +%s)"
deadline=$((started_epoch + max_minutes * 60))
window_start="$started_at"
window_end=""
limits='{}'
run_ids="$(jq -nc --arg r "$run_id" '{experimentRunId:$r}')"
namespaces='[]'
status="FAILED"
reason="the run did not finish"

# write_run_record: run-record.json from the current status and reason, written to a partial file
# and renamed, so a failed write never leaves a truncated record. Returns non-zero on failure.
write_run_record() {
  local files='[]' f h partial="${raw}/.run-record.json.partial"
  while IFS= read -r -d '' f; do
    [[ "$f" == "${raw}/run-record.json" || "$f" == "$partial" ]] && continue
    h="$(sc_sha256 "$f")" || return 1
    files="$(jq -c --arg p "${f#"$SC_REPO_ROOT"/}" --arg h "$h" '. + [{path:$p, sha256:$h}]' <<<"$files")" || return 1
  done < <(find "$raw" -type f -print0 | LC_ALL=C sort -z)
  if ! write_run_record_json "$files" >"$partial"; then
    rm -f -- "$partial"
    return 1
  fi
  mv -f -- "$partial" "${raw}/run-record.json"
}

# record_failed <reason>: the run guard's writer (must return, never exit).
record_failed() {
  status="FAILED"
  reason="$1"
  write_run_record
}

write_run_record_json() {
  local files="$1"
  jq -n --arg id "$id" --arg kind "$kind" --arg run "$run_id" --arg sha "$git_sha" --arg head "$(sc_git_sha)" \
    --arg manifest "$manifest_rel" --arg msum "$manifest_sum" --arg approval "$(sc_repo_relpath "$approval")" \
    --arg expires "$expires_utc" --arg account "$caller" --arg region "$region" --arg env "$env_name" \
    --arg outputs "$outputs_rel" --arg osum "$outputs_sum" --arg pipeline "$pipeline_rel" --arg psum "$pipeline_sum" \
    --arg cfg "${config#"$SC_REPO_ROOT"/}" --arg cfg_sum "$(sc_sha256 "$config")" \
    --argjson snapshots "$(sc_config_snapshots_json "$config")" --argjson manifest_json "$(jq -c . "$manifest")" \
    --argjson limits "$limits" --argjson ids "$run_ids" --arg started "$started_at" --arg ended "$(sc_utc_now)" \
    --arg wstart "$window_start" --arg wend "${window_end:-$(sc_utc_now)}" --argjson ns "$namespaces" \
    --argjson files "$files" --arg status "$status" --arg reason "$reason" --argjson cost "$cost_bound" \
    '{schemaVersion:"scholarchain-experiment-run-v1", experimentId:$id, kind:$kind, runId:$run,
      status:$status, reason:(if $status == "SUCCEEDED" then null else $reason end),
      commitSha:$sha, headSha:$head, manifest:{path:$manifest, sha256:$msum, content:$manifest_json},
      approvalRecord:$approval, approvalExpiresUtc:$expires, account:$account, region:$region, environment:$env,
      costBoundUsd:$cost, outputsFile:{path:$outputs, sha256:$osum},
      pipelineRunManifest:(if $pipeline == "" then null else {path:$pipeline, sha256:$psum} end),
      configuration:{file:$cfg, sha256:$cfg_sum}, datasetSnapshots:$snapshots,
      resourceLimits:$limits, runIds:$ids, startedAt:$started, endedAt:$ended,
      metricLocations:{rawFiles:$files, cloudwatch:{namespaces:$ns, window:{start:$wstart, end:$wend}}}}'
}

# fail_run <reason>: an explicit failure. The record is written first, then marked final, so the
# guard does not overwrite the specific reason with a generic one.
fail_run() {
  reason="$1"
  status="FAILED"
  write_run_record || sc_warn "run-record.json could not be written"
  sc_run_guard_recorded
  sc_die 72 "experiment ${id} run ${run_id} failed: ${reason}; raw results and run-record.json (status FAILED) are in experiments/${id}/raw/${run_id}/ (commit them; failed runs are never discarded)"
}

# export_metrics <set function> <args...>: queries -> cloudwatch.json for the window. Each step
# returns explicitly: callers use `export_metrics ... || fail_run`, where set -e is not in force.
export_metrics() {
  local q="${raw}/cloudwatch-queries.json"
  "$@" | sc_cw_number >"$q" || return 1
  namespaces="$(jq -c '[.[].MetricStat.Metric.Namespace] | unique' "$q")" || return 1
  sc_cw_export "$q" "$window_start" "$window_end" "${raw}/cloudwatch.json" || return 1
  rm -f -- "$q"
}

base_limits() {
  jq -nc --argjson m "$(jq -c '{maxDurationMinutes, costBoundUsd, parameters}' "$manifest")" \
    --argjson t "$(o '.toggles.value // {}' | jq -c .)" --argjson s "$(o '.ecs_services.value // {}' | jq -c .)" \
    '{manifest:$m, deploymentToggles:$t, serviceDesiredCounts:$s}'
}

# The guard first (it writes nothing until activated), then the raw directory, then activation:
# mkdir fails if the directory appeared meanwhile, and the guard never writes into a directory
# this run did not create.
sc_run_guard_install record_failed
mkdir -p "$raw_root"
mkdir "$raw"
sc_run_guard_activate
limits="$(base_limits)"

# ---------------------------------------------------------------------------------------------
# Kinds A, B, C: one committed pipeline run.
# ---------------------------------------------------------------------------------------------
run_pipeline_kind() {
  sc_run_step "${kind}: execution ${execution_arn##*:}"
  local exec_json start stop exec_status exec_name prefix cluster_id
  exec_json="$(sc_retry 3 10 sc_aws stepfunctions describe-execution --execution-arn "$execution_arn")" ||
    fail_run "describe-execution failed"
  exec_status="$(jq -r .status <<<"$exec_json")"
  [[ "$exec_status" != "RUNNING" ]] || fail_run "the pipeline execution is still RUNNING; measure it after it ends"
  jq 'del(.input, .output)' <<<"$exec_json" >"${raw}/execution.json"
  start="$(jq -r .startDate <<<"$exec_json")"
  stop="$(jq -r '.stopDate // empty' <<<"$exec_json")"
  window_start="$(date -u -d "$start" +%Y-%m-%dT%H:%M:%SZ)" || fail_run "unreadable execution startDate"
  window_end="$(date -u -d "${stop:-now}" +%Y-%m-%dT%H:%M:%SZ)" || fail_run "unreadable execution stopDate"
  # Five minutes of margin on both sides for the 60/300 s metric periods.
  window_start="$(date -u -d "${window_start} 5 minutes ago" +%Y-%m-%dT%H:%M:%SZ)"
  window_end="$(date -u -d "${window_end} 5 minutes" +%Y-%m-%dT%H:%M:%SZ)"
  run_ids="$(jq -c --arg e "$execution_arn" --arg s "$exec_status" --argjson p "$(jq -c '{runId, codeVersion, stageRunIds:(.stageRunIds // null)}' "$pipeline_manifest")" \
    '. + {pipelineExecutionArn:$e, pipelineExecutionStatus:$s, pipelineRun:$p}' <<<"$run_ids")"

  sc_run_step "${kind}: execution history"
  SC_AWS_TIMEOUT=300 sc_retry 3 10 sc_aws stepfunctions get-execution-history --execution-arn "$execution_arn" --max-items 5000 \
    >"${raw}/execution-history.json" || fail_run "get-execution-history failed"

  sc_run_step "${kind}: transient EMR cluster"
  exec_name="${execution_arn##*:}"
  prefix="$(o '.ecs_cluster_name.value')"
  prefix="${prefix%-cluster}"
  cluster_id="$(sc_retry 3 10 sc_aws emr list-clusters --created-after "$window_start" --created-before "$window_end" \
    --query "Clusters[?Name=='${prefix}-pipeline-${exec_name}'].Id | [0]" --output text)" || fail_run "emr list-clusters failed"
  if [[ "$cluster_id" =~ ^j-[A-Z0-9]+$ ]]; then
    sc_retry 3 10 sc_aws emr describe-cluster --cluster-id "$cluster_id" >"${raw}/emr-cluster.json" || fail_run "describe-cluster failed"
    sc_retry 3 10 sc_aws emr list-steps --cluster-id "$cluster_id" >"${raw}/emr-steps.json" || fail_run "list-steps failed"
    sc_retry 3 10 sc_aws emr list-instance-groups --cluster-id "$cluster_id" >"${raw}/emr-instance-groups.json" || fail_run "list-instance-groups failed"
    sc_retry 3 10 sc_aws emr get-managed-scaling-policy --cluster-id "$cluster_id" >"${raw}/emr-managed-scaling.json" ||
      fail_run "get-managed-scaling-policy failed"
    run_ids="$(jq -c --arg c "$cluster_id" '. + {emrClusterId:$c}' <<<"$run_ids")"
    limits="$(jq -c --slurpfile g "${raw}/emr-instance-groups.json" --slurpfile s "${raw}/emr-managed-scaling.json" \
      '. + {emrInstanceGroups:[$g[0].InstanceGroups[]? | {name:.Name, role:.InstanceGroupType, market:.Market, type:.InstanceType, requested:.RequestedInstanceCount, running:.RunningInstanceCount}],
            emrManagedScaling:($s[0].ManagedScalingPolicy.ComputeLimits // null)}' <<<"$limits")"
  else
    fail_run "no EMR cluster named ${prefix}-pipeline-${exec_name} was created in the execution window"
  fi

  sc_run_step "${kind}: CloudWatch (${period} s) ${window_start} .. ${window_end}"
  if [[ "$kind" == "embedding-backlog" ]]; then
    export_metrics sc_cw_set_embedding "$outputs" "$period" || fail_run "cloudwatch get-metric-data failed"
  else
    export_metrics sc_cw_set_emr "$cluster_id" "$period" || fail_run "cloudwatch get-metric-data failed"
  fi
}

# ---------------------------------------------------------------------------------------------
# Kind D: query load through the deployed API.
# ---------------------------------------------------------------------------------------------
# one_request <level> <client> <seq> <body file> <max seconds> <out csv>
one_request() {
  local level="$1" client="$2" seq="$3" body="$4" max="$5" csv="$6" t0 t1 code rc resp qid
  resp="$(mktemp "${work}/resp.XXXXXX")"
  t0="$(date -u +%s%3N)"
  rc=0
  code="$(printf 'Authorization: Bearer %s\n' "$SCHOLARCHAIN_EXPERIMENT_API_KEY" |
    curl -sS -o "$resp" -w '%{http_code}' --connect-timeout 10 --max-time "$max" -X POST \
      -H 'Content-Type: application/json' --data-binary "@${body}" -H @- "${base_url}/v1/query" 2>/dev/null)" || rc=$?
  t1="$(date -u +%s%3N)"
  [[ "$code" =~ ^[0-9]{3}$ ]] || code="000"
  qid="$(jq -r '.queryId // .error.code // empty' "$resp" 2>/dev/null | tr -cd 'A-Za-z0-9_-' || true)"
  rm -f -- "$resp"
  printf '%s,%s,%s,%s,%s,%s,%s,%s,%s\n' "$level" "$client" "$seq" "$t0" "$t1" "$((t1 - t0))" "$code" "$rc" "$qid" >>"$csv"
}

# client <level> <client index> <requests> <body> <max> <csv>: sequential requests until done or
# the run deadline.
client() {
  local level="$1" c="$2" n="$3" body="$4" max="$5" csv="$6" i
  for ((i = 1; i <= n; i++)); do
    (($(date -u +%s) < deadline)) || break
    one_request "$level" "$c" "$i" "$body" "$max" "$csv"
  done
}

run_query_load() {
  local timeout_ms max_timeout_ms max body per level levels pause total_sent c share rem
  timeout_ms="$(sc_yaml_scalar "$config" servicesRuntime.query.defaultTimeoutMs)"
  max_timeout_ms="$(sc_yaml_scalar "$config" servicesRuntime.query.maxTimeoutMs)"
  [[ "$timeout_ms" =~ ^[0-9]+$ && "$max_timeout_ms" =~ ^[0-9]+$ ]] || fail_run "cannot read servicesRuntime.query time limits from ${config#"$SC_REPO_ROOT"/}"
  max=$((max_timeout_ms / 1000 + 15))
  work="$(mktemp -d "${TMPDIR:-/tmp}/scholarchain-load.XXXXXX")"
  chmod 700 "$work"
  # Removed by the run guard on every exit (its EXIT trap must not be replaced here).
  SC_RUN_TMPDIRS+=("$work")
  body="${work}/query.json"
  jq -n --arg q "$QUERY_LOAD_QUESTION" --argjson t "$timeout_ms" '{question:$q, mode:"SYNC", constraints:{timeoutMs:$t}}' >"$body"
  cp "$body" "${raw}/request-body.json"
  per="$(m .parameters.requestsPerLevel)"
  pause="$(m .parameters.pauseBetweenLevelsSeconds)"
  mapfile -t levels < <(m '.parameters.concurrencyLevels[]')
  echo "level,client,seq,start_epoch_ms,end_epoch_ms,latency_ms,http_status,curl_exit,query_id_or_error" >"${raw}/requests.csv"
  local level_log='[]' first=true
  for level in "${levels[@]}"; do
    if ! $first && ((pause > 0)); then
      sc_info "pause ${pause} s between levels"
      sleep "$pause"
    fi
    first=false
    (($(date -u +%s) < deadline)) || { sc_warn "maxDurationMinutes reached; level ${level} and later not run"; break; }
    sc_run_step "query-load: level ${level} (${per} requests)"
    local lstart lend pids=()
    lstart="$(sc_utc_now)"
    share=$((per / level))
    rem=$((per % level))
    for ((c = 1; c <= level; c++)); do
      local n_c=$share
      ((c <= rem)) && n_c=$((share + 1))
      client "$level" "$c" "$n_c" "$body" "$max" "${work}/level-${level}-client-${c}.csv" &
      pids+=("$!")
      # The run guard stops these clients if the script exits or is signalled meanwhile.
      SC_RUN_PIDS+=("$!")
    done
    for c in "${pids[@]}"; do wait "$c" || true; done
    SC_RUN_PIDS=()
    lend="$(sc_utc_now)"
    cat "${work}"/level-"${level}"-client-*.csv 2>/dev/null | LC_ALL=C sort -t, -k4,4n >>"${raw}/requests.csv" || true
    level_log="$(jq -c --argjson l "$level" --arg s "$lstart" --arg e "$lend" '. + [{level:$l, start:$s, end:$e}]' <<<"$level_log")"
  done
  total_sent="$(($(wc -l <"${raw}/requests.csv") - 1))"
  printf '%s\n' "$level_log" | jq . >"${raw}/levels.json"
  window_end="$(sc_utc_now)"
  run_ids="$(jq -c --argjson n "$total_sent" '. + {requestsSent:$n}' <<<"$run_ids")"
  limits="$(jq -c --argjson t "$timeout_ms" --argjson m "$max" '. + {requestTimeoutMs:$t, clientMaxSeconds:$m}' <<<"$limits")"
  sc_info "${total_sent} requests sent"
  # Metrics: one period of margin before the first and after the last request.
  window_start="$(date -u -d "${window_start} ${period} seconds ago" +%Y-%m-%dT%H:%M:%SZ)"
  window_end="$(date -u -d "${window_end} ${period} seconds" +%Y-%m-%dT%H:%M:%SZ)"
  sc_info "waiting ${period} s so the last metric period is published"
  sleep "$period"
  sc_run_step "query-load: CloudWatch (${period} s) ${window_start} .. ${window_end}"
  export_metrics sc_cw_set_services "$outputs" "$period" || fail_run "cloudwatch get-metric-data failed"
}

# ---------------------------------------------------------------------------------------------
# Kind F: observation of a failure and its recovery (the failure is triggered by the human).
# ---------------------------------------------------------------------------------------------
run_failure_recovery() {
  local minutes poll cluster svc q sample end_obs
  minutes="$(m .parameters.observeMinutes)"
  poll="$(m .parameters.pollSeconds)"
  cluster="$(o .ecs_cluster_name.value)"
  end_obs=$(($(date -u +%s) + minutes * 60))
  ((end_obs <= deadline)) || end_obs=$deadline
  sc_run_step "failure-recovery: observing for ${minutes} minutes every ${poll} s (trigger the approved safe failure now)"
  : >"${raw}/observations.jsonl"
  while (($(date -u +%s) < end_obs)); do
    sample="$(jq -nc --arg t "$(sc_utc_now)" '{at:$t, queues:{}, services:{}}')"
    for q in $(o '.queues.value // {} | to_entries[] | .value'); do
      local attrs
      attrs="$(sc_retry 2 5 sc_aws sqs get-queue-attributes --queue-url "$q" \
        --attribute-names ApproximateNumberOfMessages ApproximateNumberOfMessagesNotVisible ApproximateNumberOfMessagesDelayed \
        --query Attributes --output json 2>/dev/null)" || attrs='{"error":"get-queue-attributes failed"}'
      sample="$(jq -c --arg n "${q##*/}" --argjson a "$attrs" '.queues[$n] = $a' <<<"$sample")"
    done
    for svc in $(o '.ecs_services.value // {} | to_entries[] | select(.value > 0) | .key'); do
      local d
      d="$(sc_retry 2 5 sc_aws ecs describe-services --cluster "$cluster" --services "$svc" \
        --query 'services[0].{desired:desiredCount,running:runningCount,pending:pendingCount,taskDefinition:taskDefinition}' --output json 2>/dev/null)" ||
        d='{"error":"describe-services failed"}'
      sample="$(jq -c --arg n "$svc" --argjson d "$d" '.services[$n] = $d' <<<"$sample")"
    done
    printf '%s\n' "$sample" >>"${raw}/observations.jsonl"
    sleep "$poll"
  done
  window_end="$(sc_utc_now)"
  sc_run_step "failure-recovery: service events"
  local events='{}'
  for svc in $(o '.ecs_services.value // {} | to_entries[] | select(.value > 0) | .key'); do
    local ev
    ev="$(sc_retry 3 5 sc_aws ecs describe-services --cluster "$cluster" --services "$svc" --query 'services[0].events[:50]' --output json)" ||
      fail_run "describe-services ${svc} failed"
    events="$(jq -c --arg n "$svc" --argjson e "$ev" '.[$n] = $e' <<<"$events")"
  done
  printf '%s\n' "$events" | jq . >"${raw}/service-events.json"
  window_start="$(date -u -d "${window_start} ${period} seconds ago" +%Y-%m-%dT%H:%M:%SZ)"
  window_end="$(date -u -d "${window_end} ${period} seconds" +%Y-%m-%dT%H:%M:%SZ)"
  sleep "$period"
  sc_run_step "failure-recovery: CloudWatch (${period} s) ${window_start} .. ${window_end}"
  export_metrics sc_cw_set_recovery "$outputs" "$period" || fail_run "cloudwatch get-metric-data failed"
  # failure_trigger was validated at the approval gate (sc_experiment_failure_trigger_ok).
  run_ids="$(jq -c --arg t "$failure_trigger" --argjson n "$(wc -l <"${raw}/observations.jsonl")" \
    '. + {samples:$n, failureTrigger:(if $t == "" then null else $t end)}' <<<"$run_ids")"
}

case "$kind" in
  pipeline-baseline | pipeline-burst | embedding-backlog) run_pipeline_kind ;;
  query-load) run_query_load ;;
  failure-recovery) run_failure_recovery ;;
  *) fail_run "internal error: unsupported kind ${kind}" ;;
esac

# The secret scan runs BEFORE the final record (Phase 13 review F3): a match, or a file that
# cannot be scanned, records status FAILED with the locations (never the text) and exits 72, so a
# SUCCEEDED record is never left behind for results that need review first.
sc_run_step "secret scan of the raw results"
if leaks="$(sc_experiment_raw_leaks "$raw")"; then
  fail_run "secret-like text, or a file that could not be scanned, in the raw results at ${leaks% } (the text is not printed); the human decides how to handle them before anything is committed"
fi
status="SUCCEEDED"
reason=""
write_run_record
if sc_leak_scan "${raw}/run-record.json"; then
  fail_run "secret-like text in run-record.json (the text is not printed); the human decides how to handle it before anything is committed"
fi
sc_run_guard_recorded
printf 'RAW %s\n' "experiments/${id}/raw/${run_id}/"
sc_result "PASS experiment ${id} (${kind}) run ${run_id} recorded in experiments/${id}/raw/${run_id}/ (commit it before the next run)"
