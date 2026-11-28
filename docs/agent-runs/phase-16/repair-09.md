# Phase 16 repair 09: evaluation write-up, review-report-11 fixes

Recorded by the orchestrator on 2026-11-28. Owner: documentation-engineer, docs/evaluation.md only.

## Rerun evidence: agent report 28 (documentation-engineer), condensed
STATUS: COMPLETE. Link check 91/91, including the two new docs/agent-runs links. No guard refusals.

1. :479-488 now says the human's instruction is recorded second-hand by the orchestrator in review-report-10 and
   repair-08 (both linked). It is not a decision record or the human's own committed words, and no phase-16
   decision-08 record exists. "not in any committed file" is removed.
2. :876-879 now reads "nine Phase 16 derived directories (eight runs)" and names all nine. The agent verified this
   against experiments/p16-evaluation/derived/ (12 directories, minus the 3 replayed).
3. :127-128: the list is headed as the pre-registered label sources (PLAN.md section 1), and the ratings item reads
   "answer ratings (not as carried out; see "Departure" below)". A grep for wording that says the ratings came from a
   human finds only quotes framed as contradicted and the quoted derived heading.
