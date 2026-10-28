package scholarchain.spark.analytics

import org.apache.spark.rdd.RDD
import org.apache.spark.storage.StorageLevel
import org.apache.spark.HashPartitioner
import scholarchain.core.ids.IdOrdering

/**
 * Turns the run-local vertex labels of an iterative algorithm (components, communities) into stable
 * group identifiers.
 *
 * A vertex index is an artefact of one run's dictionary, so it must never leak into an output ID.
 * The group ID is therefore `<prefix>:<representative>`, where the representative is the smallest
 * researcher ID of the group under IdOrdering. That is a function of the group's membership alone:
 * the same graph gives the same group IDs in a later run, with a different vertex dictionary and a
 * different number of partitions.
 */
object Grouping {

  /** researcherId -> (groupId, groupSize), and the group table (groupId, representative, size). */
  final case class Groups(
      membership: RDD[(String, (String, Long))],
      groups: RDD[(String, (String, Long))],
      byLabel: RDD[(Long, (String, Long))]
  )

  def resolve(
      labels: RDD[(Long, Long)],
      vertexById: RDD[(Long, String)],
      prefix: String,
      partitions: Int
  ): Groups = {
    val part = new HashPartitioner(partitions)
    val members: RDD[(Long, String)] = labels
      .join(vertexById, part)
      .map { case (_, (label, researcherId)) => (label, researcherId) }
      .persist(StorageLevel.MEMORY_AND_DISK)
    val representative: RDD[(Long, String)] = members
      .reduceByKey(part, (a, b) => if (IdOrdering.compare(a, b) <= 0) a else b)
    val size: RDD[(Long, Long)] =
      members.map { case (label, _) => (label, 1L) }.reduceByKey(part, _ + _)
    val groupByLabel: RDD[(Long, (String, Long))] = representative
      .join(size, part)
      .mapValues { case (rep, n) => (s"$prefix:$rep", n) }
      .persist(StorageLevel.MEMORY_AND_DISK)
    val membership = members
      .join(groupByLabel, part)
      .map { case (_, (researcherId, group)) => (researcherId, group) }
    val groups = groupByLabel.map { case (_, (groupId, n)) =>
      (groupId, (groupId.substring(prefix.length + 1), n))
    }
    Groups(membership, groups, groupByLabel)
  }
}
