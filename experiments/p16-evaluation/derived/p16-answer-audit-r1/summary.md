# Answer audit (answer-audit-v4), run p16-answer-audit-r1

Measured values only. The independent audit covers numbers and identifiers, not prose. Coauthor-edge and graph-path validity on real data have n = 0 in e0 r1 (no such item was served). pathCorrect (v13) is 1 of 3, an abstention-driven score: it validated 0 path facts.

| measure | k | n | value | wilson low | wilson high | cp low | cp high | bootstrap low | bootstrap high | note |
|---|---|---|---|---|---|---|---|---|---|---|
| claim support (VERIFIED / claims), system verifier | 55 | 61 | 0.901639 | 0.801554 | 0.954135 | 0.798104 | 0.96304 |  |  | claims within an answer are not independent |
| PARTIALLY_SUPPORTED / claims | 1 | 61 | 0.016393 | 0.0029 | 0.087189 | 0.000415 | 0.087988 |  |  | reported separately |
| contradiction rate, system (CONTRADICTED / claims) | 0 | 61 | 0 | 0 | 0.059244 | 0 | 0.058681 |  |  | the verifier's self-report |
| contradiction rate, independent audit (DISAGREES / audited) | 0 | 53 | 0 | 0 | 0.067582 | 0 | 0.067235 |  |  | answer-audit-v3; claims within an answer are not independent |
| audit agreement (AGREES / audited) | 53 | 53 | 1 | 0.932418 | 1 | 0.932765 | 1 |  |  | answer-audit-v3 |
| claim support, category bridge-researchers | 9 | 9 | 1 |  |  | 0.663733 | 1 |  |  | per category |
| claim support, category coauthor-breadth | 15 | 15 | 1 | 0.796117 | 1 | 0.781981 | 1 |  |  | per category |
| claim support, category communities | 1 | 2 | 0.5 |  |  | 0.012579 | 0.987421 |  |  | per category |
| claim support, category components | 3 | 3 | 1 |  |  | 0.292402 | 1 |  |  | per category |
| claim support, category coreness | 9 | 9 | 1 |  |  | 0.663733 | 1 |  |  | per category |
| claim support, category evidence-identity | 1 | 1 | 1 |  |  | 0.025 | 1 |  |  | per category |
| claim support, category evidence-semantic | 3 | 5 | 0.6 |  |  | 0.146633 | 0.947255 |  |  | per category |
| claim support, category institutions | 0 | 3 | 0 |  |  | 0 | 0.707598 |  |  | per category |
| claim support, category maximum-team-size | 2 | 2 | 1 |  |  | 0.158114 | 1 |  |  | per category |
| claim support, category shortest-path | 3 | 3 | 1 |  |  | 0.292402 | 1 |  |  | per category |
| claim support, category topics | 9 | 9 | 1 |  |  | 0.663733 | 1 |  |  | per category |
| mean claim support per answer |  | 14 | 0.864286 |  |  |  |  | 0.685714 | 1 | bootstrap over answers (n >= 10 and not all equal), else no interval |
| abstention precision (expected and abstained / abstained) | 2 | 20 | 0.1 | 0.027866 | 0.301034 | 0.012349 | 0.316983 |  |  | non-probe questions |
| abstention recall (expected and abstained / expected) | 2 | 2 | 1 |  |  | 0.158114 | 1 |  |  | non-probe questions |
| abstention correct (expected == actual) | 13 | 31 | 0.419355 | 0.264155 | 0.592337 | 0.245476 | 0.609241 |  |  | non-probe questions |
| publication validity | 2 | 2 | 1 |  |  | 0.158114 | 1 |  |  | PUBLICATION items read |
| served METRIC_RECORD equals the extract row | 59 | 59 | 1 | 0.938871 | 1 | 0.939391 | 1 |  |  | every extract field compared |
| answer researcher IDs that exist in the export | 57 | 57 | 1 | 0.936861 | 1 | 0.937333 | 1 |  |  | ID mentions, per answer |
| pathCorrect (v13), an abstention-driven score, not path validity | 1 | 3 | 0.333333 |  |  | 0.008404 | 0.905701 |  |  | path facts validated: 0; a no-path label scores True when no GRAPH_PATH item was served (PLAN.md 5.1) |


Audit verdicts: {'AGREES': 53, 'NOT_AUDITABLE': 2, 'NOT_AUDITED': 6}. System statuses: {'PARTIALLY_SUPPORTED': 1, 'UNSUPPORTED': 5, 'VERIFIED': 55}.


Primary abstention reasons (abstention-reason-v1 code first): {'identity': 13, 'model abstained': 2, 'not found': 1, 'synthesis failure': 4, 'unsupported plan or window': 1}.


Issue codes grouped as "other" (no pre-registered mapping), with their questions:

- none
