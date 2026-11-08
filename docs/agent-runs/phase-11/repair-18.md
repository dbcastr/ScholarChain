# Phase 11 repair 18: R3-1, quote-splicing bypass of the shared guard floor (factory-engineer)

## Rerun evidence from the previous step

- `agent-report-14.md` (rag-engineer, R2-2): `STATUS: COMPLETE`.
  - An exact edge count now requires cited completeness evidence.
  - The new test failed against the old rule (observed).
  - `sbt check` exit 0; rag 274 (3 ignored); all other counts unchanged.
- `agent-report-15.md` (factory-engineer, R2-1): `STATUS: COMPLETE`.
  - The newline split is closed: control characters are refused in reviewer words, segments are framed with \036, and floor checks run again on quote-aware rewrites.
  - A nested `$( )` bypass is also closed, along with a quoted `git -c` commit-gate bypass and a guard slowdown that could exceed the hook timeout.
  - Orchestrator rerun: test-hooks 284/0, validator PASS. Against the pre-repair guard the suite gives 243/41.

## Finding routed

**R3-1, security floor bypass.**
- factory-engineer disclosed it in agent-report-15 RISKS. It existed before Phase 11 and was not caused by the R2-1 fix.
- Quotes spliced inside a command keyword get past guard sections 1–7 and past the settings deny prefixes, on a single line:
  - `git pu''sh --force origin main`
  - `ter''raform apply -auto-approve`
  - factory-engineer observed rc=0 for both.
- By the phase severity scale, a floor bypass is critical. A Phase 11 full-repository review must not leave it open just because it predates the phase.

## Owner and change

- factory-engineer, continuing the same unratified hook diff (the human's "Prepare diff now").
- Add a dequoted pass so that every floor rule in sections 1–7 also sees each word with bash quote removal applied:
  - `''`, `""`, `\x` escapes, `$'..'` and `$".."` inside words;
  - command words that are entirely quoted, such as `"git" "push"`.
  - Look also at other ways to hide a keyword that bash still runs: variable or `$IFS` splicing, `\` inside a keyword, and an empty `${x}` expansion inside a keyword. Fail closed where the guard cannot model the command.
- Add regression cases and allowed controls to test-hooks.sh.
- Run `bash -n`, test-hooks.sh (exact counts) and validate-agent-files.sh. Do not run sbt.
- Edit only factory-engineer territory. Do not commit.
