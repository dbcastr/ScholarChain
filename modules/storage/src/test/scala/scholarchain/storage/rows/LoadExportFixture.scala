package scholarchain.storage.rows

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.zip.GZIPOutputStream

import scholarchain.core.ids.{ContentHash, Hashing, IdOrdering}
import scholarchain.storage.StorageFixtures
import scholarchain.storage.s3.{InMemoryObjectStore, S3Location}

/**
 * Builds a Spark load export in exactly spark-engineer's `graph-load-export-v1` layout, without
 * Spark: `<runDir>/load-exports/<dataset>/part-NNNNN.jsonl.gz` (UTF-8 JSON Lines, gzip) plus
 * `<runDir>/load-exports/_manifest.json` with `datasets` keyed by name, paths relative to the run
 * directory, bare lowercase-hex sha256 of the compressed bytes, and per-file `recordCount` and
 * `bytes`. A record goes to part `(first 4 bytes of SHA-256(sortKey)) mod filePartitions`; empty
 * partitions write no file.
 */
object LoadExportFixture {
  import StorageFixtures.*

  /**
   * The run's `graph-analytics-manifest.json` in spark-engineer's shape (the fields storage reads):
   * schema, run ID, and the `loadExport` block whose `manifestSha256` is `sha256:<hex>` of the
   * `_manifest.json` bytes (`ContentHash.ofText` of the manifest text in Spark).
   */
  def analyticsManifest(runId: String, loadExportManifest: Array[Byte]): Array[Byte] =
    ujson.write(
      ujson.Obj(
        "schemaVersion" -> SparkLoadExport.AnalyticsManifestSchema,
        "runId" -> runId,
        "pipelineStage" -> "spark-graph-analytics",
        "loadExport" -> ujson.Obj(
          "manifest" -> SparkLoadExport.ManifestPath,
          "schemaVersion" -> SparkLoadExport.SchemaVersion,
          "manifestSha256" -> ContentHash.ofBytes(loadExportManifest),
          "datasets" -> ujson.Arr.from(SparkLoadExport.DatasetSchemas.keys.toVector.sorted.map(
            ujson.Str(_)
          ))
        )
      ),
      indent = 2
    ).getBytes(StandardCharsets.UTF_8)

  final case class Built(files: Map[String, Array[Byte]], manifest: ujson.Obj) {
    def manifestBytes: Array[Byte] =
      ujson.write(manifest, indent = 2).getBytes(StandardCharsets.UTF_8)
    def analyticsManifestBytes: Array[Byte] =
      analyticsManifest(manifest("runId").str, manifestBytes)

    /** Every file of the run directory: parts, the load-export manifest and its anchor. */
    def all: Map[String, Array[Byte]] =
      files + (SparkLoadExport.ManifestPath -> manifestBytes) +
        (SparkLoadExport.AnalyticsManifestPath -> analyticsManifestBytes)

    /**
     * Part files plus an anchor that matches `manifestBytes` (for tests that swap the manifest).
     */
    def withAnchorFor(manifest: Array[Byte]): Map[String, Array[Byte]] =
      files +
        (SparkLoadExport.AnalyticsManifestPath ->
          analyticsManifest(this.manifest("runId").str, manifest))
  }

  val metricRows: Vector[ujson.Value] = Vector(
    metricsRow(metrics(r(0), Window, 2, 1, 2.0)),
    metricsRow(metrics(r(1), Window, 3, 2, 3.0)),
    metricsRow(metrics(r(2), Window, 2, 2, 2.0)),
    metricsRow(metrics(r(3), Window, 2, 2, 2.0)),
    metricsRow(metrics(r(1), Window2, 1, 1, 1.0))
  )

  /** Dataset -> (sort-key field(s), rows) for the six exported datasets. */
  def datasets: Vector[(String, ujson.Value => String, Vector[ujson.Value])] = Vector(
    ("graph-nodes", (v: ujson.Value) => v("nodeId").str, allNodes.map(nodeRow)),
    (
      "graph-edges",
      (v: ujson.Value) => v("edgeId").str,
      Vector(authored, resolves).map(edgeRow) ++
        coauthorEdges.map(e => edgeRow(coauthorGraphEdge(e)))
    ),
    ("coauthor-edges", (v: ujson.Value) => v("edgeId").str, coauthorEdges.map(coauthorRow)),
    (
      "supporting-work-ids",
      (v: ujson.Value) => s"${v("edgeId").str}|${v("workId").str}",
      supportingRows
    ),
    (
      "researcher-metrics",
      (v: ujson.Value) =>
        f"${v("researcherId").str}|${v("windowStartYear").num.toInt}%04d|${v("windowEndYear").num.toInt}%04d",
      metricRows
    ),
    ("semantic-summaries", (v: ujson.Value) => v("chunkId").str, Vector.empty)
  )

  def gzip(text: String): Array[Byte] = {
    val bos = new ByteArrayOutputStream()
    val gz = new GZIPOutputStream(bos)
    try gz.write(text.getBytes(StandardCharsets.UTF_8))
    finally gz.close()
    bos.toByteArray
  }

  private def partition(sortKey: String, n: Int): Int = {
    val h = Hashing.sha256Hex(sortKey.getBytes(StandardCharsets.UTF_8))
    (java.lang.Long.parseLong(h.take(8), 16) % n).toInt
  }

  def build(runId: String = GraphRun, filePartitions: Int = 2): Built = {
    val files = Map.newBuilder[String, Array[Byte]]
    val byName = ujson.Obj()
    datasets.foreach { case (name, key, rows) =>
      val path = s"load-exports/$name"
      val parts = rows
        .groupBy(v => partition(key(v), filePartitions))
        .toVector
        .sortBy(_._1)
        .map { case (i, rs) =>
          val lines = rs.map(v => (key(v), ujson.write(v))).sortBy(identity)(
            Ordering.Tuple2(IdOrdering, IdOrdering)
          )
          val bytes = gzip(lines.map(_._2 + "\n").mkString)
          val file = f"$path/part-$i%05d.jsonl.gz"
          files += file -> bytes
          ujson.Obj(
            "path" -> file,
            "recordCount" -> rs.size,
            "bytes" -> bytes.length,
            "sha256" -> Hashing.sha256Hex(bytes)
          )
        }
      byName(name) = ujson.Obj(
        "schemaVersion" -> SparkLoadExport.DatasetSchemas(name),
        "path" -> path,
        "parquetPath" -> name,
        "sortKey" -> "key",
        "recordCount" -> rows.size,
        "parquetRecordCount" -> rows.size,
        "files" -> ujson.Arr.from(parts)
      )
    }
    Built(
      files.result(),
      ujson.Obj(
        "schemaVersion" -> SparkLoadExport.SchemaVersion,
        "runId" -> runId,
        "format" -> "jsonl-gzip",
        "encoding" -> "UTF-8 JSON Lines, gzip",
        "pathsRelativeTo" -> "runDirectory",
        "sha256" -> "lowercase hex SHA-256 of the compressed bytes of the file",
        "filePartitions" -> filePartitions,
        "fileAssignment" -> "sha256(sortKey) mod filePartitions",
        "lineOrder" -> "ascending (sortKey, line) by Unicode code point",
        "datasets" -> byName
      )
    )
  }

  def writeLocal(dir: Path, files: Map[String, Array[Byte]]): Path = {
    files.foreach { case (rel, bytes) =>
      val p = dir.resolve(rel)
      Files.createDirectories(p.getParent)
      Files.write(p, bytes)
    }
    dir
  }

  def writeS3(
      store: InMemoryObjectStore,
      runDir: S3Location,
      files: Map[String, Array[Byte]]
  ): Unit =
    files.foreach { case (rel, bytes) =>
      store.putForeignForTest(
        S3Location(runDir.bucket, runDir.key.stripSuffix("/") + "/" + rel),
        bytes
      )
    }
}
