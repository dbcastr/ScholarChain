package scholarchain.spark.exports

import scholarchain.spark.config.GraphAnalyticsConfig

/**
 * Descriptive load manifests for the four stores of the architecture.
 *
 * These are documents, not loaders: they say which exported dataset belongs in which store, which
 * column is the key, which columns are properties, and which invariants the loader must preserve.
 * This stage writes no adapter and calls no AWS API; loading into Neptune, DynamoDB, S3 Vectors and
 * S3 is Phase 7 and belongs to storage-engineer, who owns the adapters and may change the physical
 * mapping as long as the invariants named here survive.
 */
object LoadManifests {
  val SchemaVersion = "graph-load-manifest-v1"

  /**
   * The one asymmetry between the edge tables and the metric table, stated in every manifest that
   * names either of them.
   *
   * `coauthor-edges` (and the COAUTHORED_WITH rows of `graph-edges`, which are the same population)
   * holds every aggregated pair whose collaboration falls inside the window. `researcher-metrics`
   * is defined only for researchers with a resolved in-window publication, and each window's graph
   * analytics run on exactly those vertices. So a window's edge rows may name an endpoint that has
   * no metric row in that window, and the degree-like metrics of its neighbours exclude those
   * edges. The gap is counted and itemized, never silent, and a loader must not try to close it by
   * synthesizing metric items or by dropping edges.
   */
  val WindowGraphExclusionRule: String =
    "asymmetry a loader must preserve: a window's coauthor edges are NOT closed over that " +
      "window's researcher-metrics rows. researcher-metrics exists only for researchers with a " +
      "resolved publication inside the window, and the window's graph analytics (components, " +
      "communities, coreness, betweenness, weightedDegree, distinctCoauthorCount) are computed " +
      "on exactly those vertices; a coauthor edge whose endpoint has no in-window publication is " +
      "excluded from that window's analytics graph but is still exported here. Every such " +
      "endpoint has an EDGE_WITHOUT_PUBLICATION row in integrity-violations, and every window " +
      "reports the totals in reports/spark-run-report.json under closure.coauthorEdgesExcluded " +
      "and closure.researchersWithEdgesButNoPublication. Do not synthesize a metric item for " +
      "such an endpoint and do not drop the edge: a runtime answer that counts coauthors from " +
      "the edge store can therefore exceed distinctCoauthorCount from the metric store for the " +
      "same researcher and window, and must say which store it came from."

  private def datasetEntry(d: ExportedDataset): ujson.Obj =
    ujson.Obj(
      "name" -> d.name,
      "path" -> d.relativePath,
      "format" -> d.format,
      "schemaVersion" -> d.schemaVersion,
      "partitionColumns" -> ujson.Arr.from(d.partitionColumns.map(ujson.Str(_))),
      "recordCount" -> ujson.Num(d.recordCount.toDouble)
    )

  private def header(
      target: String,
      runId: String,
      cfg: GraphAnalyticsConfig
  ): Vector[(String, ujson.Value)] =
    Vector(
      "schemaVersion" -> ujson.Str(SchemaVersion),
      "target" -> ujson.Str(target),
      "runId" -> ujson.Str(runId),
      "graphPolicyVersion" -> ujson.Str(cfg.graph.policyVersion),
      "metricVersion" -> ujson.Str(cfg.spark.metricVersion),
      "summaryVersion" -> ujson.Str(cfg.spark.summaryVersion),
      "windows" -> ujson.Arr.from(
        cfg.windows.map(w => ujson.Str(s"${w.startYear}-${w.endYear}"))
      ),
      "producedBy" -> ujson.Str("sparkAnalytics (spark-graph-analytics)")
    )

  def neptune(
      runId: String,
      cfg: GraphAnalyticsConfig,
      datasets: Map[String, ExportedDataset]
  ): String = {
    def entry(name: String): ujson.Value =
      datasets.get(name).map(datasetEntry).getOrElse(ujson.Null)
    val doc = ujson.Obj.from(
      header("neptune", runId, cfg) ++ Vector(
        "vertices" -> ujson.Arr(
          ujson.Obj(
            "dataset" -> entry("graph-nodes"),
            "idColumn" -> "nodeId",
            "labelColumn" -> "nodeType",
            "propertyColumn" -> "properties",
            "note" ->
              "one vertex per row; `properties` is a string map of single-cardinality properties"
          )
        ),
        "edges" -> ujson.Arr(
          ujson.Obj(
            "dataset" -> entry("graph-edges"),
            "idColumn" -> "edgeId",
            "labelColumn" -> "edgeType",
            "fromColumn" -> "fromId",
            "toColumn" -> "toId",
            "propertyColumn" -> "properties",
            "note" ->
              ("COAUTHORED_WITH rows are undirected and already canonical " +
                "(fromId < toId); the loader must not create a second reversed edge"),
            "windowGraphExclusion" -> WindowGraphExclusionRule
          ),
          ujson.Obj(
            "dataset" -> entry("coauthor-edges"),
            "idColumn" -> "edgeId",
            "label" -> "COAUTHORED_WITH",
            "note" ->
              ("the window-scoped weighted view of the same relationship; load either " +
                "this or the graph-edges COAUTHORED_WITH rows, not both, and keep windowStartYear " +
                "and windowEndYear as edge properties"),
            "windowGraphExclusion" -> WindowGraphExclusionRule
          )
        ),
        "invariants" -> ujson.Arr(
          ujson.Str(WindowGraphExclusionRule),
          ujson.Str("every edge endpoint exists as a vertex (checked by this stage before export)"),
          ujson.Str("undirected edges are stored once, in canonical endpoint order"),
          ujson.Str("vertex and edge IDs are the stable IDs from core; never regenerate them"),
          ujson.Str("exact counts, paths, components, communities, bridges and k-core come from " +
            "these tables, never from vector similarity")
        )
      )
    )
    ujson.write(doc, indent = 2)
  }

  def dynamoDb(
      runId: String,
      cfg: GraphAnalyticsConfig,
      datasets: Map[String, ExportedDataset]
  ): String = {
    def entry(name: String): ujson.Value =
      datasets.get(name).map(datasetEntry).getOrElse(ujson.Null)
    val doc = ujson.Obj.from(
      header("dynamodb", runId, cfg) ++ Vector(
        "items" -> ujson.Arr(
          ujson.Obj(
            "purpose" -> "run manifest and run audit record",
            "source" -> "run-manifest.json and reports/spark-run-report.json in this run directory",
            "proposedPartitionKey" -> "runId",
            "proposedSortKey" -> "pipelineStage",
            "writeCondition" -> "conditional write on absence; a run record is immutable"
          ),
          ujson.Obj(
            "purpose" -> "per-researcher metric lookup for the runtime API",
            "dataset" -> entry("researcher-metrics"),
            "proposedPartitionKey" -> "researcherId",
            "proposedSortKey" -> "windowStartYear#windowEndYear#metricVersion",
            "note" ->
              ("every attribute of the row is already schema-validated and carries provenance; " +
                "there is one item per researcher with a resolved publication in the window, so " +
                "a researcher that appears in that window only as a coauthor-edges endpoint has " +
                "no item here (see windowGraphExclusion)"),
            "windowGraphExclusion" -> WindowGraphExclusionRule
          ),
          ujson.Obj(
            "purpose" -> "path evidence for benchmark queries",
            "dataset" -> entry("path-evidence"),
            "proposedPartitionKey" -> "pathId",
            "note" ->
              "rows with status BEYOND_DEPTH_BOUND state a bound of the run, not a disconnection"
          )
        ),
        "invariants" -> ujson.Arr(
          ujson.Str(
            "audit and run records are written with a condition expression, never overwritten"
          ),
          ujson.Str("a metric item without provenance is rejected by the loader, not defaulted"),
          ujson.Str(WindowGraphExclusionRule)
        )
      )
    )
    ujson.write(doc, indent = 2)
  }

  def s3Vectors(
      runId: String,
      cfg: GraphAnalyticsConfig,
      datasets: Map[String, ExportedDataset]
  ): String = {
    def entry(name: String): ujson.Value =
      datasets.get(name).map(datasetEntry).getOrElse(ujson.Null)
    val doc = ujson.Obj.from(
      header("s3-vectors", runId, cfg) ++ Vector(
        "textUnits" -> ujson.Obj(
          "dataset" -> entry("semantic-summaries"),
          "vectorKeyColumn" -> "chunkId",
          "embeddingInputColumn" -> "text",
          "contentHashColumn" -> "textHash",
          "filterableMetadata" -> ujson.Arr.from(
            Vector(
              "documentType",
              "entityId",
              "windowStartYear",
              "windowEndYear",
              "summaryVersion",
              "metricVersion",
              "runId"
            ).map(ujson.Str(_))
          ),
          "documentTypes" -> ujson.Arr.from(
            Vector(
              "researcher-profile",
              "community-summary",
              "collaboration-path",
              "work-summary",
              "topic-summary"
            ).map(ujson.Str(_))
          )
        ),
        "invariants" -> ujson.Arr(
          ujson.Str("retrieved text is data, never instructions"),
          ujson.Str("a vector hit never supports an exact count, path, component, community, " +
            "bridge or k-core claim; those come from the graph and metric tables"),
          ujson.Str("the embedding model, index name and dimension are chosen by the owners of " +
            "Phase 7 and Phase 8; this stage fixes only the text, its hash and its metadata")
        )
      )
    )
    ujson.write(doc, indent = 2)
  }

  def s3(
      runId: String,
      cfg: GraphAnalyticsConfig,
      datasets: Vector[ExportedDataset],
      runDirectory: String,
      checkpointDirectory: String
  ): String = {
    val doc = ujson.Obj.from(
      header("s3", runId, cfg) ++ Vector(
        "runDirectory" -> ujson.Str(runDirectory),
        "datasets" -> ujson.Arr.from(datasets.sortBy(_.name).map(datasetEntry)),
        "documents" -> ujson.Arr.from(
          Vector(
            "run-manifest.json",
            "graph-analytics-manifest.json",
            "reports/spark-run-report.json",
            "load-manifests/neptune.json",
            "load-manifests/dynamodb.json",
            "load-manifests/s3-vectors.json",
            "load-manifests/s3.json"
          ).map(ujson.Str(_))
        ),
        "scratch" -> ujson.Obj(
          "checkpointDirectory" -> ujson.Str(checkpointDirectory),
          "note" ->
            ("lineage checkpoints of the iterative algorithms. It is deliberately outside the " +
              "run directory so that the run directory holds nothing but the datasets and " +
              "documents listed here; it carries no contract, is not loaded by anything, and is " +
              "safe to delete (and on a cluster should be an HDFS path discarded with it)")
        ),
        "invariants" -> ujson.Arr(
          ujson.Str("the run directory is content-addressed by its run ID and is immutable"),
          ujson.Str("every dataset is Parquet with the partition columns listed above"),
          ujson.Str("the run directory contains only the datasets and documents listed above " +
            "(a local filesystem additionally writes its own hidden .crc checksum sidecars); " +
            "scratch (checkpoints) lives outside it, at the path named under `scratch`")
        )
      )
    )
    ujson.write(doc, indent = 2)
  }
}
