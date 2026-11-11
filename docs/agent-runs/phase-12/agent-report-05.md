# Phase 12, agent report 05: factory-engineer (repair 05 step 1, decision D4: guard change)

Archived verbatim by the orchestrator. The harness flagged this report because it contains a settings.json hunk. That hunk is the expected content of this constitutional diff. The orchestrator did not act on it, and it takes effect only through human ratification.

```text
STATUS: COMPLETE
OWNER: factory-engineer
WORK ORDER: Phase 12 (reopened), repair 05, step 1. Human decision D4: (a) the owner, and at least code-reviewer, may run non-executing checks (`bash -n`, `sh -n`, `shellcheck`, read-only readers) on the gated scripts, while every executing form stays gated; (b) deploy-engineer may run `scripts/cleanup.sh --dry-run` only, under the permission prompt, and every other cleanup form stays human-only. This is a constitutional security change, prepared as a diff for ratification. Nothing is committed and nothing is ratified.

FILES CREATED: none in the repository. Scratch probes are under /tmp/claude-1000/-home-daniel-Projects-ScholarChain/4f556240-e1ba-4552-b4ef-599a95324ccd/scratchpad/ and are not part of the change.

FILES MODIFIED (all inside factory-engineer territory):
- /home/daniel/Projects/ScholarChain/.claude/hooks/guard-dangerous.sh
- /home/daniel/Projects/ScholarChain/.claude/hooks/test-hooks.sh (167 new regression cases)
- /home/daniel/Projects/ScholarChain/.claude/hooks/validate-agent-files.sh (settings checks and 7 new guard probes)
- /home/daniel/Projects/ScholarChain/.claude/settings.json
- /home/daniel/Projects/ScholarChain/docs/agents.md (section 4 cleanup row; section 7 rows, new residual 13, D4 over-blocks, permission-semantics note; globbing row; operational script contract)
- /home/daniel/Projects/ScholarChain/.claude/agents/deploy-engineer.md (law 1: exact dry-run form)
- /home/daniel/Projects/ScholarChain/.claude/agents/infra-engineer.md (law 1: non-executing checks allowed)
- /home/daniel/Projects/ScholarChain/.claude/agents/code-reviewer.md (shellcheck added to the read-only shell list)
- CLAUDE.md, .mcp.json, guard-ownership.sh and every `tools` field are unchanged. `scripts/**` was only read, never edited.

WHAT I FOUND FIRST
- **The simple forms already passed.** Before any change, `bash -n scripts/deploy.sh` and `shellcheck -x -P SCRIPTDIR -S style scripts/deploy.sh` already passed the guard for infra-engineer. I reproduced the real refusals instead:
  - loop forms such as `for f in scripts/deploy.sh scripts/cleanup.sh; do bash -n "$f"; done`, because the command word `for` was not on the inspection list;
  - `sed -n 1,40p scripts/cleanup.sh`, because sed was not on the list.
  agent-report-01 does not record the exact command text, so this is an inference.
- **The old binding was easy to get around** (infra-engineer, old guard, all exit 0):
  - `cd scripts && ./cleanup.sh --env course --execute`
  - `./scripts/clean*.sh --env course --execute`
  - `cat scripts/cleanup.sh | bash` and `ls scripts/cleanup.sh | xargs bash`
  - `for f in scripts/*.sh; do bash "$f"; done`
  - `S=scripts/deploy.sh; bash "$S"`
  - `BASH_ENV=scripts/deploy.sh bash scripts/plan.sh`
  - `git difftool -x scripts/deploy.sh HEAD`, `rg --pre scripts/deploy.sh x .`, and `less` (all on the old inspection list)
  - `find scripts -name deploy.sh -exec bash {} ;`
- **The old cleanup rule had a live hole.** It accepted deploy-engineer with `--dry-run` anywhere in the arguments. `scripts/cleanup.sh` keeps the last mode flag it parses, so `--env course --dry-run --execute` would have run execute mode.
- **Settings did not actually deny cleanup.** The deny rules `Bash(./scripts/cleanup.sh)` and `Bash(scripts/cleanup.sh)` have no `:*`, so under the documented semantics they deny only the bare invocation with no arguments.

DESIGN (guard)
- **Which actors get (a): every actor, for non-executing forms only.** Justification:
  - The settings already allow `Read` for every actor, so a shell read reveals nothing new.
  - The old guard already allowed `cat`, `grep`, `bash -n` and `shellcheck` on these files for every actor (observed for deploy-engineer, the orchestrator and code-reviewer).
  - Restricting to two actors would break legitimate reads: deploy-engineer hashing deploy.sh, incident-responder reading rollback.sh, documentation-engineer documenting usage.
  - The property that matters, no execution, is enforced for everyone. The inspection list itself got narrower: `less`, `rg --pre`, non-read-only git subcommands and non-print sed are gone.
- **Allowed non-executing forms:**
  - `bash -n FILE` and `sh -n FILE`. Any option after `-n` stays refused. I observed that `bash -n` does not source `BASH_ENV`.
  - `shellcheck` with an option allowlist taken from ShellCheck 0.11.0 `--help`. No option executes or writes. Unknown options are refused.
  - Readers: cat, head, tail, wc, grep, rg (no `--pre`/`--hostname-bin`), ls, stat, file (no `-C`), the sha/md5 sums, cmp, diff, `test`/`[`/`[[`, find (no exec/delete/write action), print-only sed, and read-only git subcommands (no `--output`, `--ext-diff`, `grep -O`).
- **Execution, still bound to the operator agents:** any other use of a gated name.
  - A script counts as named by its basename in any word, with or without `scripts/`.
  - It also counts as named by an unquoted glob, brace or `find -name`/`-path` pattern whose directory part can reach `scripts/`.
  - It also counts when the name sits in a stripped assignment or wrapper prefix (for example `BASH_ENV=`).
- **Whole-command rule:** a command that names a gated script without executing it may combine it only with other read-only commands, and may not redirect output to a file or a process substitution. This closes the pipe, xargs, loop-variable, assignment, `$(...)`, `<(...)` and copy routes.
- **Cleanup (b):** deploy-engineer only, and only when the whole tool call matches:
  `^(\./)?scripts/cleanup\.sh --env [a-z][a-z0-9-]{0,31} --dry-run( --var-file [A-Za-z0-9_][A-Za-z0-9_./-]*\.tfvars)*$`
  with no `..` in a var-file path. Wrappers, assignments, pipes, redirections, reordered flags, quotes and any extra flag are refused for every actor.

DESIGN (settings) and the answer on permission rules
- Claude Code checks deny before ask before allow and has no negation. So "deny every cleanup form except one" cannot be written as deny rules with an exception. The guard is the exact enforcement point, and I have documented this.
- Settings now give:
  - `ask` for `Bash(./scripts/cleanup.sh:*)` and `Bash(scripts/cleanup.sh:*)`, so every cleanup invocation that passes the guard still prompts the human;
  - best-effort prefix denies for `--execute`, `--confirm`, `--env course --execute`, `--env course --confirm`, and bash/sh/source/. followed by the script;
  - the three existing deny rules, kept unchanged.

COMMANDS RUN (all output observed in this run)
- Baseline before any change: `.claude/hooks/test-hooks.sh` gave `test-hooks: 629 passed, 0 failed`. `.claude/hooks/validate-agent-files.sh` gave `RESULT: PASS`.
- Synthetic probes of the old and new guard (JSON fed to the hook; nothing executed).
- `bash -n` and `test -x` on every hook; `jq empty` on settings.json and .mcp.json; `python3 -I -m json.tool .claude/settings.json`.
- Final `.claude/hooks/test-hooks.sh` and `.claude/hooks/validate-agent-files.sh`.
- Mutation check: the new suite run against the original guard and two mutant copies in the scratchpad.
- SubagentStop gate simulation. No sbt process was started.

TEST RESULTS
- `.claude/hooks/test-hooks.sh`: `test-hooks: 796 passed, 0 failed` (629 existing plus 167 new).
- Mutation check, showing the new cases would fail if the allowance were missing or too broad:
  - original guard: `729 passed, 67 failed`;
  - whole-command rule disabled: `772 passed, 24 failed` (all abuse cases);
  - inspection allowance removed: `759 passed, 37 failed`.
- `sbt check`: not run, because the Stop gate did not demand it. The SubagentStop hook returned `rc=0`: `.claude/.last-test-run` (2026-11-09 00:44:48) is newer than every relevant uncommitted source (`build.sbt` 00:21:49, `project/JobProvenance.scala` 00:15:16), and my changes are outside the gated paths.

VALIDATION RESULTS
- `bash -n` OK and executable bit OK on all 7 hooks: _lib.sh, format-scala.sh, guard-dangerous.sh, guard-ownership.sh, test-hooks.sh, validate-agent-files.sh, verify-tests-ran.sh.
- `jq empty`: OK for .claude/settings.json and .mcp.json. `python3 -m json.tool` on settings: OK.
- `validate-agent-files.sh`: every line PASS and `RESULT: PASS`. This includes the new lines "settings: every scripts/cleanup.sh invocation asks the human", "settings: no allow rule covers cleanup.sh", "settings: cleanup.sh --execute and interpreter forms are denied", "floor deny rules checked (21)", "agents: checked 18 agent files", "one-writer/collision: 45 artifact probes ...", and "guard-probes: all synthetic allow/block probes behaved as expected".

AUDIT RESULTS
- **One-writer:** PASS. No territory changed and guard-ownership.sh is untouched; the 45 validator probes map to the expected single owner.
- **Collision:** PASS. No new paths and no routing-description changes. The only agent-file edits are law-text lines in deploy-engineer, infra-engineer and code-reviewer.
- **Orphan:** PASS. All 18 agents have files and rows in docs/agents.md; no new artifact class or lifecycle stage was added.
- **Tool-fence:** PASS. No `tools` field changed. code-reviewer still has no write tool. Its shell allowlist gains only `shellcheck` with allow-listed options, which is read-only. Redirects, `--frobnicate`, and gated execution stay blocked for the reviewer.
- **Floor:** PASS, nothing weakened.
  - The PreToolUse guard registration, the Stop/SubagentStop hook, the formatter, the secret, Terraform, AWS-destructive and force-push deny rules, and `disableBypassPermissionsMode` are unchanged.
  - Every existing cleanup deny rule is kept, and more were added.
  - Execution of gated scripts is strictly tighter than before (the holes listed above are closed).
  - The only loosening is the D4-authorised set of non-executing forms, plus the one exact cleanup dry-run for deploy-engineer.

AUTHORITY JUSTIFICATION
- All files are inside factory-engineer's owned paths (docs/agents.md section 2). The scope comes from human decision D4 in docs/agent-runs/phase-12/repair-05.md.
- guard-dangerous.sh, test-hooks.sh, validate-agent-files.sh, settings.json:
  - (a) follows the matrix row "infra-engineer ... gate: ... script syntax checks" and lifecycle row "Reproducibility and operational scripts ... `bash -n`, shellcheck if available";
  - code-reviewer's matrix tools are "Bash (read-only allowlist enforced by hook)", and shellcheck is read-only;
  - (b) follows section 4 "Resource cleanup ... deploy-engineer produces the `--dry-run` inventory" and the escalation rule that cleanup stays human-run.
- Agent files: the law text now matches the same rows. No tools or ownership changed.
- docs/agents.md: sections 4 and 7 updated as the work order asks.
- CLAUDE.md: no change needed.

COMPLETE DIFF
- Status of owned paths (`git status --porcelain`): ` M` on all eight files listed under FILES MODIFIED. Nothing is untracked.
- Diffstat: 8 files changed, 643 insertions(+), 90 deletions(-). guard-dangerous.sh is 492 lines of that, test-hooks.sh 183, validate-agent-files.sh 18, settings.json 18, docs/agents.md 16, and each agent file 2.
- Full text (955 lines), saved at /tmp/claude-1000/-home-daniel-Projects-ScholarChain/4f556240-e1ba-4552-b4ef-599a95324ccd/scratchpad/d4-constitutional.diff, sha256 `cc88636a6006570bdb1839641cb999b92ca4f47c989bda9bf6fb822d9635375b`. It is reproducible from the working tree with `git diff -- CLAUDE.md docs/agents.md .claude .mcp.json`.
- The settings.json hunk, which carries the permission semantics, verbatim:
  @@ ask @@
         "Bash(./scripts/package.sh:*)",
  +      "Bash(./scripts/cleanup.sh:*)",
  +      "Bash(scripts/cleanup.sh:*)",
  @@ deny @@
         "Bash(./scripts/cleanup.sh)",
         "Bash(scripts/cleanup.sh)",
         "Bash(bash scripts/cleanup.sh)",
  +      "Bash(./scripts/cleanup.sh --execute:*)",
  +      "Bash(scripts/cleanup.sh --execute:*)",
  +      "Bash(./scripts/cleanup.sh --confirm:*)",
  +      "Bash(scripts/cleanup.sh --confirm:*)",
  +      "Bash(./scripts/cleanup.sh --env course --execute:*)",
  +      "Bash(scripts/cleanup.sh --env course --execute:*)",
  +      "Bash(./scripts/cleanup.sh --env course --confirm:*)",
  +      "Bash(scripts/cleanup.sh --env course --confirm:*)",
  +      "Bash(bash scripts/cleanup.sh:*)",
  +      "Bash(bash ./scripts/cleanup.sh:*)",
  +      "Bash(sh scripts/cleanup.sh:*)",
  +      "Bash(sh ./scripts/cleanup.sh:*)",
  +      "Bash(source scripts/cleanup.sh:*)",
  +      "Bash(source ./scripts/cleanup.sh:*)",
  +      "Bash(. scripts/cleanup.sh:*)",
  +      "Bash(. ./scripts/cleanup.sh:*)",
- guard-dangerous.sh changes, in summary:
  - normalize_segment now exposes NSEG_ORIG and NSEG_PREFIX;
  - a shared block holds short_has, the SED_* patterns, sed_script_ok and sed_args_ok (all moved out of the reviewer section unchanged), plus new shellcheck_args_ok and git_ro_args_ok;
  - a new gated-scripts block (gated_lit_refs, gated_glob_word, gated_glob_refs, gated_inspect_ok, gated_inert_ok, gated_classify, gated_cleanup_dryrun_ok, CLEANUP_DRYRUN_RE);
  - a rewritten gated_scripts_check and a new gated_command_check, which runs before the per-segment loop;
  - a GATED_QUOTE_BLIND flag in check_flat;
  - the reviewer's sed branch now calls sed_args_ok, and shellcheck is added to RO handling and to RV_ALLOWED.

ASSUMPTIONS
- **Permission semantics:** I relied on Claude Code's documented rules: `Bash(cmd)` without `:*` is an exact match, and deny beats ask beats allow. This is UNVERIFIED in this harness; I could not observe it from a subagent.
- **Root cause:** infra-engineer's original refusals came from loop or sed forms (inferred; see WHAT I FOUND FIRST).
- **ShellCheck surface:** the option list was observed from ShellCheck 0.11.0 on this machine.
- **archive-evidence.sh** is treated like the other gated scripts. It was already in the guard's gated list, so it gets the same non-executing allowance.

RISKS
- **Prefix interpretation.** If the harness treats `Bash(./scripts/cleanup.sh)` and `Bash(scripts/cleanup.sh)` as prefix rules, deploy-engineer's dry-run is denied (fail closed). The human may then delete those two rules; the guard and the `--execute`/`--confirm` denies remain.
- **New over-blocks** (documented in docs/agents.md section 7):
  - a read-only check of a gated script combined with a non-read-only command, for example `grep -rn cleanup.sh docs; sbt check`, `shellcheck scripts/*.sh && sbt check`, `find . -name '*.sh' | xargs shellcheck`, `diff <(cat ...) <(cat ...)`;
  - any `>` outside quotes in such a command;
  - any cleanup form other than the exact one.
- **Guard cost.** The guard does more per-segment work when a command contains `.sh` or glob characters. The 20 s budget threshold for very long brace-heavy heredocs was not re-measured (UNVERIFIED).
- **Live before ratification.** Hook scripts are re-read on every tool call, so the guard changes were already in effect in this working tree during my run. Settings changes take effect only after a restart. If the human rejects the change, the human restores the eight files (for example `git restore -- <files>`).
- **Pre-existing, out of scope.** A scratch copy of guard-dangerous.sh without `_lib.sh` beside it returned rc 0 with errors, so the guard fails open if `_lib.sh` is missing. validate-agent-files.sh does check that `_lib.sh` is present. This deserves a separate ratified fix.

RESIDUALS ACCEPTED BY THIS CHANGE (for ratification)
- **New residual 13:** a gated script the command text does not name.
  - Examples: a name produced at run time (`ls scripts | grep clean | xargs bash`, `git ls-files scripts | xargs bash`, a `while read` list), a quoted glob a non-find command expands itself, a symlinked alias of `scripts/`, a name in a variable (residual 6), or a copy made with the Read and Write tools.
  - Covered by: the permission prompt (`bash`, `sh` and `xargs` are not allow-listed, and every cleanup.sh invocation asks); the scripts' own gates (`--execute` needs a TTY and `--confirm`; deploy.sh needs the plan-checksum approval); and the deployment IAM principal.
  - For infra-engineer, who owns `scripts/**`, the binding guards against mistakes; code review is the real control.
- **Existing residuals 1-3 and 6** still apply.

MANUAL ACTION REQUIRED (human architect)
1. Have code-reviewer review this diff (repair-05 step 1). It can run `git diff -- CLAUDE.md docs/agents.md .claude .mcp.json` and `.claude/hooks/test-hooks.sh`.
2. Review and decide ratification. In particular, confirm:
   - (i) the all-actors grant for non-executing forms;
   - (ii) the exact cleanup grammar, in the order `--env` then `--dry-run`, plus optional `--var-file *.tfvars`;
   - (iii) residual 13 and the D4 over-blocks;
   - (iv) that the newly closed holes are wanted, since they refuse forms that passed before (for example `cd scripts && ./cleanup.sh`, `scripts/clean*.sh`, `BASH_ENV=...`).
3. Settings choice: if the deploy-engineer dry-run is refused by permissions rather than by the guard after restart, delete the two exact-match deny rules named in RISKS.
4. Make the AWS profile for deploy-engineer's cleanup dry-run available in the session environment. The guard refuses `AWS_PROFILE=... scripts/cleanup.sh ...`. The dry-run makes only read calls plus `terraform init`/`state list`; choose a profile that can read the state backend.
5. Optional, not done because the work order does not require it: adding `Bash(shellcheck:*)` to `allow` would remove the shellcheck prompt for every actor. That is a widening, so it is the human's choice.
6. Commit the ratified change and restart the Claude Code session before step 2 (storage-engineer) relies on it.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: code-reviewer review, then human constitutional ratification, then session restart. No constitutional change is effective before ratification and restart.
```
