package scholarchain.hadoop.dblp

import java.io.{DataInput, DataOutput, InputStream}

import org.apache.hadoop.fs.{FSDataInputStream, Path}
import org.apache.hadoop.io.{LongWritable, Writable}
import org.apache.hadoop.io.compress.CompressionCodecFactory
import org.apache.hadoop.mapreduce.{InputSplit, JobContext, RecordReader, TaskAttemptContext}
import org.apache.hadoop.mapreduce.lib.input.{FileInputFormat, FileSplit}
import scholarchain.hadoop.mr.ConfKeys

/**
 * One raw DBLP record: the exact bytes from `<tag` through `</tag>`.
 *
 * `status` is `COMPLETE`, `TRUNCATED` (end of input before the end tag), or `OVERSIZE` (no end tag
 * within `maxRecordBytes`; `bytes` then holds only the first `maxRecordBytes`). Incomplete records
 * are emitted so the mapper can count and write them as rejects instead of dropping them.
 */
final class DblpRawRecord extends Writable {
  var file: String = ""
  var offset: Long = 0L
  var element: String = ""
  var status: String = DblpRawRecord.Complete
  var bytes: Array[Byte] = Array.emptyByteArray

  def set(file: String, offset: Long, element: String, status: String, bytes: Array[Byte]): Unit = {
    this.file = file
    this.offset = offset
    this.element = element
    this.status = status
    this.bytes = bytes
  }

  override def write(out: DataOutput): Unit = {
    out.writeUTF(file)
    out.writeLong(offset)
    out.writeUTF(element)
    out.writeUTF(status)
    out.writeInt(bytes.length)
    out.write(bytes)
  }

  override def readFields(in: DataInput): Unit = {
    file = in.readUTF()
    offset = in.readLong()
    element = in.readUTF()
    status = in.readUTF()
    val n = in.readInt()
    bytes = new Array[Byte](n)
    in.readFully(bytes)
  }
}

object DblpRawRecord {
  val Complete = "COMPLETE"
  val Truncated = "TRUNCATED"
  val Oversize = "OVERSIZE"
}

/**
 * Record-boundary-safe input format for DBLP XML (format `dblp-record-boundary-v2`).
 *
 * Uncompressed files are split by Hadoop. A reader that starts at byte 0 (or reads a whole gzip
 * file, which is not splittable) knows its lexical state; a reader that starts inside the file does
 * not: its first bytes may lie inside a record, an XML comment, or a CDATA section, where text such
 * as `<article key=...>` is not a record. Readers therefore agree on a deterministic
 * synchronization point `sync(x)` for every split boundary `x`, computed only from the bytes at and
 * after `x`, and the reader of split `[s, e)` returns exactly the records whose start tag begins in
 * `[sync(s), sync(e))` (with `sync(0) = 0`). The reader before a boundary reads past `e` in its own
 * (correct) lexical state up to `sync(e)`; the reader after it starts at `sync(e)`.
 *
 * `sync(x)`, with the window `W` = `maxRecordBytes`:
 *
 *   1. A poison is the end of any `-->`, `]]>`, or record end tag (`</article>`, ...) in the bytes,
 *      whatever the state. Each proves that the bytes before it may have been read in the wrong
 *      state (inside a comment, a CDATA section, or a record). Let `L` be the end of the last
 *      poison in `[x, x + W)`, or `x` when there is none.
 *   2. From `L`, scan in the top-level state. A comment or CDATA section that opens in the
 *      top-level state is skipped up to its own terminator (`-->` for a comment, `]]>` for CDATA,
 *      both wholly after the opener); a record end tag or the other terminator inside it is text.
 *      `sync(x)` is the first record start tag found in the top-level state, or end of input.
 *
 * Why this is exact outside the residual region below: every comment, CDATA section, and
 * non-self-closing record ends with a poison, so anything that was open at `x` or opened after it
 * and closed before `x + W` ended at or before `L`. If nothing listed below is open at `x + W`, the
 * true state at `L` is top level or inside a record without nested record start tags (a
 * self-closing start tag's attributes contain no `<`), and from there the scan follows the true
 * lexical state, so `sync(x)` is a real record start (or end of input). A late `sync(x)` is
 * harmless: both readers agree on it, and the reader before it reads every record that starts
 * before it.
 *
 * Residual bound (documented, not detectable locally). Constructs span from their first byte
 * through their terminator: an XML comment through `-->`, a CDATA section through `]]>`, a record
 * through its end tag (an OVERSIZE record included, although the reader cuts it at
 * `maxRecordBytes`). A record can be read twice or missed only if, at some split boundary `x`, one
 * of these is open at `x + W` (starts before `x + W` and ends after it):
 *   - an XML comment or CDATA section, whatever it contains (inside one, text such as `<![CDATA[`
 *     or `]]>` can mislead the scan even without a record start tag);
 *   - a record that contains a nested record-element start tag (in dblp only possible in an
 *     OVERSIZE record that the reader cut short, or in malformed input).
 * Assumption: an OVERSIZE cut does not fall inside a comment or CDATA section of the cut record
 * (the reader resumes in the top-level state at the cut). A split-local reader cannot do better: a
 * comment that never closes within the bytes it may read is indistinguishable from top-level text.
 * dblp releases contain no comments or CDATA after the prolog.
 *
 * Within the top-level state the scanner skips comments (`<!-- ... -->`) and CDATA sections
 * (`<![CDATA[ ... ]]>`). A record runs from its start tag through the first matching end tag, or is
 * self-closing (`<www key="..."/>`; `/>` closes the start tag, with quoted attribute values
 * honoured). The scan is byte-level and assumes an ASCII-compatible single-byte or UTF-8 encoding
 * (dblp declares ISO-8859-1). Each reader looks ahead at most `W` bytes, so memory is bounded.
 */
class DblpRecordInputFormat extends FileInputFormat[LongWritable, DblpRawRecord] {
  override def createRecordReader(
      split: InputSplit,
      context: TaskAttemptContext
  ): RecordReader[LongWritable, DblpRawRecord] = new DblpRecordReader

  override protected def isSplitable(context: JobContext, file: Path): Boolean =
    new CompressionCodecFactory(context.getConfiguration).getCodec(file) == null
}

/** Reader for [[DblpRecordInputFormat]]. */
class DblpRecordReader extends RecordReader[LongWritable, DblpRawRecord] {
  private var scanner: DblpRecordScanner = scala.compiletime.uninitialized
  private var stream: InputStream = scala.compiletime.uninitialized
  private var raw: FSDataInputStream = scala.compiletime.uninitialized
  private var fileName = ""
  private var start = 0L
  private var end = 0L
  private val key = new LongWritable()
  private val value = new DblpRawRecord

  override def initialize(split: InputSplit, context: TaskAttemptContext): Unit = {
    val fs = split.asInstanceOf[FileSplit]
    val conf = context.getConfiguration
    val path = fs.getPath
    fileName = path.toString
    raw = path.getFileSystem(conf).open(path)
    val codec = new CompressionCodecFactory(conf).getCodec(path)
    if (codec != null) {
      start = 0L
      end = Long.MaxValue
      stream = codec.createInputStream(raw)
    } else {
      start = fs.getStart
      end = start + fs.getLength
      raw.seek(start)
      stream = raw
    }
    scanner = new DblpRecordScanner(
      stream,
      start,
      end,
      ConfKeys.reqStrings(conf, ConfKeys.DblpRecordElements).toSet,
      ConfKeys.reqInt(conf, ConfKeys.DblpMaxRecordBytes)
    )
  }

  override def nextKeyValue(): Boolean =
    scanner.next() match {
      case Some(r) =>
        key.set(r.offset)
        value.set(fileName, r.offset, r.element, r.status, r.bytes)
        true
      case None => false
    }

  override def getCurrentKey: LongWritable = key
  override def getCurrentValue: DblpRawRecord = value

  override def getProgress: Float =
    if (end == Long.MaxValue || end == start) 0.0f
    else math.min(1.0f, (scanner.position - start).toFloat / (end - start).toFloat)

  override def close(): Unit = if (stream != null) stream.close()
}

/** A record found by [[DblpRecordScanner]]. */
final case class ScannedRecord(offset: Long, element: String, status: String, bytes: Array[Byte])

/**
 * Buffered byte source with one byte of push-back and look-ahead of any depth (the buffer grows to
 * the deepest peek; [[DblpRecordScanner]] peeks at most its sync window).
 */
private[dblp] final class LookaheadSource(in: InputStream) {
  private var buf = new Array[Byte](1 << 16)
  private var head = 0
  private var tail = 0
  private var eof = false

  /** Buffers at least `n` unread bytes unless the input ends first; keeps one byte of history. */
  private def fill(n: Int): Unit =
    while (!eof && tail - head < n) {
      if (tail == buf.length) {
        val keep = math.max(0, head - 1)
        if (keep > 0) {
          System.arraycopy(buf, keep, buf, 0, tail - keep)
          head -= keep
          tail -= keep
        }
        if (tail == buf.length) buf = java.util.Arrays.copyOf(buf, buf.length * 2)
      }
      val r = in.read(buf, tail, buf.length - tail)
      if (r < 0) eof = true else tail += r
    }

  def read(): Int = {
    if (head == tail) fill(1)
    if (head == tail) -1
    else {
      val b = buf(head) & 0xff
      head += 1
      b
    }
  }

  /** Steps back over the byte returned by the last successful [[read]]. */
  def unread(): Unit = head -= 1

  /** The `i`-th unread byte (0 = the next [[read]]) without consuming it; -1 past end of input. */
  def peek(i: Int): Int = {
    if (tail - head <= i) fill(i + 1)
    if (tail - head <= i) -1 else buf(head + i) & 0xff
  }
}

/**
 * The lexical view used to compute split synchronization points (see [[DblpRecordInputFormat]]).
 * Bytes are fed in order starting at absolute position `origin`, in the top-level state. Records
 * poisons (`lastPoison`) and the first record start tag seen in the top-level state (`found`).
 */
private[dblp] final class SyncView(origin: Long, recordElements: Set[String], maxTagLength: Int) {
  private val Top = 0
  private val InComment = 1
  private val InCdata = 2
  private val keep = math.max(10, maxTagLength + 4)
  private val recent = new Array[Int](keep)
  private var fed = 0L
  private var state = Top
  private var sinceEntered = 0L

  /** End position (exclusive) of the last poison fed, or -1. */
  var lastPoison: Long = -1L

  /** Position of the first record start tag seen in the top-level state, or -1. */
  var found: Long = -1L
  var foundTag: String = ""

  /** The byte fed `k` bytes ago (0 = the last one); -1 before the origin. */
  private def back(k: Int): Int =
    if (k >= fed || k >= keep) -1 else recent(((fed - 1 - k) % keep).toInt)

  private def endsWith(s: String): Boolean =
    s.length <= fed && s.indices.forall(i => back(s.length - 1 - i) == s.charAt(i).toInt)

  private def isLetter(b: Int): Boolean = b >= 'a' && b <= 'z'

  /** Length of the run of `a`-`z` ending `from` bytes ago, capped at `maxTagLength + 1`. */
  private def nameRun(from: Int): Int = {
    var n = 0
    while (n <= maxTagLength && isLetter(back(from + n))) n += 1
    n
  }

  private def nameAt(from: Int, n: Int): String = {
    val sb = new StringBuilder(n)
    (n - 1 to 0 by -1).foreach(k => sb.append(back(from + k).toChar))
    sb.toString
  }

  private def isRecordEndTag: Boolean = {
    val n = nameRun(1)
    n > 0 && back(n + 1) == '/' && back(n + 2) == '<' && recordElements.contains(nameAt(1, n))
  }

  def feed(b: Int, position: Long): Unit = {
    recent((fed % keep).toInt) = b
    fed += 1
    sinceEntered += 1
    val closesComment = b == '>' && endsWith("-->")
    val closesCdata = b == '>' && endsWith("]]>")
    if (closesComment || closesCdata || (b == '>' && isRecordEndTag)) {
      // Every poison counts for L, whatever the state (the view cannot know the true state at x).
      lastPoison = position + 1
      // A comment or CDATA section that this view entered itself ends only at its own terminator,
      // and only one that lies wholly after the opener (as the reader's skipThrough requires):
      // a record end tag or the other terminator inside it is text, not a way back to top level.
      state match {
        case InComment => if (closesComment && sinceEntered >= 3) state = Top
        case InCdata => if (closesCdata && sinceEntered >= 3) state = Top
        case _ => ()
      }
    } else if (state == Top) {
      if (endsWith("<!--")) { state = InComment; sinceEntered = 0 }
      else if (endsWith("<![CDATA[")) { state = InCdata; sinceEntered = 0 }
      else if (found < 0 && DblpRecordScanner.isNameEnd(b)) {
        val n = nameRun(1)
        if (n > 0 && back(n + 1) == '<') {
          val tag = nameAt(1, n)
          if (recordElements.contains(tag)) {
            found = position - n - 1
            foundTag = tag
          }
        }
      }
    }
  }
}

object DblpRecordScanner {
  def isNameEnd(b: Int): Boolean =
    b == ' ' || b == '\t' || b == '\n' || b == '\r' || b == '>' || b == '/'
}

/**
 * The boundary logic of [[DblpRecordReader]], independent of Hadoop so it can be tested on every
 * split point. `in` is positioned at absolute byte `start`; the records returned are those whose
 * start tag begins in `[sync(start), sync(end))` (see [[DblpRecordInputFormat]]). `end` is
 * `Long.MaxValue` for a whole (unsplittable) file. `syncWindowBytes` defaults to `maxRecordBytes`.
 */
final class DblpRecordScanner(
    in: InputStream,
    start: Long,
    end: Long,
    recordElements: Set[String],
    maxRecordBytes: Int,
    syncWindowBytes: Int = 0
) {
  private val src = new LookaheadSource(in)
  private val window = if (syncWindowBytes > 0) syncWindowBytes else maxRecordBytes
  private val maxTagLength = if (recordElements.isEmpty) 0 else recordElements.map(_.length).max
  private var pos: Long = start

  // Synchronization at `end`: `endPoison` is L(end); `endView` scans from it in lockstep.
  private var endSynced = false
  private var endPoison: Long = Long.MaxValue
  private var endView: SyncView = scala.compiletime.uninitialized
  private var endFed: Long = Long.MaxValue

  private var pending: Option[(Long, String, Int)] = None
  private var exhausted = false

  def position: Long = pos

  private def read(): Int = {
    if (pos == end && !endSynced && end > 0) {
      endSynced = true
      endPoison = lastPoisonFrom(end)
      endView = new SyncView(endPoison, recordElements, maxTagLength)
      endFed = endPoison
    }
    val b = src.read()
    if (b >= 0) {
      if (pos == endFed && endView.found < 0) {
        endView.feed(b, pos)
        endFed += 1
      }
      pos += 1
    }
    b
  }

  private def unread(b: Int): Unit =
    if (b >= 0) {
      src.unread()
      pos -= 1
    }

  /** L(x): the end of the last poison in `[x, x + window)`, or `x`; `pos` must equal `x`. */
  private def lastPoisonFrom(x: Long): Long = {
    val v = new SyncView(x, recordElements, maxTagLength)
    var i = 0
    var b = src.peek(0)
    while (i < window && b >= 0) {
      v.feed(b, x + i)
      i += 1
      b = src.peek(i)
    }
    if (v.lastPoison >= 0) v.lastPoison else x
  }

  // A reader that starts inside the file skips to sync(start).
  if (start > 0) {
    val l = lastPoisonFrom(start)
    while (pos < l && read() >= 0) ()
    val view = new SyncView(l, recordElements, maxTagLength)
    var b = 0
    while (view.found < 0 && { b = read(); b >= 0 }) view.feed(b, pos - 1)
    if (view.found >= 0) pending = Some((view.found, view.foundTag, b))
    else exhausted = true
  }

  /** Whether a record starting at `r` belongs to this reader (`r < sync(end)`). */
  private def owns(r: Long): Boolean =
    end > 0 && (r < end || r < endPoison || endView.found < 0 || endView.found > r)

  /** True once every record start still ahead is at or after sync(end). */
  private def pastSync: Boolean =
    end <= 0 || (endSynced && endView.found >= 0 && pos > endView.found)

  /** Skips to the end of `terminator` (`-->` or `]]>`), or stops at end of input or past sync. */
  private def skipThrough(terminator: String): Unit = {
    var a = -1
    var b = -1
    var c = read()
    while (
      c >= 0 && !pastSync &&
      !(a == terminator.charAt(0) && b == terminator.charAt(1) && c == terminator.charAt(2))
    ) {
      a = b
      b = c
      c = read()
    }
  }

  /** After `<!`: skips a comment or a CDATA section; anything else is left to the caller. */
  private def skipMarkup(): Unit = {
    val d1 = read()
    if (d1 == '-') {
      val d2 = read()
      if (d2 == '-') skipThrough("-->") else unread(d2)
    } else if (d1 == '[') {
      val rest = "CDATA["
      var i = 0
      var c = 0
      while (i < rest.length && { c = read(); c == rest.charAt(i) }) i += 1
      if (i == rest.length) skipThrough("]]>") else unread(c)
    } else unread(d1)
  }

  def next(): Option[ScannedRecord] =
    if (exhausted) None
    else
      pending match {
        case Some((offset, tag, first)) =>
          pending = None
          if (owns(offset)) Some(readRecord(offset, tag, first))
          else { exhausted = true; None }
        case None => scan()
      }

  private def scan(): Option[ScannedRecord] = {
    var result: Option[ScannedRecord] = None
    var done = false
    while (!done) {
      val b = if (pastSync) -1 else read()
      if (b < 0) done = true
      else if (b == '<') {
        val tagStart = pos - 1
        val c = read()
        if (c == '!') skipMarkup()
        else {
          val name = new StringBuilder
          var n = c
          while (n >= 'a' && n <= 'z' && name.length <= maxTagLength) {
            name.append(n.toChar)
            n = read()
          }
          val tag = name.toString
          if (recordElements.contains(tag) && DblpRecordScanner.isNameEnd(n)) {
            if (owns(tagStart)) result = Some(readRecord(tagStart, tag, n))
            else exhausted = true
            done = true
          } else unread(n)
        }
      }
    }
    if (result.isEmpty) exhausted = true
    result
  }

  /**
   * Reads from after `<tag` (whose next byte `first` was consumed) through `</tag>`, or through the
   * `/>` that closes a self-closing start tag. The end tag is matched everywhere, so an unbalanced
   * quote cannot swallow the records after it.
   */
  private def readRecord(tagStart: Long, tag: String, first: Int): ScannedRecord = {
    val out = new java.io.ByteArrayOutputStream(1024)
    out.write('<')
    tag.foreach(ch => out.write(ch.toInt))
    out.write(first)
    val endTag = s"</$tag>".getBytes(java.nio.charset.StandardCharsets.US_ASCII)
    var matched = 0
    var status = DblpRawRecord.Truncated
    var finished = false
    var inStartTag = first != '>'
    var quote = -1
    var prev = first
    while (!finished) {
      val c = read()
      if (c < 0) finished = true
      else if (out.size() >= maxRecordBytes) {
        status = DblpRawRecord.Oversize
        unread(c)
        finished = true
      } else {
        out.write(c)
        if (c == endTag(matched)) {
          matched += 1
          if (matched == endTag.length) { status = DblpRawRecord.Complete; finished = true }
        } else matched = if (c == endTag(0)) 1 else 0
        if (!finished && inStartTag) {
          if (quote >= 0) { if (c == quote) quote = -1 }
          else if (c == '"' || c == '\'') quote = c
          else if (c == '>') {
            inStartTag = false
            if (prev == '/') { status = DblpRawRecord.Complete; finished = true }
          }
          prev = c
        }
      }
    }
    ScannedRecord(tagStart, tag, status, out.toByteArray)
  }
}
