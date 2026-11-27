#!/usr/bin/env python3
"""Phase 16 group 7: regeneration and clean-build tables. Owner: experiment-engineer. Standard library only.
Version repro-tables-v1 (PLAN.md section 8).

    python3 -I experiments/tools/regen_check.py experiments/p16-repro-regen/raw/<run_id> [--out DIR]
    python3 -I experiments/tools/regen_check.py experiments/p16-clean-build/raw/<run_id> [--out DIR]

offline-repro-regen run: reads raw regen-results.jsonl, written by offline_run.py after it extracted each committed
derived directory's generator from git (its sha256 must equal the derived-manifest's), ran it on the frozen raw
directory with --out in the scratch work directory, and compared every file byte for byte (derived-manifest.json as
JSON with generator.path normalised, because the generator ran from a scratch copy). Writes regen_targets.csv (one row
per derived directory: status, files compared, files equal) and regen_files.csv (one row per file).

offline-repro-build run: reads raw build-summary.json and writes clean_build.csv (commit, exit code, wall seconds,
per-project test totals as printed, markTestRun seen). Every attempt is its own run ID; a pass is never reported after
a silent retry (PLAN.md section 8 threats: the QueryWorkerSuite timing flake, F7).

Both write summary.md and derived-manifest.json (default experiments/p16-evaluation/derived/<run_id>/).
"""

from __future__ import annotations

import argparse
import json
import os
import sys

sys.dont_write_bytecode = True  # no __pycache__ in the repository: the collector refuses an untracked file
HERE = os.path.dirname(os.path.realpath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import p16common as c  # noqa: E402

VERSION = "repro-tables-v1"


def derive(raw_dir, out_dir=None):
    rec, files = c.load_run(raw_dir)
    repo, _exp, run_id = c.locate_raw(raw_dir)
    out_dir = out_dir or c.default_out(repo, run_id)
    c.check_out_dir(out_dir)
    out = c.Outputs()
    kind = rec.get("kind")
    if kind == "offline-repro-regen":
        if "regen-results.jsonl" not in files:
            raise c.P16Error(f"run {run_id} has no regen-results.jsonl (status {rec.get('status')})")
        with open(files["regen-results.jsonl"]["abs"], encoding="utf-8") as f:
            results = [json.loads(x) for x in f if x.strip()]
        trows, frows = [], []
        for r in results:
            fl = r.get("files") or []
            trows.append([r["target"], r["generatorCommit"], r.get("generatorVersion"), r["generatorSha256"],
                          r["status"], r.get("exitCode"), len(fl), sum(1 for x in fl if x["equal"]), r.get("reason")])
            for x in fl:
                frows.append([r["target"], x["file"], x["committed"], x["regenerated"], x["equal"], x["comparison"],
                              x.get("committedSha256"), x.get("regeneratedSha256")])
        out.csv("regen_targets.csv", ["derived_dir", "generator_commit", "generator_version", "generator_sha256",
                                      "status", "exit_code", "files_compared", "files_equal", "reason"], trows)
        out.csv("regen_files.csv", ["derived_dir", "file", "committed", "regenerated", "equal", "comparison",
                                    "committed_sha256", "regenerated_sha256"], frows)
        ident = sum(1 for r in results if r["status"] == "IDENTICAL")
        md = [f"# Regeneration of committed derived tables ({VERSION}), run {run_id}\n",
              f"Run status {rec.get('status')}. {ident} of {len(results)} derived directories regenerated identically.\n",
              c.md_table(["derived directory", "generator", "status", "files equal"],
                         [[t[0], t[2], t[4], f"{t[7]}/{t[6]}"] for t in trows])]
        used = [files["regen-results.jsonl"]]
    elif kind == "offline-repro-build":
        if "build-summary.json" not in files:
            raise c.P16Error(f"run {run_id} has no build-summary.json (status {rec.get('status')}); the attempt failed "
                             "before sbt ran, see run-record.json")
        s = c.load_json(files["build-summary.json"]["abs"])
        rows = [[s["commit"], s["exitCode"], s["wallSeconds"], i + 1, t[0], t[1], t[2], t[3], t[4], "passed"]
                for i, t in enumerate(s["passedTotals"])]
        rows += [[s["commit"], s["exitCode"], s["wallSeconds"], len(rows) + i + 1, t[0], t[1], t[2], t[3], t[4], "failed"]
                 for i, t in enumerate(s["failedTotals"])]
        out.csv("clean_build.csv", ["commit", "exit_code", "wall_seconds", "totals_line", "total", "failed", "errors",
                                    "passed", "ignored", "line_kind"], rows)
        md = [f"# Clean-clone build ({VERSION}), run {run_id}\n",
              f"Run status {rec.get('status')}; commit {s['commit']}; sbt check exit {s['exitCode']}; "
              f"{s['wallSeconds']} s; markTestRun seen: {s['markTestRunSeen']}.\n",
              f"Method: {s['method']}.\n",
              "One attempt per run ID. Report every attempt (for example '1 of 2 attempts passed').\n"]
        used = [files["build-summary.json"]]
    else:
        raise c.P16Error(f"run kind {kind} is neither offline-repro-regen nor offline-repro-build")
    out.text("summary.md", "\n".join(md))
    rec_sha = c.sha256_file(os.path.join(os.path.realpath(raw_dir), "run-record.json"))
    out.json("derived-manifest.json", c.derived_manifest(out, [__file__, os.path.join(HERE, "p16common.py")], VERSION,
                                                         raw_dir, rec_sha,
                                                         [{"path": v["path"], "sha256": v["sha256"]} for v in used]))
    return out.write(out_dir)


def main(argv=None):
    ap = argparse.ArgumentParser(description="Regeneration and clean-build tables.")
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
