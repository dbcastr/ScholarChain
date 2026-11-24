#!/usr/bin/env bash
# Offline self-test of the EMR-provided S3 classpath of infra/emr/steps/scholarchain-stage.sh
# (Phase 14 repairs 22 and 23). Owner: infra-engineer. Pipeline run p14-sample-05 failed in the
# Hadoop stage about 3 s after PipelineDriver started: FileSystem.get(s3://...) threw
# NoClassDefFoundError software/amazon/awssdk/core/exception/SdkException, because the `hadoop`
# launcher of the Spark-only release emr-spark-8.1.0 had the S3A connector but not the AWS SDK v2
# on its classpath. The step script takes the jar paths EMR sets for its S3 connector from
# spark.driver.extraClassPath / spark.executor.extraClassPath of /etc/spark/conf/spark-defaults.conf,
# and checks the client side against `hadoop classpath --glob` (repair 23).
#
# The step script runs in a private copy whose node paths are rewritten to a temporary root
# (lib/emr-node.sh writes a modelled node: spark-defaults.conf, mapred-site.xml, yarn-site.xml,
# hadoop-env.sh and zip files that stand for the EMR jars). The stubs model class loading: the stub
# `hadoop classpath --glob` prints the node's effective client classpath (lib/emr-node.sh
# emr_node_effective_cp: Hadoop's own jars, then HADOOP_CLASSPATH as hadoop-env.sh leaves it); every
# other stub `hadoop` call fails with a NoClassDefFoundError unless that effective classpath
# provides SdkException, S3AFileSystem and S3Client; and the stub driver fails like a MapReduce task
# unless its -D mapreduce.application.classpath value provides SdkException and S3Client. Stub
# `yarn`, `java` and `spark-submit` are written here; `aws` is the harness stub (uploads land in a
# temporary directory). No AWS call, no network, no repository path written. The step script is not
# a gated operational script.
#
#   K1 hadoop stage: the driver runs with HADOOP_CLASSPATH = the job jar followed by exactly the
#      spark.driver.extraClassPath entries (blank and repeated entries dropped), and with
#      -D mapreduce.framework.name=yarn -D mapreduce.application.classpath=<mapred-site value>,<the
#      spark.executor.extraClassPath entries>; `hadoop classpath --glob` (the client probe) and
#      `hadoop fs -cat` of the report get the driver entries; the stage succeeds; the step log names
#      the jars holding the three client classes and the two container classes, and prints the
#      aux-services and JobHistory diagnostic.
#   K2 mapred-site.xml without the property, or absent: Hadoop's default is the base.
#   K3 fail before any YARN call (exit 3, record FAILED/s3-classpath, driver never started): the
#      property marked final; spark-defaults.conf absent; spark.executor.extraClassPath absent; the
#      SDK on no driver-list entry; the SDK on no executor-list entry (the message lists the node's
#      jars that hold it, as for the driver list: review 27 finding 1); (A) a driver or executor
#      list with only the SDK core and not the S3 service module (S3Client named, the bundle jar
#      listed); (B) a hadoop-env.sh that replaces HADOOP_CLASSPATH (the message says so); no
#      S3AFileSystem on the node; `hadoop classpath --glob` failing; an entry with a space; an
#      executor entry holding <CPS> (the strict shape stays on Spark-derived entries).
#   K4 entity-resolution stage: every `hadoop fs` call (-copyToLocal, -mkdir, -copyFromLocal, and
#      the -test of the published run manifest, repair 25) gets the driver entries and the stage
#      succeeds; with the SDK missing it fails with exit 3 after only the `hadoop classpath --glob`
#      probe.
#   K5 Spark stage: it runs without spark-defaults.conf and passes no HADOOP_CLASSPATH to
#      spark-submit; the only added argument is --master yarn (repair 25). Its Java runtime checks
#      are in test-emr-stage-jvm.sh; here `java` on PATH is the fixture's Java 8 stub JVM, as on the
#      node of p14-sample-06.
#   K6 mapred-site base forms (review 27 finding 3): the colon form and the <CPS> form pass and are
#      kept verbatim at the front of the -D value; a base entry that is a plain path on the node
#      counts for the container probe (the SDK only there and not on the executor list passes).
#   K7 (Phase 14 repair 24, review 28 finding 2) `hadoop classpath --glob` printing a banner line
#      and a blank line before the classpath and a blank line after it on stdout, and noise on
#      stderr: K1 still passes (the last non-empty stdout line is probed).
#   K8 (review 28 finding 1) an effective client classpath line longer than 131072 bytes (Linux
#      MAX_ARG_STRLEN; the test checks that this kernel refuses it as one argv string): the stage
#      succeeds when the classes are present, because the probed list goes through a file.
#   K9 (review 28 risk d) the warning-only S3AFileSystem container diagnostic: found through a
#      plain-path yarn.application.classpath entry, and a warning (exit 0) when only $VAR entries.
#   M  mutations of the private copy; each must make a check above fail: Ma the driver's
#      HADOOP_CLASSPATH back to the job jar only (reproduces p14-sample-05: driver-failed with the
#      NoClassDefFoundError), Mb the -D mapreduce.application.classpath option removed (the
#      containers fail), Mc the export for the `hadoop fs` calls removed (the entity-resolution copy
#      fails), Md the client probe disabled (K3 no longer exits 3), Me the final check removed (K3
#      no longer exits 3), Mf S3Client dropped from the client probe (A: driver-failed at runtime),
#      Mg S3Client dropped from the container probe (A: the tasks fail at runtime), Mh the client
#      probe run on the configured list instead of `hadoop classpath --glob` (B: driver-failed at
#      runtime), Mi the strict shape applied to the mapred-site base (K6: exit 3), Mj the diagnostic
#      jar list removed from the container-probe message (K3 executor message no longer matches),
#      Mk the plain-path mapred-site entries left out of the container probe (K6: exit 3), Ml the
#      probed list passed as one argv string again (K8: exit 3 with the probe's own E2BIG reason and
#      exit 126), Mo Ml plus every probe failure taken as a missing class (the misdiagnosis "provides
#      no SdkException ... hadoop-env.sh" of review 28 returns), Mn the last-non-empty-line filter
#      replaced by `head -n 1` (K7: the banner is probed, exit 3).
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
# shellcheck source=scripts/tests/lib/emr-node.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/emr-node.sh"
sc_t_isolate
sc_t_tmp
unset HADOOP_CLASSPATH JAVA_HOME

STAGE_SRC="${SC_T_REPO}/infra/emr/steps/scholarchain-stage.sh"
ROOT="${SC_T_TMP}/root"
BIN="${SC_T_TMP}/bin"
SHA="0123456789abcdef0123456789abcdef01234567"
CFG_SHA="$(printf '%064d' 0 | tr 0 b)"
KMS="arn:aws:kms:us-east-1:111122223333:key/00000000-0000-4000-8000-000000000000"
RUN_ID="run-$(printf 'a%.0s' {1..64})"
ER_RUN_ID="run-$(printf 'e%.0s' {1..64})"
SPARK_RUN_ID="run-$(printf 'f%.0s' {1..64})"
RUN_DIR="s3://stub-curated/curated/hadoop/run=${RUN_ID}/snapshot=x"
SDK_CLASS="software/amazon/awssdk/core/exception/SdkException.class"
S3_CLASS="software/amazon/awssdk/services/s3/S3Client.class"
S3A_CLASS="org/apache/hadoop/fs/s3a/S3AFileSystem.class"
mkdir -p "$ROOT/etc/scholarchain" "$ROOT/opt/scholarchain/lib" "$ROOT/mnt/scholarchain" "$BIN"
printf '%s\n' "$SHA" >"$ROOT/etc/scholarchain/code-version"
printf '%s\n' "$CFG_SHA" >"$ROOT/etc/scholarchain/config-sha256"
printf 'schemaVersion: test\n' >"$ROOT/etc/scholarchain/scholarchain-config.yaml"
{
  echo 'SCHOLARCHAIN_CURATED_BUCKET=stub-curated'
  echo 'SCHOLARCHAIN_GRAPH_BUCKET=stub-graph'
  echo 'SCHOLARCHAIN_REPORTS_BUCKET=stub-reports'
  echo "SCHOLARCHAIN_EMR_DATA_KMS_KEY_ARN=${KMS}"
} >"$ROOT/etc/scholarchain/pipeline.env"

# re <text>: the text as an extended regex that matches it literally.
re() { printf '%s' "$1" | sed 's/[][\.*^$+?(){}|]/\\&/g'; }

# stage_copy <name>: a private copy with the scholarchain and node paths under $ROOT and the YARN
# poll interval 0; prints its path.
stage_copy() {
  local dst="${SC_T_TMP}/$1.sh"
  sed -e "s|/etc/scholarchain|${ROOT}/etc/scholarchain|g" \
    -e "s|/opt/scholarchain|${ROOT}/opt/scholarchain|g" \
    -e "s|/mnt/scholarchain|${ROOT}/mnt/scholarchain|g" \
    -e 's/^YARN_POLL_SECONDS=5$/YARN_POLL_SECONDS=0/' "$STAGE_SRC" >"$dst"
  emr_node_paths_sed "$ROOT" "$dst"
  printf '%s' "$dst"
}

# Stub hadoop. Every call appends "<HADOOP_CLASSPATH>|<arguments, space-separated>" to
# $STUB_HCALLS. `classpath --glob` prints the node's effective client classpath (fails with
# STUB_HADOOP_CLASSPATH_RC != 0; with STUB_CLASSPATH_NOISE set it first prints a banner line and a
# blank line on stdout and a warning on stderr, and a blank line after the classpath). Like the JVM of p14-sample-05, any other call fails with a
# NoClassDefFoundError naming the first of SdkException, S3AFileSystem, S3Client that the effective
# client classpath lacks (exit 1). `fs -cat` prints the driver's report (one RAN sub-stage with its
# counter), `fs -copyToLocal SRC DST` writes DST/export.txt, `fs -mkdir`, `fs -copyFromLocal` and
# `fs -test` succeed. `envvars` prints JAVA_HOME=$STUB_HADOOP_JAVA_HOME (repair 25; the real
# launcher prints it from its shell environment without a JVM). Otherwise (the driver): its arguments go one per line to $STUB_HADOOP_ARGS; unless the
# entries of the -D mapreduce.application.classpath value (split at `,`, `:` and <CPS>, as the
# NodeManager builds the container classpath) provide SdkException and S3Client it fails like a
# MapReduce task attempt (exit 1); else it adds a SUCCEEDED MAPREDUCE application
# scholarchain-normalize to $STUB_YARN_DB and prints runId=, runDir= and the stage line.
cat >"$BIN/hadoop" <<'STUB'
#!/usr/bin/env bash
set -euo pipefail
source "$STUB_EMR_NODE_LIB"
sdk="software/amazon/awssdk/core/exception/SdkException.class"
s3="software/amazon/awssdk/services/s3/S3Client.class"
s3a="org/apache/hadoop/fs/s3a/S3AFileSystem.class"
( IFS=' '; printf '%s|%s\n' "${HADOOP_CLASSPATH:-}" "$*" ) >>"$STUB_HCALLS"
if [[ "${1:-}" == "envvars" && $# -eq 1 ]]; then
  # The launcher's computed environment (shell only, no JVM, so no class is needed).
  printf "JAVA_HOME='%s'\nHADOOP_COMMON_HOME='/usr/lib/hadoop'\nHADOOP_CONF_DIR='/etc/hadoop/conf'\n" "$STUB_HADOOP_JAVA_HOME"
  exit 0
fi
if [[ "${1:-}" == "classpath" ]]; then
  [[ "${2:-}" == "--glob" && $# -eq 2 ]] || { echo "stub hadoop: unexpected classpath call: $*" >&2; exit 254; }
  [[ "${STUB_HADOOP_CLASSPATH_RC:-0}" == "0" ]] || { echo "Error: stub classpath failure requested" >&2; exit 1; }
  if [[ -n "${STUB_CLASSPATH_NOISE:-}" ]]; then
    echo 'SLF4J: Class path contains multiple SLF4J bindings (stub banner on stdout)'
    echo ''
    echo 'WARNING: HADOOP_PREFIX has been replaced by HADOOP_HOME (stub noise on stderr)' >&2
  fi
  emr_node_effective_cp "$STUB_EMR_ROOT"
  [[ -z "${STUB_CLASSPATH_NOISE:-}" ]] || echo ''
  exit 0
fi
if ! missing="$(emr_node_effective_cp "$STUB_EMR_ROOT" | emr_node_missing_class ':' "$sdk" "$s3a" "$s3")"; then
  echo "Exception in thread \"main\" java.lang.NoClassDefFoundError: ${missing%.class}" >&2
  echo '        at org.apache.hadoop.fs.FileSystem.getFileSystemClass(FileSystem.java:3624)' >&2
  exit 1
fi
if [[ "${1:-}" == "fs" ]]; then
  case "${2:-}" in
    -cat)
      printf '{"schemaVersion":"hadoop-pipeline-report-v1","runId":"%s","stages":[{"stage":"normalize","status":"RAN","counters":{"scholarchain.normalize/dblp.INPUT_RECORDS":7}}]}\n' "$STUB_RUN_ID" ;;
    -copyToLocal) printf 'x\n' >"${4%/}/export.txt" ;;
    -mkdir | -copyFromLocal | -test) ;;
    *) echo "stub hadoop: unexpected fs call: $*" >&2; exit 254 ;;
  esac
  exit 0
fi
printf '%s\n' "$@" >"$STUB_HADOOP_ARGS"
mr=""
prev=""
for a in "$@"; do
  [[ "$prev" == "-D" && "$a" == mapreduce.application.classpath=* ]] && mr="${a#mapreduce.application.classpath=}"
  prev="$a"
done
if ! missing="$(printf '%s' "$mr" | emr_node_missing_class ',|:|<CPS>' "$sdk" "$s3")"; then
  echo "Error: java.lang.NoClassDefFoundError: ${missing%.class} (task attempt_1763337600000_0001_m_000000_0)" >&2
  echo "Job job_1763337600000_0001 failed with state FAILED" >&2
  exit 1
fi
n="$(wc -l <"$STUB_YARN_DB")"
printf 'application_1763337600000_%04d\tscholarchain-normalize\tMAPREDUCE\tFINISHED\tSUCCEEDED\n' $((n + 1)) >>"$STUB_YARN_DB"
echo "runId=${STUB_RUN_ID}"
echo "runDir=s3://stub-curated/curated/hadoop/run=${STUB_RUN_ID}/snapshot=x"
echo "stage normalize: RAN"
STUB

# Stub yarn: `yarn application -list -appStates S -appTypes T` from $STUB_YARN_DB (Hadoop 3 layout);
# every call is counted in $STUB_YARN_LOG.
cat >"$BIN/yarn" <<'STUB'
#!/usr/bin/env bash
set -euo pipefail
printf '%s\n' "$*" >>"$STUB_YARN_LOG"
states="${4:-}"
printf '%30s\t%20s\t%20s\t%10s\t%10s\t%18s\t%18s\t%15s\t%35s\n' Application-Id Application-Name Application-Type User Queue State Final-State Progress Tracking-URL
awk -F'\t' -v s=",${states}," '(s == ",ALL," || index(s, "," $4 ",")) && $3 == "MAPREDUCE"' "$STUB_YARN_DB" |
  while IFS=$'\t' read -r id name type state final; do
    printf '%30s\t%20s\t%20s\t%10s\t%10s\t%18s\t%18s\t%15s\t%35s\n' "$id" "$name" "$type" hadoop default "$state" "$final" 100% "http://stub:19888/x"
  done
STUB

# java on PATH: the fixture's Java 8 stub JVM (lib/emr-node.sh), as on the emr-spark-8.1.0 primary
# node of p14-sample-06; the stage must run ResolveCli on the Hadoop JVM instead (Phase 14 repair
# 25, test-emr-stage-jvm.sh).
ln -s "${ROOT}/usr/lib/jvm/java-1.8.0-amazon-corretto.x86_64/bin/java" "$BIN/java"
emr_node_fixture "$ROOT"

# Stub spark-submit (lib/emr-node.sh): models bin/spark-class and logs its HADOOP_CLASSPATH.
emr_node_spark_submit "$BIN/spark-submit"
chmod 0755 "$BIN/hadoop" "$BIN/yarn"
export PATH="${BIN}:${PATH}"
sc_t_eq "hadoop resolves to this test's stub" "${BIN}/hadoop" "$(command -v hadoop)"
sc_t_eq "java resolves to this test's stub" "${BIN}/java" "$(command -v java)"
sc_t_eq "spark-submit resolves to this test's stub" "${BIN}/spark-submit" "$(command -v spark-submit)"
sc_t_eq "aws still resolves to the harness stub" "${SC_T_STUBS}/aws" "$(command -v aws)"

export STUB_LOG="${SC_T_TMP}/aws-calls.log" STUB_S3_DIR="${SC_T_TMP}/s3" STUB_RUN_ID="$RUN_ID"
export STUB_ER_RUN_ID="$ER_RUN_ID" STUB_SPARK_RUN_ID="$SPARK_RUN_ID"
export STUB_HADOOP_ARGS="${SC_T_TMP}/hadoop.args" STUB_YARN_DB="${SC_T_TMP}/yarn.db" STUB_YARN_LOG="${SC_T_TMP}/yarn.log"
export STUB_HCALLS="${SC_T_TMP}/hadoop-calls.log" STUB_EMR_NODE_LIB="${SC_T_REPO}/scripts/tests/lib/emr-node.sh"
export STUB_EMR_ROOT="$ROOT" STUB_HADOOP_JAVA_HOME="${ROOT}/usr/lib/jvm/java-17-amazon-corretto.x86_64"
export STUB_SPARK_SUBMIT_ENV="${SC_T_TMP}/spark-submit.env" STUB_SPARK_RUNNER="${SC_T_TMP}/spark-runner.log"

# run_stage <script> <stage> [<fixture variant>...]: a fresh node (lib/emr-node.sh) and a fresh
# stub world, then one stage; sets rc, out and RECORD. For entity-resolution and spark the Hadoop
# (and ER) handover files are written first.
run_stage() {
  local script="$1" st="$2"
  shift 2
  emr_node_fixture "$ROOT" "$@"
  rm -rf "$ROOT/mnt/scholarchain" "$STUB_S3_DIR"
  mkdir -p "$ROOT/mnt/scholarchain/exec-1" "$STUB_S3_DIR"
  : >"$STUB_YARN_DB"
  : >"$STUB_YARN_LOG"
  : >"$STUB_HCALLS"
  : >"$STUB_LOG"
  rm -f "$STUB_HADOOP_ARGS"
  if [[ "$st" != "hadoop" ]]; then
    printf '%s\n' "$RUN_DIR" >"$ROOT/mnt/scholarchain/exec-1/hadoop-run-dir"
    printf 's3://stub-curated/curated/entity-resolution/run=%s\n' "$ER_RUN_ID" >"$ROOT/mnt/scholarchain/exec-1/er-run-dir"
  fi
  RECORD="${STUB_S3_DIR}/stub-reports/reports/pipeline/exec-1/${st}.json"
  set +e
  out="$(bash "$script" "$st" --code-version "$SHA" --attempt 1 --execution exec-1 2>&1)"
  rc=$?
  set -e
}
record_field() { if [[ -f "$RECORD" ]]; then jq -c "$1" "$RECORD"; else echo "(none)"; fi; }
# calls_cp <argument prefix>: the HADOOP_CLASSPATH of each stub hadoop call whose arguments start
# with the prefix, one per line.
calls_cp() { awk -F'|' -v p="$1" 'index($2, p) == 1 { print $1 }' "$STUB_HCALLS"; }

stage="$(stage_copy real)"
echo "== the private copy"
sc_t_eq "the copy differs from the repository script only in the rewritten paths and the poll interval" "" \
  "$(diff <(sed -e "s|${ROOT}||g" -e 's/^YARN_POLL_SECONDS=0$/YARN_POLL_SECONDS=5/' "$stage") "$STAGE_SRC" || true)"
sc_t_eq "the node paths of the copy are under the test root" \
  "SPARK_DEFAULTS=${ROOT}/etc/spark/conf/spark-defaults.conf HADOOP_CONF=${ROOT}/etc/hadoop/conf" \
  "$(grep -E '^(SPARK_DEFAULTS|HADOOP_CONF)=' "$stage" | tr '\n' ' ' | sed 's/ $//')"

echo "== K1: hadoop stage with the EMR-provided S3 classpath"
run_stage "$stage" hadoop
sc_t_eq "K1 exit 0, record SUCCEEDED" '0 "SUCCEEDED"' "${rc} $(record_field '.status')"
[[ "$rc" -eq 0 ]] || printf '%s\n' "$out"
sc_t_eq "K1 the client probe runs 'hadoop classpath --glob' with HADOOP_CLASSPATH = the spark.driver.extraClassPath entries" \
  "$EMR_NODE_CLIENT_CP" "$(calls_cp 'classpath --glob')"
sc_t_eq "K1 the driver's HADOOP_CLASSPATH is the job jar, then exactly the spark.driver.extraClassPath entries" \
  "${ROOT}/opt/scholarchain/lib/hadoop.jar:${EMR_NODE_CLIENT_CP}" "$(calls_cp scholarchain.hadoop.pipeline.PipelineDriver)"
sc_t_eq "K1 the driver's arguments: framework yarn, then the container classpath, then --config" \
  "scholarchain.hadoop.pipeline.PipelineDriver|-D|mapreduce.framework.name=yarn|-D|mapreduce.application.classpath=${EMR_NODE_MR_CP}|--config" \
  "$(head -n 6 "$STUB_HADOOP_ARGS" 2>/dev/null | paste -sd '|')"
sc_t_eq "K1 'hadoop fs -cat' of the report gets the spark.driver.extraClassPath entries" "$EMR_NODE_CLIENT_CP" "$(calls_cp 'fs -cat')"
RE_K1_CLIENT="hadoop: S3 classes on the hadoop client classpath \\(hadoop classpath --glob, HADOOP_CLASSPATH = spark.driver.extraClassPath\\): SdkException.class=$(re "$EMR_NODE_SDK_JAR") S3Client.class=$(re "$EMR_NODE_SDK_JAR") S3AFileSystem.class=$(re "${ROOT}/usr/lib/hadoop/hadoop-aws.jar")$"
sc_t_grep "K1 the step log names the jars of the three client classes on the effective client classpath" \
  "$RE_K1_CLIENT" <(printf '%s\n' "$out")
S3A_DIAG='hadoop: S3AFileSystem for the MapReduce containers \(diagnostic, not enforced\): '
sc_t_grep "K1 the step log prints the S3AFileSystem container diagnostic (found on the executor list)" \
  "${S3A_DIAG}on the container list plus the plain-path yarn.application.classpath entries \\(yarn-site set\\): S3AFileSystem.class=$(re "${ROOT}/usr/lib/hadoop/hadoop-aws.jar")$" \
  <(printf '%s\n' "$out")
sc_t_grep "K1 the step log names the jars of the two container classes" \
  "hadoop: MapReduce container classpath \\(mapred-site set, then spark.executor.extraClassPath; on this node: SdkException.class=$(re "$EMR_NODE_SDK_JAR") S3Client.class=$(re "$EMR_NODE_SDK_JAR")\\): " \
  <(printf '%s\n' "$out")
sc_t_grep "K1 the step log prints the shuffle and JobHistory diagnostic" \
  '^==> \[scholarchain-stage\] hadoop: node configuration \(diagnostic, not enforced\): yarn.nodemanager.aux-services=\[set mapreduce_shuffle,spark_shuffle\] mapreduce.jobhistory.address=\[set ip-10-0-0-1.ec2.internal:10020\]$' \
  <(printf '%s\n' "$out")

echo "== K2: mapred-site.xml without the property, or absent: Hadoop's default as the base"
for v in mapred-unset mapred-absent; do
  run_stage "$stage" hadoop "$v"
  sc_t_eq "K2 ${v}: exit 0" 0 "$rc"
  sc_t_eq "K2 ${v}: the container classpath starts with Hadoop's default" \
    "mapreduce.application.classpath=${EMR_NODE_MR_CP}" "$(sed -n 5p "$STUB_HADOOP_ARGS" 2>/dev/null)"
  sc_t_eq "K2 ${v}: that base is Hadoop's documented default" "$EMR_NODE_MR_DEFAULT" \
    "$(sed -n 5p "$STUB_HADOOP_ARGS" 2>/dev/null | sed 's/^mapreduce\.application\.classpath=//' | cut -d, -f1-2)"
done

# preflight_ok <regex>: true when the last run exited 3 with record FAILED/s3-classpath, made no
# YARN call, never started the driver, and its output matches the regex.
preflight_ok() {
  local got
  got="$(record_field '.status, .failure, .mapreduceFramework' | tr '\n' ' ' | sed 's/ $//')"
  [[ "$rc" -eq 3 && "$got" == '"FAILED" "s3-classpath" "unverified"' && ! -s "$STUB_YARN_LOG" && ! -f "$STUB_HADOOP_ARGS" ]] &&
    grep -Eq -- "$1" <<<"$out"
}
# expect_preflight <description> <message regex> <variant>...: preflight_ok after a Hadoop stage.
expect_preflight() {
  local d="$1" re="$2"
  shift 2
  run_stage "$stage" hadoop "$@"
  if preflight_ok "$re"; then
    sc_t_pass "K3 ${d}: exit 3, FAILED/s3-classpath, no YARN call, no driver"
  else
    sc_t_fail "K3 ${d}: expected exit 3, FAILED/s3-classpath, no YARN call, no driver and /${re}/ (exit ${rc}, record $(record_field '.failure'), yarn calls $(wc -l <"$STUB_YARN_LOG" | tr -d ' '), driver $([[ -f "$STUB_HADOOP_ARGS" ]] && echo started || echo no))"
    printf '%s\n' "$out"
  fi
}
CLIENT_MSG='the hadoop client classpath \(hadoop classpath --glob with HADOOP_CLASSPATH = spark.driver.extraClassPath\) provides no'
CTR_MSG='the MapReduce container classpath \(spark.executor.extraClassPath and the plain-path mapreduce.application.classpath entries, checked on this node\) provides no'
DIAG='jars on this node that provide it \(diagnostic\):'
# The K3 expectations that mutations Mj re-check.
RE_NO_SDK_EXECUTOR="${CTR_MSG} $(re "$SDK_CLASS"), so the MapReduce containers could not open s3:// paths; ${DIAG} $(re "$EMR_NODE_SDK_JAR") $(re "$EMR_NODE_SDK_CORE_JAR"); no job was started"
RE_CORE_EXECUTOR="${CTR_MSG} $(re "$S3_CLASS"), so the MapReduce containers could not open s3:// paths; ${DIAG} $(re "$EMR_NODE_SDK_JAR"); no job was started"
echo "== K3: fail before any YARN call"
expect_preflight "mapreduce.application.classpath final" 'marks mapreduce.application.classpath final' mapred-final
expect_preflight "spark-defaults.conf absent" 'spark-defaults.conf is not readable \(FileNotFoundError\)' no-spark-defaults
expect_preflight "spark.executor.extraClassPath absent" \
  'does not set spark.executor.extraClassPath \(classpath keys present: spark.driver.extraClassPath\)' no-executor
expect_preflight "the SDK on no spark.driver.extraClassPath entry (no hadoop-env.sh hint: the driver list lacks it too)" \
  "${CLIENT_MSG} $(re "$SDK_CLASS"), so the hadoop client cannot open s3:// paths; ${DIAG} $(re "$EMR_NODE_SDK_JAR") $(re "$EMR_NODE_SDK_CORE_JAR"); no job was started" no-sdk-driver
expect_preflight "the SDK on no spark.executor.extraClassPath entry: the message lists the node's jars that hold it" \
  "$RE_NO_SDK_EXECUTOR" no-sdk-executor
expect_preflight "(A) the driver list holds only the SDK core, not the S3 service module" \
  "${CLIENT_MSG} $(re "$S3_CLASS"), so the hadoop client cannot open s3:// paths; ${DIAG} $(re "$EMR_NODE_SDK_JAR"); no job was started" sdk-core-driver
expect_preflight "(A) the executor list holds only the SDK core, not the S3 service module" \
  "$RE_CORE_EXECUTOR" sdk-core-executor
expect_preflight "(B) hadoop-env.sh replaces HADOOP_CLASSPATH" \
  "${CLIENT_MSG} $(re "$SDK_CLASS"), so the hadoop client cannot open s3:// paths; spark.driver.extraClassPath does hold it, so $(re "${ROOT}/etc/hadoop/conf/hadoop-env.sh") probably replaces HADOOP_CLASSPATH instead of appending to it; ${DIAG} $(re "$EMR_NODE_SDK_JAR")" \
  hadoop-env-clobber
expect_preflight "no S3AFileSystem on the node" \
  "${CLIENT_MSG} $(re "$S3A_CLASS"), so the hadoop client cannot open s3:// paths; ${DIAG} none \\([0-9]+ jars scanned\\); no job was started" no-s3a
export STUB_HADOOP_CLASSPATH_RC=1
expect_preflight "'hadoop classpath --glob' fails" \
  'could not print the hadoop client classpath \(hadoop classpath --glob failed or timed out: Error: stub classpath failure requested \)'
unset STUB_HADOOP_CLASSPATH_RC
expect_preflight "an entry with a space" "classpath entry '.*/with space/\\*' does not have a plain path shape" bad-entry
expect_preflight "an executor entry holding <CPS> (strict shape on Spark-derived entries)" \
  "spark.executor.extraClassPath: classpath entry '.*/a<CPS>b/\\*' does not have a plain path shape" cps-in-executor

echo "== K4: entity-resolution stage"
run_stage "$stage" entity-resolution
sc_t_eq "K4 exit 0, record SUCCEEDED" '0 "SUCCEEDED"' "${rc} $(record_field '.status')"
[[ "$rc" -eq 0 ]] || printf '%s\n' "$out"
sc_t_eq "K4 every hadoop fs call (copyToLocal, mkdir, copyFromLocal, test) gets the spark.driver.extraClassPath entries" \
  "fs -copyToLocal ${EMR_NODE_CLIENT_CP}|fs -mkdir ${EMR_NODE_CLIENT_CP}|fs -copyFromLocal ${EMR_NODE_CLIENT_CP}|fs -test ${EMR_NODE_CLIENT_CP}" \
  "$(awk -F'|' '$1 != "java" { split($2, a, " "); if (a[1] == "fs") print a[1] " " a[2] " " $1 }' "$STUB_HCALLS" | paste -sd '|')"
run_stage "$stage" entity-resolution no-sdk-driver
sc_t_eq "K4 SDK missing: exit 3, record FAILED, only the 'hadoop classpath --glob' probe ran (no fs or java call)" \
  '3 "FAILED" classpath --glob' "${rc} $(record_field '.status') $(awk -F'|' '{ print $2 }' "$STUB_HCALLS" | paste -sd ',')"

echo "== K5: Spark stage unchanged (spark-submit applies the Spark properties itself)"
run_stage "$stage" spark no-spark-defaults
sc_t_eq "K5 without spark-defaults.conf the Spark stage still runs: exit 0, SUCCEEDED" '0 "SUCCEEDED"' "${rc} $(record_field '.status')"
[[ "$rc" -eq 0 ]] || printf '%s\n' "$out"
sc_t_eq "K5 spark-submit gets no HADOOP_CLASSPATH from the script; the only added argument is --master yarn (repair 25)" \
  "spark-submit||--master yarn --deploy-mode client --class scholarchain.spark.cli.GraphAnalyticsJob ${ROOT}/opt/scholarchain/lib/spark-analytics.jar --config" \
  "$(grep '^spark-submit|' "$STUB_HCALLS" | cut -d' ' -f1-8)"

echo "== K6: mapred-site base forms (colon, <CPS>) and plain-path base entries"
# shellcheck disable=SC2016 # literal $HADOOP_MAPRED_HOME
declare -A K6_FRONT=(
  [mapred-colon]='$HADOOP_MAPRED_HOME/share/hadoop/mapreduce/*:$HADOOP_MAPRED_HOME/share/hadoop/mapreduce/lib/*,'
  [mapred-cps]='$HADOOP_MAPRED_HOME/share/hadoop/mapreduce/*<CPS>$HADOOP_MAPRED_HOME/share/hadoop/mapreduce/lib/*,'
)
for v in mapred-colon mapred-cps; do
  run_stage "$stage" hadoop "$v"
  sc_t_eq "K6 ${v}: exit 0, record SUCCEEDED" '0 "SUCCEEDED"' "${rc} $(record_field '.status')"
  [[ "$rc" -eq 0 ]] || printf '%s\n' "$out"
  sc_t_eq "K6 ${v}: the -D value is the base as written, then the executor entries" \
    "mapreduce.application.classpath=${EMR_NODE_MR_CP}" "$(sed -n 5p "$STUB_HADOOP_ARGS" 2>/dev/null)"
  front="$(sed -n 5p "$STUB_HADOOP_ARGS" 2>/dev/null | sed 's/^mapreduce\.application\.classpath=//')"
  sc_t_eq "K6 ${v}: the base entry keeps its separator form" "${K6_FRONT[$v]}" "${front:0:${#K6_FRONT[$v]}}"
done
run_stage "$stage" hadoop no-sdk-executor mapred-sdk
sc_t_eq "K6 the SDK only in a plain-path mapred-site base entry (not on the executor list): exit 0" \
  '0 "SUCCEEDED"' "${rc} $(record_field '.status')"
[[ "$rc" -eq 0 ]] || printf '%s\n' "$out"

echo "== K7: 'hadoop classpath --glob' with a banner and blank lines on stdout and noise on stderr"
export STUB_CLASSPATH_NOISE=1
run_stage "$stage" hadoop
unset STUB_CLASSPATH_NOISE
sc_t_eq "K7 exit 0, record SUCCEEDED" '0 "SUCCEEDED"' "${rc} $(record_field '.status')"
[[ "$rc" -eq 0 ]] || printf '%s\n' "$out"
sc_t_grep "K7 the client probe used the classpath line (the last non-empty stdout line), not the banner" \
  "$RE_K1_CLIENT" <(printf '%s\n' "$out")
sc_t_grep "K7 the stub's stderr noise went to the error file, not into the probed classpath" \
  'WARNING: HADOOP_PREFIX has been replaced by HADOOP_HOME \(stub noise on stderr\)' "$ROOT/mnt/scholarchain/exec-1/hadoop-classpath.err"

echo "== K8: an effective client classpath line longer than 131072 bytes (Linux MAX_ARG_STRLEN)"
emr_node_fixture "$ROOT" long-cp
long_line="$(HADOOP_CLASSPATH="$EMR_NODE_CLIENT_CP" emr_node_effective_cp "$ROOT")"
if ((${#long_line} > 131072)); then
  sc_t_pass "K8 the modelled 'hadoop classpath --glob' line is ${#long_line} bytes, over 131072"
else
  sc_t_fail "K8 the modelled 'hadoop classpath --glob' line is only ${#long_line} bytes"
fi
if python3 -I -S -c 'pass' "$long_line" 2>/dev/null; then
  sc_t_fail "K8 this kernel accepted the line as one argv string, so K8 and Ml prove nothing here"
else
  sc_t_pass "K8 this kernel refuses the line as one argv string (E2BIG), so passing it by file matters"
fi
run_stage "$stage" hadoop long-cp
sc_t_eq "K8 exit 0, record SUCCEEDED (the classes are present)" '0 "SUCCEEDED"' "${rc} $(record_field '.status')"
[[ "$rc" -eq 0 ]] || printf '%s\n' "$out" | cut -c 1-600
sc_t_grep "K8 the step log names the jars of the three client classes" "$RE_K1_CLIENT" <(printf '%s\n' "$out")

echo "== K9: S3AFileSystem container diagnostic (warning-only, never a failure)"
run_stage "$stage" hadoop no-aws-executor
sc_t_eq "K9 hadoop-aws.jar not on the executor list: exit 0, record SUCCEEDED" '0 "SUCCEEDED"' "${rc} $(record_field '.status')"
sc_t_grep "K9 found through the plain-path yarn.application.classpath entry" \
  "${S3A_DIAG}on the container list plus the plain-path yarn.application.classpath entries \\(yarn-site set\\): S3AFileSystem.class=$(re "${ROOT}/usr/lib/hadoop/hadoop-aws.jar")$" \
  <(printf '%s\n' "$out")
run_stage "$stage" hadoop no-aws-executor yarn-cp-vars
sc_t_eq "K9 yarn.application.classpath with only \$VAR entries: still exit 0, record SUCCEEDED" '0 "SUCCEEDED"' "${rc} $(record_field '.status')"
sc_t_grep "K9 ... and the diagnostic warns without failing" \
  "${S3A_DIAG}WARNING not on the container list plus the plain-path yarn.application.classpath entries \\(yarn-site set\\); entries with \\\$VAR or \\{\\{VAR\\}\\} were not checked" \
  <(printf '%s\n' "$out")

echo "== M mutations of the private copy (each check must bite)"
# mutate <name> <sed script> <fixed text that must be gone>: a mutated copy; prints its path, or
# nothing when the mutation did not apply.
mutate() {
  local m
  m="$(stage_copy "$1")"
  sed -i "$2" "$m"
  ! grep -qF -- "$3" "$m" || return 0
  printf '%s' "$m"
}

# shellcheck disable=SC2016 # literal shell text of the step script
m="$(mutate ma 's|HADOOP_CLASSPATH="\$LIB/hadoop.jar:\${S3_CLIENT_CP}" hadoop|HADOOP_CLASSPATH="$LIB/hadoop.jar" hadoop|' 'hadoop.jar:${S3_CLIENT_CP}')"
if [[ -n "$m" ]]; then
  run_stage "$m" hadoop
  if [[ "$rc" -eq 4 && "$(record_field '.failure')" == '"driver-failed"' ]] && grep -q 'NoClassDefFoundError: software/amazon/awssdk/core/exception/SdkException' <<<"$out"; then
    sc_t_pass "Ma the driver without the S3 classpath reproduces p14-sample-05 (exit 4, driver-failed, NoClassDefFoundError), so K1 bites"
  else
    sc_t_fail "Ma the driver without the S3 classpath did not fail like p14-sample-05 (exit ${rc}, failure $(record_field '.failure'))"
  fi
else
  sc_t_fail "Ma not applied (the driver's HADOOP_CLASSPATH changed; update this test)"
fi

# shellcheck disable=SC2016,SC1003 # literal shell text and a trailing backslash of the step script
m="$(mutate mb '/^        -D "mapreduce\.application\.classpath=\${MR_APP_CP}" \\$/d' 'mapreduce.application.classpath=${MR_APP_CP}')"
if [[ -n "$m" ]]; then
  run_stage "$m" hadoop
  if [[ "$rc" -eq 4 ]] && grep -q 'task attempt_' <<<"$out"; then
    sc_t_pass "Mb without the container classpath option the MapReduce tasks fail (exit 4), so K1 bites"
  else
    sc_t_fail "Mb without the container classpath option the stage did not fail in the tasks (exit ${rc})"
  fi
else
  sc_t_fail "Mb not applied (the -D mapreduce.application.classpath line changed; update this test)"
fi

# shellcheck disable=SC2016 # literal shell text of the step script
m="$(mutate mc '/^  export HADOOP_CLASSPATH="\$S3_CLIENT_CP"$/d' 'export HADOOP_CLASSPATH="$S3_CLIENT_CP"')"
if [[ -n "$m" ]]; then
  run_stage "$m" entity-resolution
  er_rc="$rc"
  run_stage "$m" hadoop
  if [[ "$er_rc" -eq 4 && "$rc" -eq 4 && "$(record_field '.failure')" == '"counters-unreadable"' ]]; then
    sc_t_pass "Mc without the export the entity-resolution copy fails (exit 4) and the report read fails (counters-unreadable), so K1 and K4 bite"
  else
    sc_t_fail "Mc without the export: entity-resolution exit ${er_rc}, hadoop exit ${rc} failure $(record_field '.failure')"
  fi
else
  sc_t_fail "Mc not applied (the HADOOP_CLASSPATH export changed; update this test)"
fi

# shellcheck disable=SC2016 # literal shell text of the step script
m="$(mutate md 's/^  probe_classes "\$eff" "\${CLIENT_PROBE_CLASSES\[@\]}" || prc=\$?$/  prc=0/' 'probe_classes "$eff"')"
if [[ -n "$m" ]]; then
  run_stage "$m" hadoop no-sdk-driver
  if [[ "$rc" -eq 4 && "$(record_field '.failure')" == '"driver-failed"' ]] && grep -q 'NoClassDefFoundError' <<<"$out"; then
    sc_t_pass "Md without the client probe the missing SDK reaches the driver and fails there (exit 4, driver-failed), so K3 bites"
  else
    sc_t_fail "Md without the client probe: expected exit 4 driver-failed with the NoClassDefFoundError (exit ${rc}, failure $(record_field '.failure'))"
  fi
else
  sc_t_fail "Md not applied (the client probe line changed; update this test)"
fi

m="$(mutate me 's/^    final) s3_classpath_fail .*$/    final) ;;/' 'final) s3_classpath_fail')"
if [[ -n "$m" ]]; then
  run_stage "$m" hadoop mapred-final
  if [[ "$rc" -ne 3 ]]; then sc_t_pass "Me without the final check a final mapreduce.application.classpath is no longer refused (exit ${rc}), so K3 bites"; else sc_t_fail "Me without the final check the case still exits 3"; fi
else
  sc_t_fail "Me not applied (the final check changed; update this test)"
fi

# shellcheck disable=SC2016 # literal shell text of the step script
m="$(mutate mf 's/^CLIENT_PROBE_CLASSES=("\$SDK_PROBE_CLASS" "\$S3_PROBE_CLASS" "\$S3A_PROBE_CLASS")$/CLIENT_PROBE_CLASSES=("$SDK_PROBE_CLASS" "$S3A_PROBE_CLASS")/' 'CLIENT_PROBE_CLASSES=("$SDK_PROBE_CLASS" "$S3_PROBE_CLASS"')"
if [[ -n "$m" ]]; then
  run_stage "$m" hadoop sdk-core-driver
  if [[ "$rc" -eq 4 && "$(record_field '.failure')" == '"driver-failed"' ]] && grep -q 'NoClassDefFoundError: software/amazon/awssdk/services/s3/S3Client' <<<"$out"; then
    sc_t_pass "Mf without S3Client in the client probe a core-only driver list passes the preflight and fails at runtime (exit 4, driver-failed), so K3 (A) bites"
  else
    sc_t_fail "Mf without S3Client in the client probe: expected exit 4 driver-failed with NoClassDefFoundError S3Client (exit ${rc}, failure $(record_field '.failure'))"
  fi
else
  sc_t_fail "Mf not applied (CLIENT_PROBE_CLASSES changed; update this test)"
fi

# shellcheck disable=SC2016 # literal shell text of the step script
m="$(mutate mg 's/^CONTAINER_PROBE_CLASSES=("\$SDK_PROBE_CLASS" "\$S3_PROBE_CLASS")$/CONTAINER_PROBE_CLASSES=("$SDK_PROBE_CLASS")/' 'CONTAINER_PROBE_CLASSES=("$SDK_PROBE_CLASS" "$S3_PROBE_CLASS")')"
if [[ -n "$m" ]]; then
  run_stage "$m" hadoop sdk-core-executor
  if [[ "$rc" -eq 4 ]] && grep -q 'NoClassDefFoundError: software/amazon/awssdk/services/s3/S3Client (task attempt_' <<<"$out"; then
    sc_t_pass "Mg without S3Client in the container probe a core-only executor list passes the preflight and the tasks fail (exit 4), so K3 (A) bites"
  else
    sc_t_fail "Mg without S3Client in the container probe: expected exit 4 with the task NoClassDefFoundError S3Client (exit ${rc}, failure $(record_field '.failure'))"
  fi
else
  sc_t_fail "Mg not applied (CONTAINER_PROBE_CLASSES changed; update this test)"
fi

# shellcheck disable=SC2016 # literal shell text of the step script
m="$(mutate mh 's/^  if ! eff="\$(HADOOP_CLASSPATH="\$S3_CLIENT_CP" timeout 120 hadoop classpath --glob .*; then$/  if ! eff="$S3_CLIENT_CP"; then/' 'timeout 120 hadoop classpath --glob')"
if [[ -n "$m" ]]; then
  run_stage "$m" hadoop hadoop-env-clobber
  if [[ "$rc" -eq 4 && "$(record_field '.failure')" == '"driver-failed"' ]] && grep -q 'NoClassDefFoundError: software/amazon/awssdk/core/exception/SdkException' <<<"$out"; then
    sc_t_pass "Mh with the client probe on the configured list a clobbering hadoop-env.sh passes the preflight and fails at runtime (exit 4, driver-failed), so K3 (B) bites"
  else
    sc_t_fail "Mh with the client probe on the configured list: expected exit 4 driver-failed (exit ${rc}, failure $(record_field '.failure'))"
  fi
else
  sc_t_fail "Mh not applied (the hadoop classpath --glob line changed; update this test)"
fi

m="$(mutate mi 's/^    out = entries(sys.argv\[2\], ",", BASE_ENTRY)$/    out = entries(sys.argv[2], ",")/' 'out = entries(sys.argv[2], ",", BASE_ENTRY)')"
if [[ -n "$m" ]]; then
  mi_rcs=""
  for v in mapred-colon mapred-cps; do
    run_stage "$m" hadoop "$v"
    if preflight_ok "mapreduce.application.classpath: classpath entry .* does not have a plain path shape"; then mi_rcs="${mi_rcs}3"; else mi_rcs="${mi_rcs}x"; fi
  done
  if [[ "$mi_rcs" == "33" ]]; then
    sc_t_pass "Mi with the strict shape on the mapred-site base the colon and <CPS> forms exit 3 again, so K6 bites"
  else
    sc_t_fail "Mi with the strict shape on the mapred-site base: expected exit 3 for both forms (${mi_rcs})"
  fi
else
  sc_t_fail "Mi not applied (the mrcp base line changed; update this test)"
fi

# shellcheck disable=SC2016 # literal shell text of the step script
m="$(mutate mj '/the MapReduce container classpath (/s/; jars on this node that provide it (diagnostic): \$(node_jars "\$PROBE_MISSING")//' 'containers could not open s3:// paths; jars on this node')"
if [[ -n "$m" ]]; then
  mj=""
  run_stage "$m" hadoop no-sdk-executor
  if [[ "$rc" -eq 3 ]] && ! preflight_ok "$RE_NO_SDK_EXECUTOR"; then mj="${mj}y"; else mj="${mj}n"; fi
  run_stage "$m" hadoop sdk-core-executor
  if [[ "$rc" -eq 3 ]] && ! preflight_ok "$RE_CORE_EXECUTOR"; then mj="${mj}y"; else mj="${mj}n"; fi
  if [[ "$mj" == "yy" ]]; then
    sc_t_pass "Mj without the diagnostic jar list in the container-probe message the K3 executor-list expectations no longer match, so they bite"
  else
    sc_t_fail "Mj without the diagnostic jar list the K3 executor-list expectations still match (${mj})"
  fi
else
  sc_t_fail "Mj not applied (the container-probe message changed; update this test)"
fi

# shellcheck disable=SC2016 # literal shell text of the step script
m="$(mutate mk 's/^  ctr_cp="\${executor_cp}\${base_paths:+:\${base_paths}}"$/  ctr_cp="${executor_cp}"/' 'base_paths:+:')"
if [[ -n "$m" ]]; then
  run_stage "$m" hadoop no-sdk-executor mapred-sdk
  if preflight_ok "${CTR_MSG} $(re "$SDK_CLASS")"; then
    sc_t_pass "Mk without the plain-path mapred-site entries in the container probe the SDK-only-in-base case exits 3, so K6 bites"
  else
    sc_t_fail "Mk without the plain-path mapred-site entries in the container probe: expected exit 3 (exit ${rc})"
  fi
else
  sc_t_fail "Mk not applied (the container probe list changed; update this test)"
fi

# Ml: the probed list back to one argv string (the state reviewed in review 28 finding 1).
# shellcheck disable=SC2016 # literal shell text of the step script
ML_SED='s/^    text = read_text(sys.argv\[3\])$/    text = sys.argv[3]/;s/^  cp_tool probe "\$2" "\$work\/probe-classpath.list"$/  cp_tool probe "$2" "$1"/'
# shellcheck disable=SC2016 # literal shell text of the step script
m="$(mutate ml "$ML_SED" 'cp_tool probe "$2" "$work/probe-classpath.list"')"
if [[ -n "$m" ]] && grep -qx '    text = sys.argv\[3\]' "$m"; then
  run_stage "$m" hadoop long-cp
  if preflight_ok 'could not probe the hadoop client classpath \(hadoop classpath --glob with HADOOP_CLASSPATH = spark.driver.extraClassPath, [0-9]+ bytes\): the probe for SdkException.class failed with exit 126: .*Argument list too long' &&
    ! grep -q 'provides no' <<<"$out"; then
    sc_t_pass "Ml with the list passed as one argv string the long line fails (exit 3, the probe's own E2BIG reason and exit 126, not 'provides no'), so K8 bites"
  else
    sc_t_fail "Ml with the list passed as one argv string: expected exit 3 naming exit 126 and 'Argument list too long' (exit ${rc})"
    printf '%s\n' "$out" | cut -c 1-600
  fi
else
  sc_t_fail "Ml not applied (the probe list passing changed; update this test)"
fi

# Mo: Ml plus every probe failure taken as a missing class (the misdiagnosis of review 28).
# shellcheck disable=SC2016 # literal shell text of the step script
m="$(mutate mo "${ML_SED};"'s/^      if \[\[ "\$rc" -eq 1 && "\$out" == "no entry provides \${cls}" \]\]; then$/      if true; then/' '"no entry provides ${cls}"')"
if [[ -n "$m" ]] && grep -qx '    text = sys.argv\[3\]' "$m"; then
  run_stage "$m" hadoop long-cp
  if [[ "$rc" -eq 3 ]] && grep -q "provides no ${SDK_CLASS}.*hadoop-env.sh probably replaces" <<<"$out"; then
    sc_t_pass "Mo without the probe-error branch the E2BIG failure is misreported as a missing SdkException blaming hadoop-env.sh, so the Ml expectation bites"
  else
    sc_t_fail "Mo without the probe-error branch: expected the misdiagnosis 'provides no SdkException ... hadoop-env.sh' (exit ${rc})"
  fi
else
  sc_t_fail "Mo not applied (the probe-error branch changed; update this test)"
fi

# Mn: the "last non-empty stdout line" filter replaced by the first line.
# shellcheck disable=SC2016 # literal shell text of the step script
m="$(mutate mn "s/awk 'NF { l = \\\$0 } END { print l }'/head -n 1/" "awk 'NF { l = \$0 } END { print l }'")"
if [[ -n "$m" ]]; then
  export STUB_CLASSPATH_NOISE=1
  run_stage "$m" hadoop
  unset STUB_CLASSPATH_NOISE
  if preflight_ok "${CLIENT_MSG} $(re "$SDK_CLASS")"; then
    sc_t_pass "Mn with the first stdout line instead of the last non-empty one the banner is probed (exit 3, provides no SdkException), so K7 bites"
  else
    sc_t_fail "Mn with the first stdout line: expected exit 3 'provides no SdkException' (exit ${rc})"
  fi
else
  sc_t_fail "Mn not applied (the classpath line filter changed; update this test)"
fi

sc_t_done "test-emr-stage-classpath"
