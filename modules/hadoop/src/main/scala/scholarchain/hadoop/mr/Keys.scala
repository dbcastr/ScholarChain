package scholarchain.hadoop.mr

import java.nio.charset.StandardCharsets

import org.apache.hadoop.io.{Text, WritableComparator, WritableUtils}
import org.apache.hadoop.mapreduce.Partitioner
import scholarchain.core.ids.Hashing

/**
 * Composite shuffle keys for secondary sort.
 *
 * A key is the UTF-8 text `<group>\u0000<sort>`. The partitioner and the grouping comparator use
 * only `<group>`; the sort comparator is Text's byte order over the whole key, which is Unicode
 * code-point order (core IdOrdering). U+0000 is the smallest byte, so all keys of one group are
 * contiguous and reducers see a group's values in ascending `<sort>` order. Group and sort parts
 * must not contain U+0000 ([[CompositeKey.of]] rejects it); every identifier that reaches a key is
 * free of control characters by the core identifier grammars.
 */
object CompositeKey {
  val Separator: Char = '\u0000'

  def of(group: String, sort: String): Text = {
    require(group.indexOf(Separator) < 0, "group part contains U+0000")
    require(sort.indexOf(Separator) < 0, "sort part contains U+0000")
    new Text(group + Separator + sort)
  }

  def group(key: Text): String = {
    val s = key.toString
    val i = s.indexOf(Separator)
    if (i < 0) s else s.substring(0, i)
  }

  def sort(key: Text): String = {
    val s = key.toString
    val i = s.indexOf(Separator)
    if (i < 0) "" else s.substring(i + 1)
  }

  /** Length of the group prefix inside serialized UTF-8 bytes `[start, start + len)`. */
  private[mr] def groupLength(b: Array[Byte], start: Int, len: Int): Int = {
    var i = 0
    while (i < len && b(start + i) != 0) i += 1
    i
  }
}

/**
 * Explicit partition strategy `partition-sha256-v1`: partition = (first four bytes of SHA-256(UTF-8
 * group key) as an unsigned big-endian integer) mod numPartitions. Independent of JVM hash codes,
 * so any runtime (Spark, Python) can reproduce the assignment.
 */
object StablePartition {
  val PolicyVersion = "partition-sha256-v1"

  def of(groupKey: String, numPartitions: Int): Int = {
    require(numPartitions >= 1, "numPartitions must be >= 1")
    val digest = java.security.MessageDigest
      .getInstance("SHA-256")
      .digest(groupKey.getBytes(StandardCharsets.UTF_8))
    val unsigned = ((digest(0) & 0xffL) << 24) | ((digest(1) & 0xffL) << 16) |
      ((digest(2) & 0xffL) << 8) | (digest(3) & 0xffL)
    (unsigned % numPartitions).toInt
  }

  /** Hex SHA-256 used in sort keys where only a stable fingerprint is needed. */
  def fingerprint(s: String): String = Hashing.sha256Hex(s.getBytes(StandardCharsets.UTF_8))
}

/** Partitions composite keys by their group part with [[StablePartition]]. */
class GroupPartitioner extends Partitioner[Text, Text] {
  override def getPartition(key: Text, value: Text, numPartitions: Int): Int =
    StablePartition.of(CompositeKey.group(key), numPartitions)
}

/** Groups composite keys by their group part (raw byte comparison, no deserialization). */
class GroupComparator extends WritableComparator(classOf[Text], true) {
  override def compare(
      b1: Array[Byte],
      s1: Int,
      l1: Int,
      b2: Array[Byte],
      s2: Int,
      l2: Int
  ): Int = {
    val h1 = WritableUtils.decodeVIntSize(b1(s1))
    val h2 = WritableUtils.decodeVIntSize(b2(s2))
    val g1 = CompositeKey.groupLength(b1, s1 + h1, l1 - h1)
    val g2 = CompositeKey.groupLength(b2, s2 + h2, l2 - h2)
    WritableComparator.compareBytes(b1, s1 + h1, g1, b2, s2 + h2, g2)
  }

  override def compare(
      a: org.apache.hadoop.io.WritableComparable[?],
      b: org.apache.hadoop.io.WritableComparable[?]
  ): Int = {
    val ga = CompositeKey.group(a.asInstanceOf[Text]).getBytes(StandardCharsets.UTF_8)
    val gb = CompositeKey.group(b.asInstanceOf[Text]).getBytes(StandardCharsets.UTF_8)
    WritableComparator.compareBytes(ga, 0, ga.length, gb, 0, gb.length)
  }
}
