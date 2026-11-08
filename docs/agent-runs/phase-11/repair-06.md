# Phase 11 repair 06: D1, supporting-work rows not checked against their edge's pair and window (storage-engineer)

## Rerun evidence from the previous step

- `agent-report-04.md` (test-engineer, repair-05): `STATUS: COMPLETE`.
- The fixtures now read the configured ER policy, graph policy and metric version.
- `sbt check`: exit 1, with adversarialTests "Failed: Total 274, Failed 3, Errors 0, Passed 271". The failures are exactly D1 ×2 (GraphAdversarialSuite :353, :368) and D2 ×1 (EntityResolutionAdversarialSuite :456).
- Explicit `contractTests/test`: "Passed: Total 5, Failed 0, Errors 0, Passed 5".
- All production modules pass.

## Findings routed

- **D1** (`test-report.md`):
  - `NeptuneLoadPlanner.scala:311-321` groups `supporting-work-v1` rows by `edgeId` alone, and the check at :455-459 compares only the count and the set of works.
  - `SparkExportRows.scala:533-538` checks only that `edgeId` is well-formed.
  - Result: rows that name another researcher pair, or another window, still back the edge, and it loads with no reject.
  - Failing tests: `tests/adversarial/.../graph/GraphAdversarialSuite.scala:353, :368`.
- **Carried from repair-05:** `modules/storage/src/test/resources/scholarchain/storage/storage-config-v1.yaml:89` still says `policyVersion: "er-v1"`. Align it with the implemented `er-policy-v2` if nothing in storage pins the old label deliberately.

## Owner and change

- storage-engineer, fresh context. Reject supporting-work rows whose researcher pair or window disagrees with the edge they name. Report them as `CONTRACT_VIOLATION`, or report the edge as `MISSING_EVIDENCE`; the owner chooses and states the reason. Add feature tests in `modules/storage/src/test/**`.
- Edits only under `modules/storage/**`.
- Run `sbt fmt`, then `sbt check`. The expected remaining failure is D2 ×1 only.
