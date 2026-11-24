#!/usr/bin/env bash
# One ScholarChain pipeline stage as an EMR step (command-runner.jar runs it on the primary node).
# Owner: infra-engineer.
#
#   scholarchain-stage.sh hadoop            --code-version SHA --attempt N --execution NAME [--split-max-bytes N]
#   scholarchain-stage.sh entity-resolution --code-version SHA --attempt N --execution NAME [--adjudicator none|fake]
#                                           [--jvm-max-heap <n>g]
#   scholarchain-stage.sh spark             --code-version SHA --attempt N --execution NAME
#
# Stage sizing options (Phase 15 work order 13; the state machine always passes both, from
# Terraform hadoop_split_max_bytes and er_jvm_max_heap_gib_by_input):
#   --split-max-bytes N  (hadoop; 8388608-268435456) passes
#       -D mapreduce.input.fileinputformat.split.maxsize=N to PipelineDriver, so an uncompressed
#       dblp subset is split into several mappers whatever fs.s3a.block.size is (agent-report-20).
#       The record carries splitMaxBytes (null without the option).
#   --jvm-max-heap <n>g  (entity-resolution) runs ResolveCli with -Xmx<n>g (agent-report-22). The
#       record carries jvmMaxHeap (null without the option), and erStderr: the job's
#       `entity-resolution: memory preflight er-memory-preflight-v<N>: ... verdict=<V>` and
#       `entity-resolution: resources ... readMs=.. resolveMs=.. writeMs=..` lines verbatim (each
#       only when it matches its exact shape, which holds a version label, counts, sizes and an
#       enumerated verdict only; otherwise null), plus memoryPreflight (with the version label the
#       line carries: v1 in historical records, v2 since Phase 15 work order 28) and resources with
#       the parsed values. FAILED
#       records carry them too once ResolveCli has run, so a preflight refusal (exit 2) shows its
#       verdict. Without an option the stage runs exactly as before.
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
# MapReduce on YARN (Phase 14 repair 15). The Hadoop stage must run its MapReduce jobs
# distributed on the cluster's YARN, never in Hadoop's LocalJobRunner on the primary node (the
# built-in default of mapreduce.framework.name is "local", and emr-spark-8.1.0 does not select
# Hadoop as an application). Three layers: the clusters carry the mapred-site classification
# mapreduce.framework.name=yarn (infra/terraform/workflow.tf local.emr_configurations); this
# script passes the generic option `-D mapreduce.framework.name=yarn` to PipelineDriver (ToolRunner
# applies it to the job configuration); and after the driver returns, the stage FAILS unless, for
# every sub-stage the driver printed as "stage <name>: RAN", the YARN ResourceManager lists a new
# SUCCEEDED MAPREDUCE application named scholarchain-<name> (the job name every Hadoop job sets,
# which MapReduce uses as the YARN application name). Read-only `yarn application -list` before the
# job and after it, the latter repeated for up to about a minute while the ResourceManager catches
# up. Applications that existed before the job never count.
#
# Verification marker (Phase 14 repair 16). The run ID is a content address (code version,
# configuration, snapshots, attempt), so a rerun with the same --attempt gets the same run ID, and
# the driver skips every sub-stage whose output already has _SUCCESS (SKIPPED_ALREADY_COMPLETE)
# without submitting a job. Such a skip proves nothing about where the output was computed: an
# earlier execution may have written it in LocalJobRunner and failed closed here. So after a fully
# verified Hadoop stage this script writes the marker
#   s3://$SCHOLARCHAIN_REPORTS_BUCKET/reports/pipeline/hadoop-runs/<runId>.json
# (schema hadoop-yarn-verification-v1: runId, runDirectory, codeVersion, configSha256, attempt, and
# one entry per sub-stage with its outcome RAN or EMPTY_INPUT, the YARN application IDs that ran it,
# and the execution that verified it). It is written in exactly one place, after every check below
# has passed and before the SUCCEEDED record; no failure path writes it. Every
# SKIPPED_ALREADY_COMPLETE sub-stage must be covered by the marker of this run ID (same run
# directory, code version, configuration and attempt; a RAN entry with at least one application
# ID, or an EMPTY_INPUT entry), or the stage fails closed. A rerun after a failure therefore needs a
# new --attempt (a new run ID); every failure message says so.
#
# Job counters (Phase 14 repair 16, review risk 4). Every Hadoop job's mapper increments
# scholarchain.<stage>/[<source>.]INPUT_RECORDS once per input record, and a RAN sub-stage always
# has input (LazyOutputFormat: an upstream directory exists only when it holds records). If the job
# client could not fetch the counters after the ApplicationMaster exited (for example no MapReduce
# JobHistory server), the driver records empty counters and its counter-based checks
# (dblpRecordBoundary, rejectReconciliation) would pass on zeros. So the stage also FAILS unless the
# driver's <runDir>/reports/pipeline-report.json (read with `hadoop fs -cat`, read-only) lists every
# sub-stage with the status printed on stdout and every RAN sub-stage with an INPUT_RECORDS counter
# above 0.
#
# EMR-provided S3 classpath (Phase 14 repair 22). On emr-spark-8.x every s3:// URI goes through
# the S3A connector, which needs the AWS SDK for Java v2 (EMRFS is gone; "All the EMR engines -
# Spark, MapReduce, ... will use S3A", https://docs.aws.amazon.com/emr/latest/ReleaseGuide/emr-s3a-migrate.html,
# https://docs.aws.amazon.com/emr/latest/ReleaseGuide/emr-spark800-release.html). Pipeline run
# p14-sample-05 failed in PipelineDriver's first FileSystem.get(s3://...) with NoClassDefFoundError
# software/amazon/awssdk/core/exception/SdkException: the `hadoop` launcher of this Spark-only
# release finds the S3A class but not the SDK. EMR keeps the jar paths its S3 connector needs in
# spark.driver.extraClassPath and spark.executor.extraClassPath of /etc/spark/conf/spark-defaults.conf
# ("the long list of default JAR paths that Amazon EMR sets",
# https://repost.aws/knowledge-center/emr-spark-classnotfoundexception); no AWS page lists the
# paths themselves for emr-spark-8.1.0, so this script reads them from that file on the node
# instead of hardcoding them, and never bundles the SDK into a job jar:
#   client (every `hadoop` command of the hadoop and entity-resolution stages: the driver,
#     `hadoop fs -cat`, `-copyToLocal`, `-mkdir`, `-copyFromLocal`): HADOOP_CLASSPATH holds the
#     spark.driver.extraClassPath entries (after the job jar for the driver). The hadoop launcher
#     appends HADOOP_CLASSPATH after Hadoop's own jars, so Hadoop's classes keep precedence;
#   MapReduce containers (ApplicationMaster with its output committer, map and reduce tasks, on
#     core nodes): the driver gets the generic option
#     -D mapreduce.application.classpath=<the node's mapred-site.xml value, or Hadoop's default
#     when unset>,<the spark.executor.extraClassPath entries>, so the value EMR wrote is kept and
#     the executor entries (paths EMR installs where Spark executors run) are appended. This is the
#     property EMR documents for adding jars to every task's classpath
#     (https://docs.aws.amazon.com/emr/latest/ReleaseGuide/emr-launch-custom-jar-cli.html); it is
#     set per job, never by a cluster classification, because a classification replaces EMR's
#     value instead of appending to it (tests/emr_release.tftest.hcl refuses classpath keys).
# Before any YARN call the stage fails with exit 3 (failure s3-classpath) unless all of these hold
# (Phase 14 repairs 22 and 23):
#   - both Spark properties are present and every Spark-derived entry has a plain path shape;
#   - the client classpath as the launcher builds it, i.e. the output of
#     `HADOOP_CLASSPATH=<driver entries> hadoop classpath --glob` (Hadoop's own jars, the effect of
#     /etc/hadoop/conf/hadoop-env.sh, wildcards expanded; Hadoop Commands Guide, "classpath"),
#     provides software/amazon/awssdk/core/exception/SdkException.class,
#     software/amazon/awssdk/services/s3/S3Client.class (the SDK's S3 service module, not only its
#     core) and org/apache/hadoop/fs/s3a/S3AFileSystem.class. When the driver list holds a missing
#     class but the effective classpath does not, the message says that hadoop-env.sh probably
#     replaces HADOOP_CLASSPATH instead of appending to it;
#   - the container classpath, i.e. the executor entries plus the mapred-site base entries that
#     are plain paths on this node (entries with $VAR, {{VAR}} or <CPS> are expanded only in the
#     container and are skipped), provides SdkException and S3Client (checked on the primary
#     node, a proxy for the core nodes). S3AFileSystem is not probed there: it is Hadoop's own, and
#     that it reaches the containers through yarn.application.classpath is an inference from
#     Hadoop's MRApps, not observed on a node. The Hadoop stage prints, warning-only and never
#     failing, whether S3AFileSystem is on the container list plus the plain-path entries of
#     yarn.application.classpath in yarn-site.xml (entries with $VAR or {{VAR}} are not checked);
#   - every mapred-site base entry has a plain path shape, where `:` and the literal <CPS> are
#     also allowed (Hadoop's colon and cross-platform forms); `,` is the list separator and never
#     part of an entry;
#   - mapred-site.xml does not mark mapreduce.application.classpath final (a final value would
#     silently ignore the -D option).
# (The entity-resolution stage runs the client check only, and records failure s3-classpath too.)
# Whichever check fails, the message names the missing class and lists the jars under
# /usr/share/aws, /usr/lib/hadoop and /usr/lib/spark that do provide it (diagnostic only). A class
# probe that fails for any other reason (Phase 14 repair 24) stops the stage with exit 3 and the
# probe's own output and exit status, never as a missing class. The probed list reaches the probe
# through a file under the work directory, never as one argv string: Linux refuses a single execve
# argument over 131072 bytes (MAX_ARG_STRLEN, E2BIG), and the expanded line of
# `hadoop classpath --glob` can be longer.
# mapreduce.application.classpath and its final flag are read from /etc/hadoop/conf/mapred-site.xml
# only: no Hadoop command prints a resolved mapred-site key (`hdfs getconf -confKey` loads the core
# and HDFS resources, not mapred-site), and none prints the final flag. The Spark stage is unchanged: spark-submit applies
# those Spark properties itself. The Hadoop stage also prints, as an unenforced diagnostic,
# yarn.nodemanager.aux-services (mapreduce_shuffle) and mapreduce.jobhistory.address from the
# node's configuration.
#
# The Hadoop stage record carries the additive members mapreduceFramework ("yarn" when this
# execution ran at least one verified job, "no-job-submitted" when every sub-stage was skipped or
# empty and the marker covers them, "unverified" on a failure before YARN verification passed),
# yarnApplicationIds (the applications of this execution), and on success yarnVerificationMarker
# and verifiedSubStages (the marker's entries, with the application IDs of skipped sub-stages);
# a FAILED record carries runId, runDirectory (once the driver printed them) and failure (a short
# reason code). Only the Hadoop record has the YARN members; the state machine reads the
# entity-resolution and Spark records only. JSON parsing uses python3 (standard library only; part
# of Amazon Linux 2023).
#
# Java runtime of the entity-resolution and Spark stages (Phase 14 repair 25). Every job jar holds
# Java 17 class files (class file version 61; build.sbt compiles with -release 17). Pipeline run
# p14-sample-06 failed in the entity-resolution stage with UnsupportedClassVersionError ("class file
# version 61.0, this version of the Java Runtime only recognizes class file versions up to 52.0")
# because the stage started ResolveCli with the bare `java` on PATH, which is Java 8 on the
# emr-spark-8.1.0 primary node, while the `hadoop` launcher had run PipelineDriver (also Java 17
# class files) on Java 17. The release installs Java 17, 11 and 8 for Hadoop and 17 and 21 for Spark
# ("emr-spark-8.1.0 default Java versions",
# https://docs.aws.amazon.com/emr/latest/ReleaseGuide/emr-spark810-release.html). EMR selects an
# application's JVM through JAVA_HOME in its environment classification: hadoop-env for Hadoop,
# spark-env for the primary-node Spark processes such as spark-submit, and the Hadoop
# configuration for the Spark executors and the YARN ApplicationMaster ("Configure applications to
# use a specific Java Virtual Machine",
# https://docs.aws.amazon.com/emr/latest/ReleaseGuide/configuring-java8.html). So this script
# never runs the bare `java` and never hardcodes a JVM path; it reads what EMR configured:
#   - the Hadoop JVM: JAVA_HOME as `hadoop envvars` prints it (Hadoop Commands Guide, "envvars":
#     the launcher's computed environment after /etc/hadoop/conf/hadoop-env.sh, i.e. the JVM that
#     ran PipelineDriver); else JAVA_HOME of the step's environment; else the `java` on PATH;
#   - entity resolution: ResolveCli runs on <Hadoop JVM>/bin/java;
#   - Spark: spark-submit gets JAVA_HOME=<Hadoop JVM> in its environment, and its launcher
#     (bin/spark-class) then sources /etc/spark/conf/spark-env.sh with `set -a`, which may replace
#     it. The script models that by sourcing spark-env.sh the same way in a child bash (timeout
#     60 s; output discarded) and checks the JVM that results. spark.yarn.appMasterEnv.JAVA_HOME and
#     spark.executorEnv.JAVA_HOME from spark-defaults.conf are checked on this node when they are
#     plain paths; when unset, the YARN containers get the NodeManager's JAVA_HOME, which already
#     ran this execution's MapReduce tasks (Java 17 class files).
# Preflight before the job: the class file version the jar needs is the highest major version among
# the main class and every other class under its top-level package (scholarchain/; the class file
# header bytes 6-7, JVM Specification 4.1, read with python3 zipfile). The JVM's limit is its
# java.class.version from `<java> -XshowSettings:properties -version` (timeout 60 s). When the JVM's
# limit is below the jar's version, or the JVM cannot be found or run, the stage publishes FAILED
# with failure java-runtime and exits 3 (failure jar-invalid when the jar or its main class header
# cannot be read); the message lists the JVM directories under /usr/lib/jvm (diagnostic only). The
# ER and Spark records carry the additive member jvm {javaHome, javaBinary, javaSource,
# javaSpecificationVersion, javaClassVersion, jarClassVersion} once the JVM is known.
#
# Failure codes of the entity-resolution and Spark records (Phase 14 repair 25). Their FAILED
# records carry the additive members failure (code below) and failureDetail (this script's own
# message, at most 1000 characters, from validated values and paths only), plus, when a command
# failed, exitStatus (its exit status) and failureExcerpt: at most 12 lines of the command's stderr,
# sanitized by jvm_tool excerpt (only Java exception lines, up to 3 stack frames after each, and the
# job's own "entity-resolution: "/"graph-analytics: "/"Error: " lines and `hadoop fs` error lines;
# quoted text, e-mail addresses, ORCID iDs, AWS access key IDs, secret-looking key=value pairs and
# URL query strings redacted; non-ASCII characters replaced; at most 320 characters a line). The
# command's full stderr still goes to the step log. Codes, with exit status:
#   both stages : missing-input (3, no handover from the earlier stage), python3-missing (3),
#                 java-runtime (3), jar-invalid (3)
#   ER          : s3-classpath (3), input-copy-failed (4, `hadoop fs -copyToLocal`),
#                 resolve-failed (4, ResolveCli non-zero), no-run-id (4, not exactly one well-formed
#                 run=<id> directory or no run-manifest.json in it), publish-failed (5)
#   Spark       : spark-submit-failed (4), no-run-id (4), run-dir-mismatch (4)
# The schema stays pipeline-stage-record-v2 (additive members only; the state machine checks
# schemaVersion, status, runId and runDirectory, scripts/run-bounded-pipeline.sh embeds whole
# records with jq).
#
# Entity-resolution publication (Phase 14 repair 25 audit). The local run=<id> directory is copied
# into the existing parent s3://<curated>/curated/entity-resolution/, so `hadoop fs -copyFromLocal`
# creates exactly <parent>/run=<id>/ (a directory copied into an existing directory lands under its
# own name), and the stage then requires <parent>/run=<id>/run-manifest.json (`hadoop fs -test -f`),
# the file the Spark job and storage's name-index-load read first.
#
# Spark launch (Phase 14 repair 25 audit). spark-submit gets --master yarn explicitly: the job sets
# no master (GraphAnalyticsJob), and spark-submit's own default without spark.master in
# spark-defaults.conf is local[*] on the primary node. The checkpoint root stays
# hdfs:///scholarchain/ckpt/<execution>; the stage prints fs.defaultFS from core-site.xml as a
# diagnostic (not enforced).
#
# Signals, unexpected exits and RUNNING records (Phase 15 work order 22). Pipeline run p15-10k-01
# left no entity-resolution record: the EMR instance controller restarted on the starved primary
# node and the step's process got SIGTERM (ret 143) while ResolveCli ran in the foreground, so no
# failure path of this script ran (docs/incidents/2026-11-24-p15-10k-01-er-step-failure.md). Now:
#   - Bash runs a trap only after the foreground command returns. So every long command runs in
#     the background, and this script waits for it in short waits that a trapped signal
#     interrupts:
#       - the jobs (PipelineDriver, ResolveCli, spark-submit) through run_job, which polls every
#         1 s;
#       - the other cloud calls through run_aux, which polls every 0.2 s: the ER input copy and
#         publish copies, `hadoop fs -test` and `-cat`, the YARN listings and the waits between
#         them, the marker read and write, and every stage-record publish (RUNNING and final).
#     A TERM or INT during any of these is handled within about 1 s.
#     Still in the foreground, so a signal waits for them to return:
#       - the preflight probes, each bounded by its own timeout: `hadoop classpath --glob`
#         (120 s), `hadoop envvars` (60 s), each JVM version probe (60 s), sourcing
#         spark-env.sh (60 s);
#       - local python3 checks on local files (class probes, json_check, the stderr excerpt; no
#         network, seconds).
#     A signal is therefore handled within 120 s in the worst case, and within about 1 s while
#     a job or cloud call runs. The trap's own record publish adds up to 30 s.
#   - Once the stage record can be published (after pipeline.env is read), traps are set for TERM
#     and INT and for EXIT.
#   - On TERM or INT:
#       - every descendant process of this script gets SIGTERM: the job's whole tree and any
#         run_aux call, found with pgrep -P from this shell's PID, so a job started a moment
#         before its PID was stored is found too, and no orphaned JVM keeps the node busy;
#       - then the record is settled:
#           - a final record already published (RECORD_PUBLISHED) is kept as it is;
#           - a final record written but not yet confirmed is published again unchanged
#             (stage_fail, unrecorded-exit or SUCCEEDED; the publish interrupted by the signal
#             is repeated);
#           - otherwise a FAILED record is published with failure "signal", signal "TERM" or
#             "INT" and exitStatus 128 + the signal number (call timeout 30 s);
#       - the script exits with 128 + the signal number.
#   - On any other non-zero exit that has not published or attempted a final record (an
#     unrecorded die, or an unchecked command under set -e), the EXIT trap ignores further TERM
#     and INT, stops the descendants, and publishes a FAILED record with failure
#     "unrecorded-exit", exitStatus and the last die message as failureDetail.
#   - SIGKILL cannot be trapped; the RUNNING record covers it. The stage name is validated (exit
#     2) before the traps are set, so no record is ever written under an unknown stage key.
#   - The entity-resolution stage publishes a RUNNING record (phase "resolve") just before the JVM
#     starts, and again as soon as the memory-preflight line appears on the job's stderr, so a step
#     that is killed still shows its heap, JVM and preflight verdict. A RUNNING record publish that
#     fails only warns.
#   - ResolveCli runs with -XX:+ExitOnOutOfMemoryError (an OutOfMemoryError ends the JVM at once
#     with exit 3 and "Terminating due to java.lang.OutOfMemoryError: <kind>" on its stdout, instead
#     of collecting garbage until the node starves; the FAILED record then carries outOfMemory true
#     and failureDetail names the kind, for example "Java heap space" or "Metaspace")
#     and -Xlog:gc:stdout:time,uptime (one line per collection with the heap before, after and
#     committed, in the step's stdout log, which EMR uploads).
#   - While ResolveCli runs, the stage prints a memory sample of the node (MemTotal, MemAvailable,
#     SwapTotal, SwapFree from /proc/meminfo, and the summed RSS in kB of the job's process tree) at the
#     start, every MEM_SAMPLE_SECONDS (30 s) and at the end, as
#     `==> [scholarchain-stage] entity-resolution: memory sample <start|running|end>: ...`.
# Record compatibility: the schema stays pipeline-stage-record-v2. The additions are the status
# value RUNNING and the members phase, signal and outOfMemory. No reader treats RUNNING as success:
# the state machine's CheckStageRecords requires status SUCCEEDED, and
# scripts/run-bounded-pipeline.sh embeds whole records and reads only stage, runId and
# runDirectory (both "" in a RUNNING record, as in a FAILED record before the run ID is known).
#
# Exit codes: 0 stage succeeded; 2 usage; 3 environment or handover missing (including YARN
# applications that cannot be listed before the Hadoop job, no python3, an EMR S3 classpath that
# cannot be resolved, and no JVM that can run the job jar); 4 stage failed
# (including MapReduce work not verified on YARN, a skipped sub-stage without a covering marker, and
# absent job counters); 5 output publication failed (including the marker).
set -euo pipefail
IFS=$'\n\t'

CONFIG=/etc/scholarchain/scholarchain-config.yaml
ENV_FILE=/etc/scholarchain/pipeline.env
LIB=/opt/scholarchain/lib
RUN_ID_RE='^run-[0-9a-f]{64}$'
# The ResourceManager can report an application as FINISHED a few seconds after the job client
# returns (FINAL_SAVING, FINISHING), so the read-only listing after the Hadoop job is repeated up
# to YARN_POLL_ATTEMPTS times, YARN_POLL_SECONDS apart: about one minute when the
# ResourceManager answers, at most 12 x (60 s call timeout + 5 s) = 13 minutes when it hangs, inside
# the Step Functions bound emr_stage_timeout_minutes of the step.
YARN_POLL_ATTEMPTS=12
YARN_POLL_SECONDS=5
# Verification markers (header): one object per Hadoop run ID under this reports-bucket prefix.
MARKER_PREFIX="reports/pipeline/hadoop-runs"
MARKER_SCHEMA="hadoop-yarn-verification-v1"
APP_ID_RE='^application_[0-9]+_[0-9]+$'
# EMR-provided S3 classpath (header). Node configuration files (read-only), the classes that prove
# the AWS SDK v2 (core and S3 service module) and the S3A connector are reachable, the classes
# probed on the client and on the container classpath, Hadoop's documented default of
# mapreduce.application.classpath (mapred-default.xml, Linux form) for a node whose mapred-site.xml
# does not set it, and the directories searched for a diagnostic when a class is missing.
SPARK_DEFAULTS=/etc/spark/conf/spark-defaults.conf
HADOOP_CONF=/etc/hadoop/conf
SDK_PROBE_CLASS="software/amazon/awssdk/core/exception/SdkException.class"
S3_PROBE_CLASS="software/amazon/awssdk/services/s3/S3Client.class"
S3A_PROBE_CLASS="org/apache/hadoop/fs/s3a/S3AFileSystem.class"
CLIENT_PROBE_CLASSES=("$SDK_PROBE_CLASS" "$S3_PROBE_CLASS" "$S3A_PROBE_CLASS")
CONTAINER_PROBE_CLASSES=("$SDK_PROBE_CLASS" "$S3_PROBE_CLASS")
# shellcheck disable=SC2016 # literal $HADOOP_MAPRED_HOME, expanded in the YARN container
MR_DEFAULT_APP_CLASSPATH='$HADOOP_MAPRED_HOME/share/hadoop/mapreduce/*,$HADOOP_MAPRED_HOME/share/hadoop/mapreduce/lib/*'
SDK_DIAG_DIRS=(/usr/share/aws /usr/lib/hadoop /usr/lib/spark)
# Set by resolve_s3_classpath: the client entries (colon list) and, for the Hadoop stage, the
# MapReduce container classpath (comma list). PROBE_FOUND / PROBE_MISSING / PROBE_ERROR: see
# probe_classes.
S3_CLIENT_CP=""
MR_APP_CP=""
PROBE_FOUND=""
PROBE_MISSING=""
PROBE_ERROR=""
# Java runtime (header): Spark's environment file (sourced by bin/spark-class), the directory listed
# as a diagnostic when no suitable JVM is found, the main classes whose jars are checked, and the
# shape every JVM path must have before it is used or written into a record.
SPARK_ENV=/etc/spark/conf/spark-env.sh
JVM_DIAG_DIR=/usr/lib/jvm
ER_MAIN_CLASS="scholarchain/er/pipeline/ResolveCli.class"
SPARK_MAIN_CLASS="scholarchain/spark/cli/GraphAnalyticsJob.class"
JVM_PATH_RE='^/[A-Za-z0-9._+/-]+$'
# Set by select_hadoop_java (SEL_*), java_props (JP_*) and check_jvm (JVM_JSON, JAR_REQ): see there.
SEL_HOME=""
SEL_SOURCE=""
SEL_JAVA=""
JP_CLASS=""
JP_SPEC=""
JP_ERROR=""
JVM_JSON=""
JAR_REQ=""
# Run ID and run directory of the entity-resolution or Spark stage once known (FAILED records).
STAGE_RUN_ID=""
STAGE_RUN_DIR=""
# Signals and unexpected exits (header): the message of the last die (failureDetail of an
# unrecorded exit), whether a final (SUCCEEDED or FAILED) record was published or attempted, the
# process ID of the running job (run_job), the function run_job calls about once a second while
# the job runs, whether run_job prints memory samples, and their interval.
LAST_ERROR=""
RECORD_FINAL=0
RECORD_PUBLISHED=0
JOB_PID=""
AUX_PID=""
JOB_POLL_HOOK=""
JOB_MEM_SAMPLES=0
MEM_SAMPLE_SECONDS=30
MEMINFO=/proc/meminfo

step() { printf '==> [scholarchain-stage] %s\n' "$*"; }
die() {
  local code="$1"
  shift
  LAST_ERROR="$*"
  printf 'ERROR [scholarchain-stage] %s\n' "$*" >&2
  exit "$code"
}

[[ $# -ge 1 ]] || die 2 "usage: scholarchain-stage.sh hadoop|entity-resolution|spark --code-version SHA --attempt N --execution NAME"
stage="$1"
shift
# The stage name keys the record object and is written into it (header "Signals"): validated
# before anything else, so the EXIT trap never publishes under an unknown name.
case "$stage" in
  hadoop | entity-resolution | spark) ;;
  *) die 2 "unknown stage: ${stage//[^A-Za-z0-9_-]/?} (hadoop, entity-resolution or spark)" ;;
esac

code_version=""
attempt=""
execution=""
adjudicator="none"
jvm_max_heap=""
split_max_bytes=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --code-version) code_version="${2:-}"; shift 2 ;;
    --attempt) attempt="${2:-}"; shift 2 ;;
    --execution) execution="${2:-}"; shift 2 ;;
    --adjudicator) adjudicator="${2:-}"; shift 2 ;;
    --jvm-max-heap) jvm_max_heap="${2:-}"; shift 2 ;;
    --split-max-bytes) split_max_bytes="${2:-}"; shift 2 ;;
    *) die 2 "unknown option: $1" ;;
  esac
done

[[ "$code_version" =~ ^[0-9a-f]{40}$ ]] || die 2 "--code-version must be a 40-hex Git SHA"
[[ "$attempt" =~ ^[1-9][0-9]{0,2}$ ]] || die 2 "--attempt must be an integer >= 1"
[[ "$execution" =~ ^[A-Za-z0-9_-]{1,80}$ ]] || die 2 "--execution must be a Step Functions execution name"
[[ "$execution" != "hadoop-runs" ]] || die 2 "--execution must not be hadoop-runs (the verification marker prefix)"
[[ "$adjudicator" == "none" || "$adjudicator" == "fake" ]] || die 2 "--adjudicator must be none or fake"
# Phase 15 work order 13 (header "Stage sizing options"): each option belongs to one stage.
if [[ -n "$jvm_max_heap" ]]; then
  [[ "$stage" == "entity-resolution" ]] || die 2 "--jvm-max-heap is an entity-resolution option"
  [[ "$jvm_max_heap" =~ ^[1-9][0-9]{0,2}g$ ]] || die 2 "--jvm-max-heap must be <1-999>g (for example 10g)"
fi
if [[ -n "$split_max_bytes" ]]; then
  [[ "$stage" == "hadoop" ]] || die 2 "--split-max-bytes is a hadoop option"
  if [[ ! "$split_max_bytes" =~ ^[1-9][0-9]{6,9}$ ]] || ((split_max_bytes < 8388608 || split_max_bytes > 268435456)); then
    die 2 "--split-max-bytes must be an integer of 8388608-268435456 (8-256 MiB)"
  fi
fi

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

# record <run-id> <run-directory> <status> [<extra-members>]: write and publish this stage's
# record. <extra-members> is a JSON fragment of additional members that starts with a comma, built
# from validated values only (YARN application IDs, JVM paths of a plain shape, integers, json_text
# strings, and the JSON array that jvm_tool excerpt prints).
record() {
  publish_record "$1" "$2" "$3" "${4:-}" 120 || die 5 "could not publish the ${stage} stage record"
  # Header "Signals": a final record confirmed in the bucket is never replaced by the TERM/INT trap.
  [[ "$3" == "RUNNING" ]] || RECORD_PUBLISHED=1
}

# publish_record <run-id> <run-directory> <status> <extra-members> <timeout seconds>: write the
# record and copy it to the reports bucket; returns the copy's status (never exits). RUNNING records
# carry endedAt as the time of the update. A final record (SUCCEEDED or FAILED) counts as recorded
# (RECORD_FINAL) once its file is written, so neither trap replaces its failure code; the TERM/INT
# trap publishes that file again when the signal interrupted its copy (header "Signals").
publish_record() {
  local run_id="$1" run_dir="$2" status="$3" extra="$4" secs="$5" ended
  ended="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  printf '{"schemaVersion":"pipeline-stage-record-v2","execution":"%s","stage":"%s","codeVersion":"%s","configSha256":"%s","attempt":%s,"runId":"%s","runDirectory":"%s","status":"%s","startedAt":"%s","endedAt":"%s"%s}\n' \
    "$execution" "$stage" "$code_version" "$config_sha256" "$attempt" "$run_id" "$run_dir" "$status" "$started" "$ended" "$extra" >"$work/${stage}.json"
  [[ "$status" == "RUNNING" ]] || RECORD_FINAL=1
  publish_file "$secs"
}

# publish_file <timeout seconds>: copy the written record file to the reports bucket (run_aux, so a
# signal interrupts the wait). Explicit SSE-KMS with the data key (same as the bucket default).
publish_file() {
  run_aux timeout "$1" aws s3 cp --only-show-errors --sse aws:kms --sse-kms-key-id "$SCHOLARCHAIN_EMR_DATA_KMS_KEY_ARN" "$work/${stage}.json" \
    "s3://${SCHOLARCHAIN_REPORTS_BUCKET}/reports/pipeline/${execution}/${stage}.json"
}

# join_words <word>...: the words separated by single spaces (IFS is newline and tab here).
join_words() {
  local IFS=' '
  printf '%s' "$*"
}

# json_text <text>: the text as the inside of a JSON string (pure bash, no python3): at most 1000
# characters, control characters replaced by spaces, backslash and double quote escaped.
json_text() {
  local s="${1:0:1000}"
  s=${s//[[:cntrl:]]/ }
  s=${s//\\/\\\\}
  s=${s//\"/\\\"}
  printf '%s' "$s"
}

# run_teed <stdout file> <stderr file> <command>...: runs the command with its stdout copied to the
# first file and its stderr copied to the second; both still reach the step log (stdout and
# stderr). Both copies are complete when it returns (every member of a pipeline is waited for).
# Returns the command's exit status (pipefail; a failing tee also fails it).
run_teed() {
  local outf="$1" errf="$2"
  shift 2
  { "$@" 2>&1 1>&3 3>&- | tee "$errf" >&2; } 3>&1 | tee "$outf"
}

# stage_fail <exit code> <failure> <message> [<exit status> <stderr file>]: entity-resolution and
# Spark stages (header, failure codes): publish this stage's FAILED record with failure,
# failureDetail, the jvm member once known, and, for a failed command, exitStatus and the
# sanitized failureExcerpt of its stderr; then exit with <exit code>.
stage_fail() {
  local code="$1" failure="$2" msg="$3" status="${4:-}" errf="${5:-}" extra="" excerpt=""
  extra=",\"failure\":\"${failure}\",\"failureDetail\":\"$(json_text "$msg")\""
  [[ ! "$status" =~ ^[0-9]{1,3}$ ]] || extra="${extra},\"exitStatus\":${status}"
  if [[ -n "$errf" ]]; then
    excerpt="$(jvm_tool excerpt "$errf" 2>/dev/null)" || excerpt=""
    [[ "$excerpt" == \[*\] ]] || excerpt='[]'
    extra="${extra},\"failureExcerpt\":${excerpt}"
    step "${stage}: failure ${failure}, stderr excerpt (sanitized): ${excerpt}"
  fi
  [[ -z "$JVM_JSON" ]] || extra="${extra},\"jvm\":${JVM_JSON}"
  [[ "$stage" != "entity-resolution" ]] || extra="${extra},\"jvmMaxHeap\":${jvm_max_heap_json}${ER_STDERR_JSON}"
  record "$STAGE_RUN_ID" "$STAGE_RUN_DIR" "FAILED" "$extra"
  die "$code" "${stage} stage failed (${failure}): ${msg}"
}

# Hadoop stage state for its FAILED records: run ID and run directory once the driver printed
# well-formed ones, and the YARN application IDs once verified (JSON string list items).
hadoop_run_id=""
hadoop_run_dir=""
hadoop_yarn_ids_json=""
retry_hint=""
# A run directory as the driver prints it (a Hadoop path URI under run=<runId>/).
RUN_DIR_RE='^[A-Za-z0-9+.:/=_-]+$'
# One line of `json_check marker`: stage, outcome, comma-separated application IDs, execution.
PRIOR_RE=$'^([a-z0-9_-]+)\t(RAN|EMPTY_INPUT)\t((application_[0-9]+_[0-9]+)(,application_[0-9]+_[0-9]+)*)?\t([A-Za-z0-9_-]{1,80})$'

# hadoop_fail_closed <mapreduceFramework> <failure reason> <message>: publish the FAILED Hadoop
# record (with runId and runDirectory when known), then exit 4 telling the operator to rerun with
# a new --attempt. It never writes the verification marker.
hadoop_fail_closed() {
  record "$hadoop_run_id" "$hadoop_run_dir" "FAILED" \
    ",\"mapreduceFramework\":\"$1\",\"yarnApplicationIds\":[${hadoop_yarn_ids_json}],\"failure\":\"$2\",\"splitMaxBytes\":${split_max_json}"
  die 4 "$3; ${retry_hint}"
}

# Stage sizing options as record members (header): validated integers or null.
split_max_json="null"
[[ -z "$split_max_bytes" ]] || split_max_json="$split_max_bytes"
jvm_max_heap_json="null"
[[ -z "$jvm_max_heap" ]] || jvm_max_heap_json="\"${jvm_max_heap}\""

# Entity-resolution stderr lines kept in the record (header). ER_STDERR_JSON is empty until
# er_stderr_members has read the job's stderr; stage_fail and the SUCCEEDED record then append it.
ER_STDERR_JSON=""
ER_PREFLIGHT_RE='^entity-resolution: memory preflight (er-memory-preflight-v[1-9][0-9]{0,5}): candidates=([0-9]{1,15}) mentions=([0-9]{1,15}) liveFloor=([0-9]{1,6}[.,][0-9]{2}) GiB recommendedXmx=([0-9]{1,6}[.,][0-9]{2}) GiB maxHeap=([0-9]{1,6}[.,][0-9]{2}) GiB verdict=(OK|LOW_HEADROOM|INSUFFICIENT)$'
ER_RESOURCES_RE='^entity-resolution: resources candidates=([0-9]{1,15}) mentions=([0-9]{1,15}) readMs=([0-9]{1,15}) resolveMs=([0-9]{1,15}) writeMs=([0-9]{1,15}) maxHeapBytes=([0-9]{1,20})$'

# er_stderr_members <stderr file>: sets ER_STDERR_JSON to the members erStderr
# {memoryPreflight, resources} (the last line of each exact shape, verbatim, or null), and
# memoryPreflight and resources with the parsed values (or null). Every value comes from a regex
# capture of digits, a decimal size, the enumerated verdict or the version label
# er-memory-preflight-v<N> (N 1-999999, no leading zero; work order 29), so the lines hold nothing
# else. v1 lines (historical runs) and v2 lines (er-memory-preflight-v2) both parse, and
# memoryPreflight.version is the label the line carries, never a literal.
er_stderr_members() {
  local errf="$1" line pre_line="" res_line="" pre_json="null" res_json="null" g1 g2 g3
  while IFS= read -r line; do
    line="${line%$'\r'}"
    if [[ "$line" =~ $ER_PREFLIGHT_RE ]]; then
      pre_line="$line"
      g1="${BASH_REMATCH[4]/,/.}" g2="${BASH_REMATCH[5]/,/.}" g3="${BASH_REMATCH[6]/,/.}"
      pre_json="{\"version\":\"${BASH_REMATCH[1]}\",\"candidates\":${BASH_REMATCH[2]},\"mentions\":${BASH_REMATCH[3]},\"liveFloorGiB\":${g1},\"recommendedXmxGiB\":${g2},\"maxHeapGiB\":${g3},\"verdict\":\"${BASH_REMATCH[7]}\"}"
    elif [[ "$line" =~ $ER_RESOURCES_RE ]]; then
      res_line="$line"
      res_json="{\"candidates\":${BASH_REMATCH[1]},\"mentions\":${BASH_REMATCH[2]},\"readMs\":${BASH_REMATCH[3]},\"resolveMs\":${BASH_REMATCH[4]},\"writeMs\":${BASH_REMATCH[5]},\"maxHeapBytes\":${BASH_REMATCH[6]}}"
    fi
  done <"$errf"
  local pre_text="null" res_text="null"
  [[ -z "$pre_line" ]] || pre_text="\"$(json_text "$pre_line")\""
  [[ -z "$res_line" ]] || res_text="\"$(json_text "$res_line")\""
  ER_STDERR_JSON=",\"erStderr\":{\"memoryPreflight\":${pre_text},\"resources\":${res_text}},\"memoryPreflight\":${pre_json},\"resources\":${res_json}"
}

# ---- Signals, unexpected exits, job launch and memory samples (header "Signals") ----------------

# job_tree <pid>...: the process IDs and, recursively, those of their children (pgrep -P; only the
# given IDs when pgrep is missing).
job_tree() {
  local p c
  for p in "$@"; do
    printf '%s\n' "$p"
    for c in $(pgrep -P "$p" 2>/dev/null || true); do
      job_tree "$c"
    done
  done
}

# stop_job: SIGTERM to every descendant process of this script (the job's whole tree, any run_aux
# call): the children of this shell's PID found with pgrep -P, so a job started a moment before its
# PID was stored is stopped too; plus JOB_PID and AUX_PID when pgrep is missing.
stop_job() {
  local kids="" kid
  local -a pids=() roots=()
  kids="$(pgrep -P "$$")" || kids=""
  for kid in $kids; do
    [[ ! "$kid" =~ ^[0-9]+$ ]] || roots+=("$kid")
  done
  [[ -z "$JOB_PID" ]] || roots+=("$JOB_PID")
  [[ -z "$AUX_PID" ]] || roots+=("$AUX_PID")
  JOB_PID="" AUX_PID=""
  ((${#roots[@]} > 0)) || return 0
  mapfile -t pids < <(job_tree "${roots[@]}" | awk '!seen[$0]++')
  step "${stage}: stopping the job (SIGTERM to the processes $(join_words "${pids[@]}"))"
  kill -TERM "${pids[@]}" 2>/dev/null || true
}

# mem_sample <label>: one line with the node's memory (/proc/meminfo, kB) and the summed RSS (kB)
# of the job's process tree (ps pads its column with blanks, so awk sums it); never fails.
mem_sample() {
  local mem rss=0
  mem="$(awk '$1 ~ /^(MemTotal|MemAvailable|SwapTotal|SwapFree):$/ { printf "%s%s=%skB", sep, substr($1, 1, length($1) - 1), $2; sep = " " }' "$MEMINFO" 2>/dev/null)" || mem=""
  if [[ -n "$JOB_PID" ]]; then
    rss="$({ ps -o rss= -p "$(job_tree "$JOB_PID" | paste -sd ',' -)" 2>/dev/null || true; } | awk '$1 ~ /^[0-9]+$/ { s += $1 } END { print s + 0 }')" || rss=0
  fi
  step "${stage}: memory sample ${1}: ${mem:-meminfo unreadable} jobTreeRss=${rss}kB"
}

# run_aux <command>...: a cloud call or a wait (header "Signals") run in the background and waited
# for in interruptible 0.2-second waits; returns its exit status. Its output goes where the caller's
# goes. It uses AUX_PID, never JOB_PID, so the ResolveCli poll hook can publish while the job runs.
run_aux() {
  local rc=0
  "$@" &
  AUX_PID=$!
  while kill -0 "$AUX_PID" 2>/dev/null; do
    sleep 0.2 &
    wait "$!" || true
  done
  wait "$AUX_PID" || rc=$?
  AUX_PID=""
  return "$rc"
}

# run_aux_to <file> <command>...: run_aux with the command's standard output written to <file>.
run_aux_to() {
  local f="$1"
  shift
  run_aux to_file "$f" "$@"
}
to_file() {
  local f="$1"
  shift
  "$@" >"$f"
}

# run_job <command>...: runs the command in the background and waits for it in interruptible
# one-second waits, so the TERM/INT trap runs within about 1 s; calls JOB_POLL_HOOK (when set) on every
# poll and, with JOB_MEM_SAMPLES=1, prints memory samples at the start, every MEM_SAMPLE_SECONDS
# and at the end. Returns the command's exit status.
run_job() {
  local rc=0 waited=0
  "$@" &
  JOB_PID=$!
  [[ "$JOB_MEM_SAMPLES" != "1" ]] || mem_sample start
  while kill -0 "$JOB_PID" 2>/dev/null; do
    [[ -z "$JOB_POLL_HOOK" ]] || "$JOB_POLL_HOOK"
    sleep 1 &
    wait "$!" || true
    waited=$((waited + 1))
    if [[ "$JOB_MEM_SAMPLES" == "1" ]] && ((waited % MEM_SAMPLE_SECONDS == 0)); then
      mem_sample running
    fi
  done
  wait "$JOB_PID" || rc=$?
  [[ "$JOB_MEM_SAMPLES" != "1" ]] || mem_sample end
  JOB_PID=""
  return "$rc"
}

# trap_record <failure> <detail> <exit status> <signal name or empty>: publish this stage's FAILED
# record from a trap, with the members of the stage's own FAILED records (Hadoop: framework
# unverified, application IDs, split bound; ER and Spark: jvm, ER heap and stderr lines) plus
# signal. A publish failure only warns: the trap must still exit.
trap_record() {
  local failure="$1" msg="$2" status="$3" sig="$4" sig_json="null" extra run_id run_dir
  [[ -z "$sig" ]] || sig_json="\"${sig}\""
  extra=",\"failure\":\"${failure}\",\"failureDetail\":\"$(json_text "$msg")\",\"exitStatus\":${status},\"signal\":${sig_json}"
  if [[ "$stage" == "hadoop" ]]; then
    run_id="$hadoop_run_id" run_dir="$hadoop_run_dir"
    extra="${extra},\"mapreduceFramework\":\"unverified\",\"yarnApplicationIds\":[${hadoop_yarn_ids_json}],\"splitMaxBytes\":${split_max_json}"
  else
    run_id="$STAGE_RUN_ID" run_dir="$STAGE_RUN_DIR"
    [[ -z "$JVM_JSON" ]] || extra="${extra},\"jvm\":${JVM_JSON}"
    if [[ "$stage" == "entity-resolution" ]]; then
      [[ ! -f "$work/er.err" ]] || er_stderr_members "$work/er.err"
      extra="${extra},\"jvmMaxHeap\":${jvm_max_heap_json}${ER_STDERR_JSON}"
    fi
  fi
  publish_record "$run_id" "$run_dir" "FAILED" "$extra" 30 ||
    printf 'ERROR [scholarchain-stage] could not publish the %s stage record from the %s trap\n' "$stage" "$failure" >&2
}

# on_signal <name> <number>: TERM or INT (header "Signals"). A final record already published is
# kept; one written but not confirmed (its copy interrupted by this signal) is published again
# unchanged; otherwise a FAILED/signal record is published.
on_signal() {
  local code=$((128 + $2))
  trap '' TERM INT
  printf 'ERROR [scholarchain-stage] %s stage received SIG%s\n' "$stage" "$1" >&2
  stop_job
  if [[ "$RECORD_PUBLISHED" == "1" ]]; then
    printf 'ERROR [scholarchain-stage] the %s stage record was already published; kept\n' "$stage" >&2
  elif [[ "$RECORD_FINAL" == "1" && -s "$work/${stage}.json" ]]; then
    printf 'ERROR [scholarchain-stage] publishing the written %s stage record again (its copy was interrupted)\n' "$stage" >&2
    publish_file 30 ||
      printf 'ERROR [scholarchain-stage] could not publish the %s stage record from the signal trap\n' "$stage" >&2
  else
    trap_record signal "the ${stage} stage received SIG${1} (for example the EMR step was cancelled, or the EMR instance controller stopped the step's process); the job was stopped" "$code" "$1"
  fi
  exit "$code"
}

# on_exit: any exit; publishes a FAILED record only for a non-zero exit without a final record.
on_exit() {
  local rc=$?
  trap '' TERM INT
  trap - EXIT
  ((rc == 0)) || stop_job
  if ((rc != 0)) && [[ "$RECORD_FINAL" != "1" ]]; then
    trap_record unrecorded-exit "the ${stage} stage exited ${rc} without a stage record: ${LAST_ERROR:-an unchecked command failed}" "$rc" ""
  fi
  exit "$rc"
}

# From here on every exit leaves a stage record (header "Signals").
trap 'on_signal TERM 15' TERM
trap 'on_signal INT 2' INT
trap on_exit EXIT

# marker_entry <stage> <outcome> <id,id,...> <execution>: one verification-marker stage entry
# (JSON). Returns 1 on a malformed application ID.
marker_entry() {
  local ids_json="" app
  local -a ids=()
  [[ -z "$3" ]] || IFS=',' read -r -a ids <<<"$3"
  for app in "${ids[@]}"; do
    [[ "$app" =~ $APP_ID_RE ]] || return 1
    ids_json="${ids_json:+${ids_json},}\"${app}\""
  done
  printf '{"stage":"%s","outcome":"%s","yarnApplicationIds":[%s],"verifiedByExecution":"%s"}' "$1" "$2" "$ids_json" "$4"
}

# mapreduce_apps <states>: the MAPREDUCE applications that the YARN ResourceManager lists in
# <states> (a comma list for -appStates, or ALL), one per line as
# "<id> <name> <state> <final-state>", tab-separated. Read-only. `yarn application -list` prints
# tab-separated, space-padded columns Application-Id, Application-Name, Application-Type, User,
# Queue, State, Final-State, Progress, Tracking-URL; only rows whose first column is a well-formed
# application ID count. Returns non-zero when the yarn client fails or times out.
mapreduce_apps() {
  local listing
  listing="$(timeout 60 yarn application -list -appStates "$1" -appTypes MAPREDUCE 2>/dev/null)" || return 1
  printf '%s\n' "$listing" | awk -F'\t' '
    {
      for (i = 1; i <= NF; i++) gsub(/^[[:space:]]+|[[:space:]]+$/, "", $i)
      if ($1 ~ /^application_[0-9]+_[0-9]+$/ && $3 == "MAPREDUCE") printf "%s\t%s\t%s\t%s\n", $1, $2, $6, $7
    }'
}

# json_check marker <file> <runId> <runDir> <codeVersion> <configSha256> <attempt> <stage>...
#   Verifies a verification marker (header) for this run and prints, for each <stage>, its entry
#   as "<stage> <outcome> <id,id,...> <verifying execution>" (tab-separated).
# json_check report <file> <runId> <stage>=<status>...
#   Verifies the driver's pipeline-report.json: every <stage> is listed with <status>, and every
#   RAN stage has a scholarchain.<stage>/[<source>.]INPUT_RECORDS counter above 0; prints
#   "<stage> <input records>" per RAN stage.
# Read-only (reads only <file>); on any mismatch prints one reason on stderr and returns 1.
json_check() {
  python3 -I -S - "$@" <<'PY'
import json
import re
import sys

APP = re.compile(r"^application_[0-9]+_[0-9]+$")
STAGE = re.compile(r"^[a-z0-9_-]+$")
EXECUTION = re.compile(r"^[A-Za-z0-9_-]{1,80}$")


def fail(msg):
    print(msg, file=sys.stderr)
    sys.exit(1)


def load(path):
    try:
        with open(path, encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError) as e:
        fail("%s is not readable JSON (%s)" % (path.rsplit("/", 1)[-1], e.__class__.__name__))


def is_int(v):
    return isinstance(v, int) and not isinstance(v, bool)


mode = sys.argv[1]
if mode == "marker":
    path, run_id, run_dir, code, cfg, attempt = sys.argv[2:8]
    wanted = sys.argv[8:]
    m = load(path)
    if not isinstance(m, dict):
        fail("the marker is not a JSON object")
    expected = {
        "schemaVersion": "hadoop-yarn-verification-v1",
        "runId": run_id,
        "runDirectory": run_dir,
        "codeVersion": code,
        "configSha256": cfg,
    }
    for k, v in expected.items():
        if m.get(k) != v:
            fail("the marker's %s is %r, expected %r" % (k, m.get(k), v))
    if not is_int(m.get("attempt")) or m.get("attempt") != int(attempt):
        fail("the marker's attempt is %r, expected %s" % (m.get("attempt"), attempt))
    entries = m.get("stages")
    if not isinstance(entries, list):
        fail("the marker has no stages list")
    by = {}
    for e in entries:
        if not isinstance(e, dict):
            fail("a marker stage entry is not an object")
        s, o = e.get("stage"), e.get("outcome")
        ids, ex = e.get("yarnApplicationIds"), e.get("verifiedByExecution")
        if not (isinstance(s, str) and STAGE.match(s)) or s in by:
            fail("a marker stage entry has a malformed or repeated stage name %r" % (s,))
        if not (isinstance(ids, list) and all(isinstance(i, str) and APP.match(i) for i in ids)):
            fail("marker entry %s has malformed yarnApplicationIds" % s)
        if not (isinstance(ex, str) and EXECUTION.match(ex)):
            fail("marker entry %s has a malformed verifiedByExecution" % s)
        if o == "RAN" and not ids:
            fail("marker entry %s is RAN without a YARN application ID" % s)
        if o == "EMPTY_INPUT" and ids:
            fail("marker entry %s is EMPTY_INPUT with YARN application IDs" % s)
        if o not in ("RAN", "EMPTY_INPUT"):
            fail("marker entry %s has the outcome %r" % (s, o))
        by[s] = (o, ids, ex)
    missing = [s for s in wanted if s not in by]
    if missing:
        fail("the marker does not cover the skipped sub-stage(s): %s" % " ".join(missing))
    for s in wanted:
        o, ids, ex = by[s]
        print("%s\t%s\t%s\t%s" % (s, o, ",".join(ids), ex))
elif mode == "report":
    path, run_id = sys.argv[2:4]
    r = load(path)
    if not isinstance(r, dict) or r.get("schemaVersion") != "hadoop-pipeline-report-v1":
        fail("pipeline-report.json does not have schema hadoop-pipeline-report-v1")
    if r.get("runId") != run_id:
        fail("pipeline-report.json names run %r, expected %r" % (r.get("runId"), run_id))
    entries = r.get("stages")
    if not isinstance(entries, list):
        fail("pipeline-report.json has no stages list")
    by = {}
    for e in entries:
        if isinstance(e, dict) and isinstance(e.get("stage"), str):
            by[e["stage"]] = e
    for pair in sys.argv[4:]:
        s, status = pair.split("=", 1)
        e = by.get(s)
        if e is None or e.get("status") != status:
            fail("pipeline-report.json lists sub-stage %s as %r, but the driver printed %s"
                 % (s, None if e is None else e.get("status"), status))
        if status != "RAN":
            continue
        counters = e.get("counters")
        if not isinstance(counters, dict):
            fail("pipeline-report.json has no counters object for the RAN sub-stage %s" % s)
        name = re.compile(r"^scholarchain\." + re.escape(s) + r"/([A-Za-z0-9_.-]+\.)?INPUT_RECORDS$")
        total = 0
        for k, v in counters.items():
            if name.match(k) and isinstance(v, (int, float)) and not isinstance(v, bool) and v > 0:
                total += v
        if total <= 0:
            fail("sub-stage %s RAN but pipeline-report.json has no scholarchain.%s INPUT_RECORDS "
                 "counter above 0 (%d counters in all)" % (s, s, len(counters)))
        print("%s\t%d" % (s, total))
else:
    fail("json_check: unknown mode %r" % mode)
PY
}

# cp_tool <mode> <args>: EMR-provided S3 classpath helper (header). Read-only; on failure prints one
# reason on stderr and returns 1.
#   spark <spark-defaults.conf> <key>  the key's value (java.util.Properties line syntax; the last
#                                      occurrence wins; absent, empty or continued: failure)
#   colon <list>                       the colon list with blank and repeated entries dropped
#   mrcp <comma list> <colon list>     the comma list (mapred-site base) followed by the colon
#                                      list's new entries
#   mrpaths <comma list>               the base entries that are plain absolute paths on this node
#                                      (each split at `:` and <CPS>; parts with $ { } skipped), as
#                                      a colon list, possibly empty
#   probe <class file> <list file>     the jars or directories of the colon list in <list file>
#                                      that hold <class file> (dir/* means the dir's *.jar files,
#                                      as for the JVM); the list is only read, so its entries are
#                                      not shape-checked. A file, not an argv string (header,
#                                      MAX_ARG_STRLEN); probe_one writes it
#   xmlprop <file.xml> <name>          "<state><TAB><value>": state absent-file, unset, set, final
#   diag <class file> <dir>...         up to 20 jars under the dirs (depth 4) that hold the class
# Every entry passed on must have a plain path shape (letters, digits, _ . / * $ { } + @ -; in a
# mapred-site base entry also `:` and the literal <CPS>), so no entry can carry a `,`, an option
# or whitespace into HADOOP_CLASSPATH or the -D value.
cp_tool() {
  python3 -I -S - "$@" <<'PY'
import os
import re
import sys
import zipfile
import xml.etree.ElementTree as ET

ENTRY = re.compile(r"^[A-Za-z0-9_./*${}+@-]+$")
BASE_ENTRY = re.compile(r"^(?:[A-Za-z0-9_./*${}+@:-]|<CPS>)+$")
PROP = re.compile(r"^\s*([^\s=:]+)(?:\s*[=:]\s*|\s+)(.*?)\s*$")


def fail(msg):
    print(msg, file=sys.stderr)
    sys.exit(1)


def entries(text, sep, shape=ENTRY):
    out = []
    for e in text.split(sep):
        e = e.strip()
        if not e:
            continue
        if shape is not None and not shape.match(e):
            fail("classpath entry %r does not have a plain path shape" % e)
        if e not in out:
            out.append(e)
    if not out:
        fail("the classpath list is empty")
    return out


def read_text(path):
    try:
        with open(path, encoding="utf-8") as f:
            return f.read()
    except (OSError, ValueError) as e:
        fail("the list file %s is not readable (%s)" % (path, e.__class__.__name__))


def holds(jar, cls):
    try:
        with zipfile.ZipFile(jar) as z:
            z.getinfo(cls)
        return True
    except (KeyError, OSError, zipfile.BadZipFile):
        return False


mode = sys.argv[1]
if mode == "spark":
    path, key = sys.argv[2:4]
    try:
        with open(path, encoding="utf-8") as f:
            lines = f.read().splitlines()
    except (OSError, ValueError) as e:
        fail("%s is not readable (%s)" % (path, e.__class__.__name__))
    value, names = None, set()
    for raw in lines:
        s = raw.strip()
        if not s or s[0] in "#!":
            continue
        m = PROP.match(raw)
        if not m:
            continue
        if "classpath" in m.group(1).lower():
            names.add(m.group(1))
        if m.group(1) == key:
            value = m.group(2)
    if value is None:
        fail("%s does not set %s (classpath keys present: %s)" % (path, key, " ".join(sorted(names)) or "none"))
    if value.endswith("\\"):
        fail("%s continues %s on the next line, which this script does not read" % (path, key))
    if not value:
        fail("%s sets %s to an empty value" % (path, key))
    print(value)
elif mode == "colon":
    print(":".join(entries(sys.argv[2], ":")))
elif mode == "mrcp":
    out = entries(sys.argv[2], ",", BASE_ENTRY)
    out += [e for e in entries(sys.argv[3], ":") if e not in out]
    print(",".join(out))
elif mode == "mrpaths":
    paths = []
    for e in entries(sys.argv[2], ",", BASE_ENTRY):
        for p in re.split(r":|<CPS>", e):
            if p.startswith("/") and not re.search(r"[${}]", p) and p not in paths:
                paths.append(p)
    print(":".join(paths))
elif mode == "probe":
    cls = sys.argv[2]
    text = read_text(sys.argv[3])
    found = []
    for e in [x.strip() for x in re.split(r"[:\n]", text) if x.strip()]:
        if e.endswith("/*"):
            try:
                names = sorted(os.listdir(e[:-2]))
            except OSError:
                continue
            jars = [os.path.join(e[:-2], n) for n in names if n.endswith((".jar", ".JAR"))]
        elif e.endswith((".jar", ".JAR")):
            jars = [e]
        else:
            if os.path.isfile(os.path.join(e, cls)):
                found.append(e)
            continue
        found += [j for j in jars if os.path.isfile(j) and holds(j, cls)]
    if not found:
        fail("no entry provides %s" % cls)
    print(" ".join(dict.fromkeys(found)))
elif mode == "xmlprop":
    path, name = sys.argv[2:4]
    if not os.path.exists(path):
        print("absent-file\t")
        sys.exit(0)
    try:
        root = ET.parse(path).getroot()
    except (OSError, ET.ParseError) as e:
        fail("%s is not readable XML (%s)" % (path, e.__class__.__name__))
    state, value = "unset", ""
    for p in root.iter("property"):
        if (p.findtext("name") or "").strip() == name:
            value = " ".join((p.findtext("value") or "").split())
            state = "final" if (p.findtext("final") or "").strip().lower() == "true" else "set"
    print("%s\t%s" % (state, value))
elif mode == "diag":
    cls, found, scanned = sys.argv[2], [], 0
    for top in sys.argv[3:]:
        for d, subdirs, files in os.walk(top):
            subdirs.sort()
            if d[len(top):].count(os.sep) >= 4:
                subdirs[:] = []
            for n in sorted(files):
                if n.endswith((".jar", ".JAR")) and scanned < 5000 and len(found) < 20:
                    scanned += 1
                    if holds(os.path.join(d, n), cls):
                        found.append(os.path.join(d, n))
    print(" ".join(found) if found else "none (%d jars scanned)" % scanned)
else:
    fail("cp_tool: unknown mode %r" % mode)
PY
}

# jvm_tool <mode> <args>: Java runtime and failure-excerpt helper (header). Read-only; on failure
# prints one reason on stderr and returns 1.
#   jarmajor <jar> <main class file>  "<main class major> <required major> <classes checked>": the
#                                     class file major version of the main class, and the highest
#                                     one among it and every class under its top-level package
#                                     (header bytes 6-7 after the CAFEBABE magic)
#   excerpt <stderr file>             a JSON array of at most 12 sanitized lines from the last
#                                     256 KiB of the file (header, failure codes); "[]" when none
#                                     match or the file is unreadable
jvm_tool() {
  python3 -I -S - "$@" <<'PY'
import json
import re
import sys
import zipfile


def fail(msg):
    print(msg, file=sys.stderr)
    sys.exit(1)


def major(data, name):
    if len(data) < 8 or data[:4] != b"\xca\xfe\xba\xbe":
        fail("%s is not a Java class file (no CAFEBABE header)" % name)
    return int.from_bytes(data[6:8], "big")


THROW = re.compile(r'^(Exception in thread "([^"]{0,80})" |Caused by: )?'
                   r'((?:[A-Za-z_$][\w$]*\.)+[A-Za-z_$][\w$]*(?:Exception|Error|Throwable))(?::\s?(.*))?$')
FRAME = re.compile(r'^\s+at ([\w$.<>/-]+\([^()]{0,120}\))\s*$')
PREFIXED = re.compile(r'^(entity-resolution|graph-analytics|Error|copyToLocal|copyFromLocal|mkdir|test): (.*)$')
THREAD = re.compile(r'^[\w .-]{0,40}$')
REDACT = [
    (re.compile(r"`[^`']*'"), "`<redacted>'"),
    (re.compile(r"'[^']*'"), "'<redacted>'"),
    (re.compile(r'"[^"]*"'), '"<redacted>"'),
    (re.compile(r"`[^`]*`"), "`<redacted>`"),
    (re.compile(r"[\w.+-]+@[\w-]+(?:\.[\w-]+)+"), "<email>"),
    (re.compile(r"\b\d{4}-\d{4}-\d{4}-\d{3}[\dX]\b"), "<orcid>"),
    (re.compile(r"\b(?:AKIA|ASIA)[A-Z0-9]{16}\b"), "<access-key-id>"),
    (re.compile(r"(?i)\b([\w.-]*(?:secret|token|password|passwd|credential|authorization|api[_-]?key)[\w.-]*)\s*[=:]\s*\S+"),
     r"\1=<redacted>"),
    (re.compile(r"(https?://[^\s?]+)\?\S*"), r"\1?<redacted>"),
]


def clean(s):
    for pattern, repl in REDACT:
        s = pattern.sub(repl, s)
    return s


def ascii320(s):
    return "".join(c if 32 <= ord(c) < 127 else "?" for c in s)[:320]


mode = sys.argv[1]
if mode == "jarmajor":
    jar, main = sys.argv[2:4]
    try:
        with zipfile.ZipFile(jar) as z:
            try:
                with z.open(main) as f:
                    main_major = major(f.read(8), main)
            except KeyError:
                fail("%s holds no %s" % (jar, main))
            top = main.split("/", 1)[0] + "/"
            required, checked = main_major, 0
            for info in z.infolist():
                n = info.filename
                if n.startswith(top) and n.endswith(".class"):
                    with z.open(info) as f:
                        required = max(required, major(f.read(8), n))
                    checked += 1
    except (OSError, zipfile.BadZipFile) as e:
        fail("%s is not a readable jar (%s)" % (jar, e.__class__.__name__))
    print("%d %d %d" % (main_major, required, checked))
elif mode == "excerpt":
    try:
        with open(sys.argv[2], "rb") as f:
            f.seek(0, 2)
            f.seek(max(0, f.tell() - 262144))
            lines = f.read().decode("utf-8", "replace").splitlines()
    except OSError:
        print("[]")
        sys.exit(0)
    blocks, frames = [], 0
    for raw in lines:
        line = raw.rstrip()
        m = THROW.match(line)
        if m:
            prefix = m.group(1) or ""
            if m.group(2) is not None and not THREAD.match(m.group(2)):
                prefix = 'Exception in thread "<redacted>" '
            text = prefix + m.group(3) + ("" if m.group(4) is None else ": " + clean(m.group(4)))
            blocks.append([ascii320(text)])
            frames = 0
            continue
        m = FRAME.match(line)
        if m and blocks and frames < 3 and len(blocks[-1]) == frames + 1:
            blocks[-1].append(ascii320("    at " + m.group(1)))
            frames += 1
            continue
        m = PREFIXED.match(line)
        if m:
            blocks.append([ascii320(m.group(1) + ": " + clean(m.group(2)))])
            frames = 3
    kept = []
    for b in reversed(blocks):
        if len(kept) + len(b) > 12:
            if not kept:
                kept = b[:12]
            break
        kept = b + kept
    print(json.dumps(kept, ensure_ascii=True))
else:
    fail("jvm_tool: unknown mode %r" % mode)
PY
}

# s3_classpath_fail <message>: publish this stage's FAILED record (failure s3-classpath) and exit 3.
# No job was started, so no new --attempt is needed.
s3_classpath_fail() {
  if [[ "$stage" == "hadoop" ]]; then
    record "" "" "FAILED" ',"mapreduceFramework":"unverified","yarnApplicationIds":[],"failure":"s3-classpath"'
    die 3 "EMR S3 classpath: $*; no job was started"
  fi
  stage_fail 3 s3-classpath "EMR S3 classpath: $*; no job was started"
}

# probe_one <colon list> <class file>: cp_tool probe with the list written to a file under $work
# (printf is a shell builtin), never passed as one argv string (header, MAX_ARG_STRLEN).
probe_one() {
  printf '%s\n' "$1" >"$work/probe-classpath.list"
  cp_tool probe "$2" "$work/probe-classpath.list"
}

# probe_classes <colon list> <class file>...: sets PROBE_FOUND ("<class>=<jars>" per class, space
# separated) and returns 0 when entries of the list hold every class. Returns 1 with PROBE_MISSING
# set to the first class that no entry holds (cp_tool's normal "no entry provides" result only).
# Returns 2 with PROBE_ERROR set to the probe's own output and exit status when the probe failed
# for any other reason, so such a failure is never reported as a missing class. Read-only.
probe_classes() {
  local list="$1" cls="" out="" rc=0
  shift
  PROBE_FOUND=""
  PROBE_MISSING=""
  PROBE_ERROR=""
  for cls in "$@"; do
    rc=0
    out="$(probe_one "$list" "$cls" 2>&1)" || rc=$?
    if ((rc != 0)); then
      if [[ "$rc" -eq 1 && "$out" == "no entry provides ${cls}" ]]; then
        PROBE_MISSING="$cls"
        return 1
      fi
      PROBE_ERROR="the probe for ${cls##*/} failed with exit ${rc}: $(printf '%s' "${out:-no output}" | tr '\n' ' ' | cut -c 1-2000)"
      return 2
    fi
    PROBE_FOUND="${PROBE_FOUND:+${PROBE_FOUND} }${cls##*/}=${out}"
  done
}

# node_jars <class file>: the diagnostic list of jars on this node that hold the class.
node_jars() {
  cp_tool diag "$1" "${SDK_DIAG_DIRS[@]}" 2>&1 || true
}

# resolve_s3_classpath: EMR-provided S3 classpath (header). Sets S3_CLIENT_CP and exports it as
# HADOOP_CLASSPATH for every later `hadoop` command; for the Hadoop stage also sets MR_APP_CP.
resolve_s3_classpath() {
  local driver_cp="" executor_cp="" eff="" hint="" mr="" state="" value="" base_paths="" ctr_cp=""
  local missing="" prc=0 hrc=0
  driver_cp="$(cp_tool spark "$SPARK_DEFAULTS" spark.driver.extraClassPath 2>&1)" ||
    s3_classpath_fail "${driver_cp}, so the AWS SDK v2 that S3A needs cannot be located"
  S3_CLIENT_CP="$(cp_tool colon "$driver_cp" 2>&1)" ||
    s3_classpath_fail "spark.driver.extraClassPath: ${S3_CLIENT_CP}"
  # The client classpath as the launcher builds it (Hadoop's jars, hadoop-env.sh, HADOOP_CLASSPATH),
  # with wildcards expanded; the last non-empty stdout line.
  rm -f "$work/hadoop-classpath.err"
  if ! eff="$(HADOOP_CLASSPATH="$S3_CLIENT_CP" timeout 120 hadoop classpath --glob 2>"$work/hadoop-classpath.err")"; then
    s3_classpath_fail "could not print the hadoop client classpath (hadoop classpath --glob failed or timed out: $(tail -n 3 "$work/hadoop-classpath.err" 2>/dev/null | tr '\n' ' '))"
  fi
  eff="$(printf '%s\n' "$eff" | awk 'NF { l = $0 } END { print l }')"
  [[ -n "$eff" ]] || s3_classpath_fail "hadoop classpath --glob printed no classpath"
  probe_classes "$eff" "${CLIENT_PROBE_CLASSES[@]}" || prc=$?
  ((prc != 2)) ||
    s3_classpath_fail "could not probe the hadoop client classpath (hadoop classpath --glob with HADOOP_CLASSPATH = spark.driver.extraClassPath, ${#eff} bytes): ${PROBE_ERROR}"
  if ((prc != 0)); then
    missing="$PROBE_MISSING"
    hint=""
    probe_classes "$S3_CLIENT_CP" "$missing" || hrc=$?
    case "$hrc" in
      0) hint="; spark.driver.extraClassPath does hold it, so ${HADOOP_CONF}/hadoop-env.sh probably replaces HADOOP_CLASSPATH instead of appending to it" ;;
      2) hint="; the probe of spark.driver.extraClassPath itself failed (${PROBE_ERROR})" ;;
    esac
    s3_classpath_fail "the hadoop client classpath (hadoop classpath --glob with HADOOP_CLASSPATH = spark.driver.extraClassPath) provides no ${missing}, so the hadoop client cannot open s3:// paths${hint}; jars on this node that provide it (diagnostic): $(node_jars "$missing")"
  fi
  step "${stage}: S3 classes on the hadoop client classpath (hadoop classpath --glob, HADOOP_CLASSPATH = spark.driver.extraClassPath): ${PROBE_FOUND}"
  export HADOOP_CLASSPATH="$S3_CLIENT_CP"
  [[ "$stage" == "hadoop" ]] || return 0

  executor_cp="$(cp_tool spark "$SPARK_DEFAULTS" spark.executor.extraClassPath 2>&1)" ||
    s3_classpath_fail "${executor_cp}, so the MapReduce containers could not open s3:// paths"
  executor_cp="$(cp_tool colon "$executor_cp" 2>&1)" ||
    s3_classpath_fail "spark.executor.extraClassPath: ${executor_cp}"
  mr="$(cp_tool xmlprop "${HADOOP_CONF}/mapred-site.xml" mapreduce.application.classpath 2>&1)" ||
    s3_classpath_fail "${mr}"
  state="${mr%%$'\t'*}"
  value="${mr#*$'\t'}"
  case "$state" in
    final) s3_classpath_fail "${HADOOP_CONF}/mapred-site.xml marks mapreduce.application.classpath final, so the job's -D value would be ignored and the containers would lack the AWS SDK v2" ;;
    set) [[ -n "$value" ]] || value="$MR_DEFAULT_APP_CLASSPATH" ;;
    unset | absent-file) value="$MR_DEFAULT_APP_CLASSPATH" ;;
    *) s3_classpath_fail "unexpected mapred-site.xml state: ${mr}" ;;
  esac
  MR_APP_CP="$(cp_tool mrcp "$value" "$executor_cp" 2>&1)" ||
    s3_classpath_fail "mapreduce.application.classpath: ${MR_APP_CP}"
  base_paths="$(cp_tool mrpaths "$value" 2>&1)" ||
    s3_classpath_fail "mapreduce.application.classpath: ${base_paths}"
  ctr_cp="${executor_cp}${base_paths:+:${base_paths}}"
  prc=0
  probe_classes "$ctr_cp" "${CONTAINER_PROBE_CLASSES[@]}" || prc=$?
  ((prc != 2)) ||
    s3_classpath_fail "could not probe the MapReduce container classpath (spark.executor.extraClassPath and the plain-path mapreduce.application.classpath entries): ${PROBE_ERROR}"
  if ((prc != 0)); then
    s3_classpath_fail "the MapReduce container classpath (spark.executor.extraClassPath and the plain-path mapreduce.application.classpath entries, checked on this node) provides no ${PROBE_MISSING}, so the MapReduce containers could not open s3:// paths; jars on this node that provide it (diagnostic): $(node_jars "$PROBE_MISSING")"
  fi
  step "hadoop: MapReduce container classpath (mapred-site ${state}, then spark.executor.extraClassPath; on this node: ${PROBE_FOUND}): ${MR_APP_CP}"
  s3a_container_diag "$ctr_cp"
}

# s3a_container_diag <container colon list>: warning-only diagnostic (header), never a failure.
# Prints whether S3AFileSystem is on the container list plus the plain-path entries of
# yarn.application.classpath in yarn-site.xml (checked on this node). Entries with $VAR or {{VAR}}
# expand only in the container and are not checked, so "not found" does not prove absence.
s3a_container_diag() {
  local y="" ystate="" yvalue="" ypaths="" drc=0
  local tag="hadoop: S3AFileSystem for the MapReduce containers (diagnostic, not enforced)"
  if ! y="$(cp_tool xmlprop "${HADOOP_CONF}/yarn-site.xml" yarn.application.classpath 2>&1)"; then
    step "${tag}: WARNING yarn.application.classpath not read: ${y}"
    return 0
  fi
  ystate="${y%%$'\t'*}"
  yvalue="${y#*$'\t'}"
  if [[ "$ystate" == "set" || "$ystate" == "final" ]] && [[ -n "$yvalue" ]]; then
    if ! ypaths="$(cp_tool mrpaths "$yvalue" 2>&1)"; then
      step "${tag}: WARNING yarn.application.classpath not checked: ${ypaths}"
      return 0
    fi
  fi
  probe_classes "${1}${ypaths:+:${ypaths}}" "$S3A_PROBE_CLASS" || drc=$?
  case "$drc" in
    0) step "${tag}: on the container list plus the plain-path yarn.application.classpath entries (yarn-site ${ystate}): ${PROBE_FOUND}" ;;
    1) step "${tag}: WARNING not on the container list plus the plain-path yarn.application.classpath entries (yarn-site ${ystate}); entries with \$VAR or {{VAR}} were not checked, so the containers may still get hadoop-aws through them" ;;
    *) step "${tag}: WARNING ${PROBE_ERROR}" ;;
  esac
  return 0
}

# jvm_dirs: the directory names under /usr/lib/jvm (diagnostic only; nothing is chosen from them).
jvm_dirs() {
  local d out=""
  for d in "${JVM_DIAG_DIR}"/*/; do
    [[ -d "$d" ]] || continue
    d="${d%/}"
    out="${out:+${out} }${d##*/}"
  done
  printf '%s' "${out:-none}"
}

# java_props <java binary>: sets JP_CLASS (the integer part of java.class.version, the highest class
# file major version the JVM loads) and JP_SPEC (java.specification.version) from
# `<java> -XshowSettings:properties -version` (timeout 60 s). Returns 1 with JP_ERROR set when the
# JVM cannot be run or prints neither value. Read-only.
java_props() {
  local out="" rc=0
  JP_CLASS=""
  JP_SPEC=""
  JP_ERROR=""
  out="$(timeout 60 "$1" -XshowSettings:properties -version 2>&1)" || rc=$?
  if ((rc != 0)); then
    JP_ERROR="${1} -XshowSettings:properties -version exited ${rc}: $(printf '%s' "${out:-no output}" | tail -n 3 | tr '\n' ' ' | cut -c 1-300)"
    return 1
  fi
  JP_CLASS="$(sed -n 's/^[[:space:]]*java\.class\.version = \([0-9][0-9]*\)\(\.[0-9]*\)\{0,1\}[[:space:]]*$/\1/p' <<<"$out" | head -n 1)"
  JP_SPEC="$(sed -n 's/^[[:space:]]*java\.specification\.version = \([0-9][0-9.]*\)[[:space:]]*$/\1/p' <<<"$out" | head -n 1)"
  if [[ ! "$JP_CLASS" =~ ^[0-9]{2,3}$ || ! "$JP_SPEC" =~ ^[0-9][0-9.]{0,7}$ ]]; then
    JP_ERROR="${1} -XshowSettings:properties -version printed no java.class.version and java.specification.version"
    return 1
  fi
}

# select_hadoop_java: the JVM EMR configured for Hadoop (header). Sets SEL_HOME (empty when the
# java on PATH is used), SEL_SOURCE (hadoop-envvars, step-environment or path) and SEL_JAVA (the
# java binary). Fails the stage (java-runtime, exit 3) when no JVM is found or its path has an
# unexpected shape. Read-only: `hadoop envvars` prints the launcher's environment and starts no JVM.
select_hadoop_java() {
  local out="" home=""
  if out="$(timeout 60 hadoop envvars 2>"$work/hadoop-envvars.err")"; then
    home="$(sed -n "s/^JAVA_HOME='\(.*\)'\$/\1/p" <<<"$out" | tail -n 1)"
  fi
  if [[ -n "$home" ]]; then
    SEL_HOME="$home"
    SEL_SOURCE="hadoop-envvars"
  elif [[ -n "${JAVA_HOME:-}" ]]; then
    SEL_HOME="$JAVA_HOME"
    SEL_SOURCE="step-environment"
  else
    SEL_HOME=""
    SEL_SOURCE="path"
  fi
  if [[ -n "$SEL_HOME" ]]; then
    [[ "$SEL_HOME" =~ $JVM_PATH_RE ]] ||
      stage_fail 3 java-runtime "JAVA_HOME from ${SEL_SOURCE} does not have a plain path shape; no job was started"
    SEL_JAVA="${SEL_HOME%/}/bin/java"
    [[ -x "$SEL_JAVA" && -f "$SEL_JAVA" ]] ||
      stage_fail 3 java-runtime "${SEL_JAVA} (JAVA_HOME from ${SEL_SOURCE}) is not an executable file; JVMs under ${JVM_DIAG_DIR} (diagnostic): $(jvm_dirs); no job was started"
  else
    SEL_JAVA="$(command -v java 2>/dev/null || true)"
    [[ -n "$SEL_JAVA" ]] ||
      stage_fail 3 java-runtime "no JVM: hadoop envvars printed no JAVA_HOME ($(tail -n 2 "$work/hadoop-envvars.err" 2>/dev/null | tr '\n' ' ' | cut -c 1-300)), the step environment has none, and no java is on PATH; JVMs under ${JVM_DIAG_DIR} (diagnostic): $(jvm_dirs); no job was started"
    [[ "$SEL_JAVA" =~ $JVM_PATH_RE ]] ||
      stage_fail 3 java-runtime "the java on PATH does not have a plain path shape; no job was started"
  fi
}

# check_jvm <java binary> <JAVA_HOME or empty> <source> <jar> <main class file> <label>: the
# preflight (header). Fails the stage before the job with jar-invalid (the jar or a class header is
# unreadable) or java-runtime (the JVM cannot be run, or its class file limit is below the jar's
# version). Sets JAR_REQ and JVM_JSON (the record's jvm member) and prints the result.
check_jvm() {
  local java="$1" home="$2" source="$3" jar="$4" cls="$5" label="$6" hdr="" main="" req="" n=""
  JVM_JSON=""
  hdr="$(jvm_tool jarmajor "$jar" "$cls" 2>&1)" ||
    stage_fail 3 jar-invalid "${label}: cannot read the class file version from ${jar}: ${hdr}; no job was started"
  IFS=' ' read -r main req n <<<"$hdr"
  [[ "$main" =~ ^[0-9]{2,3}$ && "$req" =~ ^[0-9]{2,3}$ && "$n" =~ ^[0-9]+$ ]] ||
    stage_fail 3 jar-invalid "${label}: unexpected class file versions of ${jar}: ${hdr}; no job was started"
  JAR_REQ="$req"
  java_props "$java" ||
    stage_fail 3 java-runtime "${label}: cannot read the version of ${java} (from ${source}): ${JP_ERROR}; JVMs under ${JVM_DIAG_DIR} (diagnostic): $(jvm_dirs); no job was started"
  JVM_JSON="{\"javaHome\":\"${home}\",\"javaBinary\":\"${java}\",\"javaSource\":\"${source}\",\"javaSpecificationVersion\":\"${JP_SPEC}\",\"javaClassVersion\":${JP_CLASS},\"jarClassVersion\":${req}}"
  if ((JP_CLASS < req)); then
    stage_fail 3 java-runtime "${label}: the JVM ${java} (from ${source}; Java ${JP_SPEC}, class file versions up to ${JP_CLASS}) cannot run ${jar##*/} (class file version ${req}, Java $((req - 44)); main class ${main}); JVMs under ${JVM_DIAG_DIR} (diagnostic): $(jvm_dirs); no job was started"
  fi
  step "${label}: JVM ${java} (from ${source}; Java ${JP_SPEC}, class file versions up to ${JP_CLASS}) can run ${jar##*/} (class file version ${req}; main class ${main}; ${n} classes under ${cls%%/*}/)"
}

# spark_submit_java_home <JAVA_HOME given to spark-submit, possibly empty>: the JAVA_HOME that
# spark-submit's launcher runs with (header): bin/spark-class sources spark-env.sh with `set -a`
# and then uses $JAVA_HOME/bin/java, or the java on PATH when JAVA_HOME is empty. Modelled by
# sourcing spark-env.sh the same way in a child bash (output discarded, timeout 60 s); without a
# spark-env.sh the given value is kept. Returns 1 when spark-env.sh exists but cannot be read.
spark_submit_java_home() {
  if [[ ! -e "$SPARK_ENV" ]]; then
    printf '%s' "$1"
    return 0
  fi
  [[ -r "$SPARK_ENV" ]] || return 1
  # shellcheck disable=SC2016 # $1 and $JAVA_HOME expand in the child bash
  JAVA_HOME="$1" timeout 60 bash -c 'set -a; . "$1" >/dev/null 2>&1; printf "%s" "${JAVA_HOME:-}"' spark-env "$SPARK_ENV"
}

case "$stage" in
  hadoop)
    # Every verification below parses JSON with python3: refuse before any job is started.
    command -v python3 >/dev/null 2>&1 ||
      die 3 "python3 not found on the primary node; the MapReduce verification cannot run, so the job was not started"
    retry_hint="rerun the pipeline with a new --attempt (for example --attempt $((attempt + 1))): with the same --attempt the run ID stays the same, the driver skips the sub-stages already written, and they cannot be verified"

    # EMR-provided S3 classpath (header), before any YARN call; then the unenforced diagnostic.
    resolve_s3_classpath
    aux="$(cp_tool xmlprop "${HADOOP_CONF}/yarn-site.xml" yarn.nodemanager.aux-services 2>&1 || true)"
    jhs="$(cp_tool xmlprop "${HADOOP_CONF}/mapred-site.xml" mapreduce.jobhistory.address 2>&1 || true)"
    step "hadoop: node configuration (diagnostic, not enforced): yarn.nodemanager.aux-services=[${aux//$'\t'/ }] mapreduce.jobhistory.address=[${jhs//$'\t'/ }]"

    # MapReduce on YARN (header): the applications that exist before the job are excluded (a
    # standing cluster may hold earlier ones).
    step "hadoop: list YARN MAPREDUCE applications before the job (read-only)"
    # Header "Signals": the listings run through run_aux, their output in a file.
    run_aux_to "$work/yarn-before.tsv" mapreduce_apps ALL ||
      die 3 "could not list YARN applications (yarn application -list failed or timed out); the MapReduce job was not started"
    yarn_before="$(cat "$work/yarn-before.tsv")"
    # Stage sizing options (header): the split bound is a generic option like the two above.
    split_opts=()
    [[ -z "$split_max_bytes" ]] || split_opts=(-D "mapreduce.input.fileinputformat.split.maxsize=${split_max_bytes}")
    step "hadoop: PipelineDriver code=${code_version} attempt=${attempt} -D mapreduce.framework.name=yarn -D mapreduce.application.classpath=(above)${split_max_bytes:+ -D mapreduce.input.fileinputformat.split.maxsize=${split_max_bytes}}"
    # The driver runs through run_job (header "Signals"), so a TERM or INT is handled within about 1 s.
    hadoop_driver() {
      HADOOP_CLASSPATH="$LIB/hadoop.jar:${S3_CLIENT_CP}" hadoop scholarchain.hadoop.pipeline.PipelineDriver \
        -D mapreduce.framework.name=yarn \
        -D "mapreduce.application.classpath=${MR_APP_CP}" \
        "${split_opts[@]}" \
        --config "$CONFIG" --code-version "$code_version" --attempt "$attempt" | tee "$work/hadoop.out"
    }
    if ! run_job hadoop_driver; then
      hadoop_fail_closed unverified driver-failed "hadoop stage failed (PipelineDriver exited non-zero; a sub-stage directory left without _SUCCESS stops every later run of the same run ID)"
    fi
    printed_run_id="$(sed -n 's/^runId=//p' "$work/hadoop.out" | tail -n 1)"
    printed_run_dir="$(sed -n 's/^runDir=//p' "$work/hadoop.out" | tail -n 1)"
    [[ "$printed_run_id" =~ $RUN_ID_RE ]] ||
      hadoop_fail_closed unverified no-run-id "hadoop stage printed no well-formed runId"
    hadoop_run_id="$printed_run_id"
    [[ "$printed_run_dir" =~ $RUN_DIR_RE && "$printed_run_dir" == *"/run=${hadoop_run_id}/"* ]] ||
      hadoop_fail_closed unverified no-run-dir "hadoop stage printed no well-formed runDir under run=${hadoop_run_id}"
    hadoop_run_dir="$printed_run_dir"

    # The driver prints one "stage <name>: <status>" line per sub-stage; RAN means one MapReduce
    # job was submitted and succeeded. Any other line shape, or a repeated name, fails closed.
    mapfile -t stage_lines < <(grep '^stage ' "$work/hadoop.out" || true)
    [[ ${#stage_lines[@]} -gt 0 ]] ||
      hadoop_fail_closed unverified no-stage-lines "hadoop stage printed no 'stage <name>: <status>' line; where MapReduce ran cannot be verified"
    sub_order=()
    ran=()
    skipped=()
    report_pairs=()
    declare -A sub_status=()
    for line in "${stage_lines[@]}"; do
      [[ "$line" =~ ^stage\ ([a-z0-9_-]+):\ (RAN|SKIPPED_ALREADY_COMPLETE|EMPTY_INPUT)$ ]] ||
        hadoop_fail_closed unverified bad-stage-line "unrecognised hadoop stage status line: ${line}"
      sub="${BASH_REMATCH[1]}"
      [[ -z "${sub_status[$sub]:-}" ]] ||
        hadoop_fail_closed unverified bad-stage-line "hadoop sub-stage ${sub} printed more than one status line"
      sub_status[$sub]="${BASH_REMATCH[2]}"
      sub_order+=("$sub")
      report_pairs+=("${sub}=${BASH_REMATCH[2]}")
      case "${BASH_REMATCH[2]}" in
        RAN) ran+=("$sub") ;;
        SKIPPED_ALREADY_COMPLETE) skipped+=("$sub") ;;
      esac
    done
    ran_jobs=${#ran[@]}

    # Verification marker (header): every skipped sub-stage must be covered by the marker of this
    # run ID, which only a fully verified earlier execution writes.
    marker_uri="s3://${SCHOLARCHAIN_REPORTS_BUCKET}/${MARKER_PREFIX}/${hadoop_run_id}.json"
    declare -A prior_entry=()
    if [[ ${#skipped[@]} -gt 0 ]]; then
      step "hadoop: sub-stage(s) skipped as already complete: $(join_words "${skipped[@]}"); read the YARN verification marker ${marker_uri} (read-only)"
      rm -f "$work/hadoop-marker-in.json"
      if ! run_aux timeout 120 aws s3 cp --only-show-errors "$marker_uri" "$work/hadoop-marker-in.json"; then
        hadoop_fail_closed unverified marker-missing "sub-stage(s) $(join_words "${skipped[@]}") were skipped as already complete, but the YARN verification marker ${marker_uri} is missing or unreadable, so their outputs are not verified as MapReduce on YARN (an earlier execution of this run ID did not pass verification, for example its jobs ran in LocalJobRunner)"
      fi
      if ! marker_out="$(json_check marker "$work/hadoop-marker-in.json" "$hadoop_run_id" "$hadoop_run_dir" \
        "$code_version" "$config_sha256" "$attempt" "${skipped[@]}" 2>&1)"; then
        hadoop_fail_closed unverified marker-mismatch "the YARN verification marker ${marker_uri} does not verify the skipped sub-stage(s) $(join_words "${skipped[@]}"): ${marker_out}"
      fi
      # Each verified entry is kept as the marker entry JSON that the new marker carries over.
      while IFS= read -r entry; do
        [[ "$entry" =~ $PRIOR_RE ]] ||
          hadoop_fail_closed unverified marker-mismatch "unexpected marker entry from ${marker_uri}: ${entry}"
        prior_entry[${BASH_REMATCH[1]}]="$(marker_entry "${BASH_REMATCH[1]}" "${BASH_REMATCH[2]}" "${BASH_REMATCH[3]}" "${BASH_REMATCH[6]}")" ||
          hadoop_fail_closed unverified marker-mismatch "unexpected marker entry from ${marker_uri}: ${entry}"
      done <<<"$marker_out"
      for sub in "${skipped[@]}"; do
        [[ -n "${prior_entry[$sub]:-}" ]] ||
          hadoop_fail_closed unverified marker-mismatch "the YARN verification marker ${marker_uri} does not cover the skipped sub-stage ${sub}"
      done
    fi

    # New applications (not listed before the job) named scholarchain-<sub-stage> that finished
    # with final state SUCCEEDED, one or more per RAN sub-stage; the listing is repeated (bounded,
    # read-only) until every RAN sub-stage is covered.
    declare -A stage_apps=()
    if ((ran_jobs > 0)); then
      poll=0
      yarn_listed=no
      missing=("${ran[@]}")
      while :; do
        poll=$((poll + 1))
        step "hadoop: list YARN MAPREDUCE applications after the job (read-only, ${poll}/${YARN_POLL_ATTEMPTS})"
        if run_aux_to "$work/yarn-after.tsv" mapreduce_apps FINISHED,FAILED,KILLED; then
          yarn_after="$(cat "$work/yarn-after.tsv")"
          yarn_listed=yes
          missing=()
          for sub in "${ran[@]}"; do
            stage_apps[$sub]="$(awk -F'\t' -v want="scholarchain-${sub}" '
              NR == FNR { seen[$1] = 1; next }
              $1 != "" && !($1 in seen) && $2 == want && $4 == "SUCCEEDED" { print $1 }' \
              <(printf '%s\n' "$yarn_before") <(printf '%s\n' "$yarn_after") | sort -u | paste -sd ',' -)"
            [[ -n "${stage_apps[$sub]}" ]] || missing+=("$sub")
          done
          if [[ ${#missing[@]} -eq 0 ]]; then
            break
          fi
        else
          yarn_listed=no
        fi
        if ((poll >= YARN_POLL_ATTEMPTS)); then
          break
        fi
        run_aux sleep "$YARN_POLL_SECONDS"
      done
      [[ "$yarn_listed" == "yes" ]] ||
        hadoop_fail_closed unverified yarn-unlisted "could not list YARN applications after the job; MapReduce on YARN is not verified"
      if [[ ${#missing[@]} -gt 0 ]]; then
        hadoop_fail_closed unverified yarn-unverified "the driver reports ${ran_jobs} MapReduce job(s) RAN but YARN lists a new SUCCEEDED MAPREDUCE application for only $((ran_jobs - ${#missing[@]})) of them (none named $(join_words "${missing[@]/#/scholarchain-}")): the jobs did not run on YARN (LocalJobRunner?); failing closed"
      fi
      yarn_log=""
      for sub in "${ran[@]}"; do
        IFS=',' read -r -a ids <<<"${stage_apps[$sub]}"
        for app in "${ids[@]}"; do
          [[ "$app" =~ $APP_ID_RE ]] || hadoop_fail_closed unverified yarn-unverified "malformed YARN application ID ${app}"
          hadoop_yarn_ids_json="${hadoop_yarn_ids_json:+${hadoop_yarn_ids_json},}\"${app}\""
        done
        yarn_log="${yarn_log:+${yarn_log} }${sub}=${stage_apps[$sub]}"
      done
      step "hadoop: driver jobs RAN=${ran_jobs}; new SUCCEEDED YARN MAPREDUCE applications: ${yarn_log}"

      # Job counters (header): the driver's report must list every sub-stage as printed, and each
      # RAN sub-stage with an INPUT_RECORDS counter above 0.
      report_uri="${hadoop_run_dir%/}/reports/pipeline-report.json"
      step "hadoop: read ${report_uri} (job counters of the RAN sub-stages, read-only)"
      rm -f "$work/pipeline-report.json"
      if ! run_aux_to "$work/pipeline-report.json" timeout 300 hadoop fs -cat "$report_uri"; then
        hadoop_fail_closed yarn counters-unreadable "could not read ${report_uri}, so the job counters of the RAN sub-stage(s) are not verified"
      fi
      if ! counters_out="$(json_check report "$work/pipeline-report.json" "$hadoop_run_id" "${report_pairs[@]}" 2>&1)"; then
        hadoop_fail_closed yarn counters-absent "${counters_out}; the job counters were probably not retrievable after the job (is the MapReduce JobHistory server running?), so the driver's counter-based checks (dblpRecordBoundary, rejectReconciliation) cannot be trusted"
      fi
      step "hadoop: input records of the RAN sub-stages: $(tr '\t\n' '= ' <<<"$counters_out" | sed 's/ $//')"
    else
      step "hadoop: no MapReduce job was submitted (every sub-stage SKIPPED_ALREADY_COMPLETE or EMPTY_INPUT)"
    fi

    # Every check passed: write the verification marker (the only place it is written), then the
    # handover and the SUCCEEDED record. Skipped sub-stages keep the marker entries that verified
    # them; RAN and EMPTY_INPUT sub-stages get entries for this execution.
    entries=""
    for sub in "${sub_order[@]}"; do
      case "${sub_status[$sub]}" in
        RAN) e="$(marker_entry "$sub" RAN "${stage_apps[$sub]}" "$execution")" || e="" ;;
        EMPTY_INPUT) e="$(marker_entry "$sub" EMPTY_INPUT "" "$execution")" || e="" ;;
        *) e="${prior_entry[$sub]:-}" ;;
      esac
      [[ -n "$e" ]] ||
        hadoop_fail_closed unverified marker-unbuildable "could not build the verification marker entry of sub-stage ${sub}"
      entries="${entries:+${entries},}${e}"
    done
    printf '{"schemaVersion":"%s","runId":"%s","runDirectory":"%s","codeVersion":"%s","configSha256":"%s","attempt":%s,"updatedAt":"%s","updatedByExecution":"%s","stages":[%s]}\n' \
      "$MARKER_SCHEMA" "$hadoop_run_id" "$hadoop_run_dir" "$code_version" "$config_sha256" "$attempt" \
      "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$execution" "$entries" >"$work/hadoop-marker-out.json"
    if ((ran_jobs > 0)); then framework="yarn"; else framework="no-job-submitted"; fi
    step "hadoop: write the YARN verification marker ${marker_uri}"
    if ! run_aux timeout 120 aws s3 cp --only-show-errors --sse aws:kms --sse-kms-key-id "$SCHOLARCHAIN_EMR_DATA_KMS_KEY_ARN" \
      "$work/hadoop-marker-out.json" "$marker_uri"; then
      record "$hadoop_run_id" "$hadoop_run_dir" "FAILED" ",\"mapreduceFramework\":\"${framework}\",\"yarnApplicationIds\":[${hadoop_yarn_ids_json}],\"failure\":\"marker-unpublished\",\"splitMaxBytes\":${split_max_json}"
      die 5 "could not publish the YARN verification marker ${marker_uri}; ${retry_hint}"
    fi

    printf '%s\n' "$hadoop_run_dir" >"$work/hadoop-run-dir"
    record "$hadoop_run_id" "$hadoop_run_dir" "SUCCEEDED" ",\"mapreduceFramework\":\"${framework}\",\"yarnApplicationIds\":[${hadoop_yarn_ids_json}],\"yarnVerificationMarker\":\"${marker_uri}\",\"verifiedSubStages\":[${entries}],\"splitMaxBytes\":${split_max_json}"
    step "hadoop run directory: ${hadoop_run_dir}"
    ;;

  entity-resolution)
    [[ -s "$work/hadoop-run-dir" ]] ||
      stage_fail 3 missing-input "no Hadoop run directory handed over (${work}/hadoop-run-dir is missing or empty: the hadoop stage of this execution did not succeed on this cluster)"
    hadoop_run="$(cat "$work/hadoop-run-dir")"
    # EMR-provided S3 classpath (header): every `hadoop fs` call below opens s3:// paths.
    command -v python3 >/dev/null 2>&1 ||
      stage_fail 3 python3-missing "python3 not found on the primary node; the EMR S3 classpath and the Java runtime cannot be checked"
    resolve_s3_classpath
    # Java runtime (header): the Hadoop JVM, never the bare java on PATH.
    select_hadoop_java
    check_jvm "$SEL_JAVA" "$SEL_HOME" "$SEL_SOURCE" "$LIB/entity-resolution.jar" "$ER_MAIN_CLASS" "entity-resolution"
    export_dir="$work/hadoop-export"
    out_dir="$work/er-out"
    rm -rf "$export_dir" "$out_dir"
    mkdir -p "$export_dir" "$out_dir"
    step "entity-resolution: copy Hadoop export ${hadoop_run} to local disk"
    rc=0
    run_aux run_teed "$work/er-copy.out" "$work/er-copy.err" timeout 1800 hadoop fs -copyToLocal "${hadoop_run}/*" "$export_dir/" || rc=$?
    ((rc == 0)) ||
      stage_fail 4 input-copy-failed "could not copy the Hadoop export ${hadoop_run} to local disk (hadoop fs -copyToLocal exited ${rc})" "$rc" "$work/er-copy.err"
    # JVM options after the class path, before the main class: header "Signals" (out-of-memory exit
    # and GC log, always) and "Stage sizing options" (-Xmx).
    jvm_opts=(-XX:+ExitOnOutOfMemoryError "-Xlog:gc:stdout:time,uptime")
    [[ -z "$jvm_max_heap" ]] || jvm_opts+=("-Xmx${jvm_max_heap}")
    step "entity-resolution: ResolveCli adjudicator=${adjudicator} on ${SEL_JAVA} with $(join_words "${jvm_opts[@]}")"
    # RUNNING record before the JVM starts, and again once the memory preflight line is on stderr
    # (header "Signals").
    : >"$work/er.err"
    er_stderr_members "$work/er.err"
    er_running_extra() { printf ',"phase":"resolve","jvm":%s,"jvmMaxHeap":%s%s' "$JVM_JSON" "$jvm_max_heap_json" "$ER_STDERR_JSON"; }
    publish_record "" "" "RUNNING" "$(er_running_extra)" 60 ||
      step "entity-resolution: WARNING could not publish the RUNNING record; continuing"
    er_preflight_published=0
    er_poll() {
      [[ "$er_preflight_published" == "0" ]] || return 0
      grep -q '^entity-resolution: memory preflight ' "$work/er.err" 2>/dev/null || return 0
      er_preflight_published=1
      er_stderr_members "$work/er.err"
      step "entity-resolution: memory preflight line seen; publish the RUNNING record with it"
      publish_record "" "" "RUNNING" "$(er_running_extra)" 60 ||
        step "entity-resolution: WARNING could not publish the RUNNING record with the preflight line; continuing"
    }
    rc=0
    JOB_POLL_HOOK=er_poll JOB_MEM_SAMPLES=1
    run_job run_teed "$work/er.out" "$work/er.err" "$SEL_JAVA" -cp "$LIB/entity-resolution.jar" "${jvm_opts[@]}" scholarchain.er.pipeline.ResolveCli \
      --export "$export_dir" --config "$CONFIG" --out "$out_dir" \
      --code-version "$code_version" --attempt "$attempt" --adjudicator "$adjudicator" || rc=$?
    JOB_POLL_HOOK="" JOB_MEM_SAMPLES=0
    # The memory preflight verdict and the resources line (header), for this record and a FAILED one.
    er_stderr_members "$work/er.err"
    if ((rc == 3)) && grep -q '^Terminating due to java.lang.OutOfMemoryError' "$work/er.out" "$work/er.err" 2>/dev/null; then
      # The kind of OutOfMemoryError as HotSpot prints it ("Java heap space", "Metaspace", ...),
      # reduced to letters, digits, blanks and . _ - (header "Signals").
      oom_kind="$(sed -n 's/^Terminating due to java\.lang\.OutOfMemoryError: *//p' "$work/er.out" "$work/er.err" 2>/dev/null | head -n 1 | tr -c 'A-Za-z0-9 ._\n-' '?' | cut -c 1-80)" || oom_kind=""
      ER_STDERR_JSON="${ER_STDERR_JSON},\"outOfMemory\":true"
      stage_fail 4 resolve-failed "ResolveCli exited 3: the JVM ran out of memory (OutOfMemoryError: ${oom_kind:-kind not printed}) at -Xmx${jvm_max_heap:-default} and stopped (-XX:+ExitOnOutOfMemoryError); see memoryPreflight and the GC lines in the step stdout" "$rc" "$work/er.err"
    fi
    ((rc == 0)) ||
      stage_fail 4 resolve-failed "ResolveCli exited ${rc} (exit 2: the job refused its input or configuration, or the memory preflight refused the heap; see failureExcerpt and memoryPreflight)" "$rc" "$work/er.err"
    mapfile -t runs < <(find "$out_dir" -mindepth 1 -maxdepth 1 -type d -name 'run=*' -printf '%f\n')
    [[ ${#runs[@]} -eq 1 ]] ||
      stage_fail 4 no-run-id "expected exactly one run=<id> directory under ${out_dir}, found ${#runs[@]}"
    er_run_id="${runs[0]#run=}"
    [[ "$er_run_id" =~ $RUN_ID_RE ]] ||
      stage_fail 4 no-run-id "entity-resolution run directory ${runs[0]} does not name a well-formed run ID"
    [[ -f "$out_dir/${runs[0]}/run-manifest.json" ]] ||
      stage_fail 4 no-run-id "entity-resolution run directory ${runs[0]} has no run-manifest.json"
    # Entity-resolution publication (header): the run directory is copied into the existing parent,
    # so it lands as <parent>/run=<id>/; the run manifest must then be at the canonical prefix.
    er_parent="s3://${SCHOLARCHAIN_CURATED_BUCKET}/curated/entity-resolution"
    er_run="${er_parent}/${runs[0]}"
    STAGE_RUN_ID="$er_run_id"
    STAGE_RUN_DIR="${er_run}/"
    step "entity-resolution: publish ${er_run}/"
    rc=0
    run_aux run_teed "$work/er-publish.out" "$work/er-publish.err" timeout 1800 hadoop fs -mkdir -p "$er_parent" || rc=$?
    ((rc == 0)) || stage_fail 5 publish-failed "could not create ${er_parent} (hadoop fs -mkdir exited ${rc})" "$rc" "$work/er-publish.err"
    run_aux run_teed "$work/er-publish.out" "$work/er-publish.err" timeout 1800 hadoop fs -copyFromLocal "$out_dir/${runs[0]}" "${er_parent}/" || rc=$?
    ((rc == 0)) ||
      stage_fail 5 publish-failed "could not publish the entity-resolution run to ${er_run}/ (hadoop fs -copyFromLocal exited ${rc})" "$rc" "$work/er-publish.err"
    run_aux timeout 300 hadoop fs -test -f "${er_run}/run-manifest.json" ||
      stage_fail 5 publish-failed "the published entity-resolution run has no ${er_run}/run-manifest.json (the copy did not land at the canonical run prefix)"
    printf '%s\n' "$er_run" >"$work/er-run-dir"
    record "$er_run_id" "${er_run}/" "SUCCEEDED" ",\"jvm\":${JVM_JSON},\"jvmMaxHeap\":${jvm_max_heap_json}${ER_STDERR_JSON}"
    ;;

  spark)
    [[ -s "$work/hadoop-run-dir" && -s "$work/er-run-dir" ]] ||
      stage_fail 3 missing-input "no Hadoop or entity-resolution run handed over (${work}/hadoop-run-dir or er-run-dir is missing or empty: an earlier stage of this execution did not succeed on this cluster)"
    hadoop_run="$(cat "$work/hadoop-run-dir")"
    er_run="$(cat "$work/er-run-dir")"
    command -v python3 >/dev/null 2>&1 ||
      stage_fail 3 python3-missing "python3 not found on the primary node; the Java runtime cannot be checked"
    # Spark launch (header): the checkpoint root is on the default file system (diagnostic only).
    default_fs="$(cp_tool xmlprop "${HADOOP_CONF}/core-site.xml" fs.defaultFS 2>&1 || true)"
    step "spark: checkpoint root hdfs:///scholarchain/ckpt/${execution}; core-site.xml fs.defaultFS=[${default_fs//$'\t'/ }] (diagnostic, not enforced)"
    # Java runtime (header): spark-submit gets the Hadoop JVM as JAVA_HOME, and spark-env.sh may
    # replace it; the JVM that results is checked against the jar.
    select_hadoop_java
    if ! spark_home="$(spark_submit_java_home "$SEL_HOME")"; then
      stage_fail 3 java-runtime "cannot read ${SPARK_ENV}, so the JVM of spark-submit is unknown; no job was started"
    fi
    if [[ -z "$spark_home" ]]; then
      spark_java="$(command -v java 2>/dev/null || true)"
      spark_source="path"
      [[ -n "$spark_java" ]] ||
        stage_fail 3 java-runtime "spark-submit would run with no JAVA_HOME and there is no java on PATH; no job was started"
    else
      spark_java="${spark_home%/}/bin/java"
      if [[ "$spark_home" == "$SEL_HOME" ]]; then spark_source="$SEL_SOURCE"; else spark_source="spark-env"; fi
    fi
    [[ "$spark_java" =~ $JVM_PATH_RE && -x "$spark_java" && -f "$spark_java" ]] ||
      stage_fail 3 java-runtime "the JVM of spark-submit (from ${spark_source}) is not an executable file of a plain path shape; JVMs under ${JVM_DIAG_DIR} (diagnostic): $(jvm_dirs); no job was started"
    check_jvm "$spark_java" "$spark_home" "$spark_source" "$LIB/spark-analytics.jar" "$SPARK_MAIN_CLASS" "spark"
    spark_jvm_json="$JVM_JSON"
    # The YARN ApplicationMaster and the executors: an explicit JAVA_HOME in spark-defaults.conf is
    # checked on this node when it is a plain path; otherwise the NodeManager's JAVA_HOME applies.
    for key in spark.yarn.appMasterEnv.JAVA_HOME spark.executorEnv.JAVA_HOME; do
      ctr_home="$(cp_tool spark "$SPARK_DEFAULTS" "$key" 2>/dev/null)" || ctr_home=""
      if [[ -z "$ctr_home" ]]; then
        step "spark: ${key} is not set in spark-defaults.conf: the YARN containers get the NodeManager's JAVA_HOME (the Hadoop JVM that ran this execution's MapReduce tasks)"
      elif [[ ! "$ctr_home" =~ $JVM_PATH_RE || ! -x "${ctr_home%/}/bin/java" ]]; then
        step "spark: WARNING ${key} in spark-defaults.conf is not a JVM home of a plain path shape on this node; not checked"
      elif ! java_props "${ctr_home%/}/bin/java"; then
        stage_fail 3 java-runtime "spark: ${key}=${ctr_home} from spark-defaults.conf cannot be run: ${JP_ERROR}; no job was started"
      elif ((JP_CLASS < JAR_REQ)); then
        stage_fail 3 java-runtime "spark: ${key}=${ctr_home} from spark-defaults.conf is Java ${JP_SPEC} (class file versions up to ${JP_CLASS}), which cannot run spark-analytics.jar (class file version ${JAR_REQ}); no job was started"
      else
        step "spark: ${key}=${ctr_home} from spark-defaults.conf is Java ${JP_SPEC} (class file versions up to ${JP_CLASS}; checked on this node)"
      fi
    done
    JVM_JSON="$spark_jvm_json"
    # The stage segment equals the Spark run manifest's pipelineStage (GraphAnalyticsPipeline
    # PipelineStage), as storage's S3Layout run-prefix contract and rag's SparkStage require.
    out_root="s3://${SCHOLARCHAIN_GRAPH_BUCKET}/graph/spark-graph-analytics/"
    submit_env=()
    [[ -z "$SEL_HOME" ]] || submit_env=(env "JAVA_HOME=${SEL_HOME}")
    step "spark: GraphAnalyticsJob hadoop=${hadoop_run} er=${er_run} (spark-submit --master yarn --deploy-mode client, JVM ${spark_java})"
    rc=0
    # Through run_job (header "Signals"), so a TERM or INT is handled within about 1 s.
    run_job run_teed "$work/spark.out" "$work/spark.err" "${submit_env[@]}" spark-submit --master yarn --deploy-mode client \
      --class scholarchain.spark.cli.GraphAnalyticsJob "$LIB/spark-analytics.jar" \
      --config "$CONFIG" --hadoop-run "$hadoop_run" --er-run "$er_run" --out "$out_root" \
      --code-version "$code_version" --attempt "$attempt" \
      --checkpoint-root "hdfs:///scholarchain/ckpt/${execution}" || rc=$?
    ((rc == 0)) ||
      stage_fail 4 spark-submit-failed "spark-submit exited ${rc} (exit 2 from the job: it refused its input or configuration; see failureExcerpt)" "$rc" "$work/spark.err"
    spark_run_id="$(sed -n 's/^graph analytics run \([^ ]*\) -> .*$/\1/p' "$work/spark.out" | tail -n 1)"
    spark_printed="$(sed -n 's/^graph analytics run [^ ]* -> //p' "$work/spark.out" | tail -n 1)"
    [[ "$spark_run_id" =~ $RUN_ID_RE ]] || stage_fail 4 no-run-id "spark stage printed no well-formed run ID"
    spark_run="${out_root}run=${spark_run_id}/"
    STAGE_RUN_ID="$spark_run_id"
    # The job's own run directory must be the canonical prefix (ignoring a trailing slash and the
    # s3a/s3 scheme spelling), so the loaders read exactly what Spark wrote.
    printed_norm="${spark_printed%/}/"
    case "$printed_norm" in
      s3a://*) printed_norm="s3://${printed_norm#s3a://}" ;;
    esac
    [[ "$printed_norm" == "$spark_run" ]] ||
      stage_fail 4 run-dir-mismatch "spark run directory ${spark_printed} is not the canonical ${spark_run}"
    record "$spark_run_id" "$spark_run" "SUCCEEDED" ",\"jvm\":${JVM_JSON}"
    ;;

  *)
    die 2 "unknown stage: ${stage}"
    ;;
esac

step "${stage} done"
