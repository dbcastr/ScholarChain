package scholarchain.spark.exports

import java.io.{BufferedWriter, FilterOutputStream, IOException, OutputStream, OutputStreamWriter}
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.GZIPOutputStream

import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.{FileSystem, Path}
import org.apache.spark.{Partitioner, TaskContext}
import org.apache.spark.rdd.RDD
import org.apache.spark.sql.SparkSession
import org.apache.spark.util.SerializableConfiguration
import scholarchain.core.ids.IdOrdering
import scholarchain.spark.graph.{IntegrityCode, RunInvariantFailure}
import scholarchain.spark.runtime.Bounded

/** One written load-export file. `path` is relative to the run directory. */
final case class LoadExportFile(path: String, recordCount: Long, bytes: Long, sha256: String)

/** The load export of one dataset, as `load-exports/_manifest.json` describes it. */
final case class LoadExportedDataset(
    name: String,
    schemaVersion: String,
    relativePath: String,
    parquetPath: String,
    sortKey: String,
    recordCount: Long,
    parquetRecordCount: Long,
    files: Vector[LoadExportFile]
)

/** What one executor task wrote: one file, or nothing for an empty partition. */
final case class WrittenPart(
    index: Int,
    fileName: String,
    recordCount: Long,
    bytes: Long,
    sha256: String
)

/**
 * Routes a `(sortKey, line)` key to its file by a hash of the sort key alone, so every row of one
 * key lands in one file and the assignment depends on nothing but the key and the file count.
 *
 * The hash is the first four bytes of SHA-256 over the key's UTF-8 bytes, read as an unsigned
 * integer, modulo the file count: a published function, not a JVM or Scala-library hash code, so a
 * consumer or a later implementation can recompute which file holds a key.
 */
final class LoadExportPartitioner(override val numPartitions: Int) extends Partitioner {
  require(numPartitions >= 1, "a load export needs at least one file partition")

  def getPartition(key: Any): Int = key match {
    case (k: String, _) => LoadExport.fileIndexOf(k, numPartitions)
    case other =>
      throw new IllegalArgumentException(s"not a (sortKey, line) key: ${other.getClass.getName}")
  }

  override def equals(other: Any): Boolean = other match {
    case p: LoadExportPartitioner => p.numPartitions == numPartitions
    case _ => false
  }

  override def hashCode(): Int = numPartitions
}

/** Counts and hashes the bytes that pass through it to the underlying stream. */
final class HashingOutputStream(sink: OutputStream) extends FilterOutputStream(sink) {
  private val digest = MessageDigest.getInstance("SHA-256")
  private var written = 0L

  override def write(b: Int): Unit = {
    sink.write(b)
    digest.update(b.toByte)
    written += 1
  }

  override def write(b: Array[Byte], off: Int, len: Int): Unit = {
    sink.write(b, off, len)
    digest.update(b, off, len)
    written += len.toLong
  }

  def bytes: Long = written

  /** Lowercase hex SHA-256 of everything written; call once, after closing. */
  def sha256Hex: String = HexFormat.of().formatHex(digest.digest())
}

/**
 * The load export: the six datasets the Phase 7 loaders read, as gzip-compressed UTF-8 JSON Lines
 * next to the Parquet export, so that the runtime `storage` module (which reaches the services
 * image) reads records without Parquet or Hadoop libraries.
 *
 * Layout: `<runDir>/load-exports/<dataset>/part-NNNNN.jsonl.gz`, not Hive-partitioned (every record
 * carries its partition columns), plus `<runDir>/load-exports/_manifest.json`
 * (`graph-load-export-v1`). The encoding of a record is [[LoadJson]].
 *
 * Distribution: rows are encoded on the executors, shuffled once by [[LoadExportPartitioner]] with
 * `repartitionAndSortWithinPartitions`, and each partition is written by its own task straight to
 * the cluster FileSystem, which counts and hashes the compressed bytes as they are written. The
 * driver receives one small [[WrittenPart]] per file (at most `outputPartitions` of them, through
 * [[Bounded.take]]) and never a row.
 *
 * Determinism guarantee, for the same input rows and the same `outputPartitions`:
 *   - the set of files and their names: file `part-NNNNN` holds exactly the rows whose sort key
 *     hashes to `NNNNN` (see [[LoadExportPartitioner]]); a partition with no row writes no file;
 *   - the order of lines within a file: ascending by (sort key, encoded line) under `IdOrdering`, a
 *     total order over the content, so neither the input partitioning, the input row order nor the
 *     task scheduling can change it;
 *   - each line's bytes: [[LoadJson]] writes fields in declaration order and map keys sorted;
 *   - therefore the decompressed content of every file, its record count and the manifest's record
 *     counts. The compressed bytes and their SHA-256 are also identical across runs on the same JVM
 *     build: `java.util.zip.GZIPOutputStream` writes a fixed header (no file name, zero
 *     modification time) and deflate is deterministic for one zlib implementation and level. A
 *     different JDK or zlib build may compress the same lines to different bytes; consumers that
 *     need cross-platform identity should compare decompressed content or record IDs.
 *
 * Commit protocol: each task writes `_temporary/<file>.<stageAttempt>-<taskAttempt>` and renames it
 * into place, so a failed or retried task never leaves a partial `part-NNNNN.jsonl.gz`. After the
 * job, the driver deletes `_temporary`, checks that the directory holds exactly the reported files
 * with the reported byte lengths, and that the record total equals the Parquet count. The manifest
 * is written last and is the commit marker: a run that failed has no `_manifest.json`. Speculative
 * execution should stay disabled for this stage (it is off by default), because two attempts of one
 * task would race on the rename of byte-identical content.
 */
object LoadExport {
  val SchemaVersion = "graph-load-export-v1"
  val Directory = "load-exports"
  val ManifestFile = "_manifest.json"
  val TemporaryDirectory = "_temporary"
  val Format = "jsonl-gzip"
  val MaxReportedFailures = 10

  /** The datasets this export covers, in manifest order. */
  val Datasets: Vector[String] = Vector(
    "coauthor-edges",
    "graph-edges",
    "graph-nodes",
    "researcher-metrics",
    "semantic-summaries",
    "supporting-work-ids"
  )

  def fileName(index: Int): String = f"part-$index%05d.jsonl.gz"

  def manifestPath(runDirectory: String): String =
    new Path(new Path(runDirectory, Directory), ManifestFile).toString

  /** The file index a sort key belongs to (see [[LoadExportPartitioner]]). */
  def fileIndexOf(sortKey: String, files: Int): Int = {
    val h = MessageDigest.getInstance("SHA-256").digest(sortKey.getBytes(StandardCharsets.UTF_8))
    val unsigned =
      ((h(0) & 0xffL) << 24) | ((h(1) & 0xffL) << 16) | ((h(2) & 0xffL) << 8) | (h(3) & 0xffL)
    (unsigned % files.toLong).toInt
  }

  /** The total order of lines inside a file. */
  val LineOrdering: Ordering[(String, String)] = Ordering.Tuple2(IdOrdering, IdOrdering)

  /**
   * Removes the manifest of an earlier attempt of this run before any dataset is rewritten, so a
   * rerun that fails half-way never leaves a manifest pointing at files it replaced.
   */
  def clearManifest(spark: SparkSession, runDirectory: String): Unit = {
    val p = new Path(manifestPath(runDirectory))
    val fs = p.getFileSystem(spark.sparkContext.hadoopConfiguration)
    if (fs.exists(p)) {
      val _ = fs.delete(p, false)
    }
  }

  /**
   * Encodes and writes one dataset. Throws [[RunInvariantFailure]] when a row cannot be encoded
   * (nothing of the dataset is written then), when the files on storage differ from what the
   * writers reported, or when the record total differs from `parquetRecordCount`.
   */
  def write[T <: Product](
      spark: SparkSession,
      rows: RDD[T],
      name: String,
      schemaVersion: String,
      parquetPath: String,
      sortKeyName: String,
      sortKey: T => String,
      runDirectory: String,
      files: Int,
      parquetRecordCount: Long
  ): LoadExportedDataset = {
    // Orders the lines inside a file, and the reported failures.
    implicit val ordering: Ordering[(String, String)] = LineOrdering
    val encoded: RDD[Either[(String, String), (String, String)]] = rows.map { row =>
      val key = sortKey(row)
      LoadJson.line(row) match {
        case Right(line) => Right((key, line))
        case Left(e) => Left((e.code, s"$sortKeyName=$key ${e.code} at ${e.field}: ${e.detail}"))
      }
    }

    // Refuse before writing: a row with a value JSON cannot hold fails the run, it is never
    // written with a substitute and never skipped.
    val failures: RDD[(String, String)] = encoded.flatMap(_.left.toOption)
    val failureCount = Bounded.count(failures)
    if (failureCount > 0L) {
      val shown = Bounded.topK(
        failures,
        math.min(failureCount, MaxReportedFailures.toLong).toInt,
        MaxReportedFailures,
        s"load-export encoding failures of $name"
      )
      throw new RunInvariantFailure(
        shown.head._1,
        s"$failureCount row(s) of $name cannot be written to the load export; " +
          s"first ${shown.size}: ${shown.map(_._2).mkString("; ")}"
      )
    }

    val conf = new SerializableConfiguration(spark.sparkContext.hadoopConfiguration)
    val datasetDirectory = new Path(new Path(runDirectory, Directory), name)
    val directory = datasetDirectory.toString
    val fs = datasetDirectory.getFileSystem(spark.sparkContext.hadoopConfiguration)
    if (fs.exists(datasetDirectory)) {
      val _ = fs.delete(datasetDirectory, true)
    }

    val keyed: RDD[((String, String), Unit)] =
      encoded.flatMap(_.toOption).map(keyLine => (keyLine, ()))
    val sorted: RDD[((String, String), Unit)] =
      keyed.repartitionAndSortWithinPartitions(new LoadExportPartitioner(files))
    val written: RDD[WrittenPart] = sorted.mapPartitionsWithIndex(
      (index, it) => writePartition(conf.value, directory, index, it.map(_._1._2)),
      preservesPartitioning = false
    )
    val parts = Bounded.take(written, files, s"load-export files of $name").sortBy(_.index)

    val temporary = new Path(datasetDirectory, TemporaryDirectory)
    if (fs.exists(temporary)) {
      val _ = fs.delete(temporary, true)
    }
    verifyFiles(fs, datasetDirectory, name, parts)

    val total = parts.map(_.recordCount).sum
    if (total != parquetRecordCount)
      throw new RunInvariantFailure(
        IntegrityCode.LoadExportCountMismatch,
        s"$name: the load export holds $total records but the Parquet export holds " +
          s"$parquetRecordCount"
      )
    val relative = s"$Directory/$name"
    LoadExportedDataset(
      name,
      schemaVersion,
      relative,
      parquetPath,
      sortKeyName,
      total,
      parquetRecordCount,
      parts.map(p => LoadExportFile(s"$relative/${p.fileName}", p.recordCount, p.bytes, p.sha256))
    )
  }

  /** The directory must hold exactly the reported files, each with its reported byte length. */
  private def verifyFiles(
      fs: FileSystem,
      directory: Path,
      name: String,
      parts: Vector[WrittenPart]
  ): Unit = {
    val onDisk: Map[String, Long] =
      if (!fs.exists(directory)) Map.empty
      else fs.listStatus(directory).toVector.map(s => s.getPath.getName -> s.getLen).toMap
    val reported = parts.map(p => p.fileName -> p.bytes).toMap
    if (onDisk != reported)
      throw new RunInvariantFailure(
        IntegrityCode.LoadExportFileMismatch,
        s"$name: files on storage ${onDisk.toVector.sorted.mkString(",")} differ from the files " +
          s"the writers reported ${reported.toVector.sorted.mkString(",")}"
      )
  }

  /** Executor side: writes one partition's lines to `part-<index>.jsonl.gz`, or nothing. */
  def writePartition(
      conf: Configuration,
      directory: String,
      index: Int,
      lines: Iterator[String]
  ): Iterator[WrittenPart] =
    if (!lines.hasNext) Iterator.empty
    else {
      val dir = new Path(directory)
      val fs = dir.getFileSystem(conf)
      val name = fileName(index)
      val attempt = Option(TaskContext.get())
        .map(c => s"${c.stageAttemptNumber()}-${c.attemptNumber()}")
        .getOrElse("0-0")
      val temporary = new Path(new Path(dir, TemporaryDirectory), s"$name.$attempt")
      val hashing = new HashingOutputStream(fs.create(temporary, true))
      val writer = new BufferedWriter(
        new OutputStreamWriter(new GZIPOutputStream(hashing, 1 << 16), StandardCharsets.UTF_8),
        1 << 16
      )
      var count = 0L
      try {
        lines.foreach { line =>
          writer.write(line)
          writer.write('\n'.toInt)
          count += 1
        }
      } finally writer.close()
      val target = new Path(dir, name)
      if (fs.exists(target)) {
        val _ = fs.delete(target, false)
      }
      if (!fs.rename(temporary, target))
        throw new IOException(s"cannot move $temporary to $target")
      Iterator.single(WrittenPart(index, name, count, hashing.bytes, hashing.sha256Hex))
    }

  /** `load-exports/_manifest.json`: deterministic, no wall-clock field. */
  def manifest(runId: String, files: Int, datasets: Vector[LoadExportedDataset]): String = {
    val byName = ujson.Obj()
    datasets.sortBy(_.name).foreach { d =>
      byName.value.update(
        d.name,
        ujson.Obj(
          "schemaVersion" -> d.schemaVersion,
          "path" -> d.relativePath,
          "parquetPath" -> d.parquetPath,
          "sortKey" -> d.sortKey,
          "recordCount" -> ujson.Num(d.recordCount.toDouble),
          "parquetRecordCount" -> ujson.Num(d.parquetRecordCount.toDouble),
          "files" -> ujson.Arr.from(d.files.map { f =>
            ujson.Obj(
              "path" -> f.path,
              "recordCount" -> ujson.Num(f.recordCount.toDouble),
              "bytes" -> ujson.Num(f.bytes.toDouble),
              "sha256" -> f.sha256
            )
          })
        )
      )
    }
    ujson.write(
      ujson.Obj(
        "schemaVersion" -> SchemaVersion,
        "runId" -> runId,
        "format" -> Format,
        "encoding" ->
          ("UTF-8 JSON Lines, one record per line, gzip-compressed, not Hive-partitioned: every " +
            "record carries every field of its export row, partition columns included. Option " +
            "None is null; lists are arrays; maps are objects with sorted keys; provenance is " +
            "nested with sources as <sourceType>/<snapshot>; integers have no decimal point; " +
            "every double is finite"),
        "pathsRelativeTo" -> "runDirectory",
        "sha256" -> "lowercase hex SHA-256 of the compressed bytes of the file",
        "filePartitions" -> ujson.Num(files.toDouble),
        "fileAssignment" ->
          ("a record is in part-NNNNN where NNNNN = (first 4 bytes of SHA-256(UTF-8 sortKey) as " +
            "an unsigned integer) mod filePartitions; a partition with no record has no file"),
        "lineOrder" -> "ascending (sortKey, line) by Unicode code point",
        "datasets" -> byName
      ),
      indent = 2
    )
  }
}
