#!/usr/bin/env python3
"""Derive the human answer ratings (PLAN.md 5.4). Owner: experiment-engineer. Standard library only. Version
ratings-derive-v1. Decision D6 (whether the human rates) is still open; this tool exists so the derivation is fixed
before any rating is seen.

    python3 -I experiments/tools/ratings_derive.py experiments/p16-answer-rating/raw/<run_id> [--out DIR]

The p16-answer-rating run (kind offline-ratings) records its verified inputs only:
  rating-sheet, rating-sheet-meta   experiments/p16-answer-rating/rating-sheet-v1.csv and .meta.json
  rating-key                        rating-key-v1.csv (committed with the ratings, after them)
  ratings                           the human's experiments/p16-answer-rating/ratings/<initials>-<date>.csv
  rerate (optional)                 the human's re-rating of the meta's rerateItems, at least 24 h later
Checks (a failure refuses, exit 3): the sheet's and the key's sha256 equal the meta; the ratings cover exactly the
sheet's items, once each; usefulness and clarity are integers 1-5, abstentionAppropriate Y/N/NA, factualConcern Y/N;
the re-rating covers exactly the rerateItems. It records the commit that last changed the ratings file (the human's).
Outputs (default experiments/p16-evaluation/derived/<run_id>/): ratings_distribution.csv, ratings_summary.csv (all,
answered and abstained separately: n, median, mean, bootstrap 95 % interval over items when n >= 10 and not all
equal), flags.csv (abstentionAppropriate and factualConcern as k of n with Clopper-Pearson), consistency.csv (exact and
within-one agreement, k of 10 with Clopper-Pearson; no weighted kappa), per_item.csv (joined through the key),
summary.md, derived-manifest.json. Ratings are reported next to, never combined with, automatic metrics.
"""

from __future__ import annotations

import argparse
import collections
import csv
import os
import statistics
import subprocess
import sys

sys.dont_write_bytecode = True  # no __pycache__ in the repository: the collector refuses an untracked file
HERE = os.path.dirname(os.path.realpath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import p16common as c  # noqa: E402

VERSION = "ratings-derive-v1"
DIMS = ("usefulness", "clarity")


def read_csv(path):
    with open(path, encoding="utf-8", newline="") as f:
        return list(csv.DictReader(f))


def validate(rows, items, label):
    seen = [r.get("item") for r in rows]
    if sorted(seen) != sorted(items) or len(set(seen)) != len(seen):
        raise c.P16Error(f"{label} must rate exactly the items {sorted(items)} once each")
    for r in rows:
        for d in DIMS:
            if r.get(d) not in {"1", "2", "3", "4", "5"}:
                raise c.P16Error(f"{label} item {r['item']}: {d} must be an integer 1-5 (found {r.get(d)!r})")
        if r.get("abstentionAppropriate") not in ("Y", "N", "NA"):
            raise c.P16Error(f"{label} item {r['item']}: abstentionAppropriate must be Y, N or NA")
        if r.get("factualConcern") not in ("Y", "N"):
            raise c.P16Error(f"{label} item {r['item']}: factualConcern must be Y or N")
    return {r["item"]: r for r in rows}


def summary_row(dim, group, vals):
    b = c.bootstrap_mean(vals)
    return [dim, group, len(vals), statistics.median(vals) if vals else None,
            (sum(vals) / len(vals)) if vals else None, b[0] if b else None, b[1] if b else None, len(vals) < 10]


def derive(raw_dir, out_dir=None):
    rec, _files = c.load_run(raw_dir)
    if rec.get("kind") != "offline-ratings":
        raise c.P16Error(f"run kind {rec.get('kind')} is not offline-ratings")
    repo, _exp, run_id = c.locate_raw(raw_dir)
    out_dir = out_dir or c.default_out(repo, run_id)
    c.check_out_dir(out_dir)
    inp = c.run_inputs(rec, repo)
    meta = c.load_json(inp["rating-sheet-meta"])
    if c.sha256_file(inp["rating-sheet"]) != meta["sheetSha256"]:
        raise c.P16Error("the rating sheet differs from its meta sheetSha256")
    if c.sha256_file(inp["rating-key"]) != meta["keySha256"]:
        raise c.P16Error("the rating key differs from the meta keySha256")
    sheet = {r["item"]: r for r in read_csv(inp["rating-sheet"])}
    key = {r["item"]: r["questionId"] for r in read_csv(inp["rating-key"])}
    if set(key) != set(sheet):
        raise c.P16Error("the key and the sheet list different items")
    ratings = validate(read_csv(inp["ratings"]), list(sheet), "ratings")
    rerate = validate(read_csv(inp["rerate"]), meta["rerateItems"], "re-rating") if "rerate" in inp else None
    rrel = next(i["path"] for i in rec["inputs"] if i["id"] == "ratings")
    p = subprocess.run(["git", "-C", repo, "log", "-1", "--format=%H", "--", rrel], capture_output=True)
    ratings_commit = p.stdout.decode().strip() or None
    out = c.Outputs()
    dist = []
    for d in DIMS:
        cnt = collections.Counter(int(r[d]) for r in ratings.values())
        dist += [[d, v, cnt[v]] for v in range(1, 6)]
    out.csv("ratings_distribution.csv", ["dimension", "value", "count"], dist)
    groups = {"all": list(sheet), "answered": [i for i in sheet if sheet[i]["abstained"] == "no"],
              "abstained": [i for i in sheet if sheet[i]["abstained"] == "yes"]}
    summ = [summary_row(d, g, [int(ratings[i][d]) for i in items]) for d in DIMS for g, items in groups.items()]
    out.csv("ratings_summary.csv", ["dimension", "group", "n", "median", "mean", "bootstrap_low", "bootstrap_high",
                                    "descriptive"], summ)
    flags = []
    ab = [ratings[i]["abstentionAppropriate"] for i in groups["abstained"]]
    for label, k, n in (("abstention appropriate (abstained items, Y / Y+N)", ab.count("Y"), ab.count("Y") + ab.count("N")),
                        ("factual concern (all items)", sum(1 for r in ratings.values() if r["factualConcern"] == "Y"),
                         len(ratings))):
        pc = c.proportion_cells(k, n)
        flags.append([label, k, n, pc["value"], pc["cpLow"], pc["cpHigh"]])
    out.csv("flags.csv", ["measure", "k", "n", "value", "cp_low", "cp_high"], flags)
    cons = []
    if rerate:
        for d in DIMS:
            pairs = [(int(ratings[i][d]), int(rerate[i][d])) for i in meta["rerateItems"]]
            for label, k in (("exact", sum(a == b for a, b in pairs)), ("within one point", sum(abs(a - b) <= 1 for a, b in pairs))):
                pc = c.proportion_cells(k, len(pairs))
                cons.append([d, label, k, len(pairs), pc["cpLow"], pc["cpHigh"]])
    out.csv("consistency.csv", ["dimension", "agreement", "k", "n", "cp_low", "cp_high"], cons)
    out.csv("per_item.csv", ["item", "questionId", "abstained", "usefulness", "clarity", "abstentionAppropriate",
                             "factualConcern"],
            [[i, key[i], sheet[i]["abstained"], ratings[i]["usefulness"], ratings[i]["clarity"],
              ratings[i]["abstentionAppropriate"], ratings[i]["factualConcern"]] for i in sorted(sheet)])
    md = [f"# Human answer ratings ({VERSION}), run {run_id}\n",
          f"One rater, not blind (PLAN.md 5.5). Ratings file commit {ratings_commit}. Re-rating present: {bool(rerate)}.\n",
          c.md_table(["dimension", "group", "n", "median", "mean"], [[r[0], r[1], r[2], r[3], r[4]] for r in summ])]
    out.text("summary.md", "\n".join(md))
    rec_sha = c.sha256_file(os.path.join(os.path.realpath(raw_dir), "run-record.json"))
    out.json("derived-manifest.json", c.derived_manifest(out, [__file__, os.path.join(HERE, "p16common.py")], VERSION,
                                                         raw_dir, rec_sha,
                                                         [{"path": i["path"], "sha256": i["sha256"]} for i in rec["inputs"]],
                                                         {"ratingsCommit": ratings_commit}))
    return out.write(out_dir)


def main(argv=None):
    ap = argparse.ArgumentParser(description="Derive the human answer ratings.")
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
