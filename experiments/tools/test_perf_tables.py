#!/usr/bin/env python3
"""Self-test of experiments/tools/perf_tables.py on synthetic Phase 15-shaped raw files in a temporary directory.
Owner: experiment-engineer.

    python3 -I experiments/tools/test_perf_tables.py

Hand values. D-scaling: 100 sequential requests every 6 s from T0; DesiredTaskCount 1 -> 2 in the period at T0+300 s
(T1), RunningTaskCount 1 -> 2 at T0+360 s, so T2 = T0+420 s: before 50 requests (latency 1000+i, p50 = 25th = 1024),
transition 20 (descriptive, no interval), after 30 (latency 2000+i, p50 = 15th = 2084, block bootstrap). ALB 10
requests in the first minute at 1 task (above target 4): scale-out delay in [240, 360] s. D-load: 8 requests 100..800
ms: p50 400, [X(2), X(7)] = [200, 700], coverage 238/256. e0: 10 kept rows 1000..10000 and 2 negative rows: p50 5000
dropped, 4000 restored. F: degraded at +15 s, recovered at +45 s: 30 s, upper bound 45 s. EMR: ContainerPending at T0,
TotalNodesRequested up at T0+600 s (300 s periods): delay [300, 900] s. Bedrock 2,000,000 input and 100,000 output
tokens at 1 and 5 USD per million: USD 2.5.
"""

import csv
import datetime as dt
import io
import json
import os
import sys
import unittest

sys.dont_write_bytecode = True  # no __pycache__ in the repository: the collector refuses an untracked file
HERE = os.path.dirname(os.path.realpath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import p16common as c  # noqa: E402
import p16testkit as kit  # noqa: E402
import perf_tables as pt  # noqa: E402

T0 = 1795719600
PARAMS = {"blockLength": 5, "minSegmentForBootstrap": 30, "seed": 20261127, "usdPerMillionInputTokens": 1.0,
          "usdPerMillionOutputTokens": 5.0, "fargateUsdPerVcpuHour": 0.04048, "fargateUsdPerGbHour": 0.004445,
          "queryApiTaskVcpu": 0.5, "queryApiTaskMemoryGb": 1.0}
COLS = ["level", "client", "seq", "start_epoch_ms", "end_epoch_ms", "latency_ms", "http_status", "curl_exit",
        "query_id_or_error", "abstained", "abstention_code", "question_id"]


def iso(t):
    return dt.datetime.fromtimestamp(t, dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def cw(series):
    q, r = [], []
    for n, (label, period, pts) in enumerate(series):
        q.append({"Id": f"m{n}", "Label": label, "MetricStat": {"Period": period, "Metric": {}}})
        r.append({"Id": f"m{n}", "Label": label, "Timestamps": [iso(t) for t, _ in pts], "Values": [v for _, v in pts]})
    return json.dumps({"schemaVersion": "cloudwatch-export-v1", "queries": q, "results": r}).encode()


def reqcsv(rows):
    buf = io.StringIO()
    w = csv.writer(buf, lineterminator="\n")
    w.writerow(COLS)
    for r in rows:
        w.writerow(r)
    return buf.getvalue().encode()


def row(level, i, start_s, lat, abstained="false", status="200"):
    s = int(start_s * 1000)
    return [level, 1, i, s, s + lat, lat, status, 0, f"qry-{i}", abstained, "", f"q{i:02d}"]


def build():
    repo = kit.tmpdir()
    dreq = [row(1, i, T0 + 6 * i, (1000 + i) if 6 * i < 300 else (2000 + i)) for i in range(100)]
    minute = lambda m: T0 + 60 * m  # noqa: E731
    dcw = cw([("ecs query-api DesiredTaskCount", 60, [(minute(m), 2.0 if 5 <= m < 30 else 1.0) for m in range(35)]),
              ("ecs query-api RunningTaskCount", 60, [(minute(m), 2.0 if 6 <= m < 30 else 1.0) for m in range(35)]),
              ("alb query-api RequestCount", 60, [(minute(m), 10.0) for m in range(10)]),
              ("bedrock synthesis InputTokenCount", 60, [(minute(0), 1e6), (minute(1), 1e6)]),
              ("bedrock synthesis OutputTokenCount", 60, [(minute(0), 1e5)])])
    run_record = json.dumps({"resourceLimits": {"serviceAutoscaling": {"query-api": {"request_target": 4}}}}).encode()
    lreq = [row(1, i, T0 + i, 100 * (i + 1)) for i in range(8)]
    ereq = [row(1, i, T0 + 30 * i, 1000 * (i + 1)) for i in range(10)]
    ereq += [row(1, 10, T0 + 400, -125, "true"), row(1, 11, T0 + 430, -422, "true")]
    ereq[11][5] = "-422"
    small_cw = cw([("ecs query-api RunningTaskCount", 60, [(minute(m), 1.0) for m in range(3)])])
    obs = []
    for k, (run, pend) in enumerate(((1, 0), (0, 0), (0, 1), (1, 0))):
        obs.append({"at": iso(T0 + 15 * k), "services": {"query-worker": {"desired": 1, "running": run, "pending": pend}}})
    acw = cw([("emr ContainerPending", 300, [(T0, 4.0), (T0 + 300, 4.0)]),
              ("emr TotalNodesRequested", 300, [(T0, 1.0), (T0 + 300, 1.0), (T0 + 600, 3.0)]),
              ("emr TotalNodesRunning", 300, [(T0, 1.0), (T0 + 900, 3.0)])])
    inputs = [("dscale-requests", "d/requests.csv", reqcsv(dreq)), ("dscale-cloudwatch", "d/cw.json", dcw),
              ("dscale-run-record", "d/run-record.json", run_record),
              ("dload-requests", "l/requests.csv", reqcsv(lreq)), ("dload-cloudwatch", "l/cw.json", small_cw),
              ("e0-requests", "e/requests.csv", reqcsv(ereq)), ("e0-cloudwatch", "e/cw.json", small_cw),
              ("f-observations", "f/observations.jsonl", kit.jsonl(obs)),
              ("a-spark-run-report", "a/spark.json", json.dumps({"spark": {"totals": {"tasks": 16780}}}).encode()),
              ("a-cloudwatch", "a/cw.json", acw)]
    return kit.make_run(repo, "p16-perf-tables", "p16-perf-tables-r1", "offline-perf-tables",
                        {"inputs-verified.json": b"[]"}, inputs, PARAMS)


class Perf(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.raw = build()
        cls.out = pt.derive(cls.raw)

    def csv(self, name):
        return kit.read_csv(os.path.join(self.out, name))

    def test_dscale_split(self):
        rows = {r["segment"]: r for r in self.csv("dscale_latency.csv")}
        b, t, a = rows["segment before"], rows["segment transition"], rows["segment after"]
        self.assertEqual((b["n"], b["p50_ms"]), ("50", "1024"))
        self.assertEqual((t["n"], t["p50_low"]), ("20", ""))
        self.assertIn("descriptive", t["label"])
        self.assertEqual((a["n"], a["p50_ms"]), ("30", "2084"))
        self.assertIn("stationarity within the segment", a["label"])
        self.assertTrue(2070 <= float(a["p50_low"]) <= 2084 <= float(a["p50_high"]) <= 2099)
        self.assertIn("assumption not satisfied", rows["whole run, block bootstrap"]["label"])
        self.assertIn("i.i.d., not satisfied", rows["whole run, order statistics"]["label"])

    def test_dload_e0(self):
        lv = self.csv("dload_levels.csv")[0]
        self.assertEqual((lv["p50_ms"], lv["p50_low"], lv["p50_high"]), ("400", "200", "700"))
        self.assertAlmostEqual(float(lv["p50_coverage"]), 238 / 256, places=6)
        e = {r["variant"]: r for r in self.csv("e0_latency.csv")}
        self.assertEqual(e["dropped (as derive v13)"]["p50_ms"], "5000")
        self.assertEqual(e["restored below every kept latency"]["p50_ms"], "4000")
        self.assertIn("q11:-422", e["restored below every kept latency"]["note"])

    def test_scaling_recovery_cost(self):
        s = self.csv("scaling_delays.csv")
        desired = next(r for r in s if r["response"] == "DesiredTaskCount increase")
        self.assertEqual((desired["delay_low_s"], desired["delay_high_s"]), ("240", "360"))
        emr = next(r for r in s if r["response"] == "TotalNodesRequested increase")
        self.assertEqual((emr["delay_low_s"], emr["delay_high_s"]), ("300", "900"))
        self.assertTrue(any(r["response"] == "DesiredTaskCount decrease" for r in s))
        rec = self.csv("recovery.csv")[0]
        self.assertEqual((rec["time_to_recover_s"], rec["upper_bound_s"]), ("30", "45"))
        cost = {r["run"]: r for r in self.csv("cost_per_query.csv")}
        self.assertEqual(cost["d-query-scaling"]["bedrock_usd"], "2.5")
        self.assertEqual(cost["d-query-scaling"]["answered_requests"], "100")
        self.assertEqual(cost["e0-fused-retrieval"]["answered_requests"], "10")
        self.assertEqual(self.csv("spark_totals.csv")[0]["value"], "16780")

    def test_deterministic_and_raw_untouched(self):
        before = kit.raw_snapshot(self.raw)
        first = {f: c.sha256_file(os.path.join(self.out, f)) for f in os.listdir(self.out)}
        pt.derive(self.raw)
        self.assertEqual(first, {f: c.sha256_file(os.path.join(self.out, f)) for f in os.listdir(self.out)})
        self.assertEqual(before, kit.raw_snapshot(self.raw))


if __name__ == "__main__":
    unittest.main()
