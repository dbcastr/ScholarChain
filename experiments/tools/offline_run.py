#!/usr/bin/env python3
"""Phase 16 offline experiment collector. Owner: experiment-engineer. Standard library only.

The cloud runner (infra-engineer's runner script under scripts/) accepts only cloud kinds. PLAN.md section 1 and
decision-01 (D1) make this collector the approved experiment script for the Phase 16 offline kinds. It applies the same
gates as the runner's approval-record checks (that script's lines 294-316 and its libraries common.sh 180-199 and
provenance.sh 80-92), reimplemented here because scripts/ is not experiment-engineer's territory. account_id and
outputs_sha256 are not required: an offline run has no AWS account and no Terraform outputs.

Usage (always with -I):

    python3 -I experiments/tools/offline_run.py --validate-manifest experiments/<id>/manifest.json
    python3 -I experiments/tools/offline_run.py --manifest experiments/<id>/manifest.json \
        --approval-record docs/agent-runs/phase-16/experiment-approval-<run_id>.md --work-dir <directory outside the repo>

The manifest carries no command. Each kind maps to fixed code below. Refusals before the run write nothing:
  exit 2 usage; 11 an input is missing or its sha256 differs; 20 the source tree is dirty; 21 an approval check failed
  (or the run ID was already used); 25 the manifest is refused; 26 the raw directory already exists.
Once experiments/<id>/raw/<run_id>/ is created, the run is recorded whatever happens: run-record.json (schema
scholarchain-offline-experiment-run-v1) lists every raw file with its sha256, every input with its sha256, and the
off-repository input roots read (inputRoots: absolute path with the home directory written '~'). Exit 0 when the run SUCCEEDED, 72 when it
FAILED (the failed run is kept and reported; a re-run needs a new approval record and run ID).

Approval record (written and committed by the human, never by an agent), one "key: value" per line, read from the blob
committed at HEAD:
    experiment_id, manifest_path, manifest_sha256, git_sha, environment (local), region (none), run_id, expires_utc,
    cost_bound_usd (0), approved_by, experiment_run_approved (true)
Checks: the record is committed at HEAD as a regular blob, unmodified, under docs/agent-runs/, named
experiment-approval-<run_id>.md (stricter than the runner, which does not bind the file name); every key present;
experiment_run_approved is true; experiment_id, manifest_path, environment, region and cost_bound_usd equal the
manifest; manifest_sha256 equals the manifest file; run_id matches ^[a-z0-9][a-z0-9-]{5,39}$; expires_utc is
YYYY-MM-DDTHH:MM:SSZ, in the future, and at most 72 h after the commit that last changed the record; git_sha is 40
lowercase hex, an existing commit, an ancestor of HEAD, and `git diff --name-only <git_sha> HEAD` lists nothing but
the record.
"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import os
import re
import shutil
import subprocess
import sys
import time

sys.dont_write_bytecode = True  # no __pycache__ in the repository: the collector refuses an untracked file
HERE = os.path.dirname(os.path.realpath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import p16common as c  # noqa: E402

MANIFEST_SCHEMA = "scholarchain-offline-experiment-manifest-v1"
COLLECTOR_VERSION = "scholarchain-offline-collector-v1"
APPROVAL_MAX_SECONDS = 72 * 3600
RUN_ID_RE = re.compile(r"^[a-z0-9][a-z0-9-]{5,39}$")
EXP_ID_RE = re.compile(r"^[a-z0-9][a-z0-9-]{2,39}$")
SHA40_RE = re.compile(r"^[0-9a-f]{40}$")
EXPIRES_RE = re.compile(r"^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$")
REQUIRED_KEYS = ("experiment_id", "manifest_path", "manifest_sha256", "git_sha", "environment", "region", "run_id",
                 "expires_utc", "cost_bound_usd", "approved_by", "experiment_run_approved")
MANIFEST_KEYS = {"schemaVersion", "experimentId", "kind", "environment", "region", "regionReason", "costBoundUsd",
                 "maxDurationMinutes", "inputs", "parameters", "notes"}
SUITE_RE = re.compile(r"^scholarchain\.[a-z][a-zA-Z0-9]*(\.[a-z][a-zA-Z0-9]*)*\.[A-Z][A-Za-z0-9]*$")
SBT_PROJECT_RE = re.compile(r"^[a-z][A-Za-z0-9]{1,39}$")
HEAP_RE = re.compile(r"^[1-8]g$")


class Refusal(Exception):
    def __init__(self, code: int, message: str):
        super().__init__(message)
        self.code = code


# ---- parameter validation per kind -----------------------------------------------------------------------------

def _repo_path(v):
    return c.is_safe_relpath(v)


def _sha40(v):
    return isinstance(v, str) and bool(SHA40_RE.match(v))


def _int_in(lo, hi):
    return lambda v: isinstance(v, int) and not isinstance(v, bool) and lo <= v <= hi


def _str_enum(*vals):
    return lambda v: v in vals


def _instant(v):
    if not isinstance(v, str) or not EXPIRES_RE.match(v):
        return False
    try:
        dt.datetime.strptime(v, "%Y-%m-%dT%H:%M:%SZ")
        return True
    except ValueError:
        return False


def _targets(v):
    if not isinstance(v, list) or not 1 <= len(v) <= 40:
        return False
    for t in v:
        if not isinstance(t, dict) or set(t) != {"derivedDir", "generatorCommit", "generatorPath"}:
            return False
        if not (_repo_path(t["derivedDir"]) and re.match(r"^experiments/[a-z0-9-]+/derived/[a-z0-9-]+$", t["derivedDir"])
                and _sha40(t["generatorCommit"]) and t["generatorPath"] == "experiments/tools/derive.py"):
            return False
    return True


def _suites(v):
    return isinstance(v, list) and 1 <= len(v) <= 20 and all(isinstance(s, str) and SUITE_RE.match(s) for s in v)


def _price(hi):
    return lambda v: isinstance(v, (int, float)) and not isinstance(v, bool) and 0 <= v < hi


def _seed(v):
    return isinstance(v, int) and not isinstance(v, bool) and 0 <= v < 2 ** 31


KINDS = {
    # kind: {parameter: validator}; every key is required, no other key is accepted.
    "offline-repro-regen": {"targets": _targets},
    "offline-er-gold": {
        "hadoopConfig": _repo_path, "erConfig": _repo_path, "queue": _repo_path, "labelsDir": _repo_path,
        "samples": _repo_path, "localRawZone": _repo_path, "dblpSnapshot": lambda v: isinstance(v, str)
        and bool(re.match(r"^\d{4}-\d{2}-\d{2}$", v)), "adjudicator": _str_enum("none", "fake"),
        "decidedAt": _instant, "hadoopHeap": lambda v: isinstance(v, str) and bool(HEAP_RE.match(v)),
        "erHeap": lambda v: isinstance(v, str) and bool(HEAP_RE.match(v)), "determinismRuns": _int_in(2, 2)},
    "offline-graph-integrity": {"seed": _seed, "provenanceSamplePerDataset": _int_in(1, 500),
                                "rawSourceSample": _int_in(1, 500), "pathPairSample": _int_in(1, 2000),
                                "failingIdCap": _int_in(1, 1000), "teamSources": lambda v: v == ["dblp"],
                                "workYearSource": _str_enum("work-node")},
    "offline-test-capture": {"sbtProject": lambda v: isinstance(v, str) and bool(SBT_PROJECT_RE.match(v)),
                             "moduleDir": lambda v: _repo_path(v) and v.startswith("modules/"), "suites": _suites},
    "offline-answer-audit": {"e0RunId": lambda v: v == "e0-fused-retrieval-p15-10k-07-r1"},
    "offline-perf-tables": {"blockLength": _int_in(2, 20), "minSegmentForBootstrap": _int_in(10, 100),
                            "seed": _seed, "usdPerMillionInputTokens": _price(100), "usdPerMillionOutputTokens": _price(100),
                            "fargateUsdPerVcpuHour": _price(1), "fargateUsdPerGbHour": _price(1),
                            "queryApiTaskVcpu": _price(4), "queryApiTaskMemoryGb": _price(30)},
    "offline-factory-evidence": {"evidenceRoot": _str_enum("docs/agent-runs"),
                                 "deploymentsDir": _str_enum("reports/deployments"), "seed": _seed},
    "offline-repro-build": {"commit": _sha40, "sbtCommand": lambda v: v == ["check"]},
    "offline-deploy-records": {"deploymentsDir": _str_enum("reports/deployments")},
    "offline-ratings": {"ratingSheetVersion": _str_enum("rating-sheet-v1"), "seed": _seed},
}
SBT_KINDS = {"offline-er-gold", "offline-test-capture", "offline-repro-build"}


def validate_manifest(m, exp_id: str):
    """Raises Refusal(25) with the first problem."""
    def bad(msg):
        raise Refusal(25, f"manifest refused: {msg}")
    if not isinstance(m, dict):
        bad("not a JSON object")
    extra = set(m) - MANIFEST_KEYS
    if extra:
        bad(f"unknown keys {sorted(extra)} (an offline manifest carries no command)")
    missing = MANIFEST_KEYS - set(m)
    if missing:
        bad(f"missing keys {sorted(missing)}")
    if m["schemaVersion"] != MANIFEST_SCHEMA:
        bad(f"schemaVersion is not {MANIFEST_SCHEMA}")
    if m["experimentId"] != exp_id or not EXP_ID_RE.match(str(exp_id)):
        bad(f"experimentId {m['experimentId']!r} differs from the directory {exp_id!r}")
    if m["kind"] not in KINDS:
        bad(f"kind {m['kind']!r} is not one of {sorted(KINDS)}")
    if m["environment"] != "local":
        bad("environment must be 'local'")
    if m["region"] is not None or m["regionReason"] != "offline":
        bad("region must be null with regionReason 'offline'")
    if m["costBoundUsd"] != 0 or isinstance(m["costBoundUsd"], bool):
        bad("costBoundUsd must be 0")
    if not _int_in(1, 600)(m["maxDurationMinutes"]):
        bad("maxDurationMinutes must be an integer from 1 to 600")
    if not isinstance(m["notes"], str):
        bad("notes must be a string")
    inputs = m["inputs"]
    if not isinstance(inputs, list) or len(inputs) > 200:
        bad("inputs must be a list of at most 200 entries")
    ids = set()
    for i in inputs:
        if not isinstance(i, dict) or not {"id", "root", "path"} <= set(i):
            bad(f"input {i!r} needs id, root and path")
        allowed = {"id", "root", "path", "sha256", "listedIn", "listedAs", "description"}
        if set(i) - allowed:
            bad(f"input {i['id']!r} has unknown keys {sorted(set(i) - allowed)}")
        if not re.match(r"^[a-z0-9][a-z0-9.-]{0,63}$", str(i["id"])) or i["id"] in ids:
            bad(f"input id {i['id']!r} is malformed or duplicated")
        ids.add(i["id"])
        if i["root"] not in ("repo", "export", "dataset-cache"):
            bad(f"input {i['id']!r}: root must be repo, export or dataset-cache")
        if not c.is_safe_relpath(i["path"]):
            bad(f"input {i['id']!r}: path must be relative, without '..'")
        has_sha = "sha256" in i
        has_list = "listedIn" in i or "listedAs" in i
        if has_sha == has_list:
            bad(f"input {i['id']!r} needs exactly one of sha256 or (listedIn, listedAs)")
        if has_sha and not (isinstance(i["sha256"], str) and c.HEX64.fullmatch(i["sha256"])):
            bad(f"input {i['id']!r}: sha256 must be 64 lowercase hex")
        if has_list and not ({"listedIn", "listedAs"} <= set(i) and c.is_safe_relpath(i["listedAs"])):
            bad(f"input {i['id']!r}: listedIn and listedAs are both required")
    for i in inputs:
        if "listedIn" in i and i["listedIn"] not in ids:
            bad(f"input {i['id']!r}: listedIn {i['listedIn']!r} is not an input id")
    params = m["parameters"]
    schema = KINDS[m["kind"]]
    if not isinstance(params, dict) or set(params) != set(schema):
        bad(f"parameters for kind {m['kind']} must be exactly {sorted(schema)}")
    for k, check in schema.items():
        if not check(params[k]):
            bad(f"parameter {k}={params[k]!r} is out of bounds for kind {m['kind']}")


# ---- git helpers -----------------------------------------------------------------------------------------------

def git(repo, *args, check=True, binary=False):
    p = subprocess.run(["git", "-C", repo, *args], capture_output=True, timeout=120)
    if check and p.returncode != 0:
        raise Refusal(21, f"git {' '.join(args)} failed: {p.stderr.decode('utf-8', 'replace').strip()}")
    return p.stdout if binary else p.stdout.decode("utf-8", "replace")


def repo_relpath(repo, path):
    """Repository-relative physical path of an existing regular file that is not a symlink, else None."""
    if not os.path.isfile(path) or os.path.islink(path):
        return None
    full = os.path.join(os.path.realpath(os.path.dirname(os.path.abspath(path))), os.path.basename(path))
    root = os.path.realpath(repo)
    if not full.startswith(root + os.sep):
        return None
    return os.path.relpath(full, root).replace(os.sep, "/")


def require_tracked(repo, path, label):
    rel = repo_relpath(repo, path)
    if rel is None:
        raise Refusal(21, f"{label} is missing, a symbolic link, or outside the repository: {path}")
    if subprocess.run(["git", "-C", repo, "ls-files", "--error-unmatch", "--", rel], capture_output=True).returncode:
        raise Refusal(21, f"{label} is not committed: {rel}")
    line = git(repo, "ls-tree", "HEAD", "--", rel).strip()
    parts = line.split(None, 3)
    if len(parts) < 3 or parts[1] != "blob" or parts[0] not in ("100644", "100755"):
        raise Refusal(21, f"{label} is not a regular file in the HEAD commit: {rel}")
    if subprocess.run(["git", "-C", repo, "diff", "--quiet", "HEAD", "--", rel], capture_output=True).returncode:
        raise Refusal(21, f"{label} has uncommitted changes: {rel}")
    blob = git(repo, "cat-file", "blob", f"HEAD:{rel}", binary=True)
    with open(path, "rb") as f:
        if f.read() != blob:
            raise Refusal(21, f"{label} differs from the blob committed at HEAD: {rel}")
    return rel


def record_field(repo, rel, key):
    """First "key: value" token of the record blob at HEAD (the runner's sc_record_field)."""
    text = git(repo, "cat-file", "blob", f"HEAD:{rel}", check=False)
    for line in text.splitlines():
        m = re.match(r"^\s*" + re.escape(key) + r":\s*([^\s#]*)", line)
        if m:
            return m.group(1)
    return ""


def tree_dirty(repo) -> str:
    return git(repo, "status", "--porcelain", "--untracked-files=normal")


def check_approval(repo, record_path, manifest, manifest_rel, manifest_sha, now=None):
    """Mirror of the runner's approval gate. Returns {run_id, git_sha, approved_by, expires_utc, rel, sha256}."""
    rel = require_tracked(repo, record_path, "approval record")
    for k in REQUIRED_KEYS:
        if not record_field(repo, rel, k):
            raise Refusal(21, f"approval record lacks '{k}:'")
    r = lambda k: record_field(repo, rel, k)  # noqa: E731
    if r("experiment_run_approved") != "true":
        raise Refusal(21, "approval record does not approve an experiment run")
    if r("experiment_id") != manifest["experimentId"]:
        raise Refusal(21, f"approval record experiment_id differs from {manifest['experimentId']}")
    if r("manifest_path") != manifest_rel:
        raise Refusal(21, f"approval record manifest_path differs from {manifest_rel}")
    if r("manifest_sha256") != manifest_sha:
        raise Refusal(21, f"approval record manifest_sha256 differs from sha256({manifest_rel}) {manifest_sha}")
    if r("environment") != manifest["environment"]:
        raise Refusal(21, "approval record environment differs from the manifest")
    if r("region") != "none":
        raise Refusal(21, "approval record region must be 'none' for an offline run (the manifest region is null)")
    try:
        cost = float(r("cost_bound_usd"))
    except ValueError:
        cost = None
    if cost != float(manifest["costBoundUsd"]):
        raise Refusal(21, f"approval record cost_bound_usd ({r('cost_bound_usd')}) differs from the manifest's "
                          f"costBoundUsd ({manifest['costBoundUsd']})")
    run_id = r("run_id")
    if not RUN_ID_RE.match(run_id):
        raise Refusal(21, "approval record run_id must be 6-40 characters of [a-z0-9-]")
    if not rel.startswith("docs/agent-runs/"):
        raise Refusal(21, f"approval record must live under docs/agent-runs/ (found {rel})")
    if os.path.basename(rel) != f"experiment-approval-{run_id}.md":
        raise Refusal(21, f"approval record must be named experiment-approval-{run_id}.md (found {os.path.basename(rel)})")
    expires = r("expires_utc")
    if not EXPIRES_RE.match(expires):
        raise Refusal(21, f"approval record expires_utc must be YYYY-MM-DDTHH:MM:SSZ (found '{expires}')")
    try:
        exp_epoch = int(dt.datetime.strptime(expires, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=dt.timezone.utc).timestamp())
    except ValueError:
        raise Refusal(21, "approval record expires_utc is not a valid time")
    ct = git(repo, "log", "-1", "--format=%ct", "HEAD", "--", rel).strip()
    if not ct.isdigit():
        raise Refusal(21, f"cannot read the commit time of {rel}")
    now = int(time.time()) if now is None else now
    if now >= exp_epoch:
        raise Refusal(21, f"approval record expired at {expires}; write and commit a new record")
    if exp_epoch - int(ct) > APPROVAL_MAX_SECONDS:
        raise Refusal(21, "approval record expires_utc is more than 72 hours after the record was committed; shorten it")
    sha = r("git_sha")
    if not SHA40_RE.match(sha):
        raise Refusal(21, f"approved Git SHA is not 40 lowercase hex: {sha}")
    if subprocess.run(["git", "-C", repo, "cat-file", "-e", f"{sha}^{{commit}}"], capture_output=True).returncode:
        raise Refusal(21, f"approved commit {sha} does not exist in this repository")
    if subprocess.run(["git", "-C", repo, "merge-base", "--is-ancestor", sha, "HEAD"], capture_output=True).returncode:
        raise Refusal(21, f"HEAD does not descend from the approved commit {sha}")
    changed = [p for p in git(repo, "diff", "--name-only", "--no-renames", sha, "HEAD", "--").splitlines() if p]
    for p in changed:
        if p != rel:
            raise Refusal(21, f"HEAD differs from the approved commit {sha} in {p}; only the approval record {rel} may "
                              "differ (re-approve)")
    return {"runId": run_id, "gitSha": sha, "approvedBy": r("approved_by"), "expiresUtc": expires, "path": rel,
            "sha256": c.sha256_file(record_path)}


def run_id_used(repo, run_id) -> str | None:
    exps = os.path.join(repo, "experiments")
    for root, dirs, files in os.walk(exps):
        dirs.sort()
        if os.path.basename(root) == run_id and os.path.basename(os.path.dirname(root)) == "raw":
            return os.path.relpath(root, repo)
        if "run-record.json" in files:
            try:
                with open(os.path.join(root, "run-record.json"), encoding="utf-8") as f:
                    if json.load(f).get("runId") == run_id:
                        return os.path.relpath(os.path.join(root, "run-record.json"), repo)
            except (OSError, ValueError):
                continue
    return None


# ---- the run context -------------------------------------------------------------------------------------------

class Ctx:
    def __init__(self, repo, raw_dir, work_dir, manifest, inputs, run_id, deadline, head):
        self.repo, self.raw_dir, self.work_dir = repo, raw_dir, work_dir
        self.manifest, self.params, self.inputs = manifest, manifest["parameters"], {i["id"]: i for i in inputs}
        self.run_id, self.deadline, self.head = run_id, deadline, head
        self.steps = []
        self.notes = []

    def raw_path(self, name):
        if not c.is_safe_relpath(name):
            raise AssertionError(f"raw name {name!r}")
        p = os.path.join(self.raw_dir, *name.split("/"))
        if os.path.exists(p):
            raise c.P16Error(f"raw file {name} already exists; raw files are written once")
        os.makedirs(os.path.dirname(p), exist_ok=True)
        return p

    def write_raw(self, name, data):
        with open(self.raw_path(name), "wb") as f:
            f.write(data if isinstance(data, bytes) else data.encode("utf-8"))

    def copy_raw(self, src, name):
        shutil.copyfile(src, self.raw_path(name))

    def run_cmd(self, name, argv, cwd=None, env=None, log=True):
        """Run argv (never through a shell); its combined output goes to raw steps/<name>.log. Returns (exit, text)."""
        remaining = self.deadline - time.time()
        start = time.time()
        if remaining <= 0:
            exit_code, text = None, "not started: maxDurationMinutes reached\n"
        else:
            try:
                p = subprocess.run(argv, cwd=cwd or self.repo, env=env, capture_output=True, timeout=remaining)
                exit_code = p.returncode
                text = p.stdout.decode("utf-8", "replace") + p.stderr.decode("utf-8", "replace")
            except subprocess.TimeoutExpired as e:
                exit_code = None
                text = ((e.stdout or b"").decode("utf-8", "replace") + (e.stderr or b"").decode("utf-8", "replace")
                        + f"\nTIMEOUT after {remaining:.0f} s (maxDurationMinutes)\n")
            except OSError as e:
                exit_code, text = None, f"could not start: {e}\n"
        end = time.time()
        logname = f"steps/{len(self.steps) + 1:02d}-{name}.log" if log else None
        if log:
            self.write_raw(logname, text)
        self.steps.append({"name": name, "argv": [self._show(a) for a in argv], "cwd": self._show(cwd or self.repo),
                           "exitCode": exit_code, "startedAt": iso(start), "endedAt": iso(end),
                           "seconds": round(end - start, 3), "log": logname})
        return exit_code, text

    def _show(self, a):
        """Argument as recorded: the repository and work directories are shown as placeholders."""
        a = str(a)
        return a.replace(os.path.realpath(self.work_dir), "<work>").replace(os.path.realpath(self.repo), "<repo>")

    def input_path(self, iid):
        if iid not in self.inputs:
            raise c.P16Error(f"the manifest has no input {iid!r}")
        return self.inputs[iid]["resolvedPath"]


def iso(t):
    return dt.datetime.fromtimestamp(t, dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def need_ok(code, what):
    if code != 0:
        raise c.P16Error(f"{what} exited {code}")


# ---- kinds -----------------------------------------------------------------------------------------------------

RATE_FLAGS = (("usdPerInstanceHour", "--usd-per-instance-hour"),
              ("usdPerMillionInputTokens", "--usd-per-million-input-tokens"),
              ("usdPerMillionOutputTokens", "--usd-per-million-output-tokens"))


def kind_repro_regen(ctx: Ctx):
    results = []
    for n, t in enumerate(ctx.params["targets"], 1):
        ddir = os.path.join(ctx.repo, *t["derivedDir"].split("/"))
        man = c.load_json(os.path.join(ddir, "derived-manifest.json"))
        gen = man.get("generator") or {}
        blob = git(ctx.repo, "show", f"{t['generatorCommit']}:{t['generatorPath']}", binary=True)
        gsha = c.sha256_bytes(blob)
        row = {"target": t["derivedDir"], "generatorCommit": t["generatorCommit"], "generatorSha256": gsha,
               "generatorVersion": gen.get("version"), "recordedGeneratorSha256": gen.get("sha256")}
        if gsha != gen.get("sha256"):
            row.update(status="REFUSED", reason="the generator at generatorCommit differs from derived-manifest.json")
            results.append(row)
            continue
        gdir = os.path.join(ctx.work_dir, "generators", gsha)
        os.makedirs(gdir, exist_ok=True)
        gpath = os.path.join(gdir, "derive.py")
        with open(gpath, "wb") as f:
            f.write(blob)
        out = os.path.join(ctx.work_dir, "regen", f"{n:02d}-{os.path.basename(ddir)}")
        raw_rel = (man.get("source") or {}).get("rawDirectory", "")
        if not c.is_safe_relpath(raw_rel) or not raw_rel.startswith("experiments/"):
            row.update(status="REFUSED", reason=f"derived-manifest rawDirectory {raw_rel!r} is not a repository path")
            results.append(row)
            continue
        argv = [sys.executable, "-I", gpath, os.path.join(ctx.repo, *raw_rel.split("/")), "--out", out]
        for key, flag in RATE_FLAGS:
            if key in gen:
                argv += [flag, repr(float(gen[key]))]
        if "labels" in man:
            lpath = os.path.join(ctx.repo, *man["labels"]["path"].split("/"))
            if c.sha256_file(lpath) != man["labels"]["sha256"]:
                row.update(status="REFUSED", reason="the labels file differs from derived-manifest.json")
                results.append(row)
                continue
            argv += ["--labels", lpath]
        code, _ = ctx.run_cmd(f"regen-{n:02d}", argv)
        row["exitCode"] = code
        row["files"] = compare_dirs(ddir, out, man) if code == 0 else []
        row["status"] = ("IDENTICAL" if code == 0 and all(f["equal"] for f in row["files"]) else
                         "DIFFERENT" if code == 0 else "GENERATOR_FAILED")
        results.append(row)
    ctx.write_raw("regen-results.jsonl", "".join(json.dumps(r, sort_keys=True) + "\n" for r in results))
    bad = [r["target"] for r in results if r["status"] != "IDENTICAL"]
    if bad:
        ctx.notes.append(f"not identical: {bad}")


def compare_dirs(committed, regen, committed_manifest):
    names = sorted(set(os.listdir(committed)) | set(os.listdir(regen)))
    out = []
    for name in names:
        a, b = os.path.join(committed, name), os.path.join(regen, name)
        row = {"file": name, "committed": os.path.isfile(a), "regenerated": os.path.isfile(b)}
        if row["committed"] and row["regenerated"]:
            row["committedSha256"], row["regeneratedSha256"] = c.sha256_file(a), c.sha256_file(b)
            row["equal"] = row["committedSha256"] == row["regeneratedSha256"]
            row["comparison"] = "bytes"
            if not row["equal"] and name == "derived-manifest.json":
                # The generator ran from a scratch copy, so only generator.path can legitimately differ.
                ma, mb = c.load_json(a), c.load_json(b)
                if isinstance(mb.get("generator"), dict) and isinstance(ma.get("generator"), dict):
                    mb["generator"]["path"] = ma["generator"].get("path")
                row["equal"] = ma == mb
                row["comparison"] = "json, generator.path normalised (the generator ran from a scratch copy)"
        else:
            row["equal"] = False
            row["comparison"] = "missing on one side"
        out.append(row)
    return out


def sbt_argv(*commands):
    return ["sbt", "-batch", *commands]


def classpath_lines(text):
    return [ln.strip() for ln in text.splitlines()
            if ln.strip() and not ln.lstrip().startswith("[") and ".jar" in ln and os.pathsep in ln]


RUN_TOKEN = re.compile(r"run-[0-9a-f]{64}")


def masked(path):
    with open(path, encoding="utf-8") as f:
        return RUN_TOKEN.sub("run-<masked>", f.read())


def kind_er_gold(ctx: Ctx):
    p = ctx.params
    code, text = ctx.run_cmd("classpath", sbt_argv("export hadoop/Test/fullClasspath",
                                                   "export entityResolution/Test/fullClasspath"))
    need_ok(code, "sbt export of the classpaths")
    cps = classpath_lines(text)
    if len(cps) < 2:
        raise c.P16Error(f"expected two classpath lines from sbt export, found {len(cps)}")
    hcp, ecp = cps[-2], cps[-1]
    raw_zone = os.path.join(ctx.repo, *p["localRawZone"].split("/"))
    eval_reports, decisions = [], []
    for run in range(1, p["determinismRuns"] + 1):
        out_root = os.path.join(ctx.work_dir, f"hadoop-{run}")
        env = dict(os.environ, SCHOLARCHAIN_HADOOP_INPUT_ROOT=raw_zone, SCHOLARCHAIN_HADOOP_OUTPUT_ROOT=out_root,
                   SCHOLARCHAIN_DBLP_DTD_DIR=os.path.join(raw_zone, "dblp", f"snapshot_date={p['dblpSnapshot']}"))
        code, text = ctx.run_cmd(f"hadoop-{run}", ["java", f"-Xmx{p['hadoopHeap']}", "-cp", hcp,
                                                   "scholarchain.hadoop.pipeline.PipelineDriver", "--config",
                                                   p["hadoopConfig"], "--code-version", ctx.head, "--attempt", "1"],
                                 env=env)
        need_ok(code, f"Hadoop PipelineDriver run {run}")
        m = re.search(r"^runDir=(.+)$", text, re.M)
        if not m or not os.path.isfile(os.path.join(m.group(1).strip(), "graph-export-manifest.json")):
            raise c.P16Error(f"Hadoop run {run} printed no runDir with graph-export-manifest.json")
        hdir = m.group(1).strip()
        er_out = os.path.join(ctx.work_dir, f"er-{run}")
        code, _ = ctx.run_cmd(f"resolve-{run}", ["java", f"-Xmx{p['erHeap']}", "-cp", ecp,
                                                 "scholarchain.er.pipeline.ResolveCli", "--export", hdir, "--config",
                                                 p["erConfig"], "--out", er_out, "--code-version", ctx.head,
                                                 "--attempt", "1", "--adjudicator", p["adjudicator"], "--decided-at",
                                                 p["decidedAt"]], env=dict(os.environ))
        need_ok(code, f"ResolveCli run {run}")
        runs = sorted(d for d in os.listdir(er_out) if d.startswith("run="))
        if len(runs) != 1:
            raise c.P16Error(f"ResolveCli run {run} left {len(runs)} run directories")
        er_dir = os.path.join(er_out, runs[0])
        report = os.path.join(ctx.work_dir, f"er-evaluation-report-{run}.json")
        code, _ = ctx.run_cmd(f"evaluate-{run}", ["java", f"-Xmx{p['erHeap']}", "-cp", ecp,
                                                  "scholarchain.er.evaluation.EvaluationCli", "--run", er_dir, "--queue",
                                                  p["queue"], "--labels", p["labelsDir"], "--samples", p["samples"],
                                                  "--require-gold", "true", "--out", report], env=dict(os.environ))
        need_ok(code, f"EvaluationCli run {run}")
        eval_reports.append(report)
        decisions.append(os.path.join(er_dir, "pair-decisions", "part-00000.jsonl"))
        if run == 1:
            for src, name in ((os.path.join(hdir, "graph-export-manifest.json"), "hadoop/graph-export-manifest.json"),
                              (os.path.join(hdir, "reports", "pipeline-report.json"), "hadoop/pipeline-report.json"),
                              (os.path.join(er_dir, "run-manifest.json"), "er/run-manifest.json"),
                              (os.path.join(er_dir, "reports", "er-run-report.json"), "er/er-run-report.json"),
                              (decisions[0], "er/pair-decisions.jsonl"),
                              (report, "er-evaluation-report.json")):
                if os.path.isfile(src):
                    ctx.copy_raw(src, name)
                else:
                    ctx.notes.append(f"not produced: {name}")
    det = {"policy": "run IDs (run-<64 hex>) masked; the Hadoop run ID depends on the output root (config hash)",
           "pairDecisionsIdentical": masked(decisions[0]) == masked(decisions[1]),
           "evaluationReportIdentical": masked(eval_reports[0]) == masked(eval_reports[1]),
           "runs": len(decisions)}
    ctx.write_raw("determinism.json", c.canonical_json(det))
    if not (det["pairDecisionsIdentical"] and det["evaluationReportIdentical"]):
        raise c.P16Error("the two runs are not identical after masking run IDs")


def kind_graph_integrity(ctx: Ctx):
    import graph_checks
    graph_checks.collect(ctx)


def kind_test_capture(ctx: Ctx):
    p = ctx.params
    report_dir = os.path.join(ctx.repo, *p["moduleDir"].split("/"), "target", "test-reports")
    started = time.time()
    code, _ = ctx.run_cmd("sbt-testOnly", sbt_argv(f"{p['sbtProject']}/testOnly {' '.join(p['suites'])}"))
    for s in p["suites"]:
        src = os.path.join(report_dir, f"TEST-{s}.xml")
        if os.path.isfile(src) and os.path.getmtime(src) >= started - 1:
            ctx.copy_raw(src, f"test-reports/TEST-{s}.xml")
        else:
            ctx.notes.append(f"no fresh JUnit report for {s}")
    need_ok(code, "sbt testOnly")
    if any(n.startswith("no fresh JUnit report") for n in ctx.notes):
        raise c.P16Error("a suite produced no fresh JUnit report")


def kind_record_inputs(ctx: Ctx):
    """answer-audit, perf-tables, ratings: the inputs are already frozen, so raw holds their verified list only."""
    rows = [{k: v for k, v in i.items() if k != "resolvedPath"} for i in ctx.inputs.values()]
    ctx.write_raw("inputs-verified.json", c.canonical_json(sorted(rows, key=lambda r: r["id"])))


def kind_factory(ctx: Ctx):
    import factory_metrics
    factory_metrics.collect(ctx)


def kind_deploy_records(ctx: Ctx):
    import deploy_records
    deploy_records.collect(ctx)


def kind_repro_build(ctx: Ctx):
    p = ctx.params
    clone = os.path.join(ctx.work_dir, "repo")
    code, _ = ctx.run_cmd("clone", ["git", "clone", "--no-hardlinks", "--quiet", ctx.repo, clone],
                          cwd=ctx.work_dir)
    need_ok(code, "git clone")
    code, _ = ctx.run_cmd("checkout", ["git", "-C", clone, "checkout", "--quiet", "--detach", p["commit"]],
                          cwd=ctx.work_dir)
    need_ok(code, "git checkout")
    code, status = ctx.run_cmd("status", ["git", "-C", clone, "status", "--porcelain"], cwd=ctx.work_dir)
    need_ok(code, "git status")
    if status.strip():
        raise c.P16Error("the clone is not clean after checkout")
    code, head = ctx.run_cmd("rev-parse", ["git", "-C", clone, "rev-parse", "HEAD"], cwd=ctx.work_dir)
    if head.strip() != p["commit"]:
        raise c.P16Error(f"the clone's HEAD {head.strip()} is not {p['commit']}")
    t0 = time.time()
    code, text = ctx.run_cmd("sbt-check", sbt_argv(*p["sbtCommand"]), cwd=clone)
    totals = re.findall(r"Passed: Total (\d+), Failed (\d+), Errors (\d+), Passed (\d+)(?:, Ignored (\d+))?", text)
    failed = re.findall(r"Failed: Total (\d+), Failed (\d+), Errors (\d+), Passed (\d+)(?:, Ignored (\d+))?", text)
    summary = {"commit": p["commit"], "exitCode": code, "wallSeconds": round(time.time() - t0, 1),
               "passedTotals": [list(map(lambda x: int(x) if x else 0, t)) for t in totals],
               "failedTotals": [list(map(lambda x: int(x) if x else 0, t)) for t in failed],
               "markTestRunSeen": "markTestRun: all check steps passed" in text,
               "method": "git clone --no-hardlinks of the local repository, checkout --detach, sbt -batch check in the "
                         "clone (its markers stay inside the clone); same workstation and shared coursier and sbt caches",
               "coursierCacheExists": os.path.isdir(os.path.join(os.path.expanduser("~"), ".cache", "coursier"))}
    ctx.write_raw("build-summary.json", c.canonical_json(summary))
    need_ok(code, "sbt check in the clean clone")


KIND_RUNNERS = {
    "offline-repro-regen": kind_repro_regen,
    "offline-er-gold": kind_er_gold,
    "offline-graph-integrity": kind_graph_integrity,
    "offline-test-capture": kind_test_capture,
    "offline-answer-audit": kind_record_inputs,
    "offline-perf-tables": kind_record_inputs,
    "offline-factory-evidence": kind_factory,
    "offline-repro-build": kind_repro_build,
    "offline-deploy-records": kind_deploy_records,
    "offline-ratings": kind_record_inputs,
}


def tool_versions(kind):
    def first_line(argv):
        try:
            p = subprocess.run(argv, capture_output=True, timeout=60)
            return (p.stdout + p.stderr).decode("utf-8", "replace").strip().splitlines()[0]
        except (OSError, IndexError, subprocess.TimeoutExpired):
            return None
    v = {"python": sys.version.split()[0], "git": first_line(["git", "--version"])}
    if kind in SBT_KINDS:
        v["java"] = first_line(["java", "-version"])
        v["sbtScript"] = first_line(["sbt", "--script-version"])
    return v


# ---- main ------------------------------------------------------------------------------------------------------

def manifest_location(path):
    full = os.path.realpath(path)
    exp_dir = os.path.dirname(full)
    if os.path.basename(full) != "manifest.json" or os.path.basename(os.path.dirname(exp_dir)) != "experiments":
        raise Refusal(25, "the manifest must be experiments/<id>/manifest.json inside a repository")
    p = subprocess.run(["git", "-C", exp_dir, "rev-parse", "--show-toplevel"], capture_output=True)
    if p.returncode:
        raise Refusal(25, "the manifest is not inside a git repository")
    repo = os.path.realpath(p.stdout.decode().strip())
    if os.path.dirname(os.path.dirname(exp_dir)) != repo:
        raise Refusal(25, "the manifest must be <repo>/experiments/<id>/manifest.json")
    return repo, os.path.basename(exp_dir), f"experiments/{os.path.basename(exp_dir)}/manifest.json"


def load_manifest(path):
    repo, exp_id, rel = manifest_location(path)
    try:
        m = c.load_json(path)
    except (OSError, ValueError) as e:
        raise Refusal(25, f"manifest is not readable JSON: {e}")
    validate_manifest(m, exp_id)
    return repo, exp_id, rel, m


def input_roots_record(inputs, repo, env=None):
    """The off-repository roots the run read (PLAN.md 3.4, "scratch path recorded"): for each root other than "repo",
    its absolute path with the home directory written '~', and whether it came from its environment variable or the
    default. Repository inputs are recorded by repository-relative path only."""
    out = {}
    for root in sorted({i["root"] for i in inputs if i["root"] != "repo"}):
        info = c.input_root_info(root, repo, env)
        out[root] = {"path": c.shown_root(info["path"], env), "how": info["how"], "variable": info["variable"]}
    return out


def execute(manifest_path, approval_path, work_dir, now=None, env=None):
    repo, exp_id, rel, m = load_manifest(manifest_path)
    require_tracked(repo, manifest_path, "experiment manifest")
    dirty = tree_dirty(repo)
    if dirty.strip():
        raise Refusal(20, "the source tree is dirty (uncommitted or untracked files); commit or remove them first:\n"
                      + dirty)
    msha = c.sha256_file(manifest_path)
    appr = check_approval(repo, approval_path, m, rel, msha, now=now)
    run_id = appr["runId"]
    work_real = os.path.realpath(work_dir)
    if work_real == repo or work_real.startswith(repo + os.sep):
        raise Refusal(2, "--work-dir must be outside the repository")
    raw_dir = os.path.join(repo, "experiments", exp_id, "raw", run_id)
    if os.path.lexists(raw_dir):
        raise Refusal(26, f"raw directory already exists: experiments/{exp_id}/raw/{run_id}")
    used = run_id_used(repo, run_id)
    if used:
        raise Refusal(21, f"run_id {run_id} was already used ({used}); one approval record authorizes one run")
    run_work = os.path.join(work_real, run_id)
    if os.path.lexists(run_work):
        raise Refusal(2, f"work directory {run_work} already exists; use a new --work-dir")
    try:
        inputs = c.verify_inputs(m["inputs"], repo, env)
    except c.P16Error as e:
        raise Refusal(11, str(e))
    head = git(repo, "rev-parse", "HEAD").strip()
    start = time.time()
    os.makedirs(run_work)
    os.makedirs(raw_dir)
    ctx = Ctx(repo, raw_dir, run_work, m, inputs, run_id, start + 60 * m["maxDurationMinutes"], head)
    status, reason = "SUCCEEDED", None
    try:
        KIND_RUNNERS[m["kind"]](ctx)
    except Exception as e:  # noqa: BLE001 - any failure after the raw directory exists is recorded, never lost
        status, reason = "FAILED", f"{type(e).__name__}: {e}"
    end = time.time()
    raw_files = []
    for root, dirs, files in os.walk(raw_dir):
        dirs.sort()
        for f in sorted(files):
            full = os.path.join(root, f)
            relp = os.path.relpath(full, repo).replace(os.sep, "/")
            raw_files.append({"path": relp, "sha256": c.sha256_file(full)})
    rec = {
        "schemaVersion": c.RUN_SCHEMA, "collector": {"version": COLLECTOR_VERSION,
                                                       "path": "experiments/tools/offline_run.py",
                                                       "sha256": c.sha256_file(os.path.realpath(__file__)),
                                                       "commonSha256": c.sha256_file(os.path.join(HERE, "p16common.py"))},
        "experimentId": exp_id, "kind": m["kind"], "runId": run_id, "status": status, "reason": reason,
        "notes": ctx.notes, "commitSha": appr["gitSha"], "headSha": head,
        "manifest": {"path": rel, "sha256": msha, "content": m},
        "approvalRecord": {"path": appr["path"], "sha256": appr["sha256"], "approvedBy": appr["approvedBy"],
                           "expiresUtc": appr["expiresUtc"]},
        "environment": "local", "region": None, "regionReason": "offline", "costBoundUsd": 0,
        "resourceLimits": {"maxDurationMinutes": m["maxDurationMinutes"], "parameters": m["parameters"]},
        "inputs": [{k: v for k, v in i.items() if k != "resolvedPath"} for i in inputs],
        "inputRoots": input_roots_record(inputs, repo, env),
        "tools": tool_versions(m["kind"]),
        "startedAt": iso(start), "endedAt": iso(end), "steps": ctx.steps,
        "workDirectory": "outside the repository (not recorded; scratch, not evidence)",
        "metricLocations": {"rawFiles": raw_files},
    }
    with open(os.path.join(raw_dir, "run-record.json"), "w", encoding="utf-8") as f:
        f.write(c.canonical_json(rec))
    return status, raw_dir, reason


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="Phase 16 offline experiment collector (no cloud calls).")
    ap.add_argument("--validate-manifest", metavar="MANIFEST")
    ap.add_argument("--manifest")
    ap.add_argument("--approval-record")
    ap.add_argument("--work-dir")
    a = ap.parse_args(argv)
    try:
        if a.validate_manifest:
            if a.manifest or a.approval_record or a.work_dir:
                raise Refusal(2, "--validate-manifest takes no other option")
            _, exp_id, rel, m = load_manifest(a.validate_manifest)
            print(f"PASS manifest {rel} is valid (kind {m['kind']}, {len(m['inputs'])} inputs); validation only, "
                  "nothing was run")
            return 0
        if not (a.manifest and a.approval_record and a.work_dir):
            raise Refusal(2, "--manifest, --approval-record and --work-dir are required (or --validate-manifest)")
        status, raw_dir, reason = execute(a.manifest, a.approval_record, a.work_dir)
    except Refusal as e:
        print(f"REFUSED (exit {e.code}) {e}", file=sys.stderr)
        return e.code
    print(f"{status} raw results in {raw_dir}" + (f" ({reason})" if reason else ""))
    return 0 if status == "SUCCEEDED" else 72


if __name__ == "__main__":
    sys.exit(main())
