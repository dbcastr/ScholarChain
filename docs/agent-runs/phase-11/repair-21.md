# Phase 11 repair 21: code-reviewer re-review of the hook diff after R4

## Rerun evidence from the previous step

- `agent-report-17.md` (factory-engineer, R4-1 to R4-5): `STATUS: COMPLETE`.
- Brace expansion:
  - The reviewer refuses any unquoted brace.
  - The shared floor runs its rules again on a glued variant and a separated variant.
- ANSI-C: non-trivial escapes are refused.
- Wrappers:
  - `check_cmd_segment` extracts and re-checks the inner command of eval, xargs, `sh -c` and similar, recursively to depth 4.
  - It fails closed on option-form wrappers.
- The over-block on glued variables is reduced.
- The table of shell expansion classes is mirrored in docs/agents.md §7.
- Orchestrator rerun: test-hooks 366/0, validator PASS, `bash -n` OK, git index empty.
- Against the pre-repair guard, each new critical case was allowed (rc 0); on the new guard, each is blocked (rc 2).

## Owner and change

- code-reviewer, fresh context, read-only.
- Scope: the complete constitutional diff against HEAD, plus test-hooks.sh. Focus on R4-1 to R4-5 and on whether F3 is now closed.
- The production diff was approved in review-report-03 and is out of scope, unless something outside the constitutional scope changed after review-report-03.
- The verdict is archived as `review-report-04.md`.
- If this round still finds a critical bypass, the orchestrator escalates to the human. The human then decides between more hardening in Phase 11 and ratifying with documented residuals.
