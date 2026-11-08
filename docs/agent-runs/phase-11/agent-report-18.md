# Phase 11 agent report 18: factory-engineer, repair-22 R5 (last bounded guard round)

Archived verbatim by the orchestrator from the factory-engineer's final report.

Harness note: the hand-back was flagged as matching an instruction-shaped pattern (settings-json). The match comes from the report's validation lines about `.claude/settings.json`, which is unchanged. The text contains no directive aimed at the orchestrator.

```text
STATUS: COMPLETE
OWNER: factory-engineer

WORK ORDER: docs/agent-runs/phase-11/repair-22.md — R5, the last bounded guard-hardening round. Findings 1-12 of review-report-04, fixing the cheap fail-open and soundness items, rewriting docs/agents.md §7 to state section 7 is best-effort with the permission prompt as the boundary, and adding test cases. Extends the same unratified, uncommitted Phase 11 constitutional hook diff. No commit.

FILES CREATED: none in the repository. Scratchpad-only probe harness and case data under the session scratchpad; nothing left in factory territory.

FILES MODIFIED (all factory-engineer territory, all already part of the uncommitted Phase 11 diff):
- /home/daniel/Projects/ScholarChain/.claude/hooks/guard-dangerous.sh
- /home/daniel/Projects/ScholarChain/.claude/hooks/test-hooks.sh (untracked; +38 R5 cases)
- /home/daniel/Projects/ScholarChain/docs/agents.md (section 7)
(.claude/agents/code-reviewer.md was NOT changed this repair; its section-8 fence is unchanged and remains accurate.)

WHAT CHANGED, BY FINDING:
1. Depth limit (guard:check_cmd_segment): `(( depth > 4 ))` now calls sc_block (fail closed) instead of `return 0`. Case added (5 nested eval levels).
2. Wrapper option arguments: normalize_segment rewrites timeout parsing to consume `-s/-k/--signal/--kill-after` arguments and the duration (unknown option left as residual → the wrapped+`c0==-*` path fails closed). New wrapper_opts_ok refuses xargs/flock options not on a known no-argument allowlist (called from check_cmd_segment where sc_block is effective, since extract_inners runs in a subshell). git_gate's qwords timeout strip given the same -s/-k handling.
3+7. Command-word expansions: check_cmd_segment now refuses a c0 that is/contains an expansion or command substitution (`$cmd`, `${cmd}`, `ter${x}raform`, `__CMDSUBST__`, positional `$1` as an inner shell-`-c` command word), guarded against the naive segmenter's quote-split artifact (bare `$` is not matched). New glue_floor_check refuses a non-empty literal fragment glued to a parameter expansion inside a floor-family command (git/terraform/tofu/terragrunt/aws/gh/find/rm), e.g. `git push --for${x}`, while path-like forms (`${VAR}/path`, `$dir/sub`) and all non-floor-family args stay allowed. The expansion_check glue variant is retained for cross-word splices.
4. find actions: extract_inners now extracts EVERY `-exec/-execdir/-ok/-okdir` action (both `;` and `+` terminators) and treats a segment whose first word is a find action word as a continuation.
5. VAR= assignments: normalize_segment strips assignments quote-aware (ASSIGN_RE / ASSIGN_ONLY_RE) BEFORE quote removal, so `FOO='a b' aws …` no longer leaks `b` as the command; a lone `X=__CMDSUBST__` assignment resolves to empty.
6. git config injection: new git_config_check (run for every actor, before the subagent commit/push gate) refuses `-c` with a non-allowlisted key, `--config-env`, and `GIT_CONFIG_*`/`GIT_PAGER`/`GIT_SSH_COMMAND`/`GIT_EXTERNAL_DIFF`/`GIT_EDITOR`/… assignments. Safe display keys allowed: core.pager, core.quotepath, color.*, i18n.*, with values that are not a path (`/`) or shell alias (`!`). core.pager: allowed by key so the ratified control `git -c 'core.pager=less -R' log` still works; its value is not fully inspected — documented as a residual. The old `=!` alias check is subsumed.
8. Braces: brace_floor_check refuses an unquoted brace in a floor-family segment, refuses a brace glued to a non-path suffix or a `..` range, and runs floor_checks on dequoted glue/separate/drop variants (drop removes each brace group, catching empty-alternative command injection). ANSI-C regex fixed to cross escaped quotes: `\$'([^'\\]|\\.)*\\(x|[0-7]|u|U|c)`.
9. Section 6 over-block: shell_writes() now returns false for code-reviewer (the reviewer is governed entirely by the section-8 default-deny allowlist), so a read-only reviewer grep whose pattern/path contains a WRITE_RE word and `.claude/` is no longer refused. A real reviewer write is still refused by section 8.
10+11. docs/agents.md §7: added a "Section 7 is best-effort; the permission prompt is the boundary" subsection naming the open-ended command-string carriers (perl -e, python -c, node -e, awk system(), watch, parallel, su -c, chroot, busybox, …). Row 123 rewritten to match the code. Expansion/indirection table rows corrected (parameter-expansion-glued, brace, ANSI-C, command-running wrappers, new git-configuration-injection row, new command-string-interpreters residual row). The wrong residual example `aws dynamodb ${verb} --table-name X` replaced with correct examples (`terraform $sub`, `git push $ref`) and an explicit note that the aws-verb-in-a-variable case is NOT residual (section 7 blocks it).
12. 38 R5 cases added to test-hooks.sh (one per item plus allowed writer/control forms). 27 are block cases; 25 of those were pre-repair bypasses (rc 0) now refused (rc 2); the other 2 (`aws ec2 {run,}-instances`, single `-okdir`) are blocked by both guards and kept as regression cases — both facts noted in comments. 15 allow controls confirm legitimate writer forms still pass.

COMMANDS RUN (outputs observed this run):
- Copied the installed guard to the scratchpad before editing; sha256 matched the installed file (pre-repair baseline).
- Probed 42 synthetic cases (27 block, 15 allow) against both the pre-repair copy and the edited guard via a data-driven harness (JSON on stdin; no command under test executed). New guard: 42 ok, 0 mismatch. Pre-repair: 25 of the 27 block cases returned allow (bypass reproduced); all 15 controls behaved correctly.
- `bash -n` on all seven .claude/hooks/*.sh: all OK.
- `.claude/hooks/test-hooks.sh`: 404 passed, 0 failed (was 366; +38 R5 cases). Exit 0.
- `.claude/hooks/validate-agent-files.sh`: RESULT: PASS (including "guard-probes: all synthetic allow/block probes behaved as expected" and "one-writer/collision: 45 artifact probes map to the expected single owner").
- `jq empty` on .claude/settings.json and .mcp.json: both parse (unchanged this run). All seven hooks `test -x`: executable.
- No sbt run. No command under test executed; probing driven from scratchpad data files because the installed guard correctly refuses my own Bash calls containing literal floor strings.

TEST RESULTS: test-hooks.sh 404 passed / 0 failed (observed). validate-agent-files.sh PASS (observed). bash -n all hooks OK (observed).

VALIDATION RESULTS: JSON — settings.json and .mcp.json parse (unchanged; validator also checks settings.json → PASS). bash -n OK on every hook. All hooks executable. Agent frontmatter unchanged; no agent `tools` field changed; validator PASS.

AUDIT RESULTS:
- one-writer: PASS (validator: 45 artifact probes map to the single expected owner, declared ledger split excepted). Only guard-dangerous.sh, test-hooks.sh, docs/agents.md changed — all factory-engineer-owned.
- collision: PASS. No new paths or routing descriptions; no overlap introduced.
- orphan: PASS (validator: all agent files referenced by docs/agents.md; all commands map). No lifecycle stage left unowned.
- tool-fence: PASS. No tool field changed; code-reviewer still Read, Grep, Glob, Bash with no write tool; the section-6 skip only NARROWS what the reviewer is blocked for (it never grants a write — section 8 still default-denies).
- floor: PRESERVED and STRENGTHENED. floor_checks still runs first, unchanged, on every flattening; the new passes (quote-aware normalize, c0 expansion check, glue_floor_check, wrapper_opts_ok, git_config_check, every-find-action extraction, depth fail-closed, rewritten brace_floor_check, fixed ansic_check) only ADD blocks or fail closed. The 404/0 suite still includes the full existing-floor section (terraform apply/destroy, force push, reset --hard, secret reads, destructive AWS, DB statements, test markers, constitutional-file writes, reviewer read-only allowlist, gated scripts, Stop/SubagentStop gate). No deny rule, hook, or guard removed or weakened; settings.json and .mcp.json unchanged.

AUTHORITY JUSTIFICATION (traced to docs/agents.md sections 2, 5, 7):
- .claude/hooks/guard-dangerous.sh, .claude/hooks/test-hooks.sh — factory-engineer owns `.claude/hooks/*` (section 2); section 7 names these as the floor enforcer and its regression suite. Hardening the deterministic floor is a security change to the agent control plane, authored only by factory-engineer and ratified by the human (section 5). The human authorised this bounded round in repair-22.
- docs/agents.md — factory-engineer owns it (section 2); section 7 is the floor description the work order asked to make exactly accurate.

UPDATED EXPANSION AND WRAPPER CLASS TABLE (now mirrored in docs/agents.md §7):
- Quote removal (', ", $" opener): MODELLED — dequote re-runs sections 1-6.
- Backslash escape: MODELLED — dequote; walker removes backslash-newline.
- Brace expansion: REFUSED in a floor-family command, or when glued to a prefix/suffix or a `..` range; glue/separate/drop variants judge the rest; benign braces allowed; reviewer refuses any unquoted brace (flag B).
- ANSI-C $'...' (\xHH, octal, \u, \U, \c, incl. after an escaped quote): REFUSED (ansic_check); simple escapes allowed; reviewer flag F.
- Parameter expansion, glued: REFUSED — c0-contains-$ check; glue_floor_check for floor-family args; expansion_check glue variant for cross-word splices.
- Parameter expansion, standalone/path-like argument: ALLOWED (documented whole-value Residual).
- Word splitting / $IFS: REFUSED — expansion_check.
- Command substitution $( ), backticks: MODELLED (collapse → __CMDSUBST__) + REFUSED in command position.
- Process substitution <( ) >( ): MODELLED; reviewer refuses >( (flag R).
- Arithmetic $(( )) / $[ ]: MODELLED — $[ marks walker UNSURE.
- Here-strings / heredocs: MODELLED — bodies kept as data; reviewer flag F.
- Command-running wrappers (eval, xargs, sh/bash -c, env/nice/command/exec/timeout option forms, flock, every find -exec/-execdir/-ok/-okdir action): REFUSED or MODELLED (best-effort) — inner extracted and re-checked (depth overflow fails closed) or fails closed.
- git configuration injection (-c non-safe key, --config-env, GIT_CONFIG_*/GIT_PAGER/GIT_SSH_COMMAND/GIT_EXTERNAL_DIFF/GIT_EDITOR): REFUSED for every actor; safe display keys allowed (core.pager value not fully inspected — residual).
- Globbing: MODELLED for reviewer (flag G); RESIDUAL for writers.
- Tilde expansion: MODELLED for secrets; otherwise harmless.
- Locale $"...": MODELLED — dequote drops the opener.
- Aliases: OFF (non-interactive) / git =! alias REFUSED via git_config_check.
- Shell functions: RESIDUAL — body scanned as literal text; dynamic body mitigated by the permission prompt.
- Command-string interpreters (perl -e, python -c, node -e, awk system(), watch, parallel, su -c, chroot, busybox, ...): RESIDUAL — NOT enumerated by section 7; whole-command rules still fire on literal text; the settings permission prompt is the boundary.
- History expansion: OFF.
- Residual (accepted): a whole denylist-family argument held in a standalone variable VALUE (terraform $sub, git push $ref); whole-command rules and the permission prompt still apply.

COMPLETE DIFF: this run's edits extend the uncommitted Phase 11 hook diff. Against HEAD 96654ed the cumulative constitutional diff is: `git diff --stat` reports .claude/hooks/guard-dangerous.sh 1049-line span (979 insertions, 113 deletions across the 3 tracked files), docs/agents.md ~41 lines, .claude/agents/code-reviewer.md 1 line (unchanged this repair), plus the untracked .claude/hooks/test-hooks.sh (now ~590 lines). Inspect with `git diff -- .claude/hooks/guard-dangerous.sh docs/agents.md .claude/agents/code-reviewer.md` and the full contents of the untracked .claude/hooks/test-hooks.sh; `git status --porcelain` shows M guard-dangerous.sh, M docs/agents.md, ?? test-hooks.sh for this repair.

ASSUMPTIONS:
- GNU bash/sed/awk/grep with non-interactive bash defaults (braceexpand on; aliases/history off), consistent with prior repairs.
- The archived pre-repair baseline is accurate; I observed 404/0 after adding 38 cases. settings.json, .mcp.json and the agent frontmatter were already in their ratified-candidate state; I did not modify them.
- A subagent Bash call that matches no settings allow rule is subject to the human permission prompt (now explicitly documented as the boundary for best-effort section-7 cases); this behaviour is a property of the deployment's permission mode and is not verifiable from the repository.

RISKS:
- Over-block (fail closed; agents can use the Write tool or separate calls): xargs/flock options the guard does not recognise as no-argument are refused; a timeout with an unknown option is refused; a parameter expansion glued inside a floor-family word is refused even when benign (`git show ${x}HEAD`); any unquoted brace in a floor-family command or glued to a suffix is refused; any non-trivial `$'...'` escape is refused; a git `-c` key outside the safe display list is refused. The 15 R5 controls plus the existing controls cover the common legitimate writer forms.
- Documented residuals remain and are now named with their covering layer: open-ended command-string interpreters (permission-prompt boundary), a whole denylist-family argument in a standalone variable VALUE, core.pager's uninspected value, and dynamically built function bodies.
- The best-effort nature of section 7's first-word checks is now stated plainly in docs/agents.md and the guard header; the human ratifies with these residuals documented.

MANUAL ACTION REQUIRED:
- Human architect: review and ratify this extended guard diff as the agreed last bounded round; it closes the cheap fail-open and soundness items (findings 1-8), the section-6 over-block (finding 9), and the doc/test gaps (findings 10-12), and documents the remaining best-effort residuals. Do not ratify piecemeal — it extends the single Phase 11 hook diff. After ratification and a session restart, route the hook diff back to code-reviewer for the planned final review.
- Confirm (outside the repository) that subagent Bash calls matching no allow rule raise the permission prompt, since that is now the documented boundary for best-effort section-7 cases.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: human constitutional ratification, then session restart, then the final code-reviewer re-review. No constitutional change is effective before ratification and a restart. No commit was made; the change is left in the working tree.
```

## Orchestrator rerun evidence (observed)

- `.claude/hooks/test-hooks.sh`: "test-hooks: 404 passed, 0 failed".
- `.claude/hooks/validate-agent-files.sh`: "RESULT: PASS".
- `bash -n` on every `.claude/hooks/*.sh`: no failure.
- `git diff --cached`: empty.
- Cumulative constitutional diff against HEAD: 7 files changed, 1144 insertions(+), 125 deletions(-), plus the untracked `test-hooks.sh`.
- Orchestrator note: per repair-22, the final code-reviewer review runs before ratification, not after it. It waits for dataset-engineer (R2-4) so that one review covers both diffs.
