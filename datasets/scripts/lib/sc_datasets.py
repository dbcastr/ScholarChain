#!/usr/bin/env python3
"""ScholarChain dataset helper library and CLI. Owner: dataset-engineer.

Always invoked as `python3 -I -B datasets/scripts/lib/sc_datasets.py <command> ...` so that
no module is imported from the current directory or from a download directory, and no
bytecode (__pycache__/*.pyc) is written into the repository (-I implies -E, so
PYTHONDONTWRITEBYTECODE would be ignored; -B is required).
Downloaded files are treated as untrusted data: they are only read and parsed as
text/JSON/XML-by-regex, never executed and never interpreted as instructions.

Commands (see `--help` of each):
  dblp-select           deterministic messy-record sample from a bounded dblp.xml.gz prefix
  dblp-er-candidates    rank eligible dblp records by SHA-256(seed|key) (rule er-sample-v1)
  dblp-er-extract       write the chosen dblp records byte-identically
  er-keep-found         keep the first N ranked candidates that Crossref resolved
  er-estimate           count same-work cross-source name-equal mentions (a proxy; not the matcher)
  dblp-dois             list DOIs found in <ee> elements of a dblp sample
  orcid-select          deterministic sample of summary records from a bounded ORCID tar.gz prefix
  json-clean            normalize API JSON into JSON Lines (drops copyright-sensitive abstracts)
  openalex-summary      print per-entity record counts and byte sizes from an OpenAlex manifest
  openalex-smallest     list the smallest complete part files of an entity from a manifest
  openalex-full-plan    list exactly the manifest objects (key, size) that --full may transfer
  aws-object-meta       read an `aws s3api head-object|get-object` JSON response from stdin
  figshare-files        print name/size/md5/url for every file of a figshare article JSON
  sidecar               write the provenance sidecar for a sample file
  check-id              validate one identifier against datasets/schemas/identifiers.yaml
  doi-url-quote         normalize a DOI and percent-encode it for an HTTP API path
  doi-cache-key         injective, filename-safe cache key from the normalized DOI
  validate-manifest     check datasets/dataset-manifest.yaml for every required field
  validate-samples      check every sample listed in the manifest (hash, parse, identifiers)
"""

from __future__ import annotations

import argparse
import datetime as _dt
import gzip
import hashlib
import io
import json
import os
import re
import sys
import tarfile
import zlib
from pathlib import Path

HERE = Path(__file__).resolve().parent
DATASETS_DIR = HERE.parent.parent
REPO_ROOT = DATASETS_DIR.parent
IDENTIFIERS_YAML = DATASETS_DIR / "schemas" / "identifiers.yaml"

TBD = "TBD-at-retrieval"
# A sample may raise the default 256 KiB cap with a manifest `max_bytes`, never above 1 MiB.
SAMPLE_HARD_CEILING_BYTES = 1048576
# A sample group directory (conventions.sample_group_caps) never exceeds 4 MiB in total.
SAMPLE_GROUP_HARD_CEILING_BYTES = 4194304
UNVERIFIED_RE = re.compile(r"^UNVERIFIED: https?://\S+")


def _load_yaml(path: Path):
    try:
        import yaml  # type: ignore
    except ImportError:  # pragma: no cover - environment dependent
        sys.exit("ERROR: PyYAML is required (python3 -m pip install --user pyyaml)")
    with open(path, "r", encoding="utf-8") as fh:
        return yaml.safe_load(fh)


def sha256_of(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


# ---------------------------------------------------------------------------
# Identifier rules
# ---------------------------------------------------------------------------

def orcid_check_digit(base15: str) -> str:
    """ISO/IEC 7064 MOD 11-2, transcribed from ORCID-Source OrcidCheckDigitGenerator."""
    total = 0
    for ch in base15:
        total = (total + int(ch)) * 2
    remainder = total % 11
    result = (12 - remainder) % 11
    return "X" if result == 10 else str(result)


# Regex dialect: ASCII (identifiers.yaml `regex_dialect`). Every pattern is compiled with
# re.ASCII so that \d, \w, \s mean what java.util.regex means without UNICODE_CHARACTER_CLASS,
# which is what modules/core uses. Python's default Unicode \d accepts e.g. Arabic-Indic digits.
_RE_FLAGS = re.ASCII


def _java_trim(value: str) -> str:
    """Mirror java.lang.String.trim: strip leading/trailing code points <= U+0020 only."""
    i, j = 0, len(value)
    while i < j and value[i] <= " ":
        i += 1
    while j > i and value[j - 1] <= " ":
        j -= 1
    return value[i:j]


def id_forbidden_char(c: str) -> bool:
    """Mirror core IdText.isForbiddenChar: Java isWhitespace or isISOControl or isSpaceChar.

    That union is exactly the Unicode general categories Zs, Zl, Zp (space, line and paragraph
    separators) and Cc (U+0000-U+001F, U+007F-U+009F).
    """
    import unicodedata

    return unicodedata.category(c) in ("Zs", "Zl", "Zp", "Cc")


def orcid_valid(value: str) -> bool:
    v = _java_trim(value)
    for prefix in ("https://orcid.org/", "http://orcid.org/"):
        if v.startswith(prefix):
            v = v[len(prefix):]
            break
    if not re.fullmatch(r"([0-9]{4}-){3}[0-9]{3}[0-9X]", v, _RE_FLAGS):
        return False
    digits = v.replace("-", "")
    return orcid_check_digit(digits[:15]) == digits[15]


# Resolver URL prefixes (HTTP proxy form, DOI Handbook 3.5): the DOI name inside is
# percent-encoded, so it is percent-decoded. dx.doi.org is deprecated but still observed.
_DOI_URL_PREFIXES = ("https://doi.org/", "http://doi.org/", "https://dx.doi.org/", "http://dx.doi.org/")
# Presentation label (DOI Handbook 3.5 "Visual Media": "The 'doi:' label is not part of the DOI
# name value"): stripped, NOT percent-decoded, like a bare DOI name.
_DOI_LABEL_PREFIX = "doi:"
_DOI_SHAPE_RE = re.compile(r"10(\.[0-9]+)+/.+", _RE_FLAGS)


def _ascii_lower(s: str) -> str:
    return "".join(chr(ord(c) + 32) if "A" <= c <= "Z" else c for c in s)


def _percent_decode_strict(s: str) -> str | None:
    """RFC 3986 percent-decoding as UTF-8; None on a malformed escape or invalid UTF-8."""
    if "%" not in s:
        return s
    out = bytearray()
    i = 0
    hexdigits = "0123456789abcdefABCDEF"
    while i < len(s):
        c = s[i]
        if c == "%":
            if i + 2 >= len(s):
                return None
            hi, lo = s[i + 1], s[i + 2]
            if hi not in hexdigits or lo not in hexdigits:
                return None
            out.append(int(hi + lo, 16))
            i += 3
        else:
            nxt = s.find("%", i)
            end = len(s) if nxt < 0 else nxt
            try:
                out.extend(s[i:end].encode("utf-8"))
            except UnicodeEncodeError:  # lone surrogate
                return None
            i = end
    try:
        return out.decode("utf-8", errors="strict")
    except UnicodeDecodeError:
        return None


def _doi_shape_ok(v: str) -> bool:
    return bool(_DOI_SHAPE_RE.fullmatch(v)) and not any(id_forbidden_char(c) for c in v)


def doi_normalize(value: str) -> str | None:
    """Canonical DOI name per identifiers.yaml (identifiers-v2), mirroring core Doi.normalize.

    Reject unpaired surrogates; trim (Java String.trim); strip one resolver prefix (ASCII case-insensitive). Percent-decode as
    UTF-8 only for the resolver-URL forms (malformed escapes or invalid UTF-8 are rejected);
    bare names and the 'doi:' label are taken verbatim, so a literal '%' is kept. Require
    10(.[0-9]+)+/<suffix> (ASCII digits) with no Unicode whitespace or control characters;
    fold Basic Latin A-Z only. A result that is not a fixed point of normalization is rejected.
    """
    if value is None:
        return None
    # Unpaired UTF-16 surrogates (category Cs in a Python str) are not Unicode text: reject, as core does.
    if any("\ud800" <= c <= "\udfff" for c in value):
        return None
    v = _java_trim(value)
    url_form = False
    for p in _DOI_URL_PREFIXES + (_DOI_LABEL_PREFIX,):
        if _ascii_lower(v[: len(p)]) == p:
            v = v[len(p):]
            url_form = p != _DOI_LABEL_PREFIX
            break
    if url_form:
        decoded = _percent_decode_strict(v)
        if decoded is None:
            return None
        v = decoded
    if not _doi_shape_ok(v):
        return None
    out = _ascii_lower(v)
    if url_form and doi_normalize(out) != out:
        return None
    return out


def doi_is_canonical(value: str) -> bool:
    return value is not None and doi_normalize(value) == value


def doi_url_quote(doi: str, keep_slash: bool) -> str:
    """Percent-encode a DOI for an HTTP API path segment, from its UTF-8 bytes.

    Only RFC 3986 unreserved characters (ALPHA, DIGIT, '-', '.', '_', '~') stay literal, plus
    '/' when keep_slash is set (APIs that read prefix/suffix from the path). Everything else is
    %XX-encoded, including '#', '?', '%', '<', '>', ';', ':', ',' and spaces. This is stricter than
    the DOI Handbook 3.8 proxy-form algorithm, which keeps some sub-delims literal; encoding them
    too is safe for the Crossref, OpenAlex and OpenCitations APIs and avoids path-parameter
    parsing of ';'.
    """
    from urllib.parse import quote

    safe = "/" if keep_slash else ""
    return quote(doi, safe=safe, encoding="utf-8", errors="strict")


DOI_CACHE_KEY_MAX = 200


def doi_cache_key(doi: str) -> str | None:
    """Filename-safe, injective cache key for a DOI, or None when the DOI is invalid.

    The key is derived from the NORMALIZED DOI, so case variants and resolver-prefix variants of
    one DOI share a single cache entry. It is doi_url_quote(normalized, keep_slash=False): every
    byte outside the RFC 3986 unreserved set (including '/', ':' and '%') becomes %XX, which is
    injective and uses only [A-Za-z0-9._~%-]. A normalized DOI always starts with '10.', so the
    key never equals '.' or '..'. Keys longer than DOI_CACHE_KEY_MAX characters (file-name limits
    are about 255 bytes) are replaced by 'sha256-' + the hex SHA-256 of the normalized DOI's
    UTF-8 bytes; that namespace cannot collide with a quoted key, which always starts with '10.'.
    """
    d = doi_normalize(doi)
    if d is None:
        return None
    key = doi_url_quote(d, keep_slash=False)
    if len(key) > DOI_CACHE_KEY_MAX:
        key = "sha256-" + hashlib.sha256(d.encode("utf-8")).hexdigest()
    return key


def load_identifier_rules() -> dict:
    return _load_yaml(IDENTIFIERS_YAML)["identifiers"]


def check_identifier(kind: str, value: str, rules: dict | None = None) -> bool:
    rules = rules or load_identifier_rules()
    if kind not in rules:
        raise KeyError(f"unknown identifier kind {kind}")
    rule = rules[kind]
    if kind == "orcid":
        return orcid_valid(value)
    if kind == "doi":
        return doi_normalize(value) is not None
    pattern = rule.get("regex")
    flags = _RE_FLAGS | (re.IGNORECASE if rule.get("case_insensitive") else 0)
    if value is None or any(id_forbidden_char(c) for c in value):
        return False
    return bool(pattern and re.fullmatch(pattern, value, flags))


# ---------------------------------------------------------------------------
# dblp
# ---------------------------------------------------------------------------

DBLP_RECORD_RE = re.compile(
    r"<(article|inproceedings|proceedings|book|incollection|phdthesis|mastersthesis|www|data)"
    r"\s[^>]*>.*?</\1>",
    re.S,
)
DBLP_KEY_RE = re.compile(r'\bkey="([^"]+)"')

DBLP_CATEGORIES = [
    # (category id, predicate over record text)
    ("three_plus_authors_with_doi", lambda r: r.count("<author") >= 3 and "doi.org/" in r),
    ("author_orcid_attribute", lambda r: "orcid=" in r),
    ("homonym_number_suffix", lambda r: re.search(r"<author[^>]*>[^<]* \d{4}</author>", r) is not None),
    ("xml_entity_reference", lambda r: re.search(r"&[A-Za-z]+;", r) is not None),
    ("no_author_element", lambda r: "<author" not in r and "<editor" not in r),
    ("no_doi_ee", lambda r: "doi.org/" not in r),
    ("title_inline_markup", lambda r: re.search(r"<title>.*?<(i|sub|sup|tt)>", r, re.S) is not None),
    ("book_with_editors", lambda r: r.startswith("<book") and "<editor" in r),
    ("proceedings_record", lambda r: r.startswith("<proceedings")),
    ("multiple_ee", lambda r: r.count("<ee") >= 2),
    ("single_author_with_doi", lambda r: r.count("<author") == 1 and "doi.org/" in r),
]


def gunzip_prefix(data: bytes) -> bytes:
    """Decompress as much of a truncated gzip stream as possible."""
    d = zlib.decompressobj(wbits=31)
    out = io.BytesIO()
    try:
        out.write(d.decompress(data))
    except zlib.error:
        pass
    return out.getvalue()


def cmd_dblp_select(a) -> int:
    raw = Path(a.prefix_gz).read_bytes()
    xml = gunzip_prefix(raw)
    # The dump declares ISO-8859-1; non-ASCII names are mostly entity references.
    text = xml.decode("latin-1")
    header_m = re.match(r"(<\?xml[^>]*\?>\s*<!DOCTYPE[^>]*>)(?:\s*<!--.*?-->)*\s*(<dblp[^>]*>)", text, re.S)
    if not header_m:
        print("ERROR: prefix does not start with the dblp XML header", file=sys.stderr)
        return 2
    header = header_m.group(1) + "\n" + header_m.group(2)
    records = [m.group(0) for m in DBLP_RECORD_RE.finditer(text)]
    chosen: list[tuple[str, str]] = []
    seen: set[str] = set()
    for cat, pred in DBLP_CATEGORIES:
        n = 0
        for r in records:
            if n >= a.per_category or len(chosen) >= a.max_records:
                break
            key = DBLP_KEY_RE.search(r).group(1)
            if key in seen or not pred(r):
                continue
            chosen.append((cat, r))
            seen.add(key)
            n += 1
    body = "\n".join(r for _, r in chosen)
    out_text = header + "\n" + body + "\n</dblp>\n"
    Path(a.out).write_bytes(out_text.encode("latin-1"))
    with open(a.ids, "w", encoding="utf-8") as fh:
        fh.write("dblp_key\tselection_category\tdoi\n")
        for cat, r in chosen:
            key = DBLP_KEY_RE.search(r).group(1)
            dm = re.search(r"<ee[^>]*>https?://doi\.org/([^<]+)</ee>", r)
            fh.write(f"{key}\t{cat}\t{dm.group(1) if dm else ''}\n")
    print(f"dblp-select: {len(records)} complete records in prefix; kept {len(chosen)}", file=sys.stderr)
    return 0


ER_SAMPLE_TYPES = ("article", "inproceedings", "incollection")


def _er_rank(seed: str, key: str) -> str:
    return hashlib.sha256(f"{seed}|{key}".encode("utf-8")).hexdigest()


def _er_eligible_records(text: str, exclude: set[str]) -> list[tuple[str, str, str, str]]:
    """Eligible dblp records as (rank, key, doi, record text), sorted by rank (rule er-sample-v1).

    Eligible: article, inproceedings, or incollection; at least one <author>; a <year>; a valid DOI
    in an <ee> https://doi.org/ link; the key is not in the exclusion set. Nothing else is looked
    at: no names, no matcher output, no existing review queue, no synthetic record.
    """
    seen: set[str] = set()
    out = []
    for m in DBLP_RECORD_RE.finditer(text):
        r = m.group(0)
        if m.group(1) not in ER_SAMPLE_TYPES:
            continue
        key = DBLP_KEY_RE.search(r).group(1)
        if key in exclude or key in seen:
            continue
        if "<author" not in r or "<year>" not in r:
            continue
        dm = re.search(r"<ee[^>]*>https?://doi\.org/([^<]+)</ee>", r)
        doi = doi_normalize(dm.group(1)) if dm else None
        if not doi:
            continue
        seen.add(key)
        out.append((key, doi, r))
    return out


def cmd_dblp_er_candidates(a) -> int:
    """Print `rank\\tdblp_key\\tdoi` for the first --limit eligible records in rank order."""
    text = gunzip_prefix(Path(a.prefix_gz).read_bytes()).decode("latin-1")
    exclude: set[str] = set()
    for f in a.exclude_ids or []:
        lines = Path(f).read_text(encoding="utf-8").splitlines()
        exclude.update(ln.split("\t")[0] for ln in lines[1:] if ln.strip())
    recs = _er_eligible_records(text, exclude)
    rows = sorted((_er_rank(a.seed, k), k, d) for k, d, _ in recs)
    print(f"dblp-er-candidates: {len(recs)} eligible records in the prefix; emitting {min(a.limit, len(rows))}", file=sys.stderr)
    for rank, k, d in rows[: a.limit]:
        print(f"{rank}\t{k}\t{d}")
    return 0


def cmd_dblp_er_extract(a) -> int:
    """Write the chosen dblp records (byte-identical, file order) with the prefix's XML header."""
    text = gunzip_prefix(Path(a.prefix_gz).read_bytes()).decode("latin-1")
    header_m = re.match(r"(<\?xml[^>]*\?>\s*<!DOCTYPE[^>]*>)(?:\s*<!--.*?-->)*\s*(<dblp[^>]*>)", text, re.S)
    if not header_m:
        print("ERROR: prefix does not start with the dblp XML header", file=sys.stderr)
        return 2
    header = header_m.group(1) + "\n" + header_m.group(2)
    keys = [ln.split("\t")[0] for ln in Path(a.keys).read_text(encoding="utf-8").splitlines() if ln.strip()]
    want = set(keys)
    recs = _er_eligible_records(text, set())
    chosen = [(k, d, r) for k, d, r in recs if k in want]
    if len(chosen) != len(want):
        print(f"ERROR: {len(want) - len(chosen)} requested keys are not eligible records of the prefix", file=sys.stderr)
        return 2
    Path(a.out).write_bytes((header + "\n" + "\n".join(r for _, _, r in chosen) + "\n</dblp>\n").encode("latin-1"))
    with open(a.ids, "w", encoding="utf-8") as fh:
        fh.write("dblp_key\tdoi\n")
        for k, d, _ in chosen:
            fh.write(f"{k}\t{d}\n")
    print(f"dblp-er-extract: wrote {len(chosen)} records", file=sys.stderr)
    return 0


def cmd_er_keep_found(a) -> int:
    """From a ranked candidate list, print the first --n DOIs whose Crossref cache file exists."""
    kept = 0
    for ln in Path(a.candidates).read_text(encoding="utf-8").splitlines():
        if not ln.strip():
            continue
        rank, key, doi = ln.split("\t")
        cache = doi_cache_key(doi)
        if cache and (Path(a.crossref_dir) / f"work-{cache}.json").is_file():
            print(f"{key}\t{doi}")
            kept += 1
            if kept >= a.n:
                break
    if kept < a.n:
        print(f"ERROR: only {kept} of the requested {a.n} candidates were found in Crossref; raise --candidates", file=sys.stderr)
        return 2
    return 0


def _fold_name(s: str) -> str:
    import unicodedata
    s = unicodedata.normalize("NFKD", s)
    return "".join(c for c in s if not unicodedata.combining(c)).lower()


def _name_key(full: str, family: str | None = None, given: str | None = None) -> tuple[str, str]:
    """(family, first initial), folded. Counting heuristic only; this is not the matcher."""
    if family is None:
        full = re.sub(r"\s+\d{4}$", "", full.strip())
        parts = full.split()
        family = parts[-1] if parts else ""
        given = " ".join(parts[:-1])
    fam = re.sub(r"[^a-z]", "", _fold_name(family.split()[-1] if family.split() else ""))
    gi = re.sub(r"[^a-z]", "", _fold_name(given or ""))[:1]
    return fam, gi


def cmd_er_estimate(a) -> int:
    """Count same-work cross-source author-mention pairs with equal (family, first initial).

    A transparent upper-level proxy for the number of candidate pairs. It reads only sample
    files. It does not call the matcher and does not read scores or the review queue.
    """
    work: dict[str, dict[str, list[tuple[str, str]]]] = {}
    dtext = Path(a.dblp).read_bytes().decode("latin-1")
    for m in DBLP_RECORD_RE.finditer(dtext):
        r = m.group(0)
        dm = re.search(r"<ee[^>]*>https?://doi\.org/([^<]+)</ee>", r)
        doi = doi_normalize(dm.group(1)) if dm else None
        if not doi:
            continue
        names = [re.sub(r"&([A-Za-z])[a-z]+;", r"\1", n) for n in re.findall(r"<author[^>]*>([^<]*)</author>", r)]
        work.setdefault(doi, {})["dblp"] = [_name_key(n) for n in names]
    for ln in Path(a.crossref).read_text(encoding="utf-8").splitlines():
        if ln.strip():
            o = json.loads(ln)
            doi = doi_normalize(o.get("DOI", ""))
            work.setdefault(doi, {})["crossref"] = [
                _name_key(x.get("name", ""), x.get("family") or "", x.get("given") or "") if (x.get("family") or x.get("given")) else _name_key(x.get("name", ""))
                for x in o.get("author", [])
            ]
    for ln in Path(a.openalex).read_text(encoding="utf-8").splitlines():
        if ln.strip():
            o = json.loads(ln)
            doi = doi_normalize(str(o.get("doi") or ""))
            work.setdefault(doi, {})["openalex"] = [
                _name_key((au.get("author") or {}).get("display_name") or au.get("raw_author_name") or "")
                for au in o.get("authorships", [])
            ]
    total = {"crossref-dblp": 0, "crossref-openalex": 0, "dblp-openalex": 0}
    for doi, srcs in work.items():
        for s1, s2 in (("crossref", "dblp"), ("crossref", "openalex"), ("dblp", "openalex")):
            if s1 in srcs and s2 in srcs:
                for k1 in srcs[s1]:
                    for k2 in srcs[s2]:
                        if k1[0] and k1 == k2:
                            total[f"{s1}-{s2}"] += 1
    print(json.dumps({"works_with_any_source": len(work), "pairs": total, "all": sum(total.values())}, sort_keys=True))
    return 0


def cmd_dblp_dois(a) -> int:
    text = Path(a.sample).read_bytes().decode("latin-1")
    seen = []
    for m in re.finditer(r"<ee[^>]*>(https?://doi\.org/[^<]+)</ee>", text):
        d = doi_normalize(m.group(1))
        if d and d not in seen:
            seen.append(d)
    for d in seen[: a.limit]:
        print(d)
    return 0


# ---------------------------------------------------------------------------
# ORCID
# ---------------------------------------------------------------------------

# An actual e-mail entry (not the always-present <email:emails> container).
ORCID_EMAIL_RE = re.compile(r"<email:email[\s>]")

ORCID_FEATURES = [
    ("employment_and_works", lambda x: "<employment:employment-summary" in x and "<work:work-summary" in x),
    ("education_only", lambda x: "<education:education-summary" in x and "<employment:employment-summary" not in x),
    ("other_names", lambda x: "<other-name:content" in x),
    ("external_identifier", lambda x: "<external-identifier:external-identifier " in x),
    ("locked_record_error_document", lambda x: "<error:error" in x),
    ("name_not_public", lambda x: "<record:record" in x and "<personal-details:given-names" not in x),
    ("name_only_minimal", lambda x: "<personal-details:given-names" in x and "<activities:" not in x.replace("<activities:activities-summary", "")
     and "<work:work-summary" not in x and "<employment:employment-summary" not in x),
]


def iter_tar_stream(tf: tarfile.TarFile):
    """Iterate the members of a TarFile opened with mode "r|" in bounded memory.

    Never write `for m in tf` over a large archive. tarfile.open(mode="r|") hands its _Stream to
    TarFile as fileobj, so TarFile.stream stays False and TarFile.next() appends every TarInfo, PAX
    headers included, to tf.members (measured on CPython 3.14.4 and 3.15.2: about 0.7 KB per member
    with one small PAX record). Over the tens of millions of members of the ORCID summaries archive
    that list grew until an 11 GB WSL VM died (2026-11-23). Stream mode has no random access, so
    the list is never needed: it is emptied before every next(), and at most one TarInfo is held.
    """
    while True:
        tf.members.clear()
        m = tf.next()
        if m is None:
            tf.members.clear()
            return
        yield m


def _iter_tar_prefix(raw: bytes):
    """Yield (name, bytes) for every complete member of a truncated tar.gz prefix."""
    data = gunzip_prefix(raw)
    bio = io.BytesIO(data)
    try:
        with tarfile.open(fileobj=bio, mode="r|") as tf:
            for m in iter_tar_stream(tf):
                if not m.isfile():
                    continue
                fh = tf.extractfile(m)
                if fh is None:
                    continue
                content = fh.read()
                if len(content) != m.size:
                    return
                yield m.name, content
    except (tarfile.ReadError, EOFError):
        return


def cmd_orcid_select(a) -> int:
    raw = Path(a.prefix_gz).read_bytes()
    outdir = Path(a.outdir)
    outdir.mkdir(parents=True, exist_ok=True)
    members = [(n, c) for n, c in _iter_tar_prefix(raw) if n.endswith(".xml")]
    members.sort(key=lambda t: t[0])
    chosen: list[tuple[str, str, bytes]] = []
    seen = set()
    for feat, pred in ORCID_FEATURES:
        for name, content in members:
            if len(chosen) >= a.max_records:
                break
            if name in seen or len(content) > a.max_record_bytes:
                continue
            text = content.decode("utf-8", "replace")
            # Privacy: never sample a record that exposes a public e-mail address.
            if ORCID_EMAIL_RE.search(text):
                continue
            if pred(text):
                chosen.append((feat, name, content))
                seen.add(name)
                break
    with open(a.ids, "w", encoding="utf-8") as fh:
        fh.write("orcid\tselection_category\tsource_member\n")
        for feat, name, content in chosen:
            oid = Path(name).stem
            (outdir / f"{oid}.xml").write_bytes(content)
            fh.write(f"{oid}\t{feat}\t{name}\n")
    print(f"orcid-select: {len(members)} complete members in prefix; kept {len(chosen)}", file=sys.stderr)
    return 0


# ---------------------------------------------------------------------------
# JSON sources
# ---------------------------------------------------------------------------

DROP_FIELDS = {
    # Abstract text may be under publisher or author copyright (Crossref licensing page);
    # samples never carry abstracts. The pipeline decides abstract use per source license.
    "openalex": ("abstract_inverted_index",),
    "crossref": ("abstract",),
    "opencitations": (),
}


def cmd_json_clean(a) -> int:
    rows = []
    dropped = set()
    for p in a.inputs:
        obj = json.loads(Path(p).read_text(encoding="utf-8"))
        if a.kind == "crossref":
            obj = obj.get("message", obj)
        items = obj if isinstance(obj, list) else [obj]
        for it in items:
            if isinstance(it, dict):
                for f in DROP_FIELDS[a.kind]:
                    if f in it:
                        it.pop(f)
                        dropped.add(f)
            rows.append(it)
    key = {"openalex": "id", "crossref": "DOI", "opencitations": "oci"}[a.kind]
    rows.sort(key=lambda r: str(r.get(key, "")).lower() if isinstance(r, dict) else "")
    with open(a.out, "w", encoding="utf-8") as fh:
        for r in rows:
            fh.write(json.dumps(r, ensure_ascii=False, sort_keys=True) + "\n")
    print(f"json-clean: wrote {len(rows)} rows; dropped fields: {sorted(dropped) or 'none'}", file=sys.stderr)
    return 0


def cmd_openalex_summary(a) -> int:
    m = json.loads(Path(a.manifest).read_text(encoding="utf-8"))
    print(f"snapshot_date\t{m.get('date')}")
    print(f"total_record_count\t{m['meta']['record_count']}")
    print(f"total_content_length\t{m['meta']['content_length']}")
    for e in m.get("entities", []):
        if a.entity and e["entity"] not in a.entity:
            continue
        print(f"{e['entity']}\t{e['record_count']}\t{e['content_length']}\t{len(e['files'])} files")
    return 0


def cmd_openalex_smallest(a) -> int:
    m = json.loads(Path(a.manifest).read_text(encoding="utf-8"))
    files = m["files"] if "files" in m else next(e["files"] for e in m["entities"] if e["entity"] == a.entity)
    files = sorted(files, key=lambda f: (f["meta"]["content_length"], f["url"]))
    total = 0
    n = 0
    for f in files:
        size = f["meta"]["content_length"]
        if n >= a.n or total + size > a.max_bytes:
            break
        https = f["url"].replace("s3://openalex/", "https://openalex.s3.amazonaws.com/")
        print(f"{https}\t{size}\t{f['meta']['record_count']}")
        total += size
        n += 1
    return 0


OPENALEX_S3_PREFIX = "s3://openalex/"
# A relative object path below data/jsonl/<entity>/: '/'-separated segments that each start with an
# alphanumeric (so no empty, '.' or '..' segment and no leading '/'), using only [A-Za-z0-9._=-].
_OA_REL_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._=-]*(/[A-Za-z0-9][A-Za-z0-9._=-]*)*$")


def _int_field(v) -> int | None:
    return v if isinstance(v, int) and not isinstance(v, bool) and v >= 0 else None


def openalex_full_plan(manifest: dict, entities: list[str]) -> list[tuple[str, str, str, int]]:
    """Return (entity, s3 key, relative path, content_length) for every manifest-listed part file of
    the selected entities. Raises ValueError (fail closed) on an unknown entity, a URL outside
    s3://openalex/data/jsonl/<entity>/, an unsafe relative path, a duplicate key, a missing or
    non-integer size, or per-file sizes that do not sum to the entity's content_length."""
    by_name = {}
    for e in manifest.get("entities") or []:
        if isinstance(e, dict) and isinstance(e.get("entity"), str):
            by_name[e["entity"]] = e
    want: list[str] = []
    for name in entities:
        name = name.strip()
        if not name:
            raise ValueError("empty entity name in --entities")
        if name not in want:
            want.append(name)
    if not want:
        raise ValueError("no entities selected")
    plan: list[tuple[str, str, str, int]] = []
    seen: set[str] = set()
    for name in want:
        ent = by_name.get(name)
        if ent is None:
            raise ValueError(f"entity {name!r} is not in the snapshot manifest")
        declared = _int_field(ent.get("content_length"))
        if declared is None:
            raise ValueError(f"entity {name}: content_length missing or not a non-negative integer")
        files = ent.get("files")
        if not isinstance(files, list) or not files:
            raise ValueError(f"entity {name}: no files listed")
        prefix = f"{OPENALEX_S3_PREFIX}data/jsonl/{name}/"
        total = 0
        for f in files:
            url = f.get("url") if isinstance(f, dict) else None
            meta = f.get("meta") if isinstance(f, dict) else None
            size = _int_field(meta.get("content_length")) if isinstance(meta, dict) else None
            if not isinstance(url, str) or not url.startswith(prefix):
                raise ValueError(f"entity {name}: file URL {url!r} is outside {prefix}")
            rel = url[len(prefix):]
            if not _OA_REL_RE.match(rel):
                raise ValueError(f"entity {name}: unsafe object path {rel!r}")
            if size is None:
                raise ValueError(f"entity {name}: {url} has no non-negative integer meta.content_length")
            key = url[len(OPENALEX_S3_PREFIX):]
            if key in seen:
                raise ValueError(f"duplicate object in manifest: {url}")
            seen.add(key)
            plan.append((name, key, rel, size))
            total += size
        if total != declared:
            raise ValueError(f"entity {name}: listed file sizes sum to {total}, entity content_length is {declared}")
    return plan


def cmd_openalex_full_plan(a) -> int:
    m = json.loads(Path(a.manifest).read_text(encoding="utf-8"))
    try:
        plan = openalex_full_plan(m, a.entities.split(","))
    except ValueError as exc:
        print(f"openalex-full-plan: refused: {exc}", file=sys.stderr)
        return 1
    with open(a.out, "w", encoding="utf-8") as fh:
        for row in plan:
            fh.write("\t".join(str(x) for x in row) + "\n")
    print(sum(r[3] for r in plan))
    return 0


def cmd_aws_object_meta(a) -> int:
    """Print ContentLength<TAB>ETag<TAB>ContentRange ('-' when absent) from an s3api JSON response."""
    try:
        d = json.load(sys.stdin)
    except ValueError as exc:
        print(f"aws-object-meta: unparsable response: {exc}", file=sys.stderr)
        return 1
    n = _int_field(d.get("ContentLength")) if isinstance(d, dict) else None
    etag = d.get("ETag") if isinstance(d, dict) else None
    rng = d.get("ContentRange", "-") if isinstance(d, dict) else "-"
    if n is None or not isinstance(etag, str) or not re.fullmatch(r'"?[A-Za-z0-9-]+"?', etag):
        print("aws-object-meta: response lacks an integer ContentLength or a plain ETag", file=sys.stderr)
        return 1
    if not isinstance(rng, str) or not (rng == "-" or re.fullmatch(r"bytes \d+-\d+/\d+", rng)):
        print("aws-object-meta: malformed ContentRange", file=sys.stderr)
        return 1
    print(f"{n}\t{etag}\t{rng}")
    return 0


def cmd_figshare_files(a) -> int:
    d = json.loads(Path(a.json).read_text(encoding="utf-8"))
    print(f"# {d.get('title')} | published {d.get('published_date')} | license {d.get('license', {}).get('name')} | doi {d.get('doi')}")
    for f in d.get("files", []):
        md5 = f.get("supplied_md5") or f.get("computed_md5") or ""
        print(f"{f['name']}\t{f['size']}\t{md5}\t{f['download_url']}")
    return 0


# ---------------------------------------------------------------------------
# Provenance sidecars
# ---------------------------------------------------------------------------

def _yaml_scalar(v) -> str:
    if isinstance(v, bool):
        return "true" if v else "false"
    if isinstance(v, int):
        return str(v)
    return json.dumps(str(v), ensure_ascii=False)


def cmd_sidecar(a) -> int:
    sample = Path(a.sample)
    ids = []
    if a.ids_file:
        lines = Path(a.ids_file).read_text(encoding="utf-8").splitlines()
        ids = [ln.split("\t")[0] for ln in lines[1:] if ln.strip()]
    rel = os.path.relpath(sample.resolve(), REPO_ROOT)
    lines = [
        "# Provenance sidecar written by datasets/scripts/lib/sc_datasets.py sidecar. Do not hand-edit.",
        f"sample_file: {_yaml_scalar(rel)}",
        f"dataset: {_yaml_scalar(a.dataset)}",
        f"synthetic: {_yaml_scalar(a.synthetic == 'true')}",
        f"license: {_yaml_scalar(a.license)}",
        f"license_url: {_yaml_scalar(a.license_url)}",
        f"source_snapshot: {_yaml_scalar(a.snapshot)}",
        "source_urls:",
        *[f"  - {_yaml_scalar(u)}" for u in a.source_url],
        f"retrieved_at_utc: {_yaml_scalar(a.retrieved_at or _dt.datetime.now(_dt.timezone.utc).strftime('%Y-%m-%dT%H:%M:%SZ'))}",
        f"generator: {_yaml_scalar(a.generator)}",
        f"sha256: {_yaml_scalar(sha256_of(sample))}",
        f"bytes: {sample.stat().st_size}",
        f"record_count: {len(ids) if ids else a.record_count}",
    ]
    if a.ids_file and Path(a.ids_file).resolve().is_relative_to(REPO_ROOT):
        lines.append(f"source_record_ids_file: {_yaml_scalar(os.path.relpath(Path(a.ids_file).resolve(), REPO_ROOT))}")
    if ids:
        lines.append("source_record_ids:")
        lines.extend(f"  - {_yaml_scalar(i)}" for i in ids)
    else:
        lines.append("source_record_ids: []")
    if a.modification:
        lines.append("modifications:")
        lines.extend(f"  - {_yaml_scalar(m)}" for m in a.modification)
    else:
        lines.append("modifications: []")
    Path(a.out).write_text("\n".join(lines) + "\n", encoding="utf-8")
    return 0


# ---------------------------------------------------------------------------
# Manifest validation
# ---------------------------------------------------------------------------

REQUIRED_DATASET_FIELDS = {
    # spec "Dataset manifest" bullet -> manifest path(s)
    "name": "name",
    "purpose": "purpose",
    "analytical_role": "analytical_role",
    "official_source": "official_source.homepage",
    "documentation_links": "official_source.documentation",
    "license": "license.name",
    "license_url": "license.url",
    "license_verified_from": "license.verified_from",
    "snapshot": "snapshot.snapshot_id",
    "snapshot_date": "snapshot.snapshot_date",
    "retrieval_date": "snapshot.retrieval_date",
    "retrieval_script": "retrieval.script",
    "retrieval_sample_command": "retrieval.sample_command",
    "retrieval_full_command": "retrieval.full_command",
    "api_key_required": "retrieval.api_key_required",
    "file_format": "format.record_format",
    "compression": "format.compression",
    "expected_size": "size.expected",
    "observed_size": "size.observed",
    "size_estimate_for_subset": "size.selected_subset_estimate",
    "s3_raw_prefix": "storage.raw_prefix",
    "integrity_record": "integrity.sha256",
    "etag_policy": "integrity.etag_policy",
    "schema_version": "schema.schema_version",
    "schema_notes": "schema.notes",
    "identifiers": "identifiers",
    "subset_rule": "subset.rule",
    "update_strategy": "update.incremental_strategy",
    "update_cadence": "update.cadence",
    "linkage_fields": "linkage_fields",
    "privacy": "privacy",
    "limitations": "limitations",
    "samples": "samples",
    "validation_commands": "validation",
    "owning_agent": "owning_agent",
}

S3_PREFIX_RE = re.compile(r"^s3://\$\{SCHOLARCHAIN_RAW_BUCKET\}/[a-z0-9_\-]+/snapshot_date=(\d{4}-\d{2}-\d{2}|YYYY-MM-DD)/$", re.ASCII)
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
DATE_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$", re.ASCII)
SECRET_PATTERNS = [
    re.compile(r"AKIA[0-9A-Z]{16}"),
    re.compile(r"(?i)(api[_-]?key|token|secret|password)\s*[:=]\s*['\"]?[A-Za-z0-9/+_\-]{16,}"),
    re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}"),
]
ALLOWED_EMAILS = {"noreply@example.org"}


def _get(d, path):
    cur = d
    for part in path.split("."):
        if not isinstance(cur, dict) or part not in cur:
            return None
        cur = cur[part]
    return cur


def _empty(v) -> bool:
    return v is None or (isinstance(v, (str, list, dict)) and len(v) == 0)


def _is_marked(v: str) -> bool:
    return v == TBD or bool(UNVERIFIED_RE.match(v))


def validate_manifest(path: Path, check_files: bool = True, root: Path = REPO_ROOT) -> list[str]:
    errs: list[str] = []
    text = path.read_text(encoding="utf-8")
    for pat in SECRET_PATTERNS:
        for m in pat.finditer(text):
            if m.group(0) in ALLOWED_EMAILS:
                continue
            errs.append(f"possible secret or personal contact in manifest: {m.group(0)[:24]}...")
    if re.search(r"s3://(?!\$\{SCHOLARCHAIN_RAW_BUCKET\}|openalex[/\"]|openalex-snapshots/)[a-z0-9.\-]+", text):
        errs.append("hardcoded S3 bucket found; raw prefixes must use ${SCHOLARCHAIN_RAW_BUCKET}")
    m = _load_yaml(path)
    if not isinstance(m, dict):
        return ["manifest is not a mapping"]
    for top in ("manifest_schema", "manifest_version", "owning_agent", "conventions", "datasets", "portfolio"):
        if top not in m:
            errs.append(f"missing top-level field: {top}")
    datasets = m.get("datasets") or {}
    if "dblp" not in datasets:
        errs.append("dblp dataset entry is mandatory")
    required_enrichment = [k for k, v in datasets.items() if k != "dblp" and isinstance(v, dict) and v.get("required") is True]
    if len(required_enrichment) < 3:
        errs.append(f"at least three required enrichment datasets needed, found {len(required_enrichment)}")
    for ds_id, ds in datasets.items():
        where = f"datasets.{ds_id}"
        if not isinstance(ds, dict):
            errs.append(f"{where}: entry is not a mapping")
            continue
        if not isinstance(ds.get("required"), bool):
            errs.append(f"{where}.required must be true or false")
        for label, p in REQUIRED_DATASET_FIELDS.items():
            if _empty(_get(ds, p)):
                errs.append(f"{where}.{p}: missing required field ({label})")
        if ds.get("owning_agent") != "dataset-engineer":
            errs.append(f"{where}.owning_agent must be dataset-engineer")
        # License must be verified or explicitly marked.
        lic = ds.get("license") or {}
        vf = lic.get("verified_from")
        if isinstance(vf, str) and not (vf.startswith("https://") or UNVERIFIED_RE.match(vf)):
            errs.append(f"{where}.license.verified_from must be an https URL or 'UNVERIFIED: <url>'")
        if isinstance(vf, list) and not all(isinstance(x, str) and x.startswith("https://") for x in vf):
            errs.append(f"{where}.license.verified_from entries must be https URLs")
        if lic.get("verified") not in (True, False):
            errs.append(f"{where}.license.verified must be true or false")
        # S3 prefix parameterized.
        rp = _get(ds, "storage.raw_prefix")
        if isinstance(rp, str) and not S3_PREFIX_RE.match(rp):
            errs.append(f"{where}.storage.raw_prefix '{rp}' must match s3://${{SCHOLARCHAIN_RAW_BUCKET}}/<dataset>/snapshot_date=YYYY-MM-DD/")
        # Snapshot dates.
        for p in ("snapshot.snapshot_date", "snapshot.retrieval_date"):
            v = _get(ds, p)
            if isinstance(v, str) and not (DATE_RE.match(v) or _is_marked(v)):
                errs.append(f"{where}.{p} must be YYYY-MM-DD, {TBD}, or 'UNVERIFIED: <url>'")
            elif not isinstance(v, str) and v is not None:
                errs.append(f"{where}.{p} must be a quoted string")
        # Integrity: real sha256 or explicit marker; never a placeholder that looks real.
        sha = _get(ds, "integrity.sha256")
        if isinstance(sha, str) and not (SHA256_RE.match(sha) or _is_marked(sha)):
            errs.append(f"{where}.integrity.sha256 must be 64 lowercase hex chars or {TBD}")
        pub = _get(ds, "integrity.published_checksums") or []
        for i, c in enumerate(pub):
            if not isinstance(c, dict) or not {"algorithm", "value", "file", "source_url"} <= set(c):
                errs.append(f"{where}.integrity.published_checksums[{i}] needs algorithm, value, file, source_url")
            elif c["algorithm"] == "md5" and not re.fullmatch(r"[0-9a-f]{32}", str(c["value"])):
                errs.append(f"{where}.integrity.published_checksums[{i}] md5 value malformed")
        # Sizes.
        for p in ("size.expected", "size.observed"):
            v = _get(ds, p)
            if isinstance(v, dict):
                b = v.get("bytes")
                if not (isinstance(b, int) or (isinstance(b, str) and _is_marked(b))):
                    errs.append(f"{where}.{p}.bytes must be an integer or {TBD}/UNVERIFIED marker")
                if isinstance(b, int) and _empty(v.get("source")):
                    errs.append(f"{where}.{p}.source is required when bytes is a number")
        # API keys: only environment variable names.
        if _get(ds, "retrieval.api_key_required") is True and _empty(_get(ds, "retrieval.api_key_env_var")):
            errs.append(f"{where}.retrieval.api_key_env_var required when an API key is required")
        # Linkage fields and identifiers.
        if not isinstance(ds.get("linkage_fields"), list):
            errs.append(f"{where}.linkage_fields must be a list")
        idr = load_identifier_rules()
        for i, ident in enumerate(ds.get("identifiers") or []):
            if not isinstance(ident, dict) or ident.get("kind") not in idr:
                errs.append(f"{where}.identifiers[{i}].kind must be one of datasets/schemas/identifiers.yaml")
        # Scripts and schema files exist.
        if check_files:
            for p in ("retrieval.script", "schema.notes"):
                v = _get(ds, p)
                if isinstance(v, str) and not (root / v).is_file():
                    errs.append(f"{where}.{p}: file not found: {v}")
            for i, s in enumerate(ds.get("samples") or []):
                for k in ("path", "provenance", "synthetic", "license"):
                    if k not in s:
                        errs.append(f"{where}.samples[{i}] missing {k}")
                for k in ("path", "provenance"):
                    if isinstance(s.get(k), str) and not (root / s[k]).is_file():
                        errs.append(f"{where}.samples[{i}].{k}: file not found: {s[k]}")
        # Validation commands are a non-empty list of strings.
        val = ds.get("validation")
        if isinstance(val, list) and not all(isinstance(x, str) and x.strip() for x in val):
            errs.append(f"{where}.validation must be a list of command strings")
        if ds_id == "dblp":
            errs.extend(_validate_dblp_dtd_pin(ds, where))
    return errs


DBLP_DTD_NAME_RE = re.compile(r"dblp-([0-9]{4})-([0-9]{2})-([0-9]{2})\.dtd", re.ASCII)
DBLP_DOCTYPE_RE = re.compile(r'<!DOCTYPE\s+dblp\s+SYSTEM\s+"([^"]+)"', re.ASCII)


def dblp_doctype_system_id(text: str) -> str | None:
    """System ID of the <!DOCTYPE dblp SYSTEM "..."> declaration in the prolog, if any."""
    m = DBLP_DOCTYPE_RE.search(text[:4096])
    return m.group(1) if m else None


def _validate_dblp_dtd_pin(ds: dict, where: str) -> list[str]:
    """The DTD named by the snapshot DOCTYPE must be pinned (name, URL, hashes) and stored."""
    errs: list[str] = []
    dtd = _get(ds, "schema.dtd")
    if not isinstance(dtd, dict):
        return [f"{where}.schema.dtd: missing pinned DTD (system_id, source_url, sha256, md5)"]
    sid = dtd.get("system_id")
    nm = DBLP_DTD_NAME_RE.fullmatch(sid) if isinstance(sid, str) else None
    if not nm:
        return [f"{where}.schema.dtd.system_id must be the DOCTYPE system ID dblp-YYYY-MM-DD.dtd, got {sid!r}"]
    if not SHA256_RE.match(str(dtd.get("sha256", ""))):
        errs.append(f"{where}.schema.dtd.sha256 must be 64 lowercase hex chars")
    if not re.fullmatch(r"[0-9a-f]{32}", str(dtd.get("md5", ""))):
        errs.append(f"{where}.schema.dtd.md5 must be 32 lowercase hex chars")
    src = dtd.get("source_url")
    if not (isinstance(src, str) and src.startswith("https://") and src.endswith("/" + sid)):
        errs.append(f"{where}.schema.dtd.source_url must be an https URL ending in /{sid}")
    expected_sv = f"dblp-dtd-{nm.group(1)}-{nm.group(2)}-{nm.group(3)}"
    if _get(ds, "schema.schema_version") != expected_sv:
        errs.append(f"{where}.schema.schema_version must be {expected_sv} (derived from schema.dtd.system_id {sid})")
    if _get(ds, "schema.upstream_schema") != src:
        errs.append(f"{where}.schema.upstream_schema must equal schema.dtd.source_url")
    objs = _get(ds, "storage.objects") or []
    if sid not in objs:
        errs.append(f"{where}.storage.objects must store the DTD under its DOCTYPE system ID {sid}")
    if "dblp.dtd" in objs:
        errs.append(f"{where}.storage.objects must not store the rolling dblp.dtd; the DOCTYPE names {sid}")
    pub = [c for c in (_get(ds, "integrity.published_checksums") or []) if isinstance(c, dict) and c.get("file") == sid]
    if not pub:
        errs.append(f"{where}.integrity.published_checksums needs the published md5 of {sid}")
    elif any(c.get("value") != dtd.get("md5") for c in pub):
        errs.append(f"{where}.integrity.published_checksums md5 of {sid} differs from schema.dtd.md5")
    return errs


def cmd_validate_manifest(a) -> int:
    errs = validate_manifest(Path(a.manifest), check_files=not a.no_file_checks)
    if errs:
        for e in errs:
            print(f"FAIL {e}")
        print(f"validate-manifest: {len(errs)} error(s) in {a.manifest}")
        return 1
    m = _load_yaml(Path(a.manifest))
    n = len(m["datasets"])
    req = sum(1 for v in m["datasets"].values() if v.get("required"))
    print(f"validate-manifest: OK ({n} datasets, {req} required, all {len(REQUIRED_DATASET_FIELDS)} required fields present per dataset)")
    return 0


# ---------------------------------------------------------------------------
# Sample validation
# ---------------------------------------------------------------------------

def _validate_sample_content(ds_id: str, path: Path, rules: dict, dtd_pin: dict | None = None) -> list[str]:
    errs = []
    if path.suffix == ".xml" and ds_id == "dblp":
        text = path.read_bytes().decode("latin-1")
        if not text.lstrip().startswith("<?xml"):
            errs.append(f"{path}: missing XML declaration")
        sid = dblp_doctype_system_id(text)
        pinned = (dtd_pin or {}).get("system_id")
        if sid is None:
            errs.append(f"{path}: no <!DOCTYPE dblp SYSTEM \"...\"> declaration")
        elif sid != pinned:
            errs.append(f"{path}: DOCTYPE system ID {sid!r} is not the pinned DTD {pinned!r} (manifest dblp.schema.dtd.system_id)")
        recs = list(DBLP_RECORD_RE.finditer(text))
        if not recs:
            errs.append(f"{path}: no dblp records")
        for r in recs:
            km = DBLP_KEY_RE.search(r.group(0))
            if not km or not check_identifier("dblp_key", km.group(1), rules):
                errs.append(f"{path}: malformed dblp key in record starting {r.group(0)[:60]!r}")
            for om in re.finditer(r'orcid="([^"]+)"', r.group(0)):
                if not orcid_valid(om.group(1)) and "INVALID-BY-DESIGN" not in r.group(0):
                    errs.append(f"{path}: invalid ORCID {om.group(1)} in {km.group(1) if km else '?'}")
    elif path.suffix == ".xml" and ds_id == "orcid":
        text = path.read_text(encoding="utf-8")
        if "<error:error" in text:
            # Locked or deactivated records are shipped as error documents naming the iD.
            pm = re.search(r"https://orcid\.org/((?:\d{4}-){3}\d{3}[\dX])", text)
        else:
            pm = re.search(r"<common:path>([^<]+)</common:path>", text)
        if not pm:
            errs.append(f"{path}: no ORCID iD (common:path or error-document URI)")
        elif not orcid_valid(pm.group(1)) and "INVALID-BY-DESIGN" not in text:
            errs.append(f"{path}: invalid ORCID iD {pm.group(1)}")
        if ORCID_EMAIL_RE.search(text):
            errs.append(f"{path}: ORCID sample must not contain a public e-mail element")
    elif path.suffix == ".jsonl":
        for n, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
            if not line.strip():
                continue
            try:
                obj = json.loads(line)
            except json.JSONDecodeError as e:
                errs.append(f"{path}:{n}: invalid JSON ({e})")
                continue
            if ds_id == "openalex" and isinstance(obj, dict):
                oid = str(obj.get("id", ""))
                if not check_identifier("openalex_id", oid, rules):
                    errs.append(f"{path}:{n}: malformed OpenAlex id {oid!r}")
                if "abstract_inverted_index" in obj:
                    errs.append(f"{path}:{n}: abstracts must be stripped from samples")
            if ds_id == "crossref" and isinstance(obj, dict):
                if doi_normalize(str(obj.get("DOI", ""))) is None:
                    errs.append(f"{path}:{n}: malformed DOI {obj.get('DOI')!r}")
                if "abstract" in obj:
                    errs.append(f"{path}:{n}: abstracts must be stripped from samples")
            if ds_id == "opencitations" and isinstance(obj, dict):
                if not check_identifier("oci", str(obj.get("oci", "")), rules):
                    errs.append(f"{path}:{n}: malformed OCI {obj.get('oci')!r}")
    elif path.suffix == ".tsv":
        pass
    return errs


def validate_samples(manifest: Path, root: Path = REPO_ROOT, max_sample_bytes: int = 262144) -> tuple[list[str], int]:
    m = _load_yaml(manifest)
    rules = load_identifier_rules()
    errs: list[str] = []
    count = 0
    for ds_id, ds in (m.get("datasets") or {}).items():
        for s in ds.get("samples") or []:
            p = root / s["path"]
            prov_p = root / s["provenance"]
            if not p.is_file() or not prov_p.is_file():
                errs.append(f"{ds_id}: sample or provenance missing: {s['path']}")
                continue
            prov = _load_yaml(prov_p)
            for k in ("sha256", "license", "synthetic", "source_urls", "source_record_ids", "dataset"):
                if k not in prov:
                    errs.append(f"{prov_p}: missing {k}")
            if prov.get("sha256") != sha256_of(p):
                errs.append(f"{p}: sha256 does not match provenance sidecar (regenerate the sidecar)")
            if bool(prov.get("synthetic")) != bool(s.get("synthetic")):
                errs.append(f"{p}: synthetic flag differs between manifest and sidecar")
            if prov.get("dataset") != ds_id:
                errs.append(f"{p}: sidecar dataset {prov.get('dataset')!r} != {ds_id}")
            if s.get("synthetic"):
                head = p.read_text(encoding="utf-8", errors="replace")[:600]
                if "SYNTHETIC" not in head:
                    errs.append(f"{p}: synthetic sample must say SYNTHETIC in its first lines")
            cap = max_sample_bytes
            if "max_bytes" in s:
                # A per-sample override must be an integer, may only raise the default cap, and
                # never exceeds the hard ceiling.
                mb = s["max_bytes"]
                if not isinstance(mb, int) or isinstance(mb, bool) or not (max_sample_bytes <= mb <= SAMPLE_HARD_CEILING_BYTES):
                    errs.append(f"{p}: max_bytes must be an integer within [{max_sample_bytes}, {SAMPLE_HARD_CEILING_BYTES}]")
                else:
                    cap = mb
            if p.stat().st_size > cap:
                errs.append(f"{p}: {p.stat().st_size} bytes exceeds sample cap {cap}")
            errs.extend(_validate_sample_content(ds_id, p, rules, _get(ds, "schema.dtd")))
            count += 1
    # Group caps: total bytes of every file under a sample group directory.
    for rel, cap in ((m.get("conventions") or {}).get("sample_group_caps") or {}).items():
        d = root / rel
        total = sum(f.stat().st_size for f in d.rglob("*") if f.is_file()) if d.is_dir() else 0
        if not isinstance(cap, int) or isinstance(cap, bool) or cap <= 0 or cap > SAMPLE_GROUP_HARD_CEILING_BYTES:
            errs.append(f"conventions.sample_group_caps[{rel}] must be an integer within (0, {SAMPLE_GROUP_HARD_CEILING_BYTES}]")
        elif total > cap:
            errs.append(f"{rel}: {total} bytes in total exceeds group cap {cap}")
    return errs, count


def cmd_validate_samples(a) -> int:
    errs, count = validate_samples(Path(a.manifest), max_sample_bytes=a.max_sample_bytes)
    if errs:
        for e in errs:
            print(f"FAIL {e}")
        print(f"validate-samples: {len(errs)} error(s)")
        return 1
    print(f"validate-samples: OK ({count} sample files; hashes, provenance, identifiers, and privacy checks pass)")
    return 0


def cmd_check_id(a) -> int:
    ok = check_identifier(a.kind, a.value)
    print(("valid" if ok else "invalid") + f" {a.kind} {a.value}")
    if ok and a.kind == "doi":
        print(f"normalized {doi_normalize(a.value)}")
    return 0 if ok else 1


def cmd_doi_url_quote(a) -> int:
    d = doi_normalize(a.doi)
    if d is None:
        print(f"invalid DOI {a.doi!r}", file=sys.stderr)
        return 1
    print(doi_url_quote(d, keep_slash=a.keep_slash))
    return 0


def cmd_doi_cache_key(a) -> int:
    k = doi_cache_key(a.doi)
    if k is None:
        print(f"invalid DOI {a.doi!r}", file=sys.stderr)
        return 1
    print(k)
    return 0


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sp = ap.add_subparsers(dest="cmd", required=True)

    p = sp.add_parser("dblp-select")
    p.add_argument("--prefix-gz", required=True)
    p.add_argument("--out", required=True)
    p.add_argument("--ids", required=True)
    p.add_argument("--per-category", type=int, default=2)
    p.add_argument("--max-records", type=int, default=24)
    p.set_defaults(fn=cmd_dblp_select)

    p = sp.add_parser("dblp-er-candidates")
    p.add_argument("--prefix-gz", required=True)
    p.add_argument("--seed", required=True)
    p.add_argument("--limit", type=int, required=True)
    p.add_argument("--exclude-ids", action="append")
    p.set_defaults(fn=cmd_dblp_er_candidates)

    p = sp.add_parser("dblp-er-extract")
    p.add_argument("--prefix-gz", required=True)
    p.add_argument("--keys", required=True)
    p.add_argument("--out", required=True)
    p.add_argument("--ids", required=True)
    p.set_defaults(fn=cmd_dblp_er_extract)

    p = sp.add_parser("er-keep-found")
    p.add_argument("--candidates", required=True)
    p.add_argument("--crossref-dir", required=True)
    p.add_argument("--n", type=int, required=True)
    p.set_defaults(fn=cmd_er_keep_found)

    p = sp.add_parser("er-estimate")
    p.add_argument("--dblp", required=True)
    p.add_argument("--crossref", required=True)
    p.add_argument("--openalex", required=True)
    p.set_defaults(fn=cmd_er_estimate)

    p = sp.add_parser("dblp-dois")
    p.add_argument("--sample", required=True)
    p.add_argument("--limit", type=int, default=10)
    p.set_defaults(fn=cmd_dblp_dois)

    p = sp.add_parser("orcid-select")
    p.add_argument("--prefix-gz", required=True)
    p.add_argument("--outdir", required=True)
    p.add_argument("--ids", required=True)
    p.add_argument("--max-records", type=int, default=6)
    p.add_argument("--max-record-bytes", type=int, default=40000)
    p.set_defaults(fn=cmd_orcid_select)

    p = sp.add_parser("json-clean")
    p.add_argument("--kind", choices=sorted(DROP_FIELDS), required=True)
    p.add_argument("--out", required=True)
    p.add_argument("inputs", nargs="+")
    p.set_defaults(fn=cmd_json_clean)

    p = sp.add_parser("openalex-summary")
    p.add_argument("--manifest", required=True)
    p.add_argument("--entity", action="append")
    p.set_defaults(fn=cmd_openalex_summary)

    p = sp.add_parser("openalex-smallest")
    p.add_argument("--manifest", required=True)
    p.add_argument("--entity", required=True)
    p.add_argument("--n", type=int, default=2)
    p.add_argument("--max-bytes", type=int, default=262144)
    p.set_defaults(fn=cmd_openalex_smallest)

    p = sp.add_parser("openalex-full-plan")
    p.add_argument("--manifest", required=True)
    p.add_argument("--entities", required=True)
    p.add_argument("--out", required=True)
    p.set_defaults(fn=cmd_openalex_full_plan)

    p = sp.add_parser("aws-object-meta")
    p.set_defaults(fn=cmd_aws_object_meta)

    p = sp.add_parser("figshare-files")
    p.add_argument("--json", required=True)
    p.set_defaults(fn=cmd_figshare_files)

    p = sp.add_parser("sidecar")
    p.add_argument("--sample", required=True)
    p.add_argument("--out", required=True)
    p.add_argument("--dataset", required=True)
    p.add_argument("--synthetic", choices=["true", "false"], required=True)
    p.add_argument("--license", required=True)
    p.add_argument("--license-url", required=True)
    p.add_argument("--snapshot", required=True)
    p.add_argument("--source-url", action="append", required=True)
    p.add_argument("--ids-file")
    p.add_argument("--record-count", type=int, default=0)
    p.add_argument("--retrieved-at")
    p.add_argument("--generator", required=True)
    p.add_argument("--modification", action="append")
    p.set_defaults(fn=cmd_sidecar)

    p = sp.add_parser("check-id")
    p.add_argument("kind")
    p.add_argument("value")
    p.set_defaults(fn=cmd_check_id)

    p = sp.add_parser("doi-url-quote")
    p.add_argument("doi")
    p.add_argument("--keep-slash", action="store_true")
    p.set_defaults(fn=cmd_doi_url_quote)

    p = sp.add_parser("doi-cache-key")
    p.add_argument("doi")
    p.set_defaults(fn=cmd_doi_cache_key)

    p = sp.add_parser("validate-manifest")
    p.add_argument("--manifest", default=str(DATASETS_DIR / "dataset-manifest.yaml"))
    p.add_argument("--no-file-checks", action="store_true")
    p.set_defaults(fn=cmd_validate_manifest)

    p = sp.add_parser("validate-samples")
    p.add_argument("--manifest", default=str(DATASETS_DIR / "dataset-manifest.yaml"))
    p.add_argument("--max-sample-bytes", type=int, default=262144)
    p.set_defaults(fn=cmd_validate_samples)

    a = ap.parse_args(argv)
    return a.fn(a)


if __name__ == "__main__":
    sys.exit(main())
