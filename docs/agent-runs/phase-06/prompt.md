# Phase 06 work order

Owning agent: `spark-engineer` (`modules/spark/**`, sbt project `sparkAnalytics`). Gate agents: `code-reviewer`, and the human architect. Source: the course specification, "Phase 6: build the temporal coauthorship graph and run Spark analytics".

```text
Use the spark-engineer agent to implement the ScholarChain Spark collaboration-analysis pipeline.

Required jobs:

1. Canonical researcher and authorship builder
- Read accepted researcher and work entity links plus Hadoop author-paper outputs.
- Construct canonical Researcher, Work, AUTHORED, Topic, Institution, and Venue tables.
- Preserve unresolved author mentions without forcing a merge.
- Validate that every canonical authorship edge points to existing nodes.

1. Temporal weighted coauthorship graph builder
- Map Hadoop pair candidates onto canonical researcher IDs.
- Drop self-pairs created by identity resolution.
- Canonicalize pair order so each logical undirected pair has one identity.
- Aggregate duplicate pairs.
- Store jointPublicationCount, firstCollaborationYear, lastCollaborationYear, and supporting work IDs or a stable pointer to them.
- Support configurable year windows.

1. Researcher collaboration breadth and team-size statistics
For each researcher and time window compute:
- publicationCount P_r
- distinctCoauthorCount C_r
- totalCoauthorOccurrences T_r
- averageCoauthorsPerPaper A_r
- maximumCoauthorsOnOnePaper M_r
- weightedDegree W_r
- the work IDs responsible for M_r
Keep every component visible. Do not replace these measures with one opaque collaboration score.

1. Connected components
- Compute connected components of the researcher coauthorship graph.
- Store component ID and component size.
- Report the fraction of researchers in the largest component and the number of singleton researchers when applicable.

1. Researcher connectivity and path support
- Provide a scalable method for shortest paths between selected researcher pairs.
- Materialize or cache bounded path evidence for benchmark queries.
- Where feasible, estimate component-level average path length or effective diameter using sampling or another documented scalable method.
- Never compute all-pairs shortest paths by collecting the graph on the driver.

1. Collaboration communities
- Compute a documented community method appropriate to the selected Spark stack, such as label propagation or another justified algorithm.
- Store community membership, community size, and cross-community edges.

1. Bridge analysis
- Compute at least one documented bridge measure such as exact or approximate betweenness centrality, cross-community degree, or participation coefficient.
- Record algorithm parameters and approximation strategy when exact computation is impractical.
- Report the number of distinct communities directly connected by each selected researcher when derivable.

1. K-core or equivalent dense-subgraph measure
- Compute coreness or a justified alternative that captures whether a researcher is embedded in a dense collaboration structure.
- Test against small hand-checkable graphs.

1. Temporal collaboration analysis
- Recompute selected metrics over configured time windows or yearly snapshots.
- Measure changes in distinct coauthors, team sizes, component membership, community membership, and bridge behavior.
- Do not compare windows with incompatible inclusion rules without stating the limitation.

10. Semantic-context preparation
- Produce researcher-profile summaries, community summaries, collaboration-path summaries, and selected paper or topic summaries for later embedding.
- Summaries must be generated from computed data and source records, not invented metrics.

1.  Export
- Write partitioned Parquet node, edge, metric, community, component, path-evidence, and semantic-summary tables.
- Produce load manifests for Neptune, DynamoDB, S3 Vectors, and ordinary S3.

Operational requirements:
- Explain partitioning and shuffle boundaries.
- Avoid collecting the full graph on the driver.
- Configure checkpointing where iterative algorithms require it.
- Emit counts and invariant failures.
- Make every run reproducible from a run manifest.

Run sbt check, a local or small-cluster Spark integration test, and a bounded EMR Spark run.
Report stage DAGs, partition counts, shuffle metrics, graph counts, component counts, community counts, metric distributions, path-test results, temporal windows, rejected integrity violations, and output paths.
```

Gate (from the specification):

- Spark performs real distributed transformations and graph analytics.
- No complete graph is collected to the driver.
- Distinct coauthor counts and pair weights pass small known-graph tests.
- Connected components, community assignment behavior, path queries, and k-core or equivalent tests are demonstrated on hand-checkable fixtures.
- Every bridge measure is defined and its limitations are stated.
- Time windows are explicit in outputs.
- Partition and shuffle behavior are documented.
- Code review returns APPROVE.

## Orchestrator constraints added to the work order

### Repository state at the start of the phase

- Phase 5 is ratified and committed (`f564663` human-gate, `4d04d13` gold labels). Head is `f920af1` ("Upgrade Scala to 2.13 for Spark"), a build-engineer change that moved `sparkAnalytics` to Scala 2.13 and added the `core2_13` cross-build row.
- `modules/spark/src/**` contains only `.gitkeep` placeholders: this is a from-scratch implementation.
- `modules/spark/target/**` holds stale test reports from an earlier, uncommitted and discarded attempt at this phase. That directory is generated, is not evidence, and may be cleared. No code from that attempt survives; do not treat it as a baseline, and do not leave debug or probe suites (the discarded attempt left a `debugtmp.PlanSizeProbe`) in the committed tree.

### Module, language, and dependency boundaries

- `sparkAnalytics` is Scala 2.13 (`Versions.scala213` = 2.13.17) and may depend only on `core.jvm(Versions.scala213)` (project `core2_13`). It must not depend on `hadoop`, `entityResolution`, `storage`, `rag`, or `services`. Hadoop and entity-resolution outputs are consumed only through their committed versioned data contracts on storage, never by importing a sibling module.
- The only declared Spark dependency is `org.apache.spark %% spark-sql % Versions.spark % Provided`. Adding any dependency (for example `spark-graphx`, GraphFrames, or a Parquet library) is a build change owned by build-engineer: return `STATUS: BLOCKED-ON` naming build-engineer with the exact coordinate, scope, and the reason EMR supplies or does not supply it. Prefer DataFrame/Dataset and RDD implementations of components, label propagation, bounded shortest paths, k-core, and the bridge measure, which need nothing beyond `spark-sql`.
- `-Werror` is on with `-Wunused`, `-Wvalue-discard`, and `-Xsource:3`. Shared `core` sources compile under both compilers; any change to `modules/core/**` is `BLOCKED-ON domain-engineer`, and any change to a Hadoop output format is `BLOCKED-ON hadoop-engineer`.

### Contracts to build on, not reinvent

- `core` already defines the Phase 6 output records and their validators: `CoauthorEdge` (`coauthor-edge-v1`), `ResearcherMetrics` (`researcher-metrics-v1`), `GraphNode` (`graph-node-v1`), `GraphEdge` (`graph-edge-v1`), plus `Provenance`, `RunManifest`, `TimeWindow`, `IdOrdering`, and the stable-ID functions in `scholarchain.core.ids`. Use them; a missing field is a `BLOCKED-ON domain-engineer`, not a locally redefined record.
- Configuration comes from the existing `core` contracts, in particular `GraphConfig` (`graph.policyVersion`, `graph.windows`, `graph.maxRepresentativeWorkIds`, `graph.bridge`, `graph.community` as `AlgorithmConfig`). Windows, algorithm names, versions, and parameters are configuration, never hardcoded. A Spark job config file under `modules/spark/config/` is yours to write, following the pattern of `modules/hadoop/config/hadoop-local-bounded.yaml` and `modules/entity-resolution/config/er-local.yaml`.
- Inputs:
  - Hadoop: a run directory `<outputRoot>/run=<runId>/snapshot=<tag>/` containing `graph-export-manifest.json` (`graph-export-manifest-v1`: named JSONL datasets, each with path, schemaVersion, partitionKey, reducers, files) and the `part-r-NNNNN` JSON Lines files it names. Read the manifest; do not hardcode dataset paths.
  - Entity resolution: a run directory `<out>/run=<runId>/` containing `run-manifest.json`, `assignments/`, `researchers/`, `decisions/{accepted,rejected,unresolved}/`, `pair-decisions/`, and `reports/er-run-report.json`. Accepted researcher links and the canonical researchers come from there. Unresolved mentions stay unresolved: no forced merge.
- Every output record carries full provenance (source dataset and snapshot, source record identifiers, run ID, job or policy version, content hash where applicable). Records without provenance are rejected, not defaulted.

### Evidence, tests, and the cloud

- `sbt check` must stay AWS-free and offline. Spark tests run against a local `SparkSession` (`local[*]`); the forked-JVM Java 17 `--add-opens` settings are already applied to `sparkAnalytics` tests by the build.
- The known-graph fixtures required by the gate (distinct coauthor counts, pair weights, components, community behavior, bounded paths, k-core, bridge measure) are hand-checkable fixtures in `modules/spark/src/test/**` with asserted expected values. Non-null assertions do not count.
- Enforce the no-driver-collection invariant with a test, not only by inspection.
- Also run the pipeline locally end to end against real inputs produced by the upstream CLIs on the committed samples (`modules/hadoop/config/hadoop-local-bounded.yaml`, then the entity-resolution `ResolveCli` with `modules/entity-resolution/config/er-local.yaml`), so the contract reading is proven against real Hadoop and ER output rather than only against fixtures. Running another owner's CLI read-only is allowed; editing their files is not. Write run outputs outside the repository tree or to a git-ignored path.
- **The bounded EMR Spark run cannot be performed in this phase.** No ScholarChain AWS infrastructure exists yet: Terraform is Phase 12 and the deployment path is Phase 14, and agents are forbidden from console or CLI provisioning. Do not attempt a cloud run, do not create AWS resources, and do not report an EMR run as done. Instead report it under `MANUAL ACTION REQUIRED` as deferred to the cloud phases, and make the job cluster-ready: an EMR-submittable main class, configuration read from a file plus arguments, no local-only assumptions (no `local[*]` hardcoded in production code, no local filesystem assumptions in paths), and `sbt packageJobs` / `sparkAnalytics/verifyJobJar` passing so the job jar is policy-clean for EMR.
- Load manifests for Neptune, DynamoDB, S3 Vectors, and S3 are descriptive artifacts only. Write the manifests; do not write storage adapters or call any AWS SDK. Loading is Phase 7, owned by storage-engineer.
- Semantic summaries are text units produced from computed data and source records. Embedding calls, prompts, and retrieval belong to rag-engineer; do not create anything under `prompts/**`.
- Report the exact observed output of `sbt check`. Report a command as passing only when its successful output was observed in that run. Only one sbt process may run at a time: contention in earlier phases caused timeouts and OOM kills.
- Do not commit, tag, or push. The human architect commits the phase.
