package scholarchain.hadoop.io

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

import scala.jdk.CollectionConverters.*

import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.{FileStatus, Path}
import org.apache.hadoop.io.{BytesWritable, IOUtils, Text}
import org.apache.hadoop.mapreduce.{
  InputSplit,
  Job,
  JobContext,
  Mapper,
  RecordReader,
  TaskAttemptContext
}
import org.apache.hadoop.mapreduce.lib.input.{
  CombineFileInputFormat,
  CombineFileSplit,
  FileInputFormat,
  MultipleInputs
}
import scholarchain.core.ids.IdOrdering

/**
 * One record per file, many files per split (`combine-whole-file-v1`). Key = the file path, value =
 * the whole file's bytes: exactly what [[WholeFileInputFormat]] delivers, so a mapper sees the same
 * records whichever format reads them. Used for inputs whose record unit is one small file (ORCID
 * per-iD record XML), where one map task per file would mean tens of thousands of tasks.
 *
 * Inputs are registered per configured glob, not per expanded file ([[register]]): the job
 * configuration holds one `MultipleInputs` entry per glob. At submission the format expands the
 * globs exactly as the driver does ([[expand]]: files only, distinct, sorted by path) and checks
 * the result against the file set the driver validated, pinned in the job configuration as a count
 * and a SHA-256 of the sorted paths ([[PinKey]]). A different file set (the raw zone changed after
 * validation, or a listing difference) fails the job before any task runs; an unpinned job fails
 * too.
 *
 * Splits: files are never cut. They are packed into splits of at least `maxSplitBytes` each, except
 * the last (CombineFileInputFormat with no per-node or per-rack minimum), so N files totalling T
 * bytes give at most `max(1, ceil(T / maxSplitBytes))` splits. The bound is
 * [[DefaultMaxSplitBytes]] unless the job configuration sets [[MaxSplitBytesKey]] (a Hadoop generic
 * option `-D`, positive bytes). It is a performance bound only: normalize output does not depend on
 * how files are grouped into splits (the reducers sort by content), which
 * `CombineWholeFileInputFormatSuite` checks byte for byte, so it is not part of the run manifest.
 *
 * A file larger than `Int.MaxValue` bytes fails the task rather than being truncated.
 */
class CombineWholeFileInputFormat extends CombineFileInputFormat[Text, BytesWritable] {
  override protected def isSplitable(context: JobContext, file: Path): Boolean = false

  override def getSplits(job: JobContext): java.util.List[InputSplit] = {
    setMaxSplitSize(CombineWholeFileInputFormat.maxSplitBytes(job.getConfiguration))
    super.getSplits(job)
  }

  /** The globs of this job, expanded like the driver, then checked against the driver's pin. */
  override protected def listStatus(job: JobContext): java.util.List[FileStatus] = {
    val conf = job.getConfiguration
    val patterns = FileInputFormat.getInputPaths(job).toVector
    val files = CombineWholeFileInputFormat.expand(conf, patterns)
    val pinned = Option(conf.get(CombineWholeFileInputFormat.PinKey)).getOrElse(
      throw new java.io.IOException(
        s"${CombineWholeFileInputFormat.Version}: no file pin '${CombineWholeFileInputFormat.PinKey}' in the job configuration (register inputs with CombineWholeFileInputFormat.register)"
      )
    )
    val actual = CombineWholeFileInputFormat.fingerprint(conf, files.map(_.getPath))
    if (actual != pinned)
      throw new java.io.IOException(
        s"${CombineWholeFileInputFormat.Version}: the globs ${patterns.mkString(", ")} now expand to $actual, " +
          s"not the validated file set $pinned (count:sha256); the input changed after validation"
      )
    files.asJava
  }

  override def createRecordReader(
      split: InputSplit,
      context: TaskAttemptContext
  ): RecordReader[Text, BytesWritable] = new CombineWholeFileRecordReader
}

object CombineWholeFileInputFormat {
  val Version = "combine-whole-file-v1"

  /**
   * Default split bound, 64 MiB. ORCID v3.0 record XML files are typically 2-40 KB (the committed
   * samples: 2-38 KB), so 25-65k files of about 1-2.5 GB give roughly 15-40 map tasks, against
   * 25-65k with one task per file.
   */
  val DefaultMaxSplitBytes: Long = 64L * 1024 * 1024

  /** Optional job-configuration override of the split bound (positive bytes). */
  val MaxSplitBytesKey = "scholarchain.wholeFile.maxSplitBytes"

  /** Job-configuration key of the validated file set: `<count>:<sha256 of sorted paths>`. */
  val PinKey = "scholarchain.wholeFile.pin"

  def maxSplitBytes(conf: Configuration): Long = {
    val v = conf.getLong(MaxSplitBytesKey, DefaultMaxSplitBytes)
    if (v <= 0) throw new IllegalArgumentException(s"$MaxSplitBytesKey must be positive, got $v")
    v
  }

  /** A path in the form both the driver and the format compare (qualified by its file system). */
  private def canonical(conf: Configuration, p: Path): String =
    p.getFileSystem(conf).makeQualified(p).toString

  /** The driver's expansion: every glob's matches that are files, distinct, sorted by path. */
  def expand(conf: Configuration, patterns: Vector[Path]): Vector[FileStatus] =
    patterns
      .flatMap { p =>
        Option(p.getFileSystem(conf).globStatus(p)).map(_.toVector).getOrElse(Vector.empty)
      }
      .filter(_.isFile)
      .map(s => canonical(conf, s.getPath) -> s)
      .distinctBy(_._1)
      .sortBy(_._1)(IdOrdering)
      .map(_._2)

  /** `<count>:<sha256>` over the distinct, sorted, qualified paths (one per line). */
  def fingerprint(conf: Configuration, files: Vector[Path]): String = {
    val names = files.map(canonical(conf, _)).distinct.sorted(IdOrdering)
    val md = MessageDigest.getInstance("SHA-256")
    names.foreach(n => md.update((n + "\n").getBytes(StandardCharsets.UTF_8)))
    s"${names.size}:${md.digest().map(b => f"$b%02x").mkString}"
  }

  /** Pins the validated file set in the job configuration. */
  def pin(conf: Configuration, files: Vector[Path]): Unit =
    conf.set(PinKey, fingerprint(conf, files))

  /**
   * Registers `patterns` (globs, one `MultipleInputs` entry each) with this format and `mapper`,
   * and pins `files`, the validated expansion of those globs. One registration per job: the pin
   * covers every path registered with this format.
   */
  def register(
      job: Job,
      patterns: Vector[Path],
      files: Vector[Path],
      mapper: Class[? <: Mapper[?, ?, ?, ?]]
  ): Unit = {
    require(
      patterns.isEmpty == files.isEmpty,
      s"$Version: ${patterns.size} globs but ${files.size} validated files"
    )
    require(job.getConfiguration.get(PinKey) == null, s"$Version: one registration per job")
    if (patterns.nonEmpty) {
      patterns.foreach { p =>
        // MultipleInputs separates entries with ',' and path from class with ';', unescaped.
        require(
          !p.toString.exists(c => c == ',' || c == ';'),
          s"$Version: glob '$p' contains ',' or ';', which MultipleInputs cannot carry"
        )
        MultipleInputs.addInputPath(job, p, classOf[CombineWholeFileInputFormat], mapper)
      }
      pin(job.getConfiguration, files)
    }
  }
}

/** Reads each file of a [[CombineFileSplit]] whole, in split order: one record per file. */
class CombineWholeFileRecordReader extends RecordReader[Text, BytesWritable] {
  private var split: CombineFileSplit = scala.compiletime.uninitialized
  private var context: TaskAttemptContext = scala.compiletime.uninitialized
  private var index = 0
  private val key = new Text()
  private val value = new BytesWritable()

  override def initialize(s: InputSplit, c: TaskAttemptContext): Unit = {
    split = s.asInstanceOf[CombineFileSplit]
    context = c
  }

  override def nextKeyValue(): Boolean =
    if (index >= split.getNumPaths) false
    else {
      val path = split.getPath(index)
      val offset = split.getOffset(index)
      val length = split.getLength(index)
      if (offset != 0L)
        throw new java.io.IOException(s"$path: a whole-file split must start at offset 0")
      if (length > Int.MaxValue) throw new java.io.IOException(s"$path is larger than 2 GiB")
      val bytes = new Array[Byte](length.toInt)
      val in = path.getFileSystem(context.getConfiguration).open(path)
      try IOUtils.readFully(in, bytes, 0, bytes.length)
      finally in.close()
      key.set(path.toString)
      value.set(bytes, 0, bytes.length)
      index += 1
      true
    }

  override def getCurrentKey: Text = key
  override def getCurrentValue: BytesWritable = value
  override def getProgress: Float =
    if (split == null || split.getNumPaths == 0) 1.0f
    else index.toFloat / split.getNumPaths
  override def close(): Unit = ()
}
