#!/usr/bin/env python3
"""ScholarChain subset-v2 acquisition helpers. Owner: dataset-engineer.

Always invoked as `python3 -I -B datasets/scripts/lib/sc_acquire.py <command> ...` (through the
bash wrappers under datasets/scripts/). Standard library plus PyYAML only. Downloaded content is
untrusted data: it is parsed, hashed and copied, never executed or followed as instructions.

Workdir layout (outside the repository; default ${SCHOLARCHAIN_DATASET_CACHE}/subset-v2):
  upload/<dataset>/snapshot_date=<d>/<label>/...   exact raw-zone keys; the human uploads this tree
  work/...                                          local-only intermediates (caches, logs, lists)
  return/subset-v2/...                              the provenance files that come back to the
                                                    repository (datasets/subsets/subset-v2/)

Commands:
  dblp-count          streaming venue-stream x year histogram with DOI and orcid= shares
  dblp-extract        nested V10/V50 dblp-subset-v2 extract (verbatim records), DOI and iD lists
  bulk-fetch          DOI- or ID-driven API subset (crossref works, openalex works or entities)
  filter-subset       deterministic 50K -> 10K filter of the Crossref and OpenAlex files
  collect-orcid-ids   union of dblp author@orcid, OpenAlex and Crossref ORCIDs, check digits validated
  orcid-extract       one streaming pass over the ORCID summaries tar.gz for every iD set, orcid-redact-v1
  upload-manifest     SHA256SUMS per raw-zone prefix plus return/raw-zone-upload.yaml
  raw-zone-plan       list/head requests for the read-only raw-zone check
  raw-zone-compare    compare the read-only listing and head-object answers with the upload manifest
  validate-return     validate a return set (or the templates with --templates)
  preflight           refuse a dirty checkout or input files inside it; every generator above runs it first
  privacy-scan       scan text files for absolute paths, e-mail addresses, credentials, profile names
"""

from __future__ import annotations

import argparse
import concurrent.futures
import datetime as _dt
import gzip
import hashlib
import importlib.util
import io
import json
import os
import platform
import random
import re
import socket
import subprocess
import sys
import tarfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import zlib
from pathlib import Path

sys.dont_write_bytecode = True

HERE = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("sc_datasets", HERE / "sc_datasets.py")
sc = importlib.util.module_from_spec(_spec)
assert _spec.loader is not None
_spec.loader.exec_module(sc)

REPO_ROOT = sc.REPO_ROOT
MANIFEST = sc.DATASETS_DIR / "dataset-manifest.yaml"
RETURN_SCHEMA = "scholarchain-return-v1"
RETURN_DIRNAME = "subset-v2"
LABELS = ("subset-v2-50k", "subset-v2-10k")
TIER_OF = {"subset-v2-50k": "50k", "subset-v2-10k": "10k"}
SUBSET_RULE = "dblp-subset-v2"
REDACT_RULE = "orcid-redact-v1"
# Exactly what redact_orcid enforces (review 07b-2): no email:email element may remain; the
# email:emails container (same namespace) is kept on purpose.
REDACT_RULE_TEXT = ("Remove every email:email element ({http://www.orcid.org/ns/email}email) with its leading "
                    "whitespace; the email:emails container is kept. The result must parse as XML and contain no "
                    "email:email element, else the record is not written (redaction_failed).")
ABSTRACT_RULE = "abstract-drop-v1"
USER_AGENT = "ScholarChain-dataset-scripts/1.0 (CS441 course project; bounded sampling)"
TARGETS = {"subset-v2-50k": (40000, 60000), "subset-v2-10k": (8000, 12000)}
EXCLUDED_STREAMS = ("journals/corr",)
ELIGIBLE_TYPES = (b"article", b"inproceedings")
STREAM_RE = re.compile(r"^(journals|conf)/[A-Za-z0-9_-]+$", re.ASCII)
DATE_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$", re.ASCII)
HEX64 = re.compile(r"^[0-9a-f]{64}$")
HEX32 = re.compile(r"^[0-9a-f]{32}$")
HEX40 = re.compile(r"^[0-9a-f]{40}$")
UTC_RE = re.compile(r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$")
RETURN_FILE_MAX_BYTES = 1048576
RETURN_SET_MAX_BYTES = 4194304
INLINE_OBJECTS_MAX = 200
# Hadoop layout (hadoop-engineer, agent-report-20): JSONL inputs are a few files per entity, each at
# most 64 MB, never one file per DOI or API page (every file is a job input entry and a split).
# dblp subsets are uncompressed .xml (a .gz is read by a single mapper).
BATCH_MAX_BYTES = 64_000_000
MAX_BATCH_FILES_PER_ENTITY = 64


class Refused(Exception):
    """A precondition failed; the message says why. Exit status 2."""


# ---------------------------------------------------------------------------
# Small utilities
# ---------------------------------------------------------------------------

def utcnow() -> str:
    return _dt.datetime.now(_dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def utcdate() -> str:
    return _dt.datetime.now(_dt.timezone.utc).strftime("%Y-%m-%d")


def log(msg: str) -> None:
    print(f"[sc_acquire] {msg}", file=sys.stderr, flush=True)


def sha256_bytes(b: bytes) -> str:
    return hashlib.sha256(b).hexdigest()


def lines_bytes(lines) -> bytes:
    return "".join(f"{x}\n" for x in lines).encode("utf-8")


def atomic_write(path: Path, data: bytes) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.name + ".tmp")
    tmp.write_bytes(data)
    os.replace(tmp, path)


def write_lines(path: Path, lines) -> str:
    data = lines_bytes(lines)
    atomic_write(path, data)
    return sha256_bytes(data)


def read_list(path: Path) -> list[str]:
    out = []
    for ln in Path(path).read_text(encoding="utf-8").splitlines():
        s = ln.strip()
        if s and not s.startswith("#"):
            out.append(s)
    return out


def gz_deterministic(data: bytes) -> bytes:
    bio = io.BytesIO()
    with gzip.GzipFile(filename="", mode="wb", fileobj=bio, mtime=0, compresslevel=9) as g:
        g.write(data)
    return bio.getvalue()


def load_yaml(path: Path):
    return sc._load_yaml(Path(path))


def dump_yaml(obj) -> str:
    import yaml  # type: ignore

    return yaml.safe_dump(obj, sort_keys=False, allow_unicode=True, width=1000)


def check_workdir(wd: Path) -> Path:
    wd = Path(wd).resolve()
    if (wd == REPO_ROOT or REPO_ROOT in wd.parents) and os.environ.get("SCHOLARCHAIN_ALLOW_CACHE_IN_REPO") != "1":
        raise Refused(f"workdir is inside the repository; set SCHOLARCHAIN_DATASET_CACHE outside it")
    return wd


def return_dir(wd: Path) -> Path:
    return wd / "return" / RETURN_DIRNAME


def check_label(label: str) -> str:
    if label not in LABELS:
        raise Refused(f"label must be one of {', '.join(LABELS)}, got {label!r}")
    return label


def check_date(d: str, what: str) -> str:
    if not DATE_RE.match(d or ""):
        raise Refused(f"{what} must be YYYY-MM-DD, got {d!r}")
    return d


# ---------------------------------------------------------------------------
# Provenance header (every return file) and privacy scan
# ---------------------------------------------------------------------------

_TOOLS: dict | None = None


def _first_line(cmd: list[str]) -> str:
    try:
        r = subprocess.run(cmd, capture_output=True, text=True, timeout=20, stdin=subprocess.DEVNULL)
        line = (r.stdout or r.stderr).splitlines()[0].strip() if (r.stdout or r.stderr) else ""
        return line[:120] or "unknown"
    except (OSError, subprocess.SubprocessError, IndexError):
        return "not found"


def tool_versions() -> dict:
    global _TOOLS
    if _TOOLS is None:
        import yaml  # type: ignore

        _TOOLS = {
            "python": platform.python_version(),
            "pyyaml": getattr(yaml, "__version__", "unknown"),
            "os": f"{platform.system()} {platform.release()}",
            "bash": _first_line(["bash", "--version"]),
            "gzip": _first_line(["gzip", "--version"]),
            "curl": _first_line(["curl", "--version"]),
            "sha256sum": _first_line(["sha256sum", "--version"]),
            "md5sum": _first_line(["md5sum", "--version"]),
            "git": _first_line(["git", "--version"]),
        }
    return dict(_TOOLS)


def git_state() -> tuple[str, str]:
    """(commit, tree_state) of the repository checkout that holds these scripts."""
    try:
        c = subprocess.run(["git", "rev-parse", "HEAD"], cwd=REPO_ROOT, capture_output=True, text=True,
                           timeout=30, stdin=subprocess.DEVNULL)
        s = subprocess.run(["git", "status", "--porcelain"], cwd=REPO_ROOT, capture_output=True, text=True,
                           timeout=60, stdin=subprocess.DEVNULL)
    except (OSError, subprocess.SubprocessError):
        return ("UNVERIFIED: no git checkout", "unknown")
    commit = c.stdout.strip()
    if c.returncode != 0 or not HEX40.match(commit):
        return ("UNVERIFIED: no git checkout", "unknown")
    if s.returncode != 0:
        return (commit, "unknown")
    return (commit, "clean" if s.stdout.strip() == "" else "dirty")


def preflight(*inputs) -> None:
    """Refuse to start a generator whose return files validate-return would refuse later (review 07b-1).

    1. No input file (venue list, request list, archive, release) may lie inside the repository
       checkout: an untracked file there makes `git status --porcelain` non-empty, so every return
       file would record tree_state dirty. Keep inputs under the workdir ($W).
    2. The checkout must be a git checkout with a clean tree, checked before any long pass.
    SCHOLARCHAIN_ALLOW_DIRTY_TREE=1 (tests only) lets a generator run on a dirty tree; the return
    files still record the true tree_state, so validate-return still refuses them.
    """
    for p in inputs:
        if not p:
            continue
        rp = Path(p).resolve()
        if rp == REPO_ROOT or REPO_ROOT in rp.parents:
            raise Refused(f"{Path(p).name} is inside the repository checkout; keep inputs under the workdir "
                          f"(for example $W/{Path(p).name}). A file in the checkout makes the tree dirty, and "
                          "validate-return refuses every return file of a dirty tree")
    commit, tree = git_state()
    if tree == "clean" and HEX40.match(commit):
        return
    if os.environ.get("SCHOLARCHAIN_ALLOW_DIRTY_TREE") == "1":
        log(f"WARNING tree_state {tree}: continuing because SCHOLARCHAIN_ALLOW_DIRTY_TREE=1 (tests only); "
            "validate-return will refuse these return files")
        return
    if not HEX40.match(commit):
        raise Refused("the scripts are not in a git checkout; use a clean clone at the approved commit")
    dirty = []
    try:
        s = subprocess.run(["git", "status", "--porcelain"], cwd=REPO_ROOT, capture_output=True, text=True,
                           timeout=60, stdin=subprocess.DEVNULL)
        dirty = [ln for ln in s.stdout.splitlines() if ln.strip()][:5]
    except (OSError, subprocess.SubprocessError):
        pass
    raise Refused("the repository checkout is not clean (git status --porcelain: "
                  f"{'; '.join(dirty) or tree}). Every return file records tree_state, and validate-return "
                  "refuses a dirty tree, so this step would have to be redone. Move or remove those files "
                  "(inputs belong under $W), then re-run")


def header(kind: str, generator: str, parameters: dict, started: str) -> dict:
    commit, tree = git_state()
    return {
        "schema": RETURN_SCHEMA,
        "kind": kind,
        "generator": generator,
        "script_commit": commit,
        "tree_state": tree,
        "started_at_utc": started,
        "ended_at_utc": utcnow(),
        "tools": tool_versions(),
        "parameters": parameters,
    }


_PRIV_PATTERNS = [
    ("absolute local path", re.compile(r"(?<![\w$}.])/(home|Users|root|mnt|tmp|var|private|opt|srv|media|run|etc)/")),
    ("windows path", re.compile(r"(?<![A-Za-z])[A-Za-z]:\\|\\\\wsl")),
    ("file URL", re.compile(r"file://")),
    ("e-mail address", re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}")),
    ("mailto parameter", re.compile(r"mailto[=:]", re.I)),
    ("access key", re.compile(r"AKIA[0-9A-Z]{16}|ASIA[0-9A-Z]{16}")),
    ("AWS ARN", re.compile(r"arn:aws[a-z-]*:")),
    ("credential assignment", re.compile(r"(?i)(api[_-]?key|secret|password|token)\s*[:=]\s*['\"]?[A-Za-z0-9/+_\-]{12,}")),
    ("bearer token", re.compile(r"(?i)bearer\s+[A-Za-z0-9._\-]{8,}")),
    ("AWS profile", re.compile(r"(?i)aws_profile|--profile\b|\bprofile\s*[:=]")),
    ("S3 URL with a bucket name", re.compile(r"s3://(?!\$\{SCHOLARCHAIN_RAW_BUCKET\})")),
]
_ALLOWED_EMAILS = {"noreply@example.org"}


def _local_identity_tokens() -> list[str]:
    toks = []
    for v in (os.environ.get("USER"), os.environ.get("LOGNAME")):
        if v and len(v) >= 3:
            toks.append(v)
    try:
        import pwd

        n = pwd.getpwuid(os.getuid()).pw_name
        if n and len(n) >= 3:
            toks.append(n)
    except (ImportError, KeyError):
        pass
    return sorted(set(toks))


def privacy_scan(text: str, where: str, identifier_list: bool = False) -> list[str]:
    """Privacy findings in one return file. identifier_list=True (the gzipped DOI lists, derived only
    from public dblp records) skips the e-mail and local-identity checks: a DOI may contain '@' or a
    word that happens to equal the local user name."""
    errs = []
    for label, pat in _PRIV_PATTERNS:
        if identifier_list and label in ("e-mail address", "mailto parameter"):
            continue
        for m in pat.finditer(text):
            if label == "e-mail address" and m.group(0) in _ALLOWED_EMAILS:
                continue
            errs.append(f"{where}: {label} found ({m.group(0)[:20]}...)")
            break
    if identifier_list:
        return errs
    for user in _local_identity_tokens():
        if re.search(rf"[/\\]{re.escape(user)}([/\\]|$)|\b{re.escape(user)}@", text):
            errs.append(f"{where}: local user name appears in a path or address")
    host = socket.gethostname().split(".")[0]
    if len(host) >= 4 and host.lower() != "localhost" and re.search(rf"(?<![\w-]){re.escape(host)}(?![\w-])", text, re.I):
        errs.append(f"{where}: local host name appears")
    return errs


def write_return(wd: Path, name: str, obj: dict) -> Path:
    text = f"# Written by datasets/scripts ({obj.get('generator', '?')}). Do not hand-edit.\n" + dump_yaml(obj)
    errs = privacy_scan(text, name)
    if errs:
        raise Refused("refusing to write a return file that fails the privacy scan: " + "; ".join(errs))
    p = return_dir(wd) / name
    atomic_write(p, text.encode("utf-8"))
    log(f"wrote return/{RETURN_DIRNAME}/{name}")
    return p


def manifest_pins(path: Path = MANIFEST) -> dict:
    """Pinned facts the return set is checked against, read from the dataset manifest."""
    m = load_yaml(path)["datasets"]
    d, o = m["dblp"], m["orcid"]
    dblp_md5 = next(c["value"] for c in d["integrity"]["published_checksums"] if c["file"].endswith(".xml.gz"))
    orcid_c = next(c for c in o["integrity"]["published_checksums"] if c["file"].endswith("_summaries.tar.gz"))
    dtd = d["schema"]["dtd"]
    return {
        "dblp_snapshot_date": d["snapshot"]["snapshot_date"],
        "dblp_md5": dblp_md5,
        "dblp_bytes": d["size"]["expected"]["bytes"],
        "dtd_system_id": dtd["system_id"],
        "dtd_bytes": dtd["bytes"],
        "dtd_sha256": dtd["sha256"],
        "orcid_snapshot_date": o["snapshot"]["snapshot_date"],
        "orcid_archive": orcid_c["file"],
        "orcid_md5": orcid_c["value"],
        "orcid_bytes": o["size"]["expected"]["bytes"],
    }


# ---------------------------------------------------------------------------
# Streaming gzip with hashing of the compressed bytes
# ---------------------------------------------------------------------------

def gunzip_stream(fh, hashers, chunk: int = 1 << 22, max_out: int = 1 << 26):
    """Yield decompressed blocks of a (multi-member) gzip file; update hashers with compressed bytes."""
    d = zlib.decompressobj(wbits=31)
    seen = False
    while True:
        c = fh.read(chunk)
        if not c:
            break
        for h in hashers:
            h.update(c)
        buf = c
        while buf:
            if d.eof:
                if buf.strip(b"\0") == b"":
                    break
                d = zlib.decompressobj(wbits=31)
            out = d.decompress(buf, max_out)
            seen = True
            if out:
                yield out
            buf = d.unused_data if d.eof else d.unconsumed_tail
    if seen and not d.eof:
        raise Refused("truncated gzip stream (the download is incomplete or corrupt)")


class DropCacheReader:
    """Sequential reader of a large local file that tells the kernel to drop the pages already read.

    Streaming the 57 GB ORCID archive through the page cache fills the WSL VM's memory with clean
    cache pages. Linux can reclaim them, but the Windows host must back them. Dropping them
    (posix_fadvise DONTNEED) every `every` bytes keeps the VM footprint near the process RSS. A
    no-op where posix_fadvise does not exist. Only read() is provided (all gunzip_stream needs).
    """

    def __init__(self, fh, every: int = 1 << 28):
        self._fh, self._every, self._pos, self._dropped = fh, every, 0, 0
        self._advise = getattr(os, "posix_fadvise", None)
        if self._advise is not None:
            try:
                self._advise(fh.fileno(), 0, 0, os.POSIX_FADV_SEQUENTIAL)
            except (OSError, ValueError, io.UnsupportedOperation):
                self._advise = None

    def read(self, n: int = -1) -> bytes:
        b = self._fh.read(n)
        self._pos += len(b)
        if self._advise is not None and (self._pos - self._dropped >= self._every or not b):
            try:
                self._advise(self._fh.fileno(), 0, self._pos, os.POSIX_FADV_DONTNEED)
            except OSError:
                pass
            self._dropped = self._pos
        return b


def peak_rss_mib() -> float:
    """Peak resident set size of this process in MiB (ru_maxrss is KiB on Linux, bytes on macOS)."""
    import resource

    r = resource.getrusage(resource.RUSAGE_SELF).ru_maxrss
    return r / 1048576 if sys.platform == "darwin" else r / 1024


class GunzipReader(io.RawIOBase):
    """File-like view of gunzip_stream, for tarfile stream mode."""

    def __init__(self, fh, hashers):
        self._gen = gunzip_stream(fh, hashers)
        self._buf = b""
        self._pos = 0

    def readable(self):
        return True

    def read(self, n=-1):
        if self._pos >= len(self._buf):
            try:
                self._buf = next(self._gen)
            except StopIteration:
                return b""
            self._pos = 0
        if n is None or n < 0:
            n = len(self._buf) - self._pos
        out = self._buf[self._pos:self._pos + n]
        self._pos += len(out)
        return out


# ---------------------------------------------------------------------------
# dblp: streaming record scanner, count pass, extract pass
# ---------------------------------------------------------------------------

DBLP_START_RE = re.compile(rb"<(article|inproceedings|proceedings|book|incollection|phdthesis|mastersthesis|www|person|data)(?=[\s>])")
DBLP_HEADER_RE = re.compile(rb"(<\?xml[^>]*\?>\s*<!DOCTYPE[^>]*>)(?:\s*<!--.*?-->)*\s*(<dblp[^>]*>)", re.S)
KEY_RE = re.compile(rb'\skey="([^"]+)"')
PUBLTYPE_RE = re.compile(rb'\spubltype="([^"]+)"')
YEAR_RE = re.compile(rb"<year>(\d{4})</year>")
EE_RE = re.compile(rb"<ee(?:\s[^>]*)?>([^<]+)</ee>")
AUTHOR_RE = re.compile(rb"<author(?=[\s>])([^>]*)>")
ORCID_ATTR_RE = re.compile(rb'\borcid="([^"]+)"')
_XML_ENT = {"&amp;": "&", "&lt;": "<", "&gt;": ">", "&quot;": '"', "&apos;": "'"}


def _xml_unescape(s: str) -> str:
    return re.sub(r"&(amp|lt|gt|quot|apos);", lambda m: _XML_ENT[m.group(0)], s)


def dblp_scan(blocks, on_header, on_record):
    """Feed decompressed blocks; call on_header(header_bytes) once, then on_record(type, bytes).

    Records are the top-level elements named in the Hadoop configuration (recordElements). A record
    is the bytes from its start tag to the first matching end tag; dblp records never nest an
    element of their own name. Records may span any number of blocks.
    """
    it = iter(blocks)
    st = {"buf": b"", "pos": 0, "eof": False}

    def more():
        if st["pos"]:
            st["buf"], st["pos"] = st["buf"][st["pos"]:], 0
        try:
            st["buf"] += next(it)
        except StopIteration:
            st["eof"] = True

    while True:
        m = DBLP_HEADER_RE.match(st["buf"])
        if m:
            break
        if st["eof"] or len(st["buf"]) > (1 << 20):
            raise Refused("input does not start with the dblp XML prolog, DOCTYPE and <dblp> root")
        more()
    on_header(m.group(1) + b"\n" + m.group(2))
    st["pos"] = m.end()
    while True:
        buf, pos = st["buf"], st["pos"]
        m = DBLP_START_RE.search(buf, pos)
        if m:
            end_tag = b"</" + m.group(1) + b">"
            e = buf.find(end_tag, m.end())
            if e >= 0:
                stop = e + len(end_tag)
                on_record(m.group(1), buf[m.start():stop])
                st["pos"] = stop
                continue
            if st["eof"]:
                raise Refused("truncated dblp XML: a record has no end tag")
            st["pos"] = m.start()
            more()
            continue
        if st["eof"]:
            break
        st["pos"] = max(pos, len(buf) - 64)  # keep a tail that may hold a partial start tag
        more()


class DblpRecord:
    __slots__ = ("type", "key", "stream", "year", "publtype", "dois", "authors", "orcids", "bad_orcids")

    def __init__(self, rtype: bytes, rec: bytes):
        start_end = rec.find(b">")
        start = rec[:start_end]
        self.type = rtype.decode()
        km = KEY_RE.search(start)
        self.key = km.group(1).decode("latin-1") if km else ""
        parts = self.key.split("/")
        self.stream = f"{parts[0]}/{parts[1]}" if len(parts) >= 3 and parts[0] in ("journals", "conf") else None
        ym = YEAR_RE.search(rec)
        self.year = int(ym.group(1)) if ym else None
        pm = PUBLTYPE_RE.search(start)
        self.publtype = pm.group(1).decode("latin-1") if pm else None
        dois = []
        for em in EE_RE.finditer(rec):
            v = _xml_unescape(em.group(1).decode("latin-1")).strip()
            if sc._ascii_lower(v).startswith(sc._DOI_URL_PREFIXES):
                d = sc.doi_normalize(v)
                if d and d not in dois:
                    dois.append(d)
        self.dois = dois
        self.authors = 0
        self.orcids = []
        self.bad_orcids = 0
        for am in AUTHOR_RE.finditer(rec):
            self.authors += 1
            om = ORCID_ATTR_RE.search(am.group(1))
            if om:
                o = normalize_orcid(om.group(1).decode("latin-1"))
                if o:
                    self.orcids.append(o)
                else:
                    self.bad_orcids += 1

    @property
    def eligible(self) -> bool:
        return self.type.encode() in ELIGIBLE_TYPES and self.stream is not None


def _dblp_source(a, md5h, shah, size: int) -> dict:
    md5c = md5h.hexdigest()
    if md5c != a.published_md5:
        raise Refused(f"md5 of the dblp file is {md5c}, the published md5 is {a.published_md5}; re-run fetch-dblp.sh --full")
    return {
        "snapshot_id": f"dblp-{a.snapshot}",
        "url": a.source_url,
        "file": Path(a.input).name,
        "bytes": size,
        "md5_published": a.published_md5,
        "md5_computed": md5c,
        "sha256": shah.hexdigest(),
    }


def _years(s: str) -> tuple[int, int]:
    m = re.fullmatch(r"(\d{4})-(\d{4})", s or "")
    if not m or int(m.group(1)) > int(m.group(2)):
        raise Refused(f"--years must be YYYY-YYYY with start <= end, got {s!r}")
    return int(m.group(1)), int(m.group(2))


def _check_header(hdr: bytes, dtd: str) -> None:
    sid = sc.dblp_doctype_system_id(hdr.decode("latin-1"))
    if sid != dtd:
        raise Refused(f"DOCTYPE system ID is {sid!r}, the pinned DTD is {dtd!r}")


def cmd_dblp_count(a) -> int:
    wd = check_workdir(a.workdir)
    preflight(a.input)
    started = utcnow()
    y0, y1 = _years(a.years)
    stats: dict[str, dict] = {}
    hist: dict[tuple[str, int], list[int]] = {}
    totals = {"records": 0, "by_type": {}, "eligible_works_all_years": 0, "eligible_works_in_window": 0,
              "no_year": 0, "excluded_stream_works_in_window": 0, "other_prefix_records": 0}
    md5h, shah = hashlib.md5(), hashlib.sha256()

    def on_header(h):
        _check_header(h, a.dtd)

    def on_record(rtype, rec):
        totals["records"] += 1
        t = rtype.decode()
        totals["by_type"][t] = totals["by_type"].get(t, 0) + 1
        if rtype not in ELIGIBLE_TYPES:
            return
        r = DblpRecord(rtype, rec)
        if r.stream is None:
            totals["other_prefix_records"] += 1
            return
        totals["eligible_works_all_years"] += 1
        s = stats.setdefault(r.stream, {"all": 0, "win": 0, "doi": 0, "mentions": 0, "orcid": 0,
                                        "first": None, "last": None, "publtype": 0, "types": {}})
        s["all"] += 1
        if r.year is None:
            totals["no_year"] += 1
            return
        s["first"] = r.year if s["first"] is None else min(s["first"], r.year)
        s["last"] = r.year if s["last"] is None else max(s["last"], r.year)
        if not (y0 <= r.year <= y1):
            return
        totals["eligible_works_in_window"] += 1
        if r.stream in EXCLUDED_STREAMS:
            totals["excluded_stream_works_in_window"] += 1
        s["win"] += 1
        s["types"][r.type] = s["types"].get(r.type, 0) + 1
        s["doi"] += 1 if r.dois else 0
        s["mentions"] += r.authors
        s["orcid"] += len(r.orcids) + r.bad_orcids
        s["publtype"] += 1 if r.publtype else 0
        h = hist.setdefault((r.stream, r.year), [0, 0, 0, 0])
        h[0] += 1
        h[1] += 1 if r.dois else 0
        h[2] += r.authors
        h[3] += len(r.orcids) + r.bad_orcids

    size = Path(a.input).stat().st_size
    with open(a.input, "rb") as fh:
        dblp_scan(gunzip_stream(fh, [md5h, shah]), on_header, on_record)
    source = _dblp_source(a, md5h, shah, size)

    def share(n, d):
        return f"{(n / d):.4f}" if d else "0.0000"

    rows = sorted(((k, v) for k, v in stats.items() if v["win"] > 0), key=lambda kv: (-kv[1]["win"], kv[0]))
    head = "stream\texcluded\tworks_in_window\tarticle\tinproceedings\tworks_with_doi\tdoi_share\tauthor_mentions\tmentions_with_orcid\torcid_share\tfirst_year\tlast_year\tworks_all_years\twith_publtype"
    summary = [head] + [
        "\t".join(str(x) for x in (k, "yes" if k in EXCLUDED_STREAMS else "no", v["win"], v["types"].get("article", 0),
                                   v["types"].get("inproceedings", 0), v["doi"], share(v["doi"], v["win"]), v["mentions"],
                                   v["orcid"], share(v["orcid"], v["mentions"]), v["first"], v["last"], v["all"], v["publtype"]))
        for k, v in rows
    ]
    hist_lines = ["stream\tyear\tworks\tworks_with_doi\tauthor_mentions\tmentions_with_orcid"] + [
        f"{k[0]}\t{k[1]}\t{v[0]}\t{v[1]}\t{v[2]}\t{v[3]}" for k, v in sorted(hist.items())
    ]
    work = wd / "work" / "dblp-count"
    sum_sha = write_lines(work / "dblp-stream-summary.tsv", summary)
    hist_sha = write_lines(work / "dblp-stream-year.tsv", hist_lines)
    top = summary[: a.top + 1]
    top_sha = write_lines(return_dir(wd) / "dblp-stream-summary-top.tsv", top)
    obj = header("dblp-count", "datasets/scripts/subset-dblp.sh --count", {"years": {"start": y0, "end": y1}, "top": a.top,
                                                                             "record_types": [t.decode() for t in ELIGIBLE_TYPES],
                                                                             "excluded_streams": list(EXCLUDED_STREAMS)}, started)
    obj.update({
        "source": source,
        "dtd_system_id": a.dtd,
        "totals": totals,
        "streams_in_window": len(rows),
        "outputs": {
            "dblp-stream-summary-top.tsv": {"rows": len(top) - 1, "sha256": top_sha, "returned": True},
            "dblp-stream-summary.tsv": {"rows": len(summary) - 1, "sha256": sum_sha, "returned": False},
            "dblp-stream-year.tsv": {"rows": len(hist_lines) - 1, "sha256": hist_sha, "returned": False},
        },
    })
    write_return(wd, "dblp-count.yaml", obj)
    log(f"count: {totals['records']} records, {totals['eligible_works_in_window']} eligible works in {y0}-{y1}, {len(rows)} streams")
    log("next: choose venues-v50.txt and venues-v10.txt from return/subset-v2/dblp-stream-summary-top.tsv and get them approved")
    return 0


def read_venues(path: str) -> list[str]:
    out = []
    for v in read_list(Path(path)):
        if not STREAM_RE.match(v):
            raise Refused(f"{Path(path).name}: {v!r} is not a venue stream of the form journals/<x> or conf/<x>")
        if v in EXCLUDED_STREAMS:
            raise Refused(f"{Path(path).name}: {v} is excluded by {SUBSET_RULE} (arXiv preprints duplicate published papers)")
        if v not in out:
            out.append(v)
    if not out:
        raise Refused(f"{Path(path).name}: no venue streams")
    return sorted(out)


def cmd_dblp_extract(a) -> int:
    wd = check_workdir(a.workdir)
    preflight(a.input, a.v50, a.v10)
    started = utcnow()
    y0, y1 = _years(a.years)
    v50, v10 = read_venues(a.v50), read_venues(a.v10)
    not_nested = sorted(set(v10) - set(v50))
    if not_nested:
        raise Refused(f"V10 is not inside V50: {', '.join(not_nested[:10])}")
    s50, s10 = set(v50), set(v10)
    snap_dir = wd / "upload" / "dblp" / f"snapshot_date={a.snapshot}"
    outs = {lab: snap_dir / lab / f"dblp-{lab}.xml" for lab in LABELS}
    tmp = {lab: p.with_name(p.name + ".tmp") for lab, p in outs.items()}
    for p in tmp.values():
        p.parent.mkdir(parents=True, exist_ok=True)
    fhs = {lab: open(p, "wb") for lab, p in tmp.items()}
    hashes = {lab: hashlib.sha256() for lab in LABELS}
    sizes = {lab: 0 for lab in LABELS}
    acc = {lab: {"records": 0, "by_type": {}, "per_stream": {}, "with_doi": 0, "multi_doi": 0, "dois": set(),
                 "orcids": set(), "bad_orcids": 0, "keys": [], "mentions": 0, "mentions_orcid": 0,
                 "year_min": None, "year_max": None} for lab in LABELS}
    excl = {"no_year": 0, "excluded_streams": 0, "duplicate_keys": 0}
    seen_keys: set[str] = set()
    md5h, shah = hashlib.md5(), hashlib.sha256()

    def emit(lab, data):
        fhs[lab].write(data)
        hashes[lab].update(data)
        sizes[lab] += len(data)

    def on_header(h):
        _check_header(h, a.dtd)
        for lab in LABELS:
            emit(lab, h)

    def on_record(rtype, rec):
        if rtype not in ELIGIBLE_TYPES:
            return
        r = DblpRecord(rtype, rec)
        if r.stream is None or r.stream not in s50:
            if r.stream in EXCLUDED_STREAMS:
                excl["excluded_streams"] += 1
            return
        if r.year is None:
            excl["no_year"] += 1
            return
        if not (y0 <= r.year <= y1):
            return
        if r.key in seen_keys:
            excl["duplicate_keys"] += 1
            return
        seen_keys.add(r.key)
        for lab in LABELS:
            if lab == "subset-v2-10k" and r.stream not in s10:
                continue
            x = acc[lab]
            emit(lab, b"\n" + rec)
            x["records"] += 1
            x["by_type"][r.type] = x["by_type"].get(r.type, 0) + 1
            x["per_stream"][r.stream] = x["per_stream"].get(r.stream, 0) + 1
            x["with_doi"] += 1 if r.dois else 0
            x["multi_doi"] += 1 if len(r.dois) > 1 else 0
            x["dois"].update(r.dois)
            x["orcids"].update(r.orcids)
            x["bad_orcids"] += r.bad_orcids
            x["keys"].append(r.key)
            x["mentions"] += r.authors
            x["mentions_orcid"] += len(r.orcids) + r.bad_orcids
            x["year_min"] = r.year if x["year_min"] is None else min(x["year_min"], r.year)
            x["year_max"] = r.year if x["year_max"] is None else max(x["year_max"], r.year)

    size = Path(a.input).stat().st_size
    try:
        with open(a.input, "rb") as fh:
            dblp_scan(gunzip_stream(fh, [md5h, shah]), on_header, on_record)
        for lab in LABELS:
            emit(lab, b"\n</dblp>\n")
    finally:
        for f in fhs.values():
            f.close()
    try:
        source = _dblp_source(a, md5h, shah, size)
    except Refused:
        for p in tmp.values():
            p.unlink(missing_ok=True)
        raise
    keys50 = set(acc["subset-v2-50k"]["keys"])
    keys_nested = all(k in keys50 for k in acc["subset-v2-10k"]["keys"])
    if not keys_nested:
        raise Refused("internal error: a 10K record is not in the 50K output")
    for lab in LABELS:
        os.replace(tmp[lab], outs[lab])
    work = wd / "work" / "dblp-extract"
    tiers = {}
    warnings = []
    for lab in LABELS:
        x = acc[lab]
        dois = sorted(x["dois"])
        orcids = sorted(x["orcids"])
        doi_sha = write_lines(work / f"{lab}.dois.txt", dois)
        orc_sha = write_lines(work / f"{lab}.dblp-orcids.txt", orcids)
        key_sha = write_lines(work / f"{lab}.keys.txt", x["keys"])
        atomic_write(return_dir(wd) / "request-lists" / f"dois-{lab}.txt.gz", gz_deterministic(lines_bytes(dois)))
        lo, hi = TARGETS[lab]
        if not (lo <= x["records"] <= hi):
            warnings.append(f"{lab}: {x['records']} records is outside the planning range {lo}-{hi}")
        empty = sorted(s for s in (v50 if lab == "subset-v2-50k" else v10) if s not in x["per_stream"])
        tiers[lab] = {
            "object": f"dblp/snapshot_date={a.snapshot}/{lab}/dblp-{lab}.xml",
            "records": x["records"],
            "bytes": sizes[lab],
            "sha256": hashes[lab].hexdigest(),
            "records_by_type": dict(sorted(x["by_type"].items())),
            "records_per_stream": dict(sorted(x["per_stream"].items())),
            "empty_streams": empty,
            "year_min": x["year_min"],
            "year_max": x["year_max"],
            "author_mentions": x["mentions"],
            "mentions_with_orcid": x["mentions_orcid"],
            "records_with_doi": x["with_doi"],
            "records_with_multiple_dois": x["multi_doi"],
            "doi_count": len(dois),
            "doi_list_sha256": doi_sha,
            "doi_list_returned": f"request-lists/dois-{lab}.txt.gz",
            "dblp_orcid_count": len(orcids),
            "dblp_orcid_list_sha256": orc_sha,
            "invalid_orcid_attributes": x["bad_orcids"],
            "keys_list_sha256": key_sha,
        }
    vsha50 = write_lines(return_dir(wd) / "venues-v50.txt", v50)
    vsha10 = write_lines(return_dir(wd) / "venues-v10.txt", v10)
    obj = header("dblp-extract", "datasets/scripts/subset-dblp.sh --extract", {
        "rule": SUBSET_RULE,
        "years": {"start": y0, "end": y1},
        "record_types": [t.decode() for t in ELIGIBLE_TYPES],
        "excluded_streams": list(EXCLUDED_STREAMS),
        "venues_v50_sha256": vsha50,
        "venues_v10_sha256": vsha10,
        "venues_v50_count": len(v50),
        "venues_v10_count": len(v10),
    }, started)
    obj.update({
        "source": source,
        "dtd_system_id": a.dtd,
        "rule": SUBSET_RULE,
        "rule_text": f"Keep article and inproceedings records whose key is under an approved journals/<x> or conf/<x> stream and whose year is in the window; {', '.join(EXCLUDED_STREAMS)} is always excluded; each record is copied byte for byte with the release prolog and DOCTYPE into one uncompressed XML file; records without a year are excluded and counted; a key seen twice is kept once.",
        "venues": {"v50": v50, "v10": v10},
        "nested_check": {"v10_streams_subset_of_v50": True, "v10_records_subset_of_v50": keys_nested},
        "excluded": excl,
        "warnings": warnings,
        "tiers": tiers,
    })
    write_return(wd, "dblp-extract.yaml", obj)
    for w in warnings:
        log(f"WARNING {w}")
    for lab in LABELS:
        log(f"{lab}: {tiers[lab]['records']} records, {tiers[lab]['doi_count']} DOIs, {tiers[lab]['dblp_orcid_count']} dblp ORCID iDs")
    return 0


# ---------------------------------------------------------------------------
# HTTP engine for the DOI- and ID-driven API subsets
# ---------------------------------------------------------------------------

DEFAULT_BASE = {"crossref": "https://api.crossref.org", "openalex": "https://api.openalex.org"}
ENTITY_PLURAL = {"A": "authors", "I": "institutions", "S": "sources", "T": "topics"}
ENTITY_SETS = ("authors", "institutions", "sources", "topics")
OA_ID_RE = re.compile(r"^(?:https://openalex\.org/)?([WAISTKPFG][0-9]+)$", re.I | re.ASCII)
BATCH_DOI_RE = re.compile(r"^10\.[0-9]+/[a-z0-9._/()\-:;]+$", re.ASCII)


def check_base(base: str, source: str) -> str:
    if base == DEFAULT_BASE[source] or re.fullmatch(r"http://127\.0\.0\.1:[0-9]{1,5}", base):
        return base
    raise Refused(f"--api-base must be {DEFAULT_BASE[source]} (or a 127.0.0.1 loopback stub in tests)")


class _SameHostRedirect(urllib.request.HTTPRedirectHandler):
    max_redirections = 3

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        old = urllib.parse.urlsplit(req.full_url)
        new = urllib.parse.urlsplit(urllib.parse.urljoin(req.full_url, newurl))
        if (old.scheme, old.netloc) != (new.scheme, new.netloc):
            raise urllib.error.HTTPError(req.full_url, code, "cross-host redirect refused", headers, fp)
        return super().redirect_request(req, fp, code, msg, headers, urllib.parse.urlunsplit(new))


class RateLimiter:
    def __init__(self, rate: float):
        self.interval = 1.0 / rate
        self.next = 0.0
        self.lock = threading.Lock()

    def wait(self):
        with self.lock:
            now = time.monotonic()
            t = max(now, self.next)
            self.next = t + self.interval
        d = t - time.monotonic()
        if d > 0:
            time.sleep(d)

    def pause_until(self, t: float):
        with self.lock:
            self.next = max(self.next, t)

    def lower(self, rate: float):
        with self.lock:
            self.interval = max(self.interval, 1.0 / rate)


class Http:
    def __init__(self, base: str, rate: float, headers: dict, cap: int, timeout: float, max_time: float):
        handlers = [_SameHostRedirect()]
        if base.startswith("http://127.0.0.1:"):
            handlers.append(urllib.request.ProxyHandler({}))
        self.opener = urllib.request.build_opener(*handlers)
        self.limiter = RateLimiter(rate)
        self.headers = dict(headers)
        self.cap = cap
        self.timeout = timeout
        self.max_time = max_time

    def get(self, url: str, cap: int | None = None):
        """Return (status or None for a network error, body bytes or None, headers or {})."""
        cap = cap or self.cap
        self.limiter.wait()
        req = urllib.request.Request(url, headers=self.headers)
        try:
            with self.opener.open(req, timeout=self.timeout) as r:
                cl = r.headers.get("Content-Length")
                if cl and cl.isdigit() and int(cl) > cap:
                    return ("cap", None, dict(r.headers))
                deadline = time.monotonic() + self.max_time
                parts, n = [], 0
                while True:
                    b = r.read(65536)
                    if not b:
                        break
                    n += len(b)
                    if n > cap:
                        return ("cap", None, dict(r.headers))
                    if time.monotonic() > deadline:
                        return (None, None, {})
                    parts.append(b)
                return (r.status, b"".join(parts), dict(r.headers))
        except urllib.error.HTTPError as e:
            try:
                e.read(65536)
            except Exception:
                pass
            return (e.code, None, dict(e.headers or {}))
        except (urllib.error.URLError, TimeoutError, ConnectionError, OSError, ValueError):
            return (None, None, {})
        except Exception:  # http.client.HTTPException and friends
            return (None, None, {})


def _retry_after(hdrs: dict) -> float | None:
    for k, v in hdrs.items():
        if k.lower() == "retry-after" and str(v).strip().isdigit():
            return min(300.0, float(v))
    return None


def _rate_header(hdrs: dict) -> float | None:
    lim = itv = None
    for k, v in hdrs.items():
        if k.lower() == "x-rate-limit-limit" and str(v).isdigit():
            lim = int(v)
        if k.lower() == "x-rate-limit-interval":
            m = re.fullmatch(r"(\d+)s", str(v).strip())
            itv = int(m.group(1)) if m else None
    if lim and itv:
        return max(0.5, 0.8 * lim / itv)
    return None


def oa_short_id(v) -> str | None:
    m = OA_ID_RE.match(str(v or "").strip())
    return m.group(1).upper() if m else None


def openalex_refs(work: dict) -> dict[str, set]:
    refs = {e: set() for e in ENTITY_SETS}
    for au in work.get("authorships") or []:
        if not isinstance(au, dict):
            continue
        i = oa_short_id((au.get("author") or {}).get("id"))
        if i and i.startswith("A"):
            refs["authors"].add(i)
        for inst in au.get("institutions") or []:
            i = oa_short_id((inst or {}).get("id"))
            if i and i.startswith("I"):
                refs["institutions"].add(i)
    locs = [work.get("primary_location"), work.get("best_oa_location")] + list(work.get("locations") or [])
    for loc in locs:
        i = oa_short_id(((loc or {}).get("source") or {}).get("id"))
        if i and i.startswith("S"):
            refs["sources"].add(i)
    for t in [work.get("primary_topic")] + list(work.get("topics") or []):
        i = oa_short_id((t or {}).get("id"))
        if i and i.startswith("T"):
            refs["topics"].add(i)
    return refs


def iter_jsonl(paths):
    for p in paths:
        with open(p, "rb") as fh:
            for raw in fh:
                if raw.strip():
                    yield raw, json.loads(raw)


def entity_dirs(wd: Path, dataset: str, label: str, entity: str, snapshot: str | None = None) -> tuple[str, Path]:
    base = wd / "upload" / dataset
    cands = sorted(base.glob(f"snapshot_date=*/{label}/{entity}")) if base.is_dir() else []
    if snapshot:
        cands = [c for c in cands if c.parent.parent.name == f"snapshot_date={snapshot}"]
    if len(cands) != 1:
        raise Refused(f"expected exactly one upload/{dataset}/snapshot_date=*/{label}/{entity}/ directory, found {len(cands)}")
    return cands[0].parent.parent.name.split("=", 1)[1], cands[0]


class BulkJob:
    """Resumable, bounded, rate-limited fetch of one entity set; per-item cache under work/bulk/."""

    def __init__(self, a, wd: Path, source: str, entity: str, keys: list[str], http: Http, state_dir: Path, base: str):
        self.a, self.wd, self.source, self.entity, self.keys, self.http = a, wd, source, entity, keys, http
        self.http_base = base
        self.items = state_dir / "items" / entity
        self.items.mkdir(parents=True, exist_ok=True)
        self.attempts_log = state_dir / f"attempts-{entity}.jsonl"
        self.lock = threading.Lock()
        self.stop = threading.Event()
        self.consecutive_failures = 0
        self.done = 0

    def fname(self, key: str) -> str:
        return sc.doi_cache_key(key) if self.entity == "works" else key

    def cached(self, key: str) -> str | None:
        f = self.fname(key)
        if (self.items / f"{f}.json").exists():
            return "200"
        if (self.items / f"{f}.404").exists():
            return "404"
        return None

    def record(self, key: str, status, attempt: int, route: str):
        line = json.dumps({"k": key, "s": status if status is not None else "net", "a": attempt, "r": route, "t": utcnow()})
        with self.lock:
            with open(self.attempts_log, "a", encoding="utf-8") as fh:
                fh.write(line + "\n")

    def single_url(self, key: str) -> str:
        b = self.http_base
        if self.source == "crossref":
            u = f"{b}/works/{sc.doi_url_quote(key, keep_slash=False)}"
            contact = os.environ.get("SCHOLARCHAIN_CONTACT_EMAIL", "")
            return u + ("?" + urllib.parse.urlencode({"mailto": contact}) if contact else "")
        if self.entity == "works":
            return f"{b}/works/doi:{sc.doi_url_quote(key, keep_slash=True)}"
        return f"{b}/{ENTITY_PLURAL[key[0]]}/{key}"

    def accept(self, key: str, body: bytes) -> bool:
        try:
            obj = json.loads(body)
        except (ValueError, UnicodeDecodeError):
            return False
        if self.source == "crossref":
            ok = isinstance(obj, dict) and obj.get("status") == "ok" and isinstance(obj.get("message"), dict) and obj["message"].get("DOI")
        else:
            ok = isinstance(obj, dict) and oa_short_id(obj.get("id")) is not None
        if ok:
            atomic_write(self.items / f"{self.fname(key)}.json", body)
        return bool(ok)

    def fetch_single(self, key: str):
        if self.stop.is_set():
            return
        url = self.single_url(key)
        for attempt in range(1, self.a.max_retries + 2):
            status, body, hdrs = self.http.get(url)
            self.record(key, status, attempt, "single")
            lowered = _rate_header(hdrs)
            if lowered and lowered < 1.0 / self.http.limiter.interval:
                self.http.limiter.lower(lowered)
            if status == 200 and body is not None and self.accept(key, body):
                self._ok()
                return
            if status == 404:
                atomic_write(self.items / f"{self.fname(key)}.404", b"")
                self._ok()
                return
            transient = status is None or status in (200, 429, 500, 502, 503, 504)
            if not transient or attempt > self.a.max_retries:
                self._fail()
                return
            ra = _retry_after(hdrs)
            wait = ra if ra is not None else min(60.0, 2.0 ** attempt) + random.random()
            if status == 429:
                self.http.limiter.pause_until(time.monotonic() + wait)
            time.sleep(wait if not self.a.fast_retry else 0.05)

    def fetch_batch(self, keys: list[str]) -> list[str]:
        """One OR-filter request for up to 50 keys. Returns the keys that need a single lookup."""
        if self.stop.is_set():
            return []
        if self.entity == "works":
            field, vals = "doi", [f"https://doi.org/{k}" for k in keys]
        else:
            field, vals = "openalex", keys  # UNVERIFIED filter name for entity ID lists
        flt = field + ":" + "|".join(vals)
        url = f"{self.http_base}/{'works' if self.entity == 'works' else ENTITY_PLURAL[keys[0][0]]}?" + \
            urllib.parse.urlencode({"filter": flt, "per-page": "100"}, safe=":/|")
        for attempt in range(1, self.a.max_retries + 2):
            status, body, hdrs = self.http.get(url, cap=self.a.batch_cap)
            self.record("|".join(keys)[:64] + ("..." if len(keys) > 1 else ""), status, attempt, "batch")
            if status == 200 and body is not None:
                try:
                    obj = json.loads(body)
                    results = obj["results"]
                    count = int(obj["meta"]["count"])
                except (ValueError, KeyError, TypeError):
                    results, count = None, 0
                if results is None or count > len(results):
                    return list(keys)
                found = set()
                want = set(keys)
                for res in results:
                    k = sc.doi_normalize(str(res.get("doi") or "")) if self.entity == "works" else oa_short_id(res.get("id"))
                    if k in want and k not in found and self.accept(k, json.dumps(res, ensure_ascii=False).encode("utf-8")):
                        found.add(k)
                with self.lock:
                    self.done += len(found)
                return [k for k in keys if k not in found]
            transient = status is None or status in (429, 500, 502, 503, 504)
            if not transient or attempt > self.a.max_retries:
                return list(keys)
            ra = _retry_after(hdrs)
            wait = ra if ra is not None else min(60.0, 2.0 ** attempt) + random.random()
            if status == 429:
                self.http.limiter.pause_until(time.monotonic() + wait)
            time.sleep(wait if not self.a.fast_retry else 0.05)
        return list(keys)

    def _ok(self):
        with self.lock:
            self.consecutive_failures = 0
            self.done += 1
            if self.done % 500 == 0:
                log(f"{self.source} {self.entity}: {self.done} done")

    def _fail(self):
        with self.lock:
            self.consecutive_failures += 1
            if self.consecutive_failures >= self.a.circuit_breaker:
                if not self.stop.is_set():
                    log(f"stopping: {self.consecutive_failures} consecutive failures (re-run later to resume)")
                self.stop.set()

    def run(self, batch: bool):
        pending = [k for k in self.keys if self.cached(k) is None]
        log(f"{self.source} {self.entity}: {len(self.keys)} requested, {len(self.keys) - len(pending)} cached, {len(pending)} to fetch")
        with concurrent.futures.ThreadPoolExecutor(max_workers=self.a.concurrency) as ex:
            singles = pending
            if batch and pending:
                eligible = [k for k in pending if self.entity != "works" or BATCH_DOI_RE.match(k)]
                es = set(eligible)
                singles = [k for k in pending if k not in es]
                groups = {}
                for k in eligible:
                    groups.setdefault(k[0] if self.entity != "works" else "W", []).append(k)
                chunks = [g[i:i + 50] for g in groups.values() for i in range(0, len(g), 50)]
                for rest in ex.map(self.fetch_batch, chunks):
                    singles.extend(rest)
            list(ex.map(self.fetch_single, sorted(set(singles))))


def _load_attempts(path: Path) -> dict:
    agg = {"requests": 0, "status": {}, "retries": 0, "batch_requests": 0, "per_key": {}}
    if not path.exists():
        return agg
    for ln in path.read_text(encoding="utf-8").splitlines():
        try:
            r = json.loads(ln)
        except ValueError:
            continue
        agg["requests"] += 1
        s = str(r["s"])
        agg["status"][s] = agg["status"].get(s, 0) + 1
        if r["a"] > 1:
            agg["retries"] += 1
        if r["r"] == "batch":
            agg["batch_requests"] += 1
        else:
            pk = agg["per_key"].setdefault(r["k"], [0, ""])
            pk[0] += 1
            pk[1] = r["t"]
    return agg


def _attempt_window(paths) -> tuple[int, str | None, str | None]:
    """(requests, first request time, last request time) over the attempts logs of one bulk job."""
    n, lo, hi = 0, None, None
    for p in paths:
        if not p.exists():
            continue
        with open(p, encoding="utf-8") as fh:
            for ln in fh:
                try:
                    t = json.loads(ln)["t"]
                except (ValueError, KeyError, TypeError):
                    continue
                n += 1
                lo = t if lo is None or t < lo else lo
                hi = t if hi is None or t > hi else hi
    return n, lo, hi


BULK_SNAPSHOT_RULE = ("snapshot_date is the UTC date on which this job first started (work/bulk/<source>/<label>/state.json; "
                      "the OpenAlex entities take the date of their works). It never changes when the job is resumed or "
                      "re-assembled: responses cached by an earlier run are reused without a request, and "
                      "requests_this_run counts only the requests this run sent. first_request_at_utc and "
                      "last_request_at_utc span every request of the job, from its attempts logs. parameters describe "
                      "this run; request_runs lists every run that sent requests, with its own settings.")
RUN_PARAM_KEYS = ("pool", "concurrency", "rate_per_second", "batch_filter", "entity_batch_filter", "max_retries")


def _legacy_request_runs(meta_yaml: Path, state: dict, requests: int) -> list[dict]:
    """One request_runs entry for the runs of a job that predate per-run logging (state.json without
    request_runs). Its requests are every request in the attempts logs so far. Its parameters come
    from the copy of the last return file under meta/ when there is one; otherwise they are null."""
    if requests <= 0:
        return []
    earlier = max(1, int(state.get("runs", 1)) - 1)  # this run has already been counted
    entry = {"runs": [1, earlier], "started_at_utc": state.get("first_started_at_utc"),
             "ended_at_utc": state.get("last_ended_at_utc"), "requests": requests, "outcome": "unknown",
             "script_commit": None, "parameters": None,
             "note": f"Runs 1-{earlier} predate per-run logging and no return file of theirs was found; their settings are not recorded."}
    try:
        y = load_yaml(meta_yaml) if meta_yaml.is_file() else None
    except Exception:  # an unreadable copy leaves the parameters unrecorded
        y = None
    if isinstance(y, dict) and y.get("kind") == "bulk-retrieval" and isinstance(y.get("parameters"), dict):
        entry["script_commit"] = y.get("script_commit")
        entry["parameters"] = {k: y["parameters"].get(k) for k in RUN_PARAM_KEYS}
        rec = y.get("runs")
        if rec == earlier == 1:
            entry["note"] = "Run 1 predates per-run logging. parameters are the settings its return file recorded."
        else:
            entry["note"] = (f"Runs 1-{earlier} predate per-run logging. parameters are the settings that the return file "
                             f"of run {rec} recorded; the other runs of this job may have used other settings (not logged).")
    return [entry]


def _strip_abstract(source: str, obj: dict, keep: bool) -> bool:
    f = "abstract" if source == "crossref" else "abstract_inverted_index"
    if not keep and f in obj:
        obj.pop(f)
        return True
    return False


def assemble(job: BulkJob, out_dir: Path, meta_dir: Path, keep_abstracts: bool, batch_records: int,
             accept_failures: bool, invalid: int) -> dict:
    ent = job.entity
    for old in out_dir.glob(f"{ent}-*.jsonl"):
        old.unlink()
    out_dir.mkdir(parents=True, exist_ok=True)
    meta_dir.mkdir(parents=True, exist_ok=True)
    agg = _load_attempts(job.attempts_log)
    seen: dict[str, tuple[str, int]] = {}
    index, status_rows, failed = [], [], []
    batches, cur, cur_name, cur_n, cur_h, cur_b = [], None, "", 0, None, 0
    n_ok = n_404 = abstracts = dup = mismatch = written = 0

    def close():
        if cur is not None:
            cur.close()
            batches.append({"name": cur_name, "records": cur_n, "bytes": cur_b, "sha256": cur_h.hexdigest()})

    for k in job.keys:
        st = job.cached(k)
        attempts, last = agg["per_key"].get(k, [0, ""])
        if st == "200":
            n_ok += 1
            raw = json.loads((job.items / f"{job.fname(k)}.json").read_bytes())
            obj = raw["message"] if job.source == "crossref" else raw
            abstracts += 1 if _strip_abstract(job.source, obj, keep_abstracts) else 0
            oid = sc.doi_normalize(str(obj.get("DOI", ""))) if job.source == "crossref" else oa_short_id(obj.get("id"))
            if ent == "works" and job.source == "crossref" and oid != k:
                mismatch += 1
            if ent != "works" and oid != k:
                mismatch += 1
            if oid in seen:
                dup += 1
                index.append(f"{k}\t{seen[oid][0]}\t{seen[oid][1]}")
            else:
                line = (json.dumps(obj, ensure_ascii=False, sort_keys=True) + "\n").encode("utf-8")
                if len(line) > BATCH_MAX_BYTES:
                    raise Refused(f"{ent} {k}: one record is {len(line)} bytes, above the {BATCH_MAX_BYTES}-byte file cap")
                if cur is None or cur_n >= batch_records or cur_b + len(line) > BATCH_MAX_BYTES:
                    close()
                    cur_name = f"{ent}-{len(batches):05d}.jsonl"
                    cur = open(out_dir / cur_name, "wb")
                    cur_n, cur_h, cur_b = 0, hashlib.sha256(), 0
                cur.write(line)
                cur_h.update(line)
                cur_b += len(line)
                cur_n += 1
                written += 1
                seen[oid] = (cur_name, cur_n)
                index.append(f"{k}\t{cur_name}\t{cur_n}")
            status_rows.append(f"{k}\t200\t{attempts}\t{last}")
        elif st == "404":
            n_404 += 1
            status_rows.append(f"{k}\t404\t{attempts}\t{last}")
        else:
            failed.append(k)
            status_rows.append(f"{k}\tfailed\t{attempts}\t{last}")
    close()
    if len(batches) > MAX_BATCH_FILES_PER_ENTITY:
        log(f"WARNING {ent}: {len(batches)} JSONL files exceed {MAX_BATCH_FILES_PER_ENTITY}; validate-return will refuse this return set")
    if failed and not accept_failures:
        raise Refused(f"{ent}: {len(failed)} keys failed after retries; re-run to resume, or pass --accept-failures to record them")
    req_sha = write_lines(meta_dir / f"requests-{ent}.txt", job.keys)
    st_sha = write_lines(meta_dir / f"status-{ent}.tsv", ["key\tstatus\tattempts\tlast_attempt_utc"] + status_rows)
    ix_sha = write_lines(meta_dir / f"index-{ent}.tsv", ["key\tbatch\tline"] + index)
    s = agg["status"]
    return {
        "requested": len(job.keys),
        "invalid_skipped": invalid,
        "ok": n_ok,
        "not_found": n_404,
        "failed": len(failed),
        "failed_keys_sha256": sha256_bytes(lines_bytes(failed)) if failed else None,
        "http": {
            "requests": agg["requests"],
            "status_200": s.get("200", 0),
            "status_404": s.get("404", 0),
            "status_429": s.get("429", 0),
            "status_5xx": sum(v for k2, v in s.items() if k2.isdigit() and k2.startswith("5")),
            "status_other": sum(v for k2, v in s.items() if k2 not in ("200", "404", "429", "net") and not k2.startswith("5")),
            "network_errors": s.get("net", 0),
            "retries": agg["retries"],
            "batch_requests": agg["batch_requests"],
        },
        "records_written": written,
        "duplicate_ids_merged": dup,
        "identity_mismatches": mismatch,
        "abstracts_removed": abstracts,
        "requests_list_sha256": req_sha,
        "status_tsv_sha256": st_sha,
        "index_tsv_sha256": ix_sha,
        "batches": batches,
    }


def cmd_bulk_fetch(a) -> int:
    wd = check_workdir(a.workdir)
    preflight(a.requests)
    label = check_label(a.label)
    if not a.confirmed:
        raise Refused("bulk transfers need --confirm-bulk")
    source = "crossref" if a.source == "crossref" else "openalex"
    base = check_base(a.api_base or DEFAULT_BASE[source], source)
    contact = os.environ.get("SCHOLARCHAIN_CONTACT_EMAIL", "")
    key = os.environ.get("SCHOLARCHAIN_OPENALEX_API_KEY", "")
    if source == "crossref":
        pool = "polite" if contact else "public"
        max_conc, max_rate = (3, 10.0) if contact else (1, 5.0)
        conc = a.concurrency or max_conc
        rate = a.rate or (8.0 if contact else 4.0)
        if a.batch or a.entity_batch:
            raise Refused("Crossref has no batch mode here; one request per DOI")
    else:
        pool = "keyed" if key else "keyless"
        max_conc, max_rate = 3, (30.0 if key else 10.0)
        conc = a.concurrency or 3
        rate = a.rate or (20.0 if key else 8.0)
        if (a.batch or a.entity_batch) and not key:
            raise Refused("the OpenAlex batch filter costs list-request budget; it needs SCHOLARCHAIN_OPENALEX_API_KEY")
    if not (1 <= conc <= max_conc):
        raise Refused(f"--concurrency must be within 1..{max_conc} for the {source} {pool} pool")
    if not (0 < rate <= max_rate):
        raise Refused(f"--rate must be within (0, {max_rate}] requests/s for the {source} {pool} pool")
    a.concurrency = conc
    headers = {"User-Agent": USER_AGENT, "Accept": "application/json"}
    if source == "openalex" and key:
        headers["Authorization"] = f"Bearer {key}"
    http = Http(base, rate, headers, cap=a.item_cap, timeout=a.timeout, max_time=a.max_time)
    state_dir = wd / "work" / "bulk" / a.source / label
    state_dir.mkdir(parents=True, exist_ok=True)
    state_p = state_dir / "state.json"
    state = json.loads(state_p.read_text()) if state_p.exists() else {}
    if a.snapshot_date:
        check_date(a.snapshot_date, "--snapshot-date")
        if state.get("snapshot_date") and state["snapshot_date"] != a.snapshot_date:
            raise Refused(f"this job started with snapshot_date {state['snapshot_date']}; it cannot change mid-job")
    default_snap = utcdate()
    if a.source == "openalex-entities":
        # Entities belong to the works' snapshot, even when fetched on a later day.
        default_snap = entity_dirs(wd, "openalex", label, "works")[0]
    state.setdefault("snapshot_date", a.snapshot_date or default_snap)
    state.setdefault("first_started_at_utc", utcnow())
    state["runs"] = state.get("runs", 0) + 1
    atomic_write(state_p, json.dumps(state, sort_keys=True).encode())
    snap = state["snapshot_date"]

    # Request keys.
    entity_keys: dict[str, list[str]] = {}
    invalid: dict[str, int] = {}
    if a.source in ("crossref", "openalex-works"):
        raw = read_list(Path(a.requests))
        good = sorted({d for d in (sc.doi_normalize(x) for x in raw) if d})
        invalid["works"] = sum(1 for x in raw if sc.doi_normalize(x) is None)
        entity_keys["works"] = good
    else:
        wsnap, wdir = entity_dirs(wd, "openalex", label, "works")
        if wsnap != snap:
            raise Refused(f"the works were retrieved under snapshot_date={wsnap}; run the entity job with --snapshot-date {wsnap}")
        refs = {e: set() for e in ENTITY_SETS}
        for _, obj in iter_jsonl(sorted(wdir.glob("works-*.jsonl"))):
            for e, ids in openalex_refs(obj).items():
                refs[e].update(ids)
        for e in ENTITY_SETS:
            entity_keys[e] = sorted(refs[e])
            invalid[e] = 0
    total = sum(len(v) for v in entity_keys.values())
    if total > a.max_requests:
        raise Refused(f"{total} keys exceed --max-requests {a.max_requests}")
    log(f"{a.source} {label}: {total} keys, pool {pool}, concurrency {conc}, {rate} requests/s, snapshot_date {snap}")
    dataset = source
    prefix = wd / "upload" / dataset / f"snapshot_date={snap}" / label
    kind_name = {"crossref": "crossref-retrieval", "openalex-works": "openalex-works-retrieval",
                 "openalex-entities": "openalex-entities-retrieval"}[a.source]
    attempt_logs = [state_dir / f"attempts-{ent}.jsonl" for ent in entity_keys]
    requests_before = _attempt_window(attempt_logs)[0]
    if "request_runs" not in state:
        # A job started before per-run logging: summarise its earlier runs once, from the copy of
        # the last return file under meta/ (read before this run overwrites it).
        state["request_runs"] = _legacy_request_runs(prefix / "meta" / f"{kind_name}.yaml", state, requests_before)
        atomic_write(state_p, json.dumps(state, sort_keys=True).encode())
    run_started = utcnow()
    run_params = {"pool": pool, "concurrency": conc, "rate_per_second": rate, "batch_filter": bool(a.batch),
                  "entity_batch_filter": bool(a.entity_batch), "max_retries": a.max_retries}
    results = {}
    outcome = "stopped"
    try:
        for ent, keys in entity_keys.items():
            job = BulkJob(a, wd, source, ent, keys, http, state_dir, base)
            try:
                job.run(batch=(a.batch if ent == "works" else a.entity_batch))
            except KeyboardInterrupt:
                outcome = "interrupted"
                log("interrupted; cached items are kept, re-run to resume")
                return 130
            results[ent] = assemble(job, prefix / ent, prefix / "meta", a.keep_abstracts, a.batch_records,
                                    a.accept_failures, invalid[ent])
        outcome = "complete"
    finally:
        # Every run that sent requests is logged with its settings, whatever its outcome, so a later
        # re-run that only re-assembles from the cache cannot misstate how the data was retrieved.
        sent = _attempt_window(attempt_logs)[0] - requests_before
        if sent > 0:
            state["request_runs"].append({"runs": [state["runs"], state["runs"]], "started_at_utc": run_started,
                                          "ended_at_utc": utcnow(), "requests": sent, "outcome": outcome,
                                          "script_commit": git_state()[0], "parameters": run_params})
        if outcome == "complete":
            state["last_ended_at_utc"] = utcnow()
        atomic_write(state_p, json.dumps(state, sort_keys=True).encode())
    requests_total, first_req, last_req = _attempt_window(attempt_logs)
    obj = header("bulk-retrieval", f"datasets/scripts/fetch-{source}.sh --bulk", {
        "source": a.source, "label": label, "pool": pool, "concurrency": conc, "rate_per_second": rate,
        "batch_filter": bool(a.batch), "entity_batch_filter": bool(a.entity_batch), "max_retries": a.max_retries,
        "batch_records": a.batch_records, "keep_abstracts": bool(a.keep_abstracts),
        "accept_failures": bool(a.accept_failures),
    }, state["first_started_at_utc"])
    obj.update({
        "dataset": dataset,
        "label": label,
        "snapshot_date": snap,
        "api_base": base if not base.startswith("http://127.0.0.1") else "loopback-test-stub",
        "contact_address_recorded": False,
        "runs": state["runs"],
        "retrieval": {
            "first_request_at_utc": first_req,
            "last_request_at_utc": last_req,
            "requests_total": requests_total,
            "requests_this_run": requests_total - requests_before,
            "request_runs": state["request_runs"],
            "snapshot_date_rule": BULK_SNAPSHOT_RULE,
        },
        "abstract_policy": "kept" if a.keep_abstracts else ABSTRACT_RULE,
        "prefix": f"{dataset}/snapshot_date={snap}/{label}/",
        "entities": results,
    })
    text_name = f"{kind_name}-{label}.yaml"
    p = write_return(wd, text_name, obj)
    atomic_write(prefix / "meta" / f"{kind_name}.yaml", p.read_bytes())
    for ent, r in results.items():
        log(f"{ent}: requested {r['requested']}, ok {r['ok']}, 404 {r['not_found']}, failed {r['failed']}, written {r['records_written']}")
    log(f"this run sent {requests_total - requests_before} requests; snapshot_date stays {snap} (the job's first UTC date)")
    return 0


# ---------------------------------------------------------------------------
# 50K -> 10K filter
# ---------------------------------------------------------------------------

def _read_index(meta: Path, ent: str) -> dict[str, tuple[str, int]]:
    out = {}
    lines = (meta / f"index-{ent}.tsv").read_text(encoding="utf-8").splitlines()[1:]
    for ln in lines:
        k, b, n = ln.split("\t")
        out[k] = (b, int(n))
    return out


def _filter_entity(src_dir: Path, src_meta: Path, dst_dir: Path, dst_meta: Path, ent: str, want: list[str],
                   batch_records: int) -> dict:
    index = _read_index(src_meta, ent)
    status = {ln.split("\t")[0]: ln for ln in (src_meta / f"status-{ent}.tsv").read_text(encoding="utf-8").splitlines()[1:]}
    keep_lines: set[tuple[str, int]] = {index[k] for k in want if k in index}
    for old in dst_dir.glob(f"{ent}-*.jsonl"):
        old.unlink()
    dst_dir.mkdir(parents=True, exist_ok=True)
    dst_meta.mkdir(parents=True, exist_ok=True)
    newpos: dict[tuple[str, int], tuple[str, int]] = {}
    batches, cur, cur_n, cur_h, cur_b, name = [], None, 0, None, 0, ""
    src_batches = []
    for bf in sorted(src_dir.glob(f"{ent}-*.jsonl")):
        src_batches.append({"name": bf.name, "sha256": sc.sha256_of(bf)})
        with open(bf, "rb") as fh:
            for n, line in enumerate(fh, 1):
                if (bf.name, n) not in keep_lines:
                    continue
                if cur is None or cur_n >= batch_records or cur_b + len(line) > BATCH_MAX_BYTES:
                    if cur is not None:
                        cur.close()
                        batches.append({"name": name, "records": cur_n, "bytes": cur_b, "sha256": cur_h.hexdigest()})
                    name = f"{ent}-{len(batches):05d}.jsonl"
                    cur = open(dst_dir / name, "wb")
                    cur_n, cur_h, cur_b = 0, hashlib.sha256(), 0
                cur.write(line)
                cur_h.update(line)
                cur_b += len(line)
                cur_n += 1
                newpos[(bf.name, n)] = (name, cur_n)
    if cur is not None:
        cur.close()
        batches.append({"name": name, "records": cur_n, "bytes": cur_b, "sha256": cur_h.hexdigest()})
    idx = [f"{k}\t{newpos[index[k]][0]}\t{newpos[index[k]][1]}" for k in want if k in index]
    st = [status[k] for k in want if k in status]
    missing_status = sum(1 for k in want if k not in status)
    if missing_status:
        raise Refused(f"{ent}: {missing_status} keys of the 10K request set were never requested in the 50K job")
    req_sha = write_lines(dst_meta / f"requests-{ent}.txt", want)
    st_sha = write_lines(dst_meta / f"status-{ent}.tsv", ["key\tstatus\tattempts\tlast_attempt_utc"] + st)
    ix_sha = write_lines(dst_meta / f"index-{ent}.tsv", ["key\tbatch\tline"] + idx)
    return {
        "requested": len(want),
        "ok": sum(1 for r in st if r.split("\t")[1] == "200"),
        "not_found": sum(1 for r in st if r.split("\t")[1] == "404"),
        "failed": sum(1 for r in st if r.split("\t")[1] == "failed"),
        "records_written": sum(b["records"] for b in batches),
        "requests_list_sha256": req_sha,
        "status_tsv_sha256": st_sha,
        "index_tsv_sha256": ix_sha,
        "source_batches": src_batches,
        "batches": batches,
    }


def cmd_filter_subset(a) -> int:
    wd = check_workdir(a.workdir)
    preflight(a.dois)
    started = utcnow()
    src, dst = "subset-v2-50k", "subset-v2-10k"
    want_dois = sorted({d for d in (sc.doi_normalize(x) for x in read_list(Path(a.dois))) if d})
    out = {}
    for dataset in ("crossref", "openalex"):
        snap, wdir = entity_dirs(wd, dataset, src, "works")
        sprefix = wdir.parent
        dprefix = wd / "upload" / dataset / f"snapshot_date={snap}" / dst
        res = {"snapshot_date": snap, "prefix": f"{dataset}/snapshot_date={snap}/{dst}/",
               "source_prefix": f"{dataset}/snapshot_date={snap}/{src}/", "entities": {}}
        res["entities"]["works"] = _filter_entity(wdir, sprefix / "meta", dprefix / "works", dprefix / "meta",
                                                  "works", want_dois, a.batch_records)
        if dataset == "openalex" and (sprefix / "authors").is_dir():
            refs = {e: set() for e in ENTITY_SETS}
            for _, obj in iter_jsonl(sorted((dprefix / "works").glob("works-*.jsonl"))):
                for e, ids in openalex_refs(obj).items():
                    refs[e].update(ids)
            for e in ENTITY_SETS:
                res["entities"][e] = _filter_entity(sprefix / e, sprefix / "meta", dprefix / e, dprefix / "meta",
                                                    e, sorted(refs[e]), a.batch_records)
        out[dataset] = res
    obj = header("filter", "datasets/scripts/filter-subset.sh", {"from": src, "to": dst,
                                                                 "dois_sha256": sha256_bytes(lines_bytes(want_dois)),
                                                                 "doi_count": len(want_dois)}, started)
    obj.update({"rule": "Keep the 50K lines whose request key is in the 10K request set (works: the dblp 10K DOIs; OpenAlex entities: the IDs the kept 10K works reference). Lines are copied byte for byte in 50K order.",
                "from": src, "to": dst, "datasets": out})
    p = write_return(wd, f"filter-{dst}.yaml", obj)
    for dataset, res in out.items():
        atomic_write(wd / "upload" / dataset / f"snapshot_date={res['snapshot_date']}" / dst / "meta" / "filter.yaml", p.read_bytes())
    return 0


# ---------------------------------------------------------------------------
# ORCID iDs: collection, redaction, streaming extract
# ---------------------------------------------------------------------------

def normalize_orcid(v: str) -> str | None:
    s = str(v or "").strip()
    for p in ("https://orcid.org/", "http://orcid.org/", "https://www.orcid.org/", "http://www.orcid.org/"):
        if s.lower().startswith(p):
            s = s[len(p):]
            break
    s = s.upper() if s[-1:] in ("x",) else s
    return s if sc.orcid_valid(s) else None


def cmd_collect_orcid_ids(a) -> int:
    wd = check_workdir(a.workdir)
    preflight(a.superset)
    started = utcnow()
    label = check_label(a.label)
    per_source: dict[str, set] = {"dblp": set(), "openalex": set(), "crossref": set()}
    raw_counts = {"dblp": 0, "openalex": 0, "crossref": 0}
    invalid = {"dblp": 0, "openalex": 0, "crossref": 0}

    def add(src, v):
        if v in (None, ""):
            return
        raw_counts[src] += 1
        o = normalize_orcid(v)
        if o:
            per_source[src].add(o)
        else:
            invalid[src] += 1

    dblp_list = wd / "work" / "dblp-extract" / f"{label}.dblp-orcids.txt"
    if not dblp_list.exists():
        raise Refused(f"work/dblp-extract/{label}.dblp-orcids.txt is missing; run subset-dblp.sh --extract first")
    for v in read_list(dblp_list):
        add("dblp", v)
    oa_snap, oa_dir = entity_dirs(wd, "openalex", label, "works")
    for _, obj in iter_jsonl(sorted(oa_dir.glob("works-*.jsonl"))):
        for au in obj.get("authorships") or []:
            add("openalex", ((au or {}).get("author") or {}).get("orcid"))
    cr_snap, cr_dir = entity_dirs(wd, "crossref", label, "works")
    for _, obj in iter_jsonl(sorted(cr_dir.glob("works-*.jsonl"))):
        for au in obj.get("author") or []:
            add("crossref", (au or {}).get("ORCID"))
    union = sorted(set().union(*per_source.values()))
    out = wd / "work" / "orcid-ids" / f"{label}.txt"
    sha = write_lines(out, union)
    only = {s: len(per_source[s] - set().union(*(per_source[t] for t in per_source if t != s))) for s in per_source}
    superset = None
    if a.superset:
        sup = set(read_list(Path(a.superset)))
        missing = len(set(union) - sup)
        superset = {"list_sha256": sha256_bytes(lines_bytes(sorted(sup))), "ids_not_in_superset": missing,
                    "passed": missing == 0}
        if missing:
            raise Refused(f"{missing} iDs of {label} are not in the superset list; the 10K set must be inside the 50K set")
    obj = header("orcid-ids", "datasets/scripts/collect-orcid-ids.sh", {"label": label,
                                                                       "sources": ["dblp author@orcid", "openalex authorships[].author.orcid",
                                                                                   "crossref author[].ORCID"]}, started)
    obj.update({
        "label": label,
        "snapshots": {"openalex": oa_snap, "crossref": cr_snap},
        "per_source": {s: {"values_seen": raw_counts[s], "invalid": invalid[s], "unique_valid": len(per_source[s]),
                           "only_in_this_source": only[s]} for s in per_source},
        "union_count": len(union),
        "list_sha256": sha,
        "superset_check": superset,
        "normalisation": "strip the https://orcid.org/ prefix, upper-case a final x, keep only iDs whose ISO 7064 MOD 11-2 check character is valid; sorted, unique",
    })
    write_return(wd, f"orcid-ids-{label}.yaml", obj)
    log(f"{label}: {len(union)} unique iDs (dblp {len(per_source['dblp'])}, openalex {len(per_source['openalex'])}, crossref {len(per_source['crossref'])})")
    return 0


EMAIL_OPEN_RE = re.compile(rb"<email:email(?=[\s/>])")
EMAIL_CLOSE = b"</email:email>"
EMAIL_NS = "{http://www.orcid.org/ns/email}email"
EMAIL_LIKE_RE = re.compile(rb"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}")


def _element_end(data: bytes, start: int) -> int:
    """End offset of the email:email element that opens at `start` (depth-aware)."""
    depth = 0
    i = start
    while True:
        mo = EMAIL_OPEN_RE.search(data, i)
        mc = data.find(EMAIL_CLOSE, i)
        if mo and (mc < 0 or mo.start() < mc):
            gt = data.find(b">", mo.end())
            if gt < 0:
                raise ValueError("unterminated email:email start tag")
            if data[gt - 1:gt] != b"/":
                depth += 1
            elif depth == 0:
                return gt + 1
            i = gt + 1
            continue
        if mc < 0:
            raise ValueError("email:email element without an end tag")
        depth -= 1
        i = mc + len(EMAIL_CLOSE)
        if depth == 0:
            return i


def redact_orcid(data: bytes) -> tuple[bytes, int]:
    """orcid-redact-v1: remove every top-level email:email element (with its leading whitespace).

    Returns (new bytes, number of e-mail entries removed). Raises ValueError when the result is not
    well-formed XML or still contains an email:email element ({http://www.orcid.org/ns/email}email),
    under any prefix. The email:emails container, in the same namespace, is kept (REDACT_RULE_TEXT).
    """
    import xml.etree.ElementTree as ET

    out, i, removed = bytearray(), 0, 0
    while True:
        m = EMAIL_OPEN_RE.search(data, i)
        if not m:
            out += data[i:]
            break
        end = _element_end(data, m.start())
        ws = m.start()
        while ws > i and data[ws - 1:ws] in (b" ", b"\t", b"\n", b"\r"):
            ws -= 1
        out += data[i:ws]
        removed += 1
        i = end
    res = bytes(out)
    if b"<!DOCTYPE" in res or b"<!ENTITY" in res:
        raise ValueError("DOCTYPE or ENTITY declaration in an ORCID record")
    root = ET.fromstring(res)
    if any(el.tag == EMAIL_NS for el in root.iter()):
        raise ValueError("an e-mail element survived redaction")
    return res, removed


RSS_CHECK_EVERY = 10000  # archive members between two peak-memory checks in orcid-extract
ORCID_MEMBER_RE = re.compile(r"(?:^|/)(\d{4}-\d{4}-\d{4}-\d{3}[\dX])\.xml$")
ORCID_PATH_RE = re.compile(rb"<common:path>((?:\d{4}-){3}\d{3}[\dX])</common:path>")
ORCID_ERRURI_RE = re.compile(rb"https://orcid\.org/((?:\d{4}-){3}\d{3}[\dX])")


def cmd_orcid_extract(a) -> int:
    wd = check_workdir(a.workdir)
    preflight(a.archive, *[s.partition('=')[2] for s in a.ids])
    started = utcnow()
    snap = check_date(a.snapshot_date, "--snapshot-date")
    if a.max_rss_mib < 256:
        raise Refused("--max-rss-mib must be at least 256")
    sets: dict[str, set] = {}
    lists: dict[str, list] = {}
    for spec in a.ids:
        lab, _, f = spec.partition("=")
        check_label(lab)
        f = f or str(wd / "work" / "orcid-ids" / f"{lab}.txt")
        ids = read_list(Path(f))
        bad = [x for x in ids if not sc.orcid_valid(x)]
        if bad:
            raise Refused(f"{lab}: {len(bad)} invalid iDs in the request list (first: {bad[0]})")
        lists[lab] = sorted(set(ids))
        sets[lab] = set(lists[lab])
    want = set().union(*sets.values())
    size = Path(a.archive).stat().st_size
    if size != a.expect_bytes:
        raise Refused(f"archive holds {size} bytes, the pinned size is {a.expect_bytes}; finish fetch-orcid.sh --full first")
    root = wd / "upload" / "orcid" / f"snapshot_date={snap}"
    tmp_root = wd / "work" / "orcid-extract" / "staging"
    if tmp_root.exists():
        for p in sorted(tmp_root.rglob("*"), reverse=True):
            p.unlink() if p.is_file() else p.rmdir()
    tmp_root.mkdir(parents=True, exist_ok=True)
    found: dict[str, str] = {}  # iD -> "record" | "error"
    malformed, red_failed, duplicates, oversize, members = set(), set(), 0, 0, 0
    redaction_rows, residual = [], 0
    before_h, after_h = hashlib.sha256(), hashlib.sha256()
    removed_total = 0
    md5h, shah = hashlib.md5(), hashlib.sha256()
    with open(a.archive, "rb") as raw_fh:
        fh = DropCacheReader(raw_fh)
        reader = GunzipReader(fh, [md5h, shah])
        with tarfile.open(fileobj=reader, mode="r|", bufsize=1 << 20) as tf:
            # Bounded memory: sc.iter_tar_stream keeps tf.members empty (see its docstring). Every
            # other per-member structure below grows only with the requested iDs (found,
            # malformed, red_failed, redaction_rows), never with the archive.
            for m in sc.iter_tar_stream(tf):
                if not m.isfile():
                    continue
                members += 1
                if members % RSS_CHECK_EVERY == 1:
                    rss = peak_rss_mib()
                    if rss > a.max_rss_mib:
                        raise Refused(f"peak memory {rss:.0f} MiB is above --max-rss-mib {a.max_rss_mib} after {members} "
                                      "members; stopped before the machine runs out of memory. Nothing was written to "
                                      "upload/; the next run clears the staging directory")
                if members % 1000000 == 0:
                    log(f"{members} members read, {len(found)} of {len(want)} found, peak memory {peak_rss_mib():.0f} MiB")
                mm = ORCID_MEMBER_RE.search(m.name)
                if not mm or mm.group(1) not in want:
                    continue
                oid = mm.group(1)
                if oid in found or oid in malformed or oid in red_failed:
                    duplicates += 1
                    continue
                if m.size > a.max_record_bytes:
                    oversize += 1
                    malformed.add(oid)
                    continue
                data = tf.extractfile(m).read()
                if b"<error:error" in data[:4096]:
                    pm, kind = ORCID_ERRURI_RE.search(data), "error"
                else:
                    pm, kind = ORCID_PATH_RE.search(data), "record"
                if not pm or pm.group(1).decode() != oid:
                    malformed.add(oid)
                    continue
                try:
                    new, removed = redact_orcid(data)
                except (ValueError, SyntaxError):
                    red_failed.add(oid)
                    continue
                if removed:
                    removed_total += removed
                    b0, b1 = sha256_bytes(data), sha256_bytes(new)
                    redaction_rows.append(f"{oid}\t{b0}\t{b1}\t{removed}")
                if EMAIL_LIKE_RE.search(new):
                    residual += 1
                atomic_write(tmp_root / oid[-3:] / f"{oid}.xml", new)
                found[oid] = kind
                if len(found) + len(malformed) + len(red_failed) == len(want):
                    log("every requested iD was seen; hashing the rest of the archive without decompressing")
                    break
        while True:
            c = fh.read(1 << 22)
            if not c:
                break
            md5h.update(c)
            shah.update(c)
    md5c = md5h.hexdigest()
    if md5c != a.expect_md5:
        raise Refused(f"archive md5 is {md5c}, the published md5 is {a.expect_md5}; nothing was written to upload/")
    for row in sorted(redaction_rows):
        oid, b0, b1, _ = row.split("\t")
        before_h.update(f"{oid}\t{b0}\n".encode())
        after_h.update(f"{oid}\t{b1}\n".encode())
    red_sha = write_lines(wd / "work" / "orcid-extract" / "redaction-log.tsv",
                          ["orcid\tsha256_before\tsha256_after\temail_entries_removed"] + sorted(redaction_rows))
    tiers = {}
    for lab, ids in lists.items():
        dst = root / lab
        if dst.exists():
            for p in sorted(dst.rglob("*"), reverse=True):
                p.unlink() if p.is_file() else p.rmdir()
        n_obj = n_bytes = 0
        for oid in ids:
            if oid in found:
                src = tmp_root / oid[-3:] / f"{oid}.xml"
                data = src.read_bytes()
                atomic_write(dst / oid[-3:] / f"{oid}.xml", data)
                n_obj += 1
                n_bytes += len(data)
        missing = [x for x in ids if x not in found and x not in malformed and x not in red_failed]
        req_sha = write_lines(dst / "meta" / "requested-ids.txt", ids)
        miss_sha = write_lines(dst / "meta" / "missing-ids.txt", missing)
        tiers[lab] = {
            "prefix": f"orcid/snapshot_date={snap}/{lab}/",
            "requested": len(ids),
            "ids_list_sha256": req_sha,
            "found_records": sum(1 for x in ids if found.get(x) == "record"),
            "found_error_documents": sum(1 for x in ids if found.get(x) == "error"),
            "missing": len(missing),
            "missing_list_sha256": miss_sha,
            "malformed": sum(1 for x in ids if x in malformed),
            "redaction_failed": sum(1 for x in ids if x in red_failed),
            "records_redacted": sum(1 for r in redaction_rows if r.split("\t")[0] in sets[lab]),
            "objects": n_obj,
            "bytes": n_bytes,
        }
    for p in sorted(tmp_root.rglob("*"), reverse=True):
        p.unlink() if p.is_file() else p.rmdir()
    obj = header("orcid-extract", "datasets/scripts/fetch-orcid.sh --extract-ids", {
        "labels": sorted(lists), "max_record_bytes": a.max_record_bytes, "max_rss_mib": a.max_rss_mib,
        "member_pattern": "<root>/<last3>/<iD>.xml",
        "output_layout": "orcid/snapshot_date=<d>/<label>/<last 3 characters of the iD>/<iD>.xml"}, started)
    obj.update({
        "archive": {"file": Path(a.archive).name, "source_url": a.source_url, "doi": a.doi, "snapshot_date": snap,
                    "bytes": size, "md5_published": a.expect_md5, "md5_computed": md5c, "sha256": shah.hexdigest()},
        "members_read": members,
        "peak_rss_mib": round(peak_rss_mib()),
        "duplicate_members_ignored": duplicates,
        "oversize_records": oversize,
        "redaction": {
            "rule": REDACT_RULE,
            "rule_text": REDACT_RULE_TEXT,
            "records_redacted": len(redaction_rows),
            "email_entries_removed": removed_total,
            "before_digest_sha256": before_h.hexdigest(),
            "after_digest_sha256": after_h.hexdigest(),
            "digest_definition": "SHA-256 over the sorted lines '<iD>\\t<sha256 of the record before|after redaction>\\n' of the redacted records",
            "per_record_log_sha256": red_sha,
            "per_record_log_returned": False,
            "residual_email_like_records": residual,
        },
        "tiers": tiers,
    })
    p = write_return(wd, "orcid-extract.yaml", obj)
    for lab in lists:
        atomic_write(root / lab / "meta" / "orcid-extract.yaml", p.read_bytes())
    for lab, t in tiers.items():
        log(f"{lab}: requested {t['requested']}, records {t['found_records']}, error documents {t['found_error_documents']}, missing {t['missing']}, malformed {t['malformed']}")
    return 0


# ---------------------------------------------------------------------------
# Upload manifest, read-only raw-zone check
# ---------------------------------------------------------------------------

def _prefixes(wd: Path) -> list[tuple[str, str, str, Path]]:
    up = wd / "upload"
    out, stray = [], []
    for f in sorted(p for p in up.rglob("*") if p.is_file()) if up.is_dir() else []:
        rel = f.relative_to(up).parts
        if len(rel) < 4 or rel[0] not in ("dblp", "crossref", "openalex", "orcid") or not rel[1].startswith("snapshot_date=") or rel[2] not in LABELS:
            stray.append("/".join(rel))
    if stray:
        raise Refused(f"upload/ holds files outside <dataset>/snapshot_date=<d>/<label>/: {stray[:5]}")
    for d in sorted(up.glob("*/snapshot_date=*/*")) if up.is_dir() else []:
        if d.is_dir():
            out.append((d.parts[-3], d.parts[-2].split("=", 1)[1], d.parts[-1], d))
    return out


def cmd_upload_manifest(a) -> int:
    wd = check_workdir(a.workdir)
    preflight()
    started = utcnow()
    pins = manifest_pins(Path(a.manifest)) if a.manifest else manifest_pins()
    rows, prefixes = [], []
    for dataset, snap, label, d in _prefixes(wd):
        sums_path = d / "meta" / "SHA256SUMS"
        sums_path.unlink(missing_ok=True)
        objs = []
        for f in sorted(p for p in d.rglob("*") if p.is_file()):
            rel = f.relative_to(d).as_posix()
            objs.append((rel, f.stat().st_size, sc.sha256_of(f)))
        sums = [f"{h}  {rel}" for rel, _, h in objs]
        sums_sha = write_lines(sums_path, sums)
        objs.append(("meta/SHA256SUMS", sums_path.stat().st_size, sums_sha))
        pfx = f"{dataset}/snapshot_date={snap}/{label}/"
        for rel, n, h in objs:
            rows.append(f"{pfx}{rel}\t{n}\t{h}")
        entry = {"prefix": pfx, "dataset": dataset, "snapshot_date": snap, "label": label, "objects": len(objs),
                 "bytes": sum(n for _, n, _ in objs), "sha256sums_key": f"{pfx}meta/SHA256SUMS", "sha256sums_sha256": sums_sha}
        if len(objs) <= INLINE_OBJECTS_MAX:
            entry["objects_inline"] = [{"key": rel, "bytes": n, "sha256": h} for rel, n, h in objs]
        prefixes.append(entry)
    if not prefixes:
        raise Refused("upload/ is empty")
    must = [{"key": f"dblp/snapshot_date={pins['dblp_snapshot_date']}/{pins['dtd_system_id']}", "bytes": pins["dtd_bytes"],
             "sha256": pins["dtd_sha256"], "note": "already in the raw zone; not part of this upload"}]
    tsv_sha = write_lines(wd / "work" / "upload-manifest.tsv", rows)
    obj = header("raw-zone-upload", "datasets/scripts/upload-set.sh --manifest", {"inline_objects_max": INLINE_OBJECTS_MAX}, started)
    obj.update({
        "bucket": "${SCHOLARCHAIN_RAW_BUCKET}",
        "upload_tree": "<workdir>/upload/ maps one to one onto the bucket root",
        "prefixes": prefixes,
        "must_exist": must,
        "totals": {"prefixes": len(prefixes), "objects": len(rows), "bytes": sum(p["bytes"] for p in prefixes)},
        "full_object_list_sha256": tsv_sha,
    })
    write_return(wd, "raw-zone-upload.yaml", obj)
    log(f"{len(prefixes)} prefixes, {len(rows)} objects, {obj['totals']['bytes']} bytes")
    return 0


def _upload_rows(wd: Path) -> list[tuple[str, int, str]]:
    p = wd / "work" / "upload-manifest.tsv"
    if not p.exists():
        raise Refused("work/upload-manifest.tsv is missing; run upload-set.sh --manifest first")
    out = []
    for ln in p.read_text(encoding="utf-8").splitlines():
        k, n, h = ln.split("\t")
        out.append((k, int(n), h))
    return out


def cmd_raw_zone_plan(a) -> int:
    wd = check_workdir(a.workdir)
    up = load_yaml(return_dir(wd) / "raw-zone-upload.yaml")
    rows = _upload_rows(wd)
    n = 0
    for p in up["prefixes"]:
        keys = sorted((k for k, _, _ in rows if k.startswith(p["prefix"])), key=lambda k: sha256_bytes(k.encode()))
        print(f"list\t{p['prefix']}\tlist-{n:03d}.json")
        for i, k in enumerate(keys if len(keys) <= 50 else keys[:20]):
            print(f"head\t{k}\thead-{n:03d}-{i:03d}.json")
        n += 1
    for i, m in enumerate(up["must_exist"]):
        print(f"head\t{m['key']}\tmust-{i:03d}.json")
    return 0


def _resp(path: Path):
    try:
        return json.loads(path.read_text(encoding="utf-8") or "null")
    except (OSError, ValueError):
        return {"__error__": True}


def cmd_raw_zone_compare(a) -> int:
    wd = check_workdir(a.workdir)
    preflight()
    started = utcnow()
    up = load_yaml(return_dir(wd) / "raw-zone-upload.yaml")
    rows = _upload_rows(wd)
    resp = Path(a.responses)
    plan = [ln.split("\t") for ln in Path(a.plan).read_text(encoding="utf-8").splitlines() if ln.strip()]
    heads = {target: fname for kind, target, fname in plan if kind == "head"}
    lists = {target: fname for kind, target, fname in plan if kind == "list"}
    exp = {k: n for k, n, _ in rows}
    out_prefixes, ok_all = [], True
    for p in up["prefixes"]:
        pfx = p["prefix"]
        listing = _resp(resp / lists[pfx])
        if isinstance(listing, dict) and "__error__" in listing:
            listed = None
        else:
            items = listing.get("Contents", listing) if isinstance(listing, dict) else listing
            listed = {str(it["Key"]): int(it["Size"]) for it in (items or [])}
        mine = {k: n for k, n in exp.items() if k.startswith(pfx)}
        if listed is None:
            st = {"listing_error": True, "status": "fail"}
        else:
            missing = sorted(set(mine) - set(listed))
            extra = sorted(set(listed) - set(mine))
            mism = sorted(k for k in mine if k in listed and listed[k] != mine[k])
            hk = [k for k in heads if k.startswith(pfx)]
            hok, sse = 0, set()
            for k in hk:
                h = _resp(resp / heads[k])
                if isinstance(h, dict) and int(h.get("ContentLength", -1)) == mine.get(k) and str(h.get("ServerSideEncryption", "")).startswith("aws:kms"):
                    hok += 1
                if isinstance(h, dict) and h.get("ServerSideEncryption"):
                    sse.add(str(h["ServerSideEncryption"]))
            good = not missing and not extra and not mism and hok == len(hk)
            st = {"listed_objects": len(listed), "listed_bytes": sum(listed.values()), "missing": len(missing),
                  "unexpected": len(extra), "size_mismatches": len(mism), "head_checked": len(hk), "head_ok": hok,
                  "server_side_encryption": sorted(sse), "status": "pass" if good else "fail"}
        ok_all &= st["status"] == "pass"
        out_prefixes.append({"prefix": pfx, "expected_objects": p["objects"], "expected_bytes": p["bytes"],
                             "sha256sums_sha256": p["sha256sums_sha256"], **st})
    must = []
    for m in up["must_exist"]:
        h = _resp(resp / heads[m["key"]])
        good = isinstance(h, dict) and int(h.get("ContentLength", -1)) == m["bytes"]
        ok_all &= good
        must.append({"key": m["key"], "expected_bytes": m["bytes"],
                     "head_bytes": int(h.get("ContentLength", -1)) if isinstance(h, dict) else None,
                     "status": "pass" if good else "fail"})
    obj = header("raw-zone-check", "datasets/scripts/upload-set.sh --check --execute", {
        "method": "read-only s3api list-objects-v2 per prefix (key and size of every object) and head-object on every object of a prefix with at most 50 objects, else on 20 objects chosen by ascending SHA-256 of the key; head-object must report the expected ContentLength and ServerSideEncryption aws:kms"}, started)
    obj.update({"bucket": "${SCHOLARCHAIN_RAW_BUCKET}", "prefixes": out_prefixes, "must_exist": must,
                "status": "pass" if ok_all else "fail"})
    write_return(wd, "raw-zone-check.yaml", obj)
    log(f"raw-zone check: {obj['status']}")
    return 0 if ok_all else 1


# ---------------------------------------------------------------------------
# Return-set validation
# ---------------------------------------------------------------------------

RETURN_FILES = {
    "dblp-count.yaml": "dblp-count",
    "dblp-extract.yaml": "dblp-extract",
    "crossref-retrieval-subset-v2-50k.yaml": "bulk-retrieval",
    "openalex-works-retrieval-subset-v2-50k.yaml": "bulk-retrieval",
    "openalex-entities-retrieval-subset-v2-50k.yaml": "bulk-retrieval",
    "filter-subset-v2-10k.yaml": "filter",
    "orcid-ids-subset-v2-50k.yaml": "orcid-ids",
    "orcid-ids-subset-v2-10k.yaml": "orcid-ids",
    "orcid-extract.yaml": "orcid-extract",
    "raw-zone-upload.yaml": "raw-zone-upload",
    "raw-zone-check.yaml": "raw-zone-check",
}
OTHER_RETURN_FILES = ["dblp-stream-summary-top.tsv", "venues-v50.txt", "venues-v10.txt",
                      "request-lists/dois-subset-v2-50k.txt.gz", "request-lists/dois-subset-v2-10k.txt.gz"]
HEADER_KEYS = ["schema", "kind", "generator", "script_commit", "tree_state", "started_at_utc", "ended_at_utc", "tools", "parameters"]
KIND_KEYS = {
    "dblp-count": ["source.url", "source.md5_published", "source.md5_computed", "source.sha256", "source.bytes", "totals", "outputs"],
    "dblp-extract": ["source.sha256", "source.md5_computed", "rule", "venues.v50", "venues.v10", "nested_check", "tiers.subset-v2-50k",
                     "tiers.subset-v2-10k", "excluded"],
    "bulk-retrieval": ["dataset", "label", "snapshot_date", "api_base", "prefix", "abstract_policy", "entities",
                       "retrieval.requests_total", "retrieval.requests_this_run", "retrieval.request_runs"],
    "filter": ["from", "to", "datasets.crossref", "datasets.openalex"],
    "orcid-ids": ["label", "per_source", "union_count", "list_sha256"],
    "orcid-extract": ["archive.md5_published", "archive.md5_computed", "archive.sha256", "archive.bytes", "redaction.rule",
                      "redaction.email_entries_removed", "redaction.before_digest_sha256", "redaction.after_digest_sha256", "tiers"],
    "raw-zone-upload": ["bucket", "prefixes", "must_exist", "totals"],
    "raw-zone-check": ["bucket", "prefixes", "must_exist", "status"],
}
COUNT_KEYS = ("requested", "ok", "not_found", "failed", "records_written")


def _g(d, path):
    return sc._get(d, path)


def _validate_header(name: str, y: dict, kind: str, allow_dirty: bool, template: bool) -> list[str]:
    errs = []
    for k in HEADER_KEYS + KIND_KEYS[kind]:
        if _g(y, k) is None:
            errs.append(f"{name}: missing {k}")
    if template:
        return errs
    if y.get("schema") != RETURN_SCHEMA:
        errs.append(f"{name}: schema must be {RETURN_SCHEMA}")
    if y.get("kind") != kind:
        errs.append(f"{name}: kind must be {kind}")
    if not HEX40.match(str(y.get("script_commit", ""))):
        errs.append(f"{name}: script_commit must be a 40-hex git commit")
    if y.get("tree_state") != "clean" and not (allow_dirty and y.get("tree_state") == "dirty"):
        errs.append(f"{name}: tree_state must be clean (the scripts must run from a clean checkout of the approved commit)")
    for k in ("started_at_utc", "ended_at_utc"):
        if not UTC_RE.match(str(y.get(k, ""))):
            errs.append(f"{name}: {k} must be YYYY-MM-DDTHH:MM:SSZ")
    if UTC_RE.match(str(y.get("started_at_utc", ""))) and UTC_RE.match(str(y.get("ended_at_utc", ""))) and y["started_at_utc"] > y["ended_at_utc"]:
        errs.append(f"{name}: started_at_utc is after ended_at_utc")
    return errs


def _gz_list(path: Path) -> list[str]:
    return gzip.decompress(path.read_bytes()).decode("utf-8").splitlines()


def validate_return(d: Path, allow_dirty: bool = False, template: bool = False, pins: dict | None = None) -> list[str]:
    errs: list[str] = []
    d = Path(d)
    if not d.is_dir():
        return [f"{d.name}: not a directory"]
    ys: dict[str, dict] = {}
    for name, kind in RETURN_FILES.items():
        p = d / name
        if not p.is_file():
            errs.append(f"missing return file {name}")
            continue
        try:
            y = load_yaml(p)
        except Exception as e:  # yaml error
            errs.append(f"{name}: not valid YAML ({type(e).__name__})")
            continue
        if not isinstance(y, dict):
            errs.append(f"{name}: not a mapping")
            continue
        errs.extend(_validate_header(name, y, kind, allow_dirty, template))
        ys[name] = y
    if template:
        return errs
    total = 0
    for f in sorted(p for p in d.rglob("*") if p.is_file()):
        rel = f.relative_to(d).as_posix()
        n = f.stat().st_size
        total += n
        if n > RETURN_FILE_MAX_BYTES:
            errs.append(f"{rel}: {n} bytes exceeds the {RETURN_FILE_MAX_BYTES}-byte cap per return file")
        try:
            text = gzip.decompress(f.read_bytes()).decode("utf-8") if rel.endswith(".gz") else f.read_text(encoding="utf-8")
        except (OSError, UnicodeDecodeError, EOFError, zlib.error):
            errs.append(f"{rel}: unreadable")
            continue
        errs.extend(privacy_scan(text, rel, identifier_list=rel.startswith("request-lists/")))
    if total > RETURN_SET_MAX_BYTES:
        errs.append(f"return set holds {total} bytes, above the {RETURN_SET_MAX_BYTES}-byte cap")
    for rel in OTHER_RETURN_FILES:
        if not (d / rel).is_file():
            errs.append(f"missing return file {rel}")
    if errs and len(ys) < len(RETURN_FILES):
        return errs
    commits = {y.get("script_commit") for y in ys.values()}
    if len(commits) > 1:
        errs.append(f"return files come from different commits: {sorted(map(str, commits))}")
    pins = pins or manifest_pins()
    try:
        errs.extend(_cross_checks(d, ys, pins))
    except (KeyError, TypeError, ValueError, OSError, AttributeError) as e:
        errs.append(f"cross-file check could not complete: {type(e).__name__}: {e}")
    return errs


def _cross_checks(d: Path, ys: dict, pins: dict) -> list[str]:
    errs = []
    cnt, ext = ys["dblp-count.yaml"], ys["dblp-extract.yaml"]
    for nm, y in (("dblp-count.yaml", cnt), ("dblp-extract.yaml", ext)):
        s = y["source"]
        if s["md5_published"] != pins["dblp_md5"] or s["md5_computed"] != pins["dblp_md5"]:
            errs.append(f"{nm}: source md5 does not equal the pinned dblp md5 {pins['dblp_md5']}")
        if not HEX64.match(str(s["sha256"])):
            errs.append(f"{nm}: source sha256 malformed")
        if y.get("dtd_system_id") != pins["dtd_system_id"]:
            errs.append(f"{nm}: dtd_system_id is not the pinned {pins['dtd_system_id']}")
    if cnt["source"]["sha256"] != ext["source"]["sha256"]:
        errs.append("dblp-count.yaml and dblp-extract.yaml read different source files")
    v50, v10 = ext["venues"]["v50"], ext["venues"]["v10"]
    if read_list(d / "venues-v50.txt") != v50 or read_list(d / "venues-v10.txt") != v10:
        errs.append("venues-v50.txt / venues-v10.txt differ from dblp-extract.yaml venues")
    if not set(v10) <= set(v50):
        errs.append("dblp-extract.yaml: V10 is not a subset of V50")
    if set(EXCLUDED_STREAMS) & (set(v50) | set(v10)):
        errs.append("dblp-extract.yaml: journals/corr must be excluded")
    if bad := [v for v in v50 if not STREAM_RE.match(str(v))]:
        errs.append(f"dblp-extract.yaml: malformed venue streams {bad[:3]}")
    if ext["nested_check"] != {"v10_streams_subset_of_v50": True, "v10_records_subset_of_v50": True}:
        errs.append("dblp-extract.yaml: nested_check did not pass")
    t50, t10 = ext["tiers"]["subset-v2-50k"], ext["tiers"]["subset-v2-10k"]
    if t10["records"] > t50["records"] or t10["doi_count"] > t50["doi_count"]:
        errs.append("dblp-extract.yaml: the 10K tier is larger than the 50K tier")
    for lab, t in (("subset-v2-50k", t50), ("subset-v2-10k", t10)):
        if t["object"] != f"dblp/snapshot_date={pins['dblp_snapshot_date']}/{lab}/dblp-{lab}.xml":
            errs.append(f"dblp-extract.yaml: {lab} object key {t['object']!r} is not the expected layout")
        lst = _gz_list(d / "request-lists" / f"dois-{lab}.txt.gz")
        if sha256_bytes(lines_bytes(lst)) != t["doi_list_sha256"] or len(lst) != t["doi_count"]:
            errs.append(f"request-lists/dois-{lab}.txt.gz does not match dblp-extract.yaml (sha256 or count)")
        if lst != sorted(set(lst)) or any(sc.doi_normalize(x) != x for x in lst):
            errs.append(f"request-lists/dois-{lab}.txt.gz must be sorted, unique, normalised DOIs")
        if sum(t["records_per_stream"].values()) != t["records"]:
            errs.append(f"dblp-extract.yaml: {lab} records_per_stream does not sum to records")
    # API retrievals (50K) and the 10K filter.
    cr = ys["crossref-retrieval-subset-v2-50k.yaml"]
    ow = ys["openalex-works-retrieval-subset-v2-50k.yaml"]
    oe = ys["openalex-entities-retrieval-subset-v2-50k.yaml"]
    for nm, y, ds, ents in (("crossref-retrieval", cr, "crossref", ["works"]), ("openalex-works-retrieval", ow, "openalex", ["works"]),
                            ("openalex-entities-retrieval", oe, "openalex", list(ENTITY_SETS))):
        if y["dataset"] != ds or y["label"] != "subset-v2-50k" or not DATE_RE.match(str(y["snapshot_date"])):
            errs.append(f"{nm}: dataset, label or snapshot_date wrong")
        if y["prefix"] != f"{ds}/snapshot_date={y['snapshot_date']}/subset-v2-50k/":
            errs.append(f"{nm}: prefix does not follow <dataset>/snapshot_date=<d>/subset-v2-50k/")
        if sorted(y["entities"]) != sorted(ents):
            errs.append(f"{nm}: entities must be {ents}")
        rv = y["retrieval"]
        if rv["requests_total"] != sum(r["http"]["requests"] for r in y["entities"].values()):
            errs.append(f"{nm}: retrieval.requests_total differs from the sum of the per-entity http.requests")
        if not (0 <= rv["requests_this_run"] <= rv["requests_total"]):
            errs.append(f"{nm}: retrieval.requests_this_run must be within 0..requests_total")
        runs_log = rv["request_runs"]
        if not isinstance(runs_log, list) or sum(int(r.get("requests", 0)) for r in runs_log) != rv["requests_total"]:
            errs.append(f"{nm}: retrieval.request_runs must account for every request (their sum must equal requests_total)")
        elif rv["requests_this_run"] and (not runs_log or runs_log[-1].get("requests") != rv["requests_this_run"]
                                          or runs_log[-1].get("runs") != [y["runs"], y["runs"]]):
            errs.append(f"{nm}: retrieval.request_runs does not end with this run's requests")
        if rv["requests_total"]:
            lo, hi = str(rv.get("first_request_at_utc")), str(rv.get("last_request_at_utc"))
            if not (UTC_RE.match(lo) and UTC_RE.match(hi)):
                errs.append(f"{nm}: retrieval.first_request_at_utc and last_request_at_utc must be YYYY-MM-DDTHH:MM:SSZ")
            elif not (str(y["started_at_utc"]) <= lo <= hi <= str(y["ended_at_utc"])):
                errs.append(f"{nm}: the request window is not inside started_at_utc..ended_at_utc")
        for e, r in y["entities"].items():
            if r["ok"] + r["not_found"] + r["failed"] != r["requested"]:
                errs.append(f"{nm}: {e} ok + not_found + failed != requested")
            if r["failed"] and not y["parameters"].get("accept_failures"):
                errs.append(f"{nm}: {e} has failures but accept_failures is false")
            if sum(b["records"] for b in r["batches"]) != r["records_written"] or r["records_written"] > r["ok"]:
                errs.append(f"{nm}: {e} batch records do not add up")
            if any(not HEX64.match(str(b["sha256"])) for b in r["batches"]):
                errs.append(f"{nm}: {e} batch sha256 malformed")
    for nm, y in (("crossref-retrieval", cr), ("openalex-works-retrieval", ow)):
        w = y["entities"]["works"]
        if w["requested"] != t50["doi_count"] or w["requests_list_sha256"] != t50["doi_list_sha256"]:
            errs.append(f"{nm}: the request list is not the dblp 50K DOI list")
    if oe["snapshot_date"] != ow["snapshot_date"]:
        errs.append("openalex entities and works were retrieved under different snapshot dates")
    flt = ys["filter-subset-v2-10k.yaml"]
    if flt["parameters"]["dois_sha256"] != t10["doi_list_sha256"]:
        errs.append("filter-subset-v2-10k.yaml: the 10K request list is not the dblp 10K DOI list")
    for ds, src in (("crossref", cr), ("openalex", ow)):
        fd = flt["datasets"][ds]
        if fd["snapshot_date"] != src["snapshot_date"]:
            errs.append(f"filter-subset-v2-10k.yaml: {ds} snapshot differs from the 50K retrieval")
        src_b = {b["name"]: b["sha256"] for b in src["entities"]["works"]["batches"]}
        if {b["name"]: b["sha256"] for b in fd["entities"]["works"]["source_batches"]} != src_b:
            errs.append(f"filter-subset-v2-10k.yaml: {ds} works were filtered from files other than the 50K batches")
        for e, r in fd["entities"].items():
            if r["ok"] + r["not_found"] + r["failed"] != r["requested"]:
                errs.append(f"filter-subset-v2-10k.yaml: {ds} {e} counts do not add up")
    # ORCID iDs and extract.
    i50, i10 = ys["orcid-ids-subset-v2-50k.yaml"], ys["orcid-ids-subset-v2-10k.yaml"]
    if i50["label"] != "subset-v2-50k" or i10["label"] != "subset-v2-10k":
        errs.append("orcid-ids files have the wrong labels")
    sup = i10.get("superset_check") or {}
    if not sup.get("passed") or sup.get("list_sha256") != i50["list_sha256"]:
        errs.append("orcid-ids-subset-v2-10k.yaml: superset check against the 50K list missing or failed")
    if i10["union_count"] > i50["union_count"]:
        errs.append("orcid-ids: the 10K set is larger than the 50K set")
    ox = ys["orcid-extract.yaml"]
    arc = ox["archive"]
    if arc["file"] != pins["orcid_archive"] or arc["bytes"] != pins["orcid_bytes"]:
        errs.append("orcid-extract.yaml: archive name or size differs from the manifest pin")
    if arc["md5_published"] != pins["orcid_md5"] or arc["md5_computed"] != pins["orcid_md5"]:
        errs.append("orcid-extract.yaml: archive md5 differs from the manifest pin")
    if arc["snapshot_date"] != pins["orcid_snapshot_date"]:
        errs.append("orcid-extract.yaml: snapshot_date differs from the manifest")
    if ox["redaction"]["rule"] != REDACT_RULE:
        errs.append(f"orcid-extract.yaml: redaction rule must be {REDACT_RULE}")
    for lab, ids in (("subset-v2-50k", i50), ("subset-v2-10k", i10)):
        t = ox["tiers"].get(lab)
        if not t:
            errs.append(f"orcid-extract.yaml: no tier {lab}")
            continue
        if t["requested"] != ids["union_count"] or t["ids_list_sha256"] != ids["list_sha256"]:
            errs.append(f"orcid-extract.yaml: {lab} request list is not the collected iD list")
        parts = t["found_records"] + t["found_error_documents"] + t["missing"] + t["malformed"] + t["redaction_failed"]
        if parts != t["requested"]:
            errs.append(f"orcid-extract.yaml: {lab} found + missing + malformed + redaction_failed != requested")
        if t["objects"] != t["found_records"] + t["found_error_documents"]:
            errs.append(f"orcid-extract.yaml: {lab} objects != records + error documents")
    # Hadoop file layout (hadoop-engineer, agent-report-20): a few JSONL files per entity, each at most
    # BATCH_MAX_BYTES; dblp subsets uncompressed .xml.
    batch_sets = [(nm, e, r["batches"]) for nm, y in (("crossref-retrieval", cr), ("openalex-works-retrieval", ow),
                                                       ("openalex-entities-retrieval", oe)) for e, r in y["entities"].items()]
    batch_sets += [(f"filter-subset-v2-10k {ds}", e, r["batches"]) for ds, fd in flt["datasets"].items() for e, r in fd["entities"].items()]
    for nm, e, bl in batch_sets:
        if len(bl) > MAX_BATCH_FILES_PER_ENTITY:
            errs.append(f"{nm}: {e} is split into {len(bl)} JSONL files; at most {MAX_BATCH_FILES_PER_ENTITY} (a few files per entity)")
        big = [b["name"] for b in bl if b["bytes"] > BATCH_MAX_BYTES]
        if big:
            errs.append(f"{nm}: {e} JSONL files above {BATCH_MAX_BYTES} bytes: {big[:3]}")
    # Upload manifest and raw-zone check.
    upl, chk = ys["raw-zone-upload.yaml"], ys["raw-zone-check.yaml"]
    pmap = {p["prefix"]: p for p in upl["prefixes"]}
    for pfx, p in pmap.items():
        inl = p.get("objects_inline")
        if p["dataset"] in ("dblp", "crossref", "openalex") and inl is None:
            errs.append(f"raw-zone-upload.yaml: {pfx} holds {p['objects']} objects; a dblp, Crossref or OpenAlex prefix must hold a few files (at most {INLINE_OBJECTS_MAX})")
            continue
        if inl is not None:
            # The inline list must be the whole prefix (review 08-2): exactly `objects` entries with
            # distinct keys, sizes summing to `bytes`, including meta/SHA256SUMS with its recorded hash.
            keys = [o["key"] for o in inl]
            sums = [o for o in inl if o["key"] == "meta/SHA256SUMS"]
            if (len(inl) != p["objects"] or len(set(keys)) != len(keys) or sum(o["bytes"] for o in inl) != p["bytes"]
                    or len(sums) != 1 or sums[0]["sha256"] != p["sha256sums_sha256"]):
                errs.append(f"raw-zone-upload.yaml: {pfx} objects_inline must list exactly its {p['objects']} objects "
                            f"(distinct keys, sizes summing to {p['bytes']}, meta/SHA256SUMS with sha256sums_sha256)")
            # Recompute the SHA256SUMS content from the inline list, in the order upload-manifest
            # writes it ("<sha256>  <key>\n" for every object except meta/SHA256SUMS), so a renamed,
            # added, dropped or reordered key cannot keep the recorded digest (review 09-1).
            sums_data = lines_bytes(f"{o['sha256']}  {o['key']}" for o in inl if o["key"] != "meta/SHA256SUMS")
            if sha256_bytes(sums_data) != p["sha256sums_sha256"] or (len(sums) == 1 and sums[0]["bytes"] != len(sums_data)):
                errs.append(f"raw-zone-upload.yaml: {pfx} objects_inline does not reproduce meta/SHA256SUMS "
                            "(its recomputed SHA-256 or size differs from sha256sums_sha256)")
            if p["dataset"] in ("crossref", "openalex"):
                odd = [k for k in keys if not k.startswith("meta/") and not k.endswith(".jsonl")]
                if odd:
                    errs.append(f"raw-zone-upload.yaml: {pfx} holds keys outside meta/ that are not .jsonl batches: {odd[:3]}")
        for o in inl or []:
            k = o["key"]
            if p["dataset"] == "dblp" and not k.startswith("meta/") and not k.endswith(".xml"):
                errs.append(f"raw-zone-upload.yaml: {pfx}{k} must be uncompressed .xml (a .gz is read by a single mapper)")
            if k.endswith(".gz") and p["dataset"] in ("dblp", "crossref", "openalex"):
                errs.append(f"raw-zone-upload.yaml: {pfx}{k} is compressed; upload uncompressed inputs")
            if k.endswith(".jsonl") and o["bytes"] > BATCH_MAX_BYTES:
                errs.append(f"raw-zone-upload.yaml: {pfx}{k} is {o['bytes']} bytes, above {BATCH_MAX_BYTES}")
    expect = {f"dblp/snapshot_date={pins['dblp_snapshot_date']}/{lab}/" for lab in LABELS}
    expect |= {f"crossref/snapshot_date={cr['snapshot_date']}/{lab}/" for lab in LABELS}
    expect |= {f"openalex/snapshot_date={ow['snapshot_date']}/{lab}/" for lab in LABELS}
    expect |= {f"orcid/snapshot_date={pins['orcid_snapshot_date']}/{lab}/" for lab in LABELS}
    if set(pmap) != expect:
        errs.append(f"raw-zone-upload.yaml: prefixes {sorted(set(pmap) ^ expect)} missing or unexpected")
    if upl["bucket"] != "${SCHOLARCHAIN_RAW_BUCKET}" or chk["bucket"] != "${SCHOLARCHAIN_RAW_BUCKET}":
        errs.append("raw-zone files must name the bucket only as ${SCHOLARCHAIN_RAW_BUCKET}")
    for lab, t in (("subset-v2-50k", t50), ("subset-v2-10k", t10)):
        p = pmap.get(f"dblp/snapshot_date={pins['dblp_snapshot_date']}/{lab}/") or {}
        inl = {o["key"]: o for o in p.get("objects_inline", [])}
        o = inl.get(f"dblp-{lab}.xml")
        if not o or o["sha256"] != t["sha256"] or o["bytes"] != t["bytes"]:
            errs.append(f"raw-zone-upload.yaml: the uploaded {lab} dblp XML is not the extracted file")
    # Every uploaded JSONL batch must be byte-for-byte the batch its retrieval (50K) or filter (10K)
    # record names (SHA-256 and size), and no other JSONL may sit in those prefixes (Hadoop globs
    # would ingest it). Review 07b-3.
    expected: dict[str, dict[str, tuple[str, int, str]]] = {}
    for nm, y in (("crossref-retrieval-subset-v2-50k.yaml", cr), ("openalex-works-retrieval-subset-v2-50k.yaml", ow),
                  ("openalex-entities-retrieval-subset-v2-50k.yaml", oe)):
        for e, r in y["entities"].items():
            for b in r["batches"]:
                expected.setdefault(y["prefix"], {})[f"{e}/{b['name']}"] = (b["sha256"], b["bytes"], nm)
    for ds, fd in flt["datasets"].items():
        if fd["prefix"] != f"{ds}/snapshot_date={fd['snapshot_date']}/subset-v2-10k/":
            errs.append(f"filter-subset-v2-10k.yaml: {ds} prefix {fd['prefix']!r} does not follow {ds}/snapshot_date=<d>/subset-v2-10k/")
        for e, r in fd["entities"].items():
            for b in r["batches"]:
                expected.setdefault(fd["prefix"], {})[f"{e}/{b['name']}"] = (b["sha256"], b["bytes"], "filter-subset-v2-10k.yaml")
    # Every Crossref and OpenAlex upload prefix must be named by a retrieval or filter record, so its
    # batches are compared and its stray-JSONL check runs (review 08-1).
    for pfx, p in sorted(pmap.items()):
        if p["dataset"] in ("crossref", "openalex") and pfx not in expected:
            errs.append(f"raw-zone-upload.yaml: {pfx} is not the prefix of any retrieval or filter record; its JSONL files cannot be checked")
    for pfx, exp in sorted(expected.items()):
        p = pmap.get(pfx)
        if p is None:
            errs.append(f"a retrieval or filter record names prefix {pfx}, which raw-zone-upload.yaml does not hold")
            continue
        inl = {o["key"]: o for o in p.get("objects_inline") or []}
        for k, (h, n, src) in sorted(exp.items()):
            o = inl.get(k)
            if not o or o["sha256"] != h or o["bytes"] != n:
                errs.append(f"raw-zone-upload.yaml: {pfx}{k} differs from its record in {src} (SHA-256 or size) or is missing")
        stray = sorted(k for k in inl if k.endswith(".jsonl") and not k.startswith("meta/") and k not in exp)
        if stray:
            errs.append(f"raw-zone-upload.yaml: {pfx} holds JSONL files that no retrieval or filter record names: {stray[:3]}")
    for lab in LABELS:
        t = ox["tiers"].get(lab) or {}
        p = pmap.get(f"orcid/snapshot_date={pins['orcid_snapshot_date']}/{lab}/") or {}
        if p and t and p["objects"] < t.get("objects", 0):
            errs.append(f"raw-zone-upload.yaml: orcid {lab} prefix holds fewer objects than were extracted")
    if chk["status"] != "pass":
        errs.append("raw-zone-check.yaml: status is not pass")
    cmap = {c["prefix"]: c for c in chk["prefixes"]}
    if set(cmap) != set(pmap):
        errs.append("raw-zone-check.yaml does not cover exactly the uploaded prefixes")
    for pfx, c in cmap.items():
        u = pmap.get(pfx)
        if u and (c.get("status") != "pass" or c.get("sha256sums_sha256") != u["sha256sums_sha256"]
                  or c.get("listed_objects") != u["objects"] or c.get("listed_bytes") != u["bytes"]):
            errs.append(f"raw-zone-check.yaml: {pfx} does not match the upload manifest")
    if any(m.get("status") != "pass" for m in chk["must_exist"]):
        errs.append("raw-zone-check.yaml: a must-exist object (the pinned DTD) failed")
    return errs


def cmd_validate_return(a) -> int:
    pins = load_yaml(Path(a.pins)) if a.pins else None
    errs = validate_return(Path(a.dir), allow_dirty=a.allow_dirty, template=a.templates, pins=pins)
    what = "templates" if a.templates else "return set"
    if errs:
        for e in errs:
            print(f"FAIL {e}")
        print(f"validate-return: {len(errs)} error(s) in the {what}")
        return 1
    print(f"validate-return: OK ({what}; {len(RETURN_FILES)} provenance files{'' if a.templates else ', cross-file checks, privacy scan'})")
    return 0


def cmd_preflight(a) -> int:
    preflight(*a.inputs)
    commit, tree = git_state()
    print(f"preflight: OK (commit {commit}, tree {tree}; inputs outside the checkout)")
    return 0


def cmd_privacy_scan(a) -> int:
    errs = []
    for f in a.files:
        p = Path(f)
        text = gzip.decompress(p.read_bytes()).decode("utf-8") if p.name.endswith(".gz") else p.read_text(encoding="utf-8")
        errs.extend(privacy_scan(text, p.name))
    for e in errs:
        print(f"FAIL {e}")
    return 1 if errs else 0


# ---------------------------------------------------------------------------
# CLI
# ---------------------------------------------------------------------------

def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sp = ap.add_subparsers(dest="cmd", required=True)

    def dblp_common(p):
        p.add_argument("--input", required=True)
        p.add_argument("--published-md5", required=True)
        p.add_argument("--source-url", required=True)
        p.add_argument("--snapshot", required=True)
        p.add_argument("--dtd", required=True)
        p.add_argument("--years", default="2010-2026")
        p.add_argument("--workdir", required=True)

    p = sp.add_parser("dblp-count")
    dblp_common(p)
    p.add_argument("--top", type=int, default=1500)
    p.set_defaults(fn=cmd_dblp_count)

    p = sp.add_parser("dblp-extract")
    dblp_common(p)
    p.add_argument("--v50", required=True)
    p.add_argument("--v10", required=True)
    p.set_defaults(fn=cmd_dblp_extract)

    p = sp.add_parser("bulk-fetch")
    p.add_argument("--source", choices=["crossref", "openalex-works", "openalex-entities"], required=True)
    p.add_argument("--requests")
    p.add_argument("--label", required=True)
    p.add_argument("--workdir", required=True)
    p.add_argument("--api-base")
    p.add_argument("--concurrency", type=int)
    p.add_argument("--rate", type=float)
    p.add_argument("--batch", action="store_true")
    p.add_argument("--entity-batch", action="store_true")
    p.add_argument("--snapshot-date")
    p.add_argument("--keep-abstracts", action="store_true")
    p.add_argument("--accept-failures", action="store_true")
    p.add_argument("--batch-records", type=int, default=200000)  # the 64 MB byte cap normally decides
    p.add_argument("--max-requests", type=int, default=150000)
    p.add_argument("--max-retries", type=int, default=6)
    p.add_argument("--circuit-breaker", type=int, default=50)
    p.add_argument("--item-cap", type=int, default=8388608)
    p.add_argument("--batch-cap", type=int, default=67108864)
    p.add_argument("--timeout", type=float, default=60.0)
    p.add_argument("--max-time", type=float, default=180.0)
    p.add_argument("--fast-retry", action="store_true", help=argparse.SUPPRESS)
    p.add_argument("--confirmed", action="store_true")
    p.set_defaults(fn=cmd_bulk_fetch)

    p = sp.add_parser("filter-subset")
    p.add_argument("--workdir", required=True)
    p.add_argument("--dois", required=True)
    p.add_argument("--batch-records", type=int, default=200000)
    p.set_defaults(fn=cmd_filter_subset)

    p = sp.add_parser("collect-orcid-ids")
    p.add_argument("--workdir", required=True)
    p.add_argument("--label", required=True)
    p.add_argument("--superset")
    p.set_defaults(fn=cmd_collect_orcid_ids)

    p = sp.add_parser("orcid-extract")
    p.add_argument("--workdir", required=True)
    p.add_argument("--archive", required=True)
    p.add_argument("--ids", action="append", required=True, help="LABEL[=FILE]")
    p.add_argument("--expect-bytes", type=int, required=True)
    p.add_argument("--expect-md5", required=True)
    p.add_argument("--snapshot-date", required=True)
    p.add_argument("--source-url", required=True)
    p.add_argument("--doi", required=True)
    p.add_argument("--max-record-bytes", type=int, default=16777216)
    p.add_argument("--max-rss-mib", type=int, default=2048)
    p.set_defaults(fn=cmd_orcid_extract)

    p = sp.add_parser("upload-manifest")
    p.add_argument("--workdir", required=True)
    p.add_argument("--manifest")
    p.set_defaults(fn=cmd_upload_manifest)

    p = sp.add_parser("raw-zone-plan")
    p.add_argument("--workdir", required=True)
    p.set_defaults(fn=cmd_raw_zone_plan)

    p = sp.add_parser("raw-zone-compare")
    p.add_argument("--workdir", required=True)
    p.add_argument("--plan", required=True)
    p.add_argument("--responses", required=True)
    p.set_defaults(fn=cmd_raw_zone_compare)

    p = sp.add_parser("validate-return")
    p.add_argument("dir")
    p.add_argument("--allow-dirty", action="store_true")
    p.add_argument("--templates", action="store_true")
    p.add_argument("--pins")
    p.set_defaults(fn=cmd_validate_return)

    p = sp.add_parser("preflight", help="refuse a dirty checkout or input files inside it (runbook step 0)")
    p.add_argument("inputs", nargs="*")
    p.set_defaults(fn=cmd_preflight)

    p = sp.add_parser("privacy-scan")
    p.add_argument("files", nargs="+")
    p.set_defaults(fn=cmd_privacy_scan)

    a = ap.parse_args(argv)
    try:
        return a.fn(a)
    except Refused as e:
        print(f"[sc_acquire] REFUSED: {e}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
