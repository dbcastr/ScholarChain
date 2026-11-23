package scholarchain.hadoop.dblp

import java.io.RandomAccessFile
import java.nio.file.Path

import scala.jdk.CollectionConverters.*

import org.apache.hadoop.mapreduce.Job
import org.apache.hadoop.mapreduce.lib.input.{FileInputFormat, FileSplit}
import scholarchain.hadoop.TestSupport
import scholarchain.hadoop.mr.ConfKeys

/**
 * Phase 15 work order 08, item 5: one uncompressed dblp subset XML of 70-250 MB is split across
 * several mappers by [[DblpRecordInputFormat]] (FileInputFormat split size = the file system's
 * block size unless `mapreduce.input.fileinputformat.split.maxsize` is set), and the split count
 * depends on that block size. Files are sparse, so no data is written; only `getSplits` runs.
 * Record-exact reading at any split boundary is covered by DblpRecordBoundarySuite and
 * DblpMarkupSuite.
 */
class DblpSplitSizeSuite extends munit.FunSuite {
  private val MiB = 1024L * 1024

  private def sparse(dir: Path, name: String, bytes: Long): Path = {
    val p = dir.resolve(name)
    val f = new RandomAccessFile(p.toFile, "rw")
    try f.setLength(bytes)
    finally f.close()
    p
  }

  /** Splits of one file with the local file system's block size set to `blockMiB`. */
  private def splits(
      file: Path,
      blockMiB: Long,
      maxSplit: Option[Long] = None
  ): Vector[FileSplit] = {
    val conf = TestSupport.hadoopConf(TestSupport.tempDir("dblp-split-tmp"))
    conf.setBoolean("fs.file.impl.disable.cache", true)
    conf.setLong("fs.local.block.size", blockMiB * MiB)
    maxSplit.foreach(conf.setLong(FileInputFormat.SPLIT_MAXSIZE, _))
    conf.setStrings(ConfKeys.DblpRecordElements, "article", "inproceedings")
    conf.setInt(ConfKeys.DblpMaxRecordBytes, 1 << 20)
    val job = Job.getInstance(conf)
    FileInputFormat.addInputPath(job, new org.apache.hadoop.fs.Path(file.toString))
    new DblpRecordInputFormat().getSplits(job).asScala.toVector.map(_.asInstanceOf[FileSplit])
  }

  private def contiguous(ss: Vector[FileSplit], length: Long): Unit = {
    assertEquals(ss.head.getStart, 0L)
    ss.sliding(2).foreach {
      case Vector(a, b) => assertEquals(a.getStart + a.getLength, b.getStart)
      case _ => ()
    }
    assertEquals(ss.map(_.getLength).sum, length)
  }

  test("70 MiB and 250 MiB uncompressed dblp files split across several mappers at 32 MiB blocks") {
    val dir = TestSupport.tempDir("dblp-split")
    val small = sparse(dir, "subset-v2-10k.xml", 70 * MiB)
    val large = sparse(dir, "subset-v2-50k.xml", 250 * MiB)
    // 32 MiB: Hadoop's default local block size and the S3A default fs.s3a.block.size.
    val s70 = splits(small, 32)
    val s250 = splits(large, 32)
    assertEquals(s70.size, 3)
    assertEquals(s250.size, 8)
    contiguous(s70, 70 * MiB)
    contiguous(s250, 250 * MiB)
  }

  test("the split count follows the block size; split.maxsize restores parallelism") {
    val dir = TestSupport.tempDir("dblp-split-block")
    val small = sparse(dir, "subset-v2-10k.xml", 70 * MiB)
    val large = sparse(dir, "subset-v2-50k.xml", 250 * MiB)
    // FileInputFormat's 10% slop: a 70 MiB file is one split at 64 MiB or 128 MiB blocks.
    assertEquals(splits(small, 64).size, 1)
    assertEquals(splits(small, 128).size, 1)
    assertEquals(splits(large, 64).size, 4)
    assertEquals(splits(large, 128).size, 2)
    assertEquals(splits(small, 128, Some(32 * MiB)).size, 3)
    assertEquals(splits(large, 128, Some(32 * MiB)).size, 8)
  }

  test("a gzip dblp file is never split, whatever its size") {
    val dir = TestSupport.tempDir("dblp-split-gz")
    val gz = sparse(dir, "subset-v2-50k.xml.gz", 250 * MiB)
    assertEquals(splits(gz, 32).size, 1)
  }
}
