#!/usr/bin/env python3
"""Self-test of experiments/tools/owner_test_tables.py and regen_check.py on synthetic run directories in a temporary
directory. Owner: experiment-engineer.

    python3 -I experiments/tools/test_owner_test_tables.py

owner_test_tables: a JUnit report with a passed k-core test, a failed BFS path test, a skipped test and an error, mapped
to the pre-registered measures; benchmark lines (BENCHMARK block with sub-sections, ADVERSARIAL lines) parsed with their
fractions and NAME count tokens, and the groundedness caveat attached. test-inventory-v2 (repair-07): a sub-section header
with a parenthesised qualifier starts its own section (v1 filed its lines under the previous section), and summary.md
shows the measure table and the phase-06 k-core caveat only for a run with a Spark known-graph suite. regen_check: a regeneration run with one
identical and one different target, and a clean-build run with passed and failed totals; a wrong kind is refused.
"""

import json
import os
import sys
import unittest

sys.dont_write_bytecode = True  # no __pycache__ in the repository: the collector refuses an untracked file
HERE = os.path.dirname(os.path.realpath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import owner_test_tables as t  # noqa: E402
import p16common as c  # noqa: E402
import p16testkit as kit  # noqa: E402
import regen_check as r  # noqa: E402

JUNIT = b"""<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="scholarchain.spark.algorithms.AlgorithmSuite" tests="4">
  <testcase classname="scholarchain.spark.algorithms.AlgorithmSuite" name="k-core h-index on K4 gives coreness 3" time="0.1"/>
  <testcase classname="scholarchain.spark.algorithms.AlgorithmSuite" name="bounded BFS distances" time="0.2"><failure message="x"/></testcase>
  <testcase classname="scholarchain.spark.algorithms.AlgorithmSuite" name="label propagation two communities" time="0.0"><skipped/></testcase>
  <testcase classname="scholarchain.spark.algorithms.AlgorithmSuite" name="connected components triangles" time="0.0"><error message="y"/></testcase>
</testsuite>
"""
LOG = """[info] compiling
BENCHMARK benchmark-queries-v1 (offline, fixture graph and vectors, fake-synthesis-v1)
  questions: 40; categories: 11
  DETERMINISTIC GRAPH RETRIEVAL
    graph evidence recall: 57/57 keys (100.0%) over 30 questions
  SEMANTIC RETRIEVAL (descriptive context only)
    expected documents in context: 27/27 (100.0%) over 25 questions
    MRR of the first expected document: 0.715
  GROUNDEDNESS
    claims: 244; VERIFIED 238, PARTIALLY_SUPPORTED 6, UNSUPPORTED 0, CONFLICTING 0
[info] AdversarialSuite:
ADVERSARIAL adversarial-synthesis-v1 fabricated-id: adversarial claims 12; VERIFIED 0, UNSUPPORTED 12
[info] Passed: Total 9
"""


class OwnerTests(unittest.TestCase):
    def test_tables(self):
        repo = kit.tmpdir()
        raw = kit.make_run(repo, "p16-rag-benchmark", "p16-rag-benchmark-r1", "offline-test-capture",
                           {"test-reports/TEST-x.xml": JUNIT, "steps/01-sbt-testOnly.log": LOG.encode()},
                           params={"sbtProject": "rag"})
        out = t.derive(raw)
        cov = {x["measure"]: x for x in kit.read_csv(os.path.join(out, "measure_coverage.csv"))}
        self.assertEqual((cov["k-core"]["tests"], cov["k-core"]["passed"]), ("1", "1"))
        self.assertEqual((cov["path"]["tests"], cov["path"]["failed"]), ("1", "1"))
        self.assertEqual(cov["community"]["skipped"], "1")
        self.assertEqual(cov["component"]["failed"], "1")
        bl = kit.read_csv(os.path.join(out, "benchmark_lines.csv"))
        g = [x for x in bl if x["section"] == "GROUNDEDNESS"]
        self.assertEqual(len(g), 1)
        self.assertIn("VERIFIED=238", g[0]["count_tokens"])
        self.assertIn("tautological", g[0]["caveat"])
        self.assertIn("57/57", next(x for x in bl if "recall" in x["line"])["fractions"])
        adv = [x for x in bl if x["section"] == "ADVERSARIAL"]
        self.assertIn("UNSUPPORTED=12", adv[0]["count_tokens"])
        self.assertFalse(any("Passed" in x["line"] for x in bl))


RAG_JUNIT = b"""<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="scholarchain.rag.workflow.BenchmarkSuite" tests="1">
  <testcase classname="scholarchain.rag.workflow.BenchmarkSuite" name="community question is planned" time="0.1"/>
</testsuite>
"""


class RepairSeven(unittest.TestCase):
    """test-inventory-v2. Each test fails against test-inventory-v1."""

    def test_qualified_header_starts_its_section(self):
        rows = t.benchmark_lines(LOG)
        by_line = {r[1]: r[0] for r in rows}
        self.assertEqual(by_line["SEMANTIC RETRIEVAL (descriptive context only)"], "SEMANTIC RETRIEVAL")
        self.assertEqual(by_line["expected documents in context: 27/27 (100.0%) over 25 questions"],
                         "SEMANTIC RETRIEVAL")
        self.assertEqual(by_line["MRR of the first expected document: 0.715"], "SEMANTIC RETRIEVAL")
        self.assertEqual(by_line["graph evidence recall: 57/57 keys (100.0%) over 30 questions"],
                         "DETERMINISTIC GRAPH RETRIEVAL")
        # a bare header is still not a row
        self.assertNotIn("DETERMINISTIC GRAPH RETRIEVAL", by_line)
        self.assertNotIn("GROUNDEDNESS", by_line)
        self.assertEqual(sum(1 for r in rows if r[0] == "SEMANTIC RETRIEVAL"), 3)

    def test_rag_summary_has_no_spark_table_or_kcore_caveat(self):
        repo = kit.tmpdir()
        raw = kit.make_run(repo, "p16-rag-benchmark", "p16-rag-benchmark-r1", "offline-test-capture",
                           {"test-reports/TEST-scholarchain.rag.workflow.BenchmarkSuite.xml": RAG_JUNIT,
                            "steps/01-sbt-testOnly.log": LOG.encode()},
                           params={"sbtProject": "rag"})
        out = t.derive(raw)
        md = kit.read(os.path.join(out, "summary.md"))
        self.assertNotIn("| measure |", md)
        self.assertNotIn("k-core duplicate-pair", md)
        self.assertIn("No Spark known-graph suite", md)
        self.assertIn("benchmark report lines captured", md)
        # the CSV is still written with the keyword-rule counts
        cov = {x["measure"]: x for x in kit.read_csv(os.path.join(out, "measure_coverage.csv"))}
        self.assertEqual(cov["community"]["tests"], "1")

    def test_spark_summary_keeps_table_and_caveat(self):
        repo = kit.tmpdir()
        raw = kit.make_run(repo, "p16-spark-known-graphs", "p16-spark-known-graphs-r1", "offline-test-capture",
                           {"test-reports/TEST-scholarchain.spark.algorithms.AlgorithmSuite.xml": JUNIT,
                            "steps/01-sbt-testOnly.log": b"[info] Passed: Total 4\n"},
                           params={"sbtProject": "sparkAnalytics"})
        md = kit.read(os.path.join(t.derive(raw), "summary.md"))
        self.assertIn("| measure | tests | passed | failed | skipped |", md)
        self.assertIn("| k-core | 1 | 1 | 0 | 0 |", md)
        self.assertIn("k-core duplicate-pair test that does not discriminate", md)
        self.assertNotIn("No Spark known-graph suite", md)


class Repro(unittest.TestCase):
    def test_regen_tables(self):
        repo = kit.tmpdir()
        results = [{"target": "experiments/a/derived/a1", "generatorCommit": "a" * 40, "generatorVersion": "v12",
                    "generatorSha256": "b" * 64, "status": "IDENTICAL", "exitCode": 0,
                    "files": [{"file": "x.csv", "committed": True, "regenerated": True, "equal": True,
                               "comparison": "bytes"}]},
                   {"target": "experiments/d/derived/d1", "generatorCommit": "c" * 40, "generatorVersion": "v13",
                    "generatorSha256": "d" * 64, "status": "DIFFERENT", "exitCode": 0,
                    "files": [{"file": "y.csv", "committed": True, "regenerated": True, "equal": False,
                               "comparison": "bytes"}]}]
        raw = kit.make_run(repo, "p16-repro-regen", "p16-repro-regen-r1", "offline-repro-regen",
                           {"regen-results.jsonl": kit.jsonl(results)})
        out = r.derive(raw)
        rows = kit.read_csv(os.path.join(out, "regen_targets.csv"))
        self.assertEqual([x["status"] for x in rows], ["IDENTICAL", "DIFFERENT"])
        self.assertIn("1 of 2", kit.read(os.path.join(out, "summary.md")))

    def test_build_tables_and_kind(self):
        repo = kit.tmpdir()
        s = {"commit": "a" * 40, "exitCode": 1, "wallSeconds": 880.5, "passedTotals": [[381, 0, 0, 381, 0]],
             "failedTotals": [[224, 1, 0, 223, 0]], "markTestRunSeen": False, "method": "clone"}
        raw = kit.make_run(repo, "p16-clean-build", "p16-clean-build-r1", "offline-repro-build",
                           {"build-summary.json": json.dumps(s).encode()})
        rows = kit.read_csv(os.path.join(r.derive(raw), "clean_build.csv"))
        self.assertEqual([x["line_kind"] for x in rows], ["passed", "failed"])
        self.assertEqual(rows[1]["failed"], "1")
        bad = kit.make_run(repo, "p16-x", "p16-x-r1", "offline-ratings")
        with self.assertRaises(c.P16Error):
            r.derive(bad)


if __name__ == "__main__":
    unittest.main()
