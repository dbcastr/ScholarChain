# Phase 11 agent report 15: factory-engineer, repair-17 (R2-1, guard newline bypass)

Archived verbatim by the orchestrator from the factory-engineer's final report.

Harness note: the hand-back was flagged as matching an instruction-shaped pattern (settings-json). The match comes from the report's own validation lines about `.claude/settings.json`; that file is unchanged. The text contains no directive aimed at the orchestrator.

```text
STATUS: COMPLETE. R2-1 is closed in the hook diff. The diff is unratified and uncommitted, and the human must ratify or revert it, then restart the session.
OWNER: factory-engineer
WORK ORDER: docs/agent-runs/phase-11/repair-17.md, finding R2-1 (critical). This extends the unratified F3–F6 hook diff ("Prepare diff now").

Note: the changed hooks are already on disk in /home/daniel/Projects/ScholarChain/.claude/hooks/, so they are live for any agent from now on. That was also true of the F3–F6 diff.

FILES CREATED: none. test-hooks.sh was already untracked from repair step 1. I created one stray empty file, `.claude/last.err` (output of my probe harness), and removed it.

FILES MODIFIED (this repair):
- /home/daniel/Projects/ScholarChain/.claude/hooks/guard-dangerous.sh
  1. Reviewer fence (section 8):
     - The tokenizer sets a new refuse flag N for any word containing a newline, carriage return or other control character (tab excepted).
     - Its output is framed with ASCII record separators (\036) instead of newlines, and read with `read -d $'\036'`. A segment that still contains \n or \r is refused.
     - So one quoted argument can never become two checked segments.
  2. Sections 1–7 (every agent) now live in a function, `floor_checks`. It runs first on the old flattening, unchanged. It runs again on quote-aware rewrites from a new awk walker (NL_AWK), whenever the command contains a newline, a parenthesis or a backtick and the rewrite differs from the old text.
     - Mode `flat` joins newlines inside quotes, `${ }`, `$( )`, `( )` and backticks, and removes backslash-newline the way bash does, including mid-word. This closes `ter\<NL>raform apply`.
     - Heredoc bodies stay line-separated.
     - Mode `collapse` replaces each outermost `$( )`, `( )`, `<( )` or backtick construct with the word `__CMDSUBST__`. This closes a pre-existing single-line bypass, `git -c x=$(true;true) push --force`.
     - If the walker cannot model the command exactly (case/esac, `$[`, unbalanced quotes, quotes inside `${ }`, unusual heredoc delimiters, `$(` in an unquoted heredoc body), it reports UNSURE and every newline is joined.
     - The extra passes only add blocks.
  3. Subagent git gate: the subcommand is also found on a quote-preserving word split. Before this, the single-line `git -c 'user.name=a b' commit` passed the gate.
  4. `normalize_segment` is now pure bash. See RISKS for why: it removed the per-segment forks.
  5. New 20 s fail-closed time budget (`budget_check`). `SCHOLARCHAIN_GUARD_BUDGET_TEST` can only lower it, for tests.
  6. The recursive-rm refusal now explains a `__CMDSUBST__` target. Header comments updated.
- /home/daniel/Projects/ScholarChain/.claude/hooks/test-hooks.sh
  - Line 136 fixed: it is now `sed -n "1p<NL>wc" file`, whose second line starts with an allowlisted word. It fails on the pre-repair guard.
  - 68 new cases (216 to 284). Reviewer:
    - the three failure inputs;
    - variants: double quotes, CR, `$'...'` (literal newline and `\n`), escaped CR, VT, \036, \037.
  - Every agent:
    - the writer case where terraform apply follows a quoted newline;
    - force push, reset --hard, `find -exec rm`/`-delete`, aws, gh, jq env, `sed -i` on CLAUDE.md and the test marker, subagent commit and tag;
    - nested `$( )`, backticks and `$(( ))`;
    - UNSURE fallbacks, heredoc and comment edges, single-line separators inside `$( )`, `rm -rf $(…)`;
    - time-budget fail-closed.
  - Controls that stay allowed:
    - reviewer: commands on separate lines, a line continuation, a tab in a quoted word;
    - writer: a Scala heredoc with apostrophes and `case`, loops, multi-line `python3 -c "…"`, `$(…)` uses, `diff <(…)`, `rm -rf "$(pwd)/target"`, `git -c 'core.pager=less -R' log`, `grep 'git commit'`.
  - Documented as refused for the reviewer: a quoted argument that spans lines, e.g. `grep -n "a<NL>b"` and `rg -U` with a literal newline.
- /home/daniel/Projects/ScholarChain/.claude/hooks/validate-agent-files.sh: 4 new guard probes (two reviewer splits, the writer terraform-after-newline case, and an allowed reviewer `ls<NL>git status`).
- /home/daniel/Projects/ScholarChain/docs/agents.md §7:
  - new row "Quoting, nesting, or command length cannot hide a blocked command";
  - the "Reviewer cannot write" row now lists the control-character refusal.
- /home/daniel/Projects/ScholarChain/.claude/agents/code-reviewer.md line 9: quoted arguments must stay on one line; several commands on separate lines are fine.
- CLAUDE.md: unchanged. Its descriptions are still accurate.

COMMANDS RUN:
- I developed in scratch copies under /tmp/claude-1000/-home-daniel-Projects-ScholarChain/2ead6c40-da1c-46ed-a2e2-41bda3a1f4e5/scratchpad/hooks and probed them only with synthetic JSON. Nothing under test was executed.
- I copied the three changed hooks into .claude/hooks/.
- The live guard refused one of my own shell commands, because a heredoc comment contained a force-push example. Nothing ran; I wrote those files with the Write tool instead.
- I did not run sbt.

TEST RESULTS:
- `.claude/hooks/test-hooks.sh` on the installed hooks: "test-hooks: 284 passed, 0 failed", exit 0.
- The same suite against the pre-repair guard: 243 passed, 41 failed. So the new block cases do catch the defect.
- Extra probes on the installed guard:
  - adversarial walker set: 32 of 32 blocked (the pre-repair guard allowed 29);
  - 18 legitimate multi-line writer commands: all allowed, the same as before.
- Single-line comparison over 33 commands with parentheses or backticks: 31 verdicts unchanged. Two are newly refused, both `rm -rf` of a computed `$(…)` target. The old guard never saw that target, so `rm -rf $(echo modules)` used to pass.
- sbt check: not run. No Scala changed, and the work order says only rag-engineer runs sbt.

VALIDATION RESULTS:
- `bash -n` OK and `test -x` OK for all 7 hooks.
- `jq empty` OK for .claude/settings.json and .mcp.json, both unchanged.
- `.claude/hooks/validate-agent-files.sh`: "PASS guard-probes: all synthetic allow/block probes behaved as expected" … "RESULT: PASS", exit 0.
- Frontmatter check: 18 agent files, each with name = filename, a description and an explicit tools field.

AUDIT RESULTS:
- one-writer: PASS (45 probes; ownership unchanged).
- collision: PASS (no new territory or routing).
- orphan: PASS (18 agents, all referenced in docs/agents.md).
- tool-fence: PASS (no tools changed; code-reviewer still has only Read, Grep, Glob, Bash).
- floor: PASS. Every pre-existing floor case in the suite and in the validator still blocks. The guard is stricter: the newline, nesting and timeout routes around it are closed.

AUTHORITY JUSTIFICATION:
- All changed paths are factory-engineer territory under docs/agents.md §2.
- The work is routed by repair-17 (R2-1) and the human's "Prepare diff now".
- Nothing widens any agent's tools, ownership or autonomy; every change narrows them.

COMPLETE DIFF:
- Read `git diff -- CLAUDE.md docs/agents.md .claude` plus the untracked /home/daniel/Projects/ScholarChain/.claude/hooks/test-hooks.sh (432 lines).
- Current stat, including the earlier F3–F6 work: 7 files, +701/-69; M code-reviewer.md, format-scala.sh, guard-dangerous.sh, validate-agent-files.sh, verify-tests-ran.sh, CLAUDE.md, docs/agents.md; ?? test-hooks.sh.
- I cannot give a separate patch for repair 17 alone: I edited the scratch copies in place and kept no pre-repair copy. The per-file list above describes exactly what this repair changed.

ASSUMPTIONS:
- A Claude Code PreToolUse hook that times out may not block the call. I did not verify this; the time budget makes it moot for the guard.
- Refusing quoted arguments that span lines is acceptable for the reviewer.

RISKS:
- Pre-existing, now fixed: the pre-repair guard took 54–57 s on an 80 KB heredoc against its 30 s hook timeout, because of per-segment forks. Now it takes 1.2 s; 500 KB takes about 17 s; anything that would exceed 20 s is refused.
- Residual, pre-existing, not newline-related and not fixed: quotes spliced inside a keyword still get past sections 1–7 on one line, e.g. `git pu''sh --force origin main` and `ter''raform apply -auto-approve` (both observed rc=0). The settings deny prefixes don't catch them either. Recommendation: a ratified follow-up that adds a dequoted pass.
- Over-block risk: multi-line writer commands containing case/esac or unusual heredoc delimiters have every newline joined in the extra pass, so a rule could match across lines.
- `.key` heredoc false positive (optional item 3): left unchanged. The pattern cannot tell `work.key` (attribute access) from a key-file path such as `open("server.key")` without weakening real secret-read blocking. The workaround is the Edit tool.

MANUAL ACTION REQUIRED:
- Human architect: review the diff, then ratify or revert it before the next agent run. If you accept it, commit it and restart the session.
- Decide on the quote-splicing follow-up.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: human constitutional ratification, then session restart. After that, code-reviewer re-reviews R2-1.
```

## Orchestrator rerun evidence (observed)

- `.claude/hooks/test-hooks.sh`: "test-hooks: 284 passed, 0 failed", rc=0.
- `.claude/hooks/validate-agent-files.sh`: "RESULT: PASS".
- `git diff --stat -- CLAUDE.md docs/agents.md .claude`: 7 files changed, 701 insertions(+), 69 deletions(-).
- `.claude/last.err` is absent.
