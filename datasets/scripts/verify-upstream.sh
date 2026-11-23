#!/usr/bin/env bash
# Re-verify the manifest's upstream facts against live official metadata. Owner: dataset-engineer.
#
# Downloads metadata only (a few MB in total) through each fetch script's --metadata mode, then
# compares: dblp MD5 and Content-Length; OpenAlex snapshot date, total bytes, and CC0 license;
# ORCID summaries size, MD5, and CC0 license; OpenCitations total bytes, first-file MD5, and CC0
# license; the Crossref 10.5555 prefix owner. Exits non-zero on any drift; the manifest then
# needs a reviewed update.

set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
source "${HERE}/common.sh"
export SC_REFRESH=1

"${HERE}/fetch-dblp.sh" --metadata
"${HERE}/fetch-openalex.sh" --metadata --accept-new-snapshot
"${HERE}/fetch-orcid.sh" --metadata --article-id 34697766
"${HERE}/fetch-opencitations.sh" --metadata
"${HERE}/fetch-crossref.sh" --metadata

python3 -I -B - "${SC_DATASETS_DIR}/dataset-manifest.yaml" "${SC_CACHE}" <<'PY'
import json, sys, re
from pathlib import Path
import yaml
m = yaml.safe_load(open(sys.argv[1], encoding="utf-8"))["datasets"]
cache = Path(sys.argv[2])
errs, oks = [], []
def check(label, expected, actual):
    (oks if expected == actual else errs).append(f"{label}: manifest={expected!r} upstream={actual!r}")

d = m["dblp"]; snap = d["snapshot"]["snapshot_date"]
dd = cache / "dblp" / f"snapshot_date={snap}"
check("dblp md5", d["integrity"]["published_checksums"][0]["value"], (dd / f"dblp-{snap}.xml.gz.md5").read_text().split()[0])
cl = [l.split(":", 1)[1].strip() for l in (dd / "headers.txt").read_text().splitlines() if l.lower().startswith("content-length")]
check("dblp bytes", d["size"]["expected"]["bytes"], int(cl[-1]) if cl else None)

o = m["openalex"]; om = json.loads((cache / "openalex" / "metadata" / "manifest.json").read_text())
check("openalex snapshot_date", o["snapshot"]["snapshot_date"], om["date"])
check("openalex bytes", o["size"]["expected"]["bytes"], om["meta"]["content_length"])
check("openalex license CC0", True, "CC0 1.0 Universal" in (cache / "openalex" / "metadata" / "LICENSE.txt").read_text())

r = m["orcid"]; fa = json.loads((cache / "orcid" / "figshare-34697766" / "article.json").read_text())
summ = next(f for f in fa["files"] if f["name"].endswith("_summaries.tar.gz"))
check("orcid summaries bytes", r["size"]["expected"]["bytes"], summ["size"])
check("orcid summaries md5", r["integrity"]["published_checksums"][0]["value"], summ["supplied_md5"] or summ["computed_md5"])
check("orcid license", "CC0", fa["license"]["name"])
check("orcid activities total", r["size"]["expected"]["activities_bytes_total"], sum(f["size"] for f in fa["files"] if "_activities_" in f["name"]))

c = m["opencitations"]; ca = json.loads((cache / "opencitations" / "figshare-24356626" / "csv-article.json").read_text())
check("opencitations bytes", c["size"]["expected"]["bytes"], sum(f["size"] for f in ca["files"]))
first = ca["files"][0]
check("opencitations first md5", c["integrity"]["published_checksums"][0]["value"], first["supplied_md5"] or first["computed_md5"])
check("opencitations license", "CC0", ca["license"]["name"])

p = json.loads((cache / "crossref" / "metadata" / "prefix-10.5555.json").read_text())["message"]
check("crossref 10.5555 owner", "Test accounts", p["name"])

for s in oks: print("OK  ", s)
for s in errs: print("DRIFT", s)
print(f"verify-upstream: {len(oks)} facts match, {len(errs)} drifted")
sys.exit(1 if errs else 0)
PY
