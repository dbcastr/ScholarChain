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
#      malformed value or the option on another stage is exit 2. ResolveCli always gets
#      -XX:+ExitOnOutOfMemoryError and -Xlog:gc:stdout:time,uptime before -Xmx (work order 22).
#   J9b the memory preflight version label (work order 29, er-memory-preflight-v2): the step
#      script's regex (read from its source) captures the label of a v1, a v2 and a future v3 line
#      and rejects malformed labels (none, a suffix, upper case, a leading zero, 7 digits, a quote,
#      a space) and an unknown verdict; the real 10K v2 line at 6g is recorded verbatim with its
#      values and version er-memory-preflight-v2; a historical v1 line still parses with version
#      er-memory-preflight-v1; malformed lines after the v2 line leave the record's v2 line.
#   J10 signals and unexpected exits (Phase 15 work order 22, after p15-10k-01): with a job that
#      hangs after its preflight line, a RUNNING record (phase resolve, heap, JVM, the preflight line
#      verbatim) is published before the signal; SIGTERM (or SIGINT) to the stage's bash gives exit
#      143 (130) within 8 s, a FAILED record with failure signal, signal TERM (INT), exitStatus and
#      the preflight verdict, and the job's process tree is stopped; an unchecked failing command and
#      a die without a record each publish FAILED/unrecorded-exit with the exit status (and the die
#      message); a recorded failure keeps its own code; a heap exhaustion exit (3, "Terminating due to
#      java.lang.OutOfMemoryError") is resolve-failed with outOfMemory true and the GC line in the
#      step stdout; memory samples (MemTotal, MemAvailable, SwapTotal, SwapFree, job tree RSS) are
#      printed at the start and end of ResolveCli, never for Spark.
#      Review report 14 additions:
#        - a non-heap OutOfMemoryError (Metaspace) is named as such;
#        - jobTreeRss is above 0 while the job runs;
#        - SIGTERM to the stage's whole process group (setsid, kill -<pgid>);
#        - SIGTERM during the ER input copy is handled within 8 s and stops the copy;
#        - SIGTERM during the slow publish of a stage_fail record keeps that record (published
#          again unchanged);
#        - SIGTERM while spark-submit runs gives FAILED/signal with the jvm member;
#        - an unknown stage exits 2 and writes no object.
#   J11 the machine's real JVM (JAVA_HOME or PATH; skipped with a SKIP line when absent):
#      `java -XX:+ExitOnOutOfMemoryError -Xlog:gc:stdout:time,uptime -version` exits 0. With javac,
#      a compiled class that fills a 32 MiB heap exits 3 with "Terminating due to
#      java.lang.OutOfMemoryError: Java heap space" and decorated GC lines on stdout.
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
#      MJ11 the -Xmx option dropped (J9 command check), MJ12 the ER stderr members emptied (J9
#      erStderr), MJ13 the TERM trap removed (J10: the record stays RUNNING, as in p15-10k-01),
#      MJ14 -XX:+ExitOnOutOfMemoryError dropped (J9 command check), MJ15 the RUNNING publication
#      removed (J10 RUNNING check), MJ16 the job run in the foreground (J10: the trap waits for the
#      job, more than 8 s), MJ17 the start memory sample removed (J10 sample check), MJ18 the
#      re-publish of a written final record removed (J10 stage_fail check), MJ19 the input copy in
#      the foreground (J10 copy check), MJ20 the RSS sum zeroed (J10 RSS check), MJ21 an unknown
#      stage accepted (J10 unknown-stage check), MJ22 the v1-only label of before work order 29
#      (J9b: the v2 line is not parsed), MJ23 the literal v1 label in the record (J9b label
#      check), MJ24 any label accepted (J9b malformed-line check).
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
# shellcheck source=scripts/tests/lib/emr-node.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/emr-node.sh"
sc_t_isolate
sc_t_tmp
# J11: the real JVM of this machine (JAVA_HOME, else java on PATH), found before the stubs shadow it.
REAL_JAVA=""
if [[ -n "${JAVA_HOME:-}" && -x "${JAVA_HOME}/bin/java" ]]; then REAL_JAVA="${JAVA_HOME}/bin/java"; else REAL_JAVA="$(type -P java || true)"; fi
[[ -z "$REAL_JAVA" ]] || REAL_JAVA="$(readlink -f "$REAL_JAVA")"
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
#   fs -copyToLocal SRC DST: with STUB_FS_COPY_HANG=<seconds> first writes its process ID to
#     $STUB_RESOLVE_PIDFILE and sleeps (work order 22); exit 1 with STUB_FS_COPY_RC=1 (an error
#     line naming a quoted path); else writes DST/export.txt.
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
    if [[ -n "${STUB_FS_COPY_HANG:-}" ]]; then
      printf '%s\n' "$$" >"${STUB_RESOLVE_PIDFILE:-/dev/null}"
      sleep "$STUB_FS_COPY_HANG"
    fi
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
  local script="$1" st="$2"
  stage_setup "$st" "$3"
  shift 3
  set +e
  out="$(env STUB_HADOOP_JAVA_HOME="$J17" "$@" bash "$script" "$st" --code-version "$SHA" --attempt 1 --execution exec-1 "${STAGE_ARGS[@]}" 2>&1)"
  rc=$?
  set -e
}
# stage_setup <stage> <fixture variants, space-separated>: the fresh node and stub world of
# run_stage; sets RECORD.
stage_setup() {
  local st="$1" variants="$2"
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
ER_PRE='entity-resolution: memory preflight er-memory-preflight-v2: candidates=233500 mentions=31500 liveFloor=0,70 GiB recommendedXmx=1.05 GiB maxHeap=10.00 GiB verdict=OK'
ER_RES='entity-resolution: resources candidates=233500 mentions=31500 readMs=29000 resolveMs=53000 writeMs=36000 maxHeapBytes=10737418240'
run_stage "$stage" entity-resolution ""
sc_t_eq "J9 without the option and without the lines: jvmMaxHeap, erStderr, memoryPreflight and resources are null" \
  '0 null {"memoryPreflight":null,"resources":null} null null' \
  "${rc} $(rf .jvmMaxHeap) $(rf .erStderr) $(rf .memoryPreflight) $(rf .resources)"
sc_t_eq "J9 ... and ResolveCli gets no -Xmx" 0 "$(grep -c -- '-Xmx' "$STUB_JAVA_LOG" || true)"
sc_t_grep "J9 ... but still -XX:+ExitOnOutOfMemoryError and the GC log" ' -XX:\+ExitOnOutOfMemoryError -Xlog:gc:stdout:time,uptime scholarchain\.er\.pipeline\.ResolveCli ' "$STUB_JAVA_LOG"
STAGE_ARGS=(--jvm-max-heap 10g)
run_stage "$stage" entity-resolution "" STUB_ER_PREFLIGHT=OK STUB_ER_PREFLIGHT_JUNK=1
expect "J9 --jvm-max-heap 10g: exit 0, record SUCCEEDED" '0 "SUCCEEDED" null'
sc_t_eq "J9 ResolveCli runs on the Hadoop JVM with -XX:+ExitOnOutOfMemoryError, the GC log on stdout (J10, work order 22) and -Xmx10g between the class path and the main class" \
  "${J17}/bin/java|-cp ${ROOT}/opt/scholarchain/lib/entity-resolution.jar -XX:+ExitOnOutOfMemoryError -Xlog:gc:stdout:time,uptime -Xmx10g scholarchain.er.pipeline.ResolveCli" \
  "$(awk -F'|' 'index($2, "-cp ") == 1 { split($2, a, " "); print $1 "|" a[1] " " a[2] " " a[3] " " a[4] " " a[5] " " a[6] }' "$STUB_JAVA_LOG")"
sc_t_eq "J9 the record's jvmMaxHeap is 10g" '"10g"' "$(rf .jvmMaxHeap)"
sc_t_eq "J9 erStderr.memoryPreflight is the preflight line verbatim (the wrong-shape line is ignored)" "\"${ER_PRE}\"" "$(rf .erStderr.memoryPreflight)"
sc_t_eq "J9 erStderr.resources is the resources line verbatim (the wrong-shape line is ignored)" "\"${ER_RES}\"" "$(rf .erStderr.resources)"
sc_t_eq "J9 memoryPreflight holds the parsed values (decimal comma read as a point)" \
  '233500 31500 0.7 1.05 10 "OK" "er-memory-preflight-v2"' \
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

echo "== J9b: the memory preflight version label (work order 29, er-memory-preflight-v2)"
# The real 10K line of er-memory-preflight-v2 at 6g (agent-report-59) and the p15-10k-01 figures
# under v1 (a historical record). Each malformed line has the exact shape except its label (or
# verdict) and other values, so a regex that accepted it would replace the record's line (the
# last matching line wins). Every check below fails against the v1-only regex of before work
# order 29 (the v2 records are null there; the table's captured label is the candidate count).
ER_PRE_V2='entity-resolution: memory preflight er-memory-preflight-v2: candidates=842092 mentions=139941 liveFloor=3.57 GiB recommendedXmx=5.35 GiB maxHeap=6.00 GiB verdict=OK'
ER_PRE_V1='entity-resolution: memory preflight er-memory-preflight-v1: candidates=842092 mentions=139941 liveFloor=2.66 GiB recommendedXmx=4.00 GiB maxHeap=10.00 GiB verdict=OK'
PRE_HEAD='entity-resolution: memory preflight er-memory-preflight-'
PRE_TAIL=' candidates=1 mentions=1 liveFloor=0.01 GiB recommendedXmx=0.02 GiB maxHeap=1.00 GiB verdict=OK'
PRE_BAD=(
  "nonum|${PRE_HEAD}v:${PRE_TAIL}"
  "suffix|${PRE_HEAD}v2x:${PRE_TAIL}"
  "upper|${PRE_HEAD}V3:${PRE_TAIL}"
  "zero|${PRE_HEAD}v02:${PRE_TAIL}"
  "long|${PRE_HEAD}v1234567:${PRE_TAIL}"
  "verdict|${PRE_HEAD}v3:${PRE_TAIL%OK}MAYBE"
  "quote|${PRE_HEAD}v3\"}:${PRE_TAIL}"
  "space|${PRE_HEAD}v3 :${PRE_TAIL}"
)
PRE_TABLE=("v2|${ER_PRE_V2}" "v1|${ER_PRE_V1}" "v3|${PRE_HEAD}v3:${PRE_TAIL}" "${PRE_BAD[@]}")
# pre_table <step script>: ER_PREFLIGHT_RE read from that script's source (never run) and applied
# to each PRE_TABLE line; prints "<case>=<captured version label or reject>" for all, one line.
pre_table() {
  local re row
  re="$(sed -n "s/^ER_PREFLIGHT_RE='\(.*\)'\$/\1/p" "$1")"
  for row in "${PRE_TABLE[@]}"; do
    if [[ -n "$re" && "${row#*|}" =~ $re ]]; then
      printf '%s=%s\n' "${row%%|*}" "${BASH_REMATCH[1]}"
    else
      printf '%s=reject\n' "${row%%|*}"
    fi
  done | paste -sd ' '
}
PRE_TABLE_WANT='v2=er-memory-preflight-v2 v1=er-memory-preflight-v1 v3=er-memory-preflight-v3 nonum=reject suffix=reject upper=reject zero=reject long=reject verdict=reject quote=reject space=reject'
sc_t_eq "J9b the step script's preflight regex captures the label of v1, v2 and a future v3 line and rejects every malformed label or verdict" \
  "$PRE_TABLE_WANT" "$(pre_table "$STAGE_SRC")"
# pre_fields: the parsed memoryPreflight of the last record, sizes in hundredths of a GiB.
pre_fields() {
  rf '.memoryPreflight | .version, .candidates, .mentions, (.liveFloorGiB * 100 | round), (.recommendedXmxGiB * 100 | round), (.maxHeapGiB * 100 | round), .verdict' | paste -sd ' '
}
STAGE_ARGS=(--jvm-max-heap 6g)
run_stage "$stage" entity-resolution "" STUB_ER_PREFLIGHT=OK STUB_ER_PREFLIGHT_LINES="$ER_PRE_V2"
expect "J9b the real 10K v2 line at 6g: exit 0, record SUCCEEDED" '0 "SUCCEEDED" null'
sc_t_eq "J9b ... erStderr.memoryPreflight is the v2 line verbatim" "\"${ER_PRE_V2}\"" "$(rf .erStderr.memoryPreflight)"
sc_t_eq "J9b ... memoryPreflight holds its values and the label it carries (er-memory-preflight-v2)" \
  '"er-memory-preflight-v2" 842092 139941 357 535 600 "OK"' "$(pre_fields)"
run_stage "$stage" entity-resolution "" STUB_ER_PREFLIGHT=OK STUB_ER_PREFLIGHT_LINES="$ER_PRE_V1"
sc_t_eq "J9b a historical v1 line still parses: verbatim line, its values and the label er-memory-preflight-v1" \
  "\"${ER_PRE_V1}\" \"er-memory-preflight-v1\" 842092 139941 266 400 1000 \"OK\"" \
  "$(rf .erStderr.memoryPreflight) $(pre_fields)"
run_stage "$stage" entity-resolution "" STUB_ER_PREFLIGHT=OK \
  STUB_ER_PREFLIGHT_LINES="$(printf '%s\n' "$ER_PRE_V2" "${PRE_BAD[@]#*|}")"
sc_t_eq "J9b malformed lines after the v2 line are rejected as before: the record keeps the v2 line and its values" \
  "0 \"${ER_PRE_V2}\" \"er-memory-preflight-v2\" 842092 139941 357 535 600 \"OK\"" \
  "${rc} $(rf .erStderr.memoryPreflight) $(pre_fields)"
STAGE_ARGS=()

echo "== J10: signals, RUNNING records, unrecorded exits, out-of-memory exit and memory samples (work order 22)"
PIDFILE="${SC_T_TMP}/resolve.pid"
# sig_bg <script> <stage> <TERM|INT> <ready function> [VAR=value...]: one stage started in the
# background through a launcher that restores the default SIGINT disposition (a background job of a
# non-interactive shell inherits SIGINT ignored, and bash cannot trap a signal ignored at entry);
# with PGROUP=1 also through setsid, so the stage leads its own process group and the signal goes
# to the whole group (kill -<pgid>), as when a supervisor signals the step's process group. Calls
# the ready function every 0.1 s for at most 15 s, sends the signal, and waits for the stage. Sets
# rc, out, RECORD, RUNNING_REC (ready_running) and SIG_SECONDS (seconds from the signal to the exit).
sig_bg() {
  local script="$1" st="$2" sig="$3" ready="$4" i pid t0
  shift 4
  local -a launch=()
  [[ "${PGROUP:-0}" != "1" ]] || launch=(setsid)
  stage_setup "$st" ""
  rm -f "$PIDFILE" "${STUB_S3_DIR}/.slow-upload-started"
  RUNNING_REC=""
  env STUB_HADOOP_JAVA_HOME="$J17" STUB_RESOLVE_PIDFILE="$PIDFILE" "$@" "${launch[@]}" \
    python3 -I -S -c 'import os, signal, sys; signal.signal(signal.SIGINT, signal.SIG_DFL); os.execvp(sys.argv[1], sys.argv[1:])' \
    bash "$script" "$st" --code-version "$SHA" --attempt 1 --execution exec-1 "${STAGE_ARGS[@]}" \
    >"${SC_T_TMP}/sig-stage.out" 2>&1 &
  pid=$!
  for ((i = 0; i < 150; i++)); do
    if "$ready"; then break; fi
    sleep 0.1
  done
  t0=$SECONDS
  if [[ "${PGROUP:-0}" == "1" ]]; then
    kill -s "$sig" -- "-${pid}" 2>/dev/null || true
  else
    kill -s "$sig" "$pid" 2>/dev/null || true
  fi
  set +e
  wait "$pid"
  rc=$?
  set -e
  SIG_SECONDS=$((SECONDS - t0))
  out="$(cat "${SC_T_TMP}/sig-stage.out")"
}
# Ready functions of sig_bg: the RUNNING record carries the preflight verdict (kept in RUNNING_REC);
# the hung stub wrote its process ID; the slow upload of a FAILED record started.
ready_running() {
  [[ -f "$RECORD" && "$(jq -r '.status + " " + (.memoryPreflight.verdict // "")' "$RECORD" 2>/dev/null)" == "RUNNING OK" ]] || return 1
  RUNNING_REC="$(cat "$RECORD")"
}
ready_pidfile() { [[ -s "$PIDFILE" ]]; }
ready_slow_upload() { [[ -f "${STUB_S3_DIR}/.slow-upload-started" ]]; }
# sig_stage <script> <TERM|INT> [VAR=value...]: the ER stage with --jvm-max-heap 6g and a job that
# prints its preflight line and then hangs (STUB_RESOLVE_HANG=30), signalled once the RUNNING
# record carries the preflight verdict.
sig_stage() {
  local script="$1" sig="$2"
  shift 2
  STAGE_ARGS=(--jvm-max-heap 6g)
  sig_bg "$script" entity-resolution "$sig" ready_running STUB_ER_PREFLIGHT=OK STUB_RESOLVE_HANG=30 "$@"
  STAGE_ARGS=()
}
# sig_seconds_ok <label>: the stage exited within 8 s of the signal.
sig_seconds_ok() {
  if ((SIG_SECONDS <= 8)); then
    sc_t_pass "$1 exits within 8 s of the signal (${SIG_SECONDS} s; the stub would hang 30 s)"
  else
    sc_t_fail "$1 exits within 8 s of the signal (took ${SIG_SECONDS} s)"
  fi
}
# job_gone: the hung stub job (its process ID in $PIDFILE) no longer runs (checked for up to 3 s).
job_gone() {
  local p i
  p="$(cat "$PIDFILE" 2>/dev/null || true)"
  [[ "$p" =~ ^[0-9]+$ ]] || return 1
  for ((i = 0; i < 30; i++)); do
    kill -0 "$p" 2>/dev/null || return 0
    sleep 0.1
  done
  return 1
}
rr() { jq -c "$1" <<<"${RUNNING_REC:-null}" 2>/dev/null || echo "(not json)"; }

sig_stage "$stage" TERM
sc_t_eq "J10 the RUNNING record before the signal: status, phase, heap, preflight verdict, empty runId, schema v2" \
  '"RUNNING" "resolve" "6g" "OK" "" "pipeline-stage-record-v2"' \
  "$(rr '.status, .phase, .jvmMaxHeap, .memoryPreflight.verdict, .runId, .schemaVersion' | paste -sd ' ')"
sc_t_eq "J10 ... it carries the preflight line verbatim and the JVM" \
  "\"entity-resolution: memory preflight er-memory-preflight-v2: candidates=233500 mentions=31500 liveFloor=0,70 GiB recommendedXmx=1.05 GiB maxHeap=10.00 GiB verdict=OK\" \"hadoop-envvars\"" \
  "$(rr '.erStderr.memoryPreflight, .jvm.javaSource' | paste -sd ' ')"
sc_t_eq "J10 SIGTERM while ResolveCli runs: exit 143, a FAILED record with failure signal, signal TERM, exitStatus 143" \
  '143 "FAILED" "signal" "TERM" 143' "${rc} $(rf '.status, .failure, .signal, .exitStatus' | paste -sd ' ')"
sc_t_eq "J10 ... the FAILED record keeps the heap, the preflight verdict and the JVM" '"6g" "OK" "hadoop-envvars"' \
  "$(rf '.jvmMaxHeap, .memoryPreflight.verdict, .jvm.javaSource' | paste -sd ' ')"
if ((SIG_SECONDS <= 8)); then
  sc_t_pass "J10 ... the stage exits within 8 s of the signal (${SIG_SECONDS} s; the job would hang 30 s)"
else
  sc_t_fail "J10 ... the stage exits within 8 s of the signal (took ${SIG_SECONDS} s)"
fi
if job_gone; then
  sc_t_pass "J10 ... the job's process tree was stopped (no orphaned JVM)"
else
  sc_t_fail "J10 ... the job's process tree was stopped (the stub job still runs)"
fi
sc_t_grep "J10 ... the step log names the signal" 'entity-resolution stage received SIGTERM' <(printf '%s\n' "$out")
sc_t_grep "J10 ... a memory sample at the job's start (MemAvailable from /proc/meminfo, job tree RSS above 0 while the job runs)" \
  '^==> \[scholarchain-stage\] entity-resolution: memory sample start: MemTotal=[0-9]+kB MemAvailable=[0-9]+kB SwapTotal=[0-9]+kB SwapFree=[0-9]+kB jobTreeRss=[1-9][0-9]*kB$' <(printf '%s\n' "$out")
sig_stage "$stage" INT
sc_t_eq "J10 SIGINT while ResolveCli runs: exit 130, FAILED, failure signal, signal INT, exitStatus 130" \
  '130 "FAILED" "signal" "INT" 130' "${rc} $(rf '.status, .failure, .signal, .exitStatus' | paste -sd ' ')"
if job_gone; then sc_t_pass "J10 ... the job's process tree was stopped"; else sc_t_fail "J10 ... the job's process tree was stopped"; fi
PGROUP=1 sig_stage "$stage" TERM
sc_t_eq "J10 SIGTERM to the stage's whole process group (kill -<pgid>): exit 143, FAILED, signal TERM, the preflight verdict kept" \
  '143 "FAILED" "signal" "TERM" "OK"' "${rc} $(rf '.status, .failure, .signal, .memoryPreflight.verdict' | paste -sd ' ')"
if job_gone; then sc_t_pass "J10 ... the job is gone"; else sc_t_fail "J10 ... the job is gone"; fi

# Review finding 2: a TERM during the ER input copy (hadoop fs -copyToLocal, up to 1800 s) is handled
# within seconds, and the copy is stopped.
STAGE_ARGS=(--jvm-max-heap 6g)
sig_bg "$stage" entity-resolution TERM ready_pidfile STUB_FS_COPY_HANG=30
STAGE_ARGS=()
sc_t_eq "J10 SIGTERM during the ER input copy: exit 143, FAILED, signal TERM, ResolveCli never started" \
  '143 "FAILED" "signal" "TERM" 0' "${rc} $(rf '.status, .failure, .signal' | paste -sd ' ') $(cp_runs)"
sig_seconds_ok "J10 ... the stage"
if job_gone; then sc_t_pass "J10 ... the copy was stopped"; else sc_t_fail "J10 ... the copy was stopped (the stub copy still runs)"; fi

# Review finding 1: a TERM while a final record (stage_fail) is being published keeps that record.
sig_bg "$stage" entity-resolution TERM ready_slow_upload STUB_RESOLVE_RC=2 STUB_S3_SLOW_FAILED=2
sc_t_eq "J10 SIGTERM during the stage_fail publish: exit 143, the resolve-failed record kept (no signal member, exitStatus 2)" \
  '143 "FAILED" "resolve-failed" null 2' "${rc} $(rf '.status, .failure, .signal, .exitStatus' | paste -sd ' ')"
sc_t_grep "J10 ... the written record was published again" 'publishing the written entity-resolution stage record again' <(printf '%s\n' "$out")

# Review finding 6: the Spark stage's signal path (the trap_record branch without the ER members).
sig_bg "$stage" spark TERM ready_pidfile STUB_SPARK_HANG=30
sc_t_eq "J10 SIGTERM while spark-submit runs: exit 143, FAILED, signal TERM, exitStatus 143, the jvm member, no ER heap" \
  '143 "FAILED" "signal" "TERM" 143 "hadoop-envvars" null' \
  "${rc} $(rf '.status, .failure, .signal, .exitStatus, .jvm.javaSource, .jvmMaxHeap' | paste -sd ' ')"
sig_seconds_ok "J10 ... the Spark stage"
if job_gone; then sc_t_pass "J10 ... the Spark job was stopped"; else sc_t_fail "J10 ... the Spark job was stopped"; fi

# Review finding 4: an unknown stage is a usage error before the traps; no record is written.
run_stage "$stage" bogus-stage ""
sc_t_eq "J10 an unknown stage: exit 2, and no object at all in the stub reports bucket" '2 0' \
  "${rc} $(find "$STUB_S3_DIR" -type f 2>/dev/null | wc -l | tr -d ' ')"
sc_t_grep "J10 ... the message names the stage and the valid ones" 'unknown stage: bogus-stage \(hadoop, entity-resolution or spark\)' <(printf '%s\n' "$out")

# Unrecorded exits, in private copies with an injected failure right before the job.
# shellcheck disable=SC2016 # literal shell text of the step script
m="$(stage_copy inject-false)"
sed -i 's|^    export_dir="\$work/hadoop-export"$|    false\n    export_dir="$work/hadoop-export"|' "$m"
if grep -qx '    false' "$m"; then
  run_stage "$m" entity-resolution ""
  sc_t_eq "J10 an unchecked failing command (set -e): exit 1, FAILED, failure unrecorded-exit, exitStatus 1, signal null" \
    '1 "FAILED" "unrecorded-exit" 1 null' "${rc} $(rf '.status, .failure, .exitStatus, .signal' | paste -sd ' ')"
  sc_t_grep "J10 ... the detail says no record was written" 'the entity-resolution stage exited 1 without a stage record: an unchecked command failed' <(rf .failureDetail)
else
  sc_t_fail "J10 injection of an unchecked failure not applied (update this test)"
fi
# shellcheck disable=SC2016 # literal shell text of the step script
m="$(stage_copy inject-die)"
sed -i 's|^    export_dir="\$work/hadoop-export"$|    die 3 "injected environment failure"\n    export_dir="$work/hadoop-export"|' "$m"
if grep -q '^    die 3 "injected environment failure"$' "$m"; then
  run_stage "$m" entity-resolution ""
  sc_t_eq "J10 a die without a record: exit 3, FAILED, unrecorded-exit, exitStatus 3" \
    '3 "FAILED" "unrecorded-exit" 3' "${rc} $(rf '.status, .failure, .exitStatus' | paste -sd ' ')"
  sc_t_grep "J10 ... the die message is the detail" 'exited 3 without a stage record: injected environment failure' <(rf .failureDetail)
else
  sc_t_fail "J10 injection of a die not applied (update this test)"
fi
run_stage "$stage" entity-resolution "" STUB_RESOLVE_RC=2
sc_t_eq "J10 a recorded failure keeps its own failure code (the EXIT trap does not replace it)" '4 "resolve-failed" null' \
  "${rc} $(rf .failure) $(rf .signal)"

STAGE_ARGS=(--jvm-max-heap 6g)
run_stage "$stage" entity-resolution "" STUB_ER_PREFLIGHT=OK STUB_RESOLVE_OOM=1
STAGE_ARGS=()
expect "J10 heap exhaustion (-XX:+ExitOnOutOfMemoryError, exit 3): exit 4, resolve-failed" '4 "FAILED" "resolve-failed"'
sc_t_eq "J10 ... exitStatus 3, outOfMemory true, the preflight verdict kept" '3 true "OK"' \
  "$(rf '.exitStatus, .outOfMemory, .memoryPreflight.verdict' | paste -sd ' ')"
sc_t_grep "J10 ... the detail names the kind of OutOfMemoryError, the heap and the exit" 'ResolveCli exited 3: the JVM ran out of memory \(OutOfMemoryError: Java heap space\) at -Xmx6g and stopped' <(rf .failureDetail)
run_stage "$stage" entity-resolution "" STUB_RESOLVE_OOM=1 STUB_RESOLVE_OOM_KIND=Metaspace
sc_t_grep "J10 ... a non-heap OutOfMemoryError is named as such (Metaspace), not as heap" 'ran out of memory \(OutOfMemoryError: Metaspace\)' <(rf .failureDetail)
sc_t_grep "J10 ... the GC line reaches the step stdout" '^\[0.512s\]\[info\]\[gc\] GC\(7\) Pause Full' <(printf '%s\n' "$out")

run_stage "$stage" entity-resolution ""
sc_t_eq "J10 a successful run: SUCCEEDED, no outOfMemory or signal member" '0 "SUCCEEDED" null null' \
  "${rc} $(rf .status) $(rf .outOfMemory) $(rf .signal)"
sc_t_grep "J10 ... memory samples at the start and the end of the job" 'memory sample start: .*memory sample end: ' <(printf '%s\n' "$out" | tr '\n' ' ')
sc_t_eq "J10 the Spark stage never prints memory samples" 0 "$(run_stage "$stage" spark ""; printf '%s\n' "$out" | grep -c 'memory sample' || true)"

echo "== J11: a real JVM accepts the ResolveCli options and ends an OutOfMemoryError as the stage expects"
# The stub java skips every -X word, so these checks run the machine's own JVM (review finding 6).
if [[ -n "$REAL_JAVA" && -x "$REAL_JAVA" ]]; then
  set +e
  jv_out="$("$REAL_JAVA" -XX:+ExitOnOutOfMemoryError -Xlog:gc:stdout:time,uptime -version 2>&1)"
  jv_rc=$?
  set -e
  sc_t_eq "J11 ${REAL_JAVA} -XX:+ExitOnOutOfMemoryError -Xlog:gc:stdout:time,uptime -version starts and exits 0" 0 "$jv_rc"
  [[ "$jv_rc" -eq 0 ]] || printf '%s\n' "$jv_out" | tail -n 5
  javac_bin="$(dirname "$REAL_JAVA")/javac"
  if [[ -x "$javac_bin" ]]; then
    mkdir -p "${SC_T_TMP}/oom"
    printf '%s\n' 'public class Oom {' \
      '  public static void main(String[] a) {' \
      '    java.util.List<long[]> keep = new java.util.ArrayList<>();' \
      '    while (true) keep.add(new long[1 << 17]);' \
      '  }' \
      '}' >"${SC_T_TMP}/oom/Oom.java"
    "$javac_bin" -d "${SC_T_TMP}/oom" "${SC_T_TMP}/oom/Oom.java"
    set +e
    "$REAL_JAVA" -cp "${SC_T_TMP}/oom" -XX:+ExitOnOutOfMemoryError "-Xlog:gc:stdout:time,uptime" -Xmx32m Oom \
      >"${SC_T_TMP}/oom/stdout" 2>"${SC_T_TMP}/oom/stderr"
    oom_rc=$?
    set -e
    sc_t_eq "J11 heap exhaustion under -XX:+ExitOnOutOfMemoryError exits 3 (the code the stage maps to outOfMemory)" 3 "$oom_rc"
    sc_t_grep "J11 ... with the line the stage looks for, on stdout" '^Terminating due to java\.lang\.OutOfMemoryError: Java heap space$' "${SC_T_TMP}/oom/stdout"
    sc_t_grep "J11 ... and GC lines with the time and uptime decorators on stdout" '^\[[0-9]{4}-[0-9]{2}-[0-9]{2}T[^]]+\]\[[0-9.]+s\] GC\([0-9]+\) Pause' "${SC_T_TMP}/oom/stdout"
  else
    printf '    SKIP J11 heap exhaustion: no javac next to %s (a JRE without the compiler); the exit-code check did not run\n' "$REAL_JAVA"
  fi
else
  printf '    SKIP J11: no java found (JAVA_HOME or PATH); the real-JVM checks did not run\n'
fi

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
m="$(mutate mj7 's/^  extra=",\\"failure\\":\\"\${failure}\\",\\"failureDetail\\":\\"\$(json_text "\$msg")\\""$/  extra=""/' 'failureDetail\":\"$(json_text "$msg")\""')"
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
m="$(mutate mj11 's#^    \[\[ -z "\$jvm_max_heap" \]\] || jvm_opts+=(.*$#    :#' 'jvm_opts+=("-Xmx')"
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
m="$(mutate mj12 's#^  ER_STDERR_JSON=",\\"erStderr\\".*$#  ER_STDERR_JSON=""#' 'ER_STDERR_JSON=",\"erStderr\"')"
if [[ -n "$m" ]]; then
  STAGE_ARGS=(--jvm-max-heap 10g)
  run_stage "$m" entity-resolution "" STUB_ER_PREFLIGHT=OK
  STAGE_ARGS=()
  bites MJ12 "without the ER stderr members the record has no erStderr member, so the J9 verbatim checks bite" \
    '[[ "$(rf .erStderr)" == "null" ]]'
else
  sc_t_fail "MJ12 not applied (the stderr read changed; update this test)"
fi

m="$(mutate mj13 "/^trap 'on_signal TERM 15' TERM\$/d" "trap 'on_signal TERM 15' TERM")"
if [[ -n "$m" ]]; then
  sig_stage "$m" TERM
  bites MJ13 "without the TERM trap a SIGTERM leaves the RUNNING record and no FAILED one (as in p15-10k-01), so the J10 signal check bites" \
    '[[ "$(rf .status)" == "\"RUNNING\"" && "$rc" -eq 143 ]]'
  # The orphaned stub job of the untrapped stage (the p15-10k-01 pattern) is stopped here.
  orphan="$(cat "$PIDFILE" 2>/dev/null || true)"
  [[ ! "$orphan" =~ ^[0-9]+$ ]] || kill -TERM "$orphan" 2>/dev/null || true
else
  sc_t_fail "MJ13 not applied (the TERM trap changed; update this test)"
fi

m="$(mutate mj14 's/^    jvm_opts=(-XX:+ExitOnOutOfMemoryError /    jvm_opts=(/' 'jvm_opts=(-XX:+ExitOnOutOfMemoryError')"
if [[ -n "$m" ]]; then
  STAGE_ARGS=(--jvm-max-heap 10g)
  run_stage "$m" entity-resolution ""
  STAGE_ARGS=()
  bites MJ14 "without -XX:+ExitOnOutOfMemoryError the J9 command check bites" \
    '! grep -q -- "-cp [^ ]*entity-resolution.jar -XX:+ExitOnOutOfMemoryError " "$STUB_JAVA_LOG"'
else
  sc_t_fail "MJ14 not applied (the JVM options changed; update this test)"
fi

m="$(mutate mj15 's/publish_record "" "" "RUNNING"/true/' 'publish_record "" "" "RUNNING"')"
if [[ -n "$m" ]]; then
  sig_stage "$m" TERM
  bites MJ15 "without the RUNNING publication no RUNNING record appears before the signal, so the J10 RUNNING check bites" \
    '[[ -z "$RUNNING_REC" ]]'
else
  sc_t_fail "MJ15 not applied (the RUNNING publication changed; update this test)"
fi

# shellcheck disable=SC2016 # literal shell text of the step script
m="$(mutate mj16 's/^  "\$@" &$/  "$@"; sleep 0 \&/' '  "$@" &')"
if [[ -n "$m" ]]; then
  sig_stage "$m" TERM
  bites MJ16 "with the job in the foreground the trap waits for the job (bash defers it), so the J10 8-second check bites" \
    '((SIG_SECONDS > 8))'
else
  sc_t_fail "MJ16 not applied (run_job changed; update this test)"
fi

m="$(mutate mj17 's/^  \[\[ "\$JOB_MEM_SAMPLES" != "1" \]\] || mem_sample start$/  :/' '|| mem_sample start')"
if [[ -n "$m" ]]; then
  run_stage "$m" entity-resolution ""
  bites MJ17 "without the start sample the J10 memory-sample check bites" '! grep -q "memory sample start: " <<<"$out"'
else
  sc_t_fail "MJ17 not applied (the memory sampler changed; update this test)"
fi

m="$(mutate mj18 's/^  elif \[\[ "\$RECORD_FINAL" == "1" && -s "\$work\/\${stage}.json" \]\]; then$/  elif false; then/' 'elif [[ "$RECORD_FINAL" == "1" && -s')"
if [[ -n "$m" ]]; then
  sig_bg "$m" entity-resolution TERM ready_slow_upload STUB_RESOLVE_RC=2 STUB_S3_SLOW_FAILED=2
  bites MJ18 "without re-publishing the written final record a signal during its publish replaces it with FAILED/signal, so the J10 stage_fail check bites" \
    '[[ "$(rf .failure)" == "\"signal\"" ]]'
else
  sc_t_fail "MJ18 not applied (on_signal changed; update this test)"
fi

# shellcheck disable=SC2016 # literal shell text of the step script
m="$(mutate mj19 's|^    run_aux run_teed "\$work/er-copy.out"|    run_teed "$work/er-copy.out"|' 'run_aux run_teed "$work/er-copy.out"')"
if [[ -n "$m" ]]; then
  STAGE_ARGS=(--jvm-max-heap 6g)
  sig_bg "$m" entity-resolution TERM ready_pidfile STUB_FS_COPY_HANG=12
  STAGE_ARGS=()
  bites MJ19 "with the input copy in the foreground the trap waits for the copy, so the J10 copy check bites" '((SIG_SECONDS > 8))'
else
  sc_t_fail "MJ19 not applied (the input copy changed; update this test)"
fi

# shellcheck disable=SC2016 # literal awk text of the step script
m="$(mutate mj20 's/{ s += \$1 } END { print s + 0 }/{ s += 0 } END { print s + 0 }/' '{ s += $1 } END { print s + 0 }')"
if [[ -n "$m" ]]; then
  sig_stage "$m" TERM
  bites MJ20 "with the RSS sum dropped the start sample shows jobTreeRss=0kB, so the J10 RSS check bites" 'grep -q "memory sample start: .*jobTreeRss=0kB" <<<"$out"'
else
  sc_t_fail "MJ20 not applied (the RSS sum changed; update this test)"
fi

m="$(mutate mj21 's/^  hadoop | entity-resolution | spark) ;;$/  hadoop | entity-resolution | spark | bogus-stage) ;;/' 'hadoop | entity-resolution | spark) ;;')"
if [[ -n "$m" ]]; then
  run_stage "$m" bogus-stage ""
  bites MJ21 "without the stage check an unknown stage reaches the EXIT trap and writes a record, so the J10 unknown-stage check bites" \
    '[[ "$(find "$STUB_S3_DIR" -type f 2>/dev/null | wc -l | tr -d " ")" != "0" ]]'
else
  sc_t_fail "MJ21 not applied (the stage check changed; update this test)"
fi

# Work order 29: the version label of the memory preflight line.
STAGE_ARGS=(--jvm-max-heap 6g)
m="$(mutate mj22 's/(er-memory-preflight-v\[1-9\]\[0-9\]{0,5})/er-memory-preflight-v1/' '(er-memory-preflight-v[1-9][0-9]{0,5})')"
if [[ -n "$m" ]]; then
  run_stage "$m" entity-resolution "" STUB_ER_PREFLIGHT=OK STUB_ER_PREFLIGHT_LINES="$ER_PRE_V2"
  bites MJ22 "with the v1-only label of before work order 29 the v2 line is not parsed (memoryPreflight and erStderr.memoryPreflight null) and the table differs, so the J9b checks bite" \
    '[[ "$(rf .memoryPreflight) $(rf .erStderr.memoryPreflight)" == "null null" && "$(pre_table "$m")" != "$PRE_TABLE_WANT" ]]'
else
  sc_t_fail "MJ22 not applied (the preflight regex changed; update this test)"
fi

# shellcheck disable=SC2016 # literal shell text of the step script
m="$(mutate mj23 's/\\"version\\":\\"\${BASH_REMATCH\[1\]}\\"/\\"version\\":\\"er-memory-preflight-v1\\"/' '\"version\":\"${BASH_REMATCH[1]}\"')"
if [[ -n "$m" ]]; then
  run_stage "$m" entity-resolution "" STUB_ER_PREFLIGHT=OK STUB_ER_PREFLIGHT_LINES="$ER_PRE_V2"
  bites MJ23 "with the literal v1 label in the record a v2 line is recorded as er-memory-preflight-v1, so the J9b label check bites" \
    '[[ "$(rf .memoryPreflight.version)" == "\"er-memory-preflight-v1\"" ]]'
else
  sc_t_fail "MJ23 not applied (the memoryPreflight member changed; update this test)"
fi

m="$(mutate mj24 's/(er-memory-preflight-v\[1-9\]\[0-9\]{0,5})/(er-memory-preflight-v[^:]*)/' 'v[1-9][0-9]{0,5})')"
if [[ -n "$m" ]]; then
  run_stage "$m" entity-resolution "" STUB_ER_PREFLIGHT=OK \
    STUB_ER_PREFLIGHT_LINES="$(printf '%s\n' "$ER_PRE_V2" "${PRE_BAD[@]#*|}")"
  bites MJ24 "with any label accepted a malformed line replaces the v2 line in the record, so the J9b malformed-line check bites" \
    '[[ "$(rf .erStderr.memoryPreflight)" != "\"${ER_PRE_V2}\"" ]]'
else
  sc_t_fail "MJ24 not applied (the preflight regex changed; update this test)"
fi
STAGE_ARGS=()

sc_t_done "test-emr-stage-jvm"
