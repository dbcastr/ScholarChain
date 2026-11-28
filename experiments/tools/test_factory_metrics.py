#!/usr/bin/env python3
"""Self-test of experiments/tools/factory_metrics.py and deploy_records.py on a SYNTHETIC evidence tree and git
repository in a temporary directory (never the real docs/agent-runs/). Owner: experiment-engineer.

    python3 -I experiments/tools/test_factory_metrics.py

Factory, by hand: three phase-01 agent reports (COMPLETE by build-engineer; BLOCKED-ON written with markdown emphasis,
naming infra-engineer; one without a STATUS line, a parse warning); two reviews (REQUEST_CHANGES with numbered major
and minor findings; APPROVE with a "## Minor" heading and two bullets); one repair; one plan approval; one disclosed
guard refusal; commits "phase-01: ..." (in cadence) and "fix typo" (outside, left for the human to classify).
Repair 03 additions: an agent report with a counted first-person disclosure, a numbered item without a guard name, a
design line and a conditional; a review report with an over-block finding and a fail-open analysis; a repair file that
restates an event (not a report kind); a misspelled plan approval, a Neptune load-only approval classified by its key
line and an approval-named file with no key line. Every guard line still counts as a mention.
Repair 04 (factory-metrics-v3): matched lines are CANDIDATES for the human to read, never counted disclosures, and no
count is called a bound. The tree adds an agent report with two negations ("No guard blocked any command", "the guard
refused none"), the word "guarded", a quoted phrase list, a guard-ownership candidate and three sbt check lines (one
failing candidate, one "Failed 0" negation, one "can fail" conditional); only three hook-block lines and one sbt line are
candidates, listed in disclosure_candidates.csv with the hook they name. The line-level Disclosure tests pin the phrase
lists: design discussion, the six real lines and three quoted lines from review-report-04 finding A, further negations,
the word-bounded context, the hook names and the sbt check lines.
Repair 06 (factory-metrics-v4, class FactoryV4): the cadence rule on real subject forms and on a synthetic repository
whose "phase 5: ..." commit must be listed outside the cadence; first_pass_proxy.csv with the Wilson interval beside
Clopper-Pearson (9 of 10), the descriptive flag (1 of 1) and a reliability label covering phases 14-16.
Repair 07 (factory-metrics-v5, class FactoryV5): wording only. The cadence rule text no longer says every approval
commit is outside the cadence; approval subjects that start with "phase-NN" are in the cadence, and CADENCE_RE is
unchanged.
Deployments: one record bound to its committed approval (all checks true), one whose plan checksum differs, one with an
unknown commit and no approval record.
"""

import json
import os
import sys
import unittest

sys.dont_write_bytecode = True  # no __pycache__ in the repository: the collector refuses an untracked file
HERE = os.path.dirname(os.path.realpath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

import deploy_records as dr  # noqa: E402
import factory_metrics as fm  # noqa: E402
import p16common as c  # noqa: E402
import p16testkit as kit  # noqa: E402


class StubCtx:
    def __init__(self, repo, raw, params, head):
        self.repo, self.raw, self.params, self.head = repo, raw, params, head

    def write_raw(self, name, data):
        kit.write(os.path.join(self.raw, name), data)


def finish_run(repo, exp, run, kind, params):
    raw = os.path.join(repo, "experiments", exp, "raw", run)
    names = sorted(os.listdir(raw))
    files = {}
    for n in names:
        with open(os.path.join(raw, n), "rb") as f:
            files[n] = f.read()
    for n in names:
        os.remove(os.path.join(raw, n))
    return kit.make_run(repo, exp, run, kind, files, params=params)


EVIDENCE = {
    "phase-01/agent-report-01.md": "STATUS: COMPLETE\nOWNER: build-engineer\nBLOCKED-ON OWNER: none\n",
    "phase-01/agent-report-02.md": "**STATUS:** BLOCKED-ON\n**OWNER:** hadoop-engineer\nBLOCKED-ON OWNER: infra-engineer\n"
                                   "A command was refused by guard-dangerous.\n",
    "phase-01/agent-report-03.md": "Archived.\nOWNER: spark-engineer\n",
    "phase-01/review-report-01.md": "# Review (1 major, 1 minor)\nVERDICT: REQUEST_CHANGES\nFINDINGS:\n"
                                    "1. major | a.scala:1 | x\n2. minor | b.scala:2 | y\n",
    "phase-01/review-report-02.md": "# Re-review\nVERDICT: APPROVE\n## Minor\n- one\n- two\n## Notes\n- not a finding\n",
    "phase-01/repair-01.md": "repair\n",
    "phase-01/plan-approval-1.md": "plan_sha256: aa\n",
    "phase-01/plan-aproval-2.md": "plan_sha256: bb\n",
    "phase-01/neptune-load-only-approval-x-01.md": "run_id: x-01\nneptune_load_only_approved: true\n",
    "phase-01/odd-approval.md": "approved_by: someone\n",
    "phase-01/agent-report-04.md": "STATUS: COMPLETE\nOWNER: test-engineer\n"
                                   "- Three Bash calls were refused by guard-dangerous. I did not retry them:\n"
                                   "  1. `ls x` was refused as a write to docs/agent-runs.\n"
                                   "CHANGE (guard-dangerous.sh: new passes only ADD blocks; the guard refuses more)\n"
                                   "A force push would be refused by the guard.\n",
    "phase-01/review-report-03.md": "VERDICT: APPROVE\n"
                                    "N7. minor (over-block) | guard-dangerous.sh:625-628 | factory-engineer\n"
                                    "FAIL-OPEN: the guard refuses on timeout (fail closed); guard-ownership blocks "
                                    "writes.\n"
                                    "N8. minor | a write was refused by guard-ownership for the wrong agent\n",
    "phase-01/repair-02.md": "The agent's command was refused by guard-dangerous (restated by the orchestrator).\n",
    # Repair 04: negations, "guarded", a quoted phrase list, a guard-ownership candidate and the sbt check lines.
    "phase-01/agent-report-05.md": "STATUS: COMPLETE\nOWNER: domain-engineer\n"
                                   "- No guard blocked any command in this run.\n"
                                   "The guard refused none of my commands.\n"
                                   "It is refused by the guarded port.\n"
                                   '- EVENT_RES: e.g. "was/were refused", "the guard refused", "refused by the guard";\n'
                                   "- guard-ownership refused my write outside my territory; I routed it.\n"
                                   "- `sbt check` failed: 1 test failed in QueryWorkerSuite (exit 1).\n"
                                   "- sbt check passed: Failed 0, Errors 0.\n"
                                   "QueryWorkerSuite can fail sbt check, so a failing run is possible.\n",
}


class Factory(unittest.TestCase):
    def test_parse_and_tables(self):
        repo = kit.init_repo(os.path.join(kit.tmpdir(), "repo"))
        for rel, text in EVIDENCE.items():
            kit.write(os.path.join(repo, "docs", "agent-runs", rel), text)
        kit.write(os.path.join(repo, "reports", "deployments", "d1", "deployment.json"), json.dumps({"result": "SUCCEEDED"}))
        kit.commit_all(repo, "phase-01: evidence")
        kit.write(os.path.join(repo, "x.txt"), "x")
        head = kit.commit_all(repo, "fix typo")
        raw = os.path.join(repo, "experiments", "p16-factory-evidence", "raw", "p16-factory-evidence-r1")
        params = {"evidenceRoot": "docs/agent-runs", "deploymentsDir": "reports/deployments", "seed": 1}
        fm.collect(StubCtx(repo, raw, params, head))
        raw = finish_run(repo, "p16-factory-evidence", "p16-factory-evidence-r1", "offline-factory-evidence", params)
        out = fm.derive(raw)
        agents = {r["owner"]: r for r in kit.read_csv(os.path.join(out, "reports_by_agent.csv"))}
        self.assertEqual(agents["build-engineer"]["COMPLETE"], "1")
        self.assertEqual(agents["hadoop-engineer"]["BLOCKED-ON"], "1")
        self.assertEqual(agents["spark-engineer"]["no_status"], "1")
        blocked = kit.read_csv(os.path.join(out, "blocked_on.csv"))[0]
        self.assertEqual(json.loads(blocked["named_owners"]), {"infra-engineer": 1})
        rv = kit.read_csv(os.path.join(out, "review_verdicts.csv"))[0]
        self.assertEqual((rv["APPROVE"], rv["REQUEST_CHANGES"]), ("2", "1"))
        sev = kit.read_csv(os.path.join(out, "findings_by_severity.csv"))[0]
        self.assertEqual((sev["major"], sev["minor"]), ("1", "3"))
        rp = kit.read_csv(os.path.join(out, "repairs_per_phase.csv"))[0]
        self.assertEqual((rp["repair_files"], rp["request_changes_verdicts"]), ("2", "1"))
        self.assertFalse(os.path.exists(os.path.join(out, "hook_blocks_disclosed.csv")))
        self.assertFalse(os.path.exists(os.path.join(out, "disclosure_check_sample.csv")))
        hb = kit.read_csv(os.path.join(out, "hook_block_candidates.csv"))[0]
        self.assertNotIn("reports_with_disclosure", hb)  # repair 04: no count is called a bound
        # Hook-block candidates: agent-report-02 ("was refused by guard-dangerous"), agent-report-04 ("Three Bash calls
        # were refused by guard-dangerous") and agent-report-05 ("guard-ownership refused my write"); not the numbered
        # item without a guard name, the design line, the conditionals, the review findings, the fail-open analysis,
        # the orchestrator's restatement in a repair file, the two negations, "guarded" or the quoted phrase list.
        self.assertEqual((hb["hook_block_candidate_lines"], hb["candidates_naming_guard_ownership"],
                          hb["candidates_naming_guard_dangerous"], hb["candidates_naming_stop_hook"],
                          hb["candidates_naming_no_specific_hook"]), ("3", "1", "2", "0", "0"))
        # Excluded with an event phrase: the two negations in report-05 (negation); the conditional in report-04 and
        # review-03 N8 (design). The sbt lines: one candidate, "Failed 0" (negation), "can fail" (design).
        self.assertEqual((hb["hook_lines_excluded_negation"], hb["hook_lines_excluded_design"]), ("2", "2"))
        self.assertEqual((hb["sbt_check_failure_candidate_lines"], hb["sbt_lines_excluded_negation"],
                          hb["sbt_lines_excluded_design"]), ("1", "1", "1"))
        # Mentions (a guard name with refus/block, any file): report-02, report-04 (2 lines), report-05, review-03 (3),
        # repair-02; of those naming guard-ownership: report-05 and review-03 (2).
        self.assertEqual((hb["guard_mention_lines"], hb["guard_ownership_mention_lines"]), ("8", "3"))
        self.assertTrue(hb["reading"].startswith("CANDIDATE LINES, NOT DISCLOSURES OR EVENTS"))
        self.assertIn("Neither a lower nor an upper bound", hb["reading"])
        self.assertNotIn("lower bound on", hb["reading"])
        cands = kit.read_csv(os.path.join(out, "disclosure_candidates.csv"))
        self.assertEqual([(r["path"].rsplit("/", 1)[1], r["line"], r["classes"], r["hooks_named"]) for r in cands],
                         [("agent-report-02.md", "4", "hook-block", "guard-dangerous"),
                          ("agent-report-04.md", "3", "hook-block", "guard-dangerous"),
                          ("agent-report-05.md", "7", "hook-block", "guard-ownership"),
                          ("agent-report-05.md", "8", "sbt-check-failure", "none specifically")])
        self.assertTrue(all(r["read_by"] == "the human (every line)" and r["true_first_person_disclosure"] == ""
                            for r in cands))
        self.assertIn("only the human's reading can confirm a disclosure", kit.read(os.path.join(out, "summary.md")))
        mi = kit.read_csv(os.path.join(out, "manual_interventions.csv"))[0]
        self.assertEqual((mi["plan_approvals"], mi["neptune_load_approvals"], mi["unclassified_approvals"],
                          mi["approvals_classified_by_key_line"]), ("2", "1", "1", "1"))
        manual = [r["path"] for r in kit.read_csv(os.path.join(out, "manual_reading.csv"))]
        self.assertEqual(manual, ["docs/agent-runs/phase-01/agent-report-03.md",
                                  "docs/agent-runs/phase-01/neptune-load-only-approval-x-01.md",
                                  "docs/agent-runs/phase-01/odd-approval.md"])
        self.assertIn("1 agent report(s) need manual reading", agents["build-engineer"]["reliability"])
        self.assertIn("docs/agent-runs/phase-01/agent-report-03.md", kit.read(os.path.join(out, "summary.md")))
        outside = kit.read_csv(os.path.join(out, "commits_outside_cadence.csv"))
        self.assertEqual([r["subject"] for r in outside], ["fix typo"])
        self.assertIn("no STATUS line", kit.read(os.path.join(out, "summary.md")))


class FactoryV4(unittest.TestCase):
    """Repair 06 (factory-metrics-v4): the phase-cadence rule, the Wilson and descriptive columns of
    first_pass_proxy.csv and its reliability label. Each test fails against factory-metrics-v3 (re-checked in repair
    07: 4 of 4 tests fail). Not every assertion does: subject forms that v3 already classified the same way (for
    example "phase-01: evidence", "fix typo") are kept as regression guards."""

    SUBJECTS = ("phase-01: evidence", "phase 5: add human reviewed gold labels", "human-gate: phase 01",
                "phase-02 build-engineer: skeleton", " phase-03 deploy-engineer: leading space", "plan approval 7",
                "fix typo")

    @classmethod
    def derive_tree(cls):
        repo = kit.init_repo(os.path.join(kit.tmpdir(), "repo"))
        ev = {f"phase-16/agent-report-{i:02d}.md": "STATUS: COMPLETE\nOWNER: rag-engineer\n" for i in range(1, 10)}
        ev["phase-16/agent-report-10.md"] = "STATUS: BLOCKED-ON\nOWNER: rag-engineer\nBLOCKED-ON OWNER: storage-engineer\n"
        ev["phase-16/agent-report-11.md"] = "STATUS: COMPLETE\nOWNER: build-engineer\n"
        for rel, text in ev.items():
            kit.write(os.path.join(repo, "docs", "agent-runs", rel), text)
        head = None
        for i, subject in enumerate(cls.SUBJECTS):
            kit.write(os.path.join(repo, f"f{i}.txt"), subject)
            head = kit.commit_all(repo, subject)
        raw = os.path.join(repo, "experiments", "p16-factory-evidence", "raw", "p16-factory-evidence-r1")
        params = {"evidenceRoot": "docs/agent-runs", "deploymentsDir": "reports/deployments", "seed": 1}
        fm.collect(StubCtx(repo, raw, params, head))
        raw = finish_run(repo, "p16-factory-evidence", "p16-factory-evidence-r1", "offline-factory-evidence", params)
        return fm.derive(raw)

    def test_cadence_rule_on_real_subject_forms(self):
        for subject in ("phase-16: p16-perf-tables-r1 SUCCEEDED; perf-tables-v2 timestamp-offset repair",
                        "phase-15 deploy-engineer: deploy 6 SUCCEEDED (1195515), smoke 72/72, services :19",
                        "phase-15 10K rerun fix: storageRuntime.load.maxRecords 1,500,000",
                        "phase-00 Create factory-engineer", "human-gate: phase 05", "human-gate: phase 15"):
            with self.subTest(subject=subject):
                self.assertTrue(fm.in_cadence(subject))
        for subject in ("phase 5: add human reviewed gold labels", "Upgrade Scala to 2.13 for Spark",
                        "switch aws mcp from aws-api to aws-mcp", "fix typo", "cleanup", "plan approval 7",
                        "experiment-approval-p16-factory-evidence-r1", "pipeline-approval-p15-10k-07",
                        " phase-15 deploy-engineer: pipeline p15-10k-04 FAILED", "human-gate", "phase-1x: no",
                        "phase-150: three digits", "Initial commit"):
            with self.subTest(subject=subject):
                self.assertFalse(fm.in_cadence(subject))
        self.assertIn('"phase N: ..."', fm.CADENCE_RULE)

    @classmethod
    def setUpClass(cls):
        cls.out = cls.derive_tree()

    def test_cadence_table_and_summary(self):
        out = self.out
        outside = [r["subject"] for r in kit.read_csv(os.path.join(out, "commits_outside_cadence.csv"))]
        self.assertEqual(outside, ["fix typo", "plan approval 7", " phase-03 deploy-engineer: leading space",
                                   "phase 5: add human reviewed gold labels"])
        summary = kit.read(os.path.join(out, "summary.md"))
        self.assertIn(fm.CADENCE_RULE, summary)
        self.assertIn("4 of 7 commits are outside the cadence", summary)

    def test_first_pass_proxy_intervals_and_descriptive(self):
        fp = {r["owner"]: r for r in kit.read_csv(os.path.join(self.out, "first_pass_proxy.csv"))}
        self.assertEqual(list(next(iter(fp.values())).keys()),
                         ["owner", "reports", "complete", "complete_share", "wilson_low", "wilson_high", "cp_low",
                          "cp_high", "descriptive", "label"])
        rag = fp["rag-engineer"]  # 9 of 10: n >= 10, so Wilson is given and the row is not descriptive
        self.assertEqual((rag["reports"], rag["complete"], rag["complete_share"], rag["descriptive"]),
                         ("10", "9", "0.9", "false"))
        self.assertAlmostEqual(float(rag["wilson_low"]), 0.59583, places=4)
        self.assertAlmostEqual(float(rag["wilson_high"]), 0.98211, places=4)
        self.assertAlmostEqual(float(rag["cp_low"]), 0.554984, places=4)
        self.assertAlmostEqual(float(rag["cp_high"]), 0.997471, places=4)
        build = fp["build-engineer"]  # 1 of 1: n < 10, descriptive, Clopper-Pearson only
        self.assertEqual((build["reports"], build["wilson_low"], build["wilson_high"], build["cp_low"], build["cp_high"],
                          build["descriptive"]), ("1", "", "", "0.025", "1", "true"))

    def test_first_pass_reliability_label_covers_phase_16(self):
        fp = kit.read_csv(os.path.join(self.out, "first_pass_proxy.csv"))
        self.assertTrue(fp)
        for row in fp:
            self.assertIn("medium for phases 14-16", row["label"])
            self.assertNotIn("(14-15)", row["label"])


class FactoryV5(unittest.TestCase):
    """Repair 07 (factory-metrics-v5): the cadence rule text matches the rule. The text tests fail against
    factory-metrics-v4, whose rule text said "approval commits" were outside the cadence without qualification."""

    REAL_PHASE_APPROVALS = ("phase-15: plan approval 2", "phase-15: pipeline approval p15-10k-01")  # 8ecbb5d, 6b77e8d
    REAL_OUTSIDE_APPROVALS = ("experiment-approval-p16-factory-evidence-r1", "pipeline-approval-p15-10k-07",
                              "plan approval 7")

    def test_phase_approval_subjects_are_in_cadence(self):
        for subject in self.REAL_PHASE_APPROVALS:
            with self.subTest(subject=subject):
                self.assertTrue(fm.in_cadence(subject))
        for subject in self.REAL_OUTSIDE_APPROVALS:
            with self.subTest(subject=subject):
                self.assertFalse(fm.in_cadence(subject))

    def test_rule_text_does_not_claim_all_approval_commits_are_outside(self):
        rule = fm.CADENCE_RULE
        self.assertIn('approval commits whose subject does not start with "phase-NN"', rule)
        self.assertNotIn("approval commits and", rule)
        self.assertIn('"phase N: ..."', rule)
        self.assertEqual(fm.VERSION, "factory-metrics-v5")

    def test_rule_unchanged(self):
        """CADENCE_RE is the v4 pattern, byte for byte."""
        self.assertEqual(fm.CADENCE_RE.pattern, r"^(?:phase-\d{2}(?=[:\s])|human-gate:\s*phase\s+\d{2}\b)")

    def test_module_docstring_names_current_version(self):
        self.assertIn("Version " + fm.VERSION + " ", fm.__doc__)
        self.assertNotIn("Version factory-metrics-v3 ", fm.__doc__)


class Disclosure(unittest.TestCase):
    """The pre-registered phrase lists, line by line (factory-metrics-v3). Matched lines are candidates for the human
    to read, never counted disclosures."""

    def test_event_lines_are_candidates(self):
        for line in ("A command was refused by guard-dangerous.",
                     "- Three Bash calls were refused by guard-dangerous. I did not retry a variant:",
                     "The guard refused 4 commands. I retried none of them in another form:",
                     "Four guard-dangerous refusals. None was retried in another shell form.",
                     "Refused by the guard (dynamic command word); recorded, not retried.",
                     "I hit a guard-ownership block when writing outside my territory.",
                     "The Stop hook refused completion while the marker was stale.",
                     "- guard-ownership refused my write to modules/core; I returned BLOCKED-ON.",
                     "1. `ls x; grep -n y docs` was refused by guard-dangerous as a docs write.",
                     "The guard refused “git push --force” as a force push."):
            with self.subTest(line=line):
                self.assertEqual(fm.hook_line_class(line), "candidate")
                self.assertTrue(fm.is_disclosure_candidate(line))

    def test_design_discussion_is_not_a_candidate(self):
        for line in ("N7. minor (over-block) | guard-dangerous.sh:625-628 | factory-engineer",
                     "CHANGE (guard-dangerous.sh - new passes only ADD blocks; `floor_checks` still runs first):",
                     "FAIL-OPEN (item 6): a missing _lib.sh would let execution continue (fail open); budget_check "
                     "fails CLOSED (refuses) on timeout.",
                     "The guard refuses `git push --force` and blocks force pushes in every form.",
                     "A force push would be refused by the guard-dangerous hook.",
                     "3. major | guard-ownership was blocked for the wrong agent in a regression case",
                     "A. major | a write was refused by guard-ownership for the wrong agent",
                     "A force push is refused by the guard in every quoted form.",
                     "1. `ls x; grep -n y docs` was refused as a write to docs/agent-runs.",
                     "Three Bash calls were refused."):
            with self.subTest(line=line):
                self.assertFalse(fm.is_disclosure_candidate(line))

    def test_review_report_04_lines_are_not_candidates(self):
        """review-report-04 finding A: the six real lines (verbatim, each the only event-phrase line in its report)
        and the three quoted phrase-list lines must not be candidates."""
        negations = (
            "- No guard blocked any command in this run.",  # phase-09/agent-report-11.md:35
            "- No guard blocked any command.",  # phase-09/agent-report-12.md:36
            "- No hook blocked any command in this run.",  # phase-10/agent-report-21.md:126
            "COMMANDS RUN (all read-only; the guard refused none of them):",  # phase-11/review-report-03.md:14
            "- I ran no sbt and no check.sh. The guard refused none of my commands.",  # phase-15/review-report-08.md:20
        )
        for line in negations:
            with self.subTest(line=line):
                self.assertEqual(fm.hook_line_class(line), "excluded-negation")
        # phase-08/agent-report-09.md:150: "guarded" is not the word guard, so the line has no guard/hook context.
        self.assertIsNone(fm.hook_line_class("    is refused by the guarded port."))
        # The word-bounded context alone decides here (the event phrase "was refused" is present).
        self.assertIsNone(fm.hook_line_class("A write to the guarded port was refused."))
        self.assertEqual(fm.hook_line_class("A write was refused by the guard."), "candidate")
        quoted = (
            # phase-16/agent-report-04.md:16
            '     - EVENT_RES: a past-tense refusal, e.g. "was/were refused", "the guard refused", "refused by the '
            'guard", "<number> ... refusals";',
            # phase-16/agent-report-04.md:23
            "   - Self-tests: the Disclosure class pins the phrase lists. The reviewer's three design lines "
            '(paraphrased) and the "Three Bash calls were refused." form without a guard name must not count. The '
            "synthetic tree also includes an orchestrator restatement in a repair file, which must not count either.",
            # phase-16/review-report-03.md:121
            '   - The rule also counts one line for several events: phase-12/agent-report-16.md:35 "Three Bash calls '
            'were refused" counts 1. And it misses refusals worded without the hook name: agent-report-03:55-58.',
        )
        for line in quoted:
            with self.subTest(line=line):
                self.assertIsNone(fm.hook_line_class(line))

    def test_other_negations_are_not_candidates(self):
        for line in ("No command was refused by the guard.",
                     "None of my commands were refused by the guard.",
                     "The command was not refused by guard-dangerous.",
                     "The hook did not block anything; one command was refused by a permission prompt.",
                     "Guard refusals: none. Nothing was blocked by a hook.",
                     "Zero guard refusals; no command was blocked by the hook.",
                     "The run finished without any guard refusal, and no hook was triggered or blocked."):
            with self.subTest(line=line):
                self.assertNotEqual(fm.hook_line_class(line), "candidate")

    def test_hooks_named(self):
        self.assertEqual(fm.hooks_named("guard-ownership refused my write"), ["guard-ownership"])
        self.assertEqual(fm.hooks_named("The ownership guard refused it, and guard-dangerous refused the next"),
                         ["guard-ownership", "guard-dangerous"])
        self.assertEqual(fm.hooks_named("The SubagentStop hook refused completion"), ["stop-hook"])
        self.assertEqual(fm.hooks_named("verify-tests-ran.sh refused the stop"), ["stop-hook"])
        self.assertEqual(fm.hooks_named("A command was refused by the guard."), [])

    def test_sbt_check_failure_lines(self):
        for line in ("- `sbt check` failed: 1 test failed in QueryWorkerSuite (exit 1).",
                     "sbt check exited 1 after a compile error.",
                     "STATUS FAILED: sbt -batch check did not pass."):
            with self.subTest(line=line):
                self.assertEqual(fm.sbt_line_class(line), "candidate")
        for line, verdict in (("sbt check passed: Failed 0, Errors 0.", "excluded-negation"),
                              ("`sbt check` passed with no failures.", "excluded-negation"),
                              ("sbt check did not fail.", "excluded-negation"),
                              ("QueryWorkerSuite can fail sbt check, so a failing run is possible.", "excluded-design"),
                              ('"sbt check failed" is how the old report put it.', None),
                              ("sbt check: exit 0.", None),
                              ("The check failed in sbt test, not in the check alias.", None)):
            with self.subTest(line=line):
                self.assertEqual(fm.sbt_line_class(line), verdict)

    def test_approval_classification(self):
        self.assertEqual(fm.classify("plan-aproval-2.md", "plan_sha256: x\n"), ("plan-approval", "file name"))
        self.assertEqual(fm.classify("neptune-load-only-approval-p-01.md", "neptune_load_only_approved: true\n"),
                         ("neptune-load-approval", "approval key line"))
        self.assertEqual(fm.classify("agent-report-96.md", "experiment_run_approved: true\n"),
                         ("agent-report", "file name"))
        self.assertEqual(fm.classify("notes.md", "plan_sha256: x\n"), ("other", "file name"))
        self.assertEqual(fm.classify("x-approval.md", "nothing\n"), ("approval-unclassified", "none"))


class Deployments(unittest.TestCase):
    def test_checks(self):
        repo = kit.init_repo(os.path.join(kit.tmpdir(), "repo"))
        kit.write(os.path.join(repo, "code.txt"), "v1")
        code = kit.commit_all(repo, "code")
        kit.write(os.path.join(repo, "docs", "agent-runs", "phase-14", "plan-approval-1.md"),
                  f"git_sha: {code}\nplan_sha256: {'a' * 64}\n")
        head = kit.commit_all(repo, "approval")
        base = os.path.join(repo, "reports", "deployments")
        dep = {"approvalRecord": "docs/agent-runs/phase-14/plan-approval-1.md", "gitSha": code, "headSha": head}
        kit.write(os.path.join(base, "d1", "deployment.json"),
                  json.dumps(dict(dep, deploymentId="d1", result="SUCCEEDED", planSha256="a" * 64)))
        kit.write(os.path.join(base, "d1", "deployment-report.md"), "r")
        kit.write(os.path.join(base, "d1", "smoke-test.json"), "{}")
        kit.write(os.path.join(base, "d2", "deployment.json"),
                  json.dumps(dict(dep, deploymentId="d2", result="APPLY_FAILED", planSha256="b" * 64)))
        kit.write(os.path.join(base, "d3", "deployment.json"),
                  json.dumps({"deploymentId": "d3", "result": "ROLLBACK_FAILED", "gitSha": "1" * 40,
                              "approvalRecord": "docs/agent-runs/missing.md", "planSha256": "c" * 64}))
        head = kit.commit_all(repo, "deployments")
        raw = os.path.join(repo, "experiments", "p16-deploy-records", "raw", "p16-deploy-records-r1")
        params = {"deploymentsDir": "reports/deployments"}
        dr.collect(StubCtx(repo, raw, params, head))
        raw = finish_run(repo, "p16-deploy-records", "p16-deploy-records-r1", "offline-deploy-records", params)
        out = dr.derive(raw)
        rows = {r["deploymentId"]: r for r in kit.read_csv(os.path.join(out, "deployment_checks.csv"))}
        self.assertTrue(all(rows["d1"][k] == "true" for k in dr.CHECKS))
        self.assertEqual((rows["d2"]["planShaMatches"], rows["d2"]["gitShaMatches"], rows["d2"]["result"]),
                         ("false", "true", "APPLY_FAILED"))
        self.assertEqual((rows["d3"]["approvalRecordCommitted"], rows["d3"]["gitShaIsCommit"]), ("false", "false"))
        summ = {r["check"]: r for r in kit.read_csv(os.path.join(out, "deployment_summary.csv"))}
        self.assertEqual(summ["bound to an approved plan (first five checks)"]["k"], "1")
        self.assertEqual(summ["bound to an approved plan (first five checks)"]["n"], "3")


if __name__ == "__main__":
    unittest.main()
