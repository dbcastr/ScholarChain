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
#   --validate-manifest  offline schema check of a manifest (no approval, no AWS, no writes); for
#                        kind query-set also of its question set experiments/<id>/questions.json
#                        (shape, sha256 and count; not whether it is committed)
#   --dry-run            every gate below, including the read-only account check, then print
#                        what would run; nothing is written and no experiment traffic is sent
#
# Manifest schema (JSON, committed under experiments/<id>/, owned by experiment-engineer): see
# scripts/lib/experiment.sh (the six kinds of the specification's Phase 15 experiments A-F and
# their bounded integer parameters, plus query-set, the fused-retrieval evaluation of Phase 15
# decisions 19 and 20, whose question set and raw files are specified there too). A manifest never
# supplies a command, a path to execute, a URL or a shell fragment; cloud work goes only through
# fixed read operations listed below and, for query-load and query-set, through the deployed API
# at SCHOLARCHAIN_API_BASE_URL.
#
# Human approval flow (mirrors the bounded-pipeline flow in infra/terraform/README.md):
#   1. experiment-engineer commits the manifest (and, for kinds A-C, the evidence of the pipeline
#      run it measures is already committed). Call that commit E; the tree is clean at E.
#   2. The human writes docs/agent-runs/phase-NN/experiment-approval-<run_id>.md and commits ONLY
#      that file (commit R, a child of the git_sha commit below; E for the first run):
#        experiment_id: <id>
#        manifest_path: experiments/<id>/manifest.json
#        manifest_sha256: <sha256sum of the manifest>
#        git_sha: <the current HEAD at approval time, 40 hex: the clean commit that holds every
#                  earlier run's committed evidence (E for the first run); the record is
#                  committed alone as its child. The clean-tree gate (common.sh:78-83) makes
#                  each run's evidence a new commit, and sc_require_approved_commit
#                  (common.sh:189-196) refuses a record pinned to an older commit (21)>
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
#   - query-set: the question set experiments/<id>/questions.json is a committed regular file,
#     identical to its HEAD blob (21 otherwise), with the manifest's questionsSha256, exactly
#     questionCount questions and the grammar of scripts/lib/experiment.sh (25 otherwise);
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
#   - query-load and query-set: SCHOLARCHAIN_EXPERIMENT_API_KEY is a well-formed key and
#     SCHOLARCHAIN_API_BASE_URL an https base URL (11), and the deployment runs query-api (25);
#     query-set also explain-api, and evidence-api when maxEvidenceReadsPerQuery > 0 (25).
#
# What each kind does (all AWS calls are reads with timeouts; reads are retried):
#   pipeline-baseline, pipeline-burst (A, B): stepfunctions DescribeExecution and
#     GetExecutionHistory of the pipeline run; emr ListClusters (the transient cluster
#     <prefix>-pipeline-<execution name>), the AWS CLI's describe-cluster (a composite command:
#     it calls DescribeCluster, then ListInstanceGroups, or ListInstanceFleets for a fleet
#     cluster, then ListBootstrapActions, and fails when any of them fails; its output carries the
#     instance groups, and emr-instance-groups.json is copied from it, because the installed CLI,
#     aws-cli/2.39.6, has no list-instance-groups command: Phase 15 work order 95 and
#     review-report-32 finding 2), ListSteps, GetManagedScalingPolicy and ListInstances; s3
#     GetObject of the Hadoop driver's
#     pipeline-report.json and the Spark run report (run directories from the committed run
#     manifest), s3 ListObjectsV2 and GetObject of the MapReduce job history files (*.jhist) under
#     the cluster's EMR log prefix (Phase 15 work order 02, G5: record counts, task counts, shuffle
#     bytes and failures, summarized in job-counters.json); cloudwatch GetMetricData for the EMR
#     capacity and YARN set, plus AWS/Neptune when the deployment has enable_neptune.
#     DescribeExecution, GetExecutionHistory, ListClusters, describe-cluster and ListSteps are
#     fatal for A and B; every later read, and the instance-group copy, is soft: a failure is
#     recorded in the raw file and in run-record.json collectionErrors, and the run continues.
#   embedding-backlog (C): the same execution and EMR reads (no job counters), plus GetMetricData
#     for the embedding queues, the embed task families and the embedding model. For C every EMR
#     read is soft (emr_read), including the cluster lookup, and so is GetExecutionHistory
#     (history_read; review-report-32 finding 8), so the CloudWatch export, whose window comes
#     from DescribeExecution alone, is never lost to them; only DescribeExecution stays fatal.
#   A fatal read writes through a partial file that is renamed into place only when the command
#     succeeds with non-empty output (sc_experiment_write_through, scripts/lib/experiment.sh); on
#     failure the partial file is removed, so no 0-byte or truncated raw file is left, and the
#     FAILED record's reason names the read (review-report-32 finding 8). A retried read passes
#     sc_retry directly, and each attempt truncates the partial file, so a kept raw file holds only
#     the successful attempt's output (review-report-33 finding 4). Soft reads use the same path.
#   The complete list of AWS CLI operations of this script and its libraries, checked against the
#   installed CLI's help, is scripts/tests/fixtures/experiment-cli-operations.txt
#   (scripts/tests/test-experiment-cli-ops.sh fails on any other operation).
#   query-load (D): for each concurrency level, that many concurrent clients send
#     requestsPerLevel synchronous POST /v1/query requests in total (the question is the top-5
#     distinct-coauthor ranking in the latest graph.windows entry of the committed configuration,
#     as in smoke-test.sh, recorded as runIds.queryLoadQuestion; no Idempotency-Key,
#     constraints.timeoutMs = servicesRuntime.query.defaultTimeoutMs, curl --max-time =
#     maxTimeoutMs + 15 s), one CSV line per request (columns: SC_EXPERIMENT_REQUESTS_CSV_HEADER
#     in scripts/lib/experiment.sh; the last two, abstained and abstention_code, come from the
#     response body as fixed tokens only, because an abstention is HTTP 200; the counts are
#     runIds.requestOutcomes); then, for the optional scaleInTailMinutes, no requests while the
#     window stays open (a target-tracking scale-in of query-api); then service-quotas
#     GetServiceQuota of the outputs' experiment_bedrock_quota_codes (soft; bedrock-quotas.json
#     and resourceLimits.bedrockQuotas) and GetMetricData for the service set (ECS, Container
#     Insights, ALB, query-job queues, DynamoDB, the synthesis model, and AWS/Neptune with
#     enable_neptune). Clients stop starting requests when maxDurationMinutes is reached, and the
#     tail is cut to fit it.
#   query-set (Phase 15 work order 117): the committed questions, strictly one at a time (no
#     automatic re-ask): POST /v1/query (SYNC, constraints.timeoutMs = defaultTimeoutMs, curl
#     --max-time = maxTimeoutMs + 15 s, the same headers and key handling as query-load), right
#     after it GET /v1/explain/{queryId}, then GET /v1/evidence/{id}?bundleId=<bundle> for at
#     most maxEvidenceReadsPerQuery IDs of answer.evidenceIds at evidenceReadsPerSecond (reads:
#     curl --max-time 15 s), then pauseBetweenQuestionsSeconds. No question starts past
#     maxDurationMinutes; the questions not asked are recorded (runIds.querySet). An HTTP 401 or
#     403 stops the loop and the run is FAILED; so is a run in which no question got HTTP 200.
#     Every timing and status is recorded (requests.csv, explain.jsonl, evidence.jsonl); response
#     bodies are kept (human decision-20) with the API host relativized or replaced
#     (api-host-relativized-v1, scripts/lib/experiment.sh sc_qs_line). Then the same Bedrock quota
#     and CloudWatch reads as query-load. No AWS operation beyond those of query-load.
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
#   observations.jsonl, service-events.json, cloudwatch.json; for query-set questions.json, a copy
#   of the committed question set whose sha256 is runIds.questionsSha256, requests.csv,
#   responses.jsonl, explain.jsonl, evidence.jsonl, bedrock-quotas.json and cloudwatch.json).
# A failure after the raw directory exists still writes run-record.json with status FAILED, the
# reason and the start and end times, and the script exits 72; failed runs are never silently
# discarded. This covers explicit failures and, through the run guard in scripts/lib/experiment.sh
# (an EXIT trap and INT, TERM and HUP traps installed before the raw directory is created), every
# unplanned exit and signal: the reason then names the exit code or the signal and the last step.
# On any exit the guard also stops the query-load clients and removes their temporary directory.
# The raw files are scanned for secret-like text (SC_LEAK_PATTERNS) BEFORE the final record is
# written: a match records status FAILED with the file:line locations (never the text) and exits
# 72, so SUCCEEDED is never left behind for a run whose results must first be reviewed. For
# query-set, whose raw files hold response bodies, the scan also refuses the experiment API key,
# the API host, any IPv4 CIDR and the addresses of TF_VAR_ingress_allowed_cidrs (when set), in the
# raw files and in run-record.json (sc_qs_leaks). The same scans run before every FAILED record
# (fail_run and the guard's writer record_failed; review-report-38 finding 2): a hit's locations
# are appended to the reason, and the message then says the human decides before committing.
#
# Principal: the Terraform-managed experiment-operator role (infra/terraform/iam.tf
# experiment_operator, output experiment_operator_role_arn; Phase 15 work order 02, G1), assumed
# with MFA through an AWS CLI profile the human sets up. It grants the IAM actions of the reads
# above, including the three of describe-cluster (DescribeCluster, ListInstanceGroups and, since
# work order 99, ListBootstrapActions; not ListInstanceFleets: the pipeline creates instance-group
# clusters only). The CLI-command-to-IAM-action map is recorded in
# scripts/tests/fixtures/experiment-cli-operations.txt, and test-experiment-cli-ops.sh checks that
# the role's policy in iam.tf grants every recorded action.
# Inputs (names only): AWS_PROFILE (that profile), SCHOLARCHAIN_EXPERIMENT_API_KEY and
# SCHOLARCHAIN_API_BASE_URL (query-load and query-set only; the key goes to curl on stdin and is
# never printed), TF_VAR_ingress_allowed_cidrs (optional, query-set: its addresses are refused in
# the raw files; never printed).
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
# The query-set leak scan's ingress-address check (sc_ingress_address_locations); only this library
# reads TF_VAR_ingress_allowed_cidrs (scripts/tests/test-ingress-cidrs.sh).
# shellcheck source=scripts/lib/ingress.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/ingress.sh"

usage() { sc_usage "${BASH_SOURCE[0]}"; }

SC_EXPERIMENT_APPROVAL_MAX_SECONDS=$((72 * 3600))
# The query-load question is built from the committed configuration at run time
# (sc_experiment_query_question: the latest graph.windows entry, as in scripts/smoke-test.sh;
# Phase 15 work order 02, G8). The earlier fixed window 2015-2024 is not in graph.windows.
# Bounds of the A/B job-history read (G5): at most this many files, each at most this many bytes.
SC_JHIST_MAX_FILES=50
SC_JHIST_MAX_BYTES=$((50 * 1024 * 1024))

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
  qs_note=""
  if [[ "$kind" == "query-set" ]]; then
    sc_step "validate question set (offline)"
    sc_experiment_require_questions "$(dirname "$validate_only")/questions.json" \
      "$(jq -r .parameters.questionsSha256 "$validate_only")" "$(jq -r .parameters.questionCount "$validate_only")"
    qs_note="; question set experiments/${id}/questions.json is valid (not checked: committed)"
  fi
  sc_result "PASS manifest experiments/${id}/manifest.json is valid (kind ${kind})${qs_note}; validation only, nothing was run"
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
questions=""
questions_sum=""
if [[ "$kind" == "query-set" ]]; then
  sc_step "gate: committed question set bound to the manifest"
  questions="${SC_REPO_ROOT}/experiments/${id}/questions.json"
  sc_require_tracked_file "$questions" "question set"
  sc_experiment_require_questions "$questions" "$(m .parameters.questionsSha256)" "$(m .parameters.questionCount)"
  questions_sum="$(sc_sha256 "$questions")"
  sc_info "question set experiments/${id}/questions.json: $(m .parameters.questionCount) questions, sha256 ${questions_sum}"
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
api_host=""
if [[ "$kind" == "query-load" || "$kind" == "query-set" ]]; then
  sc_step "gate: ${kind} inputs"
  sc_require_cmd curl
  sc_api_key_ok SCHOLARCHAIN_EXPERIMENT_API_KEY ||
    sc_die 11 "SCHOLARCHAIN_EXPERIMENT_API_KEY must hold a well-formed API key (32-512 b64token characters; value not printed)"
  sc_require_env SCHOLARCHAIN_API_BASE_URL
  base_url="$SCHOLARCHAIN_API_BASE_URL"
  sc_https_base_url "$base_url"
  [[ "$(o '.ecs_services.value["query-api"] // 0')" -gt 0 ]] || sc_die 25 "the deployment runs no query-api task (ecs_services in ${outputs_rel})"
  if [[ "$kind" == "query-set" ]]; then
    api_host="$(sc_qs_api_host "$base_url")" || sc_die 2 "cannot read the host of SCHOLARCHAIN_API_BASE_URL"
    [[ "$(o '.ecs_services.value["explain-api"] // 0')" -gt 0 ]] || sc_die 25 "the deployment runs no explain-api task (ecs_services in ${outputs_rel})"
    if [[ "$(m .parameters.maxEvidenceReadsPerQuery)" -gt 0 ]]; then
      [[ "$(o '.ecs_services.value["evidence-api"] // 0')" -gt 0 ]] || sc_die 25 "the deployment runs no evidence-api task (ecs_services in ${outputs_rel})"
    fi
  fi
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
      printf '    levels %s x %s requests to %s/v1/query (question: %s), a %s-minute scale-in tail, then CloudWatch (%s s) into experiments/%s/raw/%s/\n' \
        "$(m '.parameters.concurrencyLevels | map(tostring) | join(",")')" "$(m .parameters.requestsPerLevel)" "$base_url" \
        "$(sc_experiment_query_question "$config" || echo '<graph.windows unreadable>')" "$(m '.parameters.scaleInTailMinutes // 0')" "$period" "$id" "$run_id" ;;
    query-set)
      printf '    %s questions of experiments/%s/questions.json one at a time to %s/v1/query, each followed by its explain record and at most %s evidence reads at %s/s, %s s pause, then CloudWatch (%s s) into experiments/%s/raw/%s/\n' \
        "$(m .parameters.questionCount)" "$id" "$base_url" "$(m .parameters.maxEvidenceReadsPerQuery)" \
        "$(m .parameters.evidenceReadsPerSecond)" "$(m .parameters.pauseBetweenQuestionsSeconds)" "$period" "$id" "$run_id" ;;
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
# Reads that may fail without failing the run (soft_read): each failure is one entry here and in
# run-record.json (collectionErrors), and its raw file holds {"error": ...}; never silently dropped.
collection_errors='[]'
# Leak scans of a FAILED run (review-report-38 finding 2): a FAILED record is never written without
# the scans of the success path (sc_experiment_raw_leaks, plus sc_qs_raw_leaks for query-set).
# leak_hits holds their locations (never text), leak_scan_done says they already ran.
leak_hits=""
leak_scan_done=false

# write_run_record: run-record.json from the current status and reason, written to a partial file
# and renamed, so a failed write never leaves a truncated record. Returns non-zero on failure.
write_run_record() {
  local files partial="${raw}/.run-record.json.partial"
  # Every raw file except the record and its partial file, with its sha256
  # (sc_experiment_raw_hashes, scripts/lib/experiment.sh).
  files="$(sc_experiment_raw_hashes "$raw")" || return 1
  if ! write_run_record_json "$files" >"$partial"; then
    rm -f -- "$partial"
    return 1
  fi
  mv -f -- "$partial" "${raw}/run-record.json"
}

# failed_leak_scan: before a FAILED record is written, the raw files are scanned as on the success
# path (once); any hit's locations are appended to the reason (sc_experiment_leak_note: locations
# only, and "the human decides before committing"). leak_scan_done is set only after the scan and
# the reason are complete, so a scan interrupted by a signal runs again in the guard's writer
# (review-report-39).
failed_leak_scan() {
  [[ "$leak_scan_done" == "true" ]] && return 0
  leak_hits="$(sc_experiment_failed_leaks "$raw" "$kind" "$api_host")"
  [[ -z "$leak_hits" ]] || reason="${reason}$(sc_experiment_leak_note "$leak_hits")"
  leak_scan_done=true
}

# record_failed <reason>: the run guard's writer (must return, never exit). It scans the raw
# files, writes the FAILED record, scans the record, and hands any hit to the guard
# (SC_RUN_LEAK_HITS), whose final message then says the human decides before committing.
record_failed() {
  status="FAILED"
  reason="$1"
  failed_leak_scan
  write_run_record || return 1
  leak_hits+="$(sc_experiment_record_leaks "${raw}/run-record.json" "$kind" "$api_host")"
  SC_RUN_LEAK_HITS="$leak_hits"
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
    --argjson cerr "$collection_errors" \
    '{schemaVersion:"scholarchain-experiment-run-v1", experimentId:$id, kind:$kind, runId:$run,
      status:$status, reason:(if $status == "SUCCEEDED" then null else $reason end),
      collectionErrors:$cerr,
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
  failed_leak_scan
  write_run_record || sc_warn "run-record.json could not be written"
  leak_hits+="$(sc_experiment_record_leaks "${raw}/run-record.json" "$kind" "$api_host")"
  sc_run_guard_recorded
  if [[ -n "$leak_hits" ]]; then
    sc_die 72 "experiment ${id} run ${run_id} failed: ${reason}; raw results and run-record.json (status FAILED) are in experiments/${id}/raw/${run_id}/; the leak scan found secret-like text or a refused value at ${leak_hits% } (the text is not printed): the human decides how to handle them before anything is committed"
  fi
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
    --argjson a "$(o '.service_autoscaling.value // {}' | jq -c .)" \
    '{manifest:$m, deploymentToggles:$t, serviceDesiredCounts:$s, serviceAutoscaling:$a}'
}

# soft_read <raw file name> <description> <command...>: runs one read-only collection command
# with stdout to experiments/<id>/raw/<run>/<raw file name>. On failure the file holds
# {"error": <description> failed} and the description is added to collectionErrors (the run goes
# on; the gap is visible in run-record.json, never dropped). The command's stderr is not kept:
# it can name the profile or the account.
soft_read() {
  local name="$1" what="$2"
  shift 2
  if sc_experiment_write_through "${raw}/${name}" "$@" 2>/dev/null; then
    return 0
  fi
  jq -n --arg e "${what} failed" '{error:$e}' >"${raw}/${name}"
  collection_errors="$(jq -c --arg f "$name" --arg e "${what} failed" '. + [{file:$f, error:$e}]' <<<"$collection_errors")"
  sc_warn "${what} failed; recorded in collectionErrors (raw file ${name})"
  return 1
}

# emr_read <raw file name> <description> <command...>: one EMR read of the pipeline kinds, with
# stdout to experiments/<id>/raw/<run>/<raw file name>; the failure policy depends on the kind
# (Phase 15 work order 95):
#   pipeline-baseline, pipeline-burst (A, B): fatal (fail_run "<description> failed"): the EMR
#     cluster, its steps and capacity are what these experiments measure;
#   embedding-backlog (C): soft_read (a collectionErrors entry and an {"error": ...} raw file):
#     derive.py's embedding derivation reads no emr-* file, and the CloudWatch export of the
#     embedding queues and task families must not be lost to an EMR read.
emr_read() {
  local name="$1" what="$2"
  shift 2
  if sc_experiment_emr_read_soft "$kind"; then
    soft_read "$name" "$what" "$@"
    return
  fi
  fatal_read "$name" "$what" "$@"
}

# fatal_read <raw file name> <description> <command...>: one read whose failure ends the run.
# stdout goes through sc_experiment_write_through (a partial file renamed into place only on
# success with non-empty output), so a failed read leaves no 0-byte or truncated raw file; the
# FAILED record's reason names the read and says that no raw file was kept (review-report-32
# finding 8). Pass a retry as `sc_retry <attempts> <pause> <read...>` directly: write-through then
# truncates the partial file per attempt (review-report-33 finding 4). Chosen over keeping the partial output: a truncated file cannot be told apart from
# data by its name, while an absent file with a reason in run-record.json is unambiguous, and
# derive.py then reports the file as absent, never as measured zeros.
fatal_read() {
  local name="$1" what="$2"
  shift 2
  sc_experiment_write_through "${raw}/${name}" "$@" ||
    fail_run "${what} failed (no ${name} was kept: the partial output was removed)"
}

# history_read: stepfunctions GetExecutionHistory into execution-history.json. Fatal for A and B
# (fatal_read); soft for C (soft_read; sc_experiment_history_read_soft), so the CloudWatch export,
# whose window comes from DescribeExecution alone, still runs (review-report-32 finding 8). The
# 300 s timeout applies to each attempt (SC_AWS_TIMEOUT is read by sc_aws).
history_read() {
  if sc_experiment_history_read_soft "$kind"; then
    SC_AWS_TIMEOUT=300 soft_read execution-history.json "stepfunctions get-execution-history" \
      sc_retry 3 10 sc_aws stepfunctions get-execution-history --execution-arn "$execution_arn" --max-items 5000 || true
    return 0
  fi
  SC_AWS_TIMEOUT=300 fatal_read execution-history.json "get-execution-history" \
    sc_retry 3 10 sc_aws stepfunctions get-execution-history --execution-arn "$execution_arn" --max-items 5000
}

# jhist_error <message>: one collectionErrors entry for mapreduce-job-events.jsonl, and a warning.
jhist_error() {
  collection_errors="$(jq -c --arg e "$1" '. + [{file:"mapreduce-job-events.jsonl", error:$e}]' <<<"$collection_errors")"
  sc_warn "$1; recorded in collectionErrors"
}

# s3_uri_parts <s3://bucket/key>: prints "<bucket>\t<key>" for an s3:// URI with a plain bucket
# name and a key of safe characters, or fails.
s3_uri_parts() {
  [[ "$1" =~ ^s3://([a-z0-9][a-z0-9.-]{1,61}[a-z0-9])/([A-Za-z0-9=._/-]+)$ ]] || return 1
  printf '%s\t%s\n' "${BASH_REMATCH[1]}" "${BASH_REMATCH[2]}"
}

# s3_get <bucket> <key>: the object to stdout (read-only GetObject, timeout, retried).
s3_get() {
  local tmp rc=0
  tmp="$(mktemp "${work_dir}/obj.XXXXXX")"
  sc_retry 3 10 sc_aws s3api get-object --bucket "$1" --key "$2" "$tmp" >/dev/null || rc=$?
  ((rc == 0)) && cat -- "$tmp"
  rm -f -- "$tmp"
  return "$rc"
}

# collect_job_counters <cluster id>: the A/B counters (Phase 15 work order 02, G5) from sources
# that outlive the transient cluster: the Hadoop driver's pipeline-report.json and the Spark run
# report (run directories from the committed run manifest's stage records), the MapReduce job
# history files in the cluster's EMR log prefix, and EMR ListInstances. Every read is soft_read.
collect_job_counters() {
  local cluster_id="$1" hdir sdir parts bucket key logs_bucket listing k size n=0 parsed=0 over_count=0 events
  sc_run_step "${kind}: EMR instances"
  soft_read emr-instances.json "emr list-instances" sc_retry 3 10 sc_aws emr list-instances --cluster-id "$cluster_id" || true

  sc_run_step "${kind}: Hadoop pipeline report and Spark run report"
  hdir="$(jq -r '[.stages[]? | select(.stage == "hadoop") | .runDirectory][0] // empty' "$pipeline_manifest")"
  sdir="$(jq -r '[.stages[]? | select(.stage == "spark") | .runDirectory][0] // empty' "$pipeline_manifest")"
  if parts="$(s3_uri_parts "${hdir%/}/reports/pipeline-report.json")"; then
    bucket="${parts%%$'\t'*}"; key="${parts#*$'\t'}"
    soft_read hadoop-pipeline-report.json "s3 get-object of the Hadoop pipeline-report.json" s3_get "$bucket" "$key" || true
  else
    soft_read hadoop-pipeline-report.json "the Hadoop run directory from the run manifest" false || true
  fi
  if parts="$(s3_uri_parts "${sdir%/}/reports/spark-run-report.json")"; then
    bucket="${parts%%$'\t'*}"; key="${parts#*$'\t'}"
    soft_read spark-run-report.json "s3 get-object of the Spark run report" s3_get "$bucket" "$key" || true
  else
    soft_read spark-run-report.json "the Spark run directory from the run manifest" false || true
  fi

  sc_run_step "${kind}: MapReduce job history in the EMR logs"
  logs_bucket="$(o '.buckets.value.logs // empty')"
  events="${raw}/mapreduce-job-events.jsonl"
  : >"$events"
  if [[ "$logs_bucket" =~ ^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$ ]] &&
    listing="$(sc_retry 3 10 sc_aws s3api list-objects-v2 --bucket "$logs_bucket" --prefix "logs/emr/${cluster_id}/" \
      --query 'Contents[].[Key,Size]' --output json 2>/dev/null)"; then
    # Every file that is skipped or cannot be read, decompressed or parsed is one collectionErrors
    # entry (review-report-01 finding 5): job-counters.json can then be incomplete, never silently.
    while IFS=$'\t' read -r k size; do
      [[ "$k" =~ \.jhist(\.gz)?$ && "$size" =~ ^[0-9]+$ ]] || continue
      if ((size > SC_JHIST_MAX_BYTES)); then
        jhist_error "job history ${k##*/} is ${size} bytes, above the bound of ${SC_JHIST_MAX_BYTES}; skipped"
        continue
      fi
      if ((n >= SC_JHIST_MAX_FILES)); then
        over_count=$((over_count + 1))
        continue
      fi
      n=$((n + 1))
      local f="${work_dir}/jhist-${n}" fe="${work_dir}/jhist-${n}.events"
      if ! s3_get "$logs_bucket" "$k" >"$f"; then
        jhist_error "s3 get-object of job history ${k##*/} failed"
        continue
      fi
      if [[ "$k" == *.gz ]]; then
        if ! gzip -dc -- "$f" >"${f}.txt" 2>/dev/null; then
          jhist_error "decompression of job history ${k##*/} failed (corrupt or truncated); skipped"
          continue
        fi
      else
        mv -f -- "$f" "${f}.txt"
      fi
      if ! sc_experiment_jhist_events "${f}.txt" >"$fe"; then
        jhist_error "parse of job history ${k##*/} failed; skipped"
        continue
      fi
      if [[ ! -s "$fe" ]]; then
        jhist_error "job history ${k##*/} holds no job-level event (JOB_SUBMITTED, JOB_FINISHED, JOB_FAILED, JOB_KILLED, JOB_ERROR)"
        continue
      fi
      cat -- "$fe" >>"$events"
      parsed=$((parsed + 1))
    done < <(jq -r '(. // [])[] | "\(.[0])\t\(.[1])"' <<<"$listing")
    if ((over_count > 0)); then
      jhist_error "more than ${SC_JHIST_MAX_FILES} job history files; ${over_count} more were skipped"
    fi
  else
    jhist_error "s3 list-objects-v2 of the EMR log prefix failed"
  fi
  # mapreduceJobHistoryFiles counts only the files whose events are in mapreduce-job-events.jsonl.
  run_ids="$(jq -c --argjson n "$parsed" --argjson a "$n" '. + {mapreduceJobHistoryFiles:$n, mapreduceJobHistoryFilesAttempted:$a}' <<<"$run_ids")"
  local hr="${raw}/hadoop-pipeline-report.json" sr="${raw}/spark-run-report.json"
  jq -e 'has("error")' "$hr" >/dev/null 2>&1 && hr=""
  jq -e 'has("error")' "$sr" >/dev/null 2>&1 && sr=""
  soft_read job-counters.json "job counter summary" sc_experiment_job_counters "$events" "$hr" "$sr" || true
}

# The guard first (it writes nothing until activated), then the raw directory, then activation:
# mkdir fails if the directory appeared meanwhile, and the guard never writes into a directory
# this run did not create.
sc_run_guard_install record_failed
mkdir -p "$raw_root"
mkdir "$raw"
sc_run_guard_activate
limits="$(base_limits)"
# Private scratch space for downloads (removed by the run guard on every exit).
work_dir="$(mktemp -d "${TMPDIR:-/tmp}/scholarchain-experiment.XXXXXX")"
chmod 700 "$work_dir"
SC_RUN_TMPDIRS+=("$work_dir")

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
  history_read

  sc_run_step "${kind}: transient EMR cluster"
  exec_name="${execution_arn##*:}"
  prefix="$(o '.ecs_cluster_name.value')"
  prefix="${prefix%-cluster}"
  local cluster_name="${prefix}-pipeline-${exec_name}" cluster_gap=""
  if ! cluster_id="$(sc_retry 3 10 sc_aws emr list-clusters --created-after "$window_start" --created-before "$window_end" \
    --query "Clusters[?Name=='${cluster_name}'].Id | [0]" --output text)"; then
    cluster_gap="emr list-clusters"
  elif [[ ! "$cluster_id" =~ ^j-[A-Z0-9]+$ ]]; then
    cluster_gap="the lookup of an EMR cluster named ${cluster_name} created in the execution window"
  fi
  if [[ -n "$cluster_gap" ]]; then
    # A and B: fatal (their CloudWatch set and job counters need the cluster). C: recorded in
    # collectionErrors and in emr-cluster.json, the other EMR reads are skipped, and the
    # CloudWatch export below (which does not use the cluster) still runs (work order 95).
    sc_experiment_emr_read_soft "$kind" || fail_run "${cluster_gap} failed"
    soft_read emr-cluster.json "${cluster_gap} (EMR reads skipped)" false || true
    limits="$(jq -c '. + {emrInstanceGroups:null, emrManagedScaling:null}' <<<"$limits")"
  else
    emr_read emr-cluster.json "emr describe-cluster" sc_retry 3 10 sc_aws emr describe-cluster --cluster-id "$cluster_id" || true
    emr_read emr-steps.json "emr list-steps" sc_retry 3 10 sc_aws emr list-steps --cluster-id "$cluster_id" || true
    # Instance groups (work order 95): copied from the describe-cluster output, because the
    # installed AWS CLI has no ListInstanceGroups command (sc_experiment_emr_instance_groups,
    # scripts/lib/experiment.sh). No AWS call, so no retry. Soft for every kind: emr-cluster.json
    # keeps the same data in the raw results, so a failure here loses nothing and never discards a
    # run; it is a collectionErrors entry and resourceLimits.emrInstanceGroups is null.
    soft_read emr-instance-groups.json "instance groups from the emr describe-cluster output (emr-cluster.json Cluster.InstanceGroups)" \
      sc_experiment_emr_instance_groups "${raw}/emr-cluster.json" || true
    # Not fatal (Phase 15 work order 02, G1): the experiment-operator role grants it, but a denial
    # (for example under another principal) is recorded in collectionErrors and in the raw file,
    # and the scaling limits are then null in resourceLimits, instead of discarding the run.
    soft_read emr-managed-scaling.json "emr get-managed-scaling-policy" \
      sc_retry 3 10 sc_aws emr get-managed-scaling-policy --cluster-id "$cluster_id" || true
    run_ids="$(jq -c --arg c "$cluster_id" '. + {emrClusterId:$c}' <<<"$run_ids")"
    limits="$(jq -c --slurpfile g "${raw}/emr-instance-groups.json" --slurpfile s "${raw}/emr-managed-scaling.json" \
      '. + {emrInstanceGroups:(if ($g[0] | has("InstanceGroups")) then [$g[0].InstanceGroups[] | {name:.Name, role:.InstanceGroupType, market:.Market, type:.InstanceType, requested:.RequestedInstanceCount, running:.RunningInstanceCount}] else null end),
            emrManagedScaling:($s[0].ManagedScalingPolicy.ComputeLimits // null)}' <<<"$limits")"
  fi

  if [[ "$kind" != "embedding-backlog" ]]; then
    collect_job_counters "$cluster_id"
  fi

  sc_run_step "${kind}: CloudWatch (${period} s) ${window_start} .. ${window_end}"
  if [[ "$kind" == "embedding-backlog" ]]; then
    export_metrics sc_cw_set_embedding "$outputs" "$period" || fail_run "cloudwatch get-metric-data failed"
  else
    export_metrics sc_cw_set_pipeline "$cluster_id" "$outputs" "$period" || fail_run "cloudwatch get-metric-data failed"
  fi
}

# ---------------------------------------------------------------------------------------------
# Kind D: query load through the deployed API.
# ---------------------------------------------------------------------------------------------
# one_request <level> <client> <seq> <body file> <max seconds> <out csv>
one_request() {
  local level="$1" client="$2" seq="$3" body="$4" max="$5" csv="$6" t0 t1 code rc resp qid outcome
  resp="$(mktemp "${work}/resp.XXXXXX")"
  t0="$(date -u +%s%3N)"
  rc=0
  code="$(printf 'Authorization: Bearer %s\n' "$SCHOLARCHAIN_EXPERIMENT_API_KEY" |
    curl -sS -o "$resp" -w '%{http_code}' --connect-timeout 10 --max-time "$max" -X POST \
      -H 'Content-Type: application/json' --data-binary "@${body}" -H @- "${base_url}/v1/query" 2>/dev/null)" || rc=$?
  t1="$(date -u +%s%3N)"
  [[ "$code" =~ ^[0-9]{3}$ ]] || code="000"
  qid="$(jq -r '.queryId // .error.code // empty' "$resp" 2>/dev/null | tr -cd 'A-Za-z0-9_-' || true)"
  # "<abstained>,<code>" (fixed tokens only; sc_experiment_answer_outcome). The body itself is
  # never kept.
  outcome="$(sc_experiment_answer_outcome "$resp")"
  rm -f -- "$resp"
  printf '%s,%s,%s,%s,%s,%s,%s,%s,%s,%s\n' "$level" "$client" "$seq" "$t0" "$t1" "$((t1 - t0))" "$code" "$rc" "$qid" "$outcome" >>"$csv"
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

# bedrock_quotas_json: GetServiceQuota of every code in the outputs' experiment_bedrock_quota_codes
# as one JSON array of {code, name, value, unit, adjustable}; fails when any read fails or a code
# does not match the Service Quotas grammar.
bedrock_quotas_json() {
  local c q all='[]'
  for c in $(o '(.experiment_bedrock_quota_codes.value // [])[]'); do
    [[ "$c" =~ ^L-[0-9A-F]{8}$ ]] || return 1
    q="$(sc_retry 3 10 sc_aws service-quotas get-service-quota --service-code bedrock --quota-code "$c" \
      --query 'Quota.{code:QuotaCode,name:QuotaName,value:Value,unit:Unit,adjustable:Adjustable}' --output json)" || return 1
    all="$(jq -c --argjson q "$q" '. + [$q]' <<<"$all")" || return 1
  done
  jq . <<<"$all"
}

# collect_bedrock_quotas: bedrock-quotas.json and resourceLimits.bedrockQuotas (null on failure;
# the failure is in collectionErrors). Nothing is read when the outputs list no code.
collect_bedrock_quotas() {
  if [[ -z "$(o '(.experiment_bedrock_quota_codes.value // [])[]')" ]]; then
    collection_errors="$(jq -c '. + [{file:"bedrock-quotas.json", error:"the outputs file lists no experiment_bedrock_quota_codes (deployment older than Phase 15 repair 01)"}]' <<<"$collection_errors")"
    return 0
  fi
  if soft_read bedrock-quotas.json "service-quotas get-service-quota" bedrock_quotas_json; then
    limits="$(jq -c --slurpfile q "${raw}/bedrock-quotas.json" '. + {bedrockQuotas:$q[0]}' <<<"$limits")"
  else
    limits="$(jq -c '. + {bedrockQuotas:null}' <<<"$limits")"
  fi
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
  local question
  question="$(sc_experiment_query_question "$config")" || fail_run "cannot build the query-load question from graph.windows of ${config#"$SC_REPO_ROOT"/}"
  run_ids="$(jq -c --arg q "$question" '. + {queryLoadQuestion:$q}' <<<"$run_ids")"
  jq -n --arg q "$question" --argjson t "$timeout_ms" '{question:$q, mode:"SYNC", constraints:{timeoutMs:$t}}' >"$body"
  cp "$body" "${raw}/request-body.json"
  per="$(m .parameters.requestsPerLevel)"
  pause="$(m .parameters.pauseBetweenLevelsSeconds)"
  mapfile -t levels < <(m '.parameters.concurrencyLevels[]')
  # The first nine columns are unchanged; abstained and abstention_code were appended in Phase 15
  # repair 01 (SC_EXPERIMENT_REQUESTS_CSV_HEADER, scripts/lib/experiment.sh).
  echo "$SC_EXPERIMENT_REQUESTS_CSV_HEADER" >"${raw}/requests.csv"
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
  run_ids="$(jq -c --argjson n "$total_sent" --argjson o "$(sc_experiment_request_outcomes "${raw}/requests.csv" || echo null)" \
    '. + {requestsSent:$n, requestOutcomes:$o}' <<<"$run_ids")"
  limits="$(jq -c --argjson t "$timeout_ms" --argjson m "$max" '. + {requestTimeoutMs:$t, clientMaxSeconds:$m}' <<<"$limits")"
  sc_info "${total_sent} requests sent"
  # Scale-in tail (Phase 15 work order 02, G2/G5): keep observing after the last request, within
  # the run deadline, so a target-tracking scale-in lands inside the metric window. No request is
  # sent during the tail.
  local tail_min tail_s tail_end now
  tail_min="$(m '.parameters.scaleInTailMinutes // 0')"
  tail_s=$((tail_min * 60))
  now="$(date -u +%s)"
  if ((now + tail_s + period > deadline)); then
    tail_s=$((deadline - now - period))
    ((tail_s > 0)) || tail_s=0
    sc_warn "scaleInTailMinutes ${tail_min} would pass maxDurationMinutes; the tail is cut to ${tail_s} s"
  fi
  if ((tail_s > 0)); then
    sc_run_step "query-load: scale-in tail of ${tail_s} s (no requests)"
    sleep "$tail_s"
    window_end="$(sc_utc_now)"
  fi
  tail_end="$window_end"
  run_ids="$(jq -c --argjson s "$tail_s" --arg e "$tail_end" '. + {scaleInTailSeconds:$s, observationEnd:$e}' <<<"$run_ids")"
  # Metrics: one period of margin before the first and after the last request (or the tail).
  window_start="$(date -u -d "${window_start} ${period} seconds ago" +%Y-%m-%dT%H:%M:%SZ)"
  window_end="$(date -u -d "${window_end} ${period} seconds" +%Y-%m-%dT%H:%M:%SZ)"
  sc_info "waiting ${period} s so the last metric period is published"
  sleep "$period"
  # Applied Bedrock quotas of the synthesis model (Phase 15 repair 01; codes from the outputs
  # file, granted to the experiment-operator role). Soft: a failure is a collectionErrors entry.
  sc_run_step "query-load: Bedrock quotas"
  collect_bedrock_quotas
  sc_run_step "query-load: CloudWatch (${period} s) ${window_start} .. ${window_end}"
  export_metrics sc_cw_set_services "$outputs" "$period" || fail_run "cloudwatch get-metric-data failed"
}

# ---------------------------------------------------------------------------------------------
# Kind query-set: the committed question set, one question at a time (Phase 15 work order 117).
# The loop, the raw file shapes, the host policy and the failure rule are in
# scripts/lib/experiment.sh (sc_qs_run, sc_qs_failure_reason); this function wires them to the
# run record, then reads the same Bedrock quotas and CloudWatch set as query-load.
# ---------------------------------------------------------------------------------------------
run_query_set() {
  local timeout_ms max_timeout_ms max work summary qs_rc qs_reason n pause cap rate
  timeout_ms="$(sc_yaml_scalar "$config" servicesRuntime.query.defaultTimeoutMs)"
  max_timeout_ms="$(sc_yaml_scalar "$config" servicesRuntime.query.maxTimeoutMs)"
  [[ "$timeout_ms" =~ ^[0-9]+$ && "$max_timeout_ms" =~ ^[0-9]+$ ]] || fail_run "cannot read servicesRuntime.query time limits from ${config#"$SC_REPO_ROOT"/}"
  max=$((max_timeout_ms / 1000 + 15))
  work="$(mktemp -d "${TMPDIR:-/tmp}/scholarchain-query-set.XXXXXX")"
  chmod 700 "$work"
  # Removed by the run guard on every exit (its EXIT trap must not be replaced here).
  SC_RUN_TMPDIRS+=("$work")
  # The committed question set (checked at the gate) is the first raw file; its copy must keep the
  # sha256 the manifest binds.
  cp -- "$questions" "${raw}/questions.json"
  [[ "$(sc_sha256 "${raw}/questions.json")" == "$questions_sum" && "$questions_sum" == "$(m .parameters.questionsSha256)" ]] ||
    fail_run "the copy of the question set does not have the manifest's questionsSha256"
  run_ids="$(jq -c --arg f "experiments/${id}/questions.json" --arg s "$questions_sum" \
    '. + {questionsFile:$f, questionsSha256:$s}' <<<"$run_ids")"
  n="$(m .parameters.questionCount)"
  pause="$(m .parameters.pauseBetweenQuestionsSeconds)"
  cap="$(m .parameters.maxEvidenceReadsPerQuery)"
  rate="$(m .parameters.evidenceReadsPerSecond)"
  limits="$(jq -c --argjson t "$timeout_ms" --argjson m "$max" --argjson r "$SC_QS_READ_MAX_SECONDS" \
    '. + {requestTimeoutMs:$t, clientMaxSeconds:$m, readClientMaxSeconds:$r}' <<<"$limits")"
  sc_run_step "query-set: ${n} questions one at a time (at most ${cap} evidence reads per query at ${rate}/s, ${pause} s pause)"
  summary="${work}/query-set-summary.json"
  qs_rc=0
  sc_qs_run "${raw}/questions.json" "$raw" "$work" "$base_url" "$timeout_ms" "$max" "$pause" "$cap" "$rate" "$deadline" "$summary" || qs_rc=$?
  window_end="$(sc_utc_now)"
  if [[ -s "$summary" ]] && jq -e . "$summary" >/dev/null 2>&1; then
    run_ids="$(jq -c --slurpfile s "$summary" --argjson o "$(sc_experiment_request_outcomes "${raw}/requests.csv" || echo null)" \
      '. + {querySet:$s[0], requestsSent:$s[0].questionsSent, requestOutcomes:$o}' <<<"$run_ids")"
  fi
  qs_reason="$(sc_qs_failure_reason "$qs_rc" "$summary")"
  [[ -z "$qs_reason" ]] || fail_run "$qs_reason"
  sc_info "$(jq -r '"\(.questionsSent) of \(.questionsPlanned) questions sent (\(.queryHttp200) HTTP 200); \(.evidenceReadsRequested) evidence reads"' "$summary")"
  # Metrics: one period of margin before the first and after the last request.
  window_start="$(date -u -d "${window_start} ${period} seconds ago" +%Y-%m-%dT%H:%M:%SZ)"
  window_end="$(date -u -d "${window_end} ${period} seconds" +%Y-%m-%dT%H:%M:%SZ)"
  sc_info "waiting ${period} s so the last metric period is published"
  sleep "$period"
  sc_run_step "query-set: Bedrock quotas"
  collect_bedrock_quotas
  sc_run_step "query-set: CloudWatch (${period} s) ${window_start} .. ${window_end}"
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
  query-set) run_query_set ;;
  failure-recovery) run_failure_recovery ;;
  *) fail_run "internal error: unsupported kind ${kind}" ;;
esac

# The secret scan runs BEFORE the final record (Phase 13 review F3): a match, or a file that
# cannot be scanned, records status FAILED with the locations (never the text) and exits 72, so a
# SUCCEEDED record is never left behind for results that need review first.
sc_run_step "secret scan of the raw results"
# Both scans run before either result is acted on, so the FAILED reason lists every location;
# fail_run then does not scan again (leak_scan_done).
if leaks="$(sc_experiment_raw_leaks "$raw")"; then
  leak_hits+="$leaks"
fi
# query-set keeps response bodies: the API key, the API host, IPv4 CIDRs and the ingress
# addresses are refused too (sc_qs_leaks; the host policy removes the host before writing).
if [[ "$kind" == "query-set" ]] && leaks="$(sc_qs_raw_leaks "$raw" "$api_host")"; then
  leak_hits+="$leaks"
fi
leak_scan_done=true
if [[ -n "$leak_hits" ]]; then
  fail_run "secret-like text, the experiment API key, the API host, an IPv4 CIDR or an ingress address (query-set), or a file that could not be scanned, in the raw results at ${leak_hits% } (the text is not printed); the human decides how to handle them before anything is committed"
fi
status="SUCCEEDED"
reason=""
write_run_record
if [[ -n "$(sc_experiment_record_leaks "${raw}/run-record.json" "$kind" "$api_host")" ]]; then
  fail_run "secret-like text, or for query-set the experiment API key, the API host, an IPv4 CIDR or an ingress address, in run-record.json (the text is not printed); the human decides how to handle it before anything is committed"
fi
sc_run_guard_recorded
printf 'RAW %s\n' "experiments/${id}/raw/${run_id}/"
# The result line names the collection errors (review-report-01 finding 5): a SUCCEEDED run with
# gaps is never reported as a plain PASS.
cerr_n="$(jq 'length' <<<"$collection_errors")"
if ((cerr_n > 0)); then
  sc_warn "${cerr_n} collection error(s); see collectionErrors in experiments/${id}/raw/${run_id}/run-record.json"
fi
sc_result "PASS experiment ${id} (${kind}) run ${run_id} recorded in experiments/${id}/raw/${run_id}/ collectionErrors=${cerr_n} (commit it before the next run)"
