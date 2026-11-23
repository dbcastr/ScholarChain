#!/usr/bin/env python3
"""Unit tests for datasets/scripts/lib/sc_acquire.py (subset-v2 tools). Owner: dataset-engineer.

Run through datasets/scripts/tests/run-validator-tests.sh. No network. Every case would fail if the
behavior it names were removed or weakened; tests/test-subset-v2.sh covers the scripts end to end.
"""

from __future__ import annotations

import gzip
import hashlib
import importlib.util
import io
import shutil
import sys
import tempfile
import traceback
import urllib.error
import urllib.request
from pathlib import Path

sys.dont_write_bytecode = True
HERE = Path(__file__).resolve().parent
LIB = HERE.parent / "lib" / "sc_acquire.py"
_s = importlib.util.spec_from_file_location("sc_acquire", LIB)
acq = importlib.util.module_from_spec(_s)
_s.loader.exec_module(acq)
_f = importlib.util.spec_from_file_location("fixtures_subset_v2", HERE / "fixtures_subset_v2.py")
fx = importlib.util.module_from_spec(_f)
_f.loader.exec_module(fx)

RESULTS: list[tuple[str, bool, str]] = []


def case(fn):
    try:
        fn()
        RESULTS.append((fn.__name__, True, ""))
    except AssertionError as e:
        RESULTS.append((fn.__name__, False, str(e) or traceback.format_exc(limit=2)))
    except Exception:  # pragma: no cover
        RESULTS.append((fn.__name__, False, traceback.format_exc(limit=3)))
    return fn


def scan(data: bytes, block: int):
    hdr, recs = [], []
    blocks = (data[i:i + block] for i in range(0, len(data), block))
    acq.dblp_scan(blocks, hdr.append, lambda t, r: recs.append((t, r)))
    return hdr, recs


def refused(fn) -> str:
    try:
        fn()
    except acq.Refused as e:
        return str(e)
    raise AssertionError("expected Refused")


# --- dblp scanner ---------------------------------------------------------------------------------

@case
def dblp_scan_is_independent_of_block_boundaries():
    data = fx.dblp_xml()
    ref_h, ref = scan(data, len(data))
    assert len(ref) == len(fx.dblp_records()), len(ref)
    assert [r for _, r in ref] == fx.dblp_records(), "records must be byte-identical"
    for b in (1, 3, 7, 64, 1000):
        h, r = scan(data, b)
        assert h == ref_h and r == ref, f"block size {b} changed the result"


@case
def dblp_scan_refuses_truncation_and_missing_header():
    data = fx.dblp_xml()
    cut = data[: data.index(b"</article>") + 3]
    assert "truncated" in refused(lambda: scan(cut, 50))
    assert "prolog" in refused(lambda: scan(b"<dblp>\n" + b"\n".join(fx.dblp_records()), 50))


@case
def dblp_record_fields():
    r = acq.DblpRecord(b"inproceedings", fx.dblp_records()[7])  # conf/beta/B1: two DOIs, one orcid
    assert r.stream == "conf/beta" and r.year == 2013 and r.eligible
    assert r.dois == ["10.5555/sc-beta-1", "10.5555/sc-beta-1b"], r.dois
    assert r.orcids == [fx.oid(20)] and r.bad_orcids == 0
    r2 = acq.DblpRecord(b"inproceedings", fx.dblp_records()[8])  # B2: &amp; DOI, invalid orcid
    assert r2.dois == ["10.5555/sc-b&2"] and r2.bad_orcids == 1 and r2.orcids == []
    r3 = acq.DblpRecord(b"incollection", fx.dblp_records()[-3])
    assert not r3.eligible and r3.stream is None


@case
def venue_lists_are_validated():
    with tempfile.TemporaryDirectory() as td:
        p = Path(td) / "v.txt"
        p.write_text("# c\nconf/b\nconf/a\nconf/a\n")
        assert acq.read_venues(str(p)) == ["conf/a", "conf/b"]
        p.write_text("journals/corr\n")
        assert "excluded" in refused(lambda: acq.read_venues(str(p)))
        p.write_text("books/x\n")
        assert "not a venue stream" in refused(lambda: acq.read_venues(str(p)))


# --- gzip streaming -------------------------------------------------------------------------------

@case
def gunzip_stream_handles_multiple_members_and_hashes_compressed_bytes():
    raw = gzip.compress(b"abc" * 1000, mtime=0) + gzip.compress(b"XYZ" * 10, mtime=0)
    h = hashlib.md5()
    out = b"".join(acq.gunzip_stream(io.BytesIO(raw), [h], chunk=17))
    assert out == b"abc" * 1000 + b"XYZ" * 10
    assert h.hexdigest() == hashlib.md5(raw).hexdigest()
    assert "truncated" in refused(lambda: b"".join(acq.gunzip_stream(io.BytesIO(raw[:-12]), [], chunk=17)))
    r = acq.GunzipReader(io.BytesIO(raw), [])
    got = b""
    while True:
        b = r.read(5)
        if not b:
            break
        got += b
    assert got == out


# --- ORCID ----------------------------------------------------------------------------------------

@case
def redaction_removes_nested_entries_and_keeps_the_container():
    rec = fx.orcid_record(fx.oid(1), email=True)
    new, n = acq.redact_orcid(rec)
    assert n == 2, n
    assert b"@" not in new and b"<email:email " not in new and b"<email:email>" not in new
    assert b"<email:emails path=" in new and b"</email:emails>" in new
    assert b"<common:last-modified-date>2025-09-09T14:02:38.921Z</common:last-modified-date>\n        </email:emails>" in new


@case
def redaction_leaves_records_without_email_byte_identical():
    rec = fx.orcid_record(fx.oid(3))
    new, n = acq.redact_orcid(rec)
    assert n == 0 and new == rec


@case
def redaction_handles_self_closing_and_fails_closed():
    base = fx.orcid_record(fx.oid(5))
    sc_rec = base.replace(b"</email:emails>", b'<email:email visibility="public"/>\n        </email:emails>')
    new, n = acq.redact_orcid(sc_rec)
    assert n == 1 and b"<email:email " not in new
    other_prefix = base.replace(b"</email:emails>", b"<e:email xmlns:e=\"http://www.orcid.org/ns/email\">x</e:email></email:emails>")
    try:
        acq.redact_orcid(other_prefix)
        raise AssertionError("an e-mail element under another prefix must make redaction fail")
    except ValueError:
        pass
    for bad in (base.replace(b"</email:emails>", b"<email:email>x</email:emails>"),
                b"<!DOCTYPE x [<!ENTITY a 'b'>]>" + base):
        try:
            acq.redact_orcid(bad)
            raise AssertionError("malformed or DOCTYPE input must fail")
        except (ValueError, SyntaxError):
            pass


def _many_member_tar(n: int) -> bytes:
    """Uncompressed PAX tar with n small regular-file members (like the ORCID archive's layout)."""
    import tarfile

    bio = io.BytesIO()
    with tarfile.open(fileobj=bio, mode="w|", format=tarfile.PAX_FORMAT) as tf:
        for i in range(n):
            ti = tarfile.TarInfo(f"ORCID_2026_10_summaries/{i % 1000:03d}/0009-{i // 10000:04d}-{i % 10000:04d}-0000.xml")
            ti.pax_headers = {"mtime": "1700000000.5", "comment": "c" * 40}
            ti.size = 4
            tf.addfile(ti, io.BytesIO(b"<x/>"))
    return bio.getvalue()


@case
def tar_stream_iteration_holds_at_most_one_member_and_bounded_memory():
    """Regression (2026-11-23 ORCID extract crash): `for m in tf` over tarfile.open(mode="r|")
    appends every TarInfo to tf.members (CPython 3.14.4 and 3.15.2), so memory grows with the
    archive. sc.iter_tar_stream must keep the list at <= 1 entry and the traced peak small."""
    import tarfile
    import tracemalloc

    n = 30000
    raw = _many_member_tar(n)  # built before tracing starts, so it is not counted
    longest, seen = 0, 0
    tracemalloc.start()
    try:
        with tarfile.open(fileobj=io.BytesIO(raw), mode="r|") as tf:
            for m in acq.sc.iter_tar_stream(tf):
                seen += 1
                longest = max(longest, len(tf.members))
            peak = tracemalloc.get_traced_memory()[1]
            left = len(tf.members)
    finally:
        tracemalloc.stop()
    assert seen == n, seen
    assert longest <= 1 and left == 0, f"tf.members reached {longest} entries ({left} left at the end)"
    # The old loop held all 30,000 TarInfo objects: about 20 MB traced on 3.15.2. Bounded: < 2 MiB.
    assert peak < 2 * 1048576, f"traced peak {peak} bytes grows with the member count"


def _orcid_extract_args(td: Path, archive: bytes, ids: list[str], max_rss_mib: int = 2048):
    import types

    arc = td / "ORCID_2026_10_summaries.tar.gz"
    arc.write_bytes(archive)
    lst = td / "ids-50k.txt"
    lst.write_text("".join(f"{x}\n" for x in ids))
    return types.SimpleNamespace(
        workdir=str(td / "wd"), archive=str(arc), ids=[f"subset-v2-50k={lst}"], expect_bytes=len(archive),
        expect_md5=hashlib.md5(archive).hexdigest(), snapshot_date="2026-10-22",
        source_url="https://example.org/ORCID_2026_10_summaries.tar.gz", doi="10.5555/orcid-test",
        max_record_bytes=1 << 20, max_rss_mib=max_rss_mib)


def _with_dirty_tree_allowed(fn):
    import os

    old = os.environ.get("SCHOLARCHAIN_ALLOW_DIRTY_TREE")
    os.environ["SCHOLARCHAIN_ALLOW_DIRTY_TREE"] = "1"  # the checkout under test may be dirty
    try:
        return fn()
    finally:
        if old is None:
            os.environ.pop("SCHOLARCHAIN_ALLOW_DIRTY_TREE", None)
        else:
            os.environ["SCHOLARCHAIN_ALLOW_DIRTY_TREE"] = old


def _large_orcid_archive(n_filler: int) -> tuple[bytes, list[str]]:
    """Two wanted records first, n_filler unwanted members, one wanted record last, one iD absent
    (so the pass cannot stop early and must read every member)."""
    filler = [(f"ORCID_2026_10_summaries/{i % 1000:03d}/0009-{i // 10000:04d}-{i % 10000:04d}-0000.xml", b"<x/>")
              for i in range(n_filler)]
    wanted = [fx.oid(1), fx.oid(2), fx.oid(3)]
    members = [(f"ORCID_2026_10_summaries/{o[-3:]}/{o}.xml", fx.orcid_record(o, email=(o == wanted[1])))
               for o in wanted[:2]] + filler + [(f"ORCID_2026_10_summaries/{wanted[2][-3:]}/{wanted[2]}.xml", fx.orcid_record(wanted[2]))]
    return fx.orcid_tar_gz(members), wanted + [fx.oid(4)]


@case
def orcid_extract_keeps_no_tar_member_list_over_a_many_member_archive():
    """Regression for the crash: cmd_orcid_extract itself (not only the helper) must not keep the
    TarInfo list. With the old `for m in tf` loop, tf.members ends with every member (30,000+)."""
    import tarfile
    import yaml

    n = 30000
    archive, ids = _large_orcid_archive(n)
    opened = []
    real_open = tarfile.open

    def spy_open(*args, **kw):
        tf = real_open(*args, **kw)
        opened.append(tf)
        return tf

    with tempfile.TemporaryDirectory() as td:
        a = _orcid_extract_args(Path(td), archive, ids)
        tarfile.open = spy_open
        try:
            rc = _with_dirty_tree_allowed(lambda: acq.cmd_orcid_extract(a))
        finally:
            tarfile.open = real_open
        assert rc == 0 and len(opened) == 1, (rc, len(opened))
        assert len(opened[0].members) <= 1, f"tf.members kept {len(opened[0].members)} TarInfo objects"
        y = yaml.safe_load((Path(td) / "wd" / "return" / "subset-v2" / "orcid-extract.yaml").read_text())
        t = y["tiers"]["subset-v2-50k"]
        assert y["members_read"] == n + 3, y["members_read"]
        assert (t["found_records"], t["missing"], t["records_redacted"]) == (3, 1, 1), t
        assert y["archive"]["md5_computed"] == hashlib.md5(archive).hexdigest()
        assert y["parameters"]["max_rss_mib"] == 2048 and y["peak_rss_mib"] > 0
        out = Path(td) / "wd" / "upload" / "orcid" / "snapshot_date=2026-10-22" / "subset-v2-50k"
        assert sorted(p.name for p in out.rglob("*.xml")) == sorted(f"{o}.xml" for o in ids[:3])


@case
def orcid_extract_stops_at_the_memory_cap_and_promotes_nothing():
    archive, ids = _large_orcid_archive(10)
    real = acq.peak_rss_mib
    with tempfile.TemporaryDirectory() as td:
        a = _orcid_extract_args(Path(td), archive, ids, max_rss_mib=512)
        acq.peak_rss_mib = lambda: 4096.0
        try:
            msg = refused(lambda: _with_dirty_tree_allowed(lambda: acq.cmd_orcid_extract(a)))
        finally:
            acq.peak_rss_mib = real
        assert "above --max-rss-mib 512" in msg, msg
        assert not (Path(td) / "wd" / "upload").exists(), "nothing may be promoted after the memory stop"
        assert not (Path(td) / "wd" / "return" / "subset-v2" / "orcid-extract.yaml").exists()
        a.max_rss_mib = 100
        assert "at least 256" in refused(lambda: _with_dirty_tree_allowed(lambda: acq.cmd_orcid_extract(a)))


@case
def orcid_extract_early_break_reads_fewer_members_and_still_hashes_the_whole_archive():
    """review-report-11 (minor): the early-break path. Every requested iD is present and sits at the
    front of the archive, so the tar pass stops after the last one ("every requested iD was seen")
    and the raw drain loop hashes the rest without decompressing. Asserts: fewer members read than
    the archive holds, every compressed byte read exactly once, and md5/sha256 equal to the archive's.
    The incompressible filler makes the compressed tail several 4 MiB reads long, so the drain loop
    runs after GunzipReader has already buffered part of the file."""
    import contextlib
    import tarfile
    import yaml

    wanted = [fx.oid(1), fx.oid(2), fx.oid(3)]
    members = [(f"ORCID_2026_10_summaries/{o[-3:]}/{o}.xml", fx.orcid_record(o, email=(o == wanted[1]))) for o in wanted]
    members += [(f"ORCID_2026_10_summaries/{i:03d}/0009-0000-{i:04d}-0000.xml",
                 hashlib.shake_256(f"filler-{i}".encode()).digest(1 << 20)) for i in range(12)]
    archive = fx.orcid_tar_gz(members)
    assert len(archive) > 3 * (1 << 22), f"the compressed tail must span several drain reads ({len(archive)} bytes)"
    with tarfile.open(fileobj=io.BytesIO(archive), mode="r:gz") as tf:
        file_members = sum(1 for m in tf if m.isfile())
    assert file_members == 15, file_members

    real_reader = acq.DropCacheReader
    served = []

    class CountingReader(real_reader):
        def read(self, n=-1):
            b = super().read(n)
            served.append(len(b))
            return b

    with tempfile.TemporaryDirectory() as td:
        a = _orcid_extract_args(Path(td), archive, wanted)
        err = io.StringIO()
        acq.DropCacheReader = CountingReader
        try:
            with contextlib.redirect_stderr(err):
                rc = _with_dirty_tree_allowed(lambda: acq.cmd_orcid_extract(a))
        finally:
            acq.DropCacheReader = real_reader
        assert rc == 0, rc
        assert "every requested iD was seen" in err.getvalue(), "the early-break branch was not taken"
        y = yaml.safe_load((Path(td) / "wd" / "return" / "subset-v2" / "orcid-extract.yaml").read_text())
        t = y["tiers"]["subset-v2-50k"]
        assert y["members_read"] == 3 and y["members_read"] < file_members, (y["members_read"], file_members)
        assert sum(served) == len(archive), f"read {sum(served)} of {len(archive)} compressed bytes"
        assert y["archive"]["md5_computed"] == hashlib.md5(archive).hexdigest() == y["archive"]["md5_published"]
        assert y["archive"]["sha256"] == hashlib.sha256(archive).hexdigest()
        assert (t["requested"], t["found_records"], t["missing"], t["malformed"], t["records_redacted"]) == (3, 3, 0, 0, 1), t
        out = Path(td) / "wd" / "upload" / "orcid" / "snapshot_date=2026-10-22" / "subset-v2-50k"
        assert sorted(p.name for p in out.rglob("*.xml")) == sorted(f"{o}.xml" for o in wanted)


@case
def drop_cache_reader_returns_the_bytes_unchanged():
    data = bytes(range(256)) * 4000
    with tempfile.TemporaryDirectory() as td:
        p = Path(td) / "f"
        p.write_bytes(data)
        with open(p, "rb") as fh:
            r = acq.DropCacheReader(fh, every=1000)
            got = b"".join(iter(lambda: r.read(777), b""))
    assert got == data


@case
def bulk_attempt_window_counts_requests_and_spans_their_times():
    import json

    with tempfile.TemporaryDirectory() as td:
        a, b = Path(td) / "attempts-authors.jsonl", Path(td) / "attempts-topics.jsonl"
        a.write_text("".join(json.dumps({"k": "A1", "s": 200, "a": 1, "r": "single", "t": t}) + "\n"
                             for t in ("2026-11-23T06:38:22Z", "2026-11-23T09:37:20Z")))
        b.write_text(json.dumps({"k": "T1", "s": 404, "a": 1, "r": "single", "t": "2026-11-23T07:00:00Z"}) + "\nnot json\n")
        assert acq._attempt_window([a, b, Path(td) / "absent.jsonl"]) == (3, "2026-11-23T06:38:22Z", "2026-11-23T09:37:20Z")
        assert acq._attempt_window([]) == (0, None, None)
    import yaml

    # Pre-logging jobs: settings come from the meta/ copy of the last return file, or stay null.
    with tempfile.TemporaryDirectory() as td:
        meta = Path(td) / "crossref-retrieval.yaml"
        state = {"runs": 3, "first_started_at_utc": "2026-11-23T04:52:27Z", "last_ended_at_utc": "2026-11-23T09:02:02Z"}
        none = acq._legacy_request_runs(meta, state, 49591)
        assert none[0]["runs"] == [1, 2] and none[0]["requests"] == 49591 and none[0]["parameters"] is None
        assert "not recorded" in none[0]["note"]
        meta.write_text(yaml.safe_dump({"kind": "bulk-retrieval", "runs": 2, "script_commit": "a" * 40,
                                        "parameters": {"pool": "polite", "concurrency": 3, "rate_per_second": 8.0,
                                                       "batch_filter": False, "entity_batch_filter": False,
                                                       "max_retries": 6, "batch_records": 200000}}))
        got = acq._legacy_request_runs(meta, state, 49591)[0]
        assert got["parameters"] == {"pool": "polite", "concurrency": 3, "rate_per_second": 8.0, "batch_filter": False,
                                     "entity_batch_filter": False, "max_retries": 6}, got["parameters"]
        assert got["script_commit"] == "a" * 40 and "return file of run 2" in got["note"]
        assert got["started_at_utc"] == "2026-11-23T04:52:27Z" and got["ended_at_utc"] == "2026-11-23T09:02:02Z"
        assert acq._legacy_request_runs(meta, state, 0) == []

    for name in ("crossref", "openalex-works", "openalex-entities"):
        tpl = yaml.safe_load((acq.sc.DATASETS_DIR / "subsets" / "templates" / f"{name}-retrieval-subset-v2-50k.yaml").read_text())
        assert tpl["retrieval"]["snapshot_date_rule"] == acq.BULK_SNAPSHOT_RULE, name


@case
def orcid_normalisation():
    o = fx.oid(1)  # ends in X
    assert acq.normalize_orcid(f"https://orcid.org/{o}") == o
    assert acq.normalize_orcid(f"http://orcid.org/{o[:-1]}x") == o
    assert acq.normalize_orcid(f" {fx.oid(3)} ") == fx.oid(3)
    assert acq.normalize_orcid(fx.bad_oid(3)) is None
    assert acq.normalize_orcid("") is None and acq.normalize_orcid(None) is None
    assert acq.ORCID_MEMBER_RE.search(f"ORCID_2026_10_summaries/01X/{o}.xml").group(1) == o
    assert acq.ORCID_MEMBER_RE.search(f"x/{o}.xml.bak") is None


# --- OpenAlex references, HTTP guards -------------------------------------------------------------

@case
def openalex_reference_extraction():
    w = fx.api_corpus()["openalex"]["10.5555/sc-alpha-1"]
    r = acq.openalex_refs(w)
    assert r["authors"] == {"A101", "A199"} and r["institutions"] == {"I201"}
    assert r["sources"] == {"S301"} and r["topics"] == {"T401"}
    assert acq.oa_short_id("https://openalex.org/a5") == "A5" and acq.oa_short_id("x") is None


@case
def api_base_overrides_are_loopback_only():
    assert acq.check_base("https://api.crossref.org", "crossref")
    assert acq.check_base("http://127.0.0.1:8080", "openalex")
    for bad in ("https://evil.example", "http://127.0.0.1.evil:1", "https://api.openalex.org", "http://localhost:1"):
        assert "--api-base" in refused(lambda b=bad: acq.check_base(b, "crossref")), bad


@case
def cross_host_redirects_are_refused():
    h = acq._SameHostRedirect()
    req = urllib.request.Request("https://api.openalex.org/authors/A1", headers={"Authorization": "Bearer k"})
    try:
        h.redirect_request(req, io.BytesIO(b""), 301, "Moved", {}, "https://elsewhere.example/authors/A2")
        raise AssertionError("a cross-host redirect must be refused (the key header would follow it)")
    except urllib.error.HTTPError:
        pass
    new = h.redirect_request(req, io.BytesIO(b""), 301, "Moved", {}, "/authors/A2")
    assert new.full_url == "https://api.openalex.org/authors/A2"


@case
def retry_after_and_rate_headers():
    assert acq._retry_after({"Retry-After": "0"}) == 0.0
    assert acq._retry_after({"retry-after": "9999"}) == 300.0
    assert acq._retry_after({}) is None
    assert acq._rate_header({"x-rate-limit-limit": "10", "x-rate-limit-interval": "1s"}) == 8.0


# --- privacy scan and return validation -----------------------------------------------------------

@case
def privacy_scan_catches_each_leak_class():
    leaks = {
        "absolute local path": "cache: /home/someone/x",
        "windows path": "cache: C:\\Users\\x",
        "e-mail address": "contact: person@example.net",
        "mailto parameter": "url: https://api.crossref.org/works/x?mailto=y",
        "access key": "k: AKIAABCDEFGHIJKLMNOP",
        "AWS ARN": "key: arn:aws:kms:us-east-1:111122223333:key/x",
        "AWS profile": "profile: scholarchain-deploy",
        "S3 URL with a bucket name": "dest: s3://my-raw-bucket/x",
        "bearer token": "h: Bearer abcdefghijkl",
    }
    for label, text in leaks.items():
        errs = acq.privacy_scan(text, "f")
        assert any(label in e for e in errs), (label, errs)
    clean = "bucket: ${SCHOLARCHAIN_RAW_BUCKET}\nurl: https://drops.dagstuhl.de/storage/artifacts/dblp/xml/2026/x\nkey: dblp/snapshot_date=2026-10-03/x\n"
    assert acq.privacy_scan(clean, "f") == [], acq.privacy_scan(clean, "f")
    assert acq.privacy_scan("10.1002/abc@def.gh\n", "l", identifier_list=True) == []
    assert acq.privacy_scan("10.1002/abc@def.gh\n", "l") != []


@case
def templates_pass_and_a_missing_key_fails():
    tdir = acq.sc.DATASETS_DIR / "subsets" / "templates"
    assert acq.validate_return(tdir, template=True) == []
    with tempfile.TemporaryDirectory() as td:
        d = Path(td) / "t"
        shutil.copytree(tdir, d)
        p = d / "orcid-extract.yaml"
        p.write_text(p.read_text().replace("  rule: orcid-redact-v1\n", "", 1))
        errs = acq.validate_return(d, template=True)
        assert any("orcid-extract.yaml: missing redaction.rule" in e for e in errs), errs
        (d / "raw-zone-check.yaml").unlink()
        assert any("missing return file raw-zone-check.yaml" in e for e in acq.validate_return(d, template=True))


@case
def manifest_pins_match_the_decided_orcid_file():
    p = acq.manifest_pins()
    assert p["orcid_archive"] == "ORCID_2026_10_summaries.tar.gz"
    assert p["orcid_bytes"] == 57290954546 and p["orcid_md5"] == "a55a16fe0b292bda03cc6016546c8984"
    assert p["orcid_snapshot_date"] == "2026-10-22"
    assert p["dblp_md5"] == "cbd329100ea1bbb2873fa2f6d414ea00" and p["dtd_system_id"] == "dblp-2023-06-28.dtd"


@case
def jsonl_files_roll_over_at_the_byte_cap_in_bulk_and_filter_writers():
    import json
    import types

    old = acq.BATCH_MAX_BYTES
    acq.BATCH_MAX_BYTES = 400
    try:
        with tempfile.TemporaryDirectory() as td:
            wd = Path(td)
            keys = [f"10.5555/cap-{i}" for i in range(9)]
            a = types.SimpleNamespace()
            job = acq.BulkJob(a, wd, "crossref", "works", keys, None, wd / "state", "x")
            for k in keys:
                body = {"status": "ok", "message": {"DOI": k, "title": ["t" * 80]}}
                (job.items / f"{job.fname(k)}.json").write_text(json.dumps(body))
            out, meta = wd / "p50" / "works", wd / "p50" / "meta"
            r = acq.assemble(job, out, meta, False, 200000, False, 0)
            sizes = [b["bytes"] for b in r["batches"]]
            assert len(sizes) >= 3 and all(s <= 400 for s in sizes), sizes
            assert sum(b["records"] for b in r["batches"]) == 9
            assert all(f.stat().st_size <= 400 for f in out.glob("works-*.jsonl"))
            f = acq._filter_entity(out, meta, wd / "p10" / "works", wd / "p10" / "meta", "works", keys[:7], 200000)
            assert f["records_written"] == 7 and all(b["bytes"] <= 400 for b in f["batches"]) and len(f["batches"]) >= 2, f["batches"]
    finally:
        acq.BATCH_MAX_BYTES = old


@case
def manifest_raw_prefixes_match_the_local_raw_zone():
    """Mirror of the hadoop LocalRawZoneSuite rule (read-only): one storage.raw_prefix per dataset,
    dated like modules/hadoop/local-raw-zone, with YYYY-MM-DD allowed only for crossref. Course-run
    prefixes live under storage.course_run_prefix, which that suite does not read."""
    import re as _re

    text = acq.MANIFEST.read_text(encoding="utf-8")
    pre = _re.findall(r'raw_prefix: "s3://\$\{SCHOLARCHAIN_RAW_BUCKET\}/([^/"]+)/snapshot_date=([^/"]+)/"', text)
    ids = sorted(i for i, _ in pre)
    assert ids == sorted(["dblp", "openalex", "orcid", "crossref", "opencitations"]), ids
    zone = acq.REPO_ROOT / "modules" / "hadoop" / "local-raw-zone"
    for i, d in pre:
        if d == "YYYY-MM-DD":
            assert i == "crossref", f"{i}: only crossref may use the YYYY-MM-DD placeholder in raw_prefix"
        elif zone.is_dir():
            dirs = [p.name for p in (zone / i).iterdir()]
            assert dirs == [f"snapshot_date={d}"], (i, d, dirs)
    m = acq.load_yaml(acq.MANIFEST)["datasets"]
    assert m["orcid"]["storage"]["course_run_prefix"].endswith("/orcid/snapshot_date=2026-10-22/subset-v2-{10k,50k}/")
    # The API subsets carry the retrieval date of the returned set (2026-11-23), never the placeholder.
    for ds in ("openalex", "crossref"):
        assert m[ds]["storage"]["course_run_prefix"].endswith(f"/{ds}/snapshot_date=2026-11-23/subset-v2-{{10k,50k}}/"), ds


def _mirrors(manifest_part, returned, where: str) -> list[str]:
    """Every key the manifest records under manifest_part must equal the returned value (recursively)."""
    errs = []
    if isinstance(manifest_part, dict):
        if not isinstance(returned, dict):
            return [f"{where}: the returned value is not a mapping"]
        for k, v in manifest_part.items():
            if k not in returned:
                errs.append(f"{where}.{k}: not in the returned file")
            else:
                errs.extend(_mirrors(v, returned[k], f"{where}.{k}"))
    elif manifest_part != returned:
        errs.append(f"{where}: manifest {manifest_part!r} != returned {returned!r}")
    return errs


@case
def manifest_course_run_facts_match_the_returned_set():
    """The manifest's course-run facts come from datasets/subsets/subset-v2/ only: every recorded
    date, count, size and SHA-256 must equal the returned value. A transcription error, or an
    estimate written where an observation belongs, fails here. No-op before the set is returned."""
    rs = acq.REPO_ROOT / "datasets" / "subsets" / "subset-v2"
    if not rs.is_dir():
        return
    y = {p.name: acq.load_yaml(p) for p in rs.glob("*.yaml")}
    man = acq.load_yaml(acq.MANIFEST)
    m = man["datasets"]
    errs: list[str] = []
    batches = lambda bl: {b["name"]: {k: b[k] for k in ("records", "bytes", "sha256")} for b in bl}  # noqa: E731
    up = {p["prefix"]: p for p in y["raw-zone-upload.yaml"]["prefixes"]}
    commits = {v["script_commit"] for v in y.values()}
    cr_conv = man["conventions"]["subset_v2"]["course_run"]
    if commits != {cr_conv["return_set_commit"]}:
        errs.append(f"return_set_commit {cr_conv['return_set_commit']} vs returned {sorted(commits)}")
    errs += _mirrors({k: v for k, v in cr_conv["raw_zone_upload"].items() if k in ("prefixes", "objects", "bytes")},
                     y["raw-zone-upload.yaml"]["totals"], "conventions.subset_v2.course_run.raw_zone_upload")
    if cr_conv["raw_zone_upload"]["full_object_list_sha256"] != y["raw-zone-upload.yaml"]["full_object_list_sha256"]:
        errs.append("full_object_list_sha256 differs")
    for ds, agg in cr_conv["raw_zone_upload"]["per_dataset"].items():
        ps = [p for p in up.values() if p["dataset"] == ds]
        if agg != {"objects": sum(p["objects"] for p in ps), "bytes": sum(p["bytes"] for p in ps)}:
            errs.append(f"per_dataset.{ds}: {agg} differs from raw-zone-upload.yaml")
    if y["raw-zone-check.yaml"]["status"] != cr_conv["raw_zone_check"]["status"]:
        errs.append("raw_zone_check.status differs")
    # Uploaded prefixes, per dataset.
    for ds in ("dblp", "crossref", "openalex", "orcid"):
        for tier, u in m[ds]["storage"]["uploaded"].items():
            errs += _mirrors({k: v for k, v in u.items()}, up.get(u["prefix"], {}), f"{ds}.storage.uploaded.{tier}")
    for ds in ("crossref", "openalex"):
        total = sum(p["bytes"] for p in up.values() if p["dataset"] == ds)
        if m[ds]["size"]["observed"]["bytes"] != total:
            errs.append(f"{ds}.size.observed.bytes {m[ds]['size']['observed']['bytes']} != uploaded {total}")
        p50 = f"{ds}/snapshot_date=2026-11-23/subset-v2-50k/"
        if m[ds]["integrity"]["sha256"] != up[p50]["sha256sums_sha256"]:
            errs.append(f"{ds}.integrity.sha256 is not the 50K SHA256SUMS hash")
    # dblp.
    dc, dx = y["dblp-count.yaml"], y["dblp-extract.yaml"]
    d = m["dblp"]
    for src in (dc["source"], dx["source"]):
        if (d["integrity"]["sha256"], d["size"]["observed"]["bytes"], d["size"]["observed"]["sha256"]) != (src["sha256"], src["bytes"], src["sha256"]):
            errs.append("dblp integrity.sha256 or size.observed differs from the returned source record")
    dcr = d["course_run"]
    errs += _mirrors({k: v for k, v in dcr["count_pass"].items() if k not in ("started_at_utc", "stream_summary_top")},
                     {**dc["totals"], "streams_in_window": dc["streams_in_window"]}, "dblp.course_run.count_pass")
    top = dc["outputs"]["dblp-stream-summary-top.tsv"]
    if (dcr["count_pass"]["stream_summary_top"]["rows"], dcr["count_pass"]["stream_summary_top"]["sha256"]) != (top["rows"], top["sha256"]):
        errs.append("dblp stream_summary_top differs from dblp-count.yaml")
    if (dcr["count_pass"]["started_at_utc"], dcr["extract"]["started_at_utc"]) != (dc["started_at_utc"], dx["started_at_utc"]):
        errs.append("dblp count or extract start time differs")
    errs += _mirrors(dcr["extract"]["excluded"], dx["excluded"], "dblp.course_run.extract.excluded")
    errs += _mirrors(dcr["extract"]["nested_check"], dx["nested_check"], "dblp.course_run.extract.nested_check")
    for v in ("v50", "v10"):
        mv = dcr["venues"][v]
        if (mv["sha256"], mv["count"], mv["streams"]) != (dx["parameters"][f"venues_{v}_sha256"], dx["parameters"][f"venues_{v}_count"], dx["venues"][v]):
            errs.append(f"dblp venues {v} differ from dblp-extract.yaml")
    for tier, t in dcr["tiers"].items():
        rt = dx["tiers"][tier]
        errs += _mirrors({k: v for k, v in t.items() if k != "doi_list"}, rt, f"dblp.course_run.tiers.{tier}")
        if t["doi_list"]["sha256_uncompressed"] != rt["doi_list_sha256"]:
            errs.append(f"dblp {tier} doi_list sha256 differs")
        so = d["size"]["selected_subset_observed"][tier]
        if (so["records"], so["bytes"]) != (rt["records"], rt["bytes"]):
            errs.append(f"dblp size.selected_subset_observed.{tier} differs")
    # Crossref and OpenAlex API subsets (50K retrievals, 10K filter).
    fl = y["filter-subset-v2-10k.yaml"]["datasets"]
    sources = {"crossref": [y["crossref-retrieval-subset-v2-50k.yaml"]],
               "openalex": [y["openalex-works-retrieval-subset-v2-50k.yaml"], y["openalex-entities-retrieval-subset-v2-50k.yaml"]]}
    for ds, recs in sources.items():
        mc = m[ds]["course_run"]
        snap = {r["snapshot_date"] for r in recs}
        if {mc["snapshot_date"], m[ds]["snapshot"]["retrieval_date"]} != snap:
            errs.append(f"{ds}: snapshot/retrieval date {mc['snapshot_date']} vs returned {snap}")
        if ds == "crossref" and m[ds]["snapshot"]["snapshot_date"] not in snap:
            errs.append("crossref.snapshot.snapshot_date differs from the retrieval")
        if ds == "openalex" and m[ds]["snapshot"]["course_run_snapshot_date"] not in snap:
            errs.append("openalex.snapshot.course_run_snapshot_date differs from the retrieval")
        ents = {e: r for rec in recs for e, r in rec["entities"].items()}
        if set(mc["subset-v2-50k"]["entities"]) != set(ents) or set(mc["subset-v2-10k"]["entities"]) != set(fl[ds]["entities"]):
            errs.append(f"{ds}: entity sets differ from the returned files")
        for e, me in mc["subset-v2-50k"]["entities"].items():
            r = ents.get(e, {})
            errs += _mirrors(me["counts"], r, f"{ds}.50k.{e}.counts")
            errs += _mirrors(me["http"], r.get("http", {}), f"{ds}.50k.{e}.http")
            if me["requests_list_sha256"] != r.get("requests_list_sha256") or me["batches"] != batches(r.get("batches", [])):
                errs.append(f"{ds}.50k.{e}: request list or batches differ")
        for e, me in mc["subset-v2-10k"]["entities"].items():
            r = fl[ds]["entities"].get(e, {})
            errs += _mirrors(me["counts"], r, f"{ds}.10k.{e}.counts")
            if me["requests_list_sha256"] != r.get("requests_list_sha256") or me["batches"] != batches(r.get("batches", [])):
                errs.append(f"{ds}.10k.{e}: request list or batches differ")
        if ds == "crossref":
            rv = recs[0]["retrieval"]
            errs += _mirrors({k: mc["retrieval"][k] for k in ("first_request_at_utc", "last_request_at_utc", "requests_total")}, rv, "crossref.course_run.retrieval")
        else:
            for part, rec in zip(("works", "entities"), recs):
                errs += _mirrors(mc["retrieval"][part], rec["retrieval"], f"openalex.course_run.retrieval.{part}")
            if mc["retrieval"]["requests_total"] != sum(r["retrieval"]["requests_total"] for r in recs):
                errs.append("openalex.course_run.retrieval.requests_total differs")
    # ORCID.
    ox = y["orcid-extract.yaml"]
    o = m["orcid"]
    oc = o["course_run"]
    if (o["integrity"]["sha256"], o["size"]["observed"]["bytes"], o["size"]["observed"]["sha256"]) != (ox["archive"]["sha256"], ox["archive"]["bytes"], ox["archive"]["sha256"]):
        errs.append("orcid integrity.sha256 or size.observed differs from orcid-extract.yaml archive")
    if oc["snapshot_date"] != ox["archive"]["snapshot_date"] or o["snapshot"]["snapshot_date"] != ox["archive"]["snapshot_date"]:
        errs.append("orcid snapshot_date differs from orcid-extract.yaml")
    errs += _mirrors({k: v for k, v in oc["extract"].items() if k not in ("archive_md5_matches_published", "max_rss_mib", "max_record_bytes")},
                     ox, "orcid.course_run.extract")
    if (oc["extract"]["max_rss_mib"], oc["extract"]["max_record_bytes"]) != (ox["parameters"]["max_rss_mib"], ox["parameters"]["max_record_bytes"]):
        errs.append("orcid extract parameters differ")
    if oc["extract"]["archive_md5_matches_published"] != (ox["archive"]["md5_computed"] == ox["archive"]["md5_published"]):
        errs.append("orcid archive_md5_matches_published is wrong")
    errs += _mirrors(oc["tiers"], ox["tiers"], "orcid.course_run.tiers")
    errs += _mirrors({k: v for k, v in oc["redaction"].items() if k not in ("residual_decision", "redaction_failed")}, ox["redaction"], "orcid.course_run.redaction")
    if oc["redaction"]["redaction_failed"] != sum(t["redaction_failed"] for t in ox["tiers"].values()):
        errs.append("orcid redaction_failed differs")
    for tier, so in o["size"]["selected_subset_observed"].items():
        if tier.startswith("subset-v2-") and (so["records"], so["bytes"]) != (ox["tiers"][tier]["objects"], ox["tiers"][tier]["bytes"]):
            errs.append(f"orcid size.selected_subset_observed.{tier} differs")
    for tier, ic in oc["id_collection"].items():
        if not tier.startswith("subset-v2-"):
            continue
        r = y[f"orcid-ids-{tier}.yaml"]
        errs += _mirrors(ic["per_source"], r["per_source"], f"orcid.course_run.id_collection.{tier}.per_source")
        if (ic["union_count"], ic["list_sha256"]) != (r["union_count"], r["list_sha256"]):
            errs.append(f"orcid id_collection.{tier} union differs")
        if "superset_check" in ic:
            errs += _mirrors(ic["superset_check"], r["superset_check"] or {}, f"orcid.course_run.id_collection.{tier}.superset_check")
    assert not errs, "manifest differs from the returned set:\n  " + "\n  ".join(errs[:20])


@case
def preflight_refuses_inputs_inside_the_checkout_before_the_tree_check():
    import os

    old = os.environ.pop("SCHOLARCHAIN_ALLOW_DIRTY_TREE", None)
    os.environ["SCHOLARCHAIN_ALLOW_DIRTY_TREE"] = "1"  # the input rule holds even when the tree rule is waived
    try:
        for p in (acq.REPO_ROOT / "venues-v50.txt", acq.REPO_ROOT / "datasets" / "README.md"):
            msg = refused(lambda q=p: acq.preflight(q))
            assert "inside the repository checkout" in msg and "$W/" in msg, msg
        with tempfile.TemporaryDirectory() as td:
            acq.preflight(Path(td) / "venues-v50.txt", None, "")
    finally:
        os.environ.pop("SCHOLARCHAIN_ALLOW_DIRTY_TREE", None)
        if old is not None:
            os.environ["SCHOLARCHAIN_ALLOW_DIRTY_TREE"] = old


@case
def preflight_refuses_a_dirty_or_missing_checkout():
    import os

    real = acq.git_state
    old = os.environ.pop("SCHOLARCHAIN_ALLOW_DIRTY_TREE", None)
    try:
        acq.git_state = lambda: ("a" * 40, "dirty")
        assert "not clean" in refused(acq.preflight)
        acq.git_state = lambda: ("UNVERIFIED: no git checkout", "unknown")
        assert "not in a git checkout" in refused(acq.preflight)
        acq.git_state = lambda: ("a" * 40, "clean")
        acq.preflight()
        acq.git_state = lambda: ("a" * 40, "dirty")
        os.environ["SCHOLARCHAIN_ALLOW_DIRTY_TREE"] = "1"
        acq.preflight()  # tests only; the header still records the true tree_state
    finally:
        acq.git_state = real
        os.environ.pop("SCHOLARCHAIN_ALLOW_DIRTY_TREE", None)
        if old is not None:
            os.environ["SCHOLARCHAIN_ALLOW_DIRTY_TREE"] = old


@case
def redaction_provenance_text_states_exactly_what_the_code_enforces():
    import yaml

    t = acq.REDACT_RULE_TEXT
    assert "contain no email:email element" in t and "email:emails container is kept" in t, t
    assert "of that namespace" not in t
    tpl = yaml.safe_load((acq.sc.DATASETS_DIR / "subsets" / "templates" / "orcid-extract.yaml").read_text())
    assert tpl["redaction"]["rule_text"] == t
    man = acq.load_yaml(acq.MANIFEST)["datasets"]["orcid"]["subset"]["redaction_rule"]
    assert "contain no email:email element" in man and "email:emails container (same namespace) is kept" in man, man
    assert "of that namespace" not in man
    # The guarantee is exactly that: the container (same namespace) survives, an email:email under
    # any prefix does not.
    base = fx.orcid_record(fx.oid(7), email=True)
    new, n = acq.redact_orcid(base)
    assert n == 2 and b"<email:emails " in new
    try:
        acq.redact_orcid(fx.orcid_record(fx.oid(7)).replace(
            b"</email:emails>", b'<x:email xmlns:x="http://www.orcid.org/ns/email">y</x:email></email:emails>'))
        raise AssertionError("an email:email element under another prefix must fail redaction")
    except ValueError:
        pass


@case
def workdir_inside_the_repository_is_refused():
    assert "inside the repository" in refused(lambda: acq.check_workdir(acq.REPO_ROOT / "datasets" / "x"))


def main() -> int:
    for name, ok, msg in RESULTS:
        print(("PASS " if ok else "FAIL ") + name + ("" if ok else f"\n     {msg}"))
    failed = sum(1 for _, ok, _ in RESULTS if not ok)
    print(f"subset-v2 unit tests: {len(RESULTS) - failed} passed, {failed} failed")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
