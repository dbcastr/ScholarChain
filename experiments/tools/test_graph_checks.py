#!/usr/bin/env python3
"""Self-test of experiments/tools/graph_checks.py on hand-checkable synthetic graphs with seeded defects, in a temporary
directory. Owner: experiment-engineer.

    python3 -I experiments/tools/test_graph_checks.py

Graph of window 2000-2001 (extract form): triangle 0-1-2 with pendant 3 on 2, isolated 4. By hand: degree 2,2,3,1,0;
weighted degree 3,3,3,1,0 (edge 0-1 has 2 joint works); coreness 2,2,2,1,0; components {0,1,2,3} and {4};
communities A={0,1}, B={2,3}, C={4}: 2 cross-community edges, cross-community degree 1,1,2,0,0. Seeded defects: a wrong
distinctCoauthorCount (researcher 0), a wrong coreness (researcher 3), a wrong community count in the "Spark" report.
Export: a dangling AUTHORED edge, a duplicate node ID, a self-pair, a wrong joint count, a supporting work outside the
team source, a provenance record bound to another run. Raw-source audit: a dblp record with an HTML entity and a homonym
number. Then derive: tables, intervals, raw untouched, a second derivation byte-identical, output inside raw refused.
"""

import json
import os
import sys
import unittest

sys.dont_write_bytecode = True  # no __pycache__ in the repository: the collector refuses an untracked file
HERE = os.path.dirname(os.path.realpath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import extract_inputs  # noqa: E402
import graph_checks as g  # noqa: E402
import p16common as c  # noqa: E402
import p16testkit as kit  # noqa: E402


def metric(r, dcc, wd, comp, csize, comm, commsize, bridge, core):
    return {"r": r, "windowStartYear": 2000, "windowEndYear": 2001, "distinctCoauthorCount": dcc, "weightedDegree": wd,
            "componentId": comp, "componentSize": csize, "communityId": comm, "communitySize": commsize,
            "bridgeScore": bridge, "coreness": core, "degreeMeasuresComplete": True, "structuralMeasuresComplete": True}


METRICS = [metric(0, 5, 3, "c1", 4, "A", 2, 1, 2), metric(1, 2, 3, "c1", 4, "A", 2, 1, 2),
           metric(2, 3, 3, "c1", 4, "B", 2, 2, 2), metric(3, 1, 1, "c1", 4, "B", 2, 0, 2),
           metric(4, 0, 0, "c2", 1, "C", 1, 0, 0)]
EDGES = [(0, 1, 2000, 2001, 2), (0, 2, 2000, 2001, 1), (1, 2, 2000, 2001, 1), (2, 3, 2000, 2001, 1)]
REPORT = {"2000-2001": {"components": {"count": 2}, "maxCoreness": 2, "communities": {"count": 4, "crossCommunityEdges": 2}}}


def by_check(rec):
    return {(r["group"], r["check"]): r for r in rec.rows}


class MetricChecks(unittest.TestCase):
    def setUp(self):
        self.rec = g.Recorder(1000)
        g.metric_checks(self.rec, METRICS, EDGES, REPORT, [("2000-2001", 0, 3, 2, "qa", 6), ("2000-2001", 0, 4, None, "qb", 6)],
                        seed=1, sample_pairs=20)
        self.r = by_check(self.rec)

    def test_degree_and_weighted(self):
        d = self.r[("degree", "distinctCoauthorCount equals distinct neighbours")]
        self.assertEqual((d["compared"], d["failed"], d["failingIds"]), (5, 1, ["0"]))
        self.assertEqual(self.r[("degree", "weightedDegree equals the sum of jointPublicationCount")]["failed"], 0)

    def test_components_core_communities_bridges(self):
        self.assertEqual(self.r[("components", "componentSize equals the recomputed component size")]["failed"], 0)
        part = self.r[("components", "componentId partition equals the recomputed partition")]
        self.assertEqual((part["failed"], part["detail"]["computedCount"]), (0, 2))
        k = self.r[("k-core", "coreness equals the recomputed coreness")]
        self.assertEqual(k["failingIds"], ["3"])
        self.assertEqual(k["detail"]["computedMax"], 2)
        comm = self.r[("communities", "community count and cross-community edges equal the Spark window report")]
        self.assertEqual(comm["failingIds"], ["count"])
        self.assertEqual(comm["detail"]["computedCrossCommunityEdges"], 2)
        self.assertEqual(self.r[("bridges", "bridgeScore equals the recomputed cross-community degree (given the "
                                            "exported communities)")]["failed"], 0)

    def test_paths(self):
        seeded = self.r[("paths", "seeded pair: a path exists iff both ends share a componentId")]
        self.assertEqual((seeded["compared"], seeded["failed"]), (20, 0))
        self.assertEqual(self.r[("paths", "e0 path subject qa: BFS hops equal the label (null = none within maxDepth)")]
                         ["detail"]["bfsHops"], 2)
        self.assertEqual(self.r[("paths", "e0 path subject qb: BFS hops equal the label (null = none within maxDepth)")]
                         ["failed"], 0)

    def test_coreness_function(self):
        adj = {0: {1, 2}, 1: {0, 2}, 2: {0, 1, 3}, 3: {2}}
        self.assertEqual(g.coreness({0, 1, 2, 3, 4}, adj), {0: 2, 1: 2, 2: 2, 3: 1, 4: 0})


PROV = {"sources": [{"source": "dblp", "snapshot": "2026-10-03"}], "sourceRecordIds": ["conf/x/A1"], "runId": "run-x",
        "producer": "spark", "producerVersion": "v1", "contentHash": None}


def node(i, t, props=None, prov=PROV):
    return {"nodeId": i, "nodeType": t, "properties": props or {}, "provenance": prov}


def edge(i, t, a, b):
    return {"edgeId": i, "edgeType": t, "fromId": a, "toId": b, "provenance": PROV}


def cedge(a, b, joint, rep, policy="p1"):
    return {"edgeId": extract_inputs.coauthor_edge_id(a, b, 2000, 2001, policy), "researcherA": a, "researcherB": b,
            "windowStartYear": 2000, "windowEndYear": 2001, "jointPublicationCount": joint,
            "representativeWorkIds": rep, "policyVersion": policy, "provenance": PROV}


class ExportChecks(unittest.TestCase):
    def setUp(self):
        d = kit.tmpdir()
        nodes = [node("r1", "Researcher"), node("r2", "Researcher"), node("r3", "Researcher"), node("r3", "Researcher"),
                 node("w1", "Work", {"year": "2000", "primarySource": "dblp", "title": "A Title."}),
                 node("w2", "Work", {"year": "2001", "primarySource": "crossref", "doi": "10.1/x"},
                      dict(PROV, sources=[{"source": "crossref", "snapshot": "2026-11-23"}], sourceRecordIds=["10.1/x"])),
                 node("m1", "AuthorMention", {"workId": "w1", "source": "dblp", "position": "0", "rawName": "Ann Bee"}),
                 node("m2", "AuthorMention", {"workId": "w1", "source": "dblp", "position": "1", "rawName": "Carl Dürr"}),
                 node("m3", "AuthorMention", {"workId": "w1", "source": "dblp", "position": "2", "rawName": "Lost"},
                      dict(PROV, runId="run-other"))]
        edges = [edge("e1", "AUTHORED", "r1", "w1"), edge("e2", "AUTHORED", "r2", "w1"), edge("e3", "AUTHORED", "r1", "w2"),
                 edge("e4", "AUTHORED", "r2", "w2"), edge("e5", "AUTHORED", "r3", "wX"), edge("e6", "RESOLVES_TO", "m1", "r1"),
                 edge("e7", "RESOLVES_TO", "m2", "r2")]
        coauthor = [cedge("r1", "r2", 1, ["w1"]), cedge("r1", "r3", 3, []), cedge("r2", "r2", 1, ["w1"])]
        metrics = [{"researcherId": "r1", "windowStartYear": 2000, "windowEndYear": 2001, "publicationCount": 2,
                    "provenance": PROV}]
        parts = {}
        for name, rows in (("graph-nodes", nodes), ("graph-edges", edges), ("coauthor-edges", coauthor),
                           ("researcher-metrics", metrics)):
            p = os.path.join(d, name + ".jsonl.gz")
            kit.write(p, kit.gz(rows))
            parts[name] = [p]
        self.rec = g.Recorder(1000)
        self.ex = g.export_checks(self.rec, parts, "run-x", {"dblp": "2026-10-03", "crossref": "2026-11-23"}, {"dblp"},
                                  seed=3, prov_k=50, raw_k=50,
                                  spark_counters={"unresolvedAuthorMentions": 1})
        self.r = by_check(self.rec)
        self.d = d

    def test_integrity_duplicates_orphans(self):
        self.assertEqual(self.r[("duplicates", "nodeId is unique")]["failingIds"], ["r3"])
        self.assertEqual(self.r[("integrity", "AUTHORED: both endpoints exist as nodes")]["failingIds"], ["e5"])
        self.assertEqual(self.r[("duplicates", "no self-pair")]["failed"], 1)
        orph = self.r[("orphans", "AuthorMention nodes with a RESOLVES_TO edge")]
        self.assertEqual((orph["failingIds"], orph["detail"]["sparkUnresolvedAuthorMentions"]), (["m3"], 1))
        self.assertEqual(self.r[("orphans", "Researcher nodes with a metric row in some window")]["failingIds"],
                         ["r2", "r3"])

    def test_support(self):
        prim = self.r[("support", "jointPublicationCount equals the supporting works (teamSources filter)")]
        unf = self.r[("support", "jointPublicationCount equals the supporting works (no source filter)")]
        r12 = cedge("r1", "r2", 1, ["w1"])["edgeId"]
        self.assertNotIn(r12, prim["failingIds"])
        self.assertIn(r12, unf["failingIds"])
        self.assertIn(cedge("r1", "r3", 3, [])["edgeId"], prim["failingIds"])
        self.assertEqual(self.r[("duplicates", "edgeId follows the core CoauthorEdgeId formula")]["failed"], 0)

    def test_provenance_sample(self):
        p = self.r[("provenance", "sampled graph-nodes: provenance complete and bound to the graph run")]
        self.assertEqual(p["failed"], 1)
        self.assertIn("m3: runId differs", p["failingIds"][0])

    def test_raw_source_audit(self):
        xml = ('<?xml version="1.0" encoding="ISO-8859-1"?>\n<!DOCTYPE dblp SYSTEM "dblp.dtd">\n<dblp>\n'
               '<inproceedings key="conf/x/A1"><author>Ann Bee 0001</author><author>Carl D&uuml;rr</author>'
               '<author>Lost</author><title>A <i>Title</i>.</title><year>2000</year></inproceedings>\n</dblp>\n')
        kit.write(os.path.join(self.d, "dblp.xml"), xml.encode("latin-1"))
        kit.write(os.path.join(self.d, "cr.jsonl"), b'{"DOI": "10.1/X"}\n')
        kit.write(os.path.join(self.d, "oa.jsonl"), b'{"id": "https://openalex.org/W1", "doi": null}\n')
        rec = g.Recorder(1000)
        g.raw_source_audit(rec, self.ex, os.path.join(self.d, "dblp.xml"), [os.path.join(self.d, "cr.jsonl")],
                           [os.path.join(self.d, "oa.jsonl")])
        r = by_check(rec)
        self.assertEqual(r[("raw-source", "sampled dblp Work: its dblp key is in the 10K dblp file")]["failed"], 0)
        self.assertEqual(r[("raw-source", "sampled dblp Work: title matches the dblp record")]["failed"], 0)
        self.assertEqual(r[("raw-source", "sampled dblp Work: author list matches (homonym number removed)")]["failed"], 0)
        self.assertEqual(r[("raw-source", "sampled dblp Work: author list matches exactly")]["failed"], 1)
        self.assertEqual(r[("raw-source", "sampled DOI Work: its DOI is in the crossref or openalex 10K files")]["failed"], 0)

    def test_served_fidelity(self):
        ev = [{"body": {"evidenceType": "METRIC_RECORD", "evidenceId": "ev1", "content": json.dumps(
            {"researcherId": "r1", "window": {"startYear": 2000, "endYear": 2001}, "publicationCount": 2})}},
              {"body": {"evidenceType": "METRIC_RECORD", "evidenceId": "ev2", "content": json.dumps(
                  {"researcherId": "r1", "window": {"startYear": 2000, "endYear": 2001}, "publicationCount": 9})}}]
        p = os.path.join(self.d, "evidence.jsonl")
        kit.write(p, kit.jsonl(ev))
        rec = g.Recorder(1000)
        g.served_fidelity(rec, p, self.ex["metrics"])
        self.assertEqual(rec.rows[0]["failingIds"], ["ev2: publicationCount"])


class ProvenanceForms(unittest.TestCase):
    """The real export writes provenance sources as '<sourceType>/<snapshot>' strings (_manifest.json "encoding"), and
    the repair 03 consistency rule ties sourceRecordIds to the node ID."""

    def test_string_sources(self):
        good = dict(PROV, sources=["dblp/2026-10-03", "crossref/2026-11-23"])
        self.assertEqual(g.prov_sources(good), [("dblp", "2026-10-03"), ("crossref", "2026-11-23")])
        snaps = {"dblp": "2026-10-03", "crossref": "2026-11-23"}
        self.assertEqual(g.provenance_problems(good, "run-x", snaps), [])
        self.assertEqual(g.provenance_problems(dict(PROV, sources=["dblp/2025-01-01"]), "run-x", snaps),
                         ["snapshot dblp/2025-01-01 differs from the run's 2026-10-03"])
        self.assertEqual(g.provenance_problems(dict(PROV, sources=["orcid/2026-10-01"]), "run-x", snaps),
                         ["source orcid not in the run's datasetSnapshots"])
        self.assertEqual(g.provenance_problems(dict(PROV, sources=[]), "run-x", snaps), ["no source"])

    def test_record_id_consistency(self):
        m = dict(PROV, sources=["dblp/2026-10-03"], sourceRecordIds=["conf/x/A1"])
        self.assertEqual(g.parse_mention_id("mention:dblp:conf/x/A1#2"), ("dblp", "conf/x/A1", 2))
        self.assertIsNone(g.parse_mention_id("mention:dblp:conf/x/A1#02"))
        self.assertIsNone(g.parse_mention_id("mention:web:conf/x/A1#2"))
        self.assertEqual(g.record_id_consistency("mention:dblp:conf/x/A1#2", "AuthorMention", m), [])
        self.assertEqual(g.record_id_consistency("mention:crossref:conf/x/A1#2", "AuthorMention", m),
                         ["sources lack the mention's own dataset crossref"])
        self.assertEqual(g.record_id_consistency("mention:dblp:conf/x/B2#1", "AuthorMention", m),
                         ["sourceRecordIds lack the mention's own record conf/x/B2"])
        self.assertEqual(len(g.record_id_consistency("m1", "AuthorMention", m)), 1)
        self.assertEqual(g.record_id_consistency("dblp:conf/x/A1", "Work", m), [])
        self.assertEqual(g.record_id_consistency("dblp:conf/x/A1", "Work", dict(m, sourceRecordIds=["dblp:conf/x/A1"])),
                         [])
        self.assertEqual(g.record_id_consistency("dblp:conf/x/B2", "Work", m),
                         ["sourceRecordIds do not name the dblp record conf/x/B2"])
        self.assertEqual(g.record_id_consistency("openalex:W7", "Work", dict(m, sourceRecordIds=["https://openalex.org/W7"])),
                         [])
        self.assertIsNone(g.record_id_consistency("doi:10.1/x", "Work", m))
        self.assertIsNone(g.record_id_consistency("orcid:0000-0000-0000-0001", "Researcher", m))

    def test_export_rows(self):
        d = kit.tmpdir()
        ok = dict(PROV, sources=["dblp/2026-10-03"], sourceRecordIds=["conf/x/A1"])
        nodes = [node("dblp:conf/x/A1", "Work", {"year": "2000", "primarySource": "dblp"}, ok),
                 node("dblp:conf/x/B2", "Work", {"year": "2000", "primarySource": "dblp"}, ok),
                 node("doi:10.1/x", "Work", {"year": "2001", "doi": "10.1/x"}, ok),
                 node("mention:dblp:conf/x/A1#1", "AuthorMention", {"workId": "dblp:conf/x/A1"}, ok),
                 node("mention:dblp:conf/x/A1#2", "AuthorMention", {"workId": "dblp:conf/x/A1"},
                      dict(ok, sources=["crossref/2026-01-01"])),
                 node("r1", "Researcher", {}, ok)]
        parts = {}
        for name, rows in (("graph-nodes", nodes), ("graph-edges", []), ("coauthor-edges", []),
                           ("researcher-metrics", [])):
            p = os.path.join(d, name + ".jsonl.gz")
            kit.write(p, kit.gz(rows))
            parts[name] = [p]
        rec = g.Recorder(1000)
        g.export_checks(rec, parts, "run-x", {"dblp": "2026-10-03", "crossref": "2026-11-23"}, {"dblp"}, seed=3,
                        prov_k=50, raw_k=50, spark_counters={})
        r = by_check(rec)
        prov = r[("provenance", "sampled graph-nodes: provenance complete and bound to the graph run")]
        self.assertEqual(prov["failingIds"],
                         ["mention:dblp:conf/x/A1#2: snapshot crossref/2026-01-01 differs from the run's 2026-11-23"])
        cons = r[("provenance", "sampled graph-nodes: sourceRecordIds consistent with the node ID")]
        self.assertEqual((cons["compared"], cons["failed"]), (4, 2))
        self.assertEqual(cons["failingIds"],
                         ["dblp:conf/x/B2: sourceRecordIds do not name the dblp record conf/x/B2",
                          "mention:dblp:conf/x/A1#2: sources lack the mention's own dataset dblp"])
        self.assertEqual(cons["detail"]["notCoveredByRule"], {"Researcher": 1, "Work": 1})


class Collect(unittest.TestCase):
    """collect() wiring: the fixed input ids, the export part prefixes and the raw checks.jsonl it writes."""

    def test_collect_with_stub_ctx(self):
        d = kit.tmpdir()
        paths = {}

        def put(iid, name, data):
            p = os.path.join(d, name)
            kit.write(p, data)
            paths[iid] = p
        ids = ["orcid:0000-0000-0000-0001", "orcid:0000-0000-0000-0002"]
        put("extract-researchers", "r.gz", kit.gz([{"id": i, "name": None} for i in ids]))
        put("extract-researcher-metrics", "m.gz", kit.gz([metric(0, 1, 1, "c", 2, "A", 2, 0, 1),
                                                          metric(1, 1, 1, "c", 2, "A", 2, 0, 1)]))
        put("extract-coauthor-edges", "e.gz", kit.gz([[0, 1, 2000, 2001, 1]]))
        put("a-spark-run-report", "s.json", json.dumps({"windowReports": [], "counters": {}}).encode())
        put("a-run-record", "rr.json", json.dumps({"datasetSnapshots": {"dblp": "2026-10-03"}}).encode())
        put("e0-labels", "l.json", json.dumps({"questions": []}).encode())
        put("e0-evidence", "ev.jsonl", b"")
        put("export-manifest", "man.json", json.dumps({"runId": "run-x"}).encode())
        put("export-graph-nodes-0", "n.gz", kit.gz([node(ids[0], "Researcher"), node(ids[1], "Researcher")]))
        put("export-graph-edges-0", "ge.gz", kit.gz([]))
        put("export-coauthor-edges-0", "ce.gz", kit.gz([cedge(ids[0], ids[1], 1, ["w1"])]))
        put("export-researcher-metrics-0", "rm.gz", kit.gz([]))
        put("dblp-xml", "d.xml", b"<?xml version='1.0'?><dblp></dblp>")
        put("crossref-works-0", "cr.jsonl", b"")
        put("openalex-works-0", "oa.jsonl", b"")
        written = {}

        class Ctx:
            params = {"failingIdCap": 10, "seed": 1, "pathPairSample": 5, "teamSources": ["dblp"],
                      "provenanceSamplePerDataset": 5, "rawSourceSample": 5}
            inputs = {k: {"resolvedPath": v} for k, v in paths.items()}

            def input_path(self, iid):
                return paths[iid]

            def write_raw(self, name, data):
                written[name] = data
        g.collect(Ctx())
        rows = [json.loads(x) for x in written["checks.jsonl"].splitlines()]
        r = {(x["group"], x["check"]): x for x in rows}
        self.assertEqual(r[("degree", "distinctCoauthorCount equals distinct neighbours")]["failed"], 0)
        self.assertEqual(r[("support", "at least one supporting work (teamSources filter)")]["failed"], 1)
        self.assertEqual(r[("raw-source", "sampled dblp Work: its dblp key is in the 10K dblp file")]["compared"], 0)


class Derive(unittest.TestCase):
    def test_tables(self):
        repo = kit.tmpdir()
        rec = g.Recorder(2)
        rec.add("degree", "x", 31, [], "1936-2026")
        rec.add("integrity", "y", 5, ["a", "b", "c"])
        raw = kit.make_run(repo, "p16-graph-integrity", "p16-graph-integrity-r1", "offline-graph-integrity",
                           {"checks.jsonl": kit.jsonl(rec.rows)})
        before = kit.raw_snapshot(raw)
        out = g.derive(raw)
        rows = kit.read_csv(os.path.join(out, "metric_recompute.csv"))
        self.assertEqual(rows[0]["cp_low"], c.fmt(0.025 ** (1 / 31)))
        integ = kit.read_csv(os.path.join(out, "integrity.csv"))[0]
        self.assertEqual((integ["failed"], integ["capped"], integ["descriptive"]), ("3", "true", "true"))
        first = {f: c.sha256_file(os.path.join(out, f)) for f in os.listdir(out)}
        g.derive(raw)
        self.assertEqual(first, {f: c.sha256_file(os.path.join(out, f)) for f in os.listdir(out)})
        self.assertEqual(before, kit.raw_snapshot(raw))
        self.assertEqual(g.main(["derive", raw, "--out", os.path.join(raw, "x")]), 3)


if __name__ == "__main__":
    unittest.main()
