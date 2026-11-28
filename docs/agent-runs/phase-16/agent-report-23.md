# Phase 16 agent report 23: experiment-engineer, offline-ratings manifest (decision-09)

Recorded by the orchestrator on 2026-11-28, condensed. Values are copied exactly.

STATUS: COMPLETE. OWNER: experiment-engineer.

- **Created:** experiments/p16-answer-rating/manifest.json (untracked; the human commits it), sha256
  7cc57f4f40d87f85208986aa83514fe27cdaf346b6bc65186363588595a55014. The template, offline_run.py and
  ratings_derive.py are unchanged; the template stays as committed history.
- **Inputs (root repo):**
  - rating-sheet-v1.csv a2f0613b6a3fef53ed15e49bc1a950f9d3b6fbb52b8f4cb268a28eb4567c02b9 (equals meta sheetSha256)
  - rating-sheet-v1.meta.json 57dee1d497fd3a769d7674815c7e5cd96f01b9796a3cc01cfe2bd63bf54b5351
  - rating-key-v1.csv 08284e62f460dfc67943b4d8d93753225ee4d05346f1517716ea14829954282c (equals meta keySha256)
  - ratings/DC-2026-11-28.csv e121b22238a923c29f77e7ad1789bb7b4e166b17f78d8bfec42a1878322ccafd
- **No rerate input.** It is optional in offline_run.py (KINDS line 154, validate_manifest 187-211) and in
  ratings_derive.py (line 88). Without it consistency.csv holds the header row only. The agent checked the
  no-rerate path on synthetic data with a scratch script; the committed test_ratings.py does not cover it.
- **Validation:** `offline_run.py --validate-manifest` PASS (kind offline-ratings, 4 inputs). verify_inputs: all four
  VERIFIED. The ratings pass ratings_derive.validate (33 items, each once, values in range). test_ratings.py 5 OK,
  test_offline_run.py 22 OK. sbt check not run (no Scala changed).
- **Collector command (human, decision-05):**
  `python3 -I experiments/tools/offline_run.py --manifest experiments/p16-answer-rating/manifest.json --approval-record docs/agent-runs/phase-16/experiment-approval-p16-answer-rating-r1.md --work-dir /home/daniel/scholarchain-scratch/p16-work`
- **Order:** commit manifest.json, then the approval record in a later commit with git_sha = the manifest commit; tree
  clean; no other commit in between.
- **Cost:** USD 0.

## Orchestrator observation
The ratings file's sha256 (e121b222…cafd) equals the sha256 recorded for model-draft-v1.csv in this session's draft
report. The committed ratings are therefore byte-identical to the model draft: zero cells were changed in review.
This corrects decision-09, which said the change count was not measured. The human was asked whether to keep the
ratings as they are or edit them first, and chose "Keep as is".

## Follow-up (same agent): manifest notes corrected
- Only `notes` changed. The "not measured" sentence was replaced by: the ratings file is byte-identical to the model
  draft (equal sha256 e121b222…cafd), so the human accepted the draft with zero changes; the draft file itself was not
  kept. The other limitations are kept: model-drafted, human-reviewed (decision-08), not an independent first pass;
  no re-rate and no consistency measure; one rater, not blind.
- **New manifest sha256: b0b10ad6b4e8485ab95c4337c86c57839375ff1784bd1c6ef98553a502bff58f** (replaces 7cc57f4f…5014;
  the orchestrator recomputed it with sha256sum and it matches).
- `--validate-manifest` PASS; verify_inputs: all four inputs VERIFIED.
