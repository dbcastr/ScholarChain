#!/usr/bin/env python3
"""SYNTHETIC fixtures for the subset-v2 tool tests. Owner: dataset-engineer.

Everything here is fictitious: venue streams, names, DOIs under the Crossref test prefix 10.5555,
ORCID iDs in the never-issued block 0000-0000-0000-xxxx, and example.org addresses. Nothing is
committed; the tests write these files into a temporary directory.

CLI: python3 -I -B fixtures_subset_v2.py <outdir>
writes dblp/dblp-2026-10-03.xml.gz (+ .md5 and .sha256), venues-v50.txt, venues-v10.txt,
api-corpus.json (the loopback stub's data), orcid/ORCID_2026_10_summaries.tar.gz (+ .sha256),
orcid/article.json (a figshare-shaped listing for test article 1), and pins.yaml.
"""

from __future__ import annotations

import gzip
import hashlib
import io
import json
import sys
import tarfile
from pathlib import Path

sys.dont_write_bytecode = True

DTD = "dblp-2023-06-28.dtd"
HEADER = (b'<?xml version="1.0" encoding="ISO-8859-1"?>\n<!DOCTYPE dblp SYSTEM "' + DTD.encode() + b'">\n'
          b"<!-- SYNTHETIC fixture -->\n<dblp>\n")


def orcid_with_check(base15: str) -> str:
    total = 0
    for ch in base15:
        total = (total + int(ch)) * 2
    r = (12 - total % 11) % 11
    c = "X" if r == 10 else str(r)
    d = base15 + c
    return f"{d[0:4]}-{d[4:8]}-{d[8:12]}-{d[12:16]}"


def oid(n: int) -> str:
    return orcid_with_check(f"000000000000{n:03d}")


def bad_oid(n: int) -> str:
    good = oid(n)
    last = good[-1]
    return good[:-1] + ("1" if last != "1" else "2")


def rec(rtype: str, key: str, year: int | None, authors: list[tuple[str, str | None]], ees: list[str], extra: str = "") -> bytes:
    a = "".join(f'<author orcid="{o}">{n}</author>\n' if o else f"<author>{n}</author>\n" for n, o in authors)
    y = f"<year>{year}</year>\n" if year else ""
    e = "".join(f"<ee>{x}</ee>\n" for x in ees)
    return (f'<{rtype} mdate="2026-01-01" key="{key}"{extra}>\n{a}<title>Synthetic title {key}.</title>\n'
            f"<pages>1-2</pages>\n{y}{e}</{rtype}>").encode("latin-1")


def dblp_records() -> list[bytes]:
    R = []
    for i in range(6):  # conf/alpha: V10 and V50
        R.append(rec("inproceedings", f"conf/alpha/A{i}", 2011 + i,
                     [(f"Ilsa Varn{i}", oid(i + 1) if i % 2 == 0 else None), ("Odo Prell", None)],
                     [f"https://doi.org/10.5555/sc-alpha-{i}"]))
    R.append(rec("inproceedings", "conf/beta/B0", 2012, [("Kai Dorn", None)], []))  # no DOI
    R.append(rec("inproceedings", "conf/beta/B1", 2013, [("Kai Dorn", oid(20))],
                 ["https://doi.org/10.5555/sc-beta-1", "https://dx.doi.org/10.5555/SC-BETA-1b"]))  # two DOIs
    R.append(rec("inproceedings", "conf/beta/B2", 2014, [("Lene Moss", bad_oid(21))],
                 ["https://doi.org/10.5555/sc-b&amp;2"]))  # entity in a DOI, invalid orcid
    R.append(rec("inproceedings", "conf/beta/B3", 2015, [("Lene Moss", None), ("Kai Dorn", None)],
                 ["http://www.example.org/not-a-doi"]))
    R.append(rec("article", "journals/gamma/G0", 2016, [("Rui Tal", oid(30))], ["https://doi.org/10.5555/sc-gamma-0"]))
    R.append(rec("article", "journals/gamma/G1", 2005, [("Rui Tal", None)], ["https://doi.org/10.5555/sc-gamma-1"]))  # out of window
    R.append(rec("article", "journals/gamma/G2", None, [("Rui Tal", None)], ["https://doi.org/10.5555/sc-gamma-2"]))  # no year
    R.append(rec("article", "journals/gamma/G3", 2020, [("Ana Vel", None)], ["https://doi.org/10.5555/sc-gamma-3"], ' publtype="informal"'))
    R.append(rec("article", "journals/corr/C0", 2019, [("Pia Corr", None)], ["https://doi.org/10.48550/arxiv.0000.0001"]))
    R.append(rec("article", "journals/corr/C1", 2020, [("Pia Corr", None)], []))
    R.append(rec("proceedings", "conf/alpha/2015", 2015, [], []))
    R.append(rec("incollection", "series/x/Y0", 2014, [("Ola Ser", None)], ["https://doi.org/10.5555/sc-series-0"]))
    R.append(b'<www mdate="2026-01-01" key="homepages/00/0">\n<author orcid="' + oid(1).encode() + b'">Ilsa Varn0</author>\n<title>Home Page</title>\n</www>')
    R.append(rec("inproceedings", "conf/delta/D0", 2018, [("Noor Ek", None)], ["https://doi.org/10.5555/sc-delta-0"]))  # not selected
    return R


def dblp_xml() -> bytes:
    return HEADER + b"\n".join(dblp_records()) + b"\n</dblp>\n"


V50 = ["conf/alpha", "conf/beta", "journals/gamma"]
V10 = ["conf/alpha"]


def api_corpus() -> dict:
    """Crossref and OpenAlex answers for the 50K DOIs (some deliberately missing or flaky)."""
    dois = [f"10.5555/sc-alpha-{i}" for i in range(6)] + ["10.5555/sc-beta-1", "10.5555/sc-beta-1b", "10.5555/sc-b&2",
                                                       "10.5555/sc-gamma-0", "10.5555/sc-gamma-3"]
    crossref, openalex = {}, {}
    for n, d in enumerate(dois):
        if d == "10.5555/sc-gamma-3":
            continue  # 404 in both
        authors = [{"given": "Ilsa", "family": f"Varn{n}", "sequence": "first"}]
        if n == 1:
            authors[0]["ORCID"] = f"https://orcid.org/{oid(40)}"
        if n == 2:
            authors[0]["ORCID"] = f"http://orcid.org/{bad_oid(41)}"
        crossref[d] = {"DOI": d.upper() if n == 3 else d, "type": "proceedings-article", "title": [f"Synthetic {d}"],
                       "author": authors, "abstract": "<jats:p>SYNTHETIC abstract</jats:p>"}
        if d == "10.5555/sc-beta-1b":
            continue  # missing in OpenAlex only
        openalex[d] = {
            "id": f"https://openalex.org/W{9000 + n}",
            "doi": f"https://doi.org/{d}",
            "title": f"Synthetic {d}",
            "abstract_inverted_index": {"SYNTHETIC": [0]},
            "authorships": [
                {"author": {"id": f"https://openalex.org/A{100 + n % 4}", "orcid": f"https://orcid.org/{oid(50 + n % 4)}"},
                 "institutions": [{"id": f"https://openalex.org/I{200 + n % 2}"}]},
                {"author": {"id": "https://openalex.org/A199", "orcid": None}, "institutions": []},
            ],
            "primary_location": {"source": {"id": f"https://openalex.org/S{300 + n % 3}"}},
            "locations": [{"source": {"id": f"https://openalex.org/S{300 + n % 3}"}}, {"source": None}],
            "primary_topic": {"id": f"https://openalex.org/T{400 + n % 2}"},
            "topics": [{"id": f"https://openalex.org/T{400 + n % 2}"}],
        }
    entities = {}
    for i in list(range(100, 104)) + [199]:
        entities[f"A{i}"] = {"id": f"https://openalex.org/A{i}", "display_name": f"Synthetic author {i}"}
    entities["A199"] = None  # merged: the stub answers 301 to A198
    entities["A198"] = {"id": "https://openalex.org/A198", "display_name": "Synthetic merged author"}
    for i in (200, 201):
        entities[f"I{i}"] = {"id": f"https://openalex.org/I{i}", "display_name": f"Synthetic institution {i}"}
    for i in (300, 301):
        entities[f"S{i}"] = {"id": f"https://openalex.org/S{i}", "display_name": f"Synthetic source {i}"}
    # S302 is missing (404)
    for i in (400, 401):
        entities[f"T{i}"] = {"id": f"https://openalex.org/T{i}", "display_name": f"Synthetic topic {i}"}
    return {"crossref": crossref, "openalex": openalex, "entities": entities,
            "flaky": ["10.5555/sc-alpha-2"]}


def orcid_record(o: str, email: bool = False, path: str | None = None) -> bytes:
    em = ""
    if email:
        em = ("\n            <email:email visibility=\"public\" verified=\"true\" primary=\"true\">\n"
              "                <common:created-date>2022-10-28T05:29:24.012Z</common:created-date>\n"
              "                <email:email>noreply@example.org</email:email>\n"
              "            </email:email>\n"
              "            <email:email visibility=\"public\" verified=\"true\" primary=\"false\">\n"
              "                <email:email>second@example.org</email:email>\n"
              "            </email:email>")
    return (f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n'
            f'<record:record xmlns:record="http://www.orcid.org/ns/record" xmlns:common="http://www.orcid.org/ns/common" '
            f'xmlns:person="http://www.orcid.org/ns/person" xmlns:email="http://www.orcid.org/ns/email" path="/{o}">\n'
            f"    <common:orcid-identifier>\n        <common:uri>https://orcid.org/{o}</common:uri>\n"
            f"        <common:path>{path or o}</common:path>\n    </common:orcid-identifier>\n"
            f'    <person:person path="/{o}/person">\n        <email:emails path="/{o}/email">\n'
            f"            <common:last-modified-date>2025-09-09T14:02:38.921Z</common:last-modified-date>{em}\n"
            f"        </email:emails>\n    </person:person>\n</record:record>\n").encode("utf-8")


def orcid_error(o: str) -> bytes:
    return (f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n<error:error xmlns:error="http://www.orcid.org/ns/error">\n'
            f"    <error:response-code>409</error:response-code>\n"
            f"    <error:developer-message>409 Conflict: The ORCID record is locked: https://orcid.org/{o}</error:developer-message>\n"
            f"</error:error>\n").encode("utf-8")


def orcid_members(ids: list[str]) -> list[tuple[str, bytes]]:
    """Members for the collected iDs: all but the last are present; plus noise members."""
    present = ids[:-1]
    out = []
    for n, o in enumerate(present):
        if n == 0:
            data = orcid_record(o, email=True)
        elif n == 1:
            data = orcid_error(o)
        elif n == 2:
            data = orcid_record(o, path=oid(999))  # iD in the content differs from the member name
        else:
            data = orcid_record(o)
        out.append((f"ORCID_2026_10_summaries/{o[-3:]}/{o}.xml", data))
    out.append(("ORCID_2026_10_summaries/777/" + oid(777) + ".xml", orcid_record(oid(777))))
    if present:
        out.append((f"ORCID_2026_10_summaries/{present[3 if len(present) > 3 else 0][-3:]}/{present[3 if len(present) > 3 else 0]}.xml",
                    orcid_record(present[3 if len(present) > 3 else 0])))  # duplicate member
    return out


def orcid_tar_gz(members: list[tuple[str, bytes]]) -> bytes:
    bio = io.BytesIO()
    with gzip.GzipFile(filename="", mode="wb", fileobj=bio, mtime=0) as g:
        with tarfile.open(fileobj=g, mode="w|", format=tarfile.PAX_FORMAT) as tf:
            dirs = set()
            for name, data in members:
                d = name.rsplit("/", 1)[0]
                if d not in dirs:
                    ti = tarfile.TarInfo(d)
                    ti.type = tarfile.DIRTYPE
                    tf.addfile(ti)
                    dirs.add(d)
                ti = tarfile.TarInfo(name)
                ti.size = len(data)
                ti.pax_headers = {"mtime": "1700000000.5"}
                tf.addfile(ti, io.BytesIO(data))
    return bio.getvalue()


def write_all(out: Path, orcid_ids: list[str] | None = None) -> None:
    out.mkdir(parents=True, exist_ok=True)
    d = out / "dblp"
    d.mkdir(exist_ok=True)
    gz = gzip.compress(dblp_xml(), mtime=0)
    f = d / "dblp-2026-10-03.xml.gz"
    f.write_bytes(gz)
    md5 = hashlib.md5(gz).hexdigest()
    (d / "dblp-2026-10-03.xml.gz.md5").write_text(f"{md5}  dblp-2026-10-03.xml.gz\n")
    (d / "dblp-2026-10-03.xml.gz.sha256").write_text(f"{hashlib.sha256(gz).hexdigest()}  dblp-2026-10-03.xml.gz\n")
    (out / "venues-v50.txt").write_text("# SYNTHETIC venue list\n" + "\n".join(V50) + "\n")
    (out / "venues-v10.txt").write_text("\n".join(V10) + "\n")
    (out / "api-corpus.json").write_text(json.dumps(api_corpus(), indent=1))
    pins = {"dblp_snapshot_date": "2026-10-03", "dblp_md5": md5, "dblp_bytes": len(gz), "dtd_system_id": DTD,
            "dtd_bytes": 13134, "dtd_sha256": "03ec35cb34a4227572a0e89da407b06b6e44a6cc23e19cabc3b49b702a5f897d",
            "orcid_snapshot_date": "2026-10-22", "orcid_archive": "ORCID_2026_10_summaries.tar.gz"}
    if orcid_ids is not None:
        o = out / "orcid"
        o.mkdir(exist_ok=True)
        tgz = orcid_tar_gz(orcid_members(orcid_ids))
        (o / "ORCID_2026_10_summaries.tar.gz").write_bytes(tgz)
        (o / "ORCID_2026_10_summaries.tar.gz.sha256").write_text(f"{hashlib.sha256(tgz).hexdigest()}  ORCID_2026_10_summaries.tar.gz\n")
        omd5 = hashlib.md5(tgz).hexdigest()
        art = {"title": "SYNTHETIC ORCID file", "published_date": "2026-10-22T00:00:00Z", "license": {"name": "CC0"},
               "doi": "10.5555/sc-orcid-fixture",
               "files": [{"name": "ORCID_2026_10_summaries.tar.gz", "size": len(tgz), "supplied_md5": omd5,
                          "computed_md5": omd5, "download_url": "http://127.0.0.1:9/files/1"}]}
        (o / "article.json").write_text(json.dumps(art))
        pins.update({"orcid_md5": omd5, "orcid_bytes": len(tgz)})
    import yaml  # type: ignore

    (out / "pins.yaml").write_text(yaml.safe_dump(pins, sort_keys=True))


if __name__ == "__main__":
    ids = None
    if len(sys.argv) > 2:
        ids = [x for x in Path(sys.argv[2]).read_text().split() if x]
    write_all(Path(sys.argv[1]), ids)
