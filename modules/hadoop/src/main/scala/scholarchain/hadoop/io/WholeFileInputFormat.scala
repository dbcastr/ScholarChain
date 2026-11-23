package scholarchain.hadoop.io

import org.apache.hadoop.fs.Path
import org.apache.hadoop.io.{BytesWritable, IOUtils, Text}
import org.apache.hadoop.mapreduce.{InputSplit, JobContext, RecordReader, TaskAttemptContext}
import org.apache.hadoop.mapreduce.lib.input.{FileInputFormat, FileSplit}

/**
 * One record per file and one split per file: key = file path, value = the whole file's bytes.
 * Files are never split. A file larger than `Int.MaxValue` bytes fails the task rather than being
 * truncated. The normalize job reads ORCID record XML through [[CombineWholeFileInputFormat]],
 * which delivers the same records many files per split; this format is the per-file reference that
 * its tests compare against.
 */
class WholeFileInputFormat extends FileInputFormat[Text, BytesWritable] {
  override protected def isSplitable(context: JobContext, filename: Path): Boolean = false

  override def createRecordReader(
      split: InputSplit,
      context: TaskAttemptContext
  ): RecordReader[Text, BytesWritable] = new WholeFileRecordReader
}

class WholeFileRecordReader extends RecordReader[Text, BytesWritable] {
  private var split: FileSplit = scala.compiletime.uninitialized
  private var context: TaskAttemptContext = scala.compiletime.uninitialized
  private var processed = false
  private val key = new Text()
  private val value = new BytesWritable()

  override def initialize(s: InputSplit, c: TaskAttemptContext): Unit = {
    split = s.asInstanceOf[FileSplit]
    context = c
  }

  override def nextKeyValue(): Boolean =
    if (processed) false
    else {
      val path = split.getPath
      val length = split.getLength
      if (length > Int.MaxValue) throw new java.io.IOException(s"$path is larger than 2 GiB")
      val bytes = new Array[Byte](length.toInt)
      val in = path.getFileSystem(context.getConfiguration).open(path)
      try IOUtils.readFully(in, bytes, 0, bytes.length)
      finally in.close()
      key.set(path.toString)
      value.set(bytes, 0, bytes.length)
      processed = true
      true
    }

  override def getCurrentKey: Text = key
  override def getCurrentValue: BytesWritable = value
  override def getProgress: Float = if (processed) 1.0f else 0.0f
  override def close(): Unit = ()
}
