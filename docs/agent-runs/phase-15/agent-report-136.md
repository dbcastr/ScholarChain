# Phase 15 agent report 136: infra-engineer, review-report-39 minor finding and nits (work order 117, second follow-up)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

## Orchestrator verification
- `git diff HEAD -- scripts infra | sha256sum` = 41eaa331ab8a002adb66eaac91c966a5c399c0eebee3acf16602bb21091f8b93.
- scripts/tests/test-experiment-query-set.sh sha256 50c01d44c24deda4c705b6a828d698a56c190fd7f9197955564ba87c7405bffd.
- The orchestrator read run-experiment.sh:455-460. `leak_scan_done=true` is now the last line of failed_leak_scan, after the `leak_hits=` assignment and the reason update. The fix is confirmed by inspection, with no further review round (orchestrator's decision for a one-line move).

STATUS: COMPLETE
OWNER: infra-engineer

## Change (scripts/** only)
- **Minor:** an interrupted scan reruns in the guard's writer. New test: the driver's first scan sends itself SIGTERM, and the guard's writer then rescans and reports "interrupted by signal TERM … at rescanned.jsonl:9 … the human decides before committing".
- **Nit 1:** `_sc_run_on_exit` uses a private `_sc_guard_reason`, so hit locations are printed once (test: `evidence.jsonl:1` appears exactly once).
- **Nit 2:** the docs give the questionsSha256 grammar as `\A[0-9a-f]{64}\z`.
- **Mutation check:** the old flag order fails 4 checks; the old variable name fails the once-only check.
- **Tests:** query-set 243/0, experiment-lib 146/0, cli-ops 102/0, script-docs 100/0. bash -n and shellcheck clean.
- No raw-line schema change.
