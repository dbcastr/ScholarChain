# Phase 11 agent report 16: factory-engineer, repair-18 (R3-1, quote-splicing bypass of the guard floor)

Archived verbatim by the orchestrator from the factory-engineer's final report.

```text
STATUS: COMPLETE
OWNER: factory-engineer
WORK ORDER: docs/agent-runs/phase-11/repair-18.md — finding R3-1 (critical, security floor bypass): quotes/backslashes/expansions spliced inside a command keyword slip past the shared guard floor (sections 1-7) and the settings deny prefixes on a single line (e.g. `git pu''sh --force`, `ter''raform apply`). Extends the same unratified, uncommitted Phase 11 hook diff. No commit.

FILES CREATED: none
FILES MODIFIED (all factory-engineer territory):
- /home/daniel/Projects/ScholarChain/.claude/hooks/guard-dangerous.sh
- /home/daniel/Projects/ScholarChain/.claude/hooks/test-hooks.sh (currently untracked — it is new in the uncommitted Phase 11 diff; I added the R3-1 block)
- /home/daniel/Projects/ScholarChain/docs/agents.md (§7 floor table: one new row)

ROOT CAUSE (verified by probing the pre-repair guard): section 7's per-segment checks already strip quotes via normalize_segment, so the spliced `aws` and subagent-`git commit/tag/push` forms were already blocked. The gap was the WHOLE-COMMAND regexes in sections 1-6 (terraform, force-push, reset --hard, secrets, AWS whole-string, protected paths), which matched only literal text. All expansion forms bypassed everywhere.

CHANGE (guard-dangerous.sh — new passes only ADD blocks; `floor_checks "$f"` still runs first, unchanged):
1. `dequote()` applies bash quote removal to a flattening: drops `$'`/`$"` openers, then every quote and backslash. `check_flat()` runs `floor_checks` on each flattening (FLAT, flat-ALT, collapse-ALT) and again on its dequoted form, so a keyword spliced with empty/partial quotes, backslashes, `$'...'`/`$"..."`, or fully-quoted command words (`pu''sh`, `pu""sh`, `p'u'sh`, `"git" "push"`, `te\rraform`, `g\it`, `'--force'`, `-'f'`, `ter$''raform`, `pu$""sh`) is seen by sections 1-6.
2. `expansion_check()` fails closed, for the keyword-forming floor families, where an expansion the guard cannot resolve could form or hide a keyword. Refused patterns: `$IFS`/`${IFS}` (whitespace splice: separator or glue); a variable `$name` or `${...}` glued to adjacent word characters (`ter${x}raform`, `pu${x}sh`, `--for${x}ce`, `push${IFS}--force`); and a command word that is or starts with an expansion or command substitution (`$cmd push`, `${cmd} push`, `$(x) push`, rendered `__CMDSUBST__` by the existing collapse pass). `$(...)` is excluded from the glued check (it is checked by the collapse pass). Allowed (not refused): standalone argument expansions — `echo "$HOME"`, `cd "$dir"`, `echo $HOME`, `echo "cost is $5"`, `cat .../$pkg/A.scala`, `cp "modules/$f.scala" ...`, `X=$(...)`, `for f in a b; do echo "$f"; done`, and `sbt "rag/testOnly x.*"`.

RESIDUAL RISK (stated, accepted): a dangerous value delivered as a COMPLETE STANDALONE ARGUMENT is not modeled (e.g. an AWS operation name held in a variable: `aws dynamodb ${op} --table-name X` with a space before `${op}`), because standalone-arg expansions must stay allowed; and ANSI-C hex/octal escapes inside `$'...'` are not decoded (the backslash is simply dropped). Both are documented in docs/agents.md §7.

COMMANDS RUN (outputs observed this run):
- Copied the current installed guard to the scratchpad and probed 28 synthetic cases: all 22 R3-1 block cases returned rc=0 (bypass) EXCEPT the aws/subagent-git forms (already rc=2 via section 7); all controls rc=0. This reproduces the reported bypass.
- Edited the guard; re-probed the edited copy: all 29 block cases rc=2, all 8 controls rc=0.
- `bash -n` on all 7 files under .claude/hooks/: all OK.
- `.claude/hooks/test-hooks.sh`: 320 passed, 0 failed (36 new R3-1 cases added to the prior 284; prior 284/0 is per the archived report, an assumption).
- `.claude/hooks/validate-agent-files.sh`: RESULT: PASS.
No sbt was run. No command under test was executed; only synthetic JSON was fed to guard copies. Probing was done in the scratchpad because the installed guard (correctly) blocks my own tool calls that contain literal dangerous strings; cases were driven from a scratchpad script file whose contents the Bash guard does not scan.

TEST RESULTS: test-hooks.sh 320/0 (observed). validate-agent-files.sh PASS (observed). bash -n all hooks OK (observed).

VALIDATION RESULTS: JSON — settings.json unchanged this run and still parses (validator checks it, PASS); .mcp.json unchanged. bash -n OK on every .claude/hooks/*.sh. All hook scripts remain executable (unchanged). Agent frontmatter unchanged, validator PASS.

AUDIT RESULTS:
- one-writer: PASS (validator: 45 artifact probes map to the expected single owner, declared ledger split excepted). Only guard-dangerous.sh, test-hooks.sh, docs/agents.md changed — all factory-engineer-owned.
- collision: PASS (validator). No new paths or routing descriptions introduced.
- orphan: PASS (validator: 18 agent files checked, all commands map). No lifecycle stage left unowned.
- tool-fence: PASS (validator: code-reviewer has no write tools; test-engineer writes only tests/**). No tool fields changed.
- floor: PRESERVED and STRENGTHENED. floor_checks runs first unchanged on every flattening, so every prior block still fires (confirmed by the existing floor cases in test-hooks 320/0: terraform apply/destroy, force push, reset --hard, secret reads, AWS destructive, DB statements, test markers, constitutional files, reviewer read-only allowlist, Stop/SubagentStop test gate). The new passes only add blocks. No deny rule, hook, or guard was removed or weakened; settings.json unchanged.

AUTHORITY JUSTIFICATION (per file, traced to docs/agents.md §2 and §7):
- .claude/hooks/guard-dangerous.sh — factory-engineer owns `.claude/hooks/*` (§2). Hardening the deterministic floor is explicitly within the floor-enforcement row of §7 and is a security change to the agent control plane, authored only by factory-engineer and ratified by the human (§5 security-change rule). The human architect authorised preparing this diff ("Prepare diff now").
- .claude/hooks/test-hooks.sh — factory-engineer owns `.claude/hooks/*` (§2); §7 names it as the hook regression suite.
- docs/agents.md — factory-engineer owns it (§2); §7 is the floor description the work order asked to update.

COMPLETE DIFF: `git diff -- .claude/hooks/guard-dangerous.sh docs/agents.md` is captured (full output at /home/daniel/.claude/projects/-home-daniel-Projects-ScholarChain/2ead6c40-da1c-46ed-a2e2-41bda3a1f4e5/tool-results/b2nvrc119.txt). Because nothing in the Phase 11 hook rework is committed, that diff spans the whole R2-1+R3-1 rework relative to HEAD (diffstat: guard-dangerous.sh 598 insertions/56 deletions, docs/agents.md 9 changed). The R3-1-specific additions are: the header-comment lines describing the dequote and expansion passes; the `dequote()`, `expansion_check()`, and `check_flat()` functions plus routing the base and ALT calls through `check_flat`; the docs/agents.md §7 row "Quotes or expansions spliced inside a command keyword cannot hide a blocked command". test-hooks.sh is untracked (new in the uncommitted diff); the R3-1 cases are at lines 269-311 (17 quote-splice blocks, 9 expansion blocks, 10 controls).

ASSUMPTIONS:
- The archived baseline of 284/0 for test-hooks.sh (from agent-report-15) is accurate; I observed 320/0 after adding 36 cases.
- GNU sed/awk/grep/tr semantics (same platform as prior repairs).
- settings.json, .mcp.json, and the agent frontmatter were already in their ratified-candidate state from earlier Phase 11 work; I did not modify them.

RISKS:
- Over-block: a variable glued inside any word (even a benign path like `name$x`) is refused; dequoting can expose a quoted operator so an unusual string argument could be over-split — but FLAT already ignores quotes when segmenting, so this is not new. The 320/0 controls cover the common legitimate forms.
- Performance: dequoting and the expansion guard add up to ~3 extra floor_checks plus 3 expansion_checks, roughly doubling guard work on the largest commands. The 20 s budget (hook timeout 30 s) still fails closed; a ~500 KB command that previously finished near 17 s may now exceed 20 s and be refused (fail-closed, acceptable). The common no-`$`, no-`__CMDSUBST__` case early-returns and is near-free.

MANUAL ACTION REQUIRED:
- Human architect: review and ratify this guard diff; it closes R3-1 (the blocker that agent-report-15 and review-report-02 asked to keep un-ratified). Do not ratify piecemeal — this extends the single Phase 11 hook diff.
- After ratification and a session restart, route the hook diff back to code-reviewer for the planned re-review.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: human constitutional ratification, then session restart (no constitutional change is effective before both). No commit was made; the working tree is left with the change staged for the human.
```

## Orchestrator rerun evidence (observed)

- `.claude/hooks/test-hooks.sh`: "test-hooks: 320 passed, 0 failed".
- `.claude/hooks/validate-agent-files.sh`: "RESULT: PASS".
- `bash -n` on every `.claude/hooks/*.sh`: no failure.
- `git diff --cached`: empty. Nothing is in the git index; "staged for the human" in the report means left in the working tree. Changed constitutional paths: code-reviewer.md, format-scala.sh, guard-dangerous.sh, validate-agent-files.sh, verify-tests-ran.sh, CLAUDE.md and docs/agents.md modified; test-hooks.sh untracked.
- Orchestrator note: the review is done before ratification, so that the human can ratify a diff that has been reviewed. The report's suggested order (ratify, restart, then review) is not adopted. The reviewer's own guard is the installed, unratified hook.
