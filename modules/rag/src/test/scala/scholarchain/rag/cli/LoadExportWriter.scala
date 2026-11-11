package scholarchain.rag.cli

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPOutputStream

import scholarchain.core.ids.{ContentHash, Hashing}
import scholarchain.core.json.CoreJson
import scholarchain.core.model.Provenance
import scholarchain.rag.render.GraphRecords
import scholarchain.storage.rows.{MetricsRow, SemanticSummary, SparkLoadExport}
import scholarchain.storage.s3.{InMemoryObjectStore, S3Location}

/**
 * Writes graph records as a Spark run directory in spark-engineer's `graph-load-export-v1` layout,
 * without Spark: `load-exports/<dataset>/part-00000.jsonl.gz` (gzip JSON Lines in the row shapes
 * storage's `SparkExportRows` decodes), `load-exports/_manifest.json` (per-file sha256, bytes and
 * record count) and the `graph-analytics-manifest.json` anchor holding the manifest's hash. Files
 * are stored as foreign objects (no `sc-*` metadata), exactly as Spark leaves them in S3.
 *
 * `edit(dataset, row)` may change or drop rows before encoding (tests of refused input).
 */
object LoadExportWriter {

  def provRow(p: Provenance): ujson.Obj =
    ujson.Obj(
      "sources" -> ujson.Arr.from(p.sources.map(s => ujson.Str(Provenance.sourceKey(s)))),
      "sourceRecordIds" -> ujson.Arr.from(p.sourceRecordIds.map(ujson.Str(_))),
      "runId" -> p.runId,
      "producer" -> p.producer,
      "producerVersion" -> p.producerVersion,
      "contentHash" -> p.contentHash.map(ujson.Str(_)).getOrElse(ujson.Null)
    )

  /** A core record's JSON with every listed key present, the row provenance and `runId`. */
  private def coreRow(json: String, keys: Vector[String], p: Provenance): ujson.Obj = {
    val o = ujson.read(json).obj
    val out = ujson.Obj()
    keys.foreach(k => out.value.update(k, o.value.getOrElse(k, ujson.Null)))
    out.value.update("runId", ujson.Str(p.runId))
    out.value.update("provenance", provRow(p))
    out
  }

  private val NodeKeys = Vector("schemaVersion", "nodeId", "nodeType", "properties")
  private val EdgeKeys = Vector(
    "schemaVersion",
    "edgeId",
    "edgeType",
    "fromId",
    "toId",
    "policyVersion",
    "sourceEvidence",
    "properties"
  )
  private val CoauthorKeys = Vector(
    "schemaVersion",
    "edgeId",
    "researcherA",
    "researcherB",
    "windowStartYear",
    "windowEndYear",
    "policyVersion",
    "jointPublicationCount",
    "firstCollaborationYear",
    "lastCollaborationYear",
    "representativeWorkIds",
    "supportingWorkIdsRef"
  )
  private val MetricKeys = Vector(
    "schemaVersion",
    "researcherId",
    "windowStartYear",
    "windowEndYear",
    "metricVersion",
    "publicationCount",
    "distinctCoauthorCount",
    "totalCoauthorOccurrences",
    "averageCoauthorsPerPaper",
    "maximumCoauthorsOnOnePaper",
    "maximumTeamWorkIds",
    "weightedDegree",
    "componentId",
    "componentSize",
    "communityId",
    "bridgeMetricName",
    "bridgeScore",
    "coreness",
    "unexpandedTeamWorkCount",
    "unexpandedTeamWorkIds",
    "unexpandedCoauthorOccurrences",
    "pairExpansionLimit",
    "degreeMeasuresComplete",
    "structuralMeasuresComplete"
  )

  private def metricsRow(m: MetricsRow): ujson.Obj = {
    val o = coreRow(CoreJson.writeUnchecked(m.metrics), MetricKeys, m.metrics.provenance)
    o.value.update(
      "communitySize",
      m.communitySize.fold[ujson.Value](ujson.Null)(n => ujson.Num(n.toDouble))
    )
    o.value.update("graphPolicyVersion", ujson.Str(m.graphPolicyVersion))
    o
  }

  private def summaryRow(s: SemanticSummary): ujson.Obj =
    ujson.Obj(
      "schemaVersion" -> "semantic-summary-v1",
      "chunkId" -> s.chunkId,
      "entityId" -> s.entityId,
      "text" -> s.text,
      "textHash" -> s.textHash,
      "summaryVersion" -> s.summaryVersion,
      "metricVersion" -> s.metricVersion,
      "evidenceRefs" -> ujson.Arr.from(s.evidenceRefs.map(ujson.Str(_))),
      "windowStartYear" -> s.window.fold[ujson.Value](ujson.Null)(w => ujson.Num(w.startYear)),
      "windowEndYear" -> s.window.fold[ujson.Value](ujson.Null)(w => ujson.Num(w.endYear)),
      "runId" -> s.runId,
      "provenance" -> provRow(s.provenance),
      "documentType" -> s.documentType
    )

  /** Dataset name -> rows, in the five datasets the rag producer reads. */
  def rows(r: GraphRecords): Vector[(String, Vector[ujson.Obj])] = Vector(
    "graph-nodes" -> r.nodes.map(n => coreRow(CoreJson.writeUnchecked(n), NodeKeys, n.provenance)),
    "graph-edges" -> r.edges.map(e => coreRow(CoreJson.writeUnchecked(e), EdgeKeys, e.provenance)),
    "coauthor-edges" ->
      r.coauthorEdges.map(e => coreRow(CoreJson.writeUnchecked(e), CoauthorKeys, e.provenance)),
    "researcher-metrics" -> r.metrics.map(metricsRow),
    "semantic-summaries" -> r.pathSummaries.map(summaryRow)
  )

  private def gzip(lines: Vector[String]): Array[Byte] = {
    val bos = new ByteArrayOutputStream
    val gz = new GZIPOutputStream(bos)
    try lines.foreach(l => gz.write((l + "\n").getBytes(StandardCharsets.UTF_8)))
    finally gz.close()
    bos.toByteArray
  }

  /** Writes the run directory `dir` (a run prefix ending in `/`) for `runId`. */
  def write(
      store: InMemoryObjectStore,
      dir: S3Location,
      runId: String,
      records: GraphRecords,
      edit: (String, ujson.Obj) => Option[ujson.Obj] = (_, r) => Some(r)
  ): Unit = {
    val base = dir.key.stripSuffix("/") + "/"
    def put(rel: String, bytes: Array[Byte]): Unit =
      store.putForeignForTest(S3Location(dir.bucket, base + rel), bytes)
    val datasets = rows(records).map { case (name, rs) =>
      val lines = rs.flatMap(edit(name, _)).map(ujson.write(_))
      val files =
        if (lines.isEmpty) Vector.empty
        else {
          val path = s"load-exports/$name/part-00000.jsonl.gz"
          val bytes = gzip(lines)
          put(path, bytes)
          Vector(
            ujson.Obj(
              "path" -> path,
              "recordCount" -> lines.size,
              "bytes" -> bytes.length,
              "sha256" -> Hashing.sha256Hex(bytes)
            )
          )
        }
      name -> ujson.Obj(
        "schemaVersion" -> SparkLoadExport.DatasetSchemas(name),
        "path" -> s"load-exports/$name",
        "recordCount" -> lines.size,
        "files" -> ujson.Arr.from(files)
      )
    }
    val manifest = ujson.write(
      ujson.Obj(
        "schemaVersion" -> SparkLoadExport.SchemaVersion,
        "format" -> SparkLoadExport.Format,
        "pathsRelativeTo" -> SparkLoadExport.PathsRelativeTo,
        "runId" -> runId,
        "datasets" -> ujson.Obj.from(datasets)
      ),
      indent = 2
    ).getBytes(StandardCharsets.UTF_8)
    put(SparkLoadExport.ManifestPath, manifest)
    put(
      SparkLoadExport.AnalyticsManifestPath,
      ujson.write(
        ujson.Obj(
          "schemaVersion" -> SparkLoadExport.AnalyticsManifestSchema,
          "runId" -> runId,
          "pipelineStage" -> "spark-graph-analytics",
          "loadExport" -> ujson.Obj(
            "manifest" -> SparkLoadExport.ManifestPath,
            "schemaVersion" -> SparkLoadExport.SchemaVersion,
            "manifestSha256" -> ContentHash.ofBytes(manifest),
            "datasets" -> ujson.Arr.from(datasets.map(d => ujson.Str(d._1)))
          )
        ),
        indent = 2
      ).getBytes(StandardCharsets.UTF_8)
    )
  }
}
