#!/usr/bin/env python3
"""Test support for the Phase 16 self-tests (not a test itself). Owner: experiment-engineer. Standard library only.

Builds SYNTHETIC repositories and offline run directories in a temporary directory, never under the real
experiments/ tree: run directories shaped like offline_run.py output (run-record.json schema
scholarchain-offline-experiment-run-v1 with the sha256 of every raw file and every input). Every directory made by
tmpdir() is removed when the test process exits (cleanup(), registered with atexit).
"""

from __future__ import annotations

import atexit
import gzip
import io
import json
import os
import shutil
import subprocess
import sys
import tempfile

sys.dont_write_bytecode = True  # no __pycache__ in the repository: the collector refuses an untracked file
HERE = os.path.dirname(os.path.realpath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import p16common as c  # noqa: E402

REAL_REPO = os.path.realpath(os.path.join(HERE, "..", ".."))


_CREATED = []


def cleanup():
    """Remove every temporary directory tmpdir() created in this process (registered with atexit, so it runs when
    unittest.main() exits, whether the tests passed or failed). Returns the directories removed."""
    removed = []
    while _CREATED:
        d = _CREATED.pop()
        shutil.rmtree(d, ignore_errors=True)
        removed.append(d)
    return removed


atexit.register(cleanup)


def tmpdir():
    d = tempfile.mkdtemp(prefix="p16-selftest-")
    if os.path.realpath(d).startswith(REAL_REPO + os.sep):
        shutil.rmtree(d, ignore_errors=True)
        raise AssertionError("temporary directory inside the repository")
    _CREATED.append(d)
    return d


def gz(lines):
    data = ("".join(json.dumps(x, sort_keys=True) + "\n" for x in lines)).encode("utf-8")
    buf = io.BytesIO()
    with gzip.GzipFile(filename="", mode="wb", fileobj=buf, mtime=0) as g:
        g.write(data)
    return buf.getvalue()


def jsonl(lines):
    return "".join(json.dumps(x, sort_keys=True) + "\n" for x in lines).encode("utf-8")


def write(path, data):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(data if isinstance(data, bytes) else data.encode("utf-8"))


def make_run(repo, exp_id, run_id, kind, raw_files=None, inputs=None, params=None, status="SUCCEEDED"):
    """inputs: [(id, repo-relative path, bytes)] written into repo; raw_files: {name: bytes}. Returns the raw dir."""
    raw = os.path.join(repo, "experiments", exp_id, "raw", run_id)
    os.makedirs(raw, exist_ok=True)
    rec_inputs = []
    for iid, rel, data in inputs or []:
        write(os.path.join(repo, *rel.split("/")), data)
        rec_inputs.append({"id": iid, "root": "repo", "path": rel, "sha256": c.sha256_bytes(data),
                           "verifiedBy": "manifest sha256"})
    listed = []
    for name, data in sorted((raw_files or {}).items()):
        write(os.path.join(raw, *name.split("/")), data)
        listed.append({"path": f"experiments/{exp_id}/raw/{run_id}/{name}", "sha256": c.sha256_bytes(data)})
    rec = {"schemaVersion": c.RUN_SCHEMA, "experimentId": exp_id, "kind": kind, "runId": run_id, "status": status,
           "manifest": {"content": {"parameters": params or {}}}, "inputs": rec_inputs,
           "metricLocations": {"rawFiles": listed}}
    write(os.path.join(raw, "run-record.json"), c.canonical_json(rec))
    return raw


def read(path):
    with open(path, encoding="utf-8") as f:
        return f.read()


def read_jsonl(path):
    return [json.loads(x) for x in read(path).splitlines() if x.strip()]


def read_csv(path):
    import csv
    with open(path, encoding="utf-8", newline="") as f:
        return list(csv.DictReader(f))


def raw_snapshot(raw):
    out = {}
    for d, _dirs, files in os.walk(raw):
        for f in files:
            p = os.path.join(d, f)
            out[os.path.relpath(p, raw)] = c.sha256_file(p)
    return out


def git(repo, *args, env=None):
    e = dict(os.environ, GIT_AUTHOR_NAME="t", GIT_AUTHOR_EMAIL="t@example.invalid", GIT_COMMITTER_NAME="t",
             GIT_COMMITTER_EMAIL="t@example.invalid", **(env or {}))
    p = subprocess.run(["git", "-C", repo, *args], capture_output=True, env=e)
    if p.returncode:
        raise AssertionError(f"git {args}: {p.stderr.decode()}")
    return p.stdout.decode().strip()


def init_repo(path):
    os.makedirs(path, exist_ok=True)
    git(path, "init", "-q", "-b", "main")
    git(path, "config", "commit.gpgsign", "false")
    return path


def commit_all(repo, msg, date=None):
    git(repo, "add", "-A")
    env = {"GIT_COMMITTER_DATE": date, "GIT_AUTHOR_DATE": date} if date else None
    git(repo, "commit", "-q", "-m", msg, env=env)
    return git(repo, "rev-parse", "HEAD")
