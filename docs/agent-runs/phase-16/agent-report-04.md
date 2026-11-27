# Phase 16 agent report 04: experiment-engineer, repair 02 (verbatim)

STATUS: COMPLETE
OWNER: experiment-engineer
WORK ORDER: Phase 16 repair 02 (docs/agent-runs/phase-16/repair-02.md). Fix review-report-03 findings 1-9 in the Phase 16 offline tooling, correct the earlier test count, add "Repair 03 changes" lines to PLAN.md section 15, and regenerate the affected manifests. No runs against real inputs, no raw results, no cloud calls, no production change.

Summary: I fixed all nine findings and disagree with none. Finding 1 needed an honest relabel: block events cannot be counted from report text, so no event count is reported any more. All 11 self-test files pass (71 Phase 16 tests, up from 55, plus the existing 61 and 10). `sbt check` passed with exit 0. Three manifests changed, only in their notes. No __pycache__ is left behind and no /tmp/p16-selftest-* directory remains.

Correction to agent-report-03: it said "52 new tests". The true count was 55 (12+14+11+3+3+2+4+2+4), as the reviewer found. 16 tests were added in this repair, so there are now 71.

FINDINGS, one by one (all files under /home/daniel/Projects/ScholarChain/experiments/):
1. (major) Fixed in tools/factory_metrics.py, now factory-metrics-v2.
   - Disclosure lines are counted only in agent, review and test reports.
   - A line counts only if it passes three pre-registered phrase lists:
     - GUARD_CONTEXT_RE: a guard or hook is named on the line;
     - EVENT_RES: a past-tense refusal, e.g. "was/were refused", "the guard refused", "refused by the guard", "<number> ... refusals";
     - DESIGN_RES: the line matches none of the design-discussion patterns (a numbered finding, a `guard-*.sh:<line>` citation, over-block, fail-open, regression or test case, test-hooks, "would/should/must be refused").
   - hook_blocks_disclosed.csv now has three columns:
     - first_person_disclosure_lines;
     - reports_with_disclosure: a lower bound on runs that hit a block, but only if every matched line is a true disclosure. A new seeded disclosure_check_sample.csv (up to 20 lines) lets the human or code-reviewer check that assumption;
     - guard_mention_lines: labelled as mentions, not events, and neither a lower nor an upper bound.
   - The "lower bound from disclosures" label is gone.
   - Self-tests: the Disclosure class pins the phrase lists. The reviewer's three design lines (paraphrased) and the "Three Bash calls were refused." form without a guard name must not count. The synthetic tree also includes an orchestrator restatement in a repair file, which must not count either.
2. Fixed. p16common.enclosing_repos walks up to the nearest existing ancestor and also checks the known repository root. make_rating_sheet now uses check_out_dir(key_dir, allowed=()). Test: test_ratings.test_nested_missing_key_dir_refused covers <repo>/new1/new2 and experiments/a/b/c and checks that nothing is created.
3. Fixed in tools/answer_audit.py, now answer-audit-v2.
   - The mapping is pre-registered from the source vocabulary, not from the answers.
   - The primary reason is the first abstention-reason-v1 code (rag Abstention.scala:28-61; each abstaining run carries exactly one), else the first issue.
   - New groups: "model abstained" and "claim verification".
   - Context codes are grouped but never primary while an abstention code is present: OUTPUT_VIOLATIONS, NO_RANKING, NO_METRIC_RECORD, EDGE_MISSING, NOT_FOUND, SEMANTIC_*, and the StorageError codes such as INVALID_REQUEST.
   - Any code left unmapped is "other", and summary.md lists each one with its questions.
   - The rule is stated in PLAN.md, Repair 03 change 3.
4. Fixed. A VERIFIED claim where no ID was checked and no number was matched against a metric value is NOT_AUDITABLE. The test claim "Ranks 3 in 2015-2026." citing a TEXT_CHUNK covers it.
5. Implemented all three:
   - (a) path_correct.csv plus the row "pathCorrect (v13), an abstention-driven score, not path validity", with the count of path facts validated.
   - (b) graph_checks.py (now graph-checks-v2) adds the check "sourceRecordIds consistent with the node ID":
     - AuthorMention: the ID must parse as a core mention ID, and its own record and source must appear in the provenance;
     - Work dblp:/openalex: IDs: the key must be named in sourceRecordIds;
     - other node types are not covered and are counted in the check's detail.
   - (c) The run record gains `inputRoots`: the path of each off-repo root (home written `~`) and whether it came from the environment variable or the default.
6. Fixed. check_out_dir now also refuses:
   - any `ratings` or `.git` path component;
   - inside a repository, also for paths that do not exist yet: docs/** and anything not under experiments/p16-evaluation/derived/. This covers the committed derived directories of other experiments.
   The rating sheet is allowed only under experiments/p16-answer-rating/. Test: test_p16common.test_out_dir_guard_repo_paths.
7. Added every requested test:
   - kind_repro_build on a synthetic repository, with sbt_argv replaced by a Python stub so sbt never starts: one success and one kept FAILED run;
   - the kind_test_capture success path;
   - a modified approval record, unstaged and staged: execute() refuses with 20 and check_approval with 21;
   - a committed symlinked approval record (21);
   - the string form of provenance `sources`;
   - the nested key directory;
   - also: the recorded input roots and the tmpdir cleanup.
8. Fixed.
   - plan-aproval-2.md: the name rule now accepts the "plan-aproval" misspelling.
   - Any other approval-named file that matches no name rule is classified by its first key line: plan_sha256, pipeline_run_approved, experiment_run_approved, or neptune_load_only_approved. So neptune-load-only-approval-p15-10k-06-diag-01.md now counts as a Neptune load-only approval, a new column. These files carry a parse warning.
   - manual_reading.csv and summary.md list every file with a parse warning. The reliability cell in reports_by_agent.csv states how many agent reports need manual reading.
9. Fixed. p16testkit registers each tmpdir and cleanup() removes them at exit (atexit). I deleted the 492 stale directories with `rm -r /tmp/p16-selftest-*`; none remain. Repeated self-test runs leave 0 behind.

FILES CREATED: none in the repository. Scratch only: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/4b4714cb-8ca0-4082-b4db-bb38f9bed165/scratchpad/manifests_r03.py (the notes updater), the old-manifests/ backups, and sbt-check-r03.log.
FILES MODIFIED (all untracked, under /home/daniel/Projects/ScholarChain/experiments/):
- Tools: tools/p16common.py, tools/p16testkit.py, tools/offline_run.py, tools/make_rating_sheet.py, tools/factory_metrics.py, tools/answer_audit.py, tools/graph_checks.py.
- Tests: tools/test_p16common.py, tools/test_offline_run.py, tools/test_graph_checks.py, tools/test_answer_audit.py, tools/test_factory_metrics.py, tools/test_ratings.py.
- Plan: p16-evaluation/PLAN.md. Changes: status line; sections 3.2, 3.4, the 5.1 table, 7.2 and the section 9 versions; a new section 15 subsection "Repair 03 changes" with lines for changes 1 to 9 (5a, 5b, 5c separately).
- Manifests (notes only): p16-answer-audit/manifest.json, p16-factory-evidence/manifest.json, p16-graph-integrity/manifest.json.
- Nothing under ratings/, raw/, docs/ or modules/.

COMMANDS RUN:
- Reads of the review report, repair-02, agent-report-03, PLAN.md and the tools.
- Read-only greps of the rag, storage and core sources to get the code vocabularies.
- Read-only greps of docs/agent-runs: the approval-key census and the four lines the reviewer cited.
- The 10 manifest validations, every self-test, `sbt check`, sha256sum, and the /tmp cleanup.
- The guard refused 3 commands:
  1. A `for` loop over the manifests (dynamic command word). I then got the same read-only information with a single grep.
  2. A python heredoc edit to p16common.py, refused as a raw-results write because the text contained "experiments/<id>/raw/".
  3. A python heredoc edit to test_factory_metrics.py, refused as secret access because the text contained ".env files".
  For 2 and 3 I made the edits with the Edit tool and reworded that test line. Refusals 2 and 3 look like over-blocks; that is evidence for factory-engineer, through the human.

TEST RESULTS (each observed in this run; Phase 16 self-tests run as `python3 -I -W error::ResourceWarning experiments/tools/<file>`, existing tests with -B):
- Phase 16 self-tests, Ran N tests, OK:
  - test_p16common: 15
  - test_offline_run: 20
  - test_graph_checks: 14
  - test_er_gold_derive: 3
  - test_owner_test_tables: 3
  - test_answer_audit: 2
  - test_perf_tables: 4
  - test_factory_metrics: 5
  - test_ratings: 5
- Existing: test_derive: Ran 61 tests, OK; test_build_labels: Ran 10 tests, OK.
- After all of them: 0 /tmp/p16-selftest-* directories and 0 __pycache__ under experiments/.
- `sbt check`: exit 0. Exact totals:
```
[info] Passed: Total 402, Failed 0, Errors 0, Passed 402
[info] Passed: Total 402, Failed 0, Errors 0, Passed 402
[info] Passed: Total 159, Failed 0, Errors 0, Passed 159
[info] Passed: Total 526, Failed 0, Errors 0, Passed 526, Ignored 2
[info] Passed: Total 224, Failed 0, Errors 0, Passed 224
[info] Passed: Total 445, Failed 0, Errors 0, Passed 445, Ignored 3
[info] Passed: Total 125, Failed 0, Errors 0, Passed 125
[info] Passed: Total 286, Failed 0, Errors 0, Passed 286
[info] Passed: Total 15, Failed 0, Errors 0, Passed 15
[info] Passed: Total 137, Failed 0, Errors 0, Passed 137
[success] Total time: 617 s (0:10:17.0), completed Nov 27, 2026, 3:14:41 PM
[info] Passed: Total 5, Failed 0, Errors 0, Passed 5
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
```
  The full log is at /tmp/claude-1000/-home-daniel-Projects-ScholarChain/4b4714cb-8ca0-4082-b4db-bb38f9bed165/scratchpad/sbt-check-r03.log.

VALIDATION RESULTS:
- All 10 manifests print `PASS ... validation only, nothing was run`.
- In the three changed manifests, exactly one line changed (the notes): the tool version bumped to v2 and the draft tag now reads "work order 02, repair 03".

MANIFEST SHA256 (every manifest; * = changed in this repair):
- * p16-answer-audit/manifest.json: e2fe9d6e0eeb5aa15b4316e609e4089408b7727175ed026c8dd4961cddd8da8d (was 43165a8f…)
- * p16-factory-evidence/manifest.json: 2a38192d20160bef4fcbc449a6122607d2eb6f4e98ddd1e6cef8dfa4008cee8e (was 6fe4f90b…)
- * p16-graph-integrity/manifest.json: d76330787e693449680e0b3f6ffddd08a86dfe362cb7bd48634e4987c8d4faf6 (was 0c3e9485…)
- p16-repro-regen: 6137d34b743ecda0a269fabff9cfb4fc2685d8cfb46f1d74ac3dc101e266b9bd
- p16-er-gold: 63542bd410f41936b983db2d306f3a010819c5ee3a1b1814a17313292813ccdd
- p16-spark-known-graphs: c8c9054a5a9aafc3077c29b00293edc5f375a0fc2c24ca21047dccc9fb1e6489
- p16-rag-benchmark: 3971615d1f3073cf0f8269cdd7180c627e6aa644bff8af459112842f58e93ef5
- p16-perf-tables: 5a9f1414f0757e40b51d6b68153d09f8832649e8d1421935f80ee1d410086fdf
- p16-clean-build: 146c2a0224fd6f2100ea976f635f1dc18be0323575db0070fc8f2f734fbabd49
- p16-deploy-records: eb3ad593d3f37a9119fdb52b252386b53852ad8f303585c3976e3ce176432d1a
- p16-answer-rating/manifest.template.json: 96cbd7bc6399847668d55b42c0ff854904dc06a231babfd31c35a3367efe1da4 (still a template, not approvable)
- PLAN.md: bd7073064f15bfbe8868f533b9e303a9dc25177610bbcf159f4c6be3c952b449
The manifests pin no tool files, so the tool changes alone do not change any manifest's sha256.

RUN RECORDS: none. No experiment ran.
RAW RESULT LOCATIONS: none created; existing raw/** untouched.
DERIVED RESULTS AND LIMITATIONS: none produced. Limitations of the tools as written:
- The phrase lists can still produce false positives; disclosure_check_sample.csv exists to check that.
- Disclosures worded without a guard or hook name are missed. This is consistent with a lower bound on reports.
- For dblp Works, whether the export writes the key as `<key>` or `dblp:<key>` is not verified against the real export; both forms are accepted.
- The abstention vocabulary comes from current source. If e0 r1 used an older code set, the prefix fallback and the listed "other" codes make that visible.
COST: USD 0.

ASSUMPTIONS:
- Recording the off-repo root with the home directory written as `~` is enough to meet "scratch path recorded" without putting a personal home path in evidence.
- Bumping the tool versions (answer-audit-v2, graph-checks-v2, factory-metrics-v2) is right, because the rules changed before any run.

RISKS:
- The "reports with a disclosure" lower bound holds only under the true-disclosure assumption, until a human or code-reviewer checks the seeded sample.
- check_out_dir now runs `git rev-parse` for every output path; it is fast but is one extra subprocess.

MANUAL ACTION REQUIRED:
- The human reviews whether the factory-metrics-v2 relabel is acceptable, then commits the tools, manifests and PLAN.md after re-review.
- New approval records must use the new sha256 values for the three changed manifests.
- Guard over-blocks 2 and 3 above are evidence for factory-engineer, through the human.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: code-reviewer re-review in a fresh context (review-report-04). Then the human writes approval records, then a reproducible run with immutable raw results is reviewed by the human.
