# Retrieval tables (retrieval-tables-v1), run p16-answer-audit-r1

Over 31 non-probe questions of e0 r1 (fused retrieval only). Measured values only.

| metric | n | value | interval |
|---|---|---|---|
| planExact | 31 | 1 | CP 0.887811-1 |
| planOperationsExact | 31 | 1 | CP 0.887811-1 |
| identityCorrect | 20 | 0.4 | CP 0.19119-0.639457 |
| abstentionCorrect | 31 | 0.419355 | CP 0.245476-0.609241 |
| topNExactOrder | 7 | 0.714286 | CP 0.290421-0.963307 |
| graphSetRecall | 26 | 0.457692 | bootstrap 0.273077-0.65 |
| graphSetPrecision | 14 | 0.640636 | bootstrap 0.420021-0.868393 |
| graphSetPrecisionRelative | 13 | 0.992823 | bootstrap 0.978469-1 |
| semanticP@5 | 9 | 0.177778 | none (n < 10 or all equal) |
| semanticP@10 | 9 | 0.1 | none (n < 10 or all equal) |
| semanticRR | 9 | 0.666667 | none (n < 10 or all equal) |
| semanticNdcg@10 | 9 | 0.659167 | none (n < 10 or all equal) |
| claimSupport | 13 | 0.853846 | bootstrap 0.684615-1 |
| identifierPrecision | 17 | 0.935829 | bootstrap 0.812835-1 |
| identifierRecall | 25 | 0.48 | bootstrap 0.31-0.66 |
| numericAccuracy | 5 | 1 | none (n < 10 or all equal) |


Not measured: aggregate Recall@K; semantic Recall@K (NOT-FEASIBLE, decision-20); graph-only and vector-only end-to-end modes (decision-16); OpenSearch.
