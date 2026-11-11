# Phase 12: ratification of the D4 constitutional change

- **Date:** 2026-11-10
- **Decision:** The human architect ratified the D4 guard and settings change in the session ("i ratify").
- **Scope:** the eight factory-engineer files in `agent-report-05.md`. They were approved by code-reviewer in `review-report-04.md`, and the open items are listed in `repair-06.md`.
- **Commit:** none separately. The change is committed as part of the Phase 12 commit by the human.
- **Effective:** after the Claude Code session restarts, which loads the new `.claude/settings.json`. The hook scripts were already live in the working tree.
- **Not included:** the pre-existing `_lib.sh` fail-open fix (guard-dangerous.sh). It was not requested, and would need its own ratified change.

## Next, after restart

Run step 2 of `repair-05.md` (storage-engineer: D2 S3Layout and the D5 loader entry points). Then steps 3 to 8 in order.

First action after restart: check the possible reviewer over-block noted in `repair-06.md` item 2 (`grep -n <word> scripts/cleanup.sh` as code-reviewer).
