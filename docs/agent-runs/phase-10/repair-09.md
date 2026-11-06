# Phase 10 repair 09: re-review minor findings (review-report-02.md, APPROVE)

## Findings routed

The re-review returned APPROVE. All eight prior findings are resolved and the five specification gate items pass. Three new minor findings were reported:

| # | Summary | Owner |
|---|---|---|
| N1 | `GET /v1/evidence/{id}?queryId=` resolves another principal's audit with no principal check. This leaks that the query exists, which evidence it cites, and its bundle ID. | service-engineer |
| N2 | The worker settles last-delivery messages after the wave deadline, so the "whole handling within maxTimeoutMs" bound can be exceeded at configuration edges. No data is lost. | service-engineer (domain-engineer only if a core documentation or margin change is needed) |
| N3 | The ExplainResponse doc in Wire.scala still says query-audit-v1. | service-engineer |

## Human decisions (recorded 2026-11-05)

- N1: **scope the `?queryId=` lookup.** The `queryId` disambiguator checks the caller's principal the same way explain does. A missing audit and another principal's audit return the same 404. Evidence lookup by ID alone, and with `?bundleId=`, stays shared.
- Fix N1, N2 and N3 now, before ratification, in one service-engineer pass followed by `sbt check`. A new review round happens only if the fix is non-trivial.

## Owner and change

service-engineer, fresh context, `modules/services/**` only.

## Outcome and orchestrator decision

- service-engineer (agent-report-15) fixed N1, N2 and N3. `sbt check` passed: EXIT=0, `checkBuildPolicy: OK`, 2031 tests passed, 0 failed, marker touched. `services/test` then passed 3 more times in a row (180/180).
- The N2 fix is judged **non-trivial**. It restructures the worker's concurrency: wave deadlines, a settle reserve, a new settle pool, and parallel deadline-bounded dead-letter draining. Under the condition the human agreed to, a focused code-reviewer pass on the repair-09 change runs before ratification.
