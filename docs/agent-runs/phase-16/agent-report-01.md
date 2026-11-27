# Phase 16 agent report 01: experiment-engineer, work order 01 (verbatim)

STATUS: COMPLETE
OWNER: experiment-engineer
WORK ORDER: docs/agent-runs/phase-16/work-order-01-experiment.md (Phase 16 step 1). Draft a feasibility and gap plan covering the seven spec evaluation groups. No cloud traffic, no gated scripts, no production change, no new raw results.

The plan covers all seven groups. Each spec metric is marked OFFLINE, REDEPLOY, HUMAN or NOT-FEASIBLE, with its committed inputs and sha256. Each group also gets label provenance and independence, proposed manifests and scripts, a variability approach and threats to validity. The plan ends with a recommended offline scope (USD 0) and an optional redeploy scope (about USD 30-45, UNVERIFIED). One thing needs attention first: `sbt check` failed on its first run and passed on its second (details under TEST RESULTS).

FILES CREATED:
- /home/daniel/Projects/ScholarChain/experiments/p16-evaluation/PLAN.md (800 lines, untracked)
- Scratch only, not in the repo: probe scripts and two sbt logs (sbt-check.log, sbt-check-2.log) under /tmp/claude-1000/-home-daniel-Projects-ScholarChain/4b4714cb-8ca0-4082-b4db-bb38f9bed165/scratchpad/

FILES MODIFIED: none. `.claude/.last-test-attempt` and `.claude/.last-test-run` were touched by sbt's own tasks.

COMMANDS RUN:
- Read-only inspection: the spec (lines 2071-2139), experiments/README.md, Phase 15 decisions 16 and 18-22, all experiment raw and derived summaries, the ER gold set, queue and harness, the Spark and RAG tests, docs/agent-runs/**, reports/deployments/**, git log.
- `python3 -I -W error::ResourceWarning experiments/tools/test_derive.py` and `test_build_labels.py`.
- `sha256sum -c` of the human's scratch export against experiments/e0-fused-retrieval/inputs/SHA256SUMS.
- `git show <commit>:experiments/tools/derive.py | sha256sum` for b4ac442, 558745d, d2eaf76 and 495e374.
- Read-only probe scripts (scratchpad) over the gold labels, the export, e0 raw and the factory evidence.
- `sbt check` twice, and `sbt "services/testOnly scholarchain.services.worker.QueryWorkerSuite"` once.
- No AWS CLI or MCP call, no gated script, no write outside experiments/**.

TEST RESULTS:
- test_derive.py: "Ran 61 tests ... OK". test_build_labels.py: "Ran 10 tests ... OK".
- `sbt check` run 1: FAILED, exit 1, 889 s.
  - `[error] Failed: Total 224, Failed 1, Errors 0, Passed 223` / `[error] Failed tests: scholarchain.services.worker.QueryWorkerSuite`.
  - The test "a last delivery that overruns its whole-job bound is settled at once" got `Unacked(job-route-0001, SETTLE_TIME_LIMIT)` where it expected `Failed(job-route-0001, TIMEOUT)` (QueryWorkerSuite.scala:450).
  - Every other project passed. markTestRun did not run.
- Suite alone: `Passed: Total 48, Failed 0`.
- `sbt check` run 2 (same tree, nothing changed): PASSED, exit 0, 867 s. Exact tail:
```
[info] Passed: Total 402, Failed 0, Errors 0, Passed 402
[info] Passed: Total 402, Failed 0, Errors 0, Passed 402
[info] Passed: Total 159, Failed 0, Errors 0, Passed 159
[info] Passed: Total 526, Failed 0, Errors 0, Passed 526, Ignored 2
[info] Passed: Total 445, Failed 0, Errors 0, Passed 445, Ignored 3
[info] Passed: Total 224, Failed 0, Errors 0, Passed 224
[info] Passed: Total 125, Failed 0, Errors 0, Passed 125
[info] Passed: Total 15, Failed 0, Errors 0, Passed 15
[info] Passed: Total 137, Failed 0, Errors 0, Passed 137
[info] Passed: Total 286, Failed 0, Errors 0, Passed 286
[info] Passed: Total 5, Failed 0, Errors 0, Passed 5
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] Total time: 867 s (0:14:27.0), completed Nov 27, 2026, 1:14:11 PM
```
- Observed outcome: 1 of 2 full runs passed. This looks like a timing flake, which is UNVERIFIED (finding F7).

VALIDATION RESULTS:
- The scratch export matches the committed checksums: 10 of 10 OK.
- All four derive generators can be recovered from git, and each sha256 matches the one recorded in its derived manifest:
  - v10 344d0118 at b4ac442 (C r1)
  - v11 1c244bc1 at 558745d (C r2)
  - v12 3f69a1a1 at d2eaf76 (A, D-load, F)
  - v13 4092c7b3 at 495e374, which is HEAD (D-scaling, e0)
- I did not run the byte-identical regeneration check (see RISKS F5).

RUN RECORDS: none. No experiment ran. The plan proposes these runs, each needing a manifest, review and a human approval record: p16-repro-regen, p16-er-gold, p16-graph-integrity, p16-spark-known-graphs, p16-rag-benchmark, p16-answer-audit, p16-factory-evidence, p16-clean-build, and a bounded-pipeline replay by deploy-engineer.

RAW RESULT LOCATIONS: none created. Existing experiments/*/raw/** is untouched.

DERIVED RESULTS AND LIMITATIONS: none produced. PLAN.md quotes committed Phase 15 derived values as measured facts. Counts it marks "probe" come from unreviewed scratch scripts and will be recomputed by the Phase 16 runs.

What can be measured offline:
- **Entity resolution.** The harness can run unchanged. The gold set has 230 human labels (MATCH 199, NON_MATCH 26, AMBIGUOUS 5) from one labeler, with no inter-annotator agreement. 127 eligible items are unlabelled.
  - LLM path: not feasible, because no LLM adjudicator exists (only `none` and the `fake` stand-in).
  - 10K run: coverage and unresolved rate are available from experiment A's raw Spark report. Per-path counts are not, because that report lived in S3.
- **Graph correctness.** All checks run on the committed extract plus the full export. The full export is pinned by sha256 but its only copy is on the human's disk. The plan cites existing Spark known-small-graph tests and adds an independent recomputation on the real 10K graph.
- **Retrieval.** e0 r1 gives fused Recall/Precision, MRR and nDCG.
  - Semantic Recall@K: not feasible (no vector catalog).
  - Graph-only and vector-only end to end: need G9 engineering plus a redeploy.
  - OpenSearch: recommend skipping.
- **Answer quality.** Coauthor-edge validity has n = 0 on real data, because every edge, path and temporal question in e0 abstained. A fixture-level check is available through the RAG BenchmarkSuite. The plan includes a human rating rubric and sheet.
- **Performance.** Throughput, percentiles, errors, scaling delay (at 60 s ECS and 300 s EMR resolution), recovery time and cost are available. Every experiment has exactly one run, so there is no run-to-run variability.
- **Agentic factory.** A deterministic parser can produce these counts, each with a stated reliability. Hook blocks are only a lower bound, because hooks keep no log.
- **Reproducibility.** Clean-checkout build, regeneration of every derived table, and checks on the 27 deployment records are all offline. The bounded-pipeline replay must go through deploy-engineer.

COST: USD 0.

ASSUMPTIONS:
- The redeploy cost uses Phase 15 figures, all UNVERIFIED: about USD 11/day standing environment with Neptune db.r8g.large, and USD 2.4-4.4 for a 10K pipeline run.
- Treating the fused bundle's two evidence lists as a stand-in for "vector-only" is UNVERIFIED and is labelled as such in the plan.

RISKS:
- **F1.** Experiment A's raw `spark-run-report.json` contains Spark task and shuffle totals (16,780 tasks; shuffle read 1.85 GB, write 1.73 GB). derive v12/v13 and decision-18 item 2 both say these were not collected. I can fix derive; correcting the decision record is the human's call.
- **F2 / F3.** In e0, 12 of 21 abstentions are identity LOW_CONFIDENCE (for entity-resolution-engineer and rag-engineer) and 4 are SYNTHESIS_FAILED (for rag-engineer and infra-engineer). These are measured behaviour, not tuned.
- **F4.** The only copy of the full export is on the human's disk.
- **F5.** The guard refused three of my commands:
  1. A derive regeneration that wrote output to the scratchpad. It named a raw path alongside a log redirect, so the guard treated it as a raw write. I did not retry it in any form, so the regeneration check was not run.
  2. A glued-argument `git show` loop. I re-ran it with literal arguments, as the guard instructs.
  3. A grep for the bounded-pipeline script combined with python. I split it into separate calls.
- **F6.** For infra-engineer: the runner recorded negative latencies for e0 q17, q18 and q31. derive drops these rows silently (`requests200` 30 against the runner's 33).
- **F7.** For service-engineer: the QueryWorkerSuite flake above.

MANUAL ACTION REQUIRED: the human decides D1-D9 in PLAN.md section 11:
- D1: the offline collector protocol.
- D2: the 5 AMBIGUOUS ER items, and any extra labels.
- D3: durable archive of the export.
- D4: correcting decision-18 item 2.
- D5: consent for a count-only parser over local session transcripts.
- D6: answer ratings (about 1 hour).
- D7: external provenance spot-check.
- D8: classifying the out-of-cadence commits (f920af1, 26e878b, 1c35480, 4d04d13, 492068c).
- D9: offline only, or offline plus the optional redeploy.

BLOCKED-ON OWNER: none for this step. Information routed: service-engineer (F7), infra-engineer (F6), entity-resolution-engineer and rag-engineer (F2, F3).
BLOCKED-ON EVIDENCE: none.
NEXT GATE: the human's scope decision on PLAN.md, then code review of each manifest and script, then a reproducible run with immutable raw results reviewed by the human.
