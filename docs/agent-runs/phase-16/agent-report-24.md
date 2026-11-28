# Phase 16 agent report 24: experiment-engineer, rating tables from p16-answer-rating-r1

Recorded by the orchestrator on 2026-11-28, condensed. Values are copied exactly.

STATUS: COMPLETE, with one reported gap (summary.md provenance wording). OWNER: experiment-engineer.

## Run
- p16-answer-rating-r1 SUCCEEDED (the human ran the collector; output "SUCCEEDED raw results in
  .../experiments/p16-answer-rating/raw/p16-answer-rating-r1"). Start and end 2026-11-28T20:52:12Z.
- Manifest b0b10ad6…f58f (16d66bb); approval record committed in 4c212c2, expires 2026-11-30T12:00:00Z.
- Raw: run-record.json e81ef7f8675084e88db73b4c5bbad599c79e2702079c67dfc720331895200dd5, inputs-verified.json
  e507257e…11eb. Unchanged by the derivation. Collector offline_run.py 6229229e…591d. Cost USD 0.

## Derivation
- `python3 -I experiments/tools/ratings_derive.py experiments/p16-answer-rating/raw/p16-answer-rating-r1` exit 0, output
  experiments/p16-evaluation/derived/p16-answer-rating-r1/ (7 files, not edited by hand). A second derivation into the
  scratchpad was byte-identical (diff -r and pairwise sha256); no field varies.
- derived-manifest bindings: ratings_derive.py 80471ebeff77bb875571a748489feacf06defec64420dc694208ec722e3d92f7,
  p16common.py 5257bfcf…3b20 (equals the run record's collector.commonSha256), sheet a2f0613b…02b9, meta 57dee1d4…5351,
  key 08284e62…282c, ratings e121b222…cafd, runRecordSha256 e81ef7f8…0dd5. ratingsCommit
  034520ed1223de490ab4c60830495845492de9db.
- Interval rules met: all 6 summary rows have n >= 10 and at least 3 distinct values, so bootstrap (seed 20261127);
  both flags Clopper-Pearson, n 21 and 33. consistency.csv is header only (no re-rate).
- test_ratings.py: 5 tests OK.

## Results (copied exactly)
| dimension | group | n | median | mean | bootstrap 95 % |
|---|---|---|---|---|---|
| usefulness | all | 33 | 3 | 3.242424 | 2.909091 to 3.575758 |
| usefulness | answered | 12 | 4.5 | 4.083333 | 3.5 to 4.666667 |
| usefulness | abstained | 21 | 3 | 2.761905 | 2.52381 to 3 |
| clarity | all | 33 | 4 | 3.484848 | 3.212121 to 3.727273 |
| clarity | answered | 12 | 3.5 | 3.416667 | 2.916667 to 3.916667 |
| clarity | abstained | 21 | 4 | 3.52381 | 3.190476 to 3.809524 |

- Distribution 1..5: usefulness 0/7/17/3/6; clarity 0/4/11/16/2.
- abstentionAppropriate: 3 of 21, 0.142857, CP 0.030489 to 0.363424 (answered items NA).
- factualConcern: 6 of 33, 0.181818, CP 0.069788 to 0.354601.

## Side by side with the e0 automatic results (not combined)
- The sheet's abstained column matches e0 actualAbstain on all 31 non-probe questions.
- abstentionAppropriate=Y on q31/R28, q32/R05 and q21/R10. e0 expectedAbstain=true for exactly q31 and q32; for q21 e0
  has expectedAbstain=false (reason identity). e0 abstention precision 2/20 = 0.1 and the ratings' 3/21 have different
  definitions and denominators.
- factualConcern=Y on the answered items q01/R15, q20/R17 and q26/R20. Each has 9 claims, all VERIFIED and all AGREES in
  the independent audit. The audit covers numbers and identifiers, not prose.
- The answered items with UNSUPPORTED or PARTIALLY_SUPPORTED claims (q19/R09, q30/R25) have factualConcern N.

## Gap
summary.md says "One rater, not blind" and "Re-rating present: False", but its heading is "# Human answer ratings
(ratings-derive-v1)" and it does not say model-drafted, human-reviewed, or zero changes from the draft. The tool is
frozen and the derived files are not edited. The full provenance is in the committed manifest notes, and the
documentation-engineer write-up carries the label.

## Guard refusal
A comparison command using shell variables and `(cd $D && sha256sum *)` subshells was refused ("The command word
('__CMDSUBST__') is or contains a shell expansion or command substitution ... Name the command literally"). The agent
did not retry it. It then ran two plain read-only commands with literal paths (diff -r, sha256sum), which the guard
allowed. Orchestrator disposition: accepted, as in repair-07 (the glued `$h` case). The guard's message names this as
the route, and both commands are read-only.

## Orchestrator observation
The rater flagged factual concerns on three answers that every automatic check passed, and did not flag the two answers
that the claim audit found partly unsupported. Ratings and automatic metrics are reported side by side, never combined.
Because the ratings are a model draft accepted unchanged, the write-up must not present this as a human judgement that
disagrees with the verifier.
