# Phase 15 work order 98: experiment-engineer, fix review-report-32 findings 1, 5 and 6 (derive.py v11)

Issued by the orchestrator on 2026-11-26.

## Fixes (experiments/tools/derive.py, test_derive.py, README.md)
1. **Finding 1 (major):** when execution-history.json, emr-steps.json or requests.csv (or any raw file a reader depends on) is unreadable, every count derived from it is null, never 0. That covers:
   - execution failureEvents and states;
   - C embedWorkSessions, sessionReruns, embedWorkActiveSeconds and the embed_work_sessions_active_history column;
   - A/B emr.steps and failedSteps;
   - D queryLoad requests, ok, errors, outcomeUnknown and requestOutcomes.recomputed.

   history_events, the step count and load_requests must signal "unavailable" rather than return empty collections. Audit every other reader for the same pattern. Add tests that fail on the current code for each of these.
2. **Finding 5:** with instance groups unavailable, emr_instances.csv leaves role and added_after_cluster_ready / removed_before_termination empty, not "" and false. emr_instance_events.csv must not read as "no workers": either omit it with a note, or mark the roles unknown. Add tests.
3. **Finding 6:** decode every text raw file the readers open (including .csv) under the same unreadable-file check, so a non-UTF-8 file is a Collection errors row, not a traceback. Also catch unexpected decode errors in main with a clear message, or make the README claim match the behaviour. Add a test.

## Constraints
- Keep generator v11. It has not been used for any committed derivation; update the README v11 section accordingly.
- Do not modify any raw file or the r1 derived directory. Scratch derivations go in the session scratchpad.
- infra-engineer is concurrently changing scripts/** and infra/**; do not touch them.
- No AWS, no gated scripts, no commit.
- Run test_derive.py and report its output. Run `scripts/check.sh` at the end (finding 7) and report the exact RESULT line, but only after infra-engineer's work is done if it is still running: check `git status` and ask in your report rather than racing it. If infra-engineer is still editing, report test_derive.py only and say so.
- Report `git diff HEAD -- experiments | sha256sum`.
