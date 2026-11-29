# Figure: why the e0 answers abstained

Owner: documentation-engineer. Phase 17, 2026-11-28.

Data: [`experiments/p16-evaluation/derived/p16-answer-audit-r1/abstention_reasons.csv`](../../experiments/p16-evaluation/derived/p16-answer-audit-r1/abstention_reasons.csv)
(answer-audit-v4, rules `answer-audit-v3`, over the 33 answers of run `e0-fused-retrieval-p15-10k-07-r1`,
2026-11-26). The counts below are the `primaryReasonGroup` column of that file, tallied by hand; nothing was
re-measured. 21 of 33 answers abstained; 12 answered.

```mermaid
pie showData
    title e0 abstentions by primary reason group (21 of 33 answers)
    "identity (IDENTITY_UNRESOLVED)" : 13
    "synthesis failure (OUTPUT_TRUNCATED, OUTPUT_INVALID)" : 4
    "model abstained (MODEL_ABSTAINED)" : 2
    "not found (NO_EVIDENCE)" : 1
    "unsupported plan (UNPARSED_RESEARCHER_NAME)" : 1
```

| Primary reason group | Count | Questions |
|---|---|---|
| identity | 13 | q08, q09, q10, q12, q13, q15, q17, q18, q21, q23, q24, q29, q31 (control) |
| synthesis failure | 4 | q04, q05 (OUTPUT_TRUNCATED); q25, q27 (OUTPUT_INVALID) |
| model abstained | 2 | q14 (control), q28 |
| not found | 1 | q32 (control) |
| unsupported plan or window | 1 | q11 (probe; the decision-21 planner defect) |

Context and caveats: [`docs/evaluation.md`](../../docs/evaluation.md) section 4. q14 and q28 abstained yet still
served claims.
