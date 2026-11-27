#!/usr/bin/env python3
"""Phase 16 group 7: deployment-from-approved-plan checks over the committed deployment records. Owner:
experiment-engineer. Standard library only. Version deploy-records-v1 (PLAN.md section 8). No AWS call.

Two modes:
  - collect (offline_run.py, kind offline-deploy-records): for each reports/deployments/<id>/deployment.json at the
    run's commit, checks (read only, git and files):
      approvalRecordCommitted  approvalRecord is a committed file under docs/agent-runs/
      planShaMatches           the record's plan_sha256 equals deployment.json planSha256
      gitShaMatches            the record's git_sha equals deployment.json gitSha
      gitShaIsCommit           gitSha names an existing commit
      headDescends             headSha descends from gitSha
      reportPresent            deployment-report.md exists
      smokePresent             smoke-test.json exists (expected only for a deployment that reached verification)
    and writes raw deployment-checks.jsonl (one object per deployment, with its result kept as recorded: failed and
    rolled-back deployments stay in, as negative results).
  - derive:  python3 -I experiments/tools/deploy_records.py derive experiments/p16-deploy-records/raw/<run_id>
    writes deployment_checks.csv, deployment_summary.csv, summary.md, derived-manifest.json
    (default experiments/p16-evaluation/derived/<run_id>/).
"""

from __future__ import annotations

import argparse
import collections
import json
import os
import re
import subprocess
import sys

sys.dont_write_bytecode = True  # no __pycache__ in the repository: the collector refuses an untracked file
HERE = os.path.dirname(os.path.realpath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import p16common as c  # noqa: E402

VERSION = "deploy-records-v1"
CHECKS = ("approvalRecordCommitted", "planShaMatches", "gitShaMatches", "gitShaIsCommit", "headDescends",
          "reportPresent", "smokePresent")


def git_ok(repo, *args):
    return subprocess.run(["git", "-C", repo, *args], capture_output=True, timeout=60).returncode == 0


def record_field(text, key):
    for line in text.splitlines():
        m = re.match(r"^\s*" + re.escape(key) + r":\s*([^\s#]*)", line)
        if m:
            return m.group(1)
    return ""


def check_deployment(repo, ddir):
    j = c.load_json(os.path.join(ddir, "deployment.json"))
    out = {"deploymentId": j.get("deploymentId"), "result": j.get("result"), "gitSha": j.get("gitSha"),
           "approvalRecord": j.get("approvalRecord")}
    rel = j.get("approvalRecord") or ""
    path = os.path.join(repo, *rel.split("/")) if c.is_safe_relpath(rel) else None
    committed = bool(path and rel.startswith("docs/agent-runs/") and os.path.isfile(path)
                     and git_ok(repo, "ls-files", "--error-unmatch", "--", rel))
    text = c.read_text(path) if committed else ""
    sha = j.get("gitSha") or ""
    is_commit = bool(re.fullmatch(r"[0-9a-f]{40}", sha)) and git_ok(repo, "cat-file", "-e", f"{sha}^{{commit}}")
    head = j.get("headSha") or ""
    out.update({
        "approvalRecordCommitted": committed,
        "planShaMatches": committed and record_field(text, "plan_sha256") == j.get("planSha256"),
        "gitShaMatches": committed and record_field(text, "git_sha") == sha,
        "gitShaIsCommit": is_commit,
        "headDescends": is_commit and bool(re.fullmatch(r"[0-9a-f]{40}", head))
        and git_ok(repo, "merge-base", "--is-ancestor", sha, head),
        "reportPresent": os.path.isfile(os.path.join(ddir, "deployment-report.md")),
        "smokePresent": os.path.isfile(os.path.join(ddir, "smoke-test.json")),
    })
    return out


def collect(ctx):
    root = os.path.join(ctx.repo, *ctx.params["deploymentsDir"].split("/"))
    rows = [check_deployment(ctx.repo, os.path.join(root, d)) for d in sorted(os.listdir(root))
            if os.path.isfile(os.path.join(root, d, "deployment.json"))]
    if not rows:
        raise c.P16Error("no deployment.json found")
    ctx.write_raw("deployment-checks.jsonl", "".join(json.dumps(r, sort_keys=True) + "\n" for r in rows))


def derive(raw_dir, out_dir=None):
    rec, files = c.load_run(raw_dir)
    if rec.get("kind") != "offline-deploy-records":
        raise c.P16Error(f"run kind {rec.get('kind')} is not offline-deploy-records")
    repo, _exp, run_id = c.locate_raw(raw_dir)
    out_dir = out_dir or c.default_out(repo, run_id)
    c.check_out_dir(out_dir)
    if "deployment-checks.jsonl" not in files:
        raise c.P16Error(f"run {run_id} has no deployment-checks.jsonl (status {rec.get('status')})")
    with open(files["deployment-checks.jsonl"]["abs"], encoding="utf-8") as f:
        rows = [json.loads(x) for x in f if x.strip()]
    out = c.Outputs()
    out.csv("deployment_checks.csv", ["deploymentId", "result", "gitSha", "approvalRecord", *CHECKS],
            [[r["deploymentId"], r["result"], r["gitSha"], r["approvalRecord"], *[r[k] for k in CHECKS]] for r in rows])
    summ = []
    for k in CHECKS:
        p = c.proportion_cells(sum(1 for r in rows if r[k]), len(rows))
        summ.append([k, p["k"], p["n"], p["value"], p["cpLow"], p["cpHigh"]])
    bound = [r for r in rows if all(r[k] for k in CHECKS[:5])]
    p = c.proportion_cells(len(bound), len(rows))
    summ.append(["bound to an approved plan (first five checks)", p["k"], p["n"], p["value"], p["cpLow"], p["cpHigh"]])
    out.csv("deployment_summary.csv", ["check", "k", "n", "share", "cp_low", "cp_high"], summ)
    res = collections.Counter(r["result"] for r in rows)
    md = [f"# Deployment records ({VERSION}), run {run_id}\n",
          f"{len(rows)} deployment records; results {dict(sorted(res.items(), key=str))}. Failed and rolled-back "
          "deployments are kept as negative results. A live re-deployment was not performed (offline scope).\n",
          c.md_table(["check", "k", "n", "share"], [[s[0], s[1], s[2], s[3]] for s in summ])]
    out.text("summary.md", "\n".join(md))
    rec_sha = c.sha256_file(os.path.join(os.path.realpath(raw_dir), "run-record.json"))
    out.json("derived-manifest.json", c.derived_manifest(out, [__file__, os.path.join(HERE, "p16common.py")], VERSION,
                                                         raw_dir, rec_sha, [{"path": files["deployment-checks.jsonl"]["path"],
                                                                             "sha256": files["deployment-checks.jsonl"]["sha256"]}]))
    return out.write(out_dir)


def main(argv=None):
    ap = argparse.ArgumentParser(description="Deployment-record checks.")
    ap.add_argument("mode", choices=["derive"])
    ap.add_argument("raw_dir")
    ap.add_argument("--out")
    a = ap.parse_args(argv)
    try:
        print(f"DERIVED {derive(a.raw_dir, a.out)}")
    except (c.P16Error, OSError, ValueError, KeyError) as e:
        print(f"REFUSED {type(e).__name__}: {e}", file=sys.stderr)
        return 3
    return 0


if __name__ == "__main__":
    sys.exit(main())
