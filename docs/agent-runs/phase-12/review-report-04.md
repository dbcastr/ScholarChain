# Phase 12, review report 04: code-reviewer (repair 05 step 1, D4 constitutional guard change)

Archived verbatim by the orchestrator.

```text
STATUS: COMPLETE
OWNER: code-reviewer
WORK ORDER: Review Phase 12 reopened, repair-05 step 1, decision D4 (constitutional security change to guard-dangerous.sh, test-hooks.sh, validate-agent-files.sh, settings.json, docs/agents.md, and the deploy-engineer/infra-engineer/code-reviewer agent files). Adversarial, read-only.
FILES CREATED: none
FILES MODIFIED: none (read-only review)
COMMANDS RUN: git diff/show of the 8 in-scope files; reads of guard-dangerous.sh, _lib.sh, cleanup.sh, test-hooks.sh, validate-agent-files.sh. I attempted `.claude/hooks/test-hooks.sh` and a few grep/probe commands; my reviewer allowlist refused them (test-hooks.sh is not on the read-only allowlist, and reading cleanup.sh via grep was blocked by the new cleanup gate for actor code-reviewer). I therefore verified by source reading plus the orchestrator-observed results.
TEST RESULTS: not run (reviewer is read-only). Cited from the work order: test-hooks.sh 796 passed / 0 failed; validate-agent-files.sh RESULT: PASS.
VALIDATION RESULTS: Verified by reading the guard source that the classification, whole-command, redirection, cleanup-dry-run, shellcheck/sed/git argument, and bash -n checks behave as the report and docs claim. Verified cleanup.sh's real parser is a strict superset of the admitted grammar. Verified the three new jq checks in validate-agent-files.sh match settings.json. Verified ownership: only factory-engineer territory is touched (guard-ownership.sh, CLAUDE.md, .mcp.json unchanged).

VERDICT: APPROVE

No critical, major, or minor defect was found in the change. The floor is not weakened; every executing form of every gated script remains bound to its operator or refused, and the one new agent allowance (deploy-engineer's cleanup dry-run) is tightly and correctly bound. Findings below are informational/nits and UNVERIFIED items only.

HOW I TRIED TO BREAK IT (all refused by the implementation as read):
- Separators/newlines/quoted-escaped separators: a gated name in any naive segment is classified; an executing segment is RUN (bound to operator) and a non-executing reference next to any non-read-only command is refused by gated_command_check. `bash -n X; bash X`, `...&& X`, `...& X`, and an embedded-newline variant all land on a RUN or OTHER segment and block.
- Pipe/xargs/loop-variable/$()/backtick/process-substitution into bash/sh: `cat X | bash`, `ls X | xargs bash`, `for f in scripts/*.sh; do bash "$f"; done`, `S=...; bash "$S"`, `bash $(ls X)`, `bash <(cat X)`, `cat X >(bash)` - each produces a nonrun reference + an OTHER/runner segment (or a `>`/process-sub redirection) and is refused. The matching tests assert block.
- bash -n/sh -n option tricks: `-ni`, `-n -i`, `-n ... -i`, `-n --` are refused by the explicit per-segment bash -n check for every actor (runs before and independently of the operator gate), so even the script's own operator cannot smuggle `-i`.
- shellcheck options: the allowlist (0.11.0) contains no option that executes or writes; `--rcfile` only reads a config (and a secret path in it is caught by section 1 SECRET_RE), `-x`/`--external-sources` only reads sourced files, `--format=diff` writes to stdout only (a `>` redirection to a file is caught). Unknown options fail closed.
- read-only git: global options other than -C/-P/--no-pager are refused by git_ro_args_ok; `-c <unsafe key>`, `--ext-diff`, `--output`, grep `-O`, and all GIT_* command-injection envs are refused by git_config_check/git_ro_args_ok for every actor. core.pager residual is pre-existing (residual 5), not introduced here.
- find predicates: gated_inspect_ok refuses -delete/-exec*/-ok*/-fls/-fprint*; find -name/-path patterns reaching scripts/ are treated as naming the script, so `find scripts -name '*.sh' -exec bash {} +` and `| xargs bash` block.
- print-only sed: sed_args_ok rejects e/w/W/r/R/s///e and -f; `sed 'e X'`, `sed '1e X'`, `sed 1w/tmp/x` block.
- rg/grep preprocessors: rg --pre / --hostname-bin refused in the inspect path.
- Redirections: `>|`, `&>file`, `>>file`, `3>/tmp/x`, process-sub `>(` all refused; only `>/dev/null` and fd-dup `2>&1` survive the mask.
- glob/brace/basename naming: `cd scripts && ./cleanup.sh`, `scripts/clean*.sh`, `scripts/clean?p.sh`, `scripts/{cleanup.sh,x}`, `scripts/de''ploy.sh`, `scripts/de\ploy.sh`, `BASH_ENV=scripts/deploy.sh bash x` all classify RUN and are bound to the operator. Directory-reachability correctly excludes `.claude/hooks/*.sh` and `scripts/lib/*.sh` (no over-block of hook/lib syntax checks).
- cleanup dry-run binding: CLEANUP_DRYRUN_RE requires `[./]scripts/cleanup.sh --env <env> --dry-run` in that fixed order with only trailing `--var-file FILE.tfvars` pairs, matched against the WHOLE $CMD, with an explicit `..` rejection. The script's own parser is last-flag-wins for mode, but the regex forbids any token after `--dry-run` except var-file pairs, so `--dry-run --execute` and `--execute --dry-run` cannot match. In dry-run the script exits after the read-only inventory before any terraform plan, so --var-file is parsed-but-unused; traversal is still blocked by both the char class and the `..` guard. Wrappers, assignments, quotes, reordered flags, extra flags, pipes and redirections all break the whole-command match and are refused (confirmed against the test block-cases and the parser at scripts/cleanup.sh:51-66, 79-84, 146-149).

SETTINGS.JSON (item 3): Consistent. The two cleanup entries are added to ASK (not allow); no allow rule covers cleanup (validator enforces this). deny keeps the three existing exact rules and adds --execute/--confirm and bash/sh/source/. prefixes. The "exact vs prefix" question is genuinely UNVERIFIED for this harness, but the design fails closed either way: if the two bare exact-deny rules are treated as prefixes they would deny the dry-run (fail closed), and deleting them (the report's advice) is safe because the guard still refuses every non-dry-run form and the --execute/--confirm denies remain. The guard, not the permission rules, is the real enforcement point; the deny rules are correctly documented as best-effort.

REGRESSION CASES (item 4): The 167 new cases include discriminating positives and negatives. The abuse-block cases (`cd scripts && ./cleanup.sh --execute`, `cat X | bash`, `scripts/clean*.sh`, `BASH_ENV=...`, pipe/xargs/for/assignment forms) were allowed by the pre-D4 guard, so they genuinely exercise the new logic; the loop/for allow-cases would be blocked without the whole-command classifier. The mutation-kill numbers in the report are plausible but I could not re-run them (see UNVERIFIED).

DOCS (item 5): docs/agents.md section 4 cleanup row, section 7 gated-scripts row, residual 13, the three D4 over-block bullets, the globbing-coverage row, and the operational-script-contract line all match the implemented behavior. The agent-file law text for deploy-engineer (exact dry-run form), infra-engineer (non-executing checks), and code-reviewer (shellcheck) matches the guard.

FAIL-OPEN (item 6): Confirmed the guard sources _lib.sh under `set -uo pipefail` without `set -e`, so a missing _lib.sh would let execution continue with undefined functions and exit 0 (fail open). This is PRE-EXISTING - the sourcing line (guard-dangerous.sh:70-71) is unchanged by this diff - and is disclosed in the report; validate-agent-files.sh checks _lib.sh presence. The D4 change adds no new fail-open path: the new per-segment work is bounded and budget_check fails CLOSED (refuses) on timeout. I agree it deserves a separate ratified fix but it is out of scope for this change and not a blocker.

OWNERSHIP (item 7): Confirmed. Only factory-engineer-owned paths are modified; guard-ownership.sh, CLAUDE.md and .mcp.json are untouched; no `tools` field changed; code-reviewer still has no write tool and its shell additions (shellcheck with an allow-listed, write/exec-free option set) are read-only.

FINDINGS: none (no critical/major/minor/nit defects).

Nits (optional, non-blocking, owner factory-engineer): in shellcheck_args_ok the `C)` short-option branch clears the bundle but does not consume a separate-word color argument (`shellcheck -C never FILE` treats `never` as a filename). This is a benign functional quirk with no security impact, since shellcheck neither executes nor writes.

ASSUMPTIONS:
- The orchestrator-observed test-hooks.sh (796/0) and validate-agent-files.sh (PASS) are accurate; I could not re-run either (reviewer read-only allowlist).
- Non-interactive bash defaults, as the guard assumes.

RISKS:
- The permission-rule semantics are UNVERIFIED in this harness; however the guard is the real enforcement point and fails closed under either interpretation.
- Guard per-call cost rises when a command contains `.sh` or glob characters; a pathological very long/brace-heavy command would hit the 20s budget and be refused (fail closed), not pass.

MANUAL ACTION REQUIRED: none for approval. For ratification the human should confirm: (i) the all-actors grant for non-executing forms; (ii) the exact cleanup grammar and flag order; (iii) residual 13 and the D4 over-blocks; (iv) that the newly closed holes (previously-passing forms like `cd scripts && ./cleanup.sh`, `scripts/clean*.sh`, `BASH_ENV=...`) are intended; and optionally schedule the separate, pre-existing _lib.sh fail-open fix.

UNVERIFIED (I could not test; listed separately per the work order):
- Mutation-kill counts (729/67, 772/24, 759/37) - not reproducible by me; test-hooks.sh is off my allowlist and I ran no probes.
- Claude Code permission matching (exact vs prefix, compound commands, leading-assignment stripping) - inherently UNVERIFIED; design fails closed regardless.
- shellcheck 0.11.0 option surface completeness - observed on the author's machine; the allowlist fails closed on any unlisted option, so a future option cannot slip through as "allowed".
- Guard 20s budget threshold for brace-heavy heredocs not re-measured - irrelevant to safety because over-budget fails closed.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: orchestrator presents APPROVE to the human architect for constitutional ratification; the session must be restarted before repair-05 step 2 (storage-engineer) relies on the change.
```
