#!/usr/bin/env python3
"""Self-test of experiments/tools/answer_audit.py (rules answer-audit-v3) and retrieval_tables.py on synthetic e0-shaped
inputs in a temporary directory. Owner: experiment-engineer.

    python3 -I experiments/tools/test_answer_audit.py

Answer audit, by hand: q01's seven claims give AGREES 2 (a rank token, a year range and an exact metric value; a value
printed rounded to 2 decimals), DISAGREES 2 (a number no cited metric field explains; an ID absent from the export),
NOT_AUDITED 1 (UNSUPPORTED), NOT_AUDITABLE 2 (a number with no METRIC_RECORD cited; "Ranks 3 in 2015-2026" citing a
TEXT_CHUNK, where no ID and no metric value is compared): independent contradiction 2 of 4, system claim support 6 of 7.
Abstention over the non-probe questions q01 (expected no, answered), q02 (expected yes, abstained), q03 and q14
(expected no, abstained): precision 1 of 3, recall 1 of 1. Primary reasons: the abstention-reason-v1 code wins over an
earlier stage issue (q03 OUTPUT_VIOLATIONS then OUTPUT_INVALID: synthesis failure; q14 INVALID_REQUEST then
NO_EVIDENCE: not found), a lone NO_RANKING is not found, MODEL_ABSTAINED is its own group, and an unknown code is
"other" and listed in summary.md. pathCorrect: q20 True with no GRAPH_PATH item (no path checked), q21 False, q22 True
with one GRAPH_PATH item: 2 of 3, one path fact validated. The probe q11 is excluded from the 2x2. A PUBLICATION item
lists a researcher without an AUTHORED edge (invalid). Retrieval
tables: proportions as k of n, a continuous mean with n >= 10 gets a bootstrap interval, one with n < 10 does not, and
the identity stratification is labelled exploratory.
Repair 04 addition: every SEMANTIC_* code of the rag source, and an unknown SEMANTIC_ code through the ^SEMANTIC_
prefix rule, is "semantic retrieval", never "other".
Repair 07 addition (answer-audit-v4): the bootstrap interval of "mean claim support per answer" is in bootstrap_low and
bootstrap_high, never under a Wilson or Clopper-Pearson name, and summary.md shows the same values under the same names.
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

import answer_audit as a  # noqa: E402
import p16common as c  # noqa: E402
import p16testkit as kit  # noqa: E402
import retrieval_tables as rt  # noqa: E402

R0, R1 = "orcid:0000-0000-0000-0001", "orcid:0000-0000-0000-0002"
FACT = {"researcherId": R0, "window": {"startYear": 2015, "endYear": 2026}, "publicationCount": 69,
        "distinctCoauthorCount": 228, "averageCoauthorsPerPaper": 3.449275362318841}


def ev(eid, t, content=None, qid="q01", **kw):
    return {"questionId": qid, "httpStatus": 200, "bodyKind": "json",
            "body": dict({"evidenceId": eid, "evidenceType": t, "content": content,
                          "window": {"startYear": 2015, "endYear": 2026}}, **kw)}


def resp(qid, abstained, claims=()):
    return {"questionId": qid, "httpStatus": 200, "bodyKind": "json",
            "body": {"answer": {"abstained": abstained, "summary": "s", "claims": list(claims)}}}


def claim(cid, text, status="VERIFIED", evidence=("ev1",)):
    return {"claimId": cid, "text": text, "verificationStatus": status, "evidenceIds": list(evidence)}


def explain(qid, *codes):
    return {"questionId": qid, "httpStatus": 200, "bodyKind": "json",
            "body": {"issues": [{"stage": "s", "code": cd} for cd in codes]}}


def build():
    repo = kit.tmpdir()
    claims = [claim("c1", f"{R0} ranks 1 with 228 distinct coauthors in 2015-2026."),
              claim("c2", f"{R0} has 3.45 coauthors per paper."),
              claim("c3", f"{R0} published 70 works."),
              claim("c4", "orcid:0000-0000-0000-0009 has 69 works."),
              claim("c5", "Something unsupported.", status="UNSUPPORTED"),
              claim("c6", "There are 5 communities.", evidence=()),
              claim("c7", "Ranks 3 in 2015-2026.", evidence=("ev4",))]
    responses = [resp("q01", False, claims), resp("q02", True), resp("q03", True), resp("q14", True), resp("q11", True),
                 resp("q04", True), resp("q05", True), resp("q06", True)]
    explains = [explain("q01"), explain("q02", "IDENTITY_UNRESOLVED"),
                explain("q03", "OUTPUT_VIOLATIONS", "OUTPUT_VIOLATIONS", "OUTPUT_INVALID"),
                explain("q14", "INVALID_REQUEST", "NO_EVIDENCE"), explain("q11", "UNPARSED_RESEARCHER_NAME"),
                explain("q04", "NO_RANKING"), explain("q05", "MODEL_ABSTAINED"), explain("q06", "WEIRD_CODE")]
    evidence = [ev("ev1", "METRIC_RECORD", json.dumps(FACT)),
                ev("ev2", "METRIC_RECORD", json.dumps(dict(FACT, researcherId=R1))),
                ev("ev3", "PUBLICATION", workId="w1", researcherIds=[R0, R1]),
                ev("ev4", "TEXT_CHUNK", "a text chunk"),
                ev("ev5", "GRAPH_PATH", "{}", qid="q22")]
    labels = {"questions": [
        {"questionId": "q01", "category": "coauthor-breadth", "intended": {"abstain": False}},
        {"questionId": "q02", "category": "direct-collaboration", "intended": {"abstain": True}},
        {"questionId": "q03", "category": "coauthor-breadth", "intended": {"abstain": False}},
        {"questionId": "q14", "category": "shortest-path", "intended": {"abstain": False}},
        {"questionId": "q11", "category": "direct-collaboration", "intended": {"abstain": False}, "probe": "id-form"},
        {"questionId": "q04", "category": "bridges", "intended": {"abstain": True}, "probe": "x"},
        {"questionId": "q05", "category": "topics", "intended": {"abstain": True}, "probe": "x"},
        {"questionId": "q06", "category": "topics", "intended": {"abstain": True}, "probe": "x"}]}
    metrics = [dict({k: v for k, v in FACT.items() if k not in ("researcherId", "window")}, r=0, windowStartYear=2015,
                    windowEndYear=2026)]
    buf = io.StringIO()
    cols = ["questionId", "category", "probe", "planExact", "identityCorrect", "abstentionCorrect", "graphSetRecall",
            "semanticRR", "planOperationsExact", "topNExactOrder", "graphSetPrecision", "graphSetPrecisionRelative",
            "semanticP@5", "semanticP@10", "semanticNdcg@10", "claimSupport", "identifierPrecision", "identifierRecall",
            "numericAccuracy", "pathCorrect"]
    w = csv.DictWriter(buf, cols, lineterminator="\n")
    w.writeheader()
    qrows = []
    for i in range(12):
        qid = f"q{i + 20:02d}"
        labels["questions"].append({"questionId": qid, "category": "topics" if i % 2 else "institutions",
                                    "intended": {"abstain": False}})
        qrows.append({"questionId": qid, "category": "topics" if i % 2 else "institutions", "probe": "",
                      "planExact": "true", "identityCorrect": "true" if i < 8 else ("false" if i < 10 else ""),
                      "abstentionCorrect": "true" if i % 3 else "false", "graphSetRecall": str(i / 11),
                      "semanticRR": "1" if i < 3 else "",
                      "pathCorrect": {0: "true", 1: "false", 2: "true"}.get(i, "")})
    qrows.append({"questionId": "q11", "category": "direct-collaboration", "probe": "id-form", "planExact": "false"})
    for r in qrows:
        w.writerow(r)
    inputs = [("e0-responses", "e0/responses.jsonl", kit.jsonl(responses)),
              ("e0-explain", "e0/explain.jsonl", kit.jsonl(explains)),
              ("e0-evidence", "e0/evidence.jsonl", kit.jsonl(evidence)),
              ("e0-labels", "e0/labels.json", json.dumps(labels).encode()),
              ("e0-derived-questions", "e0/questions.csv", buf.getvalue().encode()),
              ("extract-researchers", "x/researchers.jsonl.gz", kit.gz([{"id": R0, "name": "A"}, {"id": R1, "name": "B"}])),
              ("extract-researcher-metrics", "x/metrics.jsonl.gz", kit.gz(metrics)),
              ("extract-graph-edges", "x/edges.jsonl.gz", kit.gz([{"t": "AUTHORED", "r": 0, "to": "w1"}])),
              ("export-graph-nodes-0", "x/nodes.jsonl.gz", kit.gz([{"nodeId": "w1", "nodeType": "Work",
                                                                       "properties": {"year": "2020"}}]))]
    return kit.make_run(repo, "p16-answer-audit", "p16-answer-audit-r1", "offline-answer-audit",
                        {"inputs-verified.json": b"[]"}, inputs)


class Audit(unittest.TestCase):
    def test_hand_values(self):
        raw = build()
        out = a.derive(raw)
        claims = {r["claimId"]: r for r in kit.read_csv(os.path.join(out, "claims.csv"))}
        self.assertEqual({k: v["auditVerdict"] for k, v in claims.items()},
                         {"c1": "AGREES", "c2": "AGREES", "c3": "DISAGREES", "c4": "DISAGREES", "c5": "NOT_AUDITED",
                          "c6": "NOT_AUDITABLE", "c7": "NOT_AUDITABLE"})
        self.assertEqual(claims["c1"]["rankTokensNotAudited"], "1")
        self.assertEqual(claims["c3"]["unmatchedNumbers"], "70")
        # c7 has no researcher ID and only a rank token and window years: nothing was compared, so not AGREES.
        self.assertEqual((claims["c7"]["rankTokensNotAudited"], claims["c7"]["unmatchedNumbers"]), ("3", ""))
        cs = {r["measure"]: r for r in kit.read_csv(os.path.join(out, "claim_support.csv"))}
        ind = cs["contradiction rate, independent audit (DISAGREES / audited)"]
        self.assertEqual((ind["k"], ind["n"]), ("2", "4"))
        self.assertEqual(cs["audit agreement (AGREES / audited)"]["k"], "2")
        sup = cs["claim support (VERIFIED / claims), system verifier"]
        self.assertEqual((sup["k"], sup["n"], sup["descriptive"]), ("6", "7", "true"))
        av = {r["measure"]: r for r in kit.read_csv(os.path.join(out, "abstention_and_validity.csv"))}
        p = av["abstention precision (expected and abstained / abstained)"]
        self.assertEqual((p["k"], p["n"]), ("1", "3"))
        self.assertEqual(av["abstention recall (expected and abstained / expected)"]["n"], "1")
        self.assertEqual(av["publication validity"]["k"], "0")
        self.assertEqual(av["served METRIC_RECORD equals the extract row"]["k"], "1")
        rs = {r["questionId"]: r for r in kit.read_csv(os.path.join(out, "abstention_reasons.csv"))}
        self.assertEqual({q: (r["primaryReasonGroup"], r["primaryCode"]) for q, r in rs.items()},
                         {"q02": ("identity", "IDENTITY_UNRESOLVED"),
                          "q03": ("synthesis failure", "OUTPUT_INVALID"),  # not the first issue, OUTPUT_VIOLATIONS
                          "q14": ("not found", "NO_EVIDENCE"),  # the store error INVALID_REQUEST is context
                          "q11": ("unsupported plan or window", "UNPARSED_RESEARCHER_NAME"),
                          "q04": ("not found", "NO_RANKING"),  # no abstention-reason code: the first issue decides
                          "q05": ("model abstained", "MODEL_ABSTAINED"),
                          "q06": ("other", "WEIRD_CODE")})
        self.assertEqual(rs["q14"]["groups"], "store error;not found")
        self.assertEqual(rs["q04"]["primaryRule"], "first issue (no abstention-reason code)")
        summary = kit.read(os.path.join(out, "summary.md"))
        self.assertIn("- WEIRD_CODE: q06", summary)
        self.assertNotIn("- NO_RANKING", summary)
        matrix = [r["questionId"] for r in kit.read_csv(os.path.join(out, "abstention_matrix.csv"))]
        self.assertNotIn("q11", matrix)
        paths = {r["questionId"]: r for r in kit.read_csv(os.path.join(out, "path_correct.csv"))}
        self.assertEqual({q: (r["pathCorrectV13"], r["graphPathItemsRead"], r["pathFactsValidated"])
                          for q, r in paths.items()},
                         {"q20": ("true", "0", "0"), "q21": ("false", "0", "0"), "q22": ("true", "1", "1")})
        self.assertIn("no path was checked", paths["q20"]["reading"])
        pc = av["pathCorrect (v13), an abstention-driven score, not path validity"]
        self.assertEqual((pc["k"], pc["n"]), ("2", "3"))
        self.assertIn("path facts validated: 1", pc["note"])
        self.assertIn("pathCorrect (v13) is 2 of 3, an abstention-driven score", summary)

    def test_semantic_codes(self):
        for code in ("SEMANTIC_UNAVAILABLE", "SEMANTIC_TEXT_UNRESOLVED", "SEMANTIC_METADATA_MALFORMED",
                     "SEMANTIC_HIT_EXCLUDED", "SEMANTIC_CONTEXT_TRUNCATED", "SEMANTIC_DISABLED"):
            with self.subTest(code=code):
                self.assertEqual(a.STAGE_ISSUES.get(code), "semantic retrieval")
                self.assertEqual(a.reason_group(code), "semantic retrieval")
        self.assertEqual(a.reason_group("SEMANTIC_SOMETHING_NEW"), "semantic retrieval")  # prefix rule
        self.assertEqual(a.reason_group("XSEMANTIC_Y"), "other")
        # Context only: the abstention-reason code still decides the primary reason.
        self.assertEqual(a.primary_reason(["SEMANTIC_DISABLED", "NO_EVIDENCE"]),
                         ("NO_EVIDENCE", "not found", "abstention-reason code"))
        self.assertEqual(a.primary_reason(["SEMANTIC_CONTEXT_TRUNCATED"])[1], "semantic retrieval")

    def test_bootstrap_interval_columns(self):
        """Fails against answer-audit-v3, which put the bootstrap interval in wilson_low and wilson_high."""
        vals = [1.0, 1.0, 0.5, 0.75, 1.0, 0.0, 1.0, 0.8, 1.0, 0.6, 1.0, 0.9]
        row = dict(zip(a.SUPPORT_HEADER, a.mean_support_row(vals)))
        b = c.bootstrap_mean(vals)
        self.assertIsNotNone(b)
        self.assertEqual((row["bootstrap_low"], row["bootstrap_high"]), b)
        for k in ("wilson_low", "wilson_high", "cp_low", "cp_high"):
            self.assertIsNone(row[k], k)
        self.assertEqual((row["n"], row["descriptive"]), (12, False))
        # n < 10: no interval in any column
        short = dict(zip(a.SUPPORT_HEADER, a.mean_support_row(vals[:5])))
        for k in ("wilson_low", "wilson_high", "cp_low", "cp_high", "bootstrap_low", "bootstrap_high"):
            self.assertIsNone(short[k], k)
        # the derived CSV: proportion rows have no bootstrap value, the mean row no proportion interval
        out = a.derive(build())
        rows = kit.read_csv(os.path.join(out, "claim_support.csv"))
        self.assertEqual(list(rows[0].keys()), a.SUPPORT_HEADER)
        sup = next(r for r in rows if r["measure"].startswith("claim support (VERIFIED"))
        self.assertNotEqual(sup["cp_low"], "")
        self.assertEqual((sup["bootstrap_low"], sup["bootstrap_high"]), ("", ""))
        self.assertIn("answer-audit-v3", next(r for r in rows if r["measure"].startswith("audit agreement"))["note"])
        av = kit.read_csv(os.path.join(out, "abstention_and_validity.csv"))
        self.assertEqual(list(av[0].keys()), a.PROP_HEADER)
        summary = kit.read(os.path.join(out, "summary.md"))
        self.assertIn("| measure | k | n | value | wilson low | wilson high | cp low | cp high | bootstrap low | "
                      "bootstrap high | note |", summary)

    def test_bootstrap_value_reaches_summary(self):
        """The mean row with n >= 10: its bootstrap pair is under the bootstrap columns of the summary.md table."""
        vals = [1.0, 1.0, 0.5, 0.75, 1.0, 0.0, 1.0, 0.8, 1.0, 0.6, 1.0, 0.9]
        cells = dict(zip(a.SUMMARY_HEADER, a.summary_row(a.mean_support_row(vals))))
        b = c.bootstrap_mean(vals)
        self.assertEqual((cells["bootstrap low"], cells["bootstrap high"]), b)
        for k in ("wilson low", "wilson high", "cp low", "cp high"):
            self.assertIsNone(cells[k], k)
        self.assertEqual(cells["note"], a.BOOTSTRAP_NOTE)
        # a proportion row keeps its Wilson and Clopper-Pearson values under their names and no bootstrap value
        p = dict(zip(a.SUMMARY_HEADER, a.summary_row(a.with_bootstrap(a.prop_row("x", 6, 12, "n")))))
        cells_p = c.proportion_cells(6, 12)
        self.assertEqual((p["wilson low"], p["cp high"]), (cells_p["wilsonLow"], cells_p["cpHigh"]))
        self.assertEqual((p["bootstrap low"], p["bootstrap high"]), (None, None))

    def test_retrieval_tables(self):
        raw = build()
        out = rt.derive(raw)
        self.assertTrue(out.endswith("-retrieval"))
        ov = {r["metric"]: r for r in kit.read_csv(os.path.join(out, "retrieval_overall.csv"))}
        self.assertEqual((ov["planExact"]["k"], ov["planExact"]["n"]), ("12", "12"))
        self.assertEqual(ov["planExact"]["cp_low"], c.fmt(0.025 ** (1 / 12)))
        self.assertNotEqual(ov["graphSetRecall"]["bootstrap_low"], "")
        self.assertEqual((ov["semanticRR"]["n"], ov["semanticRR"]["bootstrap_low"], ov["semanticRR"]["descriptive"]),
                         ("3", "", "true"))
        ident = kit.read_csv(os.path.join(out, "retrieval_by_identity.csv"))
        self.assertTrue(all(r["status"].startswith("EXPLORATORY") for r in ident))
        self.assertEqual({r["stratum"] for r in ident}, {"identity resolved", "identity not resolved", "no identity label"})
        comp = kit.read_csv(os.path.join(out, "retrieval_components.csv"))
        self.assertTrue(all("not a graph-only or vector-only mode" in r["caption"] for r in comp))


if __name__ == "__main__":
    unittest.main()
