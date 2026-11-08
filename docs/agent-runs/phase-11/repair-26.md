# Phase 11 repair 26: micro-fix R7 (N11–N16 and the rm `..` path), no further review round

## Rerun evidence from the previous step

`review-report-06.md` (code-reviewer, narrow check): `VERDICT: REQUEST_CHANGES`, for the hook diff only.

- **N10 and the datasets diff:** approved.
- **R6 closes:** N1, N2(a), N2(c), N2(d), N2(e), N4, N6, N8 and N9.
- **Regressions against the pre-R6 guard (not against HEAD):**
  - N11: a shell with an earlier c-bundle followed by `-c`.
  - N13: a git global `-c` after `--attr-source` or `--shallow-file` given a separate argument.
- **Major gaps:**
  - N12: `-c` followed by option words, inline or from xargs input.
  - N14: `NAME+=` leading assignments.
  - N15: `coproc NAME {…}`.
- **Minor:** N16, docs wording.
- **Pre-existing, outside scope:** the rm allowlist accepts `target/..`.

## Human decision (AskUserQuestion answer, this session)

**"Micro-fix, no new review."**
- factory-engineer applies the reviewer's exact fixes for N11–N16 and the rm `..` path, adds cases, and makes docs/agents.md §7 match.
- The orchestrator reruns test-hooks.sh and the validator.
- There is no further code-reviewer round. The phase then goes to the human for ratification.

## Owner and change: factory-engineer (R7)

| Finding | Change |
|---|---|
| N11 | After the shell c-bundle, fail closed if the next word starts with `-` or `+`, or if a second c-bundle appears. |
| N12 | Applies to the inline form and to the xargs-supplied form (`-c --`). Same rule as N11. |
| N13 | Add `--attr-source` and `--shallow-file` to the skip lists of git_config_check and git_subcommand, or fail closed on any unknown long global option written without `=`. Prefer failing closed. |
| N14 | Accept `\+?=` in ASSIGN_RE, ASSIGN_ONLY_RE, git_gate's strip pattern and every GIT_* environment pattern. |
| N15 | After `coproc`, also drop a NAME that is followed by `{`. |
| N16 | Docs wording. |
| rm `..` | Refuse any `..` path component in the recursive-rm allowlist. |

Every item gets regression cases. The gate is `bash -n`, test-hooks.sh (exact counts) and the validator. No sbt.
