#!/usr/bin/env bash
# Offline self-test of the Hadoop stage of infra/emr/steps/scholarchain-stage.sh (Phase 14 repairs
# 15 and 16). Owner: infra-engineer. The step script runs on the EMR primary node; here it runs in
# a private copy whose absolute paths (/etc/scholarchain, /opt/scholarchain, /mnt/scholarchain) are
# rewritten to a temporary root, against stub `hadoop` and `yarn` commands written by this test and
# the harness's stub `aws` (`s3 cp` uploads and downloads land in a temporary directory that plays
# the reports bucket). No AWS call, no network, no repository path written. The step script is not
# a gated operational script.
#
# Review finding (repair 14, MAJOR): with Hadoop not a selected application on emr-spark-8.1.0,
# mapreduce.framework.name could stay at Hadoop's built-in default "local", and the HadoopStage
# would run in LocalJobRunner on the primary node. Review finding (repair 15, MAJOR): after such a
# run failed closed, a rerun with the same --attempt got the same run ID, every sub-stage was
# SKIPPED_ALREADY_COMPLETE, and the stage recorded SUCCEEDED with mapreduceFramework "yarn".
# Review risk (repair 15): without a JobHistory server the driver's counters could be empty.
# What this test pins:
#   S1 the driver is invoked as `hadoop <class> -D mapreduce.framework.name=yarn
#      -D mapreduce.application.classpath=<...> --config ...` (the second option: repair 22);
#   S2 a run whose RAN sub-stages each became a new SUCCEEDED YARN MAPREDUCE application named
#      scholarchain-<sub-stage> succeeds; the record carries mapreduceFramework "yarn", exactly the
#      new application IDs (an earlier application of the same name is excluded), the marker URI
#      and verifiedSubStages; the verification marker reports/pipeline/hadoop-runs/<runId>.json is
#      written (SSE-KMS, before the record) with one entry per sub-stage; the listing after the job
#      is repeated when the ResourceManager reports FINISHED late or one listing fails;
#   S3 fail closed (exit 4, record FAILED with runId, runDirectory and a failure code, a message
#      telling the operator to rerun with a new --attempt, no marker): no new application although
#      the driver printed RAN (LocalJobRunner; at most 12 listings), fewer applications than RAN
#      lines, an application under the wrong name, a new application whose final state is not
#      SUCCEEDED, only a pre-existing application, an unrecognised, repeated or missing stage line,
#      every listing after the job failing, a malformed runDir, and the driver failing;
#   R  reruns of one run ID (review finding 1): R1 rerun after an unverified run (all sub-stages
#      skipped, no marker) fails closed with marker-missing; R2 rerun after a verified run succeeds
#      as "no-job-submitted" and records the marker's application IDs; R3 partial skip (some
#      skipped and covered, one RAN on YARN) succeeds and extends the marker; R4 a skipped
#      sub-stage the marker does not cover fails and leaves the marker unchanged; R5 a marker for
#      another run, another attempt, a RAN entry without an application ID, or unreadable JSON
#      fails closed; R6 a marker that cannot be published: exit 5, record FAILED, no handover;
#   C  job counters (review risk 4): a RAN sub-stage whose pipeline-report.json counters are empty,
#      zero, or only another stage's fails closed (framework "yarn", failure counters-absent);
#      so do an unreadable report, a status that differs from stdout, and another run ID;
#   S4 a failed listing before the job, or no python3: exit 3 and the driver is never started;
#   S6 the other stages are unchanged (no yarn call); --execution hadoop-runs is refused (exit 2);
#   W  the marker is uploaded in exactly one place, after the last fail-closed call of the stage;
#   I  infra/terraform/iam.tf (text check; the policy document is unknown in a mocked plan): the
#      EMR instance role has exactly one statement ReadHadoopYarnVerificationMarkers with
#      s3:GetObject on reports/pipeline/hadoop-runs/run-*.json of the reports bucket, and no other
#      statement reads objects of the reports bucket; three mutations of a copy are reported;
#   Z  --split-max-bytes (Phase 15 work order 13): the driver gets
#      -D mapreduce.input.fileinputformat.split.maxsize=<N> as its third generic option, before
#      --config; SUCCEEDED and fail-closed records carry splitMaxBytes (null without the option);
#      out-of-range or malformed values and the option on another stage are exit 2; mutation MZ
#      (the option dropped) makes the driver check fail.
#   G  signals (Phase 15 work order 22, review report 14 findings 2 and 6): SIGTERM while the driver
#      hangs, and while the YARN listing after the job hangs, gives exit 143 within 8 s, a FAILED
#      record with failure signal, signal TERM, mapreduceFramework unverified, yarnApplicationIds
#      [], splitMaxBytes null (and the run ID once the driver printed it), the hung process
#      stopped, and no marker.
#   M  mutations of the private copy, each must make one of the checks above fail: M1 the -D option
#      removed, M2 the YARN comparison disabled, M3 the before/after exclusion removed, M4 one
#      listing only, M5 the marker check and the marker-build guard disabled (R1 passes; M5b: with
#      only the marker check disabled the build guard still fails closed), M6 the RAN-needs-an-ID
#      rule removed (R5 passes), M7 the marker's runId binding removed (R5 passes), M8 the counter
#      rule removed (C passes).
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
# shellcheck source=scripts/tests/lib/emr-node.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/emr-node.sh"
sc_t_isolate
sc_t_tmp
unset HADOOP_CLASSPATH

STAGE_SRC="${SC_T_REPO}/infra/emr/steps/scholarchain-stage.sh"
ROOT="${SC_T_TMP}/root"
BIN="${SC_T_TMP}/bin"
SHA="0123456789abcdef0123456789abcdef01234567"
CFG_SHA="$(printf '%064d' 0 | tr 0 b)"
KMS="arn:aws:kms:us-east-1:111122223333:key/00000000-0000-4000-8000-000000000000"
RUN_ID="run-$(printf 'a%.0s' {1..64})"
OTHER_RUN_ID="run-$(printf 'c%.0s' {1..64})"
RUN_DIR="s3://stub-curated/curated/hadoop/run=${RUN_ID}/snapshot=x"
mkdir -p "$ROOT/etc/scholarchain" "$ROOT/opt/scholarchain/lib" "$ROOT/mnt/scholarchain" "$BIN"

# stage_copy <name> : a private copy of the step script with the absolute paths under $ROOT (also
# the node paths of the EMR S3 classpath, lib/emr-node.sh) and the poll interval YARN_POLL_SECONDS
# set to 0 (the attempt count is kept); prints its path. The test fails when a path is left
# unrewritten or the copy differs in anything else.
stage_copy() {
  local dst="${SC_T_TMP}/$1.sh"
  sed -e "s|/etc/scholarchain|${ROOT}/etc/scholarchain|g" \
    -e "s|/opt/scholarchain|${ROOT}/opt/scholarchain|g" \
    -e "s|/mnt/scholarchain|${ROOT}/mnt/scholarchain|g" \
    -e 's/^YARN_POLL_SECONDS=5$/YARN_POLL_SECONDS=0/' "$STAGE_SRC" >"$dst"
  emr_node_paths_sed "$ROOT" "$dst"
  printf '%s' "$dst"
}

# The installed release (what the bootstrap action writes).
printf '%s\n' "$SHA" >"$ROOT/etc/scholarchain/code-version"
printf '%s\n' "$CFG_SHA" >"$ROOT/etc/scholarchain/config-sha256"
printf 'schemaVersion: test\n' >"$ROOT/etc/scholarchain/scholarchain-config.yaml"
{
  echo 'SCHOLARCHAIN_CURATED_BUCKET=stub-curated'
  echo 'SCHOLARCHAIN_GRAPH_BUCKET=stub-graph'
  echo 'SCHOLARCHAIN_REPORTS_BUCKET=stub-reports'
  echo "SCHOLARCHAIN_EMR_DATA_KMS_KEY_ARN=${KMS}"
} >"$ROOT/etc/scholarchain/pipeline.env"
# The node files and jars that the EMR S3 classpath is read from (Phase 14 repair 22; its own
# checks are in test-emr-stage-classpath.sh).
emr_node_fixture "$ROOT"

# Stub hadoop.
#  - `hadoop fs -cat <path>`: logs the path to $STUB_HADOOP_FS_LOG and prints the driver's
#    pipeline-report.json for $STUB_HADOOP_STAGES when <path> is
#    s3://stub-curated/curated/hadoop/run=$STUB_RUN_ID/snapshot=x/reports/pipeline-report.json
#    (exit 1 otherwise, or with STUB_FS_FAIL=1). Each RAN sub-stage gets the counter
#    scholarchain.<stage>/INPUT_RECORDS = 7 (normalize: scholarchain.normalize/dblp.INPUT_RECORDS);
#    STUB_REPORT_COUNTERS=empty|zero|other makes them {} / 0 / a counter of another stage;
#    STUB_REPORT_STATUS overrides every status; STUB_REPORT_RUN_ID overrides the run ID.
#  - `hadoop classpath --glob` (the S3 classpath probe, Phase 14 repair 23): the modelled node's
#    effective client classpath (lib/emr-node.sh emr_node_effective_cp; no log), after a banner
#    line and a blank line and before a blank line on stdout, with a warning on stderr (repair 24:
#    the script probes the last non-empty stdout line).
#  - otherwise (the driver): records its arguments (one per line) in $STUB_HADOOP_ARGS, prints the
#    driver's lines (runId=, runDir= ($STUB_RUN_DIR when set), and the ';'-separated
#    $STUB_HADOOP_STAGES) and, like jobs submitted to YARN, appends $STUB_HADOOP_SUBMIT MAPREDUCE
#    applications with final state ${STUB_HADOOP_FINAL:-SUCCEEDED} to the stub ResourceManager's
#    table $STUB_YARN_DB, named scholarchain-<stage> after the RAN lines in order (or
#    $STUB_HADOOP_APP_NAME). With STUB_HADOOP_RC != 0 it prints nothing on stdout and fails, like
#    the driver on an error. With STUB_HADOOP_HANG=<seconds> (work order 22) it first writes its
#    process ID to $STUB_PIDFILE and sleeps, so a test can signal the stage while the driver runs.
cat >"$BIN/hadoop" <<'STUB'
#!/usr/bin/env bash
set -euo pipefail
if [[ "${1:-}" == "classpath" ]]; then
  source "$STUB_EMR_NODE_LIB"
  echo 'SLF4J: Class path contains multiple SLF4J bindings (stub banner on stdout)'
  echo ''
  echo 'WARNING: stub noise on stderr' >&2
  emr_node_effective_cp "$STUB_EMR_ROOT"
  echo ''
  exit 0
fi
IFS=';'
read -r -a lines <<<"${STUB_HADOOP_STAGES:-}"
IFS=$' \t\n'
if [[ "${1:-}" == "fs" ]]; then
  [[ "${2:-}" == "-cat" && $# -eq 3 ]] || { echo "stub hadoop: unexpected fs call: $*" >&2; exit 254; }
  printf '%s\n' "$3" >>"$STUB_HADOOP_FS_LOG"
  [[ "${STUB_FS_FAIL:-0}" != "1" ]] || { echo "cat: stub failure requested" >&2; exit 1; }
  [[ "$3" == "s3://stub-curated/curated/hadoop/run=${STUB_RUN_ID}/snapshot=x/reports/pipeline-report.json" ]] ||
    { echo "cat: $3: No such file or directory" >&2; exit 1; }
  printf '%s\n' "${lines[@]}" | jq -R -s --arg run "${STUB_REPORT_RUN_ID:-$STUB_RUN_ID}" \
    --arg mode "${STUB_REPORT_COUNTERS:-normal}" --arg status "${STUB_REPORT_STATUS:-}" '
    def counters($s; $st):
      if $st != "RAN" then {}
      elif $mode == "empty" then {}
      elif $mode == "other" then {"scholarchain.elsewhere/INPUT_RECORDS": 7}
      else (if $s == "normalize" then {"scholarchain.normalize/dblp.INPUT_RECORDS": (if $mode == "zero" then 0 else 7 end), "scholarchain.normalize/written.rejects": 0}
            else {("scholarchain." + $s + "/INPUT_RECORDS"): (if $mode == "zero" then 0 else 7 end)} end)
      end;
    {schemaVersion: "hadoop-pipeline-report-v1", runId: $run,
     stages: [split("\n")[] | select(length > 0) | capture("^stage (?<s>[a-z0-9_-]+): (?<st>[A-Z_]+)$")
              | {stage: .s, status: (if $status == "" then .st else $status end), counters: counters(.s; .st)}],
     stats: []}'
  exit 0
fi
printf '%s\n' "$@" >"$STUB_HADOOP_ARGS"
if [[ -n "${STUB_HADOOP_HANG:-}" ]]; then
  printf '%s\n' "$$" >"$STUB_PIDFILE"
  sleep "$STUB_HADOOP_HANG"
fi
if [[ "${STUB_HADOOP_RC:-0}" != "0" ]]; then
  echo "scholarchain-hadoop: stub failure requested" >&2
  exit "$STUB_HADOOP_RC"
fi
ran=()
for l in "${lines[@]}"; do
  [[ "$l" =~ ^stage\ ([a-z0-9_-]+):\ RAN$ ]] && ran+=("${BASH_REMATCH[1]}")
done
n="$(wc -l <"$STUB_YARN_DB")"
state=FINISHED
[[ "${STUB_HADOOP_LAG:-0}" != "1" ]] || state=FINAL_SAVING
for ((i = 1; i <= ${STUB_HADOOP_SUBMIT:-0}; i++)); do
  name="${STUB_HADOOP_APP_NAME:-scholarchain-${ran[i - 1]:-extra$i}}"
  printf 'application_1763337600000_%04d\t%s\tMAPREDUCE\t%s\t%s\n' \
    $((n + i)) "$name" "$state" "${STUB_HADOOP_FINAL:-SUCCEEDED}" >>"$STUB_YARN_DB"
done
echo "stage progress goes to stderr" >&2
echo "runId=${STUB_RUN_ID}"
echo "runDir=${STUB_RUN_DIR:-s3://stub-curated/curated/hadoop/run=${STUB_RUN_ID}/snapshot=x}"
for l in "${lines[@]}"; do printf '%s\n' "$l"; done
STUB

# Stub yarn: `yarn application -list -appStates S -appTypes T`, answered from $STUB_YARN_DB in the
# Hadoop 3 ApplicationCLI layout (tab-separated, space-padded columns, a log line on stderr).
# Each call is logged to $STUB_YARN_LOG; call number $STUB_YARN_FAIL_AT (1-based) fails, and so
# does every call from number $STUB_YARN_FAIL_FROM on; call number $STUB_YARN_HANG_AT writes its
# process ID to $STUB_PIDFILE and sleeps 30 s first (work order 22). After answering, it moves FINAL_SAVING
# applications to FINISHED (the ResourceManager trailing the job client).
cat >"$BIN/yarn" <<'STUB'
#!/usr/bin/env bash
set -euo pipefail
printf '%s\n' "$*" >>"$STUB_YARN_LOG"
calls="$(wc -l <"$STUB_YARN_LOG")"
[[ "$calls" != "${STUB_YARN_FAIL_AT:-0}" ]] || { echo "stub yarn: failure requested" >&2; exit 255; }
[[ "${STUB_YARN_FAIL_FROM:-0}" -eq 0 || "$calls" -lt "${STUB_YARN_FAIL_FROM:-0}" ]] || { echo "stub yarn: failure requested" >&2; exit 255; }
[[ "${1:-} ${2:-}" == "application -list" ]] || { echo "stub yarn: unexpected call: $*" >&2; exit 254; }
if [[ "$calls" == "${STUB_YARN_HANG_AT:-0}" ]]; then
  printf '%s\n' "$$" >"$STUB_PIDFILE"
  sleep 30
fi
states="" types=""
shift 2
while [[ $# -gt 0 ]]; do
  case "$1" in
    -appStates) states="$2"; shift 2 ;;
    -appTypes) types="$2"; shift 2 ;;
    *) echo "stub yarn: unexpected option $1" >&2; exit 254 ;;
  esac
done
echo "INFO client.DefaultNoHARMFailoverProxyProvider: Connecting to ResourceManager at stub:8032" >&2
rows="$(awk -F'\t' -v s=",${states}," -v t="$types" '(s == ",ALL," || index(s, "," $4 ",")) && $3 == t' "$STUB_YARN_DB")"
echo "Total number of applications (application-types: [${types}], states: [${states}] and tags: []):$(printf '%s' "$rows" | grep -c . || true)"
printf '%30s\t%20s\t%20s\t%10s\t%10s\t%18s\t%18s\t%15s\t%35s\n' Application-Id Application-Name Application-Type User Queue State Final-State Progress Tracking-URL
[[ -z "$rows" ]] || printf '%s\n' "$rows" | while IFS=$'\t' read -r id name type state final; do
  printf '%30s\t%20s\t%20s\t%10s\t%10s\t%18s\t%18s\t%15s\t%35s\n' "$id" "$name" "$type" hadoop default "$state" "$final" 100% "http://stub:19888/jobhistory/job/x"
done
sed -i 's/\tFINAL_SAVING\t/\tFINISHED\t/' "$STUB_YARN_DB"
STUB
chmod 0755 "$BIN/hadoop" "$BIN/yarn"
export PATH="${BIN}:${PATH}"
sc_t_eq "aws still resolves to the harness stub" "${SC_T_STUBS}/aws" "$(command -v aws)"
sc_t_eq "hadoop resolves to this test's stub" "${BIN}/hadoop" "$(command -v hadoop)"
sc_t_eq "yarn resolves to this test's stub" "${BIN}/yarn" "$(command -v yarn)"

export STUB_LOG="${SC_T_TMP}/aws-calls.log" STUB_S3_DIR="${SC_T_TMP}/s3" STUB_RUN_ID="$RUN_ID"
export STUB_HADOOP_ARGS="${SC_T_TMP}/hadoop.args" STUB_YARN_DB="${SC_T_TMP}/yarn.db" STUB_YARN_LOG="${SC_T_TMP}/yarn.log"
export STUB_HADOOP_FS_LOG="${SC_T_TMP}/hadoop-fs.log" STUB_PIDFILE="${SC_T_TMP}/stub.pid"
export STUB_EMR_NODE_LIB="${SC_T_REPO}/scripts/tests/lib/emr-node.sh" STUB_EMR_ROOT="$ROOT"
MARKER="${STUB_S3_DIR}/stub-reports/reports/pipeline/hadoop-runs/${RUN_ID}.json"
MARKER_URI="s3://stub-reports/reports/pipeline/hadoop-runs/${RUN_ID}.json"
RETRY_RE='rerun the pipeline with a new --attempt \(for example --attempt 2\)'

# Extra stage arguments of run_hadoop (Z: --split-max-bytes); empty for every other check.
STAGE_ARGS=()
# run_hadoop <script> [VAR=value...]: one Hadoop stage; sets rc and out. Environment knobs:
# EXEC (execution name, default exec-1); KEEP_S3=1 keeps the stub S3 objects (the reports bucket,
# so a rerun sees the marker of an earlier run) and the ResourceManager table of the previous run;
# otherwise both start fresh, the table with $PRE_APPS (default empty).
run_hadoop() {
  local script="$1"
  shift
  rm -rf "$ROOT/mnt/scholarchain"
  mkdir -p "$ROOT/mnt/scholarchain"
  if [[ "${KEEP_S3:-0}" != "1" ]]; then
    rm -rf "$STUB_S3_DIR"
    mkdir -p "$STUB_S3_DIR"
    printf '%s' "${PRE_APPS:-}" >"$STUB_YARN_DB"
  fi
  RECORD="${STUB_S3_DIR}/stub-reports/reports/pipeline/${EXEC:-exec-1}/hadoop.json"
  rm -f "$RECORD"
  : >"$STUB_YARN_LOG"
  : >"$STUB_LOG"
  : >"$STUB_HADOOP_FS_LOG"
  rm -f "$STUB_HADOOP_ARGS"
  set +e
  out="$(env "$@" bash "$script" hadoop --code-version "$SHA" --attempt 1 --execution "${EXEC:-exec-1}" "${STAGE_ARGS[@]}" 2>&1)"
  rc=$?
  set -e
}

# dash_d_ok: the driver received the class, then -D mapreduce.framework.name=yarn, then the
# container classpath option (Phase 14 repair 22), then --config.
dash_d_ok() {
  [[ -f "$STUB_HADOOP_ARGS" ]] &&
    [[ "$(head -n 6 "$STUB_HADOOP_ARGS" | tr '\n' ' ')" == "scholarchain.hadoop.pipeline.PipelineDriver -D mapreduce.framework.name=yarn -D mapreduce.application.classpath=${EMR_NODE_MR_CP} --config " ]]
}

# record_field / marker_field <jq filter>: a field of the published Hadoop record or of the marker
# ("(none)" when the object is absent).
record_field() { if [[ -f "$RECORD" ]]; then jq -c "$1" "$RECORD"; else echo "(none)"; fi; }
marker_field() { if [[ -f "$MARKER" ]]; then jq -c "$1" "$MARKER"; else echo "(none)"; fi; }
marker_state() { if [[ -f "$MARKER" ]]; then sha256sum "$MARKER" | cut -d' ' -f1; else echo absent; fi; }

TWO_RAN="stage normalize: RAN;stage identifiers: EMPTY_INPUT;stage blocking: RAN"
ALL_SKIPPED="stage normalize: SKIPPED_ALREADY_COMPLETE;stage identifiers: SKIPPED_ALREADY_COMPLETE;stage blocking: SKIPPED_ALREADY_COMPLETE"
PRE_ONE=$'application_1763337600000_0001\tscholarchain-normalize\tMAPREDUCE\tFINISHED\tSUCCEEDED\n'
A1="application_1763337600000_0001"
A2="application_1763337600000_0002"
A3="application_1763337600000_0003"

stage="$(stage_copy real)"
echo "== the private copy"
sc_t_eq "no absolute /etc, /opt or /mnt scholarchain path is left in the copy" "" \
  "$(grep -nE '(^|[^A-Za-z0-9_.-])/(etc|opt|mnt)/scholarchain' "$stage" | grep -vF "$ROOT" || true)"
sc_t_eq "the copy has the poll interval 0 and keeps 12 attempts" "YARN_POLL_ATTEMPTS=12 YARN_POLL_SECONDS=0" \
  "$(grep -E '^YARN_POLL_(ATTEMPTS|SECONDS)=' "$stage" | tr '\n' ' ' | sed 's/ $//')"
sc_t_eq "the copy differs from the repository script only in those paths and the interval" "" \
  "$(diff <(sed -e "s|${ROOT}||g" -e 's/^YARN_POLL_SECONDS=0$/YARN_POLL_SECONDS=5/' "$stage") "$STAGE_SRC" || true)"

echo "== S1 and S2: MapReduce on YARN verified, marker written"
PRE_APPS="$PRE_ONE" run_hadoop "$stage" STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2
sc_t_eq "two RAN sub-stages, two new SUCCEEDED applications: exit 0" 0 "$rc"
[[ "$rc" -eq 0 ]] || printf '%s\n' "$out"
if dash_d_ok; then sc_t_pass "S1 the driver gets -D mapreduce.framework.name=yarn before --config"; else sc_t_fail "S1 the driver gets -D mapreduce.framework.name=yarn before --config (got: $(tr '\n' ' ' <"$STUB_HADOOP_ARGS" 2>/dev/null))"; fi
sc_t_eq "the record is SUCCEEDED with the run ID and run directory" "\"SUCCEEDED\" \"${RUN_ID}\" \"${RUN_DIR}\"" \
  "$(record_field '.status, .runId, .runDirectory' | tr '\n' ' ' | sed 's/ $//')"
sc_t_eq "the record names the framework yarn" '"yarn"' "$(record_field '.mapreduceFramework')"
sc_t_eq "the record lists exactly the two new applications (the earlier scholarchain-normalize excluded)" \
  "[\"${A2}\",\"${A3}\"]" "$(record_field '.yarnApplicationIds')"
sc_t_eq "the record keeps schema pipeline-stage-record-v2" '"pipeline-stage-record-v2"' "$(record_field '.schemaVersion')"
sc_t_eq "the record names the marker" "\"${MARKER_URI}\"" "$(record_field '.yarnVerificationMarker')"
sc_t_eq "the marker identifies the run" \
  "\"hadoop-yarn-verification-v1\" \"${RUN_ID}\" \"${RUN_DIR}\" \"${SHA}\" \"${CFG_SHA}\" 1 \"exec-1\"" \
  "$(marker_field '.schemaVersion, .runId, .runDirectory, .codeVersion, .configSha256, .attempt, .updatedByExecution' | tr '\n' ' ' | sed 's/ $//')"
sc_t_eq "the marker has one entry per sub-stage, with the application of each RAN sub-stage" \
  "[{\"stage\":\"normalize\",\"outcome\":\"RAN\",\"yarnApplicationIds\":[\"${A2}\"],\"verifiedByExecution\":\"exec-1\"},{\"stage\":\"identifiers\",\"outcome\":\"EMPTY_INPUT\",\"yarnApplicationIds\":[],\"verifiedByExecution\":\"exec-1\"},{\"stage\":\"blocking\",\"outcome\":\"RAN\",\"yarnApplicationIds\":[\"${A3}\"],\"verifiedByExecution\":\"exec-1\"}]" \
  "$(marker_field '.stages')"
sc_t_eq "the record's verifiedSubStages equal the marker's entries" "$(marker_field '.stages')" "$(record_field '.verifiedSubStages')"
sc_t_grep "the step log names the application of each RAN sub-stage" \
  "RAN=2; new SUCCEEDED YARN MAPREDUCE applications: normalize=${A2} blocking=${A3}$" <(printf '%s\n' "$out")
sc_t_grep "the step log names the input records of the RAN sub-stages" 'input records of the RAN sub-stages: normalize=7 blocking=7$' <(printf '%s\n' "$out")
sc_t_eq "yarn is asked twice: all states before, finished states after, MAPREDUCE only" \
  "application -list -appStates ALL -appTypes MAPREDUCE|application -list -appStates FINISHED,FAILED,KILLED -appTypes MAPREDUCE" \
  "$(paste -sd '|' "$STUB_YARN_LOG")"
sc_t_eq "the driver's report is read once, under the run directory" "${RUN_DIR}/reports/pipeline-report.json" "$(paste -sd '|' "$STUB_HADOOP_FS_LOG")"
sc_t_eq "the only AWS calls are two uploads: the marker (SSE-KMS, data key), then the record" \
  "aws s3 cp --only-show-errors --sse aws:kms --sse-kms-key-id ${KMS} *hadoop-marker-out.json ${MARKER_URI}|aws s3 cp --only-show-errors --sse aws:kms --sse-kms-key-id ${KMS} *hadoop.json s3://stub-reports/reports/pipeline/exec-1/hadoop.json" \
  "$(sed -E 's# /[^ ]*/(hadoop-marker-out\.json|hadoop\.json) # *\1 #' "$STUB_LOG" | paste -sd '|')"
run_hadoop "$stage" STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2 STUB_HADOOP_LAG=1
sc_t_eq "the ResourceManager reports FINISHED one listing late: exit 0 after a second listing" "0 3" \
  "${rc} $(wc -l <"$STUB_YARN_LOG" | tr -d ' ')"
sc_t_eq "the late applications are recorded" "[\"${A1}\",\"${A2}\"]" "$(record_field '.yarnApplicationIds')"
run_hadoop "$stage" STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2 STUB_YARN_FAIL_AT=2
sc_t_eq "one failed listing after the job is retried: exit 0 after a second listing" "0 3" \
  "${rc} $(wc -l <"$STUB_YARN_LOG" | tr -d ' ')"

# expect_fail_closed <description> <exit> <failure code> <framework> <message regex> [VAR=value...]:
# the run exits <exit>, the record is FAILED with <failure code> and <framework>, the message
# matches and tells the operator to rerun with a new --attempt, and the marker is as before
# (absent unless KEEP_S3 kept one; never written by a failure).
expect_fail_closed() {
  local d="$1" want_rc="$2" code="$3" fw="$4" re="$5" before
  shift 5
  before="$(if [[ "${KEEP_S3:-0}" == "1" ]]; then marker_state; else echo absent; fi)"
  run_hadoop "$stage" "$@"
  local got
  got="$(record_field '.status, .failure, .mapreduceFramework' | tr '\n' ' ' | sed 's/ $//')"
  if [[ "$rc" -eq "$want_rc" && "$got" == "\"FAILED\" \"${code}\" \"${fw}\"" ]] && grep -Eq -- "$re" <<<"$out" &&
    grep -Eq -- "$RETRY_RE" <<<"$out" && [[ "$(marker_state)" == "$before" ]]; then
    sc_t_pass "${d}: exit ${want_rc}, record FAILED/${code}/${fw}, new --attempt advised, marker unchanged"
  else
    sc_t_fail "${d}: expected exit ${want_rc}, record FAILED/${code}/${fw}, /${re}/, the new --attempt advice and marker ${before} (exit ${rc}, record ${got}, marker $(marker_state))"
    printf '%s\n' "$out"
  fi
}
# ids_ok: the FAILED record carries the run ID and run directory (review finding 1b).
ids_ok() {
  sc_t_eq "$1: the FAILED record carries runId and runDirectory" "\"${RUN_ID}\" \"${RUN_DIR}\"" \
    "$(record_field '.runId, .runDirectory' | tr '\n' ' ' | sed 's/ $//')"
}

echo "== S3: fail closed when MapReduce is not verified on YARN"
expect_fail_closed "LocalJobRunner (RAN printed, no YARN application)" 4 yarn-unverified unverified \
  'reports 2 MapReduce job\(s\) RAN but YARN lists a new SUCCEEDED MAPREDUCE application for only 0 of them \(none named scholarchain-normalize scholarchain-blocking\)' \
  STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=0
ids_ok "LocalJobRunner"
sc_t_eq "the listing after the job is bounded: 1 before + 12 after" 13 "$(wc -l <"$STUB_YARN_LOG" | tr -d ' ')"
sc_t_eq "LocalJobRunner: the record lists no application" '[]' "$(record_field '.yarnApplicationIds')"
sc_t_eq "LocalJobRunner: the driver's report is not read" 0 "$(wc -l <"$STUB_HADOOP_FS_LOG" | tr -d ' ')"
expect_fail_closed "fewer applications than RAN lines" 4 yarn-unverified unverified \
  'for only 1 of them \(none named scholarchain-blocking\)' STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=1
expect_fail_closed "two applications, both under another sub-stage's name" 4 yarn-unverified unverified \
  'for only 1 of them \(none named scholarchain-blocking\)' \
  STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2 STUB_HADOOP_APP_NAME=scholarchain-normalize
expect_fail_closed "a new application whose final state is FAILED" 4 yarn-unverified unverified \
  'reports 1 MapReduce job\(s\) RAN but YARN lists a new SUCCEEDED MAPREDUCE application for only 0' \
  STUB_HADOOP_STAGES="stage normalize: RAN" STUB_HADOOP_SUBMIT=1 STUB_HADOOP_FINAL=FAILED
PRE_APPS="$PRE_ONE" expect_fail_closed "only a scholarchain-normalize application that existed before the job" 4 yarn-unverified unverified \
  'reports 1 MapReduce job\(s\) RAN but YARN lists a new SUCCEEDED MAPREDUCE application for only 0' \
  STUB_HADOOP_STAGES="stage normalize: RAN" STUB_HADOOP_SUBMIT=0
expect_fail_closed "an unrecognised stage status line" 4 bad-stage-line unverified \
  'unrecognised hadoop stage status line: stage normalize: LOCAL' STUB_HADOOP_STAGES="stage normalize: LOCAL" STUB_HADOOP_SUBMIT=1
ids_ok "unrecognised stage line"
expect_fail_closed "a repeated stage status line" 4 bad-stage-line unverified \
  'sub-stage normalize printed more than one status line' STUB_HADOOP_STAGES="stage normalize: RAN;stage normalize: RAN" STUB_HADOOP_SUBMIT=2
expect_fail_closed "no stage status line" 4 no-stage-lines unverified \
  "printed no 'stage <name>: <status>' line" STUB_HADOOP_STAGES="" STUB_HADOOP_SUBMIT=1
expect_fail_closed "every listing after the job fails" 4 yarn-unlisted unverified \
  'could not list YARN applications after the job' STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2 STUB_YARN_FAIL_FROM=2
ids_ok "every listing fails"
expect_fail_closed "a runDir outside run=<runId>/" 4 no-run-dir unverified \
  'printed no well-formed runDir under run=' STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2 \
  STUB_RUN_DIR="s3://stub-curated/curated/hadoop/run=${OTHER_RUN_ID}/snapshot=x"
sc_t_eq "a bad runDir: the record carries the run ID but no run directory" "\"${RUN_ID}\" \"\"" \
  "$(record_field '.runId, .runDirectory' | tr '\n' ' ' | sed 's/ $//')"
expect_fail_closed "the driver fails" 4 driver-failed unverified 'hadoop stage failed \(PipelineDriver exited non-zero' \
  STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=0 STUB_HADOOP_RC=1

echo "== R: reruns of one run ID and the verification marker"
# R1 (review finding 1): execution 1 runs in LocalJobRunner and fails closed; execution 2 with the
# same --attempt gets the same run ID and skips every sub-stage.
run_hadoop "$stage" STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=0
sc_t_eq "R1 execution 1 (LocalJobRunner): exit 4 and no marker" "4 absent" "${rc} $(marker_state)"
KEEP_S3=1 EXEC=exec-2 expect_fail_closed "R1 rerun after an unverified run (all sub-stages skipped)" 4 marker-missing unverified \
  "sub-stage\\(s\\) normalize identifiers blocking were skipped as already complete, but the YARN verification marker ${MARKER_URI} is missing or unreadable" \
  STUB_HADOOP_STAGES="$ALL_SKIPPED" STUB_HADOOP_SUBMIT=0
ids_ok "R1 rerun"
sc_t_eq "R1 rerun: the record is not yarn and lists no application" '"unverified" []' \
  "$(record_field '.mapreduceFramework, .yarnApplicationIds' | tr '\n' ' ' | sed 's/ $//')"
sc_t_eq "R1 rerun: the marker was looked up (one download) and nothing but the record was uploaded" \
  "aws s3 cp --only-show-errors ${MARKER_URI} *hadoop-marker-in.json|aws s3 cp *record*" \
  "$(sed -E -e 's| /[^ ]*/hadoop-marker-in\.json$| *hadoop-marker-in.json|' -e 's|^aws s3 cp --only-show-errors --sse .*/exec-2/hadoop\.json$|aws s3 cp *record*|' "$STUB_LOG" | paste -sd '|')"

# R2: execution 1 verified on YARN; execution 2 (same run ID) skips everything.
run_hadoop "$stage" STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2
sc_t_eq "R2 execution 1 (verified): exit 0 and a marker" "0 yes" "${rc} $([[ -f "$MARKER" ]] && echo yes || echo no)"
KEEP_S3=1 EXEC=exec-2 run_hadoop "$stage" STUB_HADOOP_STAGES="$ALL_SKIPPED" STUB_HADOOP_SUBMIT=0
sc_t_eq "R2 rerun after a verified run: exit 0" 0 "$rc"
[[ "$rc" -eq 0 ]] || printf '%s\n' "$out"
sc_t_eq "R2 rerun: SUCCEEDED, no-job-submitted, no application of its own" '"SUCCEEDED" "no-job-submitted" []' \
  "$(record_field '.status, .mapreduceFramework, .yarnApplicationIds' | tr '\n' ' ' | sed 's/ $//')"
sc_t_eq "R2 rerun: the record carries the marker's application IDs and verifying execution" \
  "[{\"stage\":\"normalize\",\"outcome\":\"RAN\",\"yarnApplicationIds\":[\"${A1}\"],\"verifiedByExecution\":\"exec-1\"},{\"stage\":\"identifiers\",\"outcome\":\"EMPTY_INPUT\",\"yarnApplicationIds\":[],\"verifiedByExecution\":\"exec-1\"},{\"stage\":\"blocking\",\"outcome\":\"RAN\",\"yarnApplicationIds\":[\"${A2}\"],\"verifiedByExecution\":\"exec-1\"}]" \
  "$(record_field '.verifiedSubStages')"
sc_t_eq "R2 rerun: the marker keeps the same entries, now updated by exec-2" "$(record_field '.verifiedSubStages') \"exec-2\"" \
  "$(marker_field '.stages') $(marker_field '.updatedByExecution')"
sc_t_eq "R2 rerun: one YARN listing (before the job) and no report read" "1 0" \
  "$(wc -l <"$STUB_YARN_LOG" | tr -d ' ') $(wc -l <"$STUB_HADOOP_FS_LOG" | tr -d ' ')"
sc_t_grep "R2 rerun: the step log says no job was submitted" 'no MapReduce job was submitted' <(printf '%s\n' "$out")

# R3: partial skip. Execution 1 verifies normalize (RAN) and identifiers (EMPTY_INPUT); execution 2
# skips both and runs blocking on YARN.
run_hadoop "$stage" STUB_HADOOP_STAGES="stage normalize: RAN;stage identifiers: EMPTY_INPUT" STUB_HADOOP_SUBMIT=1
sc_t_eq "R3 execution 1: exit 0" 0 "$rc"
KEEP_S3=1 EXEC=exec-2 run_hadoop "$stage" \
  STUB_HADOOP_STAGES="stage normalize: SKIPPED_ALREADY_COMPLETE;stage identifiers: SKIPPED_ALREADY_COMPLETE;stage blocking: RAN" STUB_HADOOP_SUBMIT=1
sc_t_eq "R3 partial skip (two covered, one RAN on YARN): exit 0" 0 "$rc"
[[ "$rc" -eq 0 ]] || printf '%s\n' "$out"
sc_t_eq "R3: yarn, with only this execution's application" "\"SUCCEEDED\" \"yarn\" [\"${A2}\"]" \
  "$(record_field '.status, .mapreduceFramework, .yarnApplicationIds' | tr '\n' ' ' | sed 's/ $//')"
sc_t_eq "R3: the marker keeps exec-1's entries and adds blocking from exec-2" \
  "[{\"stage\":\"normalize\",\"outcome\":\"RAN\",\"yarnApplicationIds\":[\"${A1}\"],\"verifiedByExecution\":\"exec-1\"},{\"stage\":\"identifiers\",\"outcome\":\"EMPTY_INPUT\",\"yarnApplicationIds\":[],\"verifiedByExecution\":\"exec-1\"},{\"stage\":\"blocking\",\"outcome\":\"RAN\",\"yarnApplicationIds\":[\"${A2}\"],\"verifiedByExecution\":\"exec-2\"}]" \
  "$(marker_field '.stages')"
sc_t_eq "R3: the report check covers the skipped and RAN sub-stages; counters needed for blocking only" \
  "1" "$(grep -c 'input records of the RAN sub-stages: blocking=7$' <<<"$out" || true)"

# R4: a skipped sub-stage that the marker does not cover.
run_hadoop "$stage" STUB_HADOOP_STAGES="stage normalize: RAN" STUB_HADOOP_SUBMIT=1
sc_t_eq "R4 execution 1 (normalize only): exit 0" 0 "$rc"
KEEP_S3=1 EXEC=exec-2 expect_fail_closed "R4 partial skip with an uncovered skipped sub-stage" 4 marker-mismatch unverified \
  'does not verify the skipped sub-stage\(s\) normalize blocking: the marker does not cover the skipped sub-stage\(s\): blocking' \
  STUB_HADOOP_STAGES="stage normalize: SKIPPED_ALREADY_COMPLETE;stage blocking: SKIPPED_ALREADY_COMPLETE;stage teams: RAN" STUB_HADOOP_SUBMIT=1
sc_t_eq "R4: no YARN listing after the job (fails before it)" 1 "$(wc -l <"$STUB_YARN_LOG" | tr -d ' ')"

# R5: markers that must not verify. Each starts from execution 1's good marker, altered by jq.
# r5 <description> <jq filter> <message regex>
r5() {
  run_hadoop "$stage" STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2
  if [[ "$2" == "NOT-JSON" ]]; then printf 'not json' >"$MARKER"; else jq -c "$2" "$MARKER" >"${MARKER}.new" && mv "${MARKER}.new" "$MARKER"; fi
  KEEP_S3=1 EXEC=exec-2 expect_fail_closed "R5 $1" 4 marker-mismatch unverified "$3" STUB_HADOOP_STAGES="$ALL_SKIPPED" STUB_HADOOP_SUBMIT=0
}
r5 "a marker for another run ID" ".runId = \"${OTHER_RUN_ID}\"" "the marker's runId is '${OTHER_RUN_ID}'"
r5 "a marker for another attempt" '.attempt = 2' "the marker's attempt is 2, expected 1"
r5 "a marker for another run directory" '.runDirectory = "s3://elsewhere/x"' "the marker's runDirectory is 's3://elsewhere/x'"
r5 "a marker for another code version" ".codeVersion = \"$(printf 'f%.0s' {1..40})\"" "the marker's codeVersion is"
r5 "a RAN entry without an application ID" '.stages[0].yarnApplicationIds = []' 'marker entry normalize is RAN without a YARN application ID'
r5 "an entry with another outcome" '.stages[1].outcome = "SKIPPED_ALREADY_COMPLETE"' "marker entry identifiers has the outcome 'SKIPPED_ALREADY_COMPLETE'"
r5 "unreadable marker JSON" NOT-JSON 'hadoop-marker-in.json is not readable JSON'

# R6: the marker cannot be published.
run_hadoop "$stage" STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2 STUB_S3_FAIL_MATCH=/hadoop-runs/
sc_t_eq "R6 marker upload fails: exit 5, FAILED/marker-unpublished, no marker" '5 "FAILED" "marker-unpublished" absent' \
  "${rc} $(record_field '.status, .failure' | tr '\n' ' ' | sed 's/ $//') $(marker_state)"
sc_t_grep "R6: the message advises a new --attempt" "could not publish the YARN verification marker .*${RETRY_RE}" <(printf '%s\n' "$out")
sc_t_eq "R6: no Hadoop run directory handed over" "no" "$([[ -e "$ROOT/mnt/scholarchain/exec-1/hadoop-run-dir" ]] && echo yes || echo no)"

echo "== C: job counters of the RAN sub-stages"
expect_fail_closed "C1 empty counters (JobHistory server unavailable)" 4 counters-absent yarn \
  'sub-stage normalize RAN but pipeline-report.json has no scholarchain.normalize INPUT_RECORDS counter above 0 \(0 counters in all\).*JobHistory server' \
  STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2 STUB_REPORT_COUNTERS=empty
ids_ok "C1"
sc_t_eq "C1: the record keeps the verified YARN applications" "[\"${A1}\",\"${A2}\"]" "$(record_field '.yarnApplicationIds')"
expect_fail_closed "C2 zero counters" 4 counters-absent yarn 'sub-stage normalize RAN but .*\(2 counters in all\)' \
  STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2 STUB_REPORT_COUNTERS=zero
expect_fail_closed "C3 only another stage's counter" 4 counters-absent yarn 'sub-stage blocking RAN but .*\(1 counters in all\)' \
  STUB_HADOOP_STAGES="stage blocking: RAN" STUB_HADOOP_SUBMIT=1 STUB_REPORT_COUNTERS=other
expect_fail_closed "C4 unreadable report" 4 counters-unreadable yarn "could not read ${RUN_DIR}/reports/pipeline-report.json" \
  STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2 STUB_FS_FAIL=1
expect_fail_closed "C5 report status differs from stdout" 4 counters-absent yarn \
  "pipeline-report.json lists sub-stage normalize as 'SKIPPED_ALREADY_COMPLETE', but the driver printed RAN" \
  STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2 STUB_REPORT_STATUS=SKIPPED_ALREADY_COMPLETE
expect_fail_closed "C6 report of another run" 4 counters-absent yarn "pipeline-report.json names run '${OTHER_RUN_ID}'" \
  STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2 STUB_REPORT_RUN_ID="$OTHER_RUN_ID"

echo "== S4: no listing before the job, or no python3: no job"
run_hadoop "$stage" STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2 STUB_YARN_FAIL_AT=1
sc_t_eq "the listing before the job fails: exit 3" 3 "$rc"
sc_t_eq "the driver was not started" "no" "$([[ -f "$STUB_HADOOP_ARGS" ]] && echo yes || echo no)"
nopy="$(stage_copy nopy)"
sed -i 's/^    command -v python3 >\/dev\/null 2>&1 ||$/    command -v python3-absent-in-this-test >\/dev\/null 2>\&1 ||/' "$nopy"
if grep -q 'python3-absent-in-this-test' "$nopy"; then
  run_hadoop "$nopy" STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2
  sc_t_eq "no python3: exit 3, no yarn call, the driver not started" "3 0 no" \
    "${rc} $(wc -l <"$STUB_YARN_LOG" | tr -d ' ') $([[ -f "$STUB_HADOOP_ARGS" ]] && echo yes || echo no)"
else
  sc_t_fail "the python3 check line changed; update this test"
fi

echo "== S6: the other stages make no yarn call; the marker prefix is not an execution name"
: >"$STUB_YARN_LOG"
set +e
out="$(bash "$stage" entity-resolution --code-version "$SHA" --attempt 1 --execution exec-2 2>&1)"
rc=$?
set -e
sc_t_eq "entity-resolution without a Hadoop handover: exit 3 (unchanged)" 3 "$rc"
sc_t_eq "entity-resolution makes no yarn call" 0 "$(wc -l <"$STUB_YARN_LOG" | tr -d ' ')"
set +e
out="$(bash "$stage" hadoop --code-version "$SHA" --attempt 1 --execution hadoop-runs 2>&1)"
rc=$?
set -e
sc_t_eq "--execution hadoop-runs: exit 2" 2 "$rc"

echo "== W: the marker is written in one place, after every fail-closed check"
hadoop_case="$(awk '/^  hadoop\)$/ { on = 1 } on && /^  entity-resolution\)$/ { exit } on { print NR ": " $0 }' "$STAGE_SRC")"
# shellcheck disable=SC2016 # literal shell text of the step script in the patterns
uploads="$(grep -c -- '--sse-kms-key-id "\$SCHOLARCHAIN_EMR_DATA_KMS_KEY_ARN" *\\$' <<<"$hadoop_case" || true)"
# shellcheck disable=SC2016 # as above
marker_dst="$(grep -nE '^[0-9]+: +"\$work/hadoop-marker-out\.json" "\$marker_uri"; then$' <<<"$hadoop_case" | sed -E 's/^[0-9]+:([0-9]+): .*/\1/' || true)"
last_fail="$(grep -E '^[0-9]+: .*hadoop_fail_closed ' <<<"$hadoop_case" | tail -n 1 | cut -d: -f1)"
sc_t_eq "the Hadoop stage uploads with SSE-KMS exactly once (the marker; the record is in record())" 1 "$uploads"
if [[ -n "$marker_dst" && -n "$last_fail" && "$marker_dst" -gt "$last_fail" ]]; then
  sc_t_pass "the marker upload (line ${marker_dst}) follows the last hadoop_fail_closed call (line ${last_fail})"
else
  sc_t_fail "the marker upload must follow every hadoop_fail_closed call (upload line '${marker_dst}', last fail line '${last_fail}')"
fi
# shellcheck disable=SC2016 # as above
sc_t_eq "the marker URI is built from the reports bucket, the prefix and the run ID only" 1 \
  "$(grep -cF 'marker_uri="s3://${SCHOLARCHAIN_REPORTS_BUCKET}/${MARKER_PREFIX}/${hadoop_run_id}.json"' "$STAGE_SRC" || true)"

echo "== I: the EMR instance role reads exactly the marker key pattern (infra/terraform/iam.tf, static)"
# iam_marker_violations <iam.tf>: one line per violation in data "aws_iam_policy_document" "emr_ec2":
# the statement ReadHadoopYarnVerificationMarkers must exist once, with exactly the keys sid,
# actions = ["s3:GetObject"] and resources = [<reports bucket>/reports/pipeline/hadoop-runs/run-*.json];
# no other statement may combine an object read (s3:GetObject, s3:*, *) with the reports bucket.
# (The policy document is read only at apply time in a mocked plan, so a terraform test cannot
# assert on its statements; this is a text check of the reviewed source.)
iam_marker_violations() {
  awk '
    /^data "aws_iam_policy_document" "emr_ec2" [{]$/ { doc = 1; next }
    doc && /^}$/ { doc = 0 }
    !doc { next }
    /^  statement [{]$/ { st = 1; sid = ""; keys = ""; act = ""; res = ""; next }
    st && /^  }$/ {
      st = 0
      if (sid == "ReadHadoopYarnVerificationMarkers") {
        n++
        if (keys != " sid actions resources") print "MARKER statement keys:" keys
        if (act != "[\"s3:GetObject\"]") print "MARKER actions: " act
        if (res != "[\"${aws_s3_bucket.data[\"reports\"].arn}/reports/pipeline/hadoop-runs/run-*.json\"]") print "MARKER resources: " res
      } else if ((act ~ /"s3:GetObject"|"s3:\*"|"\*"/) && index(res, "aws_s3_bucket.data[\"reports\"]")) {
        print "OTHER statement " sid " reads the reports bucket"
      }
      next
    }
    st && /^    #/ { next }
    st && /^    [a-z_]+ *=/ {
      k = $1; v = $0; sub(/^    [a-z_]+ *= */, "", v)
      keys = keys " " k
      if (k == "sid") { gsub(/"/, "", v); sid = v } else if (k == "actions") act = v; else if (k == "resources") res = v
      next
    }
    st && /^    [a-z_]+ [{]$/ { keys = keys " " $1 "-block" }
    st && /^      / { if (k == "actions") act = act $0; else if (k == "resources") res = res $0 }
    END { if (n != 1) print "MARKER statements: " n + 0 }
  ' "$1"
}
IAM_TF="${SC_T_REPO}/infra/terraform/iam.tf"
sc_t_eq "iam.tf: one exact marker read statement, and no other reports-bucket object read" "" "$(iam_marker_violations "$IAM_TF")"
iam_mut="${SC_T_TMP}/iam-mutated.tf"
# shellcheck disable=SC2016 # Terraform interpolation text, not shell expansions
sed 's|/reports/pipeline/hadoop-runs/run-\*\.json"\]$|/reports/*"]|' "$IAM_TF" >"$iam_mut"
if ! grep -qF 'hadoop-runs/run-*.json' "$iam_mut"; then
  sc_t_grep "mutation: a marker read widened to reports/* is reported" '^MARKER resources: ' <(iam_marker_violations "$iam_mut")
else
  sc_t_fail "iam mutation (widened resource) not applied; update this test"
fi
sed 's|^    actions   = \["s3:GetObject"\]$|    actions   = ["s3:GetObject", "s3:PutObject"]|' "$IAM_TF" >"$iam_mut"
if grep -qF '"s3:GetObject", "s3:PutObject"' "$iam_mut"; then
  sc_t_grep "mutation: an extra action on the marker statement is reported" '^MARKER actions: ' <(iam_marker_violations "$iam_mut")
else
  sc_t_fail "iam mutation (extra action) not applied; update this test"
fi
# shellcheck disable=SC2016 # Terraform interpolation text, not shell expansions
sed 's|^      "\${aws_s3_bucket.data\["artifacts"\].arn}/config/\*",$|&\n      "${aws_s3_bucket.data["reports"].arn}/reports/*",|' "$IAM_TF" >"$iam_mut"
# shellcheck disable=SC2016 # as above
if grep -qF '"${aws_s3_bucket.data["reports"].arn}/reports/*",' "$iam_mut" && [[ "$(grep -cF '/reports/*",' "$iam_mut")" -ge 2 ]]; then
  sc_t_grep "mutation: a reports-bucket read added to ReadInputsAndArtifacts is reported" '^OTHER statement ReadInputsAndArtifacts reads the reports bucket$' <(iam_marker_violations "$iam_mut")
else
  sc_t_fail "iam mutation (reports read in ReadInputsAndArtifacts) not applied; update this test"
fi

echo "== Z: --split-max-bytes (Phase 15 work order 13, agent-report-20)"
run_hadoop "$stage" STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2
sc_t_eq "Z1 without the option the record's splitMaxBytes is null" "0 null" "${rc} $(record_field '.splitMaxBytes')"
STAGE_ARGS=(--split-max-bytes 33554432)
run_hadoop "$stage" STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2
sc_t_eq "Z2 with --split-max-bytes 33554432: exit 0, record SUCCEEDED with splitMaxBytes 33554432" '0 "SUCCEEDED" 33554432' \
  "${rc} $(record_field '.status') $(record_field '.splitMaxBytes')"
sc_t_eq "Z2 the driver gets the split bound as a third generic option, before --config" \
  "scholarchain.hadoop.pipeline.PipelineDriver -D mapreduce.framework.name=yarn -D mapreduce.application.classpath=${EMR_NODE_MR_CP} -D mapreduce.input.fileinputformat.split.maxsize=33554432 --config " \
  "$( [[ -f "$STUB_HADOOP_ARGS" ]] && head -n 8 "$STUB_HADOOP_ARGS" | tr '\n' ' ')"
run_hadoop "$stage" STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=0
sc_t_eq "Z3 a fail-closed record carries splitMaxBytes too" '4 "FAILED" 33554432' \
  "${rc} $(record_field '.status') $(record_field '.splitMaxBytes')"
for bad in 1048576 268435457 32m 033554432; do
  STAGE_ARGS=(--split-max-bytes "$bad")
  run_hadoop "$stage" STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2
  if [[ "$rc" -eq 2 && ! -f "$STUB_HADOOP_ARGS" ]]; then
    sc_t_pass "Z4 --split-max-bytes ${bad} is refused (exit 2) before the driver"
  else
    sc_t_fail "Z4 --split-max-bytes ${bad} is refused (exit 2) before the driver (got ${rc})"
  fi
done
STAGE_ARGS=()
set +e
z_out="$(bash "$stage" spark --code-version "$SHA" --attempt 1 --execution exec-1 --split-max-bytes 33554432 2>&1)"
z_rc=$?
set -e
sc_t_eq "Z5 --split-max-bytes on another stage is a usage error" "2" "$z_rc"
sc_t_grep "Z5 ... naming the option's stage" 'split-max-bytes is a hadoop option' <(printf '%s\n' "$z_out")
z_m="${SC_T_TMP}/mz.sh"
# shellcheck disable=SC2016 # literal shell text of the step script
sed 's#^    \[\[ -z "\$split_max_bytes" \]\] || split_opts=(.*$#    split_opts=()#' "$stage" >"$z_m"
if ! grep -q 'split_opts=(-D' "$z_m"; then
  STAGE_ARGS=(--split-max-bytes 33554432)
  run_hadoop "$z_m" STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2
  STAGE_ARGS=()
  if ! grep -qx -- '-D' <(sed -n '6p' "$STUB_HADOOP_ARGS" 2>/dev/null); then
    sc_t_pass "MZ without the -D split option the Z2 driver check bites"
  else
    sc_t_fail "MZ without the -D split option the driver still got a third -D"
  fi
else
  sc_t_fail "MZ not applied (the split option line changed; update this test)"
fi

echo "== G: signals in the Hadoop stage (Phase 15 work order 22, review finding 6)"
# sig_hadoop <script> [VAR=value...]: the Hadoop stage in the background (through a launcher that
# restores the default SIGINT disposition), SIGTERM once the hung stub wrote $STUB_PIDFILE (at most
# 15 s), then wait. Sets rc, out, RECORD and SIG_SECONDS.
sig_hadoop() {
  local script="$1" i pid t0
  shift
  rm -rf "$ROOT/mnt/scholarchain" "$STUB_S3_DIR" "$STUB_PIDFILE"
  mkdir -p "$ROOT/mnt/scholarchain" "$STUB_S3_DIR"
  : >"$STUB_YARN_DB"
  : >"$STUB_YARN_LOG"
  : >"$STUB_LOG"
  RECORD="${STUB_S3_DIR}/stub-reports/reports/pipeline/exec-1/hadoop.json"
  env "$@" python3 -I -S -c 'import os, signal, sys; signal.signal(signal.SIGINT, signal.SIG_DFL); os.execvp(sys.argv[1], sys.argv[1:])' \
    bash "$script" hadoop --code-version "$SHA" --attempt 1 --execution exec-1 >"${SC_T_TMP}/sig-hadoop.out" 2>&1 &
  pid=$!
  for ((i = 0; i < 150; i++)); do
    [[ ! -s "$STUB_PIDFILE" ]] || break
    sleep 0.1
  done
  t0=$SECONDS
  kill -s TERM "$pid" 2>/dev/null || true
  set +e
  wait "$pid"
  rc=$?
  set -e
  SIG_SECONDS=$((SECONDS - t0))
  out="$(cat "${SC_T_TMP}/sig-hadoop.out")"
}
# stub_gone: the hung stub (its process ID in $STUB_PIDFILE) no longer runs (checked for up to 3 s).
stub_gone() {
  local p i
  p="$(cat "$STUB_PIDFILE" 2>/dev/null || true)"
  [[ "$p" =~ ^[0-9]+$ ]] || return 1
  for ((i = 0; i < 30; i++)); do
    kill -0 "$p" 2>/dev/null || return 0
    sleep 0.1
  done
  return 1
}
sig_hadoop "$stage" STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2 STUB_HADOOP_HANG=30
sc_t_eq "G1 SIGTERM while PipelineDriver runs: exit 143, FAILED, failure signal, signal TERM, exitStatus 143" \
  '143 "FAILED" "signal" "TERM" 143' "${rc} $(record_field '.status, .failure, .signal, .exitStatus' | paste -sd ' ')"
sc_t_eq "G1 ... the Hadoop members: framework unverified, no application IDs yet, splitMaxBytes null, no run ID yet" \
  '"unverified" [] null ""' "$(record_field '.mapreduceFramework, .yarnApplicationIds, .splitMaxBytes, .runId' | paste -sd ' ')"
if ((SIG_SECONDS <= 8)); then sc_t_pass "G1 ... within 8 s (${SIG_SECONDS} s)"; else sc_t_fail "G1 ... within 8 s (took ${SIG_SECONDS} s)"; fi
if stub_gone; then sc_t_pass "G1 ... the driver was stopped"; else sc_t_fail "G1 ... the driver was stopped"; fi
sc_t_eq "G1 ... no verification marker" absent "$(marker_state)"
sig_hadoop "$stage" STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2 STUB_YARN_HANG_AT=2
sc_t_eq "G2 SIGTERM during the YARN listing after the job (review finding 2): exit 143, FAILED, signal TERM, the run ID already known" \
  "143 \"FAILED\" \"signal\" \"TERM\" \"${RUN_ID}\" \"unverified\"" \
  "${rc} $(record_field '.status, .failure, .signal, .runId, .mapreduceFramework' | paste -sd ' ')"
if ((SIG_SECONDS <= 8)); then sc_t_pass "G2 ... within 8 s (${SIG_SECONDS} s; the listing would hang 30 s)"; else sc_t_fail "G2 ... within 8 s (took ${SIG_SECONDS} s)"; fi
if stub_gone; then sc_t_pass "G2 ... the yarn client was stopped"; else sc_t_fail "G2 ... the yarn client was stopped"; fi

echo "== M mutations of the private copy (each check must bite)"
# mutate <name> <sed script> <fixed text that must be gone (or present when prefixed with +)>: a
# mutated copy; prints its path, or nothing when the mutation did not apply.
mutate() {
  local m
  m="$(stage_copy "$1")"
  sed -i "$2" "$m"
  if [[ "$3" == +* ]]; then grep -qF -- "${3#+}" "$m" || return 0; else ! grep -qF -- "$3" "$m" || return 0; fi
  printf '%s' "$m"
}

# shellcheck disable=SC1003 # the trailing backslash is literal text of the step script
m="$(mutate m1 '/^        -D mapreduce\.framework\.name=yarn \\$/d' 'mapreduce.framework.name=yarn \')"
if [[ -n "$m" ]]; then
  run_hadoop "$m" STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2
  if dash_d_ok; then sc_t_fail "M1 without the -D option the S1 check still passes"; else sc_t_pass "M1 without the -D option the S1 check fails"; fi
else
  sc_t_fail "M1 not applied (the -D line of the hadoop invocation changed; update this test)"
fi

# shellcheck disable=SC2016 # literal shell text of the step script in the sed script
m="$(mutate m2 's/^      if \[\[ \${#missing\[@\]} -gt 0 \]\]; then$/      if false; then/' '+      if false; then')"
if [[ -n "$m" ]]; then
  run_hadoop "$m" STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=0
  if [[ "$rc" -ne 4 ]]; then sc_t_pass "M2 with the YARN comparison disabled the LocalJobRunner case no longer fails closed (exit ${rc})"; else sc_t_fail "M2 with the YARN comparison disabled the LocalJobRunner case still exits 4"; fi
else
  sc_t_fail "M2 not applied (the YARN comparison line changed; update this test)"
fi

# shellcheck disable=SC2016 # $1 is awk text in the step script, not a shell expansion
m="$(mutate m3 's/ \&\& !(\$1 in seen) \&\& / \&\& /' '!($1 in seen)')"
if [[ -n "$m" ]]; then
  PRE_APPS="$PRE_ONE" run_hadoop "$m" STUB_HADOOP_STAGES="stage normalize: RAN" STUB_HADOOP_SUBMIT=0
  if [[ "$rc" -ne 4 ]]; then sc_t_pass "M3 without the before/after exclusion a pre-existing application satisfies the check (exit ${rc})"; else sc_t_fail "M3 without the before/after exclusion the pre-existing case still exits 4"; fi
else
  sc_t_fail "M3 not applied (the exclusion in the awk program changed; update this test)"
fi

m="$(mutate m4 's/^YARN_POLL_ATTEMPTS=12$/YARN_POLL_ATTEMPTS=1/' '+YARN_POLL_ATTEMPTS=1')"
if [[ -n "$m" ]]; then
  run_hadoop "$m" STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2 STUB_HADOOP_LAG=1
  if [[ "$rc" -ne 0 ]]; then sc_t_pass "M4 without the repeated listing the late-FINISHED case fails (exit ${rc})"; else sc_t_fail "M4 without the repeated listing the late-FINISHED case still passes"; fi
else
  sc_t_fail "M4 not applied (the YARN_POLL_ATTEMPTS line changed; update this test)"
fi

# M5 disables both layers that refuse a skipped sub-stage without a covering marker entry: the
# marker check, and the guard of the marker build that would refuse the missing entry later. M5b
# disables only the marker check: the build guard still fails closed (defence in depth).
# shellcheck disable=SC2016 # as above
m5_check='s/^    if \[\[ \${#skipped\[@\]} -gt 0 \]\]; then$/    if false; then/'
# shellcheck disable=SC2016 # as above
m="$(mutate m5 "${m5_check}; s/^      \\[\\[ -n \"\\\$e\" \\]\\] ||\$/      true ||/" '[[ -n "$e" ]] ||')"
if [[ -n "$m" ]] && grep -qx '    if false; then' "$m"; then
  run_hadoop "$m" STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=0
  KEEP_S3=1 EXEC=exec-2 run_hadoop "$m" STUB_HADOOP_STAGES="$ALL_SKIPPED" STUB_HADOOP_SUBMIT=0
  if [[ "$rc" -ne 4 ]]; then sc_t_pass "M5 with the marker check and build guard disabled the R1 rerun after an unverified run no longer fails closed (exit ${rc}, record $(record_field '.status'))"; else sc_t_fail "M5 with the marker check and build guard disabled the R1 rerun still exits 4"; fi
else
  sc_t_fail "M5 not applied (the skipped-sub-stage marker check or the build guard changed; update this test)"
fi
m="$(mutate m5b "$m5_check" '+    if false; then')"
if [[ -n "$m" ]]; then
  run_hadoop "$m" STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=0
  KEEP_S3=1 EXEC=exec-2 run_hadoop "$m" STUB_HADOOP_STAGES="$ALL_SKIPPED" STUB_HADOOP_SUBMIT=0
  sc_t_eq "M5b with only the marker check disabled the build guard still fails closed (no marker written)" \
    '4 "FAILED" "marker-unbuildable" absent' "${rc} $(record_field '.status, .failure' | tr '\n' ' ' | sed 's/ $//') $(marker_state)"
else
  sc_t_fail "M5b not applied (the skipped-sub-stage marker check line changed; update this test)"
fi

# m_r5 <name> <sed script> <gone text> <jq filter> <description>: in a mutated copy, the R5 marker
# altered by <jq filter> is accepted (the rerun exits 0), so the R5 check bites.
m_r5() {
  local m
  m="$(mutate "$1" "$2" "$3")"
  if [[ -z "$m" ]]; then
    sc_t_fail "${1^^} not applied (${5}; update this test)"
    return 0
  fi
  run_hadoop "$m" STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2
  jq -c "$4" "$MARKER" >"${MARKER}.new" && mv "${MARKER}.new" "$MARKER"
  KEEP_S3=1 EXEC=exec-2 run_hadoop "$m" STUB_HADOOP_STAGES="$ALL_SKIPPED" STUB_HADOOP_SUBMIT=0
  if [[ "$rc" -eq 0 ]]; then sc_t_pass "${1^^} without ${5} the altered marker is accepted (exit 0), so R5 bites"; else sc_t_fail "${1^^} without ${5} the altered marker is still refused (exit ${rc}); R5 would not bite"; fi
}
m_r5 m6 's/^        if o == "RAN" and not ids:$/        if False:/' 'if o == "RAN" and not ids:' '.stages[0].yarnApplicationIds = []' "the RAN-needs-an-application-ID rule"
m_r5 m7 '/^        "runId": run_id,$/d' '"runId": run_id,' ".runId = \"${OTHER_RUN_ID}\"" "the marker's runId binding"

m="$(mutate m8 's/^        if total <= 0:$/        if False:/' 'if total <= 0:')"
if [[ -n "$m" ]]; then
  run_hadoop "$m" STUB_HADOOP_STAGES="$TWO_RAN" STUB_HADOOP_SUBMIT=2 STUB_REPORT_COUNTERS=empty
  if [[ "$rc" -eq 0 ]]; then sc_t_pass "M8 without the counter rule the C1 empty-counters case passes (exit 0), so C bites"; else sc_t_fail "M8 without the counter rule the C1 case still exits ${rc}"; fi
else
  sc_t_fail "M8 not applied (the counter rule changed; update this test)"
fi

sc_t_done "test-emr-stage-script"
