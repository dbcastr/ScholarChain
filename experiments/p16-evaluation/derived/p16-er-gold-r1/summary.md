# Entity resolution on the gold set (er-gold-derive-v1), run p16-er-gold-r1

Run status SUCCEEDED; adjudicator none. Measured values only.

Independent join: 225 eligible decided pairs; excluded {'ambiguous': 5}. The confusion matrix equals the harness's (checked).

Strata: non-obvious 28 eligible (census), same-work 202 of 329 labelled; weight 1.62871; 54 same-work clusters.

| scope | n | precision | recall | f1 | coverage | unresolved |
|---|---|---|---|---|---|---|
| all (unweighted) | 225 | 1 | 0.949749 | 0.974227 | 0.977778 | 0.008889 |
| non-obvious | 26 |  | 0 |  | 0.884615 | 0.038462 |
| same-work | 199 | 1 | 0.969231 | 0.984375 | 0.98995 | 0.005025 |


Recall is conditional on blocking (only blocked pairs are in the queue): an upper bound on end-to-end recall. Per-path counts at 10K are NOT-FEASIBLE offline (the ER run report was in S3). LLM path n = 0.

Harness mode GOLD; harness overall precision 1, recall 0.949748743718593.
