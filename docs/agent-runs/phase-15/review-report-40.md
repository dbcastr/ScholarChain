# Phase 15 review report 40: code-reviewer, independent review of the e0-fused-retrieval evaluation data and scoring (work order 121, prompt-only; APPROVE, 12 minor findings)

Archived by the orchestrator on 2026-11-26, condensed from the reviewer's report. This is the spec :2136-2137 independent review of evaluation data.

- **Scope:** diff 45e504d9…c91d, confirmed before and after.
- **Hashes:** questions 1aa548d9…, labels 6531d5aa…, manifest 2e04790b…, derive 3f7b3481…, build_labels 46b35b02… (equal to labels.builder.sha256), extract-manifest 281d1633… and provenance c139a280… (equal to labels.inputs).
- **Scratch parts:** every one equals the committed SHA256SUMS.

VERDICT: APPROVE

## Verified
- **Questions:**
  - all 11 categories;
  - every one of the 33 plans traced through QueryPlanner and matching the intended operations, metric and window;
  - the q11 defect confirmed, and q33 resolves by ID;
  - deterministic seeded selection, with no system output yet.
- **Labels, hand-checked against the full exports:**
  - q01 top 10 (tie at 133 broken by ID), q22 (62-way tie at coreness 61), q20, q08 (8 coauthors), q12 (distance 2, 2 DAG edges), q15 (component 19,225), q19 (community 16), q27 (218 affiliated researchers), q25 (41 HAS_TOPIC edges).
  - The CoauthorEdgeId, MetricRecordId and EvidenceId formulas match core byte for byte, and served IDs can match the labels.
- **Extract:** verified and deterministic; nothing the labels need is lost; about 4.0 MB.
- **derive v13:** the complete-reply rule, null handling, banners, seeded bootstrap, QS_ID_RE (equal to the planner's IdToken), review-report-35 fixes 1-5 and the per-experiment bound. The d-query-scaling re-derive is clean.
- **Manifest:** within the schema; the cost and duration rules pass.

## Minor findings (owner experiment-engineer)

**Label and notes items** (the reviewer recommends fixing these before the labels are committed, to avoid post-hoc changes):
- **F1:** for named-subject ranking-plan questions (q03, q06, q07, q33, q20, q21, q10), the planner's documented behaviour always fetches the stored top-k (plus the distinct-coauthor top 10 for bridge plans), and those records are labelled non-relevant. So a plan-conformant system's graph set precision is capped (about 1/11 to 0.6) and mixes design ceilings with defects. The README's "perfect run = 1" holds only for a synthetic run. Pre-register a per-question expected-served set or ceiling, or document it.
- **F4:** q05 and q22 have 62-way ties, but expectedIds holds only the lowest ID. Use the tied group, or leave it unset on ties.
- **F5:** the q33 and q11 ID probes have intended.identity = [], so identityCorrect is null although the resolver records RESOLVED for an ID.
- **F9:** the README calls the q21 subject "a top-10 bridge"; it ranks 33rd (top-50 fallback).
- **F10:** the manifest notes say the planner defect was "routed to rag-engineer"; there is no routing record (a human decision is pending).
- **F11:** the gradeScale text does not match the code (grade 2 for weaker edges with at least 2 joint publications; graph grades run 0-3).

**derive items:**
- **F2:** derive never compares explain's graphRunId and metricVersions with the labels, so a mismatched deployment silently scores graph metrics as 0.
- **F3:** QS_NUMBER_RE splits "19,225". Thousands separators are not handled or tested.
- **F6:** controls q31 and q32 have empty allowedIds, so a hallucinated ID gives identifierPrecision null instead of 0.
- **F7:** graph P@K, nDCG and RR are aggregated on an unranked served order. Semantic nDCG is null when every grade is 0 or the list is empty, so those questions drop out of the mean and inflate it.
- **F8:** when requests.csv is unreadable, queryComplete is 0 and the banner says INCOMPLETE; it should be null and "REPLIES UNKNOWN".

**Tests:**
- **F12:** the edge-ID unit tests build fixtures with the same function. Pin the Scala CoauthorKnown answer (`coauthor-e1a269b5…`).

## Risks
- labels.json is not bound by sha in the runner; the binding rests on the approval commit.
- Questions cut by the deadline show only in counts, with no banner.
- The q11 known-defect probe is included in the overall means; report it separately.
- A unique display name may be AMBIGUOUS in the ER name index.
- The graph token budget (6,000) overflows on bridge questions and q09.
- numericAccuracy is lenient.
- Slow evidence reads could hit the 75 min deadline.
