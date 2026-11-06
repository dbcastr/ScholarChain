# Phase 10 repair 10: focused-review findings on repair-09 (review-report-03.md, REQUEST_CHANGES)

## Findings routed

| # | Severity | Summary | Owner(s) |
|---|---|---|---|
| F1 | major | A last delivery's workflow budget is `maxTimeoutMs - 2*query.timeoutMs`. Core accepts configs where this is ≤ 0, for example timeoutMs 25000, maxTimeoutMs 45000, jobMaxReceiveCount 1. With such a config every async job ends FAILED TIMEOUT without running. Regression introduced by repair-09. | domain-engineer (config rule and doc); service-engineer (startup guard, test with jobMaxReceiveCount = maxAttempts = 1) |
| F2 | minor | Wave outcomes are awaited in order, so a last delivery that ends early can lose its settle window behind a slow job in the same wave | service-engineer |
| F3 | minor | The worker doc still promises a hand-off on stop, but the hand-off is now bounded and can be cut off | service-engineer |

The reviewer's wording observation (ReadServices.scala:38, "needs no scope") also goes to service-engineer.

## Orchestrator decision on F1

- The rule goes in **core**, so that an invalid configuration fails at config load, not at job time. The worker mirrors it in a `WorkerSettings` startup guard.
- The two reserves are both real: a terminal write that fails can be followed by a settle. So the fix is a config rule, not dropping one reserve.
- Proposed rule, which domain-engineer may refine with justification: the last-delivery workflow budget must cover the rag workflow deadline, that is `query.maxTimeoutMs - 2*query.timeoutMs > operations.synchronousDeadlineMs`. Adjust the example configuration if needed.
- The reviewer listed this as a possible human decision. The orchestrator chose the conventional option: validate at load and mirror the guard at startup. This is recorded for the human gate.

## Sequencing

1. domain-engineer: F1 core rule and doc.
2. service-engineer: F1 guard and test, F2, F3, and the wording fix.
3. code-reviewer: focused re-review of F1–F3.
