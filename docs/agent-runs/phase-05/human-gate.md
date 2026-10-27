# Phase 05 human gate: implement the ScholarChain entity-resolution subsystem

## What I reviewed
- Reviewed all files under entity-resolution/
- Manually created the gold set with my own judgement
- Reviewed the evaluation has seperate fields for precision and recall
- Reviewed how candidates appear

## Checks performed 
- Exact ID conflicts do not silently merge.
- The LLM can abstain.
- Evaluation examples are traceable to source records
- Gold labels are human-reviewed/created
- Precision and recall are reported separately
- No data leakage from evaluation labels into matching logic (confirmed by leakage tests)

## Decisions made in this phase
- No partial gold. The top-level mode is only GOLD or NOT_GOLD, and the 200-label minimum applies per entity kind.
- Strict name rule. er-name-compat-v1 stays strict.
- Created a larger real sample.

## Code
ACCEPTED. Manual edits in building the gold set.

## Remaining risk/limitations
- The "van de" name handling.
- The SAME_RECORD rule.
- The ORCID group guard.
- Normalization of "ł" and combining marks.
- etc. more in agent report. 
