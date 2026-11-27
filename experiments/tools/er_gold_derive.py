#!/usr/bin/env python3
"""Phase 16 group 1 (entity resolution): derive tables from a p16-er-gold run. Owner: experiment-engineer. Standard
library only. Version er-gold-derive-v1 (PLAN.md 2.3, with repair 02's cluster rule and fixed census stratum).

    python3 -I experiments/tools/er_gold_derive.py experiments/p16-er-gold/raw/<run_id> [--out DIR]

Reads the run's raw er/pair-decisions.jsonl and er-evaluation-report.json (sha256-checked against run-record.json)
and the run's pinned inputs er-queue, er-labels and a-spark-run-report (re-verified). It joins the human labels with
the pair decisions INDEPENDENTLY of the harness (queue itemId = decision candidateId; a label counts only when it is
HUMAN, MATCH or NON_MATCH, its itemHash equals the queue item's, and neither side is synthetic), recomputes the
RESEARCHER confusion matrix, and REFUSES (exit 3) when it differs from the harness's metrics.RESEARCHER.overall.

Strata (labeling-instructions.md 99-105, fields that do not depend on any matcher output):
  non-obvious  a.ref.workId != b.ref.workId, or a.ref.source == b.ref.source (a census: every eligible item labelled)
  same-work    a.ref.workId == b.ref.workId and the sources differ (a hash-ordered prefix of the eligible items)
Weighted estimate: weight 1 for non-obvious items, eligible/labelled (329/202 on the Phase 15 set) for same-work items.
Bootstrap (repair 02): clusters are the same-work items' workId; 2,000 resamples (seed 20261127) draw that many
clusters with replacement and keep every decided item of each drawn work; the census stratum is held fixed. The
interval therefore reflects the same-work sampling only. Proportions also get Wilson and Clopper-Pearson, labelled
"assumes independent pairs". Definitions follow the harness (Metrics.slice): precision = TP/(TP+FP), recall = TP/gold
MATCH, F1, coverage = (ACCEPTED+REJECTED)/n, unresolved = UNRESOLVED/n, conflict = CONFLICT/n; a zero denominator is
null, never 0 or 1.

Outputs (default experiments/p16-evaluation/derived/<run_id>/): er_confusion.csv, er_by_stratum.csv, er_by_path.csv,
er_intervals.csv, er_10k_coverage.csv, summary.md, derived-manifest.json.
"""

from __future__ import annotations

import argparse
import collections
import json
import os
import random
import sys

sys.dont_write_bytecode = True  # no __pycache__ in the repository: the collector refuses an untracked file
HERE = os.path.dirname(os.path.realpath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import p16common as c  # noqa: E402

VERSION = "er-gold-derive-v1"
OUTCOMES = ("ACCEPTED", "REJECTED", "UNRESOLVED", "CONFLICT")
GOLD = ("MATCH", "NON_MATCH")


def read_jsonl(path):
    with open(path, encoding="utf-8") as f:
        return [json.loads(x) for x in f if x.strip()]


def stratum(item):
    a, b = item["a"]["ref"], item["b"]["ref"]
    return "non-obvious" if a.get("workId") != b.get("workId") or a.get("source") == b.get("source") else "same-work"


def synthetic(item):
    return bool(item["a"].get("syntheticSourceRecord") or item["b"].get("syntheticSourceRecord"))


def join(queue, labels, decisions):
    """[(itemId, gold, outcome, matchPath, stratum, workId)] for the eligible decided labels, plus counts."""
    q = {i["itemId"]: i for i in queue}
    d = {x["candidateId"]: x for x in decisions}
    rows, counts = [], collections.Counter()
    seen = set()
    for lab in labels:
        iid = lab.get("itemId")
        item = q.get(iid)
        if item is None or lab.get("itemHash") != item.get("itemHash"):
            counts["labelNotInQueueOrHashMismatch"] += 1
            continue
        if iid in seen:
            counts["duplicateLabel"] += 1
            continue
        seen.add(iid)
        if lab.get("labelSource") != "HUMAN":
            counts["notHuman"] += 1
            continue
        if synthetic(item):
            counts["synthetic"] += 1
            continue
        if lab.get("label") == "AMBIGUOUS":
            counts["ambiguous"] += 1
            continue
        if lab.get("label") not in GOLD or item.get("entityKind") != "RESEARCHER":
            counts["otherLabelOrKind"] += 1
            continue
        dec = d.get(iid)
        if dec is None:
            counts["noDecision"] += 1
            continue
        rows.append((iid, lab["label"], dec["outcome"], dec.get("matchPath"), stratum(item), item["a"]["ref"].get("workId")))
    return rows, counts


def confusion(rows, weights=None):
    m = {g: {o: 0.0 for o in OUTCOMES} for g in GOLD}
    for r in rows:
        m[r[1]][r[2]] += 1.0 if weights is None else weights[r[4]]
    return m


def metrics_of(m):
    tp, fp = m["MATCH"]["ACCEPTED"], m["NON_MATCH"]["ACCEPTED"]
    gm = sum(m["MATCH"].values())
    n = gm + sum(m["NON_MATCH"].values())

    def ratio(a, b):
        return None if b == 0 else a / b
    p, r = ratio(tp, tp + fp), ratio(tp, gm)
    f1 = None if p is None or r is None or p + r == 0 else 2 * p * r / (p + r)
    acc = m["MATCH"]["ACCEPTED"] + m["NON_MATCH"]["ACCEPTED"]
    rej = m["MATCH"]["REJECTED"] + m["NON_MATCH"]["REJECTED"]
    unr = m["MATCH"]["UNRESOLVED"] + m["NON_MATCH"]["UNRESOLVED"]
    con = m["MATCH"]["CONFLICT"] + m["NON_MATCH"]["CONFLICT"]
    return {"n": n, "tp": tp, "fp": fp, "goldMatches": gm, "precision": p, "recall": r, "f1": f1,
            "coverage": ratio(acc + rej, n), "unresolvedRate": ratio(unr, n), "conflictRate": ratio(con, n)}


def cluster_bootstrap(rows, weights, seed=c.P16_SEED, resamples=c.BOOTSTRAP_RESAMPLES):
    """{metric: (low, high) or None}: same-work clusters (workId) resampled, census fixed (PLAN.md 2.3, repair 02)."""
    census = [r for r in rows if r[4] == "non-obvious"]
    clusters = collections.defaultdict(list)
    for r in rows:
        if r[4] == "same-work":
            clusters[r[5]].append(r)
    keys = sorted(clusters)
    rng = random.Random(seed)
    stats = collections.defaultdict(list)
    for _ in range(resamples):
        sample = list(census)
        for _k in range(len(keys)):
            sample.extend(clusters[keys[rng.randrange(len(keys))]])
        mm = metrics_of(confusion(sample, weights))
        for k in ("precision", "recall", "f1", "coverage", "unresolvedRate"):
            if mm[k] is not None:
                stats[k].append(mm[k])
    out = {}
    for k in ("precision", "recall", "f1", "coverage", "unresolvedRate"):
        vs = sorted(stats[k])
        if len(vs) < resamples * 0.9 or len(set(vs)) == 1:
            out[k] = None  # degenerate (every resample equal) or undefined too often: not reported
        else:
            out[k] = (vs[int(0.025 * len(vs))], vs[int(0.975 * len(vs) + 0.999999) - 1])
    return out, len(keys)


def harness_confusion(report):
    overall = ((report.get("metrics") or {}).get("RESEARCHER") or {}).get("overall") or {}
    cm = overall.get("confusionMatrix") or {}
    return {g: {o: float((cm.get(g) or {}).get(o, 0)) for o in OUTCOMES} for g in GOLD}, overall


def derive(raw_dir, out_dir=None):
    rec, files = c.load_run(raw_dir)
    if rec.get("kind") != "offline-er-gold":
        raise c.P16Error(f"run kind {rec.get('kind')} is not offline-er-gold")
    repo, _exp, run_id = c.locate_raw(raw_dir)
    out_dir = out_dir or c.default_out(repo, run_id)
    c.check_out_dir(out_dir)
    for need in ("er/pair-decisions.jsonl", "er-evaluation-report.json"):
        if need not in files:
            raise c.P16Error(f"run {run_id} has no {need} (status {rec.get('status')}); nothing to derive")
    inp = c.run_inputs(rec, repo)
    queue = read_jsonl(inp["er-queue"])
    labels = read_jsonl(inp["er-labels"])
    decisions = read_jsonl(files["er/pair-decisions.jsonl"]["abs"])
    report = c.load_json(files["er-evaluation-report.json"]["abs"])
    rows, counts = join(queue, labels, decisions)
    mine = confusion(rows)
    theirs, overall = harness_confusion(report)
    if mine != theirs:
        raise c.P16Error(f"independent confusion matrix {mine} differs from the harness {theirs}")

    eligible = [i for i in queue if not synthetic(i) and i.get("entityKind") == "RESEARCHER"]
    pop = collections.Counter(stratum(i) for i in eligible)
    labelled_ids = {lab.get("itemId") for lab in labels}
    labelled = collections.Counter(stratum(i) for i in eligible if i["itemId"] in labelled_ids)
    if labelled["non-obvious"] != pop["non-obvious"]:
        raise c.P16Error(f"the non-obvious stratum is not a census ({labelled['non-obvious']} of {pop['non-obvious']} "
                         "labelled); the pre-registered weighting does not apply")
    weights = {"non-obvious": 1.0, "same-work": pop["same-work"] / labelled["same-work"] if labelled["same-work"] else 0}

    out = c.Outputs()
    conf_rows = []
    scopes = [("all (unweighted)", rows), ("non-obvious", [r for r in rows if r[4] == "non-obvious"]),
              ("same-work", [r for r in rows if r[4] == "same-work"])]
    for name, rs in scopes:
        m = confusion(rs)
        for g in GOLD:
            for o in OUTCOMES:
                conf_rows.append([name, g, o, int(m[g][o])])
    out.csv("er_confusion.csv", ["scope", "gold", "predicted", "count"], conf_rows)

    strat_rows = []
    for name, rs in scopes:
        mm = metrics_of(confusion(rs))
        pp = c.proportion_cells(int(mm["tp"]), int(mm["tp"] + mm["fp"]))
        rr = c.proportion_cells(int(mm["tp"]), int(mm["goldMatches"]))
        strat_rows.append([name, int(mm["n"]), int(mm["tp"]), int(mm["fp"]), int(mm["goldMatches"]), mm["precision"],
                           pp["wilsonLow"], pp["wilsonHigh"], pp["cpLow"], pp["cpHigh"], mm["recall"], rr["wilsonLow"],
                           rr["wilsonHigh"], rr["cpLow"], rr["cpHigh"], mm["f1"], mm["coverage"], mm["unresolvedRate"],
                           mm["conflictRate"], pp["descriptive"] or rr["descriptive"],
                           pop.get(name), labelled.get(name)])
    out.csv("er_by_stratum.csv", ["scope", "n_decided", "tp", "fp", "gold_matches", "precision", "precision_wilson_low",
                                  "precision_wilson_high", "precision_cp_low", "precision_cp_high", "recall",
                                  "recall_wilson_low", "recall_wilson_high", "recall_cp_low", "recall_cp_high", "f1",
                                  "coverage", "unresolved_rate", "conflict_rate", "descriptive_n_below_10",
                                  "eligible_in_queue", "labelled_incl_ambiguous"], strat_rows)

    by_path = report.get("metrics", {}).get("RESEARCHER", {}).get("byMatchPath") or {}
    path_rows = []
    for path in sorted({r[3] for r in rows} | set(by_path)):
        rs = [r for r in rows if r[3] == path]
        mm = metrics_of(confusion(rs))
        h = by_path.get(path) or {}
        suff = next((v for k, v in sorted(h.items()) if "ufficien" in k), None)
        path_rows.append([path, int(mm["n"]), int(mm["tp"]), int(mm["fp"]), mm["precision"], mm["recall"], mm["f1"],
                          mm["coverage"], json.dumps(suff, sort_keys=True) if isinstance(suff, (dict, list)) else suff,
                          mm["n"] < 10])
    path_rows.append(["LLM", 0, 0, 0, None, None, None, None, "NOT-FEASIBLE: no LLM adjudicator exists "
                      "(ResolveCli accepts none or fake only)", True])
    out.csv("er_by_path.csv", ["match_path", "n", "tp", "fp", "precision", "recall", "f1", "coverage",
                               "harness_sufficiency", "descriptive_n_below_10"], path_rows)

    unweighted = metrics_of(mine)
    weighted = metrics_of(confusion(rows, weights))
    boot, n_clusters = cluster_bootstrap(rows, weights)
    iv = []
    for k in ("precision", "recall", "f1", "coverage", "unresolvedRate"):
        iv.append(["unweighted (harness definition)", k, unweighted[k], None, None, "point estimate; see er_by_stratum "
                   "for Wilson and Clopper-Pearson (assumes independent pairs)"])
        b = boot[k]
        iv.append(["weighted (same-work x %.6g)" % weights["same-work"], k, weighted[k], b[0] if b else None,
                   b[1] if b else None, "same-work cluster bootstrap (workId), census fixed, 2000 resamples, seed "
                   f"{c.P16_SEED}" if b else "bootstrap degenerate or undefined: not reported"])
    out.csv("er_intervals.csv", ["estimate", "metric", "value", "low", "high", "method"], iv)

    spark = c.load_json(inp["a-spark-run-report"])
    ct = spark.get("counters") or {}
    res, unres = ct.get("resolvedMentionToResearcherLinks"), ct.get("unresolvedAuthorMentions")
    cov_rows = [["resolvedMentionToResearcherLinks", res], ["unresolvedAuthorMentions", unres],
                ["mentionCoverage", res / (res + unres) if isinstance(res, int) and isinstance(unres, int) and res + unres
                 else None],
                ["unresolvedShare", unres / (res + unres) if isinstance(res, int) and isinstance(unres, int) and res + unres
                 else None],
                ["canonicalResearchers", ct.get("canonicalResearchers")],
                ["researchersWithoutMetricsInAnyWindow", ct.get("researchersWithoutMetricsInAnyWindow")],
                ["perPathCountsAt10K", None]]
    out.csv("er_10k_coverage.csv", ["measure", "value"], cov_rows)

    md = [f"# Entity resolution on the gold set ({VERSION}), run {run_id}\n",
          f"Run status {rec.get('status')}; adjudicator {rec['manifest']['content']['parameters'].get('adjudicator')}. "
          "Measured values only.\n",
          f"Independent join: {len(rows)} eligible decided pairs; excluded {dict(sorted(counts.items()))}. The confusion "
          "matrix equals the harness's (checked).\n",
          f"Strata: non-obvious {pop['non-obvious']} eligible (census), same-work {labelled['same-work']} of "
          f"{pop['same-work']} labelled; weight {weights['same-work']:.6g}; {n_clusters} same-work clusters.\n",
          c.md_table(["scope", "n", "precision", "recall", "f1", "coverage", "unresolved"],
                     [[r[0], r[1], r[5], r[10], r[15], r[16], r[17]] for r in strat_rows]),
          "\nRecall is conditional on blocking (only blocked pairs are in the queue): an upper bound on end-to-end "
          "recall. Per-path counts at 10K are NOT-FEASIBLE offline (the ER run report was in S3). LLM path n = 0.\n",
          f"Harness mode {report.get('mode')}; harness overall precision {overall.get('precision')}, recall "
          f"{overall.get('recall')}.\n"]
    out.text("summary.md", "\n".join(md))
    rec_sha = c.sha256_file(os.path.join(os.path.realpath(raw_dir), "run-record.json"))
    used = [{"path": v["path"], "sha256": v["sha256"]} for k, v in files.items()
            if k in ("er/pair-decisions.jsonl", "er-evaluation-report.json")]
    used += [{"path": i["path"], "sha256": i["sha256"]} for i in rec["inputs"]
             if i["id"] in ("er-queue", "er-labels", "a-spark-run-report")]
    out.json("derived-manifest.json", c.derived_manifest(out, [__file__, os.path.join(HERE, "p16common.py")], VERSION,
                                                         raw_dir, rec_sha, used,
                                                         {"seed": c.P16_SEED, "resamples": c.BOOTSTRAP_RESAMPLES,
                                                          "sameWorkWeight": weights["same-work"]}))
    return out.write(out_dir)


def main(argv=None):
    ap = argparse.ArgumentParser(description="Derive ER gold tables from a p16-er-gold run.")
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
