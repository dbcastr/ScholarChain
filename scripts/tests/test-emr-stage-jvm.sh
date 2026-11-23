#!/usr/bin/env bash
# shellcheck disable=SC2016 # bites evaluates its single-quoted conditions later; jq and sed text is literal
# Offline self-test of the Java runtime selection, the failure codes, the entity-resolution
# publication and the Spark launch of infra/emr/steps/scholarchain-stage.sh (Phase 14 repair 25).
# Owner: infra-engineer. Pipeline run p14-sample-06 failed in the entity-resolution stage with
# "UnsupportedClassVersionError: scholarchain/er/pipeline/ResolveCli has been compiled by a more
# recent version of the Java Runtime (class file version 61.0), this version of the Java Runtime
# only recognizes class file versions up to 52.0": the stage ran the bare `java` on PATH (Java 8 on
# the emr-spark-8.1.0 primary node) while the `hadoop` launcher had run PipelineDriver on Java 17.
#
# The step script runs in a private copy whose absolute paths are rewritten to a temporary root
# (lib/emr-node.sh writes the modelled node: stub JVMs for Java 8, 17 and 21 under
# <root>/usr/lib/jvm that load a main class only up to their class file version and otherwise fail
# exactly like the JVM of p14-sample-06; job jars with real class file headers; spark-env.sh;
# spark-defaults.conf; core-site.xml). `java` on PATH is the Java 8 stub. The stub `hadoop` here
# answers `envvars` (JAVA_HOME=$STUB_HADOOP_JAVA_HOME, as the launcher prints it after
# hadoop-env.sh), `classpath --glob`, and `fs -copyToLocal/-mkdir/-copyFromLocal/-test` against a
# temporary directory that plays S3 (a directory copied into an existing directory lands under its
# own name, as in Hadoop's FsShell). spark-submit is the lib/emr-node.sh stub that models
# bin/spark-class (sources spark-env.sh with set -a, then runs $JAVA_HOME/bin/java or the java on
# PATH). `aws` is the harness stub (records land in the same temporary S3 directory). No AWS call,
# no network, no repository path written. The step script is not a gated operational script.
#
#   J1 Java 8 on PATH, Java 17 configured for Hadoop: the ER stage runs ResolveCli on the Hadoop JVM
#      (never on the java on PATH), succeeds, and records jvm {javaSource hadoop-envvars,
#      javaClassVersion 61, jarClassVersion 61}; the check ignores a multi-release entry and a
#      dependency class outside scholarchain/ at version 65. With `hadoop envvars` failing, a
#      JAVA_HOME in the step environment is used (javaSource step-environment).
#   J2 no Java 17 for the job: Hadoop configured with Java 8; no JAVA_HOME anywhere (the java on
#      PATH, Java 8); JAVA_HOME naming a home that is not installed; a JVM that cannot report its
#      version; a scholarchain/ class at version 65 (the package maximum, not only the main class):
#      exit 3, FAILED/java-runtime, ResolveCli never started, the Hadoop export never copied, the
#      message lists the JVM directories.
#   J3 an unreadable jar class header or no main class: exit 3, FAILED/jar-invalid.
#   J4 ER failure codes: missing-input, s3-classpath, input-copy-failed, resolve-failed (exitStatus
#      and a sanitized failureExcerpt: quoted text, e-mail address and token value redacted),
#      no-run-id (no run-manifest.json), publish-failed; every record is JSON with schema v2.
#   J5 ER publication: the run lands at curated/entity-resolution/run=<id>/ with run-manifest.json
#      at that prefix, the run directory in the record ends with that prefix.
#   J6 Spark: spark-submit gets --master yarn --deploy-mode client and JAVA_HOME=<Hadoop JVM>;
#      spark-env.sh with Java 17, without JAVA_HOME, absent, or with Java 21 passes (Java 21 is
#      recorded with javaSource spark-env); spark-env.sh with Java 8 fails before spark-submit
#      (java-runtime); spark.executorEnv.JAVA_HOME of Java 8 fails (java-runtime); Java 17
#      appMaster/executor homes pass; a non-path executor value only warns; fs.defaultFS is printed.
#   J7 Spark failure codes: missing-input, spark-submit-failed (exitStatus, excerpt with the job's
#      exception), no-run-id, run-dir-mismatch (with runId).
#   J8 record consumers: the expressions of scripts/run-bounded-pipeline.sh (stageRunIds and
#      outputLocations.stages, checked to be still in that script) parse ER and Spark FAILED and
#      SUCCEEDED records; the success records carry what the state machine's CheckStageRecords
#      reads; no command in the step script runs the bare `java`.
#   J9 stage sizing (Phase 15 work order 13): --jvm-max-heap 10g runs ResolveCli as
#      `java -cp <jar> -Xmx10g <main>`; the record carries jvmMaxHeap, erStderr (the memory
#      preflight and resources lines verbatim; wrong-shape lines, one quoting a name, ignored) and
#      the parsed memoryPreflight and resources; a preflight refusal's FAILED record carries the
#      verdict; without the option and the lines every member is null and no -Xmx is passed; a
#      malformed value or the option on another stage is exit 2.
#   M  mutations of the private copy, each observed to make a check above fail: MJ1 ResolveCli on
#      the bare `java` again (reproduces p14-sample-06: exit 4 resolve-failed with the
#      UnsupportedClassVersionError in failureExcerpt), MJ2 `hadoop envvars` ignored (J1 exits 3),
#      MJ3 the version comparison disabled (a class newer than the JVM is accepted: J2 exits 4 with
#      the UnsupportedClassVersionError), MJ4 only the main class version used (J2 package case
#      exits 0), MJ5 the spark-env.sh model removed (J6 Java 8 case reaches spark-submit and fails
#      with exit 4), MJ6 JAVA_HOME no longer given to spark-submit (J6 case without JAVA_HOME in
#      spark-env.sh fails with exit 4), MJ7 the failure member dropped (J4 codes missing), MJ8 the
#      excerpt redaction removed (J4 privacy check fails), MJ9 the run copied into run=<id>/ itself
#      (J5: nested layout, exit 5 publish-failed), MJ10 --master yarn removed (J6 master check),
#      MJ11 the -Xmx option dropped (J9 command check), MJ12 the ER stderr not read (J9 erStderr).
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
PIPELINE_SRC="${SC_T_REPO}/scripts/run-bounded-pipeline.sh"
ROOT="${SC_T_TMP}/root"
BIN="${SC_T_TMP}/bin"
SHA="0123456789abcdef0123456789abcdef01234567"
CFG_SHA="$(printf '%064d' 0 | tr 0 b)"
KMS="arn:aws:kms:us-east-1:111122223333:key/00000000-0000-4000-8000-000000000000"
RUN_ID="run-$(printf 'a%.0s' {1..64})"
ER_RUN_ID="run-$(printf 'e%.0s' {1..64})"
SPARK_RUN_ID="run-$(printf 'f%.0s' {1..64})"
RUN_DIR="s3://stub-curated/curated/hadoop/run=${RUN_ID}/snapshot=x"
J17="${ROOT}/usr/lib/jvm/java-17-amazon-corretto.x86_64"
J8="${ROOT}/usr/lib/jvm/java-1.8.0-amazon-corretto.x86_64"
USCVE='UnsupportedClassVersionError: scholarchain/er/pipeline/ResolveCli has been compiled by a more recent version of the Java Runtime (class file version 61.0), this version of the Java Runtime only recognizes class file versions up to 52.0'
mkdir -p "$ROOT/etc/scholarchain" "$ROOT/opt/scholarchain/lib" "$ROOT/mnt/scholarchain" "$BIN"
printf '%s\n' "$SHA" >"$ROOT/etc/scholarchain/code-version"
printf '%s\n' "$CFG_SHA" >"$ROOT/etc/scholarchain/config-sha256"
printf 'schemaVersion: test\n' >"$ROOT/etc/scholarchain/scholarchain-config.yaml"
{
  echo 'export SCHOLARCHAIN_CURATED_BUCKET=stub-curated'
  echo 'export SCHOLARCHAIN_GRAPH_BUCKET=stub-graph'
  echo 'export SCHOLARCHAIN_REPORTS_BUCKET=stub-reports'
  echo "export SCHOLARCHAIN_EMR_DATA_KMS_KEY_ARN=${KMS}"
} >"$ROOT/etc/scholarchain/pipeline.env"

# stage_copy <name>: a private copy with the scholarchain and node paths under $ROOT; prints its path.
stage_copy() {
  local dst="${SC_T_TMP}/$1.sh"
  sed -e "s|/etc/scholarchain|${ROOT}/etc/scholarchain|g" \
    -e "s|/opt/scholarchain|${ROOT}/opt/scholarchain|g" \
    -e "s|/mnt/scholarchain|${ROOT}/mnt/scholarchain|g" "$STAGE_SRC" >"$dst"
  emr_node_paths_sed "$ROOT" "$dst"
  printf '%s' "$dst"
}

# Stub hadoop (see the header). Every call appends "<HADOOP_CLASSPATH>|<arguments>" to $STUB_HCALLS.
#   envvars: exit 1 with STUB_ENVVARS_RC=1; else JAVA_HOME='$STUB_HADOOP_JAVA_HOME' (may be empty).
#   fs -copyToLocal SRC DST: exit 1 with STUB_FS_COPY_RC=1 (an error line naming a quoted path);
#     else writes DST/export.txt.
#   fs -mkdir -p URI / -copyFromLocal SRC URI / -test -f URI: on $STUB_S3_DIR/<bucket>/<key>;
#     -copyFromLocal fails with STUB_FS_PUBLISH_RC=1.
cat >"$BIN/hadoop" <<'STUB'
#!/usr/bin/env bash
set -euo pipefail
source "$STUB_EMR_NODE_LIB"
( IFS=' '; printf '%s|%s\n' "${HADOOP_CLASSPATH:-}" "$*" ) >>"$STUB_HCALLS"
s3path() { local u="${1%/}"; u="${u#s3://}"; printf '%s/%s' "$STUB_S3_DIR" "$u"; }
case "${1:-} ${2:-}" in
  "envvars ")
    [[ "${STUB_ENVVARS_RC:-0}" == "0" ]] || { echo "ERROR: stub envvars failure requested" >&2; exit 1; }
    printf "JAVA_HOME='%s'\nHADOOP_COMMON_HOME='/usr/lib/hadoop'\n" "${STUB_HADOOP_JAVA_HOME:-}"
    ;;
  "classpath --glob") emr_node_effective_cp "$STUB_EMR_ROOT" ;;
  "fs -copyToLocal")
    [[ "${STUB_FS_COPY_RC:-0}" == "0" ]] || { echo "copyToLocal: \`$3': No such file or directory" >&2; exit 1; }
    printf 'x\n' >"${4%/}/export.txt"
    ;;
  "fs -mkdir") [[ "$3" == "-p" ]] && mkdir -p "$(s3path "$4")" ;;
  "fs -copyFromLocal")
    [[ "${STUB_FS_PUBLISH_RC:-0}" == "0" ]] || { echo "copyFromLocal: stub failure requested" >&2; exit 1; }
    d="$(s3path "$4")"
    if [[ -d "$d" ]]; then cp -r "$3" "${d}/$(basename "$3")"; else cp -r "$3" "$d"; fi
    ;;
  "fs -test") [[ "$3" == "-f" ]] && test -f "$(s3path "$4")" ;;
  *) echo "stub hadoop: unexpected call: $*" >&2; exit 254 ;;
esac
STUB
chmod 0755 "$BIN/hadoop"
emr_node_spark_submit "$BIN/spark-submit"
ln -s "${J8}/bin/java" "$BIN/java"
emr_node_fixture "$ROOT"
export PATH="${BIN}:${PATH}"
sc_t_eq "java on PATH is the fixture's Java 8 stub (as on the node of p14-sample-06)" "${BIN}/java" "$(command -v java)"
sc_t_eq "spark-submit resolves to the stub" "${BIN}/spark-submit" "$(command -v spark-submit)"
sc_t_eq "aws still resolves to the harness stub" "${SC_T_STUBS}/aws" "$(command -v aws)"

export STUB_LOG="${SC_T_TMP}/aws-calls.log" STUB_S3_DIR="${SC_T_TMP}/s3" STUB_EMR_ROOT="$ROOT"
export STUB_EMR_NODE_LIB="${SC_T_REPO}/scripts/tests/lib/emr-node.sh" STUB_HCALLS="${SC_T_TMP}/hadoop-calls.log"
export STUB_JAVA_LOG="${SC_T_TMP}/java.log" STUB_SPARK_SUBMIT_ENV="${SC_T_TMP}/spark-submit.env"
export STUB_SPARK_RUNNER="${SC_T_TMP}/spark-runner.log" STUB_ER_RUN_ID="$ER_RUN_ID" STUB_SPARK_RUN_ID="$SPARK_RUN_ID"

echo "== the model: the stub JVMs behave like the JVM of p14-sample-06"
set +e
model_out="$(java -cp "$ROOT/opt/scholarchain/lib/entity-resolution.jar" scholarchain.er.pipeline.ResolveCli 2>&1)"
model_rc=$?
set -e
sc_t_eq "the java on PATH (Java 8 stub) refuses ResolveCli with exit 1" 1 "$model_rc"
sc_t_grep "... with the UnsupportedClassVersionError text of p14-sample-06" "$(printf '%s' "$USCVE" | sed 's/[][\.*^$+?(){}|]/\\&/g')" <(printf '%s\n' "$model_out")

# Extra stage arguments of run_stage (J9: --jvm-max-heap); empty for every other check.
STAGE_ARGS=()
# run_stage <script> <stage> <fixture variants, space-separated> [VAR=value...]: a fresh node and
# stub world, then one stage; sets rc, out and RECORD. The handover files of the earlier stages are
# written unless NO_HANDOVER=1 (none) or NO_ER_HANDOVER=1 (Hadoop only). STUB_HADOOP_JAVA_HOME
# defaults to the Java 17 home.
run_stage() {
  local script="$1" st="$2" variants="$3"
  shift 3
  local -a vs=()
  [[ -z "$variants" ]] || IFS=' ' read -r -a vs <<<"$variants"
  emr_node_fixture "$ROOT" "${vs[@]}"
  rm -rf "$ROOT/mnt/scholarchain" "$STUB_S3_DIR"
  mkdir -p "$ROOT/mnt/scholarchain/exec-1" "$STUB_S3_DIR"
  : >"$STUB_HCALLS"
  : >"$STUB_JAVA_LOG"
  : >"$STUB_LOG"
  : >"$STUB_SPARK_SUBMIT_ENV"
  : >"$STUB_SPARK_RUNNER"
  if [[ "${NO_HANDOVER:-0}" != "1" ]]; then
    printf '%s\n' "$RUN_DIR" >"$ROOT/mnt/scholarchain/exec-1/hadoop-run-dir"
    [[ "${NO_ER_HANDOVER:-0}" == "1" ]] ||
      printf 's3://stub-curated/curated/entity-resolution/run=%s\n' "$ER_RUN_ID" >"$ROOT/mnt/scholarchain/exec-1/er-run-dir"
  fi
  RECORD="${STUB_S3_DIR}/stub-reports/reports/pipeline/exec-1/${st}.json"
  set +e
  out="$(env STUB_HADOOP_JAVA_HOME="$J17" "$@" bash "$script" "$st" --code-version "$SHA" --attempt 1 --execution exec-1 "${STAGE_ARGS[@]}" 2>&1)"
  rc=$?
  set -e
}
# rf <jq filter>: a field of the published record ("(none)" when absent or not JSON).
rf() { if [[ -f "$RECORD" ]]; then jq -c "$1" "$RECORD" 2>/dev/null || echo "(not json)"; else echo "(none)"; fi; }
# summary: "<exit> <status> <failure>" of the last run.
summary() { printf '%s %s %s' "$rc" "$(rf .status)" "$(rf .failure)"; }
# cp_runs: the number of `java -cp` runs (job launches) in the last stage.
cp_runs() { grep -c '|-cp ' "$STUB_JAVA_LOG" || true; }
# expect <description> <"exit status failure"> : the summary of the last run.
expect() {
  sc_t_eq "$1" "$2" "$(summary)"
  [[ "$(summary)" == "$2" ]] || printf '%s\n' "$out" | tail -n 8
}

stage="$(stage_copy real)"
echo "== the private copy"
sc_t_eq "the copy differs from the repository script only in the rewritten paths" "" \
  "$(diff <(sed -e "s|${ROOT}||g" "$stage") "$STAGE_SRC" || true)"

echo "== J1: Java 8 on PATH, Java 17 configured for Hadoop"
run_stage "$stage" entity-resolution ""
expect "J1 exit 0, record SUCCEEDED" '0 "SUCCEEDED" null'
sc_t_eq "J1 ResolveCli ran once, on the Hadoop JVM (Java 17), never on the java on PATH" \
  "${J17}/bin/java" "$(awk -F'|' 'index($2, "-cp ") == 1 { print $1 }' "$STUB_JAVA_LOG" | paste -sd ',')"
sc_t_eq "J1 the java on PATH was not run at all" 0 "$(grep -c "^${BIN}/java|" "$STUB_JAVA_LOG" || true)"
sc_t_eq "J1 record jvm: Java 17 home from hadoop envvars, class versions 61 / 61" \
  "{\"javaHome\":\"${J17}\",\"javaBinary\":\"${J17}/bin/java\",\"javaSource\":\"hadoop-envvars\",\"javaSpecificationVersion\":\"17\",\"javaClassVersion\":61,\"jarClassVersion\":61}" \
  "$(rf .jvm)"
sc_t_grep "J1 the step log names the JVM and the jar's class file version (the 65 entries outside scholarchain/ and under META-INF/versions are ignored)" \
  "entity-resolution: JVM .*java-17-amazon-corretto.x86_64/bin/java \\(from hadoop-envvars; Java 17, class file versions up to 61\\) can run entity-resolution.jar \\(class file version 61; main class 61; 3 classes under scholarchain/\\)" \
  <(printf '%s\n' "$out")
run_stage "$stage" entity-resolution "" STUB_ENVVARS_RC=1 JAVA_HOME="$J17"
expect "J1 hadoop envvars failing, JAVA_HOME of the step environment: exit 0" '0 "SUCCEEDED" null'
sc_t_eq "J1 ... javaSource step-environment" '"step-environment"' "$(rf .jvm.javaSource)"

echo "== J2: no Java 17 for the job: fail before the job"
# j2 <description> <message regex> <variants> [VAR=value...]: exit 3, java-runtime, no job, no copy.
j2() {
  local d="$1" re="$2" v="$3"
  shift 3
  run_stage "$stage" entity-resolution "$v" "$@"
  if [[ "$(summary)" == '3 "FAILED" "java-runtime"' && "$(cp_runs)" == "0" ]] &&
    ! grep -q '|fs -copyToLocal' "$STUB_HCALLS" && grep -Eq -- "$re" <<<"$out"; then
    sc_t_pass "J2 ${d}: exit 3, FAILED/java-runtime, ResolveCli not started, export not copied"
  else
    sc_t_fail "J2 ${d}: expected exit 3 java-runtime, no job, no copy, /${re}/ (got $(summary), job runs $(cp_runs))"
    printf '%s\n' "$out" | tail -n 5
  fi
}
JVM_DIRS='JVMs under .*/usr/lib/jvm \(diagnostic\): java-1.8.0-amazon-corretto.x86_64 java-17-amazon-corretto.x86_64 java-21-amazon-corretto.x86_64'
RE_J2_J8="the JVM .*java-1.8.0-amazon-corretto.x86_64/bin/java \\(from hadoop-envvars; Java 1.8, class file versions up to 52\\) cannot run entity-resolution.jar \\(class file version 61, Java 17; main class 61\\); ${JVM_DIRS}"
j2 "Hadoop configured with Java 8" "$RE_J2_J8" "" STUB_HADOOP_JAVA_HOME="$J8"
sc_t_eq "J2 ... the record names the Java 8 JVM and both versions" '"hadoop-envvars" 52 61' \
  "$(rf '.jvm.javaSource, .jvm.javaClassVersion, .jvm.jarClassVersion' | paste -sd ' ')"
j2 "no JAVA_HOME anywhere: the java on PATH (Java 8)" \
  "the JVM ${BIN}/java \\(from path; Java 1.8, class file versions up to 52\\) cannot run" "" STUB_HADOOP_JAVA_HOME=
j2 "JAVA_HOME names a home that is not installed (no Java 17 on the node)" \
  "java-17-amazon-corretto.x86_64/bin/java \\(JAVA_HOME from hadoop-envvars\\) is not an executable file; JVMs under .*/usr/lib/jvm \\(diagnostic\\): java-1.8.0-amazon-corretto.x86_64 java-21-amazon-corretto.x86_64" no-java17
j2 "the JVM cannot report its version" "cannot read the version of .*java-17-amazon-corretto.x86_64/bin/java \\(from hadoop-envvars\\): .*exited 1" "" STUB_JAVA_PROPS_FAIL="$J17"
j2 "a scholarchain/ class at version 65 (the package maximum counts, not only the main class)" \
  "cannot run entity-resolution.jar \\(class file version 65, Java 21; main class 61\\)" er-dep-65

echo "== J3: unreadable jar"
run_stage "$stage" entity-resolution er-no-main
expect "J3 no ResolveCli in the jar: exit 3, jar-invalid" '3 "FAILED" "jar-invalid"'
sc_t_grep "J3 ... the detail names the missing class" 'holds no scholarchain/er/pipeline/ResolveCli.class' <(rf .failureDetail)
run_stage "$stage" entity-resolution er-bad-magic
expect "J3 ResolveCli without a class header: exit 3, jar-invalid" '3 "FAILED" "jar-invalid"'

echo "== J4: entity-resolution failure codes"
NO_HANDOVER=1 run_stage "$stage" entity-resolution ""
expect "J4 no Hadoop handover: exit 3, missing-input" '3 "FAILED" "missing-input"'
run_stage "$stage" entity-resolution no-sdk-driver
expect "J4 no AWS SDK on the client classpath: exit 3, s3-classpath" '3 "FAILED" "s3-classpath"'
run_stage "$stage" entity-resolution "" STUB_FS_COPY_RC=1
expect "J4 the export copy fails: exit 4, input-copy-failed" '4 "FAILED" "input-copy-failed"'
sc_t_eq "J4 ... exitStatus 1 and the hadoop fs error line with the quoted path redacted" \
  '1 ["copyToLocal: `<redacted>'"'"': No such file or directory"]' "$(rf .exitStatus) $(rf .failureExcerpt)"
run_stage "$stage" entity-resolution "" STUB_RESOLVE_RC=2
expect "J4 ResolveCli refuses its input: exit 4, resolve-failed" '4 "FAILED" "resolve-failed"'
RESOLVE_EXCERPT='["entity-resolution: export record '"'"'<redacted>'"'"' (<email>) is malformed; token=<redacted>"]'
sc_t_eq "J4 ... exitStatus 2 and the sanitized excerpt" "2 ${RESOLVE_EXCERPT}" "$(rf .exitStatus) $(rf .failureExcerpt)"
if [[ -f "$RECORD" ]] && ! grep -Eq 'Ada Example|ada@example.org|abc123' "$RECORD"; then
  sc_t_pass "J4 ... the record holds neither the quoted name, the e-mail address nor the token value"
else
  sc_t_fail "J4 ... the record leaks the quoted name, the e-mail address or the token value"
fi
sc_t_grep "J4 ... the full stderr still reaches the step log" "entity-resolution: export record 'Ada Example'" <(printf '%s\n' "$out")
sc_t_eq "J4 ... the record keeps the jvm member" '"hadoop-envvars"' "$(rf .jvm.javaSource)"
run_stage "$stage" entity-resolution "" STUB_ER_NO_MANIFEST=1
expect "J4 the run directory has no run-manifest.json: exit 4, no-run-id" '4 "FAILED" "no-run-id"'
run_stage "$stage" entity-resolution "" STUB_FS_PUBLISH_RC=1
expect "J4 the publication fails: exit 5, publish-failed" '5 "FAILED" "publish-failed"'
sc_t_eq "J4 ... with the run ID and run directory already known" \
  "\"${ER_RUN_ID}\" \"s3://stub-curated/curated/entity-resolution/run=${ER_RUN_ID}/\"" "$(rf '.runId, .runDirectory' | paste -sd ' ')"

echo "== J5: entity-resolution publication at the canonical run prefix"
run_stage "$stage" entity-resolution ""
sc_t_eq "J5 run-manifest.json is at curated/entity-resolution/run=<id>/ (not nested)" yes \
  "$([[ -f "${STUB_S3_DIR}/stub-curated/curated/entity-resolution/run=${ER_RUN_ID}/run-manifest.json" && ! -e "${STUB_S3_DIR}/stub-curated/curated/entity-resolution/run=${ER_RUN_ID}/run=${ER_RUN_ID}" ]] && echo yes || echo no)"
sc_t_eq "J5 the record's run directory is that prefix" "\"s3://stub-curated/curated/entity-resolution/run=${ER_RUN_ID}/\"" "$(rf .runDirectory)"
sc_t_eq "J5 the handover for the Spark stage names it" "s3://stub-curated/curated/entity-resolution/run=${ER_RUN_ID}" \
  "$(cat "$ROOT/mnt/scholarchain/exec-1/er-run-dir" 2>/dev/null)"

echo "== J6: Spark launch and Java runtime"
run_stage "$stage" spark ""
expect "J6 exit 0, record SUCCEEDED" '0 "SUCCEEDED" null'
sc_t_eq "J6 spark-submit got --master yarn and JAVA_HOME = the Hadoop JVM" "JAVA_HOME=${J17}|master=yarn" \
  "$(paste -sd '|' "$STUB_SPARK_SUBMIT_ENV")"
sc_t_eq "J6 spark-submit's launcher ran Java 17" "${J17}/bin/java" "$(cat "$STUB_SPARK_RUNNER")"
sc_t_eq "J6 record runId, runDirectory and jvm" \
  "\"${SPARK_RUN_ID}\" \"s3://stub-graph/graph/spark-graph-analytics/run=${SPARK_RUN_ID}/\" \"${J17}\" 61 61" \
  "$(rf '.runId, .runDirectory, .jvm.javaHome, .jvm.javaClassVersion, .jvm.jarClassVersion' | paste -sd ' ')"
sc_t_grep "J6 fs.defaultFS is printed (diagnostic)" 'core-site.xml fs.defaultFS=\[set hdfs://ip-10-0-0-1.ec2.internal:8020\] \(diagnostic, not enforced\)' <(printf '%s\n' "$out")
sc_t_grep "J6 unset container JAVA_HOME is reported" 'spark.executorEnv.JAVA_HOME is not set in spark-defaults.conf' <(printf '%s\n' "$out")
for v in spark-env-no-java-home spark-env-absent; do
  run_stage "$stage" spark "$v"
  expect "J6 ${v}: exit 0 (the exported Hadoop JVM is used)" '0 "SUCCEEDED" null'
  sc_t_eq "J6 ${v}: spark-submit's launcher ran Java 17" "${J17}/bin/java" "$(cat "$STUB_SPARK_RUNNER")"
done
run_stage "$stage" spark spark-env-java21
expect "J6 spark-env.sh with Java 21: exit 0" '0 "SUCCEEDED" null'
sc_t_eq "J6 ... recorded as Java 21 from spark-env" '"spark-env" "21" 65' \
  "$(rf '.jvm.javaSource, .jvm.javaSpecificationVersion, .jvm.javaClassVersion' | paste -sd ' ')"
run_stage "$stage" spark spark-env-java8
expect "J6 spark-env.sh with Java 8: exit 3, java-runtime" '3 "FAILED" "java-runtime"'
sc_t_eq "J6 ... before spark-submit" "" "$(cat "$STUB_SPARK_SUBMIT_ENV")"
sc_t_eq "J6 ... the record names spark-env and Java 8" '"spark-env" 52' "$(rf '.jvm.javaSource, .jvm.javaClassVersion' | paste -sd ' ')"
run_stage "$stage" spark executor-java8
expect "J6 spark.executorEnv.JAVA_HOME = Java 8: exit 3, java-runtime" '3 "FAILED" "java-runtime"'
sc_t_grep "J6 ... the detail names the key" 'spark.executorEnv.JAVA_HOME=.*java-1.8.0-amazon-corretto.x86_64 from spark-defaults.conf is Java 1.8' <(rf .failureDetail)
sc_t_eq "J6 ... the jvm member is spark-submit's JVM" "\"${J17}\"" "$(rf .jvm.javaHome)"
run_stage "$stage" spark executor-java17
expect "J6 appMaster and executor JAVA_HOME = Java 17: exit 0" '0 "SUCCEEDED" null'
sc_t_grep "J6 ... checked on this node" 'spark.yarn.appMasterEnv.JAVA_HOME=.*java-17-amazon-corretto.x86_64 from spark-defaults.conf is Java 17' <(printf '%s\n' "$out")
run_stage "$stage" spark executor-var
expect "J6 a non-path spark.executorEnv.JAVA_HOME only warns: exit 0" '0 "SUCCEEDED" null'
sc_t_grep "J6 ... the warning" 'WARNING spark.executorEnv.JAVA_HOME in spark-defaults.conf is not a JVM home of a plain path shape' <(printf '%s\n' "$out")

echo "== J7: Spark failure codes"
NO_ER_HANDOVER=1 run_stage "$stage" spark ""
expect "J7 no entity-resolution handover: exit 3, missing-input" '3 "FAILED" "missing-input"'
run_stage "$stage" spark "" STUB_SPARK_RC=1
expect "J7 the job fails: exit 4, spark-submit-failed" '4 "FAILED" "spark-submit-failed"'
sc_t_eq "J7 ... exitStatus 1 and the exception with its first frame" \
  '1 ["Exception in thread \"main\" java.io.FileNotFoundException: No such file or directory: s3://stub-curated/curated/entity-resolution/run=x/run-manifest.json","    at org.apache.hadoop.fs.s3a.S3AFileSystem.s3GetFileStatus(S3AFileSystem.java:4123)"]' \
  "$(rf .exitStatus) $(rf .failureExcerpt)"
run_stage "$stage" spark "" STUB_SPARK_RUN_ID=run-notahash
expect "J7 no well-formed run ID: exit 4, no-run-id" '4 "FAILED" "no-run-id"'
run_stage "$stage" spark "" STUB_SPARK_PRINTED=s3://elsewhere/graph/run=x
expect "J7 another run directory: exit 4, run-dir-mismatch" '4 "FAILED" "run-dir-mismatch"'
sc_t_eq "J7 ... with the run ID" "\"${SPARK_RUN_ID}\"" "$(rf .runId)"

echo "== J8: record consumers"
# The record collection and the two expressions of scripts/run-bounded-pipeline.sh (read, never run).
SRI='stageRunIds:([$stages[] | {(.stage): .runId}] | add // {}),'
OLS='outputLocations:{stages:([$stages[] | {(.stage): .runDirectory}] | add // {}), stageRecords:$records,'
sc_t_grep "J8 run-bounded-pipeline.sh still builds stageRunIds this way" "$(printf '%s' "$SRI" | sed 's/[][\.*^$+?(){}|]/\\&/g')" "$PIPELINE_SRC"
sc_t_grep "J8 run-bounded-pipeline.sh still builds outputLocations.stages this way" "$(printf '%s' "$OLS" | sed 's/[][\.*^$+?(){}|]/\\&/g')" "$PIPELINE_SRC"
records="${SC_T_TMP}/records"
: >"$records"
for args in "entity-resolution|" "entity-resolution|STUB_RESOLVE_RC=2" "spark|" "spark|STUB_SPARK_RC=1"; do
  # shellcheck disable=SC2086 # an empty knob must expand to no argument
  run_stage "$stage" "${args%%|*}" "" ${args#*|}
  cat "$RECORD" >>"$records" 2>/dev/null || true
done
if jq -s -e 'length == 4 and all(.[]; .schemaVersion == "pipeline-stage-record-v2")' "$records" >/dev/null 2>&1 &&
  jq -s -e '. as $stages | {stageRunIds:([$stages[] | {(.stage): .runId}] | add // {}), stages:([$stages[] | {(.stage): .runDirectory}] | add // {})} | (.stageRunIds | length) == 2' "$records" >/dev/null 2>&1; then
  sc_t_pass "J8 two SUCCEEDED and two FAILED ER/Spark records are schema v2 and parse with the manifest builder's expressions"
else
  sc_t_fail "J8 the ER/Spark records do not parse with the manifest builder's expressions"
fi
if jq -s -e '[.[] | select(.status == "SUCCEEDED")] | length == 2 and all(.[]; (.runId | test("^run-[0-9a-f]{64}$")) and (.runDirectory | endswith("/")))' "$records" >/dev/null 2>&1; then
  sc_t_pass "J8 the SUCCEEDED records carry what CheckStageRecords reads (run-<64 hex> runId, runDirectory ending in /)"
else
  sc_t_fail "J8 the SUCCEEDED records lack what CheckStageRecords reads"
fi
bare="$(grep -nE '(^|[;&|(]|then|do|!)[[:space:]]*java[[:space:]]' "$STAGE_SRC" | grep -vE '^[0-9]+:[[:space:]]*#' || true)"
sc_t_eq "J8 no command of the step script runs the bare java" "" "$bare"

echo "== J9: --jvm-max-heap and the ER stderr lines in the record (Phase 15 work order 13)"
ER_PRE='entity-resolution: memory preflight er-memory-preflight-v1: candidates=233500 mentions=31500 liveFloor=0,70 GiB recommendedXmx=1.05 GiB maxHeap=10.00 GiB verdict=OK'
ER_RES='entity-resolution: resources candidates=233500 mentions=31500 readMs=29000 resolveMs=53000 writeMs=36000 maxHeapBytes=10737418240'
run_stage "$stage" entity-resolution ""
sc_t_eq "J9 without the option and without the lines: jvmMaxHeap, erStderr, memoryPreflight and resources are null" \
  '0 null {"memoryPreflight":null,"resources":null} null null' \
  "${rc} $(rf .jvmMaxHeap) $(rf .erStderr) $(rf .memoryPreflight) $(rf .resources)"
sc_t_eq "J9 ... and ResolveCli gets no -Xmx" 0 "$(grep -c -- '-Xmx' "$STUB_JAVA_LOG" || true)"
STAGE_ARGS=(--jvm-max-heap 10g)
run_stage "$stage" entity-resolution "" STUB_ER_PREFLIGHT=OK STUB_ER_PREFLIGHT_JUNK=1
expect "J9 --jvm-max-heap 10g: exit 0, record SUCCEEDED" '0 "SUCCEEDED" null'
sc_t_eq "J9 ResolveCli runs on the Hadoop JVM with -Xmx10g between the class path and the main class" \
  "${J17}/bin/java|-cp ${ROOT}/opt/scholarchain/lib/entity-resolution.jar -Xmx10g scholarchain.er.pipeline.ResolveCli" \
  "$(awk -F'|' 'index($2, "-cp ") == 1 { split($2, a, " "); print $1 "|" a[1] " " a[2] " " a[3] " " a[4] }' "$STUB_JAVA_LOG")"
sc_t_eq "J9 the record's jvmMaxHeap is 10g" '"10g"' "$(rf .jvmMaxHeap)"
sc_t_eq "J9 erStderr.memoryPreflight is the preflight line verbatim (the wrong-shape line is ignored)" "\"${ER_PRE}\"" "$(rf .erStderr.memoryPreflight)"
sc_t_eq "J9 erStderr.resources is the resources line verbatim (the wrong-shape line is ignored)" "\"${ER_RES}\"" "$(rf .erStderr.resources)"
sc_t_eq "J9 memoryPreflight holds the parsed values (decimal comma read as a point)" \
  '233500 31500 0.7 1.05 10 "OK" "er-memory-preflight-v1"' \
  "$(rf '.memoryPreflight | .candidates, .mentions, (.liveFloorGiB * 100 | round / 100), .recommendedXmxGiB, (.maxHeapGiB | round), .verdict, .version' | paste -sd ' ')"
sc_t_eq "J9 resources holds the parsed values" \
  '{"candidates":233500,"mentions":31500,"readMs":29000,"resolveMs":53000,"writeMs":36000,"maxHeapBytes":10737418240}' "$(rf .resources)"
if [[ -f "$RECORD" ]] && ! grep -q 'Ada Example' "$RECORD"; then
  sc_t_pass "J9 the wrong-shape stderr lines (one quoting a name) do not reach the record"
else
  sc_t_fail "J9 the wrong-shape stderr lines (one quoting a name) do not reach the record"
fi
run_stage "$stage" entity-resolution "" STUB_ER_PREFLIGHT=INSUFFICIENT STUB_RESOLVE_RC=2
expect "J9 a preflight refusal: exit 4, resolve-failed" '4 "FAILED" "resolve-failed"'
sc_t_eq "J9 ... the FAILED record carries the heap, the verdict and no resources line" \
  '"10g" "INSUFFICIENT" null null' \
  "$(rf .jvmMaxHeap) $(rf .memoryPreflight.verdict) $(rf .resources) $(rf .erStderr.resources)"
run_stage "$stage" entity-resolution "" STUB_FS_COPY_RC=1
sc_t_eq "J9 a failure before ResolveCli runs carries the heap and no stderr members" '4 "10g" null' \
  "${rc} $(rf .jvmMaxHeap) $(rf .erStderr)"
for bad in 10G 10 0g 1000g 10gb; do
  STAGE_ARGS=(--jvm-max-heap "$bad")
  run_stage "$stage" entity-resolution ""
  if [[ "$rc" -eq 2 && "$(cp_runs)" == "0" ]]; then
    sc_t_pass "J9 --jvm-max-heap ${bad} is refused (exit 2) before ResolveCli"
  else
    sc_t_fail "J9 --jvm-max-heap ${bad} is refused (exit 2) before ResolveCli (got ${rc}, job runs $(cp_runs))"
  fi
done
STAGE_ARGS=(--jvm-max-heap 10g)
run_stage "$stage" spark ""
sc_t_eq "J9 --jvm-max-heap on the Spark stage is a usage error (exit 2)" 2 "$rc"
sc_t_grep "J9 ... naming the option's stage" 'jvm-max-heap is an entity-resolution option' <(printf '%s\n' "$out")
STAGE_ARGS=()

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
# bites <name> <condition description> <test>: pass when the test command succeeds.
bites() {
  if eval "$3"; then sc_t_pass "$1 $2"; else sc_t_fail "$1 did not bite: $2 (got $(summary))"; fi
}

# shellcheck disable=SC2016 # literal shell text of the step script
m="$(mutate mj1 's|"\$work/er.err" "\$SEL_JAVA" -cp|"$work/er.err" java -cp|' '"$work/er.err" "$SEL_JAVA" -cp')"
if [[ -n "$m" ]]; then
  run_stage "$m" entity-resolution ""
  bites MJ1 "ResolveCli on the bare java reproduces p14-sample-06 (exit 4 resolve-failed, UnsupportedClassVersionError 61.0 / 52.0 in failureExcerpt), so J1 bites" \
    '[[ "$(summary)" == "4 \"FAILED\" \"resolve-failed\"" ]] && grep -qF -- "$USCVE" <(rf .failureExcerpt)'
else
  sc_t_fail "MJ1 not applied (the ResolveCli command changed; update this test)"
fi

# shellcheck disable=SC2016 # literal shell text of the step script
m="$(mutate mj2 's|^    home="\$(sed -n "s/^JAVA_HOME=.*$|    home=""|' "s/^JAVA_HOME='")"
if [[ -n "$m" ]]; then
  run_stage "$m" entity-resolution ""
  bites MJ2 "with hadoop envvars ignored the java on PATH (Java 8) is selected and refused (exit 3), so J1 bites" \
    '[[ "$(summary)" == "3 \"FAILED\" \"java-runtime\"" ]]'
else
  sc_t_fail "MJ2 not applied (the envvars read changed; update this test)"
fi

m="$(mutate mj3 's/^  if ((JP_CLASS < req)); then$/  if ((JP_CLASS < 0)); then/' 'if ((JP_CLASS < req)); then')"
if [[ -n "$m" ]]; then
  run_stage "$m" entity-resolution "" STUB_HADOOP_JAVA_HOME="$J8"
  bites MJ3 "with the version comparison disabled a class newer than the JVM is accepted and fails at launch (exit 4, UnsupportedClassVersionError), so J2 bites" \
    '[[ "$(summary)" == "4 \"FAILED\" \"resolve-failed\"" ]] && grep -qF -- "$USCVE" <(rf .failureExcerpt)'
else
  sc_t_fail "MJ3 not applied (the version comparison changed; update this test)"
fi

m="$(mutate mj4 's/^                        required = max(required, major(f.read(8), n))$/                        major(f.read(8), n)/' 'required = max(required, major(f.read(8), n))')"
if [[ -n "$m" ]]; then
  run_stage "$m" entity-resolution er-dep-65
  bites MJ4 "with only the main class version the package class at 65 is not seen (exit 0 instead of 3), so the J2 package case bites" \
    '[[ "$rc" -ne 3 ]]'
else
  sc_t_fail "MJ4 not applied (the package maximum changed; update this test)"
fi

# shellcheck disable=SC2016 # literal shell text of the step script
m="$(mutate mj5 's/^    if ! spark_home="\$(spark_submit_java_home "\$SEL_HOME")"; then$/    if ! spark_home="$SEL_HOME"; then/' 'spark_home="$(spark_submit_java_home')"
if [[ -n "$m" ]]; then
  run_stage "$m" spark spark-env-java8
  bites MJ5 "without the spark-env.sh model the Java 8 spark-env.sh reaches spark-submit and fails (exit 4 spark-submit-failed), so J6 bites" \
    '[[ "$(summary)" == "4 \"FAILED\" \"spark-submit-failed\"" ]] && grep -q UnsupportedClassVersionError <(rf .failureExcerpt)'
else
  sc_t_fail "MJ5 not applied (the spark-env.sh model call changed; update this test)"
fi

# shellcheck disable=SC2016 # literal shell text of the step script
m="$(mutate mj6 '/^    \[\[ -z "\$SEL_HOME" \]\] || submit_env=(env "JAVA_HOME=\${SEL_HOME}")$/d' 'submit_env=(env "JAVA_HOME=${SEL_HOME}")')"
if [[ -n "$m" ]]; then
  run_stage "$m" spark spark-env-no-java-home
  bites MJ6 "without JAVA_HOME for spark-submit its launcher takes the java on PATH (Java 8) and fails (exit 4), so J6 bites" \
    '[[ "$(summary)" == "4 \"FAILED\" \"spark-submit-failed\"" ]]'
else
  sc_t_fail "MJ6 not applied (the spark-submit JAVA_HOME changed; update this test)"
fi

# shellcheck disable=SC2016 # literal shell text of the step script
m="$(mutate mj7 's/^  extra=",\\"failure\\":\\"\${failure}\\",\\"failureDetail\\":\\"\$(json_text "\$msg")\\""$/  extra=""/' ',\"failure\":\"${failure}\"')"
if [[ -n "$m" ]]; then
  run_stage "$m" entity-resolution "" STUB_RESOLVE_RC=2
  bites MJ7 "without the failure member the J4 resolve-failed expectation no longer holds" '[[ "$(summary)" != "4 \"FAILED\" \"resolve-failed\"" ]]'
else
  sc_t_fail "MJ7 not applied (stage_fail changed; update this test)"
fi

m="$(mutate mj8 's/^        s = pattern.sub(repl, s)$/        s = s/' 's = pattern.sub(repl, s)')"
if [[ -n "$m" ]]; then
  run_stage "$m" entity-resolution "" STUB_RESOLVE_RC=2
  bites MJ8 "without the redaction the e-mail address reaches the record, so the J4 privacy check bites" 'grep -q "ada@example.org" "$RECORD"'
else
  sc_t_fail "MJ8 not applied (the redaction changed; update this test)"
fi

# shellcheck disable=SC2016 # literal shell text of the step script
m="$(mutate mj9 's|hadoop fs -mkdir -p "\$er_parent"|hadoop fs -mkdir -p "$er_run"|;s|-copyFromLocal "\$out_dir/\${runs\[0\]}" "\${er_parent}/"|-copyFromLocal "$out_dir/${runs[0]}" "${er_run}/"|' '"${er_parent}/" ||')"
if [[ -n "$m" ]]; then
  run_stage "$m" entity-resolution ""
  bites MJ9 "copying into run=<id>/ itself nests the run and the run-manifest check refuses it (exit 5 publish-failed), so J5 bites" \
    '[[ "$(summary)" == "5 \"FAILED\" \"publish-failed\"" && -e "${STUB_S3_DIR}/stub-curated/curated/entity-resolution/run=${ER_RUN_ID}/run=${ER_RUN_ID}/run-manifest.json" ]]'
else
  sc_t_fail "MJ9 not applied (the publication changed; update this test)"
fi

m="$(mutate mj10 's/spark-submit --master yarn --deploy-mode client/spark-submit --deploy-mode client/' 'spark-submit --master yarn')"
if [[ -n "$m" ]]; then
  run_stage "$m" spark ""
  bites MJ10 "without --master yarn spark-submit falls back to its default master, so the J6 master check bites" \
    '! grep -qx "master=yarn" "$STUB_SPARK_SUBMIT_ENV"'
else
  sc_t_fail "MJ10 not applied (the spark-submit command changed; update this test)"
fi

# shellcheck disable=SC2016 # literal shell text of the step script
m="$(mutate mj11 's#^    \[\[ -z "\$jvm_max_heap" \]\] || heap_opts=(.*$#    heap_opts=()#' 'heap_opts=("-Xmx')"
if [[ -n "$m" ]]; then
  STAGE_ARGS=(--jvm-max-heap 10g)
  run_stage "$m" entity-resolution ""
  STAGE_ARGS=()
  bites MJ11 "without the -Xmx option ResolveCli runs on the default heap, so the J9 command check bites" \
    '! grep -q -- " -Xmx10g scholarchain.er.pipeline.ResolveCli" "$STUB_JAVA_LOG"'
else
  sc_t_fail "MJ11 not applied (the heap option line changed; update this test)"
fi

# shellcheck disable=SC2016 # literal shell text of the step script
m="$(mutate mj12 's#^    er_stderr_members "\$work/er.err"$#    :#' 'er_stderr_members "$work/er.err"')"
if [[ -n "$m" ]]; then
  STAGE_ARGS=(--jvm-max-heap 10g)
  run_stage "$m" entity-resolution "" STUB_ER_PREFLIGHT=OK
  STAGE_ARGS=()
  bites MJ12 "without reading the ER stderr the record has no erStderr member, so the J9 verbatim checks bite" \
    '[[ "$(rf .erStderr)" == "null" ]]'
else
  sc_t_fail "MJ12 not applied (the stderr read changed; update this test)"
fi

sc_t_done "test-emr-stage-jvm"
