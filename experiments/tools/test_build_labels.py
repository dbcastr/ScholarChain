#!/usr/bin/env python3
"""Self-test of build_labels.py, extract_inputs.py and inputs_provenance.py on a SYNTHETIC world built in a temporary
directory (never under experiments/). Owner: experiment-engineer.

    python3 -I -W error::ResourceWarning experiments/tools/test_build_labels.py

Checks: the core ID formulas against the frozen known answers of StableIdContractSuite; the name, topic and institution
rules; the extract's verification (SHA256SUMS and the export manifest) and determinism; the question set (33 questions,
all 11 spec categories, the runner's question schema); hand-checked labels (top-N order with ties by ID, BFS distances
and shortest-path edges, direct-edge grades, abstention controls); byte-identical rebuilds and --check; provenance.json.
"""

from __future__ import annotations

import contextlib
import gzip
import hashlib
import importlib.util
import io
import json
import os
import shutil
import sys
import tempfile
import unittest
from collections import deque

sys.dont_write_bytecode = True
HERE = os.path.dirname(os.path.realpath(__file__))


def load(name):
    spec = importlib.util.spec_from_file_location(name, os.path.join(HERE, f"{name}.py"))
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


bl, ex, pv = load("build_labels"), load("extract_inputs"), load("inputs_provenance")
RUN = "run-" + "a" * 64
MV = "collaboration-metrics-v2"
FIRST = ["Alice", "Bruno", "Carmen", "Dmitri", "Esther", "Felix", "Greta", "Hector", "Irene", "Jonas"]
LAST = ["Marlowe", "Okafor", "Diaz", "Volkov", "Nakamura", "Andersen"]
WM, WE, WA = (2015, 2026), (2003, 2014), (1936, 2026)


def rid(i):
    slug = f"r{i:02d}"
    return f"sc-researcher:{slug}-v1:" + hashlib.sha256(slug.encode()).hexdigest()


def name(i):
    return f"{FIRST[i % 10]} {LAST[i // 10]}"


def eid(w, a, b):
    """The core CoauthorEdgeId of the pair (the extract checks every exported edge ID against it)."""
    return bl.coauthor_edge_id(rid(a), rid(b), w[0], w[1], "coauthor-graph-v2")


def world_edges():
    """Component A: researchers 0..49 on a ring, each linked to the next 1..3; component B: 50..59 on a ring."""
    pairs = set()
    for i in range(50):
        for k in (1, 2, 3):
            pairs.add(tuple(sorted((i, (i + k) % 50))))
    for i in range(50, 60):
        pairs.add(tuple(sorted((i, 50 + (i - 50 + 1) % 10))))
    return sorted(pairs)


def gz_lines(rows):
    data = "".join(json.dumps(r, sort_keys=True) + "\n" for r in rows).encode()
    buf = io.BytesIO()
    with gzip.GzipFile(filename="", mode="wb", fileobj=buf, mtime=0) as g:
        g.write(data)
    return buf.getvalue()


def make_world(exp_dir):
    pairs = world_edges()
    deg = {i: 0 for i in range(60)}
    for a, b in pairs:
        deg[a] += 1
        deg[b] += 1
    edges, metrics = [], []
    for w in (WM, WA):
        for a, b in pairs:
            ra, rb = sorted((rid(a), rid(b)))
            edges.append({"schemaVersion": "coauthor-edge-v1", "edgeId": eid(w, a, b), "researcherA": ra, "researcherB": rb,
                          "policyVersion": "coauthor-graph-v2", "jointPublicationCount": 1 + (a + b) % 3,
                          "firstCollaborationYear": w[0], "lastCollaborationYear": w[1], "representativeWorkIds": [],
                          "supportingWorkIdsRef": None, "runId": RUN, "provenance": {}, "windowStartYear": w[0],
                          "windowEndYear": w[1]})
    for i in range(60):
        for w in (WM, WA) + ((WE,) if i < 30 else ()):
            metrics.append({
                "schemaVersion": "researcher-metrics-v2", "researcherId": rid(i), "metricVersion": MV,
                "publicationCount": 3 + i % 7, "distinctCoauthorCount": deg[i] if w != WE else 4,
                "totalCoauthorOccurrences": 10, "averageCoauthorsPerPaper": 2.5 + i / 9,
                "maximumCoauthorsOnOnePaper": 3 + i % 5, "maximumTeamWorkIds": [f"work:{i}"], "weightedDegree": float(i % 11),
                "componentId": "A" if i < 50 else "B", "componentSize": 50 if i >= 50 else 120,
                "communityId": f"c{i // 10}", "communitySize": 10, "bridgeMetricName": "x", "bridgeScore": i * 0.5,
                "coreness": 3 if i < 50 else 1, "unexpandedTeamWorkCount": 0, "unexpandedTeamWorkIds": [],
                "unexpandedCoauthorOccurrences": 0, "pairExpansionLimit": None, "degreeMeasuresComplete": True,
                "structuralMeasuresComplete": i != 7, "graphPolicyVersion": "coauthor-graph-v2", "runId": RUN,
                "provenance": {}, "windowStartYear": w[0], "windowEndYear": w[1]})
    nodes = [{"schemaVersion": "graph-node-v1", "nodeId": rid(i), "nodeType": "Researcher",
              "properties": {"displayName": name(i)}, "runId": RUN, "provenance": {}} for i in range(60)]
    nodes += [{"schemaVersion": "graph-node-v1", "nodeId": "openalex:T1", "nodeType": "Topic",
               "properties": {"name": "Graph Mining"}, "runId": RUN, "provenance": {}},
              {"schemaVersion": "graph-node-v1", "nodeId": "openalex:T2", "nodeType": "Topic",
               "properties": {"name": "Query Optimization"}, "runId": RUN, "provenance": {}},
              {"schemaVersion": "graph-node-v1", "nodeId": "openalex:T3", "nodeType": "Topic",
               "properties": {"name": "Community Detection"}, "runId": RUN, "provenance": {}},
              {"schemaVersion": "graph-node-v1", "nodeId": "openalex:I1", "nodeType": "Institution",
               "properties": {"name": "Northfield University"}, "runId": RUN, "provenance": {}},
              {"schemaVersion": "graph-node-v1", "nodeId": "openalex:I2", "nodeType": "Institution",
               "properties": {"name": "Lakeside Institute of Technology"}, "runId": RUN, "provenance": {}},
              {"schemaVersion": "graph-node-v1", "nodeId": "work:1", "nodeType": "Work",
               "properties": {"title": "x"}, "runId": RUN, "provenance": {}}]
    gedges = []
    for i in range(20):
        gedges.append({"edgeType": "AFFILIATED_WITH", "fromId": rid(i), "toId": "openalex:I1" if i < 10 else "openalex:I2"})
    for k in range(40):
        gedges.append({"edgeType": "AUTHORED", "fromId": rid(k % 60), "toId": f"work:{k}"})
        gedges.append({"edgeType": "HAS_TOPIC", "fromId": f"work:{k}", "toId": "openalex:T1" if k < 25 else
                       ("openalex:T2" if k < 37 else "openalex:T3")})
    gedges.append({"edgeType": "PUBLISHED_IN", "fromId": "work:1", "toId": "venue:1"})
    gedges = [dict(e, schemaVersion="graph-edge-v1", edgeId=f"g{n}", policyVersion="p", sourceEvidence=[],
                   properties={}, runId=RUN, provenance={}) for n, e in enumerate(gedges)]
    summaries = [{"chunkId": "c1", "documentType": "topic-summary"}]
    inputs = os.path.join(exp_dir, "inputs")
    datasets = {"researcher-metrics": metrics, "coauthor-edges": edges, "graph-nodes": nodes, "graph-edges": gedges,
                "semantic-summaries": summaries}
    man = {"schemaVersion": "graph-load-export-v1", "runId": RUN, "datasets": {}}
    sums = {}
    for d, rows in datasets.items():
        os.makedirs(os.path.join(inputs, d))
        half = len(rows) // 2
        files = []
        for n, part in enumerate((rows[:half], rows[half:])):
            data = gz_lines(part)
            rel = f"{d}/part-{n:05d}.jsonl.gz"
            with open(os.path.join(inputs, rel), "wb") as f:
                f.write(data)
            sha = hashlib.sha256(data).hexdigest()
            files.append({"path": f"load-exports/{rel}", "recordCount": len(part), "bytes": len(data), "sha256": sha})
            sums[rel] = sha
        man["datasets"][d] = {"recordCount": len(rows), "files": files}
    with open(os.path.join(inputs, "_manifest.json"), "w", encoding="utf-8") as f:
        json.dump(man, f)
    with open(os.path.join(inputs, "_manifest.json"), "rb") as f:
        sums["_manifest.json"] = hashlib.sha256(f.read()).hexdigest()
    with open(os.path.join(inputs, "SHA256SUMS"), "w", encoding="utf-8") as f:
        for p in sorted(sums):
            f.write(f"{sums[p]}  {p}\n")
    return pairs


class BuildLabelsTests(unittest.TestCase):
    def setUp(self):
        self.base = tempfile.mkdtemp(prefix="build-labels-selftest-")
        self.exp = os.path.join(self.base, "experiments", "e0-fused-retrieval")
        os.makedirs(self.exp)
        self.pairs = make_world(self.exp)

    def tearDown(self):
        shutil.rmtree(self.base, ignore_errors=True)

    def build(self):
        ex.extract(self.exp)
        data, info = bl.load_extract(self.exp)
        q, l = bl.build(data, info, "0" * 64)
        return json.loads(q), json.loads(l), q, l

    def test_coauthor_edge_id_known_answer(self):
        # review-report-40 F12: StableIdContractSuite CoauthorKnown and the alternate-policy answer, in both argument
        # orders, for the mirror in build_labels.py and the one extract_inputs.py checks every exported edge with.
        a, b = "orcid:0000-0000-0000-001X", "orcid:0000-0000-0000-0028"
        known = "coauthor-e1a269b5be8e27f173bc8709ba37204c25f19f29760af6536a6f8d192b35bf06"
        for fn in (bl.coauthor_edge_id, ex.coauthor_edge_id):
            self.assertEqual(fn(a, b, 2015, 2026, "coauthor-graph-v2"), known)
            self.assertEqual(fn(b, a, 2015, 2026, "coauthor-graph-v2"), known)
            self.assertNotEqual(fn(a, b, 2016, 2026, "coauthor-graph-v2"), known)
            self.assertEqual(fn(a, b, 2015, 2026, "coauthor-graph-test-alt-v1"),
                             "coauthor-9aad08213c38bcc39a0b72e7ff95580ef5f99130aa01644be3c748c8661e8e2f")

    def test_frozen_core_formulas(self):
        # StableIdContractSuite known answers (modules/core/src/test/.../ids/StableIdContractSuite.scala).
        m = bl.metric_record_id("orcid:0000-0000-0000-001X", 2015, 2026, "collaboration-metrics-v1")
        self.assertEqual(m, "metric-f04a2e2197b8880251e63eae089179f5a9d0c46d78736ebb1ed885d7877e7928")
        self.assertEqual(bl.metric_record_id("orcid:0000-0000-0000-001X", 2015, 2026, "collaboration-metrics-v2"),
                         "metric-e4c0f0e56df14d6c93e9752ec6028ee58e2a19eaf686d5bf47a6bd43c6d929a4")
        self.assertEqual(bl.metric_record_id("orcid:0000-0000-0000-001X", 2020, 2026, "collaboration-metrics-v1"),
                         "metric-95be485226189886371094ec538d26470adf63072f3dd0f261688a2d28d51502")
        self.assertEqual(bl.evidence_id("METRIC_RECORD", m, "run-4681bc852c6de2aa809f72084d95d973eb17626090b523defa22c9cecddf1115"),
                         "ev-997df07f8518ab01297cf465c443ee546ff5e4e96268616d0f6577465da9a8f7")

    def test_name_topic_institution_rules(self):
        for n, ok in [("Alice Marlowe", True), ("J. R. Smith", True), ("Will Smith", False), ("Ludwig van Beethoven", False),
                      ("Wei Zhang 0001", False), ("Madonna", False), ("José García", False), ("MIT Press", False),
                      ("Ann Lee Ray Kim Bo", False), ("A. B.", False)]:
            self.assertEqual(bl.usable_name(n), ok, n)
        for t, ok in [("Graph Mining", True), ("query optimization", True), ("Community Detection", False),
                      ("Shortest Path Algorithms", False), ("Data Mining and Analytics", False), ("x", False)]:
            self.assertEqual(bl.usable_topic(t), ok, t)
        for i, ok in [("Northfield University", True), ("Lakeside Institute of Technology", True), ("MIT", False),
                      ("University of Tokyo", True), ("Network Science Institute", True), ("Research Institute", False),
                      ("ETH Zurich", False), ("Oxford", False), ("University of Paris-Saclay", True)]:
            self.assertEqual(bl.usable_institution(i), ok, i)

    def test_extract_verifies_and_is_deterministic(self):
        m1 = ex.extract(self.exp)
        self.assertEqual(m1["extractVersion"], "e0-extract-v2")
        self.assertEqual(m1["files"]["researchers"]["records"], 60)  # interned, one line per researcher ID
        self.assertEqual(m1["files"]["graph-nodes"]["records"], 5)  # Topic and Institution nodes only
        self.assertEqual(m1["files"]["graph-edges"]["records"], 100)  # PUBLISHED_IN dropped
        self.assertNotIn("semantic-summaries", m1["files"])
        self.assertEqual(m1["constants"], {"runId": RUN, "metricVersion": MV, "graphPolicyVersion": "coauthor-graph-v2",
                                           "coauthorEdgePolicyVersion": "coauthor-graph-v2",
                                           "coauthorEdgeIdsVerified": 2 * len(self.pairs)})
        p = os.path.join(self.exp, "inputs", "extract", "researcher-metrics.jsonl.gz")
        with open(p, "rb") as f:
            first = f.read()
        m2 = ex.extract(self.exp)
        with open(p, "rb") as f:
            self.assertEqual(f.read(), first)
        self.assertEqual(m1, m2)
        # A changed part file (also when SHA256SUMS were edited to match) is refused by the export manifest.
        part = os.path.join(self.exp, "inputs", "coauthor-edges", "part-00001.jsonl.gz")
        with open(part, "ab") as f:
            f.write(b"x")
        with self.assertRaises(ex.ExtractError):
            ex.extract(self.exp)
        with open(part, "rb") as f:
            new = hashlib.sha256(f.read()).hexdigest()
        sp = os.path.join(self.exp, "inputs", "SHA256SUMS")
        with open(sp, encoding="utf-8") as f:
            lines = [ln if "coauthor-edges/part-00001" not in ln else f"{new}  coauthor-edges/part-00001.jsonl.gz\n" for ln in f]
        with open(sp, "w", encoding="utf-8") as f:
            f.writelines(lines)
        with self.assertRaises(ex.ExtractError) as cm:
            ex.extract(self.exp)
        self.assertIn("export manifest", str(cm.exception))

    def test_question_set_and_labels(self):
        qdoc, ldoc, qtext, ltext = self.build()
        self.assertEqual(set(qdoc), {"schemaVersion", "questions"})
        self.assertEqual(qdoc["schemaVersion"], "scholarchain-question-set-v1")
        self.assertEqual(len(qdoc["questions"]), 33)
        self.assertTrue(all(set(x) == {"questionId", "question"} for x in qdoc["questions"]))
        self.assertEqual([x["questionId"] for x in qdoc["questions"]], [f"q{i:02d}" for i in range(1, 34)])
        self.assertEqual(ldoc["questionsSha256"], hashlib.sha256(qtext.encode()).hexdigest())
        self.assertEqual({x["specCategory"] for x in ldoc["questions"]}, {
            "coauthor breadth", "maximum team size", "direct collaboration", "shortest paths", "components",
            "communities", "bridge researchers", "temporal change", "topics", "institutions", "evidence"})
        by = {x["template"]: x for x in ldoc["questions"]}
        ids = {rid(i): i for i in range(60)}
        # Top-N: value descending, then ID ascending (MetricsLoader.rank).
        deg = {}
        for a, b in self.pairs:
            deg[a] = deg.get(a, 0) + 1
            deg[b] = deg.get(b, 0) + 1
        exp_top = [r for _d, r in sorted((-deg[i], rid(i)) for i in range(60))][:10]
        t = by["top-n-breadth"]
        self.assertEqual(t["graph"]["topN"]["researcherIds"], exp_top)
        self.assertEqual(set(t["graph"]["relevant"]), {bl.evidence_id("METRIC_RECORD", bl.metric_record_id(r, 2015, 2026, MV), RUN)
                                                         for r in exp_top})
        self.assertEqual(t["intended"], {"operations": ["RESEARCHER_RANKING"], "rankingMetric": "DISTINCT_COAUTHOR_COUNT",
                                         "window": "2015-2026", "abstain": False, "identity": []})
        self.assertFalse(t["semantic"]["measured"])
        self.assertEqual(by["top-n-number-of-coauthors"]["graph"]["topN"]["n"], 5)
        # Ties at the top of BRIDGE_SCORE do not exist here; coreness ties (3 for 0..49) break by ID.
        core = by["highest-coreness"]["graph"]["topN"]["researcherIds"]
        self.assertEqual(core, sorted(rid(i) for i in range(50))[:10])
        # Shortest paths: BFS distance and the edges on some shortest path, checked by an independent BFS.
        adj = {}
        for a, b in self.pairs:
            adj.setdefault(a, set()).add(b)
            adj.setdefault(b, set()).add(a)

        def bfs(s):
            d, qq = {s: 0}, deque([s])
            while qq:
                u = qq.popleft()
                for v in adj[u]:
                    if v not in d:
                        d[v] = d[u] + 1
                        qq.append(v)
            return d
        for d in (2, 3):
            p = by[f"shortest-path-distance-{d}"]["graph"]["path"]
            s, z = ids[p["source"]], ids[p["target"]]
            ds, dz = bfs(s), bfs(z)
            self.assertEqual(ds[z], d)
            want = sorted({eid(WM, a, b) for a, b in self.pairs
                           if ds.get(a, 99) + 1 + dz.get(b, 99) == d or ds.get(b, 99) + 1 + dz.get(a, 99) == d})
            self.assertEqual(p["dagEdgeIds"], want)
            self.assertNotEqual(s, 7)  # 7 is structurally incomplete, never eligible
        nop = by["no-path-control"]
        self.assertIsNone(nop["graph"]["path"]["distance"])
        a, b = nop["subjects"]
        self.assertNotEqual(ids[a] < 50, ids[b] < 50)
        self.assertFalse(nop["graph"]["measured"])
        # Direct coauthors: every incident edge, the 10 strongest graded 3.
        dq = by["coauthors-of-name"]
        s = ids[dq["subjects"][0]]
        self.assertIn(name(s), dq["question"])
        self.assertEqual(len(dq["graph"]["relevant"]), deg[s])
        self.assertEqual(dq["intended"]["identity"], [{"researcherId": rid(s), "status": "RESOLVED"}])
        # ID-form probes (review-report-40 F5; decision-21): the label states the correct behaviour (resolve, answer);
        # q11's defect is a separate pre-registered prediction.
        probe = by["coauthors-of-id-probe"]
        self.assertIn(probe["subjects"][0], probe["question"])
        self.assertEqual(probe["intended"]["identity"], [{"researcherId": probe["subjects"][0], "status": "RESOLVED"}])
        self.assertEqual((probe["probe"], probe["intended"]["abstain"]), ("id-form", False))
        self.assertEqual((probe["knownDefect"]["decision"], probe["knownDefect"]["predictedAbstain"]), ("decision-21", True))
        ctl = by["count-distinct-coauthors-id"]
        self.assertEqual((ctl["probe"], ctl["intended"]["abstain"], ctl["intended"]["identity"]),
                         ("id-form", False, [{"researcherId": ctl["subjects"][0], "status": "RESOLVED"}]))
        self.assertNotIn("knownDefect", ctl)
        self.assertEqual(sum(1 for x in ldoc["questions"] if x.get("probe")), 2)
        # F1: pre-registered expected-served sets and ceilings. A named-subject ranking question serves the stored top
        # 10 plus the subject's record; only the record is relevant (ceiling 1/11 when the subject is not in the top 10).
        ev_m = lambda r, w: bl.evidence_id("METRIC_RECORD", bl.metric_record_id(r, w[0], w[1], MV), RUN)
        cq = by["count-distinct-coauthors"]
        top10 = [r for _d, r in sorted((-deg[i], rid(i)) for i in range(60))][:10]
        want = {ev_m(r, WM) for r in top10} | {ev_m(cq["subjects"][0], WM)}
        self.assertEqual(set(cq["graph"]["expectedServed"]), want)
        self.assertEqual(cq["graph"]["precisionCeiling"], round(1 / len(want), 6))
        self.assertEqual(cq["graph"]["recallCeiling"], 1)
        self.assertEqual(by["top-n-breadth"]["graph"]["precisionCeiling"], 1)
        # Bridge plans also serve the distinct-coauthor top 10.
        tb = by["top-bridge"]["graph"]
        bridge10 = sorted((-(i * 0.5), rid(i)) for i in range(60))[:10]
        self.assertEqual(set(tb["expectedServed"]), {ev_m(r, WM) for _v, r in bridge10} | {ev_m(r, WM) for r in top10})
        # The asked pair: both researchers' incident edges are served; only the pair's edge is relevant.
        pq = by["has-coauthored-with"]
        a, b = (ids[x] for x in pq["subjects"])
        self.assertEqual(len(pq["graph"]["expectedServed"]), deg[a] + deg[b] - 1)
        self.assertEqual(pq["graph"]["precisionCeiling"], round(1 / (deg[a] + deg[b] - 1), 6))
        self.assertEqual(by["shortest-path-distance-2"]["graph"]["precisionCeiling"], 1)
        self.assertIsNone(by["no-path-control"]["graph"]["precisionCeiling"])
        # F4: a tie larger than 10 at the cutoff leaves identifier recall not applicable (every A researcher has 6
        # coauthors and coreness 3).
        for tmpl in ("top-n-breadth", "highest-coreness"):
            an = by[tmpl]["answer"]
            self.assertEqual(an["expectedIds"], [])
            self.assertTrue(an["identifierRecall"].startswith("not applicable: 50 researchers tie at the cutoff value"))
            self.assertEqual(len(an["allowedIds"]), 50)
        # A tie of at most 10 is the expected group: weighted degree i % 11 in 2003-2014 (rows for i < 30) is highest
        # (10) for i = 10 and 21, in ranking order (ID ascending).
        self.assertEqual(by["highest-weighted-degree"]["answer"]["expectedIds"], sorted([rid(10), rid(21)]))
        self.assertNotIn("identifierRecall", by["highest-weighted-degree"]["answer"])
        self.assertIn("integer grades 0-3", ldoc["gradeScale"]["graph"])
        pair = by["has-coauthored-with"]
        a, b = (ids[x] for x in pair["subjects"])
        self.assertIn(tuple(sorted((a, b))), self.pairs)
        self.assertEqual(list(pair["graph"]["relevant"].values()), [3])
        # Communities: the same and a different community, coauthors in both cases.
        for tmpl, same in (("compare-communities-same", True), ("compare-communities-different", False)):
            a, b = (ids[x] for x in by[tmpl]["subjects"])
            self.assertEqual(a // 10 == b // 10, same)
            self.assertIn(tuple(sorted((a, b))), self.pairs)
        # Temporal: plan window is the first named window (2003-2014); both windows' records are relevant.
        tq = by["collaborations-change"]
        self.assertEqual(tq["intended"]["window"], "2003-2014")
        self.assertLess(ids[tq["subjects"][0]], 30)
        # Topics and institutions: semantic-only plans, names from graph-nodes, members from graph-edges.
        topic_q = by["who-works-on-topic"]
        self.assertEqual(topic_q["intended"]["operations"], ["SEMANTIC_EXPLANATION", "TOPIC_FILTER"])
        self.assertFalse(topic_q["graph"]["measured"])
        self.assertIn(topic_q["semantic"]["names"][0], ("Graph Mining", "Query Optimization"))
        self.assertTrue(topic_q["question"].endswith(topic_q["semantic"]["names"][0].lower() + "?"))
        inst = by["institution-most-publications"]
        self.assertEqual(inst["intended"]["operations"], ["INSTITUTION_FILTER", "RESEARCHER_RANKING"])
        members = set(inst["semantic"]["primaryResearcherIds"])
        self.assertTrue(set(inst["graph"]["topN"]["researcherIds"]) <= members)
        self.assertIn(inst["semantic"]["names"][0], inst["question"])
        self.assertNotEqual(by["describe-institution"]["subjects"], inst["subjects"])
        # Abstention controls.
        unk = by["unknown-person-abstention"]
        self.assertTrue(unk["intended"]["abstain"])
        self.assertEqual(unk["intended"]["identity"], [{"query": "Zorvath Quillenbeck", "status": "NOT_FOUND"}])
        self.assertEqual(by["unconfigured-window-abstention"]["intended"]["window"], "2010-2014")
        # Every name-form subject is used once; no structurally incomplete researcher is a subject.
        subj = [s for x in ldoc["questions"] if x["template"] not in ("who-works-on-topic", "most-coauthors-on-topic",
                                                                      "institution-most-publications", "describe-institution")
                for s in x["subjects"]]
        # The two shortest-path questions share their source by design; every other subject appears once.
        src = by["shortest-path-distance-2"]["subjects"][0]
        self.assertEqual(by["shortest-path-distance-3"]["subjects"][0], src)
        self.assertEqual(len(subj) - 1, len(set(subj)))
        self.assertNotIn(rid(7), subj)

    def test_rebuild_is_byte_identical_and_check(self):
        _q, _l, q1, l1 = self.build()
        _q, _l, q2, l2 = self.build()
        self.assertEqual((q1, l1), (q2, l2))
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(bl.main(["--exp-dir", self.exp]), 0)
            self.assertEqual(bl.main(["--exp-dir", self.exp, "--check"]), 0)
        lp = os.path.join(self.exp, "labels.json")
        with open(lp, "a", encoding="utf-8") as f:
            f.write(" ")
        with contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(bl.main(["--exp-dir", self.exp, "--check"]), 1)

    def test_runner_question_rules(self):
        ok = {"schemaVersion": "scholarchain-question-set-v1", "questions": [{"questionId": "q01", "question": "Who?"}]}
        bl.check_runner_rules(ok, json.dumps(ok))
        for bad in ("a\\b", "see https://x", "run $(x)", "tick `x`", "line sep", "   ", "x" * 501, "bell\u0007"):
            doc = {"schemaVersion": "scholarchain-question-set-v1", "questions": [{"questionId": "q01", "question": bad}]}
            with self.assertRaises(bl.BuildError, msg=repr(bad)):
                bl.check_runner_rules(doc, json.dumps(doc))
        doc = {"schemaVersion": "scholarchain-question-set-v1", "questions": [{"questionId": "Q1", "question": "Who?"}]}
        with self.assertRaises(bl.BuildError):
            bl.check_runner_rules(doc, json.dumps(doc))

    def test_missing_or_changed_extract_refused(self):
        with self.assertRaises(bl.BuildError):
            bl.load_extract(self.exp)
        ex.extract(self.exp)
        man_path = os.path.join(self.exp, "inputs", "extract", "extract-manifest.json")
        with open(man_path, encoding="utf-8") as f:
            man = json.load(f)
        # An extract file whose content differs from its recorded uncompressed sha256 is refused.
        p = os.path.join(self.exp, "inputs", "extract", "coauthor-edges.jsonl.gz")
        with gzip.open(p, "rb") as f:
            data = f.read()
        with gzip.open(p, "wb") as f:
            f.write(data.replace(b",1]", b",2]", 1))
        with self.assertRaises(bl.BuildError) as cm:
            bl.load_extract(self.exp)
        self.assertIn("uncompressed sha256", str(cm.exception))
        with gzip.open(p, "wb") as f:
            f.write(data)
        bl.load_extract(self.exp)  # restored: accepted again
        # A manifest without one of the five files is refused with the reason.
        man["files"].pop("graph-nodes")
        with open(man_path, "w", encoding="utf-8") as f:
            json.dump(man, f)
        with self.assertRaises(bl.BuildError) as cm:
            bl.load_extract(self.exp)
        self.assertIn("graph-nodes", str(cm.exception))

    def test_extract_refuses_an_edge_id_off_the_core_formula(self):
        # Rewrite one exported coauthor edge with a foreign ID (and fix up SHA256SUMS and the export manifest, as a
        # consistent but wrong export would be): the extract refuses, because it drops edge IDs only after checking all.
        inputs = os.path.join(self.exp, "inputs")
        rel = "coauthor-edges/part-00000.jsonl.gz"
        with gzip.open(os.path.join(inputs, rel), "rt", encoding="utf-8") as f:
            rows = [json.loads(x) for x in f]
        rows[0]["edgeId"] = "coauthor-" + "0" * 64
        data = gz_lines(rows)
        with open(os.path.join(inputs, rel), "wb") as f:
            f.write(data)
        sha = hashlib.sha256(data).hexdigest()
        with open(os.path.join(inputs, "_manifest.json"), encoding="utf-8") as f:
            man = json.load(f)
        for fl in man["datasets"]["coauthor-edges"]["files"]:
            if fl["path"].endswith(rel):
                fl.update({"sha256": sha, "bytes": len(data)})
        with open(os.path.join(inputs, "_manifest.json"), "w", encoding="utf-8") as f:
            json.dump(man, f)
        sums = {}
        with open(os.path.join(inputs, "SHA256SUMS"), encoding="utf-8") as f:
            for line in f:
                h, p = line.rstrip("\n").split("  ", 1)
                sums[p] = h
        sums[rel] = sha
        with open(os.path.join(inputs, "_manifest.json"), "rb") as f:
            sums["_manifest.json"] = hashlib.sha256(f.read()).hexdigest()
        with open(os.path.join(inputs, "SHA256SUMS"), "w", encoding="utf-8") as f:
            f.writelines(f"{sums[p]}  {p}\n" for p in sorted(sums))
        with self.assertRaises(ex.ExtractError) as cm:
            ex.extract(self.exp)
        self.assertIn("does not follow the core CoauthorEdgeId formula", str(cm.exception))

    def test_inputs_provenance(self):
        prefix = "graph/spark-graph-analytics/run=r/load-exports"
        inputs = os.path.join(self.exp, "inputs")
        with open(os.path.join(inputs, "_manifest.json"), encoding="utf-8") as f:
            man = json.load(f)
        rows = [f"{prefix}/_manifest.json\t\"e0\"\tv0\t{os.path.getsize(os.path.join(inputs, '_manifest.json'))}\tt"]
        for d in ("researcher-metrics", "graph-edges"):
            for fl in man["datasets"][d]["files"]:
                rel = fl["path"].split("load-exports/", 1)[1]
                rows.append(f"{prefix}/{rel}\t\"etag\"\tv1\t{fl['bytes']}\t2026-11-26T05:39:52+00:00")
        with open(os.path.join(inputs, "s3-head-objects.tsv"), "w", encoding="utf-8") as f:
            f.write("\n".join(rows) + "\n")
        rm = os.path.join(self.base, pv.RUN_MANIFEST)
        os.makedirs(os.path.dirname(rm))
        with open(rm, "w", encoding="utf-8") as f:
            f.write("{}")
        out = pv.build(self.exp, "in-repo", "b", prefix, "RoleName", "t0", "t1", "aws-cli/2",
                       ["researcher-metrics", "graph-edges"], repo=self.base)
        self.assertEqual(len(out["objects"]), 5)
        self.assertEqual(out["principalName"], "RoleName")
        self.assertEqual(out["datasetRecordCounts"]["graph-edges"], 101)
        with self.assertRaises(ValueError):
            pv.build(self.exp, "in-repo", "b", prefix, "RoleName", "t0", "t1", "aws-cli/2", ["coauthor-edges"],
                     repo=self.base)


if __name__ == "__main__":
    unittest.main(verbosity=2)
