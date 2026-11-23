"""Course input files against the uploaded raw zone (Phase 15 work order 17). Owner: infra-engineer.

Run by scripts/tests/test-config-course-inputs.sh as
    python3 -I -B config-upload.py <10k file> <50k file> <return-set directory>
where the return-set directory is datasets/subsets/subset-v2/ (owner dataset-engineer; written by
datasets/scripts, never edited here). Read-only: it reads the two input files and the return-set
records, prints one "VIOLATION <text>" line per finding and one "CHECKED <text>" line per passed
rule; exit 0 when there is no violation, 1 otherwise, 2 on a usage or parse error. It never writes
a file and makes no network call.

Rules, for each dblp-subset-v2 input (10k, 50k):
  - the snapshot dates are the return set's: dblp and orcid as uploaded, openalex the snapshot_date
    of both OpenAlex retrieval records (works and entities), crossref that of the Crossref
    retrieval record, orcid that of the ORCID extract's archive;
  - every non-empty hadoop.inputs glob names an uploaded prefix: <dataset>/snapshot_date=<snapshot
    of that dataset>/<first glob segment>/ is a prefix of raw-zone-upload.yaml, with the same
    dataset, snapshot_date and label, and at least one object;
  - where the upload record lists the prefix's objects (objects_inline), the rest of the glob
    matches at least one listed key and no meta/ key ('*' never crosses '/', as in Hadoop's glob);
  - the ORCID prefix (too many objects to list) is matched against the ORCID extract instead: the
    glob is <label>/*/*.xml, the extract's output layout is <label>/<last 3 characters of the
    iD>/<iD>.xml, and the extract's record count for the label is at most the uploaded object count
    (the rest is meta/, which holds no .xml).
"""
import glob
import os
import re
import sys

import yaml

ENTITY_DATASET = {
    "dblp": "dblp",
    "openalexWorks": "openalex",
    "openalexAuthors": "openalex",
    "openalexInstitutions": "openalex",
    "openalexSources": "openalex",
    "openalexTopics": "openalex",
    "crossrefWorks": "crossref",
    "orcidSummaries": "orcid",
}
ORCID_LAYOUT_SUFFIX = "<label>/<last 3 characters of the iD>/<iD>.xml"

violations = []
checked = []


def glob_regex(pattern):
    """Hadoop-style glob over a key relative to the label directory: '*' stays inside one segment."""
    out = []
    for ch in pattern:
        if ch == "*":
            out.append("[^/]*")
        elif ch == "?":
            out.append("[^/]")
        else:
            out.append(re.escape(ch))
    return re.compile("^" + "".join(out) + "$")


def one_record(directory, pattern):
    paths = sorted(glob.glob(os.path.join(directory, pattern)))
    if len(paths) != 1:
        violations.append("return set: expected exactly one %s, found %d" % (pattern, len(paths)))
        return {}
    with open(paths[0], encoding="utf-8") as f:
        return yaml.safe_load(f) or {}


def main(argv):
    if len(argv) != 4:
        print("usage: config-upload.py <10k> <50k> <return-set directory>", file=sys.stderr)
        return 2
    rdir = argv[3]
    try:
        docs = {}
        for tier, p in (("10k", argv[1]), ("50k", argv[2])):
            with open(p, encoding="utf-8") as f:
                docs[tier] = yaml.safe_load(f)
        with open(os.path.join(rdir, "raw-zone-upload.yaml"), encoding="utf-8") as f:
            upload = yaml.safe_load(f)
        crossref = one_record(rdir, "crossref-retrieval-*.yaml")
        oa_works = one_record(rdir, "openalex-works-retrieval-*.yaml")
        oa_entities = one_record(rdir, "openalex-entities-retrieval-*.yaml")
        orcid = one_record(rdir, "orcid-extract.yaml")
    except (OSError, yaml.YAMLError) as e:
        print("cannot read the inputs: %s" % e.__class__.__name__, file=sys.stderr)
        return 2

    prefixes = {str(p.get("prefix")): p for p in (upload.get("prefixes") or [])}
    uploaded_dates = {}
    for p in prefixes.values():
        uploaded_dates.setdefault(str(p.get("dataset")), set()).add(str(p.get("snapshot_date")))

    expected = {
        "openalex": {str(oa_works.get("snapshot_date")), str(oa_entities.get("snapshot_date"))},
        "crossref": {str(crossref.get("snapshot_date"))},
        "orcid": {str((orcid.get("archive") or {}).get("snapshot_date"))} | uploaded_dates.get("orcid", set()),
        "dblp": uploaded_dates.get("dblp", set()),
    }
    for ds in ("openalex", "crossref"):
        expected[ds] |= uploaded_dates.get(ds, set())

    for tier, doc in docs.items():
        hadoop = (doc or {}).get("hadoop", {})
        snaps = {k: str(v) for k, v in (hadoop.get("snapshots") or {}).items()}
        for ds, want in sorted(expected.items()):
            if len(want) != 1:
                violations.append("%s: the return set records %s snapshot dates %s, not exactly one" % (tier, ds, sorted(want)))
            elif snaps.get(ds) != next(iter(want)):
                violations.append("%s: hadoop.snapshots.%s = %r, the return set records %r" % (tier, ds, snaps.get(ds), next(iter(want))))
        checked.append("%s: hadoop.snapshots equal the return set's dates (%s)" % (tier, ", ".join("%s %s" % (k, snaps.get(k)) for k in sorted(expected))))

        inputs = hadoop.get("inputs") or {}
        for entity, ds in ENTITY_DATASET.items():
            globs = [str(g) for g in (inputs.get(entity) or [])]
            if not globs:
                violations.append("%s: hadoop.inputs.%s is empty" % (tier, entity))
                continue
            for g in globs:
                label, _, rest = g.partition("/")
                key = "%s/snapshot_date=%s/%s/" % (ds, snaps.get(ds), label)
                p = prefixes.get(key)
                if p is None:
                    violations.append("%s: %s glob %r: prefix %s was not uploaded" % (tier, entity, g, key))
                    continue
                if str(p.get("dataset")) != ds or str(p.get("snapshot_date")) != snaps.get(ds) or str(p.get("label")) != label or int(p.get("objects") or 0) <= 0:
                    violations.append("%s: %s glob %r: upload record of %s disagrees (dataset, snapshot_date, label or objects)" % (tier, entity, g, key))
                    continue
                inline = p.get("objects_inline")
                rx = glob_regex(rest)
                if inline:
                    keys = [str(o.get("key")) for o in inline]
                    hits = [k for k in keys if rx.match(k)]
                    meta = [k for k in hits if k.startswith("meta/")]
                    if not hits:
                        violations.append("%s: %s glob %r matches no uploaded object of %s" % (tier, entity, g, key))
                    elif meta:
                        violations.append("%s: %s glob %r matches meta/ objects %s" % (tier, entity, g, meta))
                    else:
                        size = sum(int(o.get("bytes") or 0) for o in inline if str(o.get("key")) in hits)
                        checked.append("%s: %s glob %r matches %d uploaded objects (%d bytes) of %s" % (tier, entity, g, len(hits), size, key))
                elif ds == "orcid":
                    tiers = orcid.get("tiers") or {}
                    t = tiers.get(label) or {}
                    layout = str((orcid.get("parameters") or {}).get("output_layout", ""))
                    if rest != "*/*.xml" or not layout.endswith(ORCID_LAYOUT_SUFFIX):
                        violations.append("%s: %s glob %r does not fit the ORCID extract layout %r" % (tier, entity, g, layout))
                    elif str(t.get("prefix")) != key or not (0 < int(t.get("objects") or 0) <= int(p.get("objects") or 0)):
                        violations.append("%s: %s glob %r: the ORCID extract for %s (prefix %r, %r records) disagrees with the upload (%r objects)" % (tier, entity, g, label, t.get("prefix"), t.get("objects"), p.get("objects")))
                    else:
                        checked.append("%s: %s glob %r fits the ORCID extract: %d records (%d bytes) of %d uploaded objects in %s" % (tier, entity, g, int(t["objects"]), int(t.get("bytes") or 0), int(p["objects"]), key))
                else:
                    violations.append("%s: %s glob %r: the upload record lists no objects for %s" % (tier, entity, g, key))
    for c in checked:
        print("CHECKED " + c)
    for v in violations:
        print("VIOLATION " + v)
    return 1 if violations else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
