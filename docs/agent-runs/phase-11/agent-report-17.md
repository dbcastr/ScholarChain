# Phase 11 agent report 17: factory-engineer, repair-20 (R4-1 to R4-5, guard fail-closed hardening)

Archived verbatim by the orchestrator from the factory-engineer's final report.

Harness note: the hand-back was flagged as matching an instruction-shaped pattern (settings-json). The match comes from the report's validation lines about `.claude/settings.json`, which is unchanged. The text contains no directive aimed at the orchestrator.

```text
STATUS: COMPLETE
OWNER: factory-engineer
WORK ORDER: docs/agent-runs/phase-11/repair-20.md — findings R4-1 to R4-5 in the guard (brace expansion, ANSI-C escapes, wrapper bypasses, expansion over-block, and the residual-risk doc/test gaps). Extends the same unratified, uncommitted Phase 11 constitutional hook diff. No commit.

FILES CREATED: none (in factory territory). Scratchpad-only working files were used for probing; none left in the repository.

FILES MODIFIED (all factory-engineer territory; all already part of the uncommitted Phase 11 diff):
- /home/daniel/Projects/ScholarChain/.claude/hooks/guard-dangerous.sh
- /home/daniel/Projects/ScholarChain/.claude/hooks/test-hooks.sh (untracked — new in the Phase 11 diff; R4 cases added)
- /home/daniel/Projects/ScholarChain/docs/agents.md (section 7)
- /home/daniel/Projects/ScholarChain/.claude/agents/code-reviewer.md (one line)

WHAT CHANGED, BY FINDING:
- R4-1a brace expansion:
  - Reviewer tokenizer (TOK_AWK): an unquoted `{`/`}` sets a new flag `B`; a `*B*` flag triggers `rv_block`. Quoted braces (inside '…'/"…") are unaffected, so `jq '{…}'` and `find . -name '{a,b}'` stay allowed.
  - Floor side (every actor): new `brace_floor_check` operates on the quote-preserving flattening. It strips quoted spans, detects an unquoted `{…,…}`/`{…..…}`, and if present runs the ordinary `floor_checks` on two resolved variants — a GLUE variant (braces/commas/`..` removed, pieces concatenated → `ter{r,}aform`→`terraform`) and a SEPARATE variant (braces/commas/`..`→spaces, so each alternative becomes its own word → `git push {--force,x}`→`git push --force x`). Brace idioms with no floor family (`mkdir -p a/{b,c}`, `cp f.{scala,java} dst/`) survive both variants and stay allowed.
- R4-1b ANSI-C escapes: new `ansic_check` refuses any `$'…'` containing `\xHH`, octal, `\u`, `\U` or `\c` (fail closed). Simple escapes (`\t`, `\n`, …) stay allowed. `dequote`'s comment corrected (it drops the backslash; `ansic_check` now closes the hole).
- R4-2 wrappers: section 7 refactored. `normalize_segment` now sets `NSEG_WRAPPED` and strips a wider transparent-wrapper set (env, nohup, time, command, exec, nice, ionice, chrt, taskset, setsid, stdbuf, unbuffer, builtin, doas, sudo, timeout). A new `check_cmd_segment` (bounded recursion, depth 4) replaces the inline loop: it fails closed when a stripped wrapper leaves a residual command word starting with `-` (`env -i`, `nice -n 5`, `command -p`, `exec -a`), runs the per-segment checks via factored `seg_core_checks` (AWS inspection-only + recursive-rm) and `git_gate` (subagent commit/push/tag gate, now with the broader wrapper set in its qwords strip, plus a refusal of a `git -c …=!` shell alias) and `gated_scripts_check`, and extracts the inner command from command-running wrappers (`eval`, `xargs`, `sh/bash/zsh/dash/ksh -c`, `find -exec` family, `flock`, `script -c`) via `extract_inners`, re-checking it recursively. The original `check_aws_segment` and `git_subcommand`/`qwords` helpers are unchanged.
- R4-3 (residual doc): the section-7 residual sentence now names the real standalone-variable residual (a terraform subcommand, a git push flag/refspec, a `reset --hard` operand, a find action, a `gh` operation, or a DB statement held in one `$var`); the incorrect "AWS operation name in a variable" example was corrected (that case is in fact blocked by the AWS allowlist).
- R4-4 (over-block): `expansion_check`'s two glued-variable regexes were replaced by the GLUE-and-floor_check approach, so `"${VAR}/path"`, `"${TMPDIR:-/tmp}/x"`, `"$a$b"`, `run-$id` and Scala `s"run-$id"` are allowed again while keyword-forming glues (`ter${x}raform`, `--for${x}ce`) are still blocked. The `$IFS` and command-position checks are unchanged.
- R4-5 (tests): test-hooks.sh:301 (`aws dynamodb ${verb}-table`, already caught by the section-7 AWS allowlist) was replaced by `ter${x}raform apply`, which only `expansion_check`'s glue variant blocks; brace, ANSI-C and wrapper cases were added.

COMMANDS RUN (outputs observed this run):
- Copied the installed guard to the scratchpad before editing; sha256 of the copy matched the installed file (pre-repair baseline).
- Probed 46 synthetic cases against both the pre-repair copy and the edited guard (JSON on stdin; no command under test executed). Every critical new BLOCK case returned rc 0 on the pre-repair guard (bypass reproduced) and rc 2 on the new guard: `ter{r,}aform apply`, `git push {--force,x}`, `git push{,--force}`, `git re{s,}et --hard`, `git {push,x} --force`, reviewer `echo {a,b}` / `sort {-o,x}`, `ter$'\x72'aform`, `sort $'\x2d'o …`, `eval 'git commit'`, `eval 'aws ec2 run-instances'`, `xargs rm -rf modules`, `sh -c`/`bash -c 'aws ec2 run-instances'`, `sh -c 'git commit'`, `env -i`/`nice -n 5`/`command -p`/`exec -a`/`ionice -c2`/`flock … aws ec2 run-instances`, `find … -exec aws ec2 run-instances`, `git -c alias.x=!shellcmd status`. All over-block controls flipped from rc 2 (pre) to rc 0 (new): `"${VAR}/path"`, `"${TMPDIR:-/tmp}/x"`, `"$a$b"`, `run-$id`.
- `bash -n` on all seven .claude/hooks/*.sh: all OK.
- `.claude/hooks/test-hooks.sh`: 366 passed, 0 failed (was 320; +46 R4 cases, line 301 replaced). Suite exit 0.
- `.claude/hooks/validate-agent-files.sh`: RESULT: PASS.
- `jq empty` on .claude/settings.json and .mcp.json: both parse. All seven hooks `test -x`: executable.
- No sbt run. No command under test executed; only synthetic JSON fed to guard copies. Probing was driven from scratchpad data/script files because the installed guard (correctly) refuses my own Bash calls that contain literal floor strings.

TEST RESULTS: test-hooks.sh 366 passed / 0 failed (observed). validate-agent-files.sh PASS (observed). bash -n all hooks OK (observed).

VALIDATION RESULTS: JSON — settings.json and .mcp.json parse (unchanged this run; validator also checks settings.json, PASS). bash -n OK on every hook. All hooks executable. Agent frontmatter unchanged; code-reviewer.md edit is prose only (name/description/tools untouched); validator PASS.

AUDIT RESULTS:
- one-writer: PASS (validator: 45 artifact probes map to the single expected owner, declared ledger split excepted). Only guard-dangerous.sh, test-hooks.sh, docs/agents.md, code-reviewer.md changed — all factory-engineer-owned.
- collision: PASS. No new paths or routing descriptions; no overlap introduced.
- orphan: PASS (validator: all agent files referenced by docs/agents.md; all commands map). No lifecycle stage left unowned.
- tool-fence: PASS. code-reviewer still has `tools: Read, Grep, Glob, Bash` with no write tool; the new brace fence further narrows, never widens, its shell. No tool field changed.
- floor: PRESERVED and STRENGTHENED. `floor_checks` still runs first, unchanged, on every flattening; the new passes (brace_floor_check, ansic_check, the expansion glue variant, and the wrapper extraction) only ADD blocks. The 366/0 suite still includes the full existing-floor section (terraform apply/destroy, force push, reset --hard, secret reads, destructive AWS, DB statements, test markers, constitutional-file writes, reviewer read-only allowlist, gated scripts, Stop/SubagentStop gate). No deny rule, hook, or guard removed or weakened; settings.json unchanged.

AUTHORITY JUSTIFICATION (traced to docs/agents.md sections 2, 5, 7):
- .claude/hooks/guard-dangerous.sh, .claude/hooks/test-hooks.sh — factory-engineer owns `.claude/hooks/*` (section 2); section 7 names these as the floor enforcer and its regression suite. Hardening the deterministic floor is a security change to the agent control plane, authored only by factory-engineer and ratified by the human (section 5 constitutional/security-change rules). The human authorised preparing this diff ("Prepare diff now").
- docs/agents.md — factory-engineer owns it (section 2); section 7 is the floor description the work order asked to correct and extend.
- .claude/agents/code-reviewer.md — factory-engineer owns `.claude/agents/*` (section 2); the edit keeps the reviewer's documented refused-constructs list truthful (braces).

SHELL EXPANSION / INDIRECTION CLASS TABLE (now mirrored verbatim in docs/agents.md section 7):
- Quote removal (', ", $" opener): MODELLED — dequote re-runs sections 1-6; section 7 strips quotes.
- Backslash escape: MODELLED — dequote; walker removes backslash-newline.
- Brace expansion: REFUSED when it forms a floor keyword (glue + separate variants); benign braces allowed; reviewer refuses any unquoted brace (flag B).
- ANSI-C $'…' (\xHH, octal, \u, \U, \c): REFUSED (ansic_check); simple escapes allowed; reviewer refuses all $' (flag F).
- Parameter expansion, glued: REFUSED — expansion_check glue variant.
- Parameter expansion, standalone value: ALLOWED — see Residual.
- Word splitting / $IFS: REFUSED — expansion_check.
- Command substitution $( ), backticks: MODELLED (collapse to __CMDSUBST__) + REFUSED in command position.
- Process substitution <( ) >( ): MODELLED — collapsed; reviewer refuses >( (flag R).
- Arithmetic $(( )) / $[ ]: MODELLED — $[ marks UNSURE; cannot name a command.
- Here-strings / heredocs: MODELLED — walker keeps bodies as data; reviewer refuses heredocs (flag F).
- Command-running wrappers (eval, xargs, sh/bash -c, env/nice/command/exec option forms, flock, find -exec, git -c =!): REFUSED or MODELLED — inner extracted and re-checked, or fail closed.
- Globbing: MODELLED for reviewer (flag G); RESIDUAL for writers (a glob expands only to existing paths, cannot name a floor command not already literal) — no extra layer.
- Tilde expansion: MODELLED for secrets (SECRET_RE); otherwise harmless.
- Locale $"…": MODELLED — dequote drops the opener; content checked.
- Aliases: OFF (bash non-interactive) / git =! alias REFUSED.
- Shell functions: RESIDUAL — body scanned as literal text; a dynamically built body is residual, mitigated by the settings permission prompt.
- History expansion: OFF (non-interactive bash).
- RESIDUAL (accepted): a whole denylist-family argument (terraform subcommand, git push flag/refspec, reset --hard operand, find action, gh op, DB statement) held in a standalone variable VALUE; destructive AWS verbs, force push, and the other whole-command rules still fire on literal text, and the settings permission prompt covers unlisted commands.

COMPLETE DIFF: this run's edits are additive to the uncommitted Phase 11 hook diff. Against the pre-repair-20 snapshot: guard-dangerous.sh ~312 changed lines (new functions brace_floor_check, ansic_check, extract_inners, seg_core_checks, gated_scripts_check, git_gate, check_cmd_segment; the NSEG_WRAPPED/wrapper changes in normalize_segment; the reviewer `B` flag and check; the rewritten expansion_check glue block; header/dequote comment updates); test-hooks.sh +74 lines (46 new gd cases + the line-301 replacement + comments); docs/agents.md section 7 (R3-1 row rewritten, new expansion-class subsection, reviewer-row brace note); code-reviewer.md one line. Against HEAD the cumulative Phase 11 constitutional diff is: guard-dangerous.sh 790 insertions/112 deletions span, docs/agents.md ~35 lines, code-reviewer.md 1 line, plus the untracked test-hooks.sh (551 lines). Inspect with `git diff -- .claude/hooks/guard-dangerous.sh docs/agents.md .claude/agents/code-reviewer.md` and the full contents of the untracked .claude/hooks/test-hooks.sh.

ASSUMPTIONS:
- GNU bash/sed/awk/grep/tr semantics with non-interactive bash defaults (braceexpand on, aliases/history off), consistent with prior repairs.
- The archived pre-repair baseline (320/0) is accurate; I observed 366/0 after adding 46 cases. settings.json, .mcp.json and the agent frontmatter were already in their ratified-candidate state; I did not modify them.
- A subagent Bash call that matches no settings allow rule is subject to the human permission prompt (the mitigation for the documented residuals); unverified by me, carried from prior reports.

RISKS:
- Over-block (fail closed, agents can still use the Write tool or separate calls): any `$'…'` with a non-trivial escape is refused even outside a floor context; an option-form wrapper (`nice -n 5 cmd`) is refused rather than resolved; a floor-family command combined with unquoted braces or a dequoted quoted brace may be refused. The 366/0 control cases cover the common legitimate writer forms (mkdir/cp braces, env/nice/timeout wrappers, xargs/find -exec of read commands, glued-variable paths, Scala heredocs, loops).
- Performance: brace_floor_check / ansic_check early-return when no brace/`$'` is present; the glue and brace variants add up to a few extra floor_checks only when an expansion is present, and check_cmd_segment recursion is depth-bounded to 4. The 20 s budget still fails closed (hook timeout 30 s); a very large command with many expansions could reach the budget and be refused (fail closed, acceptable).
- Documented residuals remain (standalone-variable denylist argument; dynamically built function bodies; writer globs) — named in the section-7 table with their covering layer.

MANUAL ACTION REQUIRED:
- Human architect: review and ratify this extended guard diff; it closes R4-1 and R4-2 (the two critical findings) and R4-3/R4-4/R4-5. Do not ratify piecemeal — it extends the single Phase 11 hook diff. After ratification and a session restart, route the hook diff back to code-reviewer for the planned re-review.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: human constitutional ratification, then session restart. No constitutional change is effective before both. No commit was made; the change is left in the working tree for the human.
```

## Orchestrator rerun evidence (observed)

- `.claude/hooks/test-hooks.sh`: "test-hooks: 366 passed, 0 failed".
- `.claude/hooks/validate-agent-files.sh`: "RESULT: PASS".
- `bash -n` on every `.claude/hooks/*.sh`: no failure.
- `git diff --cached`: empty.
- Cumulative constitutional diff against HEAD: 7 files changed, 955 insertions(+), 124 deletions(-), plus the untracked `test-hooks.sh`.
