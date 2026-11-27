#!/usr/bin/env python3
"""Self-test of experiments/tools/er_gold_derive.py on a synthetic gold set in a temporary directory. Owner:
experiment-engineer.

    python3 -I experiments/tools/test_er_gold_derive.py

Synthetic queue: census stratum n1 (different works, NON_MATCH -> REJECTED) and n2 (same source, MATCH -> ACCEPTED);
same-work stratum of 5 eligible items, 4 labelled: s1 MATCH -> ACCEPTED and s2 MATCH -> UNRESOLVED (work W1), s3
AMBIGUOUS (W2, excluded), s5 MATCH -> ACCEPTED (W3); s4 unlabelled; one synthetic item labelled (excluded). By hand:
unweighted TP 3, FP 0, gold MATCH 4: precision 1, recall 0.75; weight 5/4, so weighted TP 1 + 2.5 = 3.5, gold MATCH
1 + 3.75 = 4.75, recall 3.5/4.75; coverage weighted (1 + 1 + 2.5)/(2 + 3.75) . The bootstrap resamples clusters W1 and
W3 only (census fixed): precision stays 1 in every resample (degenerate, not reported), recall varies. A harness report
that disagrees with the independent join is refused.
"""

import json
import os
import sys
import unittest

sys.dont_write_bytecode = True  # no __pycache__ in the repository: the collector refuses an untracked file
HERE = os.path.dirname(os.path.realpath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import er_gold_derive as e  # noqa: E402
import p16common as c  # noqa: E402
import p16testkit as kit  # noqa: E402


def item(iid, wa, sa, wb, sb, synthetic=False):
    def side(w, s):
        return {"ref": {"workId": w, "source": s}, "syntheticSourceRecord": synthetic}
    return {"itemId": iid, "itemHash": "sha256:" + iid, "entityKind": "RESEARCHER", "a": side(wa, sa), "b": side(wb, sb)}


QUEUE = [item("n1", "W8", "dblp", "W9", "crossref"), item("n2", "W7", "dblp", "W7", "dblp"),
         item("s1", "W1", "dblp", "W1", "crossref"), item("s2", "W1", "crossref", "W1", "openalex"),
         item("s3", "W2", "dblp", "W2", "openalex"), item("s4", "W4", "dblp", "W4", "openalex"),
         item("s5", "W3", "dblp", "W3", "crossref"), item("x1", "W5", "dblp", "W5", "crossref", synthetic=True)]
LABELS = {"n1": "NON_MATCH", "n2": "MATCH", "s1": "MATCH", "s2": "MATCH", "s3": "AMBIGUOUS", "s5": "MATCH", "x1": "MATCH"}
OUTCOMES = {"n1": "REJECTED", "n2": "ACCEPTED", "s1": "ACCEPTED", "s2": "UNRESOLVED", "s3": "ACCEPTED", "s4": "ACCEPTED",
            "s5": "ACCEPTED", "x1": "ACCEPTED"}
PATHS = {"n1": "PROBABILISTIC", "n2": "EXACT_ID"}


def report(match_row):
    return {"mode": "GOLD", "metrics": {"RESEARCHER": {"overall": {
        "precision": 1.0, "recall": 0.75, "confusionMatrix": {
            "MATCH": match_row, "NON_MATCH": {"ACCEPTED": 0, "REJECTED": 1, "UNRESOLVED": 0, "CONFLICT": 0}}},
        "byMatchPath": {"DETERMINISTIC_BIBLIOGRAPHIC": {"n": 3, "sufficiency": "INSUFFICIENT_FOR_GOLD"}}}}}


GOOD = {"ACCEPTED": 3, "REJECTED": 0, "UNRESOLVED": 1, "CONFLICT": 0}


def make(match_row=GOOD):
    repo = kit.tmpdir()
    labels = [{"itemId": k, "itemHash": "sha256:" + k, "label": v, "labelSource": "HUMAN"} for k, v in LABELS.items()]
    decisions = [{"candidateId": k, "outcome": v, "matchPath": PATHS.get(k, "DETERMINISTIC_BIBLIOGRAPHIC")}
                 for k, v in OUTCOMES.items()]
    spark = {"counters": {"resolvedMentionToResearcherLinks": 90, "unresolvedAuthorMentions": 10,
                          "canonicalResearchers": 50, "researchersWithoutMetricsInAnyWindow": 5}}
    raw = kit.make_run(repo, "p16-er-gold", "p16-er-gold-r1", "offline-er-gold",
                       {"er/pair-decisions.jsonl": kit.jsonl(decisions),
                        "er-evaluation-report.json": json.dumps(report(match_row)).encode()},
                       [("er-queue", "q/queue.jsonl", kit.jsonl(QUEUE)), ("er-labels", "q/labels.jsonl", kit.jsonl(labels)),
                        ("a-spark-run-report", "a/spark.json", json.dumps(spark).encode())],
                       {"adjudicator": "none"})
    return raw


class ErGold(unittest.TestCase):
    def test_hand_values(self):
        raw = make()
        before = kit.raw_snapshot(raw)
        out = e.derive(raw)
        strata = {r["scope"]: r for r in kit.read_csv(os.path.join(out, "er_by_stratum.csv"))}
        allr = strata["all (unweighted)"]
        self.assertEqual((allr["tp"], allr["fp"], allr["gold_matches"], allr["precision"], allr["recall"]),
                         ("3", "0", "4", "1", "0.75"))
        self.assertEqual(strata["same-work"]["eligible_in_queue"], "5")
        self.assertEqual(strata["same-work"]["labelled_incl_ambiguous"], "4")
        iv = {(r["estimate"].split(" ")[0], r["metric"]): r for r in kit.read_csv(os.path.join(out, "er_intervals.csv"))}
        self.assertAlmostEqual(float(iv[("weighted", "recall")]["value"]), 3.5 / 4.75, places=6)
        self.assertAlmostEqual(float(iv[("weighted", "coverage")]["value"]), 4.5 / 5.75, places=6)
        self.assertEqual(iv[("weighted", "precision")]["low"], "")
        lo, hi = float(iv[("weighted", "recall")]["low"]), float(iv[("weighted", "recall")]["high"])
        self.assertTrue(0 <= lo < hi <= 1)
        cov = {r["measure"]: r["value"] for r in kit.read_csv(os.path.join(out, "er_10k_coverage.csv"))}
        self.assertEqual((cov["mentionCoverage"], cov["unresolvedShare"]), ("0.9", "0.1"))
        paths = {r["match_path"]: r for r in kit.read_csv(os.path.join(out, "er_by_path.csv"))}
        self.assertEqual(paths["LLM"]["n"], "0")
        self.assertEqual(paths["DETERMINISTIC_BIBLIOGRAPHIC"]["harness_sufficiency"], "INSUFFICIENT_FOR_GOLD")
        self.assertEqual(before, kit.raw_snapshot(raw))

    def test_cluster_bootstrap_holds_census(self):
        rows = [("n1", "NON_MATCH", "ACCEPTED", "P", "non-obvious", "W8"), ("s1", "MATCH", "ACCEPTED", "P", "same-work", "W1")]
        boot, n = e.cluster_bootstrap(rows, {"non-obvious": 1.0, "same-work": 2.0}, resamples=200)
        self.assertEqual(n, 1)
        self.assertIsNone(boot["precision"])  # one cluster: every resample equal, census fixed

    def test_refuses_harness_mismatch(self):
        raw = make({"ACCEPTED": 2, "REJECTED": 1, "UNRESOLVED": 1, "CONFLICT": 0})
        with self.assertRaises(c.P16Error):
            e.derive(raw)


if __name__ == "__main__":
    unittest.main()
