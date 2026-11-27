#!/usr/bin/env python3
"""Phase 16 group 2 (graph correctness): independent checks of the p15-10k-07 graph. Owner: experiment-engineer.
Standard library only. Version graph-checks-v2 (PLAN.md 3.2 and 3.4; v2 = repair 03: the sourceRecordIds-to-node-ID
consistency check, record_id_consistency).

Two modes:
  - collect (called by offline_run.py, kind offline-graph-integrity): reads the pinned inputs and writes
    raw/checks.jsonl, one JSON object per check: {"group", "check", "window", "compared", "passed", "failed",
    "failingIds" (capped), "capped", "detail"}. Nothing here reads a Spark output to obtain an expected value: the
    expected values are recomputed from the definitions in the Spark run report's policy block.
  - derive:  python3 -I experiments/tools/graph_checks.py derive experiments/p16-graph-integrity/raw/<run_id> [--out DIR]
    writes integrity.csv, duplicates.csv, orphans.csv, edge_support.csv, metric_recompute.csv, provenance_audit.csv,
    summary.md and derived-manifest.json (default experiments/p16-evaluation/derived/<run_id>/). Pass rates carry the
    Clopper-Pearson 95 % interval (and Wilson when n >= 10); a sampled audit's interval assumes independent draws.

Input ids (manifest p16-graph-integrity):
  extract-manifest, extract-researchers, extract-researcher-metrics, extract-coauthor-edges, extract-graph-edges
      the committed e0 extract (experiments/e0-fused-retrieval/inputs/extract/)
  export-sums, export-manifest, export-<dataset>-<n>
      the committed SHA256SUMS and _manifest.json, and the full export parts (root "export", pinned by SHA256SUMS)
  a-spark-run-report, a-run-record     experiment A raw (policy, window reports, counters, dataset snapshots)
  e0-evidence, e0-labels               e0 raw evidence.jsonl (served-value fidelity) and labels.json (path subjects)
  dblp-sums, dblp-xml, crossref-sums, crossref-works-<n>, openalex-sums, openalex-works-<n>
      the local 10K input subset (root "dataset-cache"), each data file pinned by its SHA256SUMS, whose own sha256 is
      the dataset-manifest.yaml value

Pre-registered expectations (a disagreement is a finding for its owner, never a label change):
  - edge endpoint types: EXPECTED_ENDPOINTS below;
  - coauthor support: the Works both endpoints AUTHORED, with the Work node's year inside the window and (primary) the
    Work's primarySource in teamSources (dblp; teams come from dblp only), must number jointPublicationCount and
    contain every representativeWorkId; the unfiltered variant is reported next to it;
  - degree = distinct neighbours, weightedDegree = sum of jointPublicationCount, components by union-find, coreness by
    peeling, communitySize = members of the community in the window, cross-community degree = neighbours in another
    community (unweighted, bridge-cross-community-degree-v1), path found iff both ends share a componentId;
  - dblp record match: title equal after Unicode NFC, case-folding, whitespace collapse and one trailing '.' removed;
    year equal; author list equal in order after removing a trailing dblp homonym number (' 0001'); the exact author
    comparison is reported next to it.
"""

from __future__ import annotations

import argparse
import collections
import gzip
import hashlib
import heapq
import html.entities
import json
import os
import random
import re
import sys
import unicodedata
import xml.etree.ElementTree as ET

sys.dont_write_bytecode = True  # no __pycache__ in the repository: the collector refuses an untracked file
HERE = os.path.dirname(os.path.realpath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import p16common as c  # noqa: E402

VERSION = "graph-checks-v2"
EXPECTED_ENDPOINTS = {
    "AUTHORED": ({"Researcher", "AuthorMention"}, {"Work"}),
    "RESOLVES_TO": ({"AuthorMention"}, {"Researcher"}),
    "PUBLISHED_IN": ({"Work"}, {"Venue"}),
    "HAS_TOPIC": ({"Work", "Researcher"}, {"Topic"}),
    "AFFILIATED_WITH": ({"Researcher", "AuthorMention"}, {"Institution"}),
    "COAUTHORED_WITH": ({"Researcher"}, {"Researcher"}),
}
XML_BUILTIN = {"amp", "lt", "gt", "quot", "apos"}


class Recorder:
    def __init__(self, cap):
        self.cap, self.rows = cap, []

    def add(self, group, check, compared, failing, window=None, detail=None):
        failing = sorted(set(map(str, failing)))
        self.rows.append({"group": group, "check": check, "window": window, "compared": compared,
                          "passed": compared - len(failing), "failed": len(failing),
                          "failingIds": failing[:self.cap], "capped": len(failing) > self.cap, "detail": detail or {}})


# ---- extract-based metric recomputation ------------------------------------------------------------------------

def gz_lines(path):
    with gzip.open(path, "rt", encoding="utf-8") as f:
        for line in f:
            if line.strip():
                yield json.loads(line)


def window_key(s, e):
    return f"{s}-{e}"


def components(nodes, adj):
    parent = {n: n for n in nodes}

    def find(x):
        while parent[x] != x:
            parent[x] = parent[parent[x]]
            x = parent[x]
        return x
    for a, nbrs in adj.items():
        for b in nbrs:
            ra, rb = find(a), find(b)
            if ra != rb:
                parent[max(ra, rb)] = min(ra, rb)
    return {n: find(n) for n in nodes}


def coreness(nodes, adj):
    """Batagelj-Zaversnik peeling on the simple undirected graph (distinct neighbours)."""
    deg = {n: len(adj.get(n, ())) for n in nodes}
    buckets = collections.defaultdict(set)
    for n, d in deg.items():
        buckets[d].add(n)
    core, k, removed = {}, 0, set()
    remaining = len(nodes)
    while remaining:
        d = min(b for b, s in buckets.items() if s)
        k = max(k, d)
        n = buckets[d].pop()
        core[n] = k
        removed.add(n)
        remaining -= 1
        for m in adj.get(n, ()):
            if m not in removed:
                buckets[deg[m]].discard(m)
                deg[m] -= 1
                buckets[deg[m]].add(m)
    return core


def bfs_distance(adj, a, b):
    if a == b:
        return 0
    seen, frontier, d = {a}, [a], 0
    while frontier:
        d += 1
        nxt = []
        for x in frontier:
            for y in adj.get(x, ()):
                if y == b:
                    return d
                if y not in seen:
                    seen.add(y)
                    nxt.append(y)
        frontier = nxt
    return None


def metric_checks(rec: Recorder, metrics, edges, window_reports, path_pairs=(), seed=0, sample_pairs=0):
    """metrics: [{r, windowStartYear, windowEndYear, distinctCoauthorCount, weightedDegree, componentId, componentSize,
    communityId, communitySize, bridgeScore, coreness, degreeMeasuresComplete, structuralMeasuresComplete}];
    edges: [(a, b, start, end, joint)]; window_reports: {window: spark windowReport}; path_pairs: [(window, a, b,
    expected hops or None, label, maxDepth)]."""
    by_w = collections.defaultdict(list)
    for m in metrics:
        by_w[window_key(m["windowStartYear"], m["windowEndYear"])].append(m)
    adj_w = collections.defaultdict(lambda: collections.defaultdict(set))
    wdeg_w = collections.defaultdict(lambda: collections.defaultdict(int))
    for a, b, s, e, j in edges:
        w = window_key(s, e)
        adj_w[w][a].add(b)
        adj_w[w][b].add(a)
        wdeg_w[w][a] += j
        wdeg_w[w][b] += j
    for w in sorted(by_w):
        rows = by_w[w]
        nodes = {m["r"] for m in rows}
        adj, wdeg = adj_w[w], wdeg_w[w]
        edge_nodes = set(adj)
        rec.add("closure", "edge endpoints have a metric row in the window", len(edge_nodes), edge_nodes - nodes, w)
        rec.add("degree", "distinctCoauthorCount equals distinct neighbours", len(rows),
                [m["r"] for m in rows if m["distinctCoauthorCount"] != len(adj.get(m["r"], ()))], w)
        rec.add("degree", "distinctCoauthorCount equals distinct neighbours (degreeMeasuresComplete rows)",
                sum(1 for m in rows if m.get("degreeMeasuresComplete")),
                [m["r"] for m in rows if m.get("degreeMeasuresComplete")
                 and m["distinctCoauthorCount"] != len(adj.get(m["r"], ()))], w)
        rec.add("degree", "weightedDegree equals the sum of jointPublicationCount", len(rows),
                [m["r"] for m in rows if abs(float(m["weightedDegree"]) - wdeg.get(m["r"], 0)) > 1e-9], w)
        comp = components(nodes, {n: adj.get(n, set()) & nodes for n in nodes})
        members = collections.defaultdict(set)
        for n, root in comp.items():
            members[root].add(n)
        by_cid = collections.defaultdict(set)
        for m in rows:
            by_cid[m["componentId"]].add(m["r"])
        rec.add("components", "componentSize equals the recomputed component size", len(rows),
                [m["r"] for m in rows if m["componentSize"] != len(members[comp[m["r"]]])], w)
        computed_parts = {frozenset(s) for s in members.values()}
        exported_parts = {frozenset(s) for s in by_cid.values()}
        rec.add("components", "componentId partition equals the recomputed partition", len(exported_parts),
                [min(s) for s in exported_parts - computed_parts], w,
                {"computedCount": len(computed_parts), "exportedCount": len(exported_parts),
                 "sparkReportCount": ((window_reports.get(w) or {}).get("components") or {}).get("count")})
        cores = coreness(nodes, {n: adj.get(n, set()) & nodes for n in nodes})
        with_core = [m for m in rows if m.get("coreness") is not None]
        rec.add("k-core", "coreness equals the recomputed coreness", len(with_core),
                [m["r"] for m in with_core if m["coreness"] != cores[m["r"]]], w,
                {"computedMax": max(cores.values(), default=None),
                 "sparkReportMax": (window_reports.get(w) or {}).get("maxCoreness")})
        comm = {m["r"]: m.get("communityId") for m in rows}
        comm_members = collections.Counter(v for v in comm.values() if v is not None)
        with_comm = [m for m in rows if m.get("communityId") is not None]
        rec.add("communities", "communitySize equals the members of the community in the window", len(with_comm),
                [m["r"] for m in with_comm if m.get("communitySize") != comm_members[m["communityId"]]], w)
        cross = sum(1 for a in adj for b in adj[a] if a < b and comm.get(a) is not None and comm.get(b) is not None
                    and comm[a] != comm[b])
        rep = (window_reports.get(w) or {}).get("communities") or {}
        rec.add("communities", "community count and cross-community edges equal the Spark window report", 2,
                [x for x, ok in (("count", rep.get("count") == len(comm_members)),
                                 ("crossCommunityEdges", rep.get("crossCommunityEdges") == cross)) if not ok], w,
                {"computedCount": len(comm_members), "computedCrossCommunityEdges": cross,
                 "sparkReportCount": rep.get("count"), "sparkReportCrossCommunityEdges": rep.get("crossCommunityEdges")})
        bridged = [m for m in rows if m.get("bridgeScore") is not None]
        ccd = {n: sum(1 for x in adj.get(n, ()) if comm.get(x) is not None and comm.get(n) is not None
                      and comm[x] != comm[n]) for n in nodes}
        rec.add("bridges", "bridgeScore equals the recomputed cross-community degree (given the exported communities)",
                len(bridged), [m["r"] for m in bridged if abs(float(m["bridgeScore"]) - ccd[m["r"]]) > 1e-9], w)
        if sample_pairs:
            rng = random.Random(f"{seed}:{w}")
            ordered = sorted(nodes)
            pairs = [(rng.choice(ordered), rng.choice(ordered)) for _ in range(sample_pairs)] if ordered else []
            cid = {m["r"]: m["componentId"] for m in rows}
            bad, found, hops = [], 0, []
            for a, b in pairs:
                d = bfs_distance(adj, a, b)
                if (d is not None) != (cid[a] == cid[b]):
                    bad.append(f"{a}-{b}")
                if d is not None:
                    found += 1
                    hops.append(d)
            rec.add("paths", "seeded pair: a path exists iff both ends share a componentId", len(pairs), bad, w,
                    {"found": found, "meanHops": (sum(hops) / len(hops)) if hops else None,
                     "sparkReportPaths": (window_reports.get(w) or {}).get("paths")})
    for w, a, b, expected, label, max_depth in path_pairs:
        d = bfs_distance(adj_w[w], a, b)
        ok = d == expected or (expected is None and (d is None or (max_depth is not None and d > max_depth)))
        rec.add("paths", f"e0 path subject {label}: BFS hops equal the label (null = none within maxDepth)", 1,
                [] if ok else [f"{a}-{b}"], w, {"bfsHops": d, "labelHops": expected, "maxDepth": max_depth})


# ---- full export checks ----------------------------------------------------------------------------------------

def sample_key(seed, ident):
    return hashlib.sha256(f"{seed}:{ident}".encode("utf-8")).hexdigest()


class Sampler:
    """Seeded sample of k items: the k smallest sha256(seed:id). Deterministic and one-pass."""

    def __init__(self, seed, k):
        self.seed, self.k, self.heap = seed, k, []

    def offer(self, ident, item):
        key = sample_key(self.seed, ident)
        entry = (_Neg(key), ident, item)
        if len(self.heap) < self.k:
            heapq.heappush(self.heap, entry)
        elif key < self.heap[0][0].v:
            heapq.heapreplace(self.heap, entry)

    def items(self):
        return [(e[1], e[2]) for e in sorted(self.heap, key=lambda e: e[0].v)]


class _Neg:
    __slots__ = ("v",)

    def __init__(self, v):
        self.v = v

    def __lt__(self, other):
        return self.v > other.v


def prov_sources(p):
    out = []
    for s in (p or {}).get("sources") or []:
        if isinstance(s, dict):
            out.append((s.get("source"), s.get("snapshot")))
        elif isinstance(s, str) and "/" in s:
            out.append(tuple(s.rsplit("/", 1)))
        else:
            out.append((str(s), None))
    return out


def provenance_problems(p, run_id, snapshots):
    probs = []
    if not isinstance(p, dict):
        return ["provenance missing"]
    if not prov_sources(p):
        probs.append("no source")
    for src, snap in prov_sources(p):
        if src in snapshots and snap != snapshots[src]:
            probs.append(f"snapshot {src}/{snap} differs from the run's {snapshots[src]}")
        if src not in snapshots:
            probs.append(f"source {src} not in the run's datasetSnapshots")
    if p.get("runId") != run_id:
        probs.append("runId differs from the graph run")
    if not p.get("producer") or not p.get("producerVersion"):
        probs.append("producer or producerVersion missing")
    if not p.get("sourceRecordIds"):
        probs.append("sourceRecordIds empty")
    return probs


SOURCE_WIRES = ("dblp", "openalex", "orcid", "crossref", "opencitations")  # core SourceType wires (Enums.scala:29-36)


def parse_mention_id(node_id):
    """(source, sourceRecordId, position) of a core AuthorMentionId `mention:<source>:<sourceRecordId>#<position>`
    (StableIds.scala AuthorMentionId.parse: first ':' after the prefix, last '#'), else None."""
    if not isinstance(node_id, str) or not node_id.startswith("mention:"):
        return None
    rest = node_id[len("mention:"):]
    colon, hsh = rest.find(":"), rest.rfind("#")
    if colon <= 0 or hsh <= colon + 1:
        return None
    src, rid, pos = rest[:colon], rest[colon + 1:hsh], rest[hsh + 1:]
    bad_pos = not pos.isdigit() or pos.startswith("0") or len(pos) > 9
    if src not in SOURCE_WIRES or bad_pos or any(ch.isspace() for ch in rid):
        return None
    return src, rid, int(pos)


def record_id_consistency(node_id, node_type, prov):
    """PLAN.md 3.2: sourceRecordIds consistent with the node ID. Returns None when the pre-registered rule does not
    apply to the node, else the list of problems (empty when consistent). Rules, from the core ID formulas:
      AuthorMention  the node ID must parse as a core AuthorMentionId, its sourceRecordId must be in sourceRecordIds
                     and its source must be in sources (Bibliographic.scala:63-65, Provenance.checkOwnSource);
      Work dblp:<key>          <key> or dblp:<key> is in sourceRecordIds;
      Work openalex:<W id>     <W id>, openalex:<W id> or https://openalex.org/<W id> is in sourceRecordIds.
    Not covered (counted in the check's detail): doi:, omid: and sc-work: Works (the DOI or the hash does not name a
    source record by itself), Researchers and every other node type (derived records whose sourceRecordIds are upstream
    ScholarChain IDs)."""
    p = prov if isinstance(prov, dict) else {}
    srids = set(p.get("sourceRecordIds") or [])
    if node_type == "AuthorMention":
        parsed = parse_mention_id(node_id)
        if parsed is None:
            return ["nodeId is not a core AuthorMentionId (mention:<source>:<sourceRecordId>#<position>)"]
        src, rid, _pos = parsed
        probs = []
        if rid not in srids:
            probs.append(f"sourceRecordIds lack the mention's own record {rid}")
        if src not in [s for s, _ in prov_sources(p)]:
            probs.append(f"sources lack the mention's own dataset {src}")
        return probs
    if node_type == "Work" and isinstance(node_id, str):
        for prefix, forms in (("dblp:", lambda k: {k, "dblp:" + k}),
                              ("openalex:", lambda w: {w, "openalex:" + w, "https://openalex.org/" + w})):
            if node_id.startswith(prefix):
                key = node_id[len(prefix):]
                return [] if forms(key) & srids else [f"sourceRecordIds do not name the {prefix[:-1]} record {key}"]
    return None


def export_checks(rec: Recorder, parts, run_id, snapshots, team_sources, seed, prov_k, raw_k, spark_counters):
    """parts: {dataset: [paths]}. Returns the sampled Work records and mention index for the raw-source audit."""
    node_type, dup_nodes = {}, []
    works, mentions = {}, collections.defaultdict(list)
    samplers = {d: Sampler(seed, prov_k) for d in ("graph-nodes", "graph-edges", "coauthor-edges", "researcher-metrics")}
    work_sampler, doi_sampler = Sampler(f"{seed}:dblp-works", raw_k), Sampler(f"{seed}:doi-works", raw_k)
    for n in (x for p in parts["graph-nodes"] for x in gz_lines(p)):
        nid, t = n.get("nodeId"), n.get("nodeType")
        if nid in node_type:
            dup_nodes.append(nid)
        node_type[nid] = t
        props = n.get("properties") or {}
        samplers["graph-nodes"].offer(nid, {"id": nid, "type": t, "provenance": n.get("provenance")})
        if t == "Work":
            year = props.get("year")
            works[nid] = {"year": int(year) if year and str(year).isdigit() else None,
                          "primarySource": props.get("primarySource"), "title": props.get("title"),
                          "doi": props.get("doi"), "sourceRecordIds": (n.get("provenance") or {}).get("sourceRecordIds")
                          or [], "sources": [s for s, _ in prov_sources(n.get("provenance"))]}
            if props.get("primarySource") == "dblp":
                work_sampler.offer(nid, nid)
            if props.get("doi"):
                doi_sampler.offer(nid, nid)
        elif t == "AuthorMention":
            if props.get("workId"):
                mentions[props["workId"]].append((props.get("source"), int(props.get("position") or 0),
                                                  props.get("rawName")))
    rec.add("duplicates", "nodeId is unique", len(node_type) + len(dup_nodes), dup_nodes)
    types = collections.Counter(node_type.values())

    edge_ids, dup_edges = set(), []
    missing, wrongtype = collections.defaultdict(list), collections.defaultdict(list)
    counts = collections.Counter()
    authored_r, authored_works, resolves_from, resolves_to = collections.defaultdict(set), set(), set(), set()
    for e in (x for p in parts["graph-edges"] for x in gz_lines(p)):
        eid, t, a, b = e.get("edgeId"), e.get("edgeType"), e.get("fromId"), e.get("toId")
        counts[t] += 1
        if eid in edge_ids:
            dup_edges.append(eid)
        edge_ids.add(eid)
        samplers["graph-edges"].offer(eid, {"id": eid, "type": t, "provenance": e.get("provenance")})
        if a not in node_type or b not in node_type:
            missing[t].append(eid)
        elif t in EXPECTED_ENDPOINTS:
            fa, fb = EXPECTED_ENDPOINTS[t]
            if node_type[a] not in fa or node_type[b] not in fb:
                wrongtype[t].append(eid)
        if t == "AUTHORED":
            authored_works.add(b)
            if node_type.get(a) == "Researcher":
                authored_r[a].add(b)
        elif t == "RESOLVES_TO":
            resolves_from.add(a)
            resolves_to.add(b)
    rec.add("duplicates", "graph edgeId is unique", sum(counts.values()), dup_edges)
    for t in sorted(counts):
        rec.add("integrity", f"{t}: both endpoints exist as nodes", counts[t], missing[t])
        if t in EXPECTED_ENDPOINTS:
            rec.add("integrity", f"{t}: endpoint types as pre-registered", counts[t] - len(missing[t]), wrongtype[t],
                    detail={"expected": [sorted(EXPECTED_ENDPOINTS[t][0]), sorted(EXPECTED_ENDPOINTS[t][1])]})

    researchers = {n for n, t in node_type.items() if t == "Researcher"}
    rec.add("orphans", "Researcher nodes with a RESOLVES_TO or an AUTHORED edge", len(researchers),
            [r for r in researchers if r not in resolves_to and r not in authored_r])
    work_ids = [n for n, t in node_type.items() if t == "Work"]
    rec.add("orphans", "Work nodes with an AUTHORED edge", len(work_ids), [w for w in work_ids if w not in authored_works])
    mention_ids = [n for n, t in node_type.items() if t == "AuthorMention"]
    unresolved = [m for m in mention_ids if m not in resolves_from]
    rec.add("orphans", "AuthorMention nodes with a RESOLVES_TO edge", len(mention_ids), unresolved,
            detail={"sparkUnresolvedAuthorMentions": spark_counters.get("unresolvedAuthorMentions")})

    import extract_inputs  # the frozen core CoauthorEdgeId formula, as used by the e0 extract
    pair_seen, ce_ids = set(), set()
    ce = {"dup_id": [], "dup_pair": [], "self": [], "order": [], "formula": [], "endpoint": [], "count": 0}
    support = {"primary": {"eq": [], "rep": [], "none": []}, "unfiltered": {"eq": [], "rep": [], "none": []}}
    for e in (x for p in parts["coauthor-edges"] for x in gz_lines(p)):
        ce["count"] += 1
        eid, a, b, s, w_end = e["edgeId"], e["researcherA"], e["researcherB"], e["windowStartYear"], e["windowEndYear"]
        samplers["coauthor-edges"].offer(eid, {"id": eid, "type": "coauthor-edge", "provenance": e.get("provenance")})
        if eid in ce_ids:
            ce["dup_id"].append(eid)
        ce_ids.add(eid)
        key = (min(a, b), max(a, b), s, w_end)
        if key in pair_seen:
            ce["dup_pair"].append(eid)
        pair_seen.add(key)
        if a == b:
            ce["self"].append(eid)
        if not a < b:
            ce["order"].append(eid)
        if eid != extract_inputs.coauthor_edge_id(a, b, s, w_end, e["policyVersion"]):
            ce["formula"].append(eid)
        if node_type.get(a) != "Researcher" or node_type.get(b) != "Researcher":
            ce["endpoint"].append(eid)
        shared = authored_r.get(a, set()) & authored_r.get(b, set())
        for variant in ("primary", "unfiltered"):
            sup = {wid for wid in shared if wid in works and works[wid]["year"] is not None
                   and s <= works[wid]["year"] <= w_end
                   and (variant == "unfiltered" or works[wid]["primarySource"] in team_sources)}
            if len(sup) != e["jointPublicationCount"]:
                support[variant]["eq"].append(eid)
            if not set(e.get("representativeWorkIds") or []) <= sup:
                support[variant]["rep"].append(eid)
            if not sup:
                support[variant]["none"].append(eid)
    n = ce["count"]
    rec.add("duplicates", "coauthor edgeId is unique", n, ce["dup_id"])
    rec.add("duplicates", "canonical pair is unique per window", n, ce["dup_pair"])
    rec.add("duplicates", "no self-pair", n, ce["self"])
    rec.add("duplicates", "canonical order researcherA < researcherB", n, ce["order"])
    rec.add("duplicates", "edgeId follows the core CoauthorEdgeId formula", n, ce["formula"])
    rec.add("integrity", "coauthor edge endpoints are Researcher nodes", n, ce["endpoint"])
    for variant in ("primary", "unfiltered"):
        label = "teamSources filter" if variant == "primary" else "no source filter"
        rec.add("support", f"jointPublicationCount equals the supporting works ({label})", n, support[variant]["eq"],
                detail={"variant": variant})
        rec.add("support", f"representativeWorkIds are supporting works ({label})", n, support[variant]["rep"],
                detail={"variant": variant})
        rec.add("support", f"at least one supporting work ({label})", n, support[variant]["none"],
                detail={"variant": variant})

    metric_keys, dup_m, m_endpoint, mcount, with_metric = set(), [], [], 0, set()
    export_metrics = {}
    for m in (x for p in parts["researcher-metrics"] for x in gz_lines(p)):
        mcount += 1
        k = (m["researcherId"], m["windowStartYear"], m["windowEndYear"])
        if k in metric_keys:
            dup_m.append("|".join(map(str, k)))
        metric_keys.add(k)
        with_metric.add(m["researcherId"])
        export_metrics[k] = m
        samplers["researcher-metrics"].offer("|".join(map(str, k)), {"id": "|".join(map(str, k)),
                                                                       "type": "metric", "provenance": m.get("provenance")})
        if node_type.get(m["researcherId"]) != "Researcher":
            m_endpoint.append(m["researcherId"])
    rec.add("duplicates", "one metric row per researcher and window", mcount, dup_m)
    rec.add("integrity", "metric researcherId is a Researcher node", mcount, m_endpoint)
    rec.add("orphans", "Researcher nodes with a metric row in some window", len(researchers),
            [r for r in researchers if r not in with_metric],
            detail={"sparkResearchersWithoutMetricsInAnyWindow": spark_counters.get("researchersWithoutMetricsInAnyWindow")})

    for d, smp in samplers.items():
        bad, null_hash, items = [], 0, smp.items()
        for ident, it in items:
            probs = provenance_problems(it["provenance"], run_id, snapshots)
            if probs:
                bad.append(f"{ident}: {'; '.join(probs)}")
            if isinstance(it["provenance"], dict) and it["provenance"].get("contentHash") is None:
                null_hash += 1
        rec.add("provenance", f"sampled {d}: provenance complete and bound to the graph run", len(items), bad,
                detail={"contentHashNull": null_hash, "seed": seed})
        if d == "graph-nodes":
            covered, bad_c, not_covered = 0, [], collections.Counter()
            for ident, it in items:
                probs = record_id_consistency(it["id"], it["type"], it["provenance"])
                if probs is None:
                    not_covered[str(it["type"])] += 1
                    continue
                covered += 1
                if probs:
                    bad_c.append(f"{ident}: {'; '.join(probs)}")
            rec.add("provenance", "sampled graph-nodes: sourceRecordIds consistent with the node ID", covered, bad_c,
                    detail={"seed": seed, "notCoveredByRule": dict(sorted(not_covered.items())),
                            "rule": "AuthorMention own record and source; Work dblp: or openalex: key"})
    detail_types = {"nodeTypes": dict(sorted(types.items())), "edgeTypes": dict(sorted(counts.items())),
                    "coauthorEdges": n, "metricRows": mcount}
    rec.add("integrity", "export record counts (informational)", 0, [], detail=detail_types)
    return {"works": works, "mentions": mentions, "dblpSample": [i for i, _ in work_sampler.items()],
            "doiSample": [i for i, _ in doi_sampler.items()], "metrics": export_metrics}


def served_fidelity(rec: Recorder, evidence_path, export_metrics):
    """Every e0 METRIC_RECORD served value equals the export row of the same researcher and window."""
    compared, bad = 0, []
    with open(evidence_path, encoding="utf-8") as f:
        for line in f:
            o = json.loads(line)
            b = o.get("body") if isinstance(o.get("body"), dict) else {}
            if b.get("evidenceType") != "METRIC_RECORD":
                continue
            try:
                fact = json.loads(b.get("content") or "")
            except ValueError:
                bad.append(f"{b.get('evidenceId')}: content is not JSON")
                compared += 1
                continue
            w = fact.get("window") or {}
            row = export_metrics.get((fact.get("researcherId"), w.get("startYear"), w.get("endYear")))
            compared += 1
            if row is None:
                bad.append(f"{b.get('evidenceId')}: no export row")
                continue
            diffs = [k for k, v in fact.items() if k in row and isinstance(v, (int, float, str, bool, list))
                     and k not in ("researcherId",) and row[k] != v]
            if diffs:
                bad.append(f"{b.get('evidenceId')}: {','.join(sorted(diffs))}")
    rec.add("provenance", "e0 served METRIC_RECORD values equal the export row", compared, bad)


# ---- raw-source audit ------------------------------------------------------------------------------------------

def norm_title(t):
    t = re.sub(r"\s+", " ", unicodedata.normalize("NFC", t or "")).strip().casefold()
    return t[:-1] if t.endswith(".") else t


def norm_author(a, strip_number=True):
    a = re.sub(r"\s+", " ", unicodedata.normalize("NFC", a or "")).strip()
    return re.sub(r" \d{4}$", "", a) if strip_number else a


def parse_dblp(path, keys):
    """{key: {title, year, authors}} for the wanted keys. The DTD is not read: HTML named entities are replaced first."""
    with open(path, "rb") as f:
        text = f.read().decode("latin-1")
    text = re.sub(r"<\?xml[^>]*\?>", "", text, count=1)
    text = re.sub(r"<!DOCTYPE[^>]*>", "", text, count=1)

    def ent(m):
        name = m.group(1)
        if name in XML_BUILTIN:
            return m.group(0)
        cp = html.entities.name2codepoint.get(name)
        return chr(cp) if cp is not None else m.group(0)
    text = re.sub(r"&([A-Za-z][A-Za-z0-9]*);", ent, text)
    root = ET.fromstring(text)
    out = {}
    for el in root:
        k = el.get("key")
        if k in keys:
            t = el.find("title")
            y = el.find("year")
            out[k] = {"title": "".join(t.itertext()) if t is not None else None,
                      "year": int(y.text) if y is not None and (y.text or "").strip().isdigit() else None,
                      "authors": ["".join(a.itertext()) for a in el.findall("author")]}
    return out


def doi_sets(crossref_paths, openalex_paths):
    cr, oa_doi, oa_id = set(), set(), set()
    for p in crossref_paths:
        with open(p, encoding="utf-8") as f:
            for line in f:
                if line.strip():
                    d = json.loads(line)
                    if d.get("DOI"):
                        cr.add(d["DOI"].lower())
    for p in openalex_paths:
        with open(p, encoding="utf-8") as f:
            for line in f:
                if line.strip():
                    d = json.loads(line)
                    if d.get("doi"):
                        oa_doi.add(re.sub(r"^https?://(dx\.)?doi\.org/", "", d["doi"]).lower())
                    if d.get("id"):
                        oa_id.add(d["id"].rsplit("/", 1)[-1])
    return cr, oa_doi, oa_id


def raw_source_audit(rec: Recorder, ex, dblp_xml, crossref_paths, openalex_paths):
    works, mentions = ex["works"], ex["mentions"]
    keys = {}
    for wid in ex["dblpSample"]:
        srcs = [s for s in works[wid]["sourceRecordIds"] if "/" in s and not s.startswith("10.")]
        keys[wid] = srcs[0] if srcs else None
    records = parse_dblp(dblp_xml, {k for k in keys.values() if k})
    found, title, year, auth, auth_exact = [], [], [], [], []
    for wid, k in sorted(keys.items()):
        r = records.get(k)
        if r is None:
            found.append(f"{wid} ({k})")
            continue
        w = works[wid]
        if norm_title(r["title"]) != norm_title(w["title"]):
            title.append(wid)
        if r["year"] != w["year"]:
            year.append(wid)
        ms = [m[2] for m in sorted(x for x in mentions.get(wid, []) if x[0] == "dblp")]
        if [norm_author(a) for a in r["authors"]] != [norm_author(a) for a in ms]:
            auth.append(wid)
        if [norm_author(a, False) for a in r["authors"]] != [norm_author(a, False) for a in ms]:
            auth_exact.append(wid)
    n = len(keys)
    rec.add("raw-source", "sampled dblp Work: its dblp key is in the 10K dblp file", n, found)
    ok = n - len(found)
    rec.add("raw-source", "sampled dblp Work: title matches the dblp record", ok, title)
    rec.add("raw-source", "sampled dblp Work: year matches the dblp record", ok, year)
    rec.add("raw-source", "sampled dblp Work: author list matches (homonym number removed)", ok, auth)
    rec.add("raw-source", "sampled dblp Work: author list matches exactly", ok, auth_exact)
    cr, oa_doi, oa_id = doi_sets(crossref_paths, openalex_paths)
    missing_doi, missing_src, checked_src = [], [], 0
    for wid in ex["doiSample"]:
        w = works[wid]
        doi = (w["doi"] or "").lower()
        if doi not in cr and doi not in oa_doi:
            missing_doi.append(wid)
        for sid in w["sourceRecordIds"]:
            if "crossref" in w["sources"] and sid.lower().startswith("10."):
                checked_src += 1
                if sid.lower() not in cr:
                    missing_src.append(f"{wid}: crossref {sid}")
            elif "openalex" in w["sources"] and re.fullmatch(r"W\d+", sid):
                checked_src += 1
                if sid not in oa_id:
                    missing_src.append(f"{wid}: openalex {sid}")
    rec.add("raw-source", "sampled DOI Work: its DOI is in the crossref or openalex 10K files", len(ex["doiSample"]),
            missing_doi)
    rec.add("raw-source", "sampled DOI Work: crossref and openalex sourceRecordIds are in those files", checked_src,
            missing_src)


# ---- collect and derive ----------------------------------------------------------------------------------------

def extract_inputs_of(ctx):
    paths = {k: ctx.input_path(f"extract-{k}") for k in ("researchers", "researcher-metrics", "coauthor-edges")}
    researchers = [r["id"] for r in gz_lines(paths["researchers"])]
    metrics = list(gz_lines(paths["researcher-metrics"]))
    edges = [tuple(e) for e in gz_lines(paths["coauthor-edges"])]
    return researchers, metrics, edges


def collect(ctx):
    p = ctx.params
    rec = Recorder(p["failingIdCap"])
    spark = c.load_json(ctx.input_path("a-spark-run-report"))
    reports = {w["window"]: w for w in spark.get("windowReports") or []}
    researchers, metrics, edges = extract_inputs_of(ctx)
    idx = {r: i for i, r in enumerate(researchers)}
    labels = c.load_json(ctx.input_path("e0-labels"))
    pairs = []
    for q in labels.get("questions") or []:
        path = (q.get("graph") or {}).get("path")
        if isinstance(path, dict) and path.get("source") in idx and path.get("target") in idx and path.get("window"):
            pairs.append((path["window"], idx[path["source"]], idx[path["target"]], path.get("distance"),
                          q["questionId"], path.get("maxDepth")))
    metric_checks(rec, metrics, edges, reports, pairs, p["seed"], p["pathPairSample"])
    man = c.load_json(ctx.input_path("export-manifest"))
    parts = {}
    for d in ("graph-nodes", "graph-edges", "coauthor-edges", "researcher-metrics"):
        parts[d] = [ctx.inputs[i]["resolvedPath"] for i in sorted(ctx.inputs) if i.startswith(f"export-{d}-")]
        if not parts[d]:
            raise c.P16Error(f"no export parts for {d}")
    run_rec = c.load_json(ctx.input_path("a-run-record"))
    ex = export_checks(rec, parts, man.get("runId"), run_rec.get("datasetSnapshots") or {}, set(p["teamSources"]),
                       p["seed"], p["provenanceSamplePerDataset"], p["rawSourceSample"], spark.get("counters") or {})
    served_fidelity(rec, ctx.input_path("e0-evidence"), ex["metrics"])
    raw_source_audit(rec, ex, ctx.input_path("dblp-xml"),
                     [ctx.inputs[i]["resolvedPath"] for i in sorted(ctx.inputs) if i.startswith("crossref-works-")],
                     [ctx.inputs[i]["resolvedPath"] for i in sorted(ctx.inputs) if i.startswith("openalex-works-")])
    ctx.write_raw("checks.jsonl", "".join(json.dumps(r, sort_keys=True, ensure_ascii=False) + "\n" for r in rec.rows))


TABLES = {"integrity": "integrity.csv", "duplicates": "duplicates.csv", "orphans": "orphans.csv",
          "support": "edge_support.csv", "closure": "metric_recompute.csv", "degree": "metric_recompute.csv",
          "components": "metric_recompute.csv", "k-core": "metric_recompute.csv", "communities": "metric_recompute.csv",
          "bridges": "metric_recompute.csv", "paths": "metric_recompute.csv", "provenance": "provenance_audit.csv",
          "raw-source": "provenance_audit.csv"}
HEADER = ["group", "check", "window", "compared", "passed", "failed", "pass_rate", "cp_low", "cp_high", "wilson_low",
          "wilson_high", "descriptive", "failing_ids_listed", "capped", "detail"]


def derive(raw_dir, out_dir=None):
    rec, files = c.load_run(raw_dir)
    if rec.get("kind") != "offline-graph-integrity":
        raise c.P16Error(f"run kind {rec.get('kind')} is not offline-graph-integrity")
    repo, _exp, run_id = c.locate_raw(raw_dir)
    out_dir = out_dir or c.default_out(repo, run_id)
    c.check_out_dir(out_dir)
    out = c.Outputs()
    if "checks.jsonl" not in files:
        raise c.P16Error(f"run {run_id} has no checks.jsonl (status {rec.get('status')}); nothing to derive")
    with open(files["checks.jsonl"]["abs"], encoding="utf-8") as f:
        rows = [json.loads(x) for x in f if x.strip()]
    tables = collections.defaultdict(list)
    for r in rows:
        pc = c.proportion_cells(r["passed"], r["compared"])
        tables[TABLES.get(r["group"], "other_checks.csv")].append(
            [r["group"], r["check"], r["window"], r["compared"], r["passed"], r["failed"], pc["value"], pc["cpLow"],
             pc["cpHigh"], pc["wilsonLow"], pc["wilsonHigh"], pc["descriptive"], len(r["failingIds"]), r["capped"],
             json.dumps(r["detail"], sort_keys=True)])
    for name in sorted(set(TABLES.values())):
        out.csv(name, HEADER, tables.get(name, []))
    md = [f"# Graph checks ({VERSION}), run {run_id}\n",
          f"Run status: {rec.get('status')}. Measured values only; interpretation is not part of this file.\n",
          "Pass rates: Clopper-Pearson 95 % (Wilson when n >= 10). Sampled checks assume independent draws. A failed "
          "check is a finding for its owner, not a label change.\n",
          c.md_table(["group", "check", "window", "compared", "failed", "pass rate"],
                     [[r["group"], r["check"], r["window"], r["compared"], r["failed"],
                       (r["passed"] / r["compared"]) if r["compared"] else None] for r in rows])]
    out.text("summary.md", "\n".join(md))
    rec_sha = c.sha256_file(os.path.join(os.path.realpath(raw_dir), "run-record.json"))
    out.json("derived-manifest.json", c.derived_manifest(
        out, [__file__, os.path.join(HERE, "p16common.py")], VERSION, raw_dir, rec_sha,
        [{"path": v["path"], "sha256": v["sha256"]} for v in files.values()]))
    return out.write(out_dir)


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("mode", choices=["derive"])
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
