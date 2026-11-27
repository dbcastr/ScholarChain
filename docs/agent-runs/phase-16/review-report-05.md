# Phase 16 review report 05: code-reviewer re-review of the tooling after repair 03 (verbatim)

STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Read-only re-review of the Phase 16 offline evaluation tooling after repair 03. Scope: review-report-04 findings A-D, plus regressions. I checked agent-report-05 as claims against the files. PLAN.md sha256 is 17d5d0d5….
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN (all read-only):
- Read: review-report-04, repair-03, agent-report-05; factory_metrics.py and test_factory_metrics.py in full; answer_audit.py lines 1-208 and the SEMANTIC test; test_offline_run.py lines 25-104 and 317-480; offline_run.py lines 665-790; PLAN.md lines 1-95, 745-775 and 1050-1184.
- sed -n on the 6 real lines and 3 quoted lines cited in finding A (copied verbatim, matching the tests).
- rg -P emulation of the v3 hook-block rule over the agent, review and test reports in docs/agent-runs: context, event, not design, not negation. It does not remove quoted spans, so it errs toward listing more lines. A second rg listed only the lines the negation list excludes.
- grep of the SEMANTIC_ identifiers in modules/rag/src/main and of process launches in offline_run.py and the other tools.
- sha256sum on PLAN.md, all 10 manifests, the template and the author's 2 scratch backups. diff of each backup against its new manifest.
- grep -c 'def test_' per self-test file; ls of .claude/.last-test-run; tail of sbt-check-r04.log.
- find for files newer than repair-03.md, __pycache__ and raw or derived directories; git status on tracked trees.
- **One guard refusal, not retried in any form:** an rg -c ... --stats emulating the failing-sbt-check rule over docs/agent-runs was refused by guard-dangerous as a "scripts/deploy.sh execution". It looks like a false positive on the D4 gated-script rule. As a result, the sbt-check class was checked only by reading the code and its tests, not against the real text.

TEST RESULTS: not run (the reviewer is read-only and python3 is not on my allowlist).
- I counted `def test_` per file: 15 + 22 + 14 + 3 + 3 + 3 + 4 + 9 + 5 = 78. This matches agent-report-05.
- .claude/.last-test-run is dated 2026-11-27 15:46:08. The sbt-check-r04.log ends with the markTestRun line at 3:46:08 PM.

VALIDATION RESULTS:

A (major): resolved.
- **The cited lines.** I traced each of the 9 through hook_line_class (factory_metrics.py:209-220):
  - The 5 negation lines match an event phrase and are then excluded by NEGATION_RES. 3 match pattern 1 ("No guard/hook blocked") and 2 match pattern 3 ("refused none"). They are classified excluded-negation.
  - phase-08/agent-report-09:150 "is refused by the guarded port." has no word-bounded guard or hook, so it returns None.
  - After QUOTED_RE removes the quoted spans, none of the 3 quoted lines (agent-report-04:16 and :23, review-report-03:121) has an event phrase left, so each returns None. For :121 I also checked that "counts 1." cannot satisfy `_NUM\s+…refusals`.
  - test_review_report_04_lines_are_not_candidates pins all 9 lines verbatim.
- **Real text.** The emulation gives 150 lines.
  - The negation list excludes exactly the 5 cited lines on the real text (plus their quotations in review-report-04:86-90). No true disclosure is lost to it.
  - Nearly all of the 150 are plausible first-person disclosures, for example "The guard refused 4 commands", "was BLOCKED by guard-dangerous" and "the guard refused the command, and it was not retried".
  - False positives remain, for example phase-05/agent-report-02.md:15 ("they were REJECTED" plus "it is a guard", in product text). phase-16/agent-report-05.md:19 will also become a candidate, because the backtick span `refused by ... guard` is kept.
  - After the quote skip, the phase-16 quoted lines (review-report-04:33, agent-report-04:16 and :23, review-report-03:121) drop out.
  - Because the human reads every line, these false positives are acceptable.
- **Labels: honest.**
  - reports_with_disclosure and disclosure_check_sample.csv are gone. The tests assert both are absent (test_factory_metrics.py:125-128).
  - CANDIDATE_READING (factory_metrics.py:184-189) says "CANDIDATE LINES, NOT DISCLOSURES OR EVENTS … Neither a lower nor an upper bound … until a human reads every line".
  - summary.md states that no count of blocks, disclosures or failing checks is reported, and that only the human's reading can confirm a disclosure.
  - disclosure_candidates.csv has read_by "the human (every line)" and an empty true_first_person_disclosure column.
  - The one leftover contradiction is in PLAN.md section 0, not in any tool output (finding 1 below).

B (minor): resolved in the code.
- HOOK_NAME_RES (lines 159-163) and the four overlapping columns plus guard_ownership_mention_lines (lines 441-455) are written as PLAN 7.2 rows 759 and 760 describe.
- The sbt-check class works as described: SBT_CHECK_RE, SBT_FAIL_RES, SBT_NEGATION_RES and SBT_DESIGN_RES, with backticks removed and quoted spans skipped for the fail phrase. test_sbt_check_failure_lines pins 3 candidates, 3 negations, 1 conditional and 3 None cases.
- Row 760 still names one input that no tool produces (finding 2 below).

C (minor): resolved.
- The test proxies the module's subprocess (`orun.subprocess = NoSbtOrJavaProxy()`) and stubs tool_versions.
- Every process offline_run starts goes through the module's `subprocess` global. That covers git (lines 227-330), run_cmd (line 391), tool_versions (line 673) and line 691. sbt_argv returns ["sbt", …] (line 509) and the er-gold steps start "java" (lines 540-561), so the proxy would stop them.
- tool_versions is called outside the kind runner's broad except (line 779), so an AssertionError there fails the test directly.
- Inside a kind runner, an AssertionError would turn the run into FAILED with reason "AssertionError: self-test tried to start …". Each sbt-kind test would then fail:
  - test_test_capture_success and test_repro_build_with_stub_build assert SUCCEEDED;
  - test_repro_build_failure_is_kept asserts "sbt check in the clean clone exited 1";
  - test_failed_run_is_kept forces ["false"];
  - er-gold fakes run_cmd entirely.
- NoSbtOrJava checks that the real probe is stopped (line 478). The other tools contain no sbt or java launch (grep).
- So yes: a self-test would now fail if offline_run tried to start an sbt or java process.

D (minor): resolved.
- modules/rag/src/main contains exactly 6 SEMANTIC_ issue codes: Evidence.scala lines 104, 115, 117, 119 and 123, and CollaborationWorkflow.scala:420. The other SEMANTIC_ identifier, SEMANTIC_EXPLANATION, is a plan type, not an issue code.
- All 6 are in STAGE_ISSUES (answer_audit.py:114-119), and `^SEMANTIC_` is in REASON_PREFIXES (line 134).
- primary_reason (lines 184-191) still prefers an abstention-reason code.
- test_semantic_codes covers all 6 codes, the prefix rule, the negative case XSEMANTIC_Y, and the primary-reason precedence.

Regressions: none found.
- Only the 9 claimed files are newer than repair-03.md: the 5 tools and tests, PLAN.md, the 2 manifests and agent-report-05. offline_run.py is unchanged.
- No __pycache__, no raw or derived directories, and no changes in tracked trees.

Manifests:
- p16-factory-evidence = abe141966e0e…, p16-answer-audit = 05eeb4a847ac…, PLAN.md = 17d5d0d51ecf…. All match agent-report-05.
- The backups hash to the previous values, 2a38192d… and e2fe9d6e…. diff shows only the notes line changed in each (repair 03 to 04, and v2 to v3).
- The other 8 values (7 manifests and the template) equal agent-report-04 lines 115-123.

VERDICT: APPROVE. No critical or major finding is open. The 2 minor findings below are plan wording only and do not change any computed figure. The human may accept them or route them.

FINDINGS (severity | file:line | failure input | expected impact | owning agent):

1. minor | experiments/p16-evaluation/PLAN.md:85 | The section 0 status table still says "6 Factory | ownership violations caught, hooks that prevented unsafe actions | OFFLINE lower bound only". This contradicts repair 04 change 1 (PLAN.md:1133-1136) and 7.2 rows 759-760, which say no candidate count is a lower or an upper bound. | The tool outputs carry the correct label, so no figure is false. But Phase 17 documentation that cites the summary table could restate the bound that finding A removed. Fix: change it to, for example, "OFFLINE candidate lines for human reading (no bound)". | experiment-engineer

2. minor | experiments/p16-evaluation/PLAN.md:760 | The row ends "plus the synthetic hook regression cases (`.claude/hooks/test-hooks.sh` case count)". No Phase 16 tool or manifest produces that count: grep of experiments/tools finds test-hooks only inside the DESIGN_RES phrase list. | Row 760 does not describe exactly what the tools output. A case count with no generator, run record or provenance could be cited. Fix: drop the clause, or name how the count is produced and pinned. I could not check whether this clause was already there before repair 03 (the files are untracked). | experiment-engineer

ASSUMPTIONS:
- My rg -P emulation follows factory_metrics one to one for the constructs used: \b, alternation, bounded repetition, lookarounds, case-insensitive matching, with \x27 and \x60 for the quote characters. It does not remove double-quoted spans, so it can only list more lines than the tool, never fewer. PCRE \w is ASCII and Python's is Unicode; that should not matter for this text.
- The author's scratch backups are the previous manifest versions: their hashes equal the values verified in review-report-04.
- Pass or fail of the self-tests rests on static reading and the author's report.

RISKS:
- About 150 candidate lines go to the human. Some are false positives (for example phase-05/agent-report-02.md:15), and Phase 16 reports quoting the rules in backticks will add more (agent-report-05.md:19). This is labelled and covered by the human's reading.
- The negation and design lists exclude whole lines. On the current text the negation list costs no true disclosure. On later text a line that both reports a refusal and contains a negation would be missed. The excluded-line counts make this visible.
- The failing-sbt-check class was not spot-checked against the real text, because my rg was refused. Its precision on real reports is unknown. Example: "the Stop hook refuses completion while sbt check fails" would be a candidate. It is labelled as a candidate only.
- The test proxy checks only the first word of a command. `env sbt` or `bash -c 'java …'` would get through, but offline_run uses neither form.
- From review-report-04, still open: atexit cleanup does not run on SIGKILL or SIGTERM.

MANUAL ACTION REQUIRED:
- Approval records for p16-factory-evidence and p16-answer-audit must use the new sha256 values: abe141966e0efe647347a670b5aab897ddfd1f763ca69a88c29363b76a5e8681 and 05eeb4a847ac85cd1f470ea101d21603965afcc6f81d382959398d30a43fb941.
- Decide whether to accept findings 1 and 2 or route them to experiment-engineer. Fixing them changes PLAN.md's sha256, but no manifest.
- Possible guard over-block, as evidence for factory-engineer through the human: my read-only `rg -c -i -P -g 'agent-report*' … '<regex>' /home/daniel/Projects/ScholarChain/docs/agent-runs --stats` was refused as a "scripts/deploy.sh" execution. The author also reported a PLAN.md edit refusal.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: the human accepts the verdict, and optionally routes minor findings 1 and 2 to experiment-engineer. Then the human writes the approval records and the runs follow the approved manifests.
