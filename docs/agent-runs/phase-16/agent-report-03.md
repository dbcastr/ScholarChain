# Phase 16 agent report 03: experiment-engineer, work order 02 (verbatim)

STATUS: COMPLETE
OWNER: experiment-engineer
WORK ORDER: docs/agent-runs/phase-16/work-order-02-experiment.md. Build the Phase 16 offline tooling from the approved PLAN.md: fold in review-report-02's two minor findings, then write the collector, the manifests, the scripts and their self-tests. Nothing was run against real inputs.

Summary: everything in the work order is built. All 11 self-test files pass (52 new tests, plus the existing 61 + 10). `sbt check` passed, exit 0. There are 10 committed-ready manifests. The answer-rating manifest exists only as a template, because D6 is still open and the files it would pin do not exist yet. No raw result was produced. No existing raw directory was touched. Nothing was written under ratings/. No AWS call, no gated script, no production change.

FILES CREATED (all untracked):
- Collector and shared code:
  - /home/daniel/Projects/ScholarChain/experiments/tools/offline_run.py (collector)
  - /home/daniel/Projects/ScholarChain/experiments/tools/p16common.py (checksums, run-record checks, input pinning, output guard, PLAN.md section 1 intervals)
  - /home/daniel/Projects/ScholarChain/experiments/tools/p16testkit.py (test support only)
- Derivation scripts:
  - /home/daniel/Projects/ScholarChain/experiments/tools/graph_checks.py
  - /home/daniel/Projects/ScholarChain/experiments/tools/er_gold_derive.py
  - /home/daniel/Projects/ScholarChain/experiments/tools/owner_test_tables.py (PLAN.md calls it test_inventory.py; renamed so that every test_*.py file is a self-test; PLAN.md section 15 notes this)
  - /home/daniel/Projects/ScholarChain/experiments/tools/regen_check.py (regeneration and clean-build tables)
  - /home/daniel/Projects/ScholarChain/experiments/tools/answer_audit.py (rules answer-audit-v1)
  - /home/daniel/Projects/ScholarChain/experiments/tools/retrieval_tables.py
  - /home/daniel/Projects/ScholarChain/experiments/tools/perf_tables.py (used instead of a derive v14; derive.py v13 is unchanged)
  - /home/daniel/Projects/ScholarChain/experiments/tools/factory_metrics.py
  - /home/daniel/Projects/ScholarChain/experiments/tools/deploy_records.py
  - /home/daniel/Projects/ScholarChain/experiments/tools/make_rating_sheet.py
  - /home/daniel/Projects/ScholarChain/experiments/tools/ratings_derive.py
- Self-tests, each under /home/daniel/Projects/ScholarChain/experiments/tools/:
  - test_p16common.py, test_offline_run.py, test_graph_checks.py, test_er_gold_derive.py
  - test_owner_test_tables.py (also covers regen_check.py)
  - test_answer_audit.py (also covers retrieval_tables.py)
  - test_perf_tables.py
  - test_factory_metrics.py (also covers deploy_records.py)
  - test_ratings.py (make_rating_sheet.py and ratings_derive.py)
- Manifests (sha256 values below), each at /home/daniel/Projects/ScholarChain/experiments/<id>/manifest.json, plus /home/daniel/Projects/ScholarChain/experiments/p16-answer-rating/manifest.template.json.

FILES MODIFIED:
- /home/daniel/Projects/ScholarChain/experiments/p16-evaluation/PLAN.md (untracked; now sha256 ebed8e4caddeab6f48d62e48c2ca047395d7827124285d849928b1b2720025ba). Changes:
  - Repair 02 change 1, section 6.3: the D-scaling before/after split is now the primary result.
    - The boundaries come from the run's own series: T1 is the first DesiredTaskCount period above 1, and T2 is the end of the first RunningTaskCount period at the new level. Requests between them form a transition segment.
    - Each segment with n >= 30 gets a moving-block bootstrap (block 5, 2,000 resamples, seed 20261127), labelled "assumes stationarity within the segment".
    - The whole-run block bootstrap is secondary, labelled "assumption not satisfied". The order-statistic interval is labelled "assumes i.i.d., not satisfied".
  - Repair 02 change 2, section 2.3: the ER cluster rule is pre-registered.
    - The cluster is the pair's workId, which is unique within the same-work stratum.
    - The 28-item census stratum is held fixed in every resample. Weights are 1 and 329/202.
    - The interval is labelled "sampling of the same-work stratum only".
  - Also: the status line, the 2.4 cross-reference, and a new section 15 with the two "Repair 02 change" lines plus implementation notes.

COMMANDS RUN:
- Reads of the work order, prompt, decisions 01 and 02, review-report-02, agent-report-02, PLAN.md, the raw and derived layouts, derive.py, core and Spark model sources, and the subset SHA256SUMS files.
- Read tool on scripts/run-experiment.sh:180-340, scripts/lib/common.sh:110-210 and provenance.sh:60-110, plus several docs/agent-runs files.
- Key-only peeks at the first line of the off-repo crossref and openalex files and the head of the dblp XML, to learn the schemas. These were not runs.
- One scratchpad hashing script (repository files only) and one scratchpad manifest writer.
- `offline_run.py --validate-manifest` on each of the 10 manifests.
- Every self-test, then `sbt check`.
- Four guard-dangerous refusals. None was retried in another shell form; I switched to the Edit tool or a scratchpad script, as the guard advises:
  1. `ls ...; grep -n "...export..." docs/agent-runs/phase-11/...` was refused as a write to docs/agent-runs (the word "export" in a grep pattern). I read the file with the Read tool instead.
  2. A `sed -n ... | grep -n "...\*..."` over model/*.scala was refused as an execution of scripts/deploy.sh (D4). This looks like an over-block. I read the file with the Read tool instead.
  3. A python heredoc edit containing `* 0` was refused as naming a gated script (D4 glob rule). I made the edit with the Edit tool.
  4. A `for d in ...; do printf ... "$d"` loop was refused (dynamic command word). I computed the hashes with a scratchpad script instead.
  Refusals 2 and 3 add evidence to review-report-02's note that the D4 rule over-blocks some read-only commands. That is for factory-engineer, through the human.

TEST RESULTS (each observed in this run; every self-test run as `python3 -I -W error::ResourceWarning experiments/tools/<file>`):
- test_p16common: Ran 12 tests, OK
- test_offline_run: Ran 14 tests, OK
- test_graph_checks: Ran 11 tests, OK
- test_er_gold_derive: Ran 3 tests, OK
- test_owner_test_tables: Ran 3 tests, OK
- test_answer_audit: Ran 2 tests, OK
- test_perf_tables: Ran 4 tests, OK
- test_factory_metrics: Ran 2 tests, OK
- test_ratings: Ran 4 tests, OK
- test_derive (existing, run with -B): Ran 61 tests, OK
- test_build_labels (existing, run with -B): Ran 10 tests, OK
- `sbt check`: exit 0, about 11 min. Exact totals lines:
  ```
  [info] Passed: Total 402, Failed 0, Errors 0, Passed 402
  [info] Passed: Total 159, Failed 0, Errors 0, Passed 159
  [info] Passed: Total 526, Failed 0, Errors 0, Passed 526, Ignored 2
  [info] Passed: Total 402, Failed 0, Errors 0, Passed 402
  [info] Passed: Total 445, Failed 0, Errors 0, Passed 445, Ignored 3
  [info] Passed: Total 224, Failed 0, Errors 0, Passed 224
  [info] Passed: Total 125, Failed 0, Errors 0, Passed 125
  [info] Passed: Total 137, Failed 0, Errors 0, Passed 137
  [info] Passed: Total 15, Failed 0, Errors 0, Passed 15
  [info] Passed: Total 286, Failed 0, Errors 0, Passed 286
  [success] Total time: 651 s (0:10:51.0), completed Nov 27, 2026, 2:29:36 PM
  [info] Passed: Total 5, Failed 0, Errors 0, Passed 5
  [info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
  ```
  The full log is at /tmp/claude-1000/-home-daniel-Projects-ScholarChain/4b4714cb-8ca0-4082-b4db-bb38f9bed165/scratchpad/sbt-check-1.log.

VALIDATION RESULTS:
- All 10 manifests print `PASS ... validation only, nothing was run`. A self-test also validates every committed p16-* manifest.
- Collector gates. These mirror run-experiment.sh:294-316, common.sh:180-199 and provenance.sh:80-92, minus account_id and outputs_sha256.
  - The record must be tracked, a regular blob, unmodified and under docs/agent-runs/. It must also be named experiment-approval-<run_id>.md, which is stricter than the cloud runner.
  - All 11 keys must be present. experiment_run_approved must be true.
  - experiment_id, manifest_path, manifest_sha256, environment (local), region (none) and cost_bound_usd (0) must equal the manifest.
  - run_id must match the regex. expires_utc must be in the future and at most 72 h after the record's last commit.
  - git_sha must be 40 hex, an existing commit and an ancestor of HEAD, with only the record differing.
  - The tree must be clean. The raw directory must not exist (exit 26). The run ID must be unused. Every input sha256 must match, including off-repo files pinned through SHA256SUMS (exit 11). --work-dir must be outside the repository.
  - Each refusal has a self-test case on a synthetic git repository.
- Once the raw directory exists, any failure, including an unexpected exception, still writes run-record.json with status FAILED, and the run is kept.
- The derive scripts:
  - refuse any output that resolves inside experiments/*/raw/;
  - re-verify the raw sha256 values and the input sha256 values;
  - are byte-deterministic (tested);
  - write measured values only;
  - default to experiments/p16-evaluation/derived/<run_id>/.
- Every tool sets sys.dont_write_bytecode. Without this, the collector would refuse its own run: importing its helper modules would leave an untracked __pycache__ and fail the clean-tree check. I removed the cache the first test runs created. No __pycache__ remains.

MANIFESTS AND SHA256 (for the human's approval records; run IDs are suggestions):
- experiments/p16-repro-regen/manifest.json: 6137d34b743ecda0a269fabff9cfb4fc2685d8cfb46f1d74ac3dc101e266b9bd (run p16-repro-regen-r1)
- experiments/p16-er-gold/manifest.json: 63542bd410f41936b983db2d306f3a010819c5ee3a1b1814a17313292813ccdd (p16-er-gold-r1)
- experiments/p16-graph-integrity/manifest.json: 0c3e9485d0f08b008f1a341e8c681a93e647a2fc7c5d3cd2b250a122718285d7 (p16-graph-integrity-r1)
- experiments/p16-spark-known-graphs/manifest.json: c8c9054a5a9aafc3077c29b00293edc5f375a0fc2c24ca21047dccc9fb1e6489 (p16-spark-known-graphs-r1)
- experiments/p16-rag-benchmark/manifest.json: 3971615d1f3073cf0f8269cdd7180c627e6aa644bff8af459112842f58e93ef5 (p16-rag-benchmark-r1)
- experiments/p16-answer-audit/manifest.json: 43165a8f761ed63527c54f6138627f4e2d11f138307889c5e28c5cc490b98c44 (p16-answer-audit-r1)
- experiments/p16-perf-tables/manifest.json: 5a9f1414f0757e40b51d6b68153d09f8832649e8d1421935f80ee1d410086fdf (p16-perf-tables-r1)
- experiments/p16-factory-evidence/manifest.json: 6fe4f90b89ea4fb1fa480d34b8cd13d51602740b0bca0d888ebacc2e19ed41a7 (p16-factory-evidence-r1)
- experiments/p16-clean-build/manifest.json: 146c2a0224fd6f2100ea976f635f1dc18be0323575db0070fc8f2f734fbabd49 (p16-clean-build-r1, -r2, ... one per attempt)
- experiments/p16-deploy-records/manifest.json: eb3ad593d3f37a9119fdb52b252386b53852ad8f303585c3976e3ce176432d1a (p16-deploy-records-r1)
- experiments/p16-answer-rating/manifest.template.json: 96cbd7bc6399847668d55b42c0ff854904dc06a231babfd31c35a3367efe1da4. This is not approvable: it is a template until D6 is decided.

Approval record format (one file per run, written and committed by the human): docs/agent-runs/phase-16/experiment-approval-<run_id>.md, with these lines:
```
experiment_id: <id>
manifest_path: experiments/<id>/manifest.json
manifest_sha256: <above>
git_sha: <40-hex commit containing the manifests and tools>
environment: local
region: none
run_id: <run_id>
expires_utc: <YYYY-MM-DDTHH:MM:SSZ, <= 72 h after the record's commit>
cost_bound_usd: 0
approved_by: <name>
experiment_run_approved: true
```
The approval-record commit must change nothing else. Each record covers one run.

RUN RECORDS: none. No experiment ran.
RAW RESULT LOCATIONS: none created. Existing experiments/*/raw/** is untouched.
DERIVED RESULTS AND LIMITATIONS: none produced. Limitations of the tools as written:
- The export field names (Work properties year, primarySource, doi; AuthorMention workId, source, position, rawName; provenance) are taken from core's Graph.scala and Spark's CanonicalGraph.scala, not checked against the real export.
- The EXPECTED_ENDPOINTS edge-type table in graph_checks.py is pre-registered by me and is a reviewer item. If it is wrong, the endpoint-type rows will report false failures.
- The er-gold kind parses `sbt -batch export ...` output. Classpath lines are recognised heuristically.
- answer-audit-v1 audits numbers and IDs only, not prose. Rank tokens are counted as not audited.
- Fargate prices and the query-api task size (0.5 vCPU, 1 GB, from variables.tf defaults) are UNVERIFIED constants in the manifest.
- First-pass acceptance is a report-level proxy only. Hook-block counts are lower bounds.
COST: USD 0.

ASSUMPTIONS:
- The performance derivations need a manifest, so they get p16-perf-tables (a record-only kind). Retrieval tables share the p16-answer-audit run and default to <run_id>-retrieval.
- p16-clean-build builds 1fe6f30 (ratified Phase 15). To build the Phase 16 commit instead, the human changes `commit`, which changes the sha256.
- Off-repo roots come from environment variables: SCHOLARCHAIN_P16_EXPORT_DIR (default $HOME/scholarchain-scratch/e0-fused-retrieval/inputs) and SCHOLARCHAIN_DATASET_CACHE (required; here /home/daniel/scholarchain-cache).

RISKS:
- graph_checks loads the full export (about 490K graph edges) into memory. It is not measured on this 11 GB machine.
- The sbt kinds start `sbt -batch`. If a shared sbt server is running, it may conflict (UNVERIFIED).
- The clean-build kind runs `git clone` and `sbt check` as subprocesses. That is residual 3, so code review is the control.
- The derive scripts write to experiments/p16-evaluation/derived/ after a run, which makes the tree dirty. Later runs need those outputs committed first, or must run before deriving.
- Possible Phase 16 findings already visible in the frozen data (not results): q14's explain record shows a path-finder INVALID_REQUEST Neptune error.

MANUAL ACTION REQUIRED:
- The human commits the tools and manifests after code review, then writes and commits one approval record per run.
- Export SCHOLARCHAIN_DATASET_CACHE before running p16-graph-integrity.
- Decide D3, D6 and D8.
- Optional, for build-engineer: add `__pycache__/` to .gitignore.

BLOCKED-ON OWNER: none.
BLOCKED-ON EVIDENCE: none.
Follow-up: the bounded-pipeline replay (`--local`, twice) belongs to deploy-engineer and is not scripted here.

NEXT GATE: code-reviewer reviews the tools, manifests and PLAN.md repair 02. Then the human writes approval records, then a reproducible run with immutable raw results is reviewed by the human.
