# Phase 15 gate summary for commit C2: the 10K and 50K inputs (assembled by the orchestrator, 2026-11-22)

This is not the human gate record. The human architect writes `human-gate.md` and `commit.txt`. C1' is committed as 5c60817. Nothing after it has been committed, planned on the S3 backend, applied, deployed, downloaded, uploaded or run in the cloud.

## Where Phase 15 stands

| Stage | What | Status |
|---|---|---|
| C1' | Neptune on, ECS autoscaling, experiment-operator role, runner, limiter, manifests (gate-summary.md) | Committed, 5c60817 |
| C2 | Tooling and code for the 10K and 50K inputs (this summary) | **Ready for your review**: every review approved; final check 12/12 |
| Download | Laptop run of the datasets/README.md "subset-v2 runbook", with the venue-list stop | After C2 (human) |
| C3 | Returned provenance (datasets/subsets/subset-v2/), manifest update (dataset-engineer), retrieval dates filled and 10k selected (infra-engineer) | After the download |
| Deploy 1 | S3-backend plan at C3, plan approval record, /deploy | After C3 |
| Runs | 10K pipeline run (`neptune_load: true`), then A, C, cycle 2, F, D; go/no-go for 50K (option a); deploy 2 and the 50K run for B | Per-run approval records |

## What C2 contains

| Area | Owner | Orders | Reports | Reviews |
|---|---|---|---|---|
| Embedding selection embedding-selection-v1 (up to 10,000 real vectors, no padding); render-path index fix; work summaries retrievable (semantic-query-plan-v2, context-selection-v2); `--max-export-records` | rag-engineer | WO-07, WO-12 | 19, 24 | 07a APPROVE |
| H-1 CombineWholeFileInputFormat (bounded ORCID splits, file pin, byte-identical output) | hadoop-engineer | WO-08 | 20 | 07a APPROVE |
| Neptune planner and CSV memory fixes; bounded write concurrency (8) for MetricsLoad and NameIndexLoad; fatal-error propagation | storage-engineer | WO-09, repair-05 | 21, 27 | 07a APPROVE; 08 APPROVE |
| ER memory 4.5x lower, 2 GiB limits removed, er-memory-preflight-v1; byte-identical output including malformed UTF-16 | entity-resolution-engineer | WO-10, repair-05 | 22, 30 | 07a APPROVE; 08 APPROVE |
| subset-v2 acquisition tooling (dblp count/extract, bulk Crossref/OpenAlex, ORCID 2026 file extract with orcid-redact-v1, collect-orcid-ids, filter 50K→10K, upload-set without a write path, provenance return set, dirty-tree preflight, validate-return cross-checks); manifest; runbook | dataset-engineer | WO-05, WO-06, WO-11, repair-05, review-08 and -09 fixes | 16, 18, 23, 28, 32, 33 | 07b REQUEST_CHANGES; 08, 09, 10 APPROVE |
| Input files samples/10k/50k with `pipeline_input` and fail-closed date guards; OpenCitations dropped; maxRecords 1,000,000; partitions 6/3/6/6/6; embedding timeouts; selection and export flags; 8192 MiB tasks; ER `-Xmx` per input with stage-record preflight lines; dblp split 32 MiB; docs | infra-engineer | WO-13, repair-05 | 26, 31, 34 | 07b; 08 APPROVE |
| Manifests A (10K), B (50K, go/no-go), C (about 9,250 units), D/F (10K data); derive.py v8 with the burst projection | experiment-engineer | WO-14, repair-05 | 25, 29 | 07b; 08 APPROVE |

## Evidence

- **Final `./scripts/check.sh`:** 12/12 PASS at `target/check/20261123T030712Z-5c6081785bc1` (agent-report-34). No file changed during the run: tracked diff hash 0c14b6e2…, untracked-content hash 45ac0e9a….
- **Local-backend review plan** (empty state, not deployable): add=343, change=0, destroy=0, replace=0; 0 stateful deletions or replacements; 34 IAM creates (no IAM file changed); checksum sha256:03e82a5a…. checkov earlier in WO-13: 770 passed, 0 failed.
- **Gold set** (agent-report-22): er-policy-v2, P 1.0, R 0.9497, F1 0.9742, identical with and without citations.
- **Offline benchmark** (agent-report-24): claim support 97.5%, abstention 100% correct, expected semantic documents 27/27.

## Human decisions recorded

- decision-06: run the experiments on a larger dataset.
- decision-07: the 10K and 50K inputs with ORCID; instructor approval of the reduced scale; DOI-driven subsets; a target of about 10,000 vectors.
- decision-08, which covers the rest:
  - the ORCID 2026 bulk file, with redaction;
  - the embedding timeouts in deploy 1;
  - OpenCitations dropped;
  - a vector target of 9,000-9,500, with 10,000 as the hard bound, on both runs;
  - partitions 6/3/6/6/6 on both;
  - at most 2 parallel agents;
  - option (a) for 50K ER;
  - abstracts dropped by default;
  - approval of the 8192 MiB scale change and of the input-selection design;
  - the enqueue timeout to be checked on the 10K run.

## Accepted residuals and follow-ups

- **Estimates:** every count, time and cost estimate is UNVERIFIED until the 10K run. The 900 s enqueue bound is an estimate, so read the 10K EmbedEnqueue duration first. The worst-case stage sum with Neptune leaves 1 minute of headroom under the project's 720-minute bound.
- **50K ER:** at the high end it does not fit an m5.xlarge. Option (a) decides from the 10K counters (derive v8 BURST PRECONDITION); the fallback is a larger primary node as a separate approval. Spark timings would then carry the driver caveat.
- **Untested at scale:** the 57 GB ORCID streaming pass has been tested only on synthetic tar files.
- **OpenAlex request limit:** `fetch-openalex.sh` cannot raise `--max-requests`. It fails closed above 150,000 entity keys (the estimate is 70-125k).
- **Interrupt path:** if the calling thread is interrupted, BoundedParallel can return None (review-08 RISK). No code interrupts the loader.
- **Pending human labels:** 5 AMBIGUOUS gold labels from Phase 05: cand-0d874862, cand-3d4e6ec5, cand-42d2e367, cand-9fb2ef3e, cand-dff0e016.
- **Still open from C1':** E stays blocked; G3 is justified rather than built; the "(now 10)" note.

## Your next steps, in order

1. **Commit C2.** Review the diff with `git status` and `git diff`. It covers datasets/**, infra/**, scripts/**, modules/{hadoop,entity-resolution,storage,rag}/** and experiments/**, plus docs/agent-runs/phase-15/** as evidence. Leave nothing untracked inside the repository: the dataset preflight refuses a dirty tree.
2. **Run the laptop download** from a clean checkout at C2, following datasets/README.md "subset-v2 runbook":
   - `SCHOLARCHAIN_DATASET_CACHE` and the workdir `$W` go on the WSL filesystem, outside the repository;
   - stop after the count pass and approve V10, V50 and the years;
   - save the venue lists under `$W`.
3. **Upload** with the printed `aws s3 cp` commands (`--dryrun` first) under the deployment profile, then run `upload-set.sh --check --execute`.
4. **Return** `$W/return/subset-v2/` as `datasets/subsets/subset-v2/`. dataset-engineer then validates it and updates the manifest, and infra-engineer fills the retrieval dates and switches to `10k`. Commit that as C3.
5. Restart Claude Code with the deployment profile, then: S3-backend plan, plan-approval record, /deploy.
