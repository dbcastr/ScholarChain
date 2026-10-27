# Phase 05 agent report: entity-resolution-engineer (round 1)

Archived verbatim by the orchestrator.

I ran Phase 05 inside `modules/entity-resolution/**` only. The subsystem is built and `sbt check` passes, but the gold-set gate is not met, and human labels are not the only gap. The real sample data produces only 86 candidate pairs (48 that count toward gold), so 200 eligible pairs cannot come from the current samples. The harness refuses gold metrics, and every metric below is NOT GOLD.

STATUS: COMPLETE for this agent's scope (implementation, tests, review queue, labeling format, evaluation harness). The gold-set gate stays open: see MANUAL ACTION REQUIRED and BLOCKED-ON.
OWNER: entity-resolution-engineer
WORK ORDER: Phase 05, entity resolution (`/home/daniel/Projects/ScholarChain/docs/agent-runs/phase-05/prompt.md`)

FILES CREATED (all under `/home/daniel/Projects/ScholarChain/modules/entity-resolution/`):
- `config/er-local.yaml`: the `entityResolution` config section (policy version and thresholds).
- `src/main/scala/scholarchain/er/`:
  - `model/ErRecords.scala`: pair-decision format and the four match paths.
  - `text/Normalize.scala`, `text/Similarity.scala`: normalization and similarity measures.
  - `ids/ExactIds.scala`: exact-ID rules (DOI, arXiv, ORCID, OpenAlex, Semantic Scholar paper and corpus IDs, repository URL, PMID, PMCID, MAG).
  - `input/ExportReader.scala`, `input/MatchContext.scala`: read the Hadoop graph-export manifest; every record is checked against its core contract.
  - `features/Features.scala`: feature functions and source-reliability priors.
  - `policy/MatchPolicy.scala`: the versioned policy.
  - `adjudication/Adjudication.scala`: port, strict validator, deterministic fake, cache, prompt rendering.
  - `resolve/Clustering.scala`, `resolve/Resolver.scala`: clustering with cannot-link rules, and the outputs.
  - `pipeline/ResolveCli.scala`, `review/ReviewQueue.scala`, `evaluation/Evaluation.scala`, `evaluation/EvaluationCli.scala`.
- `src/main/resources/scholarchain/er/prompts/er-adjudication-prompt-v1.txt` and `er-adjudication-response-v1.schema.json`.
- `review-queue/review-queue-samples-v1.jsonl` (86 items) and its `.manifest.json`.
- `gold/labeling-instructions.md`, `gold/gold-label-v1.schema.json`, `gold/labels/.gitkeep`. The labels directory is empty; I wrote no labels.
- Tests under `src/test/scala/scholarchain/er/`:
  - Fixtures: `Fx.scala`, `SyntheticWorld.scala` (synthetic, NOT GOLD).
  - Suites: `LeakageSuite.scala`, `text/NormalizeSuite.scala` (with SimilaritySuite), `ids/ExactIdsSuite.scala`, `features/FeaturesSuite.scala`, `policy/MatchPolicySuite.scala`, `adjudication/AdjudicationSuite.scala`, `resolve/ResolverSuite.scala`, `review/ReviewQueueSuite.scala`, `evaluation/EvaluationSuite.scala`, `pipeline/PipelineCliSuite.scala`.
  - Demo: `evaluation/SyntheticEvaluationDemo.scala`.

FILES MODIFIED: none.

COMMANDS RUN:
- Process cleanup:
  - An idle orphaned sbt server was running in this repo. I stopped it with `sbt --client shutdown`.
  - Another idle server later appeared. It looks like the post-edit formatting hook starts it. I ran the final `sbt check` through that server with `sbt --client check`, so only one sbt JVM ran.
- Fresh Hadoop bounded run at HEAD 46cc1a3:
  - Command: `sbt -batch "hadoop/runMain ...PipelineDriver --config modules/hadoop/config/hadoop-local-bounded.yaml --code-version 46cc1a3a… --attempt 1"`. Exit 0.
  - Run `run-e50fa33f…`, written to `/tmp/claude-1000/-home-daniel-Projects-ScholarChain/5f4cf023-703b-48c6-9dbc-fffcd3e6e716/scratchpad/hadoop-out/`.
- `ResolveCli` three times:
  - `--adjudicator none`: run `run-3fd66c95…`.
  - `--adjudicator fake` with a file cache: run `run-9a53108a…`.
  - The same fake run again: all 8 adjudications came from the cache, and the pair decisions were byte-identical apart from the `cacheHit` flag.
- `ReviewQueueCli` twice: the regenerated queue and its manifest were byte-identical to the committed files (`cmp`).
- `EvaluationCli` on the real sample run, without and with `--require-gold true`. The second exited 3 (refused).
- `entityResolution/test` and `entityResolution/Test/runMain …SyntheticEvaluationDemo 10`.
- Final `sbt --client check`.
- The guard hook blocked two commands as false positives: a read of a tool-output file under `~/.claude/...`, and an `rm -r` under my /tmp scratchpad. The guard cannot expand `$S`. I did not retry either; I wrote to fresh directories instead.
- Note: the run IDs embed the HEAD SHA, but the ER code was uncommitted when these runs were made.

TEST RESULTS (final `sbt check`, exact filtered output):
```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
[info] Passed: Total 185, Failed 0, Errors 0, Passed 185
[info] Passed: Total 185, Failed 0, Errors 0, Passed 185
[info] Passed: Total 82, Failed 0, Errors 0, Passed 82
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] elapsed time: 311 s (0:05:11.0)
```
entityResolution is 82/82 (new). core and core2_12 185 each, hadoop 101, adversarialTests 135, contractTests 3.

VALIDATION RESULTS (each gate item has a feature test):
- **Exact-ID conflicts never silently merge.**
  - Differing ORCIDs give CONFLICT, and the two mentions stay separate `orcid:` researchers.
  - A strong probabilistic link into a different ORCID's cluster is blocked and recorded as `TRANSITIVE_ORCID_CONFLICT`.
  - Every REJECTED or CONFLICT pair is a cannot-link: a second transitive accept across a dblp-homonym rejection becomes `TRANSITIVE_CANNOT_LINK`. The real samples show this once (the synthetic Varnquist homonym).
  - Accepted links are applied strongest evidence first (exact ID, then deterministic, then LLM, then score).
- **The LLM can abstain, and only band pairs reach it.** Requests are made only for UNRESOLVED scores inside [llmBandMin, llmBandMax]; pairs decided by a rule never reach it. ABSTAIN and invalid responses stay UNRESOLVED.
- **The LLM cannot create an identifier.** A port that returns an invented `orcid:` is refused with `IDENTIFIER_NOT_IN_CANDIDATES`; no output contains it, and source records are byte-identical after a run. The response has no free-text field. The validator also refuses unknown keys, text around the JSON, wrong enums, out-of-range confidence, and cited fields that are not in the request. A test keeps the JSON Schema file and the validator in agreement.
- **Cache.** Keyed by input hash, prompt version, model version, and policy version. Only valid responses are stored; a cached entry is re-validated, and a tampered one is refused.
- **Traceability.** Every committed queue item verifies its `itemHash`, and both of its source record IDs appear in `datasets/samples/**/*.ids.tsv`. Pair decisions record the candidate ID and both source record IDs in provenance.
- **Gold labels are human-only.** The 199/200 boundary is tested with in-memory labels shaped as human labels (gate mechanics only, never written to a file). Synthetic labels never count: 280 synthetic labels still give NOT_GOLD. Human-labeled items that touch a synthetic sample record are not eligible either.
- **Leakage controls.**
  - A test scans every main source outside `scholarchain.er.evaluation` and finds no reference to evaluation, `GoldLabel`, `gold/labels`, or `labelSource`.
  - No label file is on the main classpath, and `gold/` is outside every source tree.
  - `ResolveCli` refuses any unknown option, including `--labels`.
  - The queue is blind: it shows the labeler no score, outcome, or rule.

GOLD-SET METRICS: **None. The harness refused.** This is its exact output on the real sample run (the run with the fake adjudicator):
```
"mode": "NOT_GOLD",
"modeReason": "REFUSED: 0 eligible human-labeled pairs; gold metrics need at least 200. Any metric below is NOT a gold-set result.",
"labels": {"read": 0, "rejected": 0, "joined": 0, "eligibleHumanGold": 0, "syntheticFixture": 0, "ambiguousForArchitect": 0, ...},
"queue": {"items": 86, "researcherItems": 86, "workItems": 0, "itemsWithSyntheticRecord": 38, "unlabeled": 86},
"metrics": {"RESEARCHER": {"n": 0, ...}, "WORK": {"n": 0, ...}}
evaluation: gold metrics refused (see modeReason)   [exit 3 with --require-gold true]
```

Real sample run, unlabeled (no accuracy can be claimed). All 86 candidates are researcher pairs; there are 0 work candidates.

| Run | ACCEPTED | REJECTED | UNRESOLVED | CONFLICT | Unresolved rate |
|---|---|---|---|---|---|
| No adjudicator | 69 | 7 | 9 | 1 | 0.1047 (8 pairs in the band) |
| Fake adjudicator | 73 | 7 | 5 | 1 | 0.0581 |

- By path (no adjudicator): EXACT_ID 13 accepted / 3 rejected; DETERMINISTIC_BIBLIOGRAPHIC 47 / 1; PROBABILISTIC 9 accepted, 3 rejected, 9 unresolved, 1 conflict.
- Fake adjudicator: 8 band requests, 4 ACCEPT and 4 ABSTAIN.
- Clusters (no adjudicator): 85 mentions form 42 researchers, 16 of them ORCID-anchored, largest cluster 6.

Synthetic fixture, NOT GOLD (140 generated pairs, fake adjudicator):

| Slice | Precision | Recall | F1 | Coverage |
|---|---|---|---|---|
| Overall | 0.714 | 0.625 | 0.667 | 0.736 |
| EXACT_ID | 1 | 1 | 1 | |
| DETERMINISTIC_BIBLIOGRAPHIC | 1 | 1 | 1 | |
| PROBABILISTIC | 0.6 | 0.6 | 0.6 | |
| LLM_ADJUDICATED | null | 0 | null | all 20 abstained |

- Unresolved rate 0.193, conflict rate 0.071.
- Confusion matrix: MATCH → 50 accepted, 13 rejected, 17 unresolved, 0 conflict. NON_MATCH → 20 accepted, 20 rejected, 10 unresolved, 10 conflict.
- Errors: 20 false positives (same name plus one shared coauthor; same name plus same institution) and 13 false negatives (family-name change; initials-only name with no evidence).
- Threshold sweep, report only: raising acceptThreshold from 0.70 to 0.97 moves precision 0.667 → 1.0 and recall 0.75 → 0.5. A test checks that a higher accept threshold never accepts more pairs. The demo ran just before a cosmetic edit that only changes how the sweep thresholds print.

THRESHOLDS AND POLICY VERSION:
- Policy `er-policy-v1`. Thresholds come from `config/er-local.yaml` via core `EntityResolutionConfig`: acceptThreshold 0.90, rejectThreshold 0.15, llmBandMin 0.35, llmBandMax 0.85.
- These are provisional priors. No gold set justifies them, and the config file says so. Weights are frozen per policy version, so changing one means a new version and a new evaluation.
- Other versions: features `er-features-v1`, normalization `er-normalization-v1`, exact IDs `er-exact-ids-v1`, source reliability `source-reliability-v1`, prompt `er-adjudication-prompt-v1`, response schema `er-adjudication-response-v1`.
- Model `fake-deterministic-adjudicator-v1`. No real model is wired.
- Researcher rules, in order: SAME_RECORD → reject; ORCID_DISAGREE → conflict; ORCID_EQUAL_DBLP_HOMONYM_DISAGREE → conflict; ORCID_EQUAL → accept; DBLP_HOMONYM_DISTINCT → reject; COUNTERPART_ELSEWHERE → reject; SAME_WORK_UNIQUE_NAME → accept; otherwise the weighted score.
- Work rules: exact IDs that both agree and disagree → conflict; disagreement alone → reject, or conflict if title, year, and authors are identical; agreement → accept; identical title, year, and authors → accept; otherwise the score.
- Feature groups: name similarity and initials, author order and same-work counterparts, coauthor overlap (compatible names), affiliation, ORCID/OpenAlex/dblp-homonym IDs and ORCID-profile claims, title, year, venue, citation neighbourhood, source reliability.

HUMAN LABELS NEEDED:
- All 86 queue items. 48 of them have no synthetic record; those are the ones that count toward gold.
- At least 152 more eligible pairs beyond that, which need a larger sample run (below).
- Any AMBIGUOUS labels go to the architect.

ASSUMPTIONS:
- RESEARCHER pair decisions use target = the researcher ID of side b's final cluster. Per-mention assignments are separate MatchDecision records (`assignments/`).
- The arXiv, Semantic Scholar, and repository-URL normalizers live in this module and read `WorkRecord.externalIds` aliases, because no core field carries those IDs.
- The prompt template and schema are under `modules/entity-resolution/**`, as the work order says; the human confirms this against `prompts/**`.
- No core or Hadoop contract change was needed.

RISKS:
- **Over-merge** (from the synthetic run): an exact name with one shared coauthor, or the same institution, is accepted by score. Mentions sharing an ORCID are merged without a name check.
- **Under-merge:** family-name changes are rejected.
- **Scale:** the resolver runs in a single JVM, in memory. That is fine for bounded runs, but not for full-DBLP scale.
- **Leakage separation:** it rests on a source-scan test, not a separate classpath. A separate sbt project would be a build-engineer change.
- **Validator gap:** duplicate keys in a model's JSON response are not detected.
- **Unexercised paths:** work resolution and the LLM path are tested only on fixtures, and the LLM path only with the fake.

MANUAL ACTION REQUIRED:
1. Label the queue at `/home/daniel/Projects/ScholarChain/modules/entity-resolution/review-queue/review-queue-samples-v1.jsonl`, following `/home/daniel/Projects/ScholarChain/modules/entity-resolution/gold/labeling-instructions.md`. Write `er-gold-label-v1` JSONL to `gold/labels/`, copying `itemId` and `itemHash` exactly, with `labelSource` HUMAN, initials as labeler (no email), and an ISO date.
2. Get at least 200 eligible pairs. This needs a larger bounded sample: dataset-engineer enlarges the samples, hadoop-engineer runs the pipeline, then `ReviewQueueCli` regenerates the queue. No ER code change is needed.
3. Confirm the prompt placement.

BLOCKED-ON OWNER: none for this agent's scope. The gold-set gate depends on dataset-engineer and hadoop-engineer (enough non-synthetic candidates) and on the human architect (labels). A real Bedrock adapter would go to build-engineer (AWS SDK dependency), plus domain-engineer for a model-ID config key and an LLM call cap.
BLOCKED-ON EVIDENCE: the sample run yields 86 researcher candidates, 38 of which touch synthetic records, so 48 are eligible.
NEXT GATE: code-reviewer (including the evaluation-label leakage check), then the human-labeled gold-set evaluation and match-policy review.
