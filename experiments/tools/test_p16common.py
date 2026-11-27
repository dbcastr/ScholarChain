#!/usr/bin/env python3
"""Self-test of experiments/tools/p16common.py on synthetic data in a temporary directory. Owner: experiment-engineer.

    python3 -I experiments/tools/test_p16common.py

Checks the PLAN.md section 1 interval rules against closed forms and hand-computed values (Clopper-Pearson lower bound
0.025^(1/n) and Wilson lower bound n/(n+z^2) when k = n; the order-statistic coverage 238/256 of [X(2), X(7)] at n = 8),
the bootstrap refusals (n < 10, all equal), seeded determinism, the raw-tree output guard, input pinning through a
SHA256SUMS file, and run-record verification (a changed or missing raw file is refused).
"""

import os
import sys
import unittest

sys.dont_write_bytecode = True  # no __pycache__ in the repository: the collector refuses an untracked file
HERE = os.path.dirname(os.path.realpath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import p16common as c  # noqa: E402
import p16testkit as kit  # noqa: E402


class Intervals(unittest.TestCase):
    def test_clopper_pearson_all_successes(self):
        for n, lo in ((5, 0.478), (31, 0.888), (189, 0.981)):
            got = c.clopper_pearson(n, n)
            self.assertAlmostEqual(got[0], 0.025 ** (1 / n), places=9)
            self.assertAlmostEqual(round(got[0], 3), lo, places=3)
            self.assertEqual(got[1], 1.0)

    def test_clopper_pearson_known_value(self):
        lo, hi = c.clopper_pearson(5, 7)  # tabulated exact interval for 5 of 7: 0.2904 to 0.9633
        self.assertAlmostEqual(lo, 0.2904, places=3)
        self.assertAlmostEqual(hi, 0.9633, places=3)
        self.assertEqual(c.clopper_pearson(0, 4)[0], 0.0)

    def test_wilson(self):
        for n, lo in ((5, 0.566), (31, 0.890)):
            got = c.wilson(n, n)
            self.assertAlmostEqual(got[0], n / (n + c.Z95 ** 2), places=9)
            self.assertAlmostEqual(round(got[0], 3), lo, places=3)
        lo, hi = c.wilson(8, 20)
        self.assertAlmostEqual(lo, 0.2188, places=3)
        self.assertAlmostEqual(hi, 0.6134, places=3)

    def test_proportion_cells_descriptive(self):
        p = c.proportion_cells(3, 5)
        self.assertTrue(p["descriptive"])
        self.assertIsNone(p["wilsonLow"])
        self.assertIsNotNone(p["cpLow"])
        self.assertFalse(c.proportion_cells(8, 20)["descriptive"])
        self.assertIsNone(c.proportion_cells(0, 0)["value"])

    def test_order_statistics(self):
        self.assertAlmostEqual(c.order_stat_coverage(8, 0.5, 2, 7), 238 / 256, places=12)
        r, s, cov = c.order_stat_interval(120, 0.5)
        self.assertGreaterEqual(cov, 0.95)
        self.assertLess(r, 61)
        self.assertGreater(s, 60)
        self.assertIsNone(c.order_stat_interval(8, 0.99))

    def test_percentile_nearest_rank(self):
        vs = [15, 20, 35, 40, 50]
        self.assertEqual(c.percentile_nearest_rank(vs, 50), 35)
        self.assertEqual(c.percentile_nearest_rank(vs, 95), 50)
        self.assertEqual(c.percentile_nearest_rank(list(range(1, 9)), 95), 8)
        self.assertIsNone(c.percentile_nearest_rank([], 50))

    def test_bootstrap_rules(self):
        self.assertIsNone(c.bootstrap_mean([1.0] * 8 + [0.0]))
        self.assertIsNone(c.bootstrap_mean([0.5] * 12))
        vals = [0, 1] * 10
        a, b = c.bootstrap_mean(vals), c.bootstrap_mean(vals)
        self.assertEqual(a, b)
        self.assertLess(a[0], 0.5)
        self.assertGreater(a[1], 0.5)

    def test_block_bootstrap(self):
        vals = list(range(40))
        a = c.moving_block_bootstrap(vals, lambda x: c.percentile_nearest_rank(x, 50), 5, 7)
        self.assertEqual(a, c.moving_block_bootstrap(vals, lambda x: c.percentile_nearest_rank(x, 50), 5, 7))
        self.assertTrue(0 <= a[0] <= a[1] <= 39)
        self.assertIsNone(c.moving_block_bootstrap([1, 2], lambda x: x[0], 5))


class Files(unittest.TestCase):
    def setUp(self):
        self.repo = kit.tmpdir()

    def test_out_dir_guard(self):
        raw = os.path.join(self.repo, "experiments", "x", "raw", "r1")
        os.makedirs(raw)
        for bad in (raw, os.path.join(raw, "sub"), os.path.join(self.repo, "experiments", "x", "raw"),
                    os.path.join(self.repo, "experiments", "y", "..", "x", "raw", "r1")):
            with self.assertRaises(c.P16Error):
                c.check_out_dir(bad)
        link = os.path.join(self.repo, "link")
        os.symlink(raw, link)
        with self.assertRaises(c.P16Error):
            c.check_out_dir(link)
        c.check_out_dir(os.path.join(self.repo, "experiments", "p16-evaluation", "derived", "r1"))

    def test_out_dir_guard_repo_paths(self):
        """Repair 03 (review-report-03 finding 6): docs/**, any ratings/ component, a .git directory and every
        repository path outside experiments/p16-evaluation/derived/ are refused, also when the directories do not exist
        yet; the default output and paths outside every repository are allowed."""
        repo = kit.init_repo(os.path.join(self.repo, "git-repo"))
        kit.write(os.path.join(repo, "experiments", "e0-fused-retrieval", "derived", "e0-r1", "summary.md"), "committed")
        bad = [os.path.join(repo, "docs", "agent-runs", "phase-16", "x"),
               os.path.join(repo, "docs"),
               os.path.join(repo, "experiments", "p16-answer-rating", "ratings"),
               os.path.join(repo, "experiments", "p16-answer-rating", "ratings", "new"),
               os.path.join(repo, "experiments", "e0-fused-retrieval", "derived", "e0-r1"),
               os.path.join(repo, "experiments", "e0-fused-retrieval", "derived", "new-run"),
               os.path.join(repo, "modules", "core", "out"),
               os.path.join(repo, "new1", "new2"),
               os.path.join(repo, ".git", "x"),
               repo,
               os.path.join(self.repo, "outside", "ratings")]
        for b in bad:
            with self.subTest(path=b):
                with self.assertRaises(c.P16Error):
                    c.check_out_dir(b)
        link = os.path.join(self.repo, "docs-link")
        os.symlink(os.path.join(repo, "docs"), link)
        with self.assertRaises(c.P16Error):
            c.check_out_dir(os.path.join(link, "agent-runs"))
        c.check_out_dir(os.path.join(repo, "experiments", "p16-evaluation", "derived", "r1", "deeper"))
        c.check_out_dir(os.path.join(self.repo, "outside", "scratch"))
        with self.assertRaises(c.P16Error):
            c.check_out_dir(os.path.join(repo, "experiments", "p16-evaluation", "derived", "r1"), allowed=())
        c.check_out_dir(os.path.join(repo, "experiments", "p16-answer-rating"), allowed=("experiments/p16-answer-rating",))
        self.assertEqual(c.enclosing_repos(os.path.join(repo, "new1", "new2")), [os.path.realpath(repo)])
        self.assertIn(c.KNOWN_REPO, c.enclosing_repos(os.path.join(c.KNOWN_REPO, "not", "there")))

    def test_input_root_record(self):
        env = {"HOME": os.path.join(self.repo, "home"), "SCHOLARCHAIN_DATASET_CACHE": "/data/cache"}
        info = c.input_root_info("export", self.repo, env)
        self.assertEqual((info["how"], info["variable"]), ("default", "SCHOLARCHAIN_P16_EXPORT_DIR"))
        self.assertEqual(c.shown_root(info["path"], env), "~/scholarchain-scratch/e0-fused-retrieval/inputs")
        self.assertEqual(c.input_root_info("dataset-cache", self.repo, env)["how"], "environment")
        self.assertEqual(c.shown_root("/data/cache", env), os.path.realpath("/data/cache"))

    def test_tmpdir_cleanup(self):
        d = kit.tmpdir()
        kit.write(os.path.join(d, "a", "b.txt"), "x")
        removed = kit.cleanup()
        self.assertIn(d, removed)
        self.assertFalse(os.path.exists(d))
        self.assertFalse(os.path.exists(self.repo))  # setUp's directory was registered too
        self.repo = kit.tmpdir()  # later tests in this class get a fresh one

    def test_verify_inputs_listed(self):
        kit.write(os.path.join(self.repo, "d", "big.bin"), b"payload")
        sums = f"{c.sha256_bytes(b'payload')}  big.bin\n".encode()
        kit.write(os.path.join(self.repo, "d", "SHA256SUMS"), sums)
        inputs = [{"id": "sums", "root": "repo", "path": "d/SHA256SUMS", "sha256": c.sha256_bytes(sums)},
                  {"id": "big", "root": "repo", "path": "d/big.bin", "listedIn": "sums", "listedAs": "big.bin"}]
        got = c.verify_inputs(inputs, self.repo)
        self.assertEqual(got[1]["verifiedBy"], "listed in sums")
        kit.write(os.path.join(self.repo, "d", "big.bin"), b"changed")
        with self.assertRaises(c.P16Error):
            c.verify_inputs(inputs, self.repo)
        with self.assertRaises(c.P16Error):
            c.verify_inputs([{"id": "x", "root": "repo", "path": "../x", "sha256": "0" * 64}], self.repo)
        with self.assertRaises(c.P16Error):
            c.input_root("dataset-cache", self.repo, env={})
        self.assertEqual(c.input_root("dataset-cache", self.repo, env={"SCHOLARCHAIN_DATASET_CACHE": "/c"}), "/c")

    def test_load_run_refuses_changed_raw(self):
        raw = kit.make_run(self.repo, "p16-x", "p16-x-r1", "offline-answer-audit", {"a.json": b"{}"})
        rec, files = c.load_run(raw)
        self.assertIn("a.json", files)
        kit.write(os.path.join(raw, "a.json"), b"{ }")
        with self.assertRaises(c.P16Error):
            c.load_run(raw)
        os.remove(os.path.join(raw, "a.json"))
        with self.assertRaises(c.P16Error):
            c.load_run(raw)

    def test_outputs_deterministic(self):
        o = c.Outputs()
        o.csv("t.csv", ["a", "b"], [[None, 0.5], [True, 3.0]])
        self.assertEqual(o.files["t.csv"], b"a,b\n,0.5\ntrue,3\n")
        with self.assertRaises(AssertionError):
            o.csv("u.csv", ["a"], [[1, 2]])


if __name__ == "__main__":
    unittest.main()
