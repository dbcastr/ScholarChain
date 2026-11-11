#!/usr/bin/env bash
# One ScholarChain pipeline stage as an EMR step (command-runner.jar runs it on the primary node).
# Owner: infra-engineer.
#
#   scholarchain-stage.sh hadoop            --code-version SHA --attempt N --execution NAME
#   scholarchain-stage.sh entity-resolution --code-version SHA --attempt N --execution NAME [--adjudicator none|fake]
#   scholarchain-stage.sh spark             --code-version SHA --attempt N --execution NAME
#
# Stages hand over run directories through /mnt/scholarchain/<execution>/ on the primary node
# (all steps of one execution run on the same transient cluster) and record each stage's
# provenance as JSON under s3://$SCHOLARCHAIN_REPORTS_BUCKET/reports/pipeline/<execution>/<stage>.json
# (schema pipeline-stage-record-v2: execution, stage, codeVersion, configSha256, attempt, runId,
# runDirectory, status, timestamps). After the cluster is terminated, the state machine reads the
# entity-resolution and Spark records and passes runId and runDirectory to the loader and
# embedding tasks, so for those two stages runDirectory is the canonical run prefix the storage
# and rag entry points accept: s3://<bucket>/<zone>/<stage>/run=<runId>/ with the pipeline stage
# name of the run manifest (curated/entity-resolution, graph/spark-graph-analytics).
#
# Entry points and arguments:
#   Hadoop  : scholarchain.hadoop.pipeline.PipelineDriver  --config --code-version --attempt
#             (modules/hadoop/.../pipeline/PipelineDriver.scala; prints runId= and runDir=)
#   ER      : scholarchain.er.pipeline.ResolveCli --export --config --out --code-version --attempt
#             --adjudicator (modules/entity-resolution/.../pipeline/ResolveCli.scala; local paths)
#   Spark   : scholarchain.spark.cli.GraphAnalyticsJob --config --hadoop-run --er-run --out
#             --code-version --attempt --checkpoint-root (modules/spark/.../cli/GraphAnalyticsJob.scala;
#             prints "graph analytics run <runId> -> <run directory>"; its run manifest's
#             pipelineStage is spark-graph-analytics, so the output root is graph/spark-graph-analytics/)
#
# Exit codes: 0 stage succeeded; 2 usage; 3 environment or handover missing; 4 stage failed;
# 5 output publication failed.
set -euo pipefail
IFS=$'\n\t'

CONFIG=/etc/scholarchain/scholarchain-config.yaml
ENV_FILE=/etc/scholarchain/pipeline.env
LIB=/opt/scholarchain/lib
RUN_ID_RE='^run-[0-9a-f]{64}$'

step() { printf '==> [scholarchain-stage] %s\n' "$*"; }
die() {
  local code="$1"
  shift
  printf 'ERROR [scholarchain-stage] %s\n' "$*" >&2
  exit "$code"
}

[[ $# -ge 1 ]] || die 2 "usage: scholarchain-stage.sh hadoop|entity-resolution|spark --code-version SHA --attempt N --execution NAME"
stage="$1"
shift

code_version=""
attempt=""
execution=""
adjudicator="none"
while [[ $# -gt 0 ]]; do
  case "$1" in
    --code-version) code_version="${2:-}"; shift 2 ;;
    --attempt) attempt="${2:-}"; shift 2 ;;
    --execution) execution="${2:-}"; shift 2 ;;
    --adjudicator) adjudicator="${2:-}"; shift 2 ;;
    *) die 2 "unknown option: $1" ;;
  esac
done

[[ "$code_version" =~ ^[0-9a-f]{40}$ ]] || die 2 "--code-version must be a 40-hex Git SHA"
[[ "$attempt" =~ ^[1-9][0-9]{0,2}$ ]] || die 2 "--attempt must be an integer >= 1"
[[ "$execution" =~ ^[A-Za-z0-9_-]{1,80}$ ]] || die 2 "--execution must be a Step Functions execution name"
[[ "$adjudicator" == "none" || "$adjudicator" == "fake" ]] || die 2 "--adjudicator must be none or fake"

[[ -r "$ENV_FILE" && -r "$CONFIG" && -r /etc/scholarchain/config-sha256 ]] || die 3 "release not installed (bootstrap action missing)"
installed="$(cat /etc/scholarchain/code-version)"
[[ "$installed" == "$code_version" ]] || die 3 "installed release ${installed} differs from requested ${code_version}"
config_sha256="$(cat /etc/scholarchain/config-sha256)"
[[ "$config_sha256" =~ ^[0-9a-f]{64}$ ]] || die 3 "installed configuration checksum is malformed"

# shellcheck source=/dev/null
source "$ENV_FILE"
: "${SCHOLARCHAIN_CURATED_BUCKET:?}" "${SCHOLARCHAIN_GRAPH_BUCKET:?}" "${SCHOLARCHAIN_REPORTS_BUCKET:?}"
: "${SCHOLARCHAIN_EMR_DATA_KMS_KEY_ARN:?pipeline.env lacks the data key ARN}"

work="/mnt/scholarchain/${execution}"
mkdir -p "$work"
started="$(date -u +%Y-%m-%dT%H:%M:%SZ)"

# record <run-id> <run-directory> <status>: write and publish this stage's record.
record() {
  local run_id="$1" run_dir="$2" status="$3" ended
  ended="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  printf '{"schemaVersion":"pipeline-stage-record-v2","execution":"%s","stage":"%s","codeVersion":"%s","configSha256":"%s","attempt":%s,"runId":"%s","runDirectory":"%s","status":"%s","startedAt":"%s","endedAt":"%s"}\n' \
    "$execution" "$stage" "$code_version" "$config_sha256" "$attempt" "$run_id" "$run_dir" "$status" "$started" "$ended" >"$work/${stage}.json"
  # Explicit SSE-KMS with the data key (same as the bucket default).
  timeout 120 aws s3 cp --only-show-errors --sse aws:kms --sse-kms-key-id "$SCHOLARCHAIN_EMR_DATA_KMS_KEY_ARN" "$work/${stage}.json" \
    "s3://${SCHOLARCHAIN_REPORTS_BUCKET}/reports/pipeline/${execution}/${stage}.json" ||
    die 5 "could not publish the ${stage} stage record"
}

case "$stage" in
  hadoop)
    step "hadoop: PipelineDriver code=${code_version} attempt=${attempt}"
    if ! HADOOP_CLASSPATH="$LIB/hadoop.jar" hadoop scholarchain.hadoop.pipeline.PipelineDriver \
      --config "$CONFIG" --code-version "$code_version" --attempt "$attempt" | tee "$work/hadoop.out"; then
      record "" "" "FAILED"
      die 4 "hadoop stage failed"
    fi
    run_dir="$(sed -n 's/^runDir=//p' "$work/hadoop.out" | tail -n 1)"
    run_id="$(sed -n 's/^runId=//p' "$work/hadoop.out" | tail -n 1)"
    [[ -n "$run_dir" ]] || die 4 "hadoop stage printed no runDir"
    [[ "$run_id" =~ $RUN_ID_RE ]] || die 4 "hadoop stage printed no well-formed runId"
    printf '%s\n' "$run_dir" >"$work/hadoop-run-dir"
    record "$run_id" "$run_dir" "SUCCEEDED"
    step "hadoop run directory: ${run_dir}"
    ;;

  entity-resolution)
    [[ -s "$work/hadoop-run-dir" ]] || die 3 "no Hadoop run directory handed over"
    hadoop_run="$(cat "$work/hadoop-run-dir")"
    export_dir="$work/hadoop-export"
    out_dir="$work/er-out"
    rm -rf "$export_dir" "$out_dir"
    mkdir -p "$export_dir" "$out_dir"
    step "entity-resolution: copy Hadoop export ${hadoop_run} to local disk"
    timeout 1800 hadoop fs -copyToLocal "${hadoop_run}/*" "$export_dir/" || die 4 "could not copy the Hadoop export"
    step "entity-resolution: ResolveCli adjudicator=${adjudicator}"
    if ! java -cp "$LIB/entity-resolution.jar" scholarchain.er.pipeline.ResolveCli \
      --export "$export_dir" --config "$CONFIG" --out "$out_dir" \
      --code-version "$code_version" --attempt "$attempt" --adjudicator "$adjudicator" | tee "$work/er.out"; then
      record "" "" "FAILED"
      die 4 "entity-resolution stage failed"
    fi
    mapfile -t runs < <(find "$out_dir" -mindepth 1 -maxdepth 1 -type d -name 'run=*' -printf '%f\n')
    [[ ${#runs[@]} -eq 1 ]] || die 4 "expected exactly one run=<id> directory, found ${#runs[@]}"
    er_run_id="${runs[0]#run=}"
    [[ "$er_run_id" =~ $RUN_ID_RE ]] || die 4 "entity-resolution run directory ${runs[0]} does not name a well-formed run ID"
    er_run="s3://${SCHOLARCHAIN_CURATED_BUCKET}/curated/entity-resolution/${runs[0]}"
    step "entity-resolution: publish ${er_run}"
    timeout 1800 hadoop fs -mkdir -p "$er_run" || die 5 "could not create ${er_run}"
    timeout 1800 hadoop fs -copyFromLocal "$out_dir/${runs[0]}/." "$er_run/" || die 5 "could not publish the entity-resolution run"
    printf '%s\n' "$er_run" >"$work/er-run-dir"
    record "$er_run_id" "${er_run}/" "SUCCEEDED"
    ;;

  spark)
    [[ -s "$work/hadoop-run-dir" && -s "$work/er-run-dir" ]] || die 3 "no Hadoop or entity-resolution run handed over"
    hadoop_run="$(cat "$work/hadoop-run-dir")"
    er_run="$(cat "$work/er-run-dir")"
    # The stage segment equals the Spark run manifest's pipelineStage (GraphAnalyticsPipeline
    # PipelineStage), as storage's S3Layout run-prefix contract and rag's SparkStage require.
    out_root="s3://${SCHOLARCHAIN_GRAPH_BUCKET}/graph/spark-graph-analytics/"
    step "spark: GraphAnalyticsJob hadoop=${hadoop_run} er=${er_run}"
    if ! spark-submit --deploy-mode client --class scholarchain.spark.cli.GraphAnalyticsJob \
      "$LIB/spark-analytics.jar" \
      --config "$CONFIG" --hadoop-run "$hadoop_run" --er-run "$er_run" --out "$out_root" \
      --code-version "$code_version" --attempt "$attempt" \
      --checkpoint-root "hdfs:///scholarchain/ckpt/${execution}" | tee "$work/spark.out"; then
      record "" "" "FAILED"
      die 4 "spark stage failed"
    fi
    spark_run_id="$(sed -n 's/^graph analytics run \([^ ]*\) -> .*$/\1/p' "$work/spark.out" | tail -n 1)"
    spark_printed="$(sed -n 's/^graph analytics run [^ ]* -> //p' "$work/spark.out" | tail -n 1)"
    [[ "$spark_run_id" =~ $RUN_ID_RE ]] || die 4 "spark stage printed no well-formed run ID"
    spark_run="${out_root}run=${spark_run_id}/"
    # The job's own run directory must be the canonical prefix (ignoring a trailing slash and the
    # s3a/s3 scheme spelling), so the loaders read exactly what Spark wrote.
    printed_norm="${spark_printed%/}/"
    case "$printed_norm" in
      s3a://*) printed_norm="s3://${printed_norm#s3a://}" ;;
    esac
    [[ "$printed_norm" == "$spark_run" ]] || die 4 "spark run directory ${spark_printed} is not the canonical ${spark_run}"
    record "$spark_run_id" "$spark_run" "SUCCEEDED"
    ;;

  *)
    die 2 "unknown stage: ${stage}"
    ;;
esac

step "${stage} done"
