# Phase 11 repair 17: re-review findings R2-1 (hook newline bypass) and R2-2 (rag citation)

## Rerun evidence from the previous step

- `review-report-02.md` (code-reviewer, second pass): `VERDICT: REQUEST_CHANGES`.
- Closed: F1, F2, F4, F5, F6, F7, D1, D2, D3, B1.
- Production repairs: no critical or major finding.
- F3 is NOT closed. It is the only critical finding (R2-1).
- Minor findings:
  - R2-2 (rag citation)
  - R2-3 (reuse of the er-policy-v2 label)
  - R2-4 (`aws s3 sync` in the OpenAlex full download)

## Findings routed

| ID | Severity | Owner | Change |
|---|---|---|---|
| R2-1 | critical | factory-engineer | Fix `.claude/hooks/guard-dangerous.sh`: a quoted word with a newline splits one segment into two fake segments, which reopens F3 (`git --output`, `find -exec rm`, `sed w`). Refuse any word that holds a newline or control character in reviewer mode, or encode the segments. Make sections 1–7 and FLAT safe as well. Add the reviewer's three failure inputs plus variants to `test-hooks.sh`. The diff stays unratified until the human decides. |
| R2-2 | minor | rag-engineer | `Synthesis.scala:673` vs `691-700` and `1266`: an edge-count claim becomes exact through completeness facts it does not cite. Require the completeness evidence (a degree-complete endpoint metric, or a structurally complete path) to be cited by the claim. Make the doc comment true, and add a feature test that fails today. |

The two owners work in parallel. Only rag-engineer runs sbt; factory-engineer runs the hook suite and the validator, not sbt.

## Not routed (recorded for the human gate)

- **R2-3, ER policy label.** The confidence cap is stamped with the existing `er-policy-v2`, so the policy version cannot tell old and new confidence apart. This needs a human decision: accept and record it, or bump the label in ER, the rag config and the core example together.
- **R2-4, OpenAlex full sync.** `aws s3 sync` can copy objects outside the manifest. It is minor, opt-in and already disclosed. Possible follow-up for dataset-engineer: an include list built from the manifest.
- **Naming nit.** The tests use `researcher-metrics-v1` as a metric-version label, which is also the name of the retired schema.
