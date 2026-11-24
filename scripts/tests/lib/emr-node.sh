#!/usr/bin/env bash
# Shared fixture of the EMR primary node for the tests of infra/emr/steps/scholarchain-stage.sh
# (Phase 14 repairs 22 and 23, EMR-provided S3 classpath). Owner: infra-engineer. Sourced, never run.
#
# emr_node_paths_sed <root> <file>: rewrites, in place, the node paths that the step script reads
#   for the classpath (/etc/spark/conf, /etc/hadoop/conf and the diagnostic directories
#   /usr/share/aws, /usr/lib/hadoop, /usr/lib/spark) to <root><path>. Removing <root> restores the
#   file, so a test can still prove that its copy differs only in those paths.
# emr_node_fixture <root> [<variant>...]: writes a node under <root> that models what EMR leaves on
#   an emr-spark-8.1.0 primary node (the layout is a model, not observed; no AWS page lists it):
#     <root>/usr/share/aws/aws-java-sdk-v2/bundle-2.44.5.jar  holds SdkException and S3Client
#     <root>/usr/share/aws/aws-java-sdk-v2-core/sdk-core-2.44.5.jar  holds SdkException only (the
#        SDK core without the S3 service module)
#     <root>/usr/lib/hadoop/hadoop-aws.jar     holds org/apache/hadoop/fs/s3a/S3AFileSystem.class
#        (one of Hadoop's own jars, on the launcher's classpath without HADOOP_CLASSPATH)
#     <root>/usr/lib/hadoop-lzo/lib/hadoop-lzo.jar  an unrelated jar that hadoop-env.sh adds
#     <root>/usr/share/aws/emr/goodies/lib/emr-spark-goodies.jar  holds an unrelated class
#     <root>/etc/spark/conf/spark-defaults.conf  spark.driver.extraClassPath and
#        spark.executor.extraClassPath (with a repeated entry, an empty entry and a /docker path
#        that does not exist, as EMR writes them), EMR_NODE_DRIVER_CP / EMR_NODE_EXECUTOR_CP
#     <root>/etc/hadoop/conf/mapred-site.xml  mapreduce.framework.name = yarn and
#        mapreduce.application.classpath = EMR_NODE_MAPRED_CP, mapreduce.jobhistory.address
#     <root>/etc/hadoop/conf/yarn-site.xml    yarn.nodemanager.aux-services = mapreduce_shuffle,spark_shuffle
#        and yarn.application.classpath = EMR_NODE_YARN_CP ($VAR entries, then <root>/usr/lib/hadoop/*
#        as a plain path; a model, not observed)
#     <root>/etc/hadoop/conf/hadoop-env.sh    export HADOOP_CLASSPATH="$HADOOP_CLASSPATH:<lzo>/*"
#   Variants: no-sdk-driver / no-sdk-executor (the SDK entry left out of that list), sdk-core-driver
#   / sdk-core-executor (that list's SDK entry is the core-only directory), no-executor
#   (spark.executor.extraClassPath absent), no-spark-defaults, mapred-unset (no classpath
#   property), mapred-absent (no mapred-site.xml), mapred-final (the property marked final),
#   mapred-colon / mapred-cps (the base written in Hadoop's colon form or with <CPS>), mapred-sdk
#   (the base also lists the SDK directory as a plain path), bad-entry (an entry with a space in the
#   driver list), cps-in-executor (an executor entry holding <CPS>), hadoop-env-clobber
#   (hadoop-env.sh assigns HADOOP_CLASSPATH without keeping $HADOOP_CLASSPATH), no-s3a (no
#   hadoop-aws.jar on the node), long-cp (1000 more of Hadoop's own jars under
#   <root>/usr/lib/hadoop/lib with long names, so the line of `hadoop classpath --glob` is longer
#   than 131072 bytes, Linux MAX_ARG_STRLEN; Phase 14 repair 24), yarn-cp-vars (yarn.application.classpath
#   holds only $VAR entries), no-aws-executor (hadoop-aws.jar not on spark.executor.extraClassPath).
#   It sets EMR_NODE_CLIENT_CP (the expected HADOOP_CLASSPATH entries), EMR_NODE_MR_CP (the expected
#   -D mapreduce.application.classpath value), EMR_NODE_SDK_JAR, EMR_NODE_SDK_CORE_JAR,
#   EMR_NODE_MAPRED_CP, EMR_NODE_MR_DEFAULT and EMR_NODE_YARN_CP.
#   Java runtime (Phase 14 repair 25; a model, the directory names are not observed):
#     <root>/usr/lib/jvm/java-17-amazon-corretto.x86_64/bin/java   stub JVM, class files up to 61
#     <root>/usr/lib/jvm/java-1.8.0-amazon-corretto.x86_64/bin/java stub JVM, class files up to 52
#     <root>/usr/lib/jvm/java-21-amazon-corretto.x86_64/bin/java   stub JVM, class files up to 65
#        (_emr_node_jvm: -XshowSettings:properties, and -cp runs that fail with
#        UnsupportedClassVersionError when the main class is newer than the JVM)
#     <root>/opt/scholarchain/lib/{hadoop,entity-resolution,spark-analytics}.jar  zip files whose
#        class entries carry real class file headers (major 61 for scholarchain/ classes; the ER
#        jar also holds a shaded Scala class at 52, and a multi-release entry and a dependency
#        outside scholarchain/ at 65, which the check must ignore)
#     <root>/etc/spark/conf/spark-env.sh   export JAVA_HOME=<Java 17 home> (and output on stdout)
#     <root>/etc/hadoop/conf/core-site.xml fs.defaultFS = hdfs://ip-10-0-0-1.ec2.internal:8020
#   JVM variants: no-java17 (no Java 17 installed), er-dep-65 (a scholarchain/ class of the ER jar
#   at 65), er-no-main (the ER jar without ResolveCli), er-bad-magic (ResolveCli without a class
#   header), spark-env-java8 / spark-env-java21 / spark-env-no-java-home / spark-env-absent,
#   executor-java8 (spark.executorEnv.JAVA_HOME = Java 8), executor-java17 (appMaster and executor
#   JAVA_HOME = Java 17), executor-var (spark.executorEnv.JAVA_HOME = a literal $JAVA_HOME). It sets
#   EMR_NODE_JAVA17_HOME, EMR_NODE_JAVA8_HOME and EMR_NODE_JAVA21_HOME.
# emr_node_spark_submit <file>: a stub spark-submit that models bin/spark-class (see there).
# emr_node_effective_cp <root>: models `hadoop classpath --glob` on that node for the current
#   HADOOP_CLASSPATH: <root>/etc/hadoop/conf, Hadoop's own jars (<root>/usr/lib/hadoop/*.jar and
#   lib/*.jar), then HADOOP_CLASSPATH as <root>/etc/hadoop/conf/hadoop-env.sh leaves it, with dir/*
#   expanded to the dir's jars (a missing dir expands to nothing, as in the JVM).
# emr_node_missing_class <separator regex> <class file>...: reads the list on stdin (never as one
#   argv string, which Linux limits to 131072 bytes); exit 0 when entries of the list provide every
#   class file (dir/* means the dir's jars); otherwise prints the first missing class file and
#   exits 1. Used by the test stubs to model JVM class loading.
# shellcheck disable=SC2034 # the EMR_NODE_* variables are outputs read by the sourcing test

emr_node_paths_sed() {
  local root="$1" file="$2"
  sed -i -e "s|/etc/spark/conf|${root}/etc/spark/conf|g" -e "s|/etc/hadoop/conf|${root}/etc/hadoop/conf|g" \
    -e "s|/usr/share/aws|${root}/usr/share/aws|g" -e "s|/usr/lib/hadoop|${root}/usr/lib/hadoop|g" \
    -e "s|/usr/lib/spark|${root}/usr/lib/spark|g" -e "s|/usr/lib/jvm|${root}/usr/lib/jvm|g" "$file"
}

# _emr_node_class_jar <jar> <entry>=<major>...: a zip file whose entries are class files with the
# CAFEBABE magic and the given class file major version (an entry without =<major> is empty).
_emr_node_class_jar() {
  mkdir -p "$(dirname "$1")"
  python3 -I -S -c '
import sys, zipfile
with zipfile.ZipFile(sys.argv[1], "w", zipfile.ZIP_DEFLATED) as z:
    for spec in sys.argv[2:]:
        name, _, major = spec.partition("=")
        z.writestr(name, b"\xca\xfe\xba\xbe\x00\x00" + int(major).to_bytes(2, "big") + b"\x00" * 24 if major else b"")
' "$@"
}

# _emr_node_jvm <home> <class version> <specification version>: a stub JVM at <home>/bin/java that
# models the JVM behaviour the step script relies on (Phase 14 repair 25):
#   java -XshowSettings:properties -version  prints java.class.version and java.specification.version
#     on stderr (exit 1 with a VM error when STUB_JAVA_PROPS_FAIL names this home);
#   java -cp <jar> [-X...]... <main class> <args>  (the -X words, Phase 15 work orders 13 and 22, are
#                                            only logged) reads the main class's class file major version from the
#     jar and, when it is above <class version>, fails exactly like the JVM of p14-sample-06 (JNI
#     error, UnsupportedClassVersionError naming both versions, exit 1); a missing class is "Could
#     not find or load main class" (exit 1). Otherwise it runs the stub program of the main class:
#       ResolveCli: with STUB_RESOLVE_RC != 0 prints a refusal on stderr (with a quoted value, an
#         e-mail address and a token=value pair that the excerpt must redact) and exits with it;
#         else writes <--out>/run=$STUB_ER_RUN_ID/{run-manifest.json,part-0} (STUB_ER_NO_MANIFEST=1
#         leaves out the manifest) and prints the run line; with STUB_ER_PREFLIGHT=<verdict> it
#         first prints the er-memory-preflight-v2 line on stderr (or, with
#         STUB_ER_PREFLIGHT_LINES set, those lines verbatim instead: work order 29), and on
#         success the resources line (STUB_ER_PREFLIGHT_JUNK=1 adds wrong-shape lines);
#       GraphAnalyticsJob: with STUB_SPARK_RC != 0 prints an exception on stderr and exits with it;
#         else prints "graph analytics run $STUB_SPARK_RUN_ID -> <run dir>" (the run directory is
#         $STUB_SPARK_PRINTED or the s3a spelling of the canonical one).
#   Every call appends "<java binary>|<arguments>" to $STUB_JAVA_LOG and, for -cp calls,
#   "java|<HADOOP_CLASSPATH>" to $STUB_HCALLS (when set).
_emr_node_jvm() {
  local home="$1"
  mkdir -p "${home}/bin"
  {
    echo '#!/usr/bin/env bash'
    echo 'set -euo pipefail'
    printf 'JVM_HOME=%q\nJVM_CLASS=%q\nJVM_SPEC=%q\n' "$home" "$2" "$3"
    cat <<'JVM'
( IFS=' '; printf '%s|%s\n' "$0" "$*" ) >>"${STUB_JAVA_LOG:-/dev/null}"
if [[ "${1:-}" == "-XshowSettings:properties" && "${2:-}" == "-version" && $# -eq 2 ]]; then
  if [[ "${STUB_JAVA_PROPS_FAIL:-}" == "$JVM_HOME" ]]; then
    echo "Error occurred during initialization of VM (stub failure requested)" >&2
    exit 1
  fi
  {
    echo 'Property settings:'
    echo '    file.encoding = UTF-8'
    printf '    java.class.version = %s.0\n' "$JVM_CLASS"
    printf '    java.home = %s\n' "$JVM_HOME"
    printf '    java.specification.version = %s\n' "$JVM_SPEC"
    echo '    java.vendor = Amazon.com Inc.'
    echo ''
    printf 'openjdk version "%s" (stub)\n' "$JVM_SPEC"
  } >&2
  exit 0
fi
[[ "${1:-}" == "-cp" && $# -ge 3 ]] || { echo "stub java: unexpected call: $*" >&2; exit 254; }
[[ -z "${STUB_HCALLS:-}" ]] || printf 'java|%s\n' "${HADOOP_CLASSPATH:-}" >>"$STUB_HCALLS"
jar="$2"
shift 2
# JVM options between the class path and the main class (-Xmx<size>, Phase 15 work order 13;
# -XX:+ExitOnOutOfMemoryError and -Xlog:..., work order 22), recorded in $STUB_JAVA_LOG with every
# other argument.
while [[ "${1:-}" == -X* ]]; do shift; done
[[ $# -ge 1 ]] || { echo "stub java: no main class" >&2; exit 254; }
main="$1"
shift
cls="${main//.//}.class"
if ! need="$(python3 -I -S -c 'import sys, zipfile; d = zipfile.ZipFile(sys.argv[1]).read(sys.argv[2]); print(int.from_bytes(d[6:8], "big"))' "$jar" "$cls" 2>/dev/null)"; then
  echo "Error: Could not find or load main class ${main}" >&2
  exit 1
fi
if ((need > JVM_CLASS)); then
  echo 'Error: A JNI error has occurred, please check your installation and try again' >&2
  echo "Exception in thread \"main\" java.lang.UnsupportedClassVersionError: ${cls%.class} has been compiled by a more recent version of the Java Runtime (class file version ${need}.0), this version of the Java Runtime only recognizes class file versions up to ${JVM_CLASS}.0" >&2
  echo '        at java.lang.ClassLoader.defineClass1(Native Method)' >&2
  echo '        at java.lang.ClassLoader.defineClass(ClassLoader.java:756)' >&2
  echo '        at sun.launcher.LauncherHelper.checkAndLoadMain(LauncherHelper.java:621)' >&2
  exit 1
fi
case "$main" in
  scholarchain.er.pipeline.ResolveCli)
    out=""
    while [[ $# -gt 0 ]]; do
      [[ "$1" == "--out" ]] && out="$2"
      shift
    done
    # STUB_ER_PREFLIGHT=<verdict>: the memory preflight line on stderr first (MemoryPreflight.line
    # shape, label er-memory-preflight-v2 since Phase 15 work order 28), and on success the
    # resources line; STUB_ER_PREFLIGHT_JUNK=1 adds lines of a wrong shape. STUB_ER_PREFLIGHT_LINES
    # (newline-separated, work order 29) replaces the default preflight line with these lines,
    # verbatim and in order (a real v2 line, a historical v1 line, malformed lines).
    if [[ -n "${STUB_ER_PREFLIGHT:-}" ]]; then
      [[ "${STUB_ER_PREFLIGHT_JUNK:-0}" != "1" ]] ||
        echo "entity-resolution: memory preflight er-memory-preflight-v2: candidates=12 'Ada Example' verdict=OK" >&2
      if [[ -n "${STUB_ER_PREFLIGHT_LINES:-}" ]]; then
        printf '%s\n' "$STUB_ER_PREFLIGHT_LINES" >&2
      else
        echo "entity-resolution: memory preflight er-memory-preflight-v2: candidates=233500 mentions=31500 liveFloor=0,70 GiB recommendedXmx=1.05 GiB maxHeap=10.00 GiB verdict=${STUB_ER_PREFLIGHT}" >&2
      fi
    fi
    # STUB_RESOLVE_HANG=<seconds> (work order 22): after the preflight line, write this process's
    # ID to $STUB_RESOLVE_PIDFILE and sleep, so a test can signal the stage while the job runs.
    # STUB_RESOLVE_OOM=1: exit like -XX:+ExitOnOutOfMemoryError (message on stdout, exit 3), with
    # the kind STUB_RESOLVE_OOM_KIND (default "Java heap space").
    if [[ -n "${STUB_RESOLVE_HANG:-}" ]]; then
      printf '%s\n' "$$" >"${STUB_RESOLVE_PIDFILE:-/dev/null}"
      sleep "$STUB_RESOLVE_HANG"
    fi
    if [[ "${STUB_RESOLVE_OOM:-0}" == "1" ]]; then
      echo "[0.512s][info][gc] GC(7) Pause Full (G1 Compaction Pause) 6141M->6139M(6144M) 812.000ms"
      echo "Terminating due to java.lang.OutOfMemoryError: ${STUB_RESOLVE_OOM_KIND:-Java heap space}"
      exit 3
    fi
    if [[ "${STUB_RESOLVE_RC:-0}" != "0" ]]; then
      echo "entity-resolution: export record 'Ada Example' (ada@example.org) is malformed; token=abc123" >&2
      exit "$STUB_RESOLVE_RC"
    fi
    if [[ -n "${STUB_ER_PREFLIGHT:-}" ]]; then
      [[ "${STUB_ER_PREFLIGHT_JUNK:-0}" != "1" ]] ||
        echo "entity-resolution: resources candidates=1 mentions=x readMs=1" >&2
      echo "entity-resolution: resources candidates=233500 mentions=31500 readMs=29000 resolveMs=53000 writeMs=36000 maxHeapBytes=10737418240" >&2
    fi
    mkdir -p "${out}/run=${STUB_ER_RUN_ID}"
    [[ "${STUB_ER_NO_MANIFEST:-0}" == "1" ]] || printf '{"runId":"%s"}\n' "$STUB_ER_RUN_ID" >"${out}/run=${STUB_ER_RUN_ID}/run-manifest.json"
    printf 'x\n' >"${out}/run=${STUB_ER_RUN_ID}/part-0"
    echo "entity-resolution run ${STUB_ER_RUN_ID} -> ${out}/run=${STUB_ER_RUN_ID}"
    ;;
  scholarchain.spark.cli.GraphAnalyticsJob)
    # STUB_SPARK_HANG=<seconds> (work order 22): write this process's ID to $STUB_RESOLVE_PIDFILE and
    # sleep, so a test can signal the Spark stage while the job runs.
    if [[ -n "${STUB_SPARK_HANG:-}" ]]; then
      printf '%s\n' "$$" >"${STUB_RESOLVE_PIDFILE:-/dev/null}"
      sleep "$STUB_SPARK_HANG"
    fi
    if [[ "${STUB_SPARK_RC:-0}" != "0" ]]; then
      echo 'Exception in thread "main" java.io.FileNotFoundException: No such file or directory: s3://stub-curated/curated/entity-resolution/run=x/run-manifest.json' >&2
      echo '        at org.apache.hadoop.fs.s3a.S3AFileSystem.s3GetFileStatus(S3AFileSystem.java:4123)' >&2
      exit "$STUB_SPARK_RC"
    fi
    echo "graph analytics run ${STUB_SPARK_RUN_ID} -> ${STUB_SPARK_PRINTED:-s3a://stub-graph/graph/spark-graph-analytics/run=${STUB_SPARK_RUN_ID}}"
    echo '{ "report": "stub" }'
    ;;
  *) echo "stub java: no stub program for ${main}" >&2; exit 254 ;;
esac
JVM
  } >"${home}/bin/java"
  chmod 0755 "${home}/bin/java"
}

# emr_node_spark_submit <file>: writes a stub spark-submit that models bin/spark-class (Phase 14
# repair 25): it appends "spark-submit|<HADOOP_CLASSPATH>|<arguments>" to $STUB_HCALLS and
# "JAVA_HOME=<value>" to $STUB_SPARK_SUBMIT_ENV, sources
# $STUB_EMR_ROOT/etc/spark/conf/spark-env.sh with `set -a` when it exists, runs
# $JAVA_HOME/bin/java (or the java on PATH when JAVA_HOME is empty) as
# `java -cp <application jar> <--class> <application arguments>`, and appends the runner to
# $STUB_SPARK_RUNNER. It accepts only --master yarn, --deploy-mode client and --class before the jar.
emr_node_spark_submit() {
  cat >"$1" <<'STUB'
#!/usr/bin/env bash
set -euo pipefail
( IFS=' '; printf 'spark-submit|%s|%s\n' "${HADOOP_CLASSPATH:-}" "$*" ) >>"$STUB_HCALLS"
printf 'JAVA_HOME=%s\n' "${JAVA_HOME:-}" >>"${STUB_SPARK_SUBMIT_ENV:-/dev/null}"
cls=""
master=""
while [[ $# -gt 0 && "$1" == --* ]]; do
  case "$1" in
    --master) master="$2"; shift 2 ;;
    --deploy-mode) [[ "$2" == "client" ]] || { echo "stub spark-submit: deploy mode $2" >&2; exit 254; }; shift 2 ;;
    --class) cls="$2"; shift 2 ;;
    *) echo "stub spark-submit: unexpected option $1" >&2; exit 254 ;;
  esac
done
[[ -n "$cls" && $# -ge 1 ]] || { echo "stub spark-submit: no --class or no jar" >&2; exit 254; }
printf 'master=%s\n' "${master:-default}" >>"${STUB_SPARK_SUBMIT_ENV:-/dev/null}"
jar="$1"
shift
if [[ -e "${STUB_EMR_ROOT}/etc/spark/conf/spark-env.sh" ]]; then
  set -a
  # shellcheck source=/dev/null
  . "${STUB_EMR_ROOT}/etc/spark/conf/spark-env.sh"
  set +a
fi
if [[ -n "${JAVA_HOME:-}" ]]; then runner="${JAVA_HOME}/bin/java"; else runner="java"; fi
printf '%s\n' "$runner" >>"${STUB_SPARK_RUNNER:-/dev/null}"
exec "$runner" -cp "$jar" "$cls" "$@"
STUB
  chmod 0755 "$1"
}

# _emr_node_jar <jar> <entry>...: a zip file holding empty entries.
_emr_node_jar() {
  mkdir -p "$(dirname "$1")"
  python3 -I -S -c '
import sys, zipfile
with zipfile.ZipFile(sys.argv[1], "w") as z:
    for n in sys.argv[2:]:
        z.writestr(n, b"")
' "$@"
}

# _emr_node_join <separator> <entry>...: the entries joined, repeated ones dropped.
_emr_node_join() {
  local sep="$1" e out=""
  shift
  local -A seen=()
  for e in "$@"; do
    [[ -z "${seen[$e]:-}" ]] || continue
    seen[$e]=1
    out="${out:+${out}${sep}}${e}"
  done
  printf '%s' "$out"
}

emr_node_fixture() {
  local root="$1" v
  shift
  local -A var=()
  for v in "$@"; do var[$v]=1; done
  [[ "$root" == /* && "$root" != "/" ]] || {
    echo "emr_node_fixture: root must be an absolute test directory" >&2
    return 1
  }
  rm -rf "${root:?}/usr" "${root:?}/etc/spark" "${root:?}/etc/hadoop"
  mkdir -p "${root}/etc/spark/conf" "${root}/etc/hadoop/conf" "${root}/usr/share/aws/emr/security/conf"
  EMR_NODE_SDK_JAR="${root}/usr/share/aws/aws-java-sdk-v2/bundle-2.44.5.jar"
  EMR_NODE_SDK_CORE_JAR="${root}/usr/share/aws/aws-java-sdk-v2-core/sdk-core-2.44.5.jar"
  _emr_node_jar "$EMR_NODE_SDK_JAR" software/amazon/awssdk/core/exception/SdkException.class \
    software/amazon/awssdk/core/SdkClient.class software/amazon/awssdk/services/s3/S3Client.class
  _emr_node_jar "$EMR_NODE_SDK_CORE_JAR" software/amazon/awssdk/core/exception/SdkException.class \
    software/amazon/awssdk/core/SdkClient.class
  [[ -n "${var[no-s3a]:-}" ]] || _emr_node_jar "${root}/usr/lib/hadoop/hadoop-aws.jar" org/apache/hadoop/fs/s3a/S3AFileSystem.class
  _emr_node_jar "${root}/usr/lib/hadoop/hadoop-common.jar" org/apache/hadoop/fs/FileSystem.class
  _emr_node_jar "${root}/usr/lib/hadoop-lzo/lib/hadoop-lzo.jar" com/hadoop/compression/lzo/LzoCodec.class
  _emr_node_jar "${root}/usr/share/aws/emr/goodies/lib/emr-spark-goodies.jar" com/amazon/emr/goodies/Spark.class
  if [[ -n "${var[long-cp]:-}" ]]; then
    python3 -I -S -c '
import os, sys, zipfile
d = sys.argv[1]
os.makedirs(d, exist_ok=True)
for i in range(1, 1001):
    name = "hadoop-shaded-thirdparty-dependency-%04d-%s.jar" % (i, "x" * 110)
    with zipfile.ZipFile(os.path.join(d, name), "w") as z:
        z.writestr("org/example/thirdparty/C%04d.class" % i, b"")
' "${root}/usr/lib/hadoop/lib"
  fi

  local aws_jar="${root}/usr/lib/hadoop/hadoop-aws.jar" sdk="${root}/usr/share/aws/aws-java-sdk-v2/*"
  local core="${root}/usr/share/aws/aws-java-sdk-v2-core/*"
  local goodies="${root}/usr/share/aws/emr/goodies/lib/emr-spark-goodies.jar" sec="${root}/usr/share/aws/emr/security/conf"
  local docker="/docker/usr/share/aws/aws-java-sdk-v2/*"
  local d_sdk="$sdk" e_sdk="$sdk" e_aws="$aws_jar"
  # no-aws-executor: hadoop-aws.jar not on the executor list (the goodies jar stands in, and the
  # repeated entry is dropped like any repeat).
  [[ -z "${var[no-aws-executor]:-}" ]] || e_aws="${root}/usr/share/aws/emr/goodies/lib/emr-spark-goodies.jar"
  [[ -z "${var[no-sdk-driver]:-}" ]] || d_sdk="${root}/usr/share/aws/emr/security/conf"
  [[ -z "${var[no-sdk-executor]:-}" ]] || e_sdk="${root}/usr/share/aws/emr/security/conf"
  [[ -z "${var[sdk-core-driver]:-}" ]] || d_sdk="$core"
  [[ -z "${var[sdk-core-executor]:-}" ]] || e_sdk="$core"
  local bad="" e_bad=""
  [[ -z "${var[bad-entry]:-}" ]] || bad=":${root}/usr/share/aws/with space/*"
  [[ -z "${var[cps-in-executor]:-}" ]] || e_bad=":${root}/usr/share/aws/a<CPS>b/*"
  # As written in spark-defaults.conf: a repeated entry and an empty entry, which the script drops.
  EMR_NODE_DRIVER_CP="${aws_jar}:${d_sdk}::${goodies}:${aws_jar}:${docker}${bad}"
  EMR_NODE_EXECUTOR_CP="${e_aws}:${e_sdk}:${goodies}:${sec}:${docker}${e_bad}"
  EMR_NODE_CLIENT_CP="${aws_jar}:${d_sdk}:${goodies}:${docker}"
  # shellcheck disable=SC2016 # literal $HADOOP_MAPRED_HOME, as EMR and Hadoop write it
  local mh='$HADOOP_MAPRED_HOME/share/hadoop/mapreduce'
  EMR_NODE_MAPRED_CP="${mh}/*,${mh}/lib/*,/usr/lib/hadoop-lzo/lib/*"
  [[ -z "${var[mapred-colon]:-}" ]] || EMR_NODE_MAPRED_CP="${mh}/*:${mh}/lib/*,/usr/lib/hadoop-lzo/lib/*"
  [[ -z "${var[mapred-cps]:-}" ]] || EMR_NODE_MAPRED_CP="${mh}/*<CPS>${mh}/lib/*,/usr/lib/hadoop-lzo/lib/*"
  [[ -z "${var[mapred-sdk]:-}" ]] || EMR_NODE_MAPRED_CP="${EMR_NODE_MAPRED_CP},${sdk}"
  EMR_NODE_MR_DEFAULT="${mh}/*,${mh}/lib/*"
  # shellcheck disable=SC2016 # literal $VAR entries, as YARN writes them
  EMR_NODE_YARN_CP='$HADOOP_CONF_DIR,$HADOOP_COMMON_HOME/*,$HADOOP_COMMON_HOME/lib/*,$HADOOP_HDFS_HOME/*,$HADOOP_YARN_HOME/*'
  [[ -n "${var[yarn-cp-vars]:-}" ]] || EMR_NODE_YARN_CP="${EMR_NODE_YARN_CP},${root}/usr/lib/hadoop/*"
  local base="$EMR_NODE_MAPRED_CP"
  [[ -z "${var[mapred-unset]:-}${var[mapred-absent]:-}" ]] || base="$EMR_NODE_MR_DEFAULT"
  local -a base_items=()
  IFS=',' read -r -a base_items <<<"$base"
  EMR_NODE_MR_CP="$(_emr_node_join ',' "${base_items[@]}" "$e_aws" "$e_sdk" "$goodies" "$sec" "$docker")"

  if [[ -z "${var[no-spark-defaults]:-}" ]]; then
    {
      echo '# written by the test fixture (models EMR spark-defaults.conf)'
      echo 'spark.master                     yarn'
      printf 'spark.driver.extraClassPath      %s\n' "$EMR_NODE_DRIVER_CP"
      echo 'spark.driver.extraLibraryPath    /usr/lib/hadoop/lib/native'
      [[ -n "${var[no-executor]:-}" ]] || printf 'spark.executor.extraClassPath    %s\n' "$EMR_NODE_EXECUTOR_CP"
      echo 'spark.dynamicAllocation.enabled  true'
      [[ -z "${var[executor-java8]:-}" ]] || printf 'spark.executorEnv.JAVA_HOME      %s\n' "${root}/usr/lib/jvm/java-1.8.0-amazon-corretto.x86_64"
      if [[ -n "${var[executor-java17]:-}" ]]; then
        printf 'spark.yarn.appMasterEnv.JAVA_HOME %s\n' "${root}/usr/lib/jvm/java-17-amazon-corretto.x86_64"
        printf 'spark.executorEnv.JAVA_HOME      %s\n' "${root}/usr/lib/jvm/java-17-amazon-corretto.x86_64"
      fi
      # shellcheck disable=SC2016 # literal $JAVA_HOME in the written file
      [[ -z "${var[executor-var]:-}" ]] || echo 'spark.executorEnv.JAVA_HOME      $JAVA_HOME'
    } >"${root}/etc/spark/conf/spark-defaults.conf"
  fi
  if [[ -z "${var[mapred-absent]:-}" ]]; then
    {
      echo '<?xml version="1.0"?>'
      echo '<configuration>'
      echo '  <property><name>mapreduce.framework.name</name><value>yarn</value></property>'
      echo '  <property><name>mapreduce.jobhistory.address</name><value>ip-10-0-0-1.ec2.internal:10020</value></property>'
      if [[ -z "${var[mapred-unset]:-}" ]]; then
        local fin="" xml_value
        xml_value="$(printf '%s' "$EMR_NODE_MAPRED_CP" | sed -e 's/</\&lt;/g' -e 's/>/\&gt;/g')"
        [[ -z "${var[mapred-final]:-}" ]] || fin='<final>true</final>'
        printf '  <property>\n    <name>mapreduce.application.classpath</name>\n    <value>%s</value>%s\n  </property>\n' \
          "$xml_value" "$fin"
      fi
      echo '</configuration>'
    } >"${root}/etc/hadoop/conf/mapred-site.xml"
  fi
  {
    echo '<?xml version="1.0"?>'
    echo '<configuration>'
    echo '  <property><name>yarn.nodemanager.aux-services</name><value>mapreduce_shuffle,spark_shuffle</value></property>'
    printf '  <property>\n    <name>yarn.application.classpath</name>\n    <value>%s</value>\n  </property>\n' \
      "$(printf '%s' "$EMR_NODE_YARN_CP" | sed 's/,/,\n      /g')"
    echo '</configuration>'
  } >"${root}/etc/hadoop/conf/yarn-site.xml"
  {
    echo '# written by the test fixture (models the hadoop-env.sh that the hadoop launcher sources)'
    if [[ -n "${var[hadoop-env-clobber]:-}" ]]; then
      printf 'export HADOOP_CLASSPATH="%s/usr/lib/hadoop-lzo/lib/*"\n' "$root"
    else
      # shellcheck disable=SC2016 # literal $HADOOP_CLASSPATH in the written file
      printf 'export HADOOP_CLASSPATH="$HADOOP_CLASSPATH:%s/usr/lib/hadoop-lzo/lib/*"\n' "$root"
    fi
  } >"${root}/etc/hadoop/conf/hadoop-env.sh"

  # Java runtimes and job jars (Phase 14 repair 25; a model of emr-spark-8.1.0, which installs
  # Java 17, 11 and 8 for Hadoop and 17 and 21 for Spark; the directory names are a model).
  EMR_NODE_JAVA17_HOME="${root}/usr/lib/jvm/java-17-amazon-corretto.x86_64"
  EMR_NODE_JAVA8_HOME="${root}/usr/lib/jvm/java-1.8.0-amazon-corretto.x86_64"
  EMR_NODE_JAVA21_HOME="${root}/usr/lib/jvm/java-21-amazon-corretto.x86_64"
  [[ -n "${var[no-java17]:-}" ]] || _emr_node_jvm "$EMR_NODE_JAVA17_HOME" 61 17
  _emr_node_jvm "$EMR_NODE_JAVA8_HOME" 52 1.8
  _emr_node_jvm "$EMR_NODE_JAVA21_HOME" 65 21
  local lib="${root}/opt/scholarchain/lib" er_extra="scholarchain/er/pipeline/Resolver.class=61"
  [[ -z "${var[er-dep-65]:-}" ]] || er_extra="scholarchain/er/pipeline/Resolver.class=65"
  local er_main="scholarchain/er/pipeline/ResolveCli.class=61"
  [[ -z "${var[er-no-main]:-}" ]] || er_main="scholarchain/er/pipeline/Other.class=61"
  [[ -z "${var[er-bad-magic]:-}" ]] || er_main="scholarchain/er/pipeline/ResolveCli.class"
  _emr_node_class_jar "${lib}/hadoop.jar" META-INF/MANIFEST.MF scholarchain/hadoop/pipeline/PipelineDriver.class=61
  _emr_node_class_jar "${lib}/entity-resolution.jar" META-INF/MANIFEST.MF "$er_main" "$er_extra" \
    scholarchain/shaded/scala/Predef.class=52 META-INF/versions/21/scholarchain/er/pipeline/Mr.class=65 \
    com/example/dep/Lib.class=65
  _emr_node_class_jar "${lib}/spark-analytics.jar" META-INF/MANIFEST.MF \
    scholarchain/spark/cli/GraphAnalyticsJob.class=61 scholarchain/spark/pipeline/GraphAnalyticsPipeline.class=61
  # spark-env.sh as the spark-env classification writes it (JAVA_HOME exported), unless a variant
  # changes it.
  if [[ -z "${var[spark-env-absent]:-}" ]]; then
    {
      echo '# written by the test fixture (models the spark-env.sh that bin/spark-class sources)'
      printf 'export HADOOP_CONF_DIR=%s/etc/hadoop/conf\n' "$root"
      if [[ -n "${var[spark-env-java8]:-}" ]]; then
        printf 'export JAVA_HOME=%s\n' "$EMR_NODE_JAVA8_HOME"
      elif [[ -n "${var[spark-env-java21]:-}" ]]; then
        printf 'export JAVA_HOME=%s\n' "$EMR_NODE_JAVA21_HOME"
      elif [[ -z "${var[spark-env-no-java-home]:-}" ]]; then
        printf 'export JAVA_HOME=%s\n' "$EMR_NODE_JAVA17_HOME"
      fi
      echo 'echo "spark-env.sh output that the model discards"'
    } >"${root}/etc/spark/conf/spark-env.sh"
  fi
  {
    echo '<?xml version="1.0"?>'
    echo '<configuration>'
    echo '  <property><name>fs.defaultFS</name><value>hdfs://ip-10-0-0-1.ec2.internal:8020</value></property>'
    echo '</configuration>'
  } >"${root}/etc/hadoop/conf/core-site.xml"
}

emr_node_effective_cp() {
  local root="$1" user
  user="$(
    set +u
    # shellcheck source=/dev/null
    [[ ! -r "${root}/etc/hadoop/conf/hadoop-env.sh" ]] || source "${root}/etc/hadoop/conf/hadoop-env.sh"
    printf '%s' "${HADOOP_CLASSPATH:-}"
  )"
  python3 -I -S -c '
import glob, os, sys
root, user = sys.argv[1:3]
out = [root + "/etc/hadoop/conf"]
out += sorted(glob.glob(root + "/usr/lib/hadoop/*.jar")) + sorted(glob.glob(root + "/usr/lib/hadoop/lib/*.jar"))
for e in [x for x in user.split(":") if x]:
    if e.endswith("/*"):
        d = e[:-2]
        out += [os.path.join(d, n) for n in sorted(os.listdir(d)) if n.endswith(".jar")] if os.path.isdir(d) else []
    else:
        out.append(e)
print(":".join(out))
' "$root" "$user"
}

emr_node_missing_class() {
  python3 -I -S -c '
import os, re, sys, zipfile
sep = sys.argv[1]
text = sys.stdin.read()
entries = [x.strip() for x in re.split(sep, text) if x.strip()]
def holds(cls):
    for e in entries:
        if e.endswith("/*"):
            d = e[:-2]
            jars = [os.path.join(d, n) for n in sorted(os.listdir(d)) if n.endswith(".jar")] if os.path.isdir(d) else []
        elif e.endswith(".jar"):
            jars = [e]
        else:
            if os.path.isfile(os.path.join(e, cls)):
                return True
            continue
        for j in jars:
            try:
                with zipfile.ZipFile(j) as z:
                    z.getinfo(cls)
                return True
            except (KeyError, OSError, zipfile.BadZipFile):
                pass
    return False
for cls in sys.argv[2:]:
    if not holds(cls):
        print(cls)
        sys.exit(1)
' "$@"
}
