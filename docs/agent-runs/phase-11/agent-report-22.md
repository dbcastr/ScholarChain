# Phase 11 agent report 22: factory-engineer, repair-26 R7 (micro-fix N11–N16 and the rm `..` path)

Archived verbatim by the orchestrator from the factory-engineer's final report.

```text
STATUS: COMPLETE
OWNER: factory-engineer
WORK ORDER: docs/agent-runs/phase-11/repair-26.md, R7. A micro-fix to the guard for the review-report-06 findings N11 to N16 and the rm `..` path, with cases, and docs/agents.md §7 brought into line. The human decision was "Micro-fix, no new review". This extends the same unratified, uncommitted Phase 11 hook diff. I committed nothing and did not run sbt.

FILES CREATED: none in the repository.

FILES MODIFIED (R7 touched only these three):
- /home/daniel/Projects/ScholarChain/.claude/hooks/guard-dangerous.sh (sha256 d22c5670d0cb2da35c48564b188d5680750e5c7b01af21b3eb82c63831192ded)
- /home/daniel/Projects/ScholarChain/.claude/hooks/test-hooks.sh (sha256 42e60bcae3042aae705b9aa48b674abfb168cf96687643b4d2c2e888f24b1968). The file is still untracked from earlier Phase 11 rounds.
- /home/daniel/Projects/ScholarChain/docs/agents.md (sha256 88462f12346253276eb5d7eee1960a7c0026413501ce323cb63d4bfcf4ec05ce)

COMMANDS RUN:
- Read repair-26, review-report-06, agent-report-21, the guard (the sections touched), test-hooks.sh and docs §7.
- Copied the installed guard, test-hooks.sh and agents.md to the scratchpad before any edit (in r7/; the sha256 values matched agent-report-21). Built an isolated pre-R7 hooks directory at r7/oldhooks.
- Probed only with synthetic JSON (r7/probe.sh, why.sh, edge.sh). No command under test was executed.
- `bash -n` and `test -x` on all 7 hooks; `jq empty` on settings.json and .mcp.json.
- test-hooks.sh on the new hooks and on r7/oldhooks.
- validate-agent-files.sh.
- diff -u of each file against its pre-R7 copy; git status.
- The live guard refused two of my own scratch commands: a heredoc containing a `"$G"` command word, and a `grep '(\*)' $S/...` pipeline. I rewrote them with the Write tool and Python and bypassed nothing. The second refusal is pre-existing: the pre-R7 guard refuses it too.

TEST RESULTS (observed this run):
- test-hooks.sh on the new hooks: "test-hooks: 527 passed, 0 failed", rc 0. The baseline was 491/0; I added 36 cases (25 block, 11 allow). Every existing case still passes.
- The same suite against the pre-R7 guard (r7/oldhooks): "502 passed, 25 failed". All 25 failures are "expected block (rc 0)", and a script check (r7/cmp.py) confirms they are exactly the 25 cases marked `(*)`. No other case changed verdict.
- Probe against the pre-R7 copy: all 25 new block cases returned rc 0. Against the new guard they return rc 2. why.sh confirms that each one is refused by the intended rule.
- sbt: not run, as instructed.

VALIDATION RESULTS:
- `bash -n` and executable checks: OK for all 7 hooks (_lib, format-scala, guard-dangerous, guard-ownership, test-hooks, validate-agent-files, verify-tests-ran).
- jq: settings.json OK; .mcp.json OK.
- validate-agent-files.sh: RESULT: PASS, rc 0, including one-writer/collision over 45 probes and guard-probes.
- Edge inputs (22 degenerate commands such as `bash -c --`, `git --attr-source`, `coproc N {`, `FOO+=`, `rm -rf ..`, `xargs sh -c`): every rc was 0 or 2, with no unbound-variable or syntax errors.

PER-ITEM TABLE
| Item | Status | Change (guard) | Cases (`(*)` = rc 0 before R7, rc 2 now) |
|---|---|---|---|
| N11 | FIXED | `shell_c_bundle` now also sets SCB_NEXT (the word right after the bundle) and SCB_COUNT (the number of c-bundles among the leading `-`/`+` words). The shell branch of check_cmd_segment refuses SCB_COUNT > 1, and refuses SCB_NEXT starting with `-` or `+`. | `bash -lc -c 'rm -rf modules'` (*), the same with aws (*), `bash --rcfile -xc -c 'rm -rf modules'` (*) |
| N12 | FIXED | The same rule covers the inline forms. It also covers the xargs form, because the inner `sh -c --` is checked recursively by the same branch. | `bash -c -- '<aws>'` (*), `bash -c -x '<aws>'` (*), `sh -c +x 'rm -rf modules'` (*), `xargs sh -c --` (*), `xargs -0 bash -lc --` (*). Allow: `bash -c 'ls -la' -- x`, `sh -c 'echo -c'` |
| N13 | FIXED (fail closed) | New `git_noarg_long`, the known no-argument long globals: help, version, html-path, man-path, info-path, paginate, no-pager, no-replace-objects, no-lazy-fetch, no-optional-locks, no-advice, bare, literal-pathspecs, no-literal-pathspecs, glob-pathspecs, noglob-pathspecs, icase-pathspecs. New `git_long_block`. Both git_config_check and git_subcommand skip `--*=*`, add `--attr-source` and `--shallow-file` to their argument-taking skip lists, and refuse any other `--*`. | global `-c` after `--attr-source HEAD` (*) and after `--shallow-file f` (*); subagent commit after each (*); `--frobnicate` with `-c` (*) and with commit (*). Allow: `--no-pager`, `-P`, `-C dir`, `--git-dir=.git --work-tree=.`, `--git-dir .git`, `--attr-source=HEAD`, `--version` |
| N14 | FIXED | ASSIGN_RE and ASSIGN_ONLY_RE use `[+]?=`, as does git_gate's strip pattern. git_config_check maps `NAME+=V` to `NAME=V` before its GIT_* case, which covers every GIT_* pattern including GIT_EXEC_PATH, GIT_PAGER, GIT_SSH_COMMAND, GIT_EXTERNAL_DIFF and GIT_EDITOR. | `FOO+=x` before aws (*), before rm -rf (*) and before a subagent git commit (*); `GIT_EXEC_PATH+=` (*); `GIT_PAGER+=` (*). Allow: `FOO+=x sbt check` |
| N15 | FIXED (`{` form, as specified) | normalize_segment drops `coproc NAME` when the next word is `{`. git_gate's word loop drops `coproc NAME` when QW[2] is `{`. The `{` is then stripped as a reserved word. | `coproc N { <aws>; }` (*), `{ git commit; }` for a subagent (*), `{ rm -rf modules; }` (*) |
| N16 | FIXED (docs) | The "refused outright" wording is replaced. The family rule's prefilter does not see a floor word formed only by removing a mid-word `$'` or `$"` opener; such a word in command position is caught by the dynamic-command-word rule, and the dequoted variants re-run sections 1-6. This is stated at :123, in the over-block bullet at :154 and in the brace row. | n/a |
| rm `..` | FIXED | seg_core_checks refuses any recursive-rm target matching `(^|/)\.\.(/|$)`, even under target/ or /tmp/, with a specific hint. | `target/..` (*), `modules/spark/target/../src` (*), `/tmp/x/../../home` (*). Allow: `target/a..b` |
| docs §7 | UPDATED | :123 (wrappers, `VAR+=`, `coproc NAME {`, the git global long-option rule, `+=`, brace wording); :138 (rm `..`); residual 4 at :145; three new over-block bullets plus :154; the leading-assignment row (:181); the reserved-word row (:182, with an honest residual); the wrapper row (:192); the git-config row (:194). Every claim the reviewer marked false is corrected. | n/a |

NEW OVER-BLOCKS (all fail closed, all documented in §7):
1. A git global long option written without `=` that is on neither list, for example `git --frobnicate x log` or `git --`. git_config_check treats any word named `git` as a git command, so `rg -n git --hidden docs`, `echo git --long x` and a quoted pattern such as `grep -rn "git --frobnicate" docs` are now refused. The pre-existing global `-c` and `--exec-path` scans already behave this way; the pre-R7 guard also refuses `grep -rn "git --exec-path" docs`.
2. A shell `-c` bundle followed by `--` or any `-`/`+` word, or two c-bundles among the leading options, for example `bash -c -- 'CMD'`.
3. A recursive rm target with a `..` component.
Twenty-eight benign controls behave the same before and after R7 (r7/overblock.sh), apart from the three item-1 forms in it.

AUDIT RESULTS:
- one-writer: PASS. The validator's 45 probes pass, and R7 edited only factory-engineer paths.
- collision: PASS. No agent file, ownership row or routing description changed.
- orphan: PASS. No agent or artifact class was added or removed, and the catalog and command checks pass.
- tool-fence: PASS. No agent file changed; the reviewer allowlist (section 8) is untouched.
- floor: PASS. Every existing floor case passes (527/0), and the validator guard-probes pass. Every R7 change only adds blocks; no allow path was widened. format-scala.sh, verify-tests-ran.sh, settings.json and guard-ownership.sh are untouched.

AUTHORITY JUSTIFICATION: `.claude/hooks/*` and `docs/agents.md` are factory-engineer territory under docs/agents.md §2. The change set is the human architect's decision in repair-26.md ("Micro-fix, no new review"). It widens no agent's tools, ownership or autonomy.

COMPLETE DIFF (R7 increment against the pre-R7 working tree):
- /tmp/claude-1000/-home-daniel-Projects-ScholarChain/2ead6c40-da1c-46ed-a2e2-41bda3a1f4e5/scratchpad/r7/r7-guard-dangerous.diff (160 lines)
- /tmp/claude-1000/-home-daniel-Projects-ScholarChain/2ead6c40-da1c-46ed-a2e2-41bda3a1f4e5/scratchpad/r7/r7-test-hooks.diff (54 lines; the 36 cases are inserted after the R6 block, at test-hooks.sh:551)
- /tmp/claude-1000/-home-daniel-Projects-ScholarChain/2ead6c40-da1c-46ed-a2e2-41bda3a1f4e5/scratchpad/r7/r7-docs-agents.diff (66 lines)
- Pre-R7 copies are in the same r7/ directory: guard-before.sh, test-hooks-before.sh, agents-before.md.
- The full Phase 11 diff is `git diff HEAD -- .claude CLAUDE.md docs/agents.md` plus the untracked .claude/hooks/test-hooks.sh.
- git status for the constitution:
  - M: code-reviewer.md, format-scala.sh, guard-dangerous.sh, validate-agent-files.sh, verify-tests-ran.sh, CLAUDE.md, docs/agents.md
  - ??: test-hooks.sh
  - The index is empty. R7 left no stray files in the repository; its scratch files are only in the scratchpad.

ASSUMPTIONS:
- GNU bash non-interactive semantics: options are parsed after `-c`, and `NAME+=` is a prefix assignment.
- From git.c: `--attr-source` and `--shallow-file` take a separate argument, and the no-argument list above matches upstream git. Neither was run here.

RISKS AND FINDINGS (all outside the listed items; not fixed, as instructed):
1. `coproc NAME` followed by `while`, `until` or `if` still hides the first command of the condition from section 7. This was rc 0 before R7 and is rc 0 now. `coproc N for ...` and `coproc N ( ... )` are refused. I documented it as a residual in the reserved-word row; it is covered by the prompt and by sections 1-6. A one-line extension is possible, but bash's reserved-word parsing after `coproc NAME` is UNVERIFIED, so fail closed would be safer than dropping NAME.
2. A standalone `GIT_*` assignment segment with no command and no `export`, such as `GIT_PAGER=./x.sh; git log`, returns before git_gate runs. This is rc 0 in both the pre-R7 and R7 guards. It matters only if that variable is already exported in the agent's environment. Docs :194 ("assignment anywhere in the segment") reads broader than this.
3. Section 7 remains best-effort, and Claude Code permission matching is still UNVERIFIED.

MANUAL ACTION REQUIRED:
- Orchestrator: rerun .claude/hooks/test-hooks.sh (expect 527/0) and validate-agent-files.sh (expect PASS).
- Human architect:
  - ratify or reject the Phase 11 constitutional diff, commit, and restart the session;
  - decide whether risks 1 and 2 are accepted residuals or a later ratified fix.
- Carried forward from the reviewer note: the aws-api MCP server reports it is deprecated. The migration guide is https://github.com/awslabs/mcp/blob/main/src/aws-api-mcp-server/MIGRATION.md. This affects `.mcp.json` (factory-engineer); no change was made in R7.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: the orchestrator reruns the suite and the validator, then human constitutional ratification, then session restart.
```

## Orchestrator rerun evidence (observed)

- `.claude/hooks/test-hooks.sh`: "test-hooks: 527 passed, 0 failed".
- `.claude/hooks/validate-agent-files.sh`: "RESULT: PASS".
- `bash -n` on every `.claude/hooks/*.sh`: no failure.
- `git diff --cached`: empty.
- The sha256 values of guard-dangerous.sh, test-hooks.sh and docs/agents.md match the report.
- `.claude/.last-test-run` was last touched at 16:02:56 by dataset-engineer's `sbt check` (agent-report-20). R7 changed no Scala, build or dataset files.
- Per repair-26, there is no further code-reviewer round.
