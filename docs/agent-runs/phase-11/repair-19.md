# Phase 11 repair 19: code-reviewer re-review of R2-1, R2-2 and R3-1

## Rerun evidence from the previous step

- `agent-report-14.md` (rag-engineer, R2-2): `STATUS: COMPLETE`, `sbt check` exit 0, rag 274 (3 ignored).
- `agent-report-15.md` (factory-engineer, R2-1): `STATUS: COMPLETE`. Orchestrator rerun: test-hooks 284/0.
- `agent-report-16.md` (factory-engineer, R3-1): `STATUS: COMPLETE`.
  - `dequote()` plus `check_flat()` run the floor rules again on the command after quote removal.
  - `expansion_check()` refuses `$IFS`, variables glued inside a word, and commands named by an expansion.
- Orchestrator rerun: test-hooks 320/0, validator PASS, `bash -n` OK, git index empty.
- Residual risks disclosed by factory-engineer:
  - a whole argument held in a variable (e.g. `aws dynamodb ${op}`);
  - ANSI-C hex and octal escapes are not decoded;
  - the `.key` heredoc false positive.

## Owner and change

- code-reviewer, fresh context, read-only. No sbt and no writes.
- Scope:
  - the complete constitutional hook diff against HEAD: `git diff -- CLAUDE.md docs/agents.md .claude`, plus the untracked `.claude/hooks/test-hooks.sh`;
  - the R2-2 rag diff: Synthesis.scala, PromptTexts.scala, prompts/answer-synthesis/*-v2, and the rag tests.
- The verdict is archived as `review-report-03.md`.
