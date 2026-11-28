# Phase 16 evaluation plan (step 1): feasibility and gap report

Owner: experiment-engineer. Work order: `docs/agent-runs/phase-16/work-order-01-experiment.md` (2026-11-27).
Status: **repair 01 approved by review-report-02; repair 02 (review-report-02 minor findings 1 and 2, section 15)
folded in before the matching scripts were written; repair 03 (review-report-03 findings 1-9, section 15) applied to
the tools before any run; repair 04 (review-report-04 findings A-D, section 15) applied to the tools before any run.
Nothing here has run.** The manifests now exist (work order 02),
uncommitted and unapproved. Each one needs to be committed, code-reviewed and given a human approval record before
it runs.

This step made no cloud call, wrote no raw result and changed no production file. The numbers quoted from
committed derived results are measured facts from Phase 15. Numbers labelled **probe** come from read-only
feasibility probes run in the scratchpad during this step. They are not evaluation results: no script is committed
for them, nobody has reviewed them, and the Phase 16 runs will recompute them.

Repository state read: HEAD `1fe6f30` (human-gate: phase 15). The AWS environment has 0 managed resources (cleanup
2649f91, WO131).

## 0. Summary

**In one paragraph.** Phase 16 evaluates the data Phase 15 already collected. Everything the recommended scope needs
is already in the repository or on this workstation: the frozen raw results, the p15-10k-07 export, the local copy of
the 10K input subset, the ER gold labels, the owner tests and the phase evidence. So the recommended scope is
**offline only, cost USD 0, no AWS account touched**. A redeploy is optional and **not recommended** (section 12.2):
it costs about USD 30-45 if nothing fails, more if the pipeline needs retries as it did in Phase 15. It also needs
engineering work, and for the three-way retrieval comparison it would reverse ratified decision-16.

**What offline gives, per group.**
1. ER: precision, recall, F1, confusion matrix, coverage, unresolved rate and per-path metrics on the 225 decided
   human gold labels, plus coverage and unresolved rate at 10K. No LLM path exists.
2. Graph: integrity, duplicates, orphans, edge support, recomputed metrics on the real 10K graph, the owner's
   known-small-graph tests, and a provenance audit back to the raw input files.
3. Retrieval: fused only. Set recall and precision, semantic Precision@K, MRR and nDCG from e0 r1. No aggregate
   Recall@K, and no graph-only or vector-only mode.
4. Answers: claim support, an independent claim audit, identifier and number accuracy, abstention quality. Edge and
   path validity on real data have n = 0, because every such question abstained.
5. Performance: throughput, percentiles, errors, scaling delay, recovery and cost from one run of each experiment.
   There is no run-to-run variability.
6. Factory: counts parsed from `docs/agent-runs/**` and git, each with a stated reliability.
7. Reproducibility: clean-clone build, regeneration of every derived table, deployment-record checks, and a local
   bounded-pipeline replay run by deploy-engineer.

**Proposed defaults.** The orchestrator has proposed these to the human; they are **not yet confirmed**:
- offline only (D9);
- the experiment-engineer offline collector (D1);
- the 5 AMBIGUOUS ER items, extra ER labelling and the transcript scan recorded as excluded or missing (D2, D5);
- a decision-18 correction note written by the orchestrator, with derive reporting the Spark totals (D4).

With these defaults, the human's remaining inputs are: D3 (archive the off-repo inputs), D6 (rate 33 answers, or
record the rating as missing), D8 (classify 5 commits) and the approval record for each run.

Status values: **OFFLINE** (feasible from committed inputs or a local run, cost USD 0), **REDEPLOY** (needs a new AWS
deployment), **HUMAN** (needs human labelling or rating), **NOT-FEASIBLE** (with the reason).

| Group | Metric | Status | Source |
|---|---|---|---|
| 1 ER | precision, recall, F1, confusion matrix | OFFLINE | gold sample pipeline + EvaluationCli (unchanged) + 230 human labels |
| 1 ER | coverage, unresolved rate | OFFLINE | gold run (harness), and the 10K run's counters in A raw (`spark-run-report.json`) |
| 1 ER | metrics by matching path | OFFLINE (EXACT_ID, DETERMINISTIC_BIBLIOGRAPHIC, PROBABILISTIC); NOT-FEASIBLE (LLM: no LLM adjudicator exists) | harness `byPath` |
| 1 ER | 5 AMBIGUOUS items, optional more labels | HUMAN (proposed default: recorded as excluded) | architect decision |
| 1 ER | per-path counts on the 10K run | NOT-FEASIBLE offline (the ER run report lived in S3 and was destroyed) | REDEPLOY only |
| 2 Graph | referential integrity, duplicate rate, orphan rate, coauthor-edge support rate | OFFLINE | p15-10k-07 load export (committed extract + the human's sha256-pinned scratch copy) |
| 2 Graph | degree, component, path, community, bridge, k-core on known small graphs | OFFLINE | `modules/spark` tests (re-run and cite) |
| 2 Graph | the same measures recomputed on the real 10K graph | OFFLINE | independent Python recomputation from the export |
| 2 Graph | sampled provenance audit | OFFLINE (internal chain, and record-level against the local 10K input subset, pinned by checksum) | export provenance fields, run manifest, dataset manifest, `subset-v2` workdir (section 3.2) |
| 3 Retrieval | Recall@K | **Not measured in aggregate.** Graph set recall (0.4577, n 26) is reported instead; graph @K values are per question only; semantic Recall@K is NOT-FEASIBLE (next rows) | e0 raw + labels |
| 3 Retrieval | Precision@K, MRR, nDCG (fused) | OFFLINE (semantic list, n 9; graph set precision n 14; measured in e0 r1) | e0 raw + labels |
| 3 Retrieval | semantic Recall@K | NOT-FEASIBLE (no vector catalog; decision-20) | |
| 3 Retrieval | graph-only and vector-only end to end | REDEPLOY + G9 engineering (decision-16) | |
| 3 Retrieval | OpenSearch comparison (optional) | NOT-FEASIBLE in scope (never deployed; recommend skip) | |
| 4 Answers | claim support rate | OFFLINE | e0 raw claims |
| 4 Answers | coauthor-edge and graph-path validity | OFFLINE but n = 0 on real data in e0 r1 (every such question abstained; v13 `pathCorrect` is driven by abstention, not by a validated path, section 5.1); fixture-level OFFLINE via the rag benchmark; real-data REDEPLOY | |
| 4 Answers | supporting-publication validity | OFFLINE, n = 3 items (probe) | e0 evidence vs export AUTHORED edges |
| 4 Answers | identifier and numerical accuracy | OFFLINE | e0 raw + labels + export |
| 4 Answers | contradiction rate | OFFLINE (verifier statuses + an independent rule-based claim audit) | |
| 4 Answers | abstention quality | OFFLINE | e0 raw + labels + explain issues |
| 4 Answers | usefulness and clarity | HUMAN | rating sheet (section 5.4) |
| 5 Perf | throughput, p50, p95, p99, errors | OFFLINE (D-load, D-scaling, e0) | |
| 5 Perf | scaling delay | OFFLINE (D-scaling ECS; A EMR), 60 s and 300 s resolution | |
| 5 Perf | recovery time | OFFLINE (F) | |
| 5 Perf | estimated cost | OFFLINE (EMR, Bedrock); Fargate estimate needs a price constant | |
| 5 Perf | run-to-run variability | REDEPLOY (one run each) | |
| 6 Factory | report counts by agent and STATUS, BLOCKED-ON events, review verdicts, repairs per phase | OFFLINE (deterministic parser over `docs/agent-runs/**` and git) | |
| 6 Factory | first-pass acceptance, finding severities | OFFLINE, medium reliability (format varies by phase) | |
| 6 Factory | ownership violations caught, hooks that prevented unsafe actions | OFFLINE candidate lines for human reading (no bound); HUMAN consent for a count-only transcript parser | |
| 6 Factory | manual interventions, substantial human rewrites | OFFLINE (disclosures) + HUMAN classification of out-of-cadence commits | |
| 7 Repro | clean-checkout build | OFFLINE | independent `git clone --no-hardlinks` in the scratchpad, checked out at the commit, + `sbt check` (section 8) |
| 7 Repro | replay of bounded pipeline | OFFLINE, operator **deploy-engineer** (D4 binding of `scripts/run-bounded-pipeline.sh`) | |
| 7 Repro | deployment from approved plan | OFFLINE (27 committed deployment records); a live re-deploy is REDEPLOY | |
| 7 Repro | regenerate tables and plots | OFFLINE (every generator version recoverable from git by sha256) | |

## 1. How the offline runs are done (proposal)

The runner `scripts/run-experiment.sh` (infra-engineer) accepts seven cloud kinds and no offline kind. Offline
measurements still follow the experiment laws, so this plan proposes:

1. **Offline manifest** `experiments/<id>/manifest.json`, schema `scholarchain-offline-experiment-manifest-v1`
   (experiment-engineer): `experimentId`, `kind` (one of the fixed offline kinds below), `environment: "local"`,
   `region: null` (with the reason "offline"), `costBoundUsd: 0`, `maxDurationMinutes`, `inputs` (repository path,
   or an off-repo path under the scratch export or the dataset cache, with its sha256, and the commit for repository
   paths), and bounded `parameters`. As in the cloud runner, the manifest carries **no command**. Each kind maps to
   fixed code in the collector.
2. **Collector** `experiments/tools/offline_run.py` (standard library). It refuses to run if:
   - the source tree is not clean (as `sc_require_clean_tree` in the runner);
   - the manifest is not committed at HEAD;
   - the run directory already exists, or another run record already uses the run ID;
   - any input's sha256 differs from the manifest;
   - **any approval check fails.** These mirror the runner (`scripts/run-experiment.sh:294-316`,
     `scripts/lib/common.sh:180-199`, `scripts/lib/provenance.sh:80-95`), reimplemented in Python because
     `scripts/**` is infra-engineer's:
     - the approval record `docs/agent-runs/phase-16/experiment-approval-<run_id>.md` is tracked, committed,
       unmodified and under `docs/agent-runs/`;
     - it has every required key: `experiment_id`, `manifest_path`, `manifest_sha256`, `git_sha`, `environment`,
       `region`, `run_id`, `expires_utc`, `cost_bound_usd`, `approved_by` and `experiment_run_approved`. The runner's
       `account_id` and `outputs_sha256` are dropped, because an offline run has no account and no Terraform
       outputs; the record states `environment: local` and `region: none`;
     - `experiment_run_approved` is `true`; `experiment_id`, `manifest_path`, `environment`, `region` and
       `cost_bound_usd` (0) equal the manifest; `manifest_sha256` equals the manifest file's sha256;
     - `run_id` matches `^[a-z0-9][a-z0-9-]{5,39}$` and equals the run being started;
     - `git_sha` is 40 hex characters, is an ancestor of HEAD, and `git diff --name-only <git_sha> HEAD` lists
       only the approval record (any other change is drift and needs a new approval);
     - `expires_utc` is in the future and at most 72 h after the commit that last changed the record.

   It records commit SHA, start and end UTC, host tool versions (python, java, sbt, git), the input sha256s, the
   approval record's path and sha256, and the run ID, then runs the kind's fixed steps. It writes
   `experiments/<id>/raw/<run_id>/` plus a `run-record.json` with the sha256 of every raw file, in the field layout
   `derive.py` already verifies. A re-run gets a new run ID, and a failed run is kept.
3. **Approval:** the human writes and commits the approval record above before each run. The collector refuses to
   run without it. The collector is an experiment script, so code-reviewer reviews it before its first use, and its
   self-test covers each refusal with a synthetic record.
4. **Derived output** goes to `experiments/p16-evaluation/derived/<table-set>/`, produced only by committed scripts
   from raw data, so the Phase 15 derived directories stay as evidence of the generator that wrote them.
5. **Facts and interpretation:** every derived `summary.md` holds measured values only (as `derive.py` does now).
   Interpretation goes to documentation-engineer after the raw outputs are frozen.

Decision for the human (D1 in section 11): accept this experiment-engineer-owned collector as the "approved
experiment script" for offline kinds, or route offline kinds to infra-engineer as a runner change.

**Interval rules used throughout (repair 01, finding 3).** Pre-registered here, applied by every Phase 16 derive
script:
- **Proportions** (per-question pass or fail, ER precision and recall, audit pass rates, rating agreement): the
  Wilson score 95 % interval, with the exact Clopper-Pearson 95 % interval next to it. No percentile bootstrap,
  because it gives a zero-width interval when every item agrees. Example: 5 of 5 correct is [1, 1] by bootstrap,
  Clopper-Pearson [0.478, 1] and Wilson [0.566, 1]. When k = n, the Clopper-Pearson lower bound is 0.025^(1/n) and
  the Wilson lower bound is n / (n + 1.96²).
- **Means of continuous per-item values** (set recall, nDCG, claim support per answer, ratings): the seeded
  percentile bootstrap over items, used only when n >= 10 and the values are not all equal. Otherwise the cell gives
  the value and n with no interval.
- **Every cell with n < 10 is marked descriptive.** Proportions there still get the exact Clopper-Pearson interval,
  which is valid at any n but wide.
- **Clustered items** (ER pairs from one work, claims within one answer): Wilson and Clopper-Pearson assume
  independent items, so they are labelled as such. Where a clustered or stratified bootstrap is not degenerate, it
  is reported next to them.
- The committed Phase 15 v13 intervals (for example planExact "1 to 1" at n 31, numericAccuracy "1 to 1" at n 5,
  pathCorrect "0 to 1" at n 3) stay as committed. The Phase 16 tables replace them with the rules above and footnote
  why they differ.

**Independence rule used throughout (spec gate: evaluation data is not generated by the same prompt that produces
the answer under evaluation without independent review).** Every label in this plan has one of three sources:
- human (ER gold, answer ratings, AMBIGUOUS decisions);
- deterministic rules written by experiment-engineer from frozen exports, never from the system's answers or
  prompts, and reviewed by code-reviewer;
- on-paper expected values in owner tests (spark-engineer, rag-engineer), cited, not re-labelled.

No label comes from Bedrock, from the RAG prompts, or from the orchestrator. No LLM rates answers.

## 2. Group 1: entity resolution

### 2.1 What the gold set contains (verified in this step)

| Item | Value | Source |
|---|---|---|
| Review queue | `modules/entity-resolution/review-queue/review-queue-er-gold-v1.jsonl`, 395 items, all RESEARCHER, sha256 `7925eb13...7dac` | queue file; manifest run `run-442b62c7...`, codeVersion `1c35480`, snapshots dblp 2026-10-03, crossref 2026-10-21, openalex 2026-10-14 |
| Synthetic items (excluded) | 38; eligible 357 | queue flags |
| Human labels | `modules/entity-resolution/gold/labels/DC-2026-10-26.jsonl`, 230 labels, sha256 `06c901f1...d169`, all `labelSource` HUMAN, one labeler (DC), 2026-10-26, 0 duplicates, 230 of 230 `itemHash` match the queue | probe |
| Label distribution | MATCH 199, NON_MATCH 26, AMBIGUOUS 5 (eligible decided: 225) | probe |
| By structure | 28 non-obvious items (different work or same source): NON_MATCH 22, MATCH 4, AMBIGUOUS 2. 202 same-work cross-source items: MATCH 195, NON_MATCH 4, AMBIGUOUS 3 | probe |
| Unlabelled eligible items | 127 | 357 - 230 |
| AMBIGUOUS awaiting the architect | cand-0d874862, cand-3d4e6ec5, cand-42d2e367, cand-9fb2ef3e, cand-dff0e016 | Phase 15 agent-report-22 |
| Gold sample corpus | `datasets/samples/er-gold-v1/{dblp,crossref,openalex}` (with provenance sidecars) and `datasets/samples/**` | dataset-engineer |
| Format and rules | `modules/entity-resolution/gold/gold-label-v1.schema.json`, `labeling-instructions.md` (200-pair rule, blind items, 30-pair slice sufficiency) | entity-resolution-engineer |

**Labels are human, blind and independent of the matcher.** The queue items carry no score, outcome or rule. Every
item was a candidate (`ALL_CANDIDATES`), so the matcher selected none of them. **Blocking did choose them**, though:
the queue holds every pair that blocking produced, and nothing else (threat, section 2.5).

**The labelled set is a stratified, non-proportional sample** (labeling-instructions.md:99-105): all 28
structurally non-obvious items, plus the first 202 of 329 same-work cross-source items in `itemId` order. `itemId` is
a hash (labeling-instructions.md:97-98), so the 202 are treated as a pseudo-random sample of their stratum. They are
not a simple random sample of the 357 eligible items. **Reviewer of the labels:** the
human architect, who is also the labeler. There is no second annotator, so there is no inter-annotator agreement (a
threat, section 2.5).

### 2.2 Can the harness run unchanged? Yes

The harness is `scholarchain.er.evaluation.EvaluationCli` (entity-resolution-engineer). It has run unchanged on this
gold set before: Phase 05 (its evaluation reports are under `docs/agent-runs/phase-05/evaluation/`), Phase 11
(agent-report-06) and Phase 15 work order 22 (agent-report-22). In Phases 11 and 15 the outputs and reports were in
the scratchpad only, never committed as experiment raw results. The chain:
1. Hadoop `PipelineDriver --config modules/hadoop/config/hadoop-local-er-gold.yaml` on `datasets/samples` (local
   MapReduce);
2. `ResolveCli` with `modules/entity-resolution/config/er-local.yaml` and `--adjudicator none` (the production
   setting: `infra/emr/steps/scholarchain-stage.sh` line 390), with a fixed `--decided-at`;
3. `EvaluationCli --queue review-queue-er-gold-v1.jsonl --labels modules/entity-resolution/gold/labels --samples
   datasets/samples --require-gold true`.

It reports precision, recall, F1, coverage, unresolved rate, conflict rate, the confusion matrix, per-path metrics
with sufficiency (`GOLD` or `INSUFFICIENT_FOR_GOLD`), false-positive and false-negative examples, and a
threshold-sensitivity sweep, which is report-only.

Phase 15 values on this set, for orientation (agent-report-22, not a Phase 16 measurement), adjudicator none:
- precision 1.0, recall 0.9497, F1 0.9742, unresolved rate 0.0089, conflict rate 0.0133, coverage 0.9778;
- confusion: MATCH to ACCEPTED 189 / REJECTED 5 / UNRESOLVED 2 / CONFLICT 3; NON_MATCH to REJECTED 26;
- by path: DETERMINISTIC_BIBLIOGRAPHIC n 180 (GOLD), EXACT_ID n 17 and PROBABILISTIC n 28 (INSUFFICIENT_FOR_GOLD),
  LLM n 0.

**LLM path: NOT-FEASIBLE.** `ResolveCli` accepts only `none` or `fake` (ResolveCli.scala line 245). `fake` is a
deterministic stand-in, not a model, and no Bedrock adjudicator exists in `modules/entity-resolution`. The report
states n = 0 and why. It does not report `fake` as an LLM result.

**10K coverage and unresolved rate (OFFLINE, no gold).** The A raw file `spark-run-report.json` (sha256
`770c0cf1...a6ae`, run-record `a-p15-10k-07-r1`) records:
- `resolvedMentionToResearcherLinks` 137,980 and `unresolvedAuthorMentions` 1,961 (equal to the run report's
  NameIndexLoad `policyExclusions` CONFLICT 1,961);
- `canonicalResearchers` 42,633;
- `researchersWithoutMetricsInAnyWindow` 14,286.

Mention coverage and the unresolved share at 10K scale follow directly. **Per-path counts at 10K: NOT-FEASIBLE
offline.** The ER run report (`byPathAndOutcome`) was in S3 and is destroyed.

### 2.3 Proposed manifest, scripts and outputs

- **`p16-er-gold`**, kind `offline-er-gold`, cost USD 0, run `p16-er-gold-r1`. Inputs:
  - the queue, labels, configs and `datasets/samples/**` (paths and sha256 at the commit);
  - parameters: `adjudicator none` (fixed), the `decidedAt` instant.

  The collector runs the three steps above through sbt with bounded heap (`-Xmx2g` was enough in agent-report-22).
  Raw output:
  - Hadoop and ER run manifests;
  - the ER pair decisions;
  - the evaluation report JSON;
  - the step transcripts, with exit codes.
- **`experiments/tools/er_gold_derive.py`** + `test_er_gold_derive.py` (synthetic fixtures). It joins the human
  labels with the pair decisions **independently of the harness** and recomputes the confusion matrix. It fails if
  the result differs from the harness report. It then adds:
  - **per-stratum tables** (non-obvious 28; same-work 202 of 329) with confusion matrix, precision and recall, each
    with Wilson and Clopper-Pearson intervals (section 1 rules);
  - a **combined estimate** that weights the same-work stratum by 329/202 (the non-obvious stratum has weight 1),
    with a stratified, work-clustered bootstrap, because pairs from one work are not independent (one 22-author
    chapter yields 46 items). The harness's unweighted figures are reported next to it and labelled unweighted.
    **Cluster rule and census stratum, pre-registered (repair 02, review-report-02 finding 2):**
    - **Cluster unit (same-work stratum):** the pair's `workId`. Every item of this stratum has
      `a.ref.workId == b.ref.workId` by definition, so each item belongs to exactly one cluster. The bootstrap draws,
      with replacement, as many clusters as the stratum has labelled works, and keeps every decided item of each drawn
      work. AMBIGUOUS items are excluded before clustering.
    - **Census stratum (non-obvious, 28 items, all labelled):** **held fixed** at its observed items in every
      resample. It is a census, so under design-based inference it contributes no sampling variance, and its
      different-work pairs need no cluster rule. A work that also has items in the same-work stratum is therefore
      never resampled twice.
    - Weights: 1 for the census stratum and 329/202 for every labelled same-work item, in every resample (a ratio
      estimator, so a resample's item count may vary). 2,000 resamples, seed 20261127, percentile 2.5 and 97.5.
    - Because the census is held fixed, the interval reflects only the same-work sampling. It is labelled
      "sampling of the same-work stratum only; the census stratum is fixed".
  - for any proportion where every item agrees (precision is 189 of 189 accepted in Phase 15), the bootstrap is
    degenerate. Only Wilson and Clopper-Pearson are reported there (189 of 189: Clopper-Pearson [0.981, 1]),
    labelled "assumes independent pairs";
  - per-path tables with the harness's sufficiency label (n < 10 cells descriptive);
  - the 10K coverage and unresolved rate from A raw.

  Outputs: `er_confusion.csv`, `er_by_stratum.csv`, `er_by_path.csv`, `er_intervals.csv`, `er_10k_coverage.csv`,
  `summary.md`.
- Optional sensitivity (pre-declared, report-only): the same run with `--adjudicator fake`, labelled "deterministic
  stand-in", never as LLM.

### 2.4 Variability

The pipeline is deterministic. A second run must give byte-identical decisions, and the collector checks this with
two runs. Sampling uncertainty comes from the per-stratum Wilson and Clopper-Pearson intervals and the stratified,
work-clustered bootstrap over the 225 decided pairs (cluster rule and fixed census stratum in 2.3).

### 2.5 Threats and missing data

- The gold corpus is the small sample corpus (crossref 2026-10-21, openalex 2026-10-14), not the 10K input
  (2026-11-23). The policy (er-policy-v2, thresholds 0.90 and 0.15) is the same as in the 10K run, but the
  population differs.
- 199 of 225 decided labels are MATCH, and 195 are same-work pairs that are nearly guaranteed. Few false-positive
  opportunities exist (26 NON_MATCH). Precision is weakly identified, and EXACT_ID and PROBABILISTIC are below 30
  pairs.
- **Non-proportional sample.** The non-obvious stratum is fully labelled and the same-work stratum is 202 of 329
  labelled, so unweighted figures over-represent hard pairs. Per-stratum and weighted figures are reported (2.3).
- **Recall is conditional on blocking.** The queue contains only pairs that blocking produced. A true match that
  blocking never paired is invisible to the gold set. So harness recall (0.9497 in Phase 15) is recall given
  blocking, an **upper bound on end-to-end recall**, not end-to-end recall itself.
- There is one labeler and no second annotator. Optionally (HUMAN), the architect re-labels a seeded random 30 for
  intra-rater agreement.
- 5 AMBIGUOUS items are excluded until the architect decides (HUMAN; proposed default: recorded as excluded). 127
  eligible items are unlabelled (proposed default: recorded as missing). More labels narrow the intervals, but they
  add almost no non-matches (labeling-instructions.md).
- The queue's candidate IDs must still match the current Hadoop code (agent-report-22: 0 NO_DECISION). If they no
  longer match, the harness reports `NO_DECISION` issues. That is a finding for hadoop-engineer and
  entity-resolution-engineer. It is not repaired here.

## 3. Group 2: graph correctness

### 3.1 Inputs (verified in this step)

- **Committed extract** `experiments/e0-fused-retrieval/inputs/extract/` (`e0-extract-v2`, 4,033,174 bytes; manifest
  lists every file's compressed and uncompressed sha256):

  | File | Records | Content |
  |---|---|---|
  | researchers | 42,633 | researcher IDs and display names |
  | researcher-metrics | 58,077 | all three windows, every metric column |
  | coauthor-edges | 242,251 | interned endpoints, window, joint count; IDs verified against the core formula |
  | graph-edges | 99,226 | AUTHORED and AFFILIATED_WITH from researchers, HAS_TOPIC |
  | graph-nodes | 1,816 | Topic and Institution only |

- **Full export, outside the repository.** The human's copy is at `$HOME/scholarchain-scratch/e0-fused-retrieval/inputs/`
  (125,574,836 bytes). In this step `sha256sum -c` against the committed `inputs/SHA256SUMS` passed for all 10 part
  files. It holds every graph node and edge with properties and provenance:
  - nodes: Work 10,633, AuthorMention 139,941, Researcher 42,633, Institution 1,397, Venue 468, Topic 419;
  - edges: COAUTHORED_WITH 242,251, RESOLVES_TO 137,980, AUTHORED 49,064, HAS_TOPIC 29,349, AFFILIATED_WITH 22,598,
    PUBLISHED_IN 10,633;
  - type counts are a probe.

  `provenance.json` binds it to graph run `run-ae9b974a...` and the p15-10k-07 run manifest (sha256 `6f7674d2...`).
- **The 10K input subset, outside the repository (verified in repair 01).** The documented subset workdir
  (`datasets/README.md:70-71`, `dataset-manifest.yaml:47`: `${SCHOLARCHAIN_DATASET_CACHE}/subset-v2`, here
  `/home/daniel/scholarchain-cache/subset-v2`) holds `upload/`, which has the exact raw-zone keys that were uploaded
  on 2026-11-23:
  - dblp `upload/dblp/snapshot_date=2026-10-03/subset-v2-10k/dblp-subset-v2-10k.xml` (6,593,261 bytes, sha256
    `8f58a403...8e5f`, equal to the entry in its `meta/SHA256SUMS`). The `meta/SHA256SUMS` sha256 is `5d7e86b7...fad75`,
    equal to `dataset-manifest.yaml:190` `sha256sums_sha256`;
  - crossref and openalex `snapshot_date=2026-11-23/subset-v2-10k/`: `meta/SHA256SUMS` sha256 `0cd9b455...4a3c`
    (manifest line 898) and `c027f85f...71ae` (line 427), both equal;
  - orcid `snapshot_date=2026-10-22/subset-v2-10k/`: `meta/SHA256SUMS` sha256 `ecd2ac28...0dd5` (line 699), equal.

  Only the dblp data file was checksummed in this repair. The collector checks every data file it reads against its
  `SHA256SUMS` before the run.
- **A raw `spark-run-report.json`** records the Spark stage's own integrity accounting:
  - `integrityViolations.total` 17,126: WORK_YEAR_DISAGREEMENT 408, PAIR_UNRESOLVED_MENTION 2,399,
    RESEARCHER_WITHOUT_WINDOW_METRICS 14,286, EDGE_WITHOUT_PUBLICATION 27, OUTPUT_CONTRACT_VIOLATION 6;
  - per-window component, community, coreness and path summaries;
  - `inputRejects` 0.

### 3.2 Metrics

| Metric | Status | Definition (pre-registered here) | Input |
|---|---|---|---|
| Referential integrity | OFFLINE | share of edges whose `fromId` and `toId` exist as nodes of the expected type; share of coauthor-edge endpoints and metric `researcherId`s that are Researcher nodes | full export; endpoints also from the extract |
| Duplicate rate | OFFLINE | duplicate `nodeId`, `edgeId` and canonical pair (A < B, per window); self-pairs; non-canonical order | extract (pairs), full export (IDs) |
| Orphan rate | OFFLINE | Researcher nodes with no RESOLVES_TO and no AUTHORED edge; Works with no AUTHORED edge; AuthorMentions with no RESOLVES_TO (compare with the 1,961 unresolved); researchers without metrics in any window (14,286 of 42,633 from the Spark counters, reconciled) | full export |
| Coauthor-edge support rate | OFFLINE | per window, the share of COAUTHORED_WITH edges whose `jointPublicationCount` equals the number of Works that both endpoints AUTHORED in the window (Work year from the Work node) and whose `representativeWorkIds` are among them; plus at least one supporting work. Teams come from dblp only (`teams.sources: [dblp]`, `modules/hadoop/config/hadoop-local-bounded.yaml:56`), so only dblp Works count. code-reviewer confirms the cloud configuration's value and that export AUTHORED edges match this source before the run | full export (Work years); full window also from the extract |
| Degree, weighted degree | OFFLINE | recompute `distinctCoauthorCount` and `weightedDegree` per researcher and window from the edges; compare with the metric rows | extract |
| Components | OFFLINE | union-find per window; compare partition, `componentSize` and the component count (1,422 in 1936-2026) | extract |
| k-core | OFFLINE | peeling per window; compare `coreness` for every researcher (max 61) | extract |
| Communities | OFFLINE (invariants) | `communitySize` equals the member count; counts per window; cross-community edges (29,497 in 1936-2026). Exact re-run of label propagation is optional, because it depends on the synchronous update and tie-break rule (`community-label-propagation-v1`) | extract |
| Bridges | OFFLINE | recompute `cross-community-degree` from edges and the exported communities; compare `bridgeScore` exactly | extract |
| Paths | OFFLINE | BFS distances on the window graph for the e0 path subjects and a seeded sample of 200 pairs; reconcile with the Spark summary (16 of 16 found, mean 1.9375 hops) | extract |
| Known small graphs | OFFLINE | re-run and cite the owner tests (3.3) | `modules/spark` tests |
| Sampled provenance audit (internal) | OFFLINE | seeded sample of 50 records per dataset. Check: provenance present; `runId` equals the graph run; source snapshots equal the run manifest's `datasetSnapshots`; `producer` and `producerVersion` present; `sourceRecordIds` non-empty and consistent with the node ID (for example a dblp Work's key; the exact rule is repair 03
change 5b in section 15); `contentHash` null rate reported where applicable. For the 130 METRIC_RECORD evidence items served in e0: served values equal the export row (DynamoDB cache against Spark export) | full export, e0 raw |
| Sampled provenance audit (against raw sources) | OFFLINE | seeded sample of 50 Work nodes: the dblp key in `sourceRecordIds` exists in `dblp-subset-v2-10k.xml`, and the title, year and author list match that record. Seeded sample of 50 Works with a DOI: the DOI is in the crossref or openalex 10K files, and every export record whose provenance names crossref or openalex has its `sourceRecordIds` present there. A failure is a finding for hadoop-engineer, not a label change. Pass rates get Clopper-Pearson intervals. This proves the export matches the uploaded files. Whether the uploaded files match dblp.org is covered by the acquisition checks (published release checksums, `dataset-manifest.yaml` `integrity`), and is not re-checked live | the local 10K subset (3.1), pinned by checksum in the manifest; full export |

**Labels:** automatic. The expected values are an independent recomputation in standard-library Python
(experiment-engineer) of the definitions in the Spark run report's `policy` block, never read from the Spark outputs.
code-reviewer reviews the recomputation and its synthetic self-tests before the run. A disagreement is a finding for
spark-engineer, not a label change.

### 3.3 Known small-graph tests that already exist (cite and re-run)

`modules/spark/src/test/scala/scholarchain/spark/`:
- `KnownGraphs.scala`: Path4, Star4, Complete4 and others. Its expected values are derived on paper in the comments,
  "not from a previous run of the code".
- **Reviews:** these files were added in phase 06 (`f6cfcb5`). Phase-06 review-report.md item 2 (line 42) confirms
  the hand-derived exact values: component sizes, coreness maps, BFS distances and path, betweenness,
  cross-community degree. Phase-06 review-report-02.md:75 records that the k-core duplicate-pair test does not
  discriminate (it would pass on the pre-repair code). That caveat is carried into the inventory. Later test changes
  came in phase 11 (`5db0b6e`), under phase-11 review-report.md.
- `algorithms/AlgorithmSuite.scala`:
  - connected components (disjoint triangles; the collaboration fixture of 7 plus a singleton);
  - label propagation (two communities, a bridge-joined pair, oscillation reported as not converged, determinism);
  - k-core h-index (K4 coreness 3, path 1, triangle plus pendant, isolated 0, duplicated pair);
  - bounded BFS (distances, path reconstruction, depth truncation);
  - sampled Brandes exact on Path4, Star4 and a clique;
  - cross-community degree.
- `metrics/MetricsSuite.scala`: publication count, team statistics, components, k-core and community and bridge on
  metric rows, bounded path evidence, window closure, excluded endpoints, distributions.
- `graph/CoauthorGraphSuite.scala`: pair weights and canonical order, window selection, duplicate aggregation,
  self-pair drop, unresolved-mention exclusion, ID uniqueness.
- `analytics/TemporalSuite.scala`.

Plan: kind `offline-test-capture`, run `p16-spark-known-graphs-r1`. The collector runs
`sbt "sparkAnalytics/testOnly scholarchain.spark.algorithms.AlgorithmSuite scholarchain.spark.metrics.MetricsSuite
scholarchain.spark.graph.CoauthorGraphSuite scholarchain.spark.analytics.TemporalSuite"` and copies the JUnit XML
reports and the transcript into raw. `test_inventory.py` maps each test to the spec measure it covers (degree,
component, path, community, bridge, k-core) with pass and fail counts.

### 3.4 Proposed manifest, scripts and outputs

- **`p16-graph-integrity`**, kind `offline-graph-integrity`, cost USD 0, run `p16-graph-integrity-r1`. Inputs:
  - the extract files (sha256 from `extract-manifest.json`);
  - the full export (sha256 from `SHA256SUMS`, scratch path recorded in the run record's `inputRoots`, repair 03);
  - A raw `spark-run-report.json`;
  - e0 raw `evidence.jsonl` (for served-value fidelity);
  - the local 10K subset: the dblp XML, the crossref and openalex works files, each `meta/SHA256SUMS`, and that
    file's sha256 as recorded in `dataset-manifest.yaml` (lines 190, 898, 427). ORCID is not read;
  - parameters: seeds, sample sizes.

  Raw output: one JSONL of per-check results, with failing IDs capped at 1,000 per check and the cap recorded.
- **`experiments/tools/graph_checks.py`** + `test_graph_checks.py` (hand-checkable synthetic graphs with seeded
  defects: dangling edge, duplicate ID, self-pair, wrong joint count, wrong coreness).
  Outputs: `integrity.csv`, `duplicates.csv`, `orphans.csv`, `edge_support.csv`, `metric_recompute.csv` (per
  window and metric: rows compared, equal, differing), `provenance_audit.csv`, `summary.md`.

### 3.5 Variability and threats

- Variability: deterministic. A second run is byte-identical, and there is no sampling except the seeded
  provenance and path samples (seed recorded; Clopper-Pearson interval on each audit pass rate).
- **Threat (input custody):** two inputs exist only on the human's disk. They are the full export (125 MB) and the
  10K input subset in the `subset-v2` workdir (dblp 6.6 MB, crossref 122 MB, openalex 374 MB at 10K; ORCID 1.75 GB,
  not needed here). S3 was destroyed, so the `provenance.json` versionIds no longer resolve. If the export is lost,
  only the extract-based checks stay reproducible. If the subset is lost, the raw-source audit can only be repeated
  by re-acquiring it. Recommendation (HUMAN, D3): archive both durably, and optionally commit a compact integrity
  extract (node ID and type; edge type, from, to; Work year; provenance fields), estimated 10-20 MB compressed
  (UNVERIFIED until built).
- The checks validate internal consistency and the serving chain, not real-world truth (the same limitation as e0).
- RESEARCHER_WITHOUT_WINDOW_METRICS (14,286) is reported as measured. Its explanation belongs to spark-engineer and
  entity-resolution-engineer.
- Exact community recomputation is optional. Bridges are checked given the exported communities, not independently
  of them.

## 4. Group 3: retrieval

### 4.1 What e0 r1 supports (measured, committed)

Run `e0-fused-retrieval-p15-10k-07-r1`:
- SUCCEEDED, commit `495e374`, 2026-11-26T23:39:31Z to 23:55:19Z, us-east-1;
- run-record sha256 `98e4d428...00b5`;
- questions `e0-questions-v1` sha256 `1aa548d9...0cc60`, labels `e0-labels-v1` sha256 `560b11c4...a42a`;
- derived with derive v13 (sha256 `4092c7b3...2fde`, equal to the HEAD `derive.py`);
- means over the 31 non-probe questions with seeded percentile bootstrap 95 % intervals (2,000 resamples, seed
  20261126).

The "v13 CI" column is quoted as committed. The last column shows how Phase 16 reports the cell under the section 1
rules. Interval bounds marked "to compute" are computed by the Phase 16 derive script, not in this plan.

| Metric | Value | v13 CI (committed) | n | Spec mapping | Phase 16 reporting |
|---|---|---|---|---|---|
| graphSetRecall | 0.4577 | 0.2654-0.6423 | 26 | Recall (set; graph list). **Not Recall@K** | bootstrap over questions (continuous) |
| graphSetPrecision | 0.6406 | 0.4103-0.8636 | 14 | Precision (set; graph list) | bootstrap over questions |
| graphSetPrecisionRelative (to the pre-registered ceiling) | 0.9928 | 0.9785-1 | 13 | | bootstrap over questions |
| semanticP@5 / P@10 | 0.1778 / 0.1 | 0.0889-0.2667 / 0.0444-0.1667 | 9 | Precision@K (semantic list) | descriptive (n < 10), no interval |
| semanticRR | 0.6667 | 0.3333-1 | 9 | MRR (semantic list) | descriptive (n < 10), no interval |
| semanticNdcg@10 | 0.6592 | 0.3333-0.985 | 9 | nDCG, graded (grades 0-2), relative to the retrieved, judged items | descriptive (n < 10), no interval |
| topNExactOrder | 0.7143 | 0.4286-1 | 7 | ranking order | 5 of 7, descriptive, Clopper-Pearson (to compute) |
| planExact | 1 | **1-1 (zero width, degenerate)** | 31 | | 31 of 31, Wilson lower bound 0.890, Clopper-Pearson lower bound 0.888 |
| identityCorrect | 0.4 | 0.2-0.6 | 20 | | 8 of 20, Wilson and Clopper-Pearson (to compute) |

By design (review-report-40 F7), the graph list's @K values are per question only and not aggregated: the served
order is by fact type, not by relevance. **Semantic Recall@K is NOT-FEASIBLE** without a catalog of all relevant
vectors (decision-20). The vectors are now destroyed, so it cannot be added later without re-embedding.

**Labels:** automatic, deterministic rules (`build_labels.py`, seed 20261126) over the p15-10k-07 exports. They are
independent of the answering prompt. **Review chain, exactly** (phase 15):
- review-report-40 (APPROVE, 12 minor) reviewed labels `6531d5aa...` and builder `46b35b02...`;
- review-report-41 (APPROVE, 3 minor) reviewed the fixes: labels `2e27d191...` and builder `30324339...`;
- the labels bound to the run (`560b11c4...`) and builder (`5ea47d46...`) were produced after review-report-41 to
  fix its minor findings (the q33 `selectionRules` and the rule text; questions unchanged). The orchestrator verified
  them; there was no further review round (agent-report-140:3-12).

So the final label bytes had no code-reviewer pass. The change was metadata only, so the independence gate is
plausibly met, but this is stated as a limitation. `build_labels.py --check` rebuilds them byte for byte. The questions and labels are versioned (`e0-questions-v1`,
`e0-labels-v1`) and bound to the run by `questionsSha256`.

**What "graph-only" and "vector-only" mean here.** The fused bundle keeps two separate lists, `graphEvidence` and
`semanticContext`, and e0 already scores each list on its own. So **component-wise** retrieval quality per source
is measured. What is not measured is an end-to-end answer built from one source only. Semantic queries depend on
the plan and on the resolved researcher IDs (`SemanticContextAgent.queries(pq, resolved)`, Evidence.scala line 58),
not on the graph evidence. So the semantic list is probably what a vector-only mode with the same identity stage
would retrieve. That is UNVERIFIED and must not be reported as a mode result.

### 4.2 Proposed offline additions (no new raw)

`experiments/tools/retrieval_tables.py` (reads the e0 raw, labels and the v13 derived output; self-test):
- per-category retrieval table, with the n per cell;
- a **stratified** view: retrieval on questions whose identity resolved against all questions, which separates
  identity failures from retrieval failures. It is labelled **exploratory (not pre-registered)**;
- the component-wise table described above, captioned as "lists of one fused run", not as modes.

### 4.3 Not feasible offline

- **Graph-only and vector-only end to end: REDEPLOY + G9.** Needs:
  - a reviewed retrieval-mode switch (rag-engineer);
  - an API field or offline entry point (service-engineer);
  - runner support for kind `retrieval-modes` (infra-engineer; the runner refuses it today with exit 25);
  - code review, `sbt check`, image rebuild, plan approval and deploy;
  - a full 10K pipeline re-run to rebuild Neptune, DynamoDB, the name index and S3 Vectors, all destroyed.

  Cost in section 12. A local replay is not possible either: the Voyage vectors no longer exist, and the workflow
  has no mode switch.
- **OpenSearch comparison: NOT-FEASIBLE in scope.** It was never deployed and has no adapter evidence. OpenSearch
  Serverless has a standing minimum capacity charge (UNVERIFIED for this account and Region). Recommend skip and
  report as not done.

### 4.4 Variability and threats

- One run, n = 33 (31 aggregated). Intervals follow the section 1 rules (proportions: Wilson and Clopper-Pearson;
  continuous means with n >= 10: bootstrap over questions). There is no run-to-run (LLM) variability; that needs a
  redeploy.
- 17 of the measured questions retrieved no semantic item (`semanticEmptyLists` 17), so semantic n = 9.
- Labels come from the same Spark run the services serve: serving and planning fidelity, not real-world truth.
- Only 10,250 of about 78K semantic units were embedded.
- Name keys approximate core NameKey (ASCII only).
- Decided limitations carried as stated: E blocked by G9 (decision-16, decision-19); planner ID-after-cue defect
  (decision-21; probe q11 abstained as predicted, and the control q33 answered).

## 5. Group 4: answer quality

### 5.1 What e0 r1 raw supports

From the v13 derived output (measured):
- claimSupport 0.8538 (CI 0.6615-1, n 13);
- identifierPrecision 0.9358 (n 17), identifierRecall 0.48 (n 25);
- numericAccuracy 1 (n 5; the v13 interval "1 to 1" is degenerate);
- pathCorrect 0.3333 (n 3). **This is not path validity.** derive.py:3057-3079 scores q14 (the no-path control)
  True only because no GRAPH_PATH item was served (it abstained). q12 and q13 are False because nothing was served.
  No path fact was validated, so real-data graph-path validity is **n = 0**. Phase 16 reports pathCorrect as an
  abstention-driven score with that explanation;
- abstentionCorrect 0.4194 (CI 0.2581-0.5806, n 31; 13 of 31).

**Probe counts** (scratchpad, regex over raw, not results):
- 61 claims in the 33 answers: `verificationStatus` VERIFIED 55, UNSUPPORTED 5, PARTIALLY_SUPPORTED 1,
  CONTRADICTED 0;
- 21 of 33 abstained. The summaries name:
  - identity LOW_CONFIDENCE (below 0.90) for 12: q08, q09, q10, q12, q13, q15, q17, q18, q21, q23, q24, q29;
  - SYNTHESIS_FAILED (max_tokens, deadline) for 4: q04, q05, q25, q27;
  - NOT_FOUND for q31 (an abstention control);
  - no stored ranking for q32 (an abstention control);
  - q11, q14 and q28 not classified by the probe;
- 218 evidence items read: METRIC_RECORD 130, IDENTITY_RESOLUTION 27, TOPIC_INSTITUTION_SUMMARY 20, TEXT_CHUNK 20,
  COMMUNITY_SUMMARY 10, PATH_SUMMARY 5, PUBLICATION 3, RESEARCHER_PROFILE 2, COMMUNITY_RECORD 1. **No coauthor-edge
  and no graph-path evidence item was served.**

| Spec metric | Status | Definition and input |
|---|---|---|
| Claim support rate | OFFLINE | VERIFIED claims / claims (system verifier); also per category; PARTIALLY_SUPPORTED reported separately |
| Coauthor-edge validity | OFFLINE but **n = 0 on real data** | every direct-collaboration, path and temporal question abstained, so no edge was cited. Fixture level: rag BenchmarkSuite (5.3). Real data: REDEPLOY with resolvable subjects (section 12) |
| Graph-path validity | OFFLINE but **n = 0 on real data**: no GRAPH_PATH fact was served. v13 pathCorrect (n 3) is reported only as an abstention-driven score (5.1). The 5 PATH_SUMMARY items are semantic, not deterministic | same limitation |
| Supporting-publication validity | OFFLINE, n = 3 PUBLICATION items | every listed researcher has an AUTHORED edge to the work in the full export; the work exists and its year is in the window |
| Identifier accuracy | OFFLINE | identifierPrecision and identifierRecall (v13), plus: every researcher ID in an answer exists in the export |
| Numerical accuracy | OFFLINE | numericAccuracy (v13) against labels, plus the **independent claim audit**: every number in a VERIFIED claim compared with the export value of the cited METRIC_RECORD (the 130 served metric records are first checked against the export, section 3.2) |
| Contradiction rate | OFFLINE | (a) system: CONTRADICTED / claims (probe: 0 of 61); (b) independent: claims whose numbers or IDs disagree with the export by the claim-audit rules / claims audited. Reported side by side; (b) is the evaluation, (a) is the verifier's self-report |
| Abstention quality | OFFLINE | a 2x2 of expected against actual abstention over the 31 non-probe questions; precision and recall of abstention; abstention reasons from the explain `issues` codes (not regex), grouped as identity, synthesis failure, not found, unsupported plan or window, plus model abstained and claim verification; the primary reason is the abstention-reason-v1 code, and every unmapped code is listed (repair 03 change 3); the controls q14, q31, q32 listed apart |
| Usefulness and clarity | HUMAN | rating sheet, 5.4 |

### 5.2 Proposed scripts and outputs

- **`experiments/tools/answer_audit.py`** + `test_answer_audit.py`. Inputs: e0 raw (`responses.jsonl`,
  `explain.jsonl`, `evidence.jsonl`, `run-record.json` sha256s checked), `labels.json`, the extract and the full
  export. Outputs:
  - `claims.csv`: claim, status, numbers, IDs, audit verdict;
  - `abstention_matrix.csv`, `abstention_reasons.csv`;
  - `publication_validity.csv`, `served_metric_fidelity.csv`;
  - `summary.md`;
  - intervals by the section 1 rules. Most cells here have n = 3-13, so they are descriptive, with Clopper-Pearson
    for proportions. Claim-level rates (for example claims audited and agreeing) are also given over claims, with
    Wilson and Clopper-Pearson labelled "claims within an answer are not independent".

  Manifest **`p16-answer-audit`**, kind `offline-answer-audit`, cost USD 0. Its raw directory holds only the run
  record and the input sha256s, because the inputs are already frozen.
- The audit rules are written before the run, reviewed by code-reviewer, and never fitted to the answers.

### 5.3 Fixture-level evidence (cite and re-run)

`modules/rag/src/test/scala/scholarchain/rag/workflow/BenchmarkSuite.scala` (rag-engineer) runs
`benchmark-queries-v1` (sha256 `90df242d...a152`) end to end with the deterministic fake model. It prints:
- deterministic graph retrieval (plan, identity, graph evidence recall);
- semantic retrieval (hit rate, MRR);
- groundedness (claim statuses);
- an adversarial set, `adversarial-synthesis-v1`: one test per corruption kind, each asserting that corrupted
  answers are rejected or labelled.

Plan: kind `offline-test-capture`, run `p16-rag-benchmark-r1`, which captures `sbt "rag/testOnly
scholarchain.rag.workflow.BenchmarkSuite"` stdout and the JUnit XML into raw. A parser turns the printed tables into
CSV. This is **fixture** evidence for edge, path, ID and number validity and for contradiction detection. It is
reported apart from the real-data results and never pooled with them. Its labels and fixtures are rag-engineer's.
The fake model and fixtures are independent of Bedrock but not of the RAG design (a threat).

**Reviews of this suite:**
- phase-09 review-report.md, finding 12 (line 47): EchoModel derives its claims from the evidence block, so the
  fixture groundedness figures (VERIFIED 238 of 244) are **tautological** and must not be presented as a measured
  groundedness rate. Phase 16 carries this caveat on every fixture groundedness number;
- phase-09 review-reports 02-06: the adversarial set added in response (02:54), reviewed through to APPROVE (06);
- phase-14 review reports 14 and 16 (`phase-14/review-report.md:111-139`): the timeout fix;
- phase-15 review-report-07a:53: the work-level item assertion.

Only the adversarial rejection counts and the deterministic retrieval figures are reported as fixture evidence.

### 5.4 Human rating rubric and sheet (HUMAN)

- **Sheet:** `experiments/p16-answer-rating/rating-sheet-v1.csv`, built deterministically by `make_rating_sheet.py`
  from e0 raw. Its columns are `item`, `question`, `answerSummary`, `claims` (text only), `abstained`. There is **no
  `questionId`**. Rows are shuffled with a recorded seed. It deliberately omits every automatic score, status,
  label and category.
- **Key:** the item-to-question map is a separate file, `rating-key-v1.csv`. The sheet records the key's sha256, and
  `ratings_derive.py` checks it. The key is kept out of the repository (scratchpad) until the human has committed the
  ratings, then committed with them. This hides the order, but it cannot blind the rater (threat below).
- **The human fills** (never an agent) the following, in a copy at
  `experiments/p16-answer-rating/ratings/<initials>-<date>.csv`:
  - `usefulness` 1-5;
  - `clarity` 1-5;
  - `abstentionAppropriate` (Y, N or NA);
  - `factualConcern` (Y or N);
  - `note`.

  As for the ER gold labels, no agent writes in `ratings/`. **This is policy only:** `ratings/` lies inside
  experiment-engineer's territory, so `guard-ownership.sh` does not stop an agent writing there. The human
  acknowledges this carve-out (D6). Agents never commit, so the commit that adds the ratings file is the human's, and
  `ratings_derive.py` records that commit and the file's sha256.
- **Anchors:**
  - Usefulness: 5 answers the question fully with the needed specifics; 4 answers it with minor gaps; 3 partly
    answers it; 2 mostly fails to answer but gives something relevant; 1 does not help.
  - Clarity: 5 is clear and well organised, with identifiers and caveats easy to follow; 3 is understandable with
    effort; 1 is confusing or misleading in form.
  - For abstentions, usefulness judges whether the abstention explains why and what to try next. Clarity judges the
    message.
- **Consistency (single rater):** 10 seeded items are re-rated at least 24 h later. The report gives exact agreement
  and within-one-point agreement, each as k of 10 with a Clopper-Pearson interval. No weighted kappa: it is too
  unstable at n = 10.
- **Derivation** (`ratings_derive.py`, self-test): distribution, median and mean per dimension; bootstrap intervals
  over items where n >= 10 (all 33; answered 12; abstained 21); answered and abstained reported separately. Ratings
  are reported next to, never combined with, automatic metrics.
- Time: 33 items, about 45-60 minutes, plus about 15 minutes for the re-rating.

### 5.5 Threats

- n is small: 13 answers with claims, 5 numeric, 0 edge, 0 path (the 3 pathCorrect questions validated no path).
- The real-data edge and path validity cannot be measured from r1. The cause, identity LOW_CONFIDENCE abstentions
  on names unique by name key, is a measured negative result for its owners (entity-resolution-engineer and
  rag-engineer). Changing the 0.90 threshold to improve results is not an option here.
- The verifier statuses are the system's own judgement. The independent claim audit covers numbers and IDs only,
  not prose.
- A single human rater, who is **not blind**. The question text matches `questions.json` and the README category
  table (experiments/README.md:1545 onward), and the automatic e0 results are committed and visible to the rater.
  Ratings may be anchored by them.

## 6. Group 5: performance and elasticity

### 6.1 What the frozen raw supports (measured)

| Run | Throughput | Latency | Errors | Other |
|---|---|---|---|---|
| D-load `d-query-load-p15-10k-07-r1` (run-record `07ff9511...`, closed loop, 8 requests per level; nearest rank, so p95 and p99 equal the max at n = 8) | levels 1, 2, 4, 8: 0.1533, 0.3064, 0.5524, 1.0288 rps | p50 6,394 / 6,369 / 6,750 / 7,290 ms; p95 = p99 = 6,978 / 6,700 / 7,589 / 7,776 ms | 0 of 32 | Bedrock estimate USD 0.378 |
| D-scaling `d-query-scaling-p15-10k-07-r1` (`b41cc4dc...`, 1 client x 120) | 0.1654 rps | p50 5,978, p95 6,488, p99 6,985, max 9,906 ms | 0 of 120 | query-api desired 1 to 2 at 19:07:00Z and running at 19:08:00Z (load started 19:00:44.952Z); desired and running 2 to 1 at 19:31:00Z (load ended 19:12:50Z); 12 consecutive periods above the request target 4; Bedrock estimate USD 1.4173 |
| e0 (`98e4d428...`) | (not a load test) | query p50 **3,621 to 4,473 ms**, p95 19,432, max 21,139 ms. v13 reports 4,473 over 30 rows; it drops 3 rows with a negative recorded latency (F6). Those 3 are fast abstentions, so dropping them biases p50 upward. Restored at any value below 3,621 ms, p50 is 3,621 (17th of 33); p95 is unchanged | 33 of 33 query replies HTTP 200 (runner) | Bedrock estimate USD 0.3742 |
| F `f-p15-10k-07-r1` (`1bbbc427...`) | n/a | n/a | 0 sample errors | query-worker recovered in 29 s (upper bound 58 s at 15 s polls); query-job dead-letter message received and deleted |
| C `c-p15-10k-05-r2` (`0049bd20...`; r1 FAILED and kept) | 5.0323 messages per active second | drain 2,100 s (CloudWatch), 3,236.9 s (history) | 0 dead letters | 10,250 messages; no scaling policy (sequential sessions) |
| A `a-p15-10k-07-r1` (`ffa4e581...`) | pipeline 4,875 s | n/a | 0 failed steps | EMR scale-out first at 04:39Z (ready 04:33:35Z, 300 s resolution); EMR estimate USD 0.5709 (EMR only, decision-18) |

### 6.2 Proposed derivations (derive v14 or a separate `perf_tables.py`; no new raw)

- **Scaling delay:**
  - ECS: from the first 60 s period in which the per-target request rate exceeded the target to the DesiredTaskCount
    change, and to the RunningTaskCount change;
  - scale-in: from load end to the desired decrease;
  - EMR: from the first ContainerPending > 0 period to TotalNodesRequested and TotalNodesRunning increases;
  - every delay stated with its metric resolution (60 s ECS, 300 s EMR) as an interval, not a point.
- **Recovery time:** F's 29 s with its 58 s upper bound. Single episode.
- **Cost per query:** Bedrock estimate / answered requests per run, plus a Fargate estimate from the
  RunningTaskCount integral times a price constant (a command-line toggle like the existing ones, UNVERIFIED list
  price). The EMR estimate stays EMR-only (decision-18).
- **Spark task and shuffle totals (new finding, section 10 F1):** A raw `spark-run-report.json` carries
  `spark.totals`:
  - tasks 16,780, stages 1,702, jobs 731;
  - shuffleReadBytes 1,854,361,823, shuffleWriteBytes 1,725,921,831;
  - executorRunTimeMs 1,679,601;
  - written by the SparkListener-based `MetricsCollector`.

  derive v12 and v13 print "Spark task counts and shuffle bytes: not collected" and never read this block. A derive
  change can report them from the existing raw. That needs the human to correct decision-18 item 2, which rests on
  the same statement. MapReduce shuffle stays not collected.

### 6.3 Variability

- **D-scaling (n = 120):** the binomial order-statistic intervals for p50 and p95 assume independent, identically
  distributed requests. **That assumption does not hold here.** The requests are sequential and possibly
  autocorrelated. The run also spans the query-api scale-out (desired 1 to 2 at 19:07:00Z, running at 19:08:00Z,
  load 19:00:44Z to 19:12:50Z), so the distribution is not stationary. So (repair 02, review-report-02 finding 1):
  - **the primary result is the before/after split.** The segments are defined from the run's own CloudWatch series,
    not from fixed times: T1 = the timestamp of the first 60 s DesiredTaskCount period above 1 (19:07:00Z), and T2 =
    the end of the first RunningTaskCount period at the new level (19:08:00Z + 60 s = 19:09:00Z). A request belongs to
    **before** when it started before T1, to **after** when it started at or after T2, and to **transition**
    otherwise. Each segment reports n, p50 and p95 (nearest rank);
  - **inside each segment** with n >= 30, the interval is a moving-block bootstrap of p50 and p95 (block length 5
    requests, 2,000 resamples, seed 20261127, percentile 2.5 and 97.5), labelled "assumes stationarity within the
    segment". A segment with n < 30 (the transition segment is expected to be one) is descriptive, with no interval;
  - the whole-run moving-block bootstrap is shown only as a secondary figure, labelled "assumption not satisfied (the
    run spans the scale-out)";
  - the whole-run order-statistic interval is shown next to it, labelled "assumes i.i.d., not satisfied".

  **p99:** no interval. A two-sided distribution-free 95 % interval for p99 needs more than 120 samples, so the point
  value is given with that statement.
- **D-load (n = 8 per level):** descriptive (n < 10). An order-statistic interval for p50 only (about 93 % coverage
  from the 2nd to the 7th order statistic), labelled "assumes i.i.d. requests". p95 and p99 are the maximum, with no interval. The throughput trend across levels is
  descriptive.
- **e0 latency (n = 33):** descriptive. The questions differ, so this is not a load sample. Both p50 bounds are
  reported (F6).
- **F, scaling events and cost:** one episode or one run each. **No run-to-run variability exists for any
  experiment.** C r1 and r2 are two collections of the same source run, not repetitions. Repeated runs need a
  redeploy (section 12).

### 6.4 Threats

- Minimum-capacity deviation (decision-18): A ran with managed scaling 1-3 and reached 3.
- No B and no 50K run (decision-22). A's burst projection (ER heap 26.74 GiB linear against 12 GiB; export
  5,325,410 against 2,500,000) is the written explanation.
- Haiku quota of 10 per minute bounds D. D's question is a single ranking question, so it does not represent the
  query mix.
- No Neptune per-query latency and no vector-query latency (G10).
- Cost figures are estimates, not bills.

## 7. Group 6: agentic software factory

### 7.1 Inputs and parser

Inputs:
- `docs/agent-runs/**` (human-owned; read-only to experiment-engineer, never written);
- `git log --numstat` (read-only);
- `reports/deployments/**/deployment.json`.

`experiments/tools/factory_metrics.py` (standard library, deterministic, self-test on a synthetic evidence tree)
emits one JSON record per evidence file (path, sha256, phase, file kind, parsed fields, parse warnings) and the git
commit list. Manifest **`p16-factory-evidence`**, kind `offline-factory-evidence`, cost USD 0, inputs pinned by
the commit SHA. Raw = the parsed records + the git log capture. Derived = the tables below. Every count carries
its parse-warning count.

Probe (heuristic regex, scratchpad):
- 286 agent reports, STATUS COMPLETE 226, BLOCKED-ON 44, FAILED 12. 4 have no STATUS line (phase-15 agent-reports
  45, 108, 114, 120). 5 have no OWNER line (the same 4 plus phase-14 agent-report.md).
- About 101 review reports, VERDICT lines mostly `VERDICT: APPROVE` or `VERDICT: REQUEST_CHANGES` with trailing
  text.
- 7 test reports.
- 93 repair files: phases 02-15 have 2, 2, 3, 5, 2, 3, 4, 8, 14, 26, 12, 3, 4, 5.
- Phase 14 has 6 work-order files and phase 15 has 84.
- 27 deployment records: 20 SUCCEEDED, 2 APPLY_FAILED, 2 VERIFICATION_FAILED_NO_ROLLBACK_TARGET, 2 ROLLBACK_FAILED,
  1 ROLLED_BACK.

### 7.2 Metrics and reliability

| Spec metric | Definition | Reliability |
|---|---|---|
| Reports by agent and STATUS | last `STATUS:` and `OWNER:` line per agent report | **High** (4-5 files need manual reading; listed) |
| BLOCKED-ON events | reports with STATUS BLOCKED-ON, plus the named `BLOCKED-ON OWNER` | **High** as a count of reports; a lower bound on dependencies (one report can name several) |
| Review verdicts | `VERDICT:` line per review report | **High** |
| Reviewer findings by severity | findings under severity headings (`## Critical`, `## Major`, `## Minor`, `## Nit`) and title counts ("12 minor findings") | **Medium**: the format varies by phase. code-reviewer or the human checks a seeded 10 % sample against the parser |
| Repair iterations per phase | (a) count of `repair-NN.md`; (b) REQUEST_CHANGES verdicts followed by a re-review | **Medium**: phase 15 routed most repairs as work orders (84 files, 5 repair files), so (a) undercounts there. Both are reported |
| First-pass acceptance by agent | share of work items whose first owner report was COMPLETE and whose first review (if any) was APPROVE with no repair | **Medium** for phases 14-15 (explicit work-order files). **Low** for phases 01-13 (items inferred from file order). Stated per phase |
| Ownership violations caught | `hook_block_candidates.csv` column `candidates_naming_guard_ownership`: hook-block candidate lines in agent, review and test reports that name guard-ownership (pre-registered phrase lists, repair 04 change 1), each listed in `disclosure_candidates.csv` for the human to read; plus `guard_ownership_mention_lines` (mentions, not events) | **Low**: hooks keep no log, and reports seldom mention blocks. Candidate lines, not disclosures and not violations: neither a lower nor an upper bound. Only the human's reading of every candidate line can confirm a guard-ownership disclosure |
| Tests or hooks that prevented an unsafe action | candidate lines per phase (repair 04 changes 1 and 2): hook-block candidates, split by the hook named (guard-ownership, guard-dangerous, the Stop hook, none specifically; the columns can overlap), and failing-`sbt check` candidates (a line naming sbt check with a failure phrase and no failure negation or conditional); the lines excluded by the negation and design lists; guard mention lines apart as mentions; every candidate line in `disclosure_candidates.csv` for the human to read | **Low**. Block events are not countable from text, and no count of candidate lines is called a bound: a phrase list over free text cannot be shown to have no false positives. Only the human's reading of every candidate line can confirm a disclosure. Better source (HUMAN, D5): a count-only parser over the local Claude Code session transcripts that stores only (date, hook, policy line) counts, no content and no reasoning. It needs the human's consent, because transcripts are private local data |
| Manual interventions | human-gate disclosures; human approval records (plan, pipeline, experiment, cleanup); human-executed actions (cleanup, ground-truth export, gold labels); commits outside the phase cadence | **Medium**: disclosures are self-reported. Out-of-cadence commits to classify (HUMAN): `f920af1` "Upgrade Scala to 2.13 for Spark" (build.sbt, project/, core sources), `26e878b` "switch aws mcp from aws-api to aws-mcp" (constitution), `1c35480` "fix typo", `4d04d13` gold labels, `492068c` cleanup logs |
| Substantial human rewrite of agent artifacts | human-gate statements: "No manual edits" in phases 02-04 and 06-15; phase 05 "Manual edits in building the gold set" (human-authored labels, not a rewrite) | **Medium**, self-reported; cross-checked against the out-of-cadence commits |

**Labels:** the counts are deterministic parses of committed text. They need no labeller. The human resolves the
classification items. This plan itself discloses five guard blocks: three from step 1 and two from repair 01
(section 10 F5). They become evidence once archived. Under the proposed default for D5, the transcript scan is not
done and is recorded as missing data.

### 7.3 Threats

- The evidence format changed over 16 phases.
- Hook blocks are under-recorded.
- Self-reported disclosures.
- Work items are not uniquely identified before phase 14.
- The orchestrator assembled the evidence, so selection by the orchestrator is possible.

## 8. Group 7: reproducibility

| Spec item | Status | Plan | Evidence today |
|---|---|---|---|
| Clean-checkout build | OFFLINE | kind `offline-repro-build`, run `p16-clean-build-r1`. The collector runs `git clone --no-hardlinks <repository root> <scratchpad>/p16-clean-build-r1/repo`, then `git -C <clone> checkout --detach <commit>` (`1fe6f30` or the Phase 16 commit), checks that `git status --porcelain` is empty, and runs `sbt check` in the clone. **Not `git archive`:** `sbt check` runs `checkBuildPolicy` (build.sbt:1012-1019), which evaluates the job assembly `packageOptions`. Those read `jobGitProvenance` (build.sbt:66), and `JobProvenance.readGit` (project/JobProvenance.scala:105-112) fails unless `git rev-parse --show-toplevel` equals the build root. An archive with no `.git` would therefore fail because of the method, not the code. An independent clone leaves no worktree metadata in the main repository. Its test markers are written inside the clone (build.sbt:838-843). Git is a recorded build input. The collector also records the exit code, test totals per project, wall time, and the JDK, sbt and git versions. Optional: in a second clone at `0825c30`, `sbt packageJobs`, comparing the job jar sha256s with the p15-10k-07 run report (hadoop `fa645122...`, entity-resolution `cb364918...`, spark-analytics `4d7a6100...`). Whether sbt jars are byte-reproducible in this build is UNVERIFIED, so a mismatch is reported, not fixed | The main tree's `sbt check` in step 1: section 13 |
| Replay of bounded pipeline | OFFLINE, **operator deploy-engineer** | `scripts/run-bounded-pipeline.sh --local` is bound to deploy-engineer (D4, docs/agents.md section 7). Route: an orchestrator work order to deploy-engineer to run it twice at one commit (the human approves at the `ask` prompt). Then experiment-engineer collects the two `run-manifest.json` files and output checksums (kind `offline-repro-pipeline`) and compares run IDs and outputs. Run IDs are content addresses with no wall-clock input (Spark run report invariant), so equal run IDs are the expected result | Phase 13 gate-summary: `--local` exit 0, manifest `target/bounded-pipeline/20261112T194053Z/run-manifest.json` (no longer present) |
| Deployment from approved plan | OFFLINE (records); REDEPLOY (live) | `deploy_records.py`: for each of the 27 `reports/deployments/2026*/deployment.json`, check that `planSha256` equals a human plan-approval record, that `gitSha` is a commit, and that the result and smoke-test files are present. Report the share matched and every failed or rolled-back deployment (negative results stay) | 27 records: 20 SUCCEEDED, 7 not |
| Regenerate reported tables and plots | OFFLINE | `regen_check.py`, kind `offline-repro-regen`. For each committed derived directory, it extracts the generator named in `derived-manifest.json` from git by sha256, runs it on the raw directory with `--out` in the scratchpad, and compares with `diff -r`. The same applies to every Phase 16 derived set. Generators verified in this step: v10 `344d0118...` = `b4ac442` (C r1); v11 `1c244bc1...` = `558745d` (C r2); v12 `3f69a1a1...` = `d2eaf76` (A, D-load, F); v13 `4092c7b3...` = `495e374` = HEAD (D-scaling, e0) | Phase 15 WO118 reported d-query-scaling r1 identical under `diff -r`. **This step's direct regeneration attempt was refused by the guard** (section 10 F5) and is not reported as done. Self-tests pass: `test_derive.py` 61 OK, `test_build_labels.py` 10 OK |

**Variability:** deterministic checks. Pass or fail is the measure, and two replays test determinism.

**Threats:**
- A timing-dependent test (`QueryWorkerSuite`, F7) can fail a clean-checkout `sbt check` that would otherwise pass.
  Every attempt is recorded under its own run ID and reported (for example "1 of 2 attempts passed"). A pass is
  never reported after silent retries.
- sbt may download dependencies; this is network but not AWS, and the coursier cache state is recorded.
- The clean-checkout build runs on the same workstation, not an independent machine, and it shares the coursier
  and sbt caches.
- If the guard or the permission prompt refuses the clone, the run is recorded as FAILED with the refusal, and the
  item is reported BLOCKED-ON the human. The build is not attempted another way.
- Replaying the cloud pipeline needs a redeploy (section 12).

## 9. Benchmark and label versioning (spec gate)

| Data | Version | Where | Labels by | Independent review |
|---|---|---|---|---|
| ER review queue | `er-review-queue-v1`, run `run-442b62c7...` | `modules/entity-resolution/review-queue/` | n/a | Phase 05 reviews |
| ER gold labels | `er-gold-label-v1`, file `DC-2026-10-26.jsonl` | `modules/entity-resolution/gold/labels/` | human (DC) | single labeler (threat); optional intra-rater re-label |
| e0 questions and labels | `e0-questions-v1`, `e0-labels-v1` | `experiments/e0-fused-retrieval/` | deterministic rules (`build_labels.py`) | code-reviewer review-reports 40 and 41 reviewed earlier label and builder versions. The run-bound labels `560b11c4...` and builder `5ea47d46...` (fixes of review-41's minor findings) were verified by the orchestrator only (phase-15 agent-report-140:3-12). Section 4.1 |
| Graph check expectations | `graph-checks-v2` (new; v2 = repair 03) | `experiments/tools/graph_checks.py` | independent recomputation | code-reviewer before the run |
| Claim-audit rules | `answer-audit-v3` (new; v2 = repair 03; v3 = repair 04) | `experiments/tools/answer_audit.py` | deterministic rules | code-reviewer before the run |
| Rating sheet and rubric | `rating-sheet-v1`, rubric in this plan | `experiments/p16-answer-rating/` | human | rubric fixed before rating; intra-rater re-rating |
| rag fixture benchmark | `benchmark-queries-v1`, `adversarial-synthesis-v1` | `modules/rag/src/test/resources/...` | rag-engineer (fixtures) | phase-09 review-report.md (finding 12: fixture groundedness is tautological) and review-reports 02-06; phase-14 review reports 14 and 16; phase-15 review-report-07a (section 5.3) |
| Spark known graphs | `KnownGraphs.scala` | `modules/spark/src/test/...` | on-paper derivations (spark-engineer) | phase-06 review-report.md item 2 and review-report-02.md:75; phase-11 review-report.md (section 3.3) |
| Graph raw-source audit inputs | `subset-v2-10k` (dblp 2026-10-03; crossref and openalex 2026-11-23) | `${SCHOLARCHAIN_DATASET_CACHE}/subset-v2/upload/` (off-repo) | n/a (source data) | pinned by `dataset-manifest.yaml` `sha256sums_sha256` (lines 190, 898, 427) |

No new label set is generated from the system's answers or by any LLM.

## 10. New findings from this feasibility pass (for routing)

- **F1 (experiment-engineer and human; decision-18 item 2):** A raw contains Spark task and shuffle totals
  (`spark-run-report.json` `spark.totals`), but derive v12 and v13 and decision-18 say they were not collected. The
  derive fix is in my territory. Correcting the decision record is the human's call.
- **F2 (entity-resolution-engineer and rag-engineer, information):** in e0 r1, 12 of 21 abstentions are identity
  LOW_CONFIDENCE for display names that are unique by name key in the export (probe). So the real-data coauthor-edge
  and path validity metrics have n = 0. This is measured behaviour (fail-safe), not repaired here, and not tuned.
- **F3 (rag-engineer and infra-engineer, information):** 4 of 21 abstentions are SYNTHESIS_FAILED (OUTPUT_TRUNCATED
  max_tokens, DEADLINE_EXCEEDED) (probe).
- **F4 (human, custody):** two evaluation inputs exist only on the human's disk, and their S3 copies are destroyed.
  One is the full p15-10k-07 export at `$HOME/scholarchain-scratch/...`. The other is the 10K input subset under
  `${SCHOLARCHAIN_DATASET_CACHE}/subset-v2/upload/` (section 3.1). The second also lets R0 (section 12.2) rebuild the
  raw zone without re-acquisition.
- **F5 (factory evidence, guard):** three guard-dangerous refusals in step 1 (two more in repair 01, below):
  1. a derive regeneration command that named an experiments raw path together with a log redirection to the
     scratchpad. It was refused as a raw write, so the regeneration check was not run;
  2. a `git show` loop whose argument glued a variable to a path. It was rewritten with literal arguments, as the
     guard instructs;
  3. a command combining a read-only grep for the bounded-pipeline script name with a python call (D4 whole-command
     rule; split into separate calls).

  No variant of (1) was attempted.

  Two more refusals in repair 01. Neither was retried in any form:
  4. a read-only `find` under the e0 raw directory combined with a python heredoc that only read `requests.csv`.
     It was refused as a raw write (the same class as 1). The rows were then read with the Read tool;
  5. a `python3 -I -c` interval calculation that used only literal numbers and named no file. The guard refused it
     as an execution of `scripts/deploy.sh` (D4). This is probably an over-block of the gated-script rule
     (UNVERIFIED; for factory-engineer through the human). The intervals quoted in this plan use the closed forms
     in section 1 instead.
- **F6 (infra-engineer runner; experiment-engineer derive):** the e0 raw `requests.csv` has 3 query rows with
  `end_epoch_ms` before `start_epoch_ms`:
  - q17 latency -422 ms, q18 -178 ms, q31 -125 ms;
  - all three are HTTP 200, curl exit 0, abstained, abstention_code UNKNOWN.

  derive v13 drops them silently from `queryLatencyMs` (`requests200` 30 against the runner's 33 HTTP 200), because
  `latency_ms` is not a digit string. D-load and D-scaling have no negative latency. The cause is UNVERIFIED (the
  runner takes two `date -u +%s%3N` readings; a wall-clock step on this WSL2 host is one candidate). The runner is
  infra-engineer's. The raw rows stay as recorded.

  **The drop is not random.** q17, q18 and q31 are fast abstentions, and the other fast abstentions took 133-1,203
  ms. So v13's p50 (4,473 ms over 30 rows) is biased upward. My derive change (Phase 16) counts and lists such rows
  and reports both bounds: p50 4,473 ms with them dropped, and 3,621 ms with them restored at any value below that.
  p95 is 19,432 ms either way.
- **F7 (service-engineer):** `sbt check` run 1 in this step failed on one `QueryWorkerSuite` test. It obtained
  `Unacked(..., SETTLE_TIME_LIMIT)` where it expected `Failed(..., TIMEOUT)` (QueryWorkerSuite.scala:450). The suite
  passed 48 of 48 when run alone, and the second full `sbt check` passed. This is likely a timing-dependent flake
  under full-suite load (UNVERIFIED). It affects group 7's clean-checkout build measure.

## 11. Decisions for the human

The orchestrator proposed the defaults below. The human has **not yet confirmed** them.

| # | Decision | Proposed default |
|---|---|---|
| D1 | How offline runs are executed: the experiment-engineer collector and manifest schema (section 1), or a runner change by infra-engineer | experiment-engineer collector |
| D2 | ER: decide the 5 AMBIGUOUS items; optionally re-label 30 for intra-rater agreement; optionally label more of the 127 unlabelled items | all recorded as excluded or missing |
| D3 | Custody: archive the full export **and** the 10K input subset durably; optionally allow a compact integrity extract in the repository | none proposed |
| D4 | Correct decision-18 item 2 (F1), and let derive report the Spark task and shuffle totals | the orchestrator writes a correction note; derive reports the totals |
| D5 | Count-only hook-block parser over the local session transcripts | not done, recorded as missing |
| D6 | Rate the 33 e0 answers (about 1 h) and acknowledge the `ratings/` carve-out (5.4), or record the rating as missing | none proposed |
| D7 | Raw-source provenance audit. **No longer a human task:** it is now an offline check against the local 10K subset (3.2), inside the offline scope. A live check on dblp.org is not proposed | part of the offline scope |
| D8 | Classify the 5 out-of-cadence commits (7.2) | none proposed |
| D9 | Offline only (12.1), or offline plus the optional redeploy (12.2) | offline only |

## 12. Scope options

### 12.1 Recommended: offline only (USD 0, no AWS)

This is "evaluating the existing raw data". It makes no new cloud measurement. It re-derives, checks and extends what
Phase 15 froze, and adds local runs: the ER gold harness, the owner tests, a clean-clone build and the local
bounded pipeline.

Each step below is: a manifest, a script with self-tests, code review, the human's approval record, then the run.
1. **Regenerate** the 7 Phase 15 derived directories with their own generators (`p16-repro-regen`). This comes
   first, because everything else rests on it.
2. **ER** (`p16-er-gold`): the harness on the gold set; per-stratum, weighted and per-path metrics; 10K coverage and
   unresolved rate.
3. **Graph** (`p16-graph-integrity`): integrity, duplicates, orphans, edge support, recomputed metrics, the internal
   provenance audit, and the audit against the local 10K subset.
4. **Owner tests** (`p16-spark-known-graphs`, `p16-rag-benchmark`): captured and cited, with their review caveats.
5. **Answers and retrieval** (`p16-answer-audit`): claim audit, abstention matrix and reasons, identifier and number
   accuracy, retrieval tables.
6. **Performance** (derive v14 or `perf_tables.py`): scaling delays at their resolution, intervals per section 6.3,
   cost per query, both e0 p50 bounds, and the Spark totals (D4).
7. **Factory** (`p16-factory-evidence`): counts with reliability labels.
8. **Reproducibility:** the clean-clone build (`p16-clean-build`), two local bounded-pipeline replays run by
   deploy-engineer, and the deployment-record checks.
9. **Human input, if chosen:** the ratings (D6). Under the proposed defaults, the AMBIGUOUS items, the extra labels
   and the transcript scan are recorded as missing.
10. **Freeze:** the human commits all raw results. documentation-engineer writes up only after that. The write-up
    separates facts from interpretation and keeps every negative result: C r1 FAILED, the failed pipeline runs and
    deployments, the abstentions, and the decision-16, 18, 21 and 22 limitations.

Effort: about 8-10 scripts with self-tests and two to three review rounds. Local compute is under one hour, plus
about 15 minutes per `sbt check` on this machine (agent-report-22 measured 873 s).

What the offline scope cannot give:
- graph-only and vector-only retrieval;
- real-data coauthor-edge and path answer validity;
- aggregate Recall@K and semantic Recall@K;
- run-to-run variability;
- 10K per-path ER counts;
- B and 50K;
- OpenSearch.

### 12.2 Optional redeploy (not recommended)

**Why it is not recommended:**
- it costs money when the monthly budget (USD 25) is already exceeded (USD 51.43 actual on 2026-11-25, Phase 15
  records);
- it needs engineering work first;
- Phase 15 needed several pipeline attempts;
- the main gap it would close, the three-way retrieval comparison, also needs the human to reverse a ratified
  decision.

**What it needs before any measurement.** Everything was destroyed, so R0 below must rebuild it all:
- a Terraform plan approval and apply of the course environment (deploy-engineer);
- the service images rebuilt and pushed to ECR, because the repositories were destroyed. Reproducing p15-10k-07
  means building at `0825c30`;
- the raw zone re-uploaded. The 10K prefixes are about 2.26 GB (`dataset-manifest.yaml` `uploaded` byte counts,
  ORCID 1.75 GB of it). The local `subset-v2/upload/` tree holds the exact keys (3.1), so no re-acquisition is
  needed;
- a full 10K pipeline run to rebuild Neptune, DynamoDB, the name index and S3 Vectors, with Voyage re-embedding of
  10,250 units.

**Retry risk.** Phase 15 recorded eight 10K pipeline runs (`reports/deployments/pipeline-runs/*p15-10k-*`): six
FAILED, and only `p15-10k-06-diag-01` and `p15-10k-07` SUCCEEDED. Also, 7 of 27 deployment records failed or rolled
back. A redeploy at the ratified commit should avoid the defects already fixed, but R0 succeeding on the first
attempt is not assured.

**Engineering prerequisites** (no cloud cost; several work orders and reviews):

| Prerequisite | Owners | Needed for |
|---|---|---|
| G9 retrieval-mode switch, API field, runner kind `retrieval-modes`. **This reverses ratified decision-16** ("E is not built in this project", `docs/agent-runs/phase-15/decision-16-experiment-e-limitation.md:16`), so the human must first revisit that decision | rag-engineer, service-engineer, infra-engineer | R2 |
| A new pre-registered question set `e0-questions-v2` whose subjects are chosen by a rule fixed before the run (not by peeking at which names resolve) | experiment-engineer, with code-reviewer | R3 |

The decision-21 planner fix and any identity-threshold change are production changes for their owners. They are not
evaluation tuning, and they would make the results incomparable with r1.

| Item | What it adds | Incremental cost (estimate, UNVERIFIED) |
|---|---|---|
| R0 environment, images, raw zone, 10K pipeline | prerequisite. Also a reproducibility check: re-run p15-10k-07's configuration at `0825c30` and compare run IDs and export sha256s with the committed `SHA256SUMS` | pipeline about USD 2.4-4.4 per attempt (work order 14 figure); Voyage re-embedding (small, UNVERIFIED); standing environment about USD 11/day with Neptune db.r8g.large (USD 6.62/day for the r8g.large alone, plus about USD 3.8/day base and about USD 0.6/day query-worker, Phase 15 records) |
| R1 e0 r2 (same questions) | run-to-run variability of fused retrieval and answers | about USD 0.4 Bedrock |
| R2 graph-only, vector-only, fused on one question set | the spec's three-way comparison | about USD 1.2 Bedrock (3 x 0.4); needs G9 and the decision-16 reversal |
| R3 e0-questions-v2 | real-data edge and path validity | about USD 0.4-0.6 Bedrock |
| R4 D-scaling r2, D-load r2 | run-to-run variability of latency and scaling delay | about USD 1.42 + 0.38 Bedrock, under USD 0.05 Fargate |
| R5 F r2 | second recovery episode | under USD 0.01 |
| R6 live deployment-from-approved-plan | reproducibility item 3 | part of R0 |

**Cost (UNVERIFIED; planning estimates from Phase 15 records, not quotes):**
- If R0 succeeds the first time, a 2-3 day window is about USD 30-45: the standing environment about USD 22-33,
  the pipeline USD 2.4-4.4, Bedrock about USD 4, and Voyage and egress small.
- Each extra pipeline attempt adds about USD 2.4-4.4, and each extra day adds about USD 11. Example: with two
  extra attempts and two extra days, the total is about USD 57-76.
- Without G9 (R2 dropped), the window and cost are about the same, because the standing environment dominates.
- The engineering cost of G9 is several phases of agent work and review.
- The human should check the billing console before deciding.

**If the human chooses it anyway:** R0 + R3 + R1 close two spec gaps (real-data edge and path validity, and
run-to-run variability) without touching decision-16. R2 adds the three-way comparison only if the human first
reverses decision-16. R4 and R5 add variability only.

## 13. Checks run in this step

- `python3 -I -W error::ResourceWarning experiments/tools/test_derive.py`: `Ran 61 tests ... OK`.
- `python3 -I -W error::ResourceWarning experiments/tools/test_build_labels.py`: `Ran 10 tests ... OK`.
- `sha256sum -c` of the human's scratch export against `experiments/e0-fused-retrieval/inputs/SHA256SUMS`: 10 of 10
  OK.
- `git show <commit>:experiments/tools/derive.py | sha256sum` for b4ac442, 558745d, d2eaf76, 495e374: equal to the
  generator sha256s recorded in the 7 derived manifests.
- `sbt check` (main tree, HEAD 1fe6f30 plus this untracked plan file), run 1: **FAILED**, exit 1, 889 s.
  - 1 of 224 `services` tests failed: `QueryWorkerSuite` "a last delivery that overruns its whole-job bound is
    settled at once", which obtained `Unacked(job-route-0001, SETTLE_TIME_LIMIT)` where it expected
    `Failed(job-route-0001, TIMEOUT)`, QueryWorkerSuite.scala:450.
  - Every other project passed; `markTestRun` did not run.
  - The suite alone (`sbt "services/testOnly scholarchain.services.worker.QueryWorkerSuite"`) passed 48 of 48.
  - So the failure looks timing-dependent under full-suite load (owner service-engineer; not changed here).
- `sbt check` run 2 (same tree, nothing changed): **PASSED**, exit 0, 867 s, `services` 224 of 224, `markTestRun`
  touched `.claude/.last-test-run`. Observed outcome: 1 of 2 full runs passed.
- Not run: derive regeneration (refused by the guard, F5); no AWS call; no gated script.

Repair 01 (read-only; no sbt run, because only this plan changed; no AWS call; no gated script):
- `sha256sum` of the local subset's `meta/SHA256SUMS` files. dblp `5d7e86b7...fad75`, crossref `0cd9b455...4a3c`,
  openalex `c027f85f...71ae` and orcid `ecd2ac28...0dd5` are equal to `dataset-manifest.yaml` lines 190, 898, 427
  and 699. `sha256sum dblp-subset-v2-10k.xml` gives `8f58a403...8e5f`, equal to its `SHA256SUMS` entry.
- Read: build.sbt:60-66, 838-843, 910-932, 1008-1022; project/JobProvenance.scala:95-120 (finding 1);
  `scripts/run-experiment.sh:270-320`, `scripts/lib/common.sh:175-200`, `scripts/lib/provenance.sh:75-100`
  (finding 8); derive.py:1218-1225, 1428-1433, 2760-2772, 3055-3082; the e0 v13 summary.md; e0 raw `requests.csv`
  (Read tool; finding 6); labeling-instructions.md:90-110; experiments/README.md:1535-1560; phase-15 agent-report-140
  and review-reports 40 and 41; the phase-06, 09, 11, 14 and 15 review reports cited in 3.3 and 5.3; decision-16;
  the eight p15-10k pipeline run manifests (`status`).
- Two guard refusals, not retried (F5 items 4 and 5).

## 14. Repair 01 changes (review-report-01)

| # | Finding | Change |
|---|---|---|
| 1 | `git archive` clean build fails by method | Section 8 and the summary use an independent `git clone --no-hardlinks` checked out at the commit, with git recorded as a build input. The cause is cited (build.sbt:66, 1012-1019; JobProvenance.scala:105-112) |
| 2 | Local dblp subset exists | Verified (section 13). The raw-source audit is reclassified OFFLINE against the local subset, pinned by checksum (3.1, 3.2, 3.4). Added to custody D3 and F4. D7 is no longer a human task. R0 reuses the local raw-zone tree |
| 3 | Degenerate bootstrap intervals | New interval rules in section 1: Wilson and Clopper-Pearson for proportions, bootstrap only for continuous means with n >= 10, n < 10 descriptive. Applied in 2.3, 4.1 (new column), 5.1, 5.2, 5.4 (kappa dropped) and 6.3 (the i.i.d. conflict and the scale-out split stated) |
| 4 | Recall@K shown as measured | Summary row: not measured in aggregate; set recall reported instead. agent-report-01:69 is the orchestrator's archive and is not edited here |
| 5 | pathCorrect presented as path validity | 5.1, 5.1 table, 5.5 and the summary: real-data path validity n = 0; pathCorrect is driven by abstention |
| 6 | Biased e0 latency | 6.1, 6.3 and F6: the dropped rows are fast abstentions; both p50 bounds (3,621 and 4,473 ms) reported |
| 7 | Inaccurate e0 label review chain | 4.1 and section 9 state the exact chain (review-reports 40 and 41, then orchestrator-only verification, agent-report-140) |
| 8 | No approval-record refusals | Section 1: the collector mirrors the runner's approval checks (run-experiment.sh:294-316; common.sh:180-199; provenance.sh:80-95), with `account_id` and `outputs_sha256` dropped for offline runs |
| 9 | ER sample and blocking threats | 2.1, 2.3 and 2.5: per-stratum and 329/202-weighted estimates with a stratified bootstrap; recall stated as conditional on blocking (an upper bound) |
| 10 | Rating sheet reveals the question; rater not blind | 5.4: `questionId` dropped, separate key file, the not-blind threat added, the `ratings/` carve-out for the human to acknowledge (D6) |
| 11 | Redeploy estimate omissions | 12.2: retry risk (6 of 8 Phase 15 10K runs FAILED; 7 of 27 deployments), ECR images and raw-zone re-upload in R0, and the decision-16 reversal flagged for R2. The recommendation no longer includes R2 by default |
| 12 | Uncited "earlier phase reviews" | 3.3, 5.3 and section 9 cite the reviews, including the phase-09 caveat that fixture groundedness is tautological and the phase-06 non-discriminating k-core test |

Also: sections 0, 11 and 12 rewritten in plain language, with the orchestrator's proposed defaults marked as not
yet confirmed. No finding is disputed.

## 15. Repair 02 changes (review-report-02, folded in by work order 02)

- **Repair 02 change 1 (finding 1, D-scaling primary interval):** section 6.3 now makes the before/after split the
  primary result. The segment boundaries come from the run's own DesiredTaskCount and RunningTaskCount series (T1, T2),
  with a transition segment between them. A moving-block bootstrap runs inside each segment with n >= 30 and is
  labelled "assumes stationarity within the segment". The whole-run block bootstrap is secondary and labelled
  "assumption not satisfied". Implemented in `experiments/tools/perf_tables.py`.
- **Repair 02 change 2 (finding 2, ER cluster rule and census stratum):** section 2.3 now pre-registers the cluster
  unit (the pair's `workId`, which is unique within the same-work stratum by definition) and holds the census stratum
  (28 non-obvious items) fixed in every resample, so it adds no variance and needs no cluster rule. Implemented in
  `experiments/tools/er_gold_derive.py`.

**Work order 02 implementation notes (tools built, nothing run).**
- Collector `experiments/tools/offline_run.py` (shared helpers `p16common.py`). It also binds the approval record's
  file name to the run ID (`experiment-approval-<run_id>.md`), which is stricter than the cloud runner.
- Manifests: `p16-repro-regen`, `p16-er-gold`, `p16-graph-integrity`, `p16-spark-known-graphs`, `p16-rag-benchmark`,
  `p16-answer-audit` (with `retrieval_tables.py`), `p16-perf-tables`, `p16-factory-evidence`, `p16-clean-build` and
  `p16-deploy-records`. `p16-answer-rating` exists only as `manifest.template.json` until D6 is decided and the sheet
  and ratings exist.
- `test_inventory.py` (3.3) is named `owner_test_tables.py`, so that every `test_*.py` file is a self-test. The
  performance derivations are `perf_tables.py`; derive.py v13 is unchanged.
- The bounded-pipeline replay (section 8) stays with deploy-engineer and is not scripted here.

The decisions recorded since repair 01 (decision-01: offline only with the defaults; decision-02: the decision-18
correction note) do not change the plan's text above. Section 11 still lists the original proposals; decision-01
confirms D1, D2, D4, D5, D7 and D9, and D3, D6 and D8 remain open.

### Repair 03 changes (review-report-03 findings 1-9, routed by repair-02; tools only, nothing has run)

- **Repair 03 change 1 (finding 1, hook-block counts; superseded by repair 04 change 1):** `factory_metrics.py` is
  now `factory-metrics-v2`. Block
  events cannot be counted honestly from text: one line can report several events ("Three Bash calls were refused"),
  several lines can describe one event, and disclosures worded without a guard or hook name are missed. So no event
  count is reported. `hook_blocks_disclosed.csv` gives, per phase: (a) **first-person disclosure lines**, from agent,
  review and test reports only, matched by a pre-registered phrase list (a guard or hook named on the line; a
  past-tense refusal or block such as "was/were refused", "the guard refused", "refused by the guard", "<number>
  ... refusals"; and none of the design-discussion phrases: a numbered review finding, a `guard-*.sh:<line>` citation,
  over-block, fail-open, regression or test case, test-hooks, "would/should/must be refused"); (b) **reports with at
  least one disclosure line**, a lower bound on the agent runs that hit a hook block only under the stated assumption
  that every matched line is a true first-person disclosure, which the human or code-reviewer checks on the seeded
  `disclosure_check_sample.csv` (up to 20 lines); (c) **guard mention lines**, labelled as mentions, not events, and
  neither a lower nor an upper bound. The old "lower bound from disclosures" label is gone. A self-test pins the phrase
  lists, including design-discussion lines that must not count.
- **Repair 03 change 2 (finding 2, rating key inside the repository):** the repository probe walks up to the nearest
  existing ancestor directory and also checks the known repository root, so `--key-dir <repo>/new1/new2` is refused.
  Shared with change 6 (`p16common.enclosing_repos`, `check_out_dir(..., allowed=())`). Tested with a nested,
  not-yet-existing directory.
- **Repair 03 change 3 (finding 3, abstention reasons):** `answer_audit.py` is now `answer-audit-v2`. The mapping is
  pre-registered from the source vocabulary, not from the answers. The primary reason is the first issue whose code is
  an abstention-reason-v1 code (rag `AbstentionReason.values`, `Abstention.scala:28-61`; every abstaining run carries
  exactly one), else the first issue. Groups: IDENTITY_UNRESOLVED identity; PLAN_REFUSED and UNPARSED_RESEARCHER_NAME
  unsupported plan or window; NO_EVIDENCE not found; DEADLINE_EXCEEDED, CONTEXT_BUDGET_EXCEEDED, OUTPUT_TRUNCATED,
  OUTPUT_BUDGET_EXCEEDED, OUTPUT_INVALID, MODEL_TRANSIENT and MODEL_PERMANENT synthesis failure; MODEL_ABSTAINED model
  abstained (new group); NO_VERIFIED_CLAIM and VERIFICATION_FAILED claim verification (new group). Context codes that
  sit next to the abstention issue are grouped but never primary while an abstention-reason code is present:
  OUTPUT_VIOLATIONS synthesis failure; NO_RANKING, NO_METRIC_RECORD, EDGE_MISSING and NOT_FOUND not found; SEMANTIC_*
  semantic retrieval (made exact by repair 04 change 4); the storage error codes (INVALID_REQUEST, ACCESS_DENIED, LIMIT_EXCEEDED, TIMEOUT, THROTTLED,
  TRANSIENT, CORRUPT, CONDITION_FAILED, CONFLICT) store error. A prefix fallback covers an older vocabulary; any code
  still unmapped is "other", and `summary.md` lists each such code with its questions.
- **Repair 03 change 4 (finding 4, vacuous agreement):** a VERIFIED claim for which no researcher ID was checked and no
  number was matched against a metric value (only window years, rank tokens or no number) is NOT_AUDITABLE, not
  AGREES, so it is in neither the audit-agreement nor the independent-contradiction denominator.
- **Repair 03 change 5a (finding 5.1, pathCorrect):** implemented. `answer_audit.py` writes `path_correct.csv` (per
  question: v13 pathCorrect, abstained, GRAPH_PATH items read, path facts validated, and the reading "True only because
  no GRAPH_PATH item was served; no path was checked") and the row "pathCorrect (v13), an abstention-driven score, not
  path validity" with the count of path facts validated. The input is derive v13's `questions.csv`, already pinned in
  `p16-answer-audit`.
- **Repair 03 change 5b (finding 5.2, sourceRecordIds consistent with the node ID):** implemented as a new check in
  `graph_checks.py` (`graph-checks-v2`), "sampled graph-nodes: sourceRecordIds consistent with the node ID", over the
  seeded node sample. Rules, from the core ID formulas: an AuthorMention ID must parse as
  `mention:<source>:<sourceRecordId>#<position>`, with that sourceRecordId in `sourceRecordIds` and that source in
  `sources` (core `AuthorMentionId`, `Bibliographic.scala:63-65`, `Provenance.checkOwnSource`); a `dblp:<key>` Work
  names `<key>` or `dblp:<key>`; an `openalex:<W id>` Work names `<W id>`, `openalex:<W id>` or
  `https://openalex.org/<W id>`. Not covered, and counted in the check's detail: `doi:`, `omid:` and `sc-work:` Works,
  Researchers and other derived node types. Whether the Work form `<key>` or `dblp:<key>` is the one the export uses is
  not verified against the real export (both are accepted).
- **Repair 03 change 5c (finding 5.3, scratch path recorded):** implemented. The run record gains `inputRoots`: for
  each off-repository root read, its absolute path with the home directory written `~`, and whether it came from its
  environment variable or the default.
- **Repair 03 change 6 (finding 6, output guard):** `check_out_dir` also refuses any `ratings` or `.git` path component
  and, inside a repository (found as in change 2, also for paths that do not exist yet), `docs/**` and every path not
  under `experiments/p16-evaluation/derived/`, so the committed derived directories of other experiments are refused.
  The rating sheet is allowed only under `experiments/p16-answer-rating/` (outside `ratings/`).
- **Repair 03 change 7 (finding 7, missing tests):** added self-tests for the clean-build kind on a synthetic
  repository with the sbt launcher replaced by a Python stub (success, and a kept FAILED run; sbt is never started), the
  test-capture success path, an approval record modified after its commit (unstaged and staged), a committed symbolic
  link as the record, the string form `<sourceType>/<snapshot>` of provenance `sources`, the nested key directory, the
  output-guard repository paths, the recorded input roots and the temporary-directory cleanup.
- **Repair 03 change 8 (finding 8, approval names and manual reading):** `plan-aproval-2.md` (a misspelling) is
  classified by the file-name rule, which now accepts `plan-aproval`. An approval-named file that matches no name rule
  is classified by its first approval key line (`plan_sha256` plan; `pipeline_run_approved: true` pipeline;
  `experiment_run_approved: true` experiment; `neptune_load_only_approved: true` Neptune load-only, a new column), so
  `neptune-load-only-approval-p15-10k-06-diag-01.md` counts as a Neptune load-only approval; each such file carries a
  parse warning. Every file with a parse warning is listed in `manual_reading.csv` and `summary.md`, and the
  `reports_by_agent.csv` reliability cell states how many agent reports need manual reading.
- **Repair 03 change 9 (finding 9, temporary directories):** `p16testkit.tmpdir()` registers every directory it makes,
  and `cleanup()` (registered with `atexit`) removes them when the test process exits. The 492 stale
  `/tmp/p16-selftest-*` directories from earlier runs were deleted.

### Repair 04 changes (review-report-04 findings A-D, routed by repair-03; tools only, nothing has run)

- **Repair 04 change 1 (finding A, major; phrase lists count negations):** `factory_metrics.py` is now
  `factory-metrics-v3`. Judgement: a phrase list over 16 phases of free text cannot be shown to have no false
  positives, and a lower bound needs none; a seeded 20-line sample cannot show it either. So `reports_with_disclosure`
  and `disclosure_check_sample.csv` are dropped, and no count derived from the phrase lists is called a lower or an
  upper bound. Matched lines are **candidates for the human to read**, never counted disclosures. Pre-registered before
  any run: (a) a word-bounded context, the word guard or hook (`\b(?:guard|hook)s?\b`, so "guarded" does not match);
  (b) event phrases matched only after double-quoted spans (straight or curly) are removed, so a quoted phrase list or
  quoted sentence is not an event; backtick spans are kept because they hold the commands; `refused by the guard` is
  word-bounded too; a count word is never 0 or zero; (c) design discussion, extended with lettered findings ("A. major"),
  more conditionals ("can/could/may/might be refused", "will block") and the present-tense passive "is/are refused by";
  (d) negation exclusions over the whole line: "no <guard|hook> ... blocked|refused", "no <thing> was refused",
  "refused|blocked none|nothing|no|zero|0", "none of ... were refused", "not|never refused", "did not|never block",
  "0|zero|no ... refusals", "refusals: none", "without any refusal". A line with a negation is excluded even if it also
  discloses an event (a known recall loss); the lines excluded by the design and negation lists are counted per phase.
  Outputs: `hook_block_candidates.csv` (replaces `hook_blocks_disclosed.csv`) and `disclosure_candidates.csv`, which
  lists every candidate line (path, line, phase, kind, classes, hooks named, text) with empty columns for the human's
  reading. Self-tests: the six real lines from review-report-04 (verbatim; five are classified as negations, and
  "guarded" gives no context) and its three quoted phrase-list lines must not be candidates; further negations, the
  word-bounded context and the synthetic tree are pinned. Changing these lists after a run would be fitting; any change
  needs a new tool version and a new run ID.
- **Repair 04 change 2 (finding B, per-guard split and failing sbt check):** each candidate line records the hooks it
  names (guard-ownership, guard-dangerous, the Stop hook through "Stop hook", "SubagentStop hook" or verify-tests-ran);
  `hook_block_candidates.csv` has a column per hook plus "none specifically" (the columns can overlap) and
  `guard_ownership_mention_lines`. A failing-`sbt check` candidate is a line in an agent, review or test report naming
  sbt check (backticks ignored) with a failure phrase outside double quotes (fail, failed, fails, failing, failure(s),
  exit <non-zero>, did not pass), no failure negation ("Failed 0", "0 failed", "no failures", "without failures",
  "not|never ... fail") and no conditional ("can/would fail"). The two section 7.2 rows now describe exactly these
  outputs.
- **Repair 04 change 3 (finding C, sbt and java in the self-tests):** `test_offline_run.py` replaces offline_run's
  version probe (`tool_versions`) with a stub, and wraps offline_run's subprocess module so that a command whose first
  word is named sbt or java fails the test before the process starts. New tests check that the wrapper refuses both,
  that the real probe would be stopped, and that the sbt-kind runs record the stub's versions. The repair 03 change 7
  claim "sbt is never started" now holds for java as well, and is enforced.
- **Repair 04 change 4 (finding D, SEMANTIC_ codes):** `answer_audit.py` is now `answer-audit-v3`. The six SEMANTIC_
  codes of the rag source are mapped exactly to "semantic retrieval": SEMANTIC_UNAVAILABLE, SEMANTIC_TEXT_UNRESOLVED,
  SEMANTIC_METADATA_MALFORMED, SEMANTIC_HIT_EXCLUDED (Evidence.scala:104), SEMANTIC_CONTEXT_TRUNCATED (Evidence.scala:123)
  and SEMANTIC_DISABLED (CollaborationWorkflow.scala:420). A `^SEMANTIC_` prefix rule maps any other SEMANTIC_ code to
  the same group. They remain context codes, never primary while an abstention-reason code is present. Tested.
- **Manifests:** the notes of `p16-factory-evidence` and `p16-answer-audit` name the new tool versions and "repair
  04", so their sha256 values changed; no other manifest changed.

### Repair 05 changes (review-report-05 minor findings 1-2; PLAN.md wording only, nothing has run)

- **Repair 05 change 1 (finding 1, section 0 bound wording):** the section 0 row for group 6 "ownership violations
  caught, hooks that prevented unsafe actions" now reads "OFFLINE candidate lines for human reading (no bound)" instead
  of "OFFLINE lower bound only", matching repair 04 change 1 and the two section 7.2 rows.
- **Repair 05 change 2 (finding 2, hook regression case count):** the section 7.2 row "Tests or hooks that prevented an
  unsafe action" no longer names a synthetic hook regression case count, because no Phase 16 tool or manifest produces
  that count. The row now lists only outputs that `factory_metrics.py` writes. No tool, manifest or run changed.

### Repair 07 changes (2026-11-28; end-of-phase tooling fix, derive scripts only, no new run)

- **Repair 07 note on section 7.2 (first-pass acceptance row):** the pre-registered sentence "**Medium** for phases
  14-15 (explicit work-order files)" is kept as written. Since repair 06 (factory-metrics-v4), the output label
  `FIRST_PASS_LABEL` in `first_pass_proxy.csv` says "medium for phases 14-16", because phase 16 also has explicit
  work-order files. The label covers phases 14-16 from repair 06 on; the section 7.2 sentence is not rewritten.

## Appendix A. Input inventory (sha256)

| Input | sha256 |
|---|---|
| `experiments/e0-fused-retrieval/questions.json` | `1aa548d99d3b307215fdd2834ce157acc207cd0d9e049fc69eeb98b6a9d0cc60` |
| `experiments/e0-fused-retrieval/labels.json` | `560b11c4ce62c72338586544083e1276c99ee0729552517a83c0d0cdad22a42a` |
| `experiments/e0-fused-retrieval/manifest.json` | `cd28d47d2a5c29412d6c80dee7ec7d2af1f397430262658bf0ff4336e0b4f858` |
| e0 raw `run-record.json` | `98e4d428b4b86fd6bc3bc292389e3da95c577fc6e4c08367a617630142de00b5` |
| A raw `run-record.json` | `ffa4e581c1492daa920a7a64d7735b9817158465e1c01b3ab30590c37fcbc373` |
| A raw `spark-run-report.json` | `770c0cf178d700ec67db66d6e2406d49bdabcbbd58eb3f9f3c0d157c6f37a6ae` |
| C r1 raw `run-record.json` | `586c70cac0ca59b9540ce79ceaa06eaae98449925a864b4b6329c90bdab971c7` |
| C r2 raw `run-record.json` | `0049bd2034acc7935459eccd6f1319ed2c9bd0da278b227cff30a2a791f25337` |
| D-load raw `run-record.json` | `07ff9511076f30c37190112cc15d412ac55920bd3f5ffbe04d0e06e49ce439b1` |
| D-scaling raw `run-record.json` | `b41cc4dc2d927985e37437459f9cb008885afc174e3f769fde81056c358adc85` |
| F raw `run-record.json` | `1bbbc4279c7317899579d851383acb262f63ddd73531eea794dfccc7a208d169` |
| extract manifest `source.sha256sumsSha256` | `55f31252a1b5fde553bf8184217d1c0eb4187bbb42a4b00d8b8390f8a8551aa0` |
| export `_manifest.json` | `464cf71fda780aba5cd6b9f71a6c014eff5f77e6844d3369936059437cf0630c` |
| ER gold labels `DC-2026-10-26.jsonl` | `06c901f18cb2c1e53fd0448fe885d3da2eabbc3c784c28c1dbb8531aae415b91` |
| ER queue `review-queue-er-gold-v1.jsonl` | `7925eb13fcb0dbaabc3b0d9171677fff427ffad5d99f85c18f2e5e8e9bd37dac` |
| rag `benchmark-queries-v1.json` | `90df242d3a1cec6aba5e1af276b7423484b5cc2ef7e5a34ee88b0cefa90aa152` |
| `experiments/tools/derive.py` (v13) | `4092c7b380dd97b8a83caf188d642a09edde8bfbfca01907171c17daa6df2fde` |
| `experiments/tools/build_labels.py` | `5ea47d467719e6af84bcc8535ebc39cce647900cb464662a1fcbfaf761bda713` |
| `experiments/tools/extract_inputs.py` | `ba59bea7a25273b50f89ef606244d4f04a0a940b470fc5d3cff6a4b01a60191f` |
| off-repo `subset-v2/upload/dblp/snapshot_date=2026-10-03/subset-v2-10k/dblp-subset-v2-10k.xml` (repair 01) | `8f58a4032003c3d4b23a112cf748dbec8d7ce0c9cc60dae7c4d1f827e5b28e5f` |
| off-repo dblp 10K `meta/SHA256SUMS` (= `dataset-manifest.yaml:190`) | `5d7e86b7afaa72734c498eb69d26b9d3aeb438207fde42dd28e3b2f4383fad75` |
| off-repo crossref 10K `meta/SHA256SUMS` (= line 898) | `0cd9b4559e2330167c8ea5c8c020ae419eacc6874ab2e50d0cb40da7f2084a3c` |
| off-repo openalex 10K `meta/SHA256SUMS` (= line 427) | `c027f85fdd5ec972124fa635f7e997a8bdeed0868b1caacca52b5509fc0071ae` |
| off-repo orcid 10K `meta/SHA256SUMS` (= line 699; not read by the plan's runs) | `ecd2ac282a74668dce73f3a5ab416f2efb5b40c42f82c162e462ee99f89b0dd5` |
