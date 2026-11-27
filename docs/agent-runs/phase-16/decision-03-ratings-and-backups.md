# Phase 16 decision 03: the human rates the 33 answers; the off-repo inputs are kept

Recorded by the orchestrator on 2026-11-27 from the human architect's words: "I will rate the 33 answers myself, just tell me where they are and how I should rate. [...] I will keep the backups for now."

## Decisions (PLAN.md section 11)
- **D6:** the human rates the 33 e0 r1 answers, using the rubric in PLAN.md 5.4. They also re-rate the 10 seeded items at least 24 h later.
  - experiment-engineer builds the rating sheet with `make_rating_sheet.py`.
  - The item-to-question key is kept outside the repository until the human has committed the ratings.
  - Ratings go in `experiments/p16-answer-rating/ratings/`, which only the human writes. That rule is policy; no hook enforces it.
- **D3:** the human keeps the off-repo inputs where they are for now:
  - the full p15-10k-07 export, under `~/scholarchain-scratch/e0-fused-retrieval/inputs`;
  - the subset-v2 10K files, under `~/scholarchain-cache/subset-v2/`.

## Still open
- Whether the human reads the guard-block candidate lines after the factory run. The human asked what they are; the orchestrator is explaining.
- D8: classification of the out-of-cadence commits.
- Whether factory-engineer should address the guard over-blocks.
