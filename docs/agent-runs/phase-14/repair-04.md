# Phase 14 repair 04: infra-engineer (review-report-05 finding 1 and the eval-bounding risk)

Routed by the orchestrator on 2026-11-15. Owner: infra-engineer.
- Inputs: review-report-05.md, finding 1 (minor) and the RISKS item "The eval extraction is unbounded".
- Policy announced to the human with this repair: after this round, the orchestrator stops the repair loop. Further minor findings and nits go into the gate summary as accepted residuals for the human to decide.
- Rerun evidence: agent-report-07.md, when it is returned.

Work order sent:

```text
Use the infra-engineer agent for Phase 14 repair 04: fix review-report-05 finding 1 and bound the eval extraction named in its RISKS (docs/agent-runs/phase-14/review-report-05.md; read both there).

1. Correct the headers of scripts/tests/test-script-docs.sh (line 3, "Reads files only (grep)") and scripts/tests/lib/harness.sh (lines 9-11). They must state accurately that test-script-docs.sh also extracts check.sh's override-unset loop and runs it with eval in a subshell under stub isolation, and runs `env` in a subshell.
2. Bound the extraction at test-script-docs.sh:255-263. Before the eval, assert that the extracted block is exactly the expected text, or has exactly the expected line count and starts and ends with the expected lines. On any mismatch, fail without eval. A future `done  # comment` or an indented `done` must then fail the test closed, and can never eval the rest of check.sh.
   - Show this with a scratch copy of check.sh whose loop ends in `done  # x`: the test fails and nothing beyond the loop runs. Pass the copy only through a test-local path or variable. Do not add a new override variable to the harness list, and keep sc_t_refuse_overrides semantics unchanged. If the existing design cannot point the test at a scratch copy without such a change, show the guard on a scratch copy of the test itself instead.
3. Optional, if trivial: record check.sh's override warning where check.log captures it, or say in the G9 header that it goes to stderr only (review-report-05 RISKS).

Do not touch modules/**, infra/terraform/** or constitutional files.

Validation (paste the exact output):
- bash -n and shellcheck on the changed files;
- the script self-tests;
- ./scripts/check.sh, which must pass 11/11.

Return the report contract (docs/agents.md section 10).
```
