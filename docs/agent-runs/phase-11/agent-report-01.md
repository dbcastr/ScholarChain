# Phase 11 agent report 01: factory-engineer, repair step 1 (F3, F4/U1, F5, F6)

Archived verbatim by the orchestrator from the factory-engineer's final report.

```text
STATUS: COMPLETE (the constitutional diff is ready for human ratification; nothing is committed)
OWNER: factory-engineer
WORK ORDER: Phase 11 repair step 1. Fix review findings F3, F4 (with U1), F5 and F6 against my hooks (docs/agent-runs/phase-11/review-report.md, repair-01.md). Add regression cases, run the validations, and stop for ratification.

Important: the hook files are already on disk in .claude/hooks/, so they are live for any agent run from now on, even though they are not ratified. The human must ratify or revert before the next agent runs, then restart the session.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/.claude/hooks/test-hooks.sh (341 lines, executable): the regression suite with 216 cases. It feeds synthetic JSON input to the hooks and never executes the commands under test. The formatter and test-gate cases run in throwaway fake repositories with a fake `sbt` on PATH.

FILES MODIFIED (git diff --stat: 7 files, +463/-49):
- .claude/hooks/guard-dangerous.sh (+331 lines; F3, F6)
  - New section 8 is the code-reviewer fence. It uses a quote-aware tokenizer (awk) that models bash quoting, escapes, comments, `$( )`, `( )`, the separators `; | & newline`, and redirections.
  - It refuses outright anything it cannot model exactly: heredocs, backticks, `${...}`, `$'...'`, `case`, and unbalanced quotes.
  - It also refuses variable expansion and command substitution (both can inject an option such as `-o` into an allowed command), globs that start with a wildcard (a file named `-o.txt` would be read as an option), and any write redirection other than to /dev/null, including `>&file`, `<>` and `>(...)`.
  - Per-command argument checks:
    - sort: refuses `-o`, any short bundle containing `o`, `--o*`, `--co*` (compress-program).
    - uniq: refuses a second operand (handles `--` and the arguments of -f/-s/-w).
    - tree: refuses `-o` and `-R`.
    - find: refuses `-delete`, `-exec*`, `-ok*`, `-fls`, `-fprint*`.
    - rg: refuses `--pre`, `--pre-glob`, `--hostname-bin`.
    - git: refuses `--ou*` (except the exact `--output-indicator-{new,old,context}=` forms) and `--ext-diff`; git grep also refuses `-O` in any bundle and `--op*`.
    - file: refuses `-C`/`--compile`. date: refuses `-s`/`--set`. printf: refuses `-v`.
    - bash -n: every remaining argument must be a file (`-i` would make bash ignore `-n`).
    - python3: only `-I -m json.tool` with at most one operand (a second operand is an output file).
    - terraform: refuses `-write`.
    - sed (new): the script must parse as print-only (p, =, l, q, Q with line, `$` or `/regex/` addresses). Refuses `-i`, `--in-place`, `-f`, and the w, W, e and r commands.
  - The old naive segmentation for every actor now also splits on a lone `&`. Before, `ls & git commit` and `ls & rm -rf modules` slipped through. Sections 1-7 still use that naive segmentation, so no existing block was weakened.
  - WRITE_RE, which protects the constitutional files from writer agents, now also catches: `sort -o`, `uniq IN OUT`, `tree -o/-R`, `--output`, `git -O`, `rg --pre`, find write/exec actions, interpreters (python, perl, ruby, node and similar), `sh`/`bash -c` or running a script, `xargs`, `curl`, `wget`, `tar`, `rsync` and others, plus escaped forms such as `m\v`.
  - Three read-only invocations are exempted from that check, each matched only up to a command boundary: the validator itself, `bash -n FILE...`, and single-operand `python3 -m json.tool`.
  - New rule for everyone: `jq env` and `$ENV` are refused (they dump the environment).
- .claude/hooks/format-scala.sh (+148 lines; F4)
  - Formats a private copy under target/format-scala/<unique>/<repo-relative path>. Mirroring the path keeps the .scalafmt.conf fileOverride dialect.
  - Uses one project, `<owning project>/scalafmtOnly "<copy>"` (no aggregation), or the scalafmt CLI. The path is quoted and checked against a safe character set.
  - It never starts an sbt server; it uses one only if project/target/active.json shows one running.
  - The result is applied by atomic rename only if all hold: the formatter succeeded, the output is non-empty, it differs from the file only in whitespace, `*`, `,` or letter case, and the file is unchanged since the snapshot.
  - A late write after a timeout can only reach the private copy.
  - Afterwards it checks the real file. If it is empty or a truncated prefix, the snapshot is restored and the agent is warned with exit 2. Any other unexpected change is reported, not overwritten.
  - It still exits 0 with no action when no Scala file changed (floor kept).
- .claude/hooks/verify-tests-ran.sh (+14/-1; F5): reads agent_type and exempts only code-reviewer, with a notice. Missing or invalid input counts as the orchestrator and stays gated. The gate for implementers and the orchestrator is unchanged, and the existing FAILED path (attempt marker newer than the changes) is kept.
- .claude/hooks/validate-agent-files.sh (+9): 8 new guard probes (5 reviewer bypasses refused, 3 legitimate reads allowed).
- .claude/agents/code-reviewer.md (line 9): the shell allowlist text now matches the new fence (sed -n, `python3 -I`, quoting guidance).
- docs/agents.md §7: the reviewer, formatter and test-gate rows describe the new behaviour; new row for test-hooks.sh.
- CLAUDE.md: one row in the Commands table for test-hooks.sh.
- .claude/settings.json and .mcp.json are unchanged.

COMMANDS RUN:
- Read the hooks, settings, review report and repair records; disassembled the sbt-scalafmt 2.6.2 jar with javap in the scratchpad.
- Developed and tested every hook as a scratch copy first, then copied them into .claude/hooks/.
- One one-off `sbt --no-server -batch` run of scalafmtOnly on throwaway probe files under target/format-scala/u1-probe (exit 0). The probes were deleted afterwards; no sbt process or server is left running and active.json does not exist.
- Ran the validator, `bash -n` and `test -x` on every hook, `jq empty` on the settings and .mcp.json, and test-hooks.sh.
- The live guard refused two of my own commands because their text contained trigger strings (find with -delete in a heredoc, and a touch next to the marker file names). Nothing ran. I wrote those files with the Write/Edit tools instead.

TEST RESULTS:
- `.claude/hooks/test-hooks.sh` on the installed hooks: "test-hooks: 216 passed, 0 failed", exit 0.
- What it covers:
  - Every listed F3 bypass and its variants is refused for code-reviewer.
  - The required reads are allowed: `grep -e "a\|b"`, `sed -n 1,20p file`, `git diff --stat`, `rg 'x)$' .`, plus about 35 others.
  - The new WRITE_RE forms, the existing floor blocks, the format-scala safety paths (empty, newline-only, truncated, failed, real file clobbered, concurrent edit, no server, owning-project scoping and quoting, non-Scala file), and the test gate for code-reviewer, implementers, orchestrator, invalid input and the attempt/pass markers.
- sbt check: not run. No Scala source changed.

VALIDATION RESULTS:
- validate-agent-files.sh: "RESULT: PASS", exit 0 (including "guard-probes: all synthetic allow/block probes behaved as expected").
- bash -n and test -x: OK for all 7 hooks.
- `jq empty .claude/settings.json` OK; `jq empty .mcp.json` OK. Settings were not touched.

U1 (root cause of the empty JsonBody.scala): I confirmed the mechanism but could not prove it is what happened in Phase 10, because there is no Phase 10 log.
- The bytecode shows scalafmtOnly does not filter files by project. Each task reads the file, formats it, and if the result differs, writes it back with a non-atomic truncate-then-write.
- In the probe run, a root-level scalafmtOnly started 10 parallel per-project tasks on one file, and 3 of them rewrote it. The scoped `sparkAnalytics/scalafmtOnly` rewrote it once.
- An empty input was rewritten as a single "\n".
- So a task that reads during another task's truncate window writes back a near-empty file. The new hook removes all three conditions (scoped command, private copy, verified atomic apply).

AUDIT RESULTS:
- one-writer: PASS (45 probes, ownership map unchanged).
- collision: PASS (no new territory or routing).
- orphan: PASS (18 agents, all referenced; test-hooks.sh is documented in docs/agents.md and CLAUDE.md).
- tool-fence: PASS (no agent tools changed; the reviewer has no write tools, and its shell fence is stricter).
- floor: PASS. All existing blocks still hold (re-run in the regression suite and the validator probes): terraform apply/destroy, force push, secret reads, destructive AWS, marker writes, gated scripts, subagent commits, the PreToolUse guard, the Stop gate for implementers, and the formatter exiting harmlessly.

AUTHORITY JUSTIFICATION:
- All changed paths are factory-engineer territory in docs/agents.md §2 (.claude/hooks/*, .claude/agents/*, docs/agents.md, CLAUDE.md).
- The work is routed by the human decision "Prepare diff now" for F3-F6 in repair-01.md.
- No tools, ownership or autonomy were widened. Every change narrows what an agent can do, except the code-reviewer exemption from the Stop gate, which the work order explicitly requested for F5.

COMPLETE DIFF: run `git diff -- CLAUDE.md docs/agents.md .claude` and read the untracked file /home/daniel/Projects/ScholarChain/.claude/hooks/test-hooks.sh. Status: M code-reviewer.md, format-scala.sh, guard-dangerous.sh, validate-agent-files.sh, verify-tests-ran.sh, CLAUDE.md, docs/agents.md; ?? test-hooks.sh. The per-file summaries are above.

ASSUMPTIONS:
- F5: the orchestrator stays gated, because it can run `sbt check` and so record the FAILED path. Limiting the gate to the files the stopping agent changed would need per-agent write tracking; I did not build that.
- The JSON-pretty-print form allowed for the reviewer is now `python3 -I -m json.tool` (without `-I`, Python loads modules from the current directory). `jq` is still allowed.

RISKS:
- Format-on-write now runs only if the scalafmt CLI is installed or an sbt server is already running. Neither is true here today, so formatting falls to `sbt fmt` before `sbt check`, which still enforces it. This is a deliberate behaviour change: the hook no longer starts an sbt server, which used to linger alongside agents' sbt runs.
- The reviewer allowlist is stricter, so some previously working reviewer commands are now refused (for example `wc -l $(git ls-files)`, `cat *.md`, heredocs). The refusal message names the allowed form.
- Residual: `git -C <dir>` on a repository whose .git/config was planted by a writer agent could still run configured hooks or filters.
- WRITE_RE remains a best-effort denylist for writer agents. The real fences are guard-ownership.sh and the reviewer's default-deny allowlist.

MANUAL ACTION REQUIRED:
- Human architect: review the diff and ratify or revert it before the next agent runs; commit if accepted, then restart the Claude Code session.
- Decide whether the format-on-write behaviour change above is acceptable.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: human constitutional ratification, then session restart; after that, code-reviewer re-reviews this diff as part of repair-02 step 9.
```

## Orchestrator rerun evidence (observed in the orchestrator session after the agent returned)

- `git diff --stat -- CLAUDE.md docs/agents.md .claude`: 7 files changed, 463 insertions(+), 49 deletions(-); plus untracked `.claude/hooks/test-hooks.sh`.
- `.claude/hooks/validate-agent-files.sh`: "PASS guard-probes: all synthetic allow/block probes behaved as expected" … "RESULT: PASS".
- `.claude/hooks/test-hooks.sh`: "test-hooks: 216 passed, 0 failed".
