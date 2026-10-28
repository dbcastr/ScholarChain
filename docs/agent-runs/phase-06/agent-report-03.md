# Phase 06 agent report 03 (spark-engineer, repair loop 02), verbatim

STATUS: COMPLETE
OWNER: spark-engineer
WORK ORDER: Phase 6 repair loop 02 — the three new minor findings introduced by repair 01 (R2 non-discriminating k-core duplicate test + false justification in the code comment; R1 third, undocumented scan blind spot for collection-held RDDs with a live instance in `Betweenness`; R3 load manifests silent about the window-graph exclusion asymmetry). All changes inside `modules/spark/**`. No commit, tag or push. No AWS call.

FILES CREATED
- /home/daniel/Projects/ScholarChain/modules/spark/src/test/scala/scholarchain/spark/exports/LoadManifestSuite.scala

FILES MODIFIED
- /home/daniel/Projects/ScholarChain/modules/spark/src/main/scala/scholarchain/spark/algorithms/KCore.scala (comment reasoning corrected; algorithm unchanged)
- /home/daniel/Projects/ScholarChain/modules/spark/src/main/scala/scholarchain/spark/algorithms/Betweenness.scala (type annotations on `levels`, `contributions`, `deeper`, `shallower`)
- /home/daniel/Projects/ScholarChain/modules/spark/src/main/scala/scholarchain/spark/exports/LoadManifests.scala (new `WindowGraphExclusionRule`, wired into both Neptune edge entries, the DynamoDB `researcher-metrics` item, and both manifests' `invariants`)
- /home/daniel/Projects/ScholarChain/modules/spark/src/test/scala/scholarchain/spark/KnownGraphs.scala (new `TriangleTail` fixture with the hand derivation)
- /home/daniel/Projects/ScholarChain/modules/spark/src/test/scala/scholarchain/spark/algorithms/AlgorithmSuite.scala (duplicate-pair k-core test now uses the discriminating fixture)
- /home/daniel/Projects/ScholarChain/modules/spark/src/test/scala/scholarchain/spark/runtime/DriverActionScan.scala (widened `distributedType`, new type-argument seeding rule, documented blind-spot list)
- /home/daniel/Projects/ScholarChain/modules/spark/src/test/scala/scholarchain/spark/runtime/DriverCollectionGuardSuite.scala (planted collection-held RDDs; new negative test for parameter-boundary bleed; legitimate driver-side `Map.take` case)
- /home/daniel/Projects/ScholarChain/modules/spark/src/test/scala/scholarchain/spark/pipeline/PipelineSuite.scala (asserts the exclusion rule is in the manifests written to disk)

COMMANDS RUN (one sbt process at a time; all through the already-running sbt server via `sbt --client`, which avoided a second 1 GB JVM)
1. `sbt --client sparkAnalytics/testOnly scholarchain.spark.algorithms.AlgorithmSuite` (three times: fix, deliberate revert, restore).
2. `sbt --client sparkAnalytics/testOnly scholarchain.spark.runtime.DriverCollectionGuardSuite` (three times: fix, deliberate revert, restore).
3. `sbt --client sparkAnalytics/testOnly scholarchain.spark.exports.LoadManifestSuite`.
4. `sbt --client check` twice — intermediate (exit 0, 393 s) and final after the last source edit (exit 0, 392 s).
5. `sbt --client packageJobs` — exit 0.
6. Local bounded end-to-end Spark run, plain `java -cp` (no sbt), against the same committed upstream samples as repair 01 (hadoop `run-da4c2d8a…`, ER `run-53a5ec0b…`), output outside the repository — exit 0.

TEST RESULTS
Final `sbt check`, exit 0, exact lines observed:
```
[info] markTestAttempt: touched /home/daniel/Projects/ScholarChain/.claude/.last-test-attempt
[info] checkBuildPolicy: OK (13 projects; module graph, Scala versions, scopes, bundled classpaths, pins, mirrors)
[info] Passed: Total 185, Failed 0, Errors 0, Passed 185
[info] Passed: Total 185, Failed 0, Errors 0, Passed 185
[info] Passed: Total 130, Failed 0, Errors 0, Passed 130
[info] Passed: Total 135, Failed 0, Errors 0, Passed 135
[info] Passed: Total 101, Failed 0, Errors 0, Passed 101
[info] Passed: Total 96, Failed 0, Errors 0, Passed 96
[info] Passed: Total 3, Failed 0, Errors 0, Passed 3
[info] markTestRun: all check steps passed; touched /home/daniel/Projects/ScholarChain/.claude/.last-test-run
[success] elapsed time: 392 s (0:06:32.0)
```
`sparkAnalytics` is the 96 (was 92): DriverCollectionGuardSuite 9 (3.8 s), AlgorithmSuite 20 (16.5 s), ConfigSuite 9, TemporalSuite 4, LoadManifestSuite 3 (new), CoauthorGraphSuite 7, InputContractSuite 6, MetricsSuite 10, PipelineSuite 18, RowContractSuite 10. 0 failed, 0 ignored.

`sbt packageJobs`, exit 0:
```
[info] verifyJobJar: OK scholarchain-hadoop-0.1.0.jar (5003 entries; Scala runtime classes=0, EMR-supplied Scala module classes=0, all scala/=0, scholarchain/shaded/scala/=3557, org/apache/spark/=0, org/apache/hadoop/=0)
[info] verifyJobJar: OK scholarchain-entityResolution-0.1.0.jar (4979 entries; ... )
[info] Built: /home/daniel/Projects/ScholarChain/modules/spark/target/scala-2.13/scholarchain-sparkAnalytics-0.1.0.jar
[info] Jar hash: 0e411db7a3cbdaacc74e74fbf647904e6b552af5
[info] verifyJobJar: OK scholarchain-sparkAnalytics-0.1.0.jar (1164 entries; Scala runtime classes=0, EMR-supplied Scala module classes=0, all scala/=0, scholarchain/shaded/scala/=0, org/apache/spark/=0, org/apache/hadoop/=0)
```

VALIDATION RESULTS

R2 — the k-core test now discriminates (revert-and-restore, both observations)
- I derived the reviewer's counterexample myself before trusting it. Fixture `TriangleTail`: triangle `c1-c2`, `c2-c3`, `c1-c3` plus `c1-v` and `v-w`. Peeling: `w` (deg 1) leaves, `v` drops to deg 1 and leaves, the triangle has min degree 2 → `c1=c2=c3=2`, `v=1`, `w=1`. With every edge doubled and duplicates counted in the histogram: round 1 `v` sees `{3→2, 1→2}` → h-index 2, `min(2,2)=2`; round 2 it sees `{2→2, 1→2}` → h-index 2 again → fixed point `v=2`, which is wrong. Deduplicated, `v` sees `{2→1, 1→1}` → h-index 1 → `v=1`.
- Observed with the current (deduplicating) code: `AlgorithmSuite finished: 0 failed, 0 ignored, 20 total`.
- Then I temporarily reverted `KCore` to the pre-repair shape (deduplicated `distinctDegree`, histogram joined straight off `graph.adjacency`) and observed the new test fail on exactly the predicted value:
```
==> X ...AlgorithmSuite.k-core h-index: a duplicated undirected pair cannot change coreness
a duplicated undirected pair must not raise any coreness; v stays 1, not 2
=> Diff (- expected, + obtained)
-  "v" -> 1,
+  "v" -> 2,
[error] Failed: Total 20, Failed 1, Errors 0, Passed 19
```
  (`coreness(simple)` still passed under the reverted code, as it must: the simple graph has no duplicates.)
- Restored from a byte-exact copy and re-ran: `0 failed, 0 ignored, 20 total`. `sha256(KCore.scala)` after restore = `9a8c578051e0d6b34c6445f968859dcf8d5b8aa24824f6dd5988312107594b78`, identical to the pre-revert copy.
- Record corrected. My repair-01 justification ("the h-index is capped by deduplicated distinct degree, so the old code could not inflate coreness") was **wrong in general**, and the code comment now says why: the cap is the previous estimate, which only *starts* at the distinct degree and does not force the fixed point down to simple-graph coreness; a vertex whose duplicated neighbours report unequal estimates can hold a value above its coreness forever. The comment also keeps the sound part of the conclusion — duplicate adjacency rows cannot reach `KCore` today, because `CoauthorGraph` aggregates by `(windowStartYear, windowEndYear, researcherA, researcherB)` and `GraphIndex.build` emits each direction of each aggregated edge once — so the change remains defence in depth and the repair-01 coreness values were not wrong. `KnownGraphs.TriangleTail` also records why `TrianglePendant`, `Path4` and `Complete4` cannot discriminate (equal-keyed histograms double `seen` for every key at once, and `min(value, seen)` stays pinned by `value`).

R1 — the collection-held blind spot is closed at the class level, and pinned
- I took the widening route because it is sound, and added one more general rule because the live instance was not even annotated (`val levels = ArrayBuffer.empty[RDD[...]]` has no `name: T`, so widening alone would not have seen it):
  1. `distributedType` now accepts a distributed type nested inside an annotated generic: the wrapper prefix is a chain of `Identifier[` / `Identifier,` tokens. It cannot cross a parameter boundary, which is what keeps it from false-positiving: in `(a: Int, rows: RDD[X])` the chain would have to consume `Int,` and then `rows`, which is followed by `:` rather than `[` or `,`.
  2. `distributedNames` additionally seeds the fixed point with every definition whose block applies `RDD[...]`/`Dataset[...]` as a type argument, so an unannotated `ArrayBuffer.empty[RDD[X]]` or `Vector.newBuilder[RDD[X]]` is a distributed name that rule 2 propagates from. `Bounded`-rooted definitions are still excluded first, so the sanctioned crossing is unaffected.
- Production instances also annotated (defence in depth, and legible to a reader): `Betweenness.levels`, `Betweenness.contributions`, and the two extractions the reviewer named, `val deeper: RDD[(Long, (Long, Long))] = levels(i)` and `val shallower: RDD[(Long, (Long, Long))] = levels(i - 1)`. With `levels` known, rule 2 now reaches `deeperKeyed`, `withDelta`, `messages`, `shallowerKeyed` and `nextDelta`, so a debug `collect()`/`take()` on the `O(sampledSources × vertices)` per-level state is an offender. `BoundedPaths.done` and the four `Vector.newBuilder[RDD[...]]` violation accumulators (`CoauthorGraph`, `CanonicalGraph`, `WindowAnalytics`, `Summaries`) are covered by rule 2b without any edit; none of them has a forbidden action today, and the production scan still reports **zero** offenders, so the widening created no false positives on the real tree.
- Planted-offender test extended with three collection-held shapes and asserted individually: an unannotated buffer built with an `RDD[...]` type argument (`builtLevels(1).take`), the element extracted from it (`oneLevel.collect`), and an annotated buffer (`annotatedLevels.head`). New negative test `an annotated collection of RDDs is a distributed name, a neighbouring parameter is not` asserts `annotatedNames` of `(limit: Int, labels: Map[String, Long], levels: ArrayBuffer[RDD[(Long, Long)]], acc: Builder[RDD[Long], Vector[RDD[Long]]], edges: RDD[(String, Long)])` is exactly `{levels, acc, edges}`. The legitimate fixture gained a driver-side `labels.take(3)` beside a distributed parameter and must still yield zero offenders.
- Discrimination demonstrated the same way: with the scan reverted to its pre-repair rules, both new checks fail —
```
(planted) a collection-held RDD must not hide oneLevel.collect ... -1 +0
==> X ...an annotated collection of RDDs is a distributed name, a neighbouring parameter is not
=> Diff (- expected, + obtained)
-  "levels",
-  "acc",
   "edges"
[error] Failed: Total 9, Failed 2, Errors 0, Passed 7
```
  Restored (`sha256(DriverActionScan.scala)` = `599a03cc7738087a457dce99c15c1e2e87a50b4fc1815ae70bad2ba7d2ac7a0f`, identical to the pre-revert copy) → `0 failed, 0 ignored, 9 total`.
- Blind-spot list now documented in the scan's scaladoc: (a) a receiver chain beginning at a lambda-bound variable; (b) a member access rooted at a value annotated with a type that holds no `RDD` member (rule 3's own escape hatch); (c) **new** a collection of RDDs that is neither annotated nor built with an `RDD[...]` type argument (e.g. `val levels = buildLevels(graph)` whose result type the call site does not restate) — annotate such a value; (d) the `strip` fragility, kept as asked: the character literal `'"'` is treated as the start of a string literal, blanking text up to the next double quote. Verified `grep -rn "'\"'" modules/spark/src/main/scala` = 0 occurrences, so the documented claim "no production source contains that literal" is true as written.

R3 — the manifests now state the exclusion rule (verbatim text as written to disk)
One shared constant `LoadManifests.WindowGraphExclusionRule` is attached as a `windowGraphExclusion` field on the Neptune `graph-edges` COAUTHORED_WITH entry, on the Neptune `coauthor-edges` entry, and on the DynamoDB `researcher-metrics` item, and as an `invariants` entry in both manifests:
```
asymmetry a loader must preserve: a window's coauthor edges are NOT closed over that window's
researcher-metrics rows. researcher-metrics exists only for researchers with a resolved publication
inside the window, and the window's graph analytics (components, communities, coreness,
betweenness, weightedDegree, distinctCoauthorCount) are computed on exactly those vertices; a
coauthor edge whose endpoint has no in-window publication is excluded from that window's analytics
graph but is still exported here. Every such endpoint has an EDGE_WITHOUT_PUBLICATION row in
integrity-violations, and every window reports the totals in reports/spark-run-report.json under
closure.coauthorEdgesExcluded and closure.researchersWithEdgesButNoPublication. Do not synthesize a
metric item for such an endpoint and do not drop the edge: a runtime answer that counts coauthors
from the edge store can therefore exceed distinctCoauthorCount from the metric store for the same
researcher and window, and must say which store it came from.
```
The DynamoDB item's own note now reads: "every attribute of the row is already schema-validated and carries provenance; there is one item per researcher with a resolved publication in the window, so a researcher that appears in that window only as a coauthor-edges endpoint has no item here (see windowGraphExclusion)". New `LoadManifestSuite` (3 tests) asserts the rule names `EDGE_WITHOUT_PUBLICATION`, `closure.coauthorEdgesExcluded`, `closure.researchersWithEdgesButNoPublication`, `integrity-violations` and `researcher-metrics`, that **both** Neptune edge entries carry it, that the DynamoDB metrics item carries it and says "no item here", and that both manifests list it as an invariant; `PipelineSuite` additionally asserts it in the `neptune.json` and `dynamodb.json` files written by a real run. All four verified by reading the files the bounded run produced.

GRAPH COUNTS AND INVARIANTS (fresh local bounded end-to-end run, after the final `sbt check`, same committed samples)
- Run ID `run-58cf7c62f7c8b140641dcb8afea494475ce69794ecc442380d18533aa1019130` — bit-identical to repair 01's run ID, so the run directory is still a content address of the run manifest with no wall-clock input, and these three fixes changed no computed value.
- Exported counts: graph-nodes 206, graph-edges 373, coauthor-edges 175, supporting-work-ids 183, researcher-metrics 80, components 35, communities 40, community-edges 5, bridges 160, path-evidence 48, distance-estimates 10, temporal-changes 80, semantic-summaries 220, work-identity-links 0, integrity-violations 1, input-rejects 0.
- Per-window closure (the counters the manifests now point at): 1936-2026 researchers 41 / edges 88 / metricsRows 41, 2003-2014 25 / 18 / 25, 2015-2026 14 / 69 / 14; all three windows `researchersWithoutMetricRow=0`, `coauthorEdgesExcluded=0`, `researchersWithEdgesButNoPublication=0` (the committed samples contain no edge-only researcher, so R3 has zero impact here and is a snapshot-scale risk; the exclusion path itself is covered by the `MetricsSuite` ghost-edge test and the `PipelineSuite` W9 fixture).
- Components/communities/coreness unchanged: 1936-2026 18 components (largest 14) / 21 communities / max coreness 11; 2003-2014 16 / 18 / 4; 2015-2026 1 / 1 / 11.
- Driver materialization: 56 bounded driver actions, 322 rows at the driver, largest single materialization 32, bound 2000. Spark totals: 467 jobs, 1012 stages, 10 453 tasks, shuffle write 4.10 MB / 32 119 records, shuffle read 4.82 MB / 35 040 records, output 1.03 MB / 1616 records. No stage collects the graph; no all-pairs shortest paths.

OUTPUT PATHS AND RUN MANIFEST
- Run directory (outside the repository): /tmp/claude-1000/-home-daniel-Projects-ScholarChain/ef489d9b-0cca-490b-ac82-dd906b589df9/scratchpad/graph-r2/run=run-58cf7c62f7c8b140641dcb8afea494475ce69794ecc442380d18533aa1019130 — with `run-manifest.json`, `graph-analytics-manifest.json`, `load-manifests/{neptune,dynamodb,s3-vectors,s3}.json`, `reports/spark-run-report.json`.
- Scratch, declared and outside the run directory: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/ef489d9b-0cca-490b-ac82-dd906b589df9/scratchpad/graph-r2/_checkpoints/run=run-58cf7c62…
- Upstream evidence reused unchanged and read-only: .../scratchpad/upstream3/hadoop/run=run-da4c2d8a…/snapshot=crossref-2026-10-21_dblp-2026-10-03_openalex-2026-10-14_opencitations-2026-09-08_orcid-2025-10-20 and .../scratchpad/upstream3/er/run=run-53a5ec0b…
- Logs: /tmp/claude-1000/-home-daniel-Projects-ScholarChain/ef489d9b-0cca-490b-ac82-dd906b589df9/scratchpad/check-final-r2.log (final `sbt check`), /tmp/claude-1000/-home-daniel-Projects-ScholarChain/ef489d9b-0cca-490b-ac82-dd906b589df9/scratchpad/check-r2.log (intermediate), /tmp/claude-1000/-home-daniel-Projects-ScholarChain/ef489d9b-0cca-490b-ac82-dd906b589df9/scratchpad/spark-r2.log (bounded run), /tmp/claude-1000/-home-daniel-Projects-ScholarChain/ef489d9b-0cca-490b-ac82-dd906b589df9/scratchpad/spark-only-r2.sh (run script).

ASSUMPTIONS
- `TriangleTail` is a test fixture, not a production contract; the production invariant remains that adjacency rows are already deduplicated upstream, and `KCore`'s dedup exists so that invariant is checked rather than assumed.
- Widening the scan makes it strictly more conservative. If a future legitimate value is flagged, the fix is to name an intermediate value or annotate it, never to narrow the regex back.
- R3 is a documentation change in a descriptive manifest; the physical mapping stays storage-engineer's to choose in Phase 7, as the manifest header already says.

RISKS
1. The scan's four blind spots are now written down in its scaladoc; none occurs in the tree today, and the dynamic `Bounded` bound check in `PipelineSuite` still covers every run. The quote-literal `strip` fragility would need a real lexer to close properly.
2. `sbt check` ran at 392 s both times with nothing competing, but this machine stays near its ceiling: before the first run `free` showed 7780 MB total with swap fully consumed (2048/2048) by pre-existing processes, and mid-run free memory dropped to 81 MB. Both runs completed cleanly with no heartbeat loss this time. I did **not** touch `Test/javaOptions`: if the real fix is a lower test heap or a non-forked test JVM, that is build-engineer's territory and would be a `BLOCKED-ON`, not something for me to work around. To avoid a second 1 GB JVM I ran everything through the sbt server the formatting hook had already started (`sbt --client`), one command at a time.
3. R3's divergence risk is unchanged in substance — at snapshot scale a window's edge set and metric set genuinely differ — it is now merely stated where Phase 7 will read it. If storage-engineer decides to materialize an "edge-only researcher" placeholder, that is a Phase 7 policy decision and needs the human architect, not a Spark change.
4. `Bounded`'s counters remain process-global (documented); two concurrent pipeline runs in one JVM would share them.

MANUAL ACTION REQUIRED
- The bounded EMR Spark run remains DEFERRED, unchanged from the original report: no ScholarChain AWS infrastructure exists (Terraform is Phase 12, deployment Phase 14) and agents never provision. The job is cluster-ready: `spark-submit --class scholarchain.spark.cli.GraphAnalyticsJob scholarchain-sparkAnalytics-0.1.0.jar --config <uri> --hadoop-run <uri> --er-run <uri> --out <uri> --code-version <sha> --attempt <n> [--checkpoint-root hdfs:///scholarchain/checkpoints]`, to be executed by deploy-engineer through an approved script.
- Nothing committed, tagged or pushed. The human architect commits the phase.

BLOCKED-ON OWNER: none
BLOCKED-ON EVIDENCE: none
NEXT GATE: Spark tests, sample run, output invariants, code review — the review gate was already met (APPROVE on round 2); these three minor items are closed with discriminating tests, so what remains is the human architect's phase ratification and commit.
