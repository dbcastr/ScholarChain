#!/usr/bin/env python3
"""Independent oracle for the ScholarChain stable-ID formulas (owner: domain-engineer).

Re-implements the preimage encoding documented in scholarchain.core.ids.Hashing from its
specification, without sharing code with the Scala implementation, and prints the known-answer
vectors frozen in StableIdContractSuite. Run: python3 -I stable-id-oracle.py
"""
import hashlib


def enc(s: str) -> bytes:
    b = s.encode("utf-8")
    return str(len(b)).encode("ascii") + b":" + b


def preimage(tag, fields):
    out = enc(tag)
    for f in fields:
        if isinstance(f, list):
            out += enc(str(len(f)))
            for x in f:
                out += enc(x)
        else:
            out += enc(f)
    return out


def h(tag, fields):
    return hashlib.sha256(preimage(tag, fields)).hexdigest()


def content(text):
    return "sha256:" + hashlib.sha256(text.encode("utf-8")).hexdigest()


def cp_sorted(xs):
    # Unicode code-point order == Python str order.
    return sorted(set(xs))


print("preimage-hex", preimage("scholarchain:test:v1", ["a", "", ["x", "y"], []]).hex())
print("preimage-sha", h("scholarchain:test:v1", ["a", "", ["x", "y"], []]))
print("content-empty", content(""))
print("content-profile", content("Example profile text."))

work = h("scholarchain:work:v1", [
    "work-id-v1",
    "bounded coauthor graphs for temporal collaboration analysis",
    ["2021"],
    ["ilsa varnquist", "tomasz quellen"],
])
print("work-fallback", "sc-work:work-id-v1:" + work)

# Researcher anchor policy anchor-source-priority-v1: highest-priority source present, then the
# smallest mention ID (code-point order) among that source's mentions.
ANCHOR_POLICY = "anchor-source-priority-v1"
PRIORITY = ["dblp", "openalex", "crossref", "orcid", "opencitations"]


def anchor_of(mention_ids):
    def source(m):
        assert m.startswith("mention:")
        return m[len("mention:"):].split(":", 1)[0]
    best = min(PRIORITY.index(source(m)) for m in mention_ids)
    return min(m for m in mention_ids if PRIORITY.index(source(m)) == best)


def researcher(policy, mention_ids):
    return "sc-researcher:" + policy + ":" + h(
        "scholarchain:researcher:v2", [policy, ANCHOR_POLICY, anchor_of(mention_ids)])


DBLP2 = "mention:dblp:journals/scholarchain-synthetic/VarnquistQO21#2"
mentions = ["mention:openalex:W1#1", DBLP2]
print("researcher-cluster", researcher("er-v1", mentions))
print("researcher-cluster-crossref-joins",
      researcher("er-v1", mentions + ["mention:crossref:10.5555/scholarchain-synthetic.0001#1"]))
low = ["mention:orcid:0000-0000-0000-001X#1", "mention:opencitations:omid:br/1#3"]
print("researcher-cluster-orcid-anchored", researcher("er-v1", low))
print("researcher-cluster-crossref-promotes",
      researcher("er-v1", low + ["mention:crossref:10.5555/scholarchain-synthetic.0001#1"]))

a, b = sorted(["orcid:0000-0000-0000-0028", "orcid:0000-0000-0000-001X"])
edge = "coauthor-" + h("scholarchain:coauthor-edge:v1", [a, b, "2015", "2026", "coauthor-graph-v2"])
print("coauthor-edge", edge)
# The graph policy label is an input: a neutral synthetic alternate label gives a different ID.
print("coauthor-edge-policy-alt", "coauthor-" + h(
    "scholarchain:coauthor-edge:v1", [a, b, "2015", "2026", "coauthor-graph-test-alt-v1"]))

gedge = "edge-" + h("scholarchain:graph-edge:v1", ["COAUTHORED_WITH", a, b, "graph-v1", [edge]])
print("graph-edge", gedge)

authored = "edge-" + h("scholarchain:graph-edge:v1", [
    "AUTHORED", "orcid:0000-0000-0000-0028", "doi:10.5555/scholarchain-synthetic.0001", "graph-v1",
    cp_sorted(["mention:dblp:journals/scholarchain-synthetic/VarnquistQO21#3"]),
])
print("graph-edge-authored", authored)

chunk = "chunk-" + h("scholarchain:chunk:v1", [
    "orcid:0000-0000-0000-001X", "2026-10-14", "researcher-profile", ["0"], content("Example profile text."),
])
print("chunk", chunk)

run = "run-" + h("scholarchain:run:v1", [
    "hadoop.dblp-extract",
    "0123456789abcdef0123456789abcdef01234567",
    content("config"),
    cp_sorted(["openalex/2026-10-14", "dblp/2026-10-03"]),
    [],
    ["maxTeamSize", "partitions"],
    ["500", "64"],
    "1",
])
print("run", run)

# Metric record IDs (metric-record-v1): researcher, window start and end years, metric version.
# The producing run is not hashed here; the evidence ID adds it.
metric = "metric-" + h("scholarchain:metric-record:v1", [
    "orcid:0000-0000-0000-001X", "2015", "2026", "collaboration-metrics-v1",
])
print("metric-record", metric)
print("metric-record-metrics-v2", "metric-" + h("scholarchain:metric-record:v1", [
    "orcid:0000-0000-0000-001X", "2015", "2026", "collaboration-metrics-v2",
]))
print("metric-record-window-2020", "metric-" + h("scholarchain:metric-record:v1", [
    "orcid:0000-0000-0000-001X", "2020", "2026", "collaboration-metrics-v1",
]))

ev = "ev-" + h("scholarchain:evidence:v1", ["METRIC_RECORD", metric, run])
print("evidence", ev)

bundle = "bundle-" + h("scholarchain:evidence-bundle:v1", ["qry-example-1", cp_sorted([ev])])
print("bundle", bundle)

# The frozen evidence-bundle-v1 wire example: the metric evidence above plus the researcher-profile
# semantic evidence over the chunk above.
profile_ev = "ev-" + h("scholarchain:evidence:v1", ["RESEARCHER_PROFILE", chunk, run])
print("evidence-profile", profile_ev)
print("bundle-wire-example",
      "bundle-" + h("scholarchain:evidence-bundle:v1", ["qry-example-1", cp_sorted([ev, profile_ev])]))

# Match candidate IDs (match-candidate-v1): sides keyed "<id>|<source>|<sourceRecordId>", ordered
# by code point; the feature policy version is not part of the identity.
def candidate(kind, key_x, key_y, blocking_policy):
    a, b = sorted([key_x, key_y])
    assert a != b
    return "cand-" + h("scholarchain:match-candidate:v1", [kind, a, b, blocking_policy])


DBLP_KEY = "journals/scholarchain-synthetic/VarnquistQO21"
SYN_DOI = "10.5555/scholarchain-synthetic.0001"
cand_r_dblp = "mention:dblp:" + DBLP_KEY + "#1|dblp|" + DBLP_KEY
cand_r_crossref = "mention:crossref:" + SYN_DOI + "#1|crossref|" + SYN_DOI
print("candidate-researcher", candidate("RESEARCHER", cand_r_dblp, cand_r_crossref, "blocking-v1"))
cand_w_dblp = "doi:" + SYN_DOI + "|dblp|" + DBLP_KEY
cand_w_crossref = "doi:" + SYN_DOI + "|crossref|" + SYN_DOI
print("candidate-work", candidate("WORK", cand_w_dblp, cand_w_crossref, "blocking-v1"))
print("candidate-researcher-blocking-v2",
      candidate("RESEARCHER", cand_r_dblp, cand_r_crossref, "blocking-v2"))
print("content-abstract", content("We study bounded coauthor graphs."))

# Idempotency record IDs (idempotency-record-v1): principal, operation wire string, and the
# ContentHash of the Idempotency-Key. The raw key is never an input.
idem_key_hash = content("example-idempotency-key-0001")
print("idempotency-key-hash", idem_key_hash)
print("idempotency-record", "idem-" + h("scholarchain:idempotency:v1", [
    "demo-client", "POST /v1/query", idem_key_hash,
]))
print("idempotency-record-other-principal", "idem-" + h("scholarchain:idempotency:v1", [
    "other-client", "POST /v1/query", idem_key_hash,
]))
