# Phase 10 repair 07: code-review findings (review-report.md, REQUEST_CHANGES)

## Findings routed

From review-report.md, verified by code-reviewer against the code:

| # | Severity | Summary | Owner(s) |
|---|---|---|---|
| 1 | major | Async jobs can stay QUEUED/RUNNING until TTL: `lastReceive` is unused, and nothing consumes the job DLQ or sweeps stale jobs | service-engineer; storage-engineer for DLQ receive/ack |
| 2 | minor | A worker takeover reruns the workflow without checking for a stored answer first, so the job can end FAILED although a servable answer exists | service-engineer |
| 3 | minor | The idempotency in-progress window starts before the claim, and takeover has no compare-and-swap, so duplicate workflows can run concurrently | service-engineer |
| 4 | minor | Drain (20 s) is shorter than `maxTimeoutMs` (45 s), and `pollOnce` starts jobs received after stop | service-engineer; domain-engineer for a config rule |
| 5 | minor | Unauthenticated `/readyz` makes live dependency calls with no caching | service-engineer; domain-engineer for a configurable cache TTL |
| 6 | minor | When a malformed message's DLQ copy fails, the valid messages already decoded in that receive are dropped without being acked | storage-engineer |
| 7 | minor | Contract text drift: the example-YAML placeholder list, and the Jobs.scala stale-attempt rule vs worker behavior | domain-engineer |
| 8 | minor | An unkeyed ASYNC request leaves an orphan QUEUED job when enqueue fails after create, and the test name overclaims | service-engineer |

## Human decision (recorded 2026-11-05)

On the reviewer's unverified concern about cross-principal access, the human architect chose: **scope explain only.**
- Record the submitting principal on the query audit.
- `GET /v1/explain/{queryId}` returns 404 to other principals, as jobs do.
- Evidence stays shared, because evidence items are content-derived facts reused across bundles.

## Orchestrator decisions

- Finding 7: the worker's documented behavior for stale attempts on a QUEUED job is accepted, because it prevents a job being left without a message. The core contract text is updated to match the worker; the worker is not changed.
- Findings 4 and 5: the new bounds are configuration (core), not hardcoded in services.

## Sequencing (sequential, one sbt process at a time)

1. **domain-engineer:**
   - principal on the query audit record, with a schema-version decision;
   - drain-vs-timeout rule;
   - readiness cache TTL;
   - contract text fixes (finding 7).
2. **storage-engineer:**
   - finding 6;
   - job-DLQ receive/ack for finding 1;
   - persist and verify the audit principal.
3. **rag-engineer:** pass the principal into the audit record through the workflow entry point.
4. **service-engineer:** findings 1–5 and 8, and explain scoping.
5. **code-reviewer:** re-review.
