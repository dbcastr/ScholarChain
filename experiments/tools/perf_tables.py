#!/usr/bin/env python3
"""Phase 16 group 5 (performance and elasticity): derivations from the frozen Phase 15 raw results. Owner:
experiment-engineer. Standard library only. Version perf-tables-v3 (PLAN.md 6.2 and 6.3 with repair 02; decision-02;
Phase 16 repair-05 and repair-07). No new raw data: the p16-perf-tables run (kind offline-perf-tables) only records its
verified inputs.
v2 changes: ISO-8601 timestamps honour their zone ('Z' or an offset; the Phase 15 CloudWatch exports use -06:00) and a
timestamp without a zone is refused; an empty D-scaling "before" segment fails the derivation; summary.md carries a
factual EMR episode limitation line when it applies. The EMR episode selection rule is unchanged from v1.
v3 changes (repair-07): an empty D-scaling "after" segment also fails the derivation; summary.md carries a factual
left-censoring line when the EMR trigger (the first ContainerPending > 0 period) is the first ContainerPending sample of
the export, because the true trigger may precede it. No table, rule or interval changes.

    python3 -I experiments/tools/perf_tables.py experiments/p16-perf-tables/raw/<run_id> [--out DIR]

Inputs (ids in manifest p16-perf-tables; each sha256 re-verified):
  dscale-requests, dscale-cloudwatch, dscale-run-record   D-scaling d-query-scaling-p15-10k-07-r1
  dload-requests, dload-cloudwatch                        D-load d-query-load-p15-10k-07-r1
  e0-requests, e0-cloudwatch                              e0 e0-fused-retrieval-p15-10k-07-r1
  f-observations                                          F f-p15-10k-07-r1
  a-spark-run-report, a-cloudwatch                        A a-p15-10k-07-r1
Parameters: blockLength, minSegmentForBootstrap, seed, the Bedrock token prices and the Fargate prices and query-api
task size (list prices and Terraform defaults, UNVERIFIED; command-line style constants, never fitted).

Outputs (default experiments/p16-evaluation/derived/<run_id>/):
  dscale_latency.csv   PRIMARY (repair 02): before / transition / after segments split at T1 (first 60 s
                       DesiredTaskCount period above the starting level) and T2 (end of the first RunningTaskCount period
                       at the new level); n, p50, p95; moving-block bootstrap of p50 and p95 inside each segment with
                       n >= minSegmentForBootstrap ("assumes stationarity within the segment"), otherwise descriptive.
                       SECONDARY rows: the whole-run block bootstrap ("assumption not satisfied: the run spans the
                       scale-out") and the whole-run order-statistic intervals ("assumes i.i.d., not satisfied"); p99
                       as a point value (a distribution-free 95 % interval needs about 300 or more samples)
  dload_levels.csv     per level: n, throughput, p50 with the order-statistic interval [X(2), X(n-1)] and its exact
                       coverage ("assumes i.i.d. requests"; about 93 % at n = 8), p95 = p99 = the maximum, no interval
  e0_latency.csv       both p50 bounds: over the rows with a non-negative latency (as derive v13), and with the rows
                       whose end precedes their start restored at any value below every kept latency; p95 both ways
  scaling_delays.csv   ECS (D-scaling, 60 s resolution) and EMR (A, 300 s resolution): trigger period, desired or
                       requested change, running change, each delay as an interval [lower, upper] in seconds
  recovery.csv         F: per degraded episode, time to recover between samples and its upper bound
  cost_per_query.csv   Bedrock estimate (token sums x prices) / answered requests, and the query-api Fargate estimate
                       from the RunningTaskCount integral, per run (D-load, D-scaling, e0)
  spark_totals.csv     experiment A's Spark task and shuffle totals from spark-run-report.json .spark.totals
                       (decision-02 corrects Phase 15 decision-18 item 2: they were collected)
  summary.md, derived-manifest.json (summary.md adds the EMR episode limitation line and the EMR trigger
                       left-censoring line when they apply)
Latency rows count only complete replies: HTTP 200, curl exit 0, latency_ms an integer string; a negative latency is
listed, never silently dropped.
"""

from __future__ import annotations

import argparse
import collections
import csv
import datetime as dt
import json
import os
import re
import sys

sys.dont_write_bytecode = True  # no __pycache__ in the repository: the collector refuses an untracked file
HERE = os.path.dirname(os.path.realpath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import p16common as c  # noqa: E402

VERSION = "perf-tables-v3"


def parse_time(s):
    """Epoch seconds (float) of an ISO-8601 timestamp with an explicit zone: a trailing 'Z' or a +HH:MM / -HH:MM
    offset. Fractional seconds are kept. A timestamp without a zone is refused, never assumed to be UTC.
    perf-tables-v2 (repair-05): v1 cut the string to 19 characters and labelled it UTC, which dropped the -06:00 offset
    of the Phase 15 CloudWatch exports and read every CloudWatch time 6 h early."""
    if not isinstance(s, str) or not s.strip():
        raise c.P16Error(f"timestamp {s!r} is not a non-empty string")
    text = s.strip()
    if text[-1] in "Zz":
        text = text[:-1] + "+00:00"
    try:
        t = dt.datetime.fromisoformat(text)
    except ValueError as e:
        raise c.P16Error(f"timestamp {s!r} is not ISO-8601: {e}") from None
    if t.tzinfo is None or t.utcoffset() is None:
        raise c.P16Error(f"timestamp {s!r} has no zone ('Z' or an offset); refused rather than assumed to be UTC")
    return t.timestamp()


def iso(t):
    return None if t is None else dt.datetime.fromtimestamp(t, dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def cw_series(path):
    """{label: {"period": s, "points": [(epoch, value)]}} of a cloudwatch-export-v1 file."""
    d = c.load_json(path)
    if d.get("schemaVersion") != "cloudwatch-export-v1":
        raise c.P16Error(f"{path} is not cloudwatch-export-v1")
    queries = {q.get("Id"): q for q in d.get("queries") or []}
    out = {}
    for r in d.get("results") or []:
        q = queries.get(r.get("Id"), {})
        label = r.get("Label") or q.get("Label") or r.get("Id")
        pts = sorted((parse_time(t), float(v)) for t, v in zip(r.get("Timestamps") or [], r.get("Values") or []))
        out[label] = {"period": (q.get("MetricStat") or {}).get("Period") or 60, "points": pts}
    return out


def requests(path):
    rows, negative, other = [], [], 0
    with open(path, encoding="utf-8", newline="") as f:
        for r in csv.DictReader(f):
            if r.get("http_status") != "200" or r.get("curl_exit") != "0":
                other += 1
                continue
            lat = r.get("latency_ms", "")
            start = int(r["start_epoch_ms"])
            if re.fullmatch(r"-\d+", lat):
                negative.append({"start": start, "latency": int(lat), "id": r.get("question_id") or r.get("seq")})
            elif re.fullmatch(r"\d+", lat):
                rows.append({"start": start, "end": int(r["end_epoch_ms"]), "latency": int(lat),
                             "level": r.get("level"), "abstained": r.get("abstained"),
                             "id": r.get("question_id") or r.get("seq")})
            else:
                other += 1
    rows.sort(key=lambda x: x["start"])
    return rows, negative, other


def level(v):
    return int(v + 0.5)


def first_change(points, up=True, after=None):
    prev = None
    for t, v in points:
        lv = level(v)
        if prev is not None and (lv > prev if up else lv < prev) and (after is None or t > after):
            return t, prev, lv
        prev = lv
    return None


def p(values, q):
    return c.percentile_nearest_rank(values, q)


def dscale_rows(reqs, cw, params):
    desired = (cw.get("ecs query-api DesiredTaskCount") or {}).get("points", [])
    running = cw.get("ecs query-api RunningTaskCount") or {}
    d_ch = first_change(desired)
    r_ch = first_change(running.get("points", []), after=d_ch[0] - 1 if d_ch else None)
    if not d_ch or not r_ch:
        raise c.P16Error("D-scaling: no scale-out in the DesiredTaskCount or RunningTaskCount series")
    t1, t2 = d_ch[0], r_ch[0] + (running.get("period") or 60)
    seg = collections.defaultdict(list)
    for r in reqs:
        s = r["start"] / 1000
        seg["before" if s < t1 else "after" if s >= t2 else "transition"].append(r["latency"])
    if not seg["before"]:
        first = iso(reqs[0]["start"] / 1000) if reqs else None
        raise c.P16Error(f"D-scaling: the 'before' segment is empty (T1 {iso(t1)}, first request {first}); the "
                         "before/after split needs requests before the scale-out, so check the timestamp zones")
    if not seg["after"]:
        last = iso(reqs[-1]["start"] / 1000) if reqs else None
        raise c.P16Error(f"D-scaling: the 'after' segment is empty (T2 {iso(t2)}, last request {last}); the "
                         "before/after split needs requests after the new task level is running, so check the "
                         "timestamp zones and the RunningTaskCount series")
    rows = []
    for name in ("before", "transition", "after"):
        vs = seg[name]
        boot50 = boot95 = None
        if len(vs) >= params["minSegmentForBootstrap"]:
            boot50 = c.moving_block_bootstrap(vs, lambda x: p(x, 50), params["blockLength"], params["seed"])
            boot95 = c.moving_block_bootstrap(vs, lambda x: p(x, 95), params["blockLength"], params["seed"])
        rows.append(["primary", f"segment {name}", len(vs), p(vs, 50), p(vs, 95), None,
                     boot50[0] if boot50 else None, boot50[1] if boot50 else None,
                     boot95[0] if boot95 else None, boot95[1] if boot95 else None,
                     "moving-block bootstrap, assumes stationarity within the segment" if boot50 else
                     "descriptive (n below minSegmentForBootstrap), no interval"])
    allv = [r["latency"] for r in reqs]
    b50 = c.moving_block_bootstrap(allv, lambda x: p(x, 50), params["blockLength"], params["seed"])
    b95 = c.moving_block_bootstrap(allv, lambda x: p(x, 95), params["blockLength"], params["seed"])
    rows.append(["secondary", "whole run, block bootstrap", len(allv), p(allv, 50), p(allv, 95), p(allv, 99),
                 b50[0] if b50 else None, b50[1] if b50 else None, b95[0] if b95 else None, b95[1] if b95 else None,
                 "assumption not satisfied: the run spans the scale-out"])
    srt = sorted(allv)
    o50, o95 = c.order_stat_interval(len(srt), 0.5), c.order_stat_interval(len(srt), 0.95)
    rows.append(["secondary", "whole run, order statistics", len(allv), p(allv, 50), p(allv, 95), p(allv, 99),
                 srt[o50[0] - 1] if o50 else None, srt[o50[1] - 1] if o50 else None,
                 srt[o95[0] - 1] if o95 else None, srt[o95[1] - 1] if o95 else None,
                 "assumes i.i.d., not satisfied; coverage p50 %s, p95 %s; p99 point value only" %
                 (c.fmt(o50[2]) if o50 else "n/a", c.fmt(o95[2]) if o95 else "n/a")])
    bounds = {"T1": iso(t1), "T2": iso(t2), "desiredChange": [iso(d_ch[0]), d_ch[1], d_ch[2]],
              "runningChange": [iso(r_ch[0]), r_ch[1], r_ch[2]]}
    return rows, bounds


def dload_rows(reqs):
    by = collections.defaultdict(list)
    for r in reqs:
        by[r["level"]].append(r)
    rows = []
    for lv in sorted(by, key=lambda x: int(x)):
        rs = by[lv]
        vs = sorted(r["latency"] for r in rs)
        n = len(vs)
        span = (max(r["end"] for r in rs) - min(r["start"] for r in rs)) / 1000
        lo = hi = cov = None
        if n >= 4:
            lo, hi, cov = vs[1], vs[n - 2], c.order_stat_coverage(n, 0.5, 2, n - 1)
        rows.append([lv, n, n / span if span > 0 else None, p(vs, 50), lo, hi, cov, max(vs), n < 10,
                     "order statistics [X(2), X(n-1)], assumes i.i.d. requests; p95 = p99 = max at this n"])
    return rows


def e0_rows(reqs, negative):
    kept = [r["latency"] for r in reqs]
    restored = kept + [min(kept) - 1] * len(negative) if kept else []
    return [["dropped (as derive v13)", len(kept), p(kept, 50), p(kept, 95), ""],
            ["restored below every kept latency", len(restored), p(restored, 50), p(restored, 95),
             "negative-latency rows: " + ";".join(f"{x['id']}:{x['latency']}" for x in negative)]]


def scaling_rows(dcw, dreqs, acw, dscale_target):
    rows = []
    alb = dcw.get("alb query-api RequestCount") or {}
    running = dict((dcw.get("ecs query-api RunningTaskCount") or {}).get("points", []))
    trig = None
    for t, n in alb.get("points", []):
        lv = level(running[t]) if t in running else 0
        if lv and dscale_target is not None and n / lv > dscale_target:
            trig = t
            break
    d_ch = first_change((dcw.get("ecs query-api DesiredTaskCount") or {}).get("points", []))
    r_ch = first_change(sorted(running.items()), after=d_ch[0] - 1 if d_ch else None)
    per = alb.get("period") or 60
    for what, ch in (("DesiredTaskCount increase", d_ch), ("RunningTaskCount increase", r_ch)):
        if trig is not None and ch:
            rows.append(["ECS query-api (D-scaling)", "per-target requests above target", iso(trig), what, iso(ch[0]),
                         per, max(0, ch[0] - trig - per), ch[0] - trig + per])
        else:
            rows.append(["ECS query-api (D-scaling)", "per-target requests above target", iso(trig), what,
                         iso(ch[0]) if ch else None, per, None, None])
    load_end = max((r["end"] for r in dreqs), default=None)
    d_in = first_change((dcw.get("ecs query-api DesiredTaskCount") or {}).get("points", []), up=False,
                        after=d_ch[0] if d_ch else None)
    if load_end and d_in:
        e = load_end / 1000
        rows.append(["ECS query-api (D-scaling)", "load end", iso(e), "DesiredTaskCount decrease", iso(d_in[0]), per,
                     max(0, d_in[0] - e - per), d_in[0] - e + per])
    pend = acw.get("emr ContainerPending") or {}
    ptrig = next((t for t, v in pend.get("points", []) if v > 0), None)
    eper = pend.get("period") or 300
    for label, what in (("emr TotalNodesRequested", "TotalNodesRequested increase"),
                        ("emr TotalNodesRunning", "TotalNodesRunning increase")):
        ch = first_change((acw.get(label) or {}).get("points", []))
        rows.append(["EMR (A)", "ContainerPending > 0", iso(ptrig), what, iso(ch[0]) if ch else None, eper,
                     max(0, ch[0] - ptrig - eper) if ch and ptrig is not None else None,
                     ch[0] - ptrig + eper if ch and ptrig is not None else None])
    return rows


def emr_episode_note(acw):
    """A factual limitation line for summary.md, or None. scaling_rows takes the first increase of each EMR series
    (rule unchanged in v2: changing it after seeing the data would be post-hoc). When TotalNodesRequested is already at
    or above the level TotalNodesRunning rises to at its first sample, and its own first increase comes after the
    Running increase, the two rows describe different episodes."""
    req = (acw.get("emr TotalNodesRequested") or {}).get("points", [])
    run = (acw.get("emr TotalNodesRunning") or {}).get("points", [])
    req_ch, run_ch = first_change(req), first_change(run)
    if not req or not req_ch or not run_ch:
        return None
    req_first = level(req[0][1])
    if req_first < run_ch[2] or req_ch[0] <= run_ch[0]:
        return None
    return (f"EMR (A) limitation: TotalNodesRequested was already {req_first} at the first sample ({iso(req[0][0])}), so "
            f"the TotalNodesRunning increase row ({iso(run_ch[0])}, {run_ch[1]} to {run_ch[2]}) and the "
            f"TotalNodesRequested increase row ({iso(req_ch[0])}, {req_ch[1]} to {req_ch[2]}) in scaling_delays.csv come "
            "from different episodes. The selection rule (first increase in each series) is unchanged; it was not "
            "altered after seeing the data.\n")


def emr_trigger_censor_note(acw, window=None):
    """A factual limitation line for summary.md, or None (perf-tables-v3, repair-07). scaling_rows measures the EMR
    delays from the first ContainerPending > 0 period. When that period is the first ContainerPending sample of the
    export, no earlier sample shows the value at or below 0, so the true trigger may precede it and the delays measured
    from it are left-censored. window is the export's {"start", "end"} record, shown when present."""
    pend = (acw.get("emr ContainerPending") or {}).get("points", [])
    ptrig = next((t for t, v in pend if v > 0), None)
    if ptrig is None or ptrig != pend[0][0]:
        return None
    start = (window or {}).get("start")
    where = f"export window start {start}" if start else "export window start not recorded"
    return (f"EMR (A) trigger limitation (left-censored delays): the EMR trigger (ContainerPending > 0, value {c.fmt(pend[0][1])} at "
            f"{iso(ptrig)}) is the first ContainerPending sample of the export ({where}), so the EMR delays in "
            "scaling_delays.csv measured from it are left-censored: the true trigger may precede the first sample, and "
            "the true delays may then be longer than delay_low_s and delay_high_s.\n")


def recovery_rows(obs_path):
    per = collections.defaultdict(list)
    with open(obs_path, encoding="utf-8") as f:
        for line in f:
            if not line.strip():
                continue
            o = json.loads(line)
            t = parse_time(o["at"])
            for name, s in (o.get("services") or {}).items():
                if isinstance(s, dict):
                    per[name].append((t, s.get("desired"), s.get("running"), s.get("pending")))
    rows = []
    for name in sorted(per):
        last_ok, start = None, None
        for t, d, r, pend in sorted(per[name], key=lambda x: x[0]):
            if d is None or r is None:
                continue
            if r < d and start is None:
                start = t
            elif r >= d and start is not None and (pend or 0) == 0:
                rows.append([name, iso(last_ok), iso(start), iso(t), t - start, (t - last_ok) if last_ok else None,
                             "recovered; single episode, sample-interval resolution"])
                start = None
            if r >= d and start is None and (pend or 0) == 0:
                last_ok = t
        if start is not None:
            rows.append([name, iso(last_ok), iso(start), None, None, None, "NOT RECOVERED within the observation window"])
    return rows


def token_cost(cw, params):
    def total(m):
        pts = (cw.get(f"bedrock synthesis {m}") or {}).get("points", [])
        return sum(v for _, v in pts) if pts else None
    tin, tout = total("InputTokenCount"), total("OutputTokenCount")
    if tin is None or tout is None:
        return tin, tout, None
    return tin, tout, tin / 1e6 * params["usdPerMillionInputTokens"] + tout / 1e6 * params["usdPerMillionOutputTokens"]


def fargate_cost(cw, params):
    s = cw.get("ecs query-api RunningTaskCount") or {}
    per = s.get("period") or 60
    task_hours = sum(level(v) for _, v in s.get("points", [])) * per / 3600 if s.get("points") else None
    if task_hours is None:
        return None, None
    usd = task_hours * (params["queryApiTaskVcpu"] * params["fargateUsdPerVcpuHour"]
                        + params["queryApiTaskMemoryGb"] * params["fargateUsdPerGbHour"])
    return task_hours, usd


def derive(raw_dir, out_dir=None):
    rec, _files = c.load_run(raw_dir)
    if rec.get("kind") != "offline-perf-tables":
        raise c.P16Error(f"run kind {rec.get('kind')} is not offline-perf-tables")
    repo, _exp, run_id = c.locate_raw(raw_dir)
    out_dir = out_dir or c.default_out(repo, run_id)
    c.check_out_dir(out_dir)
    params = rec["manifest"]["content"]["parameters"]
    inp = c.run_inputs(rec, repo)
    out = c.Outputs()
    dreqs, dneg, _ = requests(inp["dscale-requests"])
    dcw = cw_series(inp["dscale-cloudwatch"])
    srows, bounds = dscale_rows(dreqs, dcw, params)
    out.csv("dscale_latency.csv", ["role", "segment", "n", "p50_ms", "p95_ms", "p99_ms", "p50_low", "p50_high",
                                   "p95_low", "p95_high", "label"], srows)
    lreqs, _lneg, _ = requests(inp["dload-requests"])
    out.csv("dload_levels.csv", ["level", "n", "throughput_rps", "p50_ms", "p50_low", "p50_high", "p50_coverage",
                                 "p95_eq_p99_eq_max_ms", "descriptive", "label"], dload_rows(lreqs))
    ereqs, eneg, _ = requests(inp["e0-requests"])
    out.csv("e0_latency.csv", ["variant", "n", "p50_ms", "p95_ms", "note"], e0_rows(ereqs, eneg))
    target = (((c.load_json(inp["dscale-run-record"]).get("resourceLimits") or {}).get("serviceAutoscaling") or {})
              .get("query-api") or {}).get("request_target")
    acw = cw_series(inp["a-cloudwatch"])
    out.csv("scaling_delays.csv", ["system", "trigger", "trigger_period_utc", "response", "response_period_utc",
                                   "resolution_s", "delay_low_s", "delay_high_s"],
            scaling_rows(dcw, dreqs, acw, target))
    out.csv("recovery.csv", ["service", "last_ok_utc", "degraded_utc", "recovered_utc", "time_to_recover_s",
                             "upper_bound_s", "note"], recovery_rows(inp["f-observations"]))
    crow = []
    for name, rq, cwk in (("d-query-load", lreqs, "dload-cloudwatch"), ("d-query-scaling", dreqs, "dscale-cloudwatch"),
                          ("e0-fused-retrieval", ereqs, "e0-cloudwatch")):
        cw = cw_series(inp[cwk])
        tin, tout, usd = token_cost(cw, params)
        answered = sum(1 for r in rq if r.get("abstained") == "false")
        th, fusd = fargate_cost(cw, params)
        crow.append([name, tin, tout, usd, answered, (usd / answered) if usd is not None and answered else None, th, fusd,
                     "estimates, not bills; prices are list prices (UNVERIFIED)"])
    out.csv("cost_per_query.csv", ["run", "input_tokens", "output_tokens", "bedrock_usd", "answered_requests",
                                   "bedrock_usd_per_answered", "query_api_task_hours", "query_api_fargate_usd", "note"],
            crow)
    totals = (c.load_json(inp["a-spark-run-report"]).get("spark") or {}).get("totals") or {}
    out.csv("spark_totals.csv", ["metric", "value", "source"],
            [[k, totals[k], "a-p15-10k-07-r1 spark-run-report.json .spark.totals (decision-02)"] for k in sorted(totals)])
    md = [f"# Performance tables ({VERSION}), run {run_id}\n",
          "Measured values only; one run of each experiment, so there is no run-to-run variability.\n",
          f"D-scaling segment bounds: {json.dumps(bounds, sort_keys=True)}.\n",
          c.md_table(["role", "segment", "n", "p50", "p95", "p50 interval", "label"],
                     [[r[0], r[1], r[2], r[3], r[4], f"{c.fmt(r[6])}-{c.fmt(r[7])}" if r[6] is not None else "none",
                       r[10]] for r in srows]),
          f"\ne0: {len(eneg)} negative-latency rows listed in e0_latency.csv (raw rows unchanged).\n",
          "Spark totals of experiment A are reported from the raw run report (decision-02).\n"]
    note = emr_episode_note(acw)
    if note:
        md.append(note)
    censor = emr_trigger_censor_note(acw, c.load_json(inp["a-cloudwatch"]).get("window"))
    if censor:
        md.append(censor)
    out.text("summary.md", "\n".join(md))
    rec_sha = c.sha256_file(os.path.join(os.path.realpath(raw_dir), "run-record.json"))
    out.json("derived-manifest.json", c.derived_manifest(out, [__file__, os.path.join(HERE, "p16common.py")], VERSION,
                                                         raw_dir, rec_sha,
                                                         [{"path": i["path"], "sha256": i["sha256"]}
                                                          for i in rec["inputs"]], params))
    return out.write(out_dir)


def main(argv=None):
    ap = argparse.ArgumentParser(description="Performance tables from the frozen Phase 15 raw results.")
    ap.add_argument("raw_dir")
    ap.add_argument("--out")
    a = ap.parse_args(argv)
    try:
        print(f"DERIVED {derive(a.raw_dir, a.out)}")
    except (c.P16Error, OSError, ValueError, KeyError) as e:
        print(f"REFUSED {type(e).__name__}: {e}", file=sys.stderr)
        return 3
    return 0


if __name__ == "__main__":
    sys.exit(main())
