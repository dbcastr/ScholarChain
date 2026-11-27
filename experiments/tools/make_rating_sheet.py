#!/usr/bin/env python3
"""Build the human rating sheet for the 33 e0 r1 answers (PLAN.md 5.4, rating-sheet-v1). Owner: experiment-engineer.
Standard library only. The human, never an agent, fills the ratings; decision D6 (whether to rate) is still open.

    python3 -I experiments/tools/make_rating_sheet.py \
        --responses experiments/e0-fused-retrieval/raw/e0-fused-retrieval-p15-10k-07-r1/responses.jsonl \
        --questions experiments/e0-fused-retrieval/raw/e0-fused-retrieval-p15-10k-07-r1/questions.json \
        --seed 20261127 --sheet-dir experiments/p16-answer-rating --key-dir <scratch directory outside the repo>

Writes, deterministically:
  <sheet-dir>/rating-sheet-v1.csv       item, question, answerSummary, claims (claim texts only, " || " separated),
                                        abstained. No questionId, no score, status, label or category. Rows are
                                        shuffled with the seed.
  <sheet-dir>/rating-sheet-v1.meta.json the sheet's and the key's sha256, the seed, the sha256 of both sources, the 10
                                        seeded items to re-rate at least 24 h later, the rubric anchors and the ratings
                                        file layout
  <key-dir>/rating-key-v1.csv           item -> questionId. Refused inside the repository: it stays outside until the
                                        human has committed the ratings, then is committed with them.
Refuses to write into any experiments/<id>/raw/ tree, any ratings/ directory (human only), docs/**, anywhere in a
repository except experiments/p16-answer-rating/ for the sheet (p16common.check_out_dir), a key directory inside a
repository even when its parents do not exist yet, or over an existing file.
"""

from __future__ import annotations

import argparse
import csv
import io
import json
import os
import random
import sys

sys.dont_write_bytecode = True  # no __pycache__ in the repository: the collector refuses an untracked file
HERE = os.path.dirname(os.path.realpath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import p16common as c  # noqa: E402

VERSION = "rating-sheet-v1"
SHEET_ROOT = "experiments/p16-answer-rating"
RERATE_ITEMS = 10
RUBRIC = {
    "usefulness": "1-5. 5 answers the question fully with the needed specifics; 4 answers it with minor gaps; 3 partly "
                  "answers it; 2 mostly fails to answer but gives something relevant; 1 does not help. For an "
                  "abstention: does it explain why and what to try next",
    "clarity": "1-5. 5 is clear and well organised, with identifiers and caveats easy to follow; 3 is understandable "
               "with effort; 1 is confusing or misleading in form. For an abstention: the message",
    "abstentionAppropriate": "Y, N or NA (NA when the system answered)",
    "factualConcern": "Y or N",
    "note": "free text",
}
RATINGS_COLUMNS = ["item", "usefulness", "clarity", "abstentionAppropriate", "factualConcern", "note"]


def build(responses, questions, seed):
    qtext = {q["questionId"]: q["question"] for q in questions["questions"]}
    rows = []
    for r in responses:
        b = r.get("body") if isinstance(r.get("body"), dict) else {}
        a = b.get("answer") or {}
        rows.append({"questionId": r["questionId"], "question": qtext[r["questionId"]],
                     "answerSummary": a.get("summary") or "(no answer body)",
                     "claims": " || ".join(x.get("text") or "" for x in a.get("claims") or []),
                     "abstained": "yes" if a.get("abstained") else "no"})
    rows.sort(key=lambda x: x["questionId"])
    random.Random(seed).shuffle(rows)
    width = len(str(len(rows)))
    for i, r in enumerate(rows, 1):
        r["item"] = f"R{i:0{width}d}"
    rerate = sorted(random.Random(seed + 1).sample([r["item"] for r in rows], min(RERATE_ITEMS, len(rows))))
    return rows, rerate


def to_csv(header, rows):
    buf = io.StringIO()
    w = csv.writer(buf, lineterminator="\n")
    w.writerow(header)
    w.writerows(rows)
    return buf.getvalue().encode("utf-8")


def make(responses_path, questions_path, seed, sheet_dir, key_dir):
    # The sheet: inside a repository only under experiments/p16-answer-rating/ (never ratings/, raw/ or docs/).
    c.check_out_dir(sheet_dir, allowed=(SHEET_ROOT,))
    # The key: outside every repository. enclosing_repos walks up to the nearest existing ancestor and also checks the
    # known repository, so a key directory nested several levels below a missing directory is still seen as inside.
    try:
        c.check_out_dir(key_dir, allowed=())
    except c.P16Error as e:
        raise c.P16Error(f"the key must be written outside the repository until the ratings are committed ({e})")
    with open(responses_path, encoding="utf-8") as f:
        responses = [json.loads(x) for x in f if x.strip()]
    questions = c.load_json(questions_path)
    rows, rerate = build(responses, questions, seed)
    sheet = to_csv(["item", "question", "answerSummary", "claims", "abstained"],
                   [[r["item"], r["question"], r["answerSummary"], r["claims"], r["abstained"]] for r in rows])
    key = to_csv(["item", "questionId"], [[r["item"], r["questionId"]] for r in sorted(rows, key=lambda x: x["item"])])
    meta = {"version": VERSION, "seed": seed, "items": len(rows), "sheetSha256": c.sha256_bytes(sheet),
            "keySha256": c.sha256_bytes(key), "rerateItems": rerate,
            "sources": {"responsesSha256": c.sha256_file(responses_path), "questionsSha256": c.sha256_file(questions_path)},
            "generator": {"path": "experiments/tools/make_rating_sheet.py", "sha256": c.sha256_file(__file__)},
            "rubric": RUBRIC, "ratingsFile": {"path": "experiments/p16-answer-rating/ratings/<initials>-<YYYY-MM-DD>.csv",
                                              "columns": RATINGS_COLUMNS, "filledBy": "the human only"},
            "rerateFile": {"path": "experiments/p16-answer-rating/ratings/<initials>-<YYYY-MM-DD>-rerate.csv",
                           "columns": RATINGS_COLUMNS, "rule": "the rerateItems only, at least 24 h after the first pass"}}
    targets = [(os.path.join(sheet_dir, "rating-sheet-v1.csv"), sheet),
               (os.path.join(sheet_dir, "rating-sheet-v1.meta.json"), c.canonical_json(meta).encode("utf-8")),
               (os.path.join(key_dir, "rating-key-v1.csv"), key)]
    for p, _ in targets:
        if os.path.lexists(p):
            raise c.P16Error(f"{p} already exists; the sheet is written once")
    os.makedirs(sheet_dir, exist_ok=True)
    os.makedirs(key_dir, exist_ok=True)
    for p, data in targets:
        with open(p, "wb") as f:
            f.write(data)
    return meta


def main(argv=None):
    ap = argparse.ArgumentParser(description="Build the e0 answer rating sheet (rating-sheet-v1).")
    ap.add_argument("--responses", required=True)
    ap.add_argument("--questions", required=True)
    ap.add_argument("--seed", type=int, required=True)
    ap.add_argument("--sheet-dir", required=True)
    ap.add_argument("--key-dir", required=True)
    a = ap.parse_args(argv)
    try:
        m = make(a.responses, a.questions, a.seed, a.sheet_dir, a.key_dir)
    except (c.P16Error, OSError, ValueError, KeyError) as e:
        print(f"REFUSED {type(e).__name__}: {e}", file=sys.stderr)
        return 3
    print(f"WROTE rating sheet ({m['items']} items, sheet sha256 {m['sheetSha256']}, key sha256 {m['keySha256']})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
