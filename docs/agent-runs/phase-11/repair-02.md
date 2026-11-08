# Phase 11 repair 02: routing of test-report defects and the combined repair queue

## Source

- `test-report.md` (test-engineer, first pass): `STATUS: BLOCKED-ON build-engineer`.
- 141 new tests: 139 in adversarialTests and 2 in contractTests. Four fail on purpose, and each exposes a production defect.
- Observed `sbt check`: exit 1 at the `test` step.
  - adversarialTests: "Failed: Total 274, Failed 3, Errors 0, Passed 271".
  - Explicit `contractTests/test`: "Failed: Total 5, Failed 1, Errors 0, Passed 4".
  - Every production module passed: core 363, core2_13 363, hadoop 101, entityResolution 130, storage 381 (2 ignored), rag 260 (3 ignored), services 194, sparkAnalytics 119.
- No live AWS tests were run: there is no infrastructure, no AWS CLI, and no approved profile.

## Test-report defects grouped by owner

| Defect | Severity (as reported) | Owner | Failing test(s) |
|---|---|---|---|
| D1: supporting-work rows are grouped by `edgeId` only, so rows naming another researcher pair or window still back an edge (`NeptuneLoadPlanner.scala:311-321, 455-459`; `SparkExportRows.scala:533-538`) | minor | storage-engineer | GraphAdversarialSuite.scala:353, :368 |
| D2: a contract-valid WORK candidate whose two records share one DOI aborts the whole `Resolver.run` with a SELF_PAIR exception (`Resolver.scala:396-398, 410`) | minor | entity-resolution-engineer | EntityResolutionAdversarialSuite.scala:456 |
| D3: the core config contract example names ER policy `er-v1`, but only `er-policy-v2` is implemented (`scholarchain-config-v1.example.yaml:109`) | minor | domain-engineer | ExampleConfigContractSuite.scala:75 |
| B1: no Scala 2.13 cross-module test project, so bridge and k-core known-graph cases cannot be tested from `tests/**` | coverage gap | build-engineer | (none yet) |

## Orchestrator scoping decisions

- **D2 is fixed in ER, not in the core contract.** Making the resolver robust (a candidate reject instead of an aborted run) stays inside entity-resolution-engineer's territory. Tightening the MatchCandidate contract would change a frozen core contract that Hadoop already honours, through EXACT_ID_PAIR_SKIPPED. If ER concludes that a contract change is also required, it returns `BLOCKED-ON domain-engineer`.
- **D2 and F2 go to entity-resolution-engineer in one work order.** The same file is involved (`Resolver.scala`).
- **B1 is routed.** The Phase 11 gate requires "every production behavior has a relevant test", and bridge and k-core are spec-listed categories. build-engineer decides whether the project runs inside `sbt check` or only compiles there, based on the memory budget (about 11 GB, with an existing forked Spark test JVM), and states the reason.

## Combined repair queue (sequential; one sbt process at a time)

| Step | Owner | Items | Gate |
|---|---|---|---|
| 1 | factory-engineer | F3, F4 (with U1), F5, F6 | `validate-agent-files.sh`, `bash -n`, hook audits; human ratification and session restart |
| 2 | build-engineer | B1 | `sbt check` (red only for D1–D3) and checkBuildPolicy |
| 3 | domain-engineer | D3 | contract tests, `sbt check` |
| 4 | storage-engineer | D1 | storage tests, `sbt check` |
| 5 | entity-resolution-engineer | F2, D2 | ER tests, `sbt check`. If storage or rag must honour a new uncertainty signal, it returns `BLOCKED-ON`. |
| 6 | spark-engineer | F1 | known-graph test, `sbt check`. If it needs a core field, it returns `BLOCKED-ON domain-engineer`. |
| 7 | dataset-engineer | F7 | dataset validation |
| 8 | test-engineer | rerun of D1–D3 tests; bridge and k-core cases in the new project; tests for the F1 and F2 fixes | `sbt check`, explicit `contractTests/test` |
| 9 | code-reviewer | re-review of the complete diff, including `tests/**` | `APPROVE` or `REQUEST_CHANGES` |

Each step runs in a fresh context and receives only its own findings plus the context it needs. Every rerun and its evidence is recorded in a following repair record.
