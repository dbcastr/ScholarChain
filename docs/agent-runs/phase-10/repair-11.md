# Phase 10 repair 11: R1 own-attempt race (review-report-04.md, APPROVE with one minor finding)

## Finding routed

- R1 (minor), owned by service-engineer. A last delivery that ends JOB_TIME_LIMIT without ever claiming the job is still settled with `interrupt = true`. That is because OwnAttemptReasons is decided from the reason alone.
- If the same wave holds a second message for the same job that is still running the workflow, the early settle (introduced by F2) can end that live attempt as FAILED TIMEOUT.
- No data is lost.

## Human decision (recorded 2026-11-05)

Fix R1 now with one narrow pass:
- treat an attempt as this delivery's own only if this delivery actually claimed it;
- add a latched duplicate-message test;
- then `sbt check` and a focused re-review of R1 only.

## Disclosed for the human gate (from review-report-04)

- domain-engineer tightened the in-section rule beyond the proposal: `2*query.timeoutMs < maxTimeoutMs`.
- F3 was resolved by documentation only. The stop-time hand-off is best effort.
- Operator documentation under `docs/**` (documentation-engineer) may need the best-effort hand-off caveat. Not routed in this phase.
