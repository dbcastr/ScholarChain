# Phase 15 agent report 146: infra-engineer, review-report-43 minor fixes for the cleanup X2 gate (work order 130, prompt-only)

Archived by the orchestrator on 2026-11-27, condensed from the agent's final report.

## Orchestrator verification
- sha256 matches the report:
  - scripts/cleanup.sh c3b9ecb3…
  - scripts/lib/x2-gate.sh c74ac54c…
  - scripts/tests/test-x2-gate-lib.sh ffb31218…
  - scripts/README.md b0a747f8…
- The orchestrator read x2-gate.sh in full. Compared with the work order 128 version reviewed in review-report-43, every change is a tightening:
  - `jq -nr 'input as $plan …'`, so empty stdin fails;
  - more than one JSON value is rejected;
  - a non-string format_version is rejected;
  - `.mode == "managed"` replaces `(.mode // "managed")`.

  The tolerate rule is otherwise identical. A second review was not requested, which follows the reviewer's "re-review only if the classifier changes" condition for tightening-only edits. This is recorded so the human can weigh it at ratification.

STATUS: COMPLETE
OWNER: infra-engineer

## Fixes
1. **Missing or null mode** is now refused. New test cases: no mode, and mode null.
2. **Fail closed on bad input.** The gate now fails on empty or whitespace stdin, two JSON values, `{}`, `{"resource_changes":[]}` with no format_version, and a numeric or null format_version. All of these make cleanup.sh exit 30. Truly empty stdin has its own test case.
3. **Header.** The cleanup.sh header (lines 87-90) now lists the X2 tolerated list among the redacted outputs. Comment only.
- scripts/README.md was updated to match.

## Results
- bash -n: clean. shellcheck (G8 form): no findings.
- test-x2-gate-lib.sh: **86 passed, 0 failed**.
- **Mutation checks**, restored afterwards; the post-restore run passed 86/0:
  - fix 1 reverted: 4 FAIL;
  - fix 2 reverted: 4 FAIL.
- Existing tests: test-ingress-cidrs 151/0, test-script-docs 100/0, test-vpc-endpoints-lib 38/0, test-api-hostname-lib 53/0, test-stateful-gate-lib 44/0.
- **Not run:** full scripts/check.sh, run-script-tests.sh, sbt check, terraform fmt/validate, and any plan or cleanup.

## Open (Phase 17 documentation round)
- infra/terraform/README.md (about lines 2648 and 2679): the X2 wording and "task definitions destroyed (X3)".
- The "kept on purpose" list at cleanup.sh:370 omits task definitions. skip_destroy leaves revisions registered, at zero cost.
