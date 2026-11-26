# Phase 15 agent report 138: experiment-engineer, review-report-40 fix round for e0 (work order 118; decision-21)

Archived by the orchestrator on 2026-11-26, condensed from the agent's final report.

## Orchestrator verification
- `git diff HEAD -- experiments | sha256sum` = 83e1b63dd0233a5bbf1c2438d484f488905a5a676ea99fc2c1077941a9b93019 (tracked files).
- **Files:**
  - questions.json 1aa548d9…0cc60 (unchanged)
  - labels.json 2e27d1918850fbe1460829091011876d64ec80a486f17cd1d0553b4f6c22c17e
  - manifest.json cd28d47d2a5c29412d6c80dee7ec7d2af1f397430262658bf0ff4336e0b4f858
  - derive.py a21b76a6…8bde
  - build_labels.py 30324339…b221
- test_derive.py and test_build_labels.py both OK. The committed inputs are unchanged.

STATUS: COMPLETE
OWNER: experiment-engineer

## Fixes
**Labels and notes**
- **F1:** each question pre-registers graph.expectedServed, precisionCeiling and recallCeiling from the documented stage behaviour.
  - Examples: q03, q07 and q33 at 1/11; q06 at 2/13; q10 at 1/45; q20 at 10/17; q21 at 11/18; q26 at 0; q27 at 0.1; q09 recall ceiling 0.93.
  - derive reports raw set precision, the ceiling, setPrecisionRelative and servedConformance. The README's "perfect = 1" claim is corrected.
- **F4:** tied groups at the cutoff. q05 and q22 (62-way ties) set expectedIds empty, so identifier recall is "not applicable"; allowedIds holds the whole group.
- **F5:** probes q11 and q33 expect identity RESOLVED and are marked `probe: id-form`.
  - q11 keeps "answer" as expected behaviour and adds `knownDefect` (decision-21, predictedAbstain true).
  - q33 is the no-cue control.
- **F9:** the q21 subject rank is 33 (top-50 fallback), recorded as graph.subjectRank.
- **F10:** the notes use the decision-21 wording (1,406 characters).
- **F11:** gradeScale states the exact 0-3 graph rule and the semantic rule.

**derive**
- **F2:** graphRunId and metricVersions are compared with the labels. On a mismatch, graph values are null and the summary opens with GRAPH RUN MISMATCH.
- **F3:** comma thousands separators ("19,225" is 19225; "1,2" stays two numbers).
- **F6:** with empty allowedIds, any cited ID gives identifierPrecision 0.
- **F7:** graph served-order @K metrics are never aggregated (renamed `graphServedOrder…`). The graph headline is set precision, the relative precision, conformance and recall. A semantic list with items but no relevant one scores 0; an empty list is null and counted in semanticEmptyLists.
- **F8:** when requests.csv is unreadable, queryComplete is null and the banner reads QUERY REPLIES UNKNOWN.

**Tests**
- **F12:** the Scala CoauthorKnown answers are pinned in both argument orders (`coauthor-e1a269b5…`, alternate policy `coauthor-9aad0821…`).

**Reviewer risks**
- Probes are excluded from all means (31 aggregated questions) and shown in a separate probes table with prediction-held.
- A QUESTIONS NOT SENT banner appears on a deadline cut.

## Checks
- `build_labels.py --check`: CHECK OK.
- The manifest is valid (query cost 3.3) with questionsSha256 unchanged.
- **Dry-score:**
  - relevant-only run: accuracies 1, conformance 0.74;
  - plan-conformant run: precision equals the ceiling everywhere (q26 undefined, ceiling 0);
  - null run: 0 or null.
- d-query-scaling r1 re-derived: raw unchanged, reproducible.
- **Tests:** test_derive 61 OK, test_build_labels 10 OK.
