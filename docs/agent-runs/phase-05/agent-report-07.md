# Phase 05 agent report: entity-resolution-engineer (gold evaluation on the 230 human labels)

Assembled by the orchestrator from the agent's final report (figures copied, not recomputed). The two evaluation reports are archived next to this file in `evaluation/`.

STATUS: COMPLETE
OWNER: entity-resolution-engineer
WORK ORDER: Run the gold-set evaluation on the 230 committed human labels (commit 4d04d13, `modules/entity-resolution/gold/labels/DC-2026-10-26.jsonl`). No change to code, policy, thresholds, config, queue or labels.

FILES CREATED / MODIFIED: none in the repo (`git status --short` was empty). `sbt check` was not run because nothing under `modules/` changed.

COMMANDS RUN:
- `ResolveCli` with `--adjudicator none` and `--adjudicator fake`, config `er-local.yaml`, code version 4d04d13f72427a7106c0ad36822d15b7f9bb3e4d, attempt 1, decided-at 2026-10-24T00:00:00Z, on the existing Hadoop run (run-0e19bb9a…). Both exited 0.
- `EvaluationCli --queue review-queue-er-gold-v1.jsonl --labels modules/entity-resolution/gold/labels --samples datasets/samples --require-gold false` on each run. Both exited 0.
- Run IDs: none = run-eb1ea1b8d61e81089c2ce27706b57be29deea761544ca8fdcb37469c35480eff; fake = run-e1e78d8bebf582089b41a26946a1c0617a655f6b618a2dcd3a1f5e5eaa370943. Scratch outputs are under `.../scratchpad/g2/`.

VERSIONS: report er-evaluation-report-v3, policy er-policy-v2, features er-features-v2, normalization er-normalization-v1, exact IDs er-exact-ids-v1, name rule er-name-compat-v1, prompt er-adjudication-prompt-v1. Thresholds unchanged: accept 0.90, reject 0.15, LLM band 0.35 to 0.85.

## Gold-set metrics (adjudicator none)

- Top-level mode: **GOLD**. RESEARCHER: 225 eligible human labels (minimum 200), 395 queue items. WORK: NOT_EVALUATED (0 queue items).
- Labels read 230, rejected 0, joined 230, eligibleHumanGold 225, syntheticFixture 0, ambiguousForArchitect 5, issues none. No label dropped.
- Queue: 395 items, 38 contain a synthetic record, 165 unlabeled.

| Gold label | ACCEPTED | REJECTED | UNRESOLVED | CONFLICT |
|---|---|---|---|---|
| MATCH (199) | 189 | 5 | 2 | 3 |
| NON_MATCH (26) | 0 | 26 | 0 | 0 |

Precision 1 (189 TP, 0 FP). Recall 0.949748743718593 (189/199). F1 0.9742268041237113. Coverage 0.9777777777777777. Unresolved rate 0.008888888888888889 (2/225). Conflict rate 0.013333333333333334 (3/225). Conflicts are counted as undecided matches, so as recall misses and not as errors.

| Match path | n | Gold M / NM | Sufficiency | Precision | Recall |
|---|---|---|---|---|---|
| DETERMINISTIC_BIBLIOGRAPHIC | 180 | 174 / 6 | **GOLD** | 1 | 0.9942528735632183 (173/174) |
| EXACT_ID | 17 | 17 / 0 | INSUFFICIENT_FOR_GOLD (non-gold) | 1 | 0.8235294117647058 (14/17), 3 CONFLICT |
| PROBABILISTIC | 28 | 8 / 20 | INSUFFICIENT_FOR_GOLD (non-gold) | 1 | 0.25 (2/8) |
| LLM_ADJUDICATED | 0 | 0 / 0 | INSUFFICIENT_FOR_GOLD | null | null |

Only the DETERMINISTIC_BIBLIOGRAPHIC slice is gold-sufficient and may be quoted as a gold result.

Threshold sensitivity (report-only): every accept-threshold row from 0.70 to 0.97 equals the configured row (precision 1, recall 0.9497). The reject sweep changes only coverage (0.96 at 0.05, 0.9689 at 0.10, 0.9778 from 0.15 up). No PROBABILISTIC pair sits between 0.7 and 0.97 to be re-decided, so these labels give no evidence for choosing a value in that range.

## Adjudicator fake (deterministic stand-in, NOT a model)

Precision 1, recall 0.9447, F1 0.9716, coverage 0.9733, unresolved 0.0044, conflict 0.0222. 12 requests: 6 ACCEPT, 6 ABSTAIN. Extra CONFLICTs are TRANSITIVE_CANNOT_LINK on two probabilistic Geijn pairs (score 0.9707). Non-authoritative.

## Disagreements (adjudicator none): 10 of 199 gold MATCHes, no NON_MATCH disagrees

| itemId | outcome | path | reason | score |
|---|---|---|---|---|
| cand-5b66256f… | REJECTED | PROBABILISTIC | below reject (Rafał Henryk Kartaszyǹski vs Rafal Henryk Kartaszynski) | 0.1030 |
| cand-601bfcb7… | REJECTED | PROBABILISTIC | below reject (same Kartaszynski name variants) | 0.0860 |
| cand-728ce640… | REJECTED | DETERMINISTIC_BIBLIOGRAPHIC | rule SAME_RECORD (Robert Geijn vs Robert A. Geijn, Crossref positions 13 and 19) | none |
| cand-789cf67a… | REJECTED | PROBABILISTIC | below reject (Robert Geijn vs Robert A. van de Geijn) | 0.0707 |
| cand-81867806… | REJECTED | PROBABILISTIC | below reject (Robert A. Geijn vs Robert A. van de Geijn) | 0.1015 |
| cand-415b8b3d… | UNRESOLVED | PROBABILISTIC | in LLM band, LLM not configured (Robert A. Geijn vs Robert Geijn) | 0.5214 |
| cand-9b7a123a… | UNRESOLVED | PROBABILISTIC | in LLM band, LLM not configured (Burt Kaliski vs Burt Kaliski) | 0.6457 |
| cand-08636dbe… | CONFLICT | EXACT_ID | SAME_RECORD_ORCID_EQUAL + ORCID_GROUP_CONTESTED (Srinivas Aluru, OpenAlex #8 and #9) | none |
| cand-7931501d… | CONFLICT | EXACT_ID | ORCID_EQUAL, ORCID_GROUP_GUARD + ORCID_GROUP_CONTESTED (van de Geijn vs Robert Geijn) | none |
| cand-7d51f57c… | CONFLICT | EXACT_ID | SAME_RECORD_ORCID_EQUAL + ORCID_GROUP_CONTESTED (Robert Geijn vs Robert A. Geijn) | none |

The first five are the report's false negatives; the last five are undecided matches.

## Findings only (nothing was changed or tuned)

1. The "Robert A. van de Geijn" cluster accounts for 9 of the 10 misses. The dropped particle "van de" and the middle initial look relevant to name features. `cand-728ce640` is the SAME_RECORD rule rejecting a pair the human labelled MATCH.
2. The three ORCID_GROUP_CONTESTED conflicts all carry equal ORCIDs and a human MATCH. The contested-group guard should be inspected for over-strictness or for one bad ORCID assignment contaminating a group.
3. Kartaszynski: scores near 0.09 to 0.10, likely from Unicode combining marks and "ł" in normalization and a `fullGivenConflict` firing on a diacritic-only difference.
4. Burt Kaliski: identical name, UNRESOLVED only because no adjudicator ran. This is design behaviour, not a defect.

Tuning warning (agent): these 230 labels are now evaluation data. Changing features or thresholds after reading these 10 items would contaminate the set and weaken the GOLD claim for the 180-pair slice. A matcher change would need fresh held-out labels, or these items declared a development split.

## Defects, risks, manual action

- No defect seen in the labels or the tool. Counts reconcile (199 + 26 + 5 = 230; 225 eligible = confusion total).
- Only one slice is gold-sufficient. The set is 199 of 225 MATCH, and the 26 NON_MATCH give weak evidence against over-merging. Probabilistic over-merge risk is unmeasured (20 NON_MATCH, all rejected). No real LLM adjudication was evaluated.
- Architect to decide: the 5 AMBIGUOUS items (cand-0d874862, cand-3d4e6ec5, cand-42d2e367, cand-9fb2ef3e, cand-dff0e016; excluded from every metric above), and whether the 10 disagreements justify a matcher change, and if so how a held-out set will be provided.

BLOCKED-ON OWNER: none
NEXT GATE: gold-set evaluation and match-policy review (human).
