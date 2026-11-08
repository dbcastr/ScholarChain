# Phase 11 agent report 21: factory-engineer, repair-24 R6 (small guard fix set, N1 to N9)

Archived verbatim by the orchestrator from the factory-engineer's final report.

Harness note: the hand-back was flagged as matching an instruction-shaped pattern (settings-json). The match comes from the report's validation lines about `.claude/settings.json`, which is unchanged. The text contains no directive aimed at the orchestrator.

```text
STATUS: COMPLETE
OWNER: factory-engineer
WORK ORDER: docs/agent-runs/phase-11/repair-24.md, R6. This is the small guard fix set for review-report-05 findings N1 to N9, with cases and an exact docs/agents.md §7. It extends the same unratified, uncommitted Phase 11 hook diff. Nothing was committed and sbt was not run.

FILES CREATED: none in the repository. `.claude/hooks/test-hooks.sh` was already untracked from earlier Phase 11 rounds; R6 modified it.

FILES MODIFIED (R6 touched only these three):
- /home/daniel/Projects/ScholarChain/.claude/hooks/guard-dangerous.sh (sha256 f1301ab797b3dbeef96fe73e95d6a04da609d83656cd18e23780d1cfe9c3c50a)
- /home/daniel/Projects/ScholarChain/.claude/hooks/test-hooks.sh (sha256 8983d7b69fb3949afbf5a05a48c67199716bca8d25646dc17edc83e283446582)
- /home/daniel/Projects/ScholarChain/docs/agents.md (sha256 e665bd4d2473afdf664836eed80d236633dae5da02a09c860ca239dd75b59406)

The other modified constitutional files (code-reviewer.md, format-scala.sh, validate-agent-files.sh, verify-tests-ran.sh, CLAUDE.md) come from earlier Phase 11 rounds. R6 did not touch them.

COMMANDS RUN:
- Read the work order, review-report-05.md, the whole guard, test-hooks.sh, docs/agents.md §7 and the settings.json allow list.
- Copied the installed guard, test-hooks.sh and agents.md to the scratchpad before any edit. Built an isolated hooks copy with the old guard plus the current hooks, in scratchpad/r6old/. _lib.sh is byte-identical to the installed one.
- Probed only with synthetic JSON fed to the guard (scratchpad probe.sh, probe2.sh, why.sh). No command under test was executed.
- Timing probes (stress.sh) on synthetic heredoc commands.
- `bash -n` and `test -x` on all 7 hooks; `jq empty` on .claude/settings.json and .mcp.json.
- .claude/hooks/test-hooks.sh against the edited hooks, and against scratchpad/r6old.
- .claude/hooks/validate-agent-files.sh.
- diff -u of the three files against their pre-R6 copies.
- Note: the live guard refused several of my own inline patch commands because their text contained floor words. That is the guard working. I staged patch text in scratchpad files instead and bypassed nothing.

TEST RESULTS (observed this run):
- test-hooks.sh on the edited hooks: "test-hooks: 491 passed, 0 failed", exit 0. The baseline was 404/0; I added 87 cases.
- The same new suite against the pre-R6 guard (scratchpad/r6old): "435 passed, 56 failed", exit 1. The 56 failures break down as:
  - 50 block cases marked `# (*)` in test-hooks.sh. Each returned rc 0 (bypass) on the old guard.
  - 1 converted control: `cp modules/core/A.{scala,java} ...` is now refused.
  - 5 allow controls that the old guard over-blocked (N7: `git grep -c`, `git log -c`, `git show -c`; N8: two benign braces next to a git segment).
- Not run: sbt, by instruction.

VALIDATION RESULTS:
- `bash -n` OK and executable OK for _lib.sh, format-scala.sh, guard-dangerous.sh, guard-ownership.sh, test-hooks.sh, validate-agent-files.sh and verify-tests-ran.sh.
- jq: settings.json OK, .mcp.json OK.
- validate-agent-files.sh: RESULT: PASS (37 PASS lines, including one-writer/collision over 45 probes and guard-probes). It was re-run after the final docs edit.
- Edge-input probe (47 degenerate commands such as `xargs`, `flock /tmp/l -c`, `function`, `{`, `'`, `FOO="`, `git -c`): every exit code was 0 or 2, and stderr held no bash runtime errors (unbound or syntax).
- Timing: the new guard is about 5-8% slower than the old one on brace-heavy multi-line heredocs (4.74 s vs 4.54 s at 10 lines; 12.19 s vs 11.24 s at 40 lines). Both refuse at the 20 s budget at about 70-80 such lines. That fail-closed limit existed before R6 and is now documented.

PER-FINDING TABLE
| # | Status | What changed |
|---|---|---|
| N1 | FIXED | One normaliser, `cmdword_norm` (drops `$'`/`$"` openers, every quote and backslash, then takes the basename). It is used for every FLOOR_FAMILY_RE test (`is_floor_family`), seg_floor_family, glue_floor_check and the brace family test. Quoted spans are no longer deleted before the family test. Brace detection now *replaces* quoted spans and escaped characters with the letter Q, so a quoted fragment glued to a brace still counts as glue. Comma (and `..`) braces glued to any prefix other than `/` are refused, as is any suffix other than `/`. Cases: `/usr/bin/terraform ap${x}`, `"/usr/bin/terraform" de${x}`, `"terraform" ap{ply,x}`, `/usr/bin/terraform ap{ply,x}`, `cat x.{pem,y}`, `"git" log {HEAD,main}`, `/usr/bin/git log {HEAD,main}`. All were rc 0 on the old guard. |
| N2(a) | FIXED | Basename and dequote of the command word in normalize_segment (wrappers), extract_inners, the rm gate, check_aws_segment and git_gate. Cases: `/usr/bin/env -i aws ...`, `/usr/bin/xargs rm -rf modules`, `/bin/rm -rf modules`, `/bin/sh -c '...'`, `/usr/bin/timeout 5 git commit`. |
| N2(b) | FIXED | Any short bundle containing `c` (or `--command`) counts as -c for sh, bash, zsh, dash, ksh and script. A bundle that also holds o/O is refused, and a -c with no string is refused. Cases: `bash -lc`, `sh -ec`, `script -qc`, `bash -oc`. |
| N2(c) | FIXED | flock: after the lock file, `-c`, `--command` or a c-bundle has its string extracted. Any other option there is refused, and so is a -c with no string. Cases include `--command` and `-x` after the file. |
| N2(d) | FIXED | The timeout duration must match `^[0-9]+(\.[0-9]+)?[smhd]?$`, otherwise it is refused (NSEG_BAD). git_gate uses the same pattern. Cases: `.5`, `1e3`. |
| N2(e) | FIXED | A segment led by `-` or `,` (a `;`-split find continuation) is scanned for every action, and `-delete` in it is refused. The protect pass (N3) also keeps the whole find command in one segment. Cases: predicate-led, `!`-led, `,`-led and `-delete`. |
| N2(f) | FIXED | When xargs's inner command normalises to empty (a bare wrapper or an assignment) or has a bad timeout, it is refused. `xargs sh -c` with no string is refused through N2(b). Cases: `xargs env`, `xargs -0 nice`, `xargs sh -c`, `xargs /usr/bin/env FOO=1`. Controls: `ls \| xargs`, `xargs env FOO=1 wc -l`. |
| N3 | FIXED | ASSIGN_RE now handles `\\.` and double quotes with escapes (group 3 is now the command). The quote-aware walker runs whenever the command has a quote or a backslash, in addition to newline, paren or backtick. It emits a quoted or escaped `; \| & ( )` or backtick as an inert placeholder (\001-\006), so a segment cannot be cut. That pass is additive, because the naive pass still runs. Cases: `FOO='a;b'`, `FOO=a\ b`, `FOO="a\" b"`, `FOO='a\|b' git commit` (subagent) and `X="a&b"`. All were rc 0 before. |
| N4(a) | FIXED | For every actor: `bash`/`sh` with W[1] a bundle containing n must be exactly `-n`, and no later word may start with `-` or `+`. This mirrors the reviewer logic. Cases: `bash -n -i`, `sh -n -i`, `bash -ni`. |
| N4(b), N4(c) | DOCUMENTED | §7 has a new residuals table. Residual 2 is agent-authored code run by the allow-listed sbt commands and ./scripts/check.sh, covered by code review only (not by the prompt, not by the guard). Residual 3 is script files and Makefiles. The false sentence saying sections 1-6 fire inside carriers is corrected: they fire only on an inline string in the call's text, never on file contents. |
| N5 | FIXED | Any word assigning `GIT_CONFIG*` (by prefix) or `GIT_EXEC_PATH` is refused anywhere in the segment, as is a global `--exec-path`, for every actor. The repo-local config route (`git config`, `-C`, `--git-dir`, `GIT_DIR`) is named as residual 4. Cases: GIT_CONFIG_PARAMETERS with a quoted `!` alias (rc 0 before), GIT_EXEC_PATH, `--exec-path=`, `export GIT_CONFIG_PARAMETERS=...; git log`, GIT_CONFIG_NOSYSTEM. |
| N6 | FIXED | Added every listed case: a reviewer allow for a write-word pattern on a .claude/ path (grep and rg), paired with a reviewer `sed -i` on .claude/ that is still refused; GIT_CONFIG_KEY_*/VALUE_*; GIT_EDITOR; a quoted `!` alias; a safe key with a `!` value; the drop-variant-only case `ls; {,x} env`; a double-quoted assignment value; and a non-glued floor-family brace refused only by the family rule (`git log {HEAD,main}`, plus quoted and path forms that were rc 0 before). |
| N7 | FIXED | The git_config_check `-c` scan stops at the subcommand, except for `clone` (whose `-c`/`--config` is still checked). Allow controls: `git grep -c` (reviewer), `git log -c`, `git show -c`. Block controls: `git clone -c core.sshCommand=...` and global `-c core.editor`. |
| N8 | FIXED | The brace family rule now runs per naive segment, with normalised words of the segment and of its separate, glue and drop variants. A fork-free prefilter keeps it cheap. Controls: `echo {a,b}; git status`, `ls modules/{core,spark} \| git log ...`. |
| N9 | DOCUMENTED | Residual 5: core.pager's value is a command string the shell runs (when stdout is a terminal, which is UNVERIFIED). It is screened, not parsed. The guard comment is updated to match. |

EXTRA (found during R6, same class as N2; please include in the narrow review):
- Leading shell reserved words hid the command from section 7. For example, `for x in a; do aws ec2 run-instances ...; done`, `for ...; do git commit ...` (subagent), `if true; then rm -rf modules; fi`, `! aws ...` and `{ aws ...; }` all returned rc 0 on the old guard.
- normalize_segment now strips `! { if then else elif do while until coproc` and `function NAME`. git_gate's quote-preserving loop strips the same reserved words.
- Seven cases were added: five reserved-word blocks plus `function f {...}` and `coproc`.
- Side effect, documented as an over-block: a loop body whose command word is a variable (`do "$f" x`) is now refused under the existing dynamic-command-word rule.

AUDIT RESULTS:
- one-writer: PASS. Validator: 45 artifact probes each map to one owner. R6 edited only factory-engineer paths.
- collision: PASS. No agent file, ownership row or routing description changed.
- orphan: PASS. No agent or artifact class added or removed. The validator's catalog and command checks pass.
- tool-fence: PASS. No agent file changed. Section 8 (the reviewer allowlist) is unchanged, and the reviewer's write cases still block.
- floor: PASS. Every law-6 invariant case in the "Existing floor" block of test-hooks.sh passes, along with the guard-probes in the validator.
  - Every R6 change only adds a block, with one exception: the N7/N8 over-block removals the work order asked for.
  - Assignment modelling is now bash-accurate. For example, `FOO=a\ aws ec2 x` really runs `ec2`; whole-command rules still see the literal text.
  - format-scala.sh, verify-tests-ran.sh, settings.json and guard-ownership.sh are untouched by R6.

AUTHORITY JUSTIFICATION: All three files are factory-engineer territory under docs/agents.md §2: `.claude/hooks/*` and `docs/agents.md`. The change set is the one the human architect chose in repair-24.md ("Small fix set + docs, then gate"). Nothing widens any agent's tools, ownership or autonomy. The extra reserved-word fix is additive hardening in the same function N2 targets, and it is flagged above for the reviewer and the human.

COMPLETE DIFF (R6 increment against the pre-R6 working tree; scratchpad files):
- /tmp/claude-1000/-home-daniel-Projects-ScholarChain/2ead6c40-da1c-46ed-a2e2-41bda3a1f4e5/scratchpad/r6-guard-dangerous.diff (658 lines)
- /tmp/claude-1000/-home-daniel-Projects-ScholarChain/2ead6c40-da1c-46ed-a2e2-41bda3a1f4e5/scratchpad/r6-test-hooks.diff (127 lines; written before the last 3 cases were appended, so regenerate with the command below)
- /tmp/claude-1000/-home-daniel-Projects-ScholarChain/2ead6c40-da1c-46ed-a2e2-41bda3a1f4e5/scratchpad/r6-docs-agents.diff (111 lines)
- Regenerate the exact current diffs with `diff -u <scratchpad>/guard-before.sh .claude/hooks/guard-dangerous.sh` (likewise test-hooks-before.sh and agents-before.md).
- The full Phase 11 diff against HEAD is `git diff HEAD -- .claude CLAUDE.md docs/agents.md` plus the untracked .claude/hooks/test-hooks.sh.
- git status --porcelain for the constitution: M code-reviewer.md, format-scala.sh, guard-dangerous.sh, validate-agent-files.sh, verify-tests-ran.sh, CLAUDE.md, docs/agents.md; ?? .claude/hooks/test-hooks.sh. No stray files in the repository.
- Guard functions changed:
  - added: cmdword_norm, is_floor_family, shell_c_bundle, git_cfg_block, and the variables RESERVED_RE, P_SEMI, ASSIGN_VAL, QSPAN_SED and BRACE_*;
  - rewritten: normalize_segment, extract_inners, git_config_check, git_gate, glue_floor_check, check_cmd_segment and brace_floor_check;
  - also changed: the walker gains pq() and the PQ placeholders, the walker trigger, the rm and aws first-word tests, and the header comments.

ASSUMPTIONS:
- GNU bash non-interactive defaults, GNU coreutils timeout, and util-linux flock, which accepts `-c` only as the exact word after the lock file and stops option parsing at the file.
- git rejects an attached `-cKEY` (only `-c KEY` is checked).

RISKS:
- Section 7 stays best-effort. Residuals 1-7 are accepted only by ratification.
- Residual 2 (agent code run by allow-listed sbt or check.sh) has no deterministic layer. It depends on code review.
- New over-blocks:
  - prefix-glued braces (`cp A.{scala,java}`);
  - `git --exec-path` used to print the path;
  - grep patterns containing `GIT_CONFIG...=`;
  - `bash -n FILE -x`;
  - a dynamic command word in a loop body.
- Brace-heavy Bash heredocs hit the 20 s budget at about 70 lines (this predates R6; use the Write tool).
- Claude Code permission matching is still UNVERIFIED.

MANUAL ACTION REQUIRED:
- Human architect: after the narrow code-reviewer pass on N1-N9 plus the reserved-word extra, ratify or reject the Phase 11 constitutional diff, commit, and restart the session.
- Optionally confirm the UNVERIFIED permission-prompt behaviour outside the repository.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: narrow code-reviewer pass on these items only, then human constitutional ratification, then session restart.
```

## Orchestrator rerun evidence (observed)

- `.claude/hooks/test-hooks.sh`: "test-hooks: 491 passed, 0 failed".
- `.claude/hooks/validate-agent-files.sh`: "RESULT: PASS".
- `bash -n` on every `.claude/hooks/*.sh`: no failure.
- `git diff --cached`: empty.
- Cumulative constitutional diff against HEAD: 7 files changed, 1371 insertions(+), 124 deletions(-), plus the untracked `test-hooks.sh`.
- The sha256 values of guard-dangerous.sh and docs/agents.md match the report.
