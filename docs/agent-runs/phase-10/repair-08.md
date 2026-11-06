# Phase 10 repair 08: single-flight idempotency takeover (finding 3b)

## Finding routed

- Source: service-engineer, agent-report-11.md, `STATUS: BLOCKED-ON storage-engineer` (required) and domain-engineer (optional, documentation only).
- State of the tree:
  - `sbt check` passed: EXIT=0, `checkBuildPolicy: OK`, 1991 tests passed, 0 failed, marker touched.
  - Review findings 1, 2, 3a, 4, 5 and 8, and explain scoping, are implemented. Each change was mutation-tested: 14 of 14 mutants were killed.
- Remaining: finding 3b. Two concurrent same-key retries that arrive after the in-progress window can both run the workflow. Fixing this needs an idempotency compare-and-swap takeover in storage.

## Orchestrator decisions

- **Optional core documentation item: routed.** It is a documentation fix only, with no validator change. Review finding 7 was about contract text drift, so the IdempotencyRecord doc must say what `createdAt` means once takeovers exist.
- Accepted service-engineer's design choices for the human gate to review:
  - "carrier" messages, which close the takeover orphan bug service-engineer found;
  - the dead-letter drain re-enqueues the current attempt for an older-attempt dead letter of a QUEUED job;
  - no ledger sweep (residual orphans are listed in agent-report-11 ASSUMPTIONS).

## Sequencing

1. storage-engineer: `IdempotencyRepository.takeOver(stale, next)`, as specified in agent-report-11 BLOCKED-ON EVIDENCE.
2. domain-engineer: the IdempotencyRecord `createdAt` documentation sentence.
3. service-engineer: use `takeOver` in `QueryService.resume`, and add a concurrent-retry test.
4. code-reviewer: re-review of the whole phase diff.

## Update after agent-report-12 and agent-report-13

- storage-engineer delivered `takeOver` (agent-report-12) with two safer deviations from the specification:
  - the liveness term `#ttl > :now` is part of the write condition;
  - a stale record that has already expired returns NotFound before any request is sent.
- domain-engineer delivered the documentation fix (agent-report-13). `sbt check` passed with EXIT=0 and 2008 tests passed, but only on its third run. The first two runs each failed on a different timing-dependent services test:
  - ResilienceSuite:57: the bulkhead's TimedOut-vs-Rejected race.
  - QueryWorkerSuite:130: the terminal write ran out of its time reservation under load.
- Orchestrator decision: the flaky tests are added to service-engineer's work order. Flaky tests undermine the `sbt check` gate, so they must be made deterministic without weakening what they assert.
