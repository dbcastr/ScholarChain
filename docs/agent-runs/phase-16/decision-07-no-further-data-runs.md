# Phase 16 decision 07: no further data runs; do the tooling fix

Recorded by the orchestrator on 2026-11-28, from the human architect's words: "Do the tooling fix. We shouldn't have to do anymore data runs, all the raw data is already there. Then give me instructions on how to do the ratings again".

## Decision
1. **The ten offline collector runs are the complete raw evidence for Phase 16.** They ran from p16-repro-regen-r1 to p16-deploy-records-r1 and were committed through 28cf4cb. No further collector or data run takes place.
2. **The bounded pipeline replay is dropped from Phase 16.** That is `scripts/run-bounded-pipeline.sh --local`, twice, by deploy-engineer. The write-up reports it as not performed.
3. **The tooling fix goes ahead.** It changes only derive scripts and re-derives tables from the committed raw directories, which stay unchanged. This is repair-07.
4. **Answer ratings stay with the human.** The ratings are the human's own judgements, not a data run. Once the ratings and the key are committed, experiment-engineer derives the rating tables directly with the committed ratings_derive.py. A collector run is not needed for that. The derived manifest binds the hashes of the ratings file, the key and the sheet.
