# Phase 11 repair 04: D3, ER policy version in the core config contract example (domain-engineer)

## Rerun evidence from the previous step

- `agent-report-02.md` (build-engineer, B1): `STATUS: COMPLETE`.
- `sparkAdversarialTests` (Scala 2.13, `tests/spark-adversarial`) is added and runs in `sbt check`. The forked test JVMs are limited to one at a time.
- checkBuildPolicy: OK (14 projects).
- `sbt check`: exit 1, at the `test` step only. Failures:
  - adversarialTests: "Failed: Total 274, Failed 3, Errors 0, Passed 271". These are exactly D1 ×2 and D2 ×1.
  - Explicit `contractTests/test`: "Failed: Total 5, Failed 1, Errors 0, Passed 4". This is exactly D3.
  - Nothing new fails.

## Finding routed

- D3 (`test-report.md`):
  - `modules/core/src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml:109` sets `entityResolution.policyVersion: "er-v1"`, but the only implemented ER policy is `er-policy-v2` (`MatchPolicy.scala:285`, `modules/entity-resolution/config/er-local.yaml`).
  - Failing test: `tests/contracts/.../ExampleConfigContractSuite.scala:75`.

## Owner and change

- domain-engineer, fresh context. Bring the contract example in line with the implemented policy, and check the rest of the example for the same kind of drift against the implemented policy, prompt and schema version identifiers.
- Edits only under `modules/core/**`. If a fix belongs to another owner's file, return `BLOCKED-ON`.
- Run `sbt fmt`, then `sbt check`. The expected remaining failures are D1 ×2 and D2 ×1 only.
