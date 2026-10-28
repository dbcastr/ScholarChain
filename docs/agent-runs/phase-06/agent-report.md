# Phase 06 agent report (spark-engineer), verbatim

STATUS: COMPLETE
OWNER: spark-engineer
WORK ORDER: Phase 06 — implement the ScholarChain Spark collaboration-analysis pipeline (`docs/agent-runs/phase-06/prompt.md`): 11 jobs, operational requirements, local evidence, no cloud run.

FILES CREATED (all under my territory `modules/spark/**`; no other owner's file was touched; the two build-engineer `.gitkeep` placeholders are intact)

Configuration and test resources:
- /home/daniel/Projects/ScholarChain/modules/spark/config/spark-local-bounded.yaml
- /home/daniel/Projects/ScholarChain/modules/spark/src/test/resources/log4j2.properties

Production (26 files, `scholarchain.spark.*`, under /home/daniel/Projects/ScholarChain/modules/spark/src/main/scala/scholarchain/spark/):
- config/SparkAnalyticsConfig.scala, config/AlgorithmParams.scala
- io/PathIo.scala
- input/JsonLines.scala, input/HadoopExport.scala, input/EntityResolutionRun.scala
- graph/Integrity.scala, graph/ProvenanceContext.scala, graph/Records.scala, graph/CanonicalGraph.scala, graph/CoauthorGraph.scala, graph/WorkIdentity.scala
- algorithms/GraphIndex.scala, algorithms/Iterate.scala, algorithms/ConnectedComponents.scala, algorithms/LabelPropagation.scala, algorithms/KCore.scala, algorithms/BoundedPaths.scala, algorithms/Betweenness.scala
- analytics/Grouping.scala, analytics/Bridges.scala, analytics/Paths.scala, analytics/PathEvidence.scala, analytics/Temporal.scala
- metrics/TeamStats.scala, metrics/WindowAnalytics.scala
- semantic/Summaries.scala
- exports/Rows.scala, exports/Exporter.scala, exports/LoadManifests.scala
- report/Reports.scala, report/MetricsCollector.scala, report/RunReport.scala
- runtime/Bounded.scala
- pipeline/GraphAnalyticsPipeline.scala
- cli/GraphAnalyticsJob.scala

Tests (under .../src/test/scala/scholarchain/spark/): SparkFixture.scala, KnownGraphs.scala, fixtures/{Upstream,CollaborationFixture,TestConfig}.scala, algorithms/AlgorithmSuite.scala, graph/CoauthorGraphSuite.scala, metrics/MetricsSuite.scala, analytics/TemporalSuite.scala, config/ConfigSuite.scala, input/InputContractSuite.scala, runtime/DriverCollectionGuardSuite.scala, pipeline/PipelineSuite.scala. Total 9.4k lines main+test.

FILES MODIFIED: none outside `modules/spark/**`. No `core`, Hadoop, ER, or build file was changed; no new dependency was needed (`spark-sql % Provided` only — components, label propagation, k-core, bounded BFS, sampled Brandes and Parquet are all implemented on RDD/Dataset primitives). Generated-only: deleted stale test-report XMLs of the discarded attempt (including `debugtmp.PlanSizeProbe`) under `modules/spark/target/test-reports/`.

COMMANDS RUN (all observed in this run)
1. `sbt --client reload` (the running sbt server held the pre-upgrade build and was compiling `sparkAnalytics` as Scala 2.12; after reload it is 2.13.17 as the ledger requires).
2. `sbt --client sparkAnalytics/compile`, `.../Test/compile`, `sparkAnalytics/scalafmtAll`, `sparkAnalytics/testOnly ...` (per-suite), `sparkAnalytics/test`.
3. `sbt --client check` → exit 0.
4. `sbt --client packageJobs` → exit 0.
5. Local bounded upstream + Spark run, each as a separate `java -cp` process from exported classpaths (no sbt task contention; only one sbt process was ever running):
   - `scholarchain.hadoop.pipeline.PipelineDriver -D mapreduce.framework.name=local -D fs.defaultFS=file:/// --config modules/hadoop/config/hadoop-local-bounded.yaml --code-version f920af1343054518347802ab8515e971590d1156 --attempt 1` (env: SCHOLARCHAIN_HADOOP_INPUT_ROOT=<repo>/datasets/samples, SCHOLARCHAIN_HADOOP_OUTPUT_ROOT=<scratch>/upstream/hadoop, SCHOLARCHAIN_DBLP_DTD_DIR=<repo>/modules/hadoop/src/test/resources/scholarchain/hadoop/dtd) → exit 0, all 5 stages RAN.
   - `scholarchain.er.pipeline.ResolveCli --export <hadoop run> --config modules/entity-resolution/config/er-local.yaml --out <scratch>/upstream/er --code-version f920af13... --attempt 1 --adjudicator none --decided-at 2026-10-27T00:00:00Z` → exit 0.
   - `scholarchain.spark.cli.GraphAnalyticsJob --config modules/spark/config/spark-local-bounded.yaml --hadoop-run <hadoop run> --er-run <er run> --out <scratch>/graph-report --code-version f920af13... --attempt 1 --master local[2]` → exit 0.
   Both upstream CLIs were run read-only; nothing in their modules was edited. All run outputs are outside the repository, in the session scratchpad.

TEST RESULTS
`sbt --client check` exit 0, exact lines:
```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
[info] Passed: Total 185, Failed 0, Errors 0, Passed 185
[info] Passed: Total 185, Failed 0, Errors 0, Passed 185
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 68, Failed 0, Errors 0, Passed 68
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] elapsed time: 466 s (0:07:46.0)
```
The 68 are `sparkAnalytics` (new). Per suite (from `sparkAnalytics/test`, 99 s total): AlgorithmSuite 18, PipelineSuite 13, ConfigSuite 8, MetricsSuite 8, CoauthorGraphSuite 7, InputContractSuite 6, TemporalSuite 4, DriverCollectionGuardSuite 4.

`sbt --client packageJobs` exit 0: `verifyJobJar: OK scholarchain-sparkAnalytics-0.1.0.jar (1157 entries; Scala runtime classes=0, EMR-supplied Scala module classes=0, all scala/=0, scholarchain/shaded/scala/=0, org/apache/spark/=0, org/apache/hadoop/=0)`. The job is EMR-submittable (`--class scholarchain.spark.cli.GraphAnalyticsJob`), takes `--config/--hadoop-run/--er-run/--out/--code-version/--attempt`, sets a master only when `--master` is given (no `local[*]` in production code; `local[2]` exists only in the test fixture), and uses Hadoop `FileSystem` URIs throughout (no local-filesystem assumption).

Hand-checkable known-graph assertions (all asserted values derived on paper in `KnownGraphs.scala` / `CollaborationFixture.scala`):
- distinct coauthor counts and pair weights: fixture graph Ada-Ben=3 (W1,W2,W7), first/last year 2008/2017; Cleo-Dan=1; C_r = 2,2,3,2,3,2,2,0 and W_r = 4,4,3,2,3,2,2,0.
- duplicate pair rows aggregate (weight stays 3); self-pair after resolution → 3 PAIR_SELF_AFTER_RESOLUTION and 6 surviving edges; unresolved mention → 3 PAIR_UNRESOLVED_MENTION and 5 surviving edges; missing year and out-of-window pairs → PAIR_MISSING_YEAR / PAIR_OUTSIDE_WINDOWS; 17 window edges (8+1+8) and 20 supporting rows.
- components: two disjoint triangles → 2 × size 3; fixture → sizes {7,1}, largest fraction 7/8, 1 singleton.
- communities: disjoint triangles → exactly 2; two triangles joined by one edge → exactly 2 (and the same under both tie-break rules); a single edge oscillates → `converged=false` under both rules (documented limitation); determinism asserted by repeated runs.
- k-core: K4 → 3 everywhere; path → 1; triangle+pendant → 2,2,2,1; fixture → 2 for a..g, 0 for the isolated researcher; plus unit tests of the h-index helper.
- bounded paths: distances from `a` = b1,c1,d2,e3,f4,g4, h unreachable; reconstructed path a→g = `a,c,d,e,g` (4 hops); with depth 2 only {a,b,c,d} reached, `truncated=true`, and no path is fabricated.
- distance estimate: path of four → 3 reached pairs, mean 2.0, 0.9-effective diameter 3.
- bridge measures: sampled Brandes with every source is exact (path-of-four b=c=2, a=d=0; star centre 3, leaves 0; clique all 0); cross-community degree on bridged triangles → a3 and b1 each touch 1 other community with 1 crossing edge, everyone else 0, 1 community pair, internal 3 / cross 1 per community.
- P_r, C_r, T_r, A_r, M_r, W_r and the works behind M_r are each asserted separately (including Dan's two works tying the maximum, and the isolated researcher's zeros with the work still listed).
- temporal: disjoint equal-length windows `comparable=true` with exact deltas; overlapping or unequal-length windows `comparable=false` with the reason text; a one-sided researcher is reported, not dropped.

No-driver-collection invariant enforced by test, not inspection (DriverCollectionGuardSuite):
- static scan of all 36 production sources rejects `.collect(`, `.collectAsList/AsMap/Async`, `.toLocalIterator`, `.takeOrdered(`, `.takeSample(`, `.countByKey/Value(`, `.first()`, and `rdd/dataset/...take(` outside `runtime/Bounded.scala`;
- `Bounded.take`/`topK` fetch `cap + 1` and throw `DriverBoundExceeded` above the bound (asserted), record what they moved, and `Bounded.count` moves a scalar only;
- after the full pipeline run PipelineSuite asserts `maxSingleMaterialization <= sparkAnalytics.maxDriverRows` and `rowsAtDriver < exported rows`.

VALIDATION RESULTS
- Contract reading proven against real upstream output, not only fixtures: Hadoop run `run-204d4970c660a8030aee8c3eb5399132a4b5d2a054bc5ee75eb31433d8cfcaab` (graph-export-manifest-v1, 5 stages, 42 works / 85 mentions / 202 pair candidates), ER run `run-16362e3fc09b4bd43812f75b9bbfe6cee2c7ee713d3dbf73e182605eb8a308e2` (42 researchers, 85 accepted assignments, policy er-policy-v2), Spark run `run-f64d85aee3c84bdcd558a05037abf1f4c913fb61d1e8f56d3df699b309943e42`.
- Run-ID determinism: three independent executions of the Spark job on the same inputs produced the identical run ID and run directory (no wall-clock input); `run-manifest.json` re-hashes to the same ID inside the test too.
- An ER run not derived from the given Hadoop run is refused (asserted), as are an unsupported export-manifest version, a missing dataset, a wrong dataset schema version, a run-manifest/export-manifest run-ID mismatch, and an ER run without `assignments/`.
- Records that fail their core contract are counted and written (asserted: `MALFORMED_ID`, `MALFORMED_JSON` reject rows with dataset, file and content hash, never defaulted).

GRAPH COUNTS AND INVARIANTS (local bounded run on the committed samples)
Exported rows (exact counts from the run report; 1615 rows total):
graph-nodes 206 (partition `nodeType`), graph-edges 373 (`edgeType`), coauthor-edges 175, supporting-work-ids 183, researcher-metrics 80, components 35, communities 40, community-edges 5, bridges 160, path-evidence 48, distance-estimates 10, temporal-changes 80, semantic-summaries 220 (`documentType`), work-identity-links 0, integrity-violations 0, input-rejects 0.
Counters: resolvedMentionToResearcherLinks 85, unresolvedAuthorMentions 0, acceptedWorkEntityLinks 0, worksInWorkLinkGroups 0.
Per window (researchers / coauthor edges / publications; components count, largest, fraction, singletons; communities count, largest, cross-community edges; max coreness):
- 1936-2026: 41 / 88 / 23; 18, 14, 0.3415, 12; 21, 14, 3; 11
- 2003-2014: 25 / 18 / 16; 16, 5, 0.20, 12; 18, 5, 2; 4
- 2015-2026: 14 / 69 / 5; 1, 14, 1.00, 0; 1, 14, 0; 11
Convergence (algorithm, rounds, converged, vertices still changing): components 3/2/3 all converged; k-core 2/1/2 converged; sampled Brandes 3/2/3 rounds untruncated; label propagation 10 rounds not converged with 6 and 4 vertices still changing in windows 1936-2026 and 2003-2014 (isolated coauthor pairs swap labels forever — the documented oscillation, now quantified in the report), converged in 3 rounds for 2015-2026.
Invariants holding in the run and asserted in tests: every coauthor pair undirected and canonical (`researcherA < researcherB`), self-pairs dropped, duplicates aggregated, exact joint publication counts; every exported edge endpoint exists as an exported node (left-anti join asserted = 0); every metric/edge/community/bridge/path/summary row carries metric or policy version, run ID, window and provenance (`runId`, `producerVersion`, non-empty `sources` and `sourceRecordIds` asserted); window columns present on every windowed dataset and equal to the configured windows; no all-pairs shortest paths anywhere.
Metric distributions, window 1936-2026 (count, min, max, mean, power-of-two buckets):
- publicationCount 41, 1, 3, 1.146, [1:37, 2-3:4]
- distinctCoauthorCount 41, 0, 13, 4.293, [0:12, 1:6, 2-3:6, 4-7:5, 8-15:12]
- totalCoauthorOccurrences 41, 0, 14, 4.488
- averageCoauthorsPerPaper 41, 0, 11, 3.715
- maximumCoauthorsOnOnePaper 41, 0, 11, 4.244
- weightedDegree 41, 0, 14, 4.488
- coreness 41, 0, 11, 4.244
- componentSize 41, 1, 14, 6.366
- jointPublicationCount (edges) 88, 1, 3, 1.045
Path-test results (benchmark pairs = all pairs of the 8 highest weighted-degree researchers, bounded to 16): 1936-2026 16 queries, 16 FOUND, 0 beyond depth, 0 different component, mean 1 hop; 2003-2014 16 queries, 3 FOUND, 13 DIFFERENT_COMPONENT; 2015-2026 16 queries, 16 FOUND. Distance estimates produced for 5, 4 and 1 components. On these samples the top-degree researchers are all coauthors of one 12-author synthetic paper, so the materialized paths are 1 hop; the multi-hop and depth-bound behaviour is covered by the known-graph tests.
Rejected / excluded records: 0 in this run (no dangling endpoint, no team-size mismatch, no year disagreement, no unresolved pair, no input reject). Every violation path is exercised in tests instead: DANGLING_EDGE_ENDPOINT (unknown topic), PAIR_UNRESOLVED_MENTION, PAIR_SELF_AFTER_RESOLUTION, PAIR_MISSING_YEAR, PAIR_OUTSIDE_WINDOWS, WORK_LINK_UNKNOWN_WORK, RECORD_CONTRACT_VIOLATION, OUTPUT_CONTRACT_VIOLATION, plus TEAM_SIZE_MISMATCH / WORK_YEAR_DISAGREEMENT / WORK_MISSING_YEAR / EDGE_WITHOUT_PUBLICATION / PATH_BEYOND_DEPTH_BOUND code paths.

STAGE DAG, PARTITIONING AND SHUFFLE BOUNDARIES
DAG (also in the `GraphAnalyticsPipeline` Scaladoc): Hadoop export + ER run → [1 canonical graph] → resolution → [2 temporal coauthor graph] → per window [3 team statistics, 4 components, 6 communities, 8 k-core, 7 bridges, 5 bounded paths + distance estimate] → [9 temporal comparison] and [10 semantic summaries] → [11 partitioned Parquet export + load manifests + run report]. `WorkIdentity` runs beside job 1 on the accepted work links.
Explanation, as written into `reports/spark-run-report.json`: every ETL stage is keyed by a stable identifier (mention, work, researcher, canonical pair) under one `HashPartitioner`, so partition assignment is a hash of an ID and is identical across runs; the researcher graph is indexed once per window to dense `Long` vertex IDs by `zipWithIndex` over the sorted vertices (independent of partition count, so label-propagation and min-label components do not depend on partitioning), and the adjacency list is partitioned by that index and cached, so the per-iteration join of vertex state against adjacency is co-partitioned and only the message aggregation shuffles — one shuffle per iteration for components, label propagation (two for the `current-then-smallest-label` rule) and k-core, one shuffle per hop for the bounded BFS from a bounded source set; iterative state is persisted and checkpointed every `checkpointInterval` iterations into `<run>/_checkpoints` (local checkpoint fallback when no directory is set), which truncates the loop lineage; the export repartitions each dataset to `outputPartitions` files per partition directory, the only shuffle of job 11.
Observed Spark metrics of the local run (from the SparkListener in the report): 447 jobs, 975 stages, 8902 tasks, shuffle write 3,749,601 B / 31,147 records, shuffle read 4,392,211 B / 33,609 records, output 1,012,444 B / 1,615 records, executor run time 23.1 s; RDD partition counts per window: adjacency 8, coauthor edges 8, metrics 8, components 8, communities 8 (graphPartitions=8), Parquet 2 files per partition directory. The report also lists the 25 heaviest stages with their task and shuffle counts.
Driver materialization of the run: 56 bounded actions, 321 rows total, largest single materialization 32 rows against a configured bound of 2000.

BRIDGE AND DISTANCE MEASURES, WITH STATED LIMITATIONS (both written into every bridge/distance row and into the run report)
- `cross-community-degree` (`bridge-cross-community-degree-v1`, exact, selected in the committed config): distinct other communities a researcher touches, plus their crossing edge count. Limitations: one-hop measure, so a broker on shortest paths inside a dense community scores 0; inherits every limitation of the community assignment (label propagation optimizes no global objective and is bounded by its iteration limit); unweighted.
- `approximate-betweenness` (`sampled-brandes-v1`, always computed as the second measure): sampled-source, depth-bounded Brandes; `estimate = raw * (vertices / sampledSources) / 2`, exact when all vertices are sampled and the depth bound exceeds the diameter (asserted). Limitations: undercounts brokerage between unsampled sources; truncates shortest paths longer than `maxDepth`, undercounting brokers on long chains; unweighted hop distances; comparable only across runs with the same sample size, seed, depth bound and window. Parameters recorded per row (sampledSources 32, maxDepth 6, seed 20261027).
- Number of distinct communities directly connected per researcher is the `distinctCommunitiesConnected` column.
- Bounded shortest paths: `BEYOND_DEPTH_BOUND` is a bound of the run, never a connectivity claim; connectivity comes from the exact component table.
- Sampled distance estimate: mean distance and the 0.9-effective diameter are computed over distances from a seeded root sample truncated at the depth bound, so both are lower bounds; only components with at least two researchers, and only the `maxComponents` largest, are estimated.
- Community method: label propagation, deterministic tie-break, bounded rounds, round count and convergence flag (plus vertices still changing) on every community row; explicitly not a modularity optimum.
- Temporal comparisons carry `windowsOverlap`, `windowLengthsEqual`, `comparable` and an `inclusionNote`; with the committed windows only 2003-2014 → 2015-2026 is comparable.

OUTPUT PATHS AND RUN MANIFEST
- Config: /home/daniel/Projects/ScholarChain/modules/spark/config/spark-local-bounded.yaml (windows 1936-2026, 2003-2014, 2015-2026; graph policy `coauthor-graph-v1`; metric `graph-metrics-v1`; summary `graph-summary-v1`; no `${SCHOLARCHAIN_...}` placeholder because the three directories are job arguments).
- Local run directory (outside the repository): /tmp/claude-1000/-home-daniel-Projects-ScholarChain/ef489d9b-0cca-490b-ac82-dd906b589df9/scratchpad/graph-report/run=run-f64d85aee3c84bdcd558a05037abf1f4c913fb61d1e8f56d3df699b309943e42
  containing `run-manifest.json` (core `run-manifest-v1`, codeVersion f920af13…, configHash sha256:8838f0a4…, inputRunIds = the Hadoop and ER runs, 19 algorithm/policy parameters), `graph-analytics-manifest.json` (`graph-analytics-manifest-v1`: every dataset with path, format, schema version, partition columns, record count and its Spark schema so an empty dataset stays readable), `reports/spark-run-report.json` (`spark-run-report-v1`), `load-manifests/{neptune,dynamodb,s3-vectors,s3}.json` (`graph-load-manifest-v1`, descriptive only — no adapter, no AWS SDK call), the 16 Parquet datasets listed above, and `_checkpoints/`.
- Upstream evidence: .../scratchpad/upstream/hadoop/run=run-204d4970…/snapshot=crossref-2026-10-21_dblp-2026-10-03_openalex-2026-10-14_opencitations-2026-09-08_orcid-2025-10-20 and .../scratchpad/upstream/er/run=run-16362e3f…; logs .../scratchpad/spark-report.log and .../scratchpad/check-final2.log.

ASSUMPTIONS
1. Counting rules (documented in code and summaries): a team is the set of resolved researchers on a work, so an unresolved mention contributes to no team size; T_r counts other distinct researchers per work summed over works; M_r is the per-work maximum of that value and `maximumTeamWorkIds` holds every work reaching it, bounded by `graph.maxRepresentativeWorkIds`.
2. A mention is resolved only by an ACCEPTED assignment naming an existing canonical researcher; every other mention stays an AuthorMention node with its reason, keeps its own AUTHORED edge, and its pairs are excluded with a written reason. All mentions (resolved or not) keep a node so RESOLVES_TO identity evidence exists.
3. Metric rows exist for researchers with at least one publication in the window; a researcher with edges but no publication is an `EDGE_WITHOUT_PUBLICATION` violation rather than a zero row (the core validator forbids that shape).
4. When source records disagree on a work's year, the smallest year is used and `WORK_YEAR_DISAGREEMENT` is written. Work consolidation prefers the source order frozen in `ResearcherId.AnchorSourcePriority`, ties broken by smallest source record ID.
5. Component and community IDs are `component:<smallest researcher ID>` / `community:<smallest researcher ID>` so no run-local vertex index leaks into an output ID.
6. Accepted WORK entity links are read and published as `work-identity-links` (grouped to a canonical work ID) but deliberately not applied as a merge: merging duplicate work IDs changes publication counts and needs an approved merge policy plus gold-set evidence from entity-resolution-engineer.
7. Provenance policy `sources` = the upstream Hadoop run's dataset snapshots (run-level, because a per-record union would be unbounded); `sourceRecordIds` = the bounded canonical set of immediate upstream IDs.
8. Algorithm names accept both the hyphenated and the camel-case spellings used in `modules/core/src/test/resources/.../scholarchain-config-v1.example.yaml`, mapped to canonical names.

RISKS
1. Label propagation does not converge inside 10 rounds on two of the three windows of the sample; the cause is isolated coauthor pairs that swap labels forever. It is reported (round count, converged flag, vertices still changing) and the memberships of the rest of the graph are stable, but community counts on such windows should not be read as a modularity result. A modularity-optimizing method (Louvain/Leiden) would need a new dependency and is a build change.
2. The `current-then-smallest-label` tie-break is implemented and tested but not selected: on the committed samples it changed neither membership nor round count while costing one extra shuffle per round. Revisit with a cost estimate before a full-snapshot EMR run.
3. 975 stages / 8902 tasks for a 41-researcher graph: fixed overhead of 3 windows × iterative algorithms × 8 partitions. For EMR, `graphPartitions`, the window list and `distanceEstimate`/`bridge` sample sizes are the knobs; they need human approval with a cost estimate.
4. Benchmark path pairs are the highest weighted-degree researchers, which on these samples are mutually adjacent (all 1 hop). The depth-bound and multi-hop behaviour is covered only by the known-graph tests until a larger snapshot is run.
5. `_checkpoints/` lives inside the run directory and is not deleted at the end of a run; on a cluster it should be cleaned with the run or pointed at scratch storage.
6. `modules/spark/target/scala-2.12/` still holds artifacts from the discarded attempt and from this session's first (pre-reload) compile. It is generated, git-ignored, and cleared by `sbt clean`.
7. Spark tests add ~90 s to `sbt check` (now 466 s). They share one local session; a future suite that stops the session would break the others.

MANUAL ACTION REQUIRED
- The bounded EMR Spark run is DEFERRED and was not performed: no ScholarChain AWS infrastructure exists (Terraform is Phase 12, deployment Phase 14) and agents never provision. No AWS call, no cloud resource, no console action was made in this phase. The job is cluster-ready: `spark-submit --class scholarchain.spark.cli.GraphAnalyticsJob modules/spark/target/scala-2.13/scholarchain-sparkAnalytics-0.1.0.jar --config <s3 or local config> --hadoop-run <uri> --er-run <uri> --out <uri> --code-version <sha> --attempt <n>` with no `--master` on EMR; `sparkAnalytics/verifyJobJar` passes and the jar carries no Spark, Hadoop or Scala runtime class. When Phase 12/14 exist, the human architect approves account, Region and cost, infra-engineer provides the cluster and script, and deploy-engineer executes.
- Human gate items for this phase: ratification of the new config values (windows, partition counts, sample sizes, depth bounds) before they are used for reported results, and a decision on whether work-link merging should be applied in a later phase.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none. No `core` field was missing (CoauthorEdge, ResearcherMetrics, GraphNode, GraphEdge, Provenance, RunManifest, TimeWindow, IdOrdering, `scholarchain.core.ids.*`, GraphConfig covered every output), no Hadoop or ER format change was needed, and no new dependency was required.

NEXT GATE: Spark tests, sample run, output invariants, code review (code-reviewer reads `modules/spark/**` plus `reports/spark-run-report.json` from the local run directory above), then human ratification.
