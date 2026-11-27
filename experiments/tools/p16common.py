#!/usr/bin/env python3
"""Shared helpers of the Phase 16 offline evaluation tools. Owner: experiment-engineer. Standard library only.

Imported by offline_run.py and the Phase 16 derive scripts, which put their own directory (experiments/tools, committed
code) first on sys.path. They are run with ``python3 -I``, so nothing is loaded from the current directory.

Contents:
  - checksums and canonical JSON;
  - the offline run record (schema scholarchain-offline-experiment-run-v1) and its verification: every raw file listed
    in metricLocations.rawFiles must exist with its recorded sha256, as derive.py requires of cloud runs;
  - input resolution (roots "repo", "export", "dataset-cache"; environment-specific roots come from environment
    variables, never from code) and sha256 verification, including files pinned only through a SHA256SUMS file;
  - the output guard: an output directory may never resolve inside any experiments/<id>/raw/ tree, a ratings/ or .git
    directory, or docs/**; inside a repository it must lie under an allowed prefix (by default
    experiments/p16-evaluation/derived/), checked even when the directory does not exist yet;
  - an in-memory output set written atomically, and the derived-manifest of a Phase 16 derivation;
  - the interval rules pre-registered in PLAN.md section 1: Wilson and Clopper-Pearson for proportions, a seeded
    percentile bootstrap for continuous means (n >= 10 and not all equal), order-statistic intervals with their exact
    coverage, and a moving-block bootstrap for time-ordered latencies (PLAN.md 6.3, repair 02).
"""

from __future__ import annotations

import csv
import hashlib
import io
import json
import math
import os
import random
import re
import subprocess

RUN_SCHEMA = "scholarchain-offline-experiment-run-v1"
DERIVED_SCHEMA = "scholarchain-offline-experiment-derived-v1"
P16_SEED = 20261127
BOOTSTRAP_RESAMPLES = 2000
Z95 = 1.959963984540054
HEX64 = re.compile(r"[0-9a-f]{64}")
INPUT_ROOTS = {
    # root name: (environment variable, default relative to $HOME or None when the variable is required)
    "export": ("SCHOLARCHAIN_P16_EXPORT_DIR", os.path.join("scholarchain-scratch", "e0-fused-retrieval", "inputs")),
    "dataset-cache": ("SCHOLARCHAIN_DATASET_CACHE", None),
}
P16_DERIVED_ROOT = os.path.join("experiments", "p16-evaluation", "derived")
KNOWN_REPO = os.path.realpath(os.path.join(os.path.dirname(os.path.realpath(__file__)), "..", ".."))


class P16Error(Exception):
    """A refusal: the tool stops and writes nothing (or, for the collector, records a FAILED run)."""


# ---- checksums and JSON ------------------------------------------------------------------------------------------

def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def canonical_json(obj) -> str:
    return json.dumps(obj, indent=2, sort_keys=True, ensure_ascii=False, allow_nan=False) + "\n"


def read_text(path: str) -> str:
    with open(path, encoding="utf-8") as f:
        return f.read()


def load_json(path: str):
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def read_sums(path: str) -> dict:
    """{relative path: sha256} of a '<sha256>  <path>' file (sha256sum format)."""
    sums = {}
    with open(path, encoding="utf-8") as f:
        for n, line in enumerate(f, 1):
            line = line.rstrip("\n")
            if not line:
                continue
            m = re.fullmatch(r"([0-9a-f]{64}) [ *](\S+)", line)
            if not m:
                raise P16Error(f"{path} line {n} is not '<sha256>  <path>'")
            sums[m.group(2)] = m.group(1)
    return sums


# ---- paths -----------------------------------------------------------------------------------------------------

def is_safe_relpath(p) -> bool:
    if not isinstance(p, str) or not p or p.startswith("/") or "\\" in p or "\x00" in p:
        return False
    parts = p.split("/")
    return all(x not in ("", ".", "..") for x in parts)


def raw_tree_of(path: str):
    """The experiments/<id>/raw directory that contains path (realpath), or None."""
    parts = os.path.realpath(path).split(os.sep)
    for i in range(len(parts) - 2):
        if parts[i] == "experiments" and parts[i + 2] == "raw":
            return os.sep.join(parts[:i + 3])
    return None


def is_within(path: str, root: str) -> bool:
    return path == root or path.startswith(root.rstrip(os.sep) + os.sep)


def nearest_existing_dir(path: str) -> str:
    """The deepest existing directory on the way up from realpath(path) (the path itself when it is a directory)."""
    p = os.path.realpath(path)
    while not os.path.isdir(p):
        parent = os.path.dirname(p)
        if parent == p:
            break
        p = parent
    return p


def enclosing_repos(path: str) -> list:
    """Repository roots that contain realpath(path), which need not exist yet. Two probes, both used: the git work
    tree of the nearest existing ancestor directory (so <repo>/new1/new2 is seen as inside <repo> even when new1 does
    not exist), and the known repository that holds this file (experiments/tools/../..)."""
    real = os.path.realpath(path)
    roots = set()
    probe = nearest_existing_dir(real)
    p = subprocess.run(["git", "-C", probe, "rev-parse", "--show-toplevel"], capture_output=True, timeout=60)
    if p.returncode == 0 and p.stdout.strip():
        roots.add(os.path.realpath(p.stdout.decode("utf-8", "replace").strip()))
    roots.add(KNOWN_REPO)
    return sorted(r for r in roots if is_within(real, r))


def check_out_dir(out_dir: str, allowed=(P16_DERIVED_ROOT,)):
    """Refuse an output directory that could overwrite evidence. The path is resolved through symlinks and '..', and
    need not exist. Refused:
      - anything inside an experiments/<id>/raw/ tree (raw results are immutable);
      - any path with a 'ratings' component (human-only rating files) or a '.git' component;
      - inside a repository (enclosing_repos): docs/** (human-owned evidence and documentation), and anything that is
        not under one of the allowed repository-relative prefixes. The default allows only
        experiments/p16-evaluation/derived/, so the committed derived directories of other experiments are refused.
        allowed=() refuses every path inside a repository (used for the rating key)."""
    probe = os.path.realpath(out_dir)
    if raw_tree_of(probe) is not None or raw_tree_of(os.path.join(probe, "x")) is not None:
        raise P16Error(f"output directory {out_dir} resolves inside a raw tree ({raw_tree_of(os.path.join(probe, 'x'))});"
                       " raw results are immutable")
    parts = probe.split(os.sep)
    if "ratings" in parts:
        raise P16Error(f"output directory {out_dir} has a 'ratings' path component; ratings/ is written by the human only")
    if ".git" in parts:
        raise P16Error(f"output directory {out_dir} is inside a .git directory")
    for root in enclosing_repos(probe):
        rel = os.path.relpath(probe, root).replace(os.sep, "/")
        if rel == "docs" or rel.startswith("docs/"):
            raise P16Error(f"output directory {out_dir} is under docs/ of {root}; docs/** is never written by these tools")
        prefixes = [a.replace(os.sep, "/") for a in allowed]
        if not any(rel == a or rel.startswith(a + "/") for a in prefixes):
            where = " or ".join(prefixes) if prefixes else "nowhere inside a repository"
            raise P16Error(f"output directory {out_dir} is inside the repository {root} at {rel!r}; outputs may go only "
                           f"under {where}")


def locate_raw(raw_dir: str):
    """(repo, experiment id, run id) of <repo>/experiments/<id>/raw/<run_id>."""
    raw_dir = os.path.realpath(raw_dir)
    run_id = os.path.basename(raw_dir)
    raw_root = os.path.dirname(raw_dir)
    exp_dir = os.path.dirname(raw_root)
    exps = os.path.dirname(exp_dir)
    if os.path.basename(raw_root) != "raw" or os.path.basename(exps) != "experiments":
        raise P16Error(f"{raw_dir} is not experiments/<id>/raw/<run_id>")
    return os.path.dirname(exps), os.path.basename(exp_dir), run_id


def default_out(repo: str, run_id: str) -> str:
    return os.path.join(repo, P16_DERIVED_ROOT, run_id)


# ---- inputs ----------------------------------------------------------------------------------------------------

def input_root_info(root: str, repo: str, env=None) -> dict:
    """{path, how, variable} of an input root: "how" is "repository", "environment" (the variable is set) or
    "default" (the variable is unset and the default under $HOME is used)."""
    env = os.environ if env is None else env
    if root == "repo":
        return {"path": repo, "how": "repository", "variable": None}
    if root not in INPUT_ROOTS:
        raise P16Error(f"unknown input root {root!r}")
    var, default = INPUT_ROOTS[root]
    value = env.get(var)
    if value:
        return {"path": value, "how": "environment", "variable": var}
    if default is None:
        raise P16Error(f"input root {root!r} needs the environment variable {var}")
    home = env.get("HOME")
    if not home:
        raise P16Error(f"input root {root!r}: neither {var} nor HOME is set")
    return {"path": os.path.join(home, default), "how": "default", "variable": var}


def input_root(root: str, repo: str, env=None) -> str:
    return input_root_info(root, repo, env)["path"]


def shown_root(path: str, env=None) -> str:
    """An off-repository root as recorded in a run record: absolute, with the user's home directory written '~'."""
    env = os.environ if env is None else env
    real = os.path.realpath(path)
    home = os.path.realpath(env["HOME"]) if env.get("HOME") else None
    if home and is_within(real, home):
        return "~" + real[len(home):]
    return real


def resolve_input(inp: dict, repo: str, env=None) -> str:
    if not is_safe_relpath(inp.get("path")):
        raise P16Error(f"input {inp.get('id')!r}: path {inp.get('path')!r} must be relative, without '..'")
    base = input_root(inp.get("root", "repo"), repo, env)
    full = os.path.join(base, *inp["path"].split("/"))
    if inp.get("root", "repo") == "repo":
        real = os.path.realpath(full)
        if not real.startswith(os.path.realpath(repo) + os.sep):
            raise P16Error(f"input {inp['id']!r} resolves outside the repository")
    return full


def verify_inputs(inputs, repo: str, env=None) -> list:
    """Check every manifest input; returns [{id, root, path, resolvedPath, sha256, verifiedBy}].

    An input carries either "sha256" (its own checksum) or "listedIn" (the id of another input, a SHA256SUMS file) and
    "listedAs" (its name in that file). A listed input is checked against the entry of a SHA256SUMS file whose own
    sha256 was checked first, so a large file is pinned without copying its checksum into the manifest."""
    by_id = {i["id"]: i for i in inputs}
    done = {}

    def one(inp, depth=0):
        if inp["id"] in done:
            return done[inp["id"]]
        if depth > 4:
            raise P16Error(f"input {inp['id']!r}: listedIn chain too deep")
        path = resolve_input(inp, repo, env)
        if not os.path.isfile(path) or os.path.islink(path):
            raise P16Error(f"input {inp['id']!r} is missing or not a regular file: {path}")
        got = sha256_file(path)
        if "sha256" in inp:
            if got != inp["sha256"]:
                raise P16Error(f"input {inp['id']!r}: sha256 {got} differs from the manifest {inp['sha256']}")
            how = "manifest sha256"
        else:
            parent = by_id.get(inp.get("listedIn"))
            if parent is None:
                raise P16Error(f"input {inp['id']!r}: listedIn {inp.get('listedIn')!r} is not an input")
            ppath = one(parent, depth + 1)["resolvedPath"]
            sums = read_sums(ppath)
            want = sums.get(inp.get("listedAs"))
            if want is None:
                raise P16Error(f"input {inp['id']!r}: {inp.get('listedAs')!r} is not listed in {parent['id']}")
            if got != want:
                raise P16Error(f"input {inp['id']!r}: sha256 {got} differs from its entry in {parent['id']} ({want})")
            how = f"listed in {parent['id']}"
        rec = {"id": inp["id"], "root": inp.get("root", "repo"), "path": inp["path"], "resolvedPath": path,
               "sha256": got, "verifiedBy": how}
        done[inp["id"]] = rec
        return rec

    return [one(i) for i in inputs]


# ---- the offline run record ------------------------------------------------------------------------------------

def load_run(raw_dir: str):
    """(record, {basename: {path, sha256, abs}}) after checking every listed raw file's sha256."""
    raw_dir = os.path.realpath(raw_dir)
    rec_path = os.path.join(raw_dir, "run-record.json")
    if not os.path.isfile(rec_path):
        raise P16Error(f"no run-record.json in {raw_dir}")
    rec = load_json(rec_path)
    if rec.get("schemaVersion") != RUN_SCHEMA:
        raise P16Error(f"run-record.json schemaVersion is not {RUN_SCHEMA}")
    repo, exp_id, run_id = locate_raw(raw_dir)
    if rec.get("runId") != run_id or rec.get("experimentId") != exp_id:
        raise P16Error("run-record.json runId or experimentId differs from its directory")
    files = {}
    for f in (rec.get("metricLocations") or {}).get("rawFiles") or []:
        rel = f.get("path", "")
        prefix = f"experiments/{exp_id}/raw/{run_id}/"
        if not rel.startswith(prefix) or not is_safe_relpath(rel):
            raise P16Error(f"raw file {rel!r} is not inside this run directory")
        name = rel[len(prefix):]
        full = os.path.join(raw_dir, *name.split("/"))
        if not os.path.isfile(full):
            raise P16Error(f"raw file {rel} is listed but missing")
        if sha256_file(full) != f.get("sha256"):
            raise P16Error(f"raw file {rel} changed: its sha256 differs from run-record.json")
        files[name] = {"path": rel, "sha256": f["sha256"], "abs": full}
    return rec, files


def run_inputs(rec, repo: str, env=None) -> dict:
    """{input id: resolved path} of a run record's inputs, re-verified against the recorded sha256."""
    out = {}
    for inp in rec.get("inputs") or []:
        path = resolve_input(inp, repo, env)
        if not os.path.isfile(path):
            raise P16Error(f"input {inp['id']!r} is missing: {path}")
        if sha256_file(path) != inp.get("sha256"):
            raise P16Error(f"input {inp['id']!r} changed since the run: sha256 differs from the run record")
        out[inp["id"]] = path
    return out


# ---- outputs ---------------------------------------------------------------------------------------------------

def fmt(x):
    """CSV cell: None -> empty (missing, never 0); floats with up to 6 significant decimals; bools lowercase."""
    if x is None:
        return ""
    if isinstance(x, bool):
        return "true" if x else "false"
    if isinstance(x, float):
        if not math.isfinite(x):
            raise P16Error("non-finite value in an output")
        r = round(x, 6)
        return str(int(r)) if r == int(r) else repr(r)
    return str(x)


class Outputs:
    def __init__(self):
        self.files = {}

    def csv(self, name, header, rows):
        buf = io.StringIO()
        w = csv.writer(buf, lineterminator="\n")
        w.writerow(header)
        for r in rows:
            if len(r) != len(header):
                raise AssertionError(f"{name}: row width {len(r)} differs from header {len(header)}")
            w.writerow([fmt(v) for v in r])
        self.files[name] = buf.getvalue().encode("utf-8")

    def json(self, name, obj):
        self.files[name] = canonical_json(obj).encode("utf-8")

    def text(self, name, s):
        self.files[name] = s.encode("utf-8")

    def write(self, out_dir):
        check_out_dir(out_dir)
        for name in self.files:
            if os.path.basename(name) != name or name in (".", ".."):
                raise AssertionError(f"output name {name!r} is not a plain file name")
        os.makedirs(out_dir, exist_ok=True)
        for name, data in sorted(self.files.items()):
            path = os.path.join(out_dir, name)
            with open(path + ".partial", "wb") as f:
                f.write(data)
            os.replace(path + ".partial", path)
        return out_dir


def derived_manifest(out: Outputs, generators, version, raw_dir, rec_sha, inputs, parameters=None):
    """generators: [script paths]; inputs: [{path, sha256}] read by the derivation (raw files and pinned inputs)."""
    repo, exp_id, run_id = locate_raw(raw_dir)
    gens = []
    for g in generators:
        g = os.path.realpath(g)
        rel = os.path.relpath(g, repo).replace(os.sep, "/")
        gens.append({"path": rel, "sha256": sha256_file(g)})
    return {
        "schemaVersion": DERIVED_SCHEMA,
        "generatorVersion": version,
        "generators": gens,
        "parameters": parameters or {},
        "source": {"rawDirectory": f"experiments/{exp_id}/raw/{run_id}", "runRecordSha256": rec_sha},
        "inputs": sorted(inputs, key=lambda x: x["path"]),
        "outputs": [{"path": n, "sha256": sha256_bytes(b)} for n, b in sorted(out.files.items())],
    }


def md_table(header, rows) -> str:
    lines = ["| " + " | ".join(header) + " |", "|" + "---|" * len(header)]
    for r in rows:
        lines.append("| " + " | ".join(fmt(v).replace("|", "/") for v in r) + " |")
    return "\n".join(lines) + "\n"


# ---- intervals (PLAN.md section 1) -----------------------------------------------------------------------------

def wilson(k: int, n: int, z: float = Z95):
    if n <= 0:
        return None
    p = k / n
    denom = 1 + z * z / n
    centre = (p + z * z / (2 * n)) / denom
    half = z * math.sqrt(p * (1 - p) / n + z * z / (4 * n * n)) / denom
    return (max(0.0, centre - half), min(1.0, centre + half))


def _log_binom_pmf(i, n, p):
    if p <= 0.0:
        return 0.0 if i == 0 else -math.inf
    if p >= 1.0:
        return 0.0 if i == n else -math.inf
    return (math.lgamma(n + 1) - math.lgamma(i + 1) - math.lgamma(n - i + 1)
            + i * math.log(p) + (n - i) * math.log1p(-p))


def binom_cdf(k: int, n: int, p: float) -> float:
    """P(X <= k) for X ~ Binomial(n, p)."""
    if k < 0:
        return 0.0
    if k >= n:
        return 1.0
    return min(1.0, sum(math.exp(_log_binom_pmf(i, n, p)) for i in range(0, k + 1)))


def _bisect(f, lo=0.0, hi=1.0, iters=200):
    """Root of a monotone increasing f on [lo, hi]."""
    for _ in range(iters):
        mid = (lo + hi) / 2
        if f(mid) < 0:
            lo = mid
        else:
            hi = mid
    return (lo + hi) / 2


def clopper_pearson(k: int, n: int, alpha: float = 0.05):
    """Exact two-sided interval: P(X >= k; p_lo) = alpha/2 and P(X <= k; p_hi) = alpha/2."""
    if n <= 0:
        return None
    lo = 0.0 if k == 0 else _bisect(lambda p: (1 - binom_cdf(k - 1, n, p)) - alpha / 2)
    hi = 1.0 if k == n else _bisect(lambda p: alpha / 2 - binom_cdf(k, n, p))
    return (lo, hi)


def proportion_cells(k: int, n: int) -> dict:
    """The section 1 proportion cell: value, k, n, Wilson and Clopper-Pearson, descriptive flag (n < 10)."""
    if n <= 0:
        return {"k": k, "n": n, "value": None, "wilsonLow": None, "wilsonHigh": None, "cpLow": None, "cpHigh": None,
                "descriptive": True}
    w, c = wilson(k, n), clopper_pearson(k, n)
    return {"k": k, "n": n, "value": k / n, "wilsonLow": None if n < 10 else w[0], "wilsonHigh": None if n < 10 else w[1],
            "cpLow": c[0], "cpHigh": c[1], "descriptive": n < 10}


def percentile_nearest_rank(values, p: float):
    vs = sorted(values)
    if not vs:
        return None
    rank = max(1, math.ceil(p / 100.0 * len(vs)))
    return vs[rank - 1]


def bootstrap_mean(values, seed: int = P16_SEED, resamples: int = BOOTSTRAP_RESAMPLES):
    """Seeded percentile bootstrap of the mean; None when n < 10 or every value is equal (section 1)."""
    vs = [float(v) for v in values]
    n = len(vs)
    if n < 10 or len(set(vs)) == 1:
        return None
    rng = random.Random(seed)
    means = sorted(sum(vs[rng.randrange(n)] for _ in range(n)) / n for _ in range(resamples))
    return (means[int(0.025 * resamples)], means[int(math.ceil(0.975 * resamples)) - 1])


def order_stat_coverage(n: int, q: float, r: int, s: int) -> float:
    """Coverage of [X(r), X(s)] (1-based order statistics) for the q-quantile: P(r <= B <= s-1), B ~ Bin(n, q)."""
    return binom_cdf(s - 1, n, q) - binom_cdf(r - 1, n, q)


def order_stat_interval(n: int, q: float, conf: float = 0.95):
    """(r, s, coverage): the narrowest pair, centred on the quantile's rank, whose coverage is at least conf; None when
    even [X(1), X(n)] does not reach it."""
    if n < 2:
        return None
    best = None
    for r in range(1, n + 1):
        for s in range(r + 1, n + 1):
            cov = order_stat_coverage(n, q, r, s)
            if cov >= conf:
                key = (s - r, abs((r + s) / 2 - q * (n + 1)))
                if best is None or key < best[0]:
                    best = (key, r, s, cov)
                break
    return None if best is None else (best[1], best[2], best[3])


def moving_block_bootstrap(values, stat, block: int, seed: int = P16_SEED, resamples: int = BOOTSTRAP_RESAMPLES):
    """Percentile interval of stat over moving-block resamples of a time-ordered series (blocks drawn with
    replacement from the n - block + 1 overlapping blocks, concatenated and cut to n)."""
    vs = list(values)
    n = len(vs)
    if n < block or block < 1:
        return None
    rng = random.Random(seed)
    starts = n - block + 1
    out = []
    for _ in range(resamples):
        sample = []
        while len(sample) < n:
            i = rng.randrange(starts)
            sample.extend(vs[i:i + block])
        out.append(stat(sample[:n]))
    out.sort()
    return (out[int(0.025 * resamples)], out[int(math.ceil(0.975 * resamples)) - 1])
