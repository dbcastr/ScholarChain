# Phase 09 repair 05: re-review findings N1-N5

## Findings routed

- Source: code-reviewer, review-report-02.md, `VERDICT: REQUEST_CHANGES`.
- Original findings: 11 FIXED; finding 5 PARTIALLY FIXED, with the remainder tracked as N1.
- New findings: N1 (major), N2 to N5 (minor).
- Routing, sequential because only one sbt process may run at a time:
  1. **storage-engineer**: N4. Refuse the whole name-index load when any named exclusion cannot be marked (MARKER_UNAVAILABLE at build time, or a marker write that is refused at write time), as the HardMaxMarkerKeys overflow already does. Test it.
  2. **rag-engineer**:
     - N1: verified numbers must be bound to the field each assertion kind actually checks, and to the stated measure;
     - N2: small number words;
     - N3: more person cues, and single-surname spans;
     - N5: servableAnswer recomputes the answer hash;
     - add the N1 inputs to the adversarial set;
     - get a fresh passing `sbt check`.
- Then code-reviewer re-reviews in a fresh context, scoped to N1-N5 and to the new repair diff.

## Disclosed for the human gate

- code-reviewer again had four read-only grep commands blocked by guard-dangerous (grep-pattern false positives). One block was a repeat of a form already blocked once, which the reviewer itself called a mistake. The same information was then read with the Read tool, which the reviewer discloses may count as a "variant".
- Reviewer opinions on the gate items (the human decides): the community-records gap is acceptable to defer; the in-place v1 prompt edits are acceptable, with v1 to be frozen after ratification; the audit residual risk is acceptable because it fails closed. Phase 10 should issue query IDs per attempt and serve only through servableAnswer.
