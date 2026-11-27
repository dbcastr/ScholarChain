#!/usr/bin/env python3
"""Self-test of experiments/tools/offline_run.py on SYNTHETIC git repositories in a temporary directory. Owner:
experiment-engineer. Nothing here touches the real repository's experiments/ tree, runs sbt or java, or makes any
network call: the sbt and java steps of the er-gold and test-capture kinds are replaced by fakes, the version probe
(tool_versions) is replaced by a stub, and offline_run's subprocess module is wrapped so that starting a command named
sbt or java fails the test before the process starts (repair 04).

    python3 -I experiments/tools/test_offline_run.py

Covers every pre-run refusal with a synthetic record (mirroring the runner's approval gate): manifest schema (exit 25),
uncommitted manifest, dirty tree (20), each approval-record check (21: missing key, not approved, experiment_id,
manifest_path, manifest_sha256, environment, region, cost bound, run_id shape, file name, location, expiry, the 72 h
window, unknown commit, non-ancestor commit, drift), raw directory exists (26), run ID already used (21), input sha256
mismatch (11), work directory inside the repository (2); and the run paths: a SUCCEEDED record-only run, a FAILED run
that is kept with its step log, the er-gold orchestration with its determinism check, and the regeneration kind
running a real generator copy extracted from git (identical, then a changed committed table detected).
Repair 03 additions: an approval record modified after its commit (unstaged and staged: 20 from execute, 21 from the
approval gate), a committed symbolic link as the record (21), the off-repository input root recorded with '~', the
test-capture success path, and the clean-build kind (clone, detached checkout, status and HEAD checks, build in the
clone) with the sbt launcher replaced by a Python stub, for success and a kept FAILED run. sbt is never started.
Repair 04 addition: the NoSbtOrJava tests check that the subprocess wrapper refuses sbt and java and that the version
probe is the stub, and the sbt-kind run tests check that the recorded tool versions are the stub's.
"""

import datetime as dt
import json
import os
import sys
import time
import unittest

sys.dont_write_bytecode = True  # no __pycache__ in the repository: the collector refuses an untracked file
HERE = os.path.dirname(os.path.realpath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import offline_run as orun  # noqa: E402
import p16common as c  # noqa: E402
import p16testkit as kit  # noqa: E402

EXP = "p16-demo"

# Repair 04 (review-report-04 finding C): no sbt and no java process is started by this file.
# (1) offline_run's version probe (tool_versions, which runs `java -version` and `sbt --script-version` for the sbt
#     kinds) is replaced by a stub that records the kind and returns fixed strings;
# (2) offline_run's subprocess module is replaced by a proxy that fails the test, before anything is started, if a
#     command whose first word is named sbt or java (any directory) goes through subprocess.run or subprocess.Popen.
FORBIDDEN_LAUNCHERS = ("sbt", "java")
VERSION_PROBES = []
REAL_TOOL_VERSIONS = orun.tool_versions
REAL_SUBPROCESS = orun.subprocess
STUB_JAVA = "stub (no JVM started)"


def stub_tool_versions(kind):
    VERSION_PROBES.append(kind)
    v = {"python": "stub", "git": "stub (version probe not run in the self-test)"}
    if kind in orun.SBT_KINDS:
        v.update(java=STUB_JAVA, sbtScript="stub (sbt not started)")
    return v


class NoSbtOrJavaProxy:
    """Stands in for the subprocess module inside offline_run; every other attribute is the real module's."""

    def __getattr__(self, name):
        return getattr(REAL_SUBPROCESS, name)

    @staticmethod
    def check(argv):
        words = argv.split() if isinstance(argv, (str, bytes)) else list(argv)
        first = os.path.basename(os.fsdecode(words[0])) if words else ""
        if first in FORBIDDEN_LAUNCHERS:
            raise AssertionError(f"self-test tried to start {first}: {argv!r}")

    def run(self, argv, *args, **kwargs):
        self.check(argv)
        return REAL_SUBPROCESS.run(argv, *args, **kwargs)

    def Popen(self, argv, *args, **kwargs):  # noqa: N802 (the subprocess name)
        self.check(argv)
        return REAL_SUBPROCESS.Popen(argv, *args, **kwargs)


orun.tool_versions = stub_tool_versions
orun.subprocess = NoSbtOrJavaProxy()


def manifest(kind="offline-answer-audit", params=None, inputs=None, **over):
    m = {"schemaVersion": orun.MANIFEST_SCHEMA, "experimentId": EXP, "kind": kind, "environment": "local",
         "region": None, "regionReason": "offline", "costBoundUsd": 0, "maxDurationMinutes": 5,
         "inputs": inputs if inputs is not None else [], "notes": "synthetic",
         "parameters": params if params is not None else {"e0RunId": "e0-fused-retrieval-p15-10k-07-r1"}}
    m.update(over)
    return m


def utc(t):
    return dt.datetime.fromtimestamp(t, dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


class Base(unittest.TestCase):
    def build(self, m=None, extra=None):
        self.repo = kit.init_repo(os.path.join(kit.tmpdir(), "repo"))
        kit.write(os.path.join(self.repo, "data", "in.txt"), b"input bytes\n")
        if m is None:
            m = manifest(inputs=[{"id": "in", "root": "repo", "path": "data/in.txt",
                                  "sha256": c.sha256_bytes(b"input bytes\n")}])
        self.mpath = os.path.join(self.repo, "experiments", EXP, "manifest.json")
        kit.write(self.mpath, c.canonical_json(m))
        for rel, data in (extra or {}).items():
            kit.write(os.path.join(self.repo, *rel.split("/")), data)
        self.sha = kit.commit_all(self.repo, "code")
        self.work = kit.tmpdir()
        return self.sha

    def record(self, run_id="p16-demo-r1", name=None, date=None, drop=(), **over):
        now = time.time()
        f = {"experiment_id": EXP, "manifest_path": f"experiments/{EXP}/manifest.json",
             "manifest_sha256": c.sha256_file(self.mpath), "git_sha": self.sha, "environment": "local", "region": "none",
             "run_id": run_id, "expires_utc": utc(now + 24 * 3600), "cost_bound_usd": "0", "approved_by": "Tester",
             "experiment_run_approved": "true"}
        f.update(over)
        text = "".join(f"{k}: {v}\n" for k, v in f.items() if k not in drop)
        rel = name or f"docs/agent-runs/phase-16/experiment-approval-{run_id}.md"
        self.rpath = os.path.join(self.repo, *rel.split("/"))
        kit.write(self.rpath, text)
        kit.commit_all(self.repo, "approval", date=date)
        return self.rpath

    def run_it(self):
        return orun.execute(self.mpath, self.rpath, self.work)

    def refused(self, code):
        with self.assertRaises(orun.Refusal) as cm:
            self.run_it()
        self.assertEqual(cm.exception.code, code, str(cm.exception))
        self.assertFalse(os.path.exists(os.path.join(self.repo, "experiments", EXP, "raw", "p16-demo-r1")))
        return str(cm.exception)


class ManifestSchema(Base):
    def check(self, m, fragment):
        repo = kit.init_repo(os.path.join(kit.tmpdir(), "repo"))
        p = os.path.join(repo, "experiments", EXP, "manifest.json")
        kit.write(p, c.canonical_json(m))
        with self.assertRaises(orun.Refusal) as cm:
            orun.load_manifest(p)
        self.assertEqual(cm.exception.code, 25)
        self.assertIn(fragment, str(cm.exception))

    def test_refusals(self):
        self.check(dict(manifest(), command="rm"), "unknown keys")
        self.check(manifest(kind="query-set"), "kind")
        self.check(manifest(costBoundUsd=1), "costBoundUsd")
        self.check(manifest(region="us-east-1"), "region")
        self.check(manifest(environment="course"), "environment")
        self.check(manifest(experimentId="other"), "experimentId")
        self.check(manifest(params={"e0RunId": "x"}), "out of bounds")
        self.check(manifest(params={"e0RunId": "e0-fused-retrieval-p15-10k-07-r1", "extra": 1}), "parameters")
        self.check(manifest(inputs=[{"id": "a", "root": "repo", "path": "../etc/x", "sha256": "0" * 64}]), "relative")
        self.check(manifest(inputs=[{"id": "a", "root": "web", "path": "x", "sha256": "0" * 64}]), "root")
        self.check(manifest(inputs=[{"id": "a", "root": "repo", "path": "x"}]), "exactly one")
        self.check(manifest(inputs=[{"id": "a", "root": "repo", "path": "x", "listedIn": "zz", "listedAs": "x"}]),
                   "not an input id")
        self.check(manifest(kind="offline-repro-build", params={"commit": "a" * 40, "sbtCommand": ["test"]}),
                   "out of bounds")

    def test_validate_cli(self):
        self.build()
        self.assertEqual(orun.main(["--validate-manifest", self.mpath]), 0)


class ApprovalGate(Base):
    def test_success_record_only(self):
        self.build()
        self.record()
        status, raw, reason = self.run_it()
        self.assertEqual(status, "SUCCEEDED", reason)
        rec, files = c.load_run(raw)
        self.assertEqual(rec["runId"], "p16-demo-r1")
        self.assertEqual(rec["commitSha"], self.sha)
        self.assertIsNone(rec["region"])
        self.assertEqual(rec["approvalRecord"]["path"], "docs/agent-runs/phase-16/experiment-approval-p16-demo-r1.md")
        self.assertEqual(json.loads(kit.read(files["inputs-verified.json"]["abs"]))[0]["id"], "in")
        self.assertTrue(rec["startedAt"] <= rec["endedAt"])

    def test_uncommitted_manifest(self):
        self.build()
        self.record()
        kit.write(self.mpath, c.canonical_json(manifest(notes="changed")))
        self.refused(21)

    def test_dirty_tree(self):
        self.build()
        self.record()
        kit.write(os.path.join(self.repo, "stray.txt"), b"x")
        self.refused(20)

    def test_modified_approval_record(self):
        """An approval record changed after its commit, unstaged or staged: execute() stops at the clean-tree gate
        (20), and the approval gate on its own refuses it as uncommitted (21)."""
        m = manifest(inputs=[{"id": "in", "root": "repo", "path": "data/in.txt",
                              "sha256": c.sha256_bytes(b"input bytes\n")}])
        for staged in (False, True):
            with self.subTest(staged=staged):
                self.build()
                self.record()
                with open(self.rpath, "a", encoding="utf-8") as f:
                    f.write("note: edited after the commit\n")
                if staged:
                    kit.git(self.repo, "add", "-A")
                self.refused(20)
                with self.assertRaises(orun.Refusal) as cm:
                    orun.check_approval(self.repo, self.rpath, m, f"experiments/{EXP}/manifest.json",
                                        c.sha256_file(self.mpath))
                self.assertEqual(cm.exception.code, 21)
                self.assertIn("uncommitted changes", str(cm.exception))

    def test_symlinked_approval_record(self):
        """A committed symbolic link at the record's path is refused (21), although its target holds a valid record."""
        self.build()
        self.record(name="docs/agent-runs/phase-16/target-record.md")
        link_rel = "docs/agent-runs/phase-16/experiment-approval-p16-demo-r1.md"
        link = os.path.join(self.repo, *link_rel.split("/"))
        os.symlink("target-record.md", link)
        kit.commit_all(self.repo, "symlinked approval")
        self.rpath = link
        self.assertIn("symbolic link", self.refused(21))

    def test_input_roots_recorded(self):
        """PLAN.md 3.4: the off-repository root is recorded (home written '~'); repository inputs are not."""
        base = kit.tmpdir()
        ext = os.path.join(base, "export")
        kit.write(os.path.join(ext, "x", "part.gz"), b"export bytes")
        self.build(m=manifest(inputs=[{"id": "in", "root": "repo", "path": "data/in.txt",
                                       "sha256": c.sha256_bytes(b"input bytes\n")},
                                      {"id": "ext", "root": "export", "path": "x/part.gz",
                                       "sha256": c.sha256_bytes(b"export bytes")}]))
        self.record()
        env = dict(os.environ, HOME=base, SCHOLARCHAIN_P16_EXPORT_DIR=ext)
        status, raw, reason = orun.execute(self.mpath, self.rpath, self.work, env=env)
        self.assertEqual(status, "SUCCEEDED", reason)
        rec, _files = c.load_run(raw)
        self.assertEqual(rec["inputRoots"], {"export": {"path": "~/export", "how": "environment",
                                                        "variable": "SCHOLARCHAIN_P16_EXPORT_DIR"}})
        self.assertTrue(all("resolvedPath" not in i for i in rec["inputs"]))

    def test_record_fields(self):
        cases = [
            ({"drop": ("approved_by",)}, "lacks 'approved_by:'"),
            ({"experiment_run_approved": "false"}, "does not approve"),
            ({"experiment_id": "other"}, "experiment_id"),
            ({"manifest_path": "experiments/other/manifest.json"}, "manifest_path"),
            ({"manifest_sha256": "0" * 64}, "manifest_sha256"),
            ({"environment": "course"}, "environment"),
            ({"region": "us-east-1"}, "region"),
            ({"cost_bound_usd": "1"}, "cost_bound_usd"),
            ({"run_id": "BAD_ID", "name": "docs/agent-runs/phase-16/experiment-approval-BAD_ID.md"}, "run_id"),
            ({"name": "docs/agent-runs/phase-16/approval.md"}, "must be named"),
            ({"name": "notes/experiment-approval-p16-demo-r1.md"}, "docs/agent-runs"),
            ({"git_sha": "abc"}, "40 lowercase hex"),
            ({"git_sha": "1" * 40}, "does not exist"),
        ]
        for over, fragment in cases:
            with self.subTest(fragment=fragment):
                self.build()
                self.record(**over)
                self.assertIn(fragment, self.refused(21))

    def test_expiry_and_window(self):
        self.build()
        past = time.time() - 80 * 3600
        self.record(expires_utc=utc(time.time() - 3600), date=utc(past))
        self.assertIn("expired", self.refused(21))
        self.build()
        self.record(expires_utc=utc(time.time() + 100 * 3600))
        self.assertIn("72 hours", self.refused(21))

    def test_drift_and_ancestry(self):
        self.build()
        kit.write(os.path.join(self.repo, "data", "later.txt"), b"later")
        kit.commit_all(self.repo, "drift")
        self.record()
        self.assertIn("only the approval record", self.refused(21))
        self.build()
        base = self.sha
        kit.git(self.repo, "checkout", "-q", "-b", "side")
        kit.write(os.path.join(self.repo, "side.txt"), b"s")
        side = kit.commit_all(self.repo, "side")
        kit.git(self.repo, "checkout", "-q", "main")
        self.sha = side
        self.record()
        self.assertIn("does not descend", self.refused(21))
        self.assertTrue(base)

    def test_raw_exists_and_run_id_used(self):
        self.build(extra={f"experiments/{EXP}/raw/p16-demo-r1/old.txt": b"old"})
        self.record()
        with self.assertRaises(orun.Refusal) as cm:
            self.run_it()
        self.assertEqual(cm.exception.code, 26)
        self.build(extra={"experiments/other/raw/x-r1/run-record.json": json.dumps({"runId": "p16-demo-r1"})})
        self.record()
        self.assertIn("already used", self.refused(21))

    def test_input_mismatch_and_work_dir(self):
        self.build(m=manifest(inputs=[{"id": "in", "root": "repo", "path": "data/in.txt", "sha256": "0" * 64}]))
        self.record()
        self.refused(11)
        self.build()
        self.record()
        self.work = os.path.join(self.repo, "scratch")
        self.refused(2)


class Kinds(Base):
    def test_failed_run_is_kept(self):
        params = {"sbtProject": "sparkAnalytics", "moduleDir": "modules/spark",
                  "suites": ["scholarchain.spark.algorithms.AlgorithmSuite"]}
        self.build(m=manifest(kind="offline-test-capture", params=params))
        self.record()
        orig = orun.Ctx.run_cmd
        orun.Ctx.run_cmd = lambda self, name, argv, cwd=None, env=None, log=True: (
            orig(self, name, ["false"], cwd, env, log))
        try:
            status, raw, reason = self.run_it()
        finally:
            orun.Ctx.run_cmd = orig
        self.assertEqual(status, "FAILED")
        self.assertIn("exited 1", reason)
        rec, files = c.load_run(raw)
        self.assertEqual(rec["status"], "FAILED")
        self.assertEqual(rec["steps"][0]["exitCode"], 1)
        self.assertTrue(any(k.startswith("steps/") for k in files))

    def with_stub_sbt(self, code):
        """Replace the sbt launcher by `python3 -c <code>` (no sbt, no JVM); returns a restore function."""
        orig = orun.sbt_argv
        orun.sbt_argv = lambda *commands: [sys.executable, "-I", "-c", code]
        return lambda: setattr(orun, "sbt_argv", orig)

    def test_test_capture_success(self):
        suite = "scholarchain.spark.algorithms.AlgorithmSuite"
        params = {"sbtProject": "sparkAnalytics", "moduleDir": "modules/spark", "suites": [suite]}
        self.build(m=manifest(kind="offline-test-capture", params=params))
        self.record()
        xml = '<testsuite name="%s" tests="2" failures="0" errors="0"/>' % suite
        restore = self.with_stub_sbt(
            "import os\np = os.path.join('modules', 'spark', 'target', 'test-reports')\nos.makedirs(p, exist_ok=True)\n"
            f"open(os.path.join(p, 'TEST-{suite}.xml'), 'w').write({xml!r})\nprint('[info] Passed: Total 2')\n")
        try:
            status, raw, reason = self.run_it()
        finally:
            restore()
        self.assertEqual(status, "SUCCEEDED", reason)
        rec, files = c.load_run(raw)
        self.assertEqual(kit.read(files[f"test-reports/TEST-{suite}.xml"]["abs"]), xml)
        self.assertEqual([s["name"] for s in rec["steps"]], ["sbt-testOnly"])
        self.assertEqual(rec["steps"][0]["exitCode"], 0)
        self.assertEqual(rec["notes"], [])
        self.assertEqual(rec["tools"]["java"], STUB_JAVA)  # the stubbed probe, not `java -version`

    def setup_repro_build(self):
        self.repo = kit.init_repo(os.path.join(kit.tmpdir(), "repo"))
        kit.write(os.path.join(self.repo, "build.txt"), b"source at the built commit\n")
        built = kit.commit_all(self.repo, "code to build")
        self.mpath = os.path.join(self.repo, "experiments", EXP, "manifest.json")
        kit.write(self.mpath, c.canonical_json(manifest(kind="offline-repro-build",
                                                        params={"commit": built, "sbtCommand": ["check"]})))
        self.sha = kit.commit_all(self.repo, "manifest")
        self.work = kit.tmpdir()
        self.record()
        return built

    def test_repro_build_with_stub_build(self):
        """kind offline-repro-build on a synthetic repository: clone, detached checkout of the manifest commit (not
        HEAD), clean-status and HEAD checks, then the build command (a stub printing sbt's totals) inside the clone."""
        built = self.setup_repro_build()
        stub = ("import os, subprocess\n"
                "assert os.path.isfile('build.txt') and not os.path.isdir('experiments'), 'not the built commit'\n"
                "print(subprocess.run(['git', 'rev-parse', 'HEAD'], capture_output=True, text=True).stdout.strip())\n"
                "print('[info] Passed: Total 3, Failed 0, Errors 0, Passed 3')\n"
                "print('[info] Passed: Total 5, Failed 0, Errors 0, Passed 4, Ignored 1')\n"
                "print('[info] markTestRun: all check steps passed')\n")
        restore = self.with_stub_sbt(stub)
        before = kit.git(self.repo, "rev-parse", "HEAD")
        try:
            status, raw, reason = self.run_it()
        finally:
            restore()
        self.assertEqual(status, "SUCCEEDED", reason)
        rec, files = c.load_run(raw)
        summary = json.loads(kit.read(files["build-summary.json"]["abs"]))
        self.assertEqual((summary["commit"], summary["exitCode"], summary["markTestRunSeen"]), (built, 0, True))
        self.assertEqual(summary["passedTotals"], [[3, 0, 0, 3, 0], [5, 0, 0, 4, 1]])
        self.assertEqual([s["name"] for s in rec["steps"]], ["clone", "checkout", "status", "rev-parse", "sbt-check"])
        self.assertIn(built, kit.read(os.path.join(raw, "steps", "05-sbt-check.log")))
        self.assertEqual(rec["steps"][4]["cwd"], "<work>/repo")
        clone = os.path.join(self.work, "p16-demo-r1", "repo")
        self.assertEqual(kit.git(clone, "rev-parse", "HEAD"), built)
        self.assertEqual(kit.git(self.repo, "rev-parse", "HEAD"), before)  # the source repository is only read
        self.assertEqual(rec["tools"]["sbtScript"], "stub (sbt not started)")

    def test_repro_build_failure_is_kept(self):
        self.setup_repro_build()
        restore = self.with_stub_sbt("import sys\nprint('[error] Failed: Total 3, Failed 1, Errors 0, Passed 2')\n"
                                     "sys.exit(1)\n")
        try:
            status, raw, reason = self.run_it()
        finally:
            restore()
        self.assertEqual(status, "FAILED")
        self.assertIn("sbt check in the clean clone exited 1", reason)
        rec, files = c.load_run(raw)
        summary = json.loads(kit.read(files["build-summary.json"]["abs"]))
        self.assertEqual((summary["exitCode"], summary["failedTotals"], summary["markTestRunSeen"]),
                         (1, [[3, 1, 0, 2, 0]], False))

    def test_er_gold_orchestration(self):
        params = {"hadoopConfig": "h.yaml", "erConfig": "e.yaml", "queue": "q.jsonl", "labelsDir": "labels",
                  "samples": "samples", "localRawZone": "zone", "dblpSnapshot": "2026-10-03", "adjudicator": "none",
                  "decidedAt": "2026-11-22T00:00:00Z", "hadoopHeap": "2g", "erHeap": "1g", "determinismRuns": 2}
        self.build(m=manifest(kind="offline-er-gold", params=params))
        self.record()
        work = self.work

        def fake(ctx, name, argv, cwd=None, env=None, log=True):
            ctx.steps.append({"name": name, "argv": argv})
            if name == "classpath":
                return 0, "[info] x\n/a.jar:/b.jar\n/c.jar:/d.jar\n"
            run = name.rsplit("-", 1)[1]
            if name.startswith("hadoop"):
                hdir = os.path.join(work, "h" + run, "run=run-" + ("a" * 63) + run)
                kit.write(os.path.join(hdir, "graph-export-manifest.json"), b"{}")
                kit.write(os.path.join(hdir, "reports", "pipeline-report.json"), b"{}")
                return 0, f"runId=x\nrunDir={hdir}\n"
            if name.startswith("resolve"):
                out = argv[argv.index("--out") + 1]
                d = os.path.join(out, "run=run-" + ("b" * 63) + run)
                kit.write(os.path.join(d, "pair-decisions", "part-00000.jsonl"),
                          f'{{"candidateId":"c1","runId":"run-{"b" * 63}{run}"}}\n'.encode())
                kit.write(os.path.join(d, "run-manifest.json"), b"{}")
                kit.write(os.path.join(d, "reports", "er-run-report.json"), b"{}")
                return 0, ""
            out = argv[argv.index("--out") + 1]
            kit.write(out, f'{{"runId":"run-{"b" * 63}{run}"}}'.encode())
            return 0, ""
        orig = orun.Ctx.run_cmd
        orun.Ctx.run_cmd = fake
        try:
            status, raw, reason = self.run_it()
        finally:
            orun.Ctx.run_cmd = orig
        self.assertEqual(status, "SUCCEEDED", reason)
        rec, files = c.load_run(raw)
        det = json.loads(kit.read(files["determinism.json"]["abs"]))
        self.assertTrue(det["pairDecisionsIdentical"] and det["evaluationReportIdentical"])
        self.assertIn("er/pair-decisions.jsonl", files)
        self.assertEqual(rec["tools"]["java"], STUB_JAVA)


class NoSbtOrJava(unittest.TestCase):
    """Repair 04 (finding C): the isolation of this file is enforced, not only stated."""

    def test_launchers_refused_before_start(self):
        for argv in (["sbt", "--script-version"], ["/usr/bin/java", "-version"], "java -version"):
            with self.subTest(argv=argv):
                with self.assertRaises(AssertionError):
                    orun.subprocess.run(argv, capture_output=True)
        self.assertEqual(orun.subprocess.run(["git", "--version"], capture_output=True).returncode, 0)
        self.assertIs(orun.subprocess.TimeoutExpired, REAL_SUBPROCESS.TimeoutExpired)

    def test_version_probe_is_stubbed(self):
        self.assertIs(orun.tool_versions, stub_tool_versions)
        # The real probe would start java for an sbt kind; under the proxy it is stopped before the start.
        with self.assertRaises(AssertionError):
            REAL_TOOL_VERSIONS("offline-test-capture")
        self.assertNotIn("java", REAL_TOOL_VERSIONS("offline-answer-audit"))  # no JVM probe for the other kinds


GENERATOR = r'''
import argparse, hashlib, json, os, sys
ap = argparse.ArgumentParser(); ap.add_argument("raw"); ap.add_argument("--out")
ap.add_argument("--usd-per-instance-hour", type=float, default=0.24)
a = ap.parse_args()
raw = os.path.realpath(a.raw)
repo = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(raw))))
os.makedirs(a.out, exist_ok=True)
data = open(os.path.join(raw, "v.txt")).read()
open(os.path.join(a.out, "summary.txt"), "w").write(data.upper())
me = os.path.realpath(__file__)
man = {"generator": {"path": os.path.relpath(me, repo), "sha256": hashlib.sha256(open(me, "rb").read()).hexdigest(),
       "usdPerInstanceHour": a.usd_per_instance_hour}, "source": {"rawDirectory": os.path.relpath(raw, repo)}}
open(os.path.join(a.out, "derived-manifest.json"), "w").write(json.dumps(man, indent=2, sort_keys=True))
'''


class Regen(Base):
    def setup_generator(self, tamper=False):
        import subprocess
        repo = kit.init_repo(os.path.join(kit.tmpdir(), "repo"))
        kit.write(os.path.join(repo, "experiments", "tools", "derive.py"), GENERATOR)
        kit.write(os.path.join(repo, "experiments", "a", "raw", "a-r1", "v.txt"), b"abc")
        gen_commit = kit.commit_all(repo, "generator")
        out = os.path.join(repo, "experiments", "a", "derived", "a-r1")
        subprocess.run([sys.executable, "-I", os.path.join(repo, "experiments", "tools", "derive.py"),
                        os.path.join(repo, "experiments", "a", "raw", "a-r1"), "--out", out], check=True)
        if tamper:
            kit.write(os.path.join(out, "summary.txt"), b"tampered")
        params = {"targets": [{"derivedDir": "experiments/a/derived/a-r1", "generatorCommit": gen_commit,
                               "generatorPath": "experiments/tools/derive.py"}]}
        kit.write(os.path.join(repo, "experiments", EXP, "manifest.json"),
                  c.canonical_json(manifest(kind="offline-repro-regen", params=params)))
        self.repo, self.mpath, self.work = repo, os.path.join(repo, "experiments", EXP, "manifest.json"), kit.tmpdir()
        self.sha = kit.commit_all(repo, "derived and manifest")
        self.record()

    def test_identical_then_different(self):
        self.setup_generator()
        status, raw, reason = self.run_it()
        self.assertEqual(status, "SUCCEEDED", reason)
        rec, files = c.load_run(raw)
        res = kit.read_jsonl(files["regen-results.jsonl"]["abs"])
        self.assertEqual(res[0]["status"], "IDENTICAL")
        man = next(f for f in res[0]["files"] if f["file"] == "derived-manifest.json")
        self.assertIn("normalised", man["comparison"])
        self.setup_generator(tamper=True)
        status, raw, _ = self.run_it()
        rec, files = c.load_run(raw)
        res = kit.read_jsonl(files["regen-results.jsonl"]["abs"])
        self.assertEqual(res[0]["status"], "DIFFERENT")
        self.assertFalse(next(f for f in res[0]["files"] if f["file"] == "summary.txt")["equal"])


class CommittedManifests(unittest.TestCase):
    """The Phase 16 manifests in this repository pass schema validation (only the manifest files are read)."""

    def test_all_valid(self):
        exps = os.path.join(kit.REAL_REPO, "experiments")
        names = sorted(d for d in os.listdir(exps) if d.startswith("p16-")
                       and os.path.isfile(os.path.join(exps, d, "manifest.json")))
        self.assertGreaterEqual(len(names), 10)
        for d in names:
            with self.subTest(manifest=d):
                _repo, exp_id, _rel, m = orun.load_manifest(os.path.join(exps, d, "manifest.json"))
                self.assertEqual(exp_id, d)
                self.assertEqual((m["costBoundUsd"], m["environment"], m["region"]), (0, "local", None))


if __name__ == "__main__":
    unittest.main()
