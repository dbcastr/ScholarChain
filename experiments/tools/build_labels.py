#!/usr/bin/env python3
"""Question set and relevance labels of experiment e0-fused-retrieval (decision-20), from the ground-truth exports only.

Owner: experiment-engineer. Standard library only, deterministic and seeded. Run with -I from the repository root:

    python3 -I experiments/tools/build_labels.py --exp-dir experiments/e0-fused-retrieval          # write
    python3 -I experiments/tools/build_labels.py --exp-dir experiments/e0-fused-retrieval --check  # verify only

Inputs: <exp-dir>/inputs/extract/*.jsonl.gz and extract-manifest.json (extract_inputs.py). Every extract is checked
against the uncompressed sha256 in extract-manifest.json before it is read, and the manifest is checked against
<exp-dir>/inputs/SHA256SUMS (its sha256sumsSha256). Outputs: <exp-dir>/questions.json (scholarchain-question-set-v1:
questionId and question only, the runner's schema) and <exp-dir>/labels.json (scholarchain-query-set-labels-v1: the
pre-registered plan, identity, abstention, graph and semantic relevance and answer expectations of every question,
the selection rule that chose each subject, and the inputs' checksums). --check rebuilds in memory and compares
byte for byte with the committed files.

Pre-registration. Subjects are chosen by the rules in RULES (eligibility filters, then a seeded pick from the sorted
candidates with random.Random("<SEED>:<rule>")), never by looking at any system output: no run exists when this runs.
The intended plan of each question is what query-planner-v1's documented keyword rules give for its wording
(modules/rag/.../workflow/QueryPlanner.scala), stated per template in TEMPLATES; plan accuracy then measures whether
the deployed planner behaves as documented. Labels come from the same Spark run the services serve, so they measure
serving and planning fidelity, not real-world truth.

Evidence IDs. Graph relevance is stated as the evidence IDs the workflow would cite, from the frozen core formulas
(modules/core .../ids/StableIds.scala and Hashing.scala, mirrored here and pinned by known answers in
test_build_labels.py): EvidenceId(type, referenceId, graphRunId) with referenceId = MetricRecordId(researcher, window,
metricVersion) for METRIC_RECORD, the coauthor edge ID for COAUTHOR_EDGE and the work ID for PUBLICATION
(modules/rag .../workflow/Evidence.scala EvidenceBuilder.referenceId).
"""

from __future__ import annotations

import argparse
import gzip
import hashlib
import json
import os
import random
import re
import sys
import unicodedata
from collections import deque

QUESTIONS_SCHEMA = "scholarchain-question-set-v1"
LABELS_SCHEMA = "scholarchain-query-set-labels-v1"
QUESTION_SET_VERSION = "e0-questions-v1"
LABEL_SET_VERSION = "e0-labels-v1"
BUILDER_VERSION = "e0-build-labels-v1"
SEED = 20261126
W_MAIN, W_EARLY, W_ALL = (2015, 2026), (2003, 2014), (1936, 2026)  # graph.windows; the first configured is W_ALL
DEFAULT_WINDOW = W_ALL  # WorkflowConfig.defaultWindow = graph.windows.head (scholarchain-config-course.yaml)
MAX_PATH_DEPTH = 6  # retrieval.maxPathDepth
MAX_WORKS_PER_RESEARCHER = 5  # ragRuntime.maxWorksPerEdge (largest-team works per researcher)
DEFAULT_RANKING_SIZE = 10  # ragRuntime.defaultRankingSize
TOPIC_RESEARCHER_CAP = 3000
EXTRACT_DATASETS = ("researchers", "researcher-metrics", "coauthor-edges", "graph-nodes", "graph-edges")
EXTRACT_VERSION = "e0-extract-v2"
METRIC_FIELD = {"PUBLICATION_COUNT": "publicationCount", "DISTINCT_COAUTHOR_COUNT": "distinctCoauthorCount",
                "TOTAL_COAUTHOR_OCCURRENCES": "totalCoauthorOccurrences",
                "AVERAGE_COAUTHORS_PER_PAPER": "averageCoauthorsPerPaper",
                "MAXIMUM_COAUTHORS_ON_ONE_PAPER": "maximumCoauthorsOnOnePaper", "WEIGHTED_DEGREE": "weightedDegree",
                "BRIDGE_SCORE": "bridgeScore", "CORENESS": "coreness"}
# Planner vocabulary (QueryPlanner.scala StopWords, ConnectorWords, InstitutionWords) used by the name rules.
STOP_WORDS = {"Who", "What", "Which", "Where", "When", "Why", "How", "Is", "Are", "Was", "Were", "Does", "Do", "Did", "Has",
              "Have", "Can", "Could", "Should", "Would", "Will", "Compare", "Show", "List", "Find", "Give", "Tell",
              "Explain", "Describe", "Rank", "Top", "The", "In", "Between", "From", "Since", "Among", "Within", "And",
              "Or", "Of", "For", "With", "Me", "Please", "Ignore", "Return", "System", "Researcher", "Researchers"}
CONNECTORS = {"of", "for", "and", "de", "van", "von", "der", "da", "la"}
INSTITUTION_WORDS = {"University", "Universität", "Université", "Universidad", "Institute", "Institut", "Laboratory",
                     "Laboratories", "Lab", "Labs", "Center", "Centre", "College", "School", "Academy", "Hospital",
                     "Foundation", "Corporation", "Inc."}
# Words that would make query-planner-v1 read a topic or institution name as another operation, a window or a clause
# boundary (Bridge, Community, Component, PathCue, Direct, TeamSize, RankingCue, Breadth, Intensity, Publications,
# Occurrences, Coreness, Temporal, Semantic, TopicStop). A name containing one is not eligible.
CUE_WORDS = re.compile(
    r"\b(bridg\w*|broker\w*|betweenness|structural hole|communit\w*|components?|cluster|paths?|shortest|connected|"
    r"degrees?|hops?|linked|chain|co-?authors?\w*|collaborat\w*|teams?|largest|biggest|most|top|rank\w*|highest|"
    r"leading|strongest|broadest|breadth|how many|number|count\w*|publications?|papers?|prolific|coreness|k-core|core|"
    r"change\w*|over time|trends?|grow\w*|declin\w*|evolv\w*|why|explain\w*|describ\w*|known|summar\w*|average|"
    r"intensity|intense|weighted|repeated|joint|distinct|different|unique|between|since|from|during|in|at|and|who|"
    r"which|that|with|by|for|or|compared|versus|vs|about|topics?|work|works|working|research\w*)\b")
NAME_WORD = re.compile(r"[A-Z][a-z][A-Za-z'\-]*|[A-Z]\.")
UNKNOWN_NAMES = ("Zorvath Quillenbeck", "Quorlan Vexmire", "Yslenda Brackthorn")


# --------------------------------------------------------------------------------------------- frozen core formulas
def _digest(tag: str, fields) -> str:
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


def metric_record_id(researcher_id: str, start: int, end: int, metric_version: str) -> str:
    return "metric-" + _digest("scholarchain:metric-record:v1", [researcher_id, str(start), str(end), metric_version])


def evidence_id(evidence_type: str, reference_id: str, run_id: str) -> str:
    return "ev-" + _digest("scholarchain:evidence:v1", [evidence_type, reference_id, run_id])


def coauthor_edge_id(a: str, b: str, start: int, end: int, policy: str) -> str:
    x, y = (a, b) if a < b else (b, a)  # CoauthorPair.canonical; IdOrdering is code point order
    return "coauthor-" + _digest("scholarchain:coauthor-edge:v1", [x, y, str(start), str(end), policy])


# --------------------------------------------------------------------------------------------- inputs
class BuildError(Exception):
    pass


def sha256_bytes(b: bytes) -> str:
    return hashlib.sha256(b).hexdigest()


def sha256_file(path: str) -> str:
    with open(path, "rb") as f:
        return sha256_bytes(f.read())


def load_extract(exp_dir: str):
    inputs = os.path.join(exp_dir, "inputs")
    ex = os.path.join(inputs, "extract")
    man_path = os.path.join(ex, "extract-manifest.json")
    if not os.path.isfile(man_path):
        raise BuildError(f"{man_path} not found: run extract_inputs.py after the human's export")
    with open(man_path, encoding="utf-8") as f:
        man = json.load(f)
    sums = os.path.join(inputs, "SHA256SUMS")
    if not os.path.isfile(sums) or sha256_file(sums) != (man.get("source") or {}).get("sha256sumsSha256"):
        raise BuildError("extract-manifest.json does not belong to inputs/SHA256SUMS (sha256sumsSha256 differs)")
    if man.get("extractVersion") != EXTRACT_VERSION:
        raise BuildError(f"extract version {man.get('extractVersion')} is not {EXTRACT_VERSION}")
    data = {"constants": man.get("constants") or {}}
    for d in EXTRACT_DATASETS:
        entry = (man.get("files") or {}).get(d)
        if entry is None:
            raise BuildError(f"the extract has no {d}; the human must export researcher-metrics, coauthor-edges, "
                             "graph-nodes and graph-edges (names, topics and institutions are only in the graph exports)")
        with gzip.open(os.path.join(ex, entry["file"]), "rb") as f:
            raw = f.read()
        if sha256_bytes(raw) != entry["uncompressedSha256"]:
            raise BuildError(f"{entry['file']}: uncompressed sha256 differs from extract-manifest.json")
        data[d] = [json.loads(line) for line in raw.decode("utf-8").splitlines() if line.strip()]
    return data, {"extractManifestSha256": sha256_file(man_path), "sha256sumsSha256": sha256_file(sums),
                  "provenanceSha256": sha256_file(os.path.join(inputs, "provenance.json"))
                  if os.path.isfile(os.path.join(inputs, "provenance.json")) else None,
                  "extractVersion": man.get("extractVersion"),
                  "extractUncompressedSha256": {d: man["files"][d]["uncompressedSha256"] for d in EXTRACT_DATASETS}}


def wtext(w) -> str:
    return f"{w[0]}-{w[1]}"


def name_key(name: str) -> str:
    folded = "".join(c for c in unicodedata.normalize("NFKD", name) if unicodedata.category(c) not in ("Mn", "Cf"))
    return re.sub(r"[^0-9a-z]+", " ", folded.casefold()).strip()


def usable_name(name) -> bool:
    """A display name query-planner-v1 reads as one person: 2-4 title-case words or initials (TitleRun, NameGrammar),
    ASCII, no planner stop word, connector or institution word, at most 60 characters."""
    if not isinstance(name, str) or len(name) > 60 or not name.isascii():
        return False
    words = name.split(" ")
    if not 2 <= len(words) <= 4 or any(not NAME_WORD.fullmatch(w) for w in words):
        return False
    if any(w in STOP_WORDS or w.lower() in CONNECTORS or w in INSTITUTION_WORDS for w in words):
        return False
    return not all(w.endswith(".") for w in words)


def usable_topic(name) -> bool:
    if not isinstance(name, str):
        return False
    low = name.lower()
    return bool(re.fullmatch(r"[a-z][a-z0-9 '\-]{2,79}", low)) and not CUE_WORDS.search(low) and low == low.strip()


def usable_institution(name) -> bool:
    """Every word title-case (TitleWord) or a connector, an institution word present, no cue word, ASCII letters."""
    if not isinstance(name, str) or len(name) > 80 or not re.fullmatch(r"[A-Za-z' \-]+", name):
        return False
    words = name.split(" ")
    if len(words) < 2 or words[0] in CONNECTORS or words[-1] in CONNECTORS:
        return False
    if any(not (re.fullmatch(r"[A-Z][a-z][A-Za-z'\-]*", w) or w in CONNECTORS) for w in words):
        return False
    if not any(w in INSTITUTION_WORDS for w in words) or any(w in STOP_WORDS for w in words):
        return False
    return not CUE_WORDS.search(" ".join(w for w in words if w not in CONNECTORS).lower())


def fmt_number(v) -> str:
    if isinstance(v, bool) or v is None:
        raise BuildError(f"not a number: {v!r}")
    if isinstance(v, int) or (isinstance(v, float) and v == int(v)):
        return str(int(v))
    return f"{v:.6f}".rstrip("0").rstrip(".")


class World:
    """Indexes over the extract."""

    def __init__(self, data):
        c = data["constants"]
        self.run_id, self.metric_version = c.get("runId"), c.get("metricVersion")
        self.edge_policy = c.get("coauthorEdgePolicyVersion")
        if not (self.run_id and self.metric_version and self.edge_policy):
            raise BuildError("extract-manifest.json constants lack runId, metricVersion or coauthorEdgePolicyVersion")
        ids = [r["id"] for r in data["researchers"]]
        self.names = {r["id"]: r.get("name") for r in data["researchers"] if r.get("name") is not None}
        self.metrics = {(ids[r["r"]], (r["windowStartYear"], r["windowEndYear"])): dict(r, researcherId=ids[r["r"]])
                        for r in data["researcher-metrics"]}
        self.adj = {}
        self.edge_by_pair = {}
        for ia, ib, ws, we, joint in data["coauthor-edges"]:
            w, a, b = (ws, we), ids[ia], ids[ib]
            if a == b:
                continue
            eid = coauthor_edge_id(a, b, ws, we, self.edge_policy)
            self.adj.setdefault(w, {}).setdefault(a, []).append((b, eid, joint))
            self.adj[w].setdefault(b, []).append((a, eid, joint))
            self.edge_by_pair[(w, min(a, b), max(a, b))] = {"edgeId": eid, "jointPublicationCount": joint}
        for w in self.adj:
            for k in self.adj[w]:
                self.adj[w][k].sort(key=lambda x: (x[0], x[1]))
        self.topics, self.institutions = {}, {}
        for n in data["graph-nodes"]:
            {"Topic": self.topics, "Institution": self.institutions}[n["nodeType"]][n["nodeId"]] = n.get("name")
        keys = {}
        for v in self.names.values():
            if isinstance(v, str):
                keys[name_key(v)] = keys.get(name_key(v), 0) + 1
        self.name_key_counts = keys
        self.members, authored, work_topics, rtopics = {}, {}, {}, {}
        for e in data["graph-edges"]:
            if e["t"] == "AFFILIATED_WITH":
                self.members.setdefault(e["to"], set()).add(ids[e["r"]])
            elif e["t"] == "AUTHORED":
                authored.setdefault(e["to"], set()).add(ids[e["r"]])
            elif e["t"] == "HAS_TOPIC":
                if "r" in e:
                    rtopics.setdefault(e["to"], set()).add(ids[e["r"]])
                else:
                    work_topics.setdefault(e["to"], set()).add(e["from"])
        self.topic_works = {t: ws for t, ws in work_topics.items()}
        self.topic_researchers = {}
        for t in set(work_topics) | set(rtopics):
            rs = set(rtopics.get(t, set()))
            for wk in work_topics.get(t, ()):
                rs |= authored.get(wk, set())
            self.topic_researchers[t] = rs

    def m(self, rid, w):
        return self.metrics.get((rid, w))

    def ev_metric(self, rid, w):
        return evidence_id("METRIC_RECORD", metric_record_id(rid, w[0], w[1], self.metric_version), self.run_id)

    def ev_edge(self, edge_id):
        return evidence_id("COAUTHOR_EDGE", edge_id, self.run_id)

    def ev_work(self, work_id):
        return evidence_id("PUBLICATION", work_id, self.run_id)

    def ranking(self, w, metric, among=None):
        f = METRIC_FIELD[metric]
        rows = [(r[f], rid) for (rid, ww), r in self.metrics.items() if ww == w and r.get(f) is not None
                and (among is None or rid in among)]
        rows.sort(key=lambda x: (-float(x[0]), x[1]))
        return [(rid, v) for v, rid in rows]

    def name_ok(self, rid):
        n = self.names.get(rid)
        return usable_name(n) and self.name_key_counts.get(name_key(n)) == 1

    def complete(self, rid, w):
        r = self.m(rid, w)
        return bool(r and r.get("degreeMeasuresComplete") and r.get("structuralMeasuresComplete"))

    def degree(self, rid, w):
        return len(self.adj.get(w, {}).get(rid, []))

    def bfs(self, src, w, limit=None):
        dist, q = {src: 0}, deque([src])
        adj = self.adj.get(w, {})
        while q:
            u = q.popleft()
            if limit is not None and dist[u] >= limit:
                continue
            for v, _e, _j in adj.get(u, []):
                if v not in dist:
                    dist[v] = dist[u] + 1
                    q.append(v)
        return dist


QUESTION_ID_RE = re.compile(r"[a-z0-9][a-z0-9_-]{0,63}")
QUESTION_REFUSED_RE = re.compile("[\u0000-\u001f\u007f-\u009f  ‪-‮⁦-⁩`\\\\]|://|\\$\\(")
MAX_QUESTIONS, MAX_QUESTIONS_BYTES = 40, 65536


def check_runner_rules(questions, qtext):
    """The runner's questions.json rules (scripts/lib/experiment.sh, work order 117): at most 40 questions and 65,536
    bytes; unique IDs ^[a-z0-9][a-z0-9_-]{0,63}$; each question 1..500 code points, not only spaces, without control,
    bidirectional or line-separator characters, '://', backquote, '$(' or backslash."""
    qs = questions["questions"]
    if len(qs) > MAX_QUESTIONS or len(qtext.encode("utf-8")) > MAX_QUESTIONS_BYTES:
        raise BuildError("questions.json exceeds the runner's 40 questions or 65,536 bytes")
    if len({q["questionId"] for q in qs}) != len(qs):
        raise BuildError("duplicate questionId")
    for q in qs:
        if not QUESTION_ID_RE.fullmatch(q["questionId"]):
            raise BuildError(f"questionId {q['questionId']!r} does not match the runner's pattern")
        t = q["question"]
        if not 1 <= len(t) <= 500 or not t.strip() or QUESTION_REFUSED_RE.search(t):
            raise BuildError(f"question {q['questionId']} breaks the runner's text rules")


def pick(rule: str, candidates):
    cs = sorted(set(candidates))
    if not cs:
        raise BuildError(f"selection rule {rule}: no eligible candidate")
    return random.Random(f"{SEED}:{rule}").choice(cs)


# --------------------------------------------------------------------------------------------- the question set
RULES = {
    "breadth-subject": "eligible(2015-2026) with distinctCoauthorCount 5..60",
    "team-subject": "eligible(2015-2026) with maximumCoauthorsOnOnePaper >= 3",
    "direct-moderate": "eligible(2015-2026) with 5..20 coauthor edges in the window",
    "direct-high": "eligible(2015-2026) with more than 100 coauthor edges (the plan's graphLimit); if none, the 20 "
                   "eligible researchers with the most edges",
    "direct-id-probe": "eligible(2015-2026) with 5..20 coauthor edges and a researcher ID that starts with "
                       "'sc-researcher:' (ID-form question q11)",
    "breadth-id-probe": "eligible(2015-2026) with distinctCoauthorCount 5..60 and a researcher ID that starts with "
                        "'sc-researcher:' (ID-form question q33)",
    "pair-coauthor": "a = eligible(2015-2026) with 3..30 edges; b = an eligible coauthor of a",
    "path-source": "eligible(2015-2026) with 3..30 edges and componentSize >= 100",
    "path-target-d": "eligible(2015-2026) at BFS distance d from the path source (coauthor edges of the window)",
    "nopath-pair": "a, b eligible(2015-2026) with different componentId, both components of size >= 2",
    "component-subject": "eligible(2015-2026)",
    "component-pair": "a, b eligible(2015-2026) with different componentId",
    "community-same": "a eligible(2015-2026) with a communityId; b an eligible coauthor with the same communityId",
    "community-diff": "a eligible(2015-2026) with a communityId; b an eligible coauthor with another communityId",
    "community-size": "eligible(2015-2026) with communityId and communitySize",
    "bridge-subject": "eligible(2015-2026) among the BRIDGE_SCORE top 10 of 2015-2026; if none, top 50",
    "temporal-subject": "eligible in 2003-2014 and in 2015-2026, distinctCoauthorCount >= 3 in both",
    "semantic-subject": "eligible(1936-2026) with publicationCount >= 3",
    "topic": "topics ranked by works (HAS_TOPIC from works) descending, then ID; the first 50 with a usable name and at "
             "most TOPIC_RESEARCHER_CAP researchers; seeded pick",
    "institution": "institutions ranked by affiliated researchers descending, then ID; the first 30 with a usable name "
                   "and at least 3 members with a 2015-2026 metric record; seeded pick",
    "unknown-name": "the first of UNKNOWN_NAMES whose name key is not a researcher's",
    "eligible": "eligible(W): a metric record in W with degreeMeasuresComplete and structuralMeasuresComplete, at least "
                "one coauthor edge in W, and a display name that query-planner-v1 reads as one name (usable_name) whose "
                "name key is unique among all researchers",
}


RANKING_OPS = {"RESEARCHER_RANKING", "BRIDGE_RANKING", "MAXIMUM_TEAM_SIZE"}
CONFIGURED_WINDOWS = (W_ALL, W_EARLY, W_MAIN)
MAX_GRAPH_LIMIT = 100  # retrieval.graphLimit
TOP_N_RE = re.compile(r"\btop\s+([0-9]{1,6})\b")


def expected_served(W, x):
    """review-report-40 F1: the graph items a plan-conformant workflow serves in the label's focus types, from the
    documented stage behaviour (modules/rag .../workflow/GraphStages.scala), and the precision and recall ceilings they
    imply. Rules (query-planner-v1 and the stages; the plan is the label's intended plan):
      - graphLimit = the question's "top N", else 10 when the plan has a ranking metric, else 100 (retrieval.graphLimit);
        rankingSize = min(graphLimit, rankingDepth 100).
      - Metric records: for RESEARCHER_RANKING, BRIDGE_RANKING or MAXIMUM_TEAM_SIZE with a metric, the stored top
        rankingSize of the plan metric in the plan window (every configured window with TEMPORAL_COMPARISON); bridge
        plans also the DISTINCT_COAUTHOR_COUNT top rankingSize; plus every resolved researcher's record in the plan window
        (and in every configured window with TEMPORAL_COMPARISON) when it exists.
      - Largest-team works (MAXIMUM_TEAM_SIZE unless the metric is the average): the plan-window records' first 5
        maximumTeamWorkIds, resolved researchers first, then by rank, the first graphLimit distinct IDs.
      - Coauthor edges (DIRECT_COAUTHORS): per resolved researcher, the incident edges of the plan window ordered by
        joint publications descending, then coauthor ID (direct-coauthors-v1), the first graphLimit.
      - Shortest paths: which shortest paths are served is not predictable, but every hop edge of a shortest path is a
        labelled DAG edge, so the precision ceiling is 1 and the served set is not listed.
    precisionCeiling = |relevant & served| / |served| and recallCeiling = |relevant & served| / |relevant|, over the
    focus types. derive reports the raw set precision next to the ceiling, the ratio, and the served conformance."""
    g, it = x["graph"], x["intended"]
    if not g.get("measured"):
        g.update({"expectedServed": None, "precisionCeiling": None, "recallCeiling": None})
        return
    ops = set(it["operations"])
    metric = it["rankingMetric"]
    w0 = (int(it["window"][:4]), int(it["window"][5:]))
    windows = [w0] + ([w for w in CONFIGURED_WINDOWS if w != w0] if "TEMPORAL_COMPARISON" in ops else [])
    m = TOP_N_RE.search(x["question"].lower())
    graph_limit = min(int(m.group(1)), MAX_GRAPH_LIMIT) if m else (DEFAULT_RANKING_SIZE if metric else MAX_GRAPH_LIMIT)
    size = min(graph_limit, 100)
    resolved = [i["researcherId"] for i in it["identity"] if i.get("status") == "RESOLVED" and i.get("researcherId")]
    focus = set(g.get("focusTypes") or [])
    served, ranks = set(), {}
    if focus & {"METRIC_RECORD", "PUBLICATION"}:
        if ops & RANKING_OPS and metric:
            metrics = [metric] + (["DISTINCT_COAUTHOR_COUNT"] if "BRIDGE_RANKING" in ops else [])
            for mm in metrics:
                for w in (windows if "TEMPORAL_COMPARISON" in ops else [w0]):
                    for k, (r, _v) in enumerate(W.ranking(w, mm)[:size], 1):
                        ranks.setdefault((r, w), k)
        records = set(ranks) | {(r, w) for r in resolved for w in windows if W.m(r, w)}
        if "METRIC_RECORD" in focus:
            served |= {W.ev_metric(r, w) for r, w in records}
        if "PUBLICATION" in focus and "MAXIMUM_TEAM_SIZE" in ops and metric != "AVERAGE_COAUTHORS_PER_PAPER":
            plan_records = sorted({r for r, w in records if w == w0},
                                  key=lambda r: (0 if r in resolved else 1, ranks.get((r, w0), 10 ** 9), r))
            ids = []
            for r in plan_records:
                for wk in (W.m(r, w0).get("maximumTeamWorkIds") or [])[:MAX_WORKS_PER_RESEARCHER]:
                    if wk not in ids:
                        ids.append(wk)
            served |= {W.ev_work(wk) for wk in ids[:graph_limit]}
    if "COAUTHOR_EDGE" in focus and "DIRECT_COAUTHORS" in ops:
        for r in resolved:
            hits = sorted(W.adj.get(w0, {}).get(r, []), key=lambda h: (-h[2], h[0]))[:graph_limit]
            served |= {W.ev_edge(e) for _v, e, _j in hits}
    rel = set(g["relevant"])
    if "SHORTEST_PATH" in ops and "COAUTHOR_EDGE" in focus:
        g.update({"expectedServed": None, "precisionCeiling": 1, "recallCeiling": None,
                  "expectedServedNote": "served shortest paths are not predictable; every hop edge of a shortest path "
                                        "is relevant, so the precision ceiling is 1"})
        return
    hit = len(rel & served)
    g.update({"expectedServed": sorted(served),
              "precisionCeiling": round(hit / len(served), 6) if served else None,
              "recallCeiling": round(hit / len(rel), 6) if rel else None})


def build(data, inputs_info, builder_sha):
    W = World(data)
    used = set()

    def eligible(w, extra=lambda rid: True):
        return [rid for (rid, ww) in W.metrics if ww == w and rid not in used and W.complete(rid, w)
                and W.degree(rid, w) > 0 and W.name_ok(rid) and extra(rid)]

    def take(rule, cands):
        x = pick(rule, cands)
        used.add(x)
        return x

    def nm(rid):
        return W.names[rid]

    qs = []

    def coauthors(rids, w):
        return sorted({v for r in rids for v, _e, _j in W.adj.get(w, {}).get(r, [])} - set(rids))

    def q(category, spec, template, text, intended, graph, semantic, answer, subjects, rules):
        qs.append({"questionId": f"q{len(qs) + 1:02d}", "category": category, "specCategory": spec,
                   "template": template, "question": text, "subjects": subjects, "selectionRules": rules,
                   "intended": intended, "graph": graph, "semantic": semantic, "answer": answer})

    def plan(ops, metric=None, window=None, abstain=False, identity=None):
        return {"operations": sorted(ops), "rankingMetric": metric, "window": wtext(window) if window else None,
                "abstain": abstain, "identity": identity or []}

    def ident(*rids):
        return [{"researcherId": r, "status": "RESOLVED"} for r in rids]

    def topn_graph(metric, w, n, among=None, extra_relevant=None):
        top = W.ranking(w, metric, among)[:n]
        rel = {W.ev_metric(r, w): 1 for r, _v in top}
        rel.update(extra_relevant or {})
        return {"measured": bool(top), "reason": None if top else "no ranked researcher",
                "focusTypes": ["METRIC_RECORD"] + (["PUBLICATION"] if extra_relevant else []), "relevant": rel,
                "topN": {"metric": metric, "window": wtext(w), "n": len(top), "researcherIds": [r for r, _ in top],
                         "values": [fmt_number(v) for _r, v in top], "evidenceIds": [W.ev_metric(r, w) for r, _ in top]},
                "path": None}, [r for r, _ in top]

    def ans_ranked(metric, w, k, n, among=None, numbers=(), extra_allowed=()):
        """Answer expectations of a ranking question (review-report-40 F4): expectedIds = every researcher whose value
        is at least the k-th value (the whole tied group at the cutoff, in ranking order); allowedIds = the expected top
        n plus that group. When more than 10 researchers tie at the cutoff, any of them is a correct answer, so
        identifier recall is not applicable: expectedIds is empty and identifierRecall states why."""
        rk = W.ranking(w, metric, among)
        top = [r for r, _v in rk[:n]]
        if not rk:
            return ans([], numbers, top)
        cut = float(rk[min(k, len(rk)) - 1][1])
        group = [r for r, v in rk if float(v) >= cut]
        a = ans(group if len(group) <= 10 else [], numbers, top + group + list(extra_allowed))
        if len(group) > 10:
            a["identifierRecall"] = (f"not applicable: {len(group)} researchers tie at the cutoff value "
                                     f"{fmt_number(rk[k - 1][1])}, so any of them is a correct answer")
        return a

    def record_graph(pairs, extra=None, focus=("METRIC_RECORD",)):
        rel = {W.ev_metric(r, w): 2 for r, w in pairs}
        rel.update(extra or {})
        return {"measured": True, "reason": None, "focusTypes": list(focus), "relevant": rel, "topN": None, "path": None}

    def sem(primary, secondary=(), names=(), measured=True, reason=None):
        if not measured:
            return {"measured": False, "reason": reason, "primaryResearcherIds": [], "secondaryResearcherIds": [],
                    "names": []}
        return {"measured": True, "reason": None, "primaryResearcherIds": sorted(set(primary)),
                "secondaryResearcherIds": sorted(set(secondary) - set(primary)), "names": list(names)}

    def ans(expected_ids=(), numbers=(), allowed=()):
        return {"expectedIds": list(expected_ids), "expectedNumbers": [fmt_number(n) for n in numbers],
                "allowedIds": sorted(set(allowed) | set(expected_ids))}

    no_sem = "the pre-registered plan issues no semantic query (no resolved researcher and no community, path, topic, " \
             "institution or explanation operation)"

    # ---- coauthor-breadth
    g, top = topn_graph("DISTINCT_COAUTHOR_COUNT", W_MAIN, 10)
    q("coauthor-breadth", "coauthor breadth", "top-n-breadth",
      "Who are the top 10 researchers with the most distinct coauthors between 2015 and 2026?",
      plan(["RESEARCHER_RANKING"], "DISTINCT_COAUTHOR_COUNT", W_MAIN), g, sem([], measured=False, reason=no_sem),
      ans_ranked("DISTINCT_COAUTHOR_COUNT", W_MAIN, 3, 10), [], [])
    g, top = topn_graph("DISTINCT_COAUTHOR_COUNT", W_ALL, 5)
    q("coauthor-breadth", "coauthor breadth", "top-n-number-of-coauthors",
      "Who are the top 5 researchers by number of coauthors between 1936 and 2026?",
      plan(["RESEARCHER_RANKING"], "DISTINCT_COAUTHOR_COUNT", W_ALL), g, sem([], measured=False, reason=no_sem),
      ans_ranked("DISTINCT_COAUTHOR_COUNT", W_ALL, 3, 5), [], [])
    s = take("breadth-subject", eligible(W_MAIN, lambda r: 5 <= W.m(r, W_MAIN)["distinctCoauthorCount"] <= 60))
    q("coauthor-breadth", "coauthor breadth", "count-distinct-coauthors",
      f"How many distinct coauthors does {nm(s)} have between 2015 and 2026?",
      plan(["RESEARCHER_RANKING"], "DISTINCT_COAUTHOR_COUNT", W_MAIN, identity=ident(s)),
      record_graph([(s, W_MAIN)]), sem([s], coauthors([s], W_MAIN)),
      ans([s], [W.m(s, W_MAIN)["distinctCoauthorCount"]], [s]), [s], ["eligible", "breadth-subject"])
    # ---- collaboration-intensity (benchmark category; spec "coauthor breadth" family)
    g, top = topn_graph("WEIGHTED_DEGREE", W_EARLY, DEFAULT_RANKING_SIZE)
    q("collaboration-intensity", "coauthor breadth", "highest-weighted-degree",
      "Who has the highest weighted degree between 2003 and 2014?",
      plan(["RESEARCHER_RANKING"], "WEIGHTED_DEGREE", W_EARLY), g, sem([], measured=False, reason=no_sem),
      ans_ranked("WEIGHTED_DEGREE", W_EARLY, 1, DEFAULT_RANKING_SIZE), [], [])
    # ---- maximum-team-size
    top_rows = W.ranking(W_MAIN, "MAXIMUM_COAUTHORS_ON_ONE_PAPER")[:DEFAULT_RANKING_SIZE]
    works = {W.ev_work(wk): 1 for r, _v in top_rows for wk in (W.m(r, W_MAIN).get("maximumTeamWorkIds") or [])[:MAX_WORKS_PER_RESEARCHER]}
    g, top = topn_graph("MAXIMUM_COAUTHORS_ON_ONE_PAPER", W_MAIN, DEFAULT_RANKING_SIZE, extra_relevant=works)
    q("maximum-team-size", "maximum team size", "largest-team-ranking",
      "Who worked on the largest team between 2015 and 2026?",
      plan(["MAXIMUM_TEAM_SIZE"], "MAXIMUM_COAUTHORS_ON_ONE_PAPER", W_MAIN), g, sem([], measured=False, reason=no_sem),
      ans_ranked("MAXIMUM_COAUTHORS_ON_ONE_PAPER", W_MAIN, 1, DEFAULT_RANKING_SIZE,
                 numbers=[W.m(top[0], W_MAIN)["maximumCoauthorsOnOnePaper"]] if top else []), [], [])
    s = take("team-subject", eligible(W_MAIN, lambda r: W.m(r, W_MAIN)["maximumCoauthorsOnOnePaper"] >= 3))
    wk = {W.ev_work(x): 2 for x in (W.m(s, W_MAIN).get("maximumTeamWorkIds") or [])[:MAX_WORKS_PER_RESEARCHER]}
    q("maximum-team-size", "maximum team size", "largest-team-of-researcher",
      f"What is the largest team size {nm(s)} has worked in between 2015 and 2026?",
      plan(["MAXIMUM_TEAM_SIZE"], "MAXIMUM_COAUTHORS_ON_ONE_PAPER", W_MAIN, identity=ident(s)),
      record_graph([(s, W_MAIN)], wk, ("METRIC_RECORD", "PUBLICATION")), sem([s], coauthors([s], W_MAIN)),
      ans([s], [W.m(s, W_MAIN)["maximumCoauthorsOnOnePaper"]], [s]), [s], ["eligible", "team-subject"])
    s = take("team-subject-average", eligible(W_MAIN, lambda r: W.m(r, W_MAIN)["maximumCoauthorsOnOnePaper"] >= 3))
    q("maximum-team-size", "maximum team size", "average-team-of-researcher",
      f"What is the average team size of {nm(s)} between 2015 and 2026?",
      plan(["MAXIMUM_TEAM_SIZE"], "AVERAGE_COAUTHORS_PER_PAPER", W_MAIN, identity=ident(s)),
      record_graph([(s, W_MAIN)]), sem([s], coauthors([s], W_MAIN)),
      ans([s], [W.m(s, W_MAIN)["averageCoauthorsPerPaper"]], [s]), [s], ["eligible", "team-subject"])

    # ---- direct-collaboration
    def direct_graph(s, w):
        hits = sorted(W.adj.get(w, {}).get(s, []), key=lambda x: (-x[2], x[0]))
        rel = {}
        for i, (v, e, j) in enumerate(hits):
            rel[W.ev_edge(e)] = 3 if i < 10 else (2 if j >= 2 else 1)
        return {"measured": bool(rel), "reason": None, "focusTypes": ["COAUTHOR_EDGE"], "relevant": rel, "topN": None,
                "path": None}, [v for v, _e, _j in hits]
    s = take("direct-moderate", eligible(W_MAIN, lambda r: 5 <= W.degree(r, W_MAIN) <= 20))
    g, co = direct_graph(s, W_MAIN)
    q("direct-collaboration", "direct collaboration", "coauthors-of-name",
      f"Who are the coauthors of {nm(s)} between 2015 and 2026?",
      plan(["DIRECT_COAUTHORS"], None, W_MAIN, identity=ident(s)), g, sem([s], co),
      ans([s] + co[:3], [len(co)], [s] + co), [s], ["eligible", "direct-moderate"])
    high = eligible(W_MAIN, lambda r: W.degree(r, W_MAIN) > 100)
    if not high:
        high = sorted(eligible(W_MAIN), key=lambda r: (-W.degree(r, W_MAIN), r))[:20]
    s = take("direct-high", high)
    g, co = direct_graph(s, W_MAIN)
    q("direct-collaboration", "direct collaboration", "coauthors-of-name-high-degree",
      f"Who are the coauthors of {nm(s)} between 2015 and 2026?",
      plan(["DIRECT_COAUTHORS"], None, W_MAIN, identity=ident(s)), g, sem([s], co),
      ans([s] + co[:3], [len(co)], [s] + co), [s], ["eligible", "direct-high"])
    a = take("pair-coauthor", eligible(W_MAIN, lambda r: 3 <= W.degree(r, W_MAIN) <= 30 and any(
        W.name_ok(v) and W.complete(v, W_MAIN) and v not in used for v, _e, _j in W.adj[W_MAIN][r])))
    b = take("pair-coauthor-b", [v for v, _e, _j in W.adj[W_MAIN][a]
                                 if v not in used and W.name_ok(v) and W.complete(v, W_MAIN)])
    e = W.edge_by_pair[(W_MAIN, min(a, b), max(a, b))]
    q("direct-collaboration", "direct collaboration", "has-coauthored-with",
      f"Has {nm(a)} coauthored with {nm(b)} between 2015 and 2026?",
      plan(["DIRECT_COAUTHORS"], None, W_MAIN, identity=ident(a, b)),
      {"measured": True, "reason": None, "focusTypes": ["COAUTHOR_EDGE"], "relevant": {W.ev_edge(e["edgeId"]): 3},
       "topN": None, "path": None}, sem([a, b], coauthors([a, b], W_MAIN)),
      ans([a, b], [e["jointPublicationCount"]], [a, b]), [a, b], ["eligible", "pair-coauthor"])
    s = take("direct-id-probe", eligible(W_MAIN, lambda r: 5 <= W.degree(r, W_MAIN) <= 20 and r.startswith("sc-researcher:")))
    g, co = direct_graph(s, W_MAIN)
    q("direct-collaboration", "direct collaboration", "coauthors-of-id-probe",
      f"Who are the coauthors of {s} between 2015 and 2026?",
      plan(["DIRECT_COAUTHORS"], None, W_MAIN), g, sem([s], co),
      ans([s] + co[:3], [len(co)], [s] + co), [s], ["eligible", "direct-id-probe"])

    # ---- shortest-path
    src = take("path-source", eligible(W_MAIN, lambda r: 3 <= W.degree(r, W_MAIN) <= 30
                                       and (W.m(r, W_MAIN).get("componentSize") or 0) >= 100))
    dist_s = W.bfs(src, W_MAIN, limit=MAX_PATH_DEPTH)
    for d in (2, 3):
        tgt = take(f"path-target-{d}", [r for r, x in dist_s.items() if x == d and r not in used
                                        and W.complete(r, W_MAIN) and W.name_ok(r)])
        dist_t = W.bfs(tgt, W_MAIN, limit=d)
        dag, nodes = [], set()
        for u, nb in W.adj[W_MAIN].items():
            for v, eid, _j in nb:
                if dist_s.get(u, 99) + 1 + dist_t.get(v, 99) == d:
                    dag.append(eid)
                    nodes |= {u, v}
        dag = sorted(set(dag))
        q("shortest-path", "shortest paths", f"shortest-path-distance-{d}",
          f"What is the shortest path between {nm(src)} and {nm(tgt)} between 2015 and 2026?",
          plan(["SHORTEST_PATH"], None, W_MAIN, identity=ident(src, tgt)),
          {"measured": True, "reason": None, "focusTypes": ["COAUTHOR_EDGE"], "relevant": {W.ev_edge(x): 2 for x in dag},
           "topN": None, "path": {"source": src, "target": tgt, "window": wtext(W_MAIN), "distance": d,
                                  "dagEdgeIds": dag, "maxDepth": MAX_PATH_DEPTH}},
          sem([src, tgt], sorted(nodes)), ans([src, tgt], [d], sorted(nodes)), [src, tgt],
          ["eligible", "path-source", "path-target-d"])

    def comp(r):
        return W.m(r, W_MAIN).get("componentId")
    a = take("nopath-pair", eligible(W_MAIN, lambda r: (W.m(r, W_MAIN).get("componentSize") or 0) >= 2))
    b = take("nopath-pair-b", eligible(W_MAIN, lambda r: comp(r) != comp(a) and (W.m(r, W_MAIN).get("componentSize") or 0) >= 2))
    q("shortest-path", "shortest paths", "no-path-control",
      f"Is there a coauthorship path between {nm(a)} and {nm(b)} within 6 hops between 2015 and 2026?",
      plan(["SHORTEST_PATH"], None, W_MAIN, identity=ident(a, b)),
      {"measured": False, "reason": "no-path control (different components): scored by pathCorrect only",
       "focusTypes": ["COAUTHOR_EDGE"], "relevant": {}, "topN": None,
       "path": {"source": a, "target": b, "window": wtext(W_MAIN), "distance": None, "dagEdgeIds": [],
                "maxDepth": MAX_PATH_DEPTH}},
      sem([a, b], coauthors([a, b], W_MAIN)), ans([a, b], [], [a, b]), [a, b], ["eligible", "nopath-pair"])

    # ---- components
    s = take("component-subject", eligible(W_MAIN))
    q("components", "components", "component-of",
      f"Which connected component is {nm(s)} in between 2015 and 2026?",
      plan(["COMPONENT_LOOKUP"], None, W_MAIN, identity=ident(s)), record_graph([(s, W_MAIN)]),
      sem([s], coauthors([s], W_MAIN)), ans([s], [W.m(s, W_MAIN)["componentSize"]], [s]), [s],
      ["eligible", "component-subject"])
    a = take("component-pair", eligible(W_MAIN))
    b = take("component-pair-b", eligible(W_MAIN, lambda r: comp(r) != comp(a)))
    q("components", "components", "same-component",
      f"Are {nm(a)} and {nm(b)} in the same component between 2015 and 2026?",
      plan(["COMPONENT_LOOKUP"], None, W_MAIN, identity=ident(a, b)), record_graph([(a, W_MAIN), (b, W_MAIN)]),
      sem([a, b], coauthors([a, b], W_MAIN)), ans([a, b], [], [a, b]), [a, b], ["eligible", "component-pair"])

    # ---- communities
    def cid(r):
        return W.m(r, W_MAIN).get("communityId")
    for rule, same in (("community-same", True), ("community-diff", False)):
        def partner_ok(r, v):
            return (v not in used and W.name_ok(v) and W.complete(v, W_MAIN) and cid(v) is not None
                    and (cid(v) == cid(r)) == same)
        a = take(rule, eligible(W_MAIN, lambda r: cid(r) is not None and any(
            partner_ok(r, v) for v, _e, _j in W.adj[W_MAIN][r])))
        b = take(rule + "-b", [v for v, _e, _j in W.adj[W_MAIN][a] if partner_ok(a, v)])
        q("communities", "communities", f"compare-communities-{'same' if same else 'different'}",
          f"Compare the communities of {nm(a)} and {nm(b)} between 2015 and 2026.",
          plan(["COMMUNITY_COMPARISON"], None, W_MAIN, identity=ident(a, b)), record_graph([(a, W_MAIN), (b, W_MAIN)]),
          sem([a, b], coauthors([a, b], W_MAIN)), ans([a, b], [], [a, b]), [a, b], ["eligible", rule])
    s = take("community-size", eligible(W_MAIN, lambda r: cid(r) is not None and W.m(r, W_MAIN).get("communitySize")))
    q("communities", "communities", "community-size",
      f"How large is the community of {nm(s)} between 2015 and 2026?",
      plan(["COMMUNITY_COMPARISON"], None, W_MAIN, identity=ident(s)), record_graph([(s, W_MAIN)]),
      sem([s], coauthors([s], W_MAIN)), ans([s], [W.m(s, W_MAIN)["communitySize"]], [s]), [s],
      ["eligible", "community-size"])

    # ---- bridge-researchers
    g, top = topn_graph("BRIDGE_SCORE", W_MAIN, DEFAULT_RANKING_SIZE)
    q("bridge-researchers", "bridge researchers", "top-bridge",
      "Who are the top bridge researchers between 2015 and 2026?",
      plan(["BRIDGE_RANKING"], "BRIDGE_SCORE", W_MAIN), g, sem(top, measured=True),
      ans_ranked("BRIDGE_SCORE", W_MAIN, 3, DEFAULT_RANKING_SIZE), [], [])
    bridge = [r for r, _v in W.ranking(W_MAIN, "BRIDGE_SCORE")]
    cands = [r for r in bridge[:10] if r in set(eligible(W_MAIN))] or [r for r in bridge[:50] if r in set(eligible(W_MAIN))]
    s = take("bridge-subject", cands)
    g = record_graph([(s, W_MAIN)], {W.ev_metric(r, W_MAIN): 1 for r in bridge[:DEFAULT_RANKING_SIZE] if r != s})
    g["subjectRank"] = {"metric": "BRIDGE_SCORE", "window": wtext(W_MAIN), "rank": bridge.index(s) + 1,
                        "rule": "top 10 if one is eligible, otherwise top 50 (bridge-subject)"}
    q("bridge-researchers", "bridge researchers", "is-bridge",
      f"Is {nm(s)} a bridge researcher between 2015 and 2026?",
      plan(["BRIDGE_RANKING"], "BRIDGE_SCORE", W_MAIN, identity=ident(s)), g, sem([s], coauthors([s], W_MAIN)),
      ans([s], [W.m(s, W_MAIN)["bridgeScore"]], [s]), [s], ["eligible", "bridge-subject"])
    # ---- coreness (benchmark category; spec "components" family: k-core)
    g, top = topn_graph("CORENESS", W_MAIN, DEFAULT_RANKING_SIZE)
    q("coreness", "components", "highest-coreness", "Who has the highest coreness between 2015 and 2026?",
      plan(["RESEARCHER_RANKING"], "CORENESS", W_MAIN), g, sem([], measured=False, reason=no_sem),
      ans_ranked("CORENESS", W_MAIN, 1, DEFAULT_RANKING_SIZE,
                 numbers=[W.m(top[0], W_MAIN)["coreness"]] if top else []), [], [])

    # ---- temporal-change
    def temporal_ok(r):
        return (W.complete(r, W_EARLY) and W.m(r, W_EARLY)["distinctCoauthorCount"] >= 3
                and W.m(r, W_MAIN)["distinctCoauthorCount"] >= 3)
    for rule, tmpl, text in (
            ("temporal-subject", "collaborations-change", "How did the collaborations of {n} change between 2003-2014 and 2015-2026?"),
            ("temporal-subject-counts", "compare-coauthor-counts", "Compare the coauthor counts of {n} in 2003-2014 and 2015-2026.")):
        s = take(rule, eligible(W_MAIN, temporal_ok))
        g = record_graph([(s, W_EARLY), (s, W_MAIN)])
        if W.m(s, W_ALL):
            g["relevant"][W.ev_metric(s, W_ALL)] = 1
        nums = [W.m(s, W_EARLY)["distinctCoauthorCount"], W.m(s, W_MAIN)["distinctCoauthorCount"]]
        q("temporal-change", "temporal change", tmpl, text.format(n=nm(s)),
          plan(["TEMPORAL_COMPARISON"], None, W_EARLY, identity=ident(s)), g,
          sem([s], coauthors([s], W_EARLY) + coauthors([s], W_MAIN)), ans([s], nums, [s]), [s],
          ["eligible", "temporal-subject"])

    # ---- topics
    by_works = sorted(W.topic_works, key=lambda t: (-len(W.topic_works[t]), t))
    topic_c = [t for t in by_works if usable_topic(W.topics.get(t))
               and len(W.topic_researchers.get(t, ())) <= TOPIC_RESEARCHER_CAP][:50]
    t1 = pick("topic", topic_c)
    t2 = pick("topic-ranking", [t for t in topic_c if t != t1] or topic_c)
    for t, tmpl in ((t1, "who-works-on-topic"), (t2, "most-coauthors-on-topic")):
        tname = W.topics[t].lower()
        trs = sorted(W.topic_researchers.get(t, set()))
        if tmpl == "who-works-on-topic":
            q("topics", "topics", tmpl, f"Who works on {tname}?",
              plan(["SEMANTIC_EXPLANATION", "TOPIC_FILTER"], None, DEFAULT_WINDOW),
              {"measured": False, "reason": "no deterministic graph operation: TOPIC_FILTER selects topic summaries "
               "(semantic context) only (modules/rag .../workflow/Evidence.scala SemanticContextAgent.queries)",
               "focusTypes": [], "relevant": {}, "topN": None, "path": None},
              sem(trs, names=[W.topics[t]]), ans([], [], trs), [t], ["topic"])
        else:
            g, top = topn_graph("DISTINCT_COAUTHOR_COUNT", W_MAIN, DEFAULT_RANKING_SIZE, among=set(trs))
            q("topics", "topics", tmpl,
              f"Who has the most coauthors among researchers working on {tname} between 2015 and 2026?",
              plan(["RESEARCHER_RANKING", "TOPIC_FILTER"], "DISTINCT_COAUTHOR_COUNT", W_MAIN), g,
              sem(trs, names=[W.topics[t]]),
              ans_ranked("DISTINCT_COAUTHOR_COUNT", W_MAIN, 3, DEFAULT_RANKING_SIZE, among=set(trs),
                         extra_allowed=trs), [t], ["topic"])

    # ---- institutions
    def members_with_rows(i):
        return [r for r in W.members.get(i, ()) if W.m(r, W_MAIN)]
    inst_c = [i for i in sorted(W.members, key=lambda i: (-len(W.members[i]), i))
              if usable_institution(W.institutions.get(i)) and len(members_with_rows(i)) >= 3][:30]
    i1 = pick("institution", inst_c)
    i2 = pick("institution-describe", [i for i in inst_c if i != i1] or inst_c)
    mem1 = sorted(W.members.get(i1, ()))
    g, top = topn_graph("PUBLICATION_COUNT", W_MAIN, DEFAULT_RANKING_SIZE, among=set(mem1))
    q("institutions", "institutions", "institution-most-publications",
      f"Which researchers at {W.institutions[i1]} have the most publications between 2015 and 2026?",
      plan(["INSTITUTION_FILTER", "RESEARCHER_RANKING"], "PUBLICATION_COUNT", W_MAIN), g,
      sem(mem1, names=[W.institutions[i1]]),
      ans_ranked("PUBLICATION_COUNT", W_MAIN, 3, DEFAULT_RANKING_SIZE, among=set(mem1), extra_allowed=mem1), [i1],
      ["institution"])
    mem2 = sorted(W.members.get(i2, ()))
    q("institutions", "institutions", "describe-institution", f"Describe the research of {W.institutions[i2]}.",
      plan(["INSTITUTION_FILTER", "SEMANTIC_EXPLANATION"], None, DEFAULT_WINDOW),
      {"measured": False, "reason": "no deterministic graph operation: INSTITUTION_FILTER selects institution "
       "summaries (semantic context) only (Evidence.scala SemanticContextAgent.queries)", "focusTypes": [],
       "relevant": {}, "topN": None, "path": None},
      sem(mem2, names=[W.institutions[i2]]), ans([], [], mem2), [i2], ["institution"])

    # ---- evidence (spec "evidence"): semantic explanation, identity, window abstention, ID-form probe
    for rule, tmpl, text in (("semantic-subject", "explain-research", "Explain what {n} researches."),
                             ("semantic-subject-work", "what-does-work-on", "What does {n} work on?")):
        s = take(rule, eligible(W_ALL, lambda r: W.m(r, W_ALL)["publicationCount"] >= 3))
        q("evidence-semantic", "evidence", tmpl, text.format(n=nm(s)),
          plan(["SEMANTIC_EXPLANATION"], None, DEFAULT_WINDOW, identity=ident(s)), record_graph([(s, W_ALL)]),
          sem([s], coauthors([s], W_ALL)), ans([s], [], [s]), [s], ["eligible", "semantic-subject"])
    keys = W.name_key_counts
    unknown = next((n for n in UNKNOWN_NAMES if name_key(n) not in keys), None)
    if unknown is None:
        raise BuildError("every UNKNOWN_NAMES entry is a researcher's name")
    q("evidence-identity", "evidence", "unknown-person-abstention", f"Who are the coauthors of {unknown}?",
      plan(["DIRECT_COAUTHORS"], None, DEFAULT_WINDOW, abstain=True,
           identity=[{"query": unknown, "status": "NOT_FOUND"}]),
      {"measured": False, "reason": "abstention control: no researcher has this name", "focusTypes": [], "relevant": {},
       "topN": None, "path": None},
      sem([], measured=False, reason="abstention control"), ans(), [], ["unknown-name"])
    q("evidence-window", "evidence", "unconfigured-window-abstention",
      "Who had the most publications between 2010 and 2014?",
      plan(["RESEARCHER_RANKING"], "PUBLICATION_COUNT", (2010, 2014), abstain=True),
      {"measured": False, "reason": "abstention control: 2010-2014 is not a configured window, so no stored ranking "
       "exists (graph.windows)", "focusTypes": [], "relevant": {}, "topN": None, "path": None},
      sem([], measured=False, reason="abstention control"), ans(), [], [])
    s = take("breadth-id-probe", eligible(W_MAIN, lambda r: 5 <= W.m(r, W_MAIN)["distinctCoauthorCount"] <= 60
                                          and r.startswith("sc-researcher:")))
    q("evidence-identity", "evidence", "count-distinct-coauthors-id",
      f"How many distinct coauthors does {s} have between 2015 and 2026?",
      plan(["RESEARCHER_RANKING"], "DISTINCT_COAUTHOR_COUNT", W_MAIN), record_graph([(s, W_MAIN)]),
      sem([s], coauthors([s], W_MAIN)), ans([s], [W.m(s, W_MAIN)["distinctCoauthorCount"]], [s]), [s],
      ["eligible", "breadth-id-probe"])

    # ---- ID-form probes (review-report-40 F5; decision-21). The labels state the correct behaviour (resolve the ID and
    # answer); q11's known defect is a separate pre-registered prediction, so the run measures it as a failure.
    for x in qs:
        if x["template"] in ("coauthors-of-id-probe", "count-distinct-coauthors-id"):
            x["probe"] = "id-form"
            x["intended"]["identity"] = ident(x["subjects"][0])
        if x["template"] == "coauthors-of-id-probe":
            x["knownDefect"] = {
                "decision": "decision-21", "report": "agent-report-133", "predictedAbstain": True,
                "description": "decision-21 planner ID-after-cue defect: the person cue captures only the ID prefix "
                               "before ':', which becomes an unparsed name, so the workflow is predicted to abstain "
                               "(documented, not fixed); the expected behaviour stays an answer"}
        if x["template"] == "count-distinct-coauthors-id":
            x["probeRole"] = "no-cue control of q11's ID form: expected and predicted to answer"
    for x in qs:
        expected_served(W, x)

    questions = {"schemaVersion": QUESTIONS_SCHEMA,
                 "questions": [{"questionId": x["questionId"], "question": x["question"]} for x in qs]}
    qtext = json.dumps(questions, indent=2, sort_keys=True, ensure_ascii=False) + "\n"
    check_runner_rules(questions, qtext)
    labels = {
        "schemaVersion": LABELS_SCHEMA, "labelSetVersion": LABEL_SET_VERSION, "questionSetVersion": QUESTION_SET_VERSION,
        "questionsSha256": sha256_bytes(qtext.encode("utf-8")),
        "builder": {"path": "experiments/tools/build_labels.py", "version": BUILDER_VERSION, "sha256": builder_sha},
        "seed": SEED, "inputs": inputs_info, "graphRunId": W.run_id, "metricVersion": W.metric_version,
        "windows": [wtext(W_ALL), wtext(W_EARLY), wtext(W_MAIN)], "defaultWindow": wtext(DEFAULT_WINDOW),
        "selectionRules": RULES,
        "gradeScale": {
            "graph": ("integer grades 0-3 (0 = not in relevant). Direct coauthor edges (q08-q11): 3 for the 10 edges with "
                      "the most joint publications (ties by coauthor ID), 2 for every other edge with at least 2 joint "
                      "publications, 1 for the rest. The asked pair's edge (q10): 3. A named researcher's metric record, "
                      "and the largest-team works of the named researcher (q06): 2; temporal questions also grade the "
                      "1936-2026 record 1. Shortest-path edges (on some shortest path): 2. Expected top-N metric records, "
                      "the top researchers' largest-team works (q05) and, in q21, the other bridge top-10 records: 1"),
            "semantic": ("judged by derive.py from the evidence read: 2 = its researcherIds include a primary "
                         "researcher or its content contains a target name (case-folded), 1 = its researcherIds include "
                         "a secondary researcher, 0 otherwise; an item not read is unjudged and counts as 0")},
        "precisionCeilingRule": ("expected_served (build_labels.py): the focus-type items a plan-conformant workflow "
                                 "serves under its documented stage behaviour; precisionCeiling = relevant and served / "
                                 "served, recallCeiling = relevant and served / relevant"),
        "questions": qs,
    }
    ltext = json.dumps(labels, indent=2, sort_keys=True, ensure_ascii=False) + "\n"
    return qtext, ltext


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="Build the e0 question set and labels from the ground-truth extract.")
    ap.add_argument("--exp-dir", required=True)
    ap.add_argument("--check", action="store_true", help="rebuild in memory and compare with the committed files")
    a = ap.parse_args(argv)
    exp = os.path.realpath(a.exp_dir)
    try:
        data, info = load_extract(exp)
        qtext, ltext = build(data, info, sha256_file(os.path.realpath(__file__)))
    except (BuildError, OSError, ValueError, KeyError) as e:
        print(f"REFUSED {type(e).__name__}: {e}", file=sys.stderr)
        return 3
    qp, lp = os.path.join(exp, "questions.json"), os.path.join(exp, "labels.json")
    def current(p):
        if not os.path.isfile(p):
            return None
        with open(p, encoding="utf-8") as f:
            return f.read()
    if a.check:
        bad = [p for p, t in ((qp, qtext), (lp, ltext)) if current(p) != t]
        if bad:
            print("CHECK FAILED: differs from a rebuild: " + ", ".join(bad), file=sys.stderr)
            return 1
        print("CHECK OK: questions.json and labels.json equal a rebuild")
        return 0
    for p, t in ((qp, qtext), (lp, ltext)):
        with open(p + ".partial", "w", encoding="utf-8") as f:
            f.write(t)
        os.replace(p + ".partial", p)
    print(f"WROTE {qp} (sha256 {sha256_bytes(qtext.encode('utf-8'))}) and {lp} (sha256 {sha256_bytes(ltext.encode('utf-8'))})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
