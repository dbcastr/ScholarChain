package scholarchain.hadoop.dblp

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files

import scala.jdk.CollectionConverters.*

import org.apache.hadoop.fs.Path
import org.apache.hadoop.mapreduce.{Job, TaskAttemptID}
import org.apache.hadoop.mapreduce.lib.input.FileInputFormat
import org.apache.hadoop.mapreduce.task.TaskAttemptContextImpl
import scholarchain.hadoop.TestSupport
import scholarchain.hadoop.mr.ConfKeys

class DblpRecordBoundarySuite extends munit.FunSuite {
  private val elements = Set(
    "article",
    "inproceedings",
    "proceedings",
    "book",
    "incollection",
    "phdthesis",
    "mastersthesis",
    "www",
    "person",
    "data"
  )
  private val synthetic =
    Files.readAllBytes(TestSupport.samples.resolve("dblp/dblp-synthetic-coauthorship-sample.xml"))
  private val head =
    Files.readAllBytes(TestSupport.samples.resolve("dblp/dblp-2026-10-03-head-sample.xml"))

  private def scan(bytes: Array[Byte], start: Long, end: Long, max: Int = 1 << 20) = {
    val in = new ByteArrayInputStream(bytes, start.toInt, bytes.length - start.toInt)
    val s = new DblpRecordScanner(in, start, end, elements, max)
    Iterator.continually(s.next()).takeWhile(_.isDefined).map(_.get).toVector
  }

  private def keyOf(r: ScannedRecord): String = {
    val t = new String(r.bytes, StandardCharsets.ISO_8859_1)
    """key="([^"]+)"""".r.findFirstMatchIn(t).map(_.group(1)).getOrElse("?")
  }

  test("a whole file yields every record once, in order, byte-exact") {
    val rs = scan(synthetic, 0, synthetic.length.toLong)
    assertEquals(
      rs.map(keyOf),
      Vector(
        "journals/scholarchain-synthetic/VarnquistQO21",
        "conf/scholarchain-synthetic/VarnquistQ22",
        "conf/scholarchain-synthetic/VarnquistM22",
        "conf/scholarchain-synthetic/2022",
        "journals/scholarchain-synthetic/OmbrelleEtAl23",
        "journals/scholarchain-synthetic/Aranwyn00",
        "journals/scholarchain-synthetic/KitahameT99",
        "homepages/scholarchain-synthetic/1"
      )
    )
    assert(rs.forall(_.status == DblpRawRecord.Complete))
    rs.foreach { r =>
      val slice =
        java.util.Arrays.copyOfRange(synthetic, r.offset.toInt, r.offset.toInt + r.bytes.length)
      assert(
        java.util.Arrays.equals(slice, r.bytes),
        s"record at ${r.offset} is not the exact source bytes"
      )
    }
    assertEquals(scan(head, 0, head.length.toLong).size, 22)
  }

  test("two splits at every possible boundary read each record exactly once") {
    for (data <- Vector(synthetic, head)) {
      val whole = scan(data, 0, data.length.toLong).map(r => (r.offset, r.bytes.toVector))
      (0 to data.length).foreach { b =>
        val first = scan(data, 0, b.toLong)
        val second = scan(data, b.toLong, data.length.toLong)
        val got = (first ++ second).map(r => (r.offset, r.bytes.toVector))
        assertEquals(got, whole, s"split boundary at byte $b")
      }
    }
  }

  test("many small splits (every split size 1..400) read each record exactly once") {
    val whole = scan(synthetic, 0, synthetic.length.toLong).map(_.offset)
    (1 to 400).foreach { size =>
      val got = (0 until synthetic.length by size).flatMap { s =>
        scan(synthetic, s.toLong, math.min(s + size, synthetic.length).toLong).map(_.offset)
      }.toVector
      assertEquals(got, whole, s"split size $size")
    }
  }

  test("a record cut off by the end of input is TRUNCATED, not dropped") {
    val text = """<dblp><article key="a/b/c"><author>X</author><title>T.</title></article>
                 |<article key="a/b/d"><author>Y</author><title>Cut""".stripMargin
    val rs = scan(text.getBytes(StandardCharsets.ISO_8859_1), 0, text.length.toLong)
    assertEquals(rs.map(_.status), Vector(DblpRawRecord.Complete, DblpRawRecord.Truncated))
    assertEquals(keyOf(rs(1)), "a/b/d")
  }

  test("a record over maxRecordBytes is OVERSIZE and scanning resumes at the next record") {
    val big = "<author>A</author>" * 20
    val text =
      s"""<dblp><article key="x/y/big">$big</article><article key="x/y/next"><title>N</title></article></dblp>"""
    val rs = scan(text.getBytes(StandardCharsets.ISO_8859_1), 0, text.length.toLong, max = 100)
    assertEquals(rs.map(_.status), Vector(DblpRawRecord.Oversize, DblpRawRecord.Complete))
    assertEquals(rs(0).bytes.length, 100)
    assertEquals(keyOf(rs(1)), "x/y/next")
  }

  test("comments, similar element names, and inner markup do not start records") {
    val text =
      """<?xml version="1.0"?><!-- an <article key="no/no/no"> inside a comment -->
        |<dblp><articles/><bookish key="no/no/x"></bookish>
        |<www key="h/a/1"><author>A</author><title>T <i>x</i></title></www>
        |<inproceedings
        |  key="c/d/e"><author>B</author></inproceedings></dblp>""".stripMargin
    val rs = scan(text.getBytes(StandardCharsets.ISO_8859_1), 0, text.length.toLong)
    assertEquals(rs.map(keyOf), Vector("h/a/1", "c/d/e"))
    assertEquals(rs.map(_.element), Vector("www", "inproceedings"))
  }

  test(
    "Hadoop splits (max split size 256 bytes) through DblpRecordInputFormat read every record once"
  ) {
    val dir = TestSupport.tempDir("dblp-splits")
    val file = dir.resolve("dblp.xml")
    Files.write(file, synthetic)
    val job = Job.getInstance(TestSupport.hadoopConf(dir))
    val conf = job.getConfiguration
    conf.setLong(FileInputFormat.SPLIT_MAXSIZE, 256L)
    conf.setStrings(ConfKeys.DblpRecordElements, elements.toSeq.sorted*)
    conf.setInt(ConfKeys.DblpMaxRecordBytes, 1 << 20)
    FileInputFormat.addInputPath(job, new Path(file.toString))
    val format = new DblpRecordInputFormat
    val splits = format.getSplits(job).asScala.toVector
    assert(splits.size > 10, s"expected many splits, got ${splits.size}")
    val keys = splits.flatMap { split =>
      val ctx = new TaskAttemptContextImpl(conf, new TaskAttemptID())
      val reader = format.createRecordReader(split, ctx)
      reader.initialize(split, ctx)
      val out = Vector.newBuilder[String]
      while (reader.nextKeyValue()) {
        val v = reader.getCurrentValue
        assertEquals(v.status, DblpRawRecord.Complete)
        out += keyOf(ScannedRecord(v.offset, v.element, v.status, v.bytes))
      }
      reader.close()
      out.result()
    }
    assertEquals(keys, scan(synthetic, 0, synthetic.length.toLong).map(keyOf))
  }

  test("gzip-compressed input is not split and is read whole") {
    val dir = TestSupport.tempDir("dblp-gz")
    val file = dir.resolve("dblp.xml.gz")
    val out = new java.util.zip.GZIPOutputStream(Files.newOutputStream(file))
    out.write(synthetic)
    out.close()
    val job = Job.getInstance(TestSupport.hadoopConf(dir))
    job.getConfiguration.setLong(FileInputFormat.SPLIT_MAXSIZE, 64L)
    job.getConfiguration.setStrings(ConfKeys.DblpRecordElements, elements.toSeq.sorted*)
    job.getConfiguration.setInt(ConfKeys.DblpMaxRecordBytes, 1 << 20)
    FileInputFormat.addInputPath(job, new Path(file.toString))
    val format = new DblpRecordInputFormat
    val splits = format.getSplits(job).asScala.toVector
    assertEquals(splits.size, 1)
    val ctx = new TaskAttemptContextImpl(job.getConfiguration, new TaskAttemptID())
    val reader = format.createRecordReader(splits.head, ctx)
    reader.initialize(splits.head, ctx)
    var n = 0
    while (reader.nextKeyValue()) n += 1
    reader.close()
    assertEquals(n, 8)
  }
}
