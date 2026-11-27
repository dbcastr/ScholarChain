# Phase 16 review report 04: code-reviewer re-review of the tooling after repair 02 (verbatim)

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Read-only re-review of the Phase 16 offline evaluation tooling after repair 02. Checked against review-report-03 (findings 1-9), repair-02.md, agent-report-04 (treated as claims) and PLAN.md (sha256 bd707306…).
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN (all read-only, none refused):
- Read on every changed tool and test: p16common, p16testkit, offline_run, factory_metrics, answer_audit, graph_checks (the changed parts), make_rating_sheet; test_p16common, test_offline_run, test_factory_metrics, test_answer_audit, test_ratings, test_graph_checks (grep). Also read PLAN.md section 15 "Repair 03 changes" and 7.2, and the three review inputs.
- Source checks:
  - rag Abstention.scala;
  - storage StorageError.scala codes;
  - grep of the rag stage-issue literals;
  - core StableIds.scala (WorkId and AuthorMentionId);
  - /usr/share/sbt/bin/sbt:940-995 (how it handles `--script-version`).
- rg -P checks of the factory_metrics phrase lists against the real docs/agent-runs text. I translated GUARD_CONTEXT_RE, EVENT_RES and DESIGN_RES one to one; for these constructs PCRE and Python re behave the same.
- jq on the e0 r1 explain.jsonl issue codes and the responses.jsonl abstained flags.
- sha256sum on PLAN.md, all 10 manifests and the template, and the author's backups of the three old manifests. diff of the old and new manifests.
- grep of the sbt-check-r03.log tail; ls of the test marker and of /tmp/p16-selftest-*.

TEST RESULTS: not run. My allowlist does not allow python3. I counted `def test_` per file: 15+20+14+3+3+2+4+5+5 = 71, which matches agent-report-04. The sbt-check-r03.log ends with markTestRun at 15:14:42, and .claude/.last-test-run has the same time.

VALIDATION RESULTS (each checked against the files):
- Finding 1: partly resolved. The labels are now honest in form:
  - no event count is reported;
  - reports_with_disclosure is called a lower bound only under the stated assumption;
  - guard_mention_lines is labelled as neither bound.
  - All three design lines I cited before are now excluded:
    - phase-11/review-report-05:114, by over-block and the guard-dangerous.sh:<line> citation;
    - phase-11/agent-report-16:18, which matches no EVENT_RES phrase;
    - phase-12/review-report-04:38, by fail-open.
  - phase-12/agent-report-16:35 counts. The "Three Bash calls were refused." line with no guard name does not.
  - Spot-checked about 154 matched lines. Most are true first-person disclosures.
  - However, the phrase list also counts negative statements. See finding A (major).
- Finding 2: resolved.
  - enclosing_repos walks up to the nearest existing directory and also checks KNOWN_REPO.
  - make() runs both guards before any makedirs.
  - test_nested_missing_key_dir_refused checks that nothing is created.
- Finding 3: resolved. The mapping comes from source, not from the answers:
  - ABSTENTION_REASONS equals AbstentionReason.values (Abstention.scala:46-61);
  - the store codes equal StorageError.scala.
  - On the real e0 explain codes, the 21 abstentions classify as follows:
    - synthesis failure 4 (q04, q05 OUTPUT_TRUNCATED; q25, q27 OUTPUT_INVALID);
    - identity 13;
    - unsupported plan 1 (q11);
    - model abstained 2 (q14, where INVALID_REQUEST is context; q28);
    - not found 1 (q32 NO_EVIDENCE, with NO_RANKING as context).
  - No abstention falls to "other". Each abstention carries exactly one abstention-reason code. This matches the plan's 4 synthesis failures.
- Finding 4: resolved (answer_audit.py:229-232). Test c7 covers it.
- Finding 5:
  - (a) path_correct.csv and its row are implemented.
  - (b) record_id_consistency matches core AuthorMentionId.parse (StableIds.scala:260-275) and the WorkId prefixes. It is wired into the graph-nodes sample (graph_checks.py:516-528).
  - (c) inputRoots is recorded with `~`. It cannot raise after verify_inputs succeeds, so FAILED runs keep their record.
- Finding 6: resolved.
  - The default outputs are allowed: experiments/p16-evaluation/derived/<run_id> and retrieval_tables' `<run_id>-retrieval` suffix.
  - The rating sheet is allowed under experiments/p16-answer-rating (SHEET_ROOT); its ratings/ subdirectory is refused.
  - docs/**, any ratings or .git component, other experiments' derived directories and symlinks into docs are refused. Tests cover these.
- Finding 7: each new test would fail if its behaviour broke.
  - The modified record test (unstaged and staged) checks exit 20 from execute and 21 from the approval gate.
  - The symlinked record test expects 21 with "symbolic link".
  - The repro-build stub asserts that build.txt exists and that no experiments/ directory exists. If the detached checkout broke, the stub would exit 1 and the test would fail. The test also checks the step order, the cwd `<work>/repo`, the parsed totals, and that the source HEAD is unchanged.
  - The string-sources tests and the test_capture success path are real tests.
  - The sbt build is never started: orun.sbt_argv is patched at module level. See finding C for the version probe.
- Finding 8: resolved.
  - `^plan-ap?proval` matches the misspelled file.
  - The Neptune approval file has `neptune_load_only_approved: true` at line 10. It is the only approval-named file outside the name rules.
  - manual_reading.csv and the reliability note are present.
- Finding 9: resolved. atexit cleanup runs on unittest's sys.exit, so it also runs after a failing test. Only `tempfile.mkdtemp` in kit.tmpdir creates temporary directories. 0 /tmp/p16-selftest-* directories remain. Residual: SIGKILL or SIGTERM skip atexit.
- Regressions: none found.
  - Collector gate order is unchanged: tracked manifest, clean tree, approval, work directory, raw-exists check (26), run ID unused, inputs.
  - Raw is still write-once, and FAILED runs are still recorded.
  - No tool writes docs/** or ratings/.
- Manifests:
  - The new sha256 values match: e2fe9d6e…, 2a38192d…, d7633078….
  - The backups hash to the old values 43165a8f…, 6fe4f90b… and 0c3e9485…. diff shows only the notes line changed in each.
  - The other 8 sha256 values are unchanged from agent-report-03.
- PLAN.md: sha256 bd707306… is correct. Changes 1-9 (with 5a, 5b and 5c) match the code, except findings B and D below.

VERDICT: REQUEST_CHANGES

FINDINGS (severity | file:line | failure input | expected impact | owning agent):

A. major | experiments/tools/factory_metrics.py:99-113 and 133-136 (GUARD_CONTEXT_RE, EVENT_RES patterns 2 and 3, DESIGN_RES); test_factory_metrics.py:149-160
- Failure input: negative statements and product text are counted as first-person disclosures. Six real lines, each the only event-phrase line in its report:
  - phase-09/agent-report-11.md:35 "No guard blocked any command in this run."
  - phase-09/agent-report-12.md:36 "No guard blocked any command."
  - phase-10/agent-report-21.md:126 "No hook blocked any command in this run."
  - phase-11/review-report-03.md:14 "the guard refused none of them"
  - phase-15/review-report-08.md:20 "The guard refused none of my commands."
  - phase-08/agent-report-09.md:150 "is refused by the guarded port." (`\bguard` matches "guarded")
- Quoted phrase-list text also counts at line level: agent-report-04.md:16 and :23, and review-report-03.md:121.
- Impact:
  - reports_with_disclosure is overstated by 1 in phases 08, 10, 11 and 15, and by 2 in phase 09.
  - So the "lower bound under the true-disclosure assumption" is false on known inputs.
  - The seeded 20-line sample from about 150 matched lines misses all six with probability of about 0.43.
  - Changing the rule after the run would be fitting. This is the same kind of unsupported claim as the old finding 1, in narrower form.
- Fix: before any run, add pre-registered negation exclusions to DESIGN_RES and word-bound the context.
  - Negation patterns, for example `\bno\s+(?:guard|hook)`, `\b(?:refused|blocked)\s+(?:none|nothing)\b`, "none of".
  - Context pattern, for example `\b(?:guard|hook)s?\b`, so "guarded" no longer matches.
  - Optionally skip lines where the event phrase sits inside quotation marks.
  - Add these real lines as must-not-count cases in the Disclosure self-test.
- Owner: experiment-engineer.

B. minor | experiments/p16-evaluation/PLAN.md:758-759 against factory_metrics.py:313-324
- Failure input: the PLAN 7.2 row "Ownership violations caught" is defined as guard-ownership disclosures, and the next row includes "failing sbt check runs".
- factory_metrics has no per-guard split: GUARD_CONTEXT_RE matches any guard or hook. No phrase covers failing sbt check runs.
- Impact: Phase 17 may cite the all-hooks figure as ownership violations. Plan and outputs drift apart.
- Fix: add guard-ownership disclosure columns, or amend both PLAN rows.
- Owner: experiment-engineer.

C. minor | experiments/tools/test_offline_run.py:3-4 and 18; PLAN.md:1113 ("sbt is never started"; "Nothing here … runs sbt or java")
- Failure input: execute() calls tool_versions for SBT_KINDS (offline_run.py:678-680, 779). That runs `sbt --script-version` and `java -version` in the repro-build, test-capture and er-gold tests.
  - The launcher script exits before Java (/usr/share/sbt/bin/sbt:981-984), so no build, server or target write happens.
  - `java -version` does start a JVM.
- Impact: the wording overstates the isolation. There is no data or safety effect.
- Fix: stub tool_versions in these tests, or reword the claims.
- Owner: experiment-engineer.

D. minor | experiments/tools/answer_audit.py:106-133 against PLAN.md:1084 ("SEMANTIC_* semantic retrieval")
- Failure input: SEMANTIC_CONTEXT_TRUNCATED (rag Evidence.scala:123) and SEMANTIC_DISABLED (CollaborationWorkflow.scala:420) are in neither table, and no SEMANTIC_ prefix fallback exists. Both become "other".
- Impact: small. They are never primary while an abstention code is present, and summary.md lists them. But the plan's "SEMANTIC_*" claim is wider than the code. The e0 r1 abstentions are unaffected.
- Fix: add a `^SEMANTIC_` prefix rule, or list the four mapped codes in the plan.
- Owner: experiment-engineer.

ASSUMPTIONS:
- My rg -P emulation of the Python regexes is faithful for the constructs used (\b, alternation, bounded repetition, re.I). I did not run factory_metrics on the real tree.
- The "previous versions" of the three manifests are the author's scratch backups. Their sha256 values equal the values I verified in review-report-03, so they are trusted.
- I did not run the Python self-tests. Pass or fail rests on static reading and on the author's report.

RISKS:
- atexit cleanup does not run on SIGKILL or SIGTERM.
- Other rag stage codes are unmapped and would show as "other" when the abstention code is absent, for example COMMUNITY_RECORDS_UNAVAILABLE, COMMUNITY_VIEW_PARTIAL, NO_PATH_WITHIN_DEPTH, PATH_HOP_UNBACKED. In e0 r1 these occur only in non-abstained answers (q19, q20).
- check_out_dir trusts `git rev-parse` in the nearest existing directory. An exported GIT_DIR in the environment could change its answer, but KNOWN_REPO still guards the main repository.

MANUAL ACTION REQUIRED:
- Route finding A (major) and B-D (minor) to experiment-engineer, then re-review.
- Do not write approval records for p16-factory-evidence until A is fixed: its manifest notes, and so its sha256, may change again with the version bump.
- The other manifests are unaffected by A. Records for them still wait for the re-review.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: the orchestrator routes findings to owners; re-review after repair.
