# Phase 05 repair 05: human ruling, no matcher change after the gold evaluation

Assembled by the orchestrator. Trigger: a human architect decision, not a review finding. After reading `agent-report-07.md`, the human ruled "Lets do option 1": change nothing in the matcher in Phase 5 and keep the gold evaluation clean.

| Item | Ruling | Consequence |
|---|---|---|
| Matcher changes prompted by the 10 gold disagreements | None in Phase 5 | No change to features, normalization, thresholds, rules or the ORCID group guard. Policy stays `er-policy-v2`, features `er-features-v2`. |
| Status of the 230 human labels | Remain a clean evaluation set | The GOLD claim for the DETERMINISTIC_BIBLIOGRAPHIC slice (n=180) is not weakened by tuning. |
| Findings from the evaluation | Carried forward as known limitations | See below. A later phase may fix them, but only with a held-out label set planned first. |

## Known limitations carried forward (from agent-report-07.md, findings only)

1. Name features and compound surnames: "Robert A. van de Geijn" against "Robert Geijn" or "Robert A. Geijn" scores 0.07 to 0.10, below the 0.15 reject line. 9 of the 10 misses involve this one person.
2. `SAME_RECORD` rule: assumes two positions in one source record are different authors. It rejected a pair the human labelled MATCH (Crossref, Geijn, positions 13 and 19).
3. ORCID group guard: three gold MATCH pairs on an equal ORCID are CONFLICT (`ORCID_GROUP_CONTESTED`).
4. Normalization: "ł" and combining marks in "Kartaszyński" lower the name score to about 0.09 to 0.10 (two misses).
5. Over-merge risk on the probabilistic path is unmeasured (20 NON_MATCH, all rejected). Only one path slice is gold-sufficient. No real LLM adjudication was evaluated.
6. Thresholds (accept 0.90, reject 0.15, LLM band 0.35 to 0.85) remain provisional. The labels give no evidence for choosing a value in the swept range.

## Still open for the human

- Rule on the 5 AMBIGUOUS items, or leave them excluded.
- Confirm the top-level GOLD rule (see repair-04.md).
- Confirm that the optional `--sample`/`stratum` queue-tool change is skipped.
- Record DQ-09 (licences and suitability of the er-gold-v1 sample).
- Write `human-gate.md` and `commit.txt`.
