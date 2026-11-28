#!/usr/bin/env python3
"""Phase 16 group 4 (answer quality): independent claim audit of the frozen e0 r1 answers. Owner: experiment-engineer.
Standard library only. Rules version answer-audit-v3 (PLAN.md 5.1 and 5.2), written before any run and never fitted to
the answers. Script version answer-audit-v4 (Phase 16 repair-07, output layout only, no rule change): v3 wrote the
percentile-bootstrap interval of "mean claim support per answer" into the wilson_low and wilson_high columns of
claim_support.csv, and summary.md showed only the Clopper-Pearson columns, so that row's interval was blank there.
claim_support.csv now has bootstrap_low and bootstrap_high columns (the names retrieval_tables.py uses): proportion rows
leave them empty, and the mean row leaves the Wilson and Clopper-Pearson columns empty. summary.md shows all four
interval columns. abstention_and_validity.csv is unchanged.

    python3 -I experiments/tools/answer_audit.py experiments/p16-answer-audit/raw/<run_id> [--out DIR]

The p16-answer-audit run (kind offline-answer-audit) records only the verified list of its inputs; the inputs are
frozen already. This script re-verifies each input's sha256 against the run record and reads:
  e0-responses, e0-explain, e0-evidence    e0 raw (query replies, explain records, read evidence items)
  e0-labels                                 e0-labels-v1 (intended abstention, probes)
  e0-derived-questions                      derive v13's questions.csv (pathCorrect per question)
  extract-researchers, extract-researcher-metrics, extract-graph-edges   the committed e0 extract
  export-graph-nodes-<n>                    the full export's node parts (Work existence and year), root "export"

Rules (answer-audit-v3; v2 = repair 03: the NOT_AUDITABLE rule for claims with nothing compared, the pre-registered
abstention-reason mapping, and the pathCorrect table; v3 = repair 04: all six SEMANTIC_* codes of the rag source and a
^SEMANTIC_ prefix rule map to "semantic retrieval"):
  ID      every researcher ID in a claim (orcid:... or sc-researcher:...) must exist in the extract's researcher list.
  NUMBER  every number token of a VERIFIED claim (derive v13's token rule: comma thousands, optional decimals; taken
          after removing the researcher IDs, whose digits are not numbers) must be
          one of: a numeric field of a METRIC_RECORD the claim cites, compared with the EXTRACT row of the same
          researcher and window (not with the served value), equal or equal after rounding to the token's decimals; a
          year of the cited evidence window; or a rank token (an integer from 1 to 100 right after "rank", "ranks",
          "ranked", "top" or "#"), which is counted as not audited.
  VERDICT per VERIFIED claim, in this order: DISAGREES when an ID is unknown, or when the claim cites at least one
          METRIC_RECORD and a number is matched by none of the above; NOT_AUDITABLE when it has a number that is not
          a year or rank token but cites no METRIC_RECORD; NOT_AUDITABLE when nothing was compared (no researcher ID
          was checked and no number was matched against a metric value: only years, rank tokens or no number);
          otherwise AGREES (every ID known, every number matched, and at least one ID or metric value compared).
          Claims that are not VERIFIED are listed with their system status and are not audited.
  Contradiction rate (independent) = DISAGREES / (AGREES + DISAGREES); the system's own rate (CONTRADICTED / claims) is
          reported next to it and is the verifier's self-report, not the evaluation.
  Abstention: a 2x2 of expected (labels intended.abstain) against actual (answer.abstained) over the non-probe
          questions; the controls q14, q31 and q32 are also listed apart. Reasons come from the explain issues codes
          (never regex over prose). The primary reason is the first issue whose code is an abstention-reason-v1 code
          (ABSTENTION_REASONS, the rag AbstentionReason vocabulary; each abstaining run carries exactly one), else the
          first issue. Every code is grouped by ABSTENTION_REASONS, then STAGE_ISSUES (context codes such as
          OUTPUT_VIOLATIONS, NO_RANKING and the store-error codes), then REASON_PREFIXES; anything left is "other", and
          summary.md lists each "other" code with its questions.
  pathCorrect: derive v13's pathCorrect is reported per question in path_correct.csv with the number of GRAPH_PATH
          items read, and as "pathCorrect (v13), an abstention-driven score, not path validity" with the count of path
          facts it validated (PLAN.md 5.1): a no-path label scores True when no GRAPH_PATH item was served, so the
          score can be True without any path being checked.
  Publication validity: each PUBLICATION item's work exists as a Work node, has a year, and every listed researcher has
          an AUTHORED edge to it in the extract.
  Served fidelity: each METRIC_RECORD's served values equal the extract row (every field the extract carries).
Intervals (PLAN.md section 1): proportions Wilson and Clopper-Pearson; the mean claim support per answer a seeded
percentile bootstrap over answers (bootstrap_low, bootstrap_high); claim-level rates are labelled "claims within an
answer are not independent"; n < 10 is descriptive.
Outputs (default experiments/p16-evaluation/derived/<run_id>/): claims.csv, claim_support.csv, abstention_matrix.csv,
abstention_reasons.csv, path_correct.csv, publication_validity.csv, served_metric_fidelity.csv,
identifier_existence.csv, abstention_and_validity.csv, summary.md, derived-manifest.json.
"""

from __future__ import annotations

import argparse
import collections
import csv
import gzip
import json
import os
import re
import sys

sys.dont_write_bytecode = True  # no __pycache__ in the repository: the collector refuses an untracked file
HERE = os.path.dirname(os.path.realpath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import p16common as c  # noqa: E402

VERSION = "answer-audit-v4"
RULES_VERSION = "answer-audit-v3"  # the audit rules; unchanged by v4
ID_RE = re.compile(r"orcid:[0-9]{4}-[0-9]{4}-[0-9]{4}-[0-9]{3}[0-9X]|"
                   r"sc-researcher:[a-z0-9]+(?:-[a-z0-9]+)*-v[1-9][0-9]*:[0-9a-f]{64}")
NUMBER_RE = re.compile(r"(?<![\w.])(\d{1,3}(?:,\d{3})+(?:\.\d+)?(?![\w]|\.\d)|\d+(?:\.\d+)?(?![\w]|\.\d))")
RANK_RE = re.compile(r"(?:\b(?:rank|ranks|ranked|top)\s+|#)(\d{1,3})\b", re.I)
CONTROLS = ("q14", "q31", "q32")
# Abstention reasons (pre-registered from the source vocabulary, never fitted to the answers).
# ABSTENTION_REASONS: the abstention-reason-v1 codes of rag AbstentionReason.values
# (modules/rag/src/main/scala/scholarchain/rag/workflow/Abstention.scala:28-61). Every abstaining run carries exactly one
# of them as a stage issue (Abstention.issue), so the primary reason of an abstention is the first issue whose code is
# one of these; only when none is present does the first issue's code decide.
ABSTENTION_REASONS = {
    "IDENTITY_UNRESOLVED": "identity",
    "PLAN_REFUSED": "unsupported plan or window",
    "UNPARSED_RESEARCHER_NAME": "unsupported plan or window",
    "NO_EVIDENCE": "not found",
    "DEADLINE_EXCEEDED": "synthesis failure",
    "CONTEXT_BUDGET_EXCEEDED": "synthesis failure",
    "OUTPUT_TRUNCATED": "synthesis failure",
    "OUTPUT_BUDGET_EXCEEDED": "synthesis failure",
    "OUTPUT_INVALID": "synthesis failure",
    "MODEL_TRANSIENT": "synthesis failure",
    "MODEL_PERMANENT": "synthesis failure",
    "MODEL_ABSTAINED": "model abstained",
    "NO_VERIFIED_CLAIM": "claim verification",
    "VERIFICATION_FAILED": "claim verification",
}
# STAGE_ISSUES: other stage-issue codes that can sit next to the abstention issue (context, never the primary reason
# while an abstention-reason code is present). OUTPUT_VIOLATIONS is one rejected synthesis attempt
# (ModelPort.scala:272 OutputViolations.Issue); NO_RANKING is a missing stored ranking (GraphStages.scala:311);
# NO_METRIC_RECORD and EDGE_MISSING are graph issues (GraphStages.scala:342, 519); the six SEMANTIC_* codes of the rag
# source are semantic retrieval issues (Evidence.scala:104 and 123, CollaborationWorkflow.scala:420), and the
# REASON_PREFIXES rule ^SEMANTIC_ maps any other SEMANTIC_ code to the same group (v3 = repair 04);
# the store-error codes are storage StorageError codes (modules/storage/.../common/StorageError.scala) passed through
# GraphAccess.issue (GraphStages.scala:34-35).
STAGE_ISSUES = {
    "OUTPUT_VIOLATIONS": "synthesis failure",
    "NO_RANKING": "not found",
    "NO_METRIC_RECORD": "not found",
    "EDGE_MISSING": "not found",
    "NOT_FOUND": "not found",
    "SEMANTIC_UNAVAILABLE": "semantic retrieval",
    "SEMANTIC_TEXT_UNRESOLVED": "semantic retrieval",
    "SEMANTIC_METADATA_MALFORMED": "semantic retrieval",
    "SEMANTIC_HIT_EXCLUDED": "semantic retrieval",
    "SEMANTIC_CONTEXT_TRUNCATED": "semantic retrieval",
    "SEMANTIC_DISABLED": "semantic retrieval",
    "INVALID_REQUEST": "store error",
    "ACCESS_DENIED": "store error",
    "LIMIT_EXCEEDED": "store error",
    "TIMEOUT": "store error",
    "THROTTLED": "store error",
    "TRANSIENT": "store error",
    "CORRUPT": "store error",
    "CONDITION_FAILED": "store error",
    "CONFLICT": "store error",
}
# Prefix fallback for codes outside both tables (an older vocabulary); anything else is "other", and summary.md lists
# every code that fell to "other" with its questions.
REASON_PREFIXES = (
    ("identity", re.compile(r"^IDENTITY_")),
    ("semantic retrieval", re.compile(r"^SEMANTIC_")),
    ("synthesis failure", re.compile(r"^(OUTPUT_|SYNTHESIS_|MODEL_)")),
    ("not found", re.compile(r"^(NO_|NOT_FOUND)")),
    ("unsupported plan or window", re.compile(r"(^UNSUPPORTED_|WINDOW|^UNPARSED_|^PLAN_)")),
)


def jsonl(path):
    with open(path, encoding="utf-8") as f:
        return [json.loads(x) for x in f if x.strip()]


def gz_jsonl(path):
    with gzip.open(path, "rt", encoding="utf-8") as f:
        return [json.loads(x) for x in f if x.strip()]


def body(rec):
    b = rec.get("body")
    ok = rec.get("httpStatus") == 200 and rec.get("bodyKind") == "json" and isinstance(b, dict)
    return b if ok else None


def numbers(text):
    return [t.replace(",", "") for t in NUMBER_RE.findall(text or "")]


def number_matches(token, values):
    d = len(token.split(".")[1]) if "." in token else 0
    t = float(token)
    for v in values:
        if isinstance(v, bool) or not isinstance(v, (int, float)):
            continue
        if float(v) == t or (d > 0 and abs(round(float(v), d) - t) < 10 ** -(d + 3)):
            return True
    return False


def reason_group(code):
    code = code or ""
    if code in ABSTENTION_REASONS:
        return ABSTENTION_REASONS[code]
    if code in STAGE_ISSUES:
        return STAGE_ISSUES[code]
    for g, rx in REASON_PREFIXES:
        if rx.search(code):
            return g
    return "other"


def primary_reason(codes):
    """(code, group, rule) of an abstention: the first abstention-reason-v1 code, else the first issue code."""
    for cd in codes:
        if cd in ABSTENTION_REASONS:
            return cd, ABSTENTION_REASONS[cd], "abstention-reason code"
    if codes:
        return codes[0], reason_group(codes[0]), "first issue (no abstention-reason code)"
    return None, "no issue recorded", "no issue"


def audit_claim(claim, evidence_by_id, metric_rows, researchers):
    text = claim.get("text") or ""
    ids = sorted(set(ID_RE.findall(text)))
    unknown = [i for i in ids if i not in researchers]
    bare = ID_RE.sub(" ", text)  # the digits inside a researcher ID are not numbers
    toks = numbers(bare)
    ranks = {m for m in RANK_RE.findall(bare) if 1 <= int(m) <= 100}
    cited = [evidence_by_id.get(e) for e in claim.get("evidenceIds") or []]
    metric_values, years, cites_metric = [], set(), False
    for ev in cited:
        if not ev:
            continue
        w = ev.get("window") or {}
        years |= {w.get("startYear"), w.get("endYear")}
        if ev.get("evidenceType") == "METRIC_RECORD":
            cites_metric = True
            try:
                fact = json.loads(ev.get("content") or "")
            except ValueError:
                continue
            fw = fact.get("window") or {}
            row = metric_rows.get((fact.get("researcherId"), fw.get("startYear"), fw.get("endYear")))
            if row:
                metric_values.extend(v for k, v in row.items() if k not in ("r",))
    unmatched, rank_only, metric_matched = [], [], []
    for t in toks:
        if t in ranks and "." not in t:
            rank_only.append(t)
        elif "." not in t and int(t) in years:
            continue
        elif number_matches(t, metric_values):
            metric_matched.append(t)
        else:
            unmatched.append(t)
    if claim.get("verificationStatus") != "VERIFIED":
        verdict = "NOT_AUDITED"
    elif unknown or (cites_metric and unmatched):
        verdict = "DISAGREES"
    elif toks and not cites_metric and unmatched:
        verdict = "NOT_AUDITABLE"
    elif not ids and not metric_matched:
        # Nothing was compared: no researcher ID was checked and no number was matched against a metric value (only
        # years or rank tokens, or no number at all). A vacuous agreement would inflate the audit denominators.
        verdict = "NOT_AUDITABLE"
    else:
        verdict = "AGREES"
    return {"ids": ids, "unknownIds": unknown, "numbers": toks, "unmatched": unmatched, "rankTokens": rank_only,
            "metricMatched": metric_matched, "citesMetric": cites_metric, "verdict": verdict}


def prop_row(label, k, n, note):
    p = c.proportion_cells(k, n)
    return [label, k, n, p["value"], p["wilsonLow"], p["wilsonHigh"], p["cpLow"], p["cpHigh"], p["descriptive"], note]


PROP_HEADER = ["measure", "k", "n", "value", "wilson_low", "wilson_high", "cp_low", "cp_high", "descriptive", "note"]
# claim_support.csv: the proportion columns plus the bootstrap interval of the one mean row, each under its own name.
SUPPORT_HEADER = ["measure", "k", "n", "value", "wilson_low", "wilson_high", "cp_low", "cp_high", "bootstrap_low",
                  "bootstrap_high", "descriptive", "note"]
BOOTSTRAP_NOTE = "bootstrap over answers (n >= 10 and not all equal), else no interval"


def with_bootstrap(row, low=None, high=None):
    """A PROP_HEADER row widened to SUPPORT_HEADER, with the bootstrap interval (empty for a proportion row)."""
    return row[:8] + [low, high] + row[8:]


SUMMARY_HEADER = ["measure", "k", "n", "value", "wilson low", "wilson high", "cp low", "cp high", "bootstrap low",
                  "bootstrap high", "note"]


def summary_row(row):
    """A SUPPORT_HEADER row as a summary.md table row (SUMMARY_HEADER): every interval under its own method's name."""
    d = dict(zip(SUPPORT_HEADER, row))
    return [d["measure"], d["k"], d["n"], d["value"], d["wilson_low"], d["wilson_high"], d["cp_low"], d["cp_high"],
            d["bootstrap_low"], d["bootstrap_high"], d["note"]]


def mean_support_row(per_answer):
    """The "mean claim support per answer" row of claim_support.csv: the seeded percentile bootstrap interval goes in
    bootstrap_low and bootstrap_high; the Wilson and Clopper-Pearson columns stay empty (it is not a proportion)."""
    b = c.bootstrap_mean(per_answer)
    return ["mean claim support per answer", None, len(per_answer),
            (sum(per_answer) / len(per_answer)) if per_answer else None, None, None, None, None,
            b[0] if b else None, b[1] if b else None, len(per_answer) < 10, BOOTSTRAP_NOTE]


def derive(raw_dir, out_dir=None):
    rec, files = c.load_run(raw_dir)
    if rec.get("kind") != "offline-answer-audit":
        raise c.P16Error(f"run kind {rec.get('kind')} is not offline-answer-audit")
    repo, _exp, run_id = c.locate_raw(raw_dir)
    out_dir = out_dir or c.default_out(repo, run_id)
    c.check_out_dir(out_dir)
    inp = c.run_inputs(rec, repo)
    responses = {r["questionId"]: r for r in jsonl(inp["e0-responses"])}
    explains = {r["questionId"]: r for r in jsonl(inp["e0-explain"])}
    evidence = [body(r) for r in jsonl(inp["e0-evidence"])]
    evidence_by_id = {b["evidenceId"]: b for b in evidence if b}
    labels = c.load_json(inp["e0-labels"])
    lab = {q["questionId"]: q for q in labels["questions"]}
    researchers_list = [r["id"] for r in gz_jsonl(inp["extract-researchers"])]
    researchers = set(researchers_list)
    metric_rows = {}
    for m in gz_jsonl(inp["extract-researcher-metrics"]):
        metric_rows[(researchers_list[m["r"]], m["windowStartYear"], m["windowEndYear"])] = m
    authored = collections.defaultdict(set)
    for e in gz_jsonl(inp["extract-graph-edges"]):
        if e.get("t") == "AUTHORED" and "r" in e:
            authored[e["to"]].add(researchers_list[e["r"]])
    work_years = {}
    for k in sorted(inp):
        if k.startswith("export-graph-nodes-"):
            for n in gz_jsonl(inp[k]):
                if n.get("nodeType") == "Work":
                    y = (n.get("properties") or {}).get("year")
                    work_years[n["nodeId"]] = int(y) if y and str(y).isdigit() else None

    out = c.Outputs()
    claim_rows, per_answer, status = [], [], collections.Counter()
    verdicts = collections.Counter()
    by_cat = collections.defaultdict(lambda: [0, 0])
    for qid in sorted(responses):
        b = body(responses[qid])
        ans = (b or {}).get("answer") or {}
        claims = ans.get("claims") or []
        if claims:
            ver = sum(1 for x in claims if x.get("verificationStatus") == "VERIFIED")
            per_answer.append(ver / len(claims))
        cat = (lab.get(qid) or {}).get("category")
        for cl in claims:
            a = audit_claim(cl, evidence_by_id, metric_rows, researchers)
            status[cl.get("verificationStatus")] += 1
            verdicts[a["verdict"]] += 1
            by_cat[cat][1] += 1
            by_cat[cat][0] += cl.get("verificationStatus") == "VERIFIED"
            claim_rows.append([qid, cat, cl.get("claimId"), cl.get("verificationStatus"), a["verdict"],
                               ";".join(a["numbers"]), ";".join(a["unmatched"]), ";".join(a["rankTokens"]),
                               ";".join(a["ids"]), ";".join(a["unknownIds"]), a["citesMetric"], cl.get("text")])
    out.csv("claims.csv", ["questionId", "category", "claimId", "systemStatus", "auditVerdict", "numbers",
                           "unmatchedNumbers", "rankTokensNotAudited", "researcherIds", "unknownIds", "citesMetricRecord",
                           "text"], claim_rows)
    n_claims = sum(status.values())
    audited = verdicts["AGREES"] + verdicts["DISAGREES"]
    cs = [prop_row("claim support (VERIFIED / claims), system verifier", status["VERIFIED"], n_claims,
                   "claims within an answer are not independent"),
          prop_row("PARTIALLY_SUPPORTED / claims", status["PARTIALLY_SUPPORTED"], n_claims, "reported separately"),
          prop_row("contradiction rate, system (CONTRADICTED / claims)", status["CONTRADICTED"], n_claims,
                   "the verifier's self-report"),
          prop_row("contradiction rate, independent audit (DISAGREES / audited)", verdicts["DISAGREES"], audited,
                   RULES_VERSION + "; claims within an answer are not independent"),
          prop_row("audit agreement (AGREES / audited)", verdicts["AGREES"], audited, RULES_VERSION)]
    for cat in sorted(by_cat, key=str):
        cs.append(prop_row(f"claim support, category {cat}", by_cat[cat][0], by_cat[cat][1], "per category"))
    cs = [with_bootstrap(r) for r in cs] + [mean_support_row(per_answer)]
    out.csv("claim_support.csv", SUPPORT_HEADER, cs)

    qs = sorted(q for q in lab if not lab[q].get("probe"))
    cells = collections.Counter()
    mrows = []
    for q in qs:
        exp_ab = bool((lab[q].get("intended") or {}).get("abstain"))
        b = body(responses.get(q, {}))
        act = ((b or {}).get("answer") or {}).get("abstained")
        cells[(exp_ab, act)] += 1
        mrows.append([q, lab[q].get("category"), exp_ab, act, q in CONTROLS])
    out.csv("abstention_matrix.csv", ["questionId", "category", "expectedAbstain", "actualAbstain", "control"], mrows)
    tp, fp, fn = cells[(True, True)], cells[(False, True)], cells[(True, False)]
    ab_rows = [prop_row("abstention precision (expected and abstained / abstained)", tp, tp + fp, "non-probe questions"),
               prop_row("abstention recall (expected and abstained / expected)", tp, tp + fn, "non-probe questions"),
               prop_row("abstention correct (expected == actual)", cells[(True, True)] + cells[(False, False)],
                        sum(v for (e, a), v in cells.items() if a is not None), "non-probe questions")]
    reasons, other_codes = [], collections.defaultdict(set)
    for q in sorted(responses):
        b = body(responses[q])
        if not ((b or {}).get("answer") or {}).get("abstained"):
            continue
        eb = body(explains.get(q, {})) or {}
        codes = [i.get("code") if isinstance(i, dict) else str(i) for i in eb.get("issues") or []]
        codes = [c_ for c_ in codes if c_]
        pcode, pgroup, prule = primary_reason(codes)
        for c_ in codes:
            if reason_group(c_) == "other":
                other_codes[c_].add(q)
        reasons.append([q, (lab.get(q) or {}).get("category"), pgroup, pcode, prule, ";".join(codes),
                        ";".join(reason_group(c_) for c_ in codes), q in CONTROLS, bool((lab.get(q) or {}).get("probe"))])
    out.csv("abstention_reasons.csv", ["questionId", "category", "primaryReasonGroup", "primaryCode", "primaryRule",
                                       "issueCodes", "groups", "control", "probe"], reasons)
    groups = collections.Counter(r[2] for r in reasons)

    path_rows, path_k, path_n, paths_validated = [], 0, 0, 0
    gp_read = collections.Counter(r.get("questionId") for r in jsonl(inp["e0-evidence"])
                                  if (body(r) or {}).get("evidenceType") == "GRAPH_PATH")
    with open(inp["e0-derived-questions"], encoding="utf-8", newline="") as f:
        qrows = list(csv.DictReader(f))
    for r in sorted(qrows, key=lambda x: x["questionId"]):
        v = (r.get("pathCorrect") or "").strip().lower()
        if v not in ("true", "false"):
            continue
        q = r["questionId"]
        ok, read = v == "true", gp_read.get(q, 0)
        abst = ((body(responses.get(q, {})) or {}).get("answer") or {}).get("abstained")
        path_n += 1
        path_k += ok
        validated = read if ok else 0
        paths_validated += validated
        reading = ("True only because no GRAPH_PATH item was served (no-path label); no path was checked" if ok and not read
                   else "False because no GRAPH_PATH item was served for a labelled path" if not read
                   else "scored on the served GRAPH_PATH facts")
        path_rows.append([q, (lab.get(q) or {}).get("category"), ok, abst, read, validated, reading])
    out.csv("path_correct.csv", ["questionId", "category", "pathCorrectV13", "abstained", "graphPathItemsRead",
                                 "pathFactsValidated", "reading"], path_rows)

    pub, fid, idx_rows = [], [], []
    for evb in evidence_by_id.values():
        if evb.get("evidenceType") == "PUBLICATION":
            w = evb.get("workId")
            listed = evb.get("researcherIds") or []
            missing = [r for r in listed if r not in authored.get(w, set())]
            pub.append([evb["evidenceId"], w, w in work_years, work_years.get(w), len(listed), len(missing),
                        w in work_years and work_years.get(w) is not None and not missing])
        elif evb.get("evidenceType") == "METRIC_RECORD":
            try:
                fact = json.loads(evb.get("content") or "")
            except ValueError:
                fid.append([evb["evidenceId"], None, None, False, "content is not JSON"])
                continue
            fw = fact.get("window") or {}
            row = metric_rows.get((fact.get("researcherId"), fw.get("startYear"), fw.get("endYear")))
            if row is None:
                fid.append([evb["evidenceId"], fact.get("researcherId"), None, False, "no extract row"])
                continue
            diffs = sorted(k for k, v in row.items() if k not in ("r", "maximumTeamWorkIds") and k in fact
                           and fact[k] != v)
            fid.append([evb["evidenceId"], fact.get("researcherId"), f"{fw.get('startYear')}-{fw.get('endYear')}",
                        not diffs, ";".join(diffs)])
    pub.sort()
    fid.sort(key=lambda r: r[0])
    out.csv("publication_validity.csv", ["evidenceId", "workId", "workExists", "workYear", "listedResearchers",
                                         "withoutAuthoredEdge", "valid"], pub)
    out.csv("served_metric_fidelity.csv", ["evidenceId", "researcherId", "window", "equal", "differingFields"], fid)
    ids_all = set()
    for q in sorted(responses):
        a = ((body(responses[q]) or {}).get("answer") or {})
        text = (a.get("summary") or "") + " " + " ".join(x.get("text") or "" for x in a.get("claims") or [])
        for i in sorted(set(ID_RE.findall(text))):
            idx_rows.append([q, i, i in researchers])
            ids_all.add(i)
    out.csv("identifier_existence.csv", ["questionId", "researcherId", "existsInExport"], idx_rows)
    ab_rows += [prop_row("publication validity", sum(1 for r in pub if r[6]), len(pub), "PUBLICATION items read"),
                prop_row("served METRIC_RECORD equals the extract row", sum(1 for r in fid if r[3]), len(fid),
                         "every extract field compared"),
                prop_row("answer researcher IDs that exist in the export", sum(1 for r in idx_rows if r[2]),
                         len(idx_rows), "ID mentions, per answer"),
                prop_row("pathCorrect (v13), an abstention-driven score, not path validity", path_k, path_n,
                         f"path facts validated: {paths_validated}; a no-path label scores True when no GRAPH_PATH "
                         "item was served (PLAN.md 5.1)")]
    out.csv("abstention_and_validity.csv", PROP_HEADER, ab_rows)
    other_lines = "".join(f"- {cd}: {', '.join(sorted(qs))}\n" for cd, qs in sorted(other_codes.items())) or "- none\n"
    md = [f"# Answer audit ({VERSION}), run {run_id}\n",
          "Measured values only. The independent audit covers numbers and identifiers, not prose. Coauthor-edge and "
          f"graph-path validity on real data have n = 0 in e0 r1 (no such item was served). pathCorrect (v13) is "
          f"{path_k} of {path_n}, an abstention-driven score: it validated {paths_validated} path facts.\n",
          c.md_table(SUMMARY_HEADER, [summary_row(r) for r in cs + [with_bootstrap(x) for x in ab_rows]]),
          f"\nAudit verdicts: {dict(sorted(verdicts.items()))}. System statuses: {dict(sorted(status.items(), key=str))}.\n",
          f"\nPrimary abstention reasons (abstention-reason-v1 code first): {dict(sorted(groups.items()))}.\n",
          "\nIssue codes grouped as \"other\" (no pre-registered mapping), with their questions:\n", other_lines]
    out.text("summary.md", "\n".join(md))
    rec_sha = c.sha256_file(os.path.join(os.path.realpath(raw_dir), "run-record.json"))
    used = [{"path": i["path"], "sha256": i["sha256"]} for i in rec["inputs"]]
    out.json("derived-manifest.json", c.derived_manifest(out, [__file__, os.path.join(HERE, "p16common.py")], VERSION,
                                                         raw_dir, rec_sha, used, {"controls": list(CONTROLS)}))
    return out.write(out_dir)


def main(argv=None):
    ap = argparse.ArgumentParser(description="Independent claim audit of the e0 r1 answers.")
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
