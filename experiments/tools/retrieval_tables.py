#!/usr/bin/env python3
"""Phase 16 group 3 (retrieval): tables over the frozen e0 r1 per-question scores. Owner: experiment-engineer.
Standard library only. Version retrieval-tables-v1 (PLAN.md 4.1 and 4.2). No new raw data.

    python3 -I experiments/tools/retrieval_tables.py experiments/p16-answer-audit/raw/<run_id> [--out DIR]

Reads, from the p16-answer-audit run's inputs (sha256 re-verified): e0-derived-questions (derive v13's questions.csv
of run e0-fused-retrieval-p15-10k-07-r1; p16-repro-regen checks that it regenerates from raw) and e0-labels.
Writes (default experiments/p16-evaluation/derived/<run_id>-retrieval/):
  retrieval_by_category.csv  per category and metric: questions defining it, mean
  retrieval_overall.csv      per metric over the non-probe questions, with the PLAN.md section 1 intervals:
                             proportions (planExact, identityCorrect, abstentionCorrect, topNExactOrder, planOperationsExact)
                             as k of n with Wilson and Clopper-Pearson; continuous means (set recall and precision,
                             semantic P@K, RR, nDCG, claim support) with the seeded bootstrap when n >= 10 and the values
                             are not all equal, otherwise no interval; n < 10 is descriptive
  retrieval_by_identity.csv  EXPLORATORY (not pre-registered): the same means over questions whose identityCorrect is
                             true, false, or undefined, which separates identity failures from retrieval failures
  retrieval_components.csv   the graph list and the semantic list of the one fused run, side by side. Captioned "lists
                             of one fused run": NOT graph-only or vector-only modes, which were not measured
  summary.md, derived-manifest.json
Graph @K values on the served order stay per question (review-report-40 F7) and are not aggregated here. Aggregate
Recall@K is not measured; semantic Recall@K is NOT-FEASIBLE (decision-20).
"""

from __future__ import annotations

import argparse
import collections
import csv
import os
import sys

sys.dont_write_bytecode = True  # no __pycache__ in the repository: the collector refuses an untracked file
HERE = os.path.dirname(os.path.realpath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import p16common as c  # noqa: E402

VERSION = "retrieval-tables-v1"
PROPORTIONS = ("planExact", "planOperationsExact", "identityCorrect", "abstentionCorrect", "topNExactOrder")
MEANS = ("graphSetRecall", "graphSetPrecision", "graphSetPrecisionRelative", "semanticP@5", "semanticP@10",
         "semanticRR", "semanticNdcg@10", "claimSupport", "identifierPrecision", "identifierRecall", "numericAccuracy")
GRAPH_LIST = ("graphSetRecall", "graphSetPrecision", "graphSetPrecisionRelative")
SEMANTIC_LIST = ("semanticP@5", "semanticP@10", "semanticRR", "semanticNdcg@10")


def value(cell):
    if cell in ("", None):
        return None
    if cell in ("true", "false"):
        return cell == "true"
    return float(cell)


def overall_row(metric, rows):
    vals = [value(r[metric]) for r in rows if value(r.get(metric)) is not None]
    if metric in PROPORTIONS:
        k = sum(1 for v in vals if v)
        p = c.proportion_cells(k, len(vals))
        return [metric, "proportion", len(vals), k, p["value"], p["wilsonLow"], p["wilsonHigh"], p["cpLow"], p["cpHigh"],
                None, None, p["descriptive"]]
    nums = [float(v) for v in vals]
    b = c.bootstrap_mean(nums)
    return [metric, "mean", len(nums), None, (sum(nums) / len(nums)) if nums else None, None, None, None, None,
            b[0] if b else None, b[1] if b else None, len(nums) < 10]


HEADER = ["metric", "type", "n", "k", "value", "wilson_low", "wilson_high", "cp_low", "cp_high", "bootstrap_low",
          "bootstrap_high", "descriptive"]


def derive(raw_dir, out_dir=None):
    rec, _files = c.load_run(raw_dir)
    if rec.get("kind") != "offline-answer-audit":
        raise c.P16Error(f"run kind {rec.get('kind')} is not offline-answer-audit")
    repo, _exp, run_id = c.locate_raw(raw_dir)
    out_dir = out_dir or (c.default_out(repo, run_id) + "-retrieval")
    c.check_out_dir(out_dir)
    inp = c.run_inputs(rec, repo)
    with open(inp["e0-derived-questions"], encoding="utf-8", newline="") as f:
        rows = list(csv.DictReader(f))
    labels = {q["questionId"]: q for q in c.load_json(inp["e0-labels"])["questions"]}
    for r in rows:
        if r["questionId"] not in labels:
            raise c.P16Error(f"question {r['questionId']} is not in the labels")
    scored = [r for r in rows if not r.get("probe")]
    out = c.Outputs()
    out.csv("retrieval_overall.csv", HEADER, [overall_row(m, scored) for m in PROPORTIONS + MEANS])
    cat_rows = []
    for cat in sorted({r["category"] for r in scored}):
        rs = [r for r in scored if r["category"] == cat]
        for m in PROPORTIONS + MEANS:
            vals = [float(value(r[m])) for r in rs if value(r.get(m)) is not None]
            cat_rows.append([cat, m, len(rs), len(vals), (sum(vals) / len(vals)) if vals else None])
    out.csv("retrieval_by_category.csv", ["category", "metric", "questions", "defined", "mean"], cat_rows)
    strata = collections.defaultdict(list)
    for r in scored:
        v = value(r.get("identityCorrect"))
        strata["identity resolved" if v is True else "identity not resolved" if v is False else "no identity label"].append(r)
    id_rows = []
    for s in sorted(strata):
        for m in GRAPH_LIST + SEMANTIC_LIST + ("claimSupport", "abstentionCorrect"):
            vals = [float(value(r[m])) for r in strata[s] if value(r.get(m)) is not None]
            id_rows.append([s, m, len(strata[s]), len(vals), (sum(vals) / len(vals)) if vals else None,
                            "EXPLORATORY (not pre-registered)"])
    out.csv("retrieval_by_identity.csv", ["stratum", "metric", "questions", "defined", "mean", "status"], id_rows)
    comp = []
    for lst, metrics in (("graph list (deterministic evidence)", GRAPH_LIST), ("semantic list (vector context)",
                                                                                SEMANTIC_LIST)):
        for m in metrics:
            r = overall_row(m, scored)
            comp.append([lst, m, r[2], r[4], r[9], r[10], "lists of one fused run, not a graph-only or vector-only mode"])
    out.csv("retrieval_components.csv", ["list", "metric", "n", "mean", "bootstrap_low", "bootstrap_high", "caption"],
            comp)
    md = [f"# Retrieval tables ({VERSION}), run {run_id}\n",
          f"Over {len(scored)} non-probe questions of e0 r1 (fused retrieval only). Measured values only.\n",
          c.md_table(["metric", "n", "value", "interval"],
                     [[r[0], r[2], r[4], (f"CP {c.fmt(r[7])}-{c.fmt(r[8])}" if r[1] == "proportion" else
                                          (f"bootstrap {c.fmt(r[9])}-{c.fmt(r[10])}" if r[9] is not None else
                                           "none (n < 10 or all equal)"))]
                      for r in (overall_row(m, scored) for m in PROPORTIONS + MEANS)]),
          "\nNot measured: aggregate Recall@K; semantic Recall@K (NOT-FEASIBLE, decision-20); graph-only and vector-only "
          "end-to-end modes (decision-16); OpenSearch.\n"]
    out.text("summary.md", "\n".join(md))
    rec_sha = c.sha256_file(os.path.join(os.path.realpath(raw_dir), "run-record.json"))
    used = [{"path": i["path"], "sha256": i["sha256"]} for i in rec["inputs"]
            if i["id"] in ("e0-derived-questions", "e0-labels")]
    out.json("derived-manifest.json", c.derived_manifest(out, [__file__, os.path.join(HERE, "p16common.py")], VERSION,
                                                         raw_dir, rec_sha, used))
    return out.write(out_dir)


def main(argv=None):
    ap = argparse.ArgumentParser(description="Retrieval tables over the frozen e0 r1 scores.")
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
