# Phase 05 agent report: entity-resolution-engineer (review queue for the er-gold run)

Archived verbatim by the orchestrator.

STATUS: COMPLETE
OWNER: entity-resolution-engineer
WORK ORDER: Phase 05 follow-up. Run ResolveCli on the 395-candidate Hadoop run, build the review queue for the human to label, and propose a labeling plan.

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/entity-resolution/review-queue/review-queue-er-gold-v1.jsonl (395 items)
- /home/daniel/Projects/ScholarChain/modules/entity-resolution/review-queue/review-queue-er-gold-v1.jsonl.manifest.json (queue run ID run-442b62c7869a47169a900b6c1917fc5911403c8bfcd9b7ea90fdebf749d07201)

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/modules/entity-resolution/gold/labeling-instructions.md
  - It now points at the new queue (path and eval command).
  - It notes the old queue is kept only because earlier evidence references it.
  - It has a new section "Which items to label (selection plan)" with the exact jq commands.
- The old queue review-queue-samples-v1.jsonl and its manifest are untouched. ReviewQueueSuite references only the old queue, so no test needed changing. No code, policy, config or version label was changed.

COMMANDS RUN (java -cp with the saved classpath, so the sbt server was not used for these):
- Hadoop run used: .../scratchpad/hadoop-er-gold/run=run-0e19bb9a2e11ccc4e3a458a91618af4541384074ada95c13f26787724d82b5c3/snapshot=crossref-2026-10-21_dblp-2026-10-03_openalex-2026-10-14_opencitations-2026-09-08_orcid-2025-10-20. It was resolved from runlink and is the exact directory from the hadoop report.
- ResolveCli --adjudicator none and --adjudicator fake, with config modules/entity-resolution/config/er-local.yaml, code-version = git HEAD 1c35480ee30186405ae994dea1b68a7c14ec4371, attempt 1, decided-at 2026-10-24T00:00:00Z.
  - Outputs: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/5f4cf023-703b-48c6-9dbc-fffcd3e6e716/scratchpad/g1/er-none (run-81ebdc8e5a68f364e64b4e3ef60a6bed567316865419ae26dac99529a7d5a76b) and .../g1/er-fake (run-3e2a347efecdbb3560bf3e3109a91344fa61c906227bab8b1d7d6d0ef824ad12).
- ReviewQueueCli --export <run> --samples datasets/samples --out modules/entity-resolution/review-queue/review-queue-er-gold-v1.jsonl --code-version 1c35480ee30186405ae994dea1b68a7c14ec4371. Output: "review queue: 395 items (RESEARCHER=395); 38 touch a synthetic sample record".
- Regenerated the queue to .../g1/q2.jsonl and compared it with `cmp`. Queue and manifest are both byte-identical.
- EvaluationCli (separate JVM via java -cp) with --queue the new file, --labels gold/labels, --samples datasets/samples, --require-gold false.
- `sbt --client entityResolution/compile`, then `sbt --client check`. An sbt server was already running and I used only the client.
- The code version is the HEAD SHA, and the working tree has uncommitted changes. The old queue used 46cc1a3a.... The code version is a manifest parameter, so it is part of the queue run ID. The human should commit the queue and its manifest together and not regenerate afterwards.

TEST RESULTS: `sbt --client check` exited 0 on the first attempt, with no disconnect. The test totals in the log are, in order:
```
[info] Passed: Total 185, Failed 0, Errors 0, Passed 185
[info] Passed: Total 185, Failed 0, Errors 0, Passed 185
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] elapsed time: 302 s (0:05:02.0)
```
I did not label which total belongs to which project. The log is at .../scratchpad/g1/check.log.

VALIDATION RESULTS:
1. ResolveCli outcomes on 395 candidates (all RESEARCHER). These are UNLABELED results and carry NO accuracy claim: there are no gold labels, so none of these numbers measure precision or recall.

| Run | ACCEPTED | REJECTED | UNRESOLVED | CONFLICT | Unresolved rate | Items in adjudication band |
|---|---|---|---|---|---|---|
| none | 337 | 38 | 15 | 5 | 0.0380 (15/395) | 12 |
| fake | 341 | 38 | 9 | 7 | 0.0228 (9/395) | 12 |

Counts by match path, none run:

| Path | ACCEPTED | REJECTED | UNRESOLVED | CONFLICT |
|---|---|---|---|---|
| EXACT_ID | 36 | 3 | 0 | 4 |
| DETERMINISTIC_BIBLIOGRAPHIC | 288 | 11 | 0 | 0 |
| PROBABILISTIC | 13 | 24 | 15 | 1 |

Counts by match path, fake run:

| Path | ACCEPTED | REJECTED | UNRESOLVED | CONFLICT |
|---|---|---|---|---|
| EXACT_ID | 36 | 3 | 0 | 4 |
| DETERMINISTIC_BIBLIOGRAPHIC | 288 | 11 | 0 | 0 |
| PROBABILISTIC | 11 | 24 | 3 | 3 |
| LLM_ADJUDICATED | 6 | 0 | 6 | 0 |

- The fake adjudicator made 12 requests: 6 ACCEPT and 6 ABSTAIN. It is a deterministic stand-in, not a model, and its outputs say nothing about real LLM quality.
- Policy version in the run report is er-policy-v2.

2. Queue size and gold eligibility. The queue has 395 items. 38 touch a synthetic record. 357 are eligible, and they match the hadoop report's 357 split exactly.

| Source pair | Queue total | Eligible, same work | Eligible, different work | Not eligible (synthetic) |
|---|---|---|---|---|
| crossref+dblp | 124 | 100 | 5 | 19 |
| crossref+openalex | 133 | 129 | 4 | 0 |
| dblp+openalex | 105 | 100 | 5 | 0 |
| crossref+crossref | 10 | 4 | 2 | 4 |
| dblp+dblp | 17 | 0 | 2 | 15 |
| openalex+openalex | 6 | 4 | 2 | 0 |
| Total | 395 | 337 | 20 | 38 |

- Eligible: 357. Same work 337 (329 cross-source, 8 same-source). Different work 20.
- All items have selection = ALL_CANDIDATES, entityKind RESEARCHER, and there are no WORK items.
- Determinism: confirmed (cmp identical, see COMMANDS RUN).
- EvaluationCli accepts the new queue and its manifest and flags. The report says mode NOT_GOLD, labels read 0, eligibleHumanGold 0, queue items 395, itemsWithSyntheticRecord 38, unlabeled 395. The reason reads "REFUSED: 0 eligible human-labeled pairs ...". It exited 0 with --require-gold false.

3. Labeling plan (item 4). The queue tool is unchanged, and no tool change is needed for this plan.
- Structurally non-obvious eligible items: 28 (different work 20, plus same-source same-work 8). This is under 30, so no per-slice figure on them alone can reach GOLD sufficiency.
- Remaining eligible items: 329 same-work cross-source pairs (100 crossref+dblp, 129 crossref+openalex, 100 dblp+openalex).
- The plan uses only the synthetic flag, source, work ID and itemId. itemId is a hash of the candidate, so it does not depend on matcher decisions or scores.
- Recommended: label all 28 non-obvious items plus the first 202 same-work cross-source items in ascending itemId order. That is 230 items.
  - The first 202 break down as 65 crossref+dblp, 80 crossref+openalex, 57 dblp+openalex.
  - 200 is the minimum. The first 172 hash-ordered items (53 / 69 / 50) plus the 28 give exactly 200 with zero margin.
  - The extra 30 are headroom for AMBIGUOUS items, which are excluded until the architect decides them.
  - The 172 are a prefix of the 202, so the human can extend without redrawing. The jq in the instructions was checked to yield exactly 230 lines, and it matches an independent construction.
- Alternative: label all 357 eligible items. This removes the sampling choice but adds only about 127 more near-certain matches.
- Stratified quotas by source pair are not needed. Hash order already gives roughly proportional counts, and the pair mix above shows it.
- Precision caveat: nearly every label will be MATCH, and false positives can only come from true non-matches. Precision therefore has very wide uncertainty and its slices will likely be INSUFFICIENT_FOR_GOLD. Most of the possible NON_MATCH labels are in the 28 non-obvious items, so label those first. Recall of the matcher on true matches is better supported than precision.
- Pairs are clustered by work. The 329 pairs come from only 54 distinct works, so pairs are not independent. One chapter (doi:10.1007/978-0-387-09766-4_29, 22 authors) accounts for 46 of the 357 eligible items. In the 230 plan its largest work has 29 items. I note this in the instructions as a count caveat.
- Optional tool change, not implemented, awaiting human approval: add a `stratum` field and a `--sample` mode to ReviewQueueCli that writes the 230-item subset. This would change the queue run ID and every itemHash, so it must be decided before labeling starts. The jq approach avoids that and I recommend it.

GOLD-SET METRICS: None. There are 0 labels, so mode is NOT_GOLD and no metric is a gold result. The outcome counts in item 1 are not accuracy figures.

THRESHOLDS AND POLICY VERSION: unchanged. er-policy-v2, er-features-v1, er-normalization-v1, er-exact-ids-v1, prompt er-adjudication-prompt-v1. Accept 0.9, reject 0.15, LLM band 0.35 to 0.85, config hash sha256:fe023e60ea041c98fedf0f6cb6089dc7bb7a0d30ee74e708471ee22cdb1318d1. Nothing was tuned.

HUMAN LABELS NEEDED: Please label the 230 items above at the least, in this order of priority: the 28 non-obvious items first, then the same-work items in itemId order. I created no labels. The human also decides AMBIGUOUS items. The architect should still confirm the top-level GOLD rule noted in the instructions.

ASSUMPTIONS:
- The code-version for the queue is HEAD (see COMMANDS RUN).
- "Eligible" means neither side has syntheticSourceRecord true.
- "Same source" is judged by `a.ref.source == b.ref.source` and "same work" by `a.ref.workId == b.ref.workId`.

RISKS:
- Findings only, nothing was changed. The matcher decisions are visible for the first time on a large real sample, and I did not act on them.
  - 5 CONFLICT outcomes (4 on EXACT_ID, 1 on PROBABILISTIC) and 11 DETERMINISTIC_BIBLIOGRAPHIC REJECTED. Of those 11, the policy rejected pairs on a path normally meant to accept same-work name-unique pairs. They could be correct (name-collision pairs) or a policy gap. Do not investigate them against labeled data. Look only after labeling is finished.
  - The 8 same-source same-work pairs and 20 different-work pairs are the only plausible true non-matches. Only the human can label them.
- The labeled sample is dominated by easy same-work pairs. Any figure from it overstates real-world accuracy, so quote only slices marked GOLD.
- Over-merge risk is concentrated in PROBABILISTIC and EXACT_ID CONFLICT items, which are few. The gold set cannot size this risk well.
- The queue run ID and every itemHash change if the code version, samples root or parameters change. Labels must be written against the queue as committed.

MANUAL ACTION REQUIRED: The human commits the new queue and manifest together with the updated instructions. The human then labels per the plan, into gold/labels/<initials>-<date>.jsonl.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: gold-set evaluation and match-policy review (after the human labels). Approval or rejection of the optional `--sample` and `stratum` queue-tool change is also pending.
