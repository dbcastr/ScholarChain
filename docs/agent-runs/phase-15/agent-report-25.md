# Phase 15 agent report 25: experiment-engineer, work order 14 (manifests for the 10K and 50K inputs)

Archived by the orchestrator on 2026-11-22, verbatim from the agent's final report.

STATUS: COMPLETE
OWNER: experiment-engineer
WORK ORDER: docs/agent-runs/phase-15/work-order-14-experiment.md. Update the experiment manifests and the README for the 10K and 50K inputs, and extend derive.py with tests where an experiment needs it. I read decisions 06, 07 and 08 and agent-reports 18 to 24.

## Summary
- **A** now collects the 10K run (`neptune_load` true).
- **B** is unblocked on the 50K run, behind the option (a) go/no-go.
- **C** covers about 9,250 units.
- **D and F** point at the 10K-loaded services.
- **b0** is unchanged and still valid.
- **derive.py v8** computes B's go/no-go from A's raw files. It needs no runner change.
- `test_derive.py` passes 30 of 30. All 8 manifests pass the runner's own validator.
- No runs, no AWS calls, no commits. Nothing written outside experiments/** except scratch files.

## Things that differ from what the work order asked for, or that you should know
1. **A larger primary node does not affect only ER.** The Spark driver runs in client mode on the primary (`infra/emr/steps/scholarchain-stage.sh:1371`, `spark-submit --master yarn --deploy-mode client`). B's note and the README therefore say: ER runs in one JVM on the primary; Hadoop tasks and Spark executors run on core nodes; Spark stage times are compared with a caveat. Whether EMR's default driver memory follows the primary instance type is UNVERIFIED.
2. **D and F must finish before deploy 2.** The 50K deploy changes the configuration baked into the services image, and the 50K run adds a second set of about 9,250 vectors (about 18,500 in the bucket). This is in the README execution order.
3. **C's drain has little slack.** 3 sessions of 3600 s allow about 10,800 calls at 60 per minute. 9,250 units need at least 154 min, and about 2.5-3 h with throttling. An unfinished drain is reported as not drained, never re-tuned.
4. **The linear projection can understate the 50K candidates.** Candidate pairs grow with the square of each block's size, up to the block cap. derive reports a quadratic sensitivity (candidates x 25) next to the decided linear rule, and labels it as not the rule.

## FILES CREATED
None in the repository.

Scratch only (/tmp/claude-1000/-home-daniel-Projects-ScholarChain/c1d5cfaa-d0e5-409e-bece-e85df202a846/scratchpad/):
- notes.py, notes.json (note drafts with length checks)
- validate-manifests.sh (runs the runner's validator)
- mut.U4r50D/ (mutation copies)

## FILES MODIFIED
- /home/daniel/Projects/ScholarChain/experiments/a-pipeline-baseline/manifest.json (notes only):
  - 10K input, snapshots (dblp 2026-10-03, ORCID 2026-10-22 with orcid-redact-v1, OpenAlex and Crossref by API retrieval start date, OpenCitations not ingested);
  - expected scale, and the configuration this run depends on;
  - p14-sample-08 kept as a size reference only;
  - collection bound USD 0.25; the pipeline run about USD 2.40-4.40 (agent-report-18 section 1), proposed bound USD 4.40.
- /home/daniel/Projects/ScholarChain/experiments/b-pipeline-burst/manifest.json (notes only):
  - unblocked: 50K input, `neptune_load` false, configuration identical to A apart from the input globs and the 50K-only embed-enqueue values;
  - go/no-go with the exact counters;
  - fallback (b), the A-against-B comparison, collection bound USD 0.25, the 50K run about USD 3.00-6.60, proposed bound USD 6.60.
- /home/daniel/Projects/ScholarChain/experiments/c-embedding-backlog/manifest.json (notes only): about 9,250 units, one SQS message each; drain 2.5-3 h at 60 per minute; G3 justified, not built; the series to read.
- /home/daniel/Projects/ScholarChain/experiments/d-query-load/manifest.json, /home/daniel/Projects/ScholarChain/experiments/d-query-scaling/manifest.json, /home/daniel/Projects/ScholarChain/experiments/f-failure-recovery/manifest.json (notes only):
  - point at the 10K-loaded services (Neptune plus about 9,250 vectors);
  - the stale corpus text is fixed: the 15.8 s latency is labelled as measured on the sample corpus;
  - design, bounds, Haiku quota 10 and request target 4 unchanged. Parameters, costBoundUsd and maxDurationMinutes unchanged in every manifest.
- /home/daniel/Projects/ScholarChain/experiments/tools/derive.py: generator v7 -> **v8** (see below).
- /home/daniel/Projects/ScholarChain/experiments/tools/test_derive.py: version assertion, 3 new tests, docstring.
- /home/daniel/Projects/ScholarChain/experiments/README.md:
  - new section "10K and 50K inputs (work order 14)": the runs table, the B go/no-go, A against B, C, D and F, the infra values this depends on, limitations;
  - new section "derive.py v8";
  - updated status, layout row, manifest table, budget, G6 row, and a new execution order (the step 1f order kept as history).

## derive.py v8: which work-order items were added, from raw files the runner already collects
- `orcid.INPUT_SPLITS` (with `orcid.INPUT_RECORDS`, `.ACCEPTED`, `.REJECTED`): **added**, from the normalize counters in hadoop-pipeline-report.json.
- ER preflight and resources lines: **added**, best-effort. They are parsed by regex from any string in execution-history.json, so they appear if infra surfaces them verbatim in the ER stage record. Otherwise they read "not collected". When present, they are cross-checked against the Hadoop counters.
- `exportRecordsDeclared`: **added as its equivalent**, the recordCount of the 5 datasets embed-enqueue opens, summed from spark-run-report.json. The Spark exporter checks that the load-export count equals the Parquet count.
- Option (a) inputs (agent-report-22 Q4): **added**:
  - blocking, candidates and identifiers counters, and the stats values (witness keys stay in raw);
  - oversize share = OVERSIZE_BLOCK_MEMBERS / MAP_OUTPUT_RECORDS of the scholarchain-blocking job;
  - the duration of the ER EMR step `entity-resolution`.
- `embeddingSelection.selected` / `.shortfall` and loader `storeCalls`: **not added**. They are in no raw file (RAG run manifest, loader output), and no experiment needs them. C's `messagesSent` counts the enqueued units. derive lists both as not collected.
- New outputs:
  - `er_scale_counters.csv`;
  - `summary.json` `scaleInputs` (A, B, b0);
  - `burstProjection` (A only):
    - `measured10k`;
    - `linear`: x 5 through a mirror of er-memory-preflight-v1 (2400 / 6000 bytes, x 1.5), with the verdict at 12 GiB;
    - `quadraticSensitivity`;
    - the ER step time x 5 and x 25;
    - the export total x 5 against 2,500,000;
    - `allConditionsMet`: null, never true, when an input is missing;
  - a BURST PRECONDITION line at the top of A's summary.md. It computes the rule's outcome; the decision stays the human's.

## COMMANDS RUN
- Read-only reads and greps:
  - the work order, decisions 06-08, agent-reports 18-24, work-order-13;
  - experiments/**;
  - scripts/run-experiment.sh, scripts/lib/experiment.sh, scripts/check.sh, scripts/tests/test-experiment-lib.sh;
  - infra/terraform/workflow.tf, infra/terraform/variables.tf, infra/emr/steps/scholarchain-stage.sh;
  - hadoop PipelineDriver, NormalizeJob, CandidateJobs and JobSupport; ER MemoryPreflight, ResolveCli and ExportReader; rag EmbeddingCommands and BoundedIngestion; storage SparkLoadExport and EmbeddingWork; spark RunReport, GraphAnalyticsPipeline and LoadManifests;
  - .claude/hooks/verify-tests-ran.sh; the b0 and p14 evidence files.
- `python3 -I -W error::ResourceWarning experiments/tools/test_derive.py`: baseline before any change (27 OK), then after each change.
- `python3 -I experiments/tools/test_derive.py`: the work-order gate.
- Mutation runs in scratch copies (`python3 -I <copy>/test_derive.py`).
- `python3 -I <scratch>/notes.py`, plus one inline python3 that wrote the notes lines into the 6 manifests.
- `bash <scratch>/validate-manifests.sh`: sources scripts/lib/common.sh and experiment.sh and calls `sc_experiment_manifest_errors` on every manifest.
- `git diff --stat`, `git status --short`, `ls`.
- Guard refusal: `rm -rf "$S"` on a scratch path held in a variable was BLOCKED (recursive rm). I did not retry any variant. I used a fresh `mktemp -d` directory, so no deletion was needed.
- No sbt or check.sh process: the Stop hook's relevant set excludes experiments/**, and no relevant uncommitted file is newer than `.claude/.last-test-run` (2026-11-22 17:43:37, checked).

## TEST RESULTS
`python3 -I experiments/tools/test_derive.py`, exact tail:
```
test_burst_projection_from_10k_counters (__main__.DeriveTests.test_burst_projection_from_10k_counters) ... ok
test_burst_projection_inputs_missing_and_burst_kind (__main__.DeriveTests.test_burst_projection_inputs_missing_and_burst_kind) ... ok
test_er_preflight_mirror (__main__.DeriveTests.test_er_preflight_mirror) ... ok
...
----------------------------------------------------------------------
Ran 30 tests in 0.070s

OK
exit 0
```
- The same command with `-W error::ResourceWarning` (the check.sh G12 form): "Ran 30 tests in 0.072s / OK", exit 0.
- No `__pycache__` was written under experiments/tools.
- Mutation checks: 5 reverts in scratch copies were each caught (FAILED):
  - `>` instead of `>=` for OK;
  - the quadratic factor set to 5;
  - every Spark dataset counted;
  - an unknown input treated as met;
  - repeated preflight lines not de-duplicated. The first test run missed this one; I added a repeated-line assertion, and it is now caught.
- test_er_preflight_mirror also reads MemoryPreflight.scala and ResolveCli.scala (read-only) and fails if the constants or line formats drift.

## VALIDATION RESULTS
- The runner's validator (`sc_experiment_manifest_errors`, scripts/lib/experiment.sh as on disk now):
  - VALID: a-pipeline-baseline, b-pipeline-burst, b0-emr-scaling-sample-07, c-embedding-backlog, d-query-load, d-query-scaling, e-retrieval-modes, f-failure-recovery;
  - exit 0.
- Note lengths are at most 2000 characters: 1881, 1933, 1856, 1985, 1995, 1992. None contains a backquote, `$(`, a backslash or `://`.
- b0: byte-identical to HEAD (`git diff --quiet`). Its referenced files exist, and pipeline-run-report.md lines 112-113 still say what the manifest claims. Its 300 s series stay available until about 2027-01-20.

## RUN RECORDS
None: no experiment ran.

## RAW RESULT LOCATIONS
None.

## DERIVED RESULTS AND LIMITATIONS
- No derived results; only the derivation code changed.
- Every scale and cost figure is an UNVERIFIED estimate from agent-reports 18-24.
- The projection is linear by rule.
- `embeddingSelection.*` and `storeCalls` are not experiment raw data.
- The A-against-B comparison script is deferred until both derived summaries exist, so that it can be checked against real output.

## COST
USD 0. No AWS calls.

## ASSUMPTIONS
- "Fits a heap of about 12 GiB" means a linear-projection verdict of OK at 12 GiB, i.e. a recommended -Xmx of at most 12 GiB. LOW_HEADROOM is not a go.
- The ER mention count is `scholarchain.normalize/written.mentions`, which is the export author-mentions dataset that the preflight counts.
- The EMR step name `entity-resolution` and the job name `scholarchain-blocking` stay as they are today.

## RISKS
- The validator passed against scripts/lib/experiment.sh while infra-engineer may still change it. Re-run it after their work lands.
- Depending on the scale, the ER heap is only borderline:
  - real records are larger than synthetic ones, so OK at 12 GiB is not a guarantee;
  - the ER step at 50K may exceed the 60-minute step timeout. derive reports the projected step time but cannot read the timeout (it is not in the run record).
- C's 3-session cap (above), and the D/F-before-deploy-2 ordering (above).

## Values I depend on from infra-engineer (work order 13), as listed in the README
- The 10K/50K configuration selection, and the crossref and openalex snapshot dates (the placeholder must be refused until filled).
- Partitions 6/3/6/6/6.
- `--selection-policy embedding-selection-v1` and `--selection-target 9250`.
- `embed_work_max_duration_seconds` 3600 and `embed_enqueue_timeout_seconds` 900.
- storage-loader 8192 MiB (10K).
- `--max-export-records 2500000` and embed-enqueue 8192 MiB (50K).
- ER -Xmx about 10g on 10K and 12g on 50K.
- The dblp split size.
- Optionally, surfacing the ER stderr preflight and resources lines verbatim in the ER stage record.
- `service_autoscaling_request_target` 4.
- `emr_stage_timeout_minutes`, EBS size and primary instance type, decided for 50K after option (a).

## MANUAL ACTION REQUIRED
- Human:
  - review the manifests and the README;
  - approve the proposed run bounds (USD 4.40 for 10K, USD 6.60 for 50K) in the pipeline-run approval records;
  - commit;
  - make the go/no-go decision from A's BURST PRECONDITION after the 10K run.
- Orchestrator: route the Spark-driver caveat and the deploy-2 ordering to infra-engineer and deploy-engineer.

## BLOCKED-ON OWNER
None.

## BLOCKED-ON EVIDENCE
None.

## NEXT GATE
Code review of experiments/**, human approval of the manifests and cost bounds, then the reproducible 10K run and immutable raw results reviewed by the human.
