# Phase 11 review report 06: code-reviewer, narrow check of R6 (N1–N9 plus the reserved-word extra) and N10

Archived verbatim by the orchestrator from the code-reviewer's final report.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: docs/agent-runs/phase-11/repair-25.md. A narrow, read-only check of R6 (N1–N9 plus the reserved-word extra, agent-report-21) and N10 (agent-report-20), checked against review-report-05.
FILES CREATED: none
FILES MODIFIED: none
COMMANDS RUN (all read-only; no command under test was given to a shell):
- Read: repair-24, repair-25, review-report-05, agent-report-20, agent-report-21; guard-dangerous.sh lines 1-1137; test-hooks.sh lines 320-559; fetch-openalex.sh lines 1-40 and 96-238.
- diff of scratchpad/guard-before.sh (the pre-R6 copy) against the current guard. That diff is the basis of the regression analysis.
- diff of scratchpad/old1/datasets/scripts/fetch-openalex.sh against the current file. This copy predates R2-4, so the N10-only change cannot be separated out.
- grep and sed -n on docs/agents.md §7, test-hooks.sh, common.sh, README.md and dataset-manifest.yaml.
- jq of the settings.json allow list.
- grep of /usr/share/doc/git/RelNotes for `attr-source`.
- find -newer review-report-05.md, excluding .git and target.
TEST RESULTS: not run (the reviewer is read-only). I relied on the archived orchestrator reruns: test-hooks 491/0, validator PASS, validate-datasets OK, `sbt check` exit 0.
VALIDATION RESULTS: every finding below was traced through the cited lines of the working tree. The two regressions were also checked against the pre-R6 code in scratchpad/guard-before.sh.

VERDICT: REQUEST_CHANGES. R6 introduces two regressions; under the work order's scale a regression is critical. There are also three major coverage gaps that docs §7 describes as covered. N10 alone would be APPROVE.

FINDINGS (severity | file:line | mechanism | impact | owner)

N11. critical (regression) | .claude/hooks/guard-dangerous.sh:366, :802-812, :882-888, :373 | factory-engineer
- Mechanism: the rewritten shell branch of extract_inners finds the LEFTMOST word shaped like a c-bundle (`-[A-Za-z]*c[A-Za-z]*`) and treats everything after it as the inner command.
- The case that regressed has two parts:
  - an earlier multi-letter c-bundle, or an option argument that happens to look like one (for example the argument of `--rcfile`);
  - followed later by a standalone `-c` and its string.
- With that input, the inner text starts with `-c`. The inner check_cmd_segment then sees an option-led command word. The rm, aws and git gates never match it, and extract_inners (:373) only looks for find actions. So the real string is never checked.
- The pre-R6 regex matched the leftmost standalone `-c` and therefore checked the real string. In guard-before.sh, rm -rf modules wrapped this way is refused; the current guard allows it.
- Impact:
  - Section 7 is bypassed for every writer actor: recursive rm, AWS inspection-only (non-destructive mutating verbs) and the subagent git gate.
  - Sections 1-6 still fire on the literal text.
  - The permission prompt should fire, because no allow rule starts with a shell.
- Fix: after the c-bundle, fail closed if the next word starts with `-` or `+`, or if a second c-bundle appears. Add cases.

N12. major (N2(b) and N2(f) PARTIAL; false docs claim) | guard-dangerous.sh:366, :885-887; docs/agents.md:123, :192 | factory-engineer
- Mechanism: the same extraction accepts any word after the bundle as the "command string", including `--`, `-x` and `+x`. bash keeps parsing options after `-c`, so the real string comes later. This exists in both guards.
  - (a) Inline: the extracted inner starts with the option word, so the real string is never checked.
  - (b) From input: xargs running a shell with `-c --` passes the `SCB_AFTER > 0` test at :887. xargs then supplies the command string from stdin, and xargs parses quoted input, so a whole command line arrives as one argument.
- Impact:
  - docs :123 and :192 say that a shell `-c` whose command would come from input is refused, and that shell strings are extracted and re-checked. Both claims are false for these forms.
  - Section 7 is bypassed (same scope as N11). The prompt still applies.
  - No case covers it.

N13. critical (regression from the N7 change) | guard-dangerous.sh:702-713 (skip list :710; `sub=$w ... gitseen=0` at :712); related :413; docs/agents.md:123, :145 | factory-engineer
- Mechanism: git_config_check now stops the `-c` / `--config-env` / `--exec-path` scan at the first non-option word.
  - It skips the argument only for `-C`, `--git-dir`, `--work-tree`, `--namespace` and `--super-prefix`.
  - A global option that takes a SEPARATE argument and is not on that list makes its argument the "subcommand". From upstream git.c, `--attr-source <tree>` (git 2.41+, present in local RelNotes) and `--shallow-file <file>` both behave this way.
  - A non-allowlisted global `-c` after that argument (an alias with `!`, core.sshCommand, ...) is then not refused.
- The pre-R6 code (guard-before.sh:614-633) checked every `-c` after `git` and refused it.
- Impact:
  - Inline git config and command injection, for every actor. This is outside residual 4, which says a global `-c` is refused.
  - The prompt still fires, because the form matches no allow rule.
  - The separate-argument form is from git source knowledge; I did not run it here.
- Pre-existing and related: git_subcommand (:413) mis-locates the subcommand in the same way, so the subagent commit/push gate is missed. That code is unchanged from before R6.
- Fix: add `--attr-source` and `--shallow-file` to both skip lists, or fail closed on any unknown long global option written without `=`. Add a case.

N14. major (N3 and N5 PARTIAL; docs row "Leading assignments: Modelled") | guard-dangerous.sh:258-260, :306-307, :698, :745; docs/agents.md:123, :181 | factory-engineer
- Mechanism: ASSIGN_RE, ASSIGN_ONLY_RE and git_gate's strip pattern (:745) accept only `NAME=`. bash also accepts `NAME+=value` as a leading assignment.
  - A `+=` prefix is therefore not stripped. It becomes c0 and hides the real command from the rm, aws and subagent git gates.
  - git_config_check's patterns `GIT_EXEC_PATH=*`, `GIT_PAGER=*`, `GIT_SSH_COMMAND=*`, `GIT_EXTERNAL_DIFF=*`, `GIT_EDITOR=*` and similar do not match the `+=` form. `GIT_CONFIG*=*` does.
  - For GIT_EXEC_PATH, which is new in R6, the N5 refusal is bypassed. For the others the gap existed before.
- Impact: section 7 bypass and git command injection through the environment. The prompt still applies. No case covers it.
- Fix: allow `\+?=` in the three assignment patterns and the GIT_* patterns.

N15. major (reserved-word extra PARTIAL; docs row "Reserved words: Modelled") | guard-dangerous.sh:264, :311, :745; docs/agents.md:123, :182 | factory-engineer
- Mechanism: for the form with a NAME, coproc followed by a NAME and then a brace group, only `coproc` is stripped. The NAME becomes c0, so the first command in the group is never checked, either by normalize_segment or by git_gate's word loop.
- The body has no comma or `..`, so no brace rule fires.
- The only test case is `coproc` without a name (test-hooks.sh:547).
- Fix: after `coproc`, also drop a NAME that is followed by `{`. Add a case.

N16. minor (docs precision) | guard-dangerous.sh:1003-1004; docs/agents.md:123, :154 | factory-engineer
- The fork-free prefilter skips the family rule when a floor word is formed only by removing `$'` or `$"` in the middle of a word. Docs say such a segment is "refused outright".
- This is harmless: in command position the c0-expansion check (:840-844) refuses it, and the dequoted variants re-run sections 1-6. Only the wording is inaccurate.

Outside the narrow scope (not a regression, not counted in the verdict; reported because it was verified in passing):
- major, pre-existing | guard-dangerous.sh:621 | factory-engineer
- The recursive-rm allowlist regex accepts a generated-directory name followed by `/..`, so a `target/..`-style path deletes outside build output.
- It is not in the residuals table. Accept it as a residual or route it.

CLOSURE TABLE
| # | Status | Evidence (guard lines) | Case in test-hooks.sh | Regression? |
|---|---|---|---|---|
| N1 | CLOSED | cmdword_norm :269-276; is_floor_family used at :282, :788 and :1008-1011; QSPAN replaces spans with Q (:988, :994); prefix glue :990, :1016 | :451-461 | No |
| N2(a) | CLOSED | :317-320, :357, :500, :609, :738 | :466-471 | No |
| N2(b) | PARTIAL | :366, :802-812, :885-887 | :473-477 | YES (N11); gap N12 |
| N2(c) | CLOSED | :370, :873-880 | :479-483 | No |
| N2(d) | CLOSED | :332-335, :755, :825 | :485-488 | No |
| N2(e) | CLOSED | :373, :381, :848-853 | :490-493, :548 | No |
| N2(f) | PARTIAL | :861-868 closes the bare-wrapper case; the `-c --` input form is open (N12) | :495-500 | No |
| N3 | PARTIAL | ASSIGN_VAL :258; walker placeholders :154-187; trigger :1059. `+=` is open (N14) | :502-511 | No |
| N4(a) | CLOSED | :893-900 | :513-516 | No |
| N4(b)/(c) | CLOSED (docs) | Residuals 2 and 3 match the settings.json allow list | n/a | n/a |
| N5 | PARTIAL | :698, :707-709. `GIT_EXEC_PATH+=` is open (N14) | :518-523 | No |
| N6 | CLOSED | Every item listed in review-report-05 has a case | :525-533 | No |
| N7 | CLOSED for the over-block | :702-722 | :535-539 | YES (N13) |
| N8 | CLOSED | Per-segment family rule :996-1015. Quote-, paren- and backtick-split commands are merged again by the walker and collapse passes, so no per-segment loss was found | :463-464 | No (requested removal) |
| N9 | CLOSED (docs) | Comment :664-669; residual 5 | n/a | n/a |
| N10 | CLOSED | See below | validate-datasets | No behaviour change found |
| Extra (reserved words) | PARTIAL | :264, :311-316, :745. The coproc-with-NAME form is open (N15) | :541-550 | No |

Placeholder walker and cmdword_norm (the specific question asked):
- I found no path where either one turns a blocked command into an allowed one.
- The naive FLAT pass is unchanged and always runs (:1054). The placeholder rewrites run only as additional passes (:1059-1071).
- cmdword_norm only adds matches (basename and dequote).
- The extra P_SEMI terminators (:381) only change how find terminators are recognised on the ALT pass.
- Both regressions come from the rewritten extract_inners and git_config_check logic, not from the walker or cmdword_norm.

DOCS §7 CHECK (docs/agents.md:113-193)
- Accurate: rows 122 and 126; residuals 2, 3, 5, 6 and 7; the over-block list; and the class rows for command-word spelling, quoting, escapes, braces (apart from N16), ANSI-C quoting, parameter expansion, $IFS, command and process substitution, heredocs, and bash -n.
- Inaccurate:
  - :123 and :192: shell `-c` strings are not always extracted, and the input form does not always fail closed (N11, N12).
  - :123 and :145: the global `-c` refusal has a gap (N13).
  - :181: leading assignments are not fully modelled (N14).
  - :182: the coproc-with-NAME form is not modelled (N15).
  - :123: the brace "refused outright" wording (N16).

N10 (datasets, wording only)
- The new wording is accurate against fetch-openalex.sh:112-175:
  - a head-object mismatch stops at :132-133, before that object's get, and earlier objects stay;
  - there is one ranged get-object with --if-match for exactly the missing bytes (:148-153);
  - Content-Range, ContentLength and the received byte count are checked after receipt; on a mismatch the chunk, part and etag files are deleted and the run stops (:160-162);
  - there is no client-side byte cap.
- The four places were checked: the header :10-18 and comments :114-116 and :224; common.sh:25-40; README.md:34; manifest :261.
- Behaviour: every code line matches the R2-4 semantics reviewed in review-report-05. There is no pre-N10 snapshot, so the comment-only delta could not be isolated exactly.
- Leftover (non-blocking): the log string at :151 still says "cap"; dataset-engineer left it deliberately.

SCOPE 4: CONFIRMED
- Files newer than review-report-05:
  - guard-dangerous.sh, test-hooks.sh, docs/agents.md;
  - datasets: dataset-manifest.yaml, README.md, fetch-openalex.sh, common.sh;
  - phase-11 evidence: repair-24, repair-25, agent-report-20, agent-report-21;
  - .claude/.last-test-run and .claude/.last-test-attempt.
- Nothing else changed.

OVERALL PHASE 11 VERDICT: REQUEST_CHANGES for the constitutional hook diff. The production and datasets diffs are approved.
- R6 closes N1, N2(a)/(c)/(d)/(e), N4, N6, N8, N9 and N10.
- It introduces two narrow regressions against the pre-R6 guard:
  - N11: a shell with an earlier c-bundle followed by `-c`;
  - N13: a git global `-c` after an unlisted global option that takes a separate argument.
- Both are prompt-backed and cheap to fix (a few lines plus cases), as are N12, N14 and N15.
- As repair-24 directs, the phase now goes to the human gate whatever the verdict.

RESIDUALS THE HUMAN ACCEPTS BY RATIFYING AS-IS
1. Open-ended command-string carriers (docs residual 1).
2. Agent-authored code run by the allow-listed sbt commands and ./scripts/check.sh; covered by code review only (residual 2).
3. Script files and Makefiles (residual 3).
4. Repository-local git config (residual 4).
5. The core.pager value is a shell string that is screened, not parsed (residual 5).
6. A whole family argument held in a standalone variable (residual 6).
7. Shell function bodies built dynamically (residual 7).
8. Not yet documented; accepted only by ratifying as-is:
   - N11/N12: shell `-c` followed by option words, inline or from xargs input;
   - N13: a git global `-c` after an unlisted global option with a separate argument, and the pre-existing subagent-gate mis-location of the subcommand;
   - N14: `+=` leading assignments, including GIT_EXEC_PATH and GIT_PAGER/SSH/EXTERNAL_DIFF/EDITOR;
   - N15: coproc with a NAME and a brace group;
   - the pre-existing `target/..` path in the rm allowlist.
9. The documented over-blocks (docs :152-163).
10. Claude Code permission matching remains UNVERIFIED, so the prompt is an expected backstop, not a proven one.

UNVERIFIED
- That git accepts the separate-argument forms of `--attr-source` and `--shallow-file`. This comes from upstream git.c and was not run here. RelNotes 2.41 confirms that `--attr-source` exists.
- bash option parsing after `-c` (`--`, `-x`) and acceptance of `NAME+=value` as a prefix assignment. These are from bash semantics and were not run.
- That the harness raises the prompt for subagent Bash calls; how harness prefix matching works.
- A live anonymous ranged get-object with --if-match against s3://openalex (carried forward).

ASSUMPTIONS
- GNU bash with non-interactive defaults, GNU xargs, util-linux flock.
- scratchpad/guard-before.sh is the exact pre-R6 guard, as agent-report-21 states.
- The archived reruns are accurate. Line numbers refer to the current working tree.

RISKS
- Until N11 and N13 are fixed, the hook diff is not strictly stronger than the pre-R6 working tree.
- Section 7 remains best-effort.

MANUAL ACTION REQUIRED
- Human architect: choose between ratifying with residual 8 accepted (and the docs corrected), or routing one more small factory-engineer fix for N11-N15 with cases.
- Decide whether the pre-existing rm `..` path is a residual or a fix.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: the orchestrator archives this report as review-report-06.md and presents it at the human gate. Any routed fixes go to factory-engineer (N11-N16 and the rm `..` path).
```

Reviewer note relayed by the orchestrator: the aws-api MCP server reports that it is deprecated, with a migration guide at https://github.com/awslabs/mcp/blob/main/src/aws-api-mcp-server/MIGRATION.md. This concerns `.mcp.json` (factory-engineer); nothing was routed.
