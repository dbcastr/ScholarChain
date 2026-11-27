# Phase 16 agent report 07: experiment-engineer, rating sheet build (verbatim)

STATUS: COMPLETE
OWNER: experiment-engineer
WORK ORDER: Phase 16, decision D6. I built the human answer-rating sheet for the 33 e0 r1 answers by following step (1) of experiments/p16-answer-rating/manifest.template.json and PLAN.md 5.4.

The sheet, its meta file and the off-repo key are written (33 items). Two caveats:
- My check that no hidden question ID, status or category value appears inside the answer text was refused by the guard, and I did not retry it. So the "no hidden fields" confirmation rests on the sheet's header and the generator code, not on a scan of the cell contents.
- I wrote nothing in ratings/. That rule is policy only.

FILES CREATED (sha256):
- /home/daniel/Projects/ScholarChain/experiments/p16-answer-rating/rating-sheet-v1.csv
  a2f0613b6a3fef53ed15e49bc1a950f9d3b6fbb52b8f4cb268a28eb4567c02b9
- /home/daniel/Projects/ScholarChain/experiments/p16-answer-rating/rating-sheet-v1.meta.json
  57dee1d497fd3a769d7674815c7e5cd96f01b9796a3cc01cfe2bd63bf54b5351
- /home/daniel/scholarchain-scratch/p16-rating-key/rating-key-v1.csv (outside the repo; I did not open, print or summarise it)
  08284e62f460dfc67943b4d8d93753225ee4d05346f1517716ea14829954282c
- The script created the directory /home/daniel/scholarchain-scratch/p16-rating-key/, which did not exist before.

FILES MODIFIED: none. git status shows only the two new sheet files under experiments/p16-answer-rating/. No __pycache__ was created anywhere under experiments/ or the scratch area. experiments/p16-answer-rating/ratings/ does not exist; I did not create it or write into it.

COMMANDS RUN:
1. pwd: /home/daniel/Projects/ScholarChain.
2. The exact command from the work order:
   python3 -I experiments/tools/make_rating_sheet.py --responses experiments/e0-fused-retrieval/raw/e0-fused-retrieval-p15-10k-07-r1/responses.jsonl --questions experiments/e0-fused-retrieval/raw/e0-fused-retrieval-p15-10k-07-r1/questions.json --seed 20261127 --sheet-dir experiments/p16-answer-rating --key-dir /home/daniel/scholarchain-scratch/p16-rating-key
   Output: "WROTE rating sheet (33 items, sheet sha256 a2f0613b…02b9, key sha256 08284e62…282c)". Exit 0 on the first attempt; the guard did not refuse it.
3. Read-only checks:
   - sha256sum of the outputs, the generator and the two sources.
   - jq summary of the meta file (no rubric text, no rows).
   - head -n 1 of the sheet (header only).
   - find for __pycache__ (none).
   - ls of ratings/ (absent; this caused exit code 2 on that check call).
   - git status --short on experiments/p16-answer-rating and experiments/tools.
4. REFUSED by the guard: a content-level check that would have counted questionIds, claim statuses and categories from the raw inputs appearing in the sheet text. It printed counts only. The guard refused it because a path held in a variable ($R/responses.jsonl) was read as a command word, and it said "Do not retry a variant". I did not retry it in any form.

TEST RESULTS: not applicable. No Scala or production code changed and no sbt run was needed. I did not run offline_run.py.

VALIDATION RESULTS:
- Hashes:
  - The sheet and key sha256 printed by the script match sha256sum of the files.
  - The meta file's sheetSha256 and keySha256 equal those values.
  - meta.sources.responsesSha256 = 0ad6b5145df05aa60f8480999291757e5d261a39364a3685de322ffaaa351639; matches sha256sum of responses.jsonl.
  - meta.sources.questionsSha256 = 1aa548d99d3b307215fdd2834ce157acc207cd0d9e049fc69eeb98b6a9d0cc60; matches sha256sum of questions.json.
  - meta.generator.sha256 = a90e5b86ce41bd14007a694e71bcf444524315e1a8ca68fed2909d52412edf41; matches sha256sum of experiments/tools/make_rating_sheet.py.
- Meta summary: version rating-sheet-v1, seed 20261127, items 33.
- Re-rate items from the meta file (rerateItems): R01, R04, R08, R13, R21, R24, R25, R29, R30, R33. The rule in the meta file is that these are re-rated at least 24 h after the first pass, in experiments/p16-answer-rating/ratings/<initials>-<YYYY-MM-DD>-rerate.csv.
- Ratings file header. The human's file goes at experiments/p16-answer-rating/ratings/<initials>-<YYYY-MM-DD>.csv; the meta file lists ratingsFile.columns and rerateFile.columns, which are identical. The header row must be exactly:
  item,usefulness,clarity,abstentionAppropriate,factualConcern,note
  Values: usefulness 1-5; clarity 1-5; abstentionAppropriate Y/N/NA (NA when the system answered); factualConcern Y/N; note is free text. The rubric anchors are in the meta file under "rubric".
- No hidden fields: the sheet's header is exactly `item,question,answerSummary,claims,abstained`. There is no questionId, score, status, label or category column. This is also confirmed in the generator code: build() emits only those five fields, the claims cell holds only claim text joined by " || ", and abstained is yes or no. A question ID, status word or category name appearing by chance inside the answer prose is not checked, because the guard refused the scan (above).

RUN RECORDS: this is an offline sheet build, not an experiment run, so it has no run ID. Commit at HEAD: 1fe6f30 (the tools and template are untracked). Snapshot: e0-fused-retrieval-p15-10k-07-r1 raw. Region: none (offline). Time: 2026-11-27, about 16:02 local (file mtimes).

RAW RESULT LOCATIONS: none written. I only read the e0 r1 raw files.

DERIVED RESULTS AND LIMITATIONS: none. Ratings are pending the human. Per PLAN.md 5.5 the rater is not blind: the question text matches questions.json and the README. The key hides only the item order.

COST: USD 0. No cloud traffic.

ASSUMPTIONS: I ran the command from the repository root (confirmed with pwd), as its relative paths require.

RISKS:
- Possible prose-level leakage of a status word or ID is not checked (above).
- The key lives only in /home/daniel/scholarchain-scratch/p16-rating-key/ until the human commits it. If it is lost, ratings_derive.py cannot map items to questions, although its sha256 is recorded in the meta file.
- No hook protects ratings/; the rule is policy only, as recorded in D6.

MANUAL ACTION REQUIRED:
1. Rate the 33 items from experiments/p16-answer-rating/rating-sheet-v1.csv into experiments/p16-answer-rating/ratings/<initials>-<YYYY-MM-DD>.csv, using the header above.
2. At least 24 h later, re-rate R01, R04, R08, R13, R21, R24, R25, R29, R30 and R33 into the -rerate.csv file.
3. Commit the ratings, then copy the key into experiments/p16-answer-rating/rating-key-v1.csv and commit it.
4. Afterwards, route experiment-engineer to turn the template into manifest.json (step 3).

BLOCKED-ON OWNER: none for this task. Optionally, the human architect or factory-engineer could look at the guard over-block, which refuses a variable-prefixed file path after `&&`/`|` as a command word. That over-block stopped the content-level leakage check.

BLOCKED-ON EVIDENCE: the guard message: "The command word ('$R/responses.jsonl') is or contains a shell expansion or command substitution ... Refused (fail closed). ... Do not retry a variant of this command."

NEXT GATE: the human rates and re-rates, then commits the ratings and the key. After that, experiment-engineer builds manifest.json for human approval. Final gate: a reproducible run and immutable raw results reviewed by the human.
