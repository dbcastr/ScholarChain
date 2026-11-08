# Phase 11 repair 20: R4-1 to R4-5, guard fail-closed hardening (factory-engineer)

## Rerun evidence from the previous step

- `review-report-03.md` (code-reviewer, third pass): `VERDICT: REQUEST_CHANGES`.
- Production diff: no critical or major finding.
  - R2-2 is CLOSED.
  - Every production finding (F1, F2, F7, D1–D3, B1, R2-2) is closed.
  - Minor R2-3 and R2-4 stay recorded for the human.
- Hook diff:
  - R2-1 is CLOSED.
  - R3-1 is CLOSED as scoped.
  - F3 is NOT CLOSED: brace expansion reopens the reviewer fence.
  - F4, F5 and F6 stay closed.

## Findings routed (all to factory-engineer, the same unratified hook diff)

| ID | Severity | Item |
|---|---|---|
| R4-1 | critical | Unquoted brace expansion (`{x,y}`, `{a..b}`) builds options and keywords that neither the reviewer tokenizer nor sections 1–6 see. ANSI-C `$'\xHH'` and octal escapes are not decoded, so a floor keyword can be hidden in a writer command. |
| R4-2 | critical, existed before Phase 11 | normalize_segment strips only some wrappers and does not model eval, xargs, builtin, `sh -c`/`bash -c` strings, or the option forms of env, nice, command and exec. So the section 7 checks that key on the first word can be skipped: AWS inspection-only, recursive rm, and the subagent commit/tag/push gate. |
| R4-3 | minor | docs/agents.md:123 gives the wrong example of the residual risk. The real residual is a whole argument held in a variable in the denylist families. |
| R4-4 | minor | Over-block: `"${VAR}/path"`, `"${X:-/tmp}/x"`, `"$a$b"` and Scala interpolation inside heredoc bodies are refused. |
| R4-5 | minor | test-hooks.sh:301 does not show that expansion_check works, and there is no brace or ANSI-C case. |

## Orchestrator direction

- **Prefer structural fail-closed rules to more literal patterns.** Each review round has found another way to hide a keyword. Examples:
  - refuse an unquoted brace expansion in a command that touches a floor family, or in any reviewer word;
  - refuse ANSI-C escapes other than simple ones;
  - refuse any command whose first word is a known command-running wrapper, unless the wrapped command is extracted and re-checked.
- **Remaining classes:** list every bash expansion or indirection class still unmodelled, and name the layer that covers each: the settings permission prompt, or a documented residual risk.

## Gate

- `bash -n` on all hooks
- `test-hooks.sh`: exact counts, plus proof that the new cases fail against the pre-repair guard
- `validate-agent-files.sh` passes
- no sbt run
- then a code-reviewer re-review of the hook diff
