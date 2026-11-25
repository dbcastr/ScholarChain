"""Structural checks of the course input files (Phase 15 work order 13). Owner: infra-engineer.

Run by scripts/tests/test-config-course-inputs.sh as
    python3 -I -B config-inputs.py <samples file> <10k file> <50k file> <dataset manifest>
Read-only: it reads the four files and prints one "VIOLATION <text>" line per finding and one
"CHECKED <text>" line per passed rule; exit 0 when there is no violation, 1 otherwise, 2 on a usage
or parse error. It never writes a file and makes no network call.

Rules for each dblp-subset-v2 input (10k, 50k), compared with the samples input as parsed YAML:
  - every key path and value is the samples input's, except under hadoop.snapshots,
    hadoop.inputs, hadoop.partitions and storageRuntime.load.maxRecords;
  - hadoop.snapshots is exactly dblp 2026-10-03, orcid 2026-10-22, and openalex and crossref each
    the placeholder RETRIEVAL-DATE-UNSET or (once filled in) a YYYY-MM-DD date, equal on both
    inputs (no opencitations key); outside comments the placeholder appears only on those lines;
  - hadoop.inputs: every entity of the samples input; opencitations empty; every other entity is
    exactly the dataset manifest's hadoop_globs_recommended glob for the input (its first word,
    <tier> replaced), so the globs come from storage.course_run_prefix, never from raw_prefix;
  - hadoop.partitions is exactly normalize 6, identifiers 3, blocking 6, candidates 6, teams 6;
  - storageRuntime.load.maxRecords is 1500000 (Phase 15 work order 53) and storageRuntime.http.maxConnections is >= 8;
  - sparkAnalytics.shufflePartitions and graphPartitions are equal in both inputs.
"""
import re
import sys

import yaml

PLACEHOLDER = "RETRIEVAL-DATE-UNSET"
DATE_RE = re.compile(r"^[0-9]{4}-[0-9]{2}-[0-9]{2}$")
RETRIEVAL_DATED = ("openalex", "crossref")
ALLOWED_PREFIXES = ("hadoop.snapshots", "hadoop.inputs", "hadoop.partitions", "storageRuntime.load.maxRecords")
SNAPSHOTS = {"dblp": "2026-10-03", "orcid": "2026-10-22", "openalex": PLACEHOLDER, "crossref": PLACEHOLDER}
PARTITIONS = {"normalize": 6, "identifiers": 3, "blocking": 6, "candidates": 6, "teams": 6}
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

violations = []
checked = []


def flatten(node, prefix=""):
    out = {}
    if isinstance(node, dict):
        for k, v in node.items():
            out.update(flatten(v, prefix + "." + str(k) if prefix else str(k)))
    else:
        out[prefix] = node
    return out


def allowed(path):
    return any(path == p or path.startswith(p + ".") for p in ALLOWED_PREFIXES)


def manifest_glob(manifest, entity, tier):
    ds = ENTITY_DATASET[entity]
    globs = manifest["datasets"][ds]["storage"]["hadoop_globs_recommended"]
    raw = globs.get("subset-v2-" + tier) if ds == "dblp" else globs.get(entity)
    if raw is None:
        return None
    return str(raw).split()[0].replace("<tier>", tier)


def check_tier(tier, text, doc, samples, manifest):
    flat, base = flatten(doc), flatten(samples)
    for path in sorted(set(flat) | set(base)):
        if allowed(path):
            continue
        if path not in flat or path not in base:
            violations.append("%s: key %s is %s the samples input" % (tier, path, "missing from" if path not in flat else "not in"))
        elif flat[path] != base[path]:
            violations.append("%s: %s = %r differs from the samples input (%r)" % (tier, path, flat[path], base[path]))
    checked.append("%s: every value outside the four allowed sections equals the samples input" % tier)

    hadoop = doc.get("hadoop", {})
    snaps = hadoop.get("snapshots")
    if not isinstance(snaps, dict) or set(snaps) != set(SNAPSHOTS) or any(
        snaps[k] != v for k, v in SNAPSHOTS.items() if v != PLACEHOLDER
    ) or any(not (snaps[k] == PLACEHOLDER or DATE_RE.match(str(snaps[k]))) for k in RETRIEVAL_DATED):
        violations.append("%s: hadoop.snapshots = %r, expected dblp 2026-10-03, orcid 2026-10-22, and openalex and crossref each %s or a YYYY-MM-DD retrieval date" % (tier, snaps, PLACEHOLDER))
    data_lines = [ln.strip() for ln in text.splitlines() if PLACEHOLDER in ln and not ln.lstrip().startswith("#")]
    if not set(data_lines) <= {'crossref: "%s"' % PLACEHOLDER, 'openalex: "%s"' % PLACEHOLDER}:
        violations.append("%s: %s must appear outside comments only as the openalex or crossref snapshot value (found %r)" % (tier, PLACEHOLDER, data_lines))
    checked.append("%s: hadoop.snapshots and the placeholder" % tier)

    inputs = hadoop.get("inputs", {})
    if set(inputs) != set(samples["hadoop"]["inputs"]):
        violations.append("%s: hadoop.inputs entities %s differ from the samples input's" % (tier, sorted(inputs)))
    if inputs.get("opencitations") != []:
        violations.append("%s: hadoop.inputs.opencitations must be empty (decision-08)" % tier)
    for entity in ENTITY_DATASET:
        want = manifest_glob(manifest, entity, tier)
        if want is None:
            violations.append("%s: the dataset manifest has no hadoop_globs_recommended entry for %s" % (tier, entity))
        elif inputs.get(entity) != [want]:
            violations.append("%s: hadoop.inputs.%s = %r, expected [%r] (dataset manifest)" % (tier, entity, inputs.get(entity), want))
    checked.append("%s: hadoop.inputs equal the dataset manifest's recommended globs" % tier)

    if hadoop.get("partitions") != PARTITIONS:
        violations.append("%s: hadoop.partitions = %r, expected %r" % (tier, hadoop.get("partitions"), PARTITIONS))
    runtime = doc.get("storageRuntime", {})
    if runtime.get("load", {}).get("maxRecords") != 1500000:
        violations.append("%s: storageRuntime.load.maxRecords must be 1500000" % tier)
    if not isinstance(runtime.get("http", {}).get("maxConnections"), int) or runtime["http"]["maxConnections"] < 8:
        violations.append("%s: storageRuntime.http.maxConnections must be at least 8" % tier)
    checked.append("%s: partitions, maxRecords and maxConnections" % tier)


def main(argv):
    if len(argv) != 5:
        print("usage: config-inputs.py <samples> <10k> <50k> <dataset manifest>", file=sys.stderr)
        return 2
    try:
        texts = [open(p, encoding="utf-8").read() for p in argv[1:4]]
        docs = [yaml.safe_load(t) for t in texts]
        manifest = yaml.safe_load(open(argv[4], encoding="utf-8"))
    except (OSError, yaml.YAMLError) as e:
        print("cannot read the inputs: %s" % e.__class__.__name__, file=sys.stderr)
        return 2
    samples = docs[0]
    for tier, text, doc in (("10k", texts[1], docs[1]), ("50k", texts[2], docs[2])):
        check_tier(tier, text, doc, samples, manifest)
    # Both inputs come from one retrieval per source (the 10k files are a filter of the 50k files),
    # so their retrieval dates are equal, placeholder or filled.
    n10, n50 = docs[1].get("hadoop", {}).get("snapshots") or {}, docs[2].get("hadoop", {}).get("snapshots") or {}
    for key in RETRIEVAL_DATED:
        if n10.get(key) != n50.get(key):
            violations.append("hadoop.snapshots.%s differs between the inputs (%r, %r)" % (key, n10.get(key), n50.get(key)))
    checked.append("the retrieval dates are equal on both inputs")
    s10, s50 = docs[1].get("sparkAnalytics", {}), docs[2].get("sparkAnalytics", {})
    for key in ("shufflePartitions", "graphPartitions"):
        if s10.get(key) != s50.get(key):
            violations.append("sparkAnalytics.%s differs between the inputs" % key)
    checked.append("sparkAnalytics partitions equal on both inputs")
    for c in checked:
        print("CHECKED " + c)
    for v in violations:
        print("VIOLATION " + v)
    return 1 if violations else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
