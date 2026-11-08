# Phase 11 review report 04: code-reviewer, fourth pass (constitutional hook diff after R4)

Archived verbatim by the orchestrator from the code-reviewer's final report.

Harness note: the hand-back was flagged as matching an instruction-shaped pattern (settings-json). The match comes from the report's read-only inspection of `.claude/settings.json` permissions; the text contains no directive aimed at the orchestrator.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: docs/agent-runs/phase-11/repair-21.md. Fourth-pass, read-only adversarial re-review of the constitutional hook diff against HEAD 96654ed, after agent-report-17 (R4-1 to R4-5).
FILES CREATED: none
FILES MODIFIED: none

COMMANDS RUN (all read-only):
- cat of repair-21.md, review-report-03.md and agent-report-17.md.
- Read of guard-dangerous.sh in full (lines 1-992) and test-hooks.sh lines 290-419.
- git diff of docs/agents.md and .claude/agents/code-reviewer.md.
- jq of the settings.json permissions.
- find -newer review-report-03.md, excluding .git and target.
- grep -n of the docs/agents.md table rows.
- Refused once by the guard: a read-only grep of test-hooks.sh. The search pattern contained a word from WRITE_RE (a write-class command name) and the path contained `.claude/`, so section 6 refused it. I did not try a workaround; I used the Read tool instead. This is recorded as minor finding 9.
- I fed no command under test to any shell. Everything below comes from static reading. Findings name the mechanism and the code line, not a runnable input.

TEST RESULTS: not run (the reviewer is read-only). I relied on the archived orchestrator rerun: test-hooks 366/0, validator PASS, bash -n OK.
VALIDATION RESULTS: every finding below was traced through the cited lines. Line numbers refer to the current working tree.

VERDICT: REQUEST_CHANGES
- Critical findings remain in R4-1, R4-2 and the R4-4 relaxation.
- The reviewer's own fence (F3) is closed. The shared floor is not.

FINDINGS (severity | file:line | mechanism | impact | owner)

1. critical | .claude/hooks/guard-dangerous.sh:561 | factory-engineer
   - Mechanism: `(( depth > 4 )) && return 0` fails OPEN. Each extractable wrapper level (eval, a shell -c string, xargs, flock, find -exec) uses one depth. A command nested five wrapper levels deep reaches depth 5 and returns 0 with no checks: no seg_core_checks, no git_gate, no gated_scripts_check.
   - Impact: the section-7-only invariants can be bypassed: AWS inspection-only for mutations outside the AWS_DESTRUCTIVE list, the recursive-rm restriction, and the subagent commit/tag/push gate. The work order requires depth 5 to fail closed; it does not.
   - Missing test: test-hooks.sh has no depth-boundary case.
   - Fix: `sc_block` at depth > 4, and add a case at depth 5.

2. critical | guard-dangerous.sh:252-255 (xargs), :258-261 (flock), :237 (timeout) | factory-engineer
   - Mechanism: the option loops strip only words that start with `-`. They do not consume the separate argument of an option that takes one:
     - xargs: -n, -I, -L, -P, -s, -d, -E, -a;
     - flock: -w, -E. The fixed "drop one word" step then removes the option argument instead of the lock file;
     - timeout: -s SIG and -k DUR break the regex at :237. The segment is then either not stripped (c0=timeout) or stripped to the wrong word.
   - In each case the option argument (or the lock file, or a duration) becomes c0 of the inner command. git_gate's qwords strip (:540-543) has the same blind spot.
   - Impact: the real command never reaches seg_core_checks or git_gate. Same bypass class as finding 1.
   - Fix: when an option is not known to take no argument, fail closed rather than guess.
   - Missing tests: no case for xargs or flock with an option argument.

3. critical | guard-dangerous.sh:256-257 together with :629-630 | factory-engineer
   - Mechanism: a shell -c string takes its positional parameters ($0, $1, "$@") from the extra arguments that follow the string. The extracted inner command can therefore have a positional expansion as its command word.
   - check_cmd_segment never refuses an expansion in command position. Only expansion_check does, and it runs on the outer flattening, where c0 is the shell name.
   - Impact: a command name passed as an extra argument escapes the AWS and git gates.
   - Fix: in check_cmd_segment, refuse an inner c0 that starts with `$` or is __CMDSUBST__. Alternatively, fail closed on a shell -c that has arguments after the string.

4. critical | guard-dangerous.sh:263-266, :304 | factory-engineer
   - Mechanism: only the FIRST -exec/-execdir/-ok/-okdir action is extracted:
     - with a `+` terminator, `${rest%% +*}` drops every later action;
     - with a `;` terminator, the naive segmenter splits, and the next segment starts with the action word itself. That word is neither a wrapper nor `find`, so nothing is extracted.
   - Impact: the command of a second find action is never checked by the AWS gate, the rm gate or the git gate. The reviewer is not affected: section 8 refuses exec actions.
   - Fix: extract every action, and treat a segment whose c0 is a find action word as a find continuation, or fail closed.

5. critical | guard-dangerous.sh:228 and :235 | factory-engineer
   - Mechanism: normalize_segment removes quotes before it strips `VAR=` assignments. An assignment whose quoted value contains a space therefore leaves the second half of the value as c0.
   - The real command (aws directly, or a wrapper) is never identified. NSEG_WRAPPED stays 0, so the option-form refusal does not fire either. git_gate's qwords path handles quoting and still catches a direct git; the AWS and rm gates and wrapper extraction do not.
   - This is the work order's "wrapper reached after `VAR=` assignments" case. It is pre-existing for the AWS gate, but it defeats the R4-2 closure claim.
   - Fix: strip assignments with a quote-aware splitter (qwords) before removing quotes.

6. critical (subagent gate) | guard-dangerous.sh:530-531 | factory-engineer
   - Mechanism: the alias refusal matches the raw segment and needs `=` directly followed by `!`.
     - A quote or a backslash between `=` and `!` is removed by the shell but not by this regex, so the alias is not seen.
     - The check runs only when AGENT_ID is set, so the orchestrator is never covered.
     - Other configuration that runs a command is not covered at all: a forced pager, an external diff driver, fsmonitor, an ssh command, the `--config-env` form, and GIT_CONFIG_COUNT/KEY/VALUE assignments.
   - Impact:
     - a command defined in a git alias reaches neither the AWS gate nor the git gate;
     - agents.md:123 and :153 state that this case is refused.
   - Fix: test the dequoted words; refuse any git config injection (`-c`, `--config-env`, GIT_CONFIG_*) for agents, or allow only a short list of safe keys.

7. critical (R4-4 regression of R3-1) | guard-dangerous.sh:619-620 | factory-engineer
   - Mechanism: the GLUE variant replaces each expansion with the empty string. It therefore catches a splice only when the variable is empty, which is padding an attacker does not need.
     - When the variable holds the missing fragment, the glue variant still sees a partial keyword. This covers a literal fragment glued to a variable and two variables glued together.
     - The c0 check at :630 refuses only a command word that STARTS with `$`. A command word with a literal prefix and a glued variable passes.
   - The pre-R4 regex, described in review-report-03 finding 4, refused any word character glued in front of `$`, which covered these forms. This relaxation therefore reopened the R3-1 class for terraform, git push flags and reset.
   - Fix:
     - refuse a c0 that contains `$` or __CMDSUBST__ anywhere;
     - limit the glued-variable relaxation to words whose literal neighbours cannot be part of a floor keyword, or apply it only to arguments of commands that are not in a floor family (git, terraform/tofu/terragrunt, aws, gh, find, rm);
     - add block cases for the non-empty-fragment form.

8. critical (R4-1 not closed) | guard-dangerous.sh:648-653 (brace), :663 (ANSI-C) | factory-engineer
   - Brace expansion: bash expands prefix{A,B}suffix into separate words, prefixAsuffix and prefixBsuffix.
     - GLUE produces prefixABsuffix and SEPARATE produces separate fragments. Neither produces prefixAsuffix when both alternatives are non-empty word characters, so a keyword or flag that needs the prefix or suffix escapes both variants.
     - A `{x..y}` sequence produces intermediate characters that appear nowhere in the text, so neither variant can rebuild them.
     - The variants are built from the quote-preserving text and are not dequoted. A brace combined with a quote splice therefore still contains quote characters when floor_checks runs.
     - Nested braces are detected through the innermost pair, but have the same flaw.
     - An escaped brace is a harmless over-block.
   - ANSI-C escapes: in the regex, `[^']*` stops at the quote inside an escaped single quote within `$'...'`. Any hex or octal escape after that point is not matched. dequote then drops the backslash, so the keyword stays hidden.
     - The escape forms the regex lists cover everything that can produce a letter or a hyphen in bash (\x, octal, \u, \U; \c only produces control characters). The only gap is the escaped-quote crossing.
   - Fix:
     - refuse any unquoted brace expansion whose segment has a floor-family c0 or contains a floor-family word;
     - otherwise expand braces properly, or refuse `..` sequences and alternatives that are glued to a prefix or suffix, and dequote the variants;
     - for ANSI-C, match `\$'([^'\\]|\\.)*\\(x|[0-7]|u|U|c)`.
   - Missing tests for each form.

9. minor (over-block) | guard-dangerous.sh:442 and :423 | factory-engineer
   - Section 6 applies to the reviewer as well. A read-only grep whose pattern contains a WRITE_RE word and whose path contains `.claude/` is refused. This happened in this session. It fails closed, and the Read tool works.

10. minor (R4-3 not fully closed) | docs/agents.md:123 and :160 | factory-engineer
   - The residual example `aws dynamodb ${verb} --table-name X` is blocked, because section 7 sees op=`${verb}`, which is not a read-only verb (:396-399). This is the same inaccuracy R4-3 reported.

11. major (docs claim) | docs/agents.md:123, :144, :146, :153 | factory-engineer
   - These rows state "Refused" or "extracted and re-checked or fails closed" for brace expansion, glued parameters and wrappers. Findings 1-8 show these claims are not true. The human would be ratifying coverage that does not exist.
   - .claude/agents/code-reviewer.md:9 is accurate.

12. major (tests) | .claude/hooks/test-hooks.sh:319-385 | factory-engineer
   - The R4 cases are genuine: each would fail against the pre-repair guard, consistent with the reported rc 0 to rc 2 flips.
   - There is no case for the depth limit, option arguments, positional parameters in a shell -c string, a second find action, a quoted alias, a non-empty glued fragment, a brace prefix or suffix, a brace sequence, or the escaped-quote crossing in ANSI-C.

CLOSURE STATUS
- R4-1 (brace expansion and ANSI-C): NOT CLOSED. See finding 8. The reviewer side is CLOSED: flag B at :785 catches any unquoted brace, an escaped brace is correctly treated as literal (:742), and `$'` sets flag F.
- R4-2 (wrappers): NOT CLOSED. See findings 1-6.
  - Closed: the command/builtin+eval case (normalize strips the wrapper, then eval is extracted), the plain option forms of env, nice, command, exec and ionice, and the simple eval, shell -c, xargs and find cases.
  - Wrappers that are not extracted: timeout with -s/-k, watch, parallel, su/runuser -c, chroot, unshare, nsenter, strace, busybox, and interpreters that take a command string (awk system(), perl -e, python -c, node -e). WRITE_RE checks these only for protected paths. This class is open-ended; a wrapper denylist cannot close it.
- R4-3: PARTIAL. The guard comment and the prose are corrected, but the table repeats the wrong example (finding 10).
- R4-4: the over-block is removed, but the relaxation REOPENED R3-1 for non-empty glued fragments (finding 7).
- R4-5: CLOSED as scoped. Line 305 is exercised only through the glue variant.
- Additive check: brace_floor_check, ansic_check, the glue variant and wrapper extraction only call floor_checks or sc_block, so they only add blocks. The single non-additive change is the R4-4 regex removal (finding 7). Compared with HEAD, every change still only adds blocks.
- Nit (no impact found): floor_checks overwrites the global FLAT, so the skip test at :696 compares against the last variant text rather than the original FLAT.
- 20 s budget: CLOSED as fail-closed.
  - budget_check runs in every check_cmd_segment call, in every floor_checks segment loop and in the expansion loop.
  - The extra variants add at most about 4 floor_checks per flattening.
  - awk is still unbounded (carried as UNVERIFIED).

SCOPE 2
- F3 (the reviewer's read-only fence): CLOSED, by static analysis.
  - Section 8 allowlists the command word, so eval, xargs, shells, env assignments and every wrapper except time/timeout are refused.
  - git global options other than -C, -P and --no-pager are refused, which blocks git config injection.
  - Flag B (unquoted braces), F (`$'`, heredocs, backticks, `${`), X (expansions), G (leading globs) and N (control characters) are all refused. find exec actions are refused. Per-command argument checks cover sort, uniq, tree, sed, rg, file, date and printf.
- Shared floor: NOT CLOSED (findings 1-8).
  - The section-7 invariants (AWS inspection-only, recursive rm, the subagent git gate) rest on first-word heuristics that wrappers and interpreters can always get around.
  - The whole-command literal rules (terraform, force push, reset --hard, destructive AWS verbs, secrets) hold unless a keyword is spliced (findings 7 and 8).
- Residual acceptability: the documented residuals, if their descriptions were accurate, are acceptable for ratification only if the permission prompt really covers unlisted commands. The settings allow list contains no wrapper or interpreter, and git commit/push/tag are under "ask".
  - UNVERIFIED: whether subagent Bash calls that match no allow rule raise a human prompt in this deployment's permission mode. This cannot be confirmed from the repository.
  - UNVERIFIED: whether Claude Code's prefix allow rules (for example `git log:*`) treat compound commands segment by segment.
- Recommendation to the human:
  - The diff is strictly stronger than HEAD and could be ratified as best-effort hardening.
  - Before that: correct the docs claims (finding 11). At minimum also fix the cheap fail-open and soundness items: finding 1, the c0 part of findings 3 and 7, the quote-aware assignment strip (finding 5), dequoted brace variants (finding 8) and the ANSI-C regex (finding 8).
  - State explicitly that section 7 is best-effort and the permission prompt is the boundary.

SCOPE 3: CONFIRMED
- Files newer than review-report-03:
  - docs/agents.md, code-reviewer.md, guard-dangerous.sh, test-hooks.sh;
  - repair-20, agent-report-17, repair-21.
- No production files changed after review-report-03, and the test markers were not touched.

OVERALL PHASE 11 VERDICT: REQUEST_CHANGES
- Production diff: approved in review-report-03, and unchanged since. Minor R2-3 (ER policy-label reuse) and R2-4 (aws s3 sync cap) stay recorded for the human.
- Constitutional hook diff: critical findings 1-8 and major findings 11-12. As the work order directs, this goes to the human, who decides between more hardening and ratifying with corrected, honestly scoped residuals.

UNVERIFIED (not findings):
- Whether the permission prompt fires for subagent Bash calls.
- How the allow-prefix rules handle compound commands.
- Whether awk running past the 30 s hook timeout makes the hook fail open or closed.

ASSUMPTIONS:
- GNU bash non-interactive defaults: braceexpand on, aliases and history off.
- GNU sed, grep and awk.
- The archived 366/0 and PASS outputs are accurate.

RISKS:
- Until findings 1-8 are fixed, the AWS inspection-only invariant, the recursive-rm restriction and the subagent git gate are not deterministic.
- The terraform, force-push and reset keyword rules can be bypassed by splicing in a non-empty fragment or brace alternative.

MANUAL ACTION REQUIRED:
- Human architect: choose between more hardening and ratification with corrected residual documentation.
- Confirm how permission prompts behave for subagents.
- Record decisions on R2-3 and R2-4.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: the orchestrator escalates to the human. If hardening is chosen, findings 1-12 are routed to factory-engineer and code-reviewer re-reviews.
```

## Orchestrator note

- Per repair-21, this round escalates to the human.
- The production diff has been approved since review-report-03.
- The reviewer's own fence (F3) is closed.
- The shared floor's command-word heuristics in section 7 cannot be fully closed by a denylist. The reviewer itself calls that class open-ended.
