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
ZoneHandling (perf-tables-v2, repair-05): T0 = 2026-11-26T19:00:00Z. With -06:00 CloudWatch stamps and the scale-out at
minutes 7 and 8, T1 = 19:07:00Z and T2 = 19:09:00Z: before 70 requests (p50 = 35th = 1034), transition 20, after 10;
the A-shaped EMR series yield the episode limitation line. A CloudWatch file without zones is refused, and an empty
before segment fails the derivation.
RepairSeven (perf-tables-v3, repair-07): an empty after segment fails the derivation (RunningTaskCount reaches the new
level at minute 12, so T2 = T0+780 s is after the last request at T0+594 s); the left-censoring line appears when the
first ContainerPending sample is already > 0 (both fixtures above) and not when an earlier sample is 0.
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


def local_minus6(t):
    """The Phase 15 CloudWatch export form: local wall-clock time with a -06:00 offset."""
    return dt.datetime.fromtimestamp(t, dt.timezone(dt.timedelta(hours=-6))).isoformat()


def no_zone(t):
    return dt.datetime.fromtimestamp(t, dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%S")


def cw(series, stamp=iso, window=None):
    q, r = [], []
    for n, (label, period, pts) in enumerate(series):
        q.append({"Id": f"m{n}", "Label": label, "MetricStat": {"Period": period, "Metric": {}}})
        r.append({"Id": f"m{n}", "Label": label, "Timestamps": [stamp(t) for t, _ in pts], "Values": [v for _, v in pts]})
    d = {"schemaVersion": "cloudwatch-export-v1", "queries": q, "results": r}
    if window:
        d["window"] = window
    return json.dumps(d).encode()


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


def build(stamp=iso, desired_up=5, running_up=6, req_start=T0, emr_phase15=False):
    """stamp renders every CloudWatch timestamp; desired_up and running_up are the minutes of the D-scaling scale-out;
    req_start is the first D-scaling request start (epoch s); emr_phase15 uses the A-shaped EMR series (Requested
    already 3 at the first sample, Running 1 -> 3 in the second period)."""
    repo = kit.tmpdir()
    dreq = [row(1, i, req_start + 6 * i, (1000 + i) if 6 * i < 300 else (2000 + i)) for i in range(100)]
    minute = lambda m: T0 + 60 * m  # noqa: E731
    dcw = cw([("ecs query-api DesiredTaskCount", 60,
               [(minute(m), 2.0 if desired_up <= m < 30 else 1.0) for m in range(35)]),
              ("ecs query-api RunningTaskCount", 60,
               [(minute(m), 2.0 if running_up <= m < 30 else 1.0) for m in range(35)]),
              ("alb query-api RequestCount", 60, [(minute(m), 10.0) for m in range(10)]),
              ("bedrock synthesis InputTokenCount", 60, [(minute(0), 1e6), (minute(1), 1e6)]),
              ("bedrock synthesis OutputTokenCount", 60, [(minute(0), 1e5)])], stamp)
    run_record = json.dumps({"resourceLimits": {"serviceAutoscaling": {"query-api": {"request_target": 4}}}}).encode()
    lreq = [row(1, i, T0 + i, 100 * (i + 1)) for i in range(8)]
    ereq = [row(1, i, T0 + 30 * i, 1000 * (i + 1)) for i in range(10)]
    ereq += [row(1, 10, T0 + 400, -125, "true"), row(1, 11, T0 + 430, -422, "true")]
    ereq[11][5] = "-422"
    small_cw = cw([("ecs query-api RunningTaskCount", 60, [(minute(m), 1.0) for m in range(3)])], stamp)
    obs = []
    for k, (run, pend) in enumerate(((1, 0), (0, 0), (0, 1), (1, 0))):
        obs.append({"at": iso(T0 + 15 * k), "services": {"query-worker": {"desired": 1, "running": run, "pending": pend}}})
    if emr_phase15:
        five = lambda k: T0 + 300 * k  # noqa: E731
        acw = cw([("emr ContainerPending", 300, [(five(k), v) for k, v in enumerate((85.0, 75.0, 38.0, 0.0, 0.0, 8.0))]),
                  ("emr TotalNodesRequested", 300, [(five(k), v) for k, v in enumerate((3.0, 3.0, 3.0, 3.0, 1.0, 3.0))]),
                  ("emr TotalNodesRunning", 300, [(five(k), v) for k, v in enumerate((1.0, 3.0, 3.0, 3.0, 1.0, 1.0))])],
                 stamp, window={"start": iso(T0 - 580), "end": iso(T0 + 3600)})
    else:
        acw = cw([("emr ContainerPending", 300, [(T0, 4.0), (T0 + 300, 4.0)]),
                  ("emr TotalNodesRequested", 300, [(T0, 1.0), (T0 + 300, 1.0), (T0 + 600, 3.0)]),
                  ("emr TotalNodesRunning", 300, [(T0, 1.0), (T0 + 900, 3.0)])], stamp)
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

    def test_no_emr_note_when_rows_share_an_episode(self):
        with open(os.path.join(self.out, "summary.md"), encoding="utf-8") as f:
            self.assertNotIn("EMR (A) limitation", f.read())


class ZoneHandling(unittest.TestCase):
    """perf-tables-v2 (repair-05): timestamps honour their zone; v1 read -06:00 CloudWatch times as UTC (6 h early)."""

    def test_parse_time_honours_zone_and_fraction(self):
        self.assertEqual(iso(T0), "2026-11-26T19:00:00Z")
        self.assertEqual(pt.parse_time("2026-11-26T19:07:00Z"), T0 + 420)
        self.assertEqual(pt.parse_time("2026-11-26T19:07:00+00:00"), T0 + 420)
        self.assertEqual(pt.parse_time("2026-11-26T13:07:00-06:00"), T0 + 420)
        self.assertEqual(pt.parse_time("2026-11-26T13:07:00.250-06:00"), T0 + 420.25)
        self.assertEqual(pt.parse_time("2026-11-26T19:07:00.000Z"), T0 + 420)

    def test_parse_time_refuses_no_zone(self):
        for s in ("2026-11-26T13:07:00", "2026-11-26T13:07:00.000", "2026-11-26"):
            with self.assertRaisesRegex(c.P16Error, "no zone"):
                pt.parse_time(s)
        for s in ("", "13:07 yesterday", None):
            with self.assertRaises(c.P16Error):
                pt.parse_time(s)

    def test_minus6_cloudwatch_fixture(self):
        raw = build(stamp=local_minus6, desired_up=7, running_up=8, emr_phase15=True)
        out = pt.derive(raw)
        with open(os.path.join(out, "summary.md"), encoding="utf-8") as f:
            md = f.read()
        self.assertIn('"T1": "2026-11-26T19:07:00Z"', md)
        self.assertIn('"T2": "2026-11-26T19:09:00Z"', md)
        rows = {r["segment"]: r for r in kit.read_csv(os.path.join(out, "dscale_latency.csv"))}
        b, t, a = rows["segment before"], rows["segment transition"], rows["segment after"]
        self.assertEqual((b["n"], b["p50_ms"]), ("70", "1034"))
        self.assertIn("stationarity within the segment", b["label"])
        self.assertEqual((t["n"], a["n"]), ("20", "10"))
        self.assertIn("descriptive", a["label"])
        s = kit.read_csv(os.path.join(out, "scaling_delays.csv"))
        desired = next(r for r in s if r["response"] == "DesiredTaskCount increase")
        self.assertEqual(desired["response_period_utc"], "2026-11-26T19:07:00Z")
        scale_in = next(r for r in s if r["response"] == "DesiredTaskCount decrease")
        self.assertEqual(scale_in["response_period_utc"], "2026-11-26T19:30:00Z")
        self.assertTrue(0 <= float(scale_in["delay_low_s"]) < float(scale_in["delay_high_s"]))
        emr = {r["response"]: r for r in s if r["system"] == "EMR (A)"}
        self.assertEqual(emr["TotalNodesRunning increase"]["response_period_utc"], "2026-11-26T19:05:00Z")
        self.assertEqual(emr["TotalNodesRequested increase"]["response_period_utc"], "2026-11-26T19:25:00Z")
        self.assertIn("TotalNodesRequested was already 3 at the first sample (2026-11-26T19:00:00Z)", md)
        self.assertIn("come from different episodes", md)

    def test_no_zone_cloudwatch_refused(self):
        raw = build(stamp=no_zone)
        with self.assertRaisesRegex(c.P16Error, "no zone"):
            pt.derive(raw)

    def test_empty_before_segment_fails(self):
        raw = build(req_start=T0 + 400)
        with self.assertRaisesRegex(c.P16Error, "'before' segment is empty"):
            pt.derive(raw)


class RepairSeven(unittest.TestCase):
    """perf-tables-v3 (repair-07). Each test fails against perf-tables-v2."""

    def test_empty_after_segment_fails(self):
        raw = build(running_up=12)
        with self.assertRaisesRegex(c.P16Error, r"'after' segment is empty \(T2 2026-11-26T19:13:00Z, last request "
                                                r"2026-11-26T19:09:54Z\)"):
            pt.derive(raw)
        self.assertEqual(pt.main([raw]), 3)

    def test_censor_line_when_trigger_is_first_sample(self):
        out = pt.derive(build(stamp=local_minus6, desired_up=7, running_up=8, emr_phase15=True))
        md = kit.read(os.path.join(out, "summary.md"))
        self.assertIn("the EMR trigger (ContainerPending > 0, value 85 at 2026-11-26T19:00:00Z) is the first "
                      "ContainerPending sample of the export (export window start 2026-11-26T18:50:20Z)", md)
        self.assertIn("left-censored", md)
        # the default fixture: ContainerPending is 4 at its first sample T0, and the export has no window record
        md0 = kit.read(os.path.join(pt.derive(build()), "summary.md"))
        self.assertIn("value 4 at 2026-11-26T19:00:00Z) is the first ContainerPending sample of the export (export "
                      "window start not recorded)", md0)
        # the table is unchanged: the delays are still measured from the first > 0 period
        s = kit.read_csv(os.path.join(out, "scaling_delays.csv"))
        self.assertTrue(all(r["trigger_period_utc"] == "2026-11-26T19:00:00Z" for r in s if r["system"] == "EMR (A)"))

    def test_no_censor_line_when_an_earlier_sample_is_zero(self):
        acw = {"emr ContainerPending": {"period": 300, "points": [(T0, 0.0), (T0 + 300, 5.0), (T0 + 600, 0.0)]}}
        self.assertIsNone(pt.emr_trigger_censor_note(acw, {"start": iso(T0 - 60)}))
        self.assertIsNone(pt.emr_trigger_censor_note({"emr ContainerPending": {"points": [(T0, 0.0)]}}))
        self.assertIsNone(pt.emr_trigger_censor_note({}))
        first = {"emr ContainerPending": {"period": 300, "points": [(T0, 2.0), (T0 + 300, 0.0)]}}
        self.assertIn("left-censored", pt.emr_trigger_censor_note(first, {"start": iso(T0 - 60)}))


if __name__ == "__main__":
    unittest.main()
