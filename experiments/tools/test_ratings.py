#!/usr/bin/env python3
"""Self-test of experiments/tools/make_rating_sheet.py and ratings_derive.py on synthetic answers and SYNTHETIC ratings
in a temporary directory. No real rating is written or read (decision D6 is open; ratings are the human's). Owner:
experiment-engineer.

    python3 -I experiments/tools/test_ratings.py

Sheet: 12 synthetic answers (q01-q12, even ones abstained). The sheet has no questionId, score, status or category
column; rows are shuffled by the seed and the build is deterministic; the key is refused inside the repository, also
when it is nested below directories that do not exist yet (repair 03), the sheet is refused inside a ratings/
directory, under docs/ and outside experiments/p16-answer-rating/ in a repository, and nothing is overwritten. Derivation, by hand: usefulness 4 for every
answered item and 2 for every abstained item gives means 4 and 2 (all equal, so no bootstrap interval) and 3 overall
with a bootstrap interval (n = 12); a re-rating that changes one usefulness by 1 gives exact agreement 9 of 10 and
within-one 10 of 10. A rating outside 1-5, a missing item and a key that differs from the meta are refused.
"""

import csv
import io
import json
import os
import sys
import unittest

sys.dont_write_bytecode = True  # no __pycache__ in the repository: the collector refuses an untracked file
HERE = os.path.dirname(os.path.realpath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import make_rating_sheet as ms  # noqa: E402
import p16common as c  # noqa: E402
import p16testkit as kit  # noqa: E402
import ratings_derive as rd  # noqa: E402


def sources(d):
    resp = [{"questionId": f"q{i:02d}", "httpStatus": 200, "bodyKind": "json",
             "body": {"answer": {"abstained": i % 2 == 0, "summary": f"summary {i}",
                                 "claims": [{"text": f"claim {i}", "verificationStatus": "VERIFIED"}]}}}
            for i in range(1, 13)]
    qs = {"questions": [{"questionId": f"q{i:02d}", "question": f"question {i}?"} for i in range(1, 13)]}
    rp, qp = os.path.join(d, "responses.jsonl"), os.path.join(d, "questions.json")
    kit.write(rp, kit.jsonl(resp))
    kit.write(qp, json.dumps(qs))
    return rp, qp


def ratings_csv(sheet_rows, override=None):
    buf = io.StringIO()
    w = csv.writer(buf, lineterminator="\n")
    w.writerow(ms.RATINGS_COLUMNS)
    for r in sheet_rows:
        ab = r["abstained"] == "yes"
        row = [r["item"], "2" if ab else "4", "3", "Y" if ab else "NA", "N", ""]
        if override and r["item"] in override:
            row = override[r["item"]](row)
        if row is not None:
            w.writerow(row)
    return buf.getvalue().encode()


class Sheet(unittest.TestCase):
    def setUp(self):
        self.tmp = kit.tmpdir()
        self.repo = kit.init_repo(os.path.join(self.tmp, "repo"))
        self.rp, self.qp = sources(self.tmp)
        self.sheet_dir = os.path.join(self.repo, "experiments", "p16-answer-rating")
        self.key_dir = os.path.join(self.tmp, "key")

    def test_sheet(self):
        meta = ms.make(self.rp, self.qp, 7, self.sheet_dir, self.key_dir)
        rows = kit.read_csv(os.path.join(self.sheet_dir, "rating-sheet-v1.csv"))
        self.assertEqual(list(rows[0].keys()), ["item", "question", "answerSummary", "claims", "abstained"])
        self.assertEqual(len(rows), 12)
        self.assertNotEqual([r["question"] for r in rows], [f"question {i}?" for i in range(1, 13)])
        self.assertEqual(meta["keySha256"], c.sha256_file(os.path.join(self.key_dir, "rating-key-v1.csv")))
        self.assertEqual(len(meta["rerateItems"]), 10)
        other = kit.tmpdir()
        meta2 = ms.make(self.rp, self.qp, 7, os.path.join(other, "s"), os.path.join(other, "k"))
        self.assertEqual((meta["sheetSha256"], meta["keySha256"]), (meta2["sheetSha256"], meta2["keySha256"]))
        with self.assertRaises(c.P16Error):
            ms.make(self.rp, self.qp, 7, self.sheet_dir, os.path.join(self.tmp, "key2"))  # would overwrite the sheet

    def test_nested_missing_key_dir_refused(self):
        # Neither new1 nor new2 exists: the repository probe walks up to the nearest existing ancestor (the repository
        # root), so the key is still refused and nothing is written anywhere.
        nested = os.path.join(self.repo, "new1", "new2")
        with self.assertRaises(c.P16Error) as cm:
            ms.make(self.rp, self.qp, 7, self.sheet_dir, nested)
        self.assertIn("outside the repository", str(cm.exception))
        self.assertFalse(os.path.exists(os.path.join(self.repo, "new1")))
        self.assertFalse(os.path.exists(self.sheet_dir))
        deep = os.path.join(self.repo, "experiments", "a", "b", "c")
        with self.assertRaises(c.P16Error):
            ms.make(self.rp, self.qp, 7, self.sheet_dir, deep)
        self.assertFalse(os.path.exists(os.path.join(self.repo, "experiments", "a")))

    def test_refusals(self):
        with self.assertRaises(c.P16Error):
            ms.make(self.rp, self.qp, 7, self.sheet_dir, os.path.join(self.repo, "keys"))
        with self.assertRaises(c.P16Error):  # the sheet only under experiments/p16-answer-rating/ inside a repository
            ms.make(self.rp, self.qp, 7, os.path.join(self.repo, "docs", "agent-runs", "x"), self.key_dir)
        with self.assertRaises(c.P16Error):
            ms.make(self.rp, self.qp, 7, os.path.join(self.repo, "modules", "x"), self.key_dir)
        with self.assertRaises(c.P16Error):
            ms.make(self.rp, self.qp, 7, os.path.join(self.sheet_dir, "ratings"), self.key_dir)
        raw = os.path.join(self.repo, "experiments", "x", "raw", "r1")
        os.makedirs(raw)
        with self.assertRaises(c.P16Error):
            ms.make(self.rp, self.qp, 7, raw, self.key_dir)


class Derive(unittest.TestCase):
    def build(self, override=None, tamper_key=False, rerate_change=True):
        tmp = kit.tmpdir()
        rp, qp = sources(tmp)
        sd, kd = os.path.join(tmp, "sheet"), os.path.join(tmp, "key")
        meta = ms.make(rp, qp, 7, sd, kd)
        rows = kit.read_csv(os.path.join(sd, "rating-sheet-v1.csv"))
        key = kit.read(os.path.join(kd, "rating-key-v1.csv")).encode()
        if tamper_key:
            key += b"R99,q99\n"
        rer_rows = [r for r in rows if r["item"] in meta["rerateItems"]]
        first = meta["rerateItems"][0]
        change = {first: lambda row: [row[0], str(int(row[1]) + 1), *row[2:]]} if rerate_change else None
        repo = kit.tmpdir()
        inputs = [("rating-sheet", "a/rating-sheet-v1.csv", kit.read(os.path.join(sd, "rating-sheet-v1.csv")).encode()),
                  ("rating-sheet-meta", "a/rating-sheet-v1.meta.json",
                   kit.read(os.path.join(sd, "rating-sheet-v1.meta.json")).encode()),
                  ("rating-key", "a/rating-key-v1.csv", key),
                  ("ratings", "a/ratings/XX-2026-12-01.csv", ratings_csv(rows, override)),
                  ("rerate", "a/ratings/XX-2026-12-02-rerate.csv", ratings_csv(rer_rows, change))]
        return kit.make_run(repo, "p16-answer-rating", "p16-answer-rating-r1", "offline-ratings",
                            {"inputs-verified.json": b"[]"}, inputs), rows

    def test_hand_values(self):
        raw, _ = self.build()
        out = rd.derive(raw)
        s = {(r["dimension"], r["group"]): r for r in kit.read_csv(os.path.join(out, "ratings_summary.csv"))}
        self.assertEqual((s[("usefulness", "answered")]["mean"], s[("usefulness", "answered")]["bootstrap_low"]), ("4", ""))
        self.assertEqual(s[("usefulness", "abstained")]["mean"], "2")
        self.assertEqual(s[("usefulness", "all")]["mean"], "3")
        self.assertNotEqual(s[("usefulness", "all")]["bootstrap_low"], "")
        cons = {(r["dimension"], r["agreement"]): r for r in kit.read_csv(os.path.join(out, "consistency.csv"))}
        self.assertEqual((cons[("usefulness", "exact")]["k"], cons[("usefulness", "within one point")]["k"]), ("9", "10"))
        flags = {r["measure"].split(" (")[0]: r for r in kit.read_csv(os.path.join(out, "flags.csv"))}
        self.assertEqual((flags["abstention appropriate"]["k"], flags["abstention appropriate"]["n"]), ("6", "6"))

    def test_refusals(self):
        raw, rows = self.build(override=None)
        bad_item = rows[0]["item"]
        for override in ({bad_item: lambda row: [row[0], "6", *row[2:]]}, {bad_item: lambda row: None}):
            raw, _ = self.build(override=override)
            with self.assertRaises(c.P16Error):
                rd.derive(raw)
        raw, _ = self.build(tamper_key=True)
        with self.assertRaises(c.P16Error):
            rd.derive(raw)


if __name__ == "__main__":
    unittest.main()
