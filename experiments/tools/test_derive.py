#!/usr/bin/env python3
"""Self-test of experiments/tools/derive.py on SYNTHETIC raw directories built in a temporary
directory (never under experiments/). Owner: experiment-engineer.

    python3 -I experiments/tools/test_derive.py

Each case builds a run directory shaped like scripts/run-experiment.sh output (run-record.json
with the sha256 of every raw file), derives it, and checks hand-computed values: nearest-rank
percentiles, error rates, throughput, EMR scale-out and scale-in detection and the cost integral,
SQS drain time and redeliveries, ECS time to recover and dead-letter changes. It also checks the
refusals (output inside raw/, a changed raw file, a missing raw file), that raw files are never
modified, and that a second derivation is byte-identical.

Phase 15 work order 02 raw files: collectionErrors and {"error": ...} placeholders shown at the top
of summary.md (also when every soft read failed, and for a record without the field); the EMR
instance timeline, MapReduce job history (de-duplicated, cross-checked against job-counters.json),
Hadoop sub-stage counters, Spark datasets and Neptune series inside the NeptuneLoad state; the
query-api scale-out, scale-in tail, per-target request rate and Bedrock token estimate of D; and
a dead letter that only CloudWatch saw in F.

Phase 15 repair 01 runner changes (derive v4): the 11-column requests.csv (answered, abstained and
outcome-unknown counts, latencies and throughput per level and per minute, abstention codes, the
runIds.requestOutcomes cross-check in both directions) next to a labelled 9-column file; malformed
abstention fields refused; the applied Bedrock quotas (recorded, read failed, not recorded) shown
next to BEDROCK THROTTLED; Hadoop stage counters under hadoop-stage-output-counters-v1 with real
counter names (an OUTPUT_RECORDS decoy is ignored, DERIVED_REJECTED is not a reject) compared per
stage with job-counters.json; job history files kept versus attempted; service_autoscaling
follows_load and request_metric.

Phase 15 repair 02 (derive v5): an --out inside ANOTHER experiment's raw tree (directly, below it, its
raw root, through '..' and through a symlink, and from the command line) is refused with nothing
written; and the paired-series rule with a gap in each pair: SQS Visible + NotVisible (no early
drain), ALB requests per running task level (missing or level 0 leaves the rate empty), the EMR
Core + Task cost integral and provisioned fallback, and the Bedrock estimate with one token series
missing. Skipped timestamps are counted.

Phase 15 work order 14 (derive v8): the 10K and 50K scale inputs (orcid.INPUT_SPLITS, ER blocking and candidate
counters, the oversize membership share against the blocking job's MAP_OUTPUT_RECORDS, the ER step duration, the
export record total of the five datasets embed-enqueue opens, the ER preflight and resources lines found inside a
stage record string of the execution history) and the option (a) projection of A to the 50K input through a mirror
of the ER memory preflight (OK, LOW_HEADROOM and INSUFFICIENT at 12 GiB, its boundaries, and the mirror checked
against the Scala constants); missing inputs give null, never a met condition; B gets no projection.

Phase 15 work order 30 (derive v9): preflight lines keyed by their version token. A v1 line (historical) and a v2 line
(the real 10K line of agent-report-59) are each recomputed with their own version's coefficients; a v2-labelled line
carrying v1 numbers is flagged inconsistent; a line with an unknown version is refused (not interpreted, flagged in
summary.md) and refuses A's burst projection. The projection uses the current version (er-memory-preflight-v2), and
the mirror test pins v2 and the v1 history against MemoryPreflight.scala.

Phase 15 work order 86 (derive v10): a PIPELINE EXECUTION FAILED line at the top of summary.md when the measured
pipeline execution did not succeed (C on p15-10k-05; also B's all-soft-reads-failed case), the embedding model's
AWS/Bedrock series summed when present and empty/null with a note when absent (the voyage provider publishes none),
and A's projection on p15-10k-07's counts with its 6 GiB-heap v2 line (INSUFFICIENT at 12 GiB; the export does not fit).

Phase 15 work order 96 (derive v11): an empty (0-byte) or unparseable raw file is listed under "Collection errors"
(source "unreadable raw file") and every value derived from it stays empty: C with r1's 0-byte emr-instance-groups.json;
B with a 0-byte instance-groups file, a truncated JSON file, non-UTF-8 text and a job-history line that is not JSON (the
cost fallback and the CORE/TASK instance counts null, not 0); D with a 0-byte requests.csv, an unparseable
levels.json and a 0-byte bedrock-quotas.json; and the work order 95 instance-groups shape with its "Source" key read as an ordinary document.

Phase 15 work order 98 (derive v11, review-report-32 findings 1, 5 and 6): a 0-byte or placeholder execution-history.json
and emr-steps.json give null execution failureEvents and states, A/B steps and failedSteps and ER preflight line
counts; C's embed-work sessions, reruns, active seconds and active-session column are null with an unreadable or
placeholder history; D's request counts and recomputed outcomes are null with a 0-byte or absent requests.csv; F's
sample counts are null with an unreadable observations.jsonl, and placeholder service-events.json and cloudwatch.json
are listed, not crashed on or refused. Tables built only from such a file are omitted (omittedOutputs). With instance
groups unavailable, emr_instances.csv leaves role and both flags empty and emr_instance_events.csv is omitted. A
non-UTF-8 or NUL-carrying requests.csv is a Collection errors row, and main reports any other decode error plainly.

Phase 15 work order 101 (derive v11, review-report-33 findings 1-3): without a usable cloudwatch.json the A/B cost and
provisioned paired-series counts and D's per-target period counts are null with a reason (an export with empty series
still gives measured zeros); metrics_long.csv, series_summary.csv and metrics_timeline.csv are listed in
omittedOutputs; re-deriving into a directory that holds an output this run omits removes exactly that file, keeps
every other file, and refuses a directory under an omitted name. All in temporary directories, never the committed r1.

Phase 15 work order 107 (derive v12, decision-18): the MapReduce job index parsed from the job-history file names in
run-record.json collectionErrors (a-p15-10k-07-r1's five real names with %2D job names, FAILED and KILLED jobs, '+' and
multiple escapes, twelve malformed names refused with a reason, a duplicate jobId not counted twice), its totals,
null shuffle and counter values (never 0), mapreduce_job_index.csv omitted with a reason when no name parses, the
Shuffle statement of A and B, and A's EMR CAPACITY USED line (minimum differs, equals, or unknown).
"""

from __future__ import annotations

import contextlib
import csv
import hashlib
import importlib.util
import io
import json
import os
import re
import shutil
import sys
import tempfile
import unittest

sys.dont_write_bytecode = True  # no __pycache__ under experiments/tools
HERE = os.path.dirname(os.path.realpath(__file__))
_spec = importlib.util.spec_from_file_location("derive", os.path.join(HERE, "derive.py"))
derive = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(derive)

T0 = 1795000000  # 2026-11-18T11:06:40Z, an arbitrary synthetic origin


def iso(t):
    return derive.iso(t)


def tree_hashes(root):
    out = {}
    for d, _s, names in os.walk(root):
        for n in names:
            p = os.path.join(d, n)
            with open(p, "rb") as f:
                out[os.path.relpath(p, root)] = hashlib.sha256(f.read()).hexdigest()
    return out


def load_json(path):
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def read_csv(path):
    with open(path, newline="", encoding="utf-8") as f:
        return list(csv.DictReader(f))


def cw_doc(series, period):
    """series: [(label, namespace, metric, stat, [(t, v)])] -> cloudwatch-export-v1."""
    queries, results = [], []
    for i, (label, ns, metric, stat, pts) in enumerate(series, 1):
        qid = f"m{i}"
        queries.append({"Id": qid, "Label": label, "ReturnData": True,
                        "MetricStat": {"Metric": {"Namespace": ns, "MetricName": metric, "Dimensions": []},
                                       "Period": period, "Stat": stat}})
        results.append({"Id": qid, "Label": label, "Timestamps": [iso(t) for t, _ in reversed(pts)],
                        "Values": [v for _, v in reversed(pts)], "StatusCode": "Complete"})
    return {"schemaVersion": "cloudwatch-export-v1", "window": {"start": iso(T0 - 600), "end": iso(T0 + 7200)},
            "queries": queries, "results": results, "messages": []}


class Fixture:
    def __init__(self, base, exp_id, run_id, kind, status="SUCCEEDED", run_ids=None, record_extra=None):
        self.repo = base
        self.exp_id, self.run_id, self.kind, self.status = exp_id, run_id, kind, status
        self.run_ids = run_ids or {"experimentRunId": run_id}
        # Extra run-record.json fields (collectionErrors, resourceLimits); absent by default, as
        # in records written before Phase 15 work order 02.
        self.record_extra = record_extra or {}
        self.raw = os.path.join(base, "experiments", exp_id, "raw", run_id)
        os.makedirs(self.raw)

    def write(self, name, content):
        data = content if isinstance(content, str) else json.dumps(content, indent=2)
        with open(os.path.join(self.raw, name), "w", encoding="utf-8") as f:
            f.write(data)

    def seal(self):
        files = []
        for n in sorted(os.listdir(self.raw)):
            with open(os.path.join(self.raw, n), "rb") as f:
                files.append({"path": f"experiments/{self.exp_id}/raw/{self.run_id}/{n}",
                              "sha256": hashlib.sha256(f.read()).hexdigest()})
        rec = {"schemaVersion": "scholarchain-experiment-run-v1", "experimentId": self.exp_id, "kind": self.kind,
               "runId": self.run_id, "status": self.status, "reason": None if self.status == "SUCCEEDED" else "synthetic",
               "commitSha": "0" * 40, "region": "us-east-1", "startedAt": iso(T0), "endedAt": iso(T0 + 3600),
               "costBoundUsd": 0.1, "datasetSnapshots": {"dblp": "2026-10-03"}, "runIds": self.run_ids,
               "resourceLimits": {}, "metricLocations": {"rawFiles": files, "cloudwatch": {"namespaces": [], "window": {}}}}
        rec.update(self.record_extra)
        self.write("run-record.json", rec)
        return self


def history(states):
    """states: [(name, entered offset, exited offset, task attempts, failed)] -> get-execution-history."""
    events, i = [], 0
    for name, a, b, attempts, failed in states:
        i += 1
        events.append({"id": i, "type": "TaskStateEntered", "timestamp": iso(T0 + a), "stateEnteredEventDetails": {"name": name}})
        for k in range(attempts):
            i += 1
            events.append({"id": i, "type": "TaskScheduled", "timestamp": iso(T0 + a + 1)})
        if failed:
            i += 1
            events.append({"id": i, "type": "TaskFailed", "timestamp": iso(T0 + b - 1),
                           "taskFailedEventDetails": {"error": "States.TaskFailed", "cause": "x" * 400}})
        i += 1
        events.append({"id": i, "type": "TaskStateExited", "timestamp": iso(T0 + b), "stateExitedEventDetails": {"name": name}})
    return {"events": events}


class DeriveTests(unittest.TestCase):
    def setUp(self):
        self.base = tempfile.mkdtemp(prefix="derive-selftest-")

    def tearDown(self):
        shutil.rmtree(self.base, ignore_errors=True)

    # ----------------------------------------------------------------------------------------
    def test_percentile_nearest_rank(self):
        vals = list(range(100, 1700, 100))  # 16 values
        self.assertEqual(derive.percentile(vals, 50), 800)
        self.assertEqual(derive.percentile(vals, 95), 1600)
        self.assertEqual(derive.percentile(vals, 99), 1600)
        self.assertEqual(derive.percentile([5], 50), 5)
        self.assertIsNone(derive.percentile([], 50))
        self.assertEqual(derive.percentile(list(range(1, 101)), 95), 95)

    def test_time_parsing_and_format(self):
        self.assertEqual(derive.parse_time("2026-11-18T04:43:23Z"), derive.parse_time("2026-11-18T04:43:23+00:00"))
        self.assertEqual(derive.iso(derive.parse_time("2026-11-18T04:43:23.681000+00:00")), "2026-11-18T04:43:23.681Z")
        self.assertEqual(derive.iso(T0), "2026-11-18T11:06:40Z")
        self.assertEqual(derive.parse_time(T0), float(T0))

    # ----------------------------------------------------------------------------------------
    def query_load_fixture(self):
        fx = Fixture(self.base, "d-query-load", "selftest-d1", "query-load")
        lines = ["level,client,seq,start_epoch_ms,end_epoch_ms,latency_ms,http_status,curl_exit,query_id_or_error"]
        # Level 1: 16 sequential requests, latencies 100..1600 ms, all 200.
        t = T0 * 1000
        for i in range(16):
            lat = 100 * (i + 1)
            lines.append(f"1,1,{i + 1},{t},{t + lat},{lat},200,0,q-{i}")
            t += lat
        l1_end = t
        # Level 4: 16 requests, 4 clients, latency 1000 ms each; one 503 and one transport failure.
        t = l1_end + 120000
        l4_start = t
        for c in range(4):
            for s in range(4):
                st = t + s * 1000
                code, ce = "200", 0
                if c == 1 and s == 2:
                    code = "503"
                if c == 3 and s == 3:
                    code, ce = "000", 28
                lines.append(f"4,{c + 1},{s + 1},{st},{st + 1000},1000,{code},{ce},x")
        l4_end = t + 4000
        fx.write("requests.csv", "\n".join(lines) + "\n")
        fx.write("levels.json", [{"level": 1, "start": iso(T0), "end": iso(l1_end / 1000)},
                                 {"level": 4, "start": iso(l4_start / 1000), "end": iso(l4_end / 1000)}])
        fx.write("request-body.json", {"question": "synthetic", "mode": "SYNC"})
        m0 = (T0 // 60) * 60
        fx.write("cloudwatch.json", cw_doc([
            ("ecs query-api RunningTaskCount", "ECS/ContainerInsights", "RunningTaskCount", "Average",
             [(m0 + 60 * k, 1.0 if k < 3 else 2.0) for k in range(6)]),
            ("ecs query-api CPUUtilization", "AWS/ECS", "CPUUtilization", "Average", [(m0, 10.0), (m0 + 60, 55.5)]),
            ("dynamodb t ReadThrottleEvents", "AWS/DynamoDB", "ReadThrottleEvents", "Sum", []),
        ], 60))
        return fx.seal()

    def test_query_load_levels(self):
        fx = self.query_load_fixture()
        before = tree_hashes(fx.raw)
        out = derive.derive(fx.raw)
        self.assertEqual(tree_hashes(fx.raw), before, "raw files must not change")
        self.assertTrue(out.endswith(os.path.join("experiments", "d-query-load", "derived", "selftest-d1")))
        rows = {int(r["concurrency"]): r for r in read_csv(os.path.join(out, "levels.csv"))}
        self.assertEqual(rows[1]["p50_ms"], "800")
        self.assertEqual(rows[1]["p95_ms"], "1600")
        self.assertEqual(rows[1]["errors"], "0")
        self.assertEqual(rows[1]["duration_s"], "13.6")  # 100+...+1600 ms
        self.assertEqual(rows[1]["throughput_rps"], str(round(16 / 13.6, 4)))
        self.assertEqual(rows[4]["errors"], "2")
        self.assertEqual(rows[4]["http_5xx"], "1")
        self.assertEqual(rows[4]["transport_errors"], "1")
        self.assertEqual(rows[4]["error_rate"], "0.125")
        self.assertEqual(rows[4]["throughput_rps"], "4")  # 16 requests in 4 s
        ss ={r["label"]: r for r in read_csv(os.path.join(out, "series_summary.csv"))}
        self.assertEqual(ss["dynamodb t ReadThrottleEvents"]["datapoints"], "0", "empty series must stay visible")
        s = load_json(os.path.join(out, "summary.json"))
        self.assertEqual(s["queryLoad"]["maxRunningTasksQueryApi"], 2)
        self.assertEqual(s["queryLoad"]["requests"], 32)
        # A 9-column file (runner before Phase 15 repair 01): read, labelled, answered/abstained missing (not 0).
        ql = s["queryLoad"]
        self.assertEqual(ql["requestsCsv"]["format"], "requests-csv-9-columns")
        self.assertEqual((ql["answered"], ql["abstained"], ql["abstentionCodes"], ql["ok"], ql["outcomeUnknown"]),
                         (None, None, None, 30, 30))
        self.assertEqual((rows[4]["answered"], rows[4]["abstained"], rows[4]["outcome_unknown"], rows[4]["answered_p50_ms"]),
                         ("", "", "14", ""))
        self.assertEqual(read_csv(os.path.join(out, "abstention_codes.csv")), [])
        self.assertIsNone(ql["requestOutcomes"]["runner"])
        self.assertIsNone(ql["requestOutcomes"]["agree"])
        self.assertTrue(any("9-column requests.csv has no abstained field" in n for n in ql["notMeasured"]))
        self.assertEqual(ql["bedrockQuotas"]["quotas"], [])
        self.assertIn("older than Phase 15 repair 01", ql["bedrockQuotas"]["status"])
        with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
            md = f.read()
        self.assertIn("**REQUESTS.CSV FORMAT: 9 columns", md)
        self.assertIn("**BEDROCK QUOTAS (applied value read by the runner at run time): not recorded", md)
        self.assertNotIn("ABSTENTIONS:", md)
        self.assertEqual(read_csv(os.path.join(out, "requests_per_minute.csv"))[0]["answered"], "")
        timeline = read_csv(os.path.join(out, "metrics_timeline.csv"))
        self.assertEqual(len(timeline), 6)
        self.assertTrue(all(r["timestamp_utc"].endswith("Z") for r in timeline))
        for name in ("latency_by_level.svg", "throughput_by_level.svg", "requests_timeline.svg", "ecs_tasks.svg"):
            with open(os.path.join(out, name), encoding="utf-8") as f:
                self.assertTrue(f.read().startswith("<svg"))

    def test_deterministic_output(self):
        fx = self.query_load_fixture()
        out = derive.derive(fx.raw)
        first = tree_hashes(out)
        out2 = derive.derive(fx.raw)
        self.assertEqual(out, out2)
        self.assertEqual(tree_hashes(out2), first)
        man = load_json(os.path.join(out, "derived-manifest.json"))
        self.assertEqual(len(man["inputs"]), 4)
        self.assertEqual(man["unlistedRawFiles"], [])
        self.assertEqual(man["generator"]["version"], "scholarchain-experiment-derive-v13")

    def test_refuses_output_inside_raw(self):
        fx = self.query_load_fixture()
        with self.assertRaises(derive.DeriveError):
            derive.derive(fx.raw, os.path.join(fx.raw, "derived"))
        with self.assertRaises(derive.DeriveError):
            derive.derive(fx.raw, os.path.join(self.base, "experiments", "d-query-load", "raw", "other"))
        self.assertFalse(os.path.exists(os.path.join(fx.raw, "derived")))

    def test_refuses_output_inside_another_experiments_raw_tree(self):
        # Phase 15 repair 02, M2: --out in ANY experiments/<id>/raw tree is refused, after realpath.
        fx = self.query_load_fixture()
        other_exp = os.path.join(self.base, "experiments", "a-pipeline-baseline")
        other_run = os.path.join(other_exp, "raw", "R0")
        os.makedirs(other_run)
        with open(os.path.join(other_run, "run-record.json"), "w", encoding="utf-8") as f:
            f.write("{}\n")
        before = tree_hashes(other_exp)
        targets = [other_run,                                                    # another experiment's run directory
                   os.path.join(other_run, "derived"),                           # below it, not yet existing
                   os.path.join(other_exp, "raw"),                               # its raw root
                   os.path.join(fx.raw, "..", "..", "..", "a-pipeline-baseline", "raw", "R0")]  # through '..'
        link = os.path.join(self.base, "out-link")
        os.symlink(other_run, link)
        targets.append(link)                                                     # through a symlink
        targets.append(os.path.join(link, "sub"))
        for t in targets:
            with self.assertRaisesRegex(derive.DeriveError, "immutable raw tree", msg=t):
                derive.derive(fx.raw, t)
        err = io.StringIO()
        with contextlib.redirect_stderr(err):
            self.assertEqual(derive.main([fx.raw, "--out", other_run]), 3)
        self.assertIn("REFUSED", err.getvalue())
        self.assertIn(os.path.realpath(os.path.join(other_exp, "raw")), err.getvalue())
        self.assertEqual(tree_hashes(other_exp), before, "nothing was written into the other raw tree")
        self.assertFalse(os.path.exists(os.path.join(other_run, "derived")))
        self.assertFalse(os.path.exists(os.path.join(self.base, "experiments", "d-query-load", "derived")),
                         "the refusal happens before anything is written")
        # Controls: another experiment's derived/ and a directory merely named raw outside experiments/<id>/ are allowed.
        ok1 = derive.derive(fx.raw, os.path.join(other_exp, "derived", "selftest-d1"))
        self.assertTrue(os.path.isfile(os.path.join(ok1, "summary.json")))
        ok2 = derive.derive(fx.raw, os.path.join(self.base, "scratch", "raw", "x"))
        self.assertTrue(os.path.isfile(os.path.join(ok2, "summary.json")))
        self.assertEqual(tree_hashes(os.path.join(other_exp, "raw")), {"R0/run-record.json": before["raw/R0/run-record.json"]})

    def test_refuses_changed_or_missing_raw_file(self):
        fx = self.query_load_fixture()
        with open(os.path.join(fx.raw, "requests.csv"), "a") as f:
            f.write("1,1,99,0,1,1,200,0,tampered\n")
        with self.assertRaisesRegex(derive.DeriveError, "sha256 mismatch"):
            derive.derive(fx.raw)
        os.remove(os.path.join(fx.raw, "requests.csv"))
        with self.assertRaisesRegex(derive.DeriveError, "missing"):
            derive.derive(fx.raw)

    def test_refuses_wrong_layout(self):
        d = os.path.join(self.base, "elsewhere", "run1")
        os.makedirs(d)
        with self.assertRaises(derive.DeriveError):
            derive.derive(d)

    # ----------------------------------------------------------------------------------------
    def test_pipeline_capacity_events_and_cost(self):
        fx = Fixture(self.base, "b-pipeline-burst", "selftest-b1", "pipeline-burst", status="SUCCEEDED")
        fx.write("execution.json", {"name": "run-x", "status": "SUCCEEDED", "startDate": iso(T0), "stopDate": iso(T0 + 1800)})
        fx.write("execution-history.json", history([("CreateCluster", 0, 300, 1, False), ("HadoopStage", 300, 900, 1, False),
                                                    ("SparkStage", 900, 1200, 2, True)]))
        # Cluster lives T0 .. T0+1500. Capacity at 300 s: running core 1,2,2,1 ; requested 1,3,3,1.
        fx.write("emr-cluster.json", {"Cluster": {"Id": "j-SYNTH", "NormalizedInstanceHours": 24,
                                                  "Status": {"State": "TERMINATED", "StateChangeReason": {"Message": "Steps completed"},
                                                             "Timeline": {"CreationDateTime": iso(T0), "ReadyDateTime": iso(T0 + 240),
                                                                          "EndDateTime": iso(T0 + 1500)}}}})
        fx.write("emr-steps.json", {"Steps": [
            {"Name": "spark", "Status": {"State": "FAILED", "Timeline": {"StartDateTime": iso(T0 + 900), "EndDateTime": iso(T0 + 1200)},
                                         "FailureDetails": {"Reason": "synthetic"}}},
            {"Name": "hadoop", "Status": {"State": "COMPLETED", "Timeline": {"StartDateTime": iso(T0 + 300), "EndDateTime": iso(T0 + 900)}}}]})
        fx.write("emr-instance-groups.json", {"InstanceGroups": [
            {"Name": "core", "InstanceGroupType": "CORE", "Market": "ON_DEMAND", "InstanceType": "m5.xlarge", "RequestedInstanceCount": 1, "RunningInstanceCount": 0},
            {"Name": "primary", "InstanceGroupType": "MASTER", "Market": "ON_DEMAND", "InstanceType": "m5.xlarge", "RequestedInstanceCount": 1, "RunningInstanceCount": 0}]})
        fx.write("emr-managed-scaling.json", {"ManagedScalingPolicy": {"ComputeLimits": {"UnitType": "Instances", "MinimumCapacityUnits": 1, "MaximumCapacityUnits": 3}}})
        ts = [T0 + 300 * k for k in range(4)]
        fx.write("cloudwatch.json", cw_doc([
            ("emr TotalNodesRunning", "AWS/ElasticMapReduce", "TotalNodesRunning", "Maximum", list(zip(ts, [1.0, 2.0, 2.0, 1.0]))),
            ("emr TotalNodesRequested", "AWS/ElasticMapReduce", "TotalNodesRequested", "Maximum", list(zip(ts, [1.0, 3.0, 3.0, 1.0]))),
            ("emr CoreNodesRunning", "AWS/ElasticMapReduce", "CoreNodesRunning", "Maximum", list(zip(ts, [1.0, 2.0, 2.0, 1.0]))),
            ("emr ContainerPending", "AWS/ElasticMapReduce", "ContainerPending", "Maximum", list(zip(ts, [0.0, 12.0, 3.0, 0.0]))),
            ("emr TaskNodesRunning", "AWS/ElasticMapReduce", "TaskNodesRunning", "Maximum", []),
        ], 300))
        fx.seal()
        out = derive.derive(fx.raw)
        ev = read_csv(os.path.join(out, "scale_events.csv"))
        running = [e for e in ev if e["metric"] == "TotalNodesRunning"]
        self.assertEqual([(e["direction"], e["delta"]) for e in running], [("scale-out", "1"), ("scale-in", "-1")])
        self.assertEqual(running[0]["timestamp_utc"], iso(T0 + 300))
        self.assertEqual(running[1]["timestamp_utc"], iso(T0 + 900))
        requested = [e for e in ev if e["metric"] == "TotalNodesRequested"]
        self.assertEqual([e["delta"] for e in requested], ["2", "-2"])
        self.assertEqual(ev[-1]["event_type"], "termination")
        s = load_json(os.path.join(out, "summary.json"))
        self.assertEqual(s["emr"]["provisionedSeries"], "TotalNodesRunning")
        self.assertEqual((s["emr"]["scaleOutEventsProvisioned"], s["emr"]["scaleInEventsProvisioned"]), (1, 1))
        self.assertEqual((s["emr"]["scaleOutEventsRequested"], s["emr"]["scaleInEventsRequested"]), (1, 1))
        self.assertEqual(s["emr"]["firstScaleOutUtc"], iso(T0 + 300))
        self.assertEqual(s["emr"]["maxContainerPending"], 12)
        # v11: a file without a Source key is a ListInstanceGroups response of an older runner.
        self.assertEqual(s["emr"]["instanceGroupsSource"],
                         "no Source key (the ListInstanceGroups response of a runner before Phase 15 work order 95)")
        cost = load_json(os.path.join(out, "cost_estimate.json"))
        # TaskNodesRunning has no datapoint at all, so no timestamp has both series (Phase 15 repair 02, M3): the
        # empty series is not read as 0 task nodes, and the integral falls back to the requested CORE count (1) x
        # lifetime. Primary 1500 s + core 1 x 1500 s.
        self.assertTrue(cost["method"].startswith("fallback"), cost["method"])
        self.assertIn("no timestamp at which both CoreNodesRunning and TaskNodesRunning have a datapoint", cost["method"])
        self.assertEqual((cost["pairedTimestamps"], cost["timestampsSkippedOneSeriesMissing"]), (0, 4))
        # Fallback: the coverage fields do not apply (null), never a claim of completeness (review-report-03 N2).
        self.assertIsNone(cost["integralOmitsPeriods"])
        self.assertIsNone(cost["integralCoveredSeconds"])
        self.assertIsNone(cost["integralCoverageFraction"])
        self.assertIn("not applicable", cost["integralBoundNote"])
        self.assertAlmostEqual(cost["instanceHours"], round((1500 + 1500) / 3600, 4))
        self.assertAlmostEqual(cost["estimatedUsd"], round((1500 + 1500) / 3600 * 0.24, 4))
        self.assertEqual(s["emr"]["costIntegralTimestampsSkippedOneSeriesMissing"], 4)
        self.assertIsNone(s["emr"]["provisionedTimestampsSkippedOneSeriesMissing"])  # TotalNodesRunning is used
        steps = read_csv(os.path.join(out, "emr_steps.csv"))
        self.assertEqual([r["name"] for r in steps], ["hadoop", "spark"])
        self.assertEqual(s["emr"]["failedSteps"], 1)
        stages = read_csv(os.path.join(out, "stages.csv"))
        self.assertEqual(stages[2]["task_attempts"], "2")
        fails = read_csv(os.path.join(out, "failures.csv"))
        self.assertEqual(len(fails), 1)
        self.assertTrue(fails[0]["cause_truncated"].endswith("..."))

    # ----------------------------------------------------------------------------------------
    # Review-report-03 N2: periods with no datapoint in EITHER series (an uncovered leading period, for example while
    # EMR has not published yet) are not "skipped" timestamps, but the integral still omits them.
    def test_emr_cost_uncovered_leading_period(self):
        fx = Fixture(self.base, "a-pipeline-baseline", "selftest-a-lead", "pipeline-baseline")
        fx.write("execution.json", {"name": "run-x", "status": "SUCCEEDED", "startDate": iso(T0), "stopDate": iso(T0 + 1500)})
        fx.write("execution-history.json", history([("CreateCluster", 0, 300, 1, False), ("HadoopStage", 300, 1400, 1, False)]))
        fx.write("emr-cluster.json", {"Cluster": {"Id": "j-LEAD", "Status": {"State": "TERMINATED", "Timeline": {
            "CreationDateTime": iso(T0), "ReadyDateTime": iso(T0 + 240), "EndDateTime": iso(T0 + 1500)}}}})
        fx.write("emr-instance-groups.json", {"InstanceGroups": [
            {"Name": "core", "InstanceGroupType": "CORE", "RequestedInstanceCount": 1},
            {"Name": "task-spot", "InstanceGroupType": "TASK", "RequestedInstanceCount": 0},
            {"Name": "primary", "InstanceGroupType": "MASTER", "RequestedInstanceCount": 1}]})
        # The reviewer's failure input: both series only at T0+600, T0+900, T0+1200 (period 300), lifetime T0..T0+1500.
        lead = [T0 + 600, T0 + 900, T0 + 1200]
        fx.write("cloudwatch.json", cw_doc([
            ("emr TotalNodesRunning", "AWS/ElasticMapReduce", "TotalNodesRunning", "Maximum", [(t, 2.0) for t in lead]),
            ("emr CoreNodesRunning", "AWS/ElasticMapReduce", "CoreNodesRunning", "Maximum", [(t, 1.0) for t in lead]),
            ("emr TaskNodesRunning", "AWS/ElasticMapReduce", "TaskNodesRunning", "Maximum", [(t, 0.0) for t in lead]),
        ], 300))
        fx.seal()
        out = derive.derive(fx.raw)
        cost = load_json(os.path.join(out, "cost_estimate.json"))
        self.assertEqual((cost["pairedTimestamps"], cost["timestampsSkippedOneSeriesMissing"]), (3, 0))
        # No timestamp is skipped, yet the leading 600 s of the 1500 s lifetime are not covered: the flag must say so.
        self.assertIs(cost["integralOmitsPeriods"], True)
        self.assertEqual(cost["integralCoveredSeconds"], 900)
        self.assertEqual(cost["clusterLifetimeSeconds"], 1500)
        self.assertEqual(cost["integralCoverageFraction"], 0.6)
        self.assertIn("Maximum-per-period integral", cost["integralBoundNote"])
        self.assertIn("not a bound on the real worker-hours", cost["method"])
        # Workers 1 x 900 s, primary 1500 s.
        self.assertAlmostEqual(cost["instanceHours"], round((1500 + 900) / 3600, 4))
        s = load_json(os.path.join(out, "summary.json"))["emr"]
        self.assertIs(s["costIntegralOmitsPeriods"], True)
        self.assertEqual(s["costIntegralCoverageFraction"], 0.6)

    def test_emr_cost_full_coverage_not_flagged(self):
        # Control for N2: paired periods that cover the whole lifetime (the last one clipped at the end) are complete.
        fx = Fixture(self.base, "a-pipeline-baseline", "selftest-a-full", "pipeline-baseline")
        fx.write("execution.json", {"name": "run-x", "status": "SUCCEEDED", "startDate": iso(T0), "stopDate": iso(T0 + 1400)})
        fx.write("execution-history.json", history([("CreateCluster", 0, 300, 1, False)]))
        fx.write("emr-cluster.json", {"Cluster": {"Id": "j-FULL", "Status": {"State": "TERMINATED", "Timeline": {
            "CreationDateTime": iso(T0 + 100), "ReadyDateTime": iso(T0 + 240), "EndDateTime": iso(T0 + 1400)}}}})
        fx.write("emr-instance-groups.json", {"InstanceGroups": [
            {"Name": "core", "InstanceGroupType": "CORE", "RequestedInstanceCount": 1},
            {"Name": "primary", "InstanceGroupType": "MASTER", "RequestedInstanceCount": 1}]})
        full = [T0 + 300 * k for k in range(5)]  # periods T0 .. T0+1500 cover the lifetime T0+100 .. T0+1400
        fx.write("cloudwatch.json", cw_doc([
            ("emr CoreNodesRunning", "AWS/ElasticMapReduce", "CoreNodesRunning", "Maximum", [(t, 1.0) for t in full]),
            ("emr TaskNodesRunning", "AWS/ElasticMapReduce", "TaskNodesRunning", "Maximum", [(t, 0.0) for t in full]),
        ], 300))
        fx.seal()
        out = derive.derive(fx.raw)
        cost = load_json(os.path.join(out, "cost_estimate.json"))
        self.assertIs(cost["integralOmitsPeriods"], False)
        self.assertEqual((cost["integralCoveredSeconds"], cost["clusterLifetimeSeconds"]), (1300, 1300))
        self.assertEqual(cost["integralCoverageFraction"], 1)
        self.assertAlmostEqual(cost["instanceHours"], round((1300 + 1300) / 3600, 4))

    # ----------------------------------------------------------------------------------------
    def test_embedding_drain_and_retries(self):
        fx = Fixture(self.base, "c-embedding-backlog", "selftest-c1", "embedding-backlog")
        fx.write("execution.json", {"name": "run-x", "status": "SUCCEEDED", "startDate": iso(T0), "stopDate": iso(T0 + 3000)})
        fx.write("execution-history.json", history([("EmbedEnqueue", 0, 50, 1, False), ("EmbedWork", 60, 210, 1, False),
                                                    ("EmbedWork", 1410, 1460, 1, False)]))
        ts = [T0 + 60 * k for k in range(26)]

        def at(vals):
            return [(ts[k], float(v)) for k, v in vals.items()]
        q = "scholarchain-course-embedding"
        fx.write("cloudwatch.json", cw_doc([
            (f"sqs {q} ApproximateNumberOfMessagesVisible", "AWS/SQS", "ApproximateNumberOfMessagesVisible", "Maximum",
             at({0: 0, 1: 222, 2: 100, 3: 2, 4: 2, 23: 2, 24: 0, 25: 0})),
            (f"sqs {q} ApproximateNumberOfMessagesNotVisible", "AWS/SQS", "ApproximateNumberOfMessagesNotVisible", "Maximum",
             at({0: 0, 1: 0, 2: 60, 3: 78, 4: 78, 23: 0, 24: 0, 25: 0})),
            (f"sqs {q} NumberOfMessagesSent", "AWS/SQS", "NumberOfMessagesSent", "Sum", at({0: 0, 1: 222})),
            (f"sqs {q} NumberOfMessagesReceived", "AWS/SQS", "NumberOfMessagesReceived", "Sum", at({2: 222, 23: 79})),
            (f"sqs {q} NumberOfMessagesDeleted", "AWS/SQS", "NumberOfMessagesDeleted", "Sum", at({2: 100, 3: 43, 23: 79})),
            (f"sqs {q}-dlq ApproximateNumberOfMessagesVisible", "AWS/SQS", "ApproximateNumberOfMessagesVisible", "Maximum", at({0: 0, 25: 0})),
        ], 60))
        fx.seal()
        out = derive.derive(fx.raw)
        s = load_json(os.path.join(out, "summary.json"))["embedding"]
        self.assertEqual(s["queue"], q)
        self.assertEqual(s["deadLetterQueue"], q + "-dlq")
        self.assertEqual(s["messagesSent"], 222)
        self.assertEqual(s["redeliveriesReceivedMinusDeleted"], 79)
        self.assertEqual(s["peakBacklog"], 222)
        self.assertEqual(s["drainTimeS_cloudwatch"], 23 * 60)  # first sent at ts[1], drained at ts[24]
        self.assertEqual(s["drainTimeS_history_enqueueExit_to_lastSessionExit"], 1410)
        self.assertEqual(s["embedWorkSessions"], 2)
        self.assertEqual(s["sessionReruns"], 1)
        self.assertEqual(s["embedWorkActiveSeconds"], 200)
        self.assertEqual(s["throughputMessagesPerActiveSecond"], round(222 / 200, 4))
        self.assertEqual(s["maxDeadLetterVisible"], 0)
        # v10: no AWS/Bedrock embedding series in the export (the voyage provider publishes none): empty and null,
        # never 0, with the note.
        self.assertEqual((s["embeddingModelSeries"], s["embeddingModelInvocations"], s["embeddingModelThrottles"]),
                         ([], None, None))
        self.assertTrue(s["embeddingModelCallsNote"].startswith("no AWS/Bedrock embedding series in the export"))
        with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
            md = f.read()
        self.assertNotIn("PIPELINE EXECUTION", md)  # the execution SUCCEEDED
        self.assertIn("| embeddingModelInvocations |  |", md)
        rows = read_csv(os.path.join(out, "queue_timeline.csv"))
        self.assertEqual(rows[2]["embed_work_sessions_active_history"], "1")  # [T0+120, T0+180) overlaps session 1
        self.assertEqual(len(rows), 8)  # only timestamps with at least one datapoint
        self.assertEqual(rows[4]["embed_work_sessions_active_history"], "0")  # T0+240: between sessions
        self.assertEqual(rows[5]["timestamp_utc"], iso(T0 + 1380))
        self.assertEqual(rows[5]["embed_work_sessions_active_history"], "1")  # session 2 starts at T0+1410

    # ----------------------------------------------------------------------------------------
    # Phase 15 repair 02, M3: paired series. A sum or ratio of two CloudWatch series uses a timestamp only when
    # both have a datapoint; the others are counted, and a missing value is never read as 0.
    def test_emr_paired_series_gap(self):
        fx = Fixture(self.base, "a-pipeline-baseline", "selftest-a-gap", "pipeline-baseline")
        fx.write("execution.json", {"name": "run-x", "status": "SUCCEEDED", "startDate": iso(T0), "stopDate": iso(T0 + 1500)})
        fx.write("execution-history.json", history([("CreateCluster", 0, 300, 1, False), ("HadoopStage", 300, 1400, 1, False)]))
        fx.write("emr-cluster.json", {"Cluster": {"Id": "j-GAP", "Status": {"State": "TERMINATED", "Timeline": {
            "CreationDateTime": iso(T0), "ReadyDateTime": iso(T0 + 240), "EndDateTime": iso(T0 + 1500)}}}})
        fx.write("emr-instance-groups.json", {"InstanceGroups": [
            {"Name": "core", "InstanceGroupType": "CORE", "RequestedInstanceCount": 1},
            {"Name": "task-spot", "InstanceGroupType": "TASK", "RequestedInstanceCount": 0},
            {"Name": "primary", "InstanceGroupType": "MASTER", "RequestedInstanceCount": 1}]})
        ts = [T0 + 300 * k for k in range(5)]
        # k:     0    1    2     3     4
        # core:  1    2    2     -     2
        # task:  0    1    -     1     0      -> paired at k = 0, 1, 4 (sums 1, 3, 2); k = 2 and 3 skipped
        fx.write("cloudwatch.json", cw_doc([
            ("emr TotalNodesRunning", "AWS/ElasticMapReduce", "TotalNodesRunning", "Maximum", []),
            ("emr CoreNodesRunning", "AWS/ElasticMapReduce", "CoreNodesRunning", "Maximum",
             [(ts[0], 1.0), (ts[1], 2.0), (ts[2], 2.0), (ts[4], 2.0)]),
            ("emr TaskNodesRunning", "AWS/ElasticMapReduce", "TaskNodesRunning", "Maximum",
             [(ts[0], 0.0), (ts[1], 1.0), (ts[3], 1.0), (ts[4], 0.0)]),
        ], 300))
        fx.seal()
        out = derive.derive(fx.raw)
        cost = load_json(os.path.join(out, "cost_estimate.json"))
        self.assertTrue(cost["method"].startswith("primary x lifetime + integral"), cost["method"])
        self.assertEqual((cost["pairedTimestamps"], cost["timestampsSkippedOneSeriesMissing"]), (3, 2))
        self.assertIs(cost["integralOmitsPeriods"], True)
        # Paired periods k = 0, 1, 4 cover 900 of the 1500 lifetime seconds.
        self.assertEqual((cost["integralCoveredSeconds"], cost["clusterLifetimeSeconds"]), (900, 1500))
        self.assertEqual(cost["integralCoverageFraction"], 0.6)
        # Workers 1x300 + 3x300 + 2x300 = 1800 s (filling the gaps with 0 would give 2700 s); primary 1500 s.
        self.assertAlmostEqual(cost["instanceHours"], round((1500 + 1800) / 3600, 4))
        self.assertAlmostEqual(cost["estimatedUsd"], round((1500 + 1800) / 3600 * 0.24, 4))
        s = load_json(os.path.join(out, "summary.json"))["emr"]
        self.assertEqual(s["costIntegralTimestampsSkippedOneSeriesMissing"], 2)
        # Provisioned capacity falls back to Core + Task, also paired: 1 -> 3 -> 2 (gap-filled: 1, 3, 2, 1, 2).
        self.assertEqual(s["provisionedSeries"], "CoreNodesRunning+TaskNodesRunning")
        self.assertEqual(s["provisionedTimestampsSkippedOneSeriesMissing"], 2)
        self.assertEqual((s["scaleOutEventsProvisioned"], s["scaleInEventsProvisioned"]), (1, 1))
        self.assertEqual((s["firstScaleOutUtc"], s["firstScaleInUtc"]), (iso(ts[1]), iso(ts[4])))

    def test_embedding_backlog_paired_series_gap(self):
        fx = Fixture(self.base, "c-embedding-backlog", "selftest-c-gap", "embedding-backlog")
        fx.write("execution.json", {"name": "run-x", "status": "SUCCEEDED", "startDate": iso(T0), "stopDate": iso(T0 + 600)})
        fx.write("execution-history.json", history([("EmbedEnqueue", 0, 50, 1, False), ("EmbedWork", 60, 400, 1, False)]))
        ts = [T0 + 60 * k for k in range(7)]
        q = "scholarchain-course-embedding"
        # k:        0    1    2    3    4    5    6
        # visible:  0  100   50    0    -    0    0
        # in flight 0    0   40    -   30    5    0   -> k = 3 (Visible 0, in-flight unknown) and k = 4 skipped
        fx.write("cloudwatch.json", cw_doc([
            (f"sqs {q} ApproximateNumberOfMessagesVisible", "AWS/SQS", "ApproximateNumberOfMessagesVisible", "Maximum",
             [(ts[k], float(v)) for k, v in ((0, 0), (1, 100), (2, 50), (3, 0), (5, 0), (6, 0))]),
            (f"sqs {q} ApproximateNumberOfMessagesNotVisible", "AWS/SQS", "ApproximateNumberOfMessagesNotVisible", "Maximum",
             [(ts[k], float(v)) for k, v in ((0, 0), (1, 0), (2, 40), (4, 30), (5, 5), (6, 0))]),
            (f"sqs {q} NumberOfMessagesSent", "AWS/SQS", "NumberOfMessagesSent", "Sum", [(ts[0], 0.0), (ts[1], 100.0)]),
        ], 60))
        fx.seal()
        out = derive.derive(fx.raw)
        s = load_json(os.path.join(out, "summary.json"))["embedding"]
        self.assertEqual((s["peakBacklog"], s["peakBacklogUtc"]), (100, iso(ts[1])))
        # Drained at k = 6, not at k = 3 where only Visible = 0 is known.
        self.assertEqual(s["drainedUtc"], iso(ts[6]))
        self.assertEqual(s["drainTimeS_cloudwatch"], 300)
        self.assertEqual((s["backlogPairedTimestamps"], s["backlogTimestampsSkippedOneSeriesMissing"]), (5, 2))
        rows = {r["timestamp_utc"]: r for r in read_csv(os.path.join(out, "queue_timeline.csv"))}
        self.assertEqual((rows[iso(ts[3])]["visible"], rows[iso(ts[3])]["in_flight"], rows[iso(ts[3])]["backlog"]), ("0", "", ""))
        self.assertEqual((rows[iso(ts[4])]["visible"], rows[iso(ts[4])]["in_flight"], rows[iso(ts[4])]["backlog"]), ("", "30", ""))
        self.assertEqual(rows[iso(ts[2])]["backlog"], "90")
        self.assertEqual(rows[iso(ts[6])]["backlog"], "0")

    # v10 (work order 86): C's source may be a pipeline execution that FAILED after its embedding stages (p15-10k-05
    # failed at NeptuneLoad). The FAILED end state is stated first in summary.md; the embedding states are still
    # measured. With a bedrock provider the export holds the embedding model's AWS/Bedrock series, summed here.
    def test_embedding_failed_source_and_bedrock_model_series(self):
        fx = Fixture(self.base, "c-embedding-backlog", "selftest-c-failed", "embedding-backlog")
        fx.write("execution.json", {"name": "run-c5", "status": "FAILED", "startDate": iso(T0), "stopDate": iso(T0 + 3000)})
        fx.write("execution-history.json", history([("EmbedEnqueue", 0, 600, 1, False), ("EmbedWork", 660, 2580, 1, False),
                                                    ("EmbedWork", 2700, 2760, 1, False),
                                                    ("NeptuneLoad", 2800, 2810, 1, True)]))
        ts = [T0 + 60 * k for k in range(50)]
        q = "scholarchain-course-embedding"
        fx.write("cloudwatch.json", cw_doc([
            (f"sqs {q} ApproximateNumberOfMessagesVisible", "AWS/SQS", "ApproximateNumberOfMessagesVisible", "Maximum",
             [(ts[0], 0.0), (ts[10], 1000.0), (ts[30], 50.0), (ts[46], 0.0)]),
            (f"sqs {q} ApproximateNumberOfMessagesNotVisible", "AWS/SQS", "ApproximateNumberOfMessagesNotVisible", "Maximum",
             [(ts[0], 0.0), (ts[10], 0.0), (ts[30], 0.0), (ts[46], 0.0)]),
            (f"sqs {q} NumberOfMessagesSent", "AWS/SQS", "NumberOfMessagesSent", "Sum", [(ts[5], 400.0), (ts[9], 600.0)]),
            (f"sqs {q} NumberOfMessagesReceived", "AWS/SQS", "NumberOfMessagesReceived", "Sum", [(ts[20], 1000.0)]),
            (f"sqs {q} NumberOfMessagesDeleted", "AWS/SQS", "NumberOfMessagesDeleted", "Sum", [(ts[20], 1000.0)]),
            ("bedrock embedding Invocations", "AWS/Bedrock", "Invocations", "Sum", [(ts[15], 30.0), (ts[16], 30.0)]),
            ("bedrock embedding InvocationThrottles", "AWS/Bedrock", "InvocationThrottles", "Sum", [(ts[15], 0.0), (ts[16], 2.0)]),
            ("bedrock embedding InputTokenCount", "AWS/Bedrock", "InputTokenCount", "Sum", []),
        ], 60))
        fx.seal()
        out = derive.derive(fx.raw)
        summ = load_json(os.path.join(out, "summary.json"))
        s = summ["embedding"]
        self.assertEqual((summ["status"], summ["execution"]["status"], summ["execution"]["failureEvents"]),
                         ("SUCCEEDED", "FAILED", 1))
        self.assertEqual((s["messagesSent"], s["peakBacklog"], s["embedWorkSessions"], s["sessionReruns"]), (1000, 1000, 2, 1))
        # Drained at ts[46] (both series 0), not at ts[30] (50 visible): 46 - 5 = 41 periods after the first send.
        self.assertEqual((s["drainedUtc"], s["drainTimeS_cloudwatch"]), (iso(ts[46]), 41 * 60))
        self.assertEqual(s["drainTimeS_history_enqueueExit_to_lastSessionExit"], 2760 - 600)
        self.assertEqual(s["embeddingModelSeries"], ["bedrock embedding InputTokenCount", "bedrock embedding InvocationThrottles",
                                                     "bedrock embedding Invocations"])
        self.assertEqual((s["embeddingModelInvocations"], s["embeddingModelThrottles"]), (60, 2))
        self.assertTrue(s["embeddingModelCallsNote"].startswith("AWS/Bedrock series of the embedding model are in the export"))
        self.assertEqual(len(read_csv(os.path.join(out, "failures.csv"))), 1)
        with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
            md = f.read()
        self.assertIn("**PIPELINE EXECUTION FAILED: the measured pipeline execution run-c5 ended FAILED, not SUCCEEDED. ", md)
        self.assertLess(md.index("PIPELINE EXECUTION FAILED"), md.index("| Field | Value |"))

    def test_per_target_rate_paired_series_gap(self):
        m0 = (T0 // 60) * 60 + 60
        limits = {"serviceAutoscaling": {"query-api": {"min_tasks": 1, "max_tasks": 2, "request_target": 10}}}
        fx = Fixture(self.base, "d-query-scaling", "selftest-d-gap", "query-load",
                     run_ids={"experimentRunId": "selftest-d-gap", "requestsSent": 4},
                     record_extra={"collectionErrors": [], "resourceLimits": limits})
        lines = ["level,client,seq,start_epoch_ms,end_epoch_ms,latency_ms,http_status,curl_exit,query_id_or_error"]
        for i in range(4):
            st = (m0 + 60 * i) * 1000
            lines.append(f"5,1,{i + 1},{st},{st + 1000},1000,200,0,q")
        fx.write("requests.csv", "\n".join(lines) + "\n")
        fx.write("levels.json", [{"level": 5, "start": iso(m0), "end": iso(m0 + 181)}])
        fx.write("request-body.json", {"question": "synthetic", "mode": "SYNC"})
        mins = [m0 + 60 * k for k in range(6)]
        # k:        0    1    2    3    4    5
        # ALB:     30   30   30   30   10    -
        # running: 1.0   -  2.0  0.2  2.0  1.0   -> per target 30, -, 15, - (level 0), 5; k = 5 has no ALB datapoint
        fx.write("cloudwatch.json", cw_doc([
            ("alb query-api RequestCount", "AWS/ApplicationELB", "RequestCount", "Sum",
             [(mins[k], v) for k, v in enumerate([30.0, 30.0, 30.0, 30.0, 10.0])]),
            ("ecs query-api RunningTaskCount", "ECS/ContainerInsights", "RunningTaskCount", "Average",
             [(mins[0], 1.0), (mins[2], 2.0), (mins[3], 0.2), (mins[4], 2.0), (mins[5], 1.0)]),
            ("bedrock synthesis InputTokenCount", "AWS/Bedrock", "InputTokenCount", "Sum", [(mins[0], 5000.0)]),
            ("bedrock synthesis OutputTokenCount", "AWS/Bedrock", "OutputTokenCount", "Sum", []),
        ], 60))
        fx.seal()
        out = derive.derive(fx.raw)
        sc = load_json(os.path.join(out, "summary.json"))["queryLoad"]["scaling"]
        # Gap-filled (missing or 0 tasks read as 1) this would be 4 periods above target, 4 consecutive.
        self.assertEqual((sc["periodsAboveRequestTarget"], sc["longestConsecutivePeriodsAboveTarget"]), (2, 1))
        self.assertEqual(sc["perTargetPeriodsComputed"], 3)
        self.assertEqual(sc["perTargetPeriodsSkipped"], {"albWithoutRunningTaskCount": 1, "runningTaskCountWithoutAlb": 1,
                                                         "runningTaskLevelZero": 1})
        rpt = read_csv(os.path.join(out, "requests_per_target.csv"))
        self.assertEqual([(r["running_tasks_avg"], r["running_task_level"], r["requests_per_target"], r["above_request_target"])
                          for r in rpt], [("1", "1", "30", "true"), ("", "", "", ""), ("2", "2", "15", "true"),
                                          ("0.2", "0", "", ""), ("2", "2", "5", "false")])
        bd = load_json(os.path.join(out, "summary.json"))["queryLoad"]["bedrockSynthesis"]
        self.assertEqual((bd["inputTokens"], bd["outputTokens"]), (5000, None))
        self.assertIsNone(bd["estimatedUsd"], "a missing output-token series is not 0 tokens")

    def test_failure_recovery_timeline(self):
        fx = Fixture(self.base, "f-failure-recovery", "selftest-f1", "failure-recovery",
                     run_ids={"experimentRunId": "selftest-f1", "failureTrigger": "stop-one-query-api-task", "samples": 12})
        states = [(1, 1, 0)] * 4 + [(1, 0, 0)] * 2 + [(1, 0, 1)] * 3 + [(1, 1, 0)] * 3
        lines = []
        for k, (d, r, p) in enumerate(states):
            dlq = "0" if k < 7 else "1"
            lines.append(json.dumps({"at": iso(T0 + 15 * k),
                                     "queues": {"q-dlq": {"ApproximateNumberOfMessages": dlq, "ApproximateNumberOfMessagesNotVisible": "0",
                                                          "ApproximateNumberOfMessagesDelayed": "0"},
                                                "q": {"error": "get-queue-attributes failed"} if k == 5 else
                                                {"ApproximateNumberOfMessages": "0", "ApproximateNumberOfMessagesNotVisible": "0",
                                                 "ApproximateNumberOfMessagesDelayed": "0"}},
                                     "services": {"query-api": {"desired": d, "running": r, "pending": p, "taskDefinition": "arn:x/td:7"},
                                                  "jobs-api": {"desired": 1, "running": 1, "pending": 0, "taskDefinition": "arn:x/j:3"}}}))
        fx.write("observations.jsonl", "\n".join(lines) + "\n")
        fx.write("service-events.json", {"query-api": [
            {"id": "1", "createdAt": iso(T0 + 70), "message": "(service query-api) has started 1 tasks"},
            {"id": "0", "createdAt": iso(T0 - 86400), "message": "(service query-api) has reached a steady state."}]})
        fx.write("cloudwatch.json", cw_doc([], 60))
        fx.seal()
        out = derive.derive(fx.raw)
        rec = read_csv(os.path.join(out, "recovery.csv"))
        self.assertEqual(len(rec), 1)
        self.assertEqual(rec[0]["service"], "query-api")
        self.assertEqual(rec[0]["degraded_utc"], iso(T0 + 60))
        self.assertEqual(rec[0]["recovered_utc"], iso(T0 + 135))
        self.assertEqual(rec[0]["time_to_recover_s"], "75")
        self.assertEqual(rec[0]["time_to_recover_upper_bound_s"], "90")
        dlq = read_csv(os.path.join(out, "dlq_events.csv"))
        self.assertEqual([(r["queue"], r["delta"], r["at_utc"]) for r in dlq], [("q-dlq", "1", iso(T0 + 105))])
        s = load_json(os.path.join(out, "summary.json"))["failureRecovery"]
        self.assertEqual(s["failureTrigger"], "stop-one-query-api-task")
        self.assertEqual(s["sampleErrors"], 1)
        self.assertEqual(s["serviceEventsInWindow"], 1)

    def test_dead_letter_seen_only_in_cloudwatch(self):
        # A malformed job message is dead-lettered and drained by query-worker between two samples:
        # the samples never see it, the DLQ Sent/Deleted sums do.
        fx = Fixture(self.base, "f-failure-recovery", "selftest-f3", "failure-recovery",
                     run_ids={"experimentRunId": "selftest-f3", "failureTrigger": "poison-message-query-job"},
                     record_extra={"collectionErrors": []})
        lines = [json.dumps({"at": iso(T0 + 15 * k),
                             "queues": {"x-query-job-dlq": {"ApproximateNumberOfMessages": "0",
                                                            "ApproximateNumberOfMessagesNotVisible": "0",
                                                            "ApproximateNumberOfMessagesDelayed": "0"}},
                             "services": {"query-worker": {"desired": 1, "running": 1, "pending": 0}}}) for k in range(8)]
        fx.write("observations.jsonl", "\n".join(lines) + "\n")
        fx.write("service-events.json", {"query-worker": []})
        q = "x-query-job-dlq"
        fx.write("cloudwatch.json", cw_doc([
            (f"sqs {q} NumberOfMessagesSent", "AWS/SQS", "NumberOfMessagesSent", "Sum", [(T0, 0.0), (T0 + 60, 1.0)]),
            (f"sqs {q} NumberOfMessagesDeleted", "AWS/SQS", "NumberOfMessagesDeleted", "Sum", [(T0 + 60, 1.0)]),
            (f"sqs {q} ApproximateNumberOfMessagesVisible", "AWS/SQS", "ApproximateNumberOfMessagesVisible", "Maximum",
             [(T0, 0.0), (T0 + 60, 0.0)]),
        ], 60))
        fx.seal()
        out = derive.derive(fx.raw)
        self.assertEqual(read_csv(os.path.join(out, "dlq_events.csv")), [])
        s = load_json(os.path.join(out, "summary.json"))["failureRecovery"]
        self.assertEqual(s["deadLetterCloudWatch"][q]["sent"], 1)
        self.assertEqual(s["deadLetterCloudWatch"][q]["deleted"], 1)
        self.assertEqual(s["deadLetterCloudWatch"][q]["maxVisible"], 0)
        self.assertEqual(s["deadLetterCloudWatch"][q]["firstSentUtc"], iso(T0 + 60))
        rows = read_csv(os.path.join(out, "dlq_cloudwatch.csv"))
        self.assertEqual([(r["queue"], r["sent_sum"], r["deleted_sum"]) for r in rows], [(q, "1", "1")])

    # ----------------------------------------------------------------------------------------
    def test_pipeline_counters_instances_and_collection_errors(self):
        cerr = [{"file": "emr-managed-scaling.json", "error": "emr get-managed-scaling-policy failed"},
                {"file": "mapreduce-job-events.jsonl", "error": "s3 get-object of job history job_3.jhist failed"}]
        # Phase 15 repair 01 runner: 3 job history files read, 2 kept (job_3's get failed).
        fx = Fixture(self.base, "a-pipeline-baseline", "selftest-a1", "pipeline-baseline", record_extra={"collectionErrors": cerr},
                     run_ids={"experimentRunId": "selftest-a1", "mapreduceJobHistoryFiles": 2,
                              "mapreduceJobHistoryFilesAttempted": 3})
        fx.write("execution.json", {"name": "run-a", "status": "SUCCEEDED", "startDate": iso(T0), "stopDate": iso(T0 + 1900)})
        fx.write("execution-history.json", history([("HadoopStage", 300, 900, 1, False), ("SparkStage", 900, 1200, 1, False),
                                                    ("NeptuneLoad", 1500, 1800, 1, False)]))
        fx.write("emr-cluster.json", {"Cluster": {"Id": "j-A", "Status": {"State": "TERMINATED", "Timeline": {
            "CreationDateTime": iso(T0), "ReadyDateTime": iso(T0 + 240), "EndDateTime": iso(T0 + 1500)}}}})
        fx.write("emr-steps.json", {"Steps": []})
        fx.write("emr-instance-groups.json", {"InstanceGroups": [
            {"Id": "ig-M", "Name": "primary", "InstanceGroupType": "MASTER", "InstanceType": "m5.xlarge", "RequestedInstanceCount": 1},
            {"Id": "ig-C", "Name": "core", "InstanceGroupType": "CORE", "InstanceType": "m5.xlarge", "RequestedInstanceCount": 1}]})
        fx.write("emr-managed-scaling.json", {"error": "emr get-managed-scaling-policy failed"})

        def inst(i, g, c, r, e, code):
            return {"Id": i, "InstanceGroupId": g, "InstanceType": "m5.xlarge", "Market": "ON_DEMAND",
                    "PrivateIpAddress": "10.0.0.1",
                    "Status": {"State": "TERMINATED", "StateChangeReason": {"Code": code, "Message": "synthetic"},
                               "Timeline": {"CreationDateTime": iso(T0 + c), "ReadyDateTime": iso(T0 + r), "EndDateTime": iso(T0 + e)}}}
        fx.write("emr-instances.json", {"Instances": [
            inst("ci-primary", "ig-M", 0, 240, 1500, "CLUSTER_TERMINATED"),
            inst("ci-core1", "ig-C", 0, 240, 1500, "CLUSTER_TERMINATED"),
            inst("ci-core2", "ig-C", 400, 500, 1000, "INSTANCE_FAILURE")]})
        # Real counter names (modules/hadoop JobSupport.scala Counters; the driver keeps scholarchain.* groups as
        # "<group>/<name>"). written.OUTPUT_RECORDS is a decoy: no job defines it, and derive must not read it.
        fx.write("hadoop-pipeline-report.json", {"runId": "hrun-1", "stages": [
            {"stage": "normalize", "status": "RAN", "counters": {"scholarchain.normalize/dblp.INPUT_RECORDS": 100,
                                                                 "scholarchain.normalize/openalex.INPUT_RECORDS": 50,
                                                                 "scholarchain.normalize/dblp.ACCEPTED": 92,
                                                                 "scholarchain.normalize/openalex.ACCEPTED": 48,
                                                                 "scholarchain.normalize/dblp.REJECTED": 8,
                                                                 "scholarchain.normalize/openalex.REJECTED": 2,
                                                                 "scholarchain.normalize/dblp.DERIVED_REJECTED": 3,
                                                                 "scholarchain.normalize/written.rejects": 10,
                                                                 "scholarchain.normalize/written.OUTPUT_RECORDS": 999}},
            {"stage": "identifiers", "status": "SKIPPED_ALREADY_COMPLETE", "counters": {}},
            {"stage": "teams", "status": "RAN", "counters": {"scholarchain.teams/INPUT_RECORDS": 140,
                                                             "scholarchain.teams/EMITTED_PAIR": 30,
                                                             "scholarchain.teams/TEAMS": 12,
                                                             "scholarchain.teams/AUTHORSHIPS": 55}},
            {"stage": "exports", "status": "RAN", "counters": {"scholarchain.exports/INPUT_RECORDS": 7}}]})
        fx.write("spark-run-report.json", {"schemaVersion": "spark-run-report-v1", "runId": "srun-1",
                                           "partitioning": {"shufflePartitions": 8, "graphPartitions": 8, "outputPartitions": 2},
                                           "integrityViolations": {"total": 0},
                                           "datasets": [{"name": "researchers", "schemaVersion": "r1", "recordCount": 12},
                                                        {"name": "edges", "schemaVersion": "e1", "recordCount": 30}]})
        counters = {"groups": [
            {"name": "org.apache.hadoop.mapreduce.JobCounter", "counts": [{"name": "TOTAL_LAUNCHED_MAPS", "value": 5},
                                                                         {"name": "TOTAL_LAUNCHED_REDUCES", "value": 2}]},
            {"name": "org.apache.hadoop.mapreduce.TaskCounter", "counts": [{"name": "MAP_INPUT_RECORDS", "value": 150},
                                                                          {"name": "REDUCE_SHUFFLE_BYTES", "value": 2048},
                                                                          {"name": "REDUCE_OUTPUT_RECORDS", "value": 140}]}]}
        sub = "org.apache.hadoop.mapreduce.jobhistory."
        finished = {"type": "JOB_FINISHED", "event": {sub + "JobFinished": {
            "jobid": "job_1", "finishTime": (T0 + 400) * 1000, "finishedMaps": 4, "finishedReduces": 2, "failedMaps": 0,
            "failedReduces": 0, "killedMaps": 1, "killedReduces": 0, "totalCounters": counters}}}
        events = [
            {"type": "JOB_SUBMITTED", "event": {sub + "JobSubmitted": {"jobid": "job_1", "jobName": "normalize",
                                                                       "submitTime": (T0 + 310) * 1000}}},
            finished,
            finished,  # the same job history copied twice under the log prefix
            {"type": "JOB_SUBMITTED", "event": {sub + "JobSubmitted": {"jobid": "job_2", "jobName": {"string": "identifiers"},
                                                                       "submitTime": (T0 + 420) * 1000}}},
            {"type": "JOB_FAILED", "event": {sub + "JobUnsuccessfulCompletion": {
                "jobid": "job_2", "finishTime": (T0 + 480) * 1000, "finishedMaps": 1, "finishedReduces": 0, "jobStatus": "FAILED"}}},
        ]
        fx.write("mapreduce-job-events.jsonl", "".join(json.dumps(e) + "\n" for e in events))
        # What sc_experiment_job_counters computes from these events: the duplicate counts twice.
        # The hadoop part as sc_experiment_job_counters writes it, except teams, whose outputRecords differs (31),
        # so the per-stage comparison is exercised in both directions.
        acc, grp, pair = "^[A-Za-z0-9_-]+[.]ACCEPTED$", "^GROUPS$", "^EMITTED_PAIR$"
        fx.write("job-counters.json", {"schemaVersion": "experiment-job-counters-v1", "mapreduce": {"available": True, "totals": {
            "jobs": 3, "failedJobs": 1, "launchedMaps": 10, "launchedReduces": 4, "failedMaps": 0, "failedReduces": 0,
            "shuffleBytes": 4096, "mapInputRecords": 300, "reduceOutputRecords": 280}},
            "hadoop": {"available": True, "runId": "hrun-1", "outputCounterPolicy": "hadoop-stage-output-counters-v1", "stages": [
                {"stage": "normalize", "status": "RAN", "inputRecords": 150, "rejectedRecords": 10, "outputRecords": 140,
                 "outputCounter": acc, "counters": {}},
                {"stage": "identifiers", "status": "SKIPPED_ALREADY_COMPLETE", "inputRecords": None, "rejectedRecords": None,
                 "outputRecords": None, "outputCounter": grp, "counters": {}},
                {"stage": "teams", "status": "RAN", "inputRecords": 140, "rejectedRecords": None, "outputRecords": 31,
                 "outputCounter": pair, "counters": {}},
                {"stage": "exports", "status": "RAN", "inputRecords": 7, "rejectedRecords": None, "outputRecords": None,
                 "outputCounter": None, "counters": {}}]}})
        ts = [T0 + 300 * k for k in range(8)]
        fx.write("cloudwatch.json", cw_doc([
            ("emr TotalNodesRunning", "AWS/ElasticMapReduce", "TotalNodesRunning", "Maximum", list(zip(ts[:5], [1.0, 2.0, 2.0, 1.0, 1.0]))),
            ("neptune TotalRequestsPerSec", "AWS/Neptune", "TotalRequestsPerSec", "Average",
             [(T0 + 1200, 0.0), (T0 + 1500, 5.0), (T0 + 1800, 12.0), (T0 + 2100, 0.0)]),
            ("neptune CPUUtilization", "AWS/Neptune", "CPUUtilization", "Average", []),
        ], 300))
        fx.seal()
        before = tree_hashes(fx.raw)
        out = derive.derive(fx.raw)
        self.assertEqual(tree_hashes(fx.raw), before, "raw files must not change")
        s = load_json(os.path.join(out, "summary.json"))

        # Collection errors: counted, listed, and shown at the top of summary.md.
        ce = s["collectionErrors"]
        self.assertTrue(ce["recordedByRunner"])
        self.assertEqual(ce["count"], 2)
        self.assertEqual(ce["placeholderFilesNotInRunRecord"], [])
        self.assertEqual(len(read_csv(os.path.join(out, "collection_errors.csv"))), 2)
        with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
            md = f.read()
        self.assertIn("INCOMPLETE COLLECTION: 2 read(s) failed", md)
        self.assertLess(md.index("## Collection errors"), md.index("## execution"))
        self.assertIn("emr get-managed-scaling-policy failed", md)
        self.assertIn("job_3.jhist", md)
        self.assertIsNone(s["emr"]["managedScalingComputeLimits"], "a placeholder is never read as data")

        # Instance timeline.
        inst = s["emr"]["instances"]
        self.assertEqual((inst["instances"], inst["coreTaskInstances"], inst["maxConcurrentCoreTask"]), (3, 2, 2))
        self.assertEqual((inst["addedAfterClusterReady"], inst["removedBeforeTermination"]), (1, 1))
        self.assertEqual(inst["removalReasonCodes"], ["INSTANCE_FAILURE"])
        ev = read_csv(os.path.join(out, "emr_instance_events.csv"))
        self.assertEqual([(r["timestamp_utc"], r["event"], r["core_task_instances_after"]) for r in ev], [
            (iso(T0 + 240), "instance-ready", "1"), (iso(T0 + 500), "instance-ready", "2"),
            (iso(T0 + 1000), "instance-ended", "1"), (iso(T0 + 1500), "instance-ended", "0")])
        rows = {r["instance_id"]: r for r in read_csv(os.path.join(out, "emr_instances.csv"))}
        self.assertEqual(rows["ci-core2"]["lifetime_s"], "600")
        with open(os.path.join(out, "emr_instances.csv"), encoding="utf-8") as f:
            self.assertNotIn("10.0.0.1", f.read(), "addresses are not copied into derived tables")
        cost = load_json(os.path.join(out, "cost_estimate.json"))
        # 1500 + 1500 + 600 instance-seconds = 1 instance-hour.
        self.assertEqual(cost["instanceTimelineEstimate"]["instanceHours"], 1)
        self.assertEqual(cost["instanceTimelineEstimate"]["estimatedUsd"], 0.24)

        # MapReduce jobs from the history events (duplicate skipped), cross-checked with the runner.
        jobs = {r["job_id"]: r for r in read_csv(os.path.join(out, "mapreduce_jobs.csv"))}
        self.assertEqual(jobs["job_1"]["duration_s"], "90")
        self.assertEqual((jobs["job_1"]["launched_maps"], jobs["job_1"]["shuffle_bytes"], jobs["job_1"]["killed_maps"]),
                         ("5", "2048", "1"))
        self.assertEqual((jobs["job_2"]["job_name"], jobs["job_2"]["status"], jobs["job_2"]["duration_s"],
                          jobs["job_2"]["launched_maps"]), ("identifiers", "FAILED", "60", ""))
        jc = s["jobCounters"]
        self.assertEqual(jc["mapreduceTotals"], {"jobs": 2, "failedJobs": 1, "launchedMaps": 5, "launchedReduces": 2,
                                                 "shuffleBytes": 2048, "mapInputRecords": 150, "reduceOutputRecords": 140})
        self.assertEqual(jc["mapreduceDuplicateEventsSkipped"], 1)
        self.assertIs(jc["runnerJobCountersAgree"], False)
        # Hadoop stages under hadoop-stage-output-counters-v1: output from ACCEPTED (140, not the 999 decoy),
        # rejected from <dataset>.REJECTED only (DERIVED_REJECTED and written.rejects excluded), missing never 0.
        st = {r["stage"]: r for r in read_csv(os.path.join(out, "hadoop_stage_counters.csv"))}
        self.assertEqual([r["stage"] for r in read_csv(os.path.join(out, "hadoop_stage_counters.csv"))],
                         ["normalize", "identifiers", "teams", "exports"])
        self.assertEqual((st["normalize"]["input_records"], st["normalize"]["rejected_records"], st["normalize"]["output_records"],
                          st["normalize"]["output_counter"], st["normalize"]["counters"], st["normalize"]["runner_agrees"]),
                         ("150", "10", "140", acc, "9", "true"))
        self.assertEqual((st["identifiers"]["input_records"], st["identifiers"]["output_records"], st["identifiers"]["output_counter"],
                          st["identifiers"]["runner_agrees"]), ("", "", grp, "true"))
        self.assertEqual((st["teams"]["input_records"], st["teams"]["rejected_records"], st["teams"]["output_records"],
                          st["teams"]["output_counter"], st["teams"]["runner_agrees"]), ("140", "", "30", pair, "false"))
        self.assertEqual((st["exports"]["output_records"], st["exports"]["output_counter"], st["exports"]["runner_agrees"]),
                         ("", "", "true"))
        self.assertEqual(jc["hadoopOutputCounterPolicy"], "hadoop-stage-output-counters-v1")
        self.assertEqual(jc["runnerHadoopOutputCounterPolicy"], "hadoop-stage-output-counters-v1")
        self.assertIs(jc["runnerHadoopStagesAgree"], False)
        self.assertEqual(jc["hadoopStagesWithoutOutputCounter"], ["identifiers", "exports"])
        # Job history: 3 read, 2 kept, 1 collection error, so the MapReduce totals are incomplete.
        self.assertEqual(jc["mapreduceJobHistory"]["filesKept"], 2)
        self.assertEqual(jc["mapreduceJobHistory"]["filesAttempted"], 3)
        self.assertEqual(jc["mapreduceJobHistory"]["filesNotKept"], 1)
        self.assertEqual(jc["mapreduceJobHistory"]["collectionErrors"], 1)
        self.assertIs(jc["mapreduceJobHistory"]["totalsComplete"], False)
        self.assertEqual([(r["dataset"], r["record_count"]) for r in read_csv(os.path.join(out, "spark_datasets.csv"))],
                         [("edges", "30"), ("researchers", "12")])
        self.assertEqual((jc["sparkRecordsTotal"], jc["sparkIntegrityViolations"]), (42, 0))
        self.assertEqual(s["emr"]["notCollected"], ["part of the MapReduce job history (jobCounters.mapreduceJobHistory)",
                                                    "Spark task counts and shuffle bytes"])

        # Neptune: series summary and the maximum inside the NeptuneLoad state.
        nep = s["neptune"]
        self.assertEqual(nep["series"]["TotalRequestsPerSec"]["max"], 12)
        self.assertEqual(nep["series"]["CPUUtilization"]["datapoints"], 0)
        self.assertEqual(nep["stateWindows"][0]["state"], "NeptuneLoad")
        self.assertEqual(nep["stateWindows"][0]["maxInsideState"]["TotalRequestsPerSec"], 12)
        self.assertTrue(os.path.isfile(os.path.join(out, "neptune.svg")))

    def test_pipeline_soft_reads_all_failed(self):
        # Every G5 read failed: the derivation still completes and says so, never inventing zeros.
        names = ["emr-instances.json", "hadoop-pipeline-report.json", "spark-run-report.json", "job-counters.json"]
        fx = Fixture(self.base, "b-pipeline-burst", "selftest-b2", "pipeline-burst",
                     record_extra={"collectionErrors": [{"file": n, "error": n + " read failed"} for n in names[:3]]})
        fx.write("execution.json", {"name": "run-b", "status": "FAILED", "startDate": iso(T0), "stopDate": iso(T0 + 600)})
        fx.write("execution-history.json", history([("HadoopStage", 0, 300, 1, True)]))
        fx.write("emr-cluster.json", {"Cluster": {"Id": "j-B", "Status": {"State": "TERMINATED_WITH_ERRORS", "Timeline": {
            "CreationDateTime": iso(T0), "ReadyDateTime": iso(T0 + 200), "EndDateTime": iso(T0 + 500)}}}})
        fx.write("emr-steps.json", {"Steps": []})
        fx.write("emr-instance-groups.json", {"InstanceGroups": []})
        fx.write("emr-managed-scaling.json", {"ManagedScalingPolicy": {"ComputeLimits": {"MinimumCapacityUnits": 1, "MaximumCapacityUnits": 3}}})
        for n in names:
            fx.write(n, {"error": n + " read failed"})
        fx.write("mapreduce-job-events.jsonl", "")
        fx.seal()
        out = derive.derive(fx.raw)
        s = load_json(os.path.join(out, "summary.json"))
        self.assertEqual(s["collectionErrors"]["count"], 4)
        self.assertEqual(s["collectionErrors"]["placeholderFilesNotInRunRecord"], ["job-counters.json"])
        self.assertEqual(s["emr"]["instances"], "emr-instances.json holds a collection error")
        self.assertEqual(s["jobCounters"]["hadoop"], "raw file holds a collection error")
        self.assertEqual(s["jobCounters"]["mapreduce"], "no MapReduce job history events in the raw results")
        self.assertIsNone(s["jobCounters"]["mapreduceTotals"])
        self.assertIsNone(s["jobCounters"]["runnerJobCountersAgree"])
        self.assertIsNone(s["jobCounters"]["runnerHadoopStagesAgree"])
        self.assertIsNone(s["jobCounters"]["runnerHadoopOutputCounterPolicy"])
        # A record without mapreduceJobHistoryFilesAttempted (older runner) and no job-history error: unknown.
        jh = s["jobCounters"]["mapreduceJobHistory"]
        self.assertEqual((jh["filesKept"], jh["filesAttempted"], jh["filesNotKept"], jh["totalsComplete"]),
                         (None, None, None, None))
        self.assertIn("older than Phase 15 repair 01", jh["meaning"])
        # v11: tables whose only source holds a failure placeholder are omitted with the reason, not written empty.
        omitted = {o["file"]: o["reason"] for o in s["omittedOutputs"]}
        for name, src in (("hadoop_stage_counters.csv", "hadoop-pipeline-report.json"),
                          ("spark_datasets.csv", "spark-run-report.json"), ("er_scale_counters.csv", "hadoop-pipeline-report.json"),
                          ("emr_instances.csv", "emr-instances.json"), ("emr_instance_events.csv", "emr-instances.json")):
            self.assertFalse(os.path.exists(os.path.join(out, name)), name)
            self.assertEqual(omitted[name], f"{src} holds a collection error")
        self.assertIsNone(s["jobCounters"]["hadoopStages"])
        self.assertIsNone(s["jobCounters"]["sparkDatasets"])
        self.assertEqual(read_csv(os.path.join(out, "mapreduce_jobs.csv")), [])  # a 0-byte .jsonl: no jobs, measured
        self.assertEqual(s["emr"]["managedScalingComputeLimits"]["MaximumCapacityUnits"], 3)
        self.assertEqual(s["emr"]["notCollected"], ["MapReduce task counts and shuffle bytes", "Hadoop sub-stage record counts",
                                                    "Spark task counts and shuffle bytes"])
        self.assertNotIn("instanceTimelineEstimate", load_json(os.path.join(out, "cost_estimate.json")))
        with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
            md = f.read()
        self.assertIn("INCOMPLETE COLLECTION: 4 read(s) failed", md)
        self.assertIn("does not name: job-counters.json", md)
        # v10: the measured execution ended FAILED; summary.md says so before the field table.
        self.assertIn("**PIPELINE EXECUTION FAILED: the measured pipeline execution run-b ended FAILED, not SUCCEEDED. "
                      "Only the states it ran are measured; see failures.csv and stages.csv. This is the source run's "
                      "status, not this collection's (SUCCEEDED).**", md)
        self.assertLess(md.index("PIPELINE EXECUTION FAILED"), md.index("| Field | Value |"))

    # ----------------------------------------------------------------------------------------
    # v11 (work order 96, agent-report-115): run c-p15-10k-05-r1 left a 0-byte emr-instance-groups.json (the runner
    # redirected into it, then the CLI call failed) and run-record.json collectionErrors was empty. v10 did not list
    # it. v11 lists every empty or unparseable raw file under "Collection errors".
    def test_empty_raw_file_listed_as_collection_error(self):
        fx = Fixture(self.base, "c-embedding-backlog", "selftest-c-empty", "embedding-backlog", status="FAILED",
                     record_extra={"collectionErrors": []})
        fx.write("execution.json", {"name": "run-c5", "status": "FAILED", "startDate": iso(T0), "stopDate": iso(T0 + 3000)})
        fx.write("execution-history.json", history([("EmbedEnqueue", 0, 600, 1, False), ("EmbedWork", 660, 2580, 1, False)]))
        fx.write("emr-cluster.json", {"Cluster": {"Id": "j-C", "InstanceCollectionType": "INSTANCE_GROUP"}})
        fx.write("emr-steps.json", {"Steps": []})
        fx.write("emr-instance-groups.json", "")
        fx.seal()
        before = tree_hashes(fx.raw)
        out = derive.derive(fx.raw)
        self.assertEqual(tree_hashes(fx.raw), before, "raw files are never modified")
        s = load_json(os.path.join(out, "summary.json"))
        ce = s["collectionErrors"]
        self.assertTrue(ce["recordedByRunner"])
        self.assertEqual(ce["count"], 1)
        self.assertEqual(ce["entries"], [{"source": "unreadable raw file", "file": "emr-instance-groups.json",
                                          "error": "empty file (0 bytes); not parsed"}])
        self.assertEqual(ce["unreadableRawFiles"], ["emr-instance-groups.json"])
        self.assertEqual(ce["placeholderFilesNotInRunRecord"], [])
        self.assertEqual(read_csv(os.path.join(out, "collection_errors.csv")),
                         [{"source": "unreadable raw file", "raw_file": "emr-instance-groups.json",
                           "error": "empty file (0 bytes); not parsed"}])
        # The embedding measures do not depend on the file and are still derived.
        self.assertEqual(s["embedding"]["embedWorkSessions"], 1)
        with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
            md = f.read()
        self.assertIn("**INCOMPLETE COLLECTION: 1 read(s) failed. The affected values are missing, not zero.", md)
        self.assertIn("| unreadable raw file | emr-instance-groups.json | empty file (0 bytes); not parsed |", md)
        self.assertIn("Raw files that are empty or do not parse as JSON, JSON Lines or UTF-8 text (listed in "
                      "run-record.json, sha256-checked, not parsed; "
                      "every value derived from them is missing, not zero): emr-instance-groups.json", md)
        self.assertIn("| collectionErrors | 1 |", md)

    def test_empty_and_unparseable_raw_files_leave_values_empty(self):
        # B with a 0-byte emr-instance-groups.json, a truncated emr-managed-scaling.json, a non-UTF-8
        # spark-run-report.json and a job-history line that is not JSON. v10 refused the whole derivation on the first
        # ("unreadable JSON"). v11 lists all four and leaves every value derived from them empty: the requested-count
        # cost fallback and the CORE/TASK instance counts need the instance groups, so they are missing, not 0.
        fx = Fixture(self.base, "b-pipeline-burst", "selftest-b-unreadable", "pipeline-burst",
                     record_extra={"collectionErrors": []})
        fx.write("execution.json", {"name": "run-b", "status": "SUCCEEDED", "startDate": iso(T0), "stopDate": iso(T0 + 1600)})
        fx.write("execution-history.json", history([("HadoopStage", 300, 900, 1, False)]))
        fx.write("emr-cluster.json", {"Cluster": {"Id": "j-U", "Status": {"State": "TERMINATED", "Timeline": {
            "CreationDateTime": iso(T0), "ReadyDateTime": iso(T0 + 240), "EndDateTime": iso(T0 + 1500)}}}})
        fx.write("emr-steps.json", {"Steps": []})
        fx.write("emr-instance-groups.json", "")
        fx.write("emr-managed-scaling.json", '{"ManagedScalingPolicy": {"ComputeLimits": ')
        with open(os.path.join(fx.raw, "spark-run-report.json"), "wb") as f:
            f.write(b'{"runId": "\xff\xfe"}')
        fx.write("mapreduce-job-events.jsonl", '{"type": "JOB_SUBMITTED", "event": {}}\nnot json\n')
        fx.write("emr-instances.json", {"Instances": [
            {"Id": "ci-1", "InstanceGroupId": "ig-C", "InstanceType": "m5.xlarge", "Market": "ON_DEMAND",
             "Status": {"State": "TERMINATED", "StateChangeReason": {"Code": "CLUSTER_TERMINATED"},
                        "Timeline": {"CreationDateTime": iso(T0), "ReadyDateTime": iso(T0 + 240), "EndDateTime": iso(T0 + 1500)}}}]})
        # Only CoreNodesRunning: no timestamp with both node series, so the cost would fall back to the requested count.
        fx.write("cloudwatch.json", cw_doc([
            ("emr CoreNodesRunning", "AWS/ElasticMapReduce", "CoreNodesRunning", "Maximum", [(T0 + 300, 1.0)])], 300))
        fx.seal()
        before = tree_hashes(fx.raw)
        out = derive.derive(fx.raw)
        self.assertEqual(tree_hashes(fx.raw), before, "raw files are never modified")
        s = load_json(os.path.join(out, "summary.json"))
        ce = s["collectionErrors"]
        self.assertEqual(ce["unreadableRawFiles"], ["emr-instance-groups.json", "emr-managed-scaling.json",
                                                    "mapreduce-job-events.jsonl", "spark-run-report.json"])
        self.assertEqual(ce["count"], 4)
        errs = {e["file"]: e["error"] for e in ce["entries"]}
        self.assertEqual(errs["emr-instance-groups.json"], "empty file (0 bytes); not parsed")
        self.assertTrue(errs["emr-managed-scaling.json"].startswith("not valid JSON: Expecting value: line 1"),
                        errs["emr-managed-scaling.json"])
        self.assertTrue(errs["spark-run-report.json"].startswith("not valid UTF-8 text: 'utf-8' codec can't decode"),
                        errs["spark-run-report.json"])
        self.assertTrue(errs["mapreduce-job-events.jsonl"].startswith("not valid JSON Lines: line 2: "),
                        errs["mapreduce-job-events.jsonl"])
        self.assertEqual({e["source"] for e in ce["entries"]}, {"unreadable raw file"})
        emr = s["emr"]
        self.assertIsNone(emr["managedScalingComputeLimits"])
        self.assertIsNone(emr["estimatedUsd"])
        self.assertTrue(emr["instanceGroupsSource"].startswith("emr-instance-groups.json is unreadable (empty file"),
                        emr["instanceGroupsSource"])
        cost = load_json(os.path.join(out, "cost_estimate.json"))
        self.assertIsNone(cost["estimatedUsd"])
        self.assertIsNone(cost["instanceHours"])
        self.assertTrue(cost["method"].startswith("not computable: no timestamp at which both CoreNodesRunning and "
                                                  "TaskNodesRunning have a datapoint, and the requested CORE/TASK count "
                                                  "fallback has no data (emr-instance-groups.json is unreadable"), cost["method"])
        inst = emr["instances"]
        self.assertEqual(inst["instances"], 1)
        for k in ("coreTaskInstances", "maxConcurrentCoreTask", "addedAfterClusterReady", "removedBeforeTermination",
                  "removalReasonCodes"):
            self.assertIsNone(inst[k], k)
        self.assertIn("instance roles unknown", inst["rolesUnknown"])
        # Review-report-32 finding 5: emr_instances.csv leaves the role and both flags empty (unknown), never "" and
        # false; emr_instance_events.csv (CORE/TASK concurrency) is omitted with the reason, never an empty table.
        rows = read_csv(os.path.join(out, "emr_instances.csv"))
        self.assertEqual([(r["instance_id"], r["role"], r["added_after_cluster_ready"], r["removed_before_termination"],
                           r["lifetime_s"]) for r in rows], [("ci-1", "", "", "", "1500")])
        omitted = {o["file"]: o["reason"] for o in s["omittedOutputs"]}
        self.assertFalse(os.path.exists(os.path.join(out, "emr_instance_events.csv")))
        self.assertEqual(omitted["emr_instance_events.csv"], inst["rolesUnknown"])
        self.assertFalse(os.path.exists(os.path.join(out, "emr_instance_groups.csv")))
        self.assertTrue(omitted["emr_instance_groups.csv"].startswith("emr-instance-groups.json is unreadable (empty file"))
        jc = s["jobCounters"]
        self.assertEqual(jc["mapreduce"], "raw file is unreadable (empty or not valid JSON); see Collection errors")
        self.assertEqual(jc["spark"], "raw file is unreadable (empty or not valid JSON); see Collection errors")
        self.assertIsNone(jc["mapreduceTotals"])
        self.assertIsNone(jc["sparkRecordsTotal"])
        self.assertIsNone(jc["mapreduceDuplicateEventsSkipped"])
        self.assertIsNone(jc["sparkDatasets"])
        for name in ("mapreduce_jobs.csv", "spark_datasets.csv"):
            self.assertFalse(os.path.exists(os.path.join(out, name)), name)
            self.assertIn("is unreadable", omitted[name])
        with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
            md = f.read()
        self.assertIn("INCOMPLETE COLLECTION: 4 read(s) failed", md)
        self.assertIn("not parsed; every value derived from them is missing, not zero): emr-instance-groups.json, "
                      "emr-managed-scaling.json, mapreduce-job-events.jsonl, spark-run-report.json", md)
        # A second derivation is byte-identical.
        first = tree_hashes(out)
        derive.derive(fx.raw)
        self.assertEqual(tree_hashes(out), first)

    def test_unreadable_query_load_files(self):
        # D: a 0-byte requests.csv (the runner always writes its header), an unparseable levels.json and a 0-byte
        # bedrock-quotas.json are listed; the request counts and quotas are empty, the derivation is not refused.
        fx = Fixture(self.base, "d-query-load", "selftest-d-unreadable", "query-load", record_extra={"collectionErrors": []})
        fx.write("requests.csv", "")
        fx.write("levels.json", "[{")
        fx.write("bedrock-quotas.json", "")
        fx.write("request-body.json", {"question": "synthetic", "mode": "SYNC"})
        fx.write("cloudwatch.json", cw_doc([], 60))
        fx.seal()
        out = derive.derive(fx.raw)
        s = load_json(os.path.join(out, "summary.json"))
        self.assertEqual(s["collectionErrors"]["unreadableRawFiles"], ["bedrock-quotas.json", "levels.json", "requests.csv"])
        self.assertEqual(s["queryLoad"]["bedrockQuotas"]["status"],
                         "read failed: bedrock-quotas.json is unreadable (empty file (0 bytes); not parsed)")
        self.assertEqual(s["queryLoad"]["bedrockQuotas"]["quotas"], [])
        self.assertEqual(s["queryLoad"]["requestsCsv"]["format"], "unreadable")
        self.assertIn("requests.csv is unreadable (empty file (0 bytes); not parsed)", s["queryLoad"]["requestsCsv"]["description"])
        self.assertIsNone(s["queryLoad"]["levels"])
        self.assertFalse(os.path.exists(os.path.join(out, "levels.csv")))
        omitted = {o["file"]: o["reason"] for o in s["omittedOutputs"]}
        self.assertTrue(omitted["level_metrics.csv"].startswith("levels.json is unreadable (not valid JSON"),
                        omitted["level_metrics.csv"])

    # v11 (work order 95, agent-report-116): the runner now writes emr-instance-groups.json from emr-cluster.json
    # Cluster.InstanceGroups and adds a "Source" object. It is an ordinary document (not a failure placeholder): the
    # groups are read, no collection error is listed, and the source is shown in the emr summary.
    def test_instance_groups_with_source_key(self):
        fx = Fixture(self.base, "a-pipeline-baseline", "selftest-a-source", "pipeline-baseline",
                     record_extra={"collectionErrors": []})
        fx.write("execution.json", {"name": "run-a", "status": "SUCCEEDED", "startDate": iso(T0), "stopDate": iso(T0 + 1600)})
        fx.write("execution-history.json", history([("HadoopStage", 300, 900, 1, False)]))
        fx.write("emr-cluster.json", {"Cluster": {"Id": "j-S", "InstanceCollectionType": "INSTANCE_GROUP",
                                                  "Status": {"State": "TERMINATED", "Timeline": {
                                                      "CreationDateTime": iso(T0), "ReadyDateTime": iso(T0 + 240),
                                                      "EndDateTime": iso(T0 + 1500)}}}})
        fx.write("emr-steps.json", {"Steps": []})
        # The shape sc_experiment_emr_instance_groups writes (scripts/lib/experiment.sh).
        fx.write("emr-instance-groups.json", {
            "InstanceGroups": [
                {"Id": "ig-C", "Name": "core", "InstanceGroupType": "CORE", "Market": "ON_DEMAND", "InstanceType": "m5.xlarge",
                 "RequestedInstanceCount": 1, "RunningInstanceCount": 0, "Status": {"State": "TERMINATED"}},
                {"Id": "ig-M", "Name": "primary", "InstanceGroupType": "MASTER", "Market": "ON_DEMAND",
                 "InstanceType": "m5.xlarge", "RequestedInstanceCount": 1, "RunningInstanceCount": 0,
                 "Status": {"State": "TERMINATED"}}],
            "Source": {"file": "emr-cluster.json", "field": "Cluster.InstanceGroups"}})
        fx.write("emr-instances.json", {"Instances": [
            {"Id": "ci-c", "InstanceGroupId": "ig-C", "InstanceType": "m5.xlarge", "Market": "ON_DEMAND",
             "Status": {"State": "TERMINATED", "StateChangeReason": {"Code": "CLUSTER_TERMINATED"},
                        "Timeline": {"CreationDateTime": iso(T0), "ReadyDateTime": iso(T0 + 240), "EndDateTime": iso(T0 + 1500)}}}]})
        fx.write("cloudwatch.json", cw_doc([
            ("emr CoreNodesRunning", "AWS/ElasticMapReduce", "CoreNodesRunning", "Maximum", [(T0 + 300, 1.0)])], 300))
        fx.seal()
        out = derive.derive(fx.raw)
        s = load_json(os.path.join(out, "summary.json"))
        ce = s["collectionErrors"]
        self.assertEqual((ce["count"], ce["unreadableRawFiles"], ce["placeholderFilesNotInRunRecord"]), (0, [], []))
        self.assertEqual(s["emr"]["instanceGroupsSource"], {"file": "emr-cluster.json", "field": "Cluster.InstanceGroups"})
        rows = read_csv(os.path.join(out, "emr_instance_groups.csv"))
        self.assertEqual([(r["name"], r["role"], r["instance_type"], r["requested_at_collection"]) for r in rows],
                         [("core", "CORE", "m5.xlarge", "1"), ("primary", "MASTER", "m5.xlarge", "1")])
        # The groups feed the requested-count fallback: primary 1500 s + core 1 x 1500 s.
        cost = load_json(os.path.join(out, "cost_estimate.json"))
        self.assertTrue(cost["method"].startswith("fallback"), cost["method"])
        self.assertAlmostEqual(cost["instanceHours"], round(3000 / 3600, 4))
        # And the instance roles: the one instance is CORE.
        self.assertEqual((s["emr"]["instances"]["coreTaskInstances"], s["emr"]["instances"]["maxConcurrentCoreTask"]), (1, 1))
        self.assertNotIn("rolesUnknown", s["emr"]["instances"])
        with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
            md = f.read()
        self.assertIn('| instanceGroupsSource | {"field": "Cluster.InstanceGroups", "file": "emr-cluster.json"} |', md)
        self.assertNotIn("INCOMPLETE COLLECTION", md)
        # A Source key of another shape is shown as not interpreted; the groups are still read.
        self.assertEqual(derive.instance_groups_source({}, {"InstanceGroups": [], "Source": "emr-cluster.json"}),
                         "Source key present but not {file, field} strings; not interpreted")

    # ----------------------------------------------------------------------------------------
    # v11, review-report-32 finding 1: a raw file that a count is derived from gives no data (0 bytes, as a fatal direct
    # redirect leaves it; not valid JSON; or a failure placeholder). Every count derived from it is null, never 0, and
    # every table built only from it is omitted with the reason (summary.json omittedOutputs, summary.md).
    def test_unavailable_history_and_steps_give_null_counts(self):
        variants = [
            ("selftest-a-hist-empty", "", "", [], "is unreadable (empty file (0 bytes); not parsed); see Collection errors"),
            ("selftest-a-hist-placeholder", {"error": "states get-execution-history failed"},
             {"error": "emr list-steps failed"},
             [{"file": "execution-history.json", "error": "states get-execution-history failed"},
              {"file": "emr-steps.json", "error": "emr list-steps failed"}], "holds a collection error"),
        ]
        for run_id, hist, steps, cerr, why in variants:
            with self.subTest(run_id):
                fx = Fixture(self.base, "a-pipeline-baseline", run_id, "pipeline-baseline", record_extra={"collectionErrors": cerr})
                fx.write("execution.json", {"name": "run-a", "status": "SUCCEEDED", "startDate": iso(T0), "stopDate": iso(T0 + 1600)})
                fx.write("execution-history.json", hist)
                fx.write("emr-steps.json", steps)
                fx.write("emr-cluster.json", {"Cluster": {"Id": "j-H", "Status": {"State": "TERMINATED", "Timeline": {
                    "CreationDateTime": iso(T0), "ReadyDateTime": iso(T0 + 240), "EndDateTime": iso(T0 + 1500)}}}})
                fx.write("emr-instance-groups.json", {"InstanceGroups": [
                    {"Id": "ig-C", "Name": "core", "InstanceGroupType": "CORE", "RequestedInstanceCount": 1}]})
                # No cloudwatch.json: the run stopped before the export.
                fx.seal()
                out = derive.derive(fx.raw)
                s = load_json(os.path.join(out, "summary.json"))
                ex = s["execution"]
                self.assertEqual(ex["status"], "SUCCEEDED")
                self.assertIsNone(ex["failureEvents"])
                self.assertIsNone(ex["states"])
                emr = s["emr"]
                self.assertIsNone(emr["steps"])
                self.assertIsNone(emr["failedSteps"])
                self.assertEqual(ex["historyUnavailable"], f"execution-history.json {why}")
                self.assertEqual(emr["stepsUnavailable"], f"emr-steps.json {why}")
                omitted = {o["file"]: o["reason"] for o in s["omittedOutputs"]}
                for name, src in (("stages.csv", "execution-history.json"), ("failures.csv", "execution-history.json"),
                                  ("emr_steps.csv", "emr-steps.json")):
                    self.assertFalse(os.path.exists(os.path.join(out, name)), name)
                    self.assertEqual(omitted[name], f"{src} {why}")
                # No export: the scale-event counts are unknown and the CloudWatch tables are omitted.
                self.assertEqual(s["cloudwatch"], {"present": False, "unavailable": "cloudwatch.json not collected"})
                for k in ("scaleOutEventsProvisioned", "scaleInEventsProvisioned", "scaleOutEventsRequested",
                          "scaleInEventsRequested"):
                    self.assertIsNone(emr[k], k)
                # review-report-33 finding 3: the kind-independent CloudWatch tables are listed too.
                for name in ("capacity.csv", "scale_events.csv", "capacity.svg", "metrics_long.csv",
                             "series_summary.csv", "metrics_timeline.csv"):
                    self.assertFalse(os.path.exists(os.path.join(out, name)), name)
                    self.assertEqual(omitted[name], "cloudwatch.json not collected")
                # review-report-33 finding 1: no export, so the paired-series diagnostics are unknown, not 0.
                cost = load_json(os.path.join(out, "cost_estimate.json"))
                self.assertIsNone(cost["pairedTimestamps"])
                self.assertIsNone(cost["timestampsSkippedOneSeriesMissing"])
                self.assertEqual(cost["pairedTimestampsUnavailable"], "cloudwatch.json not collected")
                self.assertTrue(cost["method"].startswith("fallback: "), cost["method"])
                self.assertIsNone(emr["provisionedTimestampsSkippedOneSeriesMissing"])
                self.assertIsNone(emr["costIntegralTimestampsSkippedOneSeriesMissing"])
                self.assertEqual(emr["pairedSeriesUnavailable"], "cloudwatch.json not collected")
                si = s["scaleInputs"]
                self.assertIsNone(si["erPreflightLines"])
                self.assertIsNone(si["erPreflightVersions"])
                self.assertIsNone(si["erPreflightUnknownVersions"])
                self.assertIsNone(si["erStepDurationS"])
                self.assertEqual(si["erPreflight"], f"not collected: execution-history.json {why}")
                self.assertEqual(si["erResources"], f"not collected: execution-history.json {why}")
                bp = s["burstProjection"]
                self.assertIsNone(bp["runPreflightVersions"])
                self.assertTrue(bp["runPreflightVersionCheck"].startswith("not done (v11): execution-history.json"))
                with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
                    md = f.read()
                self.assertIn("## Omitted outputs", md)
                self.assertIn(f"| stages.csv | execution-history.json {why} |", md)
                self.assertIn("| failureEvents |  |", md)
                self.assertIn("| steps |  |", md)
                manifest = load_json(os.path.join(out, "derived-manifest.json"))
                self.assertEqual(manifest["omittedOutputs"], s["omittedOutputs"])
                self.assertFalse({o["file"] for o in s["omittedOutputs"]} & {o["path"] for o in manifest["outputs"]})
                first = tree_hashes(out)
                derive.derive(fx.raw)
                self.assertEqual(tree_hashes(out), first)

    def test_embedding_unavailable_history_gives_null_sessions(self):
        q = "scholarchain-course-embedding"
        ts = [T0 + 60 * k for k in range(4)]
        variants = [("selftest-c-hist-trunc", '{"events": [', [], "is unreadable (not valid JSON: "),
                    ("selftest-c-hist-placeholder", {"error": "states get-execution-history failed"},
                     [{"file": "execution-history.json", "error": "states get-execution-history failed"}],
                     "holds a collection error")]
        for run_id, hist, cerr, why in variants:
            with self.subTest(run_id):
                fx = Fixture(self.base, "c-embedding-backlog", run_id, "embedding-backlog", record_extra={"collectionErrors": cerr})
                fx.write("execution.json", {"name": "run-c", "status": "SUCCEEDED", "startDate": iso(T0), "stopDate": iso(T0 + 600)})
                fx.write("execution-history.json", hist)
                fx.write("cloudwatch.json", cw_doc([
                    (f"sqs {q} ApproximateNumberOfMessagesVisible", "AWS/SQS", "ApproximateNumberOfMessagesVisible", "Maximum",
                     [(ts[0], 0.0), (ts[1], 50.0), (ts[2], 10.0), (ts[3], 0.0)]),
                    (f"sqs {q} ApproximateNumberOfMessagesNotVisible", "AWS/SQS", "ApproximateNumberOfMessagesNotVisible",
                     "Maximum", [(ts[0], 0.0), (ts[1], 0.0), (ts[2], 5.0), (ts[3], 0.0)]),
                    (f"sqs {q} NumberOfMessagesSent", "AWS/SQS", "NumberOfMessagesSent", "Sum", [(ts[1], 50.0)]),
                    (f"sqs {q} NumberOfMessagesDeleted", "AWS/SQS", "NumberOfMessagesDeleted", "Sum", [(ts[2], 40.0), (ts[3], 10.0)]),
                ], 60))
                fx.seal()
                out = derive.derive(fx.raw)
                s = load_json(os.path.join(out, "summary.json"))
                e = s["embedding"]
                for k in ("embedWorkSessions", "sessionReruns", "embedWorkActiveSeconds",
                          "throughputMessagesPerActiveSecond", "drainTimeS_history_enqueueExit_to_lastSessionExit"):
                    self.assertIsNone(e[k], k)
                self.assertTrue(e["embedWorkSessionsUnavailable"].startswith(f"execution-history.json {why}"),
                                e["embedWorkSessionsUnavailable"])
                # The CloudWatch measures do not depend on the history and are still derived.
                self.assertEqual((e["messagesSent"], e["messagesDeleted"], e["peakBacklog"]), (50, 50, 50))
                self.assertIsNone(s["execution"]["failureEvents"])
                self.assertIsNone(s["execution"]["states"])
                rows = read_csv(os.path.join(out, "queue_timeline.csv"))
                self.assertEqual(len(rows), 4)
                self.assertEqual({r["embed_work_sessions_active_history"] for r in rows}, {""})
                omitted = {o["file"]: o["reason"] for o in s["omittedOutputs"]}
                for name in ("embed_sessions.csv", "stages.csv", "failures.csv"):
                    self.assertFalse(os.path.exists(os.path.join(out, name)), name)
                    self.assertTrue(omitted[name].startswith(f"execution-history.json {why}"), omitted[name])
                self.assertTrue(os.path.isfile(os.path.join(out, "queue.svg")))

    def query_load_rows(self):
        header = ("level,client,seq,start_epoch_ms,end_epoch_ms,latency_ms,http_status,curl_exit,query_id_or_error,"
                  "abstained,abstention_code")
        t = T0 * 1000
        return [header] + [f"1,1,{i + 1},{t + 1000 * i},{t + 1000 * i + 500},500,200,0,q-{i},false," for i in range(3)]

    def test_query_load_unavailable_requests_give_null_counts(self):
        m0 = (T0 // 60) * 60
        outcomes = {"abstained": 0, "abstentionCodes": {}, "answered": 3, "http200": 3, "requests": 3}
        variants = [("selftest-d-req-empty", "", "unreadable", "requests.csv is unreadable (empty file (0 bytes); not parsed)"),
                    ("selftest-d-req-absent", None, "absent", "requests.csv is not in the raw results")]
        for run_id, content, fmt, desc in variants:
            with self.subTest(run_id):
                fx = Fixture(self.base, "d-query-load", run_id, "query-load", record_extra={"collectionErrors": []},
                             run_ids={"experimentRunId": run_id, "requestOutcomes": outcomes})
                if content is not None:
                    fx.write("requests.csv", content)
                fx.write("levels.json", [{"level": 1, "start": iso(m0), "end": iso(m0 + 120)}])
                fx.write("cloudwatch.json", cw_doc([
                    ("alb query-api RequestCount", "AWS/ApplicationELB", "RequestCount", "Sum", [(m0, 3.0), (m0 + 60, 0.0)]),
                    ("ecs query-api RunningTaskCount", "ECS/ContainerInsights", "RunningTaskCount", "Average",
                     [(m0, 1.0), (m0 + 60, 2.0)]),
                    ("ecs query-api DesiredTaskCount", "ECS/ContainerInsights", "DesiredTaskCount", "Average",
                     [(m0, 1.0), (m0 + 60, 2.0)]),
                ], 60))
                fx.seal()
                out = derive.derive(fx.raw)
                s = load_json(os.path.join(out, "summary.json"))
                ql = s["queryLoad"]
                self.assertEqual(ql["requestsCsv"]["format"], fmt)
                self.assertTrue(ql["requestsCsv"]["description"].startswith(desc), ql["requestsCsv"]["description"])
                for k in ("requests", "ok", "errors", "answered", "abstained", "outcomeUnknown", "abstentionCodes", "levels"):
                    self.assertIsNone(ql[k], k)
                ro = ql["requestOutcomes"]
                self.assertEqual(ro["runner"], outcomes)
                self.assertIsNone(ro["recomputed"])
                self.assertIsNone(ro["agree"])
                omitted = {o["file"]: o["reason"] for o in s["omittedOutputs"]}
                for name in ("levels.csv", "status_counts.csv", "abstention_codes.csv", "requests_per_minute.csv",
                             "latency_by_level.svg", "throughput_by_level.svg", "requests_timeline.svg"):
                    self.assertFalse(os.path.exists(os.path.join(out, name)), name)
                    self.assertEqual(omitted[name], ql["requestsCsv"]["description"])
                # levels.json and the export are readable: their tables stay.
                self.assertEqual({r["concurrency"] for r in read_csv(os.path.join(out, "level_metrics.csv"))}, {"1"})
                bpm = read_csv(os.path.join(out, "bedrock_per_minute.csv"))
                self.assertEqual([(r["alb_request_count"], r["client_completed"]) for r in bpm], [("3", ""), ("0", "")])
                ev = read_csv(os.path.join(out, "ecs_scale_events.csv"))
                self.assertEqual({r["phase"] for r in ev}, {"unknown (requests.csv gives no data)"})
                sc = ql["scaling"]
                self.assertEqual((sc["loadStartUtc"], sc["scaleOutAfterLoadStartS"], sc["scaleOutObserved"]), ("", None, True))
                with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
                    md = f.read()
                self.assertIn(f"**REQUESTS.CSV UNAVAILABLE: {ql['requestsCsv']['description']}.", md)
                self.assertIn("| requests |  |", md)

    # v11, review-report-32 finding 6: every listed text raw file is decoded before a reader opens it, so a non-UTF-8 or
    # NUL-carrying requests.csv is a Collection errors row, not a traceback; main reports any other decode or I/O failure
    # plainly.
    def test_undecodable_requests_csv_is_a_collection_error(self):
        good = "\n".join(self.query_load_rows()).encode("utf-8")
        variants = [("selftest-d-latin1", good + b"\n1,1,4,0,1,1,200,0,caf\xe9,false,\n", "not valid UTF-8 text: 'utf-8' codec"),
                    ("selftest-d-nul", good + b"\n1,1,4,0,1,1,200,0,q\x00,false,\n", "not valid text: line 5 contains a NUL byte")]
        for run_id, data, err in variants:
            with self.subTest(run_id):
                fx = Fixture(self.base, "d-query-load", run_id, "query-load", record_extra={"collectionErrors": []})
                with open(os.path.join(fx.raw, "requests.csv"), "wb") as f:
                    f.write(data)
                fx.write("levels.json", [])
                fx.write("cloudwatch.json", cw_doc([], 60))
                fx.seal()
                out_dir = os.path.join(self.base, "out-" + run_id)
                buf = io.StringIO()
                with contextlib.redirect_stdout(buf), contextlib.redirect_stderr(io.StringIO()):
                    rc = derive.main([fx.raw, "--out", out_dir])
                self.assertEqual(rc, 0)
                s = load_json(os.path.join(out_dir, "summary.json"))
                ce = s["collectionErrors"]
                self.assertEqual(ce["unreadableRawFiles"], ["requests.csv"])
                self.assertTrue(ce["entries"][0]["error"].startswith(err), ce["entries"][0]["error"])
                self.assertEqual(s["queryLoad"]["requestsCsv"]["format"], "unreadable")
                self.assertIsNone(s["queryLoad"]["requests"])

    def test_main_reports_unexpected_decode_error(self):
        def boom(*_a, **_k):
            raise UnicodeDecodeError("utf-8", b"\xff", 0, 1, "invalid start byte")
        real = derive.derive
        derive.derive = boom
        try:
            err = io.StringIO()
            with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(err):
                rc = derive.main([os.path.join(self.base, "experiments", "x", "raw", "r")])
        finally:
            derive.derive = real
        self.assertEqual(rc, 4)
        self.assertTrue(err.getvalue().startswith("FAILED unexpected UnicodeDecodeError while reading or writing: "),
                        err.getvalue())

    def test_failure_recovery_unavailable_files_give_null_counts(self):
        # F: observations.jsonl with a line that is not JSON, a failure placeholder in service-events.json and in
        # cloudwatch.json. v10 refused on the export placeholder (schemaVersion) and crashed on the service-events one.
        cerr = [{"file": "service-events.json", "error": "ecs describe-services failed"},
                {"file": "cloudwatch.json", "error": "cloudwatch get-metric-data failed"}]
        fx = Fixture(self.base, "f-failure-recovery", "selftest-f-unavailable", "failure-recovery",
                     run_ids={"experimentRunId": "selftest-f-unavailable", "failureTrigger": "stop-one-query-api-task"},
                     record_extra={"collectionErrors": cerr})
        fx.write("observations.jsonl", json.dumps({"at": iso(T0), "services": {}, "queues": {}}) + "\nnot json\n")
        fx.write("service-events.json", {"error": "ecs describe-services failed"})
        fx.write("cloudwatch.json", {"error": "cloudwatch get-metric-data failed"})
        fx.seal()
        out = derive.derive(fx.raw)
        s = load_json(os.path.join(out, "summary.json"))
        fr = s["failureRecovery"]
        for k in ("samples", "sampleErrors", "episodes", "deadLetterChanges", "deadLetterCloudWatch", "serviceEventsInWindow"):
            self.assertIsNone(fr[k], k)
        self.assertTrue(fr["samplesUnavailable"].startswith("observations.jsonl is unreadable (not valid JSON Lines: line 2"))
        self.assertEqual(fr["serviceEventsUnavailable"], "service-events.json holds a collection error")
        self.assertEqual(s["cloudwatch"], {"present": False, "unavailable": "cloudwatch.json holds a collection error"})
        omitted = {o["file"]: o["reason"] for o in s["omittedOutputs"]}
        for name in ("service_timeline.csv", "queue_samples.csv", "recovery.csv", "dlq_events.csv", "recovery.svg",
                     "service_events.csv", "dlq_cloudwatch.csv", "metrics_long.csv", "series_summary.csv",
                     "metrics_timeline.csv"):
            self.assertFalse(os.path.exists(os.path.join(out, name)), name)
            self.assertIn(name, omitted)
        for name in ("dlq_cloudwatch.csv", "metrics_long.csv", "series_summary.csv", "metrics_timeline.csv"):
            self.assertEqual(omitted[name], "cloudwatch.json holds a collection error")
        self.assertEqual(s["collectionErrors"]["count"], 3)

    # v11, review-report-33 finding 1: D without a usable export (absent, or a failure placeholder). No minute could be
    # paired or skipped, so perTargetPeriodsComputed and perTargetPeriodsSkipped are null with the reason, as C's
    # backlog counts are; v11 before work order 101 reported 0 and three 0 skip counts. With an export whose series have
    # no datapoint, the counts are measured zeros and stay 0.
    def test_query_load_without_export_gives_null_per_target_counts(self):
        m0 = (T0 // 60) * 60
        limits = {"serviceAutoscaling": {"query-api": {"min_tasks": 1, "max_tasks": 2, "request_target": 10}}}
        variants = [("selftest-d-cw-absent", None, [], "cloudwatch.json not collected"),
                    ("selftest-d-cw-placeholder", {"error": "cloudwatch get-metric-data failed"},
                     [{"file": "cloudwatch.json", "error": "cloudwatch get-metric-data failed"}],
                     "cloudwatch.json holds a collection error"),
                    ("selftest-d-cw-empty-series", cw_doc([
                        ("alb query-api RequestCount", "AWS/ApplicationELB", "RequestCount", "Sum", []),
                        ("ecs query-api RunningTaskCount", "ECS/ContainerInsights", "RunningTaskCount", "Average", []),
                    ], 60), [], None)]
        for run_id, cw, cerr, why in variants:
            with self.subTest(run_id):
                fx = Fixture(self.base, "d-query-load", run_id, "query-load",
                             record_extra={"collectionErrors": cerr, "resourceLimits": limits})
                fx.write("requests.csv", "\n".join(self.query_load_rows()) + "\n")
                fx.write("levels.json", [{"level": 1, "start": iso(m0), "end": iso(m0 + 120)}])
                if cw is not None:
                    fx.write("cloudwatch.json", cw)
                fx.seal()
                out = derive.derive(fx.raw)
                s = load_json(os.path.join(out, "summary.json"))
                sc = s["queryLoad"]["scaling"]
                omitted = {o["file"]: o["reason"] for o in s["omittedOutputs"]}
                if why is None:
                    self.assertEqual(sc["perTargetPeriodsComputed"], 0)
                    self.assertEqual(sc["perTargetPeriodsSkipped"], {"albWithoutRunningTaskCount": 0,
                                                                     "runningTaskCountWithoutAlb": 0,
                                                                     "runningTaskLevelZero": 0})
                    self.assertNotIn("perTargetPeriodsUnavailable", sc)
                    for name in ("metrics_long.csv", "series_summary.csv", "metrics_timeline.csv"):
                        self.assertNotIn(name, omitted)
                        self.assertTrue(os.path.isfile(os.path.join(out, name)), name)
                    continue
                self.assertIsNone(sc["perTargetPeriodsComputed"])
                self.assertIsNone(sc["perTargetPeriodsSkipped"])
                self.assertEqual(sc["perTargetPeriodsUnavailable"],
                                 "cloudwatch.json gives no data (see summary.json cloudwatch.unavailable)")
                self.assertEqual(s["cloudwatch"], {"present": False, "unavailable": why})
                self.assertIsNone(sc["periodsAboveRequestTarget"])
                for name in ("metrics_long.csv", "series_summary.csv", "metrics_timeline.csv"):
                    self.assertFalse(os.path.exists(os.path.join(out, name)), name)
                    self.assertEqual(omitted[name], why)
                for name in ("requests_per_target.csv", "ecs_scale_events.csv", "scaling.svg"):
                    self.assertIn(name, omitted)
                # requests.csv is readable: the request counts are measured.
                self.assertEqual(s["queryLoad"]["requests"], 3)
                manifest = load_json(os.path.join(out, "derived-manifest.json"))
                self.assertEqual(manifest["omittedOutputs"], s["omittedOutputs"])
                self.assertFalse({o["file"] for o in s["omittedOutputs"]} & {o["path"] for o in manifest["outputs"]})

    # v11, review-report-33 finding 2: re-deriving into a directory that already holds an output this run omits (r1's
    # v10 queue_timeline.csv and queue.svg next to a v11 manifest listing them as omitted). derive removes exactly the
    # names in this run's omittedOutputs and nothing else; a non-file under such a name is refused before any write.
    # The committed r1 directory is never used: the run and the output directory are synthetic, in a temp directory.
    def test_rederive_removes_only_omitted_outputs(self):
        fx = Fixture(self.base, "c-embedding-backlog", "selftest-c-rederive", "embedding-backlog", status="FAILED",
                     record_extra={"collectionErrors": []})
        fx.write("execution.json", {"name": "run-c5", "status": "FAILED", "startDate": iso(T0), "stopDate": iso(T0 + 3000)})
        fx.write("execution-history.json", history([("EmbedEnqueue", 0, 600, 1, False), ("EmbedWork", 660, 2580, 1, False)]))
        fx.seal()  # no cloudwatch.json, as in r1
        raw_before = tree_hashes(fx.raw)
        out_dir = os.path.join(self.base, "derived-old")
        os.makedirs(out_dir)
        old = {
            # Written by an earlier generator, omitted now: removed.
            "queue_timeline.csv": "timestamp_utc,visible\n", "queue.svg": "<svg/>\n", "metrics_long.csv": "label\n",
            # Not an output name, or an output name this run writes: left alone (the second is overwritten).
            "notes.txt": "kept\n", "queue_timeline.csv.bak": "kept\n", "stages.csv": "old\n",
        }
        for name, content in old.items():
            with open(os.path.join(out_dir, name), "w", encoding="utf-8") as f:
                f.write(content)
        err = io.StringIO()
        with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(err):
            rc = derive.main([fx.raw, "--out", out_dir])
        self.assertEqual(rc, 0)
        s = load_json(os.path.join(out_dir, "summary.json"))
        omitted = {o["file"] for o in s["omittedOutputs"]}
        self.assertTrue({"queue_timeline.csv", "queue.svg", "metrics_long.csv"} <= omitted, omitted)
        for name in ("queue_timeline.csv", "queue.svg", "metrics_long.csv"):
            self.assertFalse(os.path.lexists(os.path.join(out_dir, name)), name)
            self.assertIn(f"REMOVED {os.path.join(out_dir, name)}: a previous derivation wrote it; this run omits it "
                          f"(cloudwatch.json not collected)", err.getvalue())
        self.assertEqual(err.getvalue().count("REMOVED "), 3)
        for name in ("notes.txt", "queue_timeline.csv.bak"):
            with open(os.path.join(out_dir, name), encoding="utf-8") as f:
                self.assertEqual(f.read(), "kept\n", name)
        self.assertNotEqual(read_csv(os.path.join(out_dir, "stages.csv")), [])
        # Every file in out_dir is now an output of this run or a file derive does not name.
        manifest = load_json(os.path.join(out_dir, "derived-manifest.json"))
        self.assertEqual(set(os.listdir(out_dir)),
                         {o["path"] for o in manifest["outputs"]}
                         | {"derived-manifest.json", "notes.txt", "queue_timeline.csv.bak"})
        self.assertEqual(tree_hashes(fx.raw), raw_before, "raw files are never modified")
        # A second derivation removes nothing and is byte-identical.
        first = tree_hashes(out_dir)
        err2 = io.StringIO()
        with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(err2):
            self.assertEqual(derive.main([fx.raw, "--out", out_dir]), 0)
        self.assertEqual(err2.getvalue(), "")
        self.assertEqual(tree_hashes(out_dir), first)
        # A directory under an omitted name is refused before anything is written or removed.
        out2 = os.path.join(self.base, "derived-dir-conflict")
        os.makedirs(os.path.join(out2, "queue.svg"))
        with open(os.path.join(out2, "queue_timeline.csv"), "w", encoding="utf-8") as f:
            f.write("timestamp_utc\n")
        err3 = io.StringIO()
        with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(err3):
            rc = derive.main([fx.raw, "--out", out2])
        self.assertEqual(rc, 3)
        self.assertIn("exists and is not a regular file, but this run omits queue.svg", err3.getvalue())
        self.assertEqual(sorted(os.listdir(out2)), ["queue.svg", "queue_timeline.csv"])
        self.assertEqual(os.listdir(os.path.join(out2, "queue.svg")), [])

    def test_query_load_scaling_tail_and_bedrock(self):
        m0 = (T0 // 60) * 60 + 60
        limits = {"serviceAutoscaling": {"query-api": {"min_tasks": 1, "max_tasks": 2, "request_target": 10, "cpu_target": 60,
                                                       "scale_out_cooldown_sec": 60, "scale_in_cooldown_sec": 300}}}
        fx = Fixture(self.base, "d-query-scaling", "selftest-d2", "query-load",
                     run_ids={"experimentRunId": "selftest-d2", "requestsSent": 120, "scaleInTailSeconds": 1500,
                              "observationEnd": iso(m0 + 360 + 1500),
                              "queryLoadQuestion": "Who are the top 5 researchers with the most distinct coauthors between 2015 and 2026?"},
                     record_extra={"collectionErrors": [], "resourceLimits": limits})
        lines = ["level,client,seq,start_epoch_ms,end_epoch_ms,latency_ms,http_status,curl_exit,query_id_or_error"]
        for c in range(5):
            for i in range(24):
                st = (m0 + 15 * i) * 1000
                lines.append(f"5,{c + 1},{i + 1},{st},{st + 15000},15000,200,0,q")
        fx.write("requests.csv", "\n".join(lines) + "\n")
        fx.write("levels.json", [{"level": 5, "start": iso(m0), "end": iso(m0 + 360)}])
        fx.write("request-body.json", {"question": "synthetic", "mode": "SYNC"})
        mins = [m0 + 60 * k for k in range(31)]
        desired = [1.0] * 4 + [2.0] * 18 + [1.0] * 9                      # out at k=4, in at k=22
        running = [1.0] * 5 + [1.4] + [2.0] * 16 + [1.6] + [1.0] * 8      # out at k=6, in at k=23
        fx.write("cloudwatch.json", cw_doc([
            ("alb query-api RequestCount", "AWS/ApplicationELB", "RequestCount", "Sum", [(mins[k], 20.0) for k in range(6)]),
            ("ecs query-api DesiredTaskCount", "ECS/ContainerInsights", "DesiredTaskCount", "Average", list(zip(mins, desired))),
            ("ecs query-api RunningTaskCount", "ECS/ContainerInsights", "RunningTaskCount", "Average", list(zip(mins, running))),
            ("ecs jobs-api RunningTaskCount", "ECS/ContainerInsights", "RunningTaskCount", "Average", [(t, 1.0) for t in mins]),
            ("bedrock synthesis Invocations", "AWS/Bedrock", "Invocations", "Sum", [(mins[k], 20.0) for k in range(6)]),
            ("bedrock synthesis InputTokenCount", "AWS/Bedrock", "InputTokenCount", "Sum", [(mins[k], 20.0 * 5785) for k in range(6)]),
            ("bedrock synthesis OutputTokenCount", "AWS/Bedrock", "OutputTokenCount", "Sum", [(mins[k], 20.0 * 1339) for k in range(6)]),
            ("bedrock synthesis InvocationThrottles", "AWS/Bedrock", "InvocationThrottles", "Sum", []),
            ("bedrock synthesis InvocationLatency p95", "AWS/Bedrock", "InvocationLatency", "p95", [(mins[1], 11686.0), (mins[2], 12000.0)]),
        ], 60))
        fx.seal()
        out = derive.derive(fx.raw)
        s = load_json(os.path.join(out, "summary.json"))
        ql = s["queryLoad"]
        self.assertTrue(ql["question"].endswith("between 2015 and 2026?"))
        sc = ql["scaling"]
        self.assertEqual(sc["requestTargetPerTaskPerMinute"], 10)
        # service_autoscaling output older than Phase 15 repair 01: no follows_load, no request_metric.
        self.assertIsNone(sc["followsLoad"])
        self.assertIn("not recorded", sc["followsLoadNote"])
        self.assertIsNone(sc["requestMetric"])
        self.assertEqual((sc["loadStartUtc"], sc["loadEndUtc"]), (iso(m0), iso(m0 + 360)))
        self.assertEqual((sc["periodsAboveRequestTarget"], sc["longestConsecutivePeriodsAboveTarget"]), (6, 6))
        self.assertEqual(sc["firstScaleOutUtc_desired"], iso(m0 + 240))
        self.assertEqual(sc["scaleOutAfterLoadStartS"], 240)
        self.assertEqual(sc["firstScaleInAfterScaleOutUtc_desired"], iso(m0 + 1320))
        self.assertEqual(sc["scaleInAfterLoadEndS"], 960)
        self.assertIs(sc["scaleInDuringLoad"], False)
        self.assertEqual((sc["firstScaleOutUtc_running"], sc["firstScaleInAfterScaleOutUtc_running"]), (iso(m0 + 360), iso(m0 + 1380)))
        self.assertEqual((sc["maxDesiredTaskLevel"], sc["maxRunningTaskLevel"]), (2, 2))
        self.assertEqual(sc["scaleInTailSeconds"], 1500)
        self.assertTrue(sc["scaleOutObserved"] and sc["scaleInObserved"])
        ev = read_csv(os.path.join(out, "ecs_scale_events.csv"))
        self.assertEqual([(r["timestamp_utc"], r["service"], r["metric"], r["direction"], r["phase"]) for r in ev], [
            (iso(m0 + 240), "query-api", "DesiredTaskCount", "scale-out", "during load"),
            (iso(m0 + 360), "query-api", "RunningTaskCount", "scale-out", "during load"),
            (iso(m0 + 1320), "query-api", "DesiredTaskCount", "scale-in", "after load (tail)"),
            (iso(m0 + 1380), "query-api", "RunningTaskCount", "scale-in", "after load (tail)")])
        rpt = read_csv(os.path.join(out, "requests_per_target.csv"))
        self.assertEqual(len(rpt), 6)
        self.assertEqual((rpt[5]["running_tasks_avg"], rpt[5]["running_task_level"], rpt[5]["requests_per_target"]), ("1.4", "1", "20"))
        bd = ql["bedrockSynthesis"]
        self.assertEqual((bd["invocations"], bd["inputTokens"], bd["outputTokens"]), (120, 694200, 160680))
        self.assertIsNone(bd["throttles"], "an empty series is missing data, not zero")
        self.assertIsNone(bd["periodsWithThrottles"])
        self.assertEqual(bd["maxInvocationsPerPeriod"], 20)
        # v13: d-query-scaling's own design bound is 10 (work order 112), not d-query-load's 8.
        self.assertEqual((bd["firstAttemptBoundPerMinute"], bd["firstAttemptBoundExperiment"], bd["maxInvocationsPerMinute"],
                          bd["minutesAboveFirstAttemptBound"]), (10, "d-query-scaling", 20, 6))
        self.assertEqual(bd["latencyP95MaxMs"], 12000)
        self.assertEqual(bd["estimatedUsd"], round(0.6942 * 1.0 + 0.16068 * 5.0, 4))
        with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
            md = f.read()
        self.assertIn("### queryLoad.scaling", md)
        self.assertIn("None recorded.", md)
        self.assertNotIn("INCOMPLETE COLLECTION", md)
        self.assertNotIn("BEDROCK THROTTLED", md)
        self.assertIn("**SYNTHESIS CALLS ABOVE THE DESIGN BOUND: 6 minute(s) with more than 10 synthesis Invocations "
                      "(maximum 20; the d-query-scaling design allows 10 first attempts per minute;", md)
        self.assertTrue(any("abstained field" in n for n in ql["notMeasured"]))
        self.assertTrue(os.path.isfile(os.path.join(out, "scaling.svg")))
        # Other token prices change only the estimate, and are recorded in derived-manifest.json.
        out2 = derive.derive(fx.raw, os.path.join(self.base, "alt"), usd_per_m_input=2.0, usd_per_m_output=10.0)
        self.assertEqual(load_json(os.path.join(out2, "summary.json"))["queryLoad"]["bedrockSynthesis"]["estimatedUsd"],
                         round(0.6942 * 2.0 + 0.16068 * 10.0, 4))
        self.assertEqual(load_json(os.path.join(out2, "derived-manifest.json"))["generator"]["usdPerMillionInputTokens"], 2.0)

    def test_bedrock_throttles_flagged_per_minute(self):
        # Quota L-CCA5DF70 (10 requests per minute): answered queries take 15 s, throttled ones end fast as HTTP 200
        # abstentions. derive cannot tell them apart from requests.csv, so it must flag the throttled periods.
        m0 = (T0 // 60) * 60 + 60
        fx = Fixture(self.base, "d-query-scaling", "selftest-d3", "query-load",
                     run_ids={"experimentRunId": "selftest-d3", "requestsSent": 6},
                     record_extra={"collectionErrors": []})
        lines = ["level,client,seq,start_epoch_ms,end_epoch_ms,latency_ms,http_status,curl_exit,query_id_or_error"]
        for i, (st, lat) in enumerate([(0, 15000), (16, 15000), (32, 3500), (36, 3500), (60, 3500), (64, 15000)]):
            lines.append(f"5,1,{i + 1},{(m0 + st) * 1000},{(m0 + st) * 1000 + lat},{lat},200,0,q")
        fx.write("requests.csv", "\n".join(lines) + "\n")
        fx.write("levels.json", [{"level": 5, "start": iso(m0), "end": iso(m0 + 79)}])
        fx.write("request-body.json", {"question": "synthetic", "mode": "SYNC"})
        fx.write("cloudwatch.json", cw_doc([
            ("alb query-api RequestCount", "AWS/ApplicationELB", "RequestCount", "Sum", [(m0, 4.0), (m0 + 60, 2.0)]),
            ("bedrock synthesis Invocations", "AWS/Bedrock", "Invocations", "Sum", [(m0, 2.0), (m0 + 60, 1.0)]),
            ("bedrock synthesis InvocationThrottles", "AWS/Bedrock", "InvocationThrottles", "Sum", [(m0, 6.0), (m0 + 60, 0.0)]),
        ], 60))
        fx.seal()
        out = derive.derive(fx.raw)
        bd = load_json(os.path.join(out, "summary.json"))["queryLoad"]["bedrockSynthesis"]
        self.assertEqual((bd["throttles"], bd["periodsWithThrottles"], bd["maxThrottlesPerPeriod"]), (6, 1, 6))
        rows = read_csv(os.path.join(out, "bedrock_per_minute.csv"))
        self.assertEqual([(r["minute_utc"], r["alb_request_count"], r["client_completed"], r["client_p50_ms"],
                           r["bedrock_invocations"], r["bedrock_throttles"]) for r in rows], [
            (iso(m0), "4", "4", "3500", "2", "6"),            # ends at +15, +31, +35.5, +39.5
            (iso(m0 + 60), "2", "2", "3500", "1", "0")])      # ends at +63.5, +79
        with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
            md = f.read()
        self.assertIn("**BEDROCK THROTTLED: 6 synthesis call(s) throttled in 1 period(s)", md)
        self.assertEqual(load_json(os.path.join(out, "summary.json"))["queryLoad"]["errors"], 0,
                         "abstentions are HTTP 200, so they are not errors")
        self.assertEqual((bd["maxInvocationsPerMinute"], bd["minutesAboveFirstAttemptBound"]), (2, 0))
        self.assertNotIn("SYNTHESIS CALLS ABOVE THE DESIGN BOUND", md)

    def test_synthesis_invocations_compared_with_first_attempt_bound(self):
        # derive v7 (step 1f, review-report-05 finding 1): D allows 8 FIRST synthesis attempts per minute, and retries
        # can add more. A minute of exactly 8 is within the bound, 9 is above it; the comparison needs 60 s periods.
        m0 = (T0 // 60) * 60 + 60
        start_ms, end_ms = m0 * 1000, m0 * 1000 + 15000

        def run(run_id, period, inv):
            fx = Fixture(self.base, "d-query-load", run_id, "query-load",
                         run_ids={"experimentRunId": run_id, "requestsSent": 2}, record_extra={"collectionErrors": []})
            fx.write("requests.csv", "level,client,seq,start_epoch_ms,end_epoch_ms,latency_ms,http_status,curl_exit,"
                     f"query_id_or_error\n8,1,1,{start_ms},{end_ms},15000,200,0,q\n"
                     f"8,2,1,{start_ms},{end_ms},15000,200,0,q\n")
            fx.write("levels.json", [{"level": 8, "start": iso(m0), "end": iso(m0 + 15)}])
            fx.write("request-body.json", {"question": "synthetic", "mode": "SYNC"})
            fx.write("cloudwatch.json", cw_doc([
                ("bedrock synthesis Invocations", "AWS/Bedrock", "Invocations", "Sum", inv)], period))
            fx.seal()
            out = derive.derive(fx.raw)
            with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
                return load_json(os.path.join(out, "summary.json"))["queryLoad"]["bedrockSynthesis"], f.read()

        bd, md = run("selftest-d5", 60, [(m0, 8.0), (m0 + 60, 9.0), (m0 + 120, 3.0)])
        self.assertEqual((bd["firstAttemptBoundPerMinute"], bd["maxInvocationsPerMinute"], bd["minutesAboveFirstAttemptBound"],
                          bd["minutesAboveFirstAttemptBoundUtc"]), (8, 9, 1, [iso(m0 + 60)]))
        self.assertIn("**SYNTHESIS CALLS ABOVE THE DESIGN BOUND: 1 minute(s) with more than 8 synthesis Invocations "
                      "(maximum 9;", md)
        # The line compares, it does not attribute a cause (review-report-06 finding 3).
        self.assertIn("(maximum 9; the d-query-load design allows 8 first attempts per minute; retries, faster first attempts or "
                      "other callers can add calls; this is a measured comparison, not a cause). "
                      "See bedrock_per_minute.csv.**", md)
        self.assertNotIn("added calls", md)
        self.assertIn("retries", bd["firstAttemptBoundNote"])
        bd, md = run("selftest-d6", 60, [(m0, 8.0), (m0 + 60, 8.0)])
        self.assertEqual((bd["maxInvocationsPerMinute"], bd["minutesAboveFirstAttemptBound"],
                          bd["minutesAboveFirstAttemptBoundUtc"]), (8, 0, []))
        self.assertNotIn("SYNTHESIS CALLS ABOVE THE DESIGN BOUND", md)
        # A 300 s Sum is not a per-minute count: not compared (null), even though 12 > 8.
        bd, md = run("selftest-d7", 300, [(m0, 12.0)])
        self.assertEqual(bd["maxInvocationsPerPeriod"], 12)
        self.assertEqual((bd["maxInvocationsPerMinute"], bd["minutesAboveFirstAttemptBound"],
                          bd["minutesAboveFirstAttemptBoundUtc"]), (None, None, None))
        self.assertNotIn("SYNTHESIS CALLS ABOVE THE DESIGN BOUND", md)
        # No Invocations datapoints: missing, not zero.
        bd, _md = run("selftest-d8", 60, [])
        self.assertEqual((bd["maxInvocationsPerMinute"], bd["minutesAboveFirstAttemptBound"]), (None, None))

    # ----------------------------------------------------------------------------------------
    HAIKU_QUOTA = [{"code": "L-CCA5DF70", "name": "Cross-region model inference requests per minute for Anthropic Claude Haiku 4.5",
                    "value": 10.0, "unit": "None", "adjustable": True}]

    def abstention_fixture(self, run_id, outcomes, quotas_file, limits, cerr):
        """11-column requests.csv (Phase 15 repair 01). Level 1: 3 answers and 1 MODEL_TRANSIENT, sequential.
        Level 4: 8 requests started together: 2 answers, 3 MODEL_TRANSIENT, 1 DEADLINE_EXCEEDED, a 503 and a
        2xx reply without an abstained value."""
        m0 = (T0 // 60) * 60 + 60
        fx = Fixture(self.base, "d-query-load", run_id, "query-load",
                     run_ids={"experimentRunId": run_id, "requestsSent": 12, **({"requestOutcomes": outcomes} if outcomes else {})},
                     record_extra={"collectionErrors": cerr, "resourceLimits": limits})
        lines = ["level,client,seq,start_epoch_ms,end_epoch_ms,latency_ms,http_status,curl_exit,query_id_or_error,abstained,abstention_code"]
        t = m0 * 1000
        for i, (lat, a, code) in enumerate([(15000, "false", ""), (16000, "false", ""), (17000, "false", ""),
                                            (3000, "true", "MODEL_TRANSIENT")]):
            lines.append(f"1,1,{i + 1},{t},{t + lat},{lat},200,0,q{i},{a},{code}")
            t += lat
        l1_end = t
        s4 = l1_end + 120000
        for c, q, lat, st, a, code in [(1, 1, 20000, "200", "false", ""), (1, 2, 21000, "200", "false", ""),
                                       (2, 1, 3500, "200", "true", "MODEL_TRANSIENT"), (2, 2, 3500, "200", "true", "MODEL_TRANSIENT"),
                                       (3, 1, 3500, "200", "true", "MODEL_TRANSIENT"), (3, 2, 21500, "200", "true", "DEADLINE_EXCEEDED"),
                                       (4, 1, 100, "503", "", ""), (4, 2, 900, "200", "", "")]:
            lines.append(f"4,{c},{q},{s4},{s4 + lat},{lat},{st},0,x,{a},{code}")
        fx.write("requests.csv", "\n".join(lines) + "\n")
        fx.write("levels.json", [{"level": 1, "start": iso(m0), "end": iso(l1_end / 1000)},
                                 {"level": 4, "start": iso(s4 / 1000), "end": iso(s4 / 1000 + 21.5)}])
        fx.write("request-body.json", {"question": "synthetic", "mode": "SYNC"})
        if quotas_file is not None:
            fx.write("bedrock-quotas.json", quotas_file)
        fx.write("cloudwatch.json", cw_doc([
            ("alb query-api RequestCount", "AWS/ApplicationELB", "RequestCount", "Sum", [(m0, 3.0), (m0 + 60, 1.0)]),
            ("bedrock synthesis Invocations", "AWS/Bedrock", "Invocations", "Sum", [(m0, 3.0), (m0 + 60, 2.0)]),
            ("bedrock synthesis InvocationThrottles", "AWS/Bedrock", "InvocationThrottles", "Sum", [(m0, 0.0), (m0 + 60, 3.0)]),
        ], 60))
        return fx.seal(), m0

    def test_query_load_answered_abstained_and_quotas(self):
        outcomes = {"abstained": 5, "abstentionCodes": {"DEADLINE_EXCEEDED": 1, "MODEL_TRANSIENT": 4}, "answered": 5,
                    "http200": 11, "requests": 12}
        limits = {"bedrockQuotas": self.HAIKU_QUOTA,
                  "serviceAutoscaling": {"query-api": {"min_tasks": 1, "max_tasks": 2, "follows_load": True, "request_target": 10,
                                                       "request_metric": "FILL(AWS/ApplicationELB RequestCountPerTarget Sum per minute, 0)",
                                                       "cpu_target": 60, "scale_out_cooldown_sec": 60, "scale_in_cooldown_sec": 300,
                                                       "policies": ["req", "cpu"]}}}
        fx, m0 = self.abstention_fixture("selftest-d4", outcomes, self.HAIKU_QUOTA, limits, [])
        before = tree_hashes(fx.raw)
        out = derive.derive(fx.raw)
        self.assertEqual(tree_hashes(fx.raw), before, "raw files must not change")
        s = load_json(os.path.join(out, "summary.json"))
        ql = s["queryLoad"]
        self.assertEqual(ql["requestsCsv"]["format"], "requests-csv-11-columns")
        self.assertEqual((ql["requests"], ql["errors"], ql["ok"], ql["answered"], ql["abstained"], ql["outcomeUnknown"]),
                         (12, 1, 11, 5, 5, 1))
        self.assertEqual(ql["abstentionCodes"], {"DEADLINE_EXCEEDED": 1, "MODEL_TRANSIENT": 4})
        self.assertIs(ql["requestOutcomes"]["agree"], True)
        self.assertEqual(ql["requestOutcomes"]["recomputed"], outcomes)
        rows = {int(r["concurrency"]): r for r in read_csv(os.path.join(out, "levels.csv"))}
        # Level 1: 4 requests in 51 s; answered latencies 15, 16, 17 s.
        self.assertEqual((rows[1]["answered"], rows[1]["abstained"], rows[1]["outcome_unknown"]), ("3", "1", "0"))
        self.assertEqual((rows[1]["answered_p50_ms"], rows[1]["answered_p95_ms"], rows[1]["abstained_p50_ms"]),
                         ("16000", "17000", "3000"))
        self.assertEqual(rows[1]["throughput_rps"], str(round(4 / 51, 4)))
        self.assertEqual(rows[1]["answered_throughput_rps"], str(round(3 / 51, 4)))
        # Level 4: ok p50 3500 (abstentions dominate), answered p50 20000; the 503 is an error, the bare 2xx unknown.
        self.assertEqual((rows[4]["ok"], rows[4]["errors"], rows[4]["answered"], rows[4]["abstained"], rows[4]["outcome_unknown"]),
                         ("7", "1", "2", "4", "1"))
        self.assertEqual((rows[4]["ok_p50_ms"], rows[4]["answered_p50_ms"], rows[4]["answered_p95_ms"],
                          rows[4]["abstained_p50_ms"], rows[4]["abstained_p95_ms"]), ("3500", "20000", "21000", "3500", "21500"))
        self.assertEqual((rows[4]["duration_s"], rows[4]["answered_throughput_rps"], rows[4]["abstained_throughput_rps"]),
                         ("21.5", str(round(2 / 21.5, 4)), str(round(4 / 21.5, 4))))
        self.assertEqual([(r["concurrency"], r["abstention_code"], r["count"]) for r in read_csv(os.path.join(out, "abstention_codes.csv"))],
                         [("1", "MODEL_TRANSIENT", "1"), ("4", "DEADLINE_EXCEEDED", "1"), ("4", "MODEL_TRANSIENT", "3")])
        rpm = read_csv(os.path.join(out, "requests_per_minute.csv"))
        self.assertEqual((sum(int(r["answered"]) for r in rpm), sum(int(r["abstained"]) for r in rpm)), (5, 5))
        bpm = {r["minute_utc"]: r for r in read_csv(os.path.join(out, "bedrock_per_minute.csv"))}
        # Minute m0: level 1 ends at +15, +31, +48 (answers); +51 is the MODEL_TRANSIENT.
        self.assertEqual((bpm[iso(m0)]["client_completed"], bpm[iso(m0)]["client_answered"], bpm[iso(m0)]["client_abstained"],
                          bpm[iso(m0)]["client_answered_p50_ms"]), ("4", "3", "1", "16000"))
        self.assertTrue(any("abstention-from-summary-v1" in n for n in ql["notMeasured"]))
        self.assertFalse(any("9-column" in n for n in ql["notMeasured"]))
        bq = ql["bedrockQuotas"]
        self.assertEqual((bq["status"], bq["source"], bq["rawFileAndRunRecordAgree"]), ("recorded", "bedrock-quotas.json", True))
        self.assertEqual([(q["code"], q["value"]) for q in bq["quotas"]], [("L-CCA5DF70", 10)])
        sc = ql["scaling"]
        self.assertIs(sc["followsLoad"], True)
        self.assertEqual(sc["requestMetric"], "FILL(AWS/ApplicationELB RequestCountPerTarget Sum per minute, 0)")
        with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
            md = f.read()
        self.assertIn("**BEDROCK THROTTLED: 3 synthesis call(s) throttled in 1 period(s)", md)
        self.assertIn("5 of 11 2xx replies were abstentions", md)
        self.assertIn("**BEDROCK QUOTAS (applied value read by the runner at run time): L-CCA5DF70 (Cross-region model "
                      "inference requests per minute for Anthropic Claude Haiku 4.5) = 10 [bedrock-quotas.json]**", md)
        self.assertLess(md.index("BEDROCK THROTTLED"), md.index("BEDROCK QUOTAS"))
        self.assertLess(md.index("BEDROCK QUOTAS"), md.index("| Field | Value |"))
        self.assertIn('**ABSTENTIONS: 5 of 11 2xx replies were audited abstentions (codes {"DEADLINE_EXCEEDED": 1, '
                      '"MODEL_TRANSIENT": 4}', md)
        self.assertNotIn("REQUESTS.CSV FORMAT", md)
        self.assertIn("| 4 | 8 | 1 | 0.125 | 3500 | 21500 | 21500 | 0.3721 | 2 | 4 | 20000 | 21000 | 0.093 |", md)
        first = tree_hashes(out)
        out2 = derive.derive(fx.raw)
        self.assertEqual(tree_hashes(out2), first, "byte-identical on a re-run")

    def test_runner_outcome_mismatch_and_quota_read_failure(self):
        wrong = {"abstained": 4, "abstentionCodes": {"MODEL_TRANSIENT": 4}, "answered": 6, "http200": 11, "requests": 12}
        err = "service-quotas get-service-quota failed"
        fx, _m0 = self.abstention_fixture("selftest-d5", wrong, {"error": err}, {"bedrockQuotas": None},
                                          [{"file": "bedrock-quotas.json", "error": err}])
        out = derive.derive(fx.raw)
        s = load_json(os.path.join(out, "summary.json"))
        ql = s["queryLoad"]
        self.assertIs(ql["requestOutcomes"]["agree"], False)
        self.assertEqual(ql["requestOutcomes"]["runner"], wrong)
        self.assertEqual(ql["bedrockQuotas"]["status"], f"read failed: {err}")
        self.assertEqual((ql["bedrockQuotas"]["quotas"], ql["bedrockQuotas"]["source"]), ([], None))
        self.assertEqual(s["collectionErrors"]["count"], 1)
        with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
            md = f.read()
        self.assertIn(f"**BEDROCK QUOTAS (applied value read by the runner at run time): read failed: {err}**", md)
        self.assertIn("INCOMPLETE COLLECTION: 1 read(s) failed", md)

    def test_requests_csv_malformed_refused(self):
        header11 = "level,client,seq,start_epoch_ms,end_epoch_ms,latency_ms,http_status,curl_exit,query_id_or_error,abstained,abstention_code"
        cases = [
            ("bad-header", "level,client,seq,start_epoch_ms,end_epoch_ms,latency_ms,http_status,curl_exit,query_id\n1,1,1,0,1,1,200,0,q\n",
             "neither the 9-column nor the 11-column"),
            ("short-line", header11 + "\n1,1,1,0,1,1,200,0,q\n", "has 9 fields, the header has 11"),
            ("no-code", header11 + "\n1,1,1,0,1,1,200,0,q,true,\n", "abstained 'true' with abstention_code ''"),
            ("bad-flag", header11 + "\n1,1,1,0,1,1,200,0,q,maybe,\n", "abstained 'maybe'"),
            ("code-on-answer", header11 + "\n1,1,1,0,1,1,200,0,q,false,MODEL_TRANSIENT\n", "abstained 'false'"),
            ("lower-code", header11 + "\n1,1,1,0,1,1,200,0,q,true,model_transient\n", "abstained 'true'"),
        ]
        for run_id, content, msg in cases:
            fx = Fixture(self.base, "d-query-load", f"selftest-bad-{run_id}", "query-load")
            fx.write("requests.csv", content)
            fx.seal()
            with self.assertRaisesRegex(derive.DeriveError, msg, msg=run_id):
                derive.derive(fx.raw)
            self.assertFalse(os.path.exists(os.path.join(self.base, "experiments", "d-query-load", "derived", f"selftest-bad-{run_id}")),
                             "a refused derivation writes nothing")

    def test_record_without_collection_errors_field(self):
        fx = self.query_load_fixture()  # record written like a pre-work-order-02 runner: no field
        out = derive.derive(fx.raw)
        s = load_json(os.path.join(out, "summary.json"))
        self.assertFalse(s["collectionErrors"]["recordedByRunner"])
        self.assertEqual(s["collectionErrors"]["count"], 0)
        with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
            md = f.read()
        self.assertIn("run-record.json has no collectionErrors field", md)
        self.assertIsNone(s["queryLoad"]["scaling"]["requestTargetPerTaskPerMinute"])
        self.assertFalse(s["queryLoad"]["scaling"]["scaleInObserved"])

    def test_unrecovered_episode_is_reported(self):
        fx = Fixture(self.base, "f-failure-recovery", "selftest-f2", "failure-recovery", status="FAILED")
        lines = [json.dumps({"at": iso(T0 + 15 * k), "queues": {},
                             "services": {"query-api": {"desired": 1, "running": 1 if k < 2 else 0, "pending": 0}}})
                 for k in range(5)]
        fx.write("observations.jsonl", "\n".join(lines) + "\n")
        fx.seal()  # a failed run may lack service-events.json and cloudwatch.json
        out = derive.derive(fx.raw)
        rec = read_csv(os.path.join(out, "recovery.csv"))
        self.assertEqual(rec[0]["recovered_utc"], "")
        self.assertIn("NOT RECOVERED", rec[0]["note"])
        s = load_json(os.path.join(out, "summary.json"))
        self.assertEqual(s["status"], "FAILED")
        self.assertFalse(s["cloudwatch"]["present"])

    # ----------------------------------------------------------------------------------------
    # derive v8: scale inputs of the 10K and 50K runs and the option (a) burst projection
    # ----------------------------------------------------------------------------------------
    # v9: a line of the current version (er-memory-preflight-v2) for 200000 candidates and 120000 mentions:
    # 200000 x 3250 + 120000 x 7800 = 1,586,000,000 bytes = 1.48 GiB; x 1.5 = 2,379,000,000 = 2.22 GiB.
    PREFLIGHT = ("entity-resolution: memory preflight er-memory-preflight-v2: candidates={c} mentions={m} "
                 "liveFloor=1.48 GiB recommendedXmx=2.22 GiB maxHeap=10.00 GiB verdict=OK")
    # A historical v1 line for the same counts: 200000 x 2400 + 120000 x 6000 = 1.2e9 = 1.12 GiB; x 1.5 = 1.68 GiB.
    PREFLIGHT_V1 = ("entity-resolution: memory preflight er-memory-preflight-v1: candidates={c} mentions={m} "
                    "liveFloor=1.12 GiB recommendedXmx=1.68 GiB maxHeap=10.00 GiB verdict=OK")
    # The real 10K line of pipeline run p15-10k-02 under v2 (agent-report-59, work order 30).
    PREFLIGHT_10K_V2 = ("entity-resolution: memory preflight er-memory-preflight-v2: candidates=842092 mentions=139941 "
                        "liveFloor=3.57 GiB recommendedXmx=5.35 GiB maxHeap=6.00 GiB verdict=OK")
    RESOURCES = ("entity-resolution: resources candidates={c} mentions={m} readMs=41000 resolveMs=250000 writeMs=90000 "
                 "maxHeapBytes=10737418240")

    def scale_fixture(self, exp_id, run_id, kind, hadoop, spark, er_step_state="COMPLETED", record_lines=None,
                      blocking_map_output=400000):
        fx = Fixture(self.base, exp_id, run_id, kind)
        fx.write("execution.json", {"name": run_id, "status": "SUCCEEDED", "startDate": iso(T0), "stopDate": iso(T0 + 3000)})
        h = history([("HadoopStage", 300, 1200, 1, False), ("EntityResolutionStage", 1200, 1900, 1, False),
                     ("SparkStage", 1900, 2600, 1, False)])
        if record_lines is not None:
            # The ER stage record as the workflow reads it (aws-sdk:s3:getObject, StringToJson): the stderr lines
            # inside a JSON string inside the event output, two levels of encoding.
            record = {"stage": "entity-resolution", "status": "SUCCEEDED", "stderrLines": record_lines}
            h["events"].append({"id": 99, "type": "TaskSucceeded", "timestamp": iso(T0 + 1905),
                                "taskSucceededEventDetails": {"output": json.dumps({"parsed": record})}})
        fx.write("execution-history.json", h)
        fx.write("emr-cluster.json", {"Cluster": {"Id": "j-S", "Status": {"State": "TERMINATED", "Timeline": {
            "CreationDateTime": iso(T0), "ReadyDateTime": iso(T0 + 240), "EndDateTime": iso(T0 + 2700)}}}})

        def step(name, state, a, b):
            return {"Name": name, "Status": {"State": state, "Timeline": {"StartDateTime": iso(T0 + a), "EndDateTime": iso(T0 + b)}}}
        fx.write("emr-steps.json", {"Steps": [step("hadoop-normalize", "COMPLETED", 300, 1200),
                                              step("entity-resolution", er_step_state, 1250, 1850),
                                              step("spark-graph-analytics", "COMPLETED", 1900, 2600)]})
        fx.write("emr-instance-groups.json", {"InstanceGroups": []})
        fx.write("hadoop-pipeline-report.json", hadoop)
        fx.write("spark-run-report.json", spark)
        sub = "org.apache.hadoop.mapreduce.jobhistory."
        counts = {"groups": [{"name": "org.apache.hadoop.mapreduce.TaskCounter",
                              "counts": [{"name": "MAP_OUTPUT_RECORDS", "value": blocking_map_output}]}]}
        events = [{"type": "JOB_SUBMITTED", "event": {sub + "JobSubmitted": {"jobid": "job_b", "jobName": "scholarchain-blocking",
                                                                              "submitTime": (T0 + 600) * 1000}}},
                  {"type": "JOB_FINISHED", "event": {sub + "JobFinished": {"jobid": "job_b", "finishTime": (T0 + 700) * 1000,
                                                                            "totalCounters": counts}}}]
        fx.write("mapreduce-job-events.jsonl", "".join(json.dumps(e) + "\n" for e in events))
        return fx.seal()

    @staticmethod
    def hadoop_10k(candidates_researcher=100000.0):
        # v9: 100000 researcher + 100000 work candidates by default (OK at 5x under er-memory-preflight-v2); v8 used
        # 300000 researcher candidates, which v2 projects to LOW_HEADROOM (the second fixture of the burst test).
        # Counter values as floats, as ujson writes them (Long counters through toDouble).
        return {"schemaVersion": "hadoop-pipeline-report-v1", "runId": "hrun-10k", "stages": [
            {"stage": "normalize", "status": "RAN", "counters": {
                "scholarchain.normalize/orcid.INPUT_SPLITS": 4.0, "scholarchain.normalize/orcid.INPUT_RECORDS": 9000.0,
                "scholarchain.normalize/orcid.ACCEPTED": 8950.0, "scholarchain.normalize/orcid.REJECTED": 50.0,
                "scholarchain.normalize/written.mentions": 120000.0, "scholarchain.normalize/written.works": 30000.0,
                "scholarchain.normalize/dblp.INPUT_RECORDS": 10000.0}},
            {"stage": "identifiers", "status": "RAN", "counters": {"scholarchain.identifiers/OVERSIZE_ID_GROUP": 1.0,
                                                                   "scholarchain.identifiers/GROUPS": 7000.0}},
            {"stage": "blocking", "status": "RAN", "counters": {
                "scholarchain.blocking/INPUT_RECORDS": 30000.0, "scholarchain.blocking/BLOCKS": 50000.0,
                "scholarchain.blocking/SINGLETON_BLOCK": 20000.0, "scholarchain.blocking/CANDIDATE_DRAFTS": 450000.0,
                "scholarchain.blocking/OVERSIZE_BLOCK": 12.0, "scholarchain.blocking/OVERSIZE_BLOCK_MEMBERS": 2000.0}},
            {"stage": "candidates", "status": "RAN", "counters": {
                "scholarchain.candidates/RESEARCHER.MATCH_CANDIDATES": candidates_researcher,
                "scholarchain.candidates/WORK.MATCH_CANDIDATES": 100000.0,
                "scholarchain.candidates/DUPLICATE": 50000.0, "scholarchain.candidates/CONFLICT": 0.0}}],
            "stats": [{"name": "largestBlock", "value": 140.0, "witness": "R|wang|j"},
                      {"name": "largestExpandedBlock", "value": 50.0, "witness": "R|li|x"},
                      {"name": "largestIdGroup", "value": 310.0, "witness": "orcid:0000"}]}

    @staticmethod
    def spark_10k(drop=None):
        ds = {"graph-nodes": 100000, "graph-edges": 150000, "coauthor-edges": 90000, "researcher-metrics": 60000,
              "semantic-summaries": 80000, "integrity-violations": 999}
        return {"schemaVersion": "spark-run-report-v1", "runId": "srun-10k",
                "datasets": [{"name": k, "schemaVersion": "v1", "recordCount": float(v)} for k, v in sorted(ds.items()) if k != drop]}

    def test_burst_projection_from_10k_counters(self):
        # The preflight line twice (a stage record that repeats it): counted once.
        lines = [self.PREFLIGHT.format(c=200000, m=120000), self.PREFLIGHT.format(c=200000, m=120000),
                 self.RESOURCES.format(c=200000, m=120000)]
        fx = self.scale_fixture("a-pipeline-baseline", "selftest-a10k", "pipeline-baseline", self.hadoop_10k(),
                                self.spark_10k(), record_lines=lines)
        before = tree_hashes(fx.raw)
        out = derive.derive(fx.raw)
        self.assertEqual(tree_hashes(fx.raw), before, "raw files must not change")
        s = load_json(os.path.join(out, "summary.json"))
        si = s["scaleInputs"]
        self.assertEqual((si["orcidInputSplits"], si["orcidInputRecords"], si["orcidAccepted"], si["orcidRejected"]),
                         (4, 9000, 8950, 50))
        self.assertEqual((si["mentionsWritten"], si["worksWritten"]), (120000, 30000))
        self.assertEqual(si["matchCandidates"], {"RESEARCHER": 100000, "WORK": 100000})
        self.assertEqual((si["matchCandidatesTotal"], si["candidateDuplicates"], si["candidateConflicts"]), (200000, 50000, 0))
        self.assertEqual((si["blocks"], si["singletonBlocks"], si["candidateDrafts"], si["oversizeBlocks"],
                          si["oversizeBlockMembers"]), (50000, 20000, 450000, 12, 2000))
        # 2000 oversize memberships of the blocking job's 400000 map output records.
        self.assertEqual((si["blockMemberships"], si["oversizeBlockMemberShare"]), (400000, 0.005))
        self.assertEqual((si["largestBlock"], si["largestExpandedBlock"], si["largestIdGroup"], si["oversizeIdGroups"]),
                         (140, 50, 310, 1))
        self.assertEqual(si["erStepDurationS"], 600)
        self.assertEqual(si["erPreflight"], {"version": "er-memory-preflight-v2", "candidates": 200000, "mentions": 120000,
                                             "liveFloorGiB": 1.48, "recommendedXmxGiB": 2.22, "maxHeapGiB": 10.0,
                                             "verdict": "OK", "liveFloorGiBByVersionCoefficients": 1.48,
                                             "recommendedXmxGiBByVersionCoefficients": 2.22,
                                             "consistentWithVersionCoefficients": True})
        self.assertEqual(si["erPreflightLines"], 1)
        self.assertEqual((si["erPreflightVersions"], si["erPreflightConsistentWithVersionCoefficients"],
                          si["erPreflightUnknownVersions"], si["erPreflightMalformedVersions"]),
                         (["er-memory-preflight-v2"], True, [], []))
        self.assertEqual(si["erResources"]["resolveMs"], 250000)
        self.assertIs(si["erPreflightAgreesWithHadoopCounters"], True)
        # 100000 + 150000 + 90000 + 60000 + 80000; integrity-violations is not opened by embed-enqueue.
        self.assertEqual((si["exportRecordsDeclaredEquivalent"], si["exportDatasetsMissing"]), (480000, []))

        bp = s["burstProjection"]
        self.assertEqual((bp["preflightVersion"], bp["runPreflightVersions"], bp["projectionRefused"]),
                         ("er-memory-preflight-v2", ["er-memory-preflight-v2"], None))
        self.assertEqual(bp["preflightCoefficients"], {"liveBytesPerCandidate": 3250, "liveBytesPerMention": 7800,
                                                       "gcHeadroom": 1.5})
        # 10K: 200000 x 3250 + 120000 x 7800 = 1,586,000,000 bytes; x 1.5 = 2,379,000,000.
        self.assertEqual((bp["measured10k"]["liveFloorBytes"], bp["measured10k"]["recommendedHeapBytes"],
                          bp["measured10k"]["version"]), (1586000000, 2379000000, "er-memory-preflight-v2"))
        self.assertIsNone(bp["measured10k"]["verdict"])
        # Linear x 5: 1,000,000 x 3250 + 600,000 x 7800 = 7.93e9; recommended 1.1895e10 <= 12 GiB (12,884,901,888): OK.
        lin = bp["linear"]
        self.assertEqual((lin["candidates"], lin["mentions"], lin["liveFloorBytes"], lin["recommendedHeapBytes"]),
                         (1000000, 600000, 7930000000, 11895000000))
        self.assertEqual((lin["recommendedHeapGiB"], lin["heapBytes"], lin["verdict"]), (11.08, 12 * 1024 ** 3, "OK"))
        # Quadratic sensitivity: candidates x 25 = 5,000,000: floor 2.093e10 > 12 GiB: INSUFFICIENT; recommended 29.24 GiB.
        q = bp["quadraticSensitivity"]
        self.assertEqual((q["candidates"], q["mentions"], q["liveFloorBytes"], q["verdict"]),
                         (5000000, 600000, 20930000000, "INSUFFICIENT"))
        self.assertEqual((bp["erStepDurationProjectedLinearS"], bp["erStepDurationProjectedQuadraticS"]), (3000, 15000))
        self.assertEqual((bp["exportRecordsProjected"], bp["exportFitsBurstLimit"]), (2400000, True))
        self.assertIs(bp["linearVerdictOk"], True)
        self.assertIs(bp["allConditionsMet"], True)

        rows = read_csv(os.path.join(out, "er_scale_counters.csv"))
        names = [(r["source"], r["name"]) for r in rows]
        self.assertIn(("normalize", "orcid.INPUT_SPLITS"), names)
        self.assertNotIn(("normalize", "dblp.INPUT_RECORDS"), names, "only the ORCID and written counters of normalize")
        self.assertEqual({r["value"] for r in rows if r["name"] == "largestBlock"}, {"140"})
        with open(os.path.join(out, "er_scale_counters.csv"), encoding="utf-8") as f:
            self.assertNotIn("wang", f.read(), "stat witness keys stay in the raw file")
        with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
            md = f.read()
        self.assertIn("**BURST PRECONDITION (option (a), computed from this run's raw counters; the human decides): ER at 5x "
                      "(linear, er-memory-preflight-v2) needs a recommended -Xmx of 11.08 GiB, verdict at 12 GiB OK; "
                      "quadratic sensitivity (candidates x 25) 29.24 GiB, INSUFFICIENT; export records 5 x 480000 = "
                      "2400000 against 2500000: fits; all conditions met: true. See burstProjection.**", md)
        self.assertLess(md.index("BURST PRECONDITION"), md.index("| Field | Value |"))
        self.assertIn("## burstProjection", md)
        self.assertNotIn("ER PREFLIGHT VERSION UNKNOWN", md)
        self.assertNotIn("ER PREFLIGHT LINE INCONSISTENT", md)

        # Over the line: the v8 fixture's 300,000 researcher candidates make 400,000 at 10K, 2M linear: floor
        # 2,000,000 x 3250 + 600,000 x 7800 = 1.118e10 <= 12 GiB, recommended 1.677e10 > 12 GiB: LOW_HEADROOM, so the
        # computed rule is not met. Under v1 the same counts were OK (8.4e9 floor, 1.26e10 recommended).
        fx2 = self.scale_fixture("a-pipeline-baseline", "selftest-a10k-low", "pipeline-baseline",
                                 self.hadoop_10k(candidates_researcher=300000.0), self.spark_10k(), record_lines=lines)
        s2 = load_json(os.path.join(derive.derive(fx2.raw), "summary.json"))
        lin2 = s2["burstProjection"]["linear"]
        self.assertEqual((lin2["liveFloorBytes"], lin2["recommendedHeapBytes"], lin2["verdict"]),
                         (11180000000, 16770000000, "LOW_HEADROOM"))
        self.assertIs(s2["burstProjection"]["allConditionsMet"], False)
        self.assertEqual(derive.er_preflight_estimate(2000000, 600000, 12 * 1024 ** 3, "er-memory-preflight-v1")["verdict"],
                         "OK")
        # The stage record's line names 200000 candidates; the Hadoop counters now give 400000.
        self.assertIs(s2["scaleInputs"]["erPreflightAgreesWithHadoopCounters"], False)

    def test_burst_projection_inputs_missing_and_burst_kind(self):
        # A without the preflight line, without a completed ER step, and with one export dataset missing.
        fx = self.scale_fixture("a-pipeline-baseline", "selftest-a-miss", "pipeline-baseline", self.hadoop_10k(),
                                self.spark_10k(drop="semantic-summaries"), er_step_state="FAILED")
        out = derive.derive(fx.raw)
        s = load_json(os.path.join(out, "summary.json"))
        si, bp = s["scaleInputs"], s["burstProjection"]
        self.assertTrue(si["erPreflight"].startswith("not collected: no ER memory preflight line of a known version "
                                                     "(er-memory-preflight-v1, er-memory-preflight-v2)"))
        self.assertEqual((si["erPreflightVersions"], si["erPreflightUnknownVersions"]), ([], []))
        self.assertIsNone(si["erPreflightConsistentWithVersionCoefficients"])
        self.assertTrue(si["erResources"].startswith("not collected: no entity-resolution: resources line"))
        self.assertEqual(si["erPreflightLines"], 0)
        self.assertIsNone(si["erPreflightAgreesWithHadoopCounters"])
        self.assertIsNone(si["erStepDurationS"])
        self.assertEqual((si["exportRecordsDeclaredEquivalent"], si["exportDatasetsMissing"]), (None, ["semantic-summaries"]))
        self.assertEqual(bp["linear"]["verdict"], "OK", "the ER projection needs only the Hadoop counters")
        self.assertEqual((bp["exportRecordsProjected"], bp["exportFitsBurstLimit"]), (None, None))
        self.assertIsNone(bp["erStepDurationProjectedLinearS"])
        self.assertIsNone(bp["allConditionsMet"], "unknown, never true, when an input is missing")
        with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
            md = f.read()
        self.assertIn("export record total not computable (spark-run-report.json datasets missing); all conditions met: unknown",
                      md)

        # A whose Hadoop report is a collection placeholder: no counter is invented.
        fx2 = self.scale_fixture("a-pipeline-baseline", "selftest-a-noh", "pipeline-baseline", {"error": "s3 get failed"},
                                 self.spark_10k())
        s2 = load_json(os.path.join(derive.derive(fx2.raw), "summary.json"))
        self.assertEqual((s2["scaleInputs"]["orcidInputSplits"], s2["scaleInputs"]["matchCandidatesTotal"],
                          s2["scaleInputs"]["oversizeBlockMemberShare"]), (None, None, None))
        self.assertIsNone(s2["burstProjection"]["linear"])
        self.assertIsNone(s2["burstProjection"]["allConditionsMet"])

        # B: the same scale inputs (the 50K measurement for the A-against-B comparison), no projection.
        fx3 = self.scale_fixture("b-pipeline-burst", "selftest-b50k", "pipeline-burst", self.hadoop_10k(), self.spark_10k(),
                                 blocking_map_output=0)
        out3 = derive.derive(fx3.raw)
        s3 = load_json(os.path.join(out3, "summary.json"))
        self.assertEqual(s3["scaleInputs"]["orcidInputSplits"], 4)
        self.assertIsNone(s3["scaleInputs"]["oversizeBlockMemberShare"], "no share over 0 memberships")
        self.assertNotIn("burstProjection", s3)
        with open(os.path.join(out3, "summary.md"), encoding="utf-8") as f:
            self.assertNotIn("BURST PRECONDITION", f.read())

    # v9 (work order 30): each case runs end to end first, so it fails against derive v8 on its own (v8 parses only
    # v1 lines, without a version field, and has no unknown-version refusal).
    # v10 (work order 86): A's source p15-10k-07 ran ER at a 6 GiB heap (its v2 line names maxHeap=6.00). The projection
    # does not depend on that heap: it applies the current preflight to 5 x the counters at the 50K heap of 12 GiB. The
    # counts are p15-10k-07's (842,092 candidates, 139,941 mentions, export total 1,065,082 from embed-enqueue's
    # exportRecordsDeclared); the split over candidate kinds and export datasets is synthetic.
    def test_burst_projection_p15_10k_07_counts(self):
        hadoop = self.hadoop_10k(candidates_researcher=742092.0)
        hadoop["stages"][0]["counters"]["scholarchain.normalize/written.mentions"] = 139941.0
        spark = self.spark_10k()
        sizes = {"graph-nodes": 195491, "graph-edges": 249624, "coauthor-edges": 242251, "researcher-metrics": 58077,
                 "semantic-summaries": 319639}
        self.assertEqual(sum(sizes.values()), 1065082)
        for d in spark["datasets"]:
            if d["name"] in sizes:
                d["recordCount"] = float(sizes[d["name"]])
        fx = self.scale_fixture("a-pipeline-baseline", "selftest-a-p15-10k-07", "pipeline-baseline", hadoop, spark,
                                record_lines=[self.PREFLIGHT_10K_V2])
        out = derive.derive(fx.raw)
        s = load_json(os.path.join(out, "summary.json"))
        si, bp = s["scaleInputs"], s["burstProjection"]
        self.assertEqual((si["matchCandidatesTotal"], si["mentionsWritten"], si["exportRecordsDeclaredEquivalent"]),
                         (842092, 139941, 1065082))
        self.assertEqual((si["erPreflight"]["maxHeapGiB"], si["erPreflight"]["verdict"],
                          si["erPreflightConsistentWithVersionCoefficients"], si["erPreflightAgreesWithHadoopCounters"]),
                         (6.0, "OK", True, True))
        self.assertEqual((bp["heapBytes"], bp["preflightVersion"]), (12 * 1024 ** 3, "er-memory-preflight-v2"))
        self.assertEqual((bp["measured10k"]["liveFloorBytes"], bp["measured10k"]["recommendedHeapBytes"]),
                         (3828338800, 5742508200))
        # Linear x 5: 4,210,460 x 3250 + 699,705 x 7800 = 19,141,694,000 > 12 GiB (12,884,901,888): INSUFFICIENT;
        # recommended ceil(x 1.5) = 28,712,541,000 = 26.74 GiB.
        lin = bp["linear"]
        self.assertEqual((lin["candidates"], lin["mentions"], lin["liveFloorBytes"], lin["recommendedHeapBytes"],
                          lin["recommendedHeapGiB"], lin["verdict"]),
                         (4210460, 699705, 19141694000, 28712541000, 26.74, "INSUFFICIENT"))
        self.assertEqual((bp["quadraticSensitivity"]["recommendedHeapGiB"], bp["quadraticSensitivity"]["verdict"]),
                         (103.21, "INSUFFICIENT"))
        # Export: 5 x 1,065,082 = 5,325,410 > 2,500,000.
        self.assertEqual((bp["exportRecordsProjected"], bp["exportFitsBurstLimit"]), (5325410, False))
        self.assertEqual((bp["linearVerdictOk"], bp["allConditionsMet"]), (False, False))
        self.assertIn("whatever heap this run used", bp["rule"])
        self.assertNotIn("on the m5.xlarge primary only", bp["rule"])
        with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
            md = f.read()
        self.assertIn("needs a recommended -Xmx of 26.74 GiB, verdict at 12 GiB INSUFFICIENT; quadratic sensitivity "
                      "(candidates x 25) 103.21 GiB, INSUFFICIENT; export records 5 x 1065082 = 5325410 against 2500000: "
                      "does not fit; all conditions met: false.", md)

    def test_er_preflight_v1_line_read_with_v1_coefficients(self):
        # End to end, kind A with a historical v1 line: parsed with v1's coefficients; the projection still uses v2.
        fx = self.scale_fixture("a-pipeline-baseline", "selftest-a-v1line", "pipeline-baseline", self.hadoop_10k(),
                                self.spark_10k(), record_lines=[self.PREFLIGHT_V1.format(c=200000, m=120000)])
        s = load_json(os.path.join(derive.derive(fx.raw), "summary.json"))
        si, bp = s["scaleInputs"], s["burstProjection"]
        self.assertEqual((si["erPreflight"]["version"], si["erPreflight"]["liveFloorGiBByVersionCoefficients"],
                          si["erPreflightConsistentWithVersionCoefficients"], si["erPreflightVersions"]),
                         ("er-memory-preflight-v1", 1.12, True, ["er-memory-preflight-v1"]))
        self.assertIs(si["erPreflightAgreesWithHadoopCounters"], True)
        self.assertEqual((bp["preflightVersion"], bp["runPreflightVersions"], bp["linear"]["liveFloorBytes"],
                          bp["linear"]["verdict"]),
                         ("er-memory-preflight-v2", ["er-memory-preflight-v1"], 7930000000, "OK"))

        lines_in = derive.er_preflight_lines_in
        # A historical v1 line: 400000 x 2400 + 120000 x 6000 = 1.68e9 = 1.56 GiB; x 1.5 = 2.35 GiB, with v1's numbers.
        v1 = ("entity-resolution: memory preflight er-memory-preflight-v1: candidates=400000 mentions=120000 "
              "liveFloor=1.56 GiB recommendedXmx=2.35 GiB maxHeap=10.00 GiB verdict=OK")
        parsed, unknown, malformed = lines_in(v1)
        self.assertEqual((unknown, malformed), ([], []))
        self.assertEqual(parsed, [{"version": "er-memory-preflight-v1", "candidates": 400000, "mentions": 120000,
                                   "liveFloorGiB": 1.56, "recommendedXmxGiB": 2.35, "maxHeapGiB": 10.0, "verdict": "OK",
                                   "liveFloorGiBByVersionCoefficients": 1.56,
                                   "recommendedXmxGiBByVersionCoefficients": 2.35,
                                   "consistentWithVersionCoefficients": True}])

    def test_er_preflight_v2_line_read_with_v2_coefficients(self):
        # Kind B with the real 10K v2 line (agent-report-59): parsed, recomputed with v2's coefficients, consistent.
        fx = self.scale_fixture("b-pipeline-burst", "selftest-b-v2line", "pipeline-burst", self.hadoop_10k(),
                                self.spark_10k(), record_lines=[self.PREFLIGHT_10K_V2])
        si = load_json(os.path.join(derive.derive(fx.raw), "summary.json"))["scaleInputs"]
        self.assertEqual((si["erPreflight"]["version"], si["erPreflight"]["candidates"], si["erPreflight"]["mentions"],
                          si["erPreflight"]["liveFloorGiBByVersionCoefficients"],
                          si["erPreflight"]["recommendedXmxGiBByVersionCoefficients"],
                          si["erPreflightConsistentWithVersionCoefficients"], si["erPreflightVersions"]),
                         ("er-memory-preflight-v2", 842092, 139941, 3.57, 5.35, True, ["er-memory-preflight-v2"]))

        # Kind B with a v2-labelled line carrying v1 numbers: flagged inconsistent, no projection.
        bad = self.PREFLIGHT.format(c=200000, m=120000).replace("liveFloor=1.48", "liveFloor=1.12").replace(
            "recommendedXmx=2.22", "recommendedXmx=1.68")
        fx3 = self.scale_fixture("b-pipeline-burst", "selftest-b-mixed", "pipeline-burst", self.hadoop_10k(),
                                 self.spark_10k(), record_lines=[bad])
        out3 = derive.derive(fx3.raw)
        s3 = load_json(os.path.join(out3, "summary.json"))
        self.assertIs(s3["scaleInputs"]["erPreflightConsistentWithVersionCoefficients"], False)
        self.assertNotIn("burstProjection", s3)
        with open(os.path.join(out3, "summary.md"), encoding="utf-8") as f:
            self.assertIn("**ER PREFLIGHT LINE INCONSISTENT: ", f.read())

        lines_in = derive.er_preflight_lines_in
        # The real 10K v2 line: 842092 x 3250 + 139941 x 7800 = 3,828,338,800 = 3.57 GiB; x 1.5 = 5.35 GiB. Under v1 it
        # would be 2.66 and 4.00 GiB, so reading it with the wrong coefficients would be flagged.
        parsed, unknown, malformed = lines_in("prefix " + self.PREFLIGHT_10K_V2 + " suffix")
        self.assertEqual((unknown, malformed, len(parsed)), ([], [], 1))
        p = parsed[0]
        self.assertEqual((p["version"], p["candidates"], p["mentions"], p["liveFloorGiB"], p["recommendedXmxGiB"],
                          p["maxHeapGiB"], p["verdict"]),
                         ("er-memory-preflight-v2", 842092, 139941, 3.57, 5.35, 6.0, "OK"))
        self.assertEqual((p["liveFloorGiBByVersionCoefficients"], p["recommendedXmxGiBByVersionCoefficients"],
                          p["consistentWithVersionCoefficients"]), (3.57, 5.35, True))
        # A v2-labelled line carrying v1's numbers: read with v2's coefficients (keyed by its token), so inconsistent.
        mixed = self.PREFLIGHT_10K_V2.replace("liveFloor=3.57", "liveFloor=2.66").replace("recommendedXmx=5.35",
                                                                                          "recommendedXmx=4.00")
        p = lines_in(mixed)[0][0]
        self.assertEqual((p["version"], p["liveFloorGiB"], p["liveFloorGiBByVersionCoefficients"],
                          p["consistentWithVersionCoefficients"]), ("er-memory-preflight-v2", 2.66, 3.57, False))
        # The same numbers under the v1 token are consistent.
        self.assertIs(lines_in(mixed.replace("-v2:", "-v1:"))[0][0]["consistentWithVersionCoefficients"], True)
        # A decimal comma (the JVM default locale) is read as a point.
        p = lines_in(self.PREFLIGHT_10K_V2.replace("3.57", "3,57").replace("5.35", "5,35").replace("6.00", "6,00"))[0][0]
        self.assertEqual((p["liveFloorGiB"], p["maxHeapGiB"], p["consistentWithVersionCoefficients"]), (3.57, 6.0, True))
        # Java %.2f rounds half up: 0.125 GiB prints 0.13 (Python's format would print 0.12).
        self.assertEqual(derive.gib_as_printed(1024 ** 3 // 8), 0.13)

    def test_er_preflight_unknown_version_refused(self):
        # Kind A with an unknown version: the line is refused and so is the projection; summary.md flags both.
        fx2 = self.scale_fixture("a-pipeline-baseline", "selftest-a-v3line", "pipeline-baseline", self.hadoop_10k(),
                                 self.spark_10k(), record_lines=[self.PREFLIGHT.format(c=200000, m=120000).replace(
                                     "er-memory-preflight-v2", "er-memory-preflight-v3")])
        out2 = derive.derive(fx2.raw)
        s2 = load_json(os.path.join(out2, "summary.json"))
        si2, bp2 = s2["scaleInputs"], s2["burstProjection"]
        self.assertTrue(si2["erPreflight"].startswith("refused: the ER memory preflight line names er-memory-preflight-v3, "
                                                      "which scholarchain-experiment-derive-v13 does not know"))
        self.assertEqual((si2["erPreflightLines"], si2["erPreflightUnknownVersions"], si2["erPreflightVersions"]),
                         (0, ["er-memory-preflight-v3"], []))
        self.assertIsNone(si2["erPreflightAgreesWithHadoopCounters"])
        self.assertTrue(bp2["projectionRefused"].startswith("refused: this run's ER memory preflight line names "
                                                            "er-memory-preflight-v3"))
        self.assertEqual((bp2["measured10k"], bp2["linear"], bp2["quadraticSensitivity"], bp2["linearVerdictOk"],
                          bp2["allConditionsMet"]), (None, None, None, None, None))
        with open(os.path.join(out2, "summary.md"), encoding="utf-8") as f:
            md2 = f.read()
        self.assertIn("**ER PREFLIGHT VERSION UNKNOWN: memory preflight line(s) naming er-memory-preflight-v3 were refused "
                      "(not interpreted); scholarchain-experiment-derive-v13 knows er-memory-preflight-v1, "
                      "er-memory-preflight-v2. See scaleInputs.**", md2)
        self.assertIn("ER projection refused (unknown preflight version, see projectionRefused); export records 5 x 480000 "
                      "= 2400000 against 2500000: fits; all conditions met: unknown", md2)

        lines_in = derive.er_preflight_lines_in
        # An unknown version is refused, also with a body format derive does not know; never read with v1 or v2.
        v3 = self.PREFLIGHT_10K_V2.replace("er-memory-preflight-v2", "er-memory-preflight-v3")
        self.assertEqual(lines_in(v3), ([], ["er-memory-preflight-v3"], []))
        self.assertEqual(lines_in("entity-resolution: memory preflight er-memory-preflight-v3: candidates=1 mentions=2 "
                                  "floorBytes=10"), ([], ["er-memory-preflight-v3"], []))
        # A known version with another body format is not interpreted either.
        self.assertEqual(lines_in("entity-resolution: memory preflight er-memory-preflight-v2: candidates=1 mentions=2 "
                                  "liveFloor=abc"), ([], [], ["er-memory-preflight-v2"]))
        # The refusal message and the stage script's progress text are not preflight lines.
        self.assertEqual(lines_in("memory preflight er-memory-preflight-v2 refused the run before decoding: 1 candidates"),
                         ([], [], []))
        self.assertEqual(lines_in("entity-resolution: memory preflight line seen; publish the RUNNING record"), ([], [], []))
        with self.assertRaises(derive.DeriveError):
            derive.er_preflight_estimate(1, 1, None, "er-memory-preflight-v3")

    def test_er_preflight_mirror(self):
        est = derive.er_preflight_estimate
        # Current version er-memory-preflight-v2. mentions 1000: floor 7,800,000, recommended 11,700,000. Boundaries as
        # in MemoryPreflight.evaluate.
        self.assertEqual(derive.ER_PREFLIGHT_CURRENT, "er-memory-preflight-v2")
        self.assertEqual(est(0, 1000, 11700000)["verdict"], "OK")
        self.assertEqual(est(0, 1000, 11699999)["verdict"], "LOW_HEADROOM")
        self.assertEqual(est(0, 1000, 7800000)["verdict"], "LOW_HEADROOM")
        self.assertEqual(est(0, 1000, 7799999)["verdict"], "INSUFFICIENT")
        self.assertEqual(est(1, 0, 4875)["verdict"], "OK")  # 3250 x 1.5
        self.assertEqual(est(1, 0, 4874)["verdict"], "LOW_HEADROOM")
        self.assertEqual(est(1, 1, None)["recommendedHeapBytes"], 16575)  # (3250 + 7800) x 1.5
        self.assertEqual(est(1, 1, None)["version"], "er-memory-preflight-v2")
        self.assertIsNone(est(None, 1, 1))
        self.assertIsNone(est(1.5, 1, 1))
        # The v1 history is frozen (Phase 15 work order 14): 2400, 6000, 1.5.
        self.assertEqual(derive.ER_PREFLIGHT_COEFFICIENTS, {"er-memory-preflight-v1": (2400, 6000, 1.5),
                                                            "er-memory-preflight-v2": (3250, 7800, 1.5)})
        self.assertEqual(est(1, 1, None, "er-memory-preflight-v1")["recommendedHeapBytes"], 12600)
        self.assertEqual(est(0, 1000, 5999999, "er-memory-preflight-v1")["verdict"], "INSUFFICIENT")
        self.assertEqual(est(0, 1000, 6000000, "er-memory-preflight-v1")["verdict"], "LOW_HEADROOM")
        # The mirror must equal the ER module's constants and line formats (read-only; skipped outside the repository).
        root = os.path.dirname(os.path.dirname(HERE))
        src = os.path.join(root, "modules", "entity-resolution", "src", "main", "scala", "scholarchain", "er", "pipeline")
        if not os.path.isdir(src):
            self.skipTest("modules/entity-resolution not present")
        with open(os.path.join(src, "MemoryPreflight.scala"), encoding="utf-8") as f:
            mp = f.read()
        with open(os.path.join(src, "ResolveCli.scala"), encoding="utf-8") as f:
            cli = f.read()
        self.assertIn(f'val Version = "{derive.ER_PREFLIGHT_CURRENT}"', mp)
        per_candidate, per_mention, headroom = derive.ER_PREFLIGHT_COEFFICIENTS[derive.ER_PREFLIGHT_CURRENT]
        self.assertEqual((derive.ER_LIVE_BYTES_PER_CANDIDATE, derive.ER_LIVE_BYTES_PER_MENTION, derive.ER_GC_HEADROOM),
                         (per_candidate, per_mention, headroom))
        self.assertIn(f"val LiveBytesPerCandidate: Long = {per_candidate}L", mp)
        self.assertIn(f"val LiveBytesPerMention: Long = {per_mention}L", mp)
        self.assertIn(f"val GcHeadroom: Double = {headroom}", mp)
        # The calibration counts of the Scala source, through the mirror, give the floor its documentation states.
        cand = int(re.search(r"val ObservedCandidates: Long = (\d+)L", mp).group(1))
        ment = int(re.search(r"val ObservedMentions: Long = (\d+)L", mp).group(1))
        self.assertIn(f"the floor is {est(cand, ment, None)['liveFloorBytes']:,} bytes", mp)
        for key in ("memory preflight $Version: candidates=$candidates mentions=$mentions ", "liveFloor=${gib(liveFloorBytes)} ",
                    "recommendedXmx=${gib(recommendedHeapBytes)} ", "maxHeap=${gib(maxHeapBytes)} verdict=${verdict.wire}",
                    'f"${b / 1073741824.0}%.2f GiB"'):
            self.assertIn(key, mp)
        for key in ('"entity-resolution: resources candidates=', "mentions=${inputs.mentions.size} readMs=$readMs ",
                    's"resolveMs=', 's"writeMs=', "maxHeapBytes=$maxHeapBytes"):
            self.assertIn(key, cli)

    # ----------------------------------------------------------------------------------------
    # v12 (work order 107, decision-18): the MapReduce job index of the job-history file names, the shuffle statement
    # and A's capacity statement. The five names are a-p15-10k-07-r1's (run-record.json collectionErrors), verbatim.
    A07_NAMES = [
        "job_1795667600839_0001-1795667717200-hadoop-scholarchain%2Dnormalize-1795668222696-44-6-SUCCEEDED-root.default-1795667726604.jhist.gz",
        "job_1795667600839_0002-1795668228886-hadoop-scholarchain%2Didentifiers-1795668280281-12-3-SUCCEEDED-root.default-1795668234594.jhist.gz",
        "job_1795667600839_0003-1795668285368-hadoop-scholarchain%2Dblocking-1795668338194-6-6-SUCCEEDED-root.default-1795668291125.jhist.gz",
        "job_1795667600839_0004-1795668341879-hadoop-scholarchain%2Dcandidates-1795668466244-29-6-SUCCEEDED-root.default-1795668347569.jhist.gz",
        "job_1795667600839_0005-1795668473777-hadoop-scholarchain%2Dteams-1795668512194-6-6-SUCCEEDED-root.default-1795668479444.jhist.gz",
    ]
    NO_EVENT = " holds no job-level event (JOB_SUBMITTED, JOB_FINISHED, JOB_FAILED, JOB_KILLED, JOB_ERROR)"

    def index_fixture(self, exp_id, run_id, kind, errors, limits=None, peak_instances=3, spark=True, events=""):
        """An A or B run whose job histories all failed with the given collectionErrors texts (or no field when errors
        is None); emr-instances.json gives peak_instances concurrent CORE instances."""
        extra = {} if errors is None else {"collectionErrors": [{"file": "mapreduce-job-events.jsonl", "error": e}
                                                                for e in errors]}
        fx = Fixture(self.base, exp_id, run_id, kind, record_extra=extra,
                     run_ids={"experimentRunId": run_id, "mapreduceJobHistoryFiles": 0,
                              "mapreduceJobHistoryFilesAttempted": len(errors or [])})
        fx.write("execution.json", {"name": "run-x", "status": "SUCCEEDED", "startDate": iso(T0), "stopDate": iso(T0 + 1600)})
        fx.write("execution-history.json", history([("HadoopStage", 300, 900, 1, False)]))
        fx.write("emr-cluster.json", {"Cluster": {"Id": "j-I", "Status": {"State": "TERMINATED", "Timeline": {
            "CreationDateTime": iso(T0), "ReadyDateTime": iso(T0 + 240), "EndDateTime": iso(T0 + 1500)}}}})
        fx.write("emr-steps.json", {"Steps": []})
        fx.write("emr-instance-groups.json", {"InstanceGroups": [
            {"Id": "ig-M", "Name": "primary", "InstanceGroupType": "MASTER", "RequestedInstanceCount": 1},
            {"Id": "ig-C", "Name": "core", "InstanceGroupType": "CORE", "RequestedInstanceCount": 1}]})
        fx.write("emr-managed-scaling.json", limits if limits is not None else {"ManagedScalingPolicy": {"ComputeLimits": {
            "UnitType": "Instances", "MinimumCapacityUnits": 1, "MaximumCapacityUnits": 3, "MaximumOnDemandCapacityUnits": 3}}})

        def inst(i, g, r, e):
            return {"Id": i, "InstanceGroupId": g, "InstanceType": "m5.xlarge", "Market": "ON_DEMAND",
                    "Status": {"State": "TERMINATED", "StateChangeReason": {"Code": "CLUSTER_TERMINATED"},
                               "Timeline": {"CreationDateTime": iso(T0 + r - 60), "ReadyDateTime": iso(T0 + r),
                                            "EndDateTime": iso(T0 + e)}}}
        fx.write("emr-instances.json", {"Instances": [inst("ci-m", "ig-M", 240, 1500)] + [
            inst(f"ci-c{k}", "ig-C", 240 + 10 * k, 1500) for k in range(peak_instances)]})
        if spark:
            fx.write("spark-run-report.json", {"runId": "srun", "partitioning": {"shufflePartitions": 8, "graphPartitions": 8,
                                                                                 "outputPartitions": 2},
                                               "integrityViolations": {"total": 0}, "datasets": []})
        fx.write("mapreduce-job-events.jsonl", events)
        return fx.seal()

    def test_job_index_name_parser(self):
        parse = derive.parse_job_index_name
        row, why = parse(self.A07_NAMES[0])
        self.assertIsNone(why)
        self.assertEqual(row, {"jobId": "job_1795667600839_0001", "jobName": "scholarchain-normalize", "user": "hadoop",
                               "queue": "root.default", "status": "SUCCEEDED", "submitMs": 1795667717200,
                               "startMs": 1795667726604, "finishMs": 1795668222696, "durationMsSubmitToFinish": 505496,
                               "durationMsStartToFinish": 496092, "finishedMaps": 44, "finishedReduces": 6,
                               "fileName": self.A07_NAMES[0]})
        # .jhist without .gz, '+' as a space and two escapes in one field (java.net.URLDecoder), FAILED and KILLED.
        row, why = parse("job_1_0007-1000-hadoop-my+job%2Dx%2Dy-5000-3-0-FAILED-root.q%2D1-2000.jhist")
        self.assertIsNone(why)
        self.assertEqual((row["jobName"], row["queue"], row["status"], row["finishedMaps"], row["finishedReduces"],
                          row["durationMsSubmitToFinish"], row["durationMsStartToFinish"]),
                         ("my job-x-y", "root.q-1", "FAILED", 3, 0, 4000, 3000))
        row, why = parse("job_1_0008-1000-hadoop-k-1000-0-0-KILLED-root.default-1000.jhist.gz")
        self.assertIsNone(why)
        self.assertEqual((row["status"], row["durationMsSubmitToFinish"], row["finishedMaps"]), ("KILLED", 0, 0))
        # Malformed names: reported with a reason, never guessed.
        bad = {
            "job_3.jhist": "1 '-'-separated fields, the job index format has 10",
            "job_1_0001-1000-hadoop-scholarchain-normalize-5000-3-1-SUCCEEDED-root.default-2000.jhist.gz":
                "11 '-'-separated fields, the job index format has 10",
            "job_1_0001-1000-hadoop-n-5000-3-1-SUCCEEDED-root.default.jhist": "9 '-'-separated fields, the job index format has 10",
            "job_1_0001-1000-hadoop-n-5000-3-1-SUCCEEDED-root.default-2000.txt": "does not end with .jhist or .jhist.gz",
            "task_1_0001-1000-hadoop-n-5000-3-1-SUCCEEDED-root.default-2000.jhist": "field jobId 'task_1_0001' is not",
            "job_1_0001-1000-hadoop-n-5000-x-1-SUCCEEDED-root.default-2000.jhist": "field numMaps 'x' is not a non-negative integer",
            "job_1_0001-1000-hadoop-n-5000-3-1-SUCCEEDED-root.default-%2D1.jhist": "field jobStartTime '-1' is not a non-negative",
            "job_1_0001-1000-hadoop-n-5000-3-1-RUNNING-root.default-2000.jhist": "field jobStatus 'RUNNING' is not one of",
            "job_1_0001-1000-hadoop-n%2-5000-3-1-SUCCEEDED-root.default-2000.jhist": "field jobName: a '%' not followed",
            "job_1_0001-1000-hadoop-n%FF-5000-3-1-SUCCEEDED-root.default-2000.jhist": "field jobName: percent-escapes that are not UTF-8",
            "job_1_0001-1000--n-5000-3-1-SUCCEEDED-root.default-2000.jhist": "field user or queueName is empty",
            "job_1_0001-6000-hadoop-n-5000-3-1-SUCCEEDED-root.default-2000.jhist": "finishTime is before submitTime",
        }
        for name, reason in bad.items():
            with self.subTest(name):
                row, why = parse(name)
                self.assertIsNone(row)
                self.assertTrue(why.startswith(reason), why)

    def test_job_index_from_collection_errors(self):
        failed = "job_1795667600839_0006-1795668520000-hadoop-scholarchain%2Dexports-1795668580000-2-0-FAILED-root.default-1795668525000.jhist.gz"
        killed = "job_1795667600839_0007-1795668590000-hadoop-scholarchain%2Dextra-1795668600000-0-0-KILLED-root.default-1795668595000.jhist"
        malformed = "job_1795667600839_0008-hadoop-broken.jhist.gz"
        errors = ["job history " + n + self.NO_EVENT for n in self.A07_NAMES]
        errors += ["decompression of job history " + failed + " failed (corrupt or truncated); skipped",
                   "s3 get-object of job history " + killed + " failed",
                   "parse of job history " + malformed + " failed; skipped",
                   "job history " + self.A07_NAMES[0] + " is 99 bytes, above the bound of 10; skipped",  # named twice
                   "more than 50 job history files; 3 more were skipped",  # names no file
                   "job history job_1795667600839_0001-1-hadoop-dup-2-0-0-SUCCEEDED-root.default-1.jhist" + self.NO_EVENT]
        fx = self.index_fixture("a-pipeline-baseline", "selftest-a-index", "pipeline-baseline", errors)
        before = tree_hashes(fx.raw)
        out = derive.derive(fx.raw)
        self.assertEqual(tree_hashes(fx.raw), before, "raw files must not change")
        s = load_json(os.path.join(out, "summary.json"))
        rows = read_csv(os.path.join(out, "mapreduce_job_index.csv"))
        self.assertEqual(list(rows[0].keys()), [
            "jobId", "jobName", "user", "queue", "status", "submitTimeUtc", "submitTimeMs", "startTimeUtc", "startTimeMs",
            "finishTimeUtc", "finishTimeMs", "durationMsSubmitToFinish", "durationMsStartToFinish", "finishedMaps",
            "finishedReduces", "source", "fileName"])
        self.assertEqual([(r["jobId"], r["jobName"], r["status"], r["finishedMaps"], r["finishedReduces"]) for r in rows], [
            ("job_1795667600839_0001", "scholarchain-normalize", "SUCCEEDED", "44", "6"),
            ("job_1795667600839_0002", "scholarchain-identifiers", "SUCCEEDED", "12", "3"),
            ("job_1795667600839_0003", "scholarchain-blocking", "SUCCEEDED", "6", "6"),
            ("job_1795667600839_0004", "scholarchain-candidates", "SUCCEEDED", "29", "6"),
            ("job_1795667600839_0005", "scholarchain-teams", "SUCCEEDED", "6", "6"),
            ("job_1795667600839_0006", "scholarchain-exports", "FAILED", "2", "0"),
            ("job_1795667600839_0007", "scholarchain-extra", "KILLED", "0", "0")])
        r0 = rows[0]
        self.assertEqual((r0["user"], r0["queue"], r0["submitTimeUtc"], r0["submitTimeMs"], r0["startTimeUtc"],
                          r0["startTimeMs"], r0["finishTimeUtc"], r0["finishTimeMs"], r0["durationMsSubmitToFinish"],
                          r0["durationMsStartToFinish"], r0["source"], r0["fileName"]),
                         ("hadoop", "root.default", "2026-11-26T04:35:17.200Z", "1795667717200", "2026-11-26T04:35:26.604Z",
                          "1795667726604", "2026-11-26T04:43:42.696Z", "1795668222696", "505496", "496092",
                          "jhist-file-name-index", self.A07_NAMES[0]))
        self.assertEqual(rows[6]["finishTimeUtc"], "2026-11-26T04:50:00Z")
        # Totals by hand. Maps 44+12+6+29+6+2+0 = 99, reduces 6+3+6+6+6+0+0 = 27. Submit to finish: 505496 + 51395 +
        # 52826 + 124365 + 38417 (= 772499, A's five) + 60000 + 10000 = 842499. Start to finish: 496092 + 45687 + 47069 +
        # 118675 + 32750 (= 740273) + 55000 + 5000 = 800273.
        ji = s["mapreduceJobIndex"]
        self.assertEqual((ji["source"], ji["namesRecorded"], ji["jobs"], ji["failedJobs"], ji["statusCounts"]),
                         ("jhist-file-name-index", 9, 7, 2, {"FAILED": 1, "KILLED": 1, "SUCCEEDED": 5}))
        self.assertEqual((ji["finishedMaps"], ji["finishedReduces"], ji["durationMsSubmitToFinishSum"],
                          ji["durationMsStartToFinishSum"]), (99, 27, 842499, 800273))
        self.assertEqual((ji["firstSubmitUtc"], ji["lastFinishUtc"]), ("2026-11-26T04:35:17.200Z", "2026-11-26T04:50:00Z"))
        # The malformed name and the second name of job 0001 are reported, never guessed or counted twice.
        self.assertEqual(ji["parseSkippedCount"], 2)
        self.assertEqual([(p["fileName"], p["reason"]) for p in ji["parseSkipped"]], [
            (malformed, "3 '-'-separated fields, the job index format has 10"),
            ("job_1795667600839_0001-1-hadoop-dup-2-0-0-SUCCEEDED-root.default-1.jhist",
             f"jobId job_1795667600839_0001 already indexed from {self.A07_NAMES[0]}; not counted twice")])
        self.assertEqual(ji["parseSkipped"][0]["collectionError"], "parse of job history " + malformed + " failed; skipped")
        self.assertNotIn("unavailable", ji)
        # Shuffle and counter totals are null with the reason, never 0 (task 2).
        self.assertIsNone(ji["shuffleBytes"])
        self.assertIsNone(ji["jobCounterTotals"])
        self.assertIn("not in the job-history file name", ji["shuffleBytesAndCountersReason"])
        sh = s["shuffle"]
        self.assertIsNone(sh["mapreduceShuffleBytes"])
        self.assertIsNone(sh["sparkShuffleBytes"])
        self.assertEqual(sh["partitionCounts"], {"shufflePartitions": 8, "graphPartitions": 8, "outputPartitions": 2})
        # The event-based source is unchanged: header-only table, no totals; collection errors are the runner's 11.
        self.assertEqual(read_csv(os.path.join(out, "mapreduce_jobs.csv")), [])
        self.assertIsNone(s["jobCounters"]["mapreduceTotals"])
        self.assertEqual(s["collectionErrors"]["count"], 11)
        self.assertEqual(len(read_csv(os.path.join(out, "collection_errors.csv"))), 11)
        self.assertEqual(s["emr"]["notCollected"][0],
                         "MapReduce shuffle bytes, launched/failed/killed task counts and JobCounter/TaskCounter totals "
                         "(finished map and reduce counts are recovered from the job-history file names: mapreduceJobIndex)")
        # Capacity (A): bounds 1-3, measured maximum 3, so the minimum differs from the maximum.
        cap = s["emr"]["capacityUsed"]
        self.assertEqual((cap["managedScalingMinimum"], cap["managedScalingMaximum"], cap["unitType"],
                          cap["measuredMaxConcurrentCoreTask"], cap["minimumDiffersFromMeasuredMaximum"]),
                         (1, 3, "Instances", 3, True))
        with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
            md = f.read()
        self.assertIn("**EMR CAPACITY USED: managed scaling Instances minimum 1, maximum 3; measured maximum concurrent "
                      "CORE/TASK instances 3 (instance timeline, emr-instances.json). The configured minimum (1) differs "
                      "from the measured maximum (3): the cluster scaled above its minimum, so this run did not run at "
                      "minimum EMR capacity. See emr.capacityUsed.**", md)
        self.assertLess(md.index("EMR CAPACITY USED"), md.index("| Field | Value |"))
        self.assertIn("## Shuffle\n\n"
                      "- MapReduce shuffle bytes were not collected: the job-history events were unreadable by the "
                      "runner's reader.\n"
                      "- Spark shuffle metrics were not collected: no source outlives the transient cluster.\n"
                      "- Partition counts are what is recorded: shufflePartitions 8, graphPartitions 8, outputPartitions 2 "
                      "(spark-run-report.json partitioning).\n", md)
        self.assertIn("7 jobs (FAILED 1, KILLED 1, SUCCEEDED 5), 99 finished maps, 27 finished reduces, durations summed "
                      "842499 ms submit to finish and 800273 ms start to finish.", md)
        self.assertIn("## mapreduceJobIndex", md)
        self.assertIn("| shuffleBytes |  |", md)
        self.assertIn("| mapreduceShuffleBytes |  |", md)
        manifest = load_json(os.path.join(out, "derived-manifest.json"))
        self.assertEqual(manifest["generator"]["version"], "scholarchain-experiment-derive-v13")
        self.assertIn("mapreduce_job_index.csv", {o["path"] for o in manifest["outputs"]})
        first = tree_hashes(out)
        derive.derive(fx.raw)
        self.assertEqual(tree_hashes(out), first)

    def test_job_index_absent_or_unparseable(self):
        # No job-history name recorded, every name malformed, and no collectionErrors field: the index is omitted with
        # the reason and every total is null, never 0. B gets the shuffle statement but no capacity line.
        cases = [
            ("selftest-b-noname", [], "no job-history file name is recorded in run-record.json collectionErrors"),
            ("selftest-b-allbad", ["s3 get-object of job history job_3.jhist failed",
                                   "job history job_4-x.jhist.gz" + self.NO_EVENT],
             "every job-history file name recorded in run-record.json collectionErrors failed to parse"),
            ("selftest-b-nofield", None, "run-record.json has no collectionErrors field"),
        ]
        for run_id, errors, why in cases:
            with self.subTest(run_id):
                fx = self.index_fixture("b-pipeline-burst", run_id, "pipeline-burst", errors, spark=False)
                out = derive.derive(fx.raw)
                s = load_json(os.path.join(out, "summary.json"))
                ji = s["mapreduceJobIndex"]
                self.assertFalse(os.path.exists(os.path.join(out, "mapreduce_job_index.csv")))
                omitted = {o["file"]: o["reason"] for o in s["omittedOutputs"]}
                self.assertTrue(omitted["mapreduce_job_index.csv"].startswith(why), omitted["mapreduce_job_index.csv"])
                self.assertEqual(ji["unavailable"], omitted["mapreduce_job_index.csv"])
                for k in ("jobs", "statusCounts", "failedJobs", "finishedMaps", "finishedReduces",
                          "durationMsSubmitToFinishSum", "durationMsStartToFinishSum", "firstSubmitUtc", "lastFinishUtc",
                          "shuffleBytes", "jobCounterTotals"):
                    self.assertIsNone(ji[k], k)
                self.assertEqual(ji["parseSkippedCount"], 2 if errors else 0)
                self.assertNotIn("capacityUsed", s["emr"])
                self.assertEqual(s["emr"]["notCollected"][0], "MapReduce task counts and shuffle bytes")
                sh = s["shuffle"]
                self.assertIsNone(sh["partitionCounts"])
                self.assertEqual(sh["partitions"], "Partition counts are not available: spark-run-report.json not collected.")
                with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
                    md = f.read()
                self.assertNotIn("EMR CAPACITY USED", md)
                self.assertNotIn("## MapReduce job index totals", md)
                self.assertIn("- Spark shuffle metrics were not collected: no source outlives the transient cluster.", md)
                self.assertIn("- MapReduce shuffle bytes were not collected: "
                              + ("the job-history events were unreadable by the runner's reader." if errors
                                 else "no MapReduce job-history events are in the raw results."), md)
                if errors:
                    self.assertEqual([p["fileName"] for p in ji["parseSkipped"]], ["job_3.jhist", "job_4-x.jhist.gz"])

    def test_capacity_at_minimum_and_unknown(self):
        # Measured maximum equal to the minimum; then the managed-scaling read failed (a placeholder): unknown, not 0.
        fx = self.index_fixture("a-pipeline-baseline", "selftest-a-cap-min", "pipeline-baseline",
                                ["job history " + self.A07_NAMES[1] + self.NO_EVENT], peak_instances=1)
        s = load_json(os.path.join(derive.derive(fx.raw), "summary.json"))
        cap = s["emr"]["capacityUsed"]
        self.assertEqual((cap["measuredMaxConcurrentCoreTask"], cap["minimumDiffersFromMeasuredMaximum"]), (1, False))
        self.assertTrue(cap["statement"].endswith("The measured maximum equals the configured minimum (1): the core/task "
                                                  "capacity stayed at the minimum."), cap["statement"])
        self.assertEqual((s["mapreduceJobIndex"]["jobs"], s["mapreduceJobIndex"]["finishedMaps"]), (1, 12))
        fx = self.index_fixture("a-pipeline-baseline", "selftest-a-cap-unknown", "pipeline-baseline", [],
                                limits={"error": "emr get-managed-scaling-policy failed"})
        s = load_json(os.path.join(derive.derive(fx.raw), "summary.json"))
        cap = s["emr"]["capacityUsed"]
        self.assertEqual((cap["managedScalingMinimum"], cap["managedScalingMaximum"], cap["measuredMaxConcurrentCoreTask"],
                          cap["minimumDiffersFromMeasuredMaximum"]), (None, None, 3, None))
        self.assertEqual(cap["managedScalingUnavailable"], "emr-managed-scaling.json holds a collection error")
        self.assertIn("managed scaling bounds unknown (emr-managed-scaling.json holds a collection error)", cap["statement"])
        self.assertTrue(cap["statement"].endswith("Whether the run stayed at the minimum is unknown (an input is missing)."))

    # ----------------------------------------------------------------------------------------
    # v13 (work order 118): review-report-35 minor findings 1-5.
    def test_v13_capacity_below_minimum_and_policy_without_limits(self):
        # Finding 1: a peak below the minimum (0 against 1) is not "scaled above its minimum".
        fx = self.index_fixture("a-pipeline-baseline", "selftest-a-cap-below", "pipeline-baseline", [], peak_instances=0)
        s = load_json(os.path.join(derive.derive(fx.raw), "summary.json"))
        cap = s["emr"]["capacityUsed"]
        self.assertEqual((cap["measuredMaxConcurrentCoreTask"], cap["minimumDiffersFromMeasuredMaximum"],
                          cap["measuredMaximumAboveMinimum"]), (0, True, False))
        self.assertIn("The measured maximum (0) is below the configured minimum (1)", cap["statement"])
        self.assertNotIn("scaled above", cap["statement"])
        # The existing above-minimum case keeps its wording and now says so in a field.
        fx = self.index_fixture("a-pipeline-baseline", "selftest-a-cap-above", "pipeline-baseline", [])
        cap = load_json(os.path.join(derive.derive(fx.raw), "summary.json"))["emr"]["capacityUsed"]
        self.assertIs(cap["measuredMaximumAboveMinimum"], True)
        self.assertIn("scaled above its minimum", cap["statement"])
        # Finding 2: a readable managed-scaling file without ManagedScalingPolicy is not a collection error.
        fx = self.index_fixture("a-pipeline-baseline", "selftest-a-cap-nopolicy", "pipeline-baseline", [], limits={})
        s = load_json(os.path.join(derive.derive(fx.raw), "summary.json"))
        cap = s["emr"]["capacityUsed"]
        self.assertTrue(cap["managedScalingUnavailable"].startswith(
            "emr-managed-scaling.json is readable but has no ManagedScalingPolicy.ComputeLimits"), cap)
        self.assertNotIn("collection error", cap["statement"])
        self.assertEqual(s["collectionErrors"]["count"], 0)

    def test_v13_shuffle_statements_and_job_index_checks(self):
        # Finding 3: events kept (a completed job) without REDUCE_SHUFFLE_BYTES.
        sub = "org.apache.hadoop.mapreduce.jobhistory."
        ev = [{"type": "JOB_SUBMITTED", "event": {sub + "JobSubmitted": {"jobid": "job_k", "jobName": "k",
                                                                       "submitTime": (T0 + 300) * 1000}}},
              {"type": "JOB_FINISHED", "event": {sub + "JobFinished": {"jobid": "job_k", "finishTime": (T0 + 400) * 1000,
                                                                     "finishedMaps": 1, "finishedReduces": 1,
                                                                     "totalCounters": {"groups": [{"counts": [
                                                                         {"name": "MAP_INPUT_RECORDS", "value": 5}]}]}}}}]
        fx = self.index_fixture("b-pipeline-burst", "selftest-b-kept", "pipeline-burst", [],
                                events="".join(json.dumps(e) + "\n" for e in ev))
        s = load_json(os.path.join(derive.derive(fx.raw), "summary.json"))
        self.assertEqual(s["jobCounters"]["mapreduce"], "available")
        self.assertEqual(s["shuffle"]["mapreduce"], "MapReduce shuffle bytes were not collected: the job-history events "
                         "were kept, but no completed job carries a REDUCE_SHUFFLE_BYTES counter (see mapreduce_jobs.csv).")
        # Finding 4: the "files were not read" branch, and a finish time after submit but before start.
        fx = self.index_fixture("b-pipeline-burst", "selftest-b-notread", "pipeline-burst",
                                ["s3 get-object of job history job_1_0009-1-hadoop-x-2-0-0-SUCCEEDED-root.default-1.jhist failed"])
        s = load_json(os.path.join(derive.derive(fx.raw), "summary.json"))
        self.assertEqual(s["shuffle"]["mapreduce"], "MapReduce shuffle bytes were not collected: the job-history files "
                         "were not read (see Collection errors).")
        row, why = derive.parse_job_index_name("job_1_0001-1000-hadoop-n-5000-3-1-SUCCEEDED-root.default-6000.jhist")
        self.assertIsNone(row)
        self.assertTrue(why.startswith("finishTime is before submitTime or jobStartTime"), why)
        # Finding 5: the index totals carry their coverage (names recorded against files read and kept).
        fx = self.index_fixture("a-pipeline-baseline", "selftest-a-coverage", "pipeline-baseline",
                                ["job history " + n + self.NO_EVENT for n in self.A07_NAMES])
        out = derive.derive(fx.raw)
        cov = load_json(os.path.join(out, "summary.json"))["mapreduceJobIndex"]["coverage"]
        self.assertEqual((cov["namesRecorded"], cov["jobsIndexed"], cov["filesAttempted"], cov["filesKept"]), (5, 5, 5, 0))
        self.assertIn("not the run", cov["note"])
        self.assertIn("5 job(s) indexed from 5 recorded name(s), against 5 job-history file(s) read and 0 kept", cov["note"])
        with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
            self.assertIn("Coverage: the index totals cover only the jobs named in job-history collection errors", f.read())

    def test_v13_synthesis_bound_per_experiment(self):
        m0 = (T0 // 60) * 60 + 60

        def run(exp_id, run_id, inv):
            fx = Fixture(self.base, exp_id, run_id, "query-load", record_extra={"collectionErrors": []})
            fx.write("requests.csv", "level,client,seq,start_epoch_ms,end_epoch_ms,latency_ms,http_status,curl_exit,"
                     f"query_id_or_error\n1,1,1,{m0 * 1000},{m0 * 1000 + 6000},6000,200,0,q\n")
            fx.write("levels.json", [{"level": 1, "start": iso(m0), "end": iso(m0 + 6)}])
            fx.write("request-body.json", {"question": "synthetic", "mode": "SYNC"})
            fx.write("cloudwatch.json", cw_doc([("bedrock synthesis Invocations", "AWS/Bedrock", "Invocations", "Sum", inv)], 60))
            fx.seal()
            out = derive.derive(fx.raw)
            with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
                return load_json(os.path.join(out, "summary.json"))["queryLoad"]["bedrockSynthesis"], f.read()
        # d-query-scaling r1's shape: at most 10 per minute, within its own bound of 10 (no misleading first line).
        bd, md = run("d-query-scaling", "selftest-dqs-10", [(m0, 10.0), (m0 + 60, 9.0)])
        self.assertEqual((bd["firstAttemptBoundPerMinute"], bd["maxInvocationsPerMinute"], bd["minutesAboveFirstAttemptBound"]),
                         (10, 10, 0))
        self.assertNotIn("ABOVE THE DESIGN BOUND", md)
        bd, md = run("d-query-load", "selftest-dql-10", [(m0, 10.0)])
        self.assertEqual((bd["firstAttemptBoundPerMinute"], bd["minutesAboveFirstAttemptBound"]), (8, 1))
        self.assertIn("the d-query-load design allows 8 first attempts per minute", md)
        # An experiment without a registered bound: compared with nothing, null with the reason, never 0.
        bd, md = run("d-query-other", "selftest-dqo", [(m0, 30.0)])
        self.assertEqual((bd["firstAttemptBoundPerMinute"], bd["maxInvocationsPerMinute"], bd["minutesAboveFirstAttemptBound"],
                          bd["minutesAboveFirstAttemptBoundUtc"]), (None, 30, None, None))
        self.assertIn("no design bound is registered for d-query-other", bd["firstAttemptBoundNote"])
        self.assertNotIn("ABOVE THE DESIGN BOUND", md)

    # ----------------------------------------------------------------------------------------
    # v13 kind query-set (e0-fused-retrieval): scoring against hand-made labels, values computed by hand.
    R1, R2, R3, P1 = ("sc-researcher:r1-v1:" + "1" * 64, "sc-researcher:r2-v1:" + "2" * 64,
                      "sc-researcher:r3-v1:" + "3" * 64, "sc-researcher:p1-v1:" + "4" * 64)

    def qs_labels(self, qsha):
        def ev(n):
            return "ev-" + f"{n:064x}"
        self.EV = ev
        g_rank = {"measured": True, "reason": None, "focusTypes": ["METRIC_RECORD"],
                  "relevant": {ev(1): 1, ev(2): 1, ev(3): 1},
                  "topN": {"metric": "DISTINCT_COAUTHOR_COUNT", "window": "2015-2026", "n": 3,
                           "researcherIds": [self.R1, self.R2, self.R3], "values": ["12", "9", "9"],
                           "evidenceIds": [ev(1), ev(2), ev(3)]}, "path": None}
        nog = {"measured": False, "reason": "x", "focusTypes": [], "relevant": {}, "topN": None, "path": None}
        nos = {"measured": False, "reason": "x", "primaryResearcherIds": [], "secondaryResearcherIds": [], "names": []}
        return {"schemaVersion": "scholarchain-query-set-labels-v1", "labelSetVersion": "e0-labels-v1",
                "questionsSha256": qsha, "questions": [
                    {"questionId": "q01", "category": "coauthor-breadth", "specCategory": "coauthor breadth",
                     "question": "Who are the top 3?",
                     "intended": {"operations": ["RESEARCHER_RANKING"], "rankingMetric": "DISTINCT_COAUTHOR_COUNT",
                                  "window": "2015-2026", "abstain": False, "identity": []},
                     "graph": g_rank, "semantic": nos,
                     "answer": {"expectedIds": [self.R1, self.R2], "expectedNumbers": ["12"],
                                "allowedIds": [self.R1, self.R2, self.R3]}},
                    {"questionId": "q02", "category": "topics", "specCategory": "topics", "question": "Who works on graph mining?",
                     "intended": {"operations": ["SEMANTIC_EXPLANATION", "TOPIC_FILTER"], "rankingMetric": None,
                                  "window": "1936-2026", "abstain": False,
                                  "identity": [{"researcherId": self.P1, "status": "RESOLVED"}]},
                     "graph": nog, "semantic": {"measured": True, "reason": None, "primaryResearcherIds": [self.P1],
                                                "secondaryResearcherIds": [self.R3], "names": ["Graph Mining"]},
                     "answer": {"expectedIds": [], "expectedNumbers": [], "allowedIds": []}},
                    {"questionId": "q03", "category": "evidence-identity", "specCategory": "evidence",
                     "question": "Who are the coauthors of Zorvath Quillenbeck?",
                     "intended": {"operations": ["DIRECT_COAUTHORS"], "rankingMetric": None, "window": "1936-2026",
                                  "abstain": True, "identity": [{"query": "Zorvath Quillenbeck", "status": "NOT_FOUND"}]},
                     "graph": nog, "semantic": nos, "answer": {"expectedIds": [], "expectedNumbers": [], "allowedIds": []}},
                    {"questionId": "q04", "category": "shortest-path", "specCategory": "shortest paths", "question": "Path?",
                     "intended": {"operations": ["SHORTEST_PATH"], "rankingMetric": None, "window": "2015-2026",
                                  "abstain": False, "identity": []},
                     "graph": {"measured": True, "reason": None, "focusTypes": ["COAUTHOR_EDGE"],
                               "relevant": {ev(20): 2, ev(21): 2},
                               "topN": None, "path": {"source": self.R1, "target": self.R3, "window": "2015-2026",
                                                      "distance": 2, "dagEdgeIds": ["e-a", "e-b"], "maxDepth": 6}},
                     "semantic": nos, "answer": {"expectedIds": [], "expectedNumbers": ["2"], "allowedIds": []}},
                ]}

    def qs_fixture(self, run_id, explain=True, qsha=None, write_questions=True, mutate=None, runner=None, relabel=None,
                   requests_text=None, responses=True):
        questions = {"schemaVersion": "scholarchain-question-set-v1", "questions": [
            {"questionId": "q01", "question": "Who are the top 3?"},
            {"questionId": "q02", "question": "Who works on graph mining?"},
            {"questionId": "q03", "question": "Who are the coauthors of Zorvath Quillenbeck?"},
            {"questionId": "q04", "question": "Path?"}]}
        qtext = json.dumps(questions, indent=2, sort_keys=True) + "\n"
        real = hashlib.sha256(qtext.encode()).hexdigest()
        exp = os.path.join(self.base, "experiments", "e0-fused-retrieval")
        os.makedirs(exp, exist_ok=True)
        if write_questions:
            with open(os.path.join(exp, "questions.json"), "w", encoding="utf-8") as f:
                f.write(qtext)
        with open(os.path.join(exp, "labels.json"), "w", encoding="utf-8") as f:
            labels = self.qs_labels(real)
            if relabel is not None:
                relabel(labels)
            json.dump(labels, f)
        fx = Fixture(self.base, "e0-fused-retrieval", run_id, "query-set",
                     run_ids={"experimentRunId": run_id, **({"querySet": runner} if runner else {})},
                     record_extra={"collectionErrors": [], "manifest": {"content": {"parameters": {
                         "questionsSha256": qsha or real}}}})
        ev = self.EV
        rank_fact = lambda r, rank: json.dumps({"fact": "metric-record-v2", "researcherId": r,
                                                 "window": {"startYear": 2015, "endYear": 2026},
                                                 "ranks": [{"metric": "DISTINCT_COAUTHOR_COUNT", "rank": rank,
                                                            "rankingIncompleteValues": 0}]})
        resp = [
            {"questionId": "q01", "httpStatus": 200, "body": {"queryId": "qry-1", "answer": {
                "abstained": False, "summary": f"{self.R1} has 12 distinct coauthors.",
                "claims": [{"text": "c1", "verificationStatus": "VERIFIED"},
                           {"text": "c2", "verificationStatus": "UNSUPPORTED"}]}}},
            {"questionId": "q02", "httpStatus": 200, "body": {"answer": {"abstained": False, "summary": "s",
                                                                         "claims": [{"text": "c", "verificationStatus": "VERIFIED"}]}}},
            {"questionId": "q03", "httpStatus": 200, "body": json.dumps({"answer": {"abstained": True, "summary": "no",
                                                                                    "claims": []}})},
            {"questionId": "q04", "httpStatus": 200, "body": {"answer": {"abstained": False, "summary": "2 hops",
                                                                         "claims": [{"text": "c", "verificationStatus": "VERIFIED"}]}}},
        ]
        win = {"startYear": 2015, "endYear": 2026}
        expl = [
            {"questionId": "q01", "httpStatus": 200, "body": {
                "operations": ["RESEARCHER_RANKING"], "plan": {"rankingMetric": "DISTINCT_COAUTHOR_COUNT", "window": win},
                "identityOutcomes": [],
                "evidence": {"graphEvidenceIds": [ev(9), ev(1), ev(5), ev(2)], "semanticEvidenceIds": [],
                             "omittedEvidenceIds": [ev(3)]},
                "scoreComponents": [{"evidenceId": ev(9), "evidenceType": "IDENTITY_RESOLUTION", "section": "graph"},
                                    {"evidenceId": ev(1), "evidenceType": "METRIC_RECORD", "section": "graph"},
                                    {"evidenceId": ev(5), "evidenceType": "METRIC_RECORD", "section": "graph"},
                                    {"evidenceId": ev(2), "evidenceType": "METRIC_RECORD", "section": "graph"}]}},
            {"questionId": "q02", "httpStatus": 200, "body": {
                "operations": ["TOPIC_FILTER", "SEMANTIC_EXPLANATION"], "plan": {"rankingMetric": None,
                                                                                 "window": {"startYear": 1936, "endYear": 2026}},
                "identityOutcomes": [{"query": "x", "status": "RESOLVED", "researcherId": self.P1}],
                "evidence": {"graphEvidenceIds": [], "semanticEvidenceIds": [ev(11), ev(12), ev(13)], "omittedEvidenceIds": []},
                "scoreComponents": [{"evidenceId": ev(11), "evidenceType": "TOPIC_INSTITUTION_SUMMARY", "section": "semantic", "score": 0.3},
                                    {"evidenceId": ev(12), "evidenceType": "RESEARCHER_PROFILE", "section": "semantic", "score": 0.1},
                                    {"evidenceId": ev(13), "evidenceType": "TEXT_CHUNK", "section": "semantic", "score": 0.2}]}},
            {"questionId": "q03", "httpStatus": 200, "body": {
                "operations": ["DIRECT_COAUTHORS"], "plan": {"rankingMetric": None, "window": {"startYear": 1936, "endYear": 2026}},
                "identityOutcomes": [{"query": "zorvath quillenbeck", "status": "NOT_FOUND", "researcherId": None}],
                "evidence": {"graphEvidenceIds": [], "semanticEvidenceIds": [], "omittedEvidenceIds": []}, "scoreComponents": []}},
            {"questionId": "q04", "httpStatus": 200, "body": {
                "operations": ["SHORTEST_PATH"], "plan": {"rankingMetric": None, "window": win}, "identityOutcomes": [],
                "evidence": {"graphEvidenceIds": [ev(30), ev(20), ev(21)], "semanticEvidenceIds": [], "omittedEvidenceIds": []},
                "scoreComponents": [{"evidenceId": ev(30), "evidenceType": "GRAPH_PATH", "section": "graph"},
                                    {"evidenceId": ev(20), "evidenceType": "COAUTHOR_EDGE", "section": "graph"},
                                    {"evidenceId": ev(21), "evidenceType": "COAUTHOR_EDGE", "section": "graph"}]}},
        ]
        evid = [
            {"questionId": "q01", "httpStatus": 200, "body": {"evidenceId": ev(1), "evidenceType": "METRIC_RECORD",
                                                              "researcherIds": [self.R1], "content": rank_fact(self.R1, 1)}},
            {"questionId": "q01", "httpStatus": 200, "body": {"evidenceId": ev(2), "evidenceType": "METRIC_RECORD",
                                                              "researcherIds": [self.R2], "content": rank_fact(self.R2, 2)}},
            {"questionId": "q02", "httpStatus": 200, "body": {"evidenceId": ev(12), "evidenceType": "RESEARCHER_PROFILE",
                                                              "researcherIds": [self.P1], "content": "profile"}},
            {"questionId": "q02", "httpStatus": 200, "body": {"evidenceId": ev(11), "evidenceType": "TOPIC_INSTITUTION_SUMMARY",
                                                              "researcherIds": [], "content": "Topic: graph mining, ..."}},
            {"questionId": "q02", "httpStatus": 404, "body": {"evidenceId": ev(13)}},
            {"questionId": "q04", "httpStatus": 200, "body": {"evidenceId": ev(30), "evidenceType": "GRAPH_PATH",
                                                              "researcherIds": [self.R1, self.R2, self.R3],
                                                              "content": json.dumps({"researcherPath": [self.R1, self.R2, self.R3],
                                                                                     "edgeIds": ["e-a", "e-b"], "hops": 2})}},
        ]
        # The runner's line shapes (work order 117): bodyKind and skipped on every line, queryId on explain and evidence.
        evid += [
            {"questionId": "q02", "httpStatus": None, "skipped": "deadline reached", "bodyKind": "none", "body": None,
             "evidenceId": ev(13)},
            {"questionId": "q04", "httpStatus": 200, "curlExit": 0, "skipped": None, "bodyKind": "omitted", "body": None,
             "evidenceId": ev(20)},
            # agent-report-134: a 200 with curl exit 28 (timeout) or 63 (oversized, bodyKind empty) is incomplete.
            {"questionId": "q01", "httpStatus": 200, "curlExit": 28, "skipped": None, "bodyKind": "json",
             "body": {"evidenceId": ev(3), "evidenceType": "METRIC_RECORD", "researcherIds": [self.R3],
                      "content": rank_fact(self.R3, 3)}, "evidenceId": ev(3)},
            {"questionId": "q01", "httpStatus": 200, "curlExit": 63, "skipped": None, "bodyKind": "empty", "body": None,
             "evidenceId": ev(5)},
        ]
        for r in resp:
            r.setdefault("bodyKind", "json")
        for r in expl + evid:
            r.setdefault("bodyKind", "json")
            r.setdefault("skipped", None)
            r.setdefault("curlExit", 0)
            r.setdefault("queryId", "qry-" + r["questionId"])
        reqs = [[1, 6000, 200, 0], [2, 8000, 200, 0], [3, 1000, 200, 0], [4, 30000, 200, 0]]
        if mutate is not None:
            mutate(resp, expl, evid, reqs)
        if responses:
            fx.write("responses.jsonl", "".join(json.dumps(r) + "\n" for r in resp))
        if explain:
            fx.write("explain.jsonl", "".join(json.dumps(r) + "\n" for r in expl))
        fx.write("evidence.jsonl", "".join(json.dumps(r) + "\n" for r in evid))
        fx.write("questions.json", qtext)
        header = ",".join(derive.REQUESTS_V2_COLUMNS + ["question_id"])
        fx.write("requests.csv", requests_text if requests_text is not None else header + "\n" + "".join(
            f"1,1,{n},{T0 * 1000},{T0 * 1000 + lat},{lat},{st},{ce},qry-q0{n},false,,q0{n}\n" for n, lat, st, ce in reqs))
        return fx.seal()

    def test_query_set_scoring(self):
        fx = self.qs_fixture("selftest-e0-1")
        before = tree_hashes(fx.raw)
        out = derive.derive(fx.raw)
        self.assertEqual(tree_hashes(fx.raw), before, "raw files must not change")
        s = load_json(os.path.join(out, "summary.json"))
        rows = {r["questionId"]: r for r in s["querySetQuestions"]}
        # q01: focus list [ev1, ev5, ev2] (the identity item is not a focus type), grades [1, 0, 1], 3 relevant.
        g = rows["q01"]["graph"]
        self.assertEqual((g["focusItems"], g["relevant"], g["relevantRetrieved"]), (3, 3, 2))
        self.assertEqual((g["p@1"], g["p@3"], g["r@3"], g["hit@1"], g["rr"]), (1, 0.6667, 0.6667, 1, 1))
        # nDCG@3 = (1 + 1/log2 4) / (1 + 1/log2 3 + 1/log2 4) = 1.5 / 2.130930 = 0.703918.
        self.assertEqual(g["ndcg@3"], 0.7039)
        self.assertEqual((g["setPrecision"], g["setRecall"], g["setRecallWithOmitted"]), (0.6667, 0.6667, 1))
        self.assertEqual((rows["q01"]["planExact"], rows["q01"]["abstentionCorrect"], rows["q01"]["identityCorrect"]),
                         (True, True, None))
        # Two ranks read of the 3 expected: order unknown (null); the ID-set overlap is 2.
        self.assertEqual((rows["q01"]["topNOverlap"], rows["q01"]["topNExactOrder"]), (2, None))
        self.assertEqual((rows["q01"]["claimSupport"], rows["q01"]["identifierPrecision"], rows["q01"]["identifierRecall"],
                          rows["q01"]["numericAccuracy"]), (0.5, 1, 0.5, 1))
        # q02: semantic list by distance [ev12 (0.1), ev13 (0.2, not read: unjudged), ev11 (0.3, names the topic)].
        sm = rows["q02"]["semantic"]
        self.assertEqual((sm["p@1"], sm["p@3"], sm["rr"], sm["unjudged"], sm["unjudgedInTop10"], sm["judged"]),
                         (1, 0.6667, 1, 1, 1, 2))
        self.assertIsNone(sm["r@3"], "semantic Recall is not measured")
        # nDCG@3 relative to the retrieved: (3 + 0 + 3/log2 4) / (3 + 3/log2 3) = 4.5 / 4.892789 = 0.919721.
        self.assertEqual(sm["ndcg@3"], 0.9197)
        self.assertIsNone(rows["q02"]["graph"])
        self.assertEqual((rows["q02"]["planOperationsExact"], rows["q02"]["planMetricMatch"], rows["q02"]["planWindowMatch"],
                          rows["q02"]["identityCorrect"]), (True, True, True, True))
        # q03: abstention control (body given as a JSON string), NOT_FOUND matched by query, case-insensitively.
        self.assertEqual((rows["q03"]["abstained"], rows["q03"]["abstentionCorrect"], rows["q03"]["identityCorrect"],
                          rows["q03"]["numericAccuracy"], rows["q03"]["claimSupport"]), (True, True, True, None, None))
        # q04: the read path fact has the BFS distance and only shortest-path edges.
        self.assertIs(rows["q04"]["pathCorrect"], True)
        self.assertEqual(rows["q04"]["graph"]["setRecall"], 1)
        ov = s["querySet"]["overall"]
        self.assertEqual(ov["abstentionCorrect"]["mean"], 1)
        self.assertEqual(ov["abstentionCorrect"]["n"], 4)
        self.assertEqual(ov["graphSetRecall"]["n"], 2)
        self.assertEqual(ov["graphSetRecall"]["mean"], round((2 / 3 + 1) / 2, 4))
        self.assertLessEqual(ov["graphSetRecall"]["ci95Lower"], ov["graphSetRecall"]["mean"])
        self.assertGreaterEqual(ov["graphSetRecall"]["ci95Upper"], ov["graphSetRecall"]["mean"])
        self.assertEqual((ov["semanticNdcg@10"]["mean"], ov["semanticNdcg@10"]["n"]), (0.9197, 1))
        self.assertEqual((ov["semanticNdcg@10"]["ci95Lower"], ov["semanticNdcg@10"]["ci95Upper"]), (0.9197, 0.9197))
        self.assertEqual(s["querySet"]["evidenceRecorded"], 5, "a non-200 evidence read is not judged evidence")
        # A 404, a skipped read (httpStatus null), an omitted body, and 200s with curl exit 28 or 63 are excluded, never
        # counted as 0. Had the exit-28 read of ev3 been judged, the top-3 order would be complete (and True).
        self.assertEqual(s["querySet"]["evidenceLinesNotJudged"], 5)
        self.assertIsNone(rows["q01"]["topNExactOrder"])
        self.assertEqual(s["querySet"]["queryLatencyMs"], {"p50": 6000, "p95": 30000, "max": 30000, "requests200": 4})
        cp = s["querySet"]["completeness"]
        self.assertEqual((cp["questionsSent"], cp["queryComplete"], cp["explainComplete"]), (4, 4, 4))
        self.assertEqual(s["querySetInputs"]["rawQuestionsCopy"], "the raw questions.json equals labels.questionsSha256")
        self.assertEqual(s["querySetInputs"]["questionsBinding"],
                         "labels.questionsSha256 equals the run's manifest parameter questionsSha256")
        man = load_json(os.path.join(out, "derived-manifest.json"))
        self.assertEqual(man["labels"]["path"], "experiments/e0-fused-retrieval/labels.json")
        self.assertEqual(man["generator"]["version"], "scholarchain-experiment-derive-v13")
        cats = read_csv(os.path.join(out, "metrics_by_category.csv"))
        self.assertIn({"category": "topics", "metric": "semanticP@5", "questions": "1", "defined": "1", "mean": "0.4"}, cats)
        atk = read_csv(os.path.join(out, "retrieval_at_k.csv"))
        self.assertEqual(len(atk), 4 * 3)  # q01 graph, q02 semantic, q04 graph, each at K = 1, 3, 5, 10
        with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
            md = f.read()
        self.assertIn("**QUERY SET: 4 labelled question(s), 4 response(s) and 4 explain record(s) recorded", md)
        self.assertIn("## Query set: overall", md)
        self.assertNotIn("INCOMPLETE:", md)
        first = tree_hashes(out)
        derive.derive(fx.raw)
        self.assertEqual(tree_hashes(out), first, "byte-identical re-derivation (seeded bootstrap)")

    def test_query_set_review40_scoring_rules(self):
        # review-report-40: F1 ceiling and conformance, F2 graph-run mismatch, F6 hallucinated ID with no allowed ID,
        # F7 semantic 0 versus empty, probes outside the means, and the not-sent banner.
        run = "run-" + "c" * 64

        def relabel(lab):
            lab["graphRunId"], lab["metricVersion"] = run, "graph-metrics-v1"
            q = {x["questionId"]: x for x in lab["questions"]}
            q["q01"]["graph"].update({"expectedServed": [self.EV(1), self.EV(2), self.EV(5), self.EV(7)],
                                      "precisionCeiling": 0.5, "recallCeiling": 0.6667})
            q["q03"]["probe"] = "id-form"
            q["q03"]["knownDefect"] = {"decision": "decision-21", "predictedAbstain": True}
            q["q04"]["semantic"] = {"measured": True, "reason": None, "primaryResearcherIds": [self.R1],
                                    "secondaryResearcherIds": [], "names": []}

        def mutate(resp, expl, evid, reqs):
            for e in expl:
                e["body"]["graphRunId"] = run
                e["body"]["metricVersions"] = ["graph-metrics-v1"]
            expl[3]["body"]["graphRunId"] = "run-" + "d" * 64  # q04: another deployment's graph
            resp[2]["body"] = {"answer": {"abstained": True, "summary": "no answer for orcid:0000-0001-5004-8991",
                                          "claims": []}}
            for e in evid:
                if e["questionId"] == "q02" and isinstance(e.get("body"), dict):
                    e["body"].update({"researcherIds": [], "content": "unrelated"})
        fx = self.qs_fixture("selftest-e0-r40", relabel=relabel, mutate=mutate,
                             runner={"questionsSent": 3, "deadlineReached": True, "notSentQuestionIds": ["q04"]})
        out = derive.derive(fx.raw)
        s = load_json(os.path.join(out, "summary.json"))
        rows = {r["questionId"]: r for r in s["querySetQuestions"]}
        g = rows["q01"]["graph"]
        # Served focus [ev1, ev5, ev2]; expected-served {ev1, ev2, ev5, ev7}: conformance 3/4, nothing unexpected.
        self.assertEqual((g["setPrecision"], g["precisionCeiling"], g["setPrecisionRelative"], g["servedConformance"],
                          g["unexpectedServed"]), (0.6667, 0.5, 1.3333, 0.75, 0))
        self.assertIs(rows["q01"]["graphRunMatch"], True)
        # F2: q04 was served from another graph run: no graph values (path included), counted, banner first.
        self.assertIs(rows["q04"]["graphRunMatch"], False)
        self.assertEqual((rows["q04"]["graph"], rows["q04"]["pathCorrect"]), (None, None))
        self.assertEqual(s["querySet"]["graphRunMismatches"], 1)
        # F7: q02's three items are all irrelevant: nDCG 0, not null; q04 retrieved nothing: null and counted.
        self.assertEqual((rows["q02"]["semantic"]["ndcg@10"], rows["q02"]["semantic"]["p@5"]), (0, 0))
        self.assertEqual((rows["q04"]["semantic"], rows["q04"]["semanticEmpty"]), (None, True))
        self.assertEqual(s["querySet"]["semanticEmptyLists"], 1)
        # F6: q03 has no allowed ID; citing one gives precision 0.
        self.assertEqual(rows["q03"]["identifierPrecision"], 0)
        # Probes: q03 is reported on its own and kept out of the means.
        self.assertEqual(s["querySet"]["aggregatedQuestions"], 3)
        self.assertEqual(s["querySet"]["overall"]["abstentionCorrect"]["n"], 3)
        self.assertEqual(s["querySet"]["overall"]["identifierPrecision"]["n"], 1)  # q01 only; q03's 0 is a probe's
        self.assertEqual(s["querySet"]["probes"], [{
            "questionId": "q03", "probe": "id-form", "category": "evidence-identity", "expectedAbstain": True,
            "abstained": True, "abstentionCorrect": True, "identityCorrect": True, "planExact": True,
            "knownDefect": "decision-21", "predictedAbstain": True, "predictionHeld": True}])
        self.assertNotIn("graphServedOrderP@10", s["querySet"]["overall"])
        self.assertNotIn("evidence-identity", {r["category"] for r in read_csv(os.path.join(out, "metrics_by_category.csv"))})
        self.assertEqual(s["querySet"]["notSent"], {"deadlineReached": True, "notSentQuestionIds": ["q04"],
                                                    "notSentCategories": ["shortest-path"]})
        with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
            md = f.read()
        self.assertIn("**GRAPH RUN MISMATCH: 1 question(s) were served from a graph run or metric version other than the "
                      f"labels' ({run}, graph-metrics-v1)", md)
        self.assertIn("**QUESTIONS NOT SENT: 1 question(s) were not asked (deadline reached: true): q04; categories "
                      "affected: shortest-path.", md)
        self.assertIn("## Query set: probes (not in any mean)", md)
        self.assertIn("| q03 | id-form | true | true | true | true | decision-21 | true | true |", md)
        self.assertLess(md.index("GRAPH RUN MISMATCH"), md.index("| Field | Value |"))

    def test_query_set_unreadable_requests_csv(self):
        # F8: requests.csv in another format: the query replies' curl exits are unknown, so completeness is null; no
        # answer value is scored (fail closed), none is 0. review-report-41 finding 1: responses.jsonl is readable, so
        # the banner names the unreadable curl exits, not a missing raw file.
        fx = self.qs_fixture("selftest-e0-noreq", requests_text="questionId,status\nq01,200\n")
        out = derive.derive(fx.raw)
        s = load_json(os.path.join(out, "summary.json"))
        rows = {r["questionId"]: r for r in s["querySetQuestions"]}
        self.assertIsNone(s["querySet"]["completeness"]["queryComplete"])
        self.assertTrue(all(rows[q]["queryComplete"] is None and rows[q]["abstained"] is None for q in rows))
        self.assertIsNone(s["querySet"]["queryLatencyMs"])
        with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
            md = f.read()
        self.assertIn("**QUERY REPLY COMPLETENESS UNKNOWN: requests.csv curl exits unreadable (4 responses recorded); "
                      "query completeness and the values that depend on complete query replies are missing, not zero.**",
                      md)
        self.assertNotIn("QUERY REPLIES UNKNOWN", md)
        self.assertNotIn("QUERY INCOMPLETE", md)
        # With responses.jsonl unreadable too, the "no readable raw file" wording is kept.
        shutil.rmtree(os.path.join(self.base, "experiments"))
        fx = self.qs_fixture("selftest-e0-noresp", requests_text="questionId,status\nq01,200\n", responses=False)
        with open(os.path.join(derive.derive(fx.raw), "summary.md"), encoding="utf-8") as f:
            md = f.read()
        self.assertIn("**QUERY REPLIES UNKNOWN: no readable raw file gives the query replies of the 4 question(s)", md)
        self.assertNotIn("QUERY REPLY COMPLETENESS UNKNOWN", md)

    def test_query_set_number_tokens(self):
        # F3: a thousands separator is part of one number; lists and other numbers are unchanged.
        self.assertEqual(derive.qs_numbers("component of 19,225 members, 3 hops, 4.67 avg, 1,2 and 1,2345; 1,234,567."),
                         ["19225", "3", "4.67", "1", "2", "1", "2345", "1234567"])
        self.assertTrue(derive.qs_number_found("19225", derive.qs_numbers("The component has 19,225 researchers.")))
        self.assertFalse(derive.qs_number_found("225", derive.qs_numbers("The component has 19,225 researchers.")))

    def test_query_set_identifier_shapes(self):
        # Both core ResearcherId shapes are identifiers (the e0 dry-score found orcid: subjects missed by v13's first
        # pattern); a truncated hash or a bare ORCID number is not.
        text = ("orcid:0000-0001-5004-8991 and sc-researcher:er-policy-v2:" + "a" * 64 + " but not 0000-0002-1825-0097, "
                "orcid:0000-0002-1825-009 or sc-researcher:er-policy-v2:" + "b" * 63 + ".")
        self.assertEqual(derive.QS_ID_RE.findall(text),
                         ["orcid:0000-0001-5004-8991", "sc-researcher:er-policy-v2:" + "a" * 64])
        self.assertEqual(derive.QS_ID_RE.findall("orcid:0000-0002-1825-009X"), ["orcid:0000-0002-1825-009X"])

    def test_query_set_incomplete_replies(self):
        # agent-report-134 / review-report-38: every explain call fails (404, a null-status skip with the new reason,
        # a 200 with curl exit 28), and one query reply is a 200 with curl exit 28 in requests.csv. The runner keeps
        # such a run SUCCEEDED; derive must flag it first and score nothing that is missing as 0.
        def mutate(resp, expl, evid, reqs):
            expl[0].update({"httpStatus": 404, "curlExit": 0})
            expl[1].update({"httpStatus": None, "curlExit": None, "bodyKind": "none", "body": None, "queryId": None,
                            "skipped": "query HTTP 200 with curl exit 28 (incomplete reply)"})
            expl[2].update({"httpStatus": 200, "curlExit": 28})
            expl[3].update({"httpStatus": 200, "curlExit": 63, "bodyKind": "empty", "body": None})
            reqs[1][3] = 28
        fx = self.qs_fixture("selftest-e0-incomplete", mutate=mutate,
                             runner={"schemaVersion": "query-set-summary-v1", "questionsSent": 4, "queryHttp200": 3,
                                     "explainHttp200": 0})
        out = derive.derive(fx.raw)
        s = load_json(os.path.join(out, "summary.json"))
        rows = {r["questionId"]: r for r in s["querySetQuestions"]}
        cp = s["querySet"]["completeness"]
        self.assertEqual((cp["questionsSent"], cp["queryComplete"], cp["explainComplete"], cp["runnerExplainHttp200"]),
                         (4, 3, 0, 0))
        for q in ("q01", "q02", "q03", "q04"):
            r = rows[q]
            self.assertIs(r["explainComplete"], False)
            for k in ("planExact", "planOperationsExact", "identityCorrect", "graph", "semantic", "topNOverlap",
                      "pathCorrect", "graphSetRecall", "semanticP@5"):
                self.assertIsNone(r[k], f"{q} {k} must be missing, not 0")
        self.assertEqual((rows["q02"]["queryHttpStatus"], rows["q02"]["queryCurlExit"], rows["q02"]["queryComplete"],
                          rows["q02"]["abstained"], rows["q02"]["claimSupport"]), (200, 28, False, None, None))
        self.assertEqual(rows["q02"]["explainSkipped"], "query HTTP 200 with curl exit 28 (incomplete reply)")
        self.assertIs(rows["q01"]["abstentionCorrect"], True)
        ov = s["querySet"]["overall"]
        for k in ("graphSetRecall", "semanticP@5", "planExact", "identityCorrect", "pathCorrect"):
            self.assertIsNone(ov[k], k)
        self.assertEqual(ov["abstentionCorrect"]["n"], 3)
        self.assertEqual(s["querySet"]["queryLatencyMs"]["requests200"], 3, "a 200 with curl exit 28 has no latency")
        qrows = read_csv(os.path.join(out, "questions.csv"))
        self.assertEqual((qrows[1]["queryCurlExit"], qrows[1]["queryComplete"], qrows[1]["graphSetRecall"]), ("28", "false", ""))
        self.assertEqual(read_csv(os.path.join(out, "retrieval_at_k.csv")), [])
        with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
            md = f.read()
        self.assertIn("**EXPLAIN INCOMPLETE: 0 of 4 question(s) got a complete explain reply (HTTP 200, curl exit 0, "
                      "JSON body; the runner's own count: 0). Retrieval lists, plan and identity values of the others are "
                      "missing, not zero;", md)
        self.assertIn("**QUERY INCOMPLETE: 3 of 4 question(s) got a complete query reply", md)
        self.assertIn("The runner still records such a run as SUCCEEDED.**", md)
        self.assertLess(md.index("EXPLAIN INCOMPLETE"), md.index("| Field | Value |"))

    def test_query_set_refusals_and_missing_explain(self):
        fx = self.qs_fixture("selftest-e0-bad", qsha="f" * 64)
        with self.assertRaises(derive.DeriveError) as cm:
            derive.derive(fx.raw)
        self.assertIn("differs from the run's", str(cm.exception))
        shutil.rmtree(os.path.join(self.base, "experiments"))
        fx = self.qs_fixture("selftest-e0-noexplain", explain=False)
        out = derive.derive(fx.raw)
        s = load_json(os.path.join(out, "summary.json"))
        rows = {r["questionId"]: r for r in s["querySetQuestions"]}
        self.assertIsNone(s["querySet"]["explainRecorded"])
        self.assertEqual(s["querySet"]["unavailable"], {"explain.jsonl": "explain.jsonl not collected"})
        self.assertEqual((rows["q01"]["planExact"], rows["q01"]["graph"], rows["q01"]["abstentionCorrect"]), (None, None, True))
        self.assertIsNone(s["querySet"]["overall"]["graphSetRecall"])
        with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
            md = f.read()
        self.assertIn("**QUERY SET RAW FILES UNAVAILABLE", md)
        self.assertIn("**EXPLAIN REPLIES UNKNOWN: no readable raw file gives the explain replies of the 4 question(s)", md)
        self.assertIsNone(s["querySet"]["completeness"]["explainComplete"])
        # A questions.json that differs from the labels' questions is refused.
        qp = os.path.join(self.base, "experiments", "e0-fused-retrieval", "questions.json")
        with open(qp, "a", encoding="utf-8") as f:
            f.write(" ")
        with self.assertRaises(derive.DeriveError):
            derive.derive(fx.raw)


if __name__ == "__main__":
    unittest.main(verbosity=2)
