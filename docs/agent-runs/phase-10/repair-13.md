# Phase 10 repair 13: failUnqueued doc correction (review-report-06.md F1, APPROVE with one minor finding)

## Finding routed

- F1 (minor), owned by service-engineer.
- The `QueryService.failUnqueued` doc (QueryService.scala:329-330) says that if the ledger write fails, the job "stays QUEUED".
  - When the QUEUED -> RUNNING write lands and the RUNNING -> FAILED write fails, the job is actually left RUNNING, possibly with no message, until `jobTtlSeconds`.
  - If the enqueue actually landed and only its response was lost, a worker later takes the stale RUNNING job over and runs it. The compute is bounded and wasted, and no client can observe it.
- The class-level invariant in QueryWorker.scala:211-214 ("every RUNNING attempt has a message of its own attempt") does not mention this exception outside the worker.

## Human decision (recorded 2026-11-06)

Option B: a doc-only correction.
- Correct the `failUnqueued` doc to describe both failure outcomes truthfully.
- Note the exception in the worker's class-level invariant doc.
- No behaviour change. The residual behaviour is accepted as a remaining risk.
- Then `sbt check`, and a short focused review of the doc change only.

Rejected: option C (QUEUED -> FAILED core transition or a ledger sweep). It is out of proportion to the risk.
