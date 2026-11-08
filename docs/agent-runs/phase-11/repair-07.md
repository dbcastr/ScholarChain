# Phase 11 repair 07: F2 and D2 in the resolver (entity-resolution-engineer)

## Rerun evidence from the previous step

- `agent-report-05.md` (storage-engineer, D1): `STATUS: COMPLETE`.
- Supporting-work rows must now match their edge's pair, window, run and policy. Three further single-ID join gaps in `NeptuneLoadPlanner` were also fixed. The storage test config label is aligned to `er-policy-v2`.
- storage: 391 passed, 2 ignored, including 10 new feature tests.
- `sbt check`: exit 1, with adversarialTests "Failed: Total 274, Failed 1, Errors 0, Passed 273". The only failure is D2 (EntityResolutionAdversarialSuite :456). GraphAdversarialSuite is 30/30.
- Explicit `contractTests/test`: 5/5 passed.

## Findings routed (same file, one work order)

- **F2 (major, `review-report.md`):**
  - `Resolver.scala:447-464, 481`: a mention whose only candidate link is UNRESOLVED (review band, with the adjudicator abstaining, invalid, or absent) gets an ACCEPTED assignment with confidence 1.0.
  - The unresolved state shows up only as reason `HAS_UNRESOLVED_CANDIDATE` and feature `cluster.unresolvedLinks`, which nothing outside ER reads.
  - Storage's name index takes min(assignment confidence) (`ResearcherNameIndexLoader.scala:643`), and rag resolves a single candidate at or above `identityAcceptThreshold` (`ResearcherResolver.scala:457`).
  - Result: an open identity question is served as RESOLVED with confidence 1.0.
- **D2 (minor, `test-report.md`):**
  - `Resolver.scala:396-398, 410`: a contract-valid WORK candidate whose two records share one DOI (and therefore one work ID) produces a SELF_PAIR MatchDecision, and `encodeChecked` throws. The whole `Resolver.run` aborts.
  - Failing test: `tests/adversarial/.../er/EntityResolutionAdversarialSuite.scala:456`.

## Owner and change

- entity-resolution-engineer, fresh context.
- **F2:** an assignment with unresolved candidate links must not carry full confidence or an unqualified ACCEPTED outcome. Consumers must be able to see the uncertainty through the existing core fields if possible.
- **D2:** the resolver handles such a candidate as a typed candidate reject (or an equivalent non-aborting outcome) and resolves the rest of the run.
- Feature tests go in `modules/entity-resolution/src/test/**`. The gold-set evaluation must still pass, and the change in its metrics must be reported.
- Edits only under `modules/entity-resolution/**`.
  - If storage's name index or rag's resolver must change to honour the signal, return `BLOCKED-ON storage-engineer` / `rag-engineer` with exact details.
  - If a core field is needed, return `BLOCKED-ON domain-engineer`.
- Run `sbt fmt`, then `sbt check`. The expected result is all green, including `markTestRun`, if no BLOCKED-ON is needed.
