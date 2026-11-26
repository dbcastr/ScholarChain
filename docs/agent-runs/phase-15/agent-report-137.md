# Phase 15 agent report 137: experiment-engineer, e0-fused-retrieval extract, questions, labels and manifest (work order 118 part B, final)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

## Orchestrator verification
- `git diff HEAD -- experiments | sha256sum` = 45e504d983e439a8c7ba6f6ca996bdb897077b4b804ac746f8247038b081c91d (tracked files).
- **New files:**
  - questions.json 1aa548d99d3b307215fdd2834ce157acc207cd0d9e049fc69eeb98b6a9d0cc60
  - labels.json 6531d5aa0ce4e4c16b8d1dee219f2b619017eca41b1a0529ffeee5a26006dcd6
  - manifest.json 2e04790b2310fa6ed4da7c77d6c3e058b8d36ccc143fc09df251ae9e3f435bd6
- The extract totals 4,036,805 bytes.
- test_derive.py and test_build_labels.py both OK.
- The human's committed inputs (d21424e) are unchanged.

STATUS: COMPLETE
OWNER: experiment-engineer

## Extract (e0-extract-v2)
- Read only from /home/daniel/scholarchain-scratch/e0-fused-retrieval/inputs (never copied), verified against the committed SHA256SUMS and `_manifest.json`. Output is byte-identical on a second run.
- Researcher IDs are interned into researchers.jsonl.gz, and other files use indexes.
- Coauthor edge IDs are dropped after checking all 242,251 against the core CoauthorEdgeId formula; build_labels recomputes them.
- **Files:**

  | File | Records | Bytes |
  |---|---|---|
  | researchers | 42,633 | 1.61 MB |
  | researcher-metrics | 58,077 | 0.92 MB |
  | coauthor-edges | 242,251 | 0.85 MB |
  | graph-edges | 99,226 | 0.63 MB |
  | graph-nodes | 1,816 | 0.03 MB |
  | extract-manifest.json | | |

## Questions, labels, manifest
- **Questions:** questions.json is exactly `scholarchain-question-set-v1`, 33 questions over all 11 spec categories. It includes probes q11 (ID after a person cue) and q33 (ID with no cue), and controls q14 (no path), q31 (unknown name) and q32 (window without a stored ranking).
- **Labels:** labels.json is `e0-labels-v1`, bound by questionsSha256 to graph run run-ae9b974a… and graph-metrics-v1. `build_labels.py --check` printed "CHECK OK".
- **Partly measured, by design:**
  - q25 and q28: graph not measured (topic and institution filters select only semantic summaries);
  - q14, q31 and q32: controls;
  - q26: thin, with an expected top-N of 6.
- **Manifest** (kind query-set): 33 questions, bound USD 3.30, 75 min, pause 20 s, 250 evidence reads per query at 5/s, metric period 60 s, questionsSha256 1aa548d9…. It passes sc_experiment_manifest_errors and sc_experiment_questions_errors via a read-only scratch validator; the cost check gives 3.3.

## Dry-score (scratchpad)
- It found and fixed a scorer bug: QS_ID_RE accepted only `sc-researcher:` IDs, and many researchers have `orcid:` IDs (new test_query_set_identifier_shapes).
- A perfect synthetic system scores 1 on every defined value. P@5 and P@10 stay below 1 where fewer than K items are relevant, and graph nDCG stays below 1 because the served order is unranked; both are by definition.
- A null system scores 0 or null with no errors.

## Other changes
- extract_inputs.py v2, build_labels.py, test_build_labels.py (9 tests), derive.py (58 tests), README (e0 "Built" section).
- d-query-scaling r1 re-derived again: raw unchanged, reproducible.

## Risks
- A unique display name may still be AMBIGUOUS in the ER name index.
- labels.json embeds build_labels.py's sha256.
- The planner defect will make q11 abstain unless it is fixed first (human decision pending).
