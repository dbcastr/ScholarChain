# Phase 14 repair 02: infra-engineer (review-report-03 findings 1-3, synthetic write-call fixtures)

Routed by the orchestrator on 2026-11-15. Owner: infra-engineer. Findings: review-report-03.md, all minor, verdict APPROVE.

Approval point 4 of agent-report-03 (copies of cleanup.sh inside test-script-docs.sh):
- The orchestrator recommended synthetic fixtures, an equal-strength alternative per review-report-03.
- The orchestrator said it would proceed with synthetic fixtures if the human had not replied by the time storage-engineer's repair 01 finished.
- The human had not replied, so this repair uses synthetic fixtures. The human can still reverse this at the gate.

Rerun evidence: agent-report-05.md, when it is returned.

Work order sent:

```text
Use the infra-engineer agent for Phase 14 repair 02: fix the three minor findings of docs/agent-runs/phase-14/review-report-03.md (read the full text there), and replace the cleanup.sh copies in test-script-docs.sh with synthetic fixtures.

1. Override variables can let G9 test the wrong file (finding 1). If SC_T_API_HOSTNAME_LIB or SC_T_AWS_CALLS_LIB is exported when ./scripts/check.sh or scripts/tests/run-script-tests.sh runs, G9 can test a non-repository file and still pass.
   - Unset both variables in check.sh, next to the existing unset block, and in run-script-tests.sh. Or refuse to run when either is set.
   - Make the tests print a loud notice whenever an override is active.
   - Add a self-test or static check proving the gate cannot be satisfied through an override.
2. Quoted command words are missed (finding 2). scripts/tests/lib/aws-calls.sh:23-24 drops quoted command words such as `"aws" route53domains delete-domain` or `'sc_aws' route53 change-tags-for-resource`.
   - Strip quotes and backslashes from the word before the suffix test.
   - Add fixture cases for both quoted forms, and show a weakened scanner (the current one) failing on them.
3. Inaccurate comment (finding 3). Fix the comment at scripts/lib/api-hostname.sh:21-23 about SC_API_BASE_URL_FROM_PLAN, or drop the variable and assert the success message instead.
4. Synthetic fixtures (human-gate approval point 4 of agent-report-03, decided by default: synthetic). test-script-docs.sh must no longer copy cleanup.sh's content.
   - Instead, scan the real cleanup.sh and the libraries it sources, together with small synthetic fixture files. Each fixture holds only one added write call: the 7 existing forms, plus the 2 quoted forms from item 2.
   - A fixture must be refused when scanned in that set, and the positive control on the real files must still require exactly the three read calls.
   - No test may create a file containing cleanup.sh's content.
   - Keep the fixtures under scripts/tests/ (for example scripts/tests/fixtures/aws-write-calls/), never executable, and named so they match no gated script basename (docs/agents.md section 7, D4).

Also correct, in your report, the mutant count (agent-report-03 said "All 11 mutants"; the table has 10). Re-run the mutation drivers against the final code, so the evidence postdates the last edit (review-report-03 RISKS).

Do not touch modules/** or constitutional files. cleanup.sh's argument grammar stays unchanged.

Validation (paste the exact output):
- bash -n and shellcheck on the changed files;
- the script self-tests;
- ./scripts/check.sh, which must pass 11/11.
No new plan is needed unless a .tf file changes; if one does, re-run both review plans and compare with 280/0/0/0 and 333/0/0/0.

Return the report contract (docs/agents.md section 10), with finding-by-finding repair evidence.
```
