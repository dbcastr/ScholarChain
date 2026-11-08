# Phase 11 review report 03: code-reviewer, third pass (R2-1, R2-2, R3-1, complete constitutional diff)

Archived verbatim by the orchestrator from the code-reviewer's final report.

Harness note: the hand-back was flagged as matching an instruction-shaped pattern (settings-json). The match comes from the report's read-only `jq` inspection of `.claude/settings.json` permissions; the text contains no directive aimed at the orchestrator.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: docs/agent-runs/phase-11/repair-19.md. Third-pass, read-only re-review of R2-1, R2-2 and R3-1, plus the complete constitutional diff against HEAD 96654ed.
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN (all read-only; the guard refused none of them):
- cat of repair-19, review-report-02 and agent-reports 14, 15 and 16
- git status --short --untracked-files=all
- find -newer review-report-02.md (excluding .git and target)
- Read of the whole guard-dangerous.sh and test-hooks.sh:1-330
- git diff of: docs/agents.md, code-reviewer.md, CLAUDE.md and validate-agent-files.sh; the guard diff stat; the six changed rag suites; WorkflowHarness; PromptTexts
- git show HEAD:.claude/hooks/guard-dangerous.sh (normalize_segment)
- jq on .claude/settings.json permissions
- Read and grep of Synthesis.scala (:650-730, :741-746, :1267-1309), CompletenessSuite.scala:225-405 and ModelOutputSuite.scala:351-358
- I fed no command under test to any shell. The guard analysis is static and done by reading the code. To keep this report from being a ready-made exploit, the findings describe the mechanism and the code lines, not finished bypass commands.

TEST RESULTS: not run (the reviewer is read-only). I relied on the archived evidence: test-hooks 320/0 and validator PASS (agent-report-16, orchestrator rerun), and `sbt check` exit 0 (agent-report-14).
VALIDATION RESULTS: every finding below was traced through the cited lines. Suspicions I could not confirm are under UNVERIFIED.

VERDICT: REQUEST_CHANGES
- Hook diff: two critical findings. Do not ratify it.
- Production diff (R2-2): approvable.

FINDINGS (severity | file:line | failure input | expected impact | owning agent)

1. critical | .claude/hooks/guard-dangerous.sh:604-680, 716-803, 842-845 (reviewer fence); :291, :306, :310, :379, :524-526, :532-561 (shared floor); docs/agents.md:123 and :126; test-hooks.sh (no case) | factory-engineer (human ratification)
   - Cause: two shell expansions can build words the guard never sees. Neither is modelled nor refused.
     - (a) Brace expansion. bash expands `{x,y}` and `{a..b}` by default, including in non-interactive shells.
       - The reviewer tokenizer passes `{`, `,` and `}` through as ordinary word characters (:677). Only a leading `*`, `?` or `[` sets G (:675-676).
       - rv_args_ok and the git option loop then test the literal words: `short_has` requires a leading `-` (:707); `--ou*` (:843); the find regex (:746).
       - A word that does not start with `-` can therefore expand into an option those checks refuse, such as sort's output option, git's output option or a find exec action. `git log` and `git diff` are also in the settings allow list, so no permission prompt fires.
       - On the shared floor, every whole-command regex requires whitespace right before the keyword or flag (terraform :291, force push :306, reset --hard :310, find -delete :379). dequote() and expansion_check() never treat braces. A keyword or flag produced by brace expansion therefore passes sections 1-6 and the settings deny prefixes. This is the same class of splice as R3-1.
     - (b) ANSI-C escapes in `$'...'`.
       - dequote() drops the `$'` opener and the backslash but does not decode `\xHH` or octal escapes (:525). The result contains no `$`, so expansion_check returns early (:534).
       - A floor keyword written with escapes in a word is therefore invisible to sections 1-6.
       - This one is disclosed as an "accepted residual" (agents.md:123). It is still an open bypass of the R3-1 class, and it could be closed fail-closed cheaply.
       - The reviewer path is not affected: `$'` sets F at :638.
   - Impact:
     - (a) bypasses the reviewer's read-only fence (file writes, command execution);
     - (a) and (b) bypass the deterministic floor for terraform, force push and reset --hard;
     - docs/agents.md:126 says the reviewer guard "refuses expansions", and :123 says spliced keywords "cannot hide a blocked command". Both claims are inaccurate.
   - Fix:
     - Reviewer tokenizer: set F (or G) for any unquoted `{` that could start a brace expansion.
     - expansion_check: refuse unquoted brace-expansion syntax, and `$'...'` containing `\x`, `\u`, `\U`, `\c` or octal escapes, at least in commands that hit the floor families.
     - Add block cases to test-hooks.sh for both, for the reviewer and for a writer, and correct :123 and :126.

2. critical (pre-existing, not introduced by this diff) | .claude/hooks/guard-dangerous.sh:217-230 (normalize_segment), :325 (check_aws_segment keys on c0 == aws), :435 (rm check keys on c0), :494-506 (subagent git gate); docs/agents.md:118, :120 | factory-engineer
   - Cause:
     - The per-segment allowlist checks identify the command by its first word, after stripping only `VAR=`, env, nohup, time, command, exec, nice and timeout. Of these, only timeout has its options handled.
     - Not modelled: wrappers such as eval, xargs, builtin, and a shell's `-c` string. The naive segmenter does not split inside quotes, so that string's command never becomes c0. Also not modelled: the option forms of env, nice, command and exec.
     - Behind one of these, the first word is the wrapper (or an option), so:
       - check_aws_segment returns at :325, and an AWS mutation not in the AWS_DESTRUCTIVE list (:316) passes. For example ec2 run-instances, which test-hooks.sh:226 expects to be blocked;
       - the recursive-rm restriction is skipped;
       - the subagent commit/tag/push gate is skipped (qwords at :500 strips the same wrapper set).
     - Destructive AWS verbs and force push remain blocked, because those rules are whole-command regexes.
   - Impact:
     - "AWS CLI from agent tool calls is inspection-only" (:120) and "subagents also cannot commit, tag, or push" (:118) are not enforced deterministically;
     - mitigation (not verified for subagents): none of these commands is in the settings allow list, so in default permission mode a human prompt should appear.
     - normalize_segment is unchanged from HEAD (verified with git show).
   - Fix:
     - Fail closed when the first word is a known command-running wrapper, or a stripped wrapper is followed by an option;
     - or re-run the c0 checks on the wrapped command;
     - add regression cases.

3. minor | docs/agents.md:123 (residual-risk sentence) | factory-engineer
   - The example given, "an AWS operation name held in a variable", is actually blocked. Section 7 sees op=`${op}`, which matches no read-only verb, so the guard blocks it (:359-362).
   - The real standalone-argument residual is in the denylist families: a terraform subcommand, a git push flag or refspec, a `reset --hard` operand, a find action, gh, or a database statement, each held in a standalone variable.
   - Impact: the human would be accepting a residual risk from an inaccurate description.
   - Fix: name the denylist families.

4. minor (over-block) | .claude/hooks/guard-dangerous.sh:543 | factory-engineer
   - The second glued-variable regex `\$\{[^}]*\}[A-Za-z0-9_./-]` refuses `"${VAR}/path"` and `"${TMPDIR:-/tmp}/x"` for every actor.
   - The first regex refuses `"$a$b"`, and Scala interpolation such as `s"run-$id"` or `s"${a}b"` inside heredoc bodies, because expansion_check also scans heredoc data.
   - These are common legitimate writer forms. It fails closed (agents can use the Write tool), but test-hooks.sh has no control case for any of them.
   - Fix: allow a closed `${NAME}` or `${NAME:-default}` followed by `/` or `.`, or scope the rule to floor keywords; add controls.

5. minor (test quality) | .claude/hooks/test-hooks.sh:301 (and :284-288, which the suite comments already disclose) | factory-engineer
   - `aws dynamodb ${verb}-table` was already blocked before R3-1, by the section 7 read-only allowlist. It does not show that expansion_check works.
   - No case covers brace expansion or ANSI-C hex escapes (finding 1).

CLOSURE STATUS
- R2-1 (quoted-newline split): CLOSED.
  - Reviewer side:
    - flag N for any control character in a word (:606, :616-617);
    - \036/\037 framing (:686-687);
    - `read -d $'\036'` and the per-segment newline/CR refusal (:805-806).
    - An unquoted control character goes into a word and sets N; an unquoted newline separates segments.
  - Floor side:
    - NL_AWK flat and collapse passes; UNSURE joins every newline; a failed walk falls back to a full join (:577-590);
    - all of this only adds blocks, because check_flat "$FLAT" always runs first (:573).
  - Nit, no impact: floor_checks overwrites the global FLAT (:261), so the skip test at :588 compares against the last dequoted text. Equal text has always been checked already, so nothing is missed. Clarity only.
  - test-hooks.sh:138-139 and :190-205 would fail against the pre-fix guard (the second line starts with an allowlisted word), consistent with the reported 243/41.
- R3-1 (quote and backslash splicing; `$` expansions glued to a word or used as the command word): CLOSED as scoped.
  - Quote-splice cases :273-283 and :289, and expansion cases :293-300, would have passed the pre-fix whole-command regexes.
  - The same class of bypass remains open through brace expansion and ANSI-C escapes (finding 1).
- F3 (reviewer write/exec fence): NOT CLOSED, because of finding 1(a).
  - Other candidates I checked are refused by the allowlist or by flags:
    - eval, source, `.`, `bash -c`/`sh -c`, env, command, builtin, exec, xargs, inline functions and aliases: refused, because the first word is not allowlisted;
    - process substitution: `>(` sets R; `<(` contents are segmented and checked;
    - heredocs set F; `$'...'` sets F; `case` sets F;
    - leading globs set G; mid-word globs cannot form an option;
    - the 20 s budget fails closed at the first per-segment check; the test at :316 covers it;
    - UNSURE never weakens a check.
- F4, F5, F6: unchanged since review-report-02 (format-scala.sh and verify-tests-ran.sh have not been modified since); CLOSED as reported there.
- R2-2: CLOSED.
  - The COAUTHOR_EDGE check upgrades to Supported only through `edgeCountEvidence(e, cited)` (Synthesis.scala:1282). `cited` holds only the claim's known evidence IDs (:742-744).
  - The members of Completeness are used only to refuse absence wording (:971) or to build the reason text after the check is already Partial (:1287-1304). The doc comment at :685-692 is now true.
  - No other rule reads the whole bundle to strengthen a claim.
  - The six suite edits each add the proof citation. NumberBindingSuite and CountRankYearSuite also assert that the edge-only form is PARTIALLY_SUPPORTED. AttributionSuite and EchoModel are v2 label updates. No assertion was loosened.
  - CompletenessSuite:292-405 covers: the uncited bundle record, equality with a bare bundle, the refused exactness wording, a cited degree-incomplete endpoint, a cited non-endpoint, a cited complete path, and a cited incomplete path.
  - PromptTexts matches the files: the new sentence appears once in each, and the byte-equality test at ModelOutputSuite:351-356 passed in the archived `sbt check`.
  - Editing v2 in place is acceptable: both prompt files are untracked, never committed or released, and no recorded hash refers to them.

SCOPE 3 (nothing else changed)
- Files newer than review-report-02:
  - guard-dangerous.sh, validate-agent-files.sh, test-hooks.sh, code-reviewer.md, docs/agents.md;
  - Synthesis.scala, PromptTexts.scala, the two v2 prompt files, the seven rag test files;
  - repair-17/18/19 and agent-report-14/15/16;
  - the generated test markers.
- That matches the reports exactly. CLAUDE.md, format-scala.sh and verify-tests-ran.sh were not touched after review-report-02. The status list otherwise matches review-report-02.

DOCS ACCURACY
- docs/agents.md:122 is accurate.
- :123 and :126 overstate coverage (finding 1) and misstate the residual (finding 3).
- code-reviewer.md:9 is accurate, apart from not mentioning that brace expansion is unhandled. Once fixed, it should list braces among the refused constructs.

OVER-BLOCK JUDGEMENT
- R2-1: acceptable. The UNSURE join over case/esac was disclosed.
- R3-1: finding 4 is the main practical cost.
- The `.key` heredoc false positive is unchanged.

OVERALL PHASE 11 VERDICT: REQUEST_CHANGES
- Production diff (F1, F2, F7, D1-D3, B1, R2-2): no critical or major finding. Minor R2-3 (ER policy-label reuse) and R2-4 (aws s3 sync cap) stay recorded for the human.
- Constitutional hook diff: findings 1 and 2 are critical. Finding 2 is pre-existing, but it is a verified bypass of the floor's inspection-only AWS and subagent-commit invariants. The diff should not be ratified as "floor closed" until factory-engineer fixes both and code-reviewer re-reviews.

UNVERIFIED (not findings):
- The cost of NL_AWK's string appends (`out = out x`) on very large inputs. No budget_check runs inside awk. If awk alone ran past the 30 s hook timeout, what Claude Code then does is unverified (agent-report-15 has the same assumption).
- Whether a permission prompt fires for subagent Bash calls that match no allow rule (the mitigation claimed in finding 2).

ASSUMPTIONS:
- GNU bash defaults (braceexpand on in non-interactive shells), and GNU awk, sed and grep semantics.
- The archived test-hooks, validator and `sbt check` outputs are accurate.

RISKS:
- Until finding 1 is fixed, the reviewer floor is not enforced against brace-expanded options, including on settings-allowlisted git log and git diff, where no prompt fires.
- Both disclosed residuals in :123 are keyword-forming bypasses of the class R3-1 rated critical.

MANUAL ACTION REQUIRED:
- Human architect: do not ratify the hook diff yet. Decide whether the pre-existing finding 2 must be fixed in Phase 11 or can be deferred with a recorded acceptance.
- Record decisions on R2-3 and R2-4.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE:
- The orchestrator routes findings 1-5 to factory-engineer.
- code-reviewer re-reviews the hook diff after the repair.
- The production diff (including R2-2) can move to the human gate.
```
