#!/usr/bin/env python3
"""provenance.json for the human-exported ground-truth inputs of experiment e0-fused-retrieval (decision-20 item 3).

Owner: experiment-engineer. Standard library only; no AWS call. The human runs it after the read-only download, from
the repository root (agent-report-131 step 3c, generalized to any dataset list):

    python3 -I experiments/tools/inputs_provenance.py --exp-dir experiments/e0-fused-retrieval \
        --kind in-repo|scratch-outside-repo --bucket B --prefix P --principal NAME \
        --started UTC --ended UTC --aws-cli "aws-cli/..." \
        --datasets researcher-metrics coauthor-edges semantic-summaries graph-nodes graph-edges

It reads <exp-dir>/inputs/_manifest.json, SHA256SUMS and s3-head-objects.tsv (key, ETag, VersionId, ContentLength,
LastModified per line), refuses when any downloaded file's sha256 or size differs from the export manifest, and writes
<exp-dir>/inputs/provenance.json. It records only the principal name it is given, never an account ARN.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import sys

RUN_MANIFEST = "reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-manifest.json"
GRAPH_RUN_ID = "run-ae9b974a679e96a4e4afe09036355e6c83d30df9c1bc19969ce1e15769559576"


def build(exp, kind, bucket, prefix, principal, started, ended, cli, datasets, repo="."):
    inp = os.path.join(exp, "inputs")
    with open(os.path.join(inp, "_manifest.json"), encoding="utf-8") as f:
        man = json.load(f)
    sums = {}
    with open(os.path.join(inp, "SHA256SUMS"), encoding="utf-8") as f:
        for line in f:
            if line.strip():
                h, p = line.rstrip("\n").split("  ", 1)
                sums[p] = h
    head = {}
    with open(os.path.join(inp, "s3-head-objects.tsv"), encoding="utf-8") as f:
        for line in f:
            if line.strip():
                k, etag, ver, n, lm = line.rstrip("\n").split("\t")
                head[k] = {"etag": etag.strip('"'), "versionId": ver, "contentLength": int(n), "lastModified": lm}
    mk = prefix + "/_manifest.json"
    objs = [{"dataset": "_manifest", "s3Uri": f"s3://{bucket}/{mk}", "localPath": "_manifest.json",
             "sha256": sums.get("_manifest.json"), **head.get(mk, {})}]
    bad = []
    for d in datasets:
        entry = (man.get("datasets") or {}).get(d)
        if entry is None:
            bad.append(f"{d} (not in the export manifest)")
            continue
        for f in entry["files"]:
            rel = f["path"].split("load-exports/", 1)[1]
            key = prefix + "/" + rel
            h = head.get(key, {})
            if sums.get(rel) != f["sha256"] or h.get("contentLength") != f["bytes"]:
                bad.append(rel)
            objs.append({"dataset": d, "s3Uri": f"s3://{bucket}/{key}", "localPath": rel, "sha256": sums.get(rel),
                         "bytes": f["bytes"], "recordCount": f["recordCount"], **h})
    if bad:
        raise ValueError("MISMATCH against _manifest.json (sha256 or size): " + ", ".join(bad))
    rm = os.path.join(repo, RUN_MANIFEST)
    with open(rm, "rb") as f:
        rm_sha = hashlib.sha256(f.read()).hexdigest()
    out = {
        "schemaVersion": "scholarchain-experiment-inputs-provenance-v1",
        "experimentId": os.path.basename(os.path.normpath(exp)),
        "purpose": "ground truth for the automatic labels of the fused-retrieval evaluation (decision-20)",
        "deviation": ("decision-17 deviation, approved in decision-20 item 3: exported by the human architect with a "
                      "broader role; no agent principal can read these objects"),
        "sourcePipelineRun": "p15-10k-07",
        "graphRunId": GRAPH_RUN_ID,
        "runManifest": {"path": RUN_MANIFEST, "sha256": rm_sha},
        "exportManifest": {"schemaVersion": man.get("schemaVersion"), "runId": man.get("runId")},
        "datasets": list(datasets),
        "datasetRecordCounts": {d: man["datasets"][d]["recordCount"] for d in datasets},
        "storage": kind,
        "region": "us-east-1",
        "principalName": principal,
        "downloadStartedUtc": started,
        "downloadEndedUtc": ended,
        "awsCli": cli,
        "objects": objs,
    }
    with open(os.path.join(inp, "provenance.json"), "w", encoding="utf-8") as fh:
        json.dump(out, fh, indent=2, sort_keys=True)
        fh.write("\n")
    return out


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="Write provenance.json for the e0 ground-truth inputs.")
    ap.add_argument("--exp-dir", required=True)
    ap.add_argument("--kind", required=True, choices=["in-repo", "scratch-outside-repo"])
    ap.add_argument("--bucket", required=True)
    ap.add_argument("--prefix", required=True)
    ap.add_argument("--principal", required=True)
    ap.add_argument("--started", required=True)
    ap.add_argument("--ended", required=True)
    ap.add_argument("--aws-cli", required=True)
    ap.add_argument("--datasets", nargs="+", required=True)
    a = ap.parse_args(argv)
    try:
        out = build(a.exp_dir, a.kind, a.bucket, a.prefix, a.principal, a.started, a.ended, a.aws_cli, a.datasets)
    except (ValueError, OSError, KeyError) as e:
        print(f"REFUSED {e}", file=sys.stderr)
        return 3
    print(f"provenance.json written: {len(out['objects'])} objects; every sha256 and size matches _manifest.json")
    return 0


if __name__ == "__main__":
    sys.exit(main())
