#!/usr/bin/env bash
# Run the bounded ScholarChain pipeline (Hadoop -> entity resolution -> Spark; in the cloud also
# the storage loaders and the embedding stages that follow on Fargate).
# Owner: infra-engineer. Cloud mode operator: deploy-engineer, after human approval of the
# environment and cost bound. Local mode makes no AWS call and needs no approval.
#
# Usage:
#   scripts/run-bounded-pipeline.sh --local [--config FILE] [--env-file FILE] [--attempt N] [--dry-run]
#   scripts/run-bounded-pipeline.sh --env course --approval-record FILE --outputs-file FILE
#                                   [--attempt N] [--adjudicator none|fake]
#                                   [--max-wait-minutes M] [--dry-run]
#   scripts/run-bounded-pipeline.sh --env course --neptune-load-only --approval-record FILE
#                                   --outputs-file FILE [--max-wait-minutes M] [--dry-run]
#
# --neptune-load-only (Phase 15 work order 66, Task A; section "Neptune load-only mode" below):
# reruns ONLY the storage-loader neptune-load of an existing graph run that already holds the
# Neptune graph lock, through the pipeline state machine, with the deployed image and exactly the
# pipeline's neptune-load arguments. No EMR, no other stage, no job jar, no upload.
#
# Configuration (decision D1): one committed file per environment,
# infra/config/scholarchain-config-<env>.yaml. Cloud mode takes no --config: the state machine
# installs the configuration object that Terraform uploaded from that file (its key carries the
# file's sha256), and this script refuses to start unless the file committed at the approved
# commit has exactly the checksum the deployment outputs record (pipeline_config.sha256). The
# approval record binds the outputs file by outputs_sha256, so it also binds the configuration.
#
# --local defaults: --config infra/config/inputs/scholarchain-config-course-samples.yaml (the
#   samples input; the deployed file may be a copy of the 10k or 50k input, whose subset-v2 globs
#   the local raw zone does not hold; infra/terraform/README.md "Course inputs") and --env-file
#   infra/config/local-pipeline.env.example. The Hadoop raw layout is always the committed local
#   raw zone (raw-layout-v1): the script sets SCHOLARCHAIN_HADOOP_INPUT_ROOT to
#   modules/hadoop/local-raw-zone, SCHOLARCHAIN_DBLP_DTD_DIR to its
#   dblp/snapshot_date=<hadoop.snapshots.dblp of the configuration> directory, and
#   SCHOLARCHAIN_HADOOP_OUTPUT_ROOT to the run's output directory; an environment file that sets
#   any of the three is refused. The environment file supplies the remaining placeholders with
#   local dummy values (the core loader resolves the whole document; the local stages read only
#   the hadoop, entityResolution, graph and sparkAnalytics sections).
#
# --local (no AWS calls; not a network sandbox): AWS credentials, profiles and endpoint overrides
#   are removed from the environment, the AWS config and credential files point to /dev/null, the
#   instance metadata service is disabled, and the run is refused if a non-comment line of the
#   configuration or the environment file names any URL scheme other than file:// (s3://, s3a://,
#   s3n://, http://, https://, ...). So no AWS SDK or Hadoop S3 client in the jobs has credentials
#   or a remote location to use. Not covered: sbt itself may download build dependencies from its
#   resolvers, and the job code is reviewed module code, not inspected here.
#   The three stages run through sbt on the local machine (hadoop/runMain in MapReduce local mode,
#   entityResolution/runMain, sparkAnalytics/Test/runMain with --master local[2]); outputs go where
#   target/bounded-pipeline/<stamp>/ points. The loader and embedding stages run only in the cloud.
#   The environment file holds only SCHOLARCHAIN_* names and local values; its name must
#   not start with ".env" (for example local.env.example). It is PARSED, never sourced or
#   executed: each non-comment line must be NAME=value with NAME matching SCHOLARCHAIN_[A-Z0-9_]+
#   (an optional leading "export " is allowed) and value either 'single-quoted literal text',
#   "double-quoted text" without $, backquote or backslash, or bare text of
#   [A-Za-z0-9_./:@%+,=-]. Values are exported literally; any other line is refused.
#
# Cloud mode: one approval record authorizes exactly ONE run, at one commit P, against one
# committed deployment outputs file. Human flow, in this order:
#   1. A deployment is live (scripts/deploy.sh wrote reports/deployments/<D>/outputs.json) and has
#      egress for EMR and the Fargate loader tasks (enable_nat or enable_interface_endpoints).
#   2. Commit the deployment evidence, at least reports/deployments/<D>/outputs.json, together
#      with any earlier pipeline evidence (commit P). The tree is clean at P.
#   3. At P, from the clean tree: `sbt clean packageJobs`. Each job jar must record
#      ScholarChain-Git-Sha: P and ScholarChain-Git-Dirty: false in its manifest (contract in
#      scripts/lib/provenance.sh) and be newer than P's commit time and every tracked build input.
#   4. Write a NEW record, for example docs/agent-runs/phase-NN/pipeline-approval-<run_id>.md,
#      and commit ONLY that file (commit R, a child of P):
#        environment: course
#        region: us-east-1
#        account_id: <12 digits>
#        git_sha: <P, 40 hex>
#        outputs_sha256: <sha256 of reports/deployments/<D>/outputs.json>
#        run_id: <6-40 of [a-z0-9-], new for every run>
#        expires_utc: <YYYY-MM-DDTHH:MM:SSZ, at most 72 hours after commit R>
#        cost_bound_usd: 25
#        approved_by: <name>
#        pipeline_run_approved: true
#        neptune_load: <true|false>
#      neptune_load is the explicit per-run opt-in to the Neptune bulk load (required; anything
#      but exactly true or false is refused). One Neptune cluster holds exactly ONE graph run for
#      ever: the storage loader's lock item (ArtifactRegistry (neptune-graph/<cluster>, CURRENT))
#      makes every other graph run a CONFLICT. So `true` is accepted only when the deployment has
#      enable_neptune and the cluster holds no graph run yet (checked below); every later run uses
#      `false` until a human approves and executes a graph reset (data destruction; no agent runs
#      it). It is passed to the state machine as neptuneLoad; NeptuneLoad runs last, after the
#      metrics, name-index and embedding stages.
#      A NeptuneLoad that fails after the lock is taken (neptune-load exit 5, 6 or 7, or the
#      execution's own timeout during NeptuneLoad) leaves the cluster held by an incomplete graph
#      run. The pipeline cannot resume it: a new run has a new commit P and so a new graph run ID,
#      and the lock gate below refuses a held lock. Recovery is the same human-approved,
#      human-executed graph reset.
#   5. deploy-engineer runs this script at R with --approval-record <that record> and
#      --outputs-file reports/deployments/<D>/outputs.json.
#   6. Before any later run, commit this run's evidence (reports/deployments/pipeline-runs/...);
#      the next run repeats steps 2-5 with a new P, new jars and a new run_id.
# Why a separate record and not the deployment's: the deploy record names commit C, and the
# deployment evidence committed after it (including the outputs file this script trusts for the
# bucket, key, state machine and account) changes the diff from C. Allowing evidence paths in the
# binding diff would let the trusted outputs file change after approval without re-approval; a
# per-run record names the commit P that already contains that evidence and binds its checksum.
# The services image stays C (outputs image_tag, recorded in the run manifest); the run's code
# version is P. The loader and embedding tasks (image C) consume outputs written by P's job jars,
# so P must differ from C only by committed evidence and records: the script refuses when
# `git diff --name-only --no-renames C P` lists any path outside reports/** and docs/agent-runs/**
# (review-report-03 M2, review-report-05 F6), and prints every refused path.
#
# Cloud mode gates (each failure stops before any upload or execution):
#   - clean tree; the record is a committed regular file under docs/agent-runs/, byte-identical
#     to its HEAD blob, with every key above; HEAD equals P or descends from it with a diff limited
#     to the record (any other drift refuses: write and commit a new record);
#   - expires_utc is in the future and at most 72 hours after the record's commit;
#   - run_id is unused: no run manifest under reports/deployments/pipeline-runs/ records it, and
#     no execution named run-<P12>-<run_id> exists (Step Functions STANDARD execution names are
#     unique per state machine for 90 days after the execution closes, so StartExecution itself
#     refuses a second run of the same record);
#   - the outputs file is committed, unmodified, under reports/deployments/, and its sha256
#     equals outputs_sha256; Region, account (record, outputs, caller) agree; egress exists;
#   - infra/config/scholarchain-config-<env>.yaml is committed and its sha256 equals the deployed
#     configuration (outputs pipeline_config.sha256, and the key config/<env>/<sha256>/...);
#   - the deployed commit C (outputs image_tag) exists locally and the C..P diff touches only
#     reports/** and docs/agent-runs/**;
#   - with neptune_load: true, the deployment has enable_neptune, and one consistent DynamoDB
#     GetItem of the lock item (neptune-graph/<cluster>, CURRENT) in the ArtifactRegistry table
#     finds no item; <cluster> is the first DNS label of SCHOLARCHAIN_NEPTUNE_ENDPOINT in the
#     outputs file (the cluster identifier, exactly as storage derives it), and the table is
#     SCHOLARCHAIN_DDB_ARTIFACT_REGISTRY_TABLE. A held lock or a failed read refuses the run;
#   - the three job jars pass the provenance checks (scripts/lib/provenance.sh) for P.
# Then: upload the jars with SHA256SUMS to releases/<P>/ in the artifacts bucket, with explicit
# SSE-KMS under the data key (idempotent: an existing object with the same checksum is kept,
# another checksum is refused), start the execution run-<P12>-<run_id> of the pipeline state
# machine with input {codeVersion, attempt, adjudicator, neptuneLoad} (transient EMR cluster,
# terminated after Spark; then the record-run-manifest task, which records the Spark graph run's
# MANIFEST item in the run ledger, and the metrics, name-index and embedding tasks; then, only
# with neptuneLoad true, the Neptune load), poll it until it ends or --max-wait-minutes passes
# (default 770, above the course state machine timeout, pipeline_timeout_minutes 750), and
# write the run manifest (bounded-pipeline-run-v5: code version, run ID, record, outputs
# checksum, configuration checksum and key, dataset snapshots (hadoop.snapshots of the committed
# configuration), start and record times, per-stage run IDs and run directories (output
# locations) from the stage records, the stage-record and EMR log prefixes, deployed image tag and
# the C..P paths, the Neptune opt-in and lock check, pipeline task definitions, per-jar provenance
# and checksums).
#
# Evidence: reports/deployments/pipeline-runs/<stamp>-<sha12>-<run_id>/run-manifest.json (cloud)
#           or target/bounded-pipeline/<stamp>/run-manifest.json (local,
#           bounded-pipeline-run-v2: configuration and checksum, dataset snapshots, the Hadoop,
#           entity-resolution and Spark run IDs, and their output directories).
# Neptune load-only mode (--neptune-load-only; Phase 15 work order 66, Task A). Purpose: after a
# NeptuneLoad that failed once the lock was taken (p15-10k-06: exit 6, lock held by graph run
# run-cdd1c95b...), rerun that graph run's neptune-load so the loader logs Neptune's stored loader
# errors. The loader resubmits nothing for the same graph run (the lock is Unchanged, every claimed
# load is AlreadySubmitted); it polls the recorded load IDs and logs the errors. One record
# authorizes ONE such run. Human flow:
#   1. A deployment whose image contains the loader diagnostics (outputs image_tag descends from
#      dfeca3d) and whose state machine has the mode (outputs neptune_load_only.supported true,
#      schema neptune-load-only-v1) is live; its evidence is committed (commit P, as above: P may
#      differ from the deployed commit C only under reports/** and docs/agent-runs/**).
#   2. Write a NEW record under docs/agent-runs/ and commit ONLY that file (commit R, a child of P):
#        environment: course
#        region: us-east-1
#        account_id: <12 digits>
#        git_sha: <P, 40 hex>
#        outputs_sha256: <sha256 of reports/deployments/<D>/outputs.json>
#        run_id: <6-40 of [a-z0-9-], new for every run>
#        expires_utc: <YYYY-MM-DDTHH:MM:SSZ, at most 72 hours after commit R>
#        cost_bound_usd: <for example 1>
#        approved_by: <name>
#        neptune_load_only_approved: true
#        graph_run_id: <run-<64 hex>, the graph run that holds the lock>
#        graph_run_manifest: reports/deployments/pipeline-runs/<dir>/run-manifest.json
#        graph_run_manifest_sha256: <sha256 of that committed run manifest>
#      The record must not carry pipeline_run_approved; a pipeline record must not carry
#      neptune_load_only_approved (one record, one kind of run).
#   3. deploy-engineer runs this script at R with --neptune-load-only, the record and the outputs
#      file. No jars are needed (`sbt packageJobs` is not part of this flow).
# Gates (each failure stops before StartExecution): the clean tree, record, commit binding,
# expiry, unused run_id, outputs binding, configuration and C..P gates of cloud mode; egress;
# enable_neptune; the outputs announce the mode for the cluster key of the writer endpoint
# (scripts/lib/neptune-load-only.sh sc_nlo_check_outputs); the deployed commit C descends from the
# diagnostics commit; the graph run manifest is committed under reports/deployments/pipeline-runs/,
# its sha256 equals the record's, and it is a bounded-pipeline-run-v5 cloud run that opted in to
# the Neptune load against this cluster, whose Spark run is graph_run_id with the canonical run
# directory s3://<graph>/graph/spark-graph-analytics/run=<graph_run_id>/; the account; the INVERSE
# lock gate: one consistent GetItem of the lock item finds it held by exactly graph_run_id (a free
# cluster, another holder or a failed read refuses); no execution of that name exists. The state
# machine repeats the lock check itself (NeptuneLoadOnlyLockHeldByRun) before the task starts.
# Then it starts the execution neptune-load-only-<P12>-<run_id> with input
# {"mode":"neptune-load-only","graphRunId":"<graph_run_id>"} and waits (default: the
# NeptuneLoadOnly state timeout plus the RunTask start-retry waits from the outputs, plus 5
# minutes; --max-wait-minutes overrides).
# Result (scripts/lib/neptune-load-only.sh sc_nlo_result): the run is judged by the outcome the
# state machine records, not by exit 6 alone. SUCCEEDED with outcome LOAD_FAILED_ERRORS_REQUESTED
# (neptune-load exit 6: a recorded load failed and the loader requested its stored errors) is the
# EXPECTED diagnostics outcome and ends with RESULT PASS and exit 0; LOAD_COMPLETED (exit 0) also
# passes. Exit 6 does not prove that the details were logged: the detail request itself can fail.
# Any other end (lock not held, another exit code, timeout, start failure) is exit 70; still
# running is 71. Either way the manifest
# reports/deployments/pipeline-runs/<stamp>-<P12>-<run_id>/run-manifest.json
# (neptune-load-only-run-v1) records the execution, the outcome, the task's exit code, ARN, task
# definition and command, and the neptune-load log stream (log group and stream
# pipeline/storage-loader/<task id>). Check that stream for the loader details of each failed load,
# or for a "neptune-load: loader details of <id> unavailable" line.
#
# Exit codes: 0 succeeded (or dry run); 2 usage; 11 input missing; 20 dirty tree; 21 approval;
# 22 account; 24 artifact missing or provenance refused; 40 AWS; 70 run failed; 71 run did not
# finish in time.
set -euo pipefail
IFS=$'\n\t'
SC_NAME="run-bounded-pipeline"
# shellcheck source=scripts/lib/common.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/common.sh"
# shellcheck source=scripts/lib/provenance.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/provenance.sh"
# shellcheck source=scripts/lib/neptune-load-only.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/neptune-load-only.sh"

usage() { sc_usage "${BASH_SOURCE[0]}"; }

# Longest validity of a pipeline approval record, from its commit to expires_utc.
SC_PIPELINE_APPROVAL_MAX_SECONDS=$((72 * 3600))

# load_env_file <file>: parse NAME=value lines (see the usage text) and export them literally.
# Nothing in the file is ever evaluated by the shell.
load_env_file() {
  local file="$1" line n=0 name value
  local blank_re='^[[:space:]]*(#.*)?$'
  local line_re='^(export[[:space:]]+)?(SCHOLARCHAIN_[A-Z0-9_]+)=(.*)$'
  local sq_re="^'([^']*)'$"
  local dq_re='^"([^"$`\\]*)"$'
  local bare_re='^[A-Za-z0-9_./:@%+,=-]*$'
  while IFS= read -r line || [[ -n "$line" ]]; do
    n=$((n + 1))
    line="${line%$'\r'}"
    [[ "$line" =~ $blank_re ]] && continue
    if [[ "$line" =~ $line_re ]]; then
      name="${BASH_REMATCH[2]}"
      value="${BASH_REMATCH[3]}"
    else
      sc_die 2 "environment file line ${n}: not a SCHOLARCHAIN_*=value line"
    fi
    if [[ "$value" =~ $sq_re ]]; then
      value="${BASH_REMATCH[1]}"
    elif [[ "$value" =~ $dq_re ]]; then
      value="${BASH_REMATCH[1]}"
    elif [[ ! "$value" =~ $bare_re ]]; then
      sc_die 2 "environment file line ${n} (${name}): the value must be single-quoted, double-quoted without \$, backquote or backslash, or plain [A-Za-z0-9_./:@%+,=-] text"
    fi
    export "${name}=${value}"
  done <"$file"
}

mode=""
env_name=""
config=""
env_file=""
approval=""
outputs=""
attempt="1"
adjudicator="none"
# Above the state machine's overall timeout in the course environment (pipeline_timeout_minutes =
# 750 in infra/terraform/environments/course.tfvars, the upper end of that variable's own
# validation in infra/terraform/variables.tf; its default is 720; a Standard workflow itself may
# run up to a year), which covers the worst case of 739 minutes with Neptune since Phase 15 work
# order 54 (infra/terraform/README.md "Bounded pipeline stages").
max_wait=770
dry_run=false
load_only=false
max_wait_set=false
attempt_set=false
adjudicator_set=false
while [[ $# -gt 0 ]]; do
  case "$1" in
    --local) mode="local"; shift ;;
    --env) env_name="${2:-}"; mode="${mode:-cloud}"; shift 2 ;;
    --config) config="${2:-}"; shift 2 ;;
    --env-file) env_file="${2:-}"; shift 2 ;;
    --approval-record) approval="${2:-}"; shift 2 ;;
    --outputs-file) outputs="${2:-}"; shift 2 ;;
    --attempt) attempt="${2:-}"; attempt_set=true; shift 2 ;;
    --adjudicator) adjudicator="${2:-}"; adjudicator_set=true; shift 2 ;;
    --max-wait-minutes) max_wait="${2:-}"; max_wait_set=true; shift 2 ;;
    --neptune-load-only) load_only=true; shift ;;
    --dry-run) dry_run=true; shift ;;
    -h | --help) usage; exit 0 ;;
    *) usage >&2; sc_die 2 "unknown argument: $1" ;;
  esac
done

[[ -n "$mode" ]] || { usage >&2; sc_die 2 "choose --local or --env ENV"; }
if $load_only; then
  [[ "$mode" == "cloud" ]] || sc_die 2 "--neptune-load-only is a cloud mode (--env ENV); it has no local form"
  if $attempt_set || $adjudicator_set; then
    sc_die 2 "--neptune-load-only takes no --attempt or --adjudicator (it runs no EMR stage)"
  fi
fi
[[ "$attempt" =~ ^[1-9][0-9]{0,2}$ ]] || sc_die 2 "--attempt must be an integer >= 1"
[[ "$adjudicator" == "none" || "$adjudicator" == "fake" ]] || sc_die 2 "--adjudicator must be none or fake"
[[ "$max_wait" =~ ^[1-9][0-9]{0,3}$ ]] || sc_die 2 "--max-wait-minutes must be a positive integer"
git_sha="$(sc_git_sha)"

# config_dblp_snapshot <config>: hadoop.snapshots.dblp of a scholarchain-config-v1 file (the
# two-space-indented `snapshots:` mapping directly under the top-level `hadoop:` key).
config_dblp_snapshot() {
  awk '
    /^[^[:space:]#]/ { in_hadoop = ($0 ~ /^hadoop:[[:space:]]*$/); in_snap = 0; next }
    in_hadoop && /^  [^[:space:]#]/ { in_snap = ($0 ~ /^  snapshots:[[:space:]]*$/); next }
    in_hadoop && in_snap && /^    dblp:/ {
      v = $0; sub(/^    dblp:[[:space:]]*/, "", v); gsub(/"/, "", v); sub(/[[:space:]]*$/, "", v); print v; exit
    }' "$1"
}

# --------------------------------------------------------------------------------------------
# Local mode
# --------------------------------------------------------------------------------------------
if [[ "$mode" == "local" ]]; then
  [[ -z "$env_name" && -z "$approval" ]] || sc_die 2 "--local takes no --env or --approval-record"
  config="${config:-${SC_REPO_ROOT}/infra/config/inputs/scholarchain-config-course-samples.yaml}"
  env_file="${env_file:-${SC_REPO_ROOT}/infra/config/local-pipeline.env.example}"
  [[ -f "$config" ]] || sc_die 11 "configuration file not found: ${config}"
  config="$(cd "$(dirname "$config")" && pwd)/$(basename "$config")"
  [[ -f "$env_file" ]] || sc_die 11 "environment file not found: ${env_file}"
  case "$(basename "$env_file")" in .env*) sc_die 2 "refusing an environment file whose name starts with .env (use for example local.env.example)" ;; esac

  sc_step "local: remove AWS access and refuse remote locations"
  unset AWS_PROFILE AWS_DEFAULT_PROFILE AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY AWS_SESSION_TOKEN \
    AWS_REGION AWS_DEFAULT_REGION AWS_ENDPOINT_URL AWS_ENDPOINT_URL_S3 AWS_ENDPOINT_URL_STS \
    AWS_CONTAINER_CREDENTIALS_RELATIVE_URI AWS_CONTAINER_CREDENTIALS_FULL_URI AWS_WEB_IDENTITY_TOKEN_FILE AWS_ROLE_ARN
  export AWS_EC2_METADATA_DISABLED=true AWS_CONFIG_FILE=/dev/null AWS_SHARED_CREDENTIALS_FILE=/dev/null
  sc_refuse_remote_urls "$config" "$env_file"
  grep -Eq '^(export[[:space:]]+)?SCHOLARCHAIN_[A-Z0-9_]*=' "$env_file" || sc_die 11 "the environment file holds no SCHOLARCHAIN_*=value lines"
  if grep -Eq '^(export[[:space:]]+)?SCHOLARCHAIN_(HADOOP_INPUT_ROOT|HADOOP_OUTPUT_ROOT|DBLP_DTD_DIR)=' "$env_file"; then
    sc_die 2 "the environment file sets SCHOLARCHAIN_HADOOP_INPUT_ROOT, SCHOLARCHAIN_HADOOP_OUTPUT_ROOT or SCHOLARCHAIN_DBLP_DTD_DIR; local mode sets them (local raw zone and run output)"
  fi
  load_env_file "$env_file"

  sc_step "local: raw layout from modules/hadoop/local-raw-zone (raw-layout-v1)"
  raw_zone="${SC_REPO_ROOT}/modules/hadoop/local-raw-zone"
  dblp_snapshot="$(config_dblp_snapshot "$config")"
  [[ "$dblp_snapshot" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]] || sc_die 11 "cannot read hadoop.snapshots.dblp (YYYY-MM-DD) from ${config}"
  [[ -d "${raw_zone}/dblp/snapshot_date=${dblp_snapshot}" ]] ||
    sc_die 11 "the local raw zone has no dblp/snapshot_date=${dblp_snapshot}/ (hadoop.snapshots.dblp of ${config##*/})"
  out="${SC_REPO_ROOT}/target/bounded-pipeline/$(sc_utc_stamp)"
  export SCHOLARCHAIN_HADOOP_INPUT_ROOT="$raw_zone"
  export SCHOLARCHAIN_DBLP_DTD_DIR="${raw_zone}/dblp/snapshot_date=${dblp_snapshot}"
  export SCHOLARCHAIN_HADOOP_OUTPUT_ROOT="${out}/hadoop"
  sc_info "input root ${raw_zone#"$SC_REPO_ROOT"/}; DTD directory dblp/snapshot_date=${dblp_snapshot}; output ${out#"$SC_REPO_ROOT"/}"

  hadoop_cmd="hadoop/runMain scholarchain.hadoop.pipeline.PipelineDriver -D mapreduce.framework.name=local -D fs.defaultFS=file:/// --config ${config} --code-version ${git_sha} --attempt ${attempt}"
  if $dry_run; then
    sc_step "local dry run: commands that would run"
    printf '    sbt -batch "%s"\n' "$hadoop_cmd"
    printf '    sbt -batch "entityResolution/runMain scholarchain.er.pipeline.ResolveCli --export <hadoop runDir> --config %s --out %s/er --code-version %s --attempt %s --adjudicator %s"\n' "$config" "$out" "$git_sha" "$attempt" "$adjudicator"
    printf '    sbt -batch "sparkAnalytics/Test/runMain scholarchain.spark.cli.GraphAnalyticsJob --config %s --hadoop-run <hadoop runDir> --er-run <er run> --out %s/spark --code-version %s --attempt %s --master local[2]"\n' "$config" "$out" "$git_sha" "$attempt"
    sc_result "PASS local dry run; nothing executed"
    exit 0
  fi
  sc_require_cmd sbt
  mkdir -p "$out"

  sc_step "local: hadoop"
  (cd "$SC_REPO_ROOT" && sbt -batch "$hadoop_cmd") | tee "$out/hadoop.out" || sc_die 70 "hadoop stage failed"
  hadoop_run="$(sed -n 's/^runDir=//p' "$out/hadoop.out" | tail -n 1)"
  [[ -n "$hadoop_run" ]] || sc_die 70 "hadoop stage printed no runDir"

  sc_step "local: entity resolution"
  (cd "$SC_REPO_ROOT" && sbt -batch "entityResolution/runMain scholarchain.er.pipeline.ResolveCli --export ${hadoop_run#file:} --config ${config} --out ${out}/er --code-version ${git_sha} --attempt ${attempt} --adjudicator ${adjudicator}") |
    tee "$out/er.out" || sc_die 70 "entity-resolution stage failed"
  mapfile -t er_runs < <(find "$out/er" -mindepth 1 -maxdepth 1 -type d -name 'run=*')
  [[ ${#er_runs[@]} -eq 1 ]] || sc_die 70 "expected one entity-resolution run directory, found ${#er_runs[@]}"

  sc_step "local: spark"
  (cd "$SC_REPO_ROOT" && sbt -batch "sparkAnalytics/Test/runMain scholarchain.spark.cli.GraphAnalyticsJob --config ${config} --hadoop-run ${hadoop_run} --er-run ${er_runs[0]} --out ${out}/spark --code-version ${git_sha} --attempt ${attempt} --master local[2]") |
    tee "$out/spark.out" || sc_die 70 "spark stage failed"

  # Run IDs as the stages print or name them: Hadoop prints runId=, the entity-resolution run
  # directory is run=<id>, and the Spark job prints "graph analytics run <runId> -> <directory>".
  hadoop_run_id="$(sed -n 's/^runId=//p' "$out/hadoop.out" | tail -n 1)"
  er_run_id="$(basename "${er_runs[0]}")"
  er_run_id="${er_run_id#run=}"
  spark_line="$(grep -Eo 'graph analytics run [^ ]+ -> .*$' "$out/spark.out" | tail -n 1 || true)"
  spark_run_id="$(sed -n 's/^graph analytics run \([^ ]*\) -> .*$/\1/p' <<<"$spark_line")"
  spark_run_dir="$(sed -n 's/^graph analytics run [^ ]* -> \(.*\)$/\1/p' <<<"$spark_line")"
  jq -n --arg sha "$git_sha" --arg cfg "$config" --arg cfg_sha "$(sc_sha256 "$config")" --arg h "$hadoop_run" \
    --arg er "${er_runs[0]}" --arg out "$out" --arg at "$(sc_utc_now)" --argjson attempt "$attempt" \
    --arg raw "${raw_zone#"$SC_REPO_ROOT"/}" --arg dblp "$dblp_snapshot" \
    --argjson snapshots "$(sc_config_snapshots_json "$config")" \
    --arg h_id "$hadoop_run_id" --arg er_id "$er_run_id" --arg s_id "$spark_run_id" --arg s_dir "$spark_run_dir" \
    --argjson dirty "$(sc_tree_dirty && echo true || echo false)" \
    '{schemaVersion:"bounded-pipeline-run-v2", mode:"local", codeVersion:$sha, treeDirty:$dirty, attempt:$attempt,
      config:$cfg, configSha256:$cfg_sha, rawZone:$raw, dblpSnapshot:$dblp, datasetSnapshots:$snapshots,
      runIds:{hadoop:$h_id, entityResolution:$er_id, spark:$s_id},
      outputLocations:{root:$out, hadoop:$h, entityResolution:$er, spark:$s_dir},
      hadoopRun:$h, entityResolutionRun:$er, output:$out, finishedAt:$at}' \
    >"$out/run-manifest.json"
  sc_result "PASS local bounded run; manifest ${out#"$SC_REPO_ROOT"/}/run-manifest.json"
  exit 0
fi

# --------------------------------------------------------------------------------------------
# Cloud mode
# --------------------------------------------------------------------------------------------
sc_validate_env_name "$env_name"
[[ -z "$config" && -z "$env_file" ]] ||
  sc_die 2 "cloud mode takes no --config or --env-file: it runs with the deployed configuration (infra/config/scholarchain-config-${env_name}.yaml, uploaded by Terraform)"
[[ -n "$approval" ]] || sc_die 11 "--approval-record is required in cloud mode"
[[ -n "$outputs" ]] || sc_die 11 "--outputs-file (reports/deployments/<id>/outputs.json, committed) is required"
sc_require_cmd aws jq git sha256sum timeout unzip stat
runs_root="${SC_REPO_ROOT}/reports/deployments/pipeline-runs"

sc_step "gate: clean source tree"
sc_require_clean_tree

sc_step "gate: approval record and commit binding"
sc_require_tracked_file "$approval"
record_keys=(environment region account_id git_sha outputs_sha256 run_id expires_utc cost_bound_usd approved_by)
if $load_only; then
  record_keys+=(neptune_load_only_approved graph_run_id graph_run_manifest graph_run_manifest_sha256)
else
  record_keys+=(pipeline_run_approved neptune_load)
fi
for key in "${record_keys[@]}"; do
  [[ -n "$(sc_record_field "$approval" "$key")" ]] || sc_die 21 "approval record lacks '${key}:'"
done
graph_run_id=""
graph_run_manifest_rel=""
if $load_only; then
  # One record, one kind of run (work order 66): a load-only record never approves a pipeline run.
  [[ "$(sc_record_field "$approval" neptune_load_only_approved)" == "true" ]] ||
    sc_die 21 "approval record does not approve a Neptune load-only run (neptune_load_only_approved is not true)"
  [[ -z "$(sc_record_field "$approval" pipeline_run_approved)" ]] ||
    sc_die 21 "a Neptune load-only record must not carry pipeline_run_approved (one record, one kind of run)"
  graph_run_id="$(sc_record_field "$approval" graph_run_id)"
  sc_nlo_graph_run_id_ok "$graph_run_id" || sc_die 21 "approval record graph_run_id must be run-<64 lowercase hex> (found '${graph_run_id}')"
  graph_run_manifest_rel="$(sc_record_field "$approval" graph_run_manifest)"
  sc_nlo_manifest_relpath_ok "$graph_run_manifest_rel" ||
    sc_die 21 "approval record graph_run_manifest must be reports/deployments/pipeline-runs/<dir>/run-manifest.json (found '${graph_run_manifest_rel}')"
  [[ "$(sc_record_field "$approval" graph_run_manifest_sha256)" =~ ^[0-9a-f]{64}$ ]] ||
    sc_die 21 "approval record graph_run_manifest_sha256 must be 64 lowercase hex"
  # Not used in this mode; the pipeline-only Neptune opt-in block below is skipped.
  neptune_load="false"
else
  [[ "$(sc_record_field "$approval" pipeline_run_approved)" == "true" ]] || sc_die 21 "approval record does not approve a pipeline run"
  [[ -z "$(sc_record_field "$approval" neptune_load_only_approved)" ]] ||
    sc_die 21 "a pipeline record must not carry neptune_load_only_approved (one record, one kind of run; use --neptune-load-only)"
  # The explicit Neptune opt-in: exactly `true` or `false`, nothing else (fail closed).
  neptune_load="$(sc_record_field "$approval" neptune_load)"
  [[ "$neptune_load" == "true" || "$neptune_load" == "false" ]] ||
    sc_die 21 "approval record neptune_load must be exactly true or false (found '${neptune_load}')"
fi
[[ "$(sc_record_field "$approval" environment)" == "$env_name" ]] || sc_die 21 "approval record environment differs"
run_id="$(sc_record_field "$approval" run_id)"
[[ "$run_id" =~ ^[a-z0-9][a-z0-9-]{5,39}$ ]] || sc_die 21 "approval record run_id must be 6-40 characters of [a-z0-9-], starting with a letter or digit"
expires_utc="$(sc_record_field "$approval" expires_utc)"
sc_require_record_window "$approval" "$expires_utc" "$SC_PIPELINE_APPROVAL_MAX_SECONDS"
# The run's code version is the approved commit P (the record's git_sha), not HEAD (HEAD may be
# P plus the record only).
git_sha="$(sc_record_field "$approval" git_sha)"
sc_require_approved_commit "$git_sha" "$approval"
sc_info "run ${run_id} approved by $(sc_record_field "$approval" approved_by) until ${expires_utc}; cost bound USD $(sc_record_field "$approval" cost_bound_usd)"

sc_step "gate: committed deployment outputs bound to the record"
sc_require_tracked_file "$outputs" "outputs file"
outputs_rel="$(sc_repo_relpath "$outputs")"
[[ "$outputs_rel" == reports/deployments/* ]] || sc_die 21 "the outputs file must be committed deployment evidence under reports/deployments/ (found ${outputs_rel})"
outputs_sum="$(sc_sha256 "$outputs")"
[[ "$outputs_sum" == "$(sc_record_field "$approval" outputs_sha256)" ]] ||
  sc_die 21 "sha256 of ${outputs_rel} (${outputs_sum}) differs from the record's outputs_sha256"
o() { jq -r "$1" "$outputs"; }
[[ "$(sc_record_field "$approval" region)" == "$(o .region.value)" ]] || sc_die 21 "approval record Region differs from the deployment"
export AWS_REGION
AWS_REGION="$(o .region.value)"

sc_step "gate: run_id ${run_id} not used by an earlier run manifest"
sc_require_run_id_unused "$run_id" "$runs_root"

sc_step "gate: deployed configuration equals the committed infra/config/scholarchain-config-${env_name}.yaml"
# The state machine installs the Terraform-managed object; the committed file at P must be the one
# that object was made from, so the record (which binds the outputs file) also binds the
# configuration, and the run manifest names it by checksum.
config="${SC_REPO_ROOT}/infra/config/scholarchain-config-${env_name}.yaml"
sc_require_tracked_file "$config" "deployment configuration"
config_sum="$(sc_sha256 "$config")"
deployed_config_sum="$(o '.pipeline_config.value.sha256 // empty')"
config_key="$(o '.pipeline_config.value.key // empty')"
[[ "$deployed_config_sum" =~ ^[0-9a-f]{64}$ ]] || sc_die 11 "the outputs file has no pipeline_config.sha256 (apply the current Terraform first)"
[[ "$config_sum" == "$deployed_config_sum" ]] ||
  sc_die 21 "the committed configuration (sha256 ${config_sum}) differs from the deployed one (${deployed_config_sum}); deploy the configuration through a reviewed plan first"
[[ "$config_key" == "config/${env_name}/${config_sum}/scholarchain-config.yaml" ]] ||
  sc_die 21 "the deployed configuration key ${config_key:-<none>} does not carry the configuration checksum"

deployed_commit="$(o '.image_tag.value // empty')"
sc_step "gate: P ${git_sha} differs from the deployed commit C ${deployed_commit:-<none>} only in reports/** and docs/agent-runs/**"
# The loader and embedding tasks run image C and consume outputs that P's job jars write, so any
# code, build, schema, configuration, Terraform or script change between C and P could break a
# stage after the EMR spend. --no-renames reports a rename as a deletion plus an addition, so a
# file moved out of the code into reports/ is still refused by its old path.
[[ "$deployed_commit" =~ ^[0-9a-f]{40}$ ]] || sc_die 11 "the outputs file has no 40-hex image_tag (the deployed commit C)"
git -C "$SC_REPO_ROOT" cat-file -e "${deployed_commit}^{commit}" 2>/dev/null ||
  sc_die 11 "the deployed commit C ${deployed_commit} is not in this repository (fetch it first)"
# A process substitution hides git's exit status, so the diff is run once to check that it works.
git -C "$SC_REPO_ROOT" diff --name-only --no-renames -z "$deployed_commit" "$git_sha" -- >/dev/null ||
  sc_die 21 "git diff ${deployed_commit}..${git_sha} failed"
c_to_p_paths=()
refused_paths=()
while IFS= read -r -d '' path; do
  c_to_p_paths+=("$path")
  case "$path" in
    reports/* | docs/agent-runs/*) ;;
    *) refused_paths+=("$path") ;;
  esac
done < <(git -C "$SC_REPO_ROOT" diff --name-only --no-renames -z "$deployed_commit" "$git_sha" --)
if ((${#refused_paths[@]} > 0)); then
  printf '    refused path: %s\n' "${refused_paths[@]}" >&2
  sc_die 21 "P ${git_sha} differs from the deployed commit C ${deployed_commit} outside reports/** and docs/agent-runs/** (${#refused_paths[@]} path(s) above); deploy P through a reviewed plan first"
fi
sc_info "C..P changes ${#c_to_p_paths[@]} path(s), all under reports/ or docs/agent-runs/"

sc_step "gate: egress for the transient EMR cluster and the loader tasks"
# EMR nodes and the Fargate loader tasks in the private app subnets reach the EMR, ECR, SQS,
# Bedrock and S3 Vectors APIs only through the NAT gateway or the interface endpoints; with
# neither, cluster creation fails after billing starts.
[[ "$(o '.toggles.value.nat')" == "true" || "$(o '.toggles.value.interface_endpoints')" == "true" ]] ||
  sc_die 21 "the deployment has neither enable_nat nor enable_interface_endpoints; apply a reviewed plan that enables one before a cloud run"

if $load_only; then
  sc_step "gate: the deployment has Neptune (load-only mode)"
else
  sc_step "gate: Neptune opt-in (neptune_load: ${neptune_load}) agrees with the deployment"
fi
lock_table=""
cluster_key=""
lock_artifact=""
if $load_only || [[ "$neptune_load" == "true" ]]; then
  if [[ "$(o '.toggles.value.neptune')" != "true" ]]; then
    if $load_only; then
      sc_die 21 "the Neptune load-only mode needs a deployment with enable_neptune = true"
    fi
    sc_die 21 "the record opts in to the Neptune load (neptune_load: true) but the deployment has enable_neptune = false; write a record with neptune_load: false"
  fi
  # The lock key exactly as storage derives it (LoaderCommands.scala NeptuneLoadCommand.clusterKey:
  # trim, lower-case, the text before the first '.', [a-z0-9][a-z0-9-]{0,62}) from the endpoint
  # the loader tasks receive (pipeline environment SCHOLARCHAIN_NEPTUNE_ENDPOINT, equal to the
  # runtime value in the outputs file), and the table they write
  # (SCHOLARCHAIN_DDB_ARTIFACT_REGISTRY_TABLE). Each value is cross-checked against a second output.
  neptune_endpoint="$(o '.runtime_environment.value.SCHOLARCHAIN_NEPTUNE_ENDPOINT // empty')"
  [[ -n "$neptune_endpoint" && "$neptune_endpoint" == "$(o '.neptune_endpoints.value.writer // empty')" ]] ||
    sc_die 11 "the outputs file has no consistent Neptune writer endpoint (runtime_environment and neptune_endpoints differ or are empty)"
  cluster_key="${neptune_endpoint#"${neptune_endpoint%%[![:space:]]*}"}"
  cluster_key="${cluster_key%"${cluster_key##*[![:space:]]}"}"
  cluster_key="${cluster_key,,}"
  cluster_key="${cluster_key%%.*}"
  [[ "$cluster_key" =~ ^[a-z0-9][a-z0-9-]{0,62}$ ]] ||
    sc_die 11 "the Neptune writer endpoint does not start with a cluster identifier label"
  lock_table="$(o '.runtime_environment.value.SCHOLARCHAIN_DDB_ARTIFACT_REGISTRY_TABLE // empty')"
  [[ -n "$lock_table" && "$lock_table" == "$(o '.dynamodb_tables.value["artifact-registry"] // empty')" ]] ||
    sc_die 11 "the outputs file has no consistent ArtifactRegistry table name"
  lock_artifact="neptune-graph/${cluster_key}"
fi

graph_run_dir=""
graph_run_manifest_sum=""
source_run_json="{}"
if $load_only; then
  sc_step "gate: the deployed state machine has the Neptune load-only mode for cluster ${cluster_key} (outputs neptune_load_only)"
  sc_nlo_check_outputs "$outputs" "$cluster_key"

  sc_step "gate: the deployed image ${deployed_commit:0:12} contains the loader-error diagnostics (${SC_NLO_DIAGNOSTICS_COMMIT:0:12})"
  # An older image would end with exit 6 again without logging Neptune's stored errors.
  git -C "$SC_REPO_ROOT" cat-file -e "${SC_NLO_DIAGNOSTICS_COMMIT}^{commit}" 2>/dev/null ||
    sc_die 11 "the diagnostics commit ${SC_NLO_DIAGNOSTICS_COMMIT} is not in this repository"
  git -C "$SC_REPO_ROOT" merge-base --is-ancestor "$SC_NLO_DIAGNOSTICS_COMMIT" "$deployed_commit" ||
    sc_die 21 "the deployed commit ${deployed_commit} does not contain the loader-error diagnostics commit ${SC_NLO_DIAGNOSTICS_COMMIT}; deploy a later commit through a reviewed plan first"

  sc_step "gate: committed run manifest of graph run ${graph_run_id}"
  sc_require_tracked_file "${SC_REPO_ROOT}/${graph_run_manifest_rel}" "graph run manifest"
  [[ "$(sc_repo_relpath "${SC_REPO_ROOT}/${graph_run_manifest_rel}")" == "$graph_run_manifest_rel" ]] ||
    sc_die 21 "the graph run manifest resolves to another path than ${graph_run_manifest_rel}"
  graph_run_manifest_sum="$(sc_sha256 "${SC_REPO_ROOT}/${graph_run_manifest_rel}")"
  [[ "$graph_run_manifest_sum" == "$(sc_record_field "$approval" graph_run_manifest_sha256)" ]] ||
    sc_die 21 "sha256 of ${graph_run_manifest_rel} (${graph_run_manifest_sum}) differs from the record's graph_run_manifest_sha256"
  graph_bucket="$(o '.buckets.value.graph // empty')"
  [[ "$graph_bucket" == "$(o '.runtime_environment.value.SCHOLARCHAIN_GRAPH_BUCKET // empty')" && -n "$graph_bucket" ]] ||
    sc_die 11 "the outputs file has no consistent graph bucket (buckets.graph and SCHOLARCHAIN_GRAPH_BUCKET differ or are empty)"
  source_run_json="$(sc_nlo_check_source_manifest "${SC_REPO_ROOT}/${graph_run_manifest_rel}" "$graph_run_id" "$graph_bucket" "$cluster_key")"
  graph_run_dir="$(sc_nlo_run_dir "$graph_bucket" "$graph_run_id")"
  sc_info "graph run ${graph_run_id} from pipeline run $(jq -r .runId <<<"$source_run_json") (status $(jq -r .status <<<"$source_run_json")); run directory ${graph_run_dir}"
fi

sc_step "gate: account"
caller="$(sc_caller_account)" || sc_die 40 "sts get-caller-identity failed"
[[ "$caller" == "$(sc_record_field "$approval" account_id)" && "$caller" == "$(o .account_id.value)" ]] ||
  sc_die 22 "credentials, approval record and deployment do not name the same account"

if $load_only; then
  # ------------------------------------------------------------------------------------------
  # Neptune load-only mode (header "Neptune load-only mode"; scripts/lib/neptune-load-only.sh)
  # ------------------------------------------------------------------------------------------
  sc_step "gate: inverse lock: Neptune cluster ${cluster_key} is held by exactly graph run ${graph_run_id} (ArtifactRegistry ${lock_artifact} CURRENT)"
  # The same consistent, read-only and idempotent GetItem as the pipeline's pre-run check; here the
  # item must exist and name exactly this graph run. A failed read refuses (fail closed).
  lock_key="$(jq -nc --arg a "$lock_artifact" '{artifactName:{S:$a}, version:{S:"CURRENT"}}')"
  lock_item="$(sc_retry 3 10 sc_aws dynamodb get-item --table-name "$lock_table" --key "$lock_key" --consistent-read)" ||
    sc_die 40 "dynamodb get-item of the Neptune graph lock failed; refusing the load-only run"
  [[ -n "$lock_item" ]] || lock_item='{}'
  lock_verdict="$(sc_nlo_lock_verdict "$lock_item" "$graph_run_id")"
  case "$lock_verdict" in
    held) sc_info "the lock is held by ${graph_run_id}: its neptune-load may be rerun (it resubmits nothing it already claimed)" ;;
    free) sc_die 21 "Neptune cluster ${cluster_key} holds no graph run (no lock item): there is no held load to diagnose, and the load-only mode never loads a graph run into a free cluster" ;;
    other:*) sc_die 21 "Neptune cluster ${cluster_key} is held by graph run ${lock_verdict#other:}, not ${graph_run_id}; refusing" ;;
    *) sc_die 40 "dynamodb get-item returned no readable lock item; refusing the load-only run" ;;
  esac

  state_machine="$(o .pipeline_state_machine_arn.value)"
  [[ "$state_machine" == arn:*:states:*:stateMachine:* ]] || sc_die 11 "the outputs file has no pipeline_state_machine_arn"
  execution="$(sc_nlo_execution_name "$git_sha" "$run_id")"
  expected_execution_arn="${state_machine/:stateMachine:/:execution:}:${execution}"

  sc_step "gate: no execution named ${execution} exists"
  if describe_err="$(sc_aws stepfunctions describe-execution --execution-arn "$expected_execution_arn" --query status --output text 2>&1 >/dev/null)"; then
    sc_die 21 "execution ${execution} already exists: run_id ${run_id} was used; one approval record authorizes one run"
  fi
  [[ "$describe_err" == *ExecutionDoesNotExist* ]] || {
    printf '%s\n' "$describe_err" >&2
    sc_die 40 "describe-execution ${execution} failed for a reason other than ExecutionDoesNotExist"
  }

  nlo_timeout="$(o '.neptune_load_only.value.state_timeout_seconds')"
  nlo_retry="$(o '.neptune_load_only.value.start_retry_wait_seconds')"
  if ! $max_wait_set; then
    max_wait="$(sc_nlo_default_wait_minutes "$nlo_timeout" "$nlo_retry")" ||
      sc_die 11 "cannot derive the default wait from neptune_load_only (state_timeout_seconds ${nlo_timeout}, start_retry_wait_seconds ${nlo_retry})"
  fi
  log_group="$(o '.neptune_load_only.value.log_group')"
  log_stream_prefix="$(o '.neptune_load_only.value.log_stream_prefix')"
  input="$(sc_nlo_input_json "$graph_run_id")"

  if $dry_run; then
    sc_step "cloud dry run (load-only): actions that would run"
    printf '    start execution %s of %s with input %s\n' "$execution" "$state_machine" "$input"
    printf '    (the state machine reads the lock again, then runs only storage-loader neptune-load for %s with the run directory %s; no EMR cluster, no other stage, nothing uploaded)\n' "$graph_run_id" "$graph_run_dir"
    printf '    wait at most %s minutes; neptune-load log: group %s, stream %s<task id>\n' "$max_wait" "$log_group" "$log_stream_prefix"
    sc_result "PASS cloud dry run (load-only); nothing started (the record stays unused)"
    exit 0
  fi

  sc_step "start the load-only execution ${execution}"
  started_at="$(sc_utc_now)"
  # Not retried: a second StartExecution with this name fails with ExecutionAlreadyExists.
  execution_arn="$(sc_aws stepfunctions start-execution --state-machine-arn "$state_machine" --name "$execution" \
    --input "$input" --query executionArn --output text)" || sc_die 40 "start-execution failed (ExecutionAlreadyExists means run_id ${run_id} was used)"
  sc_info "execution ${execution_arn}"

  sc_step "wait for the load-only execution (at most ${max_wait} minutes; the NeptuneLoadOnly state has its own timeout of ${nlo_timeout} s)"
  deadline=$(($(date +%s) + max_wait * 60))
  status="RUNNING"
  while [[ "$status" == "RUNNING" ]]; do
    if (($(date +%s) > deadline)); then
      break
    fi
    sleep 30
    status="$(sc_retry 3 10 sc_aws stepfunctions describe-execution --execution-arn "$execution_arn" --query status --output text)" ||
      sc_die 40 "describe-execution failed"
    sc_info "status ${status}"
  done

  sc_step "read the load-only outcome (execution output; the state machine records it at \$.loadOnlyOutcome)"
  exec_json="$(sc_retry 3 10 sc_aws stepfunctions describe-execution --execution-arn "$execution_arn")" ||
    sc_die 40 "describe-execution of ${execution} failed; the outcome is in the execution history"
  outcome="$(sc_nlo_outcome "$exec_json")"
  IFS=$'\t' read -r result_code result_message < <(sc_nlo_result "$outcome")
  task_arn="$(jq -r '.taskArn // empty' <<<"$outcome")"
  log_stream="$(sc_nlo_log_stream "$log_stream_prefix" "$task_arn")"

  evidence="${runs_root}/$(sc_utc_stamp)-${git_sha:0:12}-${run_id}"
  mkdir -p "$evidence"
  jq -n --arg schema "$SC_NLO_MANIFEST_SCHEMA" --arg sha "$git_sha" --arg head "$(sc_git_sha)" --arg run "$run_id" \
    --arg exec "$execution_arn" --arg status "$status" --argjson input "$input" --arg started "$started_at" \
    --argjson outcome "$outcome" --argjson code "$result_code" --arg message "$result_message" \
    --arg gid "$graph_run_id" --arg gdir "$graph_run_dir" --arg gman "$graph_run_manifest_rel" --arg gsum "$graph_run_manifest_sum" \
    --argjson source "$source_run_json" \
    --arg lock_table "$lock_table" --arg lock_artifact "$lock_artifact" --arg cluster "$cluster_key" \
    --arg lg "$log_group" --arg ls "$log_stream" --arg region "$AWS_REGION" \
    --arg cfg_sha "$config_sum" --arg cfg_key "$config_key" --arg cfg_file "${config#"$SC_REPO_ROOT"/}" \
    --arg approval "${approval#"$SC_REPO_ROOT"/}" --arg expires "$expires_utc" --arg outputs "$outputs_rel" --arg outputs_sum "$outputs_sum" \
    --arg image "$deployed_commit" --arg diag "$SC_NLO_DIAGNOSTICS_COMMIT" \
    --argjson c2p "$(printf '%s\0' "${c_to_p_paths[@]}" | jq -Rs 'split("\u0000") | map(select(length > 0))')" \
    --argjson tasks "$(jq -c '.pipeline_task_definition_arns.value // {}' "$outputs")" \
    --argjson wait "$max_wait" --arg at "$(sc_utc_now)" \
    '{schemaVersion:$schema, mode:"neptune-load-only", codeVersion:$sha, headSha:$head, runId:$run,
      executionArn:$exec, status:$status, input:$input, startedAt:$started, maxWaitMinutes:$wait,
      result:{exitCode:$code, message:$message}, outcome:$outcome,
      graphRun:{runId:$gid, runDirectory:$gdir, sourceRunManifest:$gman, sourceRunManifestSha256:$gsum, sourceRun:$source},
      neptuneGraphLock:{checkedBeforeStart:true, heldBeforeStart:true, holderBeforeStart:$gid, table:$lock_table,
        clusterKey:$cluster, artifactName:$lock_artifact, version:"CURRENT"},
      neptuneLoadLog:{region:$region, logGroup:$lg, logStream:(if $ls == "" then null else $ls end)},
      config:{file:$cfg_file, sha256:$cfg_sha, key:$cfg_key},
      approvalRecord:$approval, approvalExpiresUtc:$expires, outputsFile:$outputs, outputsSha256:$outputs_sum,
      deployedImageTag:$image, diagnosticsCommit:$diag, deployedCommitDiff:$c2p, pipelineTaskDefinitions:$tasks,
      recordedAt:$at}' >"$evidence/run-manifest.json"
  sc_info "manifest ${evidence#"$SC_REPO_ROOT"/}/run-manifest.json (commit it before the next run)"
  if [[ -n "$log_stream" ]]; then
    sc_info "neptune-load log (the loader details of each failed load, or a 'loader details of <id> unavailable' line): Region ${AWS_REGION}, log group ${log_group}, stream ${log_stream}"
  else
    sc_info "neptune-load log: no task ARN in the execution output; see the execution history and the log group ${log_group}"
  fi
  if [[ "$result_code" == "0" ]]; then
    sc_result "PASS load-only execution ${execution}: ${result_message}"
    exit 0
  fi
  sc_die "$result_code" "load-only execution ${execution}: ${result_message}; see the execution history and the log group ${log_group}"
fi

if [[ "$neptune_load" == "true" ]]; then
  sc_step "gate: Neptune cluster ${cluster_key} holds no graph run (ArtifactRegistry ${lock_artifact} CURRENT)"
  # One strongly consistent GetItem of the storage NeptuneLoader's lock item (NeptuneBulkLoad.scala
  # lockCluster: artifactName = neptune-graph/<cluster>, version = CURRENT; attribute runId is
  # the holder). Read-only and idempotent, so retried. A failed read refuses the run (fail closed).
  lock_key="$(jq -nc --arg a "$lock_artifact" '{artifactName:{S:$a}, version:{S:"CURRENT"}}')"
  lock_item="$(sc_retry 3 10 sc_aws dynamodb get-item --table-name "$lock_table" --key "$lock_key" --consistent-read)" ||
    sc_die 40 "dynamodb get-item of the Neptune graph lock failed; refusing the Neptune opt-in"
  [[ -n "$lock_item" ]] || lock_item='{}'
  jq -e 'type == "object"' >/dev/null <<<"$lock_item" || sc_die 40 "dynamodb get-item returned no JSON object"
  if [[ "$(jq -r 'has("Item")' <<<"$lock_item")" != "false" ]]; then
    holder="$(jq -r '.Item.runId.S // "<unknown>"' <<<"$lock_item")"
    sc_die 21 "Neptune cluster ${cluster_key} already holds graph run ${holder}; one Neptune cluster holds one graph run, and loading another is a CONFLICT (neptune-load exit 8). Write a new record with neptune_load: false, or have the human approve and execute a graph reset first (data destruction; no agent performs it)"
  fi
  sc_info "no graph lock on cluster ${cluster_key}: this run may load Neptune"
fi

state_machine="$(o .pipeline_state_machine_arn.value)"
[[ "$state_machine" == arn:*:states:*:stateMachine:* ]] || sc_die 11 "the outputs file has no pipeline_state_machine_arn"
# Deterministic per record: Step Functions refuses a second STANDARD execution with this name for
# 90 days after the first closes, which is far beyond the record's 72-hour validity.
execution="run-${git_sha:0:12}-${run_id}"
expected_execution_arn="${state_machine/:stateMachine:/:execution:}:${execution}"

sc_step "gate: no execution named ${execution} exists"
if describe_err="$(sc_aws stepfunctions describe-execution --execution-arn "$expected_execution_arn" --query status --output text 2>&1 >/dev/null)"; then
  sc_die 21 "execution ${execution} already exists: run_id ${run_id} was used; one approval record authorizes one run"
fi
[[ "$describe_err" == *ExecutionDoesNotExist* ]] || {
  printf '%s\n' "$describe_err" >&2
  sc_die 40 "describe-execution ${execution} failed for a reason other than ExecutionDoesNotExist"
}

sc_step "gate: job jar provenance (built at ${git_sha}, clean, newer than the commit and its build inputs)"
find_jar() {
  local pattern="$1" found
  mapfile -t found < <(find "$SC_REPO_ROOT/modules" -path '*/target/*' -name "$pattern" -type f)
  [[ ${#found[@]} -eq 1 ]] || sc_die 24 "expected one ${pattern} (run 'sbt clean packageJobs'), found ${#found[@]}"
  printf '%s\n' "${found[0]}"
}
hadoop_jar="$(find_jar 'scholarchain-hadoop-*.jar')"
er_jar="$(find_jar 'scholarchain-entityResolution-*.jar')"
mapfile -t spark_jars < <(find "$SC_REPO_ROOT/modules/spark/target" -path '*scala-2.13*' -name 'scholarchain-sparkAnalytics-*.jar' -type f)
[[ ${#spark_jars[@]} -eq 1 ]] || sc_die 24 "expected one Scala 2.13 sparkAnalytics jar (run 'sbt clean packageJobs'), found ${#spark_jars[@]}"
commit_epoch="$(sc_commit_epoch "$git_sha")"
inputs_epoch="$(sc_build_inputs_newest_mtime)"
[[ "$commit_epoch" =~ ^[0-9]+$ && "$inputs_epoch" =~ ^[0-9]+$ ]] || sc_die 24 "cannot read the commit time or the build input times"
jar_provenance="$(
  {
    sc_verify_job_jar "$hadoop_jar" hadoop "$git_sha" "$commit_epoch" "$inputs_epoch"
    sc_verify_job_jar "$er_jar" entityResolution "$git_sha" "$commit_epoch" "$inputs_epoch"
    sc_verify_job_jar "${spark_jars[0]}" sparkAnalytics "$git_sha" "$commit_epoch" "$inputs_epoch"
  } | jq -sc .
)" || sc_die 24 "job jar provenance refused (see the error above)"
jq -r '.[] | "    \(.job): \(.path) sha256=\(.sha256) built at \(.manifestGitSha)"' <<<"$jar_provenance"

stage_dir="$(mktemp -d "${TMPDIR:-/tmp}/scholarchain-release.XXXXXX")"
trap 'rm -rf "$stage_dir"' EXIT
cp "$hadoop_jar" "$stage_dir/hadoop.jar"
cp "$er_jar" "$stage_dir/entity-resolution.jar"
cp "${spark_jars[0]}" "$stage_dir/spark-analytics.jar"
(cd "$stage_dir" && sha256sum hadoop.jar entity-resolution.jar spark-analytics.jar >SHA256SUMS)
cat "$stage_dir/SHA256SUMS"
# The copies must be the verified jars, byte for byte.
for pair in "hadoop.jar:${hadoop_jar}" "entity-resolution.jar:${er_jar}" "spark-analytics.jar:${spark_jars[0]}"; do
  cmp -s "$stage_dir/${pair%%:*}" "${pair#*:}" || sc_die 24 "staged ${pair%%:*} differs from the verified jar"
done
bucket="$(o .artifacts_bucket.value)"
kms_key="$(o '.data_kms_key_arn.value // empty')"
[[ "$kms_key" == arn:*:kms:*:key/* ]] || sc_die 11 "the outputs file has no data_kms_key_arn (apply the current Terraform first)"
input="$(jq -nc --arg sha "$git_sha" --arg attempt "$attempt" --arg adj "$adjudicator" --argjson neptune "$neptune_load" \
  '{codeVersion:$sha, attempt:$attempt, adjudicator:$adj, neptuneLoad:$neptune}')"

if $dry_run; then
  sc_step "cloud dry run: actions that would run"
  printf '    upload releases/%s/{hadoop,entity-resolution,spark-analytics}.jar and SHA256SUMS to s3://%s\n' "$git_sha" "$bucket"
  printf '    (configuration: the deployed s3://%s/%s, sha256 %s; nothing to upload)\n' "$bucket" "$config_key" "$config_sum"
  printf '    start execution %s of %s with input %s\n' "$execution" "$state_machine" "$input"
  if [[ "$neptune_load" == "true" ]]; then
    printf '    (Neptune load opted in: cluster %s holds no graph run now; NeptuneLoad runs last)\n' "$cluster_key"
  else
    printf '    (no Neptune load: neptune_load is false)\n'
  fi
  sc_result "PASS cloud dry run; nothing uploaded or started (the record stays unused)"
  exit 0
fi

upload() {
  local src="$1" key="$2" remote
  remote="$(sc_aws s3api head-object --bucket "$bucket" --key "$key" --query 'Metadata.sha256' --output text 2>/dev/null || true)"
  local sum
  sum="$(sc_sha256 "$src")"
  if [[ "$remote" == "$sum" ]]; then
    sc_info "kept s3://${bucket}/${key} (same checksum)"
    return 0
  fi
  [[ -z "$remote" || "$remote" == "None" ]] || sc_die 24 "s3://${bucket}/${key} exists with another checksum; artifacts of one commit are immutable"
  # Explicit SSE-KMS with the data key (the bucket default is the same key; the bucket policy
  # refuses only an explicit non-KMS header).
  sc_retry 3 10 timeout 900 aws --no-cli-pager s3 cp --only-show-errors --metadata "sha256=${sum}" \
    --sse aws:kms --sse-kms-key-id "$kms_key" "$src" "s3://${bucket}/${key}" ||
    sc_die 40 "upload of ${key} failed"
  sc_info "uploaded s3://${bucket}/${key}"
}

sc_step "upload release artifacts"
for f in hadoop.jar entity-resolution.jar spark-analytics.jar SHA256SUMS; do
  upload "$stage_dir/$f" "releases/${git_sha}/${f}"
done

sc_step "start the pipeline execution ${execution}"
started_at="$(sc_utc_now)"
# Not retried: a second StartExecution with this name fails with ExecutionAlreadyExists once the
# first has closed, which is the intended one-run-per-record bound.
execution_arn="$(sc_aws stepfunctions start-execution --state-machine-arn "$state_machine" --name "$execution" \
  --input "$input" --query executionArn --output text)" || sc_die 40 "start-execution failed (ExecutionAlreadyExists means run_id ${run_id} was used)"
sc_info "execution ${execution_arn}"

sc_step "wait for the execution (at most ${max_wait} minutes; the state machine has its own timeout)"
deadline=$(($(date +%s) + max_wait * 60))
status="RUNNING"
while [[ "$status" == "RUNNING" ]]; do
  if (($(date +%s) > deadline)); then
    break
  fi
  sleep 30
  status="$(sc_retry 3 10 sc_aws stepfunctions describe-execution --execution-arn "$execution_arn" --query status --output text)" ||
    sc_die 40 "describe-execution failed"
  sc_info "status ${status}"
done

evidence="${runs_root}/$(sc_utc_stamp)-${git_sha:0:12}-${run_id}"
mkdir -p "$evidence"
reports_bucket="$(o '.buckets.value.reports')"
stages='[]'
for stage in hadoop entity-resolution spark; do
  if rec="$(timeout 60 aws --no-cli-pager s3 cp --only-show-errors "s3://${reports_bucket}/reports/pipeline/${execution}/${stage}.json" - 2>/dev/null)"; then
    stages="$(jq --argjson r "$rec" '. + [$r]' <<<"$stages")"
  fi
done
jq -n --arg sha "$git_sha" --arg run "$run_id" --arg exec "$execution_arn" --arg status "$status" \
  --arg cfg_sha "$config_sum" --arg cfg_key "$config_key" --arg cfg_file "${config#"$SC_REPO_ROOT"/}" \
  --arg sums "$(cat "$stage_dir/SHA256SUMS")" --argjson input "$input" \
  --argjson stages "$stages" --argjson jars "$jar_provenance" --arg approval "${approval#"$SC_REPO_ROOT"/}" \
  --arg expires "$expires_utc" --arg outputs "$outputs_rel" --arg outputs_sum "$outputs_sum" \
  --arg image "$(o '.image_tag.value // empty')" --argjson tasks "$(jq -c '.pipeline_task_definition_arns.value // {}' "$outputs")" \
  --argjson commit_epoch "$commit_epoch" \
  --argjson inputs_epoch "$inputs_epoch" --arg head "$(sc_git_sha)" --arg at "$(sc_utc_now)" \
  --argjson neptune "$neptune_load" --arg lock_table "$lock_table" --arg lock_artifact "$lock_artifact" \
  --arg cluster "$cluster_key" --argjson c2p "$(printf '%s\0' "${c_to_p_paths[@]}" | jq -Rs 'split("\u0000") | map(select(length > 0))')" \
  --argjson snapshots "$(sc_config_snapshots_json "$config")" --arg started "$started_at" \
  --arg logs "s3://$(o '.buckets.value.logs')/logs/emr/" --arg records "s3://${reports_bucket}/reports/pipeline/${execution}/" \
  '{schemaVersion:"bounded-pipeline-run-v5", mode:"cloud", codeVersion:$sha, headSha:$head, runId:$run,
    executionArn:$exec, status:$status, input:$input, startedAt:$started,
    datasetSnapshots:$snapshots,
    stageRunIds:([$stages[] | {(.stage): .runId}] | add // {}),
    outputLocations:{stages:([$stages[] | {(.stage): .runDirectory}] | add // {}), stageRecords:$records,
      emrLogs:$logs, releaseArtifacts:("releases/" + $sha + "/")},
    config:{file:$cfg_file, sha256:$cfg_sha, key:$cfg_key}, configSha256:$cfg_sha,
    approvalRecord:$approval, approvalExpiresUtc:$expires, outputsFile:$outputs, outputsSha256:$outputs_sum,
    deployedImageTag:$image, deployedCommitDiff:$c2p, pipelineTaskDefinitions:$tasks,
    neptuneLoad:$neptune,
    neptuneGraphLock:(if $neptune then {checkedBeforeStart:true, heldBeforeStart:false, table:$lock_table,
      clusterKey:$cluster, artifactName:$lock_artifact, version:"CURRENT"} else {checkedBeforeStart:false} end),
    jarProvenance:{approvedCommitEpoch:$commit_epoch, buildInputsNewestEpoch:$inputs_epoch, jars:$jars},
    jarSha256Sums:$sums, stages:$stages, recordedAt:$at}' \
  >"$evidence/run-manifest.json"
sc_info "manifest ${evidence#"$SC_REPO_ROOT"/}/run-manifest.json (commit it before the next run)"

case "$status" in
  SUCCEEDED) sc_result "PASS execution ${execution} succeeded" ;;
  RUNNING) sc_die 71 "execution ${execution} still running after ${max_wait} minutes (state machine timeout and EMR idle termination still apply)" ;;
  *) sc_die 70 "execution ${execution} ended ${status}; see the execution history and the EMR step logs in the logs bucket" ;;
esac
