# Phase 09 repair 07: fourth-review findings R1, R2, R3 and O1

## Findings routed

- Source: code-reviewer, review-report-04.md, `VERDICT: APPROVE`. F1-F3 are FIXED and the gate holds.
- The review raised four minor findings:
  - R1: a PUBLICATION year bypasses the single-year window rule; undisclosed and introduced by repair-06.
  - R2: an unbounded ordinal makes `.toInt` throw, so the query crashes unaudited; undisclosed.
  - R3: the prompt recommends "number one", which the verifier rejects; fail-safe.
  - O1: a number or rank can be credited to the wrong researcher, who is covered only by a merely cited fact; pre-existing and undisclosed.
- Human architect decision, asked by the orchestrator and answered in this session: "Fix all four, then ratify". After the fix, one last scoped re-review runs. Any remaining minor text-level gaps become tracked follow-ups, with no further repair rounds.

## Owner and change

- rag-engineer, fresh context: fix R1, R2, R3 and O1 with tests, add adversarial cases for R1 and O1, and get a fresh `sbt check`.
- Then code-reviewer re-reviews, scoped to R1, R2, R3 and O1 and this diff.

## Tracked follow-ups

These carry over from repair-06.md, unchanged.
