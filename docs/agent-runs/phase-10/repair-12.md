# Phase 10 repair 12: R2 carrier invariant on the stored-answer path (review-report-05.md, APPROVE with one minor finding)

## Finding routed

- R2 (minor), owned by service-engineer. On the stored-answer completion path, a QUEUED job is claimed QUEUED→RUNNING before its carrier is enqueued. This breaks the invariant "every RUNNING attempt has a queue message of its own attempt."
- If the claim lands but its result is lost, the last delivery's superseded skip (introduced in repair-11) acknowledges the only message. The job is then left RUNNING forever.
- A non-last-delivery variant of the same defect predates repair-11.

## Human decision (recorded 2026-11-06)

Fix R2 now in one narrow pass:
- enqueue the carrier before the stored-answer completion when the message is older than the job; this also fixes the pre-existing variant;
- correct the invariant docs;
- add a latched test;
- then `sbt check` and a focused review of R2 only.

## Disclosed for the human gate (from review-report-05)

- Mutant M5 survives, which is acceptable.
- The `startBy` job-submission wrapper test was not added, which is acceptable.
- Test 1230 is a preservation guard and would also pass on the pre-repair code.
- A comment in test 1145 describes the pre-repair outcome incorrectly. No assertion is affected.
