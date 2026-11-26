#!/usr/bin/env python3
"""Derive tables and plots for one ScholarChain experiment run from its raw results only.

Owner: experiment-engineer. Standard library only (no matplotlib on the course machines): tables
are CSV and JSON, plots are self-contained SVG, and summary.md is a generated table, not prose.

Usage (run with -I so no module is loaded from the current or the script directory):

    python3 -I experiments/tools/derive.py experiments/<id>/raw/<run_id> [--out DIR]
                                           [--usd-per-instance-hour 0.24]
                                           [--usd-per-million-input-tokens 1.0]
                                           [--usd-per-million-output-tokens 5.0]

Default output: experiments/<id>/derived/<run_id>/. The tool never writes inside any
experiments/<id>/raw/ tree, of this or any other experiment: an --out that resolves (realpath,
so through symlinks and '..') inside one is refused before anything is written. It opens raw
files read-only, and first
checks every raw file listed in run-record.json (metricLocations.rawFiles) against its recorded
sha256: a missing or changed file stops the derivation. Outputs carry no wall-clock timestamps,
so a second run over the same raw directory is byte-identical (derived-manifest.json lists the
input and output checksums and this script's checksum).

Raw layout (scripts/run-experiment.sh, schema scholarchain-experiment-run-v1):
    run-record.json                 every kind; collectionErrors (Phase 15 work order 02) lists
                                    the soft reads that failed, each with its raw file
    execution.json, execution-history.json, emr-cluster.json, emr-steps.json,
    emr-instance-groups.json, emr-managed-scaling.json      pipeline kinds (A, B, C)
    emr-instances.json, hadoop-pipeline-report.json, spark-run-report.json,
    mapreduce-job-events.jsonl, job-counters.json           A, B (work order 02, G5)
    requests.csv, levels.json, request-body.json            query-load (D); runIds carry
                                    queryLoadQuestion, scaleInTailSeconds, observationEnd and
                                    (Phase 15 repair 01) requestOutcomes
    bedrock-quotas.json             query-load from Phase 15 repair 01: the applied Service Quotas
                                    of the synthesis model (also resourceLimits.bedrockQuotas)
    requests.csv formats            9 columns (Phase 13 to step 1c) or 11 columns (Phase 15
                                    repair 01: abstained, abstention_code appended). A 9-column
                                    file is still read; its answered and abstained values are
                                    missing (never 0) and it is labelled in summary.md
    job-counters.json               experiment-job-counters-v1; from Phase 15 repair 01 the hadoop
                                    part carries outputCounterPolicy and per-stage rejectedRecords
                                    and outputCounter (no OUTPUT_RECORDS counter exists)
    runIds (A, B)                   mapreduceJobHistoryFiles (files kept) and, from Phase 15
                                    repair 01, mapreduceJobHistoryFilesAttempted (files read)
    observations.jsonl, service-events.json                 failure-recovery (F)
    cloudwatch.json                 every kind (cloudwatch-export-v1), when the run got that far;
                                    with enable_neptune it also holds the "neptune ..." series
    emr-instance-groups.json        {"InstanceGroups": [...]} (the ListInstanceGroups response shape); from Phase 15
                                    work order 95 the runner copies it from emr-cluster.json Cluster.InstanceGroups
                                    and adds "Source": {"file", "field"}, an ordinary data key (v11: summary.json
                                    emr.instanceGroupsSource)
A soft read that failed leaves {"error": "..."} in its raw file. Such a file is never parsed as
data; it is listed under "Collection errors" in summary.md together with run-record.json
collectionErrors, so a gap is always visible. (v11) So is every listed raw file that is empty (0 bytes; a
.jsonl file excepted, whose empty form is a valid stream of no records) or that does not parse (any listed file,
.csv included, that is not UTF-8 text; a .json file that is not one JSON document; a .jsonl line that is not
JSON; a .csv line with a NUL byte): source "unreadable raw file", summary.json
collectionErrors.unreadableRawFiles. It is never parsed, and every value derived from it is missing (empty or
null), never 0; run c-p15-10k-05-r1 left such a 0-byte emr-instance-groups.json. (v11, review-report-32) The
same holds for an absent file and a failure placeholder: a count derived from execution-history.json,
emr-steps.json, requests.csv, observations.jsonl, service-events.json, the job-history stream, the Hadoop or
Spark report or cloudwatch.json is null when that file gives no data, and a table built only from it is not
written but listed in summary.json omittedOutputs (and derived-manifest.json, and summary.md "Omitted
outputs") with the reason, because an empty table would read as "none". Instance rows whose role is unknown
(no readable emr-instance-groups.json) carry empty role and added/removed cells, and emr_instance_events.csv
is omitted. A decode, CSV or I/O error that still reaches main is reported as "FAILED unexpected ..." (exit 4)
instead of a traceback.

Derived outputs per kind:
    all     metrics_long.csv, metrics_timeline.csv (one row per UTC timestamp, one column per
            series: the synchronized timeline), series_summary.csv (empty series kept, with 0
            datapoints), collection_errors.csv, summary.json, summary.md, derived-manifest.json;
            neptune.svg when the export has Neptune series. (v11) Any per-kind output below whose only raw
            source gives no data is not written; summary.json omittedOutputs names it with the reason. So are
            metrics_long.csv, metrics_timeline.csv and series_summary.csv without a usable export (neptune.svg
            is not listed: without the export it is unknown whether it would exist). Re-deriving into an existing
            directory removes a file there whose name this run lists in omittedOutputs (see derive())
    A, B    stages.csv, failures.csv, emr_steps.csv, emr_instance_groups.csv, capacity.csv,
            scale_events.csv, cost_estimate.json, capacity.svg, emr_instances.csv,
            emr_instance_events.csv, mapreduce_jobs.csv, hadoop_stage_counters.csv,
            spark_datasets.csv, er_scale_counters.csv (v8), mapreduce_job_index.csv (v12); summary.json
            mapreduceJobIndex and shuffle (v12), emr.capacityUsed (v12, A only), scaleInputs (A, B) and
            burstProjection (A only), and for A a BURST PRECONDITION line at the top of summary.md;
            (v9) an ER PREFLIGHT VERSION UNKNOWN line when a preflight line names an unknown version,
            and an ER PREFLIGHT LINE INCONSISTENT line when a line disagrees with its version; (v11) summary.json
            emr.instanceGroupsSource, and without a readable emr-instance-groups.json the requested-count cost
            fallback is not computable and the CORE/TASK instance counts are null (emr.instances.rolesUnknown)
    C    stages.csv, failures.csv, embed_sessions.csv, queue_timeline.csv, queue.svg; (v10) summary.json embedding
            embeddingModelSeries, embeddingModelInvocations, embeddingModelThrottles and embeddingModelCallsNote: the
            AWS/Bedrock series of the embedding model when the export has them (provider bedrock), otherwise empty
            and null with a note that a non-Bedrock provider (voyage) publishes no series, never 0
    A, B, C (v10) a PIPELINE EXECUTION <status> line at the top of summary.md when the measured pipeline execution
            did not end SUCCEEDED (for example C on a run that FAILED after its embedding stages)
    D       levels.csv, status_counts.csv, abstention_codes.csv, level_metrics.csv,
            requests_per_minute.csv, requests_per_target.csv, ecs_scale_events.csv,
            bedrock_per_minute.csv, latency_by_level.svg, throughput_by_level.svg,
            requests_timeline.svg, ecs_tasks.svg, scaling.svg; summary.md opens with a BEDROCK
            THROTTLED line when the synthesis model reported throttles, a BEDROCK QUOTAS line (the
            applied quotas, or why they are missing), a SYNTHESIS CALLS ABOVE THE DESIGN BOUND line
            when a 60 s synthesis Invocations Sum exceeded 8 (v7), an ABSTENTIONS line when any 2xx reply was
            an abstention, and a REQUESTS.CSV FORMAT line for a 9-column file
    F       service_timeline.csv, queue_samples.csv, recovery.csv, dlq_events.csv,
            dlq_cloudwatch.csv, service_events.csv, recovery.svg
    query-set (v13, e0-fused-retrieval) questions.csv, retrieval_at_k.csv, metrics_by_category.csv; summary.json
            querySetInputs (label binding), querySet (overall means with seeded bootstrap 95% intervals, Bedrock
            totals, definitions, notMeasured) and querySetQuestions; summary.md opens with a QUERY SET line. Raw files
            (runner of work order 117, scripts/lib/experiment.sh): responses.jsonl, explain.jsonl and evidence.jsonl
            (one object per line with questionId, httpStatus (null when skipped or no reply), curlExit, skipped,
            bodyKind and body; only complete replies are data: HTTP 200 AND curl exit 0 AND bodyKind json, the query's
            curl exit taken from requests.csv (agent-report-134); exit 28 is a timeout, 63 an oversized reply),
            requests.csv (query-load's 11 columns plus question_id: query latency of complete replies), a raw copy of
            questions.json, and runIds.querySet (passed through). summary.md opens with EXPLAIN INCOMPLETE or QUERY
            INCOMPLETE when fewer questions than were sent got a complete reply (the runner keeps such a run
            SUCCEEDED, review-report-38); scored
            against experiments/<id>/labels.json (--labels), whose questionsSha256 must equal the run's manifest
            parameter and the raw questions.json copy.
            v13 also: review-report-35 findings 1-5 (EMR capacity below the minimum worded separately, a managed-scaling
            file without limits is not a collection error, the shuffle statement when events were kept, the job index
            coverage note) and per-experiment synthesis design bounds (SYNTHESIS_FIRST_ATTEMPT_BOUNDS)

Definitions (stated so the numbers can be checked by hand):
    percentile      nearest rank: the value at rank ceil(p/100 * n) of the sorted sample
    error           a request whose HTTP status is not 2xx or whose curl exit code is not 0
                    (an audited abstention is 2xx, so it is not an error here)
    ok              a request that is not an error; answered = ok with abstained false; abstained
                    = ok with abstained true; outcome unknown = ok with no abstained value (every
                    ok request of a 9-column file, or a 2xx body without the boolean)
    abstention code requests.csv abstention_code as the runner wrote it (policy
                    abstention-from-summary-v1: taken from the answer summary text, UNKNOWN when no
                    pattern matched; best-effort, the audited code is in the queryId's explain record)
    throughput      requests of a level / (last end - first start) of that level, in 1/s; answered
                    and abstained throughput divide those counts by the same duration
    scale event     a change between consecutive CloudWatch datapoints of a capacity series;
                    up = scale-out, down = scale-in. The cluster's own termination is listed
                    separately (event type termination), never as a managed scale-in
    paired series   a sum or ratio of two CloudWatch series (SQS visible + in-flight, ALB requests
                    / running task level, EMR CoreNodesRunning + TaskNodesRunning) is computed only
                    at timestamps where BOTH series have a datapoint. The other timestamps are
                    skipped and counted in the summary (backlogTimestampsSkippedOneSeriesMissing,
                    perTargetPeriodsSkipped, costIntegralTimestampsSkippedOneSeriesMissing,
                    provisionedTimestampsSkippedOneSeriesMissing); a missing value is never 0. (v11) Without a
                    usable cloudwatch.json these counts (and pairedTimestamps, backlogPairedTimestamps,
                    perTargetPeriodsComputed) are null, with the reason, never 0
    drain time      first SQS datapoint with messages sent -> first later datapoint at which
                    visible + in-flight is 0, both present (CloudWatch resolution, the metric period)
    time to recover first sample with running < desired -> first later sample with running >=
                    desired and pending 0 (resolution pollSeconds)
    EMR cost        primary for the cluster lifetime plus the integral of CoreNodesRunning +
                    TaskNodesRunning (each paired datapoint, the period's CloudWatch Maximum,
                    held for its whole period and clipped to the lifetime). The covered seconds
                    and fraction of the lifetime are reported (integralCoveredSeconds,
                    integralCoverageFraction); integralOmitsPeriods is true when a timestamp was
                    skipped or the paired periods do not cover the whole lifetime (for example a
                    leading period before EMR publishes). Omitted periods make the result lower
                    only than the Maximum-per-period integral over the full lifetime, which itself
                    can overstate the real node-seconds, so it is not a bound on the real cost.
                    When no timestamp has both series, the requested CORE/TASK count at
                    collection x lifetime, labelled fallback (coverage fields null) at --usd-per-instance-hour (default USD 0.24: m5.xlarge EC2
                    USD 0.192 + EMR USD 0.048, infra/terraform/README.md toggle table; EBS not
                    included). An estimate, not a bill. When emr-instances.json is readable, a
                    second estimate sums every instance's CreationDateTime..EndDateTime.
    instance event  from emr-instances.json: a CORE or TASK instance whose ReadyDateTime is after
                    the cluster's ReadyDateTime is "added after cluster ready" (managed scale-out
                    or a replacement); one whose EndDateTime is more than 60 s before the
                    cluster's EndDateTime is "removed before termination" (scale-in or a failure;
                    its state-change code tells which)
    MapReduce job   from mapreduce-job-events.jsonl, de-duplicated by (job ID, event type): the
                    JOB_SUBMITTED submitTime and the JOB_FINISHED / JOB_FAILED / JOB_KILLED /
                    JOB_ERROR finishTime, and the JobCounter/TaskCounter totals of JOB_FINISHED
                    (each counter name summed over the groups, as sc_experiment_job_counters
                    does). The runner's job-counters.json totals are compared, never trusted
    job index       (v12, A and B) a separate, labelled source (jhist-file-name-index): every job-history file name
                    named in run-record.json collectionErrors (job-history entries, "job history <name>"), parsed with
                    Hadoop's job index format (FileNameIndexUtils / JobIndexInfo): ten '-'-separated fields jobId,
                    submitTime (ms), user, jobName, finishTime (ms), numMaps, numReduces, jobStatus, queueName,
                    jobStartTime (ms), then .jhist or .jhist.gz; each field percent-decoded (%2D is '-', '+' is a
                    space, as java.net.URLDecoder). numMaps and numReduces are the finished map and reduce counts
                    written at job finish. A name that does not match is listed in mapreduceJobIndex.parseSkipped with
                    the reason, never guessed. The name carries no counters, so shuffle bytes and the
                    JobCounter/TaskCounter totals of these jobs stay null with the reason, never 0
    capacity used   (v12, A only) the managed-scaling compute limits (emr-managed-scaling.json) next to the measured
                    maximum concurrent CORE + TASK instances of the instance timeline (emr-instances.json)
    task level     floor(value + 0.5) of a Container Insights task-count datapoint (Average over
                    the period, so a transition minute can be fractional); an ECS scale event is a
                    change of the task level between consecutive datapoints
    per-target rate ALB RequestCount of the query-api target group in a period divided by the
                    running task level at that timestamp; empty (never above target) when the
                    RunningTaskCount datapoint is missing or its level is 0; an approximation of the
                    request policy's metric FILL(RequestCountPerTarget, 0) (resourceLimits
                    serviceAutoscaling request_metric), which divides by the healthy targets; the
                    runner exports RequestCount, not RequestCountPerTarget
    Hadoop counters per stage of hadoop-pipeline-report.json, recomputed here from the
                    scholarchain.<stage>/<name> counters under policy hadoop-stage-output-counters-v1
                    (the runner's policy): input = INPUT_RECORDS or <dataset>.INPUT_RECORDS,
                    rejected = REJECTED or <dataset>.REJECTED, output = normalize <dataset>.ACCEPTED,
                    identifiers GROUPS, teams EMITTED_PAIR, blocking CANDIDATE_DRAFTS, candidates
                    <kind>.MATCH_CANDIDATES; missing (never 0) for another stage or when no counter
                    matched. job-counters.json hadoop stages are compared, never trusted
    scale-in delay  first scale-in datapoint after the first scale-out minus the end of the last
                    request (CloudWatch resolution, the metric period)
    Bedrock cost    InputTokenCount and OutputTokenCount sums of the synthesis model in the
                    metric window at the token prices given on the command line (default Claude
                    Haiku 4.5 list prices USD 1 and USD 5 per million, UNVERIFIED); empty unless
                    both token series have datapoints. The series are
                    per model ID for the whole account, so other callers in the window count too
    design bound    (v13) the experiment's first synthesis attempts per minute (SYNTHESIS_FIRST_ATTEMPT_BOUNDS:
                    d-query-load 8, d-query-scaling 10), compared with each 60 s Invocations Sum of the synthesis
                    model: maxInvocationsPerMinute and minutesAboveFirstAttemptBound (null when the series is empty
                    or not 60 s, or when the experiment has no registered bound)
    scale inputs    (v8, A and B) from hadoop-pipeline-report.json: normalize orcid.INPUT_SPLITS (ORCID map tasks),
                    orcid.INPUT_RECORDS, written.mentions; every blocking, candidates and identifiers counter;
                    the stats (largestBlock, largestExpandedBlock, largestIdGroup); candidates = sum of
                    <kind>.MATCH_CANDIDATES. oversize share = OVERSIZE_BLOCK_MEMBERS / MAP_OUTPUT_RECORDS of the one
                    succeeded scholarchain-blocking job. ER step duration from emr-steps.json (step
                    entity-resolution, COMPLETED). The ER preflight and resources lines are parsed from any string
                    of execution-history.json; when no string holds them they are "not collected". Export record
                    total = spark-run-report.json recordCount summed over the five datasets embed-enqueue opens
                    (equal to its exportRecordsDeclared). embeddingSelection.* and loader storeCalls are not in any
                    raw file and are listed as not collected
    preflight line  (v9) "memory preflight <version>: candidates=... verdict=..." keyed by its version token:
                    er-memory-preflight-v1 (2400 B per candidate, 6000 B per mention, headroom 1.5) and
                    er-memory-preflight-v2 (3250, 7800, 1.5; Phase 15 work order 28). The line's liveFloor and
                    recommendedXmx are recomputed with ITS version's coefficients and compared at the 2 decimals the
                    line prints (consistentWithVersionCoefficients). A line with any other version token is refused:
                    its numbers are not interpreted, it is listed (erPreflightUnknownVersions), summary.md flags it,
                    and A's burst projection is refused, because the ER code is then newer than this mirror
    burst projection (v8, A only; option (a)) the 10K counters x 5 through a mirror of the CURRENT preflight
                    version (v9: er-memory-preflight-v2, the version the next run's ER applies, whatever version the
                    run's own line names, and independent of the heap the 10K run used, 6 GiB on p15-10k-07):
                    floor = candidates x 3250 + mentions x 7800 bytes, recommended =
                    ceil(floor x 1.5), verdict at the 50K heap of 12 GiB: OK when 12 GiB >= recommended, LOW_HEADROOM when
                    >= floor, else INSUFFICIENT), plus a quadratic sensitivity (candidates x 25); export total x 5
                    against 2,500,000; allConditionsMet = linear verdict OK and the export fits (null when an input
                    is missing or the projection is refused)
"""

from __future__ import annotations

import argparse
import csv
import hashlib
import io
import json
import math
import os
import random
import re
import sys
from datetime import datetime, timezone
from decimal import ROUND_HALF_UP, Decimal

GENERATOR_VERSION = "scholarchain-experiment-derive-v13"
RUN_SCHEMA = "scholarchain-experiment-run-v1"
CW_SCHEMA = "cloudwatch-export-v1"
DEFAULT_USD_PER_INSTANCE_HOUR = 0.24
# Claude Haiku 4.5 on Bedrock, USD per million tokens (list price, UNVERIFIED for this account).
DEFAULT_USD_PER_M_INPUT = 1.0
DEFAULT_USD_PER_M_OUTPUT = 5.0
# Experiment D design bounds (experiments/README.md "Experiment D under the Haiku quota", step 1f, and
# "d-query-scaling (work order 112, current)"): the most FIRST synthesis attempts per minute each D manifest was
# designed for; retries of rejected or fast-failing attempts can add more. derive compares the per-minute AWS/Bedrock
# Invocations of the synthesis model with the bound of the run's experiment. v13 (decision-20 item 4): the bound is
# per experiment. d-query-load allows 8; d-query-scaling (1 client, work order 112) allows 10, the quota itself, so
# its r1 maximum of 10 is not above its design. An experiment without an entry has no design bound: the comparison is
# null with the reason, never 0. Design values of the manifests, not environment values: the applied quota itself is
# read by the runner (bedrock-quotas.json).
SYNTHESIS_FIRST_ATTEMPT_BOUNDS = {"d-query-load": 8, "d-query-scaling": 10}
# Option (a) go/no-go for experiment B (decision-07, decision-08, agent-report-22 Q4, agent-report-24), derive v8. Design
# values of the A and B manifests, not environment values.
BURST_INPUT_FACTOR = 5  # 50K / 10K DBLP works
GIB = 1024 ** 3
# The ER memory preflight versions derive can interpret (derive v9), keyed by the version token of the line. Each entry
# MIRRORS modules/entity-resolution .../pipeline/MemoryPreflight.scala at that version: (LiveBytesPerCandidate,
# LiveBytesPerMention, GcHeadroom). v1: Phase 15 work order 14 (synthetic calibration); v2: Phase 15 work order 28
# (agent-report-59, calibrated on the real 10K run p15-10k-02). A line with any other token is refused, never guessed.
# A new preflight version needs a new entry here, a new ER_PREFLIGHT_CURRENT and a new derive version.
ER_PREFLIGHT_COEFFICIENTS = {
    "er-memory-preflight-v1": (2400, 6000, 1.5),
    "er-memory-preflight-v2": (3250, 7800, 1.5),
}
ER_PREFLIGHT_CURRENT = "er-memory-preflight-v2"  # MemoryPreflight.Version; the burst projection uses it
ER_LIVE_BYTES_PER_CANDIDATE, ER_LIVE_BYTES_PER_MENTION, ER_GC_HEADROOM = ER_PREFLIGHT_COEFFICIENTS[ER_PREFLIGHT_CURRENT]
ER_BURST_HEAP_BYTES = 12 * GIB  # decision-08: "fits a heap of about 12 GiB" on the m5.xlarge primary
BURST_EXPORT_MAX_RECORDS = 2_500_000  # agent-report-24: embed-enqueue --max-export-records for the 50K run
EXPORT_DATASETS = ("coauthor-edges", "graph-edges", "graph-nodes", "researcher-metrics", "semantic-summaries")
ER_STEP_NAME = "entity-resolution"  # EMR step name (infra/terraform/workflow.tf)
BLOCKING_JOB_NAME = "scholarchain-blocking"  # MapReduce job name (modules/hadoop BlockingJob.configure)
# v9: the version token is read first (any token followed by ": candidates="), then the body. The decimal separator may
# be "," as well as ".", because the line is printed with the JVM's default locale (the stage script accepts both).
ER_PREFLIGHT_TOKEN_RE = re.compile(r"memory preflight ([A-Za-z0-9._-]{1,64}): (?=candidates=)")
ER_PREFLIGHT_BODY_RE = re.compile(
    r"candidates=(\d+) mentions=(\d+) liveFloor=(\d+(?:[.,]\d+)?) GiB "
    r"recommendedXmx=(\d+(?:[.,]\d+)?) GiB maxHeap=(\d+(?:[.,]\d+)?) GiB verdict=(OK|LOW_HEADROOM|INSUFFICIENT)")
ER_RESOURCES_RE = re.compile(
    r"entity-resolution: resources candidates=(\d+) mentions=(\d+) readMs=(\d+) resolveMs=(\d+) writeMs=(\d+) "
    r"maxHeapBytes=(\d+)")
# Seconds of tolerance before the cluster's end for "removed before termination".
INSTANCE_END_TOLERANCE_S = 60
PIPELINE_KINDS = ("pipeline-baseline", "pipeline-burst", "embedding-backlog")
# requests.csv headers (scripts/lib/experiment.sh SC_EXPERIMENT_REQUESTS_CSV_HEADER).
REQUESTS_V1_COLUMNS = ["level", "client", "seq", "start_epoch_ms", "end_epoch_ms", "latency_ms", "http_status",
                       "curl_exit", "query_id_or_error"]
REQUESTS_V2_COLUMNS = REQUESTS_V1_COLUMNS + ["abstained", "abstention_code"]
ABSTENTION_CODE_RE = re.compile(r"[A-Z_]{1,64}")
# Hadoop stage counter policy of sc_experiment_job_counters (scripts/lib/experiment.sh), recomputed
# here from hadoop-pipeline-report.json. The patterns are the runner's, anchors included, so the
# recorded outputCounter can be compared as text. Counter keys are "<group>/<name>"; the group
# prefix is removed before matching, as the runner does.
HADOOP_OUTPUT_COUNTER_POLICY = "hadoop-stage-output-counters-v1"
HADOOP_OUTPUT_COUNTERS = {
    "normalize": "^[A-Za-z0-9_-]+[.]ACCEPTED$",
    "identifiers": "^GROUPS$",
    "teams": "^EMITTED_PAIR$",
    "blocking": "^CANDIDATE_DRAFTS$",
    "candidates": "^[A-Za-z0-9_-]+[.]MATCH_CANDIDATES$",
}
HADOOP_INPUT_COUNTER = "^([A-Za-z0-9_-]+[.])?INPUT_RECORDS$"
HADOOP_REJECTED_COUNTER = "^([A-Za-z0-9_-]+[.])?REJECTED$"
FAILED_TASK_EVENTS = (
    "TaskFailed",
    "TaskTimedOut",
    "TaskStartFailed",
    "TaskSubmitFailed",
    "ExecutionFailed",
    "ExecutionTimedOut",
    "ExecutionAborted",
)


class DeriveError(Exception):
    """A refusal: the raw directory is unusable or the output location is not allowed."""


# ---------------------------------------------------------------------------------------------
# Small helpers
# ---------------------------------------------------------------------------------------------
def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 16), b""):
            h.update(chunk)
    return h.hexdigest()


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def parse_time(v):
    """Epoch seconds (float) from an ISO 8601 string (Z or offset) or an epoch number."""
    if v is None or v == "":
        return None
    if isinstance(v, bool):
        raise DeriveError(f"not a timestamp: {v!r}")
    if isinstance(v, (int, float)):
        return float(v)
    s = str(v).strip()
    if re.fullmatch(r"\d+(\.\d+)?", s):
        return float(s)
    if s.endswith("Z"):
        s = s[:-1] + "+00:00"
    try:
        dt = datetime.fromisoformat(s)
    except ValueError as e:
        raise DeriveError(f"not a timestamp: {v!r}") from e
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=timezone.utc)
    return dt.timestamp()


def iso(t) -> str:
    """UTC ISO 8601 with Z; milliseconds only when non-zero."""
    if t is None:
        return ""
    ms = int(round(t * 1000))
    sec, rem = divmod(ms, 1000)
    base = datetime.fromtimestamp(sec, tz=timezone.utc).strftime("%Y-%m-%dT%H:%M:%S")
    return base + (f".{rem:03d}" if rem else "") + "Z"


def num(x) -> str:
    """Deterministic number text: integers plain, others with at most 6 decimals."""
    if x is None:
        return ""
    if isinstance(x, bool):
        return "true" if x else "false"
    if isinstance(x, int):
        return str(x)
    if isinstance(x, float):
        if math.isnan(x) or math.isinf(x):
            return ""
        if x == int(x) and abs(x) < 1e15:
            return str(int(x))
        return f"{x:.6f}".rstrip("0").rstrip(".")
    return str(x)


def rnd(x, digits=3):
    if x is None:
        return None
    if isinstance(x, float) and x == int(x) and abs(x) < 1e15:
        return int(x)
    return round(x, digits)


def percentile(values, p):
    """Nearest-rank percentile; None for an empty sample."""
    vs = sorted(values)
    if not vs:
        return None
    k = max(1, math.ceil(p / 100.0 * len(vs)))
    return vs[min(k, len(vs)) - 1]


def to_float(v):
    if v is None or v == "":
        return None
    try:
        return float(v)
    except (TypeError, ValueError):
        return None


class Outputs:
    """Collects output files in memory; written only after every check passed."""

    def __init__(self):
        self.files: dict[str, bytes] = {}
        # v11 (review-report-32): outputs not written because their raw source is unavailable, {name: reason}. An
        # empty table would read as "none" (no stages, no workers, no requests); a missing file with a reason does not.
        self.omitted: dict[str, str] = {}

    def omit(self, name: str, reason: str):
        if name in self.files:
            raise AssertionError(f"output {name} both written and omitted")
        self.omitted[name] = reason

    def text(self, name: str, content: str):
        if name in self.omitted:
            raise AssertionError(f"output {name} both written and omitted")
        self.files[name] = content.encode("utf-8")

    def json(self, name: str, obj):
        self.text(name, json.dumps(obj, indent=2, sort_keys=True, ensure_ascii=False) + "\n")

    def csv(self, name: str, header, rows):
        buf = io.StringIO()
        w = csv.writer(buf, lineterminator="\n")
        w.writerow(header)
        for r in rows:
            w.writerow([num(c) if not isinstance(c, str) else c for c in r])
        self.text(name, buf.getvalue())


# ---------------------------------------------------------------------------------------------
# Raw directory: location, run record, integrity
# ---------------------------------------------------------------------------------------------
def locate(raw_dir: str):
    """(repo root, experiment id, run id) of experiments/<id>/raw/<run_id>."""
    raw_dir = os.path.realpath(raw_dir)
    run_id = os.path.basename(raw_dir)
    raw_root = os.path.dirname(raw_dir)
    exp_dir = os.path.dirname(raw_root)
    exp_id = os.path.basename(exp_dir)
    experiments = os.path.dirname(exp_dir)
    if os.path.basename(raw_root) != "raw" or os.path.basename(experiments) != "experiments":
        raise DeriveError(f"not an experiments/<id>/raw/<run_id> directory: {raw_dir}")
    return os.path.dirname(experiments), exp_id, run_id


def raw_tree_of(path: str):
    """The experiments/<id>/raw prefix of a resolved path, or None. Any experiment, any checkout: a path
    whose components contain experiments/<x>/raw is inside an immutable raw tree (Phase 15 repair 02, M2)."""
    parts = path.split(os.sep)
    for i in range(len(parts) - 2):
        if parts[i] == "experiments" and parts[i + 1] and parts[i + 2] == "raw":
            return os.sep.join(parts[:i + 3]) or os.sep
    return None


def check_out_dir(raw_dir: str, out_dir: str):
    """Refuse an output directory that resolves (realpath: symlinks, '..') inside ANY experiments/<id>/raw
    tree, not only the derived run's own experiment."""
    locate(raw_dir)  # a malformed input directory is refused first
    out = os.path.realpath(out_dir)
    tree = raw_tree_of(out)
    if tree is not None:
        raise DeriveError(f"refused: the output directory {out} is inside the immutable raw tree {tree}")


def load_json(path: str):
    try:
        with open(path, "r", encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError) as e:
        raise DeriveError(f"unreadable JSON {path}: {e}") from e


def load_run(raw_dir: str):
    """The run record and the verified raw files {basename-relative path: absolute path}."""
    repo, exp_id, run_id = locate(raw_dir)
    rec_path = os.path.join(raw_dir, "run-record.json")
    if not os.path.isfile(rec_path):
        raise DeriveError(f"run-record.json missing in {raw_dir}")
    rec = load_json(rec_path)
    if rec.get("schemaVersion") != RUN_SCHEMA:
        raise DeriveError(f"run-record.json schemaVersion is not {RUN_SCHEMA}")
    if rec.get("experimentId") != exp_id or rec.get("runId") != run_id:
        raise DeriveError("run-record.json experimentId/runId differ from the directory names")
    prefix = f"experiments/{exp_id}/raw/{run_id}/"
    listed = {}
    for entry in (rec.get("metricLocations") or {}).get("rawFiles") or []:
        p = entry.get("path", "")
        if not p.startswith(prefix):
            raise DeriveError(f"raw file outside this run directory in run-record.json: {p}")
        rel = p[len(prefix):]
        if not rel or ".." in rel.split("/"):
            raise DeriveError(f"bad raw file path in run-record.json: {p}")
        absolute = os.path.join(raw_dir, *rel.split("/"))
        if not os.path.isfile(absolute):
            raise DeriveError(f"raw file listed in run-record.json is missing: {p}")
        actual = sha256_file(absolute)
        if actual != entry.get("sha256"):
            raise DeriveError(f"raw file changed since the run (sha256 mismatch): {p}")
        listed[rel] = {"abs": absolute, "path": p, "sha256": actual}
    unlisted = []
    for dirpath, _dirs, names in os.walk(raw_dir):
        for n in names:
            rel = os.path.relpath(os.path.join(dirpath, n), raw_dir).replace(os.sep, "/")
            if rel != "run-record.json" and rel not in listed:
                unlisted.append(rel)
    return rec, listed, sorted(unlisted), sha256_file(rec_path), repo


def is_error_doc(doc) -> bool:
    """A soft read's failure placeholder: a JSON object whose only key is "error"."""
    return isinstance(doc, dict) and set(doc) == {"error"}


def raw_file_problem(path: str, rel: str):
    """(v11) Why a listed raw file cannot be read as data, or None. Every listed raw file is text written by the runner
    (.json, .jsonl, .csv) and must decode as UTF-8. A .json file must be non-empty and parse as one JSON document; a
    .jsonl file must have a JSON value on every non-blank line (0 bytes is a valid empty record stream: the runner
    creates mapreduce-job-events.jsonl and observations.jsonl empty and appends records); any other file (for example
    requests.csv, which always starts with its header) must be non-empty and contain no NUL byte (Python's csv module
    refuses one). Shape and schema checks stay with the kind's reader. Agent-report-115: run c-p15-10k-05-r1 left a
    0-byte emr-instance-groups.json; review-report-32 finding 6: a non-UTF-8 requests.csv raised a traceback."""
    try:
        size = os.path.getsize(path)
    except OSError as e:
        return f"unreadable: {e.strerror or e}"
    if size == 0 and not rel.endswith(".jsonl"):
        return "empty file (0 bytes); not parsed"
    try:
        with open(path, "r", encoding="utf-8", newline="") as f:
            if rel.endswith(".json"):
                json.load(f)
            elif rel.endswith(".jsonl"):
                for n, line in enumerate(f, 1):
                    if line.strip():
                        try:
                            json.loads(line)
                        except ValueError as e:
                            return f"not valid JSON Lines: line {n}: {e}"[:300]
            else:
                for n, line in enumerate(f, 1):
                    if "\0" in line:
                        return f"not valid text: line {n} contains a NUL byte"
    except UnicodeDecodeError as e:
        return f"not valid UTF-8 text: {e}"[:300]
    except ValueError as e:  # json.JSONDecodeError
        return f"not valid JSON: {e}"[:300]
    except OSError as e:
        return f"unreadable: {e.strerror or e}"
    return None


def raw_problem(files, name):
    """The problem of a listed raw file (raw_file_problem, computed once), or None; None when it is not listed."""
    f = files.get(name)
    if f is None:
        return None
    if "problem" not in f:
        f["problem"] = raw_file_problem(f["abs"], name)
    return f["problem"]


def raw_json(files, name):
    """The parsed JSON raw file as written (a failure placeholder included), or None when it is absent, empty or not
    valid JSON. An unreadable file is listed under "Collection errors", and values derived from it stay empty (v11)."""
    if name not in files or raw_problem(files, name):
        return None
    return load_json(files[name]["abs"])


def load_data(files, name):
    """The parsed JSON raw file, or None when it is absent, unreadable (v11) or a failure placeholder."""
    doc = raw_json(files, name)
    return None if doc is None or is_error_doc(doc) else doc


def unavailable(files, name) -> str:
    """Why a raw file gives no data: unreadable, a failure placeholder, or not collected."""
    if name not in files:
        return f"{name} not collected"
    if raw_problem(files, name):
        return f"{name} is unreadable ({raw_problem(files, name)}); see Collection errors"
    return f"{name} holds a collection error"


def collection_issues(rec, files):
    """run-record.json collectionErrors, every raw JSON file that holds a failure placeholder, and (v11) every listed
    raw file that is empty or does not parse (raw_file_problem)."""
    recorded = rec.get("collectionErrors") if "collectionErrors" in rec else None
    if recorded is not None and not isinstance(recorded, list):
        raise DeriveError("run-record.json collectionErrors is not a list")
    error_files, unreadable = [], []
    for rel, _f in sorted(files.items()):
        problem = raw_problem(files, rel)
        if problem:
            unreadable.append({"file": rel, "error": problem})
            continue
        if not rel.endswith(".json"):
            continue
        doc = load_json(files[rel]["abs"])
        if is_error_doc(doc):
            error_files.append({"file": rel, "error": str(doc["error"])[:300]})
    rows, seen = [], set()
    for e in recorded or []:
        e = e if isinstance(e, dict) else {"file": "", "error": str(e)}
        key = (str(e.get("file", "")), str(e.get("error", "")))
        seen.add(key)
        rows.append(["run-record.json collectionErrors", key[0], key[1][:300]])
    for e in error_files:
        if (e["file"], e["error"]) not in seen:
            rows.append(["raw file placeholder", e["file"], e["error"]])
    for e in unreadable:
        rows.append(["unreadable raw file", e["file"], e["error"]])
    recorded_files = {str(e.get("file", "")) for e in recorded or [] if isinstance(e, dict)}
    return {
        "recordedByRunner": recorded is not None,
        "count": len(rows),
        "entries": [{"source": s, "file": fl, "error": er} for s, fl, er in rows],
        "placeholderFilesNotInRunRecord": sorted(e["file"] for e in error_files if e["file"] not in recorded_files)
        if recorded is not None else [],
        "unreadableRawFiles": [e["file"] for e in unreadable],
    }


# ---------------------------------------------------------------------------------------------
# CloudWatch export
# ---------------------------------------------------------------------------------------------
def load_cloudwatch(files):
    """The CloudWatch export, or None when it is absent, unreadable or (v11) a failure placeholder (unavailable says
    which); a placeholder is listed under "Collection errors" instead of refusing the derivation."""
    doc = load_data(files, "cloudwatch.json")
    if doc is None:
        return None
    if not isinstance(doc, dict):
        raise DeriveError("cloudwatch.json is not a JSON object")
    if doc.get("schemaVersion") != CW_SCHEMA:
        raise DeriveError(f"cloudwatch.json schemaVersion is not {CW_SCHEMA}")
    queries = {q.get("Id"): q for q in doc.get("queries") or []}
    series = []
    for r in doc.get("results") or []:
        q = queries.get(r.get("Id"), {})
        ms = q.get("MetricStat") or {}
        metric = ms.get("Metric") or {}
        pts = sorted(
            (parse_time(t), float(v)) for t, v in zip(r.get("Timestamps") or [], r.get("Values") or [])
        )
        series.append({
            "id": r.get("Id"),
            "label": r.get("Label") or q.get("Label") or r.get("Id"),
            "namespace": metric.get("Namespace", ""),
            "metric": metric.get("MetricName", ""),
            "stat": ms.get("Stat", ""),
            "period": ms.get("Period"),
            "status": r.get("StatusCode", ""),
            "points": pts,
        })
    # Queries with no result entry are kept as empty series too.
    seen = {s["id"] for s in series}
    for qid, q in queries.items():
        if qid not in seen:
            ms = q.get("MetricStat") or {}
            metric = ms.get("Metric") or {}
            series.append({"id": qid, "label": q.get("Label") or qid, "namespace": metric.get("Namespace", ""),
                           "metric": metric.get("MetricName", ""), "stat": ms.get("Stat", ""),
                           "period": ms.get("Period"), "status": "NoResult", "points": []})
    series.sort(key=lambda s: s["label"])
    window = doc.get("window") or {}
    return {"series": series, "window": window, "messages": doc.get("messages") or []}


def cw_by_label(cw):
    return {s["label"]: s for s in (cw or {}).get("series", [])}


CLOUDWATCH_TABLES = ("metrics_long.csv", "series_summary.csv", "metrics_timeline.csv")


def emit_cloudwatch(out: Outputs, cw, why=None):
    """The kind-independent CloudWatch tables. (v11, review-report-33 finding 3) Without a usable export they are not
    written and are listed in omittedOutputs with why, like every other CloudWatch-only output."""
    if cw is None:
        for name in CLOUDWATCH_TABLES:
            out.omit(name, why or "cloudwatch.json gives no data")
        return {"present": False, "unavailable": why}
    long_rows, summary_rows = [], []
    stamps = set()
    for s in cw["series"]:
        vals = [v for _, v in s["points"]]
        for t, v in s["points"]:
            long_rows.append([s["label"], s["namespace"], s["metric"], s["stat"], iso(t), v])
            stamps.add(t)
        summary_rows.append([
            s["label"], s["namespace"], s["metric"], s["stat"], s["period"], s["status"], len(vals),
            min(vals) if vals else None, max(vals) if vals else None,
            (sum(vals) / len(vals)) if vals else None, sum(vals) if vals else None,
            iso(s["points"][0][0]) if vals else "", iso(s["points"][-1][0]) if vals else "",
        ])
    long_rows.sort(key=lambda r: (r[4], r[0]))
    out.csv("metrics_long.csv", ["label", "namespace", "metric", "stat", "timestamp_utc", "value"], long_rows)
    out.csv("series_summary.csv", ["label", "namespace", "metric", "stat", "period_s", "status", "datapoints",
                                   "min", "max", "mean", "sum", "first_utc", "last_utc"], summary_rows)
    labels = [s["label"] for s in cw["series"]]
    lookup = {s["label"]: dict(s["points"]) for s in cw["series"]}
    rows = [[iso(t)] + [lookup[lab].get(t) for lab in labels] for t in sorted(stamps)]
    out.csv("metrics_timeline.csv", ["timestamp_utc"] + labels, rows)
    empty = sorted(s["label"] for s in cw["series"] if not s["points"])
    incomplete = sorted(f"{s['label']} ({s['status'] or 'no status'})" for s in cw["series"] if s["status"] != "Complete")
    return {"present": True, "series": len(labels), "emptySeries": len(empty), "emptySeriesLabels": empty,
            "incompleteSeries": incomplete, "window": cw["window"], "messages": cw["messages"]}


def series_stats(points):
    vals = [v for _, v in points]
    return {"datapoints": len(vals), "max": max(vals) if vals else None,
            "mean": rnd(sum(vals) / len(vals), 4) if vals else None, "sum": rnd(sum(vals), 4) if vals else None}


def derive_neptune(out: Outputs, cw, intervals, summary):
    """Summary and plot of the AWS/Neptune series (present only with enable_neptune)."""
    nep = [s for s in (cw or {}).get("series", []) if s["label"].startswith("neptune ")]
    if not nep:
        return
    per = {s["label"][len("neptune "):]: series_stats(s["points"]) for s in nep}
    # intervals is None for a pipeline kind without a readable execution history (v11): the state windows are unknown.
    windows = None if intervals is None else []
    for r in intervals or []:
        if "neptune" in r["state"].lower() and r["entered"] is not None:
            end = r["exited"]
            stats = {}
            for s in nep:
                period = s.get("period") or 60
                a0 = math.floor(r["entered"] / period) * period
                vals = [v for t, v in s["points"] if a0 <= t and (end is None or t <= end)]
                stats[s["label"][len("neptune "):]] = max(vals) if vals else None
            windows.append({"state": r["state"], "enteredUtc": iso(r["entered"]), "exitedUtc": iso(end),
                            "maxInsideState": stats})
    summary["neptune"] = {
        "series": per,
        "stateWindows": windows,
        **({"stateWindowsUnavailable": (summary.get("execution") or {}).get("historyUnavailable")}
           if windows is None else {}),
        "notMeasured": "per-query latency: AWS/Neptune publishes request rates, queue depth, errors, CPU, memory "
                       "and cache hit ratio, not query latency",
    }
    wanted = ("TotalRequestsPerSec", "OpenCypherRequestsPerSec", "TotalClientErrorsPerSec", "TotalServerErrorsPerSec",
              "MainRequestQueuePendingRequests", "CPUUtilization")
    by = {s["label"][len("neptune "):]: s for s in nep}
    out.text("neptune.svg", svg_chart("Neptune cluster (CloudWatch AWS/Neptune, Average)", "time", "per second ; count ; percent",
                                      [(m, by[m]["points"]) for m in wanted if m in by], step=True, markers=True))


# ---------------------------------------------------------------------------------------------
# SVG line charts
# ---------------------------------------------------------------------------------------------
PALETTE = ["#1f77b4", "#d62728", "#2ca02c", "#ff7f0e", "#9467bd", "#8c564b", "#e377c2", "#17becf"]


def _esc(s: str) -> str:
    return str(s).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace('"', "&quot;")


def _ticks(lo, hi, n=5):
    if hi == lo:
        return [lo]
    return [lo + (hi - lo) * i / (n - 1) for i in range(n)]


def svg_chart(title, x_label, y_label, series, x_time=True, step=False, markers=False):
    """series: [(name, [(x, y), ...])]. Deterministic SVG text."""
    w, h, ml, mr, mt, mb = 960, 440, 70, 230, 40, 60
    pts = [(x, y) for _, s in series for x, y in s if x is not None and y is not None]
    out = [f'<svg xmlns="http://www.w3.org/2000/svg" width="{w}" height="{h}" viewBox="0 0 {w} {h}" '
           'font-family="sans-serif" font-size="12">',
           f'<rect width="{w}" height="{h}" fill="white"/>',
           f'<text x="{ml}" y="22" font-size="15">{_esc(title)}</text>']
    if not pts:
        out.append(f'<text x="{ml}" y="{h // 2}">no datapoints in the raw results</text></svg>')
        return "\n".join(out) + "\n"
    x0, x1 = min(p[0] for p in pts), max(p[0] for p in pts)
    y0, y1 = min(0.0, min(p[1] for p in pts)), max(p[1] for p in pts)
    if x1 == x0:
        x0, x1 = x0 - 1, x1 + 1
    if y1 == y0:
        y1 = y0 + 1
    y1 = y1 * 1.05 if y1 > 0 else y1 + 1
    pw, ph = w - ml - mr, h - mt - mb

    def sx(x):
        return ml + (x - x0) / (x1 - x0) * pw

    def sy(y):
        return mt + ph - (y - y0) / (y1 - y0) * ph

    out.append(f'<rect x="{ml}" y="{mt}" width="{pw}" height="{ph}" fill="none" stroke="#444"/>')
    for t in _ticks(y0, y1):
        out.append(f'<line x1="{ml}" y1="{sy(t):.1f}" x2="{ml + pw}" y2="{sy(t):.1f}" stroke="#ddd"/>')
        out.append(f'<text x="{ml - 6}" y="{sy(t) + 4:.1f}" text-anchor="end">{_esc(num(rnd(t, 2)))}</text>')
    for t in _ticks(x0, x1):
        lab = datetime.fromtimestamp(t, tz=timezone.utc).strftime("%H:%M:%S") if x_time else num(rnd(t, 2))
        out.append(f'<text x="{sx(t):.1f}" y="{mt + ph + 18}" text-anchor="middle">{_esc(lab)}</text>')
    xl = x_label + (" (UTC, " + datetime.fromtimestamp(x0, tz=timezone.utc).strftime("%Y-%m-%d") + ")" if x_time else "")
    out.append(f'<text x="{ml + pw / 2:.1f}" y="{h - 15}" text-anchor="middle">{_esc(xl)}</text>')
    out.append(f'<text x="16" y="{mt + ph / 2:.1f}" transform="rotate(-90 16 {mt + ph / 2:.1f})" '
               f'text-anchor="middle">{_esc(y_label)}</text>')
    for i, (name, s) in enumerate(series):
        color = PALETTE[i % len(PALETTE)]
        sp = sorted((x, y) for x, y in s if x is not None and y is not None)
        if sp:
            coords = []
            for j, (x, y) in enumerate(sp):
                if step and j > 0:
                    coords.append(f"{sx(x):.1f},{sy(sp[j - 1][1]):.1f}")
                coords.append(f"{sx(x):.1f},{sy(y):.1f}")
            out.append(f'<polyline fill="none" stroke="{color}" stroke-width="2" points="{" ".join(coords)}"/>')
            if markers or len(sp) == 1:
                for x, y in sp:
                    out.append(f'<circle cx="{sx(x):.1f}" cy="{sy(y):.1f}" r="3" fill="{color}"/>')
        ly = mt + 14 + i * 18
        out.append(f'<rect x="{ml + pw + 12}" y="{ly - 9}" width="12" height="12" fill="{color}"/>')
        out.append(f'<text x="{ml + pw + 30}" y="{ly + 1}">{_esc(name[:32])}{"" if sp else " (no data)"}</text>')
    out.append("</svg>")
    return "\n".join(out) + "\n"


# ---------------------------------------------------------------------------------------------
# Step Functions execution history (pipeline kinds)
# ---------------------------------------------------------------------------------------------
def history_events(files):
    """The execution history events in time order, or None when execution-history.json gives no data (absent,
    unreadable, a failure placeholder, or no events list): v11 (review-report-32 finding 1), so that every count
    derived from it is missing, never 0. An events list that is present and empty is a measured empty history."""
    doc = load_data(files, "execution-history.json")
    events = doc.get("events") if isinstance(doc, dict) else doc
    if not isinstance(events, list) or not all(isinstance(e, dict) for e in events):
        return None
    return sorted(events, key=lambda e: (parse_time(e.get("timestamp")) or 0, e.get("id", 0)))


def history_unavailable(files) -> str:
    """Why history_events gave no events."""
    if load_data(files, "execution-history.json") is not None:
        return "execution-history.json has no list of event objects (events); not interpreted"
    return unavailable(files, "execution-history.json")


def state_intervals(events):
    """[(seq, state, entered, exited, attempts)] pairing each StateEntered with its StateExited."""
    open_states: dict[str, list] = {}
    rows = []
    current = None
    for e in events:
        typ = e.get("type", "")
        t = parse_time(e.get("timestamp"))
        if typ.endswith("StateEntered"):
            name = (e.get("stateEnteredEventDetails") or {}).get("name", "")
            row = {"state": name, "type": typ[: -len("StateEntered")], "entered": t, "exited": None, "attempts": 0}
            rows.append(row)
            open_states.setdefault(name, []).append(row)
            current = row
        elif typ.endswith("StateExited"):
            name = (e.get("stateExitedEventDetails") or {}).get("name", "")
            stack = open_states.get(name) or []
            if stack:
                stack.pop(0)["exited"] = t
        elif typ == "TaskScheduled" and current is not None:
            current["attempts"] += 1
    return rows


def failure_rows(events):
    rows = []
    for e in events:
        typ = e.get("type", "")
        if typ in FAILED_TASK_EVENTS:
            det = {}
            for k, v in e.items():
                if k.endswith("EventDetails") and isinstance(v, dict):
                    det = v
            cause = str(det.get("cause", ""))
            rows.append([iso(parse_time(e.get("timestamp"))), typ, str(det.get("error", "")),
                         cause[:300] + ("..." if len(cause) > 300 else "")])
    return rows


def emit_stages(out: Outputs, events):
    rows = state_intervals(events)
    out.csv("stages.csv", ["seq", "state", "state_type", "entered_utc", "exited_utc", "duration_s", "task_attempts"],
            [[i + 1, r["state"], r["type"], iso(r["entered"]), iso(r["exited"]),
              rnd(r["exited"] - r["entered"]) if r["exited"] is not None and r["entered"] is not None else None,
              r["attempts"]] for i, r in enumerate(rows)])
    fails = failure_rows(events)
    out.csv("failures.csv", ["timestamp_utc", "event_type", "error", "cause_truncated"], fails)
    return rows, fails


def execution_summary(files):
    ex = load_data(files, "execution.json")
    if not isinstance(ex, dict):
        return {"status": None, "executionUnavailable": unavailable(files, "execution.json") if ex is None
                else "execution.json is not a JSON object; not interpreted"}
    start, stop = parse_time(ex.get("startDate")), parse_time(ex.get("stopDate"))
    return {"name": ex.get("name"), "status": ex.get("status"), "startUtc": iso(start), "stopUtc": iso(stop),
            "durationS": rnd(stop - start) if start is not None and stop is not None else None}


# ---------------------------------------------------------------------------------------------
# Kinds A and B: EMR
# ---------------------------------------------------------------------------------------------
CAPACITY_METRICS = ["TotalNodesRequested", "TotalNodesRunning", "CoreNodesRunning", "CoreNodesPending",
                    "TaskNodesRunning", "TaskNodesPending", "TotalUnitsRequested", "TotalUnitsRunning",
                    "ContainerAllocated", "ContainerPending", "YARNMemoryAvailablePercentage", "AppsRunning",
                    "AppsPending", "IsIdle"]


def scale_events(points, metric):
    rows = []
    for (t_prev, v_prev), (t, v) in zip(points, points[1:]):
        if v != v_prev:
            rows.append({"t": t, "metric": metric, "from": v_prev, "to": v, "delta": v - v_prev,
                         "direction": "scale-out" if v > v_prev else "scale-in"})
    return rows


def emr_instance_rows(files, cluster_ready, cluster_end):
    """(rows, events, stats) from emr-instances.json; (None, None, None) when it is not readable. events is None when the
    instance roles are unknown (no readable emr-instance-groups.json)."""
    doc = load_data(files, "emr-instances.json")
    if doc is None:
        return None, None, None
    groups_doc = load_data(files, "emr-instance-groups.json")
    groups = (groups_doc or {}).get("InstanceGroups") or []
    gtype = {g.get("Id"): g.get("InstanceGroupType", "") for g in groups}
    roles_known = groups_doc is not None
    rows, intervals = [], []
    for i in doc.get("Instances") or []:
        st = i.get("Status") or {}
        tl = st.get("Timeline") or {}
        c, r, e = parse_time(tl.get("CreationDateTime")), parse_time(tl.get("ReadyDateTime")), parse_time(tl.get("EndDateTime"))
        reason = st.get("StateChangeReason") or {}
        if roles_known:
            role = gtype.get(i.get("InstanceGroupId"), "")
            added = role in ("CORE", "TASK") and r is not None and cluster_ready is not None and r > cluster_ready
            removed = (role in ("CORE", "TASK") and e is not None and cluster_end is not None
                       and e < cluster_end - INSTANCE_END_TOLERANCE_S)
        else:
            # v11 (review-report-32 finding 5): the role comes from emr-instance-groups.json. Without it the role and
            # both flags are unknown (empty cells), never "" and false.
            role = added = removed = None
        rows.append({"id": i.get("Id", ""), "role": role, "type": i.get("InstanceType", ""), "market": i.get("Market", ""),
                     "state": st.get("State", ""), "code": reason.get("Code", ""),
                     "message": str(reason.get("Message", ""))[:200], "created": c, "ready": r, "ended": e,
                     "added": added, "removed": removed})
        if role in ("CORE", "TASK") and (r or c) is not None:
            intervals.append((r if r is not None else c, e))
    rows.sort(key=lambda x: (x["created"] or 0, x["id"]))
    # Concurrency of CORE + TASK instances from their ready..end intervals.
    marks = sorted([(a, 1) for a, _b in intervals] + [(b, -1) for _a, b in intervals if b is not None],
                   key=lambda m: (m[0], m[1]))
    events, running, peak = [], 0, 0
    for t, d in marks:
        running += d
        peak = max(peak, running)
        events.append([iso(t), "instance-ready" if d > 0 else "instance-ended", running])
    stats = {"instances": len(rows), "coreTaskInstances": len(intervals), "maxConcurrentCoreTask": peak,
             "addedAfterClusterReady": sum(1 for x in rows if x["added"]),
             "removedBeforeTermination": sum(1 for x in rows if x["removed"]),
             "removalReasonCodes": sorted({x["code"] for x in rows if x["removed"] and x["code"]}),
             "resolution": "instance timeline (EMR API), not the CloudWatch period"}
    if not roles_known:
        # v11: the roles come from emr-instance-groups.json; without it no instance is known to be CORE or TASK, so the
        # CORE/TASK counts and the CORE/TASK concurrency events are missing, not 0 (events None: the caller omits
        # emr_instance_events.csv with this reason).
        for k in ("coreTaskInstances", "maxConcurrentCoreTask", "addedAfterClusterReady", "removedBeforeTermination",
                  "removalReasonCodes"):
            stats[k] = None
        stats["rolesUnknown"] = ("instance roles unknown, so the CORE/TASK counts are missing, not 0: "
                                 + unavailable(files, "emr-instance-groups.json"))
        events = None
    return rows, events, stats


def instance_groups_source(files, groups_doc):
    """(v11) Where emr-instance-groups.json came from: its "Source" object (work order 95: copied from emr-cluster.json
    Cluster.InstanceGroups, no separate AWS call), a note for a file without the key (the ListInstanceGroups response of
    an older runner), or why the file gives no data."""
    if groups_doc is None:
        return unavailable(files, "emr-instance-groups.json")
    src = groups_doc.get("Source") if isinstance(groups_doc, dict) else None
    if src is None:
        return "no Source key (the ListInstanceGroups response of a runner before Phase 15 work order 95)"
    if isinstance(src, dict) and isinstance(src.get("file"), str) and isinstance(src.get("field"), str):
        return {"file": src["file"], "field": src["field"]}
    return "Source key present but not {file, field} strings; not interpreted"


def _unwrap(v):
    """Avro-JSON unions encode a nullable value as {"type": value}; return the value."""
    if isinstance(v, dict) and len(v) == 1 and next(iter(v)) in ("string", "long", "int", "boolean", "double"):
        return next(iter(v.values()))
    return v


def mapreduce_jobs(files):
    """(jobs, duplicates) from mapreduce-job-events.jsonl; (None, None) when it is absent or unreadable (v11: the
    duplicate count is then unknown, not 0)."""
    if "mapreduce-job-events.jsonl" not in files or raw_problem(files, "mapreduce-job-events.jsonl"):
        return None, None
    seen, dup, jobs = set(), 0, {}
    with open(files["mapreduce-job-events.jsonl"]["abs"], "r", encoding="utf-8") as f:
        for n, line in enumerate(f, 1):
            if not line.strip():
                continue
            try:
                ev = json.loads(line)
                typ = ev["type"]
                inner = next(iter(ev["event"].values()))
            except (ValueError, KeyError, TypeError, StopIteration, AttributeError) as e:
                raise DeriveError(f"mapreduce-job-events.jsonl line {n} is not a job history event") from e
            jid = str(_unwrap(inner.get("jobid", "")))
            if (jid, typ) in seen:
                dup += 1
                continue
            seen.add((jid, typ))
            j = jobs.setdefault(jid, {"jobId": jid, "jobName": None, "status": None, "submit": None, "finish": None,
                                      "counters": {}, "finishedMaps": None, "finishedReduces": None, "failedMaps": None,
                                      "failedReduces": None, "killedMaps": None, "killedReduces": None})
            if typ == "JOB_SUBMITTED":
                j["jobName"] = _unwrap(inner.get("jobName"))
                st = _unwrap(inner.get("submitTime"))
                j["submit"] = st / 1000.0 if isinstance(st, (int, float)) else None
            else:
                ft = _unwrap(inner.get("finishTime"))
                j["finish"] = ft / 1000.0 if isinstance(ft, (int, float)) else None
                j["status"] = "SUCCEEDED" if typ == "JOB_FINISHED" else str(_unwrap(inner.get("jobStatus")) or typ[len("JOB_"):])
                for k in ("finishedMaps", "finishedReduces", "failedMaps", "failedReduces", "killedMaps", "killedReduces"):
                    if inner.get(k) is not None:
                        j[k] = _unwrap(inner.get(k))
                for g in ((inner.get("totalCounters") or {}).get("groups") or []):
                    for c in g.get("counts") or []:
                        if isinstance(c.get("value"), (int, float)):
                            j["counters"][c.get("name")] = j["counters"].get(c.get("name"), 0) + c["value"]
    return [jobs[k] for k in sorted(jobs)], dup


def _counter_sum(counters, pattern):
    """Sum of the numeric counters whose name (group prefix removed) matches pattern; None when none matched."""
    vals = [v for k, v in counters.items()
            if isinstance(v, (int, float)) and not isinstance(v, bool)
            and re.fullmatch(pattern, re.sub(r"^[^/]*/", "", str(k)))]
    return sum(vals) if vals else None


def hadoop_stages(files):
    """(stage dicts, Hadoop run ID) from hadoop-pipeline-report.json; (None, None) when it is not readable."""
    doc = load_data(files, "hadoop-pipeline-report.json")
    if doc is None:
        return None, None
    stages = []
    for s in doc.get("stages") or []:
        cs = s.get("counters") or {}
        name = str(s.get("stage", "") or "")
        out_pattern = HADOOP_OUTPUT_COUNTERS.get(name)
        stages.append({"stage": s.get("stage", ""), "status": s.get("status", ""),
                       "inputRecords": _counter_sum(cs, HADOOP_INPUT_COUNTER),
                       "rejectedRecords": _counter_sum(cs, HADOOP_REJECTED_COUNTER),
                       "outputRecords": _counter_sum(cs, out_pattern) if out_pattern else None,
                       "outputCounter": out_pattern, "counters": len(cs)})
    return stages, doc.get("runId")


def compare_hadoop_stages(stages, runner_hadoop):
    """(per-stage agreement list, overall agreement, runner policy) against job-counters.json hadoop."""
    if stages is None or not isinstance(runner_hadoop, dict) or runner_hadoop.get("available") is not True:
        return [None] * len(stages or []), None, None
    policy = runner_hadoop.get("outputCounterPolicy")
    runner_stages = runner_hadoop.get("stages")
    if policy != HADOOP_OUTPUT_COUNTER_POLICY or not isinstance(runner_stages, list):
        return [None] * len(stages), None, policy
    keys = ("stage", "inputRecords", "rejectedRecords", "outputRecords", "outputCounter")
    per = []
    for i, s in enumerate(stages):
        r = runner_stages[i] if i < len(runner_stages) and isinstance(runner_stages[i], dict) else None
        per.append(r is not None and all(r.get(k) == s[k] for k in keys))
    overall = all(per) and len(runner_stages) == len(stages)
    return per, overall, policy


def job_history_files(rec, summary):
    """Job history files kept versus read (runIds) and the job-history collection errors."""
    run_ids = rec.get("runIds") or {}
    kept = run_ids.get("mapreduceJobHistoryFiles")
    attempted = run_ids.get("mapreduceJobHistoryFilesAttempted")
    errors = [e for e in (summary.get("collectionErrors") or {}).get("entries", [])
              if e.get("file") == "mapreduce-job-events.jsonl"]

    def count(v):
        return v if isinstance(v, int) and not isinstance(v, bool) else None
    kept, attempted = count(kept), count(attempted)
    if kept is not None and attempted is not None:
        not_kept = attempted - kept
        complete = not_kept == 0 and not errors
        meaning = ("filesKept = files whose job-level events are in mapreduce-job-events.jsonl; filesAttempted = files "
                   "read. Files skipped by the size or count bound are not attempted and appear only in collectionErrors")
    else:
        not_kept = None
        complete = False if errors else None
        meaning = ("runIds has no mapreduceJobHistoryFilesAttempted (a runner older than Phase 15 repair 01): "
                   "mapreduceJobHistoryFiles then counted every file read, and a dropped file was not recorded")
    return {"filesKept": kept, "filesAttempted": attempted, "filesNotKept": not_kept,
            "collectionErrors": len(errors), "totalsComplete": complete, "meaning": meaning}


def derive_job_counters(out: Outputs, files, summary, rec=None):
    jobs, dup = mapreduce_jobs(files)
    names = ["TOTAL_LAUNCHED_MAPS", "TOTAL_LAUNCHED_REDUCES", "REDUCE_SHUFFLE_BYTES", "MAP_INPUT_RECORDS",
             "MAP_OUTPUT_RECORDS", "REDUCE_INPUT_RECORDS", "REDUCE_OUTPUT_RECORDS"]
    rows = []
    for j in jobs or []:
        c = j["counters"]
        rows.append([j["jobId"], j["jobName"] or "", j["status"] or "NO_COMPLETION_EVENT", iso(j["submit"]), iso(j["finish"]),
                     rnd(j["finish"] - j["submit"]) if j["submit"] is not None and j["finish"] is not None else None,
                     c.get("TOTAL_LAUNCHED_MAPS"), c.get("TOTAL_LAUNCHED_REDUCES"), j["finishedMaps"], j["finishedReduces"],
                     j["failedMaps"], j["failedReduces"], j["killedMaps"], j["killedReduces"], c.get("REDUCE_SHUFFLE_BYTES"),
                     c.get("MAP_INPUT_RECORDS"), c.get("MAP_OUTPUT_RECORDS"), c.get("REDUCE_INPUT_RECORDS"),
                     c.get("REDUCE_OUTPUT_RECORDS")])
    if jobs is None:
        out.omit("mapreduce_jobs.csv", unavailable(files, "mapreduce-job-events.jsonl"))
    else:
        out.csv("mapreduce_jobs.csv", ["job_id", "job_name", "status", "submit_utc", "finish_utc", "duration_s",
                                       "launched_maps", "launched_reduces", "finished_maps", "finished_reduces",
                                       "failed_maps", "failed_reduces", "killed_maps", "killed_reduces", "shuffle_bytes",
                                       "map_input_records", "map_output_records", "reduce_input_records",
                                       "reduce_output_records"], rows)
    completed = [j for j in jobs or [] if j["status"] is not None]

    def total(name):
        vals = [j["counters"].get(name) for j in completed if j["counters"].get(name) is not None]
        return sum(vals) if vals else None
    totals = {"jobs": len(completed), "failedJobs": sum(1 for j in completed if j["status"] != "SUCCEEDED"),
              "launchedMaps": total("TOTAL_LAUNCHED_MAPS"), "launchedReduces": total("TOTAL_LAUNCHED_REDUCES"),
              "shuffleBytes": total("REDUCE_SHUFFLE_BYTES"), "mapInputRecords": total("MAP_INPUT_RECORDS"),
              "reduceOutputRecords": total("REDUCE_OUTPUT_RECORDS")}
    runner = load_data(files, "job-counters.json")
    runner_totals = ((runner or {}).get("mapreduce") or {}).get("totals")
    agree = None
    if runner_totals is not None and completed:
        agree = all(runner_totals.get(k) == v for k, v in totals.items())

    hstages, hrun = hadoop_stages(files)
    h_agree, h_all, h_policy = compare_hadoop_stages(hstages, (runner or {}).get("hadoop"))
    hrows = None if hstages is None else [
        [s["stage"], s["status"], s["inputRecords"], s["rejectedRecords"], s["outputRecords"], s["outputCounter"] or "",
         s["counters"], a] for s, a in zip(hstages, h_agree)]
    if hrows is None:
        out.omit("hadoop_stage_counters.csv", unavailable(files, "hadoop-pipeline-report.json"))
    else:
        out.csv("hadoop_stage_counters.csv", ["stage", "status", "input_records", "rejected_records", "output_records",
                                              "output_counter", "counters", "runner_agrees"], hrows)

    spark = load_data(files, "spark-run-report.json")
    srows = sorted([[d.get("name", ""), d.get("schemaVersion", ""), d.get("recordCount")]
                    for d in (spark or {}).get("datasets") or []])
    if spark is None:
        out.omit("spark_datasets.csv", unavailable(files, "spark-run-report.json"))
    else:
        out.csv("spark_datasets.csv", ["dataset", "schema_version", "record_count"], srows)

    def avail(name, ok, why):
        if ok:
            return "available"
        if raw_problem(files, name):
            return "raw file is unreadable (empty or not valid JSON); see Collection errors"
        if name in files and name.endswith(".json") and is_error_doc(raw_json(files, name)):
            return "raw file holds a collection error"
        return why
    summary["jobCounters"] = {
        "mapreduce": avail("mapreduce-job-events.jsonl", bool(completed),
                           "no MapReduce job history events in the raw results"),
        "mapreduceTotals": totals if completed else None,
        "mapreduceDuplicateEventsSkipped": dup,
        "runnerJobCountersAgree": agree,
        "mapreduceJobHistory": job_history_files(rec or {}, summary),
        "hadoop": avail("hadoop-pipeline-report.json", hrows is not None, "hadoop-pipeline-report.json not collected"),
        "hadoopRunId": hrun,
        "hadoopStages": len(hrows) if hrows is not None else None,
        "hadoopOutputCounterPolicy": HADOOP_OUTPUT_COUNTER_POLICY,
        "hadoopStagesWithoutOutputCounter": [s["stage"] for s in hstages if s["outputRecords"] is None]
        if hstages is not None else None,
        "runnerHadoopOutputCounterPolicy": h_policy,
        "runnerHadoopStagesAgree": h_all,
        "spark": avail("spark-run-report.json", spark is not None, "spark-run-report.json not collected"),
        "sparkRunId": (spark or {}).get("runId"),
        "sparkDatasets": len(srows) if spark is not None else None,
        "sparkRecordsTotal": sum(r[2] for r in srows if isinstance(r[2], (int, float))) if srows else None,
        "sparkPartitioning": {k: ((spark or {}).get("partitioning") or {}).get(k)
                              for k in ("shufflePartitions", "graphPartitions", "outputPartitions")} if spark else None,
        "sparkIntegrityViolations": ((spark or {}).get("integrityViolations") or {}).get("total") if spark else None,
        "sparkTaskCountsAndShuffleBytes": "not collected: no source outlives the transient EMR cluster",
    }


# ---------------------------------------------------------------------------------------------
# v12 (work order 107, decision-18): the MapReduce job index carried by the job-history file names
# ---------------------------------------------------------------------------------------------
JOB_INDEX_SOURCE = "jhist-file-name-index"
JOB_INDEX_FIELDS = ("jobId", "submitTime", "user", "jobName", "finishTime", "numMaps", "numReduces", "jobStatus",
                    "queueName", "jobStartTime")
JOB_INDEX_STATUSES = ("SUCCEEDED", "FAILED", "KILLED", "ERROR")  # terminal JobStatus values of a done job history
JOB_INDEX_NAME_RE = re.compile(r"(?<!\S)([^\s/]+\.jhist(?:\.gz)?)(?=[\s;,]|$)")
JOB_INDEX_NOT_IN_NAME = ("not in the job-history file name: the name carries only the job index (no counters), and "
                         "the job-history events were not readable, so shuffle bytes and the JobCounter/TaskCounter "
                         "totals of these jobs are missing, not 0")


def _index_decode(field: str):
    """(text, None) or (None, reason): one job index field decoded as java.net.URLDecoder does ('+' is a space, %XX
    a byte, the bytes UTF-8). A '%' not followed by two hex digits is refused (URLDecoder throws), never kept."""
    if re.search(r"%(?![0-9A-Fa-f]{2})", field):
        return None, "a '%' not followed by two hex digits"
    raw = bytearray()
    i = 0
    s = field.replace("+", " ")
    while i < len(s):
        if s[i] == "%":
            raw.append(int(s[i + 1:i + 3], 16))
            i += 3
        else:
            raw += s[i].encode("utf-8")
            i += 1
    try:
        return raw.decode("utf-8"), None
    except UnicodeDecodeError:
        return None, "percent-escapes that are not UTF-8"


def parse_job_index_name(name: str):
    """(row, None) or (None, reason) for one job-history file name in Hadoop's job index format
    (FileNameIndexUtils): jobId-submitTime-user-jobName-finishTime-numMaps-numReduces-jobStatus-queueName-jobStartTime
    then .jhist or .jhist.gz, '-' inside a field escaped as %2D. Every check that fails is a reason; nothing is guessed."""
    m = re.fullmatch(r"(.+)\.jhist(?:\.gz)?", name)
    if not m:
        return None, "does not end with .jhist or .jhist.gz"
    parts = m.group(1).split("-")
    if len(parts) != len(JOB_INDEX_FIELDS):
        return None, f"{len(parts)} '-'-separated fields, the job index format has {len(JOB_INDEX_FIELDS)}"
    f = {}
    for key, part in zip(JOB_INDEX_FIELDS, parts):
        text, why = _index_decode(part)
        if why:
            return None, f"field {key}: {why}"
        f[key] = text
    if not re.fullmatch(r"job_\d+_\d+", f["jobId"]):
        return None, f"field jobId {f['jobId']!r} is not job_<cluster timestamp>_<sequence>"
    for key in ("submitTime", "finishTime", "jobStartTime", "numMaps", "numReduces"):
        if not re.fullmatch(r"\d{1,19}", f[key]):
            return None, f"field {key} {f[key]!r} is not a non-negative integer"
    if f["jobStatus"] not in JOB_INDEX_STATUSES:
        return None, f"field jobStatus {f['jobStatus']!r} is not one of {', '.join(JOB_INDEX_STATUSES)}"
    if not f["user"] or not f["queueName"]:
        return None, "field user or queueName is empty"
    submit, finish, start = int(f["submitTime"]), int(f["finishTime"]), int(f["jobStartTime"])
    if finish < submit or finish < start:
        return None, "finishTime is before submitTime or jobStartTime; not interpreted"
    return {"jobId": f["jobId"], "jobName": f["jobName"], "user": f["user"], "queue": f["queueName"],
            "status": f["jobStatus"], "submitMs": submit, "startMs": start, "finishMs": finish,
            "durationMsSubmitToFinish": finish - submit, "durationMsStartToFinish": finish - start,
            "finishedMaps": int(f["numMaps"]), "finishedReduces": int(f["numReduces"]), "fileName": name}, None


def job_index_names(summary):
    """[(file name, collection error text)] of every job-history file name named in a job-history collectionErrors entry
    (the runner writes "job history <basename> ..."), in order of first appearance, each name once."""
    seen, names = set(), []
    for e in (summary.get("collectionErrors") or {}).get("entries", []):
        if e.get("file") != "mapreduce-job-events.jsonl":
            continue
        for name in JOB_INDEX_NAME_RE.findall(str(e.get("error", ""))):
            if name not in seen:
                seen.add(name)
                names.append((name, str(e.get("error", ""))))
    return names


def derive_job_index(out: Outputs, files, summary, rec):
    """mapreduce_job_index.csv and summary.json mapreduceJobIndex from the job-history file names (A, B)."""
    names = job_index_names(summary)
    rows, skipped, by_job = [], [], {}
    for name, err in names:
        row, why = parse_job_index_name(name)
        if why is None and row["jobId"] in by_job:
            why = f"jobId {row['jobId']} already indexed from {by_job[row['jobId']]}; not counted twice"
        if why is not None:
            skipped.append({"fileName": name, "reason": why, "collectionError": err[:300]})
            continue
        by_job[row["jobId"]] = name
        rows.append(row)
    rows.sort(key=lambda r: (r["submitMs"], r["jobId"]))
    recorded = "collectionErrors" in rec
    if rows:
        out.csv("mapreduce_job_index.csv",
                ["jobId", "jobName", "user", "queue", "status", "submitTimeUtc", "submitTimeMs", "startTimeUtc",
                 "startTimeMs", "finishTimeUtc", "finishTimeMs", "durationMsSubmitToFinish", "durationMsStartToFinish",
                 "finishedMaps", "finishedReduces", "source", "fileName"],
                [[r["jobId"], r["jobName"], r["user"], r["queue"], r["status"], iso(r["submitMs"] / 1000.0),
                  r["submitMs"], iso(r["startMs"] / 1000.0), r["startMs"], iso(r["finishMs"] / 1000.0), r["finishMs"],
                  r["durationMsSubmitToFinish"], r["durationMsStartToFinish"], r["finishedMaps"], r["finishedReduces"],
                  JOB_INDEX_SOURCE, r["fileName"]] for r in rows])
        why_none = None
    else:
        why_none = ("every job-history file name recorded in run-record.json collectionErrors failed to parse; see "
                    "mapreduceJobIndex.parseSkipped" if names else
                    "no job-history file name is recorded in run-record.json collectionErrors (names are recorded only "
                    "for files whose events were not kept)" if recorded else
                    "run-record.json has no collectionErrors field (a runner older than Phase 15 work order 02), so no "
                    "job-history file name is recorded")
        out.omit("mapreduce_job_index.csv", why_none)
    statuses = {}
    for r in rows:
        statuses[r["status"]] = statuses.get(r["status"], 0) + 1
    have = bool(rows)
    # v13 (review-report-35 finding 5): the index totals cover only the jobs whose file names were recorded (files
    # whose events were not kept). They are set beside the files read and kept, so a partial total is never read as
    # the run's total.
    jh = (summary.get("jobCounters") or {}).get("mapreduceJobHistory") or job_history_files(rec or {}, summary)
    attempted, kept = jh.get("filesAttempted"), jh.get("filesKept")
    coverage = {
        "namesRecorded": len(names),
        "jobsIndexed": len(rows),
        "filesAttempted": attempted,
        "filesKept": kept,
        "eventJobs": ((summary.get("jobCounters") or {}).get("mapreduceTotals") or {}).get("jobs"),
        "note": ("the index totals cover only the jobs named in job-history collection errors (files whose events were "
                 "not kept), not the run: jobs whose events were kept are counted in mapreduce_jobs.csv and "
                 "jobCounters, and files skipped by the count bound are not named at all"
                 + (f"; {len(rows)} job(s) indexed from {len(names)} recorded name(s), against {num(attempted)} "
                    f"job-history file(s) read and {num(kept)} kept" if attempted is not None else
                    f"; {len(rows)} job(s) indexed from {len(names)} recorded name(s); the files read and kept are "
                    "not recorded (a runner older than Phase 15 repair 01)")),
    }
    summary["mapreduceJobIndex"] = {
        "coverage": coverage,
        "source": JOB_INDEX_SOURCE,
        "sourceDescription": ("Hadoop job index (FileNameIndexUtils) of the job-history file names in run-record.json "
                              "collectionErrors; separate from the event-based mapreduce_jobs.csv and jobCounters"),
        "namesRecorded": len(names),
        "jobs": len(rows) if have else None,
        "parseSkippedCount": len(skipped),
        "parseSkipped": skipped,
        **({"unavailable": why_none} if why_none else {}),
        "statusCounts": dict(sorted(statuses.items())) if have else None,
        "failedJobs": sum(1 for r in rows if r["status"] != "SUCCEEDED") if have else None,
        "finishedMaps": sum(r["finishedMaps"] for r in rows) if have else None,
        "finishedReduces": sum(r["finishedReduces"] for r in rows) if have else None,
        "durationMsSubmitToFinishSum": sum(r["durationMsSubmitToFinish"] for r in rows) if have else None,
        "durationMsStartToFinishSum": sum(r["durationMsStartToFinish"] for r in rows) if have else None,
        "firstSubmitUtc": iso(rows[0]["submitMs"] / 1000.0) if have else None,
        "lastFinishUtc": iso(max(r["finishMs"] for r in rows) / 1000.0) if have else None,
        "finishedCountsMeaning": ("numMaps and numReduces of the job index: the finished map and reduce task counts "
                                  "written at job finish (not launched, failed or killed counts)"),
        "jobNameNote": "the job name as written in the file name; Hadoop may truncate it there",
        "shuffleBytes": None,
        "jobCounterTotals": None,
        "shuffleBytesAndCountersReason": JOB_INDEX_NOT_IN_NAME,
    }


def shuffle_statement(files, summary):
    """(v12, A and B) summary.json shuffle: what is and is not recorded about shuffle, in plain statements."""
    jc = summary.get("jobCounters") or {}
    totals = jc.get("mapreduceTotals") or {}
    jh_errors = [str(e.get("error", "")) for e in (summary.get("collectionErrors") or {}).get("entries", [])
                 if e.get("file") == "mapreduce-job-events.jsonl"]
    if totals.get("shuffleBytes") is not None:
        mr_bytes = totals["shuffleBytes"]
        complete = (jc.get("mapreduceJobHistory") or {}).get("totalsComplete")
        mr = (f"MapReduce shuffle bytes were collected from the job-history events: {num(mr_bytes)} "
              f"(REDUCE_SHUFFLE_BYTES summed over the completed jobs; totals complete: {num(complete) or 'unknown'})")
    else:
        mr_bytes = None
        if jc.get("mapreduce") == "available":
            # v13 (review-report-35 finding 3): events were kept (jobs completed), they just carry no shuffle counter.
            why = ("the job-history events were kept, but no completed job carries a REDUCE_SHUFFLE_BYTES counter "
                   "(see mapreduce_jobs.csv)")
        elif any("holds no job-level event" in e or e.startswith("parse of job history") for e in jh_errors):
            why = "the job-history events were unreadable by the runner's reader"
        elif jh_errors:
            why = "the job-history files were not read (see Collection errors)"
        else:
            why = "no MapReduce job-history events are in the raw results"
        mr = f"MapReduce shuffle bytes were not collected: {why}."
    spark = load_data(files, "spark-run-report.json")
    parts = (spark or {}).get("partitioning") if spark is not None else None
    if isinstance(parts, dict):
        pc = {k: parts.get(k) for k in ("shufflePartitions", "graphPartitions", "outputPartitions")}
        part = ("Partition counts are what is recorded: "
                + ", ".join(f"{k} {num(v) if v is not None else 'not recorded'}" for k, v in pc.items())
                + " (spark-run-report.json partitioning).")
    else:
        pc = None
        part = ("Partition counts are not available: "
                + (unavailable(files, "spark-run-report.json") if spark is None
                   else "spark-run-report.json has no partitioning object") + ".")
    summary["shuffle"] = {
        "mapreduceShuffleBytes": mr_bytes,
        "mapreduce": mr,
        "sparkShuffleBytes": None,
        "spark": "Spark shuffle metrics were not collected: no source outlives the transient cluster.",
        "partitionCounts": pc,
        "partitions": part,
    }


def capacity_used(files, summary):
    """(v12, A only) summary.json emr.capacityUsed: the managed-scaling bounds against the measured maximum concurrent
    CORE + TASK instances (instance timeline). Missing inputs stay null with the reason, never 0."""
    emr = summary.get("emr") or {}
    limits = emr.get("managedScalingComputeLimits")
    inst = emr.get("instances")
    lo = limits.get("MinimumCapacityUnits") if isinstance(limits, dict) else None
    hi = limits.get("MaximumCapacityUnits") if isinstance(limits, dict) else None
    unit = limits.get("UnitType") if isinstance(limits, dict) else None
    peak = inst.get("maxConcurrentCoreTask") if isinstance(inst, dict) else None
    if isinstance(limits, dict):
        lim_why = None
    elif isinstance(load_data(files, "emr-managed-scaling.json"), dict):
        # v13 (review-report-35 finding 2): a readable file without ManagedScalingPolicy.ComputeLimits is not a
        # collection error; the cluster had no managed scaling policy (or the response had no limits).
        lim_why = ("emr-managed-scaling.json is readable but has no ManagedScalingPolicy.ComputeLimits (no managed "
                   "scaling policy was attached)")
    else:
        lim_why = unavailable(files, "emr-managed-scaling.json")
    peak_why = (None if peak is not None else inst.get("rolesUnknown") if isinstance(inst, dict)
                else unavailable(files, "emr-instances.json"))
    differs = (peak != lo) if lo is not None and peak is not None else None
    above = (peak > lo) if lo is not None and peak is not None else None
    bounds = (f"managed scaling {unit or 'units unknown'} minimum {num(lo)}, maximum {num(hi)}" if lim_why is None
              else f"managed scaling bounds unknown ({lim_why})")
    measured = (f"measured maximum concurrent CORE/TASK instances {num(peak)} (instance timeline, emr-instances.json)"
                if peak is not None else f"measured maximum concurrent CORE/TASK instances unknown ({peak_why})")
    # v13 (review-report-35 finding 1): "scaled above its minimum" only when the peak is above the minimum; a peak
    # below the minimum (for example 0 against 1) is worded separately.
    if above is True:
        verdict = (f"The configured minimum ({num(lo)}) differs from the measured maximum ({num(peak)}): the cluster "
                   "scaled above its minimum, so this run did not run at minimum EMR capacity.")
    elif differs is True:
        verdict = (f"The measured maximum ({num(peak)}) is below the configured minimum ({num(lo)}): the instance "
                   "timeline never reached the minimum (for example instances that never became ready, or a timeline "
                   "that misses instances), so the run did not run above its minimum; the gap is not explained here.")
    elif differs is False:
        verdict = (f"The measured maximum equals the configured minimum ({num(lo)}): the core/task capacity stayed at "
                   "the minimum.")
    else:
        verdict = "Whether the run stayed at the minimum is unknown (an input is missing)."
    emr["capacityUsed"] = {
        "managedScalingMinimum": lo, "managedScalingMaximum": hi, "unitType": unit,
        **({"managedScalingUnavailable": lim_why} if lim_why else {}),
        "measuredMaxConcurrentCoreTask": peak,
        **({"measuredMaxUnavailable": peak_why} if peak_why else {}),
        "cloudWatchMaxTotalNodesRunning": emr.get("maxTotalNodesRunning"),
        "minimumDiffersFromMeasuredMaximum": differs,
        "measuredMaximumAboveMinimum": above,
        "statement": f"{bounds}; {measured}. {verdict}",
    }


def stage_counter_map(doc, stage):
    """{counter name without the group prefix: numeric value} of one stage of hadoop-pipeline-report.json; None when
    the report is unreadable or has no such stage. A counter that is absent stays absent (never 0)."""
    if doc is None:
        return None
    for s in doc.get("stages") or []:
        if str(s.get("stage", "")) == stage:
            return {re.sub(r"^[^/]*/", "", str(k)): v for k, v in (s.get("counters") or {}).items()
                    if isinstance(v, (int, float)) and not isinstance(v, bool)}
    return None


def as_int(v):
    """An integral float from JSON (the reports write counts as numbers) as int; anything else unchanged."""
    return int(v) if isinstance(v, float) and v.is_integer() else v


def er_preflight_estimate(candidates, mentions, heap_bytes, version=ER_PREFLIGHT_CURRENT):
    """MemoryPreflight.evaluate (modules/entity-resolution) at `version`, mirrored: floor = candidates x
    LiveBytesPerCandidate + mentions x LiveBytesPerMention bytes, recommended -Xmx = ceil(floor x GcHeadroom), verdict
    OK / LOW_HEADROOM / INSUFFICIENT against heap_bytes, with the coefficients of ER_PREFLIGHT_COEFFICIENTS[version].
    None when an input is missing. An unknown version is refused (DeriveError), never mapped to another one."""
    if version not in ER_PREFLIGHT_COEFFICIENTS:
        raise DeriveError(f"unknown ER memory preflight version {version!r}; {GENERATOR_VERSION} knows "
                          + ", ".join(ER_PREFLIGHT_COEFFICIENTS))
    if not isinstance(candidates, int) or not isinstance(mentions, int):
        return None
    per_candidate, per_mention, headroom = ER_PREFLIGHT_COEFFICIENTS[version]
    floor = candidates * per_candidate + mentions * per_mention
    recommended = math.ceil(floor * headroom)
    verdict = None
    if heap_bytes is not None:
        verdict = "OK" if heap_bytes >= recommended else ("LOW_HEADROOM" if heap_bytes >= floor else "INSUFFICIENT")
    return {"version": version, "candidates": candidates, "mentions": mentions, "liveFloorBytes": floor,
            "recommendedHeapBytes": recommended, "recommendedHeapGiB": rnd(recommended / GIB, 2),
            "heapBytes": heap_bytes, "verdict": verdict}


def gib_as_printed(b: int) -> float:
    """Bytes in GiB at the 2 decimals MemoryPreflight.Estimate.line prints (Java %.2f of b / 1073741824.0, which rounds
    the shortest decimal form of the double half up; Decimal(repr(x)) is that form in Python)."""
    return float(Decimal(repr(b / GIB)).quantize(Decimal("0.01"), rounding=ROUND_HALF_UP))


def er_preflight_lines_in(s: str):
    """The ER memory preflight lines of one string, keyed by their version token: (parsed, unknown, malformed).
    parsed: a dict per line of a known version, with the line's numbers and their recomputation under THAT version's
    coefficients. unknown: the tokens of lines whose version derive does not know (refused, numbers not interpreted).
    malformed: the tokens of known-version lines whose body does not have the known format (not interpreted)."""
    parsed, unknown, malformed = [], [], []
    for t in ER_PREFLIGHT_TOKEN_RE.finditer(s):
        version = t.group(1)
        if version not in ER_PREFLIGHT_COEFFICIENTS:
            unknown.append(version)
            continue
        m = ER_PREFLIGHT_BODY_RE.match(s, t.end())
        if m is None:
            malformed.append(version)
            continue
        candidates, mentions = int(m.group(1)), int(m.group(2))
        live, rec, heap = (float(m.group(i).replace(",", ".")) for i in (3, 4, 5))
        est = er_preflight_estimate(candidates, mentions, None, version)
        live_v, rec_v = gib_as_printed(est["liveFloorBytes"]), gib_as_printed(est["recommendedHeapBytes"])
        parsed.append({"version": version, "candidates": candidates, "mentions": mentions, "liveFloorGiB": live,
                       "recommendedXmxGiB": rec, "maxHeapGiB": heap, "verdict": m.group(6),
                       "liveFloorGiBByVersionCoefficients": live_v, "recommendedXmxGiBByVersionCoefficients": rec_v,
                       "consistentWithVersionCoefficients": live == live_v and rec == rec_v})
    return parsed, unknown, malformed


def strings_in(v):
    """Every string value inside a parsed JSON value, depth first, in document order."""
    if isinstance(v, str):
        yield v
    elif isinstance(v, dict):
        for x in v.values():
            yield from strings_in(x)
    elif isinstance(v, list):
        for x in v:
            yield from strings_in(x)


def er_log_lines(files):
    """(preflight lines, resources lines, unknown preflight versions, malformed preflight versions) parsed from the
    entity-resolution stderr lines wherever they appear in a string of execution-history.json (for example a stage
    record that surfaces them). The line formats are the stable keys of ResolveCli and MemoryPreflight.Estimate.line;
    only the numbers, the verdict and the preflight version are kept. Distinct, in event order. None when the history
    gives no data (v11): no line was found is then not known."""
    events = history_events(files)
    if events is None:
        return None
    pre, res, unknown, malformed = [], [], [], []
    for e in events:
        for s in strings_in(e):
            parsed, unk, bad = er_preflight_lines_in(s)
            for acc, items in ((pre, parsed), (unknown, unk), (malformed, bad)):
                for d in items:
                    if d not in acc:
                        acc.append(d)
            for m in ER_RESOURCES_RE.finditer(s):
                d = {"candidates": int(m.group(1)), "mentions": int(m.group(2)), "readMs": int(m.group(3)),
                     "resolveMs": int(m.group(4)), "writeMs": int(m.group(5)), "maxHeapBytes": int(m.group(6))}
                if d not in res:
                    res.append(d)
    return pre, res, unknown, malformed


def derive_scale_inputs(out: Outputs, files, summary, step_rows):
    """Kinds A and B: the counters that size the 10K and 50K runs (ORCID splits, ER blocking and candidates, the ER
    preflight and resources lines, the export record total), and for A the option (a) projection to the 50K burst
    input (decision-08, agent-report-22 Q4, agent-report-24). Measured values and a stated rule; no decision."""
    doc = load_data(files, "hadoop-pipeline-report.json")
    norm = stage_counter_map(doc, "normalize")
    blk = stage_counter_map(doc, "blocking")
    cand = stage_counter_map(doc, "candidates")
    ids = stage_counter_map(doc, "identifiers")
    stats = {str(s.get("name")): as_int(s.get("value")) for s in ((doc or {}).get("stats") or [])
             if isinstance(s, dict) and isinstance(s.get("value"), (int, float))}

    def get(m, k):
        return as_int(m.get(k)) if m is not None and k in m else None

    rows = []
    for source, m, keep in (("normalize", norm, lambda k: k.startswith("orcid.") or k in ("written.mentions", "written.works")),
                            ("blocking", blk, lambda k: True), ("candidates", cand, lambda k: True),
                            ("identifiers", ids, lambda k: True)):
        rows += [[source, k, as_int(v)] for k, v in sorted((m or {}).items()) if keep(k)]
    rows += [["stats", k, v] for k, v in sorted(stats.items())]
    if doc is None:
        out.omit("er_scale_counters.csv", unavailable(files, "hadoop-pipeline-report.json"))
    else:
        out.csv("er_scale_counters.csv", ["source", "name", "value"], rows)

    match = {k[: -len(".MATCH_CANDIDATES")]: as_int(v) for k, v in sorted((cand or {}).items())
             if k.endswith(".MATCH_CANDIDATES")}
    candidates = sum(match.values()) if match else None
    mentions = get(norm, "written.mentions")
    oversize_members = get(blk, "OVERSIZE_BLOCK_MEMBERS")
    jobs, _dup = mapreduce_jobs(files)
    blocking_jobs = [j for j in jobs or [] if j["jobName"] == BLOCKING_JOB_NAME and j["status"] == "SUCCEEDED"
                     and isinstance(j["counters"].get("MAP_OUTPUT_RECORDS"), (int, float))]
    memberships = as_int(blocking_jobs[0]["counters"]["MAP_OUTPUT_RECORDS"]) if len(blocking_jobs) == 1 else None
    share = None
    if memberships and oversize_members is not None:
        share = rnd(oversize_members / memberships, 6)

    spark = load_data(files, "spark-run-report.json")
    counts = {d.get("name"): as_int(d.get("recordCount")) for d in (spark or {}).get("datasets") or []
              if isinstance(d, dict) and isinstance(d.get("recordCount"), (int, float))}
    missing_ds = [n for n in EXPORT_DATASETS if n not in counts] if spark is not None else list(EXPORT_DATASETS)
    export_total = sum(counts[n] for n in EXPORT_DATASETS) if not missing_ds else None

    er_steps = [r for r in step_rows or [] if r[0] == ER_STEP_NAME and r[1] == "COMPLETED" and r[4] is not None]
    er_step_s = er_steps[-1][4] if er_steps else None

    lines = er_log_lines(files)
    history_why = history_unavailable(files) if lines is None else None
    pre, res, unknown_versions, malformed_versions = lines if lines is not None else ([], [], [], [])
    last_pre = pre[-1] if pre else None
    agree = None
    if last_pre is not None and candidates is not None and mentions is not None:
        agree = last_pre["candidates"] == candidates and last_pre["mentions"] == mentions
    known = ", ".join(ER_PREFLIGHT_COEFFICIENTS)
    where = ("in any string of execution-history.json (the step's standard error is not a raw file; it appears only if "
             "the stage record surfaces it)")
    if last_pre is not None:
        pre_value = last_pre
    elif history_why is not None:
        pre_value = f"not collected: {history_why}"
    elif unknown_versions:
        pre_value = (f"refused: the ER memory preflight line names {', '.join(unknown_versions)}, which {GENERATOR_VERSION} "
                     f"does not know (it knows {known}); its numbers are not interpreted. A new preflight version needs "
                     "a new derive version")
    else:
        pre_value = f"not collected: no ER memory preflight line of a known version ({known}) {where}"
    consistent = all(p["consistentWithVersionCoefficients"] for p in pre) if pre else None
    summary["scaleInputs"] = {
        "source": "hadoop-pipeline-report.json counters and stats, mapreduce-job-events.jsonl, emr-steps.json, "
                  "spark-run-report.json, execution-history.json; missing values are not collected, never 0",
        "orcidInputSplits": get(norm, "orcid.INPUT_SPLITS"), "orcidInputRecords": get(norm, "orcid.INPUT_RECORDS"),
        "orcidAccepted": get(norm, "orcid.ACCEPTED"), "orcidRejected": get(norm, "orcid.REJECTED"),
        "worksWritten": get(norm, "written.works"), "mentionsWritten": mentions,
        "blockingInputRecords": get(blk, "INPUT_RECORDS"), "blocks": get(blk, "BLOCKS"),
        "singletonBlocks": get(blk, "SINGLETON_BLOCK"), "candidateDrafts": get(blk, "CANDIDATE_DRAFTS"),
        "oversizeBlocks": get(blk, "OVERSIZE_BLOCK"), "oversizeBlockMembers": oversize_members,
        "blockMemberships": memberships, "oversizeBlockMemberShare": share,
        "oversizeShareBasis": (f"OVERSIZE_BLOCK_MEMBERS / MAP_OUTPUT_RECORDS of the one succeeded {BLOCKING_JOB_NAME} job "
                               "(every block membership); a member of an oversize block gets no candidate from that key"),
        "matchCandidates": match or None, "matchCandidatesTotal": candidates,
        "candidateDuplicates": get(cand, "DUPLICATE"), "candidateConflicts": get(cand, "CONFLICT"),
        "oversizeIdGroups": get(ids, "OVERSIZE_ID_GROUP"),
        "largestBlock": stats.get("largestBlock"), "largestExpandedBlock": stats.get("largestExpandedBlock"),
        "largestIdGroup": stats.get("largestIdGroup"),
        "erStepDurationS": er_step_s,
        "erPreflight": pre_value,
        "erPreflightLines": len(pre) if history_why is None else None,
        "erPreflightVersions": list(dict.fromkeys(p["version"] for p in pre)) if history_why is None else None,
        "erPreflightConsistentWithVersionCoefficients": consistent,
        "erPreflightUnknownVersions": unknown_versions if history_why is None else None,
        "erPreflightMalformedVersions": malformed_versions if history_why is None else None,
        "erPreflightVersionPolicy": (f"each line is read by its version token; {known} are known and their liveFloor and "
                                     "recommendedXmx are recomputed with that version's coefficients; a line with "
                                     "another token, or a known token with another format, is not interpreted"),
        "erResources": res[-1] if res else f"not collected: {history_why}" if history_why is not None else
        f"not collected: no entity-resolution: resources line {where}",
        "erPreflightAgreesWithHadoopCounters": agree,
        "exportRecordsDeclaredEquivalent": export_total,
        "exportDatasetsMissing": missing_ds,
        "exportNote": ("the five datasets embed-enqueue opens (" + ", ".join(EXPORT_DATASETS) + "), recordCount summed from "
                       "spark-run-report.json; the Spark exporter checks that the load export holds the Parquet count, so "
                       "this equals embed-enqueue details.exportRecordsDeclared, which is not itself a raw file"),
        "notCollected": ["embeddingSelection.* (RAG run manifest)", "loader storeCalls (loader task output)"],
    }
    if summary.get("kind") != "pipeline-baseline":
        return

    def scaled(v, f):
        return v * f if isinstance(v, int) else None
    refused = None
    if unknown_versions:
        refused = (f"refused: this run's ER memory preflight line names {', '.join(unknown_versions)}, unknown to "
                   f"{GENERATOR_VERSION} (it knows {known}), so the ER code is newer than this mirror and a projection "
                   f"through {ER_PREFLIGHT_CURRENT} would be a guess. Update derive.py first")
    lin = quad = measured = None
    if refused is None:
        lin = er_preflight_estimate(scaled(candidates, BURST_INPUT_FACTOR), scaled(mentions, BURST_INPUT_FACTOR),
                                    ER_BURST_HEAP_BYTES)
        quad = er_preflight_estimate(scaled(candidates, BURST_INPUT_FACTOR ** 2), scaled(mentions, BURST_INPUT_FACTOR),
                                     ER_BURST_HEAP_BYTES)
        measured = er_preflight_estimate(candidates, mentions, None)
    export_proj = scaled(export_total, BURST_INPUT_FACTOR)
    export_fits = export_proj <= BURST_EXPORT_MAX_RECORDS if export_proj is not None else None
    er_ok = (lin["verdict"] == "OK") if lin is not None else None
    met = None if er_ok is None or export_fits is None else (er_ok and export_fits)
    per_candidate, per_mention, headroom = ER_PREFLIGHT_COEFFICIENTS[ER_PREFLIGHT_CURRENT]
    summary["burstProjection"] = {
        "rule": ("decision-08: project the 50K candidates and mentions from this 10K run through "
                 f"{ER_PREFLIGHT_CURRENT} (the preflight the next run's ER applies, whatever version this run's own line "
                 "names, and whatever heap this run used) and run the 50K input only when the linear projection "
                 "is OK at the 50K ER heap of 12 GiB (recommended -Xmx at most 12 GiB; since Phase 15 work order 22 a "
                 "12 GiB heap needs a primary node larger than m5.xlarge, a separate plan and cost approval), and only "
                 "when 5 x the export record total is at most 2,500,000 (agent-report-24). Computed from raw counters; "
                 "the human decides"),
        "preflightVersion": ER_PREFLIGHT_CURRENT,
        "preflightCoefficients": {"liveBytesPerCandidate": per_candidate, "liveBytesPerMention": per_mention,
                                  "gcHeadroom": headroom},
        "runPreflightVersions": list(dict.fromkeys(p["version"] for p in pre)) if history_why is None else None,
        "runPreflightVersionCheck": ("done: a line naming an unknown version refuses the projection" if history_why is None
                                     else f"not done (v11): {history_why}; a newer ER preflight version would not be seen"),
        "projectionRefused": refused,
        "inputFactor": BURST_INPUT_FACTOR,
        "heapBytes": ER_BURST_HEAP_BYTES,
        "measured10k": measured,
        "linear": lin,
        "quadraticSensitivity": quad,
        "quadraticNote": ("candidates x 25, mentions x 5: every bounded block grows 5x and none crosses the block-size "
                          "cap. A sensitivity, not the decision rule; a block that crosses the cap yields no candidates "
                          "(lost recall, oversizeBlockMemberShare rises), so neither factor is a bound"),
        "erStepDurationS": er_step_s,
        "erStepDurationProjectedLinearS": rnd(er_step_s * BURST_INPUT_FACTOR) if er_step_s is not None else None,
        "erStepDurationProjectedQuadraticS": rnd(er_step_s * BURST_INPUT_FACTOR ** 2) if er_step_s is not None else None,
        "erStepDurationNote": ("ER time is about linear in candidates (agent-report-22: 0.27-0.51 ms per candidate); "
                               "compare with emr_stage_timeout_minutes of the approved 50K plan (infra-engineer)"),
        "exportRecordsDeclared10k": export_total,
        "exportRecordsProjected": export_proj,
        "exportMaxRecordsBurst": BURST_EXPORT_MAX_RECORDS,
        "exportFitsBurstLimit": export_fits,
        "linearVerdictOk": er_ok,
        "allConditionsMet": met,
    }


def paired(a: dict, b: dict):
    """Paired-series rule (Phase 15 repair 02, M3): (sorted timestamps at which BOTH series have a datapoint,
    number of timestamps at which only one of them has). A sum or ratio of two series is computed only at the
    first; the second are skipped and counted, never filled with 0."""
    both = sorted(set(a) & set(b))
    return both, len(set(a) ^ set(b))


def derive_emr(out: Outputs, files, cw, usd_rate, summary, rec=None):
    by = cw_by_label(cw)
    series = {m: (by.get(f"emr {m}") or {}).get("points", []) for m in CAPACITY_METRICS}
    stamps = sorted({t for pts in series.values() for t, _ in pts})
    lookup = {m: dict(p) for m, p in series.items()}
    cw_why = unavailable(files, "cloudwatch.json") if cw is None else None
    if cw_why is not None:
        out.omit("capacity.csv", cw_why)
    else:
        out.csv("capacity.csv", ["timestamp_utc"] + CAPACITY_METRICS,
                [[iso(t)] + [lookup[m].get(t) for m in CAPACITY_METRICS] for t in stamps])

    cluster_doc = load_data(files, "emr-cluster.json")
    cluster = (cluster_doc.get("Cluster") if isinstance(cluster_doc, dict) else None) or {}
    tl = (cluster.get("Status") or {}).get("Timeline") or {}
    c0, c_ready, c1 = parse_time(tl.get("CreationDateTime")), parse_time(tl.get("ReadyDateTime")), parse_time(tl.get("EndDateTime"))

    events = []
    for m in ("TotalNodesRequested", "TotalNodesRunning", "CoreNodesRunning", "TaskNodesRunning", "TotalUnitsRequested",
              "TotalUnitsRunning"):
        events += scale_events(series[m], m)
    events.sort(key=lambda e: (e["t"], e["metric"]))
    rows = [[iso(e["t"]), "managed-capacity-change", e["metric"], e["from"], e["to"], e["delta"], e["direction"]] for e in events]
    if c1 is not None:
        last_running = series["TotalNodesRunning"][-1][1] if series["TotalNodesRunning"] else None
        rows.append([iso(c1), "termination", "cluster EndDateTime", last_running, 0, None, "released at termination"])
    if cw_why is not None:
        # v11: without the export the managed capacity changes are unknown; a table holding only the termination row
        # would read as "no managed scaling".
        out.omit("scale_events.csv", cw_why)
    else:
        out.csv("scale_events.csv", ["timestamp_utc", "event_type", "metric", "from", "to", "delta", "direction"], rows)

    # v11 (review-report-32 finding 1): without a readable list of steps the step counts are missing, not 0.
    steps_doc = load_data(files, "emr-steps.json")
    steps = steps_doc.get("Steps") if isinstance(steps_doc, dict) else None
    steps_why = None
    if not isinstance(steps, list):
        steps_why = (unavailable(files, "emr-steps.json") if steps_doc is None
                     else "emr-steps.json has no Steps list; not interpreted")
        steps = []
    step_rows = []
    for s in steps:
        st = s.get("Status") or {}
        stl = st.get("Timeline") or {}
        a, b = parse_time(stl.get("StartDateTime")), parse_time(stl.get("EndDateTime"))
        step_rows.append([s.get("Name", ""), st.get("State", ""), iso(a), iso(b),
                          rnd(b - a) if a is not None and b is not None else None,
                          str((st.get("FailureDetails") or {}).get("Reason", ""))[:200]])
    step_rows.sort(key=lambda r: (r[2], r[0]))
    if steps_why is not None:
        out.omit("emr_steps.csv", steps_why)
        step_rows = None
    else:
        out.csv("emr_steps.csv", ["name", "state", "start_utc", "end_utc", "duration_s", "failure_reason"], step_rows)

    # v11: emr-instance-groups.json is the ListInstanceGroups response shape; from Phase 15 work order 95 the runner
    # copies it from emr-cluster.json Cluster.InstanceGroups and adds a "Source" object, an ordinary data key.
    groups_doc = load_data(files, "emr-instance-groups.json")
    groups = (groups_doc or {}).get("InstanceGroups") or []
    g_rows = sorted([[g.get("Name", ""), g.get("InstanceGroupType", ""), g.get("Market", ""), g.get("InstanceType", ""),
                      g.get("RequestedInstanceCount"), g.get("RunningInstanceCount")] for g in groups])
    if groups_doc is None:
        out.omit("emr_instance_groups.csv", unavailable(files, "emr-instance-groups.json"))
    else:
        out.csv("emr_instance_groups.csv", ["name", "role", "market", "instance_type", "requested_at_collection",
                                            "running_at_collection"], g_rows)
    limits = ((load_data(files, "emr-managed-scaling.json") or {}).get("ManagedScalingPolicy") or {}).get("ComputeLimits")

    inst_rows, inst_events, inst_stats = emr_instance_rows(files, c_ready, c1)
    if inst_rows is None:
        why = unavailable(files, "emr-instances.json")
        out.omit("emr_instances.csv", why)
        out.omit("emr_instance_events.csv", why)
    else:
        # role, added_after_cluster_ready and removed_before_termination are empty cells when the roles are unknown.
        out.csv("emr_instances.csv", ["instance_id", "role", "instance_type", "market", "state", "state_change_code",
                                      "state_change_message", "created_utc", "ready_utc", "ended_utc", "lifetime_s",
                                      "added_after_cluster_ready", "removed_before_termination"],
                [[x["id"], x["role"], x["type"], x["market"], x["state"], x["code"], x["message"], iso(x["created"]),
                  iso(x["ready"]), iso(x["ended"]),
                  rnd(x["ended"] - x["created"]) if x["ended"] is not None and x["created"] is not None else None,
                  x["added"], x["removed"]] for x in inst_rows])
        if inst_events is None:
            # v11 (review-report-32 finding 5): an empty CORE/TASK event table would read as "no workers".
            out.omit("emr_instance_events.csv", inst_stats["rolesUnknown"])
        else:
            out.csv("emr_instance_events.csv", ["timestamp_utc", "event", "core_task_instances_after"], inst_events)

    # Cost estimate.
    cost = {"usdPerInstanceHour": usd_rate, "basis": "infra/terraform/README.md toggle table: m5.xlarge EC2 USD 0.192 + EMR USD 0.048 per hour; EBS not included; estimate, not a bill"}
    if c0 is not None and c1 is not None:
        life_h = (c1 - c0) / 3600.0
        core = dict(series["CoreNodesRunning"])
        task = dict(series["TaskNodesRunning"])
        period = (by.get("emr CoreNodesRunning") or {}).get("period") or 300
        worker_s = 0.0
        both, skipped = paired(core, task)
        life_s = c1 - c0
        covered_s = fraction = omits = None
        if both:
            spans = []
            for t in both:
                n = core[t] + task[t]
                lo, hi = max(t, c0), min(t + period, c1)
                overlap = max(0.0, hi - lo)
                worker_s += n * overlap
                if overlap > 0:
                    spans.append((lo, hi))
            # Review-report-03 N2: the part of the cluster lifetime that the paired periods cover (union of the
            # clipped periods), so periods with no datapoint in either series (for example before EMR publishes) are
            # reported as omitted, not only the periods where one series is missing.
            covered_s = 0.0
            cur_lo = cur_hi = None
            for lo, hi in sorted(spans):
                if cur_hi is None or lo > cur_hi:
                    if cur_hi is not None:
                        covered_s += cur_hi - cur_lo
                    cur_lo, cur_hi = lo, hi
                else:
                    cur_hi = max(cur_hi, hi)
            if cur_hi is not None:
                covered_s += cur_hi - cur_lo
            fraction = covered_s / life_s if life_s > 0 else None
            omits = skipped > 0 or covered_s + 1e-6 < life_s
            method = ("primary x lifetime + integral of CoreNodesRunning + TaskNodesRunning (CloudWatch Maximum per "
                      "period, each datapoint held for its whole period, clipped to the cluster lifetime) over the "
                      "timestamps where both series have a datapoint. A timestamp with only one of them is skipped, and a "
                      "period with no datapoint in either series is not covered; either omits that period "
                      "(integralOmitsPeriods, integralCoveredSeconds). Each term is the period's Maximum, which can "
                      "overstate the node-seconds within the period, so when periods are omitted the result is lower "
                      "only than this Maximum-per-period integral over the full lifetime; it is not a bound on the real "
                      "worker-hours or cost")
        elif groups_doc is not None:
            req = sum((g.get("RequestedInstanceCount") or 0) for g in groups if g.get("InstanceGroupType") in ("CORE", "TASK"))
            worker_s = req * (c1 - c0)
            method = ("fallback: primary x lifetime + requested CORE/TASK count at collection x lifetime ("
                      + ("no CloudWatch node series" if not (core or task) else
                         "no timestamp at which both CoreNodesRunning and TaskNodesRunning have a datapoint") + ")")
        else:
            # v11: the fallback needs the requested CORE/TASK count; without a readable emr-instance-groups.json the
            # worker term is unknown, so the estimate is missing, never primary-only (a worker count of 0).
            worker_s = None
            method = ("not computable: " + ("no CloudWatch node series" if not (core or task) else
                                            "no timestamp at which both CoreNodesRunning and TaskNodesRunning have a "
                                            "datapoint") + ", and the requested CORE/TASK count fallback has no data ("
                      + unavailable(files, "emr-instance-groups.json") + ")")
        inst_h = life_h + worker_s / 3600.0 if worker_s is not None else None
        # v11 (review-report-33 finding 1): without a usable export there are no series to pair, so the paired and
        # skipped timestamp counts are unknown (null with the reason), not 0, as for C's backlog counts.
        cost.update({"method": method, "clusterLifetimeH": rnd(life_h, 4), "instanceHours": rnd(inst_h, 4),
                     "pairedTimestamps": len(both) if cw_why is None else None,
                     "timestampsSkippedOneSeriesMissing": skipped if cw_why is None else None,
                     **({"pairedTimestampsUnavailable": cw_why} if cw_why is not None else {}),
                     "clusterLifetimeSeconds": rnd(life_s, 3),
                     "integralCoveredSeconds": rnd(covered_s, 3) if covered_s is not None else None,
                     "integralCoverageFraction": rnd(fraction, 4) if fraction is not None else None,
                     "integralOmitsPeriods": omits,
                     "integralBoundNote": (
                         "relative to the Maximum-per-period integral over the full lifetime, not to the real worker-hours"
                         if both else "not applicable: labelled fallback (requested count at collection x lifetime)"
                         if worker_s is not None else "not applicable: not computable"),
                     "estimatedUsd": rnd(inst_h * usd_rate, 4) if inst_h is not None else None,
                     "normalizedInstanceHoursReported": cluster.get("NormalizedInstanceHours")})
    else:
        cost.update({"method": "not computable: " + ("emr-cluster.json has no creation or end time" if cluster_doc is not None
                                                     else unavailable(files, "emr-cluster.json")),
                     "estimatedUsd": None})
    if inst_rows:
        secs = sum(x["ended"] - x["created"] for x in inst_rows if x["ended"] is not None and x["created"] is not None)
        open_ended = sum(1 for x in inst_rows if x["ended"] is None)
        cost["instanceTimelineEstimate"] = {
            "method": "sum over every instance (primary included) of EndDateTime - CreationDateTime (emr-instances.json)",
            "instanceHours": rnd(secs / 3600.0, 4), "estimatedUsd": rnd(secs / 3600.0 * usd_rate, 4),
            "instancesWithoutEndTime": open_ended}
    out.json("cost_estimate.json", cost)

    plot = [(f"{m}", [(t, v) for t, v in series[m]]) for m in
            ("TotalNodesRequested", "TotalNodesRunning", "CoreNodesPending", "TaskNodesRunning", "ContainerPending")]
    if cw_why is not None:
        out.omit("capacity.svg", cw_why)
    else:
        out.text("capacity.svg", svg_chart("EMR capacity over time (CloudWatch AWS/ElasticMapReduce, Maximum)", "time",
                                           "nodes / containers", plot, step=True, markers=True))
    # Counted per series, never summed across correlated series (one node joining moves
    # TotalNodesRunning and CoreNodesRunning together). Provisioned capacity is TotalNodesRunning,
    # or CoreNodesRunning + TaskNodesRunning (at the timestamps where both have a datapoint) when that
    # series is empty; requested capacity is
    # TotalNodesRequested.
    prov_skipped = None
    if series["TotalNodesRunning"]:
        prov_metric, prov_points = "TotalNodesRunning", series["TotalNodesRunning"]
    else:
        core_d, task_d = dict(series["CoreNodesRunning"]), dict(series["TaskNodesRunning"])
        prov_metric = "CoreNodesRunning+TaskNodesRunning"
        prov_both, prov_skipped = paired(core_d, task_d)
        prov_points = [(t, core_d[t] + task_d[t]) for t in prov_both]
    prov = scale_events(prov_points, prov_metric)
    req = scale_events(series["TotalNodesRequested"], "TotalNodesRequested")
    outs = [e for e in prov if e["direction"] == "scale-out"]
    ins = [e for e in prov if e["direction"] == "scale-in"]
    summary["emr"] = {
        "clusterId": cluster.get("Id"), "clusterState": (cluster.get("Status") or {}).get("State"),
        "stateChangeReason": ((cluster.get("Status") or {}).get("StateChangeReason") or {}).get("Message"),
        "createdUtc": iso(c0), "readyUtc": iso(c_ready), "endedUtc": iso(c1),
        "managedScalingComputeLimits": limits,
        "maxTotalNodesRequested": max((v for _, v in series["TotalNodesRequested"]), default=None),
        "maxTotalNodesRunning": max((v for _, v in series["TotalNodesRunning"]), default=None),
        "maxContainerPending": max((v for _, v in series["ContainerPending"]), default=None),
        "provisionedSeries": prov_metric,
        # v11 (review-report-33 finding 1): null without a usable export (reason in pairedSeriesUnavailable), not 0.
        "provisionedTimestampsSkippedOneSeriesMissing": prov_skipped if cw_why is None else None,
        # v11: an event count needs datapoints; with none in the series the count is missing, not 0.
        "scaleOutEventsProvisioned": len(outs) if prov_points else None,
        "scaleInEventsProvisioned": len(ins) if prov_points else None,
        "scaleOutEventsRequested": sum(1 for e in req if e["direction"] == "scale-out")
        if series["TotalNodesRequested"] else None,
        "scaleInEventsRequested": sum(1 for e in req if e["direction"] == "scale-in")
        if series["TotalNodesRequested"] else None,
        "firstScaleOutUtc": iso(outs[0]["t"]) if outs else "", "firstScaleInUtc": iso(ins[0]["t"]) if ins else "",
        "scaleEventResolutionS": (by.get("emr TotalNodesRunning") or by.get("emr CoreNodesRunning") or {}).get("period"),
        "steps": len(step_rows) if step_rows is not None else None,
        "failedSteps": sum(1 for r in step_rows if r[1] not in ("COMPLETED",)) if step_rows is not None else None,
        **({"stepsUnavailable": steps_why} if steps_why is not None else {}),
        "estimatedUsd": cost.get("estimatedUsd"),
        "estimatedUsdInstanceTimeline": (cost.get("instanceTimelineEstimate") or {}).get("estimatedUsd"),
        "costIntegralTimestampsSkippedOneSeriesMissing": cost.get("timestampsSkippedOneSeriesMissing"),
        "costIntegralCoverageFraction": cost.get("integralCoverageFraction"),
        "costIntegralOmitsPeriods": cost.get("integralOmitsPeriods"),
        **({"pairedSeriesUnavailable": cw_why} if cw_why is not None else {}),
        "instances": inst_stats if inst_stats is not None else unavailable(files, "emr-instances.json"),
        "instanceGroupsSource": instance_groups_source(files, groups_doc),
    }
    derive_job_counters(out, files, summary, rec)
    derive_job_index(out, files, summary, rec or {})
    shuffle_statement(files, summary)
    if summary.get("kind") == "pipeline-baseline":
        capacity_used(files, summary)
    derive_scale_inputs(out, files, summary, step_rows)
    jc = summary["jobCounters"]
    # v12: with a job index the finished map and reduce counts are recovered from the file names (a separate source),
    # so only the rest of the MapReduce job data is listed as not collected.
    mr_missing = ("MapReduce shuffle bytes, launched/failed/killed task counts and JobCounter/TaskCounter totals "
                  "(finished map and reduce counts are recovered from the job-history file names: mapreduceJobIndex)"
                  if summary["mapreduceJobIndex"]["jobs"] else "MapReduce task counts and shuffle bytes")
    summary["emr"]["notCollected"] = (
        [x for x, ok in ((mr_missing, jc["mapreduce"] == "available"),
                         ("part of the MapReduce job history (jobCounters.mapreduceJobHistory)",
                          jc["mapreduce"] != "available" or jc["mapreduceJobHistory"]["totalsComplete"] is not False),
                         ("Hadoop sub-stage record counts", jc["hadoop"] == "available")) if not ok]
        + ["Spark task counts and shuffle bytes"])


# ---------------------------------------------------------------------------------------------
# Kind C: embedding backlog
# ---------------------------------------------------------------------------------------------
def derive_embedding(out: Outputs, files, cw, intervals, summary):
    by = cw_by_label(cw)
    queues = sorted({lab.split(" ")[1] for lab in by if lab.startswith("sqs ")})
    main = next((q for q in queues if "embedding" in q and not q.endswith("-dlq")), None)
    dlq = next((q for q in queues if "embedding" in q and q.endswith("-dlq")), None)

    def pts(q, m):
        return dict((by.get(f"sqs {q} {m}") or {}).get("points", [])) if q else {}

    vis, inflight = pts(main, "ApproximateNumberOfMessagesVisible"), pts(main, "ApproximateNumberOfMessagesNotVisible")
    sent, recv, dele = pts(main, "NumberOfMessagesSent"), pts(main, "NumberOfMessagesReceived"), pts(main, "NumberOfMessagesDeleted")
    dlqv = pts(dlq, "ApproximateNumberOfMessagesVisible")
    tasks = dict((by.get("ecs family embed-work TaskCount") or {}).get("points", []))
    # v11 (review-report-32 finding 1): intervals is None when the execution history gives no data; the embed-work
    # sessions are then unknown, so their counts, seconds and the active-session column are missing, never 0.
    history_why = (summary.get("execution") or {}).get("historyUnavailable") if intervals is None else None
    sessions = [r for r in intervals if r["state"] == "EmbedWork"] if intervals is not None else None
    enqueue = [r for r in intervals if r["state"] == "EmbedEnqueue"] if intervals is not None else None
    cw_why = summary["cloudwatch"].get("unavailable") if cw is None else None

    def active(t, period):
        if sessions is None:
            return None
        return sum(1 for s in sessions if s["entered"] is not None and s["entered"] < t + period
                   and (s["exited"] is None or s["exited"] > t))

    period = (by.get(f"sqs {main} ApproximateNumberOfMessagesVisible") or {}).get("period") or 60
    stamps = sorted(set(vis) | set(inflight) | set(sent) | set(recv) | set(dele) | set(dlqv) | set(tasks))
    rows = []
    for t in stamps:
        backlog = vis[t] + inflight[t] if (t in vis and t in inflight) else None  # paired-series rule
        rows.append([iso(t), vis.get(t), inflight.get(t), backlog, sent.get(t), recv.get(t), dele.get(t), dlqv.get(t),
                     tasks.get(t), active(t, period)])
    if cw_why is not None:
        out.omit("queue_timeline.csv", cw_why)
    else:
        out.csv("queue_timeline.csv", ["timestamp_utc", "visible", "in_flight", "backlog", "sent", "received", "deleted",
                                       "dlq_visible", "embed_work_task_count_ci", "embed_work_sessions_active_history"],
                rows)
    if sessions is None:
        out.omit("embed_sessions.csv", history_why)
    else:
        s_rows = []
        for i, s in enumerate(sessions):
            s_rows.append([i + 1, iso(s["entered"]), iso(s["exited"]),
                           rnd(s["exited"] - s["entered"]) if s["exited"] is not None else None, s["attempts"]])
        out.csv("embed_sessions.csv", ["session", "entered_utc", "exited_utc", "duration_s", "ecs_task_attempts"], s_rows)

    first_sent = next((t for t in sorted(sent) if sent[t] > 0), None)
    # Backlog = Visible + NotVisible only where both have a datapoint: a missing in-flight count is not 0, so a
    # Visible = 0 alone never marks the queue drained (Phase 15 repair 02, M3).
    backlog_both, backlog_skipped = paired(vis, inflight)
    backlog_pts = [(t, vis[t] + inflight[t]) for t in backlog_both]
    peak = max(backlog_pts, key=lambda p: (p[1], -p[0]), default=None)
    drained = None
    if peak is not None and peak[1] > 0:
        drained = next((t for t, b in backlog_pts if t > peak[0] and b == 0), None)
    total = lambda d: sum(d.values()) if d else None  # noqa: E731
    sess_s = (sum(s["exited"] - s["entered"] for s in sessions if s["exited"] is not None and s["entered"] is not None)
              if sessions is not None else None)
    deleted_total = total(dele)
    received_total = total(recv)
    hist_drain = None
    if enqueue and sessions and enqueue[0]["exited"] is not None and sessions[-1]["exited"] is not None:
        hist_drain = sessions[-1]["exited"] - enqueue[0]["exited"]
    # v10: the embedding model's own call series. The runner requests AWS/Bedrock series for the embedding model only
    # when the deployment's embedding provider is bedrock (scripts/lib/metrics.sh sc_cw_set_embedding); with the voyage
    # provider (decision-14) no CloudWatch series exists for the model calls, so their rate and throttles are not raw
    # data of this experiment. The absence is stated, never read as 0 calls or 0 throttles.
    model_labels = sorted(lab for lab in by if lab.startswith("bedrock embedding "))
    model_invocations = total(dict((by.get("bedrock embedding Invocations") or {}).get("points", [])))
    model_throttles = total(dict((by.get("bedrock embedding InvocationThrottles") or {}).get("points", [])))
    if model_labels:
        model_note = ("AWS/Bedrock series of the embedding model are in the export (provider bedrock); the Sums are "
                      "per model ID for the whole account in the metric window, and empty when the series has no datapoint")
    else:
        model_note = ("no AWS/Bedrock embedding series in the export: the runner requests them only for the bedrock "
                      "provider, and a non-Bedrock provider (voyage, decision-14) publishes none, so the model calls, "
                      "throttles and tokens are not measured here (they are in the embed-work session summaries of the "
                      "pipeline-run evidence, which are not raw files of this experiment)")
    summary["embedding"] = {
        "queue": main, "deadLetterQueue": dlq,
        "messagesSent": total(sent), "messagesReceived": received_total, "messagesDeleted": deleted_total,
        "redeliveriesReceivedMinusDeleted": (received_total - deleted_total) if received_total is not None and deleted_total is not None else None,
        "peakBacklog": peak[1] if peak else None, "peakBacklogUtc": iso(peak[0]) if peak else "",
        "backlogPairedTimestamps": len(backlog_both) if cw_why is None else None,
        "backlogTimestampsSkippedOneSeriesMissing": backlog_skipped if cw_why is None else None,
        "firstSentUtc": iso(first_sent), "drainedUtc": iso(drained),
        "drainTimeS_cloudwatch": rnd(drained - first_sent) if drained is not None and first_sent is not None else None,
        "drainTimeS_history_enqueueExit_to_lastSessionExit": rnd(hist_drain) if hist_drain is not None else None,
        "embedWorkSessions": len(sessions) if sessions is not None else None,
        "sessionReruns": max(0, len(sessions) - 1) if sessions is not None else None,
        "embedWorkActiveSeconds": rnd(sess_s),
        **({"embedWorkSessionsUnavailable": history_why} if sessions is None else {}),
        "throughputMessagesPerActiveSecond": rnd(deleted_total / sess_s, 4) if deleted_total and sess_s else None,
        "maxDeadLetterVisible": max(dlqv.values()) if dlqv else None,
        "maxEmbedWorkTaskCountCi": max(tasks.values()) if tasks else None,
        "scalingPolicy": "none deployed: embed-work runs as sequential Step Functions RunTask sessions (task count 0 or 1)",
        "embeddingModelSeries": model_labels,
        "embeddingModelInvocations": model_invocations,
        "embeddingModelThrottles": model_throttles,
        "embeddingModelCallsNote": model_note,
    }
    if cw_why is not None:
        out.omit("queue.svg", cw_why)
        return
    out.text("queue.svg", svg_chart(f"Embedding queue {main or '(none)'} and embed-work sessions", "time", "messages / tasks", [
        ("visible", sorted(vis.items())), ("in flight", sorted(inflight.items())), ("deleted per period", sorted(dele.items())),
        ("dead-letter visible", sorted(dlqv.items())),
        ("embed-work sessions active", [(t, active(t, period)) for t in stamps] if sessions is not None else []),
    ], step=True, markers=True))


# ---------------------------------------------------------------------------------------------
# Kind D: query load
# ---------------------------------------------------------------------------------------------
def csv_rows(f, name):
    """csv.reader rows; a csv.Error (for example a field above the size limit) is a refusal, not a traceback (v11)."""
    reader = csv.reader(f)
    while True:
        try:
            row = next(reader)
        except StopIteration:
            return
        except csv.Error as e:
            raise DeriveError(f"{name} is not valid CSV: line {reader.line_num}: {e}") from e
        yield row


def load_requests(files):
    """(rows, format) of requests.csv. The header must be exactly the 9-column (before Phase 15 repair 01) or
    the 11-column format; every line must have the header's field count. A 9-column row has abstained None.
    v11 (review-report-32 finding 1): rows is None when requests.csv is absent or unreadable, so that every request
    count is missing, never 0. A readable file with only its header is a measured run of 0 requests."""
    if "requests.csv" not in files:
        return None, {"format": "absent", "columns": None, "abstentionRecorded": False,
                      "description": "requests.csv is not in the raw results; every request count is missing, not 0"}
    if raw_problem(files, "requests.csv"):
        return None, {"format": "unreadable", "columns": None, "abstentionRecorded": False,
                      "description": f"requests.csv is unreadable ({raw_problem(files, 'requests.csv')}); see Collection "
                                     "errors; every request count is missing, not 0"}
    rows = []
    with open(files["requests.csv"]["abs"], "r", encoding="utf-8", newline="") as f:
        reader = csv_rows(f, "requests.csv")
        header = next(reader, None)
        if header == REQUESTS_V2_COLUMNS:
            fmt = {"format": "requests-csv-11-columns", "columns": 11, "abstentionRecorded": True,
                   "description": "11 columns (Phase 15 repair 01): abstained and abstention_code per request"}
        elif header == REQUESTS_V1_COLUMNS:
            fmt = {"format": "requests-csv-9-columns", "columns": 9, "abstentionRecorded": False,
                   "description": "9 columns (a runner older than Phase 15 repair 01): no abstained field, so answers and "
                                  "abstentions cannot be separated; ok counts and ok latencies include abstentions"}
        else:
            raise DeriveError(f"requests.csv header is neither the 9-column nor the 11-column format: {header}")
        for n, cells in enumerate(reader, 2):
            if not cells:
                continue
            if len(cells) != len(header):
                raise DeriveError(f"requests.csv line {n} has {len(cells)} fields, the header has {len(header)}")
            r = dict(zip(header, cells))
            try:
                row = {
                    "level": int(r["level"]), "client": int(r["client"]), "seq": int(r["seq"]),
                    "start": int(r["start_epoch_ms"]) / 1000.0, "end": int(r["end_epoch_ms"]) / 1000.0,
                    "latency": int(r["latency_ms"]), "status": r["http_status"].strip(), "curl": int(r["curl_exit"]),
                    "qid": r["query_id_or_error"], "abstained": None, "code": "",
                }
            except ValueError as e:
                raise DeriveError(f"malformed requests.csv line {n}: {r}") from e
            if fmt["abstentionRecorded"]:
                a, code = r["abstained"], r["abstention_code"]
                if a == "true" and ABSTENTION_CODE_RE.fullmatch(code):
                    row["abstained"], row["code"] = True, code
                elif a == "false" and code == "":
                    row["abstained"] = False
                elif not (a == "" and code == ""):
                    raise DeriveError(f"malformed requests.csv line {n}: abstained {a!r} with abstention_code {code!r}")
            rows.append(row)
    return rows, fmt


def is_error(r):
    return not (r["status"].startswith("2") and r["curl"] == 0)


def outcome(r):
    """error, answered, abstained, or unknown (a 2xx reply without an abstained value)."""
    if is_error(r):
        return "error"
    if r["abstained"] is True:
        return "abstained"
    return "answered" if r["abstained"] is False else "unknown"


def runner_request_outcomes(reqs):
    """runIds.requestOutcomes recomputed with the runner's definitions (sc_experiment_request_outcomes): http200 is
    status 200 exactly, answered and abstained follow the abstained column whatever the status."""
    codes = {}
    for r in reqs:
        if r["abstained"] is True:
            codes[r["code"]] = codes.get(r["code"], 0) + 1
    return {"requests": len(reqs), "http200": sum(1 for r in reqs if r["status"] == "200"),
            "answered": sum(1 for r in reqs if r["abstained"] is False),
            "abstained": sum(1 for r in reqs if r["abstained"] is True),
            "abstentionCodes": dict(sorted(codes.items()))}


def bedrock_quotas(files, rec, ce_entries):
    """The applied Bedrock quotas recorded by the runner: bedrock-quotas.json first (sha256-checked), else
    resourceLimits.bedrockQuotas; or the reason they are missing."""
    limits = rec.get("resourceLimits") or {}
    rec_q = limits.get("bedrockQuotas") if "bedrockQuotas" in limits else None
    raw_q, status = None, None
    if raw_problem(files, "bedrock-quotas.json"):
        status = f"read failed: bedrock-quotas.json is unreadable ({raw_problem(files, 'bedrock-quotas.json')})"
    elif "bedrock-quotas.json" in files:
        doc = load_json(files["bedrock-quotas.json"]["abs"])
        if is_error_doc(doc):
            status = f"read failed: {str(doc['error'])[:200]}"
        else:
            raw_q = doc
    else:
        err = next((e["error"] for e in ce_entries if e.get("file") == "bedrock-quotas.json"), None)
        status = (f"not recorded: {err}" if err else
                  "not recorded: no bedrock-quotas.json (a runner older than Phase 15 repair 01)")

    def valid(q):
        return isinstance(q, list) and all(
            isinstance(e, dict) and isinstance(e.get("code"), str) and re.fullmatch(r"L-[0-9A-F]{8}", e["code"])
            and isinstance(e.get("value"), (int, float)) and not isinstance(e.get("value"), bool) for e in q)
    quotas, source = None, None
    if raw_q is not None:
        if valid(raw_q):
            quotas, source = raw_q, "bedrock-quotas.json"
        else:
            status = "bedrock-quotas.json is not a list of {code, name, value, unit, adjustable}"
    elif "bedrock-quotas.json" not in files and valid(rec_q):
        quotas, source = rec_q, "run-record.json resourceLimits.bedrockQuotas"
    if quotas is not None:
        status = "recorded" if quotas else "recorded: no quota code was configured"
    rows = [{k: e.get(k) for k in ("code", "name", "value", "unit", "adjustable")} for e in quotas or []]
    return {"status": status, "source": source, "quotas": rows,
            "rawFileAndRunRecordAgree": (raw_q == rec_q) if raw_q is not None and "bedrockQuotas" in limits else None}


def quotas_text(bq) -> str:
    if not bq["quotas"]:
        return bq["status"]
    return "; ".join(f"{q['code']} ({q.get('name') or 'no name'}) = {num(q['value'])}" for q in bq["quotas"]) + \
        f" [{bq['source']}]"


def task_level(v):
    return None if v is None else int(math.floor(v + 0.5))


def level_events(points):
    """[(t, from, to)] where the task level changes between consecutive datapoints."""
    ev, prev = [], None
    for t, v in points:
        lv = task_level(v)
        if prev is not None and lv != prev:
            ev.append((t, prev, lv))
        prev = lv
    return ev


def derive_scaling(out: Outputs, cw, reqs, rec, summary_ql, rates, exp_id=None):
    """ECS scale events, the per-target request rate and the scale-in tail of experiment D. reqs is None when
    requests.csv gives no data (v11): the load window and the client columns are then unknown, never 0. exp_id selects
    the synthesis design bound (v13, SYNTHESIS_FIRST_ATTEMPT_BOUNDS)."""
    by = cw_by_label(cw)
    run_ids = rec.get("runIds") or {}
    reqs_known = reqs is not None
    reqs = reqs if reqs_known else []
    load_start = min((r["start"] for r in reqs), default=None)
    load_end = max((r["end"] for r in reqs), default=None)

    def phase(t, period):
        if not reqs_known:
            return "unknown (requests.csv gives no data)"
        if load_start is None:
            return "no requests"
        if t + period <= load_start:
            return "before load"
        return "during load" if t <= load_end else "after load (tail)"

    ev_rows = []
    for lab in sorted(by):
        m = re.fullmatch(r"ecs (\S+) (DesiredTaskCount|RunningTaskCount)", lab)
        if not m:
            continue
        period = by[lab].get("period") or 60
        for t, a, b in level_events(by[lab]["points"]):
            ev_rows.append([iso(t), m.group(1), m.group(2), a, b, "scale-out" if b > a else "scale-in", phase(t, period)])
    ev_rows.sort(key=lambda r: (r[0], r[1], r[2]))
    cw_why = "cloudwatch.json gives no data (see summary.json cloudwatch.unavailable)" if cw is None else None
    if cw_why is not None:
        out.omit("ecs_scale_events.csv", cw_why)
    else:
        out.csv("ecs_scale_events.csv", ["timestamp_utc", "service", "metric", "from_tasks", "to_tasks", "direction",
                                         "phase"], ev_rows)

    auto = ((rec.get("resourceLimits") or {}).get("serviceAutoscaling") or {}).get("query-api") or {}
    target = auto.get("request_target")
    desired = (by.get("ecs query-api DesiredTaskCount") or {}).get("points", [])
    running = dict((by.get("ecs query-api RunningTaskCount") or {}).get("points", []))
    alb = by.get("alb query-api RequestCount") or {}
    period = alb.get("period") or 60
    # Paired-series rule (Phase 15 repair 02, M3): the per-target rate needs both an ALB datapoint and a
    # RunningTaskCount datapoint at the same minute. A missing task level, or level 0 (requests while no task
    # ran), leaves the rate and the above-target flag empty; such a minute is never counted as above target.
    alb_d = dict(alb.get("points", []))
    per_target = {}
    rows, above = [], []
    for t, n in alb.get("points", []):
        tasks = task_level(running.get(t))
        per = n / tasks if tasks else None
        per_target[t] = per
        hit = (per > target) if per is not None and isinstance(target, (int, float)) else None
        rows.append([iso(t), n, running.get(t), tasks, rnd(per, 3) if per is not None else None, hit])
        if hit:
            above.append(t)
    per_target_skipped = {
        "albWithoutRunningTaskCount": sum(1 for t in alb_d if t not in running),
        "runningTaskCountWithoutAlb": sum(1 for t in running if t not in alb_d),
        "runningTaskLevelZero": sum(1 for t in alb_d if t in running and task_level(running[t]) == 0),
    }
    if cw_why is not None:
        out.omit("requests_per_target.csv", cw_why)
    else:
        out.csv("requests_per_target.csv", ["minute_utc", "alb_request_count", "running_tasks_avg", "running_task_level",
                                            "requests_per_target", "above_request_target"], rows)
    # v11: "above target" is known only for a minute whose rate and target are known; with none, the counts are
    # missing, not 0.
    compared = sum(1 for t, n in alb.get("points", [])
                   if per_target.get(t) is not None and isinstance(target, (int, float)))
    longest, cur, prev = 0, 0, None
    for t in above:
        cur = cur + 1 if prev is not None and t - prev == period else 1
        longest, prev = max(longest, cur), t
    d_ev = level_events(desired)
    first_out = next((t for t, a, b in d_ev if b > a), None)
    first_in = next((t for t, a, b in d_ev if b < a and first_out is not None and t > first_out), None)
    r_ev = level_events(sorted(running.items()))
    run_out = next((t for t, a, b in r_ev if b > a), None)
    run_in = next((t for t, a, b in r_ev if b < a and run_out is not None and t > run_out), None)
    obs_end = parse_time(run_ids.get("observationEnd")) if run_ids.get("observationEnd") else None
    follows = auto.get("follows_load") if "follows_load" in auto else None
    summary_ql["scaling"] = {
        "service": "query-api",
        "autoscaling": auto or "no scalable target recorded in resourceLimits.serviceAutoscaling",
        "followsLoad": follows,
        "followsLoadNote": ("not recorded (service_autoscaling output older than Phase 15 repair 01)" if follows is None else
                            "true: request and CPU target-tracking policies, both with scale-in" if follows else
                            "false: min = max, no policy, so no scale event is expected"),
        "requestMetric": auto.get("request_metric"),
        "requestTargetPerTaskPerMinute": target,
        "loadStartUtc": iso(load_start), "loadEndUtc": iso(load_end),
        "scaleInTailSeconds": run_ids.get("scaleInTailSeconds"), "observationEndUtc": iso(obs_end),
        "periodsAboveRequestTarget": len(above) if compared else None,
        "longestConsecutivePeriodsAboveTarget": longest if compared else None,
        # v11 (review-report-33 finding 1): without a usable export no minute could be paired or skipped, so both are
        # null with the reason (perTargetPeriodsUnavailable), not 0, as for C's backlog counts.
        "perTargetPeriodsComputed": sum(1 for v in per_target.values() if v is not None) if cw_why is None else None,
        "perTargetPeriodsSkipped": per_target_skipped if cw_why is None else None,
        **({"perTargetPeriodsUnavailable": cw_why} if cw_why is not None else {}),
        "maxDesiredTaskLevel": max((task_level(v) for _, v in desired), default=None),
        "maxRunningTaskLevel": max((task_level(v) for v in running.values()), default=None),
        "firstScaleOutUtc_desired": iso(first_out), "firstScaleInAfterScaleOutUtc_desired": iso(first_in),
        "firstScaleOutUtc_running": iso(run_out), "firstScaleInAfterScaleOutUtc_running": iso(run_in),
        "scaleOutAfterLoadStartS": rnd(first_out - load_start) if first_out is not None and load_start is not None else None,
        "scaleInAfterLoadEndS": rnd(first_in - load_end) if first_in is not None and load_end is not None else None,
        "scaleInDuringLoad": (first_in <= load_end) if first_in is not None and load_end is not None else None,
        # v11: observed or not needs DesiredTaskCount datapoints; without any it is unknown, not false.
        "scaleOutObserved": first_out is not None if desired else None,
        "scaleInObserved": first_in is not None if desired else None,
        "resolutionS": (by.get("ecs query-api DesiredTaskCount") or {}).get("period"),
        "definitions": "task level = floor(Average + 0.5); per-target rate = ALB RequestCount / running task level, "
                       "only at minutes where both series have a datapoint and the level is not 0 (otherwise empty, "
                       "counted in perTargetPeriodsSkipped, never above target) "
                       "(approximates the policy metric requestMetric, which divides by healthy targets; the runner "
                       "exports RequestCount, not RequestCountPerTarget); delays at the metric period's resolution",
    }
    if cw_why is not None:
        out.omit("scaling.svg", cw_why)
    else:
        out.text("scaling.svg", svg_chart("query-api scaling: tasks and ALB requests per target per period", "time",
                                          "tasks ; requests per target", [
            ("desired tasks", desired), ("running tasks", sorted(running.items())),
            ("requests per target", [(t, v) for t, v in sorted(per_target.items()) if v is not None]),
            ("request target", [(t, float(target)) for t, _n in alb.get("points", [])]
             if isinstance(target, (int, float)) else []),
        ], step=True, markers=True))

    def total(metric):
        pts = (by.get(f"bedrock synthesis {metric}") or {}).get("points", [])
        return sum(v for _, v in pts) if pts else None
    tin, tout = total("InputTokenCount"), total("OutputTokenCount")
    usd = None
    if tin is not None and tout is not None:  # a missing token series is not 0 tokens
        usd = rnd(tin / 1e6 * rates[0] + tout / 1e6 * rates[1], 4)
    # Per period: ALB requests, client completions and the synthesis model's invocations and throttles, so the
    # minutes in which Bedrock throttled can be read beside the client latency (Phase 15 step 1c, quota L-CCA5DF70).
    def pts(label):
        return dict((by.get(label) or {}).get("points", []))
    inv_p, thr_p = pts("bedrock synthesis Invocations"), pts("bedrock synthesis InvocationThrottles")
    alb_p = dict(alb.get("points", []))
    client = {}
    for r in reqs:
        m = math.floor(r["end"] / period) * period
        client.setdefault(m, []).append(r)
    stamps = sorted(set(inv_p) | set(thr_p) | set(alb_p) | set(client))
    recorded = summary_ql.get("requestsCsv", {}).get("abstentionRecorded", False)

    def by_outcome(t, kind):
        rs = [r for r in client.get(t, []) if outcome(r) == kind]
        return rs if recorded else None
    if cw_why is not None and not reqs_known:
        out.omit("bedrock_per_minute.csv", f"{cw_why}; and requests.csv gives no data")
    else:
        # client_completed is empty (unknown), not 0, when requests.csv gives no data (v11).
        out.csv("bedrock_per_minute.csv", ["minute_utc", "alb_request_count", "client_completed", "client_p50_ms",
                                           "client_answered", "client_abstained", "client_answered_p50_ms",
                                           "bedrock_invocations", "bedrock_throttles"],
                [[iso(t), alb_p.get(t), len(client.get(t, [])) if reqs_known else None,
                  percentile([r["latency"] for r in client.get(t, [])], 50),
                  None if by_outcome(t, "answered") is None else len(by_outcome(t, "answered")),
                  None if by_outcome(t, "abstained") is None else len(by_outcome(t, "abstained")),
                  percentile([r["latency"] for r in by_outcome(t, "answered") or []], 50),
                  inv_p.get(t), thr_p.get(t)] for t in stamps])
    thr_total = total("InvocationThrottles")
    # Compared only at a 60 s period: a calendar-minute Sum above the bound shows the bound was passed, but a Sum at
    # or below it does not prove that every sliding 60 s window stayed within it.
    per_minute = bool(inv_p) and (by.get("bedrock synthesis Invocations") or {}).get("period") == 60
    bound = SYNTHESIS_FIRST_ATTEMPT_BOUNDS.get(exp_id)
    compared = per_minute and bound is not None
    above = sorted(t for t, v in inv_p.items() if v > bound) if compared else None
    summary_ql["bedrockSynthesis"] = {
        "invocations": total("Invocations"), "inputTokens": tin, "outputTokens": tout,
        "throttles": thr_total, "clientErrors": total("InvocationClientErrors"),
        "serverErrors": total("InvocationServerErrors"),
        "maxInvocationsPerPeriod": rnd(max(inv_p.values(), default=None)),
        "maxThrottlesPerPeriod": rnd(max(thr_p.values(), default=None)),
        "firstAttemptBoundPerMinute": bound,
        "firstAttemptBoundExperiment": exp_id,
        "maxInvocationsPerMinute": rnd(max(inv_p.values())) if per_minute else None,
        "minutesAboveFirstAttemptBound": len(above) if compared else None,
        "minutesAboveFirstAttemptBoundUtc": [iso(t) for t in above] if compared else None,
        "firstAttemptBoundNote": (
            f"{exp_id} design: at most {bound} first synthesis attempts per minute; retries of attempts rejected or "
            "failed fast can add more. Compared with the calendar-minute Invocations Sum (null unless the series has "
            f"60 s periods); a minute at or below {bound} does not prove every sliding 60 s window was. Throttled "
            "attempts are counted in InvocationThrottles" if bound is not None else
            f"no design bound is registered for {exp_id} (SYNTHESIS_FIRST_ATTEMPT_BOUNDS), so no minute is compared; "
            "maxInvocationsPerMinute is still reported"),
        "periodsWithThrottles": (sum(1 for v in thr_p.values() if v > 0) if thr_p else None),
        "latencyAverageMaxMs": max((v for _, v in (by.get("bedrock synthesis InvocationLatency average") or {}).get("points", [])), default=None),
        "latencyP95MaxMs": max((v for _, v in (by.get("bedrock synthesis InvocationLatency p95") or {}).get("points", [])), default=None),
        "usdPerMillionInputTokens": rates[0], "usdPerMillionOutputTokens": rates[1], "estimatedUsd": usd,
        "scope": "AWS/Bedrock per model ID for the whole account in the metric window (other callers count too); "
                 "an estimate at the given list prices, not a bill",
    }


def derive_query_load(out: Outputs, files, cw, summary, rec=None, rates=(DEFAULT_USD_PER_M_INPUT, DEFAULT_USD_PER_M_OUTPUT)):
    rec = rec or {}
    reqs_or_none, fmt = load_requests(files)
    # v11 (review-report-32 finding 1): without a readable requests.csv every request count is missing, never 0, and
    # the tables built only from requests are omitted with the reason.
    reqs_why = None if reqs_or_none is not None else fmt["description"]
    reqs = reqs_or_none if reqs_or_none is not None else []
    recorded = fmt["abstentionRecorded"]
    levels_doc = load_data(files, "levels.json")
    if levels_doc is not None and not (isinstance(levels_doc, list) and all(
            isinstance(l, dict) and {"level", "start", "end"} <= set(l) for l in levels_doc)):
        raise DeriveError("levels.json is not a list of {level, start, end} objects")
    try:
        level_windows = {int(l["level"]): (parse_time(l["start"]), parse_time(l["end"])) for l in levels_doc or []}
    except (TypeError, ValueError) as e:
        raise DeriveError(f"levels.json has a malformed level entry: {e}") from e
    levels = sorted({r["level"] for r in reqs} | set(level_windows))
    rows, status_rows, code_rows, per_level = [], [], [], []
    for lv in levels:
        rs = [r for r in reqs if r["level"] == lv]
        lat = [r["latency"] for r in rs]
        ok = [r for r in rs if not is_error(r)]
        err = [r for r in rs if is_error(r)]
        ans = [r for r in rs if outcome(r) == "answered"]
        abst = [r for r in rs if outcome(r) == "abstained"]
        unknown = [r for r in rs if outcome(r) == "unknown"]
        dur = (max(r["end"] for r in rs) - min(r["start"] for r in rs)) if rs else None

        def rate(n):
            return (n / dur) if rs and dur and dur > 0 else None
        ok_lat = [r["latency"] for r in ok]
        ans_lat = [r["latency"] for r in ans]
        abst_lat = [r["latency"] for r in abst]
        codes = {}
        for r in abst:
            codes[r["code"]] = codes.get(r["code"], 0) + 1
        row = {
            "level": lv, "requests": len(rs), "ok": len(ok), "errors": len(err),
            "http4xx": sum(1 for r in rs if r["status"].startswith("4")),
            "http5xx": sum(1 for r in rs if r["status"].startswith("5")),
            "transport": sum(1 for r in rs if r["status"] == "000" or r["curl"] != 0),
            "errorRate": (len(err) / len(rs)) if rs else None,
            "p50": percentile(lat, 50), "p95": percentile(lat, 95), "p99": percentile(lat, 99),
            "mean": (sum(lat) / len(lat)) if lat else None, "max": max(lat) if lat else None,
            "okP50": percentile(ok_lat, 50), "okP95": percentile(ok_lat, 95),
            # Missing, never 0, when requests.csv has no abstained column.
            "answered": len(ans) if recorded else None, "abstained": len(abst) if recorded else None,
            "outcomeUnknown": len(unknown),
            "answeredP50": percentile(ans_lat, 50), "answeredP95": percentile(ans_lat, 95),
            "answeredP99": percentile(ans_lat, 99),
            "abstainedP50": percentile(abst_lat, 50), "abstainedP95": percentile(abst_lat, 95),
            "abstentionCodes": dict(sorted(codes.items())) if recorded else None,
            "durationS": dur, "throughputRps": rate(len(rs)),
            "answeredThroughputRps": rate(len(ans)) if recorded else None,
            "abstainedThroughputRps": rate(len(abst)) if recorded else None,
            "windowStartUtc": iso(level_windows.get(lv, (None, None))[0]),
            "windowEndUtc": iso(level_windows.get(lv, (None, None))[1]),
        }
        per_level.append(row)
        rows.append([lv, row["requests"], row["ok"], row["errors"], row["http4xx"], row["http5xx"], row["transport"],
                     rnd(row["errorRate"], 4), row["p50"], row["p95"], row["p99"], rnd(row["mean"]), row["max"],
                     row["okP50"], row["okP95"], rnd(dur), rnd(row["throughputRps"], 4), row["windowStartUtc"],
                     row["windowEndUtc"], row["answered"], row["abstained"], row["outcomeUnknown"], row["answeredP50"],
                     row["answeredP95"], row["answeredP99"], row["abstainedP50"], row["abstainedP95"],
                     rnd(row["answeredThroughputRps"], 4), rnd(row["abstainedThroughputRps"], 4)])
        counts = {}
        for r in rs:
            counts[(r["status"], r["curl"])] = counts.get((r["status"], r["curl"]), 0) + 1
        for (st, ce), n in sorted(counts.items()):
            status_rows.append([lv, st, ce, n])
        for c, n in sorted(codes.items()):
            code_rows.append([lv, c, n])
    if reqs_why is not None:
        for name in ("levels.csv", "status_counts.csv", "abstention_codes.csv", "requests_per_minute.csv",
                     "latency_by_level.svg", "throughput_by_level.svg", "requests_timeline.svg"):
            out.omit(name, reqs_why)
    else:
        out.csv("levels.csv", ["concurrency", "requests", "ok", "errors", "http_4xx", "http_5xx", "transport_errors",
                               "error_rate", "p50_ms", "p95_ms", "p99_ms", "mean_ms", "max_ms", "ok_p50_ms", "ok_p95_ms",
                               "duration_s", "throughput_rps", "window_start_utc", "window_end_utc", "answered",
                               "abstained", "outcome_unknown", "answered_p50_ms", "answered_p95_ms", "answered_p99_ms",
                               "abstained_p50_ms", "abstained_p95_ms", "answered_throughput_rps",
                               "abstained_throughput_rps"], rows)
        out.csv("status_counts.csv", ["concurrency", "http_status", "curl_exit", "count"], status_rows)
        out.csv("abstention_codes.csv", ["concurrency", "abstention_code", "count"], code_rows)

    # Requests per UTC minute (by completion), on the same clock as CloudWatch.
    minutes = {}
    for r in reqs:
        m = math.floor(r["end"] / 60) * 60
        d = minutes.setdefault(m, [0, 0, [], 0, 0, []])
        d[0] += 1
        d[1] += 1 if is_error(r) else 0
        d[2].append(r["latency"])
        if outcome(r) == "answered":
            d[3] += 1
            d[5].append(r["latency"])
        elif outcome(r) == "abstained":
            d[4] += 1
    if reqs_why is None:
        out.csv("requests_per_minute.csv", ["minute_utc", "completed", "errors", "p50_ms", "p95_ms", "answered",
                                            "abstained", "answered_p50_ms"],
                [[iso(m), d[0], d[1], percentile(d[2], 50), percentile(d[2], 95), d[3] if recorded else None,
                  d[4] if recorded else None, percentile(d[5], 50)] for m, d in sorted(minutes.items())])

    # CloudWatch aggregates inside each level's window (datapoint timestamp in [start floor, end]).
    lm_rows = []
    for s in (cw or {}).get("series", []):
        period = s.get("period") or 60
        for lv in levels:
            a, b = level_windows.get(lv, (None, None))
            if a is None or b is None:
                continue
            a0 = math.floor(a / period) * period
            vals = [v for t, v in s["points"] if a0 <= t <= b]
            lm_rows.append([lv, s["label"], len(vals), rnd(sum(vals) / len(vals)) if vals else None,
                            max(vals) if vals else None, rnd(sum(vals)) if vals else None])
    if levels_doc is None:
        out.omit("level_metrics.csv", unavailable(files, "levels.json"))
    elif cw is None:
        out.omit("level_metrics.csv", summary["cloudwatch"].get("unavailable") or "cloudwatch.json gives no data")
    else:
        out.csv("level_metrics.csv", ["concurrency", "label", "datapoints", "mean", "max", "sum"], lm_rows)

    lat_series = [(f"p{p}", [(r["level"], r[f"p{p}"]) for r in per_level]) for p in (50, 95, 99)]
    thr_series = [("throughput (1/s)", [(r["level"], r["throughputRps"]) for r in per_level]),
                  ("error rate (0-1)", [(r["level"], r["errorRate"]) for r in per_level])]
    if recorded:
        lat_series += [(f"answered p{p}", [(r["level"], r[f"answeredP{p}"]) for r in per_level]) for p in (50, 95)]
        thr_series += [("answered throughput (1/s)", [(r["level"], r["answeredThroughputRps"]) for r in per_level])]
    if reqs_why is None:
        out.text("latency_by_level.svg", svg_chart("Client latency by concurrency (nearest rank; all requests"
                                                   + (" and answered only)" if recorded else ")"), "concurrent clients",
                                                   "latency (ms)", lat_series, x_time=False, markers=True))
        out.text("throughput_by_level.svg", svg_chart("Throughput and error rate by concurrency", "concurrent clients",
                                                      "requests/s ; error rate", thr_series, x_time=False, markers=True))
        out.text("requests_timeline.svg", svg_chart("Requests completed per UTC minute", "time", "requests", [
            ("completed", [(m, d[0]) for m, d in sorted(minutes.items())]),
            ("errors", [(m, d[1]) for m, d in sorted(minutes.items())])], step=True, markers=True))
    by = cw_by_label(cw)
    ecs = [(lab, s["points"]) for lab, s in sorted(by.items()) if lab.startswith("ecs ") and
           (lab.endswith("RunningTaskCount") or lab.endswith("DesiredTaskCount")) and "query-api" in lab]
    cpu = [(lab, s["points"]) for lab, s in sorted(by.items()) if lab.startswith("ecs query-api ") and "Utilization" in lab]
    if cw is None:
        out.omit("ecs_tasks.svg", summary["cloudwatch"].get("unavailable") or "cloudwatch.json gives no data")
    else:
        out.text("ecs_tasks.svg", svg_chart("query-api tasks, CPU and memory (CloudWatch)", "time", "tasks ; percent",
                                            ecs + cpu, step=True, markers=True))
    run_ids = rec.get("runIds") or {}
    codes_total = {}
    for r in reqs:
        if outcome(r) == "abstained":
            codes_total[r["code"]] = codes_total.get(r["code"], 0) + 1
    runner_outcomes = run_ids.get("requestOutcomes") if "requestOutcomes" in run_ids else None
    derived_outcomes = runner_request_outcomes(reqs)
    not_measured = ["Neptune query latency (AWS/Neptune has no per-query latency metric; the runner's ranking "
                    "question reads DynamoDB and S3 Vectors, so the exported Neptune series show the graph store idle)",
                    "vector-query latency (S3 Vectors publishes no CloudWatch metric; services do not log dependency latency)",
                    "answer content (responses are not stored; only queryId or error code, abstained and abstention code)"]
    if recorded:
        not_measured.append("audited abstention codes (abstention_code is the runner's best-effort reading of the answer "
                            "summary, policy abstention-from-summary-v1, UNKNOWN when unmatched; the audited code is in the "
                            "explain record of the queryId on the same line)")
    else:
        not_measured.append("abstentions (9-column requests.csv has no abstained field; an audited abstention is HTTP 200, "
                            "so ok, okP50 and okP95 count abstentions too: MODEL_TRANSIENT after Bedrock throttling, or the "
                            "synchronous deadline)")
    known = reqs_why is None
    if not known:
        derived_outcomes = None
    summary["queryLoad"] = {
        "question": run_ids.get("queryLoadQuestion"),
        "requestsCsv": fmt,
        "requests": len(reqs) if known else None,
        "errors": sum(1 for r in reqs if is_error(r)) if known else None,
        "ok": sum(1 for r in reqs if not is_error(r)) if known else None,
        "answered": sum(1 for r in reqs if outcome(r) == "answered") if recorded else None,
        "abstained": sum(1 for r in reqs if outcome(r) == "abstained") if recorded else None,
        "outcomeUnknown": sum(1 for r in reqs if outcome(r) == "unknown") if known else None,
        "abstentionCodes": dict(sorted(codes_total.items())) if recorded else None,
        "requestOutcomes": {"runner": runner_outcomes, "recomputed": derived_outcomes,
                            "agree": (runner_outcomes == derived_outcomes)
                            if isinstance(runner_outcomes, dict) and derived_outcomes is not None else None,
                            "definitions": "runner's: http200 = status 200; answered and abstained by the abstained "
                                           "column whatever the status"},
        "bedrockQuotas": bedrock_quotas(files, rec, (summary.get("collectionErrors") or {}).get("entries", [])),
        # Per-level rows need the requests; without requests.csv they are missing (None), not an empty list.
        "levels": [{k: (rnd(v, 4) if isinstance(v, float) else v) for k, v in r.items()} for r in per_level]
        if known else None,
        "percentileMethod": "nearest rank over all requests of the level (errors included); okP50/okP95 over 2xx only "
                            "(answers and abstentions); answeredP50/P95/P99 over answered 2xx only; abstainedP50/P95 "
                            "over abstained 2xx only",
        "maxRunningTasksQueryApi": max((v for lab, p in ecs if lab.endswith("RunningTaskCount") for _, v in p), default=None),
        "notMeasured": not_measured,
    }
    derive_scaling(out, cw, reqs if known else None, rec, summary["queryLoad"], rates, summary.get("experimentId"))


# ---------------------------------------------------------------------------------------------
# v13 kind query-set (experiment e0-fused-retrieval, decision-20): retrieval, plan, identity and abstention accuracy
# of the fused workflow against pre-registered labels (experiments/<id>/labels.json, built by build_labels.py)
# ---------------------------------------------------------------------------------------------
QS_LABELS_SCHEMA = "scholarchain-query-set-labels-v1"
QS_KS = (1, 3, 5, 10)
QS_BOOTSTRAP_RESAMPLES = 2000
QS_BOOTSTRAP_SEED = 20261126
# core ResearcherId shapes: ORCID-based and cluster IDs (many p15-10k-07 researchers have orcid: IDs).
QS_ID_RE = re.compile(r"orcid:[0-9]{4}-[0-9]{4}-[0-9]{4}-[0-9]{3}[0-9X]|"
                      r"sc-researcher:[a-z0-9]+(?:-[a-z0-9]+)*-v[1-9][0-9]*:[0-9a-f]{64}")
# A number token: digits with optional comma thousands separators (19,225 is one number, 19225) and an optional
# decimal part (review-report-40 F3). "1,2" stays two numbers; "1,2345" is 1 and 2345.
QS_NUMBER_RE = re.compile(r"(?<![\w.])(\d{1,3}(?:,\d{3})+(?:\.\d+)?(?![\w]|\.\d)|\d+(?:\.\d+)?(?![\w]|\.\d))")
QS_RAW = ("responses.jsonl", "explain.jsonl", "evidence.jsonl")


def qs_status(rec):
    """httpStatus of a raw line (scripts/lib/experiment.sh, work order 117); None when there was no reply or the call
    was skipped (the runner writes null and the reason in "skipped")."""
    v = rec.get("httpStatus") if isinstance(rec, dict) else None
    return v if isinstance(v, int) and not isinstance(v, bool) else None


def qs_curl(rec, fallback=None):
    """curlExit of a raw line; `fallback` (requests.csv curl_exit of the question) when the line has no such key
    (responses.jsonl lines carry none); None when neither is known."""
    v = rec.get("curlExit") if isinstance(rec, dict) and "curlExit" in rec else fallback
    return v if isinstance(v, int) and not isinstance(v, bool) else None


def qs_complete(rec, curl_fallback=None) -> bool:
    """A complete reply (work order 117 repair, agent-report-134): HTTP 200 AND curl exit 0 AND not skipped AND
    bodyKind json. Exit 28 (timeout) or 63 (oversized, usually bodyKind empty) with a 200 status is incomplete. An
    unknown curl exit is incomplete (fail closed)."""
    return (isinstance(rec, dict) and qs_status(rec) == 200 and qs_curl(rec, curl_fallback) == 0
            and rec.get("skipped") in (None, False, "") and rec.get("bodyKind", "json") == "json")


def qs_body(rec, curl_fallback=None):
    """The JSON body of one raw line, or None. The runner's lines carry {httpStatus, curlExit, skipped, bodyKind,
    body}; bodyKind is json, text, empty, omitted or none. Only a complete reply (qs_complete) with a JSON object body
    (a JSON string holding one is parsed) is data: a skipped call, a null or error status, a non-zero curl exit and a
    text, empty or omitted body give no values, never zeros."""
    if not qs_complete(rec, curl_fallback):
        return None
    b = rec.get("body")
    if isinstance(b, str):
        try:
            b = json.loads(b)
        except ValueError:
            return None
    return b if isinstance(b, dict) else None


QS_REQUESTS_COLUMNS = REQUESTS_V2_COLUMNS + ["question_id"]


def qs_requests(files):
    """(latencies of the complete query replies in ms, {question_id: curl_exit}, reason or None) from requests.csv:
    query-load's 11 columns plus question_id (work order 117). A complete reply is http_status 200 AND curl_exit 0
    (agent-report-134: runIds.requestOutcomes.http200 keeps the status-only meaning, so curl_exit is checked here).
    Absent, unreadable or another header: (None, {}, reason)."""
    if "requests.csv" not in files or raw_problem(files, "requests.csv"):
        return None, {}, unavailable(files, "requests.csv") if "requests.csv" in files else "requests.csv not collected"
    with open(files["requests.csv"]["abs"], "r", encoding="utf-8", newline="") as f:
        reader = csv_rows(f, "requests.csv")
        header = next(reader, None)
        if header != QS_REQUESTS_COLUMNS:
            return None, {}, f"requests.csv header is not the query-set format: {header}"
        lat, curl = [], {}
        for cells in reader:
            if len(cells) != len(header):
                continue
            r = dict(zip(header, cells))
            ce = r["curl_exit"].strip()
            curl[r["question_id"]] = int(ce) if re.fullmatch(r"\d{1,3}", ce) else None
            if r["http_status"].strip() == "200" and ce == "0" and r["latency_ms"].strip().isdigit():
                lat.append(int(r["latency_ms"]))
    return lat, curl, None


def qs_lines(files, name):
    """The records of a raw JSON Lines file, or (None, reason) when it gives no data."""
    if name not in files or raw_problem(files, name):
        return None, unavailable(files, name) if name in files else f"{name} not collected"
    out = []
    with open(files[name]["abs"], "r", encoding="utf-8") as f:
        for line in f:
            if line.strip():
                v = json.loads(line)
                if isinstance(v, dict):
                    out.append(v)
    return out, None


def qs_qid(rec):
    v = rec.get("questionId", rec.get("question_id")) if isinstance(rec, dict) else None
    return v if isinstance(v, str) else None


def qs_window_text(w):
    if isinstance(w, dict) and isinstance(w.get("startYear"), int) and isinstance(w.get("endYear"), int):
        return f"{w['startYear']}-{w['endYear']}"
    return None


def qs_dcg(grades):
    return sum((2 ** g - 1) / math.log2(i + 2) for i, g in enumerate(grades))


def qs_rank_metrics(ranked_grades, ideal_grades, n_relevant):
    """P@K (K fixed as the denominator), R@K (None when n_relevant is None or 0), Hit@K, nDCG@K (gain 2^grade - 1,
    log2(rank + 1) discount; ideal = ideal_grades sorted, cut at K; None when the ideal DCG is 0) for K in QS_KS, and
    RR (1 / rank of the first relevant item, 0 when none). ranked_grades: 0 = not relevant."""
    out = {}
    first = next((i for i, g in enumerate(ranked_grades) if g > 0), None)
    out["rr"] = (1.0 / (first + 1)) if first is not None else 0.0
    for k in QS_KS:
        top = ranked_grades[:k]
        hits = sum(1 for g in top if g > 0)
        idcg = qs_dcg(sorted(ideal_grades, reverse=True)[:k])
        out[f"p@{k}"] = hits / k
        out[f"r@{k}"] = (hits / n_relevant) if n_relevant else None
        out[f"hit@{k}"] = 1 if hits else 0
        out[f"ndcg@{k}"] = (qs_dcg(top) / idcg) if idcg > 0 else None
    return out


def qs_numbers(text):
    return [t.replace(",", "") for t in QS_NUMBER_RE.findall(text or "")]


def qs_number_found(expected: str, tokens) -> bool:
    """An expected number is found when a number token in the answer equals it, or equals it rounded to the token's
    own decimal places (an answer may print 4.67 for 4.666667)."""
    try:
        e = float(expected)
    except ValueError:
        return False
    for t in tokens:
        d = len(t.split(".")[1]) if "." in t else 0
        if float(t) == e or (d > 0 and abs(round(e, d) - float(t)) < 10 ** -(d + 3)):
            return True
    return False


def qs_bootstrap(values):
    """(mean, lower, upper) with a seeded percentile bootstrap 95% interval over questions; None when empty."""
    vs = [v for v in values if v is not None]
    if not vs:
        return None
    rng = random.Random(QS_BOOTSTRAP_SEED)
    n = len(vs)
    means = sorted(sum(vs[rng.randrange(n)] for _ in range(n)) / n for _ in range(QS_BOOTSTRAP_RESAMPLES))
    lo = means[int(math.floor(0.025 * (QS_BOOTSTRAP_RESAMPLES - 1)))]
    hi = means[int(math.ceil(0.975 * (QS_BOOTSTRAP_RESAMPLES - 1)))]
    return {"mean": rnd(sum(vs) / n, 4), "ci95Lower": rnd(lo, 4), "ci95Upper": rnd(hi, 4), "n": n}


def qs_load_labels(path, rec, repo, exp_id):
    """The label set, checked against the run: schema, and questionsSha256 equal to the manifest parameter the run
    recorded (rec.manifest.content.parameters, else resourceLimits.manifest.parameters). A labelsSha256 parameter, when
    the manifest has one, must equal the file's sha256. Refuses a mismatch; reports a binding it cannot check."""
    if not os.path.isfile(path):
        raise DeriveError(f"query-set labels not found: {path} (pass --labels)")
    labels = load_json(path)
    if not isinstance(labels, dict) or labels.get("schemaVersion") != QS_LABELS_SCHEMA:
        raise DeriveError(f"{path} is not a {QS_LABELS_SCHEMA} document")
    params = (((rec.get("manifest") or {}).get("content") or {}).get("parameters")
              or ((rec.get("resourceLimits") or {}).get("manifest") or {}).get("parameters") or {})
    sha = sha256_file(path)
    binding = {"labelsPath": os.path.relpath(os.path.realpath(path), repo).replace(os.sep, "/"), "labelsSha256": sha,
               "labelSetVersion": labels.get("labelSetVersion"), "questionsSha256": labels.get("questionsSha256")}
    run_q = params.get("questionsSha256") or (rec.get("runIds") or {}).get("questionsSha256")
    if run_q is None:
        binding["questionsBinding"] = "not checked: the run record names no questionsSha256 parameter"
    elif run_q != labels.get("questionsSha256"):
        raise DeriveError(f"labels questionsSha256 {labels.get('questionsSha256')} differs from the run's {run_q}")
    else:
        binding["questionsBinding"] = "labels.questionsSha256 equals the run's manifest parameter questionsSha256"
    if params.get("labelsSha256") is not None and params["labelsSha256"] != sha:
        raise DeriveError(f"labels.json sha256 {sha} differs from the run's labelsSha256 {params['labelsSha256']}")
    if params.get("labelsSha256") is not None:
        binding["labelsBinding"] = "labels.json sha256 equals the run's manifest parameter labelsSha256"
    qpath = os.path.join(repo, "experiments", exp_id, "questions.json")
    if os.path.isfile(qpath):
        qsha = sha256_file(qpath)
        binding["questionsFileSha256"] = qsha
        if qsha != labels.get("questionsSha256"):
            raise DeriveError(f"{qpath} sha256 {qsha} differs from labels.questionsSha256")
        qdoc = load_json(qpath)
        texts = {q.get("questionId"): q.get("question") for q in (qdoc or {}).get("questions") or []}
        for q in labels.get("questions") or []:
            if texts.get(q.get("questionId")) != q.get("question"):
                raise DeriveError(f"question {q.get('questionId')} differs between questions.json and labels.json")
    return labels, binding


def qs_score_question(lab, resp, expl, evidence, resp_curl=None, expect=None):
    """One question's measured values against its label. resp, expl: raw records (or None); evidence: {evidenceId:
    body} of the complete evidence replies for this question; resp_curl: requests.csv curl_exit of the query (the
    responses.jsonl line has no curlExit); expect: {graphRunId, metricVersion} of the labels. Every value is None when
    its input is missing or incomplete, never 0."""
    expect = expect or {}
    row = {"questionId": lab["questionId"], "category": lab.get("category"), "specCategory": lab.get("specCategory"),
           "probe": lab.get("probe")}
    rbody, ebody = qs_body(resp, resp_curl), qs_body(expl)
    row["queryHttpStatus"] = qs_status(resp) if resp is not None else None
    row["queryCurlExit"] = qs_curl(resp, resp_curl) if resp is not None else None
    # review-report-40 F8: an unknown curl exit (requests.csv unreadable) leaves completeness unknown, not false.
    row["queryComplete"] = (None if resp is None or (row["queryCurlExit"] is None and qs_status(resp) == 200)
                            else qs_complete(resp, resp_curl))
    row["explainHttpStatus"] = qs_status(expl) if expl is not None else None
    row["explainCurlExit"] = qs_curl(expl) if expl is not None else None
    row["explainComplete"] = qs_complete(expl) if expl is not None else None
    row["explainSkipped"] = (expl.get("skipped") or None) if isinstance(expl, dict) else None
    answer = (rbody or {}).get("answer") if rbody else None
    intended = lab.get("intended") or {}
    row["abstained"] = answer.get("abstained") if isinstance(answer, dict) else None
    row["abstentionCorrect"] = (row["abstained"] == bool(intended.get("abstain"))) if row["abstained"] is not None else None
    # Plan, from the explain record (the stored plan and the recorded operations).
    plan = (ebody or {}).get("plan") if ebody else None
    ops = (ebody or {}).get("operations") if ebody else None
    if isinstance(ops, list):
        row["operations"] = sorted(o for o in ops if isinstance(o, str))
        row["planOperationsExact"] = row["operations"] == sorted(intended.get("operations") or [])
    else:
        row["operations"], row["planOperationsExact"] = None, None
    if isinstance(plan, dict):
        row["planRankingMetric"] = plan.get("rankingMetric")
        row["planMetricMatch"] = plan.get("rankingMetric") == intended.get("rankingMetric")
        row["planWindow"] = qs_window_text(plan.get("window"))
        row["planWindowMatch"] = (row["planWindow"] == intended.get("window")) if intended.get("window") else None
    else:
        row["planRankingMetric"] = row["planMetricMatch"] = row["planWindow"] = row["planWindowMatch"] = None
    parts = [row["planOperationsExact"], row["planMetricMatch"]] + (
        [row["planWindowMatch"]] if intended.get("window") else [])
    row["planExact"] = None if any(p is None for p in parts) else all(parts)
    # Identity outcomes.
    outcomes = (ebody or {}).get("identityOutcomes") if ebody else None
    want = intended.get("identity") or []
    if not want or not isinstance(outcomes, list):
        row["identityCorrect"] = None
    else:
        def met(w):
            for o in outcomes:
                if not isinstance(o, dict) or o.get("status") != w.get("status"):
                    continue
                if w.get("researcherId") and o.get("researcherId") != w["researcherId"]:
                    continue
                if w.get("query") and str(o.get("query", "")).casefold() != w["query"].casefold():
                    continue
                return True
            return False
        row["identityCorrect"] = all(met(w) for w in want)
    # Evidence lists and recorded types and scores.
    ev = (ebody or {}).get("evidence") if ebody else None
    comps = {c.get("evidenceId"): c for c in ((ebody or {}).get("scoreComponents") or []) if isinstance(c, dict)}
    graph_ids = list(ev.get("graphEvidenceIds") or []) if isinstance(ev, dict) else None
    sem_ids = list(ev.get("semanticEvidenceIds") or []) if isinstance(ev, dict) else None
    omitted = list(ev.get("omittedEvidenceIds") or []) if isinstance(ev, dict) else None
    row["graphItems"] = len(graph_ids) if graph_ids is not None else None
    row["semanticItems"] = len(sem_ids) if sem_ids is not None else None
    row["omittedItems"] = len(omitted) if omitted is not None else None
    row["evidenceRead"] = len(evidence)

    def etype(i):
        t = (comps.get(i) or {}).get("evidenceType")
        return t if isinstance(t, str) else ((evidence.get(i) or {}).get("evidenceType"))
    # review-report-40 F2: graph evidence IDs embed the graph run, and metric record IDs the metric version. A served
    # bundle of another run or metric version cannot match the labels, so its graph values are not scored (null).
    run, mvs = (ebody or {}).get("graphRunId"), (ebody or {}).get("metricVersions")
    if ebody is None or not expect:
        row["graphRunMatch"] = None
    else:
        row["graphRunMatch"] = (run == expect.get("graphRunId")
                                and isinstance(mvs, list) and (not mvs or expect.get("metricVersion") in mvs))
    graph_ok = row["graphRunMatch"] is not False
    # Graph section: unranked list (fact-type priority, referenceId). Set precision and recall are the measures; the
    # @K values are on the served order and are not aggregated (review-report-40 F7).
    g = lab.get("graph") or {}
    row["graph"] = None
    if g.get("measured") and graph_ids is not None and graph_ok:
        rel = {k: int(v) for k, v in (g.get("relevant") or {}).items()}
        focus = set(g.get("focusTypes") or [])
        served = [i for i in graph_ids if not focus or etype(i) in focus]
        grades = [rel.get(i, 0) for i in served]
        found = sum(1 for i in served if i in rel)
        with_omitted = len((set(served) | set(omitted or [])) & set(rel))
        m = qs_rank_metrics(grades, list(rel.values()), len(rel))
        prec = (found / len(served)) if served else None
        ceiling = g.get("precisionCeiling")
        exp_served = g.get("expectedServed")
        m.update({"focusItems": len(served), "relevant": len(rel), "relevantRetrieved": found,
                  "setPrecision": prec,
                  "setRecall": (found / len(rel)) if rel else None,
                  "setRecallWithOmitted": (with_omitted / len(rel)) if rel else None,
                  # review-report-40 F1: the pre-registered ceiling of a plan-conformant workflow, the ratio, and how
                  # much of the expected-served set was served (conformance) and what else was served.
                  "precisionCeiling": ceiling, "recallCeiling": g.get("recallCeiling"),
                  "setPrecisionRelative": (prec / ceiling) if prec is not None and ceiling else None,
                  "servedConformance": (len(set(served) & set(exp_served)) / len(exp_served))
                  if exp_served else None,
                  "unexpectedServed": len(set(served) - set(exp_served)) if exp_served is not None else None})
        row["graph"] = m
    # Semantic section: ranked by recorded vector distance (lower first, then evidence ID); relevance judged from the
    # evidence read; an item not read is unjudged and counted as not relevant (unjudged counts are reported).
    s = lab.get("semantic") or {}
    row["semantic"] = None
    # review-report-40 F7: a measured semantic section with nothing retrieved has no ranked list: its values are null
    # and it is counted (semanticEmpty); a non-empty list with no relevant item scores 0, never null.
    row["semanticEmpty"] = (len(sem_ids) == 0) if s.get("measured") and sem_ids is not None else None
    if s.get("measured") and sem_ids:
        prim, sec = set(s.get("primaryResearcherIds") or []), set(s.get("secondaryResearcherIds") or [])
        names = [n.casefold() for n in s.get("names") or [] if n]

        def score_of(i):
            v = (comps.get(i) or {}).get("score")
            return (0, float(v), i) if isinstance(v, (int, float)) and not isinstance(v, bool) else (1, 0.0, i)
        ranked = sorted(sem_ids, key=score_of)
        grades, unjudged = [], 0
        for i in ranked:
            b = evidence.get(i)
            if b is None:
                unjudged += 1
                grades.append(0)
                continue
            rids = set(b.get("researcherIds") or [])
            text = str(b.get("content") or "").casefold()
            if rids & prim or any(n in text for n in names):
                grades.append(2)
            elif rids & sec:
                grades.append(1)
            else:
                grades.append(0)
        m = qs_rank_metrics(grades, grades, None)
        for k in QS_KS:
            m[f"r@{k}"] = None  # no catalog of all relevant vectors (decision-20): Recall is not measured
            if m[f"ndcg@{k}"] is None:
                m[f"ndcg@{k}"] = 0.0  # items retrieved, none relevant
        m.update({"unjudged": unjudged, "unjudgedInTop10": sum(1 for i in ranked[:10] if i not in evidence),
                  "judged": len(ranked) - unjudged})
        row["semantic"] = m
    # Exact top-N from the read metric facts (their ranks), with the ID-set overlap as the fallback.
    tn = g.get("topN")
    row["topNOverlap"] = row["topNExactOrder"] = None
    if tn and graph_ids is not None and graph_ok:
        exp_ev = tn.get("evidenceIds") or []
        row["topNOverlap"] = sum(1 for e in exp_ev if e in set(graph_ids))
        ranks = []
        for i in graph_ids:
            b = evidence.get(i)
            if not b or b.get("evidenceType") != "METRIC_RECORD":
                continue
            try:
                fact = json.loads(b.get("content") or "")
            except ValueError:
                continue
            if qs_window_text(fact.get("window")) != tn.get("window"):
                continue
            for r in fact.get("ranks") or []:
                if r.get("metric") == tn.get("metric") and isinstance(r.get("rank"), int) and r["rank"] <= tn["n"]:
                    ranks.append((r["rank"], fact.get("researcherId")))
        got = [x for _r, x in sorted(ranks)]
        row["topNExactOrder"] = (got == list(tn.get("researcherIds") or [])) if len(got) >= tn["n"] else None
    # Shortest path validity from the read path facts.
    pl = g.get("path")
    row["pathCorrect"] = None
    if pl and graph_ids is not None and graph_ok:
        paths = [i for i in graph_ids if etype(i) == "GRAPH_PATH"]
        if pl.get("distance") is None:
            row["pathCorrect"] = not paths
        elif not paths:
            row["pathCorrect"] = False
        else:
            dag, verdicts = set(pl.get("dagEdgeIds") or []), []
            for i in paths:
                b = evidence.get(i)
                if not b:
                    continue
                try:
                    fact = json.loads(b.get("content") or "")
                except ValueError:
                    verdicts.append(False)
                    continue
                rp, es = fact.get("researcherPath") or [], fact.get("edgeIds") or []
                verdicts.append(fact.get("hops") == pl["distance"] and len(es) == pl["distance"]
                                and set(es) <= dag and {rp[0], rp[-1]} == {pl["source"], pl["target"]}
                                if rp else False)
            row["pathCorrect"] = all(verdicts) if verdicts else None
    # Answer-quality by-products.
    claims = answer.get("claims") if isinstance(answer, dict) else None
    texts = ([str(answer.get("summary") or "")] + [str(c.get("text") or "") for c in claims or [] if isinstance(c, dict)]
             if isinstance(answer, dict) else [])
    row["claims"] = len(claims) if isinstance(claims, list) else None
    row["claimSupport"] = (sum(1 for c in claims if isinstance(c, dict) and c.get("verificationStatus") == "VERIFIED")
                           / len(claims)) if claims else None
    a = lab.get("answer") or {}
    ids_found = set(QS_ID_RE.findall(" ".join(texts))) if texts else set()
    allowed, expected_ids = set(a.get("allowedIds") or []), list(a.get("expectedIds") or [])
    row["identifiersCited"] = len(ids_found) if texts else None
    # review-report-40 F6: with no allowed ID (abstention controls), any cited researcher ID is wrong: precision 0.
    row["identifierPrecision"] = (len(ids_found & allowed) / len(ids_found)) if ids_found else None
    row["identifierRecall"] = (sum(1 for x in expected_ids if x in ids_found) / len(expected_ids)) \
        if expected_ids and texts else None
    nums = a.get("expectedNumbers") or []
    toks = qs_numbers(" ".join(texts))
    row["numericAccuracy"] = (sum(1 for n in nums if qs_number_found(str(n), toks)) / len(nums)) \
        if nums and texts and not row["abstained"] else None
    # Pre-registered known-defect prediction (decision-21): reported in the probe section, never in the means.
    kd = lab.get("knownDefect")
    if isinstance(kd, dict):
        row["knownDefect"] = kd.get("decision")
        row["predictedAbstain"] = kd.get("predictedAbstain")
        row["predictionHeld"] = (row["abstained"] == kd.get("predictedAbstain")) if row["abstained"] is not None else None
    return row


QS_QUESTION_COLUMNS = [
    "questionId", "category", "specCategory", "probe", "queryHttpStatus", "queryCurlExit", "queryComplete",
    "explainHttpStatus", "explainCurlExit", "explainComplete", "explainSkipped", "graphRunMatch", "abstained",
    "abstentionCorrect", "knownDefect", "predictedAbstain", "predictionHeld", "planOperationsExact", "planMetricMatch",
    "planWindowMatch", "planExact", "identityCorrect", "graphItems", "semanticItems", "omittedItems", "evidenceRead",
    "graphSetPrecision", "graphPrecisionCeiling", "graphSetPrecisionRelative", "graphServedConformance",
    "graphUnexpectedServed", "graphSetRecall", "graphSetRecallWithOmitted", "graphServedOrderP@10",
    "graphServedOrderNdcg@10", "semanticEmpty", "semanticP@5", "semanticP@10", "semanticRR", "semanticNdcg@10",
    "semanticUnjudgedInTop10", "topNOverlap", "topNExactOrder", "pathCorrect", "claims", "claimSupport",
    "identifierPrecision", "identifierRecall", "numericAccuracy"]


def qs_flat(row):
    g, s = row.get("graph") or {}, row.get("semantic") or {}
    flat = dict(row)
    flat.update({"graphSetPrecision": g.get("setPrecision"), "graphPrecisionCeiling": g.get("precisionCeiling"),
                 "graphSetPrecisionRelative": g.get("setPrecisionRelative"),
                 "graphServedConformance": g.get("servedConformance"), "graphUnexpectedServed": g.get("unexpectedServed"),
                 "graphSetRecall": g.get("setRecall"), "graphSetRecallWithOmitted": g.get("setRecallWithOmitted"),
                 "graphServedOrderP@10": g.get("p@10"), "graphServedOrderNdcg@10": g.get("ndcg@10"),
                 "semanticP@5": s.get("p@5"), "semanticP@10": s.get("p@10"),
                 "semanticRR": s.get("rr"), "semanticNdcg@10": s.get("ndcg@10"),
                 "semanticUnjudgedInTop10": s.get("unjudgedInTop10")})
    return flat


# Aggregated over the non-probe questions that define each value (review-report-40). Graph @K values on the served
# (not relevance-ranked) order are in questions.csv and retrieval_at_k.csv only, never aggregated (F7).
QS_AGGREGATES = ["abstentionCorrect", "planOperationsExact", "planExact", "identityCorrect", "graphSetPrecision",
                 "graphSetPrecisionRelative", "graphServedConformance", "graphSetRecall", "graphSetRecallWithOmitted",
                 "semanticP@5", "semanticP@10", "semanticRR", "semanticNdcg@10", "topNExactOrder", "pathCorrect",
                 "claimSupport", "identifierPrecision", "identifierRecall", "numericAccuracy"]


def qs_value(v):
    if isinstance(v, bool):
        return 1.0 if v else 0.0
    return float(v) if isinstance(v, (int, float)) else None


def derive_query_set(out: Outputs, files, cw, summary, rec, labels_path, repo, rates):
    exp_id = summary["experimentId"]
    labels, binding = qs_load_labels(labels_path, rec, repo, exp_id)
    # The runner copies questions.json into the raw directory (sha256-checked with the other raw files): it must be the
    # question set the labels were built for.
    if "questions.json" in files and not raw_problem(files, "questions.json"):
        if files["questions.json"]["sha256"] != labels.get("questionsSha256"):
            raise DeriveError("the raw copy of questions.json differs from labels.questionsSha256")
        binding["rawQuestionsCopy"] = "the raw questions.json equals labels.questionsSha256"
    summary["querySetInputs"] = binding
    loaded, why = {}, {}
    for name in QS_RAW:
        loaded[name], why[name] = qs_lines(files, name)
    resp = {qs_qid(r): r for r in loaded["responses.jsonl"] or [] if qs_qid(r)}
    expl = {qs_qid(r): r for r in loaded["explain.jsonl"] or [] if qs_qid(r)}
    evid = {}
    skipped_reads = 0
    for r in loaded["evidence.jsonl"] or []:
        b = qs_body(r)  # only HTTP 200 JSON bodies; skipped, failed or non-JSON reads leave the item unjudged
        if qs_qid(r) and b and isinstance(b.get("evidenceId"), str):
            evid.setdefault(qs_qid(r), {})[b["evidenceId"]] = b
        else:
            skipped_reads += 1
    questions = labels.get("questions") or []
    lat, req_curl, lat_why = qs_requests(files)
    rows = []
    expect = ({"graphRunId": labels.get("graphRunId"), "metricVersion": labels.get("metricVersion")}
              if labels.get("graphRunId") else None)
    if why["responses.jsonl"] is None or why["explain.jsonl"] is None:
        for lab in questions:
            rows.append(qs_score_question(lab, resp.get(lab["questionId"]) if why["responses.jsonl"] is None else None,
                                          expl.get(lab["questionId"]) if why["explain.jsonl"] is None else None,
                                          evid.get(lab["questionId"], {}), req_curl.get(lab["questionId"]), expect))
    # Probes (decision-21; review-report-40 risk) are reported on their own and kept out of every mean.
    scored = [r for r in rows if not r.get("probe")]
    # Completeness (agent-report-134, review-report-38 risk): the runner marks a run SUCCEEDED even when every explain
    # call failed. Complete = HTTP 200 + curl exit 0 + bodyKind json. Questions without a complete explain reply have no
    # retrieval lists, plan or identity values: they are missing (null), never 0.
    runner = (rec.get("runIds") or {}).get("querySet")
    sent = runner.get("questionsSent") if isinstance(runner, dict) and isinstance(runner.get("questionsSent"), int) \
        else (len(resp) if why["responses.jsonl"] is None else None)
    # review-report-40 F8: without a readable requests.csv the query replies' curl exits are unknown, so their
    # completeness is unknown (null, banner REPLIES UNKNOWN), not 0.
    query_complete = sum(1 for q, r in resp.items() if qs_complete(r, req_curl.get(q))) \
        if why["responses.jsonl"] is None and (lat_why is None or any("curlExit" in r for r in resp.values())) \
        else None
    explain_complete = sum(1 for r in expl.values() if qs_complete(r)) if why["explain.jsonl"] is None else None
    completeness = {
        "questionsSent": sent,
        "queryComplete": query_complete,
        "explainComplete": explain_complete,
        "runnerQueryHttp200": runner.get("queryHttp200") if isinstance(runner, dict) else None,
        "runnerExplainHttp200": runner.get("explainHttp200") if isinstance(runner, dict) else None,
        "definition": "complete = httpStatus 200 and curlExit 0 (requests.csv curl_exit for query replies) and bodyKind "
                      "json, not skipped; exit 28 is a timeout, 63 an oversized reply",
    }
    missing_why = "; ".join(v for v in (why["responses.jsonl"], why["explain.jsonl"]) if v)
    if not rows:
        for name in ("questions.csv", "retrieval_at_k.csv", "metrics_by_category.csv"):
            out.omit(name, missing_why)
    else:
        flats = [qs_flat(r) for r in rows]
        out.csv("questions.csv", QS_QUESTION_COLUMNS,
                [[rnd(f.get(c), 4) if isinstance(f.get(c), float) else f.get(c) for c in QS_QUESTION_COLUMNS]
                 for f in flats])
        at_k = []
        for r in rows:
            for section in ("graph", "semantic"):
                m = r.get(section)
                if not m:
                    continue
                for k in QS_KS:
                    at_k.append([r["questionId"], r["category"], section, k, rnd(m[f"p@{k}"], 4),
                                 rnd(m[f"r@{k}"], 4) if m[f"r@{k}"] is not None else None, m[f"hit@{k}"],
                                 rnd(m[f"ndcg@{k}"], 4) if m[f"ndcg@{k}"] is not None else None, rnd(m["rr"], 4)])
        out.csv("retrieval_at_k.csv", ["questionId", "category", "section", "k", "precision", "recall", "hit", "ndcg",
                                       "reciprocal_rank"], at_k)
        cats = sorted({r["category"] or "" for r in scored})
        cat_rows = []
        for c in cats:
            rs = [qs_flat(r) for r in scored if (r["category"] or "") == c]
            for metric in QS_AGGREGATES:
                vs = [qs_value(x.get(metric)) for x in rs if qs_value(x.get(metric)) is not None]
                cat_rows.append([c, metric, len(rs), len(vs), rnd(sum(vs) / len(vs), 4) if vs else None])
        out.csv("metrics_by_category.csv", ["category", "metric", "questions", "defined", "mean"], cat_rows)
    overall = {}
    for metric in QS_AGGREGATES:
        overall[metric] = qs_bootstrap([qs_value(qs_flat(r).get(metric)) for r in scored]) if scored else None
    probes = [{"questionId": r["questionId"], "probe": r.get("probe"), "category": r["category"],
               "expectedAbstain": bool(next((q.get("intended") or {} for q in questions
                                             if q["questionId"] == r["questionId"]), {}).get("abstain")),
               "abstained": r["abstained"], "abstentionCorrect": r["abstentionCorrect"],
               "identityCorrect": r["identityCorrect"], "planExact": r["planExact"],
               "knownDefect": r.get("knownDefect"), "predictedAbstain": r.get("predictedAbstain"),
               "predictionHeld": r.get("predictionHeld")} for r in rows if r.get("probe")]
    not_sent = [x for x in (runner.get("notSentQuestionIds") or []) if isinstance(x, str)] \
        if isinstance(runner, dict) else []
    cat_of = {q["questionId"]: q.get("category") for q in questions}
    deadline = {"deadlineReached": runner.get("deadlineReached") if isinstance(runner, dict) else None,
                "notSentQuestionIds": not_sent,
                "notSentCategories": sorted({cat_of.get(x) or "unknown" for x in not_sent})}
    by = cw_by_label(cw)

    def total(metric):
        pts = (by.get(f"bedrock synthesis {metric}") or {}).get("points", [])
        return sum(v for _, v in pts) if pts else None
    tin, tout = total("InputTokenCount"), total("OutputTokenCount")
    inv = (by.get("bedrock synthesis Invocations") or {})
    per_minute = bool(inv.get("points")) and inv.get("period") == 60
    lab_cats = sorted({q.get("category") or "" for q in questions})
    spec_cats = sorted({q.get("specCategory") or "" for q in questions})
    summary["querySet"] = {
        "questionsLabelled": len(questions),
        "responsesRecorded": len(resp) if why["responses.jsonl"] is None else None,
        "explainRecorded": len(expl) if why["explain.jsonl"] is None else None,
        "completeness": completeness,
        "notSent": deadline,
        "graphRunMismatches": sum(1 for r in rows if r.get("graphRunMatch") is False) if rows else None,
        "graphRunExpected": expect,
        "semanticEmptyLists": sum(1 for r in rows if r.get("semanticEmpty")) if rows else None,
        "probes": probes,
        "aggregatedQuestions": len(scored),
        "evidenceRecorded": sum(len(v) for v in evid.values()) if why["evidence.jsonl"] is None else None,
        "evidenceLinesNotJudged": skipped_reads if why["evidence.jsonl"] is None else None,
        "evidenceLinesNotJudgedMeaning": ("evidence.jsonl lines without an HTTP 200 JSON body (skipped, no reply, an "
                                          "error status, or a text, empty or omitted body); their items are unjudged, "
                                          "never counted as relevant or as 0 reads"),
        "queryLatencyMs": ({"p50": percentile(lat, 50), "p95": percentile(lat, 95), "max": max(lat) if lat else None,
                            "requests200": len(lat)} if lat is not None else None),
        **({"queryLatencyUnavailable": lat_why} if lat_why else {}),
        "runnerSummary": (rec.get("runIds") or {}).get("querySet"),
        **({"unavailable": {k: v for k, v in why.items() if v}} if any(why.values()) else {}),
        "categories": lab_cats, "specCategories": spec_cats,
        "overall": overall,
        "bootstrap": {"method": "percentile, resampling questions with replacement", "resamples": QS_BOOTSTRAP_RESAMPLES,
                      "seed": QS_BOOTSTRAP_SEED},
        "bedrockSynthesis": {
            "invocations": total("Invocations"), "inputTokens": tin, "outputTokens": tout,
            "throttles": total("InvocationThrottles"),
            "maxInvocationsPerMinute": rnd(max(v for _, v in inv["points"])) if per_minute else None,
            "firstAttemptBoundPerMinute": SYNTHESIS_FIRST_ATTEMPT_BOUNDS.get(exp_id),
            "estimatedUsd": rnd(tin / 1e6 * rates[0] + tout / 1e6 * rates[1], 4) if tin is not None and tout is not None
            else None,
            "scope": "AWS/Bedrock per model ID for the whole account in the metric window; an estimate, not a bill"},
        "definitions": {
            "graph": ("deterministic list (explain graphEvidenceIds) restricted to the label's focus evidence types (types "
                      "from scoreComponents), ordered by fact-type priority and reference ID, not by relevance: set "
                      "precision and recall are the graph measures; @K values on that served order are reported per "
                      "question but never aggregated; relevance by expected evidence IDs computed from the exports (core "
                      "EvidenceId and MetricRecordId formulas); setRecallWithOmitted also counts omittedEvidenceIds. "
                      "precisionCeiling is pre-registered per question (build_labels.py expected_served: what a "
                      "plan-conformant workflow serves, for example the stored top-k of a ranking plan with a named "
                      "researcher); setPrecisionRelative = setPrecision / precisionCeiling; servedConformance = share of "
                      "the expected-served set that was served; unexpectedServed = served focus items outside it"),
            "graphRun": ("a question whose explain graphRunId differs from labels.graphRunId, or whose metricVersions do "
                         "not include labels.metricVersion, has no graph values (null) and is counted in "
                         "graphRunMismatches"),
            "semantic": ("semanticEvidenceIds ordered by recorded vector distance (lower first); grade 2 = the read "
                         "evidence names a primary researcher (researcherIds) or contains a target name, grade 1 = a "
                         "secondary researcher, 0 otherwise; an item whose evidence was not read is unjudged and counts "
                         "as 0; Recall@K is not measured (no catalog of all relevant vectors, decision-20); nDCG@K is "
                         "relative to the retrieved, judged items and is 0 when items were retrieved but none is "
                         "relevant; a measured question with no semantic item retrieved has null values and is counted "
                         "in semanticEmptyLists"),
            "probes": ("questions with a probe label (the ID-form probes q11 and q33) are reported under probes, with the "
                       "pre-registered known-defect prediction (decision-21) and whether it held, and are excluded from "
                       "the overall and category means"),
            "planExact": "operations set, ranking metric and (when labelled) window all equal the pre-registered plan",
            "identityCorrect": "every labelled identity outcome (status, researcher ID or query) is in the explain record",
            "topNExactOrder": "the read metric facts' ranks 1..N of the labelled metric and window equal the expected order",
            "pathCorrect": ("no-path labels: no GRAPH_PATH item; otherwise every read GRAPH_PATH fact has the BFS "
                            "distance as hops and only edges on some shortest path (dagEdgeIds)"),
            "claimSupport": "VERIFIED claims / claims of the answer",
            "identifierPrecision": "researcher IDs in the answer text that are in the label's allowed set / IDs cited",
            "identifierRecall": "expected researcher IDs that appear in the answer text / expected IDs",
            "numericAccuracy": "expected numbers found as number tokens in the answer text (rounding to the printed "
                               "decimals allowed); not computed for abstentions",
        },
        "notMeasured": ["semantic Recall@K (no S3 Vectors catalog, decision-20)",
                        "real-world truth: labels come from the same Spark run the services serve, so they measure "
                        "serving and planning fidelity, not correctness against the world",
                        "human relevance judgements (automatic labels only, decision-20)"],
    }
    summary["querySetQuestions"] = [
        {**{c: (rnd(v, 4) if isinstance(v, float) else v) for c, v in ((c, qs_flat(r).get(c)) for c in QS_QUESTION_COLUMNS)},
         "operations": r.get("operations"), "planRankingMetric": r.get("planRankingMetric"), "planWindow": r.get("planWindow"),
         "graph": {k: (rnd(v, 4) if isinstance(v, float) else v) for k, v in (r.get("graph") or {}).items()} or None,
         "semantic": {k: (rnd(v, 4) if isinstance(v, float) else v) for k, v in (r.get("semantic") or {}).items()} or None}
        for r in rows] if rows else None


# ---------------------------------------------------------------------------------------------
# Kind F: failure and recovery
# ---------------------------------------------------------------------------------------------
def derive_failure(out: Outputs, files, cw, summary, run_ids):
    samples = []
    # v11: without a readable observations.jsonl the samples are unknown, so their counts are missing, never 0, and the
    # tables built from them are omitted. A readable 0-byte file is a measured stream of no samples.
    samples_why = None
    if "observations.jsonl" in files and not raw_problem(files, "observations.jsonl"):
        with open(files["observations.jsonl"]["abs"], "r", encoding="utf-8") as f:
            for n, line in enumerate(f, 1):
                if line.strip():
                    try:
                        sample = json.loads(line)
                    except ValueError as e:
                        raise DeriveError(f"observations.jsonl line {n} is not JSON") from e
                    if not (isinstance(sample, dict) and all(isinstance(sample.get(k) or {}, dict)
                                                             for k in ("services", "queues"))):
                        raise DeriveError(f"observations.jsonl line {n} is not a sample object")
                    samples.append(sample)
    else:
        samples_why = unavailable(files, "observations.jsonl")
    samples.sort(key=lambda s: parse_time(s.get("at")) or 0)
    svc_rows, q_rows, sample_errors = [], [], 0
    per_svc: dict[str, list] = {}
    per_q: dict[str, list] = {}
    for s in samples:
        t = parse_time(s.get("at"))
        for name, d in sorted((s.get("services") or {}).items()):
            if not isinstance(d, dict):
                raise DeriveError(f"observations.jsonl: service {name!r} at {s.get('at')!r} is not an object")
            if "error" in d:
                sample_errors += 1
                svc_rows.append([iso(t), name, None, None, None, "", d["error"]])
                continue
            desired, running, pending = to_float(d.get("desired")), to_float(d.get("running")), to_float(d.get("pending"))
            svc_rows.append([iso(t), name, desired, running, pending, str(d.get("taskDefinition", "")).rsplit("/", 1)[-1], ""])
            per_svc.setdefault(name, []).append((t, desired, running, pending, d.get("taskDefinition")))
        for name, d in sorted((s.get("queues") or {}).items()):
            if not isinstance(d, dict):
                raise DeriveError(f"observations.jsonl: queue {name!r} at {s.get('at')!r} is not an object")
            if "error" in d:
                sample_errors += 1
                q_rows.append([iso(t), name, None, None, None, d["error"]])
                continue
            vis = to_float(d.get("ApproximateNumberOfMessages"))
            nv = to_float(d.get("ApproximateNumberOfMessagesNotVisible"))
            dl = to_float(d.get("ApproximateNumberOfMessagesDelayed"))
            q_rows.append([iso(t), name, vis, nv, dl, ""])
            per_q.setdefault(name, []).append((t, vis, nv))
    if samples_why is not None:
        for name in ("service_timeline.csv", "queue_samples.csv", "recovery.csv", "dlq_events.csv", "recovery.svg"):
            out.omit(name, samples_why)
    else:
        out.csv("service_timeline.csv", ["at_utc", "service", "desired", "running", "pending", "task_definition",
                                         "sample_error"], svc_rows)
        out.csv("queue_samples.csv", ["at_utc", "queue", "visible", "in_flight", "delayed", "sample_error"], q_rows)

    rec_rows, episodes = [], []
    for name, pts in sorted(per_svc.items()):
        last_ok, start = None, None
        for t, desired, running, pending, _td in pts:
            if desired is None or running is None:
                continue
            degraded = running < desired
            if degraded and start is None:
                start = t
            elif not degraded and start is not None and (pending or 0) == 0:
                episodes.append({"service": name, "lastOk": last_ok, "degraded": start, "recovered": t})
                start = None
            if not degraded and start is None and (pending or 0) == 0:
                last_ok = t
        if start is not None:
            episodes.append({"service": name, "lastOk": last_ok, "degraded": start, "recovered": None})
        tds = sorted({td for *_x, td in pts if td})
        if len(tds) > 1:
            rec_rows.append([name, "", "", "", None, None, "task definition changed: " + " -> ".join(x.rsplit("/", 1)[-1] for x in tds)])
    for e in episodes:
        rec_rows.append([e["service"], iso(e["lastOk"]), iso(e["degraded"]), iso(e["recovered"]),
                         rnd(e["recovered"] - e["degraded"]) if e["recovered"] is not None else None,
                         rnd(e["recovered"] - e["lastOk"]) if e["recovered"] is not None and e["lastOk"] is not None else None,
                         "recovered" if e["recovered"] is not None else "NOT RECOVERED within the observation window"])
    if samples_why is None:
        out.csv("recovery.csv", ["service", "last_ok_utc", "degraded_utc", "recovered_utc", "time_to_recover_s",
                                 "time_to_recover_upper_bound_s", "note"], rec_rows)

    dlq_rows = []
    for name, pts in sorted(per_q.items()):
        if not name.endswith("-dlq"):
            continue
        prev = None
        for t, vis, _nv in pts:
            if vis is not None and prev is not None and vis != prev:
                dlq_rows.append([iso(t), name, prev, vis, vis - prev])
            prev = vis if vis is not None else prev
    if samples_why is None:
        out.csv("dlq_events.csv", ["at_utc", "queue", "from", "to", "delta"], dlq_rows)

    # Dead-letter activity from CloudWatch: a message that is dead-lettered and drained between two
    # runner samples is invisible in the samples but counted in the queue's Sent/Deleted sums.
    by = cw_by_label(cw)
    dlq_cw, dlq_cw_rows = {}, []
    for q in sorted({lab.split(" ")[1] for lab in by if lab.startswith("sqs ") and lab.split(" ")[1].endswith("-dlq")}):
        def s(m):
            pts = (by.get(f"sqs {q} {m}") or {}).get("points", [])
            return sum(v for _, v in pts) if pts else None

        def mx(m):
            pts = (by.get(f"sqs {q} {m}") or {}).get("points", [])
            return max((v for _, v in pts), default=None)
        dlq_cw[q] = {"sent": s("NumberOfMessagesSent"), "received": s("NumberOfMessagesReceived"),
                     "deleted": s("NumberOfMessagesDeleted"), "maxVisible": mx("ApproximateNumberOfMessagesVisible"),
                     "maxAgeOfOldestS": mx("ApproximateAgeOfOldestMessage")}
        first_sent = next((t for t, v in (by.get(f"sqs {q} NumberOfMessagesSent") or {}).get("points", []) if v > 0), None)
        dlq_cw[q]["firstSentUtc"] = iso(first_sent)
        dlq_cw_rows.append([q, dlq_cw[q]["sent"], dlq_cw[q]["received"], dlq_cw[q]["deleted"], dlq_cw[q]["maxVisible"],
                            dlq_cw[q]["maxAgeOfOldestS"], iso(first_sent)])
    cw_why = summary["cloudwatch"].get("unavailable") if cw is None else None
    if cw_why is not None:
        out.omit("dlq_cloudwatch.csv", cw_why)
    else:
        out.csv("dlq_cloudwatch.csv", ["queue", "sent_sum", "received_sum", "deleted_sum", "max_visible",
                                       "max_age_of_oldest_s", "first_sent_utc"], dlq_cw_rows)

    ev_rows = []
    t_first = parse_time(samples[0].get("at")) if samples else None
    t_last = parse_time(samples[-1].get("at")) if samples else None
    # v11: service-events.json through load_data (a failure placeholder or unreadable file gives no events, listed
    # under Collection errors, instead of being iterated as data); the window flag is unknown without samples.
    ev_doc = load_data(files, "service-events.json")
    events_why = unavailable(files, "service-events.json") if ev_doc is None else None
    if ev_doc is not None:
        if not isinstance(ev_doc, dict) or not all(isinstance(v, list) and all(isinstance(e, dict) for e in v)
                                                   for v in ev_doc.values() if v is not None):
            raise DeriveError("service-events.json is not an object of {service: [event objects]}")
        for svc, evs in sorted(ev_doc.items()):
            for e in evs or []:
                t = parse_time(e.get("createdAt"))
                if samples_why is not None:
                    inside = "unknown"
                else:
                    inside = "yes" if t_first is not None and t is not None and t_first - 300 <= t <= t_last + 300 else "no"
                ev_rows.append([iso(t), svc, inside, str(e.get("message", ""))[:300]])
    ev_rows.sort(key=lambda r: (r[0], r[1], r[3]))
    if events_why is not None:
        out.omit("service_events.csv", events_why)
    else:
        out.csv("service_events.csv", ["created_utc", "service", "inside_window_5min_margin", "message"], ev_rows)

    series = []
    for name, pts in sorted(per_svc.items()):
        series.append((f"{name} running", [(t, r) for t, _d, r, _p, _td in pts]))
        series.append((f"{name} desired", [(t, d) for t, d, _r, _p, _td in pts]))
    for name, pts in sorted(per_q.items()):
        if any((v or 0) > 0 or (nv or 0) > 0 for _t, v, nv in pts):
            series.append((f"{name} visible", [(t, v) for t, v, _nv in pts]))
    if samples_why is None:
        out.text("recovery.svg", svg_chart("Failure and recovery: ECS tasks and non-empty queues (runner samples)", "time",
                                           "tasks / messages", series[:8], step=True, markers=True))
    known = samples_why is None
    summary["failureRecovery"] = {
        "failureTrigger": run_ids.get("failureTrigger"),
        "samples": len(samples) if known else None, "sampleErrors": sample_errors if known else None,
        **({"samplesUnavailable": samples_why} if not known else {}),
        "firstSampleUtc": iso(t_first), "lastSampleUtc": iso(t_last),
        "episodes": [{"service": e["service"], "degradedUtc": iso(e["degraded"]), "recoveredUtc": iso(e["recovered"]),
                      "timeToRecoverS": rnd(e["recovered"] - e["degraded"]) if e["recovered"] is not None else None}
                     for e in episodes] if known else None,
        "deadLetterChanges": len(dlq_rows) if known else None,
        "deadLetterCloudWatch": dlq_cw if cw_why is None else None,
        "serviceEventsInWindow": sum(1 for r in ev_rows if r[2] == "yes") if known and events_why is None else None,
        **({"serviceEventsUnavailable": events_why} if events_why is not None else {}),
        "notMeasured": ["idempotency replay (the runner sends no request during the window)",
                        "the worker's job_message_rejected log records (the runner reads no logs)"],
    }


# ---------------------------------------------------------------------------------------------
# Summary and driver
# ---------------------------------------------------------------------------------------------
def summary_md(summary) -> str:
    ce = summary["collectionErrors"]
    lines = [f"# Derived summary: {summary['experimentId']} run {summary['runId']}", "",
             "Generated by experiments/tools/derive.py from the raw results only. Measured values; no interpretation.", ""]
    if ce["count"]:
        lines += [f"**INCOMPLETE COLLECTION: {ce['count']} read(s) failed. The affected values are missing, not zero. "
                  "See \"Collection errors\" below.**", ""]
    ex_status = (summary.get("execution") or {}).get("status")
    if ex_status and ex_status != "SUCCEEDED":
        # v10: a pipeline kind may measure a pipeline execution that did not succeed (C on p15-10k-05, FAILED at
        # NeptuneLoad after the embedding stages). The measured execution's own end state is stated first.
        lines += [f"**PIPELINE EXECUTION {ex_status}: the measured pipeline execution "
                  f"{summary['execution'].get('name') or '(unnamed)'} ended {ex_status}, not SUCCEEDED. Only the states it "
                  f"ran are measured; see failures.csv and stages.csv. This is the source run's status, not this "
                  f"collection's ({summary.get('status')}).**", ""]
    ql = summary.get("queryLoad") or {}
    bd = ql.get("bedrockSynthesis") or {}
    recorded = (ql.get("requestsCsv") or {}).get("abstentionRecorded", False)
    if bd.get("throttles"):
        if recorded:
            tail = (f"{num(ql.get('abstained'))} of {num(ql.get('ok'))} 2xx replies were abstentions (codes "
                    f"{json.dumps(ql.get('abstentionCodes'), sort_keys=True)}); the answered_* columns of levels.csv "
                    "exclude them.")
        else:
            tail = ("requests.csv is the 9-column format (no abstained field), and a throttled query can end as an HTTP 200 "
                    "abstention, so the ok counts and latencies of those periods mix answers and abstentions.")
        lines += [f"**BEDROCK THROTTLED: {num(bd['throttles'])} synthesis call(s) throttled in "
                  f"{bd.get('periodsWithThrottles')} period(s) (AWS/Bedrock InvocationThrottles, account-wide for the model ID). "
                  f"{tail} See bedrock_per_minute.csv.**", ""]
    if bd.get("minutesAboveFirstAttemptBound"):
        lines += [f"**SYNTHESIS CALLS ABOVE THE DESIGN BOUND: {bd['minutesAboveFirstAttemptBound']} minute(s) with more than "
                  f"{bd['firstAttemptBoundPerMinute']} synthesis Invocations (maximum {num(bd['maxInvocationsPerMinute'])}; "
                  f"the {bd.get('firstAttemptBoundExperiment')} design allows {bd['firstAttemptBoundPerMinute']} first "
                  "attempts per minute; retries, faster first attempts or other callers "
                  "can add calls; this is a measured comparison, not a cause). "
                  "See bedrock_per_minute.csv.**", ""]
    if "bedrockQuotas" in ql:
        lines += [f"**BEDROCK QUOTAS (applied value read by the runner at run time): {quotas_text(ql['bedrockQuotas'])}**", ""]
    if recorded and ql.get("abstained"):
        lines += [f"**ABSTENTIONS: {num(ql['abstained'])} of {num(ql['ok'])} 2xx replies were audited abstentions "
                  f"(codes {json.dumps(ql.get('abstentionCodes'), sort_keys=True)}; best-effort from the answer summary, "
                  "the audited code is in the explain record). levels.csv answered_* columns exclude them.**", ""]
    if ql and not recorded and (ql.get("requestsCsv") or {}).get("format") == "requests-csv-9-columns":
        lines += [f"**REQUESTS.CSV FORMAT: {ql['requestsCsv']['description']}.**", ""]
    if ql and (ql.get("requestsCsv") or {}).get("format") in ("absent", "unreadable"):
        lines += [f"**REQUESTS.CSV UNAVAILABLE: {ql['requestsCsv']['description']}. The request tables are omitted (see "
                  "Omitted outputs).**", ""]
    si = summary.get("scaleInputs") or {}
    if si.get("erPreflightUnknownVersions"):
        lines += [f"**ER PREFLIGHT VERSION UNKNOWN: memory preflight line(s) naming "
                  f"{', '.join(si['erPreflightUnknownVersions'])} were refused (not interpreted); {GENERATOR_VERSION} "
                  f"knows {', '.join(ER_PREFLIGHT_COEFFICIENTS)}. See scaleInputs.**", ""]
    if si.get("erPreflightConsistentWithVersionCoefficients") is False:
        lines += ["**ER PREFLIGHT LINE INCONSISTENT: a memory preflight line's liveFloor or recommendedXmx differs from "
                  "the value its own version's coefficients give for its candidates and mentions. See "
                  "scaleInputs.erPreflight.**", ""]
    bp = summary.get("burstProjection")
    if bp:
        lin, quad = bp.get("linear") or {}, bp.get("quadraticSensitivity") or {}
        er = (f"ER at {bp['inputFactor']}x (linear, {bp['preflightVersion']}) needs a recommended -Xmx of "
              f"{num(lin.get('recommendedHeapGiB'))} GiB, "
              f"verdict at 12 GiB {lin.get('verdict')}; quadratic sensitivity (candidates x 25) "
              f"{num(quad.get('recommendedHeapGiB'))} GiB, {quad.get('verdict')}" if lin else
              "ER projection refused (unknown preflight version, see projectionRefused)" if bp.get("projectionRefused")
              else "ER projection not computable (candidate or mention counters not collected)")
        ex = (f"export records {bp['inputFactor']} x {num(bp['exportRecordsDeclared10k'])} = "
              f"{num(bp['exportRecordsProjected'])} against {num(bp['exportMaxRecordsBurst'])}: "
              f"{'fits' if bp['exportFitsBurstLimit'] else 'does not fit'}" if bp["exportRecordsProjected"] is not None else
              "export record total not computable (spark-run-report.json datasets missing)")
        lines += [f"**BURST PRECONDITION (option (a), computed from this run's raw counters; the human decides): {er}; "
                  f"{ex}; all conditions met: {num(bp['allConditionsMet']) or 'unknown'}. See burstProjection.**", ""]
    cap = (summary.get("emr") or {}).get("capacityUsed")
    if cap:
        lines += [f"**EMR CAPACITY USED: {cap['statement']} See emr.capacityUsed.**", ""]
    qs = summary.get("querySet")
    if qs is not None:
        qi = summary.get("querySetInputs") or {}
        lines += [f"**QUERY SET: {qs['questionsLabelled']} labelled question(s), {num(qs['responsesRecorded'])} response(s) "
                  f"and {num(qs['explainRecorded'])} explain record(s) recorded; labels {qi.get('labelSetVersion')} "
                  f"(sha256 {qi.get('labelsSha256')}); {qi.get('questionsBinding')}. Semantic Recall@K is not measured "
                  "(no catalog). Labels come from the served Spark run: serving and planning fidelity, not "
                  "real-world truth.**", ""]
        if qs.get("unavailable"):
            lines += [f"**QUERY SET RAW FILES UNAVAILABLE: {json.dumps(qs['unavailable'], sort_keys=True)}. The "
                      "affected values are missing, not zero.**", ""]
        if qs.get("graphRunMismatches"):
            ge = qs.get("graphRunExpected") or {}
            lines += [f"**GRAPH RUN MISMATCH: {qs['graphRunMismatches']} question(s) were served from a graph run or "
                      f"metric version other than the labels' ({ge.get('graphRunId')}, {ge.get('metricVersion')}); "
                      "their graph values are not scored (null), because served evidence IDs cannot match the labels.**",
                      ""]
        ns = qs.get("notSent") or {}
        if ns.get("notSentQuestionIds") or ns.get("deadlineReached"):
            lines += [f"**QUESTIONS NOT SENT: {len(ns.get('notSentQuestionIds') or [])} question(s) were not asked "
                      f"(deadline reached: {num(ns.get('deadlineReached')) or 'not recorded'}): "
                      f"{', '.join(ns.get('notSentQuestionIds') or []) or 'none listed'}; categories affected: "
                      f"{', '.join(ns.get('notSentCategories') or []) or 'none'}. Their values are missing, not zero.**",
                      ""]
        cp = qs.get("completeness") or {}
        sent = cp.get("questionsSent")
        # Review-report-38 risk (agent-report-134): the runner keeps a run SUCCEEDED when explain calls fail, so derive
        # states it first. Compared with the questions sent (the labelled count when the sent count is unknown).
        base = sent if isinstance(sent, int) else qs.get("questionsLabelled")
        for key, what in (("explainComplete", "EXPLAIN"), ("queryComplete", "QUERY")):
            n = cp.get(key)
            if n is None and base and what == "QUERY" and qs.get("responsesRecorded") is not None:
                # review-report-41 finding 1: responses.jsonl is readable, only the curl exits are unknown.
                lines += [f"**QUERY REPLY COMPLETENESS UNKNOWN: requests.csv curl exits unreadable "
                          f"({qs['responsesRecorded']} responses recorded); query completeness and the values that "
                          "depend on complete query replies are missing, not zero.**", ""]
            elif n is None and base:
                lines += [f"**{what} REPLIES UNKNOWN: no readable raw file gives the {what.lower()} replies of the "
                          f"{base} question(s); the values that depend on them are missing, not zero.**", ""]
            elif isinstance(n, int) and isinstance(base, int) and n < base:
                lines += [f"**{what} INCOMPLETE: {n} of {base} question(s) got a complete {what.lower()} reply "
                          "(HTTP 200, curl exit 0, JSON body; the runner's own count: "
                          f"{num(cp.get('runner' + what.capitalize() + 'Http200')) or 'not recorded'}). "
                          + ("Retrieval lists, plan and identity values of the others are missing, not zero; the "
                             "overall means cover only the questions that define them. "
                             if what == "EXPLAIN" else
                             "Abstention and answer values of the others are missing, not zero. ")
                          + "The runner still records such a run as SUCCEEDED.**", ""]
    lines += ["| Field | Value |", "|---|---|"]

    def cell(v):
        if isinstance(v, (dict, list)):
            v = json.dumps(v, sort_keys=True)
        return str(v if v is not None else "").replace("|", "/").replace("\n", " ")

    def add(k, v):
        lines.append(f"| {k} | {cell(v)} |")

    for k in ("kind", "status", "reason", "commitSha", "region", "startedAt", "endedAt", "costBoundUsd", "datasetSnapshots"):
        add(k, summary.get(k))
    add("collectionErrors", ce["count"] if ce["recordedByRunner"] else f"{ce['count']} (no collectionErrors field in run-record.json)")

    lines += ["", "## Collection errors", ""]
    if not ce["recordedByRunner"]:
        lines.append("run-record.json has no collectionErrors field (a runner older than Phase 15 work order 02). "
                     "Raw files holding a failure placeholder are still listed.")
        lines.append("")
    if ce["entries"]:
        lines += ["| Source | Raw file | Error |", "|---|---|---|"]
        lines += [f"| {cell(e['source'])} | {cell(e['file'])} | {cell(e['error'])} |" for e in ce["entries"]]
    else:
        lines.append("None recorded.")
    if ce["placeholderFilesNotInRunRecord"]:
        lines += ["", "Raw files holding a failure placeholder that run-record.json collectionErrors does not name: "
                  + ", ".join(ce["placeholderFilesNotInRunRecord"])]
    if ce.get("unreadableRawFiles"):
        lines += ["", "Raw files that are empty or do not parse as JSON, JSON Lines or UTF-8 text (listed in "
                  "run-record.json, sha256-checked, not parsed; "
                  "every value derived from them is missing, not zero): " + ", ".join(ce["unreadableRawFiles"])]
    if summary.get("omittedOutputs"):
        lines += ["", "## Omitted outputs", "",
                  "Not written because their raw source gives no data; an empty table would read as none, not as unknown.",
                  "", "| Output | Reason |", "|---|---|"]
        lines += [f"| {cell(o['file'])} | {cell(o['reason'])} |" for o in summary["omittedOutputs"]]
    sh = summary.get("shuffle")
    if sh:
        # v12 (work order 107, decision-18): plain statements of what is and is not recorded about shuffle.
        lines += ["", "## Shuffle", "", f"- {sh['mapreduce']}", f"- {sh['spark']}", f"- {sh['partitions']}"]
    ji = summary.get("mapreduceJobIndex")
    if ji and ji.get("jobs"):
        lines += ["", "## MapReduce job index totals", "",
                  f"From the job-history file names ({ji['source']}; mapreduce_job_index.csv), a source separate from "
                  "the job-history events: "
                  f"{num(ji['jobs'])} jobs ({', '.join(f'{k} {v}' for k, v in ji['statusCounts'].items())}), "
                  f"{num(ji['finishedMaps'])} finished maps, {num(ji['finishedReduces'])} finished reduces, "
                  f"durations summed {num(ji['durationMsSubmitToFinishSum'])} ms submit to finish and "
                  f"{num(ji['durationMsStartToFinishSum'])} ms start to finish. Shuffle bytes and counter totals: "
                  "not in the file name (null, not 0).",
                  "", f"Coverage: {ji['coverage']['note']}."]
    if qs is not None:
        lines += ["", "## Query set: overall (mean and seeded bootstrap 95% interval over questions)", "",
                  "| Metric | Mean | 95% CI | Questions defined |", "|---|---|---|---|"]
        for k, v in qs["overall"].items():
            lines.append(f"| {k} | {num(v['mean']) if v else ''} | "
                         f"{(num(v['ci95Lower']) + ' to ' + num(v['ci95Upper'])) if v else ''} | {v['n'] if v else 0} |")
        lines += ["", f"Over the {qs.get('aggregatedQuestions')} non-probe question(s). Empty cells: no question defines "
                      "the metric (missing, not zero). Graph @K values on the served order are not aggregated."]
        if qs.get("probes"):
            lines += ["", "## Query set: probes (not in any mean)", "",
                      "| Question | Probe | Expected abstain | Abstained | Abstention correct | Identity | Known defect | "
                      "Predicted abstain | Prediction held |", "|---|---|---|---|---|---|---|---|---|"]
            for p in qs["probes"]:
                lines.append(f"| {p['questionId']} | {p['probe']} | {num(p['expectedAbstain'])} | {num(p['abstained'])} | "
                             f"{num(p['abstentionCorrect'])} | {num(p['identityCorrect'])} | {p.get('knownDefect') or ''} | "
                             f"{num(p.get('predictedAbstain'))} | {num(p.get('predictionHeld'))} |")
        if summary.get("querySetQuestions"):
            lines += ["", "| Question | Category | Abstained | Plan exact | Identity | Graph set recall | Semantic P@5 | "
                          "Top-N order | Path | Claim support |", "|---|---|---|---|---|---|---|---|---|---|"]
            for r in summary["querySetQuestions"]:
                lines.append(f"| {r['questionId']} | {r['category']} | {num(r['abstained'])} | {num(r['planExact'])} | "
                             f"{num(r['identityCorrect'])} | {num(r.get('graphSetRecall'))} | "
                             f"{num(r.get('semanticP@5'))} | {num(r['topNExactOrder'])} | {num(r['pathCorrect'])} | "
                             f"{num(r['claimSupport'])} |")
    for section in ("execution", "emr", "jobCounters", "mapreduceJobIndex", "shuffle", "scaleInputs", "burstProjection",
                    "embedding", "queryLoad", "querySetInputs", "querySet", "failureRecovery", "neptune", "cloudwatch"):
        if section in summary and summary[section]:
            lines += ["", f"## {section}", "", "| Field | Value |", "|---|---|"]
            for k, v in summary[section].items():
                if section == "queryLoad" and k in ("levels", "scaling", "bedrockSynthesis"):
                    continue
                if section == "querySet" and k == "overall":
                    continue
                add(k, v)
            if section == "queryLoad":
                for sub in ("scaling", "bedrockSynthesis"):
                    lines += ["", f"### queryLoad.{sub}", "", "| Field | Value |", "|---|---|"]
                    for k, v in summary[section][sub].items():
                        add(k, v)
                lines += ["", "| concurrency | requests | errors | error rate | p50 ms | p95 ms | p99 ms | throughput 1/s "
                              "| answered | abstained | answered p50 ms | answered p95 ms | answered throughput 1/s |",
                          "|---|---|---|---|---|---|---|---|---|---|---|---|---|"]
                for r in summary[section]["levels"] or []:
                    lines.append(f"| {r['level']} | {r['requests']} | {r['errors']} | {num(r['errorRate'])} | {num(r['p50'])} | "
                                 f"{num(r['p95'])} | {num(r['p99'])} | {num(r['throughputRps'])} | {num(r['answered'])} | "
                                 f"{num(r['abstained'])} | {num(r['answeredP50'])} | {num(r['answeredP95'])} | "
                                 f"{num(r['answeredThroughputRps'])} |")
                lines.append("")
                lines.append("Empty answered and abstained cells mean not recorded (9-column requests.csv), not zero.")
    return "\n".join(lines) + "\n"


def derive(raw_dir: str, out_dir: str | None = None, usd_rate: float = DEFAULT_USD_PER_INSTANCE_HOUR,
           generator_path: str | None = None, usd_per_m_input: float = DEFAULT_USD_PER_M_INPUT,
           usd_per_m_output: float = DEFAULT_USD_PER_M_OUTPUT, labels_path: str | None = None) -> str:
    raw_dir = os.path.realpath(raw_dir)
    repo, exp_id, run_id = locate(raw_dir)
    if out_dir is None:
        out_dir = os.path.join(repo, "experiments", exp_id, "derived", run_id)
    check_out_dir(raw_dir, out_dir)
    rec, files, unlisted, rec_sha, repo = load_run(raw_dir)
    kind = rec.get("kind")
    out = Outputs()
    summary = {
        "experimentId": exp_id, "runId": run_id, "kind": kind, "status": rec.get("status"), "reason": rec.get("reason"),
        "commitSha": rec.get("commitSha"), "region": rec.get("region"), "startedAt": rec.get("startedAt"),
        "endedAt": rec.get("endedAt"), "costBoundUsd": rec.get("costBoundUsd"),
        "datasetSnapshots": rec.get("datasetSnapshots"), "runIds": rec.get("runIds"),
        "resourceLimits": rec.get("resourceLimits"),
    }
    summary["collectionErrors"] = collection_issues(rec, files)
    ce = summary["collectionErrors"]
    out.csv("collection_errors.csv", ["source", "raw_file", "error"],
            [[e["source"], e["file"], e["error"]] for e in ce["entries"]])
    cw = load_cloudwatch(files)
    summary["cloudwatch"] = emit_cloudwatch(out, cw, unavailable(files, "cloudwatch.json") if cw is None else None)
    intervals = []
    if kind in PIPELINE_KINDS:
        summary["execution"] = execution_summary(files)
        events = history_events(files)
        if events is None:
            # v11 (review-report-32 finding 1): no history, so the states and failure events are unknown, not 0.
            why = history_unavailable(files)
            for name in ("stages.csv", "failures.csv"):
                out.omit(name, why)
            intervals = None
            summary["execution"].update({"failureEvents": None, "states": None, "historyUnavailable": why})
        else:
            intervals, fails = emit_stages(out, events)
            summary["execution"]["failureEvents"] = len(fails)
            summary["execution"]["states"] = len(intervals)
        if kind == "embedding-backlog":
            derive_embedding(out, files, cw, intervals, summary)
        else:
            derive_emr(out, files, cw, usd_rate, summary, rec)
    elif kind == "query-load":
        derive_query_load(out, files, cw, summary, rec, (usd_per_m_input, usd_per_m_output))
    elif kind == "failure-recovery":
        derive_failure(out, files, cw, summary, rec.get("runIds") or {})
    elif kind == "query-set":
        lp = labels_path or os.path.join(repo, "experiments", exp_id, "labels.json")
        derive_query_set(out, files, cw, summary, rec, lp, repo, (usd_per_m_input, usd_per_m_output))
    else:
        raise DeriveError(f"no derivation for kind {kind!r}")
    derive_neptune(out, cw, intervals, summary)
    summary["omittedOutputs"] = [{"file": n, "reason": r} for n, r in sorted(out.omitted.items())]
    out.json("summary.json", summary)
    out.text("summary.md", summary_md(summary))

    gen = generator_path or os.path.realpath(__file__)
    manifest = {
        "schemaVersion": "scholarchain-experiment-derived-v1",
        "generator": {"path": os.path.relpath(gen, repo).replace(os.sep, "/"), "sha256": sha256_file(gen),
                      "version": GENERATOR_VERSION, "usdPerInstanceHour": usd_rate,
                      "usdPerMillionInputTokens": usd_per_m_input, "usdPerMillionOutputTokens": usd_per_m_output},
        "source": {"rawDirectory": f"experiments/{exp_id}/raw/{run_id}", "runRecordSha256": rec_sha,
                   "status": rec.get("status"), "kind": kind},
        "inputs": [{"path": v["path"], "sha256": v["sha256"]} for _k, v in sorted(files.items())],
        **({"labels": {"path": summary["querySetInputs"]["labelsPath"],
                       "sha256": summary["querySetInputs"]["labelsSha256"]}} if "querySetInputs" in summary else {}),
        "unlistedRawFiles": unlisted,
        "outputs": [{"path": n, "sha256": sha256_bytes(b)} for n, b in sorted(out.files.items())],
        "omittedOutputs": summary["omittedOutputs"],
    }
    out.json("derived-manifest.json", manifest)

    # v11 (review-report-33 finding 2): re-deriving into an existing directory (for example a run derived by an older
    # generator that wrote an output this run omits) must not leave that file next to a manifest that lists it as
    # omitted. Such a file is removed, and only such a file: the candidates are exactly the names in this run's
    # omittedOutputs, which are literal output names in this script (never a path, a glob or a name read from raw
    # data). Every other file in out_dir is left alone. Removal rather than refusal, because a derived directory is
    # regenerable from raw (experiment-engineer law 5) and refusal would need a manual delete step that is not bounded
    # to derive's names. out_dir is never inside a raw tree (check_out_dir above). A directory or other non-file under
    # an omitted name is refused before anything is written.
    stale = []
    for name in sorted(out.omitted):
        if not name or name in (".", "..") or os.path.basename(name) != name or "/" in name or os.sep in name:
            raise AssertionError(f"omitted output name {name!r} is not a plain file name")
        path = os.path.join(out_dir, name)
        if os.path.islink(path) or os.path.isfile(path):
            stale.append((name, path))
        elif os.path.lexists(path):
            raise DeriveError(f"{path} exists and is not a regular file, but this run omits {name} "
                              f"({out.omitted[name]}); remove it by hand or derive into another --out directory")
    os.makedirs(out_dir, exist_ok=True)
    for name, path in stale:
        os.remove(path)
        print(f"REMOVED {path}: a previous derivation wrote it; this run omits it ({out.omitted[name]})",
              file=sys.stderr)
    for name, data in sorted(out.files.items()):
        path = os.path.join(out_dir, name)
        tmp = path + ".partial"
        with open(tmp, "wb") as f:
            f.write(data)
        os.replace(tmp, path)
    return out_dir


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="Derive tables and plots from one experiment run's raw results.")
    ap.add_argument("raw_dir", help="experiments/<id>/raw/<run_id>")
    ap.add_argument("--out", help="output directory (default experiments/<id>/derived/<run_id>; never inside any experiments/<id>/raw/)")
    ap.add_argument("--usd-per-instance-hour", type=float, default=DEFAULT_USD_PER_INSTANCE_HOUR,
                    help="EMR estimate rate per instance-hour (default 0.24: m5.xlarge EC2 + EMR, README toggle table)")
    ap.add_argument("--usd-per-million-input-tokens", type=float, default=DEFAULT_USD_PER_M_INPUT,
                    help="synthesis model input price for the Bedrock estimate (default 1.0: Haiku 4.5 list price, UNVERIFIED)")
    ap.add_argument("--usd-per-million-output-tokens", type=float, default=DEFAULT_USD_PER_M_OUTPUT,
                    help="synthesis model output price for the Bedrock estimate (default 5.0: Haiku 4.5 list price, UNVERIFIED)")
    ap.add_argument("--labels", help="query-set label file (default experiments/<id>/labels.json)")
    a = ap.parse_args(argv)
    try:
        d = derive(a.raw_dir, a.out, a.usd_per_instance_hour, usd_per_m_input=a.usd_per_million_input_tokens,
                   usd_per_m_output=a.usd_per_million_output_tokens, labels_path=a.labels)
    except DeriveError as e:
        print(f"REFUSED {e}", file=sys.stderr)
        return 3
    except (UnicodeDecodeError, csv.Error, OSError) as e:
        # v11 (review-report-32 finding 6): every raw file is decode-checked before a reader opens it, so this is a
        # defect or an I/O failure, not a data gap; it is reported plainly instead of as a traceback. Outputs are
        # written only after every derivation step, so a read failure writes nothing; a write failure can leave
        # part of the output directory replaced.
        print(f"FAILED unexpected {type(e).__name__} while reading or writing: {e}", file=sys.stderr)
        return 4
    print(f"DERIVED {d}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
