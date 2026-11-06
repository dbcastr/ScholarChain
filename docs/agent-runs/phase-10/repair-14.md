# Phase 10 repair 14: failUnqueued doc, second pass (review-report-07.md, REQUEST_CHANGES with one minor finding)

## Finding routed

- F1 (minor), owned by service-engineer. The repair-13 doc states outcomes by what each call returned, not by whether each write was applied.
- A QUEUED -> RUNNING write can be applied while its call returns Left: a bulkhead timeout or interrupt, or a non-retryable error after the write landed. The job is then RUNNING, not QUEUED as the first bullet says.
- The QueryWorker exception note limits the exception to "its RUNNING -> FAILED write fails", which misses this path.
- Also folded in from review-report-07:
  - The TTL nit: a job that stays QUEUED expires from its create write, not "after its last transition".
  - The observation: when the enqueue did land, recovery is not only takeover. A delivery can also end on the settle and dead-letter path.

## Authority

This is the human decision recorded in repair-13 (option B: correct the docs so they are true, with no behaviour change). The repair-13 text did not yet meet that decision, so this pass is routed under the same decision. No new human decision was needed.
