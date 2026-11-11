# Phase 12, repair 06: step 1 (D4 guard change) outcome

- **Owner:** factory-engineer (`agent-report-05.md`).
- **Review:** code-reviewer, **APPROVE** (`review-report-04.md`).

## Change

Eight constitutional files: `guard-dangerous.sh`, `test-hooks.sh`, `validate-agent-files.sh`, `settings.json`, `docs/agents.md`, and the deploy-engineer, infra-engineer and code-reviewer agent files. Diffstat: +643/-90.

1. **Read-only checks.** Every actor may run non-executing checks on gated scripts: `bash -n`, `sh -n`, allow-listed `shellcheck`, and read-only readers. A command that names a gated script may contain only read-only commands, and may not redirect output to a file.
2. **Cleanup dry-run.** deploy-engineer may run exactly `scripts/cleanup.sh --env <env> --dry-run [--var-file X.tfvars]...`, under an `ask` prompt.
3. **Holes closed.** These execution routes previously passed and are now refused:
   - `cd scripts && ./cleanup.sh`;
   - globs and braces that name a gated script;
   - pipes into `bash` or `xargs`;
   - loop variables and assignments;
   - `BASH_ENV=`;
   - `find -exec`;
   - `git difftool -x` and `rg --pre`;
   - the `--dry-run --execute` ordering in the old cleanup rule.
4. **Residual and over-blocks.** A new residual 13 (a gated script not named in the command text) and the D4 over-blocks are documented in docs/agents.md section 7.

## Evidence

- Orchestrator-observed: `.claude/hooks/test-hooks.sh` gave `test-hooks: 796 passed, 0 failed`; `.claude/hooks/validate-agent-files.sh` gave `RESULT: PASS`; the constitutional diffstat is 8 files changed, 643 insertions, 90 deletions.
- Reported by factory-engineer: mutation checks. Against the original guard, 67 failed; with the whole-command rule disabled, 24 failed; with the inspection allowance removed, 37 failed.

## Open items for the human

1. **Ratification of D4.** Confirm:
   - the all-actors grant for non-executing forms;
   - the exact cleanup grammar;
   - residual 13 and the over-blocks;
   - that the newly closed holes are intended.

   Then restart the session before step 2.
2. **Possible over-block (orchestrator observation; the reviewer did not list it as a finding).** code-reviewer reports that a grep reading `scripts/cleanup.sh` was refused for its actor. D4(a) intends read-only readers to be allowed for every actor. The exact command was not recorded, so the cause is unknown. It could be the reviewer's stricter allowlist, or a pattern containing a blocked word. Check this after restart. If it recurs with a plain `grep -n <word> scripts/cleanup.sh`, it goes back to factory-engineer.
3. **Nit (factory-engineer, optional).** `shellcheck -C never FILE` treats `never` as a file name. This has no security impact.
4. **Pre-existing, separate fix (factory-engineer, needs ratification).** `guard-dangerous.sh` fails open if `_lib.sh` is missing. code-reviewer confirmed this from the source.
5. **Settings caveat.** If, after restart, Claude Code denies deploy-engineer's dry-run because it reads the exact deny rules `Bash(./scripts/cleanup.sh)` and `Bash(scripts/cleanup.sh)` as prefix rules, deleting those two rules is safe (review-report-04). The guard still refuses every other form.

## Next

Step 2, storage-engineer, starts after ratification and the session restart.
