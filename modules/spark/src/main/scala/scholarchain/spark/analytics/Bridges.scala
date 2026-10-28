package scholarchain.spark.analytics

import org.apache.spark.rdd.RDD
import org.apache.spark.storage.StorageLevel
import org.apache.spark.HashPartitioner
import scholarchain.spark.algorithms.GraphIndex

/** Per-researcher bridge structure: how many other communities the researcher touches. */
final case class VertexBridge(distinctNeighbourCommunities: Long, crossCommunityEdges: Long)

/** Per-community edge structure. */
final case class CommunityStats(
    internalEdges: Long,
    crossCommunityEdges: Long,
    distinctNeighbourCommunities: Long
)

/**
 * Bridge analysis: the exact cross-community structure of the coauthorship graph.
 *
 * Measure `cross-community-degree`: for a researcher, the number of distinct communities other than
 * their own that they are directly connected to, and the number of their edges that leave their
 * community. It answers "how many distinct communities does this researcher directly connect?"
 * exactly, with one pass over the edges and no sampling.
 *
 * Stated limitations of this measure (written with every bridge output):
 *   - it is a one-hop measure: it says nothing about shortest paths that pass through the
 *     researcher, so a researcher inside a dense community can score 0 while still being a global
 *     broker; the sampled betweenness measure covers that case;
 *   - it inherits every limitation of the community assignment (label propagation optimizes no
 *     global objective and is bounded by its iteration limit), so a different community method can
 *     change the score;
 *   - it ignores edge weights: one joint paper with a researcher in another community counts the
 *     same as twenty.
 */
object Bridges {
  val CrossCommunityDegreeVersion = "cross-community-degree-v1"

  val CrossCommunityLimitations: String =
    "one-hop measure (no path brokerage); depends on the community assignment, which is label " +
      "propagation bounded by its iteration limit; unweighted (edge weights ignored)"

  final case class Result(
      perVertex: RDD[(Long, VertexBridge)],
      perCommunityLabel: RDD[(Long, CommunityStats)],
      communityPairs: RDD[((Long, Long), (Long, Long))]
  )

  /**
   * Cross-community structure in one pass.
   *
   * Shuffles: two joins of the co-partitioned adjacency list against the community labels (one per
   * endpoint), then `reduceByKey` aggregations. Each undirected edge is counted once by keeping
   * only the direction with the smaller endpoint index, so the pair and community counts are edge
   * counts, not half-edge counts.
   */
  def communityStructure(
      graph: GraphIndex,
      communityLabels: RDD[(Long, Long)],
      partitions: Int
  ): Result = {
    val part = new HashPartitioner(partitions)
    val labels = communityLabels.partitionBy(part)
    val edgeCommunities: RDD[(Long, Long, Long, Long, Long)] = graph.adjacency
      .join(labels, part)
      .map { case (from, ((to, weight), communityFrom)) => (to, (from, communityFrom, weight)) }
      .join(labels, part)
      .map { case (to, ((from, communityFrom, weight), communityTo)) =>
        (from, to, communityFrom, communityTo, weight)
      }
      .persist(StorageLevel.MEMORY_AND_DISK)

    val perVertex: RDD[(Long, VertexBridge)] = edgeCommunities
      .flatMap { case (_, to, communityFrom, communityTo, _) =>
        if (communityFrom != communityTo) Some(((to, communityFrom), 1L)) else None
      }
      .reduceByKey(_ + _)
      .map { case ((to, _), edges) => (to, (1L, edges)) }
      .reduceByKey(part, (a, b) => (a._1 + b._1, a._2 + b._2))
      .mapValues { case (communities, edges) => VertexBridge(communities, edges) }

    // One row per undirected edge.
    val once = edgeCommunities
      .filter { case (from, to, _, _, _) => from < to }
      .persist(StorageLevel.MEMORY_AND_DISK)

    val internal: RDD[(Long, (Long, Long))] = once
      .flatMap { case (_, _, communityFrom, communityTo, _) =>
        if (communityFrom == communityTo) Some((communityFrom, (1L, 0L))) else None
      }
      .reduceByKey(part, (a, b) => (a._1 + b._1, a._2 + b._2))
    val crossing: RDD[(Long, (Long, Long))] = once
      .flatMap { case (_, _, communityFrom, communityTo, _) =>
        if (communityFrom != communityTo)
          Vector((communityFrom, (0L, 1L)), (communityTo, (0L, 1L)))
        else Vector.empty
      }
      .reduceByKey(part, (a, b) => (a._1 + b._1, a._2 + b._2))
    val neighbours: RDD[(Long, Long)] = once
      .flatMap { case (_, _, communityFrom, communityTo, _) =>
        if (communityFrom != communityTo)
          Vector(((communityFrom, communityTo), ()), ((communityTo, communityFrom), ()))
        else Vector.empty
      }
      .reduceByKey((_, _) => ())
      .map { case ((community, _), _) => (community, 1L) }
      .reduceByKey(part, _ + _)
    val perCommunityLabel: RDD[(Long, CommunityStats)] = internal
      .fullOuterJoin(crossing, part)
      .map { case (community, (a, b)) =>
        val internalEdges = a.map(_._1).getOrElse(0L)
        val crossEdges = b.map(_._2).getOrElse(0L)
        (community, (internalEdges, crossEdges))
      }
      .fullOuterJoin(neighbours, part)
      .map { case (community, (counts, neighbourCount)) =>
        val (internalEdges, crossEdges) = counts.getOrElse((0L, 0L))
        (community, CommunityStats(internalEdges, crossEdges, neighbourCount.getOrElse(0L)))
      }

    val communityPairs: RDD[((Long, Long), (Long, Long))] = once
      .flatMap { case (_, _, communityFrom, communityTo, weight) =>
        if (communityFrom == communityTo) None
        else {
          val pair =
            if (communityFrom < communityTo) (communityFrom, communityTo)
            else (communityTo, communityFrom)
          Some((pair, (1L, weight)))
        }
      }
      .reduceByKey((a, b) => (a._1 + b._1, a._2 + b._2))

    Result(perVertex, perCommunityLabel, communityPairs)
  }
}
