# Phase 16 decision 09: one offline-ratings recording run

Recorded by the orchestrator on 2026-11-28.

## Correction to decision-07 item 4
Decision-07 said the rating tables could be derived without a collector run. That was wrong. ratings_derive.py
(ratings-derive-v1) reads its inputs only from the run-record.json of an `offline-ratings` run made by
experiments/tools/offline_run.py (p16common.load_run). That run generates no data. It only verifies and records the
hashes of the rating sheet, its meta, the rating key and the ratings file.

## Decision
The human chose "One recording run" over changing the tool. Effects:
1. ratings_derive.py stays as pre-registered, with no code change.
2. experiment-engineer prepares the approval record for one `offline-ratings` run. The human commits it and runs the
   collector command personally (decision-05).
3. experiment-engineer then derives the rating tables from that run.
