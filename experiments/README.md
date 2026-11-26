# ScholarChain experiments (Phase 15)

Owner: experiment-engineer.

**Current status (work order 118, 2026-11-26).** Committed runs: A `a-p15-10k-07-r1` SUCCEEDED (d2eaf76); C
`c-p15-10k-05-r1` FAILED (558745d) and `c-p15-10k-05-r2` SUCCEEDED (a0a1ea7); F `f-p15-10k-07-r1` SUCCEEDED (dd278e8);
`d-query-load-p15-10k-07-r1` SUCCEEDED (5e75148); `d-query-scaling-p15-10k-07-r1` SUCCEEDED (8cd84c0). New in work
order 118: experiment **`e0-fused-retrieval`** (kind `query-set`, decision-20; see "e0-fused-retrieval (work order 118)"),
its tools (`build_labels.py`, `extract_inputs.py`, `inputs_provenance.py`) and **derive.py v13** (see "derive.py v13").
The human's ground-truth export is committed (d21424e); the e0 extract, questions, labels and manifest are drafted
and reviewed (review-reports 40 and 41), not yet approved or run. B and b0 have not run; E stays blocked
(G9). Each run still needs its own approval record. The status paragraph below is the work order 86 history, kept
as written; its sentence "no experiment has run" was true then and is superseded by this paragraph.

History: **work order 86 draft, README corrected by work order 89** (review-report-30's
four minor findings; no manifest changed) (A, C, D and F refreshed for the current 10K system:
Voyage voyage-4-lite embeddings, Neptune scholarchain-course-graph-g2 loaded by p15-10k-07, deploy 12; derive.py v10;
see "Current system and readiness (work order 86)", which supersedes the work order 14 text wherever they differ), on
top of the **work order 14 draft** (the 10K and 50K inputs, decision-06, decision-07,
decision-08: A, C, D and F on the 10K run and its services, B unblocked on the 50K run behind the option (a)
go/no-go, derive.py v8; see "10K and 50K inputs (work order 14)"), on top of step 1f (step 1e: experiment D redesigned for the Haiku quota of 10
requests per minute, decision-04, and derive.py v6 for review-report-03 N2; step 1f: the D call bound restated as
first attempts plus retries for review-report-05 finding 1, and derive.py v7), on top of step 1d and repair 02 (infra-engineer's repair 01,
`docs/agent-runs/phase-15/agent-report-04.md`; derive.py v5 for review-report-02 M2 and M3). Nothing here is approved, and no experiment has run. The human architect reviews and commits the manifests, then approves each run separately
with an experiment approval record (`scripts/run-experiment.sh`).

## Layout

| Path | Content |
|---|---|
| `<id>/manifest.json` | Experiment manifest (`scholarchain-experiment-manifest-v1`, schema in `scripts/lib/experiment.sh`). The enforced rule (`scripts/lib/experiment.sh` lines 113-116): `notes` is text of at most 2,000 characters with no backquote, `$(` or backslash, and no string anywhere in the manifest contains a URL (`://`). Notes may name repository paths and the derive command as documentation. The runner never executes notes text; only the bounded parameters drive a run |
| `<id>/raw/<run_id>/` | Raw results written by `scripts/run-experiment.sh`. Immutable: never edited, deleted or re-derived in place. A FAILED run is kept |
| `<id>/derived/<run_id>/` | Tables (CSV, JSON), plots (SVG) and `summary.md`, regenerated from `raw/` only by `tools/derive.py` |
| `tools/derive.py` | Derivation, standard library only (generator `scholarchain-experiment-derive-v13`). Checks every raw file against the sha256 in `run-record.json` before reading it. Refuses an output directory that resolves (realpath) inside any `experiments/<id>/raw/` tree, of this or any other experiment. Output is byte-identical on a re-run. See "derive.py v4" to "derive.py v13" below. Kind `query-set` also reads `experiments/<id>/labels.json` (`--labels`) |
| `tools/test_derive.py` | Self-test on synthetic raw directories built in a temporary directory |
| `tools/extract_inputs.py` | (work order 118) Deterministic extract of the human-exported ground truth for e0: verifies every part file against `inputs/SHA256SUMS` and the export's `_manifest.json`, keeps the fields `build_labels.py` reads with researcher IDs interned (`researchers.jsonl.gz`), drops coauthor edge IDs after checking every one against the core CoauthorEdgeId formula, writes `inputs/extract/` (`e0-extract-v2`) with record counts, compressed and uncompressed sha256s |
| `tools/build_labels.py` | (work order 118) Builds e0's `questions.json` and `labels.json` from the extract (seeded, pre-registered rules; `--check` rebuilds and compares byte for byte) |
| `tools/inputs_provenance.py` | (work order 118) Writes `inputs/provenance.json` for the human after the read-only download (no AWS call) |
| `tools/test_build_labels.py` | Self-test of the three e0 tools on a synthetic world in a temporary directory |
| `<id>/inputs/` | (e0 only) The human's ground-truth export: `_manifest.json`, `SHA256SUMS`, `s3-head-objects.tsv`, `provenance.json`, the datasets (in-repo case) and `extract/` |

```text
python3 -I -W error::ResourceWarning experiments/tools/test_derive.py         # self-test (no AWS)
python3 -I -W error::ResourceWarning experiments/tools/test_build_labels.py   # self-test of the e0 tools (no AWS)
python3 -I experiments/tools/derive.py experiments/<id>/raw/<run_id>         # after a run
```

## Manifests

| ID | Kind | Spec | Measures | costBoundUsd | Expected cost | Gate role |
|---|---|---|---|---|---|---|
| `d-query-scaling` | query-load | D (part 2) | on the services bound to p15-10k-07 (deploy 13): 1 client x 120 requests (work order 112; about 9.4 per minute at the measured 6.4 s; at most 10 first attempts in any 60 s, equal to the quota of 10, but only while 10 successive latencies average at least 6.0 s, and r1 had a 6,009 ms sample), then a 25 min tail: query-api scale-out and scale-in | 12.00 (runner formula) | about USD 1.42 Bedrock + under USD 0.05 Fargate | **Essential**: the ECS scale-out and scale-in. Request target 4 is deployed (deploy 13). Its go window is met by d-query-load r1 (level-1 answered p50 6,394 ms, no throttle). **Ran:** `d-query-scaling-p15-10k-07-r1` SUCCEEDED (1 to 2 to 1 tasks, 120 of 120 answered, 0 throttles), committed in 8cd84c0; derived again with v13 in work order 118 (synthesis bound 10, see "derive.py v13") |
| `b0-emr-scaling-sample-07` | pipeline-burst | B supplement | committed run p14-sample-07, which reported a core-node addition | 0.25 (collection) | under USD 0.01 | Backup scale evidence (EMR). Unchanged since work order 14 |
| `a-pipeline-baseline` | pipeline-baseline | A | committed run **p15-10k-07** (SUCCEEDED, `neptune_load: true`, partitions 6/3/6/6/6, ER heap 6 GiB, 10,250 Voyage vectors reused) | 0.25 (collection) | under USD 0.01 (the pipeline run itself about USD 1.0-1.8, agent-report-109) | Spec coverage; its derived `burstProjection` is B's go/no-go. **Ran:** `a-p15-10k-07-r1` SUCCEEDED, committed in d2eaf76 (agent-report-124; derived with v12) |
| `c-embedding-backlog` | embedding-backlog | C | committed run **p15-10k-05** (FAILED at NeptuneLoad after the embedding stages): 10,250 messages, drained by 2 sessions; 60 s data expire about 2026-12-10 | 0.10 (collection) | under USD 0.01 | Spec coverage. **Ran:** `c-p15-10k-05-r1` FAILED (runner list-instance-groups; kept and reported, 558745d) and `c-p15-10k-05-r2` SUCCEEDED (a0a1ea7) |
| `d-query-load` | query-load | D (part 1) | on the services bound to p15-10k-07: levels 1, 2, 4, 8 x 8 requests at fixed capacity, at most 8 first-attempt Haiku calls in any minute (retries can add more) | 3.20 (runner formula) | about USD 0.40 Bedrock | Spec coverage; run it before `d-query-scaling`. **Ran:** `d-query-load-p15-10k-07-r1` SUCCEEDED on deploy 13 (32 of 32 answered, 0 throttles, Bedrock estimate USD 0.378), committed in 5e75148 (agent-report-127) |
| `f-failure-recovery` | failure-recovery | F | on the deployed services (deploy 12 or the rebound deployment): 20 min observation, 15 s polls; poison message, then a query-worker stop | 0.10 | under USD 0.01 | Spec coverage. **Ran:** `f-p15-10k-07-r1` SUCCEEDED (dead-letter queue drained, query-worker recovered in 29 s, upper bound 58 s), committed in dd278e8 |
| `b-pipeline-burst` | pipeline-burst | B | the 50K run (`neptune_load: false`; the same configuration as A except the input globs, the export limit and the ER heap): a 5x input step from A | 0.25 (collection) | under USD 0.01 (the 50K run about USD 3.00-6.60, agent-report-18 section 1; its own approval record, proposed bound USD 6.60) | Scale step A against B. **Unblocked, gated** by the option (a) go/no-go read from A |
| `e-retrieval-modes` | retrieval-modes | E | graph-only, vector-only, fused | 3.00 | none (not runnable) | Blocked (G9) |
| `e0-fused-retrieval` | query-set | E supplement (fused only) | on the services bound to p15-10k-07 (deploy 13): 33 pre-registered questions covering the spec's 11 categories (docs/assignment/scholarchain-spec.md:465), one at a time; retrieval, plan, identity and abstention accuracy against automatic labels from the p15-10k-07 exports (decision-20) | 3.30 (33 x 0.10, runner formula) | about USD 0.5 Bedrock | Spec coverage (benchmark questions, fused retrieval). **Drafted (work order 118):** manifest, questions.json (sha256 1aa548d9...0cc60) and labels.json; offline schema check clean; reviewed (review-reports 40 and 41), not yet approved or run (see "e0-fused-retrieval (work order 118)") |

The collection bounds of A, B and b0 rose from USD 0.10 to USD 0.25 in step 1b. The runner now
downloads MapReduce job history files, at most 50 files of at most 50 MB each
(`SC_JHIST_MAX_FILES`, `SC_JHIST_MAX_BYTES` in `scripts/run-experiment.sh`). The worst case is
2.5 GB of S3 egress to the operator's machine, about USD 0.23 at USD 0.09/GB without the free
allowance. The expected size is a few MB.

## Current system and readiness (work order 86, current)

Work order 86 (`docs/agent-runs/phase-15/work-order-86-experiment.md`) refreshes A, C, D and F for the system as it is
on 2026-11-26. B, b0 and E are out of scope: B waits for the 50K run, and E stays blocked (G9). This section supersedes
the work order 14 sections below wherever they differ. No run is approved, and nothing here was run.

### Facts (from committed evidence)

| Item | Value | Source |
|---|---|---|
| Embedding | Voyage voyage-4-lite, 1024 dimensions, `-v2` indexes; selection target 10,250, hard bound 10,500 (Titan V2 is no longer active) | decision-14; `infra/terraform/environments/course.tfvars` lines 160-163 |
| Deployment | deploy 12: commit 7a29e243, image services:7a29e243, outputs sha256 1a5c22d1...; services 1/1 except graph-api 0/0; query-api autoscaling min 1, max 2, request target 4 | agent-report-107, agent-report-108; `reports/deployments/20261126T035850Z-7a29e243067c/outputs.json` |
| Neptune | scholarchain-course-graph-g2 on db.r8g.large, protected; loaded by p15-10k-07 (graph run run-ae9b974a...): 195,491 nodes, 491,875 relationships. The lock is held, so no further Neptune load without a reset | agent-report-108, agent-report-109 |
| p15-10k-07 | SUCCEEDED, the full source for A: ER heap 6 GiB (not 10), partitions 6/3/6/6/6 (configuration sha256 b5803b33...), enqueued 0 and 0 Voyage calls (refreshed 10,250), so **not** a source for C | its run manifest (sha256 6f7674d2...) and run report |
| p15-10k-05 | session 1 wrote all 10,250 vectors in 1,918 s (1,030 Voyage requests, 0 throttles, 0 dead letters) and exited 9 (messages-in-flight); session 2 drained; the run then FAILED at NeptuneLoad (LOAD_EXPORT_OVER_LIMIT). The only run with a real backlog, so **C's source**; the failure is reported, not hidden | its run manifest (sha256 0886a49c...) and run report |

### Readiness: do the deployed services serve the p15-10k-07 data? (read-only, code and configuration)

**No: D needs a rebind of the services and a redeploy.** Evidence:
- The services are bound to a graph run and an ER run by `servicesRuntime.binding.graphRunId` and `.erRunId`
  (`infra/config/scholarchain-config-course.yaml` lines 365-367), filled from `SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID` and
  `SCHOLARCHAIN_SERVICES_ER_RUN_ID` (`infra/terraform/locals.tf` lines 293-294), which come from `services_graph_run_id`
  and `services_er_run_id` in `course.tfvars` lines 95-96.
- Those values are still the runs of **p14-sample-08** (graph run run-ca9c3d30..., ER run run-19fac4e6...; the
  course.tfvars comment at lines 89-93 says so, and that cycle 2 binds the Neptune-loading run). Deploy 12's outputs
  file carries the same two values.
- p15-10k-07 made graph run run-ae9b974a... and ER run run-5ca9b969....
- What the binding controls, at HEAD (`git diff 7a29e243 HEAD -- modules infra/config` is empty, so the deployed image
  runs this code):
  - the served run's manifest and dataset snapshots: `Composition.binding` reads the RunLedger manifest of `graphRunId`
    (`modules/services/.../runtime/Composition.scala` lines 434-446);
  - metrics and rankings: `GraphAccess.metricRecord` and `ranking` read DynamoDB by `graphRunId` and refuse a record
    of another run (`modules/rag/.../workflow/GraphStages.scala` lines 76-99). D's question is a top-5 ranking, so it
    is answered from p14-sample-08's ranking items today;
  - name resolution: `CollaborationWorkflow.forErRun` loads the name index of the bound ER run,
    `storage.researcherNameIndex(erRunId)` (`modules/rag/.../workflow/CollaborationWorkflow.scala` line 1120), which
    reads the read-only researcher name index of that one ER run under the configured ER policy
    (`modules/storage/.../StorageComponents.scala` line 115).
- What the binding does not control: Neptune reads (`GraphReader`, no run filter; the only graph in g2 is
  p15-10k-07's) and vector reads (filtered on `modelVersion` only, not on the run:
  `SemanticContextBuilder.scala` line 203, `Evidence.scala` line 73). So the -v2 Voyage vectors are already served.
- Result: deploy 12 serves a **mixed** state (p14-sample-08 metrics, rankings and names; the p15-10k-07 graph in
  Neptune; the p15-10k-07 vectors). D measured now would not be "D on the 10K services".

**BLOCKED-ON infra-engineer** (then the human's plan approval and deploy-engineer's deploy): set
`services_graph_run_id = "run-ae9b974a679e96a4e4afe09036355e6c83d30df9c1bc19969ce1e15769559576"` and
`services_er_run_id = "run-5ca9b969db36930b85310ead4aa0a545ed789e46e3357370bda83b2e36e59b6d"` in course.tfvars (and its
comment), plan, approve and deploy. That changes the task definitions' environment, not the image. The graph run's
manifest is in the RunLedger (p15-10k-07 RecordRunManifest CREATED, contentHash sha256:e63c89bb...), so
`Composition.binding` can find it. This is not worked around here.

> **Resolved (work order 118 note).** The rebind above was applied in deploy 13 (aa15999), and A, C and F have since
> run (A r1 d2eaf76, C r2 a0a1ea7, F r1 dd278e8). The analysis below is kept as the work order 86 record.

Not blocked:
- **A** and **C** are collections of committed pipeline runs. They are bound to the outputs file each run used (the
  runner requires it: `scripts/run-experiment.sh` line 269), deploy 12 for A and deploy 8 for C, and do not touch the
  services.
- **F** observes the queues and ECS recovery. Neither depends on the served graph run, so F can run on deploy 12, or
  on the rebound deployment if the human prefers one services state for D and F.

### A on p15-10k-07

- Bound to p15-10k-07, deploy 12's outputs file. Expected (pipeline-run evidence; the collection re-measures from its
  own raw files): execution 04:29:20Z-05:50:35Z; EMR j-02386142XMME8IHXJHAQ (64 normalized instance hours); Hadoop
  15 min 06 s (5 YARN sub-stages), ER 8 min 06 s, Spark 10 min 28 s, NeptuneLoad 13 min 23 s; 139,941 mentions and
  842,092 candidates; preflight `er-memory-preflight-v2 ... maxHeap=6.00 GiB verdict=OK`; export 1,065,082 records;
  78,785 units, 10,250 selected; 195,491 nodes and 491,875 relationships.
- The run manifest's ER stage record carries `erStderr.memoryPreflight` with the v2 line. The stage script now accepts
  any `er-memory-preflight-v<N>` token (`infra/emr/steps/scholarchain-stage.sh` line 543), so the v9 limitation below
  ("a v2 run's stage record has erStderr.memoryPreflight null") no longer applies.
- **burstProjection still works.** It does not use the 10K heap: it applies the current preflight (v2) to 5 x the
  candidates and mentions at the 50K heap of 12 GiB (`er_jvm_max_heap_gib_by_input` 50k is still 12), and compares 5 x
  the five-dataset export total with 2,500,000 (`embedding_max_export_records_by_input` 50k is still 2,500,000). The
  Voyage selection does not enter it (the export total is counted before selection). derive v10 states this in the
  rule and drops the stale "m5.xlarge primary only" wording (since work order 22 a 12 GiB heap needs a larger primary).
- **Expected projection (hand-computed from the run report's counts, not a derived result):** linear floor
  4,210,460 x 3250 + 699,705 x 7800 = 19,141,694,000 bytes (17.83 GiB) > 12 GiB, recommended 26.74 GiB: **INSUFFICIENT**;
  export 5 x 1,065,082 = 5,325,410 > 2,500,000: **does not fit**; so `allConditionsMet` false. The self-test
  `test_burst_projection_p15_10k_07_counts` reproduces these numbers on synthetic files with the same counts. A's
  collection and derive give the measured figure (its Hadoop `written.mentions` may differ from the ER count).

### C on p15-10k-05

- Bound to p15-10k-05, deploy 8's outputs file (`reports/deployments/20261125T042437Z-7042af6c08c7/outputs.json`,
  sha256 1f106c8d...), which the run used.
- **A FAILED pipeline run is accepted as a source.** The runner requires only a committed cloud run manifest with the
  recorded sha256, the same outputs file and an execution ARN, and refuses only a RUNNING execution
  (`scripts/run-experiment.sh` lines 258-271 and 567). derive reads any execution status (`execution_summary`), and
  v10 opens `summary.md` with **PIPELINE EXECUTION FAILED** so the source's end state is never hidden. No runner change
  is needed.
- **Voyage replaces the Titan quota text and series.** The runner requests AWS/Bedrock series for the embedding model
  only when the outputs' `SCHOLARCHAIN_EMBEDDING_PROVIDER` is bedrock (`scripts/lib/metrics.sh` lines 104-110);
  deploy 8's is voyage, so no model series is collected. derive never expected one for C. v10 adds
  `embeddingModelSeries` (empty), `embeddingModelInvocations` and `embeddingModelThrottles` (null, never 0) and a note.
  The Voyage request, throttle and token counts exist only in the embed-work session summaries (CloudWatch Logs,
  transcribed in the run report), which are not raw files of this experiment.
- Voyage limits: Tier 1 is 2,000 requests and 16M tokens per minute (decision-14, Voyage documentation read
  2026-11-24; UNVERIFIED for this account). The client's own bounds (session summary): requestsPerMinute 1,000,
  concurrency 10, maxTextsPerRequest 128, maxInputTokens 5,000,000 per session. Observed: about 32 requests per minute,
  0 throttles. **Interpretation:** the Voyage quota did not bind the drain on p15-10k-05, so the G3 justification ("the
  quota, not the worker count, bounds the drain", written for Titan's 60 per minute) no longer describes this provider.
  C measures the deployed design as it is (one embed-work task, at most 3 sequential sessions of 3,300 s with a 1,200 s
  wait); whether to revisit G3 is infra-engineer's and the human's decision.
- Expected (run report): 10,250 messages sent; EmbedEnqueue 671.6 s (sending from about 05:40:23Z); session 1
  05:49:59Z-06:21:58Z; a 1,200 s wait; session 2 06:42:45Z-06:43:00Z; so 2 sessions and 1 rerun, and an enqueue-exit to
  last-session-exit time of about 3,240 s, of which 1,200 s is the wait.
- The 60 s data of the embedding window (2026-11-25 05:37Z-06:44Z) expire about 2026-12-10 (15 days). **Collect by
  2026-12-09.**

### D and F on the current deployment

- **The Haiku-quota design (decision-04) and every bound are unchanged.** The facts that changed do not touch them:
  the synthesis model is still `us.anthropic.claude-haiku-4-5-20251001-v1:0` against L-CCA5DF70 (deploy 12 outputs,
  `experiment_bedrock_quota_codes`); request target 4 and the per-task model-call limit of 8 are deployed; the query
  embedding is now voyage-4-lite through the Voyage API (2,000 per minute on Tier 1) instead of Titan (60 per minute),
  which removes a limit but adds no Bedrock call. So an answered query still makes exactly 1 Haiku call, and the call
  arithmetic of step 1e holds.
- The 15.8 s design latency (Phase 14, sample corpus, Titan) is not re-measured on 10K data with Voyage. `d-query-load`
  measures it; `d-query-scaling`'s go window is read from it, as before. (Work order 112: d-query-load r1 measured
  about 6.4 s, so the 2-client go window of 15 to about 20 s was not met. The 1-client version's window is a level-1
  answered p50 of about 6.0 to about 12 s, which r1 meets; see "`d-query-scaling` (work order 112, current)".)
- D preconditions now: the services bound to p15-10k-07 (above; the outputs file of the approval record must show
  SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID run-ae9b974a... and SCHOLARCHAIN_SERVICES_ER_RUN_ID run-5ca9b969...); query-api at 1
  task after 5 quiet minutes; embed-work idle; no async jobs; no other Haiku use; the read-only `describe-alarms` check
  of the query-api alarms (two AlarmLow alarms were in ALARM after p15-10k-07, the normal idle state).
- F: the code cited since repair 01 is unchanged at HEAD (`git diff 5c60817 HEAD` of both files is empty). The precise
  lines are `QueryJobQueue.scala` receive 254-284 and deadLetter 385-418 (contract comment 180-208; the old "182-205"
  pointed into that comment) and `QueryWorker.scala` drain 461-476 and run 483-500 (the old "458-495"). The
  human-triggered plan (malformed message at about minute 2, query-worker stop at about minute 8) is unchanged.
- **D and F must finish before any 50K deploy**: the 50K deploy changes the deployed configuration
  (`pipeline_input = "50k"`), and the 50K run would write up to 10,250 more Voyage vectors into the same -v2 indexes,
  which every query searches (no run filter), so D's semantic context would change.

### Approval record fields (proposed; the human fills the bracketed values)

Common to every record: `experiment_id`, `manifest_path: experiments/<id>/manifest.json`, `run_id` (new for every
run), `environment: course`, `region: us-east-1`, `account_id: 577638354140`, `experiment_run_approved: true`,
`approved_by: <name>`, `git_sha: <the current HEAD at approval time, 40 hex>`,
`expires_utc: <at most 72 hours after the record's commit>`, and `manifest_sha256` = sha256 of the committed manifest
(the values in the work order 86 report are for this draft; recompute after any edit). The record is committed alone
as a child of that HEAD.

Why `git_sha` is the current HEAD and not a fixed commit E: the runner requires a clean tree
(`scripts/lib/common.sh` lines 78-83), so each run's raw results and evidence are committed before the next run, which
moves HEAD. `sc_require_approved_commit` then refuses a record whose `git_sha` differs from HEAD in any path other than
the record itself (`scripts/lib/common.sh` lines 189-196). So the first record names commit E (the manifests and the
p15-10k-07 evidence); every later record names the commit that holds the earlier runs' committed evidence, the HEAD
when the human approves. A record pinned to E after another run's evidence is committed is refused (exit 21).

| Experiment | Fields specific to it |
|---|---|
| `a-pipeline-baseline` | `cost_bound_usd: 0.25`; `outputs_sha256: 1a5c22d173bc2832434eef3f0b578a1b907887e48aca93c07e2cbaab107feca1` (deploy 12); `pipeline_run_manifest_sha256: 6f7674d2b786d0f6dd75f641194bfb1e7133601cfe2725c9ba54dadcf6ad522f` (p15-10k-07, which must be committed first); run with `--outputs-file reports/deployments/20261126T035850Z-7a29e243067c/outputs.json --pipeline-run-manifest reports/deployments/pipeline-runs/20261126T055103Z-0825c30b1f1f-p15-10k-07/run-manifest.json` |
| `c-embedding-backlog` | `cost_bound_usd: 0.1`; `outputs_sha256: 1f106c8deaf9f8bc240e8e796629d334afd56942c72bebadaebb8f9b7cd03c63` (deploy 8, the outputs file p15-10k-05 used); `pipeline_run_manifest_sha256: 0886a49cc9d23479168a1ca0708538bf81d8825641297c5a98d6aa1268fb60aa`; run with `--outputs-file reports/deployments/20261125T042437Z-7042af6c08c7/outputs.json --pipeline-run-manifest reports/deployments/pipeline-runs/20261125T064433Z-1948e70bdbdb-p15-10k-05/run-manifest.json` |
| `f-failure-recovery` | `cost_bound_usd: 0.1`; `outputs_sha256: 1a5c22d1...` (deploy 12) or the rebound deployment's; `failure_trigger: poison-message-then-stop-query-worker` |
| `d-query-load` | `cost_bound_usd: 3.2`; `outputs_sha256: 22a4ef3e9666a17eb0ff8474dcddd124d6fb9d1bb2f0f725a1869ca00ce2c0ab` (deploy 13). Used by r1 (`docs/agent-runs/phase-15/experiment-approval-d-query-load-p15-10k-07-r1.md`; SUCCEEDED, committed in 5e75148, agent-report-127). A replicate needs a new record and run ID |
| `d-query-scaling` | `cost_bound_usd: 12`; `outputs_sha256: 22a4ef3e9666a17eb0ff8474dcddd124d6fb9d1bb2f0f725a1869ca00ce2c0ab` (deploy 13, the outputs file d-query-load r1 used; work order 112); run with `--outputs-file reports/deployments/20261126T075813Z-b4ac4421c8a4/outputs.json` |

### Proposed order (work order 86)

> **Done (work order 118 note).** Steps 1-4 happened: the evidence and manifests were committed (b4ac442), the
> services were rebound to p15-10k-07 in deploy 13 (aa15999), and C r1/r2, A r1, F r1, d-query-load r1 and
> d-query-scaling r1 ran and are committed (see "Current status" at the top). Step 5 still holds. The list is kept as
> written.

1. The human commits the p15-10k-07 evidence and these manifests and tools (commit E).
2. C first (its 60 s data expire about 2026-12-10), then A, each under its own record (each naming the HEAD at its
   approval, with the previous run's evidence committed first). F at any time on deploy 12, or
   after step 3.
3. infra-engineer rebinds the services to p15-10k-07; plan, the human's approval, deploy-engineer's deploy.
4. `d-query-load`, then `d-query-scaling` (its preconditions), on the rebound deployment.
5. All before any 50K deploy (work order 85 is paused). Read A's BURST PRECONDITION before planning the 50K run.

## 10K and 50K inputs (work order 14; superseded by work order 86 where they differ)

Sources: decision-06, decision-07 and decision-08, agent-reports 18 to 24 (`docs/agent-runs/phase-15/`). The 256 KiB
sample corpus is replaced by two integrated inputs of real DBLP works. Both are built by rule dblp-subset-v2, with the
10K venue streams a subset of the 50K ones and the same years (agent-report-18 section 1, agent-report-23).

| | 10K run (A, C; serves D and F) | 50K run (B) |
|---|---|---|
| Input | `subset-v2-10k`, about 10,000 works | `subset-v2-50k`, about 50,000 works |
| `neptune_load` | true | false |
| Snapshots | dblp 2026-10-03; ORCID 2026-10-22 (Public Data File 2026, extracted subset, orcid-redact-v1); OpenAlex and Crossref: DOI-driven API subsets, dated by the UTC retrieval start; OpenCitations not ingested | the same |
| Configuration (both) | partitions normalize 6, identifiers 3, blocking 6, candidates 6, teams 6; `maxRecords` 1,500,000 (was 1,000,000); embedding selection `embedding-selection-v1`, target 10250 on Voyage (was 9250 on Titan); storage-loader and embed-enqueue tasks 8192 MiB | the same |
| Per-input values (the only differences) | `hadoop.inputs` globs `subset-v2-10k`; `--max-export-records` 1,500,000 (was unset); ER heap 6 GiB (was 10) | globs `subset-v2-50k`; `--max-export-records` 2,500,000; ER heap 12 GiB (needs a primary larger than m5.xlarge) |
| Expected scale (agent-report-18, UNVERIFIED; measured 10K values in work order 86) | 110-150k ER mentions, 15-28k researchers, 65-180k edge rows, 0.3-2M ER candidates, 46-91k units generated, about 9,250 embedded, 4-12 ORCID map tasks. **Measured on p15-10k-07:** 139,941 mentions, 42,633 researchers, 842,092 candidates, 78,785 units, 10,250 embedded | 550-750k ER mentions, 55-100k researchers, 300-840k edge rows, 1.5-10M ER candidates, 176-328k units, up to 10,250 embedded, 15-40 ORCID map tasks |
| Pipeline-run cost (agent-report-18 section 1, UNVERIFIED list prices) | about USD 2.40-4.40; proposed run bound USD 4.40 | about USD 3.00-6.60; proposed run bound USD 6.60 |

The pipeline runs are deploy-engineer's (`/run-pipeline`), each under its own approval record. The experiment
manifests bound only the collection (A, B, b0 USD 0.25; C USD 0.10), which is unchanged in size: the number of
MapReduce jobs does not grow with the input, and the job-history bounds still cap the egress at about USD 0.23.

### B go/no-go under option (a)

The human chose option (a) for the 50K input (decision-08). The 50K run goes ahead on the m5.xlarge primary only when
A's counters project that it fits. (Work order 86: since work order 22 the m5.xlarge primary allows at most a 6 GiB ER
heap, so the 12 GiB heap of the 50K input already needs fallback (b)'s larger primary; the projection is still judged
at 12 GiB, and by hand the p15-10k-07 counts project INSUFFICIENT there; A's derive gives the measured verdict, see
"A on p15-10k-07".) derive.py (v8, with the preflight version handling of v9, wording of v10) computes this from A's raw files as `summary.json` `burstProjection`,
and puts a **BURST PRECONDITION** line at the top of A's `summary.md`. The human decides; derive only computes.

| Condition | Inputs (A's raw files) | Rule |
|---|---|---|
| (1) ER memory | candidates = sum of `scholarchain.candidates/<kind>.MATCH_CANDIDATES`; mentions = `scholarchain.normalize/written.mentions` (the export's author-mentions, which ER counts) | Each x 5, through the current preflight version er-memory-preflight-v2 (derive v9; Phase 15 work order 28): floor = candidates x 3250 + mentions x 7800 bytes, recommended -Xmx = ceil(floor x 1.5). (Under er-memory-preflight-v1, derive v8, it was 2400 and 6000.) Go when the verdict at a 12 GiB heap is **OK** (12 GiB at least the recommended value). LOW_HEADROOM (12 GiB holds the floor only) and INSUFFICIENT are not a go |
| (2) Embedding export | `spark-run-report.json` recordCount of `coauthor-edges`, `graph-edges`, `graph-nodes`, `researcher-metrics`, `semantic-summaries` (equal to embed-enqueue `exportRecordsDeclared`) | 5 x total at most 2,500,000 (agent-report-24) |

Also read before deciding (agent-report-22 Q4), all in `scaleInputs` and `er_scale_counters.csv`:
- `candidateConflicts` (`scholarchain.candidates/CONFLICT`) must be 0;
- blocking `BLOCKS`, `SINGLETON_BLOCK`, `CANDIDATE_DRAFTS`, `OVERSIZE_BLOCK`, `OVERSIZE_BLOCK_MEMBERS` and
  `oversizeBlockMemberShare` (oversize members over the blocking job's MAP_OUTPUT_RECORDS: a member of an oversize
  block gets no candidate from that key, so a rising share means lost recall);
- `largestBlock`, `largestExpandedBlock`, `largestIdGroup` and identifiers `OVERSIZE_ID_GROUP`;
- `quadraticSensitivity` (candidates x 25). Candidate pairs grow with the square of a block's size, so a linear
  projection can understate the 50K candidates. The quadratic figure is a sensitivity, not the rule, and neither
  figure is a bound;
- `erStepDurationProjectedLinearS` and `...QuadraticS` (the ER step time x 5 and x 25) against the
  `emr_stage_timeout_minutes` of the 50K plan;
- the ER `memory preflight` and `resources` lines. The ER stage record carries them verbatim (`erStderr`,
  agent-report-26), so they reach `execution-history.json`. They read "not collected" only when absent. From v9
  each preflight line is read by its version token (see "derive.py v9").

**Fallback (b).** If (1) fails: a larger primary node for the 50K run only, plus a longer step timeout and more disk.
That is a separate plan and cost approval (infra-engineer, human). ER runs in one JVM on the primary node, so the
larger primary changes the ER stage. Hadoop map and reduce tasks and the Spark executors run on core nodes and are
unaffected. One caveat: the Spark driver runs in client mode on the primary (`infra/emr/steps/scholarchain-stage.sh`,
`spark-submit --deploy-mode client`), so a Spark stage-time difference is compared with that caveat. The stage passes
no `--driver-memory`. Per infra-engineer (agent-report-26, citing the EMR release guide), EMR's default follows the
smaller of the primary and core instance types, so a larger primary alone would leave the driver default unchanged.
That this holds on emr-spark-8.1.0 is UNVERIFIED. A streaming resolver (option (c)) is not pursued.

If (2) fails, the render path needs streaming (a rag-engineer work order) before B can run.

### A against B (a 5x input step)

Both runs use the same partitions, cluster bounds (managed scaling 1..3 core instances), task sizes and embedding
target. Besides the input globs, two values follow the input (agent-report-26):
- the embed-enqueue export limit: 1,500,000 on 10K (work order 33; it was unset), 2,500,000 on 50K. It only bounds
  what enqueue may open, and does not change the work done;
- the ER heap: 6 GiB on 10K (work order 22; it was 10), 12 GiB on 50K. A larger heap gives ER more garbage-collection
  headroom, so the ER step time is compared with that caveat.

Fallback (b) would add a third difference, the primary node; since work order 22 the 12 GiB heap needs it. The comparison uses the two derived
`summary.json` files, which come from raw data only:
- per-stage durations (`stages.csv`, `emr_steps.csv`);
- EMR managed-scaling events, the instance timeline and `maxContainerPending`;
- MapReduce launched maps and reduces, shuffle bytes and record counters (`mapreduce_jobs.csv`,
  `hadoop_stage_counters.csv`);
- Spark dataset record counts;
- `scaleInputs` (candidates, mentions, ORCID splits, the oversize share);
- the EMR cost estimates.

Each is reported as a B/A ratio next to the input ratio of 5. A short comparison script that reads the two derived
summaries will be committed once both runs exist. It is not written yet, because its fields can only be checked
against real derived output. B has no Neptune load, so B's NeptuneLoad stage and Neptune series are absent and not
compared. A run without a managed-scaling event is still reported.

### C on the 10K run (updated in work order 86)

- embed-enqueue selects up to `--selection-target 10250` units (embedding-selection-v1, hard bound 10,500, no
  padding; decision-14). The selected count and any shortfall are recorded in the RAG run manifest
  (`embeddingSelection.selected`, `.shortfall`). That manifest is not a raw file of this experiment. Each unit is one
  SQS message (`embedding-work-v1`), so C's `messagesSent` should equal `embeddingSelection.selected` (10,250 on
  p15-10k-05); that check is made by hand against the pipeline-run evidence.
- The source is p15-10k-05, a FAILED run (NeptuneLoad), because it is the only run with a real backlog; see "C on
  p15-10k-05" above.
- The provider is Voyage voyage-4-lite (Tier 1: 2,000 requests and 16M tokens per minute, decision-14, UNVERIFIED for
  this account). The Titan V2 quota of 60 per minute and its 154-minute minimum drain no longer apply. embed-work runs
  at most 3 sequential sessions of `embed_work_max_duration_seconds` 3300 with a 1,200 s wait between them. A drain
  that needs more is reported as not drained (`drainedUtc` empty), never re-tuned.
- No backlog autoscaling: G3 is not built, and the embed-work task count is 0 or 1. Its written justification (the
  Titan quota bounds the drain) does not hold for Voyage; see "C on p15-10k-05".
- Series to read: `queue_timeline.csv` (Visible, NotVisible, the backlog only where both exist, Sent, Received,
  Deleted, DLQ visible, the embed-work task count and the active sessions), `embed_sessions.csv`, and `summary.json`
  `embedding` (`messagesSent`, `peakBacklog`, `drainTimeS_cloudwatch`, `drainTimeS_history_enqueueExit_to_lastSessionExit`,
  `sessionReruns`, `redeliveriesReceivedMinusDeleted`, `throughputMessagesPerActiveSecond`, and from v10
  `embeddingModelSeries` and `embeddingModelCallsNote`). There is no model-call series for Voyage.
- Collect within 15 days of the run (60 s metric retention): by 2026-12-09 for p15-10k-05.

### D and F on the 10K services (updated in work order 86)

D (both parts) runs against the services once they are bound to p15-10k-07 (graph run run-ae9b974a..., ER run
run-5ca9b969...), which deploy 12 does not yet do (see "Readiness" above). Data then served: Neptune
scholarchain-course-graph-g2 loaded by p15-10k-07, and the 10,250 voyage-4-lite vectors in the -v2 indexes. F does not
depend on the served graph run and can run on deploy 12. The D design, its bounds, the Haiku quota of 10 and the
request target 4 (deployed) are unchanged. The 15.8 s design latency was measured in Phase 14 on the sample corpus with
Titan. A longer latency on the larger corpus only lowers the closed-loop call rate (level 8 stays one burst of 8).
`d-query-scaling`'s go window is measured by `d-query-load` on the rebound services (since work order 112: a level-1
answered p50 of about 6.0 to about 12 s, met by r1 at 6,394 ms; it was a level-2 p50 of 15 to about 20 s for the
2-client version). **D and F must finish before any 50K deploy**: the 50K deploy changes the deployed configuration
(`pipeline_input = "50k"`), and the 50K run would write up to 10,250 more Voyage vectors into the same -v2 indexes,
which every query searches (no run filter).

### Values this depends on (infra-engineer, work order 13, landed: agent-report-26)

These values are in the repository (infra/config, infra/terraform; checked read-only in course.tfvars and
variables.tf). **Work order 86:** they are deployed (deploy 12, configuration sha256 b5803b33..., `pipeline_input =
"10k"`, snapshot dates filled: crossref and openalex 2026-11-23), and the rows below show the current values, read
read-only on 2026-11-26. The manifests do not set any of them: the plan and the run records bind them, and each run
record must show them.

| Value | Current value (work order 86) | Used by |
|---|---|---|
| Input selection | `pipeline_input` (samples, 10k, 50k) names `infra/config/inputs/scholarchain-config-course-<input>.yaml`, which must be byte-identical to the deployed `scholarchain-config-course.yaml` (`terraform_data.config_input_binding`). The 10k and 50k files differ only in the input name (globs). Deployed: 10k | A, B |
| `hadoop.snapshots` crossref and openalex | 2026-11-23 (filled; the placeholder is refused by `terraform_data.config_dates` and by core's loader) | A, B (`datasetSnapshots`) |
| `hadoop.partitions` | 6/3/6/6/6 on both | A, B |
| `embedding_provider`, `embedding_selection_policy`, `embedding_selection_target`, `embedding_max_units` | voyage, `embedding-selection-v1`, 10250, 10500 (decision-14; was 9250 and Titan) | A, B, C |
| `embed_work_max_duration_seconds`, `embed_enqueue_timeout_seconds`, `pipeline_timeout_minutes` | 3300, 1200, 750 (work orders 43 and 54) | C |
| `pipeline_task_size` storage-loader and embed-enqueue | 8192 MiB (cpu 1024) on **both** inputs, one flagged scale change in course.tfvars | A, B |
| `embedding_max_export_records_by_input` | 10k: 1500000 (work order 33; was omitted); 50k: 2500000 | B, condition (2) |
| `storageRuntime.load.maxRecords` | 1,500,000 (work order 53; was 1,000,000) | A (NeptuneLoad) |
| `er_jvm_max_heap_gib_by_input` | 10k: 6 (work order 22; was 10); 50k: 12 (condition (1)), which needs a primary node larger than m5.xlarge | A, B |
| `emr_stage_timeout_minutes`, EBS size, `emr_instance_type` | unchanged until option (a) decides; `emr_primary_instance_type` (empty means `emr_instance_type`) exists for fallback (b) | B |
| `hadoop_split_max_bytes` | 33554432 (`-D mapreduce.input.fileinputformat.split.maxsize`) | A, B |
| ER stage record | `erStderr` (the memory preflight and `resources` lines verbatim; the preflight line is `er-memory-preflight-v2` from Phase 15 work order 28, `-v1` before; the stage script keeps it only while its own pattern accepts that version, see "derive.py v9"), parsed `memoryPreflight`, `resources` and `jvmMaxHeap`; derive reads the lines from `execution-history.json` | A, B |
| EMR step name `entity-resolution`, MapReduce job name `scholarchain-blocking` | as today | derive v8 |
| `service_autoscaling_request_target` | 4 (course.tfvars) | `d-query-scaling` |

### Limitations (work order 14)

- Every scale and cost figure above is an estimate from agent-reports 18 to 24 (UNVERIFIED). Only the runs measure
  them.
- The burst projection is linear by rule. Real candidate growth can be faster (block sizes) or slower (blocks that
  cross the size cap stop producing candidates).
- `embeddingSelection.*` and loader `storeCalls` are not raw files of any experiment. They live in the RAG run
  manifest and the loader task output, which are part of deploy-engineer's pipeline-run evidence. derive lists them
  as not collected. Collecting them would be a runner change (infra-engineer), and no experiment requires it.
- The 10K and 50K Crossref and OpenAlex subsets come from live APIs and cannot be re-fetched identically. The
  SHA-256 of the uploaded files is the reproducibility record (agent-report-18 section 2).

## Experiment D under the Haiku quota of 10 per minute (step 1e, current design)

The human decided not to raise the quota: "For experiment D run we can alter the experiment a little bit due to the
quota" (`docs/agent-runs/phase-15/decision-04-d-quota.md`). L-CCA5DF70 stays at **10** Haiku 4.5 requests per
minute. This section **supersedes** the step 1b design and the step 1c recommendation (a) below, which are kept as
history.

### Facts the design rests on

- An answered SYNC query makes **exactly 1 Haiku call** (plus 1 question embedding: Titan V2 in Phase 14, voyage-4-lite
  through the Voyage API since decision-14, which is not a Bedrock call). An answer took about **15.8 s**
  (the Phase 14 smoke query, sample corpus, Titan: about 1.8 s before synthesis, then an 11.7 s Haiku call; not
  re-measured on 10K data with Voyage). The workflow deadline is 21 s, and the client limit is 60 s (`maxTimeoutMs`
  45 s + 15 s).
- The runner (`scripts/run-experiment.sh`, owned by infra-engineer) runs closed-loop clients. Every client of a level
  starts at the same moment, and each sends its next request as soon as the last one returns. A level of c clients
  therefore sends **waves** of c requests, one wave every latency L. There is no think-time or pacing parameter.
  `requestsPerLevel` is shared by all levels and split evenly across the level's clients. The runner sleeps
  `pauseBetweenLevelsSeconds` after the **last** response of a level.
- `operations.maxConcurrentLlmCalls` is 8 per task. It is implemented in `modules/rag` (policy
  `model-call-limit-v1`, approved in review-report-05), deployed (deploy 12 runs commit 7a29e243, and
  `git diff 7a29e243 HEAD -- modules` is empty), and a permit wait that misses the deadline abstains. Every design below stays at or under 8 concurrent model calls per task.
- **Retries.** `StructuredCaller` retries a rejected reply or a transient failure (`maxWorkflowRetries` 2, so up to 3
  calls per query) whenever the time left is at least the failed attempt's latency, with no backoff. About 1.8 s of
  the 21 s deadline are gone before synthesis, so **any first attempt rejected or failed in under about 9.6 s is
  retried at once**. Throttled attempts fail in milliseconds, so they are retried at once too, then the query
  abstains with HTTP 200 `MODEL_TRANSIENT`. So the target is **no throttle at all**, not a small one, and the call
  bounds below count **first attempts**: each can add up to 2 retries.
- Bedrock's enforcement granularity (a calendar minute, a sliding window or a token bucket) is not documented
  for this quota (UNVERIFIED). The design therefore bounds the calls in **any** 60 s window, not only in calendar
  minutes.

### Part 1, `d-query-load`: levels 1, 2, 4, 8 x 8 requests, 120 s pauses

**Why these values.** At the closed-loop latency of 15.8 s, a 60 s window can hold 4 waves (3 gaps take 47.4 s, and
a fifth wave would need 63.2 s). So c clients that run for a minute make up to 4c calls in that minute. That rate fits
under 10 only for c <= 2, so a level of more than 2 clients must be short, not long. Its total size is what bounds
it. With 8 requests per level, **a level makes at most 8 first attempts**, plus up to 2 immediate retries for each
attempt rejected or failed in under about 9.6 s. The 120 s pause is longer than 60 s, so no 60 s window can hold
calls from two levels. Without retries that gives **at most 8 calls in every minute**, 2 under the quota. The margin
absorbs at most 2 retries per level: at level 8, three replies rejected after 6 s would retry at once and make 11
calls within about 8 s, above the quota. Such a throttle is reported as **BEDROCK THROTTLED**, never re-tuned, and
derive.py v7 reports the per-minute synthesis Invocations against 8. Four levels satisfy the spec's "at least four concurrency levels". More than 8 requests
per level would put more than 8 calls into one minute at levels 4 and 8: level 4 x 12 makes 3 waves of 4 within
about 33 s.

| Level | Clients x requests each | Waves (start at k x 15.8 s) | Duration | Haiku calls, most in any 60 s | ALB requests, most in a calendar minute | Peak concurrent Haiku calls per task (limit 8) |
|---|---|---|---|---|---|---|
| 1 | 1 x 8 | 8 waves of 1 | 8 x 15.8 = 126 s | 4 (calls at 1.8, 17.6, 33.4 and 49.2 s; the next is at 65.0 s) | 4 | 1 |
| 2 | 2 x 4 | 4 waves of 2 | 4 x 15.8 = 63 s | 8 | 8 | 2 |
| 4 | 4 x 2 | 2 waves of 4 | 2 x 15.8 = 32 s | 8 | 8 | 4 |
| 8 | 8 x 1 | 1 burst of 8 at level start | 16-21 s | 8, within about 2 s | 8 | 8 (equal to the limit, so no permit wait is expected) |

- **Bursts at level start.** Each level begins with c simultaneous calls: 1, 2, 4 and 8. The largest burst (8) is
  the whole level, so it is still at most 8 in the minute.
- **Separable CloudWatch minutes.** The gap between the last response of one level and the first request of the
  next is exactly 120 s. Every interval of 120 s contains one whole calendar minute, so between two levels there
  is at least one minute with 0 ALB requests and 0 Bedrock invocations. The ALB attributes a request to a minute by
  its arrival or its completion (UNVERIFIED which), and both fall inside the level.
- **Timeline at 15.8 s** (t = 0 at the first request): level 1 runs 0-126 s, level 2 246-309 s, level 4 429-461 s
  and level 8 581-597 s (up to 602 s). That is about 10 minutes, plus one metric period, the 60 s publication wait
  and the export. Worst case: 15 sequential requests (8 + 4 + 2 + 1) at the 60 s client limit plus 6 minutes of
  pauses, which is 21 minutes. So `maxDurationMinutes` is now 30 (it was 45).
- **No scale-out, at request target 10 or 4.** A level of 8 requests can put more than 4 requests into at most
  one calendar minute, because two such minutes would need 10. The pauses add empty minutes. So at most 1
  consecutive minute is above the target, and the high alarm is assumed to need 3 (UNVERIFIED). This conclusion
  holds at any latency, because retries add Bedrock calls, not ALB requests. Level 1 has at most 4 requests per
  minute (not above 4) only while L >= 15 s. The sweep is therefore a fixed-capacity measurement
  before or after the infrastructure change below. derive.py reports any ECS scale event that happens anyway.
- The query-api p95 alarm (20 s, 3 of 5 minutes, R4) cannot fire from one short level.
- **Bound:** 4 x 8 x USD 0.10 = **USD 3.20** (USD 6.40 before). **Expected Bedrock:** 32 x USD 0.0125 = about
  **USD 0.40**.
- **Limitation:** 8 requests per level, so p95 is close to the maximum. A second run of the same manifest under
  its own approval (new run ID) would be a replicate, not a tuning step.

### Part 2, the scale-out and scale-in

> **Current design: work order 112, 1 client.** The design is in "`d-query-scaling` (work order 112, current)" below.
> Still current: the choice of request target 4 and the infrastructure change. **Step 1e history, superseded:** the
> options table's Load, Haiku calls per minute and Expected real cost columns for row (ii) (2 clients, 6-8 calls per
> minute, USD 1.50) and the 2-client wording of the recommendation below; the current run is 1 client x 120 requests,
> at most 10 first attempts in any 60 s, about USD 1.42 (work order 112). "Why 4" assumed 2 clients at 15.8 s; its load
> arithmetic is kept as step 1e history and is superseded wherever it differs. (Work order 118, review-report-37.)

**At the current request target of 10 no unthrottled load can scale out.** The policy needs more than 10
requests per task in 3 consecutive minutes, which is at least 33 requests. Unthrottled, each request is one Haiku
call, and the quota allows 30 calls in 3 minutes. The options:

| Option | Load | Haiku calls per minute | Scale-out | What it measures | Bound (runner formula) | Expected real cost |
|---|---|---|---|---|---|---|
| (i) b2: `d-query-scaling` with 5 clients, target 10 | 5 clients x 120 | about 10 answered plus about 40 abstentions per minute (estimate), and each throttled query retries 2 more times at once | likely, but desired 2 comes about when the 2.4 min load ends, so the second task serves no load | the request policy reacting to abstention traffic; latency, throughput and Titan load (about 50 of 60 per minute) are dominated by the quota | 1 x 120 x 0.10 = USD 12.00 | at most about 24 answers, about USD 0.30 (throttled calls unbilled, UNVERIFIED) |
| **(ii) target 4, 2 clients** (recommended) | 2 clients x 120 | 6-8 per calendar minute, at most 8 first attempts in any 60 s at L > 15 s, plus retries | yes, unthrottled; see the arithmetic below | the scaling mechanism under real answered load: timing of scale-out and scale-in, request split, latency at 1 and at 2 tasks | 1 x 120 x 0.10 = **USD 12.00** | about **USD 1.50** Bedrock + under USD 0.05 Fargate |
| (iii-a) 3 clients, target 10 | 3 clients x 120 | 11.4 attempted per minute: about 10 answered and about 6 abstentions (estimate) | possible (about 16 requests per minute) | a milder (i): still throttled, and the abstention rate depends on Bedrock's undocumented burst behaviour | USD 12.00 | about USD 1.20 |
| (iii-b) 2 clients, target 10 | 2 clients x 120 | 7.6 | **no** | steady state at 1 task only: no gate value | USD 12.00 | about USD 1.50 |

Nothing else fits the runner's schema. The question and the SYNC mode are fixed by the runner, not by the manifest,
and every client of a level starts at once with no pacing. So no manifest can raise the ALB rate without raising the
Haiku rate. A pacing parameter or a model-free question would be runner changes (infra-engineer), and neither is
proposed here.

**Recommendation: (ii).** It is the only option that shows an ECS scale-out and scale-in with every query
answered. The measured latency is that of the service, not of the quota. The change is an infrastructure decision
for the human and for infra-engineer, not experiment tuning: it is made, reviewed and applied **before** the run, and
the run record carries it (`resourceLimits.serviceAutoscaling["query-api"].request_target`). derive.py reads the
target from there (`queryLoad.scaling.requestTargetPerTaskPerMinute`), so it needs no change.

**The infrastructure change (infra-engineer, with the human's approval):**
- Variable `service_autoscaling_request_target` (infra/terraform/variables.tf; default 10, validation 1-1000).
  Set **`service_autoscaling_request_target = 4`** in `infra/terraform/environments/course.tfvars`, which does
  not set it today. The variable is an environment value, so the default can stay.
- Expected plan against the deploy 14 state: a **create** of `aws_appautoscaling_policy.requests["query-api"]`
  with `target_value` 4, not an in-place update, because deploy 14 has no autoscaling resources (the cpu policy
  and the scalable target are creates too, and the `service_autoscaling` output is new). An in-place update
  10 -> 4 would apply only against a C1' state applied without this change; then Application Auto Scaling
  replaces the managed alarms. graph-api gets the same target once it is autoscaled in
  cycle 2 (the variable is shared), and while graph-api is at 0/0 it has no policy. The tftest compares against the
  variable (`scaling_alarms_experiment.tftest.hcl` line 193), so no literal 10 needs to change there. The prose
  that says "target 10" in `infra/terraform/README.md` "G2, ECS autoscaling" and in `autoscaling.tf` comments is
  infra-engineer's to update.
- C1' is not planned yet (gate-summary), so the value can go into C1' before the S3-backend plan. That avoids a
  second plan and deploy.
- Side effect in the course environment: any sustained use above 4 queries per minute for 3 minutes adds the
  second query-api task (max 2). That is at most one extra task while the load lasts. The account can answer only
  about 10 queries per minute in total, so a target of 10 per task could never act on answered load. A target of 4
  scales within the range that the quota can serve.

**Why 4** (step 1e: 2 clients at the assumed 15.8 s; for the current load see work order 112 below). Load: 2 clients at 15.8 s make 2 x 60 / 15.8 = **7.6 requests per minute**. Waves of 2 come every
15.8 s, and a calendar minute holds 3 or 4 of them (60 / 15.8 = 3.8), so **6 or 8 requests**:

| Minute after the first request (start aligned to a minute) | Wave starts (s) | Requests (= Haiku calls) |
|---|---|---|
| 0 | 0, 15.8, 31.6, 47.4 | 8 |
| 1 | 63.2, 79.0, 94.8, 110.6 | 8 |
| 2 | 126.4, 142.2, 158.0, 173.8 | 8 |
| 3 | 189.6, 205.4, 221.2, 237.0 | 8 |
| 4 | 252.8, 268.6, 284.4 | 6 |

- **Scale-out (1 -> 2):** at 1 task the per-target value is 6-8 > 4 in every full minute, so the 3-of-3 high
  alarm fires. Target tracking asks for ceil(1 x 7.6 / 4) = 2, which is the maximum.
- **No flapping at 2 tasks:** each task gets 6/2 to 8/2 = 3-4 per minute, at or below 4, so no further scale-out
  is asked for (and 2 is the maximum anyway). Removing one task would give 6-8 > 4, so the policy will not scale in
  ("won't scale-in if ... removing a minimum unit of capacity would likely bring the metric back above the target
  value"). That holds even if the low alarm fired, whose threshold was assumed to be below the target (observed on
  2026-11-26: 3.6, see work order 112 below).
  The CPU policy cannot scale in alone, because a scale-in needs both policies.
- **Idle traffic stays at 0, below 4.** ALB health checks are not client requests. `RequestCount` and
  `RequestCountPerTarget` count the requests that clients send through the load balancer. The target-group health
  checks that the load balancer makes itself are not counted (ALB CloudWatch metrics documentation, from knowledge,
  not re-read in this step). The observed evidence agrees: infra-engineer saw `RequestCountPerTarget = 0` in every
  minute for 6 hours on target groups with healthy, health-checked targets (agent-report-04, finding 1). ECS container
  health checks run inside the task and never pass through the ALB. query-api does not call graph-api or other APIs
  through the ALB: in a read-only grep of `modules/services` and `modules/rag` main code, graph-api appears only as a
  service kind and in its own warm-up. Ingress is limited to `ingress_allowed_cidrs`. The smoke test's 4 requests make
  at most one minute above 4.
- **Quota:** at most 8 first attempts in any 60 s while 4 successive latencies average more than 15 s, and 10 (the
  quota, not above it) between 12 and 15 s. Only an average of 12 s or less would exceed the quota. Each first
  attempt rejected or failed in under about 9.6 s can add up to 2 immediate retries; any throttle is reported as
  **BEDROCK THROTTLED**. The start burst is 2
  calls. The question embedding gets 7.6 per minute (voyage-4-lite since decision-14, Tier 1 2,000 per minute; under
  Titan it was 7.6 of 60). At most 2 concurrent model calls, far below the limiter's 8.
- **Latency robustness of the scale-out:** every calendar minute holds at least 3 waves (6 requests > 4) while
  L <= 20 s. Above about 20 s, minutes with only 2 waves (4 requests, not above 4) break the 3-minute run. An answer
  cannot take more than the 21 s deadline. This is why the go condition below has an upper bound of about 20 s.
- Alternatives considered: target 3 tolerates latency up to 30 s, but at 2 tasks 3.8 per task stays above target
  (the policy keeps asking for a third task, capped at 2), and level 1 of the sweep would sit above target. Target 2
  with 1 client is safer for the quota (about 4 calls per minute), but its no-scale-out margin in the sweep is 8 against
  9 requests, and it would scale the service on almost any use. Target 5 leaves 6 against 5 at the calendar minutes
  with 3 waves. **4 is the value.**

**`d-query-scaling` (work order 112, current): 1 client x 120 requests, `scaleInTailMinutes` 25, `maxDurationMinutes` 45.**

The human chose option 1 after d-query-load r1 (agent-report-127, work order 112). The previous version (manifest
sha256 83e4ec0c...38a4: 2 clients x 120) was sized on 15.8 s, and its go condition (a level-2 answered p50 of 15 s
to about 20 s) was not met. At the measured latency, 2 closed-loop clients would make about 2 x 60 / 6.4 = 18.75
calls per minute, above the quota. The new version changes only `concurrencyLevels` from [2] to [1]. The arithmetic
below requires no other change, so `requestsPerLevel` 120, `pauseBetweenLevelsSeconds` 0, `metricPeriodSeconds` 60,
`scaleInTailMinutes` 25, `maxDurationMinutes` 45 and `costBoundUsd` 12 stay as they were. As before, a changed
manifest is a new reviewed version under the same experiment ID, and git keeps the previous one.

**Latency source (measured).** d-query-load run `d-query-load-p15-10k-07-r1`, derived `summary.md` sha256
50241329f6278c4345a9647a60c0cc90ddc12cd5b1403bd644d629433a6bc72b. Its level 1 ran 1 client x 8 requests on 1 task at
request target 4:
- answered p50 6,394 ms, minimum 6,099 ms, maximum 6,978 ms, mean 6,485.1 ms;
- 0 throttles and 0 abstentions;
- at most 8 synthesis Invocations per minute, with an InvocationLatency average of at most 5,686 ms.

Level 2 gave a p50 of 6,369 ms. The client sends its next request about 40-50 ms after a response (r1
`requests.csv`), so the request period is L plus about 0.05 s. The bounds below use L alone, which errs towards more
calls. There are only 8 samples per level, so the run's own minimum and maximum can lie outside r1's.

Two more r1 facts lower the margin below what the level-1 p50 suggests (r1 raw `requests.csv`):
- **A sample just above the bound.** Level 4, client 3, seq 2 took **6,009 ms**, 9 ms above 6.0 s. It ran at 4
  concurrent clients, not 1, but it shows that single answers close to 6.0 s occur.
- **A downward warm-up trend.** Level 1 fell from 6,859 to 6,099 ms over its first 7 requests (6,859, 6,631, 6,400,
  6,394, 6,255, 6,265, 6,099), then took 6,978 ms. Requests 5-7 average 6,206 ms. Level 2 fell the same way: client
  1 went 6,700, 6,552, 6,362, 6,369 and client 2 went 6,590, 6,578, 6,200, 6,291.

  A continuous load of 120 requests may therefore settle below r1's p50, for example near 6.2 s, which would leave
  about 200 ms instead of 394 ms. The throttle risk is higher than the p50 margin suggests. This is an inference from
  8 + 8 samples, not a measurement.

| Quantity | r1 minimum 6,099 ms | r1 p50 6,394 ms | r1 maximum 6,978 ms | 6.0 s (quota bound) | 12 s (scale-out bound) |
|---|---|---|---|---|---|
| Haiku first attempts (= requests) per minute, 60 / L | 9.8 | 9.4 | 8.6 | 10.0 | 5.0 |
| Most first attempts in any 60 s | 10 | 10 | 9 | 10 | 5 |
| ALB requests in a calendar minute at 1 task | 9-10 | 9-10 | 8-9 | 10 | 5 |
| Requests per task per minute at 2 tasks | 4.5-5 | 4.5-5 | 4-4.5 | 5 | 2.5 |
| Load duration, 120 x L | 12.2 min | 12.8 min | 14.0 min | 12.0 min | 24.0 min |

**Quota side.**
- **Rate.** One closed-loop client makes about 60 / L first attempts per minute: 9.8 at r1's minimum, 9.4 at r1's
  p50 and 10.0 at 6.0 s. At 6.0 s the rate equals the quota but does not exceed it. Below 6.0 s it does.
- **Any 60 s window.** k + 1 first attempts fit into one 60 s window only when k successive periods sum to less than
  60 s. So 11 attempts, above the quota, need 10 successive latencies that average under 6.0 s. Ten attempts, equal to
  the quota, need only 9 successive latencies that average under 6.67 s. r1's level-1 latencies all lie between 6,099
  and 6,978 ms (mean 6,485 ms), so the busiest windows will hold 10. The bound of 10 is therefore conditional: it holds
  only while 10 successive latencies average at least 6.0 s. That is certain while every latency stays at or above
  r1's level-1 minimum (10 x 6.099 = 61.0 s), but not guaranteed: r1 also had a 6,009 ms sample, and the warm-up
  trend above. If Bedrock enforces the quota per calendar minute (UNVERIFIED, see the
  inputs), the same counts apply.
- **The margin, stated honestly.** There is no spare call. The expected peak is 10 in 60 s, exactly the quota. In
  latency the margin is:
  - 394 ms (6.6 % of 6.0 s) at r1's p50;
  - about 200 ms if the load settles near r1's late level-1 values (6,206 ms average for requests 5-7);
  - 99 ms (1.7 %) at r1's level-1 minimum;
  - 9 ms at r1's overall minimum (6,009 ms, level 4).

  r1 never made 10 calls in one minute, because its level 1 had only 8 requests, so the quota's behaviour at exactly
  10 has not been observed. If the run's 120 requests are faster than r1's 8, a window can reach 11. The throttle risk
  is real, not remote.
- **Retries.** `StructuredCaller` retries a rejected reply or a transient failure up to 2 times at once, when the time
  left is at least the failed attempt's latency. That holds for any attempt under about 9.6 s, which includes every r1
  attempt. A retry is made s seconds after the first call (s = the failed attempt's latency) and delays the loop by
  about s. Eleven calls then fit into 60 s when 9 x L + s < 60 s:
  - at r1's p50, only if s < 2.5 s, so a rejected Haiku reply (about 4.5-5.8 s per call in r1) keeps the window at 10;
  - at r1's minimum, if s < 5.1 s;
  - a fast failure (a throttle or a server error, which returns in milliseconds, so s is about 0) adds up to 2 calls
    almost at once and puts a full window above the quota.

  In r1, invocations equalled answers (32 and 32), so no retry was inferred. Retries are not counted directly.
- **How a throttle shows.** A throttled attempt fails in milliseconds and is retried twice at once. If the retries are
  throttled too, the query abstains with HTTP 200 `MODEL_TRANSIENT`. The abstention returns early, so the client's
  next request starts sooner, and throttles can cluster. derive.py then opens `summary.md` with **BEDROCK THROTTLED**
  (AWS/Bedrock InvocationThrottles, account-wide for the model ID) and **ABSTENTIONS**. Both are reported as measured
  and never re-tuned. The `answered_*` columns of `levels.csv` exclude the abstentions.
- **derive v12's per-minute line.** derive.py compares each calendar-minute synthesis Invocations Sum with
  `SYNTHESIS_FIRST_ATTEMPT_BOUND_PER_MINUTE` = 8, the d-query-load design bound. At 1 client and 6.4 s most load
  minutes hold 9 or 10 calls, so `summary.md` will show **SYNTHESIS CALLS ABOVE THE DESIGN BOUND** for most of them.
  For this design that line is expected and is not a throttle. The checks for this run are `maxInvocationsPerMinute`
  at most 10 and no BEDROCK THROTTLED. derive.py is unchanged, because work order 112 allows a change only when one is
  strictly required. A per-experiment bound would be a derive v13 and needs a human decision.
- **Other limits.** The question embedding gets about 9.4 calls per minute (voyage-4-lite, Tier 1 limit 2,000 per
  minute). There is one concurrent model call, far below the limiter's 8. r1 averaged 5,716 input and 1,219 output
  tokens per query, so the run uses about 65,000 tokens per minute at 9.4 calls. If the model has a tokens-per-minute
  quota, the runner does not read it (UNVERIFIED).

**Scale-out side.**
- **1 -> 2.** At 1 task, the per-target value is the ALB request count: 8-10 per calendar minute across r1's latency
  range. That is above 4 in every full minute, so the high request alarm (observed read-only on 2026-11-26: 3 of 3
  above 4) fires after 3 full minutes.
  Target tracking asks for min(2, ceil(1 x rate / 4)). At 9.4 per minute that is min(2, 3) = 2.
- **Latency bound.** A calendar minute holds at least floor(60 / L) requests. So every full minute stays above 4 (at
  least 5 requests) while L is 12 s or less. Above 12 s, minutes with 4 requests break the 3-minute run. The workflow
  deadline is 21 s.
- **No scale-in during the load.** At 2 tasks each task gets 4-5 requests per minute: 4.5-5 at r1's p50 and minimum,
  4-4.5 at its maximum. Target tracking keeps asking for ceil(2 x 4.7 / 4) = 3, which is capped at 2. Removing a task
  would give 8-10 > 4, so the policy will not scale in. The CPU policy cannot scale in alone.
- **The low request alarm** (observed read-only on 2026-11-26: 15 of 15 below 3.6).
  - **At r1's latency it cannot fire during the load.** 4-5 per task is above 3.6.
  - **This holds only while L is about 8.3 s or less.** At 2 tasks the per-task rate is 30 / L per minute, which
    stays at or above 3.6 only while L <= 8.33 s. Counted per calendar minute, every one of 15 minutes falls below 3.6
    only when each holds 7 requests or fewer, which needs L of about 8.6 s or more.
  - **For L of about 8.3-12 s, desired 1 can come earlier than the table's load end + 16-18 min.** The low alarm's 15
    minutes can be made of late-load minutes plus the empty minutes after the load. From about 10-11 s, it can already
    be in ALARM at load end, because the 2-task part of the load (from t = 5-7 min) then lasts 15 min or more.
  - **Target tracking still holds desired at 2 during the load.** Removing a task would give at least floor(60 / L)
    = 5 > 4 per minute at 1 task while L <= 12 s.
  - **Decision: the claim is scoped, and the go window is not narrowed.** A low alarm in that range moves only the
    scale-in timing, and moves it earlier, so it stays inside the observation window and gains margin against the
    tail cut from 9.5 s. It does not cause a scale-in during the load, and it does not affect the scale-out or the
    quota, which the go window protects. Read `scaleInAfterLoadEndS` together with the measured latency. A scale-in
    sooner than 16 min after the load end, at L above 8.3 s, is this effect, not a defect.
- **The request AlarmLow is in ALARM before the run.** It was re-read at 2026-11-26T18:49:43Z and had been in ALARM
  since 18:40:16Z (`docs/agent-runs/phase-15/precondition-check-d-query-scaling.md`, updated). That is the expected idle
  state with FILL(..., 0). query-api is already at its minimum of 1, and the first load minute (8-10 per task) returns
  the alarm to OK.
- **Cold start of the second task.** Its first requests may be slower (JVM and connection warm-up), and one could
  abstain at the 21 s deadline. Slower requests only lower the call rate. They show in the per-minute latency of
  `bedrock_per_minute.csv` and in the 2-task latency, and are reported, not removed.
- Idle traffic and health checks stay at 0 requests per target ("Why 4", "Idle traffic").

**Load duration and timing.** The load lasts 120 x L: 12.2 min at r1's minimum, 12.8 min at its p50 and 14.0 min at
its maximum, plus about 0.1 min of gaps between requests. The table gives the expected timing at the p50, with t = 0 at
the first request; brackets give r1's minimum to maximum. It rests on the alarm shape observed read-only on
2026-11-26 (high 3 of 3 above 4, low 15 of 15 below 3.6; `docs/agent-runs/phase-15/precondition-check-d-query-scaling.md`)
and on infra-engineer's estimates of the scale delays in agent-report-04, which are not observed:

| Event | Expected time |
|---|---|
| 3 full minutes above 4 per task | t = 3-4 min |
| desired count 2 | t = 3-5 min |
| second task running and healthy | t = 5-7 min |
| both tasks serve | t = 5-7 min to 12.8 min, about 6-8 min (5-7 min at 12.2, 7-9 min at 14.0) |
| during the load | no scale-in: 4-5 per task; removing one would give 8-10 > 4 |
| load ends | t = 12.8 min (12.2-14.0) |
| desired count 1 | t = 28.8-30.8 min, load end + 16-18 min (28.2-32.0); earlier only if L > about 8.3 s (see the low request alarm) |
| running count 1 | t = 30.8-32.8 min (30.2-34.0) |
| end of the tail | t = 37.8 min (37.2-39.0), plus one metric period: the window ends at about 38.8 min, about 6-8 min after running 1 |

- **Fit.** The run deadline is the run start plus 45 min (`deadline` in `scripts/run-experiment.sh`). In r1, the first
  request came less than 1 s after the start. The runner cuts the tail only when load end + 25 min + one 60 s period
  would pass the deadline. That happens only when the load takes more than 19 min (45 - 25 - 1), which needs a latency
  above 9.5 s. At r1's latency the window ends at about 38-40 min, which leaves 5-7 min.
- Between 9.5 s and 12 s, the tail is cut to 44 min minus the load end. At 12 s the latest expected running count 1
  (load end + 20 min = 24 + 20 = 44 min) lands on the window edge. So the scale-in observation has no margin at the top
  of the go window by the table's timing. The low-alarm effect above can bring the scale-in earlier in that range,
  which helps, but it is not relied on.

**Go window.**
- Go when d-query-load's level-1 answered p50 lies between the quota bound (about 6.0 s) and the scale-out bound
  (about 12 s), and the run showed no BEDROCK THROTTLED. Level 1 has this run's load shape: 1 closed-loop client on 1
  task.
- r1 measured 6,394 ms with no throttle, so the condition is **met**. It is 394 ms (6.6 %) above the quota bound, 5.6 s
  below the scale-out bound and 3.1 s below the 9.5 s at which the tail is cut.
- A p50 inside the window does not guarantee that every 10 successive latencies average at least 6.0 s. That is why
  the run states r1's level-1 minimum (6,099 ms), its overall minimum (6,009 ms at level 4) and the warm-up trend
  (about 6.2 s late in level 1), and why any throttle in the run is reported, not re-tuned. The window is kept at
  6.0-12 s; the scoping of the low-alarm claim above explains why its top is not narrowed.
- Outside the window, stop and report. Any change is a new manifest version and a human decision, never an adjustment
  during a run.

**Cost.**
- **Bound** (runner formula): 1 level x 120 requests x USD 0.10 = **USD 12.00**, unchanged.
- **Expected Bedrock, from r1's measured tokens:**
  - 182,912 input and 39,008 output tokens over 32 queries is 5,716 and 1,219 per query;
  - at USD 1 and USD 5 per million, that is USD 0.00572 + USD 0.00610 = USD 0.0118 per query;
  - 120 x USD 0.0118 = about **USD 1.42**. r1's own 32 queries cost USD 0.378 (an estimate).
- Retries add billed calls, and whether throttled calls are billed is UNVERIFIED. Voyage query embeddings are not
  metered.
- **Fargate:** the second task runs for about 26 min (t = 5-7 to 31-33 min), under USD 0.05.
- **D total:** bounds USD 3.20 + USD 12.00 = **USD 15.20**, within the accepted USD 18.40. Spent and expected: USD
  0.378 (r1) + about USD 1.42 = about **USD 1.80** of Bedrock.

**The write-up caveat: the second task adds no answer capacity.** The loop is closed with 1 client, so the rate stays
about 60 / L (9.4 per minute) whatever the task count. The Haiku quota is account-wide (10 per minute), so a second task
could not answer more even with more clients. The run measures the scaling mechanism: the scale-out and scale-in
timing, the request split between the tasks, and the latency at 1 and at 2 tasks. It is not a capacity gain, and the
write-up must say so.

**Preconditions for `d-query-scaling`:**
1. The services are bound to p15-10k-07, on the deployment that d-query-load r1 measured. The approval record's
   outputs file is `reports/deployments/20261126T075813Z-b4ac4421c8a4/outputs.json` (deploy 13), which has
   `SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID` run-ae9b974a... and `SCHOLARCHAIN_SERVICES_ER_RUN_ID` run-5ca9b969.... On
   another deployment, r1's latency is not evidence for the go window: re-measure with d-query-load first.
2. **Done (2026-11-26, read-only).** `service_autoscaling_request_target = 4` is deployed.
   `docs/agent-runs/phase-15/precondition-check-d-query-scaling.md` (the orchestrator, aws-mcp `DescribeScalingPolicies`)
   shows the request policy at target 4, scale-out cooldown 60 s and scale-in cooldown 300 s, and the CPU policy at
   target 60. agent-report-127 also shows autoscaling at 1-2 tasks. The run record must still show `request_target` 4.
   At a target of 10 the run would be option (iii-b) and show no scale-out.
3. **Done (2026-11-26, read-only).** The same file (aws-mcp `DescribeAlarms`) shows the managed alarms:
   - request high: GreaterThanThreshold 4, 3 evaluation periods;
   - request low: LessThanThreshold 3.6, 15 evaluation periods;
   - CPU high 60 (3 periods) and CPU low 54 (15 periods).

   DatapointsToAlarm was not returned, so it defaults to the evaluation periods: 3 of 3 high and 15 of 15 low. This
   matches the design. A change to the alarms or policies before the run needs a new read.
4. The go window is met (d-query-load r1: level-1 answered p50 6,394 ms, no BEDROCK THROTTLED).
5. query-api is at 1 task (desired and running) after 5 quiet minutes. embed-work is idle, there are no async query
   jobs, and there is no other Haiku use in the account during the run, because the design has no spare call in the
   busiest 60 s.
6. Assume the experiment-operator role just before the run, or use the decision-17 fallback, which the run record
   shows (r1 used it).

**Checks in the derived summary (after the run).**
- `requestTargetPerTaskPerMinute` 4, from the run record's `resourceLimits.serviceAutoscaling`.
- `scaleOutObserved` true and `scaleInObserved` true. `scaleInDuringLoad` false.
- `scaleInAfterLoadEndS`, read with the measured latency: about 16-18 min is expected. Sooner is the low-alarm
  effect when L is above about 8.3 s.
- The BEDROCK QUOTAS line shows L-CCA5DF70 = 10.
- `maxInvocationsPerMinute` is at most 10.
- `summary.md` opens with neither **BEDROCK THROTTLED** nor **ABSTENTIONS**. If either appears, it is reported as
  measured and never re-tuned.
- The line **SYNTHESIS CALLS ABOVE THE DESIGN BOUND** is expected for this design. derive v12 compares with
  d-query-load's bound of 8 (see "derive v12's per-minute line" above), so it is not a finding by itself.
- The answered latency at 1 and at 2 tasks, with the cold start of the second task in mind.

### Gate plan (which run shows what)

| Gate evidence | Run | Fallback |
|---|---|---|
| ECS scale-out and scale-in (query-api 1 -> 2 -> 1), unthrottled | **`d-query-scaling`** with target 4 | `b0-emr-scaling-sample-07` (EMR core-node addition, already committed run) |
| Latency and throughput at four concurrency levels at fixed capacity | `d-query-load` | none (its bound is the smallest of D) |
| Bedrock quota behaviour | both: derive opens `summary.md` with BEDROCK THROTTLED and ABSTENTIONS if anything was throttled | reported, never re-tuned |

## Experiment D design (step 1b)

> **Superseded by step 1e** (the section above). Kept as history: it assumed a quota of at least 30.

### Inputs

- Runner rules (`scripts/lib/experiment.sh`): `requestsPerLevel` is at least the largest level and
  at most 200. The cost bound is levels x requestsPerLevel x USD 0.10, and it may not exceed
  USD 25. So levels x requestsPerLevel is at most 250.
- Autoscaling (infra-engineer, work order 02 as repaired in repair 01, `infra/terraform/autoscaling.tf`
  and `infra/terraform/README.md` "G2, ECS autoscaling"):
  - query-api has min 1 and max 2 tasks.
  - Request policy: target tracking on the metric math `FILL(RequestCountPerTarget, 0)` (Sum per
    minute, query-api's own target group), target 10 requests per task per minute, **scale-in
    enabled**.
  - CPU policy: target 60 %, scale-in enabled.
  - Application Auto Scaling scales in only when **both** policies are ready to scale in. While the
    total load is above 10 requests per minute, the request policy keeps asking for 2 tasks, so the
    service does not scale in during the load (the step 1b risk R1 is fixed).
  - Cooldowns: 60 s out, 300 s in.
  - The managed high alarm is assumed to need 3 of 3 one-minute datapoints above target, and the low
    alarm 15 of 15 (both UNVERIFIED). Read them after the apply with `aws cloudwatch describe-alarms
    --alarm-name-prefix TargetTracking-service/scholarchain-course-cluster/query-api` (read-only).
  - The run record carries the output `service_autoscaling` as `resourceLimits.serviceAutoscaling`,
    now with `follows_load` and `request_metric`. derive.py shows both in `queryLoad.scaling`.
- Observed latency: the Phase 14 smoke query took **15.8 s** for the same question in SYNC mode
  (`reports/deployments/20261119T062510Z-eff5f23a9e4b/deployment-report.md`). It made one Haiku
  call of 11.7 s, with 5785 input and 1339 output tokens. That is one sample.
- Service limits (`infra/config/scholarchain-config-course.yaml`):
  - `operations.maxConcurrentLlmCalls` is 8, but **no runtime code enforces it** (step 1c
    correction). It is parsed in `modules/core/.../config/ScholarChainConfig.scala` and read
    nowhere in `modules/rag` or `modules/services` main code. The step 1b claims that "5 clients
    stay under 8 concurrent LLM calls" and "level 16 makes 8 LLM calls at once" were wrong.
  - `operations.synchronousDeadlineMs` is 21000. A slower workflow abstains at the deadline.
  - Query `dependencyConcurrency` is 16, with `dependencyQueue` 64. This workflow bulkhead is
    the real per-task limit on concurrent workflows, and so on concurrent Haiku calls.
- Bedrock quotas, us-east-1 (read-only by the orchestrator, decision-02): see the next section.

### Arithmetic

Each client sends its requests one after another. With c clients and latency L seconds, the
request rate is c x 60 / L per minute. A level of R requests lasts R x L / c seconds.

**One run cannot do both jobs within the rules.** Four levels allow at most 62 requests per
level. The ramp 1, 2, 4, 8 x 62 with no pause would keep the rate above target for about
62 x 15.8 / 4 + 62 x 15.8 / 8 = 367 s, which is enough. But:

- level 1 alone would take 62 x 15.8 = 980 s (16 minutes);
- the cost bound would be USD 24.80, which is nearly the schema maximum;
- removing the pauses blurs the per-level CloudWatch windows;
- the last levels would run on 2 tasks, which mixes the concurrency effect with the scaling effect.

So D is split into two manifests.

**Part 1, `d-query-load` (sweep at fixed capacity):** levels 1, 4, 8, 16 x 16 requests, 120 s
pauses.

| Level | Requests per client | Expected duration | Rate |
|---|---|---|---|
| 1 | 16 | 16 x 15.8 = 253 s | 3.8 per minute |
| 4 | 4 | about 64 s | about 15 per minute, for about one minute |
| 8 | 2 | about 40 s | about 24 per minute |
| 16 | 1 | about 21-25 s | 16 concurrent workflows and Haiku calls on one task; some may reach the 21 s deadline |

- No scale-out can come from the request policy. A level sends 16 requests, so at most one minute
  can exceed 10 requests (two minutes above 10 would need 22). The 120 s pauses separate the
  levels.
- Expected about 13 minutes. Worst case 29 minutes: 23 sequential requests at the 60 s client
  limit, plus the pauses.
- Bound: 4 x 16 x USD 0.10 = **USD 6.40**. Expected Bedrock cost: 64 x USD 0.0125 = **about
  USD 0.80**.

**Part 2, `d-query-scaling` (scale-out and scale-in):** one level of 5 clients x 120 requests, then
`scaleInTailMinutes` 25.

- Rate: 5 x 60 / 15.8 = **19.0 requests per minute**, 1.9 x the target.
- Duration: 24 x 15.8 = **379 s** (6.3 min). That gives at least 5 full minutes above the target,
  and the high alarm needs 3.
- Robustness:
  - If latency rises to the 21-25 s deadline cap, the rate is still 12-14 per minute for
    8-10 minutes.
  - 5 concurrent workflows are well under the bulkhead of 16, so none queues in the service.
  - 4 clients would give only 9.6-11.4 per minute at the cap, which is too thin. 6 or more clients
    would cost more requests for the same duration.
- Expected timing under the repaired policy (infra-engineer, agent-report-04 and
  `infra/terraform/README.md`; t = 0 at the first request; it rests on the UNVERIFIED alarm shape
  3 of 3 and 15 of 15):

  | Event | Expected time |
  |---|---|
  | desired count 2 | t = 3-5 min |
  | second task running and healthy | t = 5-7 min, close to the end of the load at 6.3 min |
  | during the load | no scale-in: at 2 tasks each serves 9.5 per minute, and removing one would give 19 > 10 |
  | desired count 1 | t = 22-24 min (load end + 16-18 min) |
  | running count 1 | t = 24-26 min |
  | end of the tail | t = 31.3 min, plus one metric period: about 5-7 min of margin |

  - **The second task may come up only as the load ends**, so it may serve little or no traffic.
    desired 2 is still observed. derive.py's `scaleInDuringLoad` is expected to stay false.
  - If the deployed low alarm needs more than 15 datapoints, the margin shrinks by the difference.
    Check `describe-alarms` before the run.
  - The 25 minute tail sends no request. maxDurationMinutes 45 holds the load, the tail and one
    metric period. The runner cuts the tail only if the load takes more than 19 minutes.
  - At the deadline-capped latency (21-25 s), 5 clients still send 12-14 per minute, so the same
    sequence holds.
- Bound: 1 x 120 x USD 0.10 = **USD 12.00**. Expected Bedrock cost: 120 x USD 0.0125 = **about
  USD 1.50**.
- Leaner option if the human wants a lower ceiling: 5 x 100 requests (5.3 min of load, bound
  USD 10.00). With fewer than about 4 full minutes above target, a scale-out is not reliable.

**Real cost versus the declared bound.** USD 0.10 per question is the runner's ceiling: 24000 input
and 2048 output tokens, up to 3 Haiku calls. The expected cost per question uses the smoke query's
tokens at the Claude Haiku 4.5 list prices of USD 1 and USD 5 per million tokens (UNVERIFIED for
this account): 5785 x 1e-6 + 1339 x 5e-6 = **USD 0.0125**. Two retries per request would triple
it. The question embedding (Titan V2, USD 0.02 per million tokens) and the DynamoDB, S3 Vectors,
ALB and CloudWatch costs are each under USD 0.01 for a run. `derive.py` recomputes the Bedrock
estimate from the run's `InputTokenCount` and `OutputTokenCount` sums. Those series are
account-wide per model ID.

## Bedrock quotas and experiment D (step 1c)

### Quota values (decision-02)

The orchestrator read these with Service Quotas ListServiceQuotas (bedrock, us-east-1). The
listing was partial (NextToken present), and the in-region on-demand Haiku 4.5 quotas were not
on the first page. infra-engineer then read L-CCA5DF70 with GetServiceQuota (read-only,
2026-11-19, agent-report-04): the **applied** value in this account and Region is **10**.

| Quota | Code | Value | Adjustable |
|---|---|---|---|
| Cross-region model inference requests per minute, Claude Haiku 4.5 | L-CCA5DF70 | 10 | yes |
| Cross-region model inference tokens per minute, Claude Haiku 4.5 | L-58BE175A | 5,000,000 | yes |
| Global cross-region requests per minute, Claude Haiku 4.5 | L-E5084BBA | 10 | yes |
| Global cross-region tokens per minute, Claude Haiku 4.5 | L-9A11C666 | 5,000,000 | yes |
| On-demand requests per minute, Titan Text Embeddings V2 | L-26C560CE | 60 | **no** |
| On-demand tokens per minute, Titan Text Embeddings V2 | L-DE641971 | 300,000 | **no** |

The synthesis model is `us.anthropic.claude-haiku-4-5-20251001-v1:0`, the US geographic
cross-region profile (Phase 14 deployment report). It therefore counts against **L-CCA5DF70**.
The global quotas apply to `global.` profiles, which ScholarChain does not use (inference).

### Bedrock calls per SYNC query (from the code and the Phase 14 smoke evidence)

| Call | Count per query | Source |
|---|---|---|
| Haiku 4.5 answer synthesis | 1 when it succeeds; at most 3 (`operations.maxWorkflowRetries` 2 + 1) | `modules/rag/.../workflow/Synthesis.scala` (the only `StructuredCaller`), `ModelPort.scala` `StructuredCaller.call` |
| Haiku 4.5 claim verification | 0. Verification is deterministic (`ClaimVerifier.verify`); `models.verificationModel` is not invoked | config comment above `models:`; smoke: 1 invocation in total |
| Titan V2 question embedding | 1 | `modules/rag/.../context/SemanticContextBuilder.scala` `retrieve` |
| Query planner and other agents | 0 model calls | `CollaborationWorkflow.scala` builds one `AnswerSynthesisAgent` |

Retries in detail:
- The Bedrock SDK client has SDK retries disabled (`AwsRetryStrategy.doNotRetry()`,
  `modules/storage/.../aws/AwsClients.scala`). Only the `StructuredCaller` retries.
- `StructuredCaller` starts another attempt only while the time left before the 21 s workflow
  deadline is at least as long as the attempt just made.
  - After a normal attempt of about 11.7 s, starting about 1.8 s in, about 7.5 s are left. So an
    invalid answer is not retried, and an answered query makes **exactly 1 Haiku call**. The smoke
    query showed Invocations 1 and no throttles.
  - A throttled attempt fails in milliseconds, so it **is** retried at once, with **no backoff**,
    up to 3 attempts in total.
- When all attempts fail, the workflow does not return an error. It persists an audited
  abstention (`MODEL_TRANSIENT`), and the API answers **HTTP 200** (`CollaborationWorkflow.scala`
  synthesis-failure branch, `AnswerPolicy.abstain`). The workflow circuit breaker does not count
  it as a failure.
- A Titan throttle fails the semantic retrieval only. The workflow continues without semantic
  context and records the issue `SEMANTIC_UNAVAILABLE` (`Evidence.scala`).

### Haiku demand versus 10 requests per minute

This table describes the **step 1b manifests**, which step 1e replaced. For the current manifests, see the step 1e
section: at most 8 first attempts in any minute, plus retries (step 1f).

| Run | Haiku calls per minute when every query is answered | Fits under 10? |
|---|---|---|
| `d-query-scaling` (5 clients) | 19 at 15.8 s; 25 if latency falls to 12 s | **no** |
| `d-query-load` level 1 | 3.8 | yes |
| `d-query-load` level 4 | 16 calls in about 64 s | **no** |
| `d-query-load` level 8 | 16 calls in about 40 s | **no** |
| `d-query-load` level 16 | 16 calls within seconds | **no** |

**A scale-out from answered queries alone is not possible at 10.** The request policy needs more
than 10 ALB requests per task per minute for 3 consecutive minutes, which is at least 33 requests.
Each answered query makes one Haiku call, and the quota allows 30 in 3 minutes. Any manifest that
stays under 10 Haiku calls per minute also stays under the request target.

### What a run at 10 requests per minute would measure

The clients are a closed loop: each sends its next request as soon as the last one returns.
- About 10 queries per minute are answered in about 15.8 s each.
- The rest are throttled. They make 3 attempts without backoff and end in about 3-4 s as HTTP 200
  abstentions. This time is an estimate: about 1.8 s before synthesis plus the audit and answer
  writes (UNVERIFIED).
- So throttling makes the clients **faster**, and the ALB request rate **rises**. Estimate for
  `d-query-scaling`:
  - 5 clients have 300 client-seconds per minute;
  - 10 answers x 15.8 s = 158 s;
  - the remaining 142 s / 3.5 s gives about 40 abstentions;
  - so about 50 requests per minute, and the 120 requests last only about 2.4 minutes.
  - With the repaired policy's timing (desired 2 at about 3-5 minutes, the second task healthy
    about 2 minutes later), the second task would come up **after** a 2.4-minute load has ended,
    so it would serve no load traffic (estimate).
- **The ALB request rate still drives a scale-out.** ALB counts every request, whatever the
  answer. A 2.4-minute load at about 50 per minute puts more than 10 requests into each of 3
  consecutive one-minute datapoints, wherever it starts within the minute. The alarm can fire after
  the load has ended, and desired 2 would still follow. The margin is thin, and the alarm shape is
  UNVERIFIED.
- But the data would mean something else:
  - **Latency:** a mix of about 15.8 s answers and about 3.5 s abstentions. p50 would fall as the
    load rises, so it describes the quota, not service capacity.
  - **Errors:** about 0, because abstentions are HTTP 200. Since repair 01, `requests.csv` records
    `abstained` and `abstention_code` per request (`scripts/run-experiment.sh` owns that format),
    so derive.py v4 separates them: `answered`, `abstained`, `answered_p50_ms` ... in `levels.csv`,
    and `abstention_codes.csv`. The summary opens with **BEDROCK THROTTLED** (AWS/Bedrock
    `InvocationThrottles`), the applied quota (**BEDROCK QUOTAS**) and **ABSTENTIONS**, and
    `bedrock_per_minute.csv` puts answered and abstained completions next to the throttles.
  - **Throughput:** the all-request throughput is higher than at an adequate quota, because fast
    abstentions are counted. `answered_throughput_rps` counts answers only.
  - **The scale-out adds no answer capacity.** The quota is account-wide, so a second query-api
    task cannot answer more queries.
  - **Titan:** about 50 question embeddings per minute, near the 60 per minute limit that cannot be
    raised. A Titan throttle silently drops the semantic context.
  - **Bedrock cost:** throttled calls are not billed (UNVERIFIED), so the cost falls to at most
    about 10 answers per minute.

### Recommendation: (a) request a quota increase

> **Not taken.** decision-03 ("the haiku quota is fine") and decision-04 (adapt D to the quota) keep L-CCA5DF70 at
> 10. Step 1e above replaces this recommendation, b1 and b2. The text is kept as history.

The human requests an increase of **L-CCA5DF70** (Cross-region model inference requests per minute
for Anthropic Claude Haiku 4.5, us-east-1) to **50**.
- **Minimum useful value: 30.** It covers the planned peaks: about 19-25 per minute for
  `d-query-scaling`, and 16 calls within a minute for sweep levels 4 to 16.
- **50 gives 2 x the 25 per minute peak.** That covers a lower-latency run, and a retry when a
  first attempt is short.
- **Tokens need no increase.** 50 x (24,000 input + 2,048 output tokens at most) = 1.3 million per
  minute, under the 5,000,000 of L-58BE175A.
- **Titan is not affected.** With answered queries, `d-query-scaling` makes about 19-25 embeddings
  per minute, under 60.
- **Run D only after Service Quotas shows the new value** (a read-only GetServiceQuota). Since
  repair 01 the runner also reads the quotas named by the output `experiment_bedrock_quota_codes`
  (default L-CCA5DF70) into `bedrock-quotas.json` and `resourceLimits.bedrockQuotas`. The read is
  soft: a failure is a `collectionErrors` entry. derive.py shows the value, or why it is missing,
  in the **BEDROCK QUOTAS** line at the top of `summary.md`. Record the confirmed value in the phase
  evidence as well.
- The increase is free, but AWS may take days or refuse it.
- The accepted D bounds stay **unchanged**: USD 6.40 and USD 12.00. No manifest parameter changed.

**If the increase is refused**, there are two choices. Both need a human decision, and neither is
prepared as a manifest, so that nothing can be approved by mistake:
- (b1) Re-size the sweep to stay under 10 calls in every minute: levels 1, 2, 4, 8 x 8 requests,
  120 s pauses. Each level makes at most 8 Haiku calls, and the bound is USD 3.20 (lower than
  accepted). This needs a new reviewed manifest version.
- (b2) Run `d-query-scaling` unchanged and report it as a scale-out under Bedrock-throttled load.
  It shows the request-count policy working, but the latency and throughput are not service
  capacity (see above).

A request target lowered to fit the quota would be an infrastructure change for infra-engineer and
the human to decide. experiment-engineer does not propose tuning production configuration to
produce a result.

## Experiment-operator session (repair 01)

Source: `infra/terraform/README.md` "Experiment-operator session", agent-report-04 R-a.
- The runner cannot refresh an MFA session without a prompt, so **a run must finish inside one
  session**.
- The `experiment_operator` role's `max_session_duration` is now 7200 s (2 hours).
- The manifest schema bounds `maxDurationMinutes` at **1..100** (it was 1..720). That leaves
  20 minutes of the 2 hours for the gates, the final CloudWatch export and the record.
  `failure-recovery` `observeMinutes` must not exceed `maxDurationMinutes`, so it is at most 100.
- The AWS CLI profile must ask for the long session: `duration_seconds = 7200` (the CLI default is
  3600), with `role_arn` = output `experiment_operator_role_arn`, `mfa_serial`, Region us-east-1.
- **Role chaining caps any session at 1 hour.** The full 2 hours need a source profile with IAM
  user credentials. With an IAM Identity Center (SSO) or other assumed-role source, the session is
  1 hour.
- The longest current manifest is 45 minutes (`d-query-scaling`); `d-query-load` is 30 minutes since step 1e. They
  fit a 1-hour session only if it is fresh: **assume the role right before the run.** Every manifest is valid under
  1..100.

## derive.py v4 (step 1d)

Changes for the repair 01 runner (agent-report-04, "SCHEMA AND RUNNER CHANGES"):

| Runner change | derive.py v4 |
|---|---|
| `requests.csv` columns 10 and 11, `abstained` and `abstention_code` | The header must be exactly the 9-column or the 11-column format. Per level: `answered`, `abstained`, `outcome_unknown` (a 2xx reply without the boolean), answered and abstained percentiles, `answered_throughput_rps` and `abstained_throughput_rps`; `abstention_codes.csv`; answered and abstained per minute in `requests_per_minute.csv` and `bedrock_per_minute.csv`. A malformed abstention field stops the derivation |
| Older 9-column files | Still read. Answered and abstained are empty (not recorded, never 0). `summary.md` opens with **REQUESTS.CSV FORMAT** and `notMeasured` names the gap |
| `runIds.requestOutcomes` | Recomputed with the runner's definitions (http200 = status 200; answered and abstained by the column) and compared: `queryLoad.requestOutcomes.agree` |
| `bedrock-quotas.json`, `resourceLimits.bedrockQuotas` | **BEDROCK QUOTAS** line at the top of `summary.md`, right after BEDROCK THROTTLED: each code, name and value, or the reason it is missing (read failed, or a runner older than repair 01). `queryLoad.bedrockQuotas` also says whether the raw file and the run record agree |
| `runIds.mapreduceJobHistoryFilesAttempted` versus `mapreduceJobHistoryFiles` | `jobCounters.mapreduceJobHistory`: files kept, files attempted, not kept, job-history collection errors, and `totalsComplete`. False adds "part of the MapReduce job history" to `emr.notCollected`. Files skipped by the size or count bound are not attempted; they appear only in `collectionErrors` |
| `job-counters.json` `hadoop.outputCounterPolicy`, per-stage `rejectedRecords` and `outputCounter` | derive recomputes each stage from `hadoop-pipeline-report.json` under `hadoop-stage-output-counters-v1` (the runner's patterns) and compares per stage (`runner_agrees` in `hadoop_stage_counters.csv`, `runnerHadoopStagesAgree`). **No dependence on `OUTPUT_RECORDS`** (no Hadoop job defines it). Rejected counts only `REJECTED` or `<dataset>.REJECTED`, not `DERIVED_REJECTED` |
| `service_autoscaling` `follows_load`, `request_metric` | `queryLoad.scaling.followsLoad`, `followsLoadNote` and `requestMetric`. `requests_per_target.csv` still approximates the policy metric from ALB `RequestCount`, because the runner does not export `RequestCountPerTarget` |
| `maxDurationMinutes` 1..100 | Not read by derive. Every manifest is within the bound |

In step 1d derive v4 was also checked against the runner's own
`sc_experiment_job_counters` and `sc_experiment_request_outcomes` on the same synthetic input. Those
are pure jq and awk functions, run locally without AWS. All six stages and the outcome counts
agreed.

## derive.py v5 (Phase 15 repair 02)

Fixes for review-report-02 findings M2 and M3. No raw format changed.

| Finding | derive.py v5 |
|---|---|
| M2: `--out` inside another experiment's raw tree | Refused when the resolved output path (realpath, so through symlinks and `..`) has the components `experiments/<id>/raw` anywhere. Before v5 only the derived run's own experiment was refused. The refusal happens before anything is written |
| M3: paired series | A sum or ratio of two CloudWatch series uses a timestamp only when **both** series have a datapoint. The skipped timestamps are counted, and a missing value is never read as 0 |
| SQS backlog and drain (C) | backlog = Visible + NotVisible only where both are present (empty in `queue_timeline.csv` otherwise). Visible = 0 with no NotVisible datapoint no longer marks the queue drained. `embedding.backlogPairedTimestamps`, `backlogTimestampsSkippedOneSeriesMissing` |
| Per-target request rate (D) | Empty, and never above target, when RunningTaskCount has no datapoint for the ALB minute or its level is 0 (before v5 such a minute counted as 1 task). `queryLoad.scaling.perTargetPeriodsComputed` and `perTargetPeriodsSkipped` (`albWithoutRunningTaskCount`, `runningTaskCountWithoutAlb`, `runningTaskLevelZero`) |
| EMR cost integral (A, B) | Core + Task only at paired timestamps. `cost_estimate.json` gains `pairedTimestamps`, `timestampsSkippedOneSeriesMissing` and `integralIsLowerBound` (true when any timestamp was skipped, because its period is omitted; **replaced in v6** by `integralOmitsPeriods` and the coverage fields, see below). With no paired timestamp, for example an empty TaskNodesRunning series, the labelled fallback is used: the requested CORE/TASK count at collection x lifetime. `emr.costIntegralTimestampsSkippedOneSeriesMissing` |
| EMR provisioned series fallback | When TotalNodesRunning is empty, the CoreNodesRunning + TaskNodesRunning scale events use paired timestamps only. `emr.provisionedTimestampsSkippedOneSeriesMissing` (null when TotalNodesRunning is used) |
| Bedrock estimate (D) | `estimatedUsd` is empty unless both the InputTokenCount and the OutputTokenCount series have datapoints |

The self-test has 24 cases: one for M2 and three gap tests for M3, each of which fails if its fix is
reverted.

## derive.py v6 (Phase 15 step 1e, review-report-03 N2)

The v5 flag `integralIsLowerBound` was false when no timestamp was skipped, even if the paired periods covered only
part of the cluster lifetime (for example a leading period before EMR publishes). It also claimed a lower bound that
the per-period Maximum does not support. No raw format changed. The generator is now
`scholarchain-experiment-derive-v6`.

| `cost_estimate.json` field | Meaning |
|---|---|
| `clusterLifetimeSeconds` | EndDateTime - CreationDateTime |
| `integralCoveredSeconds` | Seconds of the lifetime covered by the paired periods: the union of [t, t + period), each clipped to the lifetime |
| `integralCoverageFraction` | covered / lifetime |
| `integralOmitsPeriods` | **true** when a timestamp was skipped (only one series) **or** the coverage is below the lifetime. null for the labelled fallback (requested count x lifetime), where coverage does not apply |
| `integralBoundNote` | The omission makes the integral lower only than the **Maximum-per-period integral** over the full lifetime. Each term is the period's CloudWatch Maximum held for the whole period, which can overstate node-seconds, so the figure is **not** a bound on the real worker-hours or cost. The `method` text says the same |
| `integralIsLowerBound` | Removed |

`summary.json` `emr` gains `costIntegralCoverageFraction` and `costIntegralOmitsPeriods`. Two new tests: the
reviewer's failure input (paired datapoints only at T0+600, +900 and +1200 s of a 1500 s lifetime: covered 900 s,
fraction 0.6, flag true with 0 skipped timestamps) and a full-coverage control (flag false, coverage 1). The gap test
now also expects 900 of 1500 s covered. The fallback test expects null coverage fields. The self-test has
**26 cases**. Three reverts in scratch copies were each caught: the v5 flag, coverage not clipped to the lifetime,
and a fallback that claims completeness.

This must be in place before experiment A's derived cost figures are reported (gate-summary, accepted residual N2).
The independent `instanceTimelineEstimate` (emr-instances.json) is unchanged.

## derive.py v7 (Phase 15 step 1f, review-report-05 finding 1)

The D call bound counts first attempts: a reply rejected or a call failed in under about 9.6 s is retried at once,
up to 2 times, so the Bedrock minutes can hold more than 8 calls without any manifest change. derive.py v7 makes
that visible next to BEDROCK THROTTLED. No raw format changed. The generator is now
`scholarchain-experiment-derive-v7`.

| `summary.json` `queryLoad.bedrockSynthesis` field | Meaning |
|---|---|
| `firstAttemptBoundPerMinute` | 8, the D design value (`SYNTHESIS_FIRST_ATTEMPT_BOUND_PER_MINUTE`); not an environment value, the applied quota is in BEDROCK QUOTAS |
| `maxInvocationsPerMinute` | Largest 60 s `Invocations` Sum of the synthesis model. null when the series is empty or its period is not 60 s |
| `minutesAboveFirstAttemptBound`, `minutesAboveFirstAttemptBoundUtc` | Minutes whose Sum is above 8 (8 itself is within the bound). null under the same condition |
| `firstAttemptBoundNote` | States the D design bound (8 first attempts per minute; retries of attempts rejected or failed in under about 9.6 s can add more) and the method: calendar-minute Sums, null unless the series has 60 s periods, so a minute at or below 8 does not prove every sliding 60 s window was; throttled attempts are in `InvocationThrottles`. It does not state the scope |
| `scope` | States that the series is AWS/Bedrock per model ID for the whole account in the metric window (other callers count too), and that the cost is an estimate at list prices |

`summary.md` adds a **SYNTHESIS CALLS ABOVE THE DESIGN BOUND** line after BEDROCK THROTTLED when any minute is above 8.
That is a measured comparison, not a cause: retries, faster first attempts and other callers in the account can all add calls. One new test
(8 within, 9 above, a 300 s series and an empty series both null) and assertions in the two existing Bedrock tests.
The self-test has **27 cases**. Two reverts in scratch copies were each caught: `>=` instead of `>`, and dropping the
60 s period check.

Phase 15 repair 04 (review-report-06 finding 3) reworded the summary.md line only: it no longer says that retries
or other callers *added* calls, but that "retries, faster first attempts or other callers can add calls; this is a
measured comparison, not a cause". No `summary.json` field, CSV, plot or raw format changed, and no derived output
had been produced under v7 yet (there are no raw runs), so the generator stays `scholarchain-experiment-derive-v7`.
The Bedrock bound test now asserts the full line and that "added calls" is absent; still 27 cases.

## derive.py v8 (Phase 15 work order 14)

The counters that size the 10K and 50K runs, and B's option (a) go/no-go, from raw files the runner already
collects. No raw format changed and no runner change is needed. The generator is now `scholarchain-experiment-derive-v8`.

| Item from the work order | Decision | Source in the raw files |
|---|---|---|
| `orcid.INPUT_SPLITS` | **Added** (A, B): checks that H-1 ran ORCID in a bounded number of map tasks | `hadoop-pipeline-report.json` normalize counters (also `orcid.INPUT_RECORDS`, `.ACCEPTED`, `.REJECTED`) |
| ER preflight and resources lines | **Added**, best-effort: parsed from any string of `execution-history.json`, so they appear when the ER stage record surfaces them in any field (it now does, as `erStderr`, agent-report-26). Otherwise "not collected". When present, they are checked against the Hadoop counters (`erPreflightAgreesWithHadoopCounters`) | `execution-history.json` |
| `exportRecordsDeclared` | **Added** as its equivalent: the five datasets' recordCount from the Spark run report. The Spark exporter checks that the load export holds the Parquet count | `spark-run-report.json` |
| ER blocking and candidate counters (agent-report-22 Q4) | **Added**: they are the projection's input | `hadoop-pipeline-report.json` blocking, candidates and identifiers counters and stats; `mapreduce-job-events.jsonl` (blocking job MAP_OUTPUT_RECORDS); `emr-steps.json` (ER step time) |
| `embeddingSelection.selected` and `.shortfall` | **Not added**: in no raw file (RAG run manifest). C uses `messagesSent`, one message per unit | listed in `scaleInputs.notCollected` |
| loader `storeCalls` | **Not added**: in no raw file (loader task output), and no experiment measures loader throughput | listed in `scaleInputs.notCollected` |

New outputs for kinds A and B:
- `er_scale_counters.csv`: the normalize ORCID and `written.*` counters, every blocking, candidates and identifiers
  counter, and the stats values. The stats witness keys stay in the raw file.
- `summary.json` `scaleInputs`: also covers b0, whose older report gives nulls for the new counters.
- For A only: `burstProjection`, with `measured10k`, `linear`, `quadraticSensitivity`, the ER step time x 5 and x 25,
  the export total x 5 against 2,500,000, `linearVerdictOk` and `allConditionsMet`. `allConditionsMet` is null, never
  true, when an input is missing. The **BURST PRECONDITION** line opens A's `summary.md`.

The preflight constants mirror `MemoryPreflight.scala` (2400, 6000, 1.5, er-memory-preflight-v1; superseded by v2 in
derive v9, below). A test reads that
file and `ResolveCli.scala` (read-only) and fails if the constants or the line formats drift. A new preflight version
therefore needs a new derive version.

The self-test has **30 cases**. The new ones:
- the full projection with hand-computed bytes: OK at 11.73 GiB linear, INSUFFICIENT for the quadratic sensitivity at
  38.56 GiB;
- a LOW_HEADROOM case that fails the rule, and a disagreeing preflight line;
- missing inputs (no preflight line, a failed ER step, an export dataset missing, a placeholder Hadoop report) and B
  with no projection;
- the preflight mirror's boundaries and its drift check against the Scala sources.

Five reverts in scratch copies were each caught:
- `>` instead of `>=` for OK;
- the quadratic factor set to 5;
- every Spark dataset counted;
- an unknown input treated as met;
- repeated preflight lines not de-duplicated.

## derive.py v9 (Phase 15 work order 30)

entity-resolution-engineer recalibrated the ER memory preflight on the real 10K run (work order 28,
agent-report-59): `er-memory-preflight-v2`, 3250 bytes per candidate and 7800 per mention (v1: 2400 and 6000),
headroom 1.5 unchanged. The line format and the verdict rule are unchanged apart from the version token. The
generator is now `scholarchain-experiment-derive-v9`. No raw format changed, and no derived output exists yet (no raw
run is committed), so nothing is re-derived.

| Item | v9 behaviour |
|---|---|
| Preflight versions | `ER_PREFLIGHT_COEFFICIENTS` maps each known version token to its coefficients: `er-memory-preflight-v1` (2400, 6000, 1.5), `er-memory-preflight-v2` (3250, 7800, 1.5). The current version (`ER_PREFLIGHT_CURRENT`) is v2 |
| Preflight line | Read by its version token. The line's numbers are kept as printed, and `liveFloor` and `recommendedXmx` are recomputed from its candidates and mentions with **that version's** coefficients, at the 2 decimals the line prints (Java `%.2f`, half up). `scaleInputs.erPreflight` gains `version`, `liveFloorGiBByVersionCoefficients`, `recommendedXmxGiBByVersionCoefficients` and `consistentWithVersionCoefficients`. A decimal comma (JVM default locale) is read as a point |
| Unknown version | A line whose token is not known is **refused**: its numbers are not interpreted, it is listed in `scaleInputs.erPreflightUnknownVersions`, `summary.md` opens with **ER PREFLIGHT VERSION UNKNOWN**, and A's `burstProjection` is refused (`projectionRefused` set; `measured10k`, `linear`, `quadraticSensitivity` and `allConditionsMet` null), because the ER code is then newer than the mirror. A known token with another body format is listed in `erPreflightMalformedVersions` and not interpreted |
| Inconsistent line | `erPreflightConsistentWithVersionCoefficients` false, and a **ER PREFLIGHT LINE INCONSISTENT** line in `summary.md` (for example a v2 token with v1 numbers) |
| Burst projection (A) | Always through the current version (v2), the preflight the next run's ER applies, whatever version the run's own line names. New fields `preflightVersion`, `preflightCoefficients` and `runPreflightVersions`. The BURST PRECONDITION line names the version. At the same counts v2 needs 1.30 (mentions) to 1.35 (candidates) times the v1 heap, so a 10K run that projected OK under v1 can project LOW_HEADROOM under v2 (the self-test shows one) |
| Other new fields | `scaleInputs.erPreflightVersions` (in event order) and `erPreflightVersionPolicy` |

The mirror test pins the current version, its three coefficients and the line format against `MemoryPreflight.scala`
(read-only), checks that the Scala calibration counts give the floor its documentation states (3,828,338,800 bytes),
and pins the frozen v1 history (2400, 6000, 1.5).

Limits:
- The verdict of a parsed line is not re-checked: `maxHeap` is printed rounded to 2 decimals, so the exact heap is
  unknown.
- ~~Until infra-engineer updates `infra/emr/steps/scholarchain-stage.sh` (its `ER_PREFLIGHT_RE` accepts only the v1
  token, agent-report-59), a v2 run's stage record has `erStderr.memoryPreflight` null.~~ Resolved (work order 86
  check): the stage script's `ER_PREFLIGHT_RE` accepts any `er-memory-preflight-v<N>` token (line 543), and
  p15-10k-07's ER stage record carries the v2 line verbatim.
- One real data point calibrates v2 (agent-report-59). The projection inherits that weakness.

The self-test has **33 cases**. New or changed: a v1 line read with v1's coefficients (end to end and direct), a v2
line read with v2's coefficients (the real 10K line, a v2 token with v1 numbers, a decimal comma, Java half-up
rounding), an unknown version refused (line and projection, `summary.md` flags, a changed body format, a malformed
known-version line, the refusal message not taken as a line), the burst projection recomputed under v2 (OK at 11.08 GiB
linear, LOW_HEADROOM for the v8 fixture's counts), and the mirror test on v2. Each of the three new cases, the mirror
test and the burst test fail against derive v8. Seven mutants in scratch copies were each caught:
- every line read with the current coefficients;
- an unknown version read as the current one;
- the projection not refused on an unknown version;
- the v2 coefficients reverted to 2400 and 6000;
- Python rounding instead of Java half up;
- the decimal comma not accepted;
- the current version left at v1.

## derive.py v10 (Phase 15 work order 86)

The current system made three derived statements stale or silent. No raw format changed and no runner change is
needed. The generator is now `scholarchain-experiment-derive-v10`. No derived output exists yet (no raw run is
committed), so nothing is re-derived.

| Item | v10 behaviour |
|---|---|
| A FAILED source run (C on p15-10k-05) | `summary.md` opens with **PIPELINE EXECUTION <status>** when the measured pipeline execution (`execution.json` status) is not SUCCEEDED, for every pipeline kind. It names the execution and states that this is the source run's status, not the collection's. Before v10 the status appeared only in the `execution` table |
| Embedding model series (C) | `summary.json` `embedding` gains `embeddingModelSeries` (the `bedrock embedding ...` labels in the export), `embeddingModelInvocations` and `embeddingModelThrottles` (Sums; null when the series is absent or empty, never 0) and `embeddingModelCallsNote`. With the voyage provider the runner requests no AWS/Bedrock series, and the note says that the model calls are not measured here |
| `burstProjection.rule` (A) | States that the projection is independent of the heap the 10K run used (6 GiB on p15-10k-07) and is judged at the 50K ER heap of 12 GiB, which since work order 22 needs a primary node larger than m5.xlarge. The v8 wording "run the 50K input on the m5.xlarge primary only when" is removed. The rule itself and every number are unchanged |

The self-test has **35 cases** (33 before). New: `test_embedding_failed_source_and_bedrock_model_series` (a FAILED
source with two sessions and a failed NeptuneLoad state, the drain measured past an approximate count of 50, the
bedrock series summed) and `test_burst_projection_p15_10k_07_counts` (p15-10k-07's counts with its 6 GiB-heap v2 line:
INSUFFICIENT at 12 GiB, recommended 26.74 GiB, export 5,325,410 does not fit). Extended: the C drain test (no model
series: empty and null, the note, no PIPELINE EXECUTION line) and B's all-soft-reads-failed test (the PIPELINE
EXECUTION FAILED line before the field table). Four mutants in scratch copies were each caught: the PIPELINE
EXECUTION line dropped, a missing model series reported as 0, the v8 rule wording restored, and the model series
ignored.

## derive.py v11 (Phase 15 work orders 96, 98 and 101)

v11 has not been used for any committed derivation. Work orders 98 (review-report-32 findings 1, 5 and 6) and 101
(review-report-33 findings 1-3) changed it again before first use, so the generator string stays
`scholarchain-experiment-derive-v11`; the section below describes the final v11.

Run `c-p15-10k-05-r1` FAILED at the runner's removed `emr list-instance-groups` call (agent-report-115). It left a
0-byte `emr-instance-groups.json`: the runner had opened the file for the output, then the CLI call failed. Its
`collectionErrors` was empty, and derive v10 did not list the file. infra-engineer's fix (work order 95,
agent-report-116) writes the file from `emr-cluster.json` `Cluster.InstanceGroups` and adds a `Source` key. The
generator is now `scholarchain-experiment-derive-v11`.

The r1 derived directory stays the v10 output and is evidence of that version, so it is **not** re-derived. Final v11
on the r1 raw directory, derived into a scratch directory, differs from it as follows (two v11 runs give
byte-identical output):
- `collection_errors.csv`, `summary.json`, `summary.md` and `derived-manifest.json` differ: the 0-byte
  `emr-instance-groups.json` row, the generator and output checksums, and the work order 98 fields below.
- r1 has no `cloudwatch.json`, so v11 omits `queue_timeline.csv` and `queue.svg` (v10 wrote a header-only table and an
  empty chart) and lists them under `omittedOutputs`. `embedding.backlogPairedTimestamps` and
  `backlogTimestampsSkippedOneSeriesMissing` are null, not 0, and `cloudwatch.unavailable` says "cloudwatch.json not
  collected". From work order 101, `omittedOutputs` also lists `metrics_long.csv`, `series_summary.csv` and
  `metrics_timeline.csv` with that reason. Neither v10 nor v11 writes them for r1 (the r1 derived directory has none of
  them), but v10 did not list them. This r1 consequence follows from the code and from the r1-shaped self-test case.
  The scratch v11 derivation of r1 was not repeated in work order 101, because the guard refused the combined shell
  command.
- `stages.csv`, `failures.csv` and `embed_sessions.csv` are byte-identical. r1's execution history is readable, so
  its session counts are unchanged.

| Item | v11 behaviour |
|---|---|
| Unreadable raw file | derive checks every file listed in `run-record.json` (after the sha256 check). A file is unreadable when it has 0 bytes, or is not UTF-8 text (every listed file, `.csv` included; work order 98), or is a `.json` file that is not one JSON document, or is a `.jsonl` file with a non-blank line that is not JSON, or is a `.csv` file with a NUL byte. Each such file is a "Collection errors" row (source `unreadable raw file`, with the reason) in `summary.md` and `collection_errors.csv`. It also counts in **INCOMPLETE COLLECTION** and is listed in `summary.json` `collectionErrors.unreadableRawFiles` and in its own line under "Collection errors". Shape and schema checks stay with each kind's reader, which still refuses a wrong format |
| Values derived from it | Each reader treats the file as giving no data: `load_data` and the new `raw_json` return null, so values are empty or null, never 0. v10 refused the whole derivation on a 0-byte or truncated file that a reader opened (for example A/B `emr-instance-groups.json`, D `requests.csv`). C never reads the instance-groups file, so r1's measured values are unchanged |
| A/B without instance groups | The requested-count cost fallback (used when no timestamp has both CoreNodesRunning and TaskNodesRunning) is **not computable**: `estimatedUsd` and `instanceHours` are null. v10 gave a primary-only estimate, as if there were 0 workers. The CORE/TASK instance counts of `emr.instances` (`coreTaskInstances`, `maxConcurrentCoreTask`, `addedAfterClusterReady`, `removedBeforeTermination`) are null, with `rolesUnknown`. This also applies to a failure placeholder, the same "missing, never 0" rule |
| `Source` key | `{"InstanceGroups": [...], "Source": {"file": "emr-cluster.json", "field": "Cluster.InstanceGroups"}}` is an ordinary document, not a failure placeholder: the groups are read as before. `summary.json` `emr.instanceGroupsSource` shows the source object. A file without the key (the ListInstanceGroups response of an older runner) gets a note, a Source of another shape is "not interpreted", and an unavailable file gets the reason |
| Empty `.jsonl` | Not flagged. The runner creates `mapreduce-job-events.jsonl` and `observations.jsonl` empty and appends records, so 0 bytes is a valid stream with no records. Job-history gaps keep their own runner `collectionErrors` entries |

### Work order 98: missing is null, also for counts and tables (review-report-32)

| Item | Final v11 behaviour |
|---|---|
| Counts from an unavailable file (finding 1) | A file "gives no data" when it is absent, unreadable (above) or a failure placeholder. Then every count derived from it is null, never 0: execution `failureEvents` and `states` (`execution-history.json`, reason in `execution.historyUnavailable`); C `embedWorkSessions`, `sessionReruns`, `embedWorkActiveSeconds` and the `embed_work_sessions_active_history` column (empty cells; reason in `embedding.embedWorkSessionsUnavailable`); A/B `emr.steps` and `failedSteps` (`emr-steps.json`, reason in `emr.stepsUnavailable`); D `queryLoad` `requests`, `ok`, `errors`, `outcomeUnknown`, `levels` and `requestOutcomes.recomputed` and `agree` (`requests.csv`, absent or unreadable; a **REQUESTS.CSV UNAVAILABLE** line in `summary.md`). `history_events`, the step list and `load_requests` return None for "unavailable", never an empty collection. A readable file that holds an empty list (an events list with no events, `{"Steps": []}`, a header-only `requests.csv`, a 0-byte `.jsonl`) is still a measured 0 |
| Same pattern, found by the audit | ER preflight `erPreflightLines`, `erPreflightVersions`, `erPreflightUnknownVersions` and `erPreflightMalformedVersions` (history), and `burstProjection.runPreflightVersions` with `runPreflightVersionCheck` "not done"; `jobCounters` `mapreduceDuplicateEventsSkipped`, `hadoopStages`, `hadoopStagesWithoutOutputCounter` and `sparkDatasets`; A/B scale-event counts when the capacity series has no datapoint; C `backlogPairedTimestamps` and `backlogTimestampsSkippedOneSeriesMissing` without an export (and, from work order 101, the A/B and D equivalents: see below); D `periodsAboveRequestTarget` and `longestConsecutivePeriodsAboveTarget` when no minute had both a rate and a target, `scaleOutObserved`/`scaleInObserved` without DesiredTaskCount datapoints, and `bedrock_per_minute.csv` `client_completed` (empty) and the `ecs_scale_events.csv` phase ("unknown") without `requests.csv`; F `samples`, `sampleErrors`, `episodes`, `deadLetterChanges`, `deadLetterCloudWatch` and `serviceEventsInWindow`; Neptune `stateWindows` without a history |
| Placeholders no longer crash or refuse | `cloudwatch.json`, `levels.json`, `service-events.json`, `execution.json` and `emr-cluster.json` are read through `load_data`, so a failure placeholder gives no data. v10 refused a placeholder `cloudwatch.json` (schemaVersion) and crashed on a placeholder `levels.json` or `service-events.json`. A `levels.json`, `service-events.json` or `observations.jsonl` record of the wrong shape is a refusal, not a traceback |
| Omitted tables | A table or chart built only from a file that gives no data is not written. It is listed with the reason in `summary.json` `omittedOutputs`, `derived-manifest.json` `omittedOutputs` and the `summary.md` section "Omitted outputs", because an empty table reads as "none" (no stages, no workers, no requests). Examples: `stages.csv`, `failures.csv`, `embed_sessions.csv`, `emr_steps.csv`, `emr_instance_groups.csv`, `emr_instances.csv`, `mapreduce_jobs.csv`, `hadoop_stage_counters.csv`, `spark_datasets.csv`, `er_scale_counters.csv`, D's request tables and charts, `level_metrics.csv`, F's sample tables, `service_events.csv`, and every CloudWatch-only output (`metrics_long.csv`, `series_summary.csv`, `metrics_timeline.csv` (work order 101), `capacity.csv`, `scale_events.csv`, `capacity.svg`, `queue_timeline.csv`, `queue.svg`, `ecs_scale_events.csv`, `requests_per_target.csv`, `scaling.svg`, `ecs_tasks.svg`, `dlq_cloudwatch.csv`) without an export. `neptune.svg` is not listed: it exists only when the export has Neptune series, and without the export that is unknown |
| Instance roles unknown (finding 5) | Without a readable `emr-instance-groups.json`, `emr_instances.csv` leaves `role`, `added_after_cluster_ready` and `removed_before_termination` empty (v11 before work order 98 wrote "" and `false`), `emr.instances.removalReasonCodes` is null, and `emr_instance_events.csv` is omitted with the `rolesUnknown` reason |
| Decoding (finding 6) | Every listed raw file is decoded as UTF-8 under the unreadable-file check before a reader opens it, `.csv` included ("not valid UTF-8 text: ..."). A `.csv` line with a NUL byte is unreadable too, because Python's csv module refuses it. A remaining `csv.Error` in `requests.csv` is a refusal. `main` reports any `UnicodeDecodeError`, `csv.Error` or `OSError` that still reaches it as `FAILED unexpected <type> while reading or writing: ...` with exit code 4, not a traceback |

### Work order 101: review-report-33 minor findings 1-3

| Item | Final v11 behaviour |
|---|---|
| Paired-series diagnostics without an export (finding 1) | Without a usable `cloudwatch.json` (absent, unreadable or a failure placeholder) no timestamp can be paired or skipped, so the counts are null with a reason, never 0. The same rule already applied to C's `backlogPairedTimestamps`. A/B: `cost_estimate.json` `pairedTimestamps` and `timestampsSkippedOneSeriesMissing` (reason `pairedTimestampsUnavailable`), and `summary.json` `emr.provisionedTimestampsSkippedOneSeriesMissing` and `emr.costIntegralTimestampsSkippedOneSeriesMissing` (reason `emr.pairedSeriesUnavailable`). D: `queryLoad.scaling.perTargetPeriodsComputed` and `perTargetPeriodsSkipped` (reason `perTargetPeriodsUnavailable`). With an export whose series have no datapoint, these counts are measured zeros and stay 0 |
| Re-deriving into an existing directory (finding 2) | Before writing, derive **removes** every file in the output directory whose name is in this run's `omittedOutputs`, and prints `REMOVED <path>: a previous derivation wrote it; this run omits it (<reason>)` on stderr. It removes nothing else. The candidates are the literal output names in derive.py, never a path, a glob or a name read from raw data, and a name that is not a plain file name is an internal error. A directory or other non-file under an omitted name is refused (exit 3) before anything is written or removed. The output directory is never inside a raw tree (`check_out_dir`). **Why removal and not refusal:** a derived directory is regenerable from raw data by a committed script (experiment-engineer law 5), and re-deriving should be one idempotent command. Refusal would need a manual delete step, and that step would not be limited to derive's own names. A second derivation into the same directory removes nothing and is byte-identical. The committed r1 directory is **not** re-derived: it stays the v10 output, including its `queue_timeline.csv` and `queue.svg` |
| CloudWatch tables (finding 3) | `metrics_long.csv`, `series_summary.csv` and `metrics_timeline.csv` are listed in `omittedOutputs` with the `cloudwatch.unavailable` reason when there is no usable export. Before work order 101 they were silently not written. `summary.json` `cloudwatch` keeps its shape (`{"present": false, "unavailable": ...}`) |

The self-test has **47 cases** (45 after work order 98). New in work order 101:
- `test_query_load_without_export_gives_null_per_target_counts`: D with an absent and a placeholder export (counts
  null, reason given, the three tables listed) and an export with empty series (measured zeros, tables written).
- `test_rederive_removes_only_omitted_outputs`: a C run with r1's shape (no export) derived through `main` into a
  synthetic directory that already holds `queue_timeline.csv`, `queue.svg` and `metrics_long.csv` (removed and
  reported), `stages.csv` (overwritten), and `notes.txt` and `queue_timeline.csv.bak` (kept unchanged). It also checks
  that the raw files are unchanged, that a second derivation removes nothing and is byte-identical, and that a
  directory named `queue.svg` is refused with nothing written or removed.

Extended in work order 101: the A no-export case (the cost and EMR paired-series nulls with reasons, and the three
tables listed) and the F placeholder case (the three tables listed). Nine mutants in scratch copies were each caught:
- the cost paired counts 0 without an export;
- the provisioned skip count 0;
- the EMR reason dropped;
- the D per-target computed count 0;
- the D per-target skipped counts 0;
- the three tables not listed;
- a stale omitted file kept;
- every unwritten file in the directory removed;
- a directory under an omitted name not refused.

The self-test had **45 cases** after work order 98 (35 in v10, 39 after work order 96). New in work order 98:
- `test_unavailable_history_and_steps_give_null_counts`: A with a 0-byte and a placeholder execution history and step
  list and no export.
- `test_embedding_unavailable_history_gives_null_sessions`: C with a truncated and a placeholder history.
- `test_query_load_unavailable_requests_give_null_counts`: D with a 0-byte and an absent `requests.csv` and a runner
  `requestOutcomes`.
- `test_undecodable_requests_csv_is_a_collection_error`: Latin-1 and NUL bytes in `requests.csv`, run through `main`.
- `test_main_reports_unexpected_decode_error`.
- `test_failure_recovery_unavailable_files_give_null_counts`: F with an unreadable `observations.jsonl` and placeholder
  `service-events.json` and `cloudwatch.json`.

Updated for work order 98: the B all-placeholders case (omitted tables), the B unreadable case (finding 5 cells, omitted
tables, the UTF-8 reason), the D unreadable case, and the C 0-byte case (the reworded `summary.md` line, "empty or do
not parse as JSON, JSON Lines or UTF-8 text"). Against v11 as reviewed (diff `29c6b461...6050`) these ten methods
fail: the nine above on a count, a cell, a missing omission, a refusal or an uncaught exception, and the C case only on
the reworded line. Twelve mutants in scratch copies were
each caught: the history reader returning an empty list, steps counted as 0, unreadable `requests.csv` read as no
requests, sessions counted as 0, the active-session column 0, roles "" and `false`, an empty instance-event table,
`.csv` not decoded, `main` not catching decode errors, outcomes recomputed from no requests, samples counted as 0,
and a placeholder export refused.

Work order 96 cases (39 at that point; new then):
- `test_empty_raw_file_listed_as_collection_error`: C with r1's shape, a 0-byte instance-groups file and an empty
  `collectionErrors`.
- `test_empty_and_unparseable_raw_files_leave_values_empty`: B with a 0-byte instance-groups file, truncated JSON,
  non-UTF-8 text and a job-history line that is not JSON. It checks that the cost fallback and the CORE/TASK counts
  are null, and that output is byte-identical.
- `test_unreadable_query_load_files`: D with a 0-byte `requests.csv`, an unparseable `levels.json` and a 0-byte
  `bedrock-quotas.json` (quota status "read failed").
- `test_instance_groups_with_source_key`: the work order 95 shape.

Extended: the B capacity test (the no-Source note).

Against derive v10 (version string patched), the four new cases and the extended one fail. Nine mutants in scratch
copies were each caught:
- unreadable rows dropped;
- the 0-byte check removed;
- `.jsonl` lines not checked;
- readers still parsing an unreadable file;
- the 0-worker fallback restored;
- the role counts left at 0;
- `Source` ignored;
- a `Source` document treated as a placeholder;
- the `summary.md` line dropped.

Limits:
- A file that parses but has the wrong top-level type (for example a list where an object is expected) is not an
  "unreadable raw file". The kind's reader handles it: an execution history without an events list or a step file
  without a `Steps` list gives null counts with a "not interpreted" reason; a malformed `levels.json`,
  `service-events.json` or `observations.jsonl` record is a refusal; the other readers behave as before.
- An empty `.jsonl` is accepted (see the table), so a job history that was listed but empty is visible only through
  the runner's `collectionErrors` and `jobCounters.mapreduce`.
- A CloudWatch series that is present with no datapoints is still an empty series (kept in `series_summary.csv` with 0
  datapoints). Only the counts listed above become null for it; sums and maxima were already null.
- An output name that is omitted in one run and written in another changes the output set between runs; the reason
  is always in `omittedOutputs`.
- Re-deriving removes only the names this run omits (work order 101). A file in the output directory that this run
  neither writes nor omits is left in place. Examples are an output of another kind, when one `--out` is reused across
  runs, or a name that a future generator no longer produces. Use the default output directory or a fresh `--out` for
  each run. `derived-manifest.json` `outputs` is the authoritative list of a derivation's files.

## derive.py v12 (Phase 15 work order 107, decision-18)

Run `a-p15-10k-07-r1` (agent-report-123) has 5 collection errors. The runner's job-history reader found no job-level
event in any of the 5 job-history files, so `mapreduce_jobs.csv` is header only and the MapReduce task counts were
missing. The probable cause is a binary (Avro) or gzip format against a text reader; this is unverified, and the
reader belongs to infra-engineer. Each error message names its job-history file, and Hadoop writes a job index into
that name. v12 recovers the per-job index from the names already in the raw results, with no new AWS run. The generator
is now `scholarchain-experiment-derive-v12`. Experiment A's not-yet-committed derived directory was re-derived with it.
C's derived directories are **not** re-derived: r1 stays the v10 output and r2 the v11 output.

| Item | v12 behaviour |
|---|---|
| Source of the names | Every job-history file name in a `run-record.json` `collectionErrors` entry for `mapreduce-job-events.jsonl`. The runner writes `job history <basename> ...` for each skipped, unreadable or event-less file. Each name is used once, in order of first appearance. No other run-record field records file names: `runIds` holds only the counts `mapreduceJobHistoryFiles` and `mapreduceJobHistoryFilesAttempted`. A file whose events were kept is not named anywhere, so it appears only in the event-based source |
| Format | Hadoop's job index (`FileNameIndexUtils` / `JobIndexInfo`): ten `-`-separated fields `jobId-submitTime-user-jobName-finishTime-numMaps-numReduces-jobStatus-queueName-jobStartTime`, then `.jhist` or `.jhist.gz`. Each field is decoded as `java.net.URLDecoder` does: `%2D` is `-`, any `%XX` is a byte, `+` is a space, and the bytes are UTF-8. Times are epoch milliseconds. numMaps and numReduces are the **finished** map and reduce counts written at job finish |
| Strict checks | A name is refused, never guessed, when any of these holds: it does not end in `.jhist`/`.jhist.gz`; it does not have exactly 10 fields; a `%` is not followed by two hex digits; the escapes are not UTF-8; the jobId is not `job_<n>_<n>`; a time or count is not a non-negative integer; the status is not SUCCEEDED, FAILED, KILLED or ERROR; the user or queue is empty; or finishTime is before submitTime or jobStartTime. A second name for an already indexed jobId is refused too, so no job is counted twice. Each refusal is listed in `summary.json` `mapreduceJobIndex.parseSkipped` with the name, the reason and the collection error text. It is not added to `collection_errors.csv`, which stays the runner's list |
| `mapreduce_job_index.csv` | Columns: `jobId`, `jobName`, `user`, `queue`, `status`, `submitTimeUtc`, `submitTimeMs`, `startTimeUtc`, `startTimeMs`, `finishTimeUtc`, `finishTimeMs`, `durationMsSubmitToFinish`, `durationMsStartToFinish`, `finishedMaps`, `finishedReduces`, `source` (`jhist-file-name-index`) and `fileName`. `fileName` is added beyond the work order's list as provenance: it is the raw name each row comes from. Rows are sorted by submit time. When no name parses, the file is omitted (`omittedOutputs`) with the reason, because a header-only table would read as "no jobs" |
| Separate from the events | `mapreduce_jobs.csv` and `jobCounters` (from the events) are unchanged. `summary.json` `mapreduceJobIndex` holds the index totals: `jobs`, `statusCounts`, `failedJobs`, `finishedMaps`, `finishedReduces`, `durationMsSubmitToFinishSum`, `durationMsStartToFinishSum`, `firstSubmitUtc` and `lastFinishUtc`. All are null when no name parses. `shuffleBytes` and `jobCounterTotals` are always null, with `shuffleBytesAndCountersReason`, because the name carries no counters. They are never 0. `summary.md` gains a "MapReduce job index totals" paragraph and a `mapreduceJobIndex` table. With an index, `emr.notCollected` names only what is still missing: shuffle bytes, the launched, failed and killed task counts, and the counter totals |
| Shuffle statement (A, B) | `summary.json` `shuffle` and a `summary.md` "Shuffle" section. **MapReduce:** shuffle bytes from the events when they exist. Otherwise "not collected: the job-history events were unreadable by the runner's reader" when a job-history error is "holds no job-level event" or "parse of job history ... failed", or another stated reason. **Spark:** "Spark shuffle metrics were not collected: no source outlives the transient cluster." **Partitions:** the recorded `spark-run-report.json` partition counts, or why they are unavailable. Shuffle values are null, never 0 |
| Capacity statement (A only) | `summary.json` `emr.capacityUsed` and an **EMR CAPACITY USED** line at the top of `summary.md`. It gives the managed-scaling bounds (`emr-managed-scaling.json`), the measured maximum concurrent CORE/TASK instances (instance timeline, `emr-instances.json`), the CloudWatch TotalNodesRunning maximum, and `minimumDiffersFromMeasuredMaximum`. A missing input is null, with the reason. When the configured minimum differs from the measured maximum, the line says the run did not run at minimum EMR capacity. The spec asks for "minimum EMR capacity", and decision-18 records this run as a deviation |

**A on v12** (`a-p15-10k-07-r1`). There are 5 jobs, all SUCCEEDED, with 97 finished maps and 27 finished reduces.
The durations sum to 772,499 ms from submit to finish and 740,273 ms from start to finish. The first submit is
2026-11-26T04:35:17.200Z and the last finish 04:48:32.194Z. No name was skipped. The capacity was managed scaling 1-3
Instances against a measured maximum of 3 concurrent CORE/TASK instances, so the minimum differs from the maximum.
Compared with the v11 derivation of the same raw directory: `summary.md`, `summary.json` and
`derived-manifest.json` differ, and `mapreduce_job_index.csv` is new. Every other output is byte-identical. A v11
re-derive in scratch reproduces agent-report-123's `summary.md` sha256 `14070fbe...2ce6c`. Two v12 derivations
(in place and into a scratch directory) are byte-identical (`diff -r`).

The self-test has **51 cases** (47 in v11). The new cases are:
- `test_job_index_name_parser`: A's real name with `%2D`, a `.jhist` name with `+` and two escapes in one field, FAILED
  and KILLED, and 12 malformed names, each refused with its reason.
- `test_job_index_from_collection_errors`: A's five real names plus a FAILED and a KILLED job, a malformed name, a
  name repeated in two messages, a message that names no file, and a second name for an indexed jobId. It checks the
  CSV columns and values, totals computed by hand, `parseSkipped`, the null shuffle and counter values, the unchanged
  event source and collection errors, the capacity line, the Shuffle section, and byte-identical re-derivation.
- `test_job_index_absent_or_unparseable`: B with no name, with only malformed names, and with no `collectionErrors`
  field. In each, the CSV is omitted with its reason, every total is null, there is no capacity line, and the Spark
  partitions are unavailable.
- `test_capacity_at_minimum_and_unknown`: a measured maximum equal to the minimum, and a managed-scaling placeholder
  (unknown, not 0).

Three version-string assertions changed from v11 to v12. Ten mutants in scratch copies were each caught:
- percent-escapes not decoded;
- a malformed name dropped silently;
- shuffle bytes 0;
- the start-to-finish sum taken from submit times;
- FAILED and KILLED refused;
- a duplicate jobId counted twice;
- the wrong capacity comparison;
- Spark shuffle 0;
- counter totals `{}`;
- the finish-before-start check removed.

Limits:
- The index has no counters, so MapReduce shuffle bytes, launched, failed and killed task counts and record counts
  for A stay missing. Recovering them needs a readable job-history reader in the runner (infra-engineer) and a new
  run, which decision-18 does not pursue.
- Hadoop writes numMaps/numReduces into the name from the job's finished counts. For a FAILED or KILLED job these
  are not its total tasks. This is stated in `finishedCountsMeaning`.
- Hadoop may truncate the job name in the file name (`jobNameNote`).
- Only names in `collectionErrors` are indexed. In a run where some files are read, the read jobs are only in
  `mapreduce_jobs.csv`, and the two sources are not merged.

## derive.py v13 (Phase 15 work order 118, decision-20)

Generator `scholarchain-experiment-derive-v13`. Self-test: 61 cases (51 before), all synthetic. Identifiers in answer
text are both core ResearcherId shapes (`orcid:` and `sc-researcher:`); the e0 dry-score found that many p15-10k-07
subjects have `orcid:` IDs, which the first v13 pattern missed.

Review-report-40 fixes in derive (query-set):
- **F2:** explain `graphRunId` and `metricVersions` are compared with the labels. On a mismatch the question has no graph
  values, it is counted (`graphRunMismatches`), and summary.md opens with GRAPH RUN MISMATCH.
- **F3:** number tokens accept comma thousands separators ("19,225" is 19225); "1,2" stays two numbers.
- **F6:** with no allowed ID, any cited researcher ID gives identifier precision 0.
- **F7:** graph @K values (served order, not relevance-ranked) are per question only and never aggregated. The headline
  graph measures are set precision, its ratio to the pre-registered ceiling (`setPrecisionRelative`), served conformance
  and set recall. Semantic: a list with items but no relevant one scores 0 (nDCG included); a measured question with no
  semantic item retrieved has null values and is counted (`semanticEmptyLists`).
- **F8:** when requests.csv is unreadable, query completeness is null and the banner is QUERY REPLIES UNKNOWN.
- **Probes:** the ID probes are excluded from the overall and category means and listed under "probes", with the
  decision-21 prediction for q11 and whether it held.
- **Deadline:** summary.md opens with QUESTIONS NOT SENT (and the affected categories) when runIds.querySet lists
  notSentQuestionIds or deadlineReached.

| Change | What derive does now |
|---|---|
| Per-experiment synthesis bound (decision-20 item 4) | `SYNTHESIS_FIRST_ATTEMPT_BOUNDS = {"d-query-load": 8, "d-query-scaling": 10}`. Each 60 s Invocations Sum is compared with the bound of the run's own experiment (`bedrockSynthesis.firstAttemptBoundExperiment`). An experiment without an entry is compared with nothing: `minutesAboveFirstAttemptBound` is null with the reason, never 0. d-query-scaling r1 (maximum 10 per minute, its design bound 10) no longer opens with SYNTHESIS CALLS ABOVE THE DESIGN BOUND; d-query-load keeps 8 |
| review-report-35 finding 1 | `emr.capacityUsed.measuredMaximumAboveMinimum`; "scaled above its minimum" only when the peak is above the minimum. A peak below it (for example 0 against 1) gets its own sentence |
| finding 2 | A readable `emr-managed-scaling.json` without `ManagedScalingPolicy.ComputeLimits` says so; it is not called a collection error |
| finding 3 | When job-history events were kept but carry no REDUCE_SHUFFLE_BYTES, the shuffle statement says that, instead of "no events" |
| finding 4 | Tests for a finish time after submit but before start, and for the "files were not read" branch |
| finding 5 | `mapreduceJobIndex.coverage` (names recorded, jobs indexed, files read and kept, event jobs, a note); summary.md prints it under the index totals |
| Kind `query-set` | See "e0-fused-retrieval (work order 118)". Reads the runner's raw files of work order 117 (agent-report-132, repaired in agent-report-134). Only **complete replies** are data: HTTP 200 **and** curl exit 0 **and** `bodyKind` json, not skipped. The query reply's curl exit comes from requests.csv `curl_exit` (column 8; `runIds.requestOutcomes.http200` keeps its status-only meaning). Exit 28 (timeout) and 63 (oversized reply, usually `bodyKind` empty) are incomplete. A null status, a skipped call (for example `query HTTP 200 with curl exit <n> (incomplete reply)`), an error status or a text, empty or omitted body is excluded and counted (`evidenceLinesNotJudged`), never scored as 0. `queryId` may be null. `querySet.completeness` sets complete query and explain replies against the questions sent and the runner's `queryHttp200`/`explainHttp200`; summary.md opens with **EXPLAIN INCOMPLETE** or **QUERY INCOMPLETE** when fewer questions than were sent got one, because the runner keeps such a run SUCCEEDED (review-report-38 risk). The questions without a complete explain reply have no retrieval, plan or identity values (null), and the overall means cover only the questions that define them |

**Re-derivation.** Only d-query-scaling r1 was derived again (work order 118); raw is unchanged (its six sha256s
before and after are identical) and a second v13 derivation into a scratch directory is identical under `diff -r`. Three
files changed: `summary.md` (the misleading first line is gone; bound 10, 0 minutes above), `summary.json` and
`derived-manifest.json`. A, C, D-load and F keep their earlier generator's derived directories, as this README states
for every version: a derived directory is evidence of the generator that wrote it.

## e0-fused-retrieval (work order 118)

**What it measures.** The fused retrieval of the deployed workflow (deploy 13, bound to p15-10k-07) on a versioned,
pre-registered set of 33 questions that covers the 11 categories of the spec minimum (docs/assignment/scholarchain-spec.md:465):
retrieval quality per section, plan accuracy, identity accuracy, abstention accuracy, exact top-N, path validity, and
answer-quality by-products. Kind `query-set` (infra-engineer, work order 117). Category names follow the offline suite
`benchmark-queries-v1` (rag-engineer); the live set is separate. Spec :2136-2137: questions and labels are versioned
(`e0-questions-v1`, `e0-labels-v1`) and get independent review (code-reviewer) before the run.

**Ground truth (decision-20 item 3).** The human exports the p15-10k-07 Spark load exports with the broader role
(read-only; see `docs/agent-runs/phase-15/e0-ground-truth-export-commands.md`), plus **graph-nodes and graph-edges**:
researcher display names, Topic and Institution names, and the AFFILIATED_WITH, HAS_TOPIC and AUTHORED edges exist only
there, so the topic and institution questions (required, decision-20 item 6) and the name-form questions need them.
semantic-summaries is not used (the vector units are rag-rendered, with other chunk IDs). Then:

```text
python3 -I experiments/tools/inputs_provenance.py --exp-dir experiments/e0-fused-retrieval ...   # human, after the download
python3 -I experiments/tools/extract_inputs.py --exp-dir experiments/e0-fused-retrieval --source "$HOME/scholarchain-scratch/e0-fused-retrieval/inputs"
python3 -I experiments/tools/build_labels.py --exp-dir experiments/e0-fused-retrieval            # questions.json, labels.json
python3 -I experiments/tools/build_labels.py --exp-dir experiments/e0-fused-retrieval --check    # reviewer: byte-identical rebuild
```

**Question set (`build_labels.py` TEMPLATES; subjects chosen by seeded rules, seed 20261126).**

| # | Category (spec) | Template | Intended operations | Metric | Window |
|---|---|---|---|---|---|
| q01 | coauthor-breadth (coauthor breadth) | top 10 by distinct coauthors | RESEARCHER_RANKING | DISTINCT_COAUTHOR_COUNT | 2015-2026 |
| q02 | coauthor-breadth | top 5 by number of coauthors | RESEARCHER_RANKING | DISTINCT_COAUTHOR_COUNT | 1936-2026 |
| q03 | coauthor-breadth | how many distinct coauthors does NAME have | RESEARCHER_RANKING | DISTINCT_COAUTHOR_COUNT | 2015-2026 |
| q04 | collaboration-intensity (coauthor breadth) | highest weighted degree | RESEARCHER_RANKING | WEIGHTED_DEGREE | 2003-2014 |
| q05 | maximum-team-size | who worked on the largest team | MAXIMUM_TEAM_SIZE | MAXIMUM_COAUTHORS_ON_ONE_PAPER | 2015-2026 |
| q06 | maximum-team-size | largest team size of NAME | MAXIMUM_TEAM_SIZE | MAXIMUM_COAUTHORS_ON_ONE_PAPER | 2015-2026 |
| q07 | maximum-team-size | average team size of NAME | MAXIMUM_TEAM_SIZE | AVERAGE_COAUTHORS_PER_PAPER | 2015-2026 |
| q08 | direct-collaboration | coauthors of NAME (5-20 edges) | DIRECT_COAUTHORS | - | 2015-2026 |
| q09 | direct-collaboration | coauthors of NAME (more than 100 edges: the graph limit) | DIRECT_COAUTHORS | - | 2015-2026 |
| q10 | direct-collaboration | has NAME coauthored with NAME | DIRECT_COAUTHORS | - | 2015-2026 |
| q11 | direct-collaboration | coauthors of ID (probe, see below) | DIRECT_COAUTHORS | - | 2015-2026 |
| q12 | shortest-path | shortest path, BFS distance 2 | SHORTEST_PATH | - | 2015-2026 |
| q13 | shortest-path | shortest path, BFS distance 3 | SHORTEST_PATH | - | 2015-2026 |
| q14 | shortest-path | path within 6 hops, different components (no-path control) | SHORTEST_PATH | - | 2015-2026 |
| q15 | components | which connected component is NAME in | COMPONENT_LOOKUP | - | 2015-2026 |
| q16 | components | are NAME and NAME in the same component (different) | COMPONENT_LOOKUP | - | 2015-2026 |
| q17 | communities | compare the communities (same community, coauthors) | COMMUNITY_COMPARISON | - | 2015-2026 |
| q18 | communities | compare the communities (different communities, coauthors) | COMMUNITY_COMPARISON | - | 2015-2026 |
| q19 | communities | how large is the community of NAME | COMMUNITY_COMPARISON | - | 2015-2026 |
| q20 | bridge-researchers | top bridge researchers | BRIDGE_RANKING | BRIDGE_SCORE | 2015-2026 |
| q21 | bridge-researchers | is NAME a bridge researcher (no top-10 bridge researcher was eligible, so the top-50 fallback applied; the subject ranks 33rd, labels `subjectRank`) | BRIDGE_RANKING | BRIDGE_SCORE | 2015-2026 |
| q22 | coreness (components) | highest coreness | RESEARCHER_RANKING | CORENESS | 2015-2026 |
| q23 | temporal-change | how did the collaborations of NAME change between 2003-2014 and 2015-2026 | TEMPORAL_COMPARISON | - | 2003-2014 |
| q24 | temporal-change | compare the coauthor counts of NAME in 2003-2014 and 2015-2026 | TEMPORAL_COMPARISON | - | 2003-2014 |
| q25 | topics | who works on TOPIC | SEMANTIC_EXPLANATION, TOPIC_FILTER | - | 1936-2026 |
| q26 | topics | most coauthors among researchers working on TOPIC | RESEARCHER_RANKING, TOPIC_FILTER | DISTINCT_COAUTHOR_COUNT | 2015-2026 |
| q27 | institutions | researchers at INSTITUTION with the most publications | INSTITUTION_FILTER, RESEARCHER_RANKING | PUBLICATION_COUNT | 2015-2026 |
| q28 | institutions | describe the research of INSTITUTION | INSTITUTION_FILTER, SEMANTIC_EXPLANATION | - | 1936-2026 |
| q29 | evidence-semantic (evidence) | explain what NAME researches | SEMANTIC_EXPLANATION | - | 1936-2026 |
| q30 | evidence-semantic | what does NAME work on | SEMANTIC_EXPLANATION | - | 1936-2026 |
| q31 | evidence-identity | coauthors of an unknown name (abstain, NOT_FOUND) | DIRECT_COAUTHORS | - | 1936-2026 |
| q32 | evidence-window | most publications between 2010 and 2014 (abstain: no stored ranking) | RESEARCHER_RANKING | PUBLICATION_COUNT | 2010-2014 |
| q33 | evidence-identity | how many distinct coauthors does ID have (ID form, no cue) | RESEARCHER_RANKING | DISTINCT_COAUTHOR_COUNT | 2015-2026 |

The intended operations, metric and window are what query-planner-v1's documented keyword rules give for each wording
(QueryPlanner.scala `classify`, the window and cue rules; the default window is graph.windows.head = 1936-2026). Names
are display names that the planner reads as one person (2-4 title-case ASCII words, no planner stop, connector or
institution word) and whose name key is unique among all researchers; topic and institution names avoid every planner
cue word.

**Known planner defect (agent-report-133, decision-21: documented, not fixed); probe q11 is predicted to abstain because
of it, against an expected answer; q33 is the no-cue control.** q11's label states the correct behaviour (resolve the
ID, answer); its `knownDefect` field pre-registers the prediction, and derive reports in a separate probe section
whether it held. Both ID probes (q11, q33) are excluded from the overall and category means. A researcher ID right after a person
cue ("coauthors of sc-researcher:...", "research of ...", "communities of ...", "coauthored with ...") is read as an
unparsed name, so the workflow abstains: the cue's reference pattern stops at the `:` and captures only
`sc-researcher` (QueryPlanner.scala `Ref` and `PersonCues`, about lines 396-411); `coveredBy` tests
`ids.exists(text.contains)`, which is false for that fragment (about lines 270-275); a single word becomes an unparsed
name (about line 285), and CollaborationWorkflow.scala:292 abstains on any unparsed name. Checked with the same Java
regexes in jshell; the planner code was only read. The design's ID-form questions would therefore mostly measure this
defect, so subjects are named by display name, and two probes keep the defect measured: q11 (ID after "coauthors of",
expected to answer) and q33 (ID with no cue, expected to answer).

**Labels (`e0-labels-v1`).** Graph relevance is the evidence IDs the workflow would cite, from the frozen core formulas
(EvidenceId, MetricRecordId; known answers pinned in test_build_labels.py): expected top-N metric records (value
descending, ID ascending, as MetricsLoader.rank), the subject's metric records, every direct edge graded by joint
publications, the asked pair's edge, the edges on some shortest path (BFS over the window's coauthor edges), largest-team
works. Semantic relevance is judged by derive from the evidence read: grade 2 names a primary researcher or contains the
target topic or institution name, grade 1 names a secondary researcher (coauthors, path nodes). Topic and institution
questions are measured against topic researchers and institution members from graph-edges; q26 and q27 label the
filtered ranking the question asks for, which the workflow does not compute (the filters select only semantic summaries,
Evidence.scala SemanticContextAgent), so their graph scores measure that gap. q25 and q28 have no graph operation (graph
not measured, reason recorded). q14, q31, q32 are controls scored by pathCorrect or abstention only.

**Review-report-40 fixes (labels).**
- **Ceilings (F1).** Each measured question pre-registers `expectedServed` (the focus-type items a plan-conformant
  workflow serves under its documented stages: a ranking, team-size or bridge plan always fetches the stored top-k, bridge
  plans also the distinct-coauthor top 10, named researchers' records, largest-team works, direct edges by joint
  publications then coauthor ID up to the graph limit) with `precisionCeiling` and `recallCeiling`. Examples: q03, q07
  and q33 1/11; q06 2/13; q10 1/45; q20 10/17; q21 11/18; q26 0 and q27 0.1 (the filters do not restrict the ranking);
  q09 recall ceiling 0.93 (107 edges, limit 100); paths 1. derive reports raw set precision, the ceiling, their ratio,
  and the served conformance.
- **Ties (F4).** expectedIds is the whole tied group at the cutoff (the top 3 for list questions, the top 1 for
  "highest" questions) in ranking order. When more than 10 tie (q05 and q22: 62 researchers at 61), any of them is
  correct, so expectedIds is empty and `answer.identifierRecall` says identifier recall is not applicable; allowedIds
  holds the expected top N and the whole tied group.
- **ID probes (F5).** q11 and q33 expect a RESOLVED identity outcome for their ID.
- **Grades (F11).** `gradeScale` states the exact rule the builder applies (graph grades 0-3).

**Built (work order 118, 2026-11-26).** Inputs: the human's export, committed in d21424e (`inputs/_manifest.json`,
`SHA256SUMS`, `s3-head-objects.tsv`, `provenance.json`; storage scratch-outside-repo, 125,574,836 bytes over 5 datasets,
read only from the scratch directory, never copied). Extract `e0-extract-v2` (`inputs/extract/`, 4,033,174 bytes in
total; every one of the 242,251 coauthor edge IDs matches the core formula; a second run is byte-identical):

| File | Records | Bytes |
|---|---|---|
| researchers.jsonl.gz | 42,633 | 1,607,773 |
| researcher-metrics.jsonl.gz | 58,077 | 916,395 |
| coauthor-edges.jsonl.gz | 242,251 | 847,320 |
| graph-edges.jsonl.gz | 99,226 | 629,215 |
| graph-nodes.jsonl.gz | 1,816 | 32,471 |

`questions.json` sha256 1aa548d99d3b307215fdd2834ce157acc207cd0d9e049fc69eeb98b6a9d0cc60 and `labels.json` (graph run
run-ae9b974a..., metric version graph-metrics-v1); `build_labels.py --check` reproduces both byte for byte. Topics:
"embedded systems design techniques" (q25) and "technology's impact on media" (q26, 6 topic researchers with a 2015-2026
record); institutions: Peking University (q27) and Technical University of Munich (q28). The manifest passes the
runner library's offline manifest and question-set checks (sourced in a scratch script; the gated runner was not run;
the HEAD-blob check needs the commit). **Dry-score** (scratchpad only, three synthetic runs built from these questions
and labels):
- A "relevant-only" run serves exactly the relevant items. It gives 1 for every defined accuracy, set precision, set
  recall, top-N order, path, identity, plan, abstention, numeric and identifier value. This is a synthetic upper bound,
  **not** what a plan-conformant workflow can reach: its served conformance is about 0.74 and its precision relative to
  the ceilings is above 1. Semantic P@K stays below 1 where fewer than K items are relevant.
- A "plan-conformant" run serves exactly `expectedServed`. Its set precision equals the pre-registered ceiling in every
  question (ratio 1, conformance 1; mean raw set precision 0.756). q26 is the exception: ceiling 0, so the ratio is
  undefined.
- A "null" run (every query abstains, every list empty) gives 0 or null and no error.
In each run the probes appear only in the probe section; for example the relevant-only run answers q11, so its
prediction "abstain" does not hold.

**Manifest (`manifest.json`; the values fit the runner schema of work order 117).**

| Parameter | Value | Why |
|---|---|---|
| questionCount | 33 | the question set |
| costBoundUsd | 3.30 | 33 x 0.10 (runner formula); expected about USD 0.5 |
| pauseBetweenQuestionsSeconds | 20 | with about 7-20 s per query, at most about 2.2 query starts per minute against the Haiku quota of 10 calls per minute (up to 4 calls per query with retries) |
| maxEvidenceReadsPerQuery | 250 | the runner reads answer.evidenceIds in order, graph IDs first; at most 200 graph items plus at most 9 semantic queries x 5 hits = 245, so every semantic item is read and judged |
| evidenceReadsPerSecond | 5 | at most 50 s of reads per question |
| metricPeriodSeconds | 60 | per-minute Bedrock invocations |
| maxDurationMinutes | 75 | expected about 25 min (33 x about 45 s); worst case about 33 x 110 s = 60.5 min; (33 - 1) x 20 = 640 s < 4,500 s |
| questionsSha256 | 1aa548d99d3b307215fdd2834ce157acc207cd0d9e049fc69eeb98b6a9d0cc60 | from build_labels.py |

**Order.** (1) Done: the human's export is committed (d21424e). (2) Done: extract, questions, labels and manifest. (3)
code-reviewer reviews the questions, labels, extract and builder (`build_labels.py --check`) and derive v13. (4) The human
commits `inputs/extract/`, `questions.json`, `labels.json` and `manifest.json` (before the approval record) and approves;
the run goes only through `scripts/run-experiment.sh`. (5) derive v13.

**Limitations.** Fused only; labels from the same Spark run (serving and planning fidelity, not real-world truth);
the graph list is not relevance-ranked (set metrics are primary); semantic Recall is not measured (no catalog), and
nDCG is relative to the retrieved items; 10,250 of about 78K units are embedded; n = 33, one run, bootstrap intervals
over questions; name keys approximate core NameKey (ASCII names only), and the ER name index may still find a homonym.

## Budget and which runs are essential

- Work order 14: the 10K pipeline run costs about USD 2.40-4.40 and the 50K run about USD 3.00-6.60, each including
  6-11 h of standing environment (agent-report-18 section 1, UNVERIFIED). The experiment collections add under
  USD 0.05, and D adds its Bedrock spend (about USD 1.90 expected). The figures below are as of step 1f.
- Month to date (step 1f): USD 10.87 of the USD 25 budget. After the cycle-1 deploy the environment costs
  about USD 6.65/day, so the standing environment is the main cost driver, not the experiments.
- **Essential for the scale gate:** `d-query-scaling` with the request target 4 (step 1e). One run shows an ECS
  scale-out and a scale-in with every query answered, for about USD 1.5 of expected spend.
- **Backup scale evidence:** `b0-emr-scaling-sample-07`. It costs under USD 0.01 and needs only the
  experiment-operator role.
- **Needed for the spec, but not for the scale gate:** A, C, `d-query-load` and F. Together they
  cost about USD 0.5 (`d-query-load` about USD 0.40 since step 1e), plus the 10K pipeline run of about
  USD 2.40-4.40 (work order 14; it was USD 0.20-0.30 on the sample corpus).
- **Scale step:** B on the 50K run (work order 14). It is no longer blocked by G6, but it runs only after the option (a)
  go/no-go on A and a second deploy.
- **Not runnable:** E (G9).
- **Superseded by work order 86 (services rebind).** The step 1f text said that no runnable experiment needed
  cycle 2 (graph-api to 1 and rebinding the services). That is no longer true for D. The current statement is
  "Current system and readiness (work order 86)":
  - **D, both parts (`d-query-load` and `d-query-scaling`), needs the services rebind** to p15-10k-07
    (`services_graph_run_id` and `services_er_run_id` in course.tfvars; work order 88, then the plan, the human's
    approval and deploy-engineer's deploy). Deploy 12 serves p14-sample-08 metrics, rankings and names next to the
    p15-10k-07 graph and vectors, so D measured on it would not be "D on the 10K services".
  - **A, C and F do not need the rebind.** A and C read the committed pipeline-run evidence and its execution (A on
    p15-10k-07 with deploy 12's outputs, C on p15-10k-05 with deploy 8's outputs); F runs on deploy 12 or on the
    rebound deployment.
  - The graph-api half of cycle 2 is still not needed: the runner calls no `/v1/graph` route, and E stays blocked.
  If the budget is tight, the human may run C, A, F and b0 now and schedule D after the rebind deploy.

## Gap status (step 1 gaps, updated after work order 02 and repair 01; nothing is applied yet)

| Gap | Owner | Status |
|---|---|---|
| G1 runner principal | infra-engineer, human | **Authored, under review, not applied.** A Terraform `experiment_operator` role (MFA, read-only grants matching the runner, `kms:Decrypt` through Step Functions and S3). GetManagedScalingPolicy and every later read are now soft: a failure goes to `collectionErrors`, and the run is not discarded. Repair 01: `max_session_duration` 7200 s (see "Experiment-operator session"), and `servicequotas:GetServiceQuota` on the configured Bedrock quota codes only. The human creates the AWS CLI profile after the apply |
| G2 ECS autoscaling | infra-engineer | **Authored for query-api (cycle 1)**, graph-api in cycle 2 (held at 0/0 until then). Min 1, max 2. Repair 01: the request policy (`FILL(RequestCountPerTarget, 0)`, target 10) and the CPU policy (60 %) both have scale-in enabled, so there is no scale-in while the load is above 10 per minute. Deploys no longer reset scaled counts, and deploy.sh waits for a desired count above 0 before its stability wait. **Step 1e:** `d-query-scaling` needs `service_autoscaling_request_target = 4` in course.tfvars (infra-engineer, human approval) |
| G3 embedding backlog scaling | infra-engineer, rag-engineer | **Not implemented, justified** (infra/terraform/README.md, work order 02): the Bedrock quota is the binding limit. C measures the bounded design |
| G4 latency alarms | infra-engineer | **Authored**: p95 `TargetResponseTime` alarms, 20 s for query-api and 2 s for the other APIs (3 of 5 minutes) |
| G5 runner counters | infra-engineer, spark-engineer | **Authored**: ListInstances, the Hadoop pipeline report, the Spark run report, MapReduce job history, job counters, Neptune series, and D's scale-in tail. Repair 01: real Hadoop counter names (policy `hadoop-stage-output-counters-v1`), every skipped job-history file recorded in `collectionErrors`, files attempted versus kept, and per-request abstentions in D. **Still missing:** Spark task counts and shuffle bytes (spark-engineer, optional) |
| G6 burst input or partitions | infra-engineer, dataset-engineer | **Resolved by decision-07 (work order 14)**: the 50K input (dataset-engineer tooling, agent-report-23; the human downloads and uploads it) and the 10K/50K configuration selection (infra-engineer, work order 13, landed in agent-report-26: `pipeline_input`). Partitions 6/3/6/6/6 on both runs. B is gated by option (a) |
| G7 deploy/run commit order | deploy-engineer, human | **Unchanged.** Commit `experiments/**` with the cycle-1 change set, and do not commit raw results until the baseline pipeline run has finished (raw results are outside `reports/**` and `docs/agent-runs/**`) |
| G8 query-load question | infra-engineer | **Authored**: built from the latest `graph.windows` entry (2015-2026), worded as in the smoke test |
| G9 retrieval-mode selector | rag-engineer, service-engineer, infra-engineer | **Open.** E stays blocked |
| G10 dependency latency | service-engineer, infra-engineer | **Open** for vector queries. With `enable_neptune` the runner exports 8 AWS/Neptune series, but Neptune publishes no per-query latency |

## Risks found in steps 1b and 1c (for the orchestrator to route)

- **R1, scale-in during the load: fixed in repair 01 (review-report-01 finding 1).** The CPU policy
  was the only one allowed to scale in, so idle CPU during I/O-bound load could remove the second
  task again. Now the request policy also has scale-in enabled, and a scale-in needs both policies
  ready. While the load is above 10 requests per minute there is no scale-in, whatever the CPU
  does. `derive.py` still reports `scaleInDuringLoad` and the phase of every ECS scale event. The
  run is reported as measured, never tuned during the run.
- **R2, dead-letter behaviour for F: resolved.** infra-engineer confirmed it from the code in
  repair 01; agent report 02's claim was wrong.
  - `QueryJobQueue.receive` (`modules/storage`, `QueryJobQueue.scala`; cited as lines 182-205, which is the contract
    comment; work order 86: receive 254-284 and deadLetter 385-418, comment 180-208, file unchanged at HEAD) copies a
    malformed body to the dead-letter queue, deletes it from the job queue and writes a
    `MALFORMED_MESSAGE` reject record.
  - `QueryWorker.run` (`modules/services`, `QueryWorker.scala`; cited as lines 458-495; work order 86: drain 461-476
    and run 483-500, file unchanged at HEAD) drains the
    dead-letter queue after every poll: a malformed dead letter is recorded and deleted, never
    re-sent.
  - So **the worker empties the DLQ within seconds** (not yet observed in the cloud). The
    `dlq_not_empty` alarm (`ApproximateNumberOfMessagesVisible` Maximum over 300 s, 1 of 1) may fire
    for one 5-minute period or not at all, and returns to OK on the next period without a purge.
  - Only when the copy or the delete fails does SQS redrive the message after maxReceiveCount 3.
  - F's 15 s samples will probably miss the message, so `derive.py` adds the DLQ's CloudWatch Sent
    and Deleted sums (`dlq_cloudwatch.csv`). Report the alarm state as observed: one ALARM period,
    or none, are both consistent with the code.
- **R3, Bedrock quota: resolved by redesign (step 1e, restated in step 1f).** L-CCA5DF70 stays at 10 (decision-03,
  decision-04). Both D manifests keep **first attempts** at or under 8 Haiku calls in any minute; each attempt
  rejected or failed in under about 9.6 s can add up to 2 immediate retries, and the 2-call margin absorbs at most 2
  per minute. A throttle is reported as BEDROCK THROTTLED, not hidden (review-report-05 finding 1). The scale-out needs the request
  target 4 (infra-engineer, human). Residual: Bedrock's enforcement granularity is UNVERIFIED, and a scaling-run
  latency averaging 15 s or less over 4 requests would reach 10 calls in a minute (the quota, not above it).
- **R5, abstentions not recorded: fixed in repair 01.** `requests.csv` now appends `abstained` and
  `abstention_code`, and `runIds.requestOutcomes` counts them. derive.py v4 splits counts,
  latencies and throughput into answered and abstained, and counts the codes.
  - Remaining limitation: the response carries no structured code, so the runner reads it from the
    answer summary (policy `abstention-from-summary-v1`; UNKNOWN when nothing matches). The audited
    code is in the explain record of the queryId on the same line. derive.py names this in
    `notMeasured`.
  - Runs made with the older 9-column file stay readable, labelled in `summary.md`.
- **R6, `operations.maxConcurrentLlmCalls`: implemented in `modules/rag` and deployed (work order 86 check: deploy
  12 runs commit 7a29e243, whose `modules` tree equals HEAD's) (rag-engineer).** Until step 1e no main code read it (8), and concurrent Haiku calls per task were bounded only by
  the workflow bulkhead (`dependencyConcurrency` 16); that is the deployed Phase 14 state until C1' is deployed.
  experiment-engineer only reports it and does not change it. **Implemented, pending deploy:** the human chose "fix
  r6" (decision-03). rag-engineer implemented the limiter in `modules/rag` (`ModelCallLimiter`, policy
  `model-call-limit-v1`, work order 03 and repair 03; review-report-05 APPROVE). It reaches the cloud only with the
  C1' commit and deploy. A permit wait that misses the deadline abstains. The step 1e manifests assume it is
  deployed. They never exceed 8 concurrent model calls per task: sweep level 8
  is exactly 8, and the scaling run has at most 2.
- **R4, query-api p95 alarm: unlikely since step 1e.** The sweep no longer has level 16. Level 8 lasts under a
  minute, and the alarm needs 3 of 5 minutes above 20 s p95. If it fires, it is reported.

## Proposed execution order (work order 14: the 10K and 50K runs; superseded by work order 86)

The current order is "Proposed order (work order 86)" near the top. This one is kept as history.

This order supersedes the step 1f order below, which is kept as history.

1. The human commits the manifests and tools. dataset-engineer's return set fills in the snapshot dates. Then the
   plan, its approval and **deploy 1** with the 10K configuration (infra-engineer and deploy-engineer, human approval).
2. The experiment-operator profile and the read-only `describe-alarms` check, as in step 2 below.
3. deploy-engineer runs the **10K pipeline run** (`neptune_load: true`, about 9,250 vectors). Its evidence is committed.
4. Collections: A and C on the 10K run, and b0 at any time. Derive A and read its **BURST PRECONDITION**. Commit the
   raw results after each run.
5. `d-query-load`, then `d-query-scaling` (its preconditions), then F, all on the 10K services, as steps 5 to 7 below.
6. **Go/no-go (human):** from A's `burstProjection` and the readings listed under "B go/no-go under option (a)".
   - Go: switch to the 50K input: copy the 50k input file over the deployed configuration and set
     `pipeline_input = "50k"`. The ER heap (12 GiB) and `--max-export-records 2500000` follow the input, and
     embed-enqueue is already 8192 MiB. Then the plan, approval and **deploy 2**, the 50K run (`neptune_load: false`),
     and the B collection.
   - No-go on (1): fallback (b) as a separate plan and cost approval, or B stays unrun, which is reported.
   - No-go on (2): a rag-engineer streaming work order first.
7. Derive B and compare it with A (the 5x step).

## Proposed execution order (step 1f, Neptune on, superseded by work order 14)

1. Commit the manifests and tools with the cycle-1 change set (G7), including the deletion of
   `example-query-load/manifest.json`. Until that deletion is committed, gate G3 of
   `./scripts/check.sh` fails with "JSON FAIL experiments/example-query-load/manifest.json"
   (agent-report-04). Then the cycle-1 plan, its approval, and the deploy (deploy-engineer).
2. The human creates the experiment-operator profile (`duration_seconds = 7200`; see
   "Experiment-operator session"). After the apply, read the query-api managed alarms with the
   read-only `describe-alarms` above, and compare `DatapointsToAlarm` with the assumed 3 and 15.
3. deploy-engineer runs the baseline pipeline run with `neptune_load: true`. Commit its evidence.
4. Collections: A and C on that run, and b0 (any time after step 2). Commit the raw results after
   each run.
5. `d-query-load` (step 1e), at either request target, with query-api at 1 task, no other query or async-job
   traffic and embed-work idle. Assume the experiment-operator role right before the run. Check that `summary.md`
   opens with neither BEDROCK THROTTLED nor ABSTENTIONS, that no ECS scale event occurred, and the level-2
   answered p50.
6. `d-query-scaling` (step 1e), only with `service_autoscaling_request_target = 4` applied (ideally in C1' before the
   plan), after the `describe-alarms` check, and only if step 5 showed no throttle and a level-2 answered p50 of at
   least 15 s and at most about 20 s. Start with query-api at 1 task after 5 quiet minutes. In the derived summary, check
   `requestTargetPerTaskPerMinute` 4, `scaleOutObserved`, `scaleInObserved`, `scaleInDuringLoad` false, the BEDROCK
   QUOTAS line (expected value 10), and that it opens with neither BEDROCK THROTTLED nor ABSTENTIONS.

   > **Work order 112 annotation (not part of the step 1f text):** steps 5 and 6 above are history. They describe the
   > 2-client design, whose level-2 go condition d-query-load r1 did not meet (agent-report-127). The current
   > d-query-scaling design is in "`d-query-scaling` (work order 112, current)" in the experiment D section: 1 client,
   > a level-1 go window of 6.0-12 s, its preconditions, and its derived-summary checks.
7. F with `failure_trigger: poison-message-then-stop-query-worker`. The human sends the malformed
   message at about minute 2 and stops the query-worker task at about minute 8. The DLQ should
   empty within seconds, so expect it in `dlq_cloudwatch.csv` rather than in the 15 s samples.
8. Optional: cycle 2 (graph-api), then B last with `neptune_load: false`.

A run that fails, or that shows no scale event, is kept and reported. A second attempt gets a new
run ID and a new approval record, and any parameter change is a new reviewed manifest version,
never a change made during a run.

## `example-query-load` (deleted in step 1c)

The human approved the deletion "if it is safe" (decision-02).
- It was the Phase 13 schema example, committed in f5140ff and marked "NOT FOR EXECUTION". It held
  only `manifest.json`: no raw results, no derived results.
- Nothing outside `experiments/` referred to it, apart from the `docs/agent-runs/**` history. The
  read-only searches covered `scripts/**` (including `scripts/tests/**`), `infra/**`, `docs/**`,
  `build.sbt`, `project/**`, `packaging/**`, `tests/**`, `modules/**`, `README.md`, `CLAUDE.md`,
  `.claude/**`, `datasets/**`, `load-tests/**`, `prompts/**` and `reports/**`.
- The runner's only scan of `experiments/` looks for `raw/**/run-record.json`.
- The deletion appears as a tracked change in the human's commit. Git history keeps the file.
