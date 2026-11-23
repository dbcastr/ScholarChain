# Phase 15 agent report 22: entity-resolution-engineer, work order 10 (ER at the 10K and 50K scale, without OpenCitations)

Archived by the orchestrator on 2026-11-22, verbatim from the agent's final report. The work was resumed after the previous Claude Code session ended mid-round. The agent reports that an earlier 10,000-work scale probe at -Xmx6g exhausted the machine's RAM and likely contributed to that crash.

STATUS: COMPLETE
OWNER: entity-resolution-engineer
WORK ORDER: docs/agent-runs/phase-15/work-order-10-er.md (ER at the 10K/50K scale and without OpenCitations). Resumed after the earlier session ended; I reviewed the partial edits, finished the work, formatted it, and `sbt check` passes.

## Summary

- **Memory and time.** The ER code at HEAD would not have finished the 10K run. I measured it on a synthetic export with a 4 GiB heap, which is the default an m5.xlarge gives a JVM started without `-Xmx`, as the stage starts it today. At 233.5k candidates it peaked at 3.5 GB, about 15 KB per candidate. That runs out of memory at about 0.27M candidates, below the low end of the 10K estimate.
  - It also had hard 2 GiB limits that no heap fixes: each input part file was read as one byte array, and each output file was built as one string.
  - I removed both limits and cut the peak heap by 4.5x (776 MB at 233.5k candidates). Outputs are byte-identical to HEAD.
  - I added a counted control that runs before decoding (`er-memory-preflight-v1`). It refuses a run whose heap is too small, with exit 2 and a message naming the `-Xmx` to set. It never drops a candidate.
- **Assignments.** Confirmed: one MatchDecision row per resolved mention, from all sources.
- **No citations.** er-policy-v2 stays valid. The gold metrics are identical with and without citations, and no new policy version is warranted.
- **No new config field.** Nothing is blocked on domain-engineer. Three infra changes are needed (see MANUAL ACTION REQUIRED).

FILES CREATED:
- /home/daniel/Projects/ScholarChain/modules/entity-resolution/src/main/scala/scholarchain/er/input/CandidatePool.scala. Each decoded candidate's repeated strings (versions, feature names, IDs, snapshots, run ID) become one shared copy, and 0.0/1.0 feature values share one box. The record is still equal (`==`) to what was decoded.
- /home/daniel/Projects/ScholarChain/modules/entity-resolution/src/main/scala/scholarchain/er/pipeline/MemoryPreflight.scala. The `er-memory-preflight-v1` check.
- /home/daniel/Projects/ScholarChain/modules/entity-resolution/src/test/scala/scholarchain/er/scale/ScaleWorld.scala. Synthetic bibliography that follows Hadoop blocking-v1: Zipf-distributed surnames, given names and productivity, up to 3 sources per work, ORCID shares from agent-report-18.
- /home/daniel/Projects/ScholarChain/modules/entity-resolution/src/test/scala/scholarchain/er/scale/ScaleProbe.scala. Measurement tool, not a test. It writes a Hadoop-shaped export, then runs the read, resolve and write phases. It records each phase's time, its peak live heap after GC and its live heap afterwards.
- /home/daniel/Projects/ScholarChain/modules/entity-resolution/src/test/scala/scholarchain/er/scale/ScaleIoSuite.scala (7 tests).
- /home/daniel/Projects/ScholarChain/modules/entity-resolution/src/test/scala/scholarchain/er/scale/MemoryPreflightSuite.scala (5 tests).

FILES MODIFIED (all under modules/entity-resolution):
- `input/ExportReader.scala`:
  - reads part files line by line (`er-input-io-v1`), with the same `\n` splitting and 1-based line numbers as before;
  - applies the pool to candidates;
  - adds `countRecords` and `preflightCounts`.
- `pipeline/ResolveCli.scala`:
  - `Out.writeLines` now streams lines to the file (`er-output-io-v1`) and writes the same bytes as before;
  - `writeAll` passes iterators;
  - new option `--memory-preflight enforce|warn` (default enforce);
  - the preflight verdict and a resources line (counts, readMs, resolveMs, writeMs, maxHeap) go to stderr only, never into run outputs;
  - a test overload `run(args, env, maxHeapBytes)`.
- `resolve/Resolver.scala`:
  - a pair decision and its MatchDecision now share one Provenance value;
  - adjudication fields are only built when an adjudicator exists.
- `features/Features.scala`: feature maps share the 0/1 boxes.
- `policy/MatchPolicy.scala`: the `TERM:<feature>` rule strings are built once (`PolicyV2.termRule`). Weights, rules and thresholds are unchanged.

COMMANDS RUN:
- `sbt --client` against the existing shared sbt server, so I started no second sbt process:
  - `entityResolution/scalafmtAll`, `entityResolution/Test/scalafmtAll`, `entityResolution/Test/compile`;
  - `entityResolution/test`;
  - `export entityResolution/Test/fullClasspath`, `export hadoop/Test/fullClasspath`;
  - `hadoop/testOnly scholarchain.hadoop.config.LocalRawZoneSuite`;
  - `check` (twice).
- Scale probes (`java -Xmx2g` / `-Xmx3g -XX:+ExitOnOutOfMemoryError ... ScaleProbe`): 1000 works; 3000 works with the default distribution; 3000 works "sparse" (exponents 0.2, 4 researchers per work).
- Earlier in this work order, before the session restart, I also ran:
  - HEAD-vs-new probes at 1000 and 3000 works (HEAD at `-Xmx4g`);
  - one 3000-work probe at `-Xmx7g`. The HEAD run at that size was killed by the OS.
  - An attempted 10000-work probe at `-Xmx6g` never finished; the machine ran out of RAM. That probe likely contributed to the earlier crash, and I did not retry it.
- Gold pipeline:
  - Hadoop `PipelineDriver` (`-Xmx2g`) on `modules/hadoop/config/hadoop-local-er-gold.yaml`, and on a scratch copy with `opencitations: []` and the opencitations snapshot key removed;
  - then `ResolveCli` (`-Xmx1g`, adjudicator none and fake, decided-at 2026-11-22T00:00:00Z) and `EvaluationCli` (review-queue-er-gold-v1, gold/labels, `--samples datasets/samples`) for 3 variants × 2 adjudicator modes. The variants are: with citations; ablated (citations dataset removed from the export manifest); end-to-end without citations.
- Heap these need:
  - the unit tests in `sbt check` use tiny worlds (40 works) and need no extra heap;
  - ScaleProbe needs about 0.3 GB at 1000 works and about 0.8 GB peak at 3000 works, plus building the world; I ran those at `-Xmx2g`/`-Xmx3g`;
  - do not run 10000 works on this 11 GB machine.

TEST RESULTS:
- First `sbt check` failed only in `hadoop` (`LocalRawZoneSuite`, "manifest raw prefixes"). Cause: `datasets/dataset-manifest.yaml` (dataset-engineer, uncommitted) was being edited during the run; its mtime is 17:06:13, mid-check. The suite passed alone right after (Passed: Total 3). ER: 152/152.
- Second `sbt check`, exit 0. Exact tail:
```
[info] Passed: Total 381, Failed 0, Errors 0, Passed 381
[info] Passed: Total 381, Failed 0, Errors 0, Passed 381
[info] Passed: Total 152, Failed 0, Errors 0, Passed 152
[info] Passed: Total 489, Failed 0, Errors 0, Passed 489, Ignored 2
[info] Passed: Total 401, Failed 0, Errors 0, Passed 401, Ignored 3
[info] Passed: Total 215, Failed 0, Errors 0, Passed 215
[info] Passed: Total 125, Failed 0, Errors 0, Passed 125
[info] Passed: Total 15, Failed 0, Errors 0, Passed 15
[info] Passed: Total 137, Failed 0, Errors 0, Passed 137
[info] Passed: Total 286, Failed 0, Errors 0, Passed 286
[info] Passed: Total 5, Failed 0, Errors 0, Passed 5
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] elapsed time: 873 s (0:14:33.0)
```
- entityResolution went from 140 to 152 tests (12 new).
- I did not run the new tests against the old code. They call APIs that only exist now, so they would not compile there. The sharing assertions use `eq` and fail if the pooling or sharing is removed.

VALIDATION RESULTS:

**Byte identity with HEAD.** Observed before the restart, with a HEAD copy built from `git archive`:
- All six ER output trees and evaluation reports (3 variants × 2 adjudicator modes) were byte-identical between HEAD and the new resolver, feature, policy and reader/writer code.
- The later ResolveCli additions do not touch outputs: the preflight runs before decoding, the new lines go to stderr, and run-manifest parameters are unchanged.
- A test checks that `warn` and `enforce` runs write identical pair decisions.

**Q1. Memory and time.** Synthetic probes, Java 17 G1 on this workstation:

| Run | Candidates | Mentions | Peak live heap |
|---|---|---|---|
| HEAD, 3000 works | 233.5k | 31.5k | 3.50 GB (write phase; 4 GiB heap) |
| New, 3000 works | 233.5k | 31.5k | 776 MB |
| New, 3000 sparse | 108.4k | 31.5k | 463 MB |
| New, 1000 works | 61.8k | 10.4k | 240 MB |

- Fitted cost: 2505 bytes per candidate and 6073 bytes per mention. The preflight uses rounded-down floors of 2400 and 6000.

| Scale | Candidates / mentions | Peak heap | Recommended `-Xmx` (×1.5) |
|---|---|---|---|
| 10K | 0.3–2M / 110–150k | 1.4–5.9 GB | 2.1–8.9 GB |
| 50K | 1.5–10M / 550–750k | 7.1–29.6 GB | 10.6–44 GB |

- **Limits today.** The stage runs `java -cp ... ResolveCli` with no `-Xmx` (infra/emr/steps/scholarchain-stage.sh around line 1286). On m5.xlarge (16 GiB) the default heap should be 4 GiB (UNVERIFIED for EMR's JVM settings). The step timeout `emr_stage_timeout_minutes` defaults to 60.
  - With the default 4 GiB, the new code fits about 0.9M candidates with headroom, and the preflight refuses above about 1.5M.
  - So 10K is safe only with `-Xmx` of about 9–10 GiB.
  - At 50K, m5.xlarge covers only the low end (about 2–3M candidates at `-Xmx` 11–12 GiB). The high end needs an r5.2xlarge/r5.4xlarge-class primary node, or a future two-pass streaming resolver (a new work order).
- **Time.** 0.27–0.51 ms per candidate in total: 3000 works took 29 s read, 53 s resolve and 36 s write for 233.5k candidates.

| Scale | ER run time | Fits the 60-minute step? |
|---|---|---|
| 10K | about 2.5–17 min | yes |
| 50K | about 12–83 min | no, above about 6–7M candidates |

  - m5.xlarge single-thread speed is UNVERIFIED.
- **Local disk on the primary node.** About 1.4 KB of export plus 4.1 KB of output per candidate:
  - 10K: 1.7–11 GB;
  - 50K: 8–55 GB, against the 64 GiB default EBS volume.

**Q2. Assignments.** One MatchDecision per mention that joins a work record, across every source (dblp, Crossref, OpenAlex), in every cluster including singletons.
- Mentions with no work record are excluded and counted as `mentionsWithoutWork`.
- Verified: assignments equalled mentions in every probe (10,356; 31,471; 31,506).
- Expected rows: 10K 110–150k; 50K 550–750k. This is the full mention count, not the 35–45k dblp mentions (UNVERIFIED estimates).
- Other outputs: pair decisions have one row per evaluated candidate (candidates minus `candidatesNotEvaluated`), mirrored by `decisions/<outcome>`; researchers have one row per cluster.

**Q4. Counters to read from the 10K run before attempting 50K** (pipeline-report.json):
- `scholarchain.blocking/`:
  - `BLOCKS`, `SINGLETON_BLOCK`, `CANDIDATE_DRAFTS`, `EXACT_ID_PAIR_SKIPPED`, `REPEATED_MEMBER`;
  - `OVERSIZE_BLOCK`, `OVERSIZE_BLOCK_MEMBERS`, `OVERSIZE_BLOCK_PROVENANCE_CAPPED`;
  - `COAUTHOR_CONTEXT_CAPPED`, `R.MISSING_KEY`, `W.MISSING_KEY`, `INPUT_RECORDS`;
  - stats `largestBlock` and `largestExpandedBlock` with their witness keys, and the `oversize-blocks` rows.
- `scholarchain.candidates/`: `RESEARCHER.MATCH_CANDIDATES`, `WORK.MATCH_CANDIDATES`, `DUPLICATE`, `CONFLICT` (must be 0).
- `scholarchain.identifiers/OVERSIZE_ID_GROUP` and stat `largestIdGroup`: the ORCID-group guard's cost grows with the square of the group size.
- ER step log: the `memory preflight er-memory-preflight-v1 ... verdict=` line and the `resources ... readMs resolveMs writeMs` line.
- ER run report: `researcher.candidates`, `unresolvedRate`, `byPathAndOutcome`, `candidatesNotEvaluatedByReason`, `clustering.maxClusterSize`, `contestedOrcidGroups`, `transitiveConflicts`.
- Go/no-go rule: project the 50K candidates from `MATCH_CANDIDATES` and put them through the preflight formula. Watch the `OVERSIZE_BLOCK_MEMBERS` share. Mentions in an oversize block get no candidate from that key, so a rising share means lost recall.

GOLD-SET METRICS (RESEARCHER, mode GOLD, 225 eligible human labels, 0 label issues, 5 AMBIGUOUS excluded; WORK NOT_EVALUATED):

Adjudicator none — identical in all three variants:

| | ACCEPTED | REJECTED | UNRESOLVED | CONFLICT |
|---|---|---|---|---|
| MATCH | 189 | 5 | 2 | 3 |
| NON_MATCH | 0 | 26 | 0 | 0 |

- Precision 1.0, recall 0.9497, F1 0.9742, unresolved rate 0.0089, conflict rate 0.0133, coverage 0.9778.
- By path:
  - DETERMINISTIC_BIBLIOGRAPHIC: n 180, P 1, R 0.9943, GOLD;
  - EXACT_ID: n 17, P 1, R 0.8235, insufficient;
  - PROBABILISTIC: n 28, P 1, R 0.25, insufficient;
  - LLM: n 0.

Adjudicator fake (a deterministic stand-in, not a model), also identical in all three variants:
- Precision 1.0, recall 0.9447, F1 0.9716, unresolved rate 0.0044, conflict rate 0.0222.

Citation ablation:
- 0 of 395 decisions changed outcome or score, and the assignments files are byte-identical.
- 48 pairs carried citation features:
  - 43 were decided by the SAME_WORK_UNIQUE_NAME rule and 2 by ORCID_EQUAL, so the score was never used;
  - 3 were scored, but their citation values were 0.
- So **the gold set has no pair where citation evidence contributes**. It cannot measure recall lost by dropping citations.

THRESHOLDS AND POLICY VERSION:
- Unchanged: er-policy-v2, accept 0.90, reject 0.15, LLM band 0.35–0.85 (er-local.yaml). No new policy version proposed.
- Justification:
  - The citation terms only add to the score: researcher at most +1.6 logit (`linked` 0.6 + Jaccard 1.0), work at most +1.5. They apply only across different works.
  - An absent feature contributes exactly what a zero does. So without citations every pair scores as if it had no citation neighbours: never higher, so no new ACCEPTs. Calibration is unchanged for every pair without citation evidence, which is every scored gold pair.
  - The only effect is a possible recall loss for pairs whose acceptance depended on up to 1.6 logit of citation lift.

HUMAN LABELS NEEDED:
- The 5 AMBIGUOUS items from Phase 05 still await the architect: cand-0d874862, cand-3d4e6ec5, cand-42d2e367, cand-9fb2ef3e, cand-dff0e016.
- To measure citation influence (only if OpenCitations is ever ingested again), the gold set would need cross-work pairs with real citation links. It has none today.

ASSUMPTIONS:
- The synthetic distributions stand in for real dblp subsets. Real records carry longer strings, so I rounded the preflight floors down. The candidate counts (78 per work in my probes) are within the 0.3–2M estimate but are not measured on real data.
- Default JVM heap is 25% of RAM (Java 17), which assumes no JAVA_TOOL_OPTIONS on EMR (UNVERIFIED).
- The working-tree Hadoop module had uncommitted hadoop-engineer changes when I made the gold export. The candidate IDs matched every label (0 NO_DECISION issues).

RISKS:
- The preflight floor is a lower bound. A run with verdict OK or LOW_HEADROOM can still run out of memory if real records are larger than the synthetic ones. Failure is then the same as before: exit status non-zero, resolve-failed.
- The ORCID-group guard is quadratic per ORCID group; a prolific researcher with more than 1000 mentions costs about 0.5M feature evaluations.
- Over-merge risk is unchanged; no decision changed. Fewer accepts without citations could unblock some links previously blocked by a transitive conflict, but those are still pairwise ACCEPTED links.
- The 50K high range is not feasible on m5.xlarge without a bigger node or a streaming resolver.
- The disk and timeout limits above.

MANUAL ACTION REQUIRED:
- **infra-engineer:**
  - pass `-Xmx` to ResolveCli in infra/emr/steps/scholarchain-stage.sh. I suggest a Terraform variable, for example `er_jvm_max_heap`, with about 10g for 10K on m5.xlarge;
  - raise `emr_stage_timeout_minutes` and possibly `emr_ebs_size_gb` for 50K;
  - consider a larger primary instance type for 50K;
  - optionally surface the stderr preflight line in the stage record. A refusal already appears as exit 2, resolve-failed, with the excerpt.
- **Orchestrator:** a two-pass streaming resolver for the 50K high range would be a separate ER work order.
- **Human:** expensive-scale approval for any of the above.
- Nothing was committed. Scratch outputs are under /tmp/claude-1000/-home-daniel-Projects-ScholarChain/c1d5cfaa-d0e5-409e-bece-e85df202a846/scratchpad/ (p-1k.json, p-3k-sparse.json, er-*-*.eval.json, check2.log). The pre-restart scratch, including the HEAD copy and the HEAD probe outputs, was wiped. The HEAD numbers above are as observed before the restart.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: gold-set evaluation and match-policy review
