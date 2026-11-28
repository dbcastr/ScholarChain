#!/usr/bin/env python3
"""Phase 16 owner-test capture tables (p16-spark-known-graphs, p16-rag-benchmark). Owner: experiment-engineer.
Standard library only. Version test-inventory-v2 (PLAN.md 3.3 and 5.3).

test-inventory-v2 (Phase 16 repair-07): (a) a benchmark sub-section header may carry a lower-case qualifier in
parentheses ("SEMANTIC RETRIEVAL (descriptive context only)"); v1 missed it and filed its lines under the previous
section. Such a qualified header now starts its section and is kept as a row, so the qualifier stays visible; a bare
header is still not a row. (b) summary.md prints the measure-coverage table and the phase-06 k-core caveat only when
the run has a Spark known-graph suite (a JUnit suite under scholarchain.spark.); measure_coverage.csv is still written
for every run, unchanged.

    python3 -I experiments/tools/owner_test_tables.py experiments/<id>/raw/<run_id> [--out DIR]

(PLAN.md 3.3 calls this script test_inventory.py; it is named owner_test_tables.py so that every test_*.py file in
experiments/tools is a self-test. Its output table keeps the name test_inventory.csv.)

Reads the run's JUnit XML reports (raw test-reports/TEST-<suite>.xml) and the sbt transcript (raw steps/*.log), both
sha256-checked against run-record.json. Writes (default experiments/p16-evaluation/derived/<run_id>/):
  test_inventory.csv    one row per test case: suite, test, seconds, status, spec measures it covers
  measure_coverage.csv  per spec measure (degree, component, path, community, bridge, k-core): tests, passed, failed
  benchmark_lines.csv   rag only: every BENCHMARK and ADVERSARIAL report line of the transcript, with the n/d fractions
                        and NAME count tokens it carries, and the caveat for the fixture groundedness figures
  summary.md, derived-manifest.json
The measure mapping is a pre-registered keyword rule on the suite and test name (MEASURES below), not a judgement; a
test can cover several measures. These are fixture results of the owners' tests, reported apart from real-data results
and never pooled with them. Caveats carried (PLAN.md 3.3, 5.3): phase-06 review-report-02.md:75 (one k-core
duplicate-pair test does not discriminate); phase-09 review-report.md finding 12 (the fixture groundedness figures are
tautological: the honest fake model derives its claims from the evidence block).
"""

from __future__ import annotations

import argparse
import collections
import os
import re
import sys
import xml.etree.ElementTree as ET

sys.dont_write_bytecode = True  # no __pycache__ in the repository: the collector refuses an untracked file
HERE = os.path.dirname(os.path.realpath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import p16common as c  # noqa: E402

VERSION = "test-inventory-v2"
MEASURES = (
    ("degree", re.compile(r"degree|weighted|coauthor count|distinct coauthor", re.I)),
    ("component", re.compile(r"component", re.I)),
    ("path", re.compile(r"path|bfs|distance|shortest", re.I)),
    ("community", re.compile(r"communit|label propagation", re.I)),
    ("bridge", re.compile(r"bridge|cross-community|betweenness|brandes", re.I)),
    ("k-core", re.compile(r"k-core|coreness|\bcore\b|h-index", re.I)),
)
GROUNDEDNESS_CAVEAT = ("tautological fixture figure (phase-09 review-report.md finding 12): a pipeline consistency check, "
                       "not a measured groundedness rate")
LINE_RE = re.compile(r"^(?:\[info\]\s*)?((?:BENCHMARK|ADVERSARIAL)\b.*|\s{2,}\S.*)$")
# A sub-section header: one to four upper-case words, optionally followed by a qualifier in parentheses.
HEADER_RE = re.compile(r"^([A-Z][A-Z_-]*(?: [A-Z][A-Z_-]*){0,3})(\s*\(.*\))?$")
SPARK_SUITE_PREFIX = "scholarchain.spark."


def parse_junit(path):
    root = ET.parse(path).getroot()
    suites = [root] if root.tag == "testsuite" else root.findall("testsuite")
    out = []
    for s in suites:
        for tc in s.findall("testcase"):
            status = "passed"
            if tc.find("failure") is not None:
                status = "failure"
            elif tc.find("error") is not None:
                status = "error"
            elif tc.find("skipped") is not None:
                status = "skipped"
            name = tc.get("name", "")
            suite = tc.get("classname") or s.get("name", "")
            text = f"{suite} {name}"
            out.append({"suite": suite, "test": name, "seconds": float(tc.get("time") or 0), "status": status,
                        "measures": [m for m, rx in MEASURES if rx.search(text)]})
    return out


def benchmark_lines(text):
    rows, section, in_block = [], None, False
    for raw in text.splitlines():
        m = LINE_RE.match(raw)
        if not m:
            in_block = False
            continue
        line = m.group(1)
        if line.startswith("BENCHMARK") or line.startswith("ADVERSARIAL"):
            in_block = line.startswith("BENCHMARK")
            section = line.split()[0]
        elif not in_block:
            continue
        stripped = line.strip()
        h = HEADER_RE.match(stripped)
        if h:
            section = h.group(1)
            if not h.group(2):
                continue
        fracs = ";".join(f"{a}/{b}" for a, b in re.findall(r"(\d+)/(\d+)", stripped))
        tokens = ";".join(f"{k}={v}" for k, v in re.findall(r"\b([A-Z][A-Z_]{2,}) (\d+)\b", stripped))
        caveat = GROUNDEDNESS_CAVEAT if section == "GROUNDEDNESS" else ""
        rows.append([section, stripped, fracs, tokens, caveat])
    return rows


def has_spark_suite(cases):
    """True when a test case belongs to a Spark known-graph suite (JUnit classname under scholarchain.spark.)."""
    return any(x["suite"].startswith(SPARK_SUITE_PREFIX) for x in cases)


def derive(raw_dir, out_dir=None):
    rec, files = c.load_run(raw_dir)
    if rec.get("kind") != "offline-test-capture":
        raise c.P16Error(f"run kind {rec.get('kind')} is not offline-test-capture")
    repo, _exp, run_id = c.locate_raw(raw_dir)
    out_dir = out_dir or c.default_out(repo, run_id)
    c.check_out_dir(out_dir)
    cases = []
    for name in sorted(files):
        if name.startswith("test-reports/") and name.endswith(".xml"):
            cases.extend(parse_junit(files[name]["abs"]))
    if not cases:
        raise c.P16Error(f"run {run_id} has no JUnit test case (status {rec.get('status')})")
    out = c.Outputs()
    out.csv("test_inventory.csv", ["suite", "test", "seconds", "status", "measures"],
            [[x["suite"], x["test"], x["seconds"], x["status"], ";".join(x["measures"])] for x in cases])
    cov = []
    for m, _rx in MEASURES:
        xs = [x for x in cases if m in x["measures"]]
        st = collections.Counter(x["status"] for x in xs)
        cov.append([m, len(xs), st["passed"], st["failure"] + st["error"], st["skipped"]])
    out.csv("measure_coverage.csv", ["measure", "tests", "passed", "failed", "skipped"], cov)
    logs = "".join(c.read_text(v["abs"]) for k, v in sorted(files.items()) if k.startswith("steps/"))
    bl = benchmark_lines(logs)
    if bl:
        out.csv("benchmark_lines.csv", ["section", "line", "fractions", "count_tokens", "caveat"], bl)
    st = collections.Counter(x["status"] for x in cases)
    spark = has_spark_suite(cases)
    md = [f"# Owner-test capture ({VERSION}), run {run_id}\n",
          f"Run status {rec.get('status')}; project {rec['manifest']['content']['parameters']['sbtProject']}; "
          f"{len(cases)} test cases: {dict(sorted(st.items()))}.\n",
          "Fixture evidence of the owners' tests, reported apart from real-data results.\n"]
    if spark:
        md.append(c.md_table(["measure", "tests", "passed", "failed", "skipped"], cov))
    else:
        md.append(f"No Spark known-graph suite (no JUnit suite under {SPARK_SUITE_PREFIX}) in this run, so the "
                  "spec-measure coverage table is not shown; measure_coverage.csv keeps the keyword-rule counts.\n")
    if bl:
        md.append(f"\n{len(bl)} benchmark report lines captured. Every GROUNDEDNESS figure is a "
                  f"{GROUNDEDNESS_CAVEAT}.\n")
    if spark:
        md.append("\nCaveat: phase-06 review-report-02.md:75 records one k-core duplicate-pair test that does not "
                  "discriminate.\n")
    out.text("summary.md", "\n".join(md))
    rec_sha = c.sha256_file(os.path.join(os.path.realpath(raw_dir), "run-record.json"))
    out.json("derived-manifest.json", c.derived_manifest(out, [__file__, os.path.join(HERE, "p16common.py")], VERSION,
                                                         raw_dir, rec_sha,
                                                         [{"path": v["path"], "sha256": v["sha256"]}
                                                          for v in files.values()]))
    return out.write(out_dir)


def main(argv=None):
    ap = argparse.ArgumentParser(description="Tables from a Phase 16 owner-test capture run.")
    ap.add_argument("raw_dir")
    ap.add_argument("--out")
    a = ap.parse_args(argv)
    try:
        print(f"DERIVED {derive(a.raw_dir, a.out)}")
    except (c.P16Error, OSError, ValueError, KeyError, ET.ParseError) as e:
        print(f"REFUSED {type(e).__name__}: {e}", file=sys.stderr)
        return 3
    return 0


if __name__ == "__main__":
    sys.exit(main())
