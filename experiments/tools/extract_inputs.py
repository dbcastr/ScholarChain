#!/usr/bin/env python3
"""Deterministic, filtered extract of the p15-10k-07 Spark load exports for experiment e0-fused-retrieval.

Owner: experiment-engineer. Standard library only. Run with -I:

    python3 -I experiments/tools/extract_inputs.py --exp-dir experiments/e0-fused-retrieval \
        [--source DIR]          # where <dataset>/part-*.jsonl.gz are (default <exp-dir>/inputs)

The human exports the full datasets (decision-20 item 3) with SHA256SUMS and the export's own _manifest.json into
<exp-dir>/inputs/ (in-repo) or, when they are large, into a scratch directory outside the repository (then pass
--source; the full files are only read, never copied). This tool:
  1. verifies every source file against <exp-dir>/inputs/SHA256SUMS and against the export's _manifest.json (sha256 of
     the compressed bytes and the byte count); any mismatch, missing or extra part file refuses the extract;
  2. keeps only what build_labels.py reads (EXTRACT below), with researcher IDs interned: researchers.jsonl.gz lists
     every researcher ID once (sorted, index = line number) with its display name, and the other extracts refer to
     researchers by that index;
  3. drops the coauthor edge IDs after checking, for EVERY exported coauthor edge, that the ID equals the frozen core
     formula CoauthorEdgeId.of(researcherA, researcherB, windowStartYear, windowEndYear, policyVersion)
     (modules/core .../ids/StableIds.scala; build_labels.py recomputes it); a single mismatch refuses the extract. One
     run ID, one metric version and one graph policy version are required and recorded once in the manifest;
  4. writes <exp-dir>/inputs/extract/<name>.jsonl.gz (one canonical JSON value per line, lines in a fixed order, gzip
     level 9, mtime 0, no file name) and extract-manifest.json with the record counts and both the compressed and the
     uncompressed sha256 of each file. The uncompressed sha256 is the reproducibility anchor (gzip bytes can differ
     between zlib versions); build_labels.py checks it.

semantic-summaries is not extracted: the runtime's semantic hits are rag-rendered units whose chunk IDs are not the
Spark summaries' chunk IDs, so build_labels.py does not read it (it stays recorded in SHA256SUMS and provenance.json).
"""

from __future__ import annotations

import argparse
import gzip
import hashlib
import io
import json
import os
import re
import sys

EXTRACT_VERSION = "e0-extract-v2"
MANIFEST_SCHEMA = "scholarchain-e0-extract-manifest-v2"
SOURCE_DATASETS = ("researcher-metrics", "coauthor-edges", "graph-nodes", "graph-edges")
RESEARCHER_ID_RE = re.compile(r"(?:orcid:\d{4}-\d{4}-\d{4}-\d{3}[\dX]|sc-researcher:[a-z0-9]+(?:-[a-z0-9]+)*-v[1-9]\d*:[0-9a-f]{64})")
MAX_TEAM_WORKS = 5  # ragRuntime.maxWorksPerEdge: the workflow reads at most 5 largest-team works per researcher
METRIC_FIELDS = ("windowStartYear", "windowEndYear", "publicationCount", "distinctCoauthorCount",
                 "totalCoauthorOccurrences", "averageCoauthorsPerPaper", "maximumCoauthorsOnOnePaper", "weightedDegree",
                 "componentId", "componentSize", "communityId", "communitySize", "bridgeScore", "coreness",
                 "degreeMeasuresComplete", "structuralMeasuresComplete")
DESCRIPTIONS = {
    "researchers": "every researcher ID of the four datasets, sorted (code point order), one line each: "
                   "{\"id\", \"name\"} (Researcher node properties.displayName, null when absent); the line number "
                   "(from 0) is the index the other files use",
    "researcher-metrics": "{\"r\": researcher index, " + ", ".join(METRIC_FIELDS) + ", \"maximumTeamWorkIds\": the "
                          "first 5}; metricVersion, graphPolicyVersion and runId are single values in the manifest",
    "coauthor-edges": "[researcherA index, researcherB index, windowStartYear, windowEndYear, jointPublicationCount]; the "
                      "edge ID is the core CoauthorEdgeId formula (checked for every edge), policyVersion and runId in "
                      "the manifest",
    "graph-nodes": "Topic and Institution nodes: {\"nodeId\", \"nodeType\", \"name\"}",
    "graph-edges": "{\"t\": AFFILIATED_WITH or AUTHORED, \"r\": researcher index, \"to\"} for edges from a researcher ID; "
                   "{\"t\": HAS_TOPIC, \"from\", \"to\"} for every HAS_TOPIC edge (\"r\" instead of \"from\" when the "
                   "source is a researcher)",
}


class ExtractError(Exception):
    pass


def sha256_bytes(b: bytes) -> str:
    return hashlib.sha256(b).hexdigest()


def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def digest(tag: str, fields) -> str:
    """core Hashing.digest: '<len>:<bytes>' for the tag and each field (a list as its size, then its items)."""
    out = bytearray()

    def one(s: str):
        b = s.encode("utf-8")
        out.extend(str(len(b)).encode("ascii") + b":" + b)
    one(tag)
    for f in fields:
        if isinstance(f, (list, tuple)):
            one(str(len(f)))
            for v in f:
                one(v)
        else:
            one(f)
    return hashlib.sha256(bytes(out)).hexdigest()


def coauthor_edge_id(a: str, b: str, start: int, end: int, policy: str) -> str:
    x, y = (a, b) if a < b else (b, a)  # CoauthorPair.canonical: IdOrdering is code point order
    return "coauthor-" + digest("scholarchain:coauthor-edge:v1", [x, y, str(start), str(end), policy])


def read_sums(path: str) -> dict:
    sums = {}
    with open(path, encoding="utf-8") as f:
        for n, line in enumerate(f, 1):
            line = line.rstrip("\n")
            if not line:
                continue
            m = re.fullmatch(r"([0-9a-f]{64})  (\S+)", line)
            if not m:
                raise ExtractError(f"{path} line {n} is not '<sha256>  <path>'")
            sums[m.group(2)] = m.group(1)
    return sums


def verify_sources(exp_dir: str, source: str, datasets) -> dict:
    """{dataset: [absolute part paths]} after checking SHA256SUMS and the export manifest."""
    inputs = os.path.join(exp_dir, "inputs")
    sums = read_sums(os.path.join(inputs, "SHA256SUMS"))
    man_path = os.path.join(inputs, "_manifest.json")
    if sha256_file(man_path) != sums.get("_manifest.json"):
        raise ExtractError("_manifest.json does not match SHA256SUMS")
    with open(man_path, encoding="utf-8") as f:
        man = json.load(f)
    out = {}
    for d in datasets:
        entry = (man.get("datasets") or {}).get(d)
        if entry is None:
            raise ExtractError(f"the export manifest has no dataset {d}")
        expected = {f["path"].split("load-exports/", 1)[1]: f for f in entry.get("files") or []}
        ddir = os.path.join(source, d)
        present = sorted(f"{d}/{n}" for n in os.listdir(ddir)
                         if n.startswith("part-") and n.endswith(".jsonl.gz")) if os.path.isdir(ddir) else []
        if set(present) != set(expected):
            raise ExtractError(f"{d}: part files {present} differ from the export manifest {sorted(expected)}")
        paths = []
        for rel in sorted(expected):
            p = os.path.join(source, *rel.split("/"))
            got = sha256_file(p)
            if got != sums.get(rel):
                raise ExtractError(f"{rel}: sha256 differs from SHA256SUMS (or not listed)")
            if got != expected[rel]["sha256"] or os.path.getsize(p) != expected[rel]["bytes"]:
                raise ExtractError(f"{rel}: sha256 or size differs from the export manifest")
            paths.append(p)
        out[d] = paths
    return out


def records(paths):
    for p in paths:
        with gzip.open(p, "rt", encoding="utf-8") as f:
            for n, line in enumerate(f, 1):
                if line.strip():
                    try:
                        yield json.loads(line)
                    except ValueError as e:
                        raise ExtractError(f"{p} line {n} is not JSON: {e}") from e


def canonical(obj) -> str:
    return json.dumps(obj, sort_keys=True, separators=(",", ":"), ensure_ascii=False)


def single(name, values):
    vs = sorted(set(values))
    if len(vs) != 1:
        raise ExtractError(f"expected one {name}, found {vs[:5]}")
    return vs[0]


def build(parts):
    metrics = list(records(parts["researcher-metrics"]))
    edges = list(records(parts["coauthor-edges"]))
    nodes = [n for n in records(parts["graph-nodes"]) if n.get("nodeType") in ("Researcher", "Topic", "Institution")]
    gedges = [e for e in records(parts["graph-edges"]) if e.get("edgeType") in ("AFFILIATED_WITH", "AUTHORED", "HAS_TOPIC")]
    run_id = single("run ID", [m["runId"] for m in metrics] + [e["runId"] for e in edges])
    metric_version = single("metric version", [m["metricVersion"] for m in metrics])
    graph_policy = single("graph policy version", [m["graphPolicyVersion"] for m in metrics])
    edge_policy = single("coauthor edge policy version", [e["policyVersion"] for e in edges])
    for e in edges:
        if e["edgeId"] != coauthor_edge_id(e["researcherA"], e["researcherB"], e["windowStartYear"], e["windowEndYear"],
                                           e["policyVersion"]):
            raise ExtractError(f"coauthor edge {e['edgeId']} does not follow the core CoauthorEdgeId formula")
        if not e["researcherA"] < e["researcherB"]:
            raise ExtractError(f"coauthor edge {e['edgeId']} is not canonical (researcherA < researcherB)")
    names = {n["nodeId"]: (n.get("properties") or {}).get("displayName") for n in nodes if n["nodeType"] == "Researcher"}

    def is_r(x):
        return isinstance(x, str) and bool(RESEARCHER_ID_RE.fullmatch(x))
    ids = set(names) | {m["researcherId"] for m in metrics} | {e["researcherA"] for e in edges} \
        | {e["researcherB"] for e in edges} | {e["fromId"] for e in gedges if is_r(e["fromId"])}
    if any(not is_r(x) for x in ids):
        raise ExtractError("a researcher ID does not have the core ResearcherId shape")
    order = sorted(ids)
    idx = {x: i for i, x in enumerate(order)}
    out = {"researchers": [canonical({"id": x, "name": names.get(x)}) for x in order]}
    out["researcher-metrics"] = sorted(canonical({"r": idx[m["researcherId"]], **{k: m.get(k) for k in METRIC_FIELDS},
                                                  "maximumTeamWorkIds": list(m.get("maximumTeamWorkIds") or [])[:MAX_TEAM_WORKS]})
                                       for m in metrics)
    out["coauthor-edges"] = sorted(canonical([idx[e["researcherA"]], idx[e["researcherB"]], e["windowStartYear"],
                                              e["windowEndYear"], e["jointPublicationCount"]]) for e in edges)
    out["graph-nodes"] = sorted(canonical({"nodeId": n["nodeId"], "nodeType": n["nodeType"],
                                           "name": (n.get("properties") or {}).get("name")})
                                for n in nodes if n["nodeType"] != "Researcher")
    ge = []
    for e in gedges:
        if is_r(e["fromId"]):
            ge.append(canonical({"t": e["edgeType"], "r": idx[e["fromId"]], "to": e["toId"]}))
        elif e["edgeType"] == "HAS_TOPIC":
            ge.append(canonical({"t": "HAS_TOPIC", "from": e["fromId"], "to": e["toId"]}))
    out["graph-edges"] = sorted(ge)
    constants = {"runId": run_id, "metricVersion": metric_version, "graphPolicyVersion": graph_policy,
                 "coauthorEdgePolicyVersion": edge_policy, "coauthorEdgeIdsVerified": len(edges)}
    sources = {"researcher-metrics": len(metrics), "coauthor-edges": len(edges)}
    return out, constants, sources


def extract(exp_dir: str, source: str | None = None) -> dict:
    exp_dir = os.path.realpath(exp_dir)
    source = os.path.realpath(source or os.path.join(exp_dir, "inputs"))
    parts = verify_sources(exp_dir, source, SOURCE_DATASETS)
    files, constants, _sources = build(parts)
    out_dir = os.path.join(exp_dir, "inputs", "extract")
    os.makedirs(out_dir, exist_ok=True)
    manifest = {"schemaVersion": MANIFEST_SCHEMA, "extractVersion": EXTRACT_VERSION,
                "tool": {"path": "experiments/tools/extract_inputs.py", "sha256": sha256_file(os.path.realpath(__file__))},
                "source": {"sha256sumsSha256": sha256_file(os.path.join(exp_dir, "inputs", "SHA256SUMS")),
                           "exportManifestSha256": sha256_file(os.path.join(exp_dir, "inputs", "_manifest.json")),
                           "datasets": list(SOURCE_DATASETS)},
                "constants": constants, "files": {}}
    for name in sorted(files):
        lines = files[name]
        data = ("\n".join(lines) + ("\n" if lines else "")).encode("utf-8")
        buf = io.BytesIO()
        with gzip.GzipFile(filename="", mode="wb", fileobj=buf, compresslevel=9, mtime=0) as g:
            g.write(data)
        gz = buf.getvalue()
        target = os.path.join(out_dir, f"{name}.jsonl.gz")
        with open(target + ".partial", "wb") as f:
            f.write(gz)
        os.replace(target + ".partial", target)
        manifest["files"][name] = {"file": f"{name}.jsonl.gz", "records": len(lines), "bytes": len(gz),
                                   "sha256": sha256_bytes(gz), "uncompressedSha256": sha256_bytes(data),
                                   "projection": DESCRIPTIONS[name]}
    with open(os.path.join(out_dir, "extract-manifest.json"), "w", encoding="utf-8") as f:
        f.write(json.dumps(manifest, indent=2, sort_keys=True) + "\n")
    return manifest


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="Deterministic extract of the e0 ground-truth exports.")
    ap.add_argument("--exp-dir", required=True)
    ap.add_argument("--source", help="directory holding <dataset>/part-*.jsonl.gz (default <exp-dir>/inputs)")
    a = ap.parse_args(argv)
    try:
        m = extract(a.exp_dir, a.source)
    except (ExtractError, OSError, ValueError, KeyError) as e:
        print(f"REFUSED {type(e).__name__}: {e}", file=sys.stderr)
        return 3
    for name, v in sorted(m["files"].items()):
        print(f"EXTRACTED {name}: {v['records']} records, {v['bytes']} bytes, uncompressed sha256 {v['uncompressedSha256']}")
    print(f"coauthor edge IDs verified against the core formula: {m['constants']['coauthorEdgeIdsVerified']}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
