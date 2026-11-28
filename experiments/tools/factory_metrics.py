#!/usr/bin/env python3
"""Phase 16 group 6 (agentic software factory): deterministic parse of the committed phase evidence. Owner:
experiment-engineer. Standard library only. Version factory-metrics-v5 (PLAN.md section 7; v2 = repair 03: approval
files classified by key line, manual-reading list; v3 = repair 04: hook-block and failing-sbt-check lines are CANDIDATES
for a human to read, never counted as disclosures, with pre-registered negation exclusions, a word-bounded guard/hook
context, double-quoted spans skipped, and the hook named per line; v4 = repair 06: the phase-cadence rule matches only
the project's phase-commit and human-gate subject forms, so "phase 5: ..." is outside the cadence, and
first_pass_proxy.csv carries the Wilson interval beside Clopper-Pearson, a descriptive flag for n < 10 and a
reliability label covering phases 14-16; v5 = repair 07, wording only: CADENCE_RULE and summary.md no longer say that
every approval commit is outside the cadence, because an approval commit whose subject starts with "phase-NN" (for
example 8ecbb5d "phase-15: plan approval 2" and 6b77e8d "phase-15: pipeline approval p15-10k-01") matches the rule and
is in the cadence; the rule itself, CADENCE_RE, is unchanged).

Two modes:
  - collect (offline_run.py, kind offline-factory-evidence): reads, at the run's commit, every file under
    docs/agent-runs/ (human-owned; read only, never written), every reports/deployments/*/deployment.json and
    `git log --numstat`, and writes raw evidence-records.jsonl (one record per evidence file: path, sha256, phase, kind,
    parsed fields, parse warnings), deployments.jsonl and git-log.txt.
  - derive:  python3 -I experiments/tools/factory_metrics.py derive experiments/p16-factory-evidence/raw/<run_id>
    writes reports_by_agent.csv, blocked_on.csv, review_verdicts.csv, findings_by_severity.csv, repairs_per_phase.csv,
    first_pass_proxy.csv, hook_block_candidates.csv, disclosure_candidates.csv, manual_interventions.csv,
    manual_reading.csv, commits_outside_cadence.csv, deployments.csv, severity_check_sample.csv, summary.md,
    derived-manifest.json (default experiments/p16-evaluation/derived/<run_id>/).

Parse rules (pre-registered; every count carries its parse-warning count and a reliability label from PLAN.md 7.2):
  kind        from the file name (KIND_RULES): agent-report, review-report, test-report, repair, work-order, decision,
              plan-approval (also the misspelling "plan-aproval"), pipeline-approval, experiment-approval,
              cleanup-approval, gate-summary, human-gate, prompt, commit. A file whose name contains "approval" or
              "aproval" and matches no name rule is classified by its first approval key line (APPROVAL_KEY_RULES:
              plan_sha256 -> plan-approval; pipeline_run_approved: true -> pipeline-approval;
              experiment_run_approved: true -> experiment-approval; neptune_load_only_approved: true ->
              neptune-load-approval), else approval-unclassified with a parse warning. Everything else: other.
  STATUS      the last line matching ^\\W*STATUS\\W*:\\s*(COMPLETE|BLOCKED-ON|FAILED) (markdown emphasis tolerated)
  OWNER       the last ^\\W*OWNER\\W*:\\s*(\\S+) line; BLOCKED-ON OWNER likewise
  VERDICT     the last ^\\W*VERDICT\\W*:\\s*(APPROVE|REQUEST_CHANGES)
  severities  numbered findings "N. <severity> |" and severity headings "## Critical|Major|Minor|Nit ..." with the
              findings under them counted by numbered lines; a "(N critical/major/minor)" title count is recorded
              separately
  guard mentions  (every file) lines naming guard-dangerous or guard-ownership together with "refus" or "block" (also
              reported apart: those naming guard-ownership). This
              is a count of MENTIONS, not events: it includes design discussion and review findings about the guards,
              and one line can describe several events. It is neither a lower nor an upper bound on block events.
  candidate lines  (agent, review and test reports only, the reports written by the agent of the run; v3)
              hook-block candidate: a line that (a) contains the word guard or hook, word-bounded (GUARD_CONTEXT_RE;
              "guarded" does not match), (b) matches at least one EVENT_RES phrase after double-quoted spans are
              removed (a past-tense refusal or block: was/were refused|blocked|denied|rejected, the guard|hook
              refused|blocked, refused by the guard|hook, <number> ... refusals|blocks, I|we hit|triggered a ...),
              (c) matches no DESIGN_RES phrase (a numbered or lettered review finding, a guard-dangerous.sh:<line>
              citation, over-block, fail-open, regression or test case, test-hooks, a conditional such as would/can be
              refused or will block, a present-tense is/are refused by) and (d) matches no NEGATION_RES phrase (no
              guard|hook ... blocked, no <thing> was refused, refused|blocked none|nothing|no|0, none of ... were
              refused, not|never refused, did not block, 0|zero|no ... refusals, refusals: none, without any refusal).
              The hooks the line names (guard-ownership, guard-dangerous, the Stop hook) are recorded with it.
              failing-sbt-check candidate: a line naming sbt check (backticks ignored) with a failure phrase outside
              double quotes (fail, failed, fails, failing, failure(s), exit <non-zero>, did not pass) and no failure negation
              (Failed 0, 0 failed, no failures, without failures, not|never ... fail) or conditional (can|would fail).
              These are CANDIDATES, not disclosures: a phrase list over 16 phases of free text cannot be shown to have
              no false positives, so no count derived from it is called a lower or an upper bound (repair 04). Block
              EVENTS cannot be counted from text at all (one line can report several events, several lines one event,
              and lines worded without a guard or hook name, or with a negation, are missed). What is reported is the
              number of candidate lines per phase and class, the lines excluded by the design and negation lists, the
              guard mention lines, and the list of every candidate line (disclosure_candidates.csv) for the human to
              read; only the human's reading can confirm a disclosure. Hooks keep no log and decision-01 D5 rules out
              a transcript scan.
  manual reading  every evidence file with a parse warning (no STATUS, OWNER or VERDICT line; an approval file
              classified by key line or not at all) is listed in manual_reading.csv and in summary.md (PLAN.md 7.2).
First-pass acceptance is reported only as a report-level proxy (the share of an agent's reports with STATUS
COMPLETE), because work items are not uniquely identified before phase 14.
"""

from __future__ import annotations

import argparse
import collections
import json
import os
import random
import re
import subprocess
import sys

sys.dont_write_bytecode = True  # no __pycache__ in the repository: the collector refuses an untracked file
HERE = os.path.dirname(os.path.realpath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import p16common as c  # noqa: E402

VERSION = "factory-metrics-v5"
KIND_RULES = (
    ("agent-report", re.compile(r"^agent-report")), ("review-report", re.compile(r"^review-report")),
    ("test-report", re.compile(r"^test-report")), ("repair", re.compile(r"^repair-")),
    ("work-order", re.compile(r"^work-order")), ("decision", re.compile(r"^decision")),
    ("plan-approval", re.compile(r"^plan-ap?proval")), ("pipeline-approval", re.compile(r"^pipeline-approval")),
    ("experiment-approval", re.compile(r"^experiment-approval")), ("cleanup-approval", re.compile(r"cleanup.*approval")),
    ("gate-summary", re.compile(r"^gate-summary")), ("human-gate", re.compile(r"^human-gate")),
    ("prompt", re.compile(r"^prompt")), ("commit", re.compile(r"^commit")),
)
STATUS_RE = re.compile(r"^\W*STATUS\W*:\s*\**\s*(COMPLETE|BLOCKED-ON|FAILED)\b", re.M)
OWNER_RE = re.compile(r"^\W*OWNER\W*:\s*\**\s*`?([a-z][a-z-]+)", re.M)
BLOCKED_OWNER_RE = re.compile(r"^\W*BLOCKED-ON OWNER\W*:\s*\**\s*(.+)$", re.M)
VERDICT_RE = re.compile(r"^\W*VERDICT\W*:\s*\**\s*(APPROVE|REQUEST_CHANGES)\b", re.M)
NUMBERED_SEV_RE = re.compile(r"^\s*\d+\.\s*\**\s*(critical|major|minor|nit)\b", re.M | re.I)
HEADING_RE = re.compile(r"^#{2,4}\s*(critical|major|minor|nit)s?\b", re.I)
TITLE_COUNT_RE = re.compile(r"\b(\d+)\s+(critical|major|minor|nit)s?\b", re.I)
GUARD_RE = re.compile(r"guard-(dangerous|ownership)", re.I)
BLOCK_WORD_RE = re.compile(r"refus|block", re.I)
APPROVAL_NAME_RE = re.compile(r"ap?proval", re.I)
APPROVAL_KEY_RULES = (
    ("plan-approval", re.compile(r"^plan_sha256:\s*\S", re.M)),
    ("pipeline-approval", re.compile(r"^pipeline_run_approved:\s*true\b", re.M)),
    ("experiment-approval", re.compile(r"^experiment_run_approved:\s*true\b", re.M)),
    ("neptune-load-approval", re.compile(r"^neptune_load_only_approved:\s*true\b", re.M)),
)
DISCLOSURE_KINDS = ("agent-report", "review-report", "test-report")
# ---- Candidate lines (factory-metrics-v3, pre-registered in repair 04 before any run; PLAN.md section 15) ----------
# A line is a CANDIDATE for a human to read, never a counted disclosure: the phrase lists below cannot be shown to have
# no false positives on 16 phases of free text, so no count derived from them is called a bound.
_NUM = r"(?:[1-9]\d*|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)"  # never 0 or "zero"
_RB = r"(?:refused|blocked|denied|rejected)"
# (a) context: the word guard or hook, word-bounded ("guarded", "guardrail", "hookup" do not match)
GUARD_CONTEXT_RE = re.compile(r"\b(?:guard|hook)s?\b", re.I)
# Double-quoted spans (straight or curly) are removed before the event phrases are matched, so a quoted phrase list
# or a quoted sentence ("Three Bash calls were refused") is not an event. Backtick spans are kept: they hold commands.
QUOTED_RE = re.compile("\"[^\"\\n]*\"|\u201c[^\u201d\\n]*\u201d")
# (b) event: a past-tense refusal or block, matched outside double quotes
EVENT_RES = (
    re.compile(r"\b(?:was|were|got|been|being)\s+" + _RB + r"\b", re.I),
    re.compile(r"\b(?:guard|hook)(?:-dangerous|-ownership)?(?:\.sh)?\s+" + _RB + r"\b", re.I),
    re.compile(r"\brefused\s+by\s+(?:the\s+)?(?:\S+\s+)?(?:guard|hook)s?\b", re.I),
    re.compile(r"\b" + _NUM + r"\s+(?:\S+\s+){0,2}refusals\b", re.I),
    re.compile(r"\b" + _NUM + r"\s+(?:guard|hook)\S*\s+blocks\b", re.I),
    re.compile(r"\b(?:I|we)\s+(?:hit|triggered|received|got)\s+(?:\S+\s+){0,3}(?:refusal|block|denial)s?\b", re.I),
)
# (c) design discussion (whole line): a numbered or lettered review finding, a guard source citation, over-block,
# fail-open, regression or test case, test-hooks, a conditional ("would/can ... be refused", "will block"), or a
# present-tense passive "is/are refused by" (a description of behaviour, not an event)
DESIGN_RES = (
    re.compile(r"^\W*(?:[A-Z]?\d+|[A-Z])\.\s*\**\s*(?:critical|major|minor|nit)\b", re.I),
    re.compile(r"guard-(?:dangerous|ownership)\.sh:\d", re.I),
    re.compile(r"over-?block|fail[- ]open|regression case|test case|test-hooks", re.I),
    re.compile(r"\b(?:would|should|must|will|can|could|may|might)\s+(?:(?:still|also|now|then|not|never)\s+)?"
               r"(?:be\s+|get\s+)?(?:refused|blocked|denied|rejected|refuse|block|deny|reject)\b", re.I),
    re.compile(r"\b(?:is|are)\s+(?:(?:now|still|also|always|then|correctly)\s+)?" + _RB + r"\s+by\b", re.I),
)
# (d) negation (whole line): "No guard blocked any command", "No command was refused", "the guard refused none of
# them", "None of my commands were refused", "was not refused", "did not block", "0 refusals", "refusals: none",
# "without any refusal". A line with a negation is excluded even if it also discloses an event (a known recall loss;
# the excluded lines are counted per phase).
NEGATION_RES = (
    re.compile(r"\bno\s+(?:[\w-]+\s+){0,2}(?:guard|hook)s?\b[\w\s-]{0,40}?\b"
               r"(?:refused|blocked|denied|rejected|refusals?|blocks?|denials?|fired|triggered)\b", re.I),
    re.compile(r"\bno\s+(?:[\w`'-]+\s+){0,3}(?:was|were|got|been)\s+" + _RB + r"\b", re.I),
    re.compile(r"\b" + _RB + r"\s+(?:none|nothing|no|zero|0)\b", re.I),
    re.compile(r"\b(?:none|nothing|neither)\s+(?:of\s+(?:[\w`'-]+\s+){0,3})?(?:was|were|got|been)\s+" + _RB + r"\b",
               re.I),
    re.compile(r"(?:\bnot|\bnever|n't)\s+(?:been\s+|get\s+|got\s+|be\s+)?" + _RB + r"\b", re.I),
    re.compile(r"(?:\bdid\s+not|\bdidn't|\bdoes\s+not|\bdoesn't|\bnever)\s+(?:\w+\s+)?"
               r"(?:refuse|block|deny|reject|fire|trigger)\b", re.I),
    re.compile(r"\b(?:0|zero|no)\s+(?:[\w-]+\s+){0,2}(?:refusals?|blocks?|denials?)\b", re.I),
    re.compile(r"\b(?:refusals|blocks|denials|refused|blocked)\s*:\s*(?:none|0|zero|no)\b", re.I),
    re.compile(r"\bwithout\s+(?:a\s+|any\s+)?(?:[\w-]+\s+)?(?:refusals?|blocks?|denials?)\b", re.I),
)
# Which hook a candidate line names (repair 04, finding B); a line can name several, or none specifically.
HOOK_NAME_RES = (
    ("guard-ownership", re.compile(r"guard-ownership|\bownership\s+(?:guard|hook)s?\b", re.I)),
    ("guard-dangerous", re.compile(r"guard-dangerous|\bdangerous[- ]command\s+guard", re.I)),
    ("stop-hook", re.compile(r"verify-tests-ran|\b(?:Subagent)?Stop\s+hook", re.I)),
)
# Failing `sbt check` candidates (repair 04, finding B): a line naming sbt check (backticks ignored) with a failure
# phrase outside double quotes, no failure negation ("Failed 0", "no failures", "did not fail") and no conditional
# ("can fail", "would fail").
SBT_CHECK_RE = re.compile(r"\bsbt\s+(?:-{1,2}[\w-]+\s+)*(?:clean\s+)?check\b", re.I)
SBT_FAIL_RES = (
    re.compile(r"\b(?:fail|failed|fails|failing|failures?)\b", re.I),
    re.compile(r"\bexit(?:ed)?\s+(?:with\s+)?(?:code\s+|status\s+)?[1-9]\d*\b", re.I),
    re.compile(r"\b(?:did\s+not|didn't)\s+pass\b|\bnot\s+passing\b", re.I),
)
SBT_NEGATION_RES = (
    re.compile(r"\bfail(?:ed|ures?)\s*[:=]?\s*0\b", re.I),
    re.compile(r"\b0\s+(?:failed|failures?)\b", re.I),
    re.compile(r"\b(?:no|zero)\s+(?:test\s+)?failures?\b", re.I),
    re.compile(r"\bwithout\s+(?:a\s+|any\s+)?(?:test\s+)?failures?\b", re.I),
    re.compile(r"(?:\bnot|\bnever|n't)\s+(?:\w+\s+)?fail", re.I),
)
SBT_DESIGN_RES = (
    re.compile(r"\b(?:would|should|must|will|can|could|may|might)\s+(?:(?:still|also|now|then|not|never)\s+)?"
               r"(?:fail|be\s+failing)\b", re.I),
)
CANDIDATE_READING = (
    "CANDIDATE LINES, NOT DISCLOSURES OR EVENTS: matched by the pre-registered phrase lists of " + VERSION
    + ", not confirmed. Neither a lower nor an upper bound on disclosures, block events, failing checks or agent runs "
    "that hit a block, until a human reads every line in disclosure_candidates.csv. One line can report several events "
    "and several lines one; lines worded without a guard or hook name, or with a negation, are missed; the hook-name "
    "columns can overlap; mention lines are mentions, not events; hooks keep no log; no transcript scan (decision-01 D5)")


def kind_of(name):
    for k, rx in KIND_RULES:
        if rx.search(name):
            return k
    return "other"


def classify(name, text):
    """(kind, rule): the file-name rule first; an approval-named file that no name rule matched is classified by its
    first approval key line (APPROVAL_KEY_RULES)."""
    k = kind_of(name)
    if k != "other" or not APPROVAL_NAME_RE.search(name):
        return k, "file name"
    hits = sorted((m.start(), kind) for kind, rx in APPROVAL_KEY_RULES for m in [rx.search(text)] if m)
    return (hits[0][1], "approval key line") if hits else ("approval-unclassified", "none")


def hook_line_class(line):
    """None (no guard/hook context or no event phrase outside double quotes), "excluded-design", "excluded-negation"
    or "candidate" (pre-registered phrase lists; see the module docstring)."""
    if not GUARD_CONTEXT_RE.search(line):
        return None
    if not any(rx.search(QUOTED_RE.sub(" ", line)) for rx in EVENT_RES):
        return None
    if any(rx.search(line) for rx in DESIGN_RES):
        return "excluded-design"
    if any(rx.search(line) for rx in NEGATION_RES):
        return "excluded-negation"
    return "candidate"


def sbt_line_class(line):
    """None, "excluded-design", "excluded-negation" or "candidate" for a failing `sbt check` line."""
    plain = line.replace("`", "")
    if not SBT_CHECK_RE.search(plain):
        return None
    if not any(rx.search(QUOTED_RE.sub(" ", plain)) for rx in SBT_FAIL_RES):
        return None
    if any(rx.search(plain) for rx in SBT_DESIGN_RES):
        return "excluded-design"
    if any(rx.search(plain) for rx in SBT_NEGATION_RES):
        return "excluded-negation"
    return "candidate"


def is_disclosure_candidate(line):
    """A hook-block candidate line for a human to read (not a confirmed disclosure)."""
    return hook_line_class(line) == "candidate"


def hooks_named(line):
    return [name for name, rx in HOOK_NAME_RES if rx.search(line)]


def last(rx, text):
    m = rx.findall(text)
    return m[-1].strip() if m else None


def severities(text):
    counts = collections.Counter(s.lower() for s in NUMBERED_SEV_RE.findall(text))
    heading = None
    for line in text.splitlines():
        h = HEADING_RE.match(line)
        if h:
            heading = h.group(1).lower()
            continue
        if line.startswith("#"):
            heading = None
        elif heading and re.match(r"^\s*(\d+\.|-)\s+\S", line) and not NUMBERED_SEV_RE.match(line):
            counts[heading] += 1
    return dict(counts)


def parse_file(rel, text):
    name = os.path.basename(rel)
    kind, rule = classify(name, text)
    m = re.search(r"phase-(\d{2})", rel)
    rec = {"path": rel, "phase": m.group(1) if m else None, "kind": kind, "kindRule": rule, "warnings": []}
    if rule == "approval key line":
        rec["warnings"].append(f"approval file name matches no name rule; classified {kind} by its key line")
    elif rule == "none":
        rec["warnings"].append("approval file name matches no name rule and no approval key line")
    if kind in ("agent-report", "test-report"):
        rec["status"] = last(STATUS_RE, text)
        rec["owner"] = last(OWNER_RE, text)
        bo = last(BLOCKED_OWNER_RE, text)
        rec["blockedOnOwner"] = None if bo is None or re.match(r"^(none|n/a|-)\b", bo, re.I) else bo
        if rec["status"] is None:
            rec["warnings"].append("no STATUS line")
        if rec["owner"] is None:
            rec["warnings"].append("no OWNER line")
    if kind == "review-report":
        rec["verdict"] = last(VERDICT_RE, text)
        rec["severities"] = severities(text)
        first = "\n".join(text.splitlines()[:5])
        rec["titleCounts"] = {s.lower(): int(n) for n, s in TITLE_COUNT_RE.findall(first)}
        if rec["verdict"] is None:
            rec["warnings"].append("no VERDICT line")
    lines = text.splitlines()
    mentions = [line for line in lines if GUARD_RE.search(line) and BLOCK_WORD_RE.search(line)]
    rec["guardMentionLines"] = len(mentions)
    rec["guardOwnershipMentionLines"] = sum(1 for line in mentions if re.search(r"guard-ownership", line, re.I))
    rec["candidates"], excluded = [], collections.Counter()
    if kind in DISCLOSURE_KINDS:
        for i, line in enumerate(lines, 1):
            classes = []
            for cls, verdict in (("hook-block", hook_line_class(line)), ("sbt-check-failure", sbt_line_class(line))):
                if verdict == "candidate":
                    classes.append(cls)
                elif verdict:
                    excluded[f"{cls} {verdict}"] += 1
            if classes:
                rec["candidates"].append({"line": i, "classes": classes, "hooksNamed": hooks_named(line),
                                          "text": line.strip()[:300]})
    rec["excludedLines"] = dict(sorted(excluded.items()))
    return rec


def collect_records(repo, evidence_root, deployments_dir):
    recs = []
    root = os.path.join(repo, *evidence_root.split("/"))
    for d, dirs, files in os.walk(root):
        dirs.sort()
        for f in sorted(files):
            full = os.path.join(d, f)
            rel = os.path.relpath(full, repo).replace(os.sep, "/")
            with open(full, "rb") as fh:
                data = fh.read()
            r = parse_file(rel, data.decode("utf-8", "replace"))
            r["sha256"] = c.sha256_bytes(data)
            recs.append(r)
    deps = []
    droot = os.path.join(repo, *deployments_dir.split("/"))
    for d in sorted(os.listdir(droot)) if os.path.isdir(droot) else []:
        p = os.path.join(droot, d, "deployment.json")
        if os.path.isfile(p):
            j = c.load_json(p)
            deps.append({"deploymentId": j.get("deploymentId"), "result": j.get("result"), "gitSha": j.get("gitSha"),
                         "path": os.path.relpath(p, repo).replace(os.sep, "/"), "sha256": c.sha256_file(p)})
    return recs, deps


def collect(ctx):
    p = ctx.params
    recs, deps = collect_records(ctx.repo, p["evidenceRoot"], p["deploymentsDir"])
    ctx.write_raw("evidence-records.jsonl", "".join(json.dumps(r, sort_keys=True) + "\n" for r in recs))
    ctx.write_raw("deployments.jsonl", "".join(json.dumps(r, sort_keys=True) + "\n" for r in deps))
    log = subprocess.run(["git", "-C", ctx.repo, "log", "--numstat", "--format=commit %H%x09%ct%x09%s", ctx.head],
                         capture_output=True, timeout=120)
    if log.returncode:
        raise c.P16Error("git log failed")
    ctx.write_raw("git-log.txt", log.stdout)


def parse_git_log(text):
    commits, cur = [], None
    for line in text.splitlines():
        if line.startswith("commit "):
            sha, ct, subj = (line[7:].split("\t", 2) + ["", ""])[:3]
            cur = {"sha": sha, "time": int(ct) if ct.isdigit() else None, "subject": subj, "files": []}
            commits.append(cur)
        elif cur is not None and line.strip():
            parts = line.split("\t")
            if len(parts) == 3:
                cur["files"].append(parts[2])
    return commits


# Phase cadence (factory-metrics-v4, repair 06). The project's phase commits start "phase-NN" (hyphen, two digits)
# followed by ":" or whitespace ("phase-15: ...", "phase-15 deploy-engineer: ...", "phase-00 Create ..."), and its
# gate commits are "human-gate: phase NN". Every other subject is outside the cadence for the human to classify,
# including "phase 5: ..." (space, no hyphen; v3 matched it), approval commits whose subject does not start with
# "phase-NN" (such as "experiment-approval-..."), and a subject with leading whitespace. An approval commit whose subject
# starts with "phase-NN" ("phase-15: plan approval 2") is in the cadence; v4's rule text wrongly said every approval
# commit was outside (wording fixed in v5, repair 07; CADENCE_RE unchanged).
CADENCE_RE = re.compile(r"^(?:phase-\d{2}(?=[:\s])|human-gate:\s*phase\s+\d{2}\b)", re.I)
CADENCE_RULE = ('a commit is in the phase cadence only if its subject starts with "phase-NN" (hyphen, two digits) '
                'followed by ":" or whitespace, or with "human-gate: phase NN"; every other subject (including '
                '"phase N: ...", approval commits whose subject does not start with "phase-NN", and a subject with '
                'leading whitespace) is listed in '
                "commits_outside_cadence.csv for the human to classify")
FIRST_PASS_LABEL = ("PROXY: report-level COMPLETE share, not item-level first-pass acceptance; reliability low for "
                    "phases 01-13 (items inferred from file order) to medium for phases 14-16 (explicit work-order "
                    "files); intervals: Wilson (n >= 10) and Clopper-Pearson, PLAN.md section 1")


def in_cadence(subject):
    return bool(CADENCE_RE.match(subject))


def derive(raw_dir, out_dir=None, seed=None):
    rec, files = c.load_run(raw_dir)
    if rec.get("kind") != "offline-factory-evidence":
        raise c.P16Error(f"run kind {rec.get('kind')} is not offline-factory-evidence")
    repo, _exp, run_id = c.locate_raw(raw_dir)
    out_dir = out_dir or c.default_out(repo, run_id)
    c.check_out_dir(out_dir)
    for need in ("evidence-records.jsonl", "deployments.jsonl", "git-log.txt"):
        if need not in files:
            raise c.P16Error(f"run {run_id} has no {need} (status {rec.get('status')})")
    seed = rec["manifest"]["content"]["parameters"]["seed"] if seed is None else seed
    with open(files["evidence-records.jsonl"]["abs"], encoding="utf-8") as f:
        ev = [json.loads(x) for x in f if x.strip()]
    with open(files["deployments.jsonl"]["abs"], encoding="utf-8") as f:
        deps = [json.loads(x) for x in f if x.strip()]
    with open(files["git-log.txt"]["abs"], encoding="utf-8", errors="replace") as f:
        commits = parse_git_log(f.read())
    out = c.Outputs()
    reports = [r for r in ev if r["kind"] == "agent-report"]
    manual = sorted(r["path"] for r in ev if r["warnings"])
    manual_reports = sorted(r["path"] for r in reports if r["warnings"])
    by_agent = collections.defaultdict(collections.Counter)
    for r in reports:
        by_agent[r.get("owner") or "(no OWNER line)"][r.get("status") or "(no STATUS line)"] += 1
    rel_note = (f"high; {len(manual_reports)} agent report(s) need manual reading (no STATUS or OWNER line), listed in "
                "manual_reading.csv")
    out.csv("reports_by_agent.csv", ["owner", "COMPLETE", "BLOCKED-ON", "FAILED", "no_status", "total", "reliability"],
            [[a, s["COMPLETE"], s["BLOCKED-ON"], s["FAILED"], s["(no STATUS line)"], sum(s.values()), rel_note]
             for a, s in sorted(by_agent.items())])
    out.csv("manual_reading.csv", ["path", "phase", "kind", "warnings"],
            [[r["path"], r["phase"], r["kind"], "; ".join(r["warnings"])] for r in sorted(ev, key=lambda x: x["path"])
             if r["warnings"]])
    fp = []
    for a, s in sorted(by_agent.items()):
        p = c.proportion_cells(s["COMPLETE"], sum(s.values()))
        fp.append([a, p["n"], p["k"], p["value"], p["wilsonLow"], p["wilsonHigh"], p["cpLow"], p["cpHigh"],
                   p["descriptive"], FIRST_PASS_LABEL])
    out.csv("first_pass_proxy.csv", ["owner", "reports", "complete", "complete_share", "wilson_low", "wilson_high",
                                     "cp_low", "cp_high", "descriptive", "label"], fp)
    phases = sorted({r["phase"] for r in ev if r["phase"]})
    bl = []
    for ph in phases:
        rs = [r for r in reports if r["phase"] == ph and r.get("status") == "BLOCKED-ON"]
        owners = collections.Counter(r.get("blockedOnOwner") or "(not named)" for r in rs)
        bl.append([ph, len(rs), json.dumps(dict(sorted(owners.items())), sort_keys=True),
                   "high as a count of reports; a lower bound on dependencies"])
    out.csv("blocked_on.csv", ["phase", "blocked_on_reports", "named_owners", "reliability"], bl)
    reviews = [r for r in ev if r["kind"] == "review-report"]
    rv, sev = [], []
    for ph in phases:
        rs = [r for r in reviews if r["phase"] == ph]
        v = collections.Counter(r.get("verdict") or "(no VERDICT line)" for r in rs)
        rv.append([ph, len(rs), v["APPROVE"], v["REQUEST_CHANGES"], v["(no VERDICT line)"], "high"])
        s = collections.Counter()
        for r in rs:
            s.update(r.get("severities") or {})
        sev.append([ph, len(rs), s["critical"], s["major"], s["minor"], s["nit"],
                    sum(1 for r in rs if not r.get("severities")), "medium (format varies by phase)"])
    out.csv("review_verdicts.csv", ["phase", "reviews", "APPROVE", "REQUEST_CHANGES", "no_verdict", "reliability"], rv)
    out.csv("findings_by_severity.csv", ["phase", "reviews", "critical", "major", "minor", "nit",
                                         "reviews_without_parsed_findings", "reliability"], sev)
    rp = []
    for ph in phases:
        rp.append([ph, sum(1 for r in ev if r["phase"] == ph and r["kind"] == "repair"),
                   sum(1 for r in reviews if r["phase"] == ph and r.get("verdict") == "REQUEST_CHANGES"),
                   sum(1 for r in ev if r["phase"] == ph and r["kind"] == "work-order"),
                   "medium; phase 15 routed most repairs as work orders, so repair files undercount there"])
    out.csv("repairs_per_phase.csv", ["phase", "repair_files", "request_changes_verdicts", "work_order_files",
                                      "reliability"], rp)
    hb = []
    for ph in phases:
        cands = [d for r in ev if r["phase"] == ph for d in r["candidates"]]
        hook = [d for d in cands if "hook-block" in d["classes"]]
        exc = collections.Counter()
        for r in ev:
            if r["phase"] == ph:
                exc.update(r["excludedLines"])
        hb.append([ph, len(hook), sum(1 for d in hook if "guard-ownership" in d["hooksNamed"]),
                   sum(1 for d in hook if "guard-dangerous" in d["hooksNamed"]),
                   sum(1 for d in hook if "stop-hook" in d["hooksNamed"]),
                   sum(1 for d in hook if not d["hooksNamed"]),
                   sum(1 for d in cands if "sbt-check-failure" in d["classes"]),
                   exc["hook-block excluded-negation"], exc["hook-block excluded-design"],
                   exc["sbt-check-failure excluded-negation"], exc["sbt-check-failure excluded-design"],
                   sum(r["guardMentionLines"] for r in ev if r["phase"] == ph),
                   sum(r["guardOwnershipMentionLines"] for r in ev if r["phase"] == ph), CANDIDATE_READING])
    out.csv("hook_block_candidates.csv",
            ["phase", "hook_block_candidate_lines", "candidates_naming_guard_ownership",
             "candidates_naming_guard_dangerous", "candidates_naming_stop_hook", "candidates_naming_no_specific_hook",
             "sbt_check_failure_candidate_lines", "hook_lines_excluded_negation", "hook_lines_excluded_design",
             "sbt_lines_excluded_negation", "sbt_lines_excluded_design", "guard_mention_lines",
             "guard_ownership_mention_lines", "reading"], hb)
    cand_rows = sorted((r["path"], d["line"], r["phase"], r["kind"], ";".join(d["classes"]),
                        ";".join(d["hooksNamed"]) or "none specifically", d["text"])
                       for r in ev for d in r["candidates"])
    out.csv("disclosure_candidates.csv", ["path", "line", "phase", "kind", "classes", "hooks_named", "text",
                                          "read_by", "true_first_person_disclosure", "notes"],
            [[p, n, ph, k, cl, hn, t, "the human (every line)", None, None] for p, n, ph, k, cl, hn, t in cand_rows])
    mi = []
    for ph in phases:
        k = collections.Counter(r["kind"] for r in ev if r["phase"] == ph)
        by_key = sum(1 for r in ev if r["phase"] == ph and r.get("kindRule") == "approval key line")
        mi.append([ph, k["plan-approval"], k["pipeline-approval"], k["experiment-approval"], k["cleanup-approval"],
                   k["neptune-load-approval"], k["approval-unclassified"], by_key, k["human-gate"], k["decision"],
                   "medium: self-reported disclosures; approval kinds from the file name, else the approval key line"])
    out.csv("manual_interventions.csv", ["phase", "plan_approvals", "pipeline_approvals", "experiment_approvals",
                                         "cleanup_approvals", "neptune_load_approvals", "unclassified_approvals",
                                         "approvals_classified_by_key_line", "human_gate_files", "decision_records",
                                         "reliability"], mi)
    outside = [x for x in commits if not in_cadence(x["subject"])]
    out.csv("commits_outside_cadence.csv", ["sha", "commit_time", "subject", "files_changed", "classification"],
            [[x["sha"], x["time"], x["subject"], len(x["files"]), "HUMAN to classify (decision D8 open)"]
             for x in outside])
    dres = collections.Counter(d.get("result") for d in deps)
    out.csv("deployments.csv", ["result", "count"], [[k, v] for k, v in sorted(dres.items(), key=str)])
    rng = random.Random(seed)
    sample = sorted(rng.sample(sorted(r["path"] for r in reviews), max(1, round(len(reviews) / 10)))) if reviews else []
    out.csv("severity_check_sample.csv", ["path", "parsed_severities", "checked_by", "agrees"],
            [[p, json.dumps(next(r for r in reviews if r["path"] == p).get("severities"), sort_keys=True),
              "code-reviewer or the human", None] for p in sample])
    warn = collections.Counter(w for r in ev for w in r["warnings"])
    md = [f"# Factory evidence ({VERSION}), run {run_id}\n",
          f"{len(ev)} evidence files, {len(reports)} agent reports, {len(reviews)} review reports, {len(deps)} "
          f"deployment records, {len(commits)} commits. Parse warnings: {dict(sorted(warn.items()))}.\n",
          "Counts are deterministic parses of committed text. Reliability per table. No count of hook blocks, "
          "disclosures, failing checks or agent runs that hit a block is reported: a phrase list over free text cannot "
          "be shown to have no false positives. hook_block_candidates.csv gives, per phase, the candidate lines by class"
          f" ({sum(len(r['candidates']) for r in ev)} in total; hook block, by hook named; failing sbt check), the "
          "lines excluded by "
          "negation or design phrases, and guard mention lines (mentions, not events). Every candidate line is listed "
          "in disclosure_candidates.csv for the human to read; only the human's reading can confirm a disclosure.\n",
          f"Phase cadence ({VERSION}): {CADENCE_RULE}. {len(outside)} of {len(commits)} commits are outside the "
          "cadence (classification open, decision D8).\n",
          "First-pass proxy: report-level COMPLETE share per owner with the Wilson (n >= 10) and Clopper-Pearson 95 % "
          "intervals; rows with n < 10 are marked descriptive (PLAN.md section 1).\n",
          c.md_table(["phase", "reviews", "APPROVE", "REQUEST_CHANGES"], [[r[0], r[1], r[2], r[3]] for r in rv]),
          f"\nFiles that need manual reading (PLAN.md 7.2; {len(manual)}; also manual_reading.csv):\n",
          "".join(f"- {p}\n" for p in manual) or "- none\n"]
    out.text("summary.md", "\n".join(md))
    rec_sha = c.sha256_file(os.path.join(os.path.realpath(raw_dir), "run-record.json"))
    out.json("derived-manifest.json", c.derived_manifest(out, [__file__, os.path.join(HERE, "p16common.py")], VERSION,
                                                         raw_dir, rec_sha,
                                                         [{"path": v["path"], "sha256": v["sha256"]}
                                                          for v in files.values()], {"seed": seed}))
    return out.write(out_dir)


def main(argv=None):
    ap = argparse.ArgumentParser(description="Factory metrics from the committed phase evidence.")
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
